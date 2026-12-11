package org.commonlink.service

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.math.BigDecimal
import java.math.RoundingMode
import java.time.YearMonth

/**
 * Covers [BillingCalculator]: the examples of plan F3.3, scale 2 everywhere, the "no half cent" proof, and the invoice
 * of several lines of F3 bis (rounded per line, totals = sums of the lines, VAT = sum of the line VAT).
 */
class BillingCalculatorTest {

    private fun amounts(vararg values: String) = values.map(::BigDecimal)

    private fun assertLine(result: BillingAmounts, base: String, net: String, vat: String, total: String) {
        assertEquals(BigDecimal(base), result.base)
        assertEquals(BigDecimal(net), result.net)
        assertEquals(BigDecimal(vat), result.vat)
        assertEquals(BigDecimal(total), result.total)
        listOf(result.base, result.net, result.vat, result.total).forEach { assertEquals(2, it.scale()) }
        assertEquals(BigDecimal("0.0800"), result.feeRate)
        assertEquals(BigDecimal("0.2000"), result.vatRate)
    }

    @Test
    fun `base 1000 gives 80, 16 and 96`() {
        assertLine(BillingCalculator.compute(amounts("1000.00")), "1000.00", "80.00", "16.00", "96.00")
    }

    @Test
    fun `the smallest donation, 1 euro, gives 0,08, 0,02 and 0,10`() {
        assertLine(BillingCalculator.compute(amounts("1.00")), "1.00", "0.08", "0.02", "0.10")
    }

    @Test
    fun `base 1,63 is rounded on the line - 0,13, 0,03, 0,16, as Qonto computes it`() {
        assertLine(BillingCalculator.compute(amounts("1.63")), "1.63", "0.13", "0.03", "0.16")
    }

    @Test
    fun `three donations of 10,05 are summed before rounding - 2,41, 0,48, 2,89`() {
        assertLine(BillingCalculator.compute(amounts("10.05", "10.05", "10.05")), "30.15", "2.41", "0.48", "2.89")
    }

    @Test
    fun `several donations of different scales are summed at scale 2`() {
        assertLine(BillingCalculator.compute(amounts("50", "12.5", "7.25")), "69.75", "5.58", "1.12", "6.70")
    }

    @Test
    fun `the largest base a NUMERIC(12,2) holds gives a total that still fits`() {
        val result = BillingCalculator.compute(amounts("9999999999.99"))

        assertEquals(BigDecimal("800000000.00"), result.net)
        assertEquals(BigDecimal("160000000.00"), result.vat)
        assertEquals(BigDecimal("960000000.00"), result.total)
        assertTrue(result.total.precision() <= 12)
    }

    @Test
    fun `an empty list is refused - no invoice for a month without donations`() {
        assertThrows(IllegalArgumentException::class.java) { BillingCalculator.compute(emptyList()) }
    }

    @Test
    fun `a zero or negative amount is refused`() {
        assertThrows(IllegalArgumentException::class.java) { BillingCalculator.compute(amounts("10.00", "0.00")) }
        assertThrows(IllegalArgumentException::class.java) { BillingCalculator.compute(amounts("-1.00")) }
    }

    @Test
    fun `an amount with more than two decimals is refused, never rounded silently`() {
        assertThrows(ArithmeticException::class.java) { BillingCalculator.compute(amounts("1.005")) }
    }

    private val november = YearMonth.of(2026, 11)
    private val december = YearMonth.of(2026, 12)

    @Test
    fun `computeInvoice - one line equals compute, the totals are that line`() {
        val invoice = BillingCalculator.computeInvoice(mapOf(december to amounts("1000.00")))

        assertEquals(1, invoice.lines.size)
        assertEquals(december, invoice.lines.single().sourceMonth)
        assertEquals(BillingCalculator.compute(amounts("1000.00")), invoice.lines.single().amounts)
        assertLine(invoice.totals, "1000.00", "80.00", "16.00", "96.00")
    }

    @Test
    fun `computeInvoice - two lines of 1,07 are rounded each - 0,18, 0,04, 0,22, not one line of 2,14`() {
        val invoice = BillingCalculator.computeInvoice(mapOf(december to amounts("1.07"), november to amounts("1.07")))

        invoice.lines.forEach { assertLine(it.amounts, "1.07", "0.09", "0.02", "0.11") }
        assertLine(invoice.totals, "2.14", "0.18", "0.04", "0.22")
        // A single line of the same base would give 0,17 / 0,03 / 0,20: the one-line calculation is not reused.
        assertLine(BillingCalculator.compute(amounts("2.14")), "2.14", "0.17", "0.03", "0.20")
    }

    @Test
    fun `computeInvoice - two lines of 1,00 - VAT is the sum of the rounded line VAT, 0,04 (Qonto's method)`() {
        val invoice = BillingCalculator.computeInvoice(mapOf(november to amounts("1.00"), december to amounts("1.00")))

        assertLine(invoice.totals, "2.00", "0.16", "0.04", "0.20")
    }

    @Test
    fun `computeInvoice - lines sorted by month, oldest first, whatever the map order`() {
        val october = YearMonth.of(2026, 10)
        val invoice = BillingCalculator.computeInvoice(
            linkedMapOf(december to amounts("3.00"), october to amounts("1.00"), november to amounts("2.00")),
        )

        assertEquals(listOf(october, november, december), invoice.lines.map { it.sourceMonth })
        assertEquals(listOf("1.00", "2.00", "3.00").map(::BigDecimal), invoice.lines.map { it.amounts.base })
    }

    @Test
    fun `computeInvoice - totals are the sums of the lines, at scale 2`() {
        val invoice = BillingCalculator.computeInvoice(
            mapOf(november to amounts("10.05", "10.05", "10.05"), december to amounts("1.63", "250.00")),
        )
        val lines = invoice.lines.map { it.amounts }

        assertEquals(lines.sumOf { it.base }, invoice.totals.base)
        assertEquals(lines.sumOf { it.net }, invoice.totals.net)
        assertEquals(lines.sumOf { it.vat }, invoice.totals.vat)
        assertEquals(lines.sumOf { it.total }, invoice.totals.total)
        assertEquals(invoice.totals.net + invoice.totals.vat, invoice.totals.total)
        assertLine(invoice.totals, "281.78", "22.54", "4.51", "27.05")
    }

    @Test
    fun `invoiceVat - the sum of the line VAT, never the VAT of the summed net`() {
        val line = BillingLineAmounts(november, BillingCalculator.compute(amounts("1.00")))

        assertEquals(BigDecimal("0.04"), BillingCalculator.invoiceVat(listOf(line, line.copy(sourceMonth = december))))
        assertEquals(BigDecimal("0.02"), BillingCalculator.invoiceVat(listOf(line)))
    }

    @Test
    fun `computeInvoice - an empty map and a month without amount are refused`() {
        assertThrows(IllegalArgumentException::class.java) { BillingCalculator.computeInvoice(emptyMap()) }
        assertThrows(IllegalArgumentException::class.java) {
            BillingCalculator.computeInvoice(mapOf(december to amounts("1.00"), november to emptyList()))
        }
    }

    @Test
    fun `no half cent - HALF_UP, HALF_EVEN and HALF_DOWN agree on every base from 0,01 to 1 000,00`() {
        for (cents in 1L..100_000L) {
            val base = BigDecimal.valueOf(cents, 2)
            val up = BillingCalculator.fromBase(base, RoundingMode.HALF_UP)
            val even = BillingCalculator.fromBase(base, RoundingMode.HALF_EVEN)
            val down = BillingCalculator.fromBase(base, RoundingMode.HALF_DOWN)
            assertTrue(up == even && up == down, "base $base")
        }
    }
}
