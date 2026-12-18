package org.commonlink.repository

import jakarta.persistence.LockModeType
import org.commonlink.entity.BillingInvoiceNotice
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Lock
import org.springframework.data.jpa.repository.Modifying
import org.springframework.data.jpa.repository.Query
import org.springframework.data.repository.query.Param
import java.time.Instant
import java.util.UUID

/**
 * Notices to the associations after a failed debit ([BillingInvoiceNotice], billing sprint F6). Inserted and changed
 * through [org.commonlink.service.BillingDebitStore] and [org.commonlink.service.BillingNoticeStore]; the reads below
 * feed the debit pass.
 */
interface BillingInvoiceNoticeRepository : JpaRepository<BillingInvoiceNotice, UUID> {

    /** Notice [id] under a row lock (`SELECT … FOR UPDATE`), for a state change. Must run inside a transaction. */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT n FROM BillingInvoiceNotice n WHERE n.id = :id")
    fun findForUpdate(@Param("id") id: UUID): BillingInvoiceNotice?

    /**
     * Notices neither sent nor canceled whose lease ended before [cutoff] (or that have none), of an invoice not
     * contested, oldest first. Backed by `idx_billing_invoice_notices_pending`.
     */
    @Query("""
        SELECT n FROM BillingInvoiceNotice n
        WHERE n.sentAt IS NULL AND n.canceledAt IS NULL
          AND (n.claimedAt IS NULL OR n.claimedAt < :cutoff)
          AND NOT EXISTS (SELECT i.id FROM BillingInvoice i WHERE i.id = n.invoiceId AND i.contestedAt IS NOT NULL)
        ORDER BY n.createdAt ASC
    """)
    fun findToSend(@Param("cutoff") cutoff: Instant): List<BillingInvoiceNotice>

    /** The notices of invoice [invoiceId], oldest first. */
    fun findByInvoiceIdOrderByCreatedAtAsc(invoiceId: UUID): List<BillingInvoiceNotice>

    /**
     * The notices not canceled (sent, or still to send) of invoices [invoiceIds], oldest first: one read for a page of the
     * association's Billing screen (billing sprint F8, [org.commonlink.service.BillingInvoiceDisplay]: a sent notice
     * qualifies the announced date, the one still to send tells a `RETRY` apart). Backed by
     * `idx_billing_invoice_notices_invoice`.
     */
    fun findByInvoiceIdInAndCanceledAtIsNullOrderByCreatedAtAsc(
        invoiceIds: Collection<UUID>,
    ): List<BillingInvoiceNotice>

    /**
     * Takes notice [id], neither sent nor canceled, whose lease ended before [cutoff] (or that has none): the lease
     * becomes [now]. Returns 0 while another instance holds a lease, or once it is sent or canceled.
     */
    @Modifying
    @Query(
        value = """
            UPDATE billing_invoice_notices
            SET claimed_at = :now, updated_at = :now
            WHERE id = :id AND sent_at IS NULL AND canceled_at IS NULL AND (claimed_at IS NULL OR claimed_at < :cutoff)
        """,
        nativeQuery = true,
    )
    fun claim(@Param("id") id: UUID, @Param("now") now: Instant, @Param("cutoff") cutoff: Instant): Int

    /** Cancels the notices of invoice [invoiceId] still to send (the invoice is settled). Joins the caller's transaction. */
    @Modifying
    @Query(
        value = """
            UPDATE billing_invoice_notices
            SET canceled_at = :now, claimed_at = NULL, updated_at = :now
            WHERE invoice_id = :invoiceId AND sent_at IS NULL AND canceled_at IS NULL
        """,
        nativeQuery = true,
    )
    fun cancelPending(@Param("invoiceId") invoiceId: UUID, @Param("now") now: Instant): Int
}
