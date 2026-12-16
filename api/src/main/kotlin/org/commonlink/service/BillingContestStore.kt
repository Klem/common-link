package org.commonlink.service

import org.commonlink.entity.BillingDebitStatus
import org.commonlink.entity.BillingInvoice
import org.commonlink.entity.BillingInvoiceSettlement
import org.commonlink.entity.BillingInvoiceStatus
import org.commonlink.exception.BillingContestConflictException
import org.commonlink.exception.BillingContestErrorCode
import org.commonlink.exception.NotFoundException
import org.commonlink.repository.BillingDebitRepository
import org.commonlink.repository.BillingInvoiceNoticeRepository
import org.commonlink.repository.BillingInvoiceRepository
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.time.Instant
import java.time.LocalDate
import java.util.UUID

/** A contestation recorded: the invoice, and whether its last debit already left for the bank. */
class BillingContested(val invoice: BillingInvoice, val debitAlreadySent: Boolean)

/** A contestation lifted: the invoice, and whether it was lifted too late for its debit (presented again, notice `RETRY`). */
class BillingContestLifted(val invoice: BillingInvoice, val tooLate: Boolean)

/**
 * The state changes of a curator's contestation (billing sprint F6, plan F), on the model of [BillingDebitStore]: one
 * short transaction per method, the invoice read under a row lock as the first load of the request (the controller
 * passes ids only, so `open-in-view` serves no stale copy), changed only from an allowed state; never an HTTP call here.
 */
@Service
class BillingContestStore(
    private val invoiceRepository: BillingInvoiceRepository,
    private val debitRepository: BillingDebitRepository,
    private val noticeRepository: BillingInvoiceNoticeRepository,
) {

    companion object {
        /** Statuses of an invoice due from the association, hence contestable. */
        val CONTESTABLE = setOf(
            BillingInvoiceStatus.SENT, BillingInvoiceStatus.DEBITING, BillingInvoiceStatus.NOTICE_DUE,
            BillingInvoiceStatus.TRANSFER_DUE, BillingInvoiceStatus.SETTLEMENT_FAILED,
        )
    }

    /**
     * Contests invoice [invoiceId] of association [associationId] on behalf of curator [curatorId]: nothing more is
     * debited, reminded or announced for it until [lift]; a scheduled debit is canceled by the next pass
     * ([BillingContestService.cancelContested]).
     *
     * @throws NotFoundException when the invoice does not exist or belongs to another association.
     * @throws BillingContestConflictException `BILLING_INVOICE_NOT_CONTESTABLE` (not sent yet, or paid),
     *   `BILLING_INVOICE_ALREADY_CONTESTED`.
     */
    @Transactional
    fun contest(associationId: UUID, invoiceId: UUID, curatorId: UUID, now: Instant): BillingContested {
        val invoice = locked(associationId, invoiceId)
        if (invoice.status !in CONTESTABLE) {
            throw BillingContestConflictException(
                BillingContestErrorCode.BILLING_INVOICE_NOT_CONTESTABLE, "Invoice $invoiceId is ${invoice.status}: not contestable",
            )
        }
        if (invoice.contestedAt != null) {
            throw BillingContestConflictException(BillingContestErrorCode.BILLING_INVOICE_ALREADY_CONTESTED, "Invoice $invoiceId is already contested")
        }
        invoice.contestedAt = now
        invoice.contestedBy = curatorId
        invoice.updatedAt = now
        val sent = invoice.status == BillingInvoiceStatus.DEBITING &&
            debitRepository.findByInvoiceIdOrderByCreatedAtAsc(invoiceId).lastOrNull()?.status == BillingDebitStatus.COLLECTED
        return BillingContested(invoice, sent)
    }

    /**
     * Lifts the contestation of invoice [invoiceId] of association [associationId]. A `SENT` invoice announced as a debit
     * whose reminder day ([BillingPeriod.reminderDayOf]) is [today] or past (C8): its debit can no longer be announced
     * in time → presented again through no fault of the association ([BillingDebitStore.retry]: `NOTICE_DUE`, notice
     * `RETRY` without a debit id, since the last debit may already carry a notice; presentation not counted; Julian,
     * 15/12/2026). Otherwise the pass takes it back where it was.
     *
     * @throws NotFoundException when the invoice does not exist or belongs to another association.
     * @throws BillingContestConflictException `BILLING_INVOICE_NOT_CONTESTED`.
     */
    @Transactional
    fun lift(associationId: UUID, invoiceId: UUID, today: LocalDate, now: Instant): BillingContestLifted {
        val invoice = locked(associationId, invoiceId)
        if (invoice.contestedAt == null) {
            throw BillingContestConflictException(BillingContestErrorCode.BILLING_INVOICE_NOT_CONTESTED, "Invoice $invoiceId is not contested")
        }
        invoice.contestedAt = null
        invoice.contestedBy = null
        invoice.updatedAt = now
        val date = invoice.announcedSettlementDate
        val tooLate = invoice.status == BillingInvoiceStatus.SENT &&
            invoice.announcedSettlement == BillingInvoiceSettlement.DIRECT_DEBIT &&
            date != null && !today.isBefore(BillingPeriod.reminderDayOf(date))
        if (tooLate) BillingDebitStore.retry(invoice, null, noticeRepository, now)
        return BillingContestLifted(invoice, tooLate)
    }

    /** Invoice [invoiceId] locked, when it belongs to association [associationId]; otherwise 404. */
    private fun locked(associationId: UUID, invoiceId: UUID): BillingInvoice =
        invoiceRepository.findForUpdate(invoiceId)?.takeIf { it.associationId == associationId }
            ?: throw NotFoundException("Billing invoice not found")
}
