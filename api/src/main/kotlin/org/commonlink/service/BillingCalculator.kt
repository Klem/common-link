package org.commonlink.service

import java.math.BigDecimal
import java.math.RoundingMode
import java.time.YearMonth

/**
 * Amounts of one CommonLink monthly invoice line, or the totals of an invoice, all at scale 2 (rates at scale 4).
 *
 * @property base    Sum of the donations collected that the line covers.
 * @property feeRate CommonLink's rate applied to [base] (8 %), frozen on the line.
 * @property net     Amount excluding VAT.
 * @property vatRate VAT rate applied to [net] (20 %), frozen on the line.
 * @property vat   VAT.
 * @property total Amount including VAT, `net + vat`.
 */
data class BillingAmounts(
    val base: BigDecimal,
    val feeRate: BigDecimal,
    val net: BigDecimal,
    val vatRate: BigDecimal,
    val vat: BigDecimal,
    val total: BigDecimal,
)

/**
 * One invoice line: the donations of [sourceMonth] and their [amounts], rounded on this line.
 *
 * @property sourceMonth Europe/Paris month of the line's donations.
 * @property amounts     Amounts of the line ([BillingCalculator.compute]).
 */
data class BillingLineAmounts(
    val sourceMonth: YearMonth,
    val amounts: BillingAmounts,
)

/**
 * Amounts of a whole invoice: its lines and its totals, the sums of the lines.
 *
 * @property lines  One line per source month, oldest month first.
 * @property totals Invoice amounts: `base`, `net` and `vat` are the sums of the lines' (VAT by
 *   [BillingCalculator.invoiceVat]), `total = net + vat`; rates are those of every line.
 */
data class BillingInvoiceAmounts(
    val lines: List<BillingLineAmounts>,
    val totals: BillingAmounts,
)

/**
 * The single source of CommonLink's invoice calculation (billing sprint F3 and F3 bis, decisions 2 and 7, J19): one line
 * per source month of the donations; on each line, 8 % excl. VAT of the line's base, rounded to the cent once on that
 * line (never donation by donation), then VAT 20 % of that amount, rounded to the cent; line total = net + VAT, no further
 * rounding. The invoice's amounts are the sums of its lines, VAT included (Qonto's "somme des arrondis" method, help
 * article read on 09/12). Used by the pass of the 1st and by the current-month estimate ([MonthlyInvoiceService]).
 *
 * The rounding mode can never change a figure: on a base of n cents, 8 % is 8n/100 cents, and a half cent would need
 * 8n = 100k + 50, impossible (8n is a multiple of 8, 100k + 50 never is); VAT is h/5 cents, whose remainder is never
 * 2.5. [RoundingMode.HALF_UP] is written to make the rounding explicit; a test proves HALF_UP = HALF_EVEN = HALF_DOWN.
 */
object BillingCalculator {

    /** CommonLink's fee, excluding VAT, frozen on each invoice row. */
    val FEE_RATE: BigDecimal = BigDecimal("0.0800")

    /** VAT rate, always 20 % (no branch without VAT), frozen on each invoice row. */
    val VAT_RATE: BigDecimal = BigDecimal("0.2000")

    /** Scale of every amount: the cent. */
    const val SCALE = 2

    /**
     * Amounts of one invoice line for the donation [amounts] of one association and one source month.
     *
     * @throws IllegalArgumentException when [amounts] is empty (no line, hence no invoice, without donations, decision
     *   5), when an amount is not positive, or when an amount has more than two decimals.
     */
    fun compute(amounts: Collection<BigDecimal>): BillingAmounts {
        require(amounts.isNotEmpty()) { "No donation to bill" }
        require(amounts.all { it.signum() > 0 }) { "A donation amount is not positive" }
        // setScale without rounding: an amount with more than two decimals throws instead of being rounded silently.
        val base = amounts.fold(BigDecimal.ZERO) { sum, amount -> sum + amount.setScale(SCALE) }.setScale(SCALE)
        return fromBase(base)
    }

    /**
     * Amounts of a whole invoice: one line per source month ([compute] on that month's donation amounts), sorted by
     * month, and totals that are the sums of the lines. Group the donations with [BillingPeriod.bySourceMonth].
     *
     * @throws IllegalArgumentException when [amountsBySourceMonth] is empty, or when a month has no amount or an
     *   invalid one (see [compute]).
     */
    fun computeInvoice(amountsBySourceMonth: Map<YearMonth, Collection<BigDecimal>>): BillingInvoiceAmounts {
        require(amountsBySourceMonth.isNotEmpty()) { "No donation to bill" }
        val lines = amountsBySourceMonth.toSortedMap().map { (month, amounts) ->
            require(amounts.isNotEmpty()) { "No donation for $month" }
            BillingLineAmounts(month, compute(amounts))
        }
        val net = lines.sumOf { it.amounts.net }
        val vat = invoiceVat(lines)
        val totals = BillingAmounts(
            base = lines.sumOf { it.amounts.base },
            feeRate = FEE_RATE,
            net = net,
            vatRate = VAT_RATE,
            vat = vat,
            total = net + vat,
        )
        return BillingInvoiceAmounts(lines, totals)
    }

    /**
     * VAT of an invoice made of [lines]: the sum of the VAT rounded on each line, never the VAT of the summed net (Qonto's
     * "somme des arrondis" method; two lines of 0,08 € excl. VAT give 0,02 + 0,02 = 0,04, not 0,03). The single place of
     * this rule, so that our total stays the one Qonto computes.
     */
    fun invoiceVat(lines: List<BillingLineAmounts>): BigDecimal = lines.sumOf { it.amounts.vat }

    /** Line amounts for a [base] already summed, with [rounding] (HALF_UP outside the proof test). */
    internal fun fromBase(base: BigDecimal, rounding: RoundingMode = RoundingMode.HALF_UP): BillingAmounts {
        val net = (base * FEE_RATE).setScale(SCALE, rounding)
        val vat = (net * VAT_RATE).setScale(SCALE, rounding)
        return BillingAmounts(
            base = base.setScale(SCALE),
            feeRate = FEE_RATE,
            net = net,
            vatRate = VAT_RATE,
            vat = vat,
            total = net + vat,
        )
    }
}
