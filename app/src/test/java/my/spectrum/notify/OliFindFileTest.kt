package my.spectrum.notify

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File

/** R8: Oli finds a file in the saved course materials. */
class OliFindFileTest : AppFixture() {
    private val now = System.currentTimeMillis() / 1000

    private fun f(n: String, ageDays: Int) = JSONObject().put("n", n).put("u", "https://moodle.example.edu/pluginfile.php/$n").put("m", "application/pdf")
        .put("s", 1000).put("t", now - ageDays * 86400L)
    private fun m(page: String, name: String, mod: String, vararg files: JSONObject) =
        JSONObject().put("sec", page.hashCode()).put("sn", page).put("n", name).put("mod", mod).put("u", "https://moodle.example.edu/mod/$mod/view.php?id=1")
            .put("f", JSONArray(files.toList()))
    private fun course(id: Long, code: String, name: String) = JSONObject().put("id", id).put("shortname", code).put("fullname", "$code $name")

    @Before fun materials() {
        val st = JSONObject().put("cal", JSONArray())
            .put("courses", JSONArray(listOf(course(153, "WIX1002", "FUNDAMENTALS OF PROGRAMMING"), course(154, "WIA2010", "HUMAN COMPUTER INTERACTION"),
                course(155, "WIX1003", "COMPUTER SYSTEMS AND ORGANIZATION"))))
            .put("materials", JSONObject()
                .put("153", JSONArray(listOf(
                    m("Week 5", "Lab 5 files", "folder", f("Lab 5 brief.pdf", 10), f("Lab 5 walkthrough (slides).pptx", 10)),
                    m("Week 3", "Lecture 3", "resource", f("L3 Arrays and loops.pptx", 2)),
                    m("Week 1", "Lecture 1", "resource", f("L1 Introduction.pptx", 40)))))
                .put("154", JSONArray(listOf(m("Week 5", "Tutorial 5", "resource", f("Tut5 Personas.docx", 3))))))
        File(ctx.filesDir, "state.json").writeText(st.toString())
        DataStamp.resetForTest()
    }

    private fun ask(q: String) = Assistant.answer(ctx, q)
    private fun buttons(q: String) = ask(q).actions.map { it.label }

    @Test fun findsTheLabBrief() {
        val r = ask("find the lab 5 brief")
        assertTrue(r.text, r.text.startsWith("Found in WIX1002, Week 5"))
        assertEquals("Open Lab 5 brief.pdf", r.actions.first().label)
        assertTrue(r.actions.last().label, r.actions.last().label == "Search all files")
    }

    @Test fun aFileInAFolderIsFound() = assertTrue(buttons("where is the walkthrough slides").first().startsWith("Open Lab 5 walkthrough"))

    @Test fun aCourseNamedNarrowsIt() {
        val r = ask("slides for week 3 fop")
        assertEquals("Open L3 Arrays and loops.pptx", r.actions.first().label)
        assertEquals("All WIX1002 materials", r.actions.last().label)
    }

    @Test fun latestSlidesAreNewestFirst() = assertTrue(ask("latest slides for fop").text, ask("latest slides for fop").text.startsWith("Newest in WIX1002: L3 Arrays and loops.pptx"))

    @Test fun thisWeekOnlyTheNewOnes() {
        val labels = buttons("what did the lecturer upload for hci this week")
        assertTrue(labels.toString(), labels.first().startsWith("Open Tut5 Personas.docx"))
    }

    @Test fun aCourseWithNoMaterials() {
        val r = ask("notes for cso")
        assertTrue(r.text, "WIX1003" in r.text || r.actions.any { "WIX1003" in it.label })
    }

    @Test fun aNameWithNoMatch() {
        val r = ask("find the quantum physics notes")
        assertTrue(r.text, r.text.startsWith("I couldn't find \"quantum physics\""))
    }

    @Test fun appQuestionsAreLeftAlone() {
        assertNull(Assistant.fileAsk(ctx, "find my next class"))
        assertNull(Assistant.fileAsk(ctx, "where is FSKTM"))
        assertNull(Assistant.fileAsk(ctx, "open my deadlines"))
    }

    @Test fun theAiToolSearchesToo() {
        val t = AiTools.find("search_materials")!!.handler(ctx, JSONObject().put("query", "lab 5 brief")).text
        assertTrue(t, "Lab 5 brief.pdf" in t)
    }
}
