package org.commonlink.repository

import org.commonlink.entity.AssociationProfile
import org.commonlink.entity.DirectDebitMandate
import org.commonlink.entity.DirectDebitMandateStatus
import org.commonlink.service.DirectDebitMandateStateApplier
import org.commonlink.service.DirectDebitMandateTransition
import org.commonlink.service.QontoMandate
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.dao.DataIntegrityViolationException
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.test.context.TestPropertySource
import org.springframework.transaction.support.TransactionTemplate
import java.time.Instant
import java.time.temporal.ChronoUnit
import java.util.UUID
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * V109 and the mandate state applier on a real PostgreSQL (real Flyway, `ddl-auto: validate`): the association's Qonto
 * client id stored once and unique, the status CHECK replaced by its name with exactly the enum values, a Qonto
 * mandate id looked up through its unique index, the new statuses accepted and nothing else, the `FOR NO KEY UPDATE`
 * lock executed, what [DirectDebitMandateStateApplier] writes read back, and two concurrent applies of the same
 * signature giving exactly one move even when the second request loaded the row before the first committed
 * (open-in-view: the refresh after the lock).
 *
 * Runs with a test-only compliance key (32 zero bytes, Base64), as in production: the IBAN written by the applier is
 * stored encrypted and read back in clear, also through the native lock query (audit 2026-12-06, M2).
 */
@TestPropertySource(
    properties = ["commonlink.compliance.encryption-key=AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA="]
)
class DirectDebitMandateSyncPostgresTest : RealPostgresTest() {

    @Autowired private lateinit var userRepository: UserRepository
    @Autowired private lateinit var associationProfileRepository: AssociationProfileRepository
    @Autowired private lateinit var mandateRepository: DirectDebitMandateRepository
    @Autowired private lateinit var applier: DirectDebitMandateStateApplier
    @Autowired private lateinit var transactionTemplate: TransactionTemplate
    @Autowired private lateinit var jdbc: JdbcTemplate

    private val now = Instant.now().truncatedTo(ChronoUnit.MICROS)

    @AfterEach
    fun cleanUp() {
        jdbc.update("DELETE FROM qonto_mandate_responses")
        jdbc.update("DELETE FROM direct_debit_mandate_documents")
        jdbc.update("DELETE FROM direct_debit_mandates")
        jdbc.update("DELETE FROM association_profiles WHERE identifier = 'V109-TEST'")
        jdbc.update("DELETE FROM users WHERE email LIKE 'v109-%@example.com'")
    }

    private fun association(): AssociationProfile {
        val user = userRepository.save(TestFixtures.associationUser(email = "v109-${UUID.randomUUID()}@example.com"))
        return associationProfileRepository.save(TestFixtures.associationProfile(user, identifier = "V109-TEST"))
    }

    private fun mandate(
        associationId: UUID,
        status: DirectDebitMandateStatus,
        qontoMandateId: String? = null,
        requestedAt: Instant = now,
    ) = mandateRepository.saveAndFlush(
        DirectDebitMandate(
            associationId = associationId,
            status = status,
            qontoMandateId = qontoMandateId,
            requestedBy = UUID.randomUUID(),
            requestedByEmail = "someone@example.com",
            signerName = "Marie Dupont",
            signerRole = "Trésorière",
            authorised = true,
            requestedAt = requestedAt,
            requestedIp = "203.0.113.7",
            createdAt = requestedAt,
            updatedAt = requestedAt,
        ),
    )

    private fun approved(id: String) =
        QontoMandate(id, "cl-1", "RUM-$id", "approved", "2026-12-03T10:05:00Z", null, "FR7630006000011234567890189")

    @Test
    fun `the Qonto client id is stored once - a second store keeps the first, read back from the database`() {
        val profile = association()
        assertNull(associationProfileRepository.findById(profile.id!!).get().qontoClientId)

        assertEquals(1, associationProfileRepository.setQontoClientIdIfAbsent(profile.id!!, "cl-first"))
        assertEquals(0, associationProfileRepository.setQontoClientIdIfAbsent(profile.id!!, "cl-second"))

        assertEquals("cl-first", associationProfileRepository.findById(profile.id!!).get().qontoClientId)
    }

    @Test
    fun `a deleted Qonto client id is replaced only while it is still the stored one`() {
        val profile = association()
        assertEquals(0, associationProfileRepository.replaceQontoClientId(profile.id!!, "cl-old", "cl-new"), "no id stored yet")
        associationProfileRepository.setQontoClientIdIfAbsent(profile.id!!, "cl-old")

        assertEquals(1, associationProfileRepository.replaceQontoClientId(profile.id!!, "cl-old", "cl-new"))
        assertEquals(0, associationProfileRepository.replaceQontoClientId(profile.id!!, "cl-old", "cl-late"))

        assertEquals("cl-new", associationProfileRepository.findById(profile.id!!).get().qontoClientId)
    }

    @Test
    fun `one Qonto client id belongs to one association only`() {
        val first = association()
        val second = association()
        associationProfileRepository.setQontoClientIdIfAbsent(first.id!!, "cl-shared")

        assertThrows(DataIntegrityViolationException::class.java) {
            associationProfileRepository.setQontoClientIdIfAbsent(second.id!!, "cl-shared")
        }
    }

    @Test
    fun `V109 statuses accepted by the CHECK, an undocumented one refused`() {
        val associationId = association().id!!
        listOf(DirectDebitMandateStatus.EXPIRED, DirectDebitMandateStatus.DECLINED, DirectDebitMandateStatus.UNRECOGNISED)
            .forEach { status ->
                val id = mandate(associationId, status).id!!
                assertEquals(status, mandateRepository.findById(id).get().status)
            }
        val row = mandate(associationId, DirectDebitMandateStatus.CANCELED).id!!

        assertThrows(DataIntegrityViolationException::class.java) {
            jdbc.update("UPDATE direct_debit_mandates SET status = 'SIGNED' WHERE id = ?", row)
        }
    }

    @Test
    fun `the status CHECK is the latest one (V112) - its name and exactly the enum values`() {
        val definition = jdbc.queryForObject(
            "SELECT pg_get_constraintdef(oid) FROM pg_constraint WHERE conname = 'direct_debit_mandates_status_check'",
            String::class.java,
        )!!
        val listed = Regex("'([A-Z_]+)'").findAll(definition).map { it.groupValues[1] }.toSet()

        assertEquals(DirectDebitMandateStatus.entries.map { it.name }.toSet(), listed)
    }

    @Test
    fun `a Qonto mandate id is known once a row carries it`() {
        val associationId = association().id!!
        mandate(associationId, DirectDebitMandateStatus.PENDING_SIGNATURE, qontoMandateId = "q-known")

        assertTrue(mandateRepository.existsByQontoMandateId("q-known"))
        assertFalse(mandateRepository.existsByQontoMandateId("q-orphan"))
    }

    @Test
    fun `the lock query runs and returns the row`() {
        val id = mandate(association().id!!, DirectDebitMandateStatus.REQUESTED).id!!

        val locked = transactionTemplate.execute { mandateRepository.lockById(id) }

        assertEquals(id, locked!!.id)
        assertNull(transactionTemplate.execute { mandateRepository.lockById(UUID.randomUUID()) })
    }

    @Test
    fun `creation then signature then revocation - every field read back from the database`() {
        val id = mandate(association().id!!, DirectDebitMandateStatus.REQUESTED).id!!

        applier.apply(id, QontoMandate("q-1", "cl-1", "RUM-1", "pending_signature", null, "https://pay.qonto.com/m/q-1", null))
        val pending = mandateRepository.findById(id).get()
        assertEquals(DirectDebitMandateStatus.PENDING_SIGNATURE, pending.status)
        assertEquals("q-1", pending.qontoMandateId)
        assertEquals("cl-1", pending.qontoClientId)
        assertEquals("RUM-1", pending.uniqueMandateReference)

        assertTrue(applier.apply(id, approved("q-1")).changed)
        val signed = mandateRepository.findById(id).get()
        assertEquals(DirectDebitMandateStatus.APPROVED, signed.status)
        assertEquals(Instant.parse("2026-12-03T10:05:00Z"), signed.signedAt)
        assertEquals("FR7630006000011234567890189", signed.iban)
        assertNull(signed.revokedAt)
        val rawIban = jdbc.queryForObject("SELECT iban FROM direct_debit_mandates WHERE id = ?", String::class.java, id)!!
        assertTrue(rawIban.startsWith("v1:") && !rawIban.contains("FR76"), "the IBAN is stored encrypted")
        assertEquals("FR7630006000011234567890189", transactionTemplate.execute { mandateRepository.lockById(id) }!!.iban)

        assertTrue(applier.apply(id, QontoMandate("q-1", "cl-1", "RUM-1", "canceled", null, null, null)).changed)
        val revoked = mandateRepository.findById(id).get()
        assertEquals(DirectDebitMandateStatus.CANCELED, revoked.status)
        assertNotNull(revoked.revokedAt)
    }

    @Test
    fun `stale request closed, recent one kept, creation failure only from REQUESTED`() {
        val associationId = association().id!!
        val stale = mandate(associationId, DirectDebitMandateStatus.REQUESTED, requestedAt = now.minusSeconds(600)).id!!

        assertFalse(applier.closeIfStale(stale, now.minusSeconds(900)).changed)
        assertTrue(applier.closeIfStale(stale, now.minusSeconds(300)).changed)
        assertEquals(DirectDebitMandateStatus.CREATION_FAILED, mandateRepository.findById(stale).get().status)

        val pending = mandate(associationId, DirectDebitMandateStatus.PENDING_SIGNATURE, qontoMandateId = "q-2").id!!
        assertFalse(applier.markCreationFailed(pending).changed)
        assertEquals(DirectDebitMandateStatus.PENDING_SIGNATURE, mandateRepository.findById(pending).get().status)
    }

    @Test
    fun `two concurrent applies of the same signature - one move, the second waits for the lock and sees it`() {
        val id = mandate(association().id!!, DirectDebitMandateStatus.PENDING_SIGNATURE, qontoMandateId = "q-c").id!!
        val firstApplied = CountDownLatch(1)
        val releaseFirst = CountDownLatch(1)
        val secondLoaded = CountDownLatch(1)

        val first = CompletableFuture.supplyAsync {
            transactionTemplate.execute {
                applier.apply(id, approved("q-c")).also {
                    firstApplied.countDown()
                    check(releaseFirst.await(10, TimeUnit.SECONDS)) { "first apply never released" }
                }
            }!!
        }
        assertTrue(firstApplied.await(10, TimeUnit.SECONDS))
        val second = CompletableFuture.supplyAsync {
            transactionTemplate.execute {
                // Loaded before the first commits, as an earlier read of the same request would (open-in-view).
                assertEquals(DirectDebitMandateStatus.PENDING_SIGNATURE, mandateRepository.findById(id).get().status)
                secondLoaded.countDown()
                applier.apply(id, approved("q-c"))
            }!!
        }
        assertTrue(secondLoaded.await(10, TimeUnit.SECONDS))
        Thread.sleep(300)
        assertFalse(second.isDone, "the second apply waits for the first one's row lock")
        releaseFirst.countDown()

        val moves: List<DirectDebitMandateTransition> = listOf(first.get(10, TimeUnit.SECONDS), second.get(10, TimeUnit.SECONDS))
        assertEquals(listOf(true, false), moves.map { it.changed })
        assertEquals(DirectDebitMandateStatus.APPROVED, moves[1].from)
        assertEquals(DirectDebitMandateStatus.APPROVED, mandateRepository.findById(id).get().status)
    }
}
