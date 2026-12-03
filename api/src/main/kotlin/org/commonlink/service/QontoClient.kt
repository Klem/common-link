package org.commonlink.service

import com.fasterxml.jackson.annotation.JsonIgnoreProperties
import com.fasterxml.jackson.annotation.JsonProperty
import org.commonlink.config.QontoProperties
import org.commonlink.exception.QontoRequestRefusedException
import org.commonlink.exception.QontoUnauthorizedException
import org.commonlink.exception.QontoUnavailableException
import org.slf4j.LoggerFactory
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty
import org.springframework.http.HttpHeaders
import org.springframework.http.MediaType
import org.springframework.stereotype.Service
import org.springframework.util.LinkedMultiValueMap
import org.springframework.web.client.RestClient
import org.springframework.web.client.RestClientException
import org.springframework.web.client.RestClientResponseException

@JsonIgnoreProperties(ignoreUnknown = true)
private data class QontoTokenResponse(
    @field:JsonProperty("access_token") val accessToken: String?,
    @field:JsonProperty("refresh_token") val refreshToken: String?,
    @field:JsonProperty("expires_in") val expiresIn: Long?,
    @field:JsonProperty("scope") val scope: String?,
) {
    /** Never prints the tokens (a data class would). */
    override fun toString(): String = "QontoTokenResponse(expiresIn=$expiresIn, scope=$scope)"
}

/** OAuth error body of Qonto's token endpoint (`{"error": "invalid_grant", "error_description": "…"}`). */
@JsonIgnoreProperties(ignoreUnknown = true)
private data class QontoOAuthErrorResponse(
    @field:JsonProperty("error") val error: String?,
)

/** Error body of Qonto's API (`{"errors": [{"code": "…", "detail": "…"}]}`). */
@JsonIgnoreProperties(ignoreUnknown = true)
private data class QontoApiErrorResponse(
    @field:JsonProperty("errors") val errors: List<QontoApiError>?,
)

@JsonIgnoreProperties(ignoreUnknown = true)
private data class QontoApiError(
    @field:JsonProperty("code") val code: String?,
)

/** A subscription as Qonto returns it at the JSON root (create, get) or in `subscriptions[]` (list). */
@JsonIgnoreProperties(ignoreUnknown = true)
private data class QontoWebhookSubscriptionJson(
    @field:JsonProperty("id") val id: String?,
    @field:JsonProperty("callback_url") val callbackUrl: String?,
    @field:JsonProperty("types") val types: List<String>?,
)

@JsonIgnoreProperties(ignoreUnknown = true)
private data class QontoWebhookSubscriptionListJson(
    @field:JsonProperty("subscriptions") val subscriptions: List<QontoWebhookSubscriptionJson>?,
)

/** Body of `POST /v2/webhook_subscriptions`. */
private data class QontoCreateWebhookSubscriptionJson(
    @field:JsonProperty("callback_url") val callbackUrl: String,
    @field:JsonProperty("types") val types: List<String>,
    @field:JsonProperty("secret") val secret: String,
    @field:JsonProperty("description") val description: String,
) {
    /** Never prints the secret. */
    override fun toString(): String = "QontoCreateWebhookSubscriptionJson(callbackUrl=$callbackUrl, types=$types)"
}

/**
 * HTTP client of Qonto (OAuth token endpoint and Business API) for CommonLink's own organization.
 *
 * - Token calls: `application/x-www-form-urlencoded`, `client_id` and `client_secret` **in the form body** (Qonto
 *   answers `invalid_client` to a Basic header).
 * - `X-Qonto-Staging-Token` on **every** call, token endpoint included, when [QontoProperties.stagingToken] is set
 *   (sandbox): without it the sandbox token endpoint can answer a 302 to the Developer Portal instead of JSON.
 * - Never logs a token, a secret, a body nor an exception message: operation, HTTP status and Qonto's error code only.
 *
 * Replaced by [FakeQontoGateway] in demo mode (`app.qonto.mock=true`).
 */
@Service
@ConditionalOnProperty(prefix = "app.qonto", name = ["mock"], havingValue = "false", matchIfMissing = true)
class QontoClient(
    private val properties: QontoProperties,
    restClientBuilder: RestClient.Builder,
) : QontoGateway {
    private val log = LoggerFactory.getLogger(QontoClient::class.java)

    private val restClient: RestClient = restClientBuilder
        .defaultHeaders { headers ->
            headers.set(HttpHeaders.USER_AGENT, USER_AGENT)
            if (properties.stagingToken.isNotBlank()) headers.set(STAGING_TOKEN_HEADER, properties.stagingToken)
        }
        .build()

    companion object {
        /** Identifies CommonLink to Qonto on every request. */
        const val USER_AGENT = "CommonLink/1.0 (+https://www.common-link.org)"

        /** Sandbox-only header carrying [QontoProperties.stagingToken]; case-sensitive as written by Qonto. */
        const val STAGING_TOKEN_HEADER = "X-Qonto-Staging-Token"

        /** Description of the subscriptions CommonLink creates. */
        const val WEBHOOK_DESCRIPTION = "CommonLink"
    }

    /**
     * `grant_type=authorization_code` with the exact `redirect_uri` declared on the Qonto application.
     *
     * @throws QontoUnauthorizedException when Qonto refuses the code (expired, reused) or the client.
     */
    override fun exchangeCode(code: String): QontoTokens =
        tokenCall(
            "authorization_code",
            LinkedMultiValueMap<String, String>().apply {
                add("grant_type", "authorization_code")
                add("code", code)
                add("redirect_uri", properties.redirectUri)
                add("client_id", properties.clientId)
                add("client_secret", properties.clientSecret)
            },
        )

    /**
     * `grant_type=refresh_token`. The refresh token passed is single use: the caller stores the new one at once.
     *
     * @throws QontoUnauthorizedException when Qonto rejects the refresh token: the chain is broken.
     */
    override fun refreshTokens(refreshToken: String): QontoTokens =
        tokenCall(
            "refresh_token",
            LinkedMultiValueMap<String, String>().apply {
                add("grant_type", "refresh_token")
                add("refresh_token", refreshToken)
                add("client_id", properties.clientId)
                add("client_secret", properties.clientSecret)
            },
        )

    /** `GET /v2/webhook_subscriptions` (first page of 100: only the subscriptions of this application and user). */
    override fun listWebhookSubscriptions(accessToken: String): List<QontoWebhookSubscription> {
        val body = api("GET /v2/webhook_subscriptions") {
            restClient.get()
                .uri("${properties.apiBaseUrl}/v2/webhook_subscriptions?per_page=100")
                .header(HttpHeaders.AUTHORIZATION, "Bearer $accessToken")
                .retrieve()
                .body(QontoWebhookSubscriptionListJson::class.java)
        }
        return body.subscriptions.orEmpty().mapNotNull { item ->
            val id = item.id ?: return@mapNotNull null
            QontoWebhookSubscription(id, item.callbackUrl.orEmpty(), item.types.orEmpty())
        }
    }

    /** `POST /v2/webhook_subscriptions` with our own [secret] (32 to 128 characters). */
    override fun createWebhookSubscription(
        accessToken: String,
        callbackUrl: String,
        types: List<String>,
        secret: String,
    ): String {
        val operation = "POST /v2/webhook_subscriptions"
        val body = api(operation) {
            restClient.post()
                .uri("${properties.apiBaseUrl}/v2/webhook_subscriptions")
                .header(HttpHeaders.AUTHORIZATION, "Bearer $accessToken")
                .contentType(MediaType.APPLICATION_JSON)
                .body(QontoCreateWebhookSubscriptionJson(callbackUrl, types, secret, WEBHOOK_DESCRIPTION))
                .retrieve()
                .body(QontoWebhookSubscriptionJson::class.java)
        }
        return body.id ?: run {
            log.warn("Qonto {} returned no subscription id", operation)
            throw QontoUnavailableException(operation)
        }
    }

    /** `DELETE /v2/webhook_subscriptions/{id}`; a 404 means it is already gone. */
    override fun deleteWebhookSubscription(accessToken: String, subscriptionId: String) {
        val operation = "DELETE /v2/webhook_subscriptions/{id}"
        try {
            api(operation) {
                restClient.delete()
                    .uri("${properties.apiBaseUrl}/v2/webhook_subscriptions/{id}", subscriptionId)
                    .header(HttpHeaders.AUTHORIZATION, "Bearer $accessToken")
                    .retrieve()
                    .toBodilessEntity()
            }
        } catch (ex: QontoRequestRefusedException) {
            if (ex.status != 404) throw ex
            log.info("Qonto webhook subscription {} already deleted", subscriptionId)
        }
    }

    /**
     * Posts [form] to the token endpoint and returns the new pair. 400/401 → [QontoUnauthorizedException] (with Qonto's
     * `error` code), any other failure or a response without a refresh token → [QontoUnavailableException].
     */
    private fun tokenCall(grant: String, form: LinkedMultiValueMap<String, String>): QontoTokens {
        val operation = "token $grant"
        val response = try {
            restClient.post()
                .uri(properties.oauthTokenUrl)
                .contentType(MediaType.APPLICATION_FORM_URLENCODED)
                .body(form)
                .retrieve()
                .body(QontoTokenResponse::class.java)
        } catch (ex: RestClientResponseException) {
            val status = ex.statusCode.value()
            val oauthError = runCatching { ex.getResponseBodyAs(QontoOAuthErrorResponse::class.java)?.error }.getOrNull()
            log.warn("Qonto {} failed with HTTP {} ({})", operation, status, oauthError ?: "no error code")
            throw if (status == 400 || status == 401) {
                QontoUnauthorizedException(operation, status, oauthError)
            } else {
                QontoUnavailableException(operation, status)
            }
        } catch (ex: RestClientException) {
            log.warn("Qonto {} failed: {}", operation, ex.javaClass.simpleName)
            throw QontoUnavailableException(operation)
        }
        val accessToken = response?.accessToken
        val refreshToken = response?.refreshToken
        val expiresIn = response?.expiresIn
        if (accessToken.isNullOrBlank() || refreshToken.isNullOrBlank() || expiresIn == null) {
            // No refresh token = `offline_access` missing from the granted scopes.
            log.warn("Qonto {} returned an incomplete response (refresh token present: {})", operation, !refreshToken.isNullOrBlank())
            throw QontoUnavailableException(operation)
        }
        return QontoTokens(accessToken, refreshToken, expiresIn, response.scope.orEmpty())
    }

    /**
     * Runs one API [call] and maps its failures: 401 → [QontoUnauthorizedException], 400/403/404/422 →
     * [QontoRequestRefusedException] (with Qonto's error code), anything else or an empty body → [QontoUnavailableException].
     */
    private fun <T : Any> api(operation: String, call: () -> T?): T {
        try {
            return call() ?: run {
                log.warn("Qonto {} returned an empty response", operation)
                throw QontoUnavailableException(operation)
            }
        } catch (ex: RestClientResponseException) {
            val status = ex.statusCode.value()
            val code = runCatching {
                ex.getResponseBodyAs(QontoApiErrorResponse::class.java)?.errors?.firstOrNull()?.code
            }.getOrNull()
            log.warn("Qonto {} failed with HTTP {} ({})", operation, status, code ?: "no error code")
            throw when (status) {
                401 -> QontoUnauthorizedException(operation, status)
                400, 403, 404, 422 -> QontoRequestRefusedException(operation, status, code)
                else -> QontoUnavailableException(operation, status)
            }
        } catch (ex: RestClientException) {
            log.warn("Qonto {} failed: {}", operation, ex.javaClass.simpleName)
            throw QontoUnavailableException(operation)
        }
    }
}
