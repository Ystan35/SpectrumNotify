package my.spectrum.notify

import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/**
 * Autumn's squirrel: sits, flicks its tail, freezes, darts, runs up the trunk and comes down head first, buries an
 * acorn, leaps from the branch; in rain the tail is its umbrella.
 */
internal class Squirrel(w: World) : Creature(w) {
    private val run = Pose(0f, 16f); private val tcx = Pose(-15f, 14f); private val tcy = Pose(-7f, 14f); private val tex = Pose(-8f, 11f); private val tey = Pose(-19f, 11f)
    private val paw = Pose(0f); private val dig = Pose(0f); private val head = Pose(0f, 18f); private val look = Pose(0f)

    override val rest = arrayOf("sit", "flick", "freeze", "sit")
    override val moves = arrayOf("dart", "climb", "dig", "freeze", "dart", "leap", "flick")
    override val wet = arrayOf("umbrella")
    override val trick get() = if (w.hasTree) "leap" else "dart"
    override val home get() = .32f

    override fun can(name: String) = w.hasTree || (name != "climb" && name != "leap")

    private var length = 0f; private var heading = 1; private var hops = 0; private var hopped = 0; private var from = 0f; private var t0 = 0f
    private var clod = -1; private var carries = false; private var everCarried = false
    private var hole = 0f; private var mound = 0f; private var drop = 0f; private var faced = 0
    // the climb
    private var phase = 0; private var since = 0f; private var side = 1; private var sitLook = 0
    private var fromX = 0f; private var fromY = Float.NaN; private var shedAt = -1; private var landed = false

    override fun reset() {
        hops = 0; hopped = 0; clod = -1; carries = false; everCarried = false; hole = 0f; mound = 0f; drop = 0f; faced = 0
        phase = 0; fromY = Float.NaN; shedAt = -1; landed = false; sitLook = 0
    }

    /** The trunk's foot and the perch on the low branch, where this header's tree stands. */
    private val foot get() = w.treeX(204f)
    private val perchX get() = w.treeX(223f)
    private val perchY get() = w.treeY(64.6f - w.bend(66f) * .1f)

    // up in the tree it is inside the gap; the words' limit is only for the ground
    override val y: Float get() = if (base.isNaN()) super.y else base - h

    override fun perform(name: String): Boolean {
        when (name) {
            "sit" -> {
                if (t == 0f) length = 2 + w.rnd() * 1.5f
                paw.to = 1f; head.to = sin(t * 14) * .09f * (if (t % 1.6f < .8f) 1 else 0); tex.to = -8 + bump(t, 1f, 1.3f) * 6
                return t > length
            }
            "freeze" -> {
                if (t == 0f) heading = if (w.rnd() < .5f) -1 else 1
                if (t < .18f) squat = .82f
                if (t > .9f) dir = heading
                tcx.to = -12f; tex.to = -4f; tey.to = -22f; head.to = if (t > .18f) -.25f else 0f; look.to = 1f
                if (t > .18f && t < 1.9f) freeze()
                return t > 2.3f
            }
            "dart" -> {
                if (t == 0f) {
                    heading = if (x < 90) 1 else if (x > w.width - 80) -1 else if (w.rnd() < .5f) -1 else 1
                    hops = 2 + (w.rnd() * 3).toInt(); from = x; t0 = .22f
                }
                dir = heading
                if (t < .22f) { head.to = -.2f; return false }
                run.to = 1f; tcx.to = -12f; tcy.to = -13f; tex.to = -21f; tey.to = -9 + sin(t * 20) * 3
                if (hopped < hops) {
                    val u = t - t0
                    if (u < .2f) {
                        val k = u / .2f
                        x = (from + heading * 13 * k).coerceIn(14f, w.width - 14); h = 4.5f * 4 * k * (1 - k); squat = 1 + .1f * (1 - 2 * k); rot = heading * (k - .5f) * .45f
                    } else {
                        x = (from + heading * 13f).coerceIn(14f, w.width - 14); h = 0f; squat = .84f
                        if (u > .27f) { hopped++; from = x; t0 = t }
                    }
                    return false
                }
                run.to = 0f; tcx.to = -15f; tcy.to = -7f; tex.to = -8f; tey.to = -19f
                return t > t0 + .9f
            }
            "flick" -> {
                val k = (t % .55f) / .55f
                val f = if (t < 1.65f) sin(k * PIF * 3) * (1 - k) else 0f
                tex.to = -8 + f * 11; tey.to = -19 + abs(f) * 4; tcx.to = -15 + f * 3; head.to = -.1f
                return t > 2.2f
            }
            "climb" -> return climbing(false)
            "leap" -> return climbing(true)
            "dig" -> {
                if (t == 0f) { carries = true; everCarried = true }
                if (t < .7f) { paw.to = 1f; head.to = sin(t * 9) * .2f; return false }
                if (t < 2) {
                    dig.to = 1f; head.to = .55f
                    if ((t * 9).toInt() != clod) {
                        clod = (t * 9).toInt()
                        w.emit(DROP, x + dir * 7, w.ground(x), -dir * (8 + w.rnd() * 16), -(14 + w.rnd() * 18), .5f, .8f, argb(0x8A5A4A))
                    }
                    tey.to = -21f; hole = seg(t, .7f, 1.9f)
                    return false
                }
                if (t < 2.7f) { dig.to = .55f; head.to = .5f; drop = seg(t, 2f, 2.45f); return false }
                if (t < 3.5f) {
                    carries = false
                    val pat = bump((t - 2.7f) % .4f, 0f, .4f)
                    dig.to = .5f + .5f * pat; head.to = .3f
                    if (pat > .9f) squat = .85f
                    mound = seg(t, 2.7f, 3.4f)
                    return false
                }
                if (faced == 0) faced = dir
                head.to = if (t < 4.1f) -.2f else 0f; look.to = 1f
                dir = if (t > 3.7f && t < 4.4f) -faced else faced
                return t > 5
            }
            "umbrella" -> {
                if (t == 0f) length = 4 + w.rnd() * 2
                val k = smooth(seg(t, .15f, .6f)) * (1 - smooth(seg(t, length - .5f, length)))
                if (t < .15f) squat = .85f
                tcx.to = lerp(-15f, -13f, k); tcy.to = lerp(-7f, -24f, k); tex.to = lerp(-8f, 9f, k); tey.to = lerp(-19f, -20f, k)
                paw.to = 1f; head.to = .18f * k; squat = 1 - .08f * k
                return t > length
            }
        }
        return true
    }

    private fun stream() { tcx.to = -12f; tcy.to = -13f; tex.to = -21f; tey.to = -9 + sin(t * 22) * 3 }
    private fun running() { run.to = 1f; stream(); squat = 1 + sin(t * 26) * .1f }

    /** Running about the branches shakes a few leaves loose. */
    private fun shed() {
        if ((t * 7).toInt() == shedAt) return
        shedAt = (t * 7).toInt()
        if (w.rnd() < .6f) w.looseLeaf(x + (w.rnd() - .5f) * 14, (if (base.isNaN()) w.ground(x) else base) - 6, (w.rnd() - .5f) * 16, -4f)
    }

    private fun next() { phase++; since = t; fromX = x }

    /** Run to the trunk, up it, out on the branch; then come down head first, or leap. */
    private fun climbing(leap: Boolean): Boolean {
        val s = w.treeScale
        val y0 = w.ground(foot) + 1
        if (phase == 0) { phase = if (base.isNaN()) 1 else 3; since = t; fromX = x }
        val a = t - since
        when {
            phase == 1 -> {
                val dist = foot - 7 * (if (fromX < foot) 1 else -1) - fromX
                val time = abs(dist) / 75 + .05f
                dir = if (dist >= 0) 1 else -1
                val u = seg(a, 0f, time)
                x = fromX + dist * u; h = abs(sin(u * time * 16)) * 3.5f; running()
                if (u >= 1) { next(); side = dir }
            }
            phase == 2 -> {   // vertical: nose up, belly to the bark
                val u = seg(a, .12f, .95f)
                dir = side
                x = foot + w.bend(lerp(97f, 70f, u)) * s - side * 2.5f; h = 0f; base = lerp(y0 - 5, w.treeY(70f), u)
                if (a < .12f) squat = .8f else { running(); rotTo = -side * 1.5f; rot = rotTo; shed() }
                if (u >= 1) next()
            }
            phase == 3 -> {   // out along the branch and sit
                val u = seg(a, 0f, .4f)
                if (fromY.isNaN()) { fromX = x; fromY = if (base.isNaN()) y0 else base }
                dir = if (u < 1) 1 else if (sitLook != 0) sitLook else 1
                x = lerp(fromX, perchX, u) + w.bend(64f) * u * .6f * s; base = lerp(fromY, perchY, u); h = 0f
                if (u < 1) { running(); shed() } else {
                    paw.to = 1f; head.to = if (a > .9f && a < 1.4f) .3f else 0f
                    if (a > 1.1f) sitLook = if (leap) -1 else 1
                    tex.to = -12f; tey.to = -14f
                }
                if (a > (if (leap) 1.6f else 2.6f)) { next(); fromY = Float.NaN }
            }
            leap -> when (phase) {
                4 -> {
                    dir = -1; base = perchY; x = perchX + w.bend(64f) * .6f * s
                    val k = seg(a, 0f, .32f)
                    head.to = .3f; look.to = 1f; squat = 1 - .3f * k; rot = -.14f * k; rotTo = rot; tcy.to = -16f; tex.to = -6 - k * 8
                    if (a > .34f) { next(); fromY = base; squash(1.2f); w.limb.v += 9f; shed() }
                }
                5 -> {
                    val u = seg(a, 0f, .62f)
                    val to = max(16f, fromX - 50 * s)
                    dir = -1; x = lerp(fromX, to, u); base = lerp(fromY, w.ground(to) + 1, u); h = 13 * 4 * u * (1 - u); squat = 1 + .14f * abs(1 - 2 * u)
                    run.to = 1f; tcx.to = -12f; tcy.to = lerp(-16f, -18f, u); tex.to = -20f; tey.to = lerp(-6f, -22f, u)
                    rot = -lerp(-.35f, .55f, u); rotTo = rot
                    if (u >= 1) {
                        next(); base = Float.NaN; h = 0f; rot = 0f; squash(.74f)
                        for (i in 0 until 4) w.emit(DROP, x + (i - 1.5f) * 4, w.ground(x), (i - 1.5f) * 12, -12f, .4f, .8f, argb(0x8A5A4A))
                    }
                }
                else -> { base = Float.NaN; h = 0f; paw.to = if (a > .35f) 1f else 0f; look.to = 1f; return a > 1.2f }
            }
            else -> when (phase) {
                4 -> {
                    val u = seg(a, 0f, .4f)
                    if (fromY.isNaN()) { fromX = x; fromY = 0f }
                    dir = -1; x = lerp(fromX, w.treeX(207f), u); base = lerp(perchY, w.treeY(68f), u); running()
                    if (u >= 1) next()
                }
                5 -> {   // head first down the trunk, in four scampers
                    val u = seg(a, 0f, 1.15f)
                    val steps = floor(u * 4) + smooth(c01((u * 4 % 1) * 2))
                    dir = 1; base = lerp(w.treeY(68f), y0 - 7, min(1f, steps / 4)); x = foot + 2.5f; rot = 1.52f; rotTo = rot
                    run.to = .85f; tcx.to = -13f; tex.to = -19f; tey.to = -4 + sin(t * 9) * 2
                    shed()
                    if (u >= 1) next()
                }
                else -> {
                    base = Float.NaN
                    h = 4 * 4 * c01(a / .22f) * (1 - c01(a / .22f)); x = lerp(fromX, fromX + 9, c01(a / .22f)); dir = 1
                    if (a > .22f && !landed) { landed = true; squash(.82f) }
                    return a > 1
                }
            }
        }
        return false
    }

    private fun acorn(p: Pen, ax: Float, ay: Float) {
        p.oval(ax, ay, 1.9f, 2.2f, argb(0xB06D2C))
        p.oval(ax, ay - 1.5f, 2.2f, 1.2f, argb(0x6D3D18))
        p.line(ax, ay - 2.5f, ax + .5f, ay - 3.6f, argb(0x6D3D18), .6f)
    }

    override fun draw(p: Pen) {
        val c = p.canvas
        val at = y
        val orange = argb(0xF08532); val dark = argb(0xC25F1E); val cream = argb(0xFFE4C2)
        val fur = argb(if (w.night) 0xFFC27A else 0x7A3410)
        val gy = w.ground(x) + 1
        if (base.isNaN()) shadow(p, gy, 8.5f)
        if (hole > 0) p.oval(x + dir * 9, gy + .3f, 4.5f * hole, 1.3f * hole, argb(0x3A1A14))
        if (mound > 0) p.oval(x + dir * 9, gy, 3.8f, 1.6f * mound, argb(0x6A3A34))
        // head, or the tail (and the umbrella) when it stands higher; up in the tree there is nothing to keep out of
        enter(p, at, 5f, 1.05f, reach = if (base.isNaN()) 1.05f * max(20.5f, max(-tey.v, -tcy.v) + 4) else 0f)
        val r = run.v
        val sway = lag.x * 7
        // the tail: fur along one curve, the tip lagging behind
        val bx = -3.5f; val by = -4.5f - r
        val cx = tcx.v - lag.x * 3; val cy = tcy.v + sway * .5f
        val ex = tex.v - lag2.x * 4; val ey = tey.v + lag2.x * 9 + sin(w.time * 2) * .6f
        for (pass in 0..1) for (i in 0..11) {
            val u = i / 11f; val m = 1 - u
            val tx = m * m * bx + 2 * m * u * cx + u * u * ex
            val ty = m * m * by + 2 * m * u * cy + u * u * ey
            val wide = 1.8f + sin(u * 2.6f) * 3.4f
            if (pass == 0) p.dot(tx, ty, wide + .55f, fur) else p.dot(tx, ty, wide, orange)
        }
        p.quad(bx - 1, by - 1, cx + 1, cy, ex, ey, argb(0xFFD29A), 1.3f)
        p.oval(-2 - r * 3, -3.8f - r, 3.9f, 3.6f, dark)
        p.oval(0f, lerp(-6.4f, -5.6f, r), lerp(4.5f, 7f, r), lerp(5.7f, 3.9f, r), orange, lerp(.22f, -.06f, r))
        p.oval(lerp(2f, 1.5f, r), lerp(-5f, -4f, r), lerp(2.6f, 4.6f, r), lerp(3.9f, 1.9f, r), cream, lerp(.22f, -.06f, r))
        p.line(-1.5f - r * 3, -2f, lerp(1.6f, -7f, r), -.6f, orange, 2.4f)
        p.oval(lerp(1.6f, -7f, r), -.6f, 2.5f, 1f, dark)
        val dg = dig.v
        val hx = lerp(3.6f, 7.6f, r) + dg * 2
        val hy = lerp(-12.6f, -8.6f, r) + dg * 4.5f
        c.save()
        c.translate(hx, hy); c.rotate(deg(head.v))
        p.tri(-2.6f, -2.6f, -2.2f, -7.4f, .2f, -3.6f, dark)
        p.dot(0f, 0f, 4f, orange)
        p.tri(-.4f, -3.4f, 1.6f, -7.8f, 2.8f, -2.8f, orange)
        p.tri(.5f, -3.8f, 1.5f, -6.2f, 2f, -3.3f, cream)
        p.oval(2.4f, 1.2f, 2.7f, 2f, cream)
        eye(p, 1.6f, -.7f, 1.1f, look.v * .8f)
        p.dot(4.6f, .6f, .75f, argb(0x4A2413))
        c.restore()
        val pawX = lerp(lerp(6.4f, 11f, r), 8.5f, dg)
        val pawY = lerp(lerp(-6.8f, -.8f, r), -1 + sin(w.time * 40) * 1.4f * (if (hole < 1) 1 else 0), dg)
        if (carries && (paw.v > .3f || dg > .3f)) acorn(p, lerp(pawX + .5f, 9f, drop), lerp(pawY, -1.6f, drop))
        else if (paw.v > .5f && !everCarried) acorn(p, pawX + .5f, pawY)
        val back = if (carries) 1f else 0f
        p.line(1.6f, -8 + r * 2, pawX - back, pawY + 1, dark, 1.8f)
        p.dot(pawX - back, pawY + 1, 1f, cream)
        c.restore()
    }
}

/**
 * Winter's penguin: waddles with planted feet, slips and catches itself, flops and slides, tries to catch a flake,
 * looks up at the lights; its long slide ends in a spin; in heavy snow a cap of it gathers on its head.
 */
internal class Penguin(w: World) : Creature(w) {
    private val wing = Pose(.12f, 20f); private val prone = Pose(0f, 16f); private val up = Pose(0f); private val beak = Pose(0f)
    private val lean = Pose(0f, 14f); private val spin = Pose(0f, 60f)

    override val rest = arrayOf("stand", "aurora", "catch", "stand")
    override val moves = arrayOf("waddle", "waddle", "slip", "flop", "catch", "slide", "aurora")
    override val wet = arrayOf("shake", "stand")
    override val trick = "slide"
    override val home get() = .33f

    private var length = 0f; private var heading = 1; private var steps = 0
    // the gait: where each foot stands, and the step under way
    private var left = Float.NaN; private var right = 0f; private var leftUp = 0f; private var rightUp = 0f
    private var stepNo = -1; private var stepFrom = 0f; private var stepTo = 0f; private var x0 = 0f; private var x1 = 0f
    private var bob = 0f; private var roll = 0f
    private var began = Float.NaN; private var hit = false; private var spray = -1; private var shaken = false; private var slipped = false
    private var flake = false; private var px = 0f; private var py = 0f; private var fx = 0f
    /** Snow gathered on its head, 0 to 1. */
    private var cap = 0f
    // the groove its belly leaves
    private val trailX = FloatArray(64); private val trailT = FloatArray(64); private var trailHead = 0; private var trailN = 0

    override fun reset() {
        left = Float.NaN; leftUp = 0f; rightUp = 0f; bob = 0f; roll = 0f; stepNo = -1
        began = Float.NaN; hit = false; spray = -1; shaken = false; slipped = false; flake = false
    }

    override fun perform(name: String): Boolean {
        if (name != "shake") cap = max(0f, cap - dt * .03f)
        when (name) {
            "stand" -> {
                if (t == 0f) length = 2 + w.rnd() * 2
                val f = if (t > 1 && t < 1.6f) sin((t - 1) * 26) else 0f
                wing.to = .12f + abs(f) * .8f; lean.to = bump(t, 1.9f, 2.9f) * .09f
                return t > length
            }
            "waddle" -> {
                if (t == 0f) { heading = if (x < 90) 1 else if (x > w.width - 80) -1 else if (w.rnd() < .5f) -1 else 1; steps = 5 + (w.rnd() * 5).toInt() }
                dir = heading
                if (t < .3f) { lean.to = .1f; return false }
                return walk(t - .3f, 4.6f, .3f, steps) && t > .3f + steps * .3f + .2f
            }
            "slip" -> {
                if (t == 0f) heading = if (x < 120) 1 else if (x > w.width - 100) -1 else dir
                dir = heading
                if (t < .9f) { walk(t, 4.6f, .3f, 3); return false }
                val a = t - .9f
                left = Float.NaN
                if (a < .45f) {
                    val k = smooth(a / .14f)
                    lean.to = -.75f * k; rot = -.75f * k * dir; wing.to = 1.4f + sin(a * 50) * 1.3f; beak.to = 1f; h = 0f
                } else if (a < 1.3f) {
                    val k = seg(a, .45f, 1.3f)
                    lean.to = sin(k * 11) * .4f * (1 - k); wing.to = 1.6f * (1 - k) + .12f
                    if (!slipped) { slipped = true; squash(.8f); w.splash(x - dir * 4, w.ground(x), 5, argb(0xE8F7FF), .6f) }
                }
                return a > 2
            }
            "flop" -> return sliding(false)
            "slide" -> return sliding(true)
            "catch" -> {
                val at = y
                if (t == 0f) fx = x + dir * 16
                if (t < 1.9f) {
                    val u = seg(t, .1f, 1.9f)
                    flake = true; px = lerp(fx, x + dir * 7, smooth(u)) + sin(t * 5) * 2.5f * (1 - u); py = lerp(at - 30, at - 21, u)
                }
                up.to = if (t > .35f && t < 2.4f) 1f else 0f
                beak.to = if (t > 1.2f && t < 1.92f) 1f else 0f
                wing.to = if (t > 1.1f && t < 2) .55f + sin(t * 16) * .2f else .12f
                lean.to = if (t > 1.2f && t < 1.9f) .14f else 0f
                if (t > 1.9f) flake = false
                if (t > 1.9f && t < 1.96f) squash(.86f)
                if (t > 2.4f && t < 3) lean.to = sin((t - 2.4f) * 20) * .1f
                return t > 3.2f
            }
            "aurora" -> {
                up.to = if (t > .4f && t < 4) .85f else 0f
                lean.to = sin(t * 1.3f) * .08f; wing.to = if (t > 2 && t < 2.7f) .7f else .1f
                return t > 4.6f
            }
            "shake" -> {
                if (t < 2.4f) { cap = max(cap, smooth(t / 2.2f)); up.to = if (t > 1.6f) -.4f else 0f }
                else if (t < 3.3f) {
                    val k = sin((t - 2.4f) * 38) * (1 - seg(t, 2.4f, 3.3f))
                    lean.to = k * .3f; rot = k * .2f; wing.to = .8f + k * .7f
                    if (cap > 0) {
                        for (i in 0 until 10) w.emit(DROP, x + (w.rnd() - .5f) * 8, y - 20, (w.rnd() - .5f) * 55, -w.rnd() * 25, .6f, .9f, argb(0xEEFAFF))
                        cap = 0f
                    }
                }
                return t > 4
            }
        }
        return true
    }

    /** A gait with planted feet: one stays put while the other swings past it. True when the [n] steps are done. */
    private fun walk(u0: Float, stride: Float, per: Float, n: Int): Boolean {
        val i = (u0 / per).toInt()
        val u = (u0 / per) % 1
        if (left.isNaN()) { left = x - 2.4f; right = x + 2.8f; stepNo = -1 }
        if (i >= n) { leftUp = 0f; rightUp = 0f; bob = 0f; roll = 0f; return true }
        val isLeft = i % 2 == 0
        if (i != stepNo) {
            stepNo = i
            stepFrom = if (isLeft) left else right
            val other = if (isLeft) right else left
            stepTo = (other + dir * stride * .72f).coerceIn(12f, w.width - 12)
            x0 = x; x1 = (other + stepTo) / 2
        }
        val s = smooth(u)
        val foot = lerp(stepFrom, stepTo, s)
        val lift = sin(u * PIF) * 2
        if (isLeft) { left = foot; leftUp = lift; rightUp = 0f } else { right = foot; rightUp = lift; leftUp = 0f }
        x = lerp(x0, x1, s); bob = sin(u * PIF) * 1.1f; roll = (if (isLeft) 1 else -1) * sin(u * PIF) * .2f; wing.to = .35f + sin(u * PIF) * .25f
        return false
    }

    private fun sliding(trick: Boolean): Boolean {
        if (t == 0f) {
            heading = if (x < w.width * .4f) 1 else if (x > w.width * .65f) -1 else if (w.rnd() < .5f) -1 else 1
            length = min(if (trick) 118f else 48f, if (heading > 0) w.width - 25 - x else x - 25).coerceAtLeast(12f)
        }
        dir = heading
        left = Float.NaN
        val windup = if (trick) .45f else .35f
        val go = if (trick) 2f else 1.05f
        if (t < windup) { lean.to = -.18f; rot = -.2f * dir * smooth(t / windup); wing.to = 1.5f; squat = .86f; return false }
        val a = t - windup
        if (a < .26f) {   // dive
            val u = a / .26f
            if (began.isNaN()) began = x
            x = began + dir * 9 * u; h = 5 * 4 * u * (1 - u); prone.to = 1f; wing.to = 1.9f
            return false
        }
        if (a < .26f + go) {
            val u = (a - .26f) / go
            val e = 1 - (1 - u) * (1 - u)
            if (!hit) { hit = true; squash(.75f); began = x; w.splash(x, w.ground(x), 8, argb(0xE8F7FF), .7f) }
            x = began + dir * (length - 9) * e; h = 0f; prone.to = 1f; wing.to = 1.9f + sin(a * 9) * .12f
            trailHead = (trailHead + 1) % 64; trailX[trailHead] = x; trailT[trailHead] = w.time
            if (trailN < 64) trailN++
            if (trick && u > .18f && u < .72f) spin.to = smooth((u - .18f) / .54f) * TAU else if (trick && u >= .72f) spin.v = 0f
            if (u < .55f && (a * 20).toInt() != spray) {
                spray = (a * 20).toInt()
                w.emit(DROP, x - dir * 9, w.ground(x), -dir * (5 + w.rnd() * 20), -(8 + w.rnd() * 16), .45f, .7f, argb(0xE8F7FF))
            }
            return false
        }
        val b = a - .26f - go
        if (b < .3f) { prone.to = 1f; wing.to = .6f; spin.v = 0f; return false }
        if (b < .9f) { wing.to = 1.1f; squat = .9f; return false }
        if (b < 1.6f) {
            val k = sin((b - .9f) * 40) * (1 - seg(b, .9f, 1.6f))
            rot = k * .18f; lean.to = k * .2f; wing.to = .8f + k * .8f
            if (!shaken) {
                shaken = true
                for (i in 0 until 8) w.emit(DROP, x + (w.rnd() - .5f) * 7, w.ground(x) - 10, (w.rnd() - .5f) * 48, -w.rnd() * 24, .55f, .8f, argb(0xEEFAFF))
            }
            return false
        }
        return b > 2
    }

    private fun groove(p: Pen) {
        for (i in 1 until trailN - 1) {
            val a = (trailHead - i + 64) % 64
            val b = (a + 63) % 64
            val al = c01(1 - (w.time - trailT[a]) / 7)
            if (al <= 0) break
            if (abs(trailX[a] - trailX[b]) > 12) continue
            val ya = w.ground(trailX[a]); val yb = w.ground(trailX[b])
            p.alpha = al
            p.line(trailX[a], ya + 1.2f, trailX[b], yb + 1.2f, argb(if (w.night) 0x15303D else 0x9DBBD3), 2.6f)
            p.line(trailX[a], ya + 2.7f, trailX[b], yb + 2.7f, argb(if (w.night) 0x8AB6CB else 0xFFFFFF), .6f)
        }
        p.alpha = 1f
    }

    override fun draw(p: Pen) {
        val c = p.canvas
        val at = y
        val pr = prone.v
        val body = argb(0x628AA8); val rim = argb(if (w.night) 0xB5D5EA else 0x33546B); val white = argb(0xFBFDFF)
        val gy = w.ground(x) + 1
        groove(p)
        shadow(p, gy, if (pr > .5f) 12f else 8f)
        if (pr < .3f && h < 1) {   // feet live on the ground, the body rocks over them
            val fl = if (left.isNaN()) x - 2.4f * dir else left
            val fr = if (left.isNaN()) x + 2.8f * dir else right
            p.oval(fl + dir * .8f, min(at - 1 + .2f, w.ground(fl) + .2f) - leftUp, 2.9f, 1.15f, argb(0xE8890F))
            p.oval(fr + dir * .8f, min(at - 1 + .6f, w.ground(fr) + .6f) - rightUp, 2.9f, 1.15f, argb(0xFFA733))
        }
        c.save()
        c.translate(x, at - bob)
        c.rotate(deg(rot + roll))
        // a turn or a spin narrows the body, never to a sliver
        val turn = if (spin.v != 0f) cos(spin.v) else 1f
        val f = if (abs(face) < .62f) (if (face < 0) -.62f else .62f) else face
        val sq = this.sq.coerceIn(.75f, 1.25f)
        c.scale(f * (if (turn < 0) -1 else 1) * max(.62f, abs(turn)) / kotlin.math.sqrt(sq), sq)
        c.translate(0f, -5.6f * pr); c.rotate(deg(pr * 1.5f)); c.translate(0f, pr * 9)
        if (pr > .3f) { p.oval(-3f, -.6f, 2.6f, 1.1f, argb(0xFFA733), -.9f); p.oval(2f, 0f, 2.6f, 1.1f, argb(0xE8890F), -.9f) }
        p.tri(-4f, -3f, -9.5f, -1.2f, -4f, -6f, body)
        p.oval(0f, -9f, 6.3f, 8.4f, rim)
        p.oval(-.2f, -8.8f, 5.8f, 8f, body)
        p.oval(1.6f, -8f, 4f, 6.7f, white)
        c.save()
        c.translate(1f, -15.6f); c.rotate(deg(-up.v * .7f - pr * 1.25f))
        p.dot(0f, 0f, 4.7f, rim); p.dot(-.1f, .1f, 4.3f, body)
        p.oval(1.6f, .5f, 2.9f, 2.8f, white)
        eye(p, 2f, -.4f, 1.05f, .3f, -up.v)
        val o = beak.v
        p.tri(3.6f, -.2f - o * 1.2f, 8.4f, .8f - o * 2.6f, 3.8f, 1f, argb(0xFFA733))
        p.tri(3.6f, .9f, 7.4f, 1.4f + o * 2, 3.6f, 2.1f, argb(0xE8890F))
        if (cap > .02f) p.oval(-.4f, -4.1f, 3.8f * cap, 2 * cap, argb(0xF4FBFF))
        c.restore()
        p.quad(-3.4f, -11.8f, 1f, -9.6f, 5f, -11.6f, argb(0xFF5D6E), 1.9f)
        p.line(-2.6f, -11f, -4.6f - lag.x * 3, -7 + lag.x * 2, argb(0xFF5D6E), 1.6f)
        c.save()
        c.translate(-2.2f, -11.6f); c.rotate(deg(wing.v + lag2.x * .5f))
        p.oval(0f, 4.6f, 2.1f, 5f, rim)
        p.oval(.1f, 4.5f, 1.6f, 4.5f, argb(0x49708E))
        c.restore()
        c.restore()
        if (flake) {
            p.alpha = w.keepClear(px, py)
            val colour = argb(if (w.night) 0xFFFFFF else 0x4A7A9C)
            p.dot(px, py, 1.3f, colour)
            p.line(px - 2.2f, py, px + 2.2f, py, colour, .35f); p.line(px, py - 2.2f, px, py + 2.2f, colour, .35f)
            p.alpha = 1f
        }
    }
}
