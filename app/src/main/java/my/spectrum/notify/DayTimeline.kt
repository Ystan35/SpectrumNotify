package my.spectrum.notify

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.text.TextUtils
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import java.time.LocalDate
import java.time.LocalTime
import java.util.Locale

/**
 * One day on Home's rail (stopRow, nowLine, courseTag): all-day events first, then classes and events in time order
 * with the free gaps, and today's now line. The running or next class gets a card, as on Home. Used by the Week tab's
 * Day view (which fills each class itself) and by the month view (tap a class for its links).
 */
object DayTimeline {

    private const val MATCH = ViewGroup.LayoutParams.MATCH_PARENT
    private const val WRAP = ViewGroup.LayoutParams.WRAP_CONTENT

    private class Item(val start: Int, val end: Int, val slot: Slot?, val event: Events.Event?)

    /**
     * Spectrum's full names start with the code and are often in capitals ("WIX1003 COMPUTER SYSTEMS AND
     * ORGANIZATION"): drop the code and write the rest in title case ("Computer Systems and Organization").
     */
    fun courseName(code: String, raw: String): String =
        titleCase(raw.trim().removePrefix(code).removePrefix(code.uppercase(Locale.ROOT)).trim().trimStart('-', '·', ':').trim())

    /** The course's name as Courses shows it, for Spectrum's classes and your own; [eventName] when no name is known. */
    fun courseTitle(ctx: Context, code: String, full: String, eventName: String): String = titleCase(Timetable.classTitle(
        code, full.ifEmpty { Courses.all(ctx).firstOrNull { it.code.equals(code, true) }?.name.orEmpty() },
        eventName, Catalog.find(ctx, code)?.name.orEmpty()))

    /**
     * "Occ 2": the same Occ as Settings → Your classes and Courses (your confirmed "CODE:occN"), else the one
     * predicted from your attendance, as the Occ confirmation on Home prefills. Never read from Spectrum's
     * class title: "Attendance Tutorial Occ 5,Occ6" names every group sharing that session, not yours.
     */
    private fun occOf(ctx: Context, s: Slot, predicted: Map<String, String>): String {
        val code = s.course.uppercase(Locale.ROOT)
        Regex(Regex.escape(code) + """:occ([0-9]+[a-z]?)""", RegexOption.IGNORE_CASE).find(Prefs(ctx).myGroups)
            ?.let { return "Occ " + it.groupValues[1] }
        return predicted[code]?.let { "Occ $it" } ?: ""
    }

    /** "Room BK2", "Online" or "" on [date] — your own changes first, then the room from the UM list. */
    fun placeOf(ctx: Context, s: Slot, date: LocalDate = Timetable.shownDate(s)): String {
        // the one trusted rule; Spectrum's own note for a class not from the UM list, never "a link was found"
        return Timetable.venueOf(ctx, s, date).ifEmpty { if (!s.grp.startsWith("cat-")) s.note else "" }
    }

    fun minutesNow(): Int = LocalTime.now(zone()).let { it.hour * 60 + it.minute }

    /** The index of today's running or next class in [slots] (sorted by start), or -1. */
    fun nextClass(slots: List<Slot>, nowMin: Int): Int = if (nowMin < 0) -1 else slots.indexOfFirst { it.end > nowMin }

    fun build(
        activity: Activity,
        date: LocalDate,
        slots: List<Slot>,
        events: List<Events.Event>,
        onEvent: (Events.Event) -> Unit,
        onClass: ((Slot) -> Unit)?,
        classBody: ((Slot, Mark) -> View)? = null,
    ): View = with(activity) {
        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val nowMin = if (date == LocalDate.now(zone())) minutesNow() else -1
        // once for the whole day, and only if a card asks: it reads state.json
        val predicted = lazy { Groups.predictedOcc(activity) }

        fun eventStop(ev: Events.Event, time: String): View {
            val words = listOfNotNull(
                if (ev.allDay) "All day" + (if (ev.days > 1) ", day ${ev.dayNumber(date)} of ${ev.days}" else "") else "to ${Timetable.fmtMin(ev.endTime)}",
                if (ev.phone != null) "From your calendar" else "Your event",
                ev.reminders.firstOrNull { it > 0 }?.let { "reminder ${Events.remindLabel(it)} before" },
            ).joinToString(" · ")
            val body = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(0, dp(8), 0, dp(10))
                addView(tv(ev.title, Type.BODY, Ui.TEXT, true))
                addView(tv(words, Type.CAPTION, Ui.DIM))
                if (ev.note.isNotEmpty()) addView(tv(ev.note, Type.CAPTION, Ui.DIM).apply { maxLines = 2; ellipsize = TextUtils.TruncateAt.END })
            }
            return stopRow(time, Mark.EVENT, body, ev.tint()).apply {
                minimumHeight = dp(Ui.touch(48))
                isClickable = true; isFocusable = true
                pressRipple(Radius.SM)
                contentDescription = "${ev.title}. ${if (ev.allDay) "" else Timetable.fmtMin(ev.startTime) + " "}$words. " +
                    if (ev.phone != null) "Opens in Calendar." else "Tap to edit."
                setOnClickListener { onEvent(ev) }
            }
        }

        for (ev in events.filter { it.allDay }) col.addView(eventStop(ev, "All day"), LinearLayout.LayoutParams(MATCH, WRAP))
        val items = (slots.map { Item(it.start, it.end, it, null) } + events.filter { !it.allDay }.map { Item(it.startTime, it.endTime, null, it) })
            .sortedWith(compareBy<Item>({ it.start }, { it.end }))
        // a cancelled class is never the next one, and does not hide the now line
        val held = slots.filter { Timetable.venueOf(this, it, date) != Timetable.NO_CLASS }
        val next = held.getOrNull(nextClass(held, nowMin))

        for (row in DayLine.dayRows(items.map { it.start to it.end }, nowMin, held.map { it.start to it.end })) {
            when (row) {
                DayLine.Row.Now -> col.addView(nowLine(Timetable.fmtMin(nowMin)), LinearLayout.LayoutParams(MATCH, WRAP))
                is DayLine.Row.Free -> col.addView(stopRow(Timetable.fmtMin(row.from), Mark.LATER,
                    tv("Free for ${DayLine.length(row.to - row.from)}", Type.LABEL, Ui.DIM).apply { setPadding(0, dp(9), 0, dp(14)) }).apply {
                        contentDescription = "Free from ${Timetable.fmtMin(row.from)} to ${Timetable.fmtMin(row.to)}"
                        isFocusable = true
                    }, LinearLayout.LayoutParams(MATCH, WRAP))
                is DayLine.Row.Stop -> {
                    val item = items[row.index]
                    val s = item.slot
                    if (s == null) {
                        col.addView(eventStop(item.event!!, Timetable.fmtMin(item.start)), LinearLayout.LayoutParams(MATCH, WRAP))
                        continue
                    }
                    val mark = if (nowMin >= 0 && s.end <= nowMin) Mark.DONE else if (s === next) Mark.NEXT else Mark.LATER
                    val body = classBody?.invoke(s, mark) ?: classLinks(activity, date, s, mark, predicted.value, onClass)
                    val holder = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(0, dp(4), 0, dp(10)) }
                    if (mark == Mark.NEXT) {
                        body.setPadding(dp(14), dp(12), dp(14), dp(12))
                        body.background = rippleBg(Ui.BAR, Ui.BORDER, this, Radius.MD)
                        body.elevation = dp(1).toFloat()
                    } else {
                        body.setPadding(0, dp(4), 0, 0)
                        body.pressRipple(Radius.SM)
                    }
                    holder.addView(body, LinearLayout.LayoutParams(MATCH, WRAP))
                    val line = stopRow(Timetable.fmtMin(s.start), mark, holder)
                    // the class's own description says the time, so TalkBack does not read it apart from it
                    line.getChildAt(0).importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                    col.addView(line, LinearLayout.LayoutParams(MATCH, WRAP))
                }
            }
        }
        col
    }

    /** The month view's class: what and where; a tap shows Join class / Attendance / Course page / Details. */
    private fun classLinks(activity: Activity, date: LocalDate, s: Slot, mark: Mark, predicted: Map<String, String>, onClass: ((Slot) -> Unit)?): LinearLayout = with(activity) {
        val card = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val courses = Courses.all(this)
        val course = courses.firstOrNull { c -> c.code.equals(s.course, true) }
        val name = courseName(s.course, course?.name?.takeIf { n -> n.isNotEmpty() } ?: Catalog.find(this, s.course)?.name ?: s.title)
        val cid = course?.id ?: 0L
        val (meeting, att, coursePage) = Links.linksForCourse(
            this, s.course, cid, Links.groupTokens(s.title),
            preferLec = when (s.kind) { SlotKind.LECTURE -> true; SlotKind.TUTORIAL -> false; else -> Checker.preferLecOf(s.title) },
            day = s.day, startMin = s.start, endMin = s.end,
            online = Timetable.classMode(this, s.key, date) == "online",
        )
        val colour = Timetable.colours(this, setOf(s.course))[s.course] ?: Ui.CYAN
        card.addView(courseTag(Shorts.display(this, s.course), colour), LinearLayout.LayoutParams(WRAP, WRAP))
        // as the Day view says it: there is no now line while a class is on
        val state = if (mark != Mark.NEXT) "" else if (minutesNow() >= s.start) "Happening now" else "Next"
        if (state.isNotEmpty()) card.addView(tv(state, Type.LABEL, Ui.YELLOW, true).apply { setPadding(0, dp(6), 0, 0) })
        if (name.isNotEmpty() && !name.equals(s.course, true)) card.addView(tv(name, Type.BODY, if (mark == Mark.DONE) Ui.DIM else Ui.TEXT).apply {
            maxLines = 2; ellipsize = TextUtils.TruncateAt.END; setPadding(0, dp(3), 0, 0)
        })
        val second = listOf(
            if (s.kind != SlotKind.CLASS) s.kind.label else "",
            "to ${Timetable.fmtMin(s.end)}",
            placeOf(this, s, date),
            occOf(this, s, predicted),
            if (s.date != null) "this date only" else "",
        ).filter { t -> t.isNotEmpty() }.joinToString(" · ")
        card.addView(tv(second, Type.CAPTION, Ui.DIM).apply { setPadding(0, dp(2), 0, 0) })

        val actions = FlowRow(this, dp(8)).apply { visibility = View.GONE }
        fun open(url: String) = try {
            startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
        } catch (_: Exception) { Toast.makeText(this, "Cannot open link", Toast.LENGTH_SHORT).show() }
        if (meeting.isNotEmpty() && !Timetable.away(Timetable.venueOf(this, s, date))) actions.addView(button("Join class", Emphasis.PRIMARY) {
            open(meeting)
            AttendanceMark.joined(activity, s.course, date, s.start, s.end)
        })
        // taken in class by the lecturer: no Attendance button
        if (att.isNotEmpty() && !Timetable.attByLecturer(this, s.course))
            actions.addView(button("Attendance", if (meeting.isEmpty()) Emphasis.PRIMARY else Emphasis.SECONDARY) {
                val screen = AttendanceScreen.intent(activity, s, date, cid, att)
                if (screen != null) startActivity(screen) else open(att)
            })
        if (coursePage.isNotEmpty()) actions.addView(button("Course page", Emphasis.SECONDARY) { open(coursePage) })
        if (onClass != null) actions.addView(button("Details", Emphasis.SECONDARY) { onClass(s) })
        if (actions.childCount == 0) actions.addView(tv("No links found for this class yet.", Type.CAPTION, Ui.DIM))
        card.addView(actions, LinearLayout.LayoutParams(MATCH, WRAP).apply { topMargin = dp(8) })
        card.minimumHeight = dp(Ui.touch(48))
        card.isClickable = true
        card.contentDescription = "${s.course} $name, ${Timetable.fmtMin(s.start)} to ${Timetable.fmtMin(s.end)}. ${if (state.isEmpty()) "" else "$state. "}$second. Tap for links."
        card.setOnClickListener { actions.visibility = if (actions.visibility == View.VISIBLE) View.GONE else View.VISIBLE }
        card
    }
}
