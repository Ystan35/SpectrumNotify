package my.spectrum.notify

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.drawable.Drawable
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.TextView
import android.widget.Toast
import java.time.LocalDate
import kotlin.math.abs

/**
 * One class's attendance, as the Moodle app shows it: the sessions Spectrum lists, the choices for one of them, and the
 * figures. Spectrum is asked only by a tap (an Attendance button, Submit attendance, Try again, Check again), one call
 * each; a rotation or a return shows what was there.
 */
class AttendanceScreen : BaseActivity() {
    companion object {
        private const val MATCH = ViewGroup.LayoutParams.MATCH_PARENT
        private const val WRAP = ViewGroup.LayoutParams.WRAP_CONTENT

        /**
         * The one rule for which "Attendance" opens here: [a]'s page is an attendance page of your own Spectrum, with a
         * course id. null = open the page as before. For a notification too.
         */
        fun intent(ctx: Context, a: AttendanceMark.Ask?): Intent? {
            if (a == null || !a.page.startsWith(Prefs(ctx).site + "/", ignoreCase = true)) return null
            val i = AttendanceMark.intent(ctx, a, 0L).setClass(ctx, AttendanceScreen::class.java)
            return if (ctx is Activity) i else i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }

        fun intent(ctx: Context, c: Checker.ClassItem): Intent? {
            if (c.manual) return null
            val code = c.code.ifEmpty { c.course }
            val courseId = if (c.courseId != 0L) c.courseId else Links.courseIdForCode(ctx, code)
            return intent(ctx, AttendanceMark.of(code, courseId, Links.attendanceFor(ctx, c), c.start, c.end))
        }

        /** The Timetable's class on [date]; Spectrum's own times for it where the phone has them, as Join class takes. */
        fun intent(ctx: Context, s: Slot, date: LocalDate, courseId: Long, page: String): Intent? {
            val from = date.atStartOfDay(zone()).toEpochSecond() + s.start * 60L
            val to = from + (s.end - s.start) * 60L
            val known = Checker.classes(ctx).filter { it.code.equals(s.course, true) && it.start < to && from < it.end }
                .minByOrNull { abs(it.start - from) }
            return intent(ctx, AttendanceMark.of(s.course, courseId, page, known?.start ?: from, known?.end ?: to))
        }

        /** By class and page ([slot]); main thread only. Memory only, so nothing of it outlives the app. */
        private val held = HashMap<Pair<Int, Long>, Held>()
        internal fun resetForTest() = held.clear()

        private fun now() = System.currentTimeMillis() / 1000

        private const val WRONG_CODE = "Wrong class code, so nothing was recorded."
    }

    /** What the screen holds between taps, so a rotation shows it again without asking. Never the class code. */
    private class Held(val session: Int) {
        var screen: AttendanceScreen? = null
        var left = false
        /** What is being waited for; empty = nothing. */
        var busy = ""
        var listed: Attendance.Seen.Listed? = null
        var form: Attendance.Form? = null
        var of: Attendance.Session? = null
        var picked: Long? = null
        var wrongCode = false
        var failed: Attendance.Seen.Failed? = null
    }

    private lateinit var ask: AttendanceMark.Ask
    private lateinit var say: TextView
    private lateinit var body: LinearLayout
    private var h = Held(Work.session())
    /** Two pages can start at the same time: each keeps its own. */
    private val slot get() = ask.id to ask.cmid
    private var asking: android.app.AlertDialog? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        ask = AttendanceMark.from(intent) ?: return finish()
        val prior = held[slot]
        // a tap opened this screen, not Android putting it back (after a rotation, from memory or from Recents)
        val tapped = savedInstanceState == null && intent.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY == 0
        h = prior?.takeIf { it.session == h.session && (!tapped || it.busy.isNotEmpty()) } ?: Held(h.session)
        h.screen = this
        h.left = false
        held[slot] = h

        val kind = when (Timetable.preferLecAt(this, ask.course, ask.start)) { true -> " Lecture"; false -> " Tutorial"; null -> "" }
        val col = screen(
            "${Shorts.display(this, ask.course)}$kind · ${hhmm(ask.start)}–${hhmm(ask.end)}",
            R.drawable.ic_open_new, "Open in browser", onAction = { openUrl(ask.page) },
        )
        // the header's arrow steps back from the choices, as the system's Back does
        ((col.parent.parent as ViewGroup).getChildAt(0) as ViewGroup).getChildAt(0).setOnClickListener { onBackPressed() }
        say = col.label("", Type.BODY_L, Ui.TEXT, 12).apply {
            setTypeface(typeface, android.graphics.Typeface.BOLD)
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        }
        body = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS
        }
        col.addView(body)
        if (tapped && h !== prior) load() else draw()
    }

    override fun onResume() {
        super.onResume()
        recreateIfLookChanged()
        // signed out or another account since: what was read is not this one's to see
        if (h.session != Work.session()) { drop(); draw() }
        // a second screen of this class was on top and took the answers: take them back. Not drawn otherwise, so a
        // half-typed code survives looking at another app
        else if (h.screen !== this) { h.screen = this; h.left = false; draw() }
    }

    override fun onDestroy() {
        asking?.dismiss()
        if (h.screen === this) {
            h.screen = null
            // left for good, so the next tap reads afresh; a call still out keeps its place until it answers
            if (isFinishing) {
                h.left = true
                if (h.busy.isEmpty()) held.values.remove(h)
            }
        }
        super.onDestroy()
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        if (h.form == null || h.busy.isNotEmpty()) {
            @Suppress("DEPRECATION") super.onBackPressed()
            return
        }
        h.form = null
        h.wrongCode = false
        draw()
    }

    private fun drop() {
        h = Held(Work.session()).also { it.screen = this; held[slot] = it }
    }

    // ------------------------------------------------------------ one tap, one call

    private fun load() {
        // the first time ever: what opening attendance can do, and nothing is asked before a yes
        if (!Attendance.checkExplained(this)) return explain()
        val app = applicationContext
        val a = ask
        val session = h.session
        tap("Asking Spectrum…", Attendance.Seen.Failed("Spectrum's reply did not arrive.")) { Attendance.open(app, it, a, now(), session) }
    }

    private fun explain() {
        draw()
        asking = this.appDialog()
            .setTitle("Open attendance")
            .setMessage(Attendance.OPENING_SIGNS)
            .setPositiveButton("Open") { _, _ -> Attendance.setCheckExplained(this); load() }
            .setNegativeButton("Cancel") { _, _ -> finish() }
            .setOnCancelListener { finish() }
            .show()
    }

    private fun choose(s: Attendance.Session) {
        h.of = s
        val a = ask
        tap("Asking Spectrum…", Attendance.Seen.Failed("Could not reach Spectrum, so nothing was sent.")) {
            Attendance.choices(it, a, s.sessId)
        }
    }

    private fun submit(code: String) {
        val form = h.form ?: return
        val sent = h.of ?: return
        val status = h.picked
        if (form.statuses.isNotEmpty() && status == null || form.password && code.isEmpty()) return
        val app = applicationContext
        val a = ask
        val session = h.session
        tap("Sending to Spectrum…", Attendance.MAYBE) { Attendance.submit(app, it, a, sent, status, code, now(), session) }
    }

    /** Nothing starts while a call is out. [lost] stands for an answer that never came. */
    private fun tap(waiting: String, lost: Attendance.Seen.Failed, call: (Moodle) -> Attendance.Seen) {
        if (h.busy.isNotEmpty()) return
        if (h.session != Work.session()) { drop(); draw(); return }
        val mine = h
        mine.busy = waiting
        mine.failed = null
        mine.wrongCode = false
        draw()
        val app = applicationContext
        Thread {
            val seen = try {
                val p = Prefs(app)
                val token = p.token
                if (token.isEmpty()) Attendance.Seen.Failed("You are not signed in to Spectrum (Settings → Account).")
                else call(Moodle(p.site, token))
            } catch (_: Throwable) {
                lost
            }
            Handler(Looper.getMainLooper()).post { got(mine, seen) }
        }.start()
    }

    /** The answer goes to whichever screen is showing this class now, which a rotation may have changed. */
    private fun got(mine: Held, seen: Attendance.Seen) {
        // you left while your choice was on its way: what went wrong with it is still said
        val unseen = mine.left && mine.form != null && mine.session == Work.session()
        mine.busy = ""
        when (seen) {
            is Attendance.Seen.Listed -> { mine.listed = seen; mine.form = null }
            is Attendance.Seen.Choices -> { mine.form = seen.form; mine.picked = null }
            Attendance.Seen.WrongCode -> mine.wrongCode = true
            is Attendance.Seen.Failed -> { mine.failed = seen; mine.form = null }
        }
        if (unseen) when (seen) {
            is Attendance.Seen.Failed -> seen.why
            Attendance.Seen.WrongCode -> WRONG_CODE
            else -> null
        }?.let { Toast.makeText(applicationContext, it, Toast.LENGTH_LONG).show() }
        if (mine.left) held.values.remove(mine)
        val shown = mine.screen?.takeIf { it.h === mine } ?: return
        // an answer for an account that has signed out is thrown away
        if (mine.session != Work.session()) shown.drop()
        shown.draw()
    }

    // ------------------------------------------------------------ what is shown

    private fun draw() {
        body.removeAllViews()
        val failed = h.failed
        val form = h.form
        val listed = h.listed
        val words = when {
            h.busy.isNotEmpty() -> h.busy
            failed != null -> failed.why
            h.wrongCode -> WRONG_CODE
            form == null -> listed?.said.orEmpty()
            else -> ""
        }
        say.text = words
        say.setTextColor(if (h.busy.isEmpty() && (failed != null || h.wrongCode)) Ui.ORANGE else Ui.TEXT)
        say.visibility = if (words.isEmpty()) View.GONE else View.VISIBLE
        when {
            h.busy.isNotEmpty() -> {}
            failed != null -> {
                failed.again?.let { body.btn(it, Emphasis.PRIMARY) { load() } }
                val page = AttendancePage.intent(this, ask.page)
                if (page == null) body.btn("Open in browser") { openUrl(ask.page) }
                else body.btn("Open Spectrum page") { startActivity(page) }
            }
            form != null -> drawForm(form)
            listed != null -> drawList(listed)
            else -> body.btn("Load attendance", Emphasis.PRIMARY) { load() }
        }
    }

    private fun drawList(listed: Attendance.Seen.Listed) {
        val sessions = listed.page.sessions
        val toSign = sessions.count { it.status.isEmpty() && it.sessId != 0L }
        for (s in sessions) {
            body.label(s.time, Type.BODY_L, Ui.TEXT, 16)
            if (s.status.isEmpty() && s.sessId != 0L) {
                val button = body.btn("Submit attendance", if (toSign == 1) Emphasis.PRIMARY else Emphasis.SECONDARY) { choose(s) }
                button.contentDescription = "Submit attendance, ${s.time}"
            } else {
                body.label(s.status.ifEmpty { Attendance.NOT_SIGNED }, Type.BODY, Ui.TEXT, 4)
            }
        }
        // nothing to act on and nothing recorded: a session may open later
        if (sessions.none { it.status.isNotEmpty() || it.sessId != 0L }) body.btn("Check again") { load() }
        if (listed.figures.isEmpty()) return
        body.addView(View(this).apply { setBackgroundColor(Ui.BORDER) },
            LinearLayout.LayoutParams(MATCH, 1).apply { topMargin = dp(24); bottomMargin = dp(8) })
        for ((label, value) in listed.figures) body.addView(LinearLayout(this).apply {
            setPadding(0, dp(3), 0, dp(3))
            isFocusable = true   // a screen reader says the label with its value
            addView(tv(label, Type.LABEL, Ui.DIM), lp(0, WRAP, 1f).apply { rightMargin = dp(12) })
            addView(tv(value, Type.LABEL, Ui.TEXT), lp(WRAP, WRAP))
        })
    }

    private fun drawForm(form: Attendance.Form) {
        val session = h.of ?: return
        body.label(session.time, Type.BODY_L, Ui.TEXT, 12)
        var code: EditText? = null
        var send: Button? = null
        fun ready() {
            val ok = (form.statuses.isEmpty() || h.picked != null) && code?.text?.isBlank() != true
            send?.isEnabled = ok
            send?.alpha = if (ok) 1f else 0.45f
        }
        if (form.statuses.isNotEmpty()) {
            val group = RadioGroup(this).apply { isSaveFromParentEnabled = false }
            for ((id, words) in form.statuses) group.addView(choice(id, words) { ready() }, RadioGroup.LayoutParams(MATCH, WRAP))
            body.addView(group, lp(MATCH, WRAP).apply { topMargin = dp(8) })
        }
        if (form.password) {
            val name = body.label("Class code", Type.LABEL, Ui.TEXT, 16)
            code = body.field("").apply {
                id = View.generateViewId()
                name.labelFor = id
                // typed as shown in class and kept nowhere: not in saved state, by autofill or by the keyboard
                isSaveEnabled = false
                importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO
                val face = typeface
                inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD or
                    InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
                typeface = face
                imeOptions = EditorInfo.IME_ACTION_DONE or EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING
                addTextChangedListener(object : TextWatcher {
                    override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
                    override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
                    override fun afterTextChanged(s: Editable?) = ready()
                })
            }
        }
        send = body.btn("Submit attendance", Emphasis.PRIMARY) {
            val typed = code?.text?.toString()?.trim().orEmpty()
            code?.text?.clear()
            submit(typed)
        }
        ready()
    }

    /** One large row with its round choice at the right, as in the Moodle app. */
    private fun choice(status: Long, words: String, picked: () -> Unit) = choiceRow(words, ringAtEnd = true).apply {
        minHeight = dp(56)
        minimumHeight = dp(56)
        background = rippleBg(Ui.BG, 0, this@AttendanceScreen, Radius.SM)
        isChecked = h.picked == status
        setOnClickListener { h.picked = status; picked() }
    }
}
