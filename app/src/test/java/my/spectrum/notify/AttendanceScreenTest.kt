package my.spectrum.notify

import android.content.Intent
import android.os.Bundle
import android.os.Looper
import android.util.SparseArray
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.RadioButton
import android.widget.TextView
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.robolectric.Robolectric
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController
import org.robolectric.shadows.ShadowAlertDialog
import org.robolectric.shadows.ShadowLog
import org.robolectric.shadows.ShadowToast
import java.net.URLDecoder
import java.net.URLEncoder
import java.util.Collections

/**
 * The attendance screen against a stand-in Spectrum that answers with mod_attendance's own mobile templates
 * (MOODLE_405_STABLE). Nothing here touches a real site.
 */
class AttendanceScreenTest : AppFixture() {
    private lateinit var server: TlsStandIn
    private val calls = Collections.synchronizedList(ArrayList<Map<String, String>>())

    // before [view]: its first value is built from these
    private val figures = listOf(
        "sessionscompleted" to "8",
        "pointssessionscompleted" to "16 / 16",
        "percentagesessionscompleted" to "100.0%",
        "sessionstotal" to "14",
        "pointsallsessions" to "100.0%",
        "percentageallsessions" to "57.1%",
        "maxpossiblepoints" to "28 / 28",
        "maxpossiblepercentage" to "100.0%",
    )

    private var allowed = true
    private var view = view(Entry(sess = 501))
    private var form = form(password = true)
    private val classCode = "Zq9&pass+77"
    /** What Spectrum shows once it has taken a submit, whatever was chosen. */
    private var recorded = "Present"
    private var submitLost = false
    /** How long Spectrum takes over a submit. */
    private var submitMs = 0L
    private var logOutMidCall = false

    private class Entry(val status: String = "", val sess: Long = 0L, val time: String = "Thu 24 Dec 2026 10AM - 2PM")

    private fun grid(rows: List<Pair<String, String>>) = buildString {
        append("<ion-item>\n<ion-label>\n<ion-grid>\n")
        for ((key, value) in rows) append("""
        <ion-row>
            <ion-col size="9" class="text-left ion-text-wrap">
                {{ 'plugin.mod_attendance.$key' | translate }}
            </ion-col>
            <ion-col size="2" class="text-left">
                $value
            </ion-col>
        </ion-row>""")
        append("\n</ion-grid>\n</ion-label>\n</ion-item>")
    }

    private fun view(vararg entries: Entry, message: String = "") = buildString {
        append("""<div class="attendance_mobile_view_page">""")
        if (message.isNotEmpty()) append("""
            <span class="messages">
                <ion-item class="ion-text-wrap">
                    <ion-label>{{ 'plugin.mod_attendance.$message' | translate }}</ion-label>
                </ion-item>
            </span>""")
        for (e in entries) {
            append("\n<ion-item>\n<ion-label>\n<h2>${e.time}</h2>\n<h3></h3>\n<h3>${e.status}</h3>\n")
            if (e.sess != 0L) append("""<ion-button core-site-plugins-new-content component="mod_attendance" method="mobile_user_form" [args]="{cmid: 77, courseid: 152, sessid: ${e.sess}, timestamp: 1}">{{ 'plugin.mod_attendance.submitattendance' | translate }}</ion-button>""")
            append("\n</ion-label>\n</ion-item>")
        }
        append(grid(figures))
        append("</div>")
    }

    private fun form(password: Boolean, statuses: List<String> = listOf("Present", "Late", "Excused", "Absent")) = buildString {
        append("""<div class="attendance_mobile_user_form">""")
        if (password) append("""<ion-item><ion-label>{{ 'plugin.mod_attendance.enterpassword' | translate }}:</ion-label><ion-input type="text" name="studentpass" [(ngModel)]="studentpass"></ion-input></ion-item>""")
        append("""<ion-radio-group [(ngModel)]="status" name="status">""")
        statuses.forEachIndexed { i, s -> append("""
            <ion-item class="ion-text-wrap">
                <ion-radio value="${31 + i}">$s</ion-radio>
            </ion-item>""") }
        append("""</ion-radio-group><ion-button class="ion-margin" expand="block" core-site-plugins-new-content component="mod_attendance" method="mobile_view_activity">{{ 'plugin.mod_attendance.submitattendance' | translate }}</ion-button></div>""")
    }

    private fun page(html: String) = JSONObject().put("templates", JSONArray().put(JSONObject().put("id", "main").put("html", html))).toString()

    private fun args(call: Map<String, String>): Map<String, String> =
        (0..9).mapNotNull { i -> call["args[$i][name]"]?.let { it to call.getValue("args[$i][value]") } }.toMap()

    @Before fun standIn() {
        ShadowLog.clear()
        server = TlsStandIn()
        server.route("/webservice/rest/server.php") { raw, _ ->
            val call = raw.toString(Charsets.UTF_8).split('&').associate {
                URLDecoder.decode(it.substringBefore('='), "UTF-8") to URLDecoder.decode(it.substringAfter('='), "UTF-8")
            }
            calls += call
            when (call["wsfunction"]) {
                "core_webservice_get_site_info" -> {
                    val names = listOfNotNull("tool_mobile_get_plugins_supporting_mobile", "tool_mobile_get_content".takeIf { allowed })
                    """{"release":"4.5","functions":[${names.joinToString(",") { """{"name":"$it","version":"1"}""" }}]}"""
                }
                "tool_mobile_get_plugins_supporting_mobile" -> """{"plugins":[{"component":"mod_attendance","version":"2026010100"}]}"""
                "tool_mobile_get_content" -> {
                    val a = args(call)
                    if (logOutMidCall) Work.forget(ctx)
                    if ("sessid" in a && call["method"] == "mobile_view_activity") Thread.sleep(submitMs)
                    when {
                        call["method"] == "mobile_user_form" -> page(form)
                        "sessid" !in a -> page(view)
                        submitLost -> throw java.io.IOException("reply lost on purpose")
                        a["studentpass"] != null && a["studentpass"] != classCode ->
                            page(view(Entry(sess = 501), message = "incorrectpasswordshort"))
                        else -> page(view(Entry(recorded)))
                    }
                }
                else -> "{}"
            }.toByteArray()
        }
        server.start()
        // Robolectric has no Android Keystore: put a plain store where Prefs keeps the encrypted one
        val store = Class.forName("my.spectrum.notify.Prefs\$SecureStore")
        fun set(name: String, v: Any) = store.getDeclaredField(name).apply { isAccessible = true }.set(null, v)
        set("owner", ctx.applicationContext)
        set("store", ctx.getSharedPreferences("fake_secure", 0).also { it.edit().putString("token", "T").commit() })
        Prefs(ctx).site = "https://127.0.0.1:${server.port}"
        Attendance.setCheckExplained(ctx)   // the first-time explanation has its own test
    }

    @After fun stop() {
        server.stop()
        AttendanceScreen.resetForTest()
        ShadowAlertDialog.reset()
    }

    private val start = System.currentTimeMillis() / 1000 - 600
    private val pageUrl get() = "https://127.0.0.1:${server.port}/mod/attendance/view.php?id=77"
    private fun ask() = AttendanceMark.Ask("WIA2001", 77, 152, start, start + 3600, pageUrl)

    private fun content() = calls.filter { it["wsfunction"] == "tool_mobile_get_content" }
    private fun submits() = content().filter { "sessid" in args(it) && it["method"] == "mobile_view_activity" }

    private fun opened(): ActivityController<AttendanceScreen> =
        Robolectric.buildActivity(AttendanceScreen::class.java, AttendanceScreen.intent(ctx, ask())!!).setup().also { answered(it.get()) }

    private fun all(v: View): List<View> = listOf(v) + ((v as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { all(g.getChildAt(it)) } }.orEmpty())
    private inline fun <reified T : View> every(a: AttendanceScreen) = all(a.window.decorView).filterIsInstance<T>()
    private fun texts(a: AttendanceScreen) = every<TextView>(a).filter { it.visibility == View.VISIBLE }.map { it.text.toString() }
    private fun words(a: AttendanceScreen) = texts(a).joinToString("\n")
    private fun buttons(a: AttendanceScreen, label: String) = every<TextView>(a).filter { it.text.toString() == label }
    private fun button(a: AttendanceScreen, label: String) = buttons(a, label).single()

    private fun idle() = shadowOf(Looper.getMainLooper()).idle()

    private fun answered(a: AttendanceScreen) {
        val until = System.currentTimeMillis() + 20_000
        idle()
        while ("Asking Spectrum…" in words(a) || "Sending to Spectrum…" in words(a)) {
            check(System.currentTimeMillis() < until) { "timed out; calls=${calls.map { it["wsfunction"] }}" }
            Thread.sleep(30); idle()
        }
    }

    private fun tap(a: AttendanceScreen, label: String) {
        button(a, label).performClick()
        answered(a)
    }

    /** To the choices of the one session listed, with [status] ticked and [code] typed. */
    private fun filled(status: String, code: String): AttendanceScreen {
        val a = opened().get()
        tap(a, "Submit attendance")
        button(a, status).performClick()
        every<EditText>(a).single().setText(code)
        idle()
        return a
    }

    // ------------------------------------------------------------ when Spectrum is asked

    @Test fun openingAsksOnceAndRotationAndComingBackDoNot() {
        val c = opened()
        assertEquals(1, content().size)
        assertEquals("mobile_view_activity", content().single()["method"])
        assertFalse("sessid" in args(content().single()))

        c.recreate(); idle()
        assertTrue(words(c.get()), "Thu 24 Dec 2026 10AM - 2PM" in words(c.get()))
        c.pause().stop().restart().start().resume(); idle()
        Thread.sleep(200); idle()
        assertEquals(1, content().size)
    }

    @Test fun putBackByAndroidItWaitsForATap() {
        val saved = Bundle()
        opened().saveInstanceState(saved)
        AttendanceScreen.resetForTest()   // the app's process was ended

        val a = Robolectric.buildActivity(AttendanceScreen::class.java, AttendanceScreen.intent(ctx, ask())!!).setup(saved).get()
        idle(); Thread.sleep(200); idle()
        assertEquals(1, content().size)
        tap(a, "Load attendance")
        assertEquals(2, content().size)
    }

    @Test fun theFirstOpeningExplainsAndAsksOnlyAfterAYes() {
        ctx.getSharedPreferences("settings", 0).edit().remove("attCheckExplained").commit()
        fun open() = Robolectric.buildActivity(AttendanceScreen::class.java, AttendanceScreen.intent(ctx, ask())!!).setup().get()
            .also { idle() }
        val no = open()
        val d = ShadowAlertDialog.getLatestAlertDialog()
        assertTrue("can sign you present" in shadowOf(d).message.toString())
        d.getButton(android.content.DialogInterface.BUTTON_NEGATIVE).performClick(); idle()
        assertTrue(no.isFinishing)
        assertTrue(calls.isEmpty())

        AttendanceScreen.resetForTest()
        val yes = open()
        assertTrue(calls.isEmpty())
        ShadowAlertDialog.getLatestAlertDialog().getButton(android.content.DialogInterface.BUTTON_POSITIVE).performClick()
        answered(yes)
        assertEquals(1, content().size)

        AttendanceScreen.resetForTest()
        ShadowAlertDialog.reset()
        opened()
        assertNull("never again", ShadowAlertDialog.getLatestAlertDialog())
        assertEquals(2, content().size)
    }

    // ------------------------------------------------------------ submitting

    @Test fun theChoicesAreSpectrumsAndNothingChosenSendsNothing() {
        val a = opened().get()
        tap(a, "Submit attendance")
        assertEquals(listOf("mobile_view_activity", "mobile_user_form"), content().map { it["method"] })
        assertEquals("501", args(content().last())["sessid"])
        val rows = every<RadioButton>(a)
        assertEquals(listOf("Present", "Late", "Excused", "Absent"), rows.map { it.text.toString() })
        assertTrue(rows.none { it.isChecked })

        assertFalse(button(a, "Submit attendance").isEnabled)
        every<EditText>(a).single().setText(classCode)
        assertFalse("a code alone is not a choice", button(a, "Submit attendance").isEnabled)
        button(a, "Submit attendance").performClick(); idle()
        assertTrue(submits().isEmpty())

        button(a, "Late").performClick()
        every<EditText>(a).single().setText(classCode)
        assertTrue(button(a, "Submit attendance").isEnabled)
    }

    @Test fun theChoiceAndCodeAreSentOnceAndSpectrumsWordIsShown() {
        recorded = "Present"
        val a = filled("Late", "$classCode ")
        val send = button(a, "Submit attendance")
        send.performClick()
        send.performClick()
        answered(a)
        val sent = args(submits().single())
        assertEquals("32", sent["status"])
        assertEquals(classCode, sent["studentpass"])
        assertEquals("501", sent["sessid"])
        assertTrue(words(a), "Spectrum shows you as Present" in texts(a))
        assertTrue(buttons(a, "Submit attendance").isEmpty())
        assertTrue(Attendance.marked(ctx, "WIA2001", start))
        assertEquals("Present", Attendance.lastCheck(ctx, "WIA2001", start)!!.status)
    }

    @Test fun aWrongCodeStaysOnTheFormWithTheChoiceKept() {
        val a = filled("Late", "wrong-guess-4")
        tap(a, "Submit attendance")
        assertEquals(1, submits().size)
        assertTrue(words(a), "Wrong class code, so nothing was recorded." in texts(a))
        assertTrue((button(a, "Late") as RadioButton).isChecked)
        assertEquals("", every<EditText>(a).single().text.toString())
        assertFalse(button(a, "Submit attendance").isEnabled)
        assertFalse(Attendance.marked(ctx, "WIA2001", start))
    }

    @Test fun aLostAnswerOffersCheckAgainAndNeverSendsAgain() {
        submitLost = true
        val a = filled("Present", classCode)
        tap(a, "Submit attendance")
        assertEquals(1, submits().size)
        assertTrue(words(a), Attendance.MAYBE.why in texts(a))
        assertTrue(buttons(a, "Submit attendance").isEmpty())
        assertNotNull(button(a, "Open Spectrum page"))
        assertNull(Attendance.lastCheck(ctx, "WIA2001", start))

        tap(a, "Check again")
        assertEquals(1, submits().size)
        assertEquals(1, buttons(a, "Submit attendance").size)
    }

    private fun dump(v: Any?): String = when (v) {
        is Bundle -> v.keySet().joinToString { dump(v.get(it)) }
        is SparseArray<*> -> (0 until v.size()).joinToString { dump(v.valueAt(it)) }
        else -> v.toString()
    }

    @Test fun theClassCodeIsInNoSavedStateAndNoPreference() {
        val c = opened()
        val a = c.get()
        tap(a, "Submit attendance")
        button(a, "Present").performClick()
        val field = every<EditText>(a).single()
        field.setText(classCode)
        assertFalse(field.isSaveEnabled)
        assertEquals(View.IMPORTANT_FOR_AUTOFILL_NO, field.importantForAutofill)
        val saved = Bundle()
        c.saveInstanceState(saved)
        assertFalse(classCode in dump(saved))

        tap(a, "Submit attendance")
        val kept = listOf("settings", "health", "timetable", "attendance", "login_state", "fake_secure")
            .joinToString { ctx.getSharedPreferences(it, 0).all.toString() } +
            NotifyLog.entries(ctx).joinToString { it.toString() } + ShadowLog.getLogs().joinToString { "${it.msg} ${it.throwable}" }
        for (s in listOf(classCode, URLEncoder.encode(classCode, "UTF-8"))) assertFalse("the code was kept", s in kept)
    }

    // ------------------------------------------------------------ what is listed

    @Test fun severalSessionsAreAllListedAndYouPickOne() {
        view = view(Entry(sess = 501, time = "Mon 9AM"), Entry("Late", time = "Mon 10AM"), Entry(sess = 503, time = "Mon 11AM"))
        val a = opened().get()
        assertTrue(words(a), listOf("Mon 9AM", "Mon 10AM", "Late", "Mon 11AM").all { it in texts(a) })
        assertEquals(2, buttons(a, "Submit attendance").size)
        assertNull(Attendance.lastCheck(ctx, "WIA2001", start))
        buttons(a, "Submit attendance").last().performClick()
        answered(a)
        assertEquals("503", args(content().last())["sessid"])
    }

    @Test fun aStatusAlreadyThereIsShownAndKeptWithOneCall() {
        view = view(Entry("Present"))
        val a = opened().get()
        assertTrue("Present" in texts(a))
        assertTrue(buttons(a, "Submit attendance").isEmpty())
        assertEquals(1, content().size)
        assertTrue(Attendance.marked(ctx, "WIA2001", start))
    }

    @Test fun theFiguresAreSpectrumsAndLeftOutWhenUnknown() {
        assertEquals(
            listOf("Taken sessions" to "8", "Points over taken sessions" to "16 / 16",
                "Percentage over taken sessions" to "100.0%", "Total number of sessions" to "14",
                "Points over all sessions" to "100.0%", "Percentage over all sessions" to "57.1%",
                "Maximum possible points" to "28 / 28", "Maximum possible percentage" to "100.0%"),
            Attendance.parseFigures(view(Entry(sess = 501))),
        )
        assertEquals(listOf("Taken sessions" to "8"), Attendance.parseFigures(grid(listOf("brandnew" to "3", "sessionscompleted" to "8"))))
        assertTrue(Attendance.parseFigures("<div>no grid</div>").isEmpty())

        val a = opened().get()
        assertTrue(words(a), "Percentage over all sessions" in texts(a) && "57.1%" in texts(a))
    }

    // ------------------------------------------------------------ what cannot be done here

    @Test fun notSupportedOrAnUnknownPageOffersOnlyTheBrowser() {
        for ((case, said) in listOf("unsupported" to "does not let this app", "unknown" to "did not understand")) {
            calls.clear()
            AttendanceScreen.resetForTest()
            allowed = case != "unsupported"
            view = "<div>something new</div>"
            val a = opened().get()
            assertTrue(words(a), said in words(a))
            assertTrue(buttons(a, "Try again").isEmpty())
            assertEquals(case, if (case == "unsupported") 0 else 1, content().size)
            button(a, "Open Spectrum page").performClick(); idle()
            val next = shadowOf(a).nextStartedActivity
            assertEquals(AttendancePageActivity::class.java.name, next.component!!.className)
            assertEquals(pageUrl, next.getStringExtra(AttendancePage.EXTRA_URL))
        }
    }

    @Test fun whatWentWrongWithASendIsSaidAfterYouLeft() {
        val c = opened()
        val a = c.get()
        tap(a, "Submit attendance")
        button(a, "Late").performClick()
        every<EditText>(a).single().setText("wrong-guess-4")
        idle()
        submitMs = 1500   // long enough to be gone before the answer
        button(a, "Submit attendance").performClick()
        a.finish()
        c.pause().stop().destroy()
        val until = System.currentTimeMillis() + 20_000
        while (ShadowToast.shownToastCount() == 0 && System.currentTimeMillis() < until) { Thread.sleep(30); idle() }
        assertEquals("Wrong class code, so nothing was recorded.", ShadowToast.getTextOfLatestToast())
    }

    @Test fun twoPagesAtTheSameStartKeepTheirOwnAnswers() {
        fun open(a: AttendanceMark.Ask) =
            Robolectric.buildActivity(AttendanceScreen::class.java, AttendanceScreen.intent(ctx, a)!!).setup().get()
        val first = open(ask())
        val second = open(ask().copy(cmid = 78, page = pageUrl.replace("id=77", "id=78")))
        answered(first)
        answered(second)
        assertEquals(2, content().size)
    }

    @Test fun anAnswerThatArrivesAfterLogOutIsThrownAway() {
        view = view(Entry("Present"))
        logOutMidCall = true
        val a = opened().get()
        assertEquals(1, content().size)
        assertFalse("Present" in texts(a))
        assertNotNull(button(a, "Load attendance"))
        assertNull(Attendance.lastCheck(ctx, "WIA2001", start))
        assertFalse(Attendance.marked(ctx, "WIA2001", start))
    }

    // ------------------------------------------------------------ what opens here

    private fun klass(attUrl: String, courseId: Long = 152, manual: Boolean = false) = Checker.ClassItem(
        "Lecture", "WIA2001", "WIA2001 COURSE", start, start + 3600, "", "", manual, courseId, code = "WIA2001", attUrl = attUrl,
    )

    @Test fun onlyASpectrumAttendancePageWithACourseOpensHere() {
        val here = AttendanceScreen.intent(ctx, klass(pageUrl))!!
        assertEquals(AttendanceScreen::class.java.name, here.component!!.className)
        assertEquals(ask(), AttendanceMark.from(here))
        assertTrue("from a notification, with no screen of ours open", here.flags and Intent.FLAG_ACTIVITY_NEW_TASK != 0)
        assertNull(AttendanceScreen.intent(ctx, klass("https://elsewhere.example/mod/attendance/view.php?id=77")))
        assertNull(AttendanceScreen.intent(ctx, klass("https://forms.gle/abc")))
        assertNull(AttendanceScreen.intent(ctx, klass("")))
        assertNull(AttendanceScreen.intent(ctx, klass(pageUrl, courseId = 0)))
        assertNull(AttendanceScreen.intent(ctx, klass(pageUrl, manual = true)))

        umClass("WIA2001", SlotKind.LAB, 600, 660)
        val slot = Timetable.all(ctx).single()
        val timetabled = AttendanceMark.from(AttendanceScreen.intent(ctx, slot, day, 152, pageUrl)!!)!!
        assertEquals(at(10, 0).toEpochSecond(), timetabled.start)
        assertEquals(at(11, 0).toEpochSecond(), timetabled.end)
    }

    @Test fun theClassSheetsRowOpensTheScreenOrTheBrowser() {
        Ui.setup(ctx)
        val home = Robolectric.buildActivity(MainActivity::class.java).get()
        fun press(url: String): Intent {
            home.courseSheet(klass(url))
            val d = ShadowAlertDialog.getLatestAlertDialog()
            all(d.window!!.decorView).filter { it.tag == "sheetRow" }
                .single { row -> all(row).filterIsInstance<TextView>().any { it.text.toString() == "Attendance" } }.performClick()
            idle()
            return shadowOf(home).nextStartedActivity
        }
        assertEquals(AttendanceScreen::class.java.name, press(pageUrl).component!!.className)
        assertEquals("https://forms.gle/abc", press("https://forms.gle/abc").dataString)
        assertTrue("opening a sheet asks Spectrum nothing", calls.isEmpty())
    }
}
