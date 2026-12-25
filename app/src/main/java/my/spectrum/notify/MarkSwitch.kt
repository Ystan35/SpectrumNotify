package my.spectrum.notify

import android.app.Activity
import android.view.ViewGroup
import android.widget.LinearLayout

/** A "Mark me present" switch, set from code with [show] so only your own changes are acted on. */
class MarkSwitch(val view: android.widget.Switch) {
    var touched = false
    var checking = false
    var silent = false
        private set
    /** Told after every change, yours or from code. */
    var changed: () -> Unit = {}

    fun show(on: Boolean) { silent = true; view.isChecked = on; silent = false; changed() }
}

/**
 * Adds a "Mark me present" switch to [col]. Turning it on explains it every time, then asks Spectrum whether this app
 * may sign attendance there (two read-only questions): anything but a clear yes turns it off again. [save] hears only
 * what holds: off when you turn it off, on after the clear yes.
 */
fun Activity.markSwitch(
    col: LinearLayout, title: String, help: String, on: Boolean, save: (Boolean) -> Unit = {},
): MarkSwitch {
    val sw = this.appSwitch().apply {
        text = title
        textSize = Type.BODY * Ui.fontScale
        setTextColor(Ui.TEXT)
        minHeight = dp(Ui.touch(48))
        isChecked = on
    }
    val mark = MarkSwitch(sw)
    col.addView(sw, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(12) })
    col.label(help, Type.CAPTION, Ui.DIM, 2)
    val state = col.label("", Type.CAPTION, Ui.ORANGE, 2)
    state.visibility = android.view.View.GONE
    fun tell(t: String) { state.text = t; state.visibility = if (t.isEmpty()) android.view.View.GONE else android.view.View.VISIBLE }
    var turn = 0   // an answer for a switch you have moved since is dropped
    fun verify(before: Boolean) {
        val asked = turn
        mark.checking = true
        tell("Checking with Spectrum…")
        val p = Prefs(this)
        val site = p.site
        Thread {
            val problem = try {
                val token = p.token
                if (token.isEmpty()) "Sign in to Spectrum first (Settings → Account)."
                else if (Attendance.check(Moodle(site, token)).supported) ""
                else "Your Spectrum does not let this app sign attendance."
            } catch (_: Exception) { "Could not reach Spectrum. Try again in a moment." }
            runOnUiThread {
                if (asked != turn) return@runOnUiThread
                mark.checking = false
                tell(problem)
                if (problem.isEmpty()) save(true) else { mark.show(false); mark.touched = before }
            }
        }.start()
    }
    sw.setOnCheckedChangeListener { _, checked ->
        if (mark.silent) return@setOnCheckedChangeListener
        mark.changed()
        // a switch you never got on is not a choice of yours
        val before = mark.touched
        mark.touched = true
        mark.checking = false
        turn++
        tell("")
        if (!checked) { save(false); return@setOnCheckedChangeListener }
        fun back() { mark.show(false); mark.touched = before }
        this.appDialog()
            .setTitle("Mark me present")
            .setMessage(
                "Mark me present, Join class and \"I'm going\" can each sign you on Spectrum: only use them when you attend.\n\n" +
                    "During class they sign you at once. In the hour before, Join class and \"I'm going\" sign you when class " +
                    "starts, whether or not you turn up.\n\n" +
                    "If the class has a password, you type it in the notification. The app does not save it.",
            )
            .setPositiveButton("Turn on") { _, _ -> verify(before) }
            .setNegativeButton("Cancel") { _, _ -> back() }
            .setOnCancelListener { back() }
            .show()
    }
    return mark
}

/**
 * "Sign by itself when class starts", under a course's Mark me present switch [above] and usable only while that is on.
 * Turning it on asks first; [save] hears off at once and on only after you agree (a form reads the switch instead).
 */
fun Activity.autoSwitch(
    col: LinearLayout, above: MarkSwitch, on: Boolean, save: (Boolean) -> Unit = {},
): MarkSwitch {
    val sw = this.appSwitch().apply {
        text = "Sign by itself when class starts"
        textSize = Type.BODY * Ui.fontScale
        setTextColor(Ui.TEXT)
        minHeight = dp(Ui.touch(48))
        isChecked = on
    }
    val auto = MarkSwitch(sw)
    col.addView(sw, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(8) })
    col.label("Unless you tap Cancel on the reminder before class.", Type.CAPTION, Ui.DIM, 2)
    above.changed = { sw.isEnabled = above.view.isChecked }
    above.changed()
    sw.setOnCheckedChangeListener { _, checked ->
        if (auto.silent) return@setOnCheckedChangeListener
        auto.touched = true
        if (!checked) { save(false); return@setOnCheckedChangeListener }
        this.appDialog()
            .setTitle("Sign by itself when class starts")
            .setMessage(
                "The app will tell Spectrum you are present when class starts, also on a day you do not go, unless you " +
                    "tap Cancel on the reminder before class. The app cannot undo it afterwards.",
            )
            .setPositiveButton("Turn on") { _, _ -> save(true) }
            .setNegativeButton("Cancel") { _, _ -> auto.show(false) }
            .setOnCancelListener { auto.show(false) }
            .show()
    }
    return auto
}
