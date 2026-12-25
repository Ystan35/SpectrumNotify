package my.spectrum.notify

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.time.format.DateTimeFormatter
import java.util.Locale

/** What the app knows about your own work on Spectrum (prefs "work"), and when it may ask for more. */
object Work {
    private const val MARGIN = 15 * 60L
    const val STATUS = "mod_assign_get_submission_status"
    private const val ASSIGNMENTS = "mod_assign_get_assignments"
    /** Moodle 5 renamed it; whichever this Spectrum lists. Plain reads: no view or start function is ever called. */
    private val QUIZ_ATTEMPTS = listOf("mod_quiz_get_user_quiz_attempts", "mod_quiz_get_user_attempts")
    private const val PER_CHECK = 2
    /** How far back a late task is still looked at. */
    const val LATE_WINDOW = 14 * 86400L

    private fun sp(ctx: Context) = ctx.getSharedPreferences("work", Context.MODE_PRIVATE)

    // ------------------------------------------------------------ what this Spectrum offers

    /** The function names in the site-info reply. */
    fun saveFunctions(ctx: Context, info: JSONObject) {
        val a = info.optJSONArray("functions") ?: return
        sp(ctx).edit().putStringSet("functions", a.objs().map { it.str("name") }.toSet()).apply()
    }

    /** Not listed, or not known yet: the feature that needs [function] stays off. */
    fun can(ctx: Context, function: String): Boolean = function in sp(ctx).getStringSet("functions", emptySet())!!

    // ------------------------------------------------------------ class time

    /** Read as each question is about to go out: a check can run for minutes. Tests set it. */
    var clock: () -> Long = { System.currentTimeMillis() / 1000 }

    /**
     * True from 15 minutes before to 15 minutes after any class. When no class of [course] is known from any source,
     * 08:00-22:00 counts as class time for it too. Reading marks or submission status can leave a course log entry,
     * which during class could sign you present, so more is safer: ignored and removed classes and weeks off count.
     */
    fun nearClass(ctx: Context, now: Long, course: String, st: State = State.readOnly(ctx)): Boolean {
        val today = localDt(now).toLocalDate()
        val midnight = today.atStartOfDay(zone()).toEpochSecond()
        val known = HashSet<String>()
        val times = ArrayList<Pair<Long, Long>>()
        for (e in attendance(st, "cal") + attendance(st, "calEnded")) {
            known.add(Timetable.courseCode(e.optJSONObject("course")))
            times.addAll(sessionTimes(ctx, e))
        }
        // the weekly classes learned from Spectrum, and your own
        for (slot in Timetable.learned(st) + Timetable.manual(ctx)) {
            known.add(Timetable.courseCode(JSONObject().put("shortname", slot.course)))
            if (slot.day != today.dayOfWeek.value) continue
            for ((start, end) in listOfNotNull(slot.start to slot.end, Timetable.timeOverride(ctx, slot.key))) {
                times.add(midnight + start * 60L to midnight + end * 60L)
            }
        }
        // "Class" is what a course with no readable name comes back as: never known, whatever else is called that
        return times.any { near(now, it) } || ((course == "Class" || course !in known) && localDt(now).hour in 8..21)
    }

    /**
     * Spectrum's new calendar leaves ended sessions out: those the guard still counts are kept aside. Call before "cal"
     * is replaced.
     */
    fun keepEnded(ctx: Context, st: State, now: Long) {
        val kept = (attendance(st, "cal") + attendance(st, "calEnded")).distinctBy { it.optLong("id") }
            .filter { e -> sessionTimes(ctx, e).any { near(now, it) } }
        st.j.put("calEnded", jobjs(kept))
    }

    private fun attendance(st: State, key: String) =
        st.j.optJSONArray(key)?.objs().orEmpty().filter { Checker.isAttEvent(it) }

    /** Both times: Spectrum's own drives its automatic marking, your corrected one is when you sit there. */
    private fun sessionTimes(ctx: Context, e: JSONObject): List<Pair<Long, Long>> {
        val start = e.optLong("timestart")
        val length = e.optLong("timeduration").takeIf { it > 0L } ?: 3600L
        return listOf(start to start + length, Alerts.classTimes(ctx, e))
    }

    private fun near(now: Long, times: Pair<Long, Long>) = now >= times.first - MARGIN && now <= times.second + MARGIN

    private fun courseOf(e: JSONObject) = Timetable.courseCode(e.optJSONObject("course"))

    // ------------------------------------------------------------ what you handed in

    /**
     * One task: state ("submitted", "attempted", "late", "closed"), name, course, url, due, handedIn, extension,
     * cutoff (0 = none given, -1 = not known), checked.
     */
    fun record(ctx: Context, eventId: Long): JSONObject? = sp(ctx).getString("task:$eventId", null)?.let { JSONObject(it) }

    fun records(ctx: Context): List<JSONObject> =
        sp(ctx).all.filterKeys { it.startsWith("task:") }.values.map { JSONObject(it as String) }

    /** Late work that can still be handed in, as far as the app knows. */
    fun stillOpen(ctx: Context, eventId: Long, now: Long): Boolean {
        val r = record(ctx, eventId) ?: return true
        val closes = r.optLong("cutoff")
        return r.str("state") == "late" && (closes <= 0 || maxOf(closes, r.optLong("extension")) > now)
    }

    /** What to say about late work: the extension while it runs, else that it is late and when it closes. */
    fun lateNote(r: JSONObject?, now: Long): String {
        val extension = r?.optLong("extension") ?: 0L
        val closes = r?.optLong("cutoff") ?: -1L
        return when {
            extension > now -> "Extended to " + fmtTime(extension)
            closes > 0 -> "Late, closes " + fmtTime(closes)
            closes == 0L -> "Late, no closing date given"
            else -> "Late"
        }
    }

    /** "22 Dec, 14:05" */
    fun stamp(ts: Long): String = localDt(ts).format(DateTimeFormatter.ofPattern("d MMM, HH:mm", Locale.ENGLISH))

    /** What the app knows about this task, for its row; "" = nothing. [assignId] 0 = not an assignment. */
    fun note(ctx: Context, eventId: Long, assignId: Long, late: Boolean, now: Long): String {
        val r = record(ctx, eventId)
        return when (r?.str("state")) {
            "submitted" -> r.optLong("handedIn").let { if (it > 0) "Submitted " + stamp(it) else "Submitted" }
            "attempted" -> "Attempted"
            else -> {
                // with the time it was seen: it may have been handed in since, through a browser say
                val seen = sp(ctx).getLong("draft:$assignId", 0L)
                val today = localDt(seen).toLocalDate() == localDt(now).toLocalDate()
                listOfNotNull(
                    lateNote(r, now).takeIf { late },
                    ("Draft at " + if (today) hhmm(seen) else stamp(seen)).takeIf { assignId > 0 && seen > 0 },
                ).joinToString(" · ")
            }
        }
    }

    /** Spectrum said [state] for this assignment: remember when it was seen as a draft, for its row. */
    private fun noteDraft(ctx: Context, session: Int, assignId: Long, state: String) = write(ctx, session) {
        if (state == "draft") putLong("draft:$assignId", clock()) else remove("draft:$assignId")
    }

    /** Handed in through the app: no longer a draft, without waiting for the next check. */
    fun clearDraft(ctx: Context, assignId: Long) = sp(ctx).edit().remove("draft:$assignId").apply()

    /** A task you hid stays hidden once late: the hide itself is forgotten when its due time passes. */
    fun hiddenWhenLate(ctx: Context, eventId: Long, hiddenNow: Boolean): Boolean {
        val set = sp(ctx).getStringSet("hiddenLate", emptySet())!!
        if (hiddenNow && "$eventId" !in set) sp(ctx).edit().putStringSet("hiddenLate", set + "$eventId").apply()
        return hiddenNow || "$eventId" in set
    }

    /**
     * Asked as a reminder goes out. Null = not asked. Anything unknown, or any error here, is "not a draft": the normal
     * reminder goes.
     */
    fun isDraft(ctx: Context, api: Moodle, session: Int, e: JSONObject, st: State): Boolean? = try {
        if (!can(ctx, STATUS) || nearClass(ctx, clock(), courseOf(e), st)) null
        else {
            val state = read(api, STATUS, mapOf("assignid" to e.optLong("instance")))?.let { Assignments.parseStatus(it).state }
            if (state != null) noteDraft(ctx, session, e.optLong("instance"), state)
            state == "draft"
        }
    } catch (_: Exception) { false }

    /**
     * Spectrum drops handed-in work from its list. Each task in [before] (the last check) that is not in [events] is
     * asked about once, and recorded only if Spectrum says it was handed in or attempted (a date moved far ahead also
     * takes it off the list). Each [late] assignment is asked once too, for an extension. At most [PER_CHECK] status
     * calls; near class, without this check's calendar, or over that, the rest wait. A lost connection waits too; a
     * refusal does not. [horizon]: a full reply was cut off, so anything due later may only be left out.
     */
    fun follow(
        ctx: Context, api: Moodle, session: Int, st: State, before: List<JSONObject>, events: List<JSONObject>,
        horizon: Long, late: List<JSONObject>, now: Long, calendarRead: Boolean,
    ) {
        val listed = events.map { it.optLong("id") }.toSet()
        val queue = LinkedHashMap<Long, JSONObject>()
        JSONArray(sp(ctx).getString("pending", "[]")).objs().forEach { queue[it.optLong("id")] = it }
        for (e in before) {
            val due = e.optLong("timesort")
            if (due < horizon && due > now - LATE_WINDOW && e.str("modulename") in setOf("assign", "quiz")) queue[e.optLong("id")] = e
        }
        for (id in listed) {
            queue.remove(id)
            // back on the list (a reopened attempt, a new date): no longer handed in
            val r = record(ctx, id) ?: continue
            if (r.str("state") in setOf("submitted", "attempted") && !r.optBoolean("listed")) write(ctx, session) { remove("task:$id") }
        }
        var calls = 0
        val lost = ArrayList<JSONObject>()
        val i = queue.values.iterator()
        while (i.hasNext()) {
            val e = i.next()
            val quiz = e.str("modulename") == "quiz"
            val function = if (quiz) QUIZ_ATTEMPTS.firstOrNull { can(ctx, it) } else STATUS.takeIf { can(ctx, it) }
            if (function != null && e.optLong("timesort") > now - LATE_WINDOW) {
                if (!calendarRead || calls >= PER_CHECK || nearClass(ctx, clock(), courseOf(e), st)) continue   // stays queued
                calls++
                try {
                    if (quiz) recordAttempt(ctx, api, session, function, e, now) else recordHandIn(ctx, api, session, e, now)
                } catch (_: Exception) {
                    lost.add(e)
                }
            }
            i.remove()
        }
        // to the back, so one that keeps failing does not hold up the others
        lost.forEach { queue[it.optLong("id")] = it }
        val cutoffs = HashMap<Long, JSONObject?>()
        for (e in late) {
            if (record(ctx, e.optLong("id")) != null) continue
            if (!calendarRead || !can(ctx, STATUS) || calls >= PER_CHECK) break
            if (nearClass(ctx, clock(), courseOf(e), st)) continue
            calls++
            try {
                val last = read(api, STATUS, mapOf("assignid" to e.optLong("instance")))?.optJSONObject("lastattempt")
                val state = if (last == null) "" else Assignments.parseStatus(JSONObject().put("lastattempt", last)).state
                if (last != null) noteDraft(ctx, session, e.optLong("instance"), state)
                when {
                    // refused: what is not known stays not known
                    last == null -> save(ctx, session, e, "late", now, cutoff = -1L)
                    // Spectrum still lists it, so being listed does not mean reopened
                    state == "submitted" -> save(ctx, session, e, "submitted", now, listed = true)
                    !last.optBoolean("canedit", true) -> save(ctx, session, e, "closed", now)
                    else -> save(ctx, session, e, "late", now, cutoff = cutoffOf(ctx, api, e, cutoffs), extension = last.optLong("extensionduedate"))
                }
            } catch (_: Exception) {}   // lost: asked again next check
        }
        val old = records(ctx).filter { it.optLong("due") < now - 30 * 86400 }
        // off Spectrum's list: nothing left to call a draft
        val assignments = events.filter { it.str("modulename") == "assign" }.map { it.optLong("instance") }.toSet()
        val gone = sp(ctx).all.keys.filter { it.startsWith("draft:") && it.substringAfter(':').toLong() !in assignments }
        write(ctx, session) {
            gone.forEach { remove(it) }
            putString("pending", JSONArray(queue.values).toString())
            old.forEach { remove("task:" + it.optLong("id")) }
        }
    }

    /** A plain read. Null = Spectrum refused it; a lost connection throws. */
    private fun read(api: Moodle, function: String, params: Map<String, Any>): JSONObject? =
        try { api.obj(function, params) } catch (_: MoodleException) { null }

    private fun recordHandIn(ctx: Context, api: Moodle, session: Int, e: JSONObject, now: Long) {
        val last = read(api, STATUS, mapOf("assignid" to e.optLong("instance")))?.optJSONObject("lastattempt") ?: return
        if (Assignments.parseStatus(JSONObject().put("lastattempt", last)).state != "submitted") return
        val sub = last.optJSONObject("teamsubmission") ?: last.optJSONObject("submission")
        save(ctx, session, e, "submitted", now, handedIn = sub?.optLong("timemodified") ?: 0L)
    }

    private fun recordAttempt(ctx: Context, api: Moodle, session: Int, function: String, e: JSONObject, now: Long) {
        val reply = read(api, function, mapOf("quizid" to e.optLong("instance"), "status" to "finished")) ?: return
        val done = reply.optJSONArray("attempts")?.objs().orEmpty().filter { it.str("state") == "finished" }
        if (done.isNotEmpty()) save(ctx, session, e, "attempted", now, handedIn = done.maxOf { it.optLong("timefinish") })
    }

    /** The assignment's closing date: 0 = none set, -1 = could not be read. One call per course, kept in [seen]. */
    private fun cutoffOf(ctx: Context, api: Moodle, e: JSONObject, seen: HashMap<Long, JSONObject?>): Long {
        val cid = e.optJSONObject("course")?.optLong("id") ?: return -1L
        if (!can(ctx, ASSIGNMENTS)) return -1L
        val reply = seen.getOrPut(cid) { read(api, ASSIGNMENTS, mapOf("courseids" to listOf(cid))) } ?: return -1L
        val a = reply.optJSONArray("courses")?.objs().orEmpty().flatMap { it.optJSONArray("assignments")?.objs().orEmpty() }
            .firstOrNull { it.optLong("id") == e.optLong("instance") } ?: return -1L
        return a.optLong("cutoffdate")
    }

    private fun save(
        ctx: Context, session: Int, e: JSONObject, state: String, now: Long,
        handedIn: Long = 0L, cutoff: Long = 0L, extension: Long = 0L, listed: Boolean = false,
    ) {
        val c = e.optJSONObject("course")
        val o = JSONObject().put("id", e.optLong("id")).put("state", state).put("name", unesc(e.str("name")))
            .put("course", c?.str("shortname").orEmpty()).put("courseid", c?.optLong("id") ?: 0L).put("url", e.str("url"))
            .put("due", e.optLong("timesort")).put("handedIn", handedIn).put("cutoff", cutoff).put("extension", extension)
            .put("checked", now).put("listed", listed)
        write(ctx, session) { putString("task:" + e.optLong("id"), o.toString()) }
    }

    /** Runs [save] unless [session] is over (Log out or another account since the check began). */
    @Synchronized
    fun ifCurrent(session: Int, save: () -> Unit) {
        if (session == generation) save()
    }

    private fun write(ctx: Context, session: Int, change: android.content.SharedPreferences.Editor.() -> Unit) =
        ifCurrent(session) { sp(ctx).edit().apply(change).apply() }

    // ------------------------------------------------------------ whose it is

    /** The saved Spectrum user id, 0 = not known yet. Takes no lock: NotifyLog and Todo ask while holding their own. */
    fun userid(ctx: Context): Long = sp(ctx).getLong("userid", 0L)

    private val claiming = Any()

    /**
     * The key in [p] that holds the signed-in account's [name]: "name:<userid>", or plain while no id is known. What an
     * earlier version left under the plain name moves to the first known account that has nothing of its own.
     */
    fun ownKey(ctx: Context, p: android.content.SharedPreferences, name: String): String {
        val id = userid(ctx)
        if (id == 0L) return name
        val own = "$name:$id"
        synchronized(claiming) {
            if (!p.contains(own) && p.contains(name)) {
                val e = p.edit().remove(name)
                when (val v = p.all[name]) {
                    is String -> e.putString(own, v)
                    is Long -> e.putLong(own, v)
                }
                e.apply()
            }
        }
        return own
    }

    /** Goes up at Log out and on an account change, so a check that started before cannot save what it read. */
    @Volatile
    private var generation = 0

    fun session(): Int = generation

    /** Log out: work and marks belong to that account. Its id is kept, to tell a different account next time. */
    @Synchronized
    fun forget(ctx: Context) {
        generation++
        val id = sp(ctx).getLong("userid", 0L)
        sp(ctx).edit().clear().putLong("userid", id).apply()
        ctx.getSharedPreferences("marks", Context.MODE_PRIVATE).edit().clear().apply()
        KeptNotes.forget(ctx)
    }

    /** A new login: whose it is stays unknown until Spectrum has said, and nothing signs by itself till then. */
    fun unconfirmed(ctx: Context) = sp(ctx).edit().putBoolean("unchecked", true).apply()
    fun confirmed(ctx: Context): Boolean = !sp(ctx).getBoolean("unchecked", false)

    /**
     * The signed-in Spectrum user is [userid]. A different one clears the old work, marks, attendance results, ticks and
     * what was learned from Spectrum (state.json). To-do list and notification history are saved per id, so nothing is moved. Returns the session to save under: [session] as given, or the new one after clearing.
     */
    @Synchronized
    fun account(ctx: Context, userid: Long, session: Int = generation): Int {
        if (userid == 0L || session != generation) return session
        val old = sp(ctx).getLong("userid", 0L)
        // the other account's switches go before the new one counts as known
        if (old != 0L && old != userid) Attendance.forgetAuto(ctx)
        sp(ctx).edit().remove("unchecked").apply()
        if (old == userid) return session
        if (old != 0L) {
            forget(ctx)
            Attendance.forget(ctx)
            // what is still under the plain names is the old account's: take it over before the id changes
            NotifyLog.claim(ctx)
            Todo.key(ctx)
            Notes.key(ctx)
            Notes.eventsKey(ctx)
            Prefs(ctx).lastSeenKey()
            // event ids are shared by a course: one student's tick would silence the other's reminder
            Checker.forgetTicks(ctx)
            forgetState(ctx)
        }
        val id = sp(ctx).edit().putLong("userid", userid)
        // the first id renames the plain files right after, so it must be on disk first; a switch moves nothing
        if (old == 0L) id.commit() else id.apply()
        return generation
    }

    /** No waiting for the lock: a check that holds it drops another account's state itself (its "owner" check). */
    private fun forgetState(ctx: Context) {
        if (!State.lock.tryLock()) return
        try {
            val st = State(ctx)
            Checker.forgetState(st)
            st.save()
        } finally {
            State.lock.unlock()
        }
    }
}
