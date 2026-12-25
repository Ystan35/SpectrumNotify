package my.spectrum.notify

import android.content.Context
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** Which texts a real check reads, and as what: a subject or a page's name is the first line. */
class NotesCheckTest : AppFixture() {
    private lateinit var server: TlsStandIn
    private var courses = """[{"id":1,"shortname":"AAA1001","fullname":"Course One"}]"""

    private fun answer(fn: String): String = when (fn) {
        "core_webservice_get_site_info" -> """{"userid":5,"fullname":"Stand In","functions":[]}"""
        "core_enrol_get_users_courses" -> courses
        "core_course_get_contents" -> """[{"id":7,"name":"Week 12 &amp; 13","section":1,"summary":"<p>All classes this week.</p>","modules":[
            {"id":20,"name":"Lab 9","modname":"assign","uservisible":true,"description":"<p>Hand in by Friday.</p>"},
            {"id":21,"name":"Test 2 is on...","modname":"label","uservisible":true,"description":"<p>Test 2 is on 4 Jan.</p>"}]}]"""
        "mod_forum_get_forums_by_courses" -> """[{"id":3,"type":"news"}]"""
        "mod_forum_get_forum_discussions" ->
            """{"discussions":[{"discussion":31,"name":"Class on 28 Dec cancelled","message":"","created":1700000000}]}"""
        "core_calendar_get_calendar_upcoming_view" -> """{"events":[]}"""
        "core_calendar_get_action_events_by_timesort" -> """{"events":[]}"""
        else -> "{}"
    }

    @Before fun standIn() {
        Notes.reader = { _, _ -> NoteReader.Reading(emptyList(), true) }   // keeps every text
        server = TlsStandIn()
        server.route("/webservice/rest/server.php") { raw, _ ->
            val body = raw.toString(Charsets.UTF_8)
            answer(body.substringAfter("wsfunction=").substringBefore('&')).toByteArray()
        }
        server.start()
        // Robolectric has no Android Keystore: put a plain store where Prefs keeps the encrypted one
        val store = Class.forName("my.spectrum.notify.Prefs\$SecureStore")
        fun set(field: String, v: Any) = store.getDeclaredField(field).apply { isAccessible = true }.set(null, v)
        set("owner", ctx.applicationContext)
        set("store", ctx.getSharedPreferences("fake_secure", 0))
        ctx.getSharedPreferences("fake_secure", 0).edit().putString("token", "A").commit()
        Prefs(ctx).site = "https://127.0.0.1:${server.port}"
        // a fresh forecast, so nothing is asked of the weather service
        ctx.getSharedPreferences("weather", Context.MODE_PRIVATE).edit()
            .putLong("at", System.currentTimeMillis()).putString("json", """{"hourly":{"temperature_2m":[]}}""").commit()
    }

    @After fun stop() {
        server.stop()
        Notes.reader = NoteReader::read
    }

    @Test fun anEmptyCourseListFromSpectrumForgetsNothing() {
        Checker.poll(ctx, Prefs(ctx))
        val before = Notes.history(ctx, System.currentTimeMillis() / 1000).size
        assertEquals(4, before)
        courses = "[]"
        Checker.poll(ctx, Prefs(ctx))
        assertEquals(before, Notes.history(ctx, System.currentTimeMillis() / 1000).size)
        assertTrue(State(ctx).j.getJSONObject("classNotes").has("1"))
    }

    @Test fun theSubjectAndThePagesNameAreReadFirstButNotALabelsName() {
        Checker.poll(ctx, Prefs(ctx))
        val kept = State(ctx).j.getJSONObject("classNotes").getJSONObject("1").getJSONArray("sources").objs()
            .associate { s -> s.getString("key") to s.getString("text").lines().map { it.trim() }.filter { it.isNotEmpty() } }
        assertEquals(
            mapOf(
                "ann:31" to listOf("Class on 28 Dec cancelled"),
                "sec:7" to listOf("Week 12 & 13", "All classes this week."),
                "cm:20" to listOf("Lab 9", "Hand in by Friday."),
                "cm:21" to listOf("Test 2 is on 4 Jan."),
            ),
            kept,
        )
    }
}
