package org.commonlink.controller

import com.ninjasquad.springmockk.MockkBean
import io.mockk.every
import io.mockk.verify
import org.commonlink.dto.AdminBillingContestDto
import org.commonlink.dto.AdminBillingInvoiceDto
import org.commonlink.dto.BillingContestResultDto
import org.commonlink.entity.BillingInvoiceSettlement
import org.commonlink.entity.BillingInvoiceStatus
import org.commonlink.exception.BillingContestConflictException
import org.commonlink.exception.BillingContestErrorCode
import org.commonlink.exception.BillingContestUnprocessableException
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
import org.springframework.http.MediaType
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
 * [AdminAssociationBillingController] (billing sprint F6, plan F; history of the contestations, 17/12/2026): role gating
 * (401, 403), the curator taken from the JWT, 404 for an invoice of another association, the 409 codes, the 422 of each
 * body rule, and the shapes returned.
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

    private val sentOn = LocalDate.of(2027, 1, 7)
    private val answer = "Montant vérifié"

    /** `POST …/contest` with [body]. */
    private fun contest(body: String = """{"messageSentOn":"2027-01-07"}""") =
        post("$base/$invoiceId/contest").contentType(MediaType.APPLICATION_JSON).content(body)

    /** `POST …/resume` with [body]. */
    private fun resume(body: String = """{"answer":"$answer"}""") =
        post("$base/$invoiceId/resume").contentType(MediaType.APPLICATION_JSON).content(body)

    private fun dto(contestedAt: Instant? = null, contests: List<AdminBillingContestDto> = emptyList()) = AdminBillingInvoiceDto(
        id = invoiceId, number = "F-2027-001", periodMonth = "2026-12", totalAmount = BigDecimal("96.00"),
        status = BillingInvoiceStatus.SENT, settlementProblem = null, transferReason = null, presentation = 1,
        announcedSettlement = BillingInvoiceSettlement.DIRECT_DEBIT, announcedSettlementDate = LocalDate.of(2027, 1, 15),
        paidAt = null, contestedAt = contestedAt, lastDebitStatus = null, lastDebitCollectionDate = null,
        toPayByTransfer = false, toPayByTransferSince = null, contests = contests,
    )

    @Test
    fun `401 without JWT on every route, service never called`() {
        mockMvc.perform(get(base)).andExpect(status().isUnauthorized)
        mockMvc.perform(contest()).andExpect(status().isUnauthorized)
        mockMvc.perform(resume()).andExpect(status().isUnauthorized)
        verify(exactly = 0) { service.contest(any(), any(), any(), any()) }
        verify(exactly = 0) { service.lift(any(), any(), any(), any()) }
    }

    @Test
    fun `403 for the ASSOCIATION and DONOR roles, service never called`() {
        listOf("ASSOCIATION", "DONOR").forEach { role ->
            mockMvc.perform(get(base).with(user("x").roles(role))).andExpect(status().isForbidden)
            mockMvc.perform(contest().with(user("x").roles(role))).andExpect(status().isForbidden)
            mockMvc.perform(resume().with(user("x").roles(role))).andExpect(status().isForbidden)
        }
        verify(exactly = 0) { service.list(any()) }
        verify(exactly = 0) { service.contest(any(), any(), any(), any()) }
        verify(exactly = 0) { service.lift(any(), any(), any(), any()) }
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
            .andExpect(jsonPath("$[0].contests").isArray)
            .andExpect(jsonPath("$[0].contests").isEmpty)

        every { service.list(associationId) } throws NotFoundException("Association not found")
        mockMvc.perform(get(base).with(curator)).andExpect(status().isNotFound)
    }

    @Test
    fun `list - the contestations of an invoice, the one in force with null lifting fields`() {
        val lifted = AdminBillingContestDto(
            messageSentOn = sentOn, contestedAt = Instant.parse("2027-01-08T10:00:00Z"), contestedByEmail = "c1@example.com",
            liftedAt = Instant.parse("2027-01-12T10:00:00Z"), liftedByEmail = "c2@example.com", answer = answer,
            acknowledgeBy = LocalDate.of(2027, 1, 19), answerBy = LocalDate.of(2027, 3, 7),
        )
        val inForce = lifted.copy(contestedAt = Instant.parse("2027-02-01T10:00:00Z"), liftedAt = null, liftedByEmail = null, answer = null)
        every { service.list(associationId) } returns listOf(dto(contests = listOf(lifted, inForce)))

        mockMvc.perform(get(base).with(curator))
            .andExpect(status().isOk)
            .andExpect(jsonPath("$[0].contests.length()").value(2))
            .andExpect(jsonPath("$[0].contests[0].messageSentOn").value("2027-01-07"))
            .andExpect(jsonPath("$[0].contests[0].contestedAt").value("2027-01-08T10:00:00Z"))
            .andExpect(jsonPath("$[0].contests[0].contestedByEmail").value("c1@example.com"))
            .andExpect(jsonPath("$[0].contests[0].liftedAt").value("2027-01-12T10:00:00Z"))
            .andExpect(jsonPath("$[0].contests[0].liftedByEmail").value("c2@example.com"))
            .andExpect(jsonPath("$[0].contests[0].answer").value(answer))
            .andExpect(jsonPath("$[0].contests[0].acknowledgeBy").value("2027-01-19"))
            .andExpect(jsonPath("$[0].contests[0].answerBy").value("2027-03-07"))
            .andExpect(jsonPath("$[0].contests[1].liftedAt").value(null as Any?))
            .andExpect(jsonPath("$[0].contests[1].answer").value(null as Any?))
    }

    @Test
    fun `contest - 200 for an ADMIN as well, the curator taken from the JWT`() {
        every { service.contest(associationId, invoiceId, sentOn, curatorId) } returns
            BillingContestResultDto(dto(contestedAt = Instant.parse("2027-01-08T10:00:00Z")), debitAlreadySent = true)

        mockMvc.perform(contest().with(curator))
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.debitAlreadySent").value(true))
            .andExpect(jsonPath("$.invoice.contestedAt").exists())
        mockMvc.perform(contest().with(user(curatorId.toString()).roles("ADMIN")))
            .andExpect(status().isOk)

        verify(exactly = 2) { service.contest(associationId, invoiceId, sentOn, curatorId) }
    }

    @Test
    fun `contest - 422 without a message date, 422 BILLING_CONTEST_MESSAGE_IN_FUTURE, 400 for a malformed date or no body`() {
        listOf("{}", """{"messageSentOn":null}""").forEach { body ->
            mockMvc.perform(contest(body).with(curator)).andExpect(status().`is`(422))
        }
        mockMvc.perform(contest("""{"messageSentOn":"07/01/2027"}""").with(curator)).andExpect(status().isBadRequest)
        mockMvc.perform(post("$base/$invoiceId/contest").with(curator)).andExpect(status().isBadRequest)
        verify(exactly = 0) { service.contest(any(), any(), any(), any()) }

        every { service.contest(associationId, invoiceId, sentOn, curatorId) } throws
            BillingContestUnprocessableException(BillingContestErrorCode.BILLING_CONTEST_MESSAGE_IN_FUTURE, "refused")
        mockMvc.perform(contest().with(curator))
            .andExpect(status().`is`(422))
            .andExpect(jsonPath("$.code").value("BILLING_CONTEST_MESSAGE_IN_FUTURE"))
    }

    @Test
    fun `contest - 404 for an invoice of another association, 409 with each code, 400 for a malformed id`() {
        every { service.contest(associationId, invoiceId, sentOn, curatorId) } throws NotFoundException("Billing invoice not found")
        mockMvc.perform(contest().with(curator)).andExpect(status().isNotFound)

        listOf(BillingContestErrorCode.BILLING_INVOICE_NOT_CONTESTABLE, BillingContestErrorCode.BILLING_INVOICE_ALREADY_CONTESTED).forEach { code ->
            every { service.contest(associationId, invoiceId, sentOn, curatorId) } throws BillingContestConflictException(code, "refused")
            mockMvc.perform(contest().with(curator))
                .andExpect(status().isConflict)
                .andExpect(jsonPath("$.code").value(code.name))
        }

        mockMvc.perform(
            post("$base/not-a-uuid/contest").contentType(MediaType.APPLICATION_JSON).content("""{"messageSentOn":"2027-01-07"}""").with(curator),
        ).andExpect(status().isBadRequest)
    }

    @Test
    fun `resume - 200 with the invoice, 409 BILLING_INVOICE_NOT_CONTESTED`() {
        every { service.lift(associationId, invoiceId, answer, curatorId) } returns dto()
        mockMvc.perform(resume().with(curator))
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.id").value(invoiceId.toString()))

        every { service.lift(associationId, invoiceId, answer, curatorId) } throws
            BillingContestConflictException(BillingContestErrorCode.BILLING_INVOICE_NOT_CONTESTED, "refused")
        mockMvc.perform(resume().with(curator))
            .andExpect(status().isConflict)
            .andExpect(jsonPath("$.code").value("BILLING_INVOICE_NOT_CONTESTED"))
    }

    @Test
    fun `resume - 422 for a missing, blank or too long answer, 500 characters accepted`() {
        listOf("{}", """{"answer":null}""", """{"answer":"   "}""", """{"answer":"${"x".repeat(501)}"}""").forEach { body ->
            mockMvc.perform(resume(body).with(curator)).andExpect(status().`is`(422))
        }
        verify(exactly = 0) { service.lift(any(), any(), any(), any()) }

        val longest = "x".repeat(500)
        every { service.lift(associationId, invoiceId, longest, curatorId) } returns dto()
        mockMvc.perform(resume("""{"answer":"$longest"}""").with(curator)).andExpect(status().isOk)
    }
}
