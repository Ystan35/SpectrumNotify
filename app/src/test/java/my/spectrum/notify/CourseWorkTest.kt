package my.spectrum.notify

import android.content.Context
import android.content.Intent
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.robolectric.Robolectric
import org.robolectric.Shadows.shadowOf
import org.robolectric.shadows.ShadowAlertDialog
import java.io.File
import java.time.LocalDateTime

/** The course page's work and marks: drawn from what is saved, never asked for. */
class CourseWorkTest : AppFixture() {
    private val now = System.currentTimeMillis() / 1000
    private val server = TinyHttp()
    private val calls = java.util.Collections.synchronizedList(ArrayList<String>())

    @Before fun standIn() {
        server.route("/webservice/rest/server.php") { raw, _ -> calls.add(raw.toString(Charsets.UTF_8)); "{}".toByteArray() }
        server.start()
        Prefs(ctx).site = "http://127.0.0.1:${server.port}"
        offer("gradereport_user_get_grade_items")
    }

    @After fun closeStandIn() = server.stop()

    private fun offer(vararg functions: String) = Work.saveFunctions(
        ctx, JSONObject().put("functions", JSONArray(functions.map { JSONObject().put("name", it) })),
    )

    private fun course() = JSONObject().put("id", 152).put("shortname", "WIA2001").put("fullname", "WIA2001 COURSE")

    private fun event(id: Long, name: String, ts: Long, course: JSONObject = course()) = JSONObject().put("id", id)
        .put("name", name).put("timesort", ts).put("modulename", "assign").put("instance", id * 10).put("course", course)

    private fun state(
        deadlines: List<JSONObject> = emptyList(), overdue: List<JSONObject> = emptyList(), courses: List<JSONObject> = listOf(course()),
    ) =
        File(ctx.filesDir, "state.json").writeText(
            JSONObject().put("courses", JSONArray(courses)).put("deadlines", JSONArray(deadlines))
                .put("overdue", JSONArray(overdue)).toString(),
        )

    private fun prefs(name: String) = ctx.getSharedPreferences(name, Context.MODE_PRIVATE)

    private fun record(
        id: Long, state: String, name: String, handedIn: Long = 0L, due: Long = now + 86400, cutoff: Long = 0L, course: String = "WIA2001",
    ) =
        prefs("work").edit().putString(
            "task:$id",
            JSONObject().put("id", id).put("state", state).put("name", name).put("course", course).put("courseid", 152)
                .put("due", due).put("handedIn", handedIn).put("cutoff", cutoff).toString(),
        ).commit()

    private fun marks(open: Boolean = true, vararg items: JSONObject, courseId: Long = 152) = prefs("marks").edit().putString(
        "c:$courseId", JSONObject().put("asOf", at1410).put("open", open).put("items", JSONArray(items.toList())).toString(),
    ).commit()

    private val at1410 = LocalDateTime.of(2026, 12, 22, 14, 10).atZone(zone()).toEpochSecond()

    private fun item(name: String, mark: String, feedback: String = "", module: String = "assign", percent: String = "") =
        JSONObject().put("name", name).put("type", "mod").put("module", module).put("mark", mark).put("max", 100.0)
            .put("feedback", feedback).put("percent", percent)

    private fun all(v: View): List<View> = listOf(v) + ((v as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { all(g.getChildAt(it)) } } ?: emptyList())

    private fun page(courseId: Long = 0L): View {
        val intent = Intent(ctx, CoursesActivity::class.java).putExtra(CoursesActivity.EXTRA_CODE, "WIA2001")
            .putExtra(CoursesActivity.EXTRA_ID, courseId)
        val a = Robolectric.buildActivity(CoursesActivity::class.java, intent).setup().get()
        shadowOf(Looper.getMainLooper()).idle()
        return a.window.decorView
    }

    private fun words(v: View) = all(v).filterIsInstance<TextView>().map { it.text.toString() }
    private fun said(v: View) = all(v).mapNotNull { it.contentDescription?.toString() }
    private fun row(v: View, starts: String) = all(v).single { it.contentDescription?.startsWith(starts) == true }

    @Test fun dueRowsSayWhatTheAppKnows() {
        val extension = now + 2 * 86400
        state(
            deadlines = listOf(
                event(1, "Essay", now + 3 * 86400), event(2, "Report", now + 4 * 86400),
                // a quiz with the same id as a draft assignment is not that draft
                event(8, "Quiz 2", now + 5 * 86400).put("modulename", "quiz").put("instance", 10),
            ),
            overdue = listOf(event(3, "Old lab", now - 3600), event(4, "Shut lab", now - 3600)),
        )
        prefs("work").edit().putLong("draft:10", now).putLong("draft:20", at1410).commit()
        record(3, "late", "Old lab")
        prefs("work").edit().putString("task:3", Work.record(ctx, 3)!!.put("extension", extension).toString()).commit()
        record(4, "closed", "Shut lab")
        record(5, "submitted", "Given in", handedIn = at1410 - 300)
        record(6, "attempted", "Quiz 1")
        record(7, "submitted", "Long ago", due = now - 8 * 86400)

        val page = page()
        val rows = said(page)
        assertTrue(rows.toString(), rows.any { it.startsWith("Essay, Due in ") && it.endsWith(", Draft at " + hhmm(now)) })
        assertTrue(rows.any { it.startsWith("Report, Due in ") && it.endsWith(", Draft at 22 Dec, 14:10") })
        assertTrue(rows.any { it.startsWith("Quiz 2, Due in ") && "Draft" !in it })
        assertTrue("Old lab, Extended to " + fmtTime(extension) in rows)
        assertTrue("Given in, Submitted 22 Dec, 14:05" in rows)
        assertTrue("Quiz 1, Attempted" in rows)
        assertFalse(rows.any { it.startsWith("Shut lab") || it.startsWith("Long ago") })
    }

    @Test fun workIsMatchedByCourseIdNotByTheShortName() {
        // the code is only in the full name
        val mine = course().put("shortname", "Web programming").put("fullname", "WIA2001 WEB PROGRAMMING")
        state(
            courses = listOf(mine),
            deadlines = listOf(event(1, "Essay", now + 86400, mine), event(2, "Not mine", now + 86400, course().put("id", 999))),
            overdue = listOf(event(3, "Old lab", now - 3600, mine)),
        )
        record(5, "submitted", "Given in", course = "Web programming")
        val rows = said(page())
        assertTrue(rows.toString(), rows.any { it.startsWith("Essay, ") })
        assertTrue("Old lab, Late" in rows)
        assertTrue("Given in, Submitted" in rows)
        assertFalse(rows.any { it.startsWith("Not mine") })
    }

    @Test fun aRetakenCourseOpensTheOneYouPicked() {
        state(courses = listOf(course().put("id", 100), course()))
        marks(true, item("Old test", "10.00"), courseId = 100)
        marks(true, item("New test", "20.00"))
        assertTrue(said(page(152)).any { it.startsWith("New test") })
        assertFalse(said(page(152)).any { it.startsWith("Old test") })
        assertTrue(said(page(100)).any { it.startsWith("Old test") })

        val list = Robolectric.buildActivity(CoursesActivity::class.java).setup().get()
        shadowOf(Looper.getMainLooper()).idle()
        val opened = all(list.window.decorView).filter { it.contentDescription?.startsWith("WIA2001, ") == true }.map {
            it.performClick()
            shadowOf(list).nextStartedActivity.getLongExtra(CoursesActivity.EXTRA_ID, 0L)
        }
        assertEquals(setOf(100L, 152L), opened.toSet())
    }

    @Test fun marksShowWithTheirAgeAndFeedbackOnATap() {
        state()
        marks(true, item("Test 1", "87.65", "<p>Well&nbsp;done.</p><p>Cite more.</p>"), item("Test 2", ""))
        val page = page()
        assertTrue("Marks" in words(page))
        assertTrue("as of 22 Dec, 14:10" in words(page))
        assertEquals("Test 2, No mark shown yet", row(page, "Test 2").contentDescription)
        assertFalse(row(page, "Test 2").hasOnClickListeners())
        val first = row(page, "Test 1")
        assertEquals("Test 1, 87.65 out of 100, tap for feedback", first.contentDescription)
        assertTrue("87.65 out of 100 · Feedback" in words(page))
        ShadowAlertDialog.reset()
        first.performClick()
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals("Well done.\nCite more.", shadowOf(ShadowAlertDialog.getLatestAlertDialog()).message.toString())
    }

    @Test fun aClosedGradebookIsNotAvailable() {
        state()
        marks(false, item("Test 1", "87.65", module = "attendance", percent = "92.00 %"))
        val page = page()
        assertTrue("Not available" in words(page))
        assertFalse(words(page).any { "87.65" in it || "Attendance so far" in it })
    }

    @Test fun theAttendanceFigureComesOnlyFromAnAttendanceItemWithAMark() {
        state()
        marks(true, item("Test 1", "87.65", percent = "87.65 %"))
        assertFalse(words(page()).any { "Attendance so far" in it })
        marks(true, item("Attendance", "46.00", module = "attendance", percent = "92.00 %"))
        assertTrue("Attendance so far 92%, from Spectrum's marks" in words(page()))
    }

    @Test fun noMarksSectionWithoutTheFunctionOrBeforeAFirstRead() {
        state()
        assertFalse("Marks" in words(page()))
        marks(true, item("Test 1", "87.65"))
        offer()
        assertFalse("Marks" in words(page()))
    }

    @Test fun openingThePageAsksSpectrumNothing() {
        state(deadlines = listOf(event(1, "Essay", now + 3600)), overdue = listOf(event(2, "Old lab", now - 3600)))
        marks(true, item("Test 1", "87.65", "ok"))
        page()
        Thread.sleep(500)   // anything sent from a thread of its own would have arrived
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(emptyList<String>(), calls.toList())
    }
}
