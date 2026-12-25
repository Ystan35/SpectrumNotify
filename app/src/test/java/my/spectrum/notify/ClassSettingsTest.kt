package my.spectrum.notify

import android.app.AlertDialog
import android.content.DialogInterface
import android.content.Intent
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.Switch
import android.widget.TextView
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.robolectric.Robolectric
import org.robolectric.Shadows.shadowOf
import org.robolectric.shadows.ShadowAlertDialog

/** The one page for a course's class settings. */
class ClassSettingsTest : AppFixture() {
    private val code = "WIA2001"

    @After fun closeDialogs() = ShadowAlertDialog.reset()

    private fun both() {
        umClass(code, SlotKind.LECTURE, 9 * 60, 10 * 60, room = "DK1")
        umClass(code, SlotKind.TUTORIAL, 12 * 60, 13 * 60, room = "MM4")
    }

    private fun idle() = shadowOf(Looper.getMainLooper()).idle()
    private fun all(v: View): List<View> = listOf(v) + ((v as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { all(g.getChildAt(it)) } }.orEmpty())

    private fun open(kind: SlotKind? = null): ClassSettingsActivity {
        Ui.setup(ctx)
        return Robolectric.buildActivity(ClassSettingsActivity::class.java, ClassSettingsActivity.intent(ctx, code, kind)).setup().get()
            .also { idle() }
    }

    private fun views(a: android.app.Activity) = all(a.window.decorView)
    private fun said(a: android.app.Activity) = views(a).filter { it.tag == "classRow" }.map { it.contentDescription.toString() }
    private fun switch(a: android.app.Activity, name: String) = views(a).filterIsInstance<Switch>().single { it.text.startsWith(name) }
    private fun tap(a: android.app.Activity, text: String) {
        views(a).filterIsInstance<TextView>().first { it.text.toString() == text }.performClick(); idle()
    }
    private fun latest() = ShadowAlertDialog.getLatestAlertDialog()
    private fun choose(row: Int) {
        shadowOf(latest()).let { latest().listView.performItemClick(null, row, row.toLong()) }; idle()
    }

    @Test fun lectureAndTutorialShowTheirOwnValues() {
        both()
        val a = open()
        assertTrue(said(a).toString(), said(a).any { it.startsWith("Room, DK1") })
        tap(a, "Tutorial")
        assertTrue(said(a).toString(), said(a).any { it.startsWith("Room, MM4") })
        assertFalse(said(a).any { it.startsWith("Room, DK1") })
        assertTrue(said(open(SlotKind.TUTORIAL)).any { it.startsWith("Room, MM4") })
    }

    @Test fun aTutorialReminderLeavesTheLectureAlone() {
        both()
        val a = open(SlotKind.TUTORIAL)
        views(a).first { it.contentDescription?.startsWith("Before class") == true }.performClick()
        choose(1 + ClassRemind.CHOICES.indexOf(30))
        assertEquals(30, ClassRemind.lead(ctx, code, SlotKind.TUTORIAL))
        assertEquals(ClassRemind.FIRST, ClassRemind.lead(ctx, code, SlotKind.LECTURE))
        assertTrue("Before class, 30 min, Changed by you" in said(a))
        assertTrue("Before class, 10 min, Same as default" in said(open(SlotKind.LECTURE)))
    }

    @Test fun backToDefaultClearsOneKindAndUndoBringsItBack() {
        both()
        val tut = Timetable.all(ctx).single { it.kind == SlotKind.TUTORIAL }
        val lec = Timetable.all(ctx).single { it.kind == SlotKind.LECTURE }
        ClassRemind.setLead(ctx, code, SlotKind.TUTORIAL, 30)
        ClassRemind.setLead(ctx, code, SlotKind.LECTURE, 5)
        Timetable.setClassMode(ctx, tut.key, null, "online")
        Timetable.setClassMode(ctx, lec.key, null, "online")
        Timetable.setMeetingLink(ctx, code, "https://meet.example.edu/t", "tut")
        assertEquals(5, ClassSettingsActivity.changes(ctx, code))
        val a = open(SlotKind.TUTORIAL)
        tap(a, "Back to default")
        latest().getButton(DialogInterface.BUTTON_POSITIVE).performClick(); idle()
        assertEquals(2, ClassSettingsActivity.changes(ctx, code))
        assertEquals(5, ClassRemind.lead(ctx, code, SlotKind.LECTURE))
        assertEquals("no class is deleted", 2, Timetable.all(ctx).size)
        views(a).first { it.contentDescription?.startsWith("Undo: ") == true }.performClick(); idle()
        assertEquals(5, ClassSettingsActivity.changes(ctx, code))
        assertEquals("https://meet.example.edu/t", Timetable.meetingLinkOf(ctx, code, false))
    }

    @Test fun resettingALabKeepsTheLinkItSharesWithTheLecture() {
        umClass(code, SlotKind.LECTURE, 600, 660)
        umClass(code, SlotKind.LAB, 840, 900)
        Timetable.setMeetingLink(ctx, code, "https://meet.example.edu/all", "")
        ClassRemind.setLead(ctx, code, SlotKind.LAB, 30)
        val a = open(SlotKind.LAB)
        tap(a, "Back to default")
        latest().getButton(DialogInterface.BUTTON_POSITIVE).performClick(); idle()
        assertEquals(ClassRemind.FIRST, ClassRemind.lead(ctx, code, SlotKind.LAB))
        assertEquals("https://meet.example.edu/all", Timetable.meetingLinkOf(ctx, code, true))
    }

    @Test fun resettingALectureKeepsTheLinkALabUses() {
        both()
        umClass(code, SlotKind.LAB, 840, 900)
        Timetable.setMeetingLink(ctx, code, "https://meet.example.edu/all", "")
        Timetable.setMeetingLink(ctx, code, "https://meet.example.edu/lec", "lec")
        val a = open(SlotKind.LECTURE)
        tap(a, "Back to default")
        latest().getButton(DialogInterface.BUTTON_POSITIVE).performClick(); idle()
        val s = ctx.getSharedPreferences("timetable", 0)
        assertEquals("https://meet.example.edu/all", s.getString("mlink:$code", ""))
        assertFalse(s.contains("mlink:$code:lec"))
    }

    @Test fun choicesSavedBeforeShowAsTheyWere() {
        both()
        val tut = Timetable.all(ctx).single { it.kind == SlotKind.TUTORIAL }
        // the stored keys of earlier versions
        ctx.getSharedPreferences("timetable", 0).edit().putString("cmode:${tut.key}", "online").putString("croom:${tut.key}", "DK9")
            .putString("attmode:$code", "manual").putString("mlink:$code", "https://meet.example.edu/all").commit()
        val rows = said(open(SlotKind.TUTORIAL))
        assertTrue(rows.toString(), "Room, DK9, Changed by you" in rows)
        assertTrue("Online or in person, Online, Changed by you" in rows)
        assertTrue("How attendance is taken, Lecturer, Changed by you" in rows)
        assertTrue("Meeting link, Added, Changed by you" in rows)
    }

    @Test fun signByItselfNeedsMarkMePresent() {
        both()
        val a = open()
        assertFalse(switch(a, "Offer Mark me present").isChecked)
        assertFalse(switch(a, "Sign by itself").isEnabled)
        assertFalse(switch(a, "Sign by itself").isChecked)
        assertFalse(Attendance.autoChosen(ctx, code))
    }

    @Test fun theClassSheetOpensThisPage() {
        both()
        ctx.getSharedPreferences("guide", 0).edit().putBoolean("done", true).commit()
        val home = Robolectric.buildActivity(MainActivity::class.java).get()
        ShadowAlertDialog.reset()
        val start = at(12, 0).toEpochSecond()
        home.courseSheet(Checker.ClassItem("Tutorial", code, "$code WEB", start, start + 3600, "",
            "https://moodle.example.edu/course/view.php?id=152", false, courseId = 152L, code = code, attUrl = ""))
        val d: AlertDialog = latest()
        all(d.window!!.decorView).filter { it.tag == "sheetRow" }
            .single { row -> all(row).filterIsInstance<TextView>().any { it.text == "Class settings" } }.performClick()
        var next: Intent? = shadowOf(home).nextStartedActivity
        while (next != null && next.component?.className != ClassSettingsActivity::class.java.name) next = shadowOf(home).nextStartedActivity
        assertEquals(ClassSettingsActivity::class.java.name, next?.component?.className)
        assertEquals("TUTORIAL", next?.getStringExtra("kind"))
    }
}
