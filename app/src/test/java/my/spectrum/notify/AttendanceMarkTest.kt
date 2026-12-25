package my.spectrum.notify

import android.app.Notification
import android.app.NotificationManager
import android.app.RemoteInput
import android.content.DialogInterface
import android.content.Intent
import android.os.Bundle
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.Switch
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
import org.robolectric.shadows.ShadowAlertDialog
import org.robolectric.shadows.ShadowLog
import org.robolectric.shadows.ShadowSystemClock
import java.io.File
import java.net.URLDecoder
import java.net.URLEncoder
import java.time.Duration
import java.util.Collections

/**
 * Mark me present against a stand-in Spectrum that answers with mod_attendance's own mobile templates
 * (MOODLE_405_STABLE). Nothing here touches a real site.
 */
class AttendanceMarkTest : AppFixture() {
    private lateinit var server: TlsStandIn
    private val calls = Collections.synchronizedList(ArrayList<Map<String, String>>())

    /** null = Spectrum does not say what the token may call. */
    private var allowed: Boolean? = true
    private var view = view(Entry(sess = 501))
    private var form = form(password = true)
    private var classPassword = "Zq9&pass+77"
    /** What goes wrong with the submit: "lost" (no reply) or an error body. */
    private var submitFault = ""
    /** Seconds the phone's clock jumps while Spectrum answers the first view. */
    private var slow = 0L
    private var logOutMidCheck = false

    private class Entry(val status: String = "", val sess: Long = 0L)

    private fun view(vararg entries: Entry, message: String = "") = buildString {
        append("""<div class="attendance_mobile_view_page"><core-course-module-info [module]="module" description="" component="mod_attendance" componentId="77"></core-course-module-info>""")
        if (message.isNotEmpty()) append("""
            <span class="messages">
                <ion-item class="ion-text-wrap">
                    <ion-label>{{ 'plugin.mod_attendance.$message' | translate }}</ion-label>
                </ion-item>
            </span>""")
        for (e in entries) {
            append("\n<ion-item>\n<ion-label>\n<h2>Thursday, 10 December 2026, 12PM - 1PM</h2>\n<h3></h3>\n<h3>${e.status}</h3>\n")
            if (e.sess != 0L) append("""<ion-button core-site-plugins-new-content component="mod_attendance" method="mobile_user_form" [args]="{cmid: 77, courseid: 152, sessid: ${e.sess}, timestamp: 1}" [preSets]="{getFromCache: 0, saveToCache: 0}" refreshOnSuccess="true" samePage="true">{{ 'plugin.mod_attendance.submitattendance' | translate }}</ion-button>""")
            append("\n</ion-label>\n</ion-item>")
        }
        append("""<ion-item><ion-label><ion-grid><ion-row><ion-col size="9">{{ 'plugin.mod_attendance.sessionscompleted' | translate }}</ion-col></ion-row></ion-grid></ion-label></ion-item></div>""")
    }

    private fun form(password: Boolean, statuses: List<String> = listOf("Present", "Late", "Excused", "Absent")) = buildString {
        append("""<div class="attendance_mobile_user_form">""")
        if (password) append("""<ion-item><ion-label>{{ 'plugin.mod_attendance.enterpassword' | translate }}:</ion-label><ion-input type="text" name="studentpass" [(ngModel)]="studentpass"></ion-input></ion-item>""")
        append("""<ion-radio-group [(ngModel)]="status" name="status">""")
        statuses.forEachIndexed { i, s -> append("""
            <ion-item class="ion-text-wrap">
                <ion-radio value="${31 + i}">$s</ion-radio>
            </ion-item>""") }
        append("""</ion-radio-group><ion-button class="ion-margin" expand="block" core-site-plugins-new-content component="mod_attendance" method="mobile_view_activity" [args]="{cmid: 77, courseid: 152, sessid: 501, status: status, studentpass: studentpass}">{{ 'plugin.mod_attendance.submitattendance' | translate }}</ion-button></div>""")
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
                    val f = allowed?.let { yes ->
                        val names = listOfNotNull("tool_mobile_get_plugins_supporting_mobile", "tool_mobile_get_content".takeIf { yes })
                        ""","functions":[${names.joinToString(",") { """{"name":"$it","version":"1"}""" }}]"""
                    }.orEmpty()
                    """{"release":"4.5"$f}"""
                }
                "tool_mobile_get_plugins_supporting_mobile" -> """{"plugins":[{"component":"mod_attendance","version":"2026010100"}]}"""
                "tool_mobile_get_content" -> {
                    val a = args(call)
                    when {
                        call["method"] == "mobile_user_form" -> page(form)
                        "sessid" !in a && view == "lost" -> throw java.io.IOException("reply lost on purpose")
                        "sessid" !in a -> page(view).also {
                            if (logOutMidCheck) Work.forget(ctx)
                            ShadowSystemClock.advanceBy(Duration.ofSeconds(slow))
                        }
                        submitFault == "lost" -> throw java.io.IOException("reply lost on purpose")
                        submitFault.isNotEmpty() -> submitFault
                        a["studentpass"] != null && a["studentpass"] != classPassword ->
                            page(view(Entry(sess = 501), message = "incorrectpasswordshort"))
                        else -> page(view(Entry("Present")))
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
    }

    @After fun stop() {
        server.stop()
        AttendanceRow.resetForTest()
    }

    private val start get() = at(12, 0).toEpochSecond()
    private val pageUrl get() = "https://127.0.0.1:${server.port}/mod/attendance/view.php?id=77"
    private fun ask() = AttendanceMark.Ask("WIA2001", 77, 152, start, start + 3600, pageUrl)

    private fun tap(sess: Long = 0L, password: String = "", now: Long = start + 60) {
        Attendance.setOn(ctx, "WIA2001", true)
        AttendanceMark.run(ctx, ask(), sess, password, now)
    }

    private fun nm() = shadowOf(ctx.getSystemService(NotificationManager::class.java))
    private fun shown(): Notification = nm().getNotification(ask().id)
    private fun title(n: Notification) = n.extras.getCharSequence(Notification.EXTRA_TITLE).toString()
    private fun body(n: Notification) = n.extras.getCharSequence(Notification.EXTRA_BIG_TEXT).toString()
    private fun labels(n: Notification) = n.actions.orEmpty().map { it.title.toString() }

    private fun content() = calls.filter { it["wsfunction"] == "tool_mobile_get_content" }
    private fun methods() = content().map { it["method"] }
    private fun submits() = content().filter { "sessid" in args(it) && it["method"] == "mobile_view_activity" }

    // ------------------------------------------------------------ the switch

    @Test fun offUntilYouTurnItOnAndKeptPerCourse() {
        assertFalse(Attendance.on(ctx, "WIA2001"))
        Attendance.setOn(ctx, "wia2001", true)
        assertTrue(Attendance.on(ctx, "WIA2001"))
        assertFalse(Attendance.on(ctx, "WIA2002"))
        val plan = SettingsBackup.read(SettingsBackup.export(ctx))
        assertEquals(true, plan.values.getValue("timetable")["attmark:WIA2001"])
    }

    private fun all(v: View): List<View> = listOf(v) + ((v as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { all(g.getChildAt(it)) } }.orEmpty())

    private fun editor(): ClassSettingsActivity =
        Robolectric.buildActivity(ClassSettingsActivity::class.java, ClassSettingsActivity.intent(ctx, "WIA2001")).setup().get()

    private fun switchOf(a: android.app.Activity) = all(a.window.decorView).filterIsInstance<Switch>().single { it.text == "Offer Mark me present" }  // the page saves at once
    private fun idle() = shadowOf(Looper.getMainLooper()).idle()

    private fun settle(done: () -> Boolean) {
        val until = System.currentTimeMillis() + 20_000
        while (!done()) {
            check(System.currentTimeMillis() < until) { "timed out; calls=${calls.map { it["wsfunction"] }}" }
            Thread.sleep(30); idle()
        }
    }

    private fun verdict(a: android.app.Activity) = all(a.window.decorView).filterIsInstance<TextView>()
        .any { it.visibility == View.VISIBLE && it.text.startsWith("Your Spectrum does not let") }

    @Test fun explainedEveryTimeItIsTurnedOnThenSaved() {
        umClass("WIA2001", SlotKind.LECTURE, 12 * 60, 13 * 60)
        val a = editor()
        assertFalse(switchOf(a).isChecked)
        ShadowAlertDialog.reset()
        switchOf(a).performClick(); idle()
        val d = ShadowAlertDialog.getLatestAlertDialog()
        assertEquals("Mark me present", shadowOf(d).title.toString())
        assertTrue("nothing asked before you agree", calls.isEmpty())
        d.getButton(DialogInterface.BUTTON_POSITIVE).performClick(); idle()
        settle { calls.size == 2 }
        Thread.sleep(200); idle()
        assertTrue(switchOf(a).isChecked)
        assertTrue("checking the switch never opens attendance", content().isEmpty())
        assertTrue(Attendance.on(ctx, "WIA2001"))

        val b = editor()
        assertTrue(switchOf(b).isChecked)
        switchOf(b).performClick(); idle()
        ShadowAlertDialog.reset()
        switchOf(b).performClick(); idle()
        assertNotNull("explained again", ShadowAlertDialog.getLatestAlertDialog())
    }

    @Test fun anUnknownCapabilityTurnsTheSwitchBackOff() {
        allowed = null
        umClass("WIA2001", SlotKind.LECTURE, 12 * 60, 13 * 60)
        val a = editor()
        switchOf(a).performClick(); idle()
        ShadowAlertDialog.getLatestAlertDialog().getButton(DialogInterface.BUTTON_POSITIVE).performClick(); idle()
        settle { !switchOf(a).isChecked }
        assertTrue(verdict(a))
        assertTrue(content().isEmpty())
    }

    // ------------------------------------------------------------ the switch for every course

    @Test fun aCoursesOwnChoiceWinsElseTheSwitchForEveryCourse() {
        Attendance.setOn(ctx, "WIA2003", true)
        Attendance.setOn(ctx, "WIA2004", false)
        for (all in listOf(false, true, false)) {
            Attendance.setAll(ctx, all)
            assertEquals("no choice of its own, all=$all", all, Attendance.on(ctx, "WIA2001"))
            assertTrue("own on, all=$all", Attendance.on(ctx, "WIA2003"))
            assertFalse("own off, all=$all", Attendance.on(ctx, "WIA2004"))
        }
        Attendance.setAll(ctx, true)
        val timetable = SettingsBackup.read(SettingsBackup.export(ctx)).values.getValue("timetable")
        assertEquals(true, timetable["attmarkAll"])
    }

    @Test fun coursesTheLecturerMarksAreNeverOffered() {
        Attendance.setAll(ctx, true)
        Attendance.setOn(ctx, "WIA2001", true)
        for (mode in listOf("manual", "none")) {
            Timetable.setAttMode(ctx, "WIA2001", mode)
            assertFalse(mode, Attendance.on(ctx, "WIA2001"))
            assertNull(mode, AttendanceMark.ask(ctx, "WIA2001", 152, pageUrl, start, start + 3600))
        }
        AttendanceMark.run(ctx, ask(), 0L, "", start + 60)
        assertTrue(calls.isEmpty())
        Timetable.setAttMode(ctx, "WIA2001", "link")
        assertTrue("your own choice is still there", Attendance.on(ctx, "WIA2001"))
    }

    @Test fun lookingAtAClassWithoutTouchingItsSwitchKeepsItFollowing() {
        umClass("WIA2001", SlotKind.LECTURE, 12 * 60, 13 * 60)
        Attendance.setAll(ctx, true)
        val a = editor()
        assertTrue("shows what applies now", switchOf(a).isChecked)
        Attendance.setAll(ctx, false)
        assertFalse(Attendance.on(ctx, "WIA2001"))

        Attendance.setAll(ctx, true)
        val b = editor()
        switchOf(b).performClick(); idle()
        assertFalse("off for this course while the others are on", Attendance.on(ctx, "WIA2001"))
        assertTrue(Attendance.on(ctx, "WIA2002"))
    }

    @Test fun theOffAnOlderEditClassSavedIsDroppedOnceAndYourOwnStays() {
        fun stored() = ctx.getSharedPreferences("timetable", 0)
        // 0.47.1 wrote "off" on any save in Edit class, chosen or not
        stored().edit().putBoolean("attmark:WIA2001", false).putBoolean("attmark:WIA2002", true).commit()
        val old = SettingsBackup.export(ctx)
        Attendance.setAll(ctx, true)
        assertTrue("follows the switch for every course", Attendance.on(ctx, "WIA2001"))
        assertFalse("attmark:WIA2001" in stored().all)
        assertEquals(true, stored().all["attmark:WIA2002"])

        Attendance.setOn(ctx, "WIA2001", false)
        assertFalse("an off you choose now stays", Attendance.on(ctx, "WIA2001"))
        val new = SettingsBackup.export(ctx)
        stored().edit().clear().commit()
        SettingsBackup.apply(ctx, SettingsBackup.read(new))
        assertFalse("and comes back from a backup", Attendance.on(ctx, "WIA2001"))

        SettingsBackup.apply(ctx, SettingsBackup.read(old))
        Attendance.setAll(ctx, true)
        assertTrue("an older backup is cleaned too", Attendance.on(ctx, "WIA2001"))
        assertEquals(true, stored().all["attmark:WIA2002"])
    }

    private fun bigSwitch(): Switch {
        val open = Intent(ctx, SettingsActivity::class.java).putExtra(SettingsActivity.EXTRA_OPEN, "classdefault")
        val page = Robolectric.buildActivity(SettingsActivity::class.java, open).setup().get()
        return all(page.window.decorView).filterIsInstance<Switch>().single { it.text.toString() == "Offer Mark me present for every course" }
    }

    private fun turnOn(sw: Switch) {
        ShadowAlertDialog.reset()
        sw.performClick(); idle()
        val d = ShadowAlertDialog.getLatestAlertDialog()
        assertEquals("Mark me present", shadowOf(d).title.toString())
        assertFalse("nothing saved before you agree", Attendance.allOn(ctx))
        d.getButton(DialogInterface.BUTTON_POSITIVE).performClick(); idle()
    }

    @Test fun theSwitchForEveryCourseStaysOffWithoutAClearYes() {
        for (answer in listOf(null, false)) {
            allowed = answer
            val sw = bigSwitch()
            assertFalse(sw.isChecked)
            turnOn(sw)
            settle { !sw.isChecked }
            assertFalse("$answer", Attendance.allOn(ctx))
        }
        allowed = true
        val sw = bigSwitch()
        turnOn(sw)
        settle { Attendance.allOn(ctx) }
        assertTrue(sw.isChecked)
        assertTrue("checking the switch never opens attendance", content().isEmpty())
        sw.performClick(); idle()
        assertFalse(Attendance.allOn(ctx))
    }

    // ------------------------------------------------------------ the reminder

    @Test fun atClassStartItAsksAndCallsNothing() {
        session("WIA2001", 12 * 60, 60)
        Attendance.setOn(ctx, "WIA2001", true)
        val n = sendAt(at(12, 1))
        assertTrue(text(n), n.any { it.title == "WIA2001: in class? Mark me present" })
        val posted = nm().allNotifications.single { title(it).contains("Mark me present") }
        assertEquals("Mark me present", labels(posted).first())
        assertTrue("the page button stays, with its own name", "Open Spectrum page" in labels(posted))
        assertEquals(Notification.VISIBILITY_PRIVATE, posted.visibility)
        assertTrue(calls.isEmpty())
        sendAt(at(12, 50))
        assertTrue(nm().allNotifications.any { title(it).contains("signed your attendance?") && "Mark me present" in labels(it) })
        assertTrue(calls.isEmpty())
    }

    @Test fun withTheSwitchOffTheReminderIsAsBefore() {
        session("WIA2001", 12 * 60, 60)
        val n = sendAt(at(12, 1))
        assertTrue(text(n), n.any { it.title == "WIA2001 has started: sign your attendance" })
        assertTrue(nm().allNotifications.none { "Mark me present" in labels(it) })
        assertTrue(calls.isEmpty())
    }

    // ------------------------------------------------------------ the tap

    @Test fun aSessionThatSignsOnOpeningIsOpenedOnceAndRecorded() {
        view = view(Entry("Present"))
        tap()
        assertEquals(listOf("mobile_view_activity"), methods())
        assertEquals("WIA2001: attendance recorded", title(shown()))
        assertTrue(body(shown()).contains("Present"))
        assertTrue(Attendance.marked(ctx, "WIA2001", start))
    }

    @Test fun shownAsAbsentIsSaidAndStillReminded() {
        view = view(Entry("Absent"))
        tap()
        assertEquals("WIA2001: check your attendance", title(shown()))
        assertTrue(body(shown()).contains("Absent"))
        assertFalse(Attendance.marked(ctx, "WIA2001", start))
    }

    @Test fun noPasswordSendsPresent() {
        form = form(password = false)
        tap()
        assertEquals("31", args(submits().single())["status"])
        assertNull(args(submits().single())["studentpass"])
        assertTrue(Attendance.marked(ctx, "WIA2001", start))
    }

    private fun everythingKept(): String {
        val files = ctx.filesDir.parentFile!!.walk().filter { it.isFile }.joinToString("\n") { it.readText(Charsets.ISO_8859_1) }
        val prefs = listOf("settings", "health", "timetable", "attendance", "login_state", "fake_secure")
            .joinToString("\n") { ctx.getSharedPreferences(it, 0).all.toString() }
        val notes = NotifyLog.entries(ctx).joinToString("\n") { it.toString() }
        val posted = nm().allNotifications.joinToString("\n") { n ->
            n.extras.keySet().joinToString("\n") { n.extras.get(it).let { v -> if (v is Array<*>) v.joinToString() else v.toString() } }
        }
        val logs = ShadowLog.getLogs().joinToString("\n") { "${it.msg} ${it.throwable}" }
        return listOf(files, prefs, notes, posted, logs, SettingsBackup.export(ctx)).joinToString("\n")
    }

    private fun assertPasswordNowhere(password: String) {
        val kept = everythingKept()
        for (form in listOf(password, URLEncoder.encode(password, "UTF-8"))) assertFalse("the password was kept", form in kept)
    }

    @Test fun thePasswordIsTypedInTheReplyAndKeptNowhere() {
        tap()
        assertEquals("WIA2001: class password needed", title(shown()))
        assertTrue(submits().isEmpty())
        val reply = shown().actions.first()
        assertEquals("Class password", reply.remoteInputs.single().label.toString())
        assertFalse(reply.allowGeneratedReplies)

        tap(sess = 501, password = classPassword)
        val sent = args(submits().single())
        assertEquals(classPassword, sent["studentpass"])
        assertEquals("31", sent["status"])
        assertEquals("501", sent["sessid"])
        assertEquals("WIA2001: attendance recorded", title(shown()))
        assertPasswordNowhere(classPassword)
    }

    @Test fun aWrongPasswordIsSentOnceAndAskedForAgain() {
        tap(sess = 501, password = "wrong-guess-4")
        assertEquals(1, submits().size)
        assertEquals("WIA2001: wrong class password", title(shown()))
        assertEquals(listOf("Type password", "Open Spectrum page"), labels(shown()))
        assertFalse(Attendance.marked(ctx, "WIA2001", start))
        assertPasswordNowhere("wrong-guess-4")
    }

    @Test fun aLostOrEchoingReplyIsNotRetriedAndKeepsNothing() {
        for (fault in listOf("lost", """{"exception":"x","errorcode":"bad","message":"studentpass Zq9&pass+77"}""")) {
            calls.clear()
            submitFault = fault
            tap(sess = 501, password = classPassword)
            assertEquals(fault, 1, submits().size)
            assertEquals("WIA2001: check your attendance", title(shown()))
            assertFalse(Attendance.marked(ctx, "WIA2001", start))
            assertPasswordNowhere(classPassword)
        }
    }

    @Test fun theReplyBoxReachesSpectrumThroughTheReceiver() {
        Attendance.setOn(ctx, "WIA2001", true)
        val now = System.currentTimeMillis() / 1000
        val a = AttendanceMark.Ask("WIA2001", 77, 152, now - 60, now + 3600, pageUrl)
        val i = AttendanceMark.intent(ctx, a, 501L)
        RemoteInput.addResultsToIntent(arrayOf(RemoteInput.Builder(AttendanceMark.KEY_PASSWORD).build()), i,
            Bundle().apply { putCharSequence(AttendanceMark.KEY_PASSWORD, "$classPassword ") })
        AttendanceReceiver().onReceive(ctx, i)
        settle { Attendance.marked(ctx, "WIA2001", a.start) }
        assertEquals(classPassword, args(submits().single())["studentpass"])
    }

    @Test fun withoutPresentNothingIsSent() {
        form = form(password = true, statuses = listOf("Late", "Excused", "Absent"))
        tap()
        assertTrue(submits().isEmpty())
        assertTrue(body(shown()), body(shown()).startsWith("Present is not one of the choices"))
        assertEquals("Open Spectrum page", labels(shown()).last())
    }

    @Test fun aPageItDoesNotKnowIsSaidPlainlyAndLeftAlone() {
        view = "<div>something new</div>"
        tap()
        assertEquals(listOf("mobile_view_activity"), methods())
        assertTrue(body(shown()), body(shown()).startsWith("The app did not understand"))
        // the tap and the page button open the attendance screen
        for (pi in listOf(shown().contentIntent, shown().actions.last().actionIntent)) opensTheScreen(shadowOf(pi).savedIntent)
    }

    private fun opensTheScreen(i: android.content.Intent) {
        assertEquals(AttendanceScreen::class.java.name, i.component?.className)
        assertEquals(ask(), AttendanceMark.from(i))
    }

    @Test fun theClassStartNotificationsPageButtonOpensTheScreen() {
        session("WIA2001", 12 * 60, 60).put("url", pageUrl)
        fun target(label: String) = shadowOf(nm().allNotifications.flatMap { it.actions.orEmpty().toList() }
            .single { it.title.toString() == label }.actionIntent).savedIntent.component?.className
        saveCalendar()
        sendAt(at(12, 1))
        assertEquals(AttendanceScreen::class.java.name, target("Sign attendance"))
        ctx.getSystemService(NotificationManager::class.java).cancelAll()
        saveCalendar()   // what was sent is forgotten
        Attendance.setOn(ctx, "WIA2001", true)
        sendAt(at(12, 2))
        assertEquals(AttendanceScreen::class.java.name, target("Open Spectrum page"))
    }

    @Test fun severalSessionsOrNoneArePickedByNobody() {
        for (v in listOf(view(Entry(sess = 501), Entry(sess = 502)), view(Entry("Present"), Entry(sess = 502)), view())) {
            calls.clear()
            view = v
            tap()
            assertEquals(listOf("mobile_view_activity"), methods())
            assertFalse(Attendance.marked(ctx, "WIA2001", start))
            assertTrue("Try again" in labels(shown()))
        }
    }

    @Test fun unsupportedOrUnknownNeverOpensAttendance() {
        for (answer in listOf(false, null)) {
            allowed = answer
            tap()
            assertTrue(content().isEmpty())
            assertTrue(body(shown()), body(shown()).startsWith("Your Spectrum does not let"))
        }
    }

    @Test fun outsideClassTimeOrSwitchedOffNothingIsCalled() {
        tap(now = start - 60)
        tap(now = start + 3600 + 3601)
        AttendanceMark.run(ctx, ask().copy(course = "WIA2002"), 0L, "", start + 60)
        assertTrue(calls.isEmpty())
    }

    @Test fun aMarkAnswerThatArrivesAfterLogOutIsNotKept() {
        view = view(Entry("Present"))
        logOutMidCheck = true
        tap()
        assertEquals("the person who tapped still sees it", "WIA2001: attendance recorded", title(shown()))
        assertFalse(Attendance.marked(ctx, "WIA2001", start))
        assertNull(Attendance.lastCheck(ctx, "WIA2001", start))
        assertEquals(emptyList<String>(), NotifyLog.entries(ctx).map { it.title }.filter { it.startsWith("WIA2001") })
    }

    @Test fun aSlowSpectrumGetsNoFurtherCall() {
        slow = 30
        tap()
        assertEquals(listOf("mobile_view_activity"), methods())
        assertEquals("WIA2001: check your attendance", title(shown()))
        assertTrue(body(shown()), body(shown()).startsWith("Spectrum was too slow"))
    }

    @Test fun aYesFromSpectrumIsNotAskedForAgainThatDay() {
        fun asked() = calls.count { it["wsfunction"] == "core_webservice_get_site_info" }
        tap()
        tap(sess = 501, password = classPassword, now = start + 120)
        assertEquals(1, asked())
    }

    // ------------------------------------------------------------ already signed through the app

    @Test fun signedHereMeansNoMoreRemindersForThatSpectrumClass() {
        session("WIA2001", 12 * 60, 60)
        session("WIA2002", 12 * 60, 60)
        Attendance.recordMarked(ctx, "WIA2001", start)
        val atStart = sendAt(at(12, 1)).map { it.title }
        val lastChance = sendAt(at(12, 50)).map { it.title }
        assertTrue(atStart.toString(), "WIA2001 has started: sign your attendance" !in atStart)
        assertTrue("WIA2001: signed your attendance?" !in lastChance)
        // nothing known about the other one, so it is reminded as before
        assertTrue("WIA2002 has started: sign your attendance" in atStart)
        assertTrue("WIA2002: signed your attendance?" in lastChance)
    }

    @Test fun signedHereMeansNoMoreRemindersForATimetableClass() {
        umClass("WIA2001", SlotKind.LECTURE, 12 * 60, 13 * 60)
        umClass("WIA2002", SlotKind.LECTURE, 12 * 60, 13 * 60)
        Attendance.recordMarked(ctx, "WIA2001", start)
        val atStart = sendAt(at(12, 1)).map { it.title }
        val lastChance = sendAt(at(12, 50)).map { it.title }
        assertTrue(atStart.toString(), "WIA2001 has started: sign your attendance" !in atStart)
        assertTrue("WIA2001: signed your attendance?" !in lastChance)
        assertTrue("WIA2002 has started: sign your attendance" in atStart)
        assertTrue("WIA2002: signed your attendance?" in lastChance)
    }

    @Test fun aTimetableClassWithAPageAsksToo() {
        File(ctx.filesDir, "state.json").writeText("""{"courses":[{"id":152,"shortname":"WIA2001","fullname":"WIA2001 COURSE"}]}""")
        umClass("WIA2001", SlotKind.LECTURE, 12 * 60, 13 * 60)
        Timetable.setAttFor(ctx, "WIA2001", "", pageUrl)
        Attendance.setOn(ctx, "WIA2001", true)
        val n = sendAt(at(12, 1))
        assertTrue(text(n), n.any { it.title == "WIA2001: in class? Mark me present" })
        assertTrue(calls.isEmpty())
    }

    // ------------------------------------------------------------ Check on Spectrum

    private fun klass(attUrl: String = pageUrl, manual: Boolean = false) = Checker.ClassItem(
        "Lecture", "WIA2001", "WIA2001 COURSE", start, start + 3600, "", "", manual, 152, code = "WIA2001", attUrl = attUrl,
    )
    private fun screen() = Robolectric.buildActivity(android.app.Activity::class.java).setup().get()
    private fun row(now: Long = start + 60, c: Checker.ClassItem = klass()) = AttendanceRow.view(screen(), c) { now }
    private fun words(v: View) = all(v).filterIsInstance<TextView>().joinToString("\n") { it.text }
    private fun button(v: View, label: String) = all(v).filterIsInstance<TextView>().single { it.text == label }
    private fun has(v: View, label: String) = all(v).any { it is TextView && it.text == label }

    /** Taps Check on Spectrum, agrees to the question if one is shown, and waits for the answer. */
    private fun check(v: View) {
        ShadowAlertDialog.reset()
        button(v, "Check on Spectrum").performClick(); idle()
        ShadowAlertDialog.getLatestAlertDialog()?.getButton(DialogInterface.BUTTON_POSITIVE)?.performClick(); idle()
        settle { "checking…" !in words(v) }
    }

    @Test fun aCancelThatComesTooLateLeavesTheNotice() {
        Attendance.setOn(ctx, "WIA2001", true)
        AttendanceMark.attending(ctx, ask(), start - 600)
        var now = start - 60
        val v = AttendanceRow.view(screen(), klass()) { now }!!
        val cancel = button(v, "Cancel")
        // the class starts with the row still up: the plan is handed over and the code box shows
        assertTrue(AttendanceMark.atStart(ctx, ask(), "WIA2001", start, true))
        Notifier.push(ctx, "WIA2001: class password needed", "Reply with the password.", true, emptyList(), id = ask().id)
        now = start + 5
        cancel.performClick(); idle()
        assertNotNull(shown())
    }

    @Test fun alarmsAreScheduledByOneThreadAtATime() {
        // two at once could each cancel the alarm the other had just set for a tap
        val m = Scheduler::class.java.getDeclaredMethod("scheduleAll", android.content.Context::class.java)
        assertTrue(java.lang.reflect.Modifier.isSynchronized(m.modifiers))
    }

    @Test fun buildingTheRowAndTheBackgroundAlertsNeverOpenAttendance() {
        session("WIA2001", 12 * 60, 60)
        Attendance.setOn(ctx, "WIA2001", true)
        val v = row()!!
        assertTrue(words(v), "Attendance: not checked" in words(v))
        v.onWindowFocusChanged(true)
        sendAt(at(12, 1))
        sendAt(at(12, 50))
        assertTrue(calls.isEmpty())
    }

    /** Timers, polls, alerts, widgets, Oli and screens have no way in: only these files hold the calls. */
    @Test fun onlyTheTapsCanReachTheView() {
        val src = File("src/main/java/my/spectrum/notify").let { if (it.isDirectory) it else File("app/src/main/java/my/spectrum/notify") }
        fun users(call: String) = src.listFiles()!!.filter { f ->
            f.readLines().map { it.trim() }.any { call in it && !it.startsWith("*") && !it.startsWith("/") }
        }.map { it.name }.sorted()
        assertEquals(listOf("Attendance.kt"), users("tool_mobile_get_content"))
        assertEquals(listOf("AttendanceMark.kt"), users("Attendance.sign("))
        assertEquals(listOf("AttendanceRow.kt"), users("Attendance.look("))
        // the attendance screen's three calls, and who opens it: each an Attendance button (AttendanceScreenTest)
        for (call in listOf("Attendance.open(", "Attendance.choices(", "Attendance.submit("))
            assertEquals(listOf("AttendanceScreen.kt"), users(call))
        assertEquals(listOf("Alerts.kt", "AttendanceMark.kt", "Assistant.kt", "DayTimeline.kt", "MainActivity.kt",
            "InClassWidget.kt", "NextClassWidget.kt", "TimetableActivity.kt").sorted(), users("AttendanceScreen.intent("))
        assertEquals(listOf("AttendanceScreen.kt"), users("AttendanceScreen::class"))
        assertEquals(listOf("AttendanceRow.kt", "Receivers.kt"), users("AttendanceMark.run("))
        // the receiver is reached by a button's own intent, a tap that says you attend, or the start of that tap's class
        assertEquals(listOf("AttendanceMark.kt"), users("AttendanceReceiver::class"))
        // the screen borrows the intent's extras and points it at itself, never at the receiver
        assertEquals(listOf("AttendanceScreen.kt"), users("AttendanceMark.intent("))
        // the In class widget's button is the notification's own broadcast
        assertEquals(listOf("InClassWidget.kt"), users("AttendanceMark.markTap("))
        assertEquals(listOf("Alerts.kt"), users("AttendanceMark.atStart("))
        assertEquals(listOf("AttendanceMark.kt"), users("Attendance.setPlan("))
        assertEquals(listOf("AttendanceMark.kt"), users("Attendance.takePlan("))
        // "no class": only the choice itself takes a plan away, only a note's Undo puts it back
        assertEquals(listOf("Timetable.kt"), users("AttendanceMark.unplan("))
        assertEquals(listOf("Notes.kt"), users("AttendanceMark.replan("))
        // Join class counts only where the link belongs to one class; a course's own link and link pickers are not here
        assertEquals(listOf("Assistant.kt", "CoursesActivity.kt", "DayTimeline.kt", "JoinActivity.kt", "MainActivity.kt",
            "TimetableActivity.kt"), users("AttendanceMark.joined("))
        assertEquals(listOf("NextClassWidget.kt", "Notifier.kt"), users("AttendanceMark.joinIntent("))
        assertEquals(listOf("AttendanceMark.kt"), users("JoinActivity::class"))
        // "I'm going": the class row, and the button on the notice before class
        assertEquals(listOf("AttendanceRow.kt"), users("AttendanceMark.attending("))
        assertEquals(listOf("Alerts.kt"), users("AttendanceMark.goingAction("))
        assertEquals(listOf("Receivers.kt"), users("AttendanceMark.answer("))
        assertEquals(listOf("AttendanceRow.kt"), users("AttendanceMark.cancel("))
        // signing by itself: only the class editor turns it on, and only the reminder with Cancel plans a class
        assertEquals(listOf("ClassSettingsActivity.kt", "TimetableEditActivity.kt"), users("Attendance.setAuto("))
        assertEquals(listOf("Alerts.kt"), users("AttendanceMark.reminded("))
        assertEquals(listOf("Work.kt"), users("Attendance.forgetAuto("))
        assertEquals(listOf("SettingsActivity.kt", "Work.kt"), users("Attendance.forget("))
        // the signed-in page is offered only where the app could not sign or show attendance
        assertEquals(listOf("AttendanceMark.kt", "AttendanceScreen.kt"), users("AttendancePage.intent("))
        assertEquals(listOf("AttendanceRow.kt"), users("AttendanceMark.pageIntent("))
    }

    @Test fun theFirstCheckExplainsAndEachTapMakesOneCall() {
        val v = row()!!
        ShadowAlertDialog.reset()
        button(v, "Check on Spectrum").performClick(); idle()
        val d = ShadowAlertDialog.getLatestAlertDialog()
        assertEquals("Check on Spectrum", shadowOf(d).title.toString())
        assertTrue("can sign you present" in shadowOf(d).message.toString())
        d.getButton(DialogInterface.BUTTON_NEGATIVE).performClick(); idle()
        assertTrue(calls.isEmpty())
        assertFalse(Attendance.checkExplained(ctx))

        check(v)
        assertEquals(listOf("mobile_view_activity"), methods())
        assertTrue(words(v), "Attendance: Not signed yet\nChecked at " in words(v))
        ShadowAlertDialog.reset()
        button(v, "Check on Spectrum").performClick(); idle()
        assertNull("explained once while the class is on", ShadowAlertDialog.getLatestAlertDialog())
        settle { "checking…" !in words(v) }
        assertEquals(2, methods().size)
        assertTrue(submits().isEmpty())
    }

    @Test fun aDoubleTapSendsOneCall() {
        val v = row()!!
        val dialogs = List(2) {
            ShadowAlertDialog.reset()
            button(v, "Check on Spectrum").performClick(); idle()
            ShadowAlertDialog.getLatestAlertDialog()
        }
        dialogs.forEach { it.getButton(DialogInterface.BUTTON_POSITIVE).performClick() }
        idle()
        settle { "checking…" !in words(v) }
        assertEquals(listOf("mobile_view_activity"), methods())
    }

    @Test fun afterTheClassItAsksEveryTime() {
        Attendance.setCheckExplained(ctx)
        Attendance.setOn(ctx, "WIA2001", true)
        val v = row(now = start + 3600 + 3601)!!
        repeat(2) {
            ShadowAlertDialog.reset()
            button(v, "Check on Spectrum").performClick(); idle()
            assertNotNull(ShadowAlertDialog.getLatestAlertDialog())
        }
        assertTrue(calls.isEmpty())
        check(v)
        assertFalse("nothing to sign an hour after the class has ended", has(v, "Mark me present"))
        // within that hour it is still offered, from the same saved check
        assertTrue(has(row(now = start + 3700)!!, "Mark me present"))
    }

    @Test fun aSignedStatusIsShownAtOnceAfterwardsWithNoCall() {
        view = view(Entry("Present"))
        val v = row()!!
        check(v)
        assertTrue(words(v), "Attendance: Present ✓" in words(v))
        assertFalse(has(v, "Check on Spectrum"))
        assertTrue(Attendance.marked(ctx, "WIA2001", start))
        calls.clear()
        assertTrue("Attendance: Present ✓" in words(row()!!))
        assertTrue(calls.isEmpty())
    }

    @Test fun severalSessionsAreListedAndNoneIsRecorded() {
        view = view(Entry("Present"), Entry(sess = 502))
        val v = row()!!
        check(v)
        val time = "Thursday, 10 December 2026, 12PM - 1PM"
        assertEquals("$time: Present\n$time: Not signed yet", Attendance.lastCheck(ctx, "WIA2001", start)!!.status)
        assertFalse(Attendance.marked(ctx, "WIA2001", start))
        view = view()
        check(v)
        assertTrue(words(v), "No session is open to sign" in words(v))
        view = view(Entry("Absent"))
        check(v)
        assertTrue(words(v), "Attendance: Absent" in words(v))
        assertFalse(Attendance.marked(ctx, "WIA2001", start))
        assertTrue(has(v, "Check on Spectrum"))
    }

    @Test fun noAnswerIsSaidPlainlyAndNothingIsSaved() {
        val v = row()!!
        // unsupported first: a yes would be kept for the day
        for ((case, said) in listOf("unsupported" to "does not let this app", "unknown" to "did not understand", "lost" to "did not arrive")) {
            calls.clear()
            allowed = case != "unsupported"
            view = if (case == "lost") "lost" else "<div>something new</div>"
            check(v)
            assertTrue(words(v), said in words(v))
            assertTrue(has(v, "Open Spectrum page"))
            assertEquals(case, if (case == "unsupported") 0 else 1, content().size)
            assertNull(Attendance.lastCheck(ctx, "WIA2001", start))
        }
    }

    @Test fun anAnswerThatArrivesAfterLogOutIsThrownAway() {
        view = view(Entry("Present"))
        logOutMidCheck = true
        val v = row()!!
        check(v)
        assertEquals(1, content().size)
        assertNull(Attendance.lastCheck(ctx, "WIA2001", start))
        assertFalse(Attendance.marked(ctx, "WIA2001", start))
    }

    @Test fun noRowWhereThereIsNothingToCheck() {
        assertNull("not started", row(now = start - 1))
        assertNull("another day", row(now = start + 86_400))
        assertNull("Teams recording", row(c = klass(manual = true)))
        assertNull("no Spectrum page", row(c = klass(attUrl = "")))
        for (mode in listOf("manual", "none")) {
            Timetable.setAttMode(ctx, "WIA2001", mode)
            assertNull(mode, row())
        }
        assertTrue(calls.isEmpty())
    }

    @Test fun markFromTheRowUsesTheSameFlow() {
        Attendance.setOn(ctx, "WIA2001", true)
        val v = row()!!
        check(v)
        assertFalse(has(v, "Open Spectrum page"))
        calls.clear()
        button(v, "Mark me present").performClick()
        settle { "checking…" !in words(v) }
        assertEquals(listOf("mobile_view_activity", "mobile_user_form"), methods())
        assertEquals("WIA2001: class password needed", title(shown()))
    }

    @Test fun withTheSwitchOffTheRowOffersThePageAndNothingIsSent() {
        val v = row()!!
        check(v)
        assertFalse(has(v, "Mark me present"))
        button(v, "Open Spectrum page").performClick()
        opensTheScreen(shadowOf(ctx as android.app.Application).nextStartedActivity)
        calls.clear()
        AttendanceMark.run(ctx, ask(), 0L, "", start + 60)
        AttendanceMark.run(ctx, ask(), 501L, classPassword, start + 60)
        assertTrue(calls.isEmpty())
        assertEquals("WIA2001: attendance not signed", title(shown()))
    }

    @Test fun theSavedCheckStaysOnThePhoneIsTrimmedAndGoesOnLogOut() {
        for (i in 0..204) Attendance.record(ctx, "WIA2001", start + i, "Late", start + i + 5)
        assertNull(Attendance.lastCheck(ctx, "WIA2001", start))
        assertEquals(Attendance.LastCheck("Late", start + 209), Attendance.lastCheck(ctx, "wia2001", start + 204))
        assertFalse("Late" in SettingsBackup.export(ctx))
        Attendance.forget(ctx)
        assertNull(Attendance.lastCheck(ctx, "WIA2001", start + 204))
        assertFalse(Attendance.marked(ctx, "WIA2001", start + 204))
    }

    // ------------------------------------------------------------ a tap that says you are attending

    private fun signsSent() = shadowOf(ctx as android.app.Application).broadcastIntents
        .filter { it.component?.className == AttendanceReceiver::class.java.name }

    private fun planned() = Attendance.plan(ctx, "WIA2001", start)

    @Test fun aTapDoesNothingWhenOffTakenByTheLecturerWithoutAPageOrSigned() {
        val before = start - 600
        assertNull(AttendanceMark.attending(ctx, ask(), before))
        Attendance.setOn(ctx, "WIA2001", true)
        assertNull(AttendanceMark.attending(ctx, null, before))
        Timetable.setAttMode(ctx, "WIA2001", "manual")
        assertNull(AttendanceMark.attending(ctx, ask(), before))
        Timetable.setAttMode(ctx, "WIA2001", "")
        Attendance.recordMarked(ctx, "WIA2001", start)
        assertNull(AttendanceMark.attending(ctx, ask(), before))
        assertNull(planned())
        assertTrue(signsSent().isEmpty())
    }

    @Test fun aTapCountsFromAnHourBeforeUntilTheClassEnds() {
        Attendance.setOn(ctx, "WIA2001", true)
        assertNull(AttendanceMark.attending(ctx, ask(), start - 61 * 60))
        assertNull(planned())
        assertEquals("Your attendance will be signed at ${hhmm(start)}", AttendanceMark.attending(ctx, ask(), start - 59 * 60))
        assertEquals(Attendance.TAP, planned())
        assertTrue(signsSent().isEmpty())
        assertEquals("Signing your attendance too", AttendanceMark.attending(ctx, ask(), start + 60))
        assertEquals(1, signsSent().size)
        assertNull(AttendanceMark.attending(ctx, ask(), start + 3601))
        assertEquals(1, signsSent().size)
        assertTrue("the tap itself asks Spectrum nothing", calls.isEmpty())
    }

    @Test fun whatWasPlannedGoesWithTheAccountAndNeverIntoTheBackup() {
        Attendance.setOn(ctx, "WIA2001", true)
        AttendanceMark.attending(ctx, ask(), start - 600)
        assertFalse("attendance" in SettingsBackup.read(SettingsBackup.export(ctx)).values.keys)
        Attendance.forget(ctx)
        assertNull(planned())

        Work.account(ctx, 5)
        AttendanceMark.attending(ctx, ask(), start - 600)
        Work.account(ctx, 6)
        assertNull(planned())
    }

    @Test fun aClassThatIsOverIsDropped() {
        fun keep(course: String, start: Long, how: String, now: Long) =
            Attendance.setPlan(ctx, Attendance.Plan(course, start, start + 100, how, 7, 152, "p"), now)
        keep("WIA2001", 100, Attendance.NO, 50)
        keep("WIA2002", 100, Attendance.TAP, 50)
        keep("WIA2003", 300, Attendance.TAP, 250)
        assertNull("an old cancel is dropped", Attendance.plan(ctx, "WIA2001", 100))
        assertEquals("never without a word", Attendance.TAP, Attendance.plan(ctx, "wia2002", 100))
    }

    @Test fun joinClassNeverFailsBecauseOfAttendance() {
        AttendanceMark.joined(ctx) { error("no timetable") }
    }

    // ------------------------------------------------------------ the start of a class you tapped for

    private fun signedFor() = signsSent().map { it.getStringExtra("course") }

    private fun twoCoursesAtNoon() {
        session("WIA2001", 12 * 60, 60).put("url", pageUrl)   // the page ask() names
        session("WIA2002", 12 * 60, 60)
        Attendance.setOn(ctx, "WIA2001", true)
        Attendance.setOn(ctx, "WIA2002", true)
    }

    @Test fun whatYouTappedForIsSignedOnceWhenClassStartsAndNothingElseIs() {
        twoCoursesAtNoon()
        AttendanceMark.attending(ctx, ask(), start - 600)
        val n = sendAt(at(12, 1)).map { it.title }
        assertFalse(n.toString(), "WIA2001: in class? Mark me present" in n)
        assertTrue(n.toString(), "WIA2002: in class? Mark me present" in n)
        assertEquals(listOf("WIA2001"), signedFor())
        assertEquals(start, signsSent().single().getLongExtra("start", 0L))
        assertNull(planned())
        sendAt(at(12, 5))
        assertEquals(1, signsSent().size)
        // not signed yet, so the last chance still comes
        assertTrue(sendAt(at(12, 50)).any { it.title == "WIA2001: signed your attendance?" })
    }

    @Test fun aTimetableClassYouTappedForIsSignedAtItsStartToo() {
        File(ctx.filesDir, "state.json").writeText("""{"courses":[{"id":152,"shortname":"WIA2001","fullname":"WIA2001 COURSE"}]}""")
        umClass("WIA2001", SlotKind.LECTURE, 12 * 60, 13 * 60)
        Timetable.setAttFor(ctx, "WIA2001", "", pageUrl)
        Attendance.setOn(ctx, "WIA2001", true)
        AttendanceMark.attending(ctx, ask(), start - 600)
        sendAt(at(12, 1))
        assertEquals(listOf("WIA2001"), signedFor())
    }

    @Test fun withRemindersOffOnlyWhatYouTappedForStillHappens() {
        twoCoursesAtNoon()
        Prefs(ctx).attStartAlert = false
        AttendanceMark.attending(ctx, ask(), start - 600)
        val n = sendAt(at(12, 1)).map { it.title }
        assertTrue(n.toString(), n.none { "in class?" in it || "sign your attendance" in it })
        assertEquals(listOf("WIA2001"), signedFor())
    }

    @Test fun theSwitchTurnedOffAfterTheTapSendsNothing() {
        twoCoursesAtNoon()
        AttendanceMark.attending(ctx, ask(), start - 600)
        Attendance.setOn(ctx, "WIA2001", false)
        val n = sendAt(at(12, 1)).map { it.title }
        assertTrue(n.toString(), "WIA2001 has started: sign your attendance" in n)
        assertEquals(emptyList<String>(), signedFor())
    }

    @Test fun aClassMovedAfterTheTapGetsTheNormalNotice() {
        twoCoursesAtNoon()
        AttendanceMark.attending(ctx, ask().copy(start = start - 1800), start - 3600)
        val n = sendAt(at(12, 1)).map { it.title }
        assertTrue(n.toString(), "WIA2001: in class? Mark me present" in n)
        assertEquals(emptyList<String>(), signedFor())
    }

    @Test fun aPlannedStartHasAnAlarmEvenWithRemindersOff() {
        session("WIA2001", 12 * 60, 60)
        Attendance.setOn(ctx, "WIA2001", true)
        Prefs(ctx).attStartAlert = false
        val alarms = shadowOf(ctx.getSystemService(android.app.AlarmManager::class.java))
        fun atTheStart() = alarms.scheduledAlarms.any { it.triggerAtTime == (start + 20) * 1000 }
        Scheduler.scheduleAll(ctx)
        assertFalse(atTheStart())
        AttendanceMark.attending(ctx, ask(), start - 600)
        assertTrue(atTheStart())
    }

    @Test fun whateverStopsTheSigningRingsWithTryAgain() {
        Attendance.setOn(ctx, "WIA2001", true)
        for (bad in listOf(view(), "<div>something new</div>", "lost")) {
            view = bad
            tap(now = start + 20)
            assertEquals(bad, "alerts", shown().channelId)
            assertTrue(bad, "Try again" in labels(shown()))
        }
    }

    // ------------------------------------------------------------ Join class

    private val meetingUrl = "https://teams.microsoft.com/l/meetup-join/abc"

    /** A class half an hour from now, by the phone's clock. */
    private fun soon() = (System.currentTimeMillis() / 1000 + 1800).let { ask().copy(start = it, end = it + 3600) }

    private fun join(a: AttendanceMark.Ask): JoinActivity =
        Robolectric.buildActivity(JoinActivity::class.java, AttendanceMark.joinIntent(ctx, a, meetingUrl)).create().get()

    @Test fun joinFromANotificationOpensTheMeetingAndCountsTheTap() {
        Attendance.setOn(ctx, "WIA2001", true)
        val a = soon()
        val activity = join(a)
        assertEquals(meetingUrl, shadowOf(activity).nextStartedActivity.dataString)
        assertTrue(activity.isFinishing)
        assertEquals(Attendance.TAP, Attendance.plan(ctx, "WIA2001", a.start))
    }

    @Test fun joinWithTheSwitchOffOnlyOpensTheMeeting() {
        val a = soon()
        assertEquals(meetingUrl, shadowOf(join(a)).nextStartedActivity.dataString)
        assertNull(Attendance.plan(ctx, "WIA2001", a.start))
        assertTrue(signsSent().isEmpty())
    }

    private fun joinTargets() = nm().allNotifications.flatMap { it.actions.orEmpty().toList() }
        .filter { it.title.toString() == "Join class" }.map { shadowOf(it.actionIntent).savedIntent.component?.className }

    @Test fun joinClassInANotificationGoesThroughTheAppOnlyWithTheSwitchOn() {
        session("WIA2001", 12 * 60, 60).put("description", meetingUrl)
        saveCalendar()
        sendAt(at(11, 51))
        sendAt(at(12, 1))
        assertTrue(joinTargets().isNotEmpty())
        assertTrue(joinTargets().toString(), JoinActivity::class.java.name !in joinTargets())

        ctx.getSystemService(NotificationManager::class.java).cancelAll()
        File(ctx.filesDir, "state.json").delete()
        saveCalendar()
        Attendance.setOn(ctx, "WIA2001", true)
        sendAt(at(11, 51))
        sendAt(at(12, 1))
        assertEquals(joinTargets().toString(), listOf(JoinActivity::class.java.name), joinTargets().distinct())
    }

    // ------------------------------------------------------------ "I'm going"

    @Test fun theNoticeBeforeAnOnlineClassOffersImGoingOnlyWithTheSwitchOn() {
        session("WIA2001", 12 * 60, 60).put("description", meetingUrl)
        saveCalendar()
        sendAt(at(11, 51))
        assertTrue(nm().allNotifications.none { "I'm going" in labels(it) })

        File(ctx.filesDir, "state.json").delete()
        saveCalendar()
        ctx.getSystemService(NotificationManager::class.java).cancelAll()
        Attendance.setOn(ctx, "WIA2001", true)
        sendAt(at(11, 51))
        assertEquals(listOf("I'm going", "Join class"), labels(shown()).take(2))
        assertNull("showing it plans nothing", planned())
    }

    @Test fun theNoticeBeforeAClassInARoomOffersItToo() {
        umClass("WIA2001", SlotKind.LECTURE, 12 * 60, 13 * 60)
        session("WIA2001", 12 * 60, 60)
        Attendance.setOn(ctx, "WIA2001", true)
        sendAt(at(11, 51))
        assertTrue(title(shown()), "in person" in title(shown()))
        assertEquals("I'm going", labels(shown()).first())
    }

    @Test fun imGoingSaysWhenItSignsAndCancelTakesItBack() {
        Attendance.setOn(ctx, "WIA2001", true)
        AttendanceMark.answer(ctx, ask(), true, meetingUrl, start - 600)
        assertEquals(Attendance.TAP, planned())
        assertEquals("WIA2001: attendance will be signed at ${hhmm(start)}", title(shown()))
        assertEquals(listOf("Cancel", "Join class"), labels(shown()))
        assertFalse("Cancel works on the lock screen", shown().actions[0].isAuthenticationRequired)

        AttendanceMark.answer(ctx, ask(), false, meetingUrl, start - 500)
        assertEquals(Attendance.NO, planned())
        assertEquals("WIA2001: attendance will not be signed", title(shown()))
        assertEquals(listOf("I'm going", "Join class"), labels(shown()))
        assertTrue("signing needs an unlocked phone", shown().actions[0].isAuthenticationRequired)
        assertTrue(signsSent().isEmpty())
        assertTrue(calls.isEmpty())
    }

    @Test fun theImGoingButtonReachesTheReceiver() {
        Attendance.setOn(ctx, "WIA2001", true)
        val a = soon()
        val button = AttendanceMark.goingAction(ctx, a, true, "", "I'm going")
        AttendanceReceiver().onReceive(ctx, shadowOf(button.actionIntent).savedIntent)
        settle { Attendance.plan(ctx, "WIA2001", a.start) == Attendance.TAP }
    }

    @Test fun theClassRowOffersImGoingInTheHourBefore() {
        Attendance.setOn(ctx, "WIA2001", true)
        assertNull(row(now = start - 61 * 60))
        val v = row(now = start - 30 * 60)!!
        assertTrue(words(v), "Attendance: not signed yet" in words(v))
        button(v, "I'm going").performClick(); idle()
        assertEquals(Attendance.TAP, planned())
        assertTrue(words(v), "Attendance: will be signed at ${hhmm(start)}" in words(v))
        button(v, "Cancel").performClick(); idle()
        assertEquals(Attendance.NO, planned())
        assertTrue(words(v), "Attendance: not signed yet" in words(v))
        assertTrue(signsSent().isEmpty())
        assertTrue(calls.isEmpty())
    }

    // ------------------------------------------------------------ a class that started late

    @Test fun aTapWorksForAnHourAfterTheClass() {
        view = view(Entry("Present"))
        tap(now = start + 3600 + 59 * 60)
        assertEquals(1, content().size)
        assertTrue(Attendance.marked(ctx, "WIA2001", start))
    }

    @Test fun butNotOnceAnotherClassOfTheCourseHasStarted() {
        session("WIA2001", 12 * 60, 60)
        session("WIA2001", 13 * 60 + 30, 60)
        assertTrue(AttendanceMark.canTap(ctx, ask(), start + 89 * 60))
        assertFalse(AttendanceMark.canTap(ctx, ask(), start + 90 * 60))
        tap(now = start + 95 * 60)
        assertTrue(calls.isEmpty())
    }

    // ------------------------------------------------------------ a course that signs by itself

    private fun autoCourse() {
        session("WIA2001", 12 * 60, 60).put("url", pageUrl)
        saveCalendar()
        Attendance.setOn(ctx, "WIA2001", true)
        Attendance.setAuto(ctx, "WIA2001", true)
    }

    @Test fun signingByItselfIsOffByDefaultNeedsBothSwitchesAndTravelsInTheBackup() {
        assertFalse(Attendance.autoOn(ctx, "WIA2001"))
        Attendance.setAuto(ctx, "WIA2001", true)
        assertFalse(Attendance.autoOn(ctx, "WIA2001"))
        Attendance.setOn(ctx, "WIA2001", true)
        assertTrue(Attendance.autoOn(ctx, "wia2001"))
        val plan = SettingsBackup.read(SettingsBackup.export(ctx))
        assertEquals(true, plan.values.getValue("timetable")["attauto:WIA2001"])
    }

    @Test fun theReminderWithCancelPlansItAndItIsSignedAtTheStart() {
        autoCourse()
        sendAt(at(11, 51))
        assertEquals(Attendance.AUTO, planned())
        assertEquals("Cancel signing", labels(shown()).first())
        assertTrue(body(shown()), body(shown()).startsWith("Attendance will be signed at ${hhmm(start)} unless you cancel."))
        assertFalse(shown().actions[0].isAuthenticationRequired)
        val n = sendAt(at(12, 1)).map { it.title }
        assertFalse(n.toString(), "WIA2001: in class? Mark me present" in n)
        assertEquals(listOf("WIA2001"), signedFor())
    }

    @Test fun cancelStaysCancelledUntilYouTapImGoing() {
        autoCourse()
        sendAt(at(11, 51))
        AttendanceMark.answer(ctx, ask(), false, "", start - 500)
        assertEquals(Attendance.NO, planned())
        // another check as after a restart or an update: what was sent is forgotten, the cancel is not
        File(ctx.filesDir, "state.json").delete()
        saveCalendar()
        sendAt(at(11, 53))
        assertEquals(Attendance.NO, planned())
        val n = sendAt(at(12, 1)).map { it.title }
        assertTrue(n.toString(), "WIA2001: in class? Mark me present" in n)
        assertEquals(emptyList<String>(), signedFor())

        AttendanceMark.answer(ctx, ask(), true, "", start - 300)
        assertEquals(Attendance.TAP, planned())
    }

    @Test fun withoutAReminderOnThePhoneNothingSignsByItself() {
        autoCourse()
        nm().setNotificationsEnabled(false)
        sendAt(at(11, 51))
        assertNull(planned())
    }

    @Test fun aBlockedAlertsChannelPlansNothing() {
        autoCourse()
        ctx.getSystemService(NotificationManager::class.java).createNotificationChannel(
            android.app.NotificationChannel("alerts", "Class and deadline alerts", NotificationManager.IMPORTANCE_NONE))
        sendAt(at(11, 51))
        assertNull(planned())
    }

    @Test fun lessThanFiveMinutesToCancelPlansNothing() {
        autoCourse()
        sendAt(at(11, 56))
        assertNull(planned())
        assertTrue(sendAt(at(12, 1)).any { it.title == "WIA2001: in class? Mark me present" })
    }

    @Test fun theReminderRingsInQuietHoursToo() {
        autoCourse()
        val hour = java.time.ZonedDateTime.now(zone()).hour
        Prefs(ctx).quietStart = hour
        Prefs(ctx).quietEnd = (hour + 2) % 24
        sendAt(at(11, 51))
        assertNotNull(nm().getNotification(ask().id))
        assertEquals(Attendance.AUTO, planned())
    }

    @Test fun theSecondSwitchTurnedOffAfterTheReminderSendsNothing() {
        autoCourse()
        sendAt(at(11, 51))
        Attendance.setAuto(ctx, "WIA2001", false)
        assertTrue(sendAt(at(12, 1)).any { it.title == "WIA2001: in class? Mark me present" })
        assertEquals(emptyList<String>(), signedFor())
    }

    @Test fun neverWhereTheLecturerTakesItOrForARemovedClass() {
        autoCourse()
        Timetable.setAttMode(ctx, "WIA2001", "manual")
        sendAt(at(11, 51))
        assertNull(planned())
        Timetable.setAttMode(ctx, "WIA2001", "")
        File(ctx.filesDir, "state.json").delete()
        saveCalendar()
        Timetable.hide(ctx, Timetable.slotKeyOf(cal.single())!!)
        sendAt(at(11, 52))
        assertNull(planned())
    }

    @Test fun aReminderSentBeforeThePageIsKnownDoesNotStopTheSigning() {
        umClass("WIA2001", SlotKind.LECTURE, 12 * 60, 13 * 60)
        Attendance.setOn(ctx, "WIA2001", true)
        Attendance.setAuto(ctx, "WIA2001", true)
        ClassRemind.setLead(ctx, "WIA2001", SlotKind.LECTURE, 30)
        saveCalendar()
        assertEquals(1, sendAt(at(11, 31)).count { it.title.startsWith("Upcoming class") })
        assertEquals(null, planned())
        assertEquals("once only", 0, sendAt(at(11, 35)).count { it.title.startsWith("Upcoming class") })
        State(ctx).apply { j.put("courses", org.json.JSONArray("""[{"id":152,"shortname":"WIA2001","fullname":"WIA2001 COURSE"}]""")); save() }
        Timetable.setAttFor(ctx, "WIA2001", "", pageUrl)
        sendAt(at(11, 40))
        assertEquals(Attendance.AUTO, planned())
        assertEquals("Cancel signing", labels(shown()).first())
        assertEquals("no plain one after it", 0, sendAt(at(11, 45)).count { it.title.startsWith("Upcoming class") })
    }

    @Test fun aClassOnlyOnTheTimetableGetsOneNoticeToCancelFrom() {
        File(ctx.filesDir, "state.json").writeText("""{"courses":[{"id":152,"shortname":"WIA2001","fullname":"WIA2001 COURSE"}]}""")
        umClass("WIA2001", SlotKind.LECTURE, 12 * 60, 13 * 60)
        Timetable.setAttFor(ctx, "WIA2001", "", pageUrl)
        Attendance.setOn(ctx, "WIA2001", true)
        Attendance.setAuto(ctx, "WIA2001", true)
        assertEquals(1, sendAt(at(11, 51)).count { "Upcoming class" in it.title })
        assertEquals(Attendance.AUTO, planned())
        assertEquals("Cancel signing", labels(shown()).first())
        assertEquals(0, sendAt(at(11, 53)).count { "Upcoming class" in it.title })
        sendAt(at(12, 1))
        assertEquals(listOf("WIA2001"), signedFor())
    }

    @Test fun thatClassHasAnAlarmForItsNoticeEvenWithRemindersOff() {
        umClass("WIA2001", SlotKind.LECTURE, 12 * 60, 13 * 60)
        Attendance.setOn(ctx, "WIA2001", true)
        Attendance.setAuto(ctx, "WIA2001", true)
        Prefs(ctx).attStartAlert = false
        Scheduler.scheduleAll(ctx)
        val alarms = shadowOf(ctx.getSystemService(android.app.AlarmManager::class.java)).scheduledAlarms
        assertTrue(alarms.any { it.triggerAtTime == (start - 590) * 1000 })
    }

    private fun autoSwitchOf(a: android.app.Activity) =
        all(a.window.decorView).filterIsInstance<Switch>().single { it.text == "Sign by itself when class starts" }

    @Test fun theSecondSwitchAsksFirstAndNeedsTheFirst() {
        umClass("WIA2001", SlotKind.LECTURE, 12 * 60, 13 * 60)
        Attendance.setOn(ctx, "WIA2001", true)
        val a = editor()
        assertFalse(autoSwitchOf(a).isChecked)
        ShadowAlertDialog.reset()
        autoSwitchOf(a).performClick(); idle()
        val d = ShadowAlertDialog.getLatestAlertDialog()
        assertTrue("cannot undo it" in shadowOf(d).message.toString())
        d.getButton(DialogInterface.BUTTON_NEGATIVE).performClick(); idle()
        assertFalse(autoSwitchOf(a).isChecked)
        autoSwitchOf(a).performClick(); idle()
        ShadowAlertDialog.getLatestAlertDialog().getButton(DialogInterface.BUTTON_POSITIVE).performClick(); idle()
        idle()
        assertTrue(Attendance.autoOn(ctx, "WIA2001"))

        val b = editor()
        switchOf(b).performClick(); idle()
        assertFalse(autoSwitchOf(b).isEnabled)
        assertFalse(Attendance.autoChosen(ctx, "WIA2001"))
    }

    // both alert paths read Checker.activeCalendar, which drops another Occ's sessions and removed classes
    @Test fun anotherGroupsSessionIsNeverPlannedOrSigned() {
        Prefs(ctx).myGroups = "WIA2001:occ2"
        session("WIA2001", 12 * 60, 60, "Attendance OCC13")
        Attendance.setOn(ctx, "WIA2001", true)
        Attendance.setAuto(ctx, "WIA2001", true)
        val before = sendAt(at(11, 51))
        assertNull(planned())
        assertFalse(text(before), "will be signed" in text(before))
        sendAt(at(12, 1))
        assertEquals(emptyList<String>(), signedFor())
        // the same session for your own group is planned, so it is the group that stops it
        cal.clear()
        session("WIA2001", 12 * 60, 60, "Attendance OCC2")
        sendAt(at(11, 52))
        assertEquals(Attendance.AUTO, planned())
    }

    @Test fun aClassRemovedOrIgnoredAfterItWasPlannedIsNotSigned() {
        autoCourse()
        sendAt(at(11, 51))
        assertEquals(Attendance.AUTO, planned())
        Timetable.hide(ctx, Timetable.slotKeyOf(cal.single())!!)
        sendAt(at(12, 1))
        assertEquals(emptyList<String>(), signedFor())
        Timetable.restoreHidden(ctx)
        AttendanceMark.attending(ctx, ask(), start - 600)
        Prefs(ctx).skipClasses = "wia2001"
        sendAt(at(12, 2))
        assertEquals(emptyList<String>(), signedFor())
        // back again: the plan was still there, so only the removal stopped it
        Prefs(ctx).skipClasses = ""
        sendAt(at(12, 3))
        assertEquals(listOf("WIA2001"), signedFor())
    }

    // a name without an Occ plans as before: theReminderWithCancelPlansItAndItIsSignedAtTheStart
    @Test fun aSessionNamingAnOccSignsByItselfOnlyOnceYoursIsConfirmed() {
        session("WIA2001", 12 * 60, 60, "Attendance OCC13")
        Attendance.setOn(ctx, "WIA2001", true)
        Attendance.setAuto(ctx, "WIA2001", true)
        val n = sendAt(at(11, 51))
        assertNull(planned())
        assertTrue(text(n), "once your Occ is confirmed" in text(n))
        assertEquals("I'm going", labels(shown()).first())
        sendAt(at(12, 1))
        assertEquals(emptyList<String>(), signedFor())
        Prefs(ctx).myGroups = "WIA2001:occ13"
        saveCalendar()   // what was sent is forgotten
        sendAt(at(11, 52))
        assertEquals(Attendance.AUTO, planned())
    }

    @Test fun anUnconfirmedOccSessionNeverTakesThePlanOfThePlainOne() {
        session("WIA2001", 12 * 60, 60, "Attendance OCC13")   // page id 1
        session("WIA2001", 12 * 60, 60)                       // page id 2
        Attendance.setOn(ctx, "WIA2001", true)
        Attendance.setAuto(ctx, "WIA2001", true)
        sendAt(at(11, 51))
        sendAt(at(12, 1))
        assertEquals(2L, signsSent().single().getLongExtra("cmid", 0L))
    }

    @Test fun aTapOnAnotherGroupsNamedSessionIsTakenOnlyByItsOwnPage() {
        session("WIA2001", 12 * 60, 60, "Attendance OCC13")   // page id 1
        val plain = session("WIA2001", 12 * 60, 60)           // page id 2
        Attendance.setOn(ctx, "WIA2001", true)
        AttendanceMark.attending(ctx, ask().copy(cmid = 2, page = plain.getString("url")), start - 600)
        sendAt(at(12, 1))
        assertEquals(2L, signsSent().single().getLongExtra("cmid", 0L))
    }

    @Test fun anEntryWithoutThePlansPageDoesNotUseItUp() {
        Attendance.setOn(ctx, "WIA2001", true)
        AttendanceMark.attending(ctx, ask(), start - 600)
        assertFalse(AttendanceMark.atStart(ctx, null, "WIA2001", start, true))
        assertFalse(AttendanceMark.atStart(ctx, ask().copy(cmid = 78), "WIA2001", start, true))
        assertEquals(Attendance.TAP, planned())
        assertTrue(AttendanceMark.atStart(ctx, ask(), "WIA2001", start, true))
        assertNull(planned())
    }

    @Test fun aCancelHoldsWhenTheClassMovesAndForASecondEntryOfIt() {
        Attendance.setOn(ctx, "WIA2001", true)
        Attendance.setAuto(ctx, "WIA2001", true)
        val first = ask()
        val second = ask().copy(cmid = 78, start = start + 600)
        AttendanceMark.reminded(ctx, first, start - 600)
        AttendanceMark.reminded(ctx, second, start - 600)
        assertEquals(Attendance.AUTO, Attendance.plan(ctx, "WIA2001", second.start))
        assertTrue(AttendanceMark.cancel(ctx, first, start - 500))
        assertNull(Attendance.plan(ctx, "WIA2001", second.start))
        assertFalse(AttendanceMark.canPlanItself(ctx, second, start - 500))
        assertFalse(AttendanceMark.canPlanItself(ctx, ask().copy(start = start + 1800, end = start + 5400), start - 500))
        // back to back is another class
        assertTrue(AttendanceMark.canPlanItself(ctx, ask().copy(start = start + 3600, end = start + 7200), start - 500))
        AttendanceMark.attending(ctx, second, start - 400)
        assertEquals("your own tap still counts", Attendance.TAP, Attendance.plan(ctx, "WIA2001", second.start))
        assertEquals(Attendance.NO, planned())
    }

    @Test fun aPlanThatWasNeverHandedOverSaysSoOnce() {
        Attendance.setOn(ctx, "WIA2001", true)
        AttendanceMark.attending(ctx, ask(), start - 600)
        Prefs(ctx).attStartAlert = false   // also with reminders off
        sendAt(at(12, 20))                 // no entry for it any more: the class moved, or the phone was off
        assertEquals("WIA2001: attendance not signed", title(shown()))
        assertTrue(body(shown()), "did not get to sign" in body(shown()))
        assertTrue("Mark me present" in labels(shown()))
        assertNull(planned())
        assertTrue(sendAt(at(12, 25)).none { "not signed" in it.title })
        assertTrue(signsSent().isEmpty())
    }

    @Test fun aPlanStoppedByTheSwitchSaysWhy() {
        Attendance.setOn(ctx, "WIA2001", true)
        AttendanceMark.attending(ctx, ask(), start - 600)
        Attendance.setOn(ctx, "WIA2001", false)
        sendAt(at(12, 20))
        assertTrue(body(shown()), "Mark me present is off" in body(shown()))
        assertFalse("Mark me present" in labels(shown()))
    }

    @Test fun aCheckThatFailsStillSendsWhatIsDue() {
        Attendance.setOn(ctx, "WIA2001", true)
        // by the phone's clock: the check takes no time of its own
        val now = System.currentTimeMillis() / 1000
        val a = ask().copy(start = now - 60, end = now + 3600)
        cal.add(JSONObject().put("id", 1L).put("name", "Attendance").put("modulename", "attendance")
            .put("timestart", a.start).put("timeduration", 3660L)
            .put("course", JSONObject().put("id", 152L).put("shortname", "WIA2001").put("fullname", "WIA2001 COURSE"))
            .put("url", pageUrl))
        saveCalendar()
        AttendanceMark.attending(ctx, a, a.start - 600)
        Prefs(ctx).site = "https://127.0.0.1:1"   // nobody answers
        Checker.pollThenDue(ctx, Prefs(ctx))
        assertEquals(listOf("WIA2001"), signedFor())
    }

    @Test fun aTapPromisesNothingUntilTheLoginIsKnown() {
        Attendance.setOn(ctx, "WIA2001", true)
        Work.unconfirmed(ctx)
        for (now in listOf(start - 600, start + 60))
            assertTrue("not confirmed your new login" in AttendanceMark.attending(ctx, ask(), now)!!)
        assertNull(planned())
        assertTrue(signsSent().isEmpty())
        AttendanceMark.answer(ctx, ask(), true, "", start - 600)
        assertEquals("WIA2001: nothing was signed", title(shown()))
        assertTrue(body(shown()), "not confirmed your new login" in body(shown()))
    }

    @Test fun aTapWithoutALoginPromisesNothing() {
        Attendance.setOn(ctx, "WIA2001", true)
        Prefs(ctx).clearToken()
        assertTrue("not signed in" in AttendanceMark.attending(ctx, ask(), start - 600)!!)
        assertNull(planned())
    }

    @Test fun aPlanWaitsUntilTheLoginIsKnown() {
        Attendance.setOn(ctx, "WIA2001", true)
        AttendanceMark.attending(ctx, ask(), start - 600)
        Work.unconfirmed(ctx)
        assertFalse(AttendanceMark.atStart(ctx, ask(), "WIA2001", start, true))
        assertEquals(Attendance.TAP, planned())
        assertTrue(signsSent().isEmpty())
    }

    @Test fun logOutInTheMiddleOfSigningSendsNothingMore() {
        logOutMidCheck = true
        tap()
        assertEquals(listOf("mobile_view_activity"), methods())
        assertTrue(body(shown()), "nothing more was sent" in body(shown()))
    }

    /** Tapped for at 12:00, then the class moved and was tapped for again. */
    private fun movedTo(newStart: Long): AttendanceMark.Ask {
        Attendance.setOn(ctx, "WIA2001", true)
        val moved = ask().copy(start = newStart, end = newStart + 3600)
        AttendanceMark.attending(ctx, ask(), start - 2000)
        AttendanceMark.attending(ctx, moved, start - 2000)
        assertEquals(2, Attendance.plans(ctx).size)
        return moved
    }

    @Test fun aClassThatMovedLaterIsNotAlsoReportedAsNotSigned() {
        val moved = movedTo(start + 900)
        assertTrue(AttendanceMark.atStart(ctx, moved, "WIA2001", moved.start, true))
        assertTrue(Attendance.plans(ctx).isEmpty())
        assertTrue(sendAt(at(12, 40)).none { "not signed" in it.title })
    }

    @Test fun aClassThatMovedEarlierIsNotAlsoReportedAsNotSigned() {
        val moved = movedTo(start - 900)
        assertTrue(AttendanceMark.atStart(ctx, moved, "WIA2001", moved.start, true))
        assertTrue(Attendance.plans(ctx).isEmpty())
    }

    @Test fun signingTheMovedClassByHandTakesTheOldPlanToo() {
        val moved = movedTo(start + 900)
        view = view(Entry("Present"))
        AttendanceMark.run(ctx, moved, 0L, "", moved.start + 60)
        assertTrue(Attendance.plans(ctx).isEmpty())
    }

    @Test fun aMovedClassThatIsMissedIsReportedOnce() {
        movedTo(start + 900)
        val n = sendAt(at(12, 40))
        assertEquals(n.toString(), 1, n.count { it.title == "WIA2001: attendance not signed" })
        assertTrue(Attendance.plans(ctx).isEmpty())
    }

    @Test fun aMissedClassBeforeAnotherOfTheSamePageIsStillReported() {
        Attendance.setOn(ctx, "WIA2001", true)
        AttendanceMark.attending(ctx, ask(), start - 600)
        AttendanceMark.attending(ctx, ask().copy(start = start + 3600, end = start + 7200), start + 60)
        assertEquals(2, Attendance.plans(ctx).size)
        assertTrue(sendAt(at(12, 20)).any { it.title == "WIA2001: attendance not signed" })
        assertEquals(listOf(start + 3600), Attendance.plans(ctx).map { it.start })
    }

    @Test fun anotherPageAtTheSameHoursDoesNotHideAMissedClass() {
        Attendance.setOn(ctx, "WIA2001", true)
        AttendanceMark.attending(ctx, ask(), start - 600)
        AttendanceMark.attending(ctx, ask().copy(cmid = 78, start = start + 900, end = start + 4500), start - 600)
        assertTrue(sendAt(at(12, 17)).any { it.title == "WIA2001: attendance not signed" })
    }

    @Test fun twoEntriesForATappedClassSignOnceAndSayNothingElse() {
        repeat(2) { session("WIA2001", 12 * 60, 60).put("url", pageUrl) }
        saveCalendar()
        Attendance.setOn(ctx, "WIA2001", true)
        AttendanceMark.attending(ctx, ask(), start - 600)
        val n = sendAt(at(12, 1)) + sendAt(at(12, 2))
        assertTrue(n.toString(), n.none { "in class?" in it.title })
        assertEquals(1, signsSent().size)
    }

    @Test fun twoEntriesForOneClassGiveOneAlert() {
        repeat(2) { session("WIA2001", 12 * 60, 60) }
        Attendance.setOn(ctx, "WIA2001", true)
        val n = sendAt(at(12, 1)) + sendAt(at(12, 2))
        assertEquals(n.toString(), 1, n.count { "in class?" in it.title })
    }

    @Test fun aCourseNamedWithASeparatorKeepsItsPlan() {
        Attendance.setPlan(ctx, Attendance.Plan("Art | Design", start, start + 3600, Attendance.TAP, 77, 152, pageUrl), start)
        val kept = Attendance.plans(ctx).single()
        assertEquals("ART | DESIGN" to pageUrl, kept.course to kept.page)
        assertEquals(Attendance.TAP, Attendance.plan(ctx, "Art | Design", start))
    }

    @Test fun aSavedPlanOfAnUnknownKindIsSkipped() {
        ctx.getSharedPreferences("attendance", 0).edit()
            .putString("going", "WIA2001:$start|${start + 3600}|later|77|152|$pageUrl").commit()
        assertTrue(Attendance.plans(ctx).isEmpty())
    }

    @Test fun anotherAccountStartsWithoutSignByItself() {
        autoCourse()
        Work.account(ctx, 7L)
        Work.forget(ctx)
        Attendance.forget(ctx)
        Work.unconfirmed(ctx)   // the same person logs in again; before Spectrum has said who it is
        sendAt(at(11, 51))
        assertNull(planned())
        Work.account(ctx, 7L)
        assertTrue(Attendance.autoChosen(ctx, "WIA2001"))
        Work.forget(ctx)
        Attendance.forget(ctx)
        Work.unconfirmed(ctx)
        Work.account(ctx, 8L)
        assertFalse(Attendance.autoChosen(ctx, "WIA2001"))
        saveCalendar()   // another account forgets the saved Spectrum data
        sendAt(at(11, 52))
        assertNull(planned())
        sendAt(at(12, 1))
        assertEquals(emptyList<String>(), signedFor())
    }
}
