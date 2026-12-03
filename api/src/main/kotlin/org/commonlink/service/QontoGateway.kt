package org.commonlink.service

/**
 * Token pair returned by Qonto's token endpoint.
 *
 * @param accessToken Access token (1 hour).
 * @param refreshToken Refresh token (90 days, single use); requires the `offline_access` scope.
 * @param expiresIn Lifetime of [accessToken] in seconds.
 * @param scope Scopes granted, space separated (`scope` of the response).
 */
data class QontoTokens(val accessToken: String, val refreshToken: String, val expiresIn: Long, val scope: String) {
    /** Never prints the tokens. */
    override fun toString(): String = "QontoTokens(expiresIn=$expiresIn, scope=$scope)"
}

/**
 * A Qonto webhook subscription as listed by Qonto (the secret is never returned after creation).
 *
 * @param id Qonto id of the subscription.
 * @param callbackUrl URL Qonto posts the events to.
 * @param types Event types (e.g. `v1/sepa-direct-debit-mandates`).
 */
data class QontoWebhookSubscription(val id: String, val callbackUrl: String, val types: List<String>)

/**
 * Calls to Qonto for CommonLink's own organization: [QontoClient] in real mode, [FakeQontoGateway] in demo mode
 * (`app.qonto.mock=true`, never in production).
 *
 * Every method throws [org.commonlink.exception.QontoException] subclasses on failure.
 */
interface QontoGateway {

    /** Exchanges an authorization code (valid 10 minutes, single use) for a token pair. */
    fun exchangeCode(code: String): QontoTokens

    /** Renews the token pair; the refresh token passed becomes unusable at once. */
    fun refreshTokens(refreshToken: String): QontoTokens

    /** Webhook subscriptions created with this OAuth application by the connected user. */
    fun listWebhookSubscriptions(accessToken: String): List<QontoWebhookSubscription>

    /**
     * Creates a webhook subscription signed with [secret] (generated and stored by CommonLink beforehand, since Qonto
     * returns it only once).
     *
     * @return the Qonto id of the subscription.
     */
    fun createWebhookSubscription(accessToken: String, callbackUrl: String, types: List<String>, secret: String): String

    /** Deletes the webhook subscription [subscriptionId] (a 404 counts as deleted). */
    fun deleteWebhookSubscription(accessToken: String, subscriptionId: String)
}
