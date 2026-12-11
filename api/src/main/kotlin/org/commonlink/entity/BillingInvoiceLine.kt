package org.commonlink.entity

import jakarta.persistence.Column
import jakarta.persistence.Convert
import jakarta.persistence.Entity
import jakarta.persistence.Id
import jakarta.persistence.Table
import jakarta.persistence.UniqueConstraint
import java.math.BigDecimal
import java.time.Instant
import java.time.YearMonth
import java.util.UUID

/**
 * One line of a [BillingInvoice] (billing sprint F3 bis, table `billing_invoice_lines`, V116): the donations of one
 * source month, 8 % excl. VAT and VAT 20 % rounded to the cent on this line by
 * [org.commonlink.service.BillingCalculator.computeInvoice]. The invoice's amounts are the sums of its lines.
 *
 * - **Month line**: [sourceMonth] = [periodMonth], the donations of the billed month; never cites another invoice.
 * - **Late line** ([isLate]): [sourceMonth] before [periodMonth], the donations of that month collected after its
 *   invoice was calculated (J19); cites that invoice of the same association when it exists ([referencedInvoiceId]).
 *
 * The database guarantees one line per invoice and source month, a [periodMonth] equal to the invoice's, no source
 * month after it, and that a cited invoice is the one of [sourceMonth] (composite keys of V116); "same association" is
 * guaranteed by [org.commonlink.service.MonthlyInvoiceWriter]. Written only by the native insert of
 * [org.commonlink.repository.BillingInvoiceLineRepository.insertLine], never changed. No text is stored: F4 builds the
 * line's title and description when it issues the invoice at Qonto.
 */
@Entity
@Table(
    name = "billing_invoice_lines",
    uniqueConstraints = [
        UniqueConstraint(name = "uq_billing_invoice_lines_invoice_source", columnNames = ["invoice_id", "source_month"]),
    ],
)
class BillingInvoiceLine(

    /** Generated in Kotlin before the native insert. */
    @Id
    @Column(name = "id", nullable = false, updatable = false)
    val id: UUID,

    /** The invoice that carries the line. */
    @Column(name = "invoice_id", nullable = false, updatable = false)
    val invoiceId: UUID,

    /** Billed month of the invoice, copied for the database checks; stored as its first day. */
    @Convert(converter = YearMonthDateConverter::class)
    @Column(name = "period_month", nullable = false, updatable = false)
    val periodMonth: YearMonth,

    /** Europe/Paris month of the line's donations (`confirmedAt`); stored as its first day. */
    @Convert(converter = YearMonthDateConverter::class)
    @Column(name = "source_month", nullable = false, updatable = false)
    val sourceMonth: YearMonth,

    /** Sum of the amounts of the line's donations, scale 2. */
    @Column(name = "base_amount", nullable = false, updatable = false, precision = 12, scale = 2)
    val baseAmount: BigDecimal,

    /** Fee rate applied, frozen on the line (0.0800). */
    @Column(name = "fee_rate", nullable = false, updatable = false, precision = 5, scale = 4)
    val feeRate: BigDecimal,

    /** Amount excluding VAT: `base × fee rate`, rounded HALF_UP to the cent on this line. */
    @Column(name = "net_amount", nullable = false, updatable = false, precision = 12, scale = 2)
    val netAmount: BigDecimal,

    /** VAT rate applied, frozen on the line (0.2000). */
    @Column(name = "vat_rate", nullable = false, updatable = false, precision = 5, scale = 4)
    val vatRate: BigDecimal,

    /** VAT of this line: `net × VAT rate`, rounded HALF_UP to the cent. */
    @Column(name = "vat_amount", nullable = false, updatable = false, precision = 12, scale = 2)
    val vatAmount: BigDecimal,

    /** Amount including VAT: `net + VAT` (CHECK in V116). */
    @Column(name = "total_amount", nullable = false, updatable = false, precision = 12, scale = 2)
    val totalAmount: BigDecimal,

    /**
     * The invoice of [sourceMonth] of the same association, cited by a late line; null for the month line and for a
     * late line whose month had no invoice.
     */
    @Column(name = "referenced_invoice_id", updatable = false)
    val referencedInvoiceId: UUID? = null,

    /** Creation instant of the invoice. */
    @Column(name = "created_at", nullable = false, updatable = false)
    val createdAt: Instant,
) {

    /** True for a late line: donations of a month before the billed month. */
    fun isLate(): Boolean = sourceMonth < periodMonth
}
