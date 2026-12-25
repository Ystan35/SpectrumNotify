package my.spectrum.notify

import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.ScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

/**
 * One course's materials (files, folders, links, activities), grouped by its Spectrum pages, so a file is one
 * tap away instead of a trip through Spectrum. The list is saved by each background check ([Checker], "materials").
 * Files download inside the app with your login and open in the phone's matching app; the login is only ever
 * sent to your own Spectrum site. Links and activities (quiz, forum, assignment…) open in the browser.
 */
class MaterialsActivity : Activity() {
    companion object {
        const val EXTRA_ID = "cid"
        const val EXTRA_CODE = "code"
        /** Open with the search box focused (the Courses tab's search). */
        const val EXTRA_SEARCH = "search"
        /** Start with this search typed in (Oli's "All … materials"). */
        const val EXTRA_QUERY = "q"
    }

    private lateinit var col: LinearLayout
    private lateinit var body: LinearLayout
    private lateinit var sortRow: FlowRow
    /** Sort by: Spectrum's pages (default), name, type, course (all courses only) or size; remembered. */
    private var sort: MaterialSearch.Sort
        get() = MaterialSearch.Sort.entries.getOrNull(getSharedPreferences("ui", MODE_PRIVATE).getInt("materialsSort", 0)) ?: MaterialSearch.Sort.PAGE
        set(v) { getSharedPreferences("ui", MODE_PRIVATE).edit().putInt("materialsSort", v.ordinal).apply() }

    /**
     * The types shown (empty: all), as Windows Explorer's Type column filter: ticked in a panel, kept while this
     * screen is open (a new visit shows everything, so a file is never hidden by a filter set days ago).
     */
    private val types = LinkedHashSet<String>()

    /** What the filter counts in: the search's matches, or every entry in scope. */
    private fun base(): List<MaterialSearch.Entry> {
        val all = MaterialSearch.entries(this, scope)
        val q = search.text.toString().trim()
        return if (q.isEmpty()) all else MaterialSearch.search(all, q).map { it.entry }
    }

    private fun keep(e: MaterialSearch.Entry) = types.isEmpty() || MaterialSearch.typeOf(e) in types

    private fun drawSort() {
        sortRow.removeAllViews()
        // the Type filter first: a pill with a funnel, "All types" or what is ticked, filled while it filters
        val on = types.isNotEmpty()
        val label = when { !on -> "All types"; types.size <= 2 -> types.joinToString(", "); else -> "${types.size} types" }
        sortRow.addView(iconText(R.drawable.ic_filter, label, Type.LABEL, if (on) onFill(Ui.SIGNAL) else Ui.TEXT, on, R.drawable.ic_expand_more).apply {
            minHeight = dp(Ui.touch(48)); setPadding(dp(12), 0, dp(8), 0); compoundDrawablePadding = dp(4)
            background = if (on) rippleBg(Ui.SIGNAL, Ui.SIGNAL, this@MaterialsActivity, Radius.PILL) else rippleBg(Ui.BAR, Ui.BORDER_STRONG, this@MaterialsActivity, Radius.PILL)
            isClickable = true; setOnClickListener { typeSheet() }
            contentDescription = "Filter by type: " + (if (on) types.joinToString(", ") else "all types") + ". Double tap to choose."
        })
        // one Sort button that opens a list: as a row of chips the last two were off the edge and nobody knew
        val options = MaterialSearch.Sort.entries.filter { it != MaterialSearch.Sort.COURSE || scope == 0L }
        if (sort !in options) sort = MaterialSearch.Sort.PAGE
        fun name(s: MaterialSearch.Sort) = if (s == MaterialSearch.Sort.PAGE && search.text.isNotBlank()) "Best match" else s.label
        sortRow.addView(iconText(0, "Sort: ${name(sort)}", Type.LABEL, Ui.TEXT, false, R.drawable.ic_expand_more).apply {
            minHeight = dp(Ui.touch(48)); setPadding(dp(12), 0, dp(8), 0); compoundDrawablePadding = dp(4)
            background = rippleBg(Ui.BAR, Ui.BORDER_STRONG, this@MaterialsActivity, Radius.PILL)
            isClickable = true
            contentDescription = "Sort by ${name(sort)}. Double tap to choose."
            setOnClickListener {
                appDialog().setTitle("Sort by")
                    .setSingleChoiceItems(options.map { name(it) }.toTypedArray(), options.indexOf(sort)) { d, i ->
                        d.dismiss()
                        if (options[i] != sort) { sort = options[i]; drawSort(); render() }
                    }
                    .setNegativeButton("Cancel", null).show()
            }
        })
    }
    private lateinit var search: android.widget.EditText
    /** The course the search covers: the one opened, or 0 for all courses. */
    private var scope = 0L
    private val handler = android.os.Handler(android.os.Looper.getMainLooper())
    private val searchNow = Runnable { drawSort(); render() }
    /** Bumped by every redraw, so rows still waiting for an older one are dropped. */
    private var generation = 0

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        col = screen("Materials", onRefresh = {})
        // it has no watcher of its own: new files show when the check ends
        // (only when there are any: a redraw closes the open folders)
        var listed: Int? = null
        findPull(window.decorView)?.onChange = {
            val now = State(this).j.optJSONObject("materials")?.toString().hashCode()
            if (listed != null && listed != now) render()
            listed = now
        }
        val cid = intent.getLongExtra(EXTRA_ID, 0L)
        scope = cid
        // one search box over the course's files, or every course's (R7); it searches the list each check saved
        search = col.field(intent.getStringExtra(EXTRA_QUERY).orEmpty(), "Search files, pages and folders").apply {
            imeOptions = android.view.inputmethod.EditorInfo.IME_ACTION_SEARCH
            setCompoundDrawablesRelativeWithIntrinsicBounds(R.drawable.ic_search, 0, 0, 0)
            compoundDrawablePadding = dp(8)
            compoundDrawableTintList = android.content.res.ColorStateList.valueOf(Ui.DIM)
            contentDescription = "Search your course files"
            addTextChangedListener(object : android.text.TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                override fun afterTextChanged(e: android.text.Editable?) { handler.removeCallbacks(searchNow); handler.postDelayed(searchNow, 150) }
            })
        }
        // opened from a course: that course first, "All courses" beside it
        // the course's code only on the chip (the full title was cut in half at large text)
        if (cid != 0L) col.chips(listOf(intent.getStringExtra(EXTRA_CODE).orEmpty().substringBefore(",").ifEmpty { "This course" }, "All courses"),
            setOf(0), false, byLength = true) {
            scope = if (it.firstOrNull() == 1) 0L else cid
            drawSort(); render()
        }
        sortRow = FlowRow(this, dp(8))   // goes on to a second line at large text
        col.addView(sortRow, LinearLayout.LayoutParams(MATCH, WRAP).apply { topMargin = dp(6) })
        drawSort()
        body = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        col.addView(body)
        render()
        if (intent.getBooleanExtra(EXTRA_SEARCH, false)) search.post {
            search.requestFocus()
            (getSystemService(INPUT_METHOD_SERVICE) as android.view.inputmethod.InputMethodManager).showSoftInput(search, 0)
        }
    }

    override fun onResume() {
        super.onResume()
        recreateIfLookChanged()
    }

    private fun render() {
        val cid = intent.getLongExtra(EXTRA_ID, 0L)
        val col = body
        generation++
        col.removeAllViews()
        val q = search.text.toString().trim()
        if (q.isNotEmpty()) { renderResults(q); return }
        if ((sort != MaterialSearch.Sort.PAGE || types.isNotEmpty()) && (cid != 0L || scope == 0L)) {
            val all = MaterialSearch.entries(this, scope)
            if (all.isNotEmpty()) { renderSorted(all.filter(::keep)); return }
        }
        if (cid == 0L) {
            col.label("Type a few words: \"lab 5\", \"week 3 slides\", \"tutorial\". Every course's files, pages and folders are searched, on this phone.", Type.BODY, Ui.DIM, 16)
            return
        }
        val items = State(this).j.optJSONObject("materials")?.optJSONArray("$cid")?.objs().orEmpty()
        if (items.isEmpty()) {
            col.label("Nothing here yet. The list fills in with the next check of Spectrum.", Type.BODY, Ui.TEXT, 16)
            col.btn("Check Spectrum now", Emphasis.SECONDARY) { findPull(window.decorView)?.check() }
            return
        }
        // Spectrum's page order; each page once, with everything in it
        for ((_, list) in items.groupBy { it.optLong("sec") }) {
            val name = unesc(list.first().str("sn")).ifEmpty { "General" }
            // Spectrum's own page name as written (lecturers' names stay in capitals)
            col.label(name, Type.BODY_L, Ui.TEXT, 22).apply { setTypeface(typeface, android.graphics.Typeface.BOLD); if (android.os.Build.VERSION.SDK_INT >= 28) isAccessibilityHeading = true }
            for (m in list) col.addView(item(m), LinearLayout.LayoutParams(MATCH, WRAP).apply { topMargin = dp(8) })
        }
    }

    /** Search results, grouped by course, then by page, with the matched words marked (R7). */
    private fun renderResults(q: String) {
        val col = body
        val hits = MaterialSearch.search(MaterialSearch.entries(this, scope), q).filter { keep(it.entry) }
        // sorted another way: the matches in that order, with their marks
        if (sort != MaterialSearch.Sort.PAGE && hits.isNotEmpty()) {
            col.label(MaterialSearch.summary(hits), Type.CAPTION, Ui.DIM, 12)
            val marks = hits.associate { it.entry to it.marks }
            renderSorted(hits.map { it.entry }, marks, withSummary = false)
            return
        }
        col.label(if (hits.isEmpty()) "No ${if (types.isEmpty()) "matches" else types.joinToString(" or ") + " matches"} for \"$q\"" + (if (scope != 0L) " in this course." else ".") else MaterialSearch.summary(hits),
            Type.CAPTION, Ui.DIM, 12).accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        if (hits.isEmpty()) {
            if (types.isNotEmpty()) col.btn("Show all types", Emphasis.TERTIARY) { types.clear(); drawSort(); render() }
            if (scope != 0L) col.btn("Search all courses", Emphasis.TERTIARY) { scope = 0L; render() }
            return
        }
        val names = Courses.all(this).associate { it.id to it.name }
        val dayFmt = java.time.format.DateTimeFormatter.ofPattern("EEE d MMM", java.util.Locale.ENGLISH)
        for ((course, inCourse) in hits.take(60).groupBy { it.entry.courseId }) {
            val e0 = inCourse.first().entry
            // the course title as the Courses tab shows it ("Fundamentals Of Programming", without the code or Occ)
            val title = titleCase(Timetable.classTitle(e0.code, names[course].orEmpty(), "")).takeIf { it.isNotEmpty() && !it.equals(e0.code, true) }
            col.label(listOfNotNull(Shorts.display(this, e0.code).ifEmpty { null }, title).joinToString(" · "),
                Type.BODY, Ui.CYAN, 18).apply { setTypeface(typeface, android.graphics.Typeface.BOLD); if (android.os.Build.VERSION.SDK_INT >= 28) isAccessibilityHeading = true }
            for ((page, onPage) in inCourse.groupBy { it.entry.page }) {
                col.label(page.ifEmpty { "General" }, Type.LABEL, Ui.TEXT, 8).bold()
                for (h in onPage) {
                    val e = h.entry
                    val title = marked(e.name, h.marks)
                    val v = if (e.file != null) {
                        val bits = listOfNotNull(size(e.file), e.inItem.takeIf { it.isNotEmpty() && it != e.name }?.let { "in “$it”" },
                            e.added.takeIf { it > 0 }?.let { "added " + localDt(it).format(dayFmt) })
                        row(fileIcon(e.file), e.name, bits.joinToString(" · ")).apply {
                            background = rippleBg(Ui.BAR, Ui.BORDER, this@MaterialsActivity, Radius.MD)
                            setTitle(this, title)
                            setOnClickListener { openMaterialFile(e.file, listOf(Shorts.display(this@MaterialsActivity, e.code), e.page).filter { it.isNotEmpty() }.joinToString(" · ")) }
                        }
                    } else item(e.module, title)
                    col.addView(v, LinearLayout.LayoutParams(MATCH, WRAP).apply { topMargin = dp(6) })
                }
            }
        }
    }

    /** [entries] in the chosen order, under a heading per type or course (none for name and size), one row each. */
    private fun renderSorted(entries: List<MaterialSearch.Entry>, marks: Map<MaterialSearch.Entry, List<IntRange>> = emptyMap(), withSummary: Boolean = true) {
        val col = body
        val groups = MaterialSearch.sorted(entries, sort)
        val n = groups.sumOf { it.second.size }
        if (withSummary) col.label("$n item${if (n == 1) "" else "s"}" + (if (types.isNotEmpty()) " · " + types.joinToString(", ") else "") +
            ", by ${sort.label.lowercase()}", Type.CAPTION, Ui.DIM, 12).accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        if (n == 0 && types.isNotEmpty()) { col.btn("Show all types", Emphasis.TERTIARY) { types.clear(); drawSort(); render() }; return }
        val many = entries.map { it.courseId }.distinct().size > 1
        val waiting = ArrayList<() -> Unit>()
        for ((head, list) in groups) {
            if (head.isNotEmpty()) waiting.add { col.label(if (sort == MaterialSearch.Sort.COURSE) Shorts.display(this, head) else head, Type.BODY, Ui.CYAN, 18)
                .apply { setTypeface(typeface, android.graphics.Typeface.BOLD); if (android.os.Build.VERSION.SDK_INT >= 28) isAccessibilityHeading = true } }
            for (e in list) waiting.add {
                val title = marked(e.name, marks[e].orEmpty())
                val where = listOfNotNull(if (many && sort != MaterialSearch.Sort.COURSE) Shorts.display(this, e.code) else null, e.page.ifEmpty { null }).joinToString(" · ")
                val v = if (e.file != null) {
                    row(fileIcon(e.file), e.name, listOfNotNull(size(e.file), where.ifEmpty { null }).joinToString(" · ")).apply {
                        background = rippleBg(Ui.BAR, Ui.BORDER, this@MaterialsActivity, Radius.MD)
                        setTitle(this, title)
                        setOnClickListener { openMaterialFile(e.file, listOf(Shorts.display(this@MaterialsActivity, e.code), e.page).filter { it.isNotEmpty() }.joinToString(" · ")) }
                    }
                } else item(e.module, title)
                col.addView(v, LinearLayout.LayoutParams(MATCH, WRAP).apply { topMargin = dp(6) })
            }
        }
        // 2,000 rows at once froze the screen: the first ones now, the rest between frames. A redraw of a scrolled
        // list builds at least down to where you are (no row is under 56 dp), so your place holds.
        val down = ((col.parent.parent as View).scrollY + resources.displayMetrics.heightPixels) / dp(56) + 1
        val mine = generation
        fun add(from: Int, count: Int) {
            if (mine != generation) return
            val to = minOf(waiting.size, from + count)
            for (i in from until to) waiting[i]()
            if (to < waiting.size) handler.post { add(to, 40) }
        }
        add(0, maxOf(60, down))
    }

    /**
     * The Type filter panel, from the bottom: a row per type in the list (icon, name, how many, a tick box), All and
     * None at the top, and "Show N items" to close. Ticks apply as they change, like Explorer's checklist.
     */
    private fun typeSheet() {
        val counts = MaterialSearch.typeCounts(base()).toMutableList()
        for (t in types) if (counts.none { it.first == t }) counts.add(t to 0)   // a ticked type with no matches stays listed
        if (counts.isEmpty()) { Toast.makeText(this, "Nothing to filter yet.", Toast.LENGTH_SHORT).show(); return }
        val picked = LinkedHashSet(types.ifEmpty { counts.map { it.first }.toSet() })
        var dialog: android.app.AlertDialog? = null
        val sheet = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        // title, All / None
        val head = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        head.addView(tv("Show these types", Type.TITLE, Ui.TEXT, true).apply { if (android.os.Build.VERSION.SDK_INT >= 28) isAccessibilityHeading = true },
            LinearLayout.LayoutParams(0, WRAP, 1f))
        sheet.addView(head)
        val list = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        lateinit var show: Button
        fun total() = counts.filter { it.first in picked }.sumOf { it.second }
        fun redraw() {
            list.removeAllViews()
            for ((t, n) in counts) {
                val on = t in picked
                val row = LinearLayout(this).apply {
                    orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
                    minimumHeight = dp(Ui.touch(52)); setPadding(dp(12), dp(6), dp(12), dp(6))
                    background = pickedBg(on, Ui.RAISED)
                    pressRipple(Radius.MD)
                    isClickable = true
                    setOnClickListener { if (on) picked.remove(t) else picked.add(t); redraw() }
                    // read as a tick box: "PDF, 12 items, ticked"
                    contentDescription = "$t, $n item${if (n == 1) "" else "s"}"
                    accessibilityDelegate = object : View.AccessibilityDelegate() {
                        override fun onInitializeAccessibilityNodeInfo(v: View, info: android.view.accessibility.AccessibilityNodeInfo) {
                            super.onInitializeAccessibilityNodeInfo(v, info)
                            info.className = android.widget.CheckBox::class.java.name; info.isCheckable = true; info.isChecked = on
                        }
                    }
                }
                row.addView(ImageView(this).apply {
                    setImageResource(MaterialSearch.typeIcon(t)); setColorFilter(Ui.CYAN); importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                }, LinearLayout.LayoutParams(dp(24), dp(24)).apply { rightMargin = dp(14) })
                row.addView(tv(t, Type.BODY_L, Ui.TEXT, on), LinearLayout.LayoutParams(0, WRAP, 1f))
                row.addView(tv("$n", Type.LABEL, Ui.DIM, true).apply {
                    setPadding(dp(10), dp(2), dp(10), dp(2)); background = roundBg(Ui.BAR, 0, this@MaterialsActivity, Radius.PILL)
                }, LinearLayout.LayoutParams(WRAP, WRAP).apply { rightMargin = dp(12) })
                // the tick box: a rounded square, filled with a tick when on
                row.addView(ImageView(this).apply {
                    background = if (on) roundBg(Ui.SIGNAL, Ui.SIGNAL, this@MaterialsActivity, Radius.SM) else roundBg(Ui.RAISED, Ui.BORDER_STRONG, this@MaterialsActivity, Radius.SM)
                    if (on) { setImageResource(R.drawable.ic_check); setColorFilter(onFill(Ui.SIGNAL)) }
                    setPadding(dp(2), dp(2), dp(2), dp(2)); importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                }, LinearLayout.LayoutParams(dp(24), dp(24)))
                list.addView(row, LinearLayout.LayoutParams(MATCH, WRAP).apply { topMargin = dp(6) })
            }
            val n = total()
            show.text = if (picked.isEmpty()) "Tick at least one type" else "Show $n item${if (n == 1) "" else "s"}"
            show.isEnabled = picked.isNotEmpty(); show.alpha = if (picked.isEmpty()) 0.5f else 1f
            // applies as you tick: the list behind the panel follows
            val now = if (picked.size < counts.size) counts.map { it.first }.filter { it in picked } else emptyList()
            // opening the panel changes nothing: the list behind it is not rebuilt
            if (now.toSet() != types) { types.clear(); types.addAll(now); drawSort(); render() }
        }
        head.addView(chip("All", false, size = Type.LABEL, padH = 12) { picked.clear(); picked.addAll(counts.map { it.first }); redraw() },
            LinearLayout.LayoutParams(WRAP, WRAP).apply { rightMargin = dp(6) })
        head.addView(chip("None", false, size = Type.LABEL, padH = 12) { picked.clear(); redraw() })
        sheet.addView(ScrollView(this).apply { isVerticalScrollBarEnabled = false; addView(list) },
            LinearLayout.LayoutParams(MATCH, WRAP).apply { topMargin = dp(8) })
        show = sheet.btn("Show", Emphasis.PRIMARY) { dialog?.dismiss() }
        redraw()
        dialog = showSheet(sheet).apply {
            // with no type ticked, closing it shows everything again
            setOnDismissListener { if (picked.isEmpty()) { types.clear(); drawSort(); render() } }
        }
    }

    /** [text] with [marks] highlighted (a pale yellow behind dark text, readable in both modes). */
    private fun marked(text: String, marks: List<IntRange>): CharSequence {
        val sb = android.text.SpannableString(text)
        for (r in marks) {
            if (r.first < 0 || r.last >= text.length) continue
            sb.setSpan(android.text.style.BackgroundColorSpan(0xFFFFE58A.toInt()), r.first, r.last + 1, android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            sb.setSpan(android.text.style.ForegroundColorSpan(0xFF17212C.toInt()), r.first, r.last + 1, android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
        return sb
    }

    /** Puts a marked title into a row made by [row]. */
    private fun setTitle(row: LinearLayout, title: CharSequence) {
        ((row.getChildAt(1) as? LinearLayout)?.getChildAt(0) as? TextView)?.text = title
    }

    private val MATCH = ViewGroup.LayoutParams.MATCH_PARENT
    private val WRAP = ViewGroup.LayoutParams.WRAP_CONTENT

    private fun files(m: JSONObject): List<JSONObject> = (m.optJSONArray("f") ?: JSONArray()).objs()

    /** One material: icon, name, what a tap does. A folder (or a file module with several files) opens in place. */
    private fun item(m: JSONObject, title: CharSequence? = null): View {
        val mod = m.str("mod")
        val fs = files(m)
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = rippleBg(Ui.BAR, Ui.BORDER, this@MaterialsActivity, Radius.MD)
        }
        val (icon, sub) = describe(m, fs)
        val row = row(icon, unesc(m.str("n")), sub)
        if (title != null) setTitle(row, title)
        box.addView(row)
        val inner = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; visibility = View.GONE; setPadding(dp(12), 0, dp(12), dp(8)) }
        box.addView(inner)
        // a folder opens in place: an arrow, and TalkBack says which way it is
        val folds = (mod == "folder" || mod == "resource") && fs.size > 1
        val arrow = if (folds) ImageView(this).apply { setColorFilter(Ui.DIM) }.also { row.addView(it, LinearLayout.LayoutParams(dp(20), dp(20))) } else null
        fun mark() {
            if (arrow == null) return
            val open = inner.visibility == View.VISIBLE
            arrow.setImageResource(if (open) R.drawable.ic_expand_more else R.drawable.ic_chevron_right)
            row.contentDescription = "${unesc(m.str("n"))}, $sub, ${if (open) "open" else "closed"}"
        }
        mark()
        row.setOnClickListener {
            when {
                mod == "url" -> open(fs.firstOrNull()?.str("u")?.ifEmpty { null } ?: m.str("u"))
                folds -> {
                    if (inner.childCount == 0) for (f in fs) inner.addView(row(fileIcon(f), unesc(f.str("n")), size(f)).apply {
                        background = rippleBg(Ui.BAR, 0, this@MaterialsActivity, Radius.SM)
                        setOnClickListener { download(f) }
                    })
                    inner.visibility = if (inner.visibility == View.VISIBLE) View.GONE else View.VISIBLE
                    mark()
                }
                fs.size == 1 && mod in setOf("resource", "folder") -> download(fs[0])
                else -> open(m.str("u"))
            }
        }
        return box
    }

    private fun describe(m: JSONObject, fs: List<JSONObject>): Pair<Int, String> = when (m.str("mod")) {
        "resource" -> if (fs.size == 1) fileIcon(fs[0]) to size(fs[0]) else R.drawable.ic_file_folder to "${fs.size} files"
        "folder" -> R.drawable.ic_file_folder to if (fs.size == 1) "1 file" else "${fs.size} files"
        "url" -> (FileKind.of(fs.firstOrNull()?.str("u") ?: "", m.str("n"))?.icon ?: R.drawable.lk_link) to "Link, opens in the browser"
        "assign" -> R.drawable.ic_cat_deadline to "Assignment, opens in the browser"
        "quiz" -> R.drawable.lk_grades to "Quiz, opens in the browser"
        "forum", "hsuforum" -> R.drawable.ic_cat_news to "Forum, opens in the browser"
        "attendance" -> R.drawable.ic_check to "Attendance, opens in the browser"
        "page", "book" -> R.drawable.ic_file_doc to "Page, opens in the browser"
        else -> R.drawable.lk_web to "Opens in the browser"
    }

    private fun fileIcon(f: JSONObject): Int = FileKind.of(f.str("n"), f.str("m"))?.icon ?: R.drawable.ic_file_doc

    private fun size(f: JSONObject): String {
        val b = f.optLong("s")
        val kind = f.str("n").substringAfterLast('.', "").uppercase().takeIf { it.length in 1..4 } ?: "File"
        return when {
            b <= 0 -> kind
            b < 1024 * 1024 -> "$kind, ${maxOf(1, b / 1024)} KB"
            else -> "$kind, ${"%.1f".format(b / 1048576.0)} MB"
        }
    }

    private fun row(icon: Int, name: String, sub: String): LinearLayout = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        minimumHeight = dp(Ui.touch(56))
        setPadding(dp(14), dp(10), dp(14), dp(10))
        isClickable = true
        contentDescription = "$name, $sub"
        addView(ImageView(this@MaterialsActivity).apply { setImageResource(icon); setColorFilter(Ui.CYAN) },
            LinearLayout.LayoutParams(dp(22), dp(22)).apply { rightMargin = dp(14) })
        addView(LinearLayout(this@MaterialsActivity).apply {
            orientation = LinearLayout.VERTICAL
            addView(tv(name, Type.BODY, Ui.TEXT, true))
            addView(tv(sub, Type.CAPTION, Ui.DIM).apply { setPadding(0, dp(2), 0, 0) })
        }, LinearLayout.LayoutParams(0, WRAP, 1f))
    }

    private fun open(url: String) = openLink(url)

    private fun download(f: JSONObject) = openMaterialFile(f)
}
