package org.commonlink.service

import io.mockk.every
import io.mockk.mockk
import io.mockk.slot
import io.mockk.verify
import io.mockk.verifyOrder
import org.commonlink.config.BillingProperties
import org.commonlink.config.QontoProperties
import org.commonlink.entity.AssociationProfile
import org.commonlink.entity.BillingInvoice
import org.commonlink.entity.BillingInvoiceIssueProblem
import org.commonlink.entity.BillingInvoiceLine
import org.commonlink.entity.BillingInvoiceStatus
import org.commonlink.exception.QontoApiErrors
import org.commonlink.exception.QontoNotConfiguredException
import org.commonlink.exception.QontoRequestRefusedException
import org.commonlink.exception.QontoUnauthorizedException
import org.commonlink.exception.QontoUnavailableException
import org.commonlink.repository.AssociationProfileRepository
import org.commonlink.repository.BillingInvoiceLineRepository
import org.commonlink.repository.BillingInvoiceRepository
import org.commonlink.repository.TestFixtures
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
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
 * [MonthlyInvoiceIssueService], step A of the issue pass (billing sprint F4, plan F4.1 and F4.2), every collaborator
 * mocked: the conditions of C5 (one alert per change of reason), the claim committed before the call, the draft sent to
 * Qonto (captured), the dates of C7, the totals check of C6, Qonto's refusals and uncertain outcomes, the resumption of
 * an `ISSUING` invoice (0, 1 or 2 found), the switch and the Qonto prerequisites. The SQL of the claims and the whole
 * path on a real database are in [org.commonlink.repository.MonthlyInvoiceIssuePostgresTest].
 */
class MonthlyInvoiceIssueServiceTest {

    private val invoiceRepository = mockk<BillingInvoiceRepository>()
    private val lineRepository = mockk<BillingInvoiceLineRepository>()
    private val profileRepository = mockk<AssociationProfileRepository>()
    private val store = mockk<MonthlyInvoiceIssueStore>()
    private val clientService = mockk<QontoBillingClientService>()
    private val tokenManager = mockk<QontoTokenManager>()
    private val gateway = mockk<QontoGateway>()
    private val deliverer = mockk<MonthlyInvoiceDeliverer>()
    private val alerts = mockk<TechnicalAlertService>(relaxed = true)

    /** 1 January 2027, 01:30 in Paris. */
    private val now = Instant.parse("2027-01-01T00:30:00Z")
    private val december = YearMonth.of(2026, 12)
    private val associationId = UUID.randomUUID()
    private val citedId = UUID.randomUUID()
    private val ourIban = "FR7616958000010000000000140"
    private val account = QontoBankAccount("ba-1", ourIban, "QNTOFRP1XXX", "EUR", "active", main = true, external = false)

    private lateinit var profile: AssociationProfile

    private fun service(enabled: Boolean = true) = MonthlyInvoiceIssueService(
        invoiceRepository, lineRepository, profileRepository, store, clientService,
        BillingQontoContext(tokenManager, gateway, alerts, QontoProperties(bankAccountId = "ba-1")), gateway, deliverer, alerts,
        BillingProperties(invoiceIssue = BillingProperties.InvoiceIssue(enabled = enabled)),
    ).also { it.clock = Clock.fixed(now, ZoneOffset.UTC) }

    /** The invoice of December 2026: a late line of November (citing [citedId]) and the month line. */
    private fun invoice(
        status: BillingInvoiceStatus = BillingInvoiceStatus.CALCULATED,
        id: UUID = UUID.randomUUID(),
        total: String = "97.15",
        vat: String = "16.19",
    ) = BillingInvoice(
        id = id, associationId = associationId, periodMonth = december, baseAmount = BigDecimal("1012.00"),
        feeRate = BigDecimal("0.0800"), netAmount = BigDecimal("80.96"), vatRate = BigDecimal("0.2000"),
        vatAmount = BigDecimal(vat), totalAmount = BigDecimal(total), status = status,
        issueDate = if (status == BillingInvoiceStatus.ISSUING) LocalDate.of(2027, 1, 1) else null,
        dueDate = if (status == BillingInvoiceStatus.ISSUING) LocalDate.of(2027, 1, 15) else null,
        issueRequestedAt = if (status == BillingInvoiceStatus.ISSUING) now.minusSeconds(3600) else null,
        createdAt = now, updatedAt = now,
    )

    private fun lines(invoiceId: UUID, citing: UUID? = citedId) = listOf(
        BillingInvoiceLine(
            UUID.randomUUID(), invoiceId, december, YearMonth.of(2026, 11), BigDecimal("12.00"), BigDecimal("0.0800"),
            BigDecimal("0.96"), BigDecimal("0.2000"), BigDecimal("0.19"), BigDecimal("1.15"), citing, now,
        ),
        BillingInvoiceLine(
            UUID.randomUUID(), invoiceId, december, december, BigDecimal("1000.00"), BigDecimal("0.0800"),
            BigDecimal("80.00"), BigDecimal("0.2000"), BigDecimal("16.00"), BigDecimal("96.00"), null, now,
        ),
    )

    private fun cited(status: BillingInvoiceStatus = BillingInvoiceStatus.SENT, number: String? = "F-2026-009") = BillingInvoice(
        id = citedId, associationId = associationId, periodMonth = YearMonth.of(2026, 11), baseAmount = BigDecimal("10.00"),
        feeRate = BigDecimal("0.0800"), netAmount = BigDecimal("0.80"), vatRate = BigDecimal("0.2000"),
        vatAmount = BigDecimal("0.16"), totalAmount = BigDecimal("0.96"), status = status, qontoInvoiceNumber = number,
        createdAt = now, updatedAt = now,
    )

    private fun qontoInvoice(id: String = "qi-1", number: String? = "F-2027-001", total: String = "97.15", vat: String = "16.19") = QontoInvoice(
        id = id, number = number, status = "unpaid", totalAmount = BigDecimal(total), vatAmount = BigDecimal(vat),
        issueDate = LocalDate.of(2027, 1, 1), dueDate = LocalDate.of(2027, 1, 15), paidAt = null, attachmentId = null,
        clientId = "cl-1", paymentIban = ourIban, paymentBic = "QNTOFRP1XXX", performanceStart = december.atDay(1),
        performanceEnd = december.atEndOfMonth(),
    )

    /** One invoice to issue, its lines, a numbered cited invoice, a complete client, every store change accepted. */
    private fun ready(invoice: BillingInvoice) {
        every { invoiceRepository.findToIssue() } returns listOf(invoice)
        every { invoiceRepository.findToSend() } returns emptyList()
        every { invoiceRepository.findById(invoice.id) } returns Optional.of(invoice)
        every { invoiceRepository.findById(citedId) } returns Optional.of(cited())
        every { lineRepository.findByInvoiceIdOrderBySourceMonthAsc(invoice.id) } returns lines(invoice.id)
        every { clientService.complete(associationId) } returns QontoBillingClientResult.Completed(reachable = false)
    }

    @BeforeEach
    fun setUp() {
        profile = TestFixtures.associationProfile(TestFixtures.associationUser(), name = "Les Restos").apply { qontoClientId = "cl-1" }
        every { profileRepository.findById(associationId) } returns Optional.of(profile)
        every { tokenManager.getValidAccessToken() } returns "at"
        every { gateway.findSettlementAccount("at", "ba-1") } returns account
        every { store.claimForIssue(any(), any(), any(), any()) } returns true
        every { store.claimIssuing(any(), any(), any()) } returns true
        every { store.redateIssuing(any(), any(), any(), any()) } returns true
        every { store.markIssued(any(), any(), any(), any(), any(), any()) } returns true
        every { store.markBlocked(any(), any(), any(), any(), any()) } returns true
        every { store.backToCalculated(any(), any(), any()) } returns true
        every { store.recordProblem(any(), any(), any(), any()) } returnsMany listOf(true, false)
    }

    @Test
    fun `switch off - nothing read, no token asked`() {
        assertNull(service(enabled = false).issuePending())

        verify(exactly = 0) { tokenManager.getValidAccessToken() }
        verify(exactly = 0) { invoiceRepository.findToIssue() }
    }

    @Test
    fun `no Qonto connection, or no usable settlement account - nothing issued, BILLING_QONTO_NOT_READY`() {
        every { tokenManager.getValidAccessToken() } throws IllegalStateException("Qonto is not connected")
        assertNull(service().issuePending())

        every { tokenManager.getValidAccessToken() } returns "at"
        every { gateway.findSettlementAccount("at", "ba-1") } returns null
        assertNull(service().issuePending())

        verify(exactly = 2) { alerts.reportForSubject(TechnicalAlertKind.BILLING_QONTO_NOT_READY, any(), any()) }
        verify(exactly = 0) { invoiceRepository.findToIssue() }
    }

    @Test
    fun `creation - claim committed first, one item per line in month order, texts, prices, period, our IBAN, dates - ISSUED`() {
        val invoice = invoice()
        ready(invoice)
        val draft = slot<QontoInvoiceDraft>()
        every { gateway.createInvoice("at", capture(draft)) } returns qontoInvoice()

        val report = service().issuePending()!!

        assertEquals(mapOf(MonthlyInvoiceIssueOutcome.ISSUED to 1), report.issue)
        verifyOrder {
            clientService.complete(associationId)
            store.claimForIssue(invoice.id, now, LocalDate.of(2027, 1, 1), LocalDate.of(2027, 1, 15))
            gateway.createInvoice("at", any())
            store.markIssued(invoice.id, now, "qi-1", "F-2027-001", LocalDate.of(2027, 1, 1), LocalDate.of(2027, 1, 15))
        }
        with(draft.captured) {
            assertEquals("cl-1", clientId)
            assertEquals(LocalDate.of(2027, 1, 1), issueDate)
            assertEquals(LocalDate.of(2027, 1, 15), dueDate)
            assertEquals(LocalDate.of(2026, 12, 1), performanceStart)
            assertEquals(LocalDate.of(2026, 12, 31), performanceEnd)
            assertEquals(ourIban, iban)
            assertEquals(listOf("Commission CommonLink 8 % HT", "Commission CommonLink 8 % HT"), items.map { it.title })
            assertEquals(
                "Dons encaissés en novembre 2026 non inclus dans la facture n° F-2026-009 (base : 12,00 €)",
                items[0].description,
            )
            assertEquals("8 % HT des dons encaissés du 01/12 au 31/12/2026 (base : 1 000,00 €)", items[1].description)
            assertEquals(listOf(BigDecimal("0.96"), BigDecimal("80.00")), items.map { it.unitPrice })
            assertTrue(items.all { it.quantity.compareTo(BigDecimal.ONE) == 0 && it.vatRate.compareTo(BigDecimal("0.2")) == 0 })
            assertNull(header)
            assertNull(footer)
            assertNull(termsAndConditions)
        }
        verify(exactly = 0) { alerts.reportForSubject(any(), any(), any()) }
    }

    @Test
    fun `dates - an issue on the 6th of the month announces the 15th of the next month`() {
        val invoice = invoice()
        ready(invoice)
        val draft = slot<QontoInvoiceDraft>()
        every { gateway.createInvoice("at", capture(draft)) } returns qontoInvoice()

        service().also { it.clock = Clock.fixed(Instant.parse("2027-01-06T09:00:00Z"), ZoneOffset.UTC) }.issuePending()

        assertEquals(LocalDate.of(2027, 1, 6), draft.captured.issueDate)
        assertEquals(LocalDate.of(2027, 2, 15), draft.captured.dueDate)
    }

    @Test
    fun `claim lost to another instance - nothing created`() {
        val invoice = invoice()
        ready(invoice)
        every { store.claimForIssue(any(), any(), any(), any()) } returns false

        val report = service().issuePending()!!

        assertEquals(mapOf(MonthlyInvoiceIssueOutcome.SKIPPED to 1), report.issue)
        verify(exactly = 0) { gateway.createInvoice(any(), any()) }
    }

    /** Each condition of C5 keeps the invoice CALCULATED, records its reason, and alerts once while it does not change. */
    @Test
    fun `conditions - each failing one records its reason, one alert then none on the next pass, nothing created`() {
        val cases = mapOf<BillingInvoiceIssueProblem, (BillingInvoice) -> Unit>(
            BillingInvoiceIssueProblem.LINES_MISMATCH to { inv ->
                every { lineRepository.findByInvoiceIdOrderBySourceMonthAsc(inv.id) } returns emptyList()
            },
            BillingInvoiceIssueProblem.REFERENCED_INVOICE_NOT_ISSUED to { _ ->
                every { invoiceRepository.findById(citedId) } returns Optional.of(cited(status = BillingInvoiceStatus.CALCULATED, number = null))
            },
            BillingInvoiceIssueProblem.NO_CONTACT_EMAIL to { _ -> profile.contactEmail = " " },
            BillingInvoiceIssueProblem.NO_QONTO_CLIENT to { _ ->
                every { clientService.complete(associationId) } returns QontoBillingClientResult.NoClient
            },
            BillingInvoiceIssueProblem.INCOMPLETE_PROFILE to { _ ->
                every { clientService.complete(associationId) } returns QontoBillingClientResult.IncompleteProfile(listOf("city"))
            },
            BillingInvoiceIssueProblem.QONTO_CLIENT_REFUSED to { _ ->
                every { clientService.complete(associationId) } throws QontoRequestRefusedException("PATCH", 422, "invalid")
            },
            BillingInvoiceIssueProblem.QONTO_UNAVAILABLE to { _ ->
                every { clientService.complete(associationId) } throws QontoUnavailableException("PATCH", 503)
            },
        )
        cases.forEach { (problem, breakIt) ->
            setUp()
            io.mockk.clearMocks(alerts, store, answers = false)
            val invoice = invoice()
            ready(invoice)
            breakIt(invoice)

            val first = service().issuePending()!!
            val second = service().issuePending()!!

            assertEquals(mapOf(MonthlyInvoiceIssueOutcome.WAITING to 1), first.issue, problem.name)
            assertEquals(mapOf(MonthlyInvoiceIssueOutcome.WAITING to 1), second.issue, problem.name)
            verify(exactly = 2) { store.recordProblem(invoice.id, BillingInvoiceStatus.CALCULATED, problem, now) }
            verify(exactly = 1) { alerts.reportForSubject(TechnicalAlertKind.BILLING_INVOICE_WAITING, any(), any()) }
            verify(exactly = 0) { store.claimForIssue(any(), any(), any(), any()) }
            verify(exactly = 0) { gateway.createInvoice(any(), any()) }
        }
    }

    @Test
    fun `conditions - lines that do not sum to the invoice, or a blocked cited invoice, also wait`() {
        val invoice = invoice(total = "97.16")
        ready(invoice)
        service().issuePending()
        verify { store.recordProblem(invoice.id, BillingInvoiceStatus.CALCULATED, BillingInvoiceIssueProblem.LINES_MISMATCH, now) }

        val other = invoice()
        ready(other)
        every { invoiceRepository.findById(citedId) } returns Optional.of(cited(status = BillingInvoiceStatus.BLOCKED))
        service().issuePending()
        verify { store.recordProblem(other.id, BillingInvoiceStatus.CALCULATED, BillingInvoiceIssueProblem.REFERENCED_INVOICE_NOT_ISSUED, now) }
    }

    /** The alert cooldown is per kind and subject: a new reason within 30 minutes must not be swallowed. */
    @Test
    fun `a new reason on the same invoice is alerted under another subject (no contact e-mail, then refused)`() {
        val invoice = invoice()
        ready(invoice)
        profile.contactEmail = null
        every { gateway.createInvoice("at", any()) } throws QontoRequestRefusedException("POST", 422, QontoApiErrors.REQUIRED)
        val subjects = mutableListOf<String>()
        every { alerts.reportForSubject(TechnicalAlertKind.BILLING_INVOICE_WAITING, capture(subjects), any()) } returns Unit

        service().issuePending()
        profile.contactEmail = "contact@asso.example"
        service().issuePending()

        assertEquals(2, subjects.size)
        assertTrue(subjects[0].endsWith("motif NO_CONTACT_EMAIL"), subjects[0])
        assertTrue(subjects[1].endsWith("motif QONTO_INVOICE_REFUSED"), subjects[1])
        assertTrue(subjects.all { it.contains("Les Restos") && it.contains(associationId.toString()) && it.contains("2026-12") })
    }

    @Test
    fun `totals different at Qonto - BLOCKED with Qonto's id and number, alert, nothing else`() {
        val invoice = invoice()
        ready(invoice)
        every { gateway.createInvoice("at", any()) } returns qontoInvoice(total = "97.14", vat = "16.18")

        val report = service().issuePending()!!

        assertEquals(mapOf(MonthlyInvoiceIssueOutcome.BLOCKED to 1), report.issue)
        verify { store.markBlocked(invoice.id, now, BillingInvoiceIssueProblem.TOTAL_MISMATCH, "qi-1", "F-2027-001") }
        verify(exactly = 0) { store.markIssued(any(), any(), any(), any(), any(), any()) }
        verify(exactly = 1) { alerts.reportForSubject(TechnicalAlertKind.BILLING_INVOICE_BLOCKED, any(), any()) }
    }

    @Test
    fun `refused issue_date_in_future - back to CALCULATED without reason nor alert`() {
        val invoice = invoice()
        ready(invoice)
        every { gateway.createInvoice("at", any()) } throws QontoRequestRefusedException("POST", 422, QontoApiErrors.ISSUE_DATE_IN_FUTURE)

        val report = service().issuePending()!!

        assertEquals(mapOf(MonthlyInvoiceIssueOutcome.TOO_EARLY to 1), report.issue)
        verify { store.backToCalculated(invoice.id, now, null) }
        verify(exactly = 0) { alerts.reportForSubject(any(), any(), any()) }
    }

    @Test
    fun `another refusal - back to CALCULATED with QONTO_INVOICE_REFUSED, alert with the code`() {
        val invoice = invoice()
        ready(invoice)
        every { gateway.createInvoice("at", any()) } throws QontoRequestRefusedException("POST", 422, QontoApiErrors.REQUIRED, null, "/x")
        val detail = slot<String>()

        val report = service().issuePending()!!

        assertEquals(mapOf(MonthlyInvoiceIssueOutcome.WAITING to 1), report.issue)
        verify { store.backToCalculated(invoice.id, now, BillingInvoiceIssueProblem.QONTO_INVOICE_REFUSED) }
        verify { alerts.reportForSubject(TechnicalAlertKind.BILLING_INVOICE_WAITING, any(), capture(detail)) }
        assertTrue(detail.captured.contains("HTTP 422 required") && detail.captured.contains("/x"), detail.captured)
    }

    @Test
    fun `Qonto unavailable on creation - uncertain, stays ISSUING, no retry in this pass`() {
        val invoice = invoice()
        ready(invoice)
        every { gateway.createInvoice("at", any()) } throws QontoUnavailableException("POST", 504)

        val report = service().issuePending()!!

        assertEquals(mapOf(MonthlyInvoiceIssueOutcome.UNCERTAIN to 1), report.issue)
        verify(exactly = 1) { gateway.createInvoice(any(), any()) }
        verify(exactly = 0) { store.backToCalculated(any(), any(), any()) }
        verify(exactly = 0) { store.markIssued(any(), any(), any(), any(), any(), any()) }
    }

    @Test
    fun `resumption - lease not ended, nothing searched`() {
        val invoice = invoice(status = BillingInvoiceStatus.ISSUING)
        ready(invoice)
        every { store.claimIssuing(any(), any(), any()) } returns false

        assertEquals(mapOf(MonthlyInvoiceIssueOutcome.SKIPPED to 1), service().issuePending()!!.issue)
        verify(exactly = 0) { gateway.findInvoicesForPeriod(any(), any(), any(), any(), any()) }
    }

    @Test
    fun `resumption - one found at Qonto for the client and month is adopted, nothing created`() {
        val invoice = invoice(status = BillingInvoiceStatus.ISSUING)
        ready(invoice)
        every {
            gateway.findInvoicesForPeriod("at", "cl-1", december.atDay(1), december.atEndOfMonth(), now.minusSeconds(3600).minus(MonthlyInvoiceIssueService.SEARCH_MARGIN))
        } returns listOf(qontoInvoice())

        assertEquals(mapOf(MonthlyInvoiceIssueOutcome.ISSUED to 1), service().issuePending()!!.issue)
        verify { store.claimIssuing(invoice.id, now, now.minus(MonthlyInvoiceIssueService.LEASE)) }
        verify { store.markIssued(invoice.id, now, "qi-1", "F-2027-001", LocalDate.of(2027, 1, 1), LocalDate.of(2027, 1, 15)) }
        verify(exactly = 0) { gateway.createInvoice(any(), any()) }
    }

    @Test
    fun `resumption - none found, conditions again, new dates, created again`() {
        val invoice = invoice(status = BillingInvoiceStatus.ISSUING)
        ready(invoice)
        every { gateway.findInvoicesForPeriod(any(), any(), any(), any(), any()) } returns emptyList()
        every { gateway.createInvoice("at", any()) } returns qontoInvoice()

        assertEquals(mapOf(MonthlyInvoiceIssueOutcome.ISSUED to 1), service().issuePending()!!.issue)
        verifyOrder {
            store.redateIssuing(invoice.id, now, LocalDate.of(2027, 1, 1), LocalDate.of(2027, 1, 15))
            gateway.createInvoice("at", any())
            store.markIssued(invoice.id, now, "qi-1", "F-2027-001", any(), any())
        }
    }

    @Test
    fun `resumption - two found, BLOCKED with both numbers in the alert, never one chosen`() {
        val invoice = invoice(status = BillingInvoiceStatus.ISSUING)
        ready(invoice)
        every { gateway.findInvoicesForPeriod(any(), any(), any(), any(), any()) } returns
            listOf(qontoInvoice("qi-1", "F-2027-001"), qontoInvoice("qi-2", "F-2027-002"))
        val detail = slot<String>()

        assertEquals(mapOf(MonthlyInvoiceIssueOutcome.BLOCKED to 1), service().issuePending()!!.issue)
        verify { store.markBlocked(invoice.id, now, BillingInvoiceIssueProblem.AMBIGUOUS_QONTO_MATCH, null, null) }
        verify { alerts.reportForSubject(TechnicalAlertKind.BILLING_INVOICE_BLOCKED, any(), capture(detail)) }
        assertTrue(detail.captured.contains("F-2027-001") && detail.captured.contains("F-2027-002"), detail.captured)
        verify(exactly = 0) { store.markIssued(any(), any(), any(), any(), any(), any()) }
    }

    @Test
    fun `order - invoices issued in the repository's order (oldest month first), then step B sends the issued ones`() {
        val first = invoice()
        val second = invoice()
        ready(first)
        every { invoiceRepository.findToIssue() } returns listOf(first, second)
        every { lineRepository.findByInvoiceIdOrderBySourceMonthAsc(second.id) } returns lines(second.id)
        every { gateway.createInvoice("at", any()) } returns qontoInvoice()
        val issued = invoice(status = BillingInvoiceStatus.ISSUED)
        every { invoiceRepository.findToSend() } returns listOf(issued)
        every { deliverer.deliver(issued.id, "at", account) } returns MonthlyInvoiceDeliveryOutcome.SENT_BY_EMAIL

        val report = service().issuePending()!!

        verifyOrder {
            store.claimForIssue(first.id, any(), any(), any())
            store.claimForIssue(second.id, any(), any(), any())
            deliverer.deliver(issued.id, "at", account)
        }
        assertEquals(mapOf(MonthlyInvoiceDeliveryOutcome.SENT_BY_EMAIL to 1), report.delivery)
    }

    @Test
    fun `an unexpected failure on one invoice is alerted, the next invoice goes on`() {
        val broken = invoice()
        val fine = invoice()
        ready(fine)
        every { invoiceRepository.findToIssue() } returns listOf(broken, fine)
        every { lineRepository.findByInvoiceIdOrderBySourceMonthAsc(broken.id) } throws IllegalStateException("boom")
        every { gateway.createInvoice("at", any()) } returns qontoInvoice()

        val report = service().issuePending()!!

        assertEquals(1, report.failed)
        assertEquals(mapOf(MonthlyInvoiceIssueOutcome.ISSUED to 1), report.issue)
        val detail = slot<String>()
        verify(exactly = 1) {
            alerts.reportForSubject(TechnicalAlertKind.BILLING_INVOICE_ISSUE_FAILED, "échec inattendu IllegalStateException", capture(detail))
        }
        assertTrue(detail.captured.contains(broken.id.toString()), detail.captured)
        assertFalse(detail.captured.contains("boom"), "never the exception's message")
    }

    @Test
    fun `the same unexpected failure on several invoices - one subject per exception class, not one per invoice`() {
        val first = invoice()
        val second = invoice()
        every { invoiceRepository.findToIssue() } returns listOf(first, second)
        every { invoiceRepository.findToSend() } returns emptyList()
        every { lineRepository.findByInvoiceIdOrderBySourceMonthAsc(any()) } throws IllegalStateException("boom")

        assertEquals(2, service().issuePending()!!.failed)

        val subjects = mutableListOf<String>()
        verify(exactly = 2) { alerts.reportForSubject(TechnicalAlertKind.BILLING_INVOICE_ISSUE_FAILED, capture(subjects), any()) }
        assertEquals(1, subjects.toSet().size, "throttled under one subject: $subjects")
    }

    @Test
    fun `token renewal refused or unanswered by Qonto - nothing issued, BILLING_QONTO_NOT_READY with the « Connecter Qonto » step`() {
        val details = mutableListOf<String>()
        every { alerts.reportForSubject(TechnicalAlertKind.BILLING_QONTO_NOT_READY, any(), capture(details)) } returns Unit

        every { tokenManager.getValidAccessToken() } throws QontoUnauthorizedException("POST /oauth2/token", 400, "invalid_grant")
        assertNull(service().issuePending())
        every { tokenManager.getValidAccessToken() } throws QontoUnavailableException("POST /oauth2/token", 503)
        assertNull(service().issuePending())

        assertEquals(2, details.size)
        assertTrue(details[0].contains("refuse le renouvellement du jeton"), details[0])
        assertTrue(details[1].contains("n'a pas répondu au renouvellement du jeton"), details[1])
        details.forEach { assertTrue(it.contains("« Connecter Qonto »"), it) }
        verify(exactly = 0) { gateway.findSettlementAccount(any(), any()) }
        verify(exactly = 0) { invoiceRepository.findToIssue() }
    }

    @Test
    fun `the Qonto connection lost in the middle ends the pass with BILLING_QONTO_NOT_READY`() {
        val invoice = invoice()
        ready(invoice)
        every { clientService.complete(associationId) } throws QontoNotConfiguredException()

        service().issuePending()

        verify(exactly = 1) { alerts.reportForSubject(TechnicalAlertKind.BILLING_QONTO_NOT_READY, any(), any()) }
        verify(exactly = 0) { invoiceRepository.findToSend() }
    }
}
