package org.commonlink.repository

import org.assertj.core.api.Assertions.assertThat
import org.commonlink.dto.DonorDonationSort
import org.commonlink.dto.HelloAssoLinkAttemptSort
import org.commonlink.entity.AssociationProfile
import org.commonlink.entity.CampaignStatus
import org.commonlink.entity.DonorProfile
import org.commonlink.entity.HelloAssoLinkAttempt
import org.commonlink.entity.HelloAssoLinkAttemptOutcome
import org.commonlink.entity.User
import org.commonlink.service.DonorDashboardService
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.data.domain.PageRequest
import org.springframework.data.domain.Sort
import org.springframework.transaction.annotation.Transactional
import java.math.BigDecimal
import java.time.Instant
import java.time.temporal.ChronoUnit
import java.util.UUID

/**
 * EXP-13 on the real Flyway schema: the whitelisted `ORDER BY` of the curator HelloAsso attempts list
 * ([HelloAssoLinkAttemptRowQuery]) and of the donor « Mes dons » history ([DonorDonationHistoryQuery]) render and sort as
 * intended on PostgreSQL — whose default null placement is the opposite of H2's — and sort the whole filtered set before
 * the page is cut. Also the history's Europe/Paris year rule against a real `TIMESTAMPTZ` column. The H2 repository
 * tests cover the same contract in more detail.
 *
 * Each test runs in a transaction rolled back at its end: the PostgreSQL container is shared by every
 * [RealPostgresTest] subclass, so nothing is left behind for a later count. The JPQL queries flush the persistence
 * context first, so they see the rows saved in the same transaction.
 */
@Transactional
class SortedListsPostgresTest : RealPostgresTest() {

    @Autowired private lateinit var userRepository: UserRepository
    @Autowired private lateinit var associationProfileRepository: AssociationProfileRepository
    @Autowired private lateinit var campaignRepository: CampaignRepository
    @Autowired private lateinit var donorProfileRepository: DonorProfileRepository
    @Autowired private lateinit var donationRepository: DonationRepository
    @Autowired private lateinit var attemptRepository: HelloAssoLinkAttemptRepository
    @Autowired private lateinit var donorDashboardService: DonorDashboardService

    private fun association(name: String): AssociationProfile {
        val user = userRepository.save(TestFixtures.associationUser(email = "exp13-${UUID.randomUUID()}@example.com"))
        return associationProfileRepository.save(
            TestFixtures.associationProfile(user, name = name, identifier = (100_000_000..999_999_999).random().toString())
        )
    }

    private fun donor(): Pair<User, DonorProfile> {
        val user = userRepository.save(TestFixtures.donorUser(email = "exp13-${UUID.randomUUID()}@example.com"))
        return user to donorProfileRepository.save(TestFixtures.donorProfile(user))
    }

    @Test
    fun `attempts - organization nulls first ascending and last descending, outcome in declaration order`() {
        // A period no other test writes to, on top of the rollback.
        val from = Instant.parse("2031-03-01T00:00:00Z")
        val to = from.plus(1, ChronoUnit.DAYS)
        val a = association("Asso EXP-13")
        (1..25).forEach { i ->
            attemptRepository.save(
                HelloAssoLinkAttempt(
                    associationId = a.id!!, attemptedAt = from.plusSeconds(60L * i),
                    outcome = HelloAssoLinkAttemptOutcome.entries[i % HelloAssoLinkAttemptOutcome.entries.size],
                    organizationName = if (i <= 2) null else (if (i % 2 == 0) "org %02d" else "ORG %02d").format(i),
                )
            )
        }

        val ascPage0 = attemptRepository.findRows(
            from, to, null, HelloAssoLinkAttemptSort.ORGANIZATION, Sort.Direction.ASC, PageRequest.of(0, 20),
        )
        assertThat(ascPage0.totalElements).isEqualTo(25)
        assertThat(ascPage0.content.map { it.organizationName?.lowercase() })
            .containsExactlyElementsOf(listOf(null, null) + (3..20).map { "org %02d".format(it) })

        val descPage1 = attemptRepository.findRows(
            from, to, null, HelloAssoLinkAttemptSort.ORGANIZATION, Sort.Direction.DESC, PageRequest.of(1, 20),
        )
        assertThat(descPage1.content.map { it.organizationName?.lowercase() })
            .containsExactly("org 05", "org 04", "org 03", null, null)

        val byOutcome = attemptRepository.findRows(
            from, to, null, HelloAssoLinkAttemptSort.OUTCOME, Sort.Direction.ASC, PageRequest.of(0, 25),
        )
        assertThat(byOutcome.content.map { it.outcome.ordinal }).isSorted
        assertThat(byOutcome.content.first().outcome).isEqualTo(HelloAssoLinkAttemptOutcome.entries.first())
    }

    @Test
    fun `donations - amount sort over the whole history before paging, year filter and count on PostgreSQL`() {
        val assoc = association("Asso EXP-13")
        val campaign = campaignRepository.save(TestFixtures.campaign(assoc, name = "Classe verte", status = CampaignStatus.LIVE))
        val (_, donor) = donor()
        val start = Instant.parse("2025-01-01T12:00:00Z")
        // Newest donations carry the largest amounts: the default newest-first page 0 holds the 20 largest.
        (1..25).forEach { i ->
            donationRepository.save(
                TestFixtures.donation(donor, campaign, amount = BigDecimal("$i.00"), confirmedAt = start.plus(i.toLong(), ChronoUnit.DAYS))
            )
        }
        // Paris year 2025 (winter time, UTC+1).
        val paris2025 = Instant.parse("2024-12-31T23:00:00Z")..<Instant.parse("2025-12-31T23:00:00Z")

        val page0 = donationRepository.findByDonorIdFiltered(
            donor.id!!, assoc.id, paris2025, DonorDonationSort.AMOUNT, Sort.Direction.ASC, PageRequest.of(0, 20),
        )

        assertThat(page0.totalElements).isEqualTo(25)
        assertThat(page0.content.map { it.amount.toInt() }).containsExactlyElementsOf(1..20)
        assertThat(page0.content.first().campaign.association.name).isEqualTo("Asso EXP-13")
    }

    @Test
    fun `donations - project sort is case-insensitive over the whole history, descending across pages`() {
        val assoc = association("Asso EXP-13 projets")
        val (_, donor) = donor()
        val start = Instant.parse("2025-02-01T12:00:00Z")
        // Mixed case on purpose: a case-sensitive sort would put « beta » after « Gamma ».
        listOf("beta", "Alpha", "Gamma").forEachIndexed { c, name ->
            val campaign = campaignRepository.save(TestFixtures.campaign(assoc, name = name, status = CampaignStatus.LIVE))
            (0..1).forEach { i ->
                donationRepository.save(
                    TestFixtures.donation(donor, campaign, confirmedAt = start.plus((c * 2L + i), ChronoUnit.DAYS))
                )
            }
        }

        val page0 = donationRepository.findByDonorIdFiltered(
            donor.id!!, null, null, DonorDonationSort.PROJECT, Sort.Direction.DESC, PageRequest.of(0, 4),
        )
        val page1 = donationRepository.findByDonorIdFiltered(
            donor.id!!, null, null, DonorDonationSort.PROJECT, Sort.Direction.DESC, PageRequest.of(1, 4),
        )

        assertThat(page0.totalElements).isEqualTo(6)
        assertThat(page0.content.map { it.campaign.name }).containsExactly("Gamma", "Gamma", "beta", "beta")
        assertThat(page1.content.map { it.campaign.name }).containsExactly("Alpha", "Alpha")
        // Ties broken by id, ascending: stable pages.
        assertThat((page0.content + page1.content).chunked(2).map { pair -> pair.map { it.id.toString() } })
            .allSatisfy { assertThat(it).isSorted }
    }

    @Test
    fun `donations - a donation of 31 December 23-30 UTC is a next-year donation in the Paris year filter and its values`() {
        val assoc = association("Asso EXP-13 année")
        val campaign = campaignRepository.save(TestFixtures.campaign(assoc, name = "Réveillon", status = CampaignStatus.LIVE))
        val (user, donor) = donor()
        // 1 January 2026 00:30 in Paris — 2025 for a UTC `extract(year)`.
        val newYearParis = donationRepository.save(
            TestFixtures.donation(donor, campaign, amount = BigDecimal("30.00"), confirmedAt = Instant.parse("2025-12-31T23:30:00Z"))
        )
        // 31 December 2025 23:30 in Paris: still 2025.
        val lastDay2025 = donationRepository.save(
            TestFixtures.donation(donor, campaign, amount = BigDecimal("20.00"), confirmedAt = Instant.parse("2025-12-31T22:30:00Z"))
        )

        val in2026 = donorDashboardService.listDonations(user.id!!, null, 2026, DonorDonationSort.DATE, Sort.Direction.DESC, 0, 20)
        val in2025 = donorDashboardService.listDonations(user.id!!, null, 2025, DonorDonationSort.DATE, Sort.Direction.DESC, 0, 20)

        assertThat(in2026.content.map { it.id }).containsExactly(newYearParis.id)
        assertThat(in2025.content.map { it.id }).containsExactly(lastDay2025.id)
        assertThat(donorDashboardService.getFilters(user.id!!).years).containsExactly(2026, 2025)
    }
}
