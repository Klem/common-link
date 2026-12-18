package org.commonlink.repository

import com.ninjasquad.springmockk.SpykBean
import io.mockk.every
import org.commonlink.controller.QontoMockController
import org.commonlink.dto.DirectDebitMandateTabState
import org.commonlink.entity.DirectDebitMandate
import org.commonlink.entity.DirectDebitMandateEndReason
import org.commonlink.entity.DirectDebitMandateStatus
import org.commonlink.entity.QontoConnection
import org.commonlink.entity.QontoConnectionState
import org.commonlink.exception.DirectDebitMandateConflictException
import org.commonlink.exception.DirectDebitMandateErrorCode
import org.commonlink.exception.DirectDebitMandateNotCancelableException
import org.commonlink.exception.DirectDebitMandateVanishedException
import org.commonlink.service.DirectDebitMandateDocumentService
import org.commonlink.service.DirectDebitMandatePdfService
import org.commonlink.service.DirectDebitMandateQontoSync
import org.commonlink.service.DirectDebitMandateReconciler
import org.commonlink.service.DirectDebitMandateService
import org.commonlink.service.DirectDebitMandateSignatureService
import org.commonlink.service.DirectDebitMandateStandingService
import org.commonlink.service.DirectDebitMandateStateApplier
import org.commonlink.service.DirectDebitMandateWebhookService
import org.commonlink.service.FakeQontoGateway
import org.commonlink.service.QontoClientDraft
import org.commonlink.service.QontoWebhookOutcome
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.context.ApplicationContext
import org.springframework.dao.DataIntegrityViolationException
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.test.context.TestPropertySource
import java.time.Instant
import java.time.temporal.ChronoUnit
import java.util.UUID
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/**
 * SEPA mandate sprint S3 lot B on a real PostgreSQL (real Flyway, `ddl-auto: validate`), in demo mode
 * (`app.qonto.mock=true`: the fake gateway answers, no network): the whole demo journey (creation, demo signature,
 * `accepted` webhook, asynchronous re-read), a signed webhook received twice, an unsigned one refused with nothing kept,
 * a webhook about another mandate ignored, the 404 rule of 04/12 (pending closed, signed kept, 404 body kept as `READ`),
 * a webhook body that is never believed, the cancellation, the reconciler (absent in demo mode: built by hand on the
 * real beans), the two new repository queries executed, and S4: the signed mandate's PDF committed with the approval
 * (V111), its copy e-mail sent once, the active PDF served
 * on real SQL. S6.1 (V112): a signed replacement against `uq_direct_debit_mandates_approved` (the previous mandate
 * `REPLACED` in the same transaction, then canceled at Qonto, never two `APPROVED`), the revocation suspending the
 * collection, and `findReplaced` executed. S6.2: the revoked mandate shown in the tab with its PDF, and the resumed
 * signature (pending link reopened, expired once canceled). Audit B1: a signed mandate canceled at Qonto outside the
 * platform, seen by the reconciler's daily sweep (`findApproved` executed), becomes `CANCELED` with `revoked_at`, and
 * the collection is suspended.
 */
@TestPropertySource(properties = ["app.qonto.mock=true"])
class DirectDebitMandateWebhookPostgresTest : RealPostgresTest() {

    @Autowired private lateinit var userRepository: UserRepository
    @Autowired private lateinit var associationProfileRepository: AssociationProfileRepository
    @Autowired private lateinit var mandateRepository: DirectDebitMandateRepository
    @Autowired private lateinit var connectionRepository: QontoConnectionRepository
    @Autowired private lateinit var fake: FakeQontoGateway
    @Autowired private lateinit var sync: DirectDebitMandateQontoSync
    @Autowired private lateinit var webhookService: DirectDebitMandateWebhookService
    @Autowired private lateinit var mandateService: DirectDebitMandateService
    @Autowired private lateinit var applier: DirectDebitMandateStateApplier
    @Autowired private lateinit var context: ApplicationContext
    @Autowired private lateinit var documentRepository: DirectDebitMandateDocumentRepository
    @Autowired private lateinit var documentService: DirectDebitMandateDocumentService
    @SpykBean private lateinit var pdfService: DirectDebitMandatePdfService
    @Autowired private lateinit var mockController: QontoMockController
    @Autowired private lateinit var jdbc: JdbcTemplate
    @Autowired private lateinit var standingService: DirectDebitMandateStandingService
    @Autowired private lateinit var signatureService: DirectDebitMandateSignatureService

    private val now = Instant.now().truncatedTo(ChronoUnit.MICROS)
    private val secret = "webhook-secret-lot-b"

    /** The reconciler is not a bean in demo mode: built on the real beans to sweep the real rows. */
    private val reconciler by lazy {
        DirectDebitMandateReconciler(mandateRepository, connectionRepository, mandateService, applier)
    }

    @AfterEach
    fun cleanUp() {
        jdbc.update("DELETE FROM qonto_mandate_responses")
        jdbc.update("DELETE FROM direct_debit_mandate_documents")
        jdbc.update("DELETE FROM direct_debit_mandates")
        jdbc.update("DELETE FROM qonto_connections")
        jdbc.update("DELETE FROM association_profiles WHERE identifier = 'S3B-TEST'")
        jdbc.update("DELETE FROM users WHERE email LIKE 's3b-%@example.com'")
    }

    private fun connect(state: QontoConnectionState = QontoConnectionState.ACTIVE) {
        connectionRepository.saveAndFlush(
            QontoConnection(
                accessToken = "access-1",
                accessTokenExpiresAt = now.plusSeconds(3600),
                refreshToken = "refresh-1",
                grantedScopes = "webhook offline_access",
                connectedBy = UUID.randomUUID(),
                connectedAt = now,
                webhookSecret = secret,
                createdAt = now,
                updatedAt = now,
            ).also { it.state = state },
        )
    }

    private fun associationId(): UUID = association().second

    /** A new association: its user's id and its own id. */
    private fun association(): Pair<UUID, UUID> {
        val user = userRepository.save(TestFixtures.associationUser(email = "s3b-${UUID.randomUUID()}@example.com"))
        return user.id!! to associationProfileRepository.save(TestFixtures.associationProfile(user, identifier = "S3B-TEST")).id!!
    }

    private fun row(
        status: DirectDebitMandateStatus,
        qontoMandateId: String? = null,
        requestedAt: Instant = now,
        associationId: UUID = associationId(),
    ): DirectDebitMandate = mandateRepository.saveAndFlush(
        DirectDebitMandate(
            associationId = associationId, status = status, qontoMandateId = qontoMandateId,
            requestedBy = UUID.randomUUID(), requestedByEmail = "someone@example.com", signerName = "Marie Dupont",
            signerRole = "Trésorière", signaturePlace = "Poitiers", authorised = true, requestedAt = requestedAt,
            requestedIp = "203.0.113.7", createdAt = requestedAt, updatedAt = requestedAt,
        ),
    )

    /** A mandate created at the fake gateway, awaiting its signature: our id and Qonto's. */
    private fun pendingDemoMandate(associationId: UUID = associationId()): Pair<UUID, String> {
        val mandateId = row(DirectDebitMandateStatus.REQUESTED, associationId = associationId).id!!
        val clientId = fake.createClient("at", QontoClientDraft("Les Restos", "contact@asso.example", null)).id
        val qontoId = sync.create(mandateId, clientId, "at").id
        assertEquals(DirectDebitMandateStatus.PENDING_SIGNATURE, status(mandateId))
        return mandateId to qontoId
    }

    private fun status(mandateId: UUID) = mandateRepository.findById(mandateId).get().status

    private fun kinds(mandateId: UUID): List<String> = jdbc.queryForList(
        "SELECT kind FROM qonto_mandate_responses WHERE mandate_id = ? ORDER BY received_at, id",
        String::class.java, mandateId,
    )

    private fun count(mandateId: UUID, kind: String) = kinds(mandateId).count { it == kind }

    /** Waits for the asynchronous re-read(s) to be done. */
    private fun awaitUntil(what: String, condition: () -> Boolean) {
        val deadline = System.currentTimeMillis() + 10_000
        while (!condition()) {
            check(System.currentTimeMillis() < deadline) { "timed out waiting for $what" }
            Thread.sleep(50)
        }
    }

    private fun webhookBody(qontoId: String, type: String = DirectDebitMandateWebhookService.MANDATE_TYPE) =
        """{"id":"${UUID.randomUUID()}","type":"$type","created_at":"2026-12-04T10:55:00Z",""" +
            """"data":{"event":"accepted","id":"$qontoId","status":"signed","mandate_signature_date":"2026-12-04T10:55:00Z"}}"""

    private fun signatureOf(body: ByteArray, t: String = "1764845700"): String {
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(secret.toByteArray(), "HmacSHA256"))
        mac.update("$t.".toByteArray())
        return "t=$t,v1=" + mac.doFinal(body).joinToString("") { "%02x".format(it) }
    }

    @Test
    fun `demo journey - signing page, accepted webhook, re-read - the mandate is signed with its IBAN`() {
        connect()
        val (mandateId, qontoId) = pendingDemoMandate()

        val page = mockController.sign(qontoId)

        assertEquals(200, page.statusCode.value())
        awaitUntil("the re-read") { status(mandateId) == DirectDebitMandateStatus.APPROVED }
        val signed = mandateRepository.findById(mandateId).get()
        assertEquals(FakeQontoGateway.DEMO_IBAN, signed.iban)
        assertNotNull(signed.signedAt)
        awaitUntil("the READ answer") { count(mandateId, "READ") == 1 }
        assertEquals(listOf("CREATE", "WEBHOOK", "READ"), kinds(mandateId))
        assertEquals(404, mockController.sign(qontoId).statusCode.value(), "a signed demo mandate cannot be signed again")
    }

    @Test
    fun `the same signed webhook received twice - both kept and re-read, the mandate signed once`() {
        connect()
        val (mandateId, qontoId) = pendingDemoMandate()
        assertTrue(fake.sign(qontoId))
        val body = webhookBody(qontoId).toByteArray()

        assertEquals(QontoWebhookOutcome.MANDATE, webhookService.receive(body, signatureOf(body)))
        // The READ answer is committed before the move it leads to: wait for both.
        awaitUntil("the first re-read") { count(mandateId, "READ") == 1 && status(mandateId) == DirectDebitMandateStatus.APPROVED }
        val signedAt = mandateRepository.findById(mandateId).get().signedAt
        assertEquals(QontoWebhookOutcome.MANDATE, webhookService.receive(body, signatureOf(body)))
        awaitUntil("the second re-read") { count(mandateId, "READ") == 2 }

        assertEquals(2, count(mandateId, "WEBHOOK"))
        val signed = mandateRepository.findById(mandateId).get()
        assertEquals(DirectDebitMandateStatus.APPROVED, signed.status)
        assertEquals(signedAt, signed.signedAt)
        assertNull(signed.revokedAt)
    }

    @Test
    fun `a signed webhook saying signed for a mandate Qonto still shows pending - the body changes nothing`() {
        connect()
        val (mandateId, qontoId) = pendingDemoMandate()
        val body = webhookBody(qontoId).toByteArray()

        assertEquals(QontoWebhookOutcome.MANDATE, webhookService.receive(body, signatureOf(body)))
        awaitUntil("the re-read") { count(mandateId, "READ") == 1 }

        assertEquals(DirectDebitMandateStatus.PENDING_SIGNATURE, status(mandateId))
        assertNull(mandateRepository.findById(mandateId).get().signedAt)
    }

    @Test
    fun `unsigned, badly signed or unconnected - rejected, nothing kept, nothing re-read`() {
        val (mandateId, qontoId) = pendingDemoMandate()
        val body = webhookBody(qontoId).toByteArray()
        assertEquals(QontoWebhookOutcome.REJECTED, webhookService.receive(body, signatureOf(body)), "no connection, no secret")

        connect()
        assertEquals(QontoWebhookOutcome.REJECTED, webhookService.receive(body, null))
        assertEquals(QontoWebhookOutcome.REJECTED, webhookService.receive(body, signatureOf("{}".toByteArray())))

        Thread.sleep(300)
        assertEquals(listOf("CREATE"), kinds(mandateId))
        assertEquals(DirectDebitMandateStatus.PENDING_SIGNATURE, status(mandateId))
    }

    @Test
    fun `a webhook about a mandate we do not know, or of another type - ignored, nothing kept`() {
        connect()
        val (mandateId, qontoId) = pendingDemoMandate()
        val unknown = webhookBody("q-not-ours").toByteArray()
        val otherType = webhookBody(qontoId, type = "v1/transactions").toByteArray()
        val unreadable = "not json".toByteArray()

        assertEquals(QontoWebhookOutcome.IGNORED, webhookService.receive(unknown, signatureOf(unknown)))
        assertEquals(QontoWebhookOutcome.IGNORED, webhookService.receive(otherType, signatureOf(otherType)))
        assertEquals(QontoWebhookOutcome.IGNORED, webhookService.receive(unreadable, signatureOf(unreadable)))

        assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM qonto_mandate_responses WHERE kind = 'WEBHOOK'", Int::class.java))
        assertEquals(listOf("CREATE"), kinds(mandateId))
    }

    @Test
    fun `404 at Qonto - a pending mandate is closed, a signed one kept, the 404 body kept as READ`() {
        connect()
        val pending = row(DirectDebitMandateStatus.PENDING_SIGNATURE, qontoMandateId = "q-gone-1").id!!
        val signed = row(DirectDebitMandateStatus.APPROVED, qontoMandateId = "q-gone-2").id!!

        assertTrue(assertThrows(DirectDebitMandateVanishedException::class.java) { mandateService.reRead(pending) }.closed)
        assertFalse(assertThrows(DirectDebitMandateVanishedException::class.java) { mandateService.reRead(signed) }.closed)

        assertEquals(DirectDebitMandateStatus.UNRECOGNISED, status(pending))
        assertEquals(DirectDebitMandateStatus.APPROVED, status(signed))
        listOf(pending, signed).forEach { id ->
            assertEquals(
                404,
                jdbc.queryForObject("SELECT http_status FROM qonto_mandate_responses WHERE mandate_id = ? AND kind = 'READ'", Int::class.java, id),
            )
        }
    }

    @Test
    fun `cancellation - a pending mandate becomes CANCELED, a second cancellation is refused as not cancelable`() {
        connect()
        val (mandateId, _) = pendingDemoMandate()

        assertEquals(DirectDebitMandateStatus.CANCELED, mandateService.cancel(mandateId, DirectDebitMandateEndReason.REVOKED_BY_ASSOCIATION).to)
        assertThrows(DirectDebitMandateNotCancelableException::class.java) { mandateService.cancel(mandateId, DirectDebitMandateEndReason.REVOKED_BY_ASSOCIATION) }

        assertEquals(DirectDebitMandateStatus.CANCELED, status(mandateId))
        assertEquals(listOf("CREATE", "CANCEL", "READ", "CANCEL"), kinds(mandateId))
        // Never signed: no end reason; the request of the refused second cancellation is withdrawn (F6 bis).
        val end = jdbc.queryForMap("SELECT end_reason, end_reason_requested FROM direct_debit_mandates WHERE id = ?", mandateId)
        assertNull(end["end_reason"])
        assertNull(end["end_reason_requested"])
    }

    @Test
    fun `reconciler - a signature whose webhook was lost is seen, a stale request closed, a recent one kept`() {
        connect()
        val (signedLost, qontoId) = pendingDemoMandate()
        assertTrue(fake.sign(qontoId))
        val stale = row(DirectDebitMandateStatus.REQUESTED, requestedAt = now.minusSeconds(600)).id!!
        val recent = row(DirectDebitMandateStatus.REQUESTED).id!!
        val closed = row(DirectDebitMandateStatus.CANCELED).id!!

        assertEquals(setOf(signedLost, stale, recent), mandateRepository.findInFlight().map { it.id }.toSet())
        assertEquals(signedLost, mandateRepository.findByQontoMandateId(qontoId)?.id)
        assertNull(mandateRepository.findByQontoMandateId("q-not-ours"))

        reconciler.sweep()

        assertEquals(DirectDebitMandateStatus.APPROVED, status(signedLost))
        assertEquals(DirectDebitMandateStatus.CREATION_FAILED, status(stale))
        assertEquals(DirectDebitMandateStatus.REQUESTED, status(recent))
        assertEquals(DirectDebitMandateStatus.CANCELED, status(closed))
    }

    @Test
    fun `reconciler - nothing happens while the Qonto connection is not active`() {
        connect(QontoConnectionState.BROKEN)
        val stale = row(DirectDebitMandateStatus.REQUESTED, requestedAt = now.minusSeconds(600)).id!!

        reconciler.sweep()

        assertEquals(DirectDebitMandateStatus.REQUESTED, status(stale))
    }

    @Test
    fun `reconciler - a signed mandate canceled at Qonto outside the platform becomes CANCELED, collection suspended`() {
        connect()
        val (_, associationId) = association()
        val (mandateId, qontoId) = signedDemoMandate(associationId)
        row(DirectDebitMandateStatus.REPLACED, qontoMandateId = "q-replaced-b1")
        row(DirectDebitMandateStatus.PENDING_SIGNATURE, qontoMandateId = "q-pending-b1")
        assertEquals(listOf(mandateId), mandateRepository.findApproved().map { it.id })
        assertTrue(standingService.standing(associationId).canPublish)

        fake.cancelMandate("at", qontoId)
        reconciler.sweepApproved()

        val canceled = mandateRepository.findById(mandateId).get()
        assertEquals(DirectDebitMandateStatus.CANCELED, canceled.status)
        assertNotNull(canceled.revokedAt)
        assertEquals(DirectDebitMandateEndReason.CANCELED_OUTSIDE, canceled.endReason)
        assertTrue(standingService.standing(associationId).collectSuspended)
        assertFalse(standingService.standing(associationId).canPublish)
        assertTrue(mandateRepository.findApproved().isEmpty())
    }

    @Test
    fun `reconciler - signed mandates are not re-read while the Qonto connection is not active`() {
        connect(QontoConnectionState.BROKEN)
        val (_, associationId) = association()
        val mandateId = row(DirectDebitMandateStatus.APPROVED, qontoMandateId = "q-approved-b1", associationId = associationId).id!!

        reconciler.sweepApproved()

        assertEquals(DirectDebitMandateStatus.APPROVED, status(mandateId))
        assertTrue(kinds(mandateId).isEmpty(), "no call to Qonto")
    }

    @Test
    fun `reconciler - no bean in demo mode, so nothing is scheduled`() {
        assertTrue(context.getBeanNamesForType(DirectDebitMandateReconciler::class.java).isEmpty())
    }

    // ── S4: PDF and copy e-mail of the signed mandate ────────────────────────────────────────────────────────────

    @Test
    fun `signed in demo mode - PDF committed with the approval, copy sent once, active PDF served, one document per mandate`() {
        connect()
        val (mandateId, qontoId) = pendingDemoMandate()

        mockController.sign(qontoId)

        awaitUntil("the re-read") { status(mandateId) == DirectDebitMandateStatus.APPROVED }
        val document = documentRepository.findByMandateId(mandateId)
        assertNotNull(document, "the PDF is committed with the approval")
        assertEquals("%PDF", String(document!!.pdfBytes.copyOfRange(0, 4)))
        assertEquals(0, document.generatedAt.nano % 1_000, "generated_at read back at the microsecond")
        assertTrue(document.generatedAt.isAfter(now.minusSeconds(1)))
        awaitUntil("the copy e-mail") { documentRepository.findByMandateId(mandateId)?.emailedAt != null }
        val emailedAt = documentRepository.findByMandateId(mandateId)!!.emailedAt

        val body = webhookBody(qontoId).toByteArray()
        assertEquals(QontoWebhookOutcome.MANDATE, webhookService.receive(body, signatureOf(body)))
        awaitUntil("the second re-read") { count(mandateId, "READ") == 2 }
        // Leaves time to the asynchronous copy listener, which must not fire again: no move, no event.
        Thread.sleep(300)
        assertEquals(1, jdbc.queryForObject("SELECT count(*) FROM direct_debit_mandate_documents WHERE mandate_id = ?", Int::class.java, mandateId))
        assertEquals(emailedAt, documentRepository.findByMandateId(mandateId)!!.emailedAt, "the copy is sent once")

        val userId = jdbc.queryForObject(
            "SELECT p.user_id FROM association_profiles p JOIN direct_debit_mandates m ON m.association_id = p.id WHERE m.id = ?",
            UUID::class.java, mandateId,
        )!!
        assertArrayEquals(document.pdfBytes, documentService.currentPdf(userId).pdfBytes)

        assertThrows(DataIntegrityViolationException::class.java) {
            jdbc.update(
                "INSERT INTO direct_debit_mandate_documents (id, mandate_id, pdf_bytes, generated_at) VALUES (?, ?, ?, now())",
                UUID.randomUUID(), mandateId, byteArrayOf(1),
            )
        }
    }

    @Test
    fun `a PDF that cannot be produced cancels the approval, the Qonto answer stays, the next re-read applies both`() {
        connect()
        val (mandateId, qontoId) = pendingDemoMandate()
        assertTrue(fake.sign(qontoId))
        every { pdfService.generate(any(), any()) } throws IllegalStateException("PDF failure")

        assertThrows(IllegalStateException::class.java) { mandateService.reRead(mandateId) }

        assertEquals(DirectDebitMandateStatus.PENDING_SIGNATURE, status(mandateId), "the approval is rolled back")
        assertNull(documentRepository.findByMandateId(mandateId))
        assertEquals(1, count(mandateId, "READ"), "the Qonto answer is kept in its own transaction")

        every { pdfService.generate(any(), any()) } answers { callOriginal() }
        assertEquals(DirectDebitMandateStatus.APPROVED, mandateService.reRead(mandateId).to)
        assertNotNull(documentRepository.findByMandateId(mandateId))
    }

    // ── S6.1 ─────────────────────────────────────────────────────────────────────────────────────────────────────

    /** A mandate of [associationId] signed in demo mode: our id and Qonto's. */
    private fun signedDemoMandate(associationId: UUID): Pair<UUID, String> {
        val (mandateId, qontoId) = pendingDemoMandate(associationId)
        assertTrue(fake.sign(qontoId))
        assertEquals(DirectDebitMandateStatus.APPROVED, mandateService.reRead(mandateId).to)
        return mandateId to qontoId
    }

    /** Number of `APPROVED` mandates of [associationId], read with SQL. */
    private fun approvedCount(associationId: UUID) = jdbc.queryForObject(
        "SELECT COUNT(*) FROM direct_debit_mandates WHERE association_id = ? AND status = 'APPROVED'",
        Int::class.java, associationId,
    )

    @Test
    fun `replacement - the signed replacement makes the previous mandate REPLACED, then CANCELED at Qonto, never two APPROVED`() {
        connect()
        val associationId = associationId()
        val (oldId, _) = signedDemoMandate(associationId)
        val (newId, newQontoId) = pendingDemoMandate(associationId)
        assertTrue(fake.sign(newQontoId))

        assertEquals(DirectDebitMandateStatus.APPROVED, mandateService.reRead(newId).to)

        assertEquals(1, approvedCount(associationId))
        assertTrue(status(oldId) in setOf(DirectDebitMandateStatus.REPLACED, DirectDebitMandateStatus.CANCELED))
        assertNotNull(mandateRepository.findById(oldId).get().revokedAt)
        awaitUntil("the cancellation of the replaced mandate") { status(oldId) == DirectDebitMandateStatus.CANCELED }
        assertEquals(1, count(oldId, "CANCEL"))
        assertEquals(DirectDebitMandateEndReason.REPLACED, mandateRepository.findById(oldId).get().endReason)
        assertEquals(DirectDebitMandateStatus.APPROVED, status(newId))
        assertNotNull(documentRepository.findByMandateId(newId), "the replacement has its own PDF")
        assertFalse(standingService.standing(associationId).collectSuspended)
        assertTrue(standingService.standing(associationId).canPublish)
    }

    @Test
    fun `revocation - the signed mandate canceled at Qonto, revoked, collection suspended until a new signature`() {
        connect()
        val (userId, associationId) = association()
        val (mandateId, _) = signedDemoMandate(associationId)

        mandateService.revoke(userId)

        val revoked = mandateRepository.findById(mandateId).get()
        assertEquals(DirectDebitMandateStatus.CANCELED, revoked.status)
        assertNotNull(revoked.revokedAt)
        assertEquals(DirectDebitMandateEndReason.REVOKED_BY_ASSOCIATION, revoked.endReason)
        assertTrue(standingService.standing(associationId).collectSuspended)
        assertFalse(standingService.standing(associationId).canPublish)
        val tab = standingService.stateFor(userId)
        assertEquals(DirectDebitMandateTabState.REVOKED, tab.state)
        assertEquals(revoked.uniqueMandateReference, tab.uniqueMandateReference)
        assertNotNull(tab.revokedOn)
        assertTrue(tab.pdfAvailable)
        assertArrayEquals(documentRepository.findByMandateId(mandateId)!!.pdfBytes, documentService.currentPdf(userId).pdfBytes)

        signedDemoMandate(associationId)
        assertFalse(standingService.standing(associationId).collectSuspended)
    }

    @Test
    fun `resume - the pending link is re-read at Qonto and reopened, then expired once the mandate is canceled`() {
        connect()
        val (userId, associationId) = association()
        val (mandateId, qontoId) = pendingDemoMandate(associationId)

        assertTrue(signatureService.resumeSignature(userId).signUrl.isNotBlank())
        assertEquals(1, count(mandateId, "READ"))
        assertEquals(DirectDebitMandateStatus.PENDING_SIGNATURE, status(mandateId))

        sync.cancel(mandateId, qontoId, "at")
        val expired = assertThrows(DirectDebitMandateConflictException::class.java) { signatureService.resumeSignature(userId) }
        assertEquals(DirectDebitMandateErrorCode.SIGNATURE_LINK_EXPIRED, expired.code)
    }

    @Test
    fun `findReplaced - a REPLACED row is accepted by the V112 CHECK and found by the reconciler's query`() {
        val replaced = row(DirectDebitMandateStatus.REPLACED, qontoMandateId = "q-replaced")
        row(DirectDebitMandateStatus.APPROVED, qontoMandateId = "q-approved")

        assertEquals(listOf(replaced.id), mandateRepository.findReplaced().map { it.id })
    }
}
