package my.spectrum.notify

import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.widget.ScrollView
import android.widget.TextView

/**
 * TRIAL (0.40.0, R10), debug builds only: reads an Office 97-2003 file with Apache POI and shows its text, the time it
 * took, the memory used, and any error in full. Open a .doc, .xls or .ppt from the Files app or a share sheet.
 */
class PoiTrialActivity : Activity() {
    private lateinit var out: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        out = TextView(this).apply { setPadding(32, 48, 32, 48); textSize = 14f; setTextIsSelectable(true) }
        setContentView(ScrollView(this).apply { addView(out) })
        val uri: Uri? = intent.data ?: if (intent.action == Intent.ACTION_SEND) intent.getParcelableExtra(Intent.EXTRA_STREAM) else null
        if (uri == null) { out.text = "Open a .doc, .xls or .ppt file with this screen (Files app → Open with)."; return }
        out.text = "Reading…"
        Thread {
            val type = contentResolver.getType(uri).orEmpty()
            val rt = Runtime.getRuntime()
            val memBefore = rt.totalMemory() - rt.freeMemory()
            val t0 = System.currentTimeMillis()
            val text = try {
                contentResolver.openInputStream(uri)!!.use { s ->
                    when {
                        "msword" in type || uri.toString().endsWith(".doc", true) -> readDoc(s)
                        "excel" in type || uri.toString().endsWith(".xls", true) -> readXls(s)
                        else -> readPpt(s)
                    }
                }
            } catch (t: Throwable) {
                "FAILED: ${t.javaClass.name}: ${t.message}\n\n" + android.util.Log.getStackTraceString(t)
            }
            val ms = System.currentTimeMillis() - t0
            val mem = (rt.totalMemory() - rt.freeMemory() - memBefore) / 1024
            runOnUiThread { out.text = "Type: $type\nTime: $ms ms · memory: ~$mem KB\n\n$text" }
        }.start()
    }

    private fun readDoc(s: java.io.InputStream): String =
        org.apache.poi.hwpf.extractor.WordExtractor(s).use { w -> w.paragraphText.joinToString("\n") { it.trimEnd() } }

    private fun readXls(s: java.io.InputStream): String {
        val wb = org.apache.poi.hssf.usermodel.HSSFWorkbook(s)
        val fmt = org.apache.poi.ss.usermodel.DataFormatter()
        val eval = wb.creationHelper.createFormulaEvaluator()
        return buildString {
            for (i in 0 until wb.numberOfSheets) {
                val sh = wb.getSheetAt(i)
                append("== Sheet ${sh.sheetName}\n")
                for (row in sh) append(row.joinToString(" | ") { fmt.formatCellValue(it, eval) }).append('\n')
            }
        }.also { wb.close() }
    }

    private fun readPpt(s: java.io.InputStream): String {
        val show = org.apache.poi.hslf.usermodel.HSLFSlideShow(s)
        return buildString {
            show.slides.forEachIndexed { i, slide ->
                append("== Slide ${i + 1}\n")
                for (para in slide.textParagraphs) append(org.apache.poi.hslf.usermodel.HSLFTextParagraph.getRawText(para)).append("\n")
                append("(pictures: ${slide.shapes.count { it is org.apache.poi.hslf.usermodel.HSLFPictureShape }})\n")
            }
        }.also { show.close() }
    }
}
