package my.spectrum.notify

import org.json.JSONArray
import org.json.JSONObject

/**
 * The hand-kept train lists that bus.json's feeds do not give (no Android parts, so it can be checked on its own):
 * - assets/transit_links.json: where you can change between two stations, inside the gates ("interchange") or out
 *   and a walk ("connecting"), read off the official Klang Valley transit map;
 * - assets/transit_platforms.json: platforms, only those checked at the station (none yet: the steps then give
 *   the direction only);
 * - assets/transit_fares.json: one entry per paid stretch. Fares are on hold (16 Dec 2026), so it ships empty and
 *   no fare is shown anywhere; filling it switches the fare row on by itself.
 */
class Transit(
    val links: List<Link> = emptyList(),
    val platforms: List<Platform> = emptyList(),
    val fares: List<FareLeg> = emptyList(),
    /** Where the fares came from ("myrapid fare table, data as at 6 Jun 2026"). */
    val fareSource: String = "",
) {
    /** A change between [a] and [b]: [inside] = an interchange inside the gates; otherwise go out and walk ([via] "through NU Sentral"). */
    class Link(val a: String, val b: String, val inside: Boolean, val walk: Int, val via: String) {
        fun other(id: String): String = if (id == a) b else a
    }

    /** The platform for trains on line [line] (a route id, "KJL") towards [towards] at [station]; [checked] = when Ys checked it. */
    class Platform(val station: String, val line: String, val towards: String, val platform: String, val checked: String)

    /**
     * One paid stretch, from station [from] to station [to] (either way round), in sen. null = not known; [concession]
     * and [student] only from an official table or a PULSE check, never worked out as half.
     */
    class FareLeg(
        val from: String, val to: String, val operator: String,
        val tng: Int?, val concession: Int?, val ticket: Int?, val student: Int?,
        val checked: String, val source: String,
    )

    private val linksBy: Map<String, List<Link>> by lazy {
        val m = HashMap<String, MutableList<Link>>()
        for (l in links) { m.getOrPut(l.a) { ArrayList() }.add(l); m.getOrPut(l.b) { ArrayList() }.add(l) }
        m
    }
    private val faresBy: Map<String, FareLeg> by lazy {
        val m = HashMap<String, FareLeg>()
        for (f in fares) { m["${f.from}|${f.to}"] = f; m.putIfAbsent("${f.to}|${f.from}", f) }
        m
    }

    fun linksOf(id: String): List<Link> = linksBy[id].orEmpty()
    fun link(a: String, b: String): Link? = linksOf(a).firstOrNull { it.other(a) == b }

    /** The checked platform, or null (then only the direction is shown). */
    fun platform(station: String, line: String, towards: String): String? = platforms.firstOrNull {
        it.station == station && it.line == line && it.towards.equals(towards, ignoreCase = true) && it.checked.isNotEmpty() && it.platform.isNotEmpty()
    }?.platform

    /** Fares are switched on once the list has any entry. */
    val faresOn: Boolean get() = fares.isNotEmpty()
    fun fare(from: String, to: String): FareLeg? = faresBy["$from|$to"]

    companion object {
        val NONE = Transit()

        private fun intOrNull(o: JSONObject, k: String): Int? = if (o.has(k) && !o.isNull(k)) o.optInt(k) else null

        /** The three files' text (any may be null or broken: that part is then empty). */
        fun parse(links: String?, platforms: String?, fares: String?): Transit {
            fun arr(text: String?, key: String): Pair<JSONObject?, JSONArray> {
                if (text == null) return Pair(null, JSONArray())
                return try {
                    val o = JSONObject(text)
                    Pair(o, o.optJSONArray(key) ?: JSONArray())
                } catch (_: Exception) { Pair(null, JSONArray()) }
            }
            val (_, la) = arr(links, "links")
            val ls = (0 until la.length()).mapNotNull { la.optJSONObject(it) }.mapNotNull { o ->
                val a = o.optString("a"); val b = o.optString("b")
                if (a.isEmpty() || b.isEmpty() || a == b) null
                else Link(a, b, o.optString("type") == "interchange", o.optInt("walk", 1).coerceAtLeast(1), o.optString("via", ""))
            }
            val (_, pa) = arr(platforms, "platforms")
            val ps = (0 until pa.length()).mapNotNull { pa.optJSONObject(it) }.map { o ->
                Platform(o.optString("station"), o.optString("line"), o.optString("towards"), o.optString("platform"), o.optString("checked"))
            }
            val (fo, fa) = arr(fares, "legs")
            val fs = (0 until fa.length()).mapNotNull { fa.optJSONObject(it) }.mapNotNull { o ->
                val from = o.optString("from"); val to = o.optString("to")
                if (from.isEmpty() || to.isEmpty()) null
                else FareLeg(from, to, o.optString("operator"), intOrNull(o, "tng"), intOrNull(o, "concession"), intOrNull(o, "ticket"),
                    intOrNull(o, "student"), o.optString("checked"), o.optString("source", fo?.optString("source") ?: ""))
            }
            return Transit(ls, ps, fs, fo?.optString("source").orEmpty())
        }
    }
}
