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

/** Weekly events with a last week, and classes at the same time. */
class EventUntilAndClashTest {
    private val mon = java.time.LocalDate.of(2026, 10, 5)

    @org.junit.Test fun weeklyStopsAfterUntil() {
        val e = Events.Event(1, "Study group", "", mon, 600, 660, Events.REPEAT_WEEKLY, emptyList(), until = mon.plusWeeks(2))
        org.junit.Assert.assertTrue(e.occursOn(mon.plusWeeks(2)))
        org.junit.Assert.assertFalse(e.occursOn(mon.plusWeeks(3)))
        org.junit.Assert.assertEquals(3, e.upcoming(mon, 60).size)
        org.junit.Assert.assertEquals("FREQ=WEEKLY;UNTIL=20261019T235959Z", CalendarSync.rrule(e))
        // no end: every week
        val open = e.copy(until = null)
        org.junit.Assert.assertTrue(open.occursOn(mon.plusWeeks(10)))
        org.junit.Assert.assertEquals("FREQ=WEEKLY", CalendarSync.rrule(open))
    }

    @org.junit.Test fun clashes() {
        fun slot(c: String, day: Int, s: Int, e: Int, grp: String = "") = Slot("k$c$day$s", c, "", day, s, e, SlotKind.LECTURE, grp.isNotEmpty(), grp = grp)
        val all = listOf(slot("WIA2001", 2, 600, 720), slot("WIX1002", 2, 720, 840, "g1"), slot("GIG1003", 3, 600, 720))
        // Tue 11:00-12:30 hits both Tuesday classes; touching ends do not clash
        org.junit.Assert.assertEquals(listOf("WIA2001", "WIX1002"), Timetable.clashes(all, setOf(2), 660, 750).map { it.course })
        org.junit.Assert.assertTrue(Timetable.clashes(all, setOf(2), 840, 900).isEmpty())
        // editing WIX1002 itself does not clash with itself
        org.junit.Assert.assertEquals(listOf("WIA2001"), Timetable.clashes(all, setOf(2), 660, 750, "g1").map { it.course })
        org.junit.Assert.assertEquals("WIA2001 lecture, Tue 10:00–12:00", Timetable.clashText(all[0]))
    }
}

/** The events lists leave out an occurrence once it has ended, never one still running (0.46.1). */
class EventEndedTest {
    private val day = LocalDate.of(2026, 12, 17)
    private fun at(h: Int, m: Int = 0) = LocalDateTime.of(day, java.time.LocalTime.of(h, m))
    private fun timed(start: Int, end: Int, date: LocalDate = day, repeat: String = Events.REPEAT_NONE) =
        Events.Event(1, "Meeting", "", date, start, end, repeat, emptyList())
    private fun allDay(first: LocalDate, last: LocalDate? = null) =
        Events.Event(2, "Fair", "", first, 0, 0, Events.REPEAT_NONE, emptyList(), allDay = true, endDate = last)

    @Test fun timedEventGoesAtItsEndNotItsStart() {
        val e = timed(10 * 60, 12 * 60)
        org.junit.Assert.assertFalse(EventsUi.hasEnded(e, day, at(9)))      // to come
        org.junit.Assert.assertFalse(EventsUi.hasEnded(e, day, at(11)))     // started, still running
        org.junit.Assert.assertFalse(EventsUi.hasEnded(e, day, at(11, 59)))
        org.junit.Assert.assertTrue(EventsUi.hasEnded(e, day, at(12)))      // ended
        org.junit.Assert.assertTrue(EventsUi.hasEnded(e, day, at(18)))
    }

    @Test fun allDayEventStaysTheWholeDay() {
        org.junit.Assert.assertFalse(EventsUi.hasEnded(allDay(day), day, at(23, 59)))
        org.junit.Assert.assertTrue(EventsUi.hasEnded(allDay(day.minusDays(1)), day.minusDays(1), at(0, 1)))
    }

    @Test fun severalDaysEventStaysUntilItsLastDayIsOver() {
        val e = allDay(day.minusDays(2), day.plusDays(1))
        org.junit.Assert.assertFalse(EventsUi.hasEnded(e, e.date, at(23)))
        org.junit.Assert.assertTrue(EventsUi.hasEnded(e, e.date, LocalDateTime.of(day.plusDays(2), java.time.LocalTime.of(0, 1))))
    }

    @Test fun weeklyEventsEndPerOccurrence() {
        val e = timed(18 * 60, 20 * 60, day.minusWeeks(3), Events.REPEAT_WEEKLY)
        org.junit.Assert.assertTrue(EventsUi.hasEnded(e, day, at(20, 30)))              // tonight's session is over
        org.junit.Assert.assertFalse(EventsUi.hasEnded(e, day.plusWeeks(1), at(20, 30))) // next week's is not
    }

    @Test fun anEndBeforeTheStartKeepsItUntilMidnight() {
        // an old or odd event whose end is not after its start: never dropped while the day lasts
        org.junit.Assert.assertFalse(EventsUi.hasEnded(timed(22 * 60, 1 * 60), day, at(23, 30)))
    }

    @Test fun aMomentEventGoesOnceItsTimeIsReached() {
        org.junit.Assert.assertFalse(EventsUi.hasEnded(timed(14 * 60, 14 * 60), day, at(13, 59)))
        org.junit.Assert.assertTrue(EventsUi.hasEnded(timed(14 * 60, 14 * 60), day, at(14)))
    }

    @Test fun tomorrowIsNeverEnded() =
        org.junit.Assert.assertFalse(EventsUi.hasEnded(timed(8 * 60, 9 * 60, day.plusDays(1)), day.plusDays(1), at(23)))
}
