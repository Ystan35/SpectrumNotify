package my.spectrum.notify

import android.content.Context
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.TextView
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.robolectric.Robolectric
import org.robolectric.Shadows.shadowOf
import org.robolectric.shadows.ShadowAlertDialog

/** The Inbox's rows: clearing without a swipe, "Mark as done", the filters. */
class NotifInboxTest : AppFixture() {
    private fun all(v: View): List<View> = listOf(v) + ((v as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { all(g.getChildAt(it)) } }.orEmpty())
    private fun idle() = shadowOf(Looper.getMainLooper()).idle()

    private fun inbox(): NotificationsActivity {
        Ui.setup(ctx)
        return Robolectric.buildActivity(NotificationsActivity::class.java).setup().get().also { idle() }
    }
    private fun views(a: NotificationsActivity) = all(a.window.decorView)
    private fun text(a: NotificationsActivity, t: String) = views(a).filterIsInstance<TextView>().filter { it.text.toString() == t }
    private fun shownNow(v: View): Boolean = v.visibility == View.VISIBLE && ((v.parent as? View)?.let { shownNow(it) } ?: true)
    private fun hidden(ts: Long) = NotifyLog.isHidden(ctx, ts)

    @Test fun anOpenedRowHasAClearButtonWithUndo() {
        val ts = NotifyLog.add(ctx, "notif", "Note", "Words")
        val a = inbox()
        assertTrue(text(a, "Clear").none { shownNow(it) })
        text(a, "Note").single().let { (it.parent.parent as View).performClick() }
        text(a, "Clear").single { shownNow(it) }.performClick(); idle()
        assertTrue(hidden(ts))
        text(a, "UNDO").single().performClick(); idle()
        assertTrue(!hidden(ts))
        assertEquals(1, text(a, "Note").size)
    }

    @Test fun clearIsAlsoAnAccessibilityAction() {
        val ts = NotifyLog.add(ctx, "notif", "Note", "Words")
        val a = inbox()
        val row = views(a).filterIsInstance<SwipeCard>().single()
        val info = AccessibilityNodeInfo.obtain().also { row.onInitializeAccessibilityNodeInfo(it) }
        assertTrue(info.actionList.any { it.label == "Clear" })
        row.performAccessibilityAction(AccessibilityNodeInfo.ACTION_DISMISS, null); idle()
        assertTrue(hidden(ts))
    }

    @Test fun markAsDoneActsAtOnceWithUndo() {
        java.io.File(ctx.filesDir, "state.json").writeText("""{"deadlines":[{"id":1,"name":"Quiz 2","timesort":2000000000,"course":{"fullname":"WIA2001 COURSE"}}]}""")
        val ts = NotifyLog.add(ctx, "notif", "Due in ~5h: Quiz 2", "WIA2001 COURSE")
        val a = inbox()
        text(a, "Mark as done").single().performClick(); idle()
        assertEquals(null, ShadowAlertDialog.getLatestAlertDialog())
        assertTrue(NotifyLog.isDone(ctx, ts) && Checker.isTaskDone(ctx, "Quiz 2", text = "WIA2001 COURSE"))
        text(a, "UNDO").single().performClick(); idle()
        assertTrue(!NotifyLog.isDone(ctx, ts) && !Checker.isTaskDone(ctx, "Quiz 2", text = "WIA2001 COURSE"))
    }

    @Test fun aChosenFilterSaysSelectedOnce() {
        val a = inbox()
        val all = views(a).single { it.isSelected && it.contentDescription?.startsWith("All") == true }
        assertTrue("selected" !in all.contentDescription)
    }
}
