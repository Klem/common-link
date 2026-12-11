package org.commonlink.service

import com.fasterxml.jackson.databind.ObjectMapper
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import io.mockk.verifyOrder
import org.commonlink.entity.DirectDebitMandate
import org.commonlink.entity.DirectDebitMandateStatus
import org.commonlink.entity.QontoConnection
import org.commonlink.entity.QontoMandateResponseKind
import org.commonlink.exception.DirectDebitMandateVanishedException
import org.commonlink.exception.QontoUnavailableException
import org.commonlink.repository.DirectDebitMandateRepository
import org.commonlink.repository.QontoConnectionRepository
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.ObjectProvider
import java.time.Instant
import java.util.UUID

/**
 * [DirectDebitMandateWebhookService] and [DirectDebitMandateWebhookProcessor] on mocks: the signature is checked with
 * the stored secret before anything is read, only a mandate webhook of ours is kept (raw bytes, as `WEBHOOK`) then
 * re-read, anything else is ignored without being kept, and a failed re-read is reported, never thrown back.
 * The real signature check, storage and re-read are covered on PostgreSQL by `DirectDebitMandateWebhookPostgresTest`.
 */
class DirectDebitMandateWebhookServiceTest {

    private val connectionRepository = mockk<QontoConnectionRepository>()
    private val verifier = mockk<QontoWebhookSignatureVerifier>()
    private val mandateRepository = mockk<DirectDebitMandateRepository>()
    private val store = mockk<QontoMandateResponseStore>(relaxed = true)
    private val processor = mockk<DirectDebitMandateWebhookProcessor>(relaxed = true)
    private val service = DirectDebitMandateWebhookService(
        connectionRepository, verifier, mandateRepository, store, ObjectMapper(), processor,
    )

    private val mandateId = UUID.randomUUID()
    private val at = Instant.parse("2026-12-04T10:00:00Z")
    private val mandate = DirectDebitMandate(
        id = mandateId, associationId = UUID.randomUUID(), status = DirectDebitMandateStatus.PENDING_SIGNATURE,
        qontoMandateId = "q-1", requestedBy = UUID.randomUUID(), requestedByEmail = "compte@asso.example",
        signerName = "Marie Dupont", signerRole = "Trésorière", signaturePlace = "Poitiers", authorised = true,
        requestedAt = at, requestedIp = "203.0.113.7", createdAt = at, updatedAt = at,
    )

    /** Qonto's documented example of the `accepted` event (its `status` is `signed`, never believed). */
    private val accepted = """{"id":"123e4567-e89b-12d3-a456-426614174000","subscription_id":"123e4567-e89b-12d3-a456-426614174000",""" +
        """"organization_id":"123e4567-e89b-12d3-a456-426614174000","membership_id":"123e4567-e89b-12d3-a456-426614174000",""" +
        """"type":"v1/sepa-direct-debit-mandates","created_at":"2025-01-24T10:55:00Z","data":{"event":"accepted",""" +
        """"id":"q-1","unique_mandate_reference":"UMR-...","status":"signed","mandate_signature_date":"2025-01-24T10:55:00Z"}}"""

    @BeforeEach
    fun setUp() {
        every { connectionRepository.findSingle() } returns mockk<QontoConnection> { every { webhookSecret } returns "secret" }
        every { verifier.isValid(any(), any(), any()) } returns true
        every { mandateRepository.findByQontoMandateId("q-1") } returns mandate
        every { mandateRepository.findByQontoMandateId(neq("q-1")) } returns null
    }

    @Test
    fun `a signed webhook of one of our mandates - raw body kept as WEBHOOK, then the re-read scheduled`() {
        val body = accepted.toByteArray()

        assertEquals(QontoWebhookOutcome.MANDATE, service.receive(body, "t=1,v1=x"))

        verifyOrder {
            verifier.isValid(body, "t=1,v1=x", "secret")
            store.record(mandateId, QontoMandateResponseKind.WEBHOOK, null, accepted)
            processor.reRead(mandateId)
        }
    }

    @Test
    fun `a rejected signature - nothing parsed, looked up, kept nor re-read`() {
        every { verifier.isValid(any(), any(), any()) } returns false

        assertEquals(QontoWebhookOutcome.REJECTED, service.receive(accepted.toByteArray(), null))

        verify(exactly = 0) { mandateRepository.findByQontoMandateId(any()) }
        verify(exactly = 0) { store.record(any(), any(), any(), any()) }
        verify(exactly = 0) { processor.reRead(any()) }
    }

    @Test
    fun `no connection - checked with no secret, which the verifier rejects`() {
        every { connectionRepository.findSingle() } returns null
        every { verifier.isValid(any(), any(), null) } returns false

        assertEquals(QontoWebhookOutcome.REJECTED, service.receive(accepted.toByteArray(), "t=1,v1=x"))
    }

    @Test
    fun `unreadable body, another type, no id or a mandate not ours - ignored, nothing kept`() {
        listOf(
            "not json",
            "",
            accepted.replace("v1/sepa-direct-debit-mandates", "v1/transactions"),
            """{"type":"v1/sepa-direct-debit-mandates","data":{"event":"accepted"}}""",
            accepted.replace("\"id\":\"q-1\"", "\"id\":\"q-other\""),
        ).forEach { body ->
            assertEquals(QontoWebhookOutcome.IGNORED, service.accept(body.toByteArray()), body)
        }

        verify(exactly = 0) { store.record(any(), any(), any(), any()) }
        verify(exactly = 0) { processor.reRead(any()) }
    }

    @Test
    fun `the same webhook twice - kept twice and re-read twice (the re-read moves the state once)`() {
        service.receive(accepted.toByteArray(), "t=1,v1=x")
        service.receive(accepted.toByteArray(), "t=1,v1=x")

        verify(exactly = 2) { store.record(mandateId, QontoMandateResponseKind.WEBHOOK, null, accepted) }
        verify(exactly = 2) { processor.reRead(mandateId) }
    }

    @Test
    fun `processor - a failed re-read is reported as a webhook failure, a vanished mandate only logged`() {
        val mandateService = mockk<DirectDebitMandateService>()
        val alerts = mockk<TechnicalAlertService>(relaxed = true)
        val alertProvider = mockk<ObjectProvider<TechnicalAlertService>> { every { ifAvailable } returns alerts }
        val asyncProcessor = DirectDebitMandateWebhookProcessor(mandateService, alertProvider)

        every { mandateService.reRead(mandateId) } throws QontoUnavailableException("GET /v2/sepa/direct_debit_mandates/{id}", 503)
        asyncProcessor.reRead(mandateId)
        verify(exactly = 1) {
            alerts.reportFailure(TechnicalAlertKind.WEBHOOK_PROCESSING_FAILURE, "POST", "/api/public/webhooks/qonto/events", any())
        }

        every { mandateService.reRead(mandateId) } throws DirectDebitMandateVanishedException(true, "gone")
        asyncProcessor.reRead(mandateId)
        verify(exactly = 1) { alerts.reportFailure(any(), any(), any(), any()) }
    }
}
