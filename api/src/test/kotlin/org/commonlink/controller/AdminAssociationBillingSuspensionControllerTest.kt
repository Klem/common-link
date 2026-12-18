package org.commonlink.controller

import com.ninjasquad.springmockk.MockkBean
import io.mockk.every
import io.mockk.verify
import org.commonlink.dto.AdminBillingSuspensionDto
import org.commonlink.exception.BillingSuspensionConflictException
import org.commonlink.exception.BillingSuspensionErrorCode
import org.commonlink.exception.BillingSuspensionUnprocessableException
import org.commonlink.exception.NotFoundException
import org.commonlink.repository.UserRepository
import org.commonlink.security.JwtAuthenticationFilter
import org.commonlink.security.JwtService
import org.commonlink.security.SecurityConfig
import org.commonlink.security.UserDetailsServiceImpl
import org.commonlink.service.BillingSuspensionService
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest
import org.springframework.context.annotation.Import
import org.springframework.http.MediaType
import org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user
import org.springframework.test.context.TestPropertySource
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status
import java.time.Instant
import java.time.LocalDate
import java.util.UUID

/**
 * [AdminAssociationBillingSuspensionController] (billing sprint part 2, point 4, F9; formal notice of 17/12/2026): role
 * gating (401, 403), the curator taken from the JWT, the reason mirrored from the curator card (required, non-blank, at
 * most 500 characters → 422), the formal notice date of the suspension (required → 422, malformed → 400, its 422 codes),
 * the lifting's body without it, 404 for an unknown association, the 409 codes, and the shapes returned.
 */
@WebMvcTest(AdminAssociationBillingSuspensionController::class)
@Import(SecurityConfig::class, JwtAuthenticationFilter::class)
@TestPropertySource(properties = [
    "app.frontend-url=http://localhost:3000",
    "app.jwt.secret=test-secret-key-must-be-at-least-32-chars!!"
])
class AdminAssociationBillingSuspensionControllerTest {

    @Autowired
    private lateinit var mockMvc: MockMvc

    @MockkBean private lateinit var service: BillingSuspensionService
    @MockkBean private lateinit var jwtService: JwtService
    @MockkBean private lateinit var userDetailsService: UserDetailsServiceImpl
    @MockkBean private lateinit var userRepository: UserRepository

    private val associationId = UUID.fromString("00000000-0000-0000-0000-000000000001")
    private val curatorId = UUID.fromString("00000000-0000-0000-0000-000000000009")
    private val base = "/api/admin/associations/$associationId/billing/suspension"
    private val curator = user(curatorId.toString()).roles("CURATOR")
    private val suspendedAt = Instant.parse("2027-02-01T09:00:00Z")
    private val noticeOn = LocalDate.of(2027, 1, 12)

    private fun suspended() =
        AdminBillingSuspensionDto(true, suspendedAt, "curator@commonlink.org", "Facture de janvier impayée", true, noticeOn)
    private fun notSuspended() = AdminBillingSuspensionDto(false, null, null, null, true)

    /** A suspension body: [reason] (absent when null) and the formal notice date (absent when null). */
    private fun MockHttpServletRequestBuilder.suspendBody(reason: String?, notice: String? = noticeOn.toString()): MockHttpServletRequestBuilder {
        val fields = listOfNotNull(reason?.let { "\"reason\":\"$it\"" }, notice?.let { "\"formalNoticeSentOn\":\"$it\"" })
        return contentType(MediaType.APPLICATION_JSON).content(fields.joinToString(",", "{", "}"))
    }

    /** A lifting body: [reason] only (absent when null). */
    private fun MockHttpServletRequestBuilder.reason(reason: String?): MockHttpServletRequestBuilder =
        contentType(MediaType.APPLICATION_JSON).content(if (reason == null) "{}" else """{"reason":"$reason"}""")

    @Test
    fun `401 without JWT on every route, service never called`() {
        mockMvc.perform(get(base)).andExpect(status().isUnauthorized)
        mockMvc.perform(post(base).suspendBody("motif")).andExpect(status().isUnauthorized)
        mockMvc.perform(delete(base).reason("motif")).andExpect(status().isUnauthorized)
        verify(exactly = 0) { service.state(any()) }
        verify(exactly = 0) { service.suspend(any(), any(), any(), any()) }
        verify(exactly = 0) { service.lift(any(), any(), any()) }
    }

    @Test
    fun `403 for the ASSOCIATION, DONOR and COMPLIANCE_OFFICER roles, service never called`() {
        listOf("ASSOCIATION", "DONOR", "COMPLIANCE_OFFICER").forEach { role ->
            mockMvc.perform(get(base).with(user("x").roles(role))).andExpect(status().isForbidden)
            mockMvc.perform(post(base).suspendBody("motif").with(user("x").roles(role))).andExpect(status().isForbidden)
            mockMvc.perform(delete(base).reason("motif").with(user("x").roles(role))).andExpect(status().isForbidden)
        }
        verify(exactly = 0) { service.state(any()) }
        verify(exactly = 0) { service.suspend(any(), any(), any(), any()) }
        verify(exactly = 0) { service.lift(any(), any(), any()) }
    }

    @Test
    fun `state - 200 with the suspension and its formal notice date, 404 for an unknown association, 400 for a malformed id`() {
        every { service.state(associationId) } returns suspended()
        mockMvc.perform(get(base).with(curator))
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.suspended").value(true))
            .andExpect(jsonPath("$.suspendedAt").exists())
            .andExpect(jsonPath("$.suspendedByEmail").value("curator@commonlink.org"))
            .andExpect(jsonPath("$.reason").value("Facture de janvier impayée"))
            .andExpect(jsonPath("$.hasInvoiceToPayByTransfer").value(true))
            .andExpect(jsonPath("$.formalNoticeSentOn").value("2027-01-12"))

        every { service.state(associationId) } throws NotFoundException("Association not found")
        mockMvc.perform(get(base).with(curator)).andExpect(status().isNotFound)

        mockMvc.perform(get("/api/admin/associations/not-a-uuid/billing/suspension").with(curator)).andExpect(status().isBadRequest)
    }

    @Test
    fun `suspend - 200 for a CURATOR and an ADMIN, the curator taken from the JWT, the reason and the notice date passed as sent`() {
        every { service.suspend(associationId, "Facture impayée", noticeOn, curatorId) } returns suspended()

        mockMvc.perform(post(base).suspendBody("Facture impayée").with(curator))
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.suspended").value(true))
            .andExpect(jsonPath("$.formalNoticeSentOn").value("2027-01-12"))
        mockMvc.perform(post(base).suspendBody("Facture impayée").with(user(curatorId.toString()).roles("ADMIN")))
            .andExpect(status().isOk)

        verify(exactly = 2) { service.suspend(associationId, "Facture impayée", noticeOn, curatorId) }
    }

    @Test
    fun `suspend and lift - 422 for a missing, blank or too long reason, service never called`() {
        val tooLong = "x".repeat(BillingSuspensionService.REASON_MAX_LENGTH + 1)
        listOf(null, "", "   ", tooLong).forEach { reason ->
            mockMvc.perform(post(base).suspendBody(reason).with(curator)).andExpect(status().isUnprocessableContent)
            mockMvc.perform(delete(base).reason(reason).with(curator)).andExpect(status().isUnprocessableContent)
        }
        verify(exactly = 0) { service.suspend(any(), any(), any(), any()) }
        verify(exactly = 0) { service.lift(any(), any(), any()) }
    }

    @Test
    fun `suspend - 422 without the formal notice date, 400 for a malformed one, service never called - the lifting needs none`() {
        mockMvc.perform(post(base).suspendBody("motif", notice = null).with(curator)).andExpect(status().isUnprocessableContent)
        mockMvc.perform(post(base).suspendBody("motif", notice = "12/01/2027").with(curator)).andExpect(status().isBadRequest)
        verify(exactly = 0) { service.suspend(any(), any(), any(), any()) }

        every { service.lift(associationId, "motif", curatorId) } returns notSuspended()
        mockMvc.perform(delete(base).reason("motif").with(curator)).andExpect(status().isOk)
    }

    @Test
    fun `suspend - 422 with the formal notice codes of the service`() {
        listOf(BillingSuspensionErrorCode.BILLING_FORMAL_NOTICE_IN_FUTURE, BillingSuspensionErrorCode.BILLING_FORMAL_NOTICE_TOO_RECENT).forEach { code ->
            every { service.suspend(associationId, "motif", noticeOn, curatorId) } throws BillingSuspensionUnprocessableException(code, "refused")
            mockMvc.perform(post(base).suspendBody("motif").with(curator))
                .andExpect(status().isUnprocessableContent)
                .andExpect(jsonPath("$.code").value(code.name))
        }
    }

    @Test
    fun `suspend - a reason of exactly 500 characters is accepted`() {
        val longest = "x".repeat(BillingSuspensionService.REASON_MAX_LENGTH)
        every { service.suspend(associationId, longest, noticeOn, curatorId) } returns suspended()
        mockMvc.perform(post(base).suspendBody(longest).with(curator)).andExpect(status().isOk)
    }

    @Test
    fun `suspend - 409 with each code, 404 for an unknown association, 400 without a body`() {
        listOf(BillingSuspensionErrorCode.BILLING_NOTHING_TO_PAY_BY_TRANSFER, BillingSuspensionErrorCode.BILLING_ALREADY_SUSPENDED).forEach { code ->
            every { service.suspend(associationId, "motif", noticeOn, curatorId) } throws BillingSuspensionConflictException(code, "refused")
            mockMvc.perform(post(base).suspendBody("motif").with(curator))
                .andExpect(status().isConflict)
                .andExpect(jsonPath("$.code").value(code.name))
        }

        every { service.suspend(associationId, "motif", noticeOn, curatorId) } throws NotFoundException("Association not found")
        mockMvc.perform(post(base).suspendBody("motif").with(curator)).andExpect(status().isNotFound)

        mockMvc.perform(post(base).with(curator)).andExpect(status().isBadRequest)
    }

    @Test
    fun `lift - 200 not suspended any more, 409 BILLING_NOT_SUSPENDED, 404 for an unknown association`() {
        every { service.lift(associationId, "Échéancier accepté", curatorId) } returns notSuspended()
        mockMvc.perform(delete(base).reason("Échéancier accepté").with(curator))
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.suspended").value(false))
            .andExpect(jsonPath("$.suspendedAt").doesNotExist())
            .andExpect(jsonPath("$.formalNoticeSentOn").doesNotExist())

        every { service.lift(associationId, "motif", curatorId) } throws
            BillingSuspensionConflictException(BillingSuspensionErrorCode.BILLING_NOT_SUSPENDED, "refused")
        mockMvc.perform(delete(base).reason("motif").with(curator))
            .andExpect(status().isConflict)
            .andExpect(jsonPath("$.code").value("BILLING_NOT_SUSPENDED"))

        every { service.lift(associationId, "motif", curatorId) } throws NotFoundException("Association not found")
        mockMvc.perform(delete(base).reason("motif").with(curator)).andExpect(status().isNotFound)
    }
}
