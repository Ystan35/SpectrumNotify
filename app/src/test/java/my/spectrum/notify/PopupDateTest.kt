package my.spectrum.notify

import android.app.AlertDialog
import android.content.DialogInterface
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.robolectric.Robolectric
import org.robolectric.Shadows.shadowOf
import org.robolectric.shadows.ShadowAlertDialog
import java.time.LocalDate
import java.time.YearMonth
import java.time.format.DateTimeFormatter
import java.util.Locale

/** The class popup, its mode row and Change room are about one date. */
class PopupDateTest : AppFixture() {
    private val code = "WIA3000"

    @After fun closeDialogs() = ShadowAlertDialog.reset()

    private fun all(v: View): List<View> = listOf(v) + ((v as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { all(g.getChildAt(it)) } }.orEmpty())
    private fun texts(v: View) = all(v).filterIsInstance<TextView>().map { it.text.toString() }
    private fun idle() = shadowOf(Looper.getMainLooper()).idle()
    private fun short(d: LocalDate) = d.format(DateTimeFormatter.ofPattern("d MMM", Locale.ENGLISH))
    private fun sheet(): View { idle(); return ShadowAlertDialog.getLatestAlertDialog().window!!.decorView }

    private fun timetable(mode: Int): TimetableActivity {
        Ui.setup(ctx)
        val a = Robolectric.buildActivity(TimetableActivity::class.java).setup().get()
        TimetableActivity::class.java.getDeclaredField("mode").apply { isAccessible = true }.setInt(a, mode)
        TimetableActivity::class.java.getDeclaredMethod("render").apply { isAccessible = true }.invoke(a)
        idle()
        return a
    }

    @Test fun fromMonthTheTappedDateIsTheOneShownAndSaved() {
        umClass(code, SlotKind.TUTORIAL, 12 * 60, 13 * 60)
        val tapped = day.plusWeeks(1)
        // the month view opens on the day it was left on
        fun keep(name: String, v: Any) = MonthGridView::class.java.getDeclaredField(name).apply { isAccessible = true }.set(MonthGridView, v)
        keep("keptSel", tapped); keep("keptMonth", YearMonth.from(tapped)); keep("keptAt", System.currentTimeMillis())
        val a = timetable(2)
        all(a.window.decorView).filterIsInstance<TextView>().single { it.text.toString() == "Details" }.performClick()

        val first = sheet()
        assertTrue(texts(first).toString(), texts(first).any { short(tapped) in it && "12:00" in it })
        assertTrue(texts(first).toString(), "This class only (${short(tapped)})" in texts(first))
        all(first).filterIsInstance<TextView>().first { it.text.toString() == "In person" }.performClick()
        val key = Timetable.all(ctx).single().key
        assertEquals("inperson", ctx.getSharedPreferences("timetable", 0).getString("cmode:$key:$tapped", ""))

        all(sheet()).first { it.tag == "sheetRow" }.performClick()
        idle()
        val room = ShadowAlertDialog.getLatestAlertDialog() as AlertDialog
        val on = tapped.format(DateTimeFormatter.ofPattern("EEE d MMM", Locale.ENGLISH))
        assertTrue(texts(room.window!!.decorView).toString(), "This class only\n$on" in texts(room.window!!.decorView))
        all(room.window!!.decorView).filterIsInstance<EditText>().single().setText("DK2")
        room.getButton(DialogInterface.BUTTON_POSITIVE).performClick(); idle()
        assertEquals("DK2", Timetable.yourRoom(ctx, key, tapped))
    }

    @Test fun inTheWeekADayThatIsOverLeadsToTheComingClass() {
        val over = LocalDate.now(zone()).minusDays(1)
        val coming = over.plusWeeks(1)
        Timetable.saveManual(ctx, "own", code, "", listOf(over.dayOfWeek.value), 12 * 60, 13 * 60, SlotKind.CLASS, "")
        val a = timetable(1)
        val heading = "${Timetable.DAYS[over.dayOfWeek.value - 1]} ${coming.dayOfMonth}"
        assertTrue(texts(a.window.decorView).toString(), heading in texts(a.window.decorView))
        all(a.window.decorView).filterIsInstance<LinearLayout>().single { it.contentDescription?.endsWith("Tap for details.") == true }.performClick()
        assertTrue(texts(sheet()).toString(), "This class only (${short(coming)})" in texts(sheet()))
    }
}
