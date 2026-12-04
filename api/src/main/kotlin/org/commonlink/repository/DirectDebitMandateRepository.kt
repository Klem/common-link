package org.commonlink.repository

import org.commonlink.entity.DirectDebitMandate
import org.commonlink.entity.DirectDebitMandateStatus
import org.springframework.data.jpa.repository.Query
import org.springframework.data.repository.Repository
import org.springframework.data.repository.query.Param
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

    /**
     * The association's mandate in one of [statuses], if any. Used with the in-flight statuses (`REQUESTED`,
     * `PENDING_SIGNATURE`), of which `uq_direct_debit_mandates_in_flight` allows one row at most.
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
}
