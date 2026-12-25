package my.spectrum.notify

import android.app.Activity
import android.content.Context
import android.content.res.Configuration
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import kotlin.math.abs

/**
 * Every screen extends this. It makes Android's own parts — dialogs, time/date pickers, dropdowns, the
 * DayNight theme — follow the app's Colour mode (Settings → Appearance) instead of the phone's: with the
 * app on Light and the phone on Dark, dialogs used to draw dark with the app's dark text on top.
 * Tab screens also switch to the neighbouring tab on a sideways swipe ([tabSwipe], set by the bottom nav).
 */
open class BaseActivity : Activity() {
    override fun attachBaseContext(newBase: Context) {
        // read the raw preference: Prefs() would also open the encrypted token store, too early here.
        // Same default as Prefs.themeMode (0 = follow the phone)
        val mode = newBase.getSharedPreferences("settings", Context.MODE_PRIVATE).getInt("themeMode", 0)
        if (mode == 0) {
            super.attachBaseContext(newBase)
            return
        }
        val cfg = Configuration(newBase.resources.configuration)
        cfg.uiMode = (cfg.uiMode and Configuration.UI_MODE_NIGHT_MASK.inv()) or
            (if (mode == 2) Configuration.UI_MODE_NIGHT_YES else Configuration.UI_MODE_NIGHT_NO)
        super.attachBaseContext(newBase.createConfigurationContext(cfg))
    }

    override fun onResume() {
        super.onResume()
        // tabs only: the first-run guide's step for this tab, once the page has been drawn
        if (tabSwipe != null) window.decorView.postDelayed({ if (!isFinishing) Guide.maybeShow(this) }, 500)
        restartBored()
    }

    private var watcher: Runnable? = null
    private var watchSig: (() -> String)? = null
    private var drawnSig = ""

    /**
     * While the screen is up, looks every few seconds and calls [redraw] only when [sig] differs from what was last
     * drawn: a sync, a rename or a setting shows at once, and nothing is rebuilt under your finger otherwise.
     * Call it from onResume after drawing, and [markDrawn] at the end of every draw.
     */
    protected fun redrawWhenChanged(sig: () -> String, redraw: () -> Unit) {
        watcher?.let { window.decorView.removeCallbacks(it) }
        watchSig = sig
        drawnSig = sig()
        watcher = object : Runnable {
            override fun run() {
                val now = sig()
                if (now != drawnSig) { drawnSig = now; redraw() }
                window.decorView.postDelayed(this, 5000)
            }
        }.also { window.decorView.postDelayed(it, 5000) }
    }

    /** The page was just drawn (after your own edit, say), so the next look must not draw it again. */
    protected fun markDrawn() { watchSig?.let { drawnSig = it() } }

    /**
     * What a list shows, by content rather than by file: a background check saves state.json even when nothing in it
     * changed. Settings, short names, your events, hidden and done marks, classes, courses and deadlines.
     */
    protected fun dataSig(): String {
        fun prefs(n: String) = getSharedPreferences(n, Context.MODE_PRIVATE).all
        val due = try { Checker.overview(this).due } catch (_: Exception) { emptyList() }
        val content = listOf(Timetable.all(this), Courses.all(this), Checker.classes(this), due).hashCode()
        return "${java.time.LocalDate.now(zone())}:${DataStamp.settingsVersion(this)}:$content:" +
            listOf("shorts", "events", "courses", "sections").map { prefs(it).hashCode() } +
            prefs("health").filterKeys { it.contains("hidden", true) || it.contains("done", true) }.hashCode()
    }

    override fun onPause() {
        super.onPause()
        watcher?.let { window.decorView.removeCallbacks(it) }
        window.decorView.removeCallbacks(bored)
        window.decorView.removeCallbacks(restart)
    }

    // Oli gets bored: after 20 s without a touch the owlet sways (its wave), at most 3 times until the next
    // touch. Not when the phone has animations off (reduced motion) or Oli's movement is Still.
    private var waves = 0
    private val bored: Runnable = Runnable {
        val oli = window.decorView.findViewWithTag<View>("guide:ask")
        val animOn = !FloatingOli.still(this)
        if (oli == null || !oli.isShown || !animOn || waves >= 3) return@Runnable
        waves++
        oli.pivotX = oli.width / 2f
        oli.pivotY = oli.height * 0.85f   // the stem's foot, so the flower waves rather than spins
        android.animation.ObjectAnimator.ofFloat(oli, View.ROTATION, 0f, -14f, 11f, -7f, 4f, 0f).setDuration(1400).start()
        window.decorView.postDelayed(restart, 20_000)
    }
    private val restart: Runnable = Runnable { bored.run() }

    private fun restartBored() {
        waves = 0
        window.decorView.removeCallbacks(bored)
        window.decorView.removeCallbacks(restart)
        window.decorView.postDelayed(bored, 20_000)
    }

    override fun onUserInteraction() {
        super.onUserInteraction()
        restartBored()
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        // the Oli sheet closes first
        if (FloatingOli.closeSheet(this)) return
        // then the Aa menu
        findViewById<View>(android.R.id.content).findViewWithTag<View>("quicksheet")?.let { return closeQuickSheet(it.parent as FrameLayout) }
        @Suppress("DEPRECATION") super.onBackPressed()
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        FloatingOli.onPermission(this, requestCode, grantResults)
    }

    /** Opens the tab to the right (+1) or left (-1); null on screens without the bottom nav. */
    var tabSwipe: ((Int) -> Unit)? = null
    private var sx = 0f
    private var sy = 0f
    private var swipeOff = false

    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        val go = tabSwipe
        if (go != null) when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                sx = ev.rawX; sy = ev.rawY
                swipeOff = ownsSideways(window.decorView, ev.rawX, ev.rawY)
            }
            MotionEvent.ACTION_UP -> {
                val dx = ev.rawX - sx
                // a long, clearly sideways swipe; scrolling the page with a slight drift never switches tabs
                if (!swipeOff && abs(dx) > resources.displayMetrics.widthPixels * 0.3f && abs(dx) > abs(ev.rawY - sy) * 2) {
                    go(if (dx < 0) 1 else -1)
                }
            }
        }
        return super.dispatchTouchEvent(ev)
    }

    /** Something under the finger already uses sideways drags (a scroller, the hero / day pager, a card, a slider). */
    private fun ownsSideways(v: View, x: Float, y: Float): Boolean {
        if (!v.isShown) return false
        val loc = IntArray(2)
        v.getLocationOnScreen(loc)
        if (x < loc[0] || x >= loc[0] + v.width || y < loc[1] || y >= loc[1] + v.height) return false
        if (v.tag == "guideOverlay") return true   // the first-run guide is up: no tab switching under it
        if (v.tag == "guide:ask" || v.tag == "oliSheet") return true   // Oli's disc, or the Oli sheet, never switches tabs
        if (v.canScrollHorizontally(1) || v.canScrollHorizontally(-1) || v is HeroPager || v is SwipeCard ||
            v is android.widget.AbsSeekBar || v is android.widget.EditText
        ) return true
        return v is ViewGroup && (0 until v.childCount).any { ownsSideways(v.getChildAt(it), x, y) }
    }
}
