package org.commonlink.service

import com.fasterxml.jackson.databind.ObjectMapper
import org.commonlink.config.QontoProperties
import org.commonlink.config.QontoRestClientConfig
import org.commonlink.exception.QontoApiErrors
import org.commonlink.exception.QontoRequestRefusedException
import org.commonlink.exception.QontoUnauthorizedException
import org.commonlink.exception.QontoUnavailableException
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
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
import java.math.BigDecimal
import java.time.Instant
import java.time.LocalDate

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
        val (client, server, _) = clientWithDownload(stagingToken)
        return client to server
    }

    /**
     * A client whose API calls go to the first simulated server and whose attachment downloads go to the second, built
     * without any default header, as [QontoRestClientConfig.qontoDownloadRestClient] does.
     */
    private fun clientWithDownload(
        stagingToken: String = "staging-123",
    ): Triple<QontoClient, MockRestServiceServer, MockRestServiceServer> {
        val builder = RestClient.builder()
        val server = MockRestServiceServer.bindTo(builder).build()
        val downloadBuilder = RestClient.builder()
        val downloadServer = MockRestServiceServer.bindTo(downloadBuilder).build()
        val props = QontoProperties(
            apiBaseUrl = apiBase,
            oauthTokenUrl = tokenUrl,
            clientId = "client-abc",
            clientSecret = "secret-xyz",
            stagingToken = stagingToken,
            redirectUri = "https://api.example.org/api/public/webhooks/qonto",
        )
        val restClient = QontoRestClientConfig.withQontoHeaders(builder, props).build()
        return Triple(QontoClient(props, restClient, ObjectMapper().findAndRegisterModules(), downloadBuilder.build()), server, downloadServer)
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

    // ── Organization (audit M1) ──────────────────────────────────────────────────────────────────────────────
    // Built from the documented example of GET /v2/organization (api-reference/business-api/organization-accounts/
    // organizations/retrieve-the-authenticated-organization-and-list-bank-accounts.md, read on 2026-12-07): the
    // `organization` wrapper, its id, slug and legal_name as in the documented example, and one bank account carrying
    // the documented field names with illustrative values (IBAN of Qonto's mandate documentation example). Not captured
    // from the sandbox.

    private val organizationJson = """
        {"organization":{"id":"cb47875a-9b12-416e-aa9a-265b9dfaeee7","name":"Elektro Tesla","slug":"elektro-tesla-gmbh-3066",
          "legal_name":"Elektro Tesla GmbH","locale":"de","legal_country":"DE","legal_form":"GmbH",
          "bank_accounts":[{"id":"0190b5e4-8a10-7c3c-a1e2-1b0a2e3f4a5b","slug":"elektro-tesla-gmbh-3066-bank-account-1",
            "iban":"FR7630006000011234567890189","bic":"TRZOFR21XXX","currency":"EUR","balance":100.0,"balance_cents":10000,
            "authorized_balance":100.0,"authorized_balance_cents":10000,"name":"Main account",
            "updated_at":"2026-12-07T10:00:00.000Z","status":"active","main":true,"is_external_account":false,
            "account_number":null}]}}
    """.trimIndent()

    @Test
    fun `organization - bearer and staging header, id and legal name read from the organization wrapper`() {
        val (client, server) = client()
        server.expect(requestTo("$apiBase/v2/organization"))
            .andExpect(method(HttpMethod.GET))
            .andExpect(header(HttpHeaders.AUTHORIZATION, "Bearer at-1"))
            .andExpect(header("X-Qonto-Staging-Token", "staging-123"))
            .andRespond(withSuccess(organizationJson, MediaType.APPLICATION_JSON))

        val organization = client.getOrganization("at-1")

        server.verify()
        assertEquals(QontoOrganization("cb47875a-9b12-416e-aa9a-265b9dfaeee7", "Elektro Tesla GmbH"), organization)
        assertFalse(organization.toString().contains("cb47875a"), "toString never prints the organization id")
    }

    @Test
    fun `organization - no id nor legal name gives nulls, the caller refuses it`() {
        val (client, server) = client()
        server.expect(requestTo("$apiBase/v2/organization"))
            .andRespond(withSuccess("""{"organization":{"slug":"x","legal_name":null}}""", MediaType.APPLICATION_JSON))

        assertEquals(QontoOrganization(null, null), client.getOrganization("at-1"))
    }

    @Test
    fun `organization - 401 unauthorized, 5xx unavailable`() {
        val (client, server) = client()
        server.expect(requestTo("$apiBase/v2/organization")).andRespond(withStatus(HttpStatus.UNAUTHORIZED))
        server.expect(requestTo("$apiBase/v2/organization")).andRespond(withStatus(HttpStatus.BAD_GATEWAY))

        assertThrows(QontoUnauthorizedException::class.java) { client.getOrganization("at-1") }
        assertThrows(QontoUnavailableException::class.java) { client.getOrganization("at-1") }
    }

    // ── SEPA direct debit mandates and clients (S3) ──────────────────────────────────────────────────────────
    // Mandate bodies captured from the Qonto sandbox on 2026-12-04 (qonto_mandate_responses): creation (201), re-read
    // once signed (its IBAN is a generated test IBAN, not an account), list of a client without mandates. Not captured (no stored answer): the `{"client": {…}}` wrapper of
    // client creation, from invoicing/clients/create-a-client.md, and the cancel answer, whose body is not documented.
    // Built from Qonto's schemas (read on 2026-12-03), not captured: the two-page list (index.md, `Pagination`) and the
    // UTF-8 re-read (show.md, plus a "note" field outside the schema). Synthetic on purpose: the list whose next_page is
    // not after the current page (seen neither in the sandbox nor in the doc), a guard against a reading loop.

    private val mandateJson = """{"direct_debit_mandate":{"id":"01a2408c-7797-7b66-bcdc-a1a18a59f251",""" +
        """"unique_mandate_reference":"01M908RXWQY8Z6F7X5V9H5W0SC","client_id":"01a2408c-766e-7eed-9b87-93805455224c",""" +
        """"status":"pending_signature",""" +
        """"sign_url":"https://pay-sandbox.staging.qonto.co/mandates/01a2408c-7797-7b66-bcdc-a1a18a59f251",""" +
        """"created_at":"2026-12-04T10:14:37Z","is_cancelable":true}}"""

    private val signedMandateJson = """{"direct_debit_mandate":{"id":"01a2408c-7797-7b66-bcdc-a1a18a59f251",""" +
        """"unique_mandate_reference":"01M908RXWQY8Z6F7X5V9H5W0SC","client_id":"01a2408c-766e-7eed-9b87-93805455224c",""" +
        """"status":"approved","mandate_signature_date":"2026-12-04T00:00:00Z","created_at":"2026-12-04T10:14:37Z",""" +
        """"iban":"FR9230003000402432986236L29","is_cancelable":true}}"""

    @Test
    fun `create client - bare body with kind company, name, locale fr, e-mail and SIREN, id read from the client wrapper`() {
        val (client, server) = client()
        server.expect(requestTo("$apiBase/v2/clients"))
            .andExpect(method(HttpMethod.POST))
            .andExpect(header(HttpHeaders.AUTHORIZATION, "Bearer at-1"))
            .andExpect(header("X-Qonto-Staging-Token", "staging-123"))
            .andExpect(content().json("""{"kind":"company","name":"Les Restos","locale":"fr","email":"contact@asso.example","tax_identification_number":"775671356"}""", true))
            .andRespond(withSuccess("""{"client":{"id":"cl-1","kind":"company","name":"Les Restos"}}""", MediaType.APPLICATION_JSON))

        val created = client.createClient("at-1", QontoClientDraft("Les Restos", "contact@asso.example", "775671356"))

        assertEquals("cl-1", created.id)
        assertEquals(200, created.response.httpStatus)
        server.verify()
    }

    @Test
    fun `create client - no e-mail nor SIREN, those keys are not sent, the locale still is`() {
        val (client, server) = client()
        server.expect(requestTo("$apiBase/v2/clients"))
            .andExpect(content().json("""{"kind":"company","name":"Les Restos","locale":"fr"}""", true))
            .andRespond(withSuccess("""{"client":{"id":"cl-2"}}""", MediaType.APPLICATION_JSON))

        assertEquals("cl-2", client.createClient("at-1", QontoClientDraft("Les Restos", null, null)).id)
    }

    @Test
    fun `create mandate - wrapped body without payment_info, signature e-mail off, 201 kept byte for byte`() {
        val (client, server) = client()
        server.expect(requestTo("$apiBase/v2/sepa/direct_debit_mandates"))
            .andExpect(method(HttpMethod.POST))
            .andExpect(header(HttpHeaders.AUTHORIZATION, "Bearer at-1"))
            .andExpect(content().json("""{"direct_debit_mandate":{"client_id":"cl-1","send_mandate_signature_email":false}}""", true))
            .andRespond(withStatus(HttpStatus.CREATED).contentType(MediaType.APPLICATION_JSON).body(mandateJson))

        val result = client.createMandate("at-1", "cl-1")

        assertEquals(201, result.response.httpStatus)
        assertEquals(mandateJson, result.response.body)
        with(result.mandate) {
            assertEquals("01a2408c-7797-7b66-bcdc-a1a18a59f251", id)
            assertEquals("01a2408c-766e-7eed-9b87-93805455224c", clientId)
            assertEquals("01M908RXWQY8Z6F7X5V9H5W0SC", uniqueMandateReference)
            assertEquals("pending_signature", status)
            assertEquals("https://pay-sandbox.staging.qonto.co/mandates/01a2408c-7797-7b66-bcdc-a1a18a59f251", signUrl)
            assertNull(iban)
            assertNull(signatureDate)
        }
        assertFalse(result.mandate.toString().contains("pay-sandbox.staging.qonto.co"))
    }

    /** Code, missing pointer and trace_id as logged on staging on 2026-12-17; the detail, not logged, is left out. */
    @Test
    fun `create mandate - client deleted at Qonto, 422 not_found with its trace id`() {
        val (client, server) = client()
        server.expect(requestTo("$apiBase/v2/sepa/direct_debit_mandates"))
            .andRespond(
                withStatus(HttpStatus.UNPROCESSABLE_ENTITY).contentType(MediaType.APPLICATION_JSON)
                    .body("""{"errors":[{"code":"not_found"}],"trace_id":"db40220f443af4fdfbbf9c4f180d9df5"}"""),
            )

        val ex = assertThrows(QontoRequestRefusedException::class.java) { client.createMandate("at-1", "cl-deleted") }

        assertEquals(422, ex.status)
        assertEquals("not_found", ex.errorCode)
        assertNull(ex.errorPointer)
        assertEquals("db40220f443af4fdfbbf9c4f180d9df5", ex.traceId)
    }

    @Test
    fun `get mandate - captured signed mandate, full IBAN and a signature date at midnight UTC`() {
        val (client, server) = client()
        server.expect(requestTo("$apiBase/v2/sepa/direct_debit_mandates/01a2408c-7797-7b66-bcdc-a1a18a59f251"))
            .andExpect(method(HttpMethod.GET))
            .andRespond(withSuccess(signedMandateJson, MediaType.APPLICATION_JSON))

        val result = client.getMandate("at-1", "01a2408c-7797-7b66-bcdc-a1a18a59f251")

        assertEquals(signedMandateJson, result.response.body)
        with(result.mandate) {
            assertEquals("approved", status)
            assertEquals("FR9230003000402432986236L29", iban)
            assertEquals("2026-12-04T00:00:00Z", signatureDate)
            assertNull(signUrl)
        }
        assertFalse(result.mandate.toString().contains("FR9230003000402432986236L29"))
    }

    @Test
    fun `get mandate - signed mandate read with IBAN and signature date, accents kept in UTF-8`() {
        val (client, server) = client()
        // "note" is not in Qonto's schema: added only to carry an accent through the UTF-8 decoding.
        val body = """{"direct_debit_mandate":{"id":"m-1","client_id":"cl-1","unique_mandate_reference":"RUM-1",""" +
            """"status":"approved","is_cancelable":true,"created_at":"2026-12-03T10:00:00Z",""" +
            """"mandate_signature_date":"2026-12-03T10:05:00Z","iban":"FR7630006000011234567890189","note":"Créé"}}"""
        server.expect(requestTo("$apiBase/v2/sepa/direct_debit_mandates/m-1"))
            .andExpect(method(HttpMethod.GET))
            .andRespond(withSuccess(body.toByteArray(Charsets.UTF_8), MediaType.APPLICATION_JSON))

        val result = client.getMandate("at-1", "m-1")

        assertEquals(body, result.response.body)
        assertEquals("approved", result.mandate.status)
        assertEquals("FR7630006000011234567890189", result.mandate.iban)
        assertEquals("2026-12-03T10:05:00Z", result.mandate.signatureDate)
        assertNull(result.mandate.signUrl)
    }

    @Test
    fun `list mandates - client filter, page and 100 per page, next page from meta`() {
        val (client, server) = client()
        val page1 = """{"direct_debit_mandates":[{"id":"m-1","status":"canceled"},{"id":"m-2","status":"pending_signature","sign_url":"https://pay.qonto.com/mandates/m-2"}],""" +
            """"meta":{"current_page":1,"next_page":2,"prev_page":null,"total_pages":2,"total_count":3,"per_page":100}}"""
        val page2 = """{"direct_debit_mandates":[{"id":"m-3","status":"approved"}],""" +
            """"meta":{"current_page":2,"next_page":null,"prev_page":1,"total_pages":2,"total_count":3,"per_page":100}}"""
        server.expect(requestTo("$apiBase/v2/sepa/direct_debit_mandates?client_id=cl-1&page=1&per_page=100"))
            .andRespond(withSuccess(page1, MediaType.APPLICATION_JSON))
        server.expect(requestTo("$apiBase/v2/sepa/direct_debit_mandates?client_id=cl-1&page=2&per_page=100"))
            .andRespond(withSuccess(page2, MediaType.APPLICATION_JSON))

        val first = client.listMandates("at-1", "cl-1", 1)
        val second = client.listMandates("at-1", "cl-1", 2)

        assertEquals(listOf("m-1", "m-2"), first.mandates.map { it.id })
        assertEquals(2, first.nextPage)
        assertEquals(page1, first.response.body)
        assertEquals(listOf("m-3"), second.mandates.map { it.id })
        assertNull(second.nextPage)
    }

    @Test
    fun `list mandates - sandbox last page with next_page 0 ends the list`() {
        val (client, server) = client()
        // Body captured from the Qonto sandbox on 2026-12-04 (client without mandates).
        val captured = """{"direct_debit_mandates":[],"meta":{"current_page":1,"next_page":0,"prev_page":1,"total_pages":0,"total_count":0,"per_page":100}}"""
        server.expect(requestTo("$apiBase/v2/sepa/direct_debit_mandates?client_id=cl-1&page=1&per_page=100"))
            .andRespond(withSuccess(captured, MediaType.APPLICATION_JSON))

        val page = client.listMandates("at-1", "cl-1", 1)

        assertTrue(page.mandates.isEmpty())
        assertNull(page.nextPage)
        assertEquals(captured, page.response.body)
        server.verify()
    }

    @Test
    fun `list mandates - next_page not after the current page ends the list`() {
        val (client, server) = client()
        val body = """{"direct_debit_mandates":[{"id":"m-3","status":"approved"}],""" +
            """"meta":{"current_page":2,"next_page":2,"prev_page":1,"total_pages":2,"total_count":3,"per_page":100}}"""
        server.expect(requestTo("$apiBase/v2/sepa/direct_debit_mandates?client_id=cl-1&page=2&per_page=100"))
            .andRespond(withSuccess(body, MediaType.APPLICATION_JSON))

        assertNull(client.listMandates("at-1", "cl-1", 2).nextPage)
    }

    @Test
    fun `cancel mandate - POST without body, 200 body returned as is`() {
        val (client, server) = client()
        server.expect(requestTo("$apiBase/v2/sepa/direct_debit_mandates/m-1/cancel"))
            .andExpect(method(HttpMethod.POST))
            .andExpect(header(HttpHeaders.AUTHORIZATION, "Bearer at-1"))
            .andRespond(withSuccess("{}", MediaType.APPLICATION_JSON))

        val response = client.cancelMandate("at-1", "m-1")

        assertEquals(200, response.httpStatus)
        assertEquals("{}", response.body)
    }

    @Test
    fun `cancel mandate - 422 mandate_not_cancelable refused with its code and raw body`() {
        val (client, server) = client()
        val error = """{"errors":[{"code":"mandate_not_cancelable","detail":"Mandate cannot be canceled"}]}"""
        server.expect(requestTo("$apiBase/v2/sepa/direct_debit_mandates/m-1/cancel"))
            .andRespond(withStatus(HttpStatus.UNPROCESSABLE_CONTENT).contentType(MediaType.APPLICATION_JSON).body(error))

        val ex = assertThrows(QontoRequestRefusedException::class.java) { client.cancelMandate("at-1", "m-1") }

        assertEquals(422, ex.status)
        assertEquals("mandate_not_cancelable", ex.errorCode)
        assertEquals(error, ex.responseBody)
        assertFalse(ex.message!!.contains("Mandate cannot be canceled"), "the body never goes into the message")
    }

    @Test
    fun `mandate call - 5xx keeps its body, unreadable 2xx keeps its body, 401 unauthorized`() {
        val (client, server) = client()
        server.expect(requestTo("$apiBase/v2/sepa/direct_debit_mandates"))
            .andRespond(withStatus(HttpStatus.SERVICE_UNAVAILABLE).body("down"))
        server.expect(requestTo("$apiBase/v2/sepa/direct_debit_mandates"))
            .andRespond(withStatus(HttpStatus.CREATED).contentType(MediaType.APPLICATION_JSON).body("""{"unexpected":true}"""))
        server.expect(requestTo("$apiBase/v2/sepa/direct_debit_mandates/m-1"))
            .andRespond(withStatus(HttpStatus.UNAUTHORIZED))

        val down = assertThrows(QontoUnavailableException::class.java) { client.createMandate("at-1", "cl-1") }
        val unreadable = assertThrows(QontoUnavailableException::class.java) { client.createMandate("at-1", "cl-1") }
        assertThrows(QontoUnauthorizedException::class.java) { client.getMandate("at-1", "m-1") }

        assertEquals(503, down.status)
        assertEquals("down", down.responseBody)
        assertEquals(201, unreadable.status)
        assertEquals("""{"unexpected":true}""", unreadable.responseBody)
    }

    // ── Billing (billing sprint F1) ──────────────────────────────────────────────────────────────────────────
    // Fixtures under src/test/resources/qonto/ CAPTURED in the Qonto sandbox on 2026-12-08 (acceptance
    // api/.http/QontoSandboxBillingExploration.http), then redacted: every key, the key order, the nulls and the absent
    // keys are the sandbox's; only values changed (IBAN = FakeQontoGateway.DEMO_SETTLEMENT_IBAN, e-mails @example.org,
    // organization, beneficiary and client names, SIREN, SIRET and addresses neutral, the invoice page link and the
    // pre-signed S3 link replaced by credential-free example.org / example-bucket links).
    // - invoice-created.json: 201 of POST /v2/client_invoices, no attachment_id key while the PDF is generated;
    //   invoice-paid.json: 200 of mark_as_paid; invoices-list.json: GET /v2/client_invoices, meta next_page null and
    //   previous_page (four unpaid invoices of one client for one period: Qonto does not refuse a duplicate).
    // - client.json: 200 of PATCH /v2/clients/{id} (e_invoicing_reachable false); attachment.json: GET /v2/attachments/{id}.
    // - subscription-created.json (one_off, 201), subscription-canceled.json (cancel: no schedule_next_collection_date),
    //   subscriptions-list.json, collections-pending.json (no status_reason key), collections-canceled.json
    //   (user_requested / undisclosed): lists with meta next_page 0 and prev_page.
    // - error-*.json: the sandbox's refusals, trace_id included (400 invalid with or without pointer, 404
    //   customer_not_found / not_found, 422 issue_date_in_future / subscription_not_cancelable).
    // The organization's postal code, city and address_line_2 are kept as captured (Qonto's sandbox defaults).
    // The captured subscription was created WITHOUT send_mandate_signature_email and the captured client PATCH WITHOUT
    // email; the later Q4 probe of the acceptance sent both keys, which Qonto accepted (201 and 200): the request bodies
    // asserted below hold them.
    // NOT captured: error-409-invoice-number.json (Qonto's documented 409 example, verbatim) and the single
    // GET /v2/sepa/direct_debit_collections/{id}, not called in the acceptance (its body below is the captured list item
    // in the documented `direct_debit_collection` wrapper).
    // The request bodies asserted below are, key for key, those of the sandbox acceptance file (cross-reference there).

    private fun fixture(name: String): String =
        requireNotNull(javaClass.getResource("/qonto/$name")) { "missing fixture $name" }.readText().trim()

    @Test
    fun `update client - bare body with only the fields set, billing_address object, reachability read`() {
        val (client, server) = client()
        server.expect(requestTo("$apiBase/v2/clients/cl-1"))
            .andExpect(method(HttpMethod.PATCH))
            .andExpect(header(HttpHeaders.AUTHORIZATION, "Bearer at-1"))
            .andExpect(header("X-Qonto-Staging-Token", "staging-123"))
            .andExpect(
                content().json(
                    """{"email":"contact@asso.example","currency":"EUR","billing_address":{"street_address":"1 rue de la Recette","city":"Antibes","zip_code":"06600","country_code":"FR"}}""",
                    true,
                ),
            )
            .andRespond(withSuccess(fixture("client.json"), MediaType.APPLICATION_JSON))
        val update = QontoClientUpdate(
            email = "contact@asso.example",
            currency = "EUR",
            billingAddress = QontoAddress("1 rue de la Recette", "Antibes", "06600", "FR"),
        )

        val info = client.updateClient("at-1", "cl-1", update)

        server.verify()
        assertEquals(QontoClientInfo("01a2408c-766e-7eed-9b87-93805455224c", false), info)
        assertEquals("QontoClientUpdate(fields=[email, currency, billing_address], clear=[])", update.toString())
    }

    @Test
    fun `update client - the e-invoicing address alone, as the second PATCH of billing sprint F2`() {
        val (client, server) = client()
        server.expect(requestTo("$apiBase/v2/clients/cl-1"))
            .andExpect(method(HttpMethod.PATCH))
            .andExpect(content().json("""{"e_invoicing_address":"404833048"}""", true))
            .andRespond(withSuccess(fixture("client.json"), MediaType.APPLICATION_JSON))

        client.updateClient("at-1", "cl-1", QontoClientUpdate(eInvoicingAddress = "404833048"))

        server.verify()
    }

    @Test
    fun `update client - the cleared e-invoicing address sent as JSON null (sandbox R3), never both set and cleared`() {
        val (client, server) = client()
        server.expect(requestTo("$apiBase/v2/clients/cl-1"))
            .andExpect(method(HttpMethod.PATCH))
            .andExpect(content().json("""{"currency":"EUR","e_invoicing_address":null}""", true))
            .andExpect(content().string(org.hamcrest.Matchers.containsString("\"e_invoicing_address\":null")))
            .andRespond(withSuccess(fixture("client.json"), MediaType.APPLICATION_JSON))
        val update = QontoClientUpdate(currency = "EUR", clear = setOf("e_invoicing_address"))

        client.updateClient("at-1", "cl-1", update)

        server.verify()
        assertEquals("QontoClientUpdate(fields=[currency], clear=[e_invoicing_address])", update.toString())
        // Clearing alone is an update; vat_number (never erased, J16), another field or a set field cannot be cleared.
        QontoClientUpdate(clear = setOf("e_invoicing_address"))
        assertThrows(IllegalArgumentException::class.java) { QontoClientUpdate(clear = setOf("vat_number")) }
        assertThrows(IllegalArgumentException::class.java) { QontoClientUpdate(clear = setOf("billing_address")) }
        assertThrows(IllegalArgumentException::class.java) {
            QontoClientUpdate(eInvoicingAddress = "404833048", clear = setOf("e_invoicing_address"))
        }
    }

    @Test
    fun `update client - every field, e-invoicing included, and an empty update is refused before any call`() {
        val (client, server) = client()
        server.expect(requestTo("$apiBase/v2/clients/cl-1"))
            .andExpect(
                content().json(
                    """{"name":"Les Restos","email":"c@asso.example","locale":"fr","currency":"EUR",""" +
                        """"billing_address":{"street_address":"1 rue A","city":"Nice","zip_code":"06000","country_code":"FR"},""" +
                        """"tax_identification_number":"775671356","vat_number":"FR32775671356","e_invoicing_address":"775671356"}""",
                    true,
                ),
            )
            .andRespond(withSuccess("""{"client":{"id":"cl-1"}}""", MediaType.APPLICATION_JSON))

        val info = client.updateClient(
            "at-1", "cl-1",
            QontoClientUpdate(
                name = "Les Restos", email = "c@asso.example", billingAddress = QontoAddress("1 rue A", "Nice", "06000", "FR"),
                taxIdentificationNumber = "775671356", vatNumber = "FR32775671356", eInvoicingAddress = "775671356",
                currency = "EUR", locale = "fr",
            ),
        )

        server.verify()
        assertNull(info.eInvoicingReachable, "absent e_invoicing_reachable reads as null")
        assertThrows(IllegalArgumentException::class.java) { QontoClientUpdate() }
    }

    @Test
    fun `get client - client wrapper read`() {
        val (client, server) = client()
        server.expect(requestTo("$apiBase/v2/clients/cl-1"))
            .andExpect(method(HttpMethod.GET))
            .andExpect(header(HttpHeaders.AUTHORIZATION, "Bearer at-1"))
            .andRespond(withSuccess(fixture("client.json"), MediaType.APPLICATION_JSON))

        assertEquals(QontoClientInfo("01a2408c-766e-7eed-9b87-93805455224c", false), client.getClient("at-1", "cl-1"))
    }

    @Test
    fun `bank accounts - read from the organization, IBAN never printed, settlement account picked by id or main`() {
        val (client, server) = client()
        repeat(4) {
            server.expect(requestTo("$apiBase/v2/organization"))
                .andExpect(header(HttpHeaders.AUTHORIZATION, "Bearer at-1"))
                .andRespond(withSuccess(organizationJson, MediaType.APPLICATION_JSON))
        }

        val accounts = client.getBankAccounts("at-1")

        val account = accounts.single()
        assertEquals("0190b5e4-8a10-7c3c-a1e2-1b0a2e3f4a5b", account.id)
        assertEquals("FR7630006000011234567890189", account.iban)
        assertEquals("TRZOFR21XXX", account.bic)
        assertEquals("EUR", account.currency)
        assertEquals("active", account.status)
        assertTrue(account.main)
        assertFalse(account.external)
        assertFalse(account.toString().contains("FR76"), "toString never prints the IBAN")
        assertFalse(account.toString().contains("TRZO"), "toString never prints the BIC")
        assertEquals(account.id, client.findSettlementAccount("at-1", "0190b5e4-8a10-7c3c-a1e2-1b0a2e3f4a5b")?.id)
        assertEquals(account.id, client.findSettlementAccount("at-1", " ")?.id, "blank id = the main account")
        assertNull(client.findSettlementAccount("at-1", "unknown-account"))
        server.verify()
    }

    @Test
    fun `settlement account - a closed, external or non-euro account is not usable`() {
        fun account(status: String = "active", external: Boolean = false, currency: String = "EUR") =
            QontoBankAccount("ba-1", "FR7616958000010000000000140", "QNTOFRP1XXX", currency, status, main = true, external = external)

        assertTrue(account().usableForSettlement)
        assertFalse(account(status = "closed").usableForSettlement)
        assertFalse(account(external = true).usableForSettlement)
        assertFalse(account(currency = "USD").usableForSettlement)
    }

    private val invoiceDraft = QontoInvoiceDraft(
        clientId = "cl-1",
        issueDate = LocalDate.parse("2027-01-01"),
        dueDate = LocalDate.parse("2027-01-15"),
        performanceStart = LocalDate.parse("2026-12-01"),
        performanceEnd = LocalDate.parse("2026-12-31"),
        iban = "FR7616958000010000000000140",
        items = listOf(
            QontoInvoiceItem(
                title = "Commission CommonLink 8 % HT",
                description = "Dons encaissés en novembre 2026 non inclus dans la facture n° F-2026-004 (base : 12,00 €)",
                quantity = BigDecimal.ONE,
                unitPrice = BigDecimal("0.96"),
                vatRate = BigDecimal("0.20"),
            ),
            QontoInvoiceItem(
                title = "Commission CommonLink 8 % HT",
                description = "8 % HT des dons encaissés du 01/12 au 31/12/2026 (base : 1 000,00 €)",
                quantity = BigDecimal.ONE,
                unitPrice = BigDecimal("80.00"),
                vatRate = BigDecimal("0.20"),
            ),
        ),
        header = "Prélèvement de 96,00 € le 15/01/2027",
        footer = "RUM 01M908RXWQY8Z6F7X5V9H5W0SC - ICS FR77ZZZ8B4614",
        termsAndConditions = "Conditions",
    )

    @Test
    fun `create invoice - bare body, unpaid, EUR, performance period, iban object, every item in order, services, no number`() {
        val (client, server) = client()
        server.expect(requestTo("$apiBase/v2/client_invoices"))
            .andExpect(method(HttpMethod.POST))
            .andExpect(header(HttpHeaders.AUTHORIZATION, "Bearer at-1"))
            .andExpect(header("X-Qonto-Staging-Token", "staging-123"))
            .andExpect(
                content().json(
                    """{"client_id":"cl-1","issue_date":"2027-01-01","due_date":"2027-01-15","status":"unpaid","currency":"EUR",""" +
                        """"performance_start_date":"2026-12-01","performance_end_date":"2026-12-31",""" +
                        """"payment_methods":{"iban":"FR7616958000010000000000140"},""" +
                        """"items":[{"title":"Commission CommonLink 8 % HT",""" +
                        """"description":"Dons encaissés en novembre 2026 non inclus dans la facture n° F-2026-004 (base : 12,00 €)",""" +
                        """"quantity":"1","unit_price":{"value":"0.96","currency":"EUR"},"vat_rate":"0.2"},""" +
                        """{"title":"Commission CommonLink 8 % HT","description":"8 % HT des dons encaissés du 01/12 au 31/12/2026 (base : 1 000,00 €)",""" +
                        """"quantity":"1","unit_price":{"value":"80.00","currency":"EUR"},"vat_rate":"0.2"}],""" +
                        """"settings":{"transaction_type":"services"},""" +
                        """"header":"Prélèvement de 96,00 € le 15/01/2027","footer":"RUM 01M908RXWQY8Z6F7X5V9H5W0SC - ICS FR77ZZZ8B4614",""" +
                        """"terms_and_conditions":"Conditions"}""",
                    true,
                ),
            )
            .andRespond(withStatus(HttpStatus.CREATED).contentType(MediaType.APPLICATION_JSON).body(fixture("invoice-created.json")))

        val invoice = client.createInvoice("at-1", invoiceDraft)

        server.verify()
        with(invoice) {
            assertEquals("01a254f0-d987-784f-8462-0b5c369f1936", id)
            assertEquals("F-2026-002", number)
            assertEquals("unpaid", status)
            assertEquals(BigDecimal("96.00"), totalAmount)
            assertEquals(BigDecimal("16.00"), vatAmount)
            assertEquals(LocalDate.parse("2026-12-01"), issueDate)
            assertEquals(LocalDate.parse("2026-12-15"), dueDate)
            assertEquals(LocalDate.parse("2026-11-01"), performanceStart)
            assertEquals(LocalDate.parse("2026-11-30"), performanceEnd)
            assertNull(paidAt)
            assertNull(attachmentId, "absent attachment_id = PDF not generated yet")
            assertEquals("01a2408c-766e-7eed-9b87-93805455224c", clientId)
            assertEquals(FakeQontoGateway.DEMO_SETTLEMENT_IBAN, paymentIban)
            assertEquals("QNTOFRP1XXX", paymentBic)
        }
        assertFalse(invoice.toString().contains("FR76"), "toString never prints the IBAN")
        assertFalse(invoiceDraft.toString().contains("FR76"), "the draft's toString never prints the IBAN")
        assertFalse(invoiceDraft.toString().contains("80.00"), "nor the amount")
    }

    @Test
    fun `create invoice - no header, footer nor terms, those keys are not sent, settings always sent`() {
        val (client, server) = client()
        val bare = QontoInvoiceDraft("cl-1", LocalDate.parse("2027-01-01"), LocalDate.parse("2027-01-15"), LocalDate.parse("2026-12-01"),
            LocalDate.parse("2026-12-31"), "FR7616958000010000000000140", listOf(QontoInvoiceItem("Commission CommonLink", "d", BigDecimal.ONE, BigDecimal("0.13"), BigDecimal("0.2"))))
        server.expect(requestTo("$apiBase/v2/client_invoices"))
            .andExpect(
                content().json(
                    """{"client_id":"cl-1","issue_date":"2027-01-01","due_date":"2027-01-15","status":"unpaid","currency":"EUR",""" +
                        """"performance_start_date":"2026-12-01","performance_end_date":"2026-12-31",""" +
                        """"payment_methods":{"iban":"FR7616958000010000000000140"},""" +
                        """"items":[{"title":"Commission CommonLink","description":"d","quantity":"1","unit_price":{"value":"0.13","currency":"EUR"},"vat_rate":"0.2"}],""" +
                        """"settings":{"transaction_type":"services"}}""",
                    true,
                ),
            )
            .andRespond(withStatus(HttpStatus.CREATED).contentType(MediaType.APPLICATION_JSON).body(fixture("invoice-created.json")))

        client.createInvoice("at-1", bare)

        server.verify()
    }

    @Test
    fun `invoice item and draft - Qonto limits checked at construction`() {
        assertThrows(IllegalArgumentException::class.java) { QontoInvoiceItem("x".repeat(41), "", BigDecimal.ONE, BigDecimal("1.00"), BigDecimal("0.2")) }
        assertThrows(IllegalArgumentException::class.java) { QontoInvoiceItem("t", "x".repeat(301), BigDecimal.ONE, BigDecimal("1.00"), BigDecimal("0.2")) }
        assertThrows(IllegalArgumentException::class.java) { QontoInvoiceItem("t", "", BigDecimal.ONE, BigDecimal("1.0"), BigDecimal("0.2")) }
        assertThrows(IllegalArgumentException::class.java) { QontoInvoiceItem("t", "", BigDecimal.ONE, BigDecimal("0.00"), BigDecimal("0.2")) }
        val item = QontoInvoiceItem("t", "x".repeat(300), BigDecimal.ONE, BigDecimal("1.00"), BigDecimal("0.2"))
        val day = LocalDate.parse("2027-01-01")
        assertThrows(IllegalArgumentException::class.java) {
            QontoInvoiceDraft("cl-1", day, day, day, day, "FR76", listOf(item), termsAndConditions = "x".repeat(526))
        }
        assertThrows(IllegalArgumentException::class.java) { QontoInvoiceDraft("cl-1", day, day, day, day.minusDays(1), "FR76", listOf(item)) }
        assertThrows(IllegalArgumentException::class.java) { QontoInvoiceDraft("cl-1", day, day, day, day, "FR76", emptyList()) }
    }

    @Test
    fun `get invoice - paid invoice with its attachment id and paid_at`() {
        val (client, server) = client()
        server.expect(requestTo("$apiBase/v2/client_invoices/01a254f0-d987-784f-8462-0b5c369f1936"))
            .andExpect(method(HttpMethod.GET))
            .andRespond(withSuccess(fixture("invoice-paid.json"), MediaType.APPLICATION_JSON))

        val invoice = client.getInvoice("at-1", "01a254f0-d987-784f-8462-0b5c369f1936")

        assertEquals("paid", invoice.status)
        assertEquals("2026-12-08T00:00:00Z", invoice.paidAt, "the paid_at date sent, at midnight UTC")
        assertEquals("01a254f0-e41e-7e39-816a-5854d180abad", invoice.attachmentId)
    }

    @Test
    fun `list invoices - created_at filter, page, 100 per page, newest first, brackets encoded, next page`() {
        val (client, server) = client()
        server.expect(requestTo("$apiBase/v2/client_invoices?filter%5Bcreated_at_from%5D=2026-12-01T09:59:30Z&page=1&per_page=100&sort_by=created_at:desc"))
            .andExpect(method(HttpMethod.GET))
            .andExpect(header(HttpHeaders.AUTHORIZATION, "Bearer at-1"))
            .andRespond(withSuccess(fixture("invoices-list.json"), MediaType.APPLICATION_JSON))
        server.expect(requestTo("$apiBase/v2/client_invoices?filter%5Bcreated_at_from%5D=2026-12-01T09:59:30Z&page=2&per_page=100&sort_by=created_at:desc"))
            .andRespond(
                withSuccess(
                    """{"client_invoices":[],"meta":{"total_count":150,"current_page":2,"next_page":3,"previous_page":1,"total_pages":3,"per_page":100}}""",
                    MediaType.APPLICATION_JSON,
                ),
            )

        val captured = client.listInvoices("at-1", Instant.parse("2026-12-01T09:59:30.123456Z"), 1)
        val middle = client.listInvoices("at-1", Instant.parse("2026-12-01T09:59:30.123456Z"), 2)

        server.verify()
        assertEquals(listOf("F-2026-005", "F-2026-004", "F-2026-003", "F-2026-002"), captured.invoices.map { it.number })
        assertNull(captured.nextPage, "next_page null on the last page, as captured")
        assertTrue(middle.invoices.isEmpty())
        assertEquals(3, middle.nextPage)
    }

    @Test
    fun `find invoices for a period - the captured duplicates of one client and one month are all found`() {
        val (client, server) = client()
        server.expect(requestTo("$apiBase/v2/client_invoices?filter%5Bcreated_at_from%5D=2026-12-01T00:00:00Z&page=1&per_page=100&sort_by=created_at:desc"))
            .andRespond(withSuccess(fixture("invoices-list.json"), MediaType.APPLICATION_JSON))

        val found = client.findInvoicesForPeriod(
            "at-1", "01a2408c-766e-7eed-9b87-93805455224c", LocalDate.parse("2026-11-01"), LocalDate.parse("2026-11-30"), Instant.parse("2026-12-01T00:00:00Z"),
        )

        server.verify()
        assertEquals(4, found.size, "Qonto accepted four invoices for the same client and period")
        assertTrue(found.all { it.status == "unpaid" && it.attachmentId != null })
    }

    @Test
    fun `mark as paid - paid_at date body, the invoice read back`() {
        val (client, server) = client()
        server.expect(requestTo("$apiBase/v2/client_invoices/inv-1/mark_as_paid"))
            .andExpect(method(HttpMethod.POST))
            .andExpect(header(HttpHeaders.AUTHORIZATION, "Bearer at-1"))
            .andExpect(content().json("""{"paid_at":"2027-01-20"}""", true))
            .andRespond(withSuccess(fixture("invoice-paid.json"), MediaType.APPLICATION_JSON))

        assertEquals("paid", client.markInvoiceAsPaid("at-1", "inv-1", LocalDate.parse("2027-01-20")).status)
        server.verify()
    }

    @Test
    fun `create invoice - documented 409 and 412 are refusals with code and pointer, 503 is an uncertain outcome`() {
        val (client, server) = client()
        server.expect(requestTo("$apiBase/v2/client_invoices"))
            .andRespond(withStatus(HttpStatus.CONFLICT).contentType(MediaType.APPLICATION_JSON).body(fixture("error-409-invoice-number.json")))
        server.expect(requestTo("$apiBase/v2/client_invoices"))
            .andRespond(
                withStatus(HttpStatus.PRECONDITION_FAILED).contentType(MediaType.APPLICATION_JSON)
                    .body("""{"errors":[{"status":"412","code":"invalid_kyc_status"}]}"""),
            )
        server.expect(requestTo("$apiBase/v2/client_invoices"))
            .andRespond(
                withStatus(HttpStatus.SERVICE_UNAVAILABLE).contentType(MediaType.APPLICATION_JSON)
                    .header("X-Tyk-Trace-Id", "trace-1").body("""{"errors":[{"status":"503","code":"sdd_unavailable"}]}"""),
            )

        val conflict = assertThrows(QontoRequestRefusedException::class.java) { client.createInvoice("at-1", invoiceDraft) }
        val kyc = assertThrows(QontoRequestRefusedException::class.java) { client.createInvoice("at-1", invoiceDraft) }
        val down = assertThrows(QontoUnavailableException::class.java) { client.createInvoice("at-1", invoiceDraft) }

        assertEquals(409, conflict.status)
        assertEquals(QontoApiErrors.INVOICE_NUMBER_ALREADY_EXISTS, conflict.errorCode)
        assertEquals("/data/attributes/number", conflict.errorPointer)
        assertEquals(412, kyc.status)
        assertEquals(QontoApiErrors.INVALID_KYC_STATUS, kyc.errorCode)
        assertNull(kyc.errorPointer)
        assertEquals(503, down.status)
    }

    @Test
    fun `create invoice - captured 404 customer_not_found and 422 issue_date_in_future are refusals`() {
        val (client, server) = client()
        server.expect(requestTo("$apiBase/v2/client_invoices"))
            .andRespond(withStatus(HttpStatus.NOT_FOUND).contentType(MediaType.APPLICATION_JSON).body(fixture("error-404-customer-not-found.json")))
        server.expect(requestTo("$apiBase/v2/client_invoices"))
            .andRespond(
                withStatus(HttpStatus.UNPROCESSABLE_CONTENT).contentType(MediaType.APPLICATION_JSON).body(fixture("error-422-issue-date-in-future.json")),
            )

        val unknown = assertThrows(QontoRequestRefusedException::class.java) { client.createInvoice("at-1", invoiceDraft) }
        val future = assertThrows(QontoRequestRefusedException::class.java) { client.createInvoice("at-1", invoiceDraft) }

        server.verify()
        assertEquals(404, unknown.status)
        assertEquals(QontoApiErrors.CUSTOMER_NOT_FOUND, unknown.errorCode)
        assertEquals(422, future.status)
        assertEquals(QontoApiErrors.ISSUE_DATE_IN_FUTURE, future.errorCode)
        assertNull(future.errorPointer)
    }

    @Test
    fun `invoice answer with an amount of three decimals - unreadable, never rounded silently`() {
        val (client, server) = client()
        server.expect(requestTo("$apiBase/v2/client_invoices/inv-1"))
            .andRespond(withSuccess("""{"client_invoice":{"id":"inv-1","total_amount":{"value":"96.001","currency":"EUR"}}}""", MediaType.APPLICATION_JSON))

        val ex = assertThrows(QontoUnavailableException::class.java) { client.getInvoice("at-1", "inv-1") }
        assertNull(ex.responseBody, "a billing answer is never kept, not even in the exception")
    }

    @Test
    fun `bank accounts - unreadable organization answer not kept in the exception (it lists every IBAN)`() {
        val (client, server) = client()
        val body = """{"organization":{"bank_accounts":[{"iban":"FR7630006000011234567890189","main":true}]}}"""
        server.expect(requestTo("$apiBase/v2/organization")).andRespond(withSuccess(body, MediaType.APPLICATION_JSON))
        server.expect(requestTo("$apiBase/v2/organization")).andRespond(withSuccess("not json", MediaType.APPLICATION_JSON))

        val noId = assertThrows(QontoUnavailableException::class.java) { client.getBankAccounts("at-1") }
        val notJson = assertThrows(QontoUnavailableException::class.java) { client.getBankAccounts("at-1") }

        assertEquals(200, noId.status)
        assertNull(noId.responseBody)
        assertNull(notJson.responseBody)
        assertFalse(noId.message!!.contains("FR76"))
    }

    /**
     * `send_by_einvoice` (billing sprint F4): the path and status codes of Qonto's documentation (« Send a client
     * invoice via e-invoice », read 2026-12-09). The sandbox does not offer e-invoicing: its 403 was captured on
     * 2026-12-09 (`error-403-send-by-einvoice.json`); the 204 follows the documentation.
     */
    @Test
    fun `send by e-invoice - POST without body to the invoice's path, 204 without body accepted`() {
        val (client, server) = client()
        server.expect(requestTo("$apiBase/v2/client_invoices/inv-1/send_by_einvoice"))
            .andExpect(method(HttpMethod.POST))
            .andExpect(header(HttpHeaders.AUTHORIZATION, "Bearer at-1"))
            .andExpect(header("X-Qonto-Staging-Token", "staging-123"))
            .andExpect(content().string(""))
            .andRespond(withStatus(HttpStatus.NO_CONTENT))

        client.sendInvoiceByEInvoice("at-1", "inv-1")

        server.verify()
    }

    @Test
    fun `send by e-invoice - captured sandbox 403 refused with its code, 5xx unavailable (calling again is safe)`() {
        val (client, server) = client()
        server.expect(requestTo("$apiBase/v2/client_invoices/inv-1/send_by_einvoice"))
            .andRespond(
                withStatus(HttpStatus.FORBIDDEN).contentType(MediaType.APPLICATION_JSON).body(fixture("error-403-send-by-einvoice.json")),
            )
        server.expect(requestTo("$apiBase/v2/client_invoices/inv-1/send_by_einvoice"))
            .andRespond(withStatus(HttpStatus.BAD_GATEWAY))

        val refused = assertThrows(QontoRequestRefusedException::class.java) { client.sendInvoiceByEInvoice("at-1", "inv-1") }
        val down = assertThrows(QontoUnavailableException::class.java) { client.sendInvoiceByEInvoice("at-1", "inv-1") }

        server.verify()
        assertEquals(403, refused.status)
        assertEquals(QontoApiErrors.INSUFFICIENT_PERMISSIONS, refused.errorCode)
        assertNull(refused.errorPointer)
        assertEquals(502, down.status)
    }

    /**
     * The two-line invoice of the F4 sandbox acceptance (2026-12-09, redacted): Qonto rounded the VAT on each line
     * (0,02 + 0,02) and added them, total 0,20; no `attachment_id` yet; `settings` is not echoed (the nature shows as
     * `organization.transaction_type` and « Type de transaction : Services » on the PDF).
     */
    @Test
    fun `create invoice - captured two-line answer, totals as the sum of the rounded lines`() {
        val (client, server) = client()
        server.expect(requestTo("$apiBase/v2/client_invoices"))
            .andRespond(withStatus(HttpStatus.CREATED).contentType(MediaType.APPLICATION_JSON).body(fixture("invoice-created-two-lines.json")))

        val invoice = client.createInvoice("at-1", invoiceDraft)

        server.verify()
        assertEquals("F-2026-010", invoice.number)
        assertEquals("unpaid", invoice.status)
        assertEquals(BigDecimal("0.04"), invoice.vatAmount)
        assertEquals(BigDecimal("0.20"), invoice.totalAmount)
        assertEquals(LocalDate.parse("2027-01-15"), invoice.dueDate)
        assertEquals(LocalDate.parse("2026-11-01"), invoice.performanceStart)
        assertEquals(LocalDate.parse("2026-11-30"), invoice.performanceEnd)
        assertNull(invoice.attachmentId)
    }

    @Test
    fun `invoice item - toString prints the title only`() {
        val item = QontoInvoiceItem("Commission CommonLink", "base : 1 000,00 €", BigDecimal.ONE, BigDecimal("80.00"), BigDecimal("0.2"))

        assertEquals("QontoInvoiceItem(title=Commission CommonLink)", item.toString())
    }

    @Test
    fun `list subscriptions - a status Qonto cannot filter on, or no status, refused before any call`() {
        val (client, server) = client()

        assertThrows(IllegalArgumentException::class.java) { client.listDirectDebitSubscriptions("at-1", listOf("scheduled", "completed"), 1) }
        assertThrows(IllegalArgumentException::class.java) { client.listDirectDebitSubscriptions("at-1", emptyList(), 1) }
        server.verify()
    }

    @Test
    fun `get attachment - captured PDF attachment read, the link never printed`() {
        val (client, server) = client()
        server.expect(requestTo("$apiBase/v2/attachments/01a254f0-e41e-7e39-816a-5854d180abad"))
            .andExpect(method(HttpMethod.GET))
            .andExpect(header(HttpHeaders.AUTHORIZATION, "Bearer at-1"))
            .andRespond(withSuccess(fixture("attachment.json"), MediaType.APPLICATION_JSON))

        val attachment = client.getAttachment("at-1", "01a254f0-e41e-7e39-816a-5854d180abad")

        assertEquals("01a254f0-e41e-7e39-816a-5854d180abad", attachment.id)
        assertEquals("2612-F-2026-002-demo-organization.pdf", attachment.fileName)
        assertEquals("application/pdf", attachment.contentType)
        assertEquals("https://example-bucket.s3.eu-west-3.amazonaws.com/attachments/2612-F-2026-002-demo-organization.pdf", attachment.url)
        assertFalse(attachment.toString().contains("example-bucket"), "toString never prints the pre-signed link")
    }

    private val pdfBytes = "%PDF-1.7\n%demo\n".toByteArray(Charsets.US_ASCII)

    private val pdfAttachment = QontoAttachment("att-1", "INV001.pdf", "application/pdf", "https://my-s3.url.qonto.bucket.com/123456789?X-Amz-Signature=abc")

    @Test
    fun `download - no Authorization nor staging header, storage content type not trusted, PDF bytes returned`() {
        val (client, _, download) = clientWithDownload()
        download.expect(requestTo("https://my-s3.url.qonto.bucket.com/123456789?X-Amz-Signature=abc"))
            .andExpect(method(HttpMethod.GET))
            .andExpect(headerDoesNotExist(HttpHeaders.AUTHORIZATION))
            .andExpect(headerDoesNotExist("X-Qonto-Staging-Token"))
            .andRespond(withSuccess(pdfBytes, MediaType.APPLICATION_OCTET_STREAM))

        val bytes = client.downloadAttachment(pdfAttachment)

        download.verify()
        assertTrue(bytes.contentEquals(pdfBytes))
    }

    @Test
    fun `download - refused without any call for an http link, a missing link or a non PDF content type`() {
        val (client, _, download) = clientWithDownload()

        assertThrows(QontoUnavailableException::class.java) {
            client.downloadAttachment(QontoAttachment("att-1", "f.pdf", "application/pdf", "http://my-s3.url.qonto.bucket.com/1"))
        }
        assertThrows(QontoUnavailableException::class.java) { client.downloadAttachment(QontoAttachment("att-1", "f.pdf", "application/pdf", null)) }
        assertThrows(QontoUnavailableException::class.java) {
            client.downloadAttachment(QontoAttachment("att-1", "Foobar", "image/png", "https://my-s3.url.qonto.bucket.com/123456789"))
        }
        download.verify()
    }

    @Test
    fun `download - a body that is not a PDF, a body over 10 MB, an expired link`() {
        val (client, _, download) = clientWithDownload()
        val url = "https://my-s3.url.qonto.bucket.com/123456789?X-Amz-Signature=abc"
        download.expect(requestTo(url)).andRespond(withSuccess("<html>expired</html>", MediaType.TEXT_HTML))
        download.expect(requestTo(url)).andRespond(withSuccess(pdfBytes + ByteArray(QontoClient.MAX_ATTACHMENT_BYTES), MediaType.APPLICATION_PDF))
        download.expect(requestTo(url)).andRespond(withStatus(HttpStatus.FORBIDDEN))

        assertThrows(QontoUnavailableException::class.java) { client.downloadAttachment(pdfAttachment) }
        assertThrows(QontoUnavailableException::class.java) { client.downloadAttachment(pdfAttachment) }
        val expired = assertThrows(QontoRequestRefusedException::class.java) { client.downloadAttachment(pdfAttachment) }
        assertEquals(403, expired.status)
        download.verify()
    }

    private val debitDraft = QontoDirectDebitDraft(
        clientId = "cl-1",
        mandateId = "m-1",
        bankAccountId = "ba-1",
        collectionDate = LocalDate.parse("2027-01-15"),
        amount = BigDecimal("96.00"),
        reference = "F-2027-0001",
    )

    @Test
    fun `create subscription - wrapped one_off body, notify_client false, signature e-mail off, amount as a string`() {
        val (client, server) = client()
        server.expect(requestTo("$apiBase/v2/sepa/direct_debit_subscriptions"))
            .andExpect(method(HttpMethod.POST))
            .andExpect(header(HttpHeaders.AUTHORIZATION, "Bearer at-1"))
            .andExpect(header("X-Qonto-Staging-Token", "staging-123"))
            .andExpect(
                content().json(
                    """{"direct_debit_subscription":{"client_id":"cl-1","direct_debit_mandate_id":"m-1","bank_account_id":"ba-1",""" +
                        """"initial_collection_date":"2027-01-15","amount":{"value":"96.00","currency":"EUR"},"reference":"F-2027-0001",""" +
                        """"notify_client":false,"schedule_type":"one_off","send_mandate_signature_email":false}}""",
                    true,
                ),
            )
            .andRespond(withStatus(HttpStatus.CREATED).contentType(MediaType.APPLICATION_JSON).body(fixture("subscription-created.json")))

        val subscription = client.createDirectDebitSubscription("at-1", debitDraft)

        server.verify()
        with(subscription) {
            assertEquals("01a254f1-ce0d-746c-b7b3-bb534a639b38", id)
            assertEquals("01a2408c-7797-7b66-bcdc-a1a18a59f251", mandateId)
            assertEquals("00000000-0000-4000-8000-0000000ba000", bankAccountId)
            assertEquals(LocalDate.parse("2027-01-15"), initialCollectionDate)
            assertEquals(BigDecimal("96.00"), amount)
            assertEquals("F-2026-002", reference)
            assertEquals("scheduled", status)
            assertEquals(LocalDate.parse("2027-01-15"), nextCollectionDate)
            assertEquals("2026-12-08T09:17:42Z", createdAt)
        }
        assertEquals("QontoDirectDebitSubscription(id=01a254f1-ce0d-746c-b7b3-bb534a639b38, status=scheduled)", subscription.toString())
        assertFalse(debitDraft.toString().contains("96"), "the draft's toString prints no amount")
        assertFalse(debitDraft.toString().contains("F-2027"), "nor the reference")
    }

    @Test
    fun `direct debit draft - reference required, positive amount at scale 2`() {
        val day = LocalDate.parse("2027-01-15")
        assertThrows(IllegalArgumentException::class.java) { QontoDirectDebitDraft("cl-1", "m-1", "ba-1", day, BigDecimal("96.00"), " ") }
        assertThrows(IllegalArgumentException::class.java) { QontoDirectDebitDraft("cl-1", "m-1", "ba-1", day, BigDecimal("96"), "F-1") }
        assertThrows(IllegalArgumentException::class.java) { QontoDirectDebitDraft("cl-1", "m-1", "ba-1", day, BigDecimal("0.00"), "F-1") }
    }

    @Test
    fun `create subscription - captured 400 invalid, mandate status without pointer, too long reference with its pointer`() {
        val (client, server) = client()
        server.expect(requestTo("$apiBase/v2/sepa/direct_debit_subscriptions"))
            .andRespond(withStatus(HttpStatus.BAD_REQUEST).contentType(MediaType.APPLICATION_JSON).body(fixture("error-400-mandate-status-not-allowed.json")))
        server.expect(requestTo("$apiBase/v2/sepa/direct_debit_subscriptions"))
            .andRespond(withStatus(HttpStatus.BAD_REQUEST).contentType(MediaType.APPLICATION_JSON).body(fixture("error-400-reference-too-long.json")))

        val mandate = assertThrows(QontoRequestRefusedException::class.java) { client.createDirectDebitSubscription("at-1", debitDraft) }
        val reference = assertThrows(QontoRequestRefusedException::class.java) { client.createDirectDebitSubscription("at-1", debitDraft) }

        server.verify()
        assertEquals(400, mandate.status, "a canceled mandate is a refusal: nothing created, no uncertain outcome")
        assertEquals(QontoApiErrors.INVALID, mandate.errorCode)
        assertNull(mandate.errorPointer)
        assertTrue(mandate.responseBody!!.contains("mandate status not allowed"))
        assertEquals(400, reference.status)
        assertEquals(QontoApiErrors.INVALID, reference.errorCode)
        assertEquals("/direct_debit_subscription/reference", reference.errorPointer)
    }

    @Test
    fun `list subscriptions - status parameter repeated once per status, brackets encoded, next page`() {
        val (client, server) = client()
        server.expect(
            requestTo(
                "$apiBase/v2/sepa/direct_debit_subscriptions?status%5B%5D=pending_mandate_signature&status%5B%5D=scheduled" +
                    "&status%5B%5D=in_progress&page=1&per_page=100",
            ),
        )
            .andExpect(method(HttpMethod.GET))
            .andExpect(header(HttpHeaders.AUTHORIZATION, "Bearer at-1"))
            .andRespond(withSuccess(fixture("subscriptions-list.json"), MediaType.APPLICATION_JSON))

        val page = client.listDirectDebitSubscriptions("at-1", QontoDirectDebitSubscription.LISTABLE_STATUSES, 1)

        server.verify()
        assertEquals(9, page.subscriptions.size)
        assertTrue(page.subscriptions.any { it.id == "01a254f1-ce0d-746c-b7b3-bb534a639b38" && it.reference == "F-2026-002" })
        assertTrue(page.subscriptions.all { it.status == "scheduled" })
        assertNull(page.nextPage, "next_page 0 (with prev_page 1) ends the list, as captured")
    }

    @Test
    fun `get and cancel subscription - POST without body, canceled read back, a second cancel is refused 422`() {
        val (client, server) = client()
        server.expect(requestTo("$apiBase/v2/sepa/direct_debit_subscriptions/sub-1"))
            .andExpect(method(HttpMethod.GET))
            .andRespond(withSuccess(fixture("subscription-created.json"), MediaType.APPLICATION_JSON))
        server.expect(requestTo("$apiBase/v2/sepa/direct_debit_subscriptions/sub-1/cancel"))
            .andExpect(method(HttpMethod.POST))
            .andExpect(header(HttpHeaders.AUTHORIZATION, "Bearer at-1"))
            .andRespond(withSuccess(fixture("subscription-canceled.json"), MediaType.APPLICATION_JSON))
        server.expect(requestTo("$apiBase/v2/sepa/direct_debit_subscriptions/sub-1/cancel"))
            .andRespond(
                withStatus(HttpStatus.UNPROCESSABLE_CONTENT).contentType(MediaType.APPLICATION_JSON)
                    .body(fixture("error-422-subscription-not-cancelable.json")),
            )
        server.expect(requestTo("$apiBase/v2/sepa/direct_debit_subscriptions/unknown"))
            .andRespond(withStatus(HttpStatus.NOT_FOUND).contentType(MediaType.APPLICATION_JSON).body(fixture("error-404-subscription-not-found.json")))

        assertEquals("scheduled", client.getDirectDebitSubscription("at-1", "sub-1").status)
        val canceled = client.cancelDirectDebitSubscription("at-1", "sub-1")
        val again = assertThrows(QontoRequestRefusedException::class.java) { client.cancelDirectDebitSubscription("at-1", "sub-1") }
        val unknown = assertThrows(QontoRequestRefusedException::class.java) { client.getDirectDebitSubscription("at-1", "unknown") }

        server.verify()
        assertEquals("canceled", canceled.status)
        assertNull(canceled.nextCollectionDate, "no schedule_next_collection_date once canceled, as captured")
        assertEquals(422, again.status)
        assertEquals(QontoApiErrors.SUBSCRIPTION_NOT_CANCELABLE, again.errorCode)
        assertEquals(404, unknown.status)
        assertEquals(QontoApiErrors.NOT_FOUND, unknown.errorCode)
    }

    @Test
    fun `collections - one read with its reason group, the list filtered by subscription`() {
        val (client, server) = client()
        val canceledItem = fixture("collections-canceled.json")
            .substringAfter(""""direct_debit_collections":[""").substringBefore("""],"meta"""")
        server.expect(requestTo("$apiBase/v2/sepa/direct_debit_collections/01a254f1-ce68-713f-9217-cec6a1d34cdf"))
            .andExpect(method(HttpMethod.GET))
            .andRespond(withSuccess("""{"direct_debit_collection":$canceledItem}""", MediaType.APPLICATION_JSON))
        server.expect(requestTo("$apiBase/v2/sepa/direct_debit_collections?direct_debit_subscription_id=01a254f1-ce0d-746c-b7b3-bb534a639b38&page=1&per_page=100"))
            .andExpect(header(HttpHeaders.AUTHORIZATION, "Bearer at-1"))
            .andRespond(withSuccess(fixture("collections-pending.json"), MediaType.APPLICATION_JSON))

        val collection = client.getDirectDebitCollection("at-1", "01a254f1-ce68-713f-9217-cec6a1d34cdf")
        val page = client.listDirectDebitCollections("at-1", "01a254f1-ce0d-746c-b7b3-bb534a639b38", 1)

        server.verify()
        with(collection) {
            assertEquals("01a254f1-ce0d-746c-b7b3-bb534a639b38", subscriptionId)
            assertEquals(BigDecimal("96.00"), amount)
            assertEquals(LocalDate.parse("2027-01-15"), collectionDate)
            assertEquals("F-2026-002", reference)
            assertEquals("canceled", status)
            assertEquals("user_requested", statusReason)
            assertNull(statusReasonCode)
            assertEquals("undisclosed", statusReasonGroup)
            assertEquals("01M908RXWQY8Z6F7X5V9H5W0SC", uniqueMandateReference)
        }
        assertEquals(
            "QontoDirectDebitCollection(id=01a254f1-ce68-713f-9217-cec6a1d34cdf, status=canceled, statusReasonGroup=undisclosed)",
            collection.toString(),
        )
        val pending = page.collections.single()
        assertEquals("01a254f1-ce68-713f-9217-cec6a1d34cdf", pending.id)
        assertEquals("pending", pending.status)
        assertNull(pending.statusReason, "no status_reason key while pending, as captured")
        assertNull(pending.statusReasonGroup)
        assertNull(page.nextPage, "next_page 0 (with prev_page 1) ends the list, as captured")
    }
}
