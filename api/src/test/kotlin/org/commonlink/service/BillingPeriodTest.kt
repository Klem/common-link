package org.commonlink.service

import org.commonlink.repository.BillableDonationRow
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.math.BigDecimal
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.YearMonth
import java.util.UUID

/**
 * Covers [BillingPeriod]: the Paris month of a donation at the month edges and across daylight saving changes, the
 * month the pass of the 1st bills with its grace hour, the month bounds handed to the queries, the grouping of the
 * donations by source month (F3 bis), tested here on plain rows only (H2 may shift an `Instant` read by a projection),
 * and the invoice dates of F4 (due date, date announced by the e-mail, Paris day).
 */
class BillingPeriodTest {

    private val grace = Duration.ofHours(1)

    @Test
    fun `a donation at 0h30 on 1 January in Paris belongs to January, not to December (UTC)`() {
        assertEquals(YearMonth.of(2027, 1), BillingPeriod.monthOf(Instant.parse("2026-12-31T23:30:00Z")))
    }

    @Test
    fun `31 March 23h59 summer time is March, midnight is April`() {
        assertEquals(YearMonth.of(2027, 3), BillingPeriod.monthOf(Instant.parse("2027-03-31T21:59:59Z")))
        assertEquals(YearMonth.of(2027, 4), BillingPeriod.monthOf(Instant.parse("2027-03-31T22:00:00Z")))
    }

    @Test
    fun `daylight saving changes inside the month - 28 March and 31 October 2027`() {
        // 28 March 2027: 02:00 becomes 03:00, the month bounds stay at Paris midnight.
        assertEquals(Instant.parse("2027-02-28T23:00:00Z"), BillingPeriod.startOf(YearMonth.of(2027, 3)))
        assertEquals(Instant.parse("2027-03-31T22:00:00Z"), BillingPeriod.endOf(YearMonth.of(2027, 3)))
        assertEquals(YearMonth.of(2027, 3), BillingPeriod.monthOf(Instant.parse("2027-03-28T01:30:00Z")))
        // 31 October 2027: 03:00 becomes 02:00, back to UTC+1 for the last hours of October.
        assertEquals(YearMonth.of(2027, 10), BillingPeriod.monthOf(Instant.parse("2027-10-31T22:59:59Z")))
        assertEquals(YearMonth.of(2027, 11), BillingPeriod.monthOf(Instant.parse("2027-10-31T23:00:00Z")))
        assertEquals(Instant.parse("2027-09-30T22:00:00Z"), BillingPeriod.startOf(YearMonth.of(2027, 10)))
        assertEquals(Instant.parse("2027-10-31T23:00:00Z"), BillingPeriod.endOf(YearMonth.of(2027, 10)))
    }

    @Test
    fun `grace - at 0h59 on the 1st nothing new is billed, at 1h00 the previous month is`() {
        // 1 February 2027, 00:59 Paris: still the month before last, already billed.
        assertEquals(YearMonth.of(2026, 12), BillingPeriod.monthToBill(Instant.parse("2027-01-31T23:59:00Z"), grace))
        // 1 February 2027, 01:00 Paris: January is billed.
        assertEquals(YearMonth.of(2027, 1), BillingPeriod.monthToBill(Instant.parse("2027-02-01T00:00:00Z"), grace))
    }

    @Test
    fun `a start on the 2nd still bills the previous month - catch-up`() {
        assertEquals(YearMonth.of(2027, 1), BillingPeriod.monthToBill(Instant.parse("2027-02-02T08:00:00Z"), grace))
    }

    @Test
    fun `the floor of month M is the start of M - 1 in Paris`() {
        assertEquals(Instant.parse("2026-11-30T23:00:00Z"), BillingPeriod.floorOf(YearMonth.of(2027, 1)))
        assertEquals(Instant.parse("2027-02-28T23:00:00Z"), BillingPeriod.floorOf(YearMonth.of(2027, 4)))
    }

    private fun row(amount: String, confirmedAt: String) = object : BillableDonationRow {
        private val id = UUID.randomUUID()
        override fun getId() = id
        override fun getAmount() = BigDecimal(amount)
        override fun getConfirmedAt(): Instant = Instant.parse(confirmedAt)
    }

    @Test
    fun `bySourceMonth - Paris month of confirmedAt at the month edges, oldest month first`() {
        val grouped = BillingPeriod.bySourceMonth(
            listOf(
                row("4.00", "2026-12-31T23:00:00Z"), // 1 January 2027, 00:00 Paris
                row("1.00", "2026-12-31T22:59:59Z"), // 31 December 2026, 23:59:59 Paris
                row("2.00", "2026-11-30T23:00:00Z"), // 1 December 2026, 00:00 Paris
                row("3.00", "2026-11-30T22:59:59Z"), // 30 November 2026, 23:59:59 Paris
            ),
        )

        assertEquals(listOf(YearMonth.of(2026, 11), YearMonth.of(2026, 12), YearMonth.of(2027, 1)), grouped.keys.toList())
        assertEquals(listOf(BigDecimal("3.00")), grouped[YearMonth.of(2026, 11)])
        assertEquals(listOf(BigDecimal("1.00"), BigDecimal("2.00")), grouped[YearMonth.of(2026, 12)])
        assertEquals(listOf(BigDecimal("4.00")), grouped[YearMonth.of(2027, 1)])
    }

    @Test
    fun `bySourceMonth - summer time, 31 March 23h59 is March, midnight is April`() {
        val grouped = BillingPeriod.bySourceMonth(
            listOf(row("1.00", "2027-03-31T21:59:59Z"), row("2.00", "2027-03-31T22:00:00Z")),
        )

        assertEquals(mapOf(YearMonth.of(2027, 3) to listOf(BigDecimal("1.00")), YearMonth.of(2027, 4) to listOf(BigDecimal("2.00"))), grouped)
    }

    /** Billing sprint F4, C7: the 15th of the month while that leaves 10 days, otherwise the 15th of the next month. */
    @Test
    fun `due date - the 15th from an issue on the 1st or the 5th, the 15th of the next month from the 6th`() {
        assertEquals(LocalDate.of(2027, 1, 15), BillingPeriod.dueDateOf(LocalDate.of(2027, 1, 1)))
        assertEquals(LocalDate.of(2027, 1, 15), BillingPeriod.dueDateOf(LocalDate.of(2027, 1, 5)))
        assertEquals(LocalDate.of(2027, 2, 15), BillingPeriod.dueDateOf(LocalDate.of(2027, 1, 6)))
        assertEquals(LocalDate.of(2027, 2, 15), BillingPeriod.dueDateOf(LocalDate.of(2027, 1, 31)))
        assertEquals(LocalDate.of(2028, 1, 15), BillingPeriod.dueDateOf(LocalDate.of(2027, 12, 20)))
        assertEquals(15, BillingPeriod.DUE_DAY)
        assertEquals(10, BillingPeriod.MIN_NOTICE_DAYS)
    }

    @Test
    fun `announced date - the due date while the e-mail leaves 10 days before it, otherwise the next 15th that leaves 10 days`() {
        val january15 = LocalDate.of(2027, 1, 15)
        assertEquals(january15, BillingPeriod.announcedSettlementDateOf(january15, LocalDate.of(2027, 1, 1)))
        assertEquals(january15, BillingPeriod.announcedSettlementDateOf(january15, LocalDate.of(2027, 1, 5)), "exactly 10 days")
        assertEquals(LocalDate.of(2027, 2, 15), BillingPeriod.announcedSettlementDateOf(january15, LocalDate.of(2027, 1, 6)))
        assertEquals(LocalDate.of(2027, 2, 15), BillingPeriod.announcedSettlementDateOf(january15, LocalDate.of(2027, 1, 15)))
        assertEquals(LocalDate.of(2027, 2, 15), BillingPeriod.announcedSettlementDateOf(january15, LocalDate.of(2027, 2, 5)))
        assertEquals(LocalDate.of(2027, 3, 15), BillingPeriod.announcedSettlementDateOf(january15, LocalDate.of(2027, 2, 6)), "past due date")
        val february15 = LocalDate.of(2027, 2, 15)
        assertEquals(february15, BillingPeriod.announcedSettlementDateOf(february15, LocalDate.of(2027, 1, 6)), "late issue, e-mail at once")
        assertEquals(LocalDate.of(2028, 1, 15), BillingPeriod.announcedSettlementDateOf(LocalDate.of(2027, 12, 15), LocalDate.of(2027, 12, 20)))

        // Over two years of sending days: never before the due date, never less than 10 days of notice, always a 15th.
        var day = LocalDate.of(2027, 1, 1)
        while (day.isBefore(LocalDate.of(2029, 1, 1))) {
            val announced = BillingPeriod.announcedSettlementDateOf(january15, day)
            assertFalse(announced.isBefore(january15), "$day")
            assertFalse(announced.isBefore(day.plusDays(10)), "$day")
            assertEquals(15, announced.dayOfMonth, "$day")
            day = day.plusDays(1)
        }
    }

    @Test
    fun `Paris day of an instant - 23-30 UTC on the 5th of January is the 6th, 21-30 UTC on the 5th of July is the 5th`() {
        assertEquals(LocalDate.of(2027, 1, 6), BillingPeriod.dayOf(Instant.parse("2027-01-05T23:30:00Z")))
        assertEquals(LocalDate.of(2027, 1, 5), BillingPeriod.dayOf(Instant.parse("2027-01-05T22:59:00Z")))
        assertEquals(LocalDate.of(2027, 7, 5), BillingPeriod.dayOf(Instant.parse("2027-07-05T21:30:00Z")))
        assertEquals(LocalDate.of(2027, 7, 6), BillingPeriod.dayOf(Instant.parse("2027-07-05T22:30:00Z")))
    }

    @Test
    fun `debit creation window - 4th to 3rd business day before, reminder 5 days before (F5, C74, C86)`() {
        // Friday 15/01/2027: creation from Monday 11/01 to Tuesday 12/01, reminder on Sunday 10/01.
        assertEquals(LocalDate.of(2027, 1, 11), BillingPeriod.debitCreationDayOf(LocalDate.of(2027, 1, 15)))
        assertEquals(LocalDate.of(2027, 1, 12), BillingPeriod.lastDebitCreationDayOf(LocalDate.of(2027, 1, 15)))
        assertEquals(LocalDate.of(2027, 1, 10), BillingPeriod.reminderDayOf(LocalDate.of(2027, 1, 15)))
        // Monday 15/02/2027: Tuesday 09/02 and Wednesday 10/02.
        assertEquals(LocalDate.of(2027, 2, 9), BillingPeriod.debitCreationDayOf(LocalDate.of(2027, 2, 15)))
        assertEquals(LocalDate.of(2027, 2, 10), BillingPeriod.lastDebitCreationDayOf(LocalDate.of(2027, 2, 15)))
        // Saturday 15/05/2027, sent as is (C75): Tuesday 11/05 and Wednesday 12/05.
        assertEquals(LocalDate.of(2027, 5, 11), BillingPeriod.debitCreationDayOf(LocalDate.of(2027, 5, 15)))
        assertEquals(LocalDate.of(2027, 5, 12), BillingPeriod.lastDebitCreationDayOf(LocalDate.of(2027, 5, 15)))
    }

    @Test
    fun `new presentation - first TARGET2 business day 10 days after the notice (F6, C4)`() {
        // Monday 11/01/2027 -> Thursday 21/01.
        assertEquals(LocalDate.of(2027, 1, 21), BillingPeriod.representationDateOf(LocalDate.of(2027, 1, 11)))
        // Wednesday 13/01/2027 -> Saturday 23/01 -> Monday 25/01.
        assertEquals(LocalDate.of(2027, 1, 25), BillingPeriod.representationDateOf(LocalDate.of(2027, 1, 13)))
        // Tuesday 22/12/2026 -> Friday 01/01/2027, TARGET2 closed, then the weekend -> Monday 04/01.
        assertEquals(LocalDate.of(2027, 1, 4), BillingPeriod.representationDateOf(LocalDate.of(2026, 12, 22)))
    }

    @Test
    fun `postponement - first 15th 10 days after the notice, kept as is (F6, decision 7, C4)`() {
        assertEquals(LocalDate.of(2027, 1, 15), BillingPeriod.postponementDateOf(LocalDate.of(2027, 1, 5)))
        assertEquals(LocalDate.of(2027, 2, 15), BillingPeriod.postponementDateOf(LocalDate.of(2027, 1, 6)))
        assertEquals(LocalDate.of(2027, 2, 15), BillingPeriod.postponementDateOf(LocalDate.of(2027, 1, 11)))
        assertEquals(LocalDate.of(2027, 1, 15), BillingPeriod.postponementDateOf(LocalDate.of(2026, 12, 20)))
        // Saturday 15/05/2027 stays the 15th, as the monthly invoices.
        assertEquals(LocalDate.of(2027, 5, 15), BillingPeriod.postponementDateOf(LocalDate.of(2027, 4, 20)))
    }

    @Test
    fun `every notice date - reminder after the notice, creation window still open, transfer deadline not past (F6, C10)`() {
        // Plan G: no reminder to send again and no guard needed - checked on every notice day of 2027 and 2028.
        // Over the holidays the window may open on the notice day itself (22/12/2028 -> 02/01/2029): the debit is then
        // created by the same pass, after the notice.
        var day = LocalDate.of(2027, 1, 1)
        while (day.year < 2029) {
            listOf(BillingPeriod.representationDateOf(day), BillingPeriod.postponementDateOf(day)).forEach { date ->
                assertTrue(BillingPeriod.reminderDayOf(date).isAfter(day), "reminder of $date announced on $day")
                assertFalse(BillingPeriod.lastDebitCreationDayOf(date).isBefore(day), "creation window of $date announced on $day")
            }
            // The transfer deadline is given by e-mail 5 only (postponement).
            val postponed = BillingPeriod.postponementDateOf(day)
            assertFalse(BillingPeriod.transferDeadlineOf(postponed).isBefore(day), "transfer deadline of $postponed announced on $day")
            day = day.plusDays(1)
        }
    }

    @Test
    fun `transfer deadline - business day before the debit creation day (F6, C7)`() {
        assertEquals(LocalDate.of(2027, 1, 8), BillingPeriod.transferDeadlineOf(LocalDate.of(2027, 1, 15)))
        assertEquals(LocalDate.of(2027, 2, 8), BillingPeriod.transferDeadlineOf(LocalDate.of(2027, 2, 15)))
        assertEquals(LocalDate.of(2027, 5, 10), BillingPeriod.transferDeadlineOf(LocalDate.of(2027, 5, 15)))
    }
}
