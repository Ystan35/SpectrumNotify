package my.spectrum.notify

import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File
import java.net.URLDecoder

/**
 * Handing in assignment files: names, limits, which route an assignment takes, and a whole send against a stand-in
 * Spectrum on this computer (upload to the draft area, save, submit, author read back). Nothing reaches the real
 * Spectrum.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
class AssignmentSubmitTest {
    private val ctx get() = RuntimeEnvironment.getApplication()

    // ------------------------------------------------------------ a stand-in Spectrum

    private lateinit var server: TinyHttp
    private lateinit var site: String
    /** wsfunction to its form fields, in the order they came. */
    private val calls = ArrayList<Pair<String, Map<String, String>>>()
    private val uploads = ArrayList<String>()
    private val uploadUrls = ArrayList<String>()
    private var replies = HashMap<String, String>()
    private var uploadReply: ((Int) -> String)? = null

    @Before fun start() {
        server = TinyHttp()
        server.route("/webservice/upload.php") { raw, target ->
            val body = raw.toString(Charsets.ISO_8859_1)
            uploads += body
            uploadUrls += target
            (uploadReply?.invoke(uploads.size) ?: """[{"component":"user","filearea":"draft","itemid":777,"filename":"x","license":"allrightsreserved","author":"TAN YONG SHENG ."}]""").toByteArray()
        }
        server.route("/webservice/rest/server.php") { raw, _ ->
            val form = raw.toString(Charsets.UTF_8).split('&').filter { it.contains('=') }.associate {
                URLDecoder.decode(it.substringBefore('='), "UTF-8") to URLDecoder.decode(it.substringAfter('='), "UTF-8")
            }
            val fn = form["wsfunction"].orEmpty()
            calls += fn to form
            (replies[fn] ?: "[]").toByteArray()
        }
        server.start()
        site = "http://127.0.0.1:${server.port}"
        replies["mod_assign_get_submission_status"] =
            """{"lastattempt":{"canedit":true,"submission":{"status":"submitted","plugins":[{"type":"file","fileareas":[{"area":"submission_files","files":[{"filename":"Lab3.pdf"},{"filename":"Lab4.pdf"}]}]}]}}}"""
    }

    @After fun stop() = server.stop()

    private fun cfg(drafts: Boolean = true, statement: Boolean = false, maxFiles: Int = 20, maxBytes: Long = 20L * 1024 * 1024, types: List<String> = emptyList()) =
        Assignments.Config(55, 1234, 9, "Lab 3, Lab 4, Lab 5 Submission", 0, true, maxFiles, maxBytes, types, drafts, statement)

    private fun file(name: String, text: String = "%PDF-1.4 hello") = File(ctx.cacheDir, name).apply { writeText(text) }

    // ------------------------------------------------------------ a whole send

    @Test fun sendsFilesSavesAndSubmits() {
        val a = file("a.pdf"); val b = file("b.pdf", "second file")
        val sent = Assignments.send(Moodle(site, "TOKEN"), cfg(), Assignments.Route.SUBMIT, listOf("Lab3.pdf" to a, "Lab4.pdf" to b))

        assertEquals(2, uploads.size)
        assertTrue("first upload starts a new draft area", uploads[0].contains("name=\"itemid\"\r\n\r\n0\r\n"))
        assertTrue("second upload reuses the draft area", uploads[1].contains("name=\"itemid\"\r\n\r\n777\r\n"))
        assertTrue(uploads[0].contains("filename=\"Lab3.pdf\"") && uploads[0].contains("%PDF-1.4 hello"))
        assertTrue(uploads[0].contains("name=\"filearea\"\r\n\r\ndraft\r\n"))
        assertTrue("token goes in the body", uploads[0].contains("name=\"token\"\r\n\r\nTOKEN\r\n"))
        assertFalse("token is not in the address", uploadUrls.any { it.contains("TOKEN") })

        assertEquals(listOf("mod_assign_save_submission", "mod_assign_submit_for_grading", "mod_assign_get_submission_status"), calls.map { it.first })
        assertEquals("777", calls[0].second["plugindata[files_filemanager]"])
        assertEquals("55", calls[0].second["assignmentid"])
        assertEquals("no statement asked, none accepted", "0", calls[1].second["acceptsubmissionstatement"])
        assertEquals("submitted", sent.status?.state)
        assertEquals(listOf("Lab3.pdf", "Lab4.pdf"), sent.status?.files)
        assertEquals("TAN YONG SHENG .", sent.authors["Lab3.pdf"])
    }

    @Test fun withoutSubmitButtonSavingIsHandingIn() {
        Assignments.send(Moodle(site, "T"), cfg(drafts = false), Assignments.Route.SUBMIT, listOf("a.pdf" to file("a.pdf")))
        assertEquals(listOf("mod_assign_save_submission", "mod_assign_get_submission_status"), calls.map { it.first })
    }

    @Test fun statementWithoutWordingStaysADraft() {
        val c = cfg(statement = true)
        assertEquals(Assignments.Route.DRAFT_THEN_SPECTRUM, Assignments.route(c, true))
        Assignments.send(Moodle(site, "T"), c, Assignments.Route.DRAFT_THEN_SPECTRUM, listOf("a.pdf" to file("a.pdf")))
        assertFalse("no submit for grading", calls.any { it.first == "mod_assign_submit_for_grading" })
    }

    @Test fun statementSubmitsOnlyAfterYouTickIt() {
        val c = cfg(statement = true).copy(statementText = "This submission is my own work.")
        assertEquals(Assignments.Route.SUBMIT, Assignments.route(c, true))
        try {
            Assignments.send(Moodle(site, "T"), c, Assignments.Route.SUBMIT, listOf("a.pdf" to file("a.pdf")))
            fail("sent without the tick")
        } catch (_: IllegalArgumentException) {}
        assertTrue("nothing uploaded before the tick", uploads.isEmpty() && calls.isEmpty())

        Assignments.send(Moodle(site, "T"), c, Assignments.Route.SUBMIT, listOf("a.pdf" to file("a.pdf")), accepted = true)
        val submit = calls.single { it.first == "mod_assign_submit_for_grading" }
        assertEquals("your tick is sent", "1", submit.second["acceptsubmissionstatement"])
    }

    @Test fun tickIsNotSentWhenNoStatementIsAsked() {
        Assignments.send(Moodle(site, "T"), cfg(), Assignments.Route.SUBMIT, listOf("a.pdf" to file("a.pdf")), accepted = true)
        assertEquals("0", calls.single { it.first == "mod_assign_submit_for_grading" }.second["acceptsubmissionstatement"])
    }

    @Test fun refusedSaveIsAnError() {
        replies["mod_assign_save_submission"] = """[{"item":"assign","warningcode":"couldnotsavesubmission","message":"Could not save submission."}]"""
        try {
            Assignments.send(Moodle(site, "T"), cfg(), Assignments.Route.SUBMIT, listOf("a.pdf" to file("a.pdf")))
            fail("a warning must stop the send")
        } catch (e: MoodleException) {
            assertTrue(e.message!!.contains("Could not save submission."))
        }
        assertFalse(calls.any { it.first == "mod_assign_submit_for_grading" })
    }

    @Test fun refusedUploadIsAnError() {
        uploadReply = { """{"error":"File upload is not allowed for this service","errorcode":"nofile"}""" }
        try {
            Assignments.send(Moodle(site, "T"), cfg(), Assignments.Route.SUBMIT, listOf("a.pdf" to file("a.pdf")))
            fail("a refused upload must stop the send")
        } catch (e: MoodleException) {
            assertTrue(e.message!!.contains("not allowed"))
        }
        assertTrue("nothing saved after a refused upload", calls.isEmpty())
    }

    @Test fun moodleExceptionOnSubmitIsAnError() {
        replies["mod_assign_submit_for_grading"] = """{"exception":"moodle_exception","errorcode":"submissionnotopen","message":"This assignment is not accepting submissions"}"""
        try {
            Assignments.send(Moodle(site, "T"), cfg(), Assignments.Route.SUBMIT, listOf("a.pdf" to file("a.pdf")))
            fail()
        } catch (e: MoodleException) {
            assertTrue(e.message!!.contains("not accepting"))
        }
    }

    // ------------------------------------------------------------ routes

    @Test fun routes() {
        assertEquals(Assignments.Route.SUBMIT, Assignments.route(cfg(), true))
        assertEquals(Assignments.Route.SPECTRUM_ONLY, Assignments.route(cfg(), false))
        assertEquals(Assignments.Route.SPECTRUM_ONLY, Assignments.route(cfg(drafts = false, statement = true), true))
        assertEquals("no Submit button: saving hands in, so the statement stays on Spectrum",
            Assignments.Route.SPECTRUM_ONLY, Assignments.route(cfg(drafts = false, statement = true).copy(statementText = "Mine."), true))
        assertEquals(Assignments.Route.SUBMIT, Assignments.route(cfg(statement = true).copy(statementText = "Mine."), true))
        assertEquals(Assignments.Route.SPECTRUM_ONLY, Assignments.route(cfg().copy(fileSubmissions = false), true))
    }

    // ------------------------------------------------------------ Spectrum's replies

    @Test fun readsAssignmentSettings() {
        val resp = JSONObject("""{"courses":[{"id":9,"assignments":[
            {"id":54,"cmid":1200,"name":"Other"},
            {"id":55,"cmid":1234,"course":9,"name":"Lab 3, Lab 4, Lab 5 Submission","duedate":1797836400,"submissiondrafts":1,"requiresubmissionstatement":0,
             "configs":[{"plugin":"file","subtype":"assignsubmission","name":"enabled","value":"1"},
                        {"plugin":"file","subtype":"assignsubmission","name":"maxfilesubmissions","value":"20"},
                        {"plugin":"file","subtype":"assignsubmission","name":"maxsubmissionsizebytes","value":"20971520"},
                        {"plugin":"file","subtype":"assignsubmission","name":"filetypeslist","value":".pdf,.docx"},
                        {"plugin":"comments","subtype":"assignsubmission","name":"enabled","value":"1"}]}]}]}""")
        val byInstance = Assignments.findAssignment(resp, 55, 0)!!
        assertEquals(1234, byInstance.cmid)
        assertTrue(byInstance.fileSubmissions && byInstance.drafts && !byInstance.statement)
        assertEquals(20, byInstance.maxFiles)
        assertEquals(20971520L, byInstance.maxBytes)
        assertEquals(listOf(".pdf", ".docx"), byInstance.types)
        assertEquals(55, Assignments.findAssignment(resp, 0, Assignments.cmidOf("https://spectrum.um.edu.my/mod/assign/view.php?id=1234"))!!.id)
        assertNull(Assignments.findAssignment(resp, 99, 99))
    }

    @Test fun readsStatementWording() {
        val resp = JSONObject("""{"courses":[{"id":9,"assignments":[{"id":56,"cmid":1300,"name":"Essay","submissiondrafts":1,
            "requiresubmissionstatement":1,"submissionstatement":"<p>This submission is my own work, except where I have acknowledged the use of the works of other people.</p><p>I&#39;ve read the rules.</p>"}]}]}""")
        val c = Assignments.findAssignment(resp, 56, 0)!!
        assertTrue(c.statement)
        assertEquals("This submission is my own work, except where I have acknowledged the use of the works of other people.\nI've read the rules.", c.statementText)
        assertEquals("", Assignments.plainText(""))
    }

    @Test fun readsStatus() {
        val s = Assignments.parseStatus(JSONObject("""{"lastattempt":{"canedit":false,"submission":{"status":"draft","plugins":[
            {"type":"onlinetext"},{"type":"file","fileareas":[{"files":[{"filename":"Lab3.pdf"}]}]}]}}}"""))
        assertEquals("draft", s.state)
        assertFalse(s.canEdit)
        assertEquals(listOf("Lab3.pdf"), s.files)
        assertEquals("Not handed in yet", Assignments.parseStatus(JSONObject("{}")).label)
    }

    // ------------------------------------------------------------ names and limits

    @Test fun cleanNames() {
        assertEquals("Lab 3 report.pdf", Assignments.cleanName("  Lab 3 report  ", "pdf"))
        assertEquals("Lab 3 report.pdf", Assignments.cleanName("Lab 3 report.PDF", "pdf"))
        assertEquals("a b c.docx", Assignments.cleanName("a/b:c", "docx"))
        assertEquals("secret.pdf", Assignments.cleanName("..secret", "pdf"))
        assertEquals("file.pdf", Assignments.cleanName("???", "pdf"))
        assertEquals("Laporan Makmal.pdf", Assignments.cleanName("Laporan Makmal", ".pdf"))
        assertEquals(124, Assignments.cleanName("x".repeat(300), "pdf").length)
    }

    @Test fun uniqueNames() {
        assertEquals("Lab3.pdf", Assignments.uniqueName("Lab3.pdf", listOf("Lab4.pdf")))
        assertEquals("Lab3 (2).pdf", Assignments.uniqueName("Lab3.pdf", listOf("lab3.PDF")))
        assertEquals("Lab3 (3).pdf", Assignments.uniqueName("Lab3.pdf", listOf("Lab3.pdf", "Lab3 (2).pdf")))
    }

    @Test fun courseFolders() {
        assertEquals("WIX1003", Assignments.courseFolder("WIX1003"))
        assertEquals("WIX1003", Assignments.courseFolder("wix1003 Fundamentals of Programming (OCC1)"))
        assertEquals("Orientation week", Assignments.courseFolder("Orientation: week"))
        assertEquals("Other", Assignments.courseFolder(""))
    }

    @Test fun limits() {
        val mb = 1024L * 1024
        assertTrue(Assignments.problems(listOf("a.pdf" to 5 * mb), cfg(), 0).isEmpty())
        assertTrue(Assignments.problems(listOf("big.pdf" to 21 * mb), cfg(), 0).single().contains("the limit is 20 MB"))
        assertTrue("the site's smaller limit wins", Assignments.problems(listOf("a.pdf" to 15 * mb), cfg(), 10 * mb).single().contains("10 MB"))
        assertTrue(Assignments.problems(listOf("a.pdf" to 1L, "b.pdf" to 1L), cfg(maxFiles = 1), 0).single().contains("at most 1 file"))
        assertTrue(Assignments.problems(listOf("a.zip" to 10L), cfg(types = listOf(".pdf")), 0).single().contains(".pdf only"))
        assertTrue("groups are left to Spectrum", Assignments.problems(listOf("a.zip" to 10L), cfg(types = listOf("document")), 0).isEmpty())
        assertTrue(Assignments.problems(listOf("e.pdf" to 0L), cfg(), 0).single().contains("empty"))
        assertEquals("Add at least one file.", Assignments.problems(emptyList(), cfg(), 0).single())
    }

    // ------------------------------------------------------------ the screen

    @Test fun screenOpensWithoutLoginAndListsStagedFiles() {
        SubmitActivity.staging(ctx, "a55").listFiles()?.forEach { it.delete() }
        File(SubmitActivity.staging(ctx, "a55"), "Lab3.pdf").writeText("%PDF")
        val i = android.content.Intent(ctx, SubmitActivity::class.java)
            .putExtra(SubmitActivity.EXTRA_NAME, "Lab 3, Lab 4, Lab 5 Submission").putExtra(SubmitActivity.EXTRA_COURSE, "WIX1003")
            .putExtra(SubmitActivity.EXTRA_INSTANCE, 55L).putExtra(SubmitActivity.EXTRA_URL, "https://spectrum.um.edu.my/mod/assign/view.php?id=1234")
        val ac = org.robolectric.Robolectric.buildActivity(SubmitActivity::class.java, i)
        val act = ac.setup().get()
        fun texts(v: android.view.View): List<String> = when (v) {
            is android.widget.TextView -> listOf(v.text.toString())
            is android.view.ViewGroup -> (0 until v.childCount).flatMap { texts(v.getChildAt(it)) }
            else -> emptyList()
        }
        var shown = texts(act.window.decorView)
        val until = System.currentTimeMillis() + 10_000
        while (shown.none { it.startsWith("Couldn't check") } && System.currentTimeMillis() < until) {
            Thread.sleep(50); org.robolectric.shadows.ShadowLooper.idleMainLooper(); shown = texts(act.window.decorView)
        }
        assertTrue(shown.toString(), "Lab3.pdf" in shown)
        assertTrue(shown.toString(), shown.any { it.startsWith("Couldn't check") })
        assertTrue(shown.toString(), shown.any { it.contains("sn doc/WIX1003") })
        ac.pause().stop().destroy()
    }
}
