package org.commonlink.service

import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import org.commonlink.config.SepaCreditorProperties
import org.commonlink.dto.DirectDebitMandateTabState
import org.commonlink.dto.DirectDebitMandateRevocationBlocker
import org.commonlink.entity.AssociationProfile
import org.commonlink.entity.BillingInvoice
import org.commonlink.entity.BillingInvoiceStatus
import org.commonlink.entity.DirectDebitMandate
import org.commonlink.entity.DirectDebitMandateNotice
import org.commonlink.entity.DirectDebitMandateNoticeKind
import org.commonlink.entity.DirectDebitMandateEndReason
import org.commonlink.entity.DirectDebitMandateStatus
import org.commonlink.entity.DirectDebitMandateStatus.APPROVED
import org.commonlink.entity.DirectDebitMandateStatus.CANCELED
import org.commonlink.entity.DirectDebitMandateStatus.EXPIRED
import org.commonlink.entity.DirectDebitMandateStatus.PENDING_SIGNATURE
import org.commonlink.entity.DirectDebitMandateStatus.REPLACED
import org.commonlink.exception.UserNotFoundException
import org.commonlink.repository.AssociationProfileRepository
import org.commonlink.repository.BillingInvoiceRepository
import org.commonlink.repository.DirectDebitMandateDocumentRepository
import org.commonlink.repository.DirectDebitMandateNoticeRepository
import org.commonlink.repository.DirectDebitMandateRepository
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import java.math.BigDecimal
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.YearMonth
import java.time.ZoneOffset
import java.util.Optional
import java.util.UUID

/**
 * [DirectDebitMandateStandingService]: the lapse (36 months from the last debit, else from the signature, at the limit
 * date in Paris time), the collection suspended only by a revocation, and the state of the tab (the mandate shown,
 * revoked included, the pending request, the last signer and the creditor, S6.2).
 */
class DirectDebitMandateStandingServiceTest {

    private val mandateRepository = mockk<DirectDebitMandateRepository>()
    private val profileRepository = mockk<AssociationProfileRepository>()
    private val documentRepository = mockk<DirectDebitMandateDocumentRepository>()
    private val creditor = SepaCreditorProperties("CommonLink SAS", "1047 Chemin des Impiniers, 06220 Vallauris", "FR77ZZZ8B4614", "RCS")
    private val revocationGuard = mockk<DirectDebitMandateRevocationGuard> { every { blockerOf(any()) } returns null }
    private val mandateNoticeRepository = mockk<DirectDebitMandateNoticeRepository> {
        every { findByMandateIdAndKind(any(), DirectDebitMandateNoticeKind.SIGNED_WITH_DUE) } returns null
    }
    private val invoiceRepository = mockk<BillingInvoiceRepository>()
    private val service = DirectDebitMandateStandingService(
        mandateRepository, profileRepository, documentRepository, creditor, revocationGuard, mandateNoticeRepository, invoiceRepository,
    )

    private val associationId = UUID.randomUUID()
    private val userId = UUID.randomUUID()
    private val signedAt = Instant.parse("2026-12-04T00:00:00Z")

    /** A mandate of the association in [status], created at [createdAt] (lists are built newest first by hand). */
    private fun mandate(
        status: DirectDebitMandateStatus,
        signed: Instant? = signedAt,
        lastDebit: Instant? = null,
        createdAt: Instant = Instant.parse("2026-12-03T10:00:00Z"),
        revokedAt: Instant? = null,
        endReason: DirectDebitMandateEndReason? = null,
    ) = DirectDebitMandate(
        id = UUID.randomUUID(), associationId = associationId, status = status, uniqueMandateReference = "RUM-1",
        signedAt = signed, iban = "FR7630004000031234567890143", requestedBy = userId,
        requestedByEmail = "compte@asso.example", signerName = "Marie Dupont", signerRole = "Trésorière",
        signaturePlace = "Poitiers", authorised = true, requestedAt = createdAt, requestedIp = "203.0.113.7",
        lastDebitPresentedAt = lastDebit, revokedAt = revokedAt, createdAt = createdAt, updatedAt = createdAt,
        endReason = endReason,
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
    fun `collection - suspended by a revocation or an end of unknown reason, never by an automatic end or a replacement`() {
        val today = on("2027-01-01")
        fun suspended(reason: DirectDebitMandateEndReason?) =
            DirectDebitMandateStandingService.standingOf(listOf(mandate(CANCELED, endReason = reason)), today).collectSuspended

        assertTrue(suspended(DirectDebitMandateEndReason.REVOKED_BY_ASSOCIATION))
        assertTrue(suspended(DirectDebitMandateEndReason.CANCELED_OUTSIDE))
        assertTrue(suspended(DirectDebitMandateEndReason.REVOKED_BY_BANK))
        assertTrue(suspended(null))
        assertFalse(suspended(DirectDebitMandateEndReason.AUTOMATIC_END))
        assertFalse(suspended(DirectDebitMandateEndReason.REPLACED))
    }

    @Test
    fun `signature - after a revocation or an end of unknown reason only, never after an account change, an automatic end or a first one`() {
        val today = on("2027-01-01")
        fun afterRevocation(previousStatus: DirectDebitMandateStatus?, reason: DirectDebitMandateEndReason?): Boolean {
            val active = mandate(APPROVED, createdAt = Instant.parse("2026-12-10T10:00:00Z"))
            val unsignedRequest = mandate(CANCELED, signed = null, createdAt = Instant.parse("2026-12-05T10:00:00Z"))
            val previous = previousStatus?.let { mandate(it, createdAt = Instant.parse("2026-01-01T10:00:00Z"), endReason = reason) }
            return DirectDebitMandateStandingService.standingOf(listOfNotNull(active, unsignedRequest, previous), today).signedAfterRevocation
        }

        assertTrue(afterRevocation(CANCELED, DirectDebitMandateEndReason.REVOKED_BY_BANK))
        assertTrue(afterRevocation(CANCELED, DirectDebitMandateEndReason.REVOKED_BY_ASSOCIATION))
        assertTrue(afterRevocation(CANCELED, DirectDebitMandateEndReason.CANCELED_OUTSIDE))
        assertTrue(afterRevocation(CANCELED, null))
        assertFalse(afterRevocation(CANCELED, DirectDebitMandateEndReason.AUTOMATIC_END))
        assertFalse(afterRevocation(CANCELED, DirectDebitMandateEndReason.REPLACED))
        assertFalse(afterRevocation(REPLACED, DirectDebitMandateEndReason.REPLACED))
        assertFalse(afterRevocation(null, null))
        assertFalse(
            DirectDebitMandateStandingService.standingOf(listOf(mandate(CANCELED, endReason = DirectDebitMandateEndReason.REVOKED_BY_BANK)), today)
                .signedAfterRevocation,
        )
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

    /**
     * The association of [userId] holds [mandates] (newest first), each with its PDF, and last declared Marie Dupont,
     * Trésorière; today is 01/01/2027.
     */
    private fun givenMandates(vararg mandates: DirectDebitMandate) {
        val profile = mockk<AssociationProfile> {
            every { id } returns associationId
            every { debitMandateSignerName } returns "Marie Dupont"
            every { debitMandateSignerRole } returns "Trésorière"
        }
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
        assertNull(state.revokedOn)
        assertNull(state.lastDebitOn)
        assertNull(state.pendingRequest)
        assertEquals("Marie Dupont", state.lastSignerName)
        assertEquals("Trésorière", state.lastSignerRole)
        assertEquals("CommonLink SAS", state.creditorName)
        assertEquals("FR77ZZZ8B4614", state.creditorIdentifier)
        assertFalse(state.signedAfterRevocation)
    }

    @Test
    fun `state - a signed mandate after a revocation says so, for the message of the tab`() {
        givenMandates(
            mandate(APPROVED, createdAt = Instant.parse("2026-12-10T10:00:00Z")),
            mandate(CANCELED, createdAt = Instant.parse("2026-01-01T10:00:00Z"), endReason = DirectDebitMandateEndReason.REVOKED_BY_BANK),
        )

        val state = service.stateFor(userId)

        assertEquals(DirectDebitMandateTabState.ACTIVE, state.state)
        assertTrue(state.signedAfterRevocation)
        assertFalse(state.collectSuspended)
    }

    @Test
    fun `state - invoices due taken up on the signed mandate give their total and date once their e-mail left, none before`() {
        val active = mandate(APPROVED)
        givenMandates(active)
        val date = on("2027-01-15")
        fun invoice(status: BillingInvoiceStatus, amount: String, announced: LocalDate = date, contested: Boolean = false) = BillingInvoice(
            id = UUID.randomUUID(), associationId = associationId, periodMonth = YearMonth.of(2026, 11),
            baseAmount = BigDecimal("1000.00"), feeRate = BigDecimal("0.0800"), netAmount = BigDecimal("80.00"),
            vatRate = BigDecimal("0.2000"), vatAmount = BigDecimal("16.00"), totalAmount = BigDecimal(amount), status = status,
            announcedSettlementDate = announced, announcedMandateId = active.id, contestedAt = if (contested) signedAt else null,
            contestedBy = if (contested) userId else null, createdAt = signedAt, updatedAt = signedAt,
        )
        val notice = DirectDebitMandateNotice(
            id = UUID.randomUUID(), mandateId = active.id!!, kind = DirectDebitMandateNoticeKind.SIGNED_WITH_DUE,
            createdAt = signedAt, updatedAt = signedAt,
        )
        every { mandateNoticeRepository.findByMandateIdAndKind(active.id!!, DirectDebitMandateNoticeKind.SIGNED_WITH_DUE) } returns notice
        every { invoiceRepository.findByAssociationIdAndAnnouncedMandateIdOrderByPeriodMonthAsc(associationId, active.id!!) } returns listOf(
            invoice(BillingInvoiceStatus.SENT, "96.00"),
            invoice(BillingInvoiceStatus.DEBITING, "24.00"),
            invoice(BillingInvoiceStatus.PAID, "1000.00"),
            invoice(BillingInvoiceStatus.SENT, "500.00", contested = true),
            invoice(BillingInvoiceStatus.SENT, "300.00", announced = on("2027-02-15")),
        )

        assertNull(service.stateFor(userId).dueOnSignature)

        notice.sentAt = signedAt
        notice.collectionDate = date
        val due = service.stateFor(userId).dueOnSignature!!

        assertEquals(BigDecimal("120.00"), due.totalAmount)
        assertEquals(date, due.collectionDate)
    }

    @Test
    fun `state - a replacement awaiting its signature keeps the signed mandate ACTIVE`() {
        givenMandates(mandate(PENDING_SIGNATURE, signed = null, createdAt = Instant.parse("2026-12-20T10:00:00Z")), mandate(APPROVED))

        val state = service.stateFor(userId)

        assertEquals(DirectDebitMandateTabState.ACTIVE, state.state)
        assertTrue(state.replacementInProgress)
        assertEquals(Instant.parse("2026-12-20T10:00:00Z"), state.pendingRequest?.requestedAt)
        assertEquals("Marie Dupont", state.pendingRequest?.signerName)
        assertEquals("Trésorière", state.pendingRequest?.signerRole)
        assertEquals("RUM-1", state.uniqueMandateReference)
    }

    @Test
    fun `state - revocable with a mandate and nothing keeping it in force, the blocker given otherwise, guard read only when signed`() {
        givenMandates(mandate(APPROVED))
        val free = service.stateFor(userId)
        assertTrue(free.revocable)
        assertNull(free.revocationBlockedBy)

        every { revocationGuard.blockerOf(associationId) } returns DirectDebitMandateRevocationBlocker.INVOICE
        val blocked = service.stateFor(userId)
        assertFalse(blocked.revocable)
        assertEquals(DirectDebitMandateRevocationBlocker.INVOICE, blocked.revocationBlockedBy)

        givenMandates(mandate(PENDING_SIGNATURE, signed = null))
        val pending = service.stateFor(userId)
        assertTrue(pending.revocable)
        assertNull(pending.revocationBlockedBy)

        givenMandates(mandate(CANCELED))
        assertFalse(service.stateFor(userId).revocable)
        verify(exactly = 2) { revocationGuard.blockerOf(associationId) }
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

        givenMandates()
        assertEquals(DirectDebitMandateTabState.NONE, service.stateFor(userId).state)

        givenMandates(mandate(CANCELED, endReason = DirectDebitMandateEndReason.AUTOMATIC_END))
        val ended = service.stateFor(userId)
        assertEquals(DirectDebitMandateTabState.NONE, ended.state)
        assertFalse(ended.collectSuspended)
        assertNull(ended.revokedOn)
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
    fun `state - REVOKED shows the revoked mandate, its revocation date in Paris time and its PDF`() {
        givenMandates(mandate(CANCELED, revokedAt = Instant.parse("2027-02-03T23:30:00Z")))

        val state = service.stateFor(userId)

        assertEquals(DirectDebitMandateTabState.REVOKED, state.state)
        assertEquals("RUM-1", state.uniqueMandateReference)
        assertEquals("FR76 •••• •••• •••• •••• 0143", state.maskedIban)
        assertEquals(on("2026-12-04"), state.signedOn)
        assertEquals(on("2027-02-04"), state.revokedOn)
        assertNull(state.lapsesOn)
        assertTrue(state.pdfAvailable)
    }

    @Test
    fun `state - a request canceled before its signature shows no mandate, nor a lapse or a PDF`() {
        givenMandates(mandate(CANCELED, signed = null))

        val state = service.stateFor(userId)

        assertEquals(DirectDebitMandateTabState.NONE, state.state)
        assertNull(state.uniqueMandateReference)
        assertNull(state.revokedOn)
        assertFalse(state.pdfAvailable)
    }

    @Test
    fun `state - LAPSED gives the last debit presented, in Paris time`() {
        givenMandates(mandate(APPROVED, signed = Instant.parse("2020-01-10T00:00:00Z"), lastDebit = Instant.parse("2023-12-31T23:30:00Z")))

        val state = service.stateFor(userId)

        assertEquals(DirectDebitMandateTabState.LAPSED, state.state)
        assertEquals(on("2024-01-01"), state.lastDebitOn)
        assertEquals(on("2027-01-01"), state.lapsesOn)
    }

    @Test
    fun `state - a new signature after a revocation keeps showing the revoked mandate and gives the pending request`() {
        givenMandates(
            mandate(PENDING_SIGNATURE, signed = null, createdAt = Instant.parse("2026-12-20T10:00:00Z")),
            mandate(CANCELED, revokedAt = Instant.parse("2026-12-10T10:00:00Z")),
        )

        val state = service.stateFor(userId)

        assertEquals(DirectDebitMandateTabState.SIGNATURE_IN_PROGRESS, state.state)
        assertEquals(on("2026-12-10"), state.revokedOn)
        assertEquals(Instant.parse("2026-12-20T10:00:00Z"), state.pendingRequest?.requestedAt)
    }

    @Test
    fun `standing - the mandate shown is the signed one, else the revoked one suspending the collection, else none`() {
        val active = mandate(APPROVED)
        val revoked = mandate(CANCELED)
        val today = on("2027-01-01")

        assertEquals(active, DirectDebitMandateStandingService.standingOf(listOf(active), today).shown)
        assertEquals(revoked, DirectDebitMandateStandingService.standingOf(listOf(revoked), today).shown)
        assertNull(DirectDebitMandateStandingService.standingOf(listOf(mandate(EXPIRED)), today).shown)
        assertNull(DirectDebitMandateStandingService.standingOf(emptyList(), today).shown)
    }

    @Test
    fun `state - no association profile is a 404`() {
        every { profileRepository.findByUserId(userId) } returns Optional.empty()

        assertThrows<UserNotFoundException> { service.stateFor(userId) }
    }
}
