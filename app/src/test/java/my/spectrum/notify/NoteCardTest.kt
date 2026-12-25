package my.spectrum.notify

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.CheckBox
import android.widget.FrameLayout
import android.widget.ScrollView
import android.widget.TextView
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.robolectric.Robolectric
import org.robolectric.Shadows.shadowOf
import org.robolectric.shadows.ShadowAlertDialog
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale

/** The question about a lecturer's note: Home's card, the sheet, Undo, the revision offer. [Notes] is stood in for. */
class NoteCardTest : AppFixture() {
    private val today = LocalDate.now(zone())
    private val address = "https://moodle.example.edu/course/view.php?id=1"
    private var open = listOf<Notes.Note>()
    private var slots = listOf<Pair<LocalDate, Int>>()
    private val log = ArrayList<String>()
    private lateinit var a: Activity
    private lateinit var card: NoteCard

    private val calls = NoteCalls(
        open = { _, _ -> open },
        use = { _, n, ticked ->
            val before = open
            log.add("use ${n.course} ${ticked.map { it.id }}")
            open = open - n
            val undo: () -> Unit = { log.add("undo use ${n.course}"); open = before }
            undo
        },
        dismiss = { _, n ->
            val before = open
            log.add("dismiss ${n.course}")
            open = open - n
            val undo: () -> Unit = { log.add("undo dismiss ${n.course}"); open = before }
            undo
        },
        revision = { _, _, _ -> slots },
        addRevision = { _, i, picked ->
            log.add("revise ${i.id} ${picked.map { it.second }}")
            val undo: () -> Unit = { log.add("undo revise ${i.id}") }
            undo
        },
    )

    @Before fun screen() {
        Ui.setup(ctx)
        a = Robolectric.buildActivity(Activity::class.java).setup().get()
        make()
    }

    @After fun close() {
        ShadowAlertDialog.reset()
        Ui.fontScale = 1f
    }

    private fun make() {
        card = NoteCard(a, { card.show(true, null) }, calls)
        a.setContentView(card.box)
    }

    private fun item(
        id: String, kind: NoteReader.Kind, date: LocalDate, mode: String = "", now: String = "", title: String = "",
        start: Int? = null, place: String = "", course: String = "WIX1001",
    ) = Notes.Item(id, 1L, course, NoteReader.Finding(kind, date, true, mode, start, null, title, place, "Said about $id."),
        now, 0L, "Mode of classes", address)

    private fun note(vararg items: Notes.Item, course: String = "WIX1001", courseId: Long = 1L, unread: Boolean = false) =
        Notes.Note(courseId, course, "Mode of classes", address, "Lecture: recorded videos\nSee you", items.toList(), unread)

    private val lectureToday get() = item("a", NoteReader.Kind.CLASS, today, "recorded", "Online")
    private val lecture get() = item("b", NoteReader.Kind.CLASS, day, "recorded", "Online")
    private val test get() = item("c", NoteReader.Kind.TEST, day.plusDays(7), title = "Test 2", start = 8 * 60, place = "Hall 1")

    private fun all(v: View): List<View> = listOf(v) + if (v is ViewGroup) (0 until v.childCount).flatMap { all(v.getChildAt(it)) } else emptyList()
    private fun texts(v: View) = all(v).filterIsInstance<TextView>().map { it.text.toString() }
    private fun sheet(): AlertDialog = ShadowAlertDialog.getLatestAlertDialog()
    private fun views(d: AlertDialog) = all(d.window!!.decorView)
    private fun said(d: AlertDialog) = texts(d.window!!.decorView)
    private fun boxes(d: AlertDialog) = views(d).filterIsInstance<CheckBox>()
    private fun button(v: View, label: String) = all(v).filterIsInstance<TextView>().first { it.text.toString() == label }
    private fun press(d: AlertDialog, label: String) { button(d.window!!.decorView, label).performClick(); idle() }
    private fun idle() = shadowOf(Looper.getMainLooper()).idle()
    private fun bar() = a.findViewById<FrameLayout>(android.R.id.content).findViewWithTag<ViewGroup>("undoBar")
    private fun undo() { button(bar(), "UNDO").performClick(); idle() }
    private fun on(d: LocalDate) = d.format(DateTimeFormatter.ofPattern("EEE d MMM", Locale.ENGLISH))

    private fun review(vararg notes: Notes.Note): AlertDialog {
        open = notes.toList()
        card.show(true, null)
        button(card.box, "Review").performClick()
        idle()
        return sheet()
    }

    @Test fun theCardShowsOnlyWhileThereIsSomethingToAnswer() {
        card.show(true, null)
        assertEquals(0, card.box.childCount)
        open = listOf(note(lecture, test, unread = true))
        card.show(false, null)   // logged out, or the first check still running
        assertEquals(0, card.box.childCount)
        card.show(true, null)
        assertEquals(
            listOf("WIX1001: note from your lecturer", "1 class change, 1 test\nNot all of it could be read", "Review", "See all notes"),
            texts(card.box),
        )
        assertEquals("Review. WIX1001: note from your lecturer", button(card.box, "Review").contentDescription)
        open = emptyList()
        card.show(true, null)
        assertEquals(0, card.box.childCount)
    }

    @Test fun notesNotReadYetAreReadFirstAndTheCardNeverAppearsUnderYourFinger() {
        var read = false
        val jobs = ArrayList<() -> Unit>()
        card = NoteCard(a, {}, NoteCalls(open = { _, _ -> open }, isRead = { read }, read = { read = true }, background = { jobs.add(it) }))
        open = listOf(note(lecture))
        card.show(true, null)
        card.show(true, null)
        assertEquals(1, jobs.size)
        assertEquals(0, card.box.childCount)
        card.touched()
        jobs.removeAt(0)()
        idle()
        assertEquals(0, card.box.childCount)
        card.show(true, null)   // the next redraw
        assertTrue(card.box.childCount > 0)

        read = false
        open = emptyList()
        card.show(true, null)
        jobs.removeAt(0)()   // not touched: drawn at once
        idle()
        assertEquals(0, card.box.childCount)
    }

    @Test fun aChangeToAnEventOfYoursSaysWhatItWas() {
        val moved = "Test 2: 14:00 → 08:00"
        val row = boxes(review(note(test.copy(replaces = 1L, moved = moved)))).single()
        assertEquals(moved, row.text.toString().lines()[1])
    }

    @Test fun severalCoursesShareOneCardWithALineEach() {
        open = listOf(note(lecture), note(item("z", NoteReader.Kind.EXAM, day, title = "Final exam", course = "WIA2001"),
            course = "WIA2001", courseId = 2L))
        card.show(true, null)
        assertEquals(listOf("Notes from 2 courses", "WIX1001: 1 class change", "WIA2001: 1 exam", "Review", "See all notes"), texts(card.box))
    }

    @Test fun rowsAreInDateOrderAndTodaysClassIsLeftUnticked() {
        val d = review(note(test, lecture, lectureToday))
        val rows = boxes(d)
        assertEquals(listOf(false, true, true), rows.map { it.isChecked })
        assertEquals("Today, ${on(today)} · Lecture\nOnline → Recorded\n“Said about a.”", rows[0].text.toString())
        assertEquals("${on(day)} · Lecture\nOnline → Recorded\n“Said about b.”", rows[1].text.toString())
        assertEquals(
            "${on(day.plusDays(7))}, 08:00 · Test 2\nRemind me 1 day and 2 hours before\nPlace: Hall 1\n“Said about c.”",
            rows[2].text.toString(),
        )
        assertEquals("${on(day)}, Lecture. Online, changes to recorded. Your lecturer wrote: Said about b.", rows[1].contentDescription)
        assertTrue(rows.all { it.minimumHeight >= a.dp(48) })
    }

    @Test fun theLineSaysWhatTheAppShowsNow() {
        val d = review(note(
            item("room", NoteReader.Kind.CLASS, day, "recorded", "MM4"),
            item("unknown", NoteReader.Kind.CLASS, day.plusDays(2), "none", ""),
        ))
        assertEquals(listOf("In person (MM4) → Recorded", "No class"), boxes(d).map { it.text.toString().lines()[1] })
        assertTrue(boxes(d)[0].contentDescription.contains("In person, MM4, changes to recorded"))
    }

    @Test fun useTakesTheTickedRowsAndUndoBringsTheCardBack() {
        val d = review(note(lectureToday, lecture))
        boxes(d)[0].performClick()
        boxes(d)[1].performClick()
        press(d, "Use these")
        assertFalse(d.isShowing)
        assertEquals(listOf("use WIX1001 [a]"), log)
        assertEquals(0, card.box.childCount)
        assertEquals("Used: 1 class change", (bar().getChildAt(0) as TextView).text.toString())
        undo()
        assertEquals("undo use WIX1001", log.last())
        assertTrue("WIX1001: note from your lecturer" in texts(card.box))
    }

    @Test fun whereTwoNotesDisagreeTheNewerOneWins() {
        val newer = note(item("new", NoteReader.Kind.CLASS, day, "online", "MM4"))
        val older = note(item("old", NoteReader.Kind.CLASS, day, "recorded", "MM4"))
        val d = review(newer, older)   // newest first, as Notes.open gives them
        assertEquals(listOf(true, false), boxes(d).map { it.isChecked })
        boxes(d)[1].performClick()
        press(d, "Use these")
        assertEquals(listOf("use WIX1001 [old]", "use WIX1001 [new]"), log)
    }

    @Test fun useNeedsATick() {
        val d = review(note(lectureToday))
        val use = button(d.window!!.decorView, "Use these")
        assertFalse(use.isEnabled)
        boxes(d).single().performClick()
        assertTrue(use.isEnabled)
    }

    @Test fun dontUseChangesNothingAndCanBeUndone() {
        val d = review(note(lecture))
        press(d, "Don't use")
        assertEquals(listOf("dismiss WIX1001"), log)
        assertEquals(0, card.box.childCount)
        undo()
        assertEquals("undo dismiss WIX1001", log.last())
        assertTrue(card.box.childCount > 0)
    }

    @Test fun whatWasNotUnderstoodCanBeReadInFull() {
        val d = review(note(unread = true))
        assertTrue("The app could not read all of this note" in said(d))
        assertTrue(boxes(d).isEmpty())
        assertFalse("Use these" in said(d))
        assertTrue("Dismiss" in said(d))
        views(d).first { it.tag == "sheetRow" }.performClick()
        idle()
        assertTrue(d.isShowing)   // the ticks stay as they were underneath
        assertTrue(said(sheet()).toString(), "Lecture: recorded videos\nSee you" in said(sheet()))
        assertTrue("Open on Spectrum" in said(sheet()))
    }

    @Test fun afterATestRevisionIsOfferedAndOneUndoTakesBothBack() {
        slots = listOf(day.plusDays(4) to 20 * 60, day.plusDays(5) to 20 * 60)
        press(review(note(test)), "Use these")
        val plan = sheet()
        assertTrue("Plan revision for Test 2?" in said(plan))
        assertEquals(listOf("${on(day.plusDays(4))} · 20:00–21:00", "${on(day.plusDays(5))} · 20:00–21:00"),
            boxes(plan).map { it.text.toString() })
        assertTrue(boxes(plan).none { it.isChecked })
        assertFalse(button(plan.window!!.decorView, "Add").isEnabled)
        boxes(plan)[1].performClick()
        press(plan, "Add")
        assertEquals(listOf("use WIX1001 [c]", "revise c [1200]"), log)
        assertEquals("Note used, 1 revision hour added", (bar().getChildAt(0) as TextView).text.toString())
        undo()
        assertEquals(listOf("undo revise c", "undo use WIX1001"), log.takeLast(2))
    }

    @Test fun noThanksKeepsTheTestAndStillOffersUndo() {
        slots = listOf(day.plusDays(4) to 20 * 60)
        press(review(note(test)), "Use these")
        press(sheet(), "No thanks")
        assertEquals(listOf("use WIX1001 [c]"), log)
        assertEquals("Used: 1 test", (bar().getChildAt(0) as TextView).text.toString())
    }

    @Test fun theNotificationOpensThatCoursesSheetOnce() {
        open = listOf(note(lecture), note(item("z", NoteReader.Kind.CLASS, day, "online", course = "WIA2001"),
            course = "WIA2001", courseId = 2L))
        val intent = Intent().putExtra(MainActivity.EXTRA_NOTE, 2L)
        card.show(false, intent)   // still loading: kept for later
        assertTrue(intent.hasExtra(MainActivity.EXTRA_NOTE))
        card.show(true, intent)
        idle()
        assertTrue("WIA2001: note from your lecturer" in said(sheet()))
        assertEquals(1, boxes(sheet()).size)
        assertFalse(intent.hasExtra(MainActivity.EXTRA_NOTE))
    }

    @Test fun theTipShowsTheFirstTimeOnly() {
        val tip = "The app reads class notes on your phone. Check the lecturer's words before you rely on it."
        assertTrue(tip in said(review(note(lecture))))
        button(card.box, "Review").performClick()
        idle()
        assertFalse(tip in said(sheet()))
    }

    @Test fun rowsAreGroupedByCourseAndTheButtonsStayBelowTheScroll() {
        val other = item("z", NoteReader.Kind.EXAM, day.plusDays(1), title = "Final exam", course = "WIA2001")
        open = listOf(note(lecture), note(other, course = "WIA2001", courseId = 2L))
        card.show(true, null)
        button(card.box, "Review").performClick()
        idle()
        val said = said(sheet())
        assertTrue(said.indexOf("WIX1001") < said.indexOf("WIA2001"))
        assertTrue(boxes(sheet()).none { "WIA2001" in it.text.toString() || "WIX1001" in it.text.toString() })
        assertTrue(boxes(sheet())[1].text.toString().contains("All day: remind me the day before at 09:00 and on the day at 07:00"))
        var up: Any? = button(sheet().window!!.decorView, "Use these").parent
        while (up is View) { assertFalse(up is ScrollView); up = up.parent }
    }

    @Test fun eachNoteCarriesItsOwnWarningWithTheSentences() {
        fun general(text: String, vararg unclear: String) =
            Notes.Note(1L, "WIX1001", "General", address, "General\n$text", emptyList(), unclear.isNotEmpty(), unclear.toList())
        val d = review(general("Welcome to the course", ), general("Talks start later on", "Talks start in Week 13."))
        val words = said(d)
        val second = words.indexOf("General · Talks start later on")
        assertTrue(words.toString(), words.indexOf("General · Welcome to the course") in 0 until second)
        assertTrue(second < words.indexOf("The app could not read all of this note"))
        assertTrue("Not sure about: “Talks start in Week 13.”" in words)
    }

    @Test fun largeTextGrowsTheRows() {
        val normal = boxes(review(note(lecture))).single().textSize
        Prefs(ctx).textScale = 2
        Ui.setup(a)
        make()
        assertEquals(normal * 1.4f, boxes(review(note(lecture))).single().textSize, 0.5f)
    }
}
