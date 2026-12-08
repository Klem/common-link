package org.commonlink.repository

import jakarta.persistence.EntityManager
import org.commonlink.entity.AssociationProfile
import org.commonlink.entity.AssociationStatus
import org.commonlink.entity.BillingInvoice
import org.commonlink.entity.BillingInvoiceDonation
import org.commonlink.entity.BillingInvoiceStatus
import org.commonlink.entity.BillingRun
import org.commonlink.entity.Campaign
import org.commonlink.entity.CampaignStatus
import org.commonlink.entity.Donation
import org.commonlink.entity.DonorProfile
import org.commonlink.service.BillingPeriod
import org.junit.jupiter.api.Assertions.assertEquals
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
 * Every new read query of billing sprint F3, executed on the H2 of profile `test` (schema generated from the entities):
 * eligibility of a donation, the associations to invoice, the unbilled donations below the floor, the invoice and the
 * month-run round trips, the links of an invoice. The native `ON CONFLICT` inserts are PostgreSQL-only and proven in
 * [BillingInvoicePostgresTest].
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
    @Autowired private val runRepository: BillingRunRepository,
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

    private fun invoice(associationId: UUID, periodMonth: YearMonth = month) = BillingInvoice(
        id = UUID.randomUUID(),
        associationId = associationId,
        periodMonth = periodMonth,
        baseAmount = BigDecimal("10.00"),
        feeRate = BigDecimal("0.0800"),
        netAmount = BigDecimal("0.80"),
        vatRate = BigDecimal("0.2000"),
        vatAmount = BigDecimal("0.16"),
        totalAmount = BigDecimal("0.96"),
        createdAt = now,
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
