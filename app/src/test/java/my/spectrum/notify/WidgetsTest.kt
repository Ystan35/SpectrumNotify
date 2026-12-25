package my.spectrum.notify

import android.app.AlarmManager
import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.content.Context
import android.content.Intent
import android.widget.FrameLayout
import android.widget.TextView
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.GraphicsMode
import java.io.File

/** What the home-screen widgets say and do, from saved data only; nothing here goes on the network. */
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class WidgetsTest : AppFixture() {
    private val code = "WIA2001"
    private val now get() = System.currentTimeMillis() / 1000

    @Before fun signedIn() = loggedIn(true)

    private fun loggedIn(yes: Boolean) {
        ctx.getSharedPreferences("login_state", Context.MODE_PRIVATE).edit().putBoolean("hasToken", yes).commit()
    }

    // ------------------------------------------------------------ In class

    private fun aClass() {
        session(code, 12 * 60, 60)
        Attendance.setOn(ctx, code, true)
    }

    private fun inClass(h: Int, m: Int) = InClassWidget().face(Pass(ctx, at(h, m).toEpochSecond()), wide = false)
    private fun ask() = AttendanceMark.forClass(ctx, Checker.overview(ctx).classes.first())!!
    private fun sent(p: PendingIntent) = shadowOf(p).savedIntent

    @Test fun beforeAndAfterAClassItNamesTheNextOneAndHasNoDeadButton() {
        aClass()
        val before = inClass(11, 0)
        assertEquals("Next Tomorrow 12:00", before.title)
        assertNull(before.main)
        assertEquals("Timetable", before.more!!.label)
        val after = inClass(13, 30)
        assertNull(after.main)
        assertEquals("No classes coming up", after.title)
    }

    @Test fun markMePresentIsTheNotificationsOwnBroadcast() {
        aClass()
        val face = inClass(12, 10)
        assertEquals("Not signed yet", face.state)
        assertEquals("Mark me present", face.main!!.label)
        assertTrue(face.main!!.say.startsWith("Mark me present, "))
        val pi = face.main!!.pi
        assertTrue(shadowOf(pi).isBroadcastIntent)
        assertEquals(AttendanceReceiver::class.java.name, sent(pi).component!!.className)
        assertEquals(AttendanceMark.markTap(ctx, ask()), pi)
        assertEquals(1f / 6, face.progress, 0.01f)
    }

    @Test fun aButtonDrawnBeforeTheClassWasTakenOffSignsNothing() {
        aClass()
        val a = ask()
        Timetable.setClassMode(ctx, Timetable.modeKeyAt(ctx, code, a.start), day, "none")
        AttendanceMark.run(ctx, a, 0L, "", at(12, 10).toEpochSecond())
        assertTrue(NotifyLog.entries(ctx).last().body.contains("No class"))
        assertFalse(Attendance.marked(ctx, a.course, a.start))
    }

    @Test fun signedShowsTheTimeAndNoButton() {
        aClass()
        val a = ask()
        Attendance.record(ctx, a.course, a.start, "Present", at(12, 3).toEpochSecond(), a.cmid, a.end)
        val face = inClass(12, 10)
        assertEquals("Signed at 12:03", face.signed)
        assertNull(face.main)
    }

    @Test fun withTheSwitchOffTheButtonIsAttendance() {
        aClass()
        Attendance.setOn(ctx, code, false)
        val face = inClass(12, 10)
        assertEquals("Attendance", face.main!!.label)
        assertFalse(shadowOf(face.main!!.pi).isBroadcastIntent)
    }

    @Test fun aClassSetToNoClassIsNotAClass() {
        aClass()
        val noon = at(12, 0).toEpochSecond()
        Timetable.setClassMode(ctx, Timetable.modeKeyAt(ctx, code, noon), day, "none")
        val face = inClass(12, 10)
        assertNull(face.main)
        assertEquals("No classes coming up", face.title)
    }

    @Test fun aPasswordOpensTheAttendanceScreen() {
        aClass()
        // as AttendanceMark tells it when Spectrum asks
        InClassWidget.answered(ctx, ask(), "class password needed", false)
        val face = inClass(12, 10)
        assertEquals("Password needed", face.state)
        assertEquals("Type the class password", face.main!!.label)
        assertEquals(AttendanceScreen::class.java.name, sent(face.main!!.pi).component!!.className)
    }

    @Test fun aRefusedSigningSaysSoAndOffersAnotherTry() {
        aClass()
        InClassWidget.answered(ctx, ask(), "attendance not signed", true)
        val face = inClass(12, 10)
        assertEquals("Not signed", face.state)
        assertEquals("Mark me present", face.main!!.label)
    }

    // ------------------------------------------------------------ Hand in

    private fun task(id: Long, name: String, ts: Long) = JSONObject().put("id", id).put("name", name).put("timesort", ts)
        .put("modulename", "assign").put("instance", id * 10).put("course", JSONObject().put("shortname", "WIA1002"))

    private fun state(deadlines: List<JSONObject> = emptyList(), overdue: List<JSONObject> = emptyList()) {
        File(ctx.filesDir, "state.json").writeText(
            JSONObject().put("deadlines", JSONArray(deadlines)).put("overdue", JSONArray(overdue)).toString())
        DataStamp.resetForTest()
    }

    private fun record(id: Long, state: String, name: String, handedIn: Long = 0L) {
        val o = JSONObject().put("id", id).put("state", state).put("name", name).put("course", "WIA1002")
            .put("due", now + 3600).put("handedIn", handedIn)
        ctx.getSharedPreferences("work", Context.MODE_PRIVATE).edit().putString("task:$id", o.toString()).commit()
    }

    private fun handIn() = HandInWidget().face(Pass(ctx), wide = false)

    @Test fun lateWorkComesFirstAndHandInOpensTheAppsScreen() {
        state(listOf(task(2, "Essay", now + 3600)), listOf(task(1, "Lab report", now - 3600)))
        val face = handIn()
        assertEquals("Lab report", face.title)
        assertEquals("Late", face.chip)
        assertEquals("Hand in", face.main!!.label)
        assertFalse(shadowOf(face.main!!.pi).isBroadcastIntent)
        assertEquals(SubmitActivity::class.java.name, sent(face.main!!.pi).component!!.className)
    }

    @Test fun twoWorksNeverShareAScreen() {
        state(listOf(task(1, "Lab report", now + 3600)))
        val first = sent(handIn().main!!.pi)
        state(listOf(task(2, "Essay", now + 3600)))
        val second = sent(handIn().main!!.pi)
        assertFalse("Android would bring the first one's screen forward", first.filterEquals(second))
        assertTrue(second.flags and Intent.FLAG_ACTIVITY_CLEAR_TOP != 0)
    }

    @Test fun handedInWorkIsNotAskedForAgain() {
        state(listOf(task(1, "Lab report", now + 3600)))
        record(1, "submitted", "Lab report", handedIn = now)
        val face = handIn()
        assertEquals("Handed in", face.chip)
        assertNull(face.main)
        assertEquals("View", face.more!!.label)
    }

    @Test fun nothingDueIsCalm() {
        state()
        val face = handIn()
        assertEquals("Nothing to hand in", face.title)
        assertNull(face.main)
        assertNull(face.more)
    }

    // ------------------------------------------------------------ To do

    private fun row(item: Todo.Item, done: Boolean, account: String = Todo.key(ctx)) =
        Intent(ctx, TodoWidget::class.java).setAction(TodoWidget.ACTION_ROW)
            .setData(android.net.Uri.parse("spectrumnotify://todo/own/${item.id}/0/$done"))
            .putExtra("account", account)

    @Test fun aRowTicksAndUnticksAndTwoTapsDoNoHarm() {
        val item = Todo.add(ctx, "Return library book")!!
        TodoWidget.tapped(ctx, row(item, done = true))
        TodoWidget.tapped(ctx, row(item, done = true))
        assertNotNull(Todo.all(ctx).single().ticked)
        TodoWidget.tapped(ctx, row(item, done = false))
        assertNull(Todo.all(ctx).single().ticked)
    }

    @Test fun aRowOfAnotherAccountOrAGoneItemChangesNothing() {
        val item = Todo.add(ctx, "Return library book")!!
        TodoWidget.tapped(ctx, row(item, done = true, account = "list:999"))
        assertNull(Todo.all(ctx).single().ticked)
        Todo.remove(ctx, item.id)
        TodoWidget.tapped(ctx, row(item, done = true))
        assertTrue(Todo.all(ctx).isEmpty())
    }

    @Test fun theLastRowSaysHowManyMore() {
        assertEquals(2 to 0, TodoWidget.rows(2, 2))
        assertEquals(1 to 3, TodoWidget.rows(4, 2))
        assertEquals(2 to 2, TodoWidget.rows(4, 3))
        assertEquals(1 to 0, TodoWidget.rows(4, 1))
        assertEquals(0 to 0, TodoWidget.rows(4, 0))
    }

    // ------------------------------------------------------------ all of them

    @Test fun loggedOutShowsOneLineAndNothingOfTheAccount() {
        aClass()
        state(listOf(task(1, "Lab report", now + 3600)))
        loggedIn(false)
        for (face in listOf(inClass(12, 10), handIn(), NextClassWidget().face(Pass(ctx), wide = true))) {
            assertEquals("Tap to log in", face.title)
            assertEquals("", face.sub + face.chip + face.state)
            assertNull(face.main)
            assertNull(face.more)
        }
    }

    @Test fun anotherAccountsDataWaitsForTheFirstCheck() {
        val item = Todo.add(ctx, "Return library book")!!
        state(listOf(task(1, "Lab report", now + 3600)))
        Work.unconfirmed(ctx)
        assertEquals("Checking your account", handIn().title)
        assertNull(handIn().main)
        TodoWidget.tapped(ctx, row(item, done = true))
        assertNull(Todo.all(ctx).single().ticked)
    }

    @Test fun aRowOfADeadlineTicksAndUnticksIt() {
        state(listOf(task(1, "Lab report", now + 3600)))
        val due = Checker.overview(ctx).due.single()
        fun tap(done: Boolean) = TodoWidget.tapped(ctx, Intent(ctx, TodoWidget::class.java).setAction(TodoWidget.ACTION_ROW)
            .setData(android.net.Uri.parse("spectrumnotify://todo/due/${due.eventId}/${due.ts}/$done")).putExtra("account", Todo.key(ctx)))
        tap(true)
        assertTrue(Checker.isTaskDone(ctx, due.name, due.eventId, due.ts))
        tap(false)
        assertFalse(Checker.isTaskDone(ctx, due.name, due.eventId, due.ts))
    }

    @Test fun thePictureStaysUnderAMegabyte() {
        val s = Strip(wDp = 600, picDp = 188, chipRight = 90, chipBottom = 34, tile = true)
        for (theme in listOf("harbour", "sakura", "summer", "autumn", "winter", "aqua")) {
            val b = WidgetScene.draw(theme, Palettes.byId(theme).dark, Sky.RAIN, s, density = 3.5f, radiusDp = 22f)
            assertTrue("$theme ${b.byteCount}", b.byteCount <= 1_000_000)
        }
        assertNotNull(Pass(ctx).picture(s))   // it swallows a failed drawing
    }

    @Test fun withNoneOnTheHomeScreenARefreshDoesNothing() {
        aClass()
        AppWidgets.updateAll(ctx)
        AppWidgets.drawAll(ctx)
        assertTrue(shadowOf(ctx.getSystemService(AlarmManager::class.java)).scheduledAlarms.isEmpty())
    }

    @Test fun everyWidgetCanBeDrawnSmallAndLarge() {
        aClass()
        Todo.add(ctx, "Return library book")
        val p = Pass(ctx)
        val widgets = listOf(NextClassWidget(), InClassWidget(), HandInWidget(), TodoWidget(), UmLinksWidget())
        for (w in widgets) for ((width, height) in listOf(176 to 80, 160 to 160, 330 to 160, 330 to 250)) {
            // apply() throws for a view or a call a home screen does not allow
            assertNotNull(w.views(p, 1, width, height).apply(ctx, FrameLayout(ctx)))
        }
        val v = TodoWidget().views(p, 1, 160, 160).apply(ctx, FrameLayout(ctx))
        assertEquals("Return library book", v.findViewById<TextView>(R.id.w_label).text.toString())
    }

    @Test fun theChipHasItsBackgroundAndAnOpenTickIsHollow() {
        Todo.add(ctx, "Return library book")
        val v = TodoWidget().views(Pass(ctx), 1, 160, 160).apply(ctx, FrameLayout(ctx))
        val exact = android.view.View.MeasureSpec.makeMeasureSpec(400, android.view.View.MeasureSpec.EXACTLY)
        v.measure(exact, exact)
        v.layout(0, 0, 400, 400)
        val words = v.findViewById<TextView>(R.id.w_chip_text)
        val bg = v.findViewById<android.view.View>(R.id.w_chip_bg)
        assertTrue(words.width > 0)
        assertEquals(words.width to words.height, bg.width to bg.height)
        val box = v.findViewById<android.widget.ImageView>(R.id.w_box)
        val b = android.graphics.Bitmap.createBitmap(box.width, box.height, android.graphics.Bitmap.Config.ARGB_8888)
        box.draw(android.graphics.Canvas(b))
        assertEquals(0, b.getPixel(box.width / 2, box.height / 2))
        assertTrue(b.getPixel(box.width / 2, 1) != 0)
    }

    @Test fun onlyAPlacedWidgetIsDrawn() {
        aClass()
        val mgr = AppWidgetManager.getInstance(ctx)
        val id = shadowOf(mgr).createWidget(InClassWidget::class.java, R.layout.widget_scene)
        AppWidgets.drawAll(ctx, at(12, 10).toEpochSecond())
        assertEquals("Not signed yet", shadowOf(mgr).getViewFor(id).findViewById<TextView>(R.id.w_state).text.toString())
    }
}
