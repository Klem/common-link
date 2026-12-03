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
import org.commonlink.repository.QontoConnectionRepository
import org.commonlink.repository.UserRepository
import org.junit.jupiter.api.Assertions.assertEquals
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

    private fun props(mock: Boolean = false, webhookUrl: String = this.webhookUrl, clientId: String = "client-abc") =
        QontoProperties(
            authorizeUrl = "https://oauth-sandbox.staging.qonto.co/oauth2/auth",
            clientId = clientId,
            clientSecret = "secret",
            redirectUri = "https://api.example.org/api/public/webhooks/qonto",
            webhookUrl = webhookUrl,
            mock = mock,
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
    fun `callback - exchanges the code, stores the tokens for the curator of the state, then subscribes`() {
        val tokens = QontoTokens("at", "rt", 3600, QontoProperties.DEFAULT_SCOPES)
        every { stateStore.consume("state-1") } returns curator
        every { gateway.exchangeCode("code-1") } returns tokens
        every { tokenManager.storeNewConnection(tokens, curator) } returns tokens.scope
        every { tokenManager.getValidAccessToken() } returns "at"
        every { gateway.listWebhookSubscriptions("at") } returns emptyList()
        every { repo.findSingle() } returns stored(subscriptionId = null, secret = null, callback = null)
        every { gateway.createWebhookSubscription("at", webhookUrl, QontoConnectionService.WEBHOOK_TYPES, any()) } returns "sub-new"

        val outcome = service().handleCallback("code-1", "state-1")

        assertEquals(QontoWebhookSubscriptionOutcome.SUBSCRIBED, outcome)
        verify { tokenManager.storeNewConnection(tokens, curator) }
        verify { webhookStore.storeSubscriptionId("sub-new") }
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
    }

    @Test
    fun `status - active, missing scopes listed, webhook active for the configured URL`() {
        val connection = stored().apply { grantedScopes = "webhook offline_access"; connectedBy = curator }
        every { repo.findSingle() } returns connection
        every { users.findById(curator) } returns java.util.Optional.empty()

        val status = service().status()

        assertEquals(QontoConnectionStatus.ACTIVE, status.status)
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
