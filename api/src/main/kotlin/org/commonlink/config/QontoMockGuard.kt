package org.commonlink.config

import jakarta.annotation.PostConstruct
import org.springframework.core.env.Environment
import org.springframework.stereotype.Component

/**
 * Refuses to start under the `prod` profile with a sandbox-only Qonto setting:
 * - `app.qonto.mock=true`: the fake Qonto ([org.commonlink.service.FakeQontoGateway]) is excluded from `prod`, so the
 *   flag would silently talk to the real Qonto while someone believes it is simulated;
 * - a non-blank `app.qonto.staging-token`: production endpoints refuse the `X-Qonto-Staging-Token` header.
 */
@Component
class QontoMockGuard(
    private val properties: QontoProperties,
    private val environment: Environment,
) {
    /** Fails the startup on a forbidden production setting. */
    @PostConstruct
    fun check() {
        val prod = "prod" in environment.activeProfiles
        check(!(prod && properties.mock)) { "app.qonto.mock=true is forbidden under the prod profile" }
        check(!(prod && properties.stagingToken.isNotBlank())) {
            "app.qonto.staging-token must be blank under the prod profile (sandbox only)"
        }
    }
}
