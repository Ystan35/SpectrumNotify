package my.spectrum.notify

import android.app.Application
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.robolectric.Shadows.shadowOf

/** A class that is recorded or cancelled for one date: no room, no Join class, and its own notices. */
class AwayClassTest : AppFixture() {
    private val code = "WIA3000"   // not in the UM list
    private val noon get() = at(12, 0).toEpochSecond()

    /** Only the class's own notices: no morning, afternoon or umbrella message. */
    @Before fun noDailyMessages() {
        Prefs(ctx).summaryTime = ""
        Prefs(ctx).afternoonTime = ""
        Prefs(ctx).umbrellaAlert = false
    }

    private fun set(mode: String) = Timetable.setClassMode(ctx, Timetable.modeKeyAt(ctx, code, noon), day, mode)

    @Test fun recordedAndNoClassAreNeitherARoomNorOnline() {
        for ((mode, words) in listOf("recorded" to "Recorded", "none" to "No class")) {
            set(mode)
            assertEquals(words, Timetable.venueAt(ctx, code, noon))
            assertFalse(Timetable.isRoom(words))
            assertTrue(Timetable.away(words))
            assertFalse(Timetable.onlineAt(ctx, code, noon))
        }
        set("")
        assertFalse(Timetable.awayAt(ctx, code, noon))
    }

    @Test fun aClassOnTheTimetableSaysTheSameWords() {
        umClass(code, SlotKind.LECTURE, 12 * 60, 13 * 60)
        val slot = Timetable.manual(ctx).single()
        Timetable.setClassMode(ctx, slot.key, day, "recorded")
        assertEquals("Recorded", Timetable.venueOf(ctx, slot, day))
        Timetable.setClassMode(ctx, slot.key, day, "none")
        assertEquals("No class", Timetable.venueOf(ctx, slot, day))
    }

    @Test fun aCancelledClassSignsNothingByItselfAndIsNotTheNextOne() {
        session(code, 12 * 60, 60)
        Attendance.setOn(ctx, code, true)
        Attendance.setAuto(ctx, code, true)
        val ask = AttendanceMark.Ask(code, 1, 152, noon, noon + 3600, "https://moodle.example.edu/mod/attendance/view.php?id=1")
        val before = noon - 3600
        assertTrue(AttendanceMark.canPlanItself(ctx, ask, before))
        Attendance.setPlan(ctx, Attendance.Plan(code, noon, noon + 3600, Attendance.AUTO, 1, 152, ask.page), before)
        set("none")
        assertNull("the plan the course made itself is dropped", Attendance.plan(ctx, code, noon))
        assertFalse(AttendanceMark.canPlanItself(ctx, ask, before))
        assertTrue(Checker.overview(ctx).classes.isEmpty())
        assertEquals("the day line still has it", 1, Checker.classes(ctx).size)
    }

    @Test fun aCancelledClassDropsYourOwnTapTooAndNoPlanSignsIt() {
        session(code, 12 * 60, 60)
        Attendance.setOn(ctx, code, true)
        val tap = Attendance.Plan(code, noon, noon + 3600, Attendance.TAP, 1, 152, "https://moodle.example.edu/mod/attendance/view.php?id=1")
        Attendance.setPlan(ctx, tap, noon - 3600)
        set("none")
        assertNull(Attendance.plan(ctx, code, noon))
        // "I'm going" on a notice that is still up plans nothing
        ctx.getSharedPreferences("login_state", 0).edit().putBoolean("hasToken", true).commit()
        val ask = AttendanceMark.Ask(code, 1, 152, noon, noon + 3600, tap.page)
        assertEquals("This class is set to No class, so nothing will be signed.", AttendanceMark.attending(ctx, ask, noon - 600))
        assertNull(Attendance.plan(ctx, code, noon))
        // one that got in anyway is not used either
        Attendance.setPlan(ctx, tap, noon - 3600)
        sendAt(at(12, 1))
        val signed = shadowOf(ctx as Application).broadcastIntents.filter { it.component?.className == AttendanceReceiver::class.java.name }
        assertTrue(signed.toString(), signed.isEmpty())
        assertNull(Attendance.plan(ctx, code, noon))
    }

    @Test fun aRecordedClassGetsItsOwnNoticeAtTheSameTime() {
        session(code, 12 * 60, 60)
        set("recorded")
        val n = sendAt(at(11, 51))
        assertEquals(text(n), listOf("Recorded class today: $code"), n.map { it.title })
        assertFalse(text(n), "no link yet" in text(n))
    }

    @Test fun aCancelledClassGetsNoNoticeAtAll() {
        session(code, 12 * 60, 60)
        set("none")
        assertEquals(emptyList<String>(), sendAt(at(11, 51)).map { it.title })
        val atStart = sendAt(at(12, 1)).map { it.title }
        assertFalse(atStart.toString(), atStart.any { "attendance" in it.lowercase() || "Mark me present" in it })
    }

    @Test fun recordedKeepsTheClassStartNotice() {
        session(code, 12 * 60, 60)
        set("recorded")
        val n = sendAt(at(12, 1)).map { it.title }
        assertTrue(n.toString(), n.any { "attendance" in it.lowercase() || "Mark me present" in it })
    }

    @Test fun aCancelledClassIsNeverTheBigCard() {
        val zone = zone()
        val a = DayLine.Item(DayLine.Kind.CLASS, at(10, 0).toEpochSecond(), at(11, 0).toEpochSecond(), "off", off = true)
        val b = DayLine.Item(DayLine.Kind.CLASS, at(14, 0).toEpochSecond(), at(15, 0).toEpochSecond(), "on")
        val p = DayLine.arrange(listOf(a, b), at(9, 0).toEpochSecond(), zone)
        assertEquals("on", p.next!!.ref)
        assertEquals(listOf("off"), p.before.map { it.ref })
    }
}
