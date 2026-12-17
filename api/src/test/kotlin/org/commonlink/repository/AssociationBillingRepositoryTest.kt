package org.commonlink.repository

import jakarta.persistence.EntityManager
import org.commonlink.entity.AssociationProfile
import org.commonlink.entity.BillingInvoice
import org.commonlink.entity.BillingInvoiceDocument
import org.commonlink.entity.BillingInvoiceDonation
import org.commonlink.entity.BillingInvoiceLine
import org.commonlink.entity.BillingInvoiceNotice
import org.commonlink.entity.BillingInvoiceNoticeKind
import org.commonlink.entity.BillingInvoiceSettlementProblem
import org.commonlink.entity.BillingInvoiceStatus
import org.commonlink.entity.Campaign
import org.commonlink.entity.CampaignStatus
import org.commonlink.entity.Donation
import org.commonlink.entity.DonorProfile
import org.commonlink.service.BillingInvoiceDisplay
import org.commonlink.service.BillingPeriod
import org.commonlink.service.BillingTransferDueReader
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.testcontainers.context.ImportTestcontainers
import org.springframework.data.domain.PageRequest
import org.springframework.data.domain.Sort
import java.math.BigDecimal
import java.time.Instant
import java.time.YearMonth
import java.util.UUID

/**
 * Every new read of the association's Billing screen (billing sprint F8, part 1), executed on the H2 of profile `test`
 * (portable JPQL and derived queries): the estimate's detail read returns the same donations as the pass's read, an
 * invoice's donations with their campaign grouped under its lines (each group summing to the line's base), the page of
 * visible invoices sorted and paged in the query, the ownership and visibility read, the transfer candidates, the notices
 * sent of a page, and the PDF ids of a page.
 */
@ImportTestcontainers(TestcontainersConfig::class)
class AssociationBillingRepositoryTest(
    @Autowired private val userRepository: UserRepository,
    @Autowired private val donorProfileRepository: DonorProfileRepository,
    @Autowired private val associationProfileRepository: AssociationProfileRepository,
    @Autowired private val campaignRepository: CampaignRepository,
    @Autowired private val donationRepository: DonationRepository,
    @Autowired private val invoiceRepository: BillingInvoiceRepository,
    @Autowired private val invoiceDonationRepository: BillingInvoiceDonationRepository,
    @Autowired private val lineRepository: BillingInvoiceLineRepository,
    @Autowired private val noticeRepository: BillingInvoiceNoticeRepository,
    @Autowired private val documentRepository: BillingInvoiceDocumentRepository,
    @Autowired private val entityManager: EntityManager,
) : AbstractRepositoryTest() {

    private val now = Instant.parse("2027-01-10T09:00:00Z")

    private lateinit var donor: DonorProfile
    private lateinit var association: AssociationProfile
    private lateinit var winter: Campaign
    private lateinit var food: Campaign

    @BeforeEach
    fun setUp() {
        val donorUser = userRepository.save(TestFixtures.donorUser(email = "f8-donor@example.com"))
        donor = donorProfileRepository.save(TestFixtures.donorProfile(donorUser))
        association = association("f8-a")
        winter = campaignRepository.save(TestFixtures.campaign(association, name = "Hiver solidaire", status = CampaignStatus.LIVE))
        food = campaignRepository.save(TestFixtures.campaign(association, name = "Banque alimentaire", status = CampaignStatus.LIVE))
    }

    private fun association(tag: String): AssociationProfile {
        val user = userRepository.save(TestFixtures.associationUser(email = "$tag@example.com"))
        return associationProfileRepository.save(
            TestFixtures.associationProfile(user, name = tag, identifier = (100_000_000..999_999_999).random().toString()),
        )
    }

    private fun donation(at: String, amount: String, on: Campaign = winter): Donation =
        donationRepository.save(TestFixtures.donation(donor, on, amount = BigDecimal(amount), confirmedAt = Instant.parse(at)))

    private fun invoice(
        period: YearMonth,
        status: BillingInvoiceStatus,
        total: String = "9.60",
        associationId: UUID = association.id!!,
        base: String = "100.00",
        id: UUID = UUID.randomUUID(),
        problem: BillingInvoiceSettlementProblem? = null,
    ): BillingInvoice {
        val invoice = BillingInvoice(
            id = id, associationId = associationId, periodMonth = period, baseAmount = BigDecimal(base),
            feeRate = BigDecimal("0.0800"), netAmount = BigDecimal("8.00"), vatRate = BigDecimal("0.2000"),
            vatAmount = BigDecimal("1.60"), totalAmount = BigDecimal(total), status = status, createdAt = now, updatedAt = now,
        ).apply { settlementProblem = problem }
        entityManager.persist(invoice)
        entityManager.flush()
        return invoice
    }

    private fun line(invoice: BillingInvoice, source: YearMonth, base: String) {
        entityManager.persist(
            BillingInvoiceLine(
                id = UUID.randomUUID(), invoiceId = invoice.id, periodMonth = invoice.periodMonth, sourceMonth = source,
                baseAmount = BigDecimal(base), feeRate = BigDecimal("0.0800"), netAmount = BigDecimal("0.00"),
                vatRate = BigDecimal("0.2000"), vatAmount = BigDecimal("0.00"), totalAmount = BigDecimal("0.00"), createdAt = now,
            ),
        )
    }

    private fun link(invoice: BillingInvoice, vararg donations: Donation) {
        donations.forEach { entityManager.persist(BillingInvoiceDonation(donationId = it.id!!, invoiceId = invoice.id)) }
        entityManager.flush()
    }

    private fun notice(
        invoice: BillingInvoice,
        sent: Boolean,
        canceled: Boolean,
        createdAt: Instant = now,
        kind: BillingInvoiceNoticeKind = BillingInvoiceNoticeKind.REFUSED,
        debitId: UUID? = UUID.randomUUID(),
    ): BillingInvoiceNotice {
        val notice = BillingInvoiceNotice(
            id = UUID.randomUUID(), invoiceId = invoice.id, debitId = debitId, kind = kind,
            presentation = 2, sentAt = if (sent) now else null, canceledAt = if (canceled) now else null,
            createdAt = createdAt, updatedAt = now,
        )
        entityManager.persist(notice)
        entityManager.flush()
        return notice
    }

    @Test
    fun `estimate detail read - same donations and order as the pass's read, with the campaign name`() {
        val month = YearMonth.of(2027, 1)
        val from = BillingPeriod.floorOf(month)
        val to = BillingPeriod.endOf(month)
        val a = donation("2027-01-05T10:00:00Z", "10.00", food)
        val b = donation("2026-12-20T10:00:00Z", "5.00")
        val billed = donation("2027-01-06T10:00:00Z", "7.00")
        donation("2027-02-01T10:00:00Z", "3.00") // after the window
        val other = campaignRepository.save(TestFixtures.campaign(association("f8-b"), status = CampaignStatus.LIVE))
        donation("2027-01-07T10:00:00Z", "4.00", other)
        link(invoice(YearMonth.of(2026, 12), BillingInvoiceStatus.SENT), billed)

        val pass = invoiceRepository.findBillableDonations(association.id!!, from, to)
        val detail = invoiceRepository.findBillableDonationDetails(association.id!!, from, to)

        assertEquals(listOf(b.id, a.id), pass.map { it.getId() })
        assertEquals(pass.map { it.getId() }, detail.map { it.getId() })
        assertEquals(listOf("Hiver solidaire", "Banque alimentaire"), detail.map { it.getCampaignTitle() })
        assertEquals(0, BigDecimal("5.00").compareTo(detail[0].getAmount()))
    }

    @Test
    fun `invoice donations - its own only, oldest first, and each line's group sums to its base`() {
        val invoice = invoice(YearMonth.of(2026, 12), BillingInvoiceStatus.SENT, base = "65.50")
        line(invoice, YearMonth.of(2026, 11), "25.00")
        line(invoice, YearMonth.of(2026, 12), "40.50")
        val lateA = donation("2026-11-03T10:00:00Z", "10.00", food)
        val lateB = donation("2026-11-30T22:59:59Z", "15.00")
        val decA = donation("2026-11-30T23:30:00Z", "20.25") // 1 December in Paris
        val decB = donation("2026-12-31T22:59:00Z", "20.25")
        link(invoice, decB, lateA, decA, lateB)
        val elsewhere = invoice(YearMonth.of(2027, 1), BillingInvoiceStatus.SENT)
        link(elsewhere, donation("2027-01-02T10:00:00Z", "99.00"))
        entityManager.clear()

        val rows = invoiceDonationRepository.findInvoiceDonations(invoice.id)

        assertEquals(listOf(lateA.id, lateB.id, decA.id, decB.id), rows.map { it.getId() })
        assertEquals("Banque alimentaire", rows[0].getCampaignTitle())
        val groups = BillingPeriod.rowsBySourceMonth(rows)
        lineRepository.findByInvoiceIdOrderBySourceMonthAsc(invoice.id).forEach { line ->
            val sum = groups[line.sourceMonth].orEmpty().sumOf { it.getAmount() }
            assertEquals(0, line.baseAmount.compareTo(sum), line.sourceMonth.toString())
        }
    }

    @Test
    fun `visible page - sorted and paged in the query, id tie-breaker, invisible, canceled at Qonto and other association excluded`() {
        // Same amount for December and October: the id breaks the tie (ids chosen so that every ordering agrees).
        val dec = invoice(YearMonth.of(2026, 12), BillingInvoiceStatus.SENT, total = "9.60",
            id = UUID.fromString("00000000-0000-0000-0000-0000000000f2"))
        val nov = invoice(YearMonth.of(2026, 11), BillingInvoiceStatus.PAID, total = "4.80")
        val oct = invoice(YearMonth.of(2026, 10), BillingInvoiceStatus.TRANSFER_DUE, total = "9.60",
            id = UUID.fromString("00000000-0000-0000-0000-0000000000f1"))
        invoice(YearMonth.of(2027, 1), BillingInvoiceStatus.CALCULATED)
        invoice(YearMonth.of(2026, 9), BillingInvoiceStatus.ISSUED)
        invoice(YearMonth.of(2026, 8), BillingInvoiceStatus.BLOCKED)
        invoice(YearMonth.of(2026, 7), BillingInvoiceStatus.ISSUING)
        invoice(YearMonth.of(2026, 6), BillingInvoiceStatus.SETTLEMENT_FAILED,
            problem = BillingInvoiceSettlementProblem.QONTO_INVOICE_NOT_PAYABLE)
        invoice(YearMonth.of(2026, 12), BillingInvoiceStatus.SENT, associationId = association("f8-c").id!!)
        val visible = BillingInvoiceDisplay.VISIBLE_STATUSES
        val hidden = BillingInvoiceDisplay.HIDDEN_SETTLEMENT_PROBLEM

        val byPeriod = invoiceRepository.findVisible(
            association.id!!, visible, hidden,
            PageRequest.of(0, 2, Sort.by(Sort.Direction.DESC, "periodMonth").and(Sort.by(Sort.Direction.ASC, "id"))),
        )
        assertEquals(3, byPeriod.totalElements)
        assertEquals(listOf(dec.id, nov.id), byPeriod.content.map { it.id })

        val byAmount = invoiceRepository.findVisible(
            association.id!!, visible, hidden,
            PageRequest.of(0, 3, Sort.by(Sort.Direction.ASC, "totalAmount").and(Sort.by(Sort.Direction.ASC, "id"))),
        )
        assertEquals(listOf(nov.id, oct.id, dec.id), byAmount.content.map { it.id })

        val second = invoiceRepository.findVisible(
            association.id!!, visible, hidden,
            PageRequest.of(1, 2, Sort.by(Sort.Direction.DESC, "periodMonth").and(Sort.by(Sort.Direction.ASC, "id"))),
        )
        assertEquals(listOf(oct.id), second.content.map { it.id })
    }

    @Test
    fun `one invoice - found only for its association and while visible`() {
        val sent = invoice(YearMonth.of(2026, 12), BillingInvoiceStatus.SENT)
        val issued = invoice(YearMonth.of(2026, 11), BillingInvoiceStatus.ISSUED)
        val failed = invoice(YearMonth.of(2026, 10), BillingInvoiceStatus.SETTLEMENT_FAILED,
            problem = BillingInvoiceSettlementProblem.NO_MANDATE_IN_FORCE)
        val canceled = invoice(YearMonth.of(2026, 9), BillingInvoiceStatus.SETTLEMENT_FAILED,
            problem = BillingInvoiceSettlementProblem.QONTO_INVOICE_NOT_PAYABLE)
        val visible = BillingInvoiceDisplay.VISIBLE_STATUSES
        val hidden = BillingInvoiceDisplay.HIDDEN_SETTLEMENT_PROBLEM

        assertNotNull(invoiceRepository.findVisibleById(sent.id, association.id!!, visible, hidden))
        assertNull(invoiceRepository.findVisibleById(sent.id, UUID.randomUUID(), visible, hidden))
        assertNull(invoiceRepository.findVisibleById(issued.id, association.id!!, visible, hidden))
        assertNotNull(invoiceRepository.findVisibleById(failed.id, association.id!!, visible, hidden))
        assertNull(invoiceRepository.findVisibleById(canceled.id, association.id!!, visible, hidden))
    }

    @Test
    fun `transfer and due candidates - candidate statuses, not contested, of this association, oldest month first`() {
        val due = invoice(YearMonth.of(2026, 12), BillingInvoiceStatus.TRANSFER_DUE)
        val failed = invoice(YearMonth.of(2026, 11), BillingInvoiceStatus.SETTLEMENT_FAILED)
        invoice(YearMonth.of(2026, 10), BillingInvoiceStatus.TRANSFER_DUE).apply { contestedAt = now; contestedBy = UUID.randomUUID() }
        invoice(YearMonth.of(2026, 9), BillingInvoiceStatus.PAID)
        val debiting = invoice(YearMonth.of(2027, 1), BillingInvoiceStatus.DEBITING)
        val noticeDue = invoice(YearMonth.of(2026, 8), BillingInvoiceStatus.NOTICE_DUE)
        entityManager.flush()

        val rows = invoiceRepository.findByAssociationIdAndStatusInAndContestedAtIsNullOrderByPeriodMonthAsc(
            association.id!!, BillingInvoiceDisplay.TRANSFER_CANDIDATE_STATUSES,
        )
        assertEquals(listOf(failed.id, due.id), rows.map { it.id })

        val dueRows = invoiceRepository.findByAssociationIdAndStatusInAndContestedAtIsNullOrderByPeriodMonthAsc(
            association.id!!, BillingTransferDueReader.DUE_CANDIDATE_STATUSES,
        )
        assertEquals(listOf(noticeDue.id, failed.id, due.id, debiting.id), dueRows.map { it.id })
    }

    @Test
    fun `notices of a page - not canceled only, sent or still to send, oldest first, of the given invoices`() {
        val a = invoice(YearMonth.of(2026, 12), BillingInvoiceStatus.SENT)
        val b = invoice(YearMonth.of(2026, 11), BillingInvoiceStatus.SENT)
        val c = invoice(YearMonth.of(2026, 10), BillingInvoiceStatus.SENT)
        val later = notice(a, sent = true, canceled = false, createdAt = now.plusSeconds(60))
        val earlier = notice(b, sent = true, canceled = false)
        // A RETRY without a debit of its own (V123), still to send: read, its null debit id round-trips.
        val pending = notice(a, sent = false, canceled = false, createdAt = now.plusSeconds(120), kind = BillingInvoiceNoticeKind.RETRY, debitId = null)
        notice(a, sent = true, canceled = true)
        notice(a, sent = false, canceled = true)
        notice(c, sent = true, canceled = false)
        entityManager.clear()

        val rows = noticeRepository.findByInvoiceIdInAndCanceledAtIsNullOrderByCreatedAtAsc(listOf(a.id, b.id))

        assertEquals(listOf(earlier.id, later.id, pending.id), rows.map { it.id })
        assertEquals(BillingInvoiceNoticeKind.RETRY, rows.last().kind)
        assertNull(rows.last().debitId)
        assertNotNull(rows.first().debitId)
    }

    @Test
    fun `PDF ids of a page - only the invoices with a stored PDF`() {
        val a = invoice(YearMonth.of(2026, 12), BillingInvoiceStatus.SENT)
        val b = invoice(YearMonth.of(2026, 11), BillingInvoiceStatus.SENT)
        entityManager.persist(BillingInvoiceDocument(a.id, "facture-F-2027-001.pdf", byteArrayOf(37, 80, 68, 70), now))
        entityManager.flush()

        assertEquals(listOf(a.id), documentRepository.findInvoiceIdsIn(listOf(a.id, b.id)))
    }
}
