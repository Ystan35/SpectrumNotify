package my.spectrum.notify

import android.app.Activity
import android.app.AlertDialog
import android.appwidget.AppWidgetManager
import android.content.Context
import android.content.DialogInterface
import android.content.Intent
import android.os.Bundle
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.TextView
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.robolectric.Robolectric
import org.robolectric.Shadows.shadowOf
import org.robolectric.shadows.ShadowAlertDialog
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale

/** Change room: yours for a date beats yours for every week, which beats the UM timetable's and the old typed one. */
class RoomTest : AppFixture() {
    // not in the bundled UM list, so the room is the one the class was saved with whatever weekday [day] is
    private val code = "WIA3000"
    private val start get() = at(12, 0).toEpochSecond()
    private val nextWeek get() = at(12, 0).plusWeeks(1).toEpochSecond()

    @After fun closeDialogs() = ShadowAlertDialog.reset()

    private fun aClass(room: String = "MM4") = umClass(code, SlotKind.TUTORIAL, 12 * 60, 13 * 60, room = room)
    private fun venue(ts: Long = start) = Timetable.venueAt(ctx, code, ts)
    private fun set(room: String?, everyWeek: Boolean = false, ts: Long = start) = Timetable.setRoom(ctx, code, ts, room, everyWeek)
    private fun key(ts: Long = start) = Timetable.modeKeyAt(ctx, code, ts)
    private fun mine(ts: Long = start) = Timetable.yourRoom(ctx, key(ts), localDt(ts).toLocalDate())
    private fun mode(ts: Long = start) = Timetable.classMode(ctx, key(ts), localDt(ts).toLocalDate())

    @Test fun aDateBeatsEveryWeekWhichBeatsTheUmRoom() {
        aClass()
        assertEquals("MM4", venue())
        set("DK2", everyWeek = true)
        assertEquals("DK2", venue())
        assertEquals("DK2", venue(nextWeek))
        set("DK5")
        assertEquals("DK5", venue())
        assertEquals("one date does not leak", "DK2", venue(nextWeek))
        set(null)
        assertEquals("MM4", venue())
        assertEquals("MM4", venue(nextWeek))
    }

    @Test fun yoursBeatsTheOldTypedRoomAndClearingBringsItBack() {
        Timetable.saveManual(ctx, "own", code, "", listOf(wd), 12 * 60, 13 * 60, SlotKind.CLASS, "")
        Timetable.setLocation(ctx, code, "room:OLD")
        assertEquals("OLD", venue())
        set("DK2", everyWeek = true)
        assertEquals("DK2", venue())
        set("", everyWeek = true)
        assertEquals("OLD", venue())
    }

    @Test fun emptyTextClearsOnlyTheChosenScope() {
        aClass()
        set("DK2", everyWeek = true)
        set("DK5")
        set("")
        assertEquals("DK2", venue())
        set("DK5")
        set("", everyWeek = true)
        assertEquals("DK5", venue())
        assertEquals("MM4", venue(nextWeek))
    }

    @Test fun everyWeekIsNotHiddenByThisDatesOwnRoom() {
        aClass()
        set("DK5")
        set("DK2", everyWeek = true)
        assertEquals("DK2", venue())
    }

    @Test fun theTextIsOneLineOfAtMostSixtyCharacters() {
        aClass()
        set("  DK\n 2 ")
        assertEquals("DK 2", venue())
        set("x".repeat(70))
        assertEquals("x".repeat(60), venue())
    }

    @Test fun yoursStaysWhenTheUmRoomChanges() {
        aClass()
        set("DK2", everyWeek = true)
        aClass(room = "MM9")
        assertEquals("DK2", venue())
        assertEquals("MM9", Timetable.listedRoom(ctx, code, start, Timetable.slotAt(ctx, code, start)))
        aClass(room = "ONLINE")
        assertEquals("DK2", venue())
    }

    @Test fun aRoomForAnOnlineDateMakesThatDateInPersonAndUndoPutsBothBack() {
        aClass()
        Timetable.setClassMode(ctx, key(), day, "online")
        val undo = set("DK2")
        assertEquals("DK2", venue())
        assertEquals("inperson", mode())
        assertEquals("", mode(nextWeek))
        undo()
        assertEquals("Online", venue())
        assertEquals("", mine())
    }

    @Test fun aRoomEveryWeekForAnOnlineCourseMakesEveryWeekInPerson() {
        aClass()
        Timetable.setCourseMode(ctx, code, "online")
        val undo = set("DK2", everyWeek = true)
        assertEquals("DK2", venue())
        assertEquals("DK2", venue(nextWeek))
        undo()
        assertEquals("Online", venue())
        assertEquals("Online", venue(nextWeek))
        assertEquals("", mode(nextWeek))
    }

    @Test fun aRoomWhereTheUmListSaysOnline() {
        aClass(room = "ONLINE")
        assertEquals("Online", venue())
        set("DK2")
        assertEquals("DK2", venue())
        assertEquals("inperson", mode())
        assertEquals("Online", venue(nextWeek))
    }

    @Test fun aClassNotOnYourTimetable() {
        assertEquals("", venue())
        set("DK2")
        assertEquals("DK2", venue())
        assertEquals("DK2", Timetable.roomAt(ctx, code, start))
        assertEquals("", venue(nextWeek))
    }

    @Test fun theAlertOliAndTheWidgetSayTheNewRoom() {
        aClass()
        session(code, 12 * 60, 60)
        set("DK2")
        Timetable.changed(ctx)

        val r = Assistant.answer(ctx, "Where is the location of $code classes if conducted as physical classes?")
        assertTrue(r.text, "is in DK2" in r.text)
        val offer = OliOffers.candidates(ctx, start - 600).single { it.kind == OliOffers.Kind.CLASS_SOON }
        assertTrue(offer.text, "in DK2" in offer.text)
        val sent = text(sendAt(at(11, 55)))
        assertTrue(sent, "Upcoming class" in sent && "DK2" in sent)

        ctx.getSharedPreferences("login_state", Context.MODE_PRIVATE).edit().putBoolean("hasToken", true).commit()
        val mgr = AppWidgetManager.getInstance(ctx)
        val id = shadowOf(mgr).createWidget(NextClassWidget::class.java, R.layout.widget_scene)
        mgr.updateAppWidgetOptions(id, Bundle().apply {
            putInt(AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH, 250)
            putInt(AppWidgetManager.OPTION_APPWIDGET_MIN_HEIGHT, 180)
        })
        AppWidgets.drawAll(ctx)
        assertTrue(shadowOf(mgr).getViewFor(id).findViewById<TextView>(R.id.w_sub).text.endsWith("· DK2"))
    }

    @Test fun yourRoomsTravelInTheBackup() {
        aClass()
        set("DK2", everyWeek = true)
        set("DK5")
        val plan = SettingsBackup.read(SettingsBackup.export(ctx))
        // one key is left out on purpose: the fixture's own address, and a file may set only UM's
        assertEquals(plan.rejected.toString(), mapOf("settings" to setOf("site")), plan.rejected.filterValues { it.isNotEmpty() })
        assertEquals(plan.rejected.toString(), 1, plan.skipped)
        ctx.getSharedPreferences("timetable", Context.MODE_PRIVATE).edit().clear().commit()
        SettingsBackup.apply(ctx, plan)
        assertEquals("DK5", venue())
        assertEquals("DK2", venue(nextWeek))
    }

    @Test fun datedRoomsOlderThanSixtyDaysAreDropped() {
        fun ago(days: Long) = LocalDate.now(zone()).minusDays(days).atTime(12, 0).atZone(zone()).toEpochSecond()
        set("OLD", ts = ago(70))
        set("NEW", ts = ago(50))
        set("EVERY", everyWeek = true, ts = ago(77))
        Timetable.dropOldRooms(ctx)
        val keys = ctx.getSharedPreferences("timetable", Context.MODE_PRIVATE).all.filterKeys { it.startsWith("croom:") }.values.toSet()
        assertEquals(setOf<Any?>("NEW", "EVERY"), keys)
    }

    private fun all(v: View): List<View> = listOf(v) + if (v is ViewGroup) (0 until v.childCount).flatMap { all(v.getChildAt(it)) } else emptyList()
    private fun words(d: AlertDialog) = all(d.window!!.decorView).filterIsInstance<TextView>().map { it.text.toString() }
    private fun idle() = shadowOf(Looper.getMainLooper()).idle()

    private val umGrp get() = "cat-$code-TUT-6-0"

    /** The room box (found by [hint]) holding [shown]: types [text] (null = leaves it) and saves. A UM class's box is the
     *  Room row of Class settings; your own entry's note and the days are in Edit class. */
    private fun editClass(text: String?, shown: String, grp: String = umGrp, hint: String = "Room, e.g. DK2", days: List<Int> = emptyList()) {
        Ui.setup(ctx)
        if (grp == umGrp && days.isEmpty()) {
            val page = Robolectric.buildActivity(ClassSettingsActivity::class.java, ClassSettingsActivity.intent(ctx, code)).setup().get()
            all(page.window.decorView).single { it.contentDescription?.startsWith("Room, ") == true }.performClick()
            idle()
            val d = ShadowAlertDialog.getLatestAlertDialog()
            val box = all(d.window!!.decorView).filterIsInstance<EditText>().single()
            assertEquals(shown, box.text.toString())
            if (text == null) d.getButton(AlertDialog.BUTTON_NEGATIVE).performClick()
            else { box.setText(text); d.getButton(AlertDialog.BUTTON_POSITIVE).performClick() }
            idle()
            return
        }
        val i = Intent(ctx, TimetableEditActivity::class.java).putExtra(TimetableEditActivity.EXTRA_GRP, grp)
        val a = Robolectric.buildActivity(TimetableEditActivity::class.java, i).setup().get()
        fun texts() = all(a.window.decorView).filterIsInstance<TextView>()
        if (grp != umGrp) {
            val box = texts().filterIsInstance<EditText>().single { it.hint?.toString() == hint }
            assertEquals(shown, box.text.toString())
            if (text != null) box.setText(text)
        }
        // the day chips are redrawn on each tap
        for (d in days) texts().single { it.text.toString() == Timetable.DAYS[d - 1] }.performClick()
        texts().single { it.text.toString() == "Save" }.performClick()
        idle()
    }

    @Test fun aRoomTypedInEditClassIsYourRoomForEveryWeek() {
        aClass()
        editClass(null, shown = "MM4")
        assertEquals("nothing typed, nothing of yours", "", mine())
        editClass("DK2", shown = "MM4")
        assertEquals("DK2", venue())
        assertEquals("DK2", venue(nextWeek))
        assertEquals("the UM room is kept", "MM4", Timetable.listedRoom(ctx, code, start, Timetable.slotAt(ctx, code, start)))
        editClass("", shown = "DK2")
        assertEquals("MM4", venue())
        assertEquals("MM4", venue(nextWeek))
    }

    @Test fun aRoomTypedInEditClassMakesAnOnlineClassInPerson() {
        aClass(room = "ONLINE")
        editClass("DK2", shown = "")
        assertEquals("DK2", venue())
        assertEquals("DK2", venue(nextWeek))
        assertEquals("inperson", mode(nextWeek))
    }

    @Test fun yourRoomFollowsTheClassToAnotherDay() {
        aClass()
        set("DK2", everyWeek = true)
        val other = wd % 7 + 1
        editClass(null, shown = "DK2", days = listOf(other, wd))
        val slot = Timetable.manualGroup(ctx, umGrp).single()
        assertEquals(other, slot.day)
        assertEquals("DK2", Timetable.roomOf(ctx, slot))
    }

    @Test fun yourOwnClassKeepsItsRoomOrNoteAsTyped() {
        Timetable.saveManual(ctx, "own", code, "", listOf(wd), 12 * 60, 13 * 60, SlotKind.CLASS, "Hall 3")
        editClass("bring laptop", shown = "Hall 3", grp = "own", hint = "Hall 3, bring laptop")
        assertEquals("bring laptop", Timetable.manualGroup(ctx, "own").single().note)
        assertEquals("", mine())
    }

    @Test fun theEditorSavesForThisDateAndOffersUndo() {
        Ui.setup(ctx)
        aClass()
        val a = Robolectric.buildActivity(Activity::class.java).setup().get()
        fun open(): AlertDialog { a.editRoom(code, start) {}; idle(); return ShadowAlertDialog.getLatestAlertDialog() }
        fun field(d: AlertDialog) = all(d.window!!.decorView).filterIsInstance<EditText>().single()
        val on = day.format(DateTimeFormatter.ofPattern("EEE d MMM", Locale.ENGLISH))

        val d = open()
        assertEquals("Room for $code", shadowOf(d).title.toString())
        assertEquals("MM4", field(d).text.toString())
        assertTrue(words(d).toString(), words(d).containsAll(listOf("This class only\n$on", "Every week", "UM timetable: MM4")))
        assertEquals("nothing of yours yet", View.GONE, d.getButton(DialogInterface.BUTTON_NEUTRAL).visibility)
        field(d).setText("DK2")
        d.getButton(DialogInterface.BUTTON_POSITIVE).performClick(); idle()
        assertEquals("DK2", venue())
        assertEquals("MM4", venue(nextWeek))
        val bar = a.findViewById<FrameLayout>(android.R.id.content).findViewWithTag<ViewGroup>("undoBar")
        assertEquals("$code is in DK2 on $on", (bar.getChildAt(0) as TextView).text.toString())

        val again = open()
        val back = again.getButton(DialogInterface.BUTTON_NEUTRAL)
        assertEquals("Use the UM timetable's room", back.text.toString())
        back.performClick(); idle()
        assertEquals("MM4", venue())
        assertEquals("", mine())
    }

    @Test fun backToTheUmRoomGivesAnOnlineClassItsOnlineBack() {
        aClass()
        val date = localDt(start).toLocalDate()
        for (everyWeek in listOf(false, true)) {
            val scope = date.takeUnless { everyWeek }
            Timetable.setClassMode(ctx, key(), scope, "online")
            set("DK2", everyWeek)
            assertEquals("inperson", mode())
            set("", everyWeek)
            assertEquals("online", mode())
            set("DK2", everyWeek)
            set(null)
            assertEquals("online", mode())
            Timetable.setClassMode(ctx, key(), scope, "")
        }
    }

    @Test fun inPersonChosenByHandStaysWhenTheRoomGoesBack() {
        aClass()
        Timetable.setClassMode(ctx, key(), null, "online")
        set("DK2", everyWeek = true)
        Timetable.setClassMode(ctx, key(), null, "")
        Timetable.setClassMode(ctx, key(), null, "inperson")
        set(null)
        assertEquals("inperson", mode())
    }
}
