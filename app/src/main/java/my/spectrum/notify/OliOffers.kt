package my.spectrum.notify

import android.content.Context
import org.json.JSONObject

/**
 * When Oli may offer help (O5). Offers come from data on the phone only; nothing is sent to the AI.
 * Limits: at most 1 per screen and 3 per day; none during a class (a setting), from 11 pm to 8 am, or in the first 30 s after the
 * app opens; a kind dismissed twice pauses for 7 days; three ignored in a row drop to a wave only for the rest of the day.
 * [decide] is pure (tests); [OliOffers.load] / [save] keep the counters in "oli" preferences.
 */
object OliOffers {
    enum class Kind { FIRST, CLASS_SOON, DUE_SOON, SYNC_FAILING }

    /** One offer: [key] stops the same thing (this class, this task) being offered twice. */
    class Offer(val kind: Kind, val key: String, val text: String)

    /** Offers setting (Settings → AI assistant → Oli). */
    const val MODE_OFF = 0
    const val MODE_WAVE = 1
    const val MODE_GENTLE = 2

    const val PER_DAY = 3
    const val FIRST_QUIET_MS = 30_000L
    const val PAUSE_MS = 7 * 86_400_000L
    const val IGNORED_FOR_WAVE = 3

    class State(
        var day: String = "",
        var shown: Int = 0,
        var ignoredStreak: Int = 0,
        val dismissed: MutableMap<Kind, Int> = HashMap(),
        val pausedUntil: MutableMap<Kind, Long> = HashMap(),
        val seen: MutableSet<String> = LinkedHashSet(),
    ) {
        /** A new day starts the daily count and the ignored run again. */
        fun roll(today: String) { if (day != today) { day = today; shown = 0; ignoredStreak = 0 } }
    }

    sealed class Decision {
        object None : Decision()
        class Wave(val offer: Offer) : Decision()
        class Show(val offer: Offer) : Decision()
    }

    /**
     * What to do now with [candidates] (best first). [hour] is the local hour; [screenUsed] = this screen already had
     * one; [appOpenMs] = when the app was opened (same clock as [nowMs]).
     */
    fun decide(
        candidates: List<Offer>, st: State, mode: Int, nowMs: Long, appOpenMs: Long, today: String, hour: Int,
        inClass: Boolean, screenUsed: Boolean,
    ): Decision {
        st.roll(today)
        if (mode == MODE_OFF || screenUsed || inClass) return Decision.None
        if (hour >= 23 || hour < 8) return Decision.None
        if (nowMs - appOpenMs < FIRST_QUIET_MS) return Decision.None
        if (st.shown >= PER_DAY) return Decision.None
        val o = candidates.firstOrNull { it.key !in st.seen && (st.pausedUntil[it.kind] ?: 0L) <= nowMs } ?: return Decision.None
        return if (mode == MODE_WAVE || st.ignoredStreak >= IGNORED_FOR_WAVE) Decision.Wave(o) else Decision.Show(o)
    }

    /** It was shown (or waved for): counts toward the day and is not offered again. */
    fun shown(st: State, o: Offer) { st.shown++; st.seen.add(o.key); trimSeen(st) }

    /** Tapped: the ignored run ends. */
    fun acted(st: State, o: Offer) { st.ignoredStreak = 0; st.dismissed.remove(o.kind) }

    /** Closed with ✕: a kind closed twice rests for 7 days. */
    fun dismissed(st: State, o: Offer, nowMs: Long) {
        st.ignoredStreak = 0
        val n = (st.dismissed[o.kind] ?: 0) + 1
        if (n >= 2) { st.pausedUntil[o.kind] = nowMs + PAUSE_MS; st.dismissed.remove(o.kind) } else st.dismissed[o.kind] = n
    }

    /** Went away by itself, untouched. */
    fun ignored(st: State) { st.ignoredStreak++ }

    private fun trimSeen(st: State) { while (st.seen.size > 60) st.seen.remove(st.seen.first()) }

    // ---------------------------------------------------------------- stored counters

    private fun sp(ctx: Context) = ctx.getSharedPreferences("oli", Context.MODE_PRIVATE)

    fun load(ctx: Context): State = try {
        val o = JSONObject(sp(ctx).getString("offers", "{}") ?: "{}")
        State(o.optString("day"), o.optInt("shown"), o.optInt("ignored")).also { st ->
            o.optJSONObject("dismissed")?.let { d -> d.keys().forEach { k -> runCatching { st.dismissed[Kind.valueOf(k)] = d.getInt(k) } } }
            o.optJSONObject("paused")?.let { d -> d.keys().forEach { k -> runCatching { st.pausedUntil[Kind.valueOf(k)] = d.getLong(k) } } }
            o.optJSONArray("seen")?.let { a -> for (i in 0 until a.length()) st.seen.add(a.getString(i)) }
        }
    } catch (_: Exception) { State() }

    fun save(ctx: Context, st: State) {
        val o = JSONObject().put("day", st.day).put("shown", st.shown).put("ignored", st.ignoredStreak)
            .put("dismissed", JSONObject().apply { st.dismissed.forEach { (k, v) -> put(k.name, v) } })
            .put("paused", JSONObject().apply { st.pausedUntil.forEach { (k, v) -> put(k.name, v) } })
            .put("seen", org.json.JSONArray(st.seen.toList()))
        sp(ctx).edit().putString("offers", o.toString()).apply()
    }

    // ---------------------------------------------------------------- what could be offered now

    /** The offers that fit this moment, best first: first show, a class within 15 min, a task due within 24 h, checks failing. */
    fun candidates(ctx: Context, nowS: Long = System.currentTimeMillis() / 1000): List<Offer> {
        val out = ArrayList<Offer>()
        if (!sp(ctx).getBoolean("firstOfferDone", false)) out.add(Offer(Kind.FIRST, "first",
            "Hi, I'm Oli. Tap me to ask about your classes, deadlines or the bus."))
        val ov = try { Checker.overview(ctx) } catch (_: Exception) { null }
        ov?.classes?.firstOrNull { it.start - nowS in 60..15 * 60 && !Timetable.awayAt(ctx, it.code.ifEmpty { it.course }, it.start) }?.let { c ->
            val code = c.code.ifEmpty { c.course }
            val mins = ((c.start - nowS + 59) / 60).toInt()
            val room = Timetable.roomAt(ctx, code, c.start)
            out.add(Offer(Kind.CLASS_SOON, "class:$code:${c.start}",
                "$code starts in $mins min" + (if (room.isNotEmpty()) " in $room" else "") + ". Want the way there?"))
        }
        ov?.due?.firstOrNull { it.ts - nowS in 0..24 * 3600 && !Checker.isTaskDone(ctx, it.name, it.eventId, it.ts) }?.let { d ->
            val h = ((d.ts - nowS) / 3600).toInt()
            out.add(Offer(Kind.DUE_SOON, "due:${d.eventId}:${d.ts}",
                "${d.name.take(40)} is due " + (if (h < 1) "within the hour" else "in $h h") + ". Want a reminder?"))
        }
        val p = try { Prefs(ctx) } catch (_: Exception) { null }
        if (p != null && p.fails >= 2) out.add(Offer(Kind.SYNC_FAILING, "sync:${p.lastError.take(20)}:${nowS / 86400}",
            "Checking Spectrum failed twice. Shall I try again now?"))
        return out
    }

    fun firstDone(ctx: Context) = sp(ctx).edit().putBoolean("firstOfferDone", true).apply()
}
