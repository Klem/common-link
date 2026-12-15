package org.commonlink.service

import org.commonlink.repository.DirectDebitMandateNoticeRepository
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.time.Instant
import java.util.UUID

/**
 * The state changes of the e-mails about a SEPA direct debit mandate (billing sprint F6 bis, table
 * `direct_debit_mandate_notices`), each a conditional UPDATE in its own transaction: a lease taken by one instance
 * ([claim]), released, or closed once (sent or canceled). Called by [DirectDebitMandateNoticeService] only.
 */
@Service
class DirectDebitMandateNoticeStore(private val noticeRepository: DirectDebitMandateNoticeRepository) {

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
     * Cancels notice [noticeId]: nothing is left to announce.
     *
     * @return false when it was already sent or canceled.
     */
    @Transactional
    fun cancel(noticeId: UUID, now: Instant): Boolean = noticeRepository.cancel(noticeId, now) == 1
}
