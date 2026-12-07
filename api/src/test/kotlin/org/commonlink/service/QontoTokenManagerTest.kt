package org.commonlink.service

import io.mockk.every
import io.mockk.mockk
import io.mockk.slot
import io.mockk.verify
import org.commonlink.config.QontoProperties
import org.commonlink.entity.QontoConnection
import org.commonlink.entity.QontoConnectionState
import org.commonlink.exception.QontoUnauthorizedException
import org.commonlink.exception.QontoUnavailableException
import org.commonlink.repository.QontoConnectionRepository
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.springframework.scheduling.annotation.Scheduled
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.ZoneOffset
import java.util.UUID

/** Pure unit tests of [QontoTokenManager], [QontoConnectionBreaker] and [QontoTokenRefreshExecutor]. */
class QontoTokenManagerTest {

    private val now = Instant.parse("2026-12-03T10:00:00Z")
    private val clock = Clock.fixed(now, ZoneOffset.UTC)
    private val repo = mockk<QontoConnectionRepository>()
    private val gateway = mockk<QontoGateway>()
    private val manager = QontoTokenManager(repo, gateway).also { it.clock = clock }

    private fun connection(
        state: QontoConnectionState = QontoConnectionState.ACTIVE,
        expiresAt: Instant? = now.plusSeconds(1200),
        lastRefreshAt: Instant? = now.minus(Duration.ofDays(1)),
    ) = QontoConnection(
        state = state,
        accessToken = "cached-access",
        accessTokenExpiresAt = expiresAt,
        refreshToken = "old-refresh",
        grantedScopes = "webhook offline_access",
        connectedAt = now.minus(Duration.ofDays(10)),
        lastRefreshAt = lastRefreshAt,
    )

    @Test
    fun `a cached token valid beyond the margin is returned without any call`() {
        every { repo.findForUpdate() } returns connection()

        assertEquals("cached-access", manager.getValidAccessToken())
        verify(exactly = 0) { gateway.refreshTokens(any()) }
    }

    @Test
    fun `a token expiring within the margin is renewed and the new single-use refresh token is stored at once`() {
        val connection = connection(expiresAt = now.plusSeconds(30))
        every { repo.findForUpdate() } returns connection
        every { gateway.refreshTokens("old-refresh") } returns QontoTokens("new-access", "new-refresh", 3600, "webhook")
        every { repo.save(connection) } returns connection

        assertEquals("new-access", manager.getValidAccessToken())

        assertEquals("new-refresh", connection.refreshToken)
        assertEquals("new-access", connection.accessToken)
        assertEquals(now.plusSeconds(3600), connection.accessTokenExpiresAt)
        assertEquals(now, connection.lastRefreshAt)
        assertEquals("webhook", connection.grantedScopes)
        verify { repo.save(connection) }
    }

    @Test
    fun `a rejected refresh token writes nothing`() {
        val connection = connection(expiresAt = null)
        every { repo.findForUpdate() } returns connection
        every { gateway.refreshTokens(any()) } throws QontoUnauthorizedException("token refresh_token", 400, "invalid_grant")

        assertThrows(QontoUnauthorizedException::class.java) { manager.getValidAccessToken() }
        assertEquals("old-refresh", connection.refreshToken)
        verify(exactly = 0) { repo.save(any()) }
    }

    @Test
    fun `not connected or BROKEN - IllegalStateException, no call`() {
        every { repo.findForUpdate() } returns null
        assertThrows(IllegalStateException::class.java) { manager.getValidAccessToken() }

        every { repo.findForUpdate() } returns connection(state = QontoConnectionState.BROKEN)
        assertThrows(IllegalStateException::class.java) { manager.getValidAccessToken() }
        verify(exactly = 0) { gateway.refreshTokens(any()) }
    }

    @Test
    fun `refreshIfOlderThan - renews only when the last renewal is older than the threshold`() {
        val recent = connection(lastRefreshAt = now.minus(Duration.ofDays(1)))
        every { repo.findForUpdate() } returns recent
        assertFalse(manager.refreshIfOlderThan(now.minus(Duration.ofDays(7))))

        val old = connection(lastRefreshAt = now.minus(Duration.ofDays(8)))
        every { repo.findForUpdate() } returns old
        every { gateway.refreshTokens("old-refresh") } returns QontoTokens("a2", "r2", 3600, "")
        every { repo.save(old) } returns old
        assertTrue(manager.refreshIfOlderThan(now.minus(Duration.ofDays(7))))
        assertEquals("r2", old.refreshToken)
        assertEquals("webhook offline_access", old.grantedScopes, "a blank scope in a refresh answer keeps the stored scopes")
    }

    @Test
    fun `storeNewConnection - creates the single row when none exists, with the organization`() {
        every { repo.findForUpdate() } returns null
        val saved = slot<QontoConnection>()
        every { repo.save(capture(saved)) } answers { saved.captured }
        val curator = UUID.randomUUID()

        val scopes = manager.storeNewConnection(
            QontoTokens("a", "r", 3600, "webhook offline_access"),
            QontoOrganization("cb47875a-9b12-416e-aa9a-265b9dfaeee7", "CommonLink SAS"),
            curator,
        )

        assertEquals("webhook offline_access", scopes)
        assertEquals(QontoConnectionState.ACTIVE, saved.captured.state)
        assertEquals("r", saved.captured.refreshToken)
        assertEquals(curator, saved.captured.connectedBy)
        assertEquals(now, saved.captured.connectedAt)
        assertEquals("cb47875a-9b12-416e-aa9a-265b9dfaeee7", saved.captured.organizationId)
        assertEquals("CommonLink SAS", saved.captured.organizationLegalName)
    }

    @Test
    fun `storeNewConnection - a legal name longer than its column is cut`() {
        every { repo.findForUpdate() } returns null
        val saved = slot<QontoConnection>()
        every { repo.save(capture(saved)) } answers { saved.captured }

        manager.storeNewConnection(QontoTokens("a", "r", 3600, ""), QontoOrganization("org-1", "N".repeat(300)), UUID.randomUUID())

        assertEquals(QontoConnection.ORGANIZATION_LEGAL_NAME_LENGTH, saved.captured.organizationLegalName!!.length)
    }

    @Test
    fun `storeNewConnection - a BROKEN row becomes ACTIVE again, webhook fields kept`() {
        val broken = connection(state = QontoConnectionState.BROKEN).apply {
            brokenAt = now.minus(Duration.ofDays(1))
            webhookSubscriptionId = "sub-1"
            webhookSecret = "secret"
        }
        every { repo.findForUpdate() } returns broken
        every { repo.save(broken) } returns broken

        manager.storeNewConnection(QontoTokens("a", "r", 3600, "webhook"), QontoOrganization("org-1", null), UUID.randomUUID())

        assertEquals(QontoConnectionState.ACTIVE, broken.state)
        assertNull(broken.brokenAt)
        assertEquals("sub-1", broken.webhookSubscriptionId)
        assertEquals("secret", broken.webhookSecret)
    }

    @Test
    fun `breaker - ACTIVE becomes BROKEN and the tokens are dropped`() {
        val connection = connection()
        every { repo.findForUpdate() } returns connection
        every { repo.save(connection) } returns connection
        val breaker = QontoConnectionBreaker(repo).also { it.clock = clock }

        breaker.markBroken()

        assertEquals(QontoConnectionState.BROKEN, connection.state)
        assertEquals(now, connection.brokenAt)
        assertNull(connection.refreshToken)
        assertNull(connection.accessToken)
    }

    @Test
    fun `executor - renews with the configured interval, breaks on a rejected token, defers on an outage`() {
        val tokenManager = mockk<QontoTokenManager>()
        val breaker = mockk<QontoConnectionBreaker>(relaxed = true)
        val executor = QontoTokenRefreshExecutor(repo, tokenManager, breaker, QontoProperties(tokenRefreshInterval = Duration.ofDays(7)))
            .also { it.clock = clock }
        every { repo.findSingle() } returns connection()
        val threshold = slot<Instant>()
        every { tokenManager.refreshIfOlderThan(capture(threshold)) } returns true

        executor.sweep()
        assertEquals(now.minus(Duration.ofDays(7)), threshold.captured)

        every { tokenManager.refreshIfOlderThan(any()) } throws QontoUnauthorizedException("token refresh_token", 400)
        executor.sweep()
        verify(exactly = 1) { breaker.markBroken() }

        every { tokenManager.refreshIfOlderThan(any()) } throws QontoUnavailableException("token refresh_token", 502)
        executor.sweep()
        verify(exactly = 1) { breaker.markBroken() }
    }

    @Test
    fun `executor - nothing when not connected or BROKEN`() {
        val tokenManager = mockk<QontoTokenManager>()
        val executor = QontoTokenRefreshExecutor(repo, tokenManager, mockk(), QontoProperties())
        every { repo.findSingle() } returns null
        executor.sweep()
        every { repo.findSingle() } returns connection(state = QontoConnectionState.BROKEN)
        executor.sweep()
        verify(exactly = 0) { tokenManager.refreshIfOlderThan(any()) }
    }

    @Test
    fun `scheduler - tick delays are the bare configured properties`() {
        val tick = QontoTokenRefreshScheduler::class.java.getMethod("tick").getAnnotation(Scheduled::class.java)
        assertEquals("\${app.qonto.token-refresh-initial-delay-ms:180000}", tick.initialDelayString)
        assertEquals("\${app.qonto.token-refresh-check-delay-ms:3600000}", tick.fixedDelayString)
    }
}
