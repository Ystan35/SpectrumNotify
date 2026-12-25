package my.spectrum.notify

import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

private const val SPINE = 12
private val WIDE = floatArrayOf(.7f, 1.5f, 3.6f, 4.3f, 4.6f, 4.4f, 3.9f, 3.1f, 2.3f, 1.6f, 1.1f, .8f)

/** Harbour's dolphin: a fin or back rolling through the swell, an arched leap, a turn in the air, a tail walk. */
internal class Dolphin(w: World) : Creature(w) {
    override val rest = arrayOf("cruise", "roll", "cruise", "roll")
    override val moves = arrayOf("leap", "roll", "spin", "tailwalk", "leap", "cruise")
    override val trick = "spin"
    override val tall get() = 14f
    override val home get() = .32f

    /** The sail boat's rocking, pushed by the splashes. */
    val boat = Spring()
    var boatAt = 0f; private set

    private val sx = FloatArray(SPINE); private val sy = FloatArray(SPINE)
    private val nx = FloatArray(SPINE); private val ny = FloatArray(SPINE)
    private val tx = FloatArray(SPINE); private val ty = FloatArray(SPINE)
    private var show = false
    private var turn = 0f
    private var arcHigh = 0f; private var arcLong = 0f; private var arcFrom = 0f; private var arcDir = 1; private var arcX = 0f; private var arcY = 0f
    private var length = 0f; private var start = 0f; private var ringed = false; private var wentIn = false; private var wentOut = false; private var spray = -1

    override fun reset() { ringed = false; wentIn = false; wentOut = false; spray = -1 }

    override fun laidOut() {
        super.laidOut()
        boatAt = min(w.width - 24, max(w.width * .82f, w.treeMid + 62))
    }

    private val sea get() = World.WATER

    // the tail walk folds up in a narrow gap
    override fun can(name: String) = name != "tailwalk" || w.gapRight - w.gapLeft > 70

    /** Where the snout is along the leap; u from 0 to 1 is above water. */
    private fun arc(u: Float) {
        arcX = arcFrom + arcDir * arcLong * u
        arcY = sea + 3 - arcHigh * 4 * u * (1 - u)
    }

    private fun spineAlong(u0: Float) {
        var v = u0
        arc(v)
        for (i in 0 until SPINE) {
            sx[i] = arcX; sy[i] = arcY
            var far = 0f
            var k = 0
            while (k < 200 && far < 2.35f) {
                val px = arcX; val py = arcY
                v -= .006f; arc(v)
                far += hypot(arcX - px, arcY - py)
                k++
            }
        }
    }

    private fun setArc(high: Float, long: Float) {
        arcHigh = high; arcLong = long
        arcDir = if (x < 90) 1 else if (x > w.width - 100) -1 else if (w.rnd() < .5f) -1 else 1
        arcFrom = (x - arcDir * long / 2).coerceIn(30f, max(31f, w.width - 30 - (if (arcDir > 0) long else 0f)))
    }

    /** A high leap needs the gap: it starts and ends near its edges. */
    private fun setHighArc(high: Float) {
        val roomy = w.gapRight - w.gapLeft > 70
        arcHigh = if (roomy) high else 10f
        arcLong = if (roomy) min(84f, w.gapRight - w.gapLeft - 8) else 56f
        arcDir = if (x < w.treeMid) 1 else -1
        arcFrom = w.treeMid - arcDir * arcLong / 2
    }

    private fun breach(at: Float, power: Float) {
        val y = w.waveY(at)
        w.splash(at, y, (10 * power).toInt(), argb(0xDFF1FF), power)
        w.ring(at, y + 1, 16 * power, argb(0xCFE8FF), 1.1f)
        w.ring(at, y + 1, 8 * power, argb(0xCFE8FF), .8f)
        boat.v += power * c01(1 - abs(at - boatAt) / 160) * .5f
    }

    private fun swimArc(time: Float): Boolean {
        val u = -.18f + (t / time) * 1.62f
        val big = arcHigh > 12
        show = true; dir = arcDir
        spineAlong(u)
        x = sx[0].coerceIn(14f, w.width - 14)
        if (!wentIn && u > .06f) { wentIn = true; breach(arcFrom, if (big) 1f else .5f) }
        if (!wentOut && u > .96f) { wentOut = true; breach(arcFrom + arcDir * arcLong, if (big) 1.1f else .45f) }
        if (big && u > .1f && u < .8f && (t * 24).toInt() != spray) {
            spray = (t * 24).toInt()
            w.emit(DROP, sx[9], sy[9] + 2, (w.rnd() - .5f) * 10, w.rnd() * 8, .55f, .7f, argb(0xDFF1FF))
        }
        return u >= 1.42f
    }

    override fun perform(name: String): Boolean {
        boat.step(sin(w.time * 1.4f) * .035f * (1 + w.rain + w.storm) + sin(w.time * .9f) * .02f + w.windAgo(.6f) * .0024f, 14f, 2.4f, dt)
        when (name) {
            "cruise" -> {
                if (t == 0f) { length = 2.6f + w.rnd() * 1.6f; dir = if (x < 90) 1 else if (x > w.width - 110) -1 else if (w.rnd() < .5f) -1 else 1; start = x }
                show = true; turn = 0f
                val at = (start + dir * t * 15).coerceIn(14f, w.width - 14)
                // higher out of the water than the sketch, so the fin and back read on a phone
                val sink = sea + 9 - smooth(seg(t, .2f, .9f)) * (1 - smooth(seg(t, length - .8f, length - .1f))) * 6.5f
                for (i in 0 until SPINE) { sx[i] = at - dir * i * 2.35f; sy[i] = sink + sin(t * 3 - i * .35f) * .8f + (if (i < 3) (3 - i) * .6f else 0f) }
                x = at
                if (!ringed && t > .7f) { ringed = true; w.ring(at, sea + 1, 10f, argb(0xBFDCFF), 1f) }
                return t > length
            }
            "roll" -> {
                if (t == 0f) setArc(9f, 36f)
                turn = 0f
                return swimArc(1.9f)
            }
            "leap" -> {
                if (t == 0f) { if (x > w.gapLeft - 20 && x < w.gapRight + 20) setHighArc(28f) else setArc(14f, 62f) }
                turn = 0f
                return swimArc(1.7f)
            }
            "spin" -> {
                if (t == 0f) setHighArc(29f)
                val done = swimArc(2f)
                turn = smooth(seg(-.18f + t / 2 * 1.62f, .2f, .82f)) * TAU
                return done
            }
            "tailwalk" -> {
                if (t == 0f) { start = w.treeMid - 12; dir = 1 }
                show = true; turn = 0f
                val rise = smooth(seg(t, .15f, .65f)) * (1 - smooth(seg(t, 2.6f, 3.2f)))
                val at = start + (1 - seg(t, .5f, 2.7f)) * 26 - 8
                val tilt = lerp(1.5f, -.12f + sin(t * 5) * .16f, rise)   // 0 = upright
                var px = at - dir * sin(tilt) * 2
                var py = sea + 4 + (1 - rise) * 7
                for (i in SPINE - 1 downTo 0) {
                    sx[i] = px; sy[i] = py
                    val a = tilt + sin(t * 11 - i * .55f) * .3f * rise * (i / 11f) + (if (i < 4) (4 - i) * .1f * rise else 0f)
                    px += dir * sin(a) * 2.35f; py -= cos(a) * 2.35f
                }
                x = at.coerceIn(14f, w.width - 14)
                if (rise > .5f && (t * 14).toInt() != spray) {
                    spray = (t * 14).toInt()
                    w.splash(x, sea, 3, argb(0xDFF1FF), .6f)
                    if (spray % 3 == 0) w.ring(x, sea + 1, 11f, argb(0xCFE8FF))
                }
                if (!wentOut && t > 2.95f) { wentOut = true; breach(sx[2], .9f) }
                return t > 3.6f
            }
        }
        return true
    }

    override fun draw(p: Pen) {
        if (!show) return
        val c = p.canvas
        val d = if (dir < 0) -1 else 1
        val cr = cos(turn)
        // never up into the words, wherever an arc started before the header was laid out again
        if (w.wordsBottom > 0f) for (i in 0 until SPINE) if (sx[i] < w.gapLeft + 8 || sx[i] > w.gapRight - 8) sy[i] = max(sy[i], w.wordsBottom + 9)
        for (i in 0 until SPINE) {
            val a = max(0, i - 1); val b = min(SPINE - 1, i + 1)
            val dx = sx[a] - sx[b]; val dy = sy[a] - sy[b]
            val m = hypot(dx, dy).let { if (it == 0f) 1f else it }
            nx[i] = dy / m * d; ny[i] = -dx / m * d; tx[i] = dx / m; ty[i] = dy / m
        }
        // a little larger than the sketch, about its own middle
        c.save()
        c.scale(1.15f, 1.15f, sx[5], sy[5])
        val fin = argb(0x5D9FE0); val rim = argb(0xE6F5FF)
        fin(p, 5, cr, 6f, fin, rim)
        val q = SPINE - 1
        val x = sx[q]; val y = sy[q]
        val wide = .45f + .55f * abs(cr)
        p.tri(x + tx[q] * 1.5f, y + ty[q] * 1.5f, x - tx[q] * 4.2f + nx[q] * 5 * wide, y - ty[q] * 4.2f + ny[q] * 5 * wide, x - tx[q] * 2.4f, y - ty[q] * 2.4f, fin)
        p.tri(x + tx[q] * 1.5f, y + ty[q] * 1.5f, x - tx[q] * 2.4f, y - ty[q] * 2.4f, x - tx[q] * 4.2f - nx[q] * 4.2f * wide, y - ty[q] * 4.2f - ny[q] * 4.2f * wide, fin)
        val path = p.path
        path.rewind()
        path.moveTo(sx[0] + nx[0] * .3f, sy[0] + ny[0] * .3f)
        for (i in 1 until SPINE) path.lineTo(sx[i] + nx[i] * WIDE[i], sy[i] + ny[i] * WIDE[i])
        for (i in SPINE - 1 downTo 0) path.lineTo(sx[i] - nx[i] * WIDE[i], sy[i] - ny[i] * WIDE[i])
        path.close()
        p.fillPath(argb(0x95C9FF))
        p.strokePath(rim, .8f)
        // the pale belly slides round the body when it turns: wide when it faces us, gone when the back does
        val sn = sin(turn)
        val mid = -.65f * cr
        val half = .35f + if (sn > 0) .45f * sn else .33f * sn
        val hi = (mid + half).coerceIn(-1f, 1f); val lo = (mid - half).coerceIn(-1f, 1f)
        path.rewind()
        path.moveTo(sx[1] + nx[1] * WIDE[1] * mid, sy[1] + ny[1] * WIDE[1] * mid)
        for (i in 2 until 10) path.lineTo(sx[i] + nx[i] * WIDE[i] * hi, sy[i] + ny[i] * WIDE[i] * hi)
        for (i in 9 downTo 2) path.lineTo(sx[i] + nx[i] * WIDE[i] * lo, sy[i] + ny[i] * WIDE[i] * lo)
        path.close()
        p.fillPath(argb(0xEDF7FF))
        fin(p, 4, -cr, 4.6f, fin, rim)
        if (cr > -.4f) {
            val ex = sx[2] + nx[2] * cr * .9f; val ey = sy[2] + ny[2] * cr * .9f
            p.dot(ex, ey, .95f, argb(0x14243C)); p.dot(ex + .3f, ey - .3f, .35f, argb(0xFFFFFF))
        }
        c.restore()
    }

    private fun fin(p: Pen, i: Int, side: Float, len: Float, colour: Int, rim: Int) {
        val l = WIDE[i] * side; val h = len * side
        val ax = sx[i] + nx[i] * l * .7f + tx[i] * 2.6f; val ay = sy[i] + ny[i] * l * .7f + ty[i] * 2.6f
        val px = sx[i] + nx[i] * (l + h) - tx[i] * 3.2f; val py = sy[i] + ny[i] * (l + h) - ty[i] * 3.2f
        p.tri(ax, ay, px, py, sx[i] + nx[i] * l * .7f - tx[i] * 2.2f, sy[i] + ny[i] * l * .7f - ty[i] * 2.2f, colour)
        p.line(ax, ay, px, py, rim, .6f)
    }
}

internal class Fish(val ox: Float, val oy: Float, val lag: Int, val phase: Float) {
    var x = -60f; var y = 76f; var dir = 1f
}

/**
 * Aqua's sea turtle: a fast flipper beat and a glide, turns, peeks from behind the coral, nibbles at a jellyfish,
 * pulls its head in when the fish rush by, blows bubbles, rolls.
 */
internal class Turtle(w: World) : Creature(w) {
    private val head = Pose(1f, 9f); private val neck = Pose(0f, 8f); private val roll = Pose(0f, 60f)

    override val rest = arrayOf("swim", "glide", "bubbles", "swim")
    override val moves = arrayOf("peek", "jelly", "tuck", "roll", "swim", "jelly", "bubbles")
    override val trick = "roll"
    override val tall get() = 14f
    override val home get() = .27f

    var behind = false; private set
    private var beatAt = 0f; private var flip = 0f; private var tip = 0f
    private var vx = 0f; private var vy = 0f; private var depth = 82f

    var jellyX = 0f; private set
    var jellyY = 71f; private set
    private var nip = 0f

    val fish = Array(7) { Fish((w.rnd() - .5f) * 10, (w.rnd() - .5f) * 11, 6 + it * 5, w.rnd() * TAU) }
    private val pastX = FloatArray(128) { -60f }; private val pastY = FloatArray(128) { 76f }
    private var past = 0
    private var leadX = -60f; private var leadY = 76f; private var leadDir = 1
    private var rushing = 99f

    private var length = 0f; private var goalX = 0f; private var goalY = 0f; private var at = -1f; private var count = -1; private var sent = false

    override fun reset() { at = -1f; count = -1; sent = false; behind = false; roll.v = 0f }

    override fun laidOut() { super.laidOut(); jellyX = w.treeMid }

    override val y: Float get() {
        val here = depth - h
        if (w.wordsBottom <= 0f) return here
        // eased across the gap's edge, not snapped
        return lerp(max(here, w.wordsBottom + 14), here, c01((min(x - w.gapLeft, w.gapRight - x) - 10) / 12))
    }

    /** Steering with a stroke: a fast power beat, a slow recovery, then a glide. */
    private fun paddle(toX: Float, toY: Float, power: Float = 1f) {
        if (power > 0) beatAt += dt / 2.3f
        val u = beatAt % 1
        val beat = if (u < .28f) smooth(u / .28f) else if (u < .75f) 1 - smooth((u - .28f) / .47f) else 0f
        flip = lerp(-1f, 1.45f, beat)
        val dx = toX - x; val dy = toY - depth
        val far = hypot(dx, dy)
        if (abs(dx) > 6) dir = if (dx > 0) 1 else -1
        val thrust = (if (u < .28f) 95f else 0f) * power * c01(far / 30)
        if (far > 0) { vx += dx / far * thrust * dt; vy += dy / far * thrust * .8f * dt }
        vy += (toY - depth) * .8f * dt
        vx *= exp(-(if (far < 12) 2.4f else .75f) * dt); vy *= exp(-1.6f * dt)
        x = (x + vx * dt).coerceIn(16f, w.width - 16); depth = (depth + vy * dt).coerceIn(70f, 92f)
        rotTo = (vy * .03f).coerceIn(-.3f, .3f) * dir
    }

    override fun perform(name: String): Boolean {
        sea()
        val done = act(name)
        // the tip of the front flipper follows late
        tip = approach(tip, flip, 6f, dt)
        return done
    }

    private fun act(name: String): Boolean {
        when (name) {
            "swim" -> {
                if (t == 0f) { length = 4 + w.rnd() * 3; goalX = if (x < w.width / 2) x + 90 + w.rnd() * 60 else x - 90 - w.rnd() * 60; goalY = 74 + w.rnd() * 14 }
                paddle(goalX, goalY)
                return t > length
            }
            "glide" -> {
                if (t == 0f) { length = 2.6f + w.rnd() * 1.5f; goalY = depth }
                paddle(x + dir * 30, goalY + sin(t) * 3, 0f)
                flip = approach(flip, -.35f, 3f, dt); neck.to = bump(t, .8f, 2f)
                return t > length
            }
            "bubbles" -> {
                if (t == 0f) goalY = depth
                paddle(x, goalY, .01f)
                flip = sin(t * 2) * .3f; neck.to = .5f
                if (t > .5f && t < 2.6f && (t * 5).toInt() != count) {
                    count = (t * 5).toInt()
                    w.emit(BUBBLE, x + dir * 16, y - 2, 0f, 0f, 3f, .8f + w.rnd() * 1.4f, argb(0xD8FBFF))
                }
                return t > 3
            }
            "peek" -> {
                val coral = w.treeMid
                if (at < 0) {
                    paddle(coral, 84f, 1.3f)
                    behind = abs(x - coral) <= 60
                    if (abs(x - coral) < 10 || t > 6) at = t
                    return false
                }
                val a = t - at
                paddle(coral - 2, 84f, .01f)
                flip = sin(a * 2.4f) * .25f; behind = true
                head.to = if (a < 1) 0f else 1f
                neck.to = if (a > 1.2f && a < 2.3f) 1f else if (a > 2.3f && a < 3) 0f else if (a > 3 && a < 4) 1f else 0f
                dir = if (a > 2.3f && a < 3) -1 else 1
                if (a > 4.2f) { behind = false; return true }
                return false
            }
            "jelly" -> {
                val to = jellyX - if (x < jellyX) 18f else -18f
                paddle(to, (jellyY + 3).coerceIn(70f, 90f), if (hypot(to - x, jellyY - depth) > 9) 1f else .01f)
                if (abs(x - to) < 14 && at < 0) at = t
                if (at >= 0) {
                    val a = t - at
                    dir = if (jellyX > x) 1 else -1
                    neck.to = if (a < .5f) -.3f else if (a < 2.6f) .7f + .6f * max(0f, sin(a * 9)) else 0f
                    if (a > .6f && a < 2.6f && (a * 4.5f).toInt() != count) {
                        count = (a * 4.5f).toInt(); nip = 1f
                        w.emit(BUBBLE, jellyX, jellyY, 0f, 0f, 1.2f, .6f, argb(0xD8FBFF))
                    }
                    return a > 3
                }
                return t > 8
            }
            "tuck" -> {
                if (t == 0f) goalY = depth
                paddle(x, goalY, .01f)
                flip = approach(flip, .6f, 8f, dt)
                head.to = if (t > .9f && t < 2.6f) 0f else 1f
                neck.to = if (t < .9f) .3f else 0f
                if (t > .9f && t < 1) squash(.9f)
                if (t > 2.6f) neck.to = if (t < 3.2f) .8f else 0f
                if (t > .35f && !sent) {
                    sent = true
                    leadDir = if (x < w.width / 2) -1 else 1
                    leadX = if (leadDir < 0) x + 90 else x - 90
                    leadY = y - 4
                    pastX.fill(leadX); pastY.fill(leadY)
                    for (f in fish) { f.x = leadX; f.y = leadY }
                    rushing = 0f
                }
                return t > 3.8f
            }
            "roll" -> {
                if (t == 0f) { goalY = depth; if (x < 100) dir = 1 else if (x > w.width - 100) dir = -1; count = -1; length = dir.toFloat() }
                val way = length.toInt()
                if (t < .45f) { paddle(x + way * 40, goalY, 1f); dir = way; squat = .94f; return false }
                val u = seg(t, .45f, 2.85f)
                paddle(x + way * 40, goalY - sin(u * PIF) * 8, .01f)
                dir = way; x = (x + way * 16 * dt).coerceIn(16f, w.width - 16)
                roll.v = smooth(u) * TAU; roll.to = roll.v; flip = sin(u * TAU * 1.5f) * .9f
                if ((t * 8).toInt() != count && u < 1) {
                    count = (t * 8).toInt()
                    w.emit(BUBBLE, x - way * (8 + w.rnd() * 5), y + sin(u * TAU) * 5 + (w.rnd() - .5f) * 7, 0f, 0f, .8f + w.rnd(), .4f + w.rnd() * 1.1f, argb(0xD8FBFF))
                }
                if (u >= 1) { roll.v = 0f; roll.to = 0f }
                return t > 3.5f
            }
        }
        return true
    }

    /** The jellyfish drifts in the gap; the fish follow a leader, each a little later than the one in front. */
    private fun sea() {
        nip = max(0f, nip - dt * 3)
        val reach = min(46f, max(0f, (w.gapRight - w.gapLeft) / 2 - 8))
        jellyX = w.treeMid + sin(w.time * .13f) * reach
        jellyY = 71 + sin(w.time * .31f) * 5 - max(0f, sin(w.time * 2.4f)) * 2.5f - nip * 3
        rushing += dt
        val fast = rushing < 3
        leadX += leadDir * (if (fast) 95f else 22f) * dt
        if (leadX > w.width + 60) leadDir = -1
        if (leadX < -60) leadDir = 1
        if (!fast) leadY = approach(leadY, 76 + sin(w.time * .4f) * 9, 1f, dt)
        past = (past + 1) and 127
        pastX[past] = leadX; pastY[past] = leadY
        for (f in fish) {
            val k = (past - (if (fast) f.lag shr 1 else f.lag) + 128) and 127
            val toX = approach(f.x, pastX[k] + f.ox, if (fast) 14f else 5f, dt)
            val dx = toX - f.x
            f.x = toX
            f.y = approach(f.y, pastY[k] + f.oy + sin(w.time * 3 + f.phase) * 1.2f, 5f, dt)
            if (abs(dx) > .15f) f.dir = approach(f.dir, if (dx > 0) 1f else -1f, 9f, dt)
        }
        if (w.rnd() < dt * 1.4f) w.emit(BUBBLE, w.width * (w.rnd() * .9f + .05f), 93f, 0f, 0f, 6f, .6f + w.rnd() * 1.2f, argb(0xC9FBFF))
    }

    /** A flipper in two joints: the upper arm swings, the tip bends behind it. */
    private fun flipper(p: Pen, ax: Float, ay: Float, swing: Float, bend: Float, len: Float, colour: Int) {
        val c = p.canvas
        val path = p.path
        c.save()
        c.translate(ax, ay); c.rotate(deg(swing))
        path.rewind()
        path.moveTo(2f, -.5f)
        path.quadTo(len * .3f, len * .35f, len * .02f, len * .62f)
        path.lineTo(-len * .24f, len * .5f)
        path.quadTo(-len * .18f, len * .2f, -2f, .6f)
        path.close()
        p.fillPath(colour)
        c.translate(-len * .1f, len * .54f); c.rotate(deg(bend))
        path.rewind()
        path.moveTo(len * .13f, len * .06f)
        path.quadTo(len * .08f, len * .36f, -len * .34f, len * .48f)
        path.quadTo(-len * .2f, len * .2f, -len * .13f, -len * .03f)
        path.close()
        p.fillPath(colour)
        p.dot(0f, len * .02f, len * .13f, colour)
        c.restore()
    }

    override fun draw(p: Pen) {
        val c = p.canvas
        val cr = cos(roll.v)
        val light = argb(0xA6F0C0); val edge = argb(if (w.night) 0xBDF5DA else 0x0E4D38)
        val bend = (tip - flip).coerceIn(-.8f, .8f)
        c.save()
        c.translate(x, y); c.rotate(deg(rot))
        val f = if (abs(face) < .62f) (if (face < 0) -.62f else .62f) else face
        val s = sq.coerceIn(.8f, 1.2f)
        // a roll shows the pale belly, through a narrower shape and never a thin one
        val over = if (abs(cr) < .55f) (if (cr < 0) -.55f else .55f) else cr
        c.scale(f / kotlin.math.sqrt(s), s * over)
        flipper(p, 2.5f, 0f, flip * .8f - .55f, bend, 11f, argb(0x4FA87C))
        flipper(p, -7f, 0f, -flip * .35f + .5f, -bend * .5f, 6f, argb(0x4FA87C))
        if (head.v > .05f) {
            val hx = 8 + head.v * 5 + neck.v * 3
            p.line(7f, 0f, hx, -1 - neck.v * .8f, light, 3.6f * head.v + .6f)
            p.dot(hx + .6f, -1.6f - neck.v * .8f, 3.7f * (.55f + .45f * head.v), light)
            if (head.v > .5f) {
                eye(p, hx + 2, -2.6f - neck.v * .8f, .95f)
                p.line(hx + 2.2f, .2f - neck.v * .8f, hx + 4, -.4f - neck.v * .8f, argb(0x2F8F68), .5f)
            }
        }
        val path = p.path
        if (cr >= 0) {
            p.oval(0f, .6f, 10.6f, 3.6f, argb(0xE9E3A6))
            path.rewind()
            p.box.set(-10.6f, -7.6f, 10.6f, 7.6f)
            path.arcTo(p.box, 180f, 180f, true)
            path.quadTo(0f, 3.2f, -10.6f, 0f)
            path.close()
            p.fillPath(argb(0x3FBF90)); p.strokePath(edge, .6f)
            val seam = argb(0x1F7A5A)
            p.line(-4.4f, -6.6f, -2.6f, .4f, seam, .9f); p.line(3.6f, -6.6f, 2.4f, .4f, seam, .9f); p.quad(-8.6f, -3.4f, 0f, -4.6f, 8.6f, -3.4f, seam, .9f)
        } else {
            p.oval(0f, -1f, 10.6f, 6f, argb(0xE9E3A6))
            val seam = argb(0xB8AC62)
            p.line(-9f, -1f, 9f, -1f, seam, .6f); p.line(-3.5f, -6f, -3.5f, 4f, seam, .6f); p.line(3.5f, -6f, 3.5f, 4f, seam, .6f)
        }
        flipper(p, 4f, 1.5f, flip, bend, 13f, argb(0x8EE6AE))
        flipper(p, -8f, 1.4f, -flip * .45f + .35f, -bend * .5f, 6.5f, argb(0x8EE6AE))
        c.restore()
    }
}
