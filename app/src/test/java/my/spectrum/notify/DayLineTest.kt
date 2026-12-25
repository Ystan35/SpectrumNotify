package my.spectrum.notify

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneId

/** The order of Home's day line. */
class DayLineTest {
    private val zone = ZoneId.of("Asia/Kuala_Lumpur")
    private val today = LocalDate.of(2027, 1, 14)
    private fun at(h: Int, m: Int = 0, day: Int = 0) = today.plusDays(day.toLong()).atTime(h, m).atZone(zone).toEpochSecond()

    private fun cls(name: String, from: Long, to: Long) = DayLine.Item(DayLine.Kind.CLASS, from, to, name)
    private fun event(name: String, from: Long, to: Long, allDay: Boolean = false) = DayLine.Item(DayLine.Kind.EVENT, from, to, name, allDay)

    private fun List<DayLine.Item<String>>.names() = map { it.ref }
    private fun plan(now: Long, vararg items: DayLine.Item<String>) = DayLine.arrange(items.toList(), now, zone)

    @Test fun overlappingItemsAllStayInStartOrderWithClassesFirst() {
        val p = plan(at(9), event("club", at(10), at(11)), cls("second", at(10, 30), at(12)), cls("first", at(10), at(12)))
        assertEquals("first", p.next!!.ref)
        assertEquals(emptyList<String>(), p.before.names())
        assertEquals(listOf("club", "second"), p.after.names())
    }

    @Test fun aRunningClassIsTheBigCardAndAnOverlappingOneFollows() {
        val p = plan(at(10, 15), cls("running", at(10), at(12)), cls("also", at(10), at(11)))
        assertEquals("also", p.next!!.ref)        // same start: the one that ends first
        assertEquals(listOf("running"), p.after.names())
    }

    @Test fun endedClassesStayAboveNowAndEndedEventsDrop() {
        val p = plan(at(13), cls("morning", at(8), at(10)), cls("justEnded", at(11), at(13)), event("breakfast", at(7), at(8)),
            cls("afternoon", at(14), at(16)))
        assertEquals(listOf("morning", "justEnded"), p.done.names())
        assertEquals("afternoon", p.next!!.ref)
        assertEquals(emptyList<String>(), p.before.names() + p.after.names())
    }

    @Test fun aRunningEventIsAheadOfTheNextClass() {
        val p = plan(at(13), event("study", at(12), at(15)), cls("lab", at(14), at(16)))
        assertEquals(listOf("study"), p.before.names())
        assertEquals("lab", p.next!!.ref)
    }

    @Test fun allDayEventsAreApartAndOnlyOnTheirDays() {
        val p = plan(at(9), event("fair", at(0), at(0, day = 1), allDay = true), event("trip", at(0, day = -1), at(0, day = 2), allDay = true),
            event("holiday", at(0, day = 1), at(0, day = 2), allDay = true), event("yesterday", at(0, day = -1), at(0), allDay = true))
        assertEquals(listOf("trip", "fair"), p.allDay.names())
        assertEquals(emptyList<String>(), p.before.names())
    }

    @Test fun itemsAroundMidnight() {
        val p = plan(at(22), event("late shift", at(23), at(1, day = 1)), event("tonight", at(23, 30), at(23, 59)),
            event("after midnight", at(0, 30, day = 1), at(1, day = 1)), cls("tomorrow early", at(0, 0, day = 1), at(2, day = 1)))
        assertEquals(listOf("late shift", "tonight"), p.before.names())
        assertEquals("tomorrow early", p.next!!.ref)
        assertEquals(today.plusDays(1), p.nextDay)
        // still running after midnight: it belongs to the new day
        val q = plan(at(0, 30, day = 1), event("late shift", at(23), at(1, day = 1)))
        assertEquals(listOf("late shift"), q.before.names())
    }

    @Test fun theSignatureIgnoresTheClockButNotAStartOrAnEnd() {
        val items = arrayOf(cls("first", at(10), at(11)), cls("second", at(10, 30), at(12)), event("club", at(17), at(18)))
        fun sig(now: Long) = DayLine.signature(plan(now, *items), now) { it }
        assertEquals(sig(at(9)), sig(at(9, 1)))
        assertEquals(sig(at(10, 1)), sig(at(10, 29)))
        assertNotEquals(sig(at(9, 59)), sig(at(10)))         // the first starts
        assertNotEquals(sig(at(10, 29)), sig(at(10, 30)))    // an overlapping one starts
        assertNotEquals(sig(at(10, 59)), sig(at(11)))        // the first ends
    }

    @Test fun endedStopsFoldAllButTheLastTwo() {
        assertEquals(0 to listOf(1, 2), DayLine.foldDone(listOf(1, 2), false))
        assertEquals(1 to listOf(2, 3), DayLine.foldDone(listOf(1, 2, 3), false))
        assertEquals(3 to listOf(4, 5), DayLine.foldDone(listOf(1, 2, 3, 4, 5), false))
        assertEquals(0 to listOf(1, 2, 3), DayLine.foldDone(listOf(1, 2, 3), true))
    }

    @Test fun anEmptyDay() {
        val p = plan(at(9))
        assertNull(p.next)
        assertNull(p.nextDay)
        assertEquals(0, p.allDay.size + p.done.size + p.before.size + p.after.size + p.later.size)
    }

    @Test fun noClassTodayTakesTheFirstLaterDayOnly() {
        val p = plan(at(9), cls("mon2", at(14, day = 2), at(15, day = 2)), cls("mon1", at(10, day = 2), at(11, day = 2)),
            cls("tue", at(9, day = 3), at(10, day = 3)), event("club", at(17), at(18)))
        assertEquals("mon1", p.next!!.ref)
        assertEquals(listOf("mon2"), p.later.names())
        assertEquals(today.plusDays(2), p.nextDay)
        assertEquals(listOf("club"), p.before.names())
    }

    @Test fun aVeryFullDayKeepsEveryItemInOrder() {
        val items = (0 until 14).map { cls("c%02d".format(it), at(8 + it), at(8 + it, 50)) } +
            (0 until 10).map { event("e%02d".format(it), at(9 + it, 10), at(9 + it, 20)) }
        val p = DayLine.arrange(items.shuffled(java.util.Random(1)), at(12, 55), zone)
        assertEquals((0..4).map { "c%02d".format(it) }, p.done.names())
        assertEquals("c05", p.next!!.ref)
        val ahead = p.before + p.after
        assertEquals(8 + 6, ahead.size)   // classes left, events not yet over
        assertEquals(ahead.map { it.start }.sorted(), ahead.map { it.start })
    }

    @Test fun weekRailHasGapsAndTheNowLine() {
        val spans = listOf(600 to 660, 840 to 960, 960 to 1020)
        assertEquals(listOf(DayLine.Row.Stop(0), DayLine.Row.Free(660, 840), DayLine.Row.Now, DayLine.Row.Stop(1), DayLine.Row.Stop(2)),
            DayLine.dayRows(spans, 792))
        // a running stop sits under the now line; after the last one the line is at the end; another day has none
        assertEquals(DayLine.Row.Now, DayLine.dayRows(spans, 610)[0])
        assertEquals(DayLine.Row.Now, DayLine.dayRows(spans, 1200).last())
        assertEquals(false, DayLine.Row.Now in DayLine.dayRows(spans, -1))
        // a long item covering a short one leaves no false gap
        assertEquals(3, DayLine.dayRows(listOf(540 to 720, 560 to 580, 730 to 790), -1).size)
    }

    @Test fun noNowLineWhileAClassIsOn() {
        val spans = listOf(600 to 660, 840 to 960)
        val classes = listOf(600 to 660)
        assertEquals(false, DayLine.Row.Now in DayLine.dayRows(spans, 610, classes))
        assertEquals(true, DayLine.Row.Now in DayLine.dayRows(spans, 660, classes))   // back when it ends
        assertEquals(true, DayLine.Row.Now in DayLine.dayRows(spans, 900, classes))   // an event is on, not a class
    }

    @Test fun aNarrowWeekBlockKeepsTheWholeCode() {
        assertEquals(true to 1f, DayLine.tagFit(100f, 70f, 30f))
        assertEquals(false to 1f, DayLine.tagFit(80f, 70f, 30f))    // the type goes first
        assertEquals(false to 0.5f, DayLine.tagFit(35f, 70f, 30f))  // then the code shrinks
    }

    @Test fun freeTimeReadsInWords() {
        assertEquals("45 min, 1 hour, 3 hours, 1 h 30 min", listOf(45, 60, 180, 90).joinToString { DayLine.length(it) })
    }

    @Test fun inboxHeadingsGoByDay() {
        assertEquals("Today", DayLine.dayHeading(today, today))
        assertEquals("Yesterday", DayLine.dayHeading(today.minusDays(1), today))
        assertEquals("Monday 11 Jan", DayLine.dayHeading(today.minusDays(3), today))
        assertEquals("31 Dec 2026", DayLine.dayHeading(LocalDate.of(2026, 12, 31), today))
    }

    @Test fun aNotificationGetsTheCourseItNames() {
        val codes = listOf("WIA2003", "WIA2010")
        assertEquals("WIA2010", DayLine.courseIn("Class in 10 min: wia2010 then WIA2003", codes))
        assertEquals("", DayLine.courseIn("WIA20100 posted", codes))
    }

    @Test fun weeklyTimesReadInWeekOrder() {
        assertEquals("Mon 10:00 · Wed 14:00", DayLine.weeklyTimes(listOf(3 to 840, 1 to 600, 1 to 600)))
        assertEquals("", DayLine.weeklyTimes(emptyList()))
    }
}
