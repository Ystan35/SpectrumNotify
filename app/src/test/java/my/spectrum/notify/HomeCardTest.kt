package my.spectrum.notify

import android.app.AlertDialog
import android.content.DialogInterface
import android.graphics.Paint
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.robolectric.Robolectric
import org.robolectric.Shadows.shadowOf
import org.robolectric.shadows.ShadowAlertDialog
import java.io.File

/** Home's cards: a button and its pencil in one frame, and the To do card where every deadline has its one place. */
class HomeCardTest : AppFixture() {
    @Before fun loggedIn() {
        Ui.setup(ctx)
        ctx.getSharedPreferences("login_state", 0).edit().putBoolean("hasToken", true).commit()
        Prefs(ctx).lastRun = "checked"
    }

    @After fun closeDialogs() = ShadowAlertDialog.reset()

    private fun all(v: View): List<View> = listOf(v) + if (v is ViewGroup) (0 until v.childCount).flatMap { all(v.getChildAt(it)) } else emptyList()

    private val now get() = System.currentTimeMillis() / 1000

    // not created: onCreate would start the background checks
    private fun home(): MainActivity = Robolectric.buildActivity(MainActivity::class.java).get().also {
        it.p = Prefs(it)
        it.buildUi()
        it.render()
    }

    private fun views(a: MainActivity) = all(a.window.decorView)
    private fun texts(a: MainActivity) = views(a).filterIsInstance<TextView>().map { it.text.toString() }
    private fun boxes(a: MainActivity) = views(a).filterIsInstance<CheckBox>()
    private fun described(a: MainActivity, start: String) = views(a).first { it.contentDescription?.toString()?.startsWith(start) == true }
    private fun idle() = shadowOf(Looper.getMainLooper()).idle()
    private fun undo(a: MainActivity) = views(a).filterIsInstance<TextView>().first { it.text.toString() == "UNDO" }.performClick()
    private fun oli() = Assistant.todoLeft(ctx).text

    private fun task(id: Long, name: String, ts: Long) = JSONObject().put("id", id).put("name", name).put("timesort", ts)
        .put("modulename", "assign").put("course", JSONObject().put("shortname", "WIA1002"))

    private fun state(deadlines: List<JSONObject> = emptyList(), overdue: List<JSONObject> = emptyList()) {
        File(ctx.filesDir, "state.json").writeText(
            JSONObject().put("deadlines", JSONArray(deadlines)).put("overdue", JSONArray(overdue)).toString())
        DataStamp.resetForTest()
    }

    private fun record(id: Long, state: String, name: String, handedIn: Long = 0L) {
        val o = JSONObject().put("id", id).put("state", state).put("name", name).put("course", "WIA1002")
            .put("due", now + 3600).put("handedIn", handedIn)
        ctx.getSharedPreferences("work", 0).edit().putString("task:$id", o.toString()).commit()
    }

    @Test fun aDeadlineHasOnePlaceRightAfterTodayAndBeforeTomorrow() {
        state(listOf(task(1, "Lab report", now + 3600), task(2, "Essay", now + 3 * 86400)))
        val a = home()
        assertEquals(1, texts(a).count { it == "Lab report" })
        assertEquals(1, texts(a).count { it == "Essay" })
        assertEquals(1, boxes(a).size)   // only today's can be ticked here
        assertTrue(texts(a).toString(), "1 left today · 1 later" in texts(a))
        assertTrue("1 thing left to do." in texts(a))
        umClass("WIA2001", SlotKind.LECTURE, 600, 660)
        DataStamp.resetForTest()
        val withClass = texts(home())
        assertTrue(withClass.toString(), withClass.indexOf("To do") in 0 until withClass.indexOf("Tomorrow"))
    }

    @Test fun homeAndOliCountTheSameLateAndSoonAndYourOwn() {
        state(listOf(task(1, "Lab report", now + 3600), task(2, "Essay", now + 3 * 86400)),
            listOf(task(3, "Old lab", now - 3600), task(4, "Shut lab", now - 3600)))
        record(4, "closed", "Shut lab")
        Todo.add(ctx, "buy calculator")
        val a = home()
        assertTrue(texts(a).toString(), "3 left today · 1 later" in texts(a))
        assertEquals(3, boxes(a).size)
        assertFalse("Shut lab" in texts(a))
        assertTrue(texts(a).any { it.endsWith(" · late") })
        assertTrue(oli(), oli().startsWith("3 things to do:"))
        assertTrue(oli(), "Old lab (WIA1002), late" in oli())
    }

    @Test fun aTickStrikesTheRowAndCanBeUndoneOrTakenOff() {
        val due = now + 3600
        state(listOf(task(1, "Lab report", due)))
        val a = home()
        fun done() = Checker.isTaskDone(ctx, "Lab report", 1, due)
        boxes(a).single().performClick()
        assertTrue(done())
        assertTrue(boxes(a).single().isChecked)
        val title = views(a).filterIsInstance<TextView>().first { it.text.toString() == "Lab report" }
        assertTrue(title.paintFlags and Paint.STRIKE_THRU_TEXT_FLAG != 0)
        assertTrue("All done for today" in texts(a))
        assertNotNull(views(a).firstOrNull { it.tag == "todoDone" })
        assertEquals("All done for today.", oli())
        undo(a)
        assertFalse(done())
        assertFalse(boxes(a).single().isChecked)
        boxes(a).single().performClick()
        boxes(a).single().performClick()
        assertFalse(done())
    }

    @Test fun aTickedDeadlineStaysUntilMidnightEvenOnceSpectrumDropsIt() {
        val due = now + 3600
        state(listOf(task(1, "Lab report", due)))
        Checker.setTaskDone(ctx, "Lab report", true, 1, due)
        state()
        assertTrue(boxes(home()).single().isChecked)
        // the same tick made yesterday is no longer shown
        val health = ctx.getSharedPreferences("health", 0)
        val rows = JSONArray(health.getString("doneToday", null)!!)
        rows.getJSONObject(0).put("doneAt", now - 86400)
        health.edit().putString("doneToday", rows.toString()).commit()
        state(listOf(task(1, "Lab report", due)))
        val a = home()
        assertTrue(boxes(a).isEmpty())
        assertTrue("Nothing left today" in texts(a))
    }

    @Test fun workHandedInTodayIsTickedForGood() {
        val at = now - 60
        record(7, "submitted", "Report", at)
        record(8, "submitted", "Last week's", at - 7 * 86400)
        state()
        val a = home()
        val box = boxes(a).single()
        assertTrue(box.isChecked)
        assertFalse(box.isEnabled)
        assertTrue(texts(a).any { it.endsWith("Handed in ${hhmm(at)}") })
        assertTrue("All done for today" in texts(a))
        assertEquals("All done for today.", oli())
    }

    @Test fun yourOwnItemIsAddedTickedAndDeletedWithUndo() {
        state()
        val a = home()
        described(a, "Add a to-do").performClick()
        val dialog: AlertDialog = ShadowAlertDialog.getLatestAlertDialog()
        all(dialog.window!!.decorView).filterIsInstance<EditText>().single().setText("buy calculator")
        dialog.getButton(DialogInterface.BUTTON_POSITIVE).performClick()
        idle()
        assertEquals(listOf("buy calculator"), Todo.all(ctx).map { it.text })
        boxes(a).single().performClick()
        assertNotNull(Todo.all(ctx).single().ticked)
        described(a, "buy calculator, Your to-do").performClick()
        all(ShadowAlertDialog.getLatestAlertDialog().window!!.decorView).single { it.tag == "sheetRow" }.performClick()
        assertTrue(Todo.all(ctx).isEmpty())
        assertTrue(boxes(a).isEmpty())
        undo(a)
        assertNotNull(Todo.all(ctx).single().ticked)
        assertTrue(boxes(a).single().isChecked)
    }

    @Test fun withNothingDueTheCardStaysAndDoesNotCelebrate() {
        state()
        val a = home()
        assertEquals(View.VISIBLE, views(a).first { it.tag == "guide:due" }.visibility)
        assertTrue("Nothing left today" in texts(a))
        assertTrue(boxes(a).isEmpty())
        assertTrue(views(a).none { it.tag == "todoDone" })
        assertNotNull(described(a, "Add a to-do"))
    }

    @Test fun homeShowsEveryItemWhenThereAreMoreThanOliReadsOut() {
        state()
        repeat(14) { Todo.add(ctx, "item $it") }
        val a = home()
        assertEquals(14, boxes(a).size)
        assertTrue("14 left today" in texts(a))
        assertTrue(oli(), oli().startsWith("14 things to do:") && "…and 2 more." in oli())
    }

    @Test fun attendanceHasItsOwnPencilInTheSameFrame() {
        umClass("WIA2001", SlotKind.LECTURE, 600, 660)
        val home = home()
        val views = views(home)
        val word = views.filterIsInstance<TextView>().first { it.text.toString() == "Attendance" }
        val pencil = views.first { it.contentDescription?.toString() == "Change attendance page" }
        val frame = word.parent as LinearLayout
        assertSame(frame, pencil.parent)
        assertNotNull(frame.background)
        assertTrue(word.hasOnClickListeners())
        assertFalse(word.isLongClickable)
        assertEquals(home.dp(Ui.touch(48)), pencil.layoutParams.width)
        pencil.performClick()
        assertEquals("Attendance for WIA2001", shadowOf(ShadowAlertDialog.getLatestAlertDialog()).title.toString())
    }
}
