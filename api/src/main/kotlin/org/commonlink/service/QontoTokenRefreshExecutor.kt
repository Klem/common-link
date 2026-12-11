package org.commonlink.service

import org.commonlink.config.QontoProperties
import org.commonlink.entity.QontoConnectionState
import org.commonlink.exception.QontoException
import org.commonlink.exception.QontoUnauthorizedException
import org.commonlink.repository.QontoConnectionRepository
import org.slf4j.LoggerFactory
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.stereotype.Component
import org.springframework.stereotype.Service
import java.time.Clock

/**
 * Scheduled renewal of the Qonto token pair. The refresh token lives 90 days and is replaced on every renewal, so
 * renewing it once its last renewal is older than [QontoProperties.tokenRefreshInterval] (weekly) keeps the connection
 * alive even when nothing else calls Qonto.
 *
 * The renewal goes through [QontoTokenManager.refreshIfOlderThan] (row lock + re-check): two instances sweeping at once
 * never renew twice. A rejected refresh token marks the connection BROKEN. Never throws.
 */
@Service
class QontoTokenRefreshExecutor(
    private val connectionRepository: QontoConnectionRepository,
    private val tokenManager: QontoTokenManager,
    private val breaker: QontoConnectionBreaker,
    private val properties: QontoProperties,
) {
    private val log = LoggerFactory.getLogger(javaClass)

    /** Source of "now"; replaced in tests. */
    internal var clock: Clock = Clock.systemUTC()

    /** Renews the pair when due; does nothing when Qonto is not connected or the connection is BROKEN. */
    fun sweep() {
        val connection = connectionRepository.findSingle()
        if (connection == null || connection.state != QontoConnectionState.ACTIVE) {
            log.debug("Qonto token refresh: no active connection")
            return
        }
        val threshold = clock.instant().minus(properties.tokenRefreshInterval)
        try {
            if (tokenManager.refreshIfOlderThan(threshold)) log.info("Qonto token refresh: renewed")
        } catch (ex: QontoUnauthorizedException) {
            breaker.markBroken()
        } catch (ex: QontoException) {
            log.warn("Qonto token refresh deferred: {}", ex.javaClass.simpleName)
        } catch (ex: IllegalStateException) {
            log.debug("Qonto token refresh skipped: {}", ex.message)
        }
    }
}

/** Thin scheduler of [QontoTokenRefreshExecutor] (hourly check; the pair is renewed weekly). */
@Component
class QontoTokenRefreshScheduler(private val executor: QontoTokenRefreshExecutor) {

    /** Runs one renewal sweep. */
    @Scheduled(
        initialDelayString = "\${app.qonto.token-refresh-initial-delay-ms:180000}",
        fixedDelayString = "\${app.qonto.token-refresh-check-delay-ms:3600000}",
    )
    fun tick() = executor.sweep()
}
