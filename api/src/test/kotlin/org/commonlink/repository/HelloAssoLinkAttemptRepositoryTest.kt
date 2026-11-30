package org.commonlink.repository

import org.assertj.core.api.Assertions.assertThat
import org.commonlink.dto.HelloAssoLinkAttemptSort
import org.commonlink.entity.AssociationProfile
import org.commonlink.entity.HelloAssoLinkAttempt
import org.commonlink.entity.HelloAssoLinkAttemptOutcome
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.jpa.test.autoconfigure.TestEntityManager
import org.springframework.boot.testcontainers.context.ImportTestcontainers
import org.springframework.data.domain.PageRequest
import org.springframework.jdbc.core.JdbcTemplate
import java.time.Instant
import org.springframework.data.domain.Sort

/**
 * Pins the curator statistics queries of [HelloAssoLinkAttemptRepository], the server-side sort of the attempts list
 * (whole period sorted before the page is cut) and the outcome CHECK (V100).
 */
@ImportTestcontainers(TestcontainersConfig::class)
class HelloAssoLinkAttemptRepositoryTest(
    @Autowired private val userRepository: UserRepository,
    @Autowired private val associationProfileRepository: AssociationProfileRepository,
    @Autowired private val repository: HelloAssoLinkAttemptRepository,
    @Autowired private val em: TestEntityManager,
    @Autowired private val jdbc: JdbcTemplate,
) : AbstractRepositoryTest() {

    private val from = Instant.parse("2026-11-01T00:00:00Z")
    private val to = Instant.parse("2026-12-01T00:00:00Z")

    private fun association(name: String): AssociationProfile {
        val user = userRepository.save(TestFixtures.associationUser(email = "hla-${System.nanoTime()}@example.com"))
        return associationProfileRepository.save(TestFixtures.associationProfile(user, name = name))
    }

    private fun attempt(association: AssociationProfile, outcome: HelloAssoLinkAttemptOutcome, at: Instant) =
        repository.save(
            HelloAssoLinkAttempt(
                associationId = association.id!!, attemptedAt = at, outcome = outcome, organizationSlug = "fc-mougins",
                organizationName = "FC Mougins", organizationType = "Association1901", associationRna = "W061006975",
            )
        )

    @Test
    fun `counts per outcome and distinct associations within the period only`() {
        val a = association("Football Club de Mougins")
        val b = association("Autre asso")
        attempt(a, HelloAssoLinkAttemptOutcome.NAME_MISMATCH, Instant.parse("2026-11-25T15:00:00Z"))
        attempt(a, HelloAssoLinkAttemptOutcome.NAME_MISMATCH, Instant.parse("2026-11-25T15:05:00Z"))
        attempt(b, HelloAssoLinkAttemptOutcome.MATCHED, Instant.parse("2026-11-20T10:00:00Z"))
        attempt(b, HelloAssoLinkAttemptOutcome.MATCHED, Instant.parse("2026-10-31T23:59:59Z")) // before the period
        attempt(b, HelloAssoLinkAttemptOutcome.MATCHED, to) // end is exclusive
        em.flush()

        val counts = repository.countByOutcome(from, to).associate { it.outcome to it.count }

        assertThat(counts).containsExactlyInAnyOrderEntriesOf(
            mapOf(HelloAssoLinkAttemptOutcome.NAME_MISMATCH to 2L, HelloAssoLinkAttemptOutcome.MATCHED to 1L)
        )
        assertThat(repository.countAssociations(from, to)).isEqualTo(2)
    }

    @Test
    fun `rows come newest first with the association name, optionally filtered by outcome`() {
        val a = association("Football Club de Mougins")
        attempt(a, HelloAssoLinkAttemptOutcome.NAME_MISMATCH, Instant.parse("2026-11-25T15:00:00Z"))
        attempt(a, HelloAssoLinkAttemptOutcome.MATCHED, Instant.parse("2026-11-26T09:00:00Z"))
        em.flush()

        val all = repository.findRows(from, to, null, HelloAssoLinkAttemptSort.DATE, Sort.Direction.DESC, PageRequest.of(0, 10))
        assertThat(all.totalElements).isEqualTo(2)
        assertThat(all.content.map { it.outcome })
            .containsExactly(HelloAssoLinkAttemptOutcome.MATCHED, HelloAssoLinkAttemptOutcome.NAME_MISMATCH)
        assertThat(all.content.first().associationName).isEqualTo("Football Club de Mougins")
        assertThat(all.content.first().organizationType).isEqualTo("Association1901")

        val mismatches = repository.findRows(from, to, HelloAssoLinkAttemptOutcome.NAME_MISMATCH, HelloAssoLinkAttemptSort.DATE, Sort.Direction.DESC, PageRequest.of(0, 10))
        assertThat(mismatches.content.single().organizationName).isEqualTo("FC Mougins")
    }

    private fun attemptAt(
        association: AssociationProfile,
        at: Instant,
        outcome: HelloAssoLinkAttemptOutcome = HelloAssoLinkAttemptOutcome.NAME_MISMATCH,
        organizationName: String? = null,
        organizationRna: String? = null,
    ) = repository.save(
        HelloAssoLinkAttempt(
            associationId = association.id!!, attemptedAt = at, outcome = outcome,
            organizationName = organizationName, organizationRna = organizationRna,
        )
    )

    /**
     * 25 attempts, one per hour; the newest carry the largest organization names (so the default newest-first page 0
     * holds the largest names), the two oldest have none, case alternates. A page-only sort cannot pass.
     */
    private fun seedOrganizations(): AssociationProfile {
        val a = association("Asso")
        (1..25).forEach { i ->
            val name = when {
                i <= 2 -> null
                i % 2 == 0 -> "org %02d".format(i)
                else -> "ORG %02d".format(i)
            }
            attemptAt(a, from.plusSeconds(3600L * i), organizationName = name)
        }
        em.flush()
        return a
    }

    @Test
    fun `organization sort runs on the whole period before paging, case-insensitive, a missing name first ascending`() {
        seedOrganizations()

        val page0 = repository.findRows(from, to, null, HelloAssoLinkAttemptSort.ORGANIZATION, Sort.Direction.ASC, PageRequest.of(0, 20))
        val page1 = repository.findRows(from, to, null, HelloAssoLinkAttemptSort.ORGANIZATION, Sort.Direction.ASC, PageRequest.of(1, 20))

        assertThat(page0.totalElements).isEqualTo(25)
        assertThat(page0.content.map { it.organizationName?.lowercase() })
            .containsExactlyElementsOf(listOf(null, null) + (3..20).map { "org %02d".format(it) })
        assertThat(page1.content.map { it.organizationName?.lowercase() })
            .containsExactlyElementsOf((21..25).map { "org %02d".format(it) })
    }

    @Test
    fun `organization sort descending puts the largest names first and a missing name last`() {
        seedOrganizations()

        val page0 = repository.findRows(from, to, null, HelloAssoLinkAttemptSort.ORGANIZATION, Sort.Direction.DESC, PageRequest.of(0, 20))
        val page1 = repository.findRows(from, to, null, HelloAssoLinkAttemptSort.ORGANIZATION, Sort.Direction.DESC, PageRequest.of(1, 20))

        assertThat(page0.content.map { it.organizationName?.lowercase() })
            .containsExactlyElementsOf((25 downTo 6).map { "org %02d".format(it) })
        assertThat(page1.content.map { it.organizationName?.lowercase() })
            .containsExactly("org 05", "org 04", "org 03", null, null)
    }

    @Test
    fun `outcome sort follows the enum declaration order, not the code's alphabetical order`() {
        val a = association("Asso")
        HelloAssoLinkAttemptOutcome.entries.reversed().forEachIndexed { i, outcome ->
            attemptAt(a, from.plusSeconds(60L * i), outcome = outcome)
        }
        em.flush()

        val asc = repository.findRows(from, to, null, HelloAssoLinkAttemptSort.OUTCOME, Sort.Direction.ASC, PageRequest.of(0, 20))
        val desc = repository.findRows(from, to, null, HelloAssoLinkAttemptSort.OUTCOME, Sort.Direction.DESC, PageRequest.of(0, 20))

        assertThat(asc.content.map { it.outcome }).containsExactlyElementsOf(HelloAssoLinkAttemptOutcome.entries)
        assertThat(desc.content.map { it.outcome }).containsExactlyElementsOf(HelloAssoLinkAttemptOutcome.entries.reversed())
    }

    @Test
    fun `association and RNA sorts run on the joined name and the stored RNA, the outcome filter still applied`() {
        val beta = association("beta asso")
        val alpha = association("Alpha asso")
        attemptAt(beta, from.plusSeconds(10), organizationRna = "W000000002")
        attemptAt(alpha, from.plusSeconds(20), organizationRna = null)
        attemptAt(beta, from.plusSeconds(30), organizationRna = "W000000001")
        attemptAt(alpha, from.plusSeconds(40), outcome = HelloAssoLinkAttemptOutcome.MATCHED, organizationRna = "W000000000")
        em.flush()

        val byAssociation = repository.findRows(
            from, to, HelloAssoLinkAttemptOutcome.NAME_MISMATCH, HelloAssoLinkAttemptSort.ASSOCIATION, Sort.Direction.ASC,
            PageRequest.of(0, 20),
        )
        assertThat(byAssociation.totalElements).isEqualTo(3)
        assertThat(byAssociation.content.map { it.associationName }).containsExactly("Alpha asso", "beta asso", "beta asso")

        val byRna = repository.findRows(
            from, to, HelloAssoLinkAttemptOutcome.NAME_MISMATCH, HelloAssoLinkAttemptSort.ORGANIZATION_RNA, Sort.Direction.ASC,
            PageRequest.of(0, 20),
        )
        assertThat(byRna.content.map { it.organizationRna }).containsExactly(null, "W000000001", "W000000002")
    }

    @Test
    fun `ties are broken by id so consecutive pages neither repeat nor skip an attempt`() {
        val a = association("Asso")
        repeat(25) { attemptAt(a, from.plusSeconds(60), organizationName = "Same") }
        em.flush()

        val ids = (0..1).flatMap { p ->
            repository.findRows(from, to, null, HelloAssoLinkAttemptSort.ORGANIZATION, Sort.Direction.ASC, PageRequest.of(p, 20))
                .content.map { it.id }
        }

        assertThat(ids).hasSize(25).doesNotHaveDuplicates()
    }

    @Test
    fun `an outcome outside the enum is refused by the CHECK constraint`() {
        val a = association("Asso")
        em.flush()

        assertThrows<Exception> {
            jdbc.update(
                "INSERT INTO helloasso_link_attempts (association_id, outcome) VALUES (?, 'SOMETHING_ELSE')",
                a.id,
            )
        }
    }
}
