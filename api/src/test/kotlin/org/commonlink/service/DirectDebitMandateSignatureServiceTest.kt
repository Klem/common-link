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
import org.commonlink.entity.DirectDebitMandateStatus.EXPIRED
import org.commonlink.entity.DirectDebitMandateStatus.PENDING_SIGNATURE
import org.commonlink.entity.DirectDebitMandateStatus.REQUESTED
import org.commonlink.entity.QontoConnection
import org.commonlink.entity.QontoConnectionState
import org.commonlink.exception.ConflictException
import org.commonlink.exception.DirectDebitMandateConflictException
import org.commonlink.exception.DirectDebitMandateErrorCode
import org.commonlink.exception.DirectDebitMandateInvalidException
import org.commonlink.exception.DirectDebitMandateVanishedException
import org.commonlink.exception.DirectDebitMandateNotCancelableException
import org.commonlink.exception.DirectDebitMandateUpstreamException
import org.commonlink.exception.QontoNotConfiguredException
import org.commonlink.exception.QontoRequestRefusedException
import org.commonlink.exception.QontoUnavailableException
import org.commonlink.exception.UserNotFoundException
import org.commonlink.repository.AssociationProfileRepository
import org.commonlink.repository.DirectDebitMandateRepository
import org.commonlink.repository.QontoConnectionRepository
import org.commonlink.repository.TestFixtures
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.springframework.beans.factory.ObjectProvider
import org.springframework.test.util.ReflectionTestUtils
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.ZoneOffset
import java.util.Optional
import java.util.UUID

/**
 * [DirectDebitMandateSignatureService] on mocks: the order of the checks (nothing reaches Qonto before them), the
 * client created once with the agreed fields, the take-over of an orphan Qonto mandate, the reuse of a pending link
 * for the same signer only (arbitrage 1 of 03/12), the stale request, and every Qonto failure closing the request
 * with a 502 and an alert; the resumed signature, which only reopens a pending link (S6.2). The locks, constraints and the stored client id are covered on PostgreSQL by
 * `DirectDebitMandateSyncPostgresTest`.
 */
class DirectDebitMandateSignatureServiceTest {

    private val traceService = mockk<DirectDebitMandateTraceService>()
    private val onboardingGate = mockk<OnboardingGateService>(relaxed = true)
    private val profileRepository = mockk<AssociationProfileRepository>()
    private val mandateRepository = mockk<DirectDebitMandateRepository>()
    private val connectionRepository = mockk<QontoConnectionRepository>()
    private val tokenManager = mockk<QontoTokenManager>()
    private val gateway = mockk<QontoGateway>()
    private val sync = mockk<DirectDebitMandateQontoSync>()
    private val applier = mockk<DirectDebitMandateStateApplier>()
    private val alerts = mockk<TechnicalAlertService>(relaxed = true)
    private val alertProvider = mockk<ObjectProvider<TechnicalAlertService>> { every { ifAvailable } returns alerts }
    private val service = DirectDebitMandateSignatureService(
        traceService, onboardingGate, profileRepository, mandateRepository, connectionRepository, tokenManager,
        gateway, sync, applier, alertProvider,
    )

    private val now = Instant.parse("2026-12-03T15:00:00Z")
    private val userId = UUID.randomUUID()
    private val otherUserId = UUID.randomUUID()
    private val associationId = UUID.randomUUID()
    private val newMandateId = UUID.randomUUID()
    private val profile = TestFixtures.associationProfile(
        TestFixtures.associationUser(email = "compte@asso.example"),
        name = "Les Restos",
        contactEmail = "contact@asso.example",
    ).also {
        ReflectionTestUtils.setField(it, "id", associationId)
        it.siren = "775671356"
    }
    private val signer = SignerDeclaration("Marie Dupont", "Trésorière", "Poitiers")
    private val pendingUrl = "https://pay.qonto.com/mandates/q-new"

    private fun mandate(
        status: DirectDebitMandateStatus,
        id: UUID = UUID.randomUUID(),
        requestedBy: UUID = userId,
        qontoMandateId: String? = null,
        requestedAt: Instant = now,
        signaturePlace: String? = "Poitiers",
    ) = DirectDebitMandate(
        id = id, associationId = associationId, status = status, qontoMandateId = qontoMandateId,
        requestedBy = requestedBy, requestedByEmail = "compte@asso.example", signerName = "Marie Dupont",
        signerRole = "Trésorière", signaturePlace = signaturePlace, authorised = true, requestedAt = requestedAt, requestedIp = "203.0.113.7",
        createdAt = requestedAt, updatedAt = requestedAt,
    )

    private fun qonto(id: String, status: String, signUrl: String? = null) =
        QontoMandate(id, "cl-1", "RUM-1", status, null, signUrl, null)

    private fun transition(id: UUID, from: DirectDebitMandateStatus, to: DirectDebitMandateStatus) =
        DirectDebitMandateTransition(id, from, to)

    @BeforeEach
    fun setUp() {
        service.clock = Clock.fixed(now, ZoneOffset.UTC)
        every { traceService.normaliseSigner(any(), any(), any(), any()) } returns signer
        every { profileRepository.findByUserId(userId) } returns Optional.of(profile)
        every { profileRepository.findByUserId(otherUserId) } returns Optional.of(profile)
        every { connectionRepository.findSingle() } returns mockk<QontoConnection> { every { state } returns QontoConnectionState.ACTIVE }
        every { tokenManager.getValidAccessToken() } returns "at"
        every { mandateRepository.existsByAssociationIdAndStatus(associationId, APPROVED) } returns false
        every { mandateRepository.findFirstByAssociationIdAndStatusIn(associationId, any()) } returns null
        every { mandateRepository.existsByQontoMandateId(any()) } returns false
        every { traceService.recordSignatureRequest(any(), any(), any(), any(), any(), any()) } returns mandate(REQUESTED, id = newMandateId)
        every { gateway.createClient("at", any()) } returns QontoCreatedClient(QontoRawResponse(200, "{}"), "cl-1")
        every { profileRepository.setQontoClientIdIfAbsent(associationId, "cl-1") } returns 1
        every { sync.listForClient(newMandateId, "cl-1", "at") } returns emptyList()
        every { sync.create(newMandateId, "cl-1", "at") } returns qonto("q-new", "pending_signature", pendingUrl)
        every { applier.markCreationFailed(newMandateId) } returns transition(newMandateId, REQUESTED, CREATION_FAILED)
    }

    private fun request(userId: UUID = this.userId) =
        service.requestSignature(userId, " Marie Dupont ", "Trésorière", " Poitiers ", true, "203.0.113.7")

    private fun conflictCode(block: () -> Unit) = assertThrows<DirectDebitMandateConflictException> { block() }.code

    @Test
    fun `first request - trace, client created with name, contact e-mail and SIREN, mandate created, link returned`() {
        val draft = slot<QontoClientDraft>()
        every { gateway.createClient("at", capture(draft)) } returns QontoCreatedClient(QontoRawResponse(200, "{}"), "cl-1")

        assertEquals(pendingUrl, request().signUrl)

        assertEquals("Les Restos", draft.captured.name)
        assertEquals("contact@asso.example", draft.captured.email)
        assertEquals("775671356", draft.captured.taxIdentificationNumber)
        verify { traceService.normaliseSigner(" Marie Dupont ", "Trésorière", " Poitiers ", true) }
        verify { traceService.recordSignatureRequest(userId, "Marie Dupont", "Trésorière", "Poitiers", true, "203.0.113.7") }
        verify { profileRepository.setQontoClientIdIfAbsent(associationId, "cl-1") }
        verify { sync.create(newMandateId, "cl-1", "at") }
        verify(exactly = 0) { applier.markCreationFailed(any()) }
    }

    @Test
    fun `client created concurrently by another request - the stored id is used, not the one just created`() {
        every { profileRepository.setQontoClientIdIfAbsent(associationId, "cl-1") } returns 0
        val stored = TestFixtures.associationProfile(TestFixtures.associationUser()).also { it.qontoClientId = "cl-stored" }
        every { profileRepository.findById(associationId) } returns Optional.of(stored)
        every { sync.listForClient(newMandateId, "cl-stored", "at") } returns emptyList()
        every { sync.create(newMandateId, "cl-stored", "at") } returns qonto("q-new", "pending_signature", pendingUrl)

        assertEquals(pendingUrl, request().signUrl)

        verify { sync.create(newMandateId, "cl-stored", "at") }
        verify(exactly = 0) { sync.create(newMandateId, "cl-1", any()) }
    }

    @Test
    fun `a known client is never created again`() {
        profile.qontoClientId = "cl-1"

        request()

        verify(exactly = 0) { gateway.createClient(any(), any()) }
        verify { sync.create(newMandateId, "cl-1", "at") }
    }

    @Test
    fun `no contact e-mail - the requesting account's e-mail, no SIREN - the RNA is never sent`() {
        profile.contactEmail = " "
        profile.siren = null
        val draft = slot<QontoClientDraft>()
        every { gateway.createClient("at", capture(draft)) } returns QontoCreatedClient(QontoRawResponse(200, "{}"), "cl-1")

        request()

        assertEquals("compte@asso.example", draft.captured.email)
        assertNull(draft.captured.taxIdentificationNumber)
    }

    @Test
    fun `a SIREN that is not 9 digits is not sent`() {
        profile.siren = "77567135"
        val draft = slot<QontoClientDraft>()
        every { gateway.createClient("at", capture(draft)) } returns QontoCreatedClient(QontoRawResponse(200, "{}"), "cl-1")

        request()

        assertNull(draft.captured.taxIdentificationNumber)
    }

    @Test
    fun `a signer rule fails before anything else`() {
        every { traceService.normaliseSigner(any(), any(), any(), any()) } throws
            DirectDebitMandateInvalidException(DirectDebitMandateErrorCode.SIGNER_NAME_REQUIRED, "x")

        assertThrows<DirectDebitMandateInvalidException> { request() }

        verify(exactly = 0) { onboardingGate.requireBankReady(any()) }
        verify(exactly = 0) { tokenManager.getValidAccessToken() }
        verify(exactly = 0) { traceService.recordSignatureRequest(any(), any(), any(), any(), any(), any()) }
    }

    @Test
    fun `donation collection not set up - 409 before any trace or call`() {
        every { onboardingGate.requireBankReady(userId) } throws ConflictException("not ready")

        assertThrows<ConflictException> { request() }

        verify(exactly = 0) { traceService.recordSignatureRequest(any(), any(), any(), any(), any(), any()) }
        verify(exactly = 0) { tokenManager.getValidAccessToken() }
    }

    @Test
    fun `Qonto not connected or broken - 503 before any trace`() {
        every { connectionRepository.findSingle() } returns null
        assertThrows<QontoNotConfiguredException> { request() }
        every { connectionRepository.findSingle() } returns mockk<QontoConnection> { every { state } returns QontoConnectionState.BROKEN }
        assertThrows<QontoNotConfiguredException> { request() }

        verify(exactly = 0) { traceService.recordSignatureRequest(any(), any(), any(), any(), any(), any()) }
    }

    @Test
    fun `a signed mandate already exists - 409 MANDATE_ALREADY_ACTIVE`() {
        every { mandateRepository.existsByAssociationIdAndStatus(associationId, APPROVED) } returns true

        assertEquals(DirectDebitMandateErrorCode.MANDATE_ALREADY_ACTIVE, conflictCode { request() })
        verify(exactly = 0) { traceService.recordSignatureRequest(any(), any(), any(), any(), any(), any()) }
    }

    @Test
    fun `replacement - with a signed mandate, a new mandate is created at Qonto, the signed one untouched`() {
        every { mandateRepository.existsByAssociationIdAndStatus(associationId, APPROVED) } returns true

        val link = service.requestSignature(userId, " Marie Dupont ", "Trésorière", " Poitiers ", true, "203.0.113.7", replacement = true)

        assertEquals(pendingUrl, link.signUrl)
        verify { traceService.recordSignatureRequest(userId, "Marie Dupont", "Trésorière", "Poitiers", true, "203.0.113.7") }
        verify { sync.create(newMandateId, "cl-1", "at") }
        verify(exactly = 0) { sync.cancel(any(), any(), any()) }
    }

    @Test
    fun `replacement - without a signed mandate, 409 NO_ACTIVE_MANDATE before any trace`() {
        val code = conflictCode {
            service.requestSignature(userId, " Marie Dupont ", "Trésorière", " Poitiers ", true, "203.0.113.7", replacement = true)
        }

        assertEquals(DirectDebitMandateErrorCode.NO_ACTIVE_MANDATE, code)
        verify(exactly = 0) { traceService.recordSignatureRequest(any(), any(), any(), any(), any(), any()) }
    }

    @Test
    fun `a recent request in flight - 409 SIGNATURE_ALREADY_IN_PROGRESS, the cutoff is 5 minutes ago`() {
        val inFlight = mandate(REQUESTED)
        every { mandateRepository.findFirstByAssociationIdAndStatusIn(associationId, any()) } returns inFlight
        val cutoff = slot<Instant>()
        every { applier.closeIfStale(inFlight.id!!, capture(cutoff)) } returns transition(inFlight.id!!, REQUESTED, REQUESTED)

        assertEquals(DirectDebitMandateErrorCode.SIGNATURE_ALREADY_IN_PROGRESS, conflictCode { request() })
        assertEquals(now.minus(Duration.ofMinutes(5)), cutoff.captured)
        verify(exactly = 0) { traceService.recordSignatureRequest(any(), any(), any(), any(), any(), any()) }
    }

    @Test
    fun `a stale request is closed, then a new one goes through`() {
        val inFlight = mandate(REQUESTED, requestedAt = now.minus(Duration.ofMinutes(6)))
        every { mandateRepository.findFirstByAssociationIdAndStatusIn(associationId, any()) } returns inFlight
        every { applier.closeIfStale(inFlight.id!!, any()) } returns transition(inFlight.id!!, REQUESTED, CREATION_FAILED)

        assertEquals(pendingUrl, request().signUrl)
    }

    @Test
    fun `pending mandate, same person, same name and role - its link is reused, nothing new is written`() {
        val pending = mandate(PENDING_SIGNATURE, qontoMandateId = "q-old")
        every { mandateRepository.findFirstByAssociationIdAndStatusIn(associationId, any()) } returns pending
        every { sync.reRead(pending.id!!, "q-old", "at") } returns
            (qonto("q-old", "pending_signature", "https://pay.qonto.com/mandates/q-old") to transition(pending.id!!, PENDING_SIGNATURE, PENDING_SIGNATURE))

        assertEquals("https://pay.qonto.com/mandates/q-old", request().signUrl)

        verify(exactly = 0) { traceService.recordSignatureRequest(any(), any(), any(), any(), any(), any()) }
        verify(exactly = 0) { sync.cancel(any(), any(), any()) }
        verify(exactly = 0) { sync.create(any(), any(), any()) }
    }

    @Test
    fun `pending mandate of another person - canceled at Qonto, then a new mandate with the new trace`() {
        val pending = mandate(PENDING_SIGNATURE, requestedBy = otherUserId, qontoMandateId = "q-old")
        every { mandateRepository.findFirstByAssociationIdAndStatusIn(associationId, any()) } returns pending
        every { sync.reRead(pending.id!!, "q-old", "at") } returns
            (qonto("q-old", "pending_signature", "https://pay.qonto.com/mandates/q-old") to transition(pending.id!!, PENDING_SIGNATURE, PENDING_SIGNATURE))
        every { sync.cancel(pending.id!!, "q-old", "at") } returns transition(pending.id!!, PENDING_SIGNATURE, CANCELED)

        assertEquals(pendingUrl, request().signUrl)

        verify { sync.cancel(pending.id!!, "q-old", "at") }
        verify { traceService.recordSignatureRequest(userId, "Marie Dupont", "Trésorière", "Poitiers", true, "203.0.113.7") }
    }

    @Test
    fun `pending mandate, same person and role under another name - canceled and replaced`() {
        val pending = mandate(PENDING_SIGNATURE, qontoMandateId = "q-old")
        every { traceService.normaliseSigner(any(), any(), any(), any()) } returns SignerDeclaration("Marie Martin", "Trésorière", "Poitiers")
        every { mandateRepository.findFirstByAssociationIdAndStatusIn(associationId, any()) } returns pending
        every { sync.reRead(pending.id!!, "q-old", "at") } returns
            (qonto("q-old", "pending_signature", "https://pay.qonto.com/mandates/q-old") to transition(pending.id!!, PENDING_SIGNATURE, PENDING_SIGNATURE))
        every { sync.cancel(pending.id!!, "q-old", "at") } returns transition(pending.id!!, PENDING_SIGNATURE, CANCELED)

        assertEquals(pendingUrl, request().signUrl)
        verify { sync.cancel(pending.id!!, "q-old", "at") }
    }

    @Test
    fun `pending mandate, same person, name and role at another place - canceled and replaced`() {
        val pending = mandate(PENDING_SIGNATURE, qontoMandateId = "q-old", signaturePlace = "Paris")
        every { mandateRepository.findFirstByAssociationIdAndStatusIn(associationId, any()) } returns pending
        every { sync.reRead(pending.id!!, "q-old", "at") } returns
            (qonto("q-old", "pending_signature", "https://pay.qonto.com/mandates/q-old") to transition(pending.id!!, PENDING_SIGNATURE, PENDING_SIGNATURE))
        every { sync.cancel(pending.id!!, "q-old", "at") } returns transition(pending.id!!, PENDING_SIGNATURE, CANCELED)

        assertEquals(pendingUrl, request().signUrl)
        verify { sync.cancel(pending.id!!, "q-old", "at") }
        verify { traceService.recordSignatureRequest(userId, "Marie Dupont", "Trésorière", "Poitiers", true, "203.0.113.7") }
    }

    @Test
    fun `pending mandate requested before the place existed - canceled and replaced`() {
        val pending = mandate(PENDING_SIGNATURE, qontoMandateId = "q-old", signaturePlace = null)
        every { mandateRepository.findFirstByAssociationIdAndStatusIn(associationId, any()) } returns pending
        every { sync.reRead(pending.id!!, "q-old", "at") } returns
            (qonto("q-old", "pending_signature", "https://pay.qonto.com/mandates/q-old") to transition(pending.id!!, PENDING_SIGNATURE, PENDING_SIGNATURE))
        every { sync.cancel(pending.id!!, "q-old", "at") } returns transition(pending.id!!, PENDING_SIGNATURE, CANCELED)

        assertEquals(pendingUrl, request().signUrl)
        verify { sync.cancel(pending.id!!, "q-old", "at") }
    }

    @Test
    fun `pending mandate whose re-read fails - 502 and alert, no new trace`() {
        val pending = mandate(PENDING_SIGNATURE, qontoMandateId = "q-old")
        every { mandateRepository.findFirstByAssociationIdAndStatusIn(associationId, any()) } returns pending
        every { sync.reRead(pending.id!!, "q-old", "at") } throws
            QontoUnavailableException("GET /v2/sepa/direct_debit_mandates/{id}", 503)

        assertThrows<DirectDebitMandateUpstreamException> { request() }

        verify { alerts.reportForSubject(TechnicalAlertKind.QONTO_MANDATE_FAILURE, "association $associationId", any()) }
        verify(exactly = 0) { traceService.recordSignatureRequest(any(), any(), any(), any(), any(), any()) }
        verify(exactly = 0) { sync.cancel(any(), any(), any()) }
    }

    @Test
    fun `pending mandate, same person under another role - canceled and replaced`() {
        val pending = mandate(PENDING_SIGNATURE, qontoMandateId = "q-old")
        every { traceService.normaliseSigner(any(), any(), any(), any()) } returns SignerDeclaration("Marie Dupont", "Présidente", "Poitiers")
        every { mandateRepository.findFirstByAssociationIdAndStatusIn(associationId, any()) } returns pending
        every { sync.reRead(pending.id!!, "q-old", "at") } returns
            (qonto("q-old", "pending_signature", "https://pay.qonto.com/mandates/q-old") to transition(pending.id!!, PENDING_SIGNATURE, PENDING_SIGNATURE))
        every { sync.cancel(pending.id!!, "q-old", "at") } returns transition(pending.id!!, PENDING_SIGNATURE, CANCELED)

        assertEquals(pendingUrl, request().signUrl)
        verify { sync.cancel(pending.id!!, "q-old", "at") }
    }

    @Test
    fun `pending mandate the cancellation did not close - 502, no new mandate`() {
        val pending = mandate(PENDING_SIGNATURE, requestedBy = otherUserId, qontoMandateId = "q-old")
        every { mandateRepository.findFirstByAssociationIdAndStatusIn(associationId, any()) } returns pending
        every { sync.reRead(pending.id!!, "q-old", "at") } returns
            (qonto("q-old", "pending_signature", "u") to transition(pending.id!!, PENDING_SIGNATURE, PENDING_SIGNATURE))
        every { sync.cancel(pending.id!!, "q-old", "at") } returns transition(pending.id!!, PENDING_SIGNATURE, PENDING_SIGNATURE)

        assertThrows<DirectDebitMandateUpstreamException> { request() }
        verify(exactly = 0) { traceService.recordSignatureRequest(any(), any(), any(), any(), any(), any()) }
    }

    @Test
    fun `pending mandate Qonto will not cancel - 502 and alert`() {
        val pending = mandate(PENDING_SIGNATURE, requestedBy = otherUserId, qontoMandateId = "q-old")
        every { mandateRepository.findFirstByAssociationIdAndStatusIn(associationId, any()) } returns pending
        every { sync.reRead(pending.id!!, "q-old", "at") } returns
            (qonto("q-old", "pending_signature", "u") to transition(pending.id!!, PENDING_SIGNATURE, PENDING_SIGNATURE))
        every { sync.cancel(pending.id!!, "q-old", "at") } throws DirectDebitMandateNotCancelableException("no")

        assertThrows<DirectDebitMandateUpstreamException> { request() }
        verify { alerts.reportForSubject(TechnicalAlertKind.QONTO_MANDATE_FAILURE, "association $associationId", any()) }
    }

    @Test
    fun `pending mandate re-read as signed - 409 MANDATE_ALREADY_ACTIVE`() {
        val pending = mandate(PENDING_SIGNATURE, qontoMandateId = "q-old")
        every { mandateRepository.findFirstByAssociationIdAndStatusIn(associationId, any()) } returns pending
        every { sync.reRead(pending.id!!, "q-old", "at") } returns
            (qonto("q-old", "approved") to transition(pending.id!!, PENDING_SIGNATURE, APPROVED))

        assertEquals(DirectDebitMandateErrorCode.MANDATE_ALREADY_ACTIVE, conflictCode { request() })
        verify(exactly = 0) { traceService.recordSignatureRequest(any(), any(), any(), any(), any(), any()) }
    }

    @Test
    fun `pending mandate re-read as expired - a new mandate, no cancellation (decision 27)`() {
        val pending = mandate(PENDING_SIGNATURE, qontoMandateId = "q-old")
        every { mandateRepository.findFirstByAssociationIdAndStatusIn(associationId, any()) } returns pending
        every { sync.reRead(pending.id!!, "q-old", "at") } returns
            (qonto("q-old", "expired") to transition(pending.id!!, PENDING_SIGNATURE, EXPIRED))

        assertEquals(pendingUrl, request().signUrl)
        verify(exactly = 0) { sync.cancel(any(), any(), any()) }
    }

    @Test
    fun `pending mandate unknown at Qonto (404) - closed by the re-read, a new mandate is created, no second alert`() {
        val pending = mandate(PENDING_SIGNATURE, qontoMandateId = "q-old")
        every { mandateRepository.findFirstByAssociationIdAndStatusIn(associationId, any()) } returns pending
        every { sync.reRead(pending.id!!, "q-old", "at") } throws DirectDebitMandateVanishedException(true, "gone")

        assertEquals(pendingUrl, request().signUrl)
        verify(exactly = 0) { sync.cancel(any(), any(), any()) }
        verify(exactly = 0) { alerts.reportForSubject(any(), any(), any()) }
    }

    @Test
    fun `pending mandate unknown at Qonto but not closed meanwhile - 502, no new trace`() {
        val pending = mandate(PENDING_SIGNATURE, qontoMandateId = "q-old")
        every { mandateRepository.findFirstByAssociationIdAndStatusIn(associationId, any()) } returns pending
        every { sync.reRead(pending.id!!, "q-old", "at") } throws DirectDebitMandateVanishedException(false, "gone")

        assertThrows<DirectDebitMandateVanishedException> { request() }
        verify(exactly = 0) { traceService.recordSignatureRequest(any(), any(), any(), any(), any(), any()) }
    }

    @Test
    fun `a pending Qonto mandate without a row of ours is taken over instead of creating another`() {
        every { mandateRepository.existsByQontoMandateId("q-known") } returns true
        val orphan = qonto("q-orphan", "pending_signature", "https://pay.qonto.com/mandates/q-orphan")
        every { sync.listForClient(newMandateId, "cl-1", "at") } returns listOf(
            qonto("q-known", "pending_signature", "https://pay.qonto.com/mandates/q-known"),
            orphan,
        )
        every { sync.adopt(newMandateId, orphan) } returns transition(newMandateId, REQUESTED, PENDING_SIGNATURE)

        assertEquals("https://pay.qonto.com/mandates/q-orphan", request().signUrl)

        verify(exactly = 0) { sync.create(any(), any(), any()) }
    }

    @Test
    fun `Qonto fails on the creation - the request is closed, 502 and alert`() {
        every { sync.create(newMandateId, "cl-1", "at") } throws QontoUnavailableException("POST /v2/sepa/direct_debit_mandates", 503)

        assertThrows<DirectDebitMandateUpstreamException> { request() }

        verify { applier.markCreationFailed(newMandateId) }
        verify { alerts.reportForSubject(TechnicalAlertKind.QONTO_MANDATE_FAILURE, "association $associationId", any()) }
    }

    /** Qonto's answer of 2026-12-17 (staging) to a mandate asked for a client deleted there. */
    private fun mandateNotFound() =
        QontoRequestRefusedException("POST /v2/sepa/direct_debit_mandates", 422, "not_found", traceId = "trace-1")

    /** The association's stored client `cl-old` is refused by the mandate creation; `cl-1` is the one created next. */
    private fun givenStoredClientRefused() {
        profile.qontoClientId = "cl-old"
        every { sync.listForClient(newMandateId, "cl-old", "at") } returns emptyList()
        every { sync.create(newMandateId, "cl-old", "at") } throws mandateNotFound()
    }

    private fun givenClientDeleted() {
        givenStoredClientRefused()
        every { gateway.getClient("at", "cl-old") } throws QontoRequestRefusedException("GET /v2/clients/{id}", 404, "client_not_found")
        every { profileRepository.replaceQontoClientId(associationId, "cl-old", "cl-1") } returns 1
    }

    @Test
    fun `client deleted at Qonto - created again, its id replaced, the mandate created, WARN alert with both ids`() {
        givenClientDeleted()
        val draft = slot<QontoClientDraft>()
        val detail = slot<String>()
        every { gateway.createClient("at", capture(draft)) } returns QontoCreatedClient(QontoRawResponse(200, "{}"), "cl-1")
        every {
            alerts.reportForSubject(TechnicalAlertKind.QONTO_CLIENT_RECREATED, "association $associationId", capture(detail))
        } returns Unit

        assertEquals(pendingUrl, request().signUrl)

        assertEquals("Les Restos", draft.captured.name)
        assertEquals("contact@asso.example", draft.captured.email)
        assertEquals("775671356", draft.captured.taxIdentificationNumber)
        assertEquals("client cl-old supprimé chez Qonto, remplacé par cl-1", detail.captured)
        verify(exactly = 1) { profileRepository.replaceQontoClientId(associationId, "cl-old", "cl-1") }
        verify(exactly = 0) { profileRepository.setQontoClientIdIfAbsent(any(), any()) }
        verify(exactly = 0) { applier.markCreationFailed(any()) }
        verify(exactly = 0) { alerts.reportForSubject(TechnicalAlertKind.QONTO_MANDATE_FAILURE, any(), any()) }
    }

    @Test
    fun `not_found but the client still exists - no new client, 502, alert with the code and the trace id`() {
        givenStoredClientRefused()
        every { gateway.getClient("at", "cl-old") } returns QontoClientInfo("cl-old", false)
        val detail = slot<String>()
        every {
            alerts.reportForSubject(TechnicalAlertKind.QONTO_MANDATE_FAILURE, "association $associationId", capture(detail))
        } returns Unit

        assertThrows<DirectDebitMandateUpstreamException> { request() }

        assertEquals(
            "Qonto refused POST /v2/sepa/direct_debit_mandates (HTTP 422, not_found), trace_id trace-1",
            detail.captured,
        )
        verify { applier.markCreationFailed(newMandateId) }
        verify(exactly = 0) { gateway.createClient(any(), any()) }
    }

    @Test
    fun `not_found and the client cannot be re-read - nothing proves its deletion, no new client`() {
        givenStoredClientRefused()
        every { gateway.getClient("at", "cl-old") } throws QontoUnavailableException("GET /v2/clients/{id}", 503)

        assertThrows<DirectDebitMandateUpstreamException> { request() }

        verify { applier.markCreationFailed(newMandateId) }
        verify(exactly = 0) { gateway.createClient(any(), any()) }
    }

    @Test
    fun `another refusal of the mandate - the client is not even re-read`() {
        profile.qontoClientId = "cl-1"
        every { sync.create(newMandateId, "cl-1", "at") } throws
            QontoRequestRefusedException("POST /v2/sepa/direct_debit_mandates", 422, "invalid_client")

        assertThrows<DirectDebitMandateUpstreamException> { request() }

        verify(exactly = 0) { gateway.getClient(any(), any()) }
        verify(exactly = 0) { gateway.createClient(any(), any()) }
    }

    @Test
    fun `client created again but the mandate refused again - one retry only, 502`() {
        givenClientDeleted()
        every { sync.create(newMandateId, "cl-1", "at") } throws mandateNotFound()

        assertThrows<DirectDebitMandateUpstreamException> { request() }

        verify(exactly = 1) { gateway.createClient(any(), any()) }
        verify(exactly = 1) { sync.create(newMandateId, "cl-1", "at") }
        verify { applier.markCreationFailed(newMandateId) }
        verify { alerts.reportForSubject(TechnicalAlertKind.QONTO_MANDATE_FAILURE, "association $associationId", any()) }
    }

    @Test
    fun `deleted client that cannot be created again - 502, the alert gives the real cause, the stored id is kept`() {
        givenClientDeleted()
        every { gateway.createClient("at", any()) } throws
            QontoRequestRefusedException("POST /v2/clients", 422, "invalid", traceId = "trace-2")
        val detail = slot<String>()
        every {
            alerts.reportForSubject(TechnicalAlertKind.QONTO_MANDATE_FAILURE, "association $associationId", capture(detail))
        } returns Unit

        assertThrows<DirectDebitMandateUpstreamException> { request() }

        assertEquals(
            "The association's Qonto client was deleted at Qonto and could not be created again: " +
                "Qonto refused POST /v2/clients (HTTP 422, invalid), trace_id trace-2",
            detail.captured,
        )
        verify { applier.markCreationFailed(newMandateId) }
        verify(exactly = 0) { profileRepository.replaceQontoClientId(any(), any(), any()) }
    }

    @Test
    fun `deleted client replaced meanwhile by another request - the stored id is used`() {
        givenClientDeleted()
        every { profileRepository.replaceQontoClientId(associationId, "cl-old", "cl-1") } returns 0
        val stored = TestFixtures.associationProfile(TestFixtures.associationUser()).also { it.qontoClientId = "cl-stored" }
        every { profileRepository.findById(associationId) } returns Optional.of(stored)
        every { sync.create(newMandateId, "cl-stored", "at") } returns qonto("q-new", "pending_signature", pendingUrl)

        assertEquals(pendingUrl, request().signUrl)

        verify(exactly = 0) { sync.create(newMandateId, "cl-1", any()) }
    }

    @Test
    fun `Qonto fails on the client - the request is closed and no client id is stored`() {
        every { gateway.createClient("at", any()) } throws QontoUnavailableException("POST /v2/clients", 500)

        assertThrows<DirectDebitMandateUpstreamException> { request() }

        verify { applier.markCreationFailed(newMandateId) }
        verify(exactly = 0) { profileRepository.setQontoClientIdIfAbsent(any(), any()) }
    }

    @Test
    fun `Qonto answers a mandate not awaiting its signature - the request is closed, 502`() {
        every { sync.create(newMandateId, "cl-1", "at") } returns qonto("q-new", "pending_signature", null)

        assertThrows<DirectDebitMandateUpstreamException> { request() }
        verify { applier.markCreationFailed(newMandateId) }
    }

    @Test
    fun `the connection breaks between the check and the token - 503 and the request is closed`() {
        every { tokenManager.getValidAccessToken() } throws IllegalStateException("No active Qonto connection")

        assertThrows<QontoNotConfiguredException> { request() }
        verify { applier.markCreationFailed(newMandateId) }
    }

    // ── Resume ("Reprendre la signature", S6.2) ─────────────────────────────────────────────────────────────────

    private fun resume(userId: UUID = this.userId) = service.resumeSignature(userId)

    @Test
    fun `resume - the pending link re-read at Qonto is reopened, for any user of the association, nothing written`() {
        val pending = mandate(PENDING_SIGNATURE, qontoMandateId = "q-old")
        every { mandateRepository.findFirstByAssociationIdAndStatusIn(associationId, any()) } returns pending
        every { sync.reRead(pending.id!!, "q-old", "at") } returns
            (qonto("q-old", "pending_signature", "https://pay.qonto.com/mandates/q-old") to transition(pending.id!!, PENDING_SIGNATURE, PENDING_SIGNATURE))

        assertEquals("https://pay.qonto.com/mandates/q-old", resume(otherUserId).signUrl)

        verify(exactly = 0) { traceService.recordSignatureRequest(any(), any(), any(), any(), any(), any()) }
        verify(exactly = 0) { sync.cancel(any(), any(), any()) }
        verify(exactly = 0) { sync.create(any(), any(), any()) }
        verify(exactly = 0) { onboardingGate.requireBankReady(any()) }
    }

    @Test
    fun `resume - nothing awaiting its signature is 409 SIGNATURE_LINK_EXPIRED, nothing sent to Qonto`() {
        assertEquals(DirectDebitMandateErrorCode.SIGNATURE_LINK_EXPIRED, conflictCode { resume() })

        verify(exactly = 0) { tokenManager.getValidAccessToken() }
    }

    @Test
    fun `resume - expired, declined, canceled or without a link at Qonto is 409 SIGNATURE_LINK_EXPIRED, never a new mandate`() {
        val pending = mandate(PENDING_SIGNATURE, qontoMandateId = "q-old")
        every { mandateRepository.findFirstByAssociationIdAndStatusIn(associationId, any()) } returns pending
        listOf(
            qonto("q-old", "expired") to EXPIRED,
            qonto("q-old", "canceled") to CANCELED,
            qonto("q-old", "pending_signature") to PENDING_SIGNATURE,
        ).forEach { (answer, to) ->
            every { sync.reRead(pending.id!!, "q-old", "at") } returns (answer to transition(pending.id!!, PENDING_SIGNATURE, to))

            assertEquals(DirectDebitMandateErrorCode.SIGNATURE_LINK_EXPIRED, conflictCode { resume() })
        }
        verify(exactly = 0) { sync.cancel(any(), any(), any()) }
        verify(exactly = 0) { sync.create(any(), any(), any()) }
        verify(exactly = 0) { traceService.recordSignatureRequest(any(), any(), any(), any(), any(), any()) }
    }

    @Test
    fun `resume - signed meanwhile is 409 MANDATE_ALREADY_ACTIVE`() {
        val pending = mandate(PENDING_SIGNATURE, qontoMandateId = "q-old")
        every { mandateRepository.findFirstByAssociationIdAndStatusIn(associationId, any()) } returns pending
        every { sync.reRead(pending.id!!, "q-old", "at") } returns
            (qonto("q-old", "approved") to transition(pending.id!!, PENDING_SIGNATURE, APPROVED))

        assertEquals(DirectDebitMandateErrorCode.MANDATE_ALREADY_ACTIVE, conflictCode { resume() })
    }

    @Test
    fun `resume - a request still being created at Qonto is 409 SIGNATURE_ALREADY_IN_PROGRESS, a stale one closed and expired`() {
        val recent = mandate(REQUESTED)
        every { mandateRepository.findFirstByAssociationIdAndStatusIn(associationId, any()) } returns recent
        val cutoff = slot<Instant>()
        every { applier.closeIfStale(recent.id!!, capture(cutoff)) } returns transition(recent.id!!, REQUESTED, REQUESTED)
        assertEquals(DirectDebitMandateErrorCode.SIGNATURE_ALREADY_IN_PROGRESS, conflictCode { resume() })
        assertEquals(now.minus(Duration.ofMinutes(5)), cutoff.captured)

        every { applier.closeIfStale(recent.id!!, any()) } returns transition(recent.id!!, REQUESTED, CREATION_FAILED)
        assertEquals(DirectDebitMandateErrorCode.SIGNATURE_LINK_EXPIRED, conflictCode { resume() })
        verify(exactly = 0) { sync.reRead(any(), any(), any()) }
    }

    @Test
    fun `resume - unknown at Qonto and closed by the re-read is expired, not closed meanwhile is rethrown`() {
        val pending = mandate(PENDING_SIGNATURE, qontoMandateId = "q-old")
        every { mandateRepository.findFirstByAssociationIdAndStatusIn(associationId, any()) } returns pending
        every { sync.reRead(pending.id!!, "q-old", "at") } throws DirectDebitMandateVanishedException(true, "gone")
        assertEquals(DirectDebitMandateErrorCode.SIGNATURE_LINK_EXPIRED, conflictCode { resume() })

        every { sync.reRead(pending.id!!, "q-old", "at") } throws DirectDebitMandateVanishedException(false, "gone")
        assertThrows<DirectDebitMandateVanishedException> { resume() }
    }

    @Test
    fun `resume - Qonto failing is 502 with an alert, Qonto not connected is 503 before any read`() {
        val pending = mandate(PENDING_SIGNATURE, qontoMandateId = "q-old")
        every { mandateRepository.findFirstByAssociationIdAndStatusIn(associationId, any()) } returns pending
        every { sync.reRead(pending.id!!, "q-old", "at") } throws
            QontoUnavailableException("GET /v2/sepa/direct_debit_mandates/{id}", 503)
        assertThrows<DirectDebitMandateUpstreamException> { resume() }
        verify { alerts.reportForSubject(TechnicalAlertKind.QONTO_MANDATE_FAILURE, "association $associationId", any()) }

        every { connectionRepository.findSingle() } returns null
        assertThrows<QontoNotConfiguredException> { resume() }
    }

    @Test
    fun `resume - no association profile is a 404`() {
        val stranger = UUID.randomUUID()
        every { profileRepository.findByUserId(stranger) } returns Optional.empty()

        assertThrows<UserNotFoundException> { resume(stranger) }
    }
}
