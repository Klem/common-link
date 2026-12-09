package org.commonlink.service

import org.commonlink.repository.BillableDonationRow
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import java.math.BigDecimal
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.YearMonth
import java.util.UUID

/**
 * Covers [BillingPeriod]: the Paris month of a donation at the month edges and across daylight saving changes, the
 * month the pass of the 1st bills with its grace hour, the month bounds handed to the queries, and the grouping of the
 * donations by source month (F3 bis), tested here on plain rows only (H2 may shift an `Instant` read by a projection).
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
}
