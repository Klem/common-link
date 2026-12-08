package org.commonlink.service

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import java.time.Duration
import java.time.Instant
import java.time.YearMonth

/**
 * Covers [BillingPeriod]: the Paris month of a donation at the month edges and across daylight saving changes, the
 * month the pass of the 1st bills with its grace hour, and the month bounds handed to the queries.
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
}
