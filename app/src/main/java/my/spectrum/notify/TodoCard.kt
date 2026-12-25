package my.spectrum.notify

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.graphics.Paint
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.InsetDrawable
import android.graphics.drawable.LayerDrawable
import android.graphics.drawable.StateListDrawable
import android.text.InputFilter
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.view.accessibility.AccessibilityNodeInfo
import android.view.animation.OvershootInterpolator
import android.widget.CheckBox
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout

private const val MATCH = android.view.ViewGroup.LayoutParams.MATCH_PARENT
private const val WRAP = android.view.ViewGroup.LayoutParams.WRAP_CONTENT

/** One thing of "today": a deadline ([due]) or an item of your own ([own]). */
class TodayTask(
    val title: String,
    val done: Boolean,
    val due: Checker.DueItem? = null,
    val own: Todo.Item? = null,
    /** When Spectrum says you handed it in today (epoch seconds); 0 = not handed in. Such a tick stays on. */
    val handedIn: Long = 0L,
)

object TodayList {
    /**
     * What is on for today, for Home's To do card and Oli alike, so they agree: late work still open, work due within
     * 24 hours, your own items, and work handed in today. Ticked ones stay until midnight. Reads only what is on the
     * phone, never Spectrum.
     */
    fun of(ctx: Context, now: Long = System.currentTimeMillis() / 1000, due: List<Checker.DueItem> = Checker.overview(ctx).due): List<TodayTask> {
        val today = localDt(now).toLocalDate()
        val handed = Work.records(ctx).filter {
            it.str("state") in setOf("submitted", "attempted") && it.optLong("handedIn") > 0 &&
                localDt(it.optLong("handedIn")).toLocalDate() == today && !Checker.isHiddenDeadline(ctx, it)
        }.sortedBy { it.optLong("handedIn") }
        val handedIds = handed.map { it.optLong("id") }.toSet()
        val late = Checker.lateDue(ctx, now)
        val ticked = Checker.doneToday(ctx)
        val tickedIds = ticked.map { it.eventId }.toSet()
        val listed = (late + due).map { it.eventId }.toSet()
        // ticked today and no longer listed (its time passed, or Spectrum dropped it): still here until midnight
        val gone = ticked.filter { it.eventId !in listed }
        val work = (late + due.filter { it.ts - now <= 86400 } + gone).distinct().sortedBy { it.ts }.mapNotNull { d ->
            if (d.eventId in handedIds) return@mapNotNull null
            val done = Checker.isTaskDone(ctx, d.name, d.eventId, d.ts)
            if (done && d.eventId !in tickedIds) null else TodayTask(d.name, done, due = d)   // ticked on an earlier day
        }
        return work +
            Todo.today(Todo.all(ctx), today).map { TodayTask(it.text, it.ticked != null, own = it) } +
            handed.map {
                val d = Checker.DueItem(it.str("name").ifEmpty { "Deadline" }, it.str("course"), it.optLong("due"), it.str("url"),
                    it.optLong("id"), courseId = it.optLong("courseid"))
                TodayTask(d.name, true, due = d, handedIn = it.optLong("handedIn"))
            }
    }
}

/**
 * Home's To do card: [today]'s rows with their tick boxes and "Add a to-do", then the [later] deadlines under a thin
 * line. [onChanged] redraws the page.
 */
fun Activity.fillTodo(box: LinearLayout, today: List<TodayTask>, later: List<Checker.DueItem>, now: Long, onChanged: () -> Unit) {
    box.removeAllViews()
    if (today.isNotEmpty() && today.all { it.done }) box.addView(allDone(), lp(MATCH, WRAP))
    for (t in today) box.addView(todayRow(t, now, onChanged), lp(MATCH, WRAP))
    box.addView(addRow(onChanged), lp(MATCH, WRAP))
    if (later.isEmpty()) return
    box.sheetDivider()
    for ((i, d) in later.withIndex()) {
        if (i > 0) box.addView(View(this).apply { setBackgroundColor(Ui.BORDER) }, lp(MATCH, maxOf(1, dp(1))))
        box.addView(laterRow(d, now, onChanged), lp(MATCH, WRAP))
    }
}

private fun Activity.todayRow(t: TodayTask, now: Long, onChanged: () -> Unit): View {
    val key = "todo:" + (t.own?.let { "o${it.id}" } ?: "w${t.due?.eventId}")
    val line = todayLine(t, now)
    val row = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
    }
    val size = dp(Ui.touch(48))
    row.addView(CheckBox(this).apply {
        tag = key
        buttonDrawable = null
        background = InsetDrawable(tickBox(), (size - dp(22)) / 2)   // a 22dp circle in its own 48dp
        isChecked = t.done
        isEnabled = t.handedIn == 0L
        contentDescription = (if (t.handedIn > 0) "Handed in: " else "Done: ") + t.title
        pressRipple(Radius.PILL)
        setOnClickListener { setTodayDone(t, isChecked, key, onChanged) }
    }, LinearLayout.LayoutParams(size, size))
    val words = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        gravity = Gravity.CENTER_VERTICAL
        minimumHeight = size
        setPadding(dp(4), dp(6), dp(4), dp(6))
        isClickable = true
        isFocusable = true
        pressRipple(Radius.SM)
        contentDescription = "${t.title}, $line" + (if (t.done) ", done" else "")
        setOnClickListener {
            val own = t.own
            val due = t.due
            if (own != null) ownSheet(own, onChanged) else if (due != null) showDueSheet(due, onChanged)
        }
    }
    words.addView(tv(t.title, Type.BODY_L, if (t.done) Ui.DIM else Ui.TEXT, true).apply {
        maxLines = 3
        ellipsize = TextUtils.TruncateAt.END
        if (t.done) paintFlags = paintFlags or Paint.STRIKE_THRU_TEXT_FLAG
    })
    val urgent = !t.done && t.due != null
    words.addView(tv(line, Type.CAPTION, if (urgent) Ui.RED else Ui.DIM, urgent))
    row.addView(words, lp(0, WRAP, 1f))
    return row
}

/** The one line under a title: the course, then when it is due, that it is late, or when you handed it in. */
private fun Context.todayLine(t: TodayTask, now: Long): String {
    val d = t.due ?: return "Your to-do"
    val course = if (d.course.isEmpty()) "" else Shorts.display(this, d.course) + " · "
    val day = dayLabel(d.ts).let { if (it == "Today" || it == "Tomorrow") it.lowercase() else it }
    return course + when {
        t.handedIn > 0 -> "Handed in ${hhmm(t.handedIn)}"
        d.ts <= now && !t.done -> Work.lateNote(Work.record(this, d.eventId), now).replaceFirstChar { it.lowercase() }
        else -> "due $day ${hhmm(d.ts)}"
    }
}

/** A tick or an untick from the card, with Undo. A deadline's is "Mark as done": it stays on this phone. */
private fun Activity.setTodayDone(t: TodayTask, done: Boolean, key: String, onChanged: () -> Unit) {
    fun set(on: Boolean) {
        val own = t.own
        val due = t.due
        if (own != null) {
            if (on) Todo.tick(this, own.id, own.ticked ?: System.currentTimeMillis() / 1000) else Todo.untick(this, own.id)
        } else if (due != null) Checker.setTaskDone(this, due.name, on, due.eventId, due.ts)
        onChanged()
    }
    set(done)
    undoBar(if (done) "Ticked off" else "Back on your list") { set(!done) }
    // the rows were rebuilt: TalkBack stays on the box just used
    findViewById<View>(android.R.id.content).findViewWithTag<View>(key)
        ?.performAccessibilityAction(AccessibilityNodeInfo.ACTION_ACCESSIBILITY_FOCUS, null)
}

/** A round tick box: an empty ring, or a filled disc with the tick. */
internal fun Context.tickBox(): Drawable {
    val ring = GradientDrawable().apply { shape = GradientDrawable.OVAL; setStroke(dp(2), Ui.BORDER_STRONG) }
    val disc = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(Ui.GREEN) }
    val tick = getDrawable(R.drawable.ic_check)?.mutate()?.apply { setTint(Ui.BG) }
    return StateListDrawable().apply {
        addState(intArrayOf(android.R.attr.state_checked), LayerDrawable(arrayOf(disc, InsetDrawable(tick, dp(3)))))
        addState(intArrayOf(), ring)
    }
}

/** Your own item's words: the one thing to do with it here is delete it. */
private fun Activity.ownSheet(item: Todo.Item, onChanged: () -> Unit) {
    var dialog: AlertDialog? = null
    val sheet = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
    sheet.addView(tv(item.text, Type.TITLE, Ui.TEXT, true).apply { setPadding(0, 0, 0, dp(8)) })
    sheet.sheetRow(R.drawable.ic_close, "Delete") {
        dialog?.dismiss()
        Todo.remove(this, item.id)
        onChanged()
        undoBar("Deleted") { Todo.restore(this, item); onChanged() }
    }
    dialog = showSheet(sheet)
}

/** "Add a to-do", the last row of today. */
private fun Activity.addRow(onChanged: () -> Unit): View {
    val row = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        minimumHeight = dp(Ui.touch(48))
        isClickable = true
        isFocusable = true
        pressRipple(Radius.SM)
        contentDescription = "Add a to-do"
        setOnClickListener { addDialog(onChanged) }
    }
    row.addView(ImageView(this).apply {
        setImageResource(R.drawable.ic_add)
        setColorFilter(Ui.CYAN)
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
    }, LinearLayout.LayoutParams(dp(Ui.touch(48)), dp(22)))   // in line with the tick boxes
    row.addView(tv("Add a to-do", Type.BODY_L, Ui.CYAN, true).apply { setPadding(dp(4), 0, 0, 0) })
    return row
}

internal fun Activity.addDialog(onChanged: () -> Unit) {
    val field = editText().apply {
        hint = "What to do"
        setSingleLine()
        filters = arrayOf(InputFilter.LengthFilter(Todo.MAX_TEXT))
    }
    val box = LinearLayout(this).apply {
        setPadding(dp(24), dp(8), dp(24), 0)
        addView(field, lp(MATCH, WRAP))
    }
    this.appDialog()
        .setTitle("Add a to-do")
        .setView(box)
        .setPositiveButton("Add") { _, _ -> if (Todo.add(this, field.text.toString()) != null) onChanged() }
        .setNegativeButton("Cancel", null)
        .show()
        .window?.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE)
    field.requestFocus()
}

/** Everything on today's list is ticked: Oli's happy picture, still when animations are off. */
private fun Activity.allDone(): View {
    val row = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(dp(4), dp(4), dp(4), dp(8))
    }
    val owl = ImageView(this).apply {
        tag = "todoDone"
        setImageResource(OliMood.DONE.art)
        background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(Ui.HERO_B); setStroke(dp(2), Ui.ACCENT) }
        setPadding(dp(4), dp(4), dp(4), dp(4))
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
    }
    row.addView(owl, LinearLayout.LayoutParams(dp(48), dp(48)).apply { rightMargin = dp(12) })
    row.addView(tv("All done for today", Type.TITLE, Ui.TEXT, true))
    if (!FloatingOli.still(this)) {
        owl.scaleX = 0.7f
        owl.scaleY = 0.7f
        owl.animate().scaleX(1f).scaleY(1f).setDuration(250).setInterpolator(OvershootInterpolator()).start()
    }
    return row
}

/** A deadline further off: its name, when it is due, and a tap for its panel. */
private fun Activity.laterRow(d: Checker.DueItem, now: Long, onChanged: () -> Unit): View {
    val left = d.ts - now
    val col = if (left < 3 * 86400) Ui.PURPLE else Ui.DIM
    val isDone = Checker.isTaskDone(this, d.name, d.eventId, d.ts)
    val texts = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
    texts.addView(tv(d.name, Type.BODY_L, Ui.TEXT, true).apply {
        maxLines = 2
        ellipsize = TextUtils.TruncateAt.END
        if (isDone) paintFlags = paintFlags or Paint.STRIKE_THRU_TEXT_FLAG
    })
    val course = if (d.course.isNotEmpty()) Shorts.display(this, d.course) + " · " else ""
    texts.addView(tv(course + (if (isDone) "done" else "due in ${relShort(left)}") + " · " + dayLabel(d.ts), Type.CAPTION, if (isDone) Ui.DIM else col, !isDone))
    val row = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(dp(4), dp(10), dp(4), dp(10))
        minimumHeight = dp(Ui.touch(48))
        isClickable = true
        pressRipple(Radius.SM)
        setOnClickListener { showDueSheet(d, onChanged) }
        contentDescription = "${d.name}, due in ${relShort(left)}" + (if (isDone) ", marked done" else "")
    }
    row.addView(texts, lp(0, WRAP, 1f))
    row.addView(ImageView(this).apply {
        setImageResource(R.drawable.ic_chevron_right)
        setColorFilter(Ui.DIM)
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
    }, LinearLayout.LayoutParams(dp(20), dp(20)))
    return row
}
