package my.spectrum.notify

import android.app.Activity
import android.app.AlertDialog
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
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

/** The class sheet and the deadline sheet: which rows show, no web address on either, the pencils, and scrolling. */
class SheetRowsTest : AppFixture() {
    private val home by lazy { Robolectric.buildActivity(MainActivity::class.java).get() }
    private val meet = "https://meet.google.com/abc-defg-hij"
    private val page = "https://moodle.example.edu/mod/attendance/view.php?id=1"

    @Before fun aClass() {
        Ui.setup(ctx)
        // a lab: the UM list has none for this course, so the room stays the saved MM4 whatever weekday tomorrow is
        umClass("WIA2001", SlotKind.LAB, 600, 660)
    }

    @After fun closeSheets() = ShadowAlertDialog.reset()

    private fun all(v: View): List<View> = listOf(v) + if (v is ViewGroup) (0 until v.childCount).flatMap { all(v.getChildAt(it)) } else emptyList()
    private fun views(d: AlertDialog) = all(d.window!!.decorView)
    private fun rows(d: AlertDialog) = views(d).filter { it.tag == "sheetRow" }
        .map { row -> all(row).filterIsInstance<TextView>().joinToString(" | ") { it.text.toString() } }
    private fun said(d: AlertDialog) = views(d).flatMap { listOfNotNull((it as? TextView)?.text, it.contentDescription) }.map { it.toString() }
    private fun press(d: AlertDialog, label: String) = views(d).first { it.contentDescription?.toString() == label }.performClick()
    private fun latest() = ShadowAlertDialog.getLatestAlertDialog()
    private fun title() = shadowOf(latest()).title.toString()

    private fun classSheet(link: String, mode: String): AlertDialog {
        val start = at(10, 0).toEpochSecond()
        Timetable.setClassMode(ctx, Timetable.modeKeyAt(ctx, "WIA2001", start), day, mode)
        home.courseSheet(Checker.ClassItem("Lecture", "WIA2001", "WIA2001 WEB PROGRAMMING", start, start + 3600, link,
            "https://moodle.example.edu/course/view.php?id=152", false, courseId = 152L, code = "WIA2001", attUrl = page))
        return latest()
    }

    private val last = listOf("Class settings | Time, room, reminders, attendance", "Notification pages")
    private val attendance = "Attendance | See and submit it here"
    private val room = "Change room | MM4"

    @Test fun anOnlineClassWithALink() {
        val d = classSheet(meet, "online")
        assertEquals(listOf("Join class | Google Meet", attendance, "Course page", "Mark in person | This week only", room) + last, rows(d))
        assertFalse(said(d).toString(), said(d).any { "http" in it })
    }

    @Test fun anOnlineClassWithoutALinkOffersToAddOne() {
        val d = classSheet("", "online")
        assertEquals(listOf("Add meeting link", attendance, "Course page", "Mark in person | This week only", room) + last, rows(d))
        assertFalse(said(d).contains("Change meeting link"))
        views(d).first { it.tag == "sheetRow" }.performClick()
        assertFalse(d.isShowing)
        assertEquals("Meeting link for WIA2001", title())
    }

    @Test fun anInPersonClass() {
        val d = classSheet("", "inperson")
        assertEquals(listOf("Add meeting link", attendance, "Course page", "Mark online | This week only", room) + last, rows(d))
    }

    @Test fun attendanceTakenByTheLecturerOnlySaysSo() {
        Timetable.setAttMode(ctx, "WIA2001", "manual")
        val d = classSheet(meet, "online")
        val row = views(d).filter { it.tag == "sheetRow" }[1]
        assertEquals("Attendance | Taken in class by the lecturer", rows(d)[1])
        assertFalse(row.hasOnClickListeners())
        assertFalse(said(d).contains("Change attendance page"))
    }

    @Test fun eachPencilOpensItsOwnEditor() {
        val first = classSheet(meet, "online")
        press(first, "Change meeting link")
        assertFalse(first.isShowing)
        assertEquals("Meeting link for WIA2001", title())
        press(classSheet(meet, "online"), "Change attendance page")
        assertEquals("Attendance for WIA2001", title())
    }

    @Test fun aRowAndItsPencilShareOneFrameAndTwoFramesNeverTouch() {
        val d = classSheet(meet, "online")
        val frames = views(d).filter { it.tag == "sheetRow" }.map { it.parent as LinearLayout }
        assertEquals(listOf(true, true, false, false, false, false, false), frames.map { it.background != null })
        assertEquals("Change meeting link", frames[0].getChildAt(frames[0].childCount - 1).contentDescription)
        assertEquals("Change attendance page", frames[1].getChildAt(frames[1].childCount - 1).contentDescription)
        val gap = (frames[0].layoutParams as LinearLayout.LayoutParams).bottomMargin +
            (frames[1].layoutParams as LinearLayout.LayoutParams).topMargin
        assertEquals(frames[0].context.dp(8), gap)
    }

    @Test fun theDeadlineSheetShowsNoAddressEither() {
        val a = Robolectric.buildActivity(Activity::class.java).setup().get()
        val due = Checker.DueItem("Essay", "WIA2001", at(23, 59).toEpochSecond(), "https://moodle.example.edu/mod/assign/view.php?id=9", mod = "assign")
        val d = a.showDueSheet(due) {}
        assertEquals(listOf("Submit files", "View task", "Mark as done", "Hide this (wrong?)"), rows(d).map { it.substringBefore(" | ") })
        assertEquals("View task | Opens the Spectrum page", rows(d)[1])
        assertFalse(said(d).toString(), said(d).any { "http" in it })
    }

    @Test fun theMeetingAppIsNamedElseTheHost() {
        assertEquals("Google Meet", meetingName(meet))
        assertEquals("Microsoft Teams", meetingName("https://teams.microsoft.com/l/meetup-join/19"))
        assertEquals("Zoom", meetingName("https://um-edu.zoom.us/j/123"))
        assertEquals("class.example.org", meetingName("https://class.example.org/room/7"))
    }

    @Test fun aLongSheetStopsShortOfTheScreenAndScrolls() {
        val a = Robolectric.buildActivity(Activity::class.java).setup().get()
        val col = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL }
        repeat(40) { col.sheetRow(R.drawable.ic_check, "Row $it") {} }
        val d = a.showSheet(col)
        val box = col.parent as ScrollView
        box.measure(View.MeasureSpec.makeMeasureSpec(1000, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(100_000, View.MeasureSpec.AT_MOST))
        val cap = (a.resources.displayMetrics.heightPixels * 0.85f).toInt()
        assertEquals(cap, box.measuredHeight)
        assertTrue(col.measuredHeight > cap)
        assertEquals(a.resources.displayMetrics.widthPixels - a.dp(24), d.window!!.attributes.width)
        assertEquals(a.dp(12), d.window!!.attributes.y)
    }
}
