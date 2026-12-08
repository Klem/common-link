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
