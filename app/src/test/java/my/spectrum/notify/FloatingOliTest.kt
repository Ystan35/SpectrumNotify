package my.spectrum.notify

import android.app.Activity
import android.os.SystemClock
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.widget.FrameLayout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper

/** The floating owlet (#52): a tap opens the sheet, a drag moves it (not a tap), TalkBack can move and hide it; the header toggle. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class, qualifiers = "w400dp-h800dp")
class FloatingOliTest {
    private lateinit var a: Activity
    private lateinit var root: FrameLayout
    private var placed: Triple<Boolean, Int, Int>? = null

    @Before fun tab() {
        FloatingOli.hiddenThisRun = false
        a = Robolectric.buildActivity(Activity::class.java).setup().get()
        a.getSharedPreferences("oli", 0).edit().clear().putBoolean("floatsNoted", true).putInt("offersMode", OliOffers.MODE_OFF).commit()
        root = FrameLayout(a)
        a.setContentView(root)
        FloatingOli.attach(a, root) { placed = it }
        root.measure(View.MeasureSpec.makeMeasureSpec(1080, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(2000, View.MeasureSpec.EXACTLY))
        root.layout(0, 0, 1080, 2000)
    }

    private fun owl(): View = root.findViewWithTag("guide:ask")
    private fun sheet(): View? = root.findViewWithTag("oliSheet")

    private fun touch(dx: Float, dy: Float, holdMs: Long = 50) {
        val v = owl()
        val t0 = SystemClock.uptimeMillis()
        val x = 30f; val y = 30f
        v.dispatchTouchEvent(MotionEvent.obtain(t0, t0, MotionEvent.ACTION_DOWN, x, y, 0))
        v.dispatchTouchEvent(MotionEvent.obtain(t0, t0 + holdMs / 2, MotionEvent.ACTION_MOVE, x + dx, y + dy, 0))
        v.dispatchTouchEvent(MotionEvent.obtain(t0, t0 + holdMs, MotionEvent.ACTION_UP, x + dx, y + dy, 0))
    }

    @Test fun sitsBottomRightAboveTheBar() {
        val lp = owl().layoutParams as FrameLayout.LayoutParams
        assertEquals(Gravity.BOTTOM or Gravity.END, lp.gravity)
        assertEquals("Ask Oli, the assistant", owl().contentDescription)
        assertNotNull(placed)
        assertTrue(placed!!.first)
    }

    @Test fun aTapOpensTheSheetAndBackClosesIt() {
        touch(2f, 2f)          // a shaky tap (under 8 dp) is still a tap
        assertNotNull(sheet())
        assertTrue(FloatingOli.closeSheet(a))
        assertNull(sheet())
    }

    @Test fun aDragIsNotATap() {
        touch(-600f, -40f)
        assertNull(sheet())
        // snapped to the nearer side (left) and remembered
        assertFalse(OliSettings(a).right)
        assertEquals(Gravity.BOTTOM or Gravity.START, (owl().layoutParams as FrameLayout.LayoutParams).gravity)
        assertEquals(0f, owl().translationX)
    }

    @Test fun talkBackCanMoveAndHideOli() {
        assertTrue(owl().performAccessibilityAction(R.id.oli_move, null))
        assertFalse(OliSettings(a).right)
        assertTrue(owl().performAccessibilityAction(R.id.oli_hide, null))
        assertEquals(View.GONE, owl().visibility)
        assertNull(placed)          // "back to top" goes back to the corner
        val undo = root.findViewWithTag<android.widget.LinearLayout>("oliUndo")
        assertNotNull(undo)
        undo.getChildAt(1).performClick()     // Undo
        assertEquals(View.VISIBLE, owl().visibility)
        assertFalse(FloatingOli.hiddenThisRun)
        assertNotNull(placed)
    }

    @Test fun theHeaderToggleSaysWhenItStopsFollowingThePhone() {
        val p = Prefs(a)
        p.themeMode = 0
        Ui.setup(a)
        val wasDark = Ui.dark
        a.toggleColourMode()
        assertEquals(if (wasDark) 1 else 2, p.themeMode)
        assertTrue(Ui.afterRecreate!!, "no longer follows" in Ui.afterRecreate!!)
        Ui.afterRecreate = null
        ShadowLooper.idleMainLooper()
    }
}
