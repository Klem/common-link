package org.commonlink.dto

import io.swagger.v3.oas.annotations.media.Schema

/**
 * Body of `POST /api/association/direct-debit-mandate/signature`: what the association declares before Qonto's signing
 * page opens (decision 13 of the SEPA mandate sprint). Every field is checked by the service, in the order of the form,
 * with a coded 422 (`SIGNER_NAME_REQUIRED`, `SIGNER_NAME_TOO_LONG`, `SIGNER_ROLE_REQUIRED`, `SIGNER_ROLE_TOO_LONG`,
 * `SIGNATURE_PLACE_REQUIRED`, `SIGNATURE_PLACE_TOO_LONG`, `AUTHORISATION_REQUIRED`), so that a request built by hand is
 * refused like the form (rule 8).
 *
 * @param signerName Full name of the person signing (trimmed, 255 characters at most).
 * @param signerRole Their role in the association (trimmed, 100 characters at most).
 * @param signaturePlace Place of signature (trimmed, 100 characters at most); the front (S6.2) is to prefill it with
 *   the head office's city, editable (decision 19: Qonto's signing page does not ask for it).
 * @param authorised The "Je suis habilité(e) à autoriser les prélèvements…" box; must be true.
 */
data class DirectDebitMandateSignatureRequest(
    @field:Schema(description = "Full name of the signer, 255 characters at most once trimmed", example = "Marie Dupont")
    val signerName: String? = null,
    @field:Schema(description = "Role of the signer in the association, 100 characters at most once trimmed", example = "Trésorière")
    val signerRole: String? = null,
    @field:Schema(description = "Place of signature, 100 characters at most once trimmed", example = "Poitiers")
    val signaturePlace: String? = null,
    @field:Schema(description = "The signer confirms they may authorise direct debits on the association's account")
    val authorised: Boolean? = null,
) {
    /** Never prints the name (personal data). */
    override fun toString(): String = "DirectDebitMandateSignatureRequest(authorised=$authorised)"
}

/**
 * Answer of `POST /api/association/direct-debit-mandate/signature`.
 *
 * @param signUrl Qonto's signing page of the mandate, opened by the browser (the signature happens there only).
 */
data class DirectDebitMandateSignatureResponse(
    @field:Schema(description = "Qonto's signing page of the SEPA direct debit mandate")
    val signUrl: String,
) {
    /** Never prints the link. */
    override fun toString(): String = "DirectDebitMandateSignatureResponse(***)"
}
