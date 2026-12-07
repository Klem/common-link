package org.commonlink.config

import jakarta.annotation.PostConstruct
import org.slf4j.LoggerFactory
import org.springframework.core.env.Environment
import org.springframework.stereotype.Component

/**
 * Refuses to start with an unsafe Qonto setting:
 * - under `prod`, `app.qonto.mock=true`: the fake Qonto ([org.commonlink.service.FakeQontoGateway]) is excluded from
 *   `prod`, so the flag would silently talk to the real Qonto while someone believes it is simulated;
 * - under `prod`, a non-blank `app.qonto.staging-token`: production endpoints refuse the `X-Qonto-Staging-Token` header;
 * - under `staging` or `prod`, a blank `app.qonto.expected-organization-id` (audit M1): "Connecter Qonto" would accept
 *   any Qonto organization. Elsewhere (local, tests) a blank value is only warned about.
 */
@Component
class QontoMockGuard(
    private val properties: QontoProperties,
    private val environment: Environment,
) {
    private val log = LoggerFactory.getLogger(javaClass)

    /** Fails the startup on a forbidden setting; warns when the organization check is off outside staging and prod. */
    @PostConstruct
    fun check() {
        val profiles = environment.activeProfiles
        val prod = "prod" in profiles
        check(!(prod && properties.mock)) { "app.qonto.mock=true is forbidden under the prod profile" }
        check(!(prod && properties.stagingToken.isNotBlank())) {
            "app.qonto.staging-token must be blank under the prod profile (sandbox only)"
        }
        if (properties.expectedOrganizationId.isBlank()) {
            check(!(prod || "staging" in profiles)) {
                "app.qonto.expected-organization-id (QONTO_EXPECTED_ORGANIZATION_ID) must be set under staging and prod"
            }
            log.warn("app.qonto.expected-organization-id is blank: \"Connecter Qonto\" accepts any Qonto organization")
        }
    }
}
