package org.commonlink.repository

import org.commonlink.entity.BillingSuspensionNotice
import org.commonlink.entity.BillingSuspensionNoticeKind
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Modifying
import org.springframework.data.jpa.repository.Query
import org.springframework.data.repository.query.Param
import java.time.Instant
import java.util.UUID

/**
 * E-mails to the associations about their suspension for non-payment ([BillingSuspensionNotice], V125). Written by
 * [org.commonlink.service.BillingSuspensionStore], sent by [org.commonlink.service.BillingSuspensionNoticeService]
 * under a lease; every state change is a conditional UPDATE, so that two instances never send or close the same notice
 * twice.
 */
interface BillingSuspensionNoticeRepository : JpaRepository<BillingSuspensionNotice, UUID> {

    /** The notice of [kind] for suspension [suspensionId], if any (backed by `uq_billing_suspension_notices_kind`). */
    fun findBySuspensionIdAndKind(suspensionId: UUID, kind: BillingSuspensionNoticeKind): BillingSuspensionNotice?

    /**
     * Notices neither sent nor canceled whose lease ended before [cutoff] (or that have none), oldest first (a
     * suspension's e-mail before the one of its lifting), id as tie-breaker. Backed by
     * `idx_billing_suspension_notices_pending`.
     */
    @Query("""
        SELECT n FROM BillingSuspensionNotice n
        WHERE n.sentAt IS NULL AND n.canceledAt IS NULL
          AND (n.claimedAt IS NULL OR n.claimedAt < :cutoff)
        ORDER BY n.createdAt ASC, n.id ASC
    """)
    fun findToSend(@Param("cutoff") cutoff: Instant): List<BillingSuspensionNotice>

    /**
     * Takes notice [id], neither sent nor canceled, whose lease ended before [cutoff] (or that has none): the lease
     * becomes [now]. Returns 0 while another instance holds a lease, or once it is sent or canceled.
     */
    @Modifying
    @Query(
        value = """
            UPDATE billing_suspension_notices
            SET claimed_at = :now, updated_at = :now
            WHERE id = :id AND sent_at IS NULL AND canceled_at IS NULL AND (claimed_at IS NULL OR claimed_at < :cutoff)
        """,
        nativeQuery = true,
    )
    fun claim(@Param("id") id: UUID, @Param("now") now: Instant, @Param("cutoff") cutoff: Instant): Int

    /** Releases the lease of notice [id] still to send: retried at the next sweep. Returns 0 once sent or canceled. */
    @Modifying
    @Query(
        value = """
            UPDATE billing_suspension_notices
            SET claimed_at = NULL, updated_at = :now
            WHERE id = :id AND sent_at IS NULL AND canceled_at IS NULL
        """,
        nativeQuery = true,
    )
    fun release(@Param("id") id: UUID, @Param("now") now: Instant): Int

    /** Records that the e-mail of notice [id] left. Returns 0 when it was already sent or canceled. */
    @Modifying
    @Query(
        value = """
            UPDATE billing_suspension_notices
            SET sent_at = :now, claimed_at = NULL, updated_at = :now
            WHERE id = :id AND sent_at IS NULL AND canceled_at IS NULL
        """,
        nativeQuery = true,
    )
    fun markSent(@Param("id") id: UUID, @Param("now") now: Instant): Int

    /** Cancels notice [id], useless now. Returns 0 when it was already sent or canceled. */
    @Modifying
    @Query(
        value = """
            UPDATE billing_suspension_notices
            SET canceled_at = :now, claimed_at = NULL, updated_at = :now
            WHERE id = :id AND sent_at IS NULL AND canceled_at IS NULL
        """,
        nativeQuery = true,
    )
    fun cancel(@Param("id") id: UUID, @Param("now") now: Instant): Int
}
