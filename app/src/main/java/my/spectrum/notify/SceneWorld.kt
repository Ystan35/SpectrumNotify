package my.spectrum.notify

import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

/*
 * The simulation behind the header scenes: one wind, the tree, the falling leaves, splashes and the weather.
 * Box units: y goes down, 100 is the bottom of the header, about 90 units are visible; x is as wide as the header
 * makes it. Fixed step, seeded, and nothing is made while it runs.
 */

internal const val DT = 1f / 30f
internal const val TAU = (2 * PI).toFloat()
internal const val PIF = PI.toFloat()

internal fun c01(v: Float) = v.coerceIn(0f, 1f)
internal fun lerp(a: Float, b: Float, u: Float) = a + (b - a) * u
internal fun smooth(u: Float): Float { val k = c01(u); return k * k * (3 - 2 * k) }
internal fun approach(v: Float, to: Float, rate: Float, dt: Float) = v + (to - v) * (1 - exp(-rate * dt))
/** 0 to 1 while [t] goes from [a] to [b]. */
internal fun seg(t: Float, a: Float, b: Float) = c01((t - a) / (b - a))
internal fun bump(t: Float, a: Float, b: Float) = if (t < a || t > b) 0f else sin(PIF * (t - a) / (b - a))
internal fun argb(v: Long) = (0xFF000000L or v).toInt()
internal fun deg(radians: Float) = radians * 57.29578f

internal class Spring(var x: Float = 0f) {
    var v = 0f
    fun step(to: Float, k: Float, d: Float, dt: Float): Float { v += ((to - x) * k - v * d) * dt; x += v * dt; return x }
}

/** Paints, one Path and the small shapes everything is drawn with. [alpha] multiplies every colour. */
internal class Pen {
    lateinit var canvas: Canvas
    var alpha = 1f
    val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND }
    val path = Path()
    val box = RectF()

    private fun paint(p: Paint, colour: Int): Paint {
        p.color = colour
        p.alpha = ((colour ushr 24) * alpha).toInt().coerceIn(0, 255)
        return p
    }

    fun dot(x: Float, y: Float, r: Float, colour: Int) = canvas.drawCircle(x, y, r, paint(fill, colour))

    fun oval(x: Float, y: Float, rx: Float, ry: Float, colour: Int, radians: Float = 0f) {
        if (radians == 0f) { canvas.drawOval(x - rx, y - ry, x + rx, y + ry, paint(fill, colour)); return }
        canvas.save()
        canvas.rotate(deg(radians), x, y)
        canvas.drawOval(x - rx, y - ry, x + rx, y + ry, paint(fill, colour))
        canvas.restore()
    }

    fun ring(x: Float, y: Float, rx: Float, ry: Float, colour: Int, width: Float) {
        stroke.strokeWidth = width
        canvas.drawOval(x - rx, y - ry, x + rx, y + ry, paint(stroke, colour))
    }

    fun arc(x: Float, y: Float, r: Float, from: Float, to: Float, colour: Int, width: Float) {
        stroke.strokeWidth = width
        box.set(x - r, y - r, x + r, y + r)
        canvas.drawArc(box, deg(from), deg(to - from), false, paint(stroke, colour))
    }

    fun line(x0: Float, y0: Float, x1: Float, y1: Float, colour: Int, width: Float) {
        stroke.strokeWidth = width
        canvas.drawLine(x0, y0, x1, y1, paint(stroke, colour))
    }

    fun quad(x0: Float, y0: Float, cx: Float, cy: Float, x1: Float, y1: Float, colour: Int, width: Float) {
        path.rewind(); path.moveTo(x0, y0); path.quadTo(cx, cy, x1, y1)
        strokePath(colour, width)
    }

    fun tri(x0: Float, y0: Float, x1: Float, y1: Float, x2: Float, y2: Float, colour: Int) {
        path.rewind(); path.moveTo(x0, y0); path.lineTo(x1, y1); path.lineTo(x2, y2); path.close()
        fillPath(colour)
    }

    fun fillPath(colour: Int, what: Path = path) = canvas.drawPath(what, paint(fill, colour))
    fun strokePath(colour: Int, width: Float, what: Path = path) { stroke.strokeWidth = width; canvas.drawPath(what, paint(stroke, colour)) }
}

private const val MAX_DROPS = 150
internal const val DROP = 0
internal const val RING = 1
internal const val BUBBLE = 2

internal class Particle {
    var on = false; var kind = DROP
    var x = 0f; var y = 0f; var vx = 0f; var vy = 0f
    var t = 0f; var max = 1f; var r = 1f; var colour = 0
}

/** A rain streak or a snowflake; [z] is its depth, 0 far to 2 near. */
internal class Drop(var x: Float, var y: Float, val z: Int, val v: Float, val phase: Float)

internal class Leaf {
    var state = 0            // 0 gone, 1 in the air, 2 lying
    var x = 0f; var y = 0f; var vx = 0f; var vy = 0f
    var a = 0f; var spin = 0f; var roll = 0f; var rollSpin = 0f
    var z = 1; var kp = 0f; var kn = 0f; var kt = 0f; var kw = 0f; var g = 0f
    var length = 5f; var colour = 0; var t = 0f; var life = 8f; var alpha = 1f; var phase = 0f
}

/** How one kind of leaf or petal falls; [face] and [back] are its two sides. */
internal class LeafKind(
    val petal: Boolean, val length: Float, val g: Float, val kp: Float, val kn: Float, val kt: Float, val kw: Float,
    val roll: Float, val rate: Float, val face: IntArray, val back: IntArray,
)

internal class Dab(val x: Float, val y: Float, val tone: Int, val phase: Float, val freq: Float, val angle: Float, val r: Float) {
    var px = x; var py = y
}

/** x0, y0, control, x1, y1, width; in the tree's own box, its trunk at x [TREE_X], its foot at y 97. */
internal val BRANCHES = arrayOf(
    floatArrayOf(204f, 97f, 207f, 80f, 204f, 58f, 5.4f), floatArrayOf(204f, 73f, 194f, 62f, 180f, 46f, 3f),
    floatArrayOf(204f, 66f, 212f, 54f, 228f, 42f, 3f), floatArrayOf(204f, 60f, 202f, 46f, 206f, 29f, 2.8f),
    floatArrayOf(204f, 76f, 214f, 69f, 232f, 64f, 2.6f), floatArrayOf(190f, 56f, 180f, 54f, 170f, 49f, 1.6f),
    floatArrayOf(215f, 52f, 226f, 55f, 238f, 47f, 1.6f), floatArrayOf(205f, 44f, 196f, 37f, 192f, 26f, 1.6f),
    floatArrayOf(206f, 40f, 213f, 33f, 217f, 22f, 1.5f), floatArrayOf(186f, 52f, 182f, 42f, 185f, 31f, 1.3f),
    floatArrayOf(220f, 48f, 224f, 40f, 230f, 27f, 1.3f),
)
internal val CLUMPS = arrayOf(
    floatArrayOf(174f, 47f, 11f), floatArrayOf(186f, 35f, 13f), floatArrayOf(204f, 28f, 15f), floatArrayOf(221f, 35f, 13f),
    floatArrayOf(232f, 46f, 11f), floatArrayOf(193f, 47f, 10f), floatArrayOf(213f, 48f, 10f),
)
internal const val TREE_X = 205f

/**
 * One header's world. [theme] is a palette id; [night] picks the night scene; the header is [width] box units wide.
 * [gapLeft] and [gapRight] bound the room between the date and "Aa", [wordsBottom] the lowest of the words:
 * nothing that moves or stands may be drawn above it outside the gap.
 */
internal class World(val theme: String, val night: Boolean, val highContrast: Boolean, seed: Long = 1L) {
    private val random = java.util.Random(seed * 31 + theme.hashCode())
    fun rnd() = random.nextFloat()

    var width = 370f; private set
    var gapLeft = 0f; private set
    var gapRight = 370f; private set
    var wordsBottom = 0f; private set
    var hasTree = false; private set
    /** The tree's middle in the header and its size against its own box. */
    var treeMid = 185f; private set
    var treeScale = 1f; private set

    var time = 0f; private set
    /** True after a while without a touch: no gusts, the creature only rests. */
    var resting = false

    private var target = Sky.CLEAR
    var cloud = 0f; private set
    var rain = 0f; private set
    var storm = 0f; private set
    var wet = 0f; private set

    val winter get() = theme == "winter"
    val harbour get() = theme == "harbour"
    val aqua get() = theme == "aqua"
    private val leafy = theme == "sakura" || theme == "summer" || theme == "autumn"

    val pool = Array(120) { Particle() }
    val drops = Array(MAX_DROPS) { Drop(rnd() * 440 - 40, rnd() * 100, it % 3, .85f + rnd() * .3f, rnd() * TAU) }
    val leafKind: LeafKind? = if (leafy) leafKind(theme, night) else null
    val leaves = Array(if (leafy) 22 else 0) { Leaf() }
    val dabs = Array(if (leafy) 96 else 0) { dab(it) }
    val trunk = Spring(); val limb = Spring(); val twig = Spring()

    private val windHistory = FloatArray(90)
    private var windAt = 0
    private var nextGust = 2.5f
    private var gustStart = -9f
    private var gustSize = 1f
    var gust = 0f; private set

    val creature: Creature = when (theme) {
        "sakura" -> Rabbit(this)
        "summer" -> Frog(this)
        "autumn" -> Squirrel(this)
        "winter" -> Penguin(this)
        "aqua" -> Turtle(this)
        else -> Dolphin(this)
    }

    /**
     * Where things may stand, in box units. A gap too narrow for half a tree has none; [treeMax] shrinks it where the
     * header is shorter than a tree.
     */
    fun layout(width: Float, left: Float, right: Float, wordsBottom: Float, treeMax: Float = 1f) {
        this.width = max(width, 60f)
        gapLeft = left; gapRight = right; this.wordsBottom = wordsBottom
        val fit = (right - left) / 92f
        hasTree = !aqua && fit >= .5f
        treeScale = min(treeMax, fit)
        treeMid = (left + right) / 2f
        creature.laidOut()
    }

    fun treeX(x: Float) = treeMid + (x - TREE_X) * treeScale
    fun treeY(y: Float) = 100f - (100f - y) * treeScale

    /** The front hill, M0 97Q120 86 215 92Q310 98 370 93, stretched to the header. */
    fun ground(at: Float): Float {
        val x = (at * 370f / width).coerceIn(0f, 370f)
        return if (x < 215f) {
            val t = (240f - sqrt(max(0f, 57600f - 100f * x))) / 50f
            val m = 1 - t
            97 * m * m + 172 * t * m + 92 * t * t
        } else {
            val t = (190f - sqrt(max(0f, 36100f - 140f * (x - 215f)))) / 70f
            val m = 1 - t
            92 * m * m + 196 * t * m + 93 * t * t
        }
    }

    /** How visible a moving thing may be: 0 behind the date and the icons, 1 well away from them (over them is sky). */
    fun keepClear(x: Float, y: Float): Float {
        if (wordsBottom <= 0f) return 1f
        val dx = when { x < gapLeft -> 0f; x > gapRight -> 0f; else -> min(x - gapLeft, gapRight - x) }
        val dy = max(0f, max(y - (wordsBottom + 4f), wordsBottom - 30f - y))   // 4: half a leaf
        return c01(max(dx, dy) / 8f)
    }

    /** The sky to show; [instantly] skips the two to three seconds of change. */
    fun weather(sky: Sky, instantly: Boolean = false) {
        target = sky
        if (!instantly) return
        cloud = cloudOf(sky); rain = rainOf(sky); storm = if (sky == Sky.STORM) 1f else 0f
        wet = if (rain > .1f) 1f else 0f
    }

    private fun cloudOf(s: Sky) = if (s == Sky.CLEAR) 0f else 1f
    private fun rainOf(s: Sky) = when (s) { Sky.RAIN -> .65f; Sky.STORM -> 1f; else -> 0f }

    fun windAgo(delay: Float) = windHistory[(windAt - min(89, (delay * 30).roundToInt()) + 90) % 90]

    fun step() {
        time += DT
        cloud = approach(cloud, cloudOf(target), 1.25f, DT)
        rain = approach(rain, rainOf(target), 1.25f, DT)
        storm = approach(storm, if (target == Sky.STORM) 1f else 0f, 1.25f, DT)
        wet = approach(wet, if (rain > .1f) 1f else 0f, .5f, DT)
        stepWind()
        stepTree()
        creature.step(DT)
        if (leafKind != null) stepLeaves()
        stepWeather()
        stepPool()
    }

    private fun stepWind() {
        if (time >= nextGust) {
            if (!resting) { gustStart = time; gustSize = .75f + rnd() * .5f }
            nextGust = time + 7 + rnd() * 5
        }
        val a = time - gustStart
        gust = when { a < 1.3f -> smooth(a / 1.3f); a < 1.9f -> 1f; else -> 1 - smooth((a - 1.9f) / 2.2f) }
        windAt = (windAt + 1) % 90
        windHistory[windAt] = 3.5f + 2 * sin(time * .7f) + 1.4f * sin(time * 1.9f + 1) +
            gust * gustSize * (22 + 16 * storm) + 9 * storm + 2 * rain
    }

    // ------------------------------------------------------------ tree

    private fun dab(i: Int): Dab {
        val c = CLUMPS[i % CLUMPS.size]
        val angle = rnd() * TAU
        val q = sqrt(rnd()) * 1.08f
        val x = c[0] + cos(angle) * c[2] * q
        // the moon (or sun) is up and to the right
        val lit = cos(angle) * q * .6f - sin(angle) * q * .8f + (rnd() - .5f) * .8f + (x - 204) / 90
        return Dab(x, c[1] + sin(angle) * c[2] * q * .9f, if (lit > .45f) 2 else if (lit > -.25f) 1 else 0,
            rnd() * TAU, 5 + rnd() * 5, rnd() * TAU, 2.1f + rnd() * 1.3f)
    }

    /** How far the wind has pushed the tree at height [y] of its box: none at the foot, most at the top. */
    fun bend(y: Float): Float { val h = ((97 - y) / 65f).coerceIn(0f, 1.2f); return h * h * (trunk.x + limb.x) }

    private fun stepTree() {
        trunk.step(windAgo(.4f) * .028f, 30f, 6f, DT)
        limb.step(windAgo(.18f) * .075f, 38f, 4.6f, DT)
        twig.step(windAgo(0f) * .075f, 70f, 5.5f, DT)
        val w = c01(windAgo(0f) / 30)
        for (d in dabs) {
            val s = sin(d.phase)
            val tw = twig.x * c01((60 - d.y) / 34) * (.55f + .45f * s * s)
            d.px = d.x + bend(d.y) + tw + sin(time * d.freq + d.phase) * (.12f + w * .9f)
            d.py = d.y + cos(time * d.freq * .8f + d.phase) * (.08f + w * .55f) + abs(tw) * .12f
        }
    }

    // ------------------------------------------------------------ falling leaves: a falling plate

    /** Lets a leaf go at ([x], [y]); null when there are already enough in the air. */
    fun looseLeaf(x: Float, y: Float, vx: Float, vy: Float): Leaf? {
        val k = leafKind ?: return null
        var flying = 0
        var free: Leaf? = null
        for (l in leaves) if (l.state == 1) flying++ else if (l.state == 0 && free == null) free = l
        val l = free ?: return null
        if (flying >= 14) return null
        l.z = rnd().let { if (it < .3f) 0 else if (it < .65f) 1 else 2 }
        l.state = 1; l.x = x; l.y = y; l.vx = vx; l.vy = vy
        l.a = (rnd() - .5f) * 2.4f; l.spin = (rnd() - .5f) * 3; l.roll = rnd() * TAU; l.rollSpin = (rnd() - .5f) * k.roll
        l.kp = k.kp * (.8f + rnd() * .5f); l.kn = k.kn * (.8f + rnd() * .45f); l.kt = k.kt * (.7f + rnd() * .7f); l.kw = k.kw * (.8f + rnd() * .5f)
        l.g = k.g; l.length = k.length * leafSize(l.z) * (.85f + rnd() * .3f)
        l.colour = random.nextInt(3); l.t = 0f; l.life = 6 + rnd() * 4; l.alpha = 1f; l.phase = rnd() * TAU
        return l
    }

    private fun leafSize(z: Int) = if (z == 0) .68f else if (z == 1) 1f else 1.3f

    private fun lie(x: Float, z: Int) = ground(x) + if (z == 0) -3.5f else if (z == 1) 0f else 2.5f

    private fun stepLeaves() {
        val k = leafKind!!
        if (hasTree && rnd() < k.rate * (.25f + gust * 4.5f + storm) * DT) {
            val d = dabs[random.nextInt(dabs.size)]
            looseLeaf(treeX(d.px), treeY(d.py), windAgo(.3f) * .3f, 0f)
        }
        val h = DT / 3
        for (l in leaves) {
            if (l.state == 0) continue
            l.t += DT
            if (l.state == 1) {
                val sp = if (l.z == 0) .75f else if (l.z == 1) .9f else 1.05f
                val wind = windAgo(.1f + l.z * .08f) * .62f * sp
                val g = l.g * (1 + .55f * rain) * sp
                for (i in 0 until 3) {
                    val c = cos(l.a); val s = sin(l.a)
                    val ux = l.vx - wind; val uy = l.vy
                    val along = ux * c + uy * s
                    val across = -ux * s + uy * c
                    val kn = l.kn * (1 - .25f * rain)
                    l.vx += (-l.kp * along * c + kn * across * s) * h
                    l.vy += (g - l.kp * along * s - kn * across * c) * h
                    l.spin += (-l.kw * l.spin - l.kt * along * across + sin(time * 3.1f + l.phase) * 1.3f) * h
                    l.a += l.spin * h; l.x += l.vx * h; l.y += l.vy * h
                }
                l.rollSpin += (sin(l.phase + time * 1.3f) * 2 + l.spin * .8f - l.rollSpin * .9f) * DT
                l.roll += l.rollSpin * DT
                if (l.vy > 0 && l.y >= lie(l.x, l.z)) { l.state = 2; l.y = lie(l.x, l.z); l.t = 0f; l.vx *= .45f; l.vy = 0f }
                if (l.x < -8 || l.x > width + 8 || l.y > 112) l.state = 0
            } else {
                // lying: tips flat, slides a hair, may be lifted again
                l.a = approach(l.a, (l.a / PIF).roundToInt() * PIF, 9f, DT)
                l.roll = approach(l.roll, (l.roll / PIF).roundToInt() * PIF + 1.15f, 7f, DT)
                l.x += l.vx * DT; l.vx *= exp(-5 * DT); l.y = lie(l.x, l.z)
                if (gust > .85f && l.t > .8f && rnd() < DT * .35f) {
                    l.state = 1; l.vy = -(32 + rnd() * 22); l.vx = 8 + rnd() * 14; l.spin = (rnd() - .5f) * 7; l.y -= 1; l.t = 0f
                }
                l.alpha = 1 - seg(l.t, l.life, l.life + 1.2f)
                if (l.alpha <= 0f) l.state = 0
            }
        }
    }

    // ------------------------------------------------------------ rain, snow, splashes

    fun rainDrops() = min(MAX_DROPS, (rain * 140 * width / 370).toInt())
    fun snowFlakes() = min(MAX_DROPS, ((34 + rain * 70 + storm * 40) * width / 370).toInt())

    private fun stepWeather() {
        val wind = windAgo(.1f)
        if (aqua) {
            if (rnd() < rain * DT * 26) ring(rnd() * width, 13 + rnd() * 4, 6 + rnd() * 7, argb(0xD8FBFF), 1f)
        } else if (winter) {
            for (i in 0 until snowFlakes()) {
                val p = drops[i]
                p.y += (7 + p.z * 4.5f + rain * 6 + storm * 12) * p.v * DT
                p.x += (wind * (.3f + p.z * .16f) * (1 + storm * 1.4f) + sin(time * 1.4f + p.phase) * (4 + p.z * 2)) * DT
                if (p.y > ground(p.x.coerceIn(0f, width)) - 4 + p.z * 3) { p.y = 4f; p.x = rnd() * (width + 70) - 60 - wind * storm }
                if (p.x > width + 20) p.x -= width + 50
                if (p.x < -50) p.x += width + 50
            }
            if (hasTree && gust > .6f && rnd() < DT * 14 * gust) {
                val b = BRANCHES[1 + random.nextInt(BRANCHES.size - 1)]
                emit(DROP, treeX(b[4] + bend(b[5])), treeY(b[5]) - 1, wind * .6f + rnd() * 6, -rnd() * 8, .8f, .6f + rnd() * .6f, argb(0xE3F6FF))
            }
        } else {
            val vx = wind * (1.3f + storm * 1.4f)
            val colour = argb(if (night) 0xD5E9FF else 0x4A6C9A)
            for (i in 0 until rainDrops()) {
                val p = drops[i]
                p.y += (95 + p.z * 40) * p.v * DT
                p.x += vx * (.6f + p.z * .2f) * DT
                val floor = if (harbour) WATER - 2 + p.z * 5 else ground(p.x.coerceIn(0f, width)) - 3 + p.z * 3.5f
                if (p.y > floor) {
                    if (rnd() < .3f && p.x > 0 && p.x < width) {
                        if (harbour) ring(p.x, floor, 5 + p.z * 2f, colour, .6f)
                        else if (p.z > 0 && rnd() < .5f) emit(DROP, p.x, floor, (rnd() - .5f) * 16, -14 - rnd() * 10, .25f, .5f, colour)
                        else ring(p.x, floor, 3 + p.z * 1.5f, colour, .5f)
                    }
                    p.y = 4 - rnd() * 8; p.x = rnd() * (width + 60) - 40 - vx * .6f
                }
                if (p.x > width + 20) p.x -= width + 50
            }
        }
    }

    fun emit(kind: Int, x: Float, y: Float, vx: Float, vy: Float, max: Float, r: Float, colour: Int) {
        for (p in pool) if (!p.on) {
            p.on = true; p.kind = kind; p.x = x; p.y = y; p.vx = vx; p.vy = vy; p.t = 0f; p.max = max; p.r = r; p.colour = colour
            return
        }
    }

    fun splash(x: Float, y: Float, n: Int, colour: Int, power: Float = 1f) {
        for (i in 0 until n) emit(DROP, x, y, (rnd() - .5f) * 34 * power, -(12 + rnd() * 26) * power, .5f + rnd() * .25f, .5f + rnd() * .6f, colour)
    }

    fun ring(x: Float, y: Float, r: Float, colour: Int, max: Float = .8f) = emit(RING, x, y, 0f, 0f, max, r, colour)

    private fun stepPool() {
        for (p in pool) {
            if (!p.on) continue
            p.t += DT
            if (p.t > p.max) { p.on = false; continue }
            if (p.kind == DROP) { p.vy += 110 * DT; p.x += p.vx * DT; p.y += p.vy * DT }
            else if (p.kind == BUBBLE) { p.y -= (9 + p.r * 4) * DT; p.x += sin(p.t * 7 + p.r * 9) * 5 * DT }
        }
    }

    /** The sea's surface in Harbour, layer 0 (back) to 2 (front). */
    fun waveY(x: Float, layer: Int = 0): Float = WATER + layer * 4 +
        sin(x * .07f + time * (1.7f + layer * .3f) + layer * 2) * (1 + rain * 1.1f + storm * 1.3f + gust * .5f) +
        sin(x * .19f - time * 2.6f + layer) * (.35f + rain * .8f)


    companion object {
        const val WATER = 87f

        private fun colours(a: Long, b: Long, c: Long) = intArrayOf(argb(a), argb(b), argb(c))

        private fun leafKind(theme: String, night: Boolean) = when (theme) {
            "sakura" -> LeafKind(true, 4.6f, 78f, 2.2f, 13f, .045f, 1f, 9f, .45f,
                if (night) colours(0xFFC0D9, 0xF79CC2, 0xFFD9E8) else colours(0xF08FB2, 0xE9769F, 0xFFFFFF),
                if (night) colours(0xFFE8F1, 0xFFD3E4, 0xFFF2F7) else colours(0xFFD5DF, 0xF5A9BC, 0xFFEFF3))
            "summer" -> LeafKind(false, 5f, 100f, 1.7f, 15f, .022f, 1.1f, 5f, .05f,
                if (night) colours(0x62B35C, 0x8BC866, 0x4A9A50) else colours(0x3F8F36, 0x5FB04A, 0x357A2E),
                if (night) colours(0xA9D98C, 0xC2E29A, 0x8CC47E) else colours(0x93D06C, 0xA9DC84, 0x7CBF5E))
            else -> LeafKind(false, 6.4f, 105f, 1.7f, 15f, .02f, 1.1f, 5.5f, .3f,
                if (night) colours(0xF0762C, 0xFFAD45, 0xD9502A) else colours(0xC9501A, 0xE8762A, 0xA83C1C),
                if (night) colours(0xFFC98F, 0xFFDCA0, 0xF2A27A) else colours(0xFFB347, 0xFFC673, 0xE8915C))
        }
    }
}
