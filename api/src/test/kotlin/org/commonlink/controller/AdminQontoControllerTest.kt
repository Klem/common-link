package org.commonlink.controller

import com.ninjasquad.springmockk.MockkBean
import io.mockk.every
import io.mockk.verify
import org.commonlink.dto.QontoConnectionResponse
import org.commonlink.dto.QontoConnectionStatus
import org.commonlink.dto.QontoWebhookStatus
import org.commonlink.exception.QontoNotConfiguredException
import org.commonlink.repository.UserRepository
import org.commonlink.security.JwtAuthenticationFilter
import org.commonlink.security.JwtService
import org.commonlink.security.SecurityConfig
import org.commonlink.security.UserDetailsServiceImpl
import org.commonlink.service.QontoConnectionService
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest
import org.springframework.context.annotation.Import
import org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user
import org.springframework.test.context.TestPropertySource
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status
import java.util.UUID

/** Role gating and contract of [AdminQontoController]: CURATOR only, ADMIN included in the refusal. */
@WebMvcTest(AdminQontoController::class)
@Import(SecurityConfig::class, JwtAuthenticationFilter::class)
@TestPropertySource(properties = [
    "app.frontend-url=http://localhost:3000",
    "app.jwt.secret=test-secret-key-must-be-at-least-32-chars!!",
])
class AdminQontoControllerTest {

    @Autowired private lateinit var mockMvc: MockMvc

    @MockkBean private lateinit var connectionService: QontoConnectionService
    @MockkBean private lateinit var jwtService: JwtService
    @MockkBean private lateinit var userDetailsService: UserDetailsServiceImpl
    @MockkBean private lateinit var userRepository: UserRepository

    private val curatorId = UUID.fromString("00000000-0000-0000-0000-0000000000c1")

    private val notConnected = QontoConnectionResponse(
        status = QontoConnectionStatus.NOT_CONNECTED,
        connectedAt = null,
        connectedByEmail = null,
        lastRefreshAt = null,
        brokenAt = null,
        grantedScopes = emptyList(),
        missingScopes = listOf("webhook"),
        webhook = QontoWebhookStatus.ABSENT,
        webhookSubscribedAt = null,
        demoMode = false,
        organizationId = null,
        organizationLegalName = null,
    )

    @Test
    fun `401 without JWT`() {
        mockMvc.perform(get("/api/admin/qonto/connection")).andExpect(status().isUnauthorized)
        mockMvc.perform(post("/api/admin/qonto/connection/authorize")).andExpect(status().isUnauthorized)
    }

    @Test
    fun `403 for ASSOCIATION, DONOR, COMPLIANCE_OFFICER and ADMIN`() {
        listOf("ASSOCIATION", "DONOR", "COMPLIANCE_OFFICER", "ADMIN").forEach { role ->
            mockMvc.perform(get("/api/admin/qonto/connection").with(user(curatorId.toString()).roles(role)))
                .andExpect(status().isForbidden)
            mockMvc.perform(post("/api/admin/qonto/connection/authorize").with(user(curatorId.toString()).roles(role)))
                .andExpect(status().isForbidden)
        }
    }

    @Test
    fun `GET connection - 200 for a curator`() {
        every { connectionService.status() } returns notConnected

        mockMvc.perform(get("/api/admin/qonto/connection").with(user(curatorId.toString()).roles("CURATOR")))
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.status").value("NOT_CONNECTED"))
            .andExpect(jsonPath("$.webhook").value("ABSENT"))
            .andExpect(jsonPath("$.missingScopes[0]").value("webhook"))
    }

    @Test
    fun `GET connection - the connected organization id and legal name are returned`() {
        every { connectionService.status() } returns notConnected.copy(
            status = QontoConnectionStatus.ACTIVE,
            organizationId = "cb47875a-9b12-416e-aa9a-265b9dfaeee7",
            organizationLegalName = "CommonLink SAS",
        )

        mockMvc.perform(get("/api/admin/qonto/connection").with(user(curatorId.toString()).roles("CURATOR")))
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.organizationId").value("cb47875a-9b12-416e-aa9a-265b9dfaeee7"))
            .andExpect(jsonPath("$.organizationLegalName").value("CommonLink SAS"))
    }

    @Test
    fun `POST authorize - the state is issued for the curator of the JWT`() {
        every { connectionService.authorizationUrl(curatorId) } returns "https://oauth.example/auth?state=s"

        mockMvc.perform(post("/api/admin/qonto/connection/authorize").with(user(curatorId.toString()).roles("CURATOR")))
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.authorizationUrl").value("https://oauth.example/auth?state=s"))
        verify { connectionService.authorizationUrl(curatorId) }
    }

    @Test
    fun `POST authorize - 503 QONTO_NOT_CONFIGURED`() {
        every { connectionService.authorizationUrl(any()) } throws QontoNotConfiguredException()

        mockMvc.perform(post("/api/admin/qonto/connection/authorize").with(user(curatorId.toString()).roles("CURATOR")))
            .andExpect(status().isServiceUnavailable)
            .andExpect(jsonPath("$.code").value("QONTO_NOT_CONFIGURED"))
    }
}
