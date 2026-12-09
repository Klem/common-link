package org.commonlink.repository

import org.commonlink.entity.BillingInvoiceLine
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Modifying
import org.springframework.data.jpa.repository.Query
import org.springframework.data.repository.query.Param
import java.math.BigDecimal
import java.time.Instant
import java.time.LocalDate
import java.util.UUID

/** The lines of CommonLink's monthly invoices (billing sprint F3 bis, table `billing_invoice_lines`, V116). */
interface BillingInvoiceLineRepository : JpaRepository<BillingInvoiceLine, UUID> {

    /**
     * Lines of [invoiceId], oldest source month first (late lines before the month line); served by
     * `uq_billing_invoice_lines_invoice_source`.
     */
    fun findByInvoiceIdOrderBySourceMonthAsc(invoiceId: UUID): List<BillingInvoiceLine>

    /**
     * Inserts one line and returns the number of rows inserted (1). A plain native insert, never `save` (no merge on an
     * id fixed in Kotlin): a second line for the same invoice and source month violates
     * `uq_billing_invoice_lines_invoice_source` and the caller's transaction rolls back. Must run inside the caller's
     * transaction, after the invoice's insert.
     *
     * @param periodMonth         First day of the invoice's billed month (must be the invoice's, composite key).
     * @param sourceMonth         First day of the line's source month.
     * @param referencedInvoiceId Invoice of [sourceMonth] of the same association cited by a late line, or null.
     */
    @Modifying
    @Query(
        value = """
            INSERT INTO billing_invoice_lines (id, invoice_id, period_month, source_month, base_amount, fee_rate,
                                               net_amount, vat_rate, vat_amount, total_amount, referenced_invoice_id,
                                               created_at)
            VALUES (:id, :invoiceId, :periodMonth, :sourceMonth, :base, :feeRate, :net, :vatRate, :vat, :total,
                    :referencedInvoiceId, :now)
        """,
        nativeQuery = true,
    )
    fun insertLine(
        @Param("id") id: UUID,
        @Param("invoiceId") invoiceId: UUID,
        @Param("periodMonth") periodMonth: LocalDate,
        @Param("sourceMonth") sourceMonth: LocalDate,
        @Param("base") base: BigDecimal,
        @Param("feeRate") feeRate: BigDecimal,
        @Param("net") net: BigDecimal,
        @Param("vatRate") vatRate: BigDecimal,
        @Param("vat") vat: BigDecimal,
        @Param("total") total: BigDecimal,
        @Param("referencedInvoiceId") referencedInvoiceId: UUID?,
        @Param("now") now: Instant,
    ): Int
}
