package org.commonlink.exception

import org.springframework.http.HttpStatus

/**
 * Machine-readable reasons a curator's contestation of an invoice, or its lifting, is refused (billing sprint F6, plan
 * F; message date since Julian's answers of 17/12/2026), returned as the `code` property of a 409
 * ([BillingContestConflictException]) or 422 ([BillingContestUnprocessableException]) Problem Detail. Codes are a
 * contract with the front (curator card « Factures CommonLink »): never rename one.
 */
enum class BillingContestErrorCode {
    /** 409: the invoice is not due from the association: not sent yet, or already paid. */
    BILLING_INVOICE_NOT_CONTESTABLE,

    /** 409: the invoice is already contested. */
    BILLING_INVOICE_ALREADY_CONTESTED,

    /** 409: the invoice is not contested: nothing to lift. */
    BILLING_INVOICE_NOT_CONTESTED,

    /** 422: the day the association sent its message is after today (Europe/Paris). */
    BILLING_CONTEST_MESSAGE_IN_FUTURE,
}

/**
 * A contestation, or its lifting, conflicts with the invoice's state (HTTP 409 with the [code] property). Its message
 * names the invoice id and its status only.
 */
class BillingContestConflictException(val code: BillingContestErrorCode, message: String) :
    CodedAppException(code.name, message, HttpStatus.CONFLICT)

/**
 * A contestation whose message date breaks a rule (HTTP 422 with the [code] property:
 * [BillingContestErrorCode.BILLING_CONTEST_MESSAGE_IN_FUTURE]). Its message names the invoice id only.
 */
class BillingContestUnprocessableException(val code: BillingContestErrorCode, message: String) :
    CodedAppException(code.name, message, HttpStatus.UNPROCESSABLE_CONTENT)
