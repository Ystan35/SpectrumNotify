package my.spectrum.notify

import android.content.Context
import android.content.Intent
import android.view.View
import android.view.ViewGroup
import android.widget.Switch
import android.widget.TextView
import java.io.File
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.robolectric.Robolectric

/** Quiet hours and night checks, reminders per class and kind, the notes switch, and where Settings shows them. */
class NightAndReminderTest : AppFixture() {
    private fun all(v: View): List<View> = listOf(v) + if (v is ViewGroup) (0 until v.childCount).flatMap { all(v.getChildAt(it)) } else emptyList()
    private fun page(open: String = ""): SettingsActivity {
        val i = Intent(ctx, SettingsActivity::class.java)
        if (open.isNotEmpty()) i.putExtra(SettingsActivity.EXTRA_OPEN, open)
        return Robolectric.buildActivity(SettingsActivity::class.java, i).setup().get()
    }

    @Test fun quietHoursKeepWhatTheyWereAndTheSwitchTurnsThemOff() {
        val p = Prefs(ctx)
        assertFalse("two equal hours were off", p.quietOn)
        p.quietStart = 1; p.quietEnd = 7
        assertTrue(p.quietOn)
        assertFalse(p.checkAtNight)
        assertTrue(Checker.inQuiet(at(3, 0), p))
        p.quietOn = false
        assertFalse(Checker.inQuiet(at(3, 0), p))
    }

    @Test fun defaultReminderIsTenMinutesBeforeAndAKindCanHaveItsOwnOrNone() {
        session("ABC1001", 10 * 60, 60, "Attendance Lecture")
        fun reminders(h: Int, m: Int) = sendAt(at(h, m)).map { it.title }.filter { it.startsWith("Upcoming class") }
        fun fresh() = saveCalendar()
        assertTrue(reminders(9, 49).isEmpty())
        assertEquals(1, reminders(9, 50).size)
        ClassRemind.setLead(ctx, "ABC1001", SlotKind.LECTURE, 30)
        fresh()
        assertTrue(reminders(9, 29).isEmpty())
        assertTrue(reminders(9, 30).single().contains("~30 min"))
        assertTrue("once only", reminders(9, 50).isEmpty())
        ClassRemind.setLead(ctx, "ABC1001", SlotKind.LECTURE, 0)
        fresh()
        assertTrue(reminders(9, 50).isEmpty())
        // another kind follows the default still
        assertEquals(600L, Alerts.leadSecs(ctx, "ABC1001", SlotKind.TUTORIAL))
    }

    @Test fun aClassOnlyInTheTimetableIsRemindedOnceYouChooseATime() {
        umClass("ABC1001", SlotKind.TUTORIAL, 600, 660)
        saveCalendar()
        fun reminders(h: Int, m: Int) = sendAt(at(h, m)).map { it.title }.filter { it.startsWith("Upcoming class") }
        assertTrue("as before without a choice", reminders(9, 50).isEmpty())
        Timetable.setAttMode(ctx, "ABC1001", "manual")   // the lecturer takes attendance: still a class to go to
        ClassRemind.setLead(ctx, "ABC1001", SlotKind.TUTORIAL, 30)
        assertTrue(reminders(9, 29).isEmpty())
        assertTrue(reminders(9, 31).single().contains("~29 min"))
        assertTrue("once only", reminders(9, 40).isEmpty())
    }

    @Test fun aLongerReminderChosenCloseToClassComesRightAwayAndOnlyOnce() {
        val now = System.currentTimeMillis() / 1000
        // the daily messages have alarms too, which may be the next one at this hour
        Prefs(ctx).apply { summaryTime = ""; afternoonTime = ""; eveningTime = "" }
        val e = session("ABC1001", 10 * 60, 60, "Attendance Lecture").put("timestart", now + 20 * 60)
        saveCalendar()
        fun first(): Long {
            Scheduler.scheduleAll(ctx)
            return org.robolectric.Shadows.shadowOf(ctx.getSystemService(android.app.AlarmManager::class.java))
                .scheduledAlarms.minOf { it.triggerAtTime } / 1000 - now
        }
        val before = first()
        assertTrue("$before", before in 595..615)
        ClassRemind.setDefaultLead(ctx, 30)
        assertTrue(first() in 0..30)
        // told already: nothing left to wake for before the start
        File(ctx.filesDir, "state.json").writeText(JSONObject().put("cal", JSONArray(listOf(e)))
            .put("links_sent", JSONArray(listOf("linkno:1:${now + 20 * 60}"))).toString())
        assertTrue(first() > 600)
    }

    @Test fun anAlarmThatFoundACheckRunningIsMadeUpForAtItsEnd() {
        val p = Prefs(ctx)
        // Robolectric has no Android Keystore: a plain store where Prefs keeps the encrypted one
        val store = Class.forName("my.spectrum.notify.Prefs\$SecureStore")
        fun set(field: String, v: Any) = store.getDeclaredField(field).apply { isAccessible = true }.set(null, v)
        set("owner", ctx.applicationContext)
        set("store", ctx.getSharedPreferences("fake_secure", 0).also { it.edit().putString("token", "t").commit() })
        Checker.missedDue = false
        val held = java.util.concurrent.CountDownLatch(1); val done = java.util.concurrent.CountDownLatch(1)
        val check = Thread { State.lock.lock(); held.countDown(); done.await(); State.lock.unlock() }.apply { start() }
        held.await()
        Checker.fromCache(ctx)
        assertTrue(Checker.missedDue)
        done.countDown(); check.join()
        val hour = java.time.ZonedDateTime.now(zone()).hour
        p.site = "http://127.0.0.1:9"; p.quietStart = hour; p.quietEnd = (hour + 2) % 24; p.quietOn = true
        Checker.runByHand(ctx)
        assertFalse(Checker.missedDue)
    }

    @Test fun signAlertsFollowTheClassAndKind() {
        session("ABC1001", 10 * 60, 60, "Attendance Lecture")
        ClassRemind.setSign(ctx, "ABC1001", SlotKind.LECTURE, false)
        assertTrue(sendAt(at(10, 1)).map { it.title }.none { it.contains("sign your attendance") })
        Prefs(ctx).attStartAlert = false
        ClassRemind.setSign(ctx, "ABC1001", SlotKind.LECTURE, true)
        saveCalendar()
        assertEquals(1, sendAt(at(10, 1)).map { it.title }.count { it.contains("sign your attendance") })
    }

    @Test fun signingByItselfNeverHasLessThanSixMinutesOfReminder() {
        Attendance.setOn(ctx, "ABC1001", true)
        Attendance.setAuto(ctx, "ABC1001", true)
        ClassRemind.setLead(ctx, "ABC1001", SlotKind.LECTURE, 5)
        assertEquals(360L, Alerts.leadSecs(ctx, "ABC1001", SlotKind.LECTURE))
        ClassRemind.setLead(ctx, "ABC1001", SlotKind.LECTURE, 0)
        assertEquals(0L, Alerts.leadSecs(ctx, "ABC1001", SlotKind.LECTURE))
        session("ABC1001", 10 * 60, 60, "Attendance Lecture")
        sendAt(at(9, 50)).map { it.title }
        assertEquals(null, Attendance.plan(ctx, "ABC1001", day.atTime(10, 0).atZone(zone()).toEpochSecond()))
    }

    @Test fun theNotesSwitchIsSavedAndBackedUpWithTheOtherNewChoices() {
        val p = Prefs(ctx)
        p.site = ""   // another site is left out of a backup, which would be counted
        p.readNotes = false; p.checkAtNight = true; p.quietOn = true; p.testReminds = listOf(10080, 60)
        ClassRemind.setDefaultLead(ctx, 30)
        ClassRemind.setLead(ctx, "ABC1001", SlotKind.LAB, 60)
        ClassRemind.setSign(ctx, "ABC1001", SlotKind.LAB, false)
        OliSettings(ctx).speedIdx = 2
        val file = SettingsBackup.export(ctx)
        p.readNotes = true; p.checkAtNight = false; p.quietOn = false; p.testReminds = emptyList()
        ClassRemind.setDefaultLead(ctx, 5)
        ClassRemind.setLead(ctx, "ABC1001", SlotKind.LAB, null)
        ClassRemind.setSign(ctx, "ABC1001", SlotKind.LAB, null)
        OliSettings(ctx).speedIdx = 1
        val plan = SettingsBackup.read(file)
        assertEquals(0, plan.skipped)
        SettingsBackup.apply(ctx, plan)
        assertFalse(p.readNotes); assertTrue(p.checkAtNight); assertTrue(p.quietOn)
        assertEquals(listOf(60, 10080), p.testReminds)
        assertEquals(30, ClassRemind.defaultLead(ctx))
        assertEquals(60, ClassRemind.lead(ctx, "ABC1001", SlotKind.LAB))
        assertFalse(ClassRemind.sign(ctx, "ABC1001", SlotKind.LAB))
        assertEquals(2, OliSettings(ctx).speedIdx)
        assertEquals(1, SettingsBackup.read(file.replace(Regex("(\"rlead:ABC1001:LAB\"[^}]*\"v\": )60"), "$1999")).skipped)
    }

    @Test fun settingsShowsEachPartACourseRowAndTheSwitches() {
        umClass("ABC1001", SlotKind.LECTURE, 600, 660)
        val a = page("inperson")
        val words = all(a.window.decorView).filterIsInstance<TextView>().map { it.text.toString() }
        for (w in listOf("Profile", "Default for all classes", "Daily messages", "Background checks", "Deadlines and tests",
            "UM shuttle", "Links", "Look and text size", "AI assistant", "Help & feedback", "App & maintenance", "Data resources"))
            assertTrue(w, words.any { it.equals(w, true) })
        val switches = all(a.window.decorView).filterIsInstance<Switch>().map { it.text.toString().substringBefore('\n') }
        for (w in listOf("Lecturers' notes", "Quiet hours", "Keep checking at night")) assertTrue(w, w in switches)
        val night = all(a.window.decorView).filterIsInstance<Switch>().single { it.text.startsWith("Keep checking") }
        assertFalse("only with quiet hours on", night.isEnabled)
    }

    @Test fun aCourseHasItsOwnRow() {
        umClass("ABC1001", SlotKind.LECTURE, 600, 660)
        val a = page()
        val rows = all(a.window.decorView).mapNotNull { it.contentDescription?.toString() }
        val codes = (Courses.all(ctx).map { it.code.uppercase() } + Groups.learnedPerCourse(ctx).keys.map { it.uppercase() }).distinct()
        for (c in codes) assertTrue(c, rows.any { it == "${Shorts.display(ctx, c)}: Same as default" })
    }
}
