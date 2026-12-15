package org.commonlink.service

import org.commonlink.entity.BillingInvoiceStatus
import org.commonlink.entity.DirectDebitMandateNoticeKind
import org.commonlink.repository.BillingInvoiceRepository
import org.commonlink.repository.DirectDebitMandateNoticeRepository
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.time.Instant
import java.time.LocalDate
import java.util.UUID

/**
 * The state changes of the e-mails about a SEPA direct debit mandate (billing sprint F6 bis, table
 * `direct_debit_mandate_notices`), each a conditional UPDATE in its own transaction: a lease taken by one instance
 * ([claim]), released, or closed once (sent or canceled). Called by [DirectDebitMandateNoticeService] only.
 */
@Service
class DirectDebitMandateNoticeStore(
    private val noticeRepository: DirectDebitMandateNoticeRepository,
    private val invoiceRepository: BillingInvoiceRepository,
) {

    /**
     * Takes notice [noticeId] for this instance until [now] plus the lease, when no other lease runs after [cutoff].
     *
     * @return false while another instance holds a lease, or once it is sent or canceled.
     */
    @Transactional
    fun claim(noticeId: UUID, now: Instant, cutoff: Instant): Boolean = noticeRepository.claim(noticeId, now, cutoff) == 1

    /** Releases the lease of notice [noticeId] still to send: retried at the next pass. */
    @Transactional
    fun release(noticeId: UUID, now: Instant) {
        noticeRepository.release(noticeId, now)
    }

    /**
     * Records that the e-mail of notice [noticeId] left.
     *
     * @return false when it was already sent or canceled.
     */
    @Transactional
    fun markSent(noticeId: UUID, now: Instant): Boolean = noticeRepository.markSent(noticeId, now) == 1

    /**
     * Fixes the debit [date] a [DirectDebitMandateNoticeKind.SIGNED_WITH_DUE] notice announces, before its e-mail leaves
     * (as the F6 notices, C5): reused if the e-mail is sent again while still at least 10 days ahead.
     */
    @Transactional
    fun fixDate(noticeId: UUID, date: LocalDate, now: Instant) {
        val notice = noticeRepository.findById(noticeId).orElse(null)?.takeIf { it.sentAt == null && it.canceledAt == null } ?: return
        notice.collectionDate = date
        notice.updatedAt = now
    }

    /**
     * Records that the e-mail of the [DirectDebitMandateNoticeKind.SIGNED_WITH_DUE] notice [noticeId] left at [now],
     * announcing [date] for [invoiceIds]: each of them still `NOTICE_DUE` on mandate [mandateId] becomes `SENT` with
     * that date as [org.commonlink.entity.BillingInvoice.announcedSettlementDate] and [now] as
     * [org.commonlink.entity.BillingInvoice.noticeSentAt]; the debit pass then reminds it 5 days before and creates its
     * debit in the window, on that mandate only ([BillingDebitService.announcedFor]).
     *
     * @return false when the notice was already sent or canceled (nothing changed).
     */
    @Transactional
    fun markSignedSent(noticeId: UUID, mandateId: UUID, invoiceIds: List<UUID>, date: LocalDate, now: Instant): Boolean {
        if (noticeRepository.markSent(noticeId, now) != 1) return false
        noticeRepository.findById(noticeId).ifPresent { it.collectionDate = date }
        invoiceIds.forEach { id ->
            val invoice = invoiceRepository.findForUpdate(id)
                ?.takeIf { it.status == BillingInvoiceStatus.NOTICE_DUE && it.announcedMandateId == mandateId } ?: return@forEach
            invoice.status = BillingInvoiceStatus.SENT
            invoice.announcedSettlementDate = date
            invoice.noticeSentAt = now
            invoice.updatedAt = now
        }
        return true
    }

    /**
     * Cancels notice [noticeId]: nothing is left to announce.
     *
     * @return false when it was already sent or canceled.
     */
    @Transactional
    fun cancel(noticeId: UUID, now: Instant): Boolean = noticeRepository.cancel(noticeId, now) == 1
}
