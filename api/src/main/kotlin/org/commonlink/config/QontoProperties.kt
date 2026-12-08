package org.commonlink.config

import org.springframework.boot.context.properties.ConfigurationProperties
import java.time.Duration

/**
 * Qonto configuration, bound from the `app.qonto` prefix: OAuth connection of CommonLink's own Qonto organization
 * (SEPA direct debit mandates and webhooks are OAuth only at Qonto).
 *
 * Defaults point to the **sandbox**, so a missing variable can never call production. `application-staging.yml` and
 * `application-prod.yml` set every URL and secret without default.
 *
 * @param apiBaseUrl Qonto API base URL, without version (sandbox `https://thirdparty-sandbox.staging.qonto.co`, prod
 *   `https://thirdparty.qonto.com`).
 * @param authorizeUrl OAuth authorization endpoint, opened by the curator's browser, never called by the back.
 * @param oauthTokenUrl OAuth token endpoint (code exchange and refresh).
 * @param clientId OAuth `client_id` of the Qonto application (differs between sandbox and production).
 * @param clientSecret OAuth `client_secret`, sent in the form body of token calls (never in a Basic header).
 * @param stagingToken Value of the `X-Qonto-Staging-Token` header, sent on every call when not blank. Sandbox only:
 *   production refuses it, and [QontoMockGuard] refuses to start under `prod` when it is set.
 * @param redirectUri OAuth `redirect_uri`, byte for byte the one declared in the Qonto Developer Portal: the public
 *   callback of this API (`https://<api>/api/public/webhooks/qonto`).
 * @param redirectBaseUrl Frontend base URL the callback sends the browser back to (`{redirectBaseUrl}/admin/qonto`).
 * @param webhookUrl Public URL of this API's Qonto webhook receiver, path included
 *   (`https://<api>/api/public/webhooks/qonto/events`), used as the subscription's `callback_url`. Blank = no
 *   subscription (local without a public URL).
 * @param webhookAllowedIps Source IPs accepted for webhooks. Qonto publishes none: empty means no IP filter, the
 *   `X-Qonto-Signature` HMAC authenticates.
 * @param scopes Scopes requested at authorization, space separated; must be the ones ticked on the Qonto application
 *   (Qonto answers `invalid_scope` otherwise). `offline_access` is required for a refresh token.
 * @param mock Demo mode: no call to Qonto, simulated answers. MUST stay false in production.
 * @param tokenRefreshInterval A refresh token lives 90 days and is replaced on every refresh: renewing it at this
 *   interval keeps the connection alive even when nothing else calls Qonto.
 * @param connectTimeout Connection timeout of every call to Qonto ([QontoRestClientConfig]).
 * @param readTimeout Read timeout of every call to Qonto: a hung call fails instead of holding a request open.
 * @param expectedOrganizationId Qonto id of CommonLink's own organization (`organization.id` of `GET /v2/organization`).
 *   "Connecter Qonto" stores a connection only when the authorized organization has this id (audit M1). Blank = no
 *   check (local only: [QontoMockGuard] warns at startup, and refuses to start under `staging` or `prod`). Not in
 *   [toString]: the organization id is never logged.
 * @param bankAccountId Qonto id of CommonLink's account that receives the direct debits (`bank_account_id` of a
 *   subscription, `bank_accounts[].id` of `GET /v2/organization`); the IBAN and BIC printed on invoices are read at
 *   Qonto for this same account, so both can never diverge (decision 28 of the billing sprint). Blank = the `main`
 *   account (local only: [QontoMockGuard] warns at startup, and refuses to start under `staging` or `prod`). Not in
 *   [toString].
 */
@ConfigurationProperties(prefix = "app.qonto")
data class QontoProperties(
    val apiBaseUrl: String = "https://thirdparty-sandbox.staging.qonto.co",
    val authorizeUrl: String = "https://oauth-sandbox.staging.qonto.co/oauth2/auth",
    val oauthTokenUrl: String = "https://oauth-sandbox.staging.qonto.co/oauth2/token",
    val clientId: String = "",
    val clientSecret: String = "",
    val stagingToken: String = "",
    val redirectUri: String = "",
    val redirectBaseUrl: String = "https://localhost:3000",
    val webhookUrl: String = "",
    val webhookAllowedIps: List<String> = emptyList(),
    val scopes: String = DEFAULT_SCOPES,
    val mock: Boolean = false,
    val tokenRefreshInterval: Duration = Duration.ofDays(7),
    val connectTimeout: Duration = Duration.ofSeconds(5),
    val readTimeout: Duration = Duration.ofSeconds(15),
    val expectedOrganizationId: String = "",
    val bankAccountId: String = "",
) {
    /** [scopes] as a list, blanks removed. */
    val scopeList: List<String> get() = scopes.split(' ').map { it.trim() }.filter { it.isNotEmpty() }

    /** Never prints the client secret nor the staging token. */
    override fun toString(): String =
        "QontoProperties(apiBaseUrl=$apiBaseUrl, clientId=$clientId, clientSecret=***, stagingToken=***, " +
            "redirectUri=$redirectUri, webhookUrl=$webhookUrl, scopes=$scopes, mock=$mock)"

    companion object {
        /** The 10 scopes ticked on the Qonto application (02/12): mandates, clients, invoices, webhooks, refresh. */
        const val DEFAULT_SCOPES =
            "client.read client.write sepa_direct_debit.read sepa_direct_debit.write client_invoices.read " +
                "client_invoice.write webhook offline_access organization.read einvoicing.read"
    }
}
