package my.spectrum.notify

import android.app.Activity
import android.os.SystemClock
import android.view.Gravity
import android.widget.LinearLayout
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

/** Oli in the bottom bar: always there, tap opens the card, settings saved by the floating owlet do no harm. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class, qualifiers = "w400dp-h800dp")
class FloatingOliTest {
    private lateinit var a: Activity
    private lateinit var root: FrameLayout

    @Before fun tab() {
        a = Robolectric.buildActivity(Activity::class.java).setup().get()
        // what the floating owlet used to save: left side, dragged far up (off a landscape screen), quiet off
        a.getSharedPreferences("oli", 0).edit().clear()
            .putBoolean("right", false).putInt("liftDp", 5000).putBoolean("floatsNoted", true)
            .putBoolean("hideInClass", false).putInt("movement", 1).putInt("offersMode", OliOffers.MODE_OFF).commit()
        root = FrameLayout(a)
        val page = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL }
        a.addNavBar(page, MainActivity::class.java)
        root.addView(page)
        a.setContentView(root)
        FloatingOli.attach(a, root)
        root.measure(View.MeasureSpec.makeMeasureSpec(1080, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(2000, View.MeasureSpec.EXACTLY))
        root.layout(0, 0, 1080, 2000)
    }

    private fun owl(): View = root.findViewWithTag("guide:ask")
    private fun sheet(): View? = root.findViewWithTag("oliSheet")

    private fun touch(dx: Float, dy: Float) {
        val t0 = SystemClock.uptimeMillis()
        owl().dispatchTouchEvent(MotionEvent.obtain(t0, t0, MotionEvent.ACTION_DOWN, 30f, 30f, 0))
        owl().dispatchTouchEvent(MotionEvent.obtain(t0, t0 + 20, MotionEvent.ACTION_MOVE, 30f + dx, 30f + dy, 0))
        owl().dispatchTouchEvent(MotionEvent.obtain(t0, t0 + 40, MotionEvent.ACTION_UP, 30f + dx, 30f + dy, 0))
    }

    @Test fun savedFloatingSettingsNeitherMoveNorHideOli() {
        val lp = owl().layoutParams as FrameLayout.LayoutParams
        assertEquals(View.VISIBLE, owl().visibility)
        assertEquals(Gravity.TOP or Gravity.CENTER_HORIZONTAL, lp.gravity)
        assertEquals(0, lp.bottomMargin)
        assertEquals("Ask Oli, the assistant", owl().contentDescription)
        // the choices that still mean something carry over
        assertEquals(1, OliSettings(a).movement)
    }

    @Test fun theOldHideDuringClassChoiceDoesNotTurnOffersOnDuringClass() {
        assertTrue(OliSettings(a).quietInClass)    // "hideInClass" is false above
        OliSettings(a).quietInClass = false
        assertFalse(OliSettings(a).quietInClass)
    }

    @Test fun aTapOpensTheSheetAndBackClosesIt() {
        touch(2f, 2f)
        assertNotNull(sheet())
        assertTrue(FloatingOli.closeSheet(a))
        assertNull(sheet())
    }

    @Test fun aSlideOffTheDiscIsNotATapAndNothingMoves() {
        touch(-600f, -40f)
        assertNull(sheet())
        assertEquals(0f, owl().translationX)
    }

    @Test fun theBarHasTheFourTabs() {
        for (t in listOf("Today", "Week", "Courses", "Inbox")) assertNotNull(t, root.findViewWithTag<View>("nav:" + t))
        assertNull(root.findViewWithTag<View>("nav:Settings"))   // the gear is in the header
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
