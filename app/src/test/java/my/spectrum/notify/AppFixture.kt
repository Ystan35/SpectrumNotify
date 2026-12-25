package my.spectrum.notify

import android.app.Application
import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Before
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File
import java.time.LocalDate
import java.time.ZonedDateTime

/**
 * The app's own code on a fresh phone (Robolectric): Spectrum's calendar in state.json, classes picked from the UM list,
 * and the alerts that come out. Tests set classes up for [day] (tomorrow, so nothing has ended yet) and run the alerts
 * at a chosen moment of it with [sendAt].
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
abstract class AppFixture {
    protected lateinit var ctx: Context
    protected val day: LocalDate = LocalDate.now(zone()).plusDays(1)
    protected val wd = day.dayOfWeek.value
    protected val cal = ArrayList<JSONObject>()

    @Before fun freshPhone() {
        DataStamp.resetForTest()
        ctx = RuntimeEnvironment.getApplication()
        // never set back: Send works in the background and may start after the test has ended
        Feedback.postForTest = { throw java.io.IOException("no reports from tests") }
        val p = Prefs(ctx)
        // another university's Moodle: every day is a teaching day, so nothing depends on today's date
        p.site = "https://moodle.example.edu"
        // no quiet hours (they follow the real clock, not the test's moment)
        p.quietStart = 0; p.quietEnd = 0
    }

    protected fun hm(m: Int) = Timetable.fmtMin(m)
    protected fun hm(ts: Long) = localDt(ts).let { hm(it.hour * 60 + it.minute) }
    protected fun at(h: Int, m: Int): ZonedDateTime = day.atTime(h, m).atZone(zone())

    /** A Spectrum attendance session for [code] on [day], from [start] (minutes) for [minutes]. */
    protected fun session(code: String, start: Int, minutes: Int, name: String = "Attendance"): JSONObject {
        val e = JSONObject().put("id", cal.size + 1L).put("name", name).put("modulename", "attendance")
            .put("timestart", day.atTime(start / 60, start % 60).atZone(zone()).toEpochSecond()).put("timeduration", minutes * 60L)
            .put("course", JSONObject().put("id", 152L).put("shortname", code).put("fullname", "$code COURSE"))
            .put("url", "https://moodle.example.edu/mod/attendance/view.php?id=${cal.size + 1}")
        cal.add(e)
        saveCalendar()
        return e
    }

    protected fun saveCalendar(raw: JSONArray = JSONArray(cal)) =
        File(ctx.filesDir, "state.json").writeText(JSONObject().put("cal", raw).toString())

    /** A class picked from the UM timetable list, as Timetable.autoSetup and Edit class save it. */
    protected fun umClass(code: String, kind: SlotKind, start: Int, end: Int, part: Int = 0, room: String = "MM4") =
        Timetable.saveManual(ctx, "cat-$code-${kind.tag}-6-$part", code, "${kind.label} Occ 6", listOf(wd), start, end, kind, room)

    /** Runs every alert as the background check does at [now]; returns the notifications sent by this run. */
    protected fun sendAt(now: ZonedDateTime): List<NotifyLog.Entry> {
        val before = NotifyLog.entries(ctx).size
        val st = State(ctx)
        Alerts.sendDue(ctx, st, Prefs(ctx), now)
        st.save()   // as the check does: what was sent is remembered
        return NotifyLog.entries(ctx).drop(before).filter { it.kind == "notif" }
    }

    protected fun text(n: List<NotifyLog.Entry>) = n.joinToString("\n---\n") { it.title + "\n" + it.body }
}
