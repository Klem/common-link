package org.commonlink.service

import java.math.BigDecimal
import java.time.LocalDate
import java.time.YearMonth

/**
 * The e-mail of a revoked SEPA direct debit mandate (billing sprint F6 bis, plan F; e-mail 7 of Julian's texts of
 * 10/12/2026), as handed to [EmailService.sendMandateRevoked]. Built by [DirectDebitMandateNoticeService] when the
 * notice leaves, from what is true at that moment: the collection suspended while a campaign is published or paused,
 * the invoices still to pay by transfer. Carries **our** IBAN when invoices are listed: the transfer is the only way
 * left until a new mandate is signed.
 *
 * Not a `data class`: [toString] prints neither the address nor an account.
 *
 * @param recipient The association's contact e-mail.
 * @param revokedOn The Paris day the mandate was revoked (opening of the e-mail).
 * @param rejectedInvoiceNumber The invoice whose debit the bank rejected for a revocation reason (MD01, AC06): the
 *   rejection opening replaces the revocation date; null for any other revocation.
 * @param collectionSuspended Whether a campaign of the association is published or paused: the subject and the
 *   suspension paragraph.
 * @param invoices The invoices to pay by transfer, oldest first; may be empty when [collectionSuspended].
 * @param creditorIban Our IBAN (the settlement account); required when [invoices] is not empty.
 * @param creditorBic Our BIC, when Qonto gives it.
 */
class MandateRevokedEmail(
    val recipient: String,
    val revokedOn: LocalDate,
    val rejectedInvoiceNumber: String?,
    val collectionSuspended: Boolean,
    val invoices: List<Invoice>,
    val creditorIban: String?,
    val creditorBic: String?,
) {
    /** One invoice to pay by transfer: its number (also the transfer reference), billed month and amount including VAT. */
    class Invoice(val number: String, val billedMonth: YearMonth, val totalAmount: BigDecimal) {
        override fun toString(): String = "Invoice(number=$number)"
    }

    init {
        require(recipient.isNotBlank()) { "a recipient is required" }
        require(collectionSuspended || invoices.isNotEmpty()) { "e-mail 7 announces a suspension or invoices to pay" }
        require(invoices.isEmpty() || !creditorIban.isNullOrBlank()) { "our IBAN is required to list invoices" }
    }

    /**
     * Subject, Julian's e-mail 7: « Mandat de prélèvement révoqué : collecte suspendue » while a campaign is published
     * or paused, « Mandat de prélèvement révoqué : factures à régler par virement » otherwise.
     */
    fun subject(): String =
        if (collectionSuspended) {
            "Mandat de prélèvement révoqué : collecte suspendue"
        } else {
            "Mandat de prélèvement révoqué : factures à régler par virement"
        }

    /** Neither the address nor an account. */
    override fun toString(): String =
        "MandateRevokedEmail(revokedOn=$revokedOn, rejection=${rejectedInvoiceNumber != null}, " +
            "collectionSuspended=$collectionSuspended, invoices=${invoices.size})"
}
