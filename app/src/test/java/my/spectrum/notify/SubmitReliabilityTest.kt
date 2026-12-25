package my.spectrum.notify

import android.app.AlertDialog
import android.content.Intent
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import org.junit.After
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
import org.robolectric.shadows.ShadowAlertDialog
import java.io.File
import java.net.URLDecoder

/** The real Submit screen against a stand-in Spectrum that loses or spoils a reply. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
class SubmitReliabilityTest {
    private val SUBMITTED_LINE = "Submit is off because this work is already submitted on Spectrum."
    private val ctx get() = RuntimeEnvironment.getApplication()
    private lateinit var server: TlsStandIn

    /** What "Spectrum" really holds. */
    @Volatile private var state = "new"
    @Volatile private var saved = false
    private var drafts = 1
    /** wsfunction (or "upload") to what goes wrong with its reply: "drop" (after doing the work), or a body. */
    private val fault = java.util.concurrent.ConcurrentHashMap<String, String>()
    /** While set, uploads wait for it: a send that is still running. */
    @Volatile private var uploadGate: java.util.concurrent.CountDownLatch? = null
    private val hits = java.util.Collections.synchronizedList(ArrayList<String>())

    private fun reply(fn: String, work: () -> String): ByteArray {
        hits += fn
        val f = fault[fn]
        if (f == "reset once") { fault.remove(fn); throw Reset() }
        if (f == "html once") { fault.remove(fn); return "<html>502</html>".toByteArray() }
        if (f != null && f != "drop" && f != "reset") return f.toByteArray()
        val out = work()
        if (f == "drop") throw java.io.IOException("reply lost on purpose")
        if (f == "reset") throw Reset()
        return out.toByteArray()
    }

    @Before fun start() {
        server = TlsStandIn()
        server.route("/webservice/upload.php") { _, _ -> uploadGate?.await(); reply("upload") { """[{"itemid":777,"filename":"Lab3.pdf","author":"A"}]""" } }
        server.route("/webservice/rest/server.php") { raw, _ ->
            val fn = raw.toString(Charsets.UTF_8).split('&').first { it.startsWith("wsfunction=") }.substringAfter('=')
                .let { URLDecoder.decode(it, "UTF-8") }
            reply(fn) {
                when (fn) {
                    "core_webservice_get_site_info" -> """{"uploadfiles":1}"""
                    "mod_assign_get_assignments" -> """{"courses":[{"id":9,"assignments":[{"id":55,"cmid":1234,"course":9,"name":"Lab","submissiondrafts":$drafts,
                        "configs":[{"plugin":"file","subtype":"assignsubmission","name":"enabled","value":"1"}]}]}]}"""
                    "mod_assign_save_submission" ->
                        // Moodle refuses to change a submission that has been submitted for grading
                        if (state == "submitted") """[{"warningcode":"couldnotsavesubmission","message":"Could not save submission."}]"""
                        else { saved = true; state = "draft"; "[]" }
                    "mod_assign_submit_for_grading" -> { state = "submitted"; "[]" }
                    "mod_assign_get_submission_status" -> {
                        val files = if (saved) """[{"filename":"Lab3.pdf"}]""" else "[]"
                        """{"lastattempt":{"canedit":true,"submission":{"status":"$state","plugins":[{"type":"file","fileareas":[{"files":$files}]}]}}}"""
                    }
                    else -> "[]"
                }
            }
        }
        server.start()
        // Robolectric has no Android Keystore: put a plain store where Prefs keeps the encrypted one
        val store = Class.forName("my.spectrum.notify.Prefs\$SecureStore")
        fun set(name: String, v: Any) = store.getDeclaredField(name).apply { isAccessible = true }.set(null, v)
        set("owner", ctx.applicationContext)
        set("store", ctx.getSharedPreferences("fake_secure", 0).also { it.edit().putString("token", "T").commit() })
        Prefs(ctx).site = "https://127.0.0.1:${server.port}"
    }

    @After fun stop() = server.stop()

    private fun texts(v: View): List<String> = when (v) {
        is TextView -> listOf(v.text.toString())
        is ViewGroup -> (0 until v.childCount).flatMap { texts(v.getChildAt(it)) }
        else -> emptyList()
    }

    private fun waitFor(what: String, done: () -> Boolean) {
        val until = System.currentTimeMillis() + 20_000
        while (!done()) {
            check(System.currentTimeMillis() < until) { "timed out: $what; calls=$hits" }
            Thread.sleep(30); shadowOf(Looper.getMainLooper()).idle()
        }
    }

    private fun intent() = Intent(ctx, SubmitActivity::class.java).putExtra(SubmitActivity.EXTRA_NAME, "Lab").putExtra(SubmitActivity.EXTRA_INSTANCE, 55L)

    private fun loaded(v: View) = texts(v).none { it.startsWith("Checking this assignment") }

    private fun open(): SubmitActivity {
        SubmitActivity.staging(ctx, "a55").listFiles()?.forEach { it.delete() }
        File(SubmitActivity.staging(ctx, "a55"), "Lab3.pdf").writeText("%PDF")
        val act = Robolectric.buildActivity(SubmitActivity::class.java, intent()).setup().get()
        waitFor("load") { loaded(act.window.decorView) }
        return act
    }

    private fun button(v: View, label: String): TextView? = if (v is TextView && v.text.toString() == label) v
        else (v as? ViewGroup)?.let { g -> (0 until g.childCount).firstNotNullOfOrNull { button(g.getChildAt(it), label) } }

    private fun pressSend(act: SubmitActivity): AlertDialog {
        ShadowAlertDialog.reset()
        button(act.window.decorView, "Submit to Spectrum")!!.performClick()
        shadowOf(Looper.getMainLooper()).idle()
        val ask = ShadowAlertDialog.getLatestAlertDialog()
        ask.getButton(AlertDialog.BUTTON_POSITIVE).performClick()
        return ask
    }

    private fun result(ask: AlertDialog): String {
        waitFor("result dialog") { ShadowAlertDialog.getLatestAlertDialog() !== ask }
        val d = shadowOf(ShadowAlertDialog.getLatestAlertDialog())
        return "${d.title} | ${d.message}".also { println("DIALOG (${fault}; spectrum=$state saved=$saved; calls=$hits): $it") }
    }
    /** Presses Submit and Send, returns "title | message" of the dialog that follows. */
    private fun send(act: SubmitActivity) = result(pressSend(act))

    private fun count(fn: String) = hits.count { it == fn }

    private fun mustNotDeny(dialog: String) = assertFalse("Spectrum holds the files (state=$state) but the app says: $dialog", saved && "Nothing was submitted" in dialog)

    @Test fun control_uploadReplyLost() { fault["upload"] = "drop"; val d = send(open()); assertEquals("new", state); assertTrue(d, d.startsWith("Not sent") && "Nothing was submitted" in d) }

    @Test fun saveReplyLost() { fault["mod_assign_save_submission"] = "drop"; val d = send(open()); mustNotDeny(d); assertTrue(d, d.startsWith("Draft saved, not submitted")) }

    @Test fun submitReplyLost() { fault["mod_assign_submit_for_grading"] = "drop"; val d = send(open()); mustNotDeny(d); assertTrue(d, d.startsWith("Submitted")) }

    @Test fun submitAnswersHtmlAfterSave() {
        fault["mod_assign_submit_for_grading"] = "<html>502 Bad Gateway</html>"
        val d = send(open())
        mustNotDeny(d)
        // Spectrum may still be submitting behind the proxy that answered, so no flat "not submitted"
        assertTrue(d, d.startsWith("Not confirmed") && "<html>" !in d && "JSONObject" !in d && "NOT submitted" !in d)
    }

    /** A proxy's error page for the save, with the files not there yet: Spectrum may still be saving. */
    @Test fun saveAnswersHtmlIsNotCalledNothingSubmitted() {
        fault["mod_assign_save_submission"] = "<html>504 Gateway Timeout</html>"
        val d = send(open())
        assertTrue(d, d.startsWith("Not confirmed") && "Nothing was submitted" !in d && "HTTP 200" in d)
    }

    @Test fun oneErrorPageOnOpenRecoversByItself() {
        fault["core_webservice_get_site_info"] = "html once"
        assertTrue(button(open().window.decorView, "Submit to Spectrum")!!.isEnabled)
    }

    private fun work() = ctx.getSharedPreferences("work", 0)

    /** The course page's "Draft at …" goes as soon as this screen sees the work handed in. */
    @Test fun handingInClearsTheDraftNote() {
        work().edit().putLong("draft:55", 1L).commit()
        val act = open()
        assertTrue("still a draft when opened", work().contains("draft:55"))
        send(act)
        assertEquals("submitted", state)
        assertFalse(work().contains("draft:55"))
    }

    @Test fun openingOneAlreadyHandedInClearsTheDraftNote() {
        state = "submitted"
        work().edit().putLong("draft:55", 1L).commit()
        open()
        assertFalse(work().contains("draft:55"))
    }

    /** A second try after a lost submit reply uploads nothing and writes nothing. */
    @Test fun retryAfterLostSubmitReply() {
        fault["mod_assign_submit_for_grading"] = "drop"
        val act = open()
        send(act)
        fault.clear()
        val d = send(act)
        mustNotDeny(d)
        assertTrue(d, d.startsWith("Already submitted"))
        assertEquals(1, count("upload"))
        assertEquals(1, count("mod_assign_save_submission"))
        assertEquals(1, count("mod_assign_submit_for_grading"))
    }

    /** Losing the status read after a send that worked must not turn it into a failure. */
    @Test fun control_statusAfterSendLost() {
        val act = open()
        uploadGate = java.util.concurrent.CountDownLatch(1)
        val ask = pressSend(act)
        waitFor("check before sending") { count("mod_assign_get_submission_status") == 2 }
        fault["mod_assign_get_submission_status"] = "drop"
        uploadGate!!.countDown()
        val d = result(ask)
        assertTrue(d, d.startsWith("Sent"))
    }

    @Test fun nothingIsSentWhenSpectrumCannotBeChecked() {
        val act = open()
        fault["mod_assign_get_submission_status"] = "drop"
        val d = send(act)
        assertTrue(d, d.startsWith("Couldn't check") && "nothing was sent" in d)
        assertEquals(0, count("upload"))
    }

    @Test fun statusLostAfterAFailedSend() {
        val act = open()
        fault["mod_assign_submit_for_grading"] = "drop"
        uploadGate = java.util.concurrent.CountDownLatch(1)
        val ask = pressSend(act)
        waitFor("upload started") { count("mod_assign_get_submission_status") == 2 }
        fault["mod_assign_get_submission_status"] = "drop"
        uploadGate!!.countDown()
        val d = result(ask)
        assertTrue(d, d.startsWith("Couldn't check") && "may or may not" in d && "Nothing was submitted" !in d)
    }

    @Test fun rotatingDuringASendCannotSendTwice() {
        SubmitActivity.staging(ctx, "a55").listFiles()?.forEach { it.delete() }
        File(SubmitActivity.staging(ctx, "a55"), "Lab3.pdf").writeText("%PDF")
        val screen = Robolectric.buildActivity(SubmitActivity::class.java, intent()).setup()
        waitFor("load") { loaded(screen.get().window.decorView) }
        uploadGate = java.util.concurrent.CountDownLatch(1)
        pressSend(screen.get())
        screen.recreate()
        val again = screen.get()
        Thread.sleep(500); shadowOf(Looper.getMainLooper()).idle()
        assertFalse("Submit can be pressed while the first send runs", button(again.window.decorView, "Submit to Spectrum")!!.isEnabled)
        ShadowAlertDialog.reset()
        uploadGate!!.countDown()
        waitFor("result on the rebuilt screen") { ShadowAlertDialog.getLatestAlertDialog() != null && loaded(again.window.decorView) }
        assertEquals("Sent", shadowOf(ShadowAlertDialog.getLatestAlertDialog()).title.toString())
        assertEquals(1, count("upload"))
    }

    @Test fun rotatingDuringABackupStillSaysWhereItWent() {
        SubmitActivity.staging(ctx, "a55").listFiles()?.forEach { it.delete() }
        val file = File(SubmitActivity.staging(ctx, "a55"), "Lab3.pdf").apply { writeText("%PDF") }
        val screen = Robolectric.buildActivity(SubmitActivity::class.java, intent()).setup()
        waitFor("load") { loaded(screen.get().window.decorView) }
        ShadowAlertDialog.reset()
        button(screen.get().window.decorView, "Save to ${SnDoc.ROOT} only")!!.performClick()
        // the copy is done but its result has not reached the main thread yet
        val until = System.currentTimeMillis() + 10_000
        while (file.exists() && System.currentTimeMillis() < until) Thread.sleep(20)
        screen.recreate()
        waitFor("saved dialog on the rebuilt screen") { ShadowAlertDialog.getLatestAlertDialog()?.isShowing == true && loaded(screen.get().window.decorView) }
        val d = shadowOf(ShadowAlertDialog.getLatestAlertDialog())
        assertEquals("Saved to ${SnDoc.ROOT}", d.title.toString())
        var c: android.content.Context = ShadowAlertDialog.getLatestAlertDialog().context
        while (c !is android.app.Activity && c is android.content.ContextWrapper) c = c.baseContext
        assertTrue("the dialog is on the screen that was thrown away", c === screen.get())
    }

    private fun filesThereLine(): String {
        state = "submitted"; saved = true
        return texts(open().window.decorView).single { it.startsWith("Files there") }
    }

    @Test fun noReplaceClaimWhenSubmittedDraftsAssignmentRefusesASend() {
        assertEquals("Files there: Lab3.pdf.", filesThereLine())
    }

    @Test fun sendButtonIsOffWhenTheSendWouldBeRefused() {
        state = "submitted"; saved = true
        val screen = open().window.decorView
        assertTrue(!button(screen, "Submit to Spectrum")!!.isEnabled)
        assertEquals(View.VISIBLE, button(screen, SUBMITTED_LINE)!!.visibility)
    }

    @Test fun theSubmittedLineShowsOnlyWhenThatIsWhySubmitIsOff() {
        assertEquals(View.GONE, button(open().window.decorView, SUBMITTED_LINE)!!.visibility)
    }

    @Test fun replaceClaimStaysWhenSendingReplacesTheFiles() {
        drafts = 0
        assertEquals("Files there: Lab3.pdf. Sending replaces them with the files below.", filesThereLine())
    }

    @Test fun statusReplyLostOnOpen() {
        fault["mod_assign_get_submission_status"] = "drop"
        val shown = texts(open().window.decorView)
        assertTrue("status not called unknown: $shown", shown.any { "status is unknown" in it })
        assertTrue("no Try again button: $shown", "Try again" in shown)
    }

    /** The owner's screenshot: a reset connection on a read must not block the screen for good. */
    @Test fun persistentResetOnOpenOffersTryAgain() {
        fault["mod_assign_get_assignments"] = "reset"
        val act = open()
        val shown = texts(act.window.decorView)
        assertTrue("no Try again button: $shown", "Try again" in shown)
        assertTrue("$hits", count("mod_assign_get_assignments") >= 3)   // the JDK itself re-sends a reset POST
        fault.clear()
        button(act.window.decorView, "Try again")!!.performClick()
        waitFor("second load") { loaded(act.window.decorView) && button(act.window.decorView, "Submit to Spectrum")!!.isEnabled }
    }

    @Test fun oneResetOnOpenRecoversByItself() {
        fault["mod_assign_get_assignments"] = "reset once"
        val act = open()
        assertTrue(button(act.window.decorView, "Submit to Spectrum")!!.isEnabled)
        assertFalse("Try again" in texts(act.window.decorView))
    }

    @Test fun siteInfoLostOnOpen() {
        fault["core_webservice_get_site_info"] = "drop"
        val shown = texts(open().window.decorView)
        assertTrue("raw exception text on screen: $shown", shown.any { it.startsWith("Couldn't check") && "end of" !in it && "Exception" !in it })
    }

    /** A kept-alive connection that dies after the server has read the request: a write must not be sent again. */
    @Test fun writeIsNotResentOnADeadConnection() {
        val seen = java.util.Collections.synchronizedList(ArrayList<String>())
        val socket = java.net.ServerSocket(0, 50, java.net.InetAddress.getByName("127.0.0.1"))
        kotlin.concurrent.thread(isDaemon = true) {
            while (true) {
                val c = try { socket.accept() } catch (_: java.net.SocketException) { break }
                kotlin.concurrent.thread(isDaemon = true) {
                    try {
                        val input = java.io.BufferedInputStream(c.getInputStream())
                        fun line(): String? { val b = StringBuilder(); while (true) { val x = input.read(); if (x < 0) return null; if (x == 10) return b.toString().trim(); b.append(x.toChar()) } }
                        while (true) {
                            line() ?: break
                            var length = 0
                            while (true) { val h = line() ?: break; if (h.isEmpty()) break; if (h.startsWith("Content-Length:", true)) length = h.substringAfter(':').trim().toInt() }
                            val body = ByteArray(length); var read = 0
                            while (read < length) { val n = input.read(body, read, length - read); if (n < 0) break; read += n }
                            val fn = String(body).substringAfter("wsfunction=").substringBefore('&')
                            seen += fn
                            if (fn == "mod_assign_submit_for_grading") break
                            c.getOutputStream().write("HTTP/1.1 200 OK\r\nContent-Length: 2\r\nConnection: keep-alive\r\n\r\n{}".toByteArray())
                        }
                        c.close()
                    } catch (_: java.io.IOException) {}
                }
            }
        }
        val api = Moodle("http://127.0.0.1:${socket.localPort}", "T")
        api.call("core_webservice_get_site_info")
        val failed = runCatching { api.call("mod_assign_submit_for_grading", write = true) }
        socket.close()
        assertTrue("$failed", failed.isFailure)
        assertEquals(1, seen.count { it == "mod_assign_submit_for_grading" })
    }

    @Test fun failuresAreSaidInPlainWords() {
        for (raw in listOf("SocketException: Connection reset", "SSLException: Connection reset by peer", "SocketException: Unexpected end of file from server",
            "IOException: unexpected end of stream on com.android.okhttp.Address@1", "SocketException: Broken pipe", "SocketException: Software caused connection abort")) {
            assertEquals(raw, "The connection to Spectrum was cut off.", Checker.friendly(raw))
        }
    }
}

class Reset : java.io.IOException("reset on purpose")

/** TinyHttp over TLS (the app forces https), able to reset the connection. Self-signed key in test resources. */
class TlsStandIn {
    private companion object {
        val keyFile: File by lazy {
            val f = File.createTempFile("standin", ".p12").apply { delete(); deleteOnExit() }
            val keytool = File(System.getProperty("java.home"), "bin/keytool").path
            val done = ProcessBuilder(keytool, "-genkeypair", "-keystore", f.path, "-storetype", "PKCS12", "-storepass", "changeit",
                "-keyalg", "RSA", "-keysize", "2048", "-dname", "CN=127.0.0.1", "-validity", "2", "-alias", "t").inheritIO().start().waitFor()
            check(done == 0) { "keytool failed" }
            f
        }
    }

    private val socket = java.net.ServerSocket(0, 50, java.net.InetAddress.getByName("127.0.0.1"))
    private val routes = HashMap<String, (ByteArray, String) -> ByteArray>()
    private val tls: javax.net.ssl.SSLContext
    val port get() = socket.localPort
    init {
        val ks = java.security.KeyStore.getInstance("PKCS12")
        keyFile.inputStream().use { ks.load(it, "changeit".toCharArray()) }
        val km = javax.net.ssl.KeyManagerFactory.getInstance(javax.net.ssl.KeyManagerFactory.getDefaultAlgorithm()).apply { init(ks, "changeit".toCharArray()) }
        val tm = javax.net.ssl.TrustManagerFactory.getInstance(javax.net.ssl.TrustManagerFactory.getDefaultAlgorithm()).apply { init(ks) }
        tls = javax.net.ssl.SSLContext.getInstance("TLS").apply { init(km.keyManagers, tm.trustManagers, null) }
        javax.net.ssl.HttpsURLConnection.setDefaultSSLSocketFactory(tls.socketFactory)
        javax.net.ssl.HttpsURLConnection.setDefaultHostnameVerifier { _, _ -> true }
    }
    fun route(path: String, h: (ByteArray, String) -> ByteArray) { routes[path] = h }
    fun start() {
        kotlin.concurrent.thread(isDaemon = true) {
            while (true) {
                val raw = try { socket.accept() } catch (e: java.net.SocketException) { break }
                kotlin.concurrent.thread(isDaemon = true) {
                    try {
                        val c = tls.socketFactory.createSocket(raw, "127.0.0.1", raw.port, true) as javax.net.ssl.SSLSocket
                        c.useClientMode = false
                        val input = java.io.BufferedInputStream(c.inputStream)
                        fun line(): String { val b = StringBuilder(); while (true) { val x = input.read(); if (x < 0 || x == 10) return b.toString().trim(); b.append(x.toChar()) } }
                        val request = line()
                        var length = 0
                        while (true) { val h = line(); if (h.isEmpty()) break; if (h.startsWith("Content-Length:", true)) length = h.substringAfter(':').trim().toInt() }
                        val body = ByteArray(length); var read = 0
                        while (read < length) { val n = input.read(body, read, length - read); if (n < 0) break; read += n }
                        val target = request.split(' ').getOrElse(1) { "/" }
                        val out = try { routes.getValue(target.substringBefore('?'))(body, target) }
                        catch (e: Reset) { raw.setSoLinger(true, 0); raw.close(); return@thread }
                        c.outputStream.write(("HTTP/1.1 200 OK\r\nContent-Length: ${out.size}\r\nConnection: close\r\n\r\n").toByteArray())
                        c.outputStream.write(out); c.outputStream.flush(); c.close()
                    } catch (_: java.io.IOException) { try { raw.close() } catch (_: java.io.IOException) {} }
                }
            }
        }
    }
    fun stop() = socket.close()
}
