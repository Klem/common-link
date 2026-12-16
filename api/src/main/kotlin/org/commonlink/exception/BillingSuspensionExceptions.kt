package org.commonlink.exception

import org.springframework.http.HttpStatus

/**
 * Machine-readable reasons a curator's suspension for non-payment, or its manual lifting, is refused (billing sprint part
 * 2, point 4, F9), returned as the `code` property of a 409 Problem Detail. Codes are a contract with the front (curator
 * card « Factures CommonLink »): never rename one.
 */
enum class BillingSuspensionErrorCode {
    /** No invoice of the association is « À régler par virement »: nothing justifies a suspension. */
    BILLING_NOTHING_TO_PAY_BY_TRANSFER,

    /** The association's collection is already suspended for non-payment. */
    BILLING_ALREADY_SUSPENDED,

    /** The association's collection is not suspended for non-payment: nothing to lift. */
    BILLING_NOT_SUSPENDED,
}

/**
 * A suspension for non-payment, or its lifting, conflicts with the association's state (HTTP 409 with the [code]
 * property). Its message names the association id only, never the reason.
 */
class BillingSuspensionConflictException(val code: BillingSuspensionErrorCode, message: String) :
    CodedAppException(code.name, message, HttpStatus.CONFLICT)
