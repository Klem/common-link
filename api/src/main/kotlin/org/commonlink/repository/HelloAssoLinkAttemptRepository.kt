package org.commonlink.repository

import org.commonlink.dto.HelloAssoLinkAttemptOutcomeCount
import org.commonlink.entity.HelloAssoLinkAttempt
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Query
import org.springframework.data.repository.query.Param
import java.time.Instant
import java.util.UUID

/**
 * Append-only persistence of [HelloAssoLinkAttempt]: inserts and reads only. The sorted, paged attempts list is the
 * [HelloAssoLinkAttemptRowQuery] fragment (`ORDER BY` built from a whitelist).
 */
interface HelloAssoLinkAttemptRepository : JpaRepository<HelloAssoLinkAttempt, UUID>, HelloAssoLinkAttemptRowQuery {

    /** Attempts per outcome in `[from, to)` (index `idx_helloasso_link_attempts_attempted_at`). */
    @Query(
        "SELECT new org.commonlink.dto.HelloAssoLinkAttemptOutcomeCount(t.outcome, COUNT(t)) " +
            "FROM HelloAssoLinkAttempt t " +
            "WHERE t.attemptedAt >= :from AND t.attemptedAt < :to " +
            "GROUP BY t.outcome",
    )
    fun countByOutcome(@Param("from") from: Instant, @Param("to") to: Instant): List<HelloAssoLinkAttemptOutcomeCount>

    /** Distinct associations that made an attempt in `[from, to)`. */
    @Query(
        "SELECT COUNT(DISTINCT t.associationId) FROM HelloAssoLinkAttempt t " +
            "WHERE t.attemptedAt >= :from AND t.attemptedAt < :to",
    )
    fun countAssociations(@Param("from") from: Instant, @Param("to") to: Instant): Long
}
