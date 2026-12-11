package org.commonlink.repository

import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.transaction.support.TransactionTemplate
import java.util.UUID

/**
 * V115 (billing sprint F2) on a real PostgreSQL (real Flyway from V1, `ddl-auto: validate`): the partial index on
 * `association_profiles.siren` exists and serves the duplicate SIREN lookups. H2 builds its schema from the entities and
 * has no such index: only this class proves it.
 */
class AssociationSirenIndexPostgresTest : RealPostgresTest() {

    @Autowired private lateinit var userRepository: UserRepository
    @Autowired private lateinit var associationProfileRepository: AssociationProfileRepository
    @Autowired private lateinit var transactionTemplate: TransactionTemplate
    @Autowired private lateinit var jdbc: JdbcTemplate

    @AfterEach
    fun cleanUp() {
        jdbc.update("DELETE FROM association_profiles WHERE identifier LIKE 'V115-%'")
        jdbc.update("DELETE FROM users WHERE email LIKE 'v115-%@example.com'")
    }

    private fun profile(identifier: String, siren: String?) =
        TestFixtures.associationProfile(
            userRepository.save(TestFixtures.associationUser(email = "v115-${UUID.randomUUID()}@example.com")),
            identifier = identifier,
        ).also { it.siren = siren }

    @Test
    fun `the partial index exists on siren, restricted to non-null values`() {
        val definition = jdbc.queryForObject(
            "SELECT indexdef FROM pg_indexes WHERE indexname = 'association_profiles_siren_not_null_idx'",
            String::class.java,
        )!!
        assertTrue(definition.contains("(siren)") && definition.contains("WHERE (siren IS NOT NULL)"), definition)
    }

    @Test
    fun `the duplicate lookups run on PostgreSQL and the partial index serves the SIREN lookup`() {
        val first = associationProfileRepository.saveAndFlush(profile("V115-A", siren = "404833048"))
        val second = associationProfileRepository.saveAndFlush(profile("V115-B", siren = null))

        assertTrue(associationProfileRepository.existsBySiren("404833048"))
        assertTrue(associationProfileRepository.existsBySirenAndIdNot("404833048", second.id!!))
        assertFalse(associationProfileRepository.existsBySirenAndIdNot("404833048", first.id!!))
        assertTrue(associationProfileRepository.existsByIdentifierAndIdNot("V115-A", second.id!!))
        assertFalse(associationProfileRepository.existsByIdentifierAndIdNot("V115-A", first.id!!))

        val plan = transactionTemplate.execute {
            jdbc.execute("SET LOCAL enable_seqscan = off")
            jdbc.queryForList("EXPLAIN SELECT 1 FROM association_profiles WHERE siren = '404833048'", String::class.java)
                .joinToString("\n")
        }!!
        assertTrue(plan.contains("association_profiles_siren_not_null_idx"), plan)
    }
}
