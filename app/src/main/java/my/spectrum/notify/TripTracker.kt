package my.spectrum.notify

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.time.LocalDate
import java.time.LocalTime

/**
 * A trip you started (Start trip in Directions): the way you chose, kept on the phone so it survives the app being
 * closed, and where you are on it now: leave, wait at the stop (with the live bus where Rapid KL reports it), on the
 * bus, get off soon, arrived. [TripService] shows it as a notification that stays while the trip runs; [TripActivity]
 * as a screen with the map and the buses on it.
 */
object TripTracker {
    private const val KEY = "activeTrip"
    /** The trip ends by itself this long after it should have arrived. */
    private const val AFTER_MIN = 15

    private fun sp(ctx: Context) = ctx.applicationContext.getSharedPreferences("shuttle", Context.MODE_PRIVATE)

    // ------------------------------------------------------------ keeping the trip

    fun start(ctx: Context, d: ShuttleModel.Data, j: ShuttleModel.Journey, from: ShuttleModel.Place, to: ShuttleModel.Place, day: LocalDate) {
        val legs = JSONArray()
        for (l in j.legs) legs.put(when (l) {
            is ShuttleModel.Leg.Walk -> JSONObject().put("k", "walk")
                .put("from", place(l.from)).put("to", place(l.to)).put("m", l.meters ?: -1).put("s", l.start).put("e", l.end)
            is ShuttleModel.Leg.Bus -> JSONObject().put("k", "bus")
                .put("route", d.routes.indexOf(l.ride.route)).put("id", l.ride.route.id).put("towards", l.ride.route.towards)
                .put("f", l.ride.fromIdx).put("t", l.ride.toIdx).put("s", l.ride.depart).put("e", l.ride.arrive).put("w", l.ride.wait)
        })
        sp(ctx).edit().putString(KEY, JSONObject().put("day", day.toEpochDay()).put("from", place(from)).put("to", place(to))
            .put("legs", legs).put("started", System.currentTimeMillis()).put("data", d.generatedAt).toString()).remove("tripAlerts").apply()
        TripGps.reset(ctx)
    }

    fun end(ctx: Context) { sp(ctx).edit().remove(KEY).remove("tripAlerts").apply(); TripGps.reset(ctx) }

    fun active(ctx: Context): Boolean = sp(ctx).getString(KEY, null) != null

    private fun place(p: ShuttleModel.Place) = JSONObject().put("id", p.id).put("name", p.name)
        .put("lat", p.lat ?: Double.NaN).put("lng", p.lng ?: Double.NaN).put("near", p.near)

    private fun placeOf(d: ShuttleModel.Data, o: JSONObject): ShuttleModel.Place =
        d.places[o.optString("id")] ?: ShuttleModel.Place(o.optString("id"), o.optString("name"), false, o.optString("near"), "",
            o.optDouble("lat").takeIf { !it.isNaN() }, o.optDouble("lng").takeIf { !it.isNaN() })

    /** The trip as it was chosen: its day, ends and legs; null when none is running or the bus data changed under it. */
    class Trip(val day: LocalDate, val from: ShuttleModel.Place, val to: ShuttleModel.Place, val journey: ShuttleModel.Journey)

    fun trip(ctx: Context, d: ShuttleModel.Data): Trip? {
        val o = try { JSONObject(sp(ctx).getString(KEY, null) ?: return null) } catch (_: Exception) { return null }
        val legs = ArrayList<ShuttleModel.Leg>()
        val a = o.optJSONArray("legs") ?: return null
        for (i in 0 until a.length()) {
            val l = a.getJSONObject(i)
            if (l.optString("k") == "walk") {
                val m = l.optInt("m", -1)
                legs.add(ShuttleModel.Leg.Walk(placeOf(d, l.getJSONObject("from")), placeOf(d, l.getJSONObject("to")), m.takeIf { it >= 0 }, l.optInt("s"), l.optInt("e")))
            } else {
                // the same route as when the trip started (by its place in the list, checked by id and direction)
                val r = d.routes.getOrNull(l.optInt("route"))?.takeIf { it.id == l.optString("id") && it.towards == l.optString("towards") }
                    ?: d.routes.firstOrNull { it.id == l.optString("id") && it.towards == l.optString("towards") } ?: return null
                val f = l.optInt("f"); val t = l.optInt("t")
                if (f !in r.stops.indices || t !in r.stops.indices) return null
                legs.add(ShuttleModel.Leg.Bus(ShuttleModel.Ride(r, f, t, l.optInt("s"), l.optInt("e"), l.optInt("w"))))
            }
        }
        if (legs.isEmpty()) return null
        return Trip(LocalDate.ofEpochDay(o.optLong("day")), placeOf(d, o.getJSONObject("from")), placeOf(d, o.getJSONObject("to")), ShuttleModel.Journey(legs))
    }

    // ------------------------------------------------------------ where you are on it

    /**
     * What to show now. [title] and [text] for the notification and the screen; [countdownTo] (epoch ms) for a running
     * countdown; [leg] the step you are on; [alert] a moment worth a sound and a pop-up (leave now, the bus is close,
     * get off soon), each once; [done] the trip is over.
     */
    class Status(val title: String, val text: String, val countdownTo: Long?, val live: Boolean, val leg: Int, val alert: String?, val done: Boolean)

    /** A stop's name without Rapid KL's code ("Flat PKNS Kerinchi/KL Gateway", not "… (KL1397)"). */
    private fun stopName(d: ShuttleModel.Data, r: ShuttleModel.Route, i: Int) =
        (d.places[r.stops[i]]?.name ?: r.stops[i]).replace(Regex("""\s*\([A-Z]{2}\d+\)$"""), "")

    /**
     * What to show now. With a fresh location ([fix]) the step is where you are (at the stop, on the bus, N stops to
     * go); without one it follows the timetable clock.
     */
    fun status(ctx: Context, d: ShuttleModel.Data, t: Trip, nowMs: Long = System.currentTimeMillis(),
               fix: TripGps.Fix? = TripGps.fix(ctx, nowMs)): Status {
        val zone = zone()
        val now = java.time.Instant.ofEpochMilli(nowMs).atZone(zone)
        // minutes since midnight of the trip's day (a trip after midnight counts on)
        val nowMin = ((now.toLocalDate().toEpochDay() - t.day.toEpochDay()) * 24 * 60 + now.hour * 60 + now.minute).toInt()
        fun at(min: Int): Long = t.day.atTime(LocalTime.MIDNIGHT).atZone(zone).toInstant().toEpochMilli() + min * 60_000L
        val legs = t.journey.legs
        // well past the arrival: over (a slow trip with location gets longer)
        val late = if (fix != null) 60 else AFTER_MIN
        if (nowMin > legs.last().end + late) return Status("Trip over", "You should be at ${t.to.name}.", null, false, legs.size - 1, null, true)

        fun busComes(b: ShuttleModel.Leg.Bus) = busComes(d, b, nowMin, nowMs / 1000)
        if (fix != null) return located(ctx, d, t, fix, nowMin, nowMs / 1000, ::at)
        // the step you are on: the first that has not ended; a bus you are still waiting for (live, coming) counts as not boarded
        val i = legs.indexOfFirst { it.end > nowMin }.let { if (it < 0) legs.size - 1 else it }
        val cur = legs[i]
        if (cur is ShuttleModel.Leg.Bus && nowMin >= cur.ride.depart) {
            val c = busComes(cur)
            if (c != null && c.second && c.first > nowMin && nowMin - cur.ride.depart <= 20) {
                // still waiting at the stop: the bus is late
                return waiting(d, cur, c, nowMin, ::at, i)
            }
            // on the bus
            val r = cur.ride
            val off = stopName(d, r.route, r.toIdx)
            val left = r.arrive - nowMin
            val next = legs.getOrNull(i + 1)
            return Status("On ${r.route.label} to $off", (if (left <= 2) "Get off at $off now" else "Get off at $off, about ${ShuttleModel.fmt(r.arrive)}") +
                (next?.let { " · then " + stepText(d, it, legs.getOrNull(i + 2)) } ?: ""), at(r.arrive), false, i, if (left <= 2) "off$i" else null, false)
        }
        if (cur is ShuttleModel.Leg.Bus) return waiting(d, cur, busComes(cur), nowMin, ::at, i)
        // walking: to a stop for the next bus, or to where you are going
        val w = cur as ShuttleModel.Leg.Walk
        val nb = legs.drop(i + 1).firstOrNull { it is ShuttleModel.Leg.Bus } as? ShuttleModel.Leg.Bus
        if (nb == null || legs.indexOf(nb) != i + 1) {
            return Status("Walk to ${w.to.name}", "About ${w.end - w.start} min" + (w.meters?.let { ", $it m" } ?: "") + ". Arrive about ${ShuttleModel.fmt(legs.last().end)}.",
                at(legs.last().end), false, i, null, false)
        }
        val c = busComes(nb)
        val walkMin = w.end - w.start
        val stop = stopName(d, nb.ride.route, nb.ride.fromIdx)
        val change = changeTo(d, w, nb)
        val leaveAt = (c?.first ?: nb.ride.depart) - walkMin
        val leaveIn = leaveAt - nowMin
        val busLine = busLine(nb, c, nowMin, stop)
        val doing = if (change != null) "Change to the $change: walk $walkMin min to $stop" else "walk $walkMin min to $stop"
        return Status(busLine, (if (leaveIn <= 0) "Leave now: $doing" else "Leave in $leaveIn min: $doing"),
            if (c != null) at(c.first) else null, c?.second == true, i, if (leaveIn <= 0) "leave$i" else null, false)
    }

    /** The next bus to catch: when it reaches your stop (live where Rapid KL reports it); null for "every ~N min". */
    private fun busComes(d: ShuttleModel.Data, b: ShuttleModel.Leg.Bus, nowMin: Int, nowS: Long): Pair<Int, Boolean>? {
        val r = b.ride
        val live = if (r.route.operator == "rapid") LiveBuses.minutesTo(d, r.route, r.fromIdx, nowS) else null
        return when {
            live != null -> Pair(nowMin + live, true)
            r.route.frequent -> null   // "every ~N min": no time to count down to
            else -> Pair(r.depart, false)
        }
    }

    private fun far(m: Double) = when {
        m >= 100_000 -> "%,d km".format(java.util.Locale.ROOT, (m / 1000).toInt())
        m >= 950 -> "%.1f km".format(java.util.Locale.ROOT, m / 1000)
        else -> "${(m / 10).toInt() * 10} m"
    }

    /** The status from where you are ([TripGps]): walking (how far, which way), at the stop, on the bus, arrived. */
    private fun located(ctx: Context, d: ShuttleModel.Data, t: Trip, f: TripGps.Fix, nowMin: Int, nowS: Long, at: (Int) -> Long): Status {
        val legs = t.journey.legs
        val p = TripGps.update(ctx, d, t, f)
        if (p.leg >= legs.size) return Status("You're at ${t.to.name}", "You have arrived. The trip is over.", null, false, legs.size - 1, "arrived", true)
        val i = p.leg
        /** The walk from here along the footpaths, where the walking map covers it (a fence can make 200 m into 600). */
        fun path(pl: ShuttleModel.Place?): WalkRouter.Route? {
            if (pl?.lat == null || pl.lng == null) return null
            return WalkRouter.loaded()?.takeIf { it.covers(f.lat, f.lng) && it.covers(pl.lat, pl.lng) }?.let { WalkRouter.route(it, f.lat, f.lng, pl.lat, pl.lng) }
        }
        /** [known] = [path] to [pl], when the caller needs it too (it is worked out once). */
        fun toward(pl: ShuttleModel.Place?, known: WalkRouter.Route? = path(pl)): String? {
            if (pl?.lat == null || pl.lng == null) return null
            known?.let { return "${far(it.meters)} walk, about ${it.minutes} min" }
            val m = TripGps.meters(f.lat, f.lng, pl.lat, pl.lng)
            return "${far(m)} ${TripGps.direction(f.lat, f.lng, pl.lat, pl.lng)}"
        }
        when (val cur = legs[i]) {
            is ShuttleModel.Leg.Bus -> {
                val r = cur.ride
                val stop = stopName(d, r.route, r.fromIdx)
                val off = stopName(d, r.route, r.toIdx)
                val next = legs.getOrNull(i + 1)?.let { " · then " + stepText(d, it, legs.getOrNull(i + 2)) } ?: ""
                if (p.boarded) {
                    val seq = TripGps.rideStops(r)
                    val left = seq.size - 1 - p.pos
                    val name = r.route.label.removePrefix("Route ")
                    // when you get there: the minutes the timetable takes from the stop you are at to yours, from now
                    // (the bus you are on, not the one planned)
                    val o = r.route.offsets
                    val rideLeft = (o.getOrNull(r.toIdx) ?: 0) - (o.getOrNull(seq[p.pos.coerceIn(0, seq.size - 1)]) ?: 0)
                    val arrive = if (rideLeft in 0..180) nowMin + rideLeft else r.arrive
                    val title = when {
                        left <= 0 -> "Get off now at $off"
                        left == 1 -> "Get off at the next stop: $off"
                        else -> "On $name · $left stops to $off"
                    }
                    return Status(title, "Arrive about ${ShuttleModel.fmt(arrive)}$next", at(arrive).takeIf { arrive > nowMin }, false, i,
                        if (left <= 1) "off$i" else null, false)
                }
                val c = busComes(d, cur, nowMin, nowS)
                val s = waiting(d, cur, c, nowMin, at, i)
                val board = d.places[r.route.stops[r.fromIdx]]
                val atStop = board?.lat != null && board.lng != null && TripGps.meters(f.lat, f.lng, board.lat, board.lng) <= TripGps.THERE_M + 40
                // a timed bus that should have left and no live sign of it: it may have gone
                if (c != null && !c.second && c.first < nowMin - 2)
                    return Status("Waiting for ${r.route.label.removePrefix("Route ")} at $stop", "It was due ${ShuttleModel.fmt(r.depart)}. If it has gone, end the trip and plan again from here.",
                        null, false, i, null, false)
                val where = if (atStop) "You're at the stop. " else toward(board)?.let { "Go to the stop: $it. " } ?: ""
                return Status(s.title, where + s.text, s.countdownTo, s.live, i, s.alert, false)
            }
            is ShuttleModel.Leg.Walk -> {
                val nb = legs.getOrNull(i + 1) as? ShuttleModel.Leg.Bus
                val walk = path(cur.to)
                val way = toward(cur.to, walk)
                if (nb == null) return Status("Walk to ${cur.to.name}", (way?.let { "$it to go. " } ?: "") + "Arrive about ${ShuttleModel.fmt(legs.last().end)}.",
                    at(legs.last().end).takeIf { legs.last().end > nowMin }, false, i, null, false)
                val c = busComes(d, nb, nowMin, nowS)
                val stop = stopName(d, nb.ride.route, nb.ride.fromIdx)
                // the walk as it really is from here where the paths are known, else the planner's estimate
                val walkMin = walk?.minutes ?: (cur.end - cur.start)
                val leaveIn = (c?.first ?: nb.ride.depart) - walkMin - nowMin
                val change = changeTo(d, cur, nb)?.let { "Change to the $it. " } ?: ""
                return Status(busLine(nb, c, nowMin, stop), change + (if (leaveIn <= 0) "Walk to $stop now" else "Leave in $leaveIn min for $stop") + (way?.let { ": $it" } ?: ""),
                    c?.let { at(it.first) }, c?.second == true, i, if (leaveIn <= 0) "leave$i" else null, false)
            }
        }
    }

    /** "T789 at UM Central in 4 min · live", or "every ~15 min" when Rapid KL gives no time. */
    private fun busLine(b: ShuttleModel.Leg.Bus, c: Pair<Int, Boolean>?, nowMin: Int, stop: String): String {
        val name = b.ride.route.label.removePrefix("Route ")
        if (c == null) return "$name at $stop · every ~${b.ride.wait} min"
        val m = c.first - nowMin
        return "$name at $stop " + (if (m <= 0) "now" else "in $m min") + if (c.second) " · live" else ""
    }

    private fun waiting(d: ShuttleModel.Data, b: ShuttleModel.Leg.Bus, c: Pair<Int, Boolean>?, nowMin: Int, at: (Int) -> Long, i: Int): Status {
        val r = b.ride
        val stop = stopName(d, r.route, r.fromIdx)
        val m = c?.let { it.first - nowMin }
        return Status(busLine(b, c, nowMin, stop), "Wait at $stop. Get off at ${stopName(d, r.route, r.toIdx)}" +
            (r.route.towards.takeIf { it.isNotEmpty() }?.let { " (towards $it)" } ?: ""),
            c?.let { at(it.first) }, c?.second == true, i, if (m != null && m <= 2) "bus$i" else null, false)
    }

    /** One step in a line: "walk 5 min to LRT Universiti", "LRT Kelana Jaya line to LRT USJ 7", "change to the KL Monorail" ([after] = the step after it). */
    fun stepText(d: ShuttleModel.Data, l: ShuttleModel.Leg, after: ShuttleModel.Leg? = null): String = when (l) {
        is ShuttleModel.Leg.Walk -> changeTo(d, l, after)?.let { "change to the $it" } ?: "walk ${l.end - l.start} min to ${l.to.name}"
        is ShuttleModel.Leg.Bus -> "${l.ride.route.label} to ${stopName(d, l.ride.route, l.ride.toIdx)}"
    }

    /** The line a walk changes to, when it is a change between two stations on the map ("KL Monorail"); else null. */
    private fun changeTo(d: ShuttleModel.Data, w: ShuttleModel.Leg.Walk, after: ShuttleModel.Leg?): String? {
        val r = (after as? ShuttleModel.Leg.Bus)?.ride?.route ?: return null
        if (!r.isRail || !w.from.isRail || !w.to.isRail || d.transit.link(w.from.id, w.to.id) == null) return null
        return r.name.ifEmpty { r.label }
    }

    /** Is there a Rapid KL bus on this trip? Only those report where they are, so only then is the live feed read. */
    fun needsLive(t: Trip?): Boolean = t?.journey?.buses?.any { it.ride.route.operator == "rapid" } == true

    /** Each alert once: returns true the first time [key] is seen for this trip. */
    fun firstTime(ctx: Context, key: String): Boolean {
        val seen = sp(ctx).getString("tripAlerts", "").orEmpty().split(';')
        if (key in seen) return false
        sp(ctx).edit().putString("tripAlerts", (seen + key).filter { it.isNotEmpty() }.joinToString(";")).apply()
        return true
    }
}
