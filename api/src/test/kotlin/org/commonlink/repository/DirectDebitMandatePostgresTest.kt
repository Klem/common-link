package org.commonlink.repository

import org.commonlink.entity.AssociationProfile
import org.commonlink.entity.DirectDebitMandate
import org.commonlink.entity.DirectDebitMandateStatus
import org.commonlink.entity.QontoMandateResponseKind
import org.commonlink.exception.DirectDebitMandateConflictException
import org.commonlink.exception.DirectDebitMandateErrorCode
import org.commonlink.service.DirectDebitMandateTraceService
import org.commonlink.service.QontoMandateResponseStore
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.dao.DataIntegrityViolationException
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.transaction.support.TransactionTemplate
import java.time.Instant
import java.time.temporal.ChronoUnit
import java.util.UUID

/**
 * V108 on a real PostgreSQL (real Flyway, `ddl-auto: validate`): the trace round trip through
 * [DirectDebitMandateTraceService] (place of signature of V110 included, null on a row without one), the in-flight index translated into a coded 409, the APPROVED index, the CHECK
 * constraints on status, authorisation and response kind, what Qonto returns read back, the unique Qonto mandate id
 * and RUM, the newest-first listing, the raw responses read back byte for byte, and a response kept when the caller
 * rolls back ([QontoMandateResponseStore] in `REQUIRES_NEW`).
 */
class DirectDebitMandatePostgresTest : RealPostgresTest() {

    @Autowired private lateinit var userRepository: UserRepository
    @Autowired private lateinit var associationProfileRepository: AssociationProfileRepository
    @Autowired private lateinit var mandateRepository: DirectDebitMandateRepository
    @Autowired private lateinit var responseRepository: QontoMandateResponseRepository
    @Autowired private lateinit var traceService: DirectDebitMandateTraceService
    @Autowired private lateinit var responseStore: QontoMandateResponseStore
    @Autowired private lateinit var transactionTemplate: TransactionTemplate
    @Autowired private lateinit var jdbc: JdbcTemplate

    private val now = Instant.now().truncatedTo(ChronoUnit.MICROS)

    @AfterEach
    fun cleanUp() {
        jdbc.update("DELETE FROM qonto_mandate_responses")
        jdbc.update("DELETE FROM direct_debit_mandate_documents")
        jdbc.update("DELETE FROM direct_debit_mandates")
        jdbc.update("DELETE FROM association_profiles WHERE identifier = 'V108-TEST'")
        jdbc.update("DELETE FROM users WHERE email LIKE 'v108-%@example.com'")
    }

    private fun association(): AssociationProfile {
        val user = userRepository.save(TestFixtures.associationUser(email = "v108-${UUID.randomUUID()}@example.com"))
        return associationProfileRepository.save(TestFixtures.associationProfile(user, identifier = "V108-TEST"))
    }

    private fun request(profile: AssociationProfile) =
        traceService.recordSignatureRequest(profile.user.id!!, "Marie Dupont", "Trésorière", " Poitiers ", true, "203.0.113.7")

    private fun mandate(
        associationId: UUID,
        status: DirectDebitMandateStatus,
        qontoMandateId: String? = null,
        reference: String? = null,
        createdAt: Instant = now,
    ) =
        DirectDebitMandate(
            associationId = associationId,
            status = status,
            qontoMandateId = qontoMandateId,
            uniqueMandateReference = reference,
            requestedBy = UUID.randomUUID(),
            requestedByEmail = "someone@example.com",
            signerName = "Marie Dupont",
            signerRole = "Trésorière",
            authorised = true,
            requestedAt = now,
            requestedIp = "203.0.113.7",
            createdAt = createdAt,
            updatedAt = createdAt,
        )

    @Test
    fun `a signature request round-trips its trace and remembers the signer on the profile`() {
        val profile = association()
        val before = associationProfileRepository.findById(profile.id!!).get()
        assertNull(before.debitMandateSignerName)
        assertNull(before.debitMandateSignerRole)

        val id = request(profile).id!!

        val reloaded = mandateRepository.findById(id).get()
        assertEquals(profile.id, reloaded.associationId)
        assertEquals(DirectDebitMandateStatus.REQUESTED, reloaded.status)
        assertEquals(profile.user.id, reloaded.requestedBy)
        assertEquals(profile.user.email, reloaded.requestedByEmail)
        assertEquals("Marie Dupont", reloaded.signerName)
        assertEquals("Trésorière", reloaded.signerRole)
        assertEquals("Poitiers", reloaded.signaturePlace)
        assertTrue(reloaded.authorised)
        assertEquals("203.0.113.7", reloaded.requestedIp)
        assertEquals(reloaded.requestedAt, reloaded.createdAt)
        assertNull(reloaded.qontoMandateId)
        assertNull(reloaded.signedAt)
        assertNull(reloaded.iban)
        assertNull(reloaded.revokedAt)
        assertNull(reloaded.lastDebitPresentedAt)
        val reloadedProfile = associationProfileRepository.findById(profile.id!!).get()
        assertEquals("Marie Dupont", reloadedProfile.debitMandateSignerName)
        assertEquals("Trésorière", reloadedProfile.debitMandateSignerRole)
        assertEquals(listOf(id), mandateRepository.findByAssociationIdOrderByCreatedAtDesc(profile.id!!).map { it.id })
    }

    @Test
    fun `a second request while one is in flight answers 409 SIGNATURE_ALREADY_IN_PROGRESS`() {
        val profile = association()
        request(profile)

        val ex = assertThrows(DirectDebitMandateConflictException::class.java) { request(profile) }

        assertEquals(DirectDebitMandateErrorCode.SIGNATURE_ALREADY_IN_PROGRESS.name, ex.errorCode)
        assertEquals(1, mandateRepository.findByAssociationIdOrderByCreatedAtDesc(profile.id!!).size)
    }

    @Test
    fun `PENDING_SIGNATURE holds the slot, CREATION_FAILED frees it`() {
        val associationId = association().id!!
        val failed = mandateRepository.saveAndFlush(mandate(associationId, DirectDebitMandateStatus.REQUESTED))
        failed.status = DirectDebitMandateStatus.CREATION_FAILED
        mandateRepository.saveAndFlush(failed)

        mandateRepository.saveAndFlush(mandate(associationId, DirectDebitMandateStatus.PENDING_SIGNATURE))

        assertThrows(DataIntegrityViolationException::class.java) {
            mandateRepository.saveAndFlush(mandate(associationId, DirectDebitMandateStatus.REQUESTED))
        }
    }

    @Test
    fun `one APPROVED mandate per association, alongside one in flight (replacement)`() {
        val associationId = association().id!!
        mandateRepository.saveAndFlush(mandate(associationId, DirectDebitMandateStatus.APPROVED))
        mandateRepository.saveAndFlush(mandate(associationId, DirectDebitMandateStatus.PENDING_SIGNATURE))
        mandateRepository.saveAndFlush(mandate(associationId, DirectDebitMandateStatus.CANCELED))

        assertThrows(DataIntegrityViolationException::class.java) {
            mandateRepository.saveAndFlush(mandate(associationId, DirectDebitMandateStatus.APPROVED))
        }
        val statuses = mandateRepository.findByAssociationIdOrderByCreatedAtDesc(associationId).map { it.status }.toSet()
        assertEquals(
            setOf(
                DirectDebitMandateStatus.APPROVED,
                DirectDebitMandateStatus.PENDING_SIGNATURE,
                DirectDebitMandateStatus.CANCELED,
            ),
            statuses,
        )
    }

    @Test
    fun `what Qonto returns round-trips on the mandate`() {
        val associationId = association().id!!
        val qontoSignedAt = Instant.parse("2026-12-03T09:41:07.123456789Z")
        val saved = mandateRepository.saveAndFlush(mandate(associationId, DirectDebitMandateStatus.PENDING_SIGNATURE))
        saved.apply {
            status = DirectDebitMandateStatus.APPROVED
            qontoMandateId = "7f0c1d2e-3b4a-4c5d-8e9f-0a1b2c3d4e5f"
            qontoClientId = "1a2b3c4d-5e6f-4a7b-8c9d-0e1f2a3b4c5d"
            uniqueMandateReference = "RUM-COMMONLINK-000042"
            signedAt = qontoSignedAt.truncatedTo(ChronoUnit.MICROS)
            iban = "FR7630006000011234567890189"
            revokedAt = now.plusSeconds(60)
            lastDebitPresentedAt = now.plusSeconds(120)
        }
        mandateRepository.saveAndFlush(saved)

        val reloaded = mandateRepository.findById(saved.id!!).get()

        assertEquals(DirectDebitMandateStatus.APPROVED, reloaded.status)
        assertEquals("7f0c1d2e-3b4a-4c5d-8e9f-0a1b2c3d4e5f", reloaded.qontoMandateId)
        assertEquals("1a2b3c4d-5e6f-4a7b-8c9d-0e1f2a3b4c5d", reloaded.qontoClientId)
        assertEquals("RUM-COMMONLINK-000042", reloaded.uniqueMandateReference)
        assertEquals(Instant.parse("2026-12-03T09:41:07.123456Z"), reloaded.signedAt)
        assertEquals("FR7630006000011234567890189", reloaded.iban)
        assertEquals(now.plusSeconds(60), reloaded.revokedAt)
        assertEquals(now.plusSeconds(120), reloaded.lastDebitPresentedAt)
        // A row without a place (requested before V110) reads back as null.
        assertNull(reloaded.signaturePlace)
    }

    @Test
    fun `an association's mandates are listed newest first`() {
        val associationId = association().id!!
        val older = mandateRepository.saveAndFlush(
            mandate(associationId, DirectDebitMandateStatus.CANCELED, createdAt = now.minusSeconds(3600)),
        ).id
        val newer = mandateRepository.saveAndFlush(mandate(associationId, DirectDebitMandateStatus.CANCELED)).id
        val oldest = mandateRepository.saveAndFlush(
            mandate(associationId, DirectDebitMandateStatus.CANCELED, createdAt = now.minusSeconds(7200)),
        ).id

        assertEquals(
            listOf(newer, older, oldest),
            mandateRepository.findByAssociationIdOrderByCreatedAtDesc(associationId).map { it.id },
        )
    }

    @Test
    fun `a RUM is stored once`() {
        val associationId = association().id!!
        mandateRepository.saveAndFlush(mandate(associationId, DirectDebitMandateStatus.CANCELED, reference = "RUM-1"))

        assertThrows(DataIntegrityViolationException::class.java) {
            mandateRepository.saveAndFlush(mandate(associationId, DirectDebitMandateStatus.CANCELED, reference = "RUM-1"))
        }
    }

    @Test
    fun `a Qonto mandate id is stored once`() {
        val associationId = association().id!!
        mandateRepository.saveAndFlush(mandate(associationId, DirectDebitMandateStatus.CANCELED, "qonto-1"))

        assertThrows(DataIntegrityViolationException::class.java) {
            mandateRepository.saveAndFlush(mandate(associationId, DirectDebitMandateStatus.CANCELED, "qonto-1"))
        }
    }

    @Test
    fun `the CHECK constraints refuse an unknown status and an unticked authorisation`() {
        val associationId = association().id!!
        val insert = "INSERT INTO direct_debit_mandates (id, association_id, status, requested_by, " +
            "requested_by_email, signer_name, signer_role, authorised, requested_at, requested_ip, created_at, " +
            "updated_at) VALUES (?, ?, ?, ?, 'x@example.com', 'n', 'r', ?, now(), '127.0.0.1', now(), now())"

        assertThrows(DataIntegrityViolationException::class.java) {
            jdbc.update(insert, UUID.randomUUID(), associationId, "SIGNED", UUID.randomUUID(), true)
        }
        assertThrows(DataIntegrityViolationException::class.java) {
            jdbc.update(insert, UUID.randomUUID(), associationId, "CANCELED", UUID.randomUUID(), false)
        }
        assertEquals(1, jdbc.update(insert, UUID.randomUUID(), associationId, "CANCELED", UUID.randomUUID(), true))
    }

    @Test
    fun `raw responses read back byte for byte, in reception order, and the kind CHECK holds`() {
        val mandateId = request(association()).id!!
        val created = "{\"mandate\":{ \"id\" : \"m-1\",\n  \"iban\":\"FR7630006000011234567890189\", \"status\":\"pending_signature\"}}"
        val reread = "{\"mandate\":{\"id\":\"m-1\",\"status\":\"approved\"}}"

        val first = responseStore.record(mandateId, QontoMandateResponseKind.CREATE, 201, created)
        responseStore.record(mandateId, QontoMandateResponseKind.WEBHOOK, null, reread)

        val stored = responseRepository.findByMandateIdOrderByReceivedAtAsc(mandateId)
        assertEquals(listOf(created, reread), stored.map { it.body })
        assertEquals(listOf(201, null), stored.map { it.httpStatus })
        assertEquals(
            listOf(QontoMandateResponseKind.CREATE, QontoMandateResponseKind.WEBHOOK),
            stored.map { it.kind },
        )
        assertFalse(first.toString().contains("FR76"), "toString never prints the body")
        assertThrows(DataIntegrityViolationException::class.java) {
            jdbc.update(
                "INSERT INTO qonto_mandate_responses (id, mandate_id, kind, body, received_at) " +
                    "VALUES (?, ?, 'REFUND', '{}', now())",
                UUID.randomUUID(), mandateId,
            )
        }
    }

    @Test
    fun `a stored response survives the rollback of its caller`() {
        val mandateId = request(association()).id!!

        assertThrows(IllegalStateException::class.java) {
            transactionTemplate.executeWithoutResult {
                responseStore.record(mandateId, QontoMandateResponseKind.READ, 200, "{}")
                throw IllegalStateException("mapping failed after the response was stored")
            }
        }

        assertEquals(1, responseRepository.findByMandateIdOrderByReceivedAtAsc(mandateId).size)
    }

    @Test
    fun `toString prints neither the IBAN nor the trace`() {
        val m = mandate(UUID.randomUUID(), DirectDebitMandateStatus.APPROVED).apply { iban = "FR7630006000011234567890189" }

        val text = m.toString()

        assertFalse(text.contains("FR76"))
        assertFalse(text.contains("Marie"))
        assertFalse(text.contains("203.0.113.7"))
    }
}
