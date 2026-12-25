package my.spectrum.notify

import android.app.NotificationManager
import android.text.Spanned
import android.text.style.URLSpan
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.robolectric.Robolectric
import org.robolectric.Shadows.shadowOf

/** No web address in shown text; every link that was in it still leads where it did. */
class NotifyShownTest : AppFixture() {
    private val a = "https://moodle.example.edu/mod/resource/view.php?id=1"
    private val b = "https://meet.example.com/abc"

    private fun all(v: View): List<View> = listOf(v) + ((v as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { all(g.getChildAt(it)) } }.orEmpty())
    private fun linked(s: NotifyLog.Shown) = s.links.map { s.text.substring(it.from, it.to) to it.url }

    @Test fun theAppsAddressLinesMakeTheirItemTheLink() {
        val s = NotifyLog.shown("TODAY\n09:00  WIA2001: Lecture\n  $a\n  (attendance via Teams record)\n\nOnline link:\n  $b  (Teams)")
        assertEquals("TODAY\n09:00  WIA2001: Lecture\n  (attendance via Teams record)\n\nOnline link:\n  Teams", s.text)
        assertEquals(listOf("09:00  WIA2001: Lecture" to a, "Teams" to b), linked(s))
    }

    @Test fun anAddressInSomeonesWordsReadsLink() {
        val s = NotifyLog.shown("Join at $b, or (www.example.org/x). Slides: drive.google.com/file/d/1\nBring Lab5.zip, e.g. today")
        assertEquals("Join at link, or (link). Slides: link\nBring Lab5.zip, e.g. today", s.text)
        assertEquals(listOf(b, "https://www.example.org/x", "https://drive.google.com/file/d/1"), s.links.map { it.url })
        assertTrue(s.links.all { s.text.substring(it.from, it.to) == "link" })
    }

    @Test fun namesAndFilesWithAStopAreNotAddresses() {
        val t = "Dr.Tan/Dr.Lim will share Lab5.zip/Lab6.zip"
        assertEquals(t, NotifyLog.shown(t).text)
    }

    @Test fun thePhoneAndTheInboxShowNoAddressAndKeepTheLinks() {
        Notifier.push(ctx, "WIA2001: 1 new", "WIA2001 COURSE\n- Lab brief\n  $a", buttons = listOf("Open" to a))
        val n = shadowOf(ctx.getSystemService(NotificationManager::class.java)).allNotifications.single()
        assertEquals("WIA2001 COURSE\n- Lab brief", n.extras.getCharSequence("android.bigText").toString())
        assertEquals(1, n.actions.size)
        assertEquals(R.drawable.ic_bell, n.smallIcon.resId)
        // the record keeps the address, so buttons made from it (and old records) still work
        val e = NotifyLog.entries(ctx).single()
        assertTrue(a in e.body)

        Ui.setup(ctx)
        val act = Robolectric.buildActivity(NotificationsActivity::class.java).setup().get()
        val texts = { all(act.window.decorView).filterIsInstance<TextView>() }
        assertFalse(texts().any { "http" in it.text })
        val body = texts().single { "Lab brief" in it.text }
        body.performClick()
        val spans = (body.text as Spanned).getSpans(0, body.text.length, URLSpan::class.java)
        assertEquals(listOf(a), spans.map { it.url })
    }
}
