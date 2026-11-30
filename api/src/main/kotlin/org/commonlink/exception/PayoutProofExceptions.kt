package org.commonlink.exception

import org.springframework.http.HttpStatus

/**
 * Machine-readable reasons a payout proof (« justificatif », `PUT /api/campaigns/{campaignId}/payments/{payoutId}/proof`)
 * is refused, returned as the `code` property of the Problem Detail so the proof dialog explains the exact rule that
 * failed. Codes are a contract with the front (`PaymentProofModal`): never rename one.
 */
enum class PayoutProofErrorCode {
    /** The trimmed reference is longer than `PayoutProofService.REFERENCE_MAX_LENGTH` characters. */
    PROOF_REFERENCE_TOO_LONG,

    /** The file is over 10 MB, not a PDF / JPEG / PNG, or its bytes contradict its declared type. */
    PROOF_FILE_REJECTED,

    /** `removeFile=true` sent together with a new file: removing and replacing the file are mutually exclusive. */
    PROOF_REMOVE_AND_REPLACE_FILE,
}

/**
 * A payout proof refused for [code] (HTTP 422, `code` property from [PayoutProofErrorCode]). Its message never echoes
 * user input.
 */
class PayoutProofException(val code: PayoutProofErrorCode, message: String) :
    CodedAppException(code.name, message, HttpStatus.UNPROCESSABLE_CONTENT)
