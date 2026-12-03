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

    /** The "Je suis habilité(e)…" box is not ticked (422). */
    AUTHORISATION_REQUIRED,

    /** Another signature request of the association is already in flight (409). */
    SIGNATURE_ALREADY_IN_PROGRESS,
}

/**
 * A signature request broke one of the signer rules (HTTP 422 with the [code] property). Its message never echoes the
 * submitted name or role.
 */
class DirectDebitMandateInvalidException(val code: DirectDebitMandateErrorCode, message: String) :
    CodedAppException(code.name, message, HttpStatus.UNPROCESSABLE_CONTENT)

/**
 * A signature request was refused because another one of the association is in flight (HTTP 409, `code:
 * SIGNATURE_ALREADY_IN_PROGRESS`): requested and not yet created at Qonto, or created and awaiting its signature.
 */
class DirectDebitMandateConflictException(val code: DirectDebitMandateErrorCode, message: String) :
    CodedAppException(code.name, message, HttpStatus.CONFLICT)
