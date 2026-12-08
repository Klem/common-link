package org.commonlink.repository

import org.commonlink.entity.BillingRun
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Modifying
import org.springframework.data.jpa.repository.Query
import org.springframework.data.repository.query.Param
import org.springframework.transaction.annotation.Transactional
import java.time.Instant
import java.time.LocalDate

/**
 * Passes of the 1st, one row per billed month, keyed by the month's first day (billing sprint F3). The modifying
 * methods carry their own transaction: [org.commonlink.service.MonthlyInvoiceService.run] is not transactional (one
 * transaction per association, in [org.commonlink.service.MonthlyInvoiceWriter]).
 */
interface BillingRunRepository : JpaRepository<BillingRun, LocalDate> {

    /**
     * Inserts the row of [periodMonth] unless it exists. Native `ON CONFLICT DO NOTHING`: several instances starting
     * the same pass never fail on the key. Returns 1 when inserted, 0 otherwise.
     */
    @Transactional
    @Modifying
    @Query(
        value = "INSERT INTO billing_runs (period_month, started_at) VALUES (:periodMonth, :startedAt) ON CONFLICT DO NOTHING",
        nativeQuery = true,
    )
    fun insertIfMissing(@Param("periodMonth") periodMonth: LocalDate, @Param("startedAt") startedAt: Instant): Int

    /** Closes the month of [periodMonth] at [completedAt] unless already closed. Returns 1 when it closed it. */
    @Transactional
    @Modifying
    @Query("""
        UPDATE BillingRun r SET r.completedAt = :completedAt
        WHERE r.periodMonth = :periodMonth AND r.completedAt IS NULL
    """)
    fun markCompleted(@Param("periodMonth") periodMonth: LocalDate, @Param("completedAt") completedAt: Instant): Int
}
