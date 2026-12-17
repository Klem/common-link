package org.commonlink.service

import org.commonlink.entity.BillingInvoice
import org.commonlink.entity.BillingInvoiceSettlement
import org.commonlink.entity.BillingInvoiceStatus
import org.commonlink.repository.BillingInvoiceRepository
import org.springframework.stereotype.Component
import org.springframework.transaction.annotation.Transactional
import java.time.LocalDate
import java.util.UUID

/**
 * What an association still owes, in one place for its readers, so that they never disagree. Database only.
 *
 * - **« À régler par virement »** (billing sprint F8, [hasInvoiceToPayByTransfer], [invoicesToPayByTransfer]): read by
 *   the Billing screen's summary ([AssociationBillingService.summary]), the « Mandat de prélèvement » tab
 *   ([DirectDebitMandateStandingService.stateFor], sentence J3 after a revocation), and the condition of a suspension for
 *   non-payment ([BillingSuspensionStore.suspend], unchanged by Julian's answers of 17/12/2026).
 * - **Due under a suspension for non-payment** (Julian's answers of 17/12/2026, plan step C; [isDue], [invoicesDue],
 *   [dueInvoicesDebitOn]): the invoices to pay by transfer, plus the invoices taken up on a new direct debit mandate
 *   ([BillingNewMandateStore.takeUp], `announced_mandate_id` set and never cleared) and not paid yet. A suspension is
 *   lifted automatically only when none is left ([BillingSuspensionStore.liftAutomatically]); the suspension e-mail
 *   lists them ([BillingSuspensionNoticeService]); the association's banner reads their debit date.
 */
@Component
class BillingTransferDueReader(
    private val invoiceRepository: BillingInvoiceRepository,
) {
    companion object {
        /**
         * The statuses an invoice due under a suspension may be in ([isDue]): those of an invoice sent and not paid
         * (a taken-up invoice goes `NOTICE_DUE`, then `SENT` once announced, `DEBITING`, and may fail again into
         * `NOTICE_DUE`, `TRANSFER_DUE` or `SETTLEMENT_FAILED`).
         */
        val DUE_CANDIDATE_STATUSES: Set<BillingInvoiceStatus> = setOf(
            BillingInvoiceStatus.SENT,
            BillingInvoiceStatus.DEBITING,
            BillingInvoiceStatus.NOTICE_DUE,
            BillingInvoiceStatus.TRANSFER_DUE,
            BillingInvoiceStatus.SETTLEMENT_FAILED,
        )

        /** The statuses whose [BillingInvoice.announcedSettlementDate] is the debit announced to the association. */
        private val ANNOUNCED_DEBIT_STATUSES = setOf(BillingInvoiceStatus.SENT, BillingInvoiceStatus.DEBITING)

        /**
         * Whether [invoice] was taken up on a new direct debit mandate and is still owed: `announced_mandate_id` set, not
         * contested, not `PAID`, and not an invoice Qonto no longer holds as payable
         * ([BillingInvoiceDisplay.HIDDEN_SETTLEMENT_PROBLEM]: nothing is due, and the association never sees it).
         */
        fun isTakenUpUnpaid(invoice: BillingInvoice): Boolean =
            invoice.announcedMandateId != null &&
                invoice.contestedAt == null &&
                invoice.status != BillingInvoiceStatus.PAID &&
                !(invoice.status == BillingInvoiceStatus.SETTLEMENT_FAILED &&
                    invoice.settlementProblem == BillingInvoiceDisplay.HIDDEN_SETTLEMENT_PROBLEM)

        /**
         * Whether [invoice] is due under a suspension for non-payment: « à régler par virement »
         * ([BillingInvoiceDisplay.isToPayByTransfer]) or taken up on a new mandate and not paid ([isTakenUpUnpaid]). A
         * contested invoice never is.
         */
        fun isDue(invoice: BillingInvoice): Boolean = BillingInvoiceDisplay.isToPayByTransfer(invoice) || isTakenUpUnpaid(invoice)

        /**
         * The debit date announced for the invoices of [due] taken up on a new mandate and waiting for their debit (not
         * to pay by transfer), when they all have the same one: an invoice `SENT` or `DEBITING` as a direct debit has its
         * [BillingInvoice.announcedSettlementDate]; any other (`NOTICE_DUE`: not announced yet, its stored date is the
         * one of an earlier presentation) has none. Null when there is no such invoice, one has no date, or the dates
         * differ.
         */
        fun debitOn(due: List<BillingInvoice>): LocalDate? {
            val waiting = due.filter { isTakenUpUnpaid(it) && !BillingInvoiceDisplay.isToPayByTransfer(it) }
            if (waiting.isEmpty()) return null
            return waiting.map { invoice ->
                invoice.announcedSettlementDate?.takeIf {
                    invoice.status in ANNOUNCED_DEBIT_STATUSES && invoice.announcedSettlement == BillingInvoiceSettlement.DIRECT_DEBIT
                }
            }.toSet().singleOrNull()
        }
    }

    /**
     * Whether association [associationId] has an uncontested invoice to pay by transfer: [BillingInvoiceDisplay.isToPayByTransfer]
     * on its candidates ([BillingInvoiceDisplay.TRANSFER_CANDIDATE_STATUSES]), a dozen rows a year at most.
     */
    @Transactional(readOnly = true)
    fun hasInvoiceToPayByTransfer(associationId: UUID): Boolean = invoicesToPayByTransfer(associationId).isNotEmpty()

    /**
     * The uncontested invoices of association [associationId] to pay by transfer, oldest month first, by the rule of
     * [hasInvoiceToPayByTransfer]: the invoices a suspension for non-payment is decided on (billing sprint part 2, point
     * 4), named in its compliance journal entry.
     */
    @Transactional(readOnly = true)
    fun invoicesToPayByTransfer(associationId: UUID): List<BillingInvoice> =
        invoiceRepository
            .findByAssociationIdAndStatusInAndContestedAtIsNullOrderByPeriodMonthAsc(associationId, BillingInvoiceDisplay.TRANSFER_CANDIDATE_STATUSES)
            .filter { BillingInvoiceDisplay.isToPayByTransfer(it) }

    /**
     * The invoices of association [associationId] due under a suspension for non-payment ([isDue]), oldest month first:
     * the ones the suspension e-mail lists, and the ones whose payment the automatic lifting waits for.
     */
    @Transactional(readOnly = true)
    fun invoicesDue(associationId: UUID): List<BillingInvoice> =
        invoiceRepository
            .findByAssociationIdAndStatusInAndContestedAtIsNullOrderByPeriodMonthAsc(associationId, DUE_CANDIDATE_STATUSES)
            .filter { isDue(it) }

    /** Whether association [associationId] has an invoice due under a suspension for non-payment ([invoicesDue]). */
    @Transactional(readOnly = true)
    fun hasInvoiceDue(associationId: UUID): Boolean = invoicesDue(associationId).isNotEmpty()

    /**
     * The single debit date announced for the invoices of association [associationId] taken up on a new mandate and
     * waiting for their debit ([debitOn] on [invoicesDue]); null when there is none, one is not announced yet, or the
     * dates differ. Read by the association's banner only while a suspension for non-payment is in force
     * (`dueInvoicesDebitOn` of the Billing summary and of the mandate tab).
     */
    @Transactional(readOnly = true)
    fun dueInvoicesDebitOn(associationId: UUID): LocalDate? = debitOn(invoicesDue(associationId))
}
