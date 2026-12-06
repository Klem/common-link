package org.commonlink.dto

import java.time.LocalDate

/**
 * State of the association's SEPA direct debit mandate, as the "Mandat de prélèvement" tab shows it. A contract with the
 * front: never rename a value.
 */
enum class DirectDebitMandateTabState {
    /** No mandate signed, none awaiting its signature; collection not suspended. */
    NONE,

    /**
     * A mandate awaits its signature on Qonto's page, no signed mandate: a first signature, or a new one after a
     * revocation (then `collectSuspended` is true until it is signed).
     */
    SIGNATURE_IN_PROGRESS,

    /** A signed mandate, not lapsed: publication allowed. */
    ACTIVE,

    /** A signed mandate, lapsed (36 months without a debit): publication refused, collection not blocked. */
    LAPSED,

    /**
     * The last signed mandate was revoked, none replaces it and none awaits its signature: publication refused,
     * collection suspended.
     */
    REVOKED,
}

/**
 * The association's SEPA direct debit mandate for the "Mandat de prélèvement" tab: computed from the database only.
 * The mandate fields describe the signed mandate (`ACTIVE` or `LAPSED`) and are null otherwise.
 *
 * @param state See [DirectDebitMandateTabState].
 * @param replacementInProgress True when a new mandate (account change, lapsed mandate) awaits its signature while the
 *   signed one stays in force.
 * @param uniqueMandateReference The RUM.
 * @param maskedIban The debited account, first and last 4 characters only.
 * @param signedOn Date of signature at Qonto.
 * @param signerName Signer declared at the request.
 * @param signerRole Signer's role declared at the request.
 * @param signaturePlace Place of signature declared at the request.
 * @param lapsesOn First day on which the mandate is lapsed, without a debit before (36 months).
 * @param pdfAvailable Whether the mandate's PDF is stored (download at `GET .../pdf`).
 * @param collectSuspended Whether donation collection is suspended by a revocation: with [DirectDebitMandateTabState.REVOKED],
 *   and with [DirectDebitMandateTabState.SIGNATURE_IN_PROGRESS] when the new signature follows a revocation.
 */
data class DirectDebitMandateStateResponse(
    val state: DirectDebitMandateTabState,
    val replacementInProgress: Boolean,
    val uniqueMandateReference: String?,
    val maskedIban: String?,
    val signedOn: LocalDate?,
    val signerName: String?,
    val signerRole: String?,
    val signaturePlace: String?,
    val lapsesOn: LocalDate?,
    val pdfAvailable: Boolean,
    val collectSuspended: Boolean,
)
