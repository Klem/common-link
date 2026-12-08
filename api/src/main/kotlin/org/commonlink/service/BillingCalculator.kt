package org.commonlink.service

import java.math.BigDecimal
import java.math.RoundingMode

/**
 * Amounts of one CommonLink monthly invoice line, all at scale 2 (rates at scale 4).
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
 * The single source of CommonLink's invoice calculation (billing sprint F3, decisions 2 and 7): 8 % excl. VAT of the
 * month's base, rounded to the cent once, on the line (never donation by donation), then VAT 20 % of that amount,
 * rounded to the cent; total = net + VAT, no further rounding. Used by the pass of the 1st and by the current-month
 * estimate ([MonthlyInvoiceService]).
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
     * Invoice amounts for the donation [amounts] of one association and one month.
     *
     * @throws IllegalArgumentException when [amounts] is empty (no invoice for a month without donations, decision 5),
     *   when an amount is not positive, or when an amount has more than two decimals.
     */
    fun compute(amounts: Collection<BigDecimal>): BillingAmounts {
        require(amounts.isNotEmpty()) { "No donation to bill" }
        require(amounts.all { it.signum() > 0 }) { "A donation amount is not positive" }
        // setScale without rounding: an amount with more than two decimals throws instead of being rounded silently.
        val base = amounts.fold(BigDecimal.ZERO) { sum, amount -> sum + amount.setScale(SCALE) }.setScale(SCALE)
        return fromBase(base)
    }

    /** Invoice amounts for a [base] already summed, with [rounding] (HALF_UP outside the proof test). */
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
