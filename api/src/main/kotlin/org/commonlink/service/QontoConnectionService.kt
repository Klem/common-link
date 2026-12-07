package org.commonlink.service

import org.commonlink.config.QontoProperties
import org.commonlink.dto.QontoConnectionResponse
import org.commonlink.dto.QontoConnectionStatus
import org.commonlink.dto.QontoWebhookStatus
import org.commonlink.entity.QontoConnection
import org.commonlink.entity.QontoConnectionState
import org.commonlink.entity.QontoOAuthState
import org.commonlink.exception.QontoException
import org.commonlink.exception.QontoNotConfiguredException
import org.commonlink.exception.QontoOAuthStateInvalidException
import org.commonlink.exception.QontoWrongOrganizationException
import org.commonlink.repository.QontoConnectionRepository
import org.commonlink.repository.QontoOAuthStateRepository
import org.commonlink.repository.UserRepository
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import org.springframework.web.util.UriComponentsBuilder
import java.security.SecureRandom
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.temporal.ChronoUnit
import java.util.Base64
import java.util.UUID

/** Outcome of the webhook subscription step that follows a successful connection. */
enum class QontoWebhookSubscriptionOutcome {
    /** A subscription for the configured URL exists at Qonto with a stored secret (kept or just created). */
    SUBSCRIBED,
    /** `app.qonto.webhook-url` is blank: nothing to subscribe. */
    NOT_CONFIGURED,
    /** Qonto refused or failed; connecting again retries. */
    FAILED,
}

/**
 * "Connecter Qonto" (curator space, decision n°31 of the SEPA mandate sprint): OAuth authorization-code flow for
 * CommonLink's own Qonto organization, then the webhook subscription, and the state shown to curators.
 *
 * Flow:
 * 1. [authorizationUrl]: a single-use `state` bound to the curator (10 minutes), then Qonto's authorization URL that
 *    the curator's **browser** opens (never the back). In demo mode, our own callback with a demo code instead.
 * 2. [handleCallback] (public callback `GET /api/public/webhooks/qonto`): consumes the state, exchanges the code (form
 *    body, staging header: [QontoClient]), refuses any organization but CommonLink's (audit M1), stores the encrypted
 *    pair and the organization ([QontoTokenManager]), logs the granted scopes and warns about missing ones, then
 *    [ensureWebhookSubscription].
 *
 * No provider call runs inside a transaction: state and token writes go through their own transactional beans.
 */
@Service
class QontoConnectionService(
    private val properties: QontoProperties,
    private val gateway: QontoGateway,
    private val tokenManager: QontoTokenManager,
    private val stateStore: QontoOAuthStateStore,
    private val webhookStore: QontoWebhookSubscriptionStore,
    private val connectionRepository: QontoConnectionRepository,
    private val userRepository: UserRepository,
) {
    private val log = LoggerFactory.getLogger(javaClass)

    companion object {
        /** Event types CommonLink subscribes to (run 1: mandates only; run 2 adds collections and invoices). */
        val WEBHOOK_TYPES = listOf("v1/sepa-direct-debit-mandates")

        /** Lifetime of a `state`: the lifetime of Qonto's authorization code. */
        val STATE_TTL: Duration = Duration.ofMinutes(10)

        private val random = SecureRandom()

        /** 32 random bytes, Base64url without padding (43 characters). */
        internal fun randomToken(): String =
            Base64.getUrlEncoder().withoutPadding().encodeToString(ByteArray(32).also { random.nextBytes(it) })
    }

    /**
     * Issues a `state` for [curatorId] and returns the URL the curator's browser opens.
     *
     * @throws QontoNotConfiguredException when the redirect URI is blank, or client id / secret outside demo mode.
     */
    fun authorizationUrl(curatorId: UUID): String {
        val missingCredentials = properties.clientId.isBlank() || properties.clientSecret.isBlank()
        if (properties.redirectUri.isBlank() || (!properties.mock && missingCredentials)) throw QontoNotConfiguredException()
        val state = stateStore.issue(curatorId)
        if (properties.mock) {
            return UriComponentsBuilder.fromUriString(properties.redirectUri)
                .queryParam("code", FakeQontoGateway.MOCK_CODE_PREFIX + UUID.randomUUID())
                .queryParam("state", state)
                .build()
                .encode()
                .toUriString()
        }
        return UriComponentsBuilder.fromUriString(properties.authorizeUrl)
            .queryParam("client_id", properties.clientId)
            .queryParam("redirect_uri", properties.redirectUri)
            .queryParam("response_type", "code")
            .queryParam("scope", properties.scopes)
            .queryParam("state", state)
            .build()
            .encode()
            .toUriString()
    }

    /**
     * Completes the connection: consumes [state], exchanges [code], reads the authorized organization and checks it
     * ([checkOrganization]), stores the tokens with that organization, then subscribes to the webhooks.
     *
     * @return the outcome of the webhook subscription step (the connection itself succeeded).
     * @throws QontoOAuthStateInvalidException when the state is unknown, expired or already used (no call to Qonto).
     * @throws QontoWrongOrganizationException when the organization is not CommonLink's or Qonto named none: nothing
     *   stored, the connection in place and its webhook subscription untouched.
     * @throws QontoException when Qonto refuses the code or fails (nothing stored).
     */
    fun handleCallback(code: String, state: String): QontoWebhookSubscriptionOutcome {
        val curatorId = stateStore.consume(state)
        val tokens = gateway.exchangeCode(code)
        val organization = gateway.getOrganization(tokens.accessToken)
        checkOrganization(organization, curatorId)
        val granted = tokenManager.storeNewConnection(tokens, organization, curatorId)
        val missing = missingScopes(granted)
        log.info("Qonto connected by curator {}; granted scopes: {}", curatorId, granted)
        if (missing.isNotEmpty()) log.warn("Qonto did not grant the configured scopes {}", missing)
        return ensureWebhookSubscription()
    }

    /**
     * Refuses an [organization] without id, or whose id differs (case aside: a UUID) from
     * `app.qonto.expected-organization-id` when that property is set (audit M1). Logs the curator only, never the
     * organization id: the curator sees it on the curator page instead.
     *
     * @throws QontoWrongOrganizationException on refusal.
     */
    private fun checkOrganization(organization: QontoOrganization, curatorId: UUID) {
        val received = organization.id
        val expected = properties.expectedOrganizationId.trim()
        if (received == null || (expected.isNotEmpty() && !received.equals(expected, ignoreCase = true))) {
            log.warn("Qonto connection by curator {} refused: not CommonLink's Qonto organization; nothing stored", curatorId)
            throw QontoWrongOrganizationException(received)
        }
    }

    /**
     * Makes sure Qonto has one subscription to [WEBHOOK_TYPES] on `app.qonto.webhook-url` whose secret we hold.
     *
     * Keeps the stored subscription when Qonto still lists it for that URL; otherwise deletes every subscription of
     * that URL (we can never read their secret) and creates one with a fresh secret, **stored before the call**.
     * Never throws: a failure is logged and reported as [QontoWebhookSubscriptionOutcome.FAILED].
     */
    fun ensureWebhookSubscription(): QontoWebhookSubscriptionOutcome {
        val callbackUrl = properties.webhookUrl
        if (callbackUrl.isBlank()) {
            log.warn("app.qonto.webhook-url is blank: no Qonto webhook subscription")
            return QontoWebhookSubscriptionOutcome.NOT_CONFIGURED
        }
        return try {
            val accessToken = tokenManager.getValidAccessToken()
            val existing = gateway.listWebhookSubscriptions(accessToken).filter { it.callbackUrl == callbackUrl }
            val stored = connectionRepository.findSingle()
            val keep = stored?.webhookSecret != null && existing.any {
                it.id == stored.webhookSubscriptionId && it.types.containsAll(WEBHOOK_TYPES)
            }
            if (keep) {
                log.info("Qonto webhook subscription kept")
                return QontoWebhookSubscriptionOutcome.SUBSCRIBED
            }
            existing.forEach { gateway.deleteWebhookSubscription(accessToken, it.id) }
            val secret = randomToken()
            webhookStore.storePendingSecret(callbackUrl, secret)
            val id = gateway.createWebhookSubscription(accessToken, callbackUrl, WEBHOOK_TYPES, secret)
            webhookStore.storeSubscriptionId(id)
            log.info("Qonto webhook subscription created ({} replaced)", existing.size)
            QontoWebhookSubscriptionOutcome.SUBSCRIBED
        } catch (ex: QontoException) {
            log.warn("Qonto webhook subscription failed: {}", ex.javaClass.simpleName)
            QontoWebhookSubscriptionOutcome.FAILED
        } catch (ex: IllegalStateException) {
            log.warn("Qonto webhook subscription skipped: {}", ex.message)
            QontoWebhookSubscriptionOutcome.FAILED
        }
    }

    /** The connection as stored, for the curator space. Reads the database only (no call to Qonto). */
    @Transactional(readOnly = true)
    fun status(): QontoConnectionResponse {
        val connection = connectionRepository.findSingle()
        if (connection == null) {
            return QontoConnectionResponse(
                status = QontoConnectionStatus.NOT_CONNECTED,
                connectedAt = null,
                connectedByEmail = null,
                lastRefreshAt = null,
                brokenAt = null,
                grantedScopes = emptyList(),
                missingScopes = properties.scopeList,
                webhook = if (properties.webhookUrl.isBlank()) QontoWebhookStatus.NOT_CONFIGURED else QontoWebhookStatus.ABSENT,
                webhookSubscribedAt = null,
                demoMode = properties.mock,
                organizationId = null,
                organizationLegalName = null,
            )
        }
        return QontoConnectionResponse(
            status = when (connection.state) {
                QontoConnectionState.ACTIVE -> QontoConnectionStatus.ACTIVE
                QontoConnectionState.BROKEN -> QontoConnectionStatus.BROKEN
            },
            connectedAt = connection.connectedAt,
            connectedByEmail = connection.connectedBy?.let { id -> userRepository.findById(id).orElse(null)?.email },
            lastRefreshAt = connection.lastRefreshAt,
            brokenAt = connection.brokenAt,
            grantedScopes = splitScopes(connection.grantedScopes),
            missingScopes = missingScopes(connection.grantedScopes),
            webhook = webhookStatus(connection),
            webhookSubscribedAt = connection.webhookSubscribedAt,
            demoMode = properties.mock,
            organizationId = connection.organizationId,
            organizationLegalName = connection.organizationLegalName,
        )
    }

    /** Webhook state shown to the curator, from the stored subscription and the configured callback URL only. */
    private fun webhookStatus(connection: QontoConnection): QontoWebhookStatus = when {
        properties.webhookUrl.isBlank() -> QontoWebhookStatus.NOT_CONFIGURED
        connection.webhookSubscriptionId != null && connection.webhookSecret != null &&
            connection.webhookCallbackUrl == properties.webhookUrl -> QontoWebhookStatus.ACTIVE
        else -> QontoWebhookStatus.ABSENT
    }

    /** Configured scopes that Qonto did not grant. */
    private fun missingScopes(granted: String): List<String> = properties.scopeList - splitScopes(granted).toSet()

    /** Splits a space-separated OAuth scope string, ignoring empty entries. */
    private fun splitScopes(scopes: String): List<String> = scopes.split(' ').map { it.trim() }.filter { it.isNotEmpty() }
}

/** Issues and consumes the CSRF `state` of "Connecter Qonto" ([QontoOAuthState]), each in its own transaction. */
@Service
class QontoOAuthStateStore(private val repository: QontoOAuthStateRepository) {

    /** Source of "now"; replaced in tests. */
    internal var clock: Clock = Clock.systemUTC()

    /** Purges expired states, then stores a new one for [curatorId] and returns its value. */
    @Transactional
    fun issue(curatorId: UUID): String {
        val now = clock.instant().truncatedTo(ChronoUnit.MICROS)
        repository.deleteExpired(now)
        val state = QontoConnectionService.randomToken()
        repository.save(QontoOAuthState(state, curatorId, now.plus(QontoConnectionService.STATE_TTL), now))
        return state
    }

    /**
     * Deletes [state] and returns the curator it was issued to. Single use: of two callbacks with the same state, only
     * the one whose delete removes the row goes on.
     *
     * @throws QontoOAuthStateInvalidException when the state is unknown, already used or expired.
     */
    @Transactional
    fun consume(state: String): UUID {
        val row = repository.findById(state).orElse(null)
            ?: throw QontoOAuthStateInvalidException("Unknown Qonto OAuth state")
        if (repository.deleteByStateReturningCount(state) != 1) {
            throw QontoOAuthStateInvalidException("Qonto OAuth state already used")
        }
        if (!row.expiresAt.isAfter(clock.instant())) throw QontoOAuthStateInvalidException("Expired Qonto OAuth state")
        return row.userId
    }
}

/** Writes the webhook subscription fields of the Qonto connection under its row lock. */
@Service
class QontoWebhookSubscriptionStore(private val connectionRepository: QontoConnectionRepository) {

    /** Source of "now"; replaced in tests. */
    internal var clock: Clock = Clock.systemUTC()

    /**
     * Stores the secret of a subscription about to be created (Qonto returns it only once), and forgets the previous
     * subscription id until Qonto confirms the new one.
     */
    @Transactional
    fun storePendingSecret(callbackUrl: String, secret: String) {
        val connection = connectionRepository.findForUpdate() ?: throw IllegalStateException("Qonto is not connected")
        connection.webhookCallbackUrl = callbackUrl
        connection.webhookSecret = secret
        connection.webhookSubscriptionId = null
        connection.webhookSubscribedAt = null
        connection.updatedAt = now()
        connectionRepository.save(connection)
    }

    /** Records the id Qonto gave the subscription created with the pending secret. */
    @Transactional
    fun storeSubscriptionId(subscriptionId: String) {
        val connection = connectionRepository.findForUpdate() ?: throw IllegalStateException("Qonto is not connected")
        val now = now()
        connection.webhookSubscriptionId = subscriptionId
        connection.webhookSubscribedAt = now
        connection.updatedAt = now
        connectionRepository.save(connection)
    }

    /** Current instant, truncated to the microsecond as PostgreSQL stores it. */
    private fun now(): Instant = clock.instant().truncatedTo(ChronoUnit.MICROS)
}
