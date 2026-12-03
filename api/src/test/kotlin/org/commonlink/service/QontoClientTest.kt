package org.commonlink.service

import org.commonlink.config.QontoProperties
import org.commonlink.exception.QontoRequestRefusedException
import org.commonlink.exception.QontoUnauthorizedException
import org.commonlink.exception.QontoUnavailableException
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test
import org.springframework.http.HttpHeaders
import org.springframework.http.HttpMethod
import org.springframework.http.HttpStatus
import org.springframework.http.MediaType
import org.springframework.test.web.client.MockRestServiceServer
import org.springframework.test.web.client.match.MockRestRequestMatchers.content
import org.springframework.test.web.client.match.MockRestRequestMatchers.header
import org.springframework.test.web.client.match.MockRestRequestMatchers.headerDoesNotExist
import org.springframework.test.web.client.match.MockRestRequestMatchers.jsonPath
import org.springframework.test.web.client.match.MockRestRequestMatchers.method
import org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo
import org.springframework.test.web.client.response.MockRestResponseCreators.withStatus
import org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess
import org.springframework.util.LinkedMultiValueMap
import org.springframework.web.client.RestClient

/**
 * [QontoClient] against a simulated HTTP server ([MockRestServiceServer]).
 *
 * Response bodies follow the schemas of Qonto's documentation, read 2026-12-03: token endpoint
 * (api-reference/business-api/authentication/oauth2/create_tokens.md: `access_token`, `expires_in`, `refresh_token`,
 * `scope`, `token_type`; errors `{"error", "error_description"}`), webhook subscriptions
 * (create-a-webhook-subscription.md: subscription fields at the JSON root plus `secret`; list-webhook-subscriptions.md:
 * `{"subscriptions": […], "meta": {…}}`), API errors `{"errors": [{"code", "detail"}]}`. They are built from those
 * documented fields, not captured (a captured token response would hold live tokens). The field names were proven
 * against the sandbox on 2026-12-03 by a real "Connecter Qonto": code exchange (10 scopes granted), webhook
 * subscription list and creation. Refresh and deletion are not exercised there yet.
 */
class QontoClientTest {

    private val tokenUrl = "https://oauth-sandbox.staging.qonto.co/oauth2/token"
    private val apiBase = "https://thirdparty-sandbox.staging.qonto.co"

    private fun client(stagingToken: String = "staging-123"): Pair<QontoClient, MockRestServiceServer> {
        val builder = RestClient.builder()
        val server = MockRestServiceServer.bindTo(builder).build()
        val props = QontoProperties(
            apiBaseUrl = apiBase,
            oauthTokenUrl = tokenUrl,
            clientId = "client-abc",
            clientSecret = "secret-xyz",
            stagingToken = stagingToken,
            redirectUri = "https://api.example.org/api/public/webhooks/qonto",
        )
        return QontoClient(props, builder) to server
    }

    private val tokenBody = """
        {"access_token":"at-1","expires_in":3600,"refresh_token":"rt-2",
         "scope":"offline_access webhook sepa_direct_debit.read","token_type":"bearer"}
    """.trimIndent()

    @Test
    fun `code exchange - form body carries the client credentials, no Basic header, staging header sent`() {
        val (client, server) = client()
        val expectedForm = LinkedMultiValueMap<String, String>().apply {
            add("grant_type", "authorization_code")
            add("code", "the-code")
            add("redirect_uri", "https://api.example.org/api/public/webhooks/qonto")
            add("client_id", "client-abc")
            add("client_secret", "secret-xyz")
        }
        server.expect(requestTo(tokenUrl))
            .andExpect(method(HttpMethod.POST))
            .andExpect(header("X-Qonto-Staging-Token", "staging-123"))
            .andExpect(headerDoesNotExist(HttpHeaders.AUTHORIZATION))
            .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_FORM_URLENCODED))
            .andExpect(content().formData(expectedForm))
            .andRespond(withSuccess(tokenBody, MediaType.APPLICATION_JSON))

        val tokens = client.exchangeCode("the-code")

        server.verify()
        assertEquals("at-1", tokens.accessToken)
        assertEquals("rt-2", tokens.refreshToken)
        assertEquals(3600L, tokens.expiresIn)
        assertEquals("offline_access webhook sepa_direct_debit.read", tokens.scope)
    }

    @Test
    fun `refresh - sends the refresh token and credentials, returns the new single-use refresh token`() {
        val (client, server) = client()
        val expectedForm = LinkedMultiValueMap<String, String>().apply {
            add("grant_type", "refresh_token")
            add("refresh_token", "rt-1")
            add("client_id", "client-abc")
            add("client_secret", "secret-xyz")
        }
        server.expect(requestTo(tokenUrl))
            .andExpect(content().formData(expectedForm))
            .andExpect(headerDoesNotExist(HttpHeaders.AUTHORIZATION))
            .andRespond(withSuccess(tokenBody, MediaType.APPLICATION_JSON))

        val tokens = client.refreshTokens("rt-1")

        server.verify()
        assertEquals("rt-2", tokens.refreshToken)
    }

    @Test
    fun `no staging header when the staging token is blank (production)`() {
        val (client, server) = client(stagingToken = "")
        server.expect(requestTo(tokenUrl))
            .andExpect(headerDoesNotExist("X-Qonto-Staging-Token"))
            .andRespond(withSuccess(tokenBody, MediaType.APPLICATION_JSON))

        client.refreshTokens("rt-1")

        server.verify()
    }

    @Test
    fun `invalid_grant on refresh - unauthorized with the OAuth error code`() {
        val (client, server) = client()
        server.expect(requestTo(tokenUrl))
            .andRespond(
                withStatus(HttpStatus.BAD_REQUEST)
                    .contentType(MediaType.APPLICATION_JSON)
                    .body("""{"error":"invalid_grant","error_description":"The provided authorization grant is invalid"}"""),
            )

        val ex = assertThrows(QontoUnauthorizedException::class.java) { client.refreshTokens("rt-old") }
        assertEquals("invalid_grant", ex.oauthError)
    }

    @Test
    fun `token response without refresh token (offline_access missing) - unavailable`() {
        val (client, server) = client()
        server.expect(requestTo(tokenUrl))
            .andRespond(
                withSuccess("""{"access_token":"at-1","expires_in":3600,"scope":"webhook","token_type":"bearer"}""", MediaType.APPLICATION_JSON),
            )

        assertThrows(QontoUnavailableException::class.java) { client.exchangeCode("c") }
    }

    @Test
    fun `token endpoint 5xx - unavailable`() {
        val (client, server) = client()
        server.expect(requestTo(tokenUrl)).andRespond(withStatus(HttpStatus.BAD_GATEWAY))

        assertThrows(QontoUnavailableException::class.java) { client.refreshTokens("rt") }
    }

    @Test
    fun `create subscription - bearer, staging header, our secret and the types in the JSON body, id read at the root`() {
        val (client, server) = client()
        server.expect(requestTo("$apiBase/v2/webhook_subscriptions"))
            .andExpect(method(HttpMethod.POST))
            .andExpect(header(HttpHeaders.AUTHORIZATION, "Bearer at-1"))
            .andExpect(header("X-Qonto-Staging-Token", "staging-123"))
            .andExpect(jsonPath("$.callback_url").value("https://api.example.org/api/public/webhooks/qonto/events"))
            .andExpect(jsonPath("$.types[0]").value("v1/sepa-direct-debit-mandates"))
            .andExpect(jsonPath("$.secret").value("s".repeat(43)))
            .andRespond(
                withStatus(HttpStatus.CREATED).contentType(MediaType.APPLICATION_JSON).body(
                    """
                    {"id":"5f1b2c3d-0000-4000-8000-000000000001","organization_id":"o","membership_id":"m",
                     "callback_url":"https://api.example.org/api/public/webhooks/qonto/events",
                     "types":["v1/sepa-direct-debit-mandates"],"description":"CommonLink",
                     "created_at":"2026-12-03T10:00:00Z","updated_at":"2026-12-03T10:00:00Z","secret":"s"}
                    """.trimIndent(),
                ),
            )

        val id = client.createWebhookSubscription(
            "at-1",
            "https://api.example.org/api/public/webhooks/qonto/events",
            listOf("v1/sepa-direct-debit-mandates"),
            "s".repeat(43),
        )

        server.verify()
        assertEquals("5f1b2c3d-0000-4000-8000-000000000001", id)
    }

    @Test
    fun `list subscriptions - reads the subscriptions array`() {
        val (client, server) = client()
        server.expect(requestTo("$apiBase/v2/webhook_subscriptions?per_page=100"))
            .andExpect(method(HttpMethod.GET))
            .andRespond(
                withSuccess(
                    """
                    {"subscriptions":[{"id":"sub-1","callback_url":"https://x/events","types":["v1/sepa-direct-debit-mandates"],
                      "organization_id":"o","membership_id":"m","description":null,
                      "created_at":"2026-12-03T10:00:00Z","updated_at":"2026-12-03T10:00:00Z"}],
                     "meta":{"current_page":1,"next_page":null,"prev_page":null,"total_pages":1,"total_count":1,"per_page":100}}
                    """.trimIndent(),
                    MediaType.APPLICATION_JSON,
                ),
            )

        val list = client.listWebhookSubscriptions("at-1")

        assertEquals(listOf(QontoWebhookSubscription("sub-1", "https://x/events", listOf("v1/sepa-direct-debit-mandates"))), list)
    }

    @Test
    fun `delete subscription - a 404 counts as deleted, a 403 is refused with Qonto's code`() {
        val (client, server) = client()
        server.expect(requestTo("$apiBase/v2/webhook_subscriptions/sub-1"))
            .andExpect(method(HttpMethod.DELETE))
            .andRespond(
                withStatus(HttpStatus.NOT_FOUND).contentType(MediaType.APPLICATION_JSON)
                    .body("""{"errors":[{"code":"not_found","detail":"Object not found"}]}"""),
            )
        server.expect(requestTo("$apiBase/v2/webhook_subscriptions/sub-2"))
            .andRespond(
                withStatus(HttpStatus.FORBIDDEN).contentType(MediaType.APPLICATION_JSON)
                    .body("""{"errors":[{"code":"forbidden","detail":"Forbidden"}]}"""),
            )

        client.deleteWebhookSubscription("at-1", "sub-1")
        val ex = assertThrows(QontoRequestRefusedException::class.java) { client.deleteWebhookSubscription("at-1", "sub-2") }

        assertEquals(403, ex.status)
        assertEquals("forbidden", ex.errorCode)
    }

    @Test
    fun `API 401 - unauthorized`() {
        val (client, server) = client()
        server.expect(requestTo("$apiBase/v2/webhook_subscriptions?per_page=100"))
            .andRespond(withStatus(HttpStatus.UNAUTHORIZED))

        assertThrows(QontoUnauthorizedException::class.java) { client.listWebhookSubscriptions("at-1") }
    }
}
