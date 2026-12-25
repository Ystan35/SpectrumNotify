package my.spectrum.notify

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.media.ExifInterface
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.Deflater
import java.util.zip.DeflaterOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

/** Made-up files for "Make it smaller". */
object Samples {
    /** Photo-like: smooth colour with grain, so JPEG quality and size both matter. */
    fun picture(w: Int, h: Int, grain: Int = 40, alpha: Boolean = false): Bitmap {
        val r = java.util.Random(7)
        val px = IntArray(w * h) { i ->
            val g = r.nextInt(grain)
            Color.argb(if (alpha && i % w < w / 2) 0 else 255, (i % w) * 200 / w + g, (i / w) * 200 / h + g, 90 + g)
        }
        return Bitmap.createBitmap(px, w, h, Bitmap.Config.ARGB_8888).copy(Bitmap.Config.ARGB_8888, true)
    }

    fun bytes(b: Bitmap, f: Bitmap.CompressFormat = Bitmap.CompressFormat.JPEG, q: Int = 100): ByteArray =
        ByteArrayOutputStream().also { b.compress(f, q, it) }.toByteArray()

    fun zip(f: File, parts: Map<String, ByteArray>): File {
        ZipOutputStream(f.outputStream()).use { z -> for ((p, v) in parts) { z.putNextEntry(ZipEntry(p)); z.write(v); z.closeEntry() } }
        return f
    }

    fun deflate(s: String) = ByteArrayOutputStream().also { o -> DeflaterOutputStream(o, Deflater()).use { it.write(s.toByteArray()) } }.toByteArray()

    /** A one-page PDF with a big picture and the given content stream. */
    fun pdf(f: File, content: String?, flate: Boolean = true, filter: String = "", extra: String = "", pad: Int = 2_000_000, more: ByteArray = ByteArray(0)): File {
        val out = ByteArrayOutputStream()
        fun put(s: String) = out.write(s.toByteArray(Charsets.ISO_8859_1))
        put("%PDF-1.5\n1 0 obj\n<< /Type /Catalog /Pages 2 0 R >>\nendobj\n")
        put("4 0 obj\n<< /Type /XObject /Subtype /Image /Filter /DCTDecode /Length $pad >>\nstream\n")
        out.write(ByteArray(pad) { (it % 251).toByte() })
        put("\nendstream\nendobj\n")
        if (content != null) {
            val data = if (flate && filter.isEmpty()) deflate(content) else content.toByteArray()
            val how = if (filter.isNotEmpty()) "/Filter /$filter " else if (flate) "/Filter /FlateDecode " else ""
            put("5 0 obj\n<< $how/Length ${data.size} >>\nstream\r\n"); out.write(data); put("\r\nendstream\nendobj\n")
        }
        out.write(more)
        put("trailer\n<< /Root 1 0 R $extra>>\n%%EOF\n")
        f.writeBytes(out.toByteArray())
        return f
    }

    fun obj(id: Int, body: String) = "$id 0 obj\n$body\nendobj\n".toByteArray(Charsets.ISO_8859_1)

    fun stream(id: Int, dict: String, data: ByteArray) =
        "$id 0 obj\n<< $dict /Length ${data.size} >>\nstream\n".toByteArray() + data + "\nendstream\nendobj\n".toByteArray()

    /** Objects packed and compressed, as newer PDF writers do. */
    fun packed(body: String, filter: String = "FlateDecode") = stream(20, "/Type /ObjStm /N 1 /First 4 /Filter /$filter", deflate("21 0\n$body"))

    class Pages(override val count: Int, private val gate: java.util.concurrent.CountDownLatch? = null) : PageSource {
        override val unit = "Page"
        val drawn = ArrayList<Pair<Int, Int>>()
        override fun size(i: Int) = if (i == 1) 842f to 595f else 595f to 842f
        override fun draw(i: Int, bmp: Bitmap) {
            gate?.await(30, java.util.concurrent.TimeUnit.SECONDS)
            drawn += bmp.width to bmp.height
            Canvas(bmp).drawBitmap(picture(300, 420), null, android.graphics.Rect(0, 0, bmp.width, bmp.height), Paint())
        }
    }
}

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = android.app.Application::class)
class ShrinkTest {
    private val dir = java.nio.file.Files.createTempDirectory("shrink").toFile()
    private val out = File(dir, "out.tmp")

    private val realEncode = Shrink.encode

    @After fun reset() { Shrink.openPdf = ::PdfPages; Shrink.encode = realEncode }

    private fun sizeOf(bytes: ByteArray) = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        .also { BitmapFactory.decodeByteArray(bytes, 0, bytes.size, it) }.let { it.outWidth to it.outHeight }

    /** A long screenshot keeps a width that can be read: the step is for its short side. */
    @Test fun aLongScreenshotStaysWideEnoughToRead() {
        val src = File(dir, "chat.jpg").apply { writeBytes(Samples.bytes(Samples.picture(1080, 16000))) }
        val limit = src.length() / 4
        done(Shrink.shrink(src, out, limit), limit, src)
        val (w, h) = sizeOf(out.readBytes())
        assertTrue("$w x $h", w >= 920 && w.toLong() * h <= 16_000_000L)
    }

    @Test fun aLongPictureInADocumentStaysWideEnoughToRead() {
        val src = Samples.zip(File(dir, "long.docx"), mapOf("word/document.xml" to "<x/>".toByteArray(),
            "word/media/image1.jpeg" to Samples.bytes(Samples.picture(1000, 6000))))
        val limit = src.length() * 2 / 3
        done(Shrink.shrink(src, out, limit), limit, src)
        val (w, h) = ZipFile(out).use { z -> sizeOf(z.getInputStream(z.getEntry("word/media/image1.jpeg")).readBytes()) }
        assertTrue("$w x $h", w >= 920)
    }

    @Test fun aPictureThatCannotBeWrittenIsAFailure() {
        Shrink.encode = { _, _, _, _ -> false }
        Shrink.openPdf = { Samples.Pages(1) }
        val doc = Samples.zip(File(dir, "a.docx"), mapOf("word/media/image1.jpeg" to Samples.bytes(Samples.picture(1600, 1200))))
        for (src in listOf(doc, Samples.pdf(File(dir, "a.pdf"), "q /I Do Q"))) {
            val r = Shrink.shrink(src, out, src.length() / 2)
            assertTrue("${src.name} $r", r is Shrink.Result.Failed)
            assertFalse(out.exists())
        }
    }

    private fun done(r: Shrink.Result, limit: Long, src: File) {
        assertTrue("$r", r is Shrink.Result.Done)
        assertTrue("${out.length()} <= $limit", out.length() in 1..limit)
        println("SIZE ${src.name}: ${src.length()} -> ${out.length()} (limit $limit)")
    }

    @Test fun kindsWeCanShrink() {
        for (n in listOf("a.jpg", "a.JPEG", "a.png", "a.webp", "a.pdf", "a.docx", "a.pptx")) assertTrue(n, Shrink.can(n))
        for (n in listOf("a.mp4", "a.zip", "a.doc", "a.ppt", "a.xlsx", "a.gif", "a", "pdf")) assertFalse(n, Shrink.can(n))
    }

    @Test fun photoGetsUnderTheLimitAndStaysUprightWithoutLocation() {
        // stored sideways: the camera says "turn me right", so the red left half belongs at the top
        val b = Samples.picture(2400, 1800)
        Canvas(b).drawRect(0f, 0f, 1200f, 1800f, Paint().apply { color = Color.RED })
        val src = File(dir, "photo.jpg").apply { writeBytes(Samples.bytes(b)) }
        ExifInterface(src.absolutePath).apply {
            setAttribute(ExifInterface.TAG_ORIENTATION, "6")
            setAttribute(ExifInterface.TAG_GPS_LATITUDE, "3/1,7/1,0/1"); setAttribute(ExifInterface.TAG_GPS_LATITUDE_REF, "N")
            saveAttributes()
        }
        val before = src.readBytes()
        val limit = src.length() / 4
        done(Shrink.shrink(src, out, limit), limit, src)
        val small = BitmapFactory.decodeFile(out.absolutePath)
        assertTrue("upright", small.height > small.width)
        assertTrue("never below the floor", small.height >= 1300)
        val top = small.getPixel(small.width / 2, small.height / 8)
        assertTrue("red on top", Color.red(top) > 200 && Color.green(top) < 60)
        val exif = ExifInterface(out.absolutePath)
        assertNull(exif.getAttribute(ExifInterface.TAG_GPS_LATITUDE))
        assertTrue(exif.getAttributeInt(ExifInterface.TAG_ORIENTATION, 1) <= 1)
        assertArrayEquals(before, src.readBytes())
    }

    @Test fun cannotFitSaysTheSizeReachedAndLeavesNothing() {
        val src = File(dir, "photo.png").apply { writeBytes(Samples.bytes(Samples.picture(1600, 1200), Bitmap.CompressFormat.PNG)) }
        val r = Shrink.shrink(src, out, 1000)
        assertTrue("$r", r is Shrink.Result.TooBig && r.size > 1000)
        assertFalse(out.exists())
    }

    private val small = Samples.bytes(Samples.picture(20, 20), Bitmap.CompressFormat.PNG)

    private fun check(src: File, pictures: List<String>, limit: Long) {
        done(Shrink.shrink(src, out, limit), limit, src)
        ZipFile(src).use { a -> ZipFile(out).use { b ->
            assertEquals(a.entries().toList().map { it.name }, b.entries().toList().map { it.name })
            for (e in a.entries()) if (e.name !in pictures) assertArrayEquals(e.name, a.getInputStream(e).readBytes(), b.getInputStream(b.getEntry(e.name)).readBytes())
            for (p in pictures) {
                val bytes = b.getInputStream(b.getEntry(p)).readBytes()
                val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeByteArray(bytes, 0, bytes.size, o)
                assertEquals(p, if (p.endsWith("png")) "image/png" else "image/jpeg", o.outMimeType)
                if (p.endsWith("png")) assertEquals("still see-through", 0, Color.alpha(BitmapFactory.decodeByteArray(bytes, 0, bytes.size).getPixel(1, 1)))
            }
        } }
    }

    @Test fun wordFileKeepsTextAndPartsOnlyBigPicturesChange() {
        val w = "xmlns:w=\"http://schemas.openxmlformats.org/wordprocessingml/2006/main\" xmlns:r=\"r\" xmlns:a=\"a\""
        val src = Samples.zip(File(dir, "report.docx"), mapOf(
            "word/document.xml" to """<w:document $w><w:body><w:p><w:r><w:t>My lab report</w:t></w:r></w:p>
                <w:p><w:r><w:drawing><a:blip r:embed="rId1"/></w:drawing></w:r></w:p></w:body></w:document>""".toByteArray(),
            "word/_rels/document.xml.rels" to """<Relationships><Relationship Id="rId1" Target="media/image1.jpeg"/></Relationships>""".toByteArray(),
            "word/media/image1.jpeg" to Samples.bytes(Samples.picture(3000, 2000)),
            "word/media/image2.png" to Samples.bytes(Samples.picture(2600, 900, alpha = true), Bitmap.CompressFormat.PNG),
            "word/media/image3.png" to small,
        ))
        val before = OfficeReader.read(src).blocks
        check(src, listOf("word/media/image1.jpeg", "word/media/image2.png"), src.length() * 2 / 3)
        val after = OfficeReader.read(File(dir, "after.docx").also { out.copyTo(it) }).blocks
        assertEquals(before.map { it.javaClass }, after.map { it.javaClass })
        assertTrue(after.any { it is OfficeReader.Block.Picture })
    }

    @Test fun slidesKeepEveryOtherPart() {
        val src = Samples.zip(File(dir, "deck.pptx"), mapOf(
            "ppt/presentation.xml" to """<p:presentation xmlns:p="p" xmlns:r="r"><p:sldIdLst><p:sldId id="256" r:id="rId7"/></p:sldIdLst></p:presentation>""".toByteArray(),
            "ppt/_rels/presentation.xml.rels" to """<Relationships><Relationship Id="rId7" Target="slides/slide1.xml"/></Relationships>""".toByteArray(),
            "ppt/slides/slide1.xml" to """<p:sld xmlns:p="p" xmlns:a="a" xmlns:r="r"><p:cSld><p:spTree><p:sp><p:nvSpPr><p:nvPr/></p:nvSpPr><p:txBody><a:p><a:r><a:t>Loops</a:t></a:r></a:p></p:txBody></p:sp>
                <p:pic><p:blipFill><a:blip r:embed="rId2"/></p:blipFill><p:spPr><a:xfrm><a:off x="12700" y="12700"/><a:ext cx="1270000" cy="635000"/></a:xfrm></p:spPr></p:pic></p:spTree></p:cSld></p:sld>""".toByteArray(),
            "ppt/slides/_rels/slide1.xml.rels" to """<Relationships><Relationship Id="rId2" Target="../media/image1.jpg"/></Relationships>""".toByteArray(),
            "ppt/media/image1.jpg" to Samples.bytes(Samples.picture(3200, 1600)),
        ))
        fun read(f: File) = ZipFile(f).use { z -> PptxPages.read(z).map { p -> p.items.map { it.javaClass.simpleName + (it as? Draw.TextBox)?.paras?.joinToString { q -> q.text }.orEmpty() } } }
        check(src, listOf("ppt/media/image1.jpg"), src.length() / 3)
        assertEquals(read(src), read(out))
    }

    @Test fun onlyAPdfSurelyWithoutTextIsAScan() {
        val f = File(dir, "a.pdf")
        fun scan() = Shrink.pdfKind(f) == Shrink.Pdf.SCAN
        Samples.pdf(f, "q 595 0 0 842 0 0 cm /I Do Q"); assertTrue("scan", scan())
        Samples.pdf(f, "BT /F1 12 Tf 10 10 Td (Hello) Tj ET"); assertFalse("compressed text", scan())
        Samples.pdf(f, "BT /F1 12 Tf [(He) 3 (llo)] TJ ET", flate = false); assertFalse("plain text", scan())
        Samples.pdf(f, "q /I Do Q", filter = "LZWDecode"); assertFalse("can't read the page", scan())
        Samples.pdf(f, "q /I Do Q", extra = "/Encrypt 9 0 R "); assertFalse("protected", scan())
        f.writeText("%PDF-1.4\n%%EOF"); assertFalse("nothing to tell from", scan())
    }

    @Test fun packedDataEndingInALineEndIsReadWhole() {
        val body = (1..256).map { "q ${"1".repeat(it)} 0 0 842 0 0 cm /I Do Q" }.first { Samples.deflate(it).last() in listOf<Byte>(10, 13) }
        assertEquals(Shrink.Pdf.SCAN, Shrink.pdfKind(Samples.pdf(File(dir, "a.pdf"), body)))
    }

    private val scanned = "q /I Do Q"

    /** PdfRenderer draws no pen marks, notes or form answers: a PDF with any of them is left alone. */
    @Test fun pdfWithWritingOrAnswersOnTopIsNeverMadeSmaller() {
        val cases = mapOf(
            "ink" to Samples.obj(6, "<< /Type /Annot /Subtype /Ink >>"),
            "spaced" to Samples.obj(6, "<< /Subtype \n  /FreeText >>"),
            "comment and padding" to Samples.obj(6, "<< /Subtype %note" + "\n" + " ".repeat(200_000) + "/Square >>"),
            "escaped" to Samples.obj(6, "<< /Subt#79pe/I#6Ek >>"),
            "indirect" to Samples.obj(6, "<< /Type /Page /Annots 7 0 R >>") + Samples.obj(7, "[8 0 R]") + Samples.obj(8, "<</Subtype/Stamp>>"),
            "packed" to Samples.packed("<< /Subtype /Widget /V (yes) >>"),
            "form" to Samples.obj(6, "<< /Type /Catalog /AcroForm << /Fields [9 0 R] >> >>"),
            "indirect form" to Samples.obj(6, "<< /AcroForm 7 0 R >>") + Samples.obj(7, "<< /Fields 8 0 R >>"),
        )
        Shrink.openPdf = { Samples.Pages(1) }
        for ((name, more) in cases) {
            val f = Samples.pdf(File(dir, "$name.pdf"), scanned, more = more)
            val before = f.readBytes()
            val r = Shrink.shrink(f, out, 1_500_000)
            assertTrue("$name $r", r is Shrink.Result.Failed && "writing or form answers" in r.message)
            assertFalse(name, out.exists())
            assertArrayEquals(name, before, f.readBytes())
        }
    }

    @Test fun linksAndAnEmptyFormAreNoReasonToStop() {
        val f = Samples.pdf(File(dir, "links.pdf"), scanned, more = Samples.obj(6, "<< /Annots [7 0 R] /AcroForm << /Fields [ ] >> >>") + Samples.obj(7, "<< /Type /Annot /Subtype /Link >>"))
        assertEquals(Shrink.Pdf.SCAN, Shrink.pdfKind(f))
    }

    @Test fun whatCannotBeFullyCheckedIsNotCalledAScan() {
        val cases = mapOf(
            "indirect filter" to Samples.stream(6, "/Filter 12 0 R", Samples.deflate("BT (x) Tj ET")),
            "packed oddly" to Samples.packed("<< >>", "LZWDecode"),
            "unresolved annotations" to Samples.obj(6, "<< /Annots 40 0 R >>"),
        )
        for ((name, more) in cases) assertEquals(name, Shrink.Pdf.ASK_UNSURE, Shrink.pdfKind(Samples.pdf(File(dir, "$name.pdf"), scanned, more = more)))
    }

    @Test fun scannedPdfGetsSmallerWithTheSamePages() {
        val src = Samples.pdf(File(dir, "scan.pdf"), "q /I Do Q", pad = 3_000_000)
        val pages = Samples.Pages(3)
        Shrink.openPdf = { pages }
        val seen = ArrayList<Pair<Int, Int>>()
        done(Shrink.shrink(src, out, 1_500_000) { d, t -> seen += d to t }, 1_500_000, src)
        val pdf = String(out.readBytes(), Charsets.ISO_8859_1)
        assertTrue(pdf.startsWith("%PDF-1.") && pdf.trimEnd().endsWith("%%EOF"))
        assertEquals(listOf("595 842", "842 595", "595 842"), Regex("""/MediaBox \[0 0 (\d+) (\d+)]""").findAll(pdf).map { it.groupValues[1] + " " + it.groupValues[2] }.toList())
        assertTrue("/Count 3" in pdf && "/DCTDecode" in pdf)
        // the table of where each object starts has to be right, or a strict reader refuses the file
        val at = pdf.substringAfterLast("startxref\n").substringBefore('\n').toInt()
        assertTrue(pdf.startsWith("xref\n", at))
        pdf.substring(at).lines().drop(3).takeWhile { it.endsWith(" n ") }.forEachIndexed { i, l -> assertTrue("object ${i + 1}", pdf.startsWith("${i + 1} 0 obj", l.take(10).toInt())) }
        assertTrue("A4 at 110 dpi or more", pages.drawn.all { minOf(it.first, it.second) >= 909 })
        assertEquals(3 to 3, seen.last())
    }

    @Test fun pdfFloorIsNeverPassed() {
        val src = Samples.pdf(File(dir, "scan.pdf"), "q /I Do Q")
        val pages = Samples.Pages(2)
        Shrink.openPdf = { pages }
        val r = Shrink.shrink(src, out, 2000)
        assertTrue("$r", r is Shrink.Result.TooBig)
        assertEquals(909, pages.drawn.minOf { minOf(it.first, it.second) })
        assertFalse(out.exists())
    }

    @Test fun cancelAndBrokenFilesLeaveNothing() {
        val src = File(dir, "photo.jpg").apply { writeBytes(Samples.bytes(Samples.picture(2000, 1500))) }
        assertTrue(Shrink.shrink(src, out, 1000, { true }) is Shrink.Result.Cancelled)
        assertFalse(out.exists())
        for (n in listOf("x.jpg", "x.docx", "x.pptx", "x.pdf")) {
            val f = File(dir, n).apply { writeText("this is not really a file of that kind") }
            Shrink.openPdf = { throw SecurityException("password") }
            val r = Shrink.shrink(f, out, 10)
            assertTrue("$n $r", r is Shrink.Result.Failed)
            assertFalse(n, out.exists())
        }
        // a name that climbs out of its folder
        val bad = Samples.zip(File(dir, "evil.docx"), mapOf("word/document.xml" to "<x/>".toByteArray(), "../../evil" to "x".toByteArray()))
        assertTrue(Shrink.shrink(bad, out, 10) is Shrink.Result.Failed)
        assertFalse(out.exists())
    }
}
