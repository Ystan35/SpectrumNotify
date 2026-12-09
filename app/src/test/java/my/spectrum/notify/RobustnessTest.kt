package my.spectrum.notify

import android.content.Intent
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Bad data must never crash a screen, an alert or an alarm: odd entries in Spectrum's calendar, a saved file cut off
 * half-way, a setting from an older version. And when a step does fail, [Guard] records it and the next steps still run.
 */
class RobustnessTest : AppFixture() {

    /** Everything that reads the classes: the Timetable, Home and the widget, Oli and the AI, the alerts, the alarms. */
    private fun readEverything() {
        Timetable.on(Timetable.all(ctx, null), day)
        Checker.overview(ctx)
        Checker.classItems(ctx, State(ctx), Prefs(ctx))
        AiTools.find("classes_on")!!.handler(ctx, JSONObject("""{"from":"$day","to":"$day"}"""))
        AiTools.find("next_class")!!.handler(ctx, JSONObject("{}"))
        sendAt(at(11, 55)); sendAt(at(12, 1))
        Scheduler.scheduleAll(ctx)
    }

    @Test fun oddCalendarEntriesAreSkipped() {
        session("WIA2001", 12 * 60, 60)   // one good class among the bad
        val start = at(12, 0).toEpochSecond()
        val bad = JSONArray(cal)
            .put(JSONObject().put("modulename", "attendance").put("timestart", start))                            // no course, no name
            .put(JSONObject().put("modulename", "attendance").put("timestart", "soon").put("course", "WIA2001"))  // wrong types
            .put(JSONObject().put("modulename", "attendance").put("timestart", start).put("timeduration", -3600L)
                .put("course", JSONObject().put("shortname", "WIA2002")))                                          // ends before it starts
            .put(JSONObject().put("modulename", "attendance").put("timestart", start).put("timeduration", 90L * 86400)
                .put("course", JSONObject().put("shortname", "WIA2003")))                                          // three months long
            .put(JSONObject().put("name", JSONObject.NULL).put("modulename", "attendance").put("timestart", 0L))   // null name, no time
            .put(42).put(JSONObject.NULL).put("text")                                                               // not entries at all
        saveCalendar(bad)
        readEverything()
        assertTrue(Checker.classItems(ctx, State(ctx), Prefs(ctx)).any { it.code == "WIA2001" })
    }

    @Test fun aSavedFileCutOffHalfWayStartsEmpty() {
        session("WIA2001", 12 * 60, 60)
        val f = File(ctx.filesDir, "state.json")
        f.writeText(f.readText().take(40))   // the phone died while saving
        File(ctx.filesDir, "console.json").writeText("[{\"ts\":1,")
        File(ctx.filesDir, "errors.json").writeText("{")
        readEverything()
        assertTrue(Checker.overview(ctx).classes.isEmpty())
        NotifyLog.entries(ctx)
        Guard.summary(ctx)
    }

    @Test fun brokenTimetableSettingsAreIgnored() {
        session("WIA2001", 12 * 60, 60)
        ctx.getSharedPreferences("timetable", 0).edit()
            .putString("manual", "not json").putString("hidden", "{").putString("kinds", "[]")
            .putString("ttime:WIA2001|$wd|720|780", "noon,later").putString("colours", "[1,2")
            .apply()
        readEverything()
        assertEquals("a broken time correction keeps Spectrum's time",
            listOf("12:00"), Checker.classItems(ctx, State(ctx), Prefs(ctx)).map { hm(it.start) })
    }

    @Test fun aBrokenUmClassIsSkipped() {
        // a UM-list entry saved by an older version: no times, a day out of range
        ctx.getSharedPreferences("timetable", 0).edit().putString("manual", JSONArray()
            .put(JSONObject().put("grp", "cat-WIX1003-tut-6-0").put("course", "WIX1003").put("day", 9).put("start", 720).put("end", 780))
            .put(JSONObject().put("grp", "cat-WIX1003-lec-6-0").put("course", "WIX1003").put("day", wd))
            .toString()).apply()
        session("WIX1003", 10 * 60, 240)
        readEverything()
        assertEquals(listOf("10:00"), Checker.classItems(ctx, State(ctx), Prefs(ctx)).map { hm(it.start) })
    }

    // ---- Guard

    @Test fun aFailingStepIsRecordedAndTheNextOneRuns() {
        var after = false
        Guard.step(ctx, "first") { error("boom") }
        Guard.step(ctx, "second") { after = true }
        assertTrue(after)
        assertEquals(-1, Guard.step(ctx, "value", -1) { "x".toInt() })
        val s = Guard.summary(ctx)
        assertTrue(s, s.contains("value: NumberFormatException") && s.contains("first: IllegalStateException at RobustnessTest.kt:"))
    }

    @Test fun anErrorsTextIsNeverKept() {
        // a Moodle address in an error carries the login token
        Guard.step(ctx, "poll") { throw java.io.IOException("https://spectrum.um.edu.my/webservice/rest/server.php?wstoken=abc123secret") }
        val all = File(ctx.filesDir, "errors.json").readText() + Guard.summary(ctx) + text(NotifyLog.entries(ctx).filter { it.kind == "sys" })
        assertFalse(all, all.contains("abc123secret") || all.contains("wstoken"))
        assertTrue(Guard.summary(ctx).contains("poll: IOException"))
    }

    @Test fun theSameErrorIsCountedNotRepeated() {
        repeat(3) { Guard.step(ctx, "poll") { throw java.net.SocketTimeoutException() } }
        assertEquals(1, Guard.recent(ctx).size)
        assertTrue(Guard.summary(ctx).startsWith("3× poll: SocketTimeoutException"))
    }

    @Test fun onlyTheLastErrorsAreKept() {
        repeat(40) { i -> Guard.step(ctx, "step $i") { error("x") } }
        assertEquals(30, Guard.recent(ctx).size)
        assertTrue(Guard.summary(ctx).startsWith("step 39"))
    }

    // ---- background entry points

    @Test fun bootGoesOnWhenAStepFails() {
        // background work is not set up in a test, as when the system has not started it yet: each step must fail alone
        session("WIA2001", 12 * 60, 60)
        BootReceiver().onReceive(ctx, Intent(Intent.ACTION_BOOT_COMPLETED))
        // starting the checks failed, and was recorded; the class alarms after it were still set
        assertTrue(Guard.summary(ctx), Guard.summary(ctx).contains("boot: polling: IllegalStateException"))
        val alarms = org.robolectric.Shadows.shadowOf(ctx.getSystemService(android.app.AlarmManager::class.java)).scheduledAlarms
        assertTrue("class alarms set after a failed step", alarms.isNotEmpty())
    }

    @Test fun anEventAlarmWithABadDateStillNotifies() {
        EventAlarmReceiver().onReceive(ctx, Intent().putExtra("title", "Viva").putExtra("date", "tomorrow").putExtra("time", "10:00"))
        val n = NotifyLog.entries(ctx).last { it.kind == "notif" }
        assertEquals("Upcoming: Viva", n.title)
        assertTrue(n.body.contains("10:00"))
        assertTrue(Guard.summary(ctx).contains("event alarm: date: DateTimeParseException"))
    }

    @Test fun aPushInQuietHoursOrNotNeverThrows() {
        Prefs(ctx).cloudPush = true
        val m = com.google.firebase.messaging.RemoteMessage.Builder("x@fcm").addData("title", "Hello").addData("body", "World").build()
        org.robolectric.Robolectric.buildService(PushService::class.java).create().get().onMessageReceived(m)
        assertTrue(NotifyLog.entries(ctx).any { it.title == "Hello" })
    }
}
