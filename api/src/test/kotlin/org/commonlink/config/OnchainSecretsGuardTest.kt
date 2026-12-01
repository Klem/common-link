package org.commonlink.config

import org.junit.jupiter.api.Assertions.assertDoesNotThrow
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.springframework.mock.env.MockEnvironment

/**
 * [OnchainSecretsGuard]: development defaults only under `local` / `test`; fail-closed everywhere else, including when
 * no profile is active. Signing keys: blank tolerated in mock mode only; a known key or recorder == curator never.
 * Address-derivation secrets: never blank nor a `dev-placeholder` outside a developer profile.
 */
class OnchainSecretsGuardTest {

    private val knownKey1 = "0x0000000000000000000000000000000000000000000000000000000000000001"
    private val knownKey2 = "0x0000000000000000000000000000000000000000000000000000000000000002"
    private val recorderKey = "0x" + "ab".repeat(32)
    private val curatorKey = "0x" + "cd".repeat(32)
    private val donorSecret = "donor-secret-" + "x".repeat(32)
    private val associationSecret = "association-secret-" + "y".repeat(32)

    private fun config(
        mock: Boolean,
        recorderPk: String = recorderKey,
        curatorPk: String = curatorKey,
        donorAddressSecret: String = donorSecret,
        associationAddressSecret: String = associationSecret,
    ) = OnchainConfig(
        rpcUrl = "http://localhost:8545",
        chainId = 10200L,
        registryAddress = "0x0000000000000000000000000000000000000000",
        recorderPk = recorderPk,
        curatorPk = curatorPk,
        pollingIntervalMs = 1500L,
        receiptTimeoutMs = 60000L,
        donorAddressSecret = donorAddressSecret,
        associationAddressSecret = associationAddressSecret,
        mock = mock,
        worker = OnchainConfig.WorkerConfig(enabled = false, batchSize = 10, fixedDelayMs = 5000L),
    )

    private fun guard(profiles: List<String>, cfg: OnchainConfig): OnchainSecretsGuard {
        val env = MockEnvironment()
        env.setActiveProfiles(*profiles.toTypedArray())
        return OnchainSecretsGuard(env, cfg)
    }

    /** The development fallbacks of application.yml: same public key for both roles, dev placeholders. */
    private fun baseYmlFallbacks(mock: Boolean) = config(
        mock = mock,
        recorderPk = knownKey1,
        curatorPk = knownKey1,
        donorAddressSecret = "dev-placeholder-change-in-staging",
        associationAddressSecret = "dev-placeholder-change-in-staging",
    )

    private fun refused(profiles: List<String>, cfg: OnchainConfig): String =
        assertThrows(IllegalStateException::class.java) { guard(profiles, cfg).validate() }.message!!

    @Test
    fun `prod with real distinct keys and private secrets starts, mock on or off`() {
        assertDoesNotThrow { guard(listOf("prod"), config(mock = false)).validate() }
        assertDoesNotThrow { guard(listOf("prod"), config(mock = true)).validate() }
    }

    @Test
    fun `mock off - a missing signing key is refused and named`() {
        val message = refused(listOf("prod"), config(mock = false, recorderPk = "", curatorPk = " "))
        assertTrue(message.contains("ONCHAIN_RECORDER_PK is missing"), message)
        assertTrue(message.contains("ONCHAIN_CURATOR_PK is missing"), message)
    }

    @Test
    fun `mock on - missing signing keys are tolerated while unused`() {
        assertDoesNotThrow { guard(listOf("prod"), config(mock = true, recorderPk = "", curatorPk = "")).validate() }
    }

    @Test
    fun `a known development key is refused, mock on or off`() {
        assertTrue(refused(listOf("prod"), config(mock = true, recorderPk = knownKey1)).contains("ONCHAIN_RECORDER_PK is a publicly known"))
        assertTrue(refused(listOf("prod"), config(mock = false, curatorPk = knownKey2)).contains("ONCHAIN_CURATOR_PK is a publicly known"))
        assertTrue(refused(listOf("prod"), config(mock = false, recorderPk = "0x1")).contains("ONCHAIN_RECORDER_PK is a publicly known"))
    }

    @Test
    fun `recorder and curator must be two distinct keys`() {
        val message = refused(listOf("prod"), config(mock = true, recorderPk = recorderKey, curatorPk = recorderKey.uppercase().replace("0X", "0x")))
        assertTrue(message.contains("must be two distinct keys"), message)
    }

    @Test
    fun `a missing or placeholder address-derivation secret is refused even in mock mode`() {
        val placeholder = refused(listOf("prod"), config(mock = true, associationAddressSecret = "dev-placeholder-change-in-prod"))
        assertTrue(placeholder.contains("ASSOCIATION_ADDRESS_SECRET is a development placeholder"), placeholder)
        val missing = refused(listOf("staging"), config(mock = true, donorAddressSecret = ""))
        assertTrue(missing.contains("DONOR_ADDRESS_SECRET is missing"), missing)
    }

    @Test
    fun `staging with the base yml fallbacks is refused`() {
        val message = refused(listOf("staging"), baseYmlFallbacks(mock = true))
        assertTrue(message.contains("ONCHAIN_RECORDER_PK"), message)
        assertTrue(message.contains("DONOR_ADDRESS_SECRET"), message)
        assertTrue(message.contains("ASSOCIATION_ADDRESS_SECRET"), message)
    }

    @Test
    fun `no active profile is fail-closed - the base yml fallbacks are refused`() {
        val message = refused(emptyList(), baseYmlFallbacks(mock = true))
        assertTrue(message.contains("<none>"), message)
    }

    @Test
    fun `local and test tolerate the development fallbacks`() {
        assertDoesNotThrow { guard(listOf("local"), baseYmlFallbacks(mock = false)).validate() }
        assertDoesNotThrow { guard(listOf("test"), baseYmlFallbacks(mock = false)).validate() }
    }

    @Test
    fun `a developer profile combined with a deployed one is checked`() {
        refused(listOf("local", "prod"), baseYmlFallbacks(mock = true))
        refused(listOf("test", "staging"), baseYmlFallbacks(mock = true))
    }

    @Test
    fun `the refusal names the variables, never their values`() {
        val cfg = config(mock = false, recorderPk = knownKey1, curatorPk = knownKey1, associationAddressSecret = "dev-placeholder-secret-value")
        val message = refused(listOf("prod"), cfg)
        assertFalse(message.contains(knownKey1), message)
        assertFalse(message.contains("dev-placeholder-secret-value"), message)
        assertFalse(message.contains(donorSecret), message)
    }
}
