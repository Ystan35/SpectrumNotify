package my.spectrum.notify

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import java.util.Collections

/** The capability check against a stand-in Spectrum, and that it calls nothing but its two reads. */
class AttendanceTest {
    private val server = TinyHttp()
    private val calls = Collections.synchronizedList(ArrayList<String>())
    private var functions: List<String>? = emptyList()
    private var plugins = emptyList<String>()

    private val info = "core_webservice_get_site_info"
    private val list = "tool_mobile_get_plugins_supporting_mobile"
    private val content = "tool_mobile_get_content"

    @Before fun start() {
        server.route("/webservice/rest/server.php") { body, _ ->
            val fn = body.toString(Charsets.UTF_8).substringAfter("wsfunction=").substringBefore('&')
            calls += fn
            when (fn) {
                info -> """{"release":"4.5"${functions?.let { f -> ""","functions":[${f.joinToString(",") { """{"name":"$it","version":"1"}""" }}]""" }.orEmpty()}}"""
                list -> """{"plugins":[${plugins.joinToString(",") { """{"component":"$it","version":"2026010100"}""" }}],"warnings":[]}"""
                else -> "{}"
            }.toByteArray()
        }
        server.start()
    }

    @After fun stop() = server.stop()

    private fun check() = Attendance.check(Moodle("http://127.0.0.1:${server.port}", "T"))

    @Test fun bothThereAndOnlyTheTwoReadsAreMade() {
        // everything that could mark you is on offer, and still not called
        functions = listOf(info, list, content, "mod_attendance_update_user_status")
        plugins = listOf("mod_other", "mod_attendance")
        assertEquals(Attendance.Support(true, true, "4.5", "2026010100"), check())
        assertEquals(listOf(info, list), calls)
    }

    @Test fun neitherThere() {
        functions = listOf(info, list)
        plugins = listOf("mod_other")
        assertEquals(Attendance.Support(false, false, "4.5", ""), check())
        assertEquals(listOf(info, list), calls)
    }

    @Test fun noFunctionListIsUnknownNotNo() {
        functions = null
        assertEquals(Attendance.Support(null, null, "4.5", ""), check())
        assertEquals(listOf(info), calls)
    }

    @Test fun cannotAskForPluginsIsUnknownNotNo() {
        functions = listOf(info, content)
        assertEquals(Attendance.Support(true, null, "4.5", ""), check())
        assertEquals(listOf(info), calls)
    }
}
