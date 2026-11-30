package org.commonlink.controller

import com.ninjasquad.springmockk.MockkBean
import io.mockk.every
import io.mockk.verify
import org.commonlink.dto.PayoutDto
import org.commonlink.dto.PayoutProofDto
import org.commonlink.dto.PayoutSummaryDto
import org.commonlink.entity.PayoutBlockingReason
import org.commonlink.entity.PayoutKind
import org.commonlink.entity.PayoutStatus
import org.commonlink.exception.ConflictException
import org.commonlink.exception.FundsNotAvailableException
import org.commonlink.exception.NotFoundException
import org.commonlink.exception.PayoutProofErrorCode
import org.commonlink.exception.PayoutProofException
import org.commonlink.repository.UserRepository
import org.commonlink.security.JwtAuthenticationFilter
import org.commonlink.security.JwtService
import org.commonlink.security.SecurityConfig
import org.commonlink.security.UserDetailsServiceImpl
import org.commonlink.service.PayoutProofFile
import org.commonlink.service.PayoutProofService
import org.commonlink.service.PayoutService
import org.hamcrest.Matchers.containsString
import org.hamcrest.Matchers.nullValue
import org.hamcrest.Matchers.startsWith
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest
import org.springframework.context.annotation.Import
import org.springframework.data.domain.PageImpl
import org.springframework.http.HttpHeaders
import org.springframework.http.HttpMethod
import org.springframework.http.MediaType
import org.springframework.mock.web.MockMultipartFile
import org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user
import org.springframework.test.context.TestPropertySource
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.content
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.header
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status
import org.springframework.web.multipart.MaxUploadSizeExceededException
import java.math.BigDecimal
import java.time.Instant
import java.time.LocalDate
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
    @MockkBean private lateinit var payoutProofService: PayoutProofService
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

    // ── EXP-2: payout proof ─────────────────────────────────────────────────

    private val proofUrl = "/api/campaigns/$campaignId/payments/$payoutId/proof"
    private val pdf = MockMultipartFile("file", "facture.pdf", "application/pdf", "%PDF-1.4 test".toByteArray())

    private fun putProof() = multipart(HttpMethod.PUT, proofUrl)

    @Test
    fun `PUT proof - 401 without JWT`() {
        mockMvc.perform(putProof().param("reference", "FAC-1")).andExpect(status().isUnauthorized)
    }

    @Test
    fun `PUT proof - 403 for DONOR role`() {
        mockMvc.perform(putProof().param("reference", "FAC-1").with(user("donor-user").roles("DONOR")))
            .andExpect(status().isForbidden)
    }

    @Test
    fun `GET proof file - 403 for DONOR role`() {
        mockMvc.perform(get("$proofUrl/file").with(user("donor-user").roles("DONOR")))
            .andExpect(status().isForbidden)
    }

    @Test
    fun `PUT proof - 200 returns the payout with its proof, date parsed and fields passed through`() {
        val proof = PayoutProofDto(LocalDate.of(2026, 11, 20), "FAC-1", "facture.pdf", hasFile = true)
        every {
            payoutProofService.saveProof(campaignId, payoutId, assocId, LocalDate.of(2026, 11, 20), "FAC-1", any(), false)
        } returns sampleDto.copy(status = PayoutStatus.CONFIRMED, proof = proof)

        mockMvc.perform(
            putProof().file(pdf).param("date", "2026-11-20").param("reference", "FAC-1")
                .with(user(assocId.toString()).roles("ASSOCIATION"))
        )
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.proof.date").value("2026-11-20"))
            .andExpect(jsonPath("$.proof.reference").value("FAC-1"))
            .andExpect(jsonPath("$.proof.fileName").value("facture.pdf"))
            .andExpect(jsonPath("$.proof.hasFile").value(true))
        verify {
            payoutProofService.saveProof(
                campaignId, payoutId, assocId, any(), any(), match { it.originalFilename == "facture.pdf" }, false,
            )
        }
    }

    @Test
    fun `PUT proof - empty date binds to null, no file is passed as null, proof null when deleted`() {
        every { payoutProofService.saveProof(campaignId, payoutId, assocId, null, "", null, false) } returns
            sampleDto.copy(status = PayoutStatus.CONFIRMED, proof = null)

        mockMvc.perform(
            putProof().param("date", "").param("reference", "")
                .with(user(assocId.toString()).roles("ASSOCIATION"))
        )
            .andExpect(status().isOk)
            // Serialised as `"proof": null` (no NON_NULL inclusion), not omitted: value() fails on an absent path.
            .andExpect(jsonPath("$.proof").value(nullValue()))
    }

    @Test
    fun `PUT proof - removeFile=true reaches the service, without a file part`() {
        val proof = PayoutProofDto(LocalDate.of(2026, 11, 20), "FAC-1", null, hasFile = false)
        every { payoutProofService.saveProof(campaignId, payoutId, assocId, LocalDate.of(2026, 11, 20), "FAC-1", null, true) } returns
            sampleDto.copy(status = PayoutStatus.CONFIRMED, proof = proof)

        mockMvc.perform(
            putProof().param("date", "2026-11-20").param("reference", "FAC-1").param("removeFile", "true")
                .with(user(assocId.toString()).roles("ASSOCIATION"))
        )
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.proof.hasFile").value(false))
            .andExpect(jsonPath("$.proof.fileName").value(nullValue()))
    }

    @Test
    fun `PUT proof - 400 when removeFile is not a boolean`() {
        mockMvc.perform(
            putProof().param("removeFile", "maybe").with(user(assocId.toString()).roles("ASSOCIATION"))
        ).andExpect(status().isBadRequest)
        verify(exactly = 0) { payoutProofService.saveProof(any(), any(), any(), any(), any(), any(), any()) }
    }

    @Test
    fun `PUT proof - 422 with code PROOF_REMOVE_AND_REPLACE_FILE when removeFile comes with a file`() {
        every { payoutProofService.saveProof(any(), any(), any(), any(), any(), any(), true) } throws
            PayoutProofException(PayoutProofErrorCode.PROOF_REMOVE_AND_REPLACE_FILE, "A new proof file cannot be sent")

        mockMvc.perform(
            putProof().file(pdf).param("removeFile", "true").with(user(assocId.toString()).roles("ASSOCIATION"))
        )
            .andExpect(status().isUnprocessableEntity)
            .andExpect(jsonPath("$.code").value("PROOF_REMOVE_AND_REPLACE_FILE"))
    }

    @Test
    fun `PUT proof - 400 on an unparseable date`() {
        mockMvc.perform(
            putProof().param("date", "20/11/2026").with(user(assocId.toString()).roles("ASSOCIATION"))
        ).andExpect(status().isBadRequest)
        verify(exactly = 0) { payoutProofService.saveProof(any(), any(), any(), any(), any(), any(), any()) }
    }

    @Test
    fun `PUT proof - 422 with code PROOF_FILE_REJECTED when the service refuses the file`() {
        every { payoutProofService.saveProof(any(), any(), any(), any(), any(), any(), any()) } throws
            PayoutProofException(PayoutProofErrorCode.PROOF_FILE_REJECTED, "The proof file must be a PDF, JPEG or PNG")

        mockMvc.perform(
            putProof().file(MockMultipartFile("file", "a.txt", "text/plain", "hello".toByteArray()))
                .with(user(assocId.toString()).roles("ASSOCIATION"))
        )
            .andExpect(status().isUnprocessableEntity)
            .andExpect(jsonPath("$.code").value("PROOF_FILE_REJECTED"))
    }

    @Test
    fun `PUT proof - 422 with code PROOF_REFERENCE_TOO_LONG when the service refuses the reference`() {
        every { payoutProofService.saveProof(any(), any(), any(), any(), any(), any(), any()) } throws
            PayoutProofException(PayoutProofErrorCode.PROOF_REFERENCE_TOO_LONG, "The reference exceeds 100 characters")

        mockMvc.perform(
            putProof().param("reference", "x".repeat(101)).with(user(assocId.toString()).roles("ASSOCIATION"))
        )
            .andExpect(status().isUnprocessableEntity)
            .andExpect(jsonPath("$.code").value("PROOF_REFERENCE_TOO_LONG"))
    }

    /**
     * Mapping only: MockMvc never parses a multipart body, so the 10 MB limit itself cannot fire here — the exception
     * the multipart resolver throws is simulated. [PayoutProofHttpTest] proves the real limit through Tomcat.
     */
    @Test
    fun `PUT proof - 413 when the multipart limit is exceeded`() {
        every { payoutProofService.saveProof(any(), any(), any(), any(), any(), any(), any()) } throws
            MaxUploadSizeExceededException(10L * 1024 * 1024)

        mockMvc.perform(
            putProof().file(MockMultipartFile("file", "big.pdf", "application/pdf", ByteArray(16)))
                .with(user(assocId.toString()).roles("ASSOCIATION"))
        ).andExpect(status().isPayloadTooLarge)
    }

    @Test
    fun `PUT proof - 404 when the payout is not the association's`() {
        every { payoutProofService.saveProof(any(), any(), any(), any(), any(), any(), any()) } throws NotFoundException("Payout not found")

        mockMvc.perform(putProof().param("reference", "FAC-1").with(user(assocId.toString()).roles("ASSOCIATION")))
            .andExpect(status().isNotFound)
    }

    @Test
    fun `PUT proof - 409 when the payout is not CONFIRMED`() {
        every { payoutProofService.saveProof(any(), any(), any(), any(), any(), any(), any()) } throws ConflictException("PENDING")

        mockMvc.perform(putProof().param("reference", "FAC-1").with(user(assocId.toString()).roles("ASSOCIATION")))
            .andExpect(status().isConflict)
    }

    @Test
    fun `GET proof file - streams the file as a UTF-8 attachment`() {
        val bytes = "%PDF-1.4 test".toByteArray()
        every { payoutProofService.downloadFile(campaignId, payoutId, assocId) } returns
            PayoutProofFile("facture œuvre.pdf", "application/pdf", bytes)

        mockMvc.perform(get("$proofUrl/file").with(user(assocId.toString()).roles("ASSOCIATION")))
            .andExpect(status().isOk)
            .andExpect(header().string(HttpHeaders.CONTENT_TYPE, "application/pdf"))
            .andExpect(header().string(HttpHeaders.CONTENT_DISPOSITION, startsWith("attachment;")))
            .andExpect(header().string(HttpHeaders.CONTENT_DISPOSITION, containsString("filename*=UTF-8''facture%20%C5%93uvre.pdf")))
            .andExpect(content().bytes(bytes))
    }

    @Test
    fun `GET proof file - 404 when there is no proof file`() {
        every { payoutProofService.downloadFile(any(), any(), any()) } throws NotFoundException("No proof file")

        mockMvc.perform(get("$proofUrl/file").with(user(assocId.toString()).roles("ASSOCIATION")))
            .andExpect(status().isNotFound)
    }
}
