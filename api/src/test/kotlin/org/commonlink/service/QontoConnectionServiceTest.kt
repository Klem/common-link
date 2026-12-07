package org.commonlink.service

import io.mockk.every
import io.mockk.just
import io.mockk.mockk
import io.mockk.runs
import io.mockk.slot
import io.mockk.verify
import io.mockk.verifyOrder
import org.commonlink.config.QontoProperties
import org.commonlink.dto.QontoConnectionStatus
import org.commonlink.dto.QontoWebhookStatus
import org.commonlink.entity.QontoConnection
import org.commonlink.entity.QontoConnectionState
import org.commonlink.exception.QontoNotConfiguredException
import org.commonlink.exception.QontoOAuthStateInvalidException
import org.commonlink.exception.QontoUnavailableException
import org.commonlink.exception.QontoWrongOrganizationException
import org.commonlink.repository.QontoConnectionRepository
import org.commonlink.repository.UserRepository
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.springframework.web.util.UriComponentsBuilder
import java.time.Instant
import java.util.UUID

/** Pure unit tests of [QontoConnectionService]: authorization URL, callback, webhook subscription, state. */
class QontoConnectionServiceTest {

    private val webhookUrl = "https://api.example.org/api/public/webhooks/qonto/events"
    private val gateway = mockk<QontoGateway>()
    private val tokenManager = mockk<QontoTokenManager>()
    private val stateStore = mockk<QontoOAuthStateStore>()
    private val webhookStore = mockk<QontoWebhookSubscriptionStore>(relaxed = true)
    private val repo = mockk<QontoConnectionRepository>()
    private val users = mockk<UserRepository>()
    private val curator = UUID.randomUUID()

    private val expectedOrganization = "cb47875a-9b12-416e-aa9a-265b9dfaeee7"
    private val commonLinkOrganization = QontoOrganization(expectedOrganization, "CommonLink SAS")

    private fun props(
        mock: Boolean = false,
        webhookUrl: String = this.webhookUrl,
        clientId: String = "client-abc",
        expectedOrganizationId: String = expectedOrganization,
    ) =
        QontoProperties(
            authorizeUrl = "https://oauth-sandbox.staging.qonto.co/oauth2/auth",
            clientId = clientId,
            clientSecret = "secret",
            redirectUri = "https://api.example.org/api/public/webhooks/qonto",
            webhookUrl = webhookUrl,
            mock = mock,
            expectedOrganizationId = expectedOrganizationId,
        )

    private fun service(props: QontoProperties = props()) =
        QontoConnectionService(props, gateway, tokenManager, stateStore, webhookStore, repo, users)

    private fun stored(subscriptionId: String? = "sub-1", secret: String? = "stored-secret", callback: String? = webhookUrl) =
        QontoConnection(
            grantedScopes = QontoProperties.DEFAULT_SCOPES,
            connectedAt = Instant.parse("2026-12-03T10:00:00Z"),
            webhookSubscriptionId = subscriptionId,
            webhookSecret = secret,
            webhookCallbackUrl = callback,
        )

    @Test
    fun `authorization URL - Qonto's page with client id, exact redirect URI, code, the 10 scopes and the state`() {
        every { stateStore.issue(curator) } returns "state-1"

        val url = UriComponentsBuilder.fromUriString(service().authorizationUrl(curator)).build()
        val params = url.queryParams

        assertEquals("oauth-sandbox.staging.qonto.co", url.host)
        assertEquals("/oauth2/auth", url.path)
        assertEquals("client-abc", params.getFirst("client_id"))
        assertEquals("https://api.example.org/api/public/webhooks/qonto", decode(params.getFirst("redirect_uri")))
        assertEquals("code", params.getFirst("response_type"))
        assertEquals(QontoProperties.DEFAULT_SCOPES, decode(params.getFirst("scope")))
        assertEquals("state-1", params.getFirst("state"))
    }

    @Test
    fun `authorization URL in demo mode - our own callback with a demo code, no client id needed`() {
        every { stateStore.issue(curator) } returns "state-1"

        val url = UriComponentsBuilder.fromUriString(service(props(mock = true, clientId = "")).authorizationUrl(curator)).build()

        assertEquals("/api/public/webhooks/qonto", url.path)
        assertTrue(url.queryParams.getFirst("code")!!.startsWith(FakeQontoGateway.MOCK_CODE_PREFIX))
        assertEquals("state-1", url.queryParams.getFirst("state"))
    }

    @Test
    fun `authorization URL - refused when the application is not configured, no state issued`() {
        assertThrows(QontoNotConfiguredException::class.java) { service(props(clientId = "")).authorizationUrl(curator) }
        verify(exactly = 0) { stateStore.issue(any()) }
    }

    @Test
    fun `callback - an invalid state stops everything before any call to Qonto`() {
        every { stateStore.consume("bad") } throws QontoOAuthStateInvalidException("Unknown Qonto OAuth state")

        assertThrows(QontoOAuthStateInvalidException::class.java) { service().handleCallback("code", "bad") }
        verify(exactly = 0) { gateway.exchangeCode(any()) }
    }

    @Test
    fun `callback - exchanges the code, checks the organization, stores the tokens and the organization, then subscribes`() {
        val tokens = QontoTokens("at", "rt", 3600, QontoProperties.DEFAULT_SCOPES)
        every { stateStore.consume("state-1") } returns curator
        every { gateway.exchangeCode("code-1") } returns tokens
        // Upper case: a UUID compares case aside.
        val organization = QontoOrganization(expectedOrganization.uppercase(), "CommonLink SAS")
        every { gateway.getOrganization("at") } returns organization
        every { tokenManager.storeNewConnection(tokens, organization, curator) } returns tokens.scope
        every { tokenManager.getValidAccessToken() } returns "at"
        every { gateway.listWebhookSubscriptions("at") } returns emptyList()
        every { repo.findSingle() } returns stored(subscriptionId = null, secret = null, callback = null)
        every { gateway.createWebhookSubscription("at", webhookUrl, QontoConnectionService.WEBHOOK_TYPES, any()) } returns "sub-new"

        val outcome = service().handleCallback("code-1", "state-1")

        assertEquals(QontoWebhookSubscriptionOutcome.SUBSCRIBED, outcome)
        verifyOrder {
            gateway.exchangeCode("code-1")
            gateway.getOrganization("at")
            tokenManager.storeNewConnection(tokens, organization, curator)
        }
        verify { webhookStore.storeSubscriptionId("sub-new") }
    }

    @Test
    fun `callback - another Qonto organization is refused, nothing stored, connection and subscription untouched`() {
        val tokens = QontoTokens("at-other", "rt-other", 3600, QontoProperties.DEFAULT_SCOPES)
        every { stateStore.consume("state-1") } returns curator
        every { gateway.exchangeCode("code-1") } returns tokens
        every { gateway.getOrganization("at-other") } returns QontoOrganization("0b5a1f0e-1111-4222-8333-444455556666", "Personal SAS")

        val ex = assertThrows(QontoWrongOrganizationException::class.java) { service().handleCallback("code-1", "state-1") }

        assertEquals("0b5a1f0e-1111-4222-8333-444455556666", ex.receivedOrganizationId)
        assertFalse(ex.message!!.contains("0b5a1f0e"), "the organization id never goes into a message")
        verify(exactly = 0) { tokenManager.storeNewConnection(any(), any(), any()) }
        verify(exactly = 0) { tokenManager.getValidAccessToken() }
        verify(exactly = 0) { webhookStore.storePendingSecret(any(), any()) }
        verify(exactly = 0) { webhookStore.storeSubscriptionId(any()) }
        verify(exactly = 0) { gateway.listWebhookSubscriptions(any()) }
        verify(exactly = 0) { gateway.deleteWebhookSubscription(any(), any()) }
        verify(exactly = 0) { gateway.createWebhookSubscription(any(), any(), any(), any()) }
    }

    @Test
    fun `callback - an answer without organization id is refused even when no organization is expected`() {
        val tokens = QontoTokens("at", "rt", 3600, QontoProperties.DEFAULT_SCOPES)
        every { stateStore.consume("state-1") } returns curator
        every { gateway.exchangeCode("code-1") } returns tokens
        every { gateway.getOrganization("at") } returns QontoOrganization(null, null)

        val ex = assertThrows(QontoWrongOrganizationException::class.java) {
            service(props(expectedOrganizationId = "")).handleCallback("code-1", "state-1")
        }

        assertNull(ex.receivedOrganizationId)
        verify(exactly = 0) { tokenManager.storeNewConnection(any(), any(), any()) }
    }

    @Test
    fun `callback - Qonto failing on the organization read stores nothing`() {
        val tokens = QontoTokens("at", "rt", 3600, QontoProperties.DEFAULT_SCOPES)
        every { stateStore.consume("state-1") } returns curator
        every { gateway.exchangeCode("code-1") } returns tokens
        every { gateway.getOrganization("at") } throws QontoUnavailableException("GET /v2/organization", 503)

        assertThrows(QontoUnavailableException::class.java) { service().handleCallback("code-1", "state-1") }
        verify(exactly = 0) { tokenManager.storeNewConnection(any(), any(), any()) }
    }

    @Test
    fun `callback - no expected organization configured (local) accepts and records the organization read`() {
        val tokens = QontoTokens("at", "rt", 3600, QontoProperties.DEFAULT_SCOPES)
        val other = QontoOrganization("0b5a1f0e-1111-4222-8333-444455556666", "Sandbox SAS")
        every { stateStore.consume("state-1") } returns curator
        every { gateway.exchangeCode("code-1") } returns tokens
        every { gateway.getOrganization("at") } returns other
        every { tokenManager.storeNewConnection(tokens, other, curator) } returns tokens.scope

        val outcome = service(props(webhookUrl = "", expectedOrganizationId = " ")).handleCallback("code-1", "state-1")

        assertEquals(QontoWebhookSubscriptionOutcome.NOT_CONFIGURED, outcome)
        verify { tokenManager.storeNewConnection(tokens, other, curator) }
    }

    @Test
    fun `subscription - the secret is generated by us and stored before the creation call`() {
        every { tokenManager.getValidAccessToken() } returns "at"
        every { repo.findSingle() } returns stored(subscriptionId = null, secret = null, callback = null)
        every { gateway.listWebhookSubscriptions("at") } returns emptyList()
        val sentSecret = slot<String>()
        every { gateway.createWebhookSubscription("at", webhookUrl, any(), capture(sentSecret)) } returns "sub-new"

        service().ensureWebhookSubscription()

        verifyOrder {
            webhookStore.storePendingSecret(webhookUrl, sentSecret.captured)
            gateway.createWebhookSubscription("at", webhookUrl, QontoConnectionService.WEBHOOK_TYPES, sentSecret.captured)
            webhookStore.storeSubscriptionId("sub-new")
        }
        assertTrue(sentSecret.captured.length in 32..128)
    }

    @Test
    fun `subscription - kept when Qonto still lists the stored one for our URL`() {
        every { tokenManager.getValidAccessToken() } returns "at"
        every { repo.findSingle() } returns stored()
        every { gateway.listWebhookSubscriptions("at") } returns
            listOf(QontoWebhookSubscription("sub-1", webhookUrl, QontoConnectionService.WEBHOOK_TYPES))

        assertEquals(QontoWebhookSubscriptionOutcome.SUBSCRIBED, service().ensureWebhookSubscription())
        verify(exactly = 0) { gateway.createWebhookSubscription(any(), any(), any(), any()) }
        verify(exactly = 0) { gateway.deleteWebhookSubscription(any(), any()) }
    }

    @Test
    fun `subscription - subscriptions of our URL whose secret we lack are deleted, others left alone, then one created`() {
        every { tokenManager.getValidAccessToken() } returns "at"
        every { repo.findSingle() } returns stored(subscriptionId = "sub-lost")
        every { gateway.listWebhookSubscriptions("at") } returns listOf(
            QontoWebhookSubscription("sub-orphan", webhookUrl, QontoConnectionService.WEBHOOK_TYPES),
            QontoWebhookSubscription("sub-other", "https://elsewhere/hook", listOf("v1/transactions")),
        )
        every { gateway.deleteWebhookSubscription("at", "sub-orphan") } just runs
        every { gateway.createWebhookSubscription(any(), any(), any(), any()) } returns "sub-new"

        assertEquals(QontoWebhookSubscriptionOutcome.SUBSCRIBED, service().ensureWebhookSubscription())
        verify { gateway.deleteWebhookSubscription("at", "sub-orphan") }
        verify(exactly = 0) { gateway.deleteWebhookSubscription("at", "sub-other") }
    }

    @Test
    fun `subscription - no webhook URL configured, nothing called`() {
        assertEquals(QontoWebhookSubscriptionOutcome.NOT_CONFIGURED, service(props(webhookUrl = "")).ensureWebhookSubscription())
        verify(exactly = 0) { tokenManager.getValidAccessToken() }
    }

    @Test
    fun `subscription - a Qonto failure is reported, never thrown`() {
        every { tokenManager.getValidAccessToken() } returns "at"
        every { gateway.listWebhookSubscriptions("at") } throws QontoUnavailableException("GET /v2/webhook_subscriptions", 503)

        assertEquals(QontoWebhookSubscriptionOutcome.FAILED, service().ensureWebhookSubscription())
    }

    @Test
    fun `status - never connected`() {
        every { repo.findSingle() } returns null

        val status = service().status()

        assertEquals(QontoConnectionStatus.NOT_CONNECTED, status.status)
        assertEquals(QontoWebhookStatus.ABSENT, status.webhook)
        assertEquals(10, status.missingScopes.size)
        assertNull(status.organizationId)
    }

    @Test
    fun `status - active, missing scopes listed, webhook active for the configured URL`() {
        val connection = stored().apply {
            grantedScopes = "webhook offline_access"
            connectedBy = curator
            organizationId = commonLinkOrganization.id
            organizationLegalName = commonLinkOrganization.legalName
        }
        every { repo.findSingle() } returns connection
        every { users.findById(curator) } returns java.util.Optional.empty()

        val status = service().status()

        assertEquals(QontoConnectionStatus.ACTIVE, status.status)
        assertEquals(expectedOrganization, status.organizationId)
        assertEquals("CommonLink SAS", status.organizationLegalName)
        assertEquals(listOf("webhook", "offline_access"), status.grantedScopes)
        assertEquals(8, status.missingScopes.size)
        assertTrue("sepa_direct_debit.write" in status.missingScopes)
        assertEquals(QontoWebhookStatus.ACTIVE, status.webhook)
        // A read: database only, never a call to Qonto nor a token renewal.
        verify(exactly = 0) { gateway.listWebhookSubscriptions(any()) }
        verify(exactly = 0) { tokenManager.getValidAccessToken() }
    }

    @Test
    fun `status - BROKEN, and a subscription made for another URL is absent`() {
        val connection = stored(callback = "https://old/hook").apply { state = QontoConnectionState.BROKEN }
        every { repo.findSingle() } returns connection

        val status = service().status()

        assertEquals(QontoConnectionStatus.BROKEN, status.status)
        assertEquals(QontoWebhookStatus.ABSENT, status.webhook)
    }

    private fun decode(value: String?): String = java.net.URLDecoder.decode(value!!, Charsets.UTF_8)
}
