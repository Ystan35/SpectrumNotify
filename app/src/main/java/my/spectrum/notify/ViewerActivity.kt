package my.spectrum.notify

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.pdf.PdfRenderer
import android.os.Bundle
import android.os.ParcelFileDescriptor
import android.text.SpannableString
import android.text.Spanned
import android.text.style.StyleSpan
import android.view.Gravity
import android.view.ScaleGestureDetector
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import java.io.File

/**
 * Course files inside the app (R10). PDF: pages drawn by Android's own renderer, exactly as printed, pinch to zoom,
 * with the page number. Word, Excel and PowerPoint (2007 and later, and 97-2003): drawn as pages, sheets and slides
 * ([WordPages], [SheetView], [PptxPages] / [HslfPages]), with a reading view from [OfficeReader] one tap away.
 * Share and "Open in…" are always there; the file stays in the app's cache, so it opens again offline.
 */
class ViewerActivity : BaseActivity() {
    companion object {
        /** Kinds with a page view; the others have the reading view only. */
        val PAGE_VIEW = setOf("pptx", "ppt", "xlsx", "xls", "docx", "doc")

        /** Pictures, shown as one page (a photo added to an assignment, say). */
        val IMAGES = setOf("jpg", "jpeg", "png", "webp", "gif", "bmp")

        const val EXTRA_PATH = "path"
        const val EXTRA_MIME = "mime"
        const val EXTRA_SUB = "sub"

        /** Page sizes read before a PDF is first shown. */
        private const val FIRST_SIZES = 6

        /** Reading view: how many blocks are added at a time, and from how many rows a table is added in parts. */
        private const val SLICE = 30
        private const val LARGE_TABLE = 100

        private const val BIG_FILE = 30_000_000L

        /** Kinds the viewer shows; anything else goes to another app as before. */
        fun reads(file: File) = file.extension.lowercase().let { it == "pdf" || it in IMAGES || it in OfficeReader.READS }

        fun open(ctx: Context, file: File, mime: String, sub: String = "") = ctx.startActivity(Intent(ctx, ViewerActivity::class.java)
            .putExtra(EXTRA_PATH, file.absolutePath).putExtra(EXTRA_MIME, mime).putExtra(EXTRA_SUB, sub))
    }

    private lateinit var file: File
    private lateinit var content: FrameLayout
    private val MATCH = ViewGroup.LayoutParams.MATCH_PARENT
    private val WRAP = ViewGroup.LayoutParams.WRAP_CONTENT

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        applyBars()
        file = File(intent.getStringExtra(EXTRA_PATH).orEmpty())
        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setBackgroundColor(Ui.BG) }
        val head = headerRow(file.name, toolbox = false, back = true).apply { setPadding(dp(8), dp(10), dp(8), dp(2)) }
        head.findViewWithTag<TextView>("headerTitle")?.apply {
            setAutoSizeTextTypeWithDefaults(TextView.AUTO_SIZE_TEXT_TYPE_NONE)   // a short name stays title size
            textSize = Type.TITLE * Ui.fontScale; maxLines = 2; ellipsize = android.text.TextUtils.TruncateAt.MIDDLE
        }
        root.addView(head)
        val sub = listOfNotNull(intent.getStringExtra(EXTRA_SUB)?.ifEmpty { null }, kindName(), sizeText()).joinToString(" · ")
        root.addView(tv(sub, Type.CAPTION, Ui.DIM).apply { setPadding(dp(20), 0, dp(20), dp(8)) })
        content = FrameLayout(this)
        root.addView(content, LinearLayout.LayoutParams(MATCH, 0, 1f))
        root.addView(View(this).apply { setBackgroundColor(Ui.BORDER) }, LinearLayout.LayoutParams(MATCH, 1))
        root.addView(footer(), LinearLayout.LayoutParams(MATCH, WRAP))
        setContentView(root)
        if (!file.exists()) { message("This file is no longer on the phone. Open it again from Materials."); return }
        show()
    }

    /** Files that have a page view (drawn like the original) besides the reading view. */
    private fun hasPageView() = file.extension.lowercase() in PAGE_VIEW

    /** Reading view (text, large print) instead of the page view; the choice is kept for all files. */
    private var reading: Boolean
        get() = getSharedPreferences("ui", MODE_PRIVATE).getBoolean("viewerReading", false)
        set(v) { getSharedPreferences("ui", MODE_PRIVATE).edit().putBoolean("viewerReading", v).apply() }

    /** This file could not be drawn: the reading view for it, without changing the saved choice. */
    private var fallback = false

    /** Counts the views shown: a read or a drawing asked for by an earlier one is left alone. */
    @Volatile private var generation = 0

    // what has been read, kept while the viewer is open: "Pages" and "Reading" don't read the file again
    private var loadedPages: PageSource? = null
    private var loadedGrids: List<Sheets.Grid>? = null
    private var loadedDoc: OfficeReader.Doc? = null

    private fun show() {
        // a file read in the background can finish after the screen went (rotated, or closed): nothing to show then
        if (isDestroyed || drawer.isShutdown) return
        generation++
        dropDrawings()
        src = null; sheetView = null
        zoom = 1f
        // a big file is held once, not for both views: its pictures would fill the memory
        if (file.length() > BIG_FILE) { if (reading || fallback) { loadedPages = null; loadedGrids = null } else loadedDoc = null }
        val ext = file.extension.lowercase()
        modeBtn?.let { it.visibility = if (hasPageView()) View.VISIBLE else View.GONE; (it as? TextView)?.let { b -> val page = reading || fallback; b.text = if (page) "Pages" else "Reading"; b.contentDescription = if (page) "Page view" else "Reading view" } }
        fitBtn?.visibility = View.GONE
        (fitBtn as? TextView)?.let { it.text = "Fit"; it.contentDescription = "Fit width" }
        when {
            ext == "pdf" -> openInBackground({ PdfPages(file) }, "This PDF can't be shown here (it may be protected or damaged). Try \"Open in…\".")
            ext in IMAGES -> openInBackground({ ImagePages(file) }, "This picture can't be shown here (it may be damaged). Try \"Open in…\".")
            hasPageView() && !reading && !fallback -> showPageView()
            else -> showOffice()
        }
    }

    /** Opens a PDF or a picture on the drawing thread, with the first pages' sizes, then shows it. */
    private fun openInBackground(open: () -> PageSource, error: String) {
        message("Opening…")
        drawer.execute {
            var s: PageSource? = null
            val first = try { open().let { p -> s = p; (0 until minOf(p.count, FIRST_SIZES)).map { p.size(it) } } } catch (t: Throwable) { null }
            runOnUiThread {
                val p = s
                if (isDestroyed || first == null || p == null) p?.close()
                if (!isDestroyed) { if (first == null || p == null) message(error) else showPages(p, first) }
            }
        }
    }

    /** Slides, Word pages and sheets drawn like the original; the reading view is one tap away. */
    private fun showPageView() {
        val ext = file.extension.lowercase()
        val asked = generation
        fun unreadable(said: String) { fallback = true; show(); Toast.makeText(this, said, Toast.LENGTH_LONG).show() }
        if (ext == "xlsx" || ext == "xls") {
            loadedGrids?.let { showGrids(it); return }
            message("Opening…")
            Thread {
                val grids = try { Sheets.read(file) } catch (t: Throwable) { null }
                runOnUiThread {
                    if (isFinishing || isDestroyed) return@runOnUiThread
                    if (!grids.isNullOrEmpty()) loadedGrids = grids
                    if (asked != generation) return@runOnUiThread
                    if (grids.isNullOrEmpty()) unreadable("Shown as values: the sheet view couldn't read this file.")
                    else showGrids(grids)
                }
            }.start()
            return
        }
        loadedPages?.let { showPages(it); return }
        message("Opening…")
        Thread {
            val pages: PageSource? = try {
                when (ext) {
                    "pptx" -> java.util.zip.ZipFile(file).use { DrawnPages(PptxPages.read(it), "Slide") }
                    "ppt" -> DrawnPages(HslfPages.read(file), "Slide")
                    "docx", "doc" -> DrawnPages(WordPages.read(file), "Page")
                    else -> null
                }
            } catch (t: Throwable) { null }
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                if (pages != null && pages.count > 0) loadedPages = pages
                if (asked != generation) return@runOnUiThread
                if (pages == null || pages.count == 0) unreadable("Shown as text: the page view couldn't read this file.")
                else showPages(pages)
            }
        }.start()
    }

    override fun onDestroy() {
        generation++
        dropDrawings()
        val s = loadedPages
        loadedPages = null; src = null
        // on the drawing thread, after the page it may be drawing right now
        if (!drawer.isShutdown) {
            drawer.execute { try { s?.close() } catch (_: Exception) { }; Draw.forgetPictures() }
            drawer.shutdown()
        }
        super.onDestroy()
    }

    private fun kindName() = when (file.extension.lowercase()) {
        "pdf" -> "PDF"
        "jpg", "jpeg" -> "JPEG picture"; "png" -> "PNG picture"
        "doc" -> "Word 97–2003"; "docx" -> "Word"
        "xls" -> "Excel 97–2003"; "xlsx" -> "Excel"
        "ppt" -> "PowerPoint 97–2003"; "pptx" -> "PowerPoint"
        else -> file.extension.uppercase()
    }

    private fun sizeText(): String? = file.length().takeIf { it > 0 }?.let { b ->
        if (b < 1024 * 1024) "${maxOf(1, b / 1024)} KB" else "%.1f MB".format(b / 1048576.0)
    }

    private fun message(t: String) {
        content.removeAllViews()
        content.addView(tv(t, Type.BODY, Ui.DIM).apply { setPadding(dp(20), dp(20), dp(20), dp(20)) })
    }

    // ------------------------------------------------------------ footer: Share, Open in…

    private var fitBtn: View? = null
    private var modeBtn: View? = null

    private fun footer(): View {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER
            setPadding(dp(8), dp(4), dp(8), dp(4)); setBackgroundColor(Ui.BAR)
        }
        // the icon above a short one-line label, each item in an equal share of the bar; at a large text size the
        // label shrinks a little instead of breaking inside a word ("Read / ing / view")
        fun item(icon: Int, label: String, onTap: () -> Unit) = iconText(icon, label, Type.LABEL, Ui.CYAN, true).apply {
            val d = compoundDrawablesRelative[0]
            setCompoundDrawablesRelative(null, d, null, null); compoundDrawablePadding = dp(2)
            gravity = Gravity.CENTER; setPadding(dp(4), dp(4), dp(4), dp(4))
            maxLines = 1; isSingleLine = true
            // after isSingleLine, which sets the height in lines and would undo it
            minHeight = dp(Ui.touch(48))
            androidx.core.widget.TextViewCompat.setAutoSizeTextTypeUniformWithConfiguration(this,
                10, (Type.LABEL * Ui.fontScale).toInt().coerceAtLeast(11), 1, android.util.TypedValue.COMPLEX_UNIT_SP)
            background = rippleBg(Ui.BAR, 0, this@ViewerActivity, Radius.MD); isClickable = true
            setOnClickListener { onTap() }
        }.also { row.addView(it, LinearLayout.LayoutParams(0, WRAP, 1f).apply { marginStart = dp(2); marginEnd = dp(2) }) }
        fitBtn = item(R.drawable.ic_fit_width, "Fit") { val sv = sheetView; if (sv != null && sv.isAttachedToWindow) sv.reset() else { zoom = 1f; layoutPages() } }.apply { visibility = View.GONE }
        // page view (as designed) or reading view (text, follows the app's text size)
        modeBtn = item(R.drawable.ic_file_doc, "Reading") { if (fallback) { fallback = false; reading = false } else reading = !reading; show() }.apply { visibility = View.GONE }
        item(R.drawable.ic_share, "Share") {
            val uri = androidx.core.content.FileProvider.getUriForFile(this, "$packageName.files", file)
            try {
                startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType(mime()).putExtra(Intent.EXTRA_STREAM, uri)
                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION), "Share ${file.name}"))
            } catch (_: Exception) { Toast.makeText(this, "Nothing on this phone can share it.", Toast.LENGTH_SHORT).show() }
        }
        item(R.drawable.ic_open_new, "Open in…") {
            val uri = androidx.core.content.FileProvider.getUriForFile(this, "$packageName.files", file)
            try {
                startActivity(Intent.createChooser(Intent(Intent.ACTION_VIEW).setDataAndType(uri, mime()).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION), "Open ${file.name} in…"))
            } catch (_: Exception) { Toast.makeText(this, "No other app on this phone opens ${file.extension.uppercase()} files.", Toast.LENGTH_LONG).show() }
        }
        return row
    }

    private fun mime() = intent.getStringExtra(EXTRA_MIME)?.ifEmpty { null }
        ?: android.webkit.MimeTypeMap.getSingleton().getMimeTypeFromExtension(file.extension.lowercase()) ?: "*/*"

    // ------------------------------------------------------------ pages: PDF, slides, Word pages

    private var zoom = 1f
    private val pages = ArrayList<ImageView>()
    private lateinit var pageCol: LinearLayout
    private lateinit var vScroll: ScrollView
    private lateinit var pageLabel: TextView
    private var src: PageSource? = null
    internal val drawer: java.util.concurrent.ExecutorService = java.util.concurrent.Executors.newSingleThreadExecutor()

    /** Each page's size in points; the ones not read yet are taken to be like page 1. */
    private val sizes = ArrayList<Pair<Float, Float>>()
    private var pageWidth = 0

    /** A page's drawing, asked for or on screen; kept as the tag of its view. */
    private class Drawing(val source: PageSource, val page: Int, val width: Int, val height: Int, val view: ImageView, var inView: Boolean)
    /** The pages that have a [Drawing] (main thread only). */
    private val drawn = HashSet<Int>()
    /** Drawings not started yet, shared with the drawing thread: guarded by itself. */
    private val pending = ArrayList<Drawing>()

    /** The most pixels in one page's bitmap; Android closes an app that draws one over 100 MB. */
    private val maxPixels by lazy { if ((getSystemService(ACTIVITY_SERVICE) as android.app.ActivityManager).memoryClass >= 256) 16_000_000 else 12_000_000 }

    /** Pages one under the other, drawn as they come into view (in the background), pinch to zoom. */
    internal fun showPages(s: PageSource, first: List<Pair<Float, Float>> = emptyList()) {
        dropDrawings()
        src = s; loadedPages = s
        sizes.clear()
        for (i in 0 until s.count) sizes.add(first.getOrNull(i) ?: if (s.slowSizes) first.first() else s.size(i))
        pageWidth = 0
        content.removeAllViews(); pages.clear()
        pageCol = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL; setPadding(0, dp(8), 0, dp(8)) }
        for (i in 0 until s.count) pageCol.addView(ImageView(this).apply {
            setBackgroundColor(Color.WHITE); scaleType = ImageView.ScaleType.FIT_XY
            contentDescription = "${s.unit} ${i + 1} of ${s.count}"
            elevation = dp(1).toFloat()
        }.also { pages.add(it) })
        val hScroll = HorizontalScrollView(this).apply { isFillViewport = true; addView(pageCol) }
        vScroll = ScrollView(this).apply { addView(hScroll) }
        content.addView(vScroll, FrameLayout.LayoutParams(MATCH, MATCH))
        pageLabel = tv("", Type.CAPTION, Color.WHITE, true).apply {
            setPadding(dp(12), dp(6), dp(12), dp(6))
            background = roundBg(0xD017212C.toInt(), 0xD017212C.toInt(), this@ViewerActivity, Radius.PILL)
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        content.addView(pageLabel, FrameLayout.LayoutParams(WRAP, WRAP, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL).apply { bottomMargin = dp(12) })
        vScroll.setOnScrollChangeListener { _, _, _, _, _ -> renderVisible() }
        // pinch to zoom: the pages are drawn again at the new size when the pinch ends
        val pinch = ScaleGestureDetector(this, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
            override fun onScale(d: ScaleGestureDetector): Boolean { zoom = (zoom * d.scaleFactor).coerceIn(1f, 4f); return true }
            override fun onScaleEnd(d: ScaleGestureDetector) { layoutPages() }
        })
        vScroll.setOnTouchListener { _, ev -> pinch.onTouchEvent(ev); false }
        hScroll.setOnTouchListener { _, ev -> pinch.onTouchEvent(ev); false }
        content.post { layoutPages() }
        if (s.slowSizes && first.size < s.count) readSizes(s, first.size, ArrayList(first), generation)
    }

    /** The other pages' sizes, a few at a time so drawings get their turn in between; put in place all at once. */
    private fun readSizes(s: PageSource, from: Int, found: ArrayList<Pair<Float, Float>>, asked: Int) {
        try {
            drawer.execute {
                if (asked != generation) return@execute
                val end = minOf(from + 16, s.count)
                // a page that can't be measured keeps page 1's size
                for (i in from until end) found.add(try { s.size(i) } catch (_: Exception) { found[0] })
                if (end < s.count) readSizes(s, end, found, asked) else runOnUiThread { if (asked == generation && !isDestroyed) applySizes(found) }
            }
        } catch (_: java.util.concurrent.RejectedExecutionException) { /* the screen has gone */ }
    }

    /** Corrects the pages that are not the size assumed, keeping what the reader looks at where it is. */
    private fun applySizes(found: List<Pair<Float, Float>>) {
        val changed = found.indices.filter { found[it] != sizes[it] }
        if (changed.isEmpty()) return
        for (i in changed) sizes[i] = found[i]
        if (pageWidth == 0) return   // not laid out yet
        val anchor = firstPageBelow(vScroll.scrollY).coerceAtMost(pages.size - 1)
        val offset = vScroll.scrollY - pages[anchor].top
        for (i in changed) pages[i].layoutParams = pageParams(i)
        val col = pageCol
        col.viewTreeObserver.addOnPreDrawListener(object : android.view.ViewTreeObserver.OnPreDrawListener {
            override fun onPreDraw(): Boolean {
                col.viewTreeObserver.removeOnPreDrawListener(this)
                for (i in changed) drop(i)   // drawn for the old shape: again, now the pages have their new one
                vScroll.scrollTo(vScroll.scrollX, pages[anchor].top + offset)
                renderVisible()
                return true
            }
        })
    }

    private fun pageParams(i: Int): LinearLayout.LayoutParams {
        val (pw, ph) = sizes[i]
        return LinearLayout.LayoutParams(pageWidth, (pageWidth * ph / pw).toInt().coerceAtLeast(1)).apply { topMargin = if (i > 0) dp(8) else 0; leftMargin = dp(8); rightMargin = dp(8) }
    }

    /** Sizes every page placeholder for the width and zoom, then draws the ones in view. */
    private fun layoutPages() {
        if (src == null) return
        pageWidth = ((content.width - dp(16)) * zoom).toInt().coerceAtLeast(dp(100))
        dropDrawings()
        for (i in pages.indices) pages[i].layoutParams = pageParams(i)
        // only when zoomed in: otherwise it is gone and the other buttons share the bar evenly
        fitBtn?.visibility = if (zoom > 1.01f) View.VISIBLE else View.GONE
        pageCol.requestLayout()
        vScroll.post { renderVisible() }
    }

    /** The first page that ends below [y] (pages are one under the other, so a binary search). */
    private fun firstPageBelow(y: Int): Int {
        var lo = 0; var hi = pages.size
        while (lo < hi) { val m = (lo + hi) / 2; if (pages[m].bottom > y) hi = m else lo = m + 1 }
        return lo
    }

    /** Takes back page [i]'s drawing: not started if it still waits, and its bitmap freed. */
    private fun drop(i: Int) {
        val d = pages.getOrNull(i)?.tag as? Drawing ?: return
        synchronized(pending) { pending.remove(d) }
        d.view.setImageBitmap(null); d.view.tag = null
        drawn.remove(i)
    }

    private fun dropDrawings() { for (i in drawn.toList()) drop(i); drawn.clear(); synchronized(pending) { pending.clear() } }

    /** Draws the pages on screen (and near it), and frees the rest, so a long file stays light. */
    internal fun renderVisible() {
        val s = src ?: return
        if (drawer.isShutdown || pages.isEmpty()) return   // the screen has gone
        val top = vScroll.scrollY; val bottom = top + vScroll.height
        val label = firstPageBelow(top + dp(40))
        pageLabel.text = "${s.unit} ${(if (label < pages.size) label else 0) + 1} of ${s.count}"
        if (pages[0].width == 0) return   // not laid out yet
        val near = ArrayList<Int>()
        var i = firstPageBelow(top - vScroll.height - 1)
        while (i < pages.size && pages[i].top <= bottom + vScroll.height) near.add(i++)
        for (j in drawn.toList()) if (j < near.firstOrNull() ?: 0 || j > near.lastOrNull() ?: -1) drop(j)
        // pages in view first, then their neighbours while there is room for them
        fun inView(p: Int) = pages[p].bottom > top && pages[p].top < bottom
        val budget = maxPixels * 5L / 2
        var held = 0L
        for (p in near.sortedBy { if (inView(it)) 0 else 1 }) {
            val iv = pages[p]
            val w = iv.width; val h = iv.height.coerceAtLeast(1)
            val scale = minOf(1.0, Math.sqrt(maxPixels.toDouble() / (w.toDouble() * h)), 8192.0 / maxOf(w, h))
            val bw = (w * scale).toInt().coerceAtLeast(1); val bh = (h * scale).toInt().coerceAtLeast(1)
            val seen = inView(p)
            if (!seen && held + bw.toLong() * bh > budget) { drop(p); continue }
            held += bw.toLong() * bh
            val old = iv.tag as? Drawing
            if (old != null) {
                if (old.width == bw && old.height == bh) { synchronized(pending) { old.inView = seen }; continue }
                drop(p)   // drawn for the size before a zoom
            }
            val d = Drawing(s, p, bw, bh, iv, seen)
            iv.tag = d; drawn.add(p)
            synchronized(pending) { pending.add(d) }
            drawer.execute { drawNext() }
        }
    }

    /** One waiting drawing, a page in view before a neighbour; pages scrolled past were taken off the list. */
    private fun drawNext() {
        val d = synchronized(pending) {
            if (pending.isEmpty()) return
            pending.removeAt(pending.indexOfFirst { it.inView }.coerceAtLeast(0))
        }
        val bmp = try { Bitmap.createBitmap(d.width, d.height, Bitmap.Config.ARGB_8888).also { b -> b.eraseColor(Color.WHITE); d.source.draw(d.page, b) } } catch (t: Throwable) { null }
        runOnUiThread { if (d.view.tag === d && bmp != null) d.view.setImageBitmap(bmp) }
    }

    // ------------------------------------------------------------ Word, Excel, PowerPoint

    private fun showOffice() {
        fun display(doc: OfficeReader.Doc) = if (doc.sheets.isNotEmpty()) showSheets(doc.sheets) else showBlocks(doc)
        loadedDoc?.let { display(it); return }
        val asked = generation
        message("Opening…")
        Thread {
            val doc = try { OfficeReader.read(file) } catch (t: Throwable) {
                runOnUiThread { if (!isDestroyed && asked == generation) message("This file can't be shown here (${t.javaClass.simpleName}). Try \"Open in…\" to use another app.") }
                return@Thread
            }
            runOnUiThread { if (!isFinishing && !isDestroyed) { loadedDoc = doc; if (asked == generation) display(doc) } }
        }.start()
    }

    private fun note(col: LinearLayout, t: String) = col.addView(tv(t, Type.CAPTION, if (Ui.dark) 0xFFFFE3A3.toInt() else 0xFF5A4300.toInt()).apply {
        setPadding(dp(12), dp(8), dp(12), dp(8))
        background = roundBg(if (Ui.dark) 0x33EFC878 else 0xFFFFF4D6.toInt(), 0, this@ViewerActivity, Radius.SM)
    }, LinearLayout.LayoutParams(MATCH, WRAP).apply { bottomMargin = dp(8) })

    private fun showBlocks(doc: OfficeReader.Doc) {
        content.removeAllViews()
        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(20), dp(8), dp(20), dp(24)) }
        note(col, "Reading view: the text and pictures in large print, not the layout. " +
            if (hasPageView()) "\"Pages\" below shows it as designed." else "\"Open in…\" shows it as designed.")
        if (doc.blocks.isEmpty()) col.addView(tv(doc.note.ifEmpty { "This file has no text to show." }, Type.BODY, Ui.DIM))
        content.addView(ScrollView(this).apply { addView(col) }, FrameLayout.LayoutParams(MATCH, MATCH))
        // added a slice at a time, so the first screen shows at once and scrolling never waits
        val jobs = ArrayDeque<() -> Unit>()
        for (b in doc.blocks) {
            fun add(v: View) = col.addView(v, LinearLayout.LayoutParams(MATCH, WRAP))
            if (b is OfficeReader.Block.Table && b.rows.size > LARGE_TABLE) largeTable(b.rows, jobs, ::add)
            else jobs.add { add(blockView(b)) }
        }
        val asked = generation
        fun slice() {
            if (asked != generation || isDestroyed) return
            var n = 0
            while (n++ < SLICE && jobs.isNotEmpty()) jobs.removeFirst()()
            if (jobs.isNotEmpty()) col.post { slice() }
        }
        slice()
    }

    private fun blockView(b: OfficeReader.Block): View = when (b) {
        is OfficeReader.Block.Slide -> tv("Slide ${b.number}" + (if (b.title.isNotEmpty()) "\n${b.title}" else ""), Type.TITLE, Ui.TEXT, true).apply {
            setPadding(0, dp(if (b.number == 1) 4 else 28), 0, dp(4))
            if (android.os.Build.VERSION.SDK_INT >= 28) isAccessibilityHeading = true
        }
        is OfficeReader.Block.Heading -> tv(b.text, if (b.level <= 1) Type.TITLE else Type.BODY_L, Ui.TEXT, true).apply {
            setPadding(0, dp(16), 0, dp(4)); if (android.os.Build.VERSION.SDK_INT >= 28) isAccessibilityHeading = true
        }
        is OfficeReader.Block.Para -> tv(styled(b), Type.BODY, Ui.TEXT).apply { setPadding(0, dp(6), 0, 0); setTextIsSelectable(true); setLineSpacing(0f, 1.15f) }
        is OfficeReader.Block.Bullet -> tv("•  " + b.text, Type.BODY, Ui.TEXT).apply {
            setPadding(dp(16 * b.level), dp(4), 0, 0); setTextIsSelectable(true)
            text = SpannableString(text).apply { setSpan(android.text.style.LeadingMarginSpan.Standard(0, dp(14)), 0, length, Spanned.SPAN_INCLUSIVE_EXCLUSIVE) }
        }
        is OfficeReader.Block.Table -> HorizontalScrollView(this).apply { addView(grid(b.rows)); setPadding(0, dp(8), 0, dp(4)) }
        is OfficeReader.Block.Picture -> picture(b.bytes)
    }

    private fun styled(b: OfficeReader.Block.Para): CharSequence {
        if (b.bold.isEmpty() && b.italic.isEmpty()) return b.text
        val s = SpannableString(b.text)
        fun span(r: IntRange, style: Int) { if (r.first >= 0 && r.last < s.length) s.setSpan(StyleSpan(style), r.first, r.last + 1, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE) }
        b.bold.forEach { span(it, Typeface.BOLD) }; b.italic.forEach { span(it, Typeface.ITALIC) }
        return s
    }

    /** A picture at the column's width; one Android cannot decode (an old Windows drawing) is left out with a note. */
    private fun picture(bytes: ByteArray): View {
        val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, o)
        fun unshown() = tv("(a picture this view can't show)", Type.CAPTION, Ui.DIM)
        if (o.outWidth <= 0) return unshown().apply { setPadding(0, dp(6), 0, 0) }
        var sample = 1
        while (o.outWidth / sample > 1600) sample *= 2
        val view = ImageView(this).apply {
            // holds the picture's shape until it is decoded, so nothing below it moves
            setImageDrawable(android.graphics.drawable.GradientDrawable().apply { setSize(maxOf(1, o.outWidth / sample), maxOf(1, o.outHeight / sample)) })
            adjustViewBounds = true; scaleType = ImageView.ScaleType.FIT_START
            setPadding(0, dp(8), 0, dp(8)); contentDescription = "Picture"
        }
        val asked = generation
        drawer.execute {
            if (asked != generation) return@execute
            val bmp = try { BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply { inSampleSize = sample }) } catch (t: OutOfMemoryError) { null }
            runOnUiThread {
                if (bmp != null) view.setImageBitmap(bmp)
                else (view.parent as? ViewGroup)?.let { p -> val at = p.indexOfChild(view); p.removeViewAt(at); p.addView(unshown(), at, view.layoutParams) }
            }
        }
        return view
    }

    // ------------------------------------------------------------ sheets

    private var sheetView: SheetView? = null

    /** Sheets drawn as a spreadsheet (formatting, merges, frozen panes), one tab per sheet. */
    private fun showGrids(grids: List<Sheets.Grid>) {
        content.removeAllViews()
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val holder = FrameLayout(this)
        box.addView(holder, LinearLayout.LayoutParams(MATCH, 0, 1f))
        fun show(i: Int) {
            holder.removeAllViews()
            val g = grids[i]
            if (g.rows == 0 || g.cols == 0) { sheetView = null; holder.addView(tv("This sheet is empty.", Type.BODY, Ui.DIM).apply { setPadding(dp(20), dp(16), 0, 0) }); return }
            sheetView = SheetView(this, g).also { holder.addView(it, FrameLayout.LayoutParams(MATCH, MATCH)) }
            fitBtn?.visibility = View.VISIBLE
            (fitBtn as? TextView)?.let { it.text = "To A1"; it.contentDescription = "Back to cell A1" }
        }
        if (grids.size > 1) {
            val tabs = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; setPadding(dp(8), dp(6), dp(8), dp(6)) }
            fun draw(sel: Int) {
                tabs.removeAllViews()
                grids.forEachIndexed { i, g -> tabs.addView(chip(g.name, i == sel, size = Type.LABEL, padH = 14) { draw(i); show(i) }.apply {
                    isSelected = i == sel; contentDescription = "Sheet ${g.name}"
                }, LinearLayout.LayoutParams(WRAP, WRAP).apply { if (i > 0) leftMargin = dp(6) }) }
            }
            draw(0)
            box.addView(View(this).apply { setBackgroundColor(Ui.BORDER) }, LinearLayout.LayoutParams(MATCH, 1))
            box.addView(HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false; addView(tabs) }, LinearLayout.LayoutParams(MATCH, WRAP))
        }
        content.addView(box, FrameLayout.LayoutParams(MATCH, MATCH))
        show(0)
    }

    private fun showSheets(sheets: List<OfficeReader.Sheet>) {
        content.removeAllViews()
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val holder = FrameLayout(this)
        box.addView(LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; setPadding(dp(12), dp(4), dp(12), 0)
            note(this, "Reading view: values as last saved. \"Pages\" below shows the formatting; charts and macros need \"Open in…\".")
        })
        box.addView(holder, LinearLayout.LayoutParams(MATCH, 0, 1f))
        fun show(i: Int) {
            holder.removeAllViews()
            val s = sheets[i]
            holder.addView(if (s.rows.isEmpty()) tv("This sheet is empty.", Type.BODY, Ui.DIM).apply { setPadding(dp(20), dp(16), 0, 0) }
                else sheetList(s.rows),
                FrameLayout.LayoutParams(MATCH, MATCH))
        }
        // one tab per sheet, as wide as its name; the row scrolls when they don't fit
        if (sheets.size > 1) {
            val tabs = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; setPadding(dp(8), dp(4), dp(8), dp(6)) }
            fun draw(sel: Int) {
                tabs.removeAllViews()
                sheets.forEachIndexed { i, s -> tabs.addView(chip(s.name, i == sel, size = Type.LABEL, padH = 14) { draw(i); show(i) }.apply {
                    isSelected = i == sel; contentDescription = "Sheet ${s.name}"
                }, LinearLayout.LayoutParams(WRAP, WRAP).apply { if (i > 0) leftMargin = dp(6) }) }
            }
            draw(0)
            box.addView(HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false; addView(tabs) }, LinearLayout.LayoutParams(MATCH, WRAP))
        }
        content.addView(box, FrameLayout.LayoutParams(MATCH, MATCH))
        show(0)
    }

    private fun cell(text: String, head: Boolean, numeric: Boolean) = tv(text, Type.LABEL, if (head) Ui.DIM else Ui.TEXT, head).apply {
        setPadding(dp(8), dp(6), dp(8), dp(6)); maxWidth = dp(260); maxLines = 4; ellipsize = android.text.TextUtils.TruncateAt.END
        gravity = if (numeric) Gravity.END else Gravity.START
        background = roundBg(if (head) Ui.BAR else Ui.RAISED, Ui.BORDER, this@ViewerActivity, 0)
    }

    private fun numeric(v: String) = v.isNotEmpty() && v.replace(",", "").toDoubleOrNull() != null

    /** A small table of a Word document; its first row is the header. */
    private fun grid(rows: List<List<String>>): View {
        val t = android.widget.TableLayout(this).apply { setPadding(dp(8), dp(4), dp(8), dp(8)) }
        val width = rows.maxOfOrNull { it.size } ?: 0
        rows.forEachIndexed { i, r ->
            t.addView(android.widget.TableRow(this).apply {
                for (c in 0 until width) { val v = r.getOrNull(c).orEmpty(); addView(cell(v, i == 0, numeric(v))) }
            })
        }
        return t
    }

    /** Each column as wide as its widest cell needs (up to a cell's limit), measured once without building any. */
    private fun columnWidths(rows: List<List<String>>, width: Int, header: Boolean): IntArray {
        val plain = cell("", false, false).paint
        val bold = cell("", true, false).paint
        val out = IntArray(width)
        fun take(c: Int, v: String, paint: android.text.TextPaint) {
            if (out[c] >= dp(260)) return
            val w = kotlin.math.ceil(android.text.Layout.getDesiredWidth(v, paint)).toInt() + 2 * dp(8)
            if (w > out[c]) out[c] = minOf(w, dp(260))
        }
        rows.forEachIndexed { i, r -> for (c in r.indices) take(c, r[c], if (header && i == 0) bold else plain) }
        return out
    }

    /** One row of cells in fixed [widths], laid out as a table's row is; [old] is filled again when given. */
    private fun row(old: View?, widths: IntArray, text: (Int) -> String, head: (Int) -> Boolean, gravity: (Int, String) -> Int): LinearLayout {
        val r = old as? LinearLayout ?: LinearLayout(this).apply {
            for (c in widths.indices) addView(cell("", head(c), false), LinearLayout.LayoutParams(widths[c], WRAP))
        }
        for (c in widths.indices) (r.getChildAt(c) as TextView).let { val v = text(c); it.text = v; it.gravity = gravity(c, v) }
        return r
    }

    private fun side(v: String) = if (numeric(v)) Gravity.END else Gravity.START

    /** A sheet with its A B C… and 1 2 3… headers: only the rows in view are built, so a long sheet opens at once. */
    private fun sheetList(rows: List<List<String>>): View {
        val width = rows.maxOfOrNull { it.size } ?: 0
        val cells = columnWidths(rows, width, header = false)
        // the header row is bold too: a column is at least as wide as its letters; the first column holds the row numbers
        val bold = cell("", true, false).paint
        fun need(v: String) = minOf(dp(260), kotlin.math.ceil(android.text.Layout.getDesiredWidth(v, bold)).toInt() + 2 * dp(8))
        val widths = IntArray(width + 1) { c -> if (c == 0) need("${rows.size}") else maxOf(cells[c - 1], need(colName(c - 1))) }
        val list = android.widget.ListView(this).apply {
            setPadding(dp(8), dp(4), dp(8), dp(8)); clipToPadding = false
            divider = null; dividerHeight = 0; selector = android.graphics.drawable.ColorDrawable(0)
            adapter = object : android.widget.BaseAdapter() {
                override fun getCount() = rows.size + 1
                override fun getItem(i: Int) = i
                override fun getItemId(i: Int) = i.toLong()
                override fun getViewTypeCount() = 2
                override fun getItemViewType(i: Int) = if (i == 0) 0 else 1
                override fun getView(i: Int, old: View?, parent: ViewGroup): View =
                    if (i == 0) row(old, widths, { c -> if (c == 0) "" else colName(c - 1) }, { true }, { c, _ -> if (c == 0) Gravity.START else Gravity.CENTER })
                    else row(old, widths, { c -> if (c == 0) "$i" else rows[i - 1].getOrNull(c - 1).orEmpty() }, { c -> c == 0 }, { c, v -> if (c == 0) Gravity.END else side(v) })
            }
        }
        return HorizontalScrollView(this).apply { addView(list, ViewGroup.LayoutParams(widths.sum() + 2 * dp(8), MATCH)) }
    }

    /** A very large Word table: the same fixed columns, its rows added a few at a time with the rest of the document. */
    private fun largeTable(rows: List<List<String>>, jobs: ArrayDeque<() -> Unit>, add: (View) -> Unit) {
        val width = rows.maxOfOrNull { it.size } ?: 0
        lateinit var body: LinearLayout
        lateinit var widths: IntArray
        jobs.add {
            widths = columnWidths(rows, width, header = true)
            body = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(8), dp(4), dp(8), dp(8)) }
            add(HorizontalScrollView(this).apply { addView(body); setPadding(0, dp(8), 0, dp(4)) })
        }
        for (from in rows.indices step 5) jobs.add {
            for (i in from until minOf(from + 5, rows.size))
                body.addView(row(null, widths, { c -> rows[i].getOrNull(c).orEmpty() }, { i == 0 }, { _, v -> side(v) }))
        }
    }

    private fun colName(i: Int): String { var n = i + 1; val sb = StringBuilder(); while (n > 0) { sb.insert(0, ('A' + (n - 1) % 26)); n = (n - 1) / 26 }; return sb.toString() }
}
