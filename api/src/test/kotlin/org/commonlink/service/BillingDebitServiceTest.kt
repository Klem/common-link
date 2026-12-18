package org.commonlink.service

import io.mockk.every
import io.mockk.mockk
import io.mockk.slot
import io.mockk.verify
import org.commonlink.config.BillingProperties
import org.commonlink.entity.BillingDebit
import org.commonlink.entity.BillingInvoice
import org.commonlink.entity.BillingInvoiceSendChannel
import org.commonlink.entity.BillingInvoiceSettlement
import org.commonlink.entity.BillingInvoiceSettlementProblem
import org.commonlink.entity.BillingInvoiceStatus
import org.commonlink.entity.DirectDebitMandate
import org.commonlink.entity.DirectDebitMandateEndReason
import org.commonlink.entity.DirectDebitMandateStatus
import org.commonlink.exception.QontoRequestRefusedException
import org.commonlink.exception.QontoUnavailableException
import org.commonlink.repository.AssociationProfileRepository
import org.commonlink.repository.BillingDebitRepository
import org.commonlink.repository.BillingInvoiceRepository
import org.commonlink.repository.DirectDebitMandateRepository
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.math.BigDecimal
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.YearMonth
import java.time.ZoneOffset
import java.util.Optional
import java.util.UUID

/**
 * [BillingDebitService] (billing sprint F5, plan F5.1 and F5.2), every collaborator mocked: the switch, the creation
 * window (C74), the mandate re-read and the rule « signed before our e-mail » (C76), the Qonto invoice re-read (C77),
 * the draft sent to Qonto, the amount check (C79), refusals and uncertain outcomes, and the resumption of a `REQUESTED`
 * debit (0, 1 or 2 subscriptions found, C78). The SQL and the whole path on a real database are in
 * [org.commonlink.repository.BillingDebitPostgresTest].
 */
class BillingDebitServiceTest {

    private val invoiceRepository = mockk<BillingInvoiceRepository>()
    private val debitRepository = mockk<BillingDebitRepository>()
    private val mandateRepository = mockk<DirectDebitMandateRepository>()
    private val profileRepository = mockk<AssociationProfileRepository>()
    private val mandateService = mockk<DirectDebitMandateService>()
    private val store = mockk<BillingDebitStore>()
    private val follower = mockk<BillingDebitFollower>()
    private val reminders = mockk<BillingDebitReminderService>()
    private val notices = mockk<BillingNoticeService>(relaxed = true)
    private val transfers = mockk<BillingTransferWatcher>(relaxed = true)
    private val contests = mockk<BillingContestService>(relaxed = true)
    private val revocations = mockk<BillingRevocationService>(relaxed = true)
    private val mandateNotices = mockk<DirectDebitMandateNoticeService>(relaxed = true)
    private val newMandates = mockk<BillingNewMandateStore>()
    private val suspensions = mockk<BillingSuspensionService>(relaxed = true)
    private val qontoContext = mockk<BillingQontoContext>(relaxed = true)
    private val gateway = mockk<QontoGateway>()
    private val alerts = mockk<TechnicalAlertService>(relaxed = true)

    /** Monday 11/01/2027, 10:00 in Paris: first creation day of the debit of Friday 15/01/2027. */
    private val now = Instant.parse("2027-01-11T09:00:00Z")
    private val collectionDate = LocalDate.of(2027, 1, 15)
    private val associationId = UUID.randomUUID()
    private val account = QontoBankAccount("ba-1", "FR7616958000010000000000140", "QNTOFRP1XXX", "EUR", "active", main = true, external = false)
    private val pass = BillingQontoContext.Pass("token", account)
    private val ttc = BigDecimal("96.00")

    private fun service(enabled: Boolean = true, at: Instant = now) = BillingDebitService(
        invoiceRepository, debitRepository, mandateRepository, profileRepository, mandateService, store, follower, reminders,
        notices, transfers, contests, revocations, mandateNotices, newMandates, suspensions, qontoContext, gateway, alerts, BillingProperties(debit = BillingProperties.Debit(enabled = enabled)),
    ).also { it.clock = Clock.fixed(at, ZoneOffset.UTC) }

    /** A `SENT` invoice announced as a debit on [collectionDate], whose e-mail left on 01/01/2027 at 02:00 in Paris. */
    private fun invoice() = BillingInvoice(
        id = UUID.randomUUID(), associationId = associationId, periodMonth = YearMonth.of(2026, 12),
        baseAmount = BigDecimal("1000.00"), feeRate = BigDecimal("0.0800"), netAmount = BigDecimal("80.00"),
        vatRate = BigDecimal("0.2000"), vatAmount = BigDecimal("16.00"), totalAmount = ttc,
        status = BillingInvoiceStatus.SENT, qontoInvoiceId = "qi-1", qontoInvoiceNumber = "F-2027-001",
        issueDate = LocalDate.of(2027, 1, 1), dueDate = collectionDate, sentAt = Instant.parse("2027-01-01T01:00:00Z"),
        sentChannel = BillingInvoiceSendChannel.EMAIL, announcedSettlement = BillingInvoiceSettlement.DIRECT_DEBIT,
        announcedSettlementDate = collectionDate, issuedAt = Instant.parse("2027-01-01T00:30:00Z"),
        createdAt = Instant.parse("2027-01-01T00:00:00Z"), updatedAt = Instant.parse("2027-01-01T01:00:00Z"),
    )

    /** The association's approved mandate, signed on [signedAt] (Qonto gives midnight UTC). */
    private fun mandate(signedAt: Instant = Instant.parse("2026-12-20T00:00:00Z"), status: DirectDebitMandateStatus = DirectDebitMandateStatus.APPROVED) =
        DirectDebitMandate(
            id = UUID.randomUUID(), associationId = associationId, status = status, qontoMandateId = "qm-1",
            qontoClientId = "qc-1", uniqueMandateReference = "RUM-1", signedAt = signedAt, iban = "FR7630006000011234567890189",
            requestedBy = UUID.randomUUID(), requestedByEmail = "x@example.org", signerName = "A B", signerRole = "Président",
            authorised = true, requestedAt = signedAt, requestedIp = "127.0.0.1", createdAt = signedAt, updatedAt = signedAt,
        )

    private fun qontoInvoice(status: String, paidAt: String? = null) = QontoInvoice(
        id = "qi-1", number = "F-2027-001", status = status, totalAmount = ttc, vatAmount = BigDecimal("16.00"),
        issueDate = null, dueDate = null, paidAt = paidAt, attachmentId = null, clientId = "qc-1", paymentIban = null,
        paymentBic = null, performanceStart = null, performanceEnd = null,
    )

    private fun subscription(id: String, amount: BigDecimal? = ttc, createdAt: String = "2027-01-11T09:00:00Z") =
        QontoDirectDebitSubscription(id, "qm-1", "ba-1", collectionDate, amount, "F-2027-001", "scheduled", collectionDate, createdAt)

    private fun debit(invoice: BillingInvoice, mandate: DirectDebitMandate) = BillingDebit(
        id = UUID.randomUUID(), invoiceId = invoice.id, mandateId = mandate.id!!, collectionDate = collectionDate, amount = ttc,
        reference = "F-2027-001", requestedAt = now.minusSeconds(3600), claimedAt = now.minusSeconds(3600),
        createdAt = now.minusSeconds(3600), updatedAt = now.minusSeconds(3600),
    )

    /** The mandate is found approved before and after its re-read, and the Qonto invoice is [qontoStatus]. */
    private fun ready(invoice: BillingInvoice, mandate: DirectDebitMandate, qontoStatus: String = "unpaid") {
        every { mandateRepository.findFirstByAssociationIdAndStatusIn(associationId, listOf(DirectDebitMandateStatus.APPROVED)) } returns mandate
        every { mandateService.reRead(mandate.id!!) } returns DirectDebitMandateTransition(mandate.id!!, mandate.status, mandate.status)
        every { gateway.getInvoice("token", "qi-1") } returns qontoInvoice(qontoStatus, if (qontoStatus == "paid") "2027-01-08" else null)
        every { profileRepository.findById(associationId) } returns Optional.empty()
        every { store.failBeforeDebit(invoice.id, any(), any()) } returns true
    }

    @Test
    fun `switch off - nothing read, nothing called`() {
        assertNull(service(enabled = false).runPending())
        verify(exactly = 0) { qontoContext.open() }
        verify(exactly = 0) { invoiceRepository.findToDebit(any()) }
    }

    @Test
    fun `pass order (F6, F6 bis) - reversed invoices marked unpaid, bank revocations canceled, revocations applied, invoices due taken up on a new mandate, mandate e-mails sent, transfers looked for, contested debits canceled, then reminders and notices`() {
        val reversed = invoice().also { it.status = BillingInvoiceStatus.NOTICE_DUE; it.qontoMarkedPaidAt = now }
        val due = invoice()
        val revoked = mandate(status = DirectDebitMandateStatus.CANCELED)
        every { qontoContext.open() } returns pass
        every { invoiceRepository.findToUnmarkPaid() } returns listOf(reversed)
        every { follower.unmarkPaid(reversed, "token") } returns true
        val rejected = debit(invoice(), mandate())
        every { revocations.findRevokedByBank() } returns listOf(rejected)
        every { revocations.cancelRevokedByBank(rejected) } returns true
        every { mandateRepository.findRevokedToApply(DirectDebitMandateEndReason.REVOCATIONS) } returns listOf(revoked)
        every { revocations.apply(revoked, pass) } returns true
        val signed = mandate()
        every { mandateRepository.findApprovedDueToAnnounce() } returns listOf(signed)
        every { newMandates.takeUp(signed.id!!, any()) } returns 2
        every { mandateNotices.sendDue(pass) } returns 1
        every { invoiceRepository.findToCheckAtQonto(now.minus(BillingTransferWatcher.CHECK_INTERVAL)) } returns listOf(due)
        every { transfers.check(due, pass) } returns BillingTransferOutcome.SETTLED
        val contested = invoice().also { it.status = BillingInvoiceStatus.DEBITING; it.contestedAt = now }
        every { invoiceRepository.findContestedDebiting() } returns listOf(contested)
        every { contests.cancelContested(contested, pass) } returns true
        every { reminders.sendDue() } returns 0
        every { invoiceRepository.findToDebit(any()) } returns emptyList()
        every { debitRepository.findRequestedToResume(any()) } returns emptyList()
        every { debitRepository.findToFollow(any(), any(), any()) } returns emptyList()
        every { invoiceRepository.findToMarkPaid() } returns emptyList()

        val report = service().runPending()!!

        assertEquals(1, report.markedUnpaid)
        assertEquals(1, report.bankRevocations)
        assertEquals(1, report.revocations)
        assertEquals(2, report.takenUp)
        assertEquals(1, report.mandateNotices)
        assertEquals(1, report.transfers)
        assertEquals(1, report.contestCancels)
        assertEquals(0, report.failed)
        verify(ordering = io.mockk.Ordering.ORDERED) {
            follower.unmarkPaid(reversed, "token")
            revocations.cancelRevokedByBank(rejected)
            revocations.apply(revoked, pass)
            newMandates.takeUp(signed.id!!, any())
            mandateNotices.sendDue(pass)
            transfers.check(due, pass)
            contests.cancelContested(contested, pass)
            reminders.sendDue()
            notices.sendDue(pass)
            invoiceRepository.findToDebit(any())
            invoiceRepository.findToMarkPaid()
        }
    }

    /** An empty pass: Qonto usable, nothing to do in any Qonto step. */
    private fun emptyPass() {
        every { qontoContext.open() } returns pass
        every { invoiceRepository.findToUnmarkPaid() } returns emptyList()
        every { mandateRepository.findRevokedToApply(any()) } returns emptyList()
        every { mandateRepository.findApprovedDueToAnnounce() } returns emptyList()
        every { invoiceRepository.findToCheckAtQonto(any()) } returns emptyList()
        every { invoiceRepository.findContestedDebiting() } returns emptyList()
        every { reminders.sendDue() } returns 0
        every { invoiceRepository.findToDebit(any()) } returns emptyList()
        every { debitRepository.findRequestedToResume(any()) } returns emptyList()
        every { debitRepository.findToFollow(any(), any(), any()) } returns emptyList()
        every { invoiceRepository.findToMarkPaid() } returns emptyList()
    }

    @Test
    fun `new mandate - offered to the suspension alert once it is taken up, even with nothing to take, never when it was taken up already`() {
        emptyPass()
        val takenUp = mandate()
        val nothingDue = mandate()
        val already = mandate()
        every { mandateRepository.findApprovedDueToAnnounce() } returns listOf(takenUp, nothingDue, already)
        every { newMandates.takeUp(takenUp.id!!, any()) } returns 2
        every { newMandates.takeUp(nothingDue.id!!, any()) } returns 0
        every { newMandates.takeUp(already.id!!, any()) } returns null

        assertEquals(2, service().runPending()!!.takenUp)

        verify(exactly = 1) { suspensions.alertMandateSignedWhileSuspended(takenUp) }
        verify(exactly = 1) { suspensions.alertMandateSignedWhileSuspended(nothingDue) }
        verify(exactly = 0) { suspensions.alertMandateSignedWhileSuspended(already) }
        // The alert comes before the mandate's e-mail and before the automatic lifting of the same pass.
        verify(ordering = io.mockk.Ordering.ORDERED) {
            suspensions.alertMandateSignedWhileSuspended(takenUp)
            mandateNotices.sendDue(pass)
            suspensions.suspendedAssociationIds()
        }
    }

    @Test
    fun `suspensions for non-payment (point 4) - each one in force offered to the automatic lifting after the Qonto steps, counted, a failure alerted and the others go on`() {
        emptyPass()
        val lifted = UUID.randomUUID()
        val stillDue = UUID.randomUUID()
        val broken = UUID.randomUUID()
        every { suspensions.suspendedAssociationIds() } returns listOf(lifted, stillDue, broken)
        every { suspensions.liftIfNothingDue(lifted) } returns true
        every { suspensions.liftIfNothingDue(stillDue) } returns false
        every { suspensions.liftIfNothingDue(broken) } throws IllegalStateException("boom")

        val report = service().runPending()!!

        assertEquals(1, report.suspensionsLifted)
        assertEquals(1, report.failed)
        verify(ordering = io.mockk.Ordering.ORDERED) {
            invoiceRepository.findToMarkPaid()
            suspensions.liftIfNothingDue(lifted)
            suspensions.liftIfNothingDue(stillDue)
            suspensions.liftIfNothingDue(broken)
        }
        verify { alerts.reportForSubject(TechnicalAlertKind.BILLING_DEBIT_STEP_FAILED, any(), any()) }
    }

    @Test
    fun `suspensions for non-payment (point 4) - still offered to the lifting when Qonto refuses the token during the pass`() {
        emptyPass()
        every { invoiceRepository.findToUnmarkPaid() } throws org.commonlink.exception.QontoUnauthorizedException("list invoices", 401)
        val suspended = UUID.randomUUID()
        every { suspensions.suspendedAssociationIds() } returns listOf(suspended)
        every { suspensions.liftIfNothingDue(suspended) } returns true

        assertEquals(1, service().runPending()!!.suspensionsLifted)
    }

    @Test
    fun `suspensions for non-payment (point 4) - not offered when the debits are off`() {
        assertNull(service(enabled = false).runPending())
        verify(exactly = 0) { suspensions.suspendedAssociationIds() }
    }

    @Test
    fun `in the window - debit written before the call, draft sent with our ids, amount equal - SCHEDULED`() {
        val invoice = invoice()
        val mandate = mandate()
        ready(invoice, mandate)
        val debit = debit(invoice, mandate)
        every { store.startDebit(invoice.id, mandate.id!!, collectionDate, ttc, "F-2027-001", now) } returns debit
        val draft = slot<QontoDirectDebitDraft>()
        every { gateway.createDirectDebitSubscription("token", capture(draft)) } returns subscription("sub-1")
        every { store.markScheduled(debit.id, "sub-1", now) } returns true

        assertEquals(BillingDebitOutcome.SCHEDULED, service().create(invoice, pass))

        assertEquals("qc-1", draft.captured.clientId)
        assertEquals("qm-1", draft.captured.mandateId)
        assertEquals("ba-1", draft.captured.bankAccountId)
        assertEquals(collectionDate, draft.captured.collectionDate)
        assertEquals(0, ttc.compareTo(draft.captured.amount))
        assertEquals("F-2027-001", draft.captured.reference)
        assertEquals(false, draft.captured.notifyClient)
        verify(exactly = 1) { store.startDebit(any(), any(), any(), any(), any(), any()) }
    }

    @Test
    fun `after the last creation day - presented again as a RETRY without a debit, alerted with a new presentation, Qonto never called`() {
        val invoice = invoice()
        val late = Instant.parse("2027-01-13T09:00:00Z")
        every { store.retryBeforeDebit(invoice.id, late) } returns true
        every { profileRepository.findById(associationId) } returns Optional.empty()

        // Wednesday 13/01: the last creation day was Tuesday 12/01.
        assertEquals(BillingDebitOutcome.NOT_PRESENTED, service(at = late).create(invoice, pass))

        val subject = slot<String>()
        val detail = slot<String>()
        verify(exactly = 1) { alerts.reportForSubject(TechnicalAlertKind.BILLING_DEBIT_NOT_PRESENTED, capture(subject), capture(detail)) }
        assertTrue(subject.captured.contains("15/01/2027"))
        assertTrue(detail.captured.contains(BillingDebitService.RETRY_NEXT_STEP))
        assertFalse(detail.captured.contains("demander un virement"))
        verify(exactly = 0) { store.failBeforeDebit(any(), any(), any()) }
        verify(exactly = 0) { gateway.createDirectDebitSubscription(any(), any()) }

        // Another instance moved it first: nothing alerted.
        every { store.retryBeforeDebit(invoice.id, late) } returns false
        assertEquals(BillingDebitOutcome.NOT_PRESENTED, service(at = late).create(invoice, pass))
        verify(exactly = 1) { alerts.reportForSubject(any(), any(), any()) }
    }

    @Test
    fun `no approved mandate - NO_MANDATE_IN_FORCE`() {
        val invoice = invoice()
        every { mandateRepository.findFirstByAssociationIdAndStatusIn(associationId, any()) } returns null
        every { store.failBeforeDebit(invoice.id, BillingInvoiceSettlementProblem.NO_MANDATE_IN_FORCE, any()) } returns true
        every { profileRepository.findById(associationId) } returns Optional.empty()

        assertEquals(BillingDebitOutcome.NOT_PRESENTED, service().create(invoice, pass))

        verify(exactly = 1) { store.failBeforeDebit(invoice.id, BillingInvoiceSettlementProblem.NO_MANDATE_IN_FORCE, any()) }
    }

    @Test
    fun `mandate revoked by its re-read at Qonto - NO_MANDATE_IN_FORCE`() {
        val invoice = invoice()
        val mandate = mandate()
        ready(invoice, mandate)
        every { mandateRepository.findFirstByAssociationIdAndStatusIn(associationId, listOf(DirectDebitMandateStatus.APPROVED)) } returnsMany listOf(mandate, null)

        assertEquals(BillingDebitOutcome.NOT_PRESENTED, service().create(invoice, pass))

        verify(exactly = 1) { store.failBeforeDebit(invoice.id, BillingInvoiceSettlementProblem.NO_MANDATE_IN_FORCE, any()) }
    }

    @Test
    fun `mandate signed the day the e-mail left - MANDATE_REPLACED, the day before - debited`() {
        val invoice = invoice()
        val sameDay = mandate(signedAt = Instant.parse("2027-01-01T00:00:00Z"))
        ready(invoice, sameDay)

        assertEquals(BillingDebitOutcome.NOT_PRESENTED, service().create(invoice, pass))
        verify(exactly = 1) { store.failBeforeDebit(invoice.id, BillingInvoiceSettlementProblem.MANDATE_REPLACED, any()) }

        val dayBefore = mandate(signedAt = Instant.parse("2026-12-31T00:00:00Z"))
        assertEquals(true, BillingDebitService.announcedByEmail(dayBefore, invoice.sentAt!!))
        assertEquals(false, BillingDebitService.announcedByEmail(sameDay, invoice.sentAt!!))
    }

    @Test
    fun `invoice taken up on a new mandate (F6 bis) - debited on that mandate even signed the day its e-mail left, MANDATE_REPLACED on another`() {
        val sameDay = mandate(signedAt = Instant.parse("2027-01-01T00:00:00Z"))
        val takenUp = invoice().also { it.announcedMandateId = sameDay.id }
        assertEquals(true, BillingDebitService.announcedFor(sameDay, takenUp))
        assertEquals(false, BillingDebitService.announcedByEmail(sameDay, takenUp.announcedAt()!!))

        val other = mandate(signedAt = Instant.parse("2026-12-01T00:00:00Z"))
        assertEquals(false, BillingDebitService.announcedFor(other, takenUp))
        assertEquals(true, BillingDebitService.announcedFor(other, invoice()))
        ready(takenUp, other)

        assertEquals(BillingDebitOutcome.NOT_PRESENTED, service().create(takenUp, pass))
        verify(exactly = 1) { store.failBeforeDebit(takenUp.id, BillingInvoiceSettlementProblem.MANDATE_REPLACED, any()) }
    }

    @Test
    fun `mandate lapsed at the debit date - NO_MANDATE_IN_FORCE`() {
        val invoice = invoice()
        // Signed on 14/01/2024, never debited: lapsed from 14/01/2027, before the 15th.
        val lapsed = mandate(signedAt = Instant.parse("2024-01-14T00:00:00Z"))
        ready(invoice, lapsed)

        assertEquals(BillingDebitOutcome.NOT_PRESENTED, service().create(invoice, pass))

        verify(exactly = 1) { store.failBeforeDebit(invoice.id, BillingInvoiceSettlementProblem.NO_MANDATE_IN_FORCE, any()) }
    }

    @Test
    fun `Qonto unreachable on the mandate re-read - waits without alert before the last day, alerts on it`() {
        val invoice = invoice()
        val mandate = mandate()
        ready(invoice, mandate)
        every { mandateService.reRead(mandate.id!!) } throws QontoUnavailableException("GET mandate")

        assertEquals(BillingDebitOutcome.WAITING, service().create(invoice, pass))
        verify(exactly = 0) { alerts.reportForSubject(any(), any(), any()) }

        assertEquals(BillingDebitOutcome.WAITING, service(at = Instant.parse("2027-01-12T09:00:00Z")).create(invoice, pass))
        verify(exactly = 1) { alerts.reportForSubject(TechnicalAlertKind.BILLING_DEBIT_WAITING, any(), any()) }
        verify(exactly = 0) { store.failBeforeDebit(any(), any(), any()) }
    }

    @Test
    fun `Qonto invoice already paid - PAID without debit, canceled - QONTO_INVOICE_NOT_PAYABLE`() {
        val invoice = invoice()
        val mandate = mandate()
        ready(invoice, mandate, qontoStatus = "paid")
        every { store.markPaidAtQonto(invoice.id, Instant.parse("2027-01-07T23:00:00Z"), now) } returns true

        assertEquals(BillingDebitOutcome.PAID_AT_QONTO, service().create(invoice, pass))
        verify(exactly = 0) { store.startDebit(any(), any(), any(), any(), any(), any()) }

        every { gateway.getInvoice("token", "qi-1") } returns qontoInvoice("canceled")
        assertEquals(BillingDebitOutcome.NOT_PRESENTED, service().create(invoice, pass))
        verify(exactly = 1) { store.failBeforeDebit(invoice.id, BillingInvoiceSettlementProblem.QONTO_INVOICE_NOT_PAYABLE, any()) }
    }

    @Test
    fun `amount returned by Qonto differs - canceled at Qonto at once, presented again, alerted with a new presentation`() {
        val invoice = invoice()
        val mandate = mandate()
        ready(invoice, mandate)
        val debit = debit(invoice, mandate)
        every { store.startDebit(any(), any(), any(), any(), any(), any()) } returns debit
        every { gateway.createDirectDebitSubscription("token", any()) } returns subscription("sub-1", amount = BigDecimal("9.60"))
        every { gateway.cancelDirectDebitSubscription("token", "sub-1") } returns subscription("sub-1")
        every { store.markCanceled(debit.id, "sub-1", now) } returns true

        assertEquals(BillingDebitOutcome.NOT_PRESENTED, service().create(invoice, pass))

        verify(exactly = 1) { gateway.cancelDirectDebitSubscription("token", "sub-1") }
        verify(exactly = 0) { store.markScheduled(any(), any(), any()) }
        val detail = slot<String>()
        verify(exactly = 1) { alerts.reportForSubject(TechnicalAlertKind.BILLING_DEBIT_NOT_PRESENTED, any(), capture(detail)) }
        assertTrue(detail.captured.contains("annulé aussitôt"))
        assertTrue(detail.captured.contains(BillingDebitService.RETRY_NEXT_STEP))
    }

    @Test
    fun `creation refused - REFUSED, presented again and alerted, unreachable - stays REQUESTED without alert`() {
        val invoice = invoice()
        val mandate = mandate()
        ready(invoice, mandate)
        val debit = debit(invoice, mandate)
        every { store.startDebit(any(), any(), any(), any(), any(), any()) } returns debit
        every { gateway.createDirectDebitSubscription("token", any()) } throws QontoRequestRefusedException("POST", 400, "invalid")
        every { store.markRefused(debit.id, now) } returns true

        assertEquals(BillingDebitOutcome.NOT_PRESENTED, service().create(invoice, pass))
        val detail = slot<String>()
        verify(exactly = 1) { alerts.reportForSubject(TechnicalAlertKind.BILLING_DEBIT_NOT_PRESENTED, any(), capture(detail)) }
        assertTrue(detail.captured.contains(BillingDebitService.RETRY_NEXT_STEP))

        every { gateway.createDirectDebitSubscription("token", any()) } throws QontoUnavailableException("POST")
        assertEquals(BillingDebitOutcome.WAITING, service().create(invoice, pass))
        verify(exactly = 1) { store.markRefused(any(), any()) }
    }

    @Test
    fun `another instance took the invoice - nothing sent`() {
        val invoice = invoice()
        val mandate = mandate()
        ready(invoice, mandate)
        every { store.startDebit(any(), any(), any(), any(), any(), any()) } returns null

        assertEquals(BillingDebitOutcome.SKIPPED, service().create(invoice, pass))

        verify(exactly = 0) { gateway.createDirectDebitSubscription(any(), any()) }
    }

    /** A `REQUESTED` debit whose lease ended, its invoice and mandate readable. */
    private fun resumable(): Triple<BillingInvoice, DirectDebitMandate, BillingDebit> {
        val invoice = invoice().apply { status = BillingInvoiceStatus.DEBITING }
        val mandate = mandate()
        val debit = debit(invoice, mandate)
        every { store.claimRequested(debit.id, any(), any()) } returns true
        every { invoiceRepository.findById(invoice.id) } returns Optional.of(invoice)
        every { mandateRepository.findById(mandate.id!!) } returns Optional.of(mandate)
        every { profileRepository.findById(associationId) } returns Optional.empty()
        return Triple(invoice, mandate, debit)
    }

    @Test
    fun `resumption - one found is adopted, never created again`() {
        val (_, _, debit) = resumable()
        every { gateway.findSubscriptions("token", "F-2027-001", "qm-1", collectionDate) } returns listOf(subscription("sub-1"))
        every { store.markScheduled(debit.id, "sub-1", now) } returns true

        assertEquals(BillingDebitOutcome.SCHEDULED, service().resume(debit, pass))

        verify(exactly = 0) { gateway.createDirectDebitSubscription(any(), any()) }
    }

    @Test
    fun `resumption - none found in the window is created again, after it presented again on this debit and alerted`() {
        val (_, _, debit) = resumable()
        every { gateway.findSubscriptions("token", "F-2027-001", "qm-1", collectionDate) } returns emptyList()
        every { gateway.createDirectDebitSubscription("token", any()) } returns subscription("sub-2")
        every { store.markScheduled(debit.id, "sub-2", now) } returns true

        assertEquals(BillingDebitOutcome.SCHEDULED, service().resume(debit, pass))

        val late = Instant.parse("2027-01-13T09:00:00Z")
        every { store.markRefused(debit.id, late) } returns true
        assertEquals(BillingDebitOutcome.NOT_PRESENTED, service(at = late).resume(debit, pass))
        verify(exactly = 1) { gateway.createDirectDebitSubscription(any(), any()) }
        verify(exactly = 1) { store.markRefused(debit.id, late) }
        val detail = slot<String>()
        verify(exactly = 1) { alerts.reportForSubject(TechnicalAlertKind.BILLING_DEBIT_NOT_PRESENTED, any(), capture(detail)) }
        assertTrue(detail.captured.contains(BillingDebitService.RETRY_NEXT_STEP))
    }

    @Test
    fun `resumption - two found, the oldest adopted, the other canceled at once and alerted`() {
        val (_, _, debit) = resumable()
        every { gateway.findSubscriptions("token", "F-2027-001", "qm-1", collectionDate) } returns listOf(
            subscription("sub-new", createdAt = "2027-01-11T08:59:00Z"),
            subscription("sub-old", createdAt = "2027-01-11T08:50:00Z"),
        )
        every { gateway.cancelDirectDebitSubscription("token", "sub-new") } returns subscription("sub-new")
        every { store.markScheduled(debit.id, "sub-old", now) } returns true

        assertEquals(BillingDebitOutcome.SCHEDULED, service().resume(debit, pass))

        verify(exactly = 1) { gateway.cancelDirectDebitSubscription("token", "sub-new") }
        verify(exactly = 0) { gateway.cancelDirectDebitSubscription("token", "sub-old") }
        verify(exactly = 1) { alerts.reportForSubject(TechnicalAlertKind.BILLING_DEBIT_DUPLICATE_CANCELED, any(), any()) }
    }

    @Test
    fun `resumption - lease of another instance running, nothing searched`() {
        val (_, _, debit) = resumable()
        every { store.claimRequested(debit.id, any(), any()) } returns false

        assertEquals(BillingDebitOutcome.SKIPPED, service().resume(debit, pass))

        verify(exactly = 0) { gateway.findSubscriptions(any(), any(), any(), any()) }
    }
}
