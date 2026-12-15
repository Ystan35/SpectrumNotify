package my.spectrum.notify

import org.junit.Assert.assertEquals
import org.junit.Test
import java.time.LocalDate
import java.time.LocalDateTime

/** Repeating events and the time a new event is offered (B2, B7). */
class EventsRulesTest {
    private val thu = LocalDate.of(2026, 12, 10)

    private fun weekly(first: LocalDate, endDate: LocalDate? = null) =
        Events.Event(1, "Badminton", "", first, 18 * 60, 20 * 60, Events.REPEAT_WEEKLY, emptyList(), endDate = endDate)

    // B2: yesterday's session of a weekly event is over; the next one is a week after it
    @Test fun weeklyEventThatStartedYesterdayIsNotListedAgain() {
        val got = weekly(thu.minusDays(1)).upcoming(thu, 60).map { it.first }
        assertEquals(thu.plusDays(6), got.first())
    }

    @Test fun weeklySessionsFromWeeksAgoAreNotListed() =
        assertEquals(thu.plusDays(5), weekly(thu.minusDays(23)).upcoming(thu, 7).map { it.first }.single())

    @Test fun weeklyEventOnTodayIsListed() = assertEquals(thu, weekly(thu).upcoming(thu, 7).first().first)

    // a two-day weekly event that began yesterday is still running today, so it stays
    @Test fun twoDayOccurrenceStillRunningIsListed() =
        assertEquals(thu.minusDays(1), weekly(thu.minusDays(1), thu).upcoming(thu, 7).first().first)

    // B7: the next whole hour, never one already over
    @Test fun newEventStartsAtTheNextWholeHour() =
        assertEquals(thu to 16 * 60, EventsUi.defaultSlot(LocalDateTime.of(2026, 12, 10, 15, 41)))

    @Test fun newEventEarlyInTheMorning() =
        assertEquals(thu to 8 * 60, EventsUi.defaultSlot(LocalDateTime.of(2026, 12, 10, 7, 0)))

    @Test fun newEventLateAtNightIsTomorrowMorning() =
        assertEquals(thu.plusDays(1) to 10 * 60, EventsUi.defaultSlot(LocalDateTime.of(2026, 12, 10, 23, 5)))

    @Test fun newEventAt22IsAt23() =
        assertEquals(thu to 23 * 60, EventsUi.defaultSlot(LocalDateTime.of(2026, 12, 10, 22, 30)))

    @Test fun newEventOnAPickedDayIsAt10() =
        assertEquals(thu.plusDays(3) to 10 * 60, EventsUi.defaultSlot(LocalDateTime.of(2026, 12, 10, 15, 41), thu.plusDays(3)))
}

/** An event already over when it is saved is caught (it would never show or remind). */
class EventPastTest {
    private val now = java.time.LocalDateTime.of(2026, 12, 15, 22, 47)
    private val today = now.toLocalDate()

    @org.junit.Test fun overOrNot() {
        // last week: over
        org.junit.Assert.assertTrue(EventsUi.isOver(today.minusDays(5), today.minusDays(5), 600, now))
        // today, ended at 10:00: over; ends at 23:59: not yet
        org.junit.Assert.assertTrue(EventsUi.isOver(today, today, 600, now))
        org.junit.Assert.assertFalse(EventsUi.isOver(today, today, 23 * 60 + 59, now))
        // all day today (ends at midnight): not over; an all-day run that ended yesterday: over
        org.junit.Assert.assertFalse(EventsUi.isOver(today, today, 24 * 60, now))
        org.junit.Assert.assertTrue(EventsUi.isOver(today.minusDays(3), today.minusDays(1), 24 * 60, now))
        // tomorrow: not over
        org.junit.Assert.assertFalse(EventsUi.isOver(today.plusDays(1), today.plusDays(1), 600, now))
    }
}
