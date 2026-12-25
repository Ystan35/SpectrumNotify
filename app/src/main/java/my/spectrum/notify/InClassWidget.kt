package my.spectrum.notify

import android.content.Context
import android.content.Intent
import android.widget.RemoteViews

/**
 * Home-screen widget while a class of yours runs: the time left, whether you are signed, and Mark me present. Drawing it
 * reads saved data only; signing happens only at your tap, by the notification button's own broadcast.
 */
class InClassWidget : SceneWidget() {
    override fun views(p: Pass, id: Int, wDp: Int, hDp: Int): RemoteViews = AppWidgets.draw(p, face(p, wDp >= 250, wDp), wDp, hDp)

    /** The bar moves every five minutes while a class runs; else it waits for the next start. */
    override fun nextChange(p: Pass): Long? {
        val running = running(p)
        return if (running != null) minOf(p.now + 300, running.end) else p.overview.classes.firstOrNull { it.start > p.now }?.start
    }

    /** The class on now ([Checker.overview] leaves out No class); of two at once, the one still to sign. */
    private fun running(p: Pass): Checker.ClassItem? {
        val on = p.overview.classes.filter { p.now >= it.start && p.now < it.end }
        return on.firstOrNull { !Attendance.marked(p.ctx, it.code.ifEmpty { it.course }, it.start) } ?: on.firstOrNull()
    }

    internal fun face(p: Pass, wide: Boolean, wDp: Int = 180): Face {
        if (!p.loggedIn) return AppWidgets.loggedOut(p)
        val ctx = p.ctx
        val c = running(p) ?: return between(p, wide)
        val key = c.code.ifEmpty { c.course }
        val course = Shorts.display(ctx, c.course)
        val done = ((p.now - c.start).toFloat() / maxOf(1L, c.end - c.start)).coerceIn(0f, 1f)
        val check = Attendance.lastCheck(ctx, key, c.start)
        // "1:29:44 left" in the chip's 14sp is about 5.2 letters wide per sp; too narrow for that and the word goes, not the time
        val short = if (5.2f * 14 * p.font + 16 <= wDp - 12) "%s left" else "%s"
        fun face(state: String = "", ink: Ink = Ink.QUIET, signed: String = "", main: Tap? = null, more: Tap? = null) = Face(
            title = course, countTo = c.end, countFormat = if (wide) "ends in %s" else short,
            state = state, stateInk = ink, progress = done, signed = signed, main = main, more = more, buttonFirst = true,
        )
        if (Attendance.marked(ctx, key, c.start))
            return face(signed = if (check == null || check.status.equals("Absent", true)) "Signed" else "Signed at ${hhmm(check.at)}")

        // Attendance: the app's own screen, else the course page; neither signs anything by itself
        fun attendance(label: String = "Attendance"): Tap {
            val screen = AttendanceScreen.intent(ctx, c)
            val page = if (screen != null) "" else Links.linksForCourse(ctx, key, c.courseId, Links.groupTokens(c.name)).third.ifEmpty { c.courseUrl }
            val tap = when {
                screen != null -> p.activity(ATTENDANCE, screen)
                page.isNotEmpty() -> p.view(PAGE, page)
                else -> p.app()
            }
            return Tap(label, tap, "$label, $course")
        }
        // null: Mark me present is off, or this course cannot be signed from the app
        val a = AttendanceMark.forClass(ctx, c)
        if (a == null || !Work.confirmed(ctx) || !AttendanceMark.canTap(ctx, a, p.now)) return face(main = attendance())

        fun mark() = Tap("Mark me present", AttendanceMark.markTap(ctx, a), "Mark me present, $course")
        val said = said(ctx, a)
        val absent = check?.status.equals("Absent", true)
        return when {
            said?.what?.startsWith("checking") == true && p.now - said.at < 60 -> face("Checking Spectrum…", more = attendance())
            said?.what?.endsWith("password needed") == true ->
                face("Password needed", main = attendance("Type the class password"))
            said?.what == "wrong class password" -> face("Wrong password", Ink.ERROR, main = attendance("Type the class password"))
            absent -> face("Shown as absent", Ink.ERROR, main = attendance())
            said?.what == "check your attendance" -> face("Check attendance", Ink.ERROR, main = attendance())
            said?.what == "attendance not signed" ->
                face("Not signed", Ink.ERROR, main = if (said.retry) mark() else attendance())
            else -> face("Not signed yet", main = mark())
        }
    }

    /** No class running: it says so and names the next one. No button that does nothing. */
    private fun between(p: Pass, wide: Boolean): Face {
        val timetable = Tap("Timetable", p.activity(TIMETABLE, Intent(p.ctx, TimetableActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP)), "Open the timetable")
        val next = p.overview.classes.firstOrNull { it.start > p.now }
            ?: return Face(p.ctx.getString(R.string.widget_no_class), more = timetable)
        val name = Shorts.display(p.ctx, next.course)
        val venue = Timetable.venueAt(p.ctx, next.code.ifEmpty { next.course }, next.start)
        val day = dayLabel(next.start)
        val whenIs = if (day == "Today") hhmm(next.start) else "$day ${hhmm(next.start)}"
        return Face(
            title = if (wide) "Next: $name" else "Next $whenIs",
            sub = (if (wide) listOf("$day ${hhmm(next.start)}", venue) else listOf(name, venue)).filter { it.isNotEmpty() }.joinToString(" · "),
            chip = if (wide) "No class now" else "No class",
            more = timetable,
        )
    }

    /** What the last tap on Mark me present was answered with, and when. */
    private data class Said(val what: String, val retry: Boolean, val at: Long)

    private fun said(ctx: Context, a: AttendanceMark.Ask): Said? {
        val v = ctx.getSharedPreferences("widgets", Context.MODE_PRIVATE).getString(saidKey(ctx, a), null)?.split('|') ?: return null
        return Said(v[0], v.getOrNull(1) == "true", v.getOrNull(2)?.toLongOrNull() ?: 0L)
    }

    companion object {
        private const val ATTENDANCE = 201
        private const val PAGE = 202
        private const val TIMETABLE = 203

        private fun saidKey(ctx: Context, a: AttendanceMark.Ask) = "att:${Work.userid(ctx)}:${a.id}"

        /** Called where the answer's notification is posted: keeps it and redraws, whichever button was tapped. */
        fun answered(ctx: Context, a: AttendanceMark.Ask, what: String, retry: Boolean) {
            try {
                val app = ctx.applicationContext
                val prefs = app.getSharedPreferences("widgets", Context.MODE_PRIVATE)
                val now = System.currentTimeMillis() / 1000
                val edit = prefs.edit().putString(saidKey(app, a), "$what|$retry|$now")
                // yesterday's answers are of no use
                prefs.all.forEach { (k, v) -> if (now - ((v as? String)?.substringAfterLast('|')?.toLongOrNull() ?: 0L) > 86400) edit.remove(k) }
                edit.apply()
                AppWidgets.updateSoon(app)
            } catch (_: Exception) { }
        }
    }
}
