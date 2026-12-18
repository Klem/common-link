package org.commonlink.service

import org.commonlink.entity.BillingDebit
import org.commonlink.entity.BillingDebitStatus
import org.commonlink.entity.BillingInvoice
import org.commonlink.entity.BillingInvoiceNotice
import org.commonlink.entity.BillingInvoiceNoticeKind
import org.commonlink.entity.BillingInvoiceSettlement
import org.commonlink.entity.BillingInvoiceSettlementProblem
import org.commonlink.entity.BillingInvoiceStatus
import org.commonlink.entity.BillingInvoiceTransferReason
import org.commonlink.entity.DirectDebitMandateStatus
import org.commonlink.repository.BillingDebitRepository
import org.commonlink.repository.BillingInvoiceNoticeRepository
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

    /** `declined`, `rejected` or `canceled`: the invoice moved as [BillingDebitApplied.failure] says (F6). */
    FAILED,

    /** `returned` or `refunded`: the invoice moved as [BillingDebitApplied.failure] says (F6). */
    REVERSED,

    /** A Qonto status CommonLink does not know, seen for the first time: nothing changed but an alert is due. */
    UNKNOWN_STATUS,
}

/**
 * The result of [BillingDebitStore.applyCollection].
 *
 * @property change What changed on the debit.
 * @property markedAtQonto Whether the invoice was marked paid at Qonto before (a reversal then needs `unmark_as_paid`).
 * @property failure The meaning of a failure ([BillingDebitChange.FAILED], [BillingDebitChange.REVERSED]), else null.
 * @property invoiceStatus The invoice's status after a failure, or null when the invoice did not move.
 * @property presentation The invoice's presentation after a failure (the one now to announce when `NOTICE_DUE`).
 * @property transferReason Why the invoice became `TRANSFER_DUE`, when it did.
 */
data class BillingDebitApplied(
    val change: BillingDebitChange,
    val markedAtQonto: Boolean = false,
    val failure: BillingDebitFailure? = null,
    val invoiceStatus: BillingInvoiceStatus? = null,
    val presentation: Int? = null,
    val transferReason: BillingInvoiceTransferReason? = null,
) {
    companion object {
        /** Nothing moved. */
        val NONE = BillingDebitApplied(BillingDebitChange.NONE)
    }
}

/**
 * Every state change of a monthly invoice's debit (billing sprints F5 and F6, C78), on the model of
 * [MonthlyInvoiceIssueStore]: one short transaction per method, committed before the caller calls Qonto, never an HTTP
 * call here. The rows are read under a row lock and changed only from the expected status, so that two instances never
 * both act on one debit; each method returns whether it changed something, so that the caller raises an alert once per
 * change.
 *
 * Since F6, a failure moves the invoice as Julian's table says ([BillingDebitFailureClassifier]) and inserts the notice
 * to the association in the same transaction ([BillingInvoiceNotice], C1): at most 3 presentations (the invoice e-mail,
 * a new presentation, a postponement to a 15th), then « À régler par virement ». A debit that fails, or is not
 * presented, through no fault of the association (refused or canceled by Qonto, rejected on CommonLink's side, not
 * created in time, created with another amount) is presented again without counting ([retry], Julian, 15/12/2026):
 * never a transfer for it.
 *
 * Instants come truncated to the microsecond from the callers (PostgreSQL precision).
 */
@Service
class BillingDebitStore(
    private val invoiceRepository: BillingInvoiceRepository,
    private val debitRepository: BillingDebitRepository,
    private val mandateRepository: DirectDebitMandateRepository,
    private val noticeRepository: BillingInvoiceNoticeRepository,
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

        /** The last presentation of an invoice: its failure leaves the invoice to a transfer (decision 7). */
        const val LAST_PRESENTATION = 3

        /** Unpaid statuses from which Qonto showing the invoice paid settles it (a transfer, F6 plan D). */
        private val SETTLED_BY_QONTO_FROM = setOf(
            BillingInvoiceStatus.SENT, BillingInvoiceStatus.NOTICE_DUE, BillingInvoiceStatus.TRANSFER_DUE,
            BillingInvoiceStatus.SETTLEMENT_FAILED,
        )

        /**
         * [invoice] (locked by the caller, announced as a direct debit) to be presented again through no fault of the
         * association (Julian, 15/12/2026): `NOTICE_DUE`, settlement problem cleared, and a
         * [BillingInvoiceNoticeKind.RETRY] notice queued with [noticeRepository] in the caller's transaction (C1), for
         * the invoice's current presentation (not counted: never `TRANSFER_DUE` for it). [debitId] is the failed debit
         * created for this attempt, or null when there is none or when it may already carry a notice (`UNIQUE
         * (debit_id)`). Shared with [BillingContestStore.lift].
         */
        fun retry(invoice: BillingInvoice, debitId: UUID?, noticeRepository: BillingInvoiceNoticeRepository, now: Instant) {
            invoice.status = BillingInvoiceStatus.NOTICE_DUE
            invoice.settlementProblem = null
            invoice.updatedAt = now
            noticeRepository.save(
                BillingInvoiceNotice(
                    id = UUID.randomUUID(), invoiceId = invoice.id, debitId = debitId, kind = BillingInvoiceNoticeKind.RETRY,
                    presentation = invoice.presentation, createdAt = now, updatedAt = now,
                ),
            )
        }
    }

    /**
     * `SENT` invoice [invoiceId] is not debited, before any debit row (no mandate in force, mandate replaced, Qonto
     * invoice not payable): `SETTLEMENT_FAILED` for [problem], by hand.
     *
     * @return false when the invoice is no longer `SENT`.
     */
    @Transactional
    fun failBeforeDebit(invoiceId: UUID, problem: BillingInvoiceSettlementProblem, now: Instant): Boolean {
        val invoice = invoiceRepository.findForUpdate(invoiceId)?.takeIf { it.status == BillingInvoiceStatus.SENT } ?: return false
        invoice.status = BillingInvoiceStatus.SETTLEMENT_FAILED
        invoice.settlementProblem = problem
        invoice.toPayByTransferSince = now
        invoice.updatedAt = now
        return true
    }

    /**
     * `SENT` invoice [invoiceId], announced as a direct debit, whose debit was not created at Qonto before the end of its
     * window (C74), before any debit row: presented again ([retry], no debit id), the presentation not counted.
     *
     * @return false when the invoice is no longer `SENT` or not announced as a direct debit.
     */
    @Transactional
    fun retryBeforeDebit(invoiceId: UUID, now: Instant): Boolean {
        val invoice = invoiceRepository.findForUpdate(invoiceId)
            ?.takeIf { it.status == BillingInvoiceStatus.SENT && it.announcedSettlement == BillingInvoiceSettlement.DIRECT_DEBIT }
            ?: return false
        retry(invoice, null, noticeRepository, now)
        return true
    }

    /**
     * Unpaid invoice [invoiceId] (`SENT`, `NOTICE_DUE`, `TRANSFER_DUE`, `SETTLEMENT_FAILED`) that Qonto shows paid (a
     * transfer matched there or by hand, C77, F6 plan D): `PAID` on [paidAt], nothing to mark at Qonto; its notices still
     * to send are canceled.
     *
     * @return false when the invoice is in none of those statuses (debited, already paid, another instance took it).
     */
    @Transactional
    fun markPaidAtQonto(invoiceId: UUID, paidAt: Instant, now: Instant): Boolean {
        val invoice = invoiceRepository.findForUpdate(invoiceId)?.takeIf { it.status in SETTLED_BY_QONTO_FROM } ?: return false
        settleByQonto(invoice, paidAt, now)
        return true
    }

    /**
     * Writes the debit before the creation call (C78): invoice [invoiceId], still `SENT`, announced as a direct debit and
     * not contested, becomes `DEBITING`, and its debit row is inserted `REQUESTED` with the lease [now].
     *
     * @return the new debit, or null when the invoice is no longer `SENT` (another instance took it) or is contested.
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
            ?.takeIf {
                it.status == BillingInvoiceStatus.SENT && it.announcedSettlement == BillingInvoiceSettlement.DIRECT_DEBIT &&
                    it.contestedAt == null
            }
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
     * `REQUESTED` → `REFUSED` (nothing exists at Qonto: creation refused by Qonto, or none created within the window);
     * its invoice `DEBITING` is presented again ([retry] with this debit's id), the presentation not counted.
     *
     * @return false when the debit is no longer `REQUESTED`.
     */
    @Transactional
    fun markRefused(debitId: UUID, now: Instant): Boolean {
        val debit = requested(debitId) ?: return false
        debit.status = BillingDebitStatus.REFUSED
        debit.claimedAt = null
        debit.updatedAt = now
        retryInvoice(debit, now)
        return true
    }

    /**
     * `REQUESTED` → `CANCELED`: subscription [subscriptionId] was created with an amount other than the invoice's and
     * canceled at Qonto (C79); its invoice is presented again ([retry] with this debit's id), the presentation not counted.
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
        retryInvoice(debit, now)
        return true
    }

    /**
     * `SCHEDULED` debit [debitId], just canceled at Qonto because Qonto shows its invoice paid (a transfer, F6 plan D):
     * the debit → `CANCELED` (never followed again, so its `canceled` collection is never read as a rejection), its
     * invoice `DEBITING` → `PAID` on [paidAt] (nothing to mark at Qonto), its notices still to send canceled.
     *
     * @return false when the debit is no longer `SCHEDULED` or its invoice no longer `DEBITING`.
     */
    @Transactional
    fun cancelForTransfer(debitId: UUID, paidAt: Instant, now: Instant): Boolean {
        val debit = debitRepository.findForUpdate(debitId)?.takeIf { it.status == BillingDebitStatus.SCHEDULED } ?: return false
        val invoice = invoiceRepository.findForUpdate(debit.invoiceId)?.takeIf { it.status == BillingInvoiceStatus.DEBITING } ?: return false
        cancelled(debit, now)
        settleByQonto(invoice, paidAt, now)
        return true
    }

    /**
     * `SCHEDULED` debit [debitId], just canceled at Qonto because its mandate was revoked (F6 bis, plan D): the debit →
     * `CANCELED` (never followed again), its invoice `DEBITING` → `TRANSFER_DUE` (`MANDATE_REVOKED`, no notice: e-mail 7
     * lists it).
     *
     * @return false when the debit is no longer `SCHEDULED` or its invoice no longer `DEBITING`.
     */
    @Transactional
    fun cancelForRevocation(debitId: UUID, now: Instant): Boolean {
        val debit = debitRepository.findForUpdate(debitId)?.takeIf { it.status == BillingDebitStatus.SCHEDULED } ?: return false
        val invoice = invoiceRepository.findForUpdate(debit.invoiceId)?.takeIf { it.status == BillingInvoiceStatus.DEBITING } ?: return false
        cancelled(debit, now)
        toTransfer(invoice, debit, BillingInvoiceTransferReason.MANDATE_REVOKED, notice = false, now)
        invoice.updatedAt = now
        return true
    }

    /**
     * `SCHEDULED` debit [debitId], just canceled at Qonto because a curator contests its invoice (F6 plan F): the debit →
     * `CANCELED`, its invoice `DEBITING` → `SENT` (same presentation and date; nothing more until the contestation is
     * lifted, [BillingContestService.lift]).
     *
     * @return false when the debit is no longer `SCHEDULED` or its invoice no longer `DEBITING`.
     */
    @Transactional
    fun cancelForContest(debitId: UUID, now: Instant): Boolean {
        val debit = debitRepository.findForUpdate(debitId)?.takeIf { it.status == BillingDebitStatus.SCHEDULED } ?: return false
        val invoice = invoiceRepository.findForUpdate(debit.invoiceId)?.takeIf { it.status == BillingInvoiceStatus.DEBITING } ?: return false
        cancelled(debit, now)
        invoice.status = BillingInvoiceStatus.SENT
        invoice.updatedAt = now
        return true
    }

    /**
     * Applies the re-read [collection] of debit [debitId] (C81), only when it moves the debit forward: a repeated
     * re-read changes nothing but [BillingDebit.followedAt]. Qonto's status, reason group and code are kept as text.
     * When the collection was presented to the bank (`on_hold`, `completed`, `rejected`, `returned`, `refunded`), the
     * mandate's `last_debit_presented_at` becomes at least the start (Paris) of the debit date, never moved back.
     *
     * A failure (`declined`, `rejected`, `canceled`, `returned`, `refunded`) is classified
     * ([BillingDebitFailureClassifier]) and moves an invoice still `DEBITING` or `PAID` (F6):
     * - refused by the bank, or refunded while a mandate is in force: next presentation (`NOTICE_DUE`, notice `REFUSED`,
     *   `REFUNDED` or `POSTPONED`); after the 3rd, `TRANSFER_DUE` (`POSTPONEMENT_FAILED`) with a `TRANSFER` notice;
     * - refunded without a mandate in force: `TRANSFER_DUE` (`REFUND_WITHOUT_MANDATE`), no invoice notice (e-mail 6 B
     *   removed by Julian on 15/12/2026: the invoice is taken up by the next mandate signed; finances@ is alerted);
     * - mandate revoked or blocked: `TRANSFER_DUE` (`MANDATE_REVOKED`), no invoice notice (the mandate, canceled at
     *   Qonto by the next pass, sends e-mail 7: [BillingRevocationService], F6 bis);
     * - rejected for a reason on CommonLink's side, or declined or canceled by Qonto: presented again ([retry], notice
     *   `RETRY`), the presentation not counted, never a transfer (Julian, 15/12/2026);
     * - refunded as unauthorized (MD01): `SETTLEMENT_FAILED` (`DEBIT_REVERSED`), handled by hand, the presentation not
     *   counted.
     * The invoice's payment date is cleared; [BillingInvoice.qontoMarkedPaidAt] stays until the invoice is marked unpaid
     * at Qonto.
     *
     * @return what changed (see [BillingDebitApplied]).
     */
    @Transactional
    fun applyCollection(debitId: UUID, collection: QontoDirectDebitCollection, now: Instant): BillingDebitApplied {
        val debit = debitRepository.findForUpdate(debitId)?.takeIf { it.status in FOLLOWED } ?: return BillingDebitApplied.NONE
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
        return when {
            status == "on_hold" && before == BillingDebitStatus.SCHEDULED -> {
                debit.status = BillingDebitStatus.COLLECTED
                BillingDebitApplied(BillingDebitChange.COLLECTED, markedAtQonto)
            }
            status == "completed" && before != BillingDebitStatus.SETTLED -> {
                debit.status = BillingDebitStatus.SETTLED
                debit.settledAt = now
                if (invoice.status == BillingInvoiceStatus.DEBITING) {
                    invoice.status = BillingInvoiceStatus.PAID
                    invoice.paidAt = now
                    invoice.updatedAt = now
                }
                BillingDebitApplied(BillingDebitChange.SETTLED, markedAtQonto)
            }
            status in FAILED && before != BillingDebitStatus.SETTLED -> {
                debit.status = BillingDebitStatus.FAILED
                debit.failedAt = now
                failed(BillingDebitChange.FAILED, invoice, debit, status, markedAtQonto, now)
            }
            status in REVERSED -> {
                debit.status = BillingDebitStatus.REVERSED
                debit.failedAt = now
                failed(BillingDebitChange.REVERSED, invoice, debit, status, markedAtQonto, now)
            }
            status !in KNOWN && newStatus -> BillingDebitApplied(BillingDebitChange.UNKNOWN_STATUS, markedAtQonto)
            else -> BillingDebitApplied(BillingDebitChange.NONE, markedAtQonto)
        }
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

    /**
     * Records that invoice [invoiceId], no longer `PAID` (a reversed debit), is unpaid again at Qonto (F6 plan E):
     * [BillingInvoice.qontoMarkedPaidAt] cleared, so that the transfer re-read reads it again.
     *
     * @return false when the invoice is `PAID` again or was not marked.
     */
    @Transactional
    fun clearQontoPaid(invoiceId: UUID, now: Instant): Boolean {
        val invoice = invoiceRepository.findForUpdate(invoiceId)
            ?.takeIf { it.status != BillingInvoiceStatus.PAID && it.qontoMarkedPaidAt != null } ?: return false
        invoice.qontoMarkedPaidAt = null
        invoice.updatedAt = now
        return true
    }

    /** Records the re-read of invoice [invoiceId] at Qonto looking for a transfer (C6), whatever its outcome. */
    @Transactional
    fun markCheckedAtQonto(invoiceId: UUID, now: Instant) {
        val invoice = invoiceRepository.findForUpdate(invoiceId) ?: return
        invoice.qontoCheckedAt = now
        invoice.updatedAt = now
    }

    /** Debit [debitId] locked, when still `REQUESTED`. */
    private fun requested(debitId: UUID): BillingDebit? =
        debitRepository.findForUpdate(debitId)?.takeIf { it.status == BillingDebitStatus.REQUESTED }

    /** [debit] canceled by CommonLink at Qonto: `CANCELED`, never followed again. Joins the caller's transaction. */
    private fun cancelled(debit: BillingDebit, now: Instant) {
        debit.status = BillingDebitStatus.CANCELED
        debit.claimedAt = null
        debit.updatedAt = now
    }

    /** [invoice] → `PAID` on [paidAt] because Qonto shows it paid; its notices still to send canceled. */
    private fun settleByQonto(invoice: BillingInvoice, paidAt: Instant, now: Instant) {
        invoice.status = BillingInvoiceStatus.PAID
        invoice.paidAt = paidAt
        invoice.qontoMarkedPaidAt = now
        invoice.settlementProblem = null
        invoice.transferReason = null
        invoice.updatedAt = now
        noticeRepository.cancelPending(invoice.id, now)
    }

    /**
     * The failure of [debit] (Qonto [status]) applied to [invoice] (see [applyCollection]); the invoice moves only when
     * still `DEBITING` or `PAID`.
     */
    private fun failed(
        change: BillingDebitChange,
        invoice: BillingInvoice,
        debit: BillingDebit,
        status: String,
        markedAtQonto: Boolean,
        now: Instant,
    ): BillingDebitApplied {
        val failure = BillingDebitFailureClassifier.classify(status, debit.statusReasonCode, debit.statusReasonGroup)
        if (invoice.status != BillingInvoiceStatus.DEBITING && invoice.status != BillingInvoiceStatus.PAID) {
            return BillingDebitApplied(change, markedAtQonto, failure)
        }
        invoice.paidAt = null
        invoice.updatedAt = now
        when (failure) {
            BillingDebitFailure.OUR_SIDE, BillingDebitFailure.QONTO_DECLINED -> retry(invoice, debit.id, noticeRepository, now)
            BillingDebitFailure.UNAUTHORIZED_REFUND -> toManual(invoice, BillingInvoiceSettlementProblem.DEBIT_REVERSED, now)
            BillingDebitFailure.REVOCATION -> toTransfer(invoice, debit, BillingInvoiceTransferReason.MANDATE_REVOKED, notice = false, now)
            BillingDebitFailure.REFUSED -> nextPresentation(invoice, debit, BillingInvoiceNoticeKind.REFUSED, now)
            BillingDebitFailure.REFUNDED ->
                if (mandateInForce(invoice.associationId)) {
                    nextPresentation(invoice, debit, BillingInvoiceNoticeKind.REFUNDED, now)
                } else {
                    toTransfer(invoice, debit, BillingInvoiceTransferReason.REFUND_WITHOUT_MANDATE, notice = false, now)
                }
        }
        return BillingDebitApplied(change, markedAtQonto, failure, invoice.status, invoice.presentation.toInt(), invoice.transferReason)
    }

    /** [invoice] handled by hand for [problem] from [now] (the date the curator card reads, V124). */
    private fun toManual(invoice: BillingInvoice, problem: BillingInvoiceSettlementProblem, now: Instant) {
        invoice.status = BillingInvoiceStatus.SETTLEMENT_FAILED
        invoice.settlementProblem = problem
        invoice.toPayByTransferSince = now
    }

    /**
     * [invoice] to be presented once more after [debit] failed: the next presentation, announced by a notice of [kind]
     * (`POSTPONED` for the 3rd); after the last one, to be paid by transfer.
     */
    private fun nextPresentation(invoice: BillingInvoice, debit: BillingDebit, kind: BillingInvoiceNoticeKind, now: Instant) {
        if (invoice.presentation >= LAST_PRESENTATION) {
            toTransfer(invoice, debit, BillingInvoiceTransferReason.POSTPONEMENT_FAILED, notice = true, now)
            return
        }
        invoice.presentation = (invoice.presentation + 1).toShort()
        invoice.status = BillingInvoiceStatus.NOTICE_DUE
        invoice.settlementProblem = null
        val noticeKind = if (invoice.presentation.toInt() == LAST_PRESENTATION) BillingInvoiceNoticeKind.POSTPONED else kind
        insertNotice(invoice, debit, noticeKind, now)
    }

    /** [invoice] to be paid by transfer for [reason] from [now] (V124); e-mail 6 queued when [notice]. */
    private fun toTransfer(invoice: BillingInvoice, debit: BillingDebit, reason: BillingInvoiceTransferReason, notice: Boolean, now: Instant) {
        invoice.status = BillingInvoiceStatus.TRANSFER_DUE
        invoice.transferReason = reason
        invoice.settlementProblem = null
        invoice.toPayByTransferSince = now
        if (notice) insertNotice(invoice, debit, BillingInvoiceNoticeKind.TRANSFER, now)
    }

    /** Queues the notice of [kind] after [debit] failed, in the caller's transaction (C1). */
    private fun insertNotice(invoice: BillingInvoice, debit: BillingDebit, kind: BillingInvoiceNoticeKind, now: Instant) {
        noticeRepository.save(
            BillingInvoiceNotice(
                id = UUID.randomUUID(), invoiceId = invoice.id, debitId = debit.id, kind = kind,
                presentation = invoice.presentation, createdAt = now, updatedAt = now,
            ),
        )
    }

    /** Whether association [associationId] has an approved mandate (the notice step re-reads it before the e-mail). */
    private fun mandateInForce(associationId: UUID): Boolean =
        mandateRepository.findFirstByAssociationIdAndStatusIn(associationId, listOf(DirectDebitMandateStatus.APPROVED)) != null

    /**
     * The invoice of [debit], never presented to the bank (refused by Qonto, not created in time, another amount),
     * presented again when still `DEBITING` or `PAID` ([retry] with [debit]'s id); its payment date is cleared. Joins the
     * caller's transaction.
     */
    private fun retryInvoice(debit: BillingDebit, now: Instant) {
        val invoice = invoiceRepository.findForUpdate(debit.invoiceId)
            ?.takeIf { it.status == BillingInvoiceStatus.DEBITING || it.status == BillingInvoiceStatus.PAID } ?: return
        invoice.paidAt = null
        retry(invoice, debit.id, noticeRepository, now)
    }
}
