package org.commonlink.dto

import java.time.Instant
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
 * What keeps the association from revoking its signed mandate (billing sprint F6 bis): the tab hides the « Révoquer »
 * button. A contract with the front: never rename a value.
 */
enum class DirectDebitMandateRevocationBlocker {
    /** A campaign is published, paused, or waiting for a revert to draft. */
    CAMPAIGN,

    /** An invoice is not paid yet, or a donation collected and not billed yet will be. */
    INVOICE,
}

/**
 * The signature request awaiting its signature on Qonto's page, as CommonLink recorded it ("Demandée le … par …").
 *
 * @param requestedAt When the request was made.
 * @param signerName Signer declared at the request.
 * @param signerRole Signer's role declared at the request.
 */
data class DirectDebitMandatePendingRequest(
    val requestedAt: Instant,
    val signerName: String,
    val signerRole: String,
)

/**
 * The association's SEPA direct debit mandate for the "Mandat de prélèvement" tab: computed from the database only.
 * The mandate fields describe the mandate shown: the signed one (`ACTIVE` or `LAPSED`), else the revoked one while it
 * suspends the collection (`REVOKED`, and `SIGNATURE_IN_PROGRESS` after a revocation); null otherwise.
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
 * @param lapsesOn First day on which the signed mandate is lapsed, without a debit before (36 months).
 * @param lastDebitOn Date of the last debit presented on the mandate; null while none was (written when debits are
 *   presented, not implemented yet).
 * @param revokedOn Date of revocation of the mandate shown, when it is the revoked one.
 * @param pdfAvailable Whether the PDF of the mandate shown is stored (download at `GET .../pdf`).
 * @param collectSuspended Whether donation collection is suspended by a revocation: with [DirectDebitMandateTabState.REVOKED],
 *   and with [DirectDebitMandateTabState.SIGNATURE_IN_PROGRESS] when the new signature follows a revocation.
 * @param pendingRequest The request awaiting its signature, if any (first signature, replacement, new signature after
 *   a revocation).
 * @param lastSignerName Last signer declared by the association, to prefill the form; null before any request.
 * @param lastSignerRole Role of [lastSignerName].
 * @param creditorName CommonLink as SEPA creditor, as on the PDF.
 * @param creditorIdentifier CommonLink's SEPA Creditor Identifier (ICS), as on the PDF.
 * @param revocable Whether `POST .../revocation` would be accepted (F6 bis): a mandate to revoke or cancel, and nothing
 *   keeping a signed one in force.
 * @param revocationBlockedBy What keeps the signed mandate in force; null without a signed mandate or when nothing does.
 * @param revokedByAssociation Whether the revoked mandate suspending the collection was revoked with the « Révoquer »
 *   button (end reason `REVOKED_BY_ASSOCIATION`): the tab and the Billing screen then show neutral information (Q4,
 *   15/12), not the J3 alert. False without such a revoked mandate.
 * @param invoicesToPayByTransfer Whether an invoice is « À régler par virement » ([org.commonlink.service.BillingTransferDueReader]):
 *   the J3 sentence on invoices is shown only then.
 * @param nonPaymentSuspendedOn Paris date since which a curator suspended the collection for non-payment (billing sprint
 *   part 2, point 4): the tab and the Billing screen show banner B4c while set; null when not suspended. Independent of
 *   [state] and [collectSuspended], which read the revocation only.
 * @param dueInvoicesDebitOn While [nonPaymentSuspendedOn] is set: the single debit date announced for the invoices taken
 *   up on a new direct debit mandate and unpaid (banner « Elles seront prélevées le … »,
 *   [org.commonlink.service.BillingTransferDueReader.dueInvoicesDebitOn]); null when not suspended, none is announced
 *   yet, or their dates differ. Same value as the Billing summary's.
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
    val lastDebitOn: LocalDate?,
    val revokedOn: LocalDate?,
    val pdfAvailable: Boolean,
    val collectSuspended: Boolean,
    val pendingRequest: DirectDebitMandatePendingRequest?,
    val lastSignerName: String?,
    val lastSignerRole: String?,
    val creditorName: String,
    val creditorIdentifier: String,
    val revocable: Boolean,
    val revocationBlockedBy: DirectDebitMandateRevocationBlocker?,
    val revokedByAssociation: Boolean,
    val invoicesToPayByTransfer: Boolean,
    val nonPaymentSuspendedOn: LocalDate? = null,
    val dueInvoicesDebitOn: LocalDate? = null,
)
