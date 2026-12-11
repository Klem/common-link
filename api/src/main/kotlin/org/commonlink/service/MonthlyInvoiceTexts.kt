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
 * - Late line citing the invoice of its month: « Dons encaissés en décembre 2026 non inclus dans la facture
 *   n° F-2027-004 (base : 12,00 €) » (Julian's answer J19).
 * - Late line whose month had no invoice: « Dons encaissés en décembre 2026 non facturés jusqu'ici (base : 12,00 €) »
 *   (proposal J25 of the mail of 09/12, applied while Julian has not answered).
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

    /** Description of a late line whose month had no invoice to cite: proposal J25, pending Julian's answer. */
    private const val UNREFERENCED_LATE_LINE = "Dons encaissés en %s non facturés jusqu'ici (base : %s)"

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
     * month; a late line names its month and cites [referencedNumber], the Qonto number of the invoice of that month,
     * when the line cites one.
     *
     * @throws IllegalArgumentException when a late line cites an invoice but [referencedNumber] is blank: never an
     *   empty « n° » (F3bis.11, Q5).
     */
    fun lineDescription(line: BillingInvoiceLine, referencedNumber: String?): String {
        val base = euros(line.baseAmount)
        if (!line.isLate()) {
            val first = line.periodMonth.atDay(1)
            val last = line.periodMonth.atEndOfMonth()
            return "${percent(line.feeRate)} HT des dons encaissés du " +
                "${first.format(DAY_MONTH)} au ${last.format(DAY_MONTH_YEAR)} (base : $base)"
        }
        if (line.referencedInvoiceId == null) return UNREFERENCED_LATE_LINE.format(month(line.sourceMonth), base)
        require(!referencedNumber.isNullOrBlank()) { "a late line citing an invoice needs that invoice's number" }
        return "Dons encaissés en ${month(line.sourceMonth)} non inclus dans la facture n° $referencedNumber (base : $base)"
    }

    /**
     * The Qonto item of [line]: its title and description, quantity 1, unit price = the line's amount excluding VAT,
     * VAT rate = the line's (fractions, as Qonto expects). Qonto then computes the line's VAT exactly as
     * [BillingCalculator] did (rounded on the line).
     */
    fun item(line: BillingInvoiceLine, referencedNumber: String?): QontoInvoiceItem = QontoInvoiceItem(
        title = lineTitle(line.feeRate),
        description = lineDescription(line, referencedNumber),
        quantity = BigDecimal.ONE,
        unitPrice = line.netAmount.setScale(2, RoundingMode.UNNECESSARY),
        vatRate = line.vatRate,
    )
}
