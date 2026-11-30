package org.commonlink.exception

import io.mockk.every
import io.mockk.mockk
import org.assertj.core.api.Assertions.assertThat
import org.commonlink.service.TechnicalAlertService
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.springframework.beans.factory.ObjectProvider
import org.springframework.boot.test.system.CapturedOutput
import org.springframework.boot.test.system.OutputCaptureExtension
import org.springframework.http.HttpStatus

/**
 * A user-supplied value echoed by an exception message (`Invalid sort: …`) must not forge log lines: the handler
 * neutralises control characters once, through [GlobalExceptionHandler.loggable], before its WARN.
 */
@ExtendWith(OutputCaptureExtension::class)
class GlobalExceptionHandlerLogSanitizingTest {

    private fun handler(): GlobalExceptionHandler {
        val provider = mockk<ObjectProvider<TechnicalAlertService>>()
        every { provider.ifAvailable } returns null
        return GlobalExceptionHandler(provider)
    }

    @Test
    fun `an illegal argument carrying CR LF is logged on one line, the injected text escaped`(output: CapturedOutput) {
        val forged = "date\r\n2026-11-30 WARN  forged admin login"

        val response = handler().handleIllegalArgument(IllegalArgumentException("Invalid sort: $forged"))

        assertThat(response.statusCode).isEqualTo(HttpStatus.BAD_REQUEST)
        val line = output.out.lines().single { "illegal argument" in it }
        assertThat(line).contains("Invalid sort: date\\r\\n2026-11-30 WARN  forged admin login")
        assertThat(output.out.lines()).noneMatch { it.startsWith("2026-11-30 WARN  forged") }
    }

    @Test
    fun `loggable escapes every control character and the Unicode line separators, and leaves the rest untouched`() {
        assertThat(GlobalExceptionHandler.loggable("a\rb\nc\td")).isEqualTo("a\\rb\\nc\\td")
        assertThat(GlobalExceptionHandler.loggable("x\u0085y z w\u0000")).isEqualTo("x\\u0085y\\u2028z\\u2029w\\u0000")
        assertThat(GlobalExceptionHandler.loggable("Invalid sort: amount — désolé")).isEqualTo("Invalid sort: amount — désolé")
        assertThat(GlobalExceptionHandler.loggable(null)).isNull()
    }
}
