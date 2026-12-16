package org.commonlink.service

import org.commonlink.entity.BillingInvoiceNoticeKind
import java.math.BigDecimal
import java.time.LocalDate
import java.time.YearMonth

/**
 * The notice of the next presentation of a debit that failed (billing sprint F6; e-mails 3, 4 and 5 of Julian's texts of
 * 10/12/2026, and the e-mail of a debit not presented through no fault of the association, Julian's rule of 15/12/2026),
 * as handed to [EmailService.sendDebitNotice]. Built by [BillingNoticeService]; it is the prior
 * notification of that presentation (date at least 10 days after it, amount, RUM). The association's IBAN is masked;
 * never our IBAN.
 *
 * Not a `data class`: [toString] prints neither the address nor the account.
 *
 * @param recipient The association's contact e-mail.
 * @param kind [BillingInvoiceNoticeKind.REFUSED] (e-mail 3), [BillingInvoiceNoticeKind.REFUNDED] (e-mail 4),
 *   [BillingInvoiceNoticeKind.POSTPONED] (e-mail 5) or [BillingInvoiceNoticeKind.RETRY] (no fault of the association).
 * @param invoiceNumber The Qonto number of the invoice.
 * @param billedMonth The month of the invoice's donations.
 * @param totalAmount The amount debited, including VAT.
 * @param collectionDate The date of the next presentation.
 * @param maskedIban The account debited, masked ([org.commonlink.util.IbanMask]).
 * @param uniqueMandateReference RUM of the mandate debited.
 * @param asksForAnotherAccount E-mail 3 only: the bank says the account can no longer be debited (AC01, AC04, AG01).
 * @param alongsideMonth E-mail 5 only: the month of another invoice debited the same day, when one is announced.
 * @param transferDeadline E-mail 5 only: the last day for a transfer ([BillingPeriod.transferDeadlineOf]).
 * @param invoicesPageUrl E-mail 5 only: the Billing screen, where the invoice's transfer details are.
 */
class DebitNoticeEmail(
    val recipient: String,
    val kind: BillingInvoiceNoticeKind,
    val invoiceNumber: String,
    val billedMonth: YearMonth,
    val totalAmount: BigDecimal,
    val collectionDate: LocalDate,
    val maskedIban: String,
    val uniqueMandateReference: String,
    val asksForAnotherAccount: Boolean = false,
    val alongsideMonth: YearMonth? = null,
    val transferDeadline: LocalDate? = null,
    val invoicesPageUrl: String? = null,
) {
    init {
        require(recipient.isNotBlank()) { "a recipient is required" }
        require(kind != BillingInvoiceNoticeKind.TRANSFER) { "a transfer is asked by TransferDueEmail" }
        require(uniqueMandateReference.isNotBlank() && maskedIban.isNotBlank()) { "the RUM and the masked account are required" }
        require(kind != BillingInvoiceNoticeKind.POSTPONED || (transferDeadline != null && !invoicesPageUrl.isNullOrBlank())) {
            "a postponement gives the transfer deadline and the Billing screen"
        }
    }

    /**
     * Subject, Julian's texts: « Prélèvement refusé : nouvelle présentation le … » (3), « Prélèvement remboursé : nouvelle
     * présentation le … » (4), « Facture n° … : prélèvement reporté au … » (5 and the retry).
     */
    fun subject(): String {
        val date = MonthlyInvoiceTexts.longDate(collectionDate)
        return when (kind) {
            BillingInvoiceNoticeKind.REFUSED -> "Prélèvement refusé : nouvelle présentation le $date"
            BillingInvoiceNoticeKind.REFUNDED -> "Prélèvement remboursé : nouvelle présentation le $date"
            BillingInvoiceNoticeKind.POSTPONED, BillingInvoiceNoticeKind.RETRY -> "Facture n° $invoiceNumber : prélèvement reporté au $date"
            BillingInvoiceNoticeKind.TRANSFER -> error("a transfer is asked by TransferDueEmail")
        }
    }

    /** Neither the address nor the account. */
    override fun toString(): String = "DebitNoticeEmail(kind=$kind, invoiceNumber=$invoiceNumber, collectionDate=$collectionDate)"
}

/**
 * The request to pay an invoice by transfer (billing sprint F6; e-mail 6 of Julian's texts of 10/12/2026), as handed to
 * [EmailService.sendTransferDue]. Built by [BillingNoticeService]. Carries **our** IBAN: the transfer is the only way left.
 *
 * Not a `data class`: [toString] prints neither the address nor an account.
 *
 * @param recipient The association's contact e-mail.
 * @param afterRefund Variant B (refunded while the mandate has ended); otherwise variant A (the postponement failed).
 * @param invoiceNumber The Qonto number of the invoice, also the transfer reference (J14).
 * @param billedMonth The month of the invoice's donations.
 * @param totalAmount The amount due, including VAT.
 * @param failedCollectionDate Variant A: the date of the postponed debit that failed.
 * @param creditorIban Our IBAN (the settlement account).
 * @param creditorBic Our BIC, when Qonto gives it.
 */
class TransferDueEmail(
    val recipient: String,
    val afterRefund: Boolean,
    val invoiceNumber: String,
    val billedMonth: YearMonth,
    val totalAmount: BigDecimal,
    val failedCollectionDate: LocalDate,
    val creditorIban: String,
    val creditorBic: String?,
) {
    init {
        require(recipient.isNotBlank()) { "a recipient is required" }
        require(creditorIban.isNotBlank()) { "our IBAN is required" }
    }

    /** Subject, Julian's e-mail 6: « Facture n° … à régler par virement ». */
    fun subject(): String = "Facture n° $invoiceNumber à régler par virement"

    /** Neither the address nor an account. */
    override fun toString(): String = "TransferDueEmail(invoiceNumber=$invoiceNumber, afterRefund=$afterRefund)"
}
