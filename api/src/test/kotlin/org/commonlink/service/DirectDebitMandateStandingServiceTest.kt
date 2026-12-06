package org.commonlink.service

import io.mockk.every
import io.mockk.mockk
import org.commonlink.dto.DirectDebitMandateTabState
import org.commonlink.entity.AssociationProfile
import org.commonlink.entity.DirectDebitMandate
import org.commonlink.entity.DirectDebitMandateStatus
import org.commonlink.entity.DirectDebitMandateStatus.APPROVED
import org.commonlink.entity.DirectDebitMandateStatus.CANCELED
import org.commonlink.entity.DirectDebitMandateStatus.EXPIRED
import org.commonlink.entity.DirectDebitMandateStatus.PENDING_SIGNATURE
import org.commonlink.entity.DirectDebitMandateStatus.REPLACED
import org.commonlink.exception.UserNotFoundException
import org.commonlink.repository.AssociationProfileRepository
import org.commonlink.repository.DirectDebitMandateDocumentRepository
import org.commonlink.repository.DirectDebitMandateRepository
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import java.util.Optional
import java.util.UUID

/**
 * [DirectDebitMandateStandingService]: the lapse (36 months from the last debit, else from the signature, at the limit
 * date in Paris time), the collection suspended only by a revocation, and the state of the tab.
 */
class DirectDebitMandateStandingServiceTest {

    private val mandateRepository = mockk<DirectDebitMandateRepository>()
    private val profileRepository = mockk<AssociationProfileRepository>()
    private val documentRepository = mockk<DirectDebitMandateDocumentRepository>()
    private val service = DirectDebitMandateStandingService(mandateRepository, profileRepository, documentRepository)

    private val associationId = UUID.randomUUID()
    private val userId = UUID.randomUUID()
    private val signedAt = Instant.parse("2026-12-04T00:00:00Z")

    /** A mandate of the association in [status], created at [createdAt] (lists are built newest first by hand). */
    private fun mandate(
        status: DirectDebitMandateStatus,
        signed: Instant? = signedAt,
        lastDebit: Instant? = null,
        createdAt: Instant = Instant.parse("2026-12-03T10:00:00Z"),
    ) = DirectDebitMandate(
        id = UUID.randomUUID(), associationId = associationId, status = status, uniqueMandateReference = "RUM-1",
        signedAt = signed, iban = "FR7630004000031234567890143", requestedBy = userId,
        requestedByEmail = "compte@asso.example", signerName = "Marie Dupont", signerRole = "Trésorière",
        signaturePlace = "Poitiers", authorised = true, requestedAt = createdAt, requestedIp = "203.0.113.7",
        lastDebitPresentedAt = lastDebit, createdAt = createdAt, updatedAt = createdAt,
    )

    /** The date [date] (`yyyy-MM-dd`). */
    private fun on(date: String): LocalDate = LocalDate.parse(date)

    // ── Lapse (decisions 16 and 24) ─────────────────────────────────────────────

    @Test
    fun `lapse - a mandate never debited lapses 36 months after its signature date, not the day before`() {
        val active = mandate(APPROVED)

        assertEquals(on("2029-12-04"), DirectDebitMandateStandingService.lapsesOn(active))
        assertFalse(DirectDebitMandateStandingService.standingOf(listOf(active), on("2029-12-03")).lapsed)
        assertTrue(DirectDebitMandateStandingService.standingOf(listOf(active), on("2029-12-04")).lapsed)
        assertTrue(DirectDebitMandateStandingService.standingOf(listOf(active), on("2029-12-05")).lapsed)
    }

    @Test
    fun `lapse - counted from the last debit presented when there is one`() {
        val active = mandate(APPROVED, lastDebit = Instant.parse("2027-03-10T09:00:00Z"))

        assertEquals(on("2030-03-10"), DirectDebitMandateStandingService.lapsesOn(active))
        assertFalse(DirectDebitMandateStandingService.standingOf(listOf(active), on("2029-12-05")).lapsed)
    }

    @Test
    fun `lapse - read in Paris time, a debit late on the 31st UTC counts for the 1st in Paris`() {
        val active = mandate(APPROVED, lastDebit = Instant.parse("2027-03-31T23:30:00Z"))

        assertEquals(on("2030-04-01"), DirectDebitMandateStandingService.lapsesOn(active))
    }

    @Test
    fun `lapse - a signature late in the evening UTC counts from the date shown, read in UTC like the tab and PDF`() {
        val active = mandate(APPROVED, signed = Instant.parse("2026-12-03T23:30:00Z"))

        assertEquals(on("2026-12-03"), DirectDebitMandateStandingService.signedOn(active.signedAt))
        assertEquals(on("2029-12-03"), DirectDebitMandateStandingService.lapsesOn(active))
    }

    @Test
    fun `publication - allowed with a signed mandate not lapsed, refused without one or lapsed`() {
        assertTrue(DirectDebitMandateStandingService.standingOf(listOf(mandate(APPROVED)), on("2027-01-01")).canPublish)
        assertFalse(DirectDebitMandateStandingService.standingOf(listOf(mandate(APPROVED)), on("2029-12-04")).canPublish)
        assertFalse(DirectDebitMandateStandingService.standingOf(emptyList(), on("2027-01-01")).canPublish)
        assertFalse(DirectDebitMandateStandingService.standingOf(listOf(mandate(PENDING_SIGNATURE, signed = null)), on("2027-01-01")).canPublish)
    }

    // ── Collection suspended (decision 17) ──────────────────────────────────────

    @Test
    fun `collection - suspended when the last signed mandate was revoked and none replaces it`() {
        val revoked = mandate(CANCELED)

        assertTrue(DirectDebitMandateStandingService.standingOf(listOf(revoked), on("2027-01-01")).collectSuspended)
    }

    @Test
    fun `collection - never suspended by a lapse, an expiry at Qonto, a request canceled before signature, or nothing`() {
        val today = on("2030-01-01")
        assertFalse(DirectDebitMandateStandingService.standingOf(listOf(mandate(APPROVED)), today).collectSuspended)
        assertFalse(DirectDebitMandateStandingService.standingOf(listOf(mandate(EXPIRED)), today).collectSuspended)
        assertFalse(DirectDebitMandateStandingService.standingOf(listOf(mandate(CANCELED, signed = null)), today).collectSuspended)
        assertFalse(DirectDebitMandateStandingService.standingOf(emptyList(), today).collectSuspended)
    }

    @Test
    fun `collection - a new signed mandate lifts the suspension, a later revocation brings it back`() {
        val old = mandate(REPLACED, createdAt = Instant.parse("2026-01-01T10:00:00Z"))
        val newActive = mandate(APPROVED, createdAt = Instant.parse("2026-06-01T10:00:00Z"))
        val newRevoked = mandate(CANCELED, createdAt = Instant.parse("2026-06-01T10:00:00Z"))
        val today = on("2027-01-01")

        assertFalse(DirectDebitMandateStandingService.standingOf(listOf(newActive, old), today).collectSuspended)
        assertTrue(DirectDebitMandateStandingService.standingOf(listOf(newRevoked, old), today).collectSuspended)
    }

    @Test
    fun `collection - a revocation followed by a request awaiting its signature stays suspended`() {
        val pending = mandate(PENDING_SIGNATURE, signed = null, createdAt = Instant.parse("2026-12-04T10:00:00Z"))
        val revoked = mandate(CANCELED)

        assertTrue(DirectDebitMandateStandingService.standingOf(listOf(pending, revoked), on("2027-01-01")).collectSuspended)
    }

    // ── State of the tab ────────────────────────────────────────────────────────

    /** The association of [userId] holds [mandates] (newest first), each with its PDF; today is 01/01/2027. */
    private fun givenMandates(vararg mandates: DirectDebitMandate) {
        val profile = mockk<AssociationProfile> { every { id } returns associationId }
        every { profileRepository.findByUserId(userId) } returns Optional.of(profile)
        every { mandateRepository.findByAssociationIdOrderByCreatedAtDesc(associationId) } returns mandates.toList()
        every { documentRepository.existsByMandateId(any()) } returns true
        service.clock = Clock.fixed(Instant.parse("2027-01-01T10:00:00Z"), ZoneOffset.UTC)
    }

    @Test
    fun `state - ACTIVE with the signed mandate, masked IBAN, lapse date and PDF`() {
        givenMandates(mandate(APPROVED))

        val state = service.stateFor(userId)

        assertEquals(DirectDebitMandateTabState.ACTIVE, state.state)
        assertFalse(state.replacementInProgress)
        assertEquals("RUM-1", state.uniqueMandateReference)
        assertEquals("FR76 •••• •••• •••• •••• 0143", state.maskedIban)
        assertEquals(on("2026-12-04"), state.signedOn)
        assertEquals("Marie Dupont", state.signerName)
        assertEquals(on("2029-12-04"), state.lapsesOn)
        assertTrue(state.pdfAvailable)
        assertFalse(state.collectSuspended)
    }

    @Test
    fun `state - a replacement awaiting its signature keeps the signed mandate ACTIVE`() {
        givenMandates(mandate(PENDING_SIGNATURE, signed = null, createdAt = Instant.parse("2026-12-20T10:00:00Z")), mandate(APPROVED))

        val state = service.stateFor(userId)

        assertEquals(DirectDebitMandateTabState.ACTIVE, state.state)
        assertTrue(state.replacementInProgress)
    }

    @Test
    fun `state - LAPSED, SIGNATURE_IN_PROGRESS, REVOKED and NONE`() {
        givenMandates(mandate(APPROVED, signed = Instant.parse("2023-12-01T00:00:00Z")))
        assertEquals(DirectDebitMandateTabState.LAPSED, service.stateFor(userId).state)

        givenMandates(mandate(PENDING_SIGNATURE, signed = null))
        val inProgress = service.stateFor(userId)
        assertEquals(DirectDebitMandateTabState.SIGNATURE_IN_PROGRESS, inProgress.state)
        assertNull(inProgress.uniqueMandateReference)
        assertFalse(inProgress.pdfAvailable)

        givenMandates(mandate(CANCELED))
        val revoked = service.stateFor(userId)
        assertEquals(DirectDebitMandateTabState.REVOKED, revoked.state)
        assertTrue(revoked.collectSuspended)
        assertNull(revoked.maskedIban)

        givenMandates()
        assertEquals(DirectDebitMandateTabState.NONE, service.stateFor(userId).state)
    }

    @Test
    fun `state - a new signature after a revocation is SIGNATURE_IN_PROGRESS with the collection still suspended`() {
        givenMandates(mandate(PENDING_SIGNATURE, signed = null, createdAt = Instant.parse("2026-12-20T10:00:00Z")), mandate(CANCELED))

        val state = service.stateFor(userId)

        assertEquals(DirectDebitMandateTabState.SIGNATURE_IN_PROGRESS, state.state)
        assertTrue(state.collectSuspended)
        assertFalse(state.replacementInProgress)
    }

    @Test
    fun `state - no association profile is a 404`() {
        every { profileRepository.findByUserId(userId) } returns Optional.empty()

        assertThrows<UserNotFoundException> { service.stateFor(userId) }
    }
}
