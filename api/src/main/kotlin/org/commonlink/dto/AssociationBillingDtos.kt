package org.commonlink.dto

import io.swagger.v3.oas.annotations.media.Schema
import org.commonlink.util.SortKey
import java.math.BigDecimal
import java.time.LocalDate
import java.util.UUID

/**
 * Where one monthly invoice stands, as the association reads it on its Billing screen (billing sprint F8, Klem's and
 * Julian's labels). Computed from the invoice, its last debit and its notices by
 * [org.commonlink.service.BillingInvoiceDisplay.of]; never stored. API contract with the front (which holds the French
 * labels): never rename a value.
 */
enum class BillingInvoiceDisplayStatus {
    /** « Prélèvement prévu le {date} »: a debit announced on that date, not sent to the bank yet. */
    DEBIT_SCHEDULED,

    /** « Refusé, nouvelle tentative le {date} »: the bank refused the debit, presented again on that date. */
    REFUSED_RETRY,

    /** « Remboursé par votre banque, nouvelle tentative le {date} »: the debit was refunded, presented again on that date. */
    REFUNDED_RETRY,

    /**
     * « Reporté au prélèvement du {date} »: the new presentation failed, postponed to that 15th; or a debit not presented
     * through no fault of the association, presented again on that date. Without a date (« Reporté au prochain
     * prélèvement »): the latter, before the e-mail announcing the new date left.
     */
    POSTPONED,

    /** « Prélèvement envoyé le {date} »: the debit of that date left for the bank, its outcome is awaited. */
    DEBIT_SENT,

    /** « Refusé »: the bank refused the debit; the notice of its new presentation is still to be sent. */
    REFUSED,

    /** « Remboursé par votre banque »: the debit was refunded; the notice of its new presentation is still to be sent. */
    REFUNDED,

    /** « À régler par virement »: no further debit, the association pays by transfer (bank details in the detail). */
    TO_PAY_BY_TRANSFER,

    /** « Contestée »: a curator recorded that the association contests the amount; nothing is debited meanwhile. */
    CONTESTED,

    /** « Réglée le {date} »: paid. */
    SETTLED,
}

/**
 * Sortable columns of the association's invoice list (`sort` query parameter of `GET /api/association/billing/invoices`).
 * The enum is the whitelist, parsed by [org.commonlink.util.SortParams.key] (anything else → 400).
 *
 * @property param Value of the `sort` query parameter.
 * @property property Entity property of [org.commonlink.entity.BillingInvoice] sorted on in the query.
 */
enum class AssociationInvoiceSort(override val param: String, val property: String) : SortKey {
    /** Billed month. */
    PERIOD("period", "periodMonth"),

    /** Amount including VAT. */
    AMOUNT("amount", "totalAmount"),
}

/** One invoice of the connected association's list (billing sprint F8). */
@Schema(description = "A monthly invoice of the connected association, list row (billing sprint F8)")
data class AssociationInvoiceSummaryDto(
    val id: UUID,
    @field:Schema(description = "Qonto invoice number (F-AAAA-NNN)")
    val number: String?,
    @field:Schema(description = "Billed month, YYYY-MM", example = "2026-12")
    val periodMonth: String,
    @field:Schema(description = "Amount including VAT")
    val totalAmount: BigDecimal,
    val displayStatus: BillingInvoiceDisplayStatus,
    @field:Schema(
        description = "Date of the status: settlement day (SETTLED), debit date (DEBIT_SCHEDULED, REFUSED_RETRY, " +
            "REFUNDED_RETRY, POSTPONED, DEBIT_SENT); null otherwise",
    )
    val displayDate: LocalDate?,
    @field:Schema(description = "Whether the invoice PDF can be downloaded")
    val pdfAvailable: Boolean,
)

/** Kind of an invoice line: the billed month, or donations of an earlier month billed late. */
enum class AssociationInvoiceLineKind {
    /** Donations of the billed month. */
    MONTH,

    /** Donations of an earlier month, collected after that month was billed (« Dons encaissés en … non facturés »). */
    LATE,
}

/** One donation billed by an invoice line, or counted in the current-month estimate. No donor data. */
@Schema(description = "A donation billed (or to be billed)")
data class AssociationBilledDonationDto(
    @field:Schema(description = "Day the donation was collected, Europe/Paris")
    val date: LocalDate,
    val campaignTitle: String,
    val amount: BigDecimal,
)

/** One line of an invoice, with the donations it bills. */
@Schema(description = "A line of a monthly invoice, with its donations")
data class AssociationInvoiceLineDto(
    val kind: AssociationInvoiceLineKind,
    @field:Schema(description = "Month of the line's donations, YYYY-MM", example = "2026-11")
    val sourceMonth: String,
    @field:Schema(description = "Billed month of the invoice, YYYY-MM", example = "2026-12")
    val periodMonth: String,
    @field:Schema(description = "Sum of the line's donations")
    val baseAmount: BigDecimal,
    @field:Schema(description = "Amount excluding VAT: base × fee rate")
    val netAmount: BigDecimal,
    @field:Schema(description = "The line's donations, oldest first; their amounts sum to baseAmount")
    val donations: List<AssociationBilledDonationDto>,
)

/**
 * CommonLink's bank details for an invoice to pay by transfer (« Régler par virement »), or one postponed by e-mail 5
 * that may still be paid early by transfer until [deadline] (« Régler plus tôt par virement »).
 */
@Schema(description = "Bank details to pay an invoice by transfer")
data class AssociationInvoiceTransferDto(
    val beneficiary: String,
    val iban: String,
    val bic: String,
    @field:Schema(description = "Reference to put on the transfer: the invoice number")
    val reference: String?,
    @field:Schema(description = "Early transfer only: last day to pay by transfer before the postponed debit is created; " +
        "null for an invoice to pay by transfer")
    val deadline: LocalDate? = null,
)

/** One invoice of the connected association, with its lines and their donations (billing sprint F8). */
@Schema(description = "A monthly invoice of the connected association, detail (billing sprint F8)")
data class AssociationInvoiceDetailDto(
    val id: UUID,
    val number: String?,
    @field:Schema(description = "Billed month, YYYY-MM", example = "2026-12")
    val periodMonth: String,
    val displayStatus: BillingInvoiceDisplayStatus,
    val displayDate: LocalDate?,
    val pdfAvailable: Boolean,
    @field:Schema(description = "Fee rate, frozen on the invoice", example = "0.0800")
    val feeRate: BigDecimal,
    @field:Schema(description = "VAT rate, frozen on the invoice", example = "0.2000")
    val vatRate: BigDecimal,
    @field:Schema(description = "Sum of the lines' bases")
    val baseAmount: BigDecimal,
    @field:Schema(description = "Amount excluding VAT")
    val netAmount: BigDecimal,
    val vatAmount: BigDecimal,
    @field:Schema(description = "Amount including VAT")
    val totalAmount: BigDecimal,
    @field:Schema(description = "Lines, oldest source month first (late lines before the month line)")
    val lines: List<AssociationInvoiceLineDto>,
    @field:Schema(description = "Bank details when they are configured: displayStatus TO_PAY_BY_TRANSFER, or POSTPONED by " +
        "e-mail 5 until its transfer deadline (deadline set)")
    val transfer: AssociationInvoiceTransferDto?,
)

/**
 * The stored PDF of a monthly invoice, as downloaded by its association (billing sprint F8).
 *
 * @property fileName Name stored with it (`facture-<Qonto number>.pdf`), sent as the attachment's name.
 * @property pdfBytes The PDF, as downloaded from Qonto.
 */
class BillingInvoicePdfDownload(val fileName: String, val pdfBytes: ByteArray) {
    /** Never prints the bytes. */
    override fun toString(): String = "BillingInvoicePdfDownload(fileName=$fileName, pdf=${pdfBytes.size} bytes)"
}

/** What the next pass of the 1st would bill now, with the donations it would take. */
@Schema(description = "Estimate of the current month")
data class AssociationBillingEstimateDto(
    @field:Schema(description = "Sum of the donations")
    val base: BigDecimal,
    @field:Schema(description = "Amount excluding VAT")
    val net: BigDecimal,
    val vat: BigDecimal,
    @field:Schema(description = "Amount including VAT")
    val total: BigDecimal,
    val donationCount: Int,
    @field:Schema(description = "The donations taken, oldest first")
    val donations: List<AssociationBilledDonationDto>,
)

/** Header of the association's Billing screen (billing sprint F8). */
@Schema(description = "Billing summary of the connected association (billing sprint F8)")
data class AssociationBillingSummaryDto(
    @field:Schema(description = "Estimate of the current month; null when no donation would be billed")
    val estimate: AssociationBillingEstimateDto?,
    @field:Schema(description = "Current month, Europe/Paris, YYYY-MM", example = "2026-12")
    val period: String,
    @field:Schema(description = "Day the current month is invoiced: the 1st of the next month")
    val nextInvoiceDate: LocalDate,
    @field:Schema(description = "The 15th of the next month when a direct debit mandate is in force for it; null otherwise")
    val nextDebitDate: LocalDate?,
    @field:Schema(description = "Whether an invoice is to pay by transfer (displayStatus TO_PAY_BY_TRANSFER)")
    val hasInvoiceToPayByTransfer: Boolean,
    @field:Schema(
        description = "Paris date since which the collection is suspended for non-payment (banner of the Billing screen); " +
            "null when not suspended",
    )
    val nonPaymentSuspendedOn: LocalDate? = null,
    @field:Schema(
        description = "While the collection is suspended for non-payment: the single debit date announced for the invoices " +
            "taken up on a new direct debit mandate and unpaid (« Elles seront prélevées le … »); null when not suspended, " +
            "none is announced yet, or their dates differ",
    )
    val dueInvoicesDebitOn: LocalDate? = null,
)
