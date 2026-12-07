package org.commonlink.controller

import com.ninjasquad.springmockk.MockkBean
import io.mockk.every
import io.mockk.verify
import org.commonlink.exception.QontoOAuthStateInvalidException
import org.commonlink.exception.QontoUnauthorizedException
import org.commonlink.exception.QontoWrongOrganizationException
import org.commonlink.repository.UserRepository
import org.commonlink.security.JwtAuthenticationFilter
import org.commonlink.security.JwtService
import org.commonlink.security.SecurityConfig
import org.commonlink.security.UserDetailsServiceImpl
import org.commonlink.service.QontoConnectionService
import org.commonlink.service.QontoWebhookSubscriptionOutcome
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest
import org.springframework.context.annotation.Import
import org.springframework.test.context.TestPropertySource
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.redirectedUrl
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status

/** Public OAuth callback of "Connecter Qonto": always a 302 to the curator page, no JWT needed. */
@WebMvcTest(QontoOAuthCallbackController::class)
@Import(SecurityConfig::class, JwtAuthenticationFilter::class)
@TestPropertySource(properties = [
    "app.frontend-url=http://localhost:3000",
    "app.jwt.secret=test-secret-key-must-be-at-least-32-chars!!",
    "app.qonto.redirect-base-url=https://front.example",
])
class QontoOAuthCallbackControllerTest {

    @Autowired private lateinit var mockMvc: MockMvc

    @MockkBean private lateinit var connectionService: QontoConnectionService
    @MockkBean private lateinit var jwtService: JwtService
    @MockkBean private lateinit var userDetailsService: UserDetailsServiceImpl
    @MockkBean private lateinit var userRepository: UserRepository

    private val base = "https://front.example/admin/qonto"

    @Test
    fun `success - connected, with the webhook outcome`() {
        every { connectionService.handleCallback("c", "s") } returns QontoWebhookSubscriptionOutcome.SUBSCRIBED

        mockMvc.perform(get("/api/public/webhooks/qonto").param("code", "c").param("state", "s"))
            .andExpect(status().isFound)
            .andExpect(redirectedUrl("$base?qonto=connected&webhook=subscribed"))
    }

    @Test
    fun `webhook not configured or failed is reported`() {
        every { connectionService.handleCallback("c", "s") } returns QontoWebhookSubscriptionOutcome.FAILED

        mockMvc.perform(get("/api/public/webhooks/qonto").param("code", "c").param("state", "s"))
            .andExpect(redirectedUrl("$base?qonto=connected&webhook=failed"))
    }

    @Test
    fun `denied by the curator - nothing exchanged`() {
        mockMvc.perform(get("/api/public/webhooks/qonto").param("error", "access_denied").param("state", "s"))
            .andExpect(status().isFound)
            .andExpect(redirectedUrl("$base?qonto=error&reason=denied"))
        verify(exactly = 0) { connectionService.handleCallback(any(), any()) }
    }

    @Test
    fun `missing code or state`() {
        mockMvc.perform(get("/api/public/webhooks/qonto").param("code", "c"))
            .andExpect(redirectedUrl("$base?qonto=error&reason=missing-params"))
    }

    @Test
    fun `invalid state`() {
        every { connectionService.handleCallback(any(), any()) } throws QontoOAuthStateInvalidException("Unknown Qonto OAuth state")

        mockMvc.perform(get("/api/public/webhooks/qonto").param("code", "c").param("state", "s"))
            .andExpect(redirectedUrl("$base?qonto=error&reason=state-invalid"))
    }

    @Test
    fun `wrong organization - refused, the received organization id sent to the curator page`() {
        every { connectionService.handleCallback(any(), any()) } throws
            QontoWrongOrganizationException("0b5a1f0e-1111-4222-8333-444455556666")

        mockMvc.perform(get("/api/public/webhooks/qonto").param("code", "c").param("state", "s"))
            .andExpect(status().isFound)
            .andExpect(redirectedUrl("$base?qonto=error&reason=wrong-organization&organization=0b5a1f0e-1111-4222-8333-444455556666"))
    }

    @Test
    fun `wrong organization - no id from Qonto means no organization parameter, odd characters are dropped`() {
        every { connectionService.handleCallback("c", "s") } throws QontoWrongOrganizationException(null)
        every { connectionService.handleCallback("c2", "s") } throws QontoWrongOrganizationException("ab&x=<1>")

        mockMvc.perform(get("/api/public/webhooks/qonto").param("code", "c").param("state", "s"))
            .andExpect(redirectedUrl("$base?qonto=error&reason=wrong-organization"))
        mockMvc.perform(get("/api/public/webhooks/qonto").param("code", "c2").param("state", "s"))
            .andExpect(redirectedUrl("$base?qonto=error&reason=wrong-organization&organization=abx1"))
    }

    @Test
    fun `code refused by Qonto`() {
        every { connectionService.handleCallback(any(), any()) } throws QontoUnauthorizedException("token authorization_code", 400, "invalid_grant")

        mockMvc.perform(get("/api/public/webhooks/qonto").param("code", "c").param("state", "s"))
            .andExpect(redirectedUrl("$base?qonto=error&reason=exchange-failed"))
    }
}
