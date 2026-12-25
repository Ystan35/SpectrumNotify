package my.spectrum.notify

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

/**
 * Your marks and feedback as Spectrum's user grade report has them, in their own prefs file "marks". A mark is never put
 * in state.json, the notification log, a log line, a backup or Oli. Cleared at Log out ([Work.forget]).
 */
object Marks {
    private const val GRADES = "gradereport_user_get_grade_items"
    private const val AGAIN = 12 * 3600L

    private fun sp(ctx: Context) = ctx.getSharedPreferences("marks", Context.MODE_PRIVATE)

    /**
     * One course: "checked" (when last asked), "asOf" (when Spectrum last answered), "open" (false = its gradebook is not available) and "items" (absent until
     * first read). An item: id, name, type, module, instance, mark ("" = not available), max, percent, feedback, at (when
     * graded), new (changed since the first read).
     */
    fun course(ctx: Context, courseId: Long): JSONObject? = sp(ctx).getString("c:$courseId", null)?.let { JSONObject(it) }

    /** What the course page shows: null = not offered by this Spectrum, or nothing read yet. */
    fun shown(ctx: Context, courseId: Long): JSONObject? =
        course(ctx, courseId)?.takeIf { Work.can(ctx, GRADES) && it.optLong("asOf") > 0L }

    /** Each attendance item that has a mark, as name to "92" (percent). Empty while the gradebook is closed. */
    fun attendance(course: JSONObject): List<Pair<String, String>> {
        if (!course.optBoolean("open")) return emptyList()
        return course.optJSONArray("items")?.objs().orEmpty().filter { it.str("module") == "attendance" }.mapNotNull { item ->
            val percent = item.str("percent").replace("%", "").replace(',', '.').trim().toBigDecimalOrNull() ?: return@mapNotNull null
            item.str("name") to percent.stripTrailingZeros().toPlainString()
        }
    }

    /**
     * At most one course per check, each at most twice a day, the longest unread first. Never near a class or without
     * this check's calendar: reading a report can leave a course log entry ([Work.nearClass]).
     */
    fun check(ctx: Context, api: Moodle, session: Int, st: State, userid: Long, now: Long, calendarRead: Boolean) {
        if (!calendarRead || !Work.can(ctx, GRADES)) return
        val (cid, saved) = (st.j.optJSONArray("courses")?.objs() ?: return)
            .filter { !Courses.isPast(it, now) }
            .filter { !Work.nearClass(ctx, Work.clock(), Timetable.courseCode(it), st) }
            .map { it.optLong("id") to (course(ctx, it.optLong("id")) ?: JSONObject()) }
            .filter { now - it.second.optLong("checked") >= AGAIN }
            .minByOrNull { it.second.optLong("checked") } ?: return
        saved.put("checked", now)
        try {
            val report = api.obj(GRADES, mapOf("courseid" to cid, "userid" to userid)).optJSONArray("usergrades")?.optJSONObject(0)
            saved.put("open", report != null).put("asOf", now)
            if (report != null) saved.put("items", items(report, saved.optJSONArray("items")))
        } catch (_: MoodleException) {
            saved.put("open", false).put("asOf", now)
        } catch (_: Exception) {}   // lost: the try still counts towards twice a day
        Work.ifCurrent(session) { sp(ctx).edit().putString("c:$cid", saved.toString()).apply() }
    }

    /** [old] null = the first read: everything counts as already seen. */
    private fun items(report: JSONObject, old: JSONArray?): JSONArray {
        val before = old?.objs()?.associateBy { it.optLong("id") }
        return jobjs(report.optJSONArray("gradeitems")?.objs().orEmpty().map { g ->
            val hidden = g.optBoolean("gradeishidden") || g.optBoolean("gradehiddenbydate")
            val mark = if (hidden || g.isNull("graderaw")) "" else unesc(g.str("gradeformatted"))
            val feedback = if (hidden) "" else g.str("feedback")
            val was = before?.get(g.optLong("id"))
            val shows = mark.isNotEmpty() || feedback.isNotEmpty()
            val changed = before != null && (was?.str("mark") != mark || was?.str("feedback") != feedback)
            JSONObject().put("id", g.optLong("id")).put("name", unesc(g.str("itemname"))).put("type", g.str("itemtype"))
                .put("module", g.str("itemmodule")).put("instance", g.optLong("iteminstance")).put("mark", mark)
                .put("max", g.optDouble("grademax", 0.0)).put("percent", if (mark.isEmpty()) "" else g.str("percentageformatted"))
                .put("feedback", feedback).put("at", g.optLong("gradedategraded"))
                .put("new", shows && (changed || was?.optBoolean("new") == true))
        })
    }
}
