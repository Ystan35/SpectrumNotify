package my.spectrum.notify

import android.content.Context
import org.json.JSONObject
import java.util.PriorityQueue
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sqrt

/**
 * Walking ways around UM, offline: the footpaths, steps and streets from OpenStreetMap (assets/walk.json, made by
 * tools/osm_paths.py), the shortest walk between two points on them, and turn-by-turn steps for it ("Turn left onto
 * Jalan Universiti", "Take the stairs"). Outside the area it covers there is no route: Google Maps takes over.
 */
object WalkRouter {
    /** The network: junctions, and the paths between them (each with its points, kind and street name). */
    class Graph(
        val lat: DoubleArray, val lng: DoubleArray,
        val eFrom: IntArray, val eTo: IntArray, val eKind: IntArray, val eName: IntArray,
        /** Each path's points, junction to junction, as lat, lng, lat, lng… */
        val ePts: Array<DoubleArray>,
        val eLen: DoubleArray,
        val names: List<String>,
        /** Paths at each junction. */
        val adj: Array<IntArray>,
        val south: Double, val west: Double, val north: Double, val east: Double,
    ) {
        /** Path segments by 0.001° cell, for finding the nearest path quickly: cell → (edge shl 12 or segment). */
        val grid = HashMap<Long, MutableList<Long>>()

        init {
            for (e in ePts.indices) {
                val p = ePts[e]
                for (s in 0 until p.size / 2 - 1) {
                    val a0 = cell(p[2 * s]); val a1 = cell(p[2 * s + 2]); val b0 = cell(p[2 * s + 1]); val b1 = cell(p[2 * s + 3])
                    for (x in minOf(a0, a1)..maxOf(a0, a1)) for (y in minOf(b0, b1)..maxOf(b0, b1))
                        grid.getOrPut(key(x, y)) { ArrayList(4) }.add((e.toLong() shl 12) or s.toLong())
                }
            }
        }

        fun covers(la: Double, lo: Double) = la in south - 0.002..north + 0.002 && lo in west - 0.002..east + 0.002
    }

    private fun cell(v: Double) = Math.floor(v * 1000).toInt()
    private fun key(x: Int, y: Int) = (x.toLong() shl 32) or (y.toLong() and 0xffffffffL)

    @Volatile private var graph: Graph? = null

    /** The network, read once (about a quarter of a second: call off the main thread the first time). */
    fun graph(ctx: Context): Graph? = graph ?: synchronized(this) {
        graph ?: try {
            parse(ctx.assets.open("walk.json").bufferedReader().use { it.readText() }).also { g ->
                graph = g
                // the planner's walks from now on go along the footpaths
                ShuttleModel.clearPaths()
                ShuttleModel.paths = { a, b ->
                    if (a.lat == null || a.lng == null || b.lat == null || b.lng == null || !g.covers(a.lat, a.lng) || !g.covers(b.lat, b.lng)) null
                    else route(g, a.lat, a.lng, b.lat, b.lng)?.meters?.let { Math.round(it).toInt() }
                }
            }
        } catch (_: Exception) { null }
    }

    /** The network if it has been read already (never reads it). */
    fun loaded(): Graph? = graph

    fun parse(text: String): Graph {
        val o = JSONObject(text)
        val n = o.getJSONArray("nodes")
        val count = n.length() / 2
        val lat = DoubleArray(count) { n.getInt(2 * it) / 1e6 }
        val lng = DoubleArray(count) { n.getInt(2 * it + 1) / 1e6 }
        val nm = o.getJSONArray("names")
        val names = List(nm.length()) { nm.getString(it) }
        val es = o.getJSONArray("edges")
        val m = es.length()
        val eFrom = IntArray(m); val eTo = IntArray(m); val eKind = IntArray(m); val eName = IntArray(m)
        val ePts = arrayOfNulls<DoubleArray>(m); val eLen = DoubleArray(m)
        val deg = IntArray(count)
        for (i in 0 until m) {
            val e = es.getJSONArray(i)
            val a = e.getInt(0); val b = e.getInt(1)
            eFrom[i] = a; eTo[i] = b; eKind[i] = e.getInt(2); eName[i] = e.getInt(3)
            val g = e.getJSONArray(4)
            val pts = DoubleArray(4 + g.length())
            pts[0] = lat[a]; pts[1] = lng[a]
            for (k in 0 until g.length() / 2) { pts[2 + 2 * k] = lat[a] + g.getInt(2 * k) / 1e6; pts[3 + 2 * k] = lng[a] + g.getInt(2 * k + 1) / 1e6 }
            pts[pts.size - 2] = lat[b]; pts[pts.size - 1] = lng[b]
            ePts[i] = pts
            var len = 0.0
            for (s in 0 until pts.size / 2 - 1) len += meters(pts[2 * s], pts[2 * s + 1], pts[2 * s + 2], pts[2 * s + 3])
            eLen[i] = len
            deg[a]++; deg[b]++
        }
        val adj = Array(count) { IntArray(deg[it]) }
        val fill = IntArray(count)
        for (i in 0 until m) { adj[eFrom[i]][fill[eFrom[i]]++] = i; adj[eTo[i]][fill[eTo[i]]++] = i }
        val bb = o.getJSONArray("bbox")
        @Suppress("UNCHECKED_CAST")
        return Graph(lat, lng, eFrom, eTo, eKind, eName, ePts as Array<DoubleArray>, eLen, names, adj,
            bb.getDouble(0), bb.getDouble(1), bb.getDouble(2), bb.getDouble(3))
    }

    fun meters(aLat: Double, aLng: Double, bLat: Double, bLng: Double): Double {
        val k = cos(Math.toRadians((aLat + bLat) / 2))
        val dy = (aLat - bLat) * 110_574.0; val dx = (aLng - bLng) * 111_320.0 * k
        return sqrt(dx * dx + dy * dy)
    }

    /** Bearing in degrees (0 = north, 90 = east). */
    fun bearing(aLat: Double, aLng: Double, bLat: Double, bLng: Double): Double {
        val dy = bLat - aLat; val dx = (bLng - aLng) * cos(Math.toRadians(aLat))
        return (Math.toDegrees(atan2(dx, dy)) + 360) % 360
    }

    /** A point on a path: which path, which of its segments, how far along that segment (0..1), and where. */
    class Snap(val edge: Int, val seg: Int, val frac: Double, val lat: Double, val lng: Double, val off: Double) {
        /** Metres from the path's first junction to here. */
        fun along(g: Graph): Double {
            val p = g.ePts[edge]
            var d = 0.0
            for (s in 0 until seg) d += meters(p[2 * s], p[2 * s + 1], p[2 * s + 2], p[2 * s + 3])
            return d + frac * meters(p[2 * seg], p[2 * seg + 1], p[2 * seg + 2], p[2 * seg + 3])
        }
    }

    /** The nearest path to a point (within [maxM] metres); steps and main roads only when nothing else is near. */
    fun snap(g: Graph, la: Double, lo: Double, maxM: Double = 400.0): Snap? {
        var best: Snap? = null
        val cx = cell(la); val cy = cell(lo)
        val r = (maxM / 110).toInt() + 1
        for (ring in 0..r) {
            for (x in cx - ring..cx + ring) for (y in cy - ring..cy + ring) {
                if (maxOf(abs(x - cx), abs(y - cy)) != ring) continue
                for (v in g.grid[key(x, y)] ?: continue) {
                    val e = (v shr 12).toInt(); val s = (v and 0xfff).toInt()
                    val p = g.ePts[e]
                    val (m, f) = toSegment(la, lo, p[2 * s], p[2 * s + 1], p[2 * s + 2], p[2 * s + 3])
                    // steps and main roads count as a little further, so a footpath alongside is preferred
                    val cost = m + when (g.eKind[e]) { 1 -> 15.0; 3 -> 10.0; else -> 0.0 }
                    if (best == null || cost < best.off + when (g.eKind[best.edge]) { 1 -> 15.0; 3 -> 10.0; else -> 0.0 }) {
                        best = Snap(e, s, f, p[2 * s] + f * (p[2 * s + 2] - p[2 * s]), p[2 * s + 1] + f * (p[2 * s + 3] - p[2 * s + 1]), m)
                    }
                }
            }
            // a ring further out cannot be nearer than ~110 m × (ring - 1)
            if (best != null && best.off < (ring) * 100.0) break
        }
        return best?.takeIf { it.off <= maxM }
    }

    private fun toSegment(la: Double, lo: Double, aLa: Double, aLo: Double, bLa: Double, bLo: Double): Pair<Double, Double> {
        val k = cos(Math.toRadians(la)) * 111_320.0
        val ax = (aLo - lo) * k; val ay = (aLa - la) * 110_574.0
        val bx = (bLo - lo) * k; val by = (bLa - la) * 110_574.0
        val dx = bx - ax; val dy = by - ay
        val len2 = dx * dx + dy * dy
        val f = if (len2 == 0.0) 0.0 else (-(ax * dx + ay * dy) / len2).coerceIn(0.0, 1.0)
        val x = ax + f * dx; val y = ay + f * dy
        return Pair(sqrt(x * x + y * y), f)
    }

    /** How much a metre on each kind of way counts: footpaths are preferred over main roads, steps cost a little. */
    private fun weight(kind: Int) = when (kind) { 0, 4 -> 1.0; 1 -> 1.2; 2 -> 1.05; else -> 1.35 }

    /** One instruction, at [atM] metres along the walk, at [lat],[lng]. */
    class Step(val text: String, val atM: Double, val lat: Double, val lng: Double)

    /** A walk: its points (lat, lng pairs), the metres to each point, the total, and the steps. */
    class Route(val lat: DoubleArray, val lng: DoubleArray, val cum: DoubleArray, val steps: List<Step>) {
        val meters: Double get() = cum.last()
        /** Minutes at an easy pace (about 4.5 km/h). */
        val minutes: Int get() = maxOf(1, Math.ceil(meters / ShuttleModel.WALK_M_PER_MIN).toInt())
    }

    /** The walk from a to b along the paths; null when either end is not near a path or they are not joined. */
    fun route(g: Graph, aLat: Double, aLng: Double, bLat: Double, bLng: Double, toName: String = ""): Route? {
        val sa = snap(g, aLat, aLng) ?: return null
        val sb = snap(g, bLat, bLng) ?: return null
        val n = g.lat.size
        // the start and end points sit on a path: they reach its two junctions
        val aAlong = sa.along(g); val bAlong = sb.along(g)
        val dist = DoubleArray(n) { Double.MAX_VALUE }
        val prevEdge = IntArray(n) { -1 }
        val q = PriorityQueue<Pair<Double, Int>>(compareBy { it.first })
        fun h(v: Int) = meters(g.lat[v], g.lng[v], sb.lat, sb.lng)
        fun seed(v: Int, d: Double) { if (d < dist[v]) { dist[v] = d; q.add(Pair(d + h(v), v)) } }
        val wA = weight(g.eKind[sa.edge])
        seed(g.eFrom[sa.edge], aAlong * wA); seed(g.eTo[sa.edge], (g.eLen[sa.edge] - aAlong) * wA)
        // straight along one path, when both ends are on it
        var bestEnd = if (sa.edge == sb.edge) abs(aAlong - bAlong) * wA else Double.MAX_VALUE
        var endVia = -1   // the junction the walk enters the last path from (-1: the same path all along)
        val wB = weight(g.eKind[sb.edge])
        val done = BooleanArray(n)
        while (q.isNotEmpty()) {
            val (f, v) = q.poll()!!
            if (done[v]) continue
            done[v] = true
            if (f >= bestEnd) break
            // from this junction onto the last path
            if (v == g.eFrom[sb.edge] && dist[v] + bAlong * wB < bestEnd) { bestEnd = dist[v] + bAlong * wB; endVia = v }
            if (v == g.eTo[sb.edge] && dist[v] + (g.eLen[sb.edge] - bAlong) * wB < bestEnd) { bestEnd = dist[v] + (g.eLen[sb.edge] - bAlong) * wB; endVia = v }
            for (e in g.adj[v]) {
                val u = if (g.eFrom[e] == v) g.eTo[e] else g.eFrom[e]
                val d = dist[v] + g.eLen[e] * weight(g.eKind[e])
                if (d < dist[u]) { dist[u] = d; prevEdge[u] = e; q.add(Pair(d + h(u), u)) }
            }
        }
        if (bestEnd == Double.MAX_VALUE) return null

        // the points, start to end, and which path each stretch is on (for the steps)
        val la = ArrayList<Double>(); val lo = ArrayList<Double>(); val onEdge = ArrayList<Int>()
        fun add(x: Double, y: Double, e: Int) {
            if (la.isNotEmpty() && abs(la.last() - x) < 1e-9 && abs(lo.last() - y) < 1e-9) return
            la.add(x); lo.add(y); onEdge.add(e)
        }
        /** Points of path [e] between metre marks, in the direction from [from] to [to] (either way round). */
        fun part(e: Int, fromM: Double, toM: Double) {
            val p = g.ePts[e]
            val pts = ArrayList<Pair<Double, Double>>()
            var acc = 0.0
            val lo2 = minOf(fromM, toM); val hi2 = maxOf(fromM, toM)
            for (s in 0 until p.size / 2 - 1) {
                val l = meters(p[2 * s], p[2 * s + 1], p[2 * s + 2], p[2 * s + 3])
                fun at(m: Double) = Pair(p[2 * s] + (p[2 * s + 2] - p[2 * s]) * ((m - acc) / l).coerceIn(0.0, 1.0), p[2 * s + 1] + (p[2 * s + 3] - p[2 * s + 1]) * ((m - acc) / l).coerceIn(0.0, 1.0))
                if (acc + l >= lo2 && acc <= hi2) {
                    if (pts.isEmpty()) pts.add(at(lo2))
                    if (acc + l <= hi2) pts.add(Pair(p[2 * s + 2], p[2 * s + 3])) else { pts.add(at(hi2)); break }
                }
                acc += l
            }
            if (fromM > toM) pts.reverse()
            for ((x, y) in pts) add(x, y, e)
        }
        add(aLat, aLng, sa.edge)
        if (endVia == -1) {
            part(sa.edge, aAlong, bAlong)
        } else {
            // the junctions from the start's path to endVia, by following prevEdge back
            val chain = ArrayList<Int>()   // edges, last to first
            var v = endVia
            while (prevEdge[v] != -1) { val e = prevEdge[v]; chain.add(e); v = if (g.eFrom[e] == v) g.eTo[e] else g.eFrom[e] }
            val first = v
            part(sa.edge, aAlong, if (first == g.eFrom[sa.edge]) 0.0 else g.eLen[sa.edge])
            var at = first
            for (e in chain.asReversed()) {
                if (g.eFrom[e] == at) { part(e, 0.0, g.eLen[e]); at = g.eTo[e] } else { part(e, g.eLen[e], 0.0); at = g.eFrom[e] }
            }
            part(sb.edge, if (endVia == g.eFrom[sb.edge]) 0.0 else g.eLen[sb.edge], bAlong)
        }
        add(bLat, bLng, sb.edge)
        val lat = la.toDoubleArray(); val lng = lo.toDoubleArray()
        val cum = DoubleArray(lat.size)
        for (i in 1 until lat.size) cum[i] = cum[i - 1] + meters(lat[i - 1], lng[i - 1], lat[i], lng[i])
        return Route(lat, lng, cum, steps(g, lat, lng, cum, onEdge, toName))
    }

    /** The point [m] metres along, from [i] forwards ([back] = backwards), for a turn's in and out directions. */
    private fun pointAt(lat: DoubleArray, lng: DoubleArray, cum: DoubleArray, i: Int, m: Double, back: Boolean): Pair<Double, Double> {
        var j = i
        if (back) { while (j > 0 && cum[i] - cum[j] < m) j-- } else { while (j < cum.size - 1 && cum[j] - cum[i] < m) j++ }
        return Pair(lat[j], lng[j])
    }

    private fun side(turn: Double) = if (turn > 0) "right" else "left"

    /** Turn-by-turn steps: where the way changes path and bends, or the street or kind of way changes. */
    private fun steps(g: Graph, lat: DoubleArray, lng: DoubleArray, cum: DoubleArray, onEdge: List<Int>, toName: String): List<Step> {
        val out = ArrayList<Step>()
        if (lat.size < 2) return listOf(Step("You're there", 0.0, lat[0], lng[0]))
        fun nameOf(e: Int) = g.names.getOrElse(g.eName[e]) { "" }
        fun what(e: Int, turnWord: String): String {
            val nm = nameOf(e)
            return when (g.eKind[e]) {
                1 -> "$turnWord and take the stairs"
                4 -> "$turnWord and cross the road"
                else -> if (nm.isNotEmpty()) "$turnWord onto $nm" else if (g.eKind[e] == 0) "$turnWord onto the footpath" else turnWord
            }
        }
        val firstAhead = pointAt(lat, lng, cum, 0, 20.0, false)
        val head = TripGps.direction(lat[0], lng[0], firstAhead.first, firstAhead.second)
        val e0 = onEdge.getOrElse(1) { onEdge[0] }
        out.add(Step(if (g.eKind[e0] == 1) "Head $head and take the stairs" else "Head $head" + nameOf(e0).takeIf { it.isNotEmpty() }?.let { " on $it" }.orEmpty(), 0.0, lat[0], lng[0]))
        var lastAt = 0.0
        for (i in 1 until lat.size - 1) {
            val eIn = onEdge[i]; val eOut = onEdge[i + 1]
            if (eIn == eOut) continue
            val pIn = pointAt(lat, lng, cum, i, 15.0, true); val pOut = pointAt(lat, lng, cum, i, 15.0, false)
            val bIn = bearing(pIn.first, pIn.second, lat[i], lng[i]); val bOut = bearing(lat[i], lng[i], pOut.first, pOut.second)
            val turn = ((bOut - bIn + 540) % 360) - 180
            val kindChange = g.eKind[eOut] != g.eKind[eIn] && (g.eKind[eOut] == 1 || g.eKind[eOut] == 4)
            val nameChange = nameOf(eOut).isNotEmpty() && nameOf(eOut) != nameOf(eIn)
            val word = when {
                abs(turn) >= 135 -> "Turn sharp ${side(turn)}"
                abs(turn) >= 45 -> "Turn ${side(turn)}"
                abs(turn) >= 25 -> "Keep ${side(turn)}"
                else -> null
            }
            // other ways at this junction make a slight bend worth saying; a bend with no choice is not
            val choice = run {
                val node = if (g.eFrom[eOut] == g.eFrom[eIn] || g.eFrom[eOut] == g.eTo[eIn]) g.eFrom[eOut] else g.eTo[eOut]
                g.adj[node].size >= 3
            }
            val text = when {
                word != null && (choice || abs(turn) >= 45) -> what(eOut, word)
                kindChange -> what(eOut, "Go straight")
                nameChange && choice -> "Continue onto ${nameOf(eOut)}"
                else -> null
            } ?: continue
            // the same again just after (stairs in flights, a road crossed in two halves): once is enough
            if (out.size > 1 && out.last().text == text && cum[i] - lastAt < 40) continue
            // two instructions a few metres apart: keep the later, it says more
            if (cum[i] - lastAt < 8 && out.size > 1) out.removeAt(out.size - 1)
            out.add(Step(text, cum[i], lat[i], lng[i])); lastAt = cum[i]
        }
        out.add(Step(if (toName.isNotEmpty()) "You're at $toName" else "You're there", cum.last(), lat.last(), lng.last()))
        return out
    }
}
