package org.commonlink.config

import org.springframework.boot.context.properties.ConfigurationProperties

/** Which Mollie API to poll for KYC onboarding status. */
enum class OnboardingApi {
    /** Deprecated `GET /v2/onboarding/me` — works today, simple status + canReceivePayments. */
    LEGACY,
    /** Beta `GET /v2/capabilities` — requires Mollie feature-flag; 403 until enabled. */
    CAPABILITIES,
}

/**
 * Mollie Connect OAuth2 configuration, bound from the `app.mollie.connect` prefix.
 *
 * Distinct from [MollieProperties] (payment API key) — these credentials are for the
 * OAuth2 KYC onboarding flow only. Registered via [org.springframework.boot.context.properties.EnableConfigurationProperties]
 * on the main application class.
 *
 * @param clientId Mollie OAuth2 app client identifier.
 * @param clientSecret Mollie OAuth2 app client secret (HTTP Basic auth on the /oauth2/tokens endpoints only).
 * @param redirectUri Backend callback URL registered in the Mollie developer console.
 * @param scopes Space-separated OAuth2 scopes requested during authorization.
 * @param advancedToken Organization Advanced access token (Bearer) with the clients.write permission,
 *                      provisioned in the Mollie dashboard. Required to create client links.
 * @param mock When true, skips Mollie entirely and creates a mock COMPLETED connection locally.
 * @param allowFakeCompletion Dev/staging escape hatch. When true, exposes an endpoint that flips an
 *                            EXISTING real connection to COMPLETED — as if Mollie had just validated
 *                            the KYC — without touching Mollie. Unlike [mock] it does NOT bypass the
 *                            OAuth popup / client-link creation: the connection must already exist.
 *                            MUST stay false in production. When false the mock controller bean is
 *                            not registered (`@ConditionalOnProperty havingValue="true"`), so the
 *                            route returns 404. `application-prod.yml` sets it false explicitly.
 * @param onboardingApi Which Mollie API to use for KYC status polling. Defaults to [OnboardingApi.LEGACY]
 *                      (`GET /v2/onboarding/me`) which works today. Switch to [OnboardingApi.CAPABILITIES]
 *                      (`GET /v2/capabilities`) once Mollie enables the feature flag for this org.
 * @param disableOnboardingSync Dev/staging escape hatch. When true,
 *                              [org.commonlink.service.MollieConnectService.refreshOnboardingStatusIfStale]
 *                              never calls Mollie — whatever [org.commonlink.entity.MollieConnection]
 *                              row is in DB (any status, not just COMPLETED) is returned as-is and
 *                              stays that way, so a manually-set test fixture (e.g. a NEEDS_DATA
 *                              connection used to exercise the donation-refusal path) is never
 *                              overwritten by the real KYC status on the next poll. Unlike
 *                              [allowFakeCompletion] this does not force any particular status — it
 *                              only stops the live resync. MUST stay false in production.
 *                              Also checked by the scheduled onboarding sweep
 *                              ([org.commonlink.service.MollieOnboardingSyncExecutor]) and by the
 *                              association's forced refresh: when true, neither calls Mollie. The
 *                              sweep's schedule has its own switch, [OnboardingSync.enabled].
 * @param tokenRefresh Switch and cadence of the scheduled proactive token refresh.
 * @param onboardingSync Switch and cadence of the scheduled onboarding status sweep.
 */
@ConfigurationProperties(prefix = "app.mollie.connect")
data class MollieConnectConfig(
    val clientId: String,
    val clientSecret: String,
    val redirectUri: String,
    val scopes: String,
    val advancedToken: String = "",
    val mock: Boolean = false,
    val allowFakeCompletion: Boolean = false,
    val onboardingApi: OnboardingApi = OnboardingApi.LEGACY,
    val disableOnboardingSync: Boolean = false,
    val tokenRefresh: TokenRefresh = TokenRefresh(),
    val onboardingSync: OnboardingSync = OnboardingSync(),
) {
    /**
     * Settings of the scheduled proactive refresh driven by
     * [org.commonlink.service.MollieTokenRefreshScheduler].
     *
     * The point of refreshing on a schedule is not donor latency (a lazy refresh costs a few
     * hundred milliseconds); it is that a lazy refresh only ever runs when a donation arrives, so a
     * revoked authorisation is discovered *by the donor*, and that donation is lost. A periodic tick
     * surfaces a dead grant hours or days earlier — and keeps the grant warm on associations whose
     * widget sees no traffic for weeks.
     *
     * @param enabled Whether the scheduler bean exists. Default false: off since the switch to
     *                HelloAsso (no association collects through Mollie); set true to re-enable.
     * @param fixedDelayMs Gap between the end of one sweep and the start of the next (fixedDelay
     *                     semantics, so a slow sweep never overlaps itself). Default 15 min.
     * @param initialDelayMs Grace period after startup before the first sweep. Default 2 min.
     * @param lookaheadSeconds Refresh a token when it expires within this window. MUST stay at or
     *                         above twice [fixedDelayMs], otherwise tokens whose expiry falls
     *                         between two ticks are missed and the donation path refreshes them
     *                         lazily after all. Default 30 min against a 1 h Mollie token.
     */
    data class TokenRefresh(
        val enabled: Boolean = false,
        val fixedDelayMs: Long = 900_000,
        val initialDelayMs: Long = 120_000,
        val lookaheadSeconds: Long = 1_800,
    )

    /**
     * Settings of the scheduled onboarding status sweep driven by
     * [org.commonlink.service.MollieOnboardingSyncScheduler].
     *
     * Mollie has no onboarding webhook, so without a sweep a dossier only moves forward on the
     * CommonLink side when the association reopens its dashboard. The sweep only covers connections
     * that do not collect yet; a connection that collects (COMPLETED with payments enabled) is never
     * re-polled (sprint 20, Q1).
     *
     * @param enabled Whether the scheduler bean exists. Default false: off since the switch to
     *                HelloAsso (no association onboards through Mollie); set true to re-enable. Distinct
     *                from [disableOnboardingSync], which also gates the association's forced refresh.
     * @param fixedDelayMs Gap between the end of one sweep tick and the start of the next. Each
     *                     tick only polls the connections whose recheck interval has elapsed, so
     *                     this must stay well below [pendingRecheckSeconds]. Default 1 min.
     * @param initialDelayMs Grace period after startup before the first tick. Default 2 min.
     * @param pendingRecheckSeconds Recheck interval of a connection that does not collect yet
     *                              (NEEDS_DATA, IN_REVIEW, COMPLETED without payments). Default 5 min.
     * @param dormantAfterDays A connection in NEEDS_DATA for longer than this is considered dormant.
     *                         Default 7 days.
     * @param dormantRecheckSeconds Recheck interval of a dormant connection. Default 1 h.
     * @param forcedRefreshMinIntervalSeconds Minimum gap between two Mollie calls triggered by the
     *                                        association's forced refresh
     *                                        (`POST /api/mollie/connect/status/refresh`). Default 30 s.
     */
    data class OnboardingSync(
        val enabled: Boolean = false,
        val fixedDelayMs: Long = 60_000,
        val initialDelayMs: Long = 120_000,
        val pendingRecheckSeconds: Long = 300,
        val dormantAfterDays: Long = 7,
        val dormantRecheckSeconds: Long = 3_600,
        val forcedRefreshMinIntervalSeconds: Long = 30,
    )

    /** Redacts [clientSecret] and [advancedToken] (Bearer with clients.write) so they never leak via logs. */
    override fun toString(): String =
        "MollieConnectConfig(clientId=$clientId, clientSecret=***, redirectUri=$redirectUri, " +
        "scopes=$scopes, advancedToken=***, mock=$mock, allowFakeCompletion=$allowFakeCompletion, " +
        "onboardingApi=$onboardingApi, disableOnboardingSync=$disableOnboardingSync, tokenRefresh=$tokenRefresh, " +
        "onboardingSync=$onboardingSync)"
}
