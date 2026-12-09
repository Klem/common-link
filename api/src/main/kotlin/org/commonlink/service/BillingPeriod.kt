package org.commonlink.service

import org.commonlink.repository.BillableDonationRow
import org.commonlink.service.accounting.AccountingOperationService
import java.math.BigDecimal
import java.time.Duration
import java.time.Instant
import java.time.YearMonth

/**
 * Month arithmetic of CommonLink's monthly invoices (billing sprint F3, decisions 5 and 6), in Europe/Paris like the
 * accounting export ([AccountingOperationService.ZONE]). The single source of the month bounds for the pass of the 1st
 * and the current-month estimate, so that both take the same donations.
 */
object BillingPeriod {

    /**
     * The month the pass of the 1st bills at [now]: the month before the Paris month of `now − grace`. The grace
     * delays the pass of month M to 1 a.m. on the 1st by default, so that a payment of 23:59 re-read by the HelloAsso
     * reconciler within the hour is still billed in M. Before that hour, it gives M − 1, already billed.
     */
    fun monthToBill(now: Instant, grace: Duration): YearMonth = monthOf(now.minus(grace)).minusMonths(1)

    /** Europe/Paris month of [instant]. */
    fun monthOf(instant: Instant): YearMonth = YearMonth.from(instant.atZone(AccountingOperationService.ZONE))

    /** First instant of [month] in Europe/Paris (inclusive). */
    fun startOf(month: YearMonth): Instant = AccountingOperationService.startOf(month.atDay(1))

    /** First instant after [month] in Europe/Paris (exclusive). */
    fun endOf(month: YearMonth): Instant = AccountingOperationService.endOf(month.atEndOfMonth())

    /**
     * Lower bound of the donations the pass of [month] takes: the start of the month before (plan F3.5). A donation
     * of M − 1 collected after M − 1 was closed goes to the invoice of M; older unbilled donations are only reported
     * (decision Q2).
     */
    fun floorOf(month: YearMonth): Instant = startOf(month.minusMonths(1))

    /**
     * The donation amounts of [rows] grouped by source month, the Paris month of their `confirmedAt` ([monthOf]), oldest
     * month first: the input of [BillingCalculator.computeInvoice]. The single grouping of the pass of the 1st and of the
     * current-month estimate (billing sprint F3 bis), so that both make the same lines.
     */
    fun bySourceMonth(rows: Collection<BillableDonationRow>): Map<YearMonth, List<BigDecimal>> =
        rows.groupBy({ monthOf(it.getConfirmedAt()) }, { it.getAmount() }).toSortedMap()
}
