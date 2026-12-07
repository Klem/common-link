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
 * Qonto refused the request itself (HTTP 400, 403, 404, 422).
 *
 * @param status HTTP status Qonto answered.
 * @param errorCode First `errors[].code` of Qonto's answer, when present (e.g. `mandate_not_cancelable`).
 */
class QontoRequestRefusedException(
    operation: String,
    val status: Int,
    val errorCode: String? = null,
    responseBody: String? = null,
) : QontoException("Qonto refused $operation (HTTP $status${errorCode?.let { ", $it" } ?: ""})", responseBody)

/**
 * Qonto unreachable, answering 5xx / 429, or with an unreadable or incomplete body.
 *
 * @param status HTTP status Qonto answered; null when no answer came back.
 */
class QontoUnavailableException(operation: String, val status: Int? = null, responseBody: String? = null) :
    QontoException("Qonto unavailable for $operation${status?.let { " (HTTP $it)" } ?: ""}", responseBody)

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
