package my.spectrum.notify

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.media.ExifInterface
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FilterOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.util.Locale
import java.util.zip.CRC32
import java.util.zip.Inflater
import java.util.zip.InflaterInputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

/**
 * "Make it smaller": a smaller copy of a file that is over the hand-in limit, made on the phone. Photos are saved
 * again at a lower size (turned upright, without their location), Word and PowerPoint files get only their big
 * pictures saved again, and PDFs have each page made into a picture. Each tries good quality first and goes down in
 * steps to a floor where A4 text still reads (about 110 dpi, JPEG 55). The original is only ever read.
 */
object Shrink {
    private val PHOTOS = setOf("jpg", "jpeg", "png", "webp")
    private val ZIPS = setOf("docx", "pptx")

    private fun ext(name: String) = name.substringAfterLast('.', "").lowercase(Locale.ROOT)

    fun can(name: String) = ext(name).let { it in PHOTOS || it in ZIPS || it == "pdf" }

    sealed class Result {
        /** The copy is in the file that was asked for. */
        class Done(val size: Long) : Result()
        /** Even the last step is over the limit; [size] is what it reached. */
        class TooBig(val size: Long) : Result()
        class Failed(val message: String) : Result()
        object Cancelled : Result()
    }

    /** How a PDF is opened for drawing; tests stand in for it. */
    @Volatile var openPdf: (File) -> PageSource = ::PdfPages

    /** How a picture is written; tests stand in for it. */
    @Volatile var encode: (Bitmap, Bitmap.CompressFormat, Int, OutputStream) -> Boolean = { b, f, q, o -> b.compress(f, q, o) }

    const val MARKED_PDF = "This PDF has writing or form answers added on top. Making it smaller would lose them, so the app leaves it as it is."

    const val LOCKED_PDF = "This PDF is locked or damaged, so the app can't make it smaller."

    /** Long side in pixels and JPEG quality, best first. 1300 px is an A4 page at about 110 dpi. */
    private val PICTURE_STEPS = listOf(4000 to 90, 3000 to 85, 2400 to 80, 2000 to 72, 1600 to 65, 1300 to 55)
    private val DOC_STEPS = listOf(2400 to 85, 2000 to 80, 1600 to 70, 1300 to 55)
    /** Dots per inch and JPEG quality for PDF pages. */
    private val PDF_STEPS = listOf(200 to 80, 170 to 75, 150 to 70, 130 to 62, 110 to 55)

    private const val MAX_PIXELS = 16_000_000L
    private const val BIG_PICTURE = 200_000L
    private const val MAX_PICTURE = 80L shl 20
    private const val MAX_ENTRIES = 20_000
    private const val MAX_UNZIPPED = 600L shl 20

    private class Stopped : RuntimeException()
    private class Refused(message: String) : RuntimeException(message)

    /**
     * Writes a smaller copy of [src] to [out], at most [limit] bytes. [out] is left only on [Result.Done].
     * [progress] is called with pages or pictures done and their number. Slow: never on the main thread.
     */
    fun shrink(src: File, out: File, limit: Long, cancelled: () -> Boolean = { false }, progress: (Int, Int) -> Unit = { _, _ -> }): Result {
        // a little under the limit, in case the site counts differently
        val target = limit - limit / 20
        var keep = false
        fun check() { if (cancelled()) throw Stopped() }
        return try {
            check()
            out.parentFile?.mkdirs()
            if (out.parentFile!!.usableSpace < src.length() + (16L shl 20)) throw Refused("There isn't enough free space on the phone.")
            val kind = ext(src.name)
            val size = when {
                kind == "pdf" -> pdf(src, out, target, limit, ::check, progress)
                kind in ZIPS -> office(src, out, target, ::check, progress)
                else -> photo(src, out, target, ::check, progress)
            }
            check()
            if (size <= limit) { keep = true; Result.Done(size) } else Result.TooBig(size)
        } catch (_: Stopped) {
            Result.Cancelled
        } catch (e: Refused) {
            Result.Failed(e.message!!)
        } catch (_: OutOfMemoryError) {
            Result.Failed("The phone ran out of memory on this file.")
        } catch (_: IOException) {
            Result.Failed("This file seems damaged, or the phone is out of space, so the app can't make it smaller.")
        } catch (_: Exception) {
            Result.Failed("This file seems damaged, so the app can't make it smaller.")
        } finally {
            if (!keep) out.delete()
        }
    }

    // ------------------------------------------------------------ pictures

    /**
     * The picture in [open] at the size a step asks: no longer than [longSide], except that one longer than 2:1 (a
     * long screenshot) takes the step on its short side, so its text stays readable. Never over [MAX_PIXELS].
     */
    private fun decode(longSide: Int, open: (BitmapFactory.Options) -> Bitmap?): Bitmap {
        val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        open(o)
        val w = o.outWidth; val h = o.outHeight
        if (w <= 0 || h <= 0) throw IOException("not a picture")
        val long = maxOf(w, h); val short = minOf(w, h)
        val pixels = w.toDouble() * h
        val step = if (long > 2L * short) longSide / 1.41 / short else longSide.toDouble() / long
        val scale = minOf(1.0, step, Math.sqrt(MAX_PIXELS / pixels))
        var sample = 1
        // twice the cap may be held for a moment: halving a picture just over it would lose too much
        while (1.0 / (sample * 2) >= scale || pixels / (sample.toDouble() * sample) > 2 * MAX_PIXELS) sample *= 2
        val b = open(BitmapFactory.Options().apply { inSampleSize = sample }) ?: throw IOException("not a picture")
        val tw = maxOf(1, (w * scale).toInt()); val th = maxOf(1, (h * scale).toInt())
        if (b.width <= tw && b.height <= th) return b
        return Bitmap.createScaledBitmap(b, minOf(tw, b.width), minOf(th, b.height), true).also { if (it !== b) b.recycle() }
    }

    private fun format(kind: String) = when (kind) {
        "png" -> Bitmap.CompressFormat.PNG
        "webp" -> @Suppress("DEPRECATION") Bitmap.CompressFormat.WEBP
        else -> Bitmap.CompressFormat.JPEG
    }

    /** [b] turned as the camera's note [orientation] (Exif, 1 to 8) says. */
    private fun upright(b: Bitmap, orientation: Int): Bitmap {
        val m = Matrix()
        when (orientation) {
            2 -> m.setScale(-1f, 1f)
            3 -> m.setRotate(180f)
            4 -> m.setScale(1f, -1f)
            5 -> { m.setRotate(90f); m.postScale(-1f, 1f) }
            6 -> m.setRotate(90f)
            7 -> { m.setRotate(-90f); m.postScale(-1f, 1f) }
            8 -> m.setRotate(-90f)
            else -> return b
        }
        return Bitmap.createBitmap(b, 0, 0, b.width, b.height, m, true).also { if (it !== b) b.recycle() }
    }

    /** Same name and format. The new file carries no Exif at all, so no location either. */
    private fun photo(src: File, out: File, target: Long, check: () -> Unit, progress: (Int, Int) -> Unit): Long {
        progress(0, 1)
        val orientation = try { ExifInterface(src.absolutePath).getAttributeInt(ExifInterface.TAG_ORIENTATION, 1) } catch (_: Exception) { 1 }
        for ((side, quality) in PICTURE_STEPS) {
            check()
            val b = upright(decode(side) { BitmapFactory.decodeFile(src.absolutePath, it) }, orientation)
            check()
            val ok = out.outputStream().use { encode(b, format(ext(src.name)), quality, it) }
            b.recycle()
            if (!ok) throw IOException("not written")
            if (out.length() <= target) break
        }
        progress(1, 1)
        return out.length()
    }

    // ------------------------------------------------------------ Word and PowerPoint

    private fun isPicture(e: ZipEntry) = (e.name.startsWith("word/media/") || e.name.startsWith("ppt/media/")) &&
        ext(e.name).let { it == "png" || it == "jpg" || it == "jpeg" } && e.size in BIG_PICTURE..MAX_PICTURE

    /** The picture saved smaller in its own format, or as it was when that is no gain. */
    private fun smallerPicture(bytes: ByteArray, kind: String, side: Int, quality: Int, scratch: File): ByteArray {
        val b = try { decode(side) { BitmapFactory.decodeByteArray(bytes, 0, bytes.size, it) } } catch (_: IOException) { return bytes }
        val out = ByteArrayOutputStream()
        if (!encode(b, format(kind), quality, out)) throw IOException("not written")
        b.recycle()
        val small = out.toByteArray()
        // the document shows the picture as it always did only if a camera's "turn me" note stays with it
        val turn = if (kind == "png") 1 else try { ExifInterface(bytes.inputStream()).getAttributeInt(ExifInterface.TAG_ORIENTATION, 1) } catch (_: Exception) { 1 }
        val done = if (turn <= 1) small else try {
            scratch.writeBytes(small)
            ExifInterface(scratch.absolutePath).apply { setAttribute(ExifInterface.TAG_ORIENTATION, turn.toString()); saveAttributes() }
            scratch.readBytes()
        } finally { scratch.delete() }
        return if (done.size < bytes.size) done else bytes
    }

    /** Copies at most [left] bytes; more means the file unpacks to far more than any real document. */
    private fun copy(i: InputStream, o: OutputStream, left: Long, check: () -> Unit): Long {
        val buf = ByteArray(64 * 1024)
        var n = 0L
        while (true) {
            check()
            val r = i.read(buf)
            if (r < 0) return n
            n += r
            if (n > left) throw Refused("This file unpacks to far more than a document should, so the app left it alone.")
            o.write(buf, 0, r)
        }
    }

    private fun office(src: File, out: File, target: Long, check: () -> Unit, progress: (Int, Int) -> Unit): Long {
        ZipFile(src).use { zip ->
            val entries = zip.entries().toList()
            if (entries.size > MAX_ENTRIES) throw Refused("This file has too many parts, so the app left it alone.")
            if (entries.any { e -> e.name.startsWith("/") || '\\' in e.name || e.name.split('/').any { it == ".." } })
                throw Refused("This file has unsafe parts inside, so the app left it alone.")
            val pictures = entries.count(::isPicture)
            val scratch = File(out.path + ".pic")
            for ((step, s) in DOC_STEPS.withIndex()) {
                val last = step == DOC_STEPS.lastIndex
                var done = 0
                var left = MAX_UNZIPPED
                var over = false
                progress(0, pictures)
                ZipOutputStream(out.outputStream().buffered()).use { z ->
                    for (e in entries) {
                        check()
                        val to = ZipEntry(e.name).apply { if (e.time >= 0) time = e.time }
                        if (isPicture(e)) {
                            val raw = ByteArrayOutputStream()
                            left -= zip.getInputStream(e).use { copy(it, raw, minOf(left, MAX_PICTURE), check) }
                            val bytes = smallerPicture(raw.toByteArray(), ext(e.name), s.first, s.second, scratch)
                            z.putNextEntry(to); z.write(bytes)
                            progress(++done, pictures)
                        } else {
                            // a part stored unpacked stays unpacked
                            if (e.method == ZipEntry.STORED) { to.method = ZipEntry.STORED; to.size = e.size; to.compressedSize = e.size; to.crc = e.crc }
                            z.putNextEntry(to)
                            left -= zip.getInputStream(e).use { copy(it, z, left, check) }
                        }
                        z.closeEntry()
                        // no need to finish a step that is already too big
                        if (!last) { z.flush(); if (out.length() > target) { over = true; break } }
                    }
                }
                if (!over && out.length() <= target) break
            }
        }
        return out.length()
    }

    // ------------------------------------------------------------ PDF

    private class Counted(o: OutputStream) : FilterOutputStream(o) {
        var n = 0L
        override fun write(b: Int) { out.write(b); n++ }
        override fun write(b: ByteArray, off: Int, len: Int) { out.write(b, off, len); n += len }
    }

    /**
     * Pages as JPEG pictures in a PDF written by hand: Android's PdfDocument stores pictures without loss, which
     * makes photos of pages bigger. Each page keeps its size as it is seen (a turned page stays turned).
     * Returns false when [stopAt] was passed and the rest was not written.
     */
    private fun writePages(pages: PageSource, out: File, dpi: Int, quality: Int, stopAt: Long, check: () -> Unit, progress: (Int, Int) -> Unit): Boolean {
        val n = pages.count
        val at = LongArray(3 + n * 3)
        Counted(out.outputStream().buffered()).use { o ->
            fun put(s: String) = o.write(s.toByteArray(Charsets.ISO_8859_1))
            fun obj(id: Int, dict: String, stream: ByteArray? = null) {
                at[id] = o.n
                put("$id 0 obj\n$dict\n")
                if (stream != null) { put("stream\n"); o.write(stream); put("\nendstream\n") }
                put("endobj\n")
            }
            put("%PDF-1.4\n")
            obj(1, "<< /Type /Catalog /Pages 2 0 R >>")
            obj(2, "<< /Type /Pages /Count $n /Kids [${(0 until n).joinToString(" ") { "${3 + it * 3} 0 R" }}] >>")
            progress(0, n)
            for (i in 0 until n) {
                check()
                val (wp, hp) = pages.size(i)
                var scale = dpi / 72f
                val px = wp.toDouble() * scale * hp * scale
                if (px > MAX_PIXELS) scale *= Math.sqrt(MAX_PIXELS / px).toFloat()
                val bmp = Bitmap.createBitmap(maxOf(1, (wp * scale).toInt()), maxOf(1, (hp * scale).toInt()), Bitmap.Config.ARGB_8888)
                pages.draw(i, bmp)
                val jpg = ByteArrayOutputStream().also { if (!encode(bmp, Bitmap.CompressFormat.JPEG, quality, it)) throw IOException("not written") }.toByteArray()
                val w = bmp.width; val h = bmp.height
                bmp.recycle()
                val page = 3 + i * 3
                fun num(f: Float) = if (f == f.toInt().toFloat()) f.toInt().toString() else "%.2f".format(Locale.ROOT, f)
                obj(page, "<< /Type /Page /Parent 2 0 R /MediaBox [0 0 ${num(wp)} ${num(hp)}] /Resources << /XObject << /P ${page + 2} 0 R >> >> /Contents ${page + 1} 0 R >>")
                val draw = "q ${num(wp)} 0 0 ${num(hp)} 0 0 cm /P Do Q".toByteArray()
                obj(page + 1, "<< /Length ${draw.size} >>", draw)
                obj(page + 2, "<< /Type /XObject /Subtype /Image /Width $w /Height $h /ColorSpace /DeviceRGB /BitsPerComponent 8 /Filter /DCTDecode /Length ${jpg.size} >>", jpg)
                progress(i + 1, n)
                if (o.n > stopAt) return false
            }
            val xref = o.n
            put("xref\n0 ${at.size}\n0000000000 65535 f \n")
            for (id in 1 until at.size) put("%010d 00000 n \n".format(Locale.ROOT, at[id]))
            put("trailer\n<< /Size ${at.size} /Root 1 0 R >>\nstartxref\n$xref\n%%EOF\n")
        }
        return true
    }

    private fun pdf(src: File, out: File, target: Long, limit: Long, check: () -> Unit, progress: (Int, Int) -> Unit): Long {
        val pages = open(src)
        try {
            if (pdfKind(src) == Pdf.KEEP) throw Refused(MARKED_PDF)
            for ((step, s) in PDF_STEPS.withIndex()) {
                val last = step == PDF_STEPS.lastIndex
                if (writePages(pages, out, s.first, s.second, if (last) Long.MAX_VALUE else target, check, progress) && out.length() <= target) break
            }
        } finally { pages.close() }
        return out.length()
    }

    /** The PDF opened for drawing; [Refused] when it is locked, broken or empty. */
    private fun open(src: File): PageSource {
        val p = try { openPdf(src) } catch (_: Exception) { throw Refused(LOCKED_PDF) }
        if (p.count < 1) { p.close(); throw Refused(LOCKED_PDF) }
        return p
    }

    /** True when the PDF can be opened for drawing. */
    fun opens(src: File): Boolean = try { open(src).close(); true } catch (_: Exception) { false }

    // ------------------------------------------------------------ what a PDF holds

    /**
     * [SCAN]: surely only pictures of pages. [ASK]: its text would become pictures. [ASK_UNSURE]: not all of it could
     * be checked. [KEEP]: it has writing or form answers on top, which PdfRenderer does not draw.
     */
    enum class Pdf { SCAN, ASK, ASK_UNSURE, KEEP }

    private class Latin(private val b: java.nio.ByteBuffer, private val from: Int = 0, private val to: Int = b.limit()) : CharSequence {
        override val length get() = to - from
        override fun get(index: Int) = (b.get(from + index).toInt() and 0xFF).toChar()
        override fun subSequence(startIndex: Int, endIndex: Int) = Latin(b, from + startIndex, from + endIndex)
        override fun toString() = buildString(length) { for (i in 0 until this@Latin.length) append(this@Latin[i]) }
    }

    private val TEXT_START = Regex("""(?<![^\s\]>)])BT(?![^\s\[(</])""")
    private val IMAGE = Regex("""/Subtype\s*/Image""")
    private val PACKED = Regex("""/Type\s*/ObjStm""")
    private val NOT_A_PAGE = Regex("""/Type\s*/(XRef|Metadata)|/Length1\b|/Subtype\s*/(Type1C|CIDFontType0C|OpenType|XML)""")
    private val FILTER = Regex("""/Filter\s*(\[[^\]]*]|/\w+)""")
    private val PREDICTOR = Regex("""/Predictor\s+([2-9]|1\d)""")
    private val NAME_ESCAPE = Regex("""#([0-9A-Fa-f]{2})""")
    /** What may stand between a name and its value: white space and comments. */
    private const val GAP = """[\s\x00]*+(?:%[^\r\n]*+[\r\n][\s\x00]*+)*+"""
    /** Every kind of annotation but a link. The names are not used for anything else. */
    private val MARK = Regex("/Subtype$GAP/(Text|FreeText|Line|Square|Circle|Polygon|PolyLine|Highlight|Underline|Squiggly|StrikeOut|Stamp|Caret|Ink|Popup|FileAttachment|Sound|Movie|Widget|Screen|PrinterMark|TrapNet|Watermark|3D|Redact|Projection|RichMedia)(?![A-Za-z0-9])")
    private val LINK = Regex("/Subtype$GAP/Link(?![A-Za-z0-9])")
    private val ANNOTS = Regex("/Annots(?!$GAP\\[$GAP])")
    private val FORM = Regex("""/AcroForm(?![A-Za-z0-9])""")
    private val FIELDS = Regex("/Fields(?![A-Za-z0-9])(?!$GAP\\[$GAP])")
    private val NO_FIELDS = Regex("/Fields$GAP\\[$GAP]")

    /** What the dictionaries seen so far say. */
    private class Seen {
        var mark = false
        var link = false
        var annots = false
        var form = false
        var fields = false
        var noFields = false
        var unsure = false

        fun read(raw: CharSequence) {
            var t = raw.toString()
            // a name may spell any of its letters as #xx
            if ('#' in t) t = NAME_ESCAPE.replace(t) { java.util.regex.Matcher.quoteReplacement(it.groupValues[1].toInt(16).toChar().toString()) }
            if (MARK.containsMatchIn(t)) mark = true
            if (LINK.containsMatchIn(t)) link = true
            if (ANNOTS.containsMatchIn(t)) annots = true
            if (FORM.containsMatchIn(t)) form = true
            if (FIELDS.containsMatchIn(t)) fields = true
            if (NO_FIELDS.containsMatchIn(t)) noFields = true
        }
    }

    /**
     * Reads every dictionary, those packed in object streams too, and every stream that can draw a page. Text is
     * always drawn from a stream of its own in the file (never packed inside another).
     */
    fun pdfKind(src: File): Pdf = try {
        // read whole (a mapped file stays locked on some systems); past 100 MB it is not worth the memory: ask
        if (src.length() > 100L shl 20) Pdf.ASK_UNSURE else kindOf(java.nio.ByteBuffer.wrap(src.readBytes()))
    } catch (_: Exception) { Pdf.ASK_UNSURE } catch (_: OutOfMemoryError) { Pdf.ASK_UNSURE }
        // Android's patterns run out of stack on a very odd file
        catch (_: StackOverflowError) { Pdf.ASK_UNSURE }

    private fun kindOf(map: java.nio.ByteBuffer): Pdf {
        val s = Latin(map)
        val seen = Seen()
        var text = false
        var pictures = 0
        var unpacked = 64L shl 20
        var from = 0
        var done = 0
        seen.unsure = s.indexOf("/Encrypt") >= 0
        /** Outside the streams; an "endstream" there means a stream was not recognised. */
        fun dictionaries(to: Int) {
            val part = s.subSequence(done, to)
            if (part.indexOf("endstream") >= 0) seen.unsure = true
            seen.read(part)
        }
        while (true) {
            val word = s.indexOf("stream", from)
            if (word < 0) break
            var start = word + 6
            if (start < s.length && s[start] == '\r') start++
            var before = word - 1
            while (before > 0 && s[before].isWhitespace()) before--
            // the keyword follows a dictionary's ">>" and ends its line; anything else is just the word
            if (start >= s.length || s[start] != '\n' || before < 1 || s[before] != '>' || s[before - 1] != '>') { from = word + 6; continue }
            start++
            val end = s.indexOf("endstream", start)
            if (end < 0) { seen.unsure = true; break }
            dictionaries(word)
            done = end + 9
            from = done
            val head = s.lastIndexOf("obj", word)
            if (head < 1 || !s[head - 1].isWhitespace() || word - head > 65_536) { seen.unsure = true; continue }
            var dict = s.subSequence(head, word).toString()
            if ('#' in dict) dict = NAME_ESCAPE.replace(dict) { java.util.regex.Matcher.quoteReplacement(it.groupValues[1].toInt(16).toChar().toString()) }
            val objects = PACKED.containsMatchIn(dict)
            if (!objects && IMAGE.containsMatchIn(dict)) { pictures++; continue }
            if (!objects && (NOT_A_PAGE.containsMatchIn(dict) || text)) continue
            val filter = FILTER.find(dict)?.groupValues?.get(1)?.trim('[', ']', ' ', '/')
            // a filter named elsewhere ("/Filter 12 0 R") or one the app can't undo
            if (if (filter == null) "/Filter" in dict else filter != "FlateDecode" && filter != "Fl") { seen.unsure = true; continue }
            // the line end before "endstream" stays in: packed data can itself end in such a byte, and extra ones do no harm
            val raw = map.duplicate().apply { position(start); limit(end) }
            val bytes = object : InputStream() {
                override fun read() = if (raw.hasRemaining()) raw.get().toInt() and 0xFF else -1
                override fun read(b: ByteArray, off: Int, len: Int) =
                    if (!raw.hasRemaining()) -1 else minOf(len, raw.remaining()).also { raw.get(b, off, it) }
            }
            try {
                val plain = if (filter == null) bytes else InflaterInputStream(bytes, Inflater())
                if (!objects) { if (hasText(plain)) text = true; continue }
                if (PREDICTOR.containsMatchIn(dict)) { seen.unsure = true; continue }
                val out = ByteArrayOutputStream()
                val buf = ByteArray(64 * 1024)
                while (unpacked >= 0) {
                    val n = plain.read(buf)
                    if (n < 0) break
                    unpacked -= n
                    out.write(buf, 0, n)
                }
                if (unpacked < 0) seen.unsure = true else seen.read(out.toString("ISO-8859-1"))
            } catch (_: IOException) { seen.unsure = true }
        }
        dictionaries(s.length)
        // annotations listed but none of them found
        if (seen.annots && !seen.link) seen.unsure = true
        return when {
            seen.mark || (seen.form && (seen.fields || !seen.noFields)) -> Pdf.KEEP
            seen.unsure -> Pdf.ASK_UNSURE
            text || pictures == 0 -> Pdf.ASK
            else -> Pdf.SCAN
        }
    }

    /** Looks for the start of a text object, a piece at a time; a stream too big to be a page counts as text. */
    private fun hasText(i: InputStream): Boolean {
        val buf = ByteArray(64 * 1024)
        var tail = " "
        var total = 0L
        while (true) {
            val n = i.read(buf)
            if (n < 0) return TEXT_START.containsMatchIn("$tail ")
            total += n
            if (total > 32L shl 20) return true
            val piece = tail + String(buf, 0, n, Charsets.ISO_8859_1)
            // the last two characters wait for the next piece, so a "BT" cut in half is still seen
            TEXT_START.find(piece)?.let { if (it.range.last < piece.length - 1) return true }
            tail = piece.takeLast(3)
        }
    }
}
