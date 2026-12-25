package my.spectrum.notify

import android.widget.RemoteViews

/**
 * Home-screen widget: the next class (countdown, course, time and room) with Attendance and Course page, or Join class
 * for an online one. From saved data only.
 */
class NextClassWidget : SceneWidget() {
    override fun views(p: Pass, id: Int, wDp: Int, hDp: Int): RemoteViews =
        AppWidgets.draw(p, face(p, wDp >= 250), wDp, hDp)

    override fun nextChange(p: Pass): Long? = p.overview.classes.firstOrNull()?.let { if (p.now >= it.start) it.end else it.start }

    internal fun face(p: Pass, wide: Boolean): Face {
        if (!p.loggedIn) return AppWidgets.loggedOut(p)
        val ctx = p.ctx
        val next = p.overview.classes.firstOrNull() ?: return Face(ctx.getString(R.string.widget_no_class), big = true)
        val live = p.now >= next.start
        val day = dayLabel(next.start)
        val key = next.code.ifEmpty { next.course }
        val venue = Timetable.venueAt(ctx, key, next.start)
        val time = if (wide) "${hhmm(next.start)} to ${hhmm(next.end)}" else hhmm(next.start)
        val at = localDt(next.start)
        val until = localDt(next.end)
        val (meeting, _, coursePage) = Links.linksForCourse(
            ctx, key, next.courseId, Links.groupTokens(next.name), preferLec = Links.prefOf(ctx, next), day = at.dayOfWeek.value,
            startMin = at.hour * 60 + at.minute, endMin = until.hour * 60 + until.minute, online = Timetable.onlineAt(ctx, key, next.start),
        )
        val course = Shorts.display(ctx, next.course)
        val attUrl = Links.attendanceFor(ctx, next).ifEmpty { next.courseUrl }
        val screen = AttendanceScreen.intent(ctx, next)
        val attend = if (attUrl.isEmpty()) null else
            Tap("Attendance", screen?.let { p.activity(VIEW_ATTENDANCE, it) } ?: p.view(VIEW_ATTENDANCE, attUrl), "Attendance, $course")
        val page = if (coursePage.isEmpty()) null else Tap("Course page", p.view(VIEW_PAGE, coursePage), "Course page, $course")
        // a class in a room, recorded or off has no Join, as on Home
        val online = venue.isEmpty() || venue == "Online"
        val join = if (meeting.isEmpty() || !online) null else Tap(
            "Join class",
            AttendanceMark.forClass(ctx, next)?.let { p.activity(VIEW_MEETING, AttendanceMark.joinIntent(ctx, it, meeting)) }
                ?: p.view(VIEW_MEETING, meeting),
            "Join class, $course",
        )
        val main = join ?: attend
        val countTo = if (live) next.end else next.start
        val soon = countTo - p.now < 86400
        return Face(
            title = course,
            sub = listOf(if (day == "Today") time else "$day $time", venue).filter { it.isNotEmpty() }.joinToString(" · "),
            chip = if (soon) "" else day,
            countTo = if (soon) countTo else 0L,
            countFormat = if (live) "ends in %s" else "in %s",
            main = main,
            more = page.takeIf { main == null || wide },
        )
    }

    private companion object {
        const val VIEW_MEETING = 101
        const val VIEW_ATTENDANCE = 102
        const val VIEW_PAGE = 103
    }
}
