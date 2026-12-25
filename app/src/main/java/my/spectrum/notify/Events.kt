package my.spectrum.notify

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.time.LocalDate
import java.time.LocalTime

/**
 * User-created calendar events ("Google-calendar style"): dated, timed or all day, optional weekly
 * repeat, any number of reminders, a label colour. Stored separately from classes (SharedPreferences "events") —
 * the timetable logic is untouched. The user's own event belongs to the user.
 */
object Events {
    const val REPEAT_NONE = "none"
    const val REPEAT_WEEKLY = "weekly"

    /** Where a phone-calendar occurrence lives, to open it in the calendar app; [color] is its calendar's colour (null: none given). */
    data class PhoneRef(val eventId: Long, val beginMs: Long, val endMs: Long, val color: Int?)

    data class Event(
        val id: Long,
        val title: String,
        val note: String,
        val date: LocalDate,       // first occurrence
        val startTime: Int,        // minutes after midnight
        val endTime: Int,
        val repeat: String,        // REPEAT_NONE | REPEAT_WEEKLY
        val reminders: List<Int>,  // minutes before the start, nearest first; empty = no reminder
        val allDay: Boolean = false,
        val color: Int = -1,       // index in the timetable palette; -1 = the usual event colour
        val endDate: LocalDate? = null,   // last day of an all-day event across several days; null = one day
        val calendarId: Long? = null,     // this event's id in the phone calendar, once added; null = not there
        val phone: PhoneRef? = null,      // set on a read-only piece of a phone-calendar event; never stored, never saved
        val until: LocalDate? = null,     // a weekly event's last week (an occurrence starting after it is not held); null = no end
        val place: String = "",           // where it is, as typed ("FSKTM block B DK1"); "" = not given
    ) {
        /** How many days each occurrence lasts. */
        val days: Int get() = if (endDate == null) 1 else (java.time.temporal.ChronoUnit.DAYS.between(date, endDate).toInt() + 1).coerceAtLeast(1)

        /** Is [d] one of this event's days, on any occurrence? */
        fun occursOn(d: LocalDate): Boolean {
            val off = java.time.temporal.ChronoUnit.DAYS.between(date, d)
            if (off < 0) return false
            if (repeat != REPEAT_WEEKLY) return off < days
            // the occurrence this day belongs to started off / 7 weeks after the first
            return off % 7 < days && (until == null || !date.plusWeeks(off / 7).isAfter(until))
        }

        /** Which day of the occurrence [d] is, from 1. */
        fun dayNumber(d: LocalDate): Int {
            val off = java.time.temporal.ChronoUnit.DAYS.between(date, d).toInt()
            return (if (repeat == REPEAT_WEEKLY) off % 7 else off) + 1
        }

        /** The label colour as shown right now (the palette follows the light / dark theme). */
        fun tint(): Int = if (phone != null) phone.color ?: Ui.CYAN else if (color >= 0) Timetable.colorOf(color) else Ui.PURPLE

        /** What reminders count back from: the start, or ALL_DAY_REMIND on an all-day event. */
        fun remindFrom(): Int = if (allDay) ALL_DAY_REMIND else startTime

        /** Occurrences within the next [days] days (1 for one-off; per-week for weekly). */
        fun upcoming(now: LocalDate, ahead: Long = 60): List<Pair<LocalDate, LocalTime>> {
            val out = ArrayList<Pair<LocalDate, LocalTime>>()
            if (repeat == REPEAT_WEEKLY) {
                var d = date
                var guard = 0
                // an occurrence still running counts, so it stays listed until its last day ([days] is how long one
                // occurrence lasts, not the window: using the window kept every session of the last 59 days, B2)
                while (d.plusDays(days - 1L).isBefore(now) && guard++ < 520) d = d.plusWeeks(1)
                while (!d.isAfter(now.plusDays(ahead)) && (until == null || !d.isAfter(until)) && guard++ < 520) {
                    out.add(d to LocalTime.of(startTime / 60, startTime % 60))
                    d = d.plusWeeks(1)
                }
            } else if (!d_isPast(now)) {
                out.add(date to LocalTime.of(startTime / 60, startTime % 60))
            }
            return out
        }

        private fun d_isPast(now: LocalDate) = date.plusDays(days - 1L).isBefore(now)
    }

    /** All-day events have no start time: their reminders go off at this time of day, so never at midnight. */
    const val ALL_DAY_REMIND = 9 * 60

    private const val DAY = 24 * 60

    /** "30 min", "2 hours", "1 day", "1 week" before; "" for 0, the moment itself. */
    fun remindLabel(min: Int): String = when {
        min <= 0 -> ""
        min % (7 * DAY) == 0 -> (min / (7 * DAY)).let { "$it week" + if (it == 1) "" else "s" }
        min % DAY == 0 -> (min / DAY).let { "$it day" + if (it == 1) "" else "s" }
        min % 60 == 0 -> (min / 60).let { "$it hour" + if (it == 1) "" else "s" }
        else -> "$min min"
    }

    /** "reminds 1 day, 1 week before", for the list of events. */
    fun remindSummary(e: Event): String {
        if (e.reminders.isEmpty()) return ""
        val before = e.reminders.filter { it > 0 }.joinToString(", ") { remindLabel(it) }
        val atTime = if (0 in e.reminders) (if (e.allDay) "on the day" else "at the start") else ""
        return "reminds " + listOf(atTime, if (before.isEmpty()) "" else "$before before").filter { it.isNotEmpty() }.joinToString(" and ")
    }

    private fun sp(ctx: Context) = ctx.getSharedPreferences("events", Context.MODE_PRIVATE)

    /** Saved reminders; events from before 0.31 have one "remind" number, where 0 meant none. */
    private fun remindersOf(o: JSONObject): List<Int> {
        val arr = o.optJSONArray("reminders")
        if (arr != null) return (0 until arr.length()).map { arr.optInt(it) }.distinct().sorted()
        return o.optInt("remind", 0).let { if (it > 0) listOf(it) else emptyList() }
    }

    /** The last list read, with the text it was read from: a save or a restore changes the text. */
    private var read: Pair<String, List<Event>>? = null

    @Synchronized
    fun all(ctx: Context): List<Event> {
        val raw = sp(ctx).getString("list", "[]") ?: "[]"
        read?.let { if (it.first == raw) return it.second }
        val arr = JSONArray(raw)
        val out = ArrayList<Event>()
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val d = LocalDate.parse(o.optString("date"), DATE_FMT)
            out.add(
                Event(
                    o.optLong("id"), o.optString("title"), o.optString("note"), d,
                    o.optInt("start"), o.optInt("end"),
                    o.optString("repeat", REPEAT_NONE), remindersOf(o),
                    o.optBoolean("allDay", false), o.optInt("color", -1),
                    o.optString("endDate").takeIf { it.isNotEmpty() }?.let { LocalDate.parse(it, DATE_FMT) },
                    if (o.has("calId")) o.optLong("calId") else null,
                    until = o.optString("until").takeIf { it.isNotEmpty() }?.let { LocalDate.parse(it, DATE_FMT) },
                    place = o.optString("place"),
                )
            )
        }
        return out.sortedWith(compareBy({ it.date }, { it.startTime })).also { read = Pair(raw, it) }
    }

    /** Saves locally at once. The phone calendar link (calId) is the stored one, never the caller's copy; the calendar work runs in the background. */
    fun save(ctx: Context, saved: Event) {
        if (saved.phone != null) return  // phone-calendar events are read only
        val id = saved.id
        val stored = saveLocal(ctx, saved)
        // an event already in the phone calendar keeps following edits, whatever the Settings switch says
        if (Prefs(ctx).calendarSync || stored != null) Thread { syncToPhone(ctx, id, false) }.start()
    }

    @Synchronized
    private fun saveLocal(ctx: Context, saved: Event): Long? {
        var stored: Long? = null
        val arr = JSONArray(sp(ctx).getString("list", "[]") ?: "[]")
        val out = JSONArray()
        var replaced = false
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            if (o.optLong("id") == saved.id) {
                stored = if (o.has("calId")) o.optLong("calId") else null
                out.put(toJson(saved.copy(calendarId = stored))); replaced = true
            } else out.put(o)
        }
        if (!replaced) out.put(toJson(saved.copy(calendarId = null)))
        sp(ctx).edit().putString("list", out.toString()).apply()
        Scheduler.scheduleEventReminders(ctx)
        return stored
    }

    /** Only one phone-calendar job at a time, so a double tap updates the entry instead of adding it twice. */
    private val calLock = Any()

    /**
     * Copies the stored event [id] to the phone calendar (blocking: call off the main thread). Does nothing when the event is gone,
     * so a deleted event is never brought back; [force] = the user tapped "Add to phone calendar", else only when the Settings switch is on.
     */
    fun syncToPhone(ctx: Context, id: Long, force: Boolean) = synchronized(calLock) {
        retryOrphans(ctx)
        val e = all(ctx).firstOrNull { it.id == id } ?: return@synchronized
        if (!force && !Prefs(ctx).calendarSync && e.calendarId == null) return@synchronized
        val cid = CalendarSync.write(ctx, e)
        if (cid != e.calendarId && !setCalId(ctx, id, cid) && cid != null) {
            // the event was deleted while it was being written: take the new entry out again
            if (!CalendarSync.remove(ctx, cid)) sp(ctx).edit().putStringSet("calOrphans", (sp(ctx).getStringSet("calOrphans", emptySet()) ?: emptySet()) + cid.toString()).apply()
        }
    }

    @Synchronized
    private fun setCalId(ctx: Context, id: Long, calId: Long?): Boolean {
        val arr = JSONArray(sp(ctx).getString("list", "[]") ?: "[]")
        var found = false
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            if (o.optLong("id") != id) continue
            found = true
            if (calId == null) o.remove("calId") else o.put("calId", calId)
        }
        if (found) sp(ctx).edit().putString("list", arr.toString()).apply()
        return found
    }

    /** Calendar entries whose event was deleted while they could not be removed (no permission yet): tried again on the next sync. */
    private fun retryOrphans(ctx: Context) {
        val left = (sp(ctx).getStringSet("calOrphans", emptySet()) ?: emptySet()).filter { id -> !CalendarSync.remove(ctx, id.toLong()) }.toSet()
        sp(ctx).edit().putStringSet("calOrphans", left).apply()
    }

    fun delete(ctx: Context, id: Long) {
        val calId = deleteLocal(ctx, id)
        if (calId != null) Thread {
            synchronized(calLock) {
                if (!CalendarSync.remove(ctx, calId))
                    sp(ctx).edit().putStringSet("calOrphans", (sp(ctx).getStringSet("calOrphans", emptySet()) ?: emptySet()) + calId.toString()).apply()
            }
        }.start()
    }

    /** Removes the event from the list; returns its phone calendar id, if it had one. */
    @Synchronized
    private fun deleteLocal(ctx: Context, id: Long): Long? {
        val arr = JSONArray(sp(ctx).getString("list", "[]") ?: "[]")
        val out = JSONArray()
        var calId: Long? = null
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            if (o.optLong("id") != id) out.put(o)
            else if (o.has("calId")) calId = o.optLong("calId")
        }
        sp(ctx).edit().putString("list", out.toString()).apply()
        Scheduler.scheduleEventReminders(ctx)
        return calId
    }

    fun newId(): Long = System.nanoTime()

    private fun toJson(e: Event): JSONObject = JSONObject()
        .put("id", e.id).put("title", e.title).put("note", e.note)
        .put("date", e.date.format(DATE_FMT)).put("start", e.startTime).put("end", e.endTime)
        .put("repeat", e.repeat).put("reminders", JSONArray(e.reminders))
        .put("allDay", e.allDay).put("color", e.color).put("endDate", e.endDate?.format(DATE_FMT) ?: "")
        .put("until", e.until?.format(DATE_FMT) ?: "")
        .put("place", e.place)
        .apply { if (e.calendarId != null) put("calId", e.calendarId) }

    private val DATE_FMT = java.time.format.DateTimeFormatter.ISO_LOCAL_DATE
}
