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
        head.findViewWithTag<TextView>("headerTitle")?.apply { textSize = Type.TITLE * Ui.fontScale; maxLines = 2; ellipsize = android.text.TextUtils.TruncateAt.MIDDLE }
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

    private fun show() {
        // a file read in the background can finish after the screen went (rotated, or closed): nothing to show then
        if (isDestroyed || drawer.isShutdown) return
        drawer.execute { }   // nothing pending from the other view
        try { src?.close() } catch (_: Exception) { }
        src = null; sheetView = null
        zoom = 1f
        val ext = file.extension.lowercase()
        modeBtn?.let { it.visibility = if (hasPageView()) View.VISIBLE else View.GONE; (it as? TextView)?.let { b -> val page = reading || fallback; b.text = if (page) "Pages" else "Reading"; b.contentDescription = if (page) "Page view" else "Reading view" } }
        fitBtn?.visibility = View.GONE
        (fitBtn as? TextView)?.let { it.text = "Fit"; it.contentDescription = "Fit width" }
        when {
            ext == "pdf" -> showPdf()
            ext in IMAGES -> showImage()
            hasPageView() && !reading && !fallback -> showPageView()
            else -> showOffice()
        }
    }

    /** Slides, Word pages and sheets drawn like the original; the reading view is one tap away. */
    private fun showPageView() {
        message("Opening…")
        val ext = file.extension.lowercase()
        if (ext == "xlsx" || ext == "xls") {
            Thread {
                val grids = try { Sheets.read(file) } catch (t: Throwable) { null }
                runOnUiThread {
                    if (isFinishing || isDestroyed) return@runOnUiThread
                    if (grids.isNullOrEmpty()) { fallback = true; show(); Toast.makeText(this, "Shown as values: the sheet view couldn't read this file.", Toast.LENGTH_LONG).show() }
                    else showGrids(grids)
                }
            }.start()
            return
        }
        Thread {
            val pages: PageSource? = try {
                when (file.extension.lowercase()) {
                    "pptx" -> java.util.zip.ZipFile(file).use { DrawnPages(PptxPages.read(it), "Slide") }
                    "ppt" -> DrawnPages(HslfPages.read(file), "Slide")
                    "docx", "doc" -> DrawnPages(WordPages.read(file), "Page")
                    else -> null
                }
            } catch (t: Throwable) { null }
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                if (pages == null || pages.count == 0) { fallback = true; show(); Toast.makeText(this, "Shown as text: the page view couldn't read this file.", Toast.LENGTH_LONG).show() }
                else showPages(pages)
            }
        }.start()
    }

    override fun onDestroy() {
        drawer.shutdownNow()
        try { src?.close() } catch (_: Exception) { }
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
    private val drawer = java.util.concurrent.Executors.newSingleThreadExecutor()

    private fun showImage() {
        val s = try { ImagePages(file) } catch (e: Exception) {
            message("This picture can't be shown here (it may be damaged). Try \"Open in…\".")
            return
        }
        showPages(s)
    }

    private fun showPdf() {
        val s = try { PdfPages(file) } catch (e: Exception) {
            message("This PDF can't be shown here (it may be protected or damaged). Try \"Open in…\".")
            return
        }
        showPages(s)
    }

    /** Pages one under the other, drawn as they come into view (in the background), pinch to zoom. */
    private fun showPages(s: PageSource) {
        src = s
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
    }

    /** Sizes every page placeholder for the width and zoom, then draws the ones in view. */
    private fun layoutPages() {
        val s = src ?: return
        val w = ((content.width - dp(16)) * zoom).toInt().coerceAtLeast(dp(100))
        for (i in 0 until s.count) {
            val (pw, ph) = s.size(i)
            pages[i].layoutParams = LinearLayout.LayoutParams(w, (w * ph / pw).toInt().coerceAtLeast(1)).apply { topMargin = if (i > 0) dp(8) else 0; leftMargin = dp(8); rightMargin = dp(8) }
            pages[i].setImageBitmap(null); pages[i].tag = null
        }
        // only when zoomed in: otherwise it is gone and the other buttons share the bar evenly
        fitBtn?.visibility = if (zoom > 1.01f) View.VISIBLE else View.GONE
        pageCol.requestLayout()
        vScroll.post { renderVisible() }
    }

    /** Draws the pages on screen (and one either side), and frees the rest, so a long file stays light. */
    private fun renderVisible() {
        val s = src ?: return
        if (drawer.isShutdown) return   // the screen has gone
        val top = vScroll.scrollY; val bottom = top + vScroll.height
        var first = -1
        for ((i, iv) in pages.withIndex()) {
            val near = iv.bottom >= top - vScroll.height && iv.top <= bottom + vScroll.height
            if (first < 0 && iv.bottom > top + dp(40)) first = i
            if (near && iv.tag == null && iv.width > 0) {
                val w = iv.width; val h = iv.height.coerceAtLeast(1)
                iv.tag = w
                drawer.execute {
                    val bmp = try { Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).also { b -> b.eraseColor(Color.WHITE); s.draw(i, b) } } catch (t: Throwable) { null }
                    runOnUiThread { if (iv.tag == w && bmp != null) iv.setImageBitmap(bmp) }
                }
            } else if (!near && iv.tag != null) { iv.setImageBitmap(null); iv.tag = null }
        }
        pageLabel.text = "${s.unit} ${(first.coerceAtLeast(0)) + 1} of ${s.count}"
    }

    // ------------------------------------------------------------ Word, Excel, PowerPoint

    private fun showOffice() {
        message("Opening…")
        Thread {
            val doc = try { OfficeReader.read(file) } catch (t: Throwable) {
                runOnUiThread { if (!isDestroyed) message("This file can't be shown here (${t.javaClass.simpleName}). Try \"Open in…\" to use another app.") }
                return@Thread
            }
            runOnUiThread { if (!isFinishing && !isDestroyed) { if (doc.sheets.isNotEmpty()) showSheets(doc.sheets) else showBlocks(doc) } }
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
        for (b in doc.blocks) col.addView(when (b) {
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
            is OfficeReader.Block.Table -> HorizontalScrollView(this).apply { addView(grid(b.rows, header = true)); setPadding(0, dp(8), 0, dp(4)) }
            is OfficeReader.Block.Picture -> picture(b.bytes)
        }, LinearLayout.LayoutParams(MATCH, WRAP))
        content.addView(ScrollView(this).apply { addView(col) }, FrameLayout.LayoutParams(MATCH, MATCH))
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
        if (o.outWidth <= 0) return tv("(a picture this view can't show)", Type.CAPTION, Ui.DIM).apply { setPadding(0, dp(6), 0, 0) }
        var sample = 1
        while (o.outWidth / sample > 1600) sample *= 2
        val bmp = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply { inSampleSize = sample })
            ?: return tv("(a picture this view can't show)", Type.CAPTION, Ui.DIM)
        return ImageView(this).apply {
            setImageBitmap(bmp); adjustViewBounds = true; scaleType = ImageView.ScaleType.FIT_START
            setPadding(0, dp(8), 0, dp(8)); contentDescription = "Picture"
        }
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
                else ScrollView(this).apply { addView(HorizontalScrollView(this@ViewerActivity).apply { addView(grid(s.rows, header = false, letters = true)) }) },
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

    /** A grid of cells; [letters] adds the A B C… and 1 2 3… headers of a sheet. */
    private fun grid(rows: List<List<String>>, header: Boolean, letters: Boolean = false): View {
        val t = android.widget.TableLayout(this).apply { setPadding(dp(8), dp(4), dp(8), dp(8)) }
        val width = rows.maxOfOrNull { it.size } ?: 0
        fun cell(text: String, head: Boolean, numeric: Boolean) = tv(text, Type.LABEL, if (head) Ui.DIM else Ui.TEXT, head).apply {
            setPadding(dp(8), dp(6), dp(8), dp(6)); maxWidth = dp(260); maxLines = 4; ellipsize = android.text.TextUtils.TruncateAt.END
            gravity = if (numeric) Gravity.END else Gravity.START
            background = roundBg(if (head) Ui.BAR else Ui.RAISED, Ui.BORDER, this@ViewerActivity, 0)
        }
        if (letters) t.addView(android.widget.TableRow(this).apply {
            addView(cell("", true, false))
            for (c in 0 until width) addView(cell(colName(c), true, false).apply { gravity = Gravity.CENTER })
        })
        rows.forEachIndexed { i, r ->
            t.addView(android.widget.TableRow(this).apply {
                if (letters) addView(cell("${i + 1}", true, true))
                for (c in 0 until width) {
                    val v = r.getOrNull(c).orEmpty()
                    addView(cell(v, header && i == 0, v.isNotEmpty() && v.replace(",", "").toDoubleOrNull() != null))
                }
            })
        }
        return t
    }

    private fun colName(i: Int): String { var n = i + 1; val sb = StringBuilder(); while (n > 0) { sb.insert(0, ('A' + (n - 1) % 26)); n = (n - 1) / 26 }; return sb.toString() }
}
