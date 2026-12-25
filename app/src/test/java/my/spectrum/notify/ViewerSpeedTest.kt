package my.spectrum.notify

import android.content.Intent
import android.graphics.Bitmap
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.ListView
import android.widget.ScrollView
import android.widget.TextView
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** The viewer's work is counted, not timed: pages measured and drawn, views built, files and pictures read once. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
class ViewerSpeedTest {
    private val ctx get() = RuntimeEnvironment.getApplication()

    private fun all(v: View): List<View> = listOf(v) + if (v is ViewGroup) (0 until v.childCount).flatMap { all(v.getChildAt(it)) } else emptyList()

    private fun zip(name: String, vararg parts: Pair<String, ByteArray>): File = File(ctx.cacheDir, name).also { f ->
        ZipOutputStream(f.outputStream()).use { z -> for ((p, b) in parts) { z.putNextEntry(ZipEntry(p)); z.write(b); z.closeEntry() } }
    }

    private fun viewer(f: File) = Robolectric.buildActivity(ViewerActivity::class.java,
        Intent(ctx, ViewerActivity::class.java).putExtra(ViewerActivity.EXTRA_PATH, f.absolutePath).putExtra(ViewerActivity.EXTRA_MIME, "")).setup()

    private fun idle() = shadowOf(Looper.getMainLooper()).idle()

    private fun waitFor(what: String, done: () -> Boolean) {
        val until = System.currentTimeMillis() + 20_000
        while (!done() && System.currentTimeMillis() < until) { Thread.sleep(20); idle() }
        assertTrue(what, done())
    }

    private class Pages(override val count: Int) : PageSource {
        override val unit = "Page"
        override val slowSizes = true
        val asked = java.util.concurrent.ConcurrentLinkedQueue<Pair<Int, Thread>>()
        val drawnPages = java.util.concurrent.ConcurrentLinkedQueue<Int>()
        /** Holds the drawing thread inside its first page. */
        var gate: CountDownLatch? = null
        override fun size(i: Int): Pair<Float, Float> { asked.add(i to Thread.currentThread()); return 595f to 842f }
        override fun draw(i: Int, bmp: Bitmap) { drawnPages.add(i); gate?.await(10, TimeUnit.SECONDS) }
    }

    private fun settle(a: ViewerActivity) { repeat(40) { a.drawer.submit { }.get(); idle() } }

    @Test fun pageSizesAreAskedOnceAndNotOnTheMainThread() {
        val a = viewer(File(ctx.cacheDir, "gone.pdf")).get()   // no file: only the screen is set up
        val s = Pages(400)
        a.showPages(s, listOf(595f to 842f))
        settle(a)
        a.showPages(s, listOf(595f to 842f))
        assertTrue(s.asked.none { it.second == Looper.getMainLooper().thread })
        settle(a)
        assertEquals((1 until 400).toSet(), s.asked.map { it.first }.toSet())
    }

    @Test fun aFlingDrawsOnlyWhereItStops() {
        val a = viewer(File(ctx.cacheDir, "gone.pdf")).get()
        val s = Pages(400)
        val gate = CountDownLatch(1); s.gate = gate
        a.showPages(s, List(400) { 595f to 842f })
        idle()
        val root = a.window.decorView
        root.measure(View.MeasureSpec.makeMeasureSpec(720, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(1280, View.MeasureSpec.EXACTLY))
        root.layout(0, 0, 720, 1280); idle()
        val scroll = all(root).filterIsInstance<ScrollView>().first()
        val end = scroll.getChildAt(0).height - scroll.height
        assertTrue("laid out", end > 100_000)
        // every page goes past while the first one is still being drawn
        for (y in 0..end step 700) { scroll.scrollTo(0, y); a.renderVisible() }
        scroll.scrollTo(0, end); a.renderVisible()
        gate.countDown()
        settle(a)
        assertTrue("drew ${s.drawnPages.size} pages", s.drawnPages.size <= 6)
        assertEquals(399, s.drawnPages.max())
        assertTrue(all(root).filterIsInstance<ImageView>().count { (it.drawable as? android.graphics.drawable.BitmapDrawable)?.bitmap != null && it.contentDescription?.startsWith("Page") == true } <= 6)
    }

    @Test fun aPageDrawnBeforeAZoomIsDrawnAgainAtItsNewSize() {
        val a = viewer(File(ctx.cacheDir, "gone.pdf")).get()
        val s = Pages(1)
        a.showPages(s, listOf(595f to 842f)); idle()
        val root = a.window.decorView
        fun layout() {
            root.measure(View.MeasureSpec.makeMeasureSpec(720, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(1280, View.MeasureSpec.EXACTLY))
            root.layout(0, 0, 720, 1280)
        }
        layout(); a.renderVisible(); settle(a)
        val page = all(root).filterIsInstance<ImageView>().single { it.contentDescription?.startsWith("Page") == true }
        fun bitmap() = (page.drawable as android.graphics.drawable.BitmapDrawable).bitmap.width
        assertEquals(page.width, bitmap())
        page.layoutParams = page.layoutParams.apply { width = page.width / 2; height = page.height / 2 }
        layout(); a.renderVisible(); settle(a)
        assertEquals(page.width, bitmap())
    }

    private fun sheetFile(rows: Int): File {
        val cells = (1..rows).joinToString("") { r -> "<row r=\"$r\"><c r=\"A$r\"><v>$r</v></c><c r=\"B$r\" t=\"inlineStr\"><is><t>made up $r</t></is></c></row>" }
        return zip("long.xlsx",
            "xl/workbook.xml" to """<workbook xmlns:r="r"><sheets><sheet name="Made up" r:id="rId1"/></sheets></workbook>""".toByteArray(),
            "xl/_rels/workbook.xml.rels" to """<Relationships><Relationship Id="rId1" Target="worksheets/sheet1.xml"/></Relationships>""".toByteArray(),
            "xl/worksheets/sheet1.xml" to "<worksheet><sheetData>$cells</sheetData></worksheet>".toByteArray())
    }

    @Test fun aLongSheetsReadingViewBuildsOnlyTheRowsInViewAndTheFileIsReadOnce() {
        ctx.getSharedPreferences("ui", 0).edit().putBoolean("viewerReading", true).commit()
        val a = viewer(sheetFile(1000)).get()
        val root = a.window.decorView
        fun list() = all(root).filterIsInstance<ListView>().firstOrNull()
        waitFor("list") { list() != null }
        root.measure(View.MeasureSpec.makeMeasureSpec(720, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(1280, View.MeasureSpec.EXACTLY))
        root.layout(0, 0, 720, 1280); idle()
        val l = list()!!
        assertEquals(1001, l.adapter.count)
        val built = all(l).count { it is TextView }
        assertTrue("$built cells built", built in 3..600)
        assertEquals(listOf("", "A", "B"), all(l.getChildAt(0)).filterIsInstance<TextView>().map { it.text.toString() })
        assertEquals(listOf("1", "1", "made up 1"), all(l.getChildAt(1)).filterIsInstance<TextView>().map { it.text.toString() })
        fun toggle(label: String) = all(root).filterIsInstance<TextView>().first { it.text.toString() == label }.performClick()
        toggle("Pages")
        waitFor("pages") { all(root).any { it is SheetView } }
        a.getSharedPreferences("ui", 0)
        File(a.intent.getStringExtra(ViewerActivity.EXTRA_PATH)!!).writeBytes(ByteArray(3))   // a second read would now fail
        toggle("Reading"); idle()
        assertTrue(list() != null)
        toggle("Pages"); idle()
        assertTrue(all(root).any { it is SheetView })
    }

    @Test fun aLongDocumentsBlocksAreAddedInSlices() {
        ctx.getSharedPreferences("ui", 0).edit().putBoolean("viewerReading", true).commit()
        val body = (1..400).joinToString("") { "<w:p><w:r><w:t>Made up paragraph $it</w:t></w:r></w:p>" }
        val file = zip("long.docx", "word/document.xml" to "<w:document><w:body>$body</w:body></w:document>".toByteArray())
        // created but not yet on the screen: the next slices wait for that, however fast the file was read
        val c = Robolectric.buildActivity(ViewerActivity::class.java,
            Intent(ctx, ViewerActivity::class.java).putExtra(ViewerActivity.EXTRA_PATH, file.absolutePath).putExtra(ViewerActivity.EXTRA_MIME, "")).create()
        val root = c.get().window.decorView
        fun paragraphs() = all(root).filterIsInstance<TextView>().filter { it.text.startsWith("Made up paragraph") }
        val until = System.currentTimeMillis() + 20_000
        while (paragraphs().isEmpty() && System.currentTimeMillis() < until) { Thread.sleep(20); shadowOf(Looper.getMainLooper()).runOneTask() }
        assertTrue("first screen only: ${paragraphs().size}", paragraphs().size in 1..100)
        c.start().postCreate(null).resume().visible()
        waitFor("all") { paragraphs().size == 400 }
        assertTrue(paragraphs().all { it.isTextSelectable })
        assertEquals("Made up paragraph 400", paragraphs().last().text.toString())
    }

    @Test fun aVeryLargeWordTableKeepsOneSetOfColumns() {
        ctx.getSharedPreferences("ui", 0).edit().putBoolean("viewerReading", true).commit()
        fun cell(t: String) = "<w:tc><w:p><w:r><w:t>$t</w:t></w:r></w:p></w:tc>"
        val rows = (0 until 150).joinToString("") { "<w:tr>${cell("row $it")}${cell(if (it == 90) "a much longer made up cell" else "x")}</w:tr>" }
        val a = viewer(zip("table.docx", "word/document.xml" to "<w:document><w:body><w:tbl>$rows</w:tbl></w:body></w:document>".toByteArray())).get()
        fun cells() = all(a.window.decorView).filterIsInstance<TextView>().filter { it.text.startsWith("row ") }
        waitFor("all rows") { cells().size == 150 }
        assertEquals(1, cells().map { it.layoutParams.width }.distinct().size)
        assertEquals("row 149", cells().last().text.toString())
    }

    private val png = java.io.ByteArrayOutputStream().also { Bitmap.createBitmap(40, 20, Bitmap.Config.ARGB_8888).compress(Bitmap.CompressFormat.PNG, 100, it) }.toByteArray()

    @Test fun aLogoOnEverySlideIsKeptOnceAndForgottenWithTheViewer() {
        fun rels(vararg r: Pair<String, String>) = ("<Relationships>" + r.joinToString("") { "<Relationship Id=\"${it.first}\" Target=\"${it.second}\"/>" } + "</Relationships>").toByteArray()
        val pic = """<p:pic><p:blipFill><a:blip r:embed="img"/></p:blipFill><p:spPr><a:xfrm><a:off x="0" y="0"/><a:ext cx="127000" cy="63500"/></a:xfrm></p:spPr></p:pic>"""
        val f = zip("logo.pptx",
            "ppt/presentation.xml" to """<p:presentation xmlns:r="r"><p:sldIdLst><p:sldId id="256" r:id="a"/><p:sldId id="257" r:id="b"/></p:sldIdLst></p:presentation>""".toByteArray(),
            "ppt/_rels/presentation.xml.rels" to rels("a" to "slides/slide1.xml", "b" to "slides/slide2.xml"),
            "ppt/slides/slide1.xml" to """<p:sld xmlns:r="r"><p:cSld><p:spTree>$pic</p:spTree></p:cSld></p:sld>""".toByteArray(),
            "ppt/slides/slide2.xml" to """<p:sld xmlns:r="r"><p:cSld><p:spTree>$pic</p:spTree></p:cSld></p:sld>""".toByteArray(),
            "ppt/slides/_rels/slide1.xml.rels" to rels("img" to "../media/logo.png"),
            "ppt/slides/_rels/slide2.xml.rels" to rels("img" to "../media/logo.png"),
            "ppt/media/logo.png" to png)
        val slides = java.util.zip.ZipFile(f).use { PptxPages.read(it) }
        val (one, two) = slides.map { it.items.filterIsInstance<Draw.Picture>().single().bytes }
        assertSame(one, two)
        Draw.forgetPictures()
        for (s in slides) Draw.paint(s, Bitmap.createBitmap(720, 540, Bitmap.Config.ARGB_8888))
        val held = Draw.picturesHeld
        assertTrue(held > 0)
        // the same bytes in another array are another picture, never taken for this one
        val other = Draw.Page(slides[0].widthPt, slides[0].heightPt, listOf(Draw.Picture(slides[0].items.filterIsInstance<Draw.Picture>().single().box, one.copyOf())))
        assertNotSame(one, (other.items[0] as Draw.Picture).bytes)
        Draw.paint(other, Bitmap.createBitmap(720, 540, Bitmap.Config.ARGB_8888))
        assertEquals(held * 2, Draw.picturesHeld)
        val c = viewer(File(ctx.cacheDir, "gone.pdf"))
        val drawer = c.get().drawer
        c.pause().stop().destroy()
        assertTrue(drawer.awaitTermination(10, TimeUnit.SECONDS))
        assertEquals(0, Draw.picturesHeld)
    }
}
