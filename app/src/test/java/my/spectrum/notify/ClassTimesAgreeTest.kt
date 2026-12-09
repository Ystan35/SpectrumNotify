package my.spectrum.notify

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Every screen, answer and alert must show a class the same way. The bug that kept coming back (tickets SN-E3KP4,
 * SN-H4XVU, SN-HCTRV, SN-4GXEY, SN-FWFY6, SN-XMK44, SN-JEATK; CHANGELOG 0.29 and 0.31): one screen read the class one
 * way, another a second way. Compared here on the app's own code:
 *  - time: the Timetable, Home and the widget, Oli and the AI tools, the alarms, and the alerts actually sent;
 *  - where: the Timetable's venue and Home's (room, Online, In person), and the online switch.
 * A new way of reading a class that skips the shared rules makes these fail.
 */
class ClassTimesAgreeTest : AppFixture() {

    private fun timetable() = Timetable.on(Timetable.all(ctx, AcademicCalendar.labelFor(ctx, day)), day)
        .map { "${it.course} ${hm(it.start)}-${hm(it.end)}" }.sorted()

    private fun items() = Checker.classItems(ctx, State(ctx), Prefs(ctx)).filter { localDt(it.start).toLocalDate() == day }

    /** Home's cards, the widget (the first of these) and the morning summary all read this list. */
    private fun home() = items().map { "${it.code.ifEmpty { it.course }} ${hm(it.start)}-${hm(it.end)}" }.sorted()

    private fun alarms() = Checker.activeCalendar(ctx, State(ctx), Prefs(ctx)).filter { Checker.isAttEvent(it) }
        .map { e -> Alerts.classTimes(ctx, e).let { (s, t) -> "${Timetable.courseCode(e.optJSONObject("course"))} ${hm(s)}-${hm(t)}" } }.sorted()

    /** What Oli and the AI answer (both run these). */
    private fun oli(tool: String, args: String = "{}") = AiTools.find(tool)!!.handler(ctx, JSONObject(args)).text

    private fun assertAgree(vararg classes: String) {
        val want = classes.toList().sorted()
        assertEquals("Timetable", want, timetable())
        assertEquals("Home, widget, daily messages", want, home())
        for (a in alarms()) assertTrue("alarm $a is not a class on the timetable $want", a in want)
        val onDay = oli("classes_on", """{"from":"$day","to":"$day"}""")
        for (c in want) {
            val (start, end) = c.substringAfter(' ').split('-')
            assertTrue("Oli's classes for the day do not say $c:\n$onDay", "$start–$end" in onDay)
        }
    }

    // ---- time

    @Test fun umClassGivesTheTimeOfALongerSpectrumSession() {
        // SN-E3KP4: tutorial 12:00–13:00 on the UM list, Spectrum's attendance session 10:00–14:00
        umClass("WIX1003", SlotKind.TUTORIAL, 12 * 60, 13 * 60)
        session("WIX1003", 10 * 60, 240)
        assertAgree("WIX1003 12:00-13:00")
        assertTrue(oli("next_class", """{"course":"WIX1003"}""").contains("12:00–13:00"))
        // the same class at the same time is not "your entry is hidden"
        assertEquals("", items().first().hiddenOwn)
    }

    @Test fun alertsSentUseTheTimetableTime() {
        umClass("WIX1003", SlotKind.TUTORIAL, 12 * 60, 13 * 60)
        session("WIX1003", 10 * 60, 240)
        // nothing at Spectrum's 10:00
        assertFalse(text(sendAt(at(9, 55))).contains("Upcoming class"))
        // the 10-minute notice and the morning summary at 11:55 both say 12:00
        val before = text(sendAt(at(11, 55)))
        assertTrue(before, before.contains("Upcoming class in ~5 min") && before.contains("12:00"))
        assertFalse(before, before.contains("10:00") || before.contains("14:00"))
        // the attendance alert at the class's start, open until its end
        val start = text(sendAt(at(12, 1)))
        assertTrue(start, start.contains("Started 12:00") && start.contains("until 13:00"))
    }

    @Test fun aTimeChangedInEditClassReachesEveryScreen() {
        umClass("WIX1003", SlotKind.TUTORIAL, 12 * 60, 13 * 60)
        session("WIX1003", 10 * 60, 240)
        assertAgree("WIX1003 12:00-13:00")
        umClass("WIX1003", SlotKind.TUTORIAL, 12 * 60 + 30, 13 * 60 + 30)   // Edit class saves the same entry again
        assertAgree("WIX1003 12:30-13:30")
    }

    @Test fun oneSessionOverALectureAndATutorialShowsBoth() {
        umClass("WIX1003", SlotKind.LECTURE, 10 * 60, 12 * 60)
        umClass("WIX1003", SlotKind.TUTORIAL, 12 * 60, 13 * 60)
        session("WIX1003", 10 * 60, 240)
        assertAgree("WIX1003 10:00-12:00", "WIX1003 12:00-13:00")
    }

    @Test fun aCourseNotFromTheUmListKeepsSpectrumsTime() {
        session("WIA2001", 10 * 60, 120)
        assertAgree("WIA2001 10:00-12:00")
    }

    @Test fun yourCorrectionOfASpectrumClassIsUsedEverywhere() {
        session("WIA2001", 10 * 60, 240)
        Timetable.setTimeOverride(ctx, "WIA2001|$wd|600|840", 10 * 60, 11 * 60)
        assertAgree("WIA2001 10:00-11:00")
    }

    @Test fun yourOwnEntryShowsTheSameEverywhere() {
        Timetable.saveManual(ctx, "own1", "WIG1001", "Study group", listOf(wd), 15 * 60, 16 * 60, SlotKind.CLASS, "")
        assertAgree("WIG1001 15:00-16:00")
    }

    @Test fun aSessionMatchingNoUmClassKeepsItsTimeOnHomeOnly() {
        // the one known difference, on purpose: it may be a replacement or extra class, so Home and the alerts keep it,
        // while the Timetable lists a UM-list course's weekly classes alone (ticket SN-H4XVU)
        umClass("WIX1003", SlotKind.TUTORIAL, 12 * 60, 13 * 60)
        session("WIX1003", 15 * 60, 60)
        assertEquals(listOf("WIX1003 12:00-13:00"), timetable())
        assertEquals(listOf("WIX1003 12:00-13:00", "WIX1003 15:00-16:00"), home())
        assertEquals(listOf("WIX1003 15:00-16:00"), alarms())
    }

    // ---- where, and online or in person

    /** The Timetable's venue for each class, then Home's (and the widget's) for the same class. */
    private fun venues(): Pair<List<String>, List<String>> {
        val slots = Timetable.on(Timetable.all(ctx, AcademicCalendar.labelFor(ctx, day)), day)
        val tt = slots.map { "${hm(it.start)} ${Timetable.venueOf(ctx, it, day)}" }
        val home = items().sortedBy { it.start }.map { "${hm(it.start)} ${Timetable.venueAt(ctx, it.code.ifEmpty { it.course }, it.start)}" }
        return Pair(tt, home)
    }

    private fun assertSameVenue(want: String) {
        val (tt, home) = venues()
        assertEquals("Timetable", listOf("12:00 $want"), tt)
        assertEquals("Home", tt, home)
    }

    @Test fun theRoomIsTheSameEverywhere() {
        umClass("WIX1003", SlotKind.TUTORIAL, 12 * 60, 13 * 60)
        session("WIX1003", 10 * 60, 240)
        assertSameVenue("MM4")
    }

    @Test fun aCourseSetOnlineIsOnlineEverywhere() {
        umClass("WIX1003", SlotKind.TUTORIAL, 12 * 60, 13 * 60)
        session("WIX1003", 10 * 60, 240)
        Timetable.setCourseMode(ctx, "WIX1003", "online")
        assertSameVenue("Online")
    }

    @Test fun oneClassMarkedOnlineThisWeekIsOnlineEverywhere() {
        // SN-CYR94 / SN-HCTRV: the switch is for one class on one date, and every screen must see it
        umClass("WIX1003", SlotKind.TUTORIAL, 12 * 60, 13 * 60)
        session("WIX1003", 10 * 60, 240)
        val slot = Timetable.on(Timetable.all(ctx, AcademicCalendar.labelFor(ctx, day)), day).single()
        Timetable.setClassMode(ctx, slot.key, day, "online")
        assertSameVenue("Online")
        val c = items().single()
        assertTrue("Home's online switch", Timetable.onlineAt(ctx, c.code, c.start))
    }

    @Test fun aSpectrumOnlyClassHasTheSameVenueEverywhere() {
        session("WIA2001", 12 * 60, 60)
        Timetable.setLocation(ctx, "WIA2001", "room:DK1")
        assertSameVenue(Timetable.venueOf(ctx, Timetable.on(Timetable.all(ctx, null), day).single(), day))
        assertEquals("DK1", venues().first.single().substringAfter(' '))
    }

    // ---- which UM class a session is

    private fun slot(start: Int, end: Int) = Slot("k$start", "WIX1003", "", 4, start, end, SlotKind.CLASS, true)

    @Test fun theLargestOverlapWinsThenTheNearestStart() {
        val lec = slot(600, 720); val tut = slot(720, 780)
        assertEquals(lec, Timetable.sameClass(listOf(tut, lec), 600, 840))
        assertEquals(tut, Timetable.sameClass(listOf(lec, tut), 700, 800))
        // 09:30–11:30 overlaps 09:00–10:00 and 11:00–12:00 by 30 minutes each: the one starting nearer 09:30
        val a = slot(540, 600); val b = slot(660, 720)
        assertEquals(a, Timetable.sameClass(listOf(b, a), 570, 690))
    }

    @Test fun noOverlapIsNoClass() {
        assertNull(Timetable.sameClass(listOf(slot(720, 780)), 600, 720))   // ends as it starts: not the same class
        assertNull(Timetable.sameClass(emptyList(), 600, 720))
    }
}
