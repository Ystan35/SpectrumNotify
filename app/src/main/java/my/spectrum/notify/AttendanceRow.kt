package my.spectrum.notify

import android.app.Activity
import android.app.NotificationManager
import android.os.Handler
import android.os.Looper
import android.view.View
import android.widget.LinearLayout
import android.widget.Toast

/**
 * The quiet "Attendance: not checked · Check on Spectrum" row on a class (Home, the course page for today). In the hour
 * before a class with the switch on it offers "I'm going". Building or redrawing it reads the phone only; Spectrum is
 * asked on a tap and at no other time.
 */
object AttendanceRow {
    private val main = Handler(Looper.getMainLooper())
    /** Classes with a call running → redraws the row now on screen when it returns. Main thread only. */
    private val running = HashMap<String, () -> Unit>()
    /** Why the last tap got no status. Not kept across restarts. */
    private val problems = HashMap<String, String>()

    internal fun resetForTest() { running.clear(); problems.clear() }

    /** The class's attendance page, or null when this class gets no row. */
    internal fun ask(ctx: Activity, c: Checker.ClassItem, now: Long): AttendanceMark.Ask? {
        val code = c.code.ifEmpty { c.course }
        if (now < c.start) {
            // before it starts: only for "I'm going", with the switch on, an hour ahead at most
            if (c.start - now > AttendanceMark.EARLY_S || !Attendance.on(ctx, code)) return null
        } else if (localDt(now).toLocalDate() != localDt(c.start).toLocalDate()) return null
        // taken by the lecturer or by Teams recording, or switched to none: nothing to look at
        if (c.manual || Timetable.attByLecturer(ctx, code) || Timetable.attMode(ctx, code) == "none") return null
        val courseId = c.courseId.takeIf { it != 0L } ?: Links.courseIdForCode(ctx, code)
        return AttendanceMark.of(code, courseId, Links.attendanceFor(ctx, c), c.start, c.end)
    }

    fun view(activity: Activity, c: Checker.ClassItem, clock: () -> Long = { System.currentTimeMillis() / 1000 }): View? {
        val a = ask(activity, c, clock()) ?: return null
        return object : LinearLayout(activity) {
            private var shown = ""
            private val key = "${a.course}:${a.start}"

            init {
                orientation = LinearLayout.VERTICAL
                fill()
            }

            // back from a notification or the Spectrum page: what is saved may have changed
            override fun onWindowFocusChanged(hasWindowFocus: Boolean) {
                super.onWindowFocusChanged(hasWindowFocus)
                if (hasWindowFocus) fill()
            }

            private fun fill() {
                val ctx = context
                if (clock() < a.start) return fillEarly()
                val busy = key in running
                if (busy) running[key] = ::fill
                val last = Attendance.lastCheck(ctx, a.course, a.start)
                val signed = Attendance.marked(ctx, a.course, a.start)
                val problem = problems[key]
                val status = when {
                    busy -> "checking…"
                    signed -> last?.status.orEmpty().ifEmpty { "signed" }.let { "$it ✓" }
                    last == null -> "not checked"
                    else -> last.status
                }
                // the app signs only courses you switched on; for the others, the page is where you sign
                val notSigned = !busy && !signed && last?.status == Attendance.NOT_SIGNED
                val on = Attendance.on(ctx, a.course)
                val offerMark = notSigned && on && AttendanceMark.canTap(ctx, a, clock())
                val offerPage = problem != null || (notSigned && !on)
                val state = "$status|${last?.at}|$problem|$offerMark|$offerPage"
                if (state == shown) return
                shown = state
                removeAllViews()
                addView(ctx.tv(if ('\n' in status) "Attendance:\n$status" else "Attendance: $status", Type.LABEL, Ui.TEXT))
                if (last != null && !signed && !busy) addView(ctx.tv("Checked at ${hhmm(last.at)}", Type.CAPTION, Ui.DIM))
                if (busy) return
                if (problem != null) addView(ctx.tv(problem, Type.LABEL, Ui.TEXT))
                val buttons = FlowRow(ctx, ctx.dp(8))
                fun add(label: String, onClick: () -> Unit) = buttons.addView(ctx.button(label, Emphasis.TERTIARY) { onClick() })
                if (!signed) add("Check on Spectrum") { askToCheck() }
                if (offerMark) add("Mark me present") { mark() }
                if (offerPage) add("Open Spectrum page") {
                    AttendanceMark.pageIntent(activity, a)?.let { activity.startActivity(it) } ?: activity.openUrl(a.page)
                }
                if (buttons.childCount > 0) place(buttons)
            }

            // moved left by a button's own padding: the words line up with the text above, and two fit on one line
            private fun place(buttons: FlowRow) = addView(buttons, LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { marginStart = -context.dp(12) })

            /** Not started: say you are going, or take it back. */
            private fun fillEarly() {
                val ctx = context
                val plan = Attendance.plan(ctx, a.course, a.start)
                val planned = plan == Attendance.TAP || plan == Attendance.AUTO && Attendance.autoOn(ctx, a.course)
                val state = "early|$planned"
                if (state == shown) return
                shown = state
                removeAllViews()
                val at = hhmm(a.start)
                addView(ctx.tv(if (planned) "Attendance: will be signed at $at" else "Attendance: not signed yet", Type.LABEL, Ui.TEXT))
                addView(ctx.tv(if (planned) "It signs at $at whether or not you are there."
                    else "\"I'm going\" signs you at $at: tap it only if you will attend.", Type.CAPTION, Ui.DIM))
                val buttons = FlowRow(ctx, ctx.dp(8))
                buttons.addView(ctx.button(if (planned) "Cancel" else "I'm going", Emphasis.TERTIARY) {
                    if (planned) {
                        // a notice still saying it will be signed would now be wrong. Too late, it is the answer or the code box
                        if (AttendanceMark.cancel(ctx, a, clock()))
                            activity.getSystemService(NotificationManager::class.java).cancel(a.id)
                    } else AttendanceMark.attending(activity.applicationContext, a, clock())
                        ?.let { Toast.makeText(ctx, it, Toast.LENGTH_LONG).show() }
                    fill()
                })
                place(buttons)
            }

            private fun askToCheck() {
                // the first time, and every time once the class has ended
                if (Attendance.checkExplained(activity) && clock() <= a.end) return check()
                activity.appDialog()
                    .setTitle("Check on Spectrum")
                    .setMessage(Attendance.OPENING_SIGNS)
                    .setPositiveButton("Check") { _, _ -> Attendance.setCheckExplained(activity); check() }
                    .setNegativeButton("Cancel", null)
                    .show()
            }

            private fun check() {
                val app = activity.applicationContext
                val now = clock()
                val session = Work.session()   // whose answer this will be
                inBackground {
                    val p = Prefs(app)
                    val token = p.token
                    if (token.isEmpty()) "You are not signed in to Spectrum (Settings → Account)."
                    else Attendance.look(app, Moodle(p.site, token, connectMs = 8000, readMs = 12000),
                        a.cmid, a.courseId, a.course, a.start, now, session, a.end)
                }
            }

            private fun mark() {
                // the answer and the password box are notifications
                if (!activity.getSystemService(NotificationManager::class.java).areNotificationsEnabled()) {
                    problems[key] = "Turn on notifications for this app to sign from here."
                    return fill()
                }
                Toast.makeText(activity, "Spectrum's answer arrives as a notification.", Toast.LENGTH_LONG).show()
                val app = activity.applicationContext
                val now = clock()
                inBackground { AttendanceMark.run(app, a, 0L, "", now); null }
            }

            /** [work] off the main thread, one at a time for this class; it returns why there is no answer, or null. */
            private fun inBackground(work: () -> String?) {
                if (key in running) return
                problems.remove(key)
                running[key] = ::fill
                fill()
                Thread {
                    // whatever went wrong, nothing about the page or the password reaches the log
                    val problem = try { work() } catch (_: Throwable) { "The app could not finish checking." }
                    main.post {
                        if (problem != null) problems[key] = problem
                        running.remove(key)?.invoke()
                    }
                }.start()
            }
        }
    }
}
