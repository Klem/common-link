package org.commonlink.config

import io.mockk.every
import io.mockk.mockk
import org.junit.jupiter.api.Assertions.assertDoesNotThrow
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test
import org.springframework.core.env.Environment

/**
 * [QontoMockGuard]: demo mode and sandbox staging token are refused under the `prod` profile only; a blank expected
 * organization id or a blank receiving bank account id is refused under `staging` and `prod`, only warned about
 * elsewhere.
 */
class QontoMockGuardTest {

    private fun guard(
        profiles: Array<String>,
        mock: Boolean = false,
        stagingToken: String = "",
        expectedOrganizationId: String = "cb47875a-9b12-416e-aa9a-265b9dfaeee7",
        bankAccountId: String = "0190b5e4-8a10-7c3c-a1e2-1b0a2e3f4a5b",
    ): QontoMockGuard {
        val env = mockk<Environment>()
        every { env.activeProfiles } returns profiles
        return QontoMockGuard(
            QontoProperties(
                mock = mock,
                stagingToken = stagingToken,
                expectedOrganizationId = expectedOrganizationId,
                bankAccountId = bankAccountId,
            ),
            env,
        )
    }

    @Test
    fun `refuses the demo mode under prod`() {
        assertThrows(IllegalStateException::class.java) { guard(arrayOf("prod"), mock = true).check() }
    }

    @Test
    fun `refuses a staging token under prod`() {
        assertThrows(IllegalStateException::class.java) { guard(arrayOf("prod"), stagingToken = "tok").check() }
    }

    @Test
    fun `accepts a plain prod setting, and demo mode with a staging token elsewhere`() {
        assertDoesNotThrow { guard(arrayOf("prod")).check() }
        assertDoesNotThrow { guard(arrayOf("staging"), mock = true, stagingToken = "tok").check() }
        assertDoesNotThrow { guard(arrayOf("local"), mock = true).check() }
    }

    @Test
    fun `refuses a blank expected organization id under prod and staging, accepts it locally and in tests`() {
        assertThrows(IllegalStateException::class.java) { guard(arrayOf("prod"), expectedOrganizationId = "").check() }
        assertThrows(IllegalStateException::class.java) { guard(arrayOf("staging"), expectedOrganizationId = " ").check() }
        assertDoesNotThrow { guard(arrayOf("local"), expectedOrganizationId = "").check() }
        assertDoesNotThrow { guard(arrayOf("test"), expectedOrganizationId = "").check() }
    }

    @Test
    fun `refuses a blank receiving bank account id under prod and staging, accepts it locally and in tests`() {
        assertThrows(IllegalStateException::class.java) { guard(arrayOf("prod"), bankAccountId = "").check() }
        assertThrows(IllegalStateException::class.java) { guard(arrayOf("staging"), bankAccountId = "  ").check() }
        assertDoesNotThrow { guard(arrayOf("local"), bankAccountId = "").check() }
        assertDoesNotThrow { guard(arrayOf("test"), bankAccountId = "").check() }
    }
}
