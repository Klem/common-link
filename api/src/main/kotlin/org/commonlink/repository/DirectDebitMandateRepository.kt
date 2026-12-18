package org.commonlink.repository

import org.commonlink.entity.DirectDebitMandate
import org.commonlink.entity.DirectDebitMandateEndReason
import org.commonlink.entity.DirectDebitMandateStatus
import org.springframework.data.jpa.repository.Modifying
import org.springframework.data.jpa.repository.Query
import org.springframework.data.repository.Repository
import org.springframework.data.repository.query.Param
import java.time.Instant
import java.util.Optional
import java.util.UUID

/**
 * SEPA direct debit mandates ([DirectDebitMandate]). Extends [Repository], not `JpaRepository`, on purpose: it exposes
 * saving and reading only, so no code path can delete a mandate or its trace (kept for the whole contract, then 5 years).
 */
interface DirectDebitMandateRepository : Repository<DirectDebitMandate, UUID> {

    /** Inserts or updates [mandate]. */
    fun save(mandate: DirectDebitMandate): DirectDebitMandate

    /**
     * Inserts or updates [mandate] and flushes at once, so that a unique index violation (one in-flight request per
     * association) is raised here, where the caller can translate it, rather than at commit.
     */
    fun saveAndFlush(mandate: DirectDebitMandate): DirectDebitMandate

    /** The mandate with this id, if any. */
    fun findById(id: UUID): Optional<DirectDebitMandate>

    /** Every mandate of an association, newest first (index `idx_direct_debit_mandates_association_created`). */
    fun findByAssociationIdOrderByCreatedAtDesc(associationId: UUID): List<DirectDebitMandate>

    /** Whether the association has a mandate in [status] (index `idx_direct_debit_mandates_association_created`). */
    fun existsByAssociationIdAndStatus(associationId: UUID, status: DirectDebitMandateStatus): Boolean

    /** Whether a mandate of ours carries this Qonto mandate id (index `uq_direct_debit_mandates_qonto_mandate_id`). */
    fun existsByQontoMandateId(qontoMandateId: String): Boolean

    /** Our mandate carrying this Qonto mandate id, if any (index `uq_direct_debit_mandates_qonto_mandate_id`). */
    fun findByQontoMandateId(qontoMandateId: String): DirectDebitMandate?

    /**
     * Every mandate in flight (`REQUESTED` or `PENDING_SIGNATURE`), in no particular order: the mandate reconciler's
     * sweep, every hour. No index on `status`, deliberately (exception to the backing-index rule, decided in S3
     * lot B): the set is bounded by `uq_direct_debit_mandates_in_flight` to one row per association, whose partial
     * predicate is the same condition; whether PostgreSQL scans that index or the table is left to the planner.
     */
    @Query(
        "SELECT m FROM DirectDebitMandate m WHERE m.status IN (" +
            "org.commonlink.entity.DirectDebitMandateStatus.REQUESTED, " +
            "org.commonlink.entity.DirectDebitMandateStatus.PENDING_SIGNATURE)",
    )
    fun findInFlight(): List<DirectDebitMandate>

    /**
     * Every `REPLACED` mandate, still to cancel at Qonto: the mandate reconciler's sweep (partial index
     * `idx_direct_debit_mandates_replaced`, V112).
     */
    @Query(
        "SELECT m FROM DirectDebitMandate m WHERE m.status = " +
            "org.commonlink.entity.DirectDebitMandateStatus.REPLACED",
    )
    fun findReplaced(): List<DirectDebitMandate>

    /**
     * Every `APPROVED` mandate, in no particular order: the mandate reconciler's daily re-read, which sees a signed
     * mandate canceled at Qonto outside the platform (audit B1). Backed by the partial unique index
     * `uq_direct_debit_mandates_approved` (V108), whose predicate is this condition: one row per association at most.
     */
    @Query(
        "SELECT m FROM DirectDebitMandate m WHERE m.status = " +
            "org.commonlink.entity.DirectDebitMandateStatus.APPROVED",
    )
    fun findApproved(): List<DirectDebitMandate>

    /**
     * Every `APPROVED` mandate, signed and with its RUM, whose association's due invoices the billing pass has not taken
     * up yet (`due_announced_at` null, F6 bis plan H: [org.commonlink.service.BillingNewMandateStore.takeUp]), oldest
     * signature first. Served by the partial unique index `uq_direct_debit_mandates_approved` (V108): one row per
     * association at most.
     */
    @Query(
        "SELECT m FROM DirectDebitMandate m WHERE m.status = " +
            "org.commonlink.entity.DirectDebitMandateStatus.APPROVED " +
            "AND m.signedAt IS NOT NULL AND m.uniqueMandateReference IS NOT NULL AND m.dueAnnouncedAt IS NULL " +
            "ORDER BY m.signedAt ASC",
    )
    fun findApprovedDueToAnnounce(): List<DirectDebitMandate>

    /**
     * Every `CANCELED` mandate ended for one of [reasons] (the revocations, F6 bis) whose revocation the billing pass has
     * not applied yet ([org.commonlink.service.BillingRevocationService.apply]), oldest first. A mandate ended before
     * F6 bis (`end_reason` null) is never returned. No index, deliberately (exception to the backing-index rule, as
     * [findInFlight]): one row per signature request, a handful per association, read by the billing pass.
     */
    @Query(
        "SELECT m FROM DirectDebitMandate m WHERE m.status = " +
            "org.commonlink.entity.DirectDebitMandateStatus.CANCELED " +
            "AND m.endReason IN :reasons AND m.revocationAppliedAt IS NULL ORDER BY m.updatedAt ASC",
    )
    fun findRevokedToApply(@Param("reasons") reasons: Collection<DirectDebitMandateEndReason>): List<DirectDebitMandate>

    /**
     * The association's mandate in one of [statuses], if any. Used with the in-flight statuses (`REQUESTED`,
     * `PENDING_SIGNATURE`), of which `uq_direct_debit_mandates_in_flight` allows one row at most, and with `APPROVED`,
     * of which `uq_direct_debit_mandates_approved` allows one row at most.
     */
    fun findFirstByAssociationIdAndStatusIn(
        associationId: UUID,
        statuses: Collection<DirectDebitMandateStatus>,
    ): DirectDebitMandate?

    /**
     * Mandate [id] locked with `FOR NO KEY UPDATE`, for a state change. Not `FOR UPDATE`: storing a Qonto response
     * about this mandate takes a `FOR KEY SHARE` lock (foreign key check, in its own transaction), which a `FOR UPDATE`
     * would block. Must run inside a transaction; the caller refreshes the entity (open-in-view keeps earlier copies).
     */
    @Query(value = "SELECT * FROM direct_debit_mandates WHERE id = :id FOR NO KEY UPDATE", nativeQuery = true)
    fun lockById(@Param("id") id: UUID): DirectDebitMandate?

    /**
     * Records that a debit dated [presentedAt] was presented under mandate [id] (billing sprint F5, decision 23: even
     * rejected or refunded), for the 36-month lapse: `last_debit_presented_at` becomes the later of its value and
     * [presentedAt], never moved back. One atomic statement, no entity read. Must run inside a transaction.
     *
     * @return the number of rows changed (0 when the value was already later or equal).
     */
    @Modifying
    @Query(
        value = """
            UPDATE direct_debit_mandates
            SET last_debit_presented_at = :presentedAt, updated_at = :now
            WHERE id = :id AND (last_debit_presented_at IS NULL OR last_debit_presented_at < :presentedAt)
        """,
        nativeQuery = true,
    )
    fun recordDebitPresented(
        @Param("id") id: UUID,
        @Param("presentedAt") presentedAt: Instant,
        @Param("now") now: Instant,
    ): Int
}
