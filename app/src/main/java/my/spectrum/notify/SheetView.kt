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
    private val merged = HashMap<Long, IntArray>().also { m -> for (g in grid.merges) for (r in g[0]..g[2]) for (c in g[1]..g[3]) m[Sheets.key(r, c)] = g }

    private val gridPaint = Paint().apply { color = 0xFFD9DEE4.toInt(); strokeWidth = 1f }
    private val headPaint = Paint().apply { color = if (Ui.dark) 0xFF1B2B3E.toInt() else 0xFFEEF2F6.toInt() }
    private val headText = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { color = Ui.DIM; textAlign = Paint.Align.CENTER }
    private val fill = Paint()
    private val text = TextPaint(Paint.ANTI_ALIAS_FLAG)
    private val border = Paint().apply { strokeWidth = 2f }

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
        val p = ppt
        val fr = grid.frozenRows.coerceAtMost(grid.rows); val fc = grid.frozenCols.coerceAtMost(grid.cols)
        val frozenH = rowY[fr] * p; val frozenW = colX[fc] * p
        // four regions: frozen corner, frozen rows, frozen columns, the scrolling body
        region(c, 0, fr, 0, fc, 0f, 0f, headW, headH, headW + frozenW, headH + frozenH)
        region(c, 0, fr, fc, grid.cols, sx, 0f, headW + frozenW, headH, width.toFloat(), headH + frozenH)
        region(c, fr, grid.rows, 0, fc, 0f, sy, headW, headH + frozenH, headW + frozenW, height.toFloat())
        region(c, fr, grid.rows, fc, grid.cols, sx, sy, headW + frozenW, headH + frozenH, width.toFloat(), height.toFloat())
        headers(c, fr, fc, frozenW, frozenH)
        if (fr > 0) c.drawLine(0f, headH + frozenH, width.toFloat(), headH + frozenH, Paint().apply { color = 0xFF8A96A3.toInt(); strokeWidth = 3f })
        if (fc > 0) c.drawLine(headW + frozenW, 0f, headW + frozenW, height.toFloat(), Paint().apply { color = 0xFF8A96A3.toInt(); strokeWidth = 3f })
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
        fun origin(r: Int, col: Int): IntArray? {
            val m = merged[Sheets.key(r, col)] ?: return intArrayOf(r, col, r, col)
            return if (r == maxOf(m[0], firstR) && col == maxOf(m[1], firstC)) m else null
        }
        // grid lines first: fills and merged cells cover them, as in Excel
        if (grid.gridLines) {
            for (r in firstR..lastR + 1) if (r <= r1) c.drawLine(l, y(r), rgt, y(r), gridPaint)
            for (col in firstC..lastC + 1) if (col <= c1) c.drawLine(x(col), t, x(col), b, gridPaint)
        }
        for (r in firstR..lastR) for (col in firstC..lastC) {
            val o = origin(r, col) ?: continue
            val f = grid.cell(o[0], o[1])?.fill ?: if (o[2] > o[0] || o[3] > o[1]) Color.WHITE else continue
            fill.color = f
            // inset by the line width so the outer grid lines of a merged cell stay
            c.drawRect(x(o[1]) + 1, y(o[0]) + 1, x(o[3] + 1), y(o[2] + 1), fill)
        }
        for (r in firstR..lastR) for (col in firstC..lastC) {
            val o = origin(r, col) ?: continue
            val cell = grid.cell(o[0], o[1]) ?: continue
            val m = merged[Sheets.key(r, col)]
            val box = RectF(x(o[1]), y(o[0]), x(o[3] + 1), y(o[2] + 1))
            // left-aligned text may run on over empty cells to its right, as in Excel
            var right = box.right
            if (m == null && !cell.wrap && cell.text.isNotEmpty() && (cell.align == 'l' || (cell.align == 'g' && !cell.number))) {
                var k = col + 1
                while (k < grid.cols && grid.cell(r, k)?.text.isNullOrEmpty() && merged[Sheets.key(r, k)] == null) { right = x(k + 1); k++; if (right > rgt + 200) break }
                // past the last column in use the sheet is empty: the text runs on to the edge
                if (k >= grid.cols) right = maxOf(right, rgt)
            }
            drawText(c, cell, box, right)
            for (i in 0..3) if (cell.borders[i] != 0) {
                border.color = cell.borders[i]
                when (i) { 0 -> c.drawLine(box.left, box.top, box.right, box.top, border); 1 -> c.drawLine(box.right, box.top, box.right, box.bottom, border)
                    2 -> c.drawLine(box.left, box.bottom, box.right, box.bottom, border); else -> c.drawLine(box.left, box.top, box.left, box.bottom, border) }
            }
        }
        c.restore()
    }

    private fun drawText(c: Canvas, cell: Sheets.Cell, box: RectF, right: Float) {
        if (cell.text.isEmpty() || box.height() < 2) return
        val p = ppt
        text.textSize = cell.sizePt * p
        text.color = cell.color
        text.typeface = Typeface.create(Draw.typeface(cell.font), (if (cell.bold) Typeface.BOLD else 0) or (if (cell.italic) Typeface.ITALIC else 0))
        text.textScaleX = Draw.width(cell.font)
        text.isUnderlineText = cell.underline
        val pad = 3f * p
        val align = when (cell.align) { 'c' -> Layout.Alignment.ALIGN_CENTER; 'r' -> Layout.Alignment.ALIGN_OPPOSITE; 'l' -> Layout.Alignment.ALIGN_NORMAL
            else -> if (cell.number) Layout.Alignment.ALIGN_OPPOSITE else Layout.Alignment.ALIGN_NORMAL }
        val w = ((if (align == Layout.Alignment.ALIGN_NORMAL) right else box.right) - box.left - 2 * pad).toInt().coerceAtLeast(1)
        val lay = if (cell.wrap) StaticLayout.Builder.obtain(cell.text, 0, cell.text.length, text, w).setAlignment(align).setIncludePad(false).build()
            // one line, never broken at a space: text that does not fit is cut at the cell's (or run-on) edge, as in Excel
            else (if (align == Layout.Alignment.ALIGN_NORMAL) maxOf(w, StaticLayout.getDesiredWidth(cell.text, text).toInt() + 2) else w).let { lw ->
                StaticLayout.Builder.obtain(cell.text, 0, cell.text.length, text, lw).setAlignment(align).setMaxLines(1).setIncludePad(false).build() }
        // numbers too wide show ### as in Excel; text is cut at the cell edge
        val shown = if (!cell.wrap && cell.number && StaticLayout.getDesiredWidth(cell.text, text) > w) "#".repeat(maxOf(1, (w / text.measureText("#")).toInt()))
            .let { StaticLayout.Builder.obtain(it, 0, it.length, text, w).setAlignment(align).setMaxLines(1).build() } else lay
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
        for (col in 0 until grid.cols) {
            val x0 = if (col < fc) headW + colX[col] * p else headW + frozenW + (colX[col] - colX[fc]) * p - sx
            val x1 = x0 + grid.colWidthsPt[col] * p
            if (x1 < headW || x0 > width) continue
            if (col >= fc && x1 < headW + frozenW) continue
            c.drawLine(x1, 0f, x1, headH, gridPaint)
            // a letter or number only where it fits: very narrow columns and short rows stay blank, not overlapping
            val name = colName(col)
            if (x1 - x0 > headText.measureText(name) + 2) c.drawText(name, (x0 + x1) / 2, base, headText)
        }
        c.restore()
        // row numbers
        c.save(); c.clipRect(0f, headH, headW, height.toFloat())
        for (r in 0 until grid.rows) {
            val y0 = if (r < fr) headH + rowY[r] * p else headH + frozenH + (rowY[r] - rowY[fr]) * p - sy
            val y1 = y0 + grid.rowHeightsPt[r] * p
            if (y1 < headH || y0 > height) continue
            if (r >= fr && y1 < headH + frozenH) continue
            c.drawLine(0f, y1, headW, y1, gridPaint)
            if (y1 - y0 >= (headText.descent() - headText.ascent()) * 0.9f) c.drawText("${r + 1}", headW / 2, (y0 + y1) / 2 - (headText.descent() + headText.ascent()) / 2, headText)
        }
        c.restore()
        c.drawRect(0f, 0f, headW, headH, headPaint)
    }

    private fun colName(i: Int): String { var n = i + 1; val sb = StringBuilder(); while (n > 0) { sb.insert(0, 'A' + (n - 1) % 26); n = (n - 1) / 26 }; return sb.toString() }

    /** Back to the top left at 100%. */
    fun reset() { zoom = 1f; sx = 0f; sy = 0f; invalidate() }
}
