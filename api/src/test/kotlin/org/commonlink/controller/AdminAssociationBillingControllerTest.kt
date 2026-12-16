package org.commonlink.controller

import com.ninjasquad.springmockk.MockkBean
import io.mockk.every
import io.mockk.verify
import org.commonlink.dto.AdminBillingInvoiceDto
import org.commonlink.dto.BillingContestResultDto
import org.commonlink.entity.BillingInvoiceSettlement
import org.commonlink.entity.BillingInvoiceStatus
import org.commonlink.exception.BillingContestConflictException
import org.commonlink.exception.BillingContestErrorCode
import org.commonlink.exception.NotFoundException
import org.commonlink.repository.UserRepository
import org.commonlink.security.JwtAuthenticationFilter
import org.commonlink.security.JwtService
import org.commonlink.security.SecurityConfig
import org.commonlink.security.UserDetailsServiceImpl
import org.commonlink.service.BillingContestService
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
import java.math.BigDecimal
import java.time.Instant
import java.time.LocalDate
import java.util.UUID

/**
 * [AdminAssociationBillingController] (billing sprint F6, plan F): role gating (401, 403), the curator taken from the
 * JWT, 404 for an invoice of another association, the 409 codes, and the shapes returned.
 */
@WebMvcTest(AdminAssociationBillingController::class)
@Import(SecurityConfig::class, JwtAuthenticationFilter::class)
@TestPropertySource(properties = [
    "app.frontend-url=http://localhost:3000",
    "app.jwt.secret=test-secret-key-must-be-at-least-32-chars!!"
])
class AdminAssociationBillingControllerTest {

    @Autowired
    private lateinit var mockMvc: MockMvc

    @MockkBean private lateinit var service: BillingContestService
    @MockkBean private lateinit var jwtService: JwtService
    @MockkBean private lateinit var userDetailsService: UserDetailsServiceImpl
    @MockkBean private lateinit var userRepository: UserRepository

    private val associationId = UUID.fromString("00000000-0000-0000-0000-000000000001")
    private val invoiceId = UUID.fromString("00000000-0000-0000-0000-000000000002")
    private val curatorId = UUID.fromString("00000000-0000-0000-0000-000000000009")
    private val base = "/api/admin/associations/$associationId/billing/invoices"
    private val curator = user(curatorId.toString()).roles("CURATOR")

    private fun dto(contestedAt: Instant? = null) = AdminBillingInvoiceDto(
        id = invoiceId, number = "F-2027-001", periodMonth = "2026-12", totalAmount = BigDecimal("96.00"),
        status = BillingInvoiceStatus.SENT, settlementProblem = null, transferReason = null, presentation = 1,
        announcedSettlement = BillingInvoiceSettlement.DIRECT_DEBIT, announcedSettlementDate = LocalDate.of(2027, 1, 15),
        paidAt = null, contestedAt = contestedAt, lastDebitStatus = null, lastDebitCollectionDate = null,
        toPayByTransfer = false, toPayByTransferSince = null,
    )

    @Test
    fun `401 without JWT on every route, service never called`() {
        mockMvc.perform(get(base)).andExpect(status().isUnauthorized)
        mockMvc.perform(post("$base/$invoiceId/contest")).andExpect(status().isUnauthorized)
        mockMvc.perform(post("$base/$invoiceId/resume")).andExpect(status().isUnauthorized)
        verify(exactly = 0) { service.contest(any(), any(), any()) }
    }

    @Test
    fun `403 for the ASSOCIATION and DONOR roles, service never called`() {
        listOf("ASSOCIATION", "DONOR").forEach { role ->
            mockMvc.perform(get(base).with(user("x").roles(role))).andExpect(status().isForbidden)
            mockMvc.perform(post("$base/$invoiceId/contest").with(user("x").roles(role))).andExpect(status().isForbidden)
            mockMvc.perform(post("$base/$invoiceId/resume").with(user("x").roles(role))).andExpect(status().isForbidden)
        }
        verify(exactly = 0) { service.list(any()) }
        verify(exactly = 0) { service.contest(any(), any(), any()) }
        verify(exactly = 0) { service.lift(any(), any(), any()) }
    }

    @Test
    fun `list - 200 with the invoices, 404 for an unknown association`() {
        every { service.list(associationId) } returns listOf(dto())

        mockMvc.perform(get(base).with(curator))
            .andExpect(status().isOk)
            .andExpect(jsonPath("$[0].number").value("F-2027-001"))
            .andExpect(jsonPath("$[0].periodMonth").value("2026-12"))
            .andExpect(jsonPath("$[0].status").value("SENT"))
            .andExpect(jsonPath("$[0].presentation").value(1))
            .andExpect(jsonPath("$[0].toPayByTransfer").value(false))

        every { service.list(associationId) } throws NotFoundException("Association not found")
        mockMvc.perform(get(base).with(curator)).andExpect(status().isNotFound)
    }

    @Test
    fun `contest - 200 for an ADMIN as well, the curator taken from the JWT`() {
        every { service.contest(associationId, invoiceId, curatorId) } returns
            BillingContestResultDto(dto(contestedAt = Instant.parse("2027-01-08T10:00:00Z")), debitAlreadySent = true)

        mockMvc.perform(post("$base/$invoiceId/contest").with(curator))
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.debitAlreadySent").value(true))
            .andExpect(jsonPath("$.invoice.contestedAt").exists())
        mockMvc.perform(post("$base/$invoiceId/contest").with(user(curatorId.toString()).roles("ADMIN")))
            .andExpect(status().isOk)

        verify(exactly = 2) { service.contest(associationId, invoiceId, curatorId) }
    }

    @Test
    fun `contest - 404 for an invoice of another association, 409 with each code, 400 for a malformed id`() {
        every { service.contest(associationId, invoiceId, curatorId) } throws NotFoundException("Billing invoice not found")
        mockMvc.perform(post("$base/$invoiceId/contest").with(curator)).andExpect(status().isNotFound)

        listOf(BillingContestErrorCode.BILLING_INVOICE_NOT_CONTESTABLE, BillingContestErrorCode.BILLING_INVOICE_ALREADY_CONTESTED).forEach { code ->
            every { service.contest(associationId, invoiceId, curatorId) } throws BillingContestConflictException(code, "refused")
            mockMvc.perform(post("$base/$invoiceId/contest").with(curator))
                .andExpect(status().isConflict)
                .andExpect(jsonPath("$.code").value(code.name))
        }

        mockMvc.perform(post("$base/not-a-uuid/contest").with(curator)).andExpect(status().isBadRequest)
    }

    @Test
    fun `resume - 200 with the invoice, 409 BILLING_INVOICE_NOT_CONTESTED`() {
        every { service.lift(associationId, invoiceId, curatorId) } returns dto()
        mockMvc.perform(post("$base/$invoiceId/resume").with(curator))
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.id").value(invoiceId.toString()))

        every { service.lift(associationId, invoiceId, curatorId) } throws
            BillingContestConflictException(BillingContestErrorCode.BILLING_INVOICE_NOT_CONTESTED, "refused")
        mockMvc.perform(post("$base/$invoiceId/resume").with(curator))
            .andExpect(status().isConflict)
            .andExpect(jsonPath("$.code").value("BILLING_INVOICE_NOT_CONTESTED"))
    }
}
