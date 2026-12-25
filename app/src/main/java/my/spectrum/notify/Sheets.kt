package my.spectrum.notify

import android.graphics.Color
import org.xmlpull.v1.XmlPullParser
import java.io.File
import java.util.zip.ZipFile

/**
 * Spreadsheets as spreadsheets (R10 page view): column widths, row heights, fonts, fills, borders, merged cells,
 * number and date formats and frozen panes, from Excel 2007+ (.xlsx, read here) and 97-2003 (.xls, Apache POI).
 */
object Sheets {
    class Cell(
        val text: String, val bold: Boolean = false, val italic: Boolean = false, val underline: Boolean = false,
        val color: Int = Color.BLACK, val fill: Int? = null, val sizePt: Float = 11f,
        /** 'l', 'c', 'r'; 'g' = general (numbers right, text left) */
        val align: Char = 'g', val vAlign: Char = 'b', val wrap: Boolean = false, val number: Boolean = false,
        /** border colours (0 = none): top, right, bottom, left */
        val borders: IntArray = IntArray(4),
        /** the font's name, for its width ([Draw.width]) and serif or not */
        val font: String = "Calibri",
    )

    class Grid(
        val name: String, val colWidthsPt: FloatArray, val rowHeightsPt: FloatArray,
        val cells: Map<Long, Cell>, val merges: List<IntArray>, val frozenRows: Int, val frozenCols: Int, val gridLines: Boolean = true,
    ) {
        val rows get() = rowHeightsPt.size
        val cols get() = colWidthsPt.size
        fun cell(r: Int, c: Int) = cells[key(r, c)]
    }

    fun key(r: Int, c: Int): Long = (r.toLong() shl 20) or c.toLong()

    const val MAX_ROWS = 2000
    const val MAX_COLS = 100

    fun read(file: File): List<Grid> = when (file.extension.lowercase()) {
        "xlsx" -> ZipFile(file).use { xlsx(it) }
        else -> xls(file)
    }

    /** Excel's column width (characters of the default font) in points. */
    fun widthPt(chars: Double): Float = ((chars * 7 + 5) * 0.75).toFloat()

    // ------------------------------------------------------------ number formats

    private val BUILTIN = mapOf(0 to "General", 1 to "0", 2 to "0.00", 3 to "#,##0", 4 to "#,##0.00", 9 to "0%", 10 to "0.00%",
        11 to "0.00E+00", 12 to "# ?/?", 14 to "d/m/yyyy", 15 to "d-mmm-yy", 16 to "d-mmm", 17 to "mmm-yy", 18 to "h:mm AM/PM",
        19 to "h:mm:ss AM/PM", 20 to "h:mm", 21 to "h:mm:ss", 22 to "d/m/yyyy h:mm", 37 to "#,##0 ;(#,##0)", 38 to "#,##0 ;[Red](#,##0)",
        39 to "#,##0.00;(#,##0.00)", 40 to "#,##0.00;[Red](#,##0.00)", 45 to "mm:ss", 46 to "[h]:mm:ss", 47 to "mmss.0", 48 to "##0.0E+0", 49 to "@")

    fun builtin(id: Int) = BUILTIN[id] ?: "General"

    private val BRACKETS = Regex("""\[[^\]]*]""")
    private val QUOTED = Regex(""""[^"]*"""")
    private val LITERAL = Regex(""""([^"]*)"""")
    private val DATE_LETTER = Regex("""[dmyhs]""", RegexOption.IGNORE_CASE)
    private val DATE_WORD = Regex("""\b(yy|dd|mmm|hh)""", RegexOption.IGNORE_CASE)

    /** A format code worked out once: kept in a map for the file, then used for every cell that has it. */
    class Code(code: String) {
        private val parts = code.split(';')
        private val signed = code.contains(';')
        private val positive by lazy { Section(parts[0]) }
        private val negative by lazy { if (parts.size > 1) Section(parts[1]) else positive }
        fun show(v: Double): String = (if (v < 0) negative else positive).show(v, signed)
    }

    private class Section(section: String) {
        private val clean = section.replace(BRACKETS, "").replace(QUOTED, "").replace("\\", "").replace("_.", "").replace("*", "")
        private val plain = clean.equals("General", true) || clean.isBlank() || clean.trim() == "@"
        private val date = if (!plain && (DATE_LETTER.containsMatchIn(clean) && !clean.contains('0') || DATE_WORD.containsMatchIn(clean)))
            DatePattern(section) else null
        private val literal = LITERAL.findAll(section).map { it.groupValues[1] }.toList()
        private val prefix = if (literal.isNotEmpty() && section.trim().startsWith("\"")) literal.first() else ""
        private val suffix = if (literal.isNotEmpty() && section.trim().endsWith("\"")) literal.last() else ""
        private val percent = '%' in clean
        private val brackets = section.contains('(')
        private val decimals = clean.substringAfter('.', "").takeWhile { it == '0' || it == '#' }.length
        private val number by lazy {
            java.text.DecimalFormat((if (clean.contains(",")) "#,##0" else "0") + (if (decimals > 0) "." + "0".repeat(decimals) else ""),
                java.text.DecimalFormatSymbols(java.util.Locale.ENGLISH))
        }

        fun show(v: Double, signed: Boolean): String {
            if (plain) return OfficeReader.number(v.toString())
            date?.let { return it.show(v) }
            val x = if (percent) v * 100 else v
            var s = number.format(if (v < 0 && signed) -x else x)
            if (v < 0 && signed && brackets) s = "($s)"
            return prefix + s + (if (percent) "%" else "") + suffix
        }
    }

    /** A number shown the way [code] says: General, decimals, thousands, percent, or a date / time. */
    fun format(v: Double, code: String, codes: MutableMap<String, Code> = HashMap()): String = codes.getOrPut(code) { Code(code) }.show(v)

    /** Days since 1899-12-30 (Excel's dates) shown with an Excel date pattern. */
    fun date(v: Double, code: String): String = DatePattern(code).show(v)

    private class DatePattern(code: String) {
        private val pat = code.replace(BRACKETS, "").replace("\\", "")
        private val ampm = pat.contains("AM/PM", true) || pat.contains("A/P", true)
        private val p = pat.replace("AM/PM", "\u0001", true).replace("A/P", "\u0001", true)

        /** m after h or before s means minutes. */
        private val minutes = BooleanArray(p.length) { k ->
            if (!p[k].equals('m', true)) return@BooleanArray false
            fun hms(c: Char) = c.lowercaseChar().let { it == 'h' || it == 'm' || it == 's' }
            var b = k - 1; while (b >= 0 && !hms(p[b])) b--
            var a = k; while (a < p.length && p[a].equals('m', true)) a++
            while (a < p.length && !hms(p[a])) a++
            b >= 0 && p[b].equals('h', true) || a < p.length && p[a].equals('s', true)
        }

        fun show(v: Double): String {
            val dt = java.time.LocalDateTime.of(1899, 12, 30, 0, 0).plusSeconds(Math.round(v * 86400))
            val sb = StringBuilder()
            var i = 0
            while (i < p.length) {
                val ch = p[i]
                var n = 1; while (i + n < p.length && p[i + n].equals(ch, true)) n++
                when (ch.lowercaseChar()) {
                    'y' -> sb.append(if (n <= 2) "%02d".format(dt.year % 100) else dt.year)
                    'm' -> if (minutes[i]) sb.append(if (n >= 2) "%02d".format(dt.minute) else dt.minute)
                        else sb.append(when (n) { 1 -> dt.monthValue.toString(); 2 -> "%02d".format(dt.monthValue)
                            3 -> dt.month.getDisplayName(java.time.format.TextStyle.SHORT, java.util.Locale.ENGLISH)
                            else -> dt.month.getDisplayName(java.time.format.TextStyle.FULL, java.util.Locale.ENGLISH) })
                    'd' -> sb.append(when (n) { 1 -> dt.dayOfMonth.toString(); 2 -> "%02d".format(dt.dayOfMonth)
                        3 -> dt.dayOfWeek.getDisplayName(java.time.format.TextStyle.SHORT, java.util.Locale.ENGLISH)
                        else -> dt.dayOfWeek.getDisplayName(java.time.format.TextStyle.FULL, java.util.Locale.ENGLISH) })
                    'h' -> { val h = if (ampm) (dt.hour % 12).let { if (it == 0) 12 else it } else dt.hour; sb.append(if (n >= 2) "%02d".format(h) else h) }
                    's' -> sb.append(if (n >= 2) "%02d".format(dt.second) else dt.second)
                    '\u0001' -> sb.append(if (dt.hour < 12) "AM" else "PM")
                    '"' -> { val e = p.indexOf('"', i + 1); if (e > i) { sb.append(p, i + 1, e); n = e - i + 1 } }
                    else -> sb.append(p, i, i + n)
                }
                i += n
            }
            return sb.toString()
        }
    }

    // ------------------------------------------------------------ Excel 2007+

    /** Excel's 64 indexed colours (the default palette). */
    private val INDEXED = intArrayOf(0x000000, 0xFFFFFF, 0xFF0000, 0x00FF00, 0x0000FF, 0xFFFF00, 0xFF00FF, 0x00FFFF,
        0x000000, 0xFFFFFF, 0xFF0000, 0x00FF00, 0x0000FF, 0xFFFF00, 0xFF00FF, 0x00FFFF, 0x800000, 0x008000, 0x000080, 0x808000,
        0x800080, 0x008080, 0xC0C0C0, 0x808080, 0x9999FF, 0x993366, 0xFFFFCC, 0xCCFFFF, 0x660066, 0xFF8080, 0x0066CC, 0xCCCCFF,
        0x000080, 0xFF00FF, 0xFFFF00, 0x00FFFF, 0x800080, 0x800000, 0x008080, 0x0000FF, 0x00CCFF, 0xCCFFFF, 0xCCFFCC, 0xFFFF99,
        0x99CCFF, 0xFF99CC, 0xCC99FF, 0xFFCC99, 0x3366FF, 0x33CCCC, 0x99CC00, 0xFFCC00, 0xFF9900, 0xFF6600, 0x666699, 0x969696,
        0x003366, 0x339966, 0x003300, 0x333300, 0x993300, 0x993366, 0x333399, 0x333333)

    private class Font(val bold: Boolean, val italic: Boolean, val underline: Boolean, val color: Int, val sizePt: Float, val name: String)

    private class Style(val fmt: String, val font: Font?, val fill: Int?, val border: IntArray, val align: Char, val vAlign: Char, val wrap: Boolean)

    private fun xlsx(z: ZipFile): List<Grid> {
        fun <T> stream(p: String, read: (java.io.InputStream) -> T): T? = z.getEntry(p)?.let { e -> z.getInputStream(e).use(read) }
        fun xml(p: String) = stream(p) { X.parse(it) }
        val themeColors = xml("xl/theme/theme1.xml")?.path("themeElements", "clrScheme")?.kids.orEmpty()
            .map { k -> (k.kid("srgbClr")?.a("val") ?: k.kid("sysClr")?.a("lastClr"))?.toLongOrNull(16)?.toInt()?.or(0xFF000000.toInt()) ?: Color.BLACK }
        // Excel's theme indexes swap the first two pairs: 0 = lt1, 1 = dk1, 2 = lt2, 3 = dk2
        val theme = if (themeColors.size >= 4) listOf(themeColors[1], themeColors[0], themeColors[3], themeColors[2]) + themeColors.drop(4) else themeColors
        fun color(x: X?, fallback: Int?): Int? {
            x ?: return fallback
            var c = x.a("rgb")?.let { it.takeLast(6).toLongOrNull(16)?.toInt()?.or(0xFF000000.toInt()) }
                ?: x.int("theme")?.let { theme.getOrNull(it) }
                ?: x.int("indexed")?.let { i -> if (i == 64) null else INDEXED.getOrNull(i)?.or(0xFF000000.toInt()) }
                ?: return fallback
            x.a("tint")?.toFloatOrNull()?.let { t -> c = androidx.core.graphics.ColorUtils.blendARGB(c, if (t > 0) Color.WHITE else Color.BLACK, kotlin.math.abs(t)) }
            return c
        }
        val st = xml("xl/styles.xml")
        val fmts = st?.kid("numFmts")?.all("numFmt").orEmpty().associate { (it.int("numFmtId") ?: -1) to it.a("formatCode").orEmpty() }
        val fonts = st?.kid("fonts")?.all("font").orEmpty().map { f ->
            Font(f.kid("b")?.let { it.a("val") != "0" } == true, f.kid("i")?.let { it.a("val") != "0" } == true, f.kid("u") != null,
                color(f.kid("color"), Color.BLACK) ?: Color.BLACK, f.kid("sz")?.a("val")?.toFloatOrNull() ?: 11f, f.kid("name")?.a("val") ?: "Calibri")
        }
        val fills = st?.kid("fills")?.all("fill").orEmpty().map { f -> f.kid("patternFill")?.takeIf { it.a("patternType") == "solid" }?.let { color(it.kid("fgColor"), null) } }
        val borders = st?.kid("borders")?.all("border").orEmpty().map { b ->
            IntArray(4) { i -> b.kid(listOf("top", "right", "bottom", "left")[i])?.takeIf { (it.a("style") ?: "none") != "none" }?.let { color(it.kid("color"), Color.BLACK) } ?: 0 }
        }
        val styles = st?.kid("cellXfs")?.all("xf").orEmpty().map { xf ->
            val al = xf.kid("alignment")
            Style((xf.int("numFmtId") ?: 0).let { fmts[it] ?: builtin(it) }, fonts.getOrNull(xf.int("fontId") ?: 0), fills.getOrNull(xf.int("fillId") ?: 0),
                borders.getOrNull(xf.int("borderId") ?: 0) ?: IntArray(4),
                when (al?.a("horizontal")) { "center", "centerContinuous" -> 'c'; "right" -> 'r'; "left" -> 'l'; else -> 'g' },
                when (al?.a("vertical")) { "center" -> 'c'; "top" -> 't'; else -> 'b' }, al?.a("wrapText") == "1")
        }
        // a shared string is its text, or its rich-text runs' texts (phonetic guides left out); one <si> at a time
        val shared = ArrayList<String>()
        stream("xl/sharedStrings.xml") { input ->
            val p = X.parser(input)
            while (p.next() != XmlPullParser.END_DOCUMENT) if (p.eventType == XmlPullParser.START_TAG && p.name.substringAfter(':') == "si") {
                val si = X.build(p)
                shared.add(si.kid("t")?.text ?: si.all("r").joinToString("") { r -> r.kid("t")?.text.orEmpty() })
            }
        }
        val wb = xml("xl/workbook.xml") ?: return emptyList()
        val relsX = xml("xl/_rels/workbook.xml.rels")
        val rels = relsX?.all("Relationship").orEmpty().associate { (it.a("Id") ?: "") to OfficeReader.resolve("xl", it.a("Target").orEmpty()) }
        return wb.kid("sheets")?.all("sheet").orEmpty().filter { (it.a("state") ?: "visible") == "visible" }.mapNotNull { sh ->
            val path = rels[sh.rel()] ?: return@mapNotNull null
            if (z.getEntry(path) == null) return@mapNotNull null
            val codes = HashMap<String, Code>()
            val cells = HashMap<Long, Cell>()
            var maxR = 0; var maxC = 0
            val rowH = HashMap<Int, Float>()
            var r = 0
            fun row(row: X) {
                row.a("ht")?.toFloatOrNull()?.let { rowH[r - 1] = it }
                if (row.a("hidden") == "1") rowH[r - 1] = 0f
                var c = -1
                for (cell in row.kids) {
                    if (cell.name != "c") continue
                    c = cell.a("r")?.let { OfficeReader.column(it) } ?: (c + 1)
                    if (c >= MAX_COLS) continue
                    val s = styles.getOrNull(cell.int("s") ?: 0)
                    val v = cell.kid("v")?.text.orEmpty()
                    val t = cell.a("t").orEmpty()
                    val isNum = t.isEmpty() || t == "n"
                    val shown = when (t) {
                        "s" -> v.toIntOrNull()?.let { shared.getOrNull(it) }.orEmpty()
                        "inlineStr" -> cell.deep("t").joinToString("") { it.text }
                        "b" -> if (v == "1") "TRUE" else "FALSE"
                        "str", "e" -> v
                        else -> v.toDoubleOrNull()?.let { format(it, s?.fmt ?: "General", codes) } ?: v
                    }
                    val f = s?.font
                    val hasLook = s != null && (s.fill != null || s.border.any { it != 0 })
                    if (shown.isEmpty() && !hasLook) continue
                    cells[key(r - 1, c)] = Cell(shown, f?.bold == true, f?.italic == true, f?.underline == true, f?.color ?: Color.BLACK, s?.fill,
                        f?.sizePt ?: 11f, s?.align ?: 'g', s?.vAlign ?: 'b', s?.wrap == true, isNum && v.isNotEmpty(),
                        s?.border ?: IntArray(4), f?.name ?: "Calibri")
                    maxR = maxOf(maxR, r); maxC = maxOf(maxC, c + 1)
                }
            }
            // the sheet is read off the stream a row at a time; rows past MAX_ROWS are only stepped over
            val parts = HashMap<String, X>()
            stream(path) { input ->
                val p = X.parser(input)
                var depth = 0
                var inData = false
                var full = false
                while (p.next() != XmlPullParser.END_DOCUMENT) when (p.eventType) {
                    XmlPullParser.START_TAG -> {
                        val name = p.name.substringAfter(':')
                        when {
                            depth == 1 && name == "sheetData" -> { inData = true; depth++ }
                            depth == 2 && inData && name == "row" -> {
                                if (!full) { r = with(OfficeReader) { p.attr("r") }?.toIntOrNull() ?: (r + 1); full = r > MAX_ROWS }
                                if (full) OfficeReader.skip(p) else row(X.build(p))
                            }
                            depth == 1 && (name == "sheetFormatPr" || name == "cols" || name == "mergeCells" || name == "sheetViews") ->
                                X.build(p).let { if (name !in parts) parts[name] = it }
                            depth == 0 -> depth++
                            else -> OfficeReader.skip(p)
                        }
                    }
                    XmlPullParser.END_TAG -> { depth--; if (depth == 1) inData = false }
                }
            }
            val fmtPr = parts["sheetFormatPr"]
            val defW = widthPt(fmtPr?.a("defaultColWidth")?.toDoubleOrNull() ?: ((fmtPr?.a("baseColWidth")?.toDoubleOrNull() ?: 8.0) + 0.43))
            val defH = fmtPr?.a("defaultRowHeight")?.toFloatOrNull() ?: 15f
            val widths = FloatArray(maxOf(maxC, 1)) { defW }
            for (col in parts["cols"]?.all("col").orEmpty()) {
                val w = if (col.a("hidden") == "1") 0f else col.a("width")?.toDoubleOrNull()?.let { widthPt(it - 0.71) } ?: continue
                for (i in ((col.int("min") ?: 1) - 1) until minOf(col.int("max") ?: 0, widths.size)) widths[i] = w
            }
            val heights = FloatArray(maxOf(maxR, 1)) { rowH[it] ?: defH }
            val merges = parts["mergeCells"]?.all("mergeCell").orEmpty().mapNotNull { m ->
                val parts = m.a("ref")?.split(':') ?: return@mapNotNull null
                if (parts.size != 2) return@mapNotNull null
                intArrayOf(rowOf(parts[0]), OfficeReader.column(parts[0]), rowOf(parts[1]), OfficeReader.column(parts[1]))
            }
            val view = parts["sheetViews"]?.kid("sheetView")
            val pane = view?.kid("pane")?.takeIf { it.a("state") == "frozen" || it.a("state") == "frozenSplit" }
            Grid(sh.a("name") ?: "Sheet", widths, heights, cells, merges, pane?.a("ySplit")?.toFloatOrNull()?.toInt() ?: 0,
                pane?.a("xSplit")?.toFloatOrNull()?.toInt() ?: 0, view?.a("showGridLines") != "0")
        }
    }

    private fun rowOf(ref: String) = (ref.dropWhile { it.isLetter() }.toIntOrNull() ?: 1) - 1

    // ------------------------------------------------------------ Excel 97-2003

    private fun xls(file: File): List<Grid> = file.inputStream().use { s ->
        org.apache.poi.hssf.usermodel.HSSFWorkbook(s).use { wb ->
            val fmt = org.apache.poi.ss.usermodel.DataFormatter()
            val eval = wb.creationHelper.createFormulaEvaluator()
            val palette = wb.customPalette
            fun col(idx: Short): Int? = palette.getColor(idx)?.triplet?.let { t -> Color.rgb(t[0].toInt(), t[1].toInt(), t[2].toInt()) }
            (0 until wb.numberOfSheets).filter { !wb.isSheetHidden(it) && !wb.isSheetVeryHidden(it) }.map { i ->
                val sh = wb.getSheetAt(i)
                val last = minOf(sh.lastRowNum, MAX_ROWS - 1)
                val cells = HashMap<Long, Cell>()
                var maxC = 0
                val heights = FloatArray(last + 1) { r -> sh.getRow(r)?.let { if (it.zeroHeight) 0f else it.heightInPoints } ?: sh.defaultRowHeightInPoints }
                for (r in 0..last) {
                    val row = sh.getRow(r) ?: continue
                    for (c in 0 until minOf(row.lastCellNum.toInt().coerceAtLeast(0), MAX_COLS)) {
                        val cell = row.getCell(c) ?: continue
                        val st = cell.cellStyle
                        val font = wb.getFontAt(st.fontIndex)
                        val text = try { fmt.formatCellValue(cell, eval) } catch (_: Exception) { fmt.formatCellValue(cell) }
                        val fill = if (st.fillPattern == org.apache.poi.ss.usermodel.FillPatternType.SOLID_FOREGROUND) col(st.fillForegroundColor) else null
                        val b = IntArray(4)
                        if (st.borderTop != org.apache.poi.ss.usermodel.BorderStyle.NONE) b[0] = col(st.topBorderColor) ?: Color.BLACK
                        if (st.borderRight != org.apache.poi.ss.usermodel.BorderStyle.NONE) b[1] = col(st.rightBorderColor) ?: Color.BLACK
                        if (st.borderBottom != org.apache.poi.ss.usermodel.BorderStyle.NONE) b[2] = col(st.bottomBorderColor) ?: Color.BLACK
                        if (st.borderLeft != org.apache.poi.ss.usermodel.BorderStyle.NONE) b[3] = col(st.leftBorderColor) ?: Color.BLACK
                        if (text.isEmpty() && fill == null && b.all { it == 0 }) continue
                        val numeric = cell.cellType == org.apache.poi.ss.usermodel.CellType.NUMERIC ||
                            (cell.cellType == org.apache.poi.ss.usermodel.CellType.FORMULA && cell.cachedFormulaResultType == org.apache.poi.ss.usermodel.CellType.NUMERIC)
                        cells[key(r, c)] = Cell(text, font.bold, font.italic, font.underline.toInt() != 0,
                            col(font.color)?.takeIf { font.color.toInt() != 0x7FFF } ?: Color.BLACK, fill, font.fontHeightInPoints.toFloat(),
                            when (st.alignment) { org.apache.poi.ss.usermodel.HorizontalAlignment.CENTER, org.apache.poi.ss.usermodel.HorizontalAlignment.CENTER_SELECTION -> 'c'
                                org.apache.poi.ss.usermodel.HorizontalAlignment.RIGHT -> 'r'; org.apache.poi.ss.usermodel.HorizontalAlignment.LEFT -> 'l'; else -> 'g' },
                            when (st.verticalAlignment) { org.apache.poi.ss.usermodel.VerticalAlignment.CENTER -> 'c'; org.apache.poi.ss.usermodel.VerticalAlignment.TOP -> 't'; else -> 'b' },
                            st.wrapText, numeric, b, font.fontName ?: "Arial")
                        maxC = maxOf(maxC, c + 1)
                    }
                }
                val widths = FloatArray(maxOf(maxC, 1)) { c -> if (sh.isColumnHidden(c)) 0f else widthPt(sh.getColumnWidth(c) / 256.0 - 0.71) }
                val merges = (0 until sh.numMergedRegions).map { k -> sh.getMergedRegion(k).let { intArrayOf(it.firstRow, it.firstColumn, it.lastRow, it.lastColumn) } }
                val pane = sh.paneInformation?.takeIf { it.isFreezePane }
                Grid(sh.sheetName, widths, if (heights.isEmpty()) floatArrayOf(15f) else heights, cells, merges,
                    pane?.horizontalSplitPosition?.toInt() ?: 0, pane?.verticalSplitPosition?.toInt() ?: 0, sh.isDisplayGridlines)
            }
        }
    }
}
