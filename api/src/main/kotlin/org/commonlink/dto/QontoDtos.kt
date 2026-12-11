package org.commonlink.dto

import java.time.Instant

/** State of the Qonto connection shown in the curator space. Values are a contract with the front. */
enum class QontoConnectionStatus {
    /** Qonto was never connected. */
    NOT_CONNECTED,
    /** Connected; the refresh token works. */
    ACTIVE,
    /** Qonto rejected the refresh token: connect again. */
    BROKEN,
}

/** State of the Qonto webhook subscription shown in the curator space. Values are a contract with the front. */
enum class QontoWebhookStatus {
    /** `app.qonto.webhook-url` is blank on this server: no subscription is created. */
    NOT_CONFIGURED,
    /** No subscription confirmed by Qonto for the configured URL (connect again to create it). */
    ABSENT,
    /** Qonto confirmed the subscription for the configured URL, and its secret is stored. */
    ACTIVE,
}

/**
 * `GET /api/admin/qonto/connection`: the Qonto connection as stored (no call to Qonto).
 *
 * @param status Connection state.
 * @param connectedAt When Qonto was connected last.
 * @param connectedByEmail E-mail of the curator who connected it last; null if unknown or deleted.
 * @param lastRefreshAt Last token renewal.
 * @param brokenAt When Qonto rejected the refresh token.
 * @param grantedScopes Scopes Qonto granted.
 * @param missingScopes Configured scopes Qonto did not grant.
 * @param webhook Webhook subscription state.
 * @param webhookSubscribedAt When Qonto confirmed the subscription.
 * @param demoMode Whether this server runs Qonto's demo mode (no call to Qonto).
 * @param organizationId Qonto id of the connected organization, shown so that a curator can check it is CommonLink's
 *   (audit M1); null when not connected or connected before it was recorded.
 * @param organizationLegalName Registered name of the connected organization; null when unknown.
 */
data class QontoConnectionResponse(
    val status: QontoConnectionStatus,
    val connectedAt: Instant?,
    val connectedByEmail: String?,
    val lastRefreshAt: Instant?,
    val brokenAt: Instant?,
    val grantedScopes: List<String>,
    val missingScopes: List<String>,
    val webhook: QontoWebhookStatus,
    val webhookSubscribedAt: Instant?,
    val demoMode: Boolean,
    val organizationId: String?,
    val organizationLegalName: String?,
) {
    /** Never prints the organization id (audit M1: the id is shown to the curator, never written to a log). */
    override fun toString(): String =
        "QontoConnectionResponse(status=$status, webhook=$webhook, demoMode=$demoMode, " +
            "organizationLegalName=$organizationLegalName)"
}

/**
 * `POST /api/admin/qonto/connection/authorize`: where the curator's browser goes to authorize CommonLink at Qonto.
 *
 * @param authorizationUrl Qonto's authorization page (or, in demo mode, our own callback with a demo code).
 */
data class QontoAuthorizationResponse(val authorizationUrl: String)
