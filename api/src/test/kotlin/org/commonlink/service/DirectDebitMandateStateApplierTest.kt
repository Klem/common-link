package org.commonlink.service

import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import io.mockk.verifyOrder
import jakarta.persistence.EntityManager
import org.commonlink.entity.DirectDebitMandate
import org.commonlink.entity.DirectDebitMandateStatus
import org.commonlink.entity.DirectDebitMandateStatus.APPROVED
import org.commonlink.entity.DirectDebitMandateStatus.CANCELED
import org.commonlink.entity.DirectDebitMandateStatus.CREATION_FAILED
import org.commonlink.entity.DirectDebitMandateStatus.DECLINED
import org.commonlink.entity.DirectDebitMandateStatus.EXPIRED
import org.commonlink.entity.DirectDebitMandateStatus.PENDING_SIGNATURE
import org.commonlink.entity.DirectDebitMandateStatus.REPLACED
import org.commonlink.entity.DirectDebitMandateEndReason
import org.commonlink.entity.DirectDebitMandateStatus.REQUESTED
import org.commonlink.entity.DirectDebitMandateStatus.UNRECOGNISED
import org.commonlink.event.DirectDebitMandateApprovedEvent
import org.commonlink.event.DirectDebitMandateReplacedEvent
import org.commonlink.exception.NotFoundException
import org.commonlink.repository.DirectDebitMandateRepository
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.springframework.context.ApplicationEventPublisher
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import java.time.temporal.ChronoUnit
import java.util.UUID

/**
 * [DirectDebitMandateStateApplier]: Qonto's statuses mapped (decision 27, `signed` not taken for `approved`), states
 * moving forward only, the signature date read as a date-time or a date, and what [DirectDebitMandateStateApplier.apply]
 * writes on mocks, a signed replacement included (the previous mandate `REPLACED` and flushed first). The row lock and
 * concurrent applies are proven on PostgreSQL by `DirectDebitMandateSyncPostgresTest`, the replacement against the
 * partial unique index by `DirectDebitMandateWebhookPostgresTest`.
 */
class DirectDebitMandateStateApplierTest {

    private val repository = mockk<DirectDebitMandateRepository>()
    private val entityManager = mockk<EntityManager>(relaxed = true)
    private val events = mockk<ApplicationEventPublisher>(relaxed = true)
    private val applier = DirectDebitMandateStateApplier(repository, entityManager, events)
    private val now = Instant.parse("2026-12-03T15:00:00.123456789Z")
    private val mandateId = UUID.randomUUID()

    private fun mandate(status: DirectDebitMandateStatus, qontoMandateId: String? = null) = DirectDebitMandate(
        id = mandateId, associationId = UUID.randomUUID(), status = status, qontoMandateId = qontoMandateId,
        requestedBy = UUID.randomUUID(), requestedByEmail = "compte@asso.example", signerName = "Marie Dupont",
        signerRole = "Trésorière", authorised = true, requestedAt = Instant.parse("2026-12-03T14:00:00Z"),
        requestedIp = "203.0.113.7", createdAt = Instant.parse("2026-12-03T14:00:00Z"),
        updatedAt = Instant.parse("2026-12-03T14:00:00Z"),
    )

    private fun qonto(
        status: String,
        id: String = "q-1",
        signatureDate: String? = null,
        iban: String? = null,
        reference: String? = "RUM-1",
    ) = QontoMandate(id, "cl-1", reference, status, signatureDate, null, iban)

    @BeforeEach
    fun setUp() {
        applier.clock = Clock.fixed(now, ZoneOffset.UTC)
        every { repository.save(any()) } answers { firstArg() }
        every { repository.saveAndFlush(any()) } answers { firstArg() }
        // No other signed mandate by default: a move to APPROVED is a first signature.
        every { repository.findFirstByAssociationIdAndStatusIn(any(), listOf(APPROVED)) } returns null
    }

    // ── companion ────────────────────────────────────────────────────────────────────────────────────────────────

    @Test
    fun `Qonto statuses - documented and schema ones mapped, anything else unrecognised, signed included`() {
        assertEquals(PENDING_SIGNATURE, DirectDebitMandateStateApplier.statusOf("pending_signature"))
        assertEquals(APPROVED, DirectDebitMandateStateApplier.statusOf("approved"))
        assertEquals(CANCELED, DirectDebitMandateStateApplier.statusOf("canceled"))
        assertEquals(EXPIRED, DirectDebitMandateStateApplier.statusOf("expired"))
        assertEquals(DECLINED, DirectDebitMandateStateApplier.statusOf("declined"))
        listOf("signed", "APPROVED", "", null).forEach {
            assertEquals(UNRECOGNISED, DirectDebitMandateStateApplier.statusOf(it), "status $it")
        }
    }

    @Test
    fun `moves - forward only, a final state never moves, a signed mandate only ends`() {
        val all = DirectDebitMandateStatus.entries
        DirectDebitMandateStateApplier.FINAL_STATUSES.forEach { from ->
            all.forEach { to -> assertFalse(DirectDebitMandateStateApplier.allowed(from, to), "$from → $to") }
        }
        all.forEach { to ->
            assertEquals(to == CANCELED || to == EXPIRED, DirectDebitMandateStateApplier.allowed(APPROVED, to), "APPROVED → $to")
            assertEquals(
                to in setOf(CANCELED, EXPIRED, DECLINED, UNRECOGNISED),
                DirectDebitMandateStateApplier.allowed(REPLACED, to),
                "REPLACED → $to",
            )
            assertEquals(to != REQUESTED, DirectDebitMandateStateApplier.allowed(REQUESTED, to), "REQUESTED → $to")
            assertEquals(
                to !in setOf(PENDING_SIGNATURE, REQUESTED, CREATION_FAILED),
                DirectDebitMandateStateApplier.allowed(PENDING_SIGNATURE, to),
                "PENDING_SIGNATURE → $to",
            )
        }
    }

    @Test
    fun `signature date - date-time with offset, date alone at UTC midnight, absent or unreadable null`() {
        assertEquals(Instant.parse("2026-12-03T09:05:00.123456Z"), DirectDebitMandateStateApplier.signatureInstantOf("2026-12-03T10:05:00.1234567+01:00"))
        assertEquals(Instant.parse("2026-12-03T00:00:00Z"), DirectDebitMandateStateApplier.signatureInstantOf("2026-12-03"))
        assertNull(DirectDebitMandateStateApplier.signatureInstantOf(null))
        assertNull(DirectDebitMandateStateApplier.signatureInstantOf(" "))
        assertNull(DirectDebitMandateStateApplier.signatureInstantOf("03/12/2026"))
    }

    // ── apply ────────────────────────────────────────────────────────────────────────────────────────────────────

    @Test
    fun `apply - locks then refreshes the row before reading it`() {
        val row = mandate(REQUESTED)
        every { repository.lockById(mandateId) } returns row

        applier.apply(mandateId, qonto("pending_signature"))

        verifyOrder {
            repository.lockById(mandateId)
            entityManager.refresh(row)
            repository.save(row)
        }
    }

    @Test
    fun `apply - signature writes status, ids, RUM, signature date and IBAN`() {
        val row = mandate(PENDING_SIGNATURE, qontoMandateId = "q-1")
        every { repository.lockById(mandateId) } returns row

        val transition = applier.apply(
            mandateId,
            qonto("approved", signatureDate = "2026-12-03T10:05:00Z", iban = "FR7630006000011234567890189"),
        )

        assertTrue(transition.changed)
        assertEquals(APPROVED, row.status)
        assertEquals("cl-1", row.qontoClientId)
        assertEquals("RUM-1", row.uniqueMandateReference)
        assertEquals(Instant.parse("2026-12-03T10:05:00Z"), row.signedAt)
        assertEquals("FR7630006000011234567890189", row.iban)
        assertNull(row.revokedAt)
        assertEquals(Instant.parse("2026-12-03T15:00:00.123456Z"), row.updatedAt)
    }

    @Test
    fun `apply - a signed mandate canceled at Qonto gets its revocation time`() {
        val row = mandate(APPROVED, qontoMandateId = "q-1")
        every { repository.lockById(mandateId) } returns row

        assertTrue(applier.apply(mandateId, qonto("canceled")).changed)

        assertEquals(CANCELED, row.status)
        assertEquals(Instant.parse("2026-12-03T15:00:00.123456Z"), row.revokedAt)
        assertEquals(DirectDebitMandateEndReason.CANCELED_OUTSIDE, row.endReason)
    }

    @Test
    fun `end reason - the reason requested before the call is recorded, whichever re-read applies the cancellation`() {
        // A webhook re-read applies the cancellation before the one that follows our own call: the request still wins.
        val row = mandate(APPROVED, qontoMandateId = "q-1").apply { endReasonRequested = DirectDebitMandateEndReason.REVOKED_BY_ASSOCIATION }
        every { repository.lockById(mandateId) } returns row

        applier.apply(mandateId, qonto("canceled"))
        applier.apply(mandateId, qonto("canceled"))

        assertEquals(DirectDebitMandateEndReason.REVOKED_BY_ASSOCIATION, row.endReason)
    }

    @Test
    fun `end reason - never overwritten, and none for a request canceled before its signature`() {
        val ended = mandate(APPROVED, qontoMandateId = "q-1").apply { endReason = DirectDebitMandateEndReason.REVOKED_BY_BANK }
        every { repository.lockById(mandateId) } returns ended
        applier.apply(mandateId, qonto("canceled"))
        assertEquals(DirectDebitMandateEndReason.REVOKED_BY_BANK, ended.endReason)

        val pending = mandate(PENDING_SIGNATURE, qontoMandateId = "q-1").apply { endReasonRequested = DirectDebitMandateEndReason.REVOKED_BY_ASSOCIATION }
        every { repository.lockById(mandateId) } returns pending
        applier.apply(mandateId, qonto("canceled"))
        assertEquals(CANCELED, pending.status)
        assertNull(pending.endReason)
    }

    @Test
    fun `end request - written under the lock, withdrawn only when it is still the same request`() {
        val row = mandate(APPROVED, qontoMandateId = "q-1")
        every { repository.lockById(mandateId) } returns row

        applier.requestEnd(mandateId, DirectDebitMandateEndReason.REVOKED_BY_ASSOCIATION)
        assertEquals(DirectDebitMandateEndReason.REVOKED_BY_ASSOCIATION, row.endReasonRequested)

        applier.withdrawEndRequest(mandateId, DirectDebitMandateEndReason.REVOKED_BY_BANK)
        assertEquals(DirectDebitMandateEndReason.REVOKED_BY_ASSOCIATION, row.endReasonRequested)

        applier.withdrawEndRequest(mandateId, DirectDebitMandateEndReason.REVOKED_BY_ASSOCIATION)
        assertNull(row.endReasonRequested)
        verify { entityManager.refresh(row) }
    }

    @Test
    fun `apply - a stale re-read moves nothing and only fills empty fields`() {
        val row = mandate(APPROVED, qontoMandateId = "q-1").apply { uniqueMandateReference = "RUM-KEPT" }
        every { repository.lockById(mandateId) } returns row

        val transition = applier.apply(mandateId, qonto("pending_signature", reference = "RUM-OTHER", iban = "FR76X"))

        assertFalse(transition.changed)
        assertEquals(APPROVED, transition.to)
        assertEquals(APPROVED, row.status)
        assertEquals("RUM-KEPT", row.uniqueMandateReference)
        assertEquals("FR76X", row.iban)
    }

    @Test
    fun `apply - another Qonto mandate than the recorded one is refused, nothing saved`() {
        every { repository.lockById(mandateId) } returns mandate(PENDING_SIGNATURE, qontoMandateId = "q-1")

        assertThrows<IllegalStateException> { applier.apply(mandateId, qonto("approved", id = "q-2")) }
        verify(exactly = 0) { repository.save(any()) }
    }

    @Test
    fun `apply - unknown mandate is a NotFoundException`() {
        every { repository.lockById(mandateId) } returns null

        assertThrows<NotFoundException> { applier.apply(mandateId, qonto("approved")) }
    }

    @Test
    fun `creation failed - closes a REQUESTED mandate only`() {
        val requested = mandate(REQUESTED)
        every { repository.lockById(mandateId) } returns requested
        assertEquals(CREATION_FAILED, applier.markCreationFailed(mandateId).to)
        assertEquals(CREATION_FAILED, requested.status)

        val pending = mandate(PENDING_SIGNATURE, qontoMandateId = "q-1")
        every { repository.lockById(mandateId) } returns pending
        assertFalse(applier.markCreationFailed(mandateId).changed)
        assertEquals(PENDING_SIGNATURE, pending.status)
    }

    @Test
    fun `stale request - closed only when requested before the cutoff`() {
        val row = mandate(REQUESTED)
        every { repository.lockById(mandateId) } returns row

        assertFalse(applier.closeIfStale(mandateId, row.requestedAt).changed)
        assertEquals(REQUESTED, row.status)
        assertTrue(applier.closeIfStale(mandateId, row.requestedAt.plusSeconds(1)).changed)
        assertEquals(CREATION_FAILED, row.status)
    }

    @Test
    fun `unknown at Qonto - a pending mandate is closed as UNRECOGNISED, any other status is kept`() {
        val pending = mandate(PENDING_SIGNATURE, qontoMandateId = "q-1")
        every { repository.lockById(mandateId) } returns pending
        val closed = applier.markVanished(mandateId)
        assertEquals(PENDING_SIGNATURE, closed.from)
        assertEquals(UNRECOGNISED, closed.to)
        assertEquals(UNRECOGNISED, pending.status)
        assertEquals(now.truncatedTo(ChronoUnit.MICROS), pending.updatedAt)

        listOf(APPROVED, REQUESTED, CANCELED, UNRECOGNISED).forEach { status ->
            val row = mandate(status, qontoMandateId = "q-1")
            every { repository.lockById(mandateId) } returns row
            assertFalse(applier.markVanished(mandateId).changed, "status $status")
            assertEquals(status, row.status)
        }
        verify(exactly = 1) { repository.save(any()) }
    }

    // ── approval event (S4) ──────────────────────────────────────────────────────────────────────────────────────

    @Test
    fun `apply - a move to APPROVED publishes the approval event once`() {
        every { repository.lockById(mandateId) } returns mandate(PENDING_SIGNATURE, qontoMandateId = "q-1")

        applier.apply(mandateId, qonto("approved", signatureDate = "2026-12-04"))

        verify(exactly = 1) { events.publishEvent(DirectDebitMandateApprovedEvent(mandateId)) }
    }

    @Test
    fun `apply - no event without a move, nor for a move to another status`() {
        every { repository.lockById(mandateId) } returns mandate(APPROVED, qontoMandateId = "q-1")
        applier.apply(mandateId, qonto("approved"))

        every { repository.lockById(mandateId) } returns mandate(PENDING_SIGNATURE, qontoMandateId = "q-1")
        applier.apply(mandateId, qonto("canceled"))

        every { repository.lockById(mandateId) } returns mandate(REQUESTED)
        applier.apply(mandateId, qonto("pending_signature"))

        verify(exactly = 0) { events.publishEvent(any<Any>()) }
    }

    // ── replacement (S6.1) ──────────────────────────────────────────────────────────────────────────────────────────

    /** The association's signed mandate being replaced: another id, same association as [row]. */
    private fun previousOf(row: DirectDebitMandate) = DirectDebitMandate(
        id = UUID.randomUUID(), associationId = row.associationId, status = APPROVED, qontoMandateId = "q-old",
        requestedBy = UUID.randomUUID(), requestedByEmail = "compte@asso.example", signerName = "Marie Dupont",
        signerRole = "Trésorière", authorised = true, requestedAt = Instant.parse("2026-01-03T14:00:00Z"),
        requestedIp = "203.0.113.7", createdAt = Instant.parse("2026-01-03T14:00:00Z"),
        updatedAt = Instant.parse("2026-01-03T14:00:00Z"),
    )

    @Test
    fun `replacement - the previous signed mandate becomes REPLACED and is flushed before the new one is written`() {
        val row = mandate(PENDING_SIGNATURE, qontoMandateId = "q-1")
        val previous = previousOf(row)
        every { repository.lockById(mandateId) } returns row
        every { repository.findFirstByAssociationIdAndStatusIn(row.associationId, listOf(APPROVED)) } returns previous
        every { repository.lockById(previous.id!!) } returns previous

        val transition = applier.apply(mandateId, qonto("approved", signatureDate = "2026-12-03"))

        assertEquals(APPROVED, transition.to)
        assertEquals(REPLACED, previous.status)
        assertEquals(now.truncatedTo(ChronoUnit.MICROS), previous.revokedAt)
        assertEquals(DirectDebitMandateEndReason.REPLACED, previous.endReason)
        verifyOrder {
            repository.lockById(previous.id!!)
            entityManager.refresh(previous)
            repository.saveAndFlush(previous)
            repository.save(row)
        }
        verify(exactly = 1) { events.publishEvent(DirectDebitMandateReplacedEvent(previous.id!!)) }
        verify(exactly = 1) { events.publishEvent(DirectDebitMandateApprovedEvent(mandateId)) }
    }

    @Test
    fun `replacement - a previous mandate no longer signed once locked is left alone`() {
        val row = mandate(PENDING_SIGNATURE, qontoMandateId = "q-1")
        val previous = previousOf(row)
        every { repository.lockById(mandateId) } returns row
        every { repository.findFirstByAssociationIdAndStatusIn(row.associationId, listOf(APPROVED)) } returns previous
        // Revoked meanwhile: the refresh after the lock shows it CANCELED.
        every { repository.lockById(previous.id!!) } returns previous
        every { entityManager.refresh(previous) } answers { previous.status = CANCELED }

        applier.apply(mandateId, qonto("approved"))

        assertEquals(CANCELED, previous.status)
        verify(exactly = 0) { repository.saveAndFlush(any()) }
        verify(exactly = 0) { events.publishEvent(ofType<DirectDebitMandateReplacedEvent>()) }
    }

    @Test
    fun `replacement - a replaced mandate canceled at Qonto ends CANCELED, its revocation time kept`() {
        val row = mandate(REPLACED, qontoMandateId = "q-1").apply { revokedAt = Instant.parse("2026-12-01T10:00:00Z") }
        every { repository.lockById(mandateId) } returns row

        val transition = applier.apply(mandateId, qonto("canceled"))

        assertEquals(CANCELED, transition.to)
        assertEquals(Instant.parse("2026-12-01T10:00:00Z"), row.revokedAt)
        // Replaced before F6 bis (no end reason yet): REPLACED is written, never a revocation.
        assertEquals(DirectDebitMandateEndReason.REPLACED, row.endReason)
        verify(exactly = 0) { events.publishEvent(any<Any>()) }
    }
}
