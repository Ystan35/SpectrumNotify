package my.spectrum.notify

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.pdf.PdfRenderer
import android.os.ParcelFileDescriptor
import android.text.Layout
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.StaticLayout
import android.text.TextPaint
import android.text.style.AbsoluteSizeSpan
import android.text.style.AlignmentSpan
import android.text.style.ForegroundColorSpan
import android.text.style.LeadingMarginSpan
import android.text.style.StrikethroughSpan
import android.text.style.StyleSpan
import android.text.style.TypefaceSpan
import android.text.style.UnderlineSpan
import java.io.File

/**
 * Pages the viewer draws one by one (R10 page view): a PDF, a slide deck, or a Word document laid out as pages.
 * Sizes are in points (1/72 inch); [draw] paints page [i] into a bitmap of any size with the same shape.
 */
interface PageSource {
    val count: Int
    /** "Page" or "Slide", for "Page 3 of 14". */
    val unit: String
    fun size(i: Int): Pair<Float, Float>
    fun draw(i: Int, bmp: Bitmap)
    fun close() {}
    /** True when [size] costs real work: then it is never asked on the main thread. */
    val slowSizes: Boolean get() = false
}

/** A picture as one page, decoded at most about 2400 px on its long side so a phone photo fits in memory. */
class ImagePages(file: File) : PageSource {
    private val bmp: Bitmap
    init {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.absolutePath, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) throw java.io.IOException("not a picture")
        var sample = 1
        while (maxOf(bounds.outWidth, bounds.outHeight) / sample > 2400) sample *= 2
        bmp = BitmapFactory.decodeFile(file.absolutePath, BitmapFactory.Options().apply { inSampleSize = sample })
            ?: throw java.io.IOException("not a picture")
    }
    override val count = 1
    override val unit = "Picture"
    override fun size(i: Int) = bmp.width.toFloat() to bmp.height.toFloat()
    override fun draw(i: Int, bmp: Bitmap) {
        bmp.eraseColor(Color.WHITE)
        Canvas(bmp).drawBitmap(this.bmp, null, android.graphics.Rect(0, 0, bmp.width, bmp.height), Paint(Paint.FILTER_BITMAP_FLAG))
    }
    override fun close() { bmp.recycle() }
}

class PdfPages(file: File) : PageSource {
    private val fd = ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
    private val r = try { PdfRenderer(fd) } catch (t: Throwable) { fd.close(); throw t }
    override val count = r.pageCount
    override val unit = "Page"
    override val slowSizes get() = true
    private val sizes = arrayOfNulls<Pair<Float, Float>>(count)
    override fun size(i: Int): Pair<Float, Float> = synchronized(r) { sizes[i] ?: r.openPage(i).use { it.width.toFloat() to it.height.toFloat() }.also { sizes[i] = it } }
    override fun draw(i: Int, bmp: Bitmap) {
        bmp.eraseColor(Color.WHITE)
        synchronized(r) { r.openPage(i).use { it.render(bmp, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY) } }
    }
    override fun close() = synchronized(r) { try { r.close() } catch (_: Exception) { }; try { fd.close() } catch (_: Exception) { } }
}

/** What is drawn on a slide or a page, in points from its top left. */
object Draw {
    class Run(val text: String, val sizePt: Float, val bold: Boolean = false, val italic: Boolean = false, val underline: Boolean = false,
              val strike: Boolean = false, val color: Int = Color.BLACK, val font: String = "")

    class Para(val runs: List<Run>, val align: Layout.Alignment = Layout.Alignment.ALIGN_NORMAL, val indentPt: Float = 0f,
               val firstLinePt: Float = 0f, val bullet: String = "", val spaceBeforePt: Float = 0f, val spaceAfterPt: Float = 0f,
               val lineSpacing: Float = 1f) {
        val text get() = runs.joinToString("") { it.text }
    }

    /** One thing on a slide or page; [rotation] in degrees. */
    sealed class Item(val box: RectF, val rotation: Float = 0f)
    class TextBox(box: RectF, val paras: List<Para>, val fill: Int? = null, val line: Int? = null, val lineWidthPt: Float = 0f,
                  val anchor: Char = 't', val insets: RectF = RectF(7.2f, 3.6f, 7.2f, 3.6f), val ellipse: Boolean = false,
                  val fontScale: Float = 1f, rotation: Float = 0f, val wrap: Boolean = true) : Item(box, rotation)
    class Picture(box: RectF, val bytes: ByteArray, rotation: Float = 0f) : Item(box, rotation)
    class Line(box: RectF, val color: Int, val widthPt: Float, val flipH: Boolean = false, val flipV: Boolean = false) : Item(box)
    /** A table cell grid: [cols] / [rows] in points, cells row by row. */
    class Table(box: RectF, val cols: List<Float>, val rows: List<Float>, val cells: List<List<TextBox?>>, val border: Int = 0xFF9AA4AF.toInt()) : Item(box)

    /** One page: its size in points, a background colour or picture, and its items in painting order. */
    class Page(val widthPt: Float, val heightPt: Float, val items: List<Item>, val background: Int = Color.WHITE, val backgroundImage: ByteArray? = null)

    /** Keyed by the picture's own bytes (an array equals only itself) and the size step; bounded by what the bitmaps take. */
    private val pictures = object : android.util.LruCache<Pair<ByteArray, Int>, Bitmap>((Runtime.getRuntime().maxMemory() / 8).coerceAtMost(48L shl 20).toInt()) {
        override fun sizeOf(key: Pair<ByteArray, Int>, value: Bitmap) = value.byteCount
    }
    internal val picturesHeld get() = pictures.size()
    fun forgetPictures() = pictures.evictAll()

    private val PICTURE = Paint(Paint.FILTER_BITMAP_FLAG)
    /** Never changed: a layout copies it before applying its spans. */
    private val TEXT = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.BLACK }

    /** A picture's bitmap, decoded no larger than needed (cached by its bytes). */
    private fun bitmap(bytes: ByteArray, maxW: Int): Bitmap? {
        val key = bytes to maxW / 200
        pictures.get(key)?.let { return it }
        val o = android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds = true }
        android.graphics.BitmapFactory.decodeByteArray(bytes, 0, bytes.size, o)
        if (o.outWidth <= 0) return null
        var s = 1
        while (o.outWidth / (s * 2) >= maxW.coerceAtLeast(64)) s *= 2
        return android.graphics.BitmapFactory.decodeByteArray(bytes, 0, bytes.size, android.graphics.BitmapFactory.Options().apply { inSampleSize = s })
            ?.also { pictures.put(key, it) }
    }

    fun typeface(font: String): Typeface = font.lowercase().let {
        when {
            "mono" in it || "courier" in it || "consolas" in it || "lucida console" in it -> Typeface.MONOSPACE
            "times" in it || "georgia" in it || "cambria" in it || "garamond" in it || "book antiqua" in it || "serif" == it -> Typeface.SERIF
            else -> Typeface.SANS_SERIF
        }
    }

    /** How wide [font] is next to the Android font that stands in for it. */
    fun width(font: String): Float = font.lowercase().let {
        when {
            "calibri" in it || "cambria" in it || "candara" in it -> 0.9f
            "times" in it -> 0.88f
            "arial narrow" in it -> 0.82f
            else -> 1f
        }
    }

    /** Text of [paras] as one styled text at [scale] pixels per point. */
    fun styled(paras: List<Para>, scale: Float, fontScale: Float = 1f): CharSequence {
        val sb = SpannableStringBuilder()
        paras.forEachIndexed { pi, p ->
            val start = sb.length
            if (p.bullet.isNotEmpty()) {
                // the bullet in the size and colour of the paragraph's first run
                sb.append(p.bullet).append("\u2002")
                p.runs.firstOrNull()?.let { r ->
                    sb.setSpan(AbsoluteSizeSpan((r.sizePt * fontScale * scale).toInt().coerceAtLeast(1)), start, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                    sb.setSpan(ForegroundColorSpan(r.color), start, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                }
            }
            for (r in p.runs) {
                val s = sb.length
                sb.append(r.text)
                val e = sb.length
                if (e == s) continue
                sb.setSpan(AbsoluteSizeSpan((r.sizePt * fontScale * scale).toInt().coerceAtLeast(1)), s, e, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                sb.setSpan(ForegroundColorSpan(r.color), s, e, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                val style = (if (r.bold) Typeface.BOLD else 0) or (if (r.italic) Typeface.ITALIC else 0)
                if (style != 0) sb.setSpan(StyleSpan(style), s, e, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                if (r.underline) sb.setSpan(UnderlineSpan(), s, e, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                if (r.strike) sb.setSpan(StrikethroughSpan(), s, e, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                // Android's stand-ins are wider than these common fonts: narrowed so lines break about where the file's do
                width(r.font).takeIf { it != 1f }?.let { sb.setSpan(android.text.style.ScaleXSpan(it), s, e, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE) }
                val tf = typeface(r.font)
                if (tf != Typeface.SANS_SERIF) sb.setSpan(TypefaceSpan(if (tf == Typeface.SERIF) "serif" else "monospace"), s, e, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            }
            // an empty paragraph keeps its line height
            if (sb.length == start) { sb.append(" "); sb.setSpan(AbsoluteSizeSpan(((p.runs.firstOrNull()?.sizePt ?: 12f) * fontScale * scale).toInt().coerceAtLeast(1)), start, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE) }
            // paragraph styles stop before the line break: a style touching the next paragraph also applies there,
            // and indents added up from one bullet to the next
            val end = sb.length
            if (pi < paras.size - 1) sb.append('\n')
            val flags = Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
            if (p.align != Layout.Alignment.ALIGN_NORMAL) sb.setSpan(AlignmentSpan.Standard(p.align), start, end, flags)
            val first = ((p.indentPt + p.firstLinePt) * scale).toInt(); val rest = (p.indentPt * scale).toInt()
            if (first != 0 || rest != 0) sb.setSpan(LeadingMarginSpan.Standard(first.coerceAtLeast(0), rest.coerceAtLeast(0)), start, end, flags)
            if (p.spaceBeforePt > 0 && pi > 0) sb.setSpan(SpaceBefore((p.spaceBeforePt * scale).toInt()), start, end, flags)
        }
        return sb
    }

    /** Extra space above a paragraph (LineHeightSpan on its first line). */
    private class SpaceBefore(val px: Int) : android.text.style.LineHeightSpan {
        override fun chooseHeight(text: CharSequence, start: Int, end: Int, spanstartv: Int, lineHeight: Int, fm: Paint.FontMetricsInt) {
            val st = (text as Spanned).getSpanStart(this)
            if (start == st) { fm.ascent -= px; fm.top -= px }
        }
    }

    fun layout(text: CharSequence, widthPx: Int, spacing: Float = 1f): StaticLayout =
        StaticLayout.Builder.obtain(text, 0, text.length, TEXT, widthPx.coerceAtLeast(1))
            .setLineSpacing(0f, spacing).setIncludePad(false).build()

    /** Paints [page] into [bmp] (any size with the page's shape). */
    fun paint(page: Page, bmp: Bitmap) {
        val c = Canvas(bmp)
        val scale = bmp.width / page.widthPt
        c.drawColor(page.background)
        page.backgroundImage?.let { b -> bitmap(b, bmp.width)?.let { c.drawBitmap(it, null, RectF(0f, 0f, bmp.width.toFloat(), bmp.height.toFloat()), PICTURE) } }
        for (it in page.items) item(c, it, scale)
    }

    fun item(c: Canvas, item: Item, scale: Float) {
        val r = RectF(item.box.left * scale, item.box.top * scale, item.box.right * scale, item.box.bottom * scale)
        c.save()
        if (item.rotation != 0f) c.rotate(item.rotation, r.centerX(), r.centerY())
        when (item) {
            is Picture -> bitmap(item.bytes, r.width().toInt().coerceAtLeast(1))?.let { c.drawBitmap(it, null, r, PICTURE) }
            is Line -> c.drawLine(if (item.flipH) r.right else r.left, if (item.flipV) r.bottom else r.top, if (item.flipH) r.left else r.right,
                if (item.flipV) r.top else r.bottom, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = item.color; strokeWidth = (item.widthPt * scale).coerceAtLeast(1f) })
            is TextBox -> textBox(c, item, r, scale)
            is Table -> {
                var y = r.top
                item.rows.forEachIndexed { ri, h ->
                    var x = r.left
                    item.cols.forEachIndexed { ci, w ->
                        val cell = RectF(x, y, x + w * scale, y + h * scale)
                        item.cells.getOrNull(ri)?.getOrNull(ci)?.let { textBox(c, it, cell, scale) }
                        c.drawRect(cell, Paint().apply { style = Paint.Style.STROKE; color = item.border; strokeWidth = 1f })
                        x += w * scale
                    }
                    y += h * scale
                }
            }
        }
        c.restore()
    }

    private fun textBox(c: Canvas, t: TextBox, r: RectF, scale: Float) {
        val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG)
        t.fill?.let { fillPaint.color = it; if (t.ellipse) c.drawOval(r, fillPaint) else c.drawRect(r, fillPaint) }
        t.line?.let { col ->
            val p = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = col; style = Paint.Style.STROKE; strokeWidth = (t.lineWidthPt * scale).coerceAtLeast(1f) }
            if (t.ellipse) c.drawOval(r, p) else c.drawRect(r, p)
        }
        if (t.paras.all { it.text.isBlank() && it.bullet.isEmpty() }) return
        val inner = RectF(r.left + t.insets.left * scale, r.top + t.insets.top * scale, r.right - t.insets.right * scale, r.bottom - t.insets.bottom * scale)
        val text = styled(t.paras, scale, t.fontScale)
        // no wrapping: as wide as the longest line, but never narrower than the box (so centring still works)
        val width = if (t.wrap) inner.width().toInt()
            else maxOf(inner.width(), StaticLayout.getDesiredWidth(text, TEXT)).toInt() + 2
        val lay = layout(text, width, t.paras.firstOrNull()?.lineSpacing ?: 1f)
        val h = lay.height.toFloat()
        val top = when (t.anchor) { 'c' -> inner.top + (inner.height() - h) / 2; 'b' -> inner.bottom - h; else -> inner.top }
        c.save()
        c.translate(inner.left, top)
        lay.draw(c)
        c.restore()
    }
}

/** Slides or laid-out pages from [Draw.Page]s. */
class DrawnPages(val pages: List<Draw.Page>, override val unit: String) : PageSource {
    override val count get() = pages.size
    override fun size(i: Int) = pages[i].widthPt to pages[i].heightPt
    override fun draw(i: Int, bmp: Bitmap) = Draw.paint(pages[i], bmp)
}
