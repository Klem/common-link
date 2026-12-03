package org.commonlink.config

import io.mockk.every
import io.mockk.mockk
import org.junit.jupiter.api.Assertions.assertDoesNotThrow
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test
import org.springframework.core.env.Environment

/** [QontoMockGuard]: demo mode and sandbox staging token are refused under the `prod` profile only. */
class QontoMockGuardTest {

    private fun guard(profiles: Array<String>, mock: Boolean = false, stagingToken: String = ""): QontoMockGuard {
        val env = mockk<Environment>()
        every { env.activeProfiles } returns profiles
        return QontoMockGuard(QontoProperties(mock = mock, stagingToken = stagingToken), env)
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
}
