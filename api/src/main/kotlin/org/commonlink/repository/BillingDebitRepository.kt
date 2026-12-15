package org.commonlink.repository

import jakarta.persistence.LockModeType
import org.commonlink.entity.BillingDebit
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Lock
import org.springframework.data.jpa.repository.Modifying
import org.springframework.data.jpa.repository.Query
import org.springframework.data.repository.query.Param
import java.time.Instant
import java.time.LocalDate
import java.util.UUID

/**
 * Debits of the monthly invoices ([BillingDebit], billing sprint F5). State changes go through
 * [org.commonlink.service.BillingDebitStore]; the reads below feed the debit pass.
 */
interface BillingDebitRepository : JpaRepository<BillingDebit, UUID> {

    /** Debit [id] under a row lock (`SELECT … FOR UPDATE`), for a state change. Must run inside a transaction. */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT d FROM BillingDebit d WHERE d.id = :id")
    fun findForUpdate(@Param("id") id: UUID): BillingDebit?

    /** The debits under mandate [mandateId], oldest first (backed by `idx_billing_debits_mandate`). */
    fun findByMandateIdOrderByCreatedAtAsc(mandateId: UUID): List<BillingDebit>

    /**
     * Debits rejected or returned by the bank (`FAILED` or `REVERSED`, Qonto status `rejected` or `returned`) under a
     * mandate still `APPROVED`, oldest first: the candidates of a revocation by the bank (F6 bis, plan E), which the
     * caller keeps after classifying them ([org.commonlink.service.BillingDebitFailureClassifier]). Backed by
     * `idx_billing_debits_status_date` (leading column).
     */
    @Query("""
        SELECT d FROM BillingDebit d
        WHERE d.status IN (org.commonlink.entity.BillingDebitStatus.FAILED, org.commonlink.entity.BillingDebitStatus.REVERSED)
          AND d.qontoStatus IN ('rejected', 'returned')
          AND EXISTS (
              SELECT m.id FROM DirectDebitMandate m
              WHERE m.id = d.mandateId AND m.status = org.commonlink.entity.DirectDebitMandateStatus.APPROVED
          )
        ORDER BY d.createdAt ASC
    """)
    fun findRejectedUnderApprovedMandates(): List<BillingDebit>

    /** The debits of invoice [invoiceId], oldest first. */
    fun findByInvoiceIdOrderByCreatedAtAsc(invoiceId: UUID): List<BillingDebit>

    /**
     * The debits of invoices [invoiceIds], oldest first (the curator's invoice list, F6 plan F: one query for the last
     * debit of each). Backed by the index on `invoice_id` of the unique `(invoice_id, collection_date)`.
     */
    fun findByInvoiceIdInOrderByCreatedAtAsc(invoiceIds: Collection<UUID>): List<BillingDebit>

    /**
     * `REQUESTED` debits whose lease ended before [cutoff] (`now − lease`), or that have none: an uncertain creation to
     * search for at Qonto (C78). Backed by `idx_billing_debits_status_date`.
     */
    @Query("""
        SELECT d FROM BillingDebit d
        WHERE d.status = org.commonlink.entity.BillingDebitStatus.REQUESTED
          AND (d.claimedAt IS NULL OR d.claimedAt < :cutoff)
        ORDER BY d.collectionDate ASC
    """)
    fun findRequestedToResume(@Param("cutoff") cutoff: Instant): List<BillingDebit>

    /**
     * Debits whose collection is re-read at Qonto in this pass (C80): `SCHEDULED` and `COLLECTED` not re-read since
     * [hourCutoff]; `SETTLED` whose date is on or after [settledFloor] (a refund is possible 8 weeks after the debit) and
     * not re-read since [dayCutoff]. Backed by `idx_billing_debits_status_date`.
     */
    @Query("""
        SELECT d FROM BillingDebit d
        WHERE (d.status IN (org.commonlink.entity.BillingDebitStatus.SCHEDULED,
                            org.commonlink.entity.BillingDebitStatus.COLLECTED)
               AND (d.followedAt IS NULL OR d.followedAt < :hourCutoff))
           OR (d.status = org.commonlink.entity.BillingDebitStatus.SETTLED
               AND d.collectionDate >= :settledFloor
               AND (d.followedAt IS NULL OR d.followedAt < :dayCutoff))
        ORDER BY d.collectionDate ASC
    """)
    fun findToFollow(
        @Param("hourCutoff") hourCutoff: Instant,
        @Param("dayCutoff") dayCutoff: Instant,
        @Param("settledFloor") settledFloor: LocalDate,
    ): List<BillingDebit>

    /**
     * Takes back `REQUESTED` debit [id] whose lease ended before [cutoff] (or that has none): the lease becomes [now].
     * Returns 0 while another instance holds a lease, or when the debit is no longer `REQUESTED`.
     */
    @Modifying
    @Query(
        value = """
            UPDATE billing_debits
            SET claimed_at = :now, updated_at = :now
            WHERE id = :id AND status = 'REQUESTED' AND (claimed_at IS NULL OR claimed_at < :cutoff)
        """,
        nativeQuery = true,
    )
    fun claimRequested(@Param("id") id: UUID, @Param("now") now: Instant, @Param("cutoff") cutoff: Instant): Int
}
