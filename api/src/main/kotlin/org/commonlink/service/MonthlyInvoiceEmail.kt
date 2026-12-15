package org.commonlink.service

import org.commonlink.entity.BillingInvoiceSendChannel
import org.commonlink.entity.BillingInvoiceSettlement
import java.math.BigDecimal
import java.time.LocalDate
import java.time.YearMonth

/**
 * CommonLink's monthly invoice e-mail (billing sprint F4, plan F4.5), e-mail 1 of Julian's texts of 10/12/2026, as
 * handed to [EmailService.sendMonthlyInvoice]: the prior notification of the debit. Built by [MonthlyInvoiceDeliverer];
 * two versions ([channel]) and two settlement blocks ([settlement]).
 *
 * Both versions end their first paragraph with « Vous la retrouvez aussi dans votre espace, rubrique Facturation :
 * {lien} » (Julian's text of 10/12/2026, once the Billing screen is online: billing sprint F8).
 *
 * Not a `data class`: [toString] prints neither the address, nor an IBAN, nor the PDF.
 *
 * @param recipient The association's contact e-mail (decision 11).
 * @param invoiceNumber The number Qonto gave the invoice.
 * @param billedMonth The billed month.
 * @param baseAmount The invoice's base (donations collected it bills), scale 2: « soit {base} ».
 * @param feeRate The invoice's frozen fee rate, a fraction (`0.0800`): « 8 % HT ».
 * @param totalAmount Amount including VAT, scale 2.
 * @param dueDate Due date printed on the Qonto invoice.
 * @param settlementDate The date the e-mail announces: the debit date, or the last day of the transfer. [dueDate] unless
 *   the e-mail leaves with less than [BillingPeriod.MIN_NOTICE_DAYS] days before it, or after it, then a later 15th
 *   ([BillingPeriod.announcedSettlementDateOf]); never before [dueDate].
 * @param channel [BillingInvoiceSendChannel.EMAIL]: the PDF is attached; [BillingInvoiceSendChannel.E_INVOICE]: sent by
 *   the e-invoicing network, no attachment.
 * @param settlement What the e-mail announces.
 * @param uniqueMandateReference RUM of the approved direct debit mandate; required for a direct debit, null otherwise.
 * @param maskedIban The debited account, masked ([org.commonlink.util.IbanMask]); required for a direct debit, null
 *   otherwise.
 * @param creditorIcs CommonLink's SEPA Creditor Identifier.
 * @param creditorIban **Our** IBAN, for a transfer only (billing invariant on IBANs, decision 30); null otherwise.
 * @param creditorBic Our BIC, for a transfer, when Qonto gives it.
 * @param pdfFileName Name of the attached PDF; required for the [BillingInvoiceSendChannel.EMAIL] version only.
 * @param pdfBytes The stored PDF; required for the [BillingInvoiceSendChannel.EMAIL] version only.
 * @param invoicesPageUrl Full URL of the association's Billing screen (`app.frontend-url` + `BILLING_INVOICES_PAGE_PATH`).
 */
class MonthlyInvoiceEmail(
    val recipient: String,
    val invoiceNumber: String,
    val billedMonth: YearMonth,
    val baseAmount: BigDecimal,
    val feeRate: BigDecimal,
    val totalAmount: BigDecimal,
    val dueDate: LocalDate,
    val settlementDate: LocalDate,
    val channel: BillingInvoiceSendChannel,
    val settlement: BillingInvoiceSettlement,
    val uniqueMandateReference: String?,
    val maskedIban: String?,
    val creditorIcs: String,
    val creditorIban: String?,
    val creditorBic: String?,
    val pdfFileName: String?,
    val pdfBytes: ByteArray?,
    val invoicesPageUrl: String,
) {
    init {
        require(recipient.isNotBlank()) { "a recipient is required" }
        require(invoicesPageUrl.isNotBlank()) { "the link to the Billing screen is required" }
        require(!settlementDate.isBefore(dueDate)) { "the announced date is never before the printed due date" }
        when (settlement) {
            BillingInvoiceSettlement.DIRECT_DEBIT -> require(!uniqueMandateReference.isNullOrBlank() && !maskedIban.isNullOrBlank() && creditorIban == null) {
                "a direct debit needs the RUM and the masked account, and never carries our IBAN"
            }
            BillingInvoiceSettlement.TRANSFER -> require(!creditorIban.isNullOrBlank()) { "a transfer needs our IBAN" }
        }
        when (channel) {
            BillingInvoiceSendChannel.EMAIL -> require(!pdfFileName.isNullOrBlank() && pdfBytes != null && pdfBytes.isNotEmpty()) {
                "the PDF version needs its PDF"
            }
            BillingInvoiceSendChannel.E_INVOICE -> require(pdfBytes == null) { "the e-invoicing version carries no PDF" }
        }
    }

    /** True when the announced date is not the printed due date (the e-mail left too late for it). */
    val settlementMoved: Boolean get() = settlementDate != dueDate

    /**
     * Subject: « Votre facture CommonLink de décembre 2026 : prélèvement de 96,00 € le vendredi 15 janvier 2027 » (the
     * announced date, Julian's e-mail 1), or « … : 96,00 € à régler par virement » for a transfer.
     */
    fun subject(): String {
        val head = "Votre facture CommonLink de ${MonthlyInvoiceTexts.month(billedMonth)}"
        val amount = MonthlyInvoiceTexts.euros(totalAmount)
        return when (settlement) {
            BillingInvoiceSettlement.DIRECT_DEBIT -> "$head : prélèvement de $amount le ${MonthlyInvoiceTexts.longDate(settlementDate)}"
            BillingInvoiceSettlement.TRANSFER -> "$head : $amount à régler par virement"
        }
    }

    /** Neither the address, nor an IBAN, nor the PDF bytes. */
    override fun toString(): String =
        "MonthlyInvoiceEmail(invoiceNumber=$invoiceNumber, channel=$channel, settlement=$settlement, pdf=${pdfBytes?.size ?: 0} bytes)"
}
