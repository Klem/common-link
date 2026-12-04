package org.commonlink.service

import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import org.commonlink.entity.DirectDebitMandate
import org.commonlink.entity.DirectDebitMandateStatus
import org.commonlink.entity.DirectDebitMandateStatus.APPROVED
import org.commonlink.entity.DirectDebitMandateStatus.CANCELED
import org.commonlink.entity.DirectDebitMandateStatus.PENDING_SIGNATURE
import org.commonlink.entity.DirectDebitMandateStatus.REQUESTED
import org.commonlink.exception.DirectDebitMandateNotCancelableException
import org.commonlink.exception.DirectDebitMandateUpstreamException
import org.commonlink.exception.DirectDebitMandateVanishedException
import org.commonlink.exception.NotFoundException
import org.commonlink.exception.QontoNotConfiguredException
import org.commonlink.exception.QontoUnavailableException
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
 * failure becomes a 502 with an alert, and an unusable connection a 503.
 */
class DirectDebitMandateServiceTest {

    private val repository = mockk<DirectDebitMandateRepository>()
    private val tokenManager = mockk<QontoTokenManager>()
    private val sync = mockk<DirectDebitMandateQontoSync>()
    private val alerts = mockk<TechnicalAlertService>(relaxed = true)
    private val alertProvider = mockk<ObjectProvider<TechnicalAlertService>> { every { ifAvailable } returns alerts }
    private val service = DirectDebitMandateService(repository, tokenManager, sync, alertProvider)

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
        assertThrows<NotFoundException> { service.cancel(mandateId) }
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

        assertEquals(CANCELED, service.cancel(mandateId).to)
        verify(exactly = 0) { alerts.reportForSubject(any(), any(), any()) }
    }

    @Test
    fun `cancel - a mandate that never reached Qonto is not cancelable, nothing called`() {
        given(mandate(REQUESTED, qontoMandateId = null))

        assertThrows<DirectDebitMandateNotCancelableException> { service.cancel(mandateId) }
        verify(exactly = 0) { sync.cancel(any(), any(), any()) }
    }

    @Test
    fun `cancel - mandate_not_cancelable goes on as the coded 422`() {
        given(mandate(APPROVED))
        every { sync.cancel(mandateId, "q-1", "at") } throws DirectDebitMandateNotCancelableException("no")

        val ex = assertThrows<DirectDebitMandateNotCancelableException> { service.cancel(mandateId) }
        assertEquals("MANDATE_NOT_CANCELABLE", ex.errorCode)
        assertEquals(HttpStatus.UNPROCESSABLE_CONTENT, ex.httpStatus)
        verify(exactly = 0) { alerts.reportForSubject(any(), any(), any()) }
    }

    @Test
    fun `cancel - a mandate unknown at Qonto goes on as is, no 502 and no second alert`() {
        given(mandate(PENDING_SIGNATURE))
        every { sync.cancel(mandateId, "q-1", "at") } throws DirectDebitMandateVanishedException(true, "gone")

        assertThrows<DirectDebitMandateVanishedException> { service.cancel(mandateId) }
        verify(exactly = 0) { alerts.reportForSubject(any(), any(), any()) }
    }

    @Test
    fun `cancel - any other Qonto failure is a 502 with an alert`() {
        given(mandate(APPROVED))
        every { sync.cancel(mandateId, "q-1", "at") } throws QontoUnavailableException("POST /v2/sepa/direct_debit_mandates/{id}/cancel", 503)

        assertThrows<DirectDebitMandateUpstreamException> { service.cancel(mandateId) }
        verify { alerts.reportForSubject(TechnicalAlertKind.QONTO_MANDATE_FAILURE, "direct debit mandate $mandateId", any()) }
    }
}
