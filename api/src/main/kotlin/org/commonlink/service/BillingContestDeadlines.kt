package org.commonlink.service

import java.time.DayOfWeek
import java.time.LocalDate
import java.time.Month

/**
 * The deadlines of a contestation (article 36 of the terms): the association's message is acknowledged within
 * [ACKNOWLEDGE_WORKING_DAYS] « jours ouvrables » and answered within [ANSWER_MONTHS] months, both from the day it was
 * sent. Shown to the curator, never enforced.
 *
 * « Jours ouvrables »: Monday to Saturday, the eleven French public holidays excluded. Not [BusinessDayCalendar], the
 * TARGET2 calendar of the bank transfers (Saturdays closed, six other holidays). The local holidays of Alsace-Moselle
 * and of the overseas departments are not taken into account.
 */
object BillingContestDeadlines {

    /** « Jours ouvrables » left to acknowledge the association's message. */
    const val ACKNOWLEDGE_WORKING_DAYS = 10

    /** Months left to answer the association's message. */
    const val ANSWER_MONTHS = 2L

    /** Last day to acknowledge the message sent on [messageSentOn]; the day of sending does not count. */
    fun acknowledgeBy(messageSentOn: LocalDate): LocalDate {
        var current = messageSentOn
        var remaining = ACKNOWLEDGE_WORKING_DAYS
        while (remaining > 0) {
            current = current.plusDays(1)
            if (isWorkingDay(current)) remaining--
        }
        return current
    }

    /**
     * Last day to answer the message sent on [messageSentOn]: the same day [ANSWER_MONTHS] months later, or the last day
     * of that month when it has no such day (31/12 → 28/02, 29/02 in a leap year).
     */
    fun answerBy(messageSentOn: LocalDate): LocalDate = messageSentOn.plusMonths(ANSWER_MONTHS)

    /** Whether [date] is a « jour ouvrable »: neither a Sunday nor a French public holiday. */
    fun isWorkingDay(date: LocalDate): Boolean = date.dayOfWeek != DayOfWeek.SUNDAY && !isPublicHoliday(date)

    /**
     * Whether [date] is one of the eleven French public holidays: 1 January, 1 and 8 May, 14 July, 15 August, 1 and 11
     * November, 25 December, and the three that follow Easter ([BusinessDayCalendar.easterSunday]): Easter Monday,
     * Ascension Thursday (Easter + 39 days) and Whit Monday (Easter + 50 days).
     */
    fun isPublicHoliday(date: LocalDate): Boolean {
        val fixed = when (date.month) {
            Month.JANUARY -> date.dayOfMonth == 1
            Month.MAY -> date.dayOfMonth == 1 || date.dayOfMonth == 8
            Month.JULY -> date.dayOfMonth == 14
            Month.AUGUST -> date.dayOfMonth == 15
            Month.NOVEMBER -> date.dayOfMonth == 1 || date.dayOfMonth == 11
            Month.DECEMBER -> date.dayOfMonth == 25
            else -> false
        }
        val easter = BusinessDayCalendar.easterSunday(date.year)
        return fixed || date == easter.plusDays(1) || date == easter.plusDays(39) || date == easter.plusDays(50)
    }
}
