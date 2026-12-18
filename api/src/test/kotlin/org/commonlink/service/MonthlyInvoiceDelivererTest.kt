package org.commonlink.service

import io.mockk.every
import io.mockk.mockk
import io.mockk.slot
import io.mockk.verify
import io.mockk.verifyOrder
import org.commonlink.config.BillingProperties
import org.commonlink.config.SepaCreditorProperties
import org.commonlink.entity.AssociationProfile
import org.commonlink.entity.BillingInvoice
import org.commonlink.entity.BillingInvoiceDocument
import org.commonlink.entity.BillingInvoiceIssueProblem
import org.commonlink.entity.BillingInvoiceSendChannel
import org.commonlink.entity.BillingInvoiceSettlement
import org.commonlink.entity.BillingInvoiceStatus
import org.commonlink.entity.DirectDebitMandate
import org.commonlink.entity.DirectDebitMandateStatus
import org.commonlink.exception.QontoApiErrors
import org.commonlink.exception.QontoRequestRefusedException
import org.commonlink.exception.QontoUnavailableException
import org.commonlink.repository.AssociationProfileRepository
import org.commonlink.repository.BillingInvoiceDocumentRepository
import org.commonlink.repository.BillingInvoiceRepository
import org.commonlink.repository.DirectDebitMandateRepository
import org.commonlink.repository.TestFixtures
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import java.math.BigDecimal
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.YearMonth
import java.time.ZoneOffset
import java.util.Optional
import java.util.UUID

/**
 * [MonthlyInvoiceDeliverer], step B of the issue pass (billing sprint F4, plan F4.3), every collaborator mocked: the PDF
 * awaited then stored once, the channel (e-invoicing when reachable, its refusal falling back to the PDF, the switch),
 * what the e-mail announces (direct debit with RUM, ICS and masked account, or transfer with our IBAN), the e-mail
 * failure retried at the next pass, and the columns of `SENT`. The announced date (Klem's decision of 09/12): the due
 * date while the e-mail leaves 10 days before it (Paris day), otherwise the next 15th, stored and alerted once; an
 * invoice still waiting for its PDF or for Qonto 24 hours after its issue is recorded `QONTO_DELAYED` and alerted once.
 */
class MonthlyInvoiceDelivererTest {

    private val invoiceRepository = mockk<BillingInvoiceRepository>()
    private val documentRepository = mockk<BillingInvoiceDocumentRepository>()
    private val profileRepository = mockk<AssociationProfileRepository>()
    private val mandateRepository = mockk<DirectDebitMandateRepository>()
    private val store = mockk<MonthlyInvoiceIssueStore>(relaxed = true)
    private val gateway = mockk<QontoGateway>()
    private val emailService = mockk<EmailService>()
    private val alerts = mockk<TechnicalAlertService>(relaxed = true)

    private val now = Instant.parse("2027-01-01T01:00:00Z")
    private val associationId = UUID.randomUUID()
    private val ourIban = "FR7616958000010000000000140"
    private val account = QontoBankAccount("ba-1", ourIban, "QNTOFRP1XXX", "EUR", "active", main = true, external = false)
    private val pdf = byteArrayOf(37, 80, 68, 70, 45)

    private lateinit var profile: AssociationProfile
    private lateinit var invoice: BillingInvoice

    private fun deliverer(eInvoicing: Boolean = true, at: Instant = now) = MonthlyInvoiceDeliverer(
        invoiceRepository, documentRepository, profileRepository, mandateRepository, store, gateway, emailService, alerts,
        BillingProperties(invoiceIssue = BillingProperties.InvoiceIssue(enabled = true, eInvoicingEnabled = eInvoicing, invoicesPagePath = "/fr/dashboard/association/billing")),
        SepaCreditorProperties("CommonLink SAS", "1047 Chemin des Impiniers, 06220 Vallauris", "FR77ZZZ8B4614", "RCS Antibes"),
        "https://app.example/",
    ).also { it.clock = Clock.fixed(at, ZoneOffset.UTC) }

    private fun approvedMandate() = DirectDebitMandate(
        associationId = associationId, status = DirectDebitMandateStatus.APPROVED, uniqueMandateReference = "01M908RXWQY8Z6F7X5V9H5W0SC",
        iban = "FR7630006000011234567890189", requestedBy = UUID.randomUUID(), requestedByEmail = "s@asso.example",
        signerName = "Marie", signerRole = "Trésorière", authorised = true, requestedAt = now, requestedIp = "127.0.0.1",
        createdAt = now, updatedAt = now,
    )

    @BeforeEach
    fun setUp() {
        profile = TestFixtures.associationProfile(TestFixtures.associationUser(), name = "Les Restos").apply { qontoClientId = "cl-1" }
        invoice = BillingInvoice(
            id = UUID.randomUUID(), associationId = associationId, periodMonth = YearMonth.of(2026, 12),
            baseAmount = BigDecimal("1000.00"), feeRate = BigDecimal("0.0800"), netAmount = BigDecimal("80.00"),
            vatRate = BigDecimal("0.2000"), vatAmount = BigDecimal("16.00"), totalAmount = BigDecimal("96.00"),
            status = BillingInvoiceStatus.ISSUED, qontoInvoiceId = "qi-1", qontoInvoiceNumber = "F-2027-001",
            issueDate = LocalDate.of(2027, 1, 1), dueDate = LocalDate.of(2027, 1, 15), issuedAt = now, createdAt = now,
            updatedAt = now,
        )
        every { store.claimForSending(any(), any(), any()) } returns true
        every { store.markSent(any(), any(), any(), any(), any()) } returns true
        every { store.recordProblem(any(), any(), any(), any()) } returns true
        every { invoiceRepository.findById(invoice.id) } returns Optional.of(invoice)
        every { profileRepository.findById(associationId) } returns Optional.of(profile)
        every { documentRepository.existsById(invoice.id) } returns true
        every { documentRepository.findById(invoice.id) } returns Optional.of(BillingInvoiceDocument(invoice.id, "facture-F-2027-001.pdf", pdf, now))
        every { mandateRepository.findFirstByAssociationIdAndStatusIn(associationId, listOf(DirectDebitMandateStatus.APPROVED)) } returns approvedMandate()
        every { gateway.getClient("at", "cl-1") } returns QontoClientInfo("cl-1", false)
        every { emailService.sendMonthlyInvoice(any()) } returns Unit
    }

    @Test
    fun `claim lost - nothing read, nothing sent`() {
        every { store.claimForSending(any(), any(), any()) } returns false

        assertEquals(MonthlyInvoiceDeliveryOutcome.SKIPPED, deliverer().deliver(invoice.id, "at", account))
        verify(exactly = 0) { emailService.sendMonthlyInvoice(any()) }
    }

    @Test
    fun `PDF not generated yet - stays ISSUED, lease released, no alert, nothing sent`() {
        every { documentRepository.existsById(invoice.id) } returns false
        every { gateway.getInvoice("at", "qi-1") } returns qonto(attachmentId = null)

        assertEquals(MonthlyInvoiceDeliveryOutcome.PDF_PENDING, deliverer().deliver(invoice.id, "at", account))
        verify { store.releaseClaim(invoice.id, BillingInvoiceStatus.ISSUED, now) }
        verify(exactly = 0) { store.storePdf(any(), any(), any(), any()) }
        verify(exactly = 0) { emailService.sendMonthlyInvoice(any()) }
        verify(exactly = 0) { alerts.reportForSubject(any(), any(), any()) }
    }

    @Test
    fun `PDF generated - read at Qonto, stored once under its number, then the e-mail`() {
        every { documentRepository.existsById(invoice.id) } returns false
        every { gateway.getInvoice("at", "qi-1") } returns qonto(attachmentId = "att-1")
        val attachment = QontoAttachment("att-1", "F-2027-001.pdf", "application/pdf", "https://storage.example/x")
        every { gateway.getAttachment("at", "att-1") } returns attachment
        every { gateway.downloadAttachment(attachment) } returns pdf

        assertEquals(MonthlyInvoiceDeliveryOutcome.SENT_BY_EMAIL, deliverer().deliver(invoice.id, "at", account))
        verifyOrder {
            store.storePdf(invoice.id, "facture-F-2027-001.pdf", pdf, now)
            emailService.sendMonthlyInvoice(any())
            store.markSent(invoice.id, now, BillingInvoiceSendChannel.EMAIL, BillingInvoiceSettlement.DIRECT_DEBIT, LocalDate.of(2027, 1, 15))
        }
    }

    @Test
    fun `reachable client - sent by e-invoice, then our e-mail without PDF`() {
        every { gateway.getClient("at", "cl-1") } returns QontoClientInfo("cl-1", true)
        every { gateway.sendInvoiceByEInvoice("at", "qi-1") } returns Unit
        val email = slot<MonthlyInvoiceEmail>()
        every { emailService.sendMonthlyInvoice(capture(email)) } returns Unit

        assertEquals(MonthlyInvoiceDeliveryOutcome.SENT_BY_E_INVOICE, deliverer().deliver(invoice.id, "at", account))
        verifyOrder {
            gateway.sendInvoiceByEInvoice("at", "qi-1")
            emailService.sendMonthlyInvoice(any())
            store.markSent(invoice.id, now, BillingInvoiceSendChannel.E_INVOICE, BillingInvoiceSettlement.DIRECT_DEBIT, LocalDate.of(2027, 1, 15))
        }
        assertEquals(BillingInvoiceSendChannel.E_INVOICE, email.captured.channel)
        assertNull(email.captured.pdfBytes)
        // Billing sprint F8: the link to the Billing screen, on the front URL without a doubled slash.
        assertEquals("https://app.example/fr/dashboard/association/billing", email.captured.invoicesPageUrl)
    }

    @Test
    fun `e-invoicing refused (403) - the PDF by e-mail, one alert of its own kind`() {
        every { gateway.getClient("at", "cl-1") } returns QontoClientInfo("cl-1", true)
        every { gateway.sendInvoiceByEInvoice("at", "qi-1") } throws
            QontoRequestRefusedException("POST", 403, QontoApiErrors.INSUFFICIENT_PERMISSIONS)
        val email = slot<MonthlyInvoiceEmail>()
        every { emailService.sendMonthlyInvoice(capture(email)) } returns Unit

        assertEquals(MonthlyInvoiceDeliveryOutcome.SENT_BY_EMAIL, deliverer().deliver(invoice.id, "at", account))
        assertArrayEquals(pdf, email.captured.pdfBytes)
        verify(exactly = 1) { alerts.reportForSubject(TechnicalAlertKind.QONTO_E_INVOICE_SEND_REFUSED, "organisation Qonto de CommonLink", any()) }
        verify { store.markSent(invoice.id, now, BillingInvoiceSendChannel.EMAIL, BillingInvoiceSettlement.DIRECT_DEBIT, LocalDate.of(2027, 1, 15)) }
    }

    @Test
    fun `Qonto unavailable for the client or the e-invoicing - stays ISSUED, lease released, nothing sent`() {
        every { gateway.getClient("at", "cl-1") } throws QontoUnavailableException("GET", 503)
        assertEquals(MonthlyInvoiceDeliveryOutcome.RETRY_LATER, deliverer().deliver(invoice.id, "at", account))

        every { gateway.getClient("at", "cl-1") } returns QontoClientInfo("cl-1", true)
        every { gateway.sendInvoiceByEInvoice("at", "qi-1") } throws QontoUnavailableException("POST", 502)
        assertEquals(MonthlyInvoiceDeliveryOutcome.RETRY_LATER, deliverer().deliver(invoice.id, "at", account))

        verify(exactly = 2) { store.releaseClaim(invoice.id, BillingInvoiceStatus.ISSUED, now) }
        verify(exactly = 0) { emailService.sendMonthlyInvoice(any()) }
        verify(exactly = 0) { store.markSent(any(), any(), any(), any(), any()) }
    }

    @Test
    fun `unreachable client, or e-invoicing switched off - the PDF by e-mail, and no client read when off`() {
        assertEquals(MonthlyInvoiceDeliveryOutcome.SENT_BY_EMAIL, deliverer().deliver(invoice.id, "at", account))
        verify(exactly = 1) { gateway.getClient("at", "cl-1") }
        verify(exactly = 0) { gateway.sendInvoiceByEInvoice(any(), any()) }

        assertEquals(MonthlyInvoiceDeliveryOutcome.SENT_BY_EMAIL, deliverer(eInvoicing = false).deliver(invoice.id, "at", account))
        verify(exactly = 1) { gateway.getClient(any(), any()) }
    }

    @Test
    fun `approved mandate - direct debit block - RUM, ICS, masked account, never our IBAN, link from the configured path`() {
        val email = slot<MonthlyInvoiceEmail>()
        every { emailService.sendMonthlyInvoice(capture(email)) } returns Unit

        deliverer().deliver(invoice.id, "at", account)

        with(email.captured) {
            assertEquals(profile.contactEmail, recipient)
            assertEquals("F-2027-001", invoiceNumber)
            assertEquals(YearMonth.of(2026, 12), billedMonth)
            assertEquals(BigDecimal("1000.00"), baseAmount)
            assertEquals(BigDecimal("0.0800"), feeRate)
            assertEquals(BigDecimal("96.00"), totalAmount)
            assertEquals(LocalDate.of(2027, 1, 15), dueDate)
            assertEquals(LocalDate.of(2027, 1, 15), settlementDate, "sent on the 1st: the due date is announced")
            assertEquals(BillingInvoiceSettlement.DIRECT_DEBIT, settlement)
            assertEquals("01M908RXWQY8Z6F7X5V9H5W0SC", uniqueMandateReference)
            assertEquals("FR76 •••• •••• •••• •••• 0189", maskedIban)
            assertEquals("FR77ZZZ8B4614", creditorIcs)
            assertNull(creditorIban)
            assertEquals("facture-F-2027-001.pdf", pdfFileName)
        }
    }

    @Test
    fun `no approved mandate - transfer block with our IBAN and BIC`() {
        every { mandateRepository.findFirstByAssociationIdAndStatusIn(associationId, listOf(DirectDebitMandateStatus.APPROVED)) } returns null
        val email = slot<MonthlyInvoiceEmail>()
        every { emailService.sendMonthlyInvoice(capture(email)) } returns Unit

        deliverer().deliver(invoice.id, "at", account)

        assertEquals(BillingInvoiceSettlement.TRANSFER, email.captured.settlement)
        assertEquals(ourIban, email.captured.creditorIban)
        assertEquals("QNTOFRP1XXX", email.captured.creditorBic)
        assertNull(email.captured.uniqueMandateReference)
        assertNull(email.captured.maskedIban)
        verify { store.markSent(invoice.id, now, BillingInvoiceSendChannel.EMAIL, BillingInvoiceSettlement.TRANSFER, LocalDate.of(2027, 1, 15)) }
    }

    @Test
    fun `no contact e-mail - NO_CONTACT_EMAIL recorded on the ISSUED invoice, alert, nothing sent`() {
        profile.contactEmail = null

        assertEquals(MonthlyInvoiceDeliveryOutcome.WAITING, deliverer().deliver(invoice.id, "at", account))
        verify { store.recordProblem(invoice.id, BillingInvoiceStatus.ISSUED, BillingInvoiceIssueProblem.NO_CONTACT_EMAIL, now) }
        verify(exactly = 1) { alerts.reportForSubject(TechnicalAlertKind.BILLING_INVOICE_WAITING, any(), any()) }
        verify(exactly = 0) { emailService.sendMonthlyInvoice(any()) }
    }

    @Test
    fun `e-mail failure - EMAIL_FAILED recorded, not SENT, then sent at the next pass`() {
        every { emailService.sendMonthlyInvoice(any()) } throws IllegalStateException("smtp down") andThen Unit

        assertEquals(MonthlyInvoiceDeliveryOutcome.WAITING, deliverer().deliver(invoice.id, "at", account))
        verify { store.recordProblem(invoice.id, BillingInvoiceStatus.ISSUED, BillingInvoiceIssueProblem.EMAIL_FAILED, now) }
        verify(exactly = 0) { store.markSent(any(), any(), any(), any(), any()) }

        assertEquals(MonthlyInvoiceDeliveryOutcome.SENT_BY_EMAIL, deliverer().deliver(invoice.id, "at", account))
        verify(exactly = 1) { store.markSent(invoice.id, now, BillingInvoiceSendChannel.EMAIL, BillingInvoiceSettlement.DIRECT_DEBIT, LocalDate.of(2027, 1, 15)) }
    }

    // ── Announced date (R2, Klem's decision of 09/12: « Reporter au 15 suivant ») ──────────────────────────────────────

    @Test
    fun `e-mail leaving on the 5th in Paris - the due date of the 15th is kept, no alert`() {
        val email = slot<MonthlyInvoiceEmail>()
        every { emailService.sendMonthlyInvoice(capture(email)) } returns Unit

        deliverer(at = Instant.parse("2027-01-05T22:59:00Z")).deliver(invoice.id, "at", account)

        assertEquals(LocalDate.of(2027, 1, 15), email.captured.settlementDate)
        assertFalse(email.captured.settlementMoved)
        verify { store.markSent(invoice.id, any(), BillingInvoiceSendChannel.EMAIL, BillingInvoiceSettlement.DIRECT_DEBIT, LocalDate.of(2027, 1, 15)) }
        verify(exactly = 0) { alerts.reportForSubject(TechnicalAlertKind.BILLING_INVOICE_SETTLEMENT_POSTPONED, any(), any()) }
    }

    @Test
    fun `e-mail leaving at 23-30 UTC on the 5th, the 6th in Paris - debit moved to the 15th of the next month, stored, alerted once`() {
        val email = slot<MonthlyInvoiceEmail>()
        every { emailService.sendMonthlyInvoice(capture(email)) } returns Unit
        val detail = slot<String>()
        every { alerts.reportForSubject(TechnicalAlertKind.BILLING_INVOICE_SETTLEMENT_POSTPONED, any(), capture(detail)) } returns Unit

        deliverer(at = Instant.parse("2027-01-05T23:30:00Z")).deliver(invoice.id, "at", account)

        with(email.captured) {
            assertEquals(LocalDate.of(2027, 1, 15), dueDate, "the printed due date is kept")
            assertEquals(LocalDate.of(2027, 2, 15), settlementDate)
            assertEquals("Votre facture CommonLink de décembre 2026 : prélèvement de 96,00\u00A0€ le lundi 15 février 2027", subject())
        }
        verify { store.markSent(invoice.id, any(), BillingInvoiceSendChannel.EMAIL, BillingInvoiceSettlement.DIRECT_DEBIT, LocalDate.of(2027, 2, 15)) }
        verify(exactly = 1) { alerts.reportForSubject(TechnicalAlertKind.BILLING_INVOICE_SETTLEMENT_POSTPONED, any(), any()) }
        listOf("facture n° F-2027-001", "parti le 06/01/2027, moins de 10 jours avant l'échéance du 15/01/2027", "prélèvement annoncé le 15/02/2027")
            .forEach { assertTrue(detail.captured.contains(it), "missing: $it\n${detail.captured}") }
    }

    @Test
    fun `transfer, e-mail leaving after the due date - the deadline moves the same way, never a past date`() {
        every { mandateRepository.findFirstByAssociationIdAndStatusIn(associationId, listOf(DirectDebitMandateStatus.APPROVED)) } returns null
        val email = slot<MonthlyInvoiceEmail>()
        every { emailService.sendMonthlyInvoice(capture(email)) } returns Unit
        val detail = slot<String>()
        every { alerts.reportForSubject(TechnicalAlertKind.BILLING_INVOICE_SETTLEMENT_POSTPONED, any(), capture(detail)) } returns Unit
        val sendingDay = LocalDate.of(2027, 1, 20)

        deliverer(at = Instant.parse("2027-01-20T09:00:00Z")).deliver(invoice.id, "at", account)

        assertEquals(BillingInvoiceSettlement.TRANSFER, email.captured.settlement)
        assertEquals(LocalDate.of(2027, 2, 15), email.captured.settlementDate)
        assertFalse(email.captured.settlementDate.isBefore(sendingDay.plusDays(BillingPeriod.MIN_NOTICE_DAYS.toLong())))
        verify { store.markSent(invoice.id, any(), BillingInvoiceSendChannel.EMAIL, BillingInvoiceSettlement.TRANSFER, LocalDate.of(2027, 2, 15)) }
        verify(exactly = 1) { alerts.reportForSubject(TechnicalAlertKind.BILLING_INVOICE_SETTLEMENT_POSTPONED, any(), any()) }
        assertTrue(detail.captured.contains("parti le 20/01/2027, après l'échéance du 15/01/2027"), detail.captured)
        assertTrue(detail.captured.contains("virement demandé au plus tard le 15/02/2027"), detail.captured)
        assertFalse(detail.captured.contains("avant l'échéance"), detail.captured)
    }

    @Test
    fun `e-mail failing on the 5th then sent on the 6th - the date is the one of the actual sending`() {
        every { emailService.sendMonthlyInvoice(any()) } throws IllegalStateException("smtp down") andThen Unit

        assertEquals(MonthlyInvoiceDeliveryOutcome.WAITING, deliverer(at = Instant.parse("2027-01-05T10:00:00Z")).deliver(invoice.id, "at", account))
        assertEquals(MonthlyInvoiceDeliveryOutcome.SENT_BY_EMAIL, deliverer(at = Instant.parse("2027-01-06T10:00:00Z")).deliver(invoice.id, "at", account))

        verify(exactly = 1) { store.markSent(any(), any(), any(), any(), any()) }
        verify { store.markSent(invoice.id, any(), BillingInvoiceSendChannel.EMAIL, BillingInvoiceSettlement.DIRECT_DEBIT, LocalDate.of(2027, 2, 15)) }
    }

    @Test
    fun `SENT not written (another instance moved it) - no move alert`() {
        every { store.markSent(any(), any(), any(), any(), any()) } returns false

        deliverer(at = Instant.parse("2027-01-08T10:00:00Z")).deliver(invoice.id, "at", account)

        verify(exactly = 0) { alerts.reportForSubject(TechnicalAlertKind.BILLING_INVOICE_SETTLEMENT_POSTPONED, any(), any()) }
    }

    // ── Waiting for the PDF or for Qonto more than 24 hours after the issue ──────────────────────────────────────────

    @Test
    fun `PDF still missing 23 hours after the issue - plain wait, no reason, no alert`() {
        every { documentRepository.existsById(invoice.id) } returns false
        every { gateway.getInvoice("at", "qi-1") } returns qonto(attachmentId = null)

        assertEquals(
            MonthlyInvoiceDeliveryOutcome.PDF_PENDING,
            deliverer(at = now.plus(Duration.ofHours(23))).deliver(invoice.id, "at", account),
        )
        verify(exactly = 0) { store.recordProblem(any(), any(), any(), any()) }
        verify(exactly = 0) { alerts.reportForSubject(any(), any(), any()) }
    }

    @Test
    fun `PDF still missing 25 hours after the issue - QONTO_DELAYED recorded, one alert, none while unchanged`() {
        every { documentRepository.existsById(invoice.id) } returns false
        every { gateway.getInvoice("at", "qi-1") } returns qonto(attachmentId = null)
        every { store.recordProblem(any(), any(), any(), any()) } returnsMany listOf(true, false)
        val later = now.plus(Duration.ofHours(25))

        assertEquals(MonthlyInvoiceDeliveryOutcome.WAITING, deliverer(at = later).deliver(invoice.id, "at", account))
        assertEquals(MonthlyInvoiceDeliveryOutcome.WAITING, deliverer(at = later.plusSeconds(900)).deliver(invoice.id, "at", account))

        verify(exactly = 2) { store.recordProblem(invoice.id, BillingInvoiceStatus.ISSUED, BillingInvoiceIssueProblem.QONTO_DELAYED, any()) }
        verify(exactly = 1) { alerts.reportForSubject(TechnicalAlertKind.BILLING_INVOICE_WAITING, any(), any()) }
        verify(exactly = 0) { emailService.sendMonthlyInvoice(any()) }
    }

    @Test
    fun `Qonto unavailable for the client 25 hours after the issue - QONTO_DELAYED recorded and alerted`() {
        every { gateway.getClient("at", "cl-1") } throws QontoUnavailableException("GET", 503)

        assertEquals(
            MonthlyInvoiceDeliveryOutcome.WAITING,
            deliverer(at = now.plus(Duration.ofHours(25))).deliver(invoice.id, "at", account),
        )
        verify { store.recordProblem(invoice.id, BillingInvoiceStatus.ISSUED, BillingInvoiceIssueProblem.QONTO_DELAYED, any()) }
        verify(exactly = 1) { alerts.reportForSubject(TechnicalAlertKind.BILLING_INVOICE_WAITING, any(), any()) }
        verify(exactly = 0) { store.releaseClaim(any(), any(), any()) }
    }

    private fun qonto(attachmentId: String?) = QontoInvoice(
        id = "qi-1", number = "F-2027-001", status = "unpaid", totalAmount = BigDecimal("96.00"), vatAmount = BigDecimal("16.00"),
        issueDate = LocalDate.of(2027, 1, 1), dueDate = LocalDate.of(2027, 1, 15), paidAt = null, attachmentId = attachmentId,
        clientId = "cl-1", paymentIban = ourIban, paymentBic = "QNTOFRP1XXX", performanceStart = LocalDate.of(2026, 12, 1),
        performanceEnd = LocalDate.of(2026, 12, 31),
    )
}
