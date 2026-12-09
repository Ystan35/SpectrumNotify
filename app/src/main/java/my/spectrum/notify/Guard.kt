package my.spectrum.notify

import android.content.Context
import android.util.Log
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * Background entry points (alarms, boot, the background check, widgets, push) run each step through [step]: a step
 * that fails is recorded and the next ones still run, instead of the whole receiver dying (an alarm that throws never
 * re-arms the next alarms). The last errors are kept for bug tickets ([summary]).
 *
 * Only the error's type and the app's own file and line are kept, never its message: a message can hold a Spectrum
 * address with your login token in it.
 */
object Guard {
    private const val TAG = "SpectrumNotify"
    private const val MAX = 30

    /** Runs [block]; on an exception records it under [what] and returns [fallback]. */
    fun <T> step(ctx: Context, what: String, fallback: T, block: () -> T): T =
        try { block() } catch (e: Exception) { record(ctx, what, e); fallback }

    fun step(ctx: Context, what: String, block: () -> Unit) = step(ctx, what, Unit, block)

    private fun file(ctx: Context) = File(ctx.applicationContext.filesDir, "errors.json")

    /** "IllegalStateException at Timetable.kt:412": what failed and where in the app, nothing about your data. */
    internal fun signature(e: Throwable): String {
        val at = e.stackTrace.firstOrNull { it.className.startsWith("my.spectrum.notify") }
            ?.let { " at ${it.fileName ?: it.className.substringAfterLast('.')}:${it.lineNumber}" } ?: ""
        return e.javaClass.simpleName + at
    }

    @Synchronized
    fun record(ctx: Context, what: String, e: Throwable) {
        Log.w(TAG, "$what: $e")
        try {
            val key = "$what: ${signature(e)}"
            val old = try { JSONArray(file(ctx).readText()) } catch (_: Exception) { JSONArray() }
            val out = JSONArray()
            var n = 1
            for (i in 0 until old.length()) {
                val o = old.optJSONObject(i) ?: continue
                if (o.optString("e") == key) n += o.optInt("n", 1) else out.put(o)
            }
            out.put(JSONObject().put("e", key).put("n", n).put("at", System.currentTimeMillis() / 1000))
            val keep = JSONArray()
            for (i in maxOf(0, out.length() - MAX) until out.length()) keep.put(out.get(i))
            file(ctx).writeText(keep.toString())
            NotifyLog.sys(ctx, "Error in $key")
        } catch (_: Exception) { }
    }

    /** Recorded errors, newest last: (step and signature, times, last seen epoch s). */
    fun recent(ctx: Context): List<Triple<String, Int, Long>> = try {
        JSONArray(file(ctx).readText()).let { a ->
            (0 until a.length()).mapNotNull { a.optJSONObject(it) }.map { Triple(it.optString("e"), it.optInt("n", 1), it.optLong("at")) }
        }
    } catch (_: Exception) { emptyList() }

    /** The last few errors for a bug ticket, one per line ("3× poll: IOException at Moodle.kt:88"); "" when none. */
    fun summary(ctx: Context, max: Int = 5): String =
        recent(ctx).takeLast(max).reversed().joinToString("\n") { (e, n, _) -> (if (n > 1) "$n× " else "") + e }
}
