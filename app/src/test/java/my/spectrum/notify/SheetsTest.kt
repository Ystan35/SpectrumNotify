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

/** R10: the sheet view of Excel files (number and date formats, styles, merges, frozen panes). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
class SheetsTest {
    private val dir = java.nio.file.Files.createTempDirectory("sheets").toFile()

    @Test fun numberFormats() {
        assertEquals("1,234,567.89", Sheets.format(1234567.891, "#,##0.00"))
        assertEquals("25%", Sheets.format(0.25, "0%"))
        assertEquals("8", Sheets.format(8.0000000000000002, "General"))
        assertEquals("17.5", Sheets.format(17.5, "General"))
        assertEquals("-45.50", Sheets.format(-45.5, "0.00"))
    }

    @Test fun aFormatCodeIsWorkedOutOnceForTheFile() {
        val codes = HashMap<String, Sheets.Code>()
        val shown = (1..500).map { Sheets.format(it + 0.5, "#,##0.00", codes) }
        Sheets.format(46000.0, "d-mmm-yy", codes)
        assertEquals("500.50", shown.last())
        assertEquals(2, codes.size)
        assertEquals("(1,000)", Sheets.format(-1000.0, "#,##0;(#,##0)", codes))
        assertEquals("14:05:09", Sheets.date(46000.0 + (14 * 3600 + 5 * 60 + 9) / 86400.0, "hh:mm:ss"))
        assertEquals("05:09 PM", Sheets.date(46000.0 + (17 * 3600 + 9 * 60) / 86400.0, "hh:mm AM/PM"))
    }

    @Test fun dates() {
        assertEquals("09/12/2025", Sheets.date(46000.0, "dd/mm/yyyy"))
        assertEquals("02/03/2026 14:30", Sheets.date(46083.0 + 14.5 / 24, "dd/mm/yyyy hh:mm"))
        assertEquals("9-Dec-25", Sheets.date(46000.0, "d-mmm-yy"))
    }

    @Test fun xlsxStylesMergesAndFrozenRows() {
        val f = File(dir, "m.xlsx")
        ZipOutputStream(f.outputStream()).use { z ->
            fun put(p: String, s: String) { z.putNextEntry(ZipEntry(p)); z.write(s.toByteArray()); z.closeEntry() }
            put("xl/workbook.xml", """<workbook xmlns:r="r"><sheets><sheet name="Marks" r:id="rId1"/></sheets></workbook>""")
            put("xl/_rels/workbook.xml.rels", """<Relationships><Relationship Id="rId1" Target="worksheets/sheet1.xml"/></Relationships>""")
            put("xl/styles.xml", """<styleSheet><numFmts><numFmt numFmtId="164" formatCode="#,##0.00"/></numFmts>
                <fonts><font><sz val="11"/></font><font><b/><sz val="14"/><color rgb="FF1F4E79"/></font></fonts>
                <fills><fill><patternFill patternType="none"/></fill><fill><patternFill patternType="gray125"/></fill><fill><patternFill patternType="solid"><fgColor rgb="FF4472C4"/></patternFill></fill></fills>
                <borders><border/><border><top style="thin"><color rgb="FF000000"/></top></border></borders>
                <cellXfs><xf numFmtId="0" fontId="0" fillId="0" borderId="0"/><xf numFmtId="0" fontId="1" fillId="2" borderId="1"><alignment horizontal="center"/></xf><xf numFmtId="164" fontId="0" fillId="0" borderId="0"/><xf numFmtId="9" fontId="0" fillId="0" borderId="0"/></cellXfs></styleSheet>""")
            put("xl/worksheets/sheet1.xml", """<worksheet><sheetViews><sheetView showGridLines="0"><pane ySplit="1" topLeftCell="A2" state="frozen"/></sheetView></sheetViews>
                <cols><col min="1" max="1" width="28" customWidth="1"/></cols><sheetData>
                <row r="1" ht="30" customHeight="1"><c r="A1" s="1" t="inlineStr"><is><t>Title</t></is></c></row>
                <row r="2"><c r="A2" s="2"><v>1234.5</v></c><c r="B2" s="3"><v>0.25</v></c></row>
                </sheetData><mergeCells><mergeCell ref="A1:C1"/></mergeCells></worksheet>""")
        }
        val g = Sheets.read(f).single()
        assertEquals("Marks", g.name)
        assertEquals(1, g.frozenRows); assertEquals(0, g.frozenCols)
        assertTrue(!g.gridLines)
        assertEquals(30f, g.rowHeightsPt[0], 0.1f)
        assertEquals(28 * 7 * 0.75f, g.colWidthsPt[0], 0.1f)   // stored widths already include the padding
        assertEquals(listOf(listOf(0, 0, 0, 2)), g.merges.map { it.toList() })
        g.cell(0, 0)!!.let { assertTrue(it.bold); assertEquals(14f, it.sizePt, 0.1f); assertEquals(0xFF4472C4.toInt(), it.fill); assertEquals('c', it.align); assertEquals(0xFF1F4E79.toInt(), it.color); assertEquals(0xFF000000.toInt(), it.borders[0]) }
        g.cell(1, 0)!!.let { assertEquals("1,234.50", it.text); assertTrue(it.number) }
        assertEquals("25%", g.cell(1, 1)!!.text)
    }

    @Test fun oldExcelMergesAndFreeze() {
        val f = File(dir, "lab.xls")
        org.apache.poi.hssf.usermodel.HSSFWorkbook().let { wb ->
            val sh = wb.createSheet("Lab")
            sh.createRow(0).createCell(0).setCellValue("Lab 2")
            sh.addMergedRegion(org.apache.poi.ss.util.CellRangeAddress(0, 0, 0, 3))
            val st = wb.createCellStyle().apply { setDataFormat(wb.createDataFormat().getFormat("d-mmm-yy")) }
            sh.createRow(1).createCell(1).apply { setCellValue(46000.0); setCellStyle(st) }
            sh.createFreezePane(0, 1)
            f.outputStream().use { wb.write(it) }; wb.close()
        }
        val g = Sheets.read(f).single()
        assertEquals(1, g.frozenRows)
        assertEquals(listOf(listOf(0, 0, 0, 3)), g.merges.map { it.toList() })
        assertEquals("9-Dec-25", g.cell(1, 1)!!.text)
        assertEquals("Lab 2", g.cell(0, 0)!!.text)
    }
}
