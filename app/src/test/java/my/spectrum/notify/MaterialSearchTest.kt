package my.spectrum.notify

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** R7: searching the saved course materials. */
class MaterialSearchTest {
    private fun file(n: String, t: Long = 0) = JSONObject().put("n", n).put("u", "https://s/f/$n").put("m", "application/pdf").put("s", 1000).put("t", t)
    private fun item(page: String, name: String, mod: String, vararg files: JSONObject) =
        JSONObject().put("sec", page.hashCode()).put("sn", page).put("n", name).put("mod", mod).put("u", "https://s/mod/$name").put("f", JSONArray(files.toList()))

    private val fop = MaterialSearch.entriesOf(1, "WIX1002", JSONArray(listOf(
        item("Week 5", "Lab 5 files", "folder", file("Lab 5 brief.pdf", 100), file("Lab 5 walkthrough (slides).pptx", 200)),
        item("Week 5", "Lab 5 submission: loops and arrays", "assign"),
        item("Week 3", "Lecture 3", "resource", file("L-1002-3 Arrays.ppt", 50)),
        item("Week 4", "Recording", "url"),
    )))
    private val hci = MaterialSearch.entriesOf(2, "WIA2010", JSONArray(listOf(item("Week 5", "Tutorial 5", "resource", file("Tut5_Personas.docx")))))

    private fun names(q: String, e: List<MaterialSearch.Entry> = fop + hci) = MaterialSearch.search(e, q).map { it.entry.name }

    @Test fun wordsMatchTheStartOfWordsInAnyOrder() {
        assertEquals(setOf("Lab 5 brief.pdf", "Lab 5 walkthrough (slides).pptx", "Lab 5 files", "Lab 5 submission: loops and arrays"), names("lab 5").toSet())
        assertEquals(listOf("Lab 5 brief.pdf"), names("brief lab"))
    }

    @Test fun lettersAndDigitsSplit() = assertEquals(listOf("Tut5_Personas.docx"), names("tut 5 personas"))
    @Test fun thePageNameCounts() = assertTrue("L-1002-3 Arrays.ppt" in names("week 3"))
    @Test fun aFileInAFolderIsFoundByTheFolderName() = assertTrue("Lab 5 brief.pdf" in names("files brief"))
    @Test fun middleOfAWordDoesNotMatch() = assertEquals(emptyList<String>(), names("rays"))
    @Test fun noMatch() = assertEquals(emptyList<String>(), names("quantum"))
    @Test fun aCourseWithNoMaterialsFindsNothing() = assertEquals(emptyList<String>(), names("lab", emptyList()))

    @Test fun nameMatchesComeBeforePageMatches() {
        val n = names("arrays")
        assertEquals("L-1002-3 Arrays.ppt", n.first())
    }

    @Test fun marksTheMatchedWords() {
        val h = MaterialSearch.search(fop, "lab 5").first { it.entry.name == "Lab 5 brief.pdf" }
        assertEquals(listOf(0..2, 4..4), h.marks)
    }

    @Test fun summary() = assertEquals("2 matches in 2 courses", MaterialSearch.summary(MaterialSearch.search(fop + hci, "week 5 tut")
        .let { it + MaterialSearch.search(fop, "brief") }))

    // names saved before 0.40.0 still hold HTML entities ("&amp;" showed in the list)
    @Test fun htmlEntitiesAreShownAsText() {
        val e = MaterialSearch.entriesOf(3, "EMT", JSONArray(listOf(item("Week 1", "Student List &amp; Lab Grouping", "page"))))
        assertEquals("Student List & Lab Grouping", e.single().name)
    }

    // sort by: name, type, course, size (folders leave their files to be listed one by one)
    @Test fun sortByName() = assertEquals(listOf("L-1002-3 Arrays.ppt", "Lab 5 brief.pdf", "Lab 5 submission: loops and arrays", "Lab 5 walkthrough (slides).pptx", "Recording", "Tut5_Personas.docx"),
        MaterialSearch.sorted(fop + hci, MaterialSearch.Sort.NAME).single().second.map { it.name })

    @Test fun sortByTypeGroupsInAFixedOrder() = assertEquals(listOf("PDF", "Slides", "Word", "Links", "Assignments"),
        MaterialSearch.sorted(fop + hci, MaterialSearch.Sort.TYPE).map { it.first })

    @Test fun sortByCourse() = assertEquals(listOf("WIA2010", "WIX1002"), MaterialSearch.sorted(fop + hci, MaterialSearch.Sort.COURSE).map { it.first })

    @Test fun sortBySizeLargestFirst() {
        val e = MaterialSearch.entriesOf(4, "X", JSONArray(listOf(item("W", "a", "resource", file("small.pdf").put("s", 10)),
            item("W", "b", "resource", file("big.pdf").put("s", 5000)), item("W", "c", "url"))))
        assertEquals(listOf("big.pdf", "small.pdf", "c"), MaterialSearch.sorted(e, MaterialSearch.Sort.SIZE).single().second.map { it.name })
    }

    // the Type filter: each type with its count, in the same order as the Type headings (folders not counted)
    @Test fun typeCountsForTheFilter() {
        val c = MaterialSearch.typeCounts(fop + hci)
        assertEquals(listOf("PDF", "Slides", "Word", "Links", "Assignments"), c.map { it.first })
        assertEquals(c.sumOf { it.second }, MaterialSearch.sorted(fop + hci, MaterialSearch.Sort.NAME).single().second.size)
    }
}
