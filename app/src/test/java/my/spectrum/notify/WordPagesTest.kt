package my.spectrum.notify

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** R10: Word files laid out as pages (page view). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class WordPagesTest {
    private val dir = java.nio.file.Files.createTempDirectory("word").toFile()
    private val W = "xmlns:w=\"w\" xmlns:r=\"r\""

    private fun docx(body: String, extra: Map<String, String> = emptyMap()): File = File(dir, "t.docx").also { f ->
        ZipOutputStream(f.outputStream()).use { z ->
            fun put(p: String, s: String) { z.putNextEntry(ZipEntry(p)); z.write(s.toByteArray()); z.closeEntry() }
            put("word/document.xml", "<w:document $W><w:body>$body<w:sectPr><w:pgSz w:w=\"11906\" w:h=\"16838\"/><w:pgMar w:top=\"1440\" w:bottom=\"1440\" w:left=\"1800\" w:right=\"1800\"/></w:sectPr></w:body></w:document>")
            for ((k, v) in extra) put(k, v)
        }
    }

    private fun texts(p: Draw.Page) = p.items.filterIsInstance<Draw.TextBox>().flatMap { b -> b.paras.map { it.text } }

    @Test fun pageSizeStylesNumberingAndBreaks() {
        val styles = """<w:styles $W><w:docDefaults><w:rPrDefault><w:rPr><w:sz w:val="22"/></w:rPr></w:rPrDefault></w:docDefaults>
            <w:style w:type="paragraph" w:default="1" w:styleId="Normal"><w:pPr><w:spacing w:after="160"/></w:pPr></w:style>
            <w:style w:type="paragraph" w:styleId="Heading1"><w:basedOn w:val="Normal"/><w:pPr><w:jc w:val="center"/></w:pPr><w:rPr><w:b/><w:sz w:val="32"/><w:color w:val="2F5496"/></w:rPr></w:style></w:styles>"""
        val numbering = """<w:numbering $W><w:abstractNum w:abstractNumId="0"><w:lvl w:ilvl="0"><w:start w:val="1"/><w:numFmt w:val="decimal"/><w:lvlText w:val="%1."/></w:lvl>
            <w:lvl w:ilvl="1"><w:start w:val="1"/><w:numFmt w:val="lowerLetter"/><w:lvlText w:val="(%2)"/></w:lvl></w:abstractNum>
            <w:abstractNum w:abstractNumId="1"><w:lvl w:ilvl="0"><w:numFmt w:val="bullet"/><w:lvlText w:val="&#xF0B7;"/></w:lvl></w:abstractNum>
            <w:num w:numId="1"><w:abstractNumId w:val="0"/></w:num><w:num w:numId="2"><w:abstractNumId w:val="1"/></w:num></w:numbering>"""
        fun li(id: Int, lvl: Int, t: String) = """<w:p><w:pPr><w:numPr><w:ilvl w:val="$lvl"/><w:numId w:val="$id"/></w:numPr></w:pPr><w:r><w:t>$t</w:t></w:r></w:p>"""
        val f = docx("""<w:p><w:pPr><w:pStyle w:val="Heading1"/></w:pPr><w:r><w:t>Lab 5</w:t></w:r></w:p>
            ${li(1, 0, "Open")}${li(1, 1, "Read")}${li(1, 1, "Check")}${li(1, 0, "Submit")}${li(2, 0, "Point")}
            <w:p><w:r><w:t>Before</w:t></w:r><w:r><w:br w:type="page"/></w:r><w:r><w:t>After</w:t></w:r></w:p>""",
            mapOf("word/styles.xml" to styles, "word/numbering.xml" to numbering))
        val pages = WordPages.read(f)
        assertEquals(2, pages.size)
        assertEquals(595.3f, pages[0].widthPt, 0.5f)
        val boxes = pages[0].items.filterIsInstance<Draw.TextBox>()
        boxes[0].paras[0].let { p ->
            assertEquals("Lab 5", p.text); assertEquals(android.text.Layout.Alignment.ALIGN_CENTER, p.align)
            p.runs[0].let { assertTrue(it.bold); assertEquals(16f, it.sizePt, 0.01f); assertEquals(0xFF2F5496.toInt(), it.color) }
        }
        assertEquals(90f, boxes[0].box.left, 0.5f)   // 1800 twips left margin
        assertEquals(listOf("1.", "(a)", "(b)", "2.", "•"), boxes.drop(1).take(5).map { it.paras[0].bullet })
        assertEquals(listOf("Before"), texts(pages[0]).takeLast(1))
        assertEquals(listOf("After"), texts(pages[1]))
    }

    @Test fun tablesSpansMergesAndLongTextFlows() {
        val cell = { t: String, pr: String -> """<w:tc><w:tcPr>$pr</w:tcPr><w:p><w:r><w:t>$t</w:t></w:r></w:p></w:tc>""" }
        val table = """<w:tbl><w:tblPr><w:tblBorders><w:top w:val="single" w:color="000000"/></w:tblBorders></w:tblPr>
            <w:tblGrid><w:gridCol w:w="2000"/><w:gridCol w:w="2000"/><w:gridCol w:w="2000"/></w:tblGrid>
            <w:tr>${cell("A", "<w:shd w:fill=\"D9E2F3\"/>")}${cell("B and C", "<w:gridSpan w:val=\"2\"/>")}</w:tr>
            <w:tr>${cell("tall", "<w:vMerge w:val=\"restart\"/>")}${cell("1", "")}${cell("2", "")}</w:tr>
            <w:tr>${cell("", "<w:vMerge/>")}${cell("3", "")}${cell("4", "")}</w:tr></w:tbl>"""
        val long = (1..60).joinToString("") { "<w:p><w:r><w:t>Paragraph $it of the lab sheet, long enough to take a line or two on an A4 page in eleven point text.</w:t></w:r></w:p>" }
        val pages = WordPages.read(docx(table + long))
        val cells = pages[0].items.filterIsInstance<Draw.TextBox>().filter { b -> b.paras.any { it.text in setOf("A", "B and C") } }
        assertEquals(100f, cells.first { it.paras[0].text == "A" }.box.width(), 0.5f)
        assertEquals(200f, cells.first { it.paras[0].text == "B and C" }.box.width(), 0.5f)
        assertEquals(0xFFD9E2F3.toInt(), cells.first { it.paras[0].text == "A" }.fill)
        assertTrue(pages[0].items.any { it is Draw.Line })
        // 60 paragraphs do not fit on one page, and none is lost or doubled
        assertTrue(pages.size >= 2)
        val all = pages.flatMap { texts(it) }.filter { it.startsWith("Paragraph") }.joinToString(" ")
        for (i in 1..60) assertTrue("paragraph $i", "Paragraph $i of" in all)
        for (p in pages) for (b in p.items) assertTrue(b.box.bottom <= p.heightPt - 72f + 3f || b is Draw.Line)
    }

    @Test fun bulletsAndNumbers() {
        assertEquals("•", WordPages.bulletChar(""))
        assertEquals("◦", WordPages.bulletChar("o"))
        assertEquals("iv", WordPages.fmtNumber(4, "lowerRoman"))
        assertEquals("AA", WordPages.fmtNumber(27, "upperLetter"))
    }
}
