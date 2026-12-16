package org.commonlink.repository

import jakarta.persistence.LockModeType
import org.commonlink.entity.BillingSuspension
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Lock
import org.springframework.data.jpa.repository.Query
import org.springframework.data.repository.query.Param
import java.util.UUID

/**
 * Suspensions for non-payment (billing sprint part 2, point 4, V124). Every read of the suspension in force is served by
 * the partial unique index `uq_billing_suspensions_active` (`association_id WHERE lifted_at IS NULL`).
 */
interface BillingSuspensionRepository : JpaRepository<BillingSuspension, UUID> {

    /** The suspension in force of association [associationId], if any (standing, Billing summary, curator card). */
    fun findFirstByAssociationIdAndLiftedAtIsNull(associationId: UUID): BillingSuspension?

    /**
     * The suspension in force of association [associationId], locked (`SELECT … FOR UPDATE`) so that a manual lifting
     * and the automatic one never both lift it: the second waits, then finds it lifted (PostgreSQL re-checks the `WHERE`
     * on the locked row). Must run inside a transaction, as the first load of the row in the request.
     */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT s FROM BillingSuspension s WHERE s.associationId = :associationId AND s.liftedAt IS NULL")
    fun findInForceForUpdate(@Param("associationId") associationId: UUID): BillingSuspension?

    /** Associations whose collection is suspended for non-payment, for the automatic lifting of the debit pass. */
    @Query("SELECT s.associationId FROM BillingSuspension s WHERE s.liftedAt IS NULL")
    fun findAssociationIdsInForce(): List<UUID>
}
