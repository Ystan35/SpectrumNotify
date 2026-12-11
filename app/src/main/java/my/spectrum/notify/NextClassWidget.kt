package my.spectrum.notify

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.widget.RemoteViews

/**
 * Home-screen widget: the next class (course, time, countdown), from cached data only.
 * Refreshes after every background check, class alarm, boot, daily, and at each class start and end (an inexact alarm);
 * the countdown ticks by itself in between. No network of its own.
 */
class NextClassWidget : AppWidgetProvider() {
    override fun onUpdate(ctx: Context, mgr: AppWidgetManager, ids: IntArray) {
        update(ctx, mgr, ids)
    }

    override fun onAppWidgetOptionsChanged(ctx: Context, mgr: AppWidgetManager, id: Int, options: android.os.Bundle) {
        update(ctx, mgr, intArrayOf(id))
    }

    override fun onReceive(ctx: Context, intent: Intent) {
        // a class started or ended: redraw the label and the countdown (Q8)
        if (intent.action == ACTION_TICK) { try { updateAll(ctx) } catch (_: Exception) { } ; return }
        super.onReceive(ctx, intent)
    }

    companion object {
        /** Refresh every placed widget. Safe to call from anywhere (poll end, alarms, boot). */
        fun updateAll(ctx: Context) {
            val mgr = AppWidgetManager.getInstance(ctx)
            val ids = mgr.getAppWidgetIds(ComponentName(ctx, NextClassWidget::class.java))
            if (ids.isNotEmpty()) update(ctx, mgr, ids)
        }

        const val ACTION_TICK = "my.spectrum.notify.WIDGET_TICK"

        /** Which lines a widget of [hDp]×[wDp] shows at the phone's [font] scale (B8, B9). */
        data class Plan(
            val compact: Boolean,          // 2 lines: course, then time and countdown
            val label: Boolean,
            val countdownOwnLine: Boolean,
            val countdownInline: Boolean,
            val timeInline: Boolean,       // the start time before an inline countdown (dropped when the line is too narrow)
            val room: Boolean,
            val buttons: Boolean,
        )

        /**
         * Lines are dropped in this order until the rest fits: the room goes, the countdown joins the time line, the label
         * goes; the buttons stay whole. Under 110dp the widget is compact: the course, then "15:30 · ends in 1:12:05".
         * Heights are estimates in dp of each line at 1x font (text lines grow with [font]).
         */
        fun plan(hDp: Int, wDp: Int, font: Float, countdown: Boolean, hasRoom: Boolean, hasButtons: Boolean): Plan {
            val f = font.coerceAtLeast(1f)
            // "15:30 · ends in 1:12:05" at 13sp: about half an em a character
            val inlineFits = 23 * 0.5f * 13 * f <= wDp - 24
            if (hDp < 110) return Plan(true, false, false, countdown, !countdown || inlineFits, false, false)
            val pad = 24f; val label = 16 * f; val course = 24 * f + 2; val time = 18 * f + 2
            val cd = 16 * f + 2; val room = 17 * f + 4; val actions = if (hasButtons) 46f else 0f
            var own = countdown; var showRoom = hasRoom; var showLabel = true
            // a few dp kept spare: launchers round sizes, and a cut button is worse than a hidden line
            val room4 = hDp - 2
            fun need() = pad + (if (showLabel) label else 0f) + course + time + (if (own) cd else 0f) + (if (showRoom) room else 0f) + actions
            if (need() > room4) showRoom = false
            if (need() > room4) own = false
            if (need() > room4) showLabel = false
            val buttons = hasButtons && need() <= room4
            return Plan(false, showLabel, own, countdown && !own, !countdown || own || inlineFits, showRoom, buttons)
        }

        /** Redraw at the next class start or end (inexact, so no extra battery), when the label and countdown change (Q8). */
        private fun scheduleTick(ctx: Context, atSec: Long) {
            val am = ctx.getSystemService(Context.ALARM_SERVICE) as? android.app.AlarmManager ?: return
            val pi = PendingIntent.getBroadcast(ctx, 7, Intent(ctx, NextClassWidget::class.java).setAction(ACTION_TICK),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
            try { am.set(android.app.AlarmManager.RTC, atSec * 1000 + 5_000, pi) } catch (_: Exception) { }
        }

        /** A countdown the launcher ticks by itself, to [targetSec]. */
        private fun countdown(v: RemoteViews, id: Int, targetSec: Long, nowSec: Long, format: String) {
            v.setChronometer(id, android.os.SystemClock.elapsedRealtime() + (targetSec - nowSec) * 1000, format, true)
            v.setChronometerCountDown(id, true)
        }

        private fun update(ctx: Context, mgr: AppWidgetManager, ids: IntArray) {
            val open = PendingIntent.getActivity(
                ctx, 0,
                Intent(ctx, MainActivity::class.java)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            )
            val loggedIn = Prefs(ctx).token.isNotEmpty()
            // the next class still to come or running: today's, else tomorrow's first (shown under "Tomorrow")
            val next = try { Checker.overview(ctx).classes.firstOrNull() } catch (_: Exception) { null }
            val font = ctx.resources.configuration.fontScale
            val now = System.currentTimeMillis() / 1000
            if (loggedIn && next != null) scheduleTick(ctx, if (now >= next.start) next.end else next.start)
            for (id in ids) {
                val opts = mgr.getAppWidgetOptions(id)
                val hDp = opts.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_HEIGHT, 72)
                val wDp = opts.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH, 110)
                val v = RemoteViews(ctx.packageName, R.layout.widget_next_class)
                v.setOnClickPendingIntent(R.id.widget_root, open)
                for (gone in listOf(R.id.widget_count_inline, R.id.widget_countdown, R.id.widget_location_row))
                    v.setViewVisibility(gone, android.view.View.GONE)
                if (!loggedIn || next == null) {
                    // one line each, so a short widget never cuts it (B8)
                    val compact = hDp < 110
                    v.setTextViewText(R.id.widget_label, if (!loggedIn) "Spectrum Notify" else "All clear")
                    v.setViewVisibility(R.id.widget_label, if (compact) android.view.View.GONE else android.view.View.VISIBLE)
                    v.setTextViewText(R.id.widget_course, ctx.getString(if (!loggedIn) R.string.widget_not_logged_in else R.string.widget_no_class))
                    v.setTextViewTextSize(R.id.widget_course, android.util.TypedValue.COMPLEX_UNIT_SP, if (compact) 14f else 16f)
                    v.setInt(R.id.widget_course, "setMaxLines", if (compact) 1 else 2)
                    v.setViewVisibility(R.id.widget_time_row, android.view.View.GONE)
                    v.setViewVisibility(R.id.widget_actions, android.view.View.GONE)
                    mgr.updateAppWidget(id, v)
                    continue
                }
                val live = now >= next.start
                val day = dayLabel(next.start)
                val today = day == "Today"
                val key = next.code.ifEmpty { next.course }
                // location: user override -> online auto -> catalog room
                val venue = Timetable.venueAt(ctx, key, next.start)
                val p = plan(hDp, wDp, font, countdown = live || today, hasRoom = venue.isNotEmpty(), hasButtons = true)
                // sentence case, and "Today" / "Tomorrow" as on Home (D11)
                v.setTextViewText(R.id.widget_label, when { live -> "Happening now"; day == "Tomorrow" -> "Tomorrow"; else -> "Up next" })
                v.setViewVisibility(R.id.widget_label, if (p.label) android.view.View.VISIBLE else android.view.View.GONE)
                v.setTextViewText(R.id.widget_course, Shorts.display(ctx, next.course))
                v.setViewVisibility(R.id.widget_time_row, android.view.View.VISIBLE)
                val range = "${hhmm(next.start)}–${hhmm(next.end)}"
                val target = if (live) next.end else next.start
                val inline = p.countdownInline
                v.setTextViewText(R.id.widget_time, when {
                    inline && !p.timeInline -> ""
                    inline -> "${hhmm(next.start)} · "
                    p.compact -> (if (today) "" else "$day ") + hhmm(next.start)
                    day == "Tomorrow" -> range
                    // too narrow for "Today · 20:30–22:30" at this font: the time matters more than the word Today
                    today && ("$day · $range").length * 0.5f * 13 * font.coerceAtLeast(1f) > wDp - 24 -> range
                    else -> "$day · $range"
                })
                v.setViewVisibility(R.id.widget_time, if (inline && !p.timeInline) android.view.View.GONE else android.view.View.VISIBLE)
                if (inline) {
                    // starting the line, it starts with a capital
                    countdown(v, R.id.widget_count_inline, target, now,
                        if (p.timeInline) (if (live) "ends in %s" else "starts in %s") else (if (live) "Ends in %s" else "Starts in %s"))
                    v.setViewVisibility(R.id.widget_count_inline, android.view.View.VISIBLE)
                }
                if (p.countdownOwnLine) {
                    countdown(v, R.id.widget_countdown, target, now, if (live) "Ends in %s" else "Starts in %s")
                    v.setViewVisibility(R.id.widget_countdown, android.view.View.VISIBLE)
                }
                // the app's own pin (or laptop) icon, not an emoji (D11)
                if (p.room) {
                    v.setImageViewResource(R.id.widget_location_icon, if (venue == "Online") R.drawable.ic_laptop else R.drawable.ic_place)
                    v.setTextViewText(R.id.widget_location, venue)
                    v.setViewVisibility(R.id.widget_location_row, android.view.View.VISIBLE)
                }
                val inRoom = venue.isNotEmpty() && venue != "Online"
                run {
                        // buttons, shown only when the widget has room for them whole (2x2 and up):
                        // Join / Attend / Page — the same resolver the app screens use
                        if (!p.buttons) {
                            v.setViewVisibility(R.id.widget_actions, android.view.View.GONE)
                        } else {
                            v.setViewVisibility(R.id.widget_actions, android.view.View.VISIBLE)
                            val (meeting, _, coursePage) = Links.linksForCourse(ctx, key, next.courseId, Links.groupTokens(next.name), preferLec = Links.prefOf(ctx, next), day = localDt(next.start).dayOfWeek.value, startMin = localDt(next.start).let { it.hour * 60 + it.minute }, endMin = localDt(next.end).let { it.hour * 60 + it.minute }, online = Timetable.onlineAt(ctx, key, next.start))
                            // a class known to be in a room gets no Join, as on Home
                            if (meeting.isNotEmpty() && !inRoom) {
                                v.setTextViewText(R.id.widget_meeting, "Join")
                                v.setOnClickPendingIntent(
                                    R.id.widget_meeting,
                                    PendingIntent.getActivity(
                                        ctx, 2,
                                        Intent(Intent.ACTION_VIEW, android.net.Uri.parse(meeting))
                                            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                                        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
                                    ),
                                )
                                v.setViewVisibility(R.id.widget_meeting, android.view.View.VISIBLE)
                            } else {
                                v.setViewVisibility(R.id.widget_meeting, android.view.View.GONE)
                            }
                            val attUrl = Links.attendanceFor(ctx, next).ifEmpty { next.courseUrl }
                            if (attUrl.isNotEmpty()) {
                                v.setTextViewText(R.id.widget_attendance, "Attend ↗")
                                v.setOnClickPendingIntent(
                                    R.id.widget_attendance,
                                    PendingIntent.getActivity(
                                        ctx, 1,
                                        Intent(Intent.ACTION_VIEW, android.net.Uri.parse(attUrl))
                                            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                                        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
                                    ),
                                )
                                v.setViewVisibility(R.id.widget_attendance, android.view.View.VISIBLE)
                            } else {
                                v.setViewVisibility(R.id.widget_attendance, android.view.View.GONE)
                            }
                            if (coursePage.isNotEmpty()) {
                                v.setTextViewText(R.id.widget_coursepage, "Page")
                                v.setOnClickPendingIntent(
                                    R.id.widget_coursepage,
                                    PendingIntent.getActivity(
                                        ctx, 3,
                                        Intent(Intent.ACTION_VIEW, android.net.Uri.parse(coursePage))
                                            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                                        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
                                    ),
                                )
                                v.setViewVisibility(R.id.widget_coursepage, android.view.View.VISIBLE)
                            } else {
                                v.setViewVisibility(R.id.widget_coursepage, android.view.View.GONE)
                            }
                        }
                }
                mgr.updateAppWidget(id, v)
            }
        }
    }
}
