package my.spectrum.notify

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/** Fires ~10 min before class, at the summary time and at the afternoon time. */
class AlarmReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val app = context.applicationContext
        val pending = goAsync()
        Thread {
            try {
                Guard.step(app, "alarm: alerts") { Checker.fromCache(app) }   // instant, uses cached calendar and links
                Guard.step(app, "alarm: widget") { NextClassWidget.updateAll(app) }
                Guard.step(app, "alarm: check") { Scheduler.startupCheck(app) }   // then refresh; also re-arms the next alarms
            } finally {
                pending.finish()
            }
        }.start()
    }
}

/** Every 10-14 minutes (when set below 15): arms the next alarm first, then starts a check. */
class PollAlarmReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val app = context.applicationContext
        Guard.step(app, "poll alarm: arm") { Scheduler.armPoll(app) }
        Guard.step(app, "poll alarm: check") { Scheduler.pollNow(app) }
    }
}

/** Re-arms polling and alarms after reboot or app update. */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val app = context.applicationContext
        Guard.step(app, "boot: polling") { Scheduler.ensurePolling(app) }
        // class, summary and event alarms from the cached calendar right away: the check below waits for internet
        if (!Guard.step(app, "boot: alarms", false) { Scheduler.scheduleAll(app); true })
            Guard.step(app, "boot: event alarms") { Scheduler.scheduleEventReminders(app) }
        Guard.step(app, "boot: check") { Scheduler.pollNow(app) }
    }
}

/** Fires for each reminder of a user-created event: pushes it, re-arms the rest. */
class EventAlarmReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val title = intent.getStringExtra("title") ?: return
        // worked out now, not when the alarm was set: "Tomorrow" could be today by then
        val date = Guard.step(context, "event alarm: date", null) { intent.getStringExtra("date")?.let { EventsUi.fmtDate(java.time.LocalDate.parse(it)) } }
        val dateLabel = listOfNotNull(date, intent.getStringExtra("time")).joinToString(", ")
        Guard.step(context, "event alarm: push") {
            Notifier.push(
                context,
                "Upcoming: $title",
                if (dateLabel.isNotEmpty()) "Your event is coming up — $dateLabel." else "Your event is coming up.",
                true,
                // a reminder you set yourself rings even in quiet hours (a 05:30 reminder for a 06:30 trip)
                ignoreQuiet = true,
            )
        }
        // weekly events need their next occurrence armed; cheapest correct move is rescheduling all
        Guard.step(context, "event alarm: re-arm") { Scheduler.scheduleEventReminders(context) }
    }
}
