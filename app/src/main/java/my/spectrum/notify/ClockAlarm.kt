package my.spectrum.notify

import android.app.Activity
import android.content.Intent
import android.provider.AlarmClock
import android.widget.Toast

/** Opens the phone's clock app with an alarm filled in. The clock app only takes hour and minute: it rings at the next such time. */
object ClockAlarm {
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
