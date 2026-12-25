package my.spectrum.notify

import android.app.AlertDialog
import android.content.Intent
import android.graphics.Bitmap
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowAlertDialog
import java.io.File
import java.net.URLDecoder
import java.util.concurrent.CountDownLatch

/** "Make it smaller" on the hand-in screen: nothing is sent, the original stays, and it can be taken back. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = android.app.Application::class)
class ShrinkScreenTest {
    private val ctx get() = RuntimeEnvironment.getApplication()
    private lateinit var server: TlsStandIn
    private val hits = java.util.Collections.synchronizedList(ArrayList<String>())
    private var limit = 1_500_000L
    private val dir get() = SubmitActivity.staging(ctx, "a55")

    @Before fun start() {
        server = TlsStandIn()
        server.route("/webservice/upload.php") { _, _ -> hits += "upload"; "[]".toByteArray() }
        server.route("/webservice/rest/server.php") { raw, _ ->
            val fn = URLDecoder.decode(raw.toString(Charsets.UTF_8).split('&').first { it.startsWith("wsfunction=") }.substringAfter('='), "UTF-8")
            hits += fn
            when (fn) {
                "core_webservice_get_site_info" -> """{"uploadfiles":1}"""
                "mod_assign_get_assignments" -> """{"courses":[{"id":9,"assignments":[{"id":55,"cmid":1234,"course":9,"name":"Lab","submissiondrafts":1,
                    "configs":[{"plugin":"file","subtype":"assignsubmission","name":"enabled","value":"1"},
                    {"plugin":"file","subtype":"assignsubmission","name":"maxsubmissionsizebytes","value":"$limit"}]}]}]}"""
                "mod_assign_get_submission_status" -> """{"lastattempt":{"canedit":true,"submission":{"status":"new","plugins":[]}}}"""
                else -> "[]"
            }.toByteArray()
        }
        server.start()
        val store = Class.forName("my.spectrum.notify.Prefs\$SecureStore")
        fun set(name: String, v: Any) = store.getDeclaredField(name).apply { isAccessible = true }.set(null, v)
        set("owner", ctx.applicationContext)
        set("store", ctx.getSharedPreferences("fake_secure", 0).also { it.edit().putString("token", "T").commit() })
        Prefs(ctx).site = "https://127.0.0.1:${server.port}"
        dir.deleteRecursively(); dir.mkdirs()
    }

    @After fun stop() {
        server.stop(); Shrink.openPdf = ::PdfPages
        assertTrue("nothing is ever sent by itself: $hits", hits.none { it == "upload" || "save" in it || "submit_for" in it })
    }

    private fun all(v: View): List<View> = listOf(v) + if (v is ViewGroup) (0 until v.childCount).flatMap { all(v.getChildAt(it)) } else emptyList()
    private fun texts(a: SubmitActivity) = all(a.window.decorView).filter { it.isShown || it.visibility == View.VISIBLE }.filterIsInstance<TextView>().map { it.text.toString() }
    private fun find(a: SubmitActivity, label: String) = all(a.window.decorView).filterIsInstance<TextView>().firstOrNull { it.text.toString() == label }
    private fun tap(a: SubmitActivity, label: String) { find(a, label)!!.performClick(); shadowOf(Looper.getMainLooper()).idle() }

    private fun waitFor(what: String, a: SubmitActivity? = null, done: () -> Boolean) {
        val until = System.currentTimeMillis() + 60_000
        while (!done()) {
            check(System.currentTimeMillis() < until) { "timed out: $what; " + a?.let { texts(it) } }
            Thread.sleep(30); shadowOf(Looper.getMainLooper()).idle()
        }
    }

    private fun intent() = Intent(ctx, SubmitActivity::class.java).putExtra(SubmitActivity.EXTRA_NAME, "Lab").putExtra(SubmitActivity.EXTRA_INSTANCE, 55L)
    private fun loaded(a: SubmitActivity) = texts(a).any { it.startsWith("On Spectrum now") }
    private fun open(): SubmitActivity = Robolectric.buildActivity(SubmitActivity::class.java, intent()).setup().get().also { a -> waitFor("load", a) { loaded(a) } }

    private fun photo() = File(dir, "photo.jpg").apply { writeBytes(Samples.bytes(Samples.picture(2400, 1800))) }
    private fun leftovers() = File(ctx.cacheDir, "shrink").listFiles().orEmpty().toList()
    private fun resultShown(a: SubmitActivity) = texts(a).any { it.startsWith("Now ") && it.endsWith("Look at it before you hand it in.") }

    @Test fun buttonOnlyForTooBigFilesWeCanShrink() {
        for (n in listOf("v.mp4", "z.zip", "old.doc", "old.ppt")) File(dir, n).writeBytes(ByteArray(limit.toInt() + 1))
        File(dir, "small.pdf").writeText("%PDF")
        val a = open()
        assertTrue(texts(a).any { "the limit is" in it })
        assertTrue(texts(a).toString(), texts(a).none { it.startsWith("Make it smaller") })
    }

    @Test fun smallerCopyReplacesItAndTheOriginalComesBack() {
        val f = photo(); limit = f.length() / 2
        val before = f.readBytes()
        val a = open()
        tap(a, "Make it smaller")
        waitFor("result", a) { resultShown(a) }
        assertTrue("same name, smaller", f.length() in 1..limit)
        assertArrayEquals("original untouched", before, File(dir, "originals/photo.jpg").readBytes())
        assertTrue(find(a, "Submit to Spectrum")!!.isEnabled)
        assertTrue(find(a, "Open") != null && find(a, "Make it smaller") == null)
        assertTrue(leftovers().isEmpty())

        tap(a, "Use the original")
        assertArrayEquals(before, f.readBytes())
        assertFalse(File(dir, "originals/photo.jpg").exists())
        assertFalse(resultShown(a))
    }

    /** The limit can drop after a copy was made: the next try starts from your file again, and it is still there. */
    @Test fun aSecondTryNeverLosesTheOriginal() {
        val f = photo(); limit = f.length() / 2
        val before = f.readBytes()
        tap(open(), "Make it smaller")
        waitFor("first") { File(dir, "originals/photo.jpg").exists() && leftovers().isEmpty() }
        limit = f.length() / 2
        val a = open()
        tap(a, "Make it smaller")
        waitFor("second", a) { f.exists() && f.length() <= limit && leftovers().isEmpty() }
        assertArrayEquals(before, File(dir, "originals/photo.jpg").readBytes())
    }

    @Test fun cannotFitKeepsTheOriginal() {
        val f = photo(); limit = 2000
        val before = f.readBytes()
        val a = open()
        tap(a, "Make it smaller")
        waitFor("message", a) { texts(a).any { it.startsWith("Couldn't get it under") } }
        assertArrayEquals(before, f.readBytes())
        assertFalse(File(dir, "originals/photo.jpg").exists())
        assertTrue(leftovers().isEmpty())
    }

    @Test fun textPdfAsksFirst() {
        val f = Samples.pdf(File(dir, "essay.pdf"), "BT (words) Tj ET")
        val before = f.readBytes()
        Shrink.openPdf = { Samples.Pages(2) }
        val a = open()
        fun ask(): AlertDialog {
            ShadowAlertDialog.reset()
            tap(a, "Make it smaller")
            waitFor("question", a) { ShadowAlertDialog.getLatestAlertDialog() != null }
            return ShadowAlertDialog.getLatestAlertDialog()
        }
        val d = ask()
        assertTrue(shadowOf(d).message.toString(), "Turnitin" in shadowOf(d).message.toString())
        d.getButton(AlertDialog.BUTTON_NEGATIVE).performClick(); shadowOf(Looper.getMainLooper()).idle()
        assertArrayEquals(before, f.readBytes())
        assertTrue(leftovers().isEmpty())
        ask().getButton(AlertDialog.BUTTON_POSITIVE).performClick()
        waitFor("result", a) { resultShown(a) }
        assertTrue(f.length() < limit)
    }

    @Test fun aPdfWithPenAnswersIsLeftAlone() {
        val f = Samples.pdf(File(dir, "sheet.pdf"), "q /I Do Q", more = Samples.obj(6, "<< /Subtype /Ink >>"))
        val before = f.readBytes()
        Shrink.openPdf = { Samples.Pages(1) }
        val a = open()
        ShadowAlertDialog.reset()
        tap(a, "Make it smaller")
        waitFor("message", a) { texts(a).any { it.startsWith("This PDF has writing or form answers") } }
        assertTrue("no question: it is not offered at all", ShadowAlertDialog.getLatestAlertDialog() == null)
        assertArrayEquals(before, f.readBytes())
        assertFalse(File(dir, "originals/sheet.pdf").exists())
        assertTrue(leftovers().isEmpty())
    }

    @Test fun aPdfThatCannotBeCheckedSaysWritingMayDisappear() {
        Samples.pdf(File(dir, "odd.pdf"), "q /I Do Q", filter = "LZWDecode")
        Shrink.openPdf = { Samples.Pages(1) }
        val a = open()
        ShadowAlertDialog.reset()
        tap(a, "Make it smaller")
        waitFor("question", a) { ShadowAlertDialog.getLatestAlertDialog() != null }
        val said = shadowOf(ShadowAlertDialog.getLatestAlertDialog()).message.toString()
        assertTrue(said, "Turnitin" in said && "may disappear" in said)
    }

    /** A file still being copied in is not in the list (so it can't be sent), and a failed copy leaves nothing. */
    @Test fun aHalfCopiedFileIsNeverListed() {
        val a = open()
        val gate = CountDownLatch(1)
        val halfway = CountDownLatch(1)
        fun add(name: String, fail: Boolean) {
            val uri = android.net.Uri.parse("content://made.up/$name")
            var sent = false
            shadowOf(ctx.contentResolver).registerInputStream(uri, object : java.io.InputStream() {
                override fun read(): Int = throw UnsupportedOperationException()
                override fun read(b: ByteArray, off: Int, len: Int): Int {
                    if (!sent) { sent = true; return minOf(len, 100).also { b.fill(1, off, off + it) } }
                    halfway.countDown(); gate.await(30, java.util.concurrent.TimeUnit.SECONDS)
                    if (fail) throw java.io.IOException("lost on purpose")
                    return -1
                }
            })
            tap(a, "Add a file")
            val asked = shadowOf(a).nextStartedActivityForResult
            shadowOf(a).receiveResult(asked.intent, android.app.Activity.RESULT_OK, Intent().setData(uri))
        }
        fun listed() = dir.listFiles().orEmpty().filter { it.isFile }.map { it.name }

        add("broken.pdf", fail = true)
        assertTrue("the copy never started", halfway.await(20, java.util.concurrent.TimeUnit.SECONDS))
        assertEquals(emptyList<String>(), listed())
        gate.countDown()
        waitFor("failure", a) { org.robolectric.shadows.ShadowToast.getTextOfLatestToast()?.contains("could not be read") == true }
        assertEquals(emptyList<String>(), listed())
        assertTrue(File(ctx.cacheDir, "incoming").listFiles().orEmpty().isEmpty())

        add("notes.pdf", fail = false)
        waitFor("added", a) { "notes.pdf" in texts(a) }
        assertEquals(listOf("notes.pdf"), listed())
        assertTrue(File(ctx.cacheDir, "incoming").listFiles().orEmpty().isEmpty())
    }

    @Test fun cancelLeavesNothing() {
        val f = Samples.pdf(File(dir, "scan.pdf"), "q /I Do Q")
        val before = f.readBytes()
        val gate = CountDownLatch(1)
        Shrink.openPdf = { Samples.Pages(5, gate) }
        val a = open()
        tap(a, "Make it smaller")
        assertFalse("no sending meanwhile", find(a, "Submit to Spectrum")!!.isEnabled)
        tap(a, "Cancel")
        gate.countDown()
        waitFor("stopped", a) { find(a, "Make it smaller") != null && leftovers().isEmpty() }
        assertArrayEquals(before, f.readBytes())
        assertEquals(listOf("scan.pdf"), dir.list()!!.toList().filter { it != "originals" })
    }

    @Test fun rotationKeepsGoingAndLeavingStops() {
        val f = Samples.pdf(File(dir, "scan.pdf"), "q /I Do Q")
        val before = f.readBytes()
        var gate = CountDownLatch(1)
        Shrink.openPdf = { Samples.Pages(2, gate) }
        val screen = Robolectric.buildActivity(SubmitActivity::class.java, intent()).setup()
        waitFor("load") { loaded(screen.get()) }
        tap(screen.get(), "Make it smaller")
        screen.recreate()
        waitFor("load again") { loaded(screen.get()) }
        assertTrue(find(screen.get(), "Cancel") != null)
        gate.countDown()
        waitFor("result", screen.get()) { resultShown(screen.get()) }
        assertTrue(f.length() < limit)

        tap(screen.get(), "Use the original")
        gate = CountDownLatch(1)
        tap(screen.get(), "Make it smaller")
        screen.get().finish(); screen.pause().stop().destroy()
        gate.countDown()
        // the next screen offers the button again once the stopped one is done
        val next = open()
        waitFor("stopped", next) { find(next, "Make it smaller") != null && leftovers().isEmpty() }
        assertArrayEquals(before, f.readBytes())
    }
}
