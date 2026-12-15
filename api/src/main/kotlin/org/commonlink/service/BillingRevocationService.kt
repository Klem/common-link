package org.commonlink.service

import org.commonlink.entity.BillingDebit
import org.commonlink.entity.BillingDebitStatus
import org.commonlink.entity.DirectDebitMandate
import org.commonlink.exception.QontoRequestRefusedException
import org.commonlink.exception.QontoUnavailableException
import org.commonlink.repository.BillingDebitRepository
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
 */
@Service
class BillingRevocationService(
    private val debitRepository: BillingDebitRepository,
    private val store: BillingRevocationStore,
    private val debitStore: BillingDebitStore,
    private val gateway: QontoGateway,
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
        return store.finish(mandateId, null, now())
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
