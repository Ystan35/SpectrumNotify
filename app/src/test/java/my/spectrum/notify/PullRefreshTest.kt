package my.spectrum.notify

import android.app.Activity
import android.content.Context
import android.os.Looper
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ScrollView
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.robolectric.Robolectric
import org.robolectric.Shadows.shadowOf
import java.time.Duration

/** Pull down to refresh: where a pull counts, and that the strip follows the check. */
class PullRefreshTest : AppFixture() {
    private lateinit var a: Activity
    private lateinit var pull: PullLayout
    private lateinit var card: Button
    private lateinit var chips: HorizontalScrollView
    private var clicks = 0

    @Before fun page() {
        Ui.setup(ctx)
        ctx.getSharedPreferences("login_state", 0).edit().putBoolean("hasToken", true).commit()
        PullCheck.resetForTest()
        PullCheck.enqueue = { }   // the test ends the check itself
        a = Robolectric.buildActivity(Activity::class.java).setup().get()
        val col = a.screen("Test", onRefresh = {})
        card = col.btn("Card") { clicks++ }
        chips = HorizontalScrollView(a).apply {
            addView(LinearLayout(a).apply { addView(View(a), LinearLayout.LayoutParams(4000, 150)) })
        }
        col.addView(chips, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 150))
        col.addView(View(a), LinearLayout.LayoutParams(1, 6000))
        pull = findPull(a.window.decorView)!!
        layout()
    }

    private fun layout() {
        val d = a.window.decorView
        d.measure(View.MeasureSpec.makeMeasureSpec(1080, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(2000, View.MeasureSpec.EXACTLY))
        d.layout(0, 0, 1080, 2000)
    }

    private fun centre(v: View): Pair<Float, Float> {
        var x = v.width / 2f; var y = v.height / 2f; var c = v
        while (c !== pull) { val up = c.parent as View; x += c.left - up.scrollX; y += c.top - up.scrollY; c = up }
        return x to y
    }

    /** A finger from the middle of [on] through the given offsets (in dp), then up. */
    private fun drag(on: View, vararg to: Pair<Int, Int>) {
        val (x, y) = centre(on)
        val down = SystemClock.uptimeMillis()
        var last = x to y
        fun send(action: Int, p: Pair<Float, Float>) =
            MotionEvent.obtain(down, down + 20, action, p.first, p.second, 0).let { pull.dispatchTouchEvent(it); it.recycle(); layout() }
        send(MotionEvent.ACTION_DOWN, last)
        for ((dx, dy) in to) {
            val end = x + a.dp(dx) to y + a.dp(dy)
            val from = last
            for (i in 1..5) { last = from.first + (end.first - from.first) * i / 5 to from.second + (end.second - from.second) * i / 5; send(MotionEvent.ACTION_MOVE, last) }
        }
        send(MotionEvent.ACTION_UP, last)
    }

    private fun pause(ms: Long) { shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms)); layout() }
    private fun checkEnds(error: String = "") {
        Prefs(ctx).lastError = error
        ctx.getSharedPreferences("health", Context.MODE_PRIVATE).edit().putLong("handDoneMs", System.nanoTime()).commit()
        pause(600)
    }

    @Test fun aLongPullFromACardChecksAndTheStripFollowsTheCheck() {
        drag(card, 0 to 250)
        assertEquals("CHECKING", pull.state)
        assertEquals("Checking Spectrum…", pull.words.text.toString())
        assertEquals(0, clicks)
        pause(2000)
        assertEquals("CHECKING", pull.state)
        checkEnds()
        assertEquals("Up to date", pull.words.text.toString())
        pause(1800)
        assertEquals("HIDDEN", pull.state)
    }

    @Test fun aFailedCheckSaysWhyAndASlowOneSaysItGoesOn() {
        drag(card, 0 to 250)
        checkEnds("SocketTimeout")
        assertEquals("Couldn't reach Spectrum", pull.words.text.toString())
        assertTrue(pull.sub.text.toString(), "did not answer" in pull.sub.text)
        pause(1800)
        drag(card, 0 to 250)
        checkEnds("core_example: codes and addresses")
        assertEquals("", pull.sub.text.toString())
        pause(1800)
        drag(card, 0 to 250)
        pause(46_000)
        assertEquals("Still checking in the background", pull.words.text.toString())
    }

    @Test fun aShortPullOrAPullBackDoesNothing() {
        drag(card, 0 to 90)
        assertEquals("HIDDEN", pull.state)
        drag(card, 0 to 250, 0 to 40)
        assertEquals("HIDDEN", pull.state)
    }

    @Test fun aSidewaysSwipeStaysWithTheChipRow() {
        drag(chips, -150 to 6, -150 to 250)
        assertEquals("HIDDEN", pull.state)
        assertTrue(chips.scrollX > 0)
    }

    @Test fun aPageThatIsNotAtItsTopOnlyScrolls() {
        val page = card.parent.parent as ScrollView
        page.scrollTo(0, 100)
        drag(chips, 0 to 250)
        assertEquals("HIDDEN", pull.state)
    }

    @Test fun aTapIsStillATap() {
        drag(card)
        pause(200)
        assertEquals(1, clicks)
        assertEquals("HIDDEN", pull.state)
    }

    @Test fun theStripPushesThePageAndNeverCoversIt() {
        drag(card, 0 to 250)
        pause(300)
        val strip = pull.getChildAt(0)
        assertTrue(strip.height >= a.dp(64))
        assertEquals(strip.bottom, pull.getChildAt(1).top)
    }
}
