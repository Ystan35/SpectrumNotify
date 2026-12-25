package my.spectrum.notify

import android.app.Activity
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Typeface
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/** The order of Home's day line. No Android here, so it can be tested. Times are epoch seconds. */
object DayLine {
    enum class Kind { CLASS, EVENT }

    /** An all-day item runs from midnight to midnight. [off] = a cancelled class: on the line, never the next one. */
    class Item<T>(val kind: Kind, val start: Long, val end: Long, val ref: T, val allDay: Boolean = false, val off: Boolean = false)

    class Plan<T>(
        val allDay: List<Item<T>>,
        /** Today's classes that have ended. */
        val done: List<Item<T>>,
        /** Today, still to come or running, before [next]. */
        val before: List<Item<T>>,
        /** The class that gets the big card: today's running or next one, else the first on a later day. */
        val next: Item<T>?,
        /** Today, after [next]. */
        val after: List<Item<T>>,
        /** The first later day with classes. */
        val nextDay: LocalDate?,
        /** That day's classes, without [next]. */
        val later: List<Item<T>>,
    )

    /** Changes only when the line itself would: an item added, gone, moved, starting or ending. Not with the clock. */
    fun <T> signature(plan: Plan<T>, now: Long, key: (T) -> String): String =
        listOf(plan.allDay, plan.done, plan.before, listOfNotNull(plan.next), plan.after, plan.later).joinToString("/") { list ->
            list.joinToString("|") { i -> "${key(i.ref)}@${i.start}-${i.end}:${if (now >= i.end) 2 else if (now >= i.start) 1 else 0}" }
        } + "/${plan.nextDay}"

    /** The Inbox's plain day headings. */
    fun dayHeading(day: LocalDate, today: LocalDate): String = when (day) {
        today -> "Today"
        today.minusDays(1) -> "Yesterday"
        else -> day.format(DateTimeFormatter.ofPattern(if (day.year == today.year) "EEEE d MMM" else "d MMM yyyy", Locale.ENGLISH))
    }

    private val codeRe = java.util.concurrent.ConcurrentHashMap<String, Regex>()

    /** The first of your course [codes] that [text] names, or "". */
    fun courseIn(text: String, codes: List<String>): String = codes
        .mapNotNull { c -> codeRe.getOrPut(c) { Regex("(?i)(?<![A-Z0-9])" + Regex.escape(c) + "(?![A-Z0-9])") }.find(text)?.let { it.range.first to c } }
        .minByOrNull { it.first }?.second.orEmpty()

    /** "Mon 10:00 · Wed 14:00": the first three weekly times of [slots] (day 1 = Monday to minute of the day). */
    fun weeklyTimes(slots: List<Pair<Int, Int>>): String =
        slots.distinct().sortedWith(compareBy({ it.first }, { it.second })).take(3).joinToString(" · ") { (day, min) ->
            java.time.DayOfWeek.of(day).getDisplayName(java.time.format.TextStyle.SHORT, Locale.ENGLISH) +
                String.format(Locale.ENGLISH, " %02d:%02d", min / 60, min % 60)
        }

    /** A row of one day's rail on the Week tab. Times are minutes of the day. */
    sealed class Row {
        data class Stop(val index: Int) : Row()
        data class Free(val from: Int, val to: Int) : Row()
        object Now : Row()
    }

    /**
     * [spans] (start to end, sorted by start) with the free gaps of 30 minutes or more between them and, when the day is
     * today ([nowMin] >= 0), the now line: as on Home, before the first stop that has not ended. No line while one of
     * [classes] is on (your events do not count): that class's card says "Happening now".
     */
    fun dayRows(spans: List<Pair<Int, Int>>, nowMin: Int, classes: List<Pair<Int, Int>> = emptyList()): List<Row> {
        val out = ArrayList<Row>()
        var busyUntil = -1
        var nowDue = nowMin >= 0 && classes.none { (start, end) -> nowMin >= start && nowMin < end }
        spans.forEachIndexed { i, (start, end) ->
            if (busyUntil >= 0 && start - busyUntil >= 30) out.add(Row.Free(busyUntil, start))
            if (nowDue && end > nowMin) { out.add(Row.Now); nowDue = false }
            out.add(Row.Stop(i))
            busyUntil = maxOf(busyUntil, end)
        }
        if (nowDue && spans.isNotEmpty()) out.add(Row.Now)
        return out
    }

    /**
     * A week grid block's "CODE TUT": the code is always whole. In a narrow block the type goes first, then the code's
     * text shrinks (1 = as drawn). Widths in px; the grid's columns are wide enough that the floor size still fits.
     */
    fun tagFit(room: Float, code: Float, type: Float): Pair<Boolean, Float> = when {
        code + type <= room -> true to 1f
        code <= room -> false to 1f
        else -> false to room / code
    }

    /** "45 min", "3 hours", "1 h 30 min". */
    fun length(min: Int): String = when {
        min < 60 -> "$min min"
        min % 60 != 0 -> "${min / 60} h ${min % 60} min"
        min == 60 -> "1 hour"
        else -> "${min / 60} hours"
    }

    /** Ended stops under the fold line: how many stay folded, and the ones shown (the last two). */
    fun <T> foldDone(done: List<T>, showAll: Boolean): Pair<Int, List<T>> =
        if (showAll || done.size <= 2) 0 to done else done.size - 2 to done.takeLast(2)

    /**
     * Today is the day of [now] in [zone]. Ended classes stay (above the now line); ended events drop off. An item that runs past midnight belongs to today; one that starts after midnight does not.
     */
    fun <T> arrange(items: List<Item<T>>, now: Long, zone: ZoneId): Plan<T> {
        fun dateOf(t: Long) = Instant.ofEpochSecond(t).atZone(zone).toLocalDate()
        val today = dateOf(now)
        val dayStart = today.atStartOfDay(zone).toEpochSecond()
        val dayEnd = today.plusDays(1).atStartOfDay(zone).toEpochSecond()
        val sorted = items.sortedWith(compareBy<Item<T>>({ it.start }, { it.kind.ordinal }, { it.end }))
        val allDay = sorted.filter { it.allDay && it.start < dayEnd && it.end > dayStart }
        val timed = sorted.filter { !it.allDay && it.start < dayEnd && (it.start >= dayStart || it.end > dayStart) }
        val (ended, ahead) = timed.partition { it.end <= now }
        val later = sorted.filter { !it.allDay && it.kind == Kind.CLASS && it.start >= dayEnd }
        val nextDay = later.firstOrNull()?.let { dateOf(it.start) }
        val thatDay = later.filter { dateOf(it.start) == nextDay }
        val at = ahead.indexOfFirst { it.kind == Kind.CLASS && !it.off }
        val coming = if (at < 0) thatDay.firstOrNull { !it.off } else null
        return Plan(
            allDay, ended.filter { it.kind == Kind.CLASS },
            if (at < 0) ahead else ahead.take(at),
            if (at < 0) coming else ahead[at],
            if (at < 0) emptyList() else ahead.drop(at + 1),
            nextDay,
            if (at < 0) thatDay.filter { it !== coming } else thatDay,
        )
    }
}

/** The shape of a stop's mark on the rail; the shapes differ, so the rail reads without colour. */
enum class Mark { DONE, LATER, NEXT, EVENT }

/** The rail: a 2dp line through the row and one mark level with the first line of text. */
private class RailView(ctx: Context, private val mark: Mark, private val colour: Int) : View(ctx) {
    private val d = resources.displayMetrics.density
    private val p = Paint(Paint.ANTI_ALIAS_FLAG)

    init { importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO }

    private fun fill(c: Int) = p.apply { style = Paint.Style.FILL; color = c }
    private fun ring(c: Int) = p.apply { style = Paint.Style.STROKE; strokeWidth = 2 * d; color = c }

    override fun onDraw(c: Canvas) {
        val x = width / 2f
        val y = 18 * d
        c.drawRect(x - 1.5f * d, 0f, x + 1.5f * d, height.toFloat(), fill(Ui.pal.rail))
        fun dot(r: Float) {
            c.drawCircle(x, y, r * d, fill(Ui.BG))
        }
        when (mark) {
            Mark.DONE -> { dot(6f); c.drawCircle(x, y, 6 * d, fill(Ui.DIM)) }
            Mark.LATER -> { dot(6f); c.drawCircle(x, y, 5 * d, ring(Ui.BORDER_STRONG)) }
            Mark.NEXT -> { dot(11f); c.drawCircle(x, y, 8 * d, fill(Ui.ACCENT)); c.drawCircle(x, y, 7 * d, ring(Ui.YELLOW)) }
            Mark.EVENT -> {
                val r = 8 * d
                val path = Path().apply { moveTo(x, y - r); lineTo(x + r, y); lineTo(x, y + r); lineTo(x - r, y); close() }
                c.drawPath(path, fill(Ui.BG))
                c.drawPath(path, ring(colour))
            }
        }
    }
}

/** Width of the time column: "00:00" in its own text, so it grows with the text size and every rail lines up. */
private fun Context.timeWidth(): Int = (tv("00:00", Type.LABEL, 0, true).paint.measureText("00:00") + dp(4)).toInt()

/** One stop of the day line: the time, the rail with its mark, and [body]. */
fun Context.stopRow(time: String, mark: Mark, body: View, colour: Int = Ui.PURPLE): LinearLayout =
    LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        isBaselineAligned = false
        addView(tv(time, Type.LABEL, Ui.TEXT, true).apply { setPadding(0, dp(9), 0, 0) },
            LinearLayout.LayoutParams(timeWidth(), ViewGroup.LayoutParams.WRAP_CONTENT))
        addView(RailView(this@stopRow, mark, colour), LinearLayout.LayoutParams(dp(24), ViewGroup.LayoutParams.MATCH_PARENT))
        addView(body, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { leftMargin = dp(4) })
    }

/** The "13:12 now" line between what has ended and what is ahead. */
fun Context.nowLine(time: String): LinearLayout = LinearLayout(this).apply {
    orientation = LinearLayout.HORIZONTAL
    gravity = Gravity.CENTER_VERTICAL
    setPadding(0, dp(4), 0, dp(4))
    addView(tv("$time now", Type.LABEL, Ui.pal.nowLine, true))
    addView(View(this@nowLine).apply { setBackgroundColor(Ui.pal.nowLine); tag = "nowLine" },
        LinearLayout.LayoutParams(0, dp(3), 1f).apply { leftMargin = dp(8) })
}

/** The thin bar for how far into a wait or a class you are; call the second value with 0..1 to move it. */
fun Context.progressTrack(): Pair<View, (Float) -> Unit> {
    // a faint tint of the fill: in high contrast the outline and divider are as strong as the fill itself
    val track = LinearLayout(this).apply { background = blend(Ui.pal.primary, Ui.pal.surface, 0x40).let { roundBg(it, it, this@progressTrack, Radius.PILL) } }
    val filled = View(this).apply { setBackgroundColor(Ui.CYAN) }
    val rest = View(this)
    track.addView(filled, LinearLayout.LayoutParams(0, dp(4)))
    track.addView(rest, LinearLayout.LayoutParams(0, dp(4)))
    return track to { f: Float ->
        (filled.layoutParams as LinearLayout.LayoutParams).weight = f.coerceAtLeast(0.02f)
        (rest.layoutParams as LinearLayout.LayoutParams).weight = (1f - f).coerceAtLeast(0f)
        track.requestLayout()
    }
}

/** The app's text size and the phone's font size together: what decides whether things still fit side by side. */
fun Context.textScale(): Float = Ui.fontScale * resources.configuration.fontScale

/** A course code on a tag in the course's colour. */
fun Context.courseTag(text: CharSequence, colour: Int): TextView = tv(text, Type.LABEL, Ui.pal.onCourse, true).apply {
    setTypeface(typeface, Typeface.BOLD)
    setPadding(dp(6), dp(1), dp(6), dp(2))
    background = roundBg(colour, colour, this@courseTag, Radius.SM)
}

fun Context.online(): Boolean = try { getSystemService(android.net.ConnectivityManager::class.java)?.activeNetwork != null } catch (_: Exception) { true }

/** A tinted block for a state the whole screen is in (logged out, offline). */
fun Context.banner(fill: Int): LinearLayout = LinearLayout(this).apply {
    orientation = LinearLayout.VERTICAL
    setPadding(dp(14), dp(12), dp(14), dp(12))
    background = roundBg(fill, if (Ui.pal.highContrast) Ui.BORDER_STRONG else fill, this@banner, Radius.MD)
}

fun Activity.loggedOutBanner(): LinearLayout = banner(Ui.pal.errorContainer).apply {
    val ink = Ui.pal.onErrorContainer
    addView(tv("Never miss a class link", Type.TITLE, ink, true))
    addView(tv("Log in with your Spectrum account to get class links, deadlines and new materials here.", Type.BODY, ink).apply { setPadding(0, dp(4), 0, dp(10)) })
    addView(button("Log in", Emphasis.PRIMARY) { startActivity(android.content.Intent(this@loggedOutBanner, LoginWebActivity::class.java)) }.apply { tag = "guide:heroLogin" },
        lp(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))
}

/** The line saying how old the data is, tagged "offlineSince" for a screen that keeps it counting. */
fun offlineWords(lastRunTs: Long): String = if (lastRunTs == 0L) "Nothing has been synced yet." else "Showing what was synced ${ago(lastRunTs)}."

fun Context.offlineBanner(lastRunTs: Long, onRetry: () -> Unit): LinearLayout = banner(Ui.pal.dueContainer).apply {
    val ink = Ui.pal.onDueContainer
    addView(tv("Offline", Type.BODY_L, ink, true))
    addView(tv(offlineWords(lastRunTs), Type.BODY, ink).apply { tag = "offlineSince"; setPadding(0, dp(2), 0, dp(8)) })
    addView(button("Try again", Emphasis.SECONDARY, ink) {
        // a page that pulls down shows the check in its strip
        val pull = (context as? android.app.Activity)?.window?.decorView?.let { findPull(it) }
        if (pull != null) pull.check() else onRetry()
    }, lp(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))
}
