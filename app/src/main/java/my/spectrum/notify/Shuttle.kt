package my.spectrum.notify

import android.content.Context
import android.content.SharedPreferences
import java.net.HttpURLConnection
import java.net.URL
import java.time.LocalDate
import java.util.Locale

/**
 * The UM shuttle in the app: loads assets/bus.json (or a newer copy downloaded from the repo, like Catalog), keeps
 * your home stop and leave-by setting, and works out how you get to a class. The timetable maths is in
 * [ShuttleModel], which has no Android parts.
 */
object Shuttle {
    /** Where a refreshed bus.json is downloaded from: editing the file in the repo updates every installed app. */
    private const val REMOTE_URL = "https://raw.githubusercontent.com/Ystan35/SpectrumNotify/main/app/src/main/assets/bus.json"

    private lateinit var sp: SharedPreferences
    @Volatile private var cache: ShuttleModel.Data? = null
    /** The timetable without your places, with the downloaded text it was chosen over (null = none downloaded). */
    private var read: Pair<String?, ShuttleModel.Data>? = null

    private fun prefs(ctx: Context): SharedPreferences {
        if (!::sp.isInitialized) sp = ctx.applicationContext.getSharedPreferences("shuttle", Context.MODE_PRIVATE)
        return sp
    }

    fun data(ctx: Context): ShuttleModel.Data {
        cache?.let { return it }
        synchronized(this) {
            cache?.let { return it }
            val app = ctx.applicationContext
            val text = prefs(app).getString("json", null)
            // parsed once: saving or deleting a place of yours only adds the places again
            val d = read?.takeIf { it.first == text }?.second ?: load(app, text).also { read = Pair(text, it) }
            return withMine(app, d).also { cache = it }
        }
    }

    /** The downloaded copy [text] wins when it is not older than the app's own; a broken one counts as none. */
    private fun load(app: Context, text: String?): ShuttleModel.Data {
        val transit = transit(app)
        fun bundled() = ShuttleModel.parse(app.assets.open("bus.json").bufferedReader().use { it.readText() }, transit)
        val stored = text?.let { s ->
            try { ShuttleModel.parse(s, transit).takeIf { it.routes.isNotEmpty() } } catch (_: Exception) { null }
        } ?: return bundled()
        // the app's own file is read whole only when it is the newer one (or does not start with its date)
        val date = bundledDate(app)
        if (date != null) return if (stored.generatedAt >= date) stored else bundled()
        return bundled().let { if (stored.generatedAt >= it.generatedAt) stored else it }
    }

    /** generatedAt of assets/bus.json from its first line, without reading 375 KB; null when it is not the first key. */
    private fun bundledDate(app: Context): String? {
        val head = CharArray(100)
        val n = app.assets.open("bus.json").bufferedReader().use { it.read(head) }
        return BUNDLED_DATE.find(String(head, 0, maxOf(n, 0)))?.groupValues?.get(1)
    }
    private val BUNDLED_DATE = Regex("""^\s*\{\s*"generatedAt"\s*:\s*"([^"\\]*)"""")

    /** [d] plus the places you added yourself ([MyPlaces]). */
    private fun withMine(ctx: Context, d: ShuttleModel.Data): ShuttleModel.Data {
        val mine = MyPlaces.places(ctx, d.places.values)
        if (mine.isEmpty()) return d
        return d.with(places = d.places + mine.associateBy { it.id })
    }

    /** The train changes, platforms and fares kept by hand (assets/transit_*.json); a missing or broken file is left out. */
    private fun transit(app: Context): Transit {
        fun read(name: String): String? = try { app.assets.open(name).bufferedReader().use { it.readText() } } catch (_: Exception) { null }
        return Transit.parse(read("transit_links.json"), read("transit_platforms.json"), read("transit_fares.json"))
    }

    /** Your places changed: the next [data] reloads them. */
    fun invalidate() { synchronized(this) { cache = null } }

    /** Downloads the current bus.json and keeps it when newer. Called from the background check; failures are quiet. */
    fun refresh(ctx: Context, url: String = REMOTE_URL) {
        if (!enabled(ctx)) return
        try {
            val conn = URL(url).openConnection() as HttpURLConnection
            var etag: String? = null
            val text: String = try {
                conn.connectTimeout = 15000
                conn.readTimeout = 30000
                prefs(ctx).getString("etag", null)?.let { conn.setRequestProperty("If-None-Match", it) }
                // also leaves on 304: the file is the one already read
                if (conn.responseCode !in 200..299) return
                etag = conn.getHeaderField("ETag")
                conn.inputStream.bufferedReader().use { it.readText() }
            } finally {
                conn.disconnect()
            }
            val now = data(ctx)
            val fresh = ShuttleModel.parse(text, now.transit)
            if (fresh.routes.isEmpty()) return
            // saved only for a reply that parsed, newer or not; a reply without one clears it
            val edit = prefs(ctx).edit().putString("etag", etag)
            if (fresh.generatedAt <= now.generatedAt) return edit.apply()
            edit.putString("json", text).apply()
            synchronized(this) { read = Pair(text, fresh); cache = withMine(ctx, fresh) }
        } catch (_: Exception) {
        }
    }

    // ------------------------------------------------------------------ your settings

    /** Where your day starts (usually your residential college's stop); "" = not set. */
    /** Your home stop; one saved before its Rapid KL stop was merged into a UM stop is read as that stop. */
    fun homeId(ctx: Context): String = (prefs(ctx).getString("home", "") ?: "").let { if (it.isEmpty()) it else data(ctx).resolve(it) }
    fun setHomeId(ctx: Context, id: String) = prefs(ctx).edit().putString("home", id).apply()

    /** Minutes before you must set off that the leave-by alert comes; 0 = off. */
    /** Off for anyone not at UM: no shuttle on Home, no leave-by alerts, no shuttle downloads, gone from the toolbox. */
    fun enabled(ctx: Context): Boolean = prefs(ctx).getBoolean("on", Prefs.isUm(ctx))
    fun setEnabled(ctx: Context, on: Boolean) = prefs(ctx).edit().putBoolean("on", on).apply()

    fun leadMin(ctx: Context): Int = if (enabled(ctx)) prefs(ctx).getInt("lead", 10) else 0
    fun setLeadMin(ctx: Context, m: Int) = prefs(ctx).edit().putInt("lead", m).apply()

    /** Your last trips planned on the Shuttle screen, newest first, as (from id, to id). */
    fun recentTrips(ctx: Context): List<Pair<String, String>> =
        (prefs(ctx).getString("recent", "") ?: "").split(";").mapNotNull { t ->
            t.split(">").takeIf { it.size == 2 && it[0].isNotEmpty() && it[1].isNotEmpty() }?.let { Pair(data(ctx).resolve(it[0]), data(ctx).resolve(it[1])) }
        }

    fun addRecentTrip(ctx: Context, from: String, to: String) {
        val list = (listOf(Pair(from, to)) + recentTrips(ctx).filter { it != Pair(from, to) }).take(3)
        prefs(ctx).edit().putString("recent", list.joinToString(";") { "${it.first}>${it.second}" }).apply()
    }

    /** The place a course's classes are at: your choice in the class editor, else the guess from its code. */
    fun placeFor(ctx: Context, course: String): ShuttleModel.Place? {
        val d = data(ctx)
        Timetable.busStop(ctx, course).takeIf { it.isNotEmpty() }?.let { id -> d.places[id]?.let { return it } }
        return ShuttleModel.guessPlace(d, course)
    }

    /** Places sorted for pickers: stops on campus first, then the rest, by name. */
    fun placesForPicker(ctx: Context): List<ShuttleModel.Place> {
        val d = data(ctx)
        // sorted once for each load of the data (every picker and every key in Where to? asks)
        picker?.let { if (it.first === d) return it.second }
        return d.places.values.sortedBy { it.name.lowercase(Locale.ROOT) }.also { picker = Pair(d, it) }
    }
    @Volatile private var picker: Pair<ShuttleModel.Data, List<ShuttleModel.Place>>? = null

    // ------------------------------------------------------------------ your trip to a class

    /** How to get to one class: where from, where to, and by bus or on foot. */
    class TripInfo(val plan: ShuttleModel.Plan, val from: ShuttleModel.Place, val to: ShuttleModel.Place,
                   val date: LocalDate, val arriveBy: Int) {
        /** When to set off (minutes after midnight), or null when not known. */
        val leaveAt: Int? get() = ShuttleModel.leaveAt(plan, arriveBy)
    }

    /**
     * Your trip to [course]'s class starting at [startMin] on [date]: from the previous class that day (when it
     * ends at most 3 hours before), else from your home stop. Null when there is nothing to plan: an online, recorded or cancelled class,
     * no teaching that day, the place of either end is not known, or no home stop is set for the first class.
     */
    fun tripFor(ctx: Context, course: String, date: LocalDate, startMin: Int): TripInfo? {
        if (!enabled(ctx)) return null
        val ts = date.atStartOfDay(zone()).toEpochSecond() + startMin * 60L
        if (Timetable.venueAt(ctx, course, ts).let { it == "Online" || Timetable.away(it) }) return null
        if (!AcademicCalendar.inTeaching(ctx, date)) return null
        val d = data(ctx)
        val to = placeFor(ctx, course) ?: return null
        val sem = AcademicCalendar.labelFor(ctx, date)
        val prev = Timetable.on(Timetable.all(ctx, sem), date)
            .filter { it.end <= startMin && startMin - it.end <= 180 && !it.course.equals(course, true) }
            // you were not there for a class that was not in a room
            .filter { s -> Timetable.venueOf(ctx, s, date).let { it != "Online" && !Timetable.away(it) } }
            .maxByOrNull { it.end }
        val from = prev?.let { placeFor(ctx, it.course) }
            ?: d.places[homeId(ctx)]
            ?: return null
        return TripInfo(ShuttleModel.plan(d, from, to, date, startMin), from, to, date, startMin)
    }

    /** One line for Home, e.g. "🚌 AB 9:31 Za'ba RC → Faculty of Engineering, ~9:44", or null. */
    fun line(ctx: Context, t: TripInfo): String? = when (val p = t.plan) {
        is ShuttleModel.Plan.Bus -> {
            val r = p.ride
            val from = stopName(ctx, r.route.stops[r.fromIdx])
            val to = stopName(ctx, r.route.stops[r.toIdx])
            // a Rapid bus has no fixed time: say how often it comes and when to be at the stop (longest wait counted)
            if (r.route.frequent) "🚌 ${r.route.label} (every ~${r.wait} min) from $from → $to · be at the stop by ${ShuttleModel.fmt(r.depart)}" +
                (if (p.to.id != r.route.stops[r.toIdx]) ", then walk to ${p.to.name}" else "")
            else "🚌 ${r.route.label} ${ShuttleModel.fmt(r.depart)} from $from → $to, ~${ShuttleModel.fmt(r.arrive)}" +
                (if (p.to.id != r.route.stops[r.toIdx]) ", then walk to ${p.to.name}" else "")
        }
        is ShuttleModel.Plan.Walk ->
            "🚶 Walk to ${p.to.name}" +
                (p.minutes?.let { " (~$it min" + (p.meters?.let { m -> ", $m m" } ?: "") + "), leave by ${ShuttleModel.fmt(t.arriveBy - ShuttleModel.ARRIVE_EARLY - it)}" } ?: "") +
                (if (p.noBus) " · no direct bus in time" else "")
        ShuttleModel.Plan.Here -> null
    }

    fun stopName(ctx: Context, id: String): String = data(ctx).places[id]?.name ?: id

    /** Where tapping the line goes: walking directions in Maps for a walk, else null (open the Shuttle screen). */
    fun walkUrl(t: TripInfo): String? = (t.plan as? ShuttleModel.Plan.Walk)?.let {
        ShuttleModel.mapsUrl(it.from, it.to, if ((it.minutes ?: 0) > 45) "transit" else "walking")   // a long walk: public transport instead
    }
}
