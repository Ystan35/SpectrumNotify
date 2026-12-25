package my.spectrum.notify

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.os.Build
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import android.text.style.RelativeSizeSpan
import android.text.style.StyleSpan
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.CheckBox
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale

private const val MATCH = android.view.ViewGroup.LayoutParams.MATCH_PARENT
private const val WRAP = android.view.ViewGroup.LayoutParams.WRAP_CONTENT

private const val TIP = "The app reads class notes on your phone. Check the lecturer's words before you rely on it."
private val DAY = DateTimeFormatter.ofPattern("EEE d MMM", Locale.ENGLISH)

/** What the card and its sheets ask of [Notes]; tests stand in for it. */
class NoteCalls(
    val open: (Context, Long) -> List<Notes.Note> = { c, now -> Notes.open(c, now) },
    val use: (Context, Notes.Note, Collection<Notes.Item>) -> () -> Unit = { c, n, t -> Notes.use(c, n, t) },
    val dismiss: (Context, Notes.Note) -> () -> Unit = { c, n -> Notes.dismiss(c, n) },
    val revision: (Context, Notes.Item, Long) -> List<Pair<LocalDate, Int>> = { c, i, now -> Notes.revision(c, i, now) },
    val addRevision: (Context, Notes.Item, List<Pair<LocalDate, Int>>) -> () -> Unit = { c, i, s -> Notes.addRevision(c, i, s) },
    val isRead: (Context) -> Boolean = { Notes.isRead(it) },
    val read: (Context) -> Unit = { Notes.read(it) },
    val background: (() -> Unit) -> Unit = { Thread(it).start() },
)

/**
 * Home's card for what lecturers' notes say (nothing while there is nothing to answer), the sheet to answer it, and the
 * offer to plan revision. Nothing changes without a tap. [onChanged] redraws the page.
 */
class NoteCard(private val a: Activity, private val onChanged: () -> Unit, private val calls: NoteCalls = NoteCalls()) {
    val box = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL }
    private var drawn: List<Notes.Note> = emptyList()
    private var sheet: AlertDialog? = null
    private var reading = false
    private var touched = false

    /** You touched the screen: a card whose notes are still being read then waits for the next redraw, so nothing jumps. */
    fun touched() { touched = true }

    /**
     * Draws the card; [ready] is false while logged out or still loading. An [intent] with [MainActivity.EXTRA_NOTE]
     * (a tapped notification) opens that course's sheet, once. Notes not read yet are read off the main thread
     * first; what is drawn stays meanwhile.
     */
    fun show(ready: Boolean, intent: Intent?, now: Long = System.currentTimeMillis() / 1000) {
        if (ready && !isRead()) {
            readThenShow(intent)
            return
        }
        val notes = if (!ready) emptyList() else try { calls.open(a, now) } catch (_: Exception) { emptyList() }
        draw(notes)
        if (!ready || intent == null || !intent.hasExtra(MainActivity.EXTRA_NOTE)) return
        val id = intent.getLongExtra(MainActivity.EXTRA_NOTE, 0L)
        intent.removeExtra(MainActivity.EXTRA_NOTE)
        val mine = notes.filter { id == 0L || it.courseId == id }   // 0: every course
        if (mine.isEmpty()) Toast.makeText(a, "Nothing left to answer in that note", Toast.LENGTH_SHORT).show()
        else review(mine)
    }

    private fun isRead() = try { calls.isRead(a) } catch (_: Exception) { true }

    private fun readThenShow(intent: Intent?) {
        if (reading) return
        reading = true
        touched = false
        val app = a.applicationContext
        calls.background {
            val done = try { calls.read(app); true } catch (_: Exception) { false }
            a.runOnUiThread {
                reading = false
                // a tapped notification asked for the sheet: that one is not held back
                if (done && !a.isDestroyed && (!touched || intent?.hasExtra(MainActivity.EXTRA_NOTE) == true)) show(true, intent)
            }
        }
    }

    // ------------------------------------------------------------ the card

    private fun draw(notes: List<Notes.Note>) {
        if (notes == drawn) return   // rebuilt only when the notes change, so TalkBack keeps its place
        drawn = notes
        box.removeAllViews()
        if (notes.isEmpty()) return
        val card = column().apply {
            tag = "noteCard"
            setPadding(a.dp(14), a.dp(12), a.dp(14), a.dp(12))
            background = roundBg(Ui.BAR, Ui.BORDER, a, Radius.MD)
        }
        val title = title(notes)
        card.addView(heading(title, Type.TITLE))
        val courses = notes.groupBy { it.course }
        for ((course, of) in courses) {
            val parts = listOfNotNull(
                summary(of.flatMap { it.items }).ifEmpty { null },
                "Not all of it could be read".takeIf { of.any { it.unread } },
            )
            val line = if (courses.size == 1) parts.joinToString("\n") else "${name(course)}: ${parts.joinToString(". ")}"
            card.addView(words(line, Type.BODY, Ui.TEXT, top = 4))
        }
        val buttons = FlowRow(a, a.dp(8))
        buttons.addView(a.button("Review", Emphasis.SECONDARY) { review(notes) }.apply { contentDescription = "Review. $title" })
        buttons.addView(a.button("See all notes", Emphasis.TERTIARY) { a.startActivity(LecturerNotesActivity.intent(a)) })
        card.addView(buttons, lp(MATCH, WRAP).apply { topMargin = a.dp(8) })
        box.addView(card, lp(MATCH, WRAP).apply { topMargin = a.dp(8); bottomMargin = a.dp(8) })
    }

    private fun title(notes: List<Notes.Note>): String {
        val courses = notes.map { it.course }.distinct()
        return if (courses.size > 1) "Notes from ${courses.size} courses"
        else "${name(courses[0])}: ${if (notes.size == 1) "note" else "notes"} from your lecturer"
    }

    /** "4 class changes, 2 tests"; a class the app already shows that way is not a change. */
    private fun summary(items: Collection<Notes.Item>): String {
        fun count(kind: NoteReader.Kind, one: String, many: String): String? {
            val n = items.count { it.finding.kind == kind && (kind != NoteReader.Kind.CLASS || changes(it)) }
            return if (n == 0) null else "$n ${if (n == 1) one else many}"
        }
        return listOfNotNull(
            count(NoteReader.Kind.CLASS, "class change", "class changes"),
            count(NoteReader.Kind.TEST, "test", "tests"),
            count(NoteReader.Kind.EXAM, "exam", "exams"),
            count(NoteReader.Kind.DUE, "deadline", "deadlines"),
        ).joinToString(", ")
    }

    // ------------------------------------------------------------ the sheet

    private fun review(notes: List<Notes.Note>) {
        sheet?.dismiss()
        val today = LocalDate.now(zone())
        val courses = notes.map { it.course }.distinct()
        val col = column()
        col.addView(heading(title(notes), Type.HEADLINE))
        val seen = a.getSharedPreferences("home", Context.MODE_PRIVATE)
        if (!seen.getBoolean("noteTipSeen", false)) {
            col.addView(words(TIP, Type.LABEL, Ui.DIM, top = 6))
            seen.edit().putBoolean("noteTipSeen", true).apply()
        }

        val items = notes.flatMap { it.items }.sortedWith(compareBy<Notes.Item> { it.finding.date }.thenBy { minute(it) ?: -1 })
        // today's class is left to you: you may be on your way to it. Two notes on one class: the newer one is ticked
        val ticked = notes.flatMap { it.items }   // newest note first
            .distinctBy { if (it.finding.kind == NoteReader.Kind.CLASS) listOf(it.courseId, it.finding.date, it.finding.lecture, it.start) else it.id }
            .filter { it.finding.kind != NoteReader.Kind.CLASS || it.finding.date != today }.toMutableSet()
        var use: TextView? = null
        fun ready() = use?.let {
            it.isEnabled = ticked.isNotEmpty()
            it.alpha = if (it.isEnabled) 1f else 0.4f
        }
        // by course, the one with the nearest date first
        for (course in (items.map { it.course } + courses).distinct()) {
            if (courses.size > 1) col.addView(heading(name(course), Type.TITLE), lp(MATCH, WRAP).apply { topMargin = a.dp(14) })
            val of = items.filter { it.course == course }
            val heads = of.map { head(it, today, time = false) }
            for ((i, item) in of.withIndex()) {
                // two classes that would read the same get their times
                val head = if (heads.count { it == heads[i] } > 1) head(item, today, time = true) else heads[i]
                val (text, said) = rowWords(head, item)
                col.addView(tickRow(text, if (courses.size > 1) "${name(course)}, $said" else said, item in ticked) { on ->
                    if (on) ticked.add(item) else ticked.remove(item)
                    ready()
                }, lp(MATCH, WRAP).apply { topMargin = a.dp(4) })
            }
            val written = notes.filter { it.course == course }
            for (n in written) {
                // two notes with one title are told apart by how they begin
                val first = if (written.count { it.title == n.title } > 1) begins(n) else ""
                col.sheetRow(R.drawable.lk_document, "Show note", listOf(n.title, first).filter { it.isNotEmpty() }.joinToString(" · ")) { showNote(n) }
                if (!n.unread) continue
                col.addView(words("The app could not read all of this note", Type.BODY, Ui.TEXT, top = 2).apply {
                    setTypeface(typeface, Typeface.BOLD)
                })
                for (s in n.unclear) col.addView(words("Not sure about: “$s”", Type.LABEL, Ui.TEXT, top = 4))
            }
        }

        val buttons = FlowRow(a, a.dp(8))
        if (items.isNotEmpty()) {
            use = a.button("Use these", Emphasis.PRIMARY) { useTicked(notes, ticked) }
            buttons.addView(use)
            ready()
        }
        buttons.addView(a.button(if (items.isEmpty()) "Dismiss" else "Don't use", Emphasis.SECONDARY) { dismiss(notes) })
        sheet = stickySheet(col, buttons)
    }

    private fun begins(n: Notes.Note): String {
        val words = n.text.lines().map { it.trim() }.filter { it.isNotEmpty() && !it.equals(n.title, true) }.firstOrNull().orEmpty().split(' ')
        return words.take(6).joinToString(" ") + if (words.size > 6) "…" else ""
    }

    /** [Ui.showSheet]'s window, with [buttons] staying at the bottom while [rows] scroll above them. */
    private fun stickySheet(rows: LinearLayout, buttons: View): AlertDialog {
        rows.setPadding(a.dp(18), a.dp(16), a.dp(18), a.dp(8))
        rows.clipToPadding = false
        val box = object : LinearLayout(a) {
            override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
                val cap = (resources.displayMetrics.heightPixels * 0.85f).toInt()
                val room = View.MeasureSpec.getSize(heightMeasureSpec)   // 0 = no limit given
                super.onMeasure(widthMeasureSpec, View.MeasureSpec.makeMeasureSpec(if (room in 1 until cap) room else cap, View.MeasureSpec.AT_MOST))
            }
        }
        box.orientation = LinearLayout.VERTICAL
        box.background = roundBg(Ui.RAISED, Ui.RAISED_BORDER, a, Radius.SHEET)
        box.clipToOutline = true
        box.addView(ScrollView(a).apply { addView(rows) }, lp(MATCH, WRAP, 1f))   // the part that gives way
        buttons.setPadding(a.dp(18), a.dp(10), a.dp(18), a.dp(14))
        box.addView(buttons, lp(MATCH, WRAP))
        val dlg = a.appDialog().setView(box).create()
        dlg.show()
        dlg.window?.apply {
            setBackgroundDrawable(ColorDrawable(0))
            addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
            setDimAmount(0.55f)
            setGravity(Gravity.BOTTOM)
            attributes = attributes.apply {
                width = a.resources.displayMetrics.widthPixels - a.dp(24)
                height = WindowManager.LayoutParams.WRAP_CONTENT
                y = a.dp(12)   // clear of the gesture bar
            }
        }
        return dlg
    }

    /** A CLASS row is about your own class (its start); the rest have the note's time, or none. */
    private fun minute(i: Notes.Item): Int? =
        if (i.finding.kind != NoteReader.Kind.CLASS) i.finding.start
        else if (i.start > 0) localDt(i.start).let { it.hour * 60 + it.minute } else null

    private fun head(i: Notes.Item, today: LocalDate, time: Boolean): String {
        val f = i.finding
        val isClass = f.kind == NoteReader.Kind.CLASS
        val at = if (isClass && !time) null else minute(i)
        val on = (if (f.date == today) "Today, " else "") + DAY.format(f.date) + (at?.let { ", " + Timetable.fmtMin(it) } ?: "")
        val what = if (!isClass) f.title else when (f.lecture) { true -> "Lecture"; false -> "Tutorial or lab"; else -> "Class" }
        return on + (if (i.held.isEmpty()) "" else ", ${i.held}") + " · " + what
    }

    private fun modeWord(mode: String) = when (mode) {
        "online" -> "Online"; "recorded" -> "Recorded"; "inperson" -> "In person"; "none" -> "No class"; else -> mode
    }

    /** [Notes.Item.now] is "Online", "Recorded", "No class", "In person", a room, or "" for not known. */
    private fun changes(i: Notes.Item) =
        if (i.finding.mode == "inperson") i.now in setOf("", "Online", "Recorded", "No class") else i.now != modeWord(i.finding.mode)

    /** The reminders the event gets (Prefs.testReminds); an all-day event counts them from [Events.ALL_DAY_REMIND]. */
    private fun reminds(f: NoteReader.Finding): String {
        val set = Prefs(a).testReminds.sortedDescending()
        if (set.isEmpty()) return "No reminder"
        val words = set.map(Events::remindLabel)
        val list = if (words.size == 1) words[0] else words.dropLast(1).joinToString(", ") + " and " + words.last()
        val day = Timetable.fmtMin(Events.ALL_DAY_REMIND)
        return when {
            f.start != null -> "Remind me $list before"
            set == listOf(1440, 120) -> "All day: remind me the day before at $day and on the day at ${Timetable.fmtMin(Events.ALL_DAY_REMIND - 120)}"
            else -> "All day: remind me $list before $day"
        }
    }

    /** What a row shows, and what TalkBack reads for it: the date and what it is, what using it does, the lecturer's words. */
    private fun rowWords(head: String, i: Notes.Item): Pair<CharSequence, String> {
        val f = i.finding
        val isClass = f.kind == NoteReader.Kind.CLASS
        val does = if (isClass) Notes.change(i) else i.moved.ifEmpty { reminds(f) }
        val place = if (isClass || i.place.isEmpty()) "" else "Place: ${i.place}"
        // a span marks one range only, so each line gets its own
        fun small() = RelativeSizeSpan(Type.LABEL / Type.BODY_L)
        fun body() = RelativeSizeSpan(Type.BODY / Type.BODY_L)
        val text = SpannableStringBuilder()
        fun line(s: String, vararg looks: Any) {
            if (s.isEmpty()) return
            if (text.isNotEmpty()) text.append('\n')
            val from = text.length
            text.append(s)
            for (look in looks) text.setSpan(look, from, text.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
        line(head, StyleSpan(Typeface.BOLD))
        if (isClass || i.moved.isNotEmpty()) line(does, body(), StyleSpan(Typeface.BOLD))
        else line(does, small(), ForegroundColorSpan(Ui.DIM))
        line(place, body())
        line("“${f.words}”", small())   // the lecturer's own words, in quotes and full ink
        val spoken = if (isClass && i.now.isNotEmpty()) "${Notes.shown(i.now).replace(" (", ", ").removeSuffix(")")}, changes to ${Notes.says(f).lowercase(Locale.ROOT)}"
            else does.replace(": ", ", ").replace(" → ", ", changes to ")
        val said = listOf(head.replace(" · ", ", "), spoken, place, "Your lecturer wrote: ${f.words}")
            .filter { it.isNotEmpty() }.joinToString(". ")
        return text to said
    }

    /** A whole row that is one tick box: the round box of the To do card, then [text]. */
    private fun tickRow(text: CharSequence, said: String, on: Boolean, changed: (Boolean) -> Unit) = a.appCheckBox().apply {
        buttonDrawable = null
        background = null
        setCompoundDrawablesRelative(a.tickBox().apply { setBounds(0, 0, a.dp(22), a.dp(22)) }, null, null, null)
        compoundDrawablePadding = a.dp(14)
        this.text = text
        textSize = Type.BODY_L * Ui.fontScale
        setTextColor(Ui.TEXT)
        gravity = Gravity.CENTER_VERTICAL
        minHeight = a.dp(Ui.touch(48))
        minimumHeight = a.dp(Ui.touch(48))
        setPadding(0, a.dp(8), 0, a.dp(8))
        isChecked = on
        contentDescription = said
        pressRipple(Radius.SM)
        setOnCheckedChangeListener { _, now -> changed(now) }
    }

    /** The note as the lecturer wrote it, over the review sheet, so its ticks are kept. */
    private fun showNote(n: Notes.Note) {
        val col = column()
        col.addView(heading(n.title.ifEmpty { "Lecturer's note" }, Type.TITLE))
        col.addView(words(name(n.course), Type.LABEL, Ui.DIM, top = 2))
        col.addView(words(n.text, Type.BODY, Ui.TEXT, top = 10).apply { setTextIsSelectable(true) })
        if (n.url.isNotEmpty()) {
            col.sheetDivider()
            col.sheetRow(R.drawable.ic_open_new, "Open on Spectrum") { a.openUrl(n.url) }
        }
        a.showSheet(col)
    }

    // ------------------------------------------------------------ answering

    private fun useTicked(notes: List<Notes.Note>, ticked: Set<Notes.Item>) {
        sheet?.dismiss()
        // oldest first, so that where two notes disagree the newer one is what stays
        val undos = notes.asReversed().map { n -> calls.use(a, n, n.items.filter { it in ticked }) }.toMutableList()
        onChanged()
        val summary = summary(ticked)
        val said = if (summary.isEmpty()) "Note used" else "Used: $summary"
        val now = System.currentTimeMillis() / 1000
        val free = ticked.filter { it.finding.kind == NoteReader.Kind.TEST || it.finding.kind == NoteReader.Kind.EXAM }
            .sortedBy { it.finding.date }
            .map { it to calls.revision(a, it, now) }
            .filter { it.second.isNotEmpty() }
        if (free.isEmpty()) offerUndo(said, undos) else planRevision(free, undos, said)
    }

    private fun dismiss(notes: List<Notes.Note>) {
        sheet?.dismiss()
        val undos = notes.map { calls.dismiss(a, it) }
        onChanged()
        offerUndo("Nothing changed", undos)
    }

    private fun offerUndo(message: String, undos: List<() -> Unit>) =
        a.undoBar(message) { undos.asReversed().forEach { it() }; onChanged() }

    /**
     * Free hours before the tests just added, none ticked. The one Undo bar comes when this sheet closes, however it
     * closes (a bar shown under the sheet would time out unseen), and takes back the note and the hours together.
     */
    private fun planRevision(free: List<Pair<Notes.Item, List<Pair<LocalDate, Int>>>>, undos: MutableList<() -> Unit>, said: String) {
        val col = column()
        val only = free.singleOrNull()?.first
        col.addView(heading(if (only != null) "Plan revision for ${only.finding.title}?" else "Plan revision?", Type.HEADLINE))
        col.addView(words("Free hours before. Tick the ones you want.", Type.LABEL, Ui.DIM, top = 4))
        val ticked = free.map { HashSet<Pair<LocalDate, Int>>() }
        var add: TextView? = null
        fun ready() = add?.let {
            it.isEnabled = ticked.any { t -> t.isNotEmpty() }
            it.alpha = if (it.isEnabled) 1f else 0.4f
        }
        for ((i, pair) in free.withIndex()) {
            val (item, slots) = pair
            val test = "${name(item.course)} ${item.finding.title}, ${DAY.format(item.finding.date)}"
            if (only == null) col.addView(heading(test, Type.BODY_L), lp(MATCH, WRAP).apply { topMargin = a.dp(10) })
            for (slot in slots) {
                val (date, start) = slot
                val day = DAY.format(date)
                val from = Timetable.fmtMin(start)
                val to = Timetable.fmtMin(start + 60)
                col.addView(tickRow("$day · $from–$to", "$day, $from to $to, revision for ${item.finding.title}", false) { on ->
                    if (on) ticked[i].add(slot) else ticked[i].remove(slot)
                    ready()
                }, lp(MATCH, WRAP))
            }
        }
        var message = said
        val buttons = FlowRow(a, a.dp(8))
        add = a.button("Add", Emphasis.PRIMARY) {
            var hours = 0
            for ((i, pair) in free.withIndex()) {
                val picked = pair.second.filter { it in ticked[i] }
                if (picked.isEmpty()) continue
                undos.add(calls.addRevision(a, pair.first, picked))
                hours += picked.size
            }
            message = "Note used, $hours revision ${if (hours == 1) "hour" else "hours"} added"
            sheet?.dismiss()
        }
        buttons.addView(add)
        buttons.addView(a.button("No thanks", Emphasis.SECONDARY) { sheet?.dismiss() })
        ready()
        col.addView(buttons, lp(MATCH, WRAP).apply { topMargin = a.dp(10); bottomMargin = a.dp(8) })
        sheet = a.showSheet(col).apply { setOnDismissListener { onChanged(); offerUndo(message, undos) } }
    }

    // ------------------------------------------------------------ small helpers

    private fun column() = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL }

    private fun name(course: String) = Shorts.display(a, course)

    private fun words(text: String, size: Float, color: Int, top: Int) = a.tv(text, size, color).apply { setPadding(0, a.dp(top), 0, 0) }

    private fun heading(text: String, size: Float) = a.tv(text, size, Ui.TEXT, true).apply {
        if (Build.VERSION.SDK_INT >= 28) isAccessibilityHeading = true
    }
}
