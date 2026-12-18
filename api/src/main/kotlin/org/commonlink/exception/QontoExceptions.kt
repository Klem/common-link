package org.commonlink.exception

import org.springframework.http.HttpStatus

/**
 * A call to Qonto failed ([org.commonlink.service.QontoClient]). Messages carry the operation and the HTTP status
 * only, never a token, a secret, an IBAN nor a response body.
 *
 * @param responseBody Raw body Qonto answered, when there was one, kept so that a mandate call's answer can be stored
 *   as is (decision 7 of the SEPA mandate sprint). May hold an IBAN: never logged nor put in a message.
 */
sealed class QontoException(message: String, val responseBody: String? = null) : RuntimeException(message)

/**
 * Qonto refused our credentials: HTTP 401, or 400 / 401 on a token call (`invalid_grant`: expired or reused code,
 * rejected refresh token; `invalid_client`). On a refresh, the token chain is broken: a curator must connect again.
 *
 * @param oauthError OAuth `error` code of the token endpoint (`invalid_grant`…), when Qonto sent one.
 */
class QontoUnauthorizedException(operation: String, status: Int, val oauthError: String? = null) :
    QontoException("Qonto refused the credentials ($operation, HTTP $status${oauthError?.let { ", $it" } ?: ""})")

/**
 * Qonto refused the request itself (HTTP 400, 403, 404, 409, 412, 422): sending it again unchanged gives the same answer.
 * 409 (`invoice_number_already_exists`, `client_invoice_conflict`) and 412 (`invalid_kyc_status`, `direct_debit_*`) are
 * refusals too, not an uncertain outcome (billing sprint F1).
 *
 * @param status HTTP status Qonto answered.
 * @param errorCode First `errors[].code` of Qonto's answer, when present (e.g. `mandate_not_cancelable`); see
 *   [QontoApiErrors].
 * @param errorPointer `errors[0].source.pointer` of Qonto's answer (a JSON pointer naming the refused field, e.g.
 *   `/payment_methods/direct_debit/mandate_id`), when present. A field name, never a value: safe to log.
 * @param traceId Qonto's `trace_id`, the one to quote to Qonto's support, when present: safe to log.
 */
class QontoRequestRefusedException(
    operation: String,
    val status: Int,
    val errorCode: String? = null,
    responseBody: String? = null,
    val errorPointer: String? = null,
    val traceId: String? = null,
) : QontoException("Qonto refused $operation (HTTP $status${errorCode?.let { ", $it" } ?: ""})", responseBody)

/**
 * Qonto unreachable, answering 5xx / 429, or with an unreadable or incomplete body.
 *
 * On a call that **writes** (invoice creation, direct debit subscription creation or cancellation, "mark as paid"), this
 * means an **uncertain outcome**: Qonto may have done it. The caller first looks for the result at Qonto
 * ([org.commonlink.service.QontoGateway.findInvoicesForPeriod], [org.commonlink.service.QontoGateway.findSubscriptions],
 * or a re-read) and only then decides on a new attempt; never a blind retry, which could bill or debit twice.
 *
 * @param status HTTP status Qonto answered; null when no answer came back.
 */
class QontoUnavailableException(operation: String, val status: Int? = null, responseBody: String? = null) :
    QontoException("Qonto unavailable for $operation${status?.let { " (HTTP $it)" } ?: ""}", responseBody)

/**
 * Error codes Qonto documents (`errors[].code`) that CommonLink tells apart, compared with
 * [QontoRequestRefusedException.errorCode].
 */
object QontoApiErrors {
    /**
     * HTTP 404: the object does not exist (or is not visible to this organization). Also HTTP 422 on
     * `POST /v2/sepa/direct_debit_mandates` for a client deleted at Qonto (sandbox, 2026-12-17; not documented), while
     * the list of that client's mandates still answers 200.
     */
    const val NOT_FOUND = "not_found"

    /** HTTP 422 on `POST …/direct_debit_subscriptions/{id}/cancel`: already canceled, or no longer cancelable. */
    const val SUBSCRIPTION_NOT_CANCELABLE = "subscription_not_cancelable"

    /** HTTP 409 on `POST /v2/client_invoices`: the invoice number is taken (CommonLink never sends one). */
    const val INVOICE_NUMBER_ALREADY_EXISTS = "invoice_number_already_exists"

    /** HTTP 409 on `POST /v2/client_invoices`: conflicting invoice. */
    const val CLIENT_INVOICE_CONFLICT = "client_invoice_conflict"

    /** HTTP 412 on `POST /v2/client_invoices`: the organization's KYC status does not allow it. */
    const val INVALID_KYC_STATUS = "invalid_kyc_status"

    /** HTTP 404 on `GET /v2/clients/{id}`: the client was deleted at Qonto (sandbox, 2026-12-17; not `not_found`). */
    const val CLIENT_NOT_FOUND = "client_not_found"

    /** HTTP 404 on `POST /v2/client_invoices`: the `client_id` is unknown (sandbox, 2026-12-08; not `not_found`). */
    const val CUSTOMER_NOT_FOUND = "customer_not_found"

    /** HTTP 422 on `POST /v2/client_invoices`: the `issue_date` is after today (sandbox, 2026-12-08). */
    const val ISSUE_DATE_IN_FUTURE = "issue_date_in_future"

    /**
     * HTTP 403 on `POST /v2/client_invoices/{id}/send_by_einvoice` in the sandbox, which does not offer e-invoicing
     * (billing sprint F4, 2026-12-09: body `{"errors":[{"status":"403","code":"insufficient_permissions"}]}`, no
     * detail, no pointer). Qonto documents one 403 body for every cause in production (e-invoicing not activated,
     * SIREN absent from the Annuaire, scope, KYB): CommonLink never tells them apart.
     */
    const val INSUFFICIENT_PERMISSIONS = "insufficient_permissions"

    /**
     * The request breaks a rule. Seen in the sandbox (2026-12-08) as HTTP 400 on
     * `POST /v2/sepa/direct_debit_subscriptions`: with a `source.pointer` when a field is at fault (a reference over 140
     * characters), and without one, detail « mandate status not allowed », for a **canceled** mandate (the only status
     * tried). The demo mode also answers it, assumed: 400 for a mandate pending signature, unknown or of another client,
     * or a foreign receiving account; HTTP 422 on `POST /v2/client_invoices` for an IBAN that is not the organization's
     * and on `mark_as_paid` for a date in the future or a `draft` / `canceled` invoice.
     */
    const val INVALID = "invalid"

    /**
     * HTTP 422 on `POST /v2/client_invoices` when the client lacks a field the invoice needs (sandbox, 2026-12-08, R2):
     * « `billing_address` must have a value » (`source.pointer` `/data/attributes/customer/billing_address`), then, once
     * the address is set, « `tin_number` must have a value » (`/data/attributes/customer/tin_number`), the client's
     * `tax_identification_number`.
     */
    const val REQUIRED = "required"
}

/**
 * The callback of "Connecter Qonto" carries a `state` that is unknown, expired or already used. Never reaches an HTTP
 * answer: the public callback turns it into a redirect to the curator page (`reason=state-invalid`).
 */
class QontoOAuthStateInvalidException(message: String) : RuntimeException(message)

/**
 * "Connecter Qonto" was authorized on a Qonto organization that is not CommonLink's (`app.qonto.expected-organization-id`),
 * or Qonto's answer named no organization (audit M1). Nothing was stored. Never reaches an HTTP answer: the public
 * callback turns it into a redirect to the curator page (`reason=wrong-organization&organization=<id>`).
 *
 * @param receivedOrganizationId Id of the organization Qonto returned, shown to the curator; null when Qonto gave none.
 *   Never in the message, never written to the application logs; it reaches the curator page in the redirect's
 *   query string.
 */
class QontoWrongOrganizationException(val receivedOrganizationId: String?) :
    RuntimeException("The authorized Qonto organization is not the expected one")

/**
 * Machine-readable reasons a Qonto action of the curator space is refused (`code` of the Problem Detail). A contract
 * with the front: never rename a value.
 */
enum class QontoErrorCode {
    /** `app.qonto.client-id`, `client-secret` or `redirect-uri` is blank outside demo mode. */
    QONTO_NOT_CONFIGURED,
}

/** "Connecter Qonto" while the OAuth application is not configured on this server (HTTP 503, `QONTO_NOT_CONFIGURED`). */
class QontoNotConfiguredException :
    CodedAppException(
        QontoErrorCode.QONTO_NOT_CONFIGURED.name,
        "Qonto is not configured on this server",
        HttpStatus.SERVICE_UNAVAILABLE,
    )
