package org.commonlink.service

import com.fasterxml.jackson.annotation.JsonIgnoreProperties
import com.fasterxml.jackson.annotation.JsonProperty
import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.ObjectMapper
import org.commonlink.config.QontoProperties
import org.commonlink.exception.QontoRequestRefusedException
import org.commonlink.exception.QontoUnauthorizedException
import org.commonlink.exception.QontoUnavailableException
import org.slf4j.LoggerFactory
import org.springframework.beans.factory.annotation.Qualifier
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty
import org.springframework.http.HttpHeaders
import org.springframework.http.MediaType
import org.springframework.http.ResponseEntity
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

/**
 * `GET /v2/organization`: `{"organization": {"id", "legal_name", …, "bank_accounts": […]}}`. Only the id and the legal
 * name are mapped: the bank accounts (IBANs, balances) are never read.
 */
@JsonIgnoreProperties(ignoreUnknown = true)
private data class QontoOrganizationEnvelopeJson(
    @field:JsonProperty("organization") val organization: QontoOrganizationJson?,
)

@JsonIgnoreProperties(ignoreUnknown = true)
private data class QontoOrganizationJson(
    @field:JsonProperty("id") val id: String?,
    @field:JsonProperty("legal_name") val legalName: String?,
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
 *   (sandbox), and the timeouts: both set on [restClient] by [org.commonlink.config.QontoRestClientConfig].
 * - Mandate and client calls read the body as raw bytes, decoded as UTF-8, so that it can be stored as is (decision 7
 *   of the SEPA mandate sprint), then parse it. An error answer keeps its raw body in the exception.
 * - Never logs a token, a secret, a body nor an exception message: operation, HTTP status and Qonto's error code only.
 *
 * Replaced by [FakeQontoGateway] in demo mode (`app.qonto.mock=true`).
 */
@Service
@ConditionalOnProperty(prefix = "app.qonto", name = ["mock"], havingValue = "false", matchIfMissing = true)
class QontoClient(
    private val properties: QontoProperties,
    @Qualifier("qontoRestClient") private val restClient: RestClient,
    private val objectMapper: ObjectMapper,
) : QontoGateway {
    private val log = LoggerFactory.getLogger(QontoClient::class.java)

    companion object {
        /** Description of the subscriptions CommonLink creates. */
        const val WEBHOOK_DESCRIPTION = "CommonLink"

        /** Largest page Qonto serves (`per_page` 1 to 100). */
        const val MANDATES_PER_PAGE = 100

        /**
         * Language of every client CommonLink creates (associations are French). Qonto refuses a mandate for a client
         * without one (422 `invalid_client` "client locale is required", sandbox 2026-12-04).
         */
        const val CLIENT_LOCALE = "fr"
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

    /**
     * `GET /v2/organization` (Qonto Business API, scope `organization.read`). A 2xx answer without `organization.id`
     * gives a null [QontoOrganization.id] (the caller refuses it); a failure maps as in [api]. The body (which lists the
     * organization's IBANs) is neither logged nor kept.
     */
    override fun getOrganization(accessToken: String): QontoOrganization {
        val body = api("GET /v2/organization") {
            restClient.get()
                .uri("${properties.apiBaseUrl}/v2/organization")
                .header(HttpHeaders.AUTHORIZATION, "Bearer $accessToken")
                .retrieve()
                .body(QontoOrganizationEnvelopeJson::class.java)
        }
        val organization = body.organization
        return QontoOrganization(organization?.id?.takeIf { it.isNotBlank() }, organization?.legalName?.takeIf { it.isNotBlank() })
    }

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
     * `POST /v2/clients`: a bare body (no wrapper) with `kind: company`, the name, the [CLIENT_LOCALE] locale, and the
     * e-mail and SIREN when known; Qonto answers `{"client": {…}}`.
     */
    override fun createClient(accessToken: String, client: QontoClientDraft): QontoCreatedClient {
        val operation = "POST /v2/clients"
        val payload = linkedMapOf<String, Any>("kind" to "company", "name" to client.name, "locale" to CLIENT_LOCALE)
        client.email?.let { payload["email"] = it }
        client.taxIdentificationNumber?.let { payload["tax_identification_number"] = it }
        val response = raw(operation) {
            restClient.post()
                .uri("${properties.apiBaseUrl}/v2/clients")
                .header(HttpHeaders.AUTHORIZATION, "Bearer $accessToken")
                .contentType(MediaType.APPLICATION_JSON)
                .body(objectMapper.writeValueAsString(payload))
                .retrieve()
                .toEntity(ByteArray::class.java)
        }
        val id = parse(operation, response).path("client").path("id").textValue()
            ?: unreadable(operation, response)
        return QontoCreatedClient(response, id)
    }

    /**
     * `GET /v2/sepa/direct_debit_mandates?client_id=…`: `{"direct_debit_mandates": […], "meta": {"next_page": …}}`.
     * The doc gives `next_page: null` on the last page, the sandbox answers `next_page: 0` (2026-12-04): any value that
     * is not a page after [page] ends the list.
     */
    override fun listMandates(accessToken: String, clientId: String, page: Int): QontoMandatePage {
        val operation = "GET /v2/sepa/direct_debit_mandates"
        val response = raw(operation) {
            restClient.get()
                .uri(
                    "${properties.apiBaseUrl}/v2/sepa/direct_debit_mandates?client_id={clientId}&page={page}&per_page={perPage}",
                    clientId, page, MANDATES_PER_PAGE,
                )
                .header(HttpHeaders.AUTHORIZATION, "Bearer $accessToken")
                .retrieve()
                .toEntity(ByteArray::class.java)
        }
        val root = parse(operation, response)
        val items = root.path("direct_debit_mandates")
        if (!items.isArray) unreadable(operation, response)
        val mandates = items.map { mandateOf(it) ?: unreadable(operation, response) }
        val nextPage = root.path("meta").path("next_page").takeIf { it.isInt }?.intValue()?.takeIf { it > page }
        return QontoMandatePage(response, mandates, nextPage)
    }

    /** `GET /v2/sepa/direct_debit_mandates/{id}`: `{"direct_debit_mandate": {…}}`. */
    override fun getMandate(accessToken: String, mandateId: String): QontoMandateResult {
        val operation = "GET /v2/sepa/direct_debit_mandates/{id}"
        val response = raw(operation) {
            restClient.get()
                .uri("${properties.apiBaseUrl}/v2/sepa/direct_debit_mandates/{id}", mandateId)
                .header(HttpHeaders.AUTHORIZATION, "Bearer $accessToken")
                .retrieve()
                .toEntity(ByteArray::class.java)
        }
        return mandateResult(operation, response)
    }

    /**
     * `POST /v2/sepa/direct_debit_mandates` with `{"direct_debit_mandate": {"client_id", "send_mandate_signature_email":
     * false}}`; Qonto answers 201 `{"direct_debit_mandate": {…}}` with the `sign_url`.
     */
    override fun createMandate(accessToken: String, clientId: String): QontoMandateResult {
        val operation = "POST /v2/sepa/direct_debit_mandates"
        val payload = mapOf(
            "direct_debit_mandate" to linkedMapOf("client_id" to clientId, "send_mandate_signature_email" to false),
        )
        val response = raw(operation) {
            restClient.post()
                .uri("${properties.apiBaseUrl}/v2/sepa/direct_debit_mandates")
                .header(HttpHeaders.AUTHORIZATION, "Bearer $accessToken")
                .contentType(MediaType.APPLICATION_JSON)
                .body(objectMapper.writeValueAsString(payload))
                .retrieve()
                .toEntity(ByteArray::class.java)
        }
        return mandateResult(operation, response)
    }

    /** `POST /v2/sepa/direct_debit_mandates/{id}/cancel`, no body; the 200 body is returned as is (undocumented). */
    override fun cancelMandate(accessToken: String, mandateId: String): QontoRawResponse {
        val operation = "POST /v2/sepa/direct_debit_mandates/{id}/cancel"
        return raw(operation) {
            restClient.post()
                .uri("${properties.apiBaseUrl}/v2/sepa/direct_debit_mandates/{id}/cancel", mandateId)
                .header(HttpHeaders.AUTHORIZATION, "Bearer $accessToken")
                .retrieve()
                .toEntity(ByteArray::class.java)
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
            throw refused(operation, ex)
        } catch (ex: RestClientException) {
            log.warn("Qonto {} failed: {}", operation, ex.javaClass.simpleName)
            throw QontoUnavailableException(operation)
        }
    }

    /**
     * Runs one API [call] that reads the body as bytes and returns the status with the body decoded as UTF-8. Failures
     * map as in [api], each exception carrying Qonto's raw error body.
     */
    private fun raw(operation: String, call: () -> ResponseEntity<ByteArray>): QontoRawResponse {
        val entity = try {
            call()
        } catch (ex: RestClientResponseException) {
            throw refused(operation, ex)
        } catch (ex: RestClientException) {
            log.warn("Qonto {} failed: {}", operation, ex.javaClass.simpleName)
            throw QontoUnavailableException(operation)
        }
        return QontoRawResponse(entity.statusCode.value(), entity.body?.let { String(it, Charsets.UTF_8) }.orEmpty())
    }

    /** The exception for an error answer [ex] of [operation], with Qonto's error code and raw body. */
    private fun refused(operation: String, ex: RestClientResponseException): RuntimeException {
        val status = ex.statusCode.value()
        val body = String(ex.responseBodyAsByteArray, Charsets.UTF_8).ifEmpty { null }
        val code = runCatching {
            ex.getResponseBodyAs(QontoApiErrorResponse::class.java)?.errors?.firstOrNull()?.code
        }.getOrNull()
        log.warn("Qonto {} failed with HTTP {} ({})", operation, status, code ?: "no error code")
        return when (status) {
            401 -> QontoUnauthorizedException(operation, status)
            400, 403, 404, 422 -> QontoRequestRefusedException(operation, status, code, body)
            else -> QontoUnavailableException(operation, status, body)
        }
    }

    /** The mandate of a `{"direct_debit_mandate": {…}}` [response]. */
    private fun mandateResult(operation: String, response: QontoRawResponse): QontoMandateResult {
        val mandate = mandateOf(parse(operation, response).path("direct_debit_mandate"))
            ?: unreadable(operation, response)
        return QontoMandateResult(response, mandate)
    }

    /** Reads a `direct_debit_mandate` object; null when it has no `id`. */
    private fun mandateOf(node: JsonNode): QontoMandate? {
        val id = node.path("id").textValue() ?: return null
        return QontoMandate(
            id = id,
            clientId = node.path("client_id").textValue(),
            uniqueMandateReference = node.path("unique_mandate_reference").textValue(),
            status = node.path("status").textValue(),
            signatureDate = node.path("mandate_signature_date").textValue(),
            signUrl = node.path("sign_url").textValue(),
            iban = node.path("iban").textValue(),
        )
    }

    /** Parses [response]'s body; an unreadable body → [QontoUnavailableException] carrying it. */
    private fun parse(operation: String, response: QontoRawResponse): JsonNode =
        try {
            objectMapper.readTree(response.body)
        } catch (ex: Exception) {
            unreadable(operation, response)
        }

    /** A 2xx answer CommonLink cannot read: [QontoUnavailableException] carrying the body, so that it is kept. */
    private fun unreadable(operation: String, response: QontoRawResponse): Nothing {
        log.warn("Qonto {} answered HTTP {} with an unreadable body", operation, response.httpStatus)
        throw QontoUnavailableException(operation, response.httpStatus, response.body)
    }
}
