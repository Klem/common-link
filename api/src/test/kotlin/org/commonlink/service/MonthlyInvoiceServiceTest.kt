package org.commonlink.service

import io.mockk.every
import io.mockk.justRun
import io.mockk.mockk
import io.mockk.slot
import io.mockk.verify
import org.commonlink.config.BillingProperties
import org.commonlink.entity.BillingRun
import org.commonlink.repository.BillableDonationDetailRow
import org.commonlink.repository.BillingInvoiceRepository
import org.commonlink.repository.BillingRunRepository
import org.commonlink.repository.UnbilledBelowFloorRow
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertFalse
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
 * Covers [MonthlyInvoiceService] with mocked repositories and writer: the month billed and the bounds handed to the
 * queries, a closed month left alone, a failed association leaving the month open, the catch-up on the 2nd, the
 * below-floor alert, the late lines counted in the report, and which donations the current-month estimate takes and how
 * it rounds them (one line per source month, F3 bis).
 */
class MonthlyInvoiceServiceTest {

    private val invoiceRepository = mockk<BillingInvoiceRepository>()
    private val runRepository = mockk<BillingRunRepository>()
    private val writer = mockk<MonthlyInvoiceWriter>()
    private val alerts = mockk<TechnicalAlertService>()
    private val service = MonthlyInvoiceService(invoiceRepository, runRepository, writer, alerts, BillingProperties())

    private val january = YearMonth.of(2027, 1)
    private val januaryKey = LocalDate.of(2027, 1, 1)

    /** 1 February 2027, 01:30 Paris: January is billed. */
    private val passTime = Instant.parse("2027-02-01T00:30:00Z")

    private fun at(instant: Instant) {
        service.clock = Clock.fixed(instant, ZoneOffset.UTC)
    }

    /** A donation row; collected by default on 5 February 2027, mid-month in Paris. */
    private fun row(amount: String, confirmedAt: Instant = Instant.parse("2027-02-05T10:00:00Z")) =
        object : BillableDonationDetailRow {
            private val id = UUID.randomUUID()
            override fun getId() = id
            override fun getAmount() = BigDecimal(amount)
            override fun getConfirmedAt() = confirmedAt
            override fun getCampaignTitle() = "Hiver solidaire"
        }

    private fun belowFloor(associationId: UUID, count: Long) = object : UnbilledBelowFloorRow {
        override fun getAssociationId() = associationId
        override fun getDonationCount() = count
    }

    @BeforeEach
    fun setUp() {
        at(passTime)
        every { runRepository.findById(any()) } returns Optional.empty()
        every { runRepository.insertIfMissing(any(), any()) } returns 1
        every { runRepository.markCompleted(any(), any()) } returns 1
        every { invoiceRepository.findUnbilledBelowFloor(any()) } returns emptyList()
        justRun { alerts.reportForSubject(any(), any(), any()) }
    }

    @Test
    fun `a closed month is left alone - one read, no query, nothing written`() {
        every { runRepository.findById(januaryKey) } returns
            Optional.of(BillingRun(januaryKey, passTime, completedAt = passTime))

        assertNull(service.run())

        verify(exactly = 0) { runRepository.insertIfMissing(any(), any()) }
        verify(exactly = 0) { invoiceRepository.findAssociationsToBill(any(), any(), any()) }
        verify(exactly = 0) { runRepository.markCompleted(any(), any()) }
    }

    @Test
    fun `a normal pass bills January with Paris bounds, invoices each association and closes the month`() {
        val a = UUID.randomUUID()
        val b = UUID.randomUUID()
        val month = slot<YearMonth>()
        val from = slot<Instant>()
        val to = slot<Instant>()
        every { invoiceRepository.findAssociationsToBill(capture(month), capture(from), capture(to)) } returns listOf(a, b)
        every { writer.writeFor(a, january, passTime) } returns
            MonthlyInvoiceWriteResult(MonthlyInvoiceOutcome.CREATED, lateLines = 1, unreferencedLateLines = 1)
        every { writer.writeFor(b, january, passTime) } returns MonthlyInvoiceWriteResult(MonthlyInvoiceOutcome.ALREADY_INVOICED)
        val floor = slot<Instant>()
        every { invoiceRepository.findUnbilledBelowFloor(capture(floor)) } returns emptyList()

        val report = service.run()!!

        assertEquals(january, month.captured)
        assertEquals(Instant.parse("2026-11-30T23:00:00Z"), from.captured)
        assertEquals(Instant.parse("2027-01-31T23:00:00Z"), to.captured)
        assertEquals(from.captured, floor.captured)
        assertEquals(
            MonthlyInvoiceRunReport(
                january, created = 1, skipped = 1, failed = 0, belowFloorDonations = 0, lateLines = 1, unreferencedLateLines = 1,
            ),
            report,
        )
        verify(exactly = 1) { runRepository.insertIfMissing(januaryKey, passTime) }
        verify(exactly = 1) { runRepository.markCompleted(januaryKey, passTime) }
        verify(exactly = 0) { alerts.reportForSubject(any(), any(), any()) }
    }

    @Test
    fun `one association failing - the others are invoiced, an alert is raised, the month stays open`() {
        val ok = UUID.randomUUID()
        val broken = UUID.randomUUID()
        every { invoiceRepository.findAssociationsToBill(any(), any(), any()) } returns listOf(broken, ok)
        every { writer.writeFor(broken, january, passTime) } throws IllegalStateException("boom")
        every { writer.writeFor(ok, january, passTime) } returns MonthlyInvoiceWriteResult(MonthlyInvoiceOutcome.CREATED)

        val report = service.run()!!

        assertEquals(1, report.created)
        assertEquals(1, report.failed)
        verify(exactly = 1) { writer.writeFor(ok, january, passTime) }
        verify(exactly = 1) {
            alerts.reportForSubject(
                TechnicalAlertKind.BILLING_INVOICE_CALCULATION_FAILED,
                "association $broken, mois 2027-01",
                "IllegalStateException",
            )
        }
        verify(exactly = 0) { runRepository.markCompleted(any(), any()) }
    }

    @Test
    fun `a start on the 2nd catches up the 1st`() {
        val startedAt = Instant.parse("2027-02-02T08:00:00Z")
        at(startedAt)
        val month = slot<YearMonth>()
        every { invoiceRepository.findAssociationsToBill(capture(month), any(), any()) } returns emptyList()

        service.run()

        assertEquals(january, month.captured)
        verify(exactly = 1) { runRepository.insertIfMissing(januaryKey, startedAt) }
        verify(exactly = 1) { runRepository.markCompleted(januaryKey, startedAt) }
    }

    @Test
    fun `before 1h on the 1st the pass looks at the month before last, already closed`() {
        at(Instant.parse("2027-01-31T23:30:00Z"))
        val decemberKey = LocalDate.of(2026, 12, 1)
        every { runRepository.findById(decemberKey) } returns
            Optional.of(BillingRun(decemberKey, passTime, completedAt = passTime))

        assertNull(service.run())

        verify(exactly = 0) { invoiceRepository.findAssociationsToBill(any(), any(), any()) }
    }

    @Test
    fun `unbilled donations below the floor raise one alert and are not billed, the month still closes`() {
        val a = UUID.randomUUID()
        val b = UUID.randomUUID()
        every { invoiceRepository.findAssociationsToBill(any(), any(), any()) } returns emptyList()
        every { invoiceRepository.findUnbilledBelowFloor(any()) } returns listOf(belowFloor(a, 2), belowFloor(b, 1))
        val detail = slot<String>()
        justRun {
            alerts.reportForSubject(TechnicalAlertKind.BILLING_DONATION_BELOW_FLOOR, "facturation du mois 2027-01", capture(detail))
        }

        val report = service.run()!!

        assertEquals(3, report.belowFloorDonations)
        assertTrue(detail.captured.startsWith("3 dons encaissés non facturés antérieurs au 2026-12-01"))
        assertTrue(detail.captured.contains(a.toString()) && detail.captured.contains(b.toString()))
        verify(exactly = 0) { writer.writeFor(any(), any(), any()) }
        verify(exactly = 1) { runRepository.markCompleted(januaryKey, passTime) }
    }

    @Test
    fun `donations to bill - from the floor of the first open month, the previous one while it is not closed`() {
        val associationId = UUID.randomUUID()
        val now = Instant.parse("2027-02-10T10:00:00Z")
        val from = slot<Instant>()
        every { invoiceRepository.existsBillableDonationSince(associationId, capture(from)) } returns true

        assertTrue(service.hasDonationsToBill(associationId, now))
        // January still open: its pass takes donations from 1 December.
        assertEquals(Instant.parse("2026-11-30T23:00:00Z"), from.captured)

        every { runRepository.findById(januaryKey) } returns Optional.of(BillingRun(januaryKey, passTime, completedAt = passTime))
        every { invoiceRepository.existsBillableDonationSince(associationId, capture(from)) } returns false
        assertFalse(service.hasDonationsToBill(associationId, now))
        // January closed: February's pass takes donations from 1 January.
        assertEquals(Instant.parse("2026-12-31T23:00:00Z"), from.captured)
    }

    @Test
    fun `estimate - previous month closed, late donations of that month are included`() {
        val associationId = UUID.randomUUID()
        val now = Instant.parse("2027-02-10T10:00:00Z")
        every { runRepository.findById(januaryKey) } returns Optional.of(BillingRun(januaryKey, passTime, completedAt = passTime))
        val from = slot<Instant>()
        val to = slot<Instant>()
        every { invoiceRepository.findBillableDonationDetails(associationId, capture(from), capture(to)) } returns
            listOf(row("10.05"), row("10.05"), row("10.05"))

        val estimate = service.estimate(associationId, now)!!

        assertEquals(Instant.parse("2026-12-31T23:00:00Z"), from.captured)
        assertEquals(Instant.parse("2027-02-28T23:00:00Z"), to.captured)
        assertEquals(BillingEstimate(BigDecimal("30.15"), BigDecimal("2.41"), BigDecimal("0.48"), BigDecimal("2.89"), 3), estimate)
    }

    @Test
    fun `estimateWithDonations - the totals and the list come from the same rows`() {
        val associationId = UUID.randomUUID()
        val rows = listOf(row("1.07", Instant.parse("2027-01-31T22:50:00Z")), row("1.07"))
        every { invoiceRepository.findBillableDonationDetails(associationId, any(), any()) } returns rows

        val details = service.estimateWithDonations(associationId, Instant.parse("2027-02-10T10:00:00Z"))!!

        assertEquals(rows, details.donations)
        assertEquals(details.estimate, service.estimate(associationId, Instant.parse("2027-02-10T10:00:00Z")))
        assertEquals(2, details.estimate.donationCount)
        verify(exactly = 0) { invoiceRepository.findBillableDonations(any(), any(), any()) }
    }

    @Test
    fun `estimate - a late donation of the closed previous month is rounded on its own line - 1,07 + 1,07 gives 0,22`() {
        val associationId = UUID.randomUUID()
        val now = Instant.parse("2027-02-10T10:00:00Z")
        every { runRepository.findById(januaryKey) } returns Optional.of(BillingRun(januaryKey, passTime, completedAt = passTime))
        every { invoiceRepository.findBillableDonationDetails(associationId, any(), any()) } returns
            listOf(row("1.07", Instant.parse("2027-01-31T22:50:00Z")), row("1.07"))

        val estimate = service.estimate(associationId, now)!!

        // Two lines of 1,07 (January, February): 0,09 + 0,09 excl. VAT, 0,02 + 0,02 VAT; one line of 2,14 would give 0,20.
        assertEquals(BillingEstimate(BigDecimal("2.14"), BigDecimal("0.18"), BigDecimal("0.04"), BigDecimal("0.22"), 2), estimate)
    }

    @Test
    fun `estimate - previous month not closed yet, only the current month is taken`() {
        val associationId = UUID.randomUUID()
        val from = slot<Instant>()
        every { invoiceRepository.findBillableDonationDetails(associationId, capture(from), any()) } returns listOf(row("1.00"))

        val estimate = service.estimate(associationId, Instant.parse("2027-02-01T00:10:00Z"))!!

        assertEquals(Instant.parse("2027-01-31T23:00:00Z"), from.captured)
        assertEquals(1, estimate.donationCount)
    }

    @Test
    fun `estimate - no donation, no estimate`() {
        every { invoiceRepository.findBillableDonationDetails(any(), any(), any()) } returns emptyList()

        assertNull(service.estimate(UUID.randomUUID(), passTime))
    }
}
