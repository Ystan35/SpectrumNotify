package my.spectrum.notify

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.ContentUris
import android.content.pm.PackageManager
import android.provider.CalendarContract
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset

/**
 * Read-only view of the phone calendar (Google Calendar syncs into it). Its occurrences become [Events.Event] pieces
 * that only the screens merge in, through [cached]. Nothing else reads this: the AI, Oli, reminders, the calendar sync,
 * settings backup and widgets use [Events.all] and never see them.
 */
object PhoneCalendar {
    data class Cal(val id: Long, val name: String, val account: String, val color: Int, val visible: Boolean)

    /** One day's part of an occurrence: [endDate] is set for an all-day one that lasts several days; minutes are of the day. */
    data class Piece(val date: LocalDate, val endDate: LocalDate?, val start: Int, val end: Int)

    private const val DAY = 24 * 60
    private const val FRESH_MS = 30_000L
    private const val BEFORE = 62L   // the whole previous month stays in the usual window
    private const val AFTER = 120L

    fun canRead(ctx: Context) = ctx.checkSelfPermission(Manifest.permission.READ_CALENDAR) == PackageManager.PERMISSION_GRANTED

    /** Splits one occurrence per day. All-day ones are UTC midnights (END exclusive) and stay one piece; timed ones split at local midnight. */
    fun pieces(beginMs: Long, endMs: Long, allDay: Boolean, zone: ZoneId): List<Piece> {
        if (allDay) {
            val d = Instant.ofEpochMilli(beginMs).atZone(ZoneOffset.UTC).toLocalDate()
            val last = Instant.ofEpochMilli(maxOf(endMs, beginMs + 1) - 1).atZone(ZoneOffset.UTC).toLocalDate()
            return listOf(Piece(d, last.takeIf { it.isAfter(d) }, 0, DAY))
        }
        val b = Instant.ofEpochMilli(beginMs).atZone(zone)
        val e = Instant.ofEpochMilli(maxOf(endMs, beginMs + 60_000L)).atZone(zone)
        val out = ArrayList<Piece>()
        var d = b.toLocalDate()
        while (!d.isAfter(e.toLocalDate())) {
            val s = if (d == b.toLocalDate()) b.hour * 60 + b.minute else 0
            val t = if (d == e.toLocalDate()) e.hour * 60 + e.minute else DAY
            if (t > s) out.add(Piece(d, null, s, t))
            d = d.plusDays(1)
        }
        return out
    }

    /**
     * Shown when its calendar was picked, you did not decline it, and it is not the app's own event already copied into
     * the phone calendar, nor an edited occurrence of one (Google Calendar gives that a new id, ORIGINAL_ID = the copy).
     */
    fun shown(calendarId: Long, eventId: Long, originalId: Long?, selfStatus: Int, picked: Set<Long>, ownCopies: Set<Long>) =
        calendarId in picked && eventId !in ownCopies && (originalId == null || originalId !in ownCopies) &&
            selfStatus != CalendarContract.Attendees.ATTENDEE_STATUS_DECLINED

    /** The occurrence's own colour, else its calendar's, made opaque; null when the provider gave neither (drawn in the app accent). */
    fun colorOf(display: Int?, calendar: Int?): Int? = (display ?: calendar)?.let { it or (0xFF shl 24) }

    /** One entry per occurrence for lists: the first piece of a phone event that crosses midnight; app events stay as they are. */
    fun firstPieces(events: List<Events.Event>): List<Events.Event> = events.distinctBy { e -> e.phone?.let { it.eventId to it.beginMs } ?: e.id }

    fun calendars(ctx: Context): List<Cal> = try {
        ctx.contentResolver.query(
            CalendarContract.Calendars.CONTENT_URI,
            arrayOf(CalendarContract.Calendars._ID, CalendarContract.Calendars.CALENDAR_DISPLAY_NAME, CalendarContract.Calendars.ACCOUNT_NAME,
                CalendarContract.Calendars.CALENDAR_COLOR, CalendarContract.Calendars.VISIBLE),
            null, null, CalendarContract.Calendars.ACCOUNT_NAME,
        )?.use { c ->
            val out = ArrayList<Cal>()
            while (c.moveToNext()) out.add(Cal(c.getLong(0), c.getString(1).orEmpty(), c.getString(2).orEmpty(), c.getInt(3) or (0xFF shl 24), c.getInt(4) == 1))
            out
        } ?: emptyList()
    } catch (_: Exception) { emptyList() }  // no permission, or a provider that throws: never a crash

    private class Snap(val from: LocalDate, val to: LocalDate, val events: List<Events.Event>, val loadedAt: Long)
    @Volatile private var snap: Snap? = null

    /** Reads the occurrences between [from] and [to] (blocking: off the main thread only). No permission: empty. */
    fun load(ctx: Context, from: LocalDate, to: LocalDate): List<Events.Event> {
        if (!canRead(ctx)) return emptyList()
        val picked = Prefs(ctx).phoneCalendars.mapNotNull { it.toLongOrNull() }.toSet()
        if (picked.isEmpty()) return emptyList()
        val b = from.atStartOfDay(zone()).toInstant().toEpochMilli() - 86_400_000L  // a day wider: all-day ones sit on UTC midnights
        val e = to.plusDays(1).atStartOfDay(zone()).toInstant().toEpochMilli() + 86_400_000L
        val uri = CalendarContract.Instances.CONTENT_URI.buildUpon().also { ContentUris.appendId(it, b); ContentUris.appendId(it, e) }.build()
        val out = ArrayList<Events.Event>()
        try {
            val own = Events.all(ctx).mapNotNull { it.calendarId }.toSet()
            ctx.contentResolver.query(
                uri,
                arrayOf(CalendarContract.Instances._ID, CalendarContract.Instances.EVENT_ID, CalendarContract.Instances.TITLE, CalendarContract.Instances.BEGIN,
                    CalendarContract.Instances.END, CalendarContract.Instances.ALL_DAY, CalendarContract.Instances.CALENDAR_ID,
                    CalendarContract.Instances.DISPLAY_COLOR, CalendarContract.Instances.EVENT_LOCATION, CalendarContract.Instances.STATUS,
                    CalendarContract.Instances.ORIGINAL_ID, CalendarContract.Instances.SELF_ATTENDEE_STATUS, CalendarContract.Instances.CALENDAR_COLOR),
                CalendarContract.Instances.CALENDAR_ID + " IN (" + picked.joinToString(",") { "?" } + ")", picked.map { it.toString() }.toTypedArray(),
                CalendarContract.Instances.BEGIN,
            )?.use { c ->
                fun intOrNull(i: Int) = if (c.isNull(i)) null else c.getInt(i)
                while (c.moveToNext()) {
                    val eventId = c.getLong(1)
                    val originalId = if (c.isNull(10)) null else c.getString(10)?.toLongOrNull()
                    if (c.getInt(9) == CalendarContract.Events.STATUS_CANCELED || !shown(c.getLong(6), eventId, originalId, c.getInt(11), picked, own)) continue
                    val begin = c.getLong(3); val end = c.getLong(4); val allDay = c.getInt(5) == 1
                    val ref = Events.PhoneRef(eventId, begin, end, colorOf(intOrNull(7), intOrNull(12)))
                    pieces(begin, end, allDay, zone()).forEachIndexed { i, p ->
                        // negative ids: never the id of one of the user's own events
                        out.add(Events.Event(-(c.getLong(0) * 1000 + i) - 1, c.getString(2).orEmpty().ifBlank { "(No title)" }, c.getString(8).orEmpty(),
                            p.date, p.start, p.end, Events.REPEAT_NONE, emptyList(), allDay,
                            -1, p.endDate, null, ref))
                    }
                }
            }
        } catch (_: Exception) { return emptyList() }  // no permission, or a provider that throws: never a crash
        return out
    }

    /** What the last load found, overlapping [from]..[to]. No IO: safe on the main thread. Empty when the feature is off. */
    fun cached(ctx: Context, from: LocalDate, to: LocalDate): List<Events.Event> {
        val s = snap ?: return emptyList()
        if (!Prefs(ctx).phoneCalendarOn) return emptyList()
        return s.events.filter { !it.date.isAfter(to) && !(it.endDate ?: it.date).isBefore(from) }
    }

    /** True when the last load spans [from]..[to] (fresh or not). */
    fun covers(from: LocalDate, to: LocalDate) = snap?.let { !it.from.isAfter(from) && !it.to.isBefore(to) } == true

    /** A load in progress and who waits for it. Main thread only. */
    private class Loading(val from: LocalDate, val to: LocalDate) { val waiting = ArrayList<Pair<Activity, () -> Unit>>() }
    private var loading: Loading? = null

    /**
     * Loads in the background and calls [onChanged] on the UI thread when the result differs. Skipped while the last
     * load still covers [from]..[to] and is fresh, unless [force]; a load already running that covers it is joined,
     * not repeated. A range outside today -62..+120 days is loaded alone. Main thread only.
     */
    fun refresh(activity: Activity, from: LocalDate, to: LocalDate, force: Boolean = false, onChanged: () -> Unit) {
        if (!Prefs(activity).phoneCalendarOn) { snap = null; return }
        val s = snap
        if (!force && s != null && !s.from.isAfter(from) && !s.to.isBefore(to) && System.currentTimeMillis() - s.loadedAt < FRESH_MS) return
        val today = LocalDate.now(zone())
        val usual = from >= today.minusDays(BEFORE) && to <= today.plusDays(AFTER)
        val wf = if (usual) today.minusDays(BEFORE) else from
        val wt = if (usual) today.plusDays(AFTER) else to
        loading?.let { l -> if (!l.from.isAfter(wf) && !l.to.isBefore(wt)) { l.waiting.add(activity to onChanged); return } }
        val l = Loading(wf, wt).also { it.waiting.add(activity to onChanged); loading = it }
        Thread {
            val events = load(activity, wf, wt)
            val changed = events != snap?.events
            snap = Snap(wf, wt, events, System.currentTimeMillis())
            activity.runOnUiThread {
                if (loading === l) loading = null
                if (changed) for ((a, cb) in l.waiting) if (!a.isFinishing && !a.isDestroyed) cb()
            }
        }.start()
    }
}
