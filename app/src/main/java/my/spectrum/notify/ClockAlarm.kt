package my.spectrum.notify

import android.app.Activity
import android.content.Intent
import android.provider.AlarmClock
import android.widget.Toast
import java.time.LocalDate
import java.time.ZonedDateTime

/** Opens the phone's clock app with an alarm filled in. The clock app only takes hour and minute: it rings at the next such time. */
object ClockAlarm {
    /** How long before the start an event's Alarm can ring (the chip's choices). */
    val LEADS = listOf(0, 10, 30, 60)

    /**
     * The [leads] that ring at the right moment for [e] on [day]. A weekly event repeats on its weekday, so any lead
     * works. A one-off rings once at the next such hour and minute: that is only the right moment when it is still
     * ahead and within 24 hours. Otherwise "10 min before" an event 5 minutes away, or an event earlier today, rang
     * a day late.
     */
    fun usableLeads(e: Events.Event, day: LocalDate, now: ZonedDateTime, leads: List<Int> = LEADS): List<Int> {
        if (e.repeat == Events.REPEAT_WEEKLY) return leads
        val from = day.atTime(e.remindFrom() / 60, e.remindFrom() % 60).atZone(now.zone)
        return leads.filter { val at = from.minusMinutes(it.toLong()); at.isAfter(now) && at.isBefore(now.plusHours(24)) }
    }

    /** [days]: java.util.Calendar weekdays for a repeating alarm; null rings once, at the next [minutes]. */
    fun set(activity: Activity, minutes: Int, label: String, days: List<Int>? = null) {
        val i = Intent(AlarmClock.ACTION_SET_ALARM)
            .putExtra(AlarmClock.EXTRA_HOUR, (minutes / 60) % 24)
            .putExtra(AlarmClock.EXTRA_MINUTES, minutes % 60)
            .putExtra(AlarmClock.EXTRA_MESSAGE, label)
            .putExtra(AlarmClock.EXTRA_SKIP_UI, false)
            .apply { if (days != null) putIntegerArrayListExtra(AlarmClock.EXTRA_DAYS, ArrayList(days)) }
        if (i.resolveActivity(activity.packageManager) == null) {
            Toast.makeText(activity, "No clock app found on this phone.", Toast.LENGTH_LONG).show()
            return
        }
        activity.startActivity(i)
    }
}
