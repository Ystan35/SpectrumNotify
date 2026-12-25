package my.spectrum.notify

import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.text.TextUtils
import android.view.View
import android.widget.LinearLayout
import android.widget.Toast

/**
 * One deadline as a bottom sheet: View task, Mark as done, Hide (with Undo). Home's To do card and the course page
 * both open it; [onChanged] redraws the caller after done or hide. Work you handed in has nothing to mark.
 */
fun Activity.showDueSheet(d: Checker.DueItem, onChanged: () -> Unit): android.app.AlertDialog {
    var dialog: android.app.AlertDialog? = null
    val isDone = Checker.isTaskDone(this, d.name, d.eventId, d.ts)
    val handedIn = Work.record(this, d.eventId)?.str("state") in setOf("submitted", "attempted")
    val sheet = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
    val left = d.ts - System.currentTimeMillis() / 1000
    val col = if (left < 86400) Ui.RED else Ui.PURPLE
    val ahead = if (left < 0) "Was due " else "Due in " + relShort(left) + " · "
    sheet.addView(tv(ahead + dayLabel(d.ts) + ", " + hhmm(d.ts), Type.LABEL, col, true))
    sheet.addView(tv(d.name, Type.HEADLINE, Ui.TEXT, true).apply { setPadding(0, dp(4), 0, 0); maxLines = 3; ellipsize = TextUtils.TruncateAt.END })
    if (d.course.isNotEmpty()) sheet.addView(tv(Shorts.display(this, d.course), Type.LABEL, Ui.DIM).apply { setPadding(0, dp(2), 0, 0) })
    if (isDone || handedIn) sheet.addView(iconText(R.drawable.ic_check, if (handedIn) "Handed in" else "Marked as done", Type.CAPTION, Ui.GREEN, true).apply { setPadding(0, dp(8), 0, 0) })

    sheet.addView(View(this), LinearLayout.LayoutParams(0, dp(8)))
    fun row(icon: Int, title: String, line: String, go: () -> Unit) = sheet.sheetRow(icon, title, line) { dialog?.dismiss(); go() }
    if (d.mod == "assign") row(R.drawable.ic_arrow_up, "Submit files", "Add or scan, preview, send") { SubmitActivity.open(this, d) }
    if (d.url.isNotEmpty()) row(R.drawable.ic_open_new, "View task", "Opens the Spectrum page") { try { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(d.url))) } catch (_: Exception) { Toast.makeText(this, "Cannot open link", Toast.LENGTH_SHORT).show() } }
    if (d.mod == "assign" || d.url.isNotEmpty()) sheet.sheetDivider()
    if (!handedIn) row(
        if (isDone) R.drawable.ic_circle else R.drawable.ic_check,
        if (isDone) "Mark as not done" else "Mark as done",
        if (isDone) "Back on your list, with reminders" else "Struck through, no more reminders",
    ) {
        Checker.setTaskDone(this, d.name, !isDone, d.eventId, d.ts)
        onChanged()
    }
    row(R.drawable.ic_close, "Hide this (wrong?)", "Removed with its reminders; you can undo") {
        // by id, and by name so its reminders leave the Notifications list too
        if (d.eventId != 0L) NotifyLog.hideEvent(this, "dl:" + d.eventId, d.name, d.course, d.ts)
        NotifyLog.hideEvent(this, Checker.hiddenNameKey(d.name), d.name, d.course, d.ts)
        onChanged()
        undoBar("Deadline hidden") {
            if (d.eventId != 0L) NotifyLog.unhideEvent(this, "dl:" + d.eventId)
            NotifyLog.unhideEvent(this, Checker.hiddenNameKey(d.name))
            onChanged()
        }
    }
    val dlg = showSheet(sheet)
    dialog = dlg
    return dlg
}
