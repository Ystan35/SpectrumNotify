package my.spectrum.notify

import org.junit.Assert.assertEquals
import org.junit.Test
import java.time.LocalDate
import java.time.ZonedDateTime

/** The clock app rings at the next hour and minute: a one-off event's alarm is only offered when that is the right moment. */
class ClockAlarmTest {
    private val now = ZonedDateTime.of(2026, 12, 8, 9, 0, 0, 0, zone())
    private fun ev(start: Int, repeat: String = Events.REPEAT_NONE, allDay: Boolean = false) =
        Events.Event(1, "x", "", LocalDate.of(2026, 12, 1), start, start + 60, repeat, emptyList(), allDay)
    private val today = now.toLocalDate()

    @Test fun eventLaterTodayGetsEveryLead() = assertEquals(listOf(0, 10, 30, 60), ClockAlarm.usableLeads(ev(14 * 60), today, now))
    @Test fun leadsThatAreAlreadyPastAreLeftOut() = assertEquals(listOf(0), ClockAlarm.usableLeads(ev(9 * 60 + 5), today, now))
    @Test fun eventThatHasStartedGetsNone() = assertEquals(emptyList<Int>(), ClockAlarm.usableLeads(ev(8 * 60), today, now))
    @Test fun eventMoreThanADayAwayGetsNone() = assertEquals(emptyList<Int>(), ClockAlarm.usableLeads(ev(10 * 60), today.plusDays(1), now))
    // 09:20 tomorrow is more than 24 hours away; 30 and 60 minutes before it are not
    @Test fun onlyRingsWithinTheNextDay() = assertEquals(listOf(30, 60), ClockAlarm.usableLeads(ev(9 * 60 + 20), today.plusDays(1), now))
    @Test fun weeklyEventsRepeatSoAnyLeadWorks() = assertEquals(ClockAlarm.LEADS, ClockAlarm.usableLeads(ev(8 * 60, Events.REPEAT_WEEKLY), today, now))
    @Test fun allDayCountsFromNine() {
        assertEquals(listOf(0, 10), ClockAlarm.usableLeads(ev(0, allDay = true), today, now.withHour(8).withMinute(45)))
        assertEquals(emptyList<Int>(), ClockAlarm.usableLeads(ev(0, allDay = true), today, now.withHour(9).withMinute(30)))
    }
}
