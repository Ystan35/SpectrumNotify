package my.spectrum.notify

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.graphics.Rect
import android.net.Uri
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.view.accessibility.AccessibilityNodeInfo
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.robolectric.Robolectric
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowAlertDialog
import java.io.File
import java.util.concurrent.TimeUnit

/** The faults of the 0.50.0 interface review, one test each. Native graphics: text has its real size, so labels wrap and stack. */
@org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
class UiFixesTest : AppFixture() {
    private fun idle() = shadowOf(Looper.getMainLooper()).idle()
    private fun later() = shadowOf(Looper.getMainLooper()).idleFor(1, TimeUnit.SECONDS)
    private fun all(v: View): List<View> = listOf(v) + ((v as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { all(g.getChildAt(it)) } }.orEmpty())
    private fun texts(a: Activity) = all(a.window.decorView).filterIsInstance<TextView>()
    private fun plain() = Robolectric.buildActivity(Activity::class.java).setup().get()

    @Test fun removingAStagedFileAsksFirst() {
        val file = File(SubmitActivity.staging(ctx, "a55"), "Scan.pdf").apply { writeText("%PDF") }
        val a = Robolectric.buildActivity(SubmitActivity::class.java, Intent(ctx, SubmitActivity::class.java).putExtra(SubmitActivity.EXTRA_INSTANCE, 55L)).setup().get()
        ShadowAlertDialog.reset()
        texts(a).single { it.text == "Remove" }.performClick(); idle()
        assertTrue("deleted without asking", file.exists())
        val d = ShadowAlertDialog.getLatestAlertDialog()
        assertEquals("Remove Scan.pdf?", shadowOf(d).title.toString())
        d.getButton(AlertDialog.BUTTON_NEGATIVE).performClick(); idle()
        assertTrue(file.exists())
        texts(a).single { it.text == "Remove" }.performClick(); idle()
        ShadowAlertDialog.getLatestAlertDialog().getButton(AlertDialog.BUTTON_POSITIVE).performClick(); idle()
        assertFalse(file.exists())
    }

    private fun ownClass(): TimetableEditActivity {
        umClass("WIA2001", SlotKind.LECTURE, 10 * 60, 11 * 60)
        val i = Intent(ctx, TimetableEditActivity::class.java).putExtra(TimetableEditActivity.EXTRA_GRP, "cat-WIA2001-LEC-6-0")
        return Robolectric.buildActivity(TimetableEditActivity::class.java, i).setup().get()
    }

    @Test fun anUntouchedClassClosesWithoutAsking() {
        val a = ownClass()
        ShadowAlertDialog.reset()
        a.finish()
        assertTrue(a.isFinishing)
        assertNull(ShadowAlertDialog.getLatestAlertDialog())
    }

    @Test fun aChangedClassAsksBeforeLeavingAndSaveDoesNot() {
        val a = ownClass()
        texts(a).filterIsInstance<EditText>().single { it.hint?.toString() == "Lecture, Group A" }.setText("Group B")
        ShadowAlertDialog.reset()
        a.finish(); idle()
        assertFalse(a.isFinishing)
        assertEquals("Discard your changes?", shadowOf(ShadowAlertDialog.getLatestAlertDialog()).title.toString())
        ShadowAlertDialog.reset()
        texts(a).single { it.text == "Save" }.performClick()
        assertTrue(a.isFinishing)
        assertNull(ShadowAlertDialog.getLatestAlertDialog())
    }

    // ------------------------------------------------------------ dialogs

    private fun checkButtons(filled: Boolean, long: Boolean, asView: Boolean, bigTouch: Boolean) {
        Prefs(ctx).bigTouch = bigTouch
        val a = plain()
        Ui.setup(a)
        val b = a.appDialog().setTitle("A long window")
        if (asView) b.setView(LinearLayout(a).apply {
            orientation = LinearLayout.VERTICAL
            repeat(60) { addView(TextView(a).apply { text = "Row $it" }) }
        }) else b.setMessage((1..80).joinToString("\n") { "Line $it" })
        b.setNegativeButton(if (long) "Close this window and keep everything" else "Close", null)
        b.setNeutralButton(if (long) "Open the course page on Spectrum now" else "Page", null)
        if (filled) b.setPositiveButton(if (long) "Edit this class and all its other times" else "Edit class", null)
        val d = b.show()
        later()
        val buttons = listOf(AlertDialog.BUTTON_POSITIVE, AlertDialog.BUTTON_NEGATIVE, AlertDialog.BUTTON_NEUTRAL)
            .mapNotNull { d.getButton(it) }.filter { it.visibility == View.VISIBLE }
        assertEquals(if (filled) 3 else 2, buttons.size)
        val window = d.window!!.decorView
        val panel = d.findViewById<View>(ctx.resources.getIdentifier("buttonPanel", "id", "android"))!!
        val bar = d.getButton(AlertDialog.BUTTON_NEGATIVE).parent as LinearLayout
        for (x in buttons) {
            val seen = Rect()
            val what = "filled=$filled long=$long view=$asView big=$bigTouch ${x.text}: ${x.height} high, panel ${panel.height}, window ${window.height}"
            assertTrue(what, x.height > 0 && x.getGlobalVisibleRect(seen) && seen.height() == x.height)
            assertTrue(what, seen.bottom <= window.height)
        }
        d.dismiss()
    }

    private fun everyDialog() {
        for (filled in listOf(true, false)) for (long in listOf(false, true)) for (asView in listOf(false, true)) for (big in listOf(false, true))
            checkButtons(filled, long, asView, big)
    }

    @Config(sdk = [26], qualifiers = "w800dp-h420dp-land")
    @Test fun dialogButtonsStayWholeOnAndroid8() = everyDialog()

    @Config(sdk = [34], qualifiers = "w800dp-h420dp-land")
    @Test fun dialogButtonsStayWholeOnAndroid14() = everyDialog()

    @Config(sdk = [35], qualifiers = "w800dp-h420dp-land")
    @Test fun dialogButtonsStayWholeOnAndroid15() = everyDialog()

    // ------------------------------------------------------------ guide and Oli sheet

    private fun hidden(v: View) = v.importantForAccessibility == View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS &&
        (v as ViewGroup).descendantFocusability == ViewGroup.FOCUS_BLOCK_DESCENDANTS

    @Test fun theGuidesCardHoldsThePageBackAndNamesTheRightPlace() {
        val a = plain()
        val page = LinearLayout(a)
        page.addView(View(a).apply { tag = "nav:Settings"; minimumWidth = 50; minimumHeight = 50 }, 50, 50)
        a.setContentView(page)
        val before = page.importantForAccessibility to page.descendantFocusability
        ctx.getSharedPreferences("guide", 0).edit().putString("stage", "end").commit()
        later()
        Guide.maybeShow(a); later()
        assertTrue(hidden(page))
        assertTrue(texts(a).any { "Help & feedback → Show the guide again" in it.text })
        // shown again (the tab was resumed): still held once, and fully given back after
        Guide.maybeShow(a); later()
        assertTrue(hidden(page))
        texts(a).single { it.text == "Got it" }.performClick(); idle()
        assertEquals(before, page.importantForAccessibility to page.descendantFocusability)
    }

    @Test fun theOliSheetHoldsThePageBack() {
        val a = plain()
        val root = FrameLayout(a)
        val page = LinearLayout(a)
        root.addView(page)
        a.setContentView(root)
        val before = page.importantForAccessibility to page.descendantFocusability
        FloatingOli.openSheet(a, root); later()
        assertTrue(hidden(page))
        assertTrue(FloatingOli.closeSheet(a)); later()
        assertEquals(before, page.importantForAccessibility to page.descendantFocusability)
    }

    // ------------------------------------------------------------ sign in

    @Test fun aSignInPageThatDoesNotLoadShowsTheAppsOwnBox() {
        val a = Robolectric.buildActivity(LoginWebActivity::class.java).setup().get()
        val web = all(a.window.decorView).filterIsInstance<WebView>().single()
        val request = object : WebResourceRequest {
            override fun getUrl(): Uri = Uri.parse("https://moodle.example.edu/admin/tool/mobile/launch.php")
            override fun isForMainFrame() = true
            override fun isRedirect() = false
            override fun hasGesture() = false
            override fun getMethod() = "GET"
            override fun getRequestHeaders() = emptyMap<String, String>()
        }
        shadowOf(web).webViewClient.onReceivedError(web, request, null)
        assertEquals(View.GONE, web.visibility)
        val again = texts(a).single { it.text == "Try again" }
        assertTrue(again.isShown)
        again.performClick()
        assertEquals(View.VISIBLE, web.visibility)
        assertFalse(again.isShown)
    }

    @Test fun aFailedTokenCheckSaysNoAddress() {
        assertEquals("Could not reach Spectrum.", Login.why(java.io.FileNotFoundException("https://moodle.example.edu/webservice/rest/server.php")))
        assertEquals("No internet connection (site name could not be resolved).", Login.why(java.net.UnknownHostException("Unable to resolve host \"moodle.example.edu\"")))
        assertEquals("Access control exception", Login.why(MoodleException("Access control exception")))
    }

    // ------------------------------------------------------------ widget, month, feedback

    @Test fun theNarrowInClassWidgetSaysTimeLeftWhereItFits() {
        ctx.getSharedPreferences("login_state", 0).edit().putBoolean("hasToken", true).commit()
        session("WIA2001", 12 * 60, 60)
        val now = at(12, 10).toEpochSecond()
        assertEquals("%s left", InClassWidget().face(Pass(ctx, now), wide = false).countFormat)
        assertEquals("ends in %s", InClassWidget().face(Pass(ctx, now), wide = true).countFormat)
    }

    @Test fun monthDaysAreSpokenWithTheWeekdayAsButtons() {
        val a = plain()
        val box = LinearLayout(a)
        MonthGridView.render(a, box) {}
        val today = java.time.LocalDate.now(zone())
        val cell = all(box).single { it.contentDescription?.contains(", selected") == true }
        val spoken = today.format(java.time.format.DateTimeFormatter.ofPattern("EEEE d MMMM yyyy"))
        assertTrue(cell.contentDescription.toString(), cell.contentDescription.startsWith(spoken))
        val info = AccessibilityNodeInfo.obtain()
        cell.onInitializeAccessibilityNodeInfo(info)
        assertEquals("android.widget.Button", info.className.toString())
    }

    private fun feedback(message: String? = null) = Robolectric.buildActivity(FeedbackActivity::class.java,
        Intent(ctx, FeedbackActivity::class.java).putExtra("message", message)).setup()
    private fun field(a: Activity) = texts(a).filterIsInstance<EditText>().single()

    @Test fun aTypedFeedbackMessageSurvivesBackAndIsClearedOnceSent() {
        val first = feedback()
        field(first.get()).setText("The bell rings twice")
        first.pause().stop().destroy()
        // a prefilled message neither shows nor wipes the draft
        assertEquals("From Oli", field(feedback("From Oli").get()).text.toString())
        val again = feedback().get()
        assertEquals("The bell rings twice", field(again).text.toString())
        assertFalse(SettingsBackup.export(ctx).contains("bell rings"))
        val sent = java.util.concurrent.LinkedBlockingQueue<String>()
        Feedback.postForTest = { sent.add(it); throw java.io.IOException("no reports from tests") }
        texts(again).single { it.text == "Send" }.performClick()
        assertEquals("", field(feedback().get()).text.toString())
        assertTrue("Send goes through the test's own post", sent.poll(10, java.util.concurrent.TimeUnit.SECONDS).orEmpty().contains("The bell rings twice"))
    }
}
