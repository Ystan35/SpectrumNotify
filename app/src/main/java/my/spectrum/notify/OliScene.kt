package my.spectrum.notify

import android.content.Context
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Shader
import android.view.MotionEvent
import android.view.View

/** The backdrop of Oli's chat: the theme's header scene, tall. Plain with High contrast or when switched off. */
object OliScene {
    private fun prefs(ctx: Context) = ctx.applicationContext.getSharedPreferences("settings", Context.MODE_PRIVATE)

    fun plain(ctx: Context): Boolean = prefs(ctx).getBoolean("oliPlain", false)
    fun setPlain(ctx: Context, on: Boolean) = prefs(ctx).edit().putBoolean("oliPlain", on).apply()

    fun hidden(ctx: Context): Boolean = plain(ctx) || Prefs(ctx).highContrast

    internal fun view(ctx: Context): OliSceneView? = if (hidden(ctx)) null else OliSceneView(ctx, Ui.set.id, Ui.pal)

    /** A solid backing for words and icons that would lie straight on the picture. */
    internal fun back(v: View) { v.background = roundBg(Ui.RAISED, Ui.BORDER, v.context, Radius.MD) }
}

/** One px of the scene's box, in dp. */
private const val UNIT_DP = 1.6f
/** The box stands this far up, so the chips and the message box do not cover the ground and what stands on it. */
private const val FOOT_DP = 92f
/** The sun or moon sits under the title line. */
private const val SKY_DP = 40f

/**
 * [SeasonScene]'s world in a tall view: a calm sky over most of it, the ground or sea and what stands there low down.
 * It keeps the tallest height it has had at this width, drawn from the top, so the keyboard cuts it off and nothing moves.
 */
internal class OliSceneView(ctx: Context, private val season: String, private val pal: Palette) : SeasonScene(ctx, season, pal) {
    private val d = resources.displayMetrics.density
    private val unit = UNIT_DP * d
    private var wideAt = 0
    internal var tall = 0
        private set

    // pale by day, deep by night
    internal val top = if (pal.dark) pal.background else blend(colours.sky2, pal.surface, if (season == "harbour") 0x24 else 0x70)
    internal val low = blend(colours.sky2, pal.background, if (pal.dark) 0x80 else if (season == "harbour") 0x44 else 0xE0)
    private val sky = Paint()
    /** Sky colour laid over the ground, so it stays behind the chat. */
    private val haze = Paint().apply { color = low; alpha = if (pal.dark) 0x50 else 0x48 }
    private val earth = Paint().apply { color = colours.land.last() }

    init {
        tag = "oliScene"
        painter.low = true
    }

    override fun halted() = FloatingOli.still(context)

    fun roundedTo(px: Float) {
        outlineProvider = object : android.view.ViewOutlineProvider() {
            override fun getOutline(v: View, o: android.graphics.Outline) = o.setRoundRect(0, 0, v.width, v.height, px)
        }
        clipToOutline = true
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        if (w <= 0 || h <= 0 || (w == wideAt && h <= tall)) return
        wideAt = w; tall = h
        sky.shader = LinearGradient(0f, 0f, 0f, h.toFloat(), top, low, Shader.TileMode.CLAMP)
        val wide = w / unit
        // the tree (lighthouse, coral) on the right, clear of Oli's wide bubbles; no words to keep clear of
        world.layout(wide, wide - minOf(wide * .45f, 110f), wide - 4f, 0f)
        settle()
    }

    override fun onDraw(c: Canvas) {
        advance(drawingTime)
        val w = width.toFloat()
        c.drawRect(0f, 0f, w, height.toFloat(), sky)
        c.save()
        c.translate(0f, SKY_DP * d)
        c.scale(unit, unit)
        if (world.winter && world.night) painter.part(c, ScenePart.LIGHTS)
        painter.part(c, ScenePart.SKY)
        painter.part(c, ScenePart.CLOUDS)
        c.restore()
        val floor = tall - FOOT_DP * d
        c.drawRect(0f, floor - 1, w, tall.toFloat(), earth)
        c.save()
        c.translate(0f, floor - 100 * unit)
        c.clipRect(0f, -40 * unit, w, 100 * unit)
        c.scale(unit, unit)
        painter.draw(c)
        c.restore()
        c.drawRect(0f, floor - 100 * unit, w, tall.toFloat(), haze)
        next()
    }

    /** Touches pass through. */
    @android.annotation.SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(e: MotionEvent): Boolean = false
}
