package org.commonlink.service

import org.commonlink.entity.BillingDebit
import org.commonlink.entity.BillingDebitStatus
import org.commonlink.entity.BillingInvoiceSettlement
import org.commonlink.entity.BillingInvoiceSettlementProblem
import org.commonlink.entity.BillingInvoiceStatus
import org.commonlink.repository.BillingDebitRepository
import org.commonlink.repository.BillingInvoiceRepository
import org.commonlink.repository.DirectDebitMandateRepository
import org.commonlink.service.accounting.AccountingOperationService
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.math.BigDecimal
import java.time.Instant
import java.time.LocalDate
import java.util.UUID

/** What a re-read of a debit's collection changed ([BillingDebitStore.applyCollection]). */
enum class BillingDebitChange {
    /** Nothing moved (same state, `pending`, or a re-read repeated). */
    NONE,

    /** `on_hold`: debited, funds held by Qonto. */
    COLLECTED,

    /** `completed`: the invoice became `PAID`. */
    SETTLED,

    /** `declined`, `rejected` or `canceled`: the invoice became `SETTLEMENT_FAILED`. */
    FAILED,

    /** `returned` or `refunded`: the invoice became `SETTLEMENT_FAILED`. */
    REVERSED,

    /** A Qonto status CommonLink does not know, seen for the first time: nothing changed but an alert is due. */
    UNKNOWN_STATUS,
}

/**
 * Every state change of a monthly invoice's debit (billing sprint F5, C78), on the model of [MonthlyInvoiceIssueStore]:
 * one short transaction per method, committed before the caller calls Qonto, never an HTTP call here. The rows are read
 * under a row lock and changed only from the expected status, so that two instances never both act on one debit; each
 * method returns whether it changed something, so that the caller raises an alert once per change.
 *
 * Instants come truncated to the microsecond from the callers (PostgreSQL precision).
 */
@Service
class BillingDebitStore(
    private val invoiceRepository: BillingInvoiceRepository,
    private val debitRepository: BillingDebitRepository,
    private val mandateRepository: DirectDebitMandateRepository,
) {

    companion object {
        /** Qonto statuses of a collection that count as presented to the debtor's bank (decision 23, C81). */
        private val PRESENTED = setOf("on_hold", "completed", "rejected", "returned", "refunded")

        /** Qonto statuses of a failed collection (C81). */
        private val FAILED = setOf("declined", "rejected", "canceled")

        /** Qonto statuses of a collection reversed after it was debited (C81). */
        private val REVERSED = setOf("returned", "refunded")

        /** Every Qonto status of a collection CommonLink knows. */
        private val KNOWN = setOf("pending", "on_hold", "completed") + FAILED + REVERSED

        /** Debit statuses still followed at Qonto. */
        private val FOLLOWED = setOf(BillingDebitStatus.SCHEDULED, BillingDebitStatus.COLLECTED, BillingDebitStatus.SETTLED)
    }

    /**
     * `SENT` invoice [invoiceId] is not debited, before any debit row (too late, no mandate in force, mandate replaced,
     * Qonto invoice not payable): `SETTLEMENT_FAILED` for [problem].
     *
     * @return false when the invoice is no longer `SENT`.
     */
    @Transactional
    fun failBeforeDebit(invoiceId: UUID, problem: BillingInvoiceSettlementProblem, now: Instant): Boolean {
        val invoice = invoiceRepository.findForUpdate(invoiceId)?.takeIf { it.status == BillingInvoiceStatus.SENT } ?: return false
        invoice.status = BillingInvoiceStatus.SETTLEMENT_FAILED
        invoice.settlementProblem = problem
        invoice.updatedAt = now
        return true
    }

    /**
     * `SENT` invoice [invoiceId] that Qonto already shows paid (a transfer matched there, C77): `PAID` on [paidAt],
     * nothing to mark at Qonto.
     *
     * @return false when the invoice is no longer `SENT`.
     */
    @Transactional
    fun markPaidAtQonto(invoiceId: UUID, paidAt: Instant, now: Instant): Boolean {
        val invoice = invoiceRepository.findForUpdate(invoiceId)?.takeIf { it.status == BillingInvoiceStatus.SENT } ?: return false
        invoice.status = BillingInvoiceStatus.PAID
        invoice.paidAt = paidAt
        invoice.qontoMarkedPaidAt = now
        invoice.updatedAt = now
        return true
    }

    /**
     * Writes the debit before the creation call (C78): invoice [invoiceId], still `SENT` and announced as a direct debit,
     * becomes `DEBITING`, and its debit row is inserted `REQUESTED` with the lease [now].
     *
     * @return the new debit, or null when the invoice is no longer `SENT` (another instance took it).
     */
    @Transactional
    fun startDebit(
        invoiceId: UUID,
        mandateId: UUID,
        collectionDate: LocalDate,
        amount: BigDecimal,
        reference: String,
        now: Instant,
    ): BillingDebit? {
        val invoice = invoiceRepository.findForUpdate(invoiceId)
            ?.takeIf { it.status == BillingInvoiceStatus.SENT && it.announcedSettlement == BillingInvoiceSettlement.DIRECT_DEBIT }
            ?: return null
        invoice.status = BillingInvoiceStatus.DEBITING
        invoice.updatedAt = now
        return debitRepository.save(
            BillingDebit(
                id = UUID.randomUUID(),
                invoiceId = invoiceId,
                mandateId = mandateId,
                collectionDate = collectionDate,
                amount = amount,
                reference = reference,
                requestedAt = now,
                claimedAt = now,
                createdAt = now,
                updatedAt = now,
            ),
        )
    }

    /**
     * Takes back `REQUESTED` debit [debitId] whose lease ended before [cutoff], to search for it at Qonto.
     *
     * @return false while another instance holds a lease, or when the debit is no longer `REQUESTED`.
     */
    @Transactional
    fun claimRequested(debitId: UUID, now: Instant, cutoff: Instant): Boolean =
        debitRepository.claimRequested(debitId, now, cutoff) == 1

    /**
     * `REQUESTED` → `SCHEDULED`: created (or found) at Qonto as subscription [subscriptionId], with the invoice's
     * amount; lease cleared.
     *
     * @return false when the debit is no longer `REQUESTED`.
     */
    @Transactional
    fun markScheduled(debitId: UUID, subscriptionId: String, now: Instant): Boolean {
        val debit = requested(debitId) ?: return false
        debit.status = BillingDebitStatus.SCHEDULED
        debit.qontoSubscriptionId = subscriptionId
        debit.claimedAt = null
        debit.updatedAt = now
        return true
    }

    /**
     * `REQUESTED` → `REFUSED` (nothing exists at Qonto: refused, or none created within the window); its invoice
     * `DEBITING` → `SETTLEMENT_FAILED` for [problem].
     *
     * @return false when the debit is no longer `REQUESTED`.
     */
    @Transactional
    fun markRefused(debitId: UUID, problem: BillingInvoiceSettlementProblem, now: Instant): Boolean {
        val debit = requested(debitId) ?: return false
        debit.status = BillingDebitStatus.REFUSED
        debit.claimedAt = null
        debit.updatedAt = now
        failInvoice(debit.invoiceId, problem, now)
        return true
    }

    /**
     * `REQUESTED` → `CANCELED`: subscription [subscriptionId] was created with an amount other than the invoice's and
     * canceled at Qonto (C79); its invoice → `SETTLEMENT_FAILED` (`AMOUNT_MISMATCH`).
     *
     * @return false when the debit is no longer `REQUESTED`.
     */
    @Transactional
    fun markCanceled(debitId: UUID, subscriptionId: String, now: Instant): Boolean {
        val debit = requested(debitId) ?: return false
        debit.status = BillingDebitStatus.CANCELED
        debit.qontoSubscriptionId = subscriptionId
        debit.claimedAt = null
        debit.updatedAt = now
        failInvoice(debit.invoiceId, BillingInvoiceSettlementProblem.AMOUNT_MISMATCH, now)
        return true
    }

    /**
     * Applies the re-read [collection] of debit [debitId] (C81), only when it moves the debit forward: a repeated
     * re-read changes nothing but [BillingDebit.followedAt]. Qonto's status, reason group and code are kept as text.
     * When the collection was presented to the bank (`on_hold`, `completed`, `rejected`, `returned`, `refunded`), the
     * mandate's `last_debit_presented_at` becomes at least the start (Paris) of the debit date, never moved back.
     *
     * @return what changed, and whether the invoice had been marked paid at Qonto (a reversal then needs a manual
     *   « non payée » at Qonto, C82).
     */
    @Transactional
    fun applyCollection(debitId: UUID, collection: QontoDirectDebitCollection, now: Instant): Pair<BillingDebitChange, Boolean> {
        val debit = debitRepository.findForUpdate(debitId)?.takeIf { it.status in FOLLOWED } ?: return BillingDebitChange.NONE to false
        val invoice = invoiceRepository.findForUpdate(debit.invoiceId)!!
        val markedAtQonto = invoice.qontoMarkedPaidAt != null
        val status = collection.status.orEmpty()
        val newStatus = status != debit.qontoStatus
        debit.followedAt = now
        debit.updatedAt = now
        if (debit.qontoCollectionId == null) debit.qontoCollectionId = collection.id
        debit.qontoStatus = collection.status
        collection.statusReasonGroup?.let { debit.statusReasonGroup = it }
        collection.statusReasonCode?.let { debit.statusReasonCode = it }
        if (status in PRESENTED) {
            mandateRepository.recordDebitPresented(debit.mandateId, AccountingOperationService.startOf(debit.collectionDate), now)
        }
        val before = debit.status
        val change = when {
            status == "on_hold" && before == BillingDebitStatus.SCHEDULED -> {
                debit.status = BillingDebitStatus.COLLECTED
                BillingDebitChange.COLLECTED
            }
            status == "completed" && before != BillingDebitStatus.SETTLED -> {
                debit.status = BillingDebitStatus.SETTLED
                debit.settledAt = now
                if (invoice.status == BillingInvoiceStatus.DEBITING) {
                    invoice.status = BillingInvoiceStatus.PAID
                    invoice.paidAt = now
                    invoice.updatedAt = now
                }
                BillingDebitChange.SETTLED
            }
            status in FAILED && before != BillingDebitStatus.SETTLED -> {
                debit.status = BillingDebitStatus.FAILED
                debit.failedAt = now
                failInvoice(invoice.id, BillingInvoiceSettlementProblem.DEBIT_FAILED, now)
                BillingDebitChange.FAILED
            }
            status in REVERSED -> {
                debit.status = BillingDebitStatus.REVERSED
                debit.failedAt = now
                failInvoice(invoice.id, BillingInvoiceSettlementProblem.DEBIT_REVERSED, now)
                BillingDebitChange.REVERSED
            }
            status !in KNOWN && newStatus -> BillingDebitChange.UNKNOWN_STATUS
            else -> BillingDebitChange.NONE
        }
        return change to markedAtQonto
    }

    /** Records a re-read of debit [debitId] that found no collection at Qonto yet (re-read again after the interval). */
    @Transactional
    fun markFollowed(debitId: UUID, now: Instant) {
        val debit = debitRepository.findForUpdate(debitId)?.takeIf { it.status in FOLLOWED } ?: return
        debit.followedAt = now
        debit.updatedAt = now
    }

    /**
     * Records that `PAID` invoice [invoiceId] was marked paid at Qonto (C82).
     *
     * @return false when the invoice is no longer `PAID` or was already marked.
     */
    @Transactional
    fun markQontoPaid(invoiceId: UUID, now: Instant): Boolean {
        val invoice = invoiceRepository.findForUpdate(invoiceId)
            ?.takeIf { it.status == BillingInvoiceStatus.PAID && it.qontoMarkedPaidAt == null } ?: return false
        invoice.qontoMarkedPaidAt = now
        invoice.updatedAt = now
        return true
    }

    /** Debit [debitId] locked, when still `REQUESTED`. */
    private fun requested(debitId: UUID): BillingDebit? =
        debitRepository.findForUpdate(debitId)?.takeIf { it.status == BillingDebitStatus.REQUESTED }

    /**
     * Invoice [invoiceId], `DEBITING` or `PAID`, → `SETTLEMENT_FAILED` for [problem]; its payment date is cleared (a
     * reversed debit). Joins the caller's transaction.
     */
    private fun failInvoice(invoiceId: UUID, problem: BillingInvoiceSettlementProblem, now: Instant) {
        val invoice = invoiceRepository.findForUpdate(invoiceId)
            ?.takeIf { it.status == BillingInvoiceStatus.DEBITING || it.status == BillingInvoiceStatus.PAID } ?: return
        invoice.status = BillingInvoiceStatus.SETTLEMENT_FAILED
        invoice.settlementProblem = problem
        invoice.paidAt = null
        invoice.updatedAt = now
    }
}
