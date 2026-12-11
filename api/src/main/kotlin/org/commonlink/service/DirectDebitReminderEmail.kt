package org.commonlink.service

import java.math.BigDecimal
import java.time.LocalDate
import java.time.YearMonth

/**
 * The reminder e-mail of an association's debits on one date, sent 5 days before (billing sprint F5, C86; text to be
 * validated by Julian, C87), as handed to [EmailService.sendDirectDebitReminder]. Built by
 * [BillingDebitReminderService]. One e-mail per association and date, listing every invoice debited that day (one
 * debit per invoice).
 *
 * Not a `data class`: [toString] prints neither the address nor the account.
 *
 * @param recipient The association's contact e-mail (decision 11).
 * @param collectionDate The debit date.
 * @param invoices The invoices debited that day, at least one.
 * @param uniqueMandateReference RUM of the mandate debited.
 * @param maskedIban The debited account, masked ([org.commonlink.util.IbanMask]).
 * @param creditorName CommonLink's legal name.
 * @param creditorIcs CommonLink's SEPA Creditor Identifier.
 * @param dashboardUrl Link to the association's space.
 */
class DirectDebitReminderEmail(
    val recipient: String,
    val collectionDate: LocalDate,
    val invoices: List<Invoice>,
    val uniqueMandateReference: String,
    val maskedIban: String,
    val creditorName: String,
    val creditorIcs: String,
    val dashboardUrl: String,
) {
    /** One invoice of the reminder: its number, billed month and amount including VAT. */
    class Invoice(val number: String, val billedMonth: YearMonth, val totalAmount: BigDecimal) {
        override fun toString(): String = "Invoice(number=$number)"
    }

    init {
        require(recipient.isNotBlank()) { "a recipient is required" }
        require(invoices.isNotEmpty()) { "a reminder lists at least one invoice" }
        require(uniqueMandateReference.isNotBlank() && maskedIban.isNotBlank()) { "the RUM and the masked account are required" }
    }

    /** Sum of the amounts debited that day. */
    val total: BigDecimal get() = invoices.fold(BigDecimal.ZERO) { acc, it -> acc + it.totalAmount }

    /** Subject: « Rappel : prélèvement de 100,80 € le vendredi 15 janvier 2027 ». */
    fun subject(): String =
        "Rappel : prélèvement de ${MonthlyInvoiceTexts.euros(total)} le ${MonthlyInvoiceTexts.longDate(collectionDate)}"

    /** Neither the address nor the account. */
    override fun toString(): String = "DirectDebitReminderEmail(collectionDate=$collectionDate, invoices=${invoices.size})"
}
