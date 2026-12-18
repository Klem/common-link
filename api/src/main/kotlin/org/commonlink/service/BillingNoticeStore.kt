package org.commonlink.service

import org.commonlink.entity.BillingInvoiceNotice
import org.commonlink.entity.BillingInvoiceNoticeKind
import org.commonlink.entity.BillingInvoiceSettlementProblem
import org.commonlink.entity.BillingInvoiceStatus
import org.commonlink.entity.BillingInvoiceTransferReason
import org.commonlink.repository.BillingInvoiceNoticeRepository
import org.commonlink.repository.BillingInvoiceRepository
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.time.Instant
import java.time.LocalDate
import java.util.UUID

/**
 * Every state change of a notice to an association after a failed debit (billing sprint F6, [BillingInvoiceNotice]), on
 * the model of [BillingDebitStore]: one short transaction per method, never an HTTP call nor an e-mail here; rows read
 * under a row lock and changed only from the expected state. The e-mail leaves between [claim] and [markSent] (at least
 * once, as the reminders: an instance stopped between the SMTP sending and [markSent] sends it again after the lease,
 * with the same date, C5).
 */
@Service
class BillingNoticeStore(
    private val noticeRepository: BillingInvoiceNoticeRepository,
    private val invoiceRepository: BillingInvoiceRepository,
) {

    /**
     * Takes notice [noticeId], neither sent nor canceled, whose lease ended before [cutoff]: the lease becomes [now].
     *
     * @return false while another instance holds a lease, or once it is sent or canceled.
     */
    @Transactional
    fun claim(noticeId: UUID, now: Instant, cutoff: Instant): Boolean = noticeRepository.claim(noticeId, now, cutoff) == 1

    /** Releases the lease of notice [noticeId] still to send: retried at the next pass. */
    @Transactional
    fun release(noticeId: UUID, now: Instant) {
        val notice = pending(noticeId) ?: return
        notice.claimedAt = null
        notice.updatedAt = now
    }

    /** Fixes the announced [date] of notice [noticeId] before its e-mail leaves (C5). */
    @Transactional
    fun fixDate(noticeId: UUID, date: LocalDate, now: Instant) {
        val notice = pending(noticeId) ?: return
        notice.collectionDate = date
        notice.updatedAt = now
    }

    /**
     * Records that the e-mail of notice [noticeId] left at [now]. A notice of a presentation announced [date]: its invoice,
     * still `NOTICE_DUE`, becomes `SENT` with that date as [org.commonlink.entity.BillingInvoice.announcedSettlementDate]
     * and [now] as [org.commonlink.entity.BillingInvoice.noticeSentAt]; the debit pass then reminds it 5 days before and
     * creates its debit in the window, as for the 1st presentation.
     *
     * @return false when the notice was already sent or canceled.
     */
    @Transactional
    fun markSent(noticeId: UUID, date: LocalDate?, now: Instant): Boolean {
        val notice = pending(noticeId) ?: return false
        notice.sentAt = now
        notice.claimedAt = null
        notice.updatedAt = now
        if (notice.kind == BillingInvoiceNoticeKind.TRANSFER) return true
        notice.collectionDate = date!!
        val invoice = invoiceRepository.findForUpdate(notice.invoiceId)?.takeIf { it.status == BillingInvoiceStatus.NOTICE_DUE } ?: return true
        invoice.status = BillingInvoiceStatus.SENT
        invoice.announcedSettlementDate = date
        invoice.noticeSentAt = now
        invoice.updatedAt = now
        return true
    }

    /** Cancels notice [noticeId], useless now (its invoice is no longer waiting for it). */
    @Transactional
    fun cancel(noticeId: UUID, now: Instant) {
        val notice = pending(noticeId) ?: return
        canceled(notice, now)
    }

    /**
     * No mandate in force for the presentation notice [noticeId] announces: the notice is canceled and its invoice
     * `NOTICE_DUE` → `TRANSFER_DUE` (`NO_MANDATE_IN_FORCE`).
     *
     * @return false when the notice is no longer pending or its invoice no longer `NOTICE_DUE`.
     */
    @Transactional
    fun noMandate(noticeId: UUID, now: Instant): Boolean {
        val notice = pending(noticeId) ?: return false
        val invoice = invoiceRepository.findForUpdate(notice.invoiceId)?.takeIf { it.status == BillingInvoiceStatus.NOTICE_DUE } ?: return false
        canceled(notice, now)
        invoice.status = BillingInvoiceStatus.TRANSFER_DUE
        invoice.transferReason = BillingInvoiceTransferReason.NO_MANDATE_IN_FORCE
        invoice.toPayByTransferSince = now
        invoice.updatedAt = now
        return true
    }

    /**
     * The Qonto invoice of notice [noticeId] is neither unpaid nor paid (canceled at Qonto): the notice is canceled and
     * its invoice (`NOTICE_DUE` or `TRANSFER_DUE`) → `SETTLEMENT_FAILED` (`QONTO_INVOICE_NOT_PAYABLE`), by hand.
     *
     * @return false when the notice is no longer pending or its invoice in neither status.
     */
    @Transactional
    fun notPayable(noticeId: UUID, now: Instant): Boolean {
        val notice = pending(noticeId) ?: return false
        val invoice = invoiceRepository.findForUpdate(notice.invoiceId)
            ?.takeIf { it.status == BillingInvoiceStatus.NOTICE_DUE || it.status == BillingInvoiceStatus.TRANSFER_DUE } ?: return false
        canceled(notice, now)
        invoice.status = BillingInvoiceStatus.SETTLEMENT_FAILED
        invoice.settlementProblem = BillingInvoiceSettlementProblem.QONTO_INVOICE_NOT_PAYABLE
        invoice.transferReason = null
        invoice.toPayByTransferSince = now
        invoice.updatedAt = now
        return true
    }

    /** Notice [noticeId] locked, when neither sent nor canceled. */
    private fun pending(noticeId: UUID): BillingInvoiceNotice? =
        noticeRepository.findForUpdate(noticeId)?.takeIf { it.sentAt == null && it.canceledAt == null }

    /** [notice] canceled, lease cleared. */
    private fun canceled(notice: BillingInvoiceNotice, now: Instant) {
        notice.canceledAt = now
        notice.claimedAt = null
        notice.updatedAt = now
    }
}
