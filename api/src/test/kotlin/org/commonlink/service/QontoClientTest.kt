package org.commonlink.service

import com.fasterxml.jackson.databind.ObjectMapper
import org.commonlink.config.QontoProperties
import org.commonlink.config.QontoRestClientConfig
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
        val restClient = QontoRestClientConfig.withQontoHeaders(builder, props).build()
        return QontoClient(props, restClient, ObjectMapper().findAndRegisterModules()) to server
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
}
