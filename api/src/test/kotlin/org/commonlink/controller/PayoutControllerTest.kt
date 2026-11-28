package org.commonlink.controller

import com.ninjasquad.springmockk.MockkBean
import io.mockk.every
import org.commonlink.dto.PayoutDto
import org.commonlink.dto.PayoutSummaryDto
import org.commonlink.entity.PayoutBlockingReason
import org.commonlink.entity.PayoutKind
import org.commonlink.entity.PayoutStatus
import org.commonlink.exception.ConflictException
import org.commonlink.exception.FundsNotAvailableException
import org.commonlink.exception.NotFoundException
import org.commonlink.repository.UserRepository
import org.commonlink.security.JwtAuthenticationFilter
import org.commonlink.security.JwtService
import org.commonlink.security.SecurityConfig
import org.commonlink.security.UserDetailsServiceImpl
import org.commonlink.service.PayoutService
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest
import org.springframework.context.annotation.Import
import org.springframework.data.domain.PageImpl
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
import java.util.UUID

@WebMvcTest(PayoutController::class)
@Import(SecurityConfig::class, JwtAuthenticationFilter::class)
@TestPropertySource(properties = [
    "app.frontend-url=http://localhost:3000",
    "app.jwt.secret=test-secret-key-must-be-at-least-32-chars!!"
])
class PayoutControllerTest {

    @Autowired private lateinit var mockMvc: MockMvc

    @MockkBean private lateinit var payoutService: PayoutService
    @MockkBean private lateinit var jwtService: JwtService
    @MockkBean private lateinit var userDetailsService: UserDetailsServiceImpl
    @MockkBean private lateinit var userRepository: UserRepository

    private val assocId    = UUID.fromString("00000000-0000-0000-0000-000000000001")
    private val campaignId = UUID.fromString("00000000-0000-0000-0000-000000000002")
    private val payeeId    = UUID.fromString("00000000-0000-0000-0000-000000000003")
    private val ibanId     = UUID.fromString("00000000-0000-0000-0000-000000000004")
    private val payoutId   = UUID.fromString("00000000-0000-0000-0000-000000000005")

    private val sampleDto = PayoutDto(
        id = payoutId, campaignId = campaignId, payeeId = payeeId, payeeName = "École Kaolack",
        payeeIbanId = ibanId, ibanValue = "FR7630006000011234567890189",
        amount = BigDecimal("500"), kind = PayoutKind.EXPENSE, typeCode = "606-mat",
        publicRef = UUID.fromString("9b2c4f1e-0000-4000-8000-000000000001"),
        label = "Achat matériel pédagogique", status = PayoutStatus.PENDING,
        createdAt = Instant.now(), confirmedAt = null, onchainJobId = null,
    )

    @Test
    fun `POST create returns 201`() {
        every { payoutService.create(any(), any(), any()) } returns sampleDto

        val body = """{"payeeId":"$payeeId","payeeIbanId":"$ibanId","amount":500.00,"kind":"EXPENSE","typeCode":"606-mat","label":"Achat matériel pédagogique"}"""
        mockMvc.perform(
            post("/api/campaigns/$campaignId/payments")
                .with(user(assocId.toString()).roles("ASSOCIATION"))
                .contentType(MediaType.APPLICATION_JSON)
                .content(body)
        )
            .andExpect(status().isCreated)
            .andExpect(jsonPath("$.status").value("PENDING"))
            .andExpect(jsonPath("$.amount").value(500.0))
    }

    @Test
    fun `POST create returns 422 when label is too short`() {
        val body = """{"payeeId":"$payeeId","payeeIbanId":"$ibanId","amount":500.00,"kind":"EXPENSE","typeCode":"606-mat","label":"ab"}"""
        mockMvc.perform(
            post("/api/campaigns/$campaignId/payments")
                .with(user(assocId.toString()).roles("ASSOCIATION"))
                .contentType(MediaType.APPLICATION_JSON)
                .content(body)
        ).andExpect(status().isUnprocessableEntity)
    }

    @Test
    fun `POST create returns 404 when campaign not found`() {
        every { payoutService.create(any(), any(), any()) } throws NotFoundException("Campaign not found")

        val body = """{"payeeId":"$payeeId","payeeIbanId":"$ibanId","amount":500.00,"kind":"EXPENSE","typeCode":"606-mat","label":"Achat matériel pédago"}"""
        mockMvc.perform(
            post("/api/campaigns/$campaignId/payments")
                .with(user(assocId.toString()).roles("ASSOCIATION"))
                .contentType(MediaType.APPLICATION_JSON)
                .content(body)
        ).andExpect(status().isNotFound)
    }

    @Test
    fun `POST confirm returns 200`() {
        every { payoutService.confirm(campaignId, payoutId, any()) } returns sampleDto.copy(status = PayoutStatus.CONFIRMED)

        mockMvc.perform(
            post("/api/campaigns/$campaignId/payments/$payoutId/confirm")
                .with(user(assocId.toString()).roles("ASSOCIATION"))
        )
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.status").value("CONFIRMED"))
    }

    @Test
    fun `POST confirm returns 409 when already confirmed`() {
        every { payoutService.confirm(any(), any(), any()) } throws ConflictException("Already confirmed")

        mockMvc.perform(
            post("/api/campaigns/$campaignId/payments/$payoutId/confirm")
                .with(user(assocId.toString()).roles("ASSOCIATION"))
        ).andExpect(status().isConflict)
    }

    @Test
    fun `POST cancel returns 200`() {
        every { payoutService.cancel(campaignId, payoutId, any()) } returns sampleDto.copy(status = PayoutStatus.CANCELLED)

        mockMvc.perform(
            post("/api/campaigns/$campaignId/payments/$payoutId/cancel")
                .with(user(assocId.toString()).roles("ASSOCIATION"))
        )
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.status").value("CANCELLED"))
    }

    @Test
    fun `POST cancel returns 409 when a transfer is in progress`() {
        every { payoutService.cancel(any(), any(), any()) } throws ConflictException("Transfer in progress")

        mockMvc.perform(
            post("/api/campaigns/$campaignId/payments/$payoutId/cancel")
                .with(user(assocId.toString()).roles("ASSOCIATION"))
        ).andExpect(status().isConflict)
    }

    @Test
    fun `GET list returns 200 with page`() {
        every { payoutService.list(any(), any(), any()) } returns PageImpl(listOf(sampleDto))

        mockMvc.perform(
            get("/api/campaigns/$campaignId/payments")
                .with(user(assocId.toString()).roles("ASSOCIATION"))
        )
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.content[0].id").value(payoutId.toString()))
    }

    @Test
    fun `GET single returns 200`() {
        every { payoutService.get(campaignId, payoutId, any()) } returns sampleDto

        mockMvc.perform(
            get("/api/campaigns/$campaignId/payments/$payoutId")
                .with(user(assocId.toString()).roles("ASSOCIATION"))
        )
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.id").value(payoutId.toString()))
    }

    @Test
    fun `GET single returns 404 when not found`() {
        every { payoutService.get(any(), any(), any()) } throws NotFoundException("not found")

        mockMvc.perform(
            get("/api/campaigns/$campaignId/payments/$payoutId")
                .with(user(assocId.toString()).roles("ASSOCIATION"))
        ).andExpect(status().isNotFound)
    }

    @Test
    fun `GET summary returns 200`() {
        val summary = PayoutSummaryDto(
            confirmedAmount = BigDecimal("1000"), confirmedCount = 2L,
            pendingAmount = BigDecimal("200"), txTotal = 5L, txConfirmed = 2L,
            availableBalance = BigDecimal("4000"), paymentsEnabled = true,
        )
        every { payoutService.getSummary(campaignId, any()) } returns summary

        mockMvc.perform(
            get("/api/campaigns/$campaignId/payments/summary")
                .with(user(assocId.toString()).roles("ASSOCIATION"))
        )
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.availableBalance").value(4000.0))
    }

    @Test
    fun `GET blocking-reasons returns 200 with reasons`() {
        every { payoutService.computeBlockingReasons(campaignId, ibanId, BigDecimal("500.00"), any(), any()) } returns
            listOf(PayoutBlockingReason.IBAN_NOT_VERIFIED)

        mockMvc.perform(
            get("/api/campaigns/$campaignId/payments/blocking-reasons")
                .param("payeeIbanId", ibanId.toString())
                .param("amount", "500.00")
                .with(user(assocId.toString()).roles("ASSOCIATION"))
        )
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.reasons[0]").value("IBAN_NOT_VERIFIED"))
    }

    // ── FD2-01: coded FUNDS_NOT_AVAILABLE refusal ─────────────────────────────

    @Test
    fun `POST create returns 409 FUNDS_NOT_AVAILABLE with the disbursable amount`() {
        every { payoutService.create(any(), any(), any()) } throws
            FundsNotAvailableException(BigDecimal("42.50"), BigDecimal("371.00"), BigDecimal("40.00"))

        val body = """{"payeeId":"$payeeId","payeeIbanId":"$ibanId","amount":500.00,"kind":"EXPENSE","typeCode":"606-mat","label":"Achat matériel pédagogique"}"""
        mockMvc.perform(
            post("/api/campaigns/$campaignId/payments")
                .with(user(assocId.toString()).roles("ASSOCIATION"))
                .contentType(MediaType.APPLICATION_JSON)
                .content(body)
        )
            .andExpect(status().isConflict)
            .andExpect(jsonPath("$.code").value("FUNDS_NOT_AVAILABLE"))
            .andExpect(jsonPath("$.disbursable").value(42.5))
            .andExpect(jsonPath("$.inTransit").value(371.0))
            .andExpect(jsonPath("$.atProvider").value(40.0))
    }

    @Test
    fun `POST create returns a plain 409 without code for other blocking reasons`() {
        every { payoutService.create(any(), any(), any()) } throws
            ConflictException("Payout blocked: INSUFFICIENT_BALANCE, DESCRIPTION_TOO_SHORT")

        val body = """{"payeeId":"$payeeId","payeeIbanId":"$ibanId","amount":500.00,"kind":"EXPENSE","typeCode":"606-mat","label":"Achat matériel pédagogique"}"""
        mockMvc.perform(
            post("/api/campaigns/$campaignId/payments")
                .with(user(assocId.toString()).roles("ASSOCIATION"))
                .contentType(MediaType.APPLICATION_JSON)
                .content(body)
        )
            .andExpect(status().isConflict)
            .andExpect(jsonPath("$.code").doesNotExist())
    }

    @Test
    fun `POST confirm returns 409 FUNDS_NOT_AVAILABLE with the disbursable amount`() {
        every { payoutService.confirm(any(), any(), any()) } throws FundsNotAvailableException(BigDecimal.ZERO)

        mockMvc.perform(
            post("/api/campaigns/$campaignId/payments/$payoutId/confirm")
                .with(user(assocId.toString()).roles("ASSOCIATION"))
        )
            .andExpect(status().isConflict)
            .andExpect(jsonPath("$.code").value("FUNDS_NOT_AVAILABLE"))
            .andExpect(jsonPath("$.disbursable").value(0))
    }
}
