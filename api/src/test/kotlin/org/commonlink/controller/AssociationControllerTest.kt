package org.commonlink.controller

import com.ninjasquad.springmockk.MockkBean
import io.mockk.every
import io.mockk.justRun
import io.mockk.slot
import io.mockk.verify
import org.commonlink.exception.UnprocessableEntityException
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.springframework.http.HttpMethod
import org.springframework.mock.web.MockMultipartFile
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart
import org.commonlink.dto.ActivityItemDto
import org.commonlink.dto.ActivityType
import org.commonlink.dto.AssociationProfileDto
import org.commonlink.entity.EmbedType
import org.commonlink.entity.LandingTheme
import org.commonlink.entity.VerificationStatus
import org.commonlink.dto.DashboardStatsDto
import org.commonlink.dto.MonthlyPointDto
import org.commonlink.repository.UserRepository
import org.commonlink.security.JwtAuthenticationFilter
import org.commonlink.security.JwtService
import org.commonlink.security.SecurityConfig
import org.commonlink.security.UserDetailsServiceImpl
import org.commonlink.dto.LandingPreviewTokenDto
import org.commonlink.dto.UpdateLandingConfigRequest
import org.commonlink.service.AssociationDashboardService
import org.commonlink.service.AssociationLandingService
import org.commonlink.service.AssociationService
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest
import org.springframework.context.annotation.Import
import org.springframework.http.MediaType
import org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user
import org.springframework.test.context.TestPropertySource
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status
import java.math.BigDecimal
import java.time.Instant
import java.util.UUID

@WebMvcTest(AssociationController::class)
@Import(SecurityConfig::class, JwtAuthenticationFilter::class)
@TestPropertySource(properties = [
    "app.frontend-url=http://localhost:3000",
    "app.jwt.secret=test-secret-key-must-be-at-least-32-chars!!"
])
class AssociationControllerTest {

    @Autowired
    private lateinit var mockMvc: MockMvc

    @MockkBean
    private lateinit var associationService: AssociationService

    @MockkBean
    private lateinit var dashboardService: AssociationDashboardService

    @MockkBean
    private lateinit var landingService: AssociationLandingService

    @MockkBean
    private lateinit var jwtService: JwtService

    @MockkBean
    private lateinit var userDetailsService: UserDetailsServiceImpl

    @MockkBean
    private lateinit var userRepository: UserRepository

    private val userId = UUID.fromString("00000000-0000-0000-0000-000000000001")
    private val profileId = UUID.fromString("00000000-0000-0000-0000-000000000002")

    private val sampleProfile = AssociationProfileDto(
        id = profileId,
        name = "Médecins Sans Frontières",
        identifier = "775707227",
        city = "Paris",
        postalCode = "75011",
        contactName = "contact@msf.fr",
        description = "Organisation humanitaire",
        siren = null,
        creationYear = null,
        contactEmail = null,
        phone = null,
        verificationStatus = VerificationStatus.UNVERIFIED,
        verificationRejectionReason = null,
        verificationSubmittedAt = null,
        verifiedAt = null,
        widgetToken = null,
        widgetDestinationCampaignId = null,
        widgetAllowedOrigin = null,
        addressLine1 = null,
        legalObject = null,
        signerName = null,
        signerRole = null,
        landingTheme = LandingTheme.DEFAULT,
        landingLogo = null,
        gtmContainerId = null,
        embedType = null,
    )

    // -------------------------------------------------------------------------
    // GET /api/association/me
    // -------------------------------------------------------------------------

    @Test
    fun `getProfile - 200 when authenticated`() {
        every { associationService.getProfile(userId) } returns sampleProfile

        mockMvc.perform(
            get("/api/association/me")
                .with(user(userId.toString()).roles("ASSOCIATION"))
        )
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.id").value(profileId.toString()))
            .andExpect(jsonPath("$.name").value("Médecins Sans Frontières"))
            .andExpect(jsonPath("$.identifier").value("775707227"))
    }

    @Test
    fun `getProfile - 401 when not authenticated`() {
        mockMvc.perform(get("/api/association/me"))
            .andExpect(status().isUnauthorized)
    }

    // -------------------------------------------------------------------------
    // PATCH /api/association/me
    // -------------------------------------------------------------------------

    @Test
    fun `updateProfile - 200 when authenticated and valid payload`() {
        val updated = sampleProfile.copy(city = "Lyon", postalCode = "69001", description = "Nouvelle description")
        every { associationService.updateProfile(userId, any()) } returns updated

        mockMvc.perform(
            patch("/api/association/me")
                .with(user(userId.toString()).roles("ASSOCIATION"))
                .contentType(MediaType.APPLICATION_JSON)
                .content("""{"city":"Lyon","postalCode":"69001","description":"Nouvelle description"}""")
        )
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.city").value("Lyon"))
            .andExpect(jsonPath("$.postalCode").value("69001"))
            .andExpect(jsonPath("$.description").value("Nouvelle description"))
    }

    /**
     * The signer identity only changes through the attested signatory endpoint. A PATCH still carrying the
     * old fields (stale frontend, replayed request) is accepted but they are dropped before the service.
     */
    @Test
    fun `updateProfile - ignores signer fields`() {
        val req = slot<org.commonlink.dto.UpdateAssociationProfileRequest>()
        every { associationService.updateProfile(userId, capture(req)) } returns sampleProfile

        mockMvc.perform(
            patch("/api/association/me")
                .with(user(userId.toString()).roles("ASSOCIATION"))
                .contentType(MediaType.APPLICATION_JSON)
                .content("""{"city":"Lyon","signerName":"Mallory","signerRole":"Président"}""")
        )
            .andExpect(status().isOk)

        assertEquals("Lyon", req.captured.city)
    }

    @Test
    fun `updateProfile - 401 when not authenticated`() {
        mockMvc.perform(
            patch("/api/association/me")
                .contentType(MediaType.APPLICATION_JSON)
                .content("""{"city":"Lyon"}""")
        )
            .andExpect(status().isUnauthorized)
    }

    @Test
    fun `updateProfile - 200 with new information fields`() {
        val updated = sampleProfile.copy(siren = "123456789", creationYear = 1901, contactEmail = "contact@msf.fr", phone = "+33 1 23 45 67 89")
        every { associationService.updateProfile(userId, any()) } returns updated

        mockMvc.perform(
            patch("/api/association/me")
                .with(user(userId.toString()).roles("ASSOCIATION"))
                .contentType(MediaType.APPLICATION_JSON)
                .content("""{"siren":"123456789","creationYear":1901,"contactEmail":"contact@msf.fr","phone":"+33 1 23 45 67 89"}""")
        )
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.siren").value("123456789"))
            .andExpect(jsonPath("$.creationYear").value(1901))
            .andExpect(jsonPath("$.contactEmail").value("contact@msf.fr"))
            .andExpect(jsonPath("$.phone").value("+33 1 23 45 67 89"))
    }

    @Test
    fun `updateProfile - 422 when SIREN format invalid`() {
        mockMvc.perform(
            patch("/api/association/me")
                .with(user(userId.toString()).roles("ASSOCIATION"))
                .contentType(MediaType.APPLICATION_JSON)
                .content("""{"siren":"INVALID"}""")
        )
            .andExpect(status().`is`(422))
    }

    @Test
    fun `updateProfile - 422 when the SIREN has letters, even 9 alphanumerics (billing sprint F2)`() {
        mockMvc.perform(
            patch("/api/association/me")
                .with(user(userId.toString()).roles("ASSOCIATION"))
                .contentType(MediaType.APPLICATION_JSON)
                .content("""{"siren":"12345678A"}""")
        )
            .andExpect(status().`is`(422))
            .andExpect(jsonPath("$.errors", org.hamcrest.Matchers.hasItem(org.hamcrest.Matchers.containsString("siren"))))
        verify(exactly = 0) { associationService.updateProfile(any(), any()) }
    }

    @Test
    fun `updateProfile - 422 with code SIREN_RNA_MISMATCH from the service`() {
        every { associationService.updateProfile(userId, any()) } throws org.commonlink.exception.AssociationSirenException(
            org.commonlink.exception.AssociationSirenErrorCode.SIREN_RNA_MISMATCH, "The SIREN does not belong to this association",
        )

        mockMvc.perform(
            patch("/api/association/me")
                .with(user(userId.toString()).roles("ASSOCIATION"))
                .contentType(MediaType.APPLICATION_JSON)
                .content("""{"siren":"404833048"}""")
        )
            .andExpect(status().`is`(422))
            .andExpect(jsonPath("$.code").value("SIREN_RNA_MISMATCH"))
    }

    @Test
    fun `updateProfile - an empty SIREN passes validation and reaches the service as a no-change`() {
        val req = slot<org.commonlink.dto.UpdateAssociationProfileRequest>()
        every { associationService.updateProfile(userId, capture(req)) } returns sampleProfile

        mockMvc.perform(
            patch("/api/association/me")
                .with(user(userId.toString()).roles("ASSOCIATION"))
                .contentType(MediaType.APPLICATION_JSON)
                .content("""{"siren":""}""")
        )
            .andExpect(status().isOk)
        assertEquals("", req.captured.siren)
    }

    @Test
    fun `updateProfile - 409 with code SIREN_ALREADY_REGISTERED from the service`() {
        every { associationService.updateProfile(userId, any()) } throws org.commonlink.exception.SirenAlreadyRegisteredException()

        mockMvc.perform(
            patch("/api/association/me")
                .with(user(userId.toString()).roles("ASSOCIATION"))
                .contentType(MediaType.APPLICATION_JSON)
                .content("""{"siren":"404833048"}""")
        )
            .andExpect(status().isConflict)
            .andExpect(jsonPath("$.code").value("SIREN_ALREADY_REGISTERED"))
    }

    @Test
    fun `updateProfile - 409 when the SIREN differs from the identifier of an association identified by its SIREN`() {
        every { associationService.updateProfile(userId, any()) } throws
            org.commonlink.exception.ConflictException("An association identified by its SIREN can only record that SIREN")

        mockMvc.perform(
            patch("/api/association/me")
                .with(user(userId.toString()).roles("ASSOCIATION"))
                .contentType(MediaType.APPLICATION_JSON)
                .content("""{"siren":"404833048"}""")
        )
            .andExpect(status().isConflict)
            .andExpect(jsonPath("$.detail").value("An association identified by its SIREN can only record that SIREN"))
            .andExpect(jsonPath("$.code").doesNotExist())
    }

    @Test
    fun `updateProfile - 422 when the city exceeds 50 characters or the address 250`() {
        listOf(
            """{"city":"${"C".repeat(51)}"}""" to "city",
            """{"addressLine1":"${"A".repeat(251)}"}""" to "addressLine1",
        ).forEach { (body, field) ->
            mockMvc.perform(
                patch("/api/association/me")
                    .with(user(userId.toString()).roles("ASSOCIATION"))
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(body)
            )
                .andExpect(status().`is`(422))
                .andExpect(jsonPath("$.errors", org.hamcrest.Matchers.hasItem(org.hamcrest.Matchers.containsString(field))))
        }
    }

    @Test
    fun `updateProfile - 400 when creation year out of range`() {
        mockMvc.perform(
            patch("/api/association/me")
                .with(user(userId.toString()).roles("ASSOCIATION"))
                .contentType(MediaType.APPLICATION_JSON)
                .content("""{"creationYear":1500}""")
        )
            .andExpect(status().`is`(422))
    }

    @Test
    fun `updateProfile - 400 when contact email invalid`() {
        mockMvc.perform(
            patch("/api/association/me")
                .with(user(userId.toString()).roles("ASSOCIATION"))
                .contentType(MediaType.APPLICATION_JSON)
                .content("""{"contactEmail":"not-an-email"}""")
        )
            .andExpect(status().`is`(422))
    }

    @Test
    fun `updateProfile - 400 when phone format invalid`() {
        mockMvc.perform(
            patch("/api/association/me")
                .with(user(userId.toString()).roles("ASSOCIATION"))
                .contentType(MediaType.APPLICATION_JSON)
                .content("""{"phone":"abc"}""")
        )
            .andExpect(status().`is`(422))
    }

    @Test
    fun `getProfile - exposes widgetToken and widgetDestinationCampaignId`() {
        val campaignId = UUID.fromString("00000000-0000-0000-0000-000000000099")
        val profileWithWidget = sampleProfile.copy(
            widgetToken = "clk_abc123",
            widgetDestinationCampaignId = campaignId,
        )
        every { associationService.getProfile(userId) } returns profileWithWidget

        mockMvc.perform(
            get("/api/association/me")
                .with(user(userId.toString()).roles("ASSOCIATION"))
        )
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.widgetToken").value("clk_abc123"))
            .andExpect(jsonPath("$.widgetDestinationCampaignId").value(campaignId.toString()))
    }

    @Test
    fun `updateProfile - accepts widgetDestinationCampaignId`() {
        val campaignId = UUID.fromString("00000000-0000-0000-0000-000000000099")
        val updated = sampleProfile.copy(widgetDestinationCampaignId = campaignId)
        every { associationService.updateProfile(userId, any()) } returns updated

        mockMvc.perform(
            patch("/api/association/me")
                .with(user(userId.toString()).roles("ASSOCIATION"))
                .contentType(MediaType.APPLICATION_JSON)
                .content("""{"widgetDestinationCampaignId":"$campaignId"}""")
        )
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.widgetDestinationCampaignId").value(campaignId.toString()))
    }

    // -------------------------------------------------------------------------
    // POST /api/association/me/widget/token
    // -------------------------------------------------------------------------

    @Test
    fun `generateWidgetToken - 200 returns clk_ token`() {
        every { associationService.generateWidgetToken(userId) } returns "clk_newtoken123"

        mockMvc.perform(
            post("/api/association/me/widget/token")
                .with(user(userId.toString()).roles("ASSOCIATION"))
        )
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.token").value("clk_newtoken123"))
    }

    @Test
    fun `generateWidgetToken - 401 when not authenticated`() {
        mockMvc.perform(post("/api/association/me/widget/token"))
            .andExpect(status().isUnauthorized)
    }

    // -------------------------------------------------------------------------
    // DELETE /api/association/me/widget/token
    // -------------------------------------------------------------------------

    @Test
    fun `deleteWidgetToken - 204 when authenticated`() {
        justRun { associationService.deleteWidgetToken(userId) }

        mockMvc.perform(
            delete("/api/association/me/widget/token")
                .with(user(userId.toString()).roles("ASSOCIATION"))
        )
            .andExpect(status().isNoContent)
    }

    @Test
    fun `deleteWidgetToken - 401 when not authenticated`() {
        mockMvc.perform(delete("/api/association/me/widget/token"))
            .andExpect(status().isUnauthorized)
    }

    // -------------------------------------------------------------------------
    // GET /api/association/dashboard
    // -------------------------------------------------------------------------

    private val sampleDashboard = DashboardStatsDto(
        totalRaisedActive = BigDecimal("1500.00"),
        activeCampaignCount = 2,
        nextMilestone = null,
        avgProgress = BigDecimal("0.3750"),
        donations6Months = listOf(
            MonthlyPointDto("2026-01", BigDecimal("500.00")),
            MonthlyPointDto("2026-02", BigDecimal("1000.00")),
        ),
        recentActivity = listOf(
            ActivityItemDto(ActivityType.DONATION, "Alice D.", BigDecimal("50.00"), Instant.now()),
        ),
    )

    @Test
    fun `getDashboard - 200 returns stats shape when authenticated`() {
        every { dashboardService.getDashboard(userId) } returns sampleDashboard

        mockMvc.perform(
            get("/api/association/dashboard")
                .with(user(userId.toString()).roles("ASSOCIATION"))
        )
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.totalRaisedActive").value(1500.00))
            .andExpect(jsonPath("$.activeCampaignCount").value(2))
            .andExpect(jsonPath("$.avgProgress").isNumber)
            .andExpect(jsonPath("$.donations6Months").isArray)
            .andExpect(jsonPath("$.donations6Months[0].month").value("2026-01"))
            .andExpect(jsonPath("$.recentActivity").isArray)
            .andExpect(jsonPath("$.recentActivity[0].type").value("DONATION"))
    }

    @Test
    fun `getDashboard - 401 when not authenticated`() {
        mockMvc.perform(get("/api/association/dashboard"))
            .andExpect(status().isUnauthorized)
    }

    // -------------------------------------------------------------------------
    // PATCH /api/association/me/landing
    // -------------------------------------------------------------------------

    @Test
    fun `updateLandingConfig - 200 returns the updated profile`() {
        val updated = sampleProfile.copy(landingTheme = LandingTheme.NATURE)
        every { landingService.updateLandingConfig(userId, any()) } returns updated

        mockMvc.perform(
            patch("/api/association/me/landing")
                .with(user(userId.toString()).roles("ASSOCIATION"))
                .contentType(MediaType.APPLICATION_JSON)
                .content("""{"theme":"NATURE"}""")
        )
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.landingTheme").value("NATURE"))
    }

    @Test
    fun `updateLandingConfig - forwards only the provided fields`() {
        val slot = slot<UpdateLandingConfigRequest>()
        every { landingService.updateLandingConfig(userId, capture(slot)) } returns sampleProfile

        mockMvc.perform(
            patch("/api/association/me/landing")
                .with(user(userId.toString()).roles("ASSOCIATION"))
                .contentType(MediaType.APPLICATION_JSON)
                .content("""{"gtmContainerId":"GTM-ABCD123"}""")
        )
            .andExpect(status().isOk)

        // Absent fields must stay null so the service leaves the stored values untouched.
        assertEquals("GTM-ABCD123", slot.captured.gtmContainerId)
        assertNull(slot.captured.theme)
    }

    @Test
    fun `updateLandingConfig - malformed GTM container ID is rejected with 422`() {
        mockMvc.perform(
            patch("/api/association/me/landing")
                .with(user(userId.toString()).roles("ASSOCIATION"))
                .contentType(MediaType.APPLICATION_JSON)
                .content("""{"gtmContainerId":"GTM-X');alert(1)//"}""")
        )
            .andExpect(status().isUnprocessableEntity)

        verify(exactly = 0) { landingService.updateLandingConfig(any(), any()) }
    }

    @Test
    fun `updateLandingConfig - blank GTM container ID is accepted (clears the field)`() {
        every { landingService.updateLandingConfig(userId, any()) } returns sampleProfile

        mockMvc.perform(
            patch("/api/association/me/landing")
                .with(user(userId.toString()).roles("ASSOCIATION"))
                .contentType(MediaType.APPLICATION_JSON)
                .content("""{"gtmContainerId":""}""")
        )
            .andExpect(status().isOk)
    }

    @Test
    fun `updateLandingConfig - 400 on unknown theme value`() {
        mockMvc.perform(
            patch("/api/association/me/landing")
                .with(user(userId.toString()).roles("ASSOCIATION"))
                .contentType(MediaType.APPLICATION_JSON)
                .content("""{"theme":"RAINBOW"}""")
        )
            .andExpect(status().isBadRequest)
    }

    @Test
    fun `updateLandingConfig - embed type is read from its lowercase wire value`() {
        val slot = slot<UpdateLandingConfigRequest>()
        every { landingService.updateLandingConfig(userId, capture(slot)) } returns
            sampleProfile.copy(embedType = EmbedType.IFRAME)

        mockMvc.perform(
            patch("/api/association/me/landing")
                .with(user(userId.toString()).roles("ASSOCIATION"))
                .contentType(MediaType.APPLICATION_JSON)
                .content("""{"embedType":"iframe"}""")
        )
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.embedType").value("iframe"))

        assertEquals(EmbedType.IFRAME, slot.captured.embedType)
    }

    @Test
    fun `updateLandingConfig - 400 on unknown embed type value`() {
        mockMvc.perform(
            patch("/api/association/me/landing")
                .with(user(userId.toString()).roles("ASSOCIATION"))
                .contentType(MediaType.APPLICATION_JSON)
                .content("""{"embedType":"popup"}""")
        )
            .andExpect(status().isBadRequest)

        verify(exactly = 0) { landingService.updateLandingConfig(any(), any()) }
    }

    @Test
    fun `updateLandingConfig - 401 when not authenticated`() {
        mockMvc.perform(
            patch("/api/association/me/landing")
                .contentType(MediaType.APPLICATION_JSON)
                .content("""{"theme":"WARM"}""")
        )
            .andExpect(status().isUnauthorized)
    }

    // -------------------------------------------------------------------------
    // PUT / DELETE /api/association/me/landing/logo
    // -------------------------------------------------------------------------

    @Test
    fun `uploadLandingLogo - 200 returns the profile carrying the serving path`() {
        val path = "/api/public/associations/$profileId/logo"
        every { landingService.uploadLogo(userId, any()) } returns sampleProfile.copy(landingLogo = path)

        val file = MockMultipartFile("file", "logo.png", "image/png", ByteArray(16))

        mockMvc.perform(
            multipart(HttpMethod.PUT, "/api/association/me/landing/logo")
                .file(file)
                .with(user(userId.toString()).roles("ASSOCIATION"))
        )
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.landingLogo").value(path))
    }

    @Test
    fun `uploadLandingLogo - 422 when the service rejects the file`() {
        every { landingService.uploadLogo(userId, any()) } throws
            UnprocessableEntityException("Unsupported logo type 'image/svg+xml'")

        val file = MockMultipartFile("file", "logo.svg", "image/svg+xml", "<svg/>".toByteArray())

        mockMvc.perform(
            multipart(HttpMethod.PUT, "/api/association/me/landing/logo")
                .file(file)
                .with(user(userId.toString()).roles("ASSOCIATION"))
        )
            .andExpect(status().isUnprocessableEntity)
    }

    @Test
    fun `uploadLandingLogo - 401 when not authenticated`() {
        val file = MockMultipartFile("file", "logo.png", "image/png", ByteArray(16))

        mockMvc.perform(multipart(HttpMethod.PUT, "/api/association/me/landing/logo").file(file))
            .andExpect(status().isUnauthorized)
    }

    @Test
    fun `deleteLandingLogo - 200 returns the profile without a logo`() {
        every { landingService.deleteLogo(userId) } returns sampleProfile

        mockMvc.perform(
            delete("/api/association/me/landing/logo")
                .with(user(userId.toString()).roles("ASSOCIATION"))
        )
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.landingLogo").doesNotExist())
    }

    @Test
    fun `deleteLandingLogo - 401 when not authenticated`() {
        mockMvc.perform(delete("/api/association/me/landing/logo"))
            .andExpect(status().isUnauthorized)
    }

    // -------------------------------------------------------------------------
    // POST /api/association/me/landing/preview-session
    // -------------------------------------------------------------------------

    @Test
    fun `issueLandingPreviewToken - 200 returns the token and its expiry`() {
        val expiresAt = Instant.parse("2026-08-04T12:00:00Z")
        every { landingService.issuePreviewToken(userId) } returns
            LandingPreviewTokenDto(previewToken = "prev_jwt", expiresAt = expiresAt)

        mockMvc.perform(
            post("/api/association/me/landing/preview-session")
                .with(user(userId.toString()).roles("ASSOCIATION"))
        )
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.previewToken").value("prev_jwt"))
            .andExpect(jsonPath("$.expiresAt").exists())
    }

    @Test
    fun `issueLandingPreviewToken - 401 when not authenticated`() {
        mockMvc.perform(post("/api/association/me/landing/preview-session"))
            .andExpect(status().isUnauthorized)
    }
}
