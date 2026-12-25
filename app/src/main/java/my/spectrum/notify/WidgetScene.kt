package my.spectrum.notify

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.RectF
import android.graphics.Shader
import java.nio.ByteBuffer
import kotlin.math.max
import kotlin.math.min

/** What one still strip is drawn for: sizes in dp; [chipRight] 0 = no chip; [tile] = a 48dp button sits top right. */
internal data class Strip(val wDp: Int, val picDp: Int, val chipRight: Int, val chipBottom: Int, val tile: Boolean)

/**
 * The still picture at the top of a widget: the theme's header scene, drawn by [World] and [Painter]. Sky, hills, water,
 * clouds and rain may run off the edges; the creature, tree, lighthouse, coral, boat and moon are each drawn whole or
 * left out, and never under the chip or the button. Transparent under the gentle curve where the plain panel starts.
 */
internal object WidgetScene {
    /** Under 1 MB a bitmap, whatever the widget's size. */
    private const val MAX_BYTES = 900_000

    fun scaleFor(wDp: Int, hDp: Int, density: Float): Float =
        min(density, kotlin.math.sqrt(MAX_BYTES / (4f * max(1, wDp) * max(1, hDp))))

    fun draw(theme: String, pal: Palette, sky: Sky, s: Strip, density: Float, radiusDp: Float): Bitmap {
        val night = pal.dark || pal.highContrast
        val hDp = s.picDp + 2
        val d = scaleFor(s.wDp, hDp, density)
        val bmp = Bitmap.createBitmap(max(1, (s.wDp * d).toInt()), max(1, (hDp * d).toInt()), Bitmap.Config.ARGB_8888)
        val world = World(theme, night, pal.highContrast)
        world.weather(sky, instantly = true)
        world.layout(370f, 0f, 370f, 0f)
        val painter = Painter(world, SceneColours(theme, night, pal.highContrast))
        for (i in 0 until 45) { world.step(); painter.stepGrass() }
        if (world.harbour) { world.creature.start("leap"); for (i in 0 until 24) { world.step(); painter.stepGrass() } }

        val c = Canvas(bmp)
        c.scale(d, d)
        val w = s.wDp.toFloat()
        val pic = s.picDp.toFloat()
        val big = s.picDp >= 90
        val k = if (big) 1.25f else .9f
        val foot = pic - 4
        val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        paint.shader = LinearGradient(0f, 0f, 0f, pic, pal.headerBand, painter.colours.sky2, Shader.TileMode.CLAMP)
        c.drawRect(0f, 0f, w, hDp.toFloat(), paint)
        paint.shader = null

        /** Box units stretched over the width, with box height [y] at [base] dp. */
        fun inBox(base: Float, y: Float, part: ScenePart) {
            c.save(); c.translate(0f, base - y * k); c.scale(w / 370f, k); painter.part(c, part); c.restore()
        }
        fun dot(x: Float, y: Float, r: Float, colour: Int, alpha: Float = 1f) {
            paint.color = colour; paint.alpha = (255 * alpha).toInt(); c.drawCircle(x, y, r, paint); paint.alpha = 255
        }
        val clear = 1 - world.cloud * .85f
        if (night) {
            val r = java.util.Random(7)
            for (i in 0 until s.wDp / 14) dot(r.nextFloat() * w, r.nextFloat() * pic * .7f, .4f + r.nextFloat() * .6f, -1, (.3f + r.nextFloat() * .5f) * clear)
        }
        if (world.winter && night) inBox(pic, 56f, ScenePart.LIGHTS)
        if (world.cloud > .01f) { c.save(); c.scale(w / 450f, w / 450f); painter.part(c, ScenePart.CLOUDS); c.restore() }
        when {
            world.aqua -> inBox(foot, 93f, ScenePart.SEA_FLOOR)
            world.harbour -> inBox(foot - 3, 88f, ScenePart.WATER)
            else -> inBox(foot, 94f, ScenePart.HILLS)
        }

        // ---- what must be whole
        val chip = if (s.chipRight > 0) RectF(12f, 8f, s.chipRight.toFloat(), s.chipBottom.toFloat()) else null
        val tile = if (s.tile) RectF(w - 60, 4f, w - 12, 52f) else null
        val placed = ArrayList<RectF>()
        val x0 = if (big) 12f else if (chip != null) s.chipRight + 5f else 12f
        val x1 = if (big) w - 10 else if (tile != null) w - 63 else w - 6
        fun topAt(a: Float, b: Float) = if (tile != null && b > tile.left) tile.bottom + 3 else if (chip != null && a < chip.right) chip.bottom + 4 else 5f
        val top = if (big) max(if (tile != null) 55f else 5f, if (chip != null) chip.bottom + 4 else 5f) else 5f
        fun fit(b: RectF, want: Float, maxW: Float, from: Float) = min(want, min(maxW / b.width(), (foot + 1 - from) / b.height()))
        fun put(part: ScenePart, b: RectF, left: Float, bottom: Float, scale: Float) {
            if (scale <= 0f) return
            c.save()
            c.translate(left - b.left * scale, bottom - b.bottom * scale)
            c.scale(scale, scale)
            painter.part(c, part)
            c.restore()
            placed.add(RectF(left, bottom - b.height() * scale, left + b.width() * scale, bottom))
        }
        val size = when (theme) { "sakura", "autumn" -> 1.2f; "summer" -> 1.6f; "winter", "aqua" -> 1.3f; else -> 1f }
        // where a part has paint does not depend on the widget's size
        fun boundsOf(part: ScenePart) = synchronized(found) {
            found.getOrPut("$theme $night ${pal.highContrast} $sky $part") { bounds(painter, part) ?: RectF() }
        }.takeUnless { it.isEmpty }
        val me = boundsOf(ScenePart.CREATURE)
        val thing = boundsOf(ScenePart.THING)
        val ground = if (world.harbour) foot - 1 else foot + 1
        if (me != null && x1 - x0 > 8 && foot + 1 - top > 8) {
            val ms = fit(me, size * k, x1 - x0, top)
            val mw = me.width() * ms
            var ts = 0f
            var tw = 0f
            if (thing != null) {
                val want = (if (world.harbour) .95f else if (world.aqua) 1.1f else .75f) * (if (big) 1.3f else 1f)
                ts = fit(thing, want, x1 - x0, top)
                tw = thing.width() * ts
            }
            val room = x1 - x0 - mw - tw - 4
            val both = thing != null && room >= 0 && (big || ts * thing.height() >= 18 && s.wDp > 200)
            val gap = if (both) min(36f, room * .3f) else 0f
            val left = if (both) x0 + (x1 - x0 - mw - gap - tw) * (if (big) .55f else .4f) else x0 + (x1 - x0 - mw) * .5f
            if (both) {
                val tl = left + mw + 4 + gap
                ts = fit(thing!!, ts, x1 - tl, max(top, topAt(tl, tl + tw)))
                put(ScenePart.THING, thing, tl, ground, ts)
            }
            put(ScenePart.CREATURE, me, left, ground + if (world.aqua) -3 else 0, ms)
            val boat = if (world.harbour && both) boundsOf(ScenePart.BOAT) else null
            if (boat != null) {
                val bs = fit(boat, k * .9f, 60f, 5f)
                val bx = x1 - boat.width() * bs - 2
                if (bx > left + mw + 8 && placed.none { it.right > bx - 4 }) put(ScenePart.BOAT, boat, bx, foot + 1, bs)
            }
        }
        // the moon or sun: whole and alone, or not at all
        if (world.cloud < .5f && !(world.winter && night) && !world.aqua) {
            val r = 7 * k
            for (mx in floatArrayOf(x1 - r - 4, x0 + r + 4, (x0 + x1) / 2)) {
                val box = RectF(mx - r - 3, 5f, mx + r + 3, 2 * r + 11)
                if (box.left < x0 || box.right > x1 || box.bottom > pic) continue
                if ((placed + listOfNotNull(chip, tile)).any { RectF.intersects(it, box) }) continue
                dot(mx, r + 8, r, argb(if (!night) 0xFFF4C2 else if (theme == "autumn") 0xFFC98A else 0xFFE9C4), 1 - world.cloud)
                break
            }
        }
        if (theme == "summer" && night) for ((u, v) in listOf(.1f to .45f, .55f to .25f, .9f to .6f)) {
            val fx = x0 + u * (x1 - x0)
            dot(fx, v * foot, 4f, argb(0xD8FF7A), .3f); dot(fx, v * foot, 1.3f, argb(0xEFFFA8))
        }
        // ---- rain or snow over it, the water's front, then the cut to the panel
        if (!world.aqua) { c.save(); c.scale(k, k); painter.part(c, ScenePart.RAIN); c.restore() }
        if (world.harbour) inBox(foot - 3, 88f, ScenePart.WATER_FRONT)
        paint.xfermode = PorterDuffXfermode(PorterDuff.Mode.CLEAR)
        c.drawPath(Path().apply {
            moveTo(0f, pic + 1); quadTo(w * .3f, pic - 3, w * .65f, pic); quadTo(w * .85f, pic + 2, w, pic - 1)
            lineTo(w, pic + 8); lineTo(0f, pic + 8); close()
        }, paint)
        // the widget's round top corners (launchers before Android 12 do not clip them)
        c.drawPath(Path().apply {
            addRect(0f, 0f, w, radiusDp, Path.Direction.CW)
            op(Path().apply { addRoundRect(RectF(0f, 0f, w, 3 * radiusDp), radiusDp, radiusDp, Path.Direction.CW) }, Path.Op.DIFFERENCE)
        }, paint)
        return bmp
    }

    private const val BX = -60f
    private const val BY = -60f
    private const val BS = 2f
    /** [bounds] already measured; empty = the part draws nothing. */
    private val found = HashMap<String, RectF>()

    /** Where [part] has paint, in box units, found by drawing it alone; null when it draws nothing. */
    private fun bounds(painter: Painter, part: ScenePart): RectF? {
        val bw = 960
        val bh = 420
        val b = Bitmap.createBitmap(bw, bh, Bitmap.Config.ALPHA_8)
        val c = Canvas(b)
        c.scale(BS, BS)
        c.translate(-BX, -BY)
        painter.part(c, part)
        val row = b.rowBytes
        val px = ByteArray(row * bh)
        b.copyPixelsToBuffer(ByteBuffer.wrap(px))
        b.recycle()
        var x0 = bw; var y0 = bh; var x1 = -1; var y1 = -1
        for (y in 0 until bh) for (x in 0 until bw) if ((px[y * row + x].toInt() and 0xFF) > 60) {
            if (x < x0) x0 = x
            if (x > x1) x1 = x
            if (y < y0) y0 = y
            if (y > y1) y1 = y
        }
        return if (x1 < 0) null else RectF(x0 / BS + BX, y0 / BS + BY, (x1 + 1) / BS + BX, (y1 + 1) / BS + BY)
    }
}
