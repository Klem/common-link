package org.commonlink.repository

import org.commonlink.entity.DirectDebitMandateNotice
import org.commonlink.entity.DirectDebitMandateNoticeKind
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Modifying
import org.springframework.data.jpa.repository.Query
import org.springframework.data.repository.query.Param
import java.time.Instant
import java.util.UUID

/**
 * E-mails to the associations about their SEPA direct debit mandate ([DirectDebitMandateNotice], billing sprint
 * F6 bis). Written by the billing pass, sent by [org.commonlink.service.DirectDebitMandateNoticeService] under a lease;
 * every state change is a conditional UPDATE, so that two instances never send or close the same notice twice.
 */
interface DirectDebitMandateNoticeRepository : JpaRepository<DirectDebitMandateNotice, UUID> {

    /** The notice of [kind] for mandate [mandateId], if any (backed by `uq_direct_debit_mandate_notices_kind`). */
    fun findByMandateIdAndKind(mandateId: UUID, kind: DirectDebitMandateNoticeKind): DirectDebitMandateNotice?

    /**
     * Notices of [kind] neither sent nor canceled whose lease ended before [cutoff] (or that have none), oldest first.
     * Backed by `idx_direct_debit_mandate_notices_pending`.
     */
    @Query("""
        SELECT n FROM DirectDebitMandateNotice n
        WHERE n.kind = :kind AND n.sentAt IS NULL AND n.canceledAt IS NULL
          AND (n.claimedAt IS NULL OR n.claimedAt < :cutoff)
        ORDER BY n.createdAt ASC
    """)
    fun findToSend(@Param("kind") kind: DirectDebitMandateNoticeKind, @Param("cutoff") cutoff: Instant): List<DirectDebitMandateNotice>

    /**
     * Takes notice [id], neither sent nor canceled, whose lease ended before [cutoff] (or that has none): the lease
     * becomes [now]. Returns 0 while another instance holds a lease, or once it is sent or canceled.
     */
    @Modifying
    @Query(
        value = """
            UPDATE direct_debit_mandate_notices
            SET claimed_at = :now, updated_at = :now
            WHERE id = :id AND sent_at IS NULL AND canceled_at IS NULL AND (claimed_at IS NULL OR claimed_at < :cutoff)
        """,
        nativeQuery = true,
    )
    fun claim(@Param("id") id: UUID, @Param("now") now: Instant, @Param("cutoff") cutoff: Instant): Int

    /** Releases the lease of notice [id] still to send: retried at the next pass. Returns 0 once sent or canceled. */
    @Modifying
    @Query(
        value = """
            UPDATE direct_debit_mandate_notices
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
            UPDATE direct_debit_mandate_notices
            SET sent_at = :now, claimed_at = NULL, updated_at = :now
            WHERE id = :id AND sent_at IS NULL AND canceled_at IS NULL
        """,
        nativeQuery = true,
    )
    fun markSent(@Param("id") id: UUID, @Param("now") now: Instant): Int

    /** Cancels notice [id], useless now (nothing left to announce). Returns 0 when it was already sent or canceled. */
    @Modifying
    @Query(
        value = """
            UPDATE direct_debit_mandate_notices
            SET canceled_at = :now, claimed_at = NULL, updated_at = :now
            WHERE id = :id AND sent_at IS NULL AND canceled_at IS NULL
        """,
        nativeQuery = true,
    )
    fun cancel(@Param("id") id: UUID, @Param("now") now: Instant): Int
}
