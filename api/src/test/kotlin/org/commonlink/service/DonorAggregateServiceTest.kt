package org.commonlink.service

import io.mockk.every
import io.mockk.mockk
import io.mockk.slot
import io.mockk.verify
import org.assertj.core.api.Assertions.assertThat
import org.commonlink.dto.CampaignDonorSort
import org.commonlink.entity.AssociationProfile
import org.commonlink.entity.AuthProvider
import org.commonlink.entity.Campaign
import org.commonlink.entity.CampaignStatus
import org.commonlink.entity.Donation
import org.commonlink.entity.DonorProfile
import org.commonlink.entity.User
import org.commonlink.entity.UserRole
import org.commonlink.exception.NotFoundException
import org.commonlink.repository.AssociationProfileRepository
import org.commonlink.repository.CampaignRepository
import org.commonlink.repository.DonationRepository
import org.commonlink.repository.DonationRepository.DonorAggregateRow
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import org.springframework.data.domain.PageImpl
import org.springframework.data.domain.Pageable
import org.springframework.data.domain.Sort
import java.math.BigDecimal
import java.time.Instant
import java.util.Optional
import java.util.UUID

private fun <T> T.setId(id: UUID): T = also {
    it!!.javaClass.getDeclaredField("id").also { f -> f.isAccessible = true }.set(it, id)
}

class DonorAggregateServiceTest {

    private val donationRepository            = mockk<DonationRepository>()
    private val campaignRepository            = mockk<CampaignRepository>()
    private val associationProfileRepository  = mockk<AssociationProfileRepository>()
    private val service = DonorAggregateService(donationRepository, campaignRepository, associationProfileRepository)

    private val userId       = UUID.fromString("00000000-0000-0000-0000-000000000000")  // JWT subject
    private val assocId      = UUID.fromString("00000000-0000-0000-0000-000000000001")  // AssociationProfile.id
    private val campaignId   = UUID.fromString("00000000-0000-0000-0000-000000000002")
    private val donorId      = UUID.fromString("00000000-0000-0000-0000-000000000003")
    private val donationId   = UUID.fromString("00000000-0000-0000-0000-000000000004")
    private val otherAssocId = UUID.fromString("00000000-0000-0000-0000-000000000099")

    private val assocUser = User(email = "a@test.com", role = UserRole.ASSOCIATION, provider = AuthProvider.EMAIL, emailVerified = true)
    private val assoc     = AssociationProfile(user = assocUser, name = "Asso Test", identifier = "123456789").setId(assocId)
    private val campaign  = Campaign(association = assoc, name = "Camp", emoji = "🌍", description = "d", goal = BigDecimal("1000"), status = CampaignStatus.LIVE).setId(campaignId)

    private val donorUser    = User(email = "d@test.com", role = UserRole.DONOR, provider = AuthProvider.EMAIL, emailVerified = true)
    private val donorProfile = DonorProfile(user = donorUser, displayName = "Marie D.", anonymous = false).setId(donorId)

    private fun makeDonation(id: UUID = donationId, targetCampaign: Campaign = campaign) =
        Donation(donor = donorProfile, campaign = targetCampaign, amount = BigDecimal("75.00"), providerRef = "mollie:tr_abc", confirmedAt = Instant.now())
            .setId(id)

    private fun makeRow(
        dId: UUID = donorId, name: String? = "Marie D.", anon: Boolean = false,
        total: BigDecimal = BigDecimal("150"), count: Long = 2, last: Instant? = Instant.now(),
    ) = object : DonorAggregateRow {
        override fun getDonorId() = dId
        override fun getDisplayName() = name
        override fun getAnonymous() = anon
        override fun getTotalAmount() = total
        override fun getTxCount() = count
        override fun getLastDonationAt(): Instant? = last
    }

    private fun totals(total: BigDecimal?, donors: Long) = object : DonationRepository.CampaignDonorTotalsRow {
        override fun getTotalAmount() = total
        override fun getDonorCount() = donors
    }

    private fun ownCampaign() {
        every { associationProfileRepository.findByUserId(userId) } returns Optional.of(assoc)
        every { campaignRepository.findById(campaignId) } returns Optional.of(campaign)
    }

    // ── averageDonorAmount (« Don moyen ») ─────────────────────────────────

    @Test
    fun `averageDonorAmount is the campaign total divided by distinct donors, two decimals half-up`() {
        ownCampaign()
        every { donationRepository.findDonorTotalsByCampaignId(campaignId) } returns totals(BigDecimal("425.00"), 3)

        assertThat(service.averageDonorAmount(campaignId, userId)).isEqualTo(BigDecimal("141.67"))
    }

    @Test
    fun `averageDonorAmount is null when the campaign has no donor`() {
        ownCampaign()
        every { donationRepository.findDonorTotalsByCampaignId(campaignId) } returns totals(null, 0)

        assertThat(service.averageDonorAmount(campaignId, userId)).isNull()
    }

    @Test
    fun `averageDonorAmount throws NotFoundException for a campaign of another association`() {
        val foreignAssoc    = AssociationProfile(user = assocUser, name = "Other", identifier = "999").setId(otherAssocId)
        val foreignCampaign = Campaign(association = foreignAssoc, name = "C", emoji = "🌍", description = "d", goal = BigDecimal("1000"), status = CampaignStatus.LIVE).setId(campaignId)
        every { associationProfileRepository.findByUserId(userId) } returns Optional.of(assoc)
        every { campaignRepository.findById(campaignId) } returns Optional.of(foreignCampaign)

        assertThrows<NotFoundException> { service.averageDonorAmount(campaignId, userId) }
        verify(exactly = 0) { donationRepository.findDonorTotalsByCampaignId(any()) }
    }

    // ── exportDonorsCsv ────────────────────────────────────────────────────

    @Test
    fun `exportDonorsCsv writes every donor with BOM, semicolons, CRLF, quoted fields, masked and neutralised names`() {
        ownCampaign()
        every { donationRepository.findDonorAggregatesByCampaignId(campaignId, any()) } returns PageImpl(
            listOf(
                makeRow(name = "Marie \"D.\"", total = BigDecimal("150"), count = 2, last = Instant.parse("2026-12-31T23:30:00Z")),
                makeRow(dId = UUID.randomUUID(), name = "Real Name", anon = true, total = BigDecimal("75.5"), count = 1, last = null),
                makeRow(dId = UUID.randomUUID(), name = "=HYPERLINK(1)", total = BigDecimal("10"), count = 1, last = Instant.parse("2026-03-15T10:00:00Z")),
            ),
        )

        val file = service.exportDonorsCsv(campaignId, userId, CampaignDonorSort.AMOUNT, Sort.Direction.DESC)

        assertThat(file.fileName).isEqualTo("donateurs-camp.csv")
        assertThat(file.content.toString(Charsets.UTF_8)).isEqualTo(
            "﻿" +
                "\"Nom\";\"Montant (€)\";\"Transactions\";\"Dernier don\"\r\n" +
                "\"Marie \"\"D.\"\"\";\"150,00\";\"2\";\"01/01/2027\"\r\n" +
                "\"Anonyme\";\"75,50\";\"1\";\"\"\r\n" +
                "\"'=HYPERLINK(1)\";\"10,00\";\"1\";\"15/03/2026\"\r\n",
        )
    }

    @Test
    fun `exportDonorsCsv reads every row unpaged in the list order`() {
        val pageable = slot<Pageable>()
        ownCampaign()
        every { donationRepository.findDonorAggregatesByCampaignId(campaignId, capture(pageable)) } returns PageImpl(emptyList())

        val file = service.exportDonorsCsv(campaignId, userId, CampaignDonorSort.NAME, Sort.Direction.ASC)

        assertThat(pageable.captured.isPaged).isFalse()
        assertThat(pageable.captured.sort).isEqualTo(Sort.by(Sort.Direction.ASC, "sortName").and(Sort.by("donorId")))
        assertThat(file.content.toString(Charsets.UTF_8))
            .isEqualTo("﻿\"Nom\";\"Montant (€)\";\"Transactions\";\"Dernier don\"\r\n")
    }

    @Test
    fun `exportDonorsCsv throws NotFoundException for a campaign of another association`() {
        val foreignAssoc    = AssociationProfile(user = assocUser, name = "Other", identifier = "999").setId(otherAssocId)
        val foreignCampaign = Campaign(association = foreignAssoc, name = "C", emoji = "🌍", description = "d", goal = BigDecimal("1000"), status = CampaignStatus.LIVE).setId(campaignId)
        every { associationProfileRepository.findByUserId(userId) } returns Optional.of(assoc)
        every { campaignRepository.findById(campaignId) } returns Optional.of(foreignCampaign)

        assertThrows<NotFoundException> {
            service.exportDonorsCsv(campaignId, userId, CampaignDonorSort.AMOUNT, Sort.Direction.DESC)
        }
        verify(exactly = 0) { donationRepository.findDonorAggregatesByCampaignId(any(), any()) }
    }

    @Test
    fun `listDonors returns mapped page`() {
        every { associationProfileRepository.findByUserId(userId) } returns Optional.of(assoc)
        every { campaignRepository.findById(campaignId) } returns Optional.of(campaign)
        every { donationRepository.findDonorAggregatesByCampaignId(campaignId, any()) } returns
            PageImpl(listOf(makeRow()))

        val result = service.listDonors(campaignId, userId, null, CampaignDonorSort.AMOUNT, Sort.Direction.DESC, 0, 20)

        assertThat(result.content).hasSize(1)
        assertThat(result.content[0].displayName).isEqualTo("Marie D.")
        assertThat(result.content[0].donorId).isEqualTo(donorId)
    }

    @ParameterizedTest
    @CsvSource(
        "-1, 20",
        "0, 0",
        "0, 101",
        "2147483647, 100",
    )
    fun `listDonors refuses page or size out of range before any lookup (400)`(page: Int, size: Int) {
        assertThrows<IllegalArgumentException> {
            service.listDonors(campaignId, userId, null, CampaignDonorSort.AMOUNT, Sort.Direction.DESC, page, size)
        }
        verify(exactly = 0) { associationProfileRepository.findByUserId(any()) }
    }

    @ParameterizedTest
    @CsvSource(
        "AMOUNT, ASC,  totalAmount,    ASC",
        "DATE,   DESC, lastDonationAt, DESC",
        "NAME,   ASC,  sortName,       ASC",
        "COUNT,  ASC,  txCount,        ASC",
    )
    fun `listDonors maps sort and direction to aggregate aliases`(
        sort: CampaignDonorSort, direction: Sort.Direction, property: String, expected: Sort.Direction,
    ) {
        val pageable = slot<Pageable>()
        every { associationProfileRepository.findByUserId(userId) } returns Optional.of(assoc)
        every { campaignRepository.findById(campaignId) } returns Optional.of(campaign)
        every { donationRepository.findDonorAggregatesByCampaignId(campaignId, capture(pageable)) } returns PageImpl(emptyList())

        service.listDonors(campaignId, userId, null, sort, direction, 0, 20)

        assertThat(pageable.captured.sort).isEqualTo(Sort.by(expected, property).and(Sort.by("donorId")))
    }

    @Test
    fun `listDonors masks anonymous donor name`() {
        every { associationProfileRepository.findByUserId(userId) } returns Optional.of(assoc)
        every { campaignRepository.findById(campaignId) } returns Optional.of(campaign)
        every { donationRepository.findDonorAggregatesByCampaignId(campaignId, any()) } returns
            PageImpl(listOf(makeRow(anon = true, name = "Real Name")))

        val result = service.listDonors(campaignId, userId, null, CampaignDonorSort.AMOUNT, Sort.Direction.DESC, 0, 20)

        assertThat(result.content[0].displayName).isEqualTo("Anonyme")
    }

    @Test
    fun `listDonors with search delegates to search repo method`() {
        every { associationProfileRepository.findByUserId(userId) } returns Optional.of(assoc)
        every { campaignRepository.findById(campaignId) } returns Optional.of(campaign)
        every { donationRepository.findDonorAggregatesByCampaignIdAndSearch(campaignId, "Marie", any<Pageable>()) } returns
            PageImpl(listOf(makeRow()))

        val result = service.listDonors(campaignId, userId, "Marie", CampaignDonorSort.AMOUNT, Sort.Direction.DESC, 0, 20)

        assertThat(result.content).hasSize(1)
    }

    @Test
    fun `listDonors throws NotFoundException when campaign belongs to another association`() {
        val foreignAssoc    = AssociationProfile(user = assocUser, name = "Other", identifier = "999").setId(otherAssocId)
        val foreignCampaign = Campaign(association = foreignAssoc, name = "C", emoji = "🌍", description = "d", goal = BigDecimal("1000"), status = CampaignStatus.LIVE).setId(campaignId)
        every { associationProfileRepository.findByUserId(userId) } returns Optional.of(assoc)
        every { campaignRepository.findById(campaignId) } returns Optional.of(foreignCampaign)

        assertThrows<NotFoundException> {
            service.listDonors(campaignId, userId, null, CampaignDonorSort.AMOUNT, Sort.Direction.DESC, 0, 20)
        }
    }

    @Test
    fun `listDonors throws NotFoundException when campaign does not exist`() {
        every { associationProfileRepository.findByUserId(userId) } returns Optional.of(assoc)
        every { campaignRepository.findById(campaignId) } returns Optional.empty()

        assertThrows<NotFoundException> {
            service.listDonors(campaignId, userId, null, CampaignDonorSort.AMOUNT, Sort.Direction.DESC, 0, 20)
        }
    }

    @Test
    fun `listDonorDonations returns mapped page`() {
        every { associationProfileRepository.findByUserId(userId) } returns Optional.of(assoc)
        every { campaignRepository.findById(campaignId) } returns Optional.of(campaign)
        every { donationRepository.findByDonorIdAndCampaignId(donorId, campaignId, any()) } returns
            PageImpl(listOf(makeDonation()))

        val result = service.listDonorDonations(campaignId, donorId, userId, 0, 20)

        assertThat(result.content).hasSize(1)
        assertThat(result.content[0].amount).isEqualByComparingTo("75.00")
        assertThat(result.content[0].onChain).isTrue()
    }

    @Test
    fun `getDonation returns dto`() {
        val donation = makeDonation()
        every { associationProfileRepository.findByUserId(userId) } returns Optional.of(assoc)
        every { campaignRepository.findById(campaignId) } returns Optional.of(campaign)
        every { donationRepository.findById(donationId) } returns Optional.of(donation)

        val result = service.getDonation(campaignId, donationId, userId)

        assertThat(result.id).isEqualTo(donationId)
        assertThat(result.providerRef).isEqualTo("mollie:tr_abc")
    }

    @Test
    fun `getDonation throws NotFoundException when donation not found`() {
        every { associationProfileRepository.findByUserId(userId) } returns Optional.of(assoc)
        every { campaignRepository.findById(campaignId) } returns Optional.of(campaign)
        every { donationRepository.findById(donationId) } returns Optional.empty()

        assertThrows<NotFoundException> {
            service.getDonation(campaignId, donationId, userId)
        }
    }

    @Test
    fun `getDonation throws NotFoundException when donation belongs to different campaign`() {
        val otherCampaignId = UUID.randomUUID()
        val otherCampaign   = Campaign(association = assoc, name = "Other", emoji = "🌍", description = "d", goal = BigDecimal("1000"), status = CampaignStatus.LIVE).setId(otherCampaignId)
        val donation        = makeDonation(targetCampaign = otherCampaign)

        every { associationProfileRepository.findByUserId(userId) } returns Optional.of(assoc)
        every { campaignRepository.findById(campaignId) } returns Optional.of(campaign)
        every { donationRepository.findById(donationId) } returns Optional.of(donation)

        assertThrows<NotFoundException> {
            service.getDonation(campaignId, donationId, userId)
        }
    }
}
