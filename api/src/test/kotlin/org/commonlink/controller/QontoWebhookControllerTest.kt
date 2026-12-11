package org.commonlink.controller

import com.ninjasquad.springmockk.MockkBean
import io.mockk.every
import io.mockk.slot
import io.mockk.verify
import org.commonlink.repository.UserRepository
import org.commonlink.security.JwtAuthenticationFilter
import org.commonlink.security.JwtService
import org.commonlink.security.SecurityConfig
import org.commonlink.security.UserDetailsServiceImpl
import org.commonlink.service.DirectDebitMandateWebhookService
import org.commonlink.service.QontoWebhookOutcome
import org.commonlink.service.TechnicalAlertKind
import org.commonlink.service.TechnicalAlertService
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest
import org.springframework.context.annotation.Import
import org.springframework.http.MediaType
import org.springframework.test.context.TestPropertySource
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status

/**
 * [QontoWebhookController]: public (no JWT), the raw bytes and the `X-Qonto-Signature` header handed over unchanged,
 * 401 on a rejected signature, 200 for anything handled or ignored, 500 when processing fails (Qonto then retries).
 */
@WebMvcTest(QontoWebhookController::class)
@Import(SecurityConfig::class, JwtAuthenticationFilter::class)
@TestPropertySource(properties = [
    "app.frontend-url=http://localhost:3000",
    "app.jwt.secret=test-secret-key-must-be-at-least-32-chars!!",
])
class QontoWebhookControllerTest {

    @Autowired private lateinit var mockMvc: MockMvc

    @MockkBean private lateinit var webhookService: DirectDebitMandateWebhookService
    @MockkBean(relaxed = true) private lateinit var technicalAlerts: TechnicalAlertService
    @MockkBean private lateinit var jwtService: JwtService
    @MockkBean private lateinit var userDetailsService: UserDetailsServiceImpl
    @MockkBean private lateinit var userRepository: UserRepository

    private val path = "/api/public/webhooks/qonto/events"
    private val body = """{"type":"v1/sepa-direct-debit-mandates","data":{"event":"accepted","id":"q-1"}}"""
    private val signature = "t=1764845700,v1=abc"

    private fun deliver(header: String? = signature) = post(path).contentType(MediaType.APPLICATION_JSON).content(body)
        .also { request -> header?.let { request.header("X-Qonto-Signature", it) } }

    @Test
    fun `a handled webhook gets 200 without authentication, raw bytes and signature handed over`() {
        val received = slot<ByteArray>()
        every { webhookService.receive(capture(received), signature) } returns QontoWebhookOutcome.MANDATE

        mockMvc.perform(deliver()).andExpect(status().isOk)

        assertArrayEquals(body.toByteArray(), received.captured)
        verify(exactly = 0) { technicalAlerts.reportFailure(any(), any(), any(), any()) }
    }

    @Test
    fun `an ignored webhook also gets 200`() {
        every { webhookService.receive(any(), any()) } returns QontoWebhookOutcome.IGNORED

        mockMvc.perform(deliver()).andExpect(status().isOk)
    }

    @Test
    fun `a rejected signature gets 401, an absent header is passed as null`() {
        every { webhookService.receive(any(), any()) } returns QontoWebhookOutcome.REJECTED

        mockMvc.perform(deliver()).andExpect(status().isUnauthorized)
        mockMvc.perform(deliver(header = null)).andExpect(status().isUnauthorized)

        verify { webhookService.receive(any(), null) }
    }

    @Test
    fun `a processing failure gets 500 so that Qonto retries, with a technical alert`() {
        every { webhookService.receive(any(), any()) } throws IllegalStateException("database down")

        mockMvc.perform(deliver()).andExpect(status().isInternalServerError)

        verify {
            technicalAlerts.reportFailure(TechnicalAlertKind.WEBHOOK_PROCESSING_FAILURE, "POST", path, any())
        }
    }
}
