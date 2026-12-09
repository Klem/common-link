package org.commonlink.service

import io.mockk.every
import io.mockk.mockk
import io.mockk.slot
import io.mockk.verify
import org.commonlink.entity.BillingInvoice
import org.commonlink.repository.BillableDonationRow
import org.commonlink.repository.BillingInvoiceDonationRepository
import org.commonlink.repository.BillingInvoiceLineRepository
import org.commonlink.repository.BillingInvoiceRepository
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import java.math.BigDecimal
import java.time.Instant
import java.time.LocalDate
import java.time.YearMonth
import java.util.UUID

/**
 * Covers [MonthlyInvoiceWriter] (billing sprint F3 bis) with mocked repositories: one line per source month, the invoice
 * a late line cites (read for the same association and the line's month, or null), the invoice written with the sums of
 * its lines, nothing written when the invoice already exists, and the consistency checks. The SQL itself (constraints,
 * native inserts) is proven in `BillingInvoicePostgresTest`.
 *
 * Billed month: January 2027 (Paris winter time, UTC+1).
 */
class MonthlyInvoiceWriterTest {

    private val invoiceRepository = mockk<BillingInvoiceRepository>()
    private val lineRepository = mockk<BillingInvoiceLineRepository>()
    private val linkRepository = mockk<BillingInvoiceDonationRepository>()
    private val writer = MonthlyInvoiceWriter(invoiceRepository, lineRepository, linkRepository)

    private val associationId = UUID.randomUUID()
    private val january = YearMonth.of(2027, 1)
    private val december = YearMonth.of(2026, 12)
    private val now = Instant.parse("2027-02-01T00:30:00Z")

    /** One call of [BillingInvoiceLineRepository.insertLine], as received. */
    private data class InsertedLine(
        val invoiceId: UUID,
        val periodMonth: LocalDate,
        val sourceMonth: LocalDate,
        val base: BigDecimal,
        val feeRate: BigDecimal,
        val net: BigDecimal,
        val vatRate: BigDecimal,
        val vat: BigDecimal,
        val total: BigDecimal,
        val referencedInvoiceId: UUID?,
        val now: Instant,
    )

    private val insertedLines = mutableListOf<InsertedLine>()
    private val invoiceId = slot<UUID>()
    private val base = slot<BigDecimal>()
    private val net = slot<BigDecimal>()
    private val vat = slot<BigDecimal>()
    private val total = slot<BigDecimal>()
    private val periodMonth = slot<LocalDate>()

    private fun row(amount: String, confirmedAt: String) = object : BillableDonationRow {
        private val id = UUID.randomUUID()
        override fun getId() = id
        override fun getAmount() = BigDecimal(amount)
        override fun getConfirmedAt(): Instant = Instant.parse(confirmedAt)
    }

    private fun invoiceOf(month: YearMonth) = BillingInvoice(
        id = UUID.randomUUID(),
        associationId = associationId,
        periodMonth = month,
        baseAmount = BigDecimal("10.00"),
        feeRate = BigDecimal("0.0800"),
        netAmount = BigDecimal("0.80"),
        vatRate = BigDecimal("0.2000"),
        vatAmount = BigDecimal("0.16"),
        totalAmount = BigDecimal("0.96"),
        createdAt = now,
        updatedAt = now,
    )

    private fun donations(vararg rows: BillableDonationRow) {
        every { invoiceRepository.findBillableDonations(associationId, any(), any()) } returns rows.toList()
    }

    @BeforeEach
    fun setUp() {
        every {
            invoiceRepository.insertIfAbsent(
                capture(invoiceId), associationId, capture(periodMonth), capture(base), any(), capture(net), any(),
                capture(vat), capture(total), now,
            )
        } returns 1
        every {
            lineRepository.insertLine(any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any())
        } answers {
            insertedLines += InsertedLine(
                invoiceId = arg(1), periodMonth = arg(2), sourceMonth = arg(3), base = arg(4), feeRate = arg(5),
                net = arg(6), vatRate = arg(7), vat = arg(8), total = arg(9), referencedInvoiceId = arg(10), now = arg(11),
            )
            1
        }
        every { linkRepository.link(any(), any()) } answers { secondArg<Collection<UUID>>().size }
    }

    @Test
    fun `donations of M and of M - 1 - two lines, the late one cites the December invoice, the invoice is their sum`() {
        val decemberInvoice = invoiceOf(december)
        val refAssociation = slot<UUID>()
        val refMonth = slot<YearMonth>()
        every { invoiceRepository.findByAssociationIdAndPeriodMonth(capture(refAssociation), capture(refMonth)) } returns
            decemberInvoice
        // 31 December 23:50 Paris (late) and 15 January.
        val late = row("1.07", "2026-12-31T22:50:00Z")
        val onTime = row("1.07", "2027-01-15T10:00:00Z")
        donations(late, onTime)

        val result = writer.writeFor(associationId, january, now)

        assertEquals(MonthlyInvoiceWriteResult(MonthlyInvoiceOutcome.CREATED, lateLines = 1, unreferencedLateLines = 0), result)
        assertEquals(associationId, refAssociation.captured)
        assertEquals(december, refMonth.captured)
        verify(exactly = 1) { invoiceRepository.findByAssociationIdAndPeriodMonth(any(), any()) }

        assertEquals(2, insertedLines.size)
        val (lateLine, monthLine) = insertedLines
        assertEquals(LocalDate.of(2026, 12, 1), lateLine.sourceMonth)
        assertEquals(decemberInvoice.id, lateLine.referencedInvoiceId)
        assertEquals(LocalDate.of(2027, 1, 1), monthLine.sourceMonth)
        assertNull(monthLine.referencedInvoiceId)
        insertedLines.forEach {
            assertEquals(invoiceId.captured, it.invoiceId)
            assertEquals(LocalDate.of(2027, 1, 1), it.periodMonth)
            assertEquals(now, it.now)
            assertEquals(BigDecimal("1.07"), it.base)
            assertEquals(BigDecimal("0.0800"), it.feeRate)
            assertEquals(BigDecimal("0.09"), it.net)
            assertEquals(BigDecimal("0.2000"), it.vatRate)
            assertEquals(BigDecimal("0.02"), it.vat)
            assertEquals(BigDecimal("0.11"), it.total)
        }

        // The invoice holds the sums of its lines: 0,22, not the 0,20 of a single line of 2,14.
        assertEquals(LocalDate.of(2027, 1, 1), periodMonth.captured)
        assertEquals(insertedLines.sumOf { it.base }, base.captured)
        assertEquals(insertedLines.sumOf { it.net }, net.captured)
        assertEquals(insertedLines.sumOf { it.vat }, vat.captured)
        assertEquals(insertedLines.sumOf { it.total }, total.captured)
        assertEquals(BigDecimal("0.22"), total.captured)
        verify(exactly = 1) { linkRepository.link(invoiceId.captured, listOf(late.getId(), onTime.getId())) }
    }

    @Test
    fun `a late line whose month had no invoice cites nothing`() {
        every { invoiceRepository.findByAssociationIdAndPeriodMonth(associationId, december) } returns null
        donations(row("12.00", "2026-12-20T10:00:00Z"), row("30.00", "2027-01-20T10:00:00Z"))

        val result = writer.writeFor(associationId, january, now)

        assertEquals(MonthlyInvoiceWriteResult(MonthlyInvoiceOutcome.CREATED, lateLines = 1, unreferencedLateLines = 1), result)
        assertEquals(listOf(null, null), insertedLines.map { it.referencedInvoiceId })
        assertEquals(listOf(LocalDate.of(2026, 12, 1), LocalDate.of(2027, 1, 1)), insertedLines.map { it.sourceMonth })
    }

    @Test
    fun `an invoice made of a single late line - no donation in M, no month line`() {
        val decemberInvoice = invoiceOf(december)
        every { invoiceRepository.findByAssociationIdAndPeriodMonth(associationId, december) } returns decemberInvoice
        donations(row("12.00", "2026-12-31T22:58:00Z"))

        val result = writer.writeFor(associationId, january, now)

        assertEquals(MonthlyInvoiceOutcome.CREATED, result.outcome)
        val line = insertedLines.single()
        assertEquals(LocalDate.of(2026, 12, 1), line.sourceMonth)
        assertEquals(LocalDate.of(2027, 1, 1), line.periodMonth)
        assertEquals(decemberInvoice.id, line.referencedInvoiceId)
        assertEquals(BigDecimal("12.00"), base.captured)
        assertEquals(BigDecimal("0.96"), net.captured)
    }

    @Test
    fun `only donations of M - one month line, no invoice looked up`() {
        donations(row("1000.00", "2027-01-10T10:00:00Z"))

        val result = writer.writeFor(associationId, january, now)

        assertEquals(MonthlyInvoiceWriteResult(MonthlyInvoiceOutcome.CREATED), result)
        assertNull(insertedLines.single().referencedInvoiceId)
        assertEquals(BigDecimal("96.00"), total.captured)
        verify(exactly = 0) { invoiceRepository.findByAssociationIdAndPeriodMonth(any(), any()) }
    }

    @Test
    fun `the invoice already exists - neither line nor link written`() {
        every { invoiceRepository.insertIfAbsent(any(), any(), any(), any(), any(), any(), any(), any(), any(), any()) } returns 0
        every { invoiceRepository.findByAssociationIdAndPeriodMonth(associationId, december) } returns null
        donations(row("12.00", "2026-12-20T10:00:00Z"), row("30.00", "2027-01-20T10:00:00Z"))

        assertEquals(MonthlyInvoiceWriteResult(MonthlyInvoiceOutcome.ALREADY_INVOICED), writer.writeFor(associationId, january, now))

        verify(exactly = 0) { lineRepository.insertLine(any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any()) }
        verify(exactly = 0) { linkRepository.link(any(), any()) }
    }

    @Test
    fun `no donation left - nothing written`() {
        donations()

        assertEquals(MonthlyInvoiceWriteResult(MonthlyInvoiceOutcome.NOTHING_TO_BILL), writer.writeFor(associationId, january, now))

        verify(exactly = 0) { invoiceRepository.insertIfAbsent(any(), any(), any(), any(), any(), any(), any(), any(), any(), any()) }
    }

    @Test
    fun `fewer lines inserted than calculated - exception, the transaction rolls back`() {
        every { invoiceRepository.findByAssociationIdAndPeriodMonth(associationId, december) } returns null
        every {
            lineRepository.insertLine(any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any())
        } returns 0
        donations(row("12.00", "2026-12-20T10:00:00Z"), row("30.00", "2027-01-20T10:00:00Z"))

        assertThrows(IllegalStateException::class.java) { writer.writeFor(associationId, january, now) }

        verify(exactly = 0) { linkRepository.link(any(), any()) }
    }

    @Test
    fun `fewer links than donations read - exception`() {
        every { linkRepository.link(any(), any()) } returns 0
        donations(row("30.00", "2027-01-20T10:00:00Z"))

        assertThrows(IllegalStateException::class.java) { writer.writeFor(associationId, january, now) }
    }

    @Test
    fun `a donation dated after the billed month - exception, nothing written`() {
        // 1 February 2027, 00:00 Paris: outside the window the query asks for; refused rather than billed in January.
        donations(row("30.00", "2027-01-31T23:00:00Z"))

        assertThrows(IllegalStateException::class.java) { writer.writeFor(associationId, january, now) }

        verify(exactly = 0) { invoiceRepository.insertIfAbsent(any(), any(), any(), any(), any(), any(), any(), any(), any(), any()) }
    }
}
