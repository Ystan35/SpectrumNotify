package my.spectrum.notify

import android.content.Intent
import android.widget.RemoteViews

/**
 * Home-screen widget: the nearest work that is due and not handed in (late work you can still hand in counts). Hand in
 * only opens the app's own screen for it; nothing is sent from the widget. From saved data only.
 */
class HandInWidget : SceneWidget() {
    override fun views(p: Pass, id: Int, wDp: Int, hDp: Int): RemoteViews = AppWidgets.draw(p, face(p, wDp >= 250), wDp, hDp)

    /** The chip starts counting a day before, the work turns late, and "today" turns over at midnight. */
    override fun nextChange(p: Pass): Long? {
        val midnight = localDt(p.now).toLocalDate().plusDays(1).atStartOfDay(zone()).toEpochSecond()
        val due = waiting(p)
        return listOfNotNull(midnight, due?.ts, due?.ts?.minus(86400)).filter { it > p.now }.minOrNull()
    }

    private fun waiting(p: Pass): Checker.DueItem? = (Checker.lateDue(p.ctx, p.now) + p.overview.due)
        .filter { d ->
            Work.record(p.ctx, d.eventId)?.str("state") !in setOf("submitted", "attempted") &&
                !Checker.isTaskDone(p.ctx, d.name, d.eventId, d.ts)
        }
        .minByOrNull { it.ts }

    internal fun face(p: Pass, wide: Boolean): Face {
        if (!p.loggedIn) return AppWidgets.loggedOut(p)
        val ctx = p.ctx
        val d = waiting(p) ?: return nothing(p, wide)
        val left = d.ts - p.now
        val day = dayLabel(d.ts).let { if (it == "Today" || it == "Tomorrow") it.lowercase() else it }
        val due = if (left <= 0) Work.lateNote(Work.record(ctx, d.eventId), p.now) else "$day ${hhmm(d.ts)}"
        val course = if (d.course.isEmpty()) "" else Shorts.display(ctx, d.course)
        val days = (left + 43200) / 86400
        val handIn = d.mod == "assign"
        val label = if (handIn) "Hand in" else "Open"
        val tap = when {
            handIn -> p.activity(HAND_IN, SubmitActivity.intent(ctx, d).addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP))
            d.url.isNotEmpty() -> p.view(OPEN, d.url)
            else -> p.app()
        }
        return Face(
            title = d.name,
            sub = listOf(if (wide) course else "", due).filter { it.isNotEmpty() }.joinToString(" · "),
            chip = when {
                left <= 0 -> "Late"
                left < 86400 -> ""
                wide -> "$days days left"
                else -> "$days days"
            }.let { if (days == 1L) it.replace("days", "day") else it },
            chipInk = if (left < 86400) Ink.DUE else Ink.TEXT,
            countTo = if (left in 1L until 86400L) d.ts else 0L,
            countFormat = "%s left",
            main = Tap(label, tap, "$label, ${d.name}"),
            buttonFirst = true,
        )
    }

    /** All handed in: what went in today, else a calm "Nothing to hand in". */
    private fun nothing(p: Pass, wide: Boolean): Face {
        val sent = TodayList.of(p.ctx, p.now, p.overview.due).lastOrNull { it.handedIn > 0 }
        val d = sent?.due ?: return Face(
            "Nothing to hand in", if (wide) "No assignments are waiting for you" else "All caught up", big = true,
        )
        val view = Tap("View", if (d.url.isNotEmpty()) p.view(VIEW, d.url) else p.app(), "View ${d.name}")
        return Face(d.name, "Handed in ${hhmm(sent.handedIn)}", chip = "Handed in", chipInk = Ink.SIGNED, more = view)
    }

    private companion object {
        const val HAND_IN = 301
        const val OPEN = 302
        const val VIEW = 303
    }
}
