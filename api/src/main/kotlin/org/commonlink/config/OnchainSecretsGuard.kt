package org.commonlink.config

import jakarta.annotation.PostConstruct
import org.slf4j.LoggerFactory
import org.springframework.core.env.Environment
import org.springframework.stereotype.Component
import java.math.BigInteger

/**
 * Startup check: no on-chain secret may run on a missing or publicly known value outside a developer profile.
 *
 * **Developer profiles** — `local` (`bootRun`) and `test` — are the only ones that tolerate the development defaults of
 * `application.yml`, and only when neither `staging` nor `prod` is active. Every other combination is checked,
 * **including no active profile at all** (fail-closed: an app started without `SPRING_PROFILES_ACTIVE` reads the base
 * `application.yml`, whose fallbacks are public).
 *
 * Checked values:
 * - **Signing keys** [OnchainConfig.recorderPk] and [OnchainConfig.curatorPk]: they write the public registry, so a known
 *   key lets anyone record false proofs in CommonLink's name.
 *   - `onchain.mock=false` (keys in use): refused when blank, when equal to a known development value (`0x…01`,
 *     `0x…02`), or when recorder and curator are the same key.
 *   - `onchain.mock=true` (keys unused today): a blank key is tolerated, but a known value or recorder == curator is
 *     refused, so a public key can never be carried over to the day mock mode is switched off.
 * - **Address-derivation secrets** [OnchainConfig.donorAddressSecret] and [OnchainConfig.associationAddressSecret]: used
 *   even in mock mode (addresses are derived at creation), so always refused when blank or a `dev-placeholder…` value —
 *   a public secret makes every donor and association address derivable by anyone.
 *
 * The exception names the environment variables to set, never their values. Sits beside [OnchainMockGuard], which
 * only logs the `prod` + `onchain.mock=true` combination.
 */
@Component
class OnchainSecretsGuard(
    private val env: Environment,
    private val cfg: OnchainConfig,
) {
    private val logger = LoggerFactory.getLogger(javaClass)

    /** Throws [IllegalStateException] (aborting startup) when a secret is unsafe for the active profiles. */
    @PostConstruct
    fun validate() {
        val profiles = env.activeProfiles.toSet()
        if (isDeveloperProfile(profiles)) return
        val problems = mutableListOf<String>()
        checkSigningKey("ONCHAIN_RECORDER_PK", cfg.recorderPk, problems)
        checkSigningKey("ONCHAIN_CURATOR_PK", cfg.curatorPk, problems)
        if (cfg.recorderPk.isNotBlank() && normalize(cfg.recorderPk) == normalize(cfg.curatorPk)) {
            problems += "ONCHAIN_RECORDER_PK and ONCHAIN_CURATOR_PK must be two distinct keys"
        }
        checkDerivationSecret("DONOR_ADDRESS_SECRET", cfg.donorAddressSecret, problems)
        checkDerivationSecret("ASSOCIATION_ADDRESS_SECRET", cfg.associationAddressSecret, problems)
        if (problems.isNotEmpty()) {
            throw IllegalStateException(
                "Unsafe on-chain secrets for active profiles ${profiles.ifEmpty { setOf("<none>") }} " +
                    "(onchain.mock=${cfg.mock}): ${problems.joinToString("; ")}. " +
                    "Set them in the environment with private values (development defaults are only accepted " +
                    "under the local or test profile).",
            )
        }
        logger.info("On-chain secrets checked for active profiles {} (onchain.mock={})", profiles, cfg.mock)
    }

    private fun isDeveloperProfile(profiles: Set<String>): Boolean =
        profiles.any { it in DEVELOPER_PROFILES } && profiles.none { it in DEPLOYED_PROFILES }

    private fun checkSigningKey(variable: String, value: String, problems: MutableList<String>) {
        when {
            value.isBlank() -> if (!cfg.mock) problems += "$variable is missing"
            isKnownDevelopmentKey(value) -> problems += "$variable is a publicly known development key"
        }
    }

    private fun checkDerivationSecret(variable: String, value: String, problems: MutableList<String>) {
        when {
            value.isBlank() -> problems += "$variable is missing"
            value.trim().lowercase().startsWith(PLACEHOLDER_PREFIX) -> problems += "$variable is a development placeholder"
        }
    }

    private fun isKnownDevelopmentKey(value: String): Boolean {
        val number = runCatching { BigInteger(normalize(value), 16) }.getOrNull() ?: return false
        return number in KNOWN_DEVELOPMENT_KEYS
    }

    private fun normalize(value: String): String = value.trim().lowercase().removePrefix("0x")

    private companion object {
        val DEVELOPER_PROFILES = setOf("local", "test")
        val DEPLOYED_PROFILES = setOf("staging", "prod")
        const val PLACEHOLDER_PREFIX = "dev-placeholder"

        /** `0x…01` and `0x…02`: the fallbacks of `application.yml` and `application-test.yml`. */
        val KNOWN_DEVELOPMENT_KEYS: Set<BigInteger> = setOf(BigInteger.ONE, BigInteger.TWO)
    }
}
