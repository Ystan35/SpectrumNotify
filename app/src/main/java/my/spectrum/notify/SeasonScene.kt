package my.spectrum.notify

import android.app.Activity
import android.content.Context
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Shader
import android.os.PowerManager
import android.os.SystemClock
import android.text.Editable
import android.text.TextWatcher
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView

/** Home's header: [row] over the theme's drawing, a little taller, the tree between the date and "Aa". */
fun Activity.seasonHeader(row: LinearLayout): View {
    row.background = null
    row.setPadding(row.paddingLeft, row.paddingTop + dp(8), row.paddingRight, row.paddingBottom + dp(14))
    val scene = SeasonScene(this, Ui.set.id, Ui.pal)
    scene.addView(row, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
    val title = row.findViewWithTag<TextView>("headerTitle")
    val aa = row.findViewWithTag<View>("toolboxBtn")
    fun place() = scene.place(
        title.left + title.paddingLeft + title.paint.measureText(title.text, 0, title.text.length) + dp(4),
        aa.left.toFloat(),
        (title.top + title.baseline + dp(3)).toFloat(),
    )
    row.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> place() }
    // the date is often written after the first layout, and a text of the same height does not lay the row out again
    title.addTextChangedListener(object : TextWatcher {
        override fun afterTextChanged(s: Editable?) { title.post { place() } }
        override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
        override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
    })
    return scene
}

/** After this long without a touch the scene drops to rest. */
private const val REST_AFTER_MS = 60_000L
/** One step of the simulation. */
private const val STEP_MS = 1000f * DT
/** Asked for a little early, so the frame lands on the second refresh and not the third (at 60, 90 or 120 Hz). */
private const val FRAME_MS = 25L
private const val REST_FRAME_MS = 100L

/**
 * One theme's living header: sky, weather, scenery and one creature (see [World] and [Painter]), drawn with no image
 * files. By day with a light palette, by night with a dark one and in high contrast. Decoration only: TalkBack passes
 * over it; a tap on the scene starts the creature's best trick. It draws about 30 frames a second while its window is
 * shown, and a still picture with animations off, in battery saver, or where [moves] is false (the theme picker).
 */
open class SeasonScene(ctx: Context, private val season: String, private val pal: Palette, private val moves: Boolean = true) : FrameLayout(ctx) {
    private val night = pal.dark || pal.highContrast
    internal val colours = SceneColours(season, night, pal.highContrast)
    internal val world = World(season, night, pal.highContrast)
    internal val painter = Painter(world, colours)
    private val sky = Paint()

    /** Where the tree may stand, in px; a negative right edge means the whole width. */
    internal var gapLeft = 0f
        private set
    private var gapRight = -1f
    private var wordsBottom = -1f
    private var unit = 1f        // px per box unit
    internal val hasTree get() = world.hasTree
    internal val sky2 get() = colours.sky2
    internal val lights get() = colours.lights
    internal val hillColour get() = colours.land

    private var running = false
    /** When the last frame was; -1 before the first. */
    private var last = -1L
    private var owed = 0f
    /** The one pending frame: asking again replaces it, so an extra redraw starts no second loop. */
    private val tick = Runnable { ticks++; invalidate() }
    internal var ticks = 0
        private set
    private var shown = Sky.CLEAR
    /** True while the world stands as a still picture was composed: it has not moved since. */
    private var posed = false
    /** True while another frame has been asked for. */
    internal var scheduled = false
        private set
    private var downX = 0f
    private var downY = 0f

    init {
        setWillNotDraw(false)
        tag = "seasonScene"
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        if (moves) {
            shown = Weather.sky(ctx)
            world.weather(shown, instantly = true)
        }
    }

    /** [left] and [right] bound the gap between the date and "Aa"; [bottom] is the lowest of the words, all in px. */
    fun place(left: Float, right: Float, bottom: Float = -1f) {
        if (left == gapLeft && right == gapRight && bottom == wordsBottom) return
        gapLeft = left; gapRight = right; wordsBottom = bottom
        arrange()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        sky.shader = LinearGradient(0f, 0f, 0f, h.toFloat(), pal.headerBand, colours.sky2, Shader.TileMode.CLAMP)
        arrange()
    }

    private fun arrange() {
        if (width <= 0 || height <= 0) return
        // a picker tile is short: it shows the lower part of the box, larger
        unit = height / (if (moves) 90f else 62f)
        val wide = width / unit
        if (!moves) world.layout(wide, 0f, wide, 0f, treeMax = .85f)
        else if (gapRight < 0f) world.layout(wide, 0f, wide, 0f)
        else {
            val words = if (wordsBottom < 0f) height * .7f else wordsBottom
            world.layout(wide, gapLeft / unit, gapRight / unit, 100f - (height - words) / unit)
        }
        // a header that moves waits for the words' place: a leap composed before it could cross them
        if (!running && (!moves || gapRight >= 0f)) compose()
        invalidate()
    }

    /** A still picture worth looking at: a few seconds in, the weather falling, the dolphin in mid leap. */
    internal fun settle() {
        if (!running) compose()
        invalidate()
    }

    private fun compose() {
        if (world.time > 0f) return
        run(if (moves) 120 else 45)   // a tile only needs its springs settled
        pose()
    }

    private fun pose() {
        if (world.harbour) { world.creature.start("leap"); run(24) }
        posed = true
    }

    /** [steps] of the simulation, a thirtieth of a second each. */
    internal fun run(steps: Int) {
        for (i in 0 until steps) { world.step(); painter.stepGrass() }
    }

    private fun mayMove(): Boolean = moves && !halted() && windowVisibility == View.VISIBLE && !context.animationsOff() &&
        (context.getSystemService(Context.POWER_SERVICE) as PowerManager?)?.isPowerSaveMode != true

    /** A further reason to stand still. */
    protected open fun halted() = false

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        look()
    }

    /** Back on screen: the weather and the animation setting are looked at again; a hidden window stops the frames. */
    override fun onWindowVisibilityChanged(visibility: Int) {
        super.onWindowVisibilityChanged(visibility)
        if (visibility == View.VISIBLE) look() else stop()
    }

    /** Battery saver can be switched on from the shade while Home is open. */
    override fun onWindowFocusChanged(hasWindowFocus: Boolean) {
        super.onWindowFocusChanged(hasWindowFocus)
        if (hasWindowFocus) look()
    }

    override fun onDetachedFromWindow() {
        stop()
        super.onDetachedFromWindow()
    }

    private fun stop() {
        running = false
        scheduled = false
        removeCallbacks(tick)
    }

    private fun look() {
        if (!moves) return
        touched()
        running = mayMove()
        // a change of weather fades in while it moves, and is simply there in a still picture
        val now = Weather.sky(context)
        world.weather(now, instantly = !running)
        // a still picture is composed again for another sky, or when the scene has moved since (the dolphin may be under)
        if (!running && world.time > 0f && (!posed || now != shown)) {
            if (now != shown) run(90)
            pose()
        }
        shown = now
        if (!running) stop()
        last = -1L; owed = 0f
        invalidate()
    }

    /** Steps the world up to [now]; after a stall it takes three steps at most and forgets the rest. */
    internal fun advance(now: Long) {
        world.resting = now - touchedAt > REST_AFTER_MS
        if (!running) return
        if (last >= 0L) owed += (now - last).coerceAtLeast(0L)
        last = now
        // at rest one step for every slow frame: a third of the speed, a slow drift
        if (world.resting) {
            if (owed >= REST_FRAME_MS * .75f) { owed = 0f; posed = false; run(1) }
            return
        }
        // to the nearest step, so frames of 33 and 34 ms each take exactly one
        var n = ((owed + STEP_MS / 2) / STEP_MS).toInt()
        if (n > 3) { n = 3; owed = 0f } else owed -= n * STEP_MS
        if (n > 0) posed = false
        run(n)
    }

    override fun onDraw(c: Canvas) {
        advance(drawingTime)
        c.drawRect(0f, 0f, width.toFloat(), height.toFloat(), sky)
        c.save()
        c.translate(0f, height - 100 * unit)
        c.scale(unit, unit)
        painter.draw(c)
        c.restore()
        next()
    }

    /** Asks for the frame after this one, if the scene moves. */
    protected fun next() {
        removeCallbacks(tick)
        scheduled = running
        if (running) postDelayed(tick, if (world.resting) REST_FRAME_MS else FRAME_MS)
    }

    /** A tap beside or under the words; the date and the icons keep their own taps. */
    override fun onTouchEvent(e: MotionEvent): Boolean {
        if (!moves) return super.onTouchEvent(e)
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                touched()
                downX = e.x; downY = e.y
                return gapRight < 0f || e.y > wordsBottom || (e.x > gapLeft && e.x < gapRight)
            }
            MotionEvent.ACTION_UP -> {
                val slop = 16 * resources.displayMetrics.density
                if (running && Math.abs(e.x - downX) < slop && Math.abs(e.y - downY) < slop) world.creature.tap()
                return true
            }
        }
        return true
    }

    companion object {
        private var touchedAt = 0L

        /** Home was touched or opened: the scenes wake from their rest. */
        fun touched() { touchedAt = SystemClock.uptimeMillis() }
    }
}
