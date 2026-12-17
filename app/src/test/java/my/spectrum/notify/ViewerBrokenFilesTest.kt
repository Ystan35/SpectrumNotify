package my.spectrum.notify

import android.content.Intent
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * Course files are whatever lecturers upload: empty, cut off by a dropped download, renamed, or not what their name
 * says. The viewer must show something or say it can't, never crash.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
class ViewerBrokenFilesTest {
    private val ctx get() = RuntimeEnvironment.getApplication()

    private fun file(name: String, bytes: ByteArray) = File(ctx.cacheDir, name).apply { writeBytes(bytes) }

    /** A zip with the right first entry name but nothing an Office reader can use. */
    private fun fakeOffice(name: String, entry: String): File {
        val f = File(ctx.cacheDir, name)
        ZipOutputStream(f.outputStream()).use { z -> z.putNextEntry(ZipEntry(entry)); z.write("<not-xml".toByteArray()); z.closeEntry() }
        return f
    }

    private fun opens(f: File, mime: String) {
        val a = Robolectric.buildActivity(ViewerActivity::class.java,
            Intent(ctx, ViewerActivity::class.java).putExtra(ViewerActivity.EXTRA_PATH, f.absolutePath).putExtra(ViewerActivity.EXTRA_MIME, mime))
        val act = a.setup().get()
        // the file is read in the background: wait until the screen says something other than "Opening…"
        fun texts(v: android.view.View): List<String> = when (v) {
            is android.widget.TextView -> listOf(v.text.toString())
            is android.view.ViewGroup -> (0 until v.childCount).flatMap { texts(v.getChildAt(it)) }
            else -> emptyList()
        }
        var shown = texts(act.window.decorView)
        val until = System.currentTimeMillis() + 10_000
        while ("Opening…" in shown && System.currentTimeMillis() < until) {
            Thread.sleep(50); org.robolectric.shadows.ShadowLooper.idleMainLooper()
            shown = texts(act.window.decorView)
        }
        assertTrue("${f.name} still says Opening…", "Opening…" !in shown)
        a.pause().stop().destroy()
    }

    @Test fun emptyFiles() {
        for (ext in listOf("pdf", "docx", "xlsx", "pptx", "doc", "xls", "ppt", "txt", "csv", "jpg", "png")) opens(file("empty.$ext", ByteArray(0)), "")
    }

    @Test fun textRenamedAsOffice() {
        val text = "This is not really an Office file.\n".repeat(50).toByteArray()
        for (ext in listOf("docx", "xlsx", "pptx", "doc", "xls", "ppt", "pdf")) opens(file("renamed.$ext", text), "")
    }

    @Test fun cutOffDownloads() {
        // the start of a real zip, then nothing: a download that dropped
        val zip = File(ctx.cacheDir, "whole.zip")
        ZipOutputStream(zip.outputStream()).use { z -> z.putNextEntry(ZipEntry("word/document.xml")); z.write(ByteArray(5000) { 'a'.code.toByte() }); z.closeEntry() }
        val half = zip.readBytes().let { it.copyOf(it.size / 2) }
        for (ext in listOf("docx", "xlsx", "pptx")) opens(file("half.$ext", half), "")
        opens(file("half.pdf", "%PDF-1.4\n1 0 obj << /Type /Catalog".toByteArray()), "application/pdf")
    }

    @Test fun officeZipsWithBrokenInsides() {
        opens(fakeOffice("broken.docx", "word/document.xml"), "")
        opens(fakeOffice("broken.xlsx", "xl/workbook.xml"), "")
        opens(fakeOffice("broken.pptx", "ppt/presentation.xml"), "")
    }

    @Test fun aFileThatIsGone() {
        opens(File(ctx.cacheDir, "deleted.pdf"), "application/pdf")
    }
}
