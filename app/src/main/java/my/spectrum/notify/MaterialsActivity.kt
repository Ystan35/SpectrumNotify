package my.spectrum.notify

import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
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
    private lateinit var search: android.widget.EditText
    /** The course the search covers: the one opened, or 0 for all courses. */
    private var scope = 0L
    private val handler = android.os.Handler(android.os.Looper.getMainLooper())
    private val searchNow = Runnable { render() }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        col = screen("Materials", onRefresh = { Scheduler.pollNow(this) })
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
        if (cid != 0L) col.chips(listOf(intent.getStringExtra(EXTRA_CODE).orEmpty().ifEmpty { "This course" }, "All courses"), setOf(0), false) {
            scope = if (it.firstOrNull() == 1) 0L else cid
            render()
        }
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
        col.removeAllViews()
        val q = search.text.toString().trim()
        if (q.isNotEmpty()) { renderResults(q); return }
        if (cid == 0L) {
            col.label("Type a few words: \"lab 5\", \"week 3 slides\", \"tutorial\". Every course's files, pages and folders are searched, on this phone.", Type.BODY, Ui.DIM, 16)
            return
        }
        val items = State(this).j.optJSONObject("materials")?.optJSONArray("$cid")?.objs().orEmpty()
        if (items.isEmpty()) {
            col.label("Nothing here yet. The list fills in with the next check of Spectrum.", Type.BODY, Ui.TEXT, 16)
            col.btn("Check Spectrum now", Emphasis.SECONDARY) {
                Scheduler.pollNow(this)
                Toast.makeText(this, "Checking Spectrum. Open this page again in a minute.", Toast.LENGTH_SHORT).show()
            }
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
        val hits = MaterialSearch.search(MaterialSearch.entries(this, scope), q)
        col.label(if (hits.isEmpty()) "No matches for \"$q\"" + (if (scope != 0L) " in this course." else ".") else MaterialSearch.summary(hits),
            Type.CAPTION, Ui.DIM, 12).accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        if (hits.isEmpty()) {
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
                col.label(page.ifEmpty { "General" }, Type.LABEL, Ui.TEXT, 8).setTypeface(null, android.graphics.Typeface.BOLD)
                for (h in onPage) {
                    val e = h.entry
                    val title = marked(e.name, h.marks)
                    val v = if (e.file != null) {
                        val bits = listOfNotNull(size(e.file), e.inItem.takeIf { it.isNotEmpty() && it != e.name }?.let { "in “$it”" },
                            e.added.takeIf { it > 0 }?.let { "added " + localDt(it).format(dayFmt) })
                        row(fileIcon(e.file), e.name, bits.joinToString(" · ")).apply {
                            background = rippleBg(Ui.BAR, Ui.BORDER, this@MaterialsActivity, Radius.MD)
                            setTitle(this, title)
                            setOnClickListener { download(e.file) }
                        }
                    } else item(e.module, title)
                    col.addView(v, LinearLayout.LayoutParams(MATCH, WRAP).apply { topMargin = dp(6) })
                }
            }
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
        row.setOnClickListener {
            when {
                mod == "url" -> open(fs.firstOrNull()?.str("u")?.ifEmpty { null } ?: m.str("u"))
                (mod == "folder" || mod == "resource") && fs.size > 1 -> {
                    if (inner.childCount == 0) for (f in fs) inner.addView(row(fileIcon(f), unesc(f.str("n")), size(f)).apply {
                        background = rippleBg(Ui.BAR, 0, this@MaterialsActivity, Radius.SM)
                        setOnClickListener { download(f) }
                    })
                    inner.visibility = if (inner.visibility == View.VISIBLE) View.GONE else View.VISIBLE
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

    private fun open(url: String) {
        if (url.isEmpty()) return
        try { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))) }
        catch (_: Exception) { Toast.makeText(this, "Cannot open this link", Toast.LENGTH_SHORT).show() }
    }

    /**
     * Downloads a Spectrum file with your login and opens it. A file already downloaded (same size) opens straight
     * away. The login is added only when the file is on your own Spectrum site; anything else opens in the browser.
     */
    private fun download(f: JSONObject) {
        val url = f.str("u")
        val p = Prefs(this)
        val siteHost = Uri.parse(p.site).host
        if (url.isEmpty() || p.token.isEmpty() || !Uri.parse(url).host.equals(siteHost, true)) { open(url); return }
        val name = f.str("n").ifEmpty { "file" }.replace(Regex("""[^\w.\- ()]"""), "_")
        val dir = File(cacheDir, "materials/" + Integer.toHexString(url.hashCode()))
        val out = File(dir, name)
        val expected = f.optLong("s")
        if (out.exists() && (expected <= 0 || out.length() == expected)) { view(out, f.str("m")); return }
        Toast.makeText(this, "Downloading $name…", Toast.LENGTH_SHORT).show()
        Thread {
            val ok = try {
                dir.mkdirs()
                val c = URL(url + (if ('?' in url) "&" else "?") + "token=" + Uri.encode(p.token)).openConnection() as HttpURLConnection
                c.connectTimeout = 15000; c.readTimeout = 60000
                // Moodle answers a bad or expired login with a small JSON error, not the file
                if (c.responseCode != 200 || c.contentType?.startsWith("application/json") == true) false
                else {
                    val tmp = File(dir, "$name.part")
                    c.inputStream.use { i -> tmp.outputStream().use { o -> i.copyTo(o) } }
                    tmp.renameTo(out)
                }
            } catch (_: Exception) { false }
            runOnUiThread {
                if (ok) view(out, f.str("m"))
                else Toast.makeText(this, "Couldn't download $name. Check your internet, or log in again in Settings.", Toast.LENGTH_LONG).show()
            }
        }.start()
    }

    private fun view(file: File, mime: String) {
        val uri = androidx.core.content.FileProvider.getUriForFile(this, "$packageName.files", file)
        try {
            startActivity(Intent(Intent.ACTION_VIEW).setDataAndType(uri, mime.ifEmpty { "*/*" }).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION))
        } catch (_: Exception) {
            Toast.makeText(this, "No app on this phone opens ${file.extension.uppercase()} files.", Toast.LENGTH_LONG).show()
        }
    }
}
