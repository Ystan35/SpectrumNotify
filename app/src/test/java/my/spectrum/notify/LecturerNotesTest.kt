package my.spectrum.notify

import android.app.Activity
import android.content.ComponentName
import android.content.Intent
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.Button
import android.widget.EditText
import android.widget.TextView
import my.spectrum.notify.NoteReader.Kind
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.robolectric.Robolectric
import org.robolectric.Shadows.shadowOf

/** The "Lecturers' notes" page and the three ways in. */
class LecturerNotesTest : AppFixture() {
    private val now = System.currentTimeMillis() / 1000
    private val address = "https://moodle.example.edu/mod/forum/discuss.php?d="

    @Before fun setUp() {
        ctx.getSharedPreferences("login_state", 0).edit().putBoolean("hasToken", true).commit()
        Notes.reader = { text, _ ->
            NoteReader.Reading(listOf(NoteReader.Finding(Kind.TEST, day.plusDays(3), null, "", 9 * 60, null, "Test 2", "Room 1", text)), false)
        }
        LecturerNotesActivity.background = { it() }
        shadowOf(ctx.packageManager).addActivityIfNotPresent(ComponentName(ctx, LecturerNotesActivity::class.java))
        Ui.setup(ctx)
    }

    @After fun tidy() {
        Notes.reader = NoteReader::read
        LecturerNotesActivity.background = { Thread(it).start() }
    }

    private fun keep(course: Long, code: String, id: String, text: String, posted: Long = now - 3600, posts: Boolean = true) {
        val st = State(ctx)
        val fetched = Notes.Fetched().also {
            it.sources.add(Notes.Source("ann:$id", "Post $id", "$address$id", posted, text, own = "Post $id"))
            it.posts = posts
        }
        Notes.keep(ctx, st, Prefs(ctx), course, code, fetched, now)
        st.save()
    }

    private fun two() {
        keep(1L, "ABC1001", "1", "Test 2 is coming. Join at https://meet.example.com/abc-def", now - 86400)
        keep(2L, "ABC2002", "2", "Another test")
    }

    private fun idle() = shadowOf(Looper.getMainLooper()).idle()
    private fun all(v: View): List<View> = listOf(v) + ((v as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { all(g.getChildAt(it)) } }.orEmpty())
    private fun views(a: Activity) = all(a.window.decorView)
    private fun shown(v: View): Boolean = v.visibility == View.VISIBLE && ((v.parent as? View)?.let { shown(it) } ?: true)
    private fun texts(a: Activity) = views(a).filterIsInstance<TextView>().filter { shown(it) }.map { it.text.toString() }
    private fun heads(a: Activity) = views(a).filter { it.tag == "noteHead" }
    private fun tap(a: Activity, text: String) {
        views(a).filterIsInstance<TextView>().first { it.text.toString() == text && shown(it) }.performClick(); idle()
    }
    private fun open(course: String = ""): LecturerNotesActivity =
        Robolectric.buildActivity(LecturerNotesActivity::class.java, LecturerNotesActivity.intent(ctx, course)).setup().get().also { idle() }

    private fun info(v: View) = AccessibilityNodeInfo.obtain().also { v.onInitializeAccessibilityNodeInfo(it) }

    @Test fun newestFirstWithAChipForEachCourse() {
        two()
        val a = open()
        assertEquals(2, heads(a).size)
        assertTrue(texts(a).indexOf("Post 2") < texts(a).indexOf("Post 1"))
        assertTrue(texts(a).containsAll(listOf("All", "ABC1001", "ABC2002", "Waiting for your answer")))
        tap(a, "ABC1001")
        assertEquals(1, heads(a).size)
        assertTrue("Post 1" in texts(a) && "Post 2" !in texts(a))
        tap(a, "All")
        assertEquals(2, heads(a).size)
        assertEquals(1, heads(open("ABC2002")).size)
    }

    @Test fun aCardOpensInPlaceAndNeverShowsAnAddress() {
        two()
        val a = open("ABC1001")
        val head = heads(a).single()
        assertEquals(Button::class.java.name, info(head).className)
        assertTrue(info(head).actionList.contains(AccessibilityNodeInfo.AccessibilityAction.ACTION_EXPAND))
        assertFalse("Open on Spectrum" in texts(a))
        head.performClick(); idle()
        assertTrue(info(head).actionList.contains(AccessibilityNodeInfo.AccessibilityAction.ACTION_COLLAPSE))
        val said = texts(a)
        assertTrue(said.toString(), said.containsAll(listOf("The app understood", "Open on Spectrum", "Test 2 is coming. Join at (link)")))
        assertFalse(views(a).any { "http" in ((it as? TextView)?.text ?: "") || "http" in (it.contentDescription ?: "") })
        head.performClick(); idle()
        assertFalse("Open on Spectrum" in texts(a))
    }

    @Test fun bareAddressesAreHiddenAndOrdinaryWordsAreNot() {
        for (address in listOf("meet.google.com", "padlet.com", "Zoom.us", "youtu.be", "spectrum.um.edu.my", "forms.gle", "bit.ly",
            "padlet.com/abc", "https://example.org/x")) {
            assertEquals(address, "Go to (link).", LecturerNotesActivity.clean("Go to $address."))
        }
        for (words in listOf("Read notes.pdf and Lab1.docx", "Class at 8.30am or 2.00pm.", "Bring a pen, e.g. blue, i.e. not red",
            "ABC1001 and WIA2001.Test 2", "See you in class.My office is DK1.", "Mail lecturer@um.edu.my", "Use Node.js and ASP.NET", "Version 2.0.1")) {
            assertEquals(words, LecturerNotesActivity.clean(words))
        }
    }

    @Test fun anAnswerToAnEarlierVersionIsWordedSo() {
        keep(1L, "ABC1001", "1", "Test is at nine", now - 86400)
        Notes.use(ctx, Notes.open(ctx, now).single(), Notes.open(ctx, now).single().items)
        keep(1L, "ABC1001", "1", "Test is at ten", now - 60)
        Prefs(ctx).readNotes = false
        val said = texts(open())
        assertTrue(said.toString(), said.any { it.startsWith("You used an earlier version on ") })
    }

    @Test fun theFirstVersionOfAnEditedNoteCanBeOpened() {
        keep(1L, "ABC1001", "1", "Test is at nine", now - 86400)
        keep(1L, "ABC1001", "1", "Test is at ten", now - 60)
        val a = open()
        assertTrue("Edited by the lecturer · see the first version" in texts(a))
        heads(a).single().performClick(); idle()
        assertFalse("Test is at nine" in texts(a))
        tap(a, "See the first version")
        assertTrue(texts(a).toString(), "Test is at nine" in texts(a))
    }

    @Test fun theEmptyPageSaysSoAndTheSwitchOffIsSaid() {
        assertTrue(texts(open()).any { it.startsWith("No notes yet.") })
        keep(1L, "ABC1001", "1", "Test")
        Prefs(ctx).readNotes = false
        val said = texts(open())
        assertTrue(said.any { it.startsWith("Reading lecturers' notes is off") })
        assertTrue("Post 1" in said)
    }

    private fun startedNotes(from: Activity): Intent {
        val i = shadowOf(from).nextStartedActivity
        assertEquals(LecturerNotesActivity::class.java.name, i.component?.className)
        return i
    }

    @Test fun theHomeCardLinksToAllNotes() {
        val a = Robolectric.buildActivity(Activity::class.java).setup().get()
        val note = Notes.Note(1L, "ABC1001", "Post", "u", "text", emptyList(), true)
        val card = NoteCard(a, {}, NoteCalls(open = { _, _ -> listOf(note) }, isRead = { true }))
        card.show(true, null)
        all(card.box).filterIsInstance<TextView>().first { it.text.toString() == "See all notes" }.performClick()
        startedNotes(a)
    }

    @Test fun theCoursesSettingsPageOpensThemForThatCourse() {
        umClass("ABC1001", SlotKind.LECTURE, 9 * 60, 10 * 60)
        val a = Robolectric.buildActivity(ClassSettingsActivity::class.java, ClassSettingsActivity.intent(ctx, "ABC1001")).setup().get()
        idle()
        views(a).first { it.tag == "classRow" && it.contentDescription.startsWith("Lecturers' notes") }.performClick()
        assertEquals("ABC1001", startedNotes(a).getStringExtra("course"))
    }

    @Test fun settingsHasTheRowAndTheSearchFindsIt() {
        Prefs(ctx).readNotes = false
        val a = Robolectric.buildActivity(SettingsActivity::class.java).setup().get()
        views(a).first { it.contentDescription?.startsWith("See lecturers' notes") == true }.performClick()
        startedNotes(a)
        val box = a.window.decorView.findViewWithTag<EditText>("guide:settingsSearch")
        val results = (box.parent as ViewGroup).let { it.getChildAt(it.indexOfChild(box) + 1) }
        box.setText("see lecturers")
        assertTrue(all(results).filterIsInstance<TextView>().any { it.text.toString() == "Classes" })
    }
}
