package org.commonlink.repository

import org.commonlink.entity.DirectDebitMandate
import org.springframework.data.repository.Repository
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
}
