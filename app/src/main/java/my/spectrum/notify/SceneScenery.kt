package my.spectrum.notify

import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Shader
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

private class Grass(val at: Float, val h: Float, val phase: Float) { val s = Spring() }
private class Star(val x: Float, val y: Float, val r: Float, val phase: Float)

/** The colours of one scene by day or by night; the sky's top is the palette's header band. */
internal class SceneColours(theme: String, private val night: Boolean, highContrast: Boolean) {
    private fun c(vararg v: Long) = IntArray(v.size) { argb(v[it]) }
    private fun pick(dark: IntArray, light: IntArray) = if (night) dark else light

    /** The sky's lower colour. */
    val sky2 = argb(when (theme) {
        "sakura" -> if (night) 0x4A2560 else 0xFDE6EA
        "summer" -> if (night) 0x17452E else 0xDFF3E4
        "autumn" -> if (night) 0x943A14 else 0xFCE0A6
        "winter" -> if (night) 0x13384A else 0xD9EAF7
        "aqua" -> if (night) 0x0B6070 else 0xCFF3EE
        else -> if (night) 0x234A8C else 0x376FAE
    })
    /** The hills from back to front; in Harbour the water, in Aqua the sea bed. */
    val land: IntArray = when (theme) {
        "sakura" -> pick(c(0x33235C, 0x241A45, 0x1A1335), c(0xF3C3CE, 0xC9D9A8, 0xA8C686))
        "summer" -> pick(c(0x123B2B, 0x0F2F22, 0x0B2419), c(0xC3E6B4, 0x93CC6E, 0x6DB34F))
        "autumn" -> pick(c(0x5A2230, 0x3A1728, 0x26101C), c(0xF7CE83, 0xEFAE55, 0xDB8A35))
        "winter" -> pick(c(0x12303F, 0x1C3C4C, 0x2A4C5C), c(0xC3D9EC, 0xE9F3FA, 0xFFFFFF))
        "aqua" -> pick(c(0x355A5E), c(0xEBD9A4))
        else -> pick(c(0x27558F, 0x1F4A86, 0x183D72), c(0x3F9BD0, 0x2A7FBE, 0x1F6AA8))
    }
    val crown: Int = argb(when (theme) {
        "sakura" -> if (night) 0xA94A7C else 0xE9869F
        "summer" -> if (night) 0x1C5A34 else 0x3F8F36
        else -> if (night) 0x93331A else 0xC9501A
    })
    val dabs: IntArray = when (theme) {
        "sakura" -> pick(c(0xC95A8E, 0xF488B5, 0xFFC6DD), c(0xE9869F, 0xF5A9BC, 0xFFD5DF))
        "summer" -> pick(c(0x236B3D, 0x35864A, 0x62B35C), c(0x3F8F36, 0x5FB04A, 0x93D06C))
        else -> pick(c(0xB8461F, 0xE56F2C, 0xFFB04F), c(0xC9501A, 0xE8762A, 0xFFB347))
    }
    val bark = argb(when (theme) {
        "sakura" -> if (night) 0x76507E else 0x6B4430
        "summer" -> if (night) 0x58472F else 0x6B4430
        "autumn" -> if (night) 0x6A3A34 else 0x6B4430
        else -> if (night) 0x7896A6 else 0x5B5560
    })
    val blade = argb(when (theme) {
        "sakura" -> if (night) 0x3D2C66 else 0x86AA63
        "summer" -> if (night) 0x1F5A37 else 0x4E9436
        else -> if (night) 0x6A2C28 else 0xB56A1F
    })
    /** Winter's two bands of northern lights: fainter in high contrast, so white words over them stay at 7:1. */
    val lights = if (highContrast) intArrayOf(0x233FE0A8, 0x278E7BFF) else intArrayOf(0x3A3FE0A8, 0x318E7BFF)
}

/** One thing of a scene, for [Painter.part]. */
internal enum class ScenePart { SKY, LIGHTS, CLOUDS, SEA_FLOOR, HILLS, WATER, WATER_FRONT, THING, BOAT, CREATURE, RAIN }

/**
 * Draws a [World] in box units on a canvas already scaled to them. The paths and shaders are made once. [bare]
 * leaves out sky, hills, water, rain and clouds, which may lie behind the words: what is left may not.
 */
internal class Painter(private val w: World, val colours: SceneColours) {
    private val pen = Pen()
    private val random = java.util.Random(w.theme.hashCode().toLong())
    private val stars = Array(26) { Star(random.nextFloat(), 12 + random.nextFloat() * 30, .5f + random.nextFloat() * .6f, random.nextFloat() * TAU) }
    private val grass = Array(110) { Grass(4 + it * 11 + random.nextFloat() * 7, 2.4f + random.nextFloat() * 3, random.nextFloat() * TAU) }
    private var grassAt = 0f
    /** Only the ground or sea and what stands there: no sky, clouds or rain (Oli's tall backdrop draws its own). */
    var low = false

    private val farHill = hill(70f, 80f, 48f, 170f, 68f, 260f, 88f, 56f)
    private val midHill = hill(90f, 110f, 76f, 210f, 86f, 310f, 96f, 82f)
    private val frontHill = hill(97f, 120f, 86f, 215f, 92f, 310f, 98f, 93f)
    private val frontEdge = Path().apply { moveTo(0f, 97f); quadTo(120f, 86f, 215f, 92f); quadTo(310f, 98f, 370f, 93f) }
    private val puff = Path().apply {
        for (p in arrayOf(floatArrayOf(-28f, 4f, 11f), floatArrayOf(-12f, -1f, 15f), floatArrayOf(9f, -4f, 18f), floatArrayOf(29f, 1f, 13f), floatArrayOf(43f, 6f, 8f)))
            addCircle(p[0], p[1], p[2], Path.Direction.CW)
    }
    private val moon = Path().apply {
        addCircle(0f, 0f, 10f, Path.Direction.CW)
        // Summer's is a crescent
        if (w.theme == "summer") op(Path().apply { addCircle(5f, -4f, 8.5f, Path.Direction.CW) }, Path.Op.DIFFERENCE)
    }
    private val aurora = Array(2) { band ->
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            val c = colours.lights[band]
            shader = LinearGradient(0f, 12f, 0f, 46f, intArrayOf(c and 0xFFFFFF, c, c and 0xFFFFFF), floatArrayOf(0f, .55f, 1f), Shader.TileMode.CLAMP)
        }
    }
    private val overcast = Paint().apply {
        shader = LinearGradient(0f, 10f, 0f, 50f, 0x00021022, argb(0x021022), Shader.TileMode.CLAMP)
    }
    private val beam = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        shader = LinearGradient(0f, 0f, 120f, 0f, argb(0xFFE9A8), 0x00FFE9A8, Shader.TileMode.CLAMP)
    }

    private fun hill(y0: Float, cx: Float, cy: Float, x1: Float, y1: Float, cx2: Float, cy2: Float, y2: Float) = Path().apply {
        moveTo(0f, y0); quadTo(cx, cy, x1, y1); quadTo(cx2, cy2, 370f, y2); lineTo(370f, 100f); lineTo(0f, 100f); close()
    }

    /** Grass bends to the wind, a little later the further along it is. */
    fun stepGrass() {
        for (g in grass) if (g.at <= w.width) g.s.step(w.windAgo(.25f + g.at / 900) * .09f, 55f, 6f, DT)
        grassAt = w.time
    }

    fun draw(canvas: Canvas, bare: Boolean = false) {
        pen.canvas = canvas
        pen.alpha = 1f
        when {
            w.aqua -> sea(bare)
            w.harbour -> harbour(bare)
            else -> land(bare)
        }
    }

    // ------------------------------------------------------------ one thing at a time (the widgets' still pictures)

    /** Draws one [part] on [canvas], in box units, so a small picture can place each thing whole. */
    internal fun part(canvas: Canvas, part: ScenePart) {
        pen.canvas = canvas
        pen.alpha = 1f
        when (part) {
            ScenePart.SKY -> sky()
            ScenePart.LIGHTS -> northernLights()
            ScenePart.CLOUDS -> clouds()
            ScenePart.SEA_FLOOR -> seaFloor()
            ScenePart.HILLS -> { hills(farHill, colours.land[0]); hills(midHill, colours.land[1]); front(false) }
            ScenePart.WATER -> water(0)
            ScenePart.WATER_FRONT -> { water(1); water(2) }
            ScenePart.THING -> when {
                w.harbour -> lighthouse(beamed = false)
                w.aqua -> coral()
                else -> tree()
            }
            ScenePart.BOAT -> boat(w.creature as Dolphin)
            ScenePart.CREATURE -> w.creature.draw(pen)
            ScenePart.RAIN -> if (w.winter) snow(0, 2) else if (!w.aqua) rain(0, 2)
        }
        pen.alpha = 1f
    }

    // ------------------------------------------------------------ sky

    private fun sky() {
        val p = pen
        val clear = 1 - w.cloud * .8f
        if (w.night) {
            for (s in stars) {
                p.alpha = (.55f + .35f * sin(w.time * .8f + s.phase)) * clear
                val x = s.x * w.width
                if (w.keepClear(x, s.y) > 0 || s.y < w.wordsBottom - 30) p.dot(x, s.y, s.r, argb(0xFFFFFF))
            }
        }
        p.alpha = 1 - w.cloud * .6f
        if (w.winter && w.night) return
        val c = p.canvas
        c.save()
        c.translate(min(w.width - 30, max(w.width * .72f, w.gapRight + 6)), 24f)
        p.fill.color = argb(when {
            !w.night -> 0xFFF4C2
            w.theme == "autumn" -> 0xFFC98A
            w.theme == "summer" -> 0xFFF1C9
            else -> 0xFFE9C4
        })
        p.fill.alpha = (255 * p.alpha).toInt()
        if (w.night) c.drawPath(moon, p.fill)
        else {
            c.drawCircle(0f, 0f, 8.5f, p.fill)
            p.alpha *= .3f
            p.dot(0f, 0f, 13f, argb(0xFFF4C2))
        }
        c.restore()
        p.alpha = 1f
    }

    private fun northernLights() {
        val c = pen.canvas
        val path = pen.path
        for (k in 0..1) {
            path.rewind()
            var x = 0f
            val step = w.width / 16
            path.moveTo(0f, 30f)
            for (i in 0..16) {
                x = i * step
                path.lineTo(x, 14 + k * 8 + sin(x * .024f + w.time * .22f + k * 2) * 9 + sin(x * .061f - w.time * .35f) * 3)
            }
            for (i in 16 downTo 0) {
                x = i * step
                path.lineTo(x, 36 + k * 5 + sin(x * .021f + w.time * .17f + k) * 7)
            }
            path.close()
            aurora[k].alpha = (255 * (1 - w.cloud * .8f)).toInt()
            c.drawPath(path, aurora[k])
        }
    }

    /** Soft clouds with a lit upper edge; darker than the sky in high contrast, so white words stay at 7:1. */
    private fun clouds() {
        val cover = w.cloud
        if (cover < .01f) return
        val p = pen
        val c = p.canvas
        val storm = w.storm
        val body: Int; val lit: Int; val strength: Float
        if (w.highContrast) { body = argb(0x0A1024); lit = argb(0x3A4670); strength = .28f }
        else if (w.night) { body = argb(if (storm > .5f) 0x3A4262 else 0x4C5678); lit = argb(0x7C87B0); strength = .22f }
        else if (w.harbour && !low) { body = argb(0x2C578C); lit = argb(0x5C86BC); strength = .5f }   // white words by day too
        else { body = argb(if (storm > .5f) 0x9AA8BC else 0xF2F6FB); lit = argb(0xFFFFFF); strength = .55f }
        val n = ceil(w.width / 82).toInt() + 1
        val inward = 1 - smooth(cover)
        for (i in 0 until n) {
            val x = 24 + i * 82 + inward * (if (i < n / 2) -230 else 230) + sin(w.time * .08f + i * 2) * 14
            val y = if (i % 2 == 1) 16f else 23f
            c.save()
            c.translate(x, y)
            p.alpha = cover * strength * .35f
            c.save(); c.scale(1.12f, 1.12f); p.fillPath(body, puff); c.restore()
            p.alpha = cover * strength * .8f
            c.save(); c.translate(0f, -2f); p.fillPath(lit, puff); c.restore()
            p.alpha = cover * strength
            p.fillPath(body, puff)
            c.restore()
        }
        if (storm > .05f && !w.highContrast) {   // a slow, soft glow inside the clouds; never a flash
            val k = .5f + .5f * sin(w.time * .9f)
            for (ring in 0..2) {
                p.alpha = storm * (.014f + .035f * k * k)
                p.oval(w.width * .3f + sin(w.time * .23f) * 24, 20f, 44f - ring * 12, 20f - ring * 5, argb(0xDFE4FF))
                p.alpha = storm * (.014f + .028f * (1 - k) * (1 - k))
                p.oval(w.width * .75f, 22f, 40f - ring * 11, 18f - ring * 5, argb(0xDFE4FF))
            }
        }
        p.alpha = 1f
    }

    // ------------------------------------------------------------ rain, snow, splashes

    private fun rain(from: Int, to: Int) {
        if (w.rain < .01f) return
        val p = pen
        val n = w.rainDrops()
        val vx = w.windAgo(.1f) * (1.3f + w.storm * 1.4f)
        val colour = argb(if (w.night) 0xCFE4FF else 0x4A6C9A)
        for (z in from..to) {
            p.path.rewind()
            val long = 4 + z * 2.4f
            var i = z
            while (i < n) {
                val d = w.drops[i]
                i += 3
                if (w.keepClear(d.x, d.y) < .6f || w.keepClear(d.x, d.y - long) < .6f) continue
                p.path.moveTo(d.x, d.y)
                p.path.lineTo(d.x - vx * (.6f + z * .2f) * long / (95 + z * 40), d.y - long)
            }
            p.alpha = (if (z == 0) .24f else if (z == 1) .36f else .55f) * c01(w.rain * 2)
            p.strokePath(colour, if (z == 0) .45f else if (z == 1) .65f else .9f)
        }
        p.alpha = 1f
    }

    private fun snow(from: Int, to: Int) {
        val p = pen
        val n = w.snowFlakes()
        val colour = argb(if (w.night) 0xE2F5FF else 0xFFFFFF)
        val edge = argb(0x7E9DB8)
        for (z in from..to) {
            var i = z
            while (i < n) {
                val d = w.drops[i]
                i += 3
                p.alpha = (if (z == 0) .45f else if (z == 1) .7f else .92f) * w.keepClear(d.x, d.y)
                if (p.alpha <= .02f) continue
                val r = if (z == 0) .6f else if (z == 1) .95f else 1.45f
                if (!w.night) p.dot(d.x, d.y, r + .35f, edge)
                p.dot(d.x, d.y, r, colour)
            }
        }
        p.alpha = 1f
    }

    private fun particles() {
        val p = pen
        for (q in w.pool) {
            if (!q.on) continue
            val u = q.t / q.max
            p.alpha = (1 - u) * w.keepClear(q.x, q.y)
            when (q.kind) {
                DROP -> p.dot(q.x, q.y, q.r, q.colour)
                RING -> p.ring(q.x, q.y, .5f + q.r * u, .2f + q.r * u * .3f, q.colour, .6f)
                else -> { p.alpha = min(1f, (1 - u) * 3) * .85f * w.keepClear(q.x, q.y); p.ring(q.x, q.y, q.r, q.r, q.colour, .55f) }
            }
        }
        p.alpha = 1f
    }

    // ------------------------------------------------------------ land

    private fun hills(path: Path, colour: Int) {
        val c = pen.canvas
        c.save(); c.scale(w.width / 370f, 1f)
        pen.fillPath(colour, path)
        c.restore()
    }

    private fun front(bare: Boolean) {
        val p = pen
        if (!bare) hills(frontHill, colours.land[2])
        if (!w.winter) {
            p.path.rewind()
            for (g in grass) {
                if (g.at > w.width) break
                val y = w.ground(g.at) + 1.4f
                val dx = g.s.x * g.h * .22f + sin(w.time * 3 + g.phase) * .3f
                p.path.moveTo(g.at - 1.4f, y); p.path.quadTo(g.at - 1.1f, y - g.h * .6f, g.at - 1.6f + dx, y - g.h * .9f)
                p.path.moveTo(g.at, y); p.path.quadTo(g.at, y - g.h * .7f, g.at + dx * 1.3f, y - g.h)
            }
            p.strokePath(colours.blade, .9f)
        }
        val wet = w.wet
        if (wet > .02f && !w.winter && !bare) {   // the shine of a wet hill, and puddles
            val c = p.canvas
            c.save(); c.scale(w.width / 370f, 1f)
            p.alpha = wet * .34f
            p.strokePath(argb(0xBCD6FF), .8f, frontEdge)
            c.restore()
            for (i in 0..2) {
                val px = w.width * (if (i == 0) .26f else if (i == 1) .71f else .51f)
                val a = if (i == 2) 11f else 19f
                val y = w.ground(px) + 2.6f
                p.alpha = wet * .5f
                p.oval(px, y, a * wet, 2 * wet, argb(0x5D7FB8))
                val slide = sin(w.time + px) * 2
                p.line(px - a * .5f + slide, y - .5f, px + a * .2f + slide, y - .5f, argb(0xD6E8FF), .6f)
            }
            p.alpha = 1f
        }
    }

    private fun tree() {
        val p = pen
        val c = p.canvas
        c.save()
        c.translate(w.treeX(0f), w.treeY(0f))
        c.scale(w.treeScale, w.treeScale)
        for (b in BRANCHES) branch(b)
        if (w.winter) snowCaps()
        else {
            p.path.rewind()
            for (k in CLUMPS) p.path.addCircle(k[0] + w.bend(k[1]) + w.twig.x * .25f, k[1], k[2] * .82f, Path.Direction.CW)
            p.alpha = .92f
            p.fillPath(colours.crown)
            p.alpha = 1f
            for (d in w.dabs) {
                val a = d.angle + sin(w.time * d.freq * .7f + d.phase) * .25f
                p.oval(d.px, d.py, d.r, d.r * .62f, colours.dabs[d.tone], a)
            }
            // the low branch the squirrel sits on stays in front of the crown
            branch(BRANCHES[4])
        }
        c.restore()
    }

    private fun branch(b: FloatArray) =
        pen.quad(b[0] + w.bend(b[1]), b[1], b[2] + w.bend(b[3]), b[3], b[4] + w.bend(b[5]), b[5], colours.bark, b[6])

    private fun snowCaps() {
        val p = pen
        val colour = argb(if (w.night) 0xE3F6FF else 0xFFFFFF)
        for (i in 1 until BRANCHES.size) {
            val b = BRANCHES[i]
            val m = .62f; val n = 1 - m
            val x = n * n * (b[0] + w.bend(b[1])) + 2 * n * m * (b[2] + w.bend(b[3])) + m * m * (b[4] + w.bend(b[5]))
            val y = n * n * b[1] + 2 * n * m * b[3] + m * m * b[5]
            var up = kotlin.math.atan2(b[5] - b[1], b[4] - b[0])
            if (cos(up) < 0) up += PIF
            val len = kotlin.math.hypot(b[4] - b[0], b[5] - b[1])
            p.oval(x, y - b[6] * .55f - .3f, len * .2f + w.rain, 1.7f + w.rain * .6f, colour, up)
            p.oval(b[4] + w.bend(b[5]), b[5] - .8f, 2.4f + w.rain, 1.6f, colour)
        }
    }

    private fun leaves(front: Boolean) {
        val kind = w.leafKind ?: return
        val p = pen
        val c = p.canvas
        for (l in w.leaves) {
            if (l.state == 0 || (l.z == 2) != front) continue
            val alpha = (if (front) 1f else if (l.z > 0) .95f else .6f) * l.alpha * w.keepClear(l.x, l.y) * c01(l.t * 5 + (if (l.state == 2) 1 else 0))
            if (alpha <= .02f) continue
            val turn = cos(l.roll)
            val flat = (if (turn < 0) -1 else 1) * max(.16f, abs(turn))
            val half = l.length / 2
            c.save()
            c.translate(l.x, l.y); c.rotate(deg(l.a)); c.scale(1f, flat)
            p.alpha = alpha
            val path = p.path
            path.rewind()
            path.moveTo(-half, 0f)
            if (kind.petal) {
                path.cubicTo(-half * .4f, -half * 1.15f, half * .9f, -half, half, -half * .3f)
                path.lineTo(half * .6f, 0f); path.lineTo(half, half * .3f)
                path.cubicTo(half * .9f, half, -half * .4f, half * 1.15f, -half, 0f)
            } else {
                path.quadTo(-half * .3f, -half * 1.05f, half * .35f, -half * .55f)
                path.lineTo(half, 0f); path.lineTo(half * .35f, half * .55f)
                path.quadTo(-half * .3f, half * 1.05f, -half, 0f)
            }
            p.fillPath((if (turn < 0) kind.back else kind.face)[l.colour])
            if (!kind.petal) p.line(-half * 1.35f, 0f, half * .55f, 0f, argb(if (turn < 0) 0x8A4A22 else 0xFFD9A0), .35f)
            c.restore()
        }
        p.alpha = 1f
    }

    private fun land(bare: Boolean) {
        if (!bare) {
            if (!low) {
                sky()
                if (w.winter && w.night) northernLights()
                clouds()
            }
            hills(farHill, colours.land[0])
            hills(midHill, colours.land[1])
            if (!w.winter && !low) rain(0, 0)
        }
        if (w.winter) snow(0, 0)
        front(bare)
        leaves(false)
        if (w.hasTree) tree()
        val creature = w.creature
        if (creature.fits) creature.draw(pen)
        if (creature is Frog) creature.drawFlies(pen)
        leaves(true)
        particles()
        if (w.winter) snow(1, 2) else if (!bare && !low) rain(1, 2)
    }

    // ------------------------------------------------------------ harbour

    private fun harbour(bare: Boolean) {
        val p = pen
        val dolphin = w.creature as Dolphin
        if (!bare && !low) { sky(); clouds() }
        if (w.hasTree) lighthouse()   // it stands where the other scenes have their tree
        if (!bare) { if (!low) rain(0, 0); water(0) }
        boat(dolphin)
        if (dolphin.fits) dolphin.draw(p)
        if (!bare) { water(1); water(2) }
        particles()
        if (!bare && !low) rain(1, 2)
    }

    /** [beamed] is false in a widget's small picture, where the beam would be cut off. */
    private fun lighthouse(beamed: Boolean = true) {
        val p = pen
        val c = p.canvas
            c.save()
            c.translate(w.treeX(TREE_X), w.treeY(0f))
            c.scale(w.treeScale, w.treeScale)
            if (w.night && beamed) {
                // the beam turns slowly: long when side on, a soft glow when it faces us; it ends at the gap's edge
                val a = w.time * .55f
                val co = cos(a)
                val reach = min(1f, (w.gapRight - w.treeMid) / w.treeScale / 120)
                c.save(); c.translate(0f, 37.5f); c.scale(co * reach, 1f)
                p.path.rewind(); p.path.moveTo(3f, -2f); p.path.lineTo(120f, -13f); p.path.lineTo(120f, 11f); p.path.lineTo(3f, 3f); p.path.close()
                beam.alpha = (255 * (.3f + .2f * abs(co)) * (if (w.highContrast) .4f else 1f)).toInt()
                c.drawPath(p.path, beam)
                c.restore()
            }
            p.oval(0f, 93f, 34f, 9f, argb(if (w.night) 0x2B3550 else 0x7A6A58))
            val white = argb(0xF2F5FB); val red = argb(0xE2574C)
            p.tri(-11f, 87f, 11f, 87f, 7f, 42f, white); p.tri(-11f, 87f, 7f, 42f, -7f, 42f, white)
            p.fill.color = red
            c.drawRect(-9.2f, 62f, 9.2f, 71f, p.fill)
            c.drawRect(-8f, 45f, 8f, 53f, p.fill)
            p.fill.color = argb(0xFFE9A8)
            c.drawRect(-8f, 33f, 8f, 42f, p.fill)
            p.tri(-10f, 33f, 0f, 25f, 10f, 33f, red)
            if (w.night) { p.alpha = .12f + .25f * max(0f, sin(w.time * .55f)); p.dot(0f, 37.5f, 12f, argb(0xFFE9A8)); p.alpha = 1f }
            c.restore()
    }

    private fun boat(dolphin: Dolphin) {
        val x = dolphin.boatAt
        // left out where its mast would reach the icons; by the still water, or it blinks with the swell
        if (World.WATER + 1 - 18 < w.wordsBottom) return
        val y = w.waveY(x) + 1
        val p = pen
        val c = p.canvas
        c.save()
        c.translate(x, y)
        c.rotate(deg(dolphin.boat.x + (w.waveY(x + 8) - w.waveY(x - 8)) * .02f))
        c.scale(.75f, .75f)
        val white = argb(0xF2F5FB)
        p.tri(-13f, -4f, 13f, -4f, 7f, 3f, white); p.tri(-13f, -4f, 7f, 3f, -8f, 3f, white)
        p.line(0f, -4f, 0f, -23f, argb(if (w.night) 0xE8EEFC else 0x3A4A63), .9f)
        val belly = (w.windAgo(.5f) * .13f).coerceIn(0f, 4f)
        p.path.rewind(); p.path.moveTo(1f, -22f); p.path.quadTo(8 + belly, -14f, 12f, -6f); p.path.lineTo(1f, -6f); p.path.close()
        p.fillPath(argb(0xFFD27A))
        p.tri(-1f, -19f, -1f, -6f, -9f, -6f, argb(0xFFFFFF))
        c.restore()
    }

    private fun water(layer: Int) {
        val p = pen
        val path = p.path
        path.rewind()
        path.moveTo(0f, 100f)
        var x = 0f
        while (x < w.width + 10) { path.lineTo(x, w.waveY(x, layer)); x += 10 }
        path.lineTo(x, 100f); path.close()
        p.fillPath(colours.land[layer])
        path.rewind()
        var i = 0
        while (i * 10 < w.width) {
            if ((i + layer * 2) % 4 < 2) { path.moveTo(i * 10f, w.waveY(i * 10f, layer)); path.lineTo(i * 10f + 10, w.waveY(i * 10f + 10, layer)) }
            i++
        }
        p.alpha = .5f - layer * .12f
        p.strokePath(argb(if (w.night) 0x8FC0F5 else 0xE6F7FF), .6f)
        p.alpha = 1f
    }

    // ------------------------------------------------------------ under water

    private fun sea(bare: Boolean) {
        val p = pen
        val c = p.canvas
        val t = w.time
        val turtle = w.creature as Turtle
        if (!bare && !low) {
            // the surface and the light from above
            p.path.rewind()
            var x = 0f
            p.path.moveTo(0f, 14f)
            while (x < w.width + 12) { p.path.lineTo(x, 14 + sin(x * .08f + t * (1.6f + w.rain)) * (1.3f + w.rain * 1.6f + w.storm * 2)); x += 12 }
            p.alpha = .4f * (1 - w.cloud * .45f)
            p.strokePath(argb(if (w.night) 0xBDF6FF else 0xFFFFFF), 1.2f)
            val strength = if (w.highContrast) 0f else if (w.night) .05f else .22f
            for (i in 0..3) {
                val at = w.width * (if (i == 0) .12f else if (i == 1) .31f else if (i == 2) .58f else .82f)
                val wide = if (i == 2) 34f else if (i == 0) 26f else 14f
                val sway = sin(t * .25f + i) * 14
                p.alpha = strength * (1 + .4f * sin(t * .6f + i)) * (1 - w.cloud * .55f - w.rain * .3f)
                p.path.rewind()
                p.path.moveTo(at, 4f); p.path.lineTo(at + wide, 4f); p.path.lineTo(at + wide * 2 + 40 + sway, 100f); p.path.lineTo(at + 40 + sway, 100f); p.path.close()
                p.fillPath(argb(if (w.night) 0x9FF3FF else 0xFFFFFF))
            }
            p.alpha = 1f
        }
        if (!bare) seaFloor()
        weed(w.width * .08f, 17f, 0x2B8F70, 2.6f, 1f); weed(w.width * .1f, 11f, 0x38A883, 2f, 2f)
        weed(w.width * .71f, 20f, 0x2B8F70, 3f, 3f); weed(w.width * .96f, 16f, 0x38A883, 2.4f, 4f)
        jelly(turtle)
        for (f in turtle.fish) {
            p.alpha = w.keepClear(f.x, f.y)
            if (p.alpha <= .02f) continue
            val d = if (abs(f.dir) < .45f) (if (f.dir < 0) -.45f else .45f) else f.dir
            c.save()
            c.translate(f.x, f.y); c.scale(d, 1f)
            val wag = sin(t * 9 + f.phase) * 1.2f
            p.tri(-3.5f, 0f, -7f, -2.4f + wag, -7f, 2.4f + wag, argb(0xFFB85C))
            p.oval(0f, 0f, 4.6f, 2.3f, argb(0xFFD166))
            p.dot(2.4f, -.5f, .6f, argb(0x15202B))
            c.restore()
        }
        p.alpha = 1f
        if (turtle.behind && turtle.fits) turtle.draw(p)
        coral()
        if (!turtle.behind && turtle.fits) turtle.draw(p)
        particles()
        if (!bare && !low && w.cloud > .01f) {
            val dim = w.cloud * .16f + w.rain * .14f + w.storm * .12f
            // by day the dark words need the water light: 4.5:1 holds up to about .3
            overcast.alpha = (255 * if (w.night) dim else min(dim, .25f)).toInt()
            c.drawRect(0f, 0f, w.width, 100f, overcast)
        }
    }

    private fun seaFloor() {
        val p = pen
        val c = p.canvas
        c.save(); c.scale(w.width / 370f, 1f)
        p.path.rewind()
        p.path.moveTo(0f, 92f); p.path.quadTo(90f, 80f, 190f, 90f); p.path.quadTo(290f, 98f, 370f, 86f); p.path.lineTo(370f, 100f); p.path.lineTo(0f, 100f); p.path.close()
        p.fillPath(colours.land[0])
        c.restore()
    }

    private fun weed(x: Float, high: Float, colour: Long, wide: Float, phase: Float) {
        val p = pen
        val sway = sin(w.time * 1.1f + phase) * 4 + w.windAgo(.5f + x / 900) * .12f
        p.path.rewind()
        p.path.moveTo(x, 96f)
        p.path.cubicTo(x - 5 + sway * .3f, 96 - high * .35f, x + 6 + sway * .6f, 96 - high * .65f, x + sway, 96 - high)
        p.alpha = w.keepClear(x, 96 - high)
        p.strokePath(argb(colour), wide)
        p.alpha = 1f
    }

    private fun jelly(turtle: Turtle) {
        val p = pen
        val x = turtle.jellyX
        val y = turtle.jellyY
        val t = w.time
        val beat = max(0f, sin(t * 2.4f))
        p.alpha = w.keepClear(x, y - 6)
        if (p.alpha <= .02f) { p.alpha = 1f; return }
        val strand = argb(if (w.night) 0xE9B8FF else 0x8A4FB5)
        for (i in -2..2) p.quad(x + i * 1.8f, y, x + i * 2 + sin(t * 3 + i) * 2.5f, y + 5, x + i * 1.6f + sin(t * 2.2f + i * 2) * 3, y + 10 + beat * 2, strand, .6f)
        val rx = 6 - beat * 1.3f
        p.path.rewind()
        p.box.set(x - rx, y - 5 - beat * 1.2f, x + rx, y + 5 + beat * 1.2f)
        p.path.arcTo(p.box, 180f, 180f, true)
        p.path.quadTo(x, y + 2.4f, x - rx, y)
        p.path.close()
        p.alpha *= .9f
        p.fillPath(argb(if (w.night) 0xD99CFF else 0xA96BDB))
        p.alpha = 1f
    }

    /** The coral stands in the gap; the turtle can swim behind it. */
    private fun coral() {
        val s = min(1f, (w.gapRight - w.gapLeft) / 70)
        if (s < .4f) return
        val p = pen
        val c = p.canvas
        c.save()
        c.translate(w.treeMid, 100f); c.scale(s, s); c.translate(-205f, -100f)
        val sw = sin(w.time * .9f) * .8f
        val red = argb(0xFF7F8E); val orange = argb(0xF2974A)
        fun arm(x0: Float, y0: Float, x1: Float, y1: Float, colour: Int, wide: Float) = p.quad(x0, y0, x0, (y0 + y1) / 2, x1, y1, colour, wide)
        arm(196f, 96f, 196 + sw, 76f, red, 4.6f); arm(196f, 89f, 186 + sw, 77f, red, 3.8f); arm(196f, 86f, 207 + sw, 73f, red, 3.8f); arm(186 + sw, 82f, 182 + sw, 72f, argb(0xFF9AA6), 2.6f)
        arm(226f, 96f, 226 + sw, 82f, orange, 3.8f); arm(226f, 91f, 218 + sw, 82f, orange, 3f); arm(226f, 89f, 235 + sw, 79f, orange, 3f)
        p.oval(178f, 94f, 9f, 4f, argb(0x8D6FC0)); p.oval(214f, 95f, 11f, 4.5f, argb(0xC06F9A))
        c.restore()
    }
}
