package my.spectrum.notify

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.graphics.Canvas
import android.graphics.Paint
import android.os.SystemClock
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView

/** The one check a person asked for (a pull, Home's button, Retry): every page reads the same state. */
object PullCheck {
    /** [reason] is the second line under the words; [going] = not ended yet. */
    class Result(val words: String, val reason: String = "", val ok: Boolean = false, val going: Boolean = false, val at: Long = SystemClock.elapsedRealtime())

    private const val SLOW_MS = 45_000L
    /** Tests put their own here: WorkManager does not start without Gradle. */
    var enqueue: (Context) -> Unit = { Scheduler.checkByHand(it) }
    private var startedAt = 0L
    private var base = 0L
    var last: Result? = null

    private fun marker(ctx: Context) = ctx.getSharedPreferences("health", Context.MODE_PRIVATE).getLong("handDoneMs", 0L)

    /** Starts a check, or opens the sign-in; null = there is nothing to show on the page. */
    fun start(a: Activity): Boolean {
        val p = Prefs(a)
        if (!p.loggedIn) { a.startActivity(Intent(a, SettingsActivity::class.java)); return false }
        if ("invalidtoken" in p.lastError) { a.startActivity(Intent(a, LoginWebActivity::class.java)); return false }
        if (running(a)) return true
        val online = try { a.getSystemService(android.net.ConnectivityManager::class.java)?.activeNetwork != null } catch (_: Exception) { true }
        if (!online) {
            last = Result("No internet connection", "The app checks again once you are online.")
            return true
        }
        base = marker(a)
        startedAt = SystemClock.elapsedRealtime()
        last = null
        enqueue(a)
        return true
    }

    /** True while the check runs; the call that finds it ended records how it went. */
    fun running(ctx: Context): Boolean {
        if (startedAt == 0L) return false
        val done = marker(ctx) != base
        if (!done && SystemClock.elapsedRealtime() - startedAt <= SLOW_MS) return true
        startedAt = 0L
        val error = Prefs(ctx).lastError
        last = when {
            !done -> Result("Still checking in the background", going = true)
            error.isEmpty() -> Result("Up to date", ok = true)
            "invalidtoken" in error -> Result("Spectrum ended this app's login", "Pull again to log in.")
            // an error with no plain words would show as raw text (codes, addresses): left out, as on Home
            else -> Result("Couldn't reach Spectrum", Checker.friendly(error).takeIf { it != error }.orEmpty().take(90))
        }
        try { AppWidgets.updateAll(ctx) } catch (_: Exception) { }
        return false
    }

    fun resetForTest() { startedAt = 0L; last = null }
}

/**
 * A page that pulls down: a strip opens between the header and [page] and pushes it, so nothing lies over the text.
 * It intercepts from above the ScrollView, so a pull counts wherever the finger starts.
 */
class PullLayout(private val a: Activity, private val page: ScrollView) : LinearLayout(a) {
    private enum class State { HIDDEN, PULL, READY, CHECKING, RESULT }

    val state: String get() = mode.name
    private var mode = State.HIDDEN

    /** A check started or ended: the page redraws its own data. */
    var onChange: () -> Unit = {}

    private val strip = LinearLayout(a)
    private val content = LinearLayout(a)
    private val icon = PullIcon(a)
    val words: TextView = a.tv("", Type.BODY_L, Ui.TEXT, true)
    val sub: TextView = a.tv("", Type.CAPTION, Ui.DIM)

    private val slop = ViewConfiguration.get(a).scaledTouchSlop
    private var downX = 0f
    private var downY = 0f
    private var armed = false
    private var dragging = false
    private var anim: android.animation.ValueAnimator? = null

    init {
        orientation = VERTICAL
        content.orientation = HORIZONTAL
        content.gravity = Gravity.CENTER_VERTICAL
        content.setPadding(a.dp(20), a.dp(8), a.dp(20), a.dp(8))
        content.minimumHeight = a.dp(64)
        content.addView(icon, LayoutParams(a.dp(40), a.dp(40)).apply { rightMargin = a.dp(14) })
        val lines = LinearLayout(a).apply { orientation = VERTICAL }
        words.accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        lines.addView(words)
        lines.addView(sub)
        content.addView(lines, LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        // bottom-aligned, so the strip slides out from under the header
        strip.gravity = Gravity.BOTTOM
        strip.addView(content, LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        strip.visibility = View.GONE
        addView(strip, LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0))
        addView(page, LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        // without the gesture: TalkBack's actions menu, on the page and on its title
        page.accessibilityDelegate = refreshAction()
    }

    fun refreshAction() = object : View.AccessibilityDelegate() {
        override fun onInitializeAccessibilityNodeInfo(host: View, info: AccessibilityNodeInfo) {
            super.onInitializeAccessibilityNodeInfo(host, info)
            info.addAction(AccessibilityNodeInfo.AccessibilityAction(android.R.id.button1, "Check Spectrum now"))
        }

        override fun performAccessibilityAction(host: View, action: Int, args: android.os.Bundle?): Boolean {
            if (action != android.R.id.button1) return super.performAccessibilityAction(host, action, args)
            check()
            return true
        }
    }

    /** Starts the check the person asked for and shows it. */
    fun check() {
        if (!PullCheck.start(a)) { close(); return }
        if (PullCheck.running(a)) { showChecking(); onChange() }
        else PullCheck.last?.let { showResult(it) }
    }

    // ------------------------------------------------------------ touch
    override fun onInterceptTouchEvent(ev: MotionEvent): Boolean {
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downX = ev.x; downY = ev.y; dragging = false
                armed = mode == State.HIDDEN && !page.canScrollVertically(-1) && !scrollsUp(page, ev.x, ev.y - page.top)
            }
            MotionEvent.ACTION_POINTER_DOWN -> armed = false
            MotionEvent.ACTION_MOVE -> if (armed) {
                val dx = Math.abs(ev.x - downX)
                val dy = ev.y - downY
                // a long press came first: the drag belongs to what was pressed (text selection)
                if (ev.eventTime - ev.downTime >= ViewConfiguration.getLongPressTimeout()) armed = false
                else if (dy > slop && dy > dx) {
                    armed = false; dragging = true
                    parent?.requestDisallowInterceptTouchEvent(true)
                    words.visibility = View.VISIBLE
                    pullTo(dy - slop)
                } else if (dx > slop || dy < -slop) armed = false
            }
        }
        return dragging
    }

    override fun onTouchEvent(ev: MotionEvent): Boolean {
        if (!dragging) return super.onTouchEvent(ev)
        when (ev.actionMasked) {
            MotionEvent.ACTION_MOVE -> pullTo(ev.y - downY - slop)
            MotionEvent.ACTION_POINTER_DOWN, MotionEvent.ACTION_CANCEL -> { dragging = false; close() }
            MotionEvent.ACTION_UP -> {
                dragging = false
                if (mode == State.READY) check() else close()
            }
        }
        return true
    }

    /** Something under the finger still has its own way up (a long text box, a list inside the page). */
    private fun scrollsUp(v: ViewGroup, x: Float, y: Float): Boolean {
        for (i in v.childCount - 1 downTo 0) {
            val c = v.getChildAt(i)
            val cx = x + v.scrollX - c.left - c.translationX
            val cy = y + v.scrollY - c.top - c.translationY
            if (c.visibility != View.VISIBLE || cx < 0 || cy < 0 || cx >= c.width || cy >= c.height) continue
            if (c.canScrollVertically(-1) || (c is ViewGroup && scrollsUp(c, cx, cy))) return true
        }
        return false
    }

    // ------------------------------------------------------------ the strip
    private fun openHeight(): Int {
        val w = if (width > 0) width else resources.displayMetrics.widthPixels
        content.measure(MeasureSpec.makeMeasureSpec(w, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED))
        return maxOf(a.dp(64), content.measuredHeight)
    }

    private fun setHeight(h: Int) {
        strip.visibility = if (h > 0) View.VISIBLE else View.GONE
        strip.layoutParams = strip.layoutParams.apply { height = h }
    }

    private fun pullTo(finger: Float) {
        anim?.cancel()
        val trigger = maxOf(a.dp(72), openHeight())
        val half = maxOf(0f, finger) * 0.5f
        val h = if (half <= trigger) half else trigger + (half - trigger) * 0.3f
        val ready = h >= trigger
        if (ready && mode != State.READY) performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
        mode = if (ready) State.READY else State.PULL
        val ts = Prefs(a).lastRunTs
        say(if (ready) "Let go to check" else "Pull down to check Spectrum",
            if (ts == 0L) "Not checked yet" else "Last checked ${ago(ts)}")
        icon.show(if (ready) PullIcon.READY else PullIcon.PULL, h / trigger)
        setHeight(h.toInt())
    }

    private fun say(title: String, second: String) {
        if (words.text.toString() != title) words.text = title
        if (sub.text.toString() != second) sub.text = second
        sub.visibility = if (second.isEmpty()) View.GONE else View.VISIBLE
    }

    private fun showChecking() {
        removeCallbacks(closer)
        mode = State.CHECKING
        say("Checking Spectrum…", "")
        icon.show(PullIcon.CHECKING, 1f)
        slideTo(openHeight())
        removeCallbacks(watch); postDelayed(watch, 500)
    }

    private fun showResult(r: PullCheck.Result) {
        removeCallbacks(watch)
        mode = State.RESULT
        say(r.words, r.reason)
        icon.show(if (r.ok) PullIcon.OK else if (r.going) PullIcon.CHECKING else PullIcon.FAILED, 1f)
        slideTo(openHeight())
        removeCallbacks(closer); postDelayed(closer, 1500)
    }

    private val closer = Runnable { close() }

    private val watch = object : Runnable {
        override fun run() {
            if (mode != State.CHECKING) return
            if (PullCheck.running(a)) postDelayed(this, 500) else sync()
        }
    }

    /** Matches the strip to the shared state: on coming back to a page, and while a check runs. */
    fun sync() {
        if (PullCheck.running(a)) { if (mode != State.CHECKING) { showChecking(); onChange() } else { removeCallbacks(watch); postDelayed(watch, 500) } }
        else if (mode == State.CHECKING) {
            val r = PullCheck.last
            if (r != null && SystemClock.elapsedRealtime() - r.at < 5000) showResult(r) else close()
            onChange()
        }
    }

    override fun onWindowVisibilityChanged(visibility: Int) {
        super.onWindowVisibilityChanged(visibility)
        if (visibility == View.VISIBLE) sync() else removeCallbacks(watch)
    }

    private fun close() {
        removeCallbacks(watch)
        mode = State.HIDDEN
        slideTo(0)
    }

    private fun slideTo(h: Int) {
        anim?.cancel()
        val from = if (strip.visibility == View.GONE) 0 else strip.layoutParams.height
        if (a.animationsOff() || from == h) { setHeight(h); return }
        anim = android.animation.ValueAnimator.ofInt(from, h).apply {
            duration = 200
            interpolator = android.view.animation.PathInterpolator(0.23f, 1f, 0.32f, 1f)
            addUpdateListener { setHeight(it.animatedValue as Int) }
            start()
        }
    }
}

/** The 40dp round mark: a ring that fills with the pull and turns while checking, around an arrow, tick or cross. */
private class PullIcon(ctx: Context) : View(ctx) {
    private var kind = PULL
    private var filled = 0f
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND }

    fun show(k: Int, f: Float) {
        kind = k; filled = f.coerceIn(0f, 1f)
        invalidate()
    }

    override fun onDraw(c: Canvas) {
        val u = width / 40f
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = 3 * u
        paint.color = Ui.BORDER
        c.drawCircle(20 * u, 20 * u, 18 * u, paint)
        val ink = when (kind) { PULL -> Ui.DIM; OK -> Ui.GREEN; FAILED -> Ui.RED; else -> Ui.CYAN }
        paint.color = ink
        val turning = kind == CHECKING && !context.animationsOff()
        val start = if (turning) (SystemClock.uptimeMillis() % 900) * 0.4f - 90f else -90f
        // still ring when animations are off: the words say it
        c.drawArc(2 * u, 2 * u, 38 * u, 38 * u, start, if (kind == CHECKING) 270f else 360f * filled, false, paint)
        paint.strokeWidth = 2.5f * u
        fun line(x1: Int, y1: Int, x2: Int, y2: Int) = c.drawLine(x1 * u, y1 * u, x2 * u, y2 * u, paint)
        when (kind) {
            PULL -> { line(20, 12, 20, 28); line(13, 21, 20, 28); line(27, 21, 20, 28) }
            READY -> { line(20, 12, 20, 28); line(13, 19, 20, 12); line(27, 19, 20, 12) }
            OK -> { line(12, 21, 18, 27); line(18, 27, 29, 15) }
            FAILED -> { line(14, 14, 26, 26); line(26, 14, 14, 26) }
        }
        if (turning) postInvalidateOnAnimation()
    }

    companion object { const val PULL = 0; const val READY = 1; const val CHECKING = 2; const val OK = 3; const val FAILED = 4 }
}

fun findPull(v: View): PullLayout? = v as? PullLayout
    ?: (v as? ViewGroup)?.let { g -> (0 until g.childCount).firstNotNullOfOrNull { findPull(g.getChildAt(it)) } }
