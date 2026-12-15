package org.commonlink.repository

import org.commonlink.entity.BillingInvoiceDonation
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Modifying
import org.springframework.data.jpa.repository.Query
import org.springframework.data.repository.query.Param
import java.util.UUID

/** Which invoice took which donation (billing sprint F3, decision Q1). */
interface BillingInvoiceDonationRepository : JpaRepository<BillingInvoiceDonation, UUID> {

    /** Donations taken by [invoiceId] (served by `idx_billing_invoice_donations_invoice`). */
    fun findByInvoiceId(invoiceId: UUID): List<BillingInvoiceDonation>

    /**
     * The donations taken by [invoiceId] with their amount, `confirmedAt` and campaign name, oldest first: the detail of
     * an invoice on the association's Billing screen (billing sprint F8), grouped into its lines by
     * [org.commonlink.service.BillingPeriod.rowsBySourceMonth]. One read (served by
     * `idx_billing_invoice_donations_invoice`, then the primary keys). No donor data.
     */
    @Query("""
        SELECT d.id AS id, d.amount AS amount, d.confirmedAt AS confirmedAt, c.name AS campaignTitle
        FROM BillingInvoiceDonation b, Donation d
        JOIN d.campaign c
        WHERE b.invoiceId = :invoiceId AND d.id = b.donationId
        ORDER BY d.confirmedAt ASC, d.id ASC
    """)
    fun findInvoiceDonations(@Param("invoiceId") invoiceId: UUID): List<BillableDonationDetailRow>

    /**
     * Links the existing donations among [donationIds] to [invoiceId] and returns how many rows were inserted. A plain
     * native insert, never `save`: a donation already linked to an invoice violates the key and the caller's
     * transaction rolls back (a merge would have moved it to this invoice silently). At most
     * [org.commonlink.service.MonthlyInvoiceWriter.LINK_CHUNK] ids per call (bind parameter limit).
     */
    @Modifying
    @Query(
        value = """
            INSERT INTO billing_invoice_donations (donation_id, invoice_id)
            SELECT d.id, :invoiceId FROM donations d WHERE d.id IN (:donationIds)
        """,
        nativeQuery = true,
    )
    fun link(@Param("invoiceId") invoiceId: UUID, @Param("donationIds") donationIds: Collection<UUID>): Int
}
