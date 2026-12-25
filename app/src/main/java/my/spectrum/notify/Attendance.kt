package my.spectrum.notify

import android.content.Context
import android.content.SharedPreferences
import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale

/**
 * Attendance with your own token: the capability check, the "Mark me present" switches, and signing through
 * the Moodle app's own attendance view (tool_mobile_get_content → mod_attendance).
 *
 * The rule that must stay: that view can mark you present just by being opened, and reading any attendance page is
 * logged against the course (which Spectrum's auto-mark can count). So only three things may call it: [sign] (Mark me
 * present), [look] (Check on Spectrum) and the attendance screen ([open], [choices], [submit], used by
 * [AttendanceScreen]). [look] and the screen run at your tap only, one call a tap: the screen asks when an Attendance
 * button opens it, never when Android brings it back. [sign] runs in these cases and no other:
 * - at your tap during class;
 * - when a class starts for which you tapped beforehand that you are going ([AttendanceMark.attending]);
 * - when a class starts of a course where you turned "Sign by itself when class starts" on, and only after a reminder
 *   with Cancel was shown for that class ([AttendanceMark.reminded]) and you did not cancel.
 * Nothing else leads there: not a timer, a poll, an alert, a widget, Oli, a notification arriving or a screen opening
 * by itself. Never mod_attendance_update_user_status.
 *
 * The class password is a parameter and nothing else: never stored, logged or put into a message.
 */
object Attendance {
    private const val CONTENT = "tool_mobile_get_content"
    private const val PLUGINS = "tool_mobile_get_plugins_supporting_mobile"

    data class Support(
        /** Your token may call tool_mobile_get_content; null = Spectrum didn't say what it may call. */
        val canGetContent: Boolean?,
        /** The site lists mod_attendance as supporting mobile; null = your token can't ask. */
        val mobilePlugin: Boolean?,
        /** Versions as Spectrum words them, empty when not sent. */
        val siteRelease: String,
        val pluginVersion: String,
    ) {
        /** Unknown counts as not supported. */
        val supported: Boolean get() = canGetContent == true && mobilePlugin == true
    }

    /** Blocking; run off the main thread. Throws what [Moodle.call] throws. */
    fun check(api: Moodle): Support {
        val info = api.obj("core_webservice_get_site_info")
        val offered = info.optJSONArray("functions")?.objs()?.map { it.str("name") }?.toSet()
        val plugins = if (offered?.contains(PLUGINS) == true) api.obj(PLUGINS).optJSONArray("plugins")?.objs().orEmpty() else null
        val plugin = plugins?.firstOrNull { it.str("component") == "mod_attendance" }
        return Support(offered?.contains(CONTENT), plugins?.let { plugin != null }, info.str("release"), plugin?.str("version").orEmpty())
    }

    /**
     * [check], but a yes is good for a day, so a tap does not spend its short time asking again. No and unknown are
     * never kept. Blocking; throws like [check].
     */
    fun supported(ctx: Context, api: Moodle, now: Long): Boolean {
        val p = sp(ctx, "attendance")
        if (now - p.getLong("supportedAt", 0L) in 0 until 86_400) return true
        return check(api).supported.also { if (it) p.edit().putLong("supportedAt", now).apply() }
    }

    // ------------------------------------------------------------ the switch, and what was signed here

    private fun sp(ctx: Context, name: String) = ctx.applicationContext.getSharedPreferences(name, Context.MODE_PRIVATE)
    private fun norm(course: String) = course.uppercase(Locale.ROOT)

    /** "Mark me present" for every course, for those without a choice of their own: off until you turn it on. */
    fun allOn(ctx: Context): Boolean = sp(ctx, "timetable").getBoolean("attmarkAll", false)
    fun setAll(ctx: Context, on: Boolean) = sp(ctx, "timetable").edit().putBoolean("attmarkAll", on).apply()

    /**
     * Where each course's own choice is kept, first dropping (once) every stored "off": 0.47.1 saved one on any save
     * in Edit class. A backup made then carries no flag, so importing it runs this again.
     */
    @Synchronized private fun marks(ctx: Context): SharedPreferences {
        val s = sp(ctx, "timetable")
        if (!s.getBoolean("attMarkMigrated", false)) {
            val e = s.edit()
            s.all.filter { (k, v) -> k.startsWith("attmark:") && v == false }.keys.forEach { e.remove(it) }
            e.putBoolean("attMarkMigrated", true).apply()
        }
        return s
    }

    /** What this course's switch shows: your own choice for it, else the one for every course. */
    fun chosen(ctx: Context, course: String): Boolean = marks(ctx).getBoolean("attmark:" + norm(course), allOn(ctx))
    fun setOn(ctx: Context, course: String, on: Boolean) = marks(ctx).edit().putBoolean("attmark:" + norm(course), on).apply()

    /** Whether to offer it for [course]: never where the lecturer takes attendance, or you chose None for it. */
    fun on(ctx: Context, course: String): Boolean =
        !Timetable.attByLecturer(ctx, course) && Timetable.attMode(ctx, course) != "none" && chosen(ctx, course)

    /** True once Spectrum recorded a status through this app for the class of [course] starting at [start]. */
    fun marked(ctx: Context, course: String, start: Long): Boolean =
        "${norm(course)}:$start" in sp(ctx, "attendance").getString("marked", "").orEmpty().lines()

    /** [cmid] and [end] name the class that is signed: nothing is left planned for it. */
    fun recordMarked(ctx: Context, course: String, start: Long, cmid: Long = 0L, end: Long = start) {
        dropPlans(ctx, course, cmid, start, end)
        val p = sp(ctx, "attendance")
        val kept = p.getString("marked", "").orEmpty().lines().filter { it.isNotEmpty() }.takeLast(199)
        p.edit().putString("marked", (kept + "${norm(course)}:$start").joinToString("\n")).apply()
    }

    /** Said before the first time the app opens attendance for you. */
    const val OPENING_SIGNS = "Opening a class's attendance on Spectrum can sign you present, depending on your " +
        "lecturer's settings. Only do it when you are in class."
    fun checkExplained(ctx: Context): Boolean = sp(ctx, "settings").getBoolean("attCheckExplained", false)
    fun setCheckExplained(ctx: Context) = sp(ctx, "settings").edit().putBoolean("attCheckExplained", true).apply()

    /** What Spectrum last showed for one class, and when it was read (epoch seconds). */
    data class LastCheck(val status: String, val at: Long)

    private fun checks(ctx: Context): List<JSONObject> =
        try { JSONArray(sp(ctx, "attendance").getString("checks", "[]")).objs() } catch (_: Exception) { emptyList() }

    /** The saved answer for the class of [course] starting at [start]. Reads the phone only, never Spectrum. */
    fun lastCheck(ctx: Context, course: String, start: Long): LastCheck? =
        checks(ctx).lastOrNull { it.str("class") == "${norm(course)}:$start" }?.let { LastCheck(it.str("status"), it.optLong("at")) }

    private fun saveCheck(ctx: Context, course: String, start: Long, status: String, at: Long) {
        val key = "${norm(course)}:$start"
        val kept = checks(ctx).filter { it.str("class") != key }.takeLast(199)
        val entry = JSONObject().put("class", key).put("status", status).put("at", at)
        sp(ctx, "attendance").edit().putString("checks", jobjs(kept + entry).toString()).apply()
    }

    /** Spectrum showed [status] for the only session it listed: keep it, and stop reminding unless it is Absent. */
    fun record(ctx: Context, course: String, start: Long, status: String, at: Long, cmid: Long = 0L, end: Long = start) {
        if (!status.equals("Absent", ignoreCase = true)) recordMarked(ctx, course, start, cmid, end)
        saveCheck(ctx, course, start, status, at)
    }

    // ------------------------------------------------------------ what will be signed when a class starts

    /** You said at a tap that you are going. */
    const val TAP = "tap"
    /** The course signs by itself, and you were shown the reminder with Cancel. */
    const val AUTO = "auto"
    /** You cancelled: no reminder plans this class again, only your own tap. */
    const val NO = "no"

    /** A course's second switch, "Sign by itself when class starts". */
    fun autoChosen(ctx: Context, course: String): Boolean = sp(ctx, "timetable").getBoolean("attauto:" + norm(course), false)
    fun setAuto(ctx: Context, course: String, on: Boolean) =
        sp(ctx, "timetable").edit().putBoolean("attauto:" + norm(course), on).apply()

    /** Another account on this phone: it is never signed because the one before asked for that. */
    fun forgetAuto(ctx: Context) {
        val s = sp(ctx, "timetable")
        val e = s.edit()
        s.all.keys.filter { it.startsWith("attauto:") }.forEach { e.remove(it) }
        e.apply()
    }

    /** It counts only while Mark me present is on for the course. */
    fun autoOn(ctx: Context, course: String): Boolean = on(ctx, course) && autoChosen(ctx, course)

    /** What one class will be signed with, or (NO) that it will not: its page, so no other entry can take it. */
    data class Plan(
        val course: String, val start: Long, val end: Long, val how: String, val cmid: Long, val courseId: Long, val page: String,
    ) {
        internal val key: String get() = "${norm(course)}:$start"
    }

    /** Kept here so Log out and another account take them too, never in the backup. */
    fun plans(ctx: Context): List<Plan> = sp(ctx, "attendance").getString("going", "").orEmpty().lines().mapNotNull { line ->
        // the page comes last: it is the only part that could hold the separator
        val p = line.split('|', limit = 6)
        if (p.size < 6 || p[2] !in listOf(TAP, AUTO, NO)) return@mapNotNull null
        Plan(
            android.net.Uri.decode(p[0].substringBeforeLast(':')), p[0].substringAfterLast(':').toLongOrNull() ?: return@mapNotNull null,
            p[1].toLongOrNull() ?: 0L, p[2], p[3].toLongOrNull() ?: 0L, p[4].toLongOrNull() ?: 0L, p[5],
        )
    }

    private fun savePlans(ctx: Context, list: List<Plan>) = sp(ctx, "attendance").edit().putString(
        // a course without a code is named in words, which may hold the separator
        "going", list.joinToString("\n") {
            "${android.net.Uri.encode(norm(it.course))}:${it.start}|${it.end}|${it.how}|${it.cmid}|${it.courseId}|${it.page}"
        },
    ).apply()

    fun planned(ctx: Context): Boolean = plans(ctx).isNotEmpty()

    /** "CODE:start" and the start of every class that will be signed, for its alarm. */
    fun plannedStarts(ctx: Context): List<Pair<String, Long>> = plans(ctx).filter { it.how != NO }.map { it.key to it.start }

    fun planOf(ctx: Context, course: String, start: Long): Plan? =
        plans(ctx).lastOrNull { it.key == "${norm(course)}:$start" }

    fun plan(ctx: Context, course: String, start: Long): String? = planOf(ctx, course, start)?.how

    /** Whether you cancelled a class of [course] at these hours: it holds when the class moves or is listed twice. */
    fun cancelled(ctx: Context, course: String, start: Long, end: Long): Boolean =
        plans(ctx).any { it.how == NO && norm(it.course) == norm(course) && start < it.end && it.start < end }

    /** Cancel also takes back what the course planned by itself for another entry at these hours. */
    @Synchronized
    fun dropAuto(ctx: Context, course: String, start: Long, end: Long) = savePlans(
        ctx, plans(ctx).filterNot { it.how == AUTO && norm(it.course) == norm(course) && start < it.end && it.start < end },
    )

    /**
     * A plan to sign the same page at overlapping hours is a plan for the same class (it moved, or is listed twice),
     * and one class gets one voice. Another page, or hours that only touch, are another class.
     */
    private fun same(p: Plan, course: String, cmid: Long, start: Long, end: Long) =
        p.how != NO && p.cmid == cmid && norm(p.course) == norm(course) && start < p.end && p.start < end

    fun hasPlan(ctx: Context, course: String, cmid: Long, start: Long, end: Long): Boolean =
        plans(ctx).any { same(it, course, cmid, start, end) }

    @Synchronized
    fun dropPlans(ctx: Context, course: String, cmid: Long, start: Long, end: Long) {
        val all = plans(ctx)
        val kept = all.filterNot { same(it, course, cmid, start, end) }
        if (kept.size != all.size) savePlans(ctx, kept)
    }

    /** A cancel of a class that is over is dropped; what is still to be signed leaves only when used or reported. */
    @Synchronized
    fun setPlan(ctx: Context, plan: Plan, now: Long) =
        savePlans(ctx, plans(ctx).filter { it.key != plan.key && (it.how != NO || it.end > now) } + plan)

    /** Takes a plan to sign away as it is used: one tap, one try. A cancel stays. */
    @Synchronized
    fun takePlan(ctx: Context, course: String, start: Long): String? = plan(ctx, course, start)?.takeIf { it != NO }?.also {
        val key = "${norm(course)}:$start"
        savePlans(ctx, plans(ctx).filter { it.key != key })
    }

    /** Log out: what was read, signed and planned belongs to that account. */
    fun forget(ctx: Context) = sp(ctx, "attendance").edit().clear().apply()

    // ------------------------------------------------------------ reading the two mobile pages

    /** One entry of the view page: [sessId] 0 = no button; [status] empty = nothing recorded. */
    data class Session(val time: String, val status: String, val sessId: Long)
    data class Page(val sessions: List<Session>, val messages: Set<String>)
    data class Form(val password: Boolean, val statuses: List<Pair<Long, String>>, val canSubmit: Boolean, val messages: Set<String>)

    private val MESSAGE = Regex("""class="messages"[\s\S]*?plugin\.mod_attendance\.(\w+)'""")
    private val H3 = Regex("""<h3>([\s\S]*?)</h3>""")
    private val SESSID = Regex("""\bsessid:\s*(\d+)""")
    private val RADIO = Regex("""<ion-radio\s+value="(\d+)"[^>]*>([\s\S]*?)</ion-radio>""")
    private val ANY_RADIO = Regex("""<ion-radio\s""")

    private fun messages(html: String) = MESSAGE.findAll(html).map { it.groupValues[1] }.toSet()

    /** templates/mobile_view_page_latest.mustache; null = not the page we know. */
    internal fun parseView(html: String): Page? {
        if ("attendance_mobile_view_page" !in html || "mobile_teacher_form" in html) return null
        val sessions = html.split("<h2>").drop(1).map { part ->
            val block = part.substringBefore("</ion-item>")
            val h3 = H3.findAll(block).map { unesc(it.groupValues[1]).trim() }.toList()
            if (h3.size != 2) return null
            val sess = if ("<ion-button" !in block) 0L
                else SESSID.find(block)?.takeIf { "method=\"mobile_user_form\"" in block }?.groupValues?.get(1)?.toLong() ?: return null
            Session(unesc(block.substringBefore("</h2>")).trim(), h3[1], sess)
        }
        return Page(sessions, messages(html))
    }

    /** templates/mobile_user_form_latest.mustache; null = not the form we know. */
    internal fun parseForm(html: String): Form? {
        if ("attendance_mobile_user_form" !in html) return null
        val radios = RADIO.findAll(html).map { it.groupValues[1].toLong() to unesc(it.groupValues[2]).trim() }.toList()
        if (radios.size != ANY_RADIO.findAll(html).count()) return null
        return Form("name=\"studentpass\"" in html, radios, "method=\"mobile_view_activity\"" in html, messages(html))
    }

    // ------------------------------------------------------------ signing, after your tap

    sealed class Outcome {
        /** Spectrum shows [status] for the one session it listed. */
        data class Signed(val status: String, val session: String) : Outcome()
        data class NeedPassword(val sessId: Long, val wrong: Boolean = false) : Outcome()
        /** Nothing more the app will do: say [why] and offer the page. [unsure] = you may or may not be signed. */
        data class Stopped(val why: String, val retry: Boolean = false, val unsure: Boolean = false) : Outcome()
    }

    private val NOT_UNDERSTOOD = Outcome.Stopped("The app did not understand Spectrum's attendance page.", retry = true, unsure = true)
    private val UNCONFIRMED = Outcome.Stopped("The app could not confirm that Spectrum recorded it.", retry = true, unsure = true)

    private val GONE = Outcome.Stopped("You logged out or changed account, so nothing more was sent.")
    private val TOO_SLOW = Outcome.Stopped("Spectrum was too slow, so the app stopped before sending your choice.", retry = true, unsure = true)

    private fun reason(messages: Set<String>): String? = messages.firstNotNullOfOrNull {
        when (it) {
            "closed" -> "Signing is closed for this session."
            "subnetwrong" -> "Spectrum only allows signing from the class network."
            "preventsharederror" -> "Spectrum says this network was already used to sign for someone else."
            "attendance_no_status" -> "Spectrum has no status you can choose for this session."
            "invalidstatus" -> "Spectrum no longer offers Present for this session."
            else -> null
        }
    }

    private fun content(api: Moodle, method: String, args: List<Pair<String, Any>>): String {
        val params = linkedMapOf<String, Any>("component" to "mod_attendance", "method" to method)
        args.forEachIndexed { i, (name, value) ->
            params["args[$i][name]"] = name
            params["args[$i][value]"] = value
        }
        // a write: opening the view can mark you, so Android must not send it twice
        val reply = api.call(CONTENT, params, write = true) as? JSONObject
        return reply?.optJSONArray("templates")?.objs()?.firstOrNull()?.str("html").orEmpty()
    }

    // ------------------------------------------------------------ looking, after your tap

    const val NOT_SIGNED = "Not signed yet"

    private fun ids(cmid: Long, courseId: Long) = listOf<Pair<String, Any>>("cmid" to cmid, "courseid" to courseId)

    /**
     * One tap on Check on Spectrum: a single call to the view, which can itself sign you present. Blocking, never
     * retried. Only an answer the app understood is saved ([lastCheck]) and returns null; else why there is none.
     * An answer that arrives after [session] ended (Log out, another account) is thrown away.
     */
    fun look(ctx: Context, api: Moodle, cmid: Long, courseId: Long, course: String, start: Long, now: Long, session: Int = Work.session(), end: Long = start): String? {
        val supported = try { supported(ctx, api, now) } catch (_: Exception) {
            return "Could not check with Spectrum, so attendance was not opened."
        }
        if (!supported) return "Your Spectrum does not let this app check attendance."
        val page = try { parseView(content(api, "mobile_view_activity", ids(cmid, courseId))) } catch (_: Exception) {
            return "Spectrum's reply did not arrive."
        } ?: return NOT_UNDERSTOOD.why
        val only = page.sessions.singleOrNull()
        Work.ifCurrent(session) {
            when {
                only != null && only.status.isNotEmpty() -> record(ctx, course, start, only.status, now, cmid, end)
                only != null -> saveCheck(ctx, course, start, NOT_SIGNED, now)
                page.sessions.isNotEmpty() -> saveCheck(ctx, course, start,
                    page.sessions.joinToString("\n") { "${it.time}: ${it.status.ifEmpty { NOT_SIGNED }}" }, now)
                // Spectrum lists only what can still be signed, so an empty page says nothing about your status
                else -> saveCheck(ctx, course, start,
                    reason(page.messages) ?: "No session is open to sign, so Spectrum shows no status", now)
            }
        }
        return null
    }

    /**
     * [sessId] 0 = Mark me present, or the start of a planned class; else the password you then sent ([sessId]
     * from [Outcome.NeedPassword]). Blocking. One attempt: nothing here is retried. Once [late], no further call is started:
     * Android stops a notification button that runs too long, and then nothing would say what happened.
     */
    fun sign(
        api: Moodle, cmid: Long, courseId: Long, sessId: Long = 0L, password: String = "", late: () -> Boolean = { false },
        gone: () -> Boolean = { false },
    ): Outcome {
        // asked before every call: a Log out or another login ends it, and so does a slow Spectrum
        fun halt(): Outcome? = if (gone()) GONE else if (late()) TOO_SLOW else null
        val ids = ids(cmid, courseId)
        var sess = sessId
        if (sess == 0L) {
            halt()?.let { return it }
            val page = try { parseView(content(api, "mobile_view_activity", ids)) } catch (_: Exception) {
                return Outcome.Stopped("Spectrum's reply did not arrive.", retry = true, unsure = true)
            } ?: return NOT_UNDERSTOOD
            val only = page.sessions.singleOrNull()
            if (only != null && only.status.isNotEmpty()) return Outcome.Signed(only.status, only.time)
            if (only == null || only.sessId == 0L) return Outcome.Stopped(
                reason(page.messages) ?: if (page.sessions.size > 1) "Spectrum lists more than one session, so the app will not pick one."
                else "Spectrum has no session open for you to sign right now.",
                retry = true, unsure = page.sessions.size > 1,
            )
            sess = only.sessId
        }
        val at = ids + ("sessid" to sess)
        halt()?.let { return it }
        val form = try { parseForm(content(api, "mobile_user_form", at + ("appversioncode" to 44000))) } catch (_: Exception) {
            return Outcome.Stopped("Could not reach Spectrum, so nothing was sent.", retry = true)
        } ?: return NOT_UNDERSTOOD
        if (!form.canSubmit) return Outcome.Stopped(reason(form.messages) ?: "Spectrum does not offer this session for signing.")
        val present = form.statuses.singleOrNull { it.second.equals("Present", ignoreCase = true) }
        if (form.statuses.isNotEmpty() && present == null)
            return Outcome.Stopped("Present is not one of the choices for this session (Spectrum offers ${form.statuses.joinToString { it.second }}).")
        // no choices at all is only right when the password alone signs you
        if (form.statuses.isEmpty() && !form.password) return NOT_UNDERSTOOD
        if (form.password && password.isEmpty()) return Outcome.NeedPassword(sess)
        val send = at + listOfNotNull(
            present?.let { "status" to it.first },
            if (form.password) "studentpass" to password else null,
        )
        halt()?.let { return it }
        val after = try { parseView(content(api, "mobile_view_activity", send)) } catch (_: Exception) { return UNCONFIRMED }
            ?: return UNCONFIRMED
        if ("incorrectpasswordshort" in after.messages) return Outcome.NeedPassword(sess, wrong = true)
        val only = after.sessions.singleOrNull()
        if (only != null && only.status.isNotEmpty()) return Outcome.Signed(only.status, only.time)
        return reason(after.messages)?.let { Outcome.Stopped(it) } ?: UNCONFIRMED
    }

    // ------------------------------------------------------------ the attendance screen: one call for each tap

    /** What one tap on [AttendanceScreen] got back. */
    sealed class Seen {
        /** The view page: its sessions, the figures under them as sent, and what there is to say about it. */
        data class Listed(val page: Page, val figures: List<Pair<String, String>>, val said: String) : Seen()
        data class Choices(val form: Form) : Seen()
        object WrongCode : Seen()
        /** [why] in plain words; [again] = the button that reads the sessions anew, null = only the browser can help. */
        data class Failed(val why: String, val again: String? = "Try again") : Seen()
    }

    /** A send without a clear answer: never offered again as a send. */
    val MAYBE = Seen.Failed("Spectrum gave no clear answer, so your attendance may or may not have been recorded.", "Check again")

    /** The plugin's own English words (lang/en) for the keys its view template sends. */
    private val FIGURES = mapOf(
        "sessionscompleted" to "Taken sessions",
        "pointssessionscompleted" to "Points over taken sessions",
        "percentagesessionscompleted" to "Percentage over taken sessions",
        "sessionstotal" to "Total number of sessions",
        "pointsallsessions" to "Points over all sessions",
        "percentageallsessions" to "Percentage over all sessions",
        "maxpossiblepoints" to "Maximum possible points",
        "maxpossiblepercentage" to "Maximum possible percentage",
    )

    // every brace escaped: Android's regex engine rejects a bare one, the tests' JVM does not
    private val FIGURE = Regex("""<ion-row>\s*<ion-col[^>]*>\s*\{\{\s*'plugin\.mod_attendance\.(\w+)'\s*\|\s*translate\s*\}\}\s*</ion-col>\s*<ion-col[^>]*>([^<]*)</ion-col>""")

    /** The grid at the foot of templates/mobile_view_page_latest.mustache: label and value, empty when not read. */
    internal fun parseFigures(html: String): List<Pair<String, String>> = FIGURE.findAll(html).mapNotNull { m ->
        val label = FIGURES[m.groupValues[1]]
        val value = unesc(m.groupValues[2]).trim()
        if (label == null || value.isEmpty()) null else label to value
    }.toList()

    /** As [AttendanceMark.run] does for [sign]: the status of the only session listed, in the class's signing time. */
    private fun keep(ctx: Context, a: AttendanceMark.Ask, page: Page, now: Long, session: Int) {
        val only = page.sessions.singleOrNull()?.takeIf { it.status.isNotEmpty() } ?: return
        if (AttendanceMark.canTap(ctx, a, now)) Work.ifCurrent(session) { record(ctx, a.course, a.start, only.status, now, a.cmid, a.end) }
    }

    /** An Attendance button, Load attendance, Try again, Check again: the view, which can itself sign you present. */
    fun open(ctx: Context, api: Moodle, a: AttendanceMark.Ask, now: Long, session: Int): Seen {
        val supported = try { supported(ctx, api, now) } catch (_: Exception) {
            return Seen.Failed("Could not check with Spectrum, so attendance was not opened.")
        }
        if (!supported) return Seen.Failed("Your Spectrum does not let this app check attendance.", again = null)
        val html = try { content(api, "mobile_view_activity", ids(a.cmid, a.courseId)) } catch (e: Exception) {
            return Seen.Failed(if (e is MoodleException) "Spectrum answered with an error." else "Spectrum's reply did not arrive.")
        }
        val page = parseView(html) ?: return Seen.Failed(NOT_UNDERSTOOD.why, again = null)
        keep(ctx, a, page, now, session)
        val said = reason(page.messages)
            ?: if (page.sessions.isEmpty()) "No session is open to sign, so Spectrum shows no status." else ""
        return Seen.Listed(page, parseFigures(html), said)
    }

    /** Submit attendance on a session: the choices Spectrum offers for it. */
    fun choices(api: Moodle, a: AttendanceMark.Ask, sessId: Long): Seen {
        val at = ids(a.cmid, a.courseId) + ("sessid" to sessId) + ("appversioncode" to 44000)
        val html = try { content(api, "mobile_user_form", at) } catch (_: Exception) {
            return Seen.Failed("Could not reach Spectrum, so nothing was sent.")
        }
        val form = parseForm(html) ?: return Seen.Failed(NOT_UNDERSTOOD.why, again = null)
        if (!form.canSubmit || (form.statuses.isEmpty() && !form.password))
            return Seen.Failed(reason(form.messages) ?: "Spectrum does not offer this session for signing.")
        return Seen.Choices(form)
    }

    /**
     * The form's Submit attendance: your choice ([status] null = the code alone signs you) and [code], sent once.
     * What is shown afterwards is what Spectrum says about [sent], never what you chose.
     */
    fun submit(
        ctx: Context, api: Moodle, a: AttendanceMark.Ask, sent: Session, status: Long?, code: String, now: Long, session: Int,
    ): Seen {
        val send = ids(a.cmid, a.courseId) + ("sessid" to sent.sessId) + listOfNotNull(
            status?.let { "status" to it },
            if (code.isNotEmpty()) "studentpass" to code else null,
        )
        val html = try { content(api, "mobile_view_activity", send) } catch (_: Exception) { return MAYBE }
        val after = parseView(html) ?: return MAYBE
        if ("incorrectpasswordshort" in after.messages) return Seen.WrongCode
        keep(ctx, a, after, now, session)
        val shown = after.sessions.singleOrNull { it.time == sent.time }?.status.orEmpty()
        val said = when {
            shown.isNotEmpty() -> "Spectrum shows you as $shown"
            "invalidstatus" in after.messages -> "Spectrum no longer offers that choice for this session."
            else -> reason(after.messages) ?: return MAYBE
        }
        return Seen.Listed(after, parseFigures(html), said)
    }
}
