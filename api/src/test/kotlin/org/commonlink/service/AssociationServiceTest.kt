package org.commonlink.service

import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import org.commonlink.entity.AssociationProfile
import org.commonlink.entity.Campaign
import org.commonlink.entity.CampaignStatus
import org.commonlink.entity.VerificationStatus
import org.commonlink.dto.UpdateAssociationProfileRequest
import org.commonlink.exception.ConflictException
import org.commonlink.exception.NotFoundException
import org.commonlink.repository.AssociationProfileRepository
import org.commonlink.repository.CampaignRepository
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import java.util.Optional
import java.util.UUID

/**
 * Plain mockk unit test for AssociationService — no Spring context.
 */
class AssociationServiceTest {

    private val associationRepo: AssociationProfileRepository = mockk()
    private val campaignRepo: CampaignRepository = mockk()
    // Relaxed: chain guards are no-ops here; dedicated gate behaviour is covered in OnboardingGateService tests.
    private val onboardingGate: OnboardingGateService = mockk(relaxed = true)

    // Registry lookup of the RNA consistency check: no RNA found unless a test says otherwise.
    private val rnaResolver: RnaBySirenResolver = mockk()

    // The real rules: they are the behaviour under test of the SIREN cases, only the repository and registry are mocked.
    private val service = AssociationService(
        associationRepo, campaignRepo, onboardingGate, AssociationSirenRules(associationRepo, rnaResolver),
    )

    init {
        every { associationRepo.existsBySirenAndIdNot(any(), any()) } returns false
        every { associationRepo.existsByIdentifierAndIdNot(any(), any()) } returns false
        every { rnaResolver.resolve(any()) } returns null
    }

    private val associationId = UUID.fromString("00000000-0000-0000-0000-000000000001")

    private val mockAssociation: AssociationProfile = mockk(relaxed = true)

    private fun stubAssociation() {
        every { mockAssociation.id } returns associationId
        every { mockAssociation.identifier } returns "123456789"
        every { mockAssociation.verificationStatus = any() } returns Unit
        every { mockAssociation.verifiedAt = any() } returns Unit
        every { associationRepo.findById(associationId) } returns Optional.of(mockAssociation)
        every { associationRepo.save(mockAssociation) } returns mockAssociation
    }

    // ── updateWidgetConfig: campaign page URL ──────────────────────────────

    private fun storedWidgetUrl(input: String?): String? {
        val userId = UUID.randomUUID()
        val profile: AssociationProfile = mockk(relaxed = true)
        val stored = io.mockk.slot<String?>()
        every { profile.widgetAllowedOrigin = captureNullable(stored) } returns Unit
        every { associationRepo.findByUserId(userId) } returns Optional.of(profile)
        every { associationRepo.save(profile) } returns profile
        service.updateWidgetConfig(userId, input)
        return stored.captured
    }

    @Test
    fun `updateWidgetConfig - keeps the path and query of the campaign page, drops the fragment`() {
        org.junit.jupiter.api.Assertions.assertEquals(
            "https://www.asso.fr/campagnes/ete?ref=ads",
            storedWidgetUrl("  HTTPS://www.Asso.fr/campagnes/ete?ref=ads#don  "),
        )
    }

    @Test
    fun `updateWidgetConfig - a bare origin stays valid`() {
        org.junit.jupiter.api.Assertions.assertEquals("http://localhost:7001/", storedWidgetUrl("http://localhost:7001"))
    }

    @Test
    fun `updateWidgetConfig - clears the setting on a blank or non-http value`() {
        org.junit.jupiter.api.Assertions.assertNull(storedWidgetUrl(" "))
        org.junit.jupiter.api.Assertions.assertNull(storedWidgetUrl("javascript:alert(1)"))
        org.junit.jupiter.api.Assertions.assertNull(storedWidgetUrl("ftp://asso.fr/don"))
    }

    // ── markVerified / revokeAssociation / restoreAssociation ─────────────

    @Test
    fun `markVerified - sets status to VERIFIED`() {
        stubAssociation()

        service.markVerified(associationId)

        verify { mockAssociation.verificationStatus = VerificationStatus.VERIFIED }
    }

    @Test
    fun `revokeAssociation - sets status to UNVERIFIED`() {
        stubAssociation()

        service.revokeAssociation(associationId)

        verify { mockAssociation.verificationStatus = VerificationStatus.UNVERIFIED }
    }

    @Test
    fun `restoreAssociation - sets status to VERIFIED`() {
        stubAssociation()

        service.restoreAssociation(associationId)

        verify { mockAssociation.verificationStatus = VerificationStatus.VERIFIED }
    }

    // ── updateProfile guards ─────────────────────────────────────────────────

    @Test
    fun `updateProfile - siren cannot be modified once VERIFIED`() {
        val userId = UUID.randomUUID()
        val profile = mockk<AssociationProfile>(relaxed = true)
        every { profile.verificationStatus } returns VerificationStatus.VERIFIED
        every { profile.siren } returns "987654321"
        every { associationRepo.findByUserId(userId) } returns Optional.of(profile)

        val req = UpdateAssociationProfileRequest(
            contactName = null, city = null, postalCode = null, description = null,
            siren = "123456789", creationYear = null, contactEmail = null, phone = null,
            widgetDestinationCampaignId = null,
        )

        assertThrows<ConflictException> { service.updateProfile(userId, req) }
    }

    @Test
    fun `updateProfile - creationYear cannot be modified once VERIFIED`() {
        val userId = UUID.randomUUID()
        val profile = mockk<AssociationProfile>(relaxed = true)
        every { profile.verificationStatus } returns VerificationStatus.VERIFIED
        every { associationRepo.findByUserId(userId) } returns Optional.of(profile)

        val req = UpdateAssociationProfileRequest(
            contactName = null, city = null, postalCode = null, description = null,
            siren = null, creationYear = 2020, contactEmail = null, phone = null,
            widgetDestinationCampaignId = null,
        )

        assertThrows<ConflictException> { service.updateProfile(userId, req) }
    }

    @Test
    fun `updateProfile - contactName cannot be modified once Mollie KYC started`() {
        val userId = UUID.randomUUID()
        val profile = mockk<AssociationProfile>(relaxed = true)
        every { profile.verificationStatus } returns VerificationStatus.UNVERIFIED
        every { associationRepo.findByUserId(userId) } returns Optional.of(profile)
        every { onboardingGate.isPaymentLinkStarted(userId) } returns true

        val req = UpdateAssociationProfileRequest(
            contactName = "Jean Martin", city = null, postalCode = null, description = null,
            siren = null, creationYear = null, contactEmail = null, phone = null,
            widgetDestinationCampaignId = null,
        )

        assertThrows<ConflictException> { service.updateProfile(userId, req) }
    }

    @Test
    fun `updateProfile - contactEmail cannot be modified once Mollie KYC started`() {
        val userId = UUID.randomUUID()
        val profile = mockk<AssociationProfile>(relaxed = true)
        every { profile.verificationStatus } returns VerificationStatus.UNVERIFIED
        every { associationRepo.findByUserId(userId) } returns Optional.of(profile)
        every { onboardingGate.isPaymentLinkStarted(userId) } returns true

        val req = UpdateAssociationProfileRequest(
            contactName = null, city = null, postalCode = null, description = null,
            siren = null, creationYear = null, contactEmail = "new@example.com", phone = null,
            widgetDestinationCampaignId = null,
        )

        assertThrows<ConflictException> { service.updateProfile(userId, req) }
    }

    @Test
    fun `updateProfile - siren same value is allowed when VERIFIED`() {
        val userId = UUID.randomUUID()
        val profile = mockk<AssociationProfile>(relaxed = true)
        every { profile.verificationStatus } returns VerificationStatus.VERIFIED
        every { profile.siren } returns "123456789"
        every { associationRepo.findByUserId(userId) } returns Optional.of(profile)
        every { associationRepo.save(profile) } returns profile

        val req = UpdateAssociationProfileRequest(
            contactName = null, city = null, postalCode = null, description = null,
            siren = "123456789", creationYear = null, contactEmail = null, phone = null,
            widgetDestinationCampaignId = null,
        )

        // Resending the stored value is not a modification — must not throw
        service.updateProfile(userId, req)
    }

    @Test
    fun `updateProfile - contactName same value is allowed when Mollie KYC started`() {
        val userId = UUID.randomUUID()
        val profile = mockk<AssociationProfile>(relaxed = true)
        every { profile.verificationStatus } returns VerificationStatus.UNVERIFIED
        every { profile.contactName } returns "Jean Martin"
        every { associationRepo.findByUserId(userId) } returns Optional.of(profile)
        every { onboardingGate.isPaymentLinkStarted(userId) } returns true
        every { associationRepo.save(profile) } returns profile

        val req = UpdateAssociationProfileRequest(
            contactName = "Jean Martin", city = null, postalCode = null, description = null,
            siren = null, creationYear = null, contactEmail = null, phone = null,
            widgetDestinationCampaignId = null,
        )

        // Resending the stored value is not a modification — must not throw
        service.updateProfile(userId, req)
    }

    // ── T6 : multi-tenant isolation ──────────────────────────────────────────

    @Test
    fun `updateProfile - widgetDestinationCampaignId from another association throws NotFoundException`() {
        val userId = UUID.randomUUID()
        val ownAssocId = UUID.randomUUID()
        val foreignCampaignId = UUID.randomUUID()

        val profile = mockk<AssociationProfile>(relaxed = true)
        every { profile.id } returns ownAssocId
        every { associationRepo.findByUserId(userId) } returns Optional.of(profile)
        // Campaign lookup scoped to ownAssocId returns empty → belongs to another association
        every { campaignRepo.findByIdAndAssociationId(foreignCampaignId, ownAssocId) } returns Optional.empty()

        val req = UpdateAssociationProfileRequest(
            contactName = null, city = null, postalCode = null, description = null,
            siren = null, creationYear = null, contactEmail = null, phone = null,
            widgetDestinationCampaignId = foreignCampaignId,
        )

        assertThrows<NotFoundException> { service.updateProfile(userId, req) }
    }

    @Test
    fun `updateProfile - a non-LIVE destination campaign is rejected with a conflict`() {
        val userId = UUID.randomUUID()
        val assocId = UUID.randomUUID()
        val campaignId = UUID.randomUUID()

        val profile = mockk<AssociationProfile>(relaxed = true)
        every { profile.id } returns assocId
        every { associationRepo.findByUserId(userId) } returns Optional.of(profile)
        val draft = mockk<Campaign>(relaxed = true)
        every { draft.status } returns CampaignStatus.DRAFT
        every { campaignRepo.findByIdAndAssociationId(campaignId, assocId) } returns Optional.of(draft)

        val req = UpdateAssociationProfileRequest(
            contactName = null, city = null, postalCode = null, description = null,
            siren = null, creationYear = null, contactEmail = null, phone = null,
            widgetDestinationCampaignId = campaignId,
        )

        assertThrows<ConflictException> { service.updateProfile(userId, req) }
        verify(exactly = 0) { profile.widgetDestinationCampaign = any() }
    }

    @Test
    fun `updateProfile - a LIVE destination campaign is stored`() {
        val userId = UUID.randomUUID()
        val assocId = UUID.randomUUID()
        val campaignId = UUID.randomUUID()

        val profile = mockk<AssociationProfile>(relaxed = true)
        every { profile.id } returns assocId
        every { associationRepo.findByUserId(userId) } returns Optional.of(profile)
        every { associationRepo.save(profile) } returns profile
        val live = mockk<Campaign>(relaxed = true)
        every { live.status } returns CampaignStatus.LIVE
        every { campaignRepo.findByIdAndAssociationId(campaignId, assocId) } returns Optional.of(live)

        val req = UpdateAssociationProfileRequest(
            contactName = null, city = null, postalCode = null, description = null,
            siren = null, creationYear = null, contactEmail = null, phone = null,
            widgetDestinationCampaignId = campaignId,
        )

        service.updateProfile(userId, req)
        verify(exactly = 1) { profile.widgetDestinationCampaign = live }
    }

    @Test
    fun `updateProfile - a blank siren is a no-change, it never erases the stored SIREN`() {
        // Billing sprint F2: a SIREN, once given, is never erased (the Qonto client's identifier and e-invoicing
        // address derive from it). This reverses the former rule "a blank siren is stored as null".
        val userId = UUID.randomUUID()
        val profile = mockk<AssociationProfile>(relaxed = true)
        every { profile.verificationStatus } returns VerificationStatus.PENDING
        every { associationRepo.findByUserId(userId) } returns Optional.of(profile)
        every { associationRepo.save(profile) } returns profile

        val req = UpdateAssociationProfileRequest(
            contactName = null, city = null, postalCode = null, description = null,
            siren = "   ", creationYear = null, contactEmail = null, phone = null,
            widgetDestinationCampaignId = null,
        )

        service.updateProfile(userId, req)

        verify(exactly = 0) { profile.siren = any() }
    }

    @Test
    fun `updateProfile - a siren is trimmed before being stored`() {
        val userId = UUID.randomUUID()
        val profile = mockk<AssociationProfile>(relaxed = true)
        every { profile.id } returns UUID.randomUUID()
        every { profile.siren } returns null
        every { profile.verificationStatus } returns VerificationStatus.PENDING
        every { associationRepo.findByUserId(userId) } returns Optional.of(profile)
        every { associationRepo.save(profile) } returns profile

        val req = UpdateAssociationProfileRequest(
            contactName = null, city = null, postalCode = null, description = null,
            siren = " 123456789 ", creationYear = null, contactEmail = null, phone = null,
            widgetDestinationCampaignId = null,
        )

        service.updateProfile(userId, req)

        verify { profile.siren = "123456789" }
    }

    /** The signer identity only changes through SignatoryService, under the journaled attestation. */
    @Test
    fun `updateProfile - never writes the receipt signer`() {
        val userId = UUID.randomUUID()
        val profile = mockk<AssociationProfile>(relaxed = true)
        every { profile.verificationStatus } returns VerificationStatus.PENDING
        every { associationRepo.findByUserId(userId) } returns Optional.of(profile)
        every { associationRepo.save(profile) } returns profile

        val req = UpdateAssociationProfileRequest(
            contactName = "Jean Martin", city = "Lyon", postalCode = "69001", description = "d",
            siren = null, creationYear = null, contactEmail = null, phone = null,
            widgetDestinationCampaignId = null, addressLine1 = "1 rue X", legalObject = "Objet",
        )

        service.updateProfile(userId, req)

        verify(exactly = 0) { profile.signerName = any() }
        verify(exactly = 0) { profile.signerRole = any() }
    }

    // ── updateProfile: the « SIREN, si votre association en a un » field (billing sprint F2) ───────────────────

    private val sirenUser = org.commonlink.entity.User(
        id = UUID.randomUUID(), email = "asso@example.com", role = org.commonlink.entity.UserRole.ASSOCIATION,
        provider = org.commonlink.entity.AuthProvider.EMAIL, passwordHash = "hashed", emailVerified = true,
    )

    /** A real profile (not a mock), identified by its RNA, so that the written values are those of the entity. */
    private fun realProfile(
        siren: String? = null,
        status: VerificationStatus = VerificationStatus.PENDING,
        identifier: String = "W751234567",
    ): Pair<UUID, AssociationProfile> {
        val userId = UUID.randomUUID()
        val profile = AssociationProfile(
            id = UUID.randomUUID(), user = sirenUser, name = "Asso", identifier = identifier,
            siren = siren, verificationStatus = status,
        )
        every { associationRepo.findByUserId(userId) } returns Optional.of(profile)
        every { associationRepo.save(profile) } returns profile
        return userId to profile
    }

    private fun sirenRequest(siren: String?) = UpdateAssociationProfileRequest(
        contactName = null, city = null, postalCode = null, description = null,
        siren = siren, creationYear = null, contactEmail = null, phone = null,
        widgetDestinationCampaignId = null,
    )

    @Test
    fun `updateProfile - a verified association without SIREN may add one`() {
        val (userId, profile) = realProfile(status = VerificationStatus.VERIFIED)

        val dto = service.updateProfile(userId, sirenRequest("404833048"))

        org.junit.jupiter.api.Assertions.assertEquals("404833048", profile.siren)
        org.junit.jupiter.api.Assertions.assertEquals("404833048", dto.siren)
    }

    @Test
    fun `updateProfile - a verified association with a SIREN cannot change it`() {
        val (userId, profile) = realProfile(siren = "404833048", status = VerificationStatus.VERIFIED)

        assertThrows<ConflictException> { service.updateProfile(userId, sirenRequest("775671356")) }
        org.junit.jupiter.api.Assertions.assertEquals("404833048", profile.siren)
    }

    @Test
    fun `updateProfile - an unverified association may replace its SIREN`() {
        val (userId, profile) = realProfile(siren = "404833048")

        service.updateProfile(userId, sirenRequest("775671356"))

        org.junit.jupiter.api.Assertions.assertEquals("775671356", profile.siren)
    }

    @Test
    fun `updateProfile - an empty SIREN never erases the stored one, verified or not`() {
        for (status in listOf(VerificationStatus.PENDING, VerificationStatus.VERIFIED)) {
            val (userId, profile) = realProfile(siren = "404833048", status = status)

            service.updateProfile(userId, sirenRequest(""))

            org.junit.jupiter.api.Assertions.assertEquals("404833048", profile.siren)
        }
    }

    @Test
    fun `updateProfile - a SIREN carried by another profile is refused, the profile itself excluded`() {
        val (userId, profile) = realProfile()
        val idSlot = io.mockk.slot<UUID>()
        every { associationRepo.existsBySirenAndIdNot("404833048", capture(idSlot)) } returns true

        assertThrows<org.commonlink.exception.SirenAlreadyRegisteredException> {
            service.updateProfile(userId, sirenRequest("404833048"))
        }
        org.junit.jupiter.api.Assertions.assertEquals(profile.id, idSlot.captured)
        org.junit.jupiter.api.Assertions.assertNull(profile.siren)
        verify(exactly = 0) { rnaResolver.resolve(any()) }
    }

    @Test
    fun `updateProfile - a SIREN that is another profile's identifier is refused`() {
        val (userId, _) = realProfile()
        every { associationRepo.existsByIdentifierAndIdNot("404833048", any()) } returns true

        assertThrows<org.commonlink.exception.SirenAlreadyRegisteredException> {
            service.updateProfile(userId, sirenRequest("404833048"))
        }
    }

    @Test
    fun `updateProfile - a SIREN the registry ties to another RNA is refused with SIREN_RNA_MISMATCH`() {
        val (userId, profile) = realProfile(status = VerificationStatus.VERIFIED)
        every { rnaResolver.resolve("404833048") } returns "W759999999"

        val ex = assertThrows<org.commonlink.exception.AssociationSirenException> {
            service.updateProfile(userId, sirenRequest("404833048"))
        }

        org.junit.jupiter.api.Assertions.assertEquals("SIREN_RNA_MISMATCH", ex.errorCode)
        org.junit.jupiter.api.Assertions.assertNull(profile.siren)
        verify(exactly = 0) { associationRepo.save(any()) }
    }

    @Test
    fun `updateProfile - a SIREN the registry ties to the same RNA, case aside, is accepted`() {
        val (userId, profile) = realProfile(identifier = "w751234567")
        every { rnaResolver.resolve("404833048") } returns "W751234567"

        service.updateProfile(userId, sirenRequest("404833048"))

        org.junit.jupiter.api.Assertions.assertEquals("404833048", profile.siren)
    }

    @Test
    fun `updateProfile - no RNA in the registry or registry unavailable accepts the SIREN`() {
        val (userId, profile) = realProfile()
        every { rnaResolver.resolve("404833048") } returns null

        service.updateProfile(userId, sirenRequest("404833048"))

        org.junit.jupiter.api.Assertions.assertEquals("404833048", profile.siren)
    }

    @Test
    fun `updateProfile - an association identified by a SIREN may record that SIREN, with no RNA consistency check`() {
        val (userId, profile) = realProfile(identifier = " 775671356 ")

        service.updateProfile(userId, sirenRequest("775671356"))

        org.junit.jupiter.api.Assertions.assertEquals("775671356", profile.siren)
        verify(exactly = 0) { rnaResolver.resolve(any()) }
    }

    @Test
    fun `updateProfile - an association identified by a SIREN cannot record another SIREN, verified or not`() {
        // Billing sprint F2 bis (Klem, 09/12): Qonto would otherwise receive a SIREN that is not the association's.
        listOf(null to VerificationStatus.PENDING, "775671356" to VerificationStatus.PENDING, null to VerificationStatus.VERIFIED)
            .forEach { (stored, status) ->
                val (userId, profile) = realProfile(siren = stored, status = status, identifier = "775671356")

                assertThrows<ConflictException> { service.updateProfile(userId, sirenRequest("404833048")) }

                org.junit.jupiter.api.Assertions.assertEquals(stored, profile.siren)
            }
        // Refused before the duplicate and registry checks.
        verify(exactly = 0) { associationRepo.existsBySirenAndIdNot(any(), any()) }
        verify(exactly = 0) { associationRepo.existsByIdentifierAndIdNot(any(), any()) }
        verify(exactly = 0) { rnaResolver.resolve(any()) }
        verify(exactly = 0) { associationRepo.save(any()) }
    }

    @Test
    fun `updateProfile - resending its own stored SIREN runs no lookup`() {
        val (userId, profile) = realProfile(siren = "404833048", status = VerificationStatus.VERIFIED)

        service.updateProfile(userId, sirenRequest("404833048"))

        org.junit.jupiter.api.Assertions.assertEquals("404833048", profile.siren)
        verify(exactly = 0) { associationRepo.existsBySirenAndIdNot(any(), any()) }
        verify(exactly = 0) { rnaResolver.resolve(any()) }
    }
}
