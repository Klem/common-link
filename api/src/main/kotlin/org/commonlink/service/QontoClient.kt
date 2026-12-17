package org.commonlink.service

import com.fasterxml.jackson.annotation.JsonIgnoreProperties
import com.fasterxml.jackson.annotation.JsonProperty
import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.ObjectMapper
import org.commonlink.config.QontoProperties
import org.commonlink.exception.QontoException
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
import org.springframework.web.util.UriComponentsBuilder
import java.math.BigDecimal
import java.math.RoundingMode
import java.net.URI
import java.time.Instant
import java.time.LocalDate
import java.time.temporal.ChronoUnit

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
 * - Billing calls (clients, bank accounts, invoices, attachments, direct debits) parse the body and keep nothing
 *   (decision 21 of the billing sprint): an unreadable billing answer is not put in the exception either.
 * - Never logs a token, a secret, a body nor an exception message: operation, HTTP status, Qonto's error code, the
 *   refused field (`source.pointer`) and Qonto's `trace_id` only.
 *
 * Replaced by [FakeQontoGateway] in demo mode (`app.qonto.mock=true`).
 *
 * @param downloadClient Client without any default header, for the pre-signed attachment links (another host).
 */
@Service
@ConditionalOnProperty(prefix = "app.qonto", name = ["mock"], havingValue = "false", matchIfMissing = true)
class QontoClient(
    private val properties: QontoProperties,
    @Qualifier("qontoRestClient") private val restClient: RestClient,
    private val objectMapper: ObjectMapper,
    @Qualifier("qontoDownloadRestClient") private val downloadClient: RestClient,
) : QontoGateway {
    private val log = LoggerFactory.getLogger(QontoClient::class.java)

    companion object {
        /** Description of the subscriptions CommonLink creates. */
        const val WEBHOOK_DESCRIPTION = "CommonLink"

        /** Largest page Qonto serves (`per_page` 1 to 100). */
        const val MANDATES_PER_PAGE = 100

        /** Page size of the billing lists (invoices up to 500, subscriptions and collections up to 100). */
        const val BILLING_PER_PAGE = 100

        /** Largest invoice PDF accepted from a pre-signed link. */
        const val MAX_ATTACHMENT_BYTES = 10 * 1024 * 1024

        /** Response header carrying Qonto's trace id, the one to quote to Qonto's support. */
        const val TRACE_ID_HEADER = "X-Tyk-Trace-Id"

        /** First bytes of every PDF file. */
        private val PDF_MAGIC = "%PDF-".toByteArray(Charsets.US_ASCII)

        /**
         * Language of every client CommonLink creates (associations are French). Qonto refuses a mandate for a client
         * without one (422 `invalid_client` "client locale is required", sandbox 2026-12-04).
         */
        const val CLIENT_LOCALE = "fr"

        /**
         * `settings.transaction_type` of every invoice CommonLink creates (billing sprint F4, Julian's answer J15): the
         * invoice is for services, so Qonto prints the nature « prestations de services » (field of the creation API,
         * France only; `goods` and `goods_and_services` are the other values).
         */
        const val INVOICE_TRANSACTION_TYPE = "services"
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

    // ── Billing (billing sprint F1) ─────────────────────────────────────────────────────────────────────────────

    /** `GET /v2/clients/{id}`: `{"client": {"id", "e_invoicing_reachable", …}}`. */
    override fun getClient(accessToken: String, clientId: String): QontoClientInfo {
        val operation = "GET /v2/clients/{id}"
        return read(operation, {
            restClient.get()
                .uri("${properties.apiBaseUrl}/v2/clients/{id}", clientId)
                .header(HttpHeaders.AUTHORIZATION, "Bearer $accessToken")
                .retrieve()
                .toEntity(ByteArray::class.java)
        }) { clientInfoOf(it.path("client")) }
    }

    /**
     * `PATCH /v2/clients/{id}` with a bare body holding only the fields set in [update] (`billing_address` as an object,
     * never the deprecated root address fields), then each field of [QontoClientUpdate.clear] as JSON `null` (erases it,
     * sandbox R3 of 2026-12-08); Qonto answers `{"client": {…}}`.
     */
    override fun updateClient(accessToken: String, clientId: String, update: QontoClientUpdate): QontoClientInfo {
        val operation = "PATCH /v2/clients/{id}"
        val payload = linkedMapOf<String, Any?>()
        update.name?.let { payload["name"] = it }
        update.email?.let { payload["email"] = it }
        update.locale?.let { payload["locale"] = it }
        update.currency?.let { payload["currency"] = it }
        update.billingAddress?.let {
            payload["billing_address"] = linkedMapOf(
                "street_address" to it.streetAddress, "city" to it.city, "zip_code" to it.zipCode, "country_code" to it.countryCode,
            )
        }
        update.taxIdentificationNumber?.let { payload["tax_identification_number"] = it }
        update.vatNumber?.let { payload["vat_number"] = it }
        update.eInvoicingAddress?.let { payload["e_invoicing_address"] = it }
        update.clear.sorted().forEach { payload[it] = null }
        return read(operation, {
            restClient.patch()
                .uri("${properties.apiBaseUrl}/v2/clients/{id}", clientId)
                .header(HttpHeaders.AUTHORIZATION, "Bearer $accessToken")
                .contentType(MediaType.APPLICATION_JSON)
                .body(objectMapper.writeValueAsString(payload))
                .retrieve()
                .toEntity(ByteArray::class.java)
        }) { clientInfoOf(it.path("client")) }
    }

    /**
     * `GET /v2/organization`, `organization.bank_accounts[]`: id, IBAN, BIC, currency, status, `main`,
     * `is_external_account`. The IBAN read is CommonLink's own; neither it nor the body is logged.
     */
    override fun getBankAccounts(accessToken: String): List<QontoBankAccount> {
        val operation = "GET /v2/organization (bank accounts)"
        return read(operation, {
            restClient.get()
                .uri("${properties.apiBaseUrl}/v2/organization")
                .header(HttpHeaders.AUTHORIZATION, "Bearer $accessToken")
                .retrieve()
                .toEntity(ByteArray::class.java)
        }) { root ->
            val items = root.path("organization").path("bank_accounts")
            if (!items.isArray) return@read null
            items.map { node ->
                QontoBankAccount(
                    id = node.path("id").textValue() ?: return@read null,
                    iban = node.path("iban").textValue(),
                    bic = node.path("bic").textValue(),
                    currency = node.path("currency").textValue(),
                    status = node.path("status").textValue(),
                    main = node.path("main").asBoolean(false),
                    external = node.path("is_external_account").asBoolean(false),
                )
            }
        }
    }

    /**
     * `POST /v2/client_invoices` with a bare body: `client_id`, `issue_date`, `due_date`, `status: unpaid`,
     * `currency: EUR`, `performance_start_date`, `performance_end_date`, `payment_methods: {"iban"}` (an object), one
     * item per [QontoInvoiceDraft.items] in their order (`quantity`, `unit_price.value` and `vat_rate` as decimal
     * strings), `settings: {"transaction_type": "services"}` ([INVOICE_TRANSACTION_TYPE]), then `header`, `footer`,
     * `terms_and_conditions` when set. Never a `number`, never `direct_debit`, no other `settings` field (late payment
     * penalties stay in Qonto's invoicing settings, C9 of billing sprint F4). 201 `{"client_invoice": {…}}`.
     */
    override fun createInvoice(accessToken: String, draft: QontoInvoiceDraft): QontoInvoice {
        val operation = "POST /v2/client_invoices"
        val payload = linkedMapOf<String, Any>(
            "client_id" to draft.clientId,
            "issue_date" to draft.issueDate.toString(),
            "due_date" to draft.dueDate.toString(),
            "status" to "unpaid",
            "currency" to QONTO_CURRENCY,
            "performance_start_date" to draft.performanceStart.toString(),
            "performance_end_date" to draft.performanceEnd.toString(),
            "payment_methods" to mapOf("iban" to draft.iban),
            "items" to draft.items.map { item ->
                linkedMapOf(
                    "title" to item.title,
                    "description" to item.description,
                    "quantity" to item.quantity.stripTrailingZeros().toPlainString(),
                    "unit_price" to linkedMapOf("value" to item.unitPrice.toPlainString(), "currency" to QONTO_CURRENCY),
                    "vat_rate" to item.vatRate.stripTrailingZeros().toPlainString(),
                )
            },
            "settings" to mapOf("transaction_type" to INVOICE_TRANSACTION_TYPE),
        )
        draft.header?.let { payload["header"] = it }
        draft.footer?.let { payload["footer"] = it }
        draft.termsAndConditions?.let { payload["terms_and_conditions"] = it }
        return read(operation, {
            restClient.post()
                .uri("${properties.apiBaseUrl}/v2/client_invoices")
                .header(HttpHeaders.AUTHORIZATION, "Bearer $accessToken")
                .contentType(MediaType.APPLICATION_JSON)
                .body(objectMapper.writeValueAsString(payload))
                .retrieve()
                .toEntity(ByteArray::class.java)
        }) { invoiceOf(it.path("client_invoice")) }
    }

    /** `GET /v2/client_invoices/{id}`: `{"client_invoice": {…}}`; `attachment_id` absent while the PDF is generated. */
    override fun getInvoice(accessToken: String, invoiceId: String): QontoInvoice {
        val operation = "GET /v2/client_invoices/{id}"
        return read(operation, {
            restClient.get()
                .uri("${properties.apiBaseUrl}/v2/client_invoices/{id}", invoiceId)
                .header(HttpHeaders.AUTHORIZATION, "Bearer $accessToken")
                .retrieve()
                .toEntity(ByteArray::class.java)
        }) { invoiceOf(it.path("client_invoice")) }
    }

    /**
     * `POST /v2/client_invoices/{id}/send_by_einvoice` without a body; Qonto answers 204 without a body, read as a
     * bodiless entity (as [deleteWebhookSubscription] does). Refusals map through [refused]: 403 (e-invoicing not
     * activated, SIREN not in the Annuaire, scope or KYB) → [QontoRequestRefusedException] with Qonto's code; 429 / 5xx
     * or no answer → [QontoUnavailableException] (calling again is safe: a second call does not send again).
     */
    override fun sendInvoiceByEInvoice(accessToken: String, invoiceId: String) {
        val operation = "POST /v2/client_invoices/{id}/send_by_einvoice"
        api(operation) {
            restClient.post()
                .uri("${properties.apiBaseUrl}/v2/client_invoices/{id}/send_by_einvoice", invoiceId)
                .header(HttpHeaders.AUTHORIZATION, "Bearer $accessToken")
                .retrieve()
                .toBodilessEntity()
        }
        log.info("Qonto accepted invoice {} for sending by e-invoice", invoiceId)
    }

    /**
     * `GET /v2/client_invoices?filter[created_at_from]=…&page=…&per_page=100&sort_by=created_at:desc` (brackets
     * percent-encoded): `{"client_invoices": […], "meta": {"next_page": …}}`. [createdFrom] is sent to the second.
     */
    override fun listInvoices(accessToken: String, createdFrom: Instant, page: Int): QontoInvoicePage {
        val operation = "GET /v2/client_invoices"
        val uri = UriComponentsBuilder.fromUriString("${properties.apiBaseUrl}/v2/client_invoices")
            .queryParam("filter[created_at_from]", createdFrom.truncatedTo(ChronoUnit.SECONDS).toString())
            .queryParam("page", page)
            .queryParam("per_page", BILLING_PER_PAGE)
            .queryParam("sort_by", "created_at:desc")
            .encode().build().toUri()
        return read(operation, {
            restClient.get().uri(uri)
                .header(HttpHeaders.AUTHORIZATION, "Bearer $accessToken")
                .retrieve()
                .toEntity(ByteArray::class.java)
        }) { root ->
            val items = root.path("client_invoices")
            if (!items.isArray) return@read null
            QontoInvoicePage(items.map { invoiceOf(it) ?: return@read null }, nextPageOf(root, page))
        }
    }

    /** `POST /v2/client_invoices/{id}/mark_as_paid` with `{"paid_at": "YYYY-MM-DD"}`: `{"client_invoice": {…}}`. */
    override fun markInvoiceAsPaid(accessToken: String, invoiceId: String, paidAt: LocalDate): QontoInvoice {
        val operation = "POST /v2/client_invoices/{id}/mark_as_paid"
        return read(operation, {
            restClient.post()
                .uri("${properties.apiBaseUrl}/v2/client_invoices/{id}/mark_as_paid", invoiceId)
                .header(HttpHeaders.AUTHORIZATION, "Bearer $accessToken")
                .contentType(MediaType.APPLICATION_JSON)
                .body(objectMapper.writeValueAsString(mapOf("paid_at" to paidAt.toString())))
                .retrieve()
                .toEntity(ByteArray::class.java)
        }) { invoiceOf(it.path("client_invoice")) }
    }

    /** `POST /v2/client_invoices/{id}/unmark_as_paid`, no body: `{"client_invoice": {…}}` with status `unpaid`. */
    override fun unmarkInvoiceAsPaid(accessToken: String, invoiceId: String): QontoInvoice {
        val operation = "POST /v2/client_invoices/{id}/unmark_as_paid"
        return read(operation, {
            restClient.post()
                .uri("${properties.apiBaseUrl}/v2/client_invoices/{id}/unmark_as_paid", invoiceId)
                .header(HttpHeaders.AUTHORIZATION, "Bearer $accessToken")
                .retrieve()
                .toEntity(ByteArray::class.java)
        }) { invoiceOf(it.path("client_invoice")) }
    }

    /** `GET /v2/attachments/{id}`: `{"attachment": {"id", "file_name", "file_content_type", "url", …}}`. */
    override fun getAttachment(accessToken: String, attachmentId: String): QontoAttachment {
        val operation = "GET /v2/attachments/{id}"
        return read(operation, {
            restClient.get()
                .uri("${properties.apiBaseUrl}/v2/attachments/{id}", attachmentId)
                .header(HttpHeaders.AUTHORIZATION, "Bearer $accessToken")
                .retrieve()
                .toEntity(ByteArray::class.java)
        }) { root ->
            val node = root.path("attachment")
            QontoAttachment(
                id = node.path("id").textValue() ?: return@read null,
                fileName = node.path("file_name").textValue(),
                contentType = node.path("file_content_type").textValue(),
                url = node.path("url").textValue(),
            )
        }
    }

    /**
     * GET of the pre-signed link through [downloadClient] (no default header: no bearer, no staging token). Refused
     * before any call when the link is not `https` or Qonto's `file_content_type` is not `application/pdf`; after it,
     * when the body is over [MAX_ATTACHMENT_BYTES] or does not start with `%PDF-` (the storage host's own content type
     * is not trusted: it may answer `application/octet-stream`). A 4xx of the storage host (expired link) →
     * [QontoRequestRefusedException]; anything else → [QontoUnavailableException]. Never logs the link.
     */
    override fun downloadAttachment(attachment: QontoAttachment): ByteArray {
        val operation = "GET attachment download"
        val uri = attachment.url?.let { runCatching { URI(it) }.getOrNull() }
        if (uri == null || !"https".equals(uri.scheme, ignoreCase = true) || uri.host.isNullOrBlank()) {
            log.warn("Qonto attachment {} has no usable https download link", attachment.id)
            throw QontoUnavailableException(operation)
        }
        val declaredType = attachment.contentType?.substringBefore(';')?.trim()
        if (!MediaType.APPLICATION_PDF_VALUE.equals(declaredType, ignoreCase = true)) {
            log.warn("Qonto attachment {} is not a PDF ({})", attachment.id, declaredType ?: "no content type")
            throw QontoUnavailableException(operation)
        }
        val bytes = try {
            downloadClient.get().uri(uri).exchange { _, response ->
                val status = response.statusCode
                if (!status.is2xxSuccessful) {
                    log.warn("Qonto attachment {} download failed with HTTP {}", attachment.id, status.value())
                    throw if (status.is4xxClientError) {
                        QontoRequestRefusedException(operation, status.value())
                    } else {
                        QontoUnavailableException(operation, status.value())
                    }
                }
                response.body.use { it.readNBytes(MAX_ATTACHMENT_BYTES + 1) }
            }
        } catch (ex: QontoException) {
            throw ex
        } catch (ex: RestClientException) {
            log.warn("Qonto attachment {} download failed: {}", attachment.id, ex.javaClass.simpleName)
            throw QontoUnavailableException(operation)
        }
        if (bytes.size > MAX_ATTACHMENT_BYTES) {
            log.warn("Qonto attachment {} is larger than {} bytes", attachment.id, MAX_ATTACHMENT_BYTES)
            throw QontoUnavailableException(operation)
        }
        if (bytes.size < PDF_MAGIC.size || !bytes.copyOfRange(0, PDF_MAGIC.size).contentEquals(PDF_MAGIC)) {
            log.warn("Qonto attachment {} download is not a PDF file", attachment.id)
            throw QontoUnavailableException(operation)
        }
        return bytes
    }

    /**
     * `POST /v2/sepa/direct_debit_subscriptions` with `{"direct_debit_subscription": {"client_id",
     * "direct_debit_mandate_id", "bank_account_id", "initial_collection_date", "amount": {"value", "currency"},
     * "reference", "notify_client", "schedule_type": "one_off", "send_mandate_signature_email": false}}`; 201
     * `{"direct_debit_subscription": {…}}`.
     */
    override fun createDirectDebitSubscription(accessToken: String, draft: QontoDirectDebitDraft): QontoDirectDebitSubscription {
        val operation = "POST /v2/sepa/direct_debit_subscriptions"
        val payload = mapOf(
            "direct_debit_subscription" to linkedMapOf(
                "client_id" to draft.clientId,
                "direct_debit_mandate_id" to draft.mandateId,
                "bank_account_id" to draft.bankAccountId,
                "initial_collection_date" to draft.collectionDate.toString(),
                "amount" to linkedMapOf("value" to draft.amount.toPlainString(), "currency" to QONTO_CURRENCY),
                "reference" to draft.reference,
                "notify_client" to draft.notifyClient,
                "schedule_type" to "one_off",
                "send_mandate_signature_email" to false,
            ),
        )
        return read(operation, {
            restClient.post()
                .uri("${properties.apiBaseUrl}/v2/sepa/direct_debit_subscriptions")
                .header(HttpHeaders.AUTHORIZATION, "Bearer $accessToken")
                .contentType(MediaType.APPLICATION_JSON)
                .body(objectMapper.writeValueAsString(payload))
                .retrieve()
                .toEntity(ByteArray::class.java)
        }) { subscriptionOf(it.path("direct_debit_subscription")) }
    }

    /** `GET /v2/sepa/direct_debit_subscriptions/{id}`: `{"direct_debit_subscription": {…}}`. */
    override fun getDirectDebitSubscription(accessToken: String, subscriptionId: String): QontoDirectDebitSubscription {
        val operation = "GET /v2/sepa/direct_debit_subscriptions/{id}"
        return read(operation, {
            restClient.get()
                .uri("${properties.apiBaseUrl}/v2/sepa/direct_debit_subscriptions/{id}", subscriptionId)
                .header(HttpHeaders.AUTHORIZATION, "Bearer $accessToken")
                .retrieve()
                .toEntity(ByteArray::class.java)
        }) { subscriptionOf(it.path("direct_debit_subscription")) }
    }

    /**
     * `GET /v2/sepa/direct_debit_subscriptions?status[]=…&status[]=…&page=…&per_page=100` (the parameter repeated once
     * per status, brackets percent-encoded): `{"direct_debit_subscriptions": […], "meta": {"next_page": …}}`.
     */
    override fun listDirectDebitSubscriptions(
        accessToken: String,
        statuses: List<String>,
        page: Int,
    ): QontoDirectDebitSubscriptionPage {
        QontoDirectDebitSubscription.requireListable(statuses)
        val operation = "GET /v2/sepa/direct_debit_subscriptions"
        val builder = UriComponentsBuilder.fromUriString("${properties.apiBaseUrl}/v2/sepa/direct_debit_subscriptions")
        statuses.forEach { builder.queryParam("status[]", it) }
        val uri = builder.queryParam("page", page).queryParam("per_page", BILLING_PER_PAGE).encode().build().toUri()
        return read(operation, {
            restClient.get().uri(uri)
                .header(HttpHeaders.AUTHORIZATION, "Bearer $accessToken")
                .retrieve()
                .toEntity(ByteArray::class.java)
        }) { root ->
            val items = root.path("direct_debit_subscriptions")
            if (!items.isArray) return@read null
            QontoDirectDebitSubscriptionPage(items.map { subscriptionOf(it) ?: return@read null }, nextPageOf(root, page))
        }
    }

    /** `POST /v2/sepa/direct_debit_subscriptions/{id}/cancel`, no body: `{"direct_debit_subscription": {…}}` canceled. */
    override fun cancelDirectDebitSubscription(accessToken: String, subscriptionId: String): QontoDirectDebitSubscription {
        val operation = "POST /v2/sepa/direct_debit_subscriptions/{id}/cancel"
        return read(operation, {
            restClient.post()
                .uri("${properties.apiBaseUrl}/v2/sepa/direct_debit_subscriptions/{id}/cancel", subscriptionId)
                .header(HttpHeaders.AUTHORIZATION, "Bearer $accessToken")
                .retrieve()
                .toEntity(ByteArray::class.java)
        }) { subscriptionOf(it.path("direct_debit_subscription")) }
    }

    /** `GET /v2/sepa/direct_debit_collections/{id}`: `{"direct_debit_collection": {…}}`. */
    override fun getDirectDebitCollection(accessToken: String, collectionId: String): QontoDirectDebitCollection {
        val operation = "GET /v2/sepa/direct_debit_collections/{id}"
        return read(operation, {
            restClient.get()
                .uri("${properties.apiBaseUrl}/v2/sepa/direct_debit_collections/{id}", collectionId)
                .header(HttpHeaders.AUTHORIZATION, "Bearer $accessToken")
                .retrieve()
                .toEntity(ByteArray::class.java)
        }) { collectionOf(it.path("direct_debit_collection")) }
    }

    /**
     * `GET /v2/sepa/direct_debit_collections?direct_debit_subscription_id=…&page=…&per_page=100`:
     * `{"direct_debit_collections": […], "meta": {"next_page": …}}`.
     */
    override fun listDirectDebitCollections(
        accessToken: String,
        subscriptionId: String,
        page: Int,
    ): QontoDirectDebitCollectionPage {
        val operation = "GET /v2/sepa/direct_debit_collections"
        return read(operation, {
            restClient.get()
                .uri(
                    "${properties.apiBaseUrl}/v2/sepa/direct_debit_collections?direct_debit_subscription_id={id}&page={page}&per_page={perPage}",
                    subscriptionId, page, BILLING_PER_PAGE,
                )
                .header(HttpHeaders.AUTHORIZATION, "Bearer $accessToken")
                .retrieve()
                .toEntity(ByteArray::class.java)
        }) { root ->
            val items = root.path("direct_debit_collections")
            if (!items.isArray) return@read null
            QontoDirectDebitCollectionPage(items.map { collectionOf(it) ?: return@read null }, nextPageOf(root, page))
        }
    }

    /**
     * Runs a billing [call] (failures mapped as in [raw]), parses its body and maps it with [map]. A body that does not
     * parse, a mapping that returns null (a missing id) or throws (a malformed date or amount) →
     * [QontoUnavailableException] with the operation and the status only: unlike a mandate answer, a billing answer is
     * never kept (it may list every IBAN of the organization), not even in the exception.
     */
    private fun <T : Any> read(operation: String, call: () -> ResponseEntity<ByteArray>, map: (JsonNode) -> T?): T {
        val response = raw(operation, call)
        val value = try {
            map(objectMapper.readTree(response.body))
        } catch (ex: Exception) {
            log.warn("Qonto {} answered a value CommonLink cannot read: {}", operation, ex.javaClass.simpleName)
            null
        }
        return value ?: run {
            log.warn("Qonto {} answered HTTP {} with an unreadable body", operation, response.httpStatus)
            throw QontoUnavailableException(operation, response.httpStatus)
        }
    }

    /** Reads a `client` object; null when it has no `id`. */
    private fun clientInfoOf(node: JsonNode): QontoClientInfo? {
        val id = node.path("id").textValue() ?: return null
        val reachable = node.path("e_invoicing_reachable").takeIf { it.isBoolean }?.booleanValue()
        return QontoClientInfo(id, reachable)
    }

    /** Reads a `client_invoice` object; null when it has no `id`. Our IBAN is read from `payment_methods[0]`. */
    private fun invoiceOf(node: JsonNode): QontoInvoice? {
        val id = node.path("id").textValue() ?: return null
        val payment = node.path("payment_methods").path(0)
        return QontoInvoice(
            id = id,
            number = node.path("number").textValue(),
            status = node.path("status").textValue(),
            totalAmount = amountOf(node.path("total_amount")),
            vatAmount = amountOf(node.path("vat_amount")),
            issueDate = dateOf(node.path("issue_date")),
            dueDate = dateOf(node.path("due_date")),
            paidAt = node.path("paid_at").textValue(),
            attachmentId = node.path("attachment_id").textValue(),
            clientId = node.path("client").path("id").textValue(),
            paymentIban = payment.path("iban").textValue(),
            paymentBic = payment.path("bic").textValue(),
            performanceStart = dateOf(node.path("performance_start_date")),
            performanceEnd = dateOf(node.path("performance_end_date")),
        )
    }

    /** Reads a `direct_debit_subscription` object; null when it has no `id`. */
    private fun subscriptionOf(node: JsonNode): QontoDirectDebitSubscription? {
        val id = node.path("id").textValue() ?: return null
        return QontoDirectDebitSubscription(
            id = id,
            mandateId = node.path("direct_debit_mandate_id").textValue(),
            bankAccountId = node.path("bank_account_id").textValue(),
            initialCollectionDate = dateOf(node.path("initial_collection_date")),
            amount = amountOf(node.path("amount")),
            reference = node.path("reference").textValue(),
            status = node.path("status").textValue(),
            nextCollectionDate = dateOf(node.path("schedule_next_collection_date")),
            createdAt = node.path("created_at").textValue(),
        )
    }

    /** Reads a `direct_debit_collection` object; null when it has no `id`. */
    private fun collectionOf(node: JsonNode): QontoDirectDebitCollection? {
        val id = node.path("id").textValue() ?: return null
        return QontoDirectDebitCollection(
            id = id,
            subscriptionId = node.path("direct_debit_subscription_id").textValue(),
            amount = amountOf(node.path("amount")),
            collectionDate = dateOf(node.path("collection_date")),
            reference = node.path("reference").textValue(),
            status = node.path("status").textValue(),
            statusReason = node.path("status_reason").textValue(),
            statusReasonCode = node.path("status_reason_code").textValue(),
            statusReasonGroup = node.path("status_reason_group").textValue(),
            uniqueMandateReference = node.path("unique_mandate_reference").textValue(),
        )
    }

    /**
     * The `value` of an amount object (`{"value": "96.00", "currency": "EUR"}`) at scale 2; null when absent. A value
     * with more than 2 decimals throws (never rounded silently).
     */
    private fun amountOf(node: JsonNode): BigDecimal? {
        val value = node.path("value")
        if (value.isMissingNode || value.isNull) return null
        return BigDecimal(value.asText()).setScale(2, RoundingMode.UNNECESSARY)
    }

    /** A `YYYY-MM-DD` date; null when absent. */
    private fun dateOf(node: JsonNode): LocalDate? = node.textValue()?.let(LocalDate::parse)

    /** `meta.next_page` when it is a page after [page]; null otherwise (`null` or the sandbox's `0` end the list). */
    private fun nextPageOf(root: JsonNode, page: Int): Int? =
        root.path("meta").path("next_page").takeIf { it.isInt }?.intValue()?.takeIf { it > page }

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

    /**
     * The exception for an error answer [ex] of [operation]: 401 → [QontoUnauthorizedException]; 400, 403, 404, 409,
     * 412, 422 → [QontoRequestRefusedException] with Qonto's error code, the refused field (`errors[0].source.pointer`)
     * and the raw body; anything else (429, 5xx) → [QontoUnavailableException]. Logs the code, the pointer and Qonto's
     * `trace_id` (body, else the [TRACE_ID_HEADER] header), never the body.
     */
    private fun refused(operation: String, ex: RestClientResponseException): RuntimeException {
        val status = ex.statusCode.value()
        val body = String(ex.responseBodyAsByteArray, Charsets.UTF_8).ifEmpty { null }
        val root = body?.let { runCatching { objectMapper.readTree(it) }.getOrNull() }
        val firstError = root?.path("errors")?.path(0)
        val code = firstError?.path("code")?.textValue()
        val pointer = firstError?.path("source")?.path("pointer")?.textValue()
        val traceId = root?.path("trace_id")?.textValue() ?: ex.responseHeaders?.getFirst(TRACE_ID_HEADER)
        log.warn(
            "Qonto {} failed with HTTP {} ({}, field {}, trace_id {})",
            operation, status, code ?: "no error code", pointer ?: "none", traceId ?: "none",
        )
        return when (status) {
            401 -> QontoUnauthorizedException(operation, status)
            400, 403, 404, 409, 412, 422 -> QontoRequestRefusedException(operation, status, code, body, pointer, traceId)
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
