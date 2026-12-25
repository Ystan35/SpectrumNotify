package my.spectrum.notify

import my.spectrum.notify.NoteReader.Kind
import my.spectrum.notify.Notes.Answer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File

/** The kept copy of lecturers' notes, the one the "Lecturers' notes" page reads. The reader is stood in for. */
class KeptNotesTest : AppFixture() {
    private val code = "ABC1001"
    private val said = HashMap<String, List<NoteReader.Finding>>()
    private val now = System.currentTimeMillis() / 1000
    private val answeredKey get() = ctx.getSharedPreferences("classnotes", 0)

    @Before fun fakeReader() {
        ctx.getSharedPreferences("login_state", 0).edit().putBoolean("hasToken", true).commit()
        Notes.reader = { text, _ -> NoteReader.Reading(said[text.trim()].orEmpty(), "??" in text) }
    }

    @After fun realReader() { Notes.reader = NoteReader::read }

    private fun test2(start: Int = 9 * 60) =
        NoteReader.Finding(Kind.TEST, day.plusDays(3), null, "", start, null, "Test 2", "Room 1", "Test 2 is coming")

    private fun post(id: String, text: String, posted: Long = now - 3600) =
        Notes.Source("ann:$id", "Post $id", "https://moodle.example.edu/mod/forum/discuss.php?d=$id", posted, text, own = "Post $id")

    private fun page(id: String, text: String) =
        Notes.Source("cm:$id", "Page $id", "https://moodle.example.edu/mod/page/view.php?id=$id", 0L, text, own = "Page $id")

    private fun keep(vararg sources: Notes.Source, posts: Boolean = true, at: Long = now, course: Long = 152L) {
        val st = State(ctx)
        val fetched = Notes.Fetched().also { it.sources.addAll(sources); it.posts = posts }
        Notes.keep(ctx, st, Prefs(ctx), course, code, fetched, at)
        st.save()
    }

    private fun history() = Notes.history(ctx, now)
    private fun one() = history().single()
    private fun open() = Notes.open(ctx, now).single()

    @Test fun aNoteStaysAfterItIsAnsweredAndAfterItLeavesTheCard() {
        said["A"] = listOf(test2())
        keep(post("1", "A"))
        assertEquals(Answer.WAITING, one().answer)
        assertTrue(one().rows.toString(), one().rows.single().endsWith("9:00 · Test 2") || one().rows.single().contains("Test 2"))
        Notes.use(ctx, open(), open().items)
        assertTrue(Notes.open(ctx, now).isEmpty())
        val kept = one()
        assertEquals(Answer.USED, kept.answer)
        assertEquals(localDt(now).toLocalDate(), localDt(kept.answered).toLocalDate())
        assertEquals("A", kept.text)
        assertEquals("Post 1", kept.title)
        assertEquals(code, kept.course)
    }

    @Test fun dismissedIsSaidAndUndoTakesTheStateBack() {
        said["A"] = listOf(test2())
        keep(post("1", "A"))
        val undo = Notes.dismiss(ctx, open())
        assertEquals(Answer.DISMISSED, one().answer)
        undo()
        assertEquals(Answer.WAITING, one().answer)
        val back = Notes.use(ctx, open(), open().items)
        assertEquals(Answer.USED, one().answer)
        back()
        assertEquals(Answer.WAITING, one().answer)
    }

    @Test fun usingWithNothingTickedIsADismissal() {
        said["A"] = listOf(test2())
        keep(post("1", "A"))
        Notes.use(ctx, open(), emptyList())
        assertEquals(Answer.DISMISSED, one().answer)
    }

    @Test fun theEveningNoticesUseItIsSaidToo() {
        umClass(code, SlotKind.LECTURE, 10 * 60, 11 * 60)
        said["A"] = listOf(NoteReader.Finding(Kind.CLASS, day, true, "recorded", null, null, "", "", "Recorded"))
        keep(post("1", "A"))
        Notes.useItem(ctx, open().items.single().id, now)
        assertEquals(Answer.USED, one().answer)
    }

    @Test fun anAnswerFromBeforeHasNoDateAndIsNotGuessed() {
        said["A"] = listOf(test2())
        keep(post("1", "A"))
        val id = open().items.single().id
        answeredKey.edit().putString(Notes.key(ctx), org.json.JSONArray(listOf(id)).toString()).commit()
        assertEquals(Answer.ANSWERED, one().answer)
        assertEquals(0L, one().answered)
    }

    @Test fun aNoteWithNothingLeftToAskSaysSo() {
        keep(post("1", "??"))
        File(ctx.filesDir, "state.json").writeText("{}")
        Prefs(ctx).readNotes = false
        assertEquals(Answer.NONE, one().answer)   // the switch is off: kept notes stay readable
    }

    @Test fun anEditedNoteKeepsTheFirstVersion() {
        said["A"] = listOf(test2(14 * 60))
        said["B"] = listOf(test2(8 * 60))
        said["C"] = listOf(test2(10 * 60))
        keep(post("1", "A", posted = now - 7200))
        keep(post("1", "B", posted = now - 3600))
        assertEquals("B", one().text)
        assertEquals(listOf(now - 7200 to "A"), one().earlier)
        keep(post("1", "C", posted = now - 60))
        assertEquals(listOf("A", "B"), one().earlier.map { it.second })
        // many edits: the first one is never dropped
        for (i in 1..9) keep(post("1", "E$i", posted = now - 50 + i))
        assertEquals("A", one().earlier.first().second)
        assertEquals("E9", one().text)
        assertTrue(one().earlier.size <= 5)
    }

    @Test fun anAnswerToTheFirstWordingIsSaidToBeForAnEarlierVersion() {
        said["A"] = listOf(test2(14 * 60))
        said["B"] = listOf(test2(8 * 60))
        keep(post("1", "A", posted = now - 7200))
        Notes.use(ctx, open(), open().items)
        assertFalse(one().earlierAnswer)
        keep(post("1", "B", posted = now - 3600))
        // asked again: waiting, and once it is over only the first version was answered
        assertEquals(Answer.WAITING, one().answer)
        Prefs(ctx).readNotes = false
        assertEquals(Answer.USED, one().answer)
        assertTrue(one().earlierAnswer)
        // the lecturer puts the first wording back: that one you did answer
        keep(post("1", "A", posted = now - 60))
        assertFalse(one().earlierAnswer)
        keep(post("1", "B", posted = now - 30))
        Prefs(ctx).readNotes = true
        val undo = Notes.dismiss(ctx, open())
        assertEquals(Answer.DISMISSED, one().answer)
        assertFalse(one().earlierAnswer)
        undo()
        Prefs(ctx).readNotes = false
        assertEquals(Answer.USED, one().answer)
        assertTrue(one().earlierAnswer)
    }

    @Test fun anOldAnswerWithNoDateToAnEarlierWordingIsSaidSoToo() {
        said["A"] = listOf(test2())
        keep(post("1", "A", posted = now - 7200))
        val id = open().items.single().id
        answeredKey.edit().putString(Notes.key(ctx), org.json.JSONArray(listOf(id)).toString()).commit()
        keep(post("1", "B", posted = now))
        assertEquals(Answer.ANSWERED, one().answer)
        assertTrue(one().earlierAnswer)
    }

    @Test fun anAppThatReadsThePageDifferentlyIsNoEditOfTheLecturers() {
        said["A"] = listOf(test2())
        keep(post("1", "A"))
        val f = File(ctx.filesDir, "notes-kept.json")
        f.writeText(f.readText().replace("\"text\":\"A\"", "\"text\":\"as an older app read it\""))
        keep(post("1", "A"))
        assertEquals("A", one().text)
        assertTrue(one().earlier.isEmpty())
    }

    @Test fun anEditThatSaysNothingAnyMoreIsStillKept() {
        said["A"] = listOf(test2())
        keep(post("1", "A"))
        keep(post("1", "never mind", posted = now))
        assertEquals("never mind", one().text)
        assertEquals("A", one().earlier.single().second)
    }

    @Test fun aPostNoLongerListedIsSaidOnlyAfterAGoodFetch() {
        said["A"] = listOf(test2())
        keep(post("1", "A"))
        keep(posts = false)
        assertEquals("", one().gone)
        keep()
        assertEquals("No longer in the course's latest posts", one().gone)
        keep(post("1", "A"))
        assertEquals("", one().gone)
    }

    @Test fun aPageNoLongerThereIsSaidOfThePageAlsoWhenTheForumFailed() {
        said["P"] = listOf(test2())
        keep(page("5", "P"))
        keep(posts = false)
        assertEquals("No longer on the course page", one().gone)
        assertFalse(one().gone.contains("Deleted"))
    }

    @Test fun whatIsOnlyForAnotherOccNowIsNotCalledGone() {
        said["P"] = listOf(test2())
        keep(page("5", "P"))
        Prefs(ctx).myGroups = "$code:occ2"
        keep(Notes.Source("cm:5", "Page 5", "u", 0L, "P", section = "OCC 3", own = "Page 5"))
        assertEquals("", one().gone)
    }

    @Test fun leavingTheCourseDropsItsNotes() {
        said["A"] = listOf(test2())
        keep(post("1", "A"))
        keep(post("2", "A"), course = 153L)
        State(ctx).also { Notes.prune(ctx, it, setOf(153L)); it.save() }
        assertEquals(listOf(153L), history().map { it.courseId })
    }

    @Test fun logOutAndAnotherAccountDropThem() {
        said["A"] = listOf(test2())
        keep(post("1", "A"))
        Work.forget(ctx)
        assertFalse(File(ctx.filesDir, "notes-kept.json").exists())

        Work.account(ctx, 5L)
        keep(post("1", "A"))
        assertEquals(1, history().size)
        Work.account(ctx, 6L)
        assertFalse(File(ctx.filesDir, "notes-kept.json").exists())
        assertTrue(history().isEmpty())
    }

    @Test fun anotherAccountsFileIsNotRead() {
        Work.account(ctx, 5L)
        said["A"] = listOf(test2())
        keep(post("1", "A"))
        val f = File(ctx.filesDir, "notes-kept.json")
        f.writeText(f.readText().replace("\"owner\":5", "\"owner\":9"))
        File(ctx.filesDir, "state.json").writeText("{}")
        assertTrue(history().isEmpty())
    }

    @Test fun theFirstRunTakesInWhatTheAppHolds() {
        said["A"] = listOf(test2())
        keep(post("1", "A"))
        File(ctx.filesDir, "notes-kept.json").delete()
        assertEquals("A", one().text)
        // and a check does so before it replaces the course's list
        keep(post("2", "A"))
        assertEquals(setOf("Post 1", "Post 2"), history().map { it.title }.toSet())
    }

    @Test fun aBrokenFileIsNoTrouble() {
        said["A"] = listOf(test2())
        val f = File(ctx.filesDir, "notes-kept.json")
        for (junk in listOf("{not json", "[]", "{\"courses\":{\"152\":7}}", "{\"courses\":{\"152\":{\"notes\":[1,\"x\",{}]}}}")) {
            f.writeText(junk)
            history()
            keep(post("1", "A"))
            assertTrue(junk, history().any { it.text == "A" })
        }
    }

    @Test fun aCourseKeepsSixtyNotesAndDropsTheOldest() {
        for (i in 1..70) said["N$i"] = listOf(test2())
        for (i in 1..70) keep(post("$i", "N$i", posted = now - 1000 + i))
        assertEquals(60, history().size)
        assertEquals("N70", history().first().text)
        assertEquals("N11", history().last().text)
    }

    @Test fun nothingIsInTheSettingsBackup() {
        said["Very private words"] = listOf(test2())
        keep(post("1", "Very private words"))
        Notes.use(ctx, open(), open().items)
        val file = SettingsBackup.export(ctx)
        assertFalse(file, "Very private words" in file || "notes-kept" in file || "Post 1" in file)
    }
}
