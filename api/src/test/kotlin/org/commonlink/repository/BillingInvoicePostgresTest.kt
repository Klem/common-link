package org.commonlink.repository

import org.commonlink.entity.AssociationProfile
import org.commonlink.entity.BillingInvoiceStatus
import org.commonlink.entity.Campaign
import org.commonlink.entity.CampaignStatus
import org.commonlink.entity.Donation
import org.commonlink.entity.DonorProfile
import org.commonlink.service.BillingCalculator
import org.commonlink.service.MonthlyInvoiceOutcome
import org.commonlink.service.MonthlyInvoiceService
import org.commonlink.service.MonthlyInvoiceWriter
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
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
 * V114 on a real PostgreSQL (real Flyway from V1, `ddl-auto: validate`): the CHECK constraints, the unique
 * `(association, month)` and Qonto invoice id, the key on the billed donation, the native `ON CONFLICT` inserts of the
 * invoice and of the month run, the whole [MonthlyInvoiceWriter] path (invoice + links), two threads on the same
 * association, the pass of [MonthlyInvoiceService] with its estimate on the same data, and a late donation going to
 * the next invoice.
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
    @Autowired private lateinit var runRepository: BillingRunRepository
    @Autowired private lateinit var writer: MonthlyInvoiceWriter
    @Autowired private lateinit var service: MonthlyInvoiceService
    @Autowired private lateinit var transactionTemplate: TransactionTemplate
    @Autowired private lateinit var jdbc: JdbcTemplate

    /** March 2001 (Paris: winter time until 25 March, then summer time). */
    private val march = YearMonth.of(2001, 3)
    private val now = Instant.parse("2001-04-01T00:30:00Z")

    @AfterEach
    fun cleanUp() {
        service.clock = Clock.systemUTC()
        jdbc.update("DELETE FROM billing_invoice_donations")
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

        assertThrows(DataIntegrityViolationException::class.java) { rawInsert(associationId, status = "ISSUED") }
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
    fun `writer - invoice written with its links, base = sum of the links, a replay writes nothing`() {
        val association = association()
        val donor = donor()
        val campaign = campaignOf(association)
        val d1 = donation(donor, campaign, "10.05", Instant.parse("2001-03-01T00:00:00Z"))
        val d2 = donation(donor, campaign, "10.05", Instant.parse("2001-03-31T21:59:59Z"))
        val d3 = donation(donor, campaign, "10.05", Instant.parse("2001-02-20T12:00:00Z"))
        donation(donor, campaign, "99.00", Instant.parse("2001-03-31T22:00:00Z"))

        assertEquals(MonthlyInvoiceOutcome.CREATED, writer.writeFor(association.id!!, march, now))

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

        assertEquals(MonthlyInvoiceOutcome.NOTHING_TO_BILL, writer.writeFor(association.id!!, march, now))
        donation(donor, campaign, "5.00", Instant.parse("2001-03-15T10:00:00Z"))
        assertEquals(MonthlyInvoiceOutcome.ALREADY_INVOICED, writer.writeFor(association.id!!, march, now))
        assertEquals(1, invoiceRepository.findByAssociationIdOrderByPeriodMonthDesc(association.id!!).size)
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
                    writer.writeFor(id, march, now)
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

        // Collected on 31 March at 23:50 Paris, confirmed after March was closed: it goes to the April invoice.
        val late = donation(donor, campaign, "20.00", Instant.parse("2001-03-31T21:50:00Z"))
        donation(donor, campaign, "30.00", Instant.parse("2001-04-10T09:00:00Z"))
        val aprilEstimate = service.estimate(association.id!!, Instant.parse("2001-04-20T09:00:00Z"))!!
        service.clock = Clock.fixed(Instant.parse("2001-05-01T00:00:00Z"), ZoneOffset.UTC)
        assertEquals(1, service.run()!!.created)

        val april = invoiceRepository.findByAssociationIdAndPeriodMonth(association.id!!, march.plusMonths(1))!!
        assertEquals(BigDecimal("50.00"), april.baseAmount)
        assertEquals(aprilEstimate.total, april.totalAmount)
        assertTrue(late.id in linkRepository.findByInvoiceId(april.id).map { it.donationId })
    }
}
