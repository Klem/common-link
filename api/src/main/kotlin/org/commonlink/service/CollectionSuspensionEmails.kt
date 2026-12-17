package org.commonlink.service

import java.time.LocalDate

/**
 * The e-mail telling an association its collection is suspended for non-payment (Julian's text of 17/12/2026), as
 * handed to [EmailService.sendCollectionSuspended]. Built by [BillingSuspensionNoticeService] when the notice leaves,
 * from what is due at that moment. Never the curator's reason. FR only.
 *
 * Not a `data class`: [toString] prints neither the address nor the link.
 *
 * @param recipient The association's contact e-mail.
 * @param formalNoticeSentOn The day the formal notice was sent (« Comme annoncé dans notre message du … »).
 * @param suspendedOn The Paris day of the suspension.
 * @param invoiceNumbers The numbers of the invoices due ([BillingTransferDueReader.invoicesDue]), oldest month first;
 *   never empty. One number gives the singular (D4 of the plan).
 * @param byTransfer Every invoice listed is « à régler par virement »: « La collecte reprend dès leur règlement par
 *   virement, avec les coordonnées… »; false when one was taken up on a new direct debit mandate meanwhile (D6 of the
 *   plan): « La collecte reprend dès leur règlement : … ».
 * @param invoicesPageUrl The association's Billing screen, the same link as the invoice e-mail's.
 */
class CollectionSuspendedEmail(
    val recipient: String,
    val formalNoticeSentOn: LocalDate,
    val suspendedOn: LocalDate,
    val invoiceNumbers: List<String>,
    val byTransfer: Boolean,
    val invoicesPageUrl: String,
) {
    init {
        require(recipient.isNotBlank()) { "a recipient is required" }
        require(invoiceNumbers.isNotEmpty()) { "the e-mail names at least one invoice due" }
        require(invoicesPageUrl.isNotBlank()) { "the Billing screen link is required" }
    }

    /** Whether one invoice only is due (D4: singular). */
    val single: Boolean get() = invoiceNumbers.size == 1

    /** The numbers as French prose: `F-1`, `F-1 et F-2`, `F-1, F-2 et F-3`. */
    fun numbersText(): String =
        if (single) invoiceNumbers.single() else invoiceNumbers.dropLast(1).joinToString(", ") + " et " + invoiceNumbers.last()

    /** Julian's subject of 17/12/2026. */
    fun subject(): String = SUBJECT

    /** Neither the address nor the link. */
    override fun toString(): String =
        "CollectionSuspendedEmail(suspendedOn=$suspendedOn, invoices=${invoiceNumbers.size}, byTransfer=$byTransfer)"

    companion object {
        /** « La collecte de vos campagnes est suspendue ». */
        const val SUBJECT = "La collecte de vos campagnes est suspendue"
    }
}

/**
 * The e-mail telling an association its collection resumes after a suspension for non-payment was lifted, by hand or
 * automatically (Julian's text of 17/12/2026), as handed to [EmailService.sendCollectionResumed]. Sent only when the
 * suspension e-mail had left and the collection is not stopped for another reason ([BillingSuspensionNoticeService]).
 * FR only.
 *
 * @param recipient The association's contact e-mail.
 */
class CollectionResumedEmail(val recipient: String) {
    init {
        require(recipient.isNotBlank()) { "a recipient is required" }
    }

    /** Julian's subject of 17/12/2026. */
    fun subject(): String = SUBJECT

    /** Not the address. */
    override fun toString(): String = "CollectionResumedEmail"

    companion object {
        /** « La collecte de vos campagnes reprend ». */
        const val SUBJECT = "La collecte de vos campagnes reprend"
    }
}
