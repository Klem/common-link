package org.commonlink.service

import org.commonlink.entity.BillingDebit
import org.commonlink.entity.BillingDebitStatus
import org.commonlink.entity.BillingInvoice
import org.commonlink.entity.BillingInvoiceStatus
import org.commonlink.exception.QontoRequestRefusedException
import org.commonlink.exception.QontoUnavailableException
import org.commonlink.repository.AssociationProfileRepository
import org.commonlink.repository.BillingDebitRepository
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Service
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.temporal.ChronoUnit

/** What [BillingTransferWatcher.check] found for one invoice. */
enum class BillingTransferOutcome {
    /** Qonto does not show the invoice paid: nothing changes. */
    NOT_PAID,

    /** Paid at Qonto (a transfer): the invoice is `PAID`, its scheduled debit canceled if there was one. */
    SETTLED,

    /** Paid at Qonto while its debit already left for the bank: alerted (J21), the invoice follows its debit. */
    OVERLAP,

    /** Paid at Qonto, but nothing is done this pass (a debit being created, Qonto unreachable, another instance). */
    WAITING,
}

/**
 * Looks for the transfers that settled an invoice still due (billing sprint F6, plan D, C6), as a step of the debit pass
 * ([BillingDebitService.runPending]), before the reminders and the creations: an invoice `SENT`, `DEBITING`,
 * `NOTICE_DUE`, `TRANSFER_DUE` or `SETTLEMENT_FAILED`, not marked paid at Qonto by CommonLink, is re-read at Qonto at
 * most once per [CHECK_INTERVAL] ([org.commonlink.repository.BillingInvoiceRepository.findToCheckAtQonto]). Qonto
 * matches a transfer to its invoice by the invoice number (J14), or the finance team marks it paid by hand. When Qonto
 * shows it `paid`:
 *
 * - no debit under way → the invoice is `PAID` on Qonto's date ([BillingDebitStore.markPaidAtQonto]), its notices still
 *   to send canceled;
 * - its last debit `SCHEDULED` → the subscription is canceled at Qonto, then its collection re-read: canceled (or none)
 *   → the debit `CANCELED`, the invoice `PAID` ([BillingDebitStore.cancelForTransfer]); otherwise the collection had
 *   already left for the bank (Qonto stops only the collections not sent yet) → alert J21;
 * - its last debit `COLLECTED` → alert J21 ([TechnicalAlertKind.BILLING_DEBIT_TRANSFER_OVERLAP]: the finance team
 *   refunds the transfer by hand once the debit has arrived); the invoice follows its debit;
 * - its last debit `REQUESTED` → nothing this pass (lease of the creation, F5).
 *
 * The invoices CommonLink marked paid itself (a settled debit) are never read here: their `paid` is ours.
 */
@Service
class BillingTransferWatcher(
    private val debitRepository: BillingDebitRepository,
    private val profileRepository: AssociationProfileRepository,
    private val store: BillingDebitStore,
    private val gateway: QontoGateway,
    private val alerts: TechnicalAlertService,
) {
    private val log = LoggerFactory.getLogger(javaClass)

    /** Clock of the re-reads; replaced in tests. */
    internal var clock: Clock = Clock.systemUTC()

    companion object {
        /** Each invoice still due is re-read at Qonto at most once per hour (C6: no webhook, re-read only). */
        val CHECK_INTERVAL: Duration = Duration.ofHours(1)
    }

    /**
     * Re-reads [invoice] at Qonto and settles it when a transfer paid it (see the class description). The re-read is
     * recorded whatever its outcome ([BillingDebitStore.markCheckedAtQonto]), except when Qonto does not answer.
     */
    fun check(invoice: BillingInvoice, pass: BillingQontoContext.Pass): BillingTransferOutcome {
        val qontoInvoice = try {
            gateway.getInvoice(pass.accessToken, invoice.qontoInvoiceId!!)
        } catch (ex: QontoUnavailableException) {
            log.warn("Invoice {} not re-read for a transfer: Qonto did not answer ({})", invoice.id, ex.javaClass.simpleName)
            return BillingTransferOutcome.WAITING
        }
        store.markCheckedAtQonto(invoice.id, now())
        if (qontoInvoice.status != "paid") return BillingTransferOutcome.NOT_PAID
        val paidAt = BillingDebitService.paidAtOf(qontoInvoice.paidAt, now())
        if (invoice.status != BillingInvoiceStatus.DEBITING) {
            return if (store.markPaidAtQonto(invoice.id, paidAt, now())) {
                log.info("Invoice {} paid at Qonto by a transfer: PAID", invoice.id)
                BillingTransferOutcome.SETTLED
            } else {
                BillingTransferOutcome.WAITING
            }
        }
        val debit = debitRepository.findByInvoiceIdOrderByCreatedAtAsc(invoice.id).lastOrNull() ?: return BillingTransferOutcome.WAITING
        return when (debit.status) {
            BillingDebitStatus.SCHEDULED -> cancel(invoice, debit, paidAt, pass)
            BillingDebitStatus.COLLECTED -> overlap(invoice, debit, "prélèvement déjà présenté à la banque")
            else -> BillingTransferOutcome.WAITING
        }
    }

    /** Cancels the `SCHEDULED` [debit] of [invoice], paid at Qonto on [paidAt]; checks that its collection stopped. */
    private fun cancel(invoice: BillingInvoice, debit: BillingDebit, paidAt: Instant, pass: BillingQontoContext.Pass): BillingTransferOutcome {
        val subscriptionId = debit.qontoSubscriptionId!!
        try {
            gateway.cancelDirectDebitSubscription(pass.accessToken, subscriptionId)
        } catch (ex: QontoUnavailableException) {
            log.warn("Debit {} not canceled for a transfer: Qonto did not answer ({})", debit.id, ex.javaClass.simpleName)
            return BillingTransferOutcome.WAITING
        } catch (ex: QontoRequestRefusedException) {
            // Already canceled by an earlier call whose answer was lost, or no longer cancelable: the collection decides.
            log.info("Debit {}: Qonto refuses the cancellation (HTTP {}), collection re-read", debit.id, ex.status)
        }
        val collection = gateway.listDirectDebitCollections(pass.accessToken, subscriptionId, 1).collections.firstOrNull()
        if (collection != null && collection.status != "canceled") {
            return overlap(invoice, debit, "annulation du prélèvement trop tardive (échéance « ${collection.status} » chez Qonto)")
        }
        return if (store.cancelForTransfer(debit.id, paidAt, now())) {
            log.info("Invoice {} paid at Qonto by a transfer: debit {} canceled, PAID", invoice.id, debit.id)
            BillingTransferOutcome.SETTLED
        } else {
            BillingTransferOutcome.WAITING
        }
    }

    /** [invoice] paid by a transfer while [debit] left for the bank: alert J21, repeated at most once per cooldown. */
    private fun overlap(invoice: BillingInvoice, debit: BillingDebit, event: String): BillingTransferOutcome {
        val name = profileRepository.findById(invoice.associationId).map { it.name }.orElse("?")
        alerts.reportForSubject(
            TechnicalAlertKind.BILLING_DEBIT_TRANSFER_OVERLAP,
            BillingDebitService.alertSubject(name, invoice, "virement et prélèvement du ${MonthlyInvoiceTexts.date(debit.collectionDate)}"),
            MonthlyInvoiceIssueService.alertDetail(
                invoice,
                "facture payée chez Qonto (virement) ; $event",
                "vérifier dans Qonto que le virement est distinct du prélèvement, puis rembourser le virement à l'association " +
                    "une fois le prélèvement arrivé (e-mail 8) ; la facture suit son prélèvement",
            ),
        )
        log.warn("Invoice {} paid at Qonto while debit {} left for the bank: alerted", invoice.id, debit.id)
        return BillingTransferOutcome.OVERLAP
    }

    /** Current instant at the microsecond (PostgreSQL precision). */
    private fun now(): Instant = clock.instant().truncatedTo(ChronoUnit.MICROS)
}
