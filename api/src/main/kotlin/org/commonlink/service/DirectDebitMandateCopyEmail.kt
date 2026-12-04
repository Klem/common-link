package org.commonlink.service

/**
 * The copy e-mail of a signed SEPA direct debit mandate (decision 15), as handed to
 * [EmailService.sendDirectDebitMandateCopy]: the mandate's information as text, and its PDF attached. Built by
 * [DirectDebitMandateCopySender]; the IBAN is already masked.
 *
 * Not a `data class`: [toString] prints neither the addresses nor the bytes.
 *
 * @param recipients The signer's account e-mail, then the association's contact e-mail if different (deduplicated).
 * @param associationName The association whose account is debited.
 * @param uniqueMandateReference RUM given by Qonto.
 * @param maskedIban The debited account, masked ([org.commonlink.util.IbanMask]).
 * @param signedOn Signature date, `dd/MM/yyyy`.
 * @param signerName Signer's name, as declared in the request.
 * @param signerRole Signer's role, as declared in the request.
 * @param creditorName CommonLink's legal name.
 * @param creditorIcs CommonLink's SEPA Creditor Identifier.
 * @param fileName Name of the attached PDF.
 * @param pdfBytes The stored PDF of the mandate.
 */
class DirectDebitMandateCopyEmail(
    val recipients: List<String>,
    val associationName: String,
    val uniqueMandateReference: String,
    val maskedIban: String,
    val signedOn: String,
    val signerName: String,
    val signerRole: String,
    val creditorName: String,
    val creditorIcs: String,
    val fileName: String,
    val pdfBytes: ByteArray,
) {
    /** Never prints the addresses nor the PDF. */
    override fun toString(): String =
        "DirectDebitMandateCopyEmail(recipients=${recipients.size}, fileName=$fileName, pdf=${pdfBytes.size} bytes)"
}
