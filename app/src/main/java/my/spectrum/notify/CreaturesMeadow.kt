package my.spectrum.notify

import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

private const val INK = 0x2F7A2BL

/** Sakura's rabbit: nibbles, listens, sniffs a petal, sneezes, bounds, the "binky"; in rain it washes its ears. */
internal class Rabbit(w: World) : Creature(w) {
    private val stand = Pose(0f, 11f); private val down = Pose(0f); private val earA = Pose(-.28f, 10f); private val earB = Pose(-.55f, 8f)
    private val head = Pose(0f); private val paw = Pose(0f); private val chew = Pose(0f); private val kick = Pose(0f); private val flight = Pose(0f)

    override val rest = arrayOf("rest", "nibble", "listen", "rest", "nibble")
    override val moves = arrayOf("bound", "sniff", "sneeze", "listen", "nibble", "binky", "bound")
    override val wet = arrayOf("wash")
    override val trick = "binky"
    override val home get() = .31f

    private var length = 0f; private var hops = 0; private var hopped = 0; private var from = 0f; private var t0 = 0f
    private var heading = 1; private var going = false; private var flying = false
    private var there = -1f; private var leg = -1f; private var legFrom = 0f; private var legTo = 0f
    private var petal = false; private var px = 0f; private var py = 0f

    override fun reset() {
        length = 0f; hops = 0; hopped = 0; going = false; flying = false; there = -1f; leg = -1f; petal = false; t0 = 0f
    }

    override fun perform(name: String): Boolean {
        when (name) {
            "rest" -> {
                if (t == 0f) length = 1.6f + w.rnd() * 1.6f
                head.to = bump(t, .6f, 1.4f) * -.18f; earA.to = -.28f + bump(t, 1f, 1.25f) * .3f
                return t > length
            }
            "nibble" -> {
                val up = t > 1.7f && t < 2.5f
                down.to = if (up) 0f else 1f; chew.to = 1f; earA.to = if (up) 0f else -.55f; earB.to = if (up) -.1f else -.8f
                return t > 3.4f
            }
            "listen" -> {
                earA.to = if (t > .2f && t < 1.3f) .55f else -.25f
                earB.to = if (t > 1.4f && t < 2.6f) -1.2f else -.5f
                head.to = if (t > .55f && t < 1.4f) -.18f else if (t > 1.7f && t < 2.7f) .2f else 0f
                if (t > 2.8f) { earA.to = .05f; earB.to = .05f }
                return t > 3.3f
            }
            "sniff" -> {
                if (t < .12f) squat = .86f
                val up = t > .12f && t < 2.6f
                stand.to = if (up) 1f else 0f; head.to = if (up) lerp(-.5f, .35f, seg(t, .5f, 2.4f)) else 0f
                earA.to = if (up) .1f else -.3f; earB.to = if (up) -.15f else -.5f; chew.to = if (t > .7f && t < 2.3f) .7f else 0f
                petal = t > .2f && t < 2.9f
                px = x + dir * lerp(24f, -6f, seg(t, .2f, 2.9f)); py = y - lerp(28f, 8f, seg(t, .2f, 2.9f)) + sin(t * 6) * 2
                return t > 3
            }
            "sneeze" -> {
                val at = y
                if (t < 1.1f) {
                    petal = true
                    val u = seg(t, 0f, 1.1f)
                    px = x + dir * (12 + 16 * (1 - u)) + sin(t * 7) * 3 * (1 - u); py = at - 13 - 14 * (1 - u)
                } else if (t < 1.85f) {
                    petal = true
                    val k = seg(t, 1.3f, 1.75f)
                    px = x + dir * (12 - k * 3); py = at - 13 - k * 3
                    head.to = -.65f * smooth(k); earA.to = -1.05f; earB.to = -1.05f; squat = lerp(1f, 1.14f, k); chew.to = if (t < 1.3f) 1f else 0f
                } else {
                    if (petal) { petal = false; squash(.84f); w.looseLeaf(px, py, dir * 26f, -20f)?.z = 2 }
                    head.to = if (t < 2.1f) .75f else 0f; earA.to = if (t < 2.2f) .35f else -.4f; earB.to = earA.to
                    if (t > 2.3f && t < 3) {
                        val k = sin((t - 2.3f) * 42) * (1 - seg(t, 2.3f, 3f))
                        head.to = k * .4f; rot = k * .14f; earA.to = -.4f + k * 1.1f; earB.to = -.4f - k * 1.1f
                    }
                }
                return t > 3.5f
            }
            "bound" -> {
                if (hops == 0) {
                    hops = 1 + (w.rnd() * 3).toInt(); hopped = 0
                    heading = if (x < 70) 1 else if (x > w.width - 70) -1 else if (w.rnd() < .5f) -1 else 1
                    from = x; length = 13 + w.rnd() * 20; dir = heading
                }
                if (t < .3f) { head.to = -.15f; earA.to = .1f; return false }
                if (!going) { going = true; t0 = t }
                val time = .2f + length * .006f
                if (hop(t - t0, from, from + heading * length, minOfRoom(4 + length * .22f, from, from + heading * length), time, crouch = .84f)) {
                    hopped++
                    if (hopped >= hops) return true
                    from = x; length = 11 + w.rnd() * 22; t0 = t
                    if (x < 60) heading = 1
                    if (x > w.width - 60) heading = -1
                }
                kick.to = air * bump(t - t0, .1f, .1f + time)
                earA.to = if (air > 0) -.95f else -.3f; earB.to = earA.to
                return false
            }
            "binky" -> {
                if (t == 0f) { from = x; heading = dir }
                if (t < .16f) { squat = .82f; earA.to = -1.1f; earB.to = -1.1f; return false }
                val u = (t - .16f) / .72f
                if (u < 1) {
                    h = max(9f, min(20f, room(x))) * 4 * u * (1 - u); squat = 1 + .22f * abs(1 - 2 * u)
                    // kick the hips round, throw the head the other way, flick back before landing
                    rot = heading * (sin(u * TAU) * .55f - bump(u, .15f, .85f) * .25f); rotTo = rot
                    dir = if (u > .26f && u < .66f) -heading else heading
                    kick.to = bump(u, .2f, .8f); head.to = sin(u * TAU * 1.5f) * .5f
                    earA.to = -.3f + sin(u * 19) * .9f; earB.to = -.5f - sin(u * 19) * .9f; flying = true; air = 1f
                    return false
                }
                h = 0f; dir = heading
                if (flying) { flying = false; squash(.82f) }
                val after = t - 1.2f
                if (after < 0) return false
                if (!going) { going = true; t0 = x }
                return hop(after, t0, t0 + heading * 6, 5f, .2f, crouch = .84f)
            }
            "wash" -> {
                if (there < 0) {
                    val shelter = if (w.hasTree) w.treeMid - 12 * w.treeScale else x
                    // a hop under way is finished first, or passing the shelter would leave it hanging in the air
                    if (leg >= 0 || abs(x - shelter) > 6) {
                        if (leg < 0) { leg = t; legFrom = x; legTo = x + (shelter - x).coerceIn(-30f, 30f) }
                        if (hop(t - leg, legFrom, legTo, minOfRoom(7f, legFrom, legTo), .3f, crouch = .84f)) leg = -1f
                        earA.to = -.9f; earB.to = -.9f
                        return false
                    }
                    there = t; dir = 1
                }
                val a = t - there
                stand.to = .62f
                val stroke = (a * 1.7f) % 1
                val on = a > .4f && a < 3.8f
                paw.to = if (on) .35f + .65f * sin(stroke * PIF) else 0f
                val left = a < 2.1f
                earA.to = if (on && left) lerp(-.1f, 1.35f, smooth(stroke)) else -.35f
                earB.to = if (on && !left) lerp(-.3f, 1.2f, smooth(stroke)) else -.6f
                head.to = if (on) .18f + sin(stroke * PIF) * .2f else 0f
                return a > 4.4f
            }
        }
        return true
    }

    override fun draw(p: Pen) {
        val c = p.canvas
        val at = y
        val time = w.time
        val fur = argb(0xFDF6FB); val far = argb(0xCDBCDC)
        // by day a darker edge keeps white fur off the pale hills
        val edge = argb(if (w.night) 0xCDBCDC else 0x9A6F85)
        val breath = 1 + sin(time * 2.6f) * .018f
        val st = stand.v; val dn = down.v; val fl = flight.v
        flight.to = air
        shadow(p, if (base.isNaN()) w.ground(x) + 1 else base, 9f)
        enter(p, at, 7f, 1.05f, limit = .84f, reach = lerp(25f, 31f, st))
        c.save()
        c.translate(-1 - kick.v * 5, -.9f - kick.v * 3); c.rotate(deg(kick.v * -.75f))
        p.oval(0f, 0f, 4.6f, 1.4f, far)
        c.restore()
        c.save()
        c.translate(-4f, -3f); c.rotate(deg(-st * .95f + dn * .08f)); c.translate(4f, 3f)
        p.dot(-8.6f, -6.6f + sin(time * 9) * fl, 2.4f, argb(0xFFFFFF))
        if (!w.night) { p.oval(-.4f, -6f, 7.2f, 5.3f * breath, edge, -.08f); p.oval(-4f, -4.8f, 5.3f, 5f, edge) }
        p.oval(-.4f, -6f, 6.6f, 4.7f * breath, fur, -.08f); p.oval(-4f, -4.8f, 4.7f, 4.4f, fur)
        p.arc(-4f, -4.8f, 4.2f, -2.1f, .9f, edge, .55f)
        val fx = lerp(lerp(4.5f, 8f, fl), 7.5f, st)
        val fy = lerp(lerp(-.4f, -2.5f, fl), -6.5f, st)
        if (paw.v < .1f) { p.line(3.4f, -5.5f, fx, fy, far, 2f); p.line(2f, -5.2f, fx - 1.5f, fy, fur, 2.2f) }
        c.restore()
        // the head pivots over the chest
        val hx = lerp(5.4f, 1.2f, st) + dn * 3.2f
        val hy = lerp(-10.8f, -16.2f, st) + dn * 5.4f + (breath - 1) * -18
        c.save()
        c.translate(hx, hy); c.rotate(deg(head.v + dn * .42f + lag.x * .25f))
        ear(p, -1.6f, earB.v, far, 0, edge)
        ear(p, .4f, earA.v, fur, argb(0xFF9DBF), edge)
        if (!w.night) p.dot(0f, 0f, 5f, edge)
        p.dot(0f, 0f, 4.5f, fur)
        val ch = sin(time * 26) * .45f * chew.v
        p.oval(2.9f, 1.4f + ch * .5f, 2.5f + ch * .3f, 2.1f, fur)
        p.dot(1.6f, 1.7f + ch, 1.1f, argb(0xFFD0E0))
        eye(p, 1.5f, -1f, 1.05f, dn * .3f, dn)
        p.dot(5.2f, .2f + ch + sin(time * 17) * .25f * chew.v, .85f, argb(0xFF6F9F))
        c.restore()
        if (paw.v > .1f) {
            // bent arms, round paws with an edge so the washing reads at phone size
            val py2 = hy + 3 - paw.v * 7
            val px2 = hx + 3.6f - paw.v * 2.5f
            p.quad(hx, hy + 6.5f, hx + 7f, hy + 5.5f, px2, py2, far, 2.2f); p.dot(px2, py2, 1.9f, edge); p.dot(px2, py2, 1.4f, far)
            p.quad(hx + 1, hy + 7f, hx + 9.5f, hy + 7f, px2 + 3f, py2 + 1.8f, fur, 2.3f); p.dot(px2 + 3f, py2 + 1.8f, 2.1f, edge); p.dot(px2 + 3f, py2 + 1.8f, 1.6f, fur)
        }
        if (dn > .5f) { p.line(11f, 0f, 12.5f, -3.5f, argb(0x4FAE7A), .8f); p.line(11f, 0f, 9.8f, -3f, argb(0x4FAE7A), .8f) }
        p.oval(-.5f - fl * 2, -.8f - fl * 1.5f, 3.6f, 1.3f, fur)
        c.restore()
        if (petal) {
            p.alpha = w.keepClear(px, py)
            p.oval(px, py, 2.4f, 1.5f, argb(if (w.night) 0xFFC0D9 else 0xE9769F), sin(time * 5) * .7f)
            p.alpha = 1f
        }
    }

    private fun ear(p: Pen, ex: Float, a: Float, colour: Int, inner: Int, edge: Int) {
        val c = p.canvas
        c.save()
        c.translate(ex, -3f); c.rotate(deg(a + lag2.x * .9f))
        if (!w.night) p.oval(0f, -4.6f, 2.2f, 5.6f, edge)
        p.oval(0f, -4.6f, 1.75f, 5.1f, colour)
        if (inner != 0) p.oval(.15f, -4.4f, .8f, 3.5f, inner)
        c.restore()
    }
}

/** A firefly by night, a dragonfly's dot by day; the frog's tongue can take one. */
internal class Fly(val index: Int) {
    var x = 0f; var y = 0f
    var hold = 0f; var hx = 0f; var hy = 0f
    var gone = 0f
}

/** Summer's frog: sits dead still, follows a firefly, catches it and glows, croaks, takes a long leap; loves rain. */
internal class Frog(w: World) : Creature(w) {
    private val ext = Pose(0f, 22f); private val throat = Pose(0f, 22f); private val lx = Pose(0f, 30f); private val ly = Pose(0f, 30f)
    private val lean = Pose(0f); private val mouth = Pose(0f, 30f)

    override val rest = arrayOf("still", "watch", "still", "croak")
    override val moves = arrayOf("catch", "catch", "hop", "croak", "leap", "watch")
    override val wet = arrayOf("splash", "croak")
    override val trick = "leap"
    override val tall get() = 16f
    override val home get() = .34f

    val flies = Array(5) { Fly(it) }
    /** Seconds of belly glow left, 1 = five seconds. */
    var glow = 0f; private set

    private var length = 0f; private var prey = 0; private var tx = 0f; private var ty = 0f
    private var tongue = 0f; private var gx = 0f; private var gy = 0f; private var ate = false
    private var heading = 1; private var from = 0f; private var jumpAt = 0f; private var inside = -1f; private var jumps = 0; private var splashed = -1

    override fun reset() { tongue = 0f; ate = false; inside = -1f; jumps = 0; splashed = -1; jumpAt = 0f }

    /** Where the rain has left a puddle. */
    val puddle get() = w.width * .26f

    override fun laidOut() { super.laidOut(); for (f in flies) place(f) }

    private fun place(f: Fly) {
        val i = f.index
        val t = w.time * .42f + i * 2.3f
        val home = when (i) { 0 -> w.treeMid - 45; 1 -> w.treeMid - 30; 2 -> w.treeMid + 30; 3 -> w.treeMid + 45; else -> w.width * .25f }
        f.x = home + sin(t * 1.7f + i) * 13 + sin(t * 3.1f) * 4
        f.y = (if (i < 2) 73f else 79f) + i % 3 * 2 + cos(t * 2.1f + i * 2) * 5 + sin(t * 4.3f + i) * 2
    }

    private fun nearest(): Int = (w.rnd() * flies.size).toInt().coerceAtMost(flies.size - 1)

    override fun perform(name: String): Boolean {
        if (name != "catch") for (f in flies) f.hold = max(0f, f.hold - dt * 2)
        for (f in flies) {
            if (f.gone > 0) { f.gone = max(0f, f.gone - dt); f.hold = 0f }
            place(f)
            if (f.hold > 0) { f.x = lerp(f.x, f.hx, f.hold); f.y = lerp(f.y, f.hy, f.hold) }
        }
        glow = max(0f, glow - dt / 5)
        when (name) {
            "still" -> {
                if (t == 0f) length = 2.2f + w.rnd() * 2.5f
                throat.to = .12f + max(0f, sin(t * 13)) * .18f
                return t > length
            }
            "watch" -> {
                if (t == 0f) prey = nearest()
                val f = flies[prey]
                val dx = f.x - x
                if (t > .5f && abs(dx) > 8) dir = if (dx < 0) -1 else 1
                lx.to = (dx * dir / 20).coerceIn(-1f, 1f); ly.to = ((f.y - y + 10) / 14).coerceIn(-1f, 1f)
                throat.to = .1f + max(0f, sin(t * 12)) * .15f
                return t > 2.6f
            }
            "catch" -> {
                val at = y
                if (t == 0f) {
                    prey = nearest()
                    dir = if (x < 70) 1 else if (x > w.width - 70) -1 else if (flies[prey].x < x) -1 else 1
                    tx = x + dir * (23 + w.rnd() * 6); ty = at - (14 + w.rnd() * 4)
                }
                val f = flies[prey]
                if (t < 1.5f) {
                    f.hold = smooth(seg(t, 0f, 1.4f))
                    f.hx = tx + sin(w.time * 11) * 1.2f * (1 - seg(t, 1.1f, 1.5f)); f.hy = ty + cos(w.time * 9) * 1.2f
                }
                lx.to = ((f.x - x) * dir / 18).coerceIn(-1f, 1f); ly.to = ((f.y - at + 10) / 12).coerceIn(-1f, 1f)
                if (t > 1.35f && t < 1.5f) { lean.to = -.2f; squat = .86f }
                // the tongue: 0.08 s out, a beat, 0.14 s back
                val out = seg(t, 1.5f, 1.58f); val back = seg(t, 1.66f, 1.8f)
                tongue = if (t > 1.5f && t < 1.8f) out * (1 - back * back) else 0f
                if (t > 1.5f && t < 1.85f) { lean.to = .22f; mouth.to = 1f }
                if (tongue > 0) {
                    gx = x + dir * 8 + (tx - x - dir * 8) * tongue; gy = at - 7 + (ty - at + 7) * tongue
                    if (t > 1.62f) { f.hx = gx; f.hy = gy; f.x = gx; f.y = gy; f.hold = 1f }
                }
                if (t > 1.8f && !ate) { ate = true; f.gone = 7f; f.hold = 0f; glow = 1f; squash(.82f) }
                throat.to = if (t > 2 && t < 2.5f) .45f else 0f
                return t > 3
            }
            "croak" -> {
                if (t == 0f) length = (2 + (w.rnd() * 2).toInt()).toFloat()
                val u = (t - .3f) / .85f
                if (u > 0 && u < length) {
                    val k = u % 1
                    val b = if (k < .55f) smooth(k / .55f) else 1 - smooth((k - .55f) / .3f)
                    throat.to = b; squat = 1 - b * .07f + (if (k < .1f) -.08f else 0f); mouth.to = b * .4f
                }
                return t > .3f + length * .85f + .5f
            }
            "hop" -> {
                if (t == 0f) { heading = if (x < 80) 1 else if (x > w.width - 80) -1 else if (w.rnd() < .5f) -1 else 1; length = 14 + w.rnd() * 12; from = x }
                dir = heading
                if (t < .45f) { lx.to = 1f; return false }
                val u = t - .45f
                val done = hop(u, from, from + heading * length, minOfRoom(9f, from, from + heading * length), .34f, .3f)
                ext.to = if (u > .1f && u < .36f) .85f else 0f
                return done
            }
            "leap" -> {
                if (t == 0f) { heading = if (x < 110) 1 else if (x > w.width - 110) -1 else if (w.rnd() < .5f) -1 else 1; from = x }
                dir = heading
                if (t < .4f) { squat = lerp(1f, .66f, seg(t, .05f, .34f)); lx.to = 1f; ly.to = -.6f; lean.to = .1f; return false }
                val done = hop(t - .3f, from, from + heading * 62f, min(room(from), room(from + heading * 62f)) + 4, .7f, .55f, .66f)
                val u = (t - .4f) / .7f
                ext.to = if (u < .72f) smooth(u * 5) else 1 - smooth((u - .72f) / .26f)
                if (u >= 1 && splashed < 0) {
                    splashed = 1
                    if (w.wet > .2f) { w.splash(x, w.ground(x), 9, argb(0xBFE9FF)); w.ring(x, w.ground(x) + 1, 13f, argb(0xBFE9FF)) }
                }
                return done && t > 2
            }
            "splash" -> {
                if (t == 0f) { heading = if (x < puddle) 1 else -1; from = x }
                if (inside < 0) {
                    dir = heading
                    val to = from + (puddle - from).coerceIn(-34f, 34f)
                    if (abs(puddle - from) < 3 || hop(t - jumpAt, from, to, minOfRoom(8f, from, to), .34f)) {
                        from = x; jumpAt = t
                        if (abs(puddle - x) < 3) { inside = t; jumps = 0 }
                    }
                    ext.to = air * .8f
                    return false
                }
                val a = t - inside
                val u = a - jumps * .8f
                if (hop(u, puddle, puddle, minOfRoom(8f, puddle, puddle), .3f, 0f)) jumps++
                if (u > .4f && splashed != jumps) {
                    splashed = jumps
                    w.splash(x, w.ground(x), 12, argb(0xCDEFFF), 1.1f); w.ring(x, w.ground(x) + 1, 15f, argb(0xCDEFFF))
                }
                ext.to = air * .5f; throat.to = if (a > 2.6f) max(0f, sin((a - 2.6f) * 5)) else 0f
                return a > 3.9f
            }
        }
        return true
    }

    override fun draw(p: Pen) {
        val c = p.canvas
        val at = y
        val green = argb(0x8EE268); val dark = argb(0x4FAE41); val ink = argb(INK)
        val breath = 1 + sin(w.time * 2.2f) * .012f
        shadow(p, w.ground(x) + 1, 9.5f)
        if (glow > 0) {
            val g = min(1f, glow * 1.6f) * (.85f + .15f * sin(w.time * 5))
            // the halo stops at the words, or a leap carries it over them
            val halo = if (w.wordsBottom <= 0f) 17f else (at - 6 - w.wordsBottom).coerceIn(0f, 17f)
            for (i in 0 until 3) p.dot(x, at - 6, min(17f - i * 4.5f, halo), ((28 * g).toInt() shl 24) or 0xF0FF8C)
        }
        enter(p, at, 6f, 1.05f, limit = .7f, reach = 15f)
        if (lean.v != 0f) c.rotate(deg(lean.v))
        val e = ext.v
        fun legX(e: Float, dx: Float) = lerp(-8.4f, -11f, e) + dx
        for (pass in 0..1) {
            val dx = if (pass == 0) 2.6f else 0f
            val colour = if (pass == 0) dark else green
            if (pass == 1) {
                if (!w.night) p.oval(0f, -5.6f, 7.9f, 5.3f * breath, ink, -.28f)
                p.oval(0f, -5.6f, 7.2f, 4.6f * breath, green, -.28f)
                p.oval(1.6f, -3.6f, 5.2f, 2.7f, argb(0xE6FAC4), -.18f)
                if (glow > 0) { p.alpha = min(1f, glow * 1.6f); p.oval(1.6f, -3.7f, 4.6f, 2.4f, argb(0xFDFF9A), -.18f); p.alpha = 1f }
            }
            val kx = legX(e, dx); val ky = lerp(-6.2f, -2.5f, e)
            val fx = lerp(-4.6f, -19f, e) + dx; val fy = lerp(-.9f, .6f, e)
            p.line(-3 + dx, -4.6f, kx, ky, colour, lerp(4.4f, 3.2f, e))
            p.line(kx, ky, fx, fy, colour, 2.1f)
            p.line(fx, fy, fx + lerp(5.6f, -4f, e), fy + lerp(.2f, 1f, e), colour, 1.4f)
        }
        p.arc(-4.4f, -4.5f, 3.6f, 3.4f, 6f, dark, .6f)
        p.line(3.4f, -4.8f, lerp(4.8f, 10f, e), lerp(-.6f, -2f, e), green, 1.8f)
        p.line(lerp(4.8f, 10f, e), lerp(-.6f, -2f, e), lerp(7.2f, 12f, e), lerp(-.4f, -1.4f, e), green, 1.3f)
        p.oval(4f, -7.8f, 5.4f, 3.9f, green, -.1f)
        val th = throat.v
        if (th > .02f) {
            val bx = 7.2f + th * 2.2f; val by = -4.6f + th * .9f
            p.oval(bx, by, 1.45f + th * 4.6f, 1.25f + th * 4.2f, argb(0xB9DC8A))
            p.oval(bx, by, 1f + th * 4.6f, .8f + th * 4.2f, argb(0xF2FFD6))
        }
        if (mouth.v > .5f) p.oval(8.2f, -6.8f, 1.8f, 1.3f, argb(0x7A2540)) else p.line(4.6f, -6.2f, 9.2f, -7f, ink, .75f)
        for (i in 0..1) {
            val ex = if (i == 0) 2.6f else 6.9f
            val ey = if (i == 0) -11f else -10.4f
            if (!w.night) p.dot(ex, ey, 3.1f, ink)
            p.dot(ex, ey, 2.55f, green); p.dot(ex + .3f, ey - .2f, 1.75f, argb(0xFFFBE8))
            if (blink) { p.dot(ex + .3f, ey - .2f, 1.8f, green); p.line(ex - 1.2f, ey, ex + 1.8f, ey - .1f, ink, .6f) }
            else p.dot(ex + .6f + lx.v * .65f, ey - .2f + ly.v * .65f, 1f, argb(0x15202B))
        }
        c.restore()
        if (tongue > 0) {
            p.line(x + dir * 8, at - 7, gx, gy, argb(0xFF7F9D), 1.25f)
            p.dot(gx, gy, 1.5f, argb(0xFF7F9D))
        }
    }

    /** The flies are drawn after the frog, over the hills. */
    fun drawFlies(p: Pen) {
        for (f in flies) {
            if (f.gone > 0) continue
            val clear = w.keepClear(f.x, f.y)
            val shine = (.45f + .55f * max(0f, sin(w.time * 1.8f + f.index * 1.7f))) * (1 - w.rain * .5f)
            if (w.night) {
                p.alpha = shine * .28f * clear; p.dot(f.x, f.y, 5f, argb(0xD8FF7A))
                p.alpha = min(1f, shine + .25f) * clear; p.dot(f.x, f.y, 1.5f, argb(0xEFFFA8))
            } else {
                p.alpha = .8f * clear
                p.oval(f.x - 1.4f, f.y - .8f, 1.8f, .7f, argb(0xFFFFFF), -.5f); p.oval(f.x + 1.4f, f.y - .8f, 1.8f, .7f, argb(0xFFFFFF), .5f)
                p.dot(f.x, f.y, 1.1f, argb(0x2B4A55))
            }
            p.alpha = 1f
        }
    }
}
