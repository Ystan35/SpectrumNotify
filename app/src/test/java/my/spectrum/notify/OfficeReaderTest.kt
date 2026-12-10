package my.spectrum.notify

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** R10: the reading view of Word, Excel and PowerPoint files, new and 97-2003. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
class OfficeReaderTest {
    private val dir = java.nio.file.Files.createTempDirectory("office").toFile()
    private val png = android.util.Base64.decode("iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVR42mNk+M9QDwADhgGAWjR9awAAAABJRU5ErkJggg==", 0)

    private fun zip(name: String, parts: Map<String, Any>): File = File(dir, name).also { f ->
        ZipOutputStream(f.outputStream()).use { z ->
            for ((p, v) in parts) { z.putNextEntry(ZipEntry(p)); z.write(if (v is ByteArray) v else v.toString().toByteArray()); z.closeEntry() }
        }
    }
    private val W = "xmlns:w=\"http://schemas.openxmlformats.org/wordprocessingml/2006/main\" xmlns:r=\"http://schemas.openxmlformats.org/officeDocument/2006/relationships\" xmlns:a=\"http://schemas.openxmlformats.org/drawingml/2006/main\""

    @Test fun wordHeadingsListsBoldTablesAndPictures() {
        val f = zip("lab.docx", mapOf(
            "word/document.xml" to """<w:document $W><w:body>
                <w:p><w:pPr><w:pStyle w:val="Heading1"/></w:pPr><w:r><w:t>Lab 5: Loops</w:t></w:r></w:p>
                <w:p><w:r><w:rPr><w:b/></w:rPr><w:t>Task 1.</w:t></w:r><w:r><w:t xml:space="preserve"> Read ten integers.</w:t></w:r></w:p>
                <w:p><w:pPr><w:numPr><w:ilvl w:val="1"/></w:numPr></w:pPr><w:r><w:t>Use an array</w:t></w:r></w:p>
                <w:tbl><w:tr><w:tc><w:p><w:r><w:t>Task</w:t></w:r></w:p></w:tc><w:tc><w:p><w:r><w:t>Marks</w:t></w:r></w:p></w:tc></w:tr>
                       <w:tr><w:tc><w:p><w:r><w:t>1</w:t></w:r></w:p></w:tc><w:tc><w:p><w:r><w:t>10</w:t></w:r></w:p></w:tc></w:tr></w:tbl>
                <w:p><w:r><w:drawing><a:blip r:embed="rId5"/></w:drawing></w:r></w:p>
                </w:body></w:document>""",
            "word/_rels/document.xml.rels" to """<Relationships><Relationship Id="rId5" Target="media/image1.png"/><Relationship Id="rId9" Target="https://x" TargetMode="External"/></Relationships>""",
            "word/media/image1.png" to png))
        val b = OfficeReader.read(f).blocks
        assertEquals("Lab 5: Loops", (b[0] as OfficeReader.Block.Heading).text)
        (b[1] as OfficeReader.Block.Para).let { assertEquals("Task 1. Read ten integers.", it.text); assertEquals(listOf(0..6), it.bold) }
        (b[2] as OfficeReader.Block.Bullet).let { assertEquals("Use an array", it.text); assertEquals(1, it.level) }
        assertEquals(listOf(listOf("Task", "Marks"), listOf("1", "10")), (b[3] as OfficeReader.Block.Table).rows)
        assertTrue(b[4] is OfficeReader.Block.Picture)
    }

    @Test fun excelSheetsSharedStringsAndGaps() {
        val f = zip("marks.xlsx", mapOf(
            "xl/workbook.xml" to """<workbook xmlns:r="r"><sheets><sheet name="Marks" r:id="rId1"/><sheet name="Hidden" state="hidden" r:id="rId2"/><sheet name="Notes" r:id="rId3"/></sheets></workbook>""",
            "xl/_rels/workbook.xml.rels" to """<Relationships><Relationship Id="rId1" Target="worksheets/sheet1.xml"/><Relationship Id="rId2" Target="worksheets/sheet2.xml"/><Relationship Id="rId3" Target="/xl/worksheets/sheet3.xml"/></Relationships>""",
            "xl/sharedStrings.xml" to """<sst><si><t>Matric no.</t></si><si><r><t>Quiz</t></r><r><t xml:space="preserve"> 1</t></r></si></sst>""",
            "xl/worksheets/sheet1.xml" to """<worksheet><sheetData>
                <row r="1"><c r="A1" t="s"><v>0</v></c><c r="B1" t="s"><v>1</v></c></row>
                <row r="3"><c r="A3" t="inlineStr"><is><t>U2101234</t></is></c><c r="C3"><v>8.0000000000000002</v></c><c r="D3"><f>B3+C3</f><v>17.5</v></c></row>
                </sheetData></worksheet>""",
            "xl/worksheets/sheet2.xml" to "<worksheet/>",
            "xl/worksheets/sheet3.xml" to "<worksheet><sheetData/></worksheet>"))
        val s = OfficeReader.read(f).sheets
        assertEquals(listOf("Marks", "Notes"), s.map { it.name })
        assertEquals(listOf("Matric no.", "Quiz 1", "", ""), s[0].rows[0])
        assertEquals(listOf("", "", "", ""), s[0].rows[1])
        assertEquals(listOf("U2101234", "", "8", "17.5"), s[0].rows[2])
        assertTrue(s[1].rows.isEmpty())
    }

    @Test fun powerPointSlidesInOrderWithTitlesAndPictures() {
        val sp = { title: String, body: String -> """<p:sld xmlns:p="p" xmlns:a="a" xmlns:r="r"><p:cSld><p:spTree>
            <p:sp><p:nvSpPr><p:nvPr><p:ph type="title"/></p:nvPr></p:nvSpPr><p:spPr><a:xfrm><a:off x="0" y="0"/><a:ext cx="9144000" cy="1000000"/></a:xfrm></p:spPr><p:txBody><a:p><a:r><a:t>$title</a:t></a:r></a:p></p:txBody></p:sp>
            <p:sp><p:nvSpPr><p:nvPr/></p:nvSpPr><p:txBody><a:p><a:r><a:t>$body</a:t></a:r></a:p><a:p><a:pPr lvl="1"/><a:r><a:t>detail</a:t></a:r></a:p></p:txBody></p:sp>
            <p:pic><p:blipFill><a:blip r:embed="rId2"/></p:blipFill><p:spPr><a:xfrm><a:off x="12700" y="12700"/><a:ext cx="1270000" cy="635000"/></a:xfrm></p:spPr></p:pic>
            </p:spTree></p:cSld></p:sld>""" }
        val f = zip("week5.pptx", mapOf(
            "ppt/presentation.xml" to """<p:presentation xmlns:p="p" xmlns:r="r"><p:sldIdLst><p:sldId id="257" r:id="rId8"/><p:sldId id="256" r:id="rId7"/></p:sldIdLst></p:presentation>""",
            "ppt/_rels/presentation.xml.rels" to """<Relationships><Relationship Id="rId7" Target="slides/slide1.xml"/><Relationship Id="rId8" Target="slides/slide2.xml"/></Relationships>""",
            "ppt/slides/slide1.xml" to sp("Loops", "for and while"),
            "ppt/slides/slide2.xml" to sp("Arrays", "indexes start at 0"),
            "ppt/slides/_rels/slide1.xml.rels" to """<Relationships><Relationship Id="rId2" Target="../media/image1.png"/></Relationships>""",
            "ppt/slides/_rels/slide2.xml.rels" to """<Relationships><Relationship Id="rId2" Target="../media/image1.png"/></Relationships>""",
            "ppt/media/image1.png" to png))
        // page view: each slide drawn as a slide, its picture and text where the file puts them
        val pages = java.util.zip.ZipFile(f).use { PptxPages.read(it) }
        assertEquals(2, pages.size)
        assertEquals(720f, pages[0].widthPt, 0.5f)   // the default 10 × 7.5 inch slide
        assertTrue(pages[0].items.any { it is Draw.Picture })
        assertTrue(pages[0].items.filterIsInstance<Draw.TextBox>().any { b -> b.paras.any { it.text == "Arrays" } })
        val b = OfficeReader.read(f).blocks
        // presentation order (slide2 first), not file order
        assertEquals("Arrays", (b[0] as OfficeReader.Block.Slide).title)
        assertEquals("indexes start at 0", (b[1] as OfficeReader.Block.Para).text)
        assertEquals(0, (b[2] as OfficeReader.Block.Bullet).level)
        assertTrue(b[3] is OfficeReader.Block.Picture)
        assertEquals(2, (b[4] as OfficeReader.Block.Slide).number)
    }

    @Test fun oldExcelWithFormulas() {
        val f = File(dir, "quiz.xls")
        org.apache.poi.hssf.usermodel.HSSFWorkbook().let { wb ->
            val sh = wb.createSheet("Marks")
            sh.createRow(0).apply { createCell(0).setCellValue("Name"); createCell(1).setCellValue("Quiz") }
            sh.createRow(1).apply { createCell(0).setCellValue("Tan"); createCell(1).setCellValue(18.5) }
            sh.createRow(2).apply { createCell(0).setCellValue("Total"); createCell(1).cellFormula = "SUM(B2:B2)" }
            f.outputStream().use { wb.write(it) }; wb.close()
        }
        val s = OfficeReader.read(f).sheets.single()
        assertEquals(listOf(listOf("Name", "Quiz"), listOf("Tan", "18.5"), listOf("Total", "18.5")), s.rows)
    }

    @Test fun oldPowerPointOneLinePerParagraph() {
        val f = File(dir, "l1.ppt")
        org.apache.poi.hslf.usermodel.HSLFSlideShow().let { ss ->
            val s = ss.createSlide()
            s.createTextBox().setText("WIX1002\rFundamentals of Programming")
            f.outputStream().use { ss.write(it) }; ss.close()
        }
        val texts = OfficeReader.read(f).blocks.filterIsInstance<OfficeReader.Block.Para>().map { it.text }
        assertEquals(listOf("WIX1002", "Fundamentals of Programming"), texts)
    }

    @Test fun wordFieldCodesAreNotText() {
        assertEquals("", LegacyOffice.cleanDocLine(" EMBED PBrush  "))
        assertEquals("Draw the output", LegacyOffice.cleanDocLine("Draw the output\u0007"))
    }

    @Test fun helpers() {
        assertEquals("ppt/media/image1.png", OfficeReader.resolve("ppt/slides", "../media/image1.png"))
        assertEquals(27, OfficeReader.column("AB12"))
        assertEquals("3", OfficeReader.number("3.0000000000000004"))
        assertEquals(2, OfficeReader.headingLevel("Heading2"))
    }
}
