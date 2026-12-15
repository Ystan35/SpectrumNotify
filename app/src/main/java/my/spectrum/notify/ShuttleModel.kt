package my.spectrum.notify

import org.json.JSONArray
import org.json.JSONObject
import java.time.DayOfWeek
import java.time.LocalDate
import kotlin.math.asin
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * The UM shuttle timetable (assets/bus.json) and trip planning, with no Android types, so it can be run and
 * checked on its own. Times are minutes after midnight; days are 1 = Monday … 7 = Sunday.
 *
 * Every route is a run of stops with minutes from the first stop. A trip normally starts at UM Central; before
 * [Route.farUntil] some routes start at their far end ([Route.farStop]) and run the rest of the loop into UM Central.
 * Rapid KL routes have no trip list, only [Route.bands] ("every 15 min, 5:45–23:30"): they are planned with the
 * longest wait counted in, so a leave-by time is safe whenever the bus comes.
 */
object ShuttleModel {

    /** A bus stop, or a building that is not one (then [near] names the stop to use, "" = not known yet). */
    class Place(
        val id: String, val name: String, val isStop: Boolean, val near: String,
        /** What Google Maps should search for when there are no coordinates. */
        val query: String,
        val lat: Double?, val lng: Double?,
        /** Short names to search by: college numbers (KK12), faculty abbreviations (FSKTM, FCSIT). */
        val aka: List<String> = emptyList(),
        /** What it is (R6): [KIND_UM] shuttle stop, [KIND_RAPID] stop, [KIND_RAIL] station, or "" for a building or place. */
        val kind: String = "",
        /** A station's line ("Kelana Jaya line"). */
        val line: String = "",
        /** Rapid KL's own name for this UM shuttle stop, when both stop here ("Perpustakaan UM (KL1109)" is UM Central). */
        val rapidName: String = "",
    ) {
        val isRail: Boolean get() = kind == KIND_RAIL
        val isRapid: Boolean get() = kind == KIND_RAPID
        /** A UM shuttle stop (a Rapid KL stop can be one too, as PASUM is). */
        val isUmStop: Boolean get() = isStop && kind != KIND_RAPID
    }

    const val KIND_UM = "um"
    const val KIND_RAPID = "rapid"
    const val KIND_RAIL = "rail"

    class Schedule(val days: Set<Int>, val starts: List<Int>, val fridayBreak: IntRange?)

    /** A bus every [every] minutes from [from] to [to] on [days] (Rapid KL style). */
    class Band(val days: Set<Int>, val from: Int, val to: Int, val every: Int)

    class Route(
        val id: String, val name: String, val color: Int,
        val stops: List<String>, val offsets: List<Int>, val loop: Boolean,
        val farStop: String, val farUntil: Int,
        /** The last stops' minutes are guessed (the source did not show them). */
        val tailEstimated: Boolean,
        val schedule: Schedule,
        /** "um" (UM shuttle, fixed trips) or "rapid" (Rapid KL, a bus every few minutes). */
        val operator: String = "um",
        val bands: List<Band> = emptyList(),
        /** The road between stops[i] and stops[i+1] as (lat, lng) points; empty = not known (tools/route_shapes.py). */
        val shape: List<List<Pair<Double, Double>>> = emptyList(),
        /** Where this direction goes ("Hab Pasar Seni"); "" for a loop. A two-way Rapid KL route is two Routes. */
        val towards: String = "",
        /** A train line's name to show ("LRT Kelana Jaya line"). */
        val title: String = "",
        /** Rapid KL's id for the route in its feeds (live positions), and the shapes of this direction's trips. */
        val gtfsId: String = "",
        val shapes: List<String> = emptyList(),
    ) {
        val frequent: Boolean get() = bands.isNotEmpty()
        val isRail: Boolean get() = operator == "rail"
        /** The UM shuttle (fixed trips, Friday prayer break), not Rapid KL or a train. */
        val isUm: Boolean get() = operator == "um"
        val label: String get() = title.ifEmpty { if (operator == "rapid") "Rapid $id" else "Route $id" }

        /** The service bands on [date], e.g. "every 15 min, 5:45–23:30". */
        fun bandsOn(date: LocalDate): List<Band> = bands.filter { date.dayOfWeek.value in it.days }
    }

    class Data(
        val generatedAt: String, val source: String, val officialUrl: String, val phone: String, val email: String,
        val notes: List<String>, val places: Map<String, Place>, val routes: List<Route>,
        /** Course-code prefix → place id ("WI" → FSKTM); the longest matching prefix wins. */
        val faculties: Map<String, String>,
        /** Old place id → the place it is now part of (a Rapid KL stop merged into the UM shuttle stop at the same spot). */
        val merged: Map<String, String> = emptyMap(),
    ) {
        /** [id], or the place it was merged into. */
        fun resolve(id: String): String = merged[id] ?: id
    }

    /**
     * One trip of a route: it leaves stops[[first]] at [start]. For a frequent (Rapid) route this is a planning slot:
     * be at the stop by then, and the bus comes within [wait] minutes.
     */
    class Run(val route: Route, val first: Int, val start: Int, val wait: Int = 0) {
        fun at(i: Int): Int = start + route.offsets[i] - route.offsets[first]
        val end: Int get() = at(route.stops.size - 1)
    }

    /**
     * Ride [route] from stop index [fromIdx] (leaving [depart]) to stop index [toIdx] (arriving [arrive]).
     * For a frequent route, [depart] is when to be at the stop and [arrive] counts the longest [wait].
     */
    class Ride(val route: Route, val fromIdx: Int, val toIdx: Int, val depart: Int, val arrive: Int, val wait: Int = 0) {
        /** Which bus this is: the route and when that trip passed its first stop (same for every stop of one trip). */
        val trip: String get() = "${route.id}@${depart - route.offsets[fromIdx]}"
    }

    sealed class Plan {
        /** Origin and destination are the same place: nothing to do. */
        object Here : Plan()
        class Bus(val ride: Ride, val from: Place, val to: Place) : Plan()
        /** [minutes]/[meters] are null when a place has no coordinates; [noBus] = no direct bus gets you there in time. */
        class Walk(val from: Place, val to: Place, val meters: Int?, val minutes: Int?, val noBus: Boolean) : Plan()
    }

    // paths wind round buildings and roads (~1.7× the straight line) at ~70 m/min: matches Google Maps (2.8 km, 40 min to Pharmacy)
    const val WALK_M_PER_MIN = 70.0
    const val WALK_DETOUR = 1.7
    /** Within this many metres walking always wins. */
    const val WALK_ALWAYS_M = 500
    /** Be at the destination this many minutes before class. */
    const val ARRIVE_EARLY = 5
    /** On a loop route you may stay on the bus into the next trip if it leaves UM Central within this many minutes. */
    private const val STAY_ON_MAX_WAIT = 15

    // ------------------------------------------------------------------ parsing

    fun hm(s: String): Int {
        val p = s.trim().split(":")
        return (p.getOrNull(0)?.toIntOrNull() ?: 0) * 60 + (p.getOrNull(1)?.toIntOrNull() ?: 0)
    }

    fun fmt(min: Int): String = String.format("%d:%02d", (min / 60) % 24, min % 60)

    private fun strs(a: JSONArray?): List<String> = a?.strs() ?: emptyList()
    private fun ints(a: JSONArray?): List<Int> = if (a == null) emptyList() else (0 until a.length()).map { a.optInt(it) }

    private fun parseSchedule(o: JSONObject?, base: Schedule?): Schedule {
        if (o == null) return base ?: Schedule(emptySet(), emptyList(), null)
        val starts = ArrayList<Int>()
        val every = o.optInt("every", 0)
        if (every > 0 && o.has("from") && o.has("to")) {
            var t = hm(o.optString("from"))
            val to = hm(o.optString("to"))
            while (t <= to) { starts.add(t); t += every }
        }
        starts.addAll(strs(o.optJSONArray("then")).map { hm(it) })
        starts.addAll(strs(o.optJSONArray("times")).map { hm(it) })
        val fb = strs(o.optJSONArray("fridayBreak"))
        return Schedule(
            ints(o.optJSONArray("days")).toSet().ifEmpty { base?.days ?: emptySet() },
            starts.distinct().sorted().ifEmpty { base?.starts ?: emptyList() },
            // a route that says "fridayBreak": [] has none (a Rapid KL feeder), else it takes the UM shuttle's
            if (fb.size == 2) hm(fb[0]) until hm(fb[1]) else if (o.has("fridayBreak")) null else base?.fridayBreak,
        )
    }

    private fun color(s: String): Int = try {
        (java.lang.Long.parseLong(s.removePrefix("#"), 16) or 0xFF000000L).toInt()
    } catch (_: Exception) { 0xFF4A90D9.toInt() }

    private fun parseShape(a: JSONArray?): List<List<Pair<Double, Double>>> {
        if (a == null) return emptyList()
        return (0 until a.length()).map { i ->
            val seg = a.optJSONArray(i) ?: return@map emptyList()
            (0 until seg.length()).mapNotNull { k -> seg.optJSONArray(k)?.let { pt -> Pair(pt.optDouble(0), pt.optDouble(1)) } }
        }
    }

    fun parse(text: String): Data {
        val root = JSONObject(text)
        val places = LinkedHashMap<String, Place>()
        val pa = root.optJSONArray("places") ?: JSONArray()
        for (i in 0 until pa.length()) {
            val o = pa.optJSONObject(i) ?: continue
            val id = o.optString("id")
            if (id.isEmpty()) continue
            val name = o.optString("name", id)
            val stop = o.optBoolean("stop", false)
            places[id] = Place(
                id, name, stop, o.optString("near", ""),
                o.optString("q", "").ifEmpty { "$name, Universiti Malaya, Kuala Lumpur" },
                if (o.has("lat")) o.optDouble("lat") else null,
                if (o.has("lng")) o.optDouble("lng") else null,
                strs(o.optJSONArray("aka")),
                o.optString("kind", "").ifEmpty { if (stop) KIND_UM else "" },
                o.optString("line", ""),
                o.optString("rapidName", ""),
            )
        }
        val base = parseSchedule(root.optJSONObject("schedule"), null)
        val routes = ArrayList<Route>()
        val ra = root.optJSONArray("routes") ?: JSONArray()
        for (i in 0 until ra.length()) {
            val o = ra.optJSONObject(i) ?: continue
            val stops = strs(o.optJSONArray("stops"))
            val offsets = ints(o.optJSONArray("offsets"))
            if (stops.size < 2 || stops.size != offsets.size) continue
            val bands = ArrayList<Band>()
            val ba = o.optJSONArray("bands") ?: JSONArray()
            for (k in 0 until ba.length()) {
                val b = ba.optJSONObject(k) ?: continue
                val every = b.optInt("every", 0)
                if (every <= 0) continue
                bands.add(Band(ints(b.optJSONArray("days")).toSet(), hm(b.optString("from")), hm(b.optString("to")), every))
            }
            routes.add(Route(
                o.optString("id"), o.optString("name"), color(o.optString("color")),
                stops, offsets, o.optBoolean("loop", false),
                o.optString("farStop", ""), if (o.has("farUntil")) hm(o.optString("farUntil")) else -1,
                o.optBoolean("tailEstimated", false),
                parseSchedule(o.optJSONObject("schedule"), base),
                o.optString("operator", "um"), bands,
                parseShape(o.optJSONArray("shape")),
                o.optString("towards", ""),
                o.optString("title", ""),
                o.optString("gtfsId", ""),
                strs(o.optJSONArray("shapes")),
            ))
        }
        val fac = LinkedHashMap<String, String>()
        root.optJSONObject("faculties")?.let { f -> for (k in f.keys()) fac[k.uppercase()] = f.optString(k) }
        return Data(
            root.optString("generatedAt"), root.optString("source"), root.optString("officialUrl"),
            root.optString("phone"), root.optString("email"), strs(root.optJSONArray("notes")),
            places, routes, fac,
            root.optJSONObject("merged")?.let { m -> m.keys().asSequence().associateWith { m.optString(it) } }.orEmpty(),
        )
    }

    // ------------------------------------------------------------------ timetable

    /** Every trip of [r] on [date] (none on days it does not run; Friday-prayer trips dropped). */
    fun runs(r: Route, date: LocalDate): List<Run> {
        val dow = date.dayOfWeek.value
        if (r.frequent) {
            // one planning slot per bus in each band; no Friday-prayer gap (that is the UM shuttle only)
            return r.bandsOn(date).flatMap { b -> (b.from..b.to step b.every).map { t -> Run(r, 0, t, b.every) } }
                .distinctBy { it.start }.sortedBy { it.start }
        }
        if (dow !in r.schedule.days) return emptyList()
        val farIdx = if (r.farStop.isNotEmpty()) r.stops.indexOf(r.farStop) else -1
        return r.schedule.starts
            .filter { t -> !(date.dayOfWeek == DayOfWeek.FRIDAY && r.schedule.fridayBreak?.contains(t) == true) }
            .map { t -> Run(r, if (farIdx > 0 && t <= r.farUntil) farIdx else 0, t) }
    }

    /** One bus leaving a stop: route, the trip, the stop's index in the route, the time. */
    class Departure(val run: Run, val idx: Int, val time: Int)

    /**
     * Buses leaving [stopId] on [date] at or after [afterMin], soonest first. The last stop of a loop is where the
     * trip ends, so it is not a departure (the next trip's first stop is).
     */
    fun departures(d: Data, stopId: String, date: LocalDate, afterMin: Int = 0): List<Departure> {
        val out = ArrayList<Departure>()
        for (r in d.routes) for (run in runs(r, date)) {
            for (i in run.first until r.stops.size - 1) {
                if (r.stops[i] == stopId && run.at(i) >= afterMin) out.add(Departure(run, i, run.at(i)))
            }
        }
        return out.sortedWith(compareBy<Departure>({ it.time }, { it.run.route.id }))
    }

    /**
     * The latest direct ride from [from] to [to] that arrives by [arriveBy] − [ARRIVE_EARLY], or null.
     * On a loop route you may stay on into the next trip (e.g. Faculty of Engineering → UM Central → API on AB)
     * when that trip leaves UM Central within [STAY_ON_MAX_WAIT] minutes.
     */
    fun ride(d: Data, from: String, to: String, date: LocalDate, arriveBy: Int): Ride? {
        if (from == to) return null
        val latest = arriveBy - ARRIVE_EARLY
        var best: Ride? = null
        fun consider(c: Ride) {
            if (c.arrive > latest || c.arrive < c.depart) return
            val b = best
            if (b == null || c.depart > b.depart || (c.depart == b.depart && c.arrive < b.arrive)) best = c
        }
        for (r in d.routes) {
            val rs = runs(r, date)
            for ((k, run) in rs.withIndex()) {
                for (i in run.first until r.stops.size - 1) {
                    if (r.stops[i] != from) continue
                    var found = false
                    for (j in i + 1 until r.stops.size) if (r.stops[j] == to) {
                        consider(Ride(r, i, j, run.at(i), run.at(j) + run.wait, run.wait)); found = true; break
                    }
                    // a frequent loop keeps going round: ride past its first stop into the next lap
                    if (!found && r.frequent && r.loop) {
                        for (j in 1 until i) if (r.stops[j] == to) {
                            consider(Ride(r, i, j, run.at(i), run.end + r.offsets[j] - r.offsets[0] + run.wait, run.wait)); break
                        }
                        continue
                    }
                    // stay on through UM Central into the next trip of the same loop
                    val next = rs.getOrNull(k + 1)
                    if (!found && r.loop && next != null && next.first == 0 && next.start - run.end in 0..STAY_ON_MAX_WAIT) {
                        for (j in 1 until r.stops.size) if (r.stops[j] == to) { consider(Ride(r, i, j, run.at(i), next.at(j))); break }
                    }
                }
            }
        }
        return best
    }

    // ------------------------------------------------------------------ walking

    /** Straight-line distance in metres, or null without coordinates. */
    fun meters(a: Place, b: Place): Int? {
        val la1 = a.lat ?: return null; val lo1 = a.lng ?: return null
        val la2 = b.lat ?: return null; val lo2 = b.lng ?: return null
        val r = 6371000.0
        val dLa = Math.toRadians(la2 - la1)
        val dLo = Math.toRadians(lo2 - lo1)
        val h = sin(dLa / 2) * sin(dLa / 2) + cos(Math.toRadians(la1)) * cos(Math.toRadians(la2)) * sin(dLo / 2) * sin(dLo / 2)
        return (2 * r * asin(sqrt(h))).roundToInt()
    }

    /**
     * The walk along the footpaths in metres, where the walking map knows them (set by [WalkRouter] once it has read
     * them; null in tests and before): a fence or a single gate can make 200 m in a straight line 600 on foot.
     */
    @Volatile var paths: ((Place, Place) -> Int?)? = null
    /** Footpath walks already worked out (the planner asks for the same few many times). */
    private val pathMemo = java.util.concurrent.ConcurrentHashMap<String, Int>()
    /** Walks longer than this in a straight line are not worked out along the paths (no one walks them). */
    private const val PATH_MAX_M = 3000

    /** Forget the footpath walks worked out (the paths were read again). */
    fun clearPaths() = pathMemo.clear()

    /**
     * Walking distance and time: along the footpaths where they are known ([paths]), else the straight line ×
     * [WALK_DETOUR]; at [WALK_M_PER_MIN]. Returns (metres, minutes) or null.
     */
    fun walkEstimate(a: Place, b: Place): Pair<Int, Int>? {
        val m = meters(a, b) ?: return null
        val real = paths?.takeIf { m <= PATH_MAX_M }?.let { f ->
            val key = "${a.lat},${a.lng}>${b.lat},${b.lng}"
            pathMemo[key]?.takeIf { it >= 0 } ?: if (pathMemo[key] == -1) null else (f(a, b).also { pathMemo[key] = it ?: -1 })
        }
        // never shorter than the straight line (a path's snapped ends can cut a corner)
        val walked = real?.let { maxOf(it, m) } ?: (m * WALK_DETOUR).roundToInt()
        return Pair(walked, maxOf(1, Math.ceil(walked / WALK_M_PER_MIN).toInt()))
    }

    /** The stop a place is served by: itself, or the stop set as nearest ("" = none known). */
    fun stopOf(d: Data, p: Place): String = if (p.isStop) p.id else p.near.takeIf { it in d.places } ?: ""

    /**
     * How to get from [from] to [to] to arrive by [arriveBy] on [date]: a bus, or a walk when the places are close,
     * share a stop, no direct bus is in time, or walking lets you leave later than the bus.
     */
    fun plan(d: Data, from: Place, to: Place, date: LocalDate, arriveBy: Int): Plan {
        if (from.id == to.id) return Plan.Here
        val walk = walkEstimate(from, to)
        if (walk != null && walk.first <= WALK_ALWAYS_M) return Plan.Walk(from, to, walk.first, walk.second, false)
        val a = stopOf(d, from)
        val b = stopOf(d, to)
        if (a.isNotEmpty() && a == b) return Plan.Walk(from, to, walk?.first, walk?.second, false)
        val r = (if (a.isNotEmpty() && b.isNotEmpty()) ride(d, a, b, date, arriveBy) else null)
            ?: return Plan.Walk(from, to, walk?.first, walk?.second, true)
        // walking wins when you could leave no earlier than you would have to for the bus
        if (walk != null && arriveBy - ARRIVE_EARLY - walk.second >= r.depart) return Plan.Walk(from, to, walk.first, walk.second, false)
        return Plan.Bus(r, from, to)
    }

    /** When to set off, in minutes after midnight (null when a walk's length is not known). */
    fun leaveAt(p: Plan, arriveBy: Int): Int? = when (p) {
        is Plan.Bus -> p.ride.depart
        is Plan.Walk -> p.minutes?.let { arriveBy - ARRIVE_EARLY - it }
        Plan.Here -> null
    }

    /** The place a course's classes are at, guessed from its code ("WIX1003" → FSKTM), or null. */
    fun guessPlace(d: Data, courseCode: String): Place? {
        val c = courseCode.uppercase()
        val key = d.faculties.keys.filter { c.startsWith(it) }.maxByOrNull { it.length } ?: return null
        return d.places[d.faculties[key]]
    }

    // ------------------------------------------------------------------ journeys (the Shuttle screen's planner)

    /** One part of a journey: a walk or a bus ride, from [start] to [end] (minutes after midnight). */
    sealed class Leg {
        abstract val start: Int
        abstract val end: Int
        /** [meters] is null when a place has no coordinates (then [end] − [start] is a guess). */
        class Walk(val from: Place, val to: Place, val meters: Int?, override val start: Int, override val end: Int) : Leg()
        class Bus(val ride: Ride) : Leg() {
            override val start: Int get() = ride.depart
            override val end: Int get() = ride.arrive
        }
    }

    class Journey(val legs: List<Leg>) {
        val depart: Int get() = legs.first().start
        val arrive: Int get() = legs.last().end
        val buses: List<Leg.Bus> get() = legs.filterIsInstance<Leg.Bus>()
        val walkOnly: Boolean get() = buses.isEmpty()
        /** Same buses at the same times: the same journey. */
        val key: String get() = if (walkOnly) "walk" else buses.joinToString("|") { "${it.ride.route.id}@${it.ride.depart}:${it.ride.fromIdx}-${it.ride.toIdx}" }
    }

    /** Stops within this walk of a place count as places to get on or off. */
    private const val ACCESS_M = 450
    /** A change between two stops this close (UM Central ↔ Perpustakaan UM) is a short walk. */
    private const val CHANGE_M = 250
    /** At least this long between getting off and the next bus. */
    private const val CHANGE_MIN = 2
    /** A walk to a stop that has no coordinates (only "near"): a guess. */
    private const val NEAR_GUESS_MIN = 3
    /** Walking all the way is offered up to this long. */
    private const val WALK_MAX_MIN = 45

    /** The last day's rides, kept: the Shuttle screen plans again at every change and each minute (R5 made the day's
     *  rides about ten times as many, with Rapid KL's routes near UM). */
    private class DayRides(val d: Data, val date: LocalDate, val all: List<Ride>) {
        /** By the stop you get on at, and by the stop you get off at. */
        val byFrom: Map<String, List<Ride>> = all.groupBy { it.route.stops[it.fromIdx] }
        val byTo: Map<String, List<Ride>> = all.groupBy { it.route.stops[it.toIdx] }
        /** By the stop you get on at, soonest first (for the middle bus of a trip with two changes). */
        val byFromSorted: Map<String, List<Ride>> by lazy { byFrom.mapValues { (_, v) -> v.sortedBy { it.depart } } }
    }
    @Volatile private var ridesCache: DayRides? = null

    private fun day(d: Data, date: LocalDate): DayRides {
        ridesCache?.let { if (it.d === d && it.date == date) return it }
        return DayRides(d, date, computeRides(d, date)).also { ridesCache = it }
    }

    /** Every ride on [date]: each trip, from each stop to each later stop (and the loop cases [ride] allows). */
    fun allRides(d: Data, date: LocalDate): List<Ride> = day(d, date).all

    /** A ride between two stops both this far from UM is left out: no trip from or to UM needs it (and it keeps the
     *  day's rides few enough for a phone now that long Rapid KL routes keep all their stops). */
    private const val FAR_M = 5000
    private val UM_CENTRE = Place("", "", false, "", "", 3.121085, 101.653628)

    private fun computeRides(d: Data, date: LocalDate): List<Ride> {
        val far = HashMap<String, Boolean>()
        fun isFar(id: String) = far.getOrPut(id) { d.places[id]?.let { p -> (meters(UM_CENTRE, p) ?: 0) > FAR_M } ?: false }
        val out = ArrayList<Ride>()
        for (r in d.routes) {
            val rs = runs(r, date)
            for ((k, run) in rs.withIndex()) {
                for (i in run.first until r.stops.size - 1) {
                    val reached = HashSet<String>()
                    reached.add(r.stops[i])
                    val farFrom = isFar(r.stops[i])
                    for (j in i + 1 until r.stops.size) if (reached.add(r.stops[j])) {
                        if (farFrom && isFar(r.stops[j])) continue
                        out.add(Ride(r, i, j, run.at(i), run.at(j) + run.wait, run.wait))
                    }
                    if (r.frequent && r.loop) {
                        for (j in 1 until i) if (reached.add(r.stops[j])) {
                            out.add(Ride(r, i, j, run.at(i), run.end + r.offsets[j] - r.offsets[0] + run.wait, run.wait))
                        }
                        continue
                    }
                    val next = rs.getOrNull(k + 1)
                    if (r.loop && next != null && next.first == 0 && next.start - run.end in 0..STAY_ON_MAX_WAIT) {
                        for (j in 1 until r.stops.size) if (reached.add(r.stops[j])) out.add(Ride(r, i, j, run.at(i), next.at(j)))
                    }
                }
            }
        }
        return out.filter { it.arrive >= it.depart }
    }

    /** Stops to get on or off at for [p], with the walking minutes and metres between them (0 for the stop itself). */
    private fun access(d: Data, p: Place): Map<String, Pair<Int, Int?>> {
        val out = HashMap<String, Pair<Int, Int?>>()
        if (p.isStop) out[p.id] = Pair(0, 0)
        else if (p.near in d.places) {
            val s = d.places.getValue(p.near)
            out[p.near] = walkEstimate(p, s)?.let { Pair(it.second, it.first) } ?: Pair(NEAR_GUESS_MIN, null)
        }
        for (s in d.places.values) {
            if (!s.isStop || s.id in out) continue
            if ((meters(p, s) ?: continue) > ACCESS_M * WALK_DETOUR) continue
            val w = walkEstimate(p, s) ?: continue
            if (w.first <= ACCESS_M * WALK_DETOUR) out[s.id] = Pair(w.second, w.first)
        }
        return out
    }

    /** Stops close enough to change buses on foot, with the walking minutes (a stop to itself: 0). */
    private fun changes(d: Data, stop: String): List<Pair<String, Int>> {
        val a = d.places[stop] ?: return listOf(Pair(stop, 0))
        val out = arrayListOf(Pair(stop, 0))
        for (s in d.places.values) {
            if (!s.isStop || s.id == stop) continue
            if ((meters(a, s) ?: continue) > CHANGE_M * WALK_DETOUR) continue
            val w = walkEstimate(a, s) ?: continue
            if (w.first <= CHANGE_M * WALK_DETOUR) out.add(Pair(s.id, w.second))
        }
        return out
    }

    /**
     * Ways from [from] to [to] on [date], at most one change of bus, or two when one is not enough. [arriveBy] false: leave at or after [time],
     * soonest arrival first; true: arrive by [time], latest departure first. Up to [max] journeys, plus walking
     * the whole way when that is under [WALK_MAX_MIN] minutes (or faster than any bus).
     */
    fun journeys(d: Data, from: Place, to: Place, date: LocalDate, time: Int, arriveBy: Boolean, max: Int = 4): List<Journey> {
        if (from.id == to.id) return emptyList()
        val day = day(d, date)
        val onAt = access(d, from)
        val offAt = access(d, to)
        // only rides that start near the origin (first buses), and that end near the destination (second buses)
        val rides = onAt.keys.flatMap { day.byFrom[it].orEmpty() }
        // second buses: only rides that end near the destination, by the stop you get on
        val byBoard = offAt.keys.flatMap { day.byTo[it].orEmpty() }.groupBy { it.route.stops[it.fromIdx] }
        // first buses worth trying: around the asked time (keeps the search small)
        fun near(r: Ride) = if (arriveBy) r.depart in time - 240..time else r.depart in time - 30..time + 240
        val cand = ArrayList<Journey>()
        val changeMemo = HashMap<String, List<Pair<String, Int>>>()

        fun walkLeg(a: Place, b: Place, start: Int, min: Int, m: Int?) = Leg.Walk(a, b, m, start, start + min)
        // the place, then the stop by id
        fun place(id: String) = d.places.getValue(id)
        fun build(r1: Ride, change: Pair<String, Int>?, r2: Ride?, change2: Pair<String, Int>? = null, r3: Ride? = null): Journey {
            val legs = ArrayList<Leg>()
            val a = r1.route.stops[r1.fromIdx]
            val (accMin, accM) = onAt.getValue(a)
            if (a != from.id) legs.add(walkLeg(from, place(a), r1.depart - accMin, accMin, accM))
            legs.add(Leg.Bus(r1))
            val last = r3 ?: r2 ?: r1
            if (r2 != null && change != null) {
                val x = r1.route.stops[r1.toIdx]
                if (change.first != x) legs.add(walkLeg(place(x), place(change.first), r1.arrive, change.second, meters(place(x), place(change.first))))
                legs.add(Leg.Bus(r2))
            }
            if (r2 != null && r3 != null && change2 != null) {
                val y = r2.route.stops[r2.toIdx]
                if (change2.first != y) legs.add(walkLeg(place(y), place(change2.first), r2.arrive, change2.second, meters(place(y), place(change2.first))))
                legs.add(Leg.Bus(r3))
            }
            val b = last.route.stops[last.toIdx]
            val (egMin, egM) = offAt.getValue(b)
            if (b != to.id) legs.add(walkLeg(place(b), to, last.arrive, egMin, egM))
            return Journey(legs)
        }

        val directs = rides.filter { it.route.stops[it.fromIdx] in onAt && it.route.stops[it.toIdx] in offAt }
        for (r in directs) cand.add(build(r, null, null))
        // one change: first bus to x, walk to x' (or stay at x), second bus on to the destination
        for (r1 in rides) {
            if (r1.route.stops[r1.fromIdx] !in onAt || !near(r1)) continue
            val x = r1.route.stops[r1.toIdx]
            if (x in offAt) continue   // that is a direct journey
            for ((x2, w) in changeMemo.getOrPut(x) { changes(d, x) }) {
                val ready = r1.arrive + w + CHANGE_MIN
                // the first second bus you can make (any route but the same one, which would just be staying on)
                val r2 = byBoard[x2].orEmpty()
                    .filter { it.depart >= ready && it.route.id != r1.route.id }
                    .minByOrNull { it.arrive } ?: continue
                cand.add(build(r1, Pair(x2, w), r2))
            }
        }
        // no bus with one change at most: try two (TAZ → UM Central → KK13 → T790 to Mid Valley). Only then, as it
        // looks at many more rides: each first bus, the soonest middle buses after it, then the last bus.
        if (cand.none { !it.walkOnly && (if (arriveBy) it.arrive <= time else it.depart >= time) }) {
            val lastBySorted = byBoard.mapValues { (_, v) -> v.sortedBy { it.depart } }
            fun firstAfter(list: List<Ride>, t: Int): Int {
                var lo = 0; var hi = list.size
                while (lo < hi) { val m = (lo + hi) / 2; if (list[m].depart < t) lo = m + 1 else hi = m }
                return lo
            }
            for (r1 in rides) {
                if (!near(r1)) continue
                val x = r1.route.stops[r1.toIdx]
                if (x in offAt) continue
                for ((x2, w1) in changeMemo.getOrPut(x) { changes(d, x) }) {
                    val mids = day.byFromSorted[x2] ?: continue
                    val ready1 = r1.arrive + w1 + CHANGE_MIN
                    var seen = 0
                    var best: Journey? = null
                    for (k in firstAfter(mids, ready1) until mids.size) {
                        val r2 = mids[k]
                        if (r2.depart - ready1 > 60 || ++seen > 60) break
                        if (r2.route.id == r1.route.id) continue
                        val y = r2.route.stops[r2.toIdx]
                        if (y in offAt) continue
                        for ((y2, w2) in changeMemo.getOrPut(y) { changes(d, y) }) {
                            val lasts = lastBySorted[y2] ?: continue
                            val ready2 = r2.arrive + w2 + CHANGE_MIN
                            var r3: Ride? = null
                            for (m in firstAfter(lasts, ready2) until minOf(lasts.size, firstAfter(lasts, ready2) + 40)) {
                                val c = lasts[m]
                                if (c.route.id == r2.route.id || c.route.id == r1.route.id) continue
                                if (r3 == null || c.arrive < r3.arrive) r3 = c
                            }
                            if (r3 == null) continue
                            val j = build(r1, Pair(x2, w1), r2, Pair(y2, w2), r3)
                            if (best == null || j.arrive < best.arrive) best = j
                        }
                    }
                    best?.let { cand.add(it) }
                }
            }
        }
        val inTime = cand.filter { if (arriveBy) it.arrive <= time else it.depart >= time }
        // drop journeys another one beats: leaves no earlier and arrives no later, with no more buses
        val kept = inTime.filter { j ->
            inTime.none { o -> o !== j && o.depart >= j.depart && o.arrive <= j.arrive && o.buses.size <= j.buses.size &&
                (o.depart > j.depart || o.arrive < j.arrive || o.buses.size < j.buses.size) }
        }.distinctBy { it.key }
            // the same bus trips, boarded or left at a neighbouring stop: keep the one with the least walking
            .sortedWith(compareBy<Journey> { j -> j.legs.filterIsInstance<Leg.Walk>().sumOf { it.end - it.start } }.thenBy { it.arrive })
            .distinctBy { j -> j.buses.joinToString("|") { it.ride.trip } }
        var out = kept.sortedWith(order(arriveBy)).take(max)

        val w = walkEstimate(from, to)
        if (w != null) {
            val start = if (arriveBy) time - w.second else time
            val walk = Journey(listOf(Leg.Walk(from, to, w.first, start, start + w.second)))
            val beatsBuses = out.isEmpty() || (if (arriveBy) walk.depart >= out.first().depart else walk.arrive <= out.first().arrive)
            if (w.second <= WALK_MAX_MIN || beatsBuses) out = withWalk(out, walk, arriveBy)
        }
        // no option that takes far longer than the quickest way (a 92-minute bus trip beside a 22-minute walk)
        val best = out.minOfOrNull { it.arrive - it.depart } ?: return out
        return out.filter { it.arrive - it.depart <= minOf(best * 2, best + 45).coerceAtLeast(best + 10) }
    }

    /** Trips in the order they are listed: by arrival (leave at / now), or latest departure first (arrive by). */
    private fun order(arriveBy: Boolean): Comparator<Journey> =
        if (arriveBy) compareByDescending<Journey> { it.depart }.thenBy { it.arrive }
        else compareBy<Journey> { it.arrive }.thenByDescending { it.depart }

    /** The walk sorted in among the buses, not always last (Q6); on a tie it goes first. */
    fun withWalk(buses: List<Journey>, walk: Journey, arriveBy: Boolean): List<Journey> {
        // before the first trip it beats or ties: arrives no later (leave at), or leaves no earlier (arrive by)
        val at = buses.indexOfFirst { b -> if (arriveBy) walk.depart >= b.depart else walk.arrive <= b.arrive }
        return if (at < 0) buses + walk else buses.take(at) + walk + buses.drop(at)
    }

    /** Google Maps directions ([mode] "walking" or "transit"): by coordinates when both places have them, else by name. */
    fun mapsUrl(from: Place, to: Place, mode: String = "walking"): String {
        fun pt(p: Place) = if (p.lat != null && p.lng != null) "${p.lat},${p.lng}" else java.net.URLEncoder.encode(p.query, "UTF-8")
        return "https://www.google.com/maps/dir/?api=1&origin=${pt(from)}&destination=${pt(to)}&travelmode=$mode"
    }
}
