package my.spectrum.notify

import android.content.Context
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.time.LocalDate
import java.time.LocalDateTime

/** What the header's scene shows of the weather. */
enum class Sky { CLEAR, CLOUDY, RAIN, STORM }

/**
 * Rain forecast for UM, for the umbrella reminder (morning summary, its own notification, leave-by alert).
 * From Open-Meteo (free, no account; data CC BY 4.0, credited wherever it is shown). Fetched by the background
 * check at most every 2 hours and kept, so alarms work offline; older than 12 hours counts as unknown.
 */
object Weather {
    private const val URL_S = "https://api.open-meteo.com/v1/forecast?latitude=3.1209&longitude=101.6538" +
        "&hourly=precipitation_probability,temperature_2m,weather_code,precipitation&timezone=Asia%2FKuala_Lumpur&forecast_days=2"
    /** Rain counts from this chance (%) on. */
    const val RAIN_PCT = 60
    /** Credit (required by the data licence) and disclaimer, under every rain message. */
    const val CREDIT = "Forecast by Open-Meteo.com (CC BY 4.0). A forecast, not a promise: it can be wrong."
    private const val REFRESH_MS = 2 * 3600_000L
    private const val STALE_MS = 12 * 3600_000L
    /** Raised when the request asks for more, so a kept forecast from before it is fetched again once. */
    private const val REQUEST = 2

    private fun sp(ctx: Context) = ctx.getSharedPreferences("weather", Context.MODE_PRIVATE)

    /** Downloads the forecast when the kept one is over 2 hours old. Quiet on failure (the kept one stays). */
    fun refresh(ctx: Context) {
        val sp = sp(ctx)
        val now = System.currentTimeMillis()
        if (!wantsFetch(sp.getInt("v", 0), sp.getLong("at", 0L), now)) return
        try {
            val conn = URL(URL_S).openConnection() as HttpURLConnection
            val text = try {
                conn.connectTimeout = 15000
                conn.readTimeout = 20000
                if (conn.responseCode !in 200..299) return
                conn.inputStream.bufferedReader().use { it.readText() }
            } finally {
                conn.disconnect()
            }
            if (JSONObject(text).optJSONObject("hourly")?.optJSONArray("time") == null) return
            sp.edit().putString("json", text).putLong("at", now).putInt("v", REQUEST).apply()
        } catch (_: Exception) {
        }
    }

    internal fun wantsFetch(version: Int, at: Long, now: Long): Boolean = now - at >= REFRESH_MS || version < REQUEST

    /** What the header shows of the hour [now]; CLEAR when unknown or too old. Reads the kept forecast only. */
    fun sky(ctx: Context, now: LocalDateTime = LocalDateTime.now(java.time.ZoneId.of("Asia/Kuala_Lumpur"))): Sky {
        val date = now.toLocalDate()
        val code = series(ctx, date, "weather_code")[now.hour] ?: return Sky.CLEAR
        // precipitation is the sum of the hour before its time stamp, so this hour's is under the next one; unrounded: 0.2 mm counts
        val next = now.plusHours(1)
        return skyOf(code, value(ctx, next.toLocalDate(), next.hour, "precipitation"))
    }

    /** WMO weather code and the hour's precipitation (mm) to the sky; never wetter than the forecast says. */
    internal fun skyOf(code: Int, mm: Double): Sky = when {
        code in 95..99 -> Sky.STORM
        code in 51..82 || mm >= 0.2 -> Sky.RAIN
        code == 2 || code == 3 || code == 45 || code == 48 -> Sky.CLOUDY
        else -> Sky.CLEAR
    }

    private fun value(ctx: Context, date: LocalDate, hour: Int, field: String): Double = try {
        val h = JSONObject(sp(ctx).getString("json", "{}") ?: "{}").optJSONObject("hourly")
        val at = "%sT%02d:00".format(java.util.Locale.US, date, hour)
        val times = h?.optJSONArray("time")
        val i = (0 until (times?.length() ?: 0)).firstOrNull { times!!.optString(it) == at }
        if (i == null) 0.0 else h!!.optJSONArray(field)?.optDouble(i, 0.0) ?: 0.0
    } catch (_: Exception) { 0.0 }

    /** Chance of rain (%) per hour of [date] (hour 0–23 -> %); empty when unknown or too old. */
    private fun hourly(ctx: Context, date: LocalDate): Map<Int, Int> = series(ctx, date, "precipitation_probability")

    /** Temperature (°C, rounded) per hour of [date]; empty when unknown, too old, or kept from before temperatures were asked for. */
    fun temps(ctx: Context, date: LocalDate): Map<Int, Int> = series(ctx, date, "temperature_2m")

    /** Oli: "Rain likely 2 – 5 pm (up to 70%)" or "No rain expected", from [fromHour] to the end of [date]; null when unknown. */
    fun rainLine(ctx: Context, date: LocalDate, fromHour: Int): String? {
        val h = hourly(ctx, date).filterKeys { it >= fromHour }
        if (h.isEmpty()) return null
        return rainBetween(ctx, date, fromHour * 60, 24 * 60)?.line()
            ?: "No rain expected (the chance stays under $RAIN_PCT%, highest ${h.values.max()}%)"
    }

    private fun series(ctx: Context, date: LocalDate, field: String): Map<Int, Int> {
        val sp = sp(ctx)
        if (System.currentTimeMillis() - sp.getLong("at", 0L) > STALE_MS) return emptyMap()
        return try {
            val h = JSONObject(sp.getString("json", "{}") ?: "{}").optJSONObject("hourly") ?: return emptyMap()
            val times = h.optJSONArray("time") ?: return emptyMap()
            val pct = h.optJSONArray(field) ?: return emptyMap()
            val out = HashMap<Int, Int>()
            for (i in 0 until times.length()) {
                if (pct.isNull(i)) continue
                val t = LocalDateTime.parse(times.optString(i))   // "2026-10-30T14:00", already Malaysian time
                if (t.toLocalDate() == date) out[t.hour] = Math.round(pct.optDouble(i)).toInt()
            }
            out
        } catch (_: Exception) { emptyMap() }
    }

    /** Is there a forecast to go by for [date]? */
    fun known(ctx: Context, date: LocalDate): Boolean = hourly(ctx, date).isNotEmpty()

    /** A rainy stretch: [fromHour] to [toHour] (exclusive), highest chance [pct]. */
    class Rain(val fromHour: Int, val toHour: Int, val pct: Int) {
        /** "Rain likely 2 – 5 pm (up to 70%)" */
        fun line(): String = "Rain likely ${span()} (up to $pct%)"

        private fun span(): String {
            fun h12(h: Int) = (h % 12).let { if (it == 0) 12 else it }
            fun ap(h: Int) = if (h % 24 < 12) "am" else "pm"
            val a = fromHour
            val b = toHour
            return if (ap(a) == ap(b)) "${h12(a)} – ${h12(b)} ${ap(b)}" else "${h12(a)} ${ap(a)} – ${h12(b)} ${ap(b)}"
        }
    }

    /** The hours from [fromMin] to [toMin] (minutes of [date]) with a rain chance of [RAIN_PCT]% or more, or null. */
    fun rainBetween(ctx: Context, date: LocalDate, fromMin: Int, toMin: Int): Rain? {
        val h = hourly(ctx, date)
        if (h.isEmpty() || toMin <= fromMin) return null
        val hours = (fromMin.coerceAtLeast(0) / 60..(toMin.coerceAtMost(24 * 60) - 1) / 60).filter { (h[it] ?: 0) >= RAIN_PCT }
        if (hours.isEmpty()) return null
        return Rain(hours.first(), hours.last() + 1, hours.maxOf { h[it] ?: 0 })
    }
}
