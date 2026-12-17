package org.commonlink.exception

import org.springframework.http.HttpStatus

/**
 * Machine-readable reasons a curator's suspension for non-payment, or its manual lifting, is refused (billing sprint part
 * 2, point 4, F9; formal notice codes since Julian's answers of 17/12/2026), returned as the `code` property of a 409
 * ([BillingSuspensionConflictException]) or 422 ([BillingSuspensionUnprocessableException]) Problem Detail. Codes are a
 * contract with the front (curator card « Factures CommonLink »): never rename one.
 */
enum class BillingSuspensionErrorCode {
    /** 409: no invoice of the association is « À régler par virement »: nothing justifies a suspension. */
    BILLING_NOTHING_TO_PAY_BY_TRANSFER,

    /** 409: the association's collection is already suspended for non-payment. */
    BILLING_ALREADY_SUSPENDED,

    /** 409: the association's collection is not suspended for non-payment: nothing to lift. */
    BILLING_NOT_SUSPENDED,

    /** 422: the formal notice date is after today (Europe/Paris). */
    BILLING_FORMAL_NOTICE_IN_FUTURE,

    /**
     * 422: the formal notice was sent less than [org.commonlink.service.BillingSuspensionService.FORMAL_NOTICE_MIN_DAYS]
     * days ago (a notice of 01/03 allows a suspension from 16/03, Europe/Paris).
     */
    BILLING_FORMAL_NOTICE_TOO_RECENT,
}

/**
 * A suspension for non-payment, or its lifting, conflicts with the association's state (HTTP 409 with the [code]
 * property). Its message names the association id only, never the reason.
 */
class BillingSuspensionConflictException(val code: BillingSuspensionErrorCode, message: String) :
    CodedAppException(code.name, message, HttpStatus.CONFLICT)

/**
 * A suspension request whose formal notice date breaks a rule (HTTP 422 with the [code] property:
 * [BillingSuspensionErrorCode.BILLING_FORMAL_NOTICE_IN_FUTURE] or [BillingSuspensionErrorCode.BILLING_FORMAL_NOTICE_TOO_RECENT]).
 * Its message names the association id only.
 */
class BillingSuspensionUnprocessableException(val code: BillingSuspensionErrorCode, message: String) :
    CodedAppException(code.name, message, HttpStatus.UNPROCESSABLE_CONTENT)
