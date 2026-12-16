package org.commonlink.service

import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import io.mockk.verifyOrder
import org.commonlink.dto.DirectDebitMandateRevocationBlocker
import org.commonlink.entity.AssociationProfile
import org.commonlink.entity.DirectDebitMandate
import org.commonlink.entity.DirectDebitMandateEndReason
import org.commonlink.entity.DirectDebitMandateStatus
import org.commonlink.entity.DirectDebitMandateStatus.APPROVED
import org.commonlink.entity.DirectDebitMandateStatus.CANCELED
import org.commonlink.entity.DirectDebitMandateStatus.PENDING_SIGNATURE
import org.commonlink.entity.DirectDebitMandateStatus.REPLACED
import org.commonlink.entity.DirectDebitMandateStatus.REQUESTED
import org.commonlink.event.DirectDebitMandateReplacedEvent
import org.commonlink.exception.DirectDebitMandateConflictException
import org.commonlink.exception.DirectDebitMandateNotCancelableException
import org.commonlink.exception.DirectDebitMandateUpstreamException
import org.commonlink.exception.DirectDebitMandateVanishedException
import org.commonlink.exception.NotFoundException
import org.commonlink.exception.QontoNotConfiguredException
import org.commonlink.exception.QontoRequestRefusedException
import org.commonlink.exception.QontoUnavailableException
import org.commonlink.exception.UserNotFoundException
import org.commonlink.repository.AssociationProfileRepository
import org.commonlink.repository.DirectDebitMandateRepository
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.springframework.beans.factory.ObjectProvider
import org.springframework.http.HttpStatus
import java.time.Instant
import java.util.Optional
import java.util.UUID

/**
 * [DirectDebitMandateService] on mocks: a re-read goes to Qonto only for a mandate created there, the cancellation is
 * refused (422) for a mandate that never reached Qonto, `mandate_not_cancelable` goes on as is, any other Qonto
 * failure becomes a 502 with an alert, and an unusable connection a 503. The revocation cancels the mandate awaiting its
 * signature first, then the signed one; the end of a replacement cancels at Qonto only a mandate Qonto still shows signed.
 */
class DirectDebitMandateServiceTest {

    private val repository = mockk<DirectDebitMandateRepository>()
    private val tokenManager = mockk<QontoTokenManager>()
    private val sync = mockk<DirectDebitMandateQontoSync>()
    private val alerts = mockk<TechnicalAlertService>(relaxed = true)
    private val alertProvider = mockk<ObjectProvider<TechnicalAlertService>> { every { ifAvailable } returns alerts }
    private val profileRepository = mockk<AssociationProfileRepository>()
    private val applier = mockk<DirectDebitMandateStateApplier>(relaxed = true)
    private val revocationGuard = mockk<DirectDebitMandateRevocationGuard> { every { blockerOf(any()) } returns null }
    private val service = DirectDebitMandateService(repository, profileRepository, tokenManager, sync, alertProvider, applier, revocationGuard)
    private val reason = DirectDebitMandateEndReason.REVOKED_BY_BANK

    private val userId = UUID.randomUUID()
    private val associationId = UUID.randomUUID()
    private val inFlightStatuses = listOf(REQUESTED, PENDING_SIGNATURE)

    private val mandateId = UUID.randomUUID()
    private val at = Instant.parse("2026-12-04T10:00:00Z")

    private fun mandate(status: DirectDebitMandateStatus, qontoMandateId: String? = "q-1") = DirectDebitMandate(
        id = mandateId, associationId = UUID.randomUUID(), status = status, qontoMandateId = qontoMandateId,
        requestedBy = UUID.randomUUID(), requestedByEmail = "compte@asso.example", signerName = "Marie Dupont",
        signerRole = "Trésorière", signaturePlace = "Poitiers", authorised = true, requestedAt = at,
        requestedIp = "203.0.113.7", createdAt = at, updatedAt = at,
    )

    private fun given(mandate: DirectDebitMandate) {
        every { repository.findById(mandateId) } returns Optional.of(mandate)
    }

    @BeforeEach
    fun setUp() {
        every { tokenManager.getValidAccessToken() } returns "at"
    }

    @Test
    fun `re-read - the mandate is re-read at Qonto with its Qonto id, the transition returned`() {
        given(mandate(PENDING_SIGNATURE))
        every { sync.reRead(mandateId, "q-1", "at") } returns
            (QontoMandate("q-1", "cl-1", "RUM-1", "approved", null, null, null) to DirectDebitMandateTransition(mandateId, PENDING_SIGNATURE, APPROVED))

        assertEquals(APPROVED, service.reRead(mandateId).to)
    }

    @Test
    fun `re-read - a mandate not created at Qonto is left as is, no token, no call`() {
        given(mandate(REQUESTED, qontoMandateId = null))

        assertFalse(service.reRead(mandateId).changed)

        verify(exactly = 0) { tokenManager.getValidAccessToken() }
        verify(exactly = 0) { sync.reRead(any(), any(), any()) }
    }

    @Test
    fun `re-read and cancellation - unknown mandate is a NotFoundException`() {
        every { repository.findById(mandateId) } returns Optional.empty()

        assertThrows<NotFoundException> { service.reRead(mandateId) }
        assertThrows<NotFoundException> { service.cancel(mandateId, reason) }
    }

    @Test
    fun `re-read - Qonto not connected or broken is a 503`() {
        given(mandate(PENDING_SIGNATURE))
        every { tokenManager.getValidAccessToken() } throws IllegalStateException("BROKEN")

        assertThrows<QontoNotConfiguredException> { service.reRead(mandateId) }
    }

    @Test
    fun `cancel - canceled at Qonto, the transition of the re-read returned`() {
        given(mandate(APPROVED))
        every { sync.cancel(mandateId, "q-1", "at") } returns DirectDebitMandateTransition(mandateId, APPROVED, CANCELED)

        assertEquals(CANCELED, service.cancel(mandateId, reason).to)
        verify(exactly = 0) { alerts.reportForSubject(any(), any(), any()) }
        verifyOrder {
            applier.requestEnd(mandateId, reason)
            sync.cancel(mandateId, "q-1", "at")
        }
        verify(exactly = 0) { applier.withdrawEndRequest(any(), any()) }
    }

    @Test
    fun `cancel - Qonto still showing the mandate in force withdraws the reason requested`() {
        given(mandate(APPROVED))
        every { sync.cancel(mandateId, "q-1", "at") } returns DirectDebitMandateTransition(mandateId, APPROVED, APPROVED)

        service.cancel(mandateId, reason)

        verify { applier.withdrawEndRequest(mandateId, reason) }
    }

    @Test
    fun `cancel - a refusal withdraws the reason requested, no answer keeps it (the cancellation may have been taken)`() {
        given(mandate(APPROVED))
        every { sync.cancel(mandateId, "q-1", "at") } throws QontoRequestRefusedException("POST", 400, "invalid")
        assertThrows<DirectDebitMandateUpstreamException> { service.cancel(mandateId, reason) }
        verify(exactly = 1) { applier.withdrawEndRequest(mandateId, reason) }

        every { sync.cancel(mandateId, "q-1", "at") } throws QontoUnavailableException("POST", 503)
        assertThrows<DirectDebitMandateUpstreamException> { service.cancel(mandateId, reason) }
        verify(exactly = 1) { applier.withdrawEndRequest(mandateId, reason) }
    }

    @Test
    fun `cancel - a mandate that never reached Qonto is not cancelable, nothing called`() {
        given(mandate(REQUESTED, qontoMandateId = null))

        assertThrows<DirectDebitMandateNotCancelableException> { service.cancel(mandateId, reason) }
        verify(exactly = 0) { sync.cancel(any(), any(), any()) }
        verify(exactly = 0) { applier.requestEnd(any(), any()) }
    }

    @Test
    fun `cancel - mandate_not_cancelable goes on as the coded 422`() {
        given(mandate(APPROVED))
        every { sync.cancel(mandateId, "q-1", "at") } throws DirectDebitMandateNotCancelableException("no")

        val ex = assertThrows<DirectDebitMandateNotCancelableException> { service.cancel(mandateId, reason) }
        assertEquals("MANDATE_NOT_CANCELABLE", ex.errorCode)
        assertEquals(HttpStatus.UNPROCESSABLE_CONTENT, ex.httpStatus)
        verify(exactly = 0) { alerts.reportForSubject(any(), any(), any()) }
        verify { applier.withdrawEndRequest(mandateId, reason) }
    }

    @Test
    fun `cancel - a mandate unknown at Qonto goes on as is, no 502 and no second alert`() {
        given(mandate(PENDING_SIGNATURE))
        every { sync.cancel(mandateId, "q-1", "at") } throws DirectDebitMandateVanishedException(true, "gone")

        assertThrows<DirectDebitMandateVanishedException> { service.cancel(mandateId, reason) }
        verify(exactly = 0) { alerts.reportForSubject(any(), any(), any()) }
        verify { applier.withdrawEndRequest(mandateId, reason) }
    }

    @Test
    fun `cancel - any other Qonto failure is a 502 with an alert`() {
        given(mandate(APPROVED))
        every { sync.cancel(mandateId, "q-1", "at") } throws QontoUnavailableException("POST /v2/sepa/direct_debit_mandates/{id}/cancel", 503)

        assertThrows<DirectDebitMandateUpstreamException> { service.cancel(mandateId, reason) }
        verify { alerts.reportForSubject(TechnicalAlertKind.QONTO_MANDATE_FAILURE, "direct debit mandate $mandateId", any()) }
    }

    /** A mandate of the association, with its own id, registered on the repository. */
    private fun associationMandate(status: DirectDebitMandateStatus, qontoMandateId: String?): DirectDebitMandate {
        val mandate = DirectDebitMandate(
            id = UUID.randomUUID(), associationId = associationId, status = status, qontoMandateId = qontoMandateId,
            requestedBy = userId, requestedByEmail = "compte@asso.example", signerName = "Marie Dupont",
            signerRole = "Trésorière", signaturePlace = "Poitiers", authorised = true, requestedAt = at,
            requestedIp = "203.0.113.7", createdAt = at, updatedAt = at,
        )
        every { repository.findById(mandate.id!!) } returns Optional.of(mandate)
        return mandate
    }

    /** The association of [userId] holds [inFlight] and [active]. */
    private fun association(inFlight: DirectDebitMandate?, active: DirectDebitMandate?) {
        val profile = mockk<AssociationProfile> { every { id } returns associationId }
        every { profileRepository.findByUserId(userId) } returns Optional.of(profile)
        every { repository.findFirstByAssociationIdAndStatusIn(associationId, inFlightStatuses) } returns inFlight
        every { repository.findFirstByAssociationIdAndStatusIn(associationId, listOf(APPROVED)) } returns active
    }

    /** The transition of [mandate] to `CANCELED`, as a cancellation Qonto took returns it. */
    private fun canceled(mandate: DirectDebitMandate) =
        DirectDebitMandateTransition(mandate.id!!, mandate.status, CANCELED)

    @Test
    fun `revoke - no association profile is a 404`() {
        every { profileRepository.findByUserId(userId) } returns Optional.empty()

        assertThrows<UserNotFoundException> { service.revoke(userId) }
    }

    @Test
    fun `revoke - nothing to revoke is a 409 NO_ACTIVE_MANDATE, nothing called`() {
        association(inFlight = null, active = null)

        val ex = assertThrows<DirectDebitMandateConflictException> { service.revoke(userId) }

        assertEquals("NO_ACTIVE_MANDATE", ex.errorCode)
        assertEquals(HttpStatus.CONFLICT, ex.httpStatus)
        verify(exactly = 0) { sync.cancel(any(), any(), any()) }
    }

    @Test
    fun `revoke - a request being created at Qonto is a 409 SIGNATURE_ALREADY_IN_PROGRESS, nothing canceled`() {
        association(inFlight = associationMandate(REQUESTED, qontoMandateId = null), active = associationMandate(APPROVED, "q-a"))

        val ex = assertThrows<DirectDebitMandateConflictException> { service.revoke(userId) }

        assertEquals("SIGNATURE_ALREADY_IN_PROGRESS", ex.errorCode)
        verify(exactly = 0) { sync.cancel(any(), any(), any()) }
    }

    @Test
    fun `revoke - the signed mandate is canceled at Qonto`() {
        val active = associationMandate(APPROVED, "q-a")
        association(inFlight = null, active = active)
        every { sync.cancel(active.id!!, "q-a", "at") } returns canceled(active)

        service.revoke(userId)

        verify(exactly = 1) { sync.cancel(active.id!!, "q-a", "at") }
        verify { applier.requestEnd(active.id!!, DirectDebitMandateEndReason.REVOKED_BY_ASSOCIATION) }
    }

    @Test
    fun `revoke - a signed mandate that must stay in force is a coded 409 before any call to Qonto`() {
        val pending = associationMandate(PENDING_SIGNATURE, "q-p")
        val active = associationMandate(APPROVED, "q-a")
        association(inFlight = pending, active = active)

        mapOf(
            DirectDebitMandateRevocationBlocker.CAMPAIGN to "REVOCATION_BLOCKED_BY_CAMPAIGN",
            DirectDebitMandateRevocationBlocker.INVOICE to "REVOCATION_BLOCKED_BY_INVOICE",
        ).forEach { (blocker, code) ->
            every { revocationGuard.blockerOf(associationId) } returns blocker
            val ex = assertThrows<DirectDebitMandateConflictException> { service.revoke(userId) }
            assertEquals(code, ex.errorCode)
            assertEquals(HttpStatus.CONFLICT, ex.httpStatus)
        }
        verify(exactly = 0) { sync.cancel(any(), any(), any()) }
        verify(exactly = 0) { tokenManager.getValidAccessToken() }
    }

    @Test
    fun `revoke - a first mandate awaiting its signature alone is canceled without reading the guard`() {
        val pending = associationMandate(PENDING_SIGNATURE, "q-p")
        association(inFlight = pending, active = null)
        every { revocationGuard.blockerOf(any()) } returns DirectDebitMandateRevocationBlocker.CAMPAIGN
        every { sync.cancel(pending.id!!, "q-p", "at") } returns canceled(pending)

        service.revoke(userId)

        verify(exactly = 0) { revocationGuard.blockerOf(any()) }
        verify(exactly = 1) { sync.cancel(pending.id!!, "q-p", "at") }
    }

    @Test
    fun `revoke - the mandate awaiting its signature is canceled first, then the signed one`() {
        val pending = associationMandate(PENDING_SIGNATURE, "q-p")
        val active = associationMandate(APPROVED, "q-a")
        association(inFlight = pending, active = active)
        every { sync.cancel(pending.id!!, "q-p", "at") } returns canceled(pending)
        every { sync.cancel(active.id!!, "q-a", "at") } returns canceled(active)

        service.revoke(userId)

        verifyOrder {
            sync.cancel(pending.id!!, "q-p", "at")
            sync.cancel(active.id!!, "q-a", "at")
        }
    }

    @Test
    fun `revoke - a first mandate awaiting its signature alone is canceled`() {
        val pending = associationMandate(PENDING_SIGNATURE, "q-p")
        association(inFlight = pending, active = null)
        every { sync.cancel(pending.id!!, "q-p", "at") } returns canceled(pending)

        service.revoke(userId)

        verify(exactly = 1) { sync.cancel(pending.id!!, "q-p", "at") }
    }

    @Test
    fun `revoke - Qonto refusing the signed mandate is the 422, after the pending one was canceled`() {
        val pending = associationMandate(PENDING_SIGNATURE, "q-p")
        val active = associationMandate(APPROVED, "q-a")
        association(inFlight = pending, active = active)
        every { sync.cancel(pending.id!!, "q-p", "at") } returns canceled(pending)
        every { sync.cancel(active.id!!, "q-a", "at") } throws DirectDebitMandateNotCancelableException("no")

        val ex = assertThrows<DirectDebitMandateNotCancelableException> { service.revoke(userId) }

        assertEquals("MANDATE_NOT_CANCELABLE", ex.errorCode)
        verify(exactly = 1) { sync.cancel(pending.id!!, "q-p", "at") }
    }

    @Test
    fun `revoke - a cancellation Qonto did not take, the mandate still signed, is a 502`() {
        val active = associationMandate(APPROVED, "q-a")
        association(inFlight = null, active = active)
        every { sync.cancel(active.id!!, "q-a", "at") } returns DirectDebitMandateTransition(active.id!!, APPROVED, APPROVED)

        assertThrows<DirectDebitMandateUpstreamException> { service.revoke(userId) }
    }

    @Test
    fun `revoke - a pending mandate unknown at Qonto, closed by its re-read, does not stop the revocation`() {
        val pending = associationMandate(PENDING_SIGNATURE, "q-p")
        val active = associationMandate(APPROVED, "q-a")
        association(inFlight = pending, active = active)
        every { sync.cancel(pending.id!!, "q-p", "at") } throws DirectDebitMandateVanishedException(true, "gone")
        every { sync.cancel(active.id!!, "q-a", "at") } returns canceled(active)

        service.revoke(userId)

        verify(exactly = 1) { sync.cancel(active.id!!, "q-a", "at") }
    }

    @Test
    fun `cancel request - no association profile is a 404, nothing awaiting its signature a 409 NO_PENDING_REQUEST`() {
        every { profileRepository.findByUserId(userId) } returns Optional.empty()
        assertThrows<UserNotFoundException> { service.cancelRequest(userId) }

        association(inFlight = null, active = associationMandate(APPROVED, "q-a"))
        val ex = assertThrows<DirectDebitMandateConflictException> { service.cancelRequest(userId) }
        assertEquals("NO_PENDING_REQUEST", ex.errorCode)
        assertEquals(HttpStatus.CONFLICT, ex.httpStatus)
        verify(exactly = 0) { sync.cancel(any(), any(), any()) }
    }

    @Test
    fun `cancel request - a request being created at Qonto is a 409 SIGNATURE_ALREADY_IN_PROGRESS, nothing canceled`() {
        association(inFlight = associationMandate(REQUESTED, qontoMandateId = null), active = null)

        val ex = assertThrows<DirectDebitMandateConflictException> { service.cancelRequest(userId) }

        assertEquals("SIGNATURE_ALREADY_IN_PROGRESS", ex.errorCode)
        verify(exactly = 0) { sync.cancel(any(), any(), any()) }
    }

    @Test
    fun `cancel request - only the mandate awaiting its signature is canceled, the signed one stays, no guard read`() {
        val pending = associationMandate(PENDING_SIGNATURE, "q-p")
        val active = associationMandate(APPROVED, "q-a")
        association(inFlight = pending, active = active)
        every { revocationGuard.blockerOf(any()) } returns DirectDebitMandateRevocationBlocker.INVOICE
        every { sync.cancel(pending.id!!, "q-p", "at") } returns canceled(pending)

        service.cancelRequest(userId)

        verify(exactly = 1) { sync.cancel(pending.id!!, "q-p", "at") }
        verify(exactly = 0) { sync.cancel(active.id!!, any(), any()) }
        verify(exactly = 0) { revocationGuard.blockerOf(any()) }
    }

    @Test
    fun `cancel request - Qonto refusing is the 422, still pending a 502, unknown at Qonto and closed is done`() {
        val pending = associationMandate(PENDING_SIGNATURE, "q-p")
        association(inFlight = pending, active = null)

        every { sync.cancel(pending.id!!, "q-p", "at") } throws DirectDebitMandateNotCancelableException("no")
        assertEquals("MANDATE_NOT_CANCELABLE", assertThrows<DirectDebitMandateNotCancelableException> { service.cancelRequest(userId) }.errorCode)

        every { sync.cancel(pending.id!!, "q-p", "at") } returns DirectDebitMandateTransition(pending.id!!, PENDING_SIGNATURE, PENDING_SIGNATURE)
        assertThrows<DirectDebitMandateUpstreamException> { service.cancelRequest(userId) }

        every { sync.cancel(pending.id!!, "q-p", "at") } throws DirectDebitMandateVanishedException(true, "gone")
        service.cancelRequest(userId)
    }

    @Test
    fun `finish replacement - a mandate Qonto already closed is not canceled again`() {
        given(mandate(REPLACED))
        every { sync.reRead(mandateId, "q-1", "at") } returns
            (QontoMandate("q-1", "cl-1", "RUM-1", "canceled", null, null, null) to DirectDebitMandateTransition(mandateId, REPLACED, CANCELED))

        assertEquals(CANCELED, service.finishReplacement(mandateId).to)
        verify(exactly = 0) { sync.cancel(any(), any(), any()) }
    }

    @Test
    fun `finish replacement - a mandate Qonto still shows signed is canceled there`() {
        given(mandate(REPLACED))
        every { sync.reRead(mandateId, "q-1", "at") } returns
            (QontoMandate("q-1", "cl-1", "RUM-1", "approved", null, null, null) to DirectDebitMandateTransition(mandateId, REPLACED, REPLACED))
        every { sync.cancel(mandateId, "q-1", "at") } returns DirectDebitMandateTransition(mandateId, REPLACED, CANCELED)

        assertEquals(CANCELED, service.finishReplacement(mandateId).to)
    }

    @Test
    fun `on replaced - Qonto refusing the cancellation raises an alert and never throws`() {
        given(mandate(REPLACED))
        every { sync.reRead(mandateId, "q-1", "at") } returns
            (QontoMandate("q-1", "cl-1", "RUM-1", "approved", null, null, null) to DirectDebitMandateTransition(mandateId, REPLACED, REPLACED))
        every { sync.cancel(mandateId, "q-1", "at") } throws DirectDebitMandateNotCancelableException("no")

        service.onReplaced(DirectDebitMandateReplacedEvent(mandateId))

        verify(exactly = 1) {
            alerts.reportForSubject(TechnicalAlertKind.QONTO_MANDATE_FAILURE, "direct debit mandate $mandateId", any())
        }
    }

    @Test
    fun `on replaced - a Qonto failure is alerted once, by the cancellation, and never throws`() {
        given(mandate(REPLACED))
        every { sync.reRead(mandateId, "q-1", "at") } returns
            (QontoMandate("q-1", "cl-1", "RUM-1", "approved", null, null, null) to DirectDebitMandateTransition(mandateId, REPLACED, REPLACED))
        every { sync.cancel(mandateId, "q-1", "at") } throws QontoUnavailableException("POST /v2/sepa/direct_debit_mandates/{id}/cancel", 503)

        service.onReplaced(DirectDebitMandateReplacedEvent(mandateId))

        verify(exactly = 1) { alerts.reportForSubject(any(), any(), any()) }
    }
}
