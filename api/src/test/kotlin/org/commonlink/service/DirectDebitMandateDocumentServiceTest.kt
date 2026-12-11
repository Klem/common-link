package org.commonlink.service

import io.mockk.every
import io.mockk.mockk
import io.mockk.slot
import io.mockk.verify
import org.commonlink.entity.AssociationProfile
import org.commonlink.entity.DirectDebitMandate
import org.commonlink.entity.DirectDebitMandateDocument
import org.commonlink.entity.DirectDebitMandateStatus
import org.commonlink.event.DirectDebitMandateApprovedEvent
import org.commonlink.exception.DirectDebitMandateNotFoundException
import org.commonlink.exception.NotFoundException
import org.commonlink.repository.AssociationProfileRepository
import org.commonlink.repository.DirectDebitMandateDocumentRepository
import org.commonlink.repository.DirectDebitMandateRepository
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.springframework.beans.factory.ObjectProvider
import org.springframework.http.HttpStatus
import org.springframework.scheduling.annotation.Async
import org.springframework.transaction.event.TransactionPhase
import org.springframework.transaction.event.TransactionalEventListener
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import java.util.Optional
import java.util.UUID

/**
 * [DirectDebitMandateDocumentService] on mocks: the PDF stored once, before the commit of the approval; the copy sent
 * after it, asynchronously, a failure only logged and alerted; the stored PDF of the mandate the tab shows served (the
 * signed one, else the revoked one suspending the collection), 404 `NO_ACTIVE_MANDATE` otherwise. The whole path on PostgreSQL: `DirectDebitMandateWebhookPostgresTest`.
 */
class DirectDebitMandateDocumentServiceTest {

    private val mandates = mockk<DirectDebitMandateRepository>()
    private val documents = mockk<DirectDebitMandateDocumentRepository>()
    private val profiles = mockk<AssociationProfileRepository>()
    private val pdfService = mockk<DirectDebitMandatePdfService>()
    private val copySender = mockk<DirectDebitMandateCopySender>()
    private val alerts = mockk<TechnicalAlertService>(relaxed = true)
    private val alertProvider = mockk<ObjectProvider<TechnicalAlertService>> { every { ifAvailable } returns alerts }
    private val standingService = mockk<DirectDebitMandateStandingService>()
    private val service = DirectDebitMandateDocumentService(
        mandates, documents, profiles, pdfService, copySender, alertProvider, standingService,
    )

    private val now = Instant.parse("2026-12-04T10:00:00.123456789Z")
    private val mandateId = UUID.randomUUID()
    private val associationId = UUID.randomUUID()
    private val userId = UUID.randomUUID()
    private val profile = mockk<AssociationProfile> { every { id } returns associationId }
    private val pdf = byteArrayOf(9, 8, 7)

    private val mandate = DirectDebitMandate(
        id = mandateId, associationId = associationId, status = DirectDebitMandateStatus.APPROVED,
        uniqueMandateReference = "RUM-1", requestedBy = userId, requestedByEmail = "compte@asso.example",
        signerName = "Marie Dupont", signerRole = "Trésorière", authorised = true, requestedAt = now,
        requestedIp = "203.0.113.7", createdAt = now, updatedAt = now,
    )

    @BeforeEach
    fun setUp() {
        service.clock = Clock.fixed(now, ZoneOffset.UTC)
        every { mandates.findById(mandateId) } returns Optional.of(mandate)
        every { profiles.findById(associationId) } returns Optional.of(profile)
        every { documents.save(any()) } answers { firstArg() }
    }

    @Test
    fun `storePdf - the PDF of the approved mandate is stored with its generation time`() {
        every { documents.findByMandateId(mandateId) } returns null
        every { pdfService.generate(mandate, profile) } returns pdf
        val stored = slot<DirectDebitMandateDocument>()
        every { documents.save(capture(stored)) } answers { firstArg() }

        service.storePdf(DirectDebitMandateApprovedEvent(mandateId))

        assertEquals(mandateId, stored.captured.mandateId)
        assertArrayEquals(pdf, stored.captured.pdfBytes)
        assertEquals(Instant.parse("2026-12-04T10:00:00.123456Z"), stored.captured.generatedAt)
    }

    @Test
    fun `storePdf - a mandate that already has its document is left alone`() {
        every { documents.findByMandateId(mandateId) } returns
            DirectDebitMandateDocument(mandateId = mandateId, pdfBytes = pdf, generatedAt = now)

        service.storePdf(DirectDebitMandateApprovedEvent(mandateId))

        verify(exactly = 0) { pdfService.generate(any(), any()) }
        verify(exactly = 0) { documents.save(any()) }
    }

    @Test
    fun `listeners - PDF before the commit, copy after it and asynchronous`() {
        val store = DirectDebitMandateDocumentService::class.java.getMethod("storePdf", DirectDebitMandateApprovedEvent::class.java)
        val copy = DirectDebitMandateDocumentService::class.java.getMethod("sendCopy", DirectDebitMandateApprovedEvent::class.java)

        assertEquals(TransactionPhase.BEFORE_COMMIT, store.getAnnotation(TransactionalEventListener::class.java).phase)
        assertEquals(TransactionPhase.AFTER_COMMIT, copy.getAnnotation(TransactionalEventListener::class.java).phase)
        assertEquals(true, copy.isAnnotationPresent(Async::class.java))
    }

    @Test
    fun `sendCopy - the copy sender is called, no alert`() {
        every { copySender.send(mandateId) } returns true

        service.sendCopy(DirectDebitMandateApprovedEvent(mandateId))

        verify(exactly = 0) { alerts.reportForSubject(any(), any(), any()) }
    }

    @Test
    fun `sendCopy - a failed send never throws and raises an alert`() {
        every { copySender.send(mandateId) } throws IllegalStateException("smtp down")

        service.sendCopy(DirectDebitMandateApprovedEvent(mandateId))

        verify { alerts.reportForSubject(TechnicalAlertKind.DIRECT_DEBIT_MANDATE_COPY_NOT_SENT, "direct debit mandate $mandateId", any()) }
    }

    /** The association stands with [active] signed, or with [revoked] suspending the collection. */
    private fun standing(active: DirectDebitMandate? = null, revoked: DirectDebitMandate? = null) =
        DirectDebitMandateStanding(active, null, null, false, revoked != null, revoked)

    @Test
    fun `currentPdf - the stored PDF of the signed mandate, named after its RUM`() {
        every { profiles.findByUserId(userId) } returns Optional.of(profile)
        every { standingService.standing(associationId) } returns standing(active = mandate)
        every { documents.findByMandateId(mandateId) } returns DirectDebitMandateDocument(mandateId = mandateId, pdfBytes = pdf, generatedAt = now)

        val download = service.currentPdf(userId)

        assertEquals("mandat-prelevement-RUM-1.pdf", download.fileName)
        assertArrayEquals(pdf, download.pdfBytes)
        verify(exactly = 0) { pdfService.generate(any(), any()) }
    }

    @Test
    fun `currentPdf - the stored PDF of the revoked mandate while it suspends the collection`() {
        every { profiles.findByUserId(userId) } returns Optional.of(profile)
        every { standingService.standing(associationId) } returns standing(revoked = mandate)
        every { documents.findByMandateId(mandateId) } returns DirectDebitMandateDocument(mandateId = mandateId, pdfBytes = pdf, generatedAt = now)

        assertArrayEquals(pdf, service.currentPdf(userId).pdfBytes)
    }

    @Test
    fun `currentPdf - no mandate shown or no document is 404 NO_ACTIVE_MANDATE, no profile a plain 404`() {
        every { profiles.findByUserId(userId) } returns Optional.of(profile)
        every { standingService.standing(associationId) } returns standing()
        val none = assertThrows<DirectDebitMandateNotFoundException> { service.currentPdf(userId) }
        assertEquals("NO_ACTIVE_MANDATE", none.errorCode)
        assertEquals(HttpStatus.NOT_FOUND, none.httpStatus)

        every { standingService.standing(associationId) } returns standing(active = mandate)
        every { documents.findByMandateId(mandateId) } returns null
        assertThrows<DirectDebitMandateNotFoundException> { service.currentPdf(userId) }

        every { profiles.findByUserId(userId) } returns Optional.empty()
        assertThrows<NotFoundException> { service.currentPdf(userId) }
    }
}
