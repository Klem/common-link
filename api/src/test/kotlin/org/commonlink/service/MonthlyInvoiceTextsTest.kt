package org.commonlink.service

import org.commonlink.entity.BillingInvoiceLine
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.math.BigDecimal
import java.time.Instant
import java.time.LocalDate
import java.time.YearMonth
import java.util.UUID

/**
 * [MonthlyInvoiceTexts] (billing sprint F4, plan F4.4): the exact texts of each kind of line, Qonto's limits, the
 * French amount format (no-break space U+00A0, never the JDK's U+202F), months and dates in French.
 */
class MonthlyInvoiceTextsTest {

    private val nbsp = ' '
    private val december = YearMonth.of(2026, 12)
    private val january = YearMonth.of(2027, 1)

    private fun line(
        periodMonth: YearMonth,
        sourceMonth: YearMonth = periodMonth,
        base: String,
        net: String,
        referencedInvoiceId: UUID? = null,
    ) = BillingInvoiceLine(
        id = UUID.randomUUID(),
        invoiceId = UUID.randomUUID(),
        periodMonth = periodMonth,
        sourceMonth = sourceMonth,
        baseAmount = BigDecimal(base),
        feeRate = BigDecimal("0.0800"),
        netAmount = BigDecimal(net),
        vatRate = BigDecimal("0.2000"),
        vatAmount = BigDecimal(net).multiply(BigDecimal("0.2")).setScale(2, java.math.RoundingMode.HALF_UP),
        totalAmount = BigDecimal(net).multiply(BigDecimal("1.2")).setScale(2, java.math.RoundingMode.HALF_UP),
        referencedInvoiceId = referencedInvoiceId,
        createdAt = Instant.parse("2027-01-01T00:30:00Z"),
    )

    @Test
    fun `title - Commission CommonLink 8 % HT, 28 characters, from the line's frozen rate`() {
        val title = MonthlyInvoiceTexts.lineTitle(BigDecimal("0.0800"))

        assertEquals("Commission CommonLink 8 % HT", title)
        assertEquals(28, title.length)
        assertEquals("Commission CommonLink 5,5 % HT", MonthlyInvoiceTexts.lineTitle(BigDecimal("0.0550")))
    }

    @Test
    fun `month line - first and last day of the billed month and the base`() {
        val text = MonthlyInvoiceTexts.lineDescription(line(december, base = "1000.00", net = "80.00"), null)

        assertEquals("8 % HT des dons encaissés du 01/12 au 31/12/2026 (base : 1${nbsp}000,00$nbsp€)", text)
        assertEquals(
            "8 % HT des dons encaissés du 01/02 au 28/02/2027 (base : 1,00$nbsp€)",
            MonthlyInvoiceTexts.lineDescription(line(YearMonth.of(2027, 2), base = "1.00", net = "0.08"), null),
        )
    }

    @Test
    fun `late line citing its month's invoice - its number, the month in words, the base`() {
        val late = line(january, sourceMonth = december, base = "12.00", net = "0.96", referencedInvoiceId = UUID.randomUUID())

        assertEquals(
            "Dons encaissés en décembre 2026 non inclus dans la facture n° F-2027-004 (base : 12,00$nbsp€)",
            MonthlyInvoiceTexts.lineDescription(late, "F-2027-004"),
        )
        assertThrows(IllegalArgumentException::class.java) { MonthlyInvoiceTexts.lineDescription(late, null) }
        assertThrows(IllegalArgumentException::class.java) { MonthlyInvoiceTexts.lineDescription(late, " ") }
    }

    @Test
    fun `late line without an invoice to cite - proposal J25, never an empty number`() {
        val late = line(january, sourceMonth = december, base = "12.00", net = "0.96")

        val text = MonthlyInvoiceTexts.lineDescription(late, null)

        assertEquals("Dons encaissés en décembre 2026 non facturés jusqu'ici (base : 12,00$nbsp€)", text)
        assertFalse(text.contains("n°"))
    }

    @Test
    fun `amounts - decimal comma, U+00A0 between thousands and before the euro sign, never U+202F nor rounding`() {
        assertEquals("0,08$nbsp€", MonthlyInvoiceTexts.euros(BigDecimal("0.08")))
        assertEquals("1${nbsp}000,00$nbsp€", MonthlyInvoiceTexts.euros(BigDecimal("1000")))
        assertEquals("9${nbsp}999${nbsp}999${nbsp}999,99$nbsp€", MonthlyInvoiceTexts.euros(BigDecimal("9999999999.99")))
        assertFalse(MonthlyInvoiceTexts.euros(BigDecimal("1234567.89")).contains(' '))
        assertThrows(ArithmeticException::class.java) { MonthlyInvoiceTexts.euros(BigDecimal("0.085")) }
    }

    @Test
    fun `months and dates in French`() {
        assertEquals("décembre 2026", MonthlyInvoiceTexts.month(december))
        assertEquals("février 2027", MonthlyInvoiceTexts.month(YearMonth.of(2027, 2)))
        assertEquals("15/01/2027", MonthlyInvoiceTexts.date(LocalDate.of(2027, 1, 15)))
        assertEquals("vendredi 15 janvier 2027", MonthlyInvoiceTexts.longDate(LocalDate.of(2027, 1, 15)))
        assertEquals("lundi 15 février 2027", MonthlyInvoiceTexts.longDate(LocalDate.of(2027, 2, 15)))
    }

    /** The largest base a NUMERIC(12,2) column holds, with the longest number Qonto prints (40 characters), still fits. */
    @Test
    fun `item - quantity 1, unit price the line's net, its VAT rate, largest base within Qonto's 300 characters`() {
        val month = line(december, base = "9999999999.99", net = "800000000.00")
        val late = line(january, sourceMonth = december, base = "9999999999.99", net = "800000000.00", referencedInvoiceId = UUID.randomUUID())

        val item = MonthlyInvoiceTexts.item(month, null)
        val lateItem = MonthlyInvoiceTexts.item(late, "F".repeat(40))

        assertEquals("Commission CommonLink 8 % HT", item.title)
        assertEquals(BigDecimal.ONE, item.quantity)
        assertEquals(BigDecimal("800000000.00"), item.unitPrice)
        assertEquals(0, BigDecimal("0.2").compareTo(item.vatRate))
        assertTrue(item.description.length <= MonthlyInvoiceTexts.MAX_DESCRIPTION_LENGTH)
        assertTrue(lateItem.description.length <= MonthlyInvoiceTexts.MAX_DESCRIPTION_LENGTH)
        assertTrue(item.title.length <= MonthlyInvoiceTexts.MAX_TITLE_LENGTH)
    }
}
