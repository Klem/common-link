package org.commonlink.exception

import org.springframework.http.HttpStatus

/**
 * Machine-readable reasons a curator's contestation of an invoice, or its lifting, is refused (billing sprint F6, plan
 * F), returned as the `code` property of a 409 Problem Detail. Codes are a contract with the front (F8 part 2 button):
 * never rename one.
 */
enum class BillingContestErrorCode {
    /** The invoice is not due from the association: not sent yet, or already paid. */
    BILLING_INVOICE_NOT_CONTESTABLE,

    /** The invoice is already contested. */
    BILLING_INVOICE_ALREADY_CONTESTED,

    /** The invoice is not contested: nothing to lift. */
    BILLING_INVOICE_NOT_CONTESTED,
}

/**
 * A contestation, or its lifting, conflicts with the invoice's state (HTTP 409 with the [code] property). Its message
 * names the invoice id and its status only.
 */
class BillingContestConflictException(val code: BillingContestErrorCode, message: String) :
    CodedAppException(code.name, message, HttpStatus.CONFLICT)
