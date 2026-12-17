package org.commonlink.service

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.time.LocalDate

/** [BillingContestDeadlines] (article 36): the eleven French public holidays, the 10 « jours ouvrables » and the 2 months. */
class BillingContestDeadlinesTest {

    private fun d(iso: String): LocalDate = LocalDate.parse(iso)

    @Test
    fun `the eleven French public holidays of 2027, and no other day`() {
        val holidays = generateSequence(d("2027-01-01")) { it.plusDays(1) }.takeWhile { it.year == 2027 }
            .filter { BillingContestDeadlines.isPublicHoliday(it) }.map { it.toString() }.toList()

        assertEquals(
            listOf(
                "2027-01-01", "2027-03-29", "2027-05-01", "2027-05-06", "2027-05-08", "2027-05-17", "2027-07-14", "2027-08-15",
                "2027-11-01", "2027-11-11", "2027-12-25",
            ),
            holidays,
        )
    }

    @Test
    fun `Saturday is a working day, Sunday and a public holiday are not`() {
        assertTrue(BillingContestDeadlines.isWorkingDay(d("2027-01-16")))
        assertFalse(BillingContestDeadlines.isWorkingDay(d("2027-01-17")))
        assertFalse(BillingContestDeadlines.isWorkingDay(d("2027-05-06")))
    }

    @Test
    fun `acknowledgement - 10 working days, Saturdays counted, the day of sending not counted`() {
        // Monday 11/01: 12 to 16 (5 days, Saturday included), then 18 to 22.
        assertEquals(d("2027-01-22"), BillingContestDeadlines.acknowledgeBy(d("2027-01-11")))
        // Tuesday 12/01: ends on a Saturday.
        assertEquals(d("2027-01-23"), BillingContestDeadlines.acknowledgeBy(d("2027-01-12")))
        // Sent on a Sunday: the Monday is the first day.
        assertEquals(d("2027-01-21"), BillingContestDeadlines.acknowledgeBy(d("2027-01-10")))
    }

    @Test
    fun `acknowledgement - a public holiday on the way is skipped`() {
        // Thursday 17/12/2026: 18, 19, 21 to 24 (6 days), not Friday 25, then 26, 28, 29, 30.
        assertEquals(d("2026-12-30"), BillingContestDeadlines.acknowledgeBy(d("2026-12-17")))
        // Wednesday 24/03/2027: Good Friday 26/03 counts, Easter Monday 29/03 does not.
        assertEquals(d("2027-04-06"), BillingContestDeadlines.acknowledgeBy(d("2027-03-24")))
    }

    @Test
    fun `answer - 2 months later, the last day of the month when it is shorter`() {
        assertEquals(d("2027-02-17"), BillingContestDeadlines.answerBy(d("2026-12-17")))
        assertEquals(d("2027-02-28"), BillingContestDeadlines.answerBy(d("2026-12-31")))
        assertEquals(d("2028-02-29"), BillingContestDeadlines.answerBy(d("2027-12-31")))
    }
}
