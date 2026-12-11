package my.spectrum.notify

import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.Locale

/**
 * Any place, searched as you type (R9): OpenStreetMap's Photon (made for type-ahead; free, no key), nearest to UM
 * first, inside Malaysia; then a photo and a line about it from Wikipedia when the place has an article. No account
 * or key, and nothing but the typed words and a point are sent. Calls are made off the main thread by the caller.
 */
object PlaceSearch {
    /** One place found: its name, what it is ("Shopping mall"), where ("Seputeh, Kuala Lumpur"), its point. */
    class Found(val name: String, val kind: String, val area: String, val lat: Double, val lng: Double, val osmKey: String = "", val osmValue: String = "") {
        /** "Shopping mall · Seputeh, Kuala Lumpur" */
        val detail: String get() = listOf(kind, area).filter { it.isNotEmpty() }.joinToString(" · ")
    }

    /** What Wikipedia says about a place: a short text, a description, a photo address. */
    class About(val title: String, val text: String, val description: String, val photo: String?)

    private const val PHOTON = "https://photon.komoot.io/api/"
    /** Around UM, so nearer places come first; and Malaysia's box, so a "Mid Valley" elsewhere does not. */
    private const val UM_LAT = 3.1205
    private const val UM_LNG = 101.6555
    private const val BBOX = "99.5,0.8,119.5,7.5"

    /** The app's name and version only, as the services ask: never who is using it. */
    @Volatile var version = ""
    private val agent: String get() = "SpectrumNotify/${version.ifEmpty { "1" }} (Android app)"

    private fun get(url: String): String? = try {
        val c = URL(url).openConnection() as HttpURLConnection
        try {
            c.connectTimeout = 8000; c.readTimeout = 10000
            c.setRequestProperty("User-Agent", agent)
            c.setRequestProperty("Accept-Language", "en")
            if (c.responseCode in 200..299) c.inputStream.bufferedReader().use { it.readText() } else null
        } finally { c.disconnect() }
    } catch (_: Exception) { null }

    private fun enc(s: String) = URLEncoder.encode(s, "UTF-8")

    /** Words for OpenStreetMap's kinds of place, as a student would say them. */
    internal fun kindWord(key: String, value: String): String = when {
        value == "mall" -> "Shopping mall"
        key == "railway" && value in setOf("station", "halt", "stop") -> "Train station"
        key == "public_transport" && value == "station" -> "Station"
        value == "bus_stop" || value == "platform" -> "Bus stop"
        value == "bus_station" -> "Bus station"
        value in setOf("university", "college") -> value.replaceFirstChar { it.uppercase() }
        value == "hospital" -> "Hospital"
        value in setOf("restaurant", "fast_food", "cafe", "food_court") -> when (value) { "fast_food" -> "Fast food"; "food_court" -> "Food court"; else -> value.replaceFirstChar { it.uppercase() } }
        value == "supermarket" -> "Supermarket"
        value == "convenience" -> "Convenience shop"
        value == "place_of_worship" -> "Place of worship"
        key == "building" || value == "yes" -> "Building"
        key == "highway" -> "Road"
        key == "place" -> value.replaceFirstChar { it.uppercase() }
        key == "landuse" -> "Area"
        key == "amenity" || key == "shop" || key == "tourism" || key == "leisure" -> value.replace('_', ' ').replaceFirstChar { it.uppercase() }
        else -> ""
    }

    /** Photon's answer, read: names only (an unnamed road or house is left out), nearest first as Photon ranks them. */
    internal fun parsePhoton(json: String): List<Found> {
        val fs = JSONObject(json).optJSONArray("features") ?: return emptyList()
        val out = ArrayList<Found>()
        for (i in 0 until fs.length()) {
            val f = fs.optJSONObject(i) ?: continue
            val p = f.optJSONObject("properties") ?: continue
            val c = f.optJSONObject("geometry")?.optJSONArray("coordinates") ?: continue
            val name = p.optString("name").trim()
            if (name.isEmpty()) continue
            val area = listOf(p.optString("district"), p.optString("city"), p.optString("state").takeIf { s -> p.optString("city").isEmpty() })
                .filterNotNull().map { it.trim() }.filter { it.isNotEmpty() && it != name }.distinct().take(2).joinToString(", ")
            out.add(Found(name, kindWord(p.optString("osm_key"), p.optString("osm_value")), area, c.optDouble(1), c.optDouble(0),
                p.optString("osm_key"), p.optString("osm_value")))
        }
        // the same name at nearly the same point (a mall and its building) once
        return out.distinctBy { "${it.name.lowercase(Locale.ROOT)}@${(it.lat * 500).toInt()},${(it.lng * 500).toInt()}" }
    }

    /** Places matching [q], or null when the search could not be reached (the caller then asks the phone). */
    fun search(q: String, limit: Int = 8): List<Found>? {
        val body = get("$PHOTON?q=${enc(q)}&lat=$UM_LAT&lon=$UM_LNG&limit=$limit&lang=en&bbox=$BBOX") ?: return null
        return try { parsePhoton(body) } catch (_: Exception) { null }
    }

    private val aboutCache = HashMap<String, About?>()

    /**
     * Wikipedia's text and photo for a place: the article of the same name when it lies within 3 km, else the nearest
     * article (within 400 m) whose title shares a word with the name. Null when there is none, or Wikipedia is busy.
     */
    fun about(name: String, lat: Double, lng: Double): About? {
        val key = "$name@${"%.3f".format(lat)},${"%.3f".format(lng)}"
        synchronized(aboutCache) { if (key in aboutCache) return aboutCache[key] }
        fun summary(title: String): Pair<About, Pair<Double, Double>?>? {
            val j = get("https://en.wikipedia.org/api/rest_v1/page/summary/${enc(title.replace(' ', '_'))}")?.let { JSONObject(it) } ?: return null
            if (j.optString("type") != "standard") return null
            val co = j.optJSONObject("coordinates")?.let { Pair(it.optDouble("lat"), it.optDouble("lon")) }
            return Pair(About(j.optString("title"), j.optString("extract"), j.optString("description"),
                j.optJSONObject("thumbnail")?.optString("source")?.takeIf { it.startsWith("https://upload.wikimedia.org/") }), co)
        }
        fun km(a: Pair<Double, Double>) = MyPlaces.metersBetween(lat, lng, a.first, a.second) / 1000.0
        var found: About? = summary(name)?.takeIf { (_, co) -> co != null && km(co) <= 3.0 }?.first
        if (found == null) {
            val words = name.lowercase(Locale.ROOT).split(Regex("[^a-z0-9]+")).filter { it.length >= 4 }.toSet()
            val near = get("https://en.wikipedia.org/w/api.php?action=query&format=json&list=geosearch&gscoord=$lat%7C$lng&gsradius=400&gslimit=10")
                ?.let { JSONObject(it).optJSONObject("query")?.optJSONArray("geosearch") }
            val title = near?.let { a -> (0 until a.length()).map { a.optJSONObject(it).optString("title") } }
                ?.firstOrNull { t -> t.lowercase(Locale.ROOT).split(Regex("[^a-z0-9]+")).any { it in words } }
            found = title?.let { summary(it)?.first }
        }
        synchronized(aboutCache) { aboutCache[key] = found }
        return found
    }

    /** A photo's bytes (Wikimedia only), for the confirm card. */
    fun photo(url: String): ByteArray? = try {
        if (!url.startsWith("https://upload.wikimedia.org/")) null
        else (URL(url).openConnection() as HttpURLConnection).run {
            try { connectTimeout = 8000; readTimeout = 15000; setRequestProperty("User-Agent", agent)
                if (responseCode in 200..299) inputStream.use { it.readBytes() } else null } finally { disconnect() }
        }
    } catch (_: Exception) { null }
}
