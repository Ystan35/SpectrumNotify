package my.spectrum.notify

import android.app.RemoteInput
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
                Guard.step(app, "alarm: widget") { AppWidgets.updateAll(app) }
                Guard.step(app, "alarm: check") { Scheduler.startupCheck(app) }   // then refresh; also re-arms the next alarms
            } finally {
                pending.finish()
            }
        }.start()
    }
}

/** "Use it" on the evening notice about a lecturer's note. */
class NoteReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val app = context.applicationContext
        val item = intent.getStringExtra(EXTRA_ITEM) ?: return
        val pending = goAsync()
        Thread {
            try { Guard.step(app, "notes: use") { Notes.useItem(app, item) } } finally { pending?.finish() }
        }.start()
    }

    companion object { const val EXTRA_ITEM = "item" }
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

/**
 * Mark me present, the password reply, "I'm going", and the start of a class you tapped for beforehand. Handled here, not in
 * WorkManager, which would save the password to disk.
 */
class AttendanceReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val app = context.applicationContext
        val ask = AttendanceMark.from(intent) ?: return
        val sessId = intent.getLongExtra("sessId", 0L)
        val password = RemoteInput.getResultsFromIntent(intent)?.getCharSequence(AttendanceMark.KEY_PASSWORD)?.toString()?.trim().orEmpty()
        val pending = goAsync()
        Thread {
            try {
                if (intent.hasExtra(AttendanceMark.EXTRA_GOING)) AttendanceMark.answer(
                    app, ask, intent.getBooleanExtra(AttendanceMark.EXTRA_GOING, false),
                    intent.getStringExtra(AttendanceMark.EXTRA_MEETING).orEmpty(),
                )
                else AttendanceMark.run(app, ask, sessId, password)
            } catch (_: Throwable) {
                // never logged: an error's text could carry what you typed
            } finally {
                pending?.finish()
            }
        }.start()
    }
}
