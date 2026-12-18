package org.commonlink.exception

import org.springframework.http.HttpStatus

/**
 * Machine-readable reasons a signature request of the SEPA direct debit mandate is refused, returned as the `code`
 * property of the Problem Detail. The front (S6.2 of the SEPA mandate sprint) must check the same rules before sending
 * (rule 8). Codes are a contract with the front: never rename one.
 *
 * The signer rules are checked in the declaration order below (the order of the form), the first failing one wins.
 */
enum class DirectDebitMandateErrorCode {
    /** The trimmed signer name is empty (422). */
    SIGNER_NAME_REQUIRED,

    /** The trimmed signer name is longer than the maximum (422). */
    SIGNER_NAME_TOO_LONG,

    /** The trimmed signer role is empty (422). */
    SIGNER_ROLE_REQUIRED,

    /** The trimmed signer role is longer than the maximum (422). */
    SIGNER_ROLE_TOO_LONG,

    /** The trimmed place of signature is empty (422). */
    SIGNATURE_PLACE_REQUIRED,

    /** The trimmed place of signature is longer than the maximum (422). */
    SIGNATURE_PLACE_TOO_LONG,

    /** The "Je suis habilité(e)…" box is not ticked (422). */
    AUTHORISATION_REQUIRED,

    /** Another signature request of the association is already in flight, or being created at Qonto (409). */
    SIGNATURE_ALREADY_IN_PROGRESS,

    /** The association already has a signed mandate (409): a new one goes through the replacement request. */
    MANDATE_ALREADY_ACTIVE,

    /** Qonto refused or did not answer a mandate call (502); a technical alert is raised. */
    QONTO_UNAVAILABLE,

    /**
     * Qonto refuses to cancel the mandate (`mandate_not_cancelable`, 422): a collection is being processed, or the
     * mandate is already in a final state. The front shows Qonto's message (decision 28).
     */
    MANDATE_NOT_CANCELABLE,

    /**
     * The association has no signed (`APPROVED`) mandate: no PDF to serve (404, nor a revoked mandate suspending the
     * collection; also when the mandate has no stored PDF, not expected), nothing to replace (409), nothing to revoke
     * (409, nor any mandate awaiting its signature).
     */
    NO_ACTIVE_MANDATE,

    /**
     * "Reprendre la signature" (S6.2): no signing link to reopen (409), because no mandate awaits its signature, or Qonto
     * no longer offers its link (expired, declined, canceled). The front opens the signer form again: a new mandate
     * needs the "Je suis habilité(e)…" box ticked again.
     */
    SIGNATURE_LINK_EXPIRED,

    /**
     * Revocation refused while a signed mandate is in force (409, billing sprint F6 bis): a campaign of the association
     * is published, paused or waiting for a revert to draft. The tab hides the button and shows « Pour arrêter… ».
     */
    REVOCATION_BLOCKED_BY_CAMPAIGN,

    /**
     * Revocation refused while a signed mandate is in force (409, billing sprint F6 bis): an invoice is not paid yet, or a
     * donation collected and not billed yet will be. The mandate ends by itself once everything is paid.
     */
    REVOCATION_BLOCKED_BY_INVOICE,

    /**
     * « Annuler cette demande » (Q6, 15/12): no signature request awaits its signature (409), it was signed, expired or
     * canceled meanwhile. The front re-reads the state.
     */
    NO_PENDING_REQUEST,
}

/**
 * A signature request broke one of the signer rules (HTTP 422 with the [code] property). Its message never echoes the
 * submitted name, role or place.
 */
class DirectDebitMandateInvalidException(val code: DirectDebitMandateErrorCode, message: String) :
    CodedAppException(code.name, message, HttpStatus.UNPROCESSABLE_CONTENT)

/**
 * A mandate request was refused (HTTP 409) with `code`:
 * - `SIGNATURE_ALREADY_IN_PROGRESS`: another request of the association is in flight, requested and not yet created
 *   at Qonto;
 * - `MANDATE_ALREADY_ACTIVE`: a signature request while the association already has a signed mandate;
 * - `NO_ACTIVE_MANDATE`: a replacement request without a signed mandate, or a revocation with nothing to revoke;
 * - `SIGNATURE_LINK_EXPIRED`: a resumed signature with no link to reopen;
 * - `REVOCATION_BLOCKED_BY_CAMPAIGN`, `REVOCATION_BLOCKED_BY_INVOICE`: a revocation while the signed mandate must stay
 *   in force (F6 bis);
 * - `NO_PENDING_REQUEST`: « Annuler cette demande » with no request awaiting its signature (Q6).
 */
class DirectDebitMandateConflictException(val code: DirectDebitMandateErrorCode, message: String) :
    CodedAppException(code.name, message, HttpStatus.CONFLICT)

/**
 * No mandate PDF to download (HTTP 404, `code: NO_ACTIVE_MANDATE`): the association has no signed mandate nor a revoked
 * one suspending the collection, or that mandate has no stored PDF. Its message names no association.
 */
class DirectDebitMandateNotFoundException(message: String) :
    CodedAppException(DirectDebitMandateErrorCode.NO_ACTIVE_MANDATE.name, message, HttpStatus.NOT_FOUND)

/**
 * A mandate call to Qonto failed (HTTP 502, `code: QONTO_UNAVAILABLE`): Qonto refused it or did not answer. The
 * request is closed on our side (`CREATION_FAILED` for a creation) and can be made again.
 */
class DirectDebitMandateUpstreamException(message: String) :
    CodedAppException(DirectDebitMandateErrorCode.QONTO_UNAVAILABLE.name, message, HttpStatus.BAD_GATEWAY)

/**
 * Qonto answered 404 for a mandate we know (re-read or cancellation): not a step of a mandate's life (expired, declined
 * and canceled mandates are still read with 200), but a demo run restarted, a connection to another Qonto organization,
 * a sandbox reset or a wrong id (decided 04/12). HTTP 502 `QONTO_UNAVAILABLE` if it reaches an endpoint.
 *
 * @param closed True when the mandate was awaiting its signature and is now closed (`UNRECOGNISED`): the next request
 *   creates a new mandate. False when it kept its status (a signed mandate is never closed on a 404).
 */
class DirectDebitMandateVanishedException(val closed: Boolean, message: String) :
    CodedAppException(DirectDebitMandateErrorCode.QONTO_UNAVAILABLE.name, message, HttpStatus.BAD_GATEWAY)

/** Qonto refused to cancel the mandate (HTTP 422, `code: MANDATE_NOT_CANCELABLE`, decision 28). */
class DirectDebitMandateNotCancelableException(message: String) :
    CodedAppException(DirectDebitMandateErrorCode.MANDATE_NOT_CANCELABLE.name, message, HttpStatus.UNPROCESSABLE_CONTENT)
