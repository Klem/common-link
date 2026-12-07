package org.commonlink.service

import com.fasterxml.jackson.databind.ObjectMapper
import org.commonlink.config.QontoProperties
import org.commonlink.exception.QontoRequestRefusedException
import org.commonlink.exception.QontoUnauthorizedException
import org.slf4j.LoggerFactory
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty
import org.springframework.context.annotation.Profile
import org.springframework.stereotype.Component
import java.time.Clock
import java.time.temporal.ChronoUnit
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong

/**
 * Qonto demo mode (`app.qonto.mock=true`, decision n°32 of the SEPA mandate sprint): answers like Qonto without any
 * network call, so the whole journey runs locally and in tests before the sandbox is usable. Never loaded under the
 * `prod` profile ([org.commonlink.config.QontoMockGuard] also refuses to start there with the flag on).
 *
 * - Authorization: [QontoConnectionService] hands out our own callback with a code starting with [MOCK_CODE_PREFIX];
 *   any other code is refused like an expired one.
 * - Tokens: random values, 1 hour, every configured scope granted. A refresh token is single use, as at Qonto.
 * - Organization: the expected one ([getOrganization]), so the organization check passes.
 * - Webhook subscriptions: kept in memory.
 * - Clients and SEPA direct debit mandates: kept in memory for the run, with bodies shaped like Qonto's documented
 *   ones. A created mandate is `pending_signature`; its `sign_url` is [devSignUrl], the demo endpoint that signs it
 *   ([sign]: `approved`, signature date, demo IBAN). Cancellation follows Qonto's rule (`mandate_not_cancelable`, HTTP
 *   422, once in a final state).
 */
@Component
@Profile("!prod")
@ConditionalOnProperty(prefix = "app.qonto", name = ["mock"], havingValue = "true")
class FakeQontoGateway(
    private val properties: QontoProperties,
    private val objectMapper: ObjectMapper,
) : QontoGateway {
    private val log = LoggerFactory.getLogger(javaClass)

    private val usedRefreshTokens = ConcurrentHashMap.newKeySet<String>()
    private val subscriptions = ConcurrentHashMap<String, QontoWebhookSubscription>()
    private val clients = ConcurrentHashMap<String, QontoClientDraft>()
    private val mandates = ConcurrentHashMap<String, FakeMandate>()
    private val references = AtomicLong()

    /** Clock of the simulated signature dates; replaced in tests. */
    internal var clock: Clock = Clock.systemUTC()

    /** A mandate of the demo run. */
    private class FakeMandate(
        val id: String,
        val clientId: String,
        val reference: String,
        @Volatile var status: String,
        @Volatile var signatureDate: String? = null,
        @Volatile var iban: String? = null,
    )

    companion object {
        /** Prefix of the authorization codes the demo mode accepts. */
        const val MOCK_CODE_PREFIX = "mock-code-"

        private const val MOCK_REFRESH_PREFIX = "mock-refresh-"

        private const val ACCESS_TOKEN_SECONDS = 3600L

        /** IBAN of every signed demo mandate: the example of Qonto's mandate documentation. */
        const val DEMO_IBAN = "FR7630006000011234567890189"

        /** Organization id of the demo when `app.qonto.expected-organization-id` is blank (local). */
        const val DEMO_ORGANIZATION_ID = "00000000-0000-4000-8000-00000000c0de"

        /** Legal name of the demo organization. */
        const val DEMO_ORGANIZATION_LEGAL_NAME = "CommonLink (demo)"

        /** Qonto statuses from which a mandate can no longer be canceled. */
        private val FINAL_STATUSES = setOf("canceled", "expired", "declined")
    }

    init {
        log.warn("Qonto DEMO MODE: no call to Qonto, every answer is simulated")
    }

    /** Accepts a code issued by the demo authorization only. */
    override fun exchangeCode(code: String): QontoTokens {
        if (!code.startsWith(MOCK_CODE_PREFIX)) throw QontoUnauthorizedException("token authorization_code", 400, "invalid_grant")
        return issue()
    }

    /** Accepts a demo refresh token once, as Qonto does (a restart forgets which ones were used). */
    override fun refreshTokens(refreshToken: String): QontoTokens {
        if (!refreshToken.startsWith(MOCK_REFRESH_PREFIX) || !usedRefreshTokens.add(refreshToken)) throw QontoUnauthorizedException("token refresh_token", 400, "invalid_grant")
        return issue()
    }

    /**
     * The demo organization: its id is `app.qonto.expected-organization-id`, so the demo connection always passes the
     * organization check, or [DEMO_ORGANIZATION_ID] when that property is blank.
     */
    override fun getOrganization(accessToken: String): QontoOrganization =
        QontoOrganization(properties.expectedOrganizationId.trim().ifEmpty { DEMO_ORGANIZATION_ID }, DEMO_ORGANIZATION_LEGAL_NAME)

    /** The subscriptions created in this run. */
    override fun listWebhookSubscriptions(accessToken: String): List<QontoWebhookSubscription> = subscriptions.values.toList()

    /** Records the subscription and returns a random id. */
    override fun createWebhookSubscription(
        accessToken: String,
        callbackUrl: String,
        types: List<String>,
        secret: String,
    ): String {
        val id = UUID.randomUUID().toString()
        subscriptions[id] = QontoWebhookSubscription(id, callbackUrl, types)
        return id
    }

    /** Forgets the subscription. */
    override fun deleteWebhookSubscription(accessToken: String, subscriptionId: String) {
        subscriptions.remove(subscriptionId)
    }

    /** Records the client and returns `{"client": {…}}` with a random id. */
    override fun createClient(accessToken: String, client: QontoClientDraft): QontoCreatedClient {
        val id = UUID.randomUUID().toString()
        clients[id] = client
        val body = json(mapOf("client" to mapOf("id" to id, "kind" to "company", "name" to client.name)))
        return QontoCreatedClient(QontoRawResponse(200, body), id)
    }

    /** The client's mandates of this run, on a single page. */
    override fun listMandates(accessToken: String, clientId: String, page: Int): QontoMandatePage {
        val items = mandates.values.filter { it.clientId == clientId && page == 1 }
        val body = json(
            mapOf(
                "direct_debit_mandates" to items.map { jsonOf(it) },
                "meta" to mapOf(
                    "current_page" to page, "next_page" to null, "prev_page" to null,
                    "total_pages" to 1, "total_count" to items.size, "per_page" to 100,
                ),
            ),
        )
        return QontoMandatePage(QontoRawResponse(200, body), items.map { mandateOf(it) }, null)
    }

    /** The mandate as it stands in this run; unknown → HTTP 404 `not_found`, as at Qonto. */
    override fun getMandate(accessToken: String, mandateId: String): QontoMandateResult {
        val mandate = find("GET /v2/sepa/direct_debit_mandates/{id}", mandateId)
        return QontoMandateResult(QontoRawResponse(200, json(mapOf("direct_debit_mandate" to jsonOf(mandate)))), mandateOf(mandate))
    }

    /** A new `pending_signature` mandate whose `sign_url` is the demo signing endpoint (HTTP 201, as at Qonto). */
    override fun createMandate(accessToken: String, clientId: String): QontoMandateResult {
        val id = UUID.randomUUID().toString()
        val mandate = FakeMandate(id, clientId, "CLDEMO%08d".format(references.incrementAndGet()), "pending_signature")
        mandates[id] = mandate
        return QontoMandateResult(QontoRawResponse(201, json(mapOf("direct_debit_mandate" to jsonOf(mandate)))), mandateOf(mandate))
    }

    /** Cancels a pending or signed mandate; a final one → HTTP 422 `mandate_not_cancelable`, as at Qonto. */
    override fun cancelMandate(accessToken: String, mandateId: String): QontoRawResponse {
        val operation = "POST /v2/sepa/direct_debit_mandates/{id}/cancel"
        val mandate = find(operation, mandateId)
        if (mandate.status in FINAL_STATUSES) {
            val body = json(mapOf("errors" to listOf(mapOf("code" to "mandate_not_cancelable", "detail" to "Mandate cannot be canceled"))))
            throw QontoRequestRefusedException(operation, 422, "mandate_not_cancelable", body)
        }
        mandate.status = "canceled"
        return QontoRawResponse(200, "{}")
    }

    /**
     * Demo signature of [mandateId] (what the association would do on Qonto's page): `approved`, signature date now,
     * [DEMO_IBAN]. Returns false when the mandate is unknown or not awaiting its signature.
     */
    fun sign(mandateId: String): Boolean {
        val mandate = mandates[mandateId] ?: return false
        if (mandate.status != "pending_signature") return false
        mandate.signatureDate = clock.instant().truncatedTo(ChronoUnit.SECONDS).toString()
        mandate.iban = DEMO_IBAN
        mandate.status = "approved"
        log.info("Qonto DEMO MODE: mandate {} signed", mandateId)
        return true
    }

    /**
     * Where a demo mandate is signed: the dev endpoint of this API, on the host of [QontoProperties.redirectUri] (set
     * in demo mode, since "Connecter Qonto" already needs it).
     */
    fun devSignUrl(mandateId: String): String =
        "${properties.redirectUri.substringBefore("/api/public/")}/api/public/dev/qonto/mandates/$mandateId/sign"

    /** The mandate of this run, or HTTP 404 `not_found` as at Qonto. */
    private fun find(operation: String, mandateId: String): FakeMandate =
        mandates[mandateId] ?: throw QontoRequestRefusedException(
            operation, 404, "not_found",
            json(mapOf("errors" to listOf(mapOf("code" to "not_found", "detail" to "Object not found")))),
        )

    /** The documented fields of a mandate; `sign_url` only while awaiting the signature, as at Qonto. */
    private fun jsonOf(m: FakeMandate): Map<String, Any?> = linkedMapOf(
        "id" to m.id,
        "unique_mandate_reference" to m.reference,
        "client_id" to m.clientId,
        "status" to m.status,
        "is_cancelable" to (m.status !in FINAL_STATUSES),
        "mandate_signature_date" to m.signatureDate,
        "sign_url" to if (m.status == "pending_signature") devSignUrl(m.id) else null,
        "iban" to m.iban,
    )

    /** [m] as the gateway returns it; `signUrl` only while awaiting the signature, as at Qonto. */
    private fun mandateOf(m: FakeMandate) = QontoMandate(
        id = m.id,
        clientId = m.clientId,
        uniqueMandateReference = m.reference,
        status = m.status,
        signatureDate = m.signatureDate,
        signUrl = if (m.status == "pending_signature") devSignUrl(m.id) else null,
        iban = m.iban,
    )

    /** [value] serialised as the raw body a Qonto answer would carry. */
    private fun json(value: Any): String = objectMapper.writeValueAsString(value)

    /** A fresh fake pair: random access token, `mock-refresh-` refresh token, every configured scope granted. */
    private fun issue(): QontoTokens {
        val refresh = "$MOCK_REFRESH_PREFIX${UUID.randomUUID()}"
        return QontoTokens("mock-access-${UUID.randomUUID()}", refresh, ACCESS_TOKEN_SECONDS, properties.scopes)
    }
}
