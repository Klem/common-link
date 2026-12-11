package org.commonlink.service

import org.commonlink.entity.QontoConnection
import org.commonlink.entity.QontoConnectionState
import org.commonlink.exception.QontoUnauthorizedException
import org.commonlink.repository.QontoConnectionRepository
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Propagation
import org.springframework.transaction.annotation.Transactional
import java.time.Clock
import java.time.Instant
import java.time.temporal.ChronoUnit
import java.util.UUID

/**
 * Owns the token pair of the Qonto connection: stores a new pair, hands out a valid access token, renews the pair.
 *
 * **One renewal at a time**: the row is read `FOR UPDATE` and the expiry re-checked once the lock is held. Qonto's
 * refresh token is single use, so two concurrent renewals would leave one with a dead token and break the chain. The
 * renewed pair is committed as soon as the method returns: callers never wrap these methods in a transaction of their
 * own, so a later failure cannot roll the rotated refresh token back. Same design as [HelloAssoTokenManager].
 *
 * A rejected refresh token surfaces as [QontoUnauthorizedException] and nothing is written here: the caller marks the
 * connection BROKEN through [QontoConnectionBreaker] once this transaction is over (today only the scheduled renewal,
 * [QontoTokenRefreshExecutor]). A 401 on an API call made with a valid access token is not a refresh rejection and
 * leaves the connection ACTIVE.
 */
@Service
class QontoTokenManager(
    private val connectionRepository: QontoConnectionRepository,
    private val gateway: QontoGateway,
) {
    private val log = LoggerFactory.getLogger(javaClass)

    /** Source of "now"; replaced in tests. */
    internal var clock: Clock = Clock.systemUTC()

    companion object {
        /** A cached access token closer than this to its expiry is renewed first. */
        const val REFRESH_SAFETY_MARGIN_SECONDS = 60L
    }

    /**
     * Stores the token pair obtained by "Connecter Qonto" and the organization it gives access to: creates the single
     * connection row, or updates it (state back to ACTIVE). The webhook fields are kept: [QontoConnectionService]
     * decides whether the subscription is reused. The caller has already checked [organization] (audit M1).
     *
     * @param organization Organization read with the new access token; its legal name is cut to the column length.
     * @param connectedBy Curator who started the authorization.
     * @return the scopes granted, as stored.
     */
    @Transactional
    fun storeNewConnection(tokens: QontoTokens, organization: QontoOrganization, connectedBy: UUID): String {
        val now = now()
        val connection = connectionRepository.findForUpdate()
            ?: QontoConnection(connectedAt = now, createdAt = now, updatedAt = now)
        connection.state = QontoConnectionState.ACTIVE
        connection.organizationId = organization.id
        connection.organizationLegalName = organization.legalName?.take(QontoConnection.ORGANIZATION_LEGAL_NAME_LENGTH)
        connection.brokenAt = null
        connection.accessToken = tokens.accessToken
        connection.accessTokenExpiresAt = now.plusSeconds(tokens.expiresIn)
        connection.refreshToken = tokens.refreshToken
        connection.grantedScopes = tokens.scope
        connection.connectedBy = connectedBy
        connection.connectedAt = now
        connection.lastRefreshAt = now
        connection.updatedAt = now
        connectionRepository.save(connection)
        return tokens.scope
    }

    /**
     * Returns a valid access token, renewing the pair when the cached one is missing or expires within
     * [REFRESH_SAFETY_MARGIN_SECONDS].
     *
     * @throws IllegalStateException when Qonto is not connected or the connection is BROKEN.
     * @throws QontoUnauthorizedException when Qonto rejects the refresh token (nothing is written).
     * @throws org.commonlink.exception.QontoException on any other Qonto failure.
     */
    @Transactional
    fun getValidAccessToken(): String {
        val connection = activeConnectionForUpdate()
        val now = now()
        val cached = connection.accessToken
        val expiresAt = connection.accessTokenExpiresAt
        if (cached != null && expiresAt != null && expiresAt.isAfter(now.plusSeconds(REFRESH_SAFETY_MARGIN_SECONDS))) {
            return cached
        }
        return renew(connection, now)
    }

    /**
     * Renews the pair if its last renewal is still older than [threshold] once the lock is held (scheduled renewal: a
     * second instance arriving after the first does nothing).
     *
     * @return true when a renewal happened.
     * @throws IllegalStateException when Qonto is not connected or the connection is BROKEN.
     * @throws QontoUnauthorizedException when Qonto rejects the refresh token (nothing is written).
     */
    @Transactional
    fun refreshIfOlderThan(threshold: Instant): Boolean {
        val connection = activeConnectionForUpdate()
        val last = connection.lastRefreshAt
        if (last != null && !last.isBefore(threshold)) return false
        renew(connection, now())
        return true
    }

    /** Locks and re-reads the connection row; fails unless it exists and is ACTIVE. */
    private fun activeConnectionForUpdate(): QontoConnection {
        val connection = connectionRepository.findForUpdate() ?: throw IllegalStateException("Qonto is not connected")
        check(connection.state == QontoConnectionState.ACTIVE) { "Qonto connection is ${connection.state}" }
        return connection
    }

    /** Exchanges the stored refresh token for a new pair and saves it (keeps the stored scopes if Qonto sends none). */
    private fun renew(connection: QontoConnection, now: Instant): String {
        val refreshToken = checkNotNull(connection.refreshToken) { "Qonto connection has no refresh token" }
        val tokens = gateway.refreshTokens(refreshToken)
        connection.accessToken = tokens.accessToken
        connection.refreshToken = tokens.refreshToken
        connection.accessTokenExpiresAt = now.plusSeconds(tokens.expiresIn)
        if (tokens.scope.isNotBlank()) connection.grantedScopes = tokens.scope
        connection.lastRefreshAt = now
        connection.updatedAt = now
        connectionRepository.save(connection)
        log.info("Renewed Qonto tokens")
        return tokens.accessToken
    }

    /** Current instant, truncated to the microsecond as PostgreSQL stores it. */
    private fun now(): Instant = clock.instant().truncatedTo(ChronoUnit.MICROS)
}

/**
 * Marks the Qonto connection BROKEN after Qonto rejected its refresh token, in its own transaction (the caller's
 * renewal transaction has already been rolled back). A curator must then connect Qonto again.
 */
@Service
class QontoConnectionBreaker(
    private val connectionRepository: QontoConnectionRepository,
) {
    private val log = LoggerFactory.getLogger(javaClass)

    /** Source of "now"; replaced in tests. */
    internal var clock: Clock = Clock.systemUTC()

    /** Sets the connection BROKEN (no-op when there is none or it is already BROKEN) and drops its tokens. */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    fun markBroken() {
        val connection = connectionRepository.findForUpdate() ?: return
        if (connection.state == QontoConnectionState.BROKEN) return
        val now = clock.instant().truncatedTo(ChronoUnit.MICROS)
        connection.state = QontoConnectionState.BROKEN
        connection.brokenAt = now
        connection.accessToken = null
        connection.accessTokenExpiresAt = null
        connection.refreshToken = null
        connection.updatedAt = now
        connectionRepository.save(connection)
        log.error("Qonto refused the refresh token: connection BROKEN, a curator must connect Qonto again")
    }
}
