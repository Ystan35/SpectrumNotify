package my.spectrum.notify

import org.xmlpull.v1.XmlPullParser
import java.io.File
import java.util.zip.ZipFile

/**
 * A reading view of Office files (R10): not the exact layout, but the text, headings, lists, tables and pictures of a
 * document, the grid of each sheet, and each slide's text and pictures. Word, Excel and PowerPoint 2007 and later are
 * zipped XML and are read here with Android's own parts; the 97-2003 formats go through [LegacyOffice] (Apache POI).
 * Nothing leaves the phone.
 */
object OfficeReader {
    /** One piece of a document or slide, in reading order. */
    sealed class Block {
        class Heading(val text: String, val level: Int) : Block()
        /** [bold] / [italic] are ranges of [text]. */
        class Para(val text: String, val bold: List<IntRange> = emptyList(), val italic: List<IntRange> = emptyList()) : Block()
        class Bullet(val text: String, val level: Int) : Block()
        class Table(val rows: List<List<String>>) : Block()
        class Picture(val bytes: ByteArray) : Block()
        /** A slide starts: "Slide 3". */
        class Slide(val number: Int, val title: String) : Block()
    }

    class Sheet(val name: String, val rows: List<List<String>>)

    /** A read file: blocks to show one after the other, or sheets to show as tabs. */
    class Doc(val blocks: List<Block> = emptyList(), val sheets: List<Sheet> = emptyList(), val note: String = "")

    const val MAX_ROWS = 1000
    const val MAX_COLS = 60

    /** The kinds this viewer reads, by file extension. */
    val READS = setOf("docx", "xlsx", "pptx", "doc", "xls", "ppt")

    fun read(file: File): Doc = when (file.extension.lowercase()) {
        "docx" -> ZipFile(file).use { docx(it) }
        "xlsx" -> ZipFile(file).use { xlsx(it) }
        "pptx" -> ZipFile(file).use { pptx(it) }
        "doc", "xls", "ppt" -> LegacyOffice.read(file)
        else -> throw IllegalArgumentException("Not a file this viewer reads: ${file.extension}")
    }

    // ------------------------------------------------------------ XML helpers

    private fun ZipFile.bytes(path: String): ByteArray? = getEntry(path)?.let { e -> getInputStream(e).use { it.readBytes() } }

    /** [read] over a parser on the part's own stream; null when the file has no such part. */
    private inline fun <T> ZipFile.part(path: String, read: (XmlPullParser) -> T): T? =
        getEntry(path)?.let { e -> getInputStream(e).use { read(X.parser(it)) } }

    /** "w:p" → "p": prefixes are conventional, not fixed. */
    private val XmlPullParser.local: String get() = name.substringAfter(':')
    internal fun XmlPullParser.attr(local: String): String? {
        // compared in place: no new string for every attribute of every element
        for (i in 0 until attributeCount) {
            val n = getAttributeName(i)
            val at = n.length - local.length
            if (at >= 0 && n.endsWith(local) && (at == 0 || n[at - 1] == ':')) return getAttributeValue(i)
        }
        return null
    }

    /** The relationship id ("r:id") of an element; plain "id" is something else (a slide's number). */
    private fun XmlPullParser.relId(): String? =
        (0 until attributeCount).firstOrNull { getAttributeName(it).let { n -> ':' in n && n.substringAfter(':') == "id" } }?.let { getAttributeValue(it) }

    /** Relationship id → part path, from a .rels file, resolved against [base] (the folder of the part). */
    private fun rels(z: ZipFile, relsPath: String, base: String): Map<String, String> {
        val out = HashMap<String, String>()
        z.part(relsPath) { p ->
            while (p.next() != XmlPullParser.END_DOCUMENT) {
                if (p.eventType == XmlPullParser.START_TAG && p.local == "Relationship") {
                    val id = p.attr("Id") ?: continue
                    val target = p.attr("Target") ?: continue
                    if (p.attr("TargetMode") == "External") continue
                    out[id] = resolve(base, target)
                }
            }
        }
        return out
    }

    /** "ppt/slides" + "../media/image1.png" → "ppt/media/image1.png"; a target starting with "/" is from the root. */
    internal fun resolve(base: String, target: String): String {
        if (target.startsWith("/")) return target.removePrefix("/")
        val parts = ArrayList(base.split('/').filter { it.isNotEmpty() })
        for (seg in target.split('/')) when (seg) { ".." -> if (parts.isNotEmpty()) parts.removeAt(parts.size - 1); ".", "" -> {}; else -> parts.add(seg) }
        return parts.joinToString("/")
    }

    // ------------------------------------------------------------ Word

    private fun docx(z: ZipFile): Doc {
        val entry = z.getEntry("word/document.xml") ?: return Doc(note = "This file has no text to show.")
        val media = rels(z, "word/_rels/document.xml.rels", "word")
        val out = ArrayList<Block>()
        val pictures = HashMap<String, ByteArray?>()   // one copy of a picture used again and again
        z.getInputStream(entry).use { input ->
        val p = X.parser(input)
        var tableDepth = 0
        val rows = ArrayList<List<String>>()
        var row = ArrayList<String>()
        val cell = StringBuilder()
        // the paragraph being read
        val text = StringBuilder()
        val bold = ArrayList<IntRange>(); val italic = ArrayList<IntRange>()
        var style = ""; var listLevel = -1
        var runBold = false; var runItalic = false; var runStart = 0
        val pics = ArrayList<ByteArray>()
        while (p.next() != XmlPullParser.END_DOCUMENT) {
            when (p.eventType) {
                XmlPullParser.START_TAG -> when (p.local) {
                    "tbl" -> { tableDepth++; if (tableDepth == 1) rows.clear() }
                    "tr" -> if (tableDepth == 1) row = ArrayList()
                    "tc" -> if (tableDepth == 1) cell.setLength(0)
                    "p" -> { text.setLength(0); bold.clear(); italic.clear(); style = ""; listLevel = -1; pics.clear() }
                    "pStyle" -> style = p.attr("val").orEmpty()
                    "ilvl" -> listLevel = p.attr("val")?.toIntOrNull() ?: 0
                    "numPr" -> if (listLevel < 0) listLevel = 0
                    "r" -> { runBold = false; runItalic = false; runStart = text.length }
                    "b" -> runBold = p.attr("val").let { it == null || it == "1" || it == "true" }
                    "i" -> runItalic = p.attr("val").let { it == null || it == "1" || it == "true" }
                    "t" -> text.append(p.nextText())
                    "tab" -> text.append('\t')
                    "br", "cr" -> text.append('\n')
                    "blip" -> p.attr("embed")?.let { media[it] }?.let { m -> pictures.getOrPut(m) { z.bytes(m) } }?.let { pics.add(it) }
                }
                XmlPullParser.END_TAG -> when (p.local) {
                    "r" -> {
                        if (runBold && text.length > runStart) bold.add(runStart until text.length)
                        if (runItalic && text.length > runStart) italic.add(runStart until text.length)
                    }
                    "p" -> {
                        val t = text.toString().trimEnd()
                        if (tableDepth > 0) { if (cell.isNotEmpty() && t.isNotEmpty()) cell.append('\n'); cell.append(t) }
                        else {
                            val h = headingLevel(style)
                            when {
                                t.isEmpty() -> {}
                                h != null -> out.add(Block.Heading(t, h))
                                listLevel >= 0 -> out.add(Block.Bullet(t, listLevel))
                                else -> out.add(Block.Para(t, bold.toList(), italic.toList()))
                            }
                        }
                        pics.forEach { out.add(Block.Picture(it)) }
                    }
                    "tc" -> if (tableDepth == 1) row.add(cell.toString())
                    "tr" -> if (tableDepth == 1 && rows.size < MAX_ROWS) rows.add(row)
                    "tbl" -> { if (tableDepth == 1 && rows.isNotEmpty()) out.add(Block.Table(rows.toList())); tableDepth-- }
                }
            }
        }
        }
        return Doc(out)
    }

    /** "Heading2" → 2, "Title" → 0, "Subtitle" → 1; null for body text. */
    internal fun headingLevel(style: String): Int? {
        val s = style.lowercase()
        return when {
            s == "title" -> 0
            s == "subtitle" -> 1
            s.startsWith("heading") -> s.removePrefix("heading").trim().toIntOrNull()?.coerceIn(1, 6) ?: 1
            else -> null
        }
    }

    // ------------------------------------------------------------ Excel

    private fun xlsx(z: ZipFile): Doc {
        val shared = ArrayList<String>()
        z.part("xl/sharedStrings.xml") { p ->
            val si = StringBuilder()
            while (p.next() != XmlPullParser.END_DOCUMENT) when (p.eventType) {
                XmlPullParser.START_TAG -> when (p.local) { "si" -> si.setLength(0); "t" -> si.append(p.nextText()); "rPh" -> skip(p) }
                XmlPullParser.END_TAG -> if (p.local == "si") shared.add(si.toString())
            }
        }
        val sheetRels = rels(z, "xl/_rels/workbook.xml.rels", "xl")
        val sheets = ArrayList<Pair<String, String>>()
        z.part("xl/workbook.xml") { p ->
            while (p.next() != XmlPullParser.END_DOCUMENT) if (p.eventType == XmlPullParser.START_TAG && p.local == "sheet") {
                val path = p.relId()?.let { sheetRels[it] } ?: continue
                if (p.attr("state") == "hidden" || p.attr("state") == "veryHidden") continue
                sheets.add((p.attr("name") ?: "Sheet") to path)
            }
        }
        return Doc(sheets = sheets.mapNotNull { (name, path) -> z.part(path) { Sheet(name, sheetRows(it, shared)) } })
    }

    internal fun skip(p: XmlPullParser) { var d = 1; while (d > 0) when (p.next()) { XmlPullParser.START_TAG -> d++; XmlPullParser.END_TAG -> d-- } }

    /** "B12" → column 1 (A = 0). */
    internal fun column(ref: String): Int = ref.takeWhile { it.isLetter() }.uppercase().fold(0) { acc, ch -> acc * 26 + (ch - 'A' + 1) } - 1

    private fun sheetRows(p: XmlPullParser, shared: List<String>): List<List<String>> {
        val rows = java.util.TreeMap<Int, MutableMap<Int, String>>()
        var r = 0; var c = 0; var type = ""; var value = ""
        while (p.next() != XmlPullParser.END_DOCUMENT) {
            when (p.eventType) {
                XmlPullParser.START_TAG -> when (p.local) {
                    "row" -> { r = (p.attr("r")?.toIntOrNull() ?: (r + 1)); if (r > MAX_ROWS) skip(p) }
                    "c" -> { c = p.attr("r")?.let { column(it) } ?: (c + 1); type = p.attr("t").orEmpty(); value = "" }
                    "v" -> value = p.nextText()
                    "t" -> value += p.nextText()   // inline strings
                }
                XmlPullParser.END_TAG -> if (p.local == "c" && r in 1..MAX_ROWS && c in 0 until MAX_COLS) {
                    val shown = when (type) {
                        "s" -> value.toIntOrNull()?.let { shared.getOrNull(it) }.orEmpty()
                        "b" -> if (value == "1") "TRUE" else "FALSE"
                        else -> number(value)
                    }
                    if (shown.isNotEmpty()) rows.getOrPut(r) { HashMap() }[c] = shown
                }
            }
        }
        if (rows.isEmpty()) return emptyList()
        val width = rows.values.maxOf { it.keys.max() } + 1
        val last = rows.lastKey()
        return (1..last).map { i -> rows[i].let { m -> (0 until width).map { m?.get(it).orEmpty() } } }
    }

    /** "18.5" stays, "3.0000000000000004" becomes "3" (Excel's float noise). */
    internal fun number(v: String): String {
        val d = v.toDoubleOrNull() ?: return v
        if (d == Math.rint(d) && kotlin.math.abs(d) < 1e15) return d.toLong().toString()
        return java.math.BigDecimal(d).round(java.math.MathContext(12)).stripTrailingZeros().toPlainString()
    }

    // ------------------------------------------------------------ PowerPoint

    private fun pptx(z: ZipFile): Doc {
        val presRels = rels(z, "ppt/_rels/presentation.xml.rels", "ppt")
        val order = ArrayList<String>()
        z.part("ppt/presentation.xml") { p ->
            while (p.next() != XmlPullParser.END_DOCUMENT) if (p.eventType == XmlPullParser.START_TAG && p.local == "sldId")
                p.relId()?.let { presRels[it] }?.let { order.add(it) }
        }
        val out = ArrayList<Block>()
        val pictures = HashMap<String, ByteArray?>()
        order.forEachIndexed { i, path ->
            val entry = z.getEntry(path) ?: return@forEachIndexed
            val dir = path.substringBeforeLast('/')
            val media = rels(z, "$dir/_rels/${path.substringAfterLast('/')}.rels", dir)
            var title = ""; var isTitle = false
            val body = ArrayList<Block>()
            val para = StringBuilder()
            var level = 0
            z.getInputStream(entry).use { input ->
            val p = X.parser(input)
            while (p.next() != XmlPullParser.END_DOCUMENT) {
                when (p.eventType) {
                    XmlPullParser.START_TAG -> when (p.local) {
                        "sp" -> isTitle = false
                        "ph" -> if (p.attr("type") in setOf("title", "ctrTitle")) isTitle = true
                        "p" -> { para.setLength(0); level = 0 }
                        "pPr" -> level = p.attr("lvl")?.toIntOrNull() ?: 0
                        "t" -> para.append(p.nextText())
                        "br" -> para.append('\n')
                        "blip" -> p.attr("embed")?.let { media[it] }?.let { m -> pictures.getOrPut(m) { z.bytes(m) } }?.let { body.add(Block.Picture(it)) }
                    }
                    XmlPullParser.END_TAG -> if (p.local == "p") {
                        val t = para.toString().trim()
                        if (t.isNotEmpty()) {
                            if (isTitle) title = if (title.isEmpty()) t else "$title $t"
                            else body.add(if (level > 0) Block.Bullet(t, level - 1) else Block.Para(t))
                        }
                    }
                }
            }
            }
            out.add(Block.Slide(i + 1, title))
            out.addAll(body)
        }
        return Doc(out, note = if (order.isEmpty()) "This file has no slides to show." else "")
    }
}
