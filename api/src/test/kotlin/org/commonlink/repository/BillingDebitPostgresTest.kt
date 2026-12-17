package org.commonlink.repository

import org.commonlink.util.IbanMask
import com.fasterxml.jackson.databind.ObjectMapper
import io.mockk.every
import io.mockk.mockk
import org.commonlink.config.BillingProperties
import org.commonlink.config.QontoProperties
import org.commonlink.entity.BillingDebitStatus
import org.commonlink.entity.BillingInvoice
import org.commonlink.entity.BillingInvoiceNotice
import org.commonlink.entity.BillingInvoiceNoticeKind
import org.commonlink.entity.BillingInvoiceTransferReason
import org.commonlink.entity.BillingInvoiceSendChannel
import org.commonlink.entity.BillingInvoiceSettlement
import org.commonlink.entity.BillingInvoiceSettlementProblem
import org.commonlink.entity.BillingInvoiceStatus
import org.commonlink.entity.DirectDebitMandate
import org.commonlink.entity.DirectDebitMandateEndReason
import org.commonlink.entity.CampaignStatus
import org.commonlink.entity.DirectDebitMandateNotice
import org.commonlink.entity.DirectDebitMandateNoticeKind
import org.commonlink.entity.DirectDebitMandateStatus
import org.commonlink.repository.DirectDebitMandateNoticeRepository
import org.commonlink.service.BillingRevocationService
import org.commonlink.service.BillingRevocationStore
import org.commonlink.exception.QontoRequestRefusedException
import org.commonlink.exception.QontoUnavailableException
import org.commonlink.service.BillingContestService
import org.commonlink.service.BillingContestStore
import org.commonlink.service.BillingDebitChange
import org.commonlink.exception.BillingContestConflictException
import org.commonlink.exception.BillingContestErrorCode
import org.commonlink.exception.NotFoundException
import org.commonlink.service.BillingDebitFollower
import org.commonlink.service.BillingDebitOutcome
import org.commonlink.service.BillingDebitService
import org.commonlink.service.BillingDebitStore
import org.commonlink.service.BillingNoticeService
import org.commonlink.service.DebitNoticeEmail
import org.commonlink.service.EmailService
import org.commonlink.service.TransferDueEmail
import org.commonlink.service.BillingNoticeStore
import org.commonlink.service.BillingPeriod
import org.commonlink.service.BillingQontoContext
import org.commonlink.service.BillingTransferOutcome
import org.commonlink.service.BillingTransferWatcher
import org.commonlink.service.DirectDebitMandateNoticeService
import org.commonlink.service.DirectDebitMandateRevocationGuard
import org.commonlink.service.DirectDebitMandateNoticeStore
import org.commonlink.service.DirectDebitMandateService
import org.commonlink.service.DirectDebitMandateStandingService
import org.commonlink.service.MandateRevokedEmail
import org.commonlink.service.MandateSignedEmail
import org.commonlink.service.BillingNewMandateStore
import org.commonlink.service.DirectDebitMandateTransition
import org.commonlink.service.FakeQontoGateway
import org.commonlink.service.QontoClientDraft
import org.commonlink.service.QontoDirectDebitDraft
import org.commonlink.service.QontoDirectDebitSubscription
import org.commonlink.service.QontoGateway
import org.commonlink.service.QontoInvoice
import org.commonlink.service.TechnicalAlertKind
import org.commonlink.service.TechnicalAlertService
import org.commonlink.service.accounting.AccountingOperationService
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.dao.DataIntegrityViolationException
import org.springframework.jdbc.core.JdbcTemplate
import java.math.BigDecimal
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.YearMonth
import java.time.ZoneOffset
import java.util.UUID

/**
 * The debits of billing sprint F5 on a real PostgreSQL (V119), in demo mode: a real [FakeQontoGateway] (the Qonto
 * invoice re-read and its marking as paid are stubbed around it), the real [BillingDebitStore] (its transactions and row
 * locks apply), the mandate re-read and the alerts mocked.
 *
 * - A `SENT` invoice is debited once in its window: `DEBITING`, one subscription at Qonto, then `on_hold` → `COLLECTED`
 *   with the mandate's last debit presented, then `completed` → `PAID` and marked paid at Qonto.
 * - A creation whose answer is lost stays `REQUESTED`; after the lease, the search adopts it: **one** subscription.
 * - A failure is classified on Julian's table of 10/12/2026 (F6): `NOTICE_DUE` with its notice for the next
 *   presentation, `TRANSFER_DUE`, or `SETTLEMENT_FAILED` by hand; group and code kept; the mandate's last debit
 *   presented is set (decision 23: even rejected). A notice sent ([BillingNoticeStore]) makes the invoice `SENT` again
 *   on its date, and the next debit is created in that date's window.
 * - The V119 CHECKs and UNIQUEs refuse what they must; the reminders' key and claims hold; the last debit presented is
 *   never moved back.
 *
 * Driven row by row ([BillingDebitService.create], [BillingDebitService.resume], [BillingDebitFollower.follow]), never
 * the whole pass: the container is shared with the other [RealPostgresTest] classes. Rows deleted after each test.
 */
class BillingDebitPostgresTest : RealPostgresTest() {

    @Autowired private lateinit var userRepository: UserRepository
    @Autowired private lateinit var associationProfileRepository: AssociationProfileRepository
    @Autowired private lateinit var invoiceRepository: BillingInvoiceRepository
    @Autowired private lateinit var debitRepository: BillingDebitRepository
    @Autowired private lateinit var reminderRepository: BillingDebitReminderRepository
    @Autowired private lateinit var mandateRepository: DirectDebitMandateRepository
    @Autowired private lateinit var noticeRepository: BillingInvoiceNoticeRepository
    @Autowired private lateinit var store: BillingDebitStore
    @Autowired private lateinit var noticeStore: BillingNoticeStore
    @Autowired private lateinit var contestStore: BillingContestStore
    @Autowired private lateinit var contestRepository: BillingInvoiceContestRepository
    @Autowired private lateinit var revocationStore: BillingRevocationStore
    @Autowired private lateinit var mandateNoticeRepository: DirectDebitMandateNoticeRepository
    @Autowired private lateinit var mandateNoticeStore: DirectDebitMandateNoticeStore
    @Autowired private lateinit var campaignRepository: CampaignRepository
    @Autowired private lateinit var revocationGuard: DirectDebitMandateRevocationGuard
    @Autowired private lateinit var newMandateStore: BillingNewMandateStore
    @Autowired private lateinit var suspensionRepository: BillingSuspensionRepository
    @Autowired private lateinit var suspensionStore: org.commonlink.service.BillingSuspensionStore
    @Autowired private lateinit var suspensionNoticeRepository: BillingSuspensionNoticeRepository
    @Autowired private lateinit var suspensionNoticeStore: org.commonlink.service.BillingSuspensionNoticeStore
    @Autowired private lateinit var transferDueReader: org.commonlink.service.BillingTransferDueReader
    @Autowired private lateinit var standingService: DirectDebitMandateStandingService
    @Autowired private lateinit var jdbc: JdbcTemplate

    /** Monday 11/01/2027, 10:00 in Paris: first creation day of the debit of Friday 15/01/2027. */
    private var now = Instant.parse("2027-01-11T09:00:00Z")
    private val collectionDate = LocalDate.of(2027, 1, 15)
    private val ttc = BigDecimal("96.00")

    private val fake = FakeQontoGateway(
        QontoProperties(mock = true, redirectUri = "https://localhost:8080/api/public/webhooks/qonto"),
        ObjectMapper().findAndRegisterModules(),
    )

    /** Set to lose the answer of the next debit creation (Qonto made it, CommonLink never heard back). */
    private var loseNextCreationAnswer = false

    /** Set to have Qonto refuse the next debit creation (nothing created). */
    private var refuseNextCreation = false

    /** Set to have Qonto create the next debit with this amount instead of the invoice's. */
    private var nextCreationAmount: BigDecimal? = null
    private val markedPaid = mutableListOf<String>()

    /** Status the Qonto invoices are read with (a transfer makes them `paid`, on 11/01/2027). */
    private var qontoInvoiceStatus = "unpaid"

    private val gateway = object : QontoGateway by fake {
        override fun getInvoice(accessToken: String, invoiceId: String) = QontoInvoice(
            invoiceId, "F-2027-001", qontoInvoiceStatus, ttc, BigDecimal("16.00"), null, null,
            if (qontoInvoiceStatus == "paid") "2027-01-11" else null, null, null, null, null, null, null,
        )

        override fun markInvoiceAsPaid(accessToken: String, invoiceId: String, paidAt: LocalDate): QontoInvoice {
            markedPaid += invoiceId
            return getInvoice(accessToken, invoiceId)
        }

        override fun createDirectDebitSubscription(accessToken: String, draft: QontoDirectDebitDraft): QontoDirectDebitSubscription {
            if (refuseNextCreation) {
                refuseNextCreation = false
                throw QontoRequestRefusedException("POST /v2/sepa/direct_debit_subscriptions", 422, "invalid")
            }
            val created = fake.createDirectDebitSubscription(accessToken, draft)
            nextCreationAmount?.let { other ->
                nextCreationAmount = null
                return QontoDirectDebitSubscription(
                    created.id, created.mandateId, created.bankAccountId, created.initialCollectionDate, other,
                    created.reference, created.status, created.nextCollectionDate, created.createdAt,
                )
            }
            if (loseNextCreationAnswer) {
                loseNextCreationAnswer = false
                throw QontoUnavailableException("POST /v2/sepa/direct_debit_subscriptions", 504)
            }
            return created
        }
    }
    private val alerts = mockk<TechnicalAlertService>(relaxed = true)
    private val mandateService = mockk<DirectDebitMandateService>()
    private val pass: BillingQontoContext.Pass get() = BillingQontoContext.Pass("at", fake.findSettlementAccount("at", "")!!)

    private fun clocks(at: Instant) {
        now = at
        fake.clock = Clock.fixed(at, ZoneOffset.UTC)
    }

    private fun follower() = BillingDebitFollower(invoiceRepository, associationProfileRepository, store, gateway, alerts)
        .also { it.clock = Clock.fixed(now, ZoneOffset.UTC) }

    private fun service() = BillingDebitService(
        invoiceRepository, debitRepository, mandateRepository, associationProfileRepository, mandateService, store, follower(),
        mockk(relaxed = true), mockk(relaxed = true), mockk(relaxed = true), mockk(relaxed = true), mockk(relaxed = true),
        mockk(relaxed = true), mockk(relaxed = true), mockk(relaxed = true), mockk(relaxed = true), gateway, alerts,
        BillingProperties(debit = BillingProperties.Debit(enabled = true)),
    ).also { it.clock = Clock.fixed(now, ZoneOffset.UTC) }

    @AfterEach
    fun cleanUp() {
        jdbc.update("DELETE FROM billing_suspension_notices")
        jdbc.update("DELETE FROM billing_suspensions")
        jdbc.update("DELETE FROM direct_debit_mandate_notices")
        jdbc.update("DELETE FROM billing_debit_reminders")
        jdbc.update("DELETE FROM billing_invoice_notices")
        jdbc.update("DELETE FROM billing_debits")
        jdbc.update("DELETE FROM billing_invoice_contests")
        jdbc.update("DELETE FROM billing_invoices")
        jdbc.update("DELETE FROM direct_debit_mandates WHERE association_id IN (SELECT id FROM association_profiles WHERE identifier = 'F5PG-TEST')")
        jdbc.update("DELETE FROM campaigns WHERE association_id IN (SELECT id FROM association_profiles WHERE identifier = 'F5PG-TEST')")
        jdbc.update("DELETE FROM association_profiles WHERE identifier = 'F5PG-TEST'")
        jdbc.update("DELETE FROM users WHERE email LIKE 'f5pg-%@example.com'")
    }

    /** An association with an approved mandate, signed on 20/12/2026, known to the demo Qonto; its `SENT` invoice. */
    private fun sentInvoice(month: YearMonth = YearMonth.of(2026, 12)): Pair<BillingInvoice, DirectDebitMandate> {
        clocks(now)
        val user = userRepository.save(TestFixtures.associationUser(email = "f5pg-${UUID.randomUUID()}@example.com"))
        val profile = associationProfileRepository.save(TestFixtures.associationProfile(user, identifier = "F5PG-TEST"))
        val client = fake.createClient("at", QontoClientDraft(profile.name, "contact@asso.example", null))
        val qontoMandate = fake.createMandate("at", client.id).mandate
        fake.sign(qontoMandate.id)
        val signedAt = Instant.parse("2026-12-20T00:00:00Z")
        val mandate = mandateRepository.save(
            DirectDebitMandate(
                associationId = profile.id!!, status = DirectDebitMandateStatus.APPROVED, qontoMandateId = qontoMandate.id,
                qontoClientId = client.id, uniqueMandateReference = qontoMandate.uniqueMandateReference, signedAt = signedAt,
                requestedBy = user.id!!, requestedByEmail = user.email, signerName = "A B", signerRole = "Président",
                authorised = true, requestedAt = signedAt, requestedIp = "127.0.0.1", createdAt = signedAt, updatedAt = signedAt,
            ),
        )
        every { mandateService.reRead(mandate.id!!) } returns
            DirectDebitMandateTransition(mandate.id!!, DirectDebitMandateStatus.APPROVED, DirectDebitMandateStatus.APPROVED)
        val sentAt = Instant.parse("2027-01-01T01:00:00Z")
        val invoice = invoiceRepository.save(
            BillingInvoice(
                id = UUID.randomUUID(), associationId = profile.id!!, periodMonth = month,
                baseAmount = BigDecimal("1000.00"), feeRate = BigDecimal("0.0800"), netAmount = BigDecimal("80.00"),
                vatRate = BigDecimal("0.2000"), vatAmount = BigDecimal("16.00"), totalAmount = ttc,
                status = BillingInvoiceStatus.SENT, qontoInvoiceId = "qi-${UUID.randomUUID()}", qontoInvoiceNumber = "F-$month",
                issueDate = LocalDate.of(2027, 1, 1), dueDate = collectionDate, sentAt = sentAt,
                sentChannel = BillingInvoiceSendChannel.EMAIL, announcedSettlement = BillingInvoiceSettlement.DIRECT_DEBIT,
                announcedSettlementDate = collectionDate, issuedAt = sentAt, createdAt = sentAt, updatedAt = sentAt,
            ),
        )
        return invoice to mandate
    }

    private fun subscriptionsAtQonto(): List<QontoDirectDebitSubscription> =
        fake.listDirectDebitSubscriptions("at", QontoDirectDebitSubscription.LISTABLE_STATUSES, 1).subscriptions

    @Test
    fun `debited once in its window, collected then settled - PAID, marked paid at Qonto, last debit presented set`() {
        val (invoice, mandate) = sentInvoice()

        assertEquals(BillingDebitOutcome.SCHEDULED, service().create(invoice, pass))

        val debit = debitRepository.findByInvoiceIdOrderByCreatedAtAsc(invoice.id).single()
        assertEquals(BillingDebitStatus.SCHEDULED, debit.status)
        assertEquals(BillingInvoiceStatus.DEBITING, invoiceRepository.findById(invoice.id).get().status)
        assertEquals(1, subscriptionsAtQonto().size)
        assertEquals(0, ttc.compareTo(subscriptionsAtQonto().single().amount))
        // A second creation pass finds the invoice DEBITING: nothing more at Qonto.
        assertEquals(BillingDebitOutcome.SKIPPED, service().create(invoiceRepository.findById(invoice.id).get(), pass))
        assertEquals(1, subscriptionsAtQonto().size)

        val collectionId = fake.listDirectDebitCollections("at", debit.qontoSubscriptionId!!, 1).collections.single().id
        fake.settleCollection(collectionId, "on_hold")
        assertEquals(BillingDebitChange.COLLECTED, follower().follow(debitRepository.findById(debit.id).get(), "at"))
        assertEquals(Instant.parse("2027-01-14T23:00:00Z"), mandateRepository.findById(mandate.id!!).get().lastDebitPresentedAt)

        fake.settleCollection(collectionId, "completed")
        assertEquals(BillingDebitChange.SETTLED, follower().follow(debitRepository.findById(debit.id).get(), "at"))
        // A repeated re-read changes nothing.
        assertEquals(BillingDebitChange.NONE, follower().follow(debitRepository.findById(debit.id).get(), "at"))

        val paid = invoiceRepository.findById(invoice.id).get()
        assertEquals(BillingInvoiceStatus.PAID, paid.status)
        assertNotNull(paid.paidAt)
        assertNotNull(paid.qontoMarkedPaidAt)
        assertEquals(listOf(invoice.qontoInvoiceId), markedPaid)
        val settled = debitRepository.findById(debit.id).get()
        assertEquals(BillingDebitStatus.SETTLED, settled.status)
        assertEquals(collectionId, settled.qontoCollectionId)
        assertEquals("completed", settled.qontoStatus)
    }

    @Test
    fun `answer lost - stays REQUESTED, after the lease the search adopts it - one subscription at Qonto`() {
        val (invoice, _) = sentInvoice()
        loseNextCreationAnswer = true

        assertEquals(BillingDebitOutcome.WAITING, service().create(invoice, pass))
        val requested = debitRepository.findByInvoiceIdOrderByCreatedAtAsc(invoice.id).single()
        assertEquals(BillingDebitStatus.REQUESTED, requested.status)
        assertNull(requested.qontoSubscriptionId)
        // Within the lease: not taken back.
        assertEquals(0, debitRepository.findRequestedToResume(now.minus(BillingDebitService.LEASE)).size)

        clocks(now.plusSeconds(11 * 60))
        val stale = debitRepository.findRequestedToResume(now.minus(BillingDebitService.LEASE)).single()
        assertEquals(BillingDebitOutcome.SCHEDULED, service().resume(stale, pass))

        assertEquals(1, subscriptionsAtQonto().size)
        assertEquals(subscriptionsAtQonto().single().id, debitRepository.findById(requested.id).get().qontoSubscriptionId)
    }

    /** Creates [invoice]'s debit, then has Qonto end its collection with [status], [group], [code] and re-reads it. */
    private fun debitEndingWith(invoice: BillingInvoice, status: String, group: String? = null, code: String? = null): BillingDebitChange {
        service().create(invoiceRepository.findById(invoice.id).get(), pass)
        val debit = debitRepository.findByInvoiceIdOrderByCreatedAtAsc(invoice.id).last()
        val collectionId = fake.listDirectDebitCollections("at", debit.qontoSubscriptionId!!, 1).collections.single().id
        if (status == "refunded" || status == "returned") {
            fake.settleCollection(collectionId, "completed")
            follower().follow(debitRepository.findById(debit.id).get(), "at")
        }
        fake.settleCollection(collectionId, status, group, code)
        return follower().follow(debitRepository.findById(debit.id).get(), "at")
    }

    private fun notices(invoice: BillingInvoice) = noticeRepository.findByInvoiceIdOrderByCreatedAtAsc(invoice.id)

    @Test
    fun `rejected for insufficient funds - NOTICE_DUE for presentation 2, REFUSED notice queued, reason kept, alerted`() {
        val (invoice, mandate) = sentInvoice()

        assertEquals(BillingDebitChange.FAILED, debitEndingWith(invoice, "rejected", "insufficient_funds", "AM04"))

        val failed = invoiceRepository.findById(invoice.id).get()
        assertEquals(BillingInvoiceStatus.NOTICE_DUE, failed.status)
        assertEquals(2.toShort(), failed.presentation)
        assertNull(failed.settlementProblem)
        val row = debitRepository.findByInvoiceIdOrderByCreatedAtAsc(invoice.id).single()
        assertEquals(BillingDebitStatus.FAILED, row.status)
        assertEquals("insufficient_funds", row.statusReasonGroup)
        assertEquals("AM04", row.statusReasonCode)
        val notice = notices(invoice).single()
        assertEquals(BillingInvoiceNoticeKind.REFUSED, notice.kind)
        assertEquals(row.id, notice.debitId)
        assertEquals(2.toShort(), notice.presentation)
        assertNull(notice.collectionDate)
        assertNotNull(mandateRepository.findById(mandate.id!!).get().lastDebitPresentedAt)
        // Not SENT: no new debit before the notice leaves.
        assertEquals(BillingDebitOutcome.SKIPPED, service().create(failed, pass))
        assertEquals(1, debitRepository.findByInvoiceIdOrderByCreatedAtAsc(invoice.id).size)
        io.mockk.verify(exactly = 1) { alerts.reportForSubject(TechnicalAlertKind.BILLING_DEBIT_FAILED, any(), any()) }
    }

    @Test
    fun `rejected for a revoked mandate - TRANSFER_DUE, never presented again, no notice`() {
        val (invoice, _) = sentInvoice()

        debitEndingWith(invoice, "rejected", "no_mandate", "MD01")

        val failed = invoiceRepository.findById(invoice.id).get()
        assertEquals(BillingInvoiceStatus.TRANSFER_DUE, failed.status)
        assertEquals(BillingInvoiceTransferReason.MANDATE_REVOKED, failed.transferReason)
        assertEquals(emptyList<BillingInvoiceNotice>(), notices(invoice))
    }

    @Test
    fun `rejected on our side - NOTICE_DUE with a RETRY notice on that debit, presentation not counted, never a transfer`() {
        val (invoice, _) = sentInvoice()

        assertEquals(BillingDebitChange.FAILED, debitEndingWith(invoice, "rejected", "configuration_error"))

        val failed = invoiceRepository.findById(invoice.id).get()
        assertEquals(BillingInvoiceStatus.NOTICE_DUE, failed.status)
        assertNull(failed.settlementProblem)
        assertNull(failed.transferReason)
        assertEquals(1.toShort(), failed.presentation)
        val row = debitRepository.findByInvoiceIdOrderByCreatedAtAsc(invoice.id).single()
        assertEquals(BillingDebitStatus.FAILED, row.status)
        val notice = notices(invoice).single()
        assertEquals(BillingInvoiceNoticeKind.RETRY, notice.kind)
        assertEquals(row.id, notice.debitId)
        assertEquals(1.toShort(), notice.presentation)
        val detail = io.mockk.slot<String>()
        io.mockk.verify(exactly = 1) { alerts.reportForSubject(TechnicalAlertKind.BILLING_DEBIT_FAILED, any(), capture(detail)) }
        assertTrue(detail.captured.contains(BillingDebitService.RETRY_NEXT_STEP))
        assertFalse(detail.captured.contains("demander un virement"))
    }

    @Test
    fun `declined by Qonto on the postponed presentation - RETRY for presentation 3, on the next 15th, never a transfer`() {
        val (invoice, _) = sentInvoice()
        jdbc.update("UPDATE billing_invoices SET presentation = 3, notice_sent_at = sent_at WHERE id = ?", invoice.id)

        assertEquals(BillingDebitChange.FAILED, debitEndingWith(invoice, "declined"))

        val failed = invoiceRepository.findById(invoice.id).get()
        assertEquals(BillingInvoiceStatus.NOTICE_DUE, failed.status)
        assertEquals(3.toShort(), failed.presentation)
        assertNull(failed.transferReason)
        val notice = notices(invoice).single()
        assertEquals(BillingInvoiceNoticeKind.RETRY, notice.kind)
        assertEquals(3.toShort(), notice.presentation)
        val detail = io.mockk.slot<String>()
        io.mockk.verify(exactly = 1) { alerts.reportForSubject(TechnicalAlertKind.BILLING_DEBIT_FAILED, any(), capture(detail)) }
        assertTrue(detail.captured.contains(BillingDebitService.RETRY_NEXT_STEP))
        assertFalse(detail.captured.contains("report au prélèvement du 15"))

        // Monday 18/01: the RETRY e-mail announces the first 15th at least 10 days later, Monday 15/02 (Klem, 16/12/2026).
        val emails = mockk<EmailService>(relaxed = true)
        val sent = mutableListOf<DebitNoticeEmail>()
        every { emails.sendDebitNotice(capture(sent)) } returns Unit
        clocks(parisMorning(LocalDate.of(2027, 1, 18)))
        assertEquals(1, noticeService(emails).sendDue(pass))
        assertEquals(BillingInvoiceNoticeKind.RETRY, sent.single().kind)
        assertEquals(LocalDate.of(2027, 2, 15), sent.single().collectionDate)
        assertNull(sent.single().transferDeadline)
        invoiceRepository.findById(invoice.id).get().let {
            assertEquals(BillingInvoiceStatus.SENT, it.status)
            assertEquals(LocalDate.of(2027, 2, 15), it.announcedSettlementDate)
            assertEquals(3.toShort(), it.presentation)
        }
    }

    @Test
    fun `not created in time - RETRY without a debit, e-mail sent, then refused by the bank - counted from the unchanged presentation`() {
        val (invoice, _) = sentInvoice()
        val emails = mockk<EmailService>(relaxed = true)
        val sent = mutableListOf<DebitNoticeEmail>()
        every { emails.sendDebitNotice(capture(sent)) } returns Unit

        // Wednesday 13/01: the last creation day of Friday 15/01 was Tuesday 12/01.
        clocks(parisMorning(LocalDate.of(2027, 1, 13)))
        assertEquals(BillingDebitOutcome.NOT_PRESENTED, service().create(invoiceRepository.findById(invoice.id).get(), pass))

        invoiceRepository.findById(invoice.id).get().let {
            assertEquals(BillingInvoiceStatus.NOTICE_DUE, it.status)
            assertNull(it.settlementProblem)
            assertEquals(1.toShort(), it.presentation)
        }
        assertEquals(emptyList<UUID>(), debitRepository.findByInvoiceIdOrderByCreatedAtAsc(invoice.id).map { it.id })
        val retry = notices(invoice).single()
        assertEquals(BillingInvoiceNoticeKind.RETRY, retry.kind)
        assertNull(retry.debitId)
        assertEquals(1.toShort(), retry.presentation)
        // A second pass finds it no longer SENT: nothing more, one alert.
        assertEquals(BillingDebitOutcome.NOT_PRESENTED, service().create(invoiceRepository.findById(invoice.id).get(), pass))
        assertEquals(1, notices(invoice).size)
        io.mockk.verify(exactly = 1) { alerts.reportForSubject(TechnicalAlertKind.BILLING_DEBIT_NOT_PRESENTED, any(), any()) }

        // Thursday 14/01: the RETRY e-mail, new presentation on the first 15th at least 10 days later (15/02).
        clocks(parisMorning(LocalDate.of(2027, 1, 14)))
        assertEquals(1, noticeService(emails).sendDue(pass))
        val date = BillingPeriod.postponementDateOf(LocalDate.of(2027, 1, 14))
        assertEquals(LocalDate.of(2027, 2, 15), date)
        assertEquals(BillingInvoiceNoticeKind.RETRY, sent.single().kind)
        assertEquals(date, sent.single().collectionDate)
        invoiceRepository.findById(invoice.id).get().let {
            assertEquals(BillingInvoiceStatus.SENT, it.status)
            assertEquals(date, it.announcedSettlementDate)
            assertEquals(1.toShort(), it.presentation)
        }

        // Its window opens: created, then refused by the bank -> presentation 2 with e-mail 3, as after a 1st presentation.
        clocks(parisMorning(BillingPeriod.debitCreationDayOf(date)))
        debitAndEnd(invoice, "rejected", "insufficient_funds", "AM04")
        val refused = invoiceRepository.findById(invoice.id).get()
        assertEquals(BillingInvoiceStatus.NOTICE_DUE, refused.status)
        assertEquals(2.toShort(), refused.presentation)
        assertEquals(listOf(BillingInvoiceNoticeKind.RETRY, BillingInvoiceNoticeKind.REFUSED), notices(invoice).map { it.kind })
        assertEquals(2.toShort(), notices(invoice).last().presentation)
    }

    @Test
    fun `creation refused by Qonto, then created with another amount - each a RETRY on its own debit, never by hand`() {
        val (invoice, _) = sentInvoice()

        refuseNextCreation = true
        assertEquals(BillingDebitOutcome.NOT_PRESENTED, service().create(invoice, pass))

        val refused = debitRepository.findByInvoiceIdOrderByCreatedAtAsc(invoice.id).single()
        assertEquals(BillingDebitStatus.REFUSED, refused.status)
        invoiceRepository.findById(invoice.id).get().let {
            assertEquals(BillingInvoiceStatus.NOTICE_DUE, it.status)
            assertNull(it.settlementProblem)
            assertEquals(1.toShort(), it.presentation)
        }
        val first = notices(invoice).single()
        assertEquals(BillingInvoiceNoticeKind.RETRY, first.kind)
        assertEquals(refused.id, first.debitId)

        // The notice left (store path): SENT again on its date, then created at Qonto with another amount.
        val date = BillingPeriod.representationDateOf(LocalDate.of(2027, 1, 11))
        assertTrue(noticeStore.claim(first.id, now, now.minus(BillingNoticeService.LEASE)))
        assertTrue(noticeStore.markSent(first.id, date, now))
        clocks(parisMorning(BillingPeriod.debitCreationDayOf(date)))
        nextCreationAmount = BigDecimal("9.60")
        assertEquals(BillingDebitOutcome.NOT_PRESENTED, service().create(invoiceRepository.findById(invoice.id).get(), pass))

        val canceled = debitRepository.findByInvoiceIdOrderByCreatedAtAsc(invoice.id).last()
        assertEquals(BillingDebitStatus.CANCELED, canceled.status)
        assertEquals("canceled", fake.getDirectDebitSubscription("at", canceled.qontoSubscriptionId!!).status)
        invoiceRepository.findById(invoice.id).get().let {
            assertEquals(BillingInvoiceStatus.NOTICE_DUE, it.status)
            assertNull(it.settlementProblem)
            assertEquals(1.toShort(), it.presentation)
        }
        assertEquals(listOf(BillingInvoiceNoticeKind.RETRY, BillingInvoiceNoticeKind.RETRY), notices(invoice).map { it.kind })
        assertEquals(listOf(refused.id, canceled.id), notices(invoice).map { it.debitId })
        io.mockk.verify(exactly = 2) { alerts.reportForSubject(TechnicalAlertKind.BILLING_DEBIT_NOT_PRESENTED, any(), any()) }
    }

    @Test
    fun `refunded after being paid and marked at Qonto - NOTICE_DUE with a REFUNDED notice, marked unpaid at Qonto`() {
        val (invoice, _) = sentInvoice()

        assertEquals(BillingDebitChange.REVERSED, debitEndingWith(invoice, "refunded", "refund", "MD06"))

        val refunded = invoiceRepository.findById(invoice.id).get()
        assertEquals(BillingInvoiceStatus.NOTICE_DUE, refunded.status)
        assertNull(refunded.paidAt)
        assertNull(refunded.qontoMarkedPaidAt)
        assertEquals(BillingInvoiceNoticeKind.REFUNDED, notices(invoice).single().kind)
    }

    @Test
    fun `refunded as unauthorized - SETTLEMENT_FAILED DEBIT_REVERSED, no notice`() {
        val (invoice, _) = sentInvoice()

        debitEndingWith(invoice, "refunded", "no_mandate", "MD01")

        val refunded = invoiceRepository.findById(invoice.id).get()
        assertEquals(BillingInvoiceStatus.SETTLEMENT_FAILED, refunded.status)
        assertEquals(BillingInvoiceSettlementProblem.DEBIT_REVERSED, refunded.settlementProblem)
        assertEquals(emptyList<BillingInvoiceNotice>(), notices(invoice))
    }

    @Test
    fun `refunded once the mandate ended - TRANSFER_DUE REFUND_WITHOUT_MANDATE without any notice (e-mail 6 B removed)`() {
        val (invoice, mandate) = sentInvoice()
        service().create(invoice, pass)
        val debit = debitRepository.findByInvoiceIdOrderByCreatedAtAsc(invoice.id).single()
        val collectionId = fake.listDirectDebitCollections("at", debit.qontoSubscriptionId!!, 1).collections.single().id
        fake.settleCollection(collectionId, "completed")
        follower().follow(debitRepository.findById(debit.id).get(), "at")
        jdbc.update("UPDATE direct_debit_mandates SET status = 'CANCELED' WHERE id = ?", mandate.id)
        fake.settleCollection(collectionId, "refunded", "refund", "MD06")

        follower().follow(debitRepository.findById(debit.id).get(), "at")

        val refunded = invoiceRepository.findById(invoice.id).get()
        assertEquals(BillingInvoiceStatus.TRANSFER_DUE, refunded.status)
        assertEquals(BillingInvoiceTransferReason.REFUND_WITHOUT_MANDATE, refunded.transferReason)
        assertEquals(emptyList<BillingInvoiceNotice>(), notices(invoice))
    }

    @Test
    fun `presentation 2 refused - POSTPONED notice for presentation 3, presentation 3 refused - TRANSFER_DUE, article 31`() {
        val (invoice, _) = sentInvoice()
        jdbc.update("UPDATE billing_invoices SET presentation = 2, notice_sent_at = sent_at WHERE id = ?", invoice.id)

        debitEndingWith(invoice, "rejected", "insufficient_funds", "AM04")
        assertEquals(BillingInvoiceNoticeKind.POSTPONED, notices(invoice).single().kind)
        assertEquals(3.toShort(), invoiceRepository.findById(invoice.id).get().presentation)

        // The notice left (simulated): SENT again for presentation 3 on a later date.
        val postponed = collectionDate.plusDays(31)
        jdbc.update("UPDATE billing_invoice_notices SET collection_date = ?, sent_at = now() WHERE invoice_id = ?", postponed, invoice.id)
        jdbc.update("UPDATE billing_invoices SET status = 'SENT', announced_settlement_date = ? WHERE id = ?", postponed, invoice.id)
        clocks(Instant.parse("2027-02-10T09:00:00Z"))

        debitEndingWith(invoice, "rejected", "insufficient_funds", "AM04")

        val last = invoiceRepository.findById(invoice.id).get()
        assertEquals(BillingInvoiceStatus.TRANSFER_DUE, last.status)
        assertEquals(BillingInvoiceTransferReason.POSTPONEMENT_FAILED, last.transferReason)
        assertEquals(listOf(BillingInvoiceNoticeKind.POSTPONED, BillingInvoiceNoticeKind.TRANSFER), notices(invoice).map { it.kind })
        io.mockk.verify(exactly = 1) { alerts.reportForSubject(TechnicalAlertKind.BILLING_INVOICE_TRANSFER_DUE, any(), any()) }
    }

    @Test
    fun `our own cancellation for a transfer - PAID, debit CANCELED and no longer followed`() {
        val (invoice, _) = sentInvoice()
        service().create(invoice, pass)
        val debit = debitRepository.findByInvoiceIdOrderByCreatedAtAsc(invoice.id).single()
        val paidAt = Instant.parse("2027-01-12T08:00:00Z")

        assertEquals(true, store.cancelForTransfer(debit.id, paidAt, now))
        assertEquals(false, store.cancelForContest(debit.id, now))
        val paid = invoiceRepository.findById(invoice.id).get()
        assertEquals(BillingInvoiceStatus.PAID, paid.status)
        assertEquals(paidAt, paid.paidAt)
        assertNotNull(paid.qontoMarkedPaidAt)
        assertEquals(BillingDebitStatus.CANCELED, debitRepository.findById(debit.id).get().status)
        val floor = collectionDate.minusDays(BillingDebitService.SETTLED_FOLLOW_DAYS)
        assertEquals(emptyList<UUID>(), debitRepository.findToFollow(now.plusSeconds(86_400), now.plusSeconds(86_400), floor).map { it.id })
    }

    @Test
    fun `our own cancellation for a contestation - SENT again, debit CANCELED`() {
        val (other, _) = sentInvoice()
        service().create(other, pass)
        val otherDebit = debitRepository.findByInvoiceIdOrderByCreatedAtAsc(other.id).single()
        assertEquals(true, store.cancelForContest(otherDebit.id, now))
        assertEquals(BillingInvoiceStatus.SENT, invoiceRepository.findById(other.id).get().status)
        assertEquals(BillingDebitStatus.CANCELED, debitRepository.findById(otherDebit.id).get().status)
    }

    @Test
    fun `paid at Qonto while a notice waits - PAID, notice canceled`() {
        val (invoice, _) = sentInvoice()
        debitEndingWith(invoice, "rejected", "insufficient_funds", "AM04")

        assertEquals(true, store.markPaidAtQonto(invoice.id, now, now))

        assertEquals(BillingInvoiceStatus.PAID, invoiceRepository.findById(invoice.id).get().status)
        assertNotNull(notices(invoice).single().canceledAt)
        assertEquals(emptyList<UUID>(), noticeRepository.findToSend(now.plusSeconds(3600)).map { it.id })
    }

    @Test
    fun `notice sent - SENT again on its date, created in its window under the same mandate, a second claim refused`() {
        val (invoice, _) = sentInvoice()
        debitEndingWith(invoice, "rejected", "insufficient_funds", "AM04")
        val notice = notices(invoice).single()
        val date = BillingPeriod.representationDateOf(LocalDate.of(2027, 1, 11))

        assertTrue(noticeStore.claim(notice.id, now, now.minus(BillingNoticeService.LEASE)))
        assertFalse(noticeStore.claim(notice.id, now, now.minus(BillingNoticeService.LEASE)))
        noticeStore.fixDate(notice.id, date, now)
        assertTrue(noticeStore.markSent(notice.id, date, now))
        assertFalse(noticeStore.markSent(notice.id, date, now))

        val sent = invoiceRepository.findById(invoice.id).get()
        assertEquals(BillingInvoiceStatus.SENT, sent.status)
        assertEquals(date, sent.announcedSettlementDate)
        assertEquals(now, sent.noticeSentAt)
        assertEquals(now, sent.announcedAt())
        val row = noticeRepository.findById(notice.id).get()
        assertEquals(date, row.collectionDate)
        assertNotNull(row.sentAt)
        assertNull(row.claimedAt)
        assertEquals(emptyList<BillingInvoiceNotice>(), noticeRepository.findToSend(now.plusSeconds(86_400)))

        clocks(BillingPeriod.debitCreationDayOf(date).atTime(10, 0).atZone(AccountingOperationService.ZONE).toInstant())
        assertEquals(BillingDebitOutcome.SCHEDULED, service().create(invoiceRepository.findById(invoice.id).get(), pass))
        val debits = debitRepository.findByInvoiceIdOrderByCreatedAtAsc(invoice.id)
        assertEquals(listOf(BillingDebitStatus.FAILED, BillingDebitStatus.SCHEDULED), debits.map { it.status })
        assertEquals(date, debits.last().collectionDate)
        assertEquals(BillingInvoiceStatus.DEBITING, invoiceRepository.findById(invoice.id).get().status)
    }

    @Test
    fun `notice without a mandate in force - TRANSFER_DUE NO_MANDATE_IN_FORCE, notice canceled, once`() {
        val (invoice, _) = sentInvoice()
        debitEndingWith(invoice, "rejected", "insufficient_funds", "AM04")
        val notice = notices(invoice).single()

        assertTrue(noticeStore.noMandate(notice.id, now))
        assertFalse(noticeStore.noMandate(notice.id, now))

        val failed = invoiceRepository.findById(invoice.id).get()
        assertEquals(BillingInvoiceStatus.TRANSFER_DUE, failed.status)
        assertEquals(BillingInvoiceTransferReason.NO_MANDATE_IN_FORCE, failed.transferReason)
        assertNotNull(noticeRepository.findById(notice.id).get().canceledAt)
    }

    @Test
    fun `notice of an invoice not payable at Qonto - SETTLEMENT_FAILED QONTO_INVOICE_NOT_PAYABLE, by hand`() {
        val (invoice, _) = sentInvoice()
        debitEndingWith(invoice, "rejected", "insufficient_funds", "AM04")
        val notice = notices(invoice).single()

        assertTrue(noticeStore.notPayable(notice.id, now))
        assertFalse(noticeStore.notPayable(notice.id, now))

        val failed = invoiceRepository.findById(invoice.id).get()
        assertEquals(BillingInvoiceStatus.SETTLEMENT_FAILED, failed.status)
        assertEquals(BillingInvoiceSettlementProblem.QONTO_INVOICE_NOT_PAYABLE, failed.settlementProblem)
        assertNull(failed.transferReason)
        assertNotNull(noticeRepository.findById(notice.id).get().canceledAt)
    }

    private fun revocations() = BillingRevocationService(
        debitRepository, invoiceRepository, associationProfileRepository, revocationStore, store, mandateService, gateway, alerts,
    )
        .also { it.clock = Clock.fixed(now, ZoneOffset.UTC) }

    /** Another invoice of [associationId] for [month], `SENT` as a direct debit on [collectionDate]; contested by [contestedBy]. */
    private fun anotherInvoice(associationId: UUID, month: YearMonth, contestedBy: UUID? = null): BillingInvoice {
        val sentAt = Instant.parse("2027-01-01T01:00:00Z")
        return invoiceRepository.save(
            BillingInvoice(
                id = UUID.randomUUID(), associationId = associationId, periodMonth = month,
                baseAmount = BigDecimal("1000.00"), feeRate = BigDecimal("0.0800"), netAmount = BigDecimal("80.00"),
                vatRate = BigDecimal("0.2000"), vatAmount = BigDecimal("16.00"), totalAmount = ttc,
                status = BillingInvoiceStatus.SENT, qontoInvoiceId = "qi-${UUID.randomUUID()}", qontoInvoiceNumber = "F-$month",
                issueDate = LocalDate.of(2027, 1, 1), dueDate = collectionDate, sentAt = sentAt,
                sentChannel = BillingInvoiceSendChannel.EMAIL, announcedSettlement = BillingInvoiceSettlement.DIRECT_DEBIT,
                announcedSettlementDate = collectionDate, issuedAt = sentAt, createdAt = sentAt, updatedAt = sentAt,
                contestedAt = contestedBy?.let { sentAt }, contestedBy = contestedBy,
            ),
        )
    }

    /** [mandate] ended at Qonto for [reason] (null: ended before F6 bis), as the mandate re-read records it. */
    private fun end(mandate: DirectDebitMandate, reason: DirectDebitMandateEndReason?): DirectDebitMandate {
        val row = mandateRepository.findById(mandate.id!!).get()
        row.status = DirectDebitMandateStatus.CANCELED
        row.endReason = reason
        row.revokedAt = now
        row.updatedAt = now
        return mandateRepository.save(row)
    }

    @Test
    fun `revocation - SENT and NOTICE_DUE to transfer, scheduled debit canceled at Qonto, contested left, e-mail 7 queued, applied once`() {
        val (invoice, mandate) = sentInvoice()
        service().create(invoice, pass)
        val debit = debitRepository.findByInvoiceIdOrderByCreatedAtAsc(invoice.id).single()
        val sent = anotherInvoice(invoice.associationId, YearMonth.of(2026, 11))
        val noticeDue = anotherInvoice(invoice.associationId, YearMonth.of(2026, 10)).also {
            it.status = BillingInvoiceStatus.NOTICE_DUE
            invoiceRepository.save(it)
        }
        noticeRepository.save(
            BillingInvoiceNotice(
                id = UUID.randomUUID(), invoiceId = noticeDue.id, debitId = debit.id, kind = BillingInvoiceNoticeKind.REFUSED,
                presentation = 2, createdAt = now, updatedAt = now,
            ),
        )
        val contested = anotherInvoice(invoice.associationId, YearMonth.of(2026, 9), contestedBy = mandate.requestedBy)
        val revoked = end(mandate, DirectDebitMandateEndReason.CANCELED_OUTSIDE)
        assertEquals(listOf(mandate.id), mandateRepository.findRevokedToApply(DirectDebitMandateEndReason.REVOCATIONS).map { it.id })

        assertTrue(revocations().apply(revoked, pass))

        listOf(invoice.id, sent.id, noticeDue.id).forEach { id ->
            val row = invoiceRepository.findById(id).get()
            assertEquals(BillingInvoiceStatus.TRANSFER_DUE, row.status, "invoice $id")
            assertEquals(BillingInvoiceTransferReason.MANDATE_REVOKED, row.transferReason)
        }
        assertEquals(BillingInvoiceStatus.SENT, invoiceRepository.findById(contested.id).get().status)
        assertEquals(BillingDebitStatus.CANCELED, debitRepository.findById(debit.id).get().status)
        assertEquals("canceled", fake.getDirectDebitSubscription("at", debit.qontoSubscriptionId!!).status)
        assertNotNull(noticeRepository.findAll().single { it.invoiceId == noticeDue.id }.canceledAt)
        val email7 = mandateNoticeRepository.findByMandateIdAndKind(mandate.id!!, DirectDebitMandateNoticeKind.REVOKED)!!
        assertNull(email7.invoiceId)
        assertNull(email7.sentAt)
        assertEquals(now, mandateRepository.findById(mandate.id!!).get().revocationAppliedAt)
        assertEquals(emptyList<UUID>(), mandateRepository.findRevokedToApply(DirectDebitMandateEndReason.REVOCATIONS).map { it.id })
        assertFalse(revocations().apply(revoked, pass))
    }

    @Test
    fun `revoked by the bank - rejected MD01, mandate canceled as REVOKED_BY_BANK, other invoice to transfer, e-mail 7 cites the rejected invoice`() {
        val (invoice, mandate) = sentInvoice()
        val other = anotherInvoice(invoice.associationId, YearMonth.of(2026, 11))
        val refused = anotherInvoice(invoice.associationId, YearMonth.of(2026, 10))
        debitEndingWith(refused, "rejected", "insufficient_funds", "AM04")
        debitEndingWith(invoice, "rejected", "no_mandate", "MD01")
        val rejected = debitRepository.findByInvoiceIdOrderByCreatedAtAsc(invoice.id).single()
        every { mandateService.cancel(mandate.id!!, DirectDebitMandateEndReason.REVOKED_BY_BANK) } answers {
            end(mandate, DirectDebitMandateEndReason.REVOKED_BY_BANK)
            DirectDebitMandateTransition(mandate.id!!, DirectDebitMandateStatus.APPROVED, DirectDebitMandateStatus.CANCELED)
        }

        assertEquals(listOf(rejected.id), revocations().findRevokedByBank().map { it.id })
        assertTrue(revocations().cancelRevokedByBank(rejected))
        assertEquals(emptyList<UUID>(), revocations().findRevokedByBank().map { it.id })
        val revoked = mandateRepository.findRevokedToApply(DirectDebitMandateEndReason.REVOCATIONS).single()
        assertTrue(revocations().apply(revoked, pass))

        assertEquals(BillingInvoiceStatus.TRANSFER_DUE, invoiceRepository.findById(other.id).get().status)
        assertEquals(BillingInvoiceTransferReason.MANDATE_REVOKED, invoiceRepository.findById(other.id).get().transferReason)
        assertEquals(invoice.id, mandateNoticeRepository.findByMandateIdAndKind(mandate.id!!, DirectDebitMandateNoticeKind.REVOKED)!!.invoiceId)

        // E-mail 7 (F6 bis plan F): the rejection opening, the three invoices to pay by transfer, our IBAN; sent once.
        associationProfileRepository.findById(invoice.associationId).get().let {
            it.contactEmail = "contact@asso.example"
            associationProfileRepository.save(it)
        }
        val emails = mockk<EmailService>(relaxed = true)
        val sent = mutableListOf<MandateRevokedEmail>()
        every { emails.sendMandateRevoked(capture(sent)) } returns Unit

        assertEquals(1, mandateNotices(emails).sendDue(pass))
        assertEquals(0, mandateNotices(emails).sendDue(pass))

        val email = sent.single()
        assertEquals(invoice.qontoInvoiceNumber, email.rejectedInvoiceNumber)
        assertFalse(email.collectionSuspended)
        assertEquals(setOf(invoice.qontoInvoiceNumber, other.qontoInvoiceNumber, refused.qontoInvoiceNumber), email.invoices.map { it.number }.toSet())
        assertEquals(pass.account.iban, email.creditorIban)
        assertEquals(now, mandateNoticeRepository.findByMandateIdAndKind(mandate.id!!, DirectDebitMandateNoticeKind.REVOKED)!!.sentAt)
    }

    @Test
    fun `e-mail 7 - claimed once under its lease, released, canceled when nothing is left to announce`() {
        val (invoice, mandate) = sentInvoice()
        val revoked = end(mandate, DirectDebitMandateEndReason.CANCELED_OUTSIDE)
        val notice = mandateNoticeRepository.save(
            DirectDebitMandateNotice(id = UUID.randomUUID(), mandateId = revoked.id!!, kind = DirectDebitMandateNoticeKind.REVOKED, createdAt = now, updatedAt = now),
        )
        val cutoff = now.minus(DirectDebitMandateNoticeService.LEASE)
        assertEquals(listOf(notice.id), mandateNoticeRepository.findToSend(DirectDebitMandateNoticeKind.REVOKED, cutoff).map { it.id })
        assertEquals(emptyList<UUID>(), mandateNoticeRepository.findToSend(DirectDebitMandateNoticeKind.SIGNED_WITH_DUE, cutoff).map { it.id })

        assertTrue(mandateNoticeStore.claim(notice.id, now, cutoff))
        assertFalse(mandateNoticeStore.claim(notice.id, now, cutoff))
        assertEquals(emptyList<UUID>(), mandateNoticeRepository.findToSend(DirectDebitMandateNoticeKind.REVOKED, cutoff).map { it.id })
        mandateNoticeStore.release(notice.id, now)

        // The invoice is SENT as a direct debit (not to pay by transfer), no campaign published: nothing to announce.
        assertEquals(BillingInvoiceStatus.SENT, invoiceRepository.findById(invoice.id).get().status)
        val emails = mockk<EmailService>(relaxed = true)
        assertEquals(0, mandateNotices(emails).sendDue(pass))
        io.mockk.verify(exactly = 0) { emails.sendMandateRevoked(any()) }
        assertNotNull(mandateNoticeRepository.findById(notice.id).get().canceledAt)
        assertFalse(mandateNoticeStore.markSent(notice.id, now))
    }

    private fun mandateNotices(emails: EmailService) = DirectDebitMandateNoticeService(
        mandateNoticeRepository, mandateRepository, invoiceRepository, campaignRepository, associationProfileRepository,
        suspensionRepository, mandateNoticeStore, emails, alerts,
    ).also { it.clock = Clock.fixed(now, ZoneOffset.UTC) }


    @Test
    fun `revocation - a debit already sent to the bank is left to its outcome, the revocation is applied`() {
        val (invoice, mandate) = sentInvoice()
        service().create(invoice, pass)
        val debit = debitRepository.findByInvoiceIdOrderByCreatedAtAsc(invoice.id).single()
        fake.settleCollection(fake.listDirectDebitCollections("at", debit.qontoSubscriptionId!!, 1).collections.single().id, "on_hold")

        assertTrue(revocations().apply(end(mandate, DirectDebitMandateEndReason.REVOKED_BY_ASSOCIATION), pass))

        assertEquals(BillingInvoiceStatus.DEBITING, invoiceRepository.findById(invoice.id).get().status)
        assertEquals(BillingDebitStatus.SCHEDULED, debitRepository.findById(debit.id).get().status)
        assertNotNull(mandateNoticeRepository.findByMandateIdAndKind(mandate.id!!, DirectDebitMandateNoticeKind.REVOKED))
    }

    @Test
    fun `revocation - not applied to a mandate ended before F6 bis or replaced`() {
        val ended = listOf(null, DirectDebitMandateEndReason.REPLACED).map { reason ->
            end(sentInvoice().second, reason).id
        }

        val toApply = mandateRepository.findRevokedToApply(DirectDebitMandateEndReason.REVOCATIONS).map { it.id }

        ended.forEach { assertFalse(it in toApply) }
        assertEquals(emptyList<UUID>(), toApply)
    }

    @Test
    fun `revocation - a newer mandate already signed - nothing moves, no e-mail 7, applied`() {
        val (invoice, mandate) = sentInvoice()
        val revoked = end(mandate, DirectDebitMandateEndReason.CANCELED_OUTSIDE)
        val signedAt = Instant.parse("2027-01-10T00:00:00Z")
        mandateRepository.save(
            DirectDebitMandate(
                associationId = invoice.associationId, status = DirectDebitMandateStatus.APPROVED, qontoMandateId = "qm-new-${UUID.randomUUID()}",
                qontoClientId = mandate.qontoClientId, uniqueMandateReference = "RUM-NEW", signedAt = signedAt,
                requestedBy = mandate.requestedBy, requestedByEmail = mandate.requestedByEmail, signerName = "A B",
                signerRole = "Président", authorised = true, requestedAt = signedAt, requestedIp = "127.0.0.1",
                createdAt = signedAt, updatedAt = signedAt,
            ),
        )

        assertTrue(revocations().apply(revoked, pass))

        assertEquals(BillingInvoiceStatus.SENT, invoiceRepository.findById(invoice.id).get().status)
        assertNull(mandateNoticeRepository.findByMandateIdAndKind(mandate.id!!, DirectDebitMandateNoticeKind.REVOKED))
        assertNotNull(mandateRepository.findById(mandate.id!!).get().revocationAppliedAt)
    }

    /**
     * A new mandate of the association of [previous], signed on [signedAt] at the demo Qonto (same client) and in force;
     * re-read as is.
     */
    private fun newMandate(previous: DirectDebitMandate, signedAt: Instant): DirectDebitMandate {
        val qontoMandate = fake.createMandate("at", previous.qontoClientId!!).mandate
        fake.sign(qontoMandate.id)
        val mandate = mandateRepository.save(
            DirectDebitMandate(
                associationId = previous.associationId, status = DirectDebitMandateStatus.APPROVED, qontoMandateId = qontoMandate.id,
                qontoClientId = previous.qontoClientId, uniqueMandateReference = qontoMandate.uniqueMandateReference,
                signedAt = signedAt, iban = "FR7630004000031234567890143", requestedBy = previous.requestedBy,
                requestedByEmail = previous.requestedByEmail, signerName = "A B", signerRole = "Président", authorised = true,
                requestedAt = signedAt, requestedIp = "127.0.0.1", createdAt = signedAt, updatedAt = signedAt,
            ),
        )
        every { mandateService.reRead(mandate.id!!) } returns
            DirectDebitMandateTransition(mandate.id!!, DirectDebitMandateStatus.APPROVED, DirectDebitMandateStatus.APPROVED)
        return mandate
    }

    /** The association of [associationId] reachable at its contact address; the e-mails about its mandate captured. */
    private fun signedEmails(associationId: UUID): Pair<EmailService, MutableList<MandateSignedEmail>> {
        associationProfileRepository.findById(associationId).get().let {
            it.contactEmail = "contact@asso.example"
            associationProfileRepository.save(it)
        }
        val emails = mockk<EmailService>(relaxed = true)
        val sent = mutableListOf<MandateSignedEmail>()
        every { emails.sendMandateSigned(capture(sent)) } returns Unit
        return emails to sent
    }

    @Test
    fun `new mandate after a revocation - invoice due taken up, announced by e-mail with its date, then debited on the new mandate`() {
        val (invoice, mandate) = sentInvoice()
        // Its debit was already scheduled on the old mandate: the revocation cancels it.
        assertEquals(BillingDebitOutcome.SCHEDULED, service().create(invoice, pass))
        val old = debitRepository.findByInvoiceIdOrderByCreatedAtAsc(invoice.id).single()
        assertTrue(revocations().apply(end(mandate, DirectDebitMandateEndReason.CANCELED_OUTSIDE), pass))
        assertEquals(BillingDebitStatus.CANCELED, debitRepository.findById(old.id).get().status)
        assertEquals(BillingInvoiceStatus.TRANSFER_DUE, invoiceRepository.findById(invoice.id).get().status)
        // Wednesday 20/01/2027: a new mandate signed at midnight UTC, this morning.
        clocks(parisMorning(LocalDate.of(2027, 1, 20)))
        val signed = newMandate(mandate, Instant.parse("2027-01-20T00:00:00Z"))
        assertEquals(listOf(signed.id), mandateRepository.findApprovedDueToAnnounce().map { it.id })

        assertEquals(1, newMandateStore.takeUp(signed.id!!, now))

        val waiting = invoiceRepository.findById(invoice.id).get()
        assertEquals(BillingInvoiceStatus.NOTICE_DUE, waiting.status)
        assertEquals(BillingInvoiceSettlement.DIRECT_DEBIT, waiting.announcedSettlement)
        assertEquals(1, waiting.presentation.toInt())
        assertNull(waiting.transferReason)
        assertEquals(signed.id, waiting.announcedMandateId)
        assertEquals(now, mandateRepository.findById(signed.id!!).get().dueAnnouncedAt)
        assertEquals(emptyList<UUID>(), mandateRepository.findApprovedDueToAnnounce().map { it.id })
        assertNull(newMandateStore.takeUp(signed.id!!, now))

        // The pass sends the e-mails: e-mail 7 canceled (a mandate is signed), the new mandate e-mail fixes 15/02/2027.
        val (emails, sent) = signedEmails(invoice.associationId)
        assertEquals(1, mandateNotices(emails).sendDue(pass))
        assertEquals(0, mandateNotices(emails).sendDue(pass))
        io.mockk.verify(exactly = 0) { emails.sendMandateRevoked(any()) }
        assertNotNull(mandateNoticeRepository.findByMandateIdAndKind(mandate.id!!, DirectDebitMandateNoticeKind.REVOKED)!!.canceledAt)
        val date = LocalDate.of(2027, 2, 15)
        val email = sent.single()
        assertEquals(date, email.collectionDate)
        assertEquals(IbanMask.mask(signed.iban), email.maskedIban)
        assertEquals(listOf(invoice.qontoInvoiceNumber), email.invoices.map { it.number })
        val notice = mandateNoticeRepository.findByMandateIdAndKind(signed.id!!, DirectDebitMandateNoticeKind.SIGNED_WITH_DUE)!!
        assertEquals(now, notice.sentAt)
        assertEquals(date, notice.collectionDate)
        val announced = invoiceRepository.findById(invoice.id).get()
        assertEquals(BillingInvoiceStatus.SENT, announced.status)
        assertEquals(date, announced.announcedSettlementDate)
        assertEquals(now, announced.noticeSentAt)

        // Its window opens: debited on the new mandate, although it was signed the day the e-mail left.
        clocks(parisMorning(BillingPeriod.debitCreationDayOf(date)))
        assertEquals(BillingDebitOutcome.SCHEDULED, service().create(invoiceRepository.findById(invoice.id).get(), pass))
        // Presentation 1 again, on another date: the canceled debit of the old mandate stays, no (invoice, date) clash.
        val debits = debitRepository.findByInvoiceIdOrderByCreatedAtAsc(invoice.id)
        assertEquals(listOf(old.id), debits.dropLast(1).map { it.id })
        assertEquals(mandate.id, debits.first().mandateId)
        assertEquals(BillingDebitStatus.CANCELED, debits.first().status)
        val debit = debits.last()
        assertEquals(signed.id, debit.mandateId)
        assertEquals(date, debit.collectionDate)
        assertEquals(BillingDebitStatus.SCHEDULED, debit.status)
        assertEquals(1, invoiceRepository.findById(invoice.id).get().presentation.toInt())
    }

    @Test
    fun `account change after e-mail 3 - the new presentation announced on the old account is taken up, announced again and debited on the new one`() {
        val (invoice, mandate) = sentInvoice()
        // E-mail 3 left on Monday 18/01/2027 for a new presentation on Thursday 28/01, on the old account.
        invoiceRepository.findById(invoice.id).get().let {
            it.presentation = 2
            it.noticeSentAt = Instant.parse("2027-01-18T09:00:00Z")
            it.announcedSettlementDate = LocalDate.of(2027, 1, 28)
            invoiceRepository.save(it)
        }
        // Tuesday 19/01: the association gives another account; the old mandate is replaced.
        clocks(parisMorning(LocalDate.of(2027, 1, 19)))
        mandateRepository.findById(mandate.id!!).get().let {
            it.status = DirectDebitMandateStatus.REPLACED
            it.endReason = DirectDebitMandateEndReason.REPLACED
            it.revokedAt = now
            mandateRepository.save(it)
        }
        val signed = newMandate(mandate, Instant.parse("2027-01-19T00:00:00Z"))
        val paid = anotherInvoice(invoice.associationId, YearMonth.of(2026, 11)).also {
            it.status = BillingInvoiceStatus.PAID
            it.paidAt = now
            invoiceRepository.save(it)
        }

        assertEquals(1, newMandateStore.takeUp(signed.id!!, now))
        assertEquals(1, invoiceRepository.findById(invoice.id).get().presentation.toInt())
        assertEquals(BillingInvoiceStatus.PAID, invoiceRepository.findById(paid.id).get().status)

        val (emails, sent) = signedEmails(invoice.associationId)
        assertEquals(1, mandateNotices(emails).sendDue(pass))
        val date = LocalDate.of(2027, 2, 15)
        assertEquals(date, sent.single().collectionDate)

        clocks(parisMorning(BillingPeriod.debitCreationDayOf(date)))
        assertEquals(BillingDebitOutcome.SCHEDULED, service().create(invoiceRepository.findById(invoice.id).get(), pass))
        assertEquals(signed.id, debitRepository.findByInvoiceIdOrderByCreatedAtAsc(invoice.id).last().mandateId)
    }

    @Test
    fun `new mandate with nothing due - recorded as taken up, no e-mail queued`() {
        val (invoice, mandate) = sentInvoice()
        invoiceRepository.findById(invoice.id).get().let {
            it.status = BillingInvoiceStatus.PAID
            it.paidAt = now
            invoiceRepository.save(it)
        }
        end(mandate, DirectDebitMandateEndReason.REVOKED_BY_ASSOCIATION)
        val signed = newMandate(mandate, Instant.parse("2027-01-10T00:00:00Z"))

        assertEquals(0, newMandateStore.takeUp(signed.id!!, now))

        assertNotNull(mandateRepository.findById(signed.id!!).get().dueAnnouncedAt)
        assertNull(mandateNoticeRepository.findByMandateIdAndKind(signed.id!!, DirectDebitMandateNoticeKind.SIGNED_WITH_DUE))
    }

    /** Where the association of [associationId] stands with its mandates on [now] (Paris date). */
    private fun standing(associationId: UUID) = DirectDebitMandateStandingService.standingOf(
        mandateRepository.findByAssociationIdOrderByCreatedAtDesc(associationId),
        now.atZone(AccountingOperationService.ZONE).toLocalDate(),
    )

    /** [invoice]'s last debit collected then settled at the demo Qonto, re-read by the follow-up. */
    private fun collectAndSettle(invoice: BillingInvoice) {
        val debit = debitRepository.findByInvoiceIdOrderByCreatedAtAsc(invoice.id).last()
        val collectionId = fake.listDirectDebitCollections("at", debit.qontoSubscriptionId!!, 1).collections.single().id
        fake.settleCollection(collectionId, "on_hold")
        assertEquals(BillingDebitChange.COLLECTED, follower().follow(debitRepository.findById(debit.id).get(), "at"))
        fake.settleCollection(collectionId, "completed")
        assertEquals(BillingDebitChange.SETTLED, follower().follow(debitRepository.findById(debit.id).get(), "at"))
    }

    @Test
    fun `full path F6 bis - rejected MD01, revoked by the bank, e-mail 7, new mandate, invoices due debited on it, paid, campaign closed, mandate kept`() {
        val (invoice, mandate) = sentInvoice()
        val other = anotherInvoice(invoice.associationId, YearMonth.of(2026, 11))
        val profile = associationProfileRepository.findById(invoice.associationId).get()
        profile.contactEmail = "contact@asso.example"
        associationProfileRepository.save(profile)
        val live = campaignRepository.save(TestFixtures.campaign(profile, name = "Live", status = CampaignStatus.LIVE))
        val emails = mockk<EmailService>(relaxed = true)
        val revokedEmails = mutableListOf<MandateRevokedEmail>()
        val signedEmails = mutableListOf<MandateSignedEmail>()
        every { emails.sendMandateRevoked(capture(revokedEmails)) } returns Unit
        every { emails.sendMandateSigned(capture(signedEmails)) } returns Unit
        every { mandateService.cancel(mandate.id!!, DirectDebitMandateEndReason.REVOKED_BY_BANK) } answers {
            end(mandate, DirectDebitMandateEndReason.REVOKED_BY_BANK)
            DirectDebitMandateTransition(mandate.id!!, DirectDebitMandateStatus.APPROVED, DirectDebitMandateStatus.CANCELED)
        }

        // 1. The debit of 15/01/2027 is rejected MD01: a revocation by the bank, never presented again.
        assertEquals(BillingDebitChange.FAILED, debitEndingWith(invoice, "rejected", "no_mandate", "MD01"))
        assertEquals(BillingInvoiceStatus.TRANSFER_DUE, invoiceRepository.findById(invoice.id).get().status)
        assertEquals(BillingInvoiceTransferReason.MANDATE_REVOKED, invoiceRepository.findById(invoice.id).get().transferReason)

        // 2. The pass cancels the mandate at Qonto as REVOKED_BY_BANK, then applies the revocation: the other invoice to
        //    transfer, the collection suspended, e-mail 7 queued with the rejected invoice.
        val rejected = revocations().findRevokedByBank().single()
        assertTrue(revocations().cancelRevokedByBank(rejected))
        assertTrue(revocations().apply(mandateRepository.findRevokedToApply(DirectDebitMandateEndReason.REVOCATIONS).single(), pass))
        assertEquals(BillingInvoiceStatus.TRANSFER_DUE, invoiceRepository.findById(other.id).get().status)
        assertEquals(DirectDebitMandateEndReason.REVOKED_BY_BANK, mandateRepository.findById(mandate.id!!).get().endReason)
        assertTrue(standing(invoice.associationId).collectSuspended)

        // 3. E-mail 7, rejection variant: collection suspended (a campaign is published), both invoices by transfer.
        assertEquals(1, mandateNotices(emails).sendDue(pass))
        val email7 = revokedEmails.single()
        assertEquals(invoice.qontoInvoiceNumber, email7.rejectedInvoiceNumber)
        assertTrue(email7.collectionSuspended)
        assertEquals(setOf(invoice.qontoInvoiceNumber, other.qontoInvoiceNumber), email7.invoices.map { it.number }.toSet())

        // 4. Wednesday 20/01/2027: a new mandate is signed. Both invoices are taken up and announced for 15/02/2027.
        clocks(parisMorning(LocalDate.of(2027, 1, 20)))
        val signed = newMandate(mandate, Instant.parse("2027-01-20T00:00:00Z"))
        assertFalse(standing(invoice.associationId).collectSuspended)
        assertEquals(2, newMandateStore.takeUp(signed.id!!, now))
        assertEquals(1, mandateNotices(emails).sendDue(pass))
        val date = LocalDate.of(2027, 2, 15)
        val signedEmail = signedEmails.single()
        assertEquals(date, signedEmail.collectionDate)
        assertEquals(IbanMask.mask(signed.iban), signedEmail.maskedIban)
        assertEquals(setOf(invoice.qontoInvoiceNumber, other.qontoInvoiceNumber), signedEmail.invoices.map { it.number }.toSet())
        assertEquals(1, revokedEmails.size)

        // 5. Their window opens: both debited on the new mandate, collected and settled, PAID and marked paid at Qonto.
        clocks(parisMorning(BillingPeriod.debitCreationDayOf(date)))
        listOf(invoice, other).forEach { due ->
            assertEquals(BillingDebitOutcome.SCHEDULED, service().create(invoiceRepository.findById(due.id).get(), pass))
            val debit = debitRepository.findByInvoiceIdOrderByCreatedAtAsc(due.id).last()
            assertEquals(signed.id, debit.mandateId)
            assertEquals(date, debit.collectionDate)
            collectAndSettle(due)
            assertEquals(BillingInvoiceStatus.PAID, invoiceRepository.findById(due.id).get().status)
        }
        assertEquals(setOf(invoice.qontoInvoiceId, other.qontoInvoiceId), markedPaid.toSet())

        // 6. Its campaign closed (no screen yet: by the repository), the mandate stays in force (no automatic end,
        //    Julian's option 2 of 15/12): nothing ends it but a revocation.
        live.status = CampaignStatus.ENDED
        campaignRepository.save(live)
        mandateRepository.findById(signed.id!!).get().let {
            assertEquals(DirectDebitMandateStatus.APPROVED, it.status)
            assertNull(it.endReason)
        }
        assertFalse(standing(invoice.associationId).collectSuspended)
        assertEquals(emptyList<UUID>(), mandateRepository.findRevokedToApply(DirectDebitMandateEndReason.REVOCATIONS).map { it.id })
        assertEquals(0, mandateNotices(emails).sendDue(pass))
    }

    private fun suspensionNotices(emails: EmailService) = org.commonlink.service.BillingSuspensionNoticeService(
        suspensionNoticeRepository, suspensionRepository, associationProfileRepository, transferDueReader, standingService,
        suspensionNoticeStore, emails, alerts, BillingProperties(), "https://app.example.org",
    ).also { it.clock = Clock.fixed(now, ZoneOffset.UTC) }

    private fun suspensions(emails: EmailService) = org.commonlink.service.BillingSuspensionService(
        suspensionStore, suspensionRepository, associationProfileRepository, userRepository, invoiceRepository, transferDueReader,
        suspensionNotices(emails), alerts,
    ).also { it.clock = Clock.fixed(now, ZoneOffset.UTC) }

    @Test
    fun `suspension for non-payment - kept by a new mandate through a whole debit, lifted once paid, both e-mails sent`() {
        // 1. The mandate is revoked while a campaign is online: the invoice is to pay by transfer, the curator suspends.
        val (invoice, mandate) = sentInvoice()
        val associationId = invoice.associationId
        val profile = associationProfileRepository.findById(associationId).get()
        profile.contactEmail = "contact@asso.example"
        associationProfileRepository.save(profile)
        campaignRepository.save(TestFixtures.campaign(profile, name = "Live", status = CampaignStatus.LIVE))
        assertTrue(revocations().apply(end(mandate, DirectDebitMandateEndReason.CANCELED_OUTSIDE), pass))
        val emails = mockk<EmailService>(relaxed = true)
        val suspendedEmails = mutableListOf<org.commonlink.service.CollectionSuspendedEmail>()
        val signedEmails = mutableListOf<MandateSignedEmail>()
        every { emails.sendCollectionSuspended(capture(suspendedEmails)) } returns Unit
        every { emails.sendMandateSigned(capture(signedEmails)) } returns Unit
        clocks(parisMorning(LocalDate.of(2027, 1, 18)))
        assertTrue(suspensions(emails).suspend(associationId, "Impayé", LocalDate.of(2027, 1, 3), mandate.requestedBy).suspended)

        // 2. The sweep sends the suspension e-mail, once.
        assertEquals(1, suspensionNotices(emails).sendDue())
        assertEquals(0, suspensionNotices(emails).sendDue())
        suspendedEmails.single().let {
            assertEquals(listOf(invoice.qontoInvoiceNumber), it.invoiceNumbers)
            assertTrue(it.byTransfer)
            assertEquals(LocalDate.of(2027, 1, 3), it.formalNoticeSentOn)
            assertEquals(LocalDate.of(2027, 1, 18), it.suspendedOn)
        }

        // 3. A new mandate is signed: the invoice is taken up, the suspension stays, finances@ is told.
        clocks(parisMorning(LocalDate.of(2027, 1, 20)))
        val signed = newMandate(mandate, Instant.parse("2027-01-20T00:00:00Z"))
        assertEquals(1, newMandateStore.takeUp(signed.id!!, now))
        assertTrue(suspensions(emails).alertMandateSignedWhileSuspended(signed))
        io.mockk.verify(exactly = 1) { alerts.reportForSubject(TechnicalAlertKind.BILLING_MANDATE_SIGNED_WHILE_SUSPENDED, any(), any()) }
        assertFalse(transferDueReader.hasInvoiceToPayByTransfer(associationId))
        assertNull(transferDueReader.dueInvoicesDebitOn(associationId))
        assertFalse(suspensions(emails).liftIfNothingDue(associationId))

        // 4. Its e-mail gives the date without « La collecte reprend »; the suspension stays while SENT.
        assertEquals(1, mandateNotices(emails).sendDue(pass))
        val date = LocalDate.of(2027, 2, 15)
        assertFalse(signedEmails.single().collectionResumed)
        assertEquals(date, signedEmails.single().collectionDate)
        assertEquals(date, transferDueReader.dueInvoicesDebitOn(associationId))
        assertFalse(suspensions(emails).liftIfNothingDue(associationId))

        // 5. DEBITING: still suspended; settled: lifted by the pass, its e-mail queued then sent.
        clocks(parisMorning(BillingPeriod.debitCreationDayOf(date)))
        assertEquals(BillingDebitOutcome.SCHEDULED, service().create(invoiceRepository.findById(invoice.id).get(), pass))
        assertEquals(BillingInvoiceStatus.DEBITING, invoiceRepository.findById(invoice.id).get().status)
        assertEquals(date, transferDueReader.dueInvoicesDebitOn(associationId))
        assertFalse(suspensions(emails).liftIfNothingDue(associationId))
        assertTrue(standingService.isCollectSuspended(associationId))
        collectAndSettle(invoice)
        assertEquals(BillingInvoiceStatus.PAID, invoiceRepository.findById(invoice.id).get().status)
        assertTrue(suspensions(emails).liftIfNothingDue(associationId))
        assertFalse(standingService.isCollectSuspended(associationId))
        val lifted = suspensionNoticeRepository.findToSend(now.plusSeconds(1)).single()
        assertEquals(org.commonlink.entity.BillingSuspensionNoticeKind.LIFTED, lifted.kind)
        io.mockk.verify(exactly = 0) { emails.sendCollectionResumed(any()) }
        assertEquals(1, suspensionNotices(emails).sendDue())
        io.mockk.verify(exactly = 1) { emails.sendCollectionResumed(match { it.recipient == "contact@asso.example" }) }
        assertEquals(now, suspensionNoticeRepository.findById(lifted.id).get().sentAt)
        assertEquals(0, suspensionNotices(emails).sendDue())
    }

    private fun watcher() = BillingTransferWatcher(debitRepository, associationProfileRepository, store, gateway, alerts)
        .also { it.clock = Clock.fixed(now, ZoneOffset.UTC) }

    @Test
    fun `transfer while a debit is scheduled - canceled at Qonto, debit CANCELED and no longer followed, PAID`() {
        val (invoice, _) = sentInvoice()
        service().create(invoice, pass)
        val debit = debitRepository.findByInvoiceIdOrderByCreatedAtAsc(invoice.id).single()
        assertEquals(BillingDebitStatus.SCHEDULED, debit.status)
        val cutoff = now.minus(BillingTransferWatcher.CHECK_INTERVAL)
        assertEquals(listOf(invoice.id), invoiceRepository.findToCheckAtQonto(cutoff).map { it.id })
        qontoInvoiceStatus = "paid"

        assertEquals(BillingTransferOutcome.SETTLED, watcher().check(invoiceRepository.findById(invoice.id).get(), pass))

        val paid = invoiceRepository.findById(invoice.id).get()
        assertEquals(BillingInvoiceStatus.PAID, paid.status)
        assertEquals(Instant.parse("2027-01-10T23:00:00Z"), paid.paidAt)
        // Paid at Qonto already: nothing left to mark there.
        assertEquals(now, paid.qontoMarkedPaidAt)
        assertEquals(BillingDebitStatus.CANCELED, debitRepository.findById(debit.id).get().status)
        assertEquals("canceled", fake.getDirectDebitSubscription("at", debit.qontoSubscriptionId!!).status)
        assertEquals(emptyList<UUID>(), invoiceRepository.findToCheckAtQonto(now.plusSeconds(7_200)).map { it.id })
        assertEquals(emptyList<UUID>(), invoiceRepository.findToMarkPaid().map { it.id })
        val floor = collectionDate.minusDays(BillingDebitService.SETTLED_FOLLOW_DAYS)
        assertEquals(emptyList<UUID>(), debitRepository.findToFollow(now.plusSeconds(86_400), now.plusSeconds(86_400), floor).map { it.id })
    }

    @Test
    fun `transfer while the debit is collected - alert J21, invoice follows its debit, re-read an hour later`() {
        val (invoice, _) = sentInvoice()
        service().create(invoice, pass)
        val debit = debitRepository.findByInvoiceIdOrderByCreatedAtAsc(invoice.id).single()
        fake.settleCollection(fake.listDirectDebitCollections("at", debit.qontoSubscriptionId!!, 1).collections.single().id, "on_hold")
        follower().follow(debitRepository.findById(debit.id).get(), "at")
        assertEquals(BillingDebitStatus.COLLECTED, debitRepository.findById(debit.id).get().status)
        qontoInvoiceStatus = "paid"

        assertEquals(BillingTransferOutcome.OVERLAP, watcher().check(invoiceRepository.findById(invoice.id).get(), pass))

        val debiting = invoiceRepository.findById(invoice.id).get()
        assertEquals(BillingInvoiceStatus.DEBITING, debiting.status)
        assertEquals(now, debiting.qontoCheckedAt)
        assertEquals(emptyList<UUID>(), invoiceRepository.findToCheckAtQonto(now.minus(BillingTransferWatcher.CHECK_INTERVAL)).map { it.id })
        assertEquals(listOf(invoice.id), invoiceRepository.findToCheckAtQonto(now.plusSeconds(1)).map { it.id })
        io.mockk.verify(exactly = 1) { alerts.reportForSubject(TechnicalAlertKind.BILLING_DEBIT_TRANSFER_OVERLAP, any(), any()) }
    }

    private fun contestService() = BillingContestService(
        invoiceRepository, debitRepository, associationProfileRepository, contestRepository, userRepository, contestStore, store,
        gateway, alerts,
    ).also { it.clock = Clock.fixed(now, ZoneOffset.UTC) }

    @Test
    fun `contestation history - two successive contestations kept, oldest first, paid by transfer while contested, then answered`() {
        val (invoice, _) = sentInvoice()
        val curator = associationProfileRepository.findById(invoice.associationId).get().user
        val associationId = invoice.associationId
        clocks(Instant.parse("2027-01-05T09:00:00Z"))
        contestService().contest(associationId, invoice.id, LocalDate.of(2027, 1, 4), curator.id!!)
        clocks(Instant.parse("2027-01-06T09:00:00Z"))
        val lifted = contestService().lift(associationId, invoice.id, "  Montant vérifié ", curator.id!!).contests.single()
        assertEquals(LocalDate.of(2027, 1, 4), lifted.messageSentOn)
        assertEquals(now, lifted.liftedAt)
        assertEquals("Montant vérifié", lifted.answer)

        clocks(Instant.parse("2027-01-07T09:00:00Z"))
        val second = contestService().contest(associationId, invoice.id, LocalDate.of(2027, 1, 7), curator.id!!).invoice
        assertEquals(now, second.contestedAt)
        assertEquals(listOf(LocalDate.of(2027, 1, 4), LocalDate.of(2027, 1, 7)), second.contests.map { it.messageSentOn })
        assertNull(second.contests[1].liftedAt)

        // The transfer arrives: PAID, still contested, its row in force until the association is answered.
        qontoInvoiceStatus = "paid"
        assertEquals(BillingTransferOutcome.SETTLED, watcher().check(invoiceRepository.findById(invoice.id).get(), pass))
        val paid = contestService().list(associationId).single()
        assertEquals(BillingInvoiceStatus.PAID, paid.status)
        assertEquals(second.contestedAt, paid.contestedAt)
        assertNull(paid.contests[1].liftedAt)

        val answered = contestService().lift(associationId, invoice.id, "Merci pour le virement", curator.id!!)
        assertEquals(BillingInvoiceStatus.PAID, answered.status)
        assertNull(answered.contestedAt)
        assertEquals(emptyList<UUID>(), notices(invoice).map { it.id })
        val listed = contestService().list(associationId).single().contests
        assertEquals(listOf("Montant vérifié", "Merci pour le virement"), listed.map { it.answer })
        assertEquals(setOf(curator.email), listed.flatMap { listOf(it.contestedByEmail, it.liftedByEmail) }.toSet())
    }

    @Test
    fun `contested before V125, no history row - lifted without error, nothing made up`() {
        val (invoice, _) = sentInvoice()
        val curatorId = associationProfileRepository.findById(invoice.associationId).get().user.id!!
        jdbc.update("UPDATE billing_invoices SET contested_at = now(), contested_by = ? WHERE id = ?", curatorId, invoice.id)

        val lifted = contestService().lift(invoice.associationId, invoice.id, "Montant vérifié", curatorId)

        assertNull(lifted.contestedAt)
        assertTrue(lifted.contests.isEmpty())
        assertNull(invoiceRepository.findById(invoice.id).get().contestedAt)
    }

    @Test
    fun `contested - listed, scheduled debit canceled by the pass step, neither debited nor reminded, lifted too late - RETRY without a debit`() {
        val (invoice, _) = sentInvoice()
        val curatorId = associationProfileRepository.findById(invoice.associationId).get().user.id!!
        service().create(invoice, pass)
        val debit = debitRepository.findByInvoiceIdOrderByCreatedAtAsc(invoice.id).single()

        val messageSentOn = LocalDate.of(2027, 1, 10)
        val contested = contestStore.contest(invoice.associationId, invoice.id, curatorId, messageSentOn, now)
        assertFalse(contested.debitAlreadySent)
        val ex = assertThrows<BillingContestConflictException> {
            contestStore.contest(invoice.associationId, invoice.id, curatorId, messageSentOn, now)
        }
        assertEquals(BillingContestErrorCode.BILLING_INVOICE_ALREADY_CONTESTED, ex.code)
        assertThrows<NotFoundException> { contestStore.contest(UUID.randomUUID(), invoice.id, curatorId, messageSentOn, now) }
        val row = invoiceRepository.findById(invoice.id).get()
        assertEquals(now, row.contestedAt)
        assertEquals(curatorId, row.contestedBy)
        val listed = contestService().list(invoice.associationId).single()
        assertEquals(now, listed.contestedAt)
        assertEquals(BillingDebitStatus.SCHEDULED, listed.lastDebitStatus)
        assertEquals(listOf(invoice.id), invoiceRepository.findContestedDebiting().map { it.id })

        assertTrue(contestService().cancelContested(invoiceRepository.findById(invoice.id).get(), pass))

        assertEquals(BillingDebitStatus.CANCELED, debitRepository.findById(debit.id).get().status)
        assertEquals("canceled", fake.getDirectDebitSubscription("at", debit.qontoSubscriptionId!!).status)
        assertEquals(BillingInvoiceStatus.SENT, invoiceRepository.findById(invoice.id).get().status)
        assertEquals(emptyList<UUID>(), invoiceRepository.findContestedDebiting().map { it.id })
        assertEquals(emptyList<UUID>(), invoiceRepository.findToDebit(collectionDate.plusDays(30)).map { it.id })
        assertEquals(emptyList<UUID>(), invoiceRepository.findToRemind(collectionDate.minusDays(10), collectionDate.plusDays(10)).map { it.id })

        // Monday 11/01/2027: the reminder day of Friday 15/01 (Sunday 10/01) has passed.
        val lifted = contestStore.lift(invoice.associationId, invoice.id, curatorId, "Montant vérifié", LocalDate.of(2027, 1, 11), now)

        assertTrue(lifted.tooLate)
        val failed = invoiceRepository.findById(invoice.id).get()
        assertEquals(BillingInvoiceStatus.NOTICE_DUE, failed.status)
        assertNull(failed.settlementProblem)
        assertEquals(1.toShort(), failed.presentation)
        assertNull(failed.contestedAt)
        assertNull(failed.contestedBy)
        val retry = notices(invoice).single()
        assertEquals(BillingInvoiceNoticeKind.RETRY, retry.kind)
        assertNull(retry.debitId)
        assertEquals(listOf(retry.id), noticeRepository.findToSend(now.plusSeconds(1)).map { it.id })
        val again = assertThrows<BillingContestConflictException> {
            contestStore.lift(invoice.associationId, invoice.id, curatorId, "Encore", LocalDate.of(2027, 1, 11), now)
        }
        assertEquals(BillingContestErrorCode.BILLING_INVOICE_NOT_CONTESTED, again.code)
    }

    @Test
    fun `contested before the reminder day, lifted in time - SENT again, debited in its window - a paid invoice is not contestable`() {
        val (invoice, _) = sentInvoice()
        val curatorId = associationProfileRepository.findById(invoice.associationId).get().user.id!!
        // Thursday 07/01/2027: before the reminder day of the 15th.
        val before = Instant.parse("2027-01-07T09:00:00Z")
        contestStore.contest(invoice.associationId, invoice.id, curatorId, LocalDate.of(2027, 1, 7), before)
        assertEquals(BillingDebitOutcome.SKIPPED, service().create(invoiceRepository.findById(invoice.id).get(), pass))

        val lifted = contestStore.lift(invoice.associationId, invoice.id, curatorId, "Montant vérifié", LocalDate.of(2027, 1, 8), before)

        assertFalse(lifted.tooLate)
        assertEquals(BillingInvoiceStatus.SENT, invoiceRepository.findById(invoice.id).get().status)
        assertEquals(listOf(invoice.id), invoiceRepository.findToDebit(collectionDate.plusDays(30)).map { it.id })
        assertEquals(BillingDebitOutcome.SCHEDULED, service().create(invoiceRepository.findById(invoice.id).get(), pass))

        jdbc.update("UPDATE billing_invoices SET status = 'PAID', paid_at = now(), qonto_marked_paid_at = now() WHERE id = ?", invoice.id)
        val ex = assertThrows<BillingContestConflictException> {
            contestStore.contest(invoice.associationId, invoice.id, curatorId, LocalDate.of(2027, 1, 7), now)
        }
        assertEquals(BillingContestErrorCode.BILLING_INVOICE_NOT_CONTESTABLE, ex.code)
    }

    /** Paris 10:00 on [day], as an instant. */
    private fun parisMorning(day: LocalDate): Instant = day.atTime(10, 0).atZone(AccountingOperationService.ZONE).toInstant()

    private fun noticeService(emails: EmailService) = BillingNoticeService(
        invoiceRepository, debitRepository, noticeRepository, mandateRepository, associationProfileRepository, mandateService,
        store, noticeStore, emails, gateway, alerts, BillingProperties(), "https://app.example.org",
    ).also { it.clock = Clock.fixed(now, ZoneOffset.UTC) }

    /** Creates the debit of [invoice] in its window today and makes Qonto end its collection [status] [code]. */
    private fun debitAndEnd(invoice: BillingInvoice, status: String, group: String, code: String) {
        assertEquals(BillingDebitOutcome.SCHEDULED, service().create(invoiceRepository.findById(invoice.id).get(), pass))
        val debit = debitRepository.findByInvoiceIdOrderByCreatedAtAsc(invoice.id).last()
        fake.settleCollection(fake.listDirectDebitCollections("at", debit.qontoSubscriptionId!!, 1).collections.single().id, status, group, code)
        follower().follow(debitRepository.findById(debit.id).get(), "at")
    }

    @Test
    fun `full path - refused, new presentation, refused, postponed to the 15th, refused, transfer asked, transfer received`() {
        val (invoice, _) = sentInvoice()
        val emails = mockk<EmailService>(relaxed = true)
        val notices = mutableListOf<DebitNoticeEmail>()
        val transfers = mutableListOf<TransferDueEmail>()
        every { emails.sendDebitNotice(capture(notices)) } returns Unit
        every { emails.sendTransferDue(capture(transfers)) } returns Unit

        // 1st presentation, Friday 15/01/2027: refused for insufficient funds.
        debitAndEnd(invoice, "rejected", "insufficient_funds", "AM04")
        assertEquals(BillingInvoiceStatus.NOTICE_DUE, invoiceRepository.findById(invoice.id).get().status)

        // Monday 18/01: e-mail 3, new presentation on Thursday 28/01.
        clocks(parisMorning(LocalDate.of(2027, 1, 18)))
        assertEquals(1, noticeService(emails).sendDue(pass))
        val second = LocalDate.of(2027, 1, 28)
        assertEquals(BillingInvoiceNoticeKind.REFUSED, notices.single().kind)
        assertEquals(second, notices.single().collectionDate)
        invoiceRepository.findById(invoice.id).get().let {
            assertEquals(BillingInvoiceStatus.SENT, it.status)
            assertEquals(second, it.announcedSettlementDate)
            assertEquals(2.toShort(), it.presentation)
        }

        // Its window opens Friday 22/01: created, then refused again.
        clocks(parisMorning(BillingPeriod.debitCreationDayOf(second)))
        debitAndEnd(invoice, "rejected", "insufficient_funds", "MS03")
        assertEquals(BillingInvoiceStatus.NOTICE_DUE, invoiceRepository.findById(invoice.id).get().status)

        // Monday 25/01: e-mail 5, postponed to Monday 15/02.
        clocks(parisMorning(LocalDate.of(2027, 1, 25)))
        assertEquals(1, noticeService(emails).sendDue(pass))
        val third = LocalDate.of(2027, 2, 15)
        assertEquals(BillingInvoiceNoticeKind.POSTPONED, notices.last().kind)
        assertEquals(third, notices.last().collectionDate)
        assertEquals(LocalDate.of(2027, 2, 8), notices.last().transferDeadline)
        assertEquals(3.toShort(), invoiceRepository.findById(invoice.id).get().presentation)

        // Its window opens Tuesday 09/02: created, refused a third time -> to pay by transfer, article 31.
        clocks(parisMorning(BillingPeriod.debitCreationDayOf(third)))
        debitAndEnd(invoice, "rejected", "insufficient_funds", "AM04")
        invoiceRepository.findById(invoice.id).get().let {
            assertEquals(BillingInvoiceStatus.TRANSFER_DUE, it.status)
            assertEquals(BillingInvoiceTransferReason.POSTPONEMENT_FAILED, it.transferReason)
        }
        io.mockk.verify(exactly = 1) { alerts.reportForSubject(TechnicalAlertKind.BILLING_INVOICE_TRANSFER_DUE, any(), any()) }

        // Wednesday 10/02: e-mail 6 A with our IBAN.
        clocks(parisMorning(LocalDate.of(2027, 2, 10)))
        assertEquals(1, noticeService(emails).sendDue(pass))
        assertEquals(third, transfers.single().failedCollectionDate)
        assertEquals(pass.account.iban, transfers.single().creditorIban)
        assertEquals(0, noticeService(emails).sendDue(pass))

        // Thursday 11/02: the transfer matched at Qonto -> PAID.
        clocks(parisMorning(LocalDate.of(2027, 2, 11)))
        qontoInvoiceStatus = "paid"
        assertEquals(BillingTransferOutcome.SETTLED, watcher().check(invoiceRepository.findById(invoice.id).get(), pass))

        assertEquals(BillingInvoiceStatus.PAID, invoiceRepository.findById(invoice.id).get().status)
        assertEquals(
            listOf(BillingDebitStatus.FAILED, BillingDebitStatus.FAILED, BillingDebitStatus.FAILED),
            debitRepository.findByInvoiceIdOrderByCreatedAtAsc(invoice.id).map { it.status },
        )
        assertEquals(
            listOf(BillingInvoiceNoticeKind.REFUSED, BillingInvoiceNoticeKind.POSTPONED, BillingInvoiceNoticeKind.TRANSFER),
            notices(invoice).map { it.kind },
        )
        assertTrue(notices(invoice).all { it.sentAt != null })
    }

    @Test
    fun `selection queries - to debit, to remind, to follow, to mark paid - take what they must, at the right time`() {
        val (invoice, _) = sentInvoice()

        assertEquals(listOf(invoice.id), invoiceRepository.findToDebit(collectionDate).map { it.id })
        assertEquals(emptyList<UUID>(), invoiceRepository.findToDebit(collectionDate.minusDays(1)).map { it.id })
        assertEquals(listOf(invoice.id), invoiceRepository.findToRemind(collectionDate.minusDays(4), collectionDate).map { it.id })
        assertEquals(emptyList<UUID>(), invoiceRepository.findToRemind(collectionDate.plusDays(1), collectionDate.plusDays(5)).map { it.id })

        service().create(invoice, pass)
        val debit = debitRepository.findByInvoiceIdOrderByCreatedAtAsc(invoice.id).single()
        // DEBITING: no longer to debit, still reminded.
        assertEquals(emptyList<UUID>(), invoiceRepository.findToDebit(collectionDate).map { it.id })
        assertEquals(listOf(invoice.id), invoiceRepository.findToRemind(collectionDate.minusDays(4), collectionDate).map { it.id })

        val floor = collectionDate.minusDays(BillingDebitService.SETTLED_FOLLOW_DAYS)
        assertEquals(listOf(debit.id), debitRepository.findToFollow(now, now, floor).map { it.id })
        store.markFollowed(debit.id, now)
        assertEquals(emptyList<UUID>(), debitRepository.findToFollow(now.minusSeconds(3600), now, floor).map { it.id })
        assertEquals(listOf(debit.id), debitRepository.findToFollow(now.plusSeconds(3600), now, floor).map { it.id })

        // Settled, not yet marked paid at Qonto: to mark paid; a settled debit is re-read daily until its floor.
        val collectionId = fake.listDirectDebitCollections("at", debit.qontoSubscriptionId!!, 1).collections.single().id
        fake.settleCollection(collectionId, "completed")
        store.applyCollection(debit.id, fake.listDirectDebitCollections("at", debit.qontoSubscriptionId!!, 1).collections.single(), now)
        assertEquals(listOf(invoice.id), invoiceRepository.findToMarkPaid().map { it.id })
        assertEquals(emptyList<UUID>(), invoiceRepository.findToRemind(collectionDate.minusDays(4), collectionDate).map { it.id })
        assertEquals(emptyList<UUID>(), debitRepository.findToFollow(now.plusSeconds(3600), now, floor).map { it.id })
        assertEquals(listOf(debit.id), debitRepository.findToFollow(now, now.plusSeconds(86_400), floor).map { it.id })
        assertEquals(emptyList<UUID>(), debitRepository.findToFollow(now, now.plusSeconds(86_400), collectionDate.plusDays(1)).map { it.id })
        store.markQontoPaid(invoice.id, now)
        assertEquals(emptyList<UUID>(), invoiceRepository.findToMarkPaid().map { it.id })
    }

    @Test
    fun `V119 - CHECKs and UNIQUEs refuse what they must, reminders and last debit presented hold`() {
        val (invoice, mandate) = sentInvoice()
        service().create(invoice, pass)
        val debit = debitRepository.findByInvoiceIdOrderByCreatedAtAsc(invoice.id).single()

        // One debit per invoice and date.
        assertThrows<DataIntegrityViolationException> {
            jdbc.update(
                """INSERT INTO billing_debits (id, invoice_id, mandate_id, collection_date, amount, reference, status, requested_at, created_at, updated_at)
                   VALUES (?, ?, ?, ?, 96.00, 'F', 'REQUESTED', now(), now(), now())""",
                UUID.randomUUID(), invoice.id, mandate.id, collectionDate,
            )
        }
        // A status out of the enum, a SCHEDULED without subscription id, a SETTLED without its date.
        listOf(
            "UPDATE billing_debits SET status = 'PRESENTED' WHERE id = ?",
            "UPDATE billing_debits SET qonto_subscription_id = NULL WHERE id = ?",
            "UPDATE billing_debits SET status = 'SETTLED' WHERE id = ?",
        ).forEach { sql -> assertThrows<DataIntegrityViolationException>(sql) { jdbc.update(sql, debit.id) } }
        // An invoice DEBITING announced as a transfer, PAID without date, SETTLEMENT_FAILED without reason.
        listOf(
            "UPDATE billing_invoices SET announced_settlement = 'TRANSFER' WHERE id = ?",
            "UPDATE billing_invoices SET status = 'PAID', paid_at = NULL WHERE id = ?",
            "UPDATE billing_invoices SET status = 'SETTLEMENT_FAILED', settlement_problem = NULL WHERE id = ?",
            "UPDATE billing_invoices SET settlement_problem = 'LATE' WHERE id = ?",
        ).forEach { sql -> assertThrows<DataIntegrityViolationException>(sql) { jdbc.update(sql, invoice.id) } }

        // Reminders: one row per association and date, one claim at a time, sent once.
        val associationId = invoice.associationId
        assertEquals(1, reminderRepository.insertIfAbsent(associationId, collectionDate, now))
        assertEquals(0, reminderRepository.insertIfAbsent(associationId, collectionDate, now))
        assertEquals(1, reminderRepository.claim(associationId, collectionDate, now, now.minusSeconds(600)))
        assertEquals(0, reminderRepository.claim(associationId, collectionDate, now, now.minusSeconds(600)))
        assertEquals(1, reminderRepository.markSent(associationId, collectionDate, now, 1))
        assertEquals(0, reminderRepository.claim(associationId, collectionDate, now.plusSeconds(3600), now.plusSeconds(3000)))

        // The last debit presented never moves back.
        val later = Instant.parse("2027-02-14T23:00:00Z")
        store.applyCollection(debit.id, fake.listDirectDebitCollections("at", debit.qontoSubscriptionId!!, 1).collections.single(), now)
        jdbc.update("UPDATE direct_debit_mandates SET last_debit_presented_at = ? WHERE id = ?", java.sql.Timestamp.from(later), mandate.id)
        fake.settleCollection(fake.listDirectDebitCollections("at", debit.qontoSubscriptionId!!, 1).collections.single().id, "on_hold")
        follower().follow(debitRepository.findById(debit.id).get(), "at")
        assertEquals(later, mandateRepository.findById(mandate.id!!).get().lastDebitPresentedAt)
    }
}
