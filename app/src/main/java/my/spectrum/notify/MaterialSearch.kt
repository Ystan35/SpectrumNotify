package my.spectrum.notify

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

/**
 * Search over the course materials each check saves (state.json "materials", see [Checker]); works offline and sends
 * nothing anywhere (R7). Every word typed must match the START of a word in the file's name, its folder or item name,
 * or its page ("Week 5"), in any order: "lab 5" finds "Lab 5 brief.pdf" and "Lab5_brief.pdf" in "Week 5".
 */
object MaterialSearch {
    /** One thing a search can find: a file inside an item, or the item itself (link, folder, assignment…). */
    class Entry(
        val courseId: Long,
        val code: String,
        val page: String,            // Spectrum page ("Week 5"), "" for General
        val name: String,            // what the row shows: the file name, or the item's name
        val inItem: String,          // the folder / item the file is in ("" when the entry is the item itself)
        val module: JSONObject,      // the saved item, to open it as the Materials list does
        val file: JSONObject?,       // the saved file, when the entry is a file
        val added: Long,             // when the file was added (seconds), 0 if not known
    ) {
        internal val words: List<String> by lazy { tokens("$name $inItem $page") }
        internal val nameWords: List<String> by lazy { tokens(name) }
    }

    class Hit(val entry: Entry, val score: Int, val marks: List<IntRange>)

    private val WORD = Regex("""[\p{L}]+|\d+""")

    /** Lower-case words, split at letters / digits too ("Lab5_brief" → lab, 5, brief). */
    fun tokens(s: String): List<String> =
        WORD.findAll(s.lowercase()).map { it.value }.toList()

    /** Everything searchable, from the saved materials of every course (or [onlyCourse]). */
    fun entries(ctx: Context, onlyCourse: Long = 0L): List<Entry> {
        val all = State.readOnly(ctx).j.optJSONObject("materials") ?: return emptyList()
        val codes = Courses.all(ctx).associate { it.id to it.code }
        val out = ArrayList<Entry>()
        for (key in all.keys()) {
            val cid = key.toLongOrNull() ?: continue
            if (onlyCourse != 0L && cid != onlyCourse) continue
            out.addAll(entriesOf(cid, codes[cid].orEmpty(), all.optJSONArray(key) ?: JSONArray()))
        }
        return out
    }

    /** The entries of one course's saved list (tests build these from JSON directly). */
    fun entriesOf(cid: Long, code: String, items: JSONArray): List<Entry> {
        val out = ArrayList<Entry>()
        for (i in 0 until items.length()) {
            val m = items.optJSONObject(i) ?: continue
            val page = unesc(m.optString("sn"))
            val files = m.optJSONArray("f") ?: JSONArray()
            val mod = m.optString("mod")
            // a file module with one file is that file; folders and multi-file items list each file, and the item too
            if (files.length() == 0 || mod != "resource" || files.length() > 1)
                out.add(Entry(cid, code, page, unesc(m.optString("n")), "", m, null, 0L))
            if (mod == "url") continue
            for (j in 0 until files.length()) {
                val f = files.optJSONObject(j) ?: continue
                out.add(Entry(cid, code, page, unesc(f.optString("n")), unesc(m.optString("n")), m, f, f.optLong("t")))
            }
        }
        return out
    }

    /** Entries whose words all match [query]'s, best first: matches in the name before the folder or the page. */
    fun search(entries: List<Entry>, query: String): List<Hit> {
        val q = tokens(query)
        if (q.isEmpty()) return emptyList()
        val hits = ArrayList<Hit>()
        for (e in entries) {
            if (!q.all { w -> e.words.any { it.startsWith(w) } }) continue
            val inName = q.count { w -> e.nameWords.any { it.startsWith(w) } }
            val exact = q.count { w -> e.nameWords.any { it == w } }
            hits.add(Hit(e, inName * 10 + exact * 3 + (if (e.file != null) 1 else 0), marks(e.name, q)))
        }
        // best first; among equals the newest file, then Spectrum's own order
        return hits.withIndex().sortedWith(compareByDescending<IndexedValue<Hit>> { it.value.score }
            .thenByDescending { it.value.entry.added }.thenBy { it.index }).map { it.value }
    }

    /** Where in [text] each query word matches the start of a word, to mark it. */
    fun marks(text: String, q: List<String>): List<IntRange> {
        val low = text.lowercase()
        val out = ArrayList<IntRange>()
        for (m in WORD.findAll(low)) for (w in q) if (m.value.startsWith(w)) {
            out.add(m.range.first until m.range.first + w.length); break
        }
        return out
    }

    /** How the Materials list is ordered: Spectrum's own pages (the default), or by name, type, course or size. */
    enum class Sort(val label: String) { PAGE("Page"), NAME("Name"), TYPE("Type"), COURSE("Course"), SIZE("Size") }

    private val TYPE_ORDER = listOf("PDF", "Slides", "Word", "Spreadsheets", "Pictures", "Videos", "Archives", "Other files",
        "Links", "Assignments", "Quizzes", "Forums", "Pages", "Other")

    /** Each type in [entries] with how many there are, in the usual order (files first); folders are not counted. */
    fun typeCounts(entries: List<Entry>): List<Pair<String, Int>> =
        entries.filter { it.file != null || it.module.optString("mod") !in setOf("folder", "resource") }
            .groupingBy { typeOf(it) }.eachCount().toList()
            .sortedBy { TYPE_ORDER.indexOf(it.first).let { i -> if (i < 0) 99 else i } }

    /** The icon for a type heading or filter row. */
    fun typeIcon(type: String): Int = when (type) {
        "PDF" -> R.drawable.ic_file_pdf
        "Slides" -> R.drawable.ic_file_slides
        "Word" -> R.drawable.ic_file_doc
        "Spreadsheets" -> R.drawable.ic_file_sheet
        "Videos" -> R.drawable.lk_video
        "Archives" -> R.drawable.ic_file_folder
        "Links" -> R.drawable.lk_link
        "Assignments", "Quizzes" -> R.drawable.ic_cat_deadline
        "Forums" -> R.drawable.ic_cat_news
        "Pages" -> R.drawable.lk_book
        else -> R.drawable.lk_document
    }

    /** The kind of an entry, as a heading: from the file's extension, or the kind of Spectrum item. */
    fun typeOf(e: Entry): String {
        if (e.file != null) return when (e.name.substringAfterLast('.', "").lowercase()) {
            "pdf" -> "PDF"
            "ppt", "pptx", "pps", "ppsx", "key", "odp" -> "Slides"
            "doc", "docx", "rtf", "odt", "txt" -> "Word"
            "xls", "xlsx", "csv", "ods" -> "Spreadsheets"
            "png", "jpg", "jpeg", "gif", "webp", "bmp" -> "Pictures"
            "mp4", "mov", "mkv", "webm", "avi" -> "Videos"
            "zip", "rar", "7z", "tar", "gz" -> "Archives"
            else -> "Other files"
        }
        return when (e.module.optString("mod")) {
            "url" -> "Links"; "assign" -> "Assignments"; "quiz" -> "Quizzes"; "forum", "hsuforum" -> "Forums"
            "page", "book" -> "Pages"; else -> "Other"
        }
    }

    fun sizeOf(e: Entry): Long = e.file?.optLong("s") ?: 0L

    /**
     * [entries] ordered by [sort], as (heading, entries) groups: one group with no heading for name and size, a group per
     * type or course otherwise. Folders are left out: their files are listed one by one.
     */
    fun sorted(entries: List<Entry>, sort: Sort): List<Pair<String, List<Entry>>> {
        val list = entries.filter { it.file != null || it.module.optString("mod") !in setOf("folder", "resource") }
        val byName = compareBy<Entry, String>(String.CASE_INSENSITIVE_ORDER) { it.name }
        return when (sort) {
            Sort.PAGE -> list.groupBy { it.page }.toList()
            Sort.NAME -> listOf("" to list.sortedWith(byName))
            Sort.SIZE -> listOf("" to list.sortedWith(compareByDescending<Entry> { sizeOf(it) }.then(byName)))
            Sort.TYPE -> list.groupBy { typeOf(it) }.toList().sortedBy { TYPE_ORDER.indexOf(it.first).let { i -> if (i < 0) 99 else i } }
                .map { (k, v) -> k to v.sortedWith(byName) }
            Sort.COURSE -> list.groupBy { it.code }.toList().sortedBy { it.first }.map { (k, v) -> k to v.sortedWith(byName) }
        }
    }

    /** "3 matches in 1 course" */
    fun summary(hits: List<Hit>): String {
        val courses = hits.map { it.entry.courseId }.distinct().size
        return "${hits.size} match" + (if (hits.size == 1) "" else "es") + " in $courses course" + if (courses == 1) "" else "s"
    }
}
