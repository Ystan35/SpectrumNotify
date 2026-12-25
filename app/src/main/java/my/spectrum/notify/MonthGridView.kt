package my.spectrum.notify

import android.app.Activity
import android.app.AlertDialog
import android.graphics.Typeface
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.TextView
import java.time.LocalDate
import java.time.YearMonth
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * Month-grid calendar (replaces the flat Events list, per user decision):
 * month header with ‹ ›, 7-column day cells with markers, tap a day → its timeline under the grid.
 * Markers as on the rail: a round dot for classes, a diamond for your events. The chosen day is filled.
 */
object MonthGridView {

    /** Occurrences of your events per date within [month]. */
    private fun eventsIn(activity: Activity, month: YearMonth): Map<LocalDate, List<Events.Event>> {
        val out = HashMap<LocalDate, MutableList<Events.Event>>()
        val start = month.atDay(1)
        for (e in Events.all(activity) + PhoneCalendar.cached(activity, start, month.atEndOfMonth())) {
            for (n in 0L until month.lengthOfMonth()) {
                val d = start.plusDays(n)
                if (e.occursOn(d)) out.getOrPut(d) { ArrayList() }.add(e)
            }
        }
        return out
    }

    // the month and day you were looking at survive re-renders (e.g. after adding an event),
    // but a calendar opened much later starts again at today
    private var keptMonth: YearMonth? = null
    private var keptSel: LocalDate? = null
    private var keptAt = 0L

    /** Renders the whole month view into [box]. [onChanged] after edits; [onClass] when a class in the day timeline is tapped. */
    fun render(activity: Activity, box: LinearLayout, onClass: ((Slot, LocalDate) -> Unit)? = null, onChanged: () -> Unit) {
        val dp = { n: Int -> (n * activity.resources.displayMetrics.density).toInt() }
        val fresh = System.currentTimeMillis() - keptAt < 30 * 60 * 1000L
        var month: YearMonth = (if (fresh) keptMonth else null) ?: YearMonth.now(zone())
        var selected: LocalDate = (if (fresh) keptSel else null) ?: LocalDate.now(zone())
        fun keep() { keptMonth = month; keptSel = selected; keptAt = System.currentTimeMillis() }

        // what each day holds: class days (Mon-Sun during teaching weeks), event days,
        // academic markers. Days with NOTHING stay completely plain — no color at all.
        // each date shows the classes of ITS semester (different subjects each semester); one list per semester
        val bySem = HashMap<String?, List<Slot>>()
        fun classesOn(date: LocalDate): List<Slot> {
            val sem = AcademicCalendar.labelFor(activity, date)
            return Timetable.on(bySem.getOrPut(sem) { Timetable.all(activity, sem) }, date)
        }

        val holder = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
        box.addView(holder, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))

        lateinit var redraw: () -> Unit
        val dayDetails = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
        // swipe the day's timeline sideways for the next / previous day (the grid follows, month too)
        val dayPager = HeroPager(activity).apply {
            addView(dayDetails)
            canGo = { true }
            onCommit = { dir -> selected = selected.plusDays(dir.toLong()); month = YearMonth.from(selected); redraw() }
        }

        /** Another month: keep the selected day inside it (today when it is this month). */
        fun showMonth(m: YearMonth) {
            month = m
            if (YearMonth.from(selected) != m) selected = if (YearMonth.from(LocalDate.now(zone())) == m) LocalDate.now(zone()) else m.atDay(1)
            redraw()
        }

        redraw = {
            keep()
            holder.removeAllViews()
            // a newer render replaced this one: its holder is gone, and redrawing it would overwrite keptMonth / keptSel
            PhoneCalendar.refresh(activity, month.atDay(1), month.atEndOfMonth()) { if (holder.isAttachedToWindow) redraw() }

            // ---- header: ‹ month ›
            val head = LinearLayout(activity).apply {
                gravity = Gravity.CENTER_VERTICAL
                setPadding(0, dp(10), 0, dp(4))
            }
            fun arrowBtn(arrow: String, desc: String, onClick: () -> Unit): TextView =
                TextView(activity).apply {
                    // "‹" / "›" name the direction; the chevron icon is drawn instead of the character
                    setCompoundDrawablesRelativeWithIntrinsicBounds(if (arrow == "‹") R.drawable.ic_chevron_left else R.drawable.ic_chevron_right, 0, 0, 0)
                    compoundDrawableTintList = android.content.res.ColorStateList.valueOf(Ui.TEXT)
                    minHeight = dp(Ui.touch(48)); minWidth = dp(Ui.touch(48))
                    gravity = Gravity.CENTER
                    setPadding(dp(12), 0, dp(12), 0)
                    contentDescription = desc
                    background = rippleBg(Ui.BG, Ui.BORDER, activity, Radius.SM)
                    setOnClickListener { onClick() }
                }
            head.addView(arrowBtn("‹", "Previous month") { showMonth(month.minusMonths(1)) })
            // center = date picker: jump straight to any month (faster than ‹ › spamming)
            head.addView(TextView(activity).apply {
                text = month.format(DateTimeFormatter.ofPattern("MMMM yyyy"))
                textSize = Type.BODY_L * Ui.fontScale; setTextColor(Ui.TEXT); setTypeface(typeface, Typeface.BOLD)
                gravity = Gravity.CENTER
                isClickable = true
                contentDescription = "Choose month"
                minHeight = dp(Ui.touch(48))   // was 30dp tall (A4)
                background = rippleBg(Ui.BAR, 0, activity, Radius.SM)
                setPadding(dp(8), dp(4), dp(8), dp(4))
                setOnClickListener {
                    activity.datePicker(selected) {
                        selected = it
                        showMonth(YearMonth.from(it))
                    }.show()
                }
            }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { leftMargin = dp(8); rightMargin = dp(8) })
            head.addView(arrowBtn("›", "Next month") { showMonth(month.plusMonths(1)) })
            holder.addView(head, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))

            // ---- grid
            val gridHolder = FrameLayout(activity)
            val grid = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
            val eventsOn = eventsIn(activity, month)
            val first = month.atDay(1)
            val lead = (first.dayOfWeek.value + 6) % 7 // Monday-first
            val days = month.lengthOfMonth()

            // weekday header row
            val wk = LinearLayout(activity).apply { orientation = LinearLayout.HORIZONTAL }
            val wd = listOf("Mon", "Tue", "Wed", "Thu", "Fri", "Sat", "Sun")
            for (i in 0 until 7) {
                wk.addView(TextView(activity).apply {
                    text = wd[i]; textSize = Type.CAPTION * Ui.fontScale; setTextColor(Ui.DIM); gravity = Gravity.CENTER
                }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            }
            grid.addView(wk, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))

            var cell = LinearLayout(activity).apply { orientation = LinearLayout.HORIZONTAL }
            repeat(lead) { cell.addView(View(activity), LinearLayout.LayoutParams(0, dp(Ui.touch(48)), 1f)) }
            var filled = lead
            for (dayNum in 1..days) {
                if (filled == 7) {
                    grid.addView(cell, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
                    cell = LinearLayout(activity).apply { orientation = LinearLayout.HORIZONTAL }
                    filled = 0
                }
                val date = month.atDay(dayNum)
                val isSel = date == selected
                val isToday = date == LocalDate.now(zone())
                val hasEvents = eventsOn[date]?.isNotEmpty() == true
                // class days only count when the day is inside teaching weeks (holiday mode)
                val hasClasses = AcademicCalendar.inTeaching(activity, date) && classesOn(date).isNotEmpty()
                val hasAnything = hasEvents || hasClasses

                val cellBox = LinearLayout(activity).apply {
                    orientation = LinearLayout.VERTICAL
                    gravity = Gravity.CENTER_HORIZONTAL or Gravity.TOP
                    setPadding(dp(2), dp(4), dp(2), dp(4))
                    // ONLY tint cells that hold something; empty/break days stay plain
                    background = android.graphics.drawable.GradientDrawable().apply {
                        cornerRadius = dp(Radius.SM).toFloat()
                        when {
                            isSel -> setColor(Ui.SIGNAL)
                            hasAnything -> setColor(Ui.tint(Ui.CYAN, 0x14))
                            else -> setColor(0x00000000)
                        }
                        setStroke(dp(2), if (isToday) Ui.CYAN else 0x00000000)
                    }
                    isClickable = true
                    contentDescription = date.format(DateTimeFormatter.ofPattern("EEEE d MMMM yyyy")) +
                        (if (hasClasses) ", has classes" else "") +
                        (if (hasEvents) ", has events" else "") + (if (isToday) ", today" else "") + (if (isSel) ", selected" else "")
                    // the day's timeline shows under the grid; no popup repeating it
                    setOnClickListener { selected = date; redraw() }
                    accessibilityDelegate = object : View.AccessibilityDelegate() {
                        override fun onInitializeAccessibilityNodeInfo(host: View, info: AccessibilityNodeInfo) {
                            super.onInitializeAccessibilityNodeInfo(host, info)
                            info.className = android.widget.Button::class.java.name
                        }
                    }
                }
                cellBox.addView(TextView(activity).apply {
                    text = dayNum.toString()
                    textSize = Type.LABEL * Ui.fontScale
                    setTextColor(if (isSel) onFill(Ui.SIGNAL) else if (date.isBefore(LocalDate.now(zone()))) Ui.DIM else Ui.TEXT)
                    setTypeface(typeface, if (isToday || isSel) Typeface.BOLD else Typeface.NORMAL)
                    gravity = Gravity.CENTER
                }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
                // marker row: a round dot = classes that day, a diamond = events; plain days have none
                val dots = LinearLayout(activity).apply { gravity = Gravity.CENTER }
                if (hasClasses) dots.addView(dot(activity, if (isSel) onFill(Ui.SIGNAL) else Ui.CYAN), LinearLayout.LayoutParams(dp(6), dp(6)))
                if (hasEvents) dots.addView(dot(activity, if (isSel) onFill(Ui.SIGNAL) else Ui.PURPLE, diamond = true),
                    LinearLayout.LayoutParams(dp(5), dp(5)).apply { leftMargin = dp(4) })
                if (dots.childCount > 0) cellBox.addView(dots, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(6)))
                else cellBox.addView(View(activity), LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(6)))
                cell.addView(cellBox, LinearLayout.LayoutParams(0, dp(Ui.touch(48)), 1f))
                filled++
            }
            while (filled in 1..6) { cell.addView(View(activity), LinearLayout.LayoutParams(0, dp(Ui.touch(48)), 1f)); filled++ }
            grid.addView(cell, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
            gridHolder.addView(grid, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
            holder.addView(gridHolder, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))

            // ---- selected day: ‹ date › (swiping the timeline does the same)
            val dayHead = LinearLayout(activity).apply { gravity = Gravity.CENTER_VERTICAL; setPadding(0, dp(18), 0, 0) }
            dayHead.addView(arrowBtn("‹", "Previous day") { dayPager.slide(-1) })
            dayHead.addView(TextView(activity).apply {
                // "Thu 7 Jan" already names the month; the year only when it is not this year
                text = EventsUi.fmtDate(selected) + (if (selected.year != LocalDate.now(zone()).year) " ${selected.year}" else "")
                textSize = Type.BODY_L * Ui.fontScale; setTextColor(Ui.TEXT); setTypeface(typeface, Typeface.BOLD)
                gravity = Gravity.CENTER
            }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            dayHead.addView(arrowBtn("›", "Next day") { dayPager.slide(1) })
            holder.addView(dayHead, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))

            dayDetails.removeAllViews()
            dayDetails.translationX = 0f; dayDetails.alpha = 1f   // back in place after a swipe slid it out
            renderDay(activity, dayDetails, selected, eventsOn[selected] ?: emptyList(), onChanged, onClass) { redraw() }
            holder.addView(dayPager, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        }
        redraw()
    }

    private fun dot(activity: Activity, color: Int, diamond: Boolean = false): View =
        View(activity).apply {
            if (diamond) rotation = 45f
            background = android.graphics.drawable.GradientDrawable().apply {
                if (!diamond) shape = android.graphics.drawable.GradientDrawable.OVAL
                setColor(color)
            }
        }

    /** One day's contents as labeled rows: academic marker, classes (teaching weeks), events. */
    private fun renderDay(
        activity: Activity,
        box: LinearLayout,
        date: LocalDate,
        events: List<Events.Event>,
        onChanged: () -> Unit,
        onClass: ((Slot, LocalDate) -> Unit)?,
        redraw: () -> Unit,
    ) {
        val dp = { n: Int -> (n * activity.resources.displayMetrics.density).toInt() }

        AcademicCalendar.describe(activity, date)?.let {
            box.label(it, Type.LABEL, Ui.YELLOW, 6).bold()
        }

        // classes (only inside teaching weeks: holiday mode) and your events on one timeline
        val inTeaching = AcademicCalendar.inTeaching(activity, date)
        val slots = if (inTeaching) Timetable.on(Timetable.all(activity, AcademicCalendar.labelFor(activity, date)), date) else emptyList()
        if (slots.isNotEmpty() || events.isNotEmpty()) {
            box.addView(DayTimeline.build(
                activity, date, slots, events,
                onEvent = { e -> EventsUi.open(activity, e, { onChanged(); redraw() }) },
                onClass = onClass?.let { open -> { s: Slot -> open(s, date) } },
            ), LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(10) })
        } else if (inTeaching) {
            box.label("Nothing on this day.", Type.LABEL, Ui.DIM, 6)
        }

        if (!inTeaching && events.isEmpty()) {
            box.label("No classes (holiday mode) and no events on this day.", Type.LABEL, Ui.DIM, 6)
        }
        box.btn("Add an event on ${EventsUi.fmtDate(date)}") {
            EventsUi.editor(activity, null, onChanged, prefillDate = date)
        }
    }
}
