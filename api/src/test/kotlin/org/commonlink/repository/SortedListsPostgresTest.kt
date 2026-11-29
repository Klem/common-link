package org.commonlink.repository

import org.assertj.core.api.Assertions.assertThat
import org.commonlink.entity.AssociationProfile
import org.commonlink.entity.CampaignStatus
import org.commonlink.entity.HelloAssoLinkAttempt
import org.commonlink.entity.HelloAssoLinkAttemptOutcome
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.data.domain.PageRequest
import org.springframework.data.domain.Sort
import java.math.BigDecimal
import java.time.Instant
import java.time.temporal.ChronoUnit
import java.util.UUID

/**
 * EXP-13 on the real Flyway schema: the whitelisted `ORDER BY` of the curator HelloAsso attempts list
 * ([HelloAssoLinkAttemptRowQuery]) and of the donor « Mes dons » history ([DonorDonationHistoryQuery]) render and sort as
 * intended on PostgreSQL — whose default null placement is the opposite of H2's — and sort the whole filtered set before
 * the page is cut. The H2 repository tests cover the same contract in more detail.
 */
class SortedListsPostgresTest : RealPostgresTest() {

    @Autowired private lateinit var userRepository: UserRepository
    @Autowired private lateinit var associationProfileRepository: AssociationProfileRepository
    @Autowired private lateinit var campaignRepository: CampaignRepository
    @Autowired private lateinit var donorProfileRepository: DonorProfileRepository
    @Autowired private lateinit var donationRepository: DonationRepository
    @Autowired private lateinit var attemptRepository: HelloAssoLinkAttemptRepository

    private fun association(name: String): AssociationProfile {
        val user = userRepository.save(TestFixtures.associationUser(email = "exp13-${UUID.randomUUID()}@example.com"))
        return associationProfileRepository.save(
            TestFixtures.associationProfile(user, name = name, identifier = (100_000_000..999_999_999).random().toString())
        )
    }

    @Test
    fun `attempts - organization nulls first ascending and last descending, outcome in declaration order`() {
        // A period no other test writes to: the shared container keeps every class's rows.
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
        val user = userRepository.save(TestFixtures.donorUser(email = "exp13-${UUID.randomUUID()}@example.com"))
        val donor = donorProfileRepository.save(TestFixtures.donorProfile(user))
        val start = Instant.parse("2025-01-01T12:00:00Z")
        // Newest donations carry the largest amounts: the default newest-first page 0 holds the 20 largest.
        (1..25).forEach { i ->
            donationRepository.save(
                TestFixtures.donation(donor, campaign, amount = BigDecimal("$i.00"), confirmedAt = start.plus(i.toLong(), ChronoUnit.DAYS))
            )
        }

        val page0 = donationRepository.findByDonorIdFiltered(
            donor.id!!, assoc.id, 2025, DonorDonationSort.AMOUNT, Sort.Direction.ASC, PageRequest.of(0, 20),
        )

        assertThat(page0.totalElements).isEqualTo(25)
        assertThat(page0.content.map { it.amount.toInt() }).containsExactlyElementsOf(1..20)
        assertThat(page0.content.first().campaign.association.name).isEqualTo("Asso EXP-13")

        val byProjectDesc = donationRepository.findByDonorIdFiltered(
            donor.id!!, null, null, DonorDonationSort.PROJECT, Sort.Direction.DESC, PageRequest.of(1, 20),
        )
        assertThat(byProjectDesc.content).hasSize(5)
    }
}
