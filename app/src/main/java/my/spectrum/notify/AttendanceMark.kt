package my.spectrum.notify

import android.app.Notification
import android.app.PendingIntent
import android.app.RemoteInput
import android.content.Context
import android.content.Intent
import android.graphics.drawable.Icon
import android.net.Uri
import android.os.Build
import android.os.SystemClock
import android.widget.Toast
import java.time.LocalDate

/**
 * The "In class? Mark me present" notification, what its buttons do ([AttendanceReceiver]), and when a class is signed:
 * at a tap on Mark me present or Join class during it, or at its start when you tapped beforehand that you are going
 * ([attending]) or the course signs by itself and you did not cancel on the reminder ([reminded]). The password comes from the notification's reply box straight into [run]; it is never stored, logged
 * or shown again.
 */
object AttendanceMark {
    const val KEY_PASSWORD = "studentpass"

    /** No new call after this long: with the last call's own timeouts, a tap stays inside what Android allows. */
    private const val TAP_BUDGET_MS = 25_000L

    /** A tap this long before the class counts for it. */
    internal const val EARLY_S = 3600L
    /** A reminder must leave you this long to cancel, or nothing signs by itself. */
    private const val CANCEL_S = 300L
    /** A tap still works this long after a class: Spectrum's own session is often open longer. */
    internal const val LATE_S = 3600L
    const val EXTRA_GOING = "going"
    const val EXTRA_MEETING = "meeting"

    /** The class one notification is about; [page] is the Spectrum attendance page its Attendance button opens. */
    data class Ask(val course: String, val cmid: Long, val courseId: Long, val start: Long, val end: Long, val page: String) {
        val id: Int get() = "attmark:$course:$start".hashCode()
    }

    /** Null: the switch is off for [course], or there is no attendance page to sign on. Calls nothing. */
    fun ask(ctx: Context, course: String, courseId: Long, att: String, start: Long, end: Long): Ask? =
        if (Attendance.on(ctx, course)) of(course, courseId, att, start, end) else null

    /** The class and its attendance page, switch or not: Check on Spectrum needs no switch. Null = no page. */
    fun of(course: String, courseId: Long, att: String, start: Long, end: Long): Ask? {
        if (courseId == 0L) return null
        val page = att.lineSequence().map { it.trim() }.firstOrNull { it.isNotEmpty() } ?: return null
        val cmid = Links.attendanceCmid(page) ?: return null
        return Ask(course, cmid, courseId, start, end, page)
    }

    /** [ask] for a class on a screen; null also for a Teams recording class. */
    fun forClass(ctx: Context, c: Checker.ClassItem): Ask? {
        if (c.manual) return null
        val code = c.code.ifEmpty { c.course }
        val courseId = c.courseId.takeIf { it != 0L } ?: Links.courseIdForCode(ctx, code)
        return ask(ctx, code, courseId, Links.attendanceFor(ctx, c), c.start, c.end)
    }

    /**
     * A tap that says you are attending [a]. During the class it signs, as the Mark me present button does; in the
     * hour before, it is remembered and signed when the class starts. Returns what to tell you; null = nothing done.
     */
    fun attending(ctx: Context, a: Ask?, now: Long = System.currentTimeMillis() / 1000): String? {
        if (a == null || !Attendance.on(ctx, a.course) || Attendance.marked(ctx, a.course, a.start)) return null
        if (now !in a.start - EARLY_S..a.end) return null
        // Spectrum's answer and the password box are notifications: nothing is signed where you cannot see it
        if (!Notifier.canAlert(ctx)) return "Attendance is not being signed: turn on notifications for this app."
        // nor before it is known whose Spectrum this is
        // loggedIn, not the token: this is the main thread, and the encrypted store can take seconds to open
        if (!Prefs(ctx).loggedIn) return "Attendance is not being signed: you are not signed in to Spectrum."
        if (!Work.confirmed(ctx))
            return "Attendance is not being signed: the app has not confirmed your new login yet. Try again after it has checked."
        if (now >= a.start) {
            ctx.sendBroadcast(intent(ctx, a, 0L))
            return "Signing your attendance too"
        }
        if (Timetable.cancelledAt(ctx, a.course, a.start)) return "This class is set to No class, so nothing will be signed."
        keep(ctx, a, Attendance.TAP, now)
        Guard.step(ctx, "going: alarm") { Scheduler.scheduleAll(ctx) }
        return "Your attendance will be signed at ${hhmm(a.start)}"
    }

    /**
     * Whether a reminder with Cancel, shown now, may plan the signing of [a]: the course signs by itself, nothing was
     * said about this class yet (a Cancel stays), there is time to cancel and the reminder can be seen.
     */
    fun canPlanItself(ctx: Context, a: Ask, now: Long): Boolean = Attendance.autoOn(ctx, a.course) && Work.confirmed(ctx) &&
        a.start - now >= CANCEL_S && !Timetable.cancelledAt(ctx, a.course, a.start) &&
        Attendance.plan(ctx, a.course, a.start) == null && !Attendance.cancelled(ctx, a.course, a.start, a.end) &&
        !Attendance.marked(ctx, a.course, a.start) &&
        AcademicCalendar.inTeaching(ctx, localDt(a.start).toLocalDate()) && Notifier.canAlert(ctx)

    /** False when [name] carries a group (Occ) and yours for [course] is not set or confirmed: it may be another's. */
    fun ownGroup(p: Prefs, course: String, name: String): Boolean {
        val named = Groups.tokens(name).map { Groups.family(it) }
        return named.isEmpty() || Groups.mineSure(p, course).any { Groups.family(it) in named }
    }

    /** That reminder is on the phone: the class will be signed unless you cancel. */
    fun reminded(ctx: Context, a: Ask, now: Long) {
        if (!canPlanItself(ctx, a, now)) return
        keep(ctx, a, Attendance.AUTO, now)
        Guard.step(ctx, "planned: alarm") { Scheduler.scheduleAll(ctx) }
    }

    /** Takes back what was planned, and keeps it so: only your own tap plans it again. False = too late. */
    fun cancel(ctx: Context, a: Ask, now: Long): Boolean {
        if (Attendance.takePlan(ctx, a.course, a.start) == null && now >= a.start) return false
        Attendance.dropAuto(ctx, a.course, a.start, a.end)
        keep(ctx, a, Attendance.NO, now)
        return true
    }

    /** No class: what was planned to sign it goes, your own tap and the course's; a Cancel stays. */
    fun unplan(ctx: Context, course: String, start: Long) { Attendance.takePlan(ctx, course, start) }

    /** Undo of "no class": the plans [unplan] took are back. */
    fun replan(ctx: Context, plans: List<Attendance.Plan>, now: Long) = plans.forEach {
        if (Attendance.planOf(ctx, it.course, it.start) == null) Attendance.setPlan(ctx, it, now)
    }

    private fun keep(ctx: Context, a: Ask, how: String, now: Long) =
        Attendance.setPlan(ctx, Attendance.Plan(a.course, a.start, a.end, how, a.cmid, a.courseId, a.page), now)

    /** After a Join class has opened its meeting: the tap counts for the class of [ask]. Never throws. */
    fun joined(ctx: Context, ask: () -> Ask?) {
        try {
            attending(ctx, ask())?.let { Toast.makeText(ctx.applicationContext, it, Toast.LENGTH_LONG).show() }
        } catch (_: Exception) {
            // the meeting is open; the class reminder still offers Mark me present
        }
    }

    fun joined(ctx: Context, c: Checker.ClassItem) = joined(ctx) { forClass(ctx, c) }

    /** Join class on the Timetable: the class it shows on [date] between [startMin] and [endMin]. */
    fun joined(ctx: Context, course: String, date: LocalDate, startMin: Int, endMin: Int) {
        joined(ctx) {
            val from = date.atStartOfDay(zone()).toEpochSecond() + startMin * 60L
            val to = from + (endMin - startMin) * 60L
            Checker.classes(ctx).filter { it.code.equals(course, true) && it.start < to && from < it.end }
                .minByOrNull { kotlin.math.abs(it.start - from) }?.let { forClass(ctx, it) }
        }
    }

    /** Join class where Android opens the link without the app (notification, widget): through [JoinActivity]. */
    fun joinIntent(ctx: Context, a: Ask, url: String): Intent = intent(ctx, a, 0L)
        .setClass(ctx, JoinActivity::class.java).putExtra(JoinActivity.EXTRA_URL, url).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

    fun intent(ctx: Context, a: Ask, sessId: Long): Intent = Intent(ctx, AttendanceReceiver::class.java)
        .setData(Uri.parse("spectrumnotify://attendance/${a.id}/$sessId"))
        .putExtra("course", a.course).putExtra("cmid", a.cmid).putExtra("courseId", a.courseId)
        .putExtra("start", a.start).putExtra("end", a.end).putExtra("page", a.page).putExtra("sessId", sessId)

    fun from(i: Intent): Ask? {
        val course = i.getStringExtra("course") ?: return null
        val page = i.getStringExtra("page") ?: return null
        return Ask(course, i.getLongExtra("cmid", 0L), i.getLongExtra("courseId", 0L), i.getLongExtra("start", 0L), i.getLongExtra("end", 0L), page)
    }

    internal fun action(label: String, pi: PendingIntent, input: RemoteInput? = null, locked: Boolean = true): Notification.Action {
        val b = Notification.Action.Builder(null as Icon?, label, pi)
        if (input != null) b.addRemoteInput(input).setAllowGeneratedReplies(false)
        // nobody signs for you from the lock screen
        if (Build.VERSION.SDK_INT >= 31) b.setAuthenticationRequired(locked)
        return b.build()
    }

    /** What a tap on Mark me present sends: the notification's button and the In class widget's are this one broadcast. */
    fun markTap(ctx: Context, a: Ask): PendingIntent =
        PendingIntent.getBroadcast(ctx, a.id, intent(ctx, a, 0L), PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)

    private fun markAction(ctx: Context, a: Ask, label: String = "Mark me present") = action(label, markTap(ctx, a))

    private fun replyAction(ctx: Context, a: Ask, sessId: Long): Notification.Action {
        // Android writes the reply into this intent, so it has to be mutable
        val mutable = if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0
        val pi = PendingIntent.getBroadcast(ctx, a.id, intent(ctx, a, sessId), PendingIntent.FLAG_UPDATE_CURRENT or mutable)
        return action("Type password", pi, RemoteInput.Builder(KEY_PASSWORD).setLabel("Class password").build())
    }

    /** "I'm going" ([yes]) or its Cancel on a notification about [a]; [meeting] keeps Join class on what follows. */
    fun goingAction(ctx: Context, a: Ask, yes: Boolean, meeting: String, label: String): Notification.Action {
        val i = intent(ctx, a, 0L).setData(Uri.parse("spectrumnotify://attendance/${a.id}/${if (yes) "going" else "cancel"}"))
            .putExtra(EXTRA_GOING, yes).putExtra(EXTRA_MEETING, meeting)
        // Cancel only ever stops a signing, so it needs no unlock
        return action(label, PendingIntent.getBroadcast(ctx, a.id, i, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE), locked = yes)
    }

    /** A tap on [goingAction]: the notice is replaced by what now holds. */
    fun answer(ctx: Context, a: Ask, yes: Boolean, meeting: String, now: Long = System.currentTimeMillis() / 1000) {
        fun post(what: String, body: String, next: Notification.Action?) {
            val title = "${Shorts.display(ctx, a.course)}: $what"
            Notifier.push(
                ctx, title, body, false, if (meeting.isEmpty()) emptyList() else listOf("Join class" to meeting),
                ignoreQuiet = true, actions = listOfNotNull(next), id = a.id, log = false,
                goesAfterMs = (a.start - now) * 1000, join = a,
            )
        }
        val at = hhmm(a.start)
        if (!yes) {
            // too late to take back: it was handed over at the start, and Spectrum's answer is showing
            if (!cancel(ctx, a, now)) return
            post("attendance will not be signed", "Attendance will not be signed for this class.",
                goingAction(ctx, a, true, meeting, "I'm going"))
            return
        }
        val said = attending(ctx, a, now)
        when {
            said == "Your attendance will be signed at $at" -> post(
                "attendance will be signed at $at", "Signing happens at $at whether or not you are there. Not going? Tap Cancel.",
                goingAction(ctx, a, false, meeting, "Cancel"),
            )
            // handed over now: Spectrum's answer comes as its own notice
            said == "Signing your attendance too" -> {}
            else -> post("nothing was signed", said ?: "The class is over or already signed, or Mark me present is off.", null)
        }
    }

    fun actions(ctx: Context, a: Ask?): List<Notification.Action> = if (a == null) emptyList() else listOf(markAction(ctx, a))

    fun prompt(ctx: Context, a: Ask, name: String, buttons: List<Pair<String, String>>) {
        Notifier.push(
            ctx, "${Shorts.display(ctx, a.course)}: in class? Mark me present",
            "$name\nStarted ${hhmm(a.start)}. Tap Mark me present to sign your attendance (until ${hhmm(a.end)}).",
            true, buttons, actions = actions(ctx, a), id = a.id, join = a,
            openWith = AttendanceScreen.intent(ctx.applicationContext, a),
        )
    }

    private fun say(
        ctx: Context, a: Ask, what: String, body: String,
        actions: List<Notification.Action> = emptyList(), log: Boolean = true,
    ) {
        val title = "${Shorts.display(ctx, a.course)}: $what"
        // ignoreQuiet: you asked a moment ago
        Notifier.push(ctx, title, body, true, listOf("Open Spectrum page" to a.page), ignoreQuiet = true,
            actions = actions, id = a.id, log = log, open = a.page, openWith = pageIntent(ctx, a))
        // then the widget's button gets the same answer
        InClassWidget.answered(ctx, a, what, actions.isNotEmpty())
    }

    /** What "Open Spectrum page" opens where the app could not sign, on your tap only; null = the browser. */
    fun pageIntent(ctx: Context, a: Ask): Intent? = AttendanceScreen.intent(ctx, a) ?: AttendancePage.intent(ctx, a.page)

    private fun askPassword(ctx: Context, a: Ask, sessId: Long, wrong: Boolean) = say(
        ctx, a, if (wrong) "wrong class password" else "class password needed",
        (if (wrong) "Spectrum did not accept that password. Try again." else "Reply with the password for this class.") +
            " The app does not save it.",
        listOf(replyAction(ctx, a, sessId)), log = false,
    )

    private val busy = HashSet<Int>()

    /**
     * At the start of a class: signs it if it was planned. True = handed to [AttendanceReceiver], so the "in class?"
     * notice is not needed. Only the entry with the page the plan was made for takes it, once: one tap, one try. Not
     * [ours] ([ownGroup]): only your own tap signs. A plan that cannot be used now stays, and [missed] reports it.
     */
    fun atStart(ctx: Context, a: Ask?, course: String, start: Long, ours: Boolean): Boolean {
        val plan = Attendance.planOf(ctx, course, start) ?: return false
        if (a == null || a.cmid != plan.cmid || plan.how == Attendance.NO) return false
        // no class: no plan signs it, yours or the course's
        if (Timetable.cancelledAt(ctx, course, start)) {
            Attendance.takePlan(ctx, course, start)
            return false
        }
        if (plan.how == Attendance.AUTO) {
            if (Attendance.cancelled(ctx, course, start, a.end)) {
                Attendance.takePlan(ctx, course, start)
                return false
            }
            if (!(ours && Attendance.autoOn(ctx, a.course) &&
                    AcademicCalendar.inTeaching(ctx, localDt(a.start).toLocalDate()))
            ) return false
        }
        // signed already needs nothing more; without a known login, or a way to show the answer, nothing is sent
        if (Attendance.marked(ctx, a.course, a.start)) {
            Attendance.takePlan(ctx, course, start)
            return false
        }
        if (!Work.confirmed(ctx) || !Notifier.canAlert(ctx)) return false
        Attendance.takePlan(ctx, course, start) ?: return false
        // this speaks for the class now: a plan left from before it moved would only report it as not signed
        Attendance.dropPlans(ctx, course, a.cmid, a.start, a.end)
        ctx.sendBroadcast(intent(ctx, a, 0L))
        return true
    }

    /** A class is still "starting" this long: after it, a plan nobody used is reported. */
    private const val START_S = 15 * 60L

    /** A plan never disappears without a word: said once, with Mark me present while it still counts. */
    fun missed(ctx: Context, now: Long) {
        // only to the account that planned it (Log out drops the plans), and only when the notice can be seen
        if (!Work.confirmed(ctx) || !Notifier.canAlert(ctx)) return
        for (p in Attendance.plans(ctx)) {
            if (p.how == Attendance.NO || now <= p.start + START_S) continue
            Attendance.takePlan(ctx, p.course, p.start) ?: continue
            if (Attendance.marked(ctx, p.course, p.start)) continue
            // the class moved, or is listed twice: the plan still there signs it, or reports it
            if (Attendance.hasPlan(ctx, p.course, p.cmid, p.start, p.end)) continue
            val a = Ask(p.course, p.cmid, p.courseId, p.start, p.end, p.page)
            val on = Attendance.on(ctx, p.course)
            val why = when {
                !on -> "Mark me present is off for this course."
                p.how == Attendance.AUTO && !Attendance.autoOn(ctx, p.course) -> "Sign by itself was turned off for this course."
                Prefs(ctx).token.isEmpty() -> "You are not signed in to Spectrum."
                else -> "The app did not get to sign when the class started: the phone may have been off or offline, " +
                    "or the class may have moved or changed."
            }
            say(
                ctx, a, "attendance not signed",
                "Class of ${fmtTime(p.start)}. $why Open the Spectrum page to check or sign.",
                if (on && canTap(ctx, a, now)) listOf(markAction(ctx, a)) else emptyList(),
            )
        }
    }

    /**
     * Whether [a] may be signed now: during the class, or for an hour after it unless another class of the course has
     * started, whose session could be the one that is open. Spectrum decides the rest.
     */
    fun canTap(ctx: Context, a: Ask, now: Long): Boolean = now >= a.start && (now <= a.end || now <= a.end + LATE_S &&
        Checker.classes(ctx).none { it.code.equals(a.course, true) && it.start > a.start && it.start <= now })

    /** A tap, a password reply, or the start of a planned class ([sessId] 0). Blocking; run off the main thread. */
    fun run(ctx: Context, a: Ask, sessId: Long, password: String, now: Long = System.currentTimeMillis() / 1000) {
        if (!synchronized(busy) { busy.add(a.id) }) return
        val from = SystemClock.elapsedRealtime()
        val session = Work.session()
        // the answer to your tap: after Log out or another login it is still shown, but not kept in the Inbox
        fun tell(what: String, body: String, actions: List<Notification.Action> = emptyList()) {
            var kept = false
            Work.ifCurrent(session) { say(ctx, a, what, body, actions); kept = true }
            if (!kept) say(ctx, a, what, body, actions, log = false)
        }
        fun stop(why: String, retry: Boolean = false, unsure: Boolean = false) = tell(
            if (unsure) "check your attendance" else "attendance not signed",
            "$why Open the Spectrum page to check or sign.", if (retry) listOf(markAction(ctx, a, "Try again")) else emptyList(),
        )
        try {
            if (!Attendance.on(ctx, a.course)) return stop("Mark me present is off for this course.")
            if (!canTap(ctx, a, now)) return stop("It is not class time, so nothing was sent.")
            // a button drawn before you changed the class, or before another login
            if (Timetable.cancelledAt(ctx, a.course, a.start)) return stop("You set this class to No class, so nothing was sent.")
            if (!Work.confirmed(ctx)) return stop("The app is still checking your account, so nothing was sent.", retry = true)
            if (Attendance.marked(ctx, a.course, a.start)) return say(ctx, a, "attendance recorded", "This class is already signed.")
            if (sessId != 0L && password.isEmpty()) return askPassword(ctx, a, sessId, false)
            say(ctx, a, "checking Spectrum…", "One moment.", log = false)
            val p = Prefs(ctx)
            val token = p.token
            if (token.isEmpty()) return stop("You are not signed in to Spectrum (Settings → Account).")
            // short timeouts: a notification button has well under a minute to finish
            val api = Moodle(p.site, token, connectMs = 8000, readMs = 12000)
            val supported = try { Attendance.supported(ctx, api, now) } catch (_: Exception) {
                return stop("Could not check with Spectrum, so nothing was sent.", retry = true)
            }
            if (!supported) return stop("Your Spectrum does not let this app sign attendance.")
            val late = { SystemClock.elapsedRealtime() - from > TAP_BUDGET_MS }
            when (val r = Attendance.sign(api, a.cmid, a.courseId, sessId, password, late) { Work.session() != session }) {
                is Attendance.Outcome.Signed -> {
                    // shown as absent: say so, and keep reminding
                    val absent = r.status.equals("Absent", ignoreCase = true)
                    Work.ifCurrent(session) { Attendance.record(ctx, a.course, a.start, r.status, now, a.cmid, a.end) }
                    tell(if (absent) "check your attendance" else "attendance recorded", "Spectrum shows you as ${r.status}.\n${r.session}")
                }
                is Attendance.Outcome.NeedPassword -> askPassword(ctx, a, r.sessId, r.wrong)
                is Attendance.Outcome.Stopped -> stop(r.why, r.retry, r.unsure)
            }
        } catch (_: Exception) {
            // never silent, and never the error's text: it could hold what you typed
            stop("The app could not finish.", retry = true, unsure = true)
        } finally {
            synchronized(busy) { busy.remove(a.id) }
        }
    }
}
