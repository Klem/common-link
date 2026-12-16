package org.commonlink.service

import org.commonlink.dto.BillingInvoiceDisplayStatus
import org.commonlink.entity.BillingDebit
import org.commonlink.entity.BillingDebitStatus
import org.commonlink.entity.BillingInvoice
import org.commonlink.entity.BillingInvoiceNotice
import org.commonlink.entity.BillingInvoiceNoticeKind
import org.commonlink.entity.BillingInvoiceSettlementProblem
import org.commonlink.entity.BillingInvoiceSettlement
import org.commonlink.entity.BillingInvoiceStatus
import java.time.Instant
import java.time.LocalDate

/**
 * What the association reads about one invoice on its Billing screen (billing sprint F8): a [status] and, for some, a
 * [date]. Never stored: computed by [of] at each read, from the database only.
 *
 * @property status The status shown.
 * @property date The date of the status (settlement day, debit date); null for the statuses without one.
 */
data class BillingInvoiceDisplay(val status: BillingInvoiceDisplayStatus, val date: LocalDate?) {

    companion object {
        /**
         * The invoice statuses the association sees: sent to it and not blocked. Never `CALCULATED`, `ISSUING`, `ISSUED`
         * (not sent yet) nor `BLOCKED` (never sent). The single filter of the list, the detail, the PDF and the summary.
         */
        val VISIBLE_STATUSES: Set<BillingInvoiceStatus> = setOf(
            BillingInvoiceStatus.SENT,
            BillingInvoiceStatus.DEBITING,
            BillingInvoiceStatus.NOTICE_DUE,
            BillingInvoiceStatus.TRANSFER_DUE,
            BillingInvoiceStatus.PAID,
            BillingInvoiceStatus.SETTLEMENT_FAILED,
        )

        /**
         * The settlement problem whose invoice the association never sees, whatever its status: an invoice Qonto no longer
         * holds as payable (canceled or credited there) is not due (Klem, 15/12/2026). The second filter of the list, the
         * detail and the PDF, with [VISIBLE_STATUSES].
         */
        val HIDDEN_SETTLEMENT_PROBLEM: BillingInvoiceSettlementProblem = BillingInvoiceSettlementProblem.QONTO_INVOICE_NOT_PAYABLE

        /** The statuses whose invoice may be « À régler par virement » ([isToPayByTransfer]): its candidates. */
        val TRANSFER_CANDIDATE_STATUSES: Set<BillingInvoiceStatus> = setOf(
            BillingInvoiceStatus.SENT,
            BillingInvoiceStatus.TRANSFER_DUE,
            BillingInvoiceStatus.SETTLEMENT_FAILED,
        )

        /**
         * The last day [invoice] may still be paid early by transfer, when its debit was postponed by e-mail 5 (a sent
         * `POSTPONED` notice for its announced date, which gave the association this very deadline,
         * [BillingPeriod.transferDeadlineOf]) and that day is not past on [today]; null otherwise (a `RETRY` announces no
         * transfer). The Billing screen then shows « Régler plus tôt par virement » with our bank details (Klem,
         * 16/12/2026, so that the screen holds what e-mail 5 promises; maquette 6, J4).
         *
         * @param notices The invoice's notices, as for [of].
         */
        fun earlyTransferDeadline(invoice: BillingInvoice, notices: List<BillingInvoiceNotice>, today: LocalDate): LocalDate? {
            if (invoice.status != BillingInvoiceStatus.SENT || invoice.contestedAt != null) return null
            val date = invoice.announcedSettlementDate ?: return null
            val notice = notices.lastOrNull { it.sentAt != null && it.canceledAt == null && it.collectionDate == date }
            if (notice?.kind != BillingInvoiceNoticeKind.POSTPONED) return null
            return BillingPeriod.transferDeadlineOf(date).takeIf { !today.isAfter(it) }
        }

        /** Debit statuses of a debit not sent to the bank yet. */
        private val NOT_SENT_DEBITS = setOf(BillingDebitStatus.REQUESTED, BillingDebitStatus.SCHEDULED)

        /**
         * The settlement problems of a `SETTLEMENT_FAILED` invoice the association pays by transfer (Julian, 15/12/2026):
         * a refund contested as unauthorized (MD01), or no mandate in force to debit it (none, or one never notified).
         * Never [HIDDEN_SETTLEMENT_PROBLEM].
         */
        private val TRANSFER_SETTLEMENT_PROBLEMS = setOf(
            BillingInvoiceSettlementProblem.DEBIT_REVERSED,
            BillingInvoiceSettlementProblem.NO_MANDATE_IN_FORCE,
            BillingInvoiceSettlementProblem.MANDATE_REPLACED,
        )

        /**
         * Whether [invoice] shows « À régler par virement »: not paid, not contested, and `TRANSFER_DUE`, `SENT` as a
         * transfer invoice, or `SETTLEMENT_FAILED` for a refund contested as unauthorized (MD01) or for want of a mandate
         * in force ([TRANSFER_SETTLEMENT_PROBLEMS]). Depends on the invoice alone (no debit, no notice), so that the
         * summary reads it without loading them; [of] uses it too.
         *
         * Julian's rule of 15/12/2026 (question Q1 of F8 part 1): a debit refused by Qonto or rejected because of an error
         * on CommonLink's side follows the normal path (a new presentation, notice `RETRY`) and never asks for a
         * transfer; such an invoice is never `SETTLEMENT_FAILED`. An invoice Qonto no longer holds as payable is hidden
         * from the screen ([HIDDEN_SETTLEMENT_PROBLEM]): it must not raise the summary's flag nor show our bank details.
         */
        fun isToPayByTransfer(invoice: BillingInvoice): Boolean {
            if (invoice.status == BillingInvoiceStatus.PAID || invoice.contestedAt != null) return false
            return when (invoice.status) {
                BillingInvoiceStatus.TRANSFER_DUE -> true
                BillingInvoiceStatus.SENT -> invoice.announcedSettlement == BillingInvoiceSettlement.TRANSFER
                BillingInvoiceStatus.SETTLEMENT_FAILED -> invoice.settlementProblem in TRANSFER_SETTLEMENT_PROBLEMS
                else -> false
            }
        }

        /**
         * Since when [invoice] is « à régler par virement » (billing sprint part 2, point 4, B4a; shown on the curator
         * card): null unless [isToPayByTransfer]; a transfer invoice (`SENT`) since its e-mail ([BillingInvoice.sentAt]);
         * otherwise since it entered `TRANSFER_DUE` or `SETTLEMENT_FAILED` ([BillingInvoice.toPayByTransferSince], null
         * when that happened before V124).
         */
        fun toPayByTransferSince(invoice: BillingInvoice): Instant? = when {
            !isToPayByTransfer(invoice) -> null
            invoice.status == BillingInvoiceStatus.SENT -> invoice.sentAt
            else -> invoice.toPayByTransferSince
        }

        /**
         * What the association reads about [invoice] on [today] (Europe/Paris), in this order:
         * 1. `PAID` → [BillingInvoiceDisplayStatus.SETTLED], dated the Paris day of [BillingInvoice.paidAt];
         * 2. contested → [BillingInvoiceDisplayStatus.CONTESTED];
         * 3. [isToPayByTransfer] → [BillingInvoiceDisplayStatus.TO_PAY_BY_TRANSFER];
         * 4. `NOTICE_DUE` → [BillingInvoiceDisplayStatus.POSTPONED] without a date when its pending notice (the last one
         *    neither sent nor canceled) is a `RETRY` (« Reporté au prochain prélèvement »: not the association's doing);
         *    otherwise [BillingInvoiceDisplayStatus.REFUNDED] when [lastDebit] is `REVERSED`, else
         *    [BillingInvoiceDisplayStatus.REFUSED] (provisional proposal Q2);
         * 5. `DEBITING` whose [lastDebit] already left for the bank (`COLLECTED`, or any debit status once its date is
         *    reached, except one not created yet before its date) → [BillingInvoiceDisplayStatus.DEBIT_SENT], dated the
         *    debit's collection date;
         * 6. `SENT` (as a debit), or `DEBITING` before its debit date → the debit announced on
         *    [BillingInvoice.announcedSettlementDate]: [BillingInvoiceDisplayStatus.REFUSED_RETRY],
         *    [BillingInvoiceDisplayStatus.REFUNDED_RETRY] or [BillingInvoiceDisplayStatus.POSTPONED] (a `POSTPONED` or
         *    `RETRY` notice) when the last notice sent and not canceled for that date says so, else
         *    [BillingInvoiceDisplayStatus.DEBIT_SCHEDULED].
         *
         * Total: any combination gives a status (never throws on a reader's row). An invoice outside
         * [VISIBLE_STATUSES] is never passed (filtered by the queries); it would read as a scheduled debit.
         *
         * @param lastDebit The invoice's most recent debit, or null.
         * @param notices The invoice's notices not canceled, oldest first (sent ones and the one still to send; canceled
         *    ones are ignored here anyway).
         * @param today Today's date in Europe/Paris.
         */
        fun of(
            invoice: BillingInvoice,
            lastDebit: BillingDebit?,
            notices: List<BillingInvoiceNotice>,
            today: LocalDate,
        ): BillingInvoiceDisplay {
            if (invoice.status == BillingInvoiceStatus.PAID) {
                return BillingInvoiceDisplay(BillingInvoiceDisplayStatus.SETTLED, invoice.paidAt?.let { BillingPeriod.dayOf(it) })
            }
            if (invoice.contestedAt != null) return BillingInvoiceDisplay(BillingInvoiceDisplayStatus.CONTESTED, null)
            if (isToPayByTransfer(invoice)) return BillingInvoiceDisplay(BillingInvoiceDisplayStatus.TO_PAY_BY_TRANSFER, null)
            if (invoice.status == BillingInvoiceStatus.NOTICE_DUE) {
                val pending = notices.lastOrNull { it.sentAt == null && it.canceledAt == null }
                // Provisional proposal Q2: the reason of the last debit's failure, without a date (not announced yet);
                // a retry through no fault of the association reads « Reporté au prochain prélèvement ».
                val status = if (pending?.kind == BillingInvoiceNoticeKind.RETRY) {
                    BillingInvoiceDisplayStatus.POSTPONED
                } else if (lastDebit?.status == BillingDebitStatus.REVERSED) {
                    BillingInvoiceDisplayStatus.REFUNDED
                } else {
                    BillingInvoiceDisplayStatus.REFUSED
                }
                return BillingInvoiceDisplay(status, null)
            }
            if (invoice.status == BillingInvoiceStatus.DEBITING && lastDebit != null && debitSent(lastDebit, today)) {
                return BillingInvoiceDisplay(BillingInvoiceDisplayStatus.DEBIT_SENT, lastDebit.collectionDate)
            }
            return announced(invoice, notices)
        }

        /** Whether [debit] has left for the bank on [today]: collected, or its date reached unless not created yet. */
        private fun debitSent(debit: BillingDebit, today: LocalDate): Boolean =
            debit.status == BillingDebitStatus.COLLECTED ||
                !(debit.status in NOT_SENT_DEBITS && today.isBefore(debit.collectionDate))

        /**
         * The debit announced on [BillingInvoice.announcedSettlementDate], qualified by the last notice sent and not
         * canceled for that very date (a notice for an earlier date is about an earlier presentation).
         */
        private fun announced(invoice: BillingInvoice, notices: List<BillingInvoiceNotice>): BillingInvoiceDisplay {
            val date = invoice.announcedSettlementDate
            val notice = date?.let { d ->
                notices.lastOrNull { it.sentAt != null && it.canceledAt == null && it.collectionDate == d }
            }
            val status = when (notice?.kind) {
                BillingInvoiceNoticeKind.REFUSED -> BillingInvoiceDisplayStatus.REFUSED_RETRY
                BillingInvoiceNoticeKind.REFUNDED -> BillingInvoiceDisplayStatus.REFUNDED_RETRY
                BillingInvoiceNoticeKind.POSTPONED, BillingInvoiceNoticeKind.RETRY -> BillingInvoiceDisplayStatus.POSTPONED
                BillingInvoiceNoticeKind.TRANSFER, null -> BillingInvoiceDisplayStatus.DEBIT_SCHEDULED
            }
            return BillingInvoiceDisplay(status, date)
        }
    }
}
