package my.spectrum.notify

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * What the six creatures share: where they are, the squash spring, blinking, the hop, and the choice of the next
 * thing to do. A creature never does the same thing twice in a row and spends every other turn at rest.
 */
internal abstract class Creature(val w: World) {
    var x = 0f
    var h = 0f
    /** The height it stands on; NaN is the ground. */
    var base = Float.NaN
    var dir = 1
    var face = 1f
    var rot = 0f
    var rotTo = 0f
    var sq = 1f
    private var sqV = 0f
    var squat = 1f
    var air = 0f
    var blink = false
    private var blinkIn = 2f
    var t = 0f
    var dt = DT
    var act = ""
        private set
    private var previous = ""
    private var turns = 0
    private var queued: String? = null
    private var inAir = false
    private var rise = 0f
    private var lastY = 0f
    val lag = Spring()
    val lag2 = Spring()
    private var placed = false

    /** A pose value that eases towards [to], which falls back to [rest] unless the action sets it again. */
    inner class Pose(private val rest: Float, private val rate: Float = 12f) {
        var v = rest
        var to = rest
        init { poses.add(this) }
        fun relax() { to = rest }
        fun ease(dt: Float) { v = approach(v, to, rate, dt) }
    }
    private val poses = ArrayList<Pose>()

    abstract val rest: Array<String>
    abstract val moves: Array<String>
    open val wet: Array<String>? get() = null
    abstract val trick: String
    /** Head to feet, with a little air over it. */
    open val tall get() = 22f
    /** Where it begins, as a part of the header's width. */
    open val home get() = .3f

    /** One step of [name] at time [t]; true when it is over. */
    abstract fun perform(name: String): Boolean
    abstract fun draw(p: Pen)
    /** Forget what the last action kept. */
    open fun reset() {}
    /** False where this header has no room for [name]. */
    open fun can(name: String) = true

    /** False where the words reach so low that even the strip under them is too small for it; decided once per layout. */
    var fits = true
        private set

    /** Where its feet are; under the date and the icons it is never high enough to cover them. */
    open val y: Float get() {
        val at = (if (base.isNaN()) w.ground(x) + 1 else base) - h
        if (w.wordsBottom <= 0f || (x > w.gapLeft + 10 && x < w.gapRight - 10)) return at
        return max(at, w.wordsBottom + tall * .8f)
    }

    /** How high it may jump from here. */
    fun room(at: Float) = if (w.wordsBottom <= 0f || (at > w.gapLeft + 12 && at < w.gapRight - 12)) 24f
        else (w.ground(at) - tall - w.wordsBottom).coerceIn(3f, 16f)

    open fun laidOut() {
        if (!placed) { placed = true; x = w.width * home; lastY = w.ground(x) }
        x = x.coerceIn(14f, w.width - 14)
        fits = w.ground(w.width * home) + 1 - tall * .8f >= w.wordsBottom
        if (act.isEmpty()) start(rest[0])
        else if (!can(act)) { base = Float.NaN; h = 0f; start(rest[0]) }
    }

    fun start(name: String) {
        previous = act; act = name; t = 0f; turns++
        inAir = false
        reset()
    }

    /** A tap: the best trick, at once from a rest, else after what it is doing. */
    fun tap() {
        if (act == trick || !can(trick)) return
        if (h < .5f && base.isNaN() && act in rest) start(trick) else queued = trick
    }

    private fun choose(): String {
        queued?.let { queued = null; if (can(it)) return it }
        if (w.resting) return rest[0]
        val wetList = wet
        val list = if (wetList != null && w.rain > .35f && w.rnd() < .6f) wetList else if (turns % 2 == 0) rest else moves
        var q = list[(w.rnd() * list.size).toInt().coerceAtMost(list.size - 1)]
        var tries = 0
        while ((q == previous || q == act || !can(q)) && tries++ < 12) q = list[(w.rnd() * list.size).toInt().coerceAtMost(list.size - 1)]
        if (q == act || !can(q)) q = rest.firstOrNull { it != act && can(it) } ?: rest[0]
        return q
    }

    fun step(step: Float) {
        dt = step
        for (i in poses.indices) poses[i].relax()
        rotTo = 0f; air = 0f; squat = 1f
        if (perform(act)) start(choose()) else t += step
        for (i in poses.indices) poses[i].ease(step)
        rot = approach(rot, rotTo, 18f, step)
        face = approach(face, dir.toFloat(), 20f, step)
        sqV += ((squat - sq) * 460 - sqV * 17) * step
        sq += sqV * step
        blinkIn -= step
        if (blinkIn < 0) { blink = true; if (blinkIn < -.12f) { blink = false; blinkIn = 3 + w.rnd() * 3 } }
        val at = y
        val vy = (at - lastY) / step
        lastY = at
        lag.step((vy * .008f).coerceIn(-.8f, .8f), 150f, 9f, step)
        lag2.step((vy * .008f).coerceIn(-.8f, .8f), 90f, 7f, step)
    }

    /** Holds the squash still (a freeze). */
    fun freeze() { sqV = 0f }
    fun squash(to: Float) { sq = to; sqV = 0f }

    /** Anticipate 0.1 s, fly a parabola, land with a squash and one small settle. True when it has settled. */
    fun hop(u0: Float, from: Float, to: Float, height: Float, time: Float, tilt: Float = .22f, crouch: Float = .76f): Boolean {
        val wait = .1f
        if (to != from) dir = if (to > from) 1 else -1
        if (u0 < wait) { squat = crouch; x = from; h = 0f; return false }
        val u = (u0 - wait) / time
        if (u < 1) {
            // the height is the one asked at take-off: the room changes where a jump crosses the gap's edge
            if (!inAir) { inAir = true; rise = height }
            x = lerp(from, to, u); h = rise * 4 * u * (1 - u); squat = 1 + .2f * abs(1 - 2 * u)
            rotTo = (u * 2 - 1) * tilt * dir; air = 1f
            return false
        }
        x = to; h = 0f
        if (inAir) { inAir = false; squash(crouch) }
        return u0 > wait + time + .22f
    }

    /**
     * Under the date and the icons a pose [reach] units tall is drawn smaller, so ears and tail stay out of the words;
     * it grows back smoothly on the way into the gap.
     */
    private fun squeeze(feet: Float, reach: Float): Float {
        if (w.wordsBottom <= 0f || reach <= 0f) return 1f
        val under = ((feet - w.wordsBottom - 1) / reach).coerceIn(.62f, 1f)
        return lerp(under, 1f, inGap)
    }

    /** 0 under the words, 1 well inside the gap. */
    private val inGap get() = c01((min(x - w.gapLeft, w.gapRight - x) - 4) / 10)

    /** Moves the canvas to the creature: feet at the origin, facing right, squashed, turned about [middle]. */
    fun enter(p: Pen, at: Float, middle: Float, size: Float = 1f, narrowest: Float = .62f, limit: Float = .74f, reach: Float = 0f) {
        val c = p.canvas
        c.save()
        c.translate(x, at)
        if (rot != 0f) { c.translate(0f, -middle); c.rotate(deg(rot)); c.translate(0f, middle) }
        // a turn goes through a narrower shape, never a thin one
        val f = if (abs(face) < narrowest) (if (face < 0) -narrowest else narrowest) else face
        // under the words a hop's stretch is held back, so the size does not pulse
        val s = sq.coerceIn(limit, if (reach > 0f && w.wordsBottom > 0f) lerp(1f, 1.3f, inGap) else 1.3f)
        val k = size * squeeze(at, reach)
        c.scale(f / sqrt(s) * k, s * k)
    }

    fun shadow(p: Pen, at: Float, wide: Float) {
        p.alpha = .38f * c01(1 - h / 40)
        p.oval(x, at + .6f, wide * (1 - c01(h / 45)), 1.7f, argb(0x05040C))
        p.alpha = 1f
    }

    fun eye(p: Pen, ex: Float, ey: Float, r: Float, lx: Float = 0f, ly: Float = 0f) {
        if (blink) { p.line(ex - r, ey, ex + r, ey, argb(0x15202B), .55f); return }
        p.dot(ex + lx * .35f, ey + ly * .35f, r, argb(0x15202B))
        p.dot(ex + lx * .35f + r * .35f, ey + ly * .35f - r * .35f, r * .36f, argb(0xFFFFFF))
    }

    /** [want], or less: the smaller room of where a jump starts and where it ends. */
    fun minOfRoom(want: Float, from: Float, to: Float) = min(want, min(room(from), room(to)))
}
