package org.commonlink.service

import org.commonlink.repository.BillableDonationRow
import org.commonlink.service.accounting.AccountingOperationService
import java.math.BigDecimal
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.YearMonth

/**
 * Month arithmetic of CommonLink's monthly invoices (billing sprint F3, decisions 5 and 6), in Europe/Paris like the
 * accounting export ([AccountingOperationService.ZONE]). The single source of the month bounds for the pass of the 1st
 * and the current-month estimate, so that both take the same donations, and of the invoice dates (due date, announced
 * date, billing sprint F4).
 */
object BillingPeriod {

    /** Day of the month of the debit, and so of every invoice's due date (decision 5). */
    const val DUE_DAY = 15

    /**
     * Minimum number of days between our invoice e-mail, which is the prior notification of the debit, and the debit
     * (decision 5, accepted in article 22 of the terms of use). Applied twice: to the due date printed at the issue
     * ([dueDateOf]) and to the date the e-mail announces when it leaves ([announcedSettlementDateOf]). A code constant,
     * not a database CHECK: a contractual delay must not need a migration to change (C17 of billing sprint F4, adjusted
     * on 09/12).
     */
    const val MIN_NOTICE_DAYS = 10

    /**
     * Due date printed on an invoice issued on [issueDate] (billing sprint F4, C7): the [DUE_DAY] of the same month when
     * that leaves at least [MIN_NOTICE_DAYS] days (an issue up to the 5th), otherwise the [DUE_DAY] of the next month.
     * Also the first [DUE_DAY] that leaves [MIN_NOTICE_DAYS] days after any day. The e-mail may leave later than the
     * issue: the date it announces is [announcedSettlementDateOf].
     */
    fun dueDateOf(issueDate: LocalDate): LocalDate {
        val sameMonth = issueDate.withDayOfMonth(DUE_DAY)
        return if (!issueDate.plusDays(MIN_NOTICE_DAYS.toLong()).isAfter(sameMonth)) sameMonth else sameMonth.plusMonths(1)
    }

    /**
     * The debit date (or transfer deadline) our invoice e-mail announces when it leaves on [sendingDay] (Paris day), for
     * an invoice whose printed due date is [dueDate] (Klem's decision of 09/12, « Reporter au 15 suivant »): [dueDate]
     * when it still leaves at least [MIN_NOTICE_DAYS] days, otherwise the next [DUE_DAY] that leaves them
     * ([dueDateOf] of [sendingDay]), which is after [dueDate]. Never a past date, never less than [MIN_NOTICE_DAYS] days
     * of notice. The Qonto invoice keeps its printed due date; no penalty applies for the move.
     */
    fun announcedSettlementDateOf(dueDate: LocalDate, sendingDay: LocalDate): LocalDate =
        if (!sendingDay.plusDays(MIN_NOTICE_DAYS.toLong()).isAfter(dueDate)) dueDate else dueDateOf(sendingDay)

    /**
     * How many TARGET2 business days before its date a debit is created at the earliest (billing sprint F5, C74): the
     * latest Qonto accepts is [LAST_DEBIT_CREATION_BUSINESS_DAYS] (Qonto's help centre), one more business day leaves a
     * margin for an outage of Qonto.
     */
    const val DEBIT_CREATION_BUSINESS_DAYS = 4

    /** How many TARGET2 business days before its date a debit is created at the latest (Qonto's minimum, C74). */
    const val LAST_DEBIT_CREATION_BUSINESS_DAYS = 3

    /** How many calendar days before the debit our reminder e-mail leaves at the earliest (decision 13, C86). */
    const val REMINDER_DAYS = 5

    /**
     * First day (Paris) on which the debit of [collectionDate] is created at Qonto: the
     * [DEBIT_CREATION_BUSINESS_DAYS]th business day before it (11/01/2027 for the 15/01/2027).
     */
    fun debitCreationDayOf(collectionDate: LocalDate): LocalDate =
        BusinessDayCalendar.minusBusinessDays(collectionDate, DEBIT_CREATION_BUSINESS_DAYS)

    /**
     * Last day (Paris) on which the debit of [collectionDate] can still be created: the
     * [LAST_DEBIT_CREATION_BUSINESS_DAYS]th business day before it (12/01/2027 for the 15/01/2027). After it, the invoice
     * is not debited on that date and is presented again (notice `RETRY`, [BillingDebitStore.retryBeforeDebit]).
     */
    fun lastDebitCreationDayOf(collectionDate: LocalDate): LocalDate =
        BusinessDayCalendar.minusBusinessDays(collectionDate, LAST_DEBIT_CREATION_BUSINESS_DAYS)

    /** First day (Paris) on which the reminder of the debit of [collectionDate] leaves: [REMINDER_DAYS] days before. */
    fun reminderDayOf(collectionDate: LocalDate): LocalDate = collectionDate.minusDays(REMINDER_DAYS.toLong())

    /**
     * Date of a new presentation announced on [noticeDay] (billing sprint F6, C4): the first TARGET2 business day at
     * least [MIN_NOTICE_DAYS] days after the notice. Its reminder day is then always after [noticeDay] and its creation
     * window never closed yet (over the holidays it may open on [noticeDay] itself: 22/12/2028 → 02/01/2029).
     */
    fun representationDateOf(noticeDay: LocalDate): LocalDate {
        var date = noticeDay.plusDays(MIN_NOTICE_DAYS.toLong())
        while (!BusinessDayCalendar.isBusinessDay(date)) date = date.plusDays(1)
        return date
    }

    /**
     * Date of a postponement announced on [noticeDay] (billing sprint F6, decision 7, C4): the first [DUE_DAY] at least
     * [MIN_NOTICE_DAYS] days after the notice, as is (the 15th of the monthly invoices is not moved either).
     */
    fun postponementDateOf(noticeDay: LocalDate): LocalDate {
        val earliest = noticeDay.plusDays(MIN_NOTICE_DAYS.toLong())
        val sameMonth = earliest.withDayOfMonth(DUE_DAY)
        return if (sameMonth.isBefore(earliest)) sameMonth.plusMonths(1) else sameMonth
    }

    /**
     * Last day for a transfer to settle an invoice debited on [collectionDate] before its debit is created at Qonto
     * (billing sprint F6, C7, e-mail 5 `{date_limite_virement}`): the business day before [debitCreationDayOf]. Until
     * then, the creation re-reads the Qonto invoice and creates nothing when it is paid; later, Qonto may already have
     * sent the debit to the bank (not documented).
     */
    fun transferDeadlineOf(collectionDate: LocalDate): LocalDate =
        BusinessDayCalendar.minusBusinessDays(debitCreationDayOf(collectionDate), 1)

    /**
     * The month the pass of the 1st bills at [now]: the month before the Paris month of `now − grace`. The grace
     * delays the pass of month M to 1 a.m. on the 1st by default, so that a payment of 23:59 re-read by the HelloAsso
     * reconciler within the hour is still billed in M. Before that hour, it gives M − 1, already billed.
     */
    fun monthToBill(now: Instant, grace: Duration): YearMonth = monthOf(now.minus(grace)).minusMonths(1)

    /** Europe/Paris month of [instant]. */
    fun monthOf(instant: Instant): YearMonth = YearMonth.from(instant.atZone(AccountingOperationService.ZONE))

    /** Europe/Paris day of [instant] (23:30 UTC on the 5th is already the 6th in Paris). */
    fun dayOf(instant: Instant): LocalDate = LocalDate.ofInstant(instant, AccountingOperationService.ZONE)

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
        rowsBySourceMonth(rows).mapValues { (_, monthRows) -> monthRows.map { it.getAmount() } }

    /**
     * [rows] grouped by source month (the Paris month of their `confirmedAt`, [monthOf]), oldest month first, each group
     * in the order of [rows]. The grouping of [bySourceMonth], also used to put the donations of an invoice under its
     * lines on the association's Billing screen (billing sprint F8): a line's donations are exactly those it billed.
     */
    fun <T : BillableDonationRow> rowsBySourceMonth(rows: Collection<T>): Map<YearMonth, List<T>> =
        rows.groupBy { monthOf(it.getConfirmedAt()) }.toSortedMap()
}
