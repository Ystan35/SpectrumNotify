package my.spectrum.notify

import android.content.Intent
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test
import org.robolectric.Robolectric
import java.io.File

/** The data layer reads and writes less, and answers as before. */
class DataCostTest : AppFixture() {
    @Test fun theBundledCalendarIsBuiltOnce() = assertSame(AcademicCalendar.bundled(), AcademicCalendar.bundled())

    private val file get() = File(ctx.filesDir, "state.json")

    /** Sessions, a remembered class, courses, pages and Occs: something for every reader to read. */
    private fun fill() {
        session("ABC1001", 600, 60, "Attendance OCC2")
        val st = State(ctx)
        st.j.put("courses", JSONArray().put(JSONObject().put("id", 152).put("shortname", "ABC1001").put("fullname", "ABC1001 MADE UP")))
        st.j.put("tt_auto", JSONArray().put(JSONObject().put("key", "ABC1001|1|480|540").put("course", "ABC1001").put("day", 1)
            .put("start", 480).put("end", 540).put("kind", "lecture").put("seen", System.currentTimeMillis() / 1000)))
        st.j.put("my_groups", JSONObject().put("ABC1001", JSONArray().put("occ2")))
        st.j.put("occ_seen", JSONObject().put("152", JSONArray().put("occ2")))
        st.j.put("sections", JSONObject().put("152", JSONArray().put(JSONObject().put("id", "1").put("name", "Week 1 Occ 2"))))
        st.save()
    }

    @Test fun readersLeaveTheSharedCopyAsItWas() {
        fill()
        val shared = State.readOnly(ctx)
        val before = shared.j.toString()
        val calls = listOf<Pair<String, () -> Any?>>(
            "timetable" to { Timetable.all(ctx) },
            "courses" to { Courses.all(ctx) },
            "alarms" to { Scheduler.scheduleAll(ctx) },
            "predicted Occ" to { Groups.predictedOcc(ctx) },
            "learned Occs" to { Groups.learnedPerCourse(ctx) },
            "pages" to { Sections.known(ctx, 152) },
            "page summary" to { Sections.summary(ctx, 152) },
            "pages screen" to {
                Robolectric.buildActivity(SectionsActivity::class.java, Intent().putExtra(SectionsActivity.EXTRA_ID, 152L)).setup()
            },
        )
        for ((name, call) in calls) {
            DataStamp.resetForTest()
            call()
            assertEquals(name, before, shared.j.toString())
            assertSame(name, shared, State.readOnly(ctx))
        }
        assertEquals("2", Groups.predictedOcc(ctx)["ABC1001"])
    }

    @Test fun aSaveIsSeenThoughSizeAndTimeStayTheSame() {
        file.writeText(JSONObject().put("k", "a").toString())
        val time = file.lastModified()
        assertEquals("a", State.readOnly(ctx).j.getString("k"))
        State(ctx).also { it.j.put("k", "b") }.save()
        file.setLastModified(time)
        assertEquals("b", State.readOnly(ctx).j.getString("k"))
    }

    @Test fun thePredictedOccIsWorkedOutOnceUntilTheDataChanges() {
        fill()
        val first = Groups.predictedOcc(ctx)
        assertSame(first, Groups.predictedOcc(ctx))
        session("ABC1002", 700, 60, "Attendance OCC3")
        assertEquals("3", Groups.predictedOcc(ctx)["ABC1002"])
    }

    @Test fun aCoursesLinksAreParsedOnceAndTheSameOneIsPicked() {
        fun link(url: String, label: String, token: String) =
            JSONObject().put("url", url).put("label", label).put("ts", 1).put("tokens", JSONArray().put(token))
        file.writeText(JSONObject().put("links", JSONObject().put("152", JSONArray()
            .put(link("https://teams.microsoft.com/l/meetup-join/a", "Tutorial", "occ1"))
            .put(link("https://teams.microsoft.com/l/meetup-join/b", "Lecture", "occ2")))).toString())
        assertSame(State.readOnly(ctx).links, State.readOnly(ctx).links)
        assertEquals("https://teams.microsoft.com/l/meetup-join/b", Links.linksForCourse(ctx, "ABC1001", 152, setOf("occ2")).first)
    }

    @Test fun anUnchangedStateIsNotWrittenAgain() {
        State(ctx).also { it.j.put("k", "a") }.save()
        file.setLastModified(1_000_000L)
        State(ctx).save()
        assertEquals(1_000_000L, file.lastModified())
    }

    @Test fun anotherWritersChangeIsWrittenOverAsBefore() {
        State(ctx).also { it.j.put("k", "a") }.save()
        val mine = State(ctx)
        State(ctx).also { it.j.put("k", "b") }.save()
        mine.save()
        assertEquals("a", State(ctx).j.getString("k"))
    }

    @Test fun aTextThatSaidNothingIsReadAgainOnlyByANewVersionOrAfterAChange() {
        var reads = 0
        val p = Prefs(ctx)
        val st = State(ctx)
        fun keep(text: String) {
            Notes.reader = { _, _ -> reads++; NoteReader.Reading(emptyList(), false) }   // setting it forgets the memory, as a new process does
            val fetched = Notes.Fetched()
            fetched.sources.add(Notes.Source("ann:1", "A post", "", 1_000L, text))
            Notes.keep(ctx, st, p, 152, "ABC1001", fetched, 2_000L)
        }
        try {
            keep("Hello"); keep("Hello")
            assertEquals(1, reads)
            keep("Hello again")
            assertEquals(2, reads)
            p.buildVersionCode += 1
            keep("Hello again")
            assertEquals(3, reads)
        } finally {
            Notes.reader = NoteReader::read
        }
    }

    @Test fun fileKindsAreTheSame() {
        assertEquals(FileKind.SLIDES, FileKind.of("https://x/Week 3.PPTX"))
        assertEquals(FileKind.PDF, FileKind.of("https://x/a", "application/pdf"))
        assertEquals(FileKind.SHEET, FileKind.of("https://x/a", "Marks sheet"))
        assertEquals(null, FileKind.of("https://x/page", "Week 1"))
    }

    @Test fun theCatalogueIsAskedWithTheTagOfTheLastReplyThatParsed() {
        val asked = ArrayList<String?>()
        var body = "not json"
        val http = TinyHttp()
        http.reply("/c") { h -> asked.add(h["if-none-match"]); TinyHttp.Reply("200 OK", body.toByteArray(), "ETag: \"v1\"\r\n") }
        http.start()
        try {
            val url = "http://127.0.0.1:${http.port}/c"
            Catalog.refresh(ctx, url)
            // an old date: parsed, so the tag counts, but never stored over the bundled copy
            body = """{"generatedAt":"2000-01-01","courses":{"ABC1001":{"n":"Made up"}}}"""
            Catalog.refresh(ctx, url)
            Catalog.refresh(ctx, url)
        } finally {
            http.stop()
        }
        assertEquals(listOf(null, null, "\"v1\""), asked)
    }
}
