package my.spectrum.notify

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.net.URLDecoder
import java.util.Collections

/** A check that began under one login writes nothing more once another login, or none, is saved. */
class CheckAccountTest : AppFixture() {
    private lateinit var server: TlsStandIn
    private val asked = Collections.synchronizedList(ArrayList<String>())
    /** [then] runs as the stand-in answers this call; what it returns is sent instead of the usual answer. */
    private var during = ""
    private var then: () -> String? = { null }
    private var userid = 5
    /** A notification that arrived after the others. */
    private var newNote = false
    private val now = System.currentTimeMillis() / 1000

    private fun token(v: String) { ctx.getSharedPreferences("fake_secure", 0).edit().putString("token", v).commit() }
    private fun savedId(id: Long) { ctx.getSharedPreferences("work", Context.MODE_PRIVATE).edit().putLong("userid", id).commit() }
    private fun saveState(j: JSONObject) {
        File(ctx.filesDir, "state.json").writeText(j.toString())
        DataStamp.resetForTest()
    }

    private fun course(id: Int, name: String) = JSONObject().put("id", id).put("shortname", "AAA100$id").put("fullname", name)
    private val courses = listOf(course(1, "Course One"), course(2, "Course Two"), course(3, "Course Three"))

    private fun answer(fn: String, courseId: String?): String = when (fn) {
        "core_webservice_get_site_info" -> """{"userid":$userid,"fullname":"Stand In $userid","functions":[]}"""
        "message_popup_get_popup_notifications" ->
            """{"notifications":[${if (newNote) """{"id":${userid}2,"subject":"Newer note","smallmessage":"hello"},""" else ""}
                {"id":${userid}1,"subject":"Note for $userid","smallmessage":"hello"}]}"""
        "core_enrol_get_users_courses" -> JSONArray(courses).toString()
        "core_course_get_contents" -> """[{"id":$courseId,"name":"General","section":0,"modules":[
            {"id":10$courseId,"name":"File $courseId","modname":"resource","uservisible":true,
            "url":"https://moodle.example.edu/mod/resource/view.php?id=10$courseId"}]}]"""
        "mod_forum_get_forums_by_courses" -> "[]"
        "core_calendar_get_calendar_upcoming_view" -> """{"events":[]}"""
        "core_calendar_get_action_events_by_timesort" -> JSONObject().put("events", JSONArray().put(
            JSONObject().put("id", 9).put("name", "Essay").put("modulename", "quiz").put("instance", 1).put("timesort", now + 20 * 3600)
                .put("url", "https://moodle.example.edu/mod/quiz/view.php?id=9").put("course", courses[0]))).toString()
        else -> "{}"
    }

    @Before fun standIn() {
        server = TlsStandIn()
        server.route("/webservice/rest/server.php") { raw, _ ->
            val call = raw.toString(Charsets.UTF_8).split('&').associate {
                URLDecoder.decode(it.substringBefore('='), "UTF-8") to URLDecoder.decode(it.substringAfter('='), "UTF-8")
            }
            val fn = call.getValue("wsfunction")
            val name = fn + call["courseid"]?.let { ":$it" }.orEmpty()
            asked += name
            val instead = if (name == during) then() else null
            (instead ?: answer(fn, call["courseid"])).toByteArray()
        }
        server.start()
        // Robolectric has no Android Keystore: put a plain store where Prefs keeps the encrypted one
        val store = Class.forName("my.spectrum.notify.Prefs\$SecureStore")
        fun set(field: String, v: Any) = store.getDeclaredField(field).apply { isAccessible = true }.set(null, v)
        set("owner", ctx.applicationContext)
        set("store", ctx.getSharedPreferences("fake_secure", 0))
        token("A")
        val p = Prefs(ctx)
        p.site = "https://127.0.0.1:${server.port}"
        p.debugLog = true   // "Check OK" is only listed then
        // a phone that has checked before, as account 5: what it has not seen is announced
        savedId(5)
        saveState(JSONObject().put("owner", 5).put("notes", JSONArray())
            .put("course1", JSONArray()).put("course2", JSONArray()).put("course3", JSONArray()))
        // a fresh forecast, so nothing is asked of the weather service
        ctx.getSharedPreferences("weather", Context.MODE_PRIVATE).edit()
            .putLong("at", System.currentTimeMillis()).putString("json", """{"hourly":{}}""").putInt("v", 2).commit()
    }

    @After fun stop() = server.stop()

    private fun check() = Checker.poll(ctx, Prefs(ctx))
    private fun titles() = NotifyLog.entries(ctx).map { it.title }

    private val everything = listOf("Note for 5", "Course One: 1 new", "Course Two: 1 new", "Course Three: 1 new",
        "Due in ~20h: Essay", "Check OK")

    @Test fun withTheSameTokenTheCheckSaysEverything() {
        check()
        for (t in everything) assertTrue("$t in ${titles()}", t in titles())
        assertEquals(0, Prefs(ctx).fails)
    }

    @Test fun anotherLoginBeforeTheFirstNoteStopsTheCheck() {
        during = "message_popup_get_popup_notifications"
        then = { token("B"); null }
        check()
        assertEquals(emptyList<String>(), titles())
    }

    @Test fun anotherLoginHalfWayThroughTheCoursesStopsTheCheck() {
        Prefs(ctx).fails = 2
        during = "core_course_get_contents:2"
        then = { token("B"); null }
        check()
        assertEquals(listOf("Note for 5", "Course One: 1 new"), titles())
        assertEquals(2, Prefs(ctx).fails)
        assertFalse("core_course_get_contents:3" in asked)
    }

    @Test fun anotherLoginBeforeADeadlineReminderStopsTheCheck() {
        during = "core_calendar_get_action_events_by_timesort"
        then = { token("B"); null }
        check()
        assertEquals(everything.take(4), titles())
    }

    @Test fun logOutDuringACheckThatThenFailsSaysNothing() {
        during = "message_popup_get_popup_notifications"
        then = { token(""); """{"exception":"moodle_exception","errorcode":"invalidtoken","message":"Invalid token"}""" }
        check()
        assertEquals(emptyList<String>(), titles())
        assertEquals(0, Prefs(ctx).fails)
        assertFalse(Prefs(ctx).alerted)
    }

    @Test fun aRejectedLoginIsStillReported() {
        during = "message_popup_get_popup_notifications"
        then = { """{"exception":"moodle_exception","errorcode":"invalidtoken","message":"Invalid token"}""" }
        check()
        assertTrue(titles().toString(), "Log in to Spectrum again" in titles())
        assertEquals(1, Prefs(ctx).fails)
    }

    @Test fun theNewAccountsFirstCheckRunsNormally() {
        during = "core_course_get_contents:2"
        then = { token("B"); null }
        check()
        during = ""
        userid = 6
        check()
        for (t in listOf("Due in ~20h: Essay", "Check OK")) assertTrue("$t in ${titles()}", t in titles())
        // as on a new install: its old Spectrum notifications are not announced
        assertFalse("Note for 6" in titles() || "Note for 5" in titles())
    }

    @Test fun aFirstCheckThatFailedDoesNotMakeTheNextOneAnnounceOldNotifications() {
        saveState(JSONObject())
        during = "message_popup_get_popup_notifications"
        then = { failed }
        check()
        during = ""
        check()
        assertFalse(titles().toString(), "Note for 5" in titles())
        newNote = true
        check()
        assertTrue(titles().toString(), "Newer note" in titles())
        assertFalse("Note for 5" in titles())
    }

    private val failed = """{"exception":"moodle_exception","errorcode":"boom","message":"Spectrum is down"}"""

    private fun classInFiveMinutes(code: String) = JSONObject().put("id", 1).put("name", "Attendance").put("modulename", "attendance")
        .put("timestart", now + 300).put("timeduration", 3600).put("course", JSONObject().put("id", 1).put("shortname", code).put("fullname", code))

    private fun stateText() = File(ctx.filesDir, "state.json").readText()

    @Test fun nothingOfTheFirstAccountsClassesIsSaidToTheSecondWhenItsCheckFails() {
        saveState(JSONObject().put("owner", 5).put("notes", JSONArray()).put("cal", JSONArray().put(classInFiveMinutes("ZZZ9999"))))
        userid = 6
        token("B")
        during = "message_popup_get_popup_notifications"
        then = { failed }
        check()
        Checker.fromCache(ctx)
        assertEquals(emptyList<String>(), titles().filter { it.startsWith("Upcoming class") })
    }

    @Test fun theSecondAccountsFullCheckLeavesNoClassOfTheFirst() {
        saveState(JSONObject().put("owner", 5).put("notes", JSONArray()).put("cal", JSONArray().put(classInFiveMinutes("ZZZ9999")))
            .put("tt_auto", JSONArray().put(JSONObject().put("course", "ZZZ9999"))).put("my_groups", JSONObject().put("ZZZ9999", "occ1")))
        userid = 6
        token("B")
        check()
        assertFalse(stateText(), "ZZZ9999" in stateText())
    }

    @Test fun whatWasLearnedStaysForTheSameAccountAndForAnUpdateWithNoOwnerYet() {
        for (before in listOf(JSONObject().put("owner", 5), JSONObject())) {
            saveState(before.put("notes", JSONArray()).put("online_asked", JSONArray().put("kept")))
            check()
            assertTrue(stateText(), "kept" in stateText())
        }
    }

    @Test fun theAlarmLeavesAnotherAccountsSavedDataAlone() {
        val e = JSONObject().put("id", 1).put("name", "Attendance").put("modulename", "attendance")
            .put("timestart", now + 300).put("timeduration", 3600).put("course", courses[0])
        saveState(JSONObject().put("owner", 5).put("cal", JSONArray().put(e)))
        savedId(6)
        Checker.fromCache(ctx)
        assertEquals(emptyList<String>(), titles())
        savedId(5)
        Checker.fromCache(ctx)
        assertTrue(titles().toString(), titles().any { it.startsWith("Upcoming class") })
    }

    @Test fun inQuietHoursOnlyACheckByHandAsksAndWhatItFindsIsStillToldAfterwards() {
        val h = java.time.ZonedDateTime.now(zone()).hour
        val p = Prefs(ctx)
        p.quietStart = h; p.quietEnd = (h + 2) % 24
        val shade = org.robolectric.Shadows.shadowOf(ctx.getSystemService(android.app.NotificationManager::class.java))
        Checker.run(ctx)
        assertEquals(emptyList<String>(), asked.toList())
        Checker.runByHand(ctx)
        // "in ~20h" would be wrong when quiet hours end: the next check says it
        for (t in everything) assertEquals("$t in ${titles()}", !t.startsWith("Due in"), t in titles())
        assertEquals(0, shade.size())
        p.quietStart = 0; p.quietEnd = 0
        val inbox = titles()
        Notifier.postHeld(ctx)
        assertEquals(4, shade.size())   // the note, three courses
        assertEquals(inbox, titles())   // not listed twice
        check()
        assertTrue(titles().toString(), "Due in ~20h: Essay" in titles())
    }

    @Test fun keepCheckingAtNightFetchesInQuietHoursWithNoSound() {
        val h = java.time.ZonedDateTime.now(zone()).hour
        val p = Prefs(ctx)
        p.quietStart = h; p.quietEnd = (h + 2) % 24
        p.checkAtNight = true
        Checker.run(ctx)
        for (t in everything) assertEquals("$t in ${titles()}", !t.startsWith("Due in"), t in titles())
        assertEquals(0, org.robolectric.Shadows.shadowOf(ctx.getSystemService(android.app.NotificationManager::class.java)).size())
    }
}
