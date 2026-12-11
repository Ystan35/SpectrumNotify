package my.spectrum.notify

import java.net.HttpURLConnection
import java.net.URL

/**
 * Where Rapid KL's buses are now (R5 step 2), from Rapid KL's own live feed (data.gov.my, free, no key): every bus
 * reporting its position, about 8 KB a time. Read while the Shuttle screen is open, every 30 seconds, straight from
 * the public feed; nothing about you is sent. The UM shuttle has no live feed, so it stays on its timetable.
 *
 * The feed is GTFS-realtime, a small binary format; it is read here by hand (a few fields), so the app needs no
 * extra library.
 */
object LiveBuses {
    /** One bus: its route and trip as the feed names them, where it is, and when it said so (seconds). */
    class Bus(val routeId: String, val tripId: String, val lat: Double, val lng: Double, val at: Long)

    private val FEEDS = listOf(
        "https://api.data.gov.my/gtfs-realtime/vehicle-position/prasarana/?category=rapid-bus-kl",
        "https://api.data.gov.my/gtfs-realtime/vehicle-position/prasarana/?category=rapid-bus-mrtfeeder",
    )
    /** A position older than this is not live any more. */
    private const val STALE_S = 180L

    @Volatile var buses: List<Bus> = emptyList(); private set
    @Volatile private var fetchedAt = 0L

    // ------------------------------------------------------------ reading the feed

    private class Reader(val b: ByteArray, var i: Int = 0, val end: Int = b.size) {
        fun varint(): Long { var r = 0L; var s = 0; while (true) { val c = b[i++].toInt() and 0xFF; r = r or ((c and 0x7F).toLong() shl s); s += 7; if (c < 0x80) return r } }
        /** Each field of this message: (number, wire type, start, length or value). */
        fun forEach(f: (Int, Int, Int, Long) -> Unit) {
            while (i < end) {
                val key = varint(); val n = (key shr 3).toInt(); val t = (key and 7).toInt()
                when (t) {
                    0 -> f(n, t, i, varint())
                    1 -> { f(n, t, i, 8); i += 8 }
                    5 -> { f(n, t, i, 4); i += 4 }
                    2 -> { val len = varint().toInt(); f(n, t, i, len.toLong()); i += len }
                    else -> return   // a wire type this reader does not know: stop, keep what was read
                }
            }
        }
    }

    private fun float(b: ByteArray, at: Int): Float =
        java.lang.Float.intBitsToFloat((b[at].toInt() and 0xFF) or ((b[at + 1].toInt() and 0xFF) shl 8) or ((b[at + 2].toInt() and 0xFF) shl 16) or ((b[at + 3].toInt() and 0xFF) shl 24))

    /** The buses in one feed message (FeedMessage → entity 2 → vehicle 4 → trip 1, position 2, timestamp 5). */
    internal fun parse(b: ByteArray): List<Bus> {
        val out = ArrayList<Bus>()
        Reader(b).forEach { n, t, at, len ->
            if (n != 2 || t != 2) return@forEach
            Reader(b, at, at + len.toInt()).forEach { en, et, eat, elen ->
                if (en != 4 || et != 2) return@forEach
                var route = ""; var trip = ""; var lat = Double.NaN; var lng = Double.NaN; var ts = 0L
                Reader(b, eat, eat + elen.toInt()).forEach { vn, vt, vat, vlen ->
                    when {
                        vn == 1 && vt == 2 -> Reader(b, vat, vat + vlen.toInt()).forEach { tn, tt, tat, tlen ->
                            if (tt == 2 && tn == 1) trip = String(b, tat, tlen.toInt())
                            if (tt == 2 && tn == 5) route = String(b, tat, tlen.toInt())
                        }
                        vn == 2 && vt == 2 -> Reader(b, vat, vat + vlen.toInt()).forEach { pn, pt, pat, _ ->
                            if (pt == 5 && pn == 1) lat = float(b, pat).toDouble()
                            if (pt == 5 && pn == 2) lng = float(b, pat).toDouble()
                        }
                        vn == 5 && vt == 0 -> ts = vlen
                    }
                }
                if (route.isNotEmpty() && !lat.isNaN() && !lng.isNaN() && lat != 0.0) out.add(Bus(route, trip, lat, lng, ts))
            }
        }
        return out
    }

    /** Reads both feeds (off the main thread). Keeps the last answer when a feed cannot be reached. */
    fun refresh() {
        val all = ArrayList<Bus>()
        var any = false
        for (u in FEEDS) try {
            val c = URL(u).openConnection() as HttpURLConnection
            try {
                c.connectTimeout = 8000; c.readTimeout = 10000; c.instanceFollowRedirects = true
                c.setRequestProperty("User-Agent", "SpectrumNotify (Android app)")
                if (c.responseCode in 200..299) { all.addAll(parse(c.inputStream.use { it.readBytes() })); any = true }
            } finally { c.disconnect() }
        } catch (_: Exception) { }
        if (any) { buses = all; fetchedAt = System.currentTimeMillis() }
    }

    val fresh: Boolean get() = System.currentTimeMillis() - fetchedAt < 2 * 60_000

    // ------------------------------------------------------------ when the next one comes

    /** Is [b] a bus of [r] going [r]'s way? Its trip id holds its shape; a loop (one way only) needs no shape. */
    internal fun onRoute(d: ShuttleModel.Data, r: ShuttleModel.Route, b: Bus): Boolean {
        if (b.routeId != r.gtfsId && b.routeId != r.id) return false
        val ways = d.routes.count { it.id == r.id && it.towards != "" }
        if (r.shapes.isNotEmpty() && r.shapes.any { it.isNotEmpty() && it in b.tripId }) return true
        return ways <= 1 || r.loop
    }

    /**
     * Minutes until the next live bus of [r] reaches stop [idx] of it, or null when none is reporting on its way there.
     * A bus is placed at the stop of the route nearest to it (within 400 m); the minutes are the timetable's between
     * that stop and yours.
     */
    fun minutesTo(d: ShuttleModel.Data, r: ShuttleModel.Route, idx: Int, nowS: Long = System.currentTimeMillis() / 1000): Int? {
        var best: Int? = null
        for (b in buses) {
            if (nowS - b.at > STALE_S || !onRoute(d, r, b)) continue
            val here = ShuttleModel.Place("", "", false, "", "", b.lat, b.lng)
            // the nearest stop at or before yours (a loop: anywhere, going round)
            var at = -1; var bestM = 400
            for (k in r.stops.indices) {
                if (!r.loop && k > idx) break
                val m = d.places[r.stops[k]]?.let { ShuttleModel.meters(here, it) } ?: continue
                if (m < bestM) { bestM = m; at = k }
            }
            if (at < 0) continue
            val mins = if (at <= idx) r.offsets[idx] - r.offsets[at] else if (r.loop) r.offsets.last() - r.offsets[at] + r.offsets[idx] - r.offsets[0] else continue
            if (best == null || mins < best) best = mins
        }
        return best
    }
}
