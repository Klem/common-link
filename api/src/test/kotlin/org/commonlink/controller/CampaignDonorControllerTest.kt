package org.commonlink.controller

import com.ninjasquad.springmockk.MockkBean
import io.mockk.every
import io.mockk.verify
import org.commonlink.dto.CampaignDonorDto
import org.commonlink.dto.CampaignDonorSort
import org.commonlink.dto.DonationDto
import org.commonlink.exception.NotFoundException
import org.commonlink.repository.UserRepository
import org.commonlink.security.JwtAuthenticationFilter
import org.commonlink.security.JwtService
import org.commonlink.security.SecurityConfig
import org.commonlink.security.UserDetailsServiceImpl
import org.commonlink.service.CampaignDonorCsv
import org.commonlink.service.DonorAggregateService
import org.hamcrest.Matchers.containsString
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest
import org.springframework.context.annotation.Import
import org.springframework.data.domain.PageImpl
import org.springframework.data.domain.Sort
import org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user
import org.springframework.test.context.TestPropertySource
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.content
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.header
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status
import java.math.BigDecimal
import java.time.Instant
import java.util.UUID

@WebMvcTest(CampaignDonorController::class)
@Import(SecurityConfig::class, JwtAuthenticationFilter::class)
@TestPropertySource(properties = [
    "app.frontend-url=http://localhost:3000",
    "app.jwt.secret=test-secret-key-must-be-at-least-32-chars!!"
])
class CampaignDonorControllerTest {

    @Autowired private lateinit var mockMvc: MockMvc

    @MockkBean private lateinit var donorAggregateService: DonorAggregateService
    @MockkBean private lateinit var jwtService: JwtService
    @MockkBean private lateinit var userDetailsService: UserDetailsServiceImpl
    @MockkBean private lateinit var userRepository: UserRepository

    private val assocId    = UUID.fromString("00000000-0000-0000-0000-000000000001")
    private val campaignId = UUID.fromString("00000000-0000-0000-0000-000000000002")
    private val donorId    = UUID.fromString("00000000-0000-0000-0000-000000000003")
    private val donationId = UUID.fromString("00000000-0000-0000-0000-000000000004")

    private val sampleDonorDto = CampaignDonorDto(
        donorId       = donorId,
        displayName   = "Marie Dupont",
        totalAmount   = BigDecimal("150.00"),
        txCount       = 2L,
        lastDonationAt = Instant.now(),
    )

    private val anonymousDonorDto = CampaignDonorDto(
        donorId       = UUID.randomUUID(),
        displayName   = "Anonyme",
        totalAmount   = BigDecimal("50.00"),
        txCount       = 1L,
        lastDonationAt = Instant.now(),
    )

    private val sampleDonationDto = DonationDto(
        id          = donationId,
        amount      = BigDecimal("75.00"),
        providerRef = "mollie:tr_abc123",
        confirmedAt = Instant.now(),
        createdAt   = Instant.now(),
        onChain     = true,
    )

    @BeforeEach
    fun stubAverage() {
        every { donorAggregateService.averageDonorAmount(any(), any()) } returns BigDecimal("141.67")
    }

    @Test
    fun `GET donors returns 200 with page and the campaign-wide average`() {
        every { donorAggregateService.listDonors(campaignId, assocId, null, CampaignDonorSort.AMOUNT, Sort.Direction.DESC, 0, 20) } returns
            PageImpl(listOf(sampleDonorDto))

        mockMvc.perform(
            get("/api/campaigns/$campaignId/donors")
                .with(user(assocId.toString()).roles("ASSOCIATION"))
        )
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.content[0].donorId").value(donorId.toString()))
            .andExpect(jsonPath("$.content[0].displayName").value("Marie Dupont"))
            .andExpect(jsonPath("$.content[0].totalAmount").value(150.0))
            .andExpect(jsonPath("$.totalElements").value(1))
            .andExpect(jsonPath("$.totalPages").value(1))
            .andExpect(jsonPath("$.last").value(true))
            .andExpect(jsonPath("$.averageAmount").value(141.67))
        verify { donorAggregateService.averageDonorAmount(campaignId, assocId) }
    }

    @Test
    fun `GET donors — averageAmount is null for a campaign without donor`() {
        every { donorAggregateService.listDonors(any(), any(), any(), any(), any(), any(), any()) } returns PageImpl(emptyList())
        every { donorAggregateService.averageDonorAmount(campaignId, assocId) } returns null

        mockMvc.perform(
            get("/api/campaigns/$campaignId/donors")
                .with(user(assocId.toString()).roles("ASSOCIATION"))
        )
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.averageAmount").doesNotExist())
    }

    // ── CSV export ─────────────────────────────────────────────────────────

    @Test
    fun `GET donors export — 401 without JWT, 403 for a donor or a curator`() {
        mockMvc.perform(get("/api/campaigns/$campaignId/donors/export")).andExpect(status().isUnauthorized)
        mockMvc.perform(get("/api/campaigns/$campaignId/donors/export").with(user("d").roles("DONOR")))
            .andExpect(status().isForbidden)
        mockMvc.perform(get("/api/campaigns/$campaignId/donors/export").with(user("c").roles("CURATOR")))
            .andExpect(status().isForbidden)
        verify(exactly = 0) { donorAggregateService.exportDonorsCsv(any(), any(), any(), any()) }
    }

    @Test
    fun `GET donors export returns the CSV as a UTF-8 attachment in the requested order`() {
        val bytes = "﻿\"Nom\"\r\n".toByteArray(Charsets.UTF_8)
        every {
            donorAggregateService.exportDonorsCsv(campaignId, assocId, CampaignDonorSort.NAME, Sort.Direction.ASC)
        } returns CampaignDonorCsv("donateurs-école.csv", bytes)

        mockMvc.perform(
            get("/api/campaigns/$campaignId/donors/export?sort=name&direction=ASC")
                .with(user(assocId.toString()).roles("ASSOCIATION"))
        )
            .andExpect(status().isOk)
            .andExpect(content().bytes(bytes))
            .andExpect(header().string("Content-Type", "text/csv;charset=UTF-8"))
            .andExpect(header().string("Content-Disposition", containsString("attachment")))
            .andExpect(header().string("Content-Disposition", containsString("filename*=UTF-8''donateurs-%C3%A9cole.csv")))
    }

    @Test
    fun `GET donors export defaults to amount descending`() {
        every {
            donorAggregateService.exportDonorsCsv(campaignId, assocId, CampaignDonorSort.AMOUNT, Sort.Direction.DESC)
        } returns CampaignDonorCsv("donateurs-camp.csv", byteArrayOf())

        mockMvc.perform(
            get("/api/campaigns/$campaignId/donors/export")
                .with(user(assocId.toString()).roles("ASSOCIATION"))
        ).andExpect(status().isOk)
    }

    @Test
    fun `GET donors export — an unknown sort or direction is 400 and never reaches the service`() {
        listOf("sort=label", "direction=up").forEach { query ->
            mockMvc.perform(
                get("/api/campaigns/$campaignId/donors/export?$query")
                    .with(user(assocId.toString()).roles("ASSOCIATION"))
            ).andExpect(status().isBadRequest)
        }
        verify(exactly = 0) { donorAggregateService.exportDonorsCsv(any(), any(), any(), any()) }
    }

    @Test
    fun `GET donors export — 404 for a campaign of another association`() {
        every { donorAggregateService.exportDonorsCsv(any(), any(), any(), any()) } throws
            NotFoundException("Campaign not found")

        mockMvc.perform(
            get("/api/campaigns/$campaignId/donors/export")
                .with(user(assocId.toString()).roles("ASSOCIATION"))
        ).andExpect(status().isNotFound)
    }

    @Test
    fun `GET donors with search passes search param to service`() {
        every { donorAggregateService.listDonors(campaignId, assocId, "Marie", CampaignDonorSort.AMOUNT, Sort.Direction.DESC, 0, 20) } returns
            PageImpl(listOf(sampleDonorDto))

        mockMvc.perform(
            get("/api/campaigns/$campaignId/donors?search=Marie")
                .with(user(assocId.toString()).roles("ASSOCIATION"))
        )
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.content[0].displayName").value("Marie Dupont"))
    }

    @Test
    fun `GET donors passes sort and direction params to service`() {
        every { donorAggregateService.listDonors(campaignId, assocId, null, CampaignDonorSort.NAME, Sort.Direction.ASC, 1, 12) } returns
            PageImpl(listOf(sampleDonorDto))

        mockMvc.perform(
            get("/api/campaigns/$campaignId/donors?sort=NAME&direction=Asc&page=1&size=12")
                .with(user(assocId.toString()).roles("ASSOCIATION"))
        )
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.content[0].displayName").value("Marie Dupont"))
    }

    @Test
    fun `GET donors — an unknown sort or direction is 400 and never reaches the service`() {
        listOf("sort=label", "sort=amount%0A", "direction=sideways", "direction=up").forEach { query ->
            mockMvc.perform(
                get("/api/campaigns/$campaignId/donors?$query")
                    .with(user(assocId.toString()).roles("ASSOCIATION"))
            ).andExpect(status().isBadRequest)
        }
        verify(exactly = 0) { donorAggregateService.listDonors(any(), any(), any(), any(), any(), any(), any()) }
    }

    @Test
    fun `GET donors — page or size out of range is 400`() {
        every { donorAggregateService.listDonors(any(), any(), any(), any(), any(), any(), any()) } throws
            IllegalArgumentException("size must be between 1 and 100")

        mockMvc.perform(
            get("/api/campaigns/$campaignId/donors?size=101")
                .with(user(assocId.toString()).roles("ASSOCIATION"))
        ).andExpect(status().isBadRequest)
        mockMvc.perform(
            get("/api/campaigns/$campaignId/donors?page=x")
                .with(user(assocId.toString()).roles("ASSOCIATION"))
        ).andExpect(status().isBadRequest)
    }

    @Test
    fun `GET donors — anonymous donor exposes donorId but displayName is Anonyme`() {
        every { donorAggregateService.listDonors(any(), any(), any(), any(), any(), any(), any()) } returns
            PageImpl(listOf(anonymousDonorDto))

        mockMvc.perform(
            get("/api/campaigns/$campaignId/donors")
                .with(user(assocId.toString()).roles("ASSOCIATION"))
        )
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.content[0].displayName").value("Anonyme"))
            .andExpect(jsonPath("$.content[0].donorId").exists())
    }

    @Test
    fun `GET donors returns 404 when campaign not found`() {
        every { donorAggregateService.listDonors(any(), any(), any(), any(), any(), any(), any()) } throws
            NotFoundException("Campaign not found")

        mockMvc.perform(
            get("/api/campaigns/$campaignId/donors")
                .with(user(assocId.toString()).roles("ASSOCIATION"))
        ).andExpect(status().isNotFound)
    }

    @Test
    fun `GET donor donations returns 200 with page`() {
        every { donorAggregateService.listDonorDonations(campaignId, donorId, assocId, 0, 20) } returns
            PageImpl(listOf(sampleDonationDto))

        mockMvc.perform(
            get("/api/campaigns/$campaignId/donors/$donorId/donations")
                .with(user(assocId.toString()).roles("ASSOCIATION"))
        )
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.content[0].id").value(donationId.toString()))
            .andExpect(jsonPath("$.content[0].amount").value(75.0))
            .andExpect(jsonPath("$.content[0].onChain").value(true))
    }

    @Test
    fun `GET donor donations returns 404 when campaign not found`() {
        every { donorAggregateService.listDonorDonations(any(), any(), any(), any(), any()) } throws
            NotFoundException("Campaign not found")

        mockMvc.perform(
            get("/api/campaigns/$campaignId/donors/$donorId/donations")
                .with(user(assocId.toString()).roles("ASSOCIATION"))
        ).andExpect(status().isNotFound)
    }

    @Test
    fun `GET donation returns 200`() {
        every { donorAggregateService.getDonation(campaignId, donationId, assocId) } returns sampleDonationDto

        mockMvc.perform(
            get("/api/campaigns/$campaignId/donations/$donationId")
                .with(user(assocId.toString()).roles("ASSOCIATION"))
        )
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.id").value(donationId.toString()))
            .andExpect(jsonPath("$.providerRef").value("mollie:tr_abc123"))
    }

    @Test
    fun `GET donation returns 404 when not found`() {
        every { donorAggregateService.getDonation(any(), any(), any()) } throws
            NotFoundException("Donation not found")

        mockMvc.perform(
            get("/api/campaigns/$campaignId/donations/$donationId")
                .with(user(assocId.toString()).roles("ASSOCIATION"))
        ).andExpect(status().isNotFound)
    }
}
