package my.spectrum.notify

import android.content.Context
import kotlin.math.cos
import kotlin.math.sqrt

/**
 * Where you are on a started trip, from the phone's location: walking to the stop, waiting there, on the bus (and how
 * many stops are left), off it, arrived. [TripService] reads the location while the trip runs (also with the screen
 * off) and stops reading it when the trip ends; nothing leaves the phone. Without a fresh fix [TripTracker] follows
 * the timetable clock as before.
 */
object TripGps {
    /** A location: where, how sure (metres), when (epoch ms). */
    class Fix(val lat: Double, val lng: Double, val acc: Float, val at: Long)

    /** Where you are on the trip: the step, whether you are on its bus, and how far along the ride (stops passed). */
    class Progress(val leg: Int, val boarded: Boolean, val pos: Int)

    /** A fix older than this, or vaguer than [VAGUE_M], is not used. */
    const val FRESH_MS = 120_000L
    const val VAGUE_M = 150f
    /** Within this of a walk's end or the stop to get off at, you are there. */
    const val THERE_M = 45
    /** Within this of the bus's line you are on it (once you have left the stop). */
    const val ON_LINE_M = 70
    /** This far from the stop you got on, along the line: you are on the bus, not waiting. */
    const val LEFT_STOP_M = 180

    private fun sp(ctx: Context) = ctx.applicationContext.getSharedPreferences("shuttle", Context.MODE_PRIVATE)

    /** Told about each new fix while a trip screen is open. */
    @Volatile var listener: ((Fix) -> Unit)? = null

    fun save(ctx: Context, f: Fix) {
        sp(ctx).edit().putString("tripFix", "${f.lat},${f.lng},${f.acc},${f.at}").apply()
        listener?.invoke(f)
    }

    /** The last fix, if fresh and sure enough to use. */
    fun fix(ctx: Context, nowMs: Long = System.currentTimeMillis()): Fix? {
        val p = sp(ctx).getString("tripFix", null)?.split(',') ?: return null
        val f = try { Fix(p[0].toDouble(), p[1].toDouble(), p[2].toFloat(), p[3].toLong()) } catch (_: Exception) { return null }
        return f.takeIf { nowMs - it.at in -60_000L..FRESH_MS && it.acc <= VAGUE_M }
    }

    fun progress(ctx: Context): Progress {
        val p = sp(ctx).getString("tripGps", null)?.split(',')
        return try { Progress(p!![0].toInt(), p[1] == "1", p[2].toInt()) } catch (_: Exception) { Progress(0, false, 0) }
    }

    private fun keep(ctx: Context, p: Progress) {
        sp(ctx).edit().putString("tripGps", "${p.leg},${if (p.boarded) 1 else 0},${p.pos}").apply()
    }

    /** A new trip, or the trip ended: forget where you were. */
    fun reset(ctx: Context) { sp(ctx).edit().remove("tripFix").remove("tripGps").apply() }

    /** Moves the trip on from [f] and keeps it; the result is what [TripTracker.status] shows. */
    fun update(ctx: Context, d: ShuttleModel.Data, t: TripTracker.Trip, f: Fix): Progress {
        val old = progress(ctx)
        val p = advance(d, t.journey, old, f)
        if (p.leg != old.leg || p.boarded != old.boarded || p.pos != old.pos) keep(ctx, p)
        return p
    }

    // ------------------------------------------------------------ the rules (no Android in here, so tests can call them)

    /** The stop indices of a ride, in riding order (a loop's ride can pass the end and go on from the start). */
    fun rideStops(r: ShuttleModel.Ride): List<Int> {
        val n = r.route.stops.size
        return if (r.toIdx > r.fromIdx) (r.fromIdx..r.toIdx).toList() else (r.fromIdx until n).toList() + (1..r.toIdx).toList()
    }

    /** [bLng] − [aLng] the short way round, -180..180 (a phone abroad is west of KL, not 23,000 km east). */
    fun dLng(aLng: Double, bLng: Double): Double = ((bLng - aLng) % 360 + 540) % 360 - 180

    /** Metres between two points: flat for the few km of a trip; great-circle once that is too rough (far away). */
    fun meters(aLat: Double, aLng: Double, bLat: Double, bLng: Double): Double {
        val k = cos(Math.toRadians((aLat + bLat) / 2))
        val dy = (aLat - bLat) * 110_574.0; val dx = dLng(aLng, bLng) * 111_320.0 * k
        val flat = sqrt(dx * dx + dy * dy)
        if (flat < 50_000) return flat
        val p1 = Math.toRadians(aLat); val p2 = Math.toRadians(bLat)
        val h = Math.pow(kotlin.math.sin((p2 - p1) / 2), 2.0) +
            cos(p1) * cos(p2) * Math.pow(kotlin.math.sin(Math.toRadians(dLng(aLng, bLng)) / 2), 2.0)
        return 2 * 6_371_000.0 * kotlin.math.asin(sqrt(h.coerceIn(0.0, 1.0)))
    }

    /**
     * How far [lat],[lng] is from the ride's line (metres), and how many stops along the ride the nearest point is
     * (0 = the stop you get on at; rounded to the nearer stop).
     */
    fun onRide(d: ShuttleModel.Data, r: ShuttleModel.Ride, lat: Double, lng: Double): Pair<Double, Int> {
        val seq = rideStops(r)
        var best = Double.MAX_VALUE; var at = 0
        for (k in 0 until seq.size - 1) {
            val i = seq[k]
            val a = d.places[r.route.stops[i]]; val b = d.places[r.route.stops[seq[k + 1]]]
            // the road between the two stops where it is known, else the straight line (a loop's last stop is its first)
            val seg = if (i == r.route.stops.size - 1) 0 else i
            val road = r.route.shape.getOrNull(seg).orEmpty().takeIf { it.size >= 2 && seq[k + 1] == seg + 1 }
                ?: listOfNotNull(a?.lat?.let { la -> a.lng?.let { Pair(la, it) } }, b?.lat?.let { la -> b.lng?.let { Pair(la, it) } })
            if (road.size < 2) continue
            // the length along this segment, to tell "nearer the start" from "nearer the end"
            var along = 0.0
            val lens = road.zipWithNext { p, q -> meters(p.first, p.second, q.first, q.second) }
            val total = lens.sum()
            for (s in 0 until road.size - 1) {
                val (m, frac) = toSegment(lat, lng, road[s], road[s + 1])
                if (m < best) {
                    best = m
                    val pos = along + frac * lens[s]
                    at = if (total > 0 && pos / total > 0.5) k + 1 else k
                }
                along += lens[s]
            }
        }
        return Pair(best, at)
    }

    /** Distance from a point to a segment, and where along it (0..1) the nearest point is. */
    private fun toSegment(lat: Double, lng: Double, p: Pair<Double, Double>, q: Pair<Double, Double>): Pair<Double, Double> {
        val k = cos(Math.toRadians(lat)) * 111_320.0
        val ax = (p.second - lng) * k; val ay = (p.first - lat) * 110_574.0
        val bx = (q.second - lng) * k; val by = (q.first - lat) * 110_574.0
        val dx = bx - ax; val dy = by - ay
        val len2 = dx * dx + dy * dy
        val f = if (len2 == 0.0) 0.0 else (-(ax * dx + ay * dy) / len2).coerceIn(0.0, 1.0)
        val x = ax + f * dx; val y = ay + f * dy
        return Pair(sqrt(x * x + y * y), f)
    }

    private fun near(p: ShuttleModel.Place?, f: Fix, m: Int): Boolean =
        p?.lat != null && p.lng != null && meters(p.lat, p.lng, f.lat, f.lng) <= m + minOf(f.acc, 40f)

    /**
     * The next [Progress] from [p] and a fix: you reached the end of a walk, got on a bus (seen moving along its line,
     * also a later bus than expected, e.g. you went straight to it), passed stops, reached the stop to get off.
     * It only moves forward; [Progress.leg] == legs.size means arrived.
     */
    fun advance(d: ShuttleModel.Data, j: ShuttleModel.Journey, p: Progress, f: Fix): Progress {
        val legs = j.legs
        if (p.leg >= legs.size) return p
        val tol = maxOf(ON_LINE_M.toDouble(), f.acc.toDouble())
        // on a bus of this or a later step, away from where you got on: you are riding it
        for (k in p.leg until legs.size) {
            val b = legs[k] as? ShuttleModel.Leg.Bus ?: continue
            if (k == p.leg && p.boarded) break
            val r = b.ride
            val (m, pos) = onRide(d, r, f.lat, f.lng)
            val board = d.places[r.route.stops[r.fromIdx]]
            val away = board?.lat != null && board.lng != null && meters(board.lat, board.lng, f.lat, f.lng) > LEFT_STOP_M
            if (m <= tol && pos >= 1 && away && pos < rideStops(r).size - 1) return Progress(k, true, pos)
        }
        return when (val cur = legs[p.leg]) {
            is ShuttleModel.Leg.Walk -> if (near(cur.to, f, THERE_M)) Progress(p.leg + 1, false, 0) else p
            is ShuttleModel.Leg.Bus -> {
                if (!p.boarded) return p
                val r = cur.ride
                if (near(d.places[r.route.stops[r.toIdx]], f, THERE_M)) return Progress(p.leg + 1, false, 0)
                val (m, pos) = onRide(d, r, f.lat, f.lng)
                if (m <= tol * 2 && pos > p.pos) Progress(p.leg, true, pos) else p
            }
        }
    }

    /** "north-east" from a to b, for "walk north-east". */
    fun direction(aLat: Double, aLng: Double, bLat: Double, bLng: Double): String {
        val dy = bLat - aLat; val dx = dLng(aLng, bLng) * cos(Math.toRadians(aLat))
        val deg = (Math.toDegrees(kotlin.math.atan2(dx, dy)) + 360) % 360
        return listOf("north", "north-east", "east", "south-east", "south", "south-west", "west", "north-west")[((deg + 22.5) / 45).toInt() % 8]
    }
}
