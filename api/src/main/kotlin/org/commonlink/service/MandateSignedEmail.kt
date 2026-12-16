package org.commonlink.service

import java.math.BigDecimal
import java.time.LocalDate
import java.time.YearMonth

/**
 * The e-mail announcing the invoices due taken up on a newly signed SEPA direct debit mandate (billing sprint F6 bis,
 * plan H; text of Julian of 15/12/2026), as handed to [EmailService.sendMandateSigned]. Built by
 * [DirectDebitMandateNoticeService] when the notice leaves: it is the prior notification of these debits (amounts,
 * date, the new mandate's RUM and account), at least 10 days before their date. Never our IBAN: these invoices are
 * debited.
 *
 * Not a `data class`: [toString] prints neither the address nor an account.
 *
 * @param recipient The association's contact e-mail.
 * @param signedOn The day the mandate was signed (UTC day, as the mandate tab and PDF show it).
 * @param collectionDate The debit date of every invoice listed.
 * @param maskedIban The debited account, masked as the mandate tab shows it.
 * @param uniqueMandateReference The RUM of the new mandate.
 * @param collectionResumed The donation collection was suspended by the revocation of the previous mandate while a
 *   campaign is published or paused, and resumes with this one: « La collecte de vos campagnes reprend. ».
 * @param invoices The invoices debited on [collectionDate], oldest first; never empty.
 */
class MandateSignedEmail(
    val recipient: String,
    val signedOn: LocalDate,
    val collectionDate: LocalDate,
    val maskedIban: String,
    val uniqueMandateReference: String,
    val collectionResumed: Boolean,
    val invoices: List<Invoice>,
) {
    /** One invoice debited: its number (also the debit reference), billed month and amount including VAT. */
    class Invoice(val number: String, val billedMonth: YearMonth, val totalAmount: BigDecimal) {
        override fun toString(): String = "Invoice(number=$number)"
    }

    init {
        require(recipient.isNotBlank()) { "a recipient is required" }
        require(invoices.isNotEmpty()) { "the e-mail announces at least one invoice" }
        require(uniqueMandateReference.isNotBlank() && maskedIban.isNotBlank()) { "the new mandate's RUM and account are required" }
    }

    /** Sum of the amounts debited on [collectionDate]. */
    fun total(): BigDecimal = invoices.fold(BigDecimal.ZERO) { sum, invoice -> sum + invoice.totalAmount }

    /** Subject (draft K1): « Mandat de prélèvement signé : vos factures dues seront prélevées le {date} ». */
    fun subject(): String = "Mandat de prélèvement signé : vos factures dues seront prélevées le ${MonthlyInvoiceTexts.longDate(collectionDate)}"

    /** Neither the address nor an account. */
    override fun toString(): String = "MandateSignedEmail(collectionDate=$collectionDate, invoices=${invoices.size})"
}
