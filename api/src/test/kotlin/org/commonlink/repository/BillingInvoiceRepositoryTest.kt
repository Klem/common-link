package org.commonlink.repository

import jakarta.persistence.EntityManager
import org.commonlink.entity.AssociationProfile
import org.commonlink.entity.AssociationStatus
import org.commonlink.entity.BillingInvoice
import org.commonlink.entity.BillingInvoiceDocument
import org.commonlink.entity.BillingInvoiceDonation
import org.commonlink.entity.BillingInvoiceIssueProblem
import org.commonlink.entity.BillingInvoiceLine
import org.commonlink.entity.BillingInvoiceSendChannel
import org.commonlink.entity.BillingInvoiceSettlement
import org.commonlink.entity.BillingInvoiceStatus
import org.commonlink.entity.BillingRun
import org.commonlink.entity.Campaign
import org.commonlink.entity.CampaignStatus
import org.commonlink.entity.Donation
import org.commonlink.entity.DonorProfile
import org.commonlink.service.BillingPeriod
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.testcontainers.context.ImportTestcontainers
import java.math.BigDecimal
import java.time.Instant
import java.time.LocalDate
import java.time.YearMonth
import java.time.temporal.ChronoUnit
import java.util.UUID

/**
 * Every new read query of billing sprint F3 and F3 bis, executed on the H2 of profile `test` (schema generated from the
 * entities): eligibility of a donation and its `confirmedAt`, the associations to invoice, the unbilled donations below
 * the floor, the invoice, invoice-line and month-run round trips, the links and the lines of an invoice; billing sprint
 * F4: the reads of the issue pass (statuses and order), the F4 columns and the invoice PDF round trips. The native
 * inserts and updates and the V116 / V117 constraints are proven on PostgreSQL in [BillingInvoicePostgresTest].
 *
 * Billed month: January 2027 (Paris winter time, UTC+1). Window = `[floor, end)` = from 1 December 2026 00:00 Paris
 * (`2026-11-30T23:00Z`) to 1 February 2027 00:00 Paris (`2027-01-31T23:00Z`).
 */
@ImportTestcontainers(TestcontainersConfig::class)
class BillingInvoiceRepositoryTest(
    @Autowired private val userRepository: UserRepository,
    @Autowired private val donorProfileRepository: DonorProfileRepository,
    @Autowired private val associationProfileRepository: AssociationProfileRepository,
    @Autowired private val campaignRepository: CampaignRepository,
    @Autowired private val donationRepository: DonationRepository,
    @Autowired private val invoiceRepository: BillingInvoiceRepository,
    @Autowired private val linkRepository: BillingInvoiceDonationRepository,
    @Autowired private val lineRepository: BillingInvoiceLineRepository,
    @Autowired private val runRepository: BillingRunRepository,
    @Autowired private val documentRepository: BillingInvoiceDocumentRepository,
    @Autowired private val entityManager: EntityManager,
) : AbstractRepositoryTest() {

    private val month = YearMonth.of(2027, 1)
    private val floor = BillingPeriod.floorOf(month)
    private val end = BillingPeriod.endOf(month)
    private val now = Instant.parse("2027-02-01T00:30:00Z")

    private lateinit var donor: DonorProfile
    private lateinit var association: AssociationProfile
    private lateinit var campaign: Campaign

    @BeforeEach
    fun setUp() {
        assertEquals(Instant.parse("2026-11-30T23:00:00Z"), floor)
        assertEquals(Instant.parse("2027-01-31T23:00:00Z"), end)
        val donorUser = userRepository.save(TestFixtures.donorUser(email = "billing-donor@example.com"))
        donor = donorProfileRepository.save(TestFixtures.donorProfile(donorUser))
        association = association("billing-a")
        campaign = campaignRepository.save(TestFixtures.campaign(association, status = CampaignStatus.LIVE))
    }

    private fun association(tag: String, status: AssociationStatus = AssociationStatus.ACTIVE): AssociationProfile {
        val user = userRepository.save(TestFixtures.associationUser(email = "$tag@example.com"))
        return associationProfileRepository.save(
            TestFixtures.associationProfile(user, name = tag, identifier = (100_000_000..999_999_999).random().toString())
                .apply { this.status = status }
        )
    }

    private fun donation(at: Instant?, amount: String = "10.00", on: Campaign = campaign): Donation =
        donationRepository.save(TestFixtures.donation(donor, on, amount = BigDecimal(amount), confirmedAt = at))

    private fun invoice(associationId: UUID, periodMonth: YearMonth = month, createdAt: Instant = now) = BillingInvoice(
        id = UUID.randomUUID(),
        associationId = associationId,
        periodMonth = periodMonth,
        baseAmount = BigDecimal("10.00"),
        feeRate = BigDecimal("0.0800"),
        netAmount = BigDecimal("0.80"),
        vatRate = BigDecimal("0.2000"),
        vatAmount = BigDecimal("0.16"),
        totalAmount = BigDecimal("0.96"),
        createdAt = createdAt,
        updatedAt = now,
    )

    private fun linked(donation: Donation, invoice: BillingInvoice) {
        entityManager.persist(BillingInvoiceDonation(donationId = donation.id!!, invoiceId = invoice.id))
        entityManager.flush()
    }

    private fun persisted(invoice: BillingInvoice): BillingInvoice {
        entityManager.persist(invoice)
        entityManager.flush()
        return invoice
    }

    @Test
    fun `billable donations - Paris month bounds, floor at M-1, unconfirmed, other association and billed excluded`() {
        val atFloor = donation(floor)
        val beforeFloor = donation(floor.minusSeconds(1))
        val lastSecond = donation(end.minusSeconds(1))
        donation(end)
        donation(null)
        val other = association("billing-other")
        donation(Instant.parse("2027-01-10T10:00:00Z"), on = campaignRepository.save(TestFixtures.campaign(other)))
        val billed = donation(Instant.parse("2027-01-11T10:00:00Z"))
        linked(billed, persisted(invoice(association.id!!, YearMonth.of(2026, 12))))

        val rows = invoiceRepository.findBillableDonations(association.id!!, floor, end)

        assertEquals(listOf(atFloor.id, lastSecond.id), rows.map { it.getId() })
        assertEquals(BigDecimal("10.00"), rows.first().getAmount().setScale(2))
        assertTrue(rows.none { it.getId() == beforeFloor.id })
    }

    @Test
    fun `billable donations - confirmedAt is read, its Paris month is the source month (mid-month dates)`() {
        donation(Instant.parse("2026-12-15T12:00:00Z"), amount = "12.00")
        donation(Instant.parse("2027-01-15T12:00:00Z"), amount = "30.00")

        val rows = invoiceRepository.findBillableDonations(association.id!!, floor, end)

        assertEquals(listOf(YearMonth.of(2026, 12), YearMonth.of(2027, 1)), rows.map { BillingPeriod.monthOf(it.getConfirmedAt()) })
        assertEquals(
            mapOf(YearMonth.of(2026, 12) to listOf(BigDecimal("12.00")), YearMonth.of(2027, 1) to listOf(BigDecimal("30.00"))),
            BillingPeriod.bySourceMonth(rows).mapValues { (_, amounts) -> amounts.map { it.setScale(2) } },
        )
    }

    @Test
    fun `billable donations - a campaign that ended keeps its donations billable`() {
        val ended = campaignRepository.save(TestFixtures.campaign(association, status = CampaignStatus.ENDED))
        val d = donation(Instant.parse("2027-01-05T09:00:00Z"), on = ended)

        assertEquals(listOf(d.id), invoiceRepository.findBillableDonations(association.id!!, floor, end).map { it.getId() })
    }

    @Test
    fun `associations to bill - suspended included, already invoiced for the month or fully billed excluded`() {
        donation(Instant.parse("2027-01-15T12:00:00Z"))
        val suspended = association("billing-suspended", AssociationStatus.SUSPENDED)
        donation(Instant.parse("2027-01-16T12:00:00Z"), on = campaignRepository.save(TestFixtures.campaign(suspended)))
        val invoiced = association("billing-invoiced")
        donation(Instant.parse("2027-01-17T12:00:00Z"), on = campaignRepository.save(TestFixtures.campaign(invoiced)))
        persisted(invoice(invoiced.id!!))
        val allBilled = association("billing-all-billed")
        val billed = donation(Instant.parse("2027-01-18T12:00:00Z"), on = campaignRepository.save(TestFixtures.campaign(allBilled)))
        linked(billed, persisted(invoice(allBilled.id!!, YearMonth.of(2026, 12))))
        val outside = association("billing-outside")
        donation(end.plusSeconds(60), on = campaignRepository.save(TestFixtures.campaign(outside)))

        val toBill = invoiceRepository.findAssociationsToBill(month, floor, end).toSet()

        assertTrue(association.id in toBill)
        assertTrue(suspended.id in toBill)
        assertTrue(invoiced.id !in toBill)
        assertTrue(allBilled.id !in toBill)
        assertTrue(outside.id !in toBill)
    }

    @Test
    fun `revocation guard reads - published campaign, invoice not paid, donation still to bill since the floor`() {
        val id = association.id!!
        assertTrue(campaignRepository.existsByAssociationIdAndStatusIn(id, setOf(CampaignStatus.LIVE, CampaignStatus.PAUSED)))
        assertFalse(campaignRepository.existsByAssociationIdAndStatusIn(id, setOf(CampaignStatus.PAUSED, CampaignStatus.REVERT_REQUESTED)))

        assertFalse(invoiceRepository.existsByAssociationIdAndStatusNot(id, BillingInvoiceStatus.PAID))
        val paid = persisted(invoice(id, YearMonth.of(2026, 11)).apply { status = BillingInvoiceStatus.PAID })
        assertFalse(invoiceRepository.existsByAssociationIdAndStatusNot(id, BillingInvoiceStatus.PAID))
        persisted(invoice(id, YearMonth.of(2026, 12)).apply { status = BillingInvoiceStatus.SENT })
        assertTrue(invoiceRepository.existsByAssociationIdAndStatusNot(id, BillingInvoiceStatus.PAID))

        donation(floor.minusSeconds(1))
        donation(null)
        assertFalse(invoiceRepository.existsBillableDonationSince(id, floor))
        val billed = donation(floor)
        linked(billed, paid)
        assertFalse(invoiceRepository.existsBillableDonationSince(id, floor))
        donation(floor.plusSeconds(1))
        assertTrue(invoiceRepository.existsBillableDonationSince(id, floor))
        assertFalse(invoiceRepository.existsBillableDonationSince(association("billing-guard-other").id!!, floor))
    }

    @Test
    fun `invoices of e-mail 7 - to pay by transfer or sent as a transfer invoice, not contested, numbered, oldest month first`() {
        val id = association.id!!
        fun numbered(month: YearMonth, status: BillingInvoiceStatus, settlement: BillingInvoiceSettlement? = null) =
            persisted(
                invoice(id, month).apply {
                    this.status = status
                    qontoInvoiceNumber = "F-$month"
                    announcedSettlement = settlement
                },
            )
        val transferDue = numbered(YearMonth.of(2026, 10), BillingInvoiceStatus.TRANSFER_DUE)
        val transferInvoice = numbered(YearMonth.of(2026, 9), BillingInvoiceStatus.SENT, BillingInvoiceSettlement.TRANSFER)
        numbered(YearMonth.of(2026, 8), BillingInvoiceStatus.SENT, BillingInvoiceSettlement.DIRECT_DEBIT)
        numbered(YearMonth.of(2026, 7), BillingInvoiceStatus.PAID, BillingInvoiceSettlement.TRANSFER)
        numbered(YearMonth.of(2026, 6), BillingInvoiceStatus.SETTLEMENT_FAILED)
        persisted(invoice(id, YearMonth.of(2026, 5)).apply { status = BillingInvoiceStatus.TRANSFER_DUE })
        numbered(YearMonth.of(2026, 4), BillingInvoiceStatus.TRANSFER_DUE).apply {
            contestedAt = now
            contestedBy = UUID.randomUUID()
            entityManager.flush()
        }
        persisted(invoice(association("billing-email7-other").id!!, YearMonth.of(2026, 10)).apply {
            status = BillingInvoiceStatus.TRANSFER_DUE
            qontoInvoiceNumber = "F-other"
        })

        assertEquals(listOf(transferInvoice.id, transferDue.id), invoiceRepository.findPayableByTransfer(id).map { it.id })
    }

    @Test
    fun `unbilled below floor - counted per association, billed and recent donations not counted`() {
        donation(floor.minusSeconds(1))
        donation(floor.minus(40, ChronoUnit.DAYS))
        val oldBilled = donation(floor.minus(50, ChronoUnit.DAYS))
        linked(oldBilled, persisted(invoice(association.id!!, YearMonth.of(2026, 10))))
        donation(floor)
        donation(floor.minus(60, ChronoUnit.DAYS))
        donation(null)

        val rows = invoiceRepository.findUnbilledBelowFloor(floor).filter { it.getAssociationId() == association.id }

        assertEquals(1, rows.size)
        assertEquals(3L, rows.single().getDonationCount())
    }

    @Test
    fun `invoice round trip - every column, null then filled, YearMonth included, newest first`() {
        val older = persisted(invoice(association.id!!, YearMonth.of(2026, 11)))
        val newer = persisted(invoice(association.id!!, YearMonth.of(2027, 1)))
        entityManager.clear()

        val reloaded = invoiceRepository.findById(newer.id).get()
        assertEquals(association.id, reloaded.associationId)
        assertEquals(YearMonth.of(2027, 1), reloaded.periodMonth)
        assertEquals(0, BigDecimal("10.00").compareTo(reloaded.baseAmount))
        assertEquals(0, BigDecimal("0.08").compareTo(reloaded.feeRate))
        assertEquals(0, BigDecimal("0.80").compareTo(reloaded.netAmount))
        assertEquals(0, BigDecimal("0.20").compareTo(reloaded.vatRate))
        assertEquals(0, BigDecimal("0.16").compareTo(reloaded.vatAmount))
        assertEquals(0, BigDecimal("0.96").compareTo(reloaded.totalAmount))
        assertEquals(BillingInvoiceStatus.CALCULATED, reloaded.status)
        assertNull(reloaded.qontoInvoiceId)
        assertNull(reloaded.qontoInvoiceNumber)
        assertNull(reloaded.issueDate)
        assertNull(reloaded.dueDate)
        assertNull(reloaded.paidAt)
        assertNotNull(reloaded.createdAt)

        reloaded.qontoInvoiceId = "qi-123"
        reloaded.qontoInvoiceNumber = "F-2027-001"
        reloaded.issueDate = LocalDate.of(2027, 2, 1)
        reloaded.dueDate = LocalDate.of(2027, 2, 15)
        reloaded.paidAt = Instant.parse("2027-02-17T10:00:00Z")
        reloaded.updatedAt = Instant.parse("2027-02-17T10:00:01Z")
        invoiceRepository.saveAndFlush(reloaded)
        entityManager.clear()

        val filled = invoiceRepository.findByAssociationIdAndPeriodMonth(association.id!!, YearMonth.of(2027, 1))!!
        assertEquals("qi-123", filled.qontoInvoiceId)
        assertEquals("F-2027-001", filled.qontoInvoiceNumber)
        assertEquals(LocalDate.of(2027, 2, 1), filled.issueDate)
        assertEquals(LocalDate.of(2027, 2, 15), filled.dueDate)
        assertNotNull(filled.paidAt)
        assertEquals(
            listOf(newer.id, older.id),
            invoiceRepository.findByAssociationIdOrderByPeriodMonthDesc(association.id!!).map { it.id },
        )
    }

    @Test
    fun `links of an invoice are read back by invoice`() {
        val invoice = persisted(invoice(association.id!!))
        val first = donation(Instant.parse("2027-01-03T08:00:00Z"))
        val second = donation(Instant.parse("2027-01-04T08:00:00Z"))
        linked(first, invoice)
        linked(second, invoice)
        entityManager.clear()

        assertEquals(setOf(first.id, second.id), linkRepository.findByInvoiceId(invoice.id).map { it.donationId }.toSet())
    }

    private fun line(
        invoice: BillingInvoice,
        sourceMonth: YearMonth,
        referencedInvoiceId: UUID? = null,
        base: String = "12.00",
    ) = BillingInvoiceLine(
        id = UUID.randomUUID(),
        invoiceId = invoice.id,
        periodMonth = invoice.periodMonth,
        sourceMonth = sourceMonth,
        baseAmount = BigDecimal(base),
        feeRate = BigDecimal("0.0800"),
        netAmount = BigDecimal("0.96"),
        vatRate = BigDecimal("0.2000"),
        vatAmount = BigDecimal("0.19"),
        totalAmount = BigDecimal("1.15"),
        referencedInvoiceId = referencedInvoiceId,
        createdAt = now,
    ).also {
        entityManager.persist(it)
        entityManager.flush()
    }

    @Test
    fun `invoice line round trip - every column, reference null and set, lines read by source month`() {
        val december = persisted(invoice(association.id!!, YearMonth.of(2026, 12)))
        val january = persisted(invoice(association.id!!, month))
        val monthLine = line(january, month, base = "30.00")
        val lateLine = line(january, YearMonth.of(2026, 12), referencedInvoiceId = december.id)
        val olderLine = line(january, YearMonth.of(2026, 11))
        entityManager.clear()

        val lines = lineRepository.findByInvoiceIdOrderBySourceMonthAsc(january.id)

        assertEquals(listOf(olderLine.id, lateLine.id, monthLine.id), lines.map { it.id })
        val late = lines[1]
        assertEquals(january.id, late.invoiceId)
        assertEquals(month, late.periodMonth)
        assertEquals(YearMonth.of(2026, 12), late.sourceMonth)
        assertEquals(0, BigDecimal("12.00").compareTo(late.baseAmount))
        assertEquals(0, BigDecimal("0.08").compareTo(late.feeRate))
        assertEquals(0, BigDecimal("0.96").compareTo(late.netAmount))
        assertEquals(0, BigDecimal("0.20").compareTo(late.vatRate))
        assertEquals(0, BigDecimal("0.19").compareTo(late.vatAmount))
        assertEquals(0, BigDecimal("1.15").compareTo(late.totalAmount))
        assertEquals(december.id, late.referencedInvoiceId)
        assertNotNull(late.createdAt)
        assertTrue(late.isLate())

        val reloadedMonthLine = lines[2]
        assertNull(reloadedMonthLine.referencedInvoiceId)
        assertEquals(month, reloadedMonthLine.sourceMonth)
        assertEquals(0, BigDecimal("30.00").compareTo(reloadedMonthLine.baseAmount))
        assertFalse(reloadedMonthLine.isLate())
        assertTrue(lineRepository.findByInvoiceIdOrderBySourceMonthAsc(december.id).isEmpty())
    }

    /** F4: step A reads CALCULATED and ISSUING, step B reads ISSUED; both oldest billed month first, then by creation. */
    @Test
    fun `issue pass reads - statuses of each step, oldest billed month first then oldest creation`() {
        val other = association("billing-b")
        fun inv(on: AssociationProfile, period: YearMonth, status: BillingInvoiceStatus, created: Instant) = persisted(
            invoice(on.id!!, period, created).also {
                it.status = status
                it.qontoInvoiceId = if (status == BillingInvoiceStatus.CALCULATED) null else UUID.randomUUID().toString()
            },
        )
        val januaryLate = inv(association, YearMonth.of(2027, 1), BillingInvoiceStatus.ISSUING, now.plusSeconds(10))
        val januaryEarly = inv(other, YearMonth.of(2027, 1), BillingInvoiceStatus.CALCULATED, now)
        val december = inv(association, YearMonth.of(2026, 12), BillingInvoiceStatus.CALCULATED, now.plusSeconds(99))
        val issued = inv(other, YearMonth.of(2026, 11), BillingInvoiceStatus.ISSUED, now)
        inv(association, YearMonth.of(2026, 11), BillingInvoiceStatus.SENT, now)
        inv(association, YearMonth.of(2026, 10), BillingInvoiceStatus.BLOCKED, now)
        entityManager.clear()

        assertEquals(listOf(december.id, januaryEarly.id, januaryLate.id), invoiceRepository.findToIssue().map { it.id })
        assertEquals(listOf(issued.id), invoiceRepository.findToSend().map { it.id })
    }

    @Test
    fun `F4 columns round trip - empty by default, then every one filled`() {
        val saved = persisted(invoice(association.id!!))
        entityManager.clear()
        val empty = invoiceRepository.findById(saved.id).get()
        assertNull(empty.issueRequestedAt)
        assertNull(empty.claimedAt)
        assertNull(empty.issueProblem)
        assertNull(empty.sentAt)
        assertNull(empty.sentChannel)
        assertNull(empty.announcedSettlement)
        assertNull(empty.announcedSettlementDate)
        assertNull(empty.issuedAt)

        empty.status = BillingInvoiceStatus.SENT
        empty.announcedSettlementDate = LocalDate.of(2027, 3, 15)
        empty.issuedAt = Instant.parse("2027-02-01T00:32:00Z")
        empty.issueRequestedAt = Instant.parse("2027-02-01T00:30:00.123456Z")
        empty.claimedAt = Instant.parse("2027-02-01T00:31:00Z")
        empty.issueProblem = BillingInvoiceIssueProblem.REFERENCED_INVOICE_NOT_ISSUED
        empty.sentAt = Instant.parse("2027-02-01T00:45:00Z")
        empty.sentChannel = BillingInvoiceSendChannel.E_INVOICE
        empty.announcedSettlement = BillingInvoiceSettlement.TRANSFER
        invoiceRepository.saveAndFlush(empty)
        entityManager.clear()

        val filled = invoiceRepository.findById(saved.id).get()
        assertEquals(BillingInvoiceStatus.SENT, filled.status)
        assertNotNull(filled.issueRequestedAt)
        assertNotNull(filled.claimedAt)
        assertEquals(BillingInvoiceIssueProblem.REFERENCED_INVOICE_NOT_ISSUED, filled.issueProblem)
        assertNotNull(filled.sentAt)
        assertEquals(BillingInvoiceSendChannel.E_INVOICE, filled.sentChannel)
        assertEquals(BillingInvoiceSettlement.TRANSFER, filled.announcedSettlement)
        assertEquals(LocalDate.of(2027, 3, 15), filled.announcedSettlementDate)
        assertNotNull(filled.issuedAt)
    }

    @Test
    fun `invoice PDF round trip - name and bytes read back, absent for another invoice, toString without bytes`() {
        val saved = persisted(invoice(association.id!!))
        val bytes = byteArrayOf(37, 80, 68, 70, 45, 1, 2, 3)
        entityManager.persist(BillingInvoiceDocument(saved.id, "facture-F-2027-001.pdf", bytes, now))
        entityManager.flush()
        entityManager.clear()

        val document = documentRepository.findById(saved.id).get()
        assertEquals("facture-F-2027-001.pdf", document.fileName)
        assertTrue(bytes.contentEquals(document.pdfBytes))
        assertEquals(now, document.createdAt)
        assertTrue(documentRepository.existsById(saved.id))
        assertFalse(documentRepository.existsById(UUID.randomUUID()))
        assertEquals("BillingInvoiceDocument(invoiceId=${saved.id}, fileName=facture-F-2027-001.pdf, pdf=8 bytes)", document.toString())
    }

    @Test
    fun `month run round trip - open, then completed once`() {
        val periodMonth = LocalDate.of(2027, 1, 1)
        entityManager.persist(BillingRun(periodMonth = periodMonth, startedAt = now))
        entityManager.flush()
        entityManager.clear()
        assertNull(runRepository.findById(periodMonth).get().completedAt)

        assertEquals(1, runRepository.markCompleted(periodMonth, now.plusSeconds(60)))
        assertEquals(0, runRepository.markCompleted(periodMonth, now.plusSeconds(120)))
        entityManager.clear()

        val run = runRepository.findById(periodMonth).get()
        assertNotNull(run.completedAt)
        assertNotNull(run.startedAt)
    }
}
