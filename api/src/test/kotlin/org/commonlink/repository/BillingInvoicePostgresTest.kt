package org.commonlink.repository

import org.commonlink.entity.AssociationProfile
import org.commonlink.entity.BillingInvoiceIssueProblem
import org.commonlink.entity.BillingInvoiceSendChannel
import org.commonlink.entity.BillingInvoiceSettlement
import org.commonlink.entity.BillingInvoiceStatus
import org.commonlink.entity.Campaign
import org.commonlink.entity.CampaignStatus
import org.commonlink.entity.Donation
import org.commonlink.entity.DonorProfile
import org.commonlink.service.BillingCalculator
import org.commonlink.service.MonthlyInvoiceOutcome
import org.commonlink.service.MonthlyInvoiceService
import org.commonlink.service.MonthlyInvoiceWriteResult
import org.commonlink.service.MonthlyInvoiceIssueStore
import org.commonlink.service.MonthlyInvoiceWriter
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.dao.DataIntegrityViolationException
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.transaction.support.TransactionTemplate
import java.math.BigDecimal
import java.sql.Date
import java.sql.Timestamp
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.YearMonth
import java.time.ZoneOffset
import java.util.UUID
import java.util.concurrent.CyclicBarrier
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * V114, V116 and V117 on a real PostgreSQL (real Flyway from V1, `ddl-auto: validate`): the CHECK constraints, the unique
 * `(association, month)` and Qonto invoice id, the key on the billed donation, the native `ON CONFLICT` inserts of the
 * invoice and of the month run, the constraints and composite keys of the invoice lines, the whole
 * [MonthlyInvoiceWriter] path (invoice + lines + links, invoice = SQL sums of its lines), the invoice a late line cites,
 * two threads on the same association, the pass of [MonthlyInvoiceService] with its estimate on the same data, and a
 * late donation going to a line of its own on the next invoice. Billing sprint F4 (V117): every new CHECK refuses its
 * case while a consistent row of each status passes, the three conditional claims of the issue pass, the store's
 * change detection, the PDF inserted twice kept once, and the partial index. V118: the announced date required once
 * `SENT` and never before the due date, the issue instant required once `ISSUED`, the reason `QONTO_DELAYED`.
 *
 * The container is shared by every [RealPostgresTest] subclass and the pass scans every association: the billed months
 * are in 2001, before any donation another class writes, and every row written here is deleted after each test.
 */
class BillingInvoicePostgresTest : RealPostgresTest() {

    @Autowired private lateinit var userRepository: UserRepository
    @Autowired private lateinit var associationProfileRepository: AssociationProfileRepository
    @Autowired private lateinit var campaignRepository: CampaignRepository
    @Autowired private lateinit var donorProfileRepository: DonorProfileRepository
    @Autowired private lateinit var donationRepository: DonationRepository
    @Autowired private lateinit var invoiceRepository: BillingInvoiceRepository
    @Autowired private lateinit var linkRepository: BillingInvoiceDonationRepository
    @Autowired private lateinit var lineRepository: BillingInvoiceLineRepository
    @Autowired private lateinit var runRepository: BillingRunRepository
    @Autowired private lateinit var writer: MonthlyInvoiceWriter
    @Autowired private lateinit var service: MonthlyInvoiceService
    @Autowired private lateinit var store: MonthlyInvoiceIssueStore
    @Autowired private lateinit var documentRepository: BillingInvoiceDocumentRepository
    @Autowired private lateinit var transactionTemplate: TransactionTemplate
    @Autowired private lateinit var jdbc: JdbcTemplate

    /** March 2001 (Paris: winter time until 25 March, then summer time). */
    private val march = YearMonth.of(2001, 3)
    private val now = Instant.parse("2001-04-01T00:30:00Z")

    @AfterEach
    fun cleanUp() {
        service.clock = Clock.systemUTC()
        jdbc.update("DELETE FROM billing_invoice_documents")
        jdbc.update("DELETE FROM billing_invoice_donations")
        jdbc.update("DELETE FROM billing_invoice_lines")
        jdbc.update("DELETE FROM billing_invoices")
        jdbc.update("DELETE FROM billing_runs")
        jdbc.update(
            """
            DELETE FROM donations WHERE campaign_id IN (
                SELECT c.id FROM campaigns c JOIN association_profiles a ON a.id = c.association_id
                WHERE a.identifier = 'F3PG-TEST')
            """
        )
        jdbc.update(
            "DELETE FROM campaigns WHERE association_id IN (SELECT id FROM association_profiles WHERE identifier = 'F3PG-TEST')"
        )
        jdbc.update(
            "DELETE FROM donor_profiles WHERE user_id IN (SELECT id FROM users WHERE email LIKE 'f3pg-%@example.com')"
        )
        jdbc.update("DELETE FROM association_profiles WHERE identifier = 'F3PG-TEST'")
        jdbc.update("DELETE FROM users WHERE email LIKE 'f3pg-%@example.com'")
    }

    private fun association(): AssociationProfile {
        val user = userRepository.save(TestFixtures.associationUser(email = "f3pg-${UUID.randomUUID()}@example.com"))
        return associationProfileRepository.save(TestFixtures.associationProfile(user, identifier = "F3PG-TEST"))
    }

    private fun campaignOf(association: AssociationProfile): Campaign =
        campaignRepository.save(TestFixtures.campaign(association, status = CampaignStatus.ENDED))

    private fun donor(): DonorProfile {
        val user = userRepository.save(TestFixtures.donorUser(email = "f3pg-${UUID.randomUUID()}@example.com"))
        return donorProfileRepository.save(TestFixtures.donorProfile(user))
    }

    private fun donation(donor: DonorProfile, campaign: Campaign, amount: String, at: Instant): Donation =
        donationRepository.save(TestFixtures.donation(donor, campaign, amount = BigDecimal(amount), confirmedAt = at))

    /** Inserts an invoice row through plain JDBC, so that each constraint can be tried on its own. */
    private fun rawInsert(
        associationId: UUID,
        periodMonth: LocalDate = LocalDate.of(2001, 3, 1),
        base: String = "10.00",
        feeRate: String = "0.0800",
        net: String = "0.80",
        vat: String = "0.16",
        total: String = "0.96",
        status: String = "CALCULATED",
        qontoInvoiceId: String? = null,
    ): UUID {
        val id = UUID.randomUUID()
        jdbc.update(
            """
            INSERT INTO billing_invoices (id, association_id, period_month, base_amount, fee_rate, net_amount, vat_rate,
                                          vat_amount, total_amount, status, qonto_invoice_id, created_at, updated_at)
            VALUES (?, ?, ?, ?, ?, ?, 0.2000, ?, ?, ?, ?, ?, ?)
            """,
            id, associationId, Date.valueOf(periodMonth), BigDecimal(base), BigDecimal(feeRate), BigDecimal(net),
            BigDecimal(vat), BigDecimal(total), status, qontoInvoiceId, Timestamp.from(now), Timestamp.from(now),
        )
        return id
    }

    /** Inserts an invoice line through plain JDBC, so that each V116 constraint can be tried on its own. */
    private fun rawLine(
        invoiceId: UUID,
        periodMonth: LocalDate = LocalDate.of(2001, 3, 1),
        sourceMonth: LocalDate = periodMonth,
        base: String = "10.00",
        feeRate: String = "0.0800",
        net: String = "0.80",
        vat: String = "0.16",
        total: String = "0.96",
        referencedInvoiceId: UUID? = null,
    ): UUID {
        val id = UUID.randomUUID()
        jdbc.update(
            """
            INSERT INTO billing_invoice_lines (id, invoice_id, period_month, source_month, base_amount, fee_rate,
                                               net_amount, vat_rate, vat_amount, total_amount, referenced_invoice_id,
                                               created_at)
            VALUES (?, ?, ?, ?, ?, ?, ?, 0.2000, ?, ?, ?, ?)
            """,
            id, invoiceId, Date.valueOf(periodMonth), Date.valueOf(sourceMonth), BigDecimal(base), BigDecimal(feeRate),
            BigDecimal(net), BigDecimal(vat), BigDecimal(total), referencedInvoiceId, Timestamp.from(now),
        )
        return id
    }

    /**
     * Asserts, in SQL, that the invoice's base, net, VAT and total columns equal the sums of its lines, and that it has
     * [lineCount] lines.
     */
    private fun assertInvoiceIsTheSumOfItsLines(invoiceId: UUID, lineCount: Int) {
        val matching = jdbc.queryForObject(
            """
            SELECT COUNT(*)
            FROM billing_invoices i
            JOIN (SELECT invoice_id, COUNT(*) AS n, SUM(base_amount) AS base, SUM(net_amount) AS net,
                         SUM(vat_amount) AS vat, SUM(total_amount) AS total
                  FROM billing_invoice_lines
                  GROUP BY invoice_id) l ON l.invoice_id = i.id
            WHERE i.id = ?
              AND l.n = ?
              AND i.base_amount = l.base
              AND i.net_amount = l.net
              AND i.vat_amount = l.vat
              AND i.total_amount = l.total
            """,
            Long::class.java, invoiceId, lineCount,
        )
        assertEquals(1L, matching, "invoice $invoiceId is not the sum of its $lineCount lines")
    }

    /**
     * Inserts an invoice row with the F4 columns through plain JDBC (V117, V118), so that each new CHECK can be tried on
     * its own. The defaults make a consistent `SENT` row; the issue instant defaults to set for `ISSUED` and `SENT`, the
     * announced date for `SENT` only.
     */
    private fun rawIssueRow(
        associationId: UUID,
        status: String = "SENT",
        periodMonth: LocalDate = LocalDate.of(2001, 3, 1),
        qontoInvoiceId: String? = UUID.randomUUID().toString(),
        number: String? = "F-2001-001",
        issueDate: LocalDate? = LocalDate.of(2001, 4, 1),
        dueDate: LocalDate? = LocalDate.of(2001, 4, 15),
        issueRequestedAt: Instant? = now,
        claimedAt: Instant? = null,
        issueProblem: String? = null,
        sentAt: Instant? = now,
        sentChannel: String? = "EMAIL",
        announcedSettlement: String? = "DIRECT_DEBIT",
        issuedAt: Instant? = if (status == "ISSUED" || status == "SENT") now else null,
        announcedSettlementDate: LocalDate? = if (status == "SENT") LocalDate.of(2001, 4, 15) else null,
    ): UUID {
        val id = UUID.randomUUID()
        jdbc.update(
            """
            INSERT INTO billing_invoices (id, association_id, period_month, base_amount, fee_rate, net_amount, vat_rate,
                                          vat_amount, total_amount, status, qonto_invoice_id, qonto_invoice_number,
                                          issue_date, due_date, issue_requested_at, claimed_at, issue_problem, sent_at,
                                          sent_channel, announced_settlement, issued_at, announced_settlement_date,
                                          created_at, updated_at)
            VALUES (?, ?, ?, 10.00, 0.0800, 0.80, 0.2000, 0.16, 0.96, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
            """,
            id, associationId, Date.valueOf(periodMonth), status, qontoInvoiceId, number,
            issueDate?.let { Date.valueOf(it) }, dueDate?.let { Date.valueOf(it) },
            issueRequestedAt?.let { Timestamp.from(it) }, claimedAt?.let { Timestamp.from(it) }, issueProblem,
            sentAt?.let { Timestamp.from(it) }, sentChannel, announcedSettlement, issuedAt?.let { Timestamp.from(it) },
            announcedSettlementDate?.let { Date.valueOf(it) }, Timestamp.from(now), Timestamp.from(now),
        )
        return id
    }

    @Test
    fun `V117 and V118 - each consistency CHECK refuses its case, a consistent row of each status and a bare CALCULATED pass`() {
        val a = association().id!!
        fun refused(label: String, insert: () -> Unit) =
            assertThrows(DataIntegrityViolationException::class.java, { insert() }, label)

        refused("unknown status") { rawIssueRow(a, status = "PAID") }
        refused("ISSUING without first attempt") { rawIssueRow(a, status = "ISSUING", issueRequestedAt = null) }
        refused("ISSUING without dates") { rawIssueRow(a, status = "ISSUING", issueDate = null) }
        refused("ISSUED without number") { rawIssueRow(a, status = "ISSUED", number = null) }
        refused("ISSUED without Qonto id") { rawIssueRow(a, status = "ISSUED", qontoInvoiceId = null) }
        refused("SENT without due date") { rawIssueRow(a, dueDate = null) }
        refused("SENT without sent_at") { rawIssueRow(a, sentAt = null) }
        refused("SENT without channel") { rawIssueRow(a, sentChannel = null) }
        refused("SENT without announced settlement") { rawIssueRow(a, announcedSettlement = null) }
        refused("BLOCKED without reason") { rawIssueRow(a, status = "BLOCKED") }
        refused("unknown reason") { rawIssueRow(a, status = "BLOCKED", issueProblem = "LATE") }
        refused("unknown channel") { rawIssueRow(a, sentChannel = "POST") }
        refused("unknown settlement") { rawIssueRow(a, announcedSettlement = "CARD") }
        refused("due date on the issue date") { rawIssueRow(a, dueDate = LocalDate.of(2001, 4, 1)) }
        refused("due date before the issue date") { rawIssueRow(a, dueDate = LocalDate.of(2001, 3, 31)) }
        refused("SENT without announced date") { rawIssueRow(a, announcedSettlementDate = null) }
        refused("announced date before the due date") { rawIssueRow(a, announcedSettlementDate = LocalDate.of(2001, 4, 14)) }
        refused("SENT without issue instant") { rawIssueRow(a, issuedAt = null) }
        refused("ISSUED without issue instant") { rawIssueRow(a, status = "ISSUED", sentAt = null, sentChannel = null,
            announcedSettlement = null, issuedAt = null) }

        rawInsert(a, periodMonth = LocalDate.of(2001, 1, 1))
        rawIssueRow(a, status = "CALCULATED", periodMonth = LocalDate.of(2001, 2, 1), qontoInvoiceId = null, number = null,
            issueDate = null, dueDate = null, issueRequestedAt = null, sentAt = null, sentChannel = null, announcedSettlement = null,
            issueProblem = "NO_CONTACT_EMAIL")
        rawIssueRow(a, status = "ISSUING", periodMonth = LocalDate.of(2001, 3, 1), qontoInvoiceId = null, number = null,
            claimedAt = now, sentAt = null, sentChannel = null, announcedSettlement = null)
        rawIssueRow(a, status = "ISSUED", periodMonth = LocalDate.of(2001, 4, 1), sentAt = null, sentChannel = null,
            announcedSettlement = null, issueProblem = "EMAIL_FAILED")
        rawIssueRow(a, status = "SENT", periodMonth = LocalDate.of(2001, 5, 1), dueDate = LocalDate.of(2001, 4, 2),
            sentChannel = "E_INVOICE", announcedSettlement = "TRANSFER")
        rawIssueRow(a, status = "BLOCKED", periodMonth = LocalDate.of(2001, 6, 1), qontoInvoiceId = null, number = null,
            sentAt = null, sentChannel = null, announcedSettlement = null, issueProblem = "AMBIGUOUS_QONTO_MATCH")
        rawIssueRow(a, status = "ISSUED", periodMonth = LocalDate.of(2001, 7, 1), sentAt = null, sentChannel = null,
            announcedSettlement = null, issueProblem = "QONTO_DELAYED")
        rawIssueRow(a, status = "SENT", periodMonth = LocalDate.of(2001, 8, 1), announcedSettlementDate = LocalDate.of(2001, 5, 15))
        assertEquals(8, invoiceRepository.findByAssociationIdOrderByPeriodMonthDesc(a).size)
    }

    @Test
    fun `V117 - claims - CALCULATED taken once, ISSUING only once its lease ended, ISSUED unless a live lease`() {
        val a = association().id!!
        val calculated = rawInsert(a)
        val issueDate = LocalDate.of(2001, 4, 1)
        val dueDate = LocalDate.of(2001, 4, 15)
        val later = now.plusSeconds(60)

        assertTrue(store.claimForIssue(calculated, now, issueDate, dueDate))
        assertFalse(store.claimForIssue(calculated, later, issueDate, dueDate), "a second claim gets nothing")
        val issuing = invoiceRepository.findById(calculated).get()
        assertEquals(BillingInvoiceStatus.ISSUING, issuing.status)
        assertEquals(now, issuing.claimedAt)
        assertEquals(now, issuing.issueRequestedAt)
        assertEquals(issueDate, issuing.issueDate)
        assertEquals(dueDate, issuing.dueDate)

        assertFalse(store.claimIssuing(calculated, later, later.minusSeconds(600)), "lease of 10 min not ended")
        val afterLease = now.plusSeconds(601)
        assertTrue(store.claimIssuing(calculated, afterLease, afterLease.minusSeconds(600)))
        assertEquals(afterLease, invoiceRepository.findById(calculated).get().claimedAt)
        assertEquals(now, invoiceRepository.findById(calculated).get().issueRequestedAt, "first attempt kept")

        // Back to CALCULATED then taken again: the first attempt is kept (COALESCE).
        assertTrue(store.backToCalculated(calculated, afterLease, BillingInvoiceIssueProblem.QONTO_INVOICE_REFUSED))
        assertTrue(store.claimForIssue(calculated, afterLease.plusSeconds(1), issueDate, dueDate))
        assertEquals(now, invoiceRepository.findById(calculated).get().issueRequestedAt)

        val issued = rawIssueRow(a, status = "ISSUED", periodMonth = LocalDate.of(2001, 4, 1), sentAt = null, sentChannel = null,
            announcedSettlement = null)
        assertTrue(store.claimForSending(issued, now, now.minusSeconds(600)), "no lease yet")
        assertFalse(store.claimForSending(issued, later, later.minusSeconds(600)), "live lease of another instance")
        assertTrue(store.claimForSending(issued, afterLease, afterLease.minusSeconds(600)), "lease ended")
        assertFalse(store.claimForSending(calculated, afterLease, afterLease), "only an ISSUED invoice is taken for sending")
    }

    @Test
    fun `V117 and V118 - store - a reason is reported changed once, SENT columns and announced date written, PDF kept once`() {
        val a = association().id!!
        val issued = rawIssueRow(a, status = "ISSUED", sentAt = null, sentChannel = null, announcedSettlement = null, claimedAt = now)

        assertTrue(store.recordProblem(issued, BillingInvoiceStatus.ISSUED, BillingInvoiceIssueProblem.EMAIL_FAILED, now))
        assertFalse(store.recordProblem(issued, BillingInvoiceStatus.ISSUED, BillingInvoiceIssueProblem.EMAIL_FAILED, now))
        assertFalse(store.recordProblem(issued, BillingInvoiceStatus.CALCULATED, BillingInvoiceIssueProblem.NO_CONTACT_EMAIL, now))
        assertTrue(store.recordProblem(issued, BillingInvoiceStatus.ISSUED, BillingInvoiceIssueProblem.QONTO_DELAYED, now))
        assertEquals(BillingInvoiceIssueProblem.QONTO_DELAYED, invoiceRepository.findById(issued).get().issueProblem)
        assertNull(invoiceRepository.findById(issued).get().claimedAt, "recording a reason releases the lease")

        val pdf = byteArrayOf(37, 80, 68, 70, 45, 9)
        assertTrue(store.storePdf(issued, "facture-F-2001-001.pdf", pdf, now))
        assertFalse(store.storePdf(issued, "facture-F-2001-001.pdf", byteArrayOf(1), now))
        assertEquals(1L, jdbc.queryForObject("SELECT COUNT(*) FROM billing_invoice_documents WHERE invoice_id = ?", Long::class.java, issued))
        assertTrue(pdf.contentEquals(documentRepository.findById(issued).get().pdfBytes))

        val sentAt = now.plusSeconds(30)
        val moved = LocalDate.of(2001, 5, 15)
        assertTrue(store.markSent(issued, sentAt, BillingInvoiceSendChannel.E_INVOICE, BillingInvoiceSettlement.TRANSFER, moved))
        assertFalse(store.markSent(issued, sentAt, BillingInvoiceSendChannel.EMAIL, BillingInvoiceSettlement.DIRECT_DEBIT, LocalDate.of(2001, 4, 15)))
        val sent = invoiceRepository.findById(issued).get()
        assertEquals(BillingInvoiceStatus.SENT, sent.status)
        assertEquals(sentAt, sent.sentAt)
        assertEquals(BillingInvoiceSendChannel.E_INVOICE, sent.sentChannel)
        assertEquals(BillingInvoiceSettlement.TRANSFER, sent.announcedSettlement)
        assertEquals(moved, sent.announcedSettlementDate)
        assertEquals(LocalDate.of(2001, 4, 15), sent.dueDate, "the printed due date is kept")
        assertNull(sent.issueProblem)
        assertEquals(
            "billing_invoices",
            jdbc.queryForObject(
                "SELECT tablename FROM pg_indexes WHERE indexname = 'idx_billing_invoices_in_progress'", String::class.java,
            ),
        )
    }

    private fun insertIfAbsent(associationId: UUID, month: YearMonth): Int = transactionTemplate.execute {
        val amounts = BillingCalculator.compute(listOf(BigDecimal("10.00")))
        invoiceRepository.insertIfAbsent(
            UUID.randomUUID(), associationId, month.atDay(1), amounts.base, amounts.feeRate, amounts.net,
            amounts.vatRate, amounts.vat, amounts.total, now,
        )
    }!!

    @Test
    fun `CHECK constraints refuse an unknown status, a wrong total, a day other than the 1st, a zero base, a rate of 1`() {
        val associationId = association().id!!

        assertThrows(DataIntegrityViolationException::class.java) { rawInsert(associationId, status = "ARCHIVED") }
        assertThrows(DataIntegrityViolationException::class.java) { rawInsert(associationId, total = "0.97") }
        assertThrows(DataIntegrityViolationException::class.java) {
            rawInsert(associationId, periodMonth = LocalDate.of(2001, 3, 2))
        }
        assertThrows(DataIntegrityViolationException::class.java) { rawInsert(associationId, base = "0.00") }
        assertThrows(DataIntegrityViolationException::class.java) { rawInsert(associationId, feeRate = "1.0000") }
        rawInsert(associationId)
        assertEquals(BillingInvoiceStatus.CALCULATED, invoiceRepository.findByAssociationIdAndPeriodMonth(associationId, march)!!.status)
    }

    @Test
    fun `one invoice per association and month - a plain duplicate is refused, ON CONFLICT returns 0`() {
        val associationId = association().id!!

        assertEquals(1, insertIfAbsent(associationId, march))
        assertEquals(0, insertIfAbsent(associationId, march))
        assertThrows(DataIntegrityViolationException::class.java) { rawInsert(associationId) }
        assertEquals(1, insertIfAbsent(associationId, march.plusMonths(1)))
    }

    @Test
    fun `the Qonto invoice id is unique once set, several invoices may still have none`() {
        val a = association().id!!
        val b = association().id!!
        rawInsert(a, qontoInvoiceId = "qi-1")
        rawInsert(a, periodMonth = LocalDate.of(2001, 4, 1))
        rawInsert(b)

        assertThrows(DataIntegrityViolationException::class.java) {
            rawInsert(b, periodMonth = LocalDate.of(2001, 4, 1), qontoInvoiceId = "qi-1")
        }
    }

    @Test
    fun `the columns left to F4 to F6 round-trip, empty then filled`() {
        val associationId = association().id!!
        val id = rawInsert(associationId)
        val empty = invoiceRepository.findById(id).get()
        assertNull(empty.qontoInvoiceId)
        assertNull(empty.qontoInvoiceNumber)
        assertNull(empty.issueDate)
        assertNull(empty.dueDate)
        assertNull(empty.paidAt)

        val paidAt = Instant.parse("2001-04-17T10:15:30.123456Z")
        val updatedAt = Instant.parse("2001-04-17T10:15:31.654321Z")
        empty.qontoInvoiceId = "qi-roundtrip"
        empty.qontoInvoiceNumber = "F-2001-001"
        empty.issueDate = LocalDate.of(2001, 4, 1)
        empty.dueDate = LocalDate.of(2001, 4, 15)
        empty.paidAt = paidAt
        empty.updatedAt = updatedAt
        invoiceRepository.saveAndFlush(empty)

        val filled = invoiceRepository.findById(id).get()
        assertEquals("qi-roundtrip", filled.qontoInvoiceId)
        assertEquals("F-2001-001", filled.qontoInvoiceNumber)
        assertEquals(LocalDate.of(2001, 4, 1), filled.issueDate)
        assertEquals(LocalDate.of(2001, 4, 15), filled.dueDate)
        assertEquals(paidAt, filled.paidAt)
        assertEquals(updatedAt, filled.updatedAt)
        assertEquals(now, filled.createdAt)
        assertEquals(march, filled.periodMonth)
        assertEquals(associationId, filled.associationId)
    }

    @Test
    fun `an association's invoices are read newest month first`() {
        val associationId = association().id!!
        val january = rawInsert(associationId, periodMonth = LocalDate.of(2001, 1, 1))
        val march = rawInsert(associationId, periodMonth = LocalDate.of(2001, 3, 1))
        val february = rawInsert(associationId, periodMonth = LocalDate.of(2001, 2, 1))

        assertEquals(
            listOf(march, february, january),
            invoiceRepository.findByAssociationIdOrderByPeriodMonthDesc(associationId).map { it.id },
        )
    }

    @Test
    fun `a donation is linked to one invoice at most`() {
        val association = association()
        val donation = donation(donor(), campaignOf(association), "10.00", Instant.parse("2001-03-10T10:00:00Z"))
        val first = rawInsert(association.id!!)
        val second = rawInsert(association.id!!, periodMonth = LocalDate.of(2001, 4, 1))

        assertEquals(1, transactionTemplate.execute { linkRepository.link(first, listOf(donation.id!!)) })
        assertThrows(DataIntegrityViolationException::class.java) {
            transactionTemplate.execute { linkRepository.link(second, listOf(donation.id!!)) }
        }
        assertEquals(listOf(donation.id), linkRepository.findByInvoiceId(first).map { it.donationId })
        assertTrue(linkRepository.findByInvoiceId(second).isEmpty())
    }

    @Test
    fun `month run - ON CONFLICT returns 0 the second time, completed once`() {
        val key = LocalDate.of(2001, 3, 1)

        assertEquals(1, runRepository.insertIfMissing(key, now))
        assertEquals(0, runRepository.insertIfMissing(key, now.plusSeconds(60)))
        assertNull(runRepository.findById(key).get().completedAt)
        assertEquals(1, runRepository.markCompleted(key, now.plusSeconds(120)))
        assertEquals(0, runRepository.markCompleted(key, now.plusSeconds(180)))

        val run = runRepository.findById(key).get()
        assertEquals(now, run.startedAt)
        assertEquals(now.plusSeconds(120), run.completedAt)
    }

    @Test
    fun `writer - invoice written with its lines and links, base = sum of the links, a replay writes nothing`() {
        val association = association()
        val donor = donor()
        val campaign = campaignOf(association)
        val d1 = donation(donor, campaign, "10.05", Instant.parse("2001-03-01T00:00:00Z"))
        val d2 = donation(donor, campaign, "10.05", Instant.parse("2001-03-31T21:59:59Z"))
        val d3 = donation(donor, campaign, "10.05", Instant.parse("2001-02-20T12:00:00Z"))
        donation(donor, campaign, "99.00", Instant.parse("2001-03-31T22:00:00Z"))

        // d3 is a February donation and February has no invoice: a late line that cites nothing.
        assertEquals(
            MonthlyInvoiceWriteResult(MonthlyInvoiceOutcome.CREATED, lateLines = 1, unreferencedLateLines = 1),
            writer.writeFor(association.id!!, march, now),
        )

        val invoice = invoiceRepository.findByAssociationIdAndPeriodMonth(association.id!!, march)!!
        assertEquals(BigDecimal("30.15"), invoice.baseAmount)
        assertEquals(BigDecimal("0.0800"), invoice.feeRate)
        assertEquals(BigDecimal("2.41"), invoice.netAmount)
        assertEquals(BigDecimal("0.2000"), invoice.vatRate)
        assertEquals(BigDecimal("0.48"), invoice.vatAmount)
        assertEquals(BigDecimal("2.89"), invoice.totalAmount)
        assertEquals(BillingInvoiceStatus.CALCULATED, invoice.status)
        assertEquals(now, invoice.createdAt)
        assertEquals(now, invoice.updatedAt)
        assertNull(invoice.qontoInvoiceId)
        val linked = linkRepository.findByInvoiceId(invoice.id).map { it.donationId }.toSet()
        assertEquals(setOf(d1.id, d2.id, d3.id), linked)
        val linkedSum = jdbc.queryForObject(
            "SELECT SUM(d.amount) FROM donations d JOIN billing_invoice_donations b ON b.donation_id = d.id WHERE b.invoice_id = ?",
            BigDecimal::class.java, invoice.id,
        )
        assertEquals(invoice.baseAmount, linkedSum)

        // February line 10,05 → 0,80 / 0,16 / 0,96; March line 20,10 → 1,61 / 0,32 / 1,93.
        val lines = lineRepository.findByInvoiceIdOrderBySourceMonthAsc(invoice.id)
        assertEquals(listOf(YearMonth.of(2001, 2), march), lines.map { it.sourceMonth })
        assertEquals(listOf(true, false), lines.map { it.isLate() })
        assertEquals(listOf(null, null), lines.map { it.referencedInvoiceId })
        assertEquals(listOf(BigDecimal("0.96"), BigDecimal("1.93")), lines.map { it.totalAmount })
        assertInvoiceIsTheSumOfItsLines(invoice.id, 2)

        assertEquals(MonthlyInvoiceOutcome.NOTHING_TO_BILL, writer.writeFor(association.id!!, march, now).outcome)
        donation(donor, campaign, "5.00", Instant.parse("2001-03-15T10:00:00Z"))
        assertEquals(MonthlyInvoiceOutcome.ALREADY_INVOICED, writer.writeFor(association.id!!, march, now).outcome)
        assertEquals(1, invoiceRepository.findByAssociationIdOrderByPeriodMonthDesc(association.id!!).size)
        assertEquals(2, lineRepository.findByInvoiceIdOrderBySourceMonthAsc(invoice.id).size)
    }

    @Test
    fun `writer - a late donation of February goes to a line of its own citing the February invoice, every column round-trips`() {
        val association = association()
        val donor = donor()
        val campaign = campaignOf(association)
        donation(donor, campaign, "10.00", Instant.parse("2001-02-10T10:00:00Z"))
        assertEquals(MonthlyInvoiceOutcome.CREATED, writer.writeFor(association.id!!, YearMonth.of(2001, 2), now).outcome)
        val february = invoiceRepository.findByAssociationIdAndPeriodMonth(association.id!!, YearMonth.of(2001, 2))!!
        // 28 February 23:50 Paris, confirmed after February was invoiced; then a March donation of the same amount.
        val late = donation(donor, campaign, "1.07", Instant.parse("2001-02-28T22:50:00Z"))
        val onTime = donation(donor, campaign, "1.07", Instant.parse("2001-03-12T10:00:00Z"))
        val createdAt = Instant.parse("2001-04-01T00:30:00.123456Z")

        assertEquals(
            MonthlyInvoiceWriteResult(MonthlyInvoiceOutcome.CREATED, lateLines = 1, unreferencedLateLines = 0),
            writer.writeFor(association.id!!, march, createdAt),
        )

        val invoice = invoiceRepository.findByAssociationIdAndPeriodMonth(association.id!!, march)!!
        // Two lines of 1,07 rounded each: 0,18 / 0,04 / 0,22 (a single line of 2,14 would give 0,20).
        assertEquals(BigDecimal("2.14"), invoice.baseAmount)
        assertEquals(BigDecimal("0.18"), invoice.netAmount)
        assertEquals(BigDecimal("0.04"), invoice.vatAmount)
        assertEquals(BigDecimal("0.22"), invoice.totalAmount)
        assertInvoiceIsTheSumOfItsLines(invoice.id, 2)
        assertEquals(setOf(late.id, onTime.id), linkRepository.findByInvoiceId(invoice.id).map { it.donationId }.toSet())

        val (lateLine, monthLine) = lineRepository.findByInvoiceIdOrderBySourceMonthAsc(invoice.id)
        assertEquals(invoice.id, lateLine.invoiceId)
        assertEquals(march, lateLine.periodMonth)
        assertEquals(YearMonth.of(2001, 2), lateLine.sourceMonth)
        assertEquals(BigDecimal("1.07"), lateLine.baseAmount)
        assertEquals(BigDecimal("0.0800"), lateLine.feeRate)
        assertEquals(BigDecimal("0.09"), lateLine.netAmount)
        assertEquals(BigDecimal("0.2000"), lateLine.vatRate)
        assertEquals(BigDecimal("0.02"), lateLine.vatAmount)
        assertEquals(BigDecimal("0.11"), lateLine.totalAmount)
        assertEquals(february.id, lateLine.referencedInvoiceId)
        assertEquals(createdAt, lateLine.createdAt)
        assertEquals(march, monthLine.sourceMonth)
        assertNull(monthLine.referencedInvoiceId)
        assertEquals(createdAt, monthLine.createdAt)
        // The February invoice is untouched and has its own single month line.
        assertEquals(listOf(YearMonth.of(2001, 2)), lineRepository.findByInvoiceIdOrderBySourceMonthAsc(february.id).map { it.sourceMonth })
    }

    @Test
    fun `writer - a late donation alone, its month without invoice - one single line, late, citing nothing`() {
        val association = association()
        // 28 February 23:58 Paris, the association's only donation: February was never invoiced for it.
        val late = donation(donor(), campaignOf(association), "12.00", Instant.parse("2001-02-28T22:58:00Z"))

        assertEquals(
            MonthlyInvoiceWriteResult(MonthlyInvoiceOutcome.CREATED, lateLines = 1, unreferencedLateLines = 1),
            writer.writeFor(association.id!!, march, now),
        )

        val invoice = invoiceRepository.findByAssociationIdAndPeriodMonth(association.id!!, march)!!
        val line = lineRepository.findByInvoiceIdOrderBySourceMonthAsc(invoice.id).single()
        assertEquals(YearMonth.of(2001, 2), line.sourceMonth)
        assertTrue(line.isLate())
        assertNull(line.referencedInvoiceId)
        assertInvoiceIsTheSumOfItsLines(invoice.id, 1)
        assertEquals(listOf(late.id), linkRepository.findByInvoiceId(invoice.id).map { it.donationId })
    }

    @Test
    fun `invoice line CHECK constraints - day other than the 1st, zero base, rate of 1, wrong total, future month, month line citing`() {
        val associationId = association().id!!
        val invoiceId = rawInsert(associationId)

        assertThrows(DataIntegrityViolationException::class.java) {
            rawLine(invoiceId, sourceMonth = LocalDate.of(2001, 2, 2))
        }
        assertThrows(DataIntegrityViolationException::class.java) { rawLine(invoiceId, base = "0.00") }
        assertThrows(DataIntegrityViolationException::class.java) { rawLine(invoiceId, feeRate = "1.0000") }
        assertThrows(DataIntegrityViolationException::class.java) { rawLine(invoiceId, total = "0.97") }
        assertThrows(DataIntegrityViolationException::class.java) {
            rawLine(invoiceId, sourceMonth = LocalDate.of(2001, 4, 1))
        }
        // The month line citing an invoice of its own month (the key itself would accept it): only the CHECK refuses it.
        assertThrows(DataIntegrityViolationException::class.java) { rawLine(invoiceId, referencedInvoiceId = invoiceId) }
        rawLine(invoiceId)
        assertEquals(1, lineRepository.findByInvoiceIdOrderBySourceMonthAsc(invoiceId).size)
    }

    @Test
    fun `invoice line keys - one line per source month, period of the invoice, cited invoice of the source month and existing`() {
        val associationId = association().id!!
        val marchInvoice = rawInsert(associationId)
        val februaryInvoice = rawInsert(associationId, periodMonth = LocalDate.of(2001, 2, 1))
        rawLine(marchInvoice)

        assertThrows(DataIntegrityViolationException::class.java) { rawLine(marchInvoice) }
        assertThrows(DataIntegrityViolationException::class.java) {
            rawLine(marchInvoice, periodMonth = LocalDate.of(2001, 4, 1), sourceMonth = LocalDate.of(2001, 2, 1))
        }
        assertThrows(DataIntegrityViolationException::class.java) {
            rawLine(marchInvoice, sourceMonth = LocalDate.of(2001, 1, 1), referencedInvoiceId = februaryInvoice)
        }
        assertThrows(DataIntegrityViolationException::class.java) {
            rawLine(marchInvoice, sourceMonth = LocalDate.of(2001, 2, 1), referencedInvoiceId = UUID.randomUUID())
        }
        rawLine(marchInvoice, sourceMonth = LocalDate.of(2001, 2, 1), referencedInvoiceId = februaryInvoice)
        rawLine(marchInvoice, sourceMonth = LocalDate.of(2001, 1, 1))

        assertEquals(
            listOf(YearMonth.of(2001, 1), YearMonth.of(2001, 2), march),
            lineRepository.findByInvoiceIdOrderBySourceMonthAsc(marchInvoice).map { it.sourceMonth },
        )
    }

    @Test
    fun `two threads on the same association and month - one invoice, its donations linked once, no exception`() {
        val association = association()
        val donor = donor()
        val campaign = campaignOf(association)
        val donations = (1..20).map { donation(donor, campaign, "7.30", Instant.parse("2001-03-${10 + it % 10}T10:00:00Z")) }

        val outcomes = race(List(2) { association.id!! })

        assertEquals(1, outcomes.count { it == MonthlyInvoiceOutcome.CREATED })
        val invoices = invoiceRepository.findByAssociationIdOrderByPeriodMonthDesc(association.id!!)
        assertEquals(1, invoices.size)
        assertEquals(BigDecimal("146.00"), invoices.single().baseAmount)
        assertEquals(donations.map { it.id }.toSet(), linkRepository.findByInvoiceId(invoices.single().id).map { it.donationId }.toSet())
        assertInvoiceIsTheSumOfItsLines(invoices.single().id, 1)
    }

    @Test
    fun `two associations in parallel - two invoices`() {
        val a = association()
        val b = association()
        val donor = donor()
        donation(donor, campaignOf(a), "100.00", Instant.parse("2001-03-05T10:00:00Z"))
        donation(donor, campaignOf(b), "200.00", Instant.parse("2001-03-06T10:00:00Z"))

        val outcomes = race(listOf(a.id!!, b.id!!))

        assertEquals(listOf(MonthlyInvoiceOutcome.CREATED, MonthlyInvoiceOutcome.CREATED), outcomes)
        assertEquals(BigDecimal("8.00"), invoiceRepository.findByAssociationIdAndPeriodMonth(a.id!!, march)!!.netAmount)
        assertEquals(BigDecimal("16.00"), invoiceRepository.findByAssociationIdAndPeriodMonth(b.id!!, march)!!.netAmount)
    }

    /** Runs [MonthlyInvoiceWriter.writeFor] for March on each association at once; rethrows any thread's failure. */
    private fun race(associationIds: List<UUID>): List<MonthlyInvoiceOutcome> {
        val barrier = CyclicBarrier(associationIds.size)
        val pool = Executors.newFixedThreadPool(associationIds.size)
        try {
            val futures = associationIds.map { id ->
                pool.submit<MonthlyInvoiceOutcome> {
                    barrier.await(10, TimeUnit.SECONDS)
                    writer.writeFor(id, march, now).outcome
                }
            }
            return futures.map { it.get(30, TimeUnit.SECONDS) }
        } finally {
            pool.shutdownNow()
        }
    }

    @Test
    fun `the estimate during the month equals the invoice the pass writes on the same data, a late donation goes to the next invoice`() {
        val association = association()
        val donor = donor()
        val campaign = campaignOf(association)
        donation(donor, campaign, "1.63", Instant.parse("2001-03-02T09:00:00Z"))
        donation(donor, campaign, "250.00", Instant.parse("2001-03-26T09:00:00Z"))
        donation(donor, campaign, "40.10", Instant.parse("2001-03-31T21:30:00Z"))

        val estimate = service.estimate(association.id!!, Instant.parse("2001-03-31T21:45:00Z"))!!
        service.clock = Clock.fixed(now, ZoneOffset.UTC)
        val report = service.run()!!

        assertEquals(march, report.month)
        assertEquals(1, report.created)
        assertEquals(0, report.failed)
        assertEquals(0, report.belowFloorDonations)
        val invoice = invoiceRepository.findByAssociationIdAndPeriodMonth(association.id!!, march)!!
        assertEquals(estimate.base, invoice.baseAmount)
        assertEquals(estimate.net, invoice.netAmount)
        assertEquals(estimate.vat, invoice.vatAmount)
        assertEquals(estimate.total, invoice.totalAmount)
        assertEquals(3, linkRepository.findByInvoiceId(invoice.id).size)
        assertNotNull(runRepository.findById(march.atDay(1)).get().completedAt)
        assertNull(service.run())

        // Collected on 31 March at 23:50 Paris, confirmed after March was closed: it goes to the April invoice, on a line
        // of its own that cites the March invoice. Two lines of 1,07: 0,22, where a single line of 2,14 would give 0,20.
        val late = donation(donor, campaign, "1.07", Instant.parse("2001-03-31T21:50:00Z"))
        donation(donor, campaign, "1.07", Instant.parse("2001-04-10T09:00:00Z"))
        val aprilEstimate = service.estimate(association.id!!, Instant.parse("2001-04-20T09:00:00Z"))!!
        service.clock = Clock.fixed(Instant.parse("2001-05-01T00:00:00Z"), ZoneOffset.UTC)
        val aprilReport = service.run()!!
        assertEquals(1, aprilReport.created)
        assertEquals(1, aprilReport.lateLines)
        assertEquals(0, aprilReport.unreferencedLateLines)

        val april = invoiceRepository.findByAssociationIdAndPeriodMonth(association.id!!, march.plusMonths(1))!!
        assertEquals(BigDecimal("2.14"), april.baseAmount)
        assertEquals(BigDecimal("0.22"), april.totalAmount)
        assertEquals(aprilEstimate.base, april.baseAmount)
        assertEquals(aprilEstimate.net, april.netAmount)
        assertEquals(aprilEstimate.vat, april.vatAmount)
        assertEquals(aprilEstimate.total, april.totalAmount)
        assertEquals(2, aprilEstimate.donationCount)
        assertTrue(late.id in linkRepository.findByInvoiceId(april.id).map { it.donationId })
        assertInvoiceIsTheSumOfItsLines(april.id, 2)
        val aprilLines = lineRepository.findByInvoiceIdOrderBySourceMonthAsc(april.id)
        assertEquals(listOf(march, march.plusMonths(1)), aprilLines.map { it.sourceMonth })
        assertEquals(listOf(invoice.id, null), aprilLines.map { it.referencedInvoiceId })
    }
}
