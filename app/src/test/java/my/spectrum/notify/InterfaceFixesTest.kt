package my.spectrum.notify

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.view.accessibility.AccessibilityManager
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.robolectric.Robolectric
import org.robolectric.Shadows.shadowOf
import org.robolectric.shadows.ShadowDialog
import org.robolectric.shadows.ShadowToast
import java.time.Duration

/** What TalkBack hears, how long Undo stays, what asks first, and what "Check now" says. */
class InterfaceFixesTest : AppFixture() {
    private fun all(v: View): List<View> = listOf(v) + if (v is ViewGroup) (0 until v.childCount).flatMap { all(v.getChildAt(it)) } else emptyList()
    private fun views(a: Activity) = all(a.window.decorView)
    private fun text(a: Activity, s: String) = views(a).filterIsInstance<TextView>().first { it.text.toString() == s }
    private fun node(v: View): AccessibilityNodeInfo = v.createAccessibilityNodeInfo()
    private fun idle(ms: Long = 0) = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms))
    private fun page(): Activity { Ui.setup(ctx); return Robolectric.buildActivity(Activity::class.java).setup().get() }
    private fun loggedIn(on: Boolean) = ctx.getSharedPreferences("login_state", Context.MODE_PRIVATE).edit().putBoolean("hasToken", on).commit()
    private fun settings(section: String) =
        Robolectric.buildActivity(SettingsActivity::class.java, Intent(ctx, SettingsActivity::class.java).putExtra(SettingsActivity.EXTRA_OPEN, section))
            .setup().get().also { idle() }

    @Test fun theSharedControlsAreButtonsAndAChosenPartSaysSoOnce() {
        val a = page()
        val col = LinearLayout(a)
        val button = "android.widget.Button"
        assertEquals(button, node(a.button("Go", Emphasis.PRIMARY) {}).className)
        assertEquals(button, node(a.chip("Lab", false) {}).className)
        col.sheetRow(R.drawable.ic_edit, "Tap me") {}
        col.sheetRow(R.drawable.ic_edit, "Only words", onTap = null)
        val rows = all(col).filter { it.tag == "sheetRow" }
        assertEquals(button, node(rows[0]).className)
        assertFalse(button == node(rows[1]).className)
        val part = all(col.segmented(listOf("Day", "Week"), 0) {}).filterIsInstance<TextView>().first()
        assertTrue(part.isSelected)
        assertNull(part.contentDescription)
        col.swatches(1) {}
        val colour = all(col).single { it.contentDescription == "Magenta" }
        assertTrue(colour.isSelected)
    }

    @Test fun aSettingsSectionSaysOpenOrClosed() {
        val a = settings("profile")
        fun head(start: String) = views(a).first { it.contentDescription?.startsWith(start) == true }
        fun has(v: View, action: AccessibilityNodeInfo.AccessibilityAction) = action in node(v).actionList
        assertTrue(has(head("Profile: "), AccessibilityNodeInfo.AccessibilityAction.ACTION_COLLAPSE))
        val closed = head("Daily messages: ")
        assertTrue(has(closed, AccessibilityNodeInfo.AccessibilityAction.ACTION_EXPAND))
        closed.performAccessibilityAction(AccessibilityNodeInfo.ACTION_EXPAND, null)
        assertTrue(has(closed, AccessibilityNodeInfo.AccessibilityAction.ACTION_COLLAPSE))
    }

    @Test fun undoStaysAsLongAsThePhoneAsksFor() {
        val a = page()
        a.setContentView(LinearLayout(a))
        fun bar() = a.findViewById<View>(android.R.id.content).findViewWithTag<View>("undoBar")
        a.undoBar("Removed") {}
        idle(6500)
        assertNull(bar())
        AccessibilityManager::class.java.getDeclaredField("mInteractiveUiTimeout").apply { isAccessible = true }
            .setInt(a.getSystemService(AccessibilityManager::class.java), 30_000)
        a.undoBar("Removed") {}
        idle(10_000)
        assertNotNull(bar())
        idle(21_000)
        assertNull(bar())
    }

    @Test fun logOutAsksFirst() {
        loggedIn(true)
        val a = settings("profile")
        text(a, "Log out").performClick(); idle()
        assertTrue(Prefs(ctx).loggedIn)
        (ShadowDialog.getLatestDialog() as AlertDialog).getButton(AlertDialog.BUTTON_POSITIVE).performClick(); idle()
        assertFalse(Prefs(ctx).loggedIn)
    }

    @Test fun clearingTheAiKeyAsksFirst() {
        val a = settings("ai")
        val model = views(a).filterIsInstance<EditText>().first { it.text.toString() == "gpt-4o-mini" }
        model.setText("my-model")
        text(a, "Clear").performClick(); idle()
        assertEquals("my-model", model.text.toString())
        (ShadowDialog.getLatestDialog() as AlertDialog).getButton(AlertDialog.BUTTON_POSITIVE).performClick(); idle()
        assertEquals("gpt-4o-mini", model.text.toString())
    }

    @Test fun checkNowSaysWhenItCannotReachYourAccount() {
        val a = page()
        var polled = 0
        fun said(): String { a.checkNow { polled++ }; idle(); return ShadowToast.getTextOfLatestToast() }
        assertEquals("Not logged in", said())
        loggedIn(true)
        Prefs(ctx).lastError = "invalidtoken"
        assertEquals("Spectrum ended the login. Log in again.", said())
        Prefs(ctx).lastError = ""
        assertEquals("Checking Spectrum...", said())
        shadowOf(ctx.getSystemService(android.net.ConnectivityManager::class.java)).setDefaultNetworkActive(false)
        shadowOf(ctx.getSystemService(android.net.ConnectivityManager::class.java)).setActiveNetworkInfo(null)
        assertTrue(said().startsWith("No internet connection."))
        assertEquals(4, polled)
    }

    @Test fun homeSaysWhyTheLastCheckFailedInPlainWordsOnly() {
        loggedIn(true)
        fun line(error: String): String {
            Prefs(ctx).lastError = error
            val a = Robolectric.buildActivity(MainActivity::class.java).get()   // not created: onCreate starts the checks
            a.p = Prefs(a); a.buildUi(); a.render()
            return views(a).filterIsInstance<TextView>().first { "Last check failed" in it.text }.text.toString()
        }
        assertEquals("● Last check failed. The Spectrum site did not answer in time. It may be slow or down. Tap refresh to retry.",
            line("java.net.SocketTimeoutException: after 20000ms"))
        assertEquals("● Last check failed. Tap refresh to retry.", line("HTTP 500 at https://moodle.example.edu/x"))
    }
}
