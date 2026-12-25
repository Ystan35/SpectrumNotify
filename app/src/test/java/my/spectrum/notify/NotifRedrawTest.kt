package my.spectrum.notify

import android.content.Context
import android.os.Looper
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test
import org.robolectric.Robolectric
import org.robolectric.Shadows.shadowOf
import java.io.File

/** What must redraw an Inbox row, one test each, and what must not (an opened row would fold). */
class NotifRedrawTest : AppFixture() {
    private val deadline = JSONObject().put("id", 1).put("name", "Quiz 2").put("timesort", 2_000_000_000L)

    private fun save(deadlines: List<JSONObject> = listOf(deadline), course: String = "WIA2001", extra: String = "") =
        File(ctx.filesDir, "state.json").writeText(JSONObject()
            .put("courses", JSONArray().put(JSONObject().put("id", 152).put("shortname", course).put("fullname", course)))
            .put("deadlines", JSONArray(deadlines)).put("seen", extra).toString())

    private fun inbox(): NotificationsActivity {
        save()
        Ui.setup(ctx)
        return Robolectric.buildActivity(NotificationsActivity::class.java).setup().get()
    }

    private fun idle() = shadowOf(Looper.getMainLooper()).idle()

    private fun redraws(change: () -> Unit) {
        val a = inbox().also { idle() }
        val before = a.rowSig()
        change()
        assertNotEquals(before, a.rowSig())
    }

    private fun health() = ctx.getSharedPreferences("health", Context.MODE_PRIVATE)

    @Test fun aShortName() = redraws { Shorts.set(ctx, "WIA2001", "HCI") }
    @Test fun aCourseColour() = redraws { Timetable.setColourIndex(ctx, "WIA2001", 3) }
    @Test fun aTaskTickedElsewhere() = redraws { Checker.setTaskDone(ctx, "Quiz 2", true, 1L, 2_000_000_000L) }
    @Test fun aRecordMarkedDone() = redraws { NotifyLog.markDone(ctx, 5L) }
    @Test fun aTaskHiddenElsewhere() = redraws { NotifyLog.hideEvent(ctx, Checker.hiddenNameKey("Quiz 2")) }
    @Test fun aDeadlineThatChanged() = redraws { save(listOf(JSONObject(deadline.toString()).put("timesort", 2_000_003_600L))) }
    @Test fun aNewCourse() = redraws { save(course = "WIA3000") }

    @Test fun aCheckThatSavesNothingARowShowsDoesNotRedraw() {
        val a = inbox().also { idle() }
        val before = a.rowSig()
        save(extra = "more")
        health().edit().putLong("handDoneMs", 1L).commit()
        assertEquals(before, a.rowSig())
    }
}
