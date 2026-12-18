package org.commonlink.service

import org.commonlink.entity.BillingInvoiceNoticeKind
import org.commonlink.entity.BillingInvoiceNotice
import io.mockk.every
import io.mockk.mockk
import io.mockk.slot
import io.mockk.verify
import org.commonlink.config.BillingProperties
import org.commonlink.dto.AssociationInvoiceLineKind
import org.commonlink.dto.AssociationInvoiceSort
import org.commonlink.dto.BillingInvoiceDisplayStatus
import org.commonlink.entity.AssociationProfile
import org.commonlink.entity.BillingDebit
import org.commonlink.entity.BillingDebitStatus
import org.commonlink.entity.BillingInvoice
import org.commonlink.entity.BillingInvoiceDocument
import org.commonlink.entity.BillingInvoiceLine
import org.commonlink.entity.BillingInvoiceSettlement
import org.commonlink.entity.BillingInvoiceSettlementProblem
import org.commonlink.entity.BillingInvoiceStatus
import org.commonlink.entity.BillingSuspension
import org.commonlink.entity.DirectDebitMandate
import org.commonlink.entity.DirectDebitMandateStatus
import org.commonlink.exception.NotFoundException
import org.commonlink.repository.AssociationProfileRepository
import org.commonlink.repository.BillableDonationDetailRow
import org.commonlink.repository.BillingDebitRepository
import org.commonlink.repository.BillingSuspensionRepository
import org.commonlink.repository.BillingInvoiceDocumentRepository
import org.commonlink.repository.BillingInvoiceDonationRepository
import org.commonlink.repository.BillingInvoiceLineRepository
import org.commonlink.repository.BillingInvoiceNoticeRepository
import org.commonlink.repository.BillingInvoiceRepository
import org.commonlink.repository.DirectDebitMandateRepository
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.data.domain.PageImpl
import org.springframework.data.domain.Pageable
import org.springframework.data.domain.Sort
import java.math.BigDecimal
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.YearMonth
import java.time.ZoneOffset
import java.util.Optional
import java.util.UUID

/**
 * [AssociationBillingService] with mocked repositories: the association resolved from the user, the sort, paging and
 * visible statuses handed to the query, one read per page for debits, notices and PDFs, 404 for an invoice not seen
 * (the PDF never read then), the donations of a line summing to its base, the transfer block, the summary's dates and
 * flags, and no dependency on any provider gateway.
 */
class AssociationBillingServiceTest {

    private val profileRepository = mockk<AssociationProfileRepository>()
    private val invoiceRepository = mockk<BillingInvoiceRepository>()
    private val lineRepository = mockk<BillingInvoiceLineRepository>()
    private val documentRepository = mockk<BillingInvoiceDocumentRepository>()
    private val invoiceDonationRepository = mockk<BillingInvoiceDonationRepository>()
    private val debitRepository = mockk<BillingDebitRepository>()
    private val noticeRepository = mockk<BillingInvoiceNoticeRepository>()
    private val mandateRepository = mockk<DirectDebitMandateRepository>()
    private val monthlyInvoiceService = mockk<MonthlyInvoiceService>()
    private val suspensionRepository = mockk<BillingSuspensionRepository> {
        every { findFirstByAssociationIdAndLiftedAtIsNull(any()) } returns null
    }
    private val transfer = BillingProperties.Transfer(iban = "FR7616958000010000000000000", bic = "QNTOFRP1XXX")

    private fun service(properties: BillingProperties = BillingProperties(transfer = transfer)) = AssociationBillingService(
        profileRepository, invoiceRepository, lineRepository, documentRepository, invoiceDonationRepository,
        debitRepository, noticeRepository, mandateRepository, monthlyInvoiceService, properties,
        BillingTransferDueReader(invoiceRepository), suspensionRepository,
    ).apply { clock = Clock.fixed(now, ZoneOffset.UTC) }

    /** 10 January 2027, 10:00 Paris. */
    private val now = Instant.parse("2027-01-10T09:00:00Z")
    private val userId = UUID.randomUUID()
    private val associationId = UUID.randomUUID()
    private val profile = mockk<AssociationProfile>().also { every { it.id } returns associationId }

    @BeforeEach
    fun setUp() {
        every { profileRepository.findByUserId(userId) } returns Optional.of(profile)
    }

    private fun invoice(
        status: BillingInvoiceStatus = BillingInvoiceStatus.SENT,
        settlement: BillingInvoiceSettlement = BillingInvoiceSettlement.DIRECT_DEBIT,
        base: String = "100.00",
    ) = BillingInvoice(
        id = UUID.randomUUID(), associationId = associationId, periodMonth = YearMonth.of(2026, 12),
        baseAmount = BigDecimal(base), feeRate = BigDecimal("0.0800"), netAmount = BigDecimal("8.00"),
        vatRate = BigDecimal("0.2000"), vatAmount = BigDecimal("1.60"), totalAmount = BigDecimal("9.60"),
        status = status, qontoInvoiceNumber = "F-2027-001", announcedSettlement = settlement,
        announcedSettlementDate = LocalDate.of(2027, 1, 15), createdAt = now, updatedAt = now,
    )

    private fun line(invoice: BillingInvoice, source: YearMonth, base: String) = BillingInvoiceLine(
        id = UUID.randomUUID(), invoiceId = invoice.id, periodMonth = invoice.periodMonth, sourceMonth = source,
        baseAmount = BigDecimal(base), feeRate = BigDecimal("0.0800"), netAmount = BigDecimal(base).multiply(BigDecimal("0.08")).setScale(2),
        vatRate = BigDecimal("0.2000"), vatAmount = BigDecimal("0.00"), totalAmount = BigDecimal("0.00"), createdAt = now,
    )

    private fun donation(amount: String, confirmedAt: String, campaign: String = "Hiver solidaire") = object : BillableDonationDetailRow {
        private val id = UUID.randomUUID()
        override fun getId() = id
        override fun getAmount() = BigDecimal(amount)
        override fun getConfirmedAt(): Instant = Instant.parse(confirmedAt)
        override fun getCampaignTitle() = campaign
    }

    private fun mandate(complete: Boolean = true, lastDebit: Instant? = null) = DirectDebitMandate(
        id = UUID.randomUUID(), associationId = associationId, status = DirectDebitMandateStatus.APPROVED,
        qontoMandateId = "m-1", qontoClientId = "c-1", uniqueMandateReference = if (complete) "RUM-1" else null,
        signedAt = Instant.parse("2026-06-01T00:00:00Z"), requestedBy = userId, requestedByEmail = "a@example.com",
        signerName = "Marie", signerRole = "Trésorière", authorised = true, requestedAt = now, requestedIp = "203.0.113.7",
        lastDebitPresentedAt = lastDebit, createdAt = now, updatedAt = now,
    )

    // ── list ──────────────────────────────────────────────────────────────────────────────────────────────────────────

    @Test
    fun `list - visible statuses, sort then id in the query, one read each for debits, notices and PDFs`() {
        val sent = invoice()
        val paid = invoice(BillingInvoiceStatus.PAID).apply { paidAt = Instant.parse("2026-12-15T09:00:00Z") }
        val pageable = slot<Pageable>()
        val statuses = slot<Collection<BillingInvoiceStatus>>()
        every { invoiceRepository.findVisible(associationId, capture(statuses), BillingInvoiceDisplay.HIDDEN_SETTLEMENT_PROBLEM, capture(pageable)) } answers {
            PageImpl(listOf(sent, paid), pageable.captured, 2)
        }
        every { debitRepository.findByInvoiceIdInOrderByCreatedAtAsc(listOf(sent.id, paid.id)) } returns emptyList()
        every { noticeRepository.findByInvoiceIdInAndCanceledAtIsNullOrderByCreatedAtAsc(listOf(sent.id, paid.id)) } returns emptyList()
        every { documentRepository.findInvoiceIdsIn(listOf(sent.id, paid.id)) } returns listOf(paid.id)

        val page = service().listInvoices(userId, AssociationInvoiceSort.AMOUNT, Sort.Direction.ASC, 1, 2)

        assertEquals(BillingInvoiceDisplay.VISIBLE_STATUSES, statuses.captured)
        assertEquals(1, pageable.captured.pageNumber)
        assertEquals(2, pageable.captured.pageSize)
        assertEquals(
            listOf(Sort.Order.asc("totalAmount"), Sort.Order.asc("id")),
            pageable.captured.sort.toList(),
        )
        assertEquals(listOf(BillingInvoiceDisplayStatus.DEBIT_SCHEDULED, BillingInvoiceDisplayStatus.SETTLED), page.content.map { it.displayStatus })
        assertEquals(listOf(LocalDate.of(2027, 1, 15), LocalDate.of(2026, 12, 15)), page.content.map { it.displayDate })
        assertEquals(listOf(false, true), page.content.map { it.pdfAvailable })
        assertEquals("2026-12", page.content[0].periodMonth)
        assertEquals("F-2027-001", page.content[0].number)
        verify(exactly = 1) { debitRepository.findByInvoiceIdInOrderByCreatedAtAsc(any()) }
        verify(exactly = 1) { noticeRepository.findByInvoiceIdInAndCanceledAtIsNullOrderByCreatedAtAsc(any()) }
        verify(exactly = 1) { documentRepository.findInvoiceIdsIn(any()) }
    }

    @Test
    fun `list - the last debit of each invoice decides its status`() {
        val debiting = invoice(BillingInvoiceStatus.DEBITING)
        val pageable = slot<Pageable>()
        every { invoiceRepository.findVisible(associationId, any(), any(), capture(pageable)) } answers {
            PageImpl(listOf(debiting), pageable.captured, 1)
        }
        fun debit(status: BillingDebitStatus) = BillingDebit(
            id = UUID.randomUUID(), invoiceId = debiting.id, mandateId = UUID.randomUUID(), collectionDate = LocalDate.of(2027, 1, 15),
            amount = BigDecimal("9.60"), reference = "F-2027-001", status = status, requestedAt = now, createdAt = now, updatedAt = now,
        )
        every { debitRepository.findByInvoiceIdInOrderByCreatedAtAsc(any()) } returns
            listOf(debit(BillingDebitStatus.CANCELED), debit(BillingDebitStatus.COLLECTED))
        every { noticeRepository.findByInvoiceIdInAndCanceledAtIsNullOrderByCreatedAtAsc(any()) } returns emptyList()
        every { documentRepository.findInvoiceIdsIn(any()) } returns emptyList()

        val row = service().listInvoices(userId, AssociationInvoiceSort.PERIOD, Sort.Direction.DESC, 0, 20).content.single()

        assertEquals(BillingInvoiceDisplayStatus.DEBIT_SENT, row.displayStatus)
    }

    @Test
    fun `list - an empty page reads nothing more`() {
        val pageable = slot<Pageable>()
        every { invoiceRepository.findVisible(associationId, any(), any(), capture(pageable)) } answers {
            PageImpl(emptyList(), pageable.captured, 3)
        }

        val page = service().listInvoices(userId, AssociationInvoiceSort.PERIOD, Sort.Direction.DESC, 5, 20)

        assertTrue(page.content.isEmpty())
        assertEquals(3, page.totalElements)
        assertEquals(listOf(Sort.Order.desc("periodMonth"), Sort.Order.asc("id")), pageable.captured.sort.toList())
        verify(exactly = 0) { debitRepository.findByInvoiceIdInOrderByCreatedAtAsc(any()) }
        verify(exactly = 0) { documentRepository.findInvoiceIdsIn(any()) }
    }

    @Test
    fun `list - page out of range is refused before any read, no profile is 404`() {
        assertThrows(IllegalArgumentException::class.java) {
            service().listInvoices(userId, AssociationInvoiceSort.PERIOD, Sort.Direction.DESC, 0, AssociationBillingService.MAX_PAGE_SIZE + 1)
        }
        assertThrows(IllegalArgumentException::class.java) {
            service().listInvoices(userId, AssociationInvoiceSort.PERIOD, Sort.Direction.DESC, -1, 20)
        }
        verify(exactly = 0) { profileRepository.findByUserId(any()) }
        val stranger = UUID.randomUUID()
        every { profileRepository.findByUserId(stranger) } returns Optional.empty()
        assertThrows(NotFoundException::class.java) {
            service().listInvoices(stranger, AssociationInvoiceSort.PERIOD, Sort.Direction.DESC, 0, 20)
        }
    }

    // ── detail ────────────────────────────────────────────────────────────────────────────────────────────────────────

    private fun detailFixture(invoice: BillingInvoice, debits: List<BillingDebit> = emptyList()) {
        every { invoiceRepository.findVisibleById(invoice.id, associationId, BillingInvoiceDisplay.VISIBLE_STATUSES, BillingInvoiceDisplay.HIDDEN_SETTLEMENT_PROBLEM) } returns invoice
        every { debitRepository.findByInvoiceIdOrderByCreatedAtAsc(invoice.id) } returns debits
        every { noticeRepository.findByInvoiceIdInAndCanceledAtIsNullOrderByCreatedAtAsc(listOf(invoice.id)) } returns emptyList()
        every { documentRepository.existsById(invoice.id) } returns true
    }

    @Test
    fun `detail - each line lists the donations of its Paris month, and they sum to its base`() {
        val invoice = invoice(base = "65.50")
        detailFixture(invoice)
        // Late line (November) and month line (December); 30/11 23:30 UTC is already 1 December in Paris.
        val late = line(invoice, YearMonth.of(2026, 11), "25.00")
        val month = line(invoice, YearMonth.of(2026, 12), "40.50")
        every { lineRepository.findByInvoiceIdOrderBySourceMonthAsc(invoice.id) } returns listOf(late, month)
        every { invoiceDonationRepository.findInvoiceDonations(invoice.id) } returns listOf(
            donation("10.00", "2026-11-03T10:00:00Z", "Banque alimentaire"),
            donation("15.00", "2026-11-30T22:59:59Z"),
            donation("20.25", "2026-11-30T23:30:00Z"),
            donation("20.25", "2026-12-31T22:59:00Z"),
        )

        val detail = service().invoice(userId, invoice.id)

        assertEquals(listOf(AssociationInvoiceLineKind.LATE, AssociationInvoiceLineKind.MONTH), detail.lines.map { it.kind })
        assertEquals(listOf("2026-11", "2026-12"), detail.lines.map { it.sourceMonth })
        detail.lines.forEach { line ->
            assertEquals(0, line.baseAmount.compareTo(line.donations.sumOf { it.amount }), line.sourceMonth)
        }
        assertEquals(0, detail.baseAmount.compareTo(detail.lines.sumOf { it.baseAmount }))
        assertEquals(LocalDate.of(2026, 12, 1), detail.lines[1].donations[0].date)
        assertEquals("Banque alimentaire", detail.lines[0].donations[0].campaignTitle)
        assertEquals(BillingInvoiceDisplayStatus.DEBIT_SCHEDULED, detail.displayStatus)
        assertNull(detail.transfer)
        assertTrue(detail.pdfAvailable)
    }

    @Test
    fun `detail - transfer block only for an invoice to pay by transfer, with bank details configured`() {
        val invoice = invoice(BillingInvoiceStatus.TRANSFER_DUE)
        detailFixture(invoice)
        every { lineRepository.findByInvoiceIdOrderBySourceMonthAsc(invoice.id) } returns emptyList()
        every { invoiceDonationRepository.findInvoiceDonations(invoice.id) } returns emptyList()

        val transfer = service().invoice(userId, invoice.id).transfer!!
        assertEquals("CommonLink", transfer.beneficiary)
        assertEquals("FR7616958000010000000000000", transfer.iban)
        assertEquals("QNTOFRP1XXX", transfer.bic)
        assertEquals("F-2027-001", transfer.reference)

        assertNull(service(BillingProperties()).invoice(userId, invoice.id).transfer)
    }

    @Test
    fun `detail - early transfer block on an invoice postponed by e-mail 5 until its deadline, never after a RETRY`() {
        val invoice = invoice().apply { announcedSettlementDate = LocalDate.of(2027, 2, 15) }
        detailFixture(invoice)
        every { lineRepository.findByInvoiceIdOrderBySourceMonthAsc(invoice.id) } returns emptyList()
        every { invoiceDonationRepository.findInvoiceDonations(invoice.id) } returns emptyList()
        fun sentNotice(kind: BillingInvoiceNoticeKind) = BillingInvoiceNotice(
            id = UUID.randomUUID(), invoiceId = invoice.id, debitId = UUID.randomUUID(), kind = kind, presentation = 3,
            collectionDate = LocalDate.of(2027, 2, 15), sentAt = now, createdAt = now, updatedAt = now,
        )
        val deadline = BillingPeriod.transferDeadlineOf(LocalDate.of(2027, 2, 15))

        every { noticeRepository.findByInvoiceIdInAndCanceledAtIsNullOrderByCreatedAtAsc(listOf(invoice.id)) } returns
            listOf(sentNotice(BillingInvoiceNoticeKind.POSTPONED))
        val early = service().invoice(userId, invoice.id)
        assertEquals(BillingInvoiceDisplayStatus.POSTPONED, early.displayStatus)
        assertEquals(deadline, early.transfer!!.deadline)
        assertEquals("FR7616958000010000000000000", early.transfer!!.iban)
        assertNull(service(BillingProperties()).invoice(userId, invoice.id).transfer)
        // The deadline passed: the debit is created, no transfer offered any more.
        val late = service().apply { clock = Clock.fixed(deadline.plusDays(1).atStartOfDay(ZoneOffset.UTC).plusHours(12).toInstant(), ZoneOffset.UTC) }
        assertNull(late.invoice(userId, invoice.id).transfer)

        every { noticeRepository.findByInvoiceIdInAndCanceledAtIsNullOrderByCreatedAtAsc(listOf(invoice.id)) } returns
            listOf(sentNotice(BillingInvoiceNoticeKind.RETRY))
        val retry = service().invoice(userId, invoice.id)
        assertEquals(BillingInvoiceDisplayStatus.POSTPONED, retry.displayStatus)
        assertNull(retry.transfer)
    }

    @Test
    fun `detail - an invoice of another association or not visible is 404`() {
        val id = UUID.randomUUID()
        every { invoiceRepository.findVisibleById(id, associationId, BillingInvoiceDisplay.VISIBLE_STATUSES, BillingInvoiceDisplay.HIDDEN_SETTLEMENT_PROBLEM) } returns null
        assertThrows(NotFoundException::class.java) { service().invoice(userId, id) }
        verify(exactly = 0) { lineRepository.findByInvoiceIdOrderBySourceMonthAsc(any()) }
    }

    // ── PDF ───────────────────────────────────────────────────────────────────────────────────────────────────────────

    @Test
    fun `pdf - ownership checked before the document is read`() {
        val id = UUID.randomUUID()
        every { invoiceRepository.findVisibleById(id, associationId, any(), any()) } returns null
        assertThrows(NotFoundException::class.java) { service().invoicePdf(userId, id) }
        verify(exactly = 0) { documentRepository.findById(any()) }
    }

    @Test
    fun `pdf - stored file returned, none stored is 404`() {
        val invoice = invoice()
        every { invoiceRepository.findVisibleById(invoice.id, associationId, any(), any()) } returns invoice
        val bytes = byteArrayOf(37, 80, 68, 70)
        every { documentRepository.findById(invoice.id) } returns
            Optional.of(BillingInvoiceDocument(invoice.id, "facture-F-2027-001.pdf", bytes, now))

        val pdf = service().invoicePdf(userId, invoice.id)
        assertEquals("facture-F-2027-001.pdf", pdf.fileName)
        assertArrayEquals(bytes, pdf.pdfBytes)

        every { documentRepository.findById(invoice.id) } returns Optional.empty()
        assertThrows(NotFoundException::class.java) { service().invoicePdf(userId, invoice.id) }
    }

    // ── summary ───────────────────────────────────────────────────────────────────────────────────────────────────────

    private fun summaryFixture(mandate: DirectDebitMandate?, candidates: List<BillingInvoice> = emptyList()) {
        every { mandateRepository.findFirstByAssociationIdAndStatusIn(associationId, listOf(DirectDebitMandateStatus.APPROVED)) } returns mandate
        every {
            invoiceRepository.findByAssociationIdAndStatusInAndContestedAtIsNullOrderByPeriodMonthAsc(
                associationId, BillingInvoiceDisplay.TRANSFER_CANDIDATE_STATUSES,
            )
        } returns candidates
        every { monthlyInvoiceService.estimateWithDonations(associationId, now) } returns null
    }

    @Test
    fun `summary - estimate with its donations, current Paris month, next invoice and debit dates`() {
        summaryFixture(mandate(), listOf(invoice()))
        val donations = listOf(donation("10.00", "2026-12-31T23:30:00Z"))
        every { monthlyInvoiceService.estimateWithDonations(associationId, now) } returns BillingEstimateDetails(
            BillingEstimate(BigDecimal("10.00"), BigDecimal("0.80"), BigDecimal("0.16"), BigDecimal("0.96"), 1), donations,
        )

        val summary = service().summary(userId)

        assertEquals("2027-01", summary.period)
        assertEquals(LocalDate.of(2027, 2, 1), summary.nextInvoiceDate)
        assertEquals(LocalDate.of(2027, 2, 15), summary.nextDebitDate)
        assertFalse(summary.hasInvoiceToPayByTransfer)
        val estimate = summary.estimate!!
        assertEquals(BigDecimal("0.96"), estimate.total)
        assertEquals(1, estimate.donationCount)
        assertEquals(LocalDate.of(2027, 1, 1), estimate.donations.single().date)
        assertEquals("Hiver solidaire", estimate.donations.single().campaignTitle)
    }

    @Test
    fun `summary - debit date by the invoice e-mail's rule - none without an approved mandate with its RUM`() {
        summaryFixture(null)
        assertNull(service().summary(userId).nextDebitDate)
        summaryFixture(mandate(complete = false))
        assertNull(service().summary(userId).nextDebitDate)
        // Last debit on 15/02/2024: lapses on 15/02/2027, but the e-mail would still announce the debit, so does the screen.
        summaryFixture(mandate(lastDebit = Instant.parse("2024-02-15T09:00:00Z")))
        assertEquals(LocalDate.of(2027, 2, 15), service().summary(userId).nextDebitDate)
        assertNull(service().summary(userId).estimate)
    }

    @Test
    fun `summary - an invoice to pay by transfer among the candidates raises the flag`() {
        summaryFixture(null, listOf(invoice(), invoice(BillingInvoiceStatus.SENT, BillingInvoiceSettlement.TRANSFER)))
        assertTrue(service().summary(userId).hasInvoiceToPayByTransfer)
        // SETTLEMENT_FAILED: a refund contested as unauthorized (MD01) is paid by transfer, a Qonto invoice not payable never.
        summaryFixture(null, listOf(invoice(BillingInvoiceStatus.SETTLEMENT_FAILED).apply {
            settlementProblem = BillingInvoiceSettlementProblem.DEBIT_REVERSED
        }))
        assertTrue(service().summary(userId).hasInvoiceToPayByTransfer)
        summaryFixture(null, listOf(invoice(BillingInvoiceStatus.SETTLEMENT_FAILED).apply {
            settlementProblem = BillingInvoiceSettlementProblem.QONTO_INVOICE_NOT_PAYABLE
        }))
        assertFalse(service().summary(userId).hasInvoiceToPayByTransfer)
    }

    @Test
    fun `summary - dueInvoicesDebitOn - null when not suspended, the single announced date of the invoices taken up while suspended, null when they differ`() {
        val mandateId = UUID.randomUUID()
        fun takenUp(status: BillingInvoiceStatus, date: LocalDate) = invoice(status).apply {
            announcedMandateId = mandateId
            announcedSettlementDate = date
        }
        val feb15 = LocalDate.of(2027, 2, 15)
        summaryFixture(null)
        every {
            invoiceRepository.findByAssociationIdAndStatusInAndContestedAtIsNullOrderByPeriodMonthAsc(associationId, BillingTransferDueReader.DUE_CANDIDATE_STATUSES)
        } returns listOf(takenUp(BillingInvoiceStatus.SENT, feb15))

        // Not suspended: never read.
        assertNull(service().summary(userId).dueInvoicesDebitOn)
        verify(exactly = 0) {
            invoiceRepository.findByAssociationIdAndStatusInAndContestedAtIsNullOrderByPeriodMonthAsc(associationId, BillingTransferDueReader.DUE_CANDIDATE_STATUSES)
        }

        every { suspensionRepository.findFirstByAssociationIdAndLiftedAtIsNull(associationId) } returns BillingSuspension(
            associationId = associationId, suspendedAt = Instant.parse("2027-01-05T09:00:00Z"), suspendedBy = userId, reason = "Impayé",
            formalNoticeSentOn = LocalDate.of(2026, 12, 20),
        )
        val summary = service().summary(userId)
        assertEquals(feb15, summary.dueInvoicesDebitOn)
        assertEquals(LocalDate.of(2027, 1, 5), summary.nonPaymentSuspendedOn)

        every {
            invoiceRepository.findByAssociationIdAndStatusInAndContestedAtIsNullOrderByPeriodMonthAsc(associationId, BillingTransferDueReader.DUE_CANDIDATE_STATUSES)
        } returns listOf(takenUp(BillingInvoiceStatus.SENT, feb15), takenUp(BillingInvoiceStatus.DEBITING, LocalDate.of(2027, 3, 15)))
        assertNull(service().summary(userId).dueInvoicesDebitOn)
    }

    // ── no provider ───────────────────────────────────────────────────────────────────────────────────────────────────

    @Test
    fun `reads the database only - no provider gateway nor client among its dependencies`() {
        val types = AssociationBillingService::class.java.declaredConstructors.flatMap { it.parameterTypes.toList() }
        val forbidden = Regex("Gateway|Client|Qonto|HelloAsso|Bridge|Mollie|Monerium")
        assertTrue(types.isNotEmpty())
        types.forEach { assertFalse(forbidden.containsMatchIn(it.simpleName), it.name) }
        // Its estimate comes from MonthlyInvoiceService, whose dependencies hold no gateway either.
        MonthlyInvoiceService::class.java.declaredConstructors.flatMap { it.parameterTypes.toList() }
            .forEach { assertFalse(forbidden.containsMatchIn(it.simpleName), it.name) }
    }
}
