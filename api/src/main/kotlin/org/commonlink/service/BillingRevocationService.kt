package org.commonlink.service

import org.commonlink.entity.BillingDebit
import org.commonlink.entity.BillingDebitStatus
import org.commonlink.entity.DirectDebitMandate
import org.commonlink.entity.DirectDebitMandateEndReason
import org.commonlink.entity.DirectDebitMandateStatus
import org.commonlink.exception.DirectDebitMandateNotCancelableException
import org.commonlink.exception.DirectDebitMandateUpstreamException
import org.commonlink.exception.DirectDebitMandateVanishedException
import org.commonlink.exception.QontoRequestRefusedException
import org.commonlink.exception.QontoUnavailableException
import org.commonlink.repository.AssociationProfileRepository
import org.commonlink.repository.BillingDebitRepository
import org.commonlink.repository.BillingInvoiceRepository
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Service
import java.time.Clock
import java.time.Instant
import java.time.temporal.ChronoUnit
import java.util.UUID

/**
 * Applies the billing effects of a revoked SEPA direct debit mandate (billing sprint F6 bis, plan D, C3), as a step of
 * the debit pass ([BillingDebitService.runPending]) before the transfers are looked for, the notices sent and the
 * debits created. A mandate is taken when it is `CANCELED` for a revocation (`end_reason` revoked by the association,
 * canceled outside the platform, revoked by the bank; never a mandate ended before F6 bis) and not applied yet
 * ([org.commonlink.repository.DirectDebitMandateRepository.findRevokedToApply]):
 *
 * 1. the invoices announced as a debit and not debited (`SENT`, `NOTICE_DUE`), not contested → « à régler par
 *    virement » (`MANDATE_REVOKED`), their notices still to send canceled ([BillingRevocationStore.moveDue]);
 * 2. each `DEBITING` invoice whose last debit is `SCHEDULED` on this mandate: the subscription is canceled at Qonto, then
 *    its collection decides (as for a transfer, F6 plan D): canceled or none → the debit `CANCELED`, the invoice
 *    `TRANSFER_DUE` ([BillingDebitStore.cancelForRevocation]); already sent to the bank → left to its outcome, which the
 *    follow-up applies. A debit being created (`REQUESTED`), or Qonto not answering, leaves the revocation to the next
 *    pass;
 * 3. once nothing is left to resolve: e-mail 7 queued when a campaign is published or paused or an invoice is not paid,
 *    and the revocation recorded as applied ([BillingRevocationStore.finish]). Its sending comes with plan F.
 *
 * Replayable: every step re-reads its rows under lock; a revocation is applied once (`revocation_applied_at`).
 *
 * **Revocation by the bank** (plan E): a debit rejected for a revocation reason (MD01, AC06: [BillingDebitFailure.REVOCATION])
 * under a mandate still `APPROVED` → the mandate is canceled at Qonto as `REVOKED_BY_BANK`
 * ([DirectDebitMandateService.cancel]), by the step before the revocations, so in the pass that follows the rejection
 * (≤ 15 minutes, always before any new debit is created); its revocation is then applied in the same pass, e-mail 7
 * citing the rejected invoice. Qonto refusing or silent → alerted ([TechnicalAlertKind.BILLING_DEBIT_FAILED], copied to
 * finances@), retried at each pass while the mandate stays `APPROVED`. A rejection under a mandate already replaced
 * cancels nothing (the follow-up's alert says so).
 */
@Service
class BillingRevocationService(
    private val debitRepository: BillingDebitRepository,
    private val invoiceRepository: BillingInvoiceRepository,
    private val profileRepository: AssociationProfileRepository,
    private val store: BillingRevocationStore,
    private val debitStore: BillingDebitStore,
    private val mandateService: DirectDebitMandateService,
    private val gateway: QontoGateway,
    private val alerts: TechnicalAlertService,
) {
    private val log = LoggerFactory.getLogger(javaClass)

    /** Clock of the writes; replaced in tests. */
    internal var clock: Clock = Clock.systemUTC()

    /**
     * Applies the revocation of [mandate] (see the class description).
     *
     * @return true when the revocation was recorded as applied by this call.
     */
    fun apply(mandate: DirectDebitMandate, pass: BillingQontoContext.Pass): Boolean {
        val mandateId = mandate.id!!
        val debiting = store.moveDue(mandateId, now()) ?: return false
        val unresolved = debiting.count { !resolve(it, mandateId, pass) }
        if (unresolved > 0) {
            log.info("Revocation of mandate {}: {} debits still to resolve at Qonto, next pass", mandateId, unresolved)
            return false
        }
        return store.finish(mandateId, rejectedInvoiceOf(mandate), now())
    }

    /**
     * The last debit rejected for a revocation reason under each mandate still `APPROVED`: the mandates the bank revoked,
     * to cancel at Qonto ([cancelRevokedByBank]).
     */
    fun findRevokedByBank(): List<BillingDebit> =
        debitRepository.findRejectedUnderApprovedMandates()
            .filter { revealsRevocation(it) }
            .associateBy { it.mandateId }
            .values.toList()

    /**
     * Cancels at Qonto, as `REVOKED_BY_BANK`, the mandate of [debit], rejected for a revocation reason. Refused or not
     * answered → alerted, retried at the next pass.
     *
     * @return true when Qonto took the cancellation (the mandate is `CANCELED`).
     */
    fun cancelRevokedByBank(debit: BillingDebit): Boolean {
        val failure = try {
            val transition = mandateService.cancel(debit.mandateId, DirectDebitMandateEndReason.REVOKED_BY_BANK)
            if (transition.to == DirectDebitMandateStatus.CANCELED) {
                log.info("Mandate {} canceled at Qonto after debit {} was rejected for a revocation", debit.mandateId, debit.id)
                return true
            }
            "Qonto montre encore le mandat de prélèvement « ${transition.to} »"
        } catch (ex: DirectDebitMandateNotCancelableException) {
            "Qonto refuse l'annulation du mandat de prélèvement (${ex.javaClass.simpleName})"
        } catch (ex: DirectDebitMandateVanishedException) {
            "Qonto ne trouve plus le mandat de prélèvement (${ex.javaClass.simpleName})"
        } catch (ex: DirectDebitMandateUpstreamException) {
            "Qonto a refusé ou n'a pas répondu (${ex.javaClass.simpleName})"
        }
        log.warn("Mandate {} not canceled after a rejection for a revocation: {}", debit.mandateId, failure)
        val invoice = invoiceRepository.findById(debit.invoiceId).orElseThrow()
        val name = profileRepository.findById(invoice.associationId).map { it.name }.orElse("?")
        alerts.reportForSubject(
            TechnicalAlertKind.BILLING_DEBIT_FAILED,
            BillingDebitService.alertSubject(name, invoice, "mandat de prélèvement révoqué par la banque, non annulé chez Qonto"),
            MonthlyInvoiceIssueService.alertDetail(
                invoice,
                "prélèvement du ${MonthlyInvoiceTexts.date(debit.collectionDate)} rejeté pour révocation du mandat de prélèvement ; $failure",
                "nouvel essai d'annulation à chaque passage ; si cela dure, annuler le mandat de prélèvement dans Qonto à la main",
            ),
        )
        return false
    }

    /**
     * The invoice whose rejection revealed the revocation of [mandate] (`REVOKED_BY_BANK`): the last debit under it
     * rejected for a revocation reason; null for any other end (e-mail 7 then cites no invoice).
     */
    private fun rejectedInvoiceOf(mandate: DirectDebitMandate): UUID? {
        if (mandate.endReason != DirectDebitMandateEndReason.REVOKED_BY_BANK) return null
        return debitRepository.findByMandateIdOrderByCreatedAtAsc(mandate.id!!).lastOrNull { revealsRevocation(it) }?.invoiceId
    }

    /** Whether failed [debit] was rejected for a revocation reason (MD01, AC06), as the follow-up classified it. */
    private fun revealsRevocation(debit: BillingDebit): Boolean {
        val status = debit.qontoStatus ?: return false
        if (debit.status != BillingDebitStatus.FAILED && debit.status != BillingDebitStatus.REVERSED) return false
        return runCatching { BillingDebitFailureClassifier.classify(status, debit.statusReasonCode, debit.statusReasonGroup) }
            .getOrNull() == BillingDebitFailure.REVOCATION
    }

    /**
     * Resolves `DEBITING` invoice [invoiceId] after the revocation of mandate [mandateId].
     *
     * @return false when it must be retried at the next pass (debit being created, Qonto not answering).
     */
    private fun resolve(invoiceId: UUID, mandateId: UUID, pass: BillingQontoContext.Pass): Boolean {
        val debit = debitRepository.findByInvoiceIdOrderByCreatedAtAsc(invoiceId).lastOrNull() ?: return true
        if (debit.mandateId != mandateId) return true
        return when (debit.status) {
            BillingDebitStatus.SCHEDULED -> cancel(debit, pass)
            BillingDebitStatus.REQUESTED -> false
            else -> true
        }
    }

    /** Cancels `SCHEDULED` [debit] at Qonto; its collection decides. False when Qonto does not answer. */
    private fun cancel(debit: BillingDebit, pass: BillingQontoContext.Pass): Boolean {
        val subscriptionId = debit.qontoSubscriptionId!!
        val collection = try {
            try {
                gateway.cancelDirectDebitSubscription(pass.accessToken, subscriptionId)
            } catch (ex: QontoRequestRefusedException) {
                // Already canceled by an earlier call whose answer was lost, or no longer cancelable: the collection decides.
                log.info("Debit {}: Qonto refuses the cancellation (HTTP {}), collection re-read", debit.id, ex.status)
            }
            gateway.listDirectDebitCollections(pass.accessToken, subscriptionId, 1).collections.firstOrNull()
        } catch (ex: QontoUnavailableException) {
            log.warn("Debit {} not canceled after a revocation: Qonto did not answer ({})", debit.id, ex.javaClass.simpleName)
            return false
        }
        if (collection != null && collection.status != "canceled") {
            log.info("Debit {} already sent to the bank (collection {}): left to its outcome", debit.id, collection.status)
            return true
        }
        if (debitStore.cancelForRevocation(debit.id, now())) log.info("Debit {} canceled after a revocation: invoice to be paid by transfer", debit.id)
        return true
    }

    /** Current instant at the microsecond (PostgreSQL precision). */
    private fun now(): Instant = clock.instant().truncatedTo(ChronoUnit.MICROS)
}
