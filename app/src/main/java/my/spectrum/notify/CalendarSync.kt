package my.spectrum.notify

import android.Manifest
import android.app.Activity
import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Bundle
import android.provider.CalendarContract
import android.provider.CalendarContract.Calendars
import android.provider.CalendarContract.Events as CalEvents
import android.provider.CalendarContract.Reminders
import android.widget.Toast
import java.time.ZoneOffset

/** One-way copy of the user's own events into the phone calendar (Google Calendar syncs it when the phone account is linked). */
object CalendarSync {
    private val PERMS = arrayOf(Manifest.permission.READ_CALENDAR, Manifest.permission.WRITE_CALENDAR)

    fun hasPermission(ctx: Context) = PERMS.all { ctx.checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED }

    /** Weekly events repeat forever; the calendar app shows the rest. */
    fun rrule(e: Events.Event): String? = if (e.repeat != Events.REPEAT_WEEKLY) null
        // the last week's day, to its end (UTC, as the calendar wants it)
        else "FREQ=WEEKLY" + (e.until?.let { ";UNTIL=" + it.format(java.time.format.DateTimeFormatter.BASIC_ISO_DATE) + "T235959Z" } ?: "")

    /** Repeating events need a DURATION instead of an end time (RFC 5545): whole days for all-day, else seconds. */
    fun duration(e: Events.Event): String = if (e.allDay) "P${e.days}D" else "PT${(e.endTime - e.startTime) * 60}S"

    /** Minutes before the start for the calendar's alert; all-day alerts count back from 09:00 of the day, the calendar from midnight. */
    fun alertMinutes(e: Events.Event, remind: Int): Int = if (e.allDay) (remind - Events.ALL_DAY_REMIND).coerceAtLeast(0) else remind

    private fun values(e: Events.Event, calId: Long?): ContentValues = ContentValues().apply {
        if (calId != null) put(CalEvents.CALENDAR_ID, calId)
        put(CalEvents.TITLE, e.title)
        put(CalEvents.DESCRIPTION, e.note)
        put(CalEvents.EVENT_LOCATION, e.place)
        if (e.allDay) {
            // all-day events are stored as UTC midnights
            put(CalEvents.ALL_DAY, 1)
            put(CalEvents.EVENT_TIMEZONE, "UTC")
            put(CalEvents.DTSTART, e.date.atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli())
            if (e.endDate != null && e.repeat != Events.REPEAT_WEEKLY) put(CalEvents.DTEND, e.endDate.plusDays(1).atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli())
        } else {
            put(CalEvents.ALL_DAY, 0)
            put(CalEvents.EVENT_TIMEZONE, zone().id)
            put(CalEvents.DTSTART, e.date.atTime(e.startTime / 60, e.startTime % 60).atZone(zone()).toInstant().toEpochMilli())
        }
        val rule = rrule(e)
        if (rule != null) { put(CalEvents.RRULE, rule); put(CalEvents.DURATION, duration(e)); putNull(CalEvents.DTEND) }
        else {
            putNull(CalEvents.RRULE); putNull(CalEvents.DURATION)
            if (!e.allDay) put(CalEvents.DTEND, e.date.atTime(e.endTime / 60, e.endTime % 60).atZone(zone()).toInstant().toEpochMilli())
            else if (e.endDate == null) put(CalEvents.DTEND, e.date.plusDays(1).atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli())
        }
        put(CalEvents.HAS_ALARM, if (e.reminders.isEmpty()) 0 else 1)
    }

    /** First visible calendar we may write to, the primary one first. */
    private fun pickCalendar(ctx: Context): Long? = ctx.contentResolver.query(
        Calendars.CONTENT_URI, arrayOf(Calendars._ID),
        "${Calendars.VISIBLE}=1 AND ${Calendars.CALENDAR_ACCESS_LEVEL}>=${Calendars.CAL_ACCESS_CONTRIBUTOR}", null,
        "${Calendars.IS_PRIMARY} DESC",
    )?.use { if (it.moveToFirst()) it.getLong(0) else null }

    /** Inserts or updates [e] in the phone calendar; returns its calendar id (null: not possible, nothing changed). */
    fun write(ctx: Context, e: Events.Event): Long? {
        if (!hasPermission(ctx)) return e.calendarId
        return try {
            val cr = ctx.contentResolver
            var id = e.calendarId
            // an event deleted in the calendar app has no row any more: add it again
            if (id != null && cr.update(ContentUris.withAppendedId(CalEvents.CONTENT_URI, id), values(e, null), null, null) == 0) id = null
            if (id == null) {
                val cal = pickCalendar(ctx) ?: return null
                id = cr.insert(CalEvents.CONTENT_URI, values(e, cal))?.lastPathSegment?.toLongOrNull() ?: return null
            }
            // the entry exists now: its id is kept even if the alerts fail
            try {
                cr.delete(Reminders.CONTENT_URI, "${Reminders.EVENT_ID}=?", arrayOf(id.toString()))
                for (r in e.reminders) cr.insert(Reminders.CONTENT_URI, ContentValues().apply {
                    put(Reminders.EVENT_ID, id); put(Reminders.METHOD, Reminders.METHOD_ALERT); put(Reminders.MINUTES, alertMinutes(e, r))
                })
            } catch (x: Exception) { }
            id
        } catch (x: Exception) { e.calendarId }
    }

    /** True when the entry is gone (or already was); false when it could not be tried, so the caller keeps the id. */
    fun remove(ctx: Context, calendarId: Long): Boolean {
        if (!hasPermission(ctx)) return false
        return try { ctx.contentResolver.delete(ContentUris.withAppendedId(CalEvents.CONTENT_URI, calendarId), null, null); true } catch (_: Exception) { false }
    }

    /** No permission: the calendar app's own "new event" screen, filled in (no write access needed). */
    private fun insertIntent(e: Events.Event): Intent {
        val v = values(e, null)
        return Intent(Intent.ACTION_INSERT, CalEvents.CONTENT_URI)
            .putExtra(CalEvents.TITLE, e.title).putExtra(CalEvents.DESCRIPTION, e.note)
            .putExtra(CalendarContract.EXTRA_EVENT_ALL_DAY, e.allDay)
            .putExtra(CalendarContract.EXTRA_EVENT_BEGIN_TIME, v.getAsLong(CalEvents.DTSTART))
            .putExtra(CalendarContract.EXTRA_EVENT_END_TIME, v.getAsLong(CalEvents.DTEND) ?: (v.getAsLong(CalEvents.DTSTART) + (e.endTime - e.startTime) * 60_000L))
            .apply { rrule(e)?.let { putExtra(CalEvents.RRULE, it) } }
    }

    private var pending: ((Boolean) -> Unit)? = null

    /** Runs [then] with whether the calendar permission is granted, asking first when needed. */
    fun withPermission(activity: Activity, then: (Boolean) -> Unit) {
        if (hasPermission(activity)) { then(true); return }
        pending = then
        activity.startActivity(Intent(activity, PermissionActivity::class.java))
    }

    /** "Add to phone calendar": writes the event (and keeps it in step from now on), or opens the calendar's own form if refused. */
    fun addToPhone(activity: Activity, e: Events.Event, onDone: () -> Unit) = withPermission(activity) { ok ->
        if (!ok) {
            try { activity.startActivity(insertIntent(e)) } catch (_: Exception) { Toast.makeText(activity, "No calendar app found.", Toast.LENGTH_LONG).show() }
            onDone()
            return@withPermission
        }
        Thread {
            Events.syncToPhone(activity, e.id, true)
            activity.runOnUiThread {
                Toast.makeText(activity, if (Events.all(activity).firstOrNull { it.id == e.id }?.calendarId != null) "Added to your phone calendar." else "Could not add it to the phone calendar.", Toast.LENGTH_LONG).show()
                onDone()
            }
        }.start()
    }

    /** A see-through screen that only shows Android's permission question and reports the answer. */
    class PermissionActivity : Activity() {
        override fun onCreate(savedInstanceState: Bundle?) {
            super.onCreate(savedInstanceState)
            if (savedInstanceState == null) requestPermissions(PERMS, 1)
        }
        override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
            val cb = pending; pending = null
            finish()
            cb?.invoke(grantResults.isNotEmpty() && grantResults.all { it == PackageManager.PERMISSION_GRANTED })
        }
    }
}
