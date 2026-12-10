package org.commonlink.repository

import com.fasterxml.jackson.databind.ObjectMapper
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import org.commonlink.config.BillingProperties
import org.commonlink.config.QontoProperties
import org.commonlink.config.SepaCreditorProperties
import org.commonlink.entity.AssociationProfile
import org.commonlink.entity.BillingInvoiceIssueProblem
import org.commonlink.entity.BillingInvoiceSendChannel
import org.commonlink.entity.BillingInvoiceSettlement
import org.commonlink.entity.BillingInvoiceStatus
import org.commonlink.entity.Campaign
import org.commonlink.entity.CampaignStatus
import org.commonlink.entity.DonorProfile
import org.commonlink.exception.QontoUnavailableException
import org.commonlink.service.BillingQontoContext
import org.commonlink.service.EmailService
import org.commonlink.service.FakeQontoGateway
import org.commonlink.service.MonthlyInvoiceDeliverer
import org.commonlink.service.MonthlyInvoiceDeliveryOutcome
import org.commonlink.service.MonthlyInvoiceEmail
import org.commonlink.service.MonthlyInvoiceIssueOutcome
import org.commonlink.service.MonthlyInvoiceIssueService
import org.commonlink.service.MonthlyInvoiceIssueStore
import org.commonlink.service.MonthlyInvoiceWriter
import org.commonlink.service.QontoBankAccount
import org.commonlink.service.QontoBillingClientService
import org.commonlink.service.QontoClientDraft
import org.commonlink.service.QontoGateway
import org.commonlink.service.QontoInvoice
import org.commonlink.service.QontoInvoiceDraft
import org.commonlink.service.QontoTokenManager
import org.commonlink.service.TechnicalAlertKind
import org.commonlink.service.TechnicalAlertService
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.jdbc.core.JdbcTemplate
import java.math.BigDecimal
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.YearMonth
import java.time.ZoneOffset
import java.util.UUID

/**
 * The issue pass of billing sprint F4 on a real PostgreSQL (V117), in demo mode: a real [FakeQontoGateway], the real
 * [MonthlyInvoiceWriter] and [MonthlyInvoiceIssueStore] (their transactions apply), e-mail and alerts mocked, the token
 * manager mocked (no Qonto connection row in this database). The services are built here, around those beans, so that
 * the shared Spring context keeps its own.
 *
 * - An invoice of two lines whose late line cites the previous month's invoice waits until that one is numbered, then is
 *   issued citing its number; the first one goes all the way to `SENT` (PDF stored, e-mail with the PDF, transfer
 *   announced without mandate).
 * - A creation whose answer is lost stays `ISSUING`; once its lease ends, the search adopts the invoice Qonto made:
 *   **one** invoice at Qonto.
 * - An e-mail that leaves on the 6th (Paris) for an invoice due on the 15th announces the 15th of the next month: the
 *   announced date is stored (V118), the printed due date kept, the move alerted once.
 *
 * Driven invoice by invoice ([MonthlyInvoiceIssueService.issueOne], [MonthlyInvoiceDeliverer.deliver]), never the whole
 * pass: the container is shared with the other [RealPostgresTest] classes. Months in 2002, rows deleted after each test.
 */
class MonthlyInvoiceIssuePostgresTest : RealPostgresTest() {

    @Autowired private lateinit var userRepository: UserRepository
    @Autowired private lateinit var associationProfileRepository: AssociationProfileRepository
    @Autowired private lateinit var registryCheckRepository: AssociationRegistryCheckRepository
    @Autowired private lateinit var campaignRepository: CampaignRepository
    @Autowired private lateinit var donorProfileRepository: DonorProfileRepository
    @Autowired private lateinit var donationRepository: DonationRepository
    @Autowired private lateinit var invoiceRepository: BillingInvoiceRepository
    @Autowired private lateinit var lineRepository: BillingInvoiceLineRepository
    @Autowired private lateinit var documentRepository: BillingInvoiceDocumentRepository
    @Autowired private lateinit var mandateRepository: DirectDebitMandateRepository
    @Autowired private lateinit var writer: MonthlyInvoiceWriter
    @Autowired private lateinit var store: MonthlyInvoiceIssueStore
    @Autowired private lateinit var creditor: SepaCreditorProperties
    @Autowired private lateinit var jdbc: JdbcTemplate

    private val february = YearMonth.of(2002, 2)
    private val march = YearMonth.of(2002, 3)

    /** 1 April 2002, 02:30 in Paris. */
    private var now = Instant.parse("2002-04-01T00:30:00Z")

    private val fake = FakeQontoGateway(
        QontoProperties(mock = true, redirectUri = "https://localhost:8080/api/public/webhooks/qonto"),
        ObjectMapper().findAndRegisterModules(),
    )
    private val drafts = mutableListOf<QontoInvoiceDraft>()

    /** Set to lose the answer of the next creation (Qonto made the invoice, CommonLink never heard back). */
    private var loseNextCreationAnswer = false

    private val gateway = object : QontoGateway by fake {
        override fun createInvoice(accessToken: String, draft: QontoInvoiceDraft): QontoInvoice {
            drafts += draft
            val created = fake.createInvoice(accessToken, draft)
            if (loseNextCreationAnswer) {
                loseNextCreationAnswer = false
                throw QontoUnavailableException("POST /v2/client_invoices", 504)
            }
            return created
        }
    }
    private val emails = mutableListOf<MonthlyInvoiceEmail>()
    private val emailService = mockk<EmailService>().also { every { it.sendMonthlyInvoice(any()) } answers { emails += firstArg<MonthlyInvoiceEmail>() } }
    private val alerts = mockk<TechnicalAlertService>(relaxed = true)
    private val tokenManager = mockk<QontoTokenManager>().also { every { it.getValidAccessToken() } returns "at" }
    private val account: QontoBankAccount get() = fake.findSettlementAccount("at", "")!!

    private fun clocks(at: Instant) {
        now = at
        fake.clock = Clock.fixed(at, ZoneOffset.UTC)
    }

    private fun services(): Pair<MonthlyInvoiceIssueService, MonthlyInvoiceDeliverer> {
        val properties = BillingProperties(invoiceIssue = BillingProperties.InvoiceIssue(enabled = true, eInvoicingEnabled = true))
        val clientService = QontoBillingClientService(associationProfileRepository, registryCheckRepository, tokenManager, gateway, mockk(relaxed = true))
        val deliverer = MonthlyInvoiceDeliverer(
            invoiceRepository, documentRepository, associationProfileRepository, mandateRepository, store, gateway, emailService,
            alerts, properties, creditor, "http://localhost:3000",
        ).also { it.clock = Clock.fixed(now, ZoneOffset.UTC) }
        val service = MonthlyInvoiceIssueService(
            invoiceRepository, lineRepository, associationProfileRepository, store, clientService,
            BillingQontoContext(tokenManager, gateway, alerts, QontoProperties(mock = true)), gateway, deliverer, alerts, properties,
        ).also { it.clock = Clock.fixed(now, ZoneOffset.UTC) }
        return service to deliverer
    }

    @AfterEach
    fun cleanUp() {
        jdbc.update("DELETE FROM billing_invoice_documents")
        jdbc.update("DELETE FROM billing_invoice_donations")
        jdbc.update("DELETE FROM billing_invoice_lines")
        jdbc.update("DELETE FROM billing_invoices")
        jdbc.update(
            """
            DELETE FROM donations WHERE campaign_id IN (
                SELECT c.id FROM campaigns c JOIN association_profiles a ON a.id = c.association_id
                WHERE a.identifier = 'F4PG-TEST')
            """
        )
        jdbc.update("DELETE FROM campaigns WHERE association_id IN (SELECT id FROM association_profiles WHERE identifier = 'F4PG-TEST')")
        jdbc.update("DELETE FROM donor_profiles WHERE user_id IN (SELECT id FROM users WHERE email LIKE 'f4pg-%@example.com')")
        jdbc.update("DELETE FROM association_profiles WHERE identifier = 'F4PG-TEST'")
        jdbc.update("DELETE FROM users WHERE email LIKE 'f4pg-%@example.com'")
    }

    /** An association with a complete address, a contact e-mail and a client in the demo Qonto (no SIREN: by e-mail). */
    private fun association(): AssociationProfile {
        val user = userRepository.save(TestFixtures.associationUser(email = "f4pg-${UUID.randomUUID()}@example.com"))
        val profile = TestFixtures.associationProfile(user, identifier = "F4PG-TEST").apply {
            addressLine1 = "42 RUE DE CLICHY"
            qontoClientId = fake.createClient("at", QontoClientDraft(name, contactEmail, null)).id
        }
        return associationProfileRepository.save(profile)
    }

    private fun campaignOf(association: AssociationProfile): Campaign =
        campaignRepository.save(TestFixtures.campaign(association, status = CampaignStatus.LIVE))

    private fun donor(): DonorProfile {
        val user = userRepository.save(TestFixtures.donorUser(email = "f4pg-${UUID.randomUUID()}@example.com"))
        return donorProfileRepository.save(TestFixtures.donorProfile(user))
    }

    private fun donation(donor: DonorProfile, campaign: Campaign, amount: String, at: String) {
        donationRepository.save(TestFixtures.donation(donor, campaign, amount = BigDecimal(amount), confirmedAt = Instant.parse(at)))
    }

    @Test
    fun `cited invoice first - the citing one waits, then is issued with its number - the first goes to SENT with its PDF`() {
        clocks(Instant.parse("2002-04-01T00:30:00Z"))
        val association = association()
        val donor = donor()
        val campaign = campaignOf(association)
        donation(donor, campaign, "10.00", "2002-02-10T10:00:00Z")
        writer.writeFor(association.id!!, february, Instant.parse("2002-03-01T00:30:00Z"))
        donation(donor, campaign, "12.00", "2002-02-20T10:00:00Z")
        donation(donor, campaign, "1000.00", "2002-03-10T10:00:00Z")
        writer.writeFor(association.id!!, march, Instant.parse("2002-04-01T00:10:00Z"))
        val februaryInvoice = invoiceRepository.findByAssociationIdAndPeriodMonth(association.id!!, february)!!
        val marchInvoice = invoiceRepository.findByAssociationIdAndPeriodMonth(association.id!!, march)!!
        val (service, deliverer) = services()

        assertEquals(MonthlyInvoiceIssueOutcome.WAITING, service.issueOne(marchInvoice.id, "at", account))
        val waiting = invoiceRepository.findById(marchInvoice.id).get()
        assertEquals(BillingInvoiceStatus.CALCULATED, waiting.status)
        assertEquals(BillingInvoiceIssueProblem.REFERENCED_INVOICE_NOT_ISSUED, waiting.issueProblem)

        assertEquals(MonthlyInvoiceIssueOutcome.ISSUED, service.issueOne(februaryInvoice.id, "at", account))
        assertEquals(MonthlyInvoiceIssueOutcome.ISSUED, service.issueOne(marchInvoice.id, "at", account))

        val feb = invoiceRepository.findById(februaryInvoice.id).get()
        val mar = invoiceRepository.findById(marchInvoice.id).get()
        assertEquals(BillingInvoiceStatus.ISSUED, mar.status)
        assertNull(mar.issueProblem)
        assertNull(mar.claimedAt)
        assertEquals(LocalDate.of(2002, 4, 1), mar.issueDate)
        assertEquals(LocalDate.of(2002, 4, 15), mar.dueDate)
        assertEquals(now, mar.issueRequestedAt)
        assertEquals(now, mar.issuedAt)
        val marchDraft = drafts.last()
        assertEquals(2, marchDraft.items.size)
        assertEquals(
            "Dons encaissés en février 2002 non inclus dans la facture n° ${feb.qontoInvoiceNumber} (base : 12,00 €)",
            marchDraft.items[0].description,
        )
        assertEquals(LocalDate.of(2002, 3, 1), marchDraft.performanceStart)
        assertEquals(LocalDate.of(2002, 3, 31), marchDraft.performanceEnd)
        assertEquals(2, fake.invoiceCount(association.qontoClientId!!))

        assertEquals(MonthlyInvoiceDeliveryOutcome.SENT_BY_EMAIL, deliverer.deliver(februaryInvoice.id, "at", account))
        val sent = invoiceRepository.findById(februaryInvoice.id).get()
        assertEquals(BillingInvoiceStatus.SENT, sent.status)
        assertEquals(now, sent.sentAt)
        assertEquals(BillingInvoiceSendChannel.EMAIL, sent.sentChannel)
        assertEquals(BillingInvoiceSettlement.TRANSFER, sent.announcedSettlement)
        assertEquals(LocalDate.of(2002, 4, 15), sent.announcedSettlementDate, "sent on the 1st: the due date")
        assertNull(sent.claimedAt)
        val document = documentRepository.findById(februaryInvoice.id).get()
        assertEquals("facture-${sent.qontoInvoiceNumber}.pdf", document.fileName)
        val email = emails.single()
        assertEquals(sent.qontoInvoiceNumber, email.invoiceNumber)
        assertEquals(association.contactEmail, email.recipient)
        assertArrayEquals(document.pdfBytes, email.pdfBytes)
        assertEquals(FakeQontoGateway.DEMO_SETTLEMENT_IBAN, email.creditorIban)
        assertEquals(LocalDate.of(2002, 4, 15), email.settlementDate)
        assertEquals(MonthlyInvoiceDeliveryOutcome.SKIPPED, deliverer.deliver(februaryInvoice.id, "at", account), "SENT once")
    }

    @Test
    fun `answer lost after a successful creation - stays ISSUING, then adopted after the lease - one invoice at Qonto`() {
        clocks(Instant.parse("2002-04-01T00:30:00Z"))
        val association = association()
        donation(donor(), campaignOf(association), "100.00", "2002-03-10T10:00:00Z")
        writer.writeFor(association.id!!, march, Instant.parse("2002-04-01T00:10:00Z"))
        val invoice = invoiceRepository.findByAssociationIdAndPeriodMonth(association.id!!, march)!!

        loseNextCreationAnswer = true
        assertEquals(MonthlyInvoiceIssueOutcome.UNCERTAIN, services().first.issueOne(invoice.id, "at", account))
        val uncertain = invoiceRepository.findById(invoice.id).get()
        assertEquals(BillingInvoiceStatus.ISSUING, uncertain.status)
        assertEquals(now, uncertain.claimedAt)
        assertNull(uncertain.qontoInvoiceId)

        clocks(now.plusSeconds(300))
        assertEquals(MonthlyInvoiceIssueOutcome.SKIPPED, services().first.issueOne(invoice.id, "at", account), "lease not ended")

        clocks(Instant.parse("2002-04-01T00:41:00Z"))
        assertEquals(MonthlyInvoiceIssueOutcome.ISSUED, services().first.issueOne(invoice.id, "at", account))

        val issued = invoiceRepository.findById(invoice.id).get()
        assertEquals(BillingInvoiceStatus.ISSUED, issued.status)
        assertNotNull(issued.qontoInvoiceNumber)
        assertEquals(1, fake.invoiceCount(association.qontoClientId!!), "the search adopted it: never created twice")
        assertEquals(1, drafts.size)
        assertTrue(issued.totalAmount.compareTo(BigDecimal("9.60")) == 0)
    }

    @Test
    fun `e-mail leaving on the 6th in Paris - the 15th of the next month announced and stored, due date kept, alerted once`() {
        clocks(Instant.parse("2002-04-01T00:30:00Z"))
        val association = association()
        donation(donor(), campaignOf(association), "100.00", "2002-03-10T10:00:00Z")
        writer.writeFor(association.id!!, march, Instant.parse("2002-04-01T00:10:00Z"))
        val invoice = invoiceRepository.findByAssociationIdAndPeriodMonth(association.id!!, march)!!
        assertEquals(MonthlyInvoiceIssueOutcome.ISSUED, services().first.issueOne(invoice.id, "at", account))

        // 5 April 2002, 23:30 UTC = 6 April, 01:30 in Paris (summer time): 9 days before the 15th.
        clocks(Instant.parse("2002-04-05T23:30:00Z"))
        assertEquals(MonthlyInvoiceDeliveryOutcome.SENT_BY_EMAIL, services().second.deliver(invoice.id, "at", account))

        val sent = invoiceRepository.findById(invoice.id).get()
        assertEquals(BillingInvoiceStatus.SENT, sent.status)
        assertEquals(LocalDate.of(2002, 4, 15), sent.dueDate)
        assertEquals(LocalDate.of(2002, 5, 15), sent.announcedSettlementDate)
        assertEquals(LocalDate.of(2002, 5, 15), emails.single().settlementDate)
        assertEquals(LocalDate.of(2002, 4, 15), emails.single().dueDate)
        verify(exactly = 1) { alerts.reportForSubject(TechnicalAlertKind.BILLING_INVOICE_SETTLEMENT_POSTPONED, any(), any()) }
    }
}
