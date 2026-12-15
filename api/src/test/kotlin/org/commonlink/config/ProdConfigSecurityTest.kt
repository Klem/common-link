package org.commonlink.config

import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Disabled
import org.junit.jupiter.api.Test
import org.springframework.boot.env.YamlPropertySourceLoader
import org.springframework.core.env.EnumerablePropertySource
import org.springframework.core.io.ClassPathResource
import java.time.Duration

class ProdConfigSecurityTest {

    private val effectiveProps: Map<String, Any?> by lazy {
        val loader = YamlPropertySourceLoader()
        val merged = mutableMapOf<String, Any?>()

        fun load(name: String, path: String) {
            loader.load(name, ClassPathResource(path))
                .filterIsInstance<EnumerablePropertySource<*>>()
                .forEach { source ->
                    source.propertyNames.forEach { key -> merged[key] = source.getProperty(key) }
                }
        }

        load("base", "application.yml")
        load("prod", "application-prod.yml")
        merged
    }

    /** Same merge with application-staging.yml: staging is a deployed environment too (no public secret fallback). */
    private val effectiveStagingProps: Map<String, Any?> by lazy {
        val loader = YamlPropertySourceLoader()
        val merged = mutableMapOf<String, Any?>()
        listOf("application.yml", "application-staging.yml").forEach { path ->
            loader.load(path, ClassPathResource(path))
                .filterIsInstance<EnumerablePropertySource<*>>()
                .forEach { source -> source.propertyNames.forEach { key -> merged[key] = source.getProperty(key) } }
        }
        merged
    }

    private fun prop(key: String): Any? = effectiveProps[key]

    @Test
    fun `vop demo-mode is false in prod`() {
        assertEquals(false, prop("app.vop.demo-mode"))
    }

    @Test
    fun `springdoc api-docs disabled in prod`() {
        assertEquals(false, prop("springdoc.api-docs.enabled"))
    }

    @Test
    fun `springdoc swagger-ui disabled in prod`() {
        assertEquals(false, prop("springdoc.swagger-ui.enabled"))
    }

    @Test
    fun `ddl-auto is validate in prod`() {
        assertEquals("validate", prop("spring.jpa.hibernate.ddl-auto"))
    }

    @Test
    fun `flyway is enabled in prod`() {
        assertEquals(true, prop("spring.flyway.enabled"))
    }

    @Test
    fun `show-sql is false in prod`() {
        assertEquals(false, prop("spring.jpa.show-sql"))
    }

    @Test
    fun `commonlink log level is not DEBUG in prod`() {
        assertNotEquals("DEBUG", prop("logging.level.org.commonlink"))
    }

    @Test
    fun `jwt secret has no insecure dev default`() {
        // TODO(security-sprint): base exposes insecure literal fallback via COMMON_LINK_SECRET; prod must supply secret via env only (no default)
        val secret = prop("app.jwt.secret") as? String ?: ""
        assertFalse(secret.contains("commonlink-dev-secret-key"))
    }

    @Disabled("onchain.mock intentionally stays true in prod until the blockchain component " +
        "is actually deployed — re-enable this test once it goes live.")
    @Test
    fun `onchain mock is disabled in prod`() {
        val mock = prop("onchain.mock")
        assertTrue(mock == null || mock == false,
            "onchain.mock must be absent or false in prod, was: $mock")
    }

    @Test
    fun `onchain address-derivation secrets have no default in prod nor staging`() {
        // Used even while onchain.mock=true: donor and association addresses are derived at creation. A public
        // fallback would make every address derivable by anyone, so a missing variable must stop startup
        // (OnchainSecretsGuard also refuses any dev-placeholder value outside local/test).
        for (props in listOf(effectiveProps, effectiveStagingProps)) {
            assertEquals("\${DONOR_ADDRESS_SECRET}", props["onchain.donor-address-secret"])
            assertEquals("\${ASSOCIATION_ADDRESS_SECRET}", props["onchain.association-address-secret"])
        }
    }

    @Test
    fun `onchain signing keys have no non-empty default in prod nor staging`() {
        // The base application.yml falls back to the public key 0x…01: a deployed profile must override it with
        // an env-only value (an empty default is tolerated while mock=true; OnchainSecretsGuard enforces the rest).
        for (props in listOf(effectiveProps, effectiveStagingProps)) {
            assertEquals("\${ONCHAIN_RECORDER_PK:}", props["onchain.recorder-pk"])
            assertEquals("\${ONCHAIN_CURATOR_PK:}", props["onchain.curator-pk"])
        }
    }

    @Test
    fun `mollie allow-fake-completion is false in prod`() {
        // C1: base defaults this true; prod must override it explicitly or the self-service
        // fake-KYC route ships active in production.
        assertEquals(false, prop("app.mollie.connect.allow-fake-completion"))
    }

    @Test
    fun `mollie connect mock is false in prod`() {
        assertEquals(false, prop("app.mollie.connect.mock"))
    }

    @Test
    fun `helloasso mock is false in prod`() {
        assertEquals(false, prop("app.helloasso.mock"))
    }

    @Test
    fun `helloasso URLs and webhook IPs are required with no default in prod`() {
        assertEquals("\${HELLOASSO_API_BASE_URL}", prop("app.helloasso.api-base-url"))
        assertEquals("\${HELLOASSO_OAUTH_TOKEN_URL}", prop("app.helloasso.oauth-token-url"))
        assertEquals("\${HELLOASSO_REDIRECT_BASE_URL}", prop("app.helloasso.redirect-base-url"))
        assertEquals("\${HELLOASSO_WEBHOOK_URL}", prop("app.helloasso.webhook-url"))
        assertEquals("\${HELLOASSO_WEBHOOK_ALLOWED_IPS}", prop("app.helloasso.webhook-allowed-ips"))
    }

    @Test
    fun `qonto mock is false and the sandbox staging token is blank in prod`() {
        assertEquals(false, prop("app.qonto.mock"))
        assertEquals("", prop("app.qonto.staging-token"))
    }

    @Test
    fun `qonto URLs and secrets are required with no default in prod`() {
        assertEquals("\${QONTO_API_BASE_URL}", prop("app.qonto.api-base-url"))
        assertEquals("\${QONTO_AUTHORIZE_URL}", prop("app.qonto.authorize-url"))
        assertEquals("\${QONTO_OAUTH_TOKEN_URL}", prop("app.qonto.oauth-token-url"))
        assertEquals("\${QONTO_CLIENT_ID}", prop("app.qonto.client-id"))
        assertEquals("\${QONTO_CLIENT_SECRET}", prop("app.qonto.client-secret"))
        assertEquals("\${QONTO_REDIRECT_URI}", prop("app.qonto.redirect-uri"))
        assertEquals("\${QONTO_REDIRECT_BASE_URL}", prop("app.qonto.redirect-base-url"))
        assertEquals("\${QONTO_WEBHOOK_URL}", prop("app.qonto.webhook-url"))
        assertEquals("\${QONTO_EXPECTED_ORGANIZATION_ID}", prop("app.qonto.expected-organization-id"))
        assertEquals("\${QONTO_BANK_ACCOUNT_ID}", prop("app.qonto.bank-account-id"))
    }

    @Test
    fun `qonto URLs and secrets are required with no default in staging`() {
        listOf(
            "api-base-url" to "QONTO_API_BASE_URL",
            "authorize-url" to "QONTO_AUTHORIZE_URL",
            "oauth-token-url" to "QONTO_OAUTH_TOKEN_URL",
            "client-id" to "QONTO_CLIENT_ID",
            "client-secret" to "QONTO_CLIENT_SECRET",
            "staging-token" to "QONTO_X_STAGING_TOKEN",
            "redirect-uri" to "QONTO_REDIRECT_URI",
            "redirect-base-url" to "QONTO_REDIRECT_BASE_URL",
            "webhook-url" to "QONTO_WEBHOOK_URL",
            "expected-organization-id" to "QONTO_EXPECTED_ORGANIZATION_ID",
            "bank-account-id" to "QONTO_BANK_ACCOUNT_ID",
        ).forEach { (key, env) -> assertEquals("\${$env}", effectiveStagingProps["app.qonto.$key"], key) }
    }

    @Test
    fun `billing transfer details are required with no default in prod and staging, the Billing screen is the e-mail link`() {
        assertEquals("\${BILLING_TRANSFER_IBAN}", prop("app.billing.transfer.iban"))
        assertEquals("\${BILLING_TRANSFER_BIC}", prop("app.billing.transfer.bic"))
        assertEquals("\${BILLING_TRANSFER_IBAN}", effectiveStagingProps["app.billing.transfer.iban"])
        assertEquals("\${BILLING_TRANSFER_BIC}", effectiveStagingProps["app.billing.transfer.bic"])
        assertEquals("\${BILLING_INVOICES_PAGE_PATH:/fr/dashboard/association/billing}", prop("app.billing.invoice-issue.invoices-page-path"))
        assertEquals(
            "\${BILLING_INVOICES_PAGE_PATH:/fr/dashboard/association/billing}",
            effectiveStagingProps["app.billing.invoice-issue.invoices-page-path"],
        )
    }

    @Test
    fun `new associations default to HELLOASSO in prod`() {
        assertEquals("\${PAYMENTS_DEFAULT_PROVIDER:HELLOASSO}", prop("app.payments.default-provider"))
    }

    @Test
    fun `curator email is required with no empty default in prod`() {
        assertEquals("\${APP_CURATOR_EMAIL}", prop("app.curator.email"))
    }

    @Test
    fun `curator password is required with no empty default in prod`() {
        assertEquals("\${APP_CURATOR_PASSWORD}", prop("app.curator.password"))
    }

    @Test
    fun `compliance officer email is required with no empty default in prod`() {
        assertEquals("\${APP_COMPLIANCE_OFFICER_EMAIL}", prop("app.compliance-officer.email"))
    }

    @Test
    fun `compliance officer password is required with no empty default in prod`() {
        assertEquals("\${APP_COMPLIANCE_OFFICER_PASSWORD}", prop("app.compliance-officer.password"))
    }

    @Test
    fun `mollie test-mode is false in prod`() {
        // T1: base defaults test-mode true for local Connect sandbox; prod must pin false or live donations route to Mollie test mode
        assertEquals(false, prop("app.mollie.test-mode"))
    }

    @Test
    fun `mollie api-key does not inherit the committed test key in prod`() {
        // M1: base hardcodes a Mollie test key as the default; prod must require MOLLIE_API_KEY.
        val apiKey = prop("app.mollie.api-key") as? String ?: ""
        assertFalse(apiKey.contains("test_"), "prod must not inherit the base test key, was: $apiKey")
        assertEquals("\${MOLLIE_API_KEY}", apiKey)
    }

    @Test
    fun `oauth token-enc-key is required with no plaintext-inheriting default in prod`() {
        assertEquals("\${OAUTH_TOKEN_ENC_KEY}", prop("app.oauth.token-enc-key"))
    }

    @Test
    fun `compliance encryption-key is required with no blank-fallback default in prod`() {
        assertEquals("\${COMPLIANCE_ENCRYPTION_KEY}", prop("commonlink.compliance.encryption-key"))
    }

    @Test
    fun `access-token-expiration is at most 1 hour in prod`() {
        val raw = prop("app.jwt.access-token-expiration") as? String ?: ""
        val duration = Duration.parse(raw)
        assertTrue(duration <= Duration.ofHours(1),
            "app.jwt.access-token-expiration must be ≤ PT1H in prod, was: $raw")
    }

    @Test
    fun `sanctions use-test-data is false in prod`() {
        // S1: test data mode routes ingestion to a bundled fixture bypassing the live DG Trésor registry.
        // Shipping it active in production would mean the register is never checked — a legal violation.
        assertEquals(false, prop("commonlink.sanctions.screening.use-test-data"))
    }

    @Test
    fun `actuator health details are not exposed to anonymous callers in prod`() {
        // /actuator/health is permitAll in SecurityConfig, so `always` hands the component detail
        // (database vendor and reachability, disk space, subsystem names) to any caller
        // (security audit 2026-08-20, M8).
        assertNotEquals("always", prop("management.endpoint.health.show-details"))
    }

    @Test
    fun `bridge demo-mode is env-overridable in prod`() {
        // Les identifiants Bridge de PRODUCTION ne sont pas encore provisionnés. Pinner
        // `demo-mode: false` ici rendait la prod non démarrable (client-id / client-secret /
        // api-version étaient trois `${...}` sans défaut). La prod démarre donc en mode démo et
        // bascule par variable d'environnement — même forme que app.security.trusted-proxy-count.
        // Condition de sortie : le jour où les identifiants existent, repasser le défaut de ce
        // fichier à false et réactiver le test désactivé ci-dessous — comme pour webhook-secret,
        // la garantie doit redevenir portée par le yml, pas par une variable d'environnement.
        assertEquals("\${BRIDGE_DEMO_MODE:true}", prop("app.bridge.demo-mode"))
    }

    @Disabled("app.bridge.demo-mode reste tolérant au mode démo tant que les identifiants Bridge " +
        "de PRODUCTION ne sont pas provisionnés sur Clever Cloud — ce jour-là, poser " +
        "`demo-mode: \${BRIDGE_DEMO_MODE:false}` dans application-prod.yml et réactiver ce test, " +
        "comme le test webhook-secret ci-dessous.")
    @Test
    fun `bridge demo-mode defaults to false in prod`() {
        assertEquals("\${BRIDGE_DEMO_MODE:false}", prop("app.bridge.demo-mode"))
    }

    @Test
    fun `bridge credentials tolerate a blank default in prod`() {
        // Corollaire du mode démo autorisé en prod : sans défaut, le placeholder non résolu fait
        // échouer le démarrage avant même le contrôle de BridgePaymentInitiationService, qui lui
        // n'exige les identifiants que lorsque demo-mode est false.
        assertEquals("\${BRIDGE_CLIENT_ID:}", prop("app.bridge.client-id"))
        assertEquals("\${BRIDGE_CLIENT_SECRET:}", prop("app.bridge.client-secret"))
        assertEquals("\${BRIDGE_API_VERSION:2025-01-15}", prop("app.bridge.api-version"))
    }

    @Test
    fun `bridge base-url placeholder is well-formed in prod`() {
        // Regression guard: this was previously `${BRIDGE_BASE_URLhttps://api.bridgeapi.io}` (no
        // `:` separator) — a startup-failing placeholder that this raw-string-comparison test
        // suite would otherwise never catch, since resolving it requires an actual app boot.
        assertEquals("\${BRIDGE_BASE_URL:https://api.bridgeapi.io}", prop("app.bridge.base-url"))
    }

    @Disabled("app.bridge.webhook-secret stays blank-tolerant until the webhook is created on " +
        "Bridge's PRODUCTION dashboard and BRIDGE_WEBHOOK_SECRET is set on Clever Cloud — " +
        "enable once that is done, mirroring the MOLLIE_API_KEY / COMPLIANCE_ENCRYPTION_KEY pattern.")
    @Test
    fun `bridge webhook-secret is required with no blank-fallback default in prod`() {
        assertEquals("\${BRIDGE_WEBHOOK_SECRET}", prop("app.bridge.webhook-secret"))
    }

    @Test
    fun `technical notification mailbox is required with no blank-fallback default in prod`() {
        // TechnicalAlertService sends nothing when this is blank — it logs a warning and returns.
        // The Bridge payout flow makes that unacceptable: PAYOUT_SETTLED_AFTER_RELEASE (a transfer
        // executed on funds already returned to the campaign) and PAYOUT_STUCK_IN_FLIGHT (a bank
        // that never reports execution) are deliberately *recorded and alerted* rather than
        // refused, and no other control catches either. A blank mailbox turns both into silence.
        assertEquals("\${APP_TECHNICAL_NOTIFICATION_EMAIL}", prop("app.technical.notification-email"))
    }

    @Test
    fun `technical alerting is not switched off by default in prod`() {
        // Corollary of the mailbox above: an operator can still disable alerting deliberately with
        // APP_TECHNICAL_ALERTS_ENABLED, but the shipped default must never be the off position.
        assertEquals("\${APP_TECHNICAL_ALERTS_ENABLED:true}", prop("app.technical.alerts-enabled"))
    }

    @Test
    fun `trusted-proxy-count is set in prod`() {
        // Rate limiting keys on the client address resolved by ClientIpResolver. Leaving the count
        // unset would fall back to the base-profile value of 0, i.e. every request behind the Clever
        // Cloud proxy sharing one bucket (security audit 2026-08-20, M2).
        assertEquals("\${APP_TRUSTED_PROXY_COUNT:1}", prop("app.security.trusted-proxy-count"))
    }

    @Test
    fun `forwarded headers are processed by the framework filter in prod`() {
        // HSTS is only emitted on requests seen as secure, which behind the Clever Cloud proxy needs
        // X-Forwarded-Proto handling (security audit 2026-08-20, M9). ClientIpResolver relies on this
        // being a wrapping filter: `native` would rewrite the container request it reads the raw
        // X-Forwarded-For from.
        assertEquals("framework", prop("server.forward-headers-strategy"))
    }
}
