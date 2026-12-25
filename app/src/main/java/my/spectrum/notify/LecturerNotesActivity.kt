package my.spectrum.notify

import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.view.View
import android.view.ViewGroup
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * Every lecturers' note the app has kept, newest first, to read again. A card opens in place. It only shows: notes are
 * answered on Home. No web address is written out; "Open on Spectrum" goes to the note.
 */
class LecturerNotesActivity : BaseActivity() {
    companion object {
        private const val EXTRA_COURSE = "course"
        private const val OPEN = "open"
        private const val MATCH = ViewGroup.LayoutParams.MATCH_PARENT
        private const val WRAP = ViewGroup.LayoutParams.WRAP_CONTENT
        private val DAY = DateTimeFormatter.ofPattern("d MMM", Locale.ENGLISH)
        // a bare host only with a common ending, in lower case: "class.My", "8.30am", "e.g." and "notes.pdf" are words
        private val ADDRESS = Regex("""\b(?i:https?://|www\.|mailto:)\S*[^\s.,;:!?)\]]""" +
            """|(?<![@\w.-])(?:[A-Za-z0-9-]+\.)+(?:[A-Za-z]{2,}/(?:\S*[^\s.,;:!?)\]])?""" +
            """|(?:com|org|net|edu|gov|io|us|app|info|link|gg|gle|ly|be|(?<=\b(?:com|edu|gov|org|net)\.)my)(?![\w-]|\.\w))""")

        /** [text] with its web addresses taken out. */
        internal fun clean(text: String) = ADDRESS.replace(text, "(link)")

        /** Tests run the reading here and now. */
        internal var background: (() -> Unit) -> Unit = { Thread(it).start() }

        /** [course]: the list starts filtered to that code. */
        fun intent(ctx: Context, course: String = ""): Intent =
            Intent(ctx, LecturerNotesActivity::class.java).putExtra(EXTRA_COURSE, course)
    }

    private lateinit var col: LinearLayout
    private var notes: List<Notes.Past>? = null
    private var course = ""                        // "" = all
    private val open = HashSet<String>()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        course = savedInstanceState?.getString(EXTRA_COURSE) ?: intent.getStringExtra(EXTRA_COURSE).orEmpty()
        savedInstanceState?.getStringArrayList(OPEN)?.let { open.addAll(it) }
        col = screen("Lecturers' notes")
        col.label("Loading…", Type.BODY, Ui.DIM, 0)
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putString(EXTRA_COURSE, course)
        outState.putStringArrayList(OPEN, ArrayList(open))
    }

    override fun onResume() {
        super.onResume()
        recreateIfLookChanged()
        val app = applicationContext
        background {
            val read = Guard.step(app, "notes: history", null as List<Notes.Past>?) { Notes.history(app, System.currentTimeMillis() / 1000) }
            runOnUiThread {
                // unchanged = not drawn again, so your place and TalkBack's stay
                if (!isDestroyed && (read == null || read != notes)) {
                    notes = read
                    render()
                }
            }
        }
    }

    private fun render() {
        col.removeAllViews()
        val all = notes ?: run { col.label("The notes could not be read. Go back and try again.", Type.BODY, Ui.TEXT, 0); return }
        if (!Prefs(this).readNotes) col.label(
            "Reading lecturers' notes is off, so nothing new is added here. Turn it on in Settings, under Classes.", Type.BODY, Ui.TEXT, 0)
            .setPadding(0, 0, 0, dp(8))
        val courses = (all.map { it.course } + course).filter { it.isNotEmpty() }.distinctBy { it.uppercase() }.sorted()
        if (all.isNotEmpty()) col.addView(FlowRow(this, dp(8)).also { row ->
            for (c in listOf("") + courses) {
                val on = c.equals(course, true)
                row.addView(chip(if (c.isEmpty()) "All" else name(c), on) { course = c; render() }.apply { isSelected = on })
            }
        }, LinearLayout.LayoutParams(MATCH, WRAP))
        val shown = all.filter { course.isEmpty() || it.course.equals(course, true) }
        if (shown.isEmpty()) col.label(
            if (all.isEmpty()) "No notes yet. When a lecturer writes about a class, a test or a deadline, it is kept here to read again."
            else "No notes from ${name(course)} yet.", Type.BODY, Ui.TEXT, 12)
        for (n in shown) col.addView(card(n), LinearLayout.LayoutParams(MATCH, WRAP).apply { topMargin = dp(10) })
    }

    private fun name(code: String) = Shorts.display(this, code)

    private fun day(ts: Long) = DAY.format(localDt(ts))


    private fun card(n: Notes.Past): View {
        val card = column().apply { background = roundBg(Ui.BAR, Ui.BORDER, this@LecturerNotesActivity, Radius.MD) }
        val title = clean(n.title).ifEmpty { "Lecturer's note" }
        val meta = "${name(n.course)} · ${day(n.at)}"
        val short = clean(n.rows.firstOrNull()?.let { if (n.rows.size > 1) "$it, and ${n.rows.size - 1} more" else it }
            ?: if (n.unread) "Not sure what this one means" else "")
        val head = column().apply {
            tag = "noteHead"
            setPadding(dp(14), dp(12), dp(14), dp(12))
            minimumHeight = dp(Ui.touch(48))
            isClickable = true
            isFocusable = true
            pressRipple(Radius.MD)
        }
        head.addView(tv(meta, Type.LABEL, Ui.DIM))
        head.addView(tv(title, Type.BODY_L, Ui.TEXT, true))
        // what the closed card adds, and the open one shows lower down
        val brief = column()
        if (short.isNotEmpty()) brief.addView(tv(short, Type.BODY, Ui.TEXT).apply { setPadding(0, dp(4), 0, 0) })
        states(brief, n, closed = true)
        head.addView(brief)
        val body = column().apply { setPadding(dp(14), 0, dp(14), dp(4)) }
        card.addView(head)
        card.addView(body)

        fun show() {
            val isOpen = n.id in open
            if (isOpen && body.childCount == 0) fill(body, n, title)
            body.visibility = if (isOpen) View.VISIBLE else View.GONE
            brief.visibility = if (isOpen) View.GONE else View.VISIBLE
            val said = if (isOpen) emptyList() else (0 until brief.childCount).map { (brief.getChildAt(it) as TextView).text.toString() }
            head.contentDescription = (listOf(meta.replace(" · ", ", "), title) + said).joinToString(". ").replace(" → ", ", changes to ")
        }
        head.setOnClickListener {
            if (!open.remove(n.id)) open.add(n.id)
            show()
        }
        // TalkBack says "button", and collapsed or expanded
        head.accessibilityDelegate = object : View.AccessibilityDelegate() {
            override fun onInitializeAccessibilityNodeInfo(host: View, info: AccessibilityNodeInfo) {
                super.onInitializeAccessibilityNodeInfo(host, info)
                info.className = Button::class.java.name
                info.addAction(if (n.id in open) AccessibilityNodeInfo.AccessibilityAction.ACTION_COLLAPSE
                    else AccessibilityNodeInfo.AccessibilityAction.ACTION_EXPAND)
            }

            override fun performAccessibilityAction(host: View, action: Int, args: Bundle?): Boolean =
                if (action == AccessibilityNodeInfo.ACTION_EXPAND || action == AccessibilityNodeInfo.ACTION_COLLAPSE) host.performClick()
                else super.performAccessibilityAction(host, action, args)
        }
        show()
        return card
    }

    private fun fill(box: LinearLayout, n: Notes.Past, title: String) {
        box.addView(quote(clean(n.text), title))
        if (n.rows.isNotEmpty() || n.unread) box.label("The app understood", Type.LABEL, Ui.DIM, 10).heading()
        for (row in n.rows) box.label(clean(row), Type.BODY, Ui.TEXT, 2)
        if (n.unread) box.label(if (n.rows.isEmpty()) "Not sure what this one means" else "Not all of this note could be read",
            Type.BODY, Ui.TEXT, 2)
        states(box, n, closed = false)
        if (n.earlier.isNotEmpty()) {
            val old = column().apply { visibility = View.GONE }
            for ((i, version) in n.earlier.withIndex()) {
                old.label((if (i == 0) "First version, " else "Version of ") + day(version.first), Type.LABEL, Ui.DIM, 8).heading()
                old.addView(quote(clean(version.second), title))
            }
            val words = if (n.earlier.size == 1) "See the first version" else "See earlier versions"
            lateinit var toggle: TextView
            toggle = link(words) {
                val show = old.visibility != View.VISIBLE
                old.visibility = if (show) View.VISIBLE else View.GONE
                toggle.text = if (!show) words else "Hide earlier wording"
            }
            box.addView(toggle, LinearLayout.LayoutParams(WRAP, WRAP))
            box.addView(old)
        }
        if (n.url.isNotEmpty()) box.addView(link("Open on Spectrum") { openUrl(n.url) }, LinearLayout.LayoutParams(WRAP, WRAP))
    }

    /** A text button in line with the words above it. */
    private fun link(label: String, tap: () -> Unit) = button(label, Emphasis.TERTIARY) { tap() }.apply { setPadding(0, 0, dp(12), 0) }

    /** Your answer, the lecturer's edit, and whether Spectrum still has it: a line each. */
    private fun states(box: LinearLayout, n: Notes.Past, closed: Boolean) {
        fun line(text: String, colour: Int, icon: Int = 0) {
            val v = if (icon == 0) tv(text, Type.LABEL, colour, true) else iconText(icon, text, Type.LABEL, colour, true)
            v.setPadding(0, dp(6), 0, 0)
            box.addView(v)
        }
        val what = if (n.earlierAnswer) "an earlier version" else "it"
        when (n.answer) {
            Notes.Answer.WAITING -> line("Waiting for your answer", Ui.ORANGE)
            // an earlier version's answer is no green tick for these words
            Notes.Answer.USED -> line("You used $what" + if (n.answered > 0) " on ${day(n.answered)}" else "",
                if (n.earlierAnswer) Ui.DIM else Ui.GREEN, if (n.earlierAnswer) 0 else R.drawable.ic_check)
            Notes.Answer.DISMISSED -> line("You dismissed $what", Ui.DIM)
            Notes.Answer.ANSWERED -> line("You answered $what", Ui.DIM)
            Notes.Answer.NONE -> if (n.earlier.isEmpty() && n.gone.isEmpty()) line("Nothing to answer", Ui.DIM)
        }
        if (n.earlier.isNotEmpty()) line("Edited by the lecturer" + if (closed) " · see the first version" else "", Ui.ORANGE)
        if (n.gone.isNotEmpty()) line(n.gone, Ui.DIM)
    }

    /** The lecturer's own words, marked by a bar; the title is not repeated. */
    private fun quote(text: String, title: String): View {
        val lines = text.lines()
        val rest = if (lines.size > 1 && lines[0].trim().equals(title, true)) lines.drop(1).joinToString("\n").trim() else text
        return LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, dp(4), 0, 0)
            addView(View(context).apply { setBackgroundColor(Ui.CYAN) }, LinearLayout.LayoutParams(dp(3), MATCH))
            addView(tv(rest, Type.BODY, Ui.TEXT).apply { setPadding(dp(10), 0, 0, 0); setTextIsSelectable(true) },
                LinearLayout.LayoutParams(0, WRAP, 1f))
        }
    }

    private fun TextView.heading() { if (Build.VERSION.SDK_INT >= 28) isAccessibilityHeading = true }

    private fun column() = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
}
