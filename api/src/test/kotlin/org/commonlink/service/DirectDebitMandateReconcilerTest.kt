package org.commonlink.service

import io.mockk.every
import io.mockk.mockk
import io.mockk.slot
import io.mockk.verify
import org.commonlink.entity.DirectDebitMandate
import org.commonlink.entity.DirectDebitMandateStatus
import org.commonlink.entity.DirectDebitMandateStatus.APPROVED
import org.commonlink.entity.DirectDebitMandateStatus.CANCELED
import org.commonlink.entity.DirectDebitMandateStatus.CREATION_FAILED
import org.commonlink.entity.DirectDebitMandateStatus.PENDING_SIGNATURE
import org.commonlink.entity.DirectDebitMandateStatus.REPLACED
import org.commonlink.entity.DirectDebitMandateStatus.REQUESTED
import org.commonlink.entity.QontoConnection
import org.commonlink.entity.QontoConnectionState
import org.commonlink.exception.DirectDebitMandateNotCancelableException
import org.commonlink.exception.DirectDebitMandateVanishedException
import org.commonlink.exception.QontoUnavailableException
import org.commonlink.repository.DirectDebitMandateRepository
import org.commonlink.repository.QontoConnectionRepository
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty
import org.springframework.scheduling.annotation.Scheduled
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.ZoneOffset
import java.util.UUID

/**
 * [DirectDebitMandateReconciler] on mocks: the in-flight mandates are swept (query on PostgreSQL in
 * `DirectDebitMandateWebhookPostgresTest`), a pending mandate is re-read, a
 * request is closed against the 5-minute cutoff, a failure on one mandate never stops the sweep, nothing runs without
 * an active Qonto connection, the interval is the bare configured property, and the bean is absent in demo mode. The
 * `REPLACED` mandates are ended one by one ([DirectDebitMandateService.finishReplacement], S6.1). Audit B1: every
 * `APPROVED` mandate is re-read by its own daily sweep, on its own configured interval, with the same rules (query and
 * end-to-end cancellation on PostgreSQL in `DirectDebitMandateWebhookPostgresTest`).
 */
class DirectDebitMandateReconcilerTest {

    private val mandateRepository = mockk<DirectDebitMandateRepository>()
    private val connectionRepository = mockk<QontoConnectionRepository>()
    private val mandateService = mockk<DirectDebitMandateService>()
    private val applier = mockk<DirectDebitMandateStateApplier>()
    private val reconciler = DirectDebitMandateReconciler(mandateRepository, connectionRepository, mandateService, applier)

    private val now = Instant.parse("2026-12-04T10:00:00Z")

    private fun mandate(status: DirectDebitMandateStatus) = DirectDebitMandate(
        id = UUID.randomUUID(), associationId = UUID.randomUUID(), status = status, qontoMandateId = "q-${UUID.randomUUID()}",
        requestedBy = UUID.randomUUID(), requestedByEmail = "compte@asso.example", signerName = "Marie Dupont",
        signerRole = "Trésorière", signaturePlace = "Poitiers", authorised = true, requestedAt = now,
        requestedIp = "203.0.113.7", createdAt = now, updatedAt = now,
    )

    private fun connected(state: QontoConnectionState?) {
        every { connectionRepository.findSingle() } returns state?.let { s -> mockk<QontoConnection> { every { this@mockk.state } returns s } }
    }

    @BeforeEach
    fun setUp() {
        reconciler.clock = Clock.fixed(now, ZoneOffset.UTC)
        connected(QontoConnectionState.ACTIVE)
        every { mandateRepository.findReplaced() } returns emptyList()
    }

    @Test
    fun `sweep - pending re-read, request closed against the 5-minute cutoff`() {
        val pending = mandate(PENDING_SIGNATURE)
        val requested = mandate(REQUESTED)
        val cutoff = slot<Instant>()
        every { mandateRepository.findInFlight() } returns listOf(pending, requested)
        every { mandateService.reRead(pending.id!!) } returns DirectDebitMandateTransition(pending.id!!, PENDING_SIGNATURE, APPROVED)
        every { applier.closeIfStale(requested.id!!, capture(cutoff)) } returns
            DirectDebitMandateTransition(requested.id!!, REQUESTED, CREATION_FAILED)

        reconciler.sweep()

        assertEquals(now.minus(Duration.ofMinutes(5)), cutoff.captured)
        verify(exactly = 1) { mandateService.reRead(pending.id!!) }
        verify(exactly = 0) { mandateService.reRead(requested.id!!) }
    }

    @Test
    fun `sweep - a failure on one mandate never stops the others`() {
        val first = mandate(PENDING_SIGNATURE)
        val second = mandate(PENDING_SIGNATURE)
        every { mandateRepository.findInFlight() } returns listOf(first, second)
        every { mandateService.reRead(first.id!!) } throws QontoUnavailableException("GET /v2/sepa/direct_debit_mandates/{id}", 503)
        every { mandateService.reRead(second.id!!) } returns DirectDebitMandateTransition(second.id!!, PENDING_SIGNATURE, APPROVED)

        reconciler.sweep()

        verify(exactly = 1) { mandateService.reRead(second.id!!) }
    }

    @Test
    fun `sweep - a mandate unknown at Qonto is only logged, the sweep goes on`() {
        val gone = mandate(PENDING_SIGNATURE)
        val next = mandate(PENDING_SIGNATURE)
        every { mandateRepository.findInFlight() } returns listOf(gone, next)
        every { mandateService.reRead(gone.id!!) } throws DirectDebitMandateVanishedException(true, "gone")
        every { mandateService.reRead(next.id!!) } returns DirectDebitMandateTransition(next.id!!, PENDING_SIGNATURE, PENDING_SIGNATURE)

        reconciler.sweep()

        verify(exactly = 1) { mandateService.reRead(next.id!!) }
    }

    @Test
    fun `sweep - nothing read without a connection or with a broken one`() {
        listOf(null, QontoConnectionState.BROKEN).forEach { state ->
            connected(state)
            reconciler.sweep()
        }

        verify(exactly = 0) { mandateRepository.findInFlight() }
        verify(exactly = 0) { mandateRepository.findReplaced() }
    }

    @Test
    fun `sweep - each replaced mandate is ended, a failure on one never stops the others`() {
        val refused = mandate(REPLACED)
        val ended = mandate(REPLACED)
        every { mandateRepository.findInFlight() } returns emptyList()
        every { mandateRepository.findReplaced() } returns listOf(refused, ended)
        every { mandateService.finishReplacement(refused.id!!) } throws DirectDebitMandateNotCancelableException("no")
        every { mandateService.finishReplacement(ended.id!!) } returns DirectDebitMandateTransition(ended.id!!, REPLACED, CANCELED)

        reconciler.sweep()

        verify(exactly = 1) { mandateService.finishReplacement(refused.id!!) }
        verify(exactly = 1) { mandateService.finishReplacement(ended.id!!) }
    }

    @Test
    fun `sweepApproved - each signed mandate re-read, a failure or a 404 on one never stops the others`() {
        val failing = mandate(APPROVED)
        val vanished = mandate(APPROVED)
        val canceled = mandate(APPROVED)
        every { mandateRepository.findApproved() } returns listOf(failing, vanished, canceled)
        every { mandateService.reRead(failing.id!!) } throws QontoUnavailableException("GET /v2/sepa/direct_debit_mandates/{id}", 503)
        every { mandateService.reRead(vanished.id!!) } throws DirectDebitMandateVanishedException(false, "gone")
        every { mandateService.reRead(canceled.id!!) } returns DirectDebitMandateTransition(canceled.id!!, APPROVED, CANCELED)

        reconciler.sweepApproved()

        listOf(failing, vanished, canceled).forEach { m -> verify(exactly = 1) { mandateService.reRead(m.id!!) } }
        verify(exactly = 0) { mandateRepository.findInFlight() }
    }

    @Test
    fun `sweepApproved - nothing read without a connection or with a broken one`() {
        listOf(null, QontoConnectionState.BROKEN).forEach { state ->
            connected(state)
            reconciler.sweepApproved()
        }

        verify(exactly = 0) { mandateRepository.findApproved() }
        verify(exactly = 0) { mandateService.reRead(any()) }
    }

    @Test
    fun `scheduler - the signed mandates sweep runs on its own configured interval, set in the 3 yml files`() {
        val sweep = DirectDebitMandateReconciler::class.java.getMethod("sweepApproved").getAnnotation(Scheduled::class.java)

        assertEquals("\${app.qonto.approved-mandate-sweep-delay:P1D}", sweep.fixedDelayString)
        assertEquals("\${app.qonto.mandate-reconciler-initial-delay:PT2M}", sweep.initialDelayString)
        listOf("application.yml", "application-staging.yml", "application-prod.yml").forEach { file ->
            val yml = javaClass.classLoader.getResource(file)!!.readText()
            assertTrue(yml.contains("approved-mandate-sweep-delay: \${QONTO_APPROVED_MANDATE_SWEEP_DELAY:P1D}"), file)
        }
    }

    @Test
    fun `scheduler - interval and initial delay are the bare configured properties, set in the 3 yml files`() {
        val sweep = DirectDebitMandateReconciler::class.java.getMethod("sweep").getAnnotation(Scheduled::class.java)

        assertEquals("\${app.qonto.mandate-reconciler-delay:PT1H}", sweep.fixedDelayString)
        assertEquals("\${app.qonto.mandate-reconciler-initial-delay:PT2M}", sweep.initialDelayString)
        listOf("application.yml", "application-staging.yml", "application-prod.yml").forEach { file ->
            val yml = javaClass.classLoader.getResource(file)!!.readText()
            assertTrue(yml.contains("mandate-reconciler-delay: \${QONTO_MANDATE_RECONCILER_DELAY:PT1H}"), file)
        }
    }

    @Test
    fun `demo mode - the bean exists only when app qonto mock is false or absent`() {
        val condition = DirectDebitMandateReconciler::class.java.getAnnotation(ConditionalOnProperty::class.java)

        assertEquals("app.qonto", condition.prefix)
        assertEquals(listOf("mock"), condition.name.toList())
        assertEquals("false", condition.havingValue)
        assertTrue(condition.matchIfMissing)
    }
}
