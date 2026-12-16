package org.commonlink.service

import io.mockk.every
import io.mockk.just
import io.mockk.mockk
import io.mockk.runs
import io.mockk.slot
import io.mockk.verify
import org.commonlink.config.BillingProperties
import org.commonlink.entity.AssociationProfile
import org.commonlink.entity.BillingDebit
import org.commonlink.entity.BillingInvoice
import org.commonlink.entity.BillingInvoiceNotice
import org.commonlink.entity.BillingInvoiceNoticeKind
import org.commonlink.entity.BillingInvoiceSendChannel
import org.commonlink.entity.BillingInvoiceSettlement
import org.commonlink.entity.BillingInvoiceStatus
import org.commonlink.entity.BillingInvoiceTransferReason
import org.commonlink.entity.DirectDebitMandate
import org.commonlink.entity.DirectDebitMandateStatus
import org.commonlink.repository.AssociationProfileRepository
import org.commonlink.repository.BillingDebitRepository
import org.commonlink.repository.BillingInvoiceNoticeRepository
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
 * [BillingNoticeService] (billing sprint F6, plan C), every collaborator mocked: the e-mail of each kind (3, 4, 5, 6 A
 * and B) with its date, fixed before sending, the invoice re-read at Qonto (paid, not payable), the mandate re-read (no
 * mandate in force, signed today), the lease (taken by another instance, released on failure) and the contestation.
 * The transitions themselves ([BillingNoticeStore]) are proven on PostgreSQL in
 * [org.commonlink.repository.BillingDebitPostgresTest].
 */
class BillingNoticeServiceTest {

    private val invoiceRepository = mockk<BillingInvoiceRepository>()
    private val debitRepository = mockk<BillingDebitRepository>()
    private val noticeRepository = mockk<BillingInvoiceNoticeRepository>()
    private val mandateRepository = mockk<DirectDebitMandateRepository>()
    private val profileRepository = mockk<AssociationProfileRepository>()
    private val mandateService = mockk<DirectDebitMandateService>()
    private val debitStore = mockk<BillingDebitStore>(relaxed = true)
    private val store = mockk<BillingNoticeStore>(relaxed = true)
    private val emailService = mockk<EmailService>(relaxed = true)
    private val gateway = mockk<QontoGateway>()
    private val alerts = mockk<TechnicalAlertService>(relaxed = true)

    /** Monday 11/01/2027, 10:00 in Paris. */
    private val now = Instant.parse("2027-01-11T09:00:00Z")
    private val today = LocalDate.of(2027, 1, 11)
    private val associationId = UUID.randomUUID()
    private val account = QontoBankAccount("ba-1", "FR7616958000010000000000140", "QNTOFRP1XXX", "EUR", "active", main = true, external = false)
    private val pass = BillingQontoContext.Pass("token", account)
    private val ttc = BigDecimal("96.00")
    private val profile = mockk<AssociationProfile> {
        every { name } returns "Asso"
        every { contactEmail } returns "contact@asso.example"
    }

    private fun service() = BillingNoticeService(
        invoiceRepository, debitRepository, noticeRepository, mandateRepository, profileRepository, mandateService,
        debitStore, store, emailService, gateway, alerts, BillingProperties(), "https://app.example.org/",
    ).also { it.clock = Clock.fixed(now, ZoneOffset.UTC) }

    private fun invoice(
        status: BillingInvoiceStatus = BillingInvoiceStatus.NOTICE_DUE,
        presentation: Short = 2,
        reason: BillingInvoiceTransferReason? = null,
        month: YearMonth = YearMonth.of(2026, 12),
    ) = BillingInvoice(
        id = UUID.randomUUID(), associationId = associationId, periodMonth = month,
        baseAmount = BigDecimal("1000.00"), feeRate = BigDecimal("0.0800"), netAmount = BigDecimal("80.00"),
        vatRate = BigDecimal("0.2000"), vatAmount = BigDecimal("16.00"), totalAmount = ttc,
        status = status, qontoInvoiceId = "qi-1", qontoInvoiceNumber = "F-2027-001",
        issueDate = LocalDate.of(2027, 1, 1), dueDate = LocalDate.of(2027, 1, 15), sentAt = Instant.parse("2027-01-01T01:00:00Z"),
        sentChannel = BillingInvoiceSendChannel.EMAIL, announcedSettlement = BillingInvoiceSettlement.DIRECT_DEBIT,
        announcedSettlementDate = LocalDate.of(2027, 1, 15), issuedAt = Instant.parse("2027-01-01T00:30:00Z"),
        createdAt = Instant.parse("2027-01-01T00:00:00Z"), updatedAt = Instant.parse("2027-01-01T01:00:00Z"),
        presentation = presentation, transferReason = reason,
    )

    private fun mandate(signedAt: Instant = Instant.parse("2026-12-20T00:00:00Z")) = DirectDebitMandate(
        id = UUID.randomUUID(), associationId = associationId, status = DirectDebitMandateStatus.APPROVED, qontoMandateId = "qm-1",
        qontoClientId = "qc-1", uniqueMandateReference = "RUM-1", signedAt = signedAt, iban = "FR7630006000011234567890189",
        requestedBy = UUID.randomUUID(), requestedByEmail = "x@example.org", signerName = "A B", signerRole = "Président",
        authorised = true, requestedAt = signedAt, requestedIp = "127.0.0.1", createdAt = signedAt, updatedAt = signedAt,
    )

    private fun qontoInvoice(status: String, paidAt: String? = null) = QontoInvoice(
        id = "qi-1", number = "F-2027-001", status = status, totalAmount = ttc, vatAmount = BigDecimal("16.00"),
        issueDate = null, dueDate = null, paidAt = paidAt, attachmentId = null, clientId = "qc-1", paymentIban = null,
        paymentBic = null, performanceStart = null, performanceEnd = null,
    )

    private fun debit(invoice: BillingInvoice, code: String? = "AM04", group: String? = "insufficient_funds") = BillingDebit(
        id = UUID.randomUUID(), invoiceId = invoice.id, mandateId = UUID.randomUUID(), collectionDate = LocalDate.of(2027, 1, 15),
        amount = ttc, reference = "F-2027-001", requestedAt = now, claimedAt = now, createdAt = now, updatedAt = now,
        statusReasonCode = code, statusReasonGroup = group,
    )

    private fun notice(invoice: BillingInvoice, debit: BillingDebit, kind: BillingInvoiceNoticeKind, date: LocalDate? = null) = BillingInvoiceNotice(
        id = UUID.randomUUID(), invoiceId = invoice.id, debitId = debit.id, kind = kind,
        presentation = if (kind == BillingInvoiceNoticeKind.TRANSFER) 3 else invoice.presentation,
        collectionDate = date, createdAt = now, updatedAt = now,
    )

    /** Everything found: the lease taken, the Qonto invoice [qontoStatus], [mandate] approved before and after its re-read. */
    private fun ready(invoice: BillingInvoice, debit: BillingDebit, mandate: DirectDebitMandate? = mandate(), qontoStatus: String = "unpaid") {
        every { store.claim(any(), any(), any()) } returns true
        every { invoiceRepository.findById(invoice.id) } returns Optional.of(invoice)
        every { debitRepository.findById(debit.id) } returns Optional.of(debit)
        every { gateway.getInvoice("token", "qi-1") } returns qontoInvoice(qontoStatus, if (qontoStatus == "paid") "2027-01-08" else null)
        every { mandateRepository.findFirstByAssociationIdAndStatusIn(associationId, listOf(DirectDebitMandateStatus.APPROVED)) } returns mandate
        if (mandate != null) {
            every { mandateService.reRead(mandate.id!!) } returns DirectDebitMandateTransition(mandate.id!!, mandate.status, mandate.status)
        }
        every { profileRepository.findById(associationId) } returns Optional.of(profile)
        every { invoiceRepository.findAnnouncedOn(associationId, any(), invoice.id) } returns emptyList()
        every { store.markSent(any(), any(), any()) } returns true
        every { store.noMandate(any(), any()) } returns true
        every { store.notPayable(any(), any()) } returns true
    }

    @Test
    fun `refused - e-mail 3 on the first business day 10 days ahead, date fixed before sending, invoice SENT`() {
        val invoice = invoice()
        val debit = debit(invoice)
        val notice = notice(invoice, debit, BillingInvoiceNoticeKind.REFUSED)
        ready(invoice, debit)
        val email = slot<DebitNoticeEmail>()
        every { emailService.sendDebitNotice(capture(email)) } just runs

        assertEquals(BillingNoticeOutcome.SENT, service().send(notice, pass))

        val date = LocalDate.of(2027, 1, 21)
        assertEquals(BillingPeriod.representationDateOf(today), date)
        assertEquals(BillingInvoiceNoticeKind.REFUSED, email.captured.kind)
        assertEquals(date, email.captured.collectionDate)
        assertEquals("RUM-1", email.captured.uniqueMandateReference)
        assertFalse(email.captured.maskedIban.contains("1234567890"))
        assertFalse(email.captured.asksForAnotherAccount)
        assertNull(email.captured.invoicesPageUrl)
        verify(ordering = io.mockk.Ordering.ORDERED) {
            store.fixDate(notice.id, date, any())
            emailService.sendDebitNotice(any())
            store.markSent(notice.id, date, any())
        }
    }

    @Test
    fun `refused on a closed account - e-mail 3 asks for another account, a date still ahead is kept`() {
        val invoice = invoice()
        val debit = debit(invoice, code = "AC04", group = "account_closed")
        val kept = LocalDate.of(2027, 1, 25)
        val notice = notice(invoice, debit, BillingInvoiceNoticeKind.REFUSED, date = kept)
        ready(invoice, debit)
        val email = slot<DebitNoticeEmail>()
        every { emailService.sendDebitNotice(capture(email)) } just runs

        assertEquals(BillingNoticeOutcome.SENT, service().send(notice, pass))

        assertTrue(email.captured.asksForAnotherAccount)
        assertEquals(kept, email.captured.collectionDate)
        verify(exactly = 0) { store.fixDate(any(), any(), any()) }
        verify { store.markSent(notice.id, kept, any()) }
    }

    /** A `RETRY` notice of [invoice] without a debit of its own (not created in time, contestation lifted too late). */
    private fun retry(invoice: BillingInvoice) = BillingInvoiceNotice(
        id = UUID.randomUUID(), invoiceId = invoice.id, debitId = null, kind = BillingInvoiceNoticeKind.RETRY,
        presentation = invoice.presentation, createdAt = now, updatedAt = now,
    )

    @Test
    fun `retry on presentation 3 without a debit - the first 15th at least 10 days ahead, no transfer, invoice SENT`() {
        val invoice = invoice(presentation = 3)
        val notice = retry(invoice)
        ready(invoice, debit(invoice))
        val email = slot<DebitNoticeEmail>()
        every { emailService.sendDebitNotice(capture(email)) } just runs

        assertEquals(BillingNoticeOutcome.SENT, service().send(notice, pass))

        val date = BillingPeriod.postponementDateOf(today)
        assertEquals(LocalDate.of(2027, 2, 15), date)
        assertEquals(BillingInvoiceNoticeKind.RETRY, email.captured.kind)
        assertEquals(date, email.captured.collectionDate)
        assertEquals("RUM-1", email.captured.uniqueMandateReference)
        assertFalse(email.captured.asksForAnotherAccount)
        assertNull(email.captured.alongsideMonth)
        assertNull(email.captured.transferDeadline)
        assertNull(email.captured.invoicesPageUrl)
        assertEquals("Facture n° F-2027-001 : prélèvement reporté au lundi 15 février 2027", email.captured.subject())
        verify(ordering = io.mockk.Ordering.ORDERED) {
            store.fixDate(notice.id, date, any())
            emailService.sendDebitNotice(any())
            store.markSent(notice.id, date, any())
        }
        verify(exactly = 0) { debitRepository.findById(any()) }
        // On the 15th, the month invoice debited the same day is looked up (« avec votre facture de … »): none here.
        verify { invoiceRepository.findAnnouncedOn(associationId, date, invoice.id) }
    }

    @Test
    fun `retry without a mandate in force - same check as the other notices, TRANSFER_DUE alerted, no e-mail`() {
        val invoice = invoice(presentation = 1)
        val notice = retry(invoice)
        ready(invoice, debit(invoice), mandate = null)

        assertEquals(BillingNoticeOutcome.CANCELED, service().send(notice, pass))

        verify { store.noMandate(notice.id, any()) }
        verify(exactly = 0) { emailService.sendDebitNotice(any()) }
        verify { alerts.reportForSubject(TechnicalAlertKind.BILLING_DEBIT_NOT_PRESENTED, any(), any()) }
    }

    @Test
    fun `postponed - e-mail 5 on the next 15th 10 days ahead, other invoice of the day, deadline and Billing link`() {
        val invoice = invoice(presentation = 3)
        val debit = debit(invoice)
        val notice = notice(invoice, debit, BillingInvoiceNoticeKind.POSTPONED)
        ready(invoice, debit)
        val date = LocalDate.of(2027, 2, 15)
        val january = invoice(month = YearMonth.of(2027, 1))
        every { invoiceRepository.findAnnouncedOn(associationId, date, invoice.id) } returns listOf(january)
        val email = slot<DebitNoticeEmail>()
        every { emailService.sendDebitNotice(capture(email)) } just runs

        assertEquals(BillingNoticeOutcome.SENT, service().send(notice, pass))

        assertEquals(date, email.captured.collectionDate)
        assertEquals(YearMonth.of(2027, 1), email.captured.alongsideMonth)
        assertEquals(BillingPeriod.transferDeadlineOf(date), email.captured.transferDeadline)
        assertEquals("https://app.example.org" + BillingProperties.InvoiceIssue().invoicesPagePath, email.captured.invoicesPageUrl)
    }

    @Test
    fun `transfer - e-mail 6 with our IBAN and BIC after the postponement failed, no mandate read`() {
        val invoice = invoice(status = BillingInvoiceStatus.TRANSFER_DUE, presentation = 3, reason = BillingInvoiceTransferReason.POSTPONEMENT_FAILED)
        val debit = debit(invoice)
        val notice = notice(invoice, debit, BillingInvoiceNoticeKind.TRANSFER)
        ready(invoice, debit, mandate = null)
        val email = slot<TransferDueEmail>()
        every { emailService.sendTransferDue(capture(email)) } just runs

        assertEquals(BillingNoticeOutcome.SENT, service().send(notice, pass))

        assertEquals(debit.collectionDate, email.captured.failedCollectionDate)
        assertEquals(account.iban, email.captured.creditorIban)
        assertEquals("QNTOFRP1XXX", email.captured.creditorBic)
        assertEquals("F-2027-001", email.captured.invoiceNumber)
        verify { store.markSent(notice.id, null, any()) }
        verify(exactly = 0) { mandateService.reRead(any()) }
    }

    @Test
    fun `paid at Qonto meanwhile - invoice settled by Qonto, no e-mail`() {
        val invoice = invoice()
        val debit = debit(invoice)
        val notice = notice(invoice, debit, BillingInvoiceNoticeKind.REFUSED)
        ready(invoice, debit, qontoStatus = "paid")

        assertEquals(BillingNoticeOutcome.CANCELED, service().send(notice, pass))

        verify { debitStore.markPaidAtQonto(invoice.id, Instant.parse("2027-01-07T23:00:00Z"), any()) }
        verify(exactly = 0) { emailService.sendDebitNotice(any()) }
    }

    @Test
    fun `invoice canceled at Qonto - by hand, alerted, no e-mail`() {
        val invoice = invoice()
        val debit = debit(invoice)
        val notice = notice(invoice, debit, BillingInvoiceNoticeKind.REFUSED)
        ready(invoice, debit, qontoStatus = "canceled")

        assertEquals(BillingNoticeOutcome.CANCELED, service().send(notice, pass))

        verify { store.notPayable(notice.id, any()) }
        verify { alerts.reportForSubject(TechnicalAlertKind.BILLING_DEBIT_NOT_PRESENTED, match { it.contains("QONTO_INVOICE_NOT_PAYABLE") }, any()) }
        verify(exactly = 0) { emailService.sendDebitNotice(any()) }
    }

    @Test
    fun `no mandate in force - TRANSFER_DUE, alerted, no e-mail`() {
        val invoice = invoice()
        val debit = debit(invoice)
        val notice = notice(invoice, debit, BillingInvoiceNoticeKind.REFUNDED)
        ready(invoice, debit, mandate = null)

        assertEquals(BillingNoticeOutcome.CANCELED, service().send(notice, pass))

        verify { store.noMandate(notice.id, any()) }
        verify { alerts.reportForSubject(TechnicalAlertKind.BILLING_DEBIT_NOT_PRESENTED, any(), any()) }
        verify(exactly = 0) { emailService.sendDebitNotice(any()) }
    }

    @Test
    fun `mandate signed today - waits for tomorrow, lease released`() {
        val invoice = invoice()
        val debit = debit(invoice)
        val notice = notice(invoice, debit, BillingInvoiceNoticeKind.REFUSED)
        ready(invoice, debit, mandate = mandate(signedAt = Instant.parse("2027-01-11T00:00:00Z")))

        assertEquals(BillingNoticeOutcome.WAITING, service().send(notice, pass))

        verify { store.release(notice.id, any()) }
        verify(exactly = 0) { emailService.sendDebitNotice(any()) }
        verify(exactly = 0) { store.noMandate(any(), any()) }
    }

    @Test
    fun `invoice no longer waiting for its notice - notice canceled, Qonto not called`() {
        val invoice = invoice(status = BillingInvoiceStatus.PAID)
        val debit = debit(invoice)
        val notice = notice(invoice, debit, BillingInvoiceNoticeKind.REFUSED)
        ready(invoice, debit)

        assertEquals(BillingNoticeOutcome.CANCELED, service().send(notice, pass))

        verify { store.cancel(notice.id, any()) }
        verify(exactly = 0) { gateway.getInvoice(any(), any()) }
    }

    @Test
    fun `contested, or still marked paid by CommonLink at Qonto - waits, Qonto not called`() {
        val contested = invoice().also { it.contestedAt = now }
        val marked = invoice().also { it.qontoMarkedPaidAt = now }
        listOf(contested, marked).forEach { invoice ->
            val debit = debit(invoice)
            val notice = notice(invoice, debit, BillingInvoiceNoticeKind.REFUSED)
            ready(invoice, debit)

            assertEquals(BillingNoticeOutcome.WAITING, service().send(notice, pass))

            verify { store.release(notice.id, any()) }
        }
        verify(exactly = 0) { gateway.getInvoice(any(), any()) }
    }

    @Test
    fun `lease of another instance - nothing read`() {
        val invoice = invoice()
        val notice = notice(invoice, debit(invoice), BillingInvoiceNoticeKind.REFUSED)
        every { store.claim(notice.id, any(), any()) } returns false

        assertEquals(BillingNoticeOutcome.WAITING, service().send(notice, pass))

        verify(exactly = 0) { invoiceRepository.findById(any()) }
    }

    @Test
    fun `e-mail failure - lease released, not marked sent, retried at the next pass`() {
        val invoice = invoice()
        val debit = debit(invoice)
        val notice = notice(invoice, debit, BillingInvoiceNoticeKind.REFUSED)
        ready(invoice, debit)
        every { emailService.sendDebitNotice(any()) } throws IllegalStateException("smtp down")
        every { noticeRepository.findToSend(any()) } returns listOf(notice)

        assertEquals(0, service().sendDue(pass))

        verify { store.release(notice.id, any()) }
        verify(exactly = 0) { store.markSent(any(), any(), any()) }
    }
}
