package my.spectrum.notify

import android.graphics.Color
import android.graphics.RectF
import android.text.Layout
import java.io.File
import java.util.zip.ZipFile

/**
 * Word files laid out as pages (R10 page view): the page size and margins of the file, paragraph styles, fonts,
 * sizes and colours, alignment, indents and spacing, bullets and numbering, tables (column widths, merged cells,
 * shading, borders, repeated header rows), pictures in the text and page breaks. Paragraphs and tables flow onto
 * the next page as Word would, near enough; headers, footers, floating text boxes and footnotes are left out.
 */
object WordPages {
    /** A paragraph before layout; [before] / [after] in points. */
    class P(val runs: List<Draw.Run>, val align: Layout.Alignment, val indentPt: Float, val firstLinePt: Float, val bullet: String,
            var before: Float, var after: Float, val lineSpacing: Float, val style: String = "", val contextual: Boolean = false,
            val pageBreakBefore: Boolean = false, val ruleBelow: Int? = null) {
        fun draw() = Draw.Para(runs, align, indentPt, firstLinePt, bullet, 0f, 0f, lineSpacing)
        val blank get() = runs.all { it.text.isBlank() } && bullet.isEmpty()
    }

    sealed class Block
    class Par(val p: P) : Block()
    class Pic(val bytes: ByteArray, val wPt: Float, val hPt: Float, val align: Layout.Alignment) : Block()
    class Tbl(val rows: List<Row>, val indentPt: Float, val border: Int?) : Block()
    object Break : Block()
    class Row(val cells: List<Cell>, val minPt: Float, val exact: Boolean, val header: Boolean)
    /** [vMerge]: 0 alone, 1 first of a vertical merge, 2 continued from above, 3 an empty gap before the row's cells. */
    class Cell(val widthPt: Float, val paras: List<P>, val fill: Int?, val vMerge: Int, val vAlign: Char)
    class Doc(val widthPt: Float, val heightPt: Float, val margin: RectF, val blocks: List<Block>)

    fun read(file: File): List<Draw.Page> = pages(when (file.extension.lowercase()) {
        "doc" -> doc(file)
        else -> ZipFile(file).use { docx(it) }
    })

    // ------------------------------------------------------------ layout

    /** Pixels per point for measuring; the page is drawn later at the screen's size. */
    private const val S = 4f
    private const val CELL_PAD = 5.4f

    private fun measure(paras: List<Draw.Para>, widthPt: Float) =
        Draw.layout(Draw.styled(paras, S), (widthPt * S).toInt().coerceAtLeast(8), paras.firstOrNull()?.lineSpacing ?: 1f)

    /** A cell's paragraphs as one text: the space after one paragraph and before the next go between them. */
    private fun cellParas(ps: List<P>): List<Draw.Para> = ps.mapIndexed { i, p ->
        Draw.Para(p.runs, p.align, p.indentPt, p.firstLinePt, p.bullet, if (i > 0) ps[i - 1].after + p.before else 0f, 0f, p.lineSpacing)
    }

    /** Splits [p] at [cut] characters into its runs: the first part and the rest (which starts a fresh line). */
    private fun split(p: Draw.Para, cut: Int): Pair<Draw.Para, Draw.Para> {
        val a = ArrayList<Draw.Run>(); val b = ArrayList<Draw.Run>()
        var n = 0
        for (r in p.runs) {
            val t = r.text
            when {
                n + t.length <= cut -> a.add(r)
                n >= cut -> b.add(r)
                else -> { a.add(copy(r, t.substring(0, cut - n))); b.add(copy(r, t.substring(cut - n))) }
            }
            n += t.length
        }
        return Draw.Para(a, p.align, p.indentPt, p.firstLinePt, p.bullet, 0f, 0f, p.lineSpacing) to
            Draw.Para(b, p.align, p.indentPt, 0f, "", 0f, 0f, p.lineSpacing)
    }

    private fun copy(r: Draw.Run, text: String) = Draw.Run(text, r.sizePt, r.bold, r.italic, r.underline, r.strike, r.color, r.font)

    fun pages(d: Doc): List<Draw.Page> {
        val out = ArrayList<Draw.Page>()
        var items = ArrayList<Draw.Item>()
        val left = d.margin.left; val right = d.widthPt - d.margin.right
        val top = d.margin.top; val bottom = d.heightPt - d.margin.bottom
        val width = (right - left).coerceAtLeast(72f)
        var y = top
        fun flush() { out.add(Draw.Page(d.widthPt, d.heightPt, items)); items = ArrayList(); y = top }
        // contextual spacing: no space between paragraphs of the same style (list items, mostly)
        val ps = d.blocks.filterIsInstance<Par>().map { it.p }
        for (i in 1 until ps.size) if (ps[i].contextual && ps[i].style == ps[i - 1].style) { ps[i].before = 0f; ps[i - 1].after = 0f }

        for (b in d.blocks) when (b) {
            Break -> flush()
            is Par -> {
                val p = b.p
                if (p.pageBreakBefore && y > top) flush()
                if (y > top) y += p.before
                var dp = p.draw()
                while (true) {
                    val lay = measure(listOf(dp), width)
                    val h = lay.height / S
                    if (y + h <= bottom + 0.5f) {
                        items.add(Draw.TextBox(RectF(left, y, right, y + h + 2), listOf(dp), insets = RectF())); y += h; break
                    }
                    // the lines that fit stay on this page, the rest go on the next
                    var k = 0
                    while (k < lay.lineCount && lay.getLineBottom(k) / S <= bottom - y) k++
                    // widow and orphan control, as Word does by default: no line left alone at the foot or head of a page
                    if (lay.lineCount >= 2 && k == 1) k = 0
                    if (k >= 2 && lay.lineCount - k == 1) k = if (k >= 3) k - 1 else 0
                    if (k == 0) {
                        if (y > top) { flush(); continue }
                        k = 1   // a line taller than the page: put it there anyway
                    }
                    if (k >= lay.lineCount) { items.add(Draw.TextBox(RectF(left, y, right, y + h + 2), listOf(dp), insets = RectF())); y += h; break }
                    val prefix = if (dp.bullet.isNotEmpty()) dp.bullet.length + 1 else 0
                    val (a, rest) = split(dp, (lay.getLineStart(k) - prefix).coerceAtLeast(0))
                    items.add(Draw.TextBox(RectF(left, y, right, y + lay.getLineBottom(k - 1) / S + 2), listOf(a), insets = RectF()))
                    flush(); dp = rest
                }
                p.ruleBelow?.let { c -> items.add(Draw.Line(RectF(left, y + 2, right, y + 2), c, 0.75f)); y += 3 }
                y += p.after
            }
            is Pic -> {
                var w = b.wPt; var h = b.hPt
                if (w > width) { h *= width / w; w = width }
                if (h > bottom - top) { w *= (bottom - top) / h; h = bottom - top }
                if (y + h > bottom && y > top) flush()
                val x = when (b.align) { Layout.Alignment.ALIGN_CENTER -> left + (width - w) / 2; Layout.Alignment.ALIGN_OPPOSITE -> right - w; else -> left }
                items.add(Draw.Picture(RectF(x, y, x + w, y + h), b.bytes)); y += h
            }
            is Tbl -> table(b, left + b.indentPt, top, bottom, { y }, { y = it }, { items }, ::flush)
        }
        if (items.isNotEmpty() || out.isEmpty()) flush()
        return out
    }

    private fun table(t: Tbl, x0: Float, top: Float, bottom: Float, getY: () -> Float, setY: (Float) -> Unit,
                      items: () -> MutableList<Draw.Item>, flush: () -> Unit) {
        fun height(r: Row): Float {
            if (r.exact && r.minPt > 0) return r.minPt
            var h = r.minPt
            for (c in r.cells) if (c.vMerge == 0 && c.paras.isNotEmpty()) h = maxOf(h, measure(cellParas(c.paras), c.widthPt - 2 * CELL_PAD).height / S + 2f)
            // a cell that runs down into merged rows sets at least the height of its first row's text line
            for (c in r.cells) if (c.vMerge == 1 && c.paras.isNotEmpty()) h = maxOf(h, measure(cellParas(c.paras.take(1)), c.widthPt - 2 * CELL_PAD).getLineBottom(0) / S + 2f)
            return h.coerceAtLeast(8f)
        }
        val header = t.rows.takeWhile { it.header }
        fun starts(r: Row): List<Float> { var x = x0; return r.cells.map { c -> x.also { x += c.widthPt } } }
        fun place(ri: Int, r: Row, h: Float) {
            val y = getY()
            val xs = starts(r)
            val next = t.rows.getOrNull(ri + 1)
            val nextXs = next?.let { starts(it) }
            r.cells.forEachIndexed { ci, c ->
                if (c.vMerge == 3) return@forEachIndexed
                val box = RectF(xs[ci], y, xs[ci] + c.widthPt, y + h)
                if (c.vMerge == 2) { c.fill?.let { items().add(Draw.TextBox(box, emptyList(), fill = it)) } }
                else items().add(Draw.TextBox(box, cellParas(c.paras), fill = c.fill, anchor = if (c.vMerge == 1) 't' else c.vAlign,
                    insets = RectF(CELL_PAD, 1f, CELL_PAD, 1f)))
                t.border?.let { col ->
                    val continues = next != null && nextXs != null && next.cells.indices.any { k -> next.cells[k].vMerge == 2 && kotlin.math.abs(nextXs[k] - xs[ci]) < 1f }
                    if (c.vMerge != 2) items().add(Draw.Line(RectF(box.left, box.top, box.right, box.top), col, 0.5f))
                    if (!continues) items().add(Draw.Line(RectF(box.left, box.bottom, box.right, box.bottom), col, 0.5f))
                    items().add(Draw.Line(RectF(box.left, box.top, box.left, box.bottom), col, 0.5f))
                    items().add(Draw.Line(RectF(box.right, box.top, box.right, box.bottom), col, 0.5f))
                }
            }
            setY(y + h)
        }
        t.rows.forEachIndexed { ri, r ->
            val h = height(r)
            if (getY() + h > bottom && getY() > top) {
                flush()
                // header rows again at the top of the next page
                if (!r.header) header.forEachIndexed { hi, hr -> place(hi, hr, height(hr)) }
            }
            place(ri, r, h)
        }
        setY(getY() + 4f)
    }

    // ------------------------------------------------------------ Word 2007 and later (.docx)

    private fun hex(v: String?): Int? = v?.takeIf { it.length == 6 && it != "auto" }?.let { s -> s.toLongOrNull(16)?.let { (0xFF000000 or it).toInt() } }
    private fun on(x: X?): Boolean? = x?.let { it.a("val")?.let { v -> v !in setOf("0", "false", "off", "none") } ?: true }

    fun docx(z: ZipFile): Doc = DocxReader(z).read()

    private class DocxReader(val z: ZipFile) {
        fun xml(p: String) = z.getEntry(p)?.let { e -> z.getInputStream(e).use { X.parse(it) } }
        val rels = xml("word/_rels/document.xml.rels")?.all("Relationship").orEmpty().associate { it.a("Id").orEmpty() to it.a("Target").orEmpty() }
        val styles = xml("word/styles.xml")
        val styleMap = styles?.all("style").orEmpty().associateBy { it.a("styleId").orEmpty() }
        val defaultPara = styles?.all("style").orEmpty().firstOrNull { it.a("type") == "paragraph" && on(X("", mapOf("val" to (it.a("default") ?: "0")))) == true }?.a("styleId")
        val defR = styles?.path("docDefaults", "rPrDefault", "rPr")
        val defP = styles?.path("docDefaults", "pPrDefault", "pPr")
        val theme = xml("word/theme/theme1.xml")
        val minorFont = theme?.deep("minorFont")?.firstOrNull()?.kid("latin")?.a("typeface").orEmpty()
        val majorFont = theme?.deep("majorFont")?.firstOrNull()?.kid("latin")?.a("typeface").orEmpty()
        val numbering = xml("word/numbering.xml")
        val abstracts = numbering?.all("abstractNum").orEmpty().associateBy { it.a("abstractNumId").orEmpty() }
        val nums = numbering?.all("num").orEmpty().associate { it.a("numId").orEmpty() to it }
        val counters = HashMap<String, IntArray>()
        var tblStyle: String? = null

        fun chain(id: String?): List<X> {
            val out = ArrayList<X>(); var cur = id; var n = 0
            while (cur != null && n < 12) { val s = styleMap[cur] ?: break; out.add(s); cur = s.kid("basedOn")?.a("val"); n++ }
            return out
        }

        val pictures = HashMap<String, ByteArray?>()   // one copy of a picture used again and again

        fun bytes(id: String?): ByteArray? {
            val t = rels[id ?: return null] ?: return null
            val path = if (t.startsWith("/")) t.drop(1) else "word/" + t.removePrefix("./")
            return pictures.getOrPut(path) { z.getEntry(path)?.let { e -> z.getInputStream(e).use { it.readBytes() } } }
        }

        fun read(): Doc {
            val doc = xml("word/document.xml") ?: throw IllegalArgumentException("no document part")
            val body = doc.kid("body") ?: throw IllegalArgumentException("no body")
            val sect = body.kid("sectPr")
            val sz = sect?.kid("pgSz"); val mar = sect?.kid("pgMar")
            val w = (sz?.int("w") ?: 11906) / 20f; val h = (sz?.int("h") ?: 16838) / 20f
            fun m(n: String, d: Int) = (mar?.a(n)?.toDoubleOrNull()?.toInt() ?: d).coerceAtLeast(0) / 20f
            val out = ArrayList<Block>()
            blocks(body, false, out)
            return Doc(w, h, RectF(m("left", 1440), m("top", 1440), m("right", 1440), m("bottom", 1440)), out)
        }

        fun blocks(container: X, inTable: Boolean, out: MutableList<Block>) {
            for (k in container.kids) when (k.name) {
                "p" -> para(k, out)
                "tbl" -> if (inTable) {
                    // a table inside a cell: its text, paragraph by paragraph
                    for (tr in k.all("tr")) for (tc in tr.all("tc")) blocks(tc, true, out)
                } else out.add(table(k))
                "sdt" -> k.kid("sdtContent")?.let { blocks(it, inTable, out) }
                "customXml" -> blocks(k, inTable, out)
            }
        }

        fun table(k: X): Tbl {
            val tblPr = k.kid("tblPr")
            val style = tblPr?.kid("tblStyle")?.a("val")
            val grid = k.kid("tblGrid")?.all("gridCol").orEmpty().map { (it.a("w")?.toDoubleOrNull() ?: 0.0).toFloat() / 20f }
            val borderSets = listOfNotNull(tblPr?.kid("tblBorders")) + chain(style).mapNotNull { it.path("tblPr", "tblBorders") }
            val border = borderSets.firstOrNull()?.let { b ->
                b.kids.firstOrNull { it.a("val") != null && it.a("val") !in setOf("none", "nil") }?.let { e -> hex(e.a("color")) ?: Color.BLACK }
            }
            val saved = tblStyle; tblStyle = style
            val rows = k.all("tr").map { tr ->
                val trPr = tr.kid("trPr")
                val ht = trPr?.kid("trHeight")
                var ci = trPr?.kid("gridBefore")?.int("val") ?: 0
                val cells = ArrayList<Cell>()
                if (ci > 0) cells.add(Cell(grid.take(ci).sum(), emptyList(), null, 3, 't'))
                for (tc in tr.all("tc")) {
                    val tcPr = tc.kid("tcPr")
                    val span = tcPr?.kid("gridSpan")?.int("val") ?: 1
                    val wGrid = grid.drop(ci).take(span).sum()
                    val wPt = if (wGrid > 0) wGrid else (tcPr?.kid("tcW")?.a("w")?.toFloatOrNull() ?: 1440f) / 20f
                    ci += span
                    val vm = tcPr?.kid("vMerge")?.let { if (it.a("val") == "restart") 1 else 2 } ?: 0
                    val fill = hex(tcPr?.kid("shd")?.a("fill"))
                    val va = when (tcPr?.kid("vAlign")?.a("val")) { "center" -> 'c'; "bottom" -> 'b'; else -> 't' }
                    val ps = ArrayList<Block>(); blocks(tc, true, ps)
                    cells.add(Cell(wPt, ps.filterIsInstance<Par>().map { it.p }, fill, vm, va))
                }
                Row(cells, (ht?.int("val") ?: 0) / 20f, ht?.a("hRule") == "exact", on(trPr?.kid("tblHeader")) == true)
            }
            tblStyle = saved
            val ind = (tblPr?.kid("tblInd")?.a("w")?.toFloatOrNull() ?: 0f) / 20f
            return Tbl(rows, ind, border)
        }

        fun para(k: X, out: MutableList<Block>) {
            val pPr = k.kid("pPr")
            val styleId = pPr?.kid("pStyle")?.a("val") ?: defaultPara
            // where paragraph settings come from, first match wins: the paragraph itself, its list level, its style,
            // the table's style (in a table, ahead of the plain default style), the document defaults
            val own = chain(styleId)
            val named = if (tblStyle != null && styleId == defaultPara) emptyList() else own
            val tbl = chain(tblStyle)
            val defaultChain = if (tblStyle != null && styleId == defaultPara) own else emptyList()
            val numPr = pPr?.kid("numPr") ?: own.firstNotNullOfOrNull { it.path("pPr", "numPr") }
            val numId = numPr?.kid("numId")?.a("val")?.takeIf { it != "0" }
            val ilvl = numPr?.kid("ilvl")?.int("val") ?: 0
            val lvl = numId?.let { nums[it] }?.kid("abstractNumId")?.a("val")?.let { abstracts[it] }?.all("lvl")?.firstOrNull { (it.int("ilvl") ?: 0) == ilvl }
            val pLayers: List<X?> = listOf(pPr, lvl?.kid("pPr")) + named.map { it.kid("pPr") } + tbl.map { it.kid("pPr") } + defaultChain.map { it.kid("pPr") } + listOf(defP)
            val rStyleLayers: List<X?> = named.map { it.kid("rPr") } + tbl.map { it.kid("rPr") } + defaultChain.map { it.kid("rPr") } + listOf(defR)
            fun pa(el: String, attr: String): String? = pLayers.firstNotNullOfOrNull { it?.kid(el)?.a(attr) }

            val align = when (pa("jc", "val")) { "center" -> Layout.Alignment.ALIGN_CENTER; "right", "end" -> Layout.Alignment.ALIGN_OPPOSITE; else -> Layout.Alignment.ALIGN_NORMAL }
            fun tw(v: String?) = (v?.toDoubleOrNull() ?: 0.0).toFloat() / 20f
            val indent = tw(pa("ind", "left") ?: pa("ind", "start"))
            val hanging = pa("ind", "hanging"); val firstLine = if (hanging != null) -tw(hanging) else tw(pa("ind", "firstLine"))
            val before = tw(pa("spacing", "before")); val after = tw(pa("spacing", "after"))
            val line = pa("spacing", "line")?.toFloatOrNull()
            val rule = pa("spacing", "lineRule") ?: "auto"
            val markSize = (pLayers.firstNotNullOfOrNull { it?.path("rPr", "sz")?.a("val") } ?: rStyleLayers.firstNotNullOfOrNull { it?.kid("sz")?.a("val") })?.toFloatOrNull()?.div(2) ?: 10f
            val spacing = when {
                line == null -> 1f
                rule == "auto" -> line / 240f
                rule == "exact" -> (line / 20f / (markSize * 1.17f)).coerceIn(0.6f, 3f)
                else -> (line / 20f / (markSize * 1.17f)).coerceIn(1f, 3f)
            }
            val contextual = pLayers.firstOrNull { it?.kid("contextualSpacing") != null }?.let { on(it.kid("contextualSpacing")) } == true
            val pageBreak = pLayers.firstOrNull { it?.kid("pageBreakBefore") != null }?.let { on(it.kid("pageBreakBefore")) } == true
            val rule2 = pLayers.firstNotNullOfOrNull { it?.path("pBdr", "bottom") }?.takeIf { it.a("val") !in setOf(null, "none", "nil") }?.let { hex(it.a("color")) ?: Color.BLACK }
            val bullet = lvl?.let { number(numId!!, ilvl, it) }.orEmpty()

            // runs, split where a picture or page break sits
            val pieces = ArrayList<Block>()
            var runs = ArrayList<Draw.Run>()
            var firstPiece = true
            fun flushRuns(force: Boolean) {
                if (runs.isEmpty() && !force) return
                if (!force && runs.all { it.text.isBlank() }) { runs = ArrayList(); return }
                if (runs.isEmpty()) runs.add(Draw.Run("", markSize))
                pieces.add(Par(P(runs, align, indent, firstLine, if (firstPiece) bullet else "", before, after, spacing, styleId.orEmpty(), contextual,
                    pageBreak && firstPiece, rule2)))
                firstPiece = false; runs = ArrayList()
            }
            fun run(r: X) {
                val rPr = r.kid("rPr")
                val layers: List<X?> = listOf(rPr) + chain(rPr?.kid("rStyle")?.a("val")).map { it.kid("rPr") } + rStyleLayers
                fun el(n: String) = layers.firstNotNullOfOrNull { it?.kid(n) }
                if (on(el("vanish")) == true) return
                val size0 = el("sz")?.a("val")?.toFloatOrNull()?.div(2) ?: 10f
                val va = el("vertAlign")?.a("val")
                val size = if (va == "superscript" || va == "subscript") size0 * 0.65f else size0
                val fonts = el("rFonts")
                val font = fonts?.a("ascii") ?: when (fonts?.a("asciiTheme")) { "majorHAnsi", "majorAscii" -> majorFont; null -> ""; else -> minorFont }
                val caps = on(el("caps")) == true
                fun add(t: String) {
                    if (t.isEmpty()) return
                    runs.add(Draw.Run(if (caps) t.uppercase() else t, size, on(el("b")) == true, on(el("i")) == true,
                        el("u")?.a("val")?.let { it != "none" } == true, on(el("strike")) == true || on(el("dstrike")) == true,
                        hex(el("color")?.a("val")) ?: Color.BLACK, font))
                }
                val sb = StringBuilder()
                for (c in r.kids) when (c.name) {
                    "t" -> sb.append(c.text)
                    "tab", "ptab" -> sb.append('\t')
                    "cr" -> sb.append('\n')
                    "noBreakHyphen" -> sb.append('-')
                    "br" -> if (c.a("type") == "page") { add(sb.toString()); sb.clear(); flushRuns(false); pieces.add(Break) } else sb.append('\n')
                    "drawing", "pict", "object", "AlternateContent" -> { add(sb.toString()); sb.clear(); picture(c)?.let { flushRuns(false); pieces.add(it) } }
                }
                add(sb.toString())
            }
            fun walk(x: X) {
                for (c in x.kids) when (c.name) {
                    "r" -> run(c)
                    "hyperlink", "ins", "smartTag", "fldSimple", "customXml", "moveTo", "bdo", "dir" -> walk(c)
                    "sdt" -> c.kid("sdtContent")?.let { walk(it) }
                }
            }
            walk(k)
            flushRuns(pieces.none { it is Par || it is Pic })
            // pictures take the paragraph's alignment
            for (b in pieces) out.add(if (b is Pic) Pic(b.bytes, b.wPt, b.hPt, align) else b)
            // a section break that starts a new page
            pPr?.kid("sectPr")?.let { s -> if (s.kid("type")?.a("val") != "continuous") out.add(Break) }
        }

        /** A picture in a run: DrawingML (wp:inline / wp:anchor) or the older VML. */
        fun picture(x: X): Pic? {
            val src = if (x.name == "AlternateContent") x.kid("Choice") ?: x.kid("Fallback") ?: return null else x
            src.deep("blip").firstOrNull()?.rel("embed")?.let { id ->
                val ext = src.deep("extent").firstOrNull()
                val b = bytes(id) ?: return null
                val w = (ext?.long("cx") ?: 0L) / 12700f; val h = (ext?.long("cy") ?: 0L) / 12700f
                return if (w > 0 && h > 0) Pic(b, w, h, Layout.Alignment.ALIGN_NORMAL) else sized(b)
            }
            val img = src.deep("imagedata").firstOrNull()?.rel("id") ?: return null
            val b = bytes(img) ?: return null
            val style = src.deep("shape").firstOrNull()?.a("style").orEmpty()
            fun dim(n: String) = Regex("""(?:^|;)\s*$n\s*:\s*([\d.]+)(pt|in|px|cm|mm)?""").find(style)?.let { m ->
                val v = m.groupValues[1].toFloatOrNull() ?: return@let null
                when (m.groupValues[2]) { "in" -> v * 72; "px" -> v * 0.75f; "cm" -> v * 28.35f; "mm" -> v * 2.835f; else -> v }
            }
            val w = dim("width"); val h = dim("height")
            return if (w != null && h != null) Pic(b, w, h, Layout.Alignment.ALIGN_NORMAL) else sized(b)
        }

        /** The list number or bullet of this paragraph, counting as Word does (a deeper level restarts). */
        fun number(numId: String, ilvl: Int, lvl: X): String {
            val fmt = lvl.kid("numFmt")?.a("val") ?: "decimal"
            val text = lvl.kid("lvlText")?.a("val") ?: ""
            if (fmt == "none") return ""
            if (fmt == "bullet") return bulletChar(text)
            val abs = nums[numId]?.kid("abstractNumId")?.a("val")?.let { abstracts[it] }
            val c = counters.getOrPut(numId) { IntArray(9) { -1 } }
            val start = lvl.kid("start")?.int("val") ?: 1
            c[ilvl] = if (c[ilvl] < 0) start else c[ilvl] + 1
            for (k in ilvl + 1 until 9) c[k] = -1
            return Regex("%([1-9])").replace(text) { m ->
                val k = m.groupValues[1].toInt() - 1
                val kl = abs?.all("lvl")?.firstOrNull { (it.int("ilvl") ?: 0) == k }
                val v = if (c[k] < 0) (kl?.kid("start")?.int("val") ?: 1) else c[k]
                fmtNumber(v, if (k == ilvl) fmt else kl?.kid("numFmt")?.a("val") ?: "decimal")
            }
        }
    }

    /** A picture at its own size (96 dpi) when the file does not say. */
    private fun sized(b: ByteArray): Pic? {
        val o = android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds = true }
        android.graphics.BitmapFactory.decodeByteArray(b, 0, b.size, o)
        if (o.outWidth <= 0) return null
        return Pic(b, o.outWidth * 0.75f, o.outHeight * 0.75f, Layout.Alignment.ALIGN_NORMAL)
    }

    /** Symbol-font bullets (private-use characters) as the characters they look like. */
    internal fun bulletChar(t: String): String {
        val c = t.firstOrNull() ?: return "•"
        return when (c.code) {
            0xF0B7, 0xB7, 0x2022 -> "•"
            0xF0A7, 0xA7 -> "▪"
            0xF0D8 -> "➢"
            0xF0FC -> "✓"
            0xF076 -> "❖"
            0xF06E -> "■"
            'o'.code -> "◦"
            '-'.code, 0x2013 -> "–"
            else -> if (c.code in 0xF000..0xF0FF) "•" else t
        }
    }

    internal fun fmtNumber(v: Int, fmt: String): String = when (fmt) {
        "lowerLetter" -> letters(v).lowercase()
        "upperLetter" -> letters(v)
        "lowerRoman" -> roman(v).lowercase()
        "upperRoman" -> roman(v)
        "decimalZero" -> if (v < 10) "0$v" else "$v"
        else -> "$v"
    }

    private fun letters(v: Int): String { val n = (v - 1).coerceAtLeast(0); return ('A' + n % 26).toString().repeat(n / 26 + 1) }

    private fun roman(v: Int): String {
        var n = v.coerceIn(1, 3999); val sb = StringBuilder()
        for ((k, s) in listOf(1000 to "M", 900 to "CM", 500 to "D", 400 to "CD", 100 to "C", 90 to "XC", 50 to "L", 40 to "XL", 10 to "X", 9 to "IX", 5 to "V", 4 to "IV", 1 to "I"))
            while (n >= k) { sb.append(s); n -= k }
        return sb.toString()
    }

    // ------------------------------------------------------------ Word 97-2003 (.doc)

    fun doc(file: File): Doc = file.inputStream().use { s ->
        val d = org.apache.poi.hwpf.HWPFDocument(s)
        val range = d.range
        val sec = try { range.getSection(0) } catch (_: Exception) { null }
        fun tw(v: Int?, def: Int) = (v?.takeIf { it > 0 } ?: def) / 20f
        val w = tw(sec?.pageWidth, 11906); val h = tw(sec?.pageHeight, 16838)
        val margin = RectF(tw(sec?.marginLeft, 1440), tw(sec?.marginTop, 1440), tw(sec?.marginRight, 1440), tw(sec?.marginBottom, 1440))
        val out = ArrayList<Block>()
        val used = HashSet<Int>()
        val counters = HashMap<Int, IntArray>()

        fun para(p: org.apache.poi.hwpf.usermodel.Paragraph, sink: MutableList<Block>) {
            val align = when (p.justification.toInt()) { 1 -> Layout.Alignment.ALIGN_CENTER; 2 -> Layout.Alignment.ALIGN_OPPOSITE; else -> Layout.Alignment.ALIGN_NORMAL }
            val spacing = try { p.lineSpacing?.let { ls ->
                // dyaLine in the low half, "multiple" flag in the high half; exact spacing is left at single
                val v = ls.toInt(); val dya = (v and 0xFFFF).toShort().toInt(); val mult = (v shr 16) and 0xFFFF
                if (ls.isEmpty || mult != 1 || dya <= 0) 1f else (dya / 240f).coerceIn(0.6f, 3f)
            } ?: 1f } catch (_: Throwable) { 1f }
            var bullet = ""
            if (p.isInList) bullet = try {
                val l = p.list; val lv = p.ilvl.toInt()
                val fmt = l.getNumberFormat(lv.toChar())
                val text = l.getNumberText(lv.toChar())
                if (fmt == 23 || text.none { it.code < 9 }) bulletChar(text)
                else {
                    val c = counters.getOrPut(p.ilfo) { IntArray(9) { -1 } }
                    c[lv] = if (c[lv] < 0) l.getStartAt(lv.toChar()) else c[lv] + 1
                    for (k in lv + 1 until 9) c[k] = -1
                    text.map { ch -> if (ch.code < 9) fmtNumber(c[ch.code].coerceAtLeast(1), when (l.getNumberFormat(ch.code.toChar())) { 1 -> "upperRoman"; 2 -> "lowerRoman"; 3 -> "upperLetter"; 4 -> "lowerLetter"; else -> "decimal" }) else ch.toString() }.joinToString("")
                }
            } catch (_: Throwable) { "•" }
            val pieces = ArrayList<Block>()
            var runs = ArrayList<Draw.Run>()
            var first = true
            var markSize = 10f
            fun flush(force: Boolean) {
                if (!force && runs.all { it.text.isBlank() }) { runs = ArrayList(); return }
                if (runs.isEmpty()) runs.add(Draw.Run("", markSize))
                pieces.add(Par(P(runs, align, p.indentFromLeft / 20f, p.firstLineIndent / 20f, if (first) bullet else "", p.spacingBefore / 20f,
                    p.spacingAfter / 20f, spacing, "s${p.styleIndex}",
                    // POI does not read the old format's contextual spacing; Word sets it for lists, so list items sit close
                    p.isInList, first && try { p.pageBreakBefore() } catch (_: Throwable) { false })))
                first = false; runs = ArrayList()
            }
            var field = 0   // inside a field's instructions (between 0x13 and 0x14)
            for (i in 0 until p.numCharacterRuns()) {
                val r = p.getCharacterRun(i)
                markSize = r.fontSize / 2f
                if (d.picturesTable.hasPicture(r)) {
                    try {
                        val pic = d.picturesTable.extractPicture(r, false)
                        if (pic != null) {
                            used.add(pic.content.contentHashCode())
                            val sx = pic.horizontalScalingFactor.takeIf { it > 0 } ?: 1000; val sy = pic.verticalScalingFactor.takeIf { it > 0 } ?: 1000
                            val pw = pic.dxaGoal * sx / 1000f / 20f; val ph = pic.dyaGoal * sy / 1000f / 20f
                            flush(false)
                            (if (pw > 0 && ph > 0) Pic(pic.content, pw, ph, align) else sized(pic.content))?.let { pieces.add(Pic(it.bytes, it.wPt, it.hPt, align)) }
                            continue
                        }
                    } catch (_: Throwable) { }
                }
                val sb = StringBuilder()
                for (ch in r.text()) when (ch.code) {
                    0x13 -> field++
                    0x14 -> field = (field - 1).coerceAtLeast(0)
                    0x15 -> field = 0
                    0x0D, 0x07, 0x01, 0x08 -> {}
                    0x0B -> if (field == 0) sb.append('\n')
                    0x0C -> if (field == 0) {
                        runs.add(run(r, sb.toString())); sb.clear(); flush(false); pieces.add(Break)
                    }
                    0x1E -> if (field == 0) sb.append('-')
                    0x1F -> {}
                    else -> if (field == 0) sb.append(ch)
                }
                if (sb.isNotEmpty() && !r.isVanished) runs.add(run(r, sb.toString()))
            }
            flush(pieces.none { it is Par || it is Pic })
            sink.addAll(pieces)
        }

        var i = 0
        while (i < range.numParagraphs()) {
            val p = range.getParagraph(i)
            if (p.isInTable) {
                val t = try { range.getTable(p) } catch (_: Exception) { null }
                if (t != null && t.numParagraphs() > 0) {
                    val rows = (0 until t.numRows()).map { ri ->
                        val row = t.getRow(ri)
                        val cells = (0 until row.numCells()).map { ci ->
                            val c = row.getCell(ci)
                            val ps = ArrayList<Block>()
                            for (k in 0 until c.numParagraphs()) para(c.getParagraph(k), ps)
                            val vm = if (c.isVerticallyMerged) (if (c.isFirstVerticallyMerged) 1 else 2) else 0
                            val va = when (c.vertAlign.toInt()) { 1 -> 'c'; 2 -> 'b'; else -> 't' }
                            Cell(c.width / 20f, ps.filterIsInstance<Par>().map { it.p }.dropLastWhile { it.blank }.ifEmpty { ps.filterIsInstance<Par>().map { it.p }.take(1) }, null, vm, va)
                        }
                        val rh = row.rowHeight
                        Row(cells, kotlin.math.abs(rh) / 20f, rh < 0, row.isTableHeader)
                    }
                    val bordered = try { (0 until t.numRows()).any { r -> val row = t.getRow(r); !row.topBorder.isEmpty || !row.bottomBorder.isEmpty || !row.horizontalBorder.isEmpty || (0 until row.numCells()).any { c -> !row.getCell(c).brcTop.isEmpty || !row.getCell(c).brcLeft.isEmpty } } } catch (_: Throwable) { true }
                    out.add(Tbl(rows, 0f, if (bordered) Color.BLACK else null))
                    i += t.numParagraphs()
                    continue
                }
            }
            para(p, out)
            i++
        }
        // floating pictures (the old format keeps them apart from the text): after the text, as the reading view does
        for (pic in d.picturesTable.allPictures.take(40)) if (pic.content.contentHashCode() !in used) sized(pic.content)?.let { out.add(it) }
        Doc(w, h, margin, out)
    }

    private fun run(r: org.apache.poi.hwpf.usermodel.CharacterRun, t: String): Draw.Run {
        val v = r.ico24
        val color = if (v == -1) Color.BLACK else Color.rgb(v and 0xFF, (v shr 8) and 0xFF, (v shr 16) and 0xFF)
        val size = r.fontSize / 2f * (if (r.subSuperScriptIndex.toInt() != 0) 0.65f else 1f)
        return Draw.Run(if (r.isCapitalized) t.uppercase() else t, size, r.isBold, r.isItalic, r.underlineCode != 0,
            r.isStrikeThrough || r.isDoubleStrikeThrough, color, r.fontName.orEmpty())
    }
}
