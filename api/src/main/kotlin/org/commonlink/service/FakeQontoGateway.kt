package org.commonlink.service

import org.commonlink.config.QontoProperties
import org.commonlink.exception.QontoUnauthorizedException
import org.slf4j.LoggerFactory
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty
import org.springframework.context.annotation.Profile
import org.springframework.stereotype.Component
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/**
 * Qonto demo mode (`app.qonto.mock=true`, decision n°32 of the SEPA mandate sprint): answers like Qonto without any
 * network call, so the whole journey runs locally and in tests before the sandbox is usable. Never loaded under the
 * `prod` profile ([org.commonlink.config.QontoMockGuard] also refuses to start there with the flag on).
 *
 * - Authorization: [QontoConnectionService] hands out our own callback with a code starting with [MOCK_CODE_PREFIX];
 *   any other code is refused like an expired one.
 * - Tokens: random values, 1 hour, every configured scope granted. A refresh token is single use, as at Qonto.
 * - Webhook subscriptions: kept in memory.
 */
@Component
@Profile("!prod")
@ConditionalOnProperty(prefix = "app.qonto", name = ["mock"], havingValue = "true")
class FakeQontoGateway(private val properties: QontoProperties) : QontoGateway {
    private val log = LoggerFactory.getLogger(javaClass)

    private val usedRefreshTokens = ConcurrentHashMap.newKeySet<String>()
    private val subscriptions = ConcurrentHashMap<String, QontoWebhookSubscription>()

    companion object {
        /** Prefix of the authorization codes the demo mode accepts. */
        const val MOCK_CODE_PREFIX = "mock-code-"

        private const val MOCK_REFRESH_PREFIX = "mock-refresh-"

        private const val ACCESS_TOKEN_SECONDS = 3600L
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

    /** A fresh fake pair: random access token, `mock-refresh-` refresh token, every configured scope granted. */
    private fun issue(): QontoTokens {
        val refresh = "$MOCK_REFRESH_PREFIX${UUID.randomUUID()}"
        return QontoTokens("mock-access-${UUID.randomUUID()}", refresh, ACCESS_TOKEN_SECONDS, properties.scopes)
    }
}
