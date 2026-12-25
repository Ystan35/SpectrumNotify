package my.spectrum.notify

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import android.text.TextUtils
import android.view.GestureDetector
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.View
import android.widget.OverScroller

/**
 * A sheet drawn like a spreadsheet (R10): column letters and row numbers, column widths and row heights, fills,
 * fonts, borders, merged cells and frozen rows and columns. Scrolls both ways, flings, and pinches to zoom; only the
 * cells in view are drawn, so a big sheet stays quick.
 */
class SheetView(ctx: Context, private val grid: Sheets.Grid) : View(ctx) {
    private val density = resources.displayMetrics.density
    private var zoom = 1f
    /** Pixels per point: 11pt text comes out about the size of the app's body text. */
    private val ppt get() = density * 1.25f * zoom
    private var sx = 0f; private var sy = 0f
    private val colX = FloatArray(grid.cols + 1).also { a -> for (i in 0 until grid.cols) a[i + 1] = a[i] + grid.colWidthsPt[i] }
    private val rowY = FloatArray(grid.rows + 1).also { a -> for (i in 0 until grid.rows) a[i + 1] = a[i] + grid.rowHeightsPt[i] }
    private val headW get() = (density * 40 * zoom.coerceIn(0.7f, 1.5f))
    private val headH get() = (density * 24 * zoom.coerceIn(0.7f, 1.5f))
    private val scroller = OverScroller(ctx)
    /** The merges crossing each row, cut to the grid: a merge of whole columns is one entry a row, not one a cell. */
    private val rowMerges = arrayOfNulls<ArrayList<IntArray>>(grid.rows).also { rows ->
        for (g in grid.merges) {
            val m = intArrayOf(g[0].coerceAtLeast(0), g[1].coerceAtLeast(0), minOf(g[2], grid.rows - 1), minOf(g[3], grid.cols - 1))
            for (r in m[0]..m[2]) if (m[1] <= m[3]) (rows[r] ?: ArrayList<IntArray>(1).also { rows[r] = it }).add(m)
        }
    }
    internal val mergeEntries get() = rowMerges.sumOf { it?.size ?: 0 }
    private fun mergeAt(r: Int, col: Int): IntArray? {
        val l = rowMerges[r] ?: return null
        for (i in l.indices.reversed()) if (col >= l[i][1] && col <= l[i][3]) return l[i]
        return null
    }

    /** A cell's text laid out at this zoom, with the paint it was laid out with: built once while the cell stays in view. */
    private class Laid(val paint: TextPaint, val desired: Float) { var width = -1; var hashes = false; var layout: StaticLayout? = null }
    private val laid = android.util.LruCache<Long, Laid>(4000)
    private var laidZoom = zoom
    internal var layoutsBuilt = 0
    private val colNames = Array(grid.cols) { colName(it) }
    private val rowNames = arrayOfNulls<String>(grid.rows)
    private val box = RectF()

    private val gridPaint = Paint().apply { color = 0xFFD9DEE4.toInt(); strokeWidth = 1f }
    private val headPaint = Paint().apply { color = if (Ui.dark) 0xFF1B2B3E.toInt() else 0xFFEEF2F6.toInt() }
    private val headText = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { color = Ui.DIM; textAlign = Paint.Align.CENTER }
    private val fill = Paint()
    private val text = TextPaint(Paint.ANTI_ALIAS_FLAG)
    private val border = Paint().apply { strokeWidth = 2f }
    private val freezeLine = Paint().apply { color = 0xFF8A96A3.toInt(); strokeWidth = 3f }

    init {
        contentDescription = "Sheet ${grid.name}, ${grid.rows} rows and ${grid.cols} columns. Reading view reads it aloud cell by cell."
        isFocusable = true
    }

    private fun maxX() = maxOf(0f, colX[grid.cols] * ppt + headW - width)
    private fun maxY() = maxOf(0f, rowY[grid.rows] * ppt + headH - height)

    private val gestures = GestureDetector(ctx, object : GestureDetector.SimpleOnGestureListener() {
        override fun onDown(e: MotionEvent): Boolean { scroller.forceFinished(true); return true }
        override fun onScroll(e1: MotionEvent?, e2: MotionEvent, dx: Float, dy: Float): Boolean {
            sx = (sx + dx).coerceIn(0f, maxX()); sy = (sy + dy).coerceIn(0f, maxY())
            parent?.requestDisallowInterceptTouchEvent(true)
            invalidate(); return true
        }
        override fun onFling(e1: MotionEvent?, e2: MotionEvent, vx: Float, vy: Float): Boolean {
            scroller.fling(sx.toInt(), sy.toInt(), -vx.toInt(), -vy.toInt(), 0, maxX().toInt(), 0, maxY().toInt())
            postInvalidateOnAnimation(); return true
        }
    })
    private val pinch = ScaleGestureDetector(ctx, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
        override fun onScale(d: ScaleGestureDetector): Boolean {
            val old = zoom
            zoom = (zoom * d.scaleFactor).coerceIn(0.35f, 3f)
            val f = zoom / old
            // keep the point under the fingers in place
            sx = ((sx + d.focusX) * f - d.focusX).coerceIn(0f, maxX()); sy = ((sy + d.focusY) * f - d.focusY).coerceIn(0f, maxY())
            invalidate(); return true
        }
    })

    override fun onTouchEvent(e: MotionEvent): Boolean {
        pinch.onTouchEvent(e)
        if (!pinch.isInProgress) gestures.onTouchEvent(e)
        return true
    }

    override fun computeScroll() {
        if (scroller.computeScrollOffset()) { sx = scroller.currX.toFloat(); sy = scroller.currY.toFloat(); postInvalidateOnAnimation() }
    }

    /** The first index whose start is after [v] in [pos] (binary search over the prefix sums). */
    private fun index(pos: FloatArray, v: Float): Int {
        var lo = 0; var hi = pos.size - 1
        while (lo < hi) { val m = (lo + hi) / 2; if (pos[m + 1] <= v) lo = m + 1 else hi = m }
        return lo.coerceIn(0, maxOf(0, pos.size - 2))
    }

    override fun onDraw(c: Canvas) {
        c.drawColor(Color.WHITE)
        if (zoom != laidZoom) { laid.evictAll(); laidZoom = zoom }
        val p = ppt
        val fr = grid.frozenRows.coerceAtMost(grid.rows); val fc = grid.frozenCols.coerceAtMost(grid.cols)
        val frozenH = rowY[fr] * p; val frozenW = colX[fc] * p
        // four regions: frozen corner, frozen rows, frozen columns, the scrolling body
        region(c, 0, fr, 0, fc, 0f, 0f, headW, headH, headW + frozenW, headH + frozenH)
        region(c, 0, fr, fc, grid.cols, sx, 0f, headW + frozenW, headH, width.toFloat(), headH + frozenH)
        region(c, fr, grid.rows, 0, fc, 0f, sy, headW, headH + frozenH, headW + frozenW, height.toFloat())
        region(c, fr, grid.rows, fc, grid.cols, sx, sy, headW + frozenW, headH + frozenH, width.toFloat(), height.toFloat())
        headers(c, fr, fc, frozenW, frozenH)
        if (fr > 0) c.drawLine(0f, headH + frozenH, width.toFloat(), headH + frozenH, freezeLine)
        if (fc > 0) c.drawLine(headW + frozenW, 0f, headW + frozenW, height.toFloat(), freezeLine)
    }

    /** Draws rows [r0, r1) × columns [c0, c1) scrolled by ([ox], [oy]) into the screen box [l, t, rgt, b]. */
    private fun region(c: Canvas, r0: Int, r1: Int, c0: Int, c1: Int, ox: Float, oy: Float, l: Float, t: Float, rgt: Float, b: Float) {
        if (r1 <= r0 || c1 <= c0 || rgt <= l || b <= t) return
        val p = ppt
        c.save(); c.clipRect(l, t, rgt, b)
        // screen x of a column start: l + (colX - colX[c0]) * p - ox
        fun x(col: Int) = l + (colX[col] - colX[c0]) * p - ox
        fun y(row: Int) = t + (rowY[row] - rowY[r0]) * p - oy
        val firstR = maxOf(r0, index(rowY, rowY[r0] + oy / p)); val firstC = maxOf(c0, index(colX, colX[c0] + ox / p))
        var lastR = firstR; while (lastR < r1 - 1 && y(lastR + 1) < b) lastR++
        var lastC = firstC; while (lastC < c1 - 1 && x(lastC + 1) < rgt) lastC++
        // fills, then grid lines, then text and borders
        // a merged cell is drawn once per pane, from the first of its cells in view, so it shows across a freeze
        // line and while partly scrolled off
        // grid lines first: fills and merged cells cover them, as in Excel
        if (grid.gridLines) {
            for (r in firstR..lastR + 1) if (r <= r1) c.drawLine(l, y(r), rgt, y(r), gridPaint)
            for (col in firstC..lastC + 1) if (col <= c1) c.drawLine(x(col), t, x(col), b, gridPaint)
        }
        for (r in firstR..lastR) for (col in firstC..lastC) {
            val m = mergeAt(r, col)
            if (m != null && (r != maxOf(m[0], firstR) || col != maxOf(m[1], firstC))) continue
            val r0 = m?.get(0) ?: r; val k0 = m?.get(1) ?: col; val r2 = m?.get(2) ?: r; val k2 = m?.get(3) ?: col
            val f = grid.cell(r0, k0)?.fill ?: if (r2 > r0 || k2 > k0) Color.WHITE else continue
            fill.color = f
            // inset by the line width so the outer grid lines of a merged cell stay
            c.drawRect(x(k0) + 1, y(r0) + 1, x(k2 + 1), y(r2 + 1), fill)
        }
        for (r in firstR..lastR) for (col in firstC..lastC) {
            val m = mergeAt(r, col)
            if (m != null && (r != maxOf(m[0], firstR) || col != maxOf(m[1], firstC))) continue
            val r0 = m?.get(0) ?: r; val k0 = m?.get(1) ?: col; val r2 = m?.get(2) ?: r; val k2 = m?.get(3) ?: col
            val cell = grid.cell(r0, k0) ?: continue
            box.set(x(k0), y(r0), x(k2 + 1), y(r2 + 1))
            // left-aligned text may run on over empty cells to its right, as in Excel
            var right = box.right
            if (m == null && !cell.wrap && cell.text.isNotEmpty() && (cell.align == 'l' || (cell.align == 'g' && !cell.number))) {
                var k = col + 1
                while (k < grid.cols && grid.cell(r, k)?.text.isNullOrEmpty() && mergeAt(r, k) == null) { right = x(k + 1); k++; if (right > rgt + 200) break }
                // past the last column in use the sheet is empty: the text runs on to the edge
                if (k >= grid.cols) right = maxOf(right, rgt)
            }
            drawText(c, cell, Sheets.key(r0, k0), box, right)
            for (i in 0..3) if (cell.borders[i] != 0) {
                border.color = cell.borders[i]
                when (i) { 0 -> c.drawLine(box.left, box.top, box.right, box.top, border); 1 -> c.drawLine(box.right, box.top, box.right, box.bottom, border)
                    2 -> c.drawLine(box.left, box.bottom, box.right, box.bottom, border); else -> c.drawLine(box.left, box.top, box.left, box.bottom, border) }
            }
        }
        c.restore()
    }

    private fun drawText(c: Canvas, cell: Sheets.Cell, key: Long, box: RectF, right: Float) {
        if (cell.text.isEmpty() || box.height() < 2) return
        val p = ppt
        val e = laid.get(key) ?: TextPaint(Paint.ANTI_ALIAS_FLAG).let { t ->
            t.textSize = cell.sizePt * p
            t.color = cell.color
            t.typeface = Typeface.create(Draw.typeface(cell.font), (if (cell.bold) Typeface.BOLD else 0) or (if (cell.italic) Typeface.ITALIC else 0))
            t.textScaleX = Draw.width(cell.font)
            t.isUnderlineText = cell.underline
            Laid(t, if (cell.wrap) 0f else StaticLayout.getDesiredWidth(cell.text, t)).also { laid.put(key, it) }
        }
        val pad = 3f * p
        val align = when (cell.align) { 'c' -> Layout.Alignment.ALIGN_CENTER; 'r' -> Layout.Alignment.ALIGN_OPPOSITE; 'l' -> Layout.Alignment.ALIGN_NORMAL
            else -> if (cell.number) Layout.Alignment.ALIGN_OPPOSITE else Layout.Alignment.ALIGN_NORMAL }
        val w = ((if (align == Layout.Alignment.ALIGN_NORMAL) right else box.right) - box.left - 2 * pad).toInt().coerceAtLeast(1)
        // numbers too wide show ### as in Excel; text is cut at the cell edge
        val hashes = !cell.wrap && cell.number && e.desired > w
        // one line, never broken at a space: text that does not fit is cut at the cell's (or run-on) edge, as in Excel
        val lw = if (!hashes && !cell.wrap && align == Layout.Alignment.ALIGN_NORMAL) maxOf(w, e.desired.toInt() + 2) else w
        if (e.layout == null || e.width != lw || e.hashes != hashes) {
            val s = if (hashes) "#".repeat(maxOf(1, (w / e.paint.measureText("#")).toInt())) else cell.text
            val b = StaticLayout.Builder.obtain(s, 0, s.length, e.paint, lw).setAlignment(align)
            if (!hashes) b.setIncludePad(false)
            if (!cell.wrap) b.setMaxLines(1)
            e.layout = b.build(); e.width = lw; e.hashes = hashes
            layoutsBuilt++
        }
        val shown = e.layout!!
        val top = when (cell.vAlign) { 't' -> box.top + pad; 'c' -> box.top + (box.height() - shown.height) / 2; else -> box.bottom - pad - shown.height }
        c.save()
        c.clipRect(box.left, box.top, if (align == Layout.Alignment.ALIGN_NORMAL) right else box.right, box.bottom)
        c.translate(box.left + pad, maxOf(box.top, top))
        shown.draw(c)
        c.restore()
    }

    private fun headers(c: Canvas, fr: Int, fc: Int, frozenW: Float, frozenH: Float) {
        val p = ppt
        c.drawRect(0f, 0f, width.toFloat(), headH, headPaint)
        c.drawRect(0f, 0f, headW, height.toFloat(), headPaint)
        headText.textSize = density * 11 * zoom.coerceIn(0.7f, 1.4f)
        val base = headH / 2 - (headText.descent() + headText.ascent()) / 2
        // column letters
        c.save(); c.clipRect(headW, 0f, width.toFloat(), headH)
        fun column(col: Int): Boolean {
            val x0 = if (col < fc) headW + colX[col] * p else headW + frozenW + (colX[col] - colX[fc]) * p - sx
            val x1 = x0 + grid.colWidthsPt[col] * p
            if (x0 > width) return false
            if (x1 < headW || (col >= fc && x1 < headW + frozenW)) return true
            c.drawLine(x1, 0f, x1, headH, gridPaint)
            // a letter or number only where it fits: very narrow columns and short rows stay blank, not overlapping
            if (x1 - x0 > headText.measureText(colNames[col]) + 2) c.drawText(colNames[col], (x0 + x1) / 2, base, headText)
            return true
        }
        for (col in 0 until fc) column(col)
        var col = maxOf(fc, index(colX, colX[fc] + sx / p) - 1)
        while (col < grid.cols && column(col)) col++
        c.restore()
        // row numbers
        c.save(); c.clipRect(0f, headH, headW, height.toFloat())
        fun row(r: Int): Boolean {
            val y0 = if (r < fr) headH + rowY[r] * p else headH + frozenH + (rowY[r] - rowY[fr]) * p - sy
            val y1 = y0 + grid.rowHeightsPt[r] * p
            if (y0 > height) return false
            if (y1 < headH || (r >= fr && y1 < headH + frozenH)) return true
            c.drawLine(0f, y1, headW, y1, gridPaint)
            if (y1 - y0 >= (headText.descent() - headText.ascent()) * 0.9f)
                c.drawText(rowNames[r] ?: "${r + 1}".also { rowNames[r] = it }, headW / 2, (y0 + y1) / 2 - (headText.descent() + headText.ascent()) / 2, headText)
            return true
        }
        for (r in 0 until fr) row(r)
        var r = maxOf(fr, index(rowY, rowY[fr] + sy / p) - 1)
        while (r < grid.rows && row(r)) r++
        c.restore()
        c.drawRect(0f, 0f, headW, headH, headPaint)
    }

    private fun colName(i: Int): String { var n = i + 1; val sb = StringBuilder(); while (n > 0) { sb.insert(0, 'A' + (n - 1) % 26); n = (n - 1) / 26 }; return sb.toString() }

    /** Back to the top left at 100%. */
    fun reset() { zoom = 1f; sx = 0f; sy = 0f; invalidate() }
}
