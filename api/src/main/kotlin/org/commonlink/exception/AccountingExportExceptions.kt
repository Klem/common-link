package org.commonlink.exception

import org.springframework.http.HttpStatus

/**
 * Machine-readable reasons an accounting export (accounting-export sprint EXP-5, `POST` and `GET preview` of
 * `/api/association/accounting/exports`) is refused, returned as the `code` property of the Problem Detail. Codes are
 * a contract with the front (EXP-11): never rename one.
 *
 * @property status HTTP status of the refusal.
 */
enum class AccountingExportErrorCode(val status: HttpStatus) {
    /** `period = CUSTOM` without `from` or without `to`. */
    EXPORT_PERIOD_DATES_REQUIRED(HttpStatus.UNPROCESSABLE_CONTENT),

    /** `period = CUSTOM` with `from` after `to`. */
    EXPORT_PERIOD_DATES_INVERTED(HttpStatus.UNPROCESSABLE_CONTENT),

    /**
     * `baseline: true` while the association already exported and the settings are not « since the last export, both
     * directions, every campaign » (sprint §0.4).
     */
    EXPORT_BASELINE_NOT_ALLOWED(HttpStatus.UNPROCESSABLE_CONTENT),

    /** The settings select no operation (the front disables its button at 0, mock-up l.1112). Export only, never preview. */
    EXPORT_NO_OPERATIONS(HttpStatus.UNPROCESSABLE_CONTENT),

    /** The proof files to join exceed the in-memory bound of the export engine (see `AccountingExportService`). */
    EXPORT_PROOFS_TOO_LARGE(HttpStatus.UNPROCESSABLE_CONTENT),

    /** The chosen format has no file writer yet (BasiCompta until EXP-6). */
    EXPORT_FORMAT_NOT_IMPLEMENTED(HttpStatus.NOT_IMPLEMENTED),
}

/**
 * An accounting export refused for [code] (status and `code` property from [AccountingExportErrorCode]). Its message
 * never echoes user input.
 */
class AccountingExportException(val code: AccountingExportErrorCode, message: String) :
    CodedAppException(code.name, message, code.status)
