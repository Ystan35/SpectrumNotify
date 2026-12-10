package my.spectrum.notify

import java.io.File

/**
 * Word, Excel and PowerPoint 97-2003 (.doc, .xls, .ppt) for the reading view (R10), with Apache POI: an older binary
 * format Android has nothing for. Tried on a phone first (0.40.0 trial): a lecture .ppt read in about 0.3 s, a
 * tutorial .doc in under 0.1 s. Same blocks as [OfficeReader]'s newer formats.
 */
object LegacyOffice {
    fun read(file: File): OfficeReader.Doc = when (file.extension.lowercase()) {
        "doc" -> doc(file)
        "xls" -> xls(file)
        else -> ppt(file)
    }

    /** Word's field codes ("EMBED PBrush", "HYPERLINK …", "PAGE") are instructions, not text. */
    private val FIELD = Regex("""^\s*(EMBED|HYPERLINK|PAGEREF|PAGE|TOC|SEQ|REF|INCLUDEPICTURE|MERGEFIELD|FORMTEXT|SHAPE)\b.*$""")

    internal fun cleanDocLine(line: String): String =
        org.apache.poi.hwpf.extractor.WordExtractor.stripFields(line).replace('\u0007', ' ').replace('\u000B', '\n').trimEnd()
            .lines().filterNot { FIELD.matches(it) }.joinToString("\n").trim()

    private fun doc(file: File): OfficeReader.Doc = file.inputStream().use { s ->
        val d = org.apache.poi.hwpf.HWPFDocument(s)
        val out = ArrayList<OfficeReader.Block>()
        org.apache.poi.hwpf.extractor.WordExtractor(d).use { w ->
            for (raw in w.paragraphText) {
                val t = cleanDocLine(raw)
                if (t.isNotEmpty()) out.add(OfficeReader.Block.Para(t))
            }
        }
        // pictures after the text: the old format does not say where each one sits
        for (pic in d.picturesTable.allPictures.take(40)) out.add(OfficeReader.Block.Picture(pic.content))
        OfficeReader.Doc(out)
    }

    private fun xls(file: File): OfficeReader.Doc = file.inputStream().use { s ->
        org.apache.poi.hssf.usermodel.HSSFWorkbook(s).use { wb ->
            val fmt = org.apache.poi.ss.usermodel.DataFormatter()
            val eval = wb.creationHelper.createFormulaEvaluator()
            val sheets = (0 until wb.numberOfSheets).filter { !wb.isSheetHidden(it) && !wb.isSheetVeryHidden(it) }.map { i ->
                val sh = wb.getSheetAt(i)
                val last = minOf(sh.lastRowNum, OfficeReader.MAX_ROWS - 1)
                val width = (0..last).maxOfOrNull { sh.getRow(it)?.lastCellNum?.toInt() ?: 0 }?.coerceIn(0, OfficeReader.MAX_COLS) ?: 0
                val rows = (0..last).map { r ->
                    val row = sh.getRow(r)
                    (0 until width).map { c ->
                        row?.getCell(c)?.let { cell ->
                            try { fmt.formatCellValue(cell, eval) } catch (_: Exception) { fmt.formatCellValue(cell) }
                        }.orEmpty()
                    }
                }
                OfficeReader.Sheet(sh.sheetName, if (width == 0) emptyList() else rows)
            }
            OfficeReader.Doc(sheets = sheets)
        }
    }

    private fun ppt(file: File): OfficeReader.Doc = file.inputStream().use { s ->
        org.apache.poi.hslf.usermodel.HSLFSlideShow(s).use { show ->
            val out = ArrayList<OfficeReader.Block>()
            show.slides.forEachIndexed { i, slide ->
                var title = ""
                val body = ArrayList<OfficeReader.Block>()
                for (group in slide.textParagraphs) {
                    val isTitle = group.firstOrNull()?.runType?.let { org.apache.poi.sl.usermodel.TextShape.TextPlaceholder.isTitle(it) } == true
                    // one line per paragraph (the trial joined "WIX1002" and the course name into one word)
                    for (para in group) {
                        val t = org.apache.poi.hslf.usermodel.HSLFTextParagraph.getRawText(listOf(para)).replace('\u000B', '\n').trim()
                        if (t.isEmpty()) continue
                        if (isTitle) title = if (title.isEmpty()) t else "$title $t"
                        else body.add(if (para.indentLevel > 0) OfficeReader.Block.Bullet(t, para.indentLevel - 1) else OfficeReader.Block.Para(t))
                    }
                }
                // pictures, also inside groups
                fun pictures(shapes: List<org.apache.poi.hslf.usermodel.HSLFShape>) {
                    for (sh in shapes) when (sh) {
                        is org.apache.poi.hslf.usermodel.HSLFPictureShape -> sh.pictureData?.data?.let { body.add(OfficeReader.Block.Picture(it)) }
                        is org.apache.poi.hslf.usermodel.HSLFGroupShape -> pictures(sh.shapes)
                        else -> {}
                    }
                }
                try { pictures(slide.shapes) } catch (_: Throwable) { /* a picture Android cannot decode: the text still shows */ }
                out.add(OfficeReader.Block.Slide(i + 1, title))
                out.addAll(body)
            }
            OfficeReader.Doc(out)
        }
    }
}
