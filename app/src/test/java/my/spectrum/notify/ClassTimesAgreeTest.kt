package my.spectrum.notify

import android.app.Application
import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File
import java.time.LocalDate

/**
 * Every screen and alert must show a class at the same time (ticket SN-E3KP4: the Timetable said 12:00–13:00, Home and
 * the alarms said 10:00–14:00). Three readers are compared on the app's own code: the Timetable ([Timetable.on]), Home,
 * the widget and the daily messages ([Checker.classItems]), and the alarms and alerts ([Alerts.classTimes]). A new way
 * of timing a class that skips the shared rule makes these fail.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class ClassTimesAgreeTest {
    private lateinit var ctx: Context
    private val day: LocalDate = LocalDate.now(zone()).plusDays(1)
    private val wd = day.dayOfWeek.value
    private val cal = ArrayList<JSONObject>()

    @Before fun setUp() {
        DataStamp.resetForTest()
        ctx = RuntimeEnvironment.getApplication()
        // another university's Moodle: every day is a teaching day, so the check does not depend on today's date
        Prefs(ctx).site = "https://moodle.example.edu"
    }

    private fun hm(m: Int) = Timetable.fmtMin(m)
    private fun hm(ts: Long) = localDt(ts).let { hm(it.hour * 60 + it.minute) }

    /** A Spectrum attendance session for [code] on [day], from [start] (minutes) for [minutes]. */
    private fun session(code: String, start: Int, minutes: Int) {
        cal.add(JSONObject().put("id", cal.size + 1L).put("name", "Attendance").put("modulename", "attendance")
            .put("timestart", day.atTime(start / 60, start % 60).atZone(zone()).toEpochSecond()).put("timeduration", minutes * 60L)
            .put("course", JSONObject().put("id", 152L).put("shortname", code).put("fullname", "$code COURSE"))
            .put("url", "https://moodle.example.edu/mod/attendance/view.php?id=${cal.size + 1}"))
        File(ctx.filesDir, "state.json").writeText(JSONObject().put("cal", JSONArray(cal)).toString())
    }

    /** A class picked from the UM timetable list, as Timetable.autoSetup and Edit class save it. */
    private fun umClass(code: String, kind: SlotKind, start: Int, end: Int, part: Int = 0) =
        Timetable.saveManual(ctx, "cat-$code-${kind.tag}-6-$part", code, "${kind.label} Occ 6", listOf(wd), start, end, kind, "MM4")

    private fun timetable() = Timetable.on(Timetable.all(ctx, AcademicCalendar.labelFor(ctx, day)), day)
        .map { "${it.course} ${hm(it.start)}-${hm(it.end)}" }.sorted()

    private fun home() = Checker.classItems(ctx, State(ctx), Prefs(ctx)).filter { localDt(it.start).toLocalDate() == day }
        .map { "${it.code.ifEmpty { it.course }} ${hm(it.start)}-${hm(it.end)}" }.sorted()

    private fun alarms() = Checker.activeCalendar(ctx, State(ctx), Prefs(ctx)).filter { Checker.isAttEvent(it) }
        .map { e -> Alerts.classTimes(ctx, e).let { (s, t) -> "${Timetable.courseCode(e.optJSONObject("course"))} ${hm(s)}-${hm(t)}" } }.sorted()

    private fun assertAgree(vararg classes: String) {
        val want = classes.toList().sorted()
        assertEquals("Timetable", want, timetable())
        assertEquals("Home, widget, daily messages", want, home())
        for (a in alarms()) assertTrue("alarm $a is not a class on the timetable $want", a in want)
    }

    @Test fun umClassGivesTheTimeOfALongerSpectrumSession() {
        // SN-E3KP4: tutorial 12:00–13:00 on the UM list, Spectrum's attendance session 10:00–14:00
        umClass("WIX1003", SlotKind.TUTORIAL, 12 * 60, 13 * 60)
        session("WIX1003", 10 * 60, 240)
        assertAgree("WIX1003 12:00-13:00")
        // the same class at the same time is not "your entry is hidden"
        assertEquals("", Checker.classItems(ctx, State(ctx), Prefs(ctx)).first { localDt(it.start).toLocalDate() == day }.hiddenOwn)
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

    @Test fun aSessionMatchingNoUmClassKeepsItsTimeOnHomeOnly() {
        // the one known difference, on purpose: it may be a replacement or extra class, so Home and the alerts keep it,
        // while the Timetable lists a UM-list course's weekly classes alone (ticket SN-H4XVU)
        umClass("WIX1003", SlotKind.TUTORIAL, 12 * 60, 13 * 60)
        session("WIX1003", 15 * 60, 60)
        assertEquals(listOf("WIX1003 12:00-13:00"), timetable())
        assertEquals(listOf("WIX1003 12:00-13:00", "WIX1003 15:00-16:00"), home())
        assertEquals(listOf("WIX1003 15:00-16:00"), alarms())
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
