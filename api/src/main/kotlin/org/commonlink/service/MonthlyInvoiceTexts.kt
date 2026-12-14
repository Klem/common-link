package org.commonlink.service

import org.commonlink.entity.BillingInvoiceLine
import java.math.BigDecimal
import java.math.RoundingMode
import java.text.DecimalFormat
import java.text.DecimalFormatSymbols
import java.time.LocalDate
import java.time.YearMonth
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * The French texts of CommonLink's monthly invoice (billing sprint F4, plan F4.4): the title and description of each
 * line sent to Qonto, built when the invoice is issued and never stored (F3 bis, Q5), and the amount, month and date
 * formats shared with the invoice e-mail. Pure: no call, no state. The single source of these texts.
 *
 * - Title of every line: « Commission CommonLink 8 % HT » (the word of the terms of use, Julian's answer J11; on
 *   CommonLink's screens it is never « commission »).
 * - Month line: « 8 % HT des dons encaissés du 01/12 au 31/12/2026 (base : 1 000,00 €) » (decision 7).
 * - Late line, whether or not its month had an invoice: « Dons encaissés en décembre 2026 non facturés jusqu'ici
 *   (base : 12,00 €) » (Julian's answer J25 of 10/12/2026: « pour tous les cas »). The line still references the
 *   invoice of its month in the database (V116); its number is no longer printed.
 *
 * Amounts: decimal comma, a no-break space (U+00A0) between thousands and before « € »; set explicitly, since the
 * JDK's French locale groups with a narrow no-break space (U+202F). Months in words ([Locale.FRENCH]), dates
 * `dd/MM` and `dd/MM/yyyy`. The rate printed is the line's own frozen rate (0.0800 → « 8 % »).
 */
object MonthlyInvoiceTexts {

    /** No-break space (U+00A0), between thousands and before the currency sign. */
    const val NO_BREAK_SPACE = ' '

    /** Qonto's limit for an item title. */
    const val MAX_TITLE_LENGTH = 40

    /** Qonto's limit for an item description (the stricter of its text and its schema). */
    const val MAX_DESCRIPTION_LENGTH = 300

    /** Description of every late line: Julian's answer J25 of 10/12/2026. */
    private const val LATE_LINE = "Dons encaissés en %s non facturés jusqu'ici (base : %s)"

    private val FRENCH = Locale.FRENCH
    private val DAY_MONTH: DateTimeFormatter = DateTimeFormatter.ofPattern("dd/MM", FRENCH)
    private val DAY_MONTH_YEAR: DateTimeFormatter = DateTimeFormatter.ofPattern("dd/MM/yyyy", FRENCH)
    private val MONTH_YEAR: DateTimeFormatter = DateTimeFormatter.ofPattern("MMMM yyyy", FRENCH)
    private val LONG_DATE: DateTimeFormatter = DateTimeFormatter.ofPattern("EEEE d MMMM yyyy", FRENCH)

    /** A new formatter each time: [DecimalFormat] is not thread-safe. */
    private fun decimalFormat(): DecimalFormat {
        val symbols = DecimalFormatSymbols(FRENCH).apply {
            decimalSeparator = ','
            groupingSeparator = NO_BREAK_SPACE
        }
        return DecimalFormat("#,##0.00", symbols).apply { roundingMode = RoundingMode.UNNECESSARY }
    }

    /**
     * [amount] in euros, French style: `1 000,00 €` with no-break spaces.
     *
     * @throws ArithmeticException when [amount] has more than two decimals (never rounded silently).
     */
    fun euros(amount: BigDecimal): String = "${decimalFormat().format(amount.setScale(2, RoundingMode.UNNECESSARY))}$NO_BREAK_SPACE€"

    /**
     * [rate] (a fraction, `0.0800`) as a percentage without useless decimals, a plain space before the sign: `8 %`
     * (`5,5 %` for `0.0550`).
     */
    fun percent(rate: BigDecimal): String =
        "${rate.movePointRight(2).stripTrailingZeros().toPlainString().replace('.', ',')} %"

    /** [month] in words: `décembre 2026`. */
    fun month(month: YearMonth): String = month.format(MONTH_YEAR)

    /** [date] as `15/01/2027`. */
    fun date(date: LocalDate): String = date.format(DAY_MONTH_YEAR)

    /** [date] in words, with its day of the week: `vendredi 15 janvier 2027`. */
    fun longDate(date: LocalDate): String = date.format(LONG_DATE)

    /** Title of every line of an invoice whose fee rate is [feeRate]: `Commission CommonLink 8 % HT`. */
    fun lineTitle(feeRate: BigDecimal): String = "Commission CommonLink ${percent(feeRate)} HT"

    /**
     * Description of [line] (see the class description): the month line names the first and last day of the billed
     * month; a late line names its month, in the same words whether or not it references an invoice (J25).
     */
    fun lineDescription(line: BillingInvoiceLine): String {
        val base = euros(line.baseAmount)
        if (!line.isLate()) {
            val first = line.periodMonth.atDay(1)
            val last = line.periodMonth.atEndOfMonth()
            return "${percent(line.feeRate)} HT des dons encaissés du " +
                "${first.format(DAY_MONTH)} au ${last.format(DAY_MONTH_YEAR)} (base : $base)"
        }
        return LATE_LINE.format(month(line.sourceMonth), base)
    }

    /**
     * The Qonto item of [line]: its title and description, quantity 1, unit price = the line's amount excluding VAT,
     * VAT rate = the line's (fractions, as Qonto expects). Qonto then computes the line's VAT exactly as
     * [BillingCalculator] did (rounded on the line).
     */
    fun item(line: BillingInvoiceLine): QontoInvoiceItem = QontoInvoiceItem(
        title = lineTitle(line.feeRate),
        description = lineDescription(line),
        quantity = BigDecimal.ONE,
        unitPrice = line.netAmount.setScale(2, RoundingMode.UNNECESSARY),
        vatRate = line.vatRate,
    )
}
