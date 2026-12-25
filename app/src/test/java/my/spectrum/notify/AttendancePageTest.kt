package my.spectrum.notify

import android.content.ComponentName
import android.content.Intent
import android.net.Uri
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.widget.TextView
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.robolectric.Robolectric
import org.robolectric.Shadows.shadowOf

/** The attendance page inside the app, for marking by hand. Nothing here touches a real site. */
class AttendancePageTest : AppFixture() {
    private val site = "https://moodle.example.edu"
    private val page = "$site/mod/attendance/view.php?id=7"
    private val dashboard = "$site/my/"
    private val microsoft = "https://login.microsoftonline.com/common/oauth2/authorize"

    private fun open(url: String = page): AttendancePageActivity {
        val i = Intent(ctx, AttendancePageActivity::class.java).putExtra(AttendancePage.EXTRA_URL, url)
        return Robolectric.buildActivity(AttendancePageActivity::class.java, i).setup().get()
    }

    private fun all(v: View): List<View> = listOf(v) + if (v is ViewGroup) (0 until v.childCount).flatMap { all(v.getChildAt(it)) } else emptyList()
    private fun web(a: AttendancePageActivity) = all(a.window.decorView).filterIsInstance<WebView>().single()
    private fun shown(a: AttendancePageActivity, text: String) =
        all(a.window.decorView).filterIsInstance<TextView>().filter { it.text.toString() == text && it.isShown }
    private fun loaded(w: WebView) = shadowOf(w).lastLoadedUrl
    private fun finished(w: WebView, url: String) = w.webViewClient.onPageFinished(w, url)

    private fun tap(link: String, mainFrame: Boolean = true) = object : WebResourceRequest {
        override fun getUrl(): Uri = Uri.parse(link)
        override fun isForMainFrame() = mainFrame
        override fun isRedirect() = false
        override fun hasGesture() = true
        override fun getMethod() = "GET"
        override fun getRequestHeaders() = emptyMap<String, String>()
    }

    /** True when the page keeps [url]; else what it handed to another app (null = dropped). */
    private fun follow(a: AttendancePageActivity, url: String): Pair<Boolean, String?> {
        val w = web(a)
        val taken = w.webViewClient.shouldOverrideUrlLoading(w, tap(url))
        return !taken to shadowOf(a).nextStartedActivity?.dataString
    }

    @Test fun onlyYourOwnSpectrumCanBeOpened() {
        for (ok in listOf(page, "$site/course/view.php?id=1")) {
            val i = AttendancePage.intent(ctx, ok)!!
            assertEquals(ComponentName(ctx, AttendancePageActivity::class.java), i.component)
            assertEquals(ok, i.getStringExtra(AttendancePage.EXTRA_URL))
            assertNull("an address in the intent's data would be logged by Android", i.data)
        }
        for (bad in listOf(
            "", "moodle.example.edu/x", "http://moodle.example.edu/x", "https://evil.example.com/x", "https://spectrum.um.edu.my/x",
            "https://moodle.example.edu.evil.com/x", "https://evil-moodle.example.edu/x", "https://user@moodle.example.edu/x",
            "https://moodle.example.edu@evil.com/x", "https://evil.com\\@moodle.example.edu/x", "https://moodle.example.edu:8443/x",
            "javascript:alert(1)", "file:///data/x", "intent://moodle.example.edu/x",
        )) assertNull(bad, AttendancePage.intent(ctx, bad))

        val a = open("https://evil.example.com/mod/attendance/view.php")
        assertTrue("refused before loading", a.isFinishing)
        assertTrue(all(a.window.decorView).none { it is WebView })
    }

    @Test fun itIsNotExportedMakesRoomForTheKeyboardAndReadsNoFiles() {
        val info = ctx.packageManager.getActivityInfo(ComponentName(ctx, AttendancePageActivity::class.java), 0)
        assertFalse(info.exported)
        assertEquals(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE, info.softInputMode and WindowManager.LayoutParams.SOFT_INPUT_MASK_ADJUST)
        val w = web(open())
        assertEquals(page, loaded(w))
        assertFalse(w.settings.allowFileAccess)
        assertFalse(w.settings.allowContentAccess)
    }

    @Test fun afterSigningInItGoesBackToThePageOnce() {
        val w = web(open())
        finished(w, "$site/login/index.php")
        finished(w, microsoft)
        w.loadUrl("about:blank")   // a mark, to see whether the page is asked for again
        finished(w, dashboard)
        assertEquals(page, loaded(w))

        finished(w, "$site/login/index.php")
        w.loadUrl("about:blank")
        finished(w, dashboard)
        assertEquals("never a second time", "about:blank", loaded(w))
    }

    @Test fun aSilentSignInThatEndsOnTheDashboardGoesBackToo() {
        val w = web(open())
        w.loadUrl("about:blank")
        finished(w, dashboard)
        assertEquals(page, loaded(w))
    }

    @Test fun yourOwnTapToTheDashboardStaysThere() {
        val w = web(open())
        finished(w, page)
        w.loadUrl("about:blank")
        finished(w, dashboard)
        assertEquals("about:blank", loaded(w))
    }

    @Test fun signingInNeverAsksForAnAppTokenNorChangesTheLogin() {
        fun kept() = listOf("settings", "login_state").map { ctx.getSharedPreferences(it, 0).all.toString() }
        val before = kept()
        val a = open()
        val w = web(a)
        finished(w, "$site/login/index.php")
        finished(w, dashboard)
        assertEquals(page, loaded(w))
        // the app's own login link would change the login if it got out of the page
        assertEquals(false to null, follow(a, "spectrumnotify://token=abc"))
        assertEquals(false to null, follow(a, "app:online?code=WIA2001"))
        assertEquals(before, kept())
        assertTrue(NotifyLog.entries(ctx).isEmpty())
    }

    @Test fun spectrumAndTheSignInStayAndOtherLinksGoToTheBrowser() {
        val a = open()
        assertEquals(true to null, follow(a, "$site/course/view.php?id=1"))
        assertEquals(true to null, follow(a, microsoft))
        val out = "https://www.example.com/notes"
        assertEquals(false to out, follow(a, out))
        assertEquals(false to "http://moodle.example.edu/x", follow(a, "http://moodle.example.edu/x"))
        assertFalse("a frame inside the page is left alone", web(a).webViewClient.shouldOverrideUrlLoading(web(a), tap(out, mainFrame = false)))
        // mid sign-in, wherever it goes (the university's own sign-in page, say)
        web(a).loadUrl(microsoft)
        assertEquals(true to null, follow(a, "https://sso.example.org/adfs"))
        web(a).loadUrl("$site/login/index.php")
        assertEquals(true to null, follow(a, "https://accounts.google.com/o/oauth2"))
    }

    @Test fun aPageThatDoesNotLoadSaysSoAndOffersBothWaysOn() {
        val a = open()
        val w = web(a)
        assertEquals(1, shown(a, "Open in browser").size)
        w.webViewClient.onReceivedError(w, tap(page), null)
        finished(w, page)
        assertFalse(w.isShown)
        assertEquals(2, shown(a, "Open in browser").size)
        shown(a, "Open in browser").last().performClick()
        assertEquals(page, shadowOf(a).nextStartedActivity.dataString)

        w.loadUrl("about:blank")
        shown(a, "Try again").single().performClick()
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue(w.isShown)
        assertEquals(page, loaded(w))
    }

    @Test fun whatAndroidBringsBackWaitsForATap() {
        val i = Intent(ctx, AttendancePageActivity::class.java).putExtra(AttendancePage.EXTRA_URL, page)
        val a = Robolectric.buildActivity(AttendancePageActivity::class.java, i).create(android.os.Bundle()).start().resume().visible().get()
        assertNull(loaded(web(a)))
        shown(a, "Load page").single().performClick()
        assertEquals(page, loaded(web(a)))

        val info = ctx.packageManager.getActivityInfo(ComponentName(ctx, AttendancePageActivity::class.java), 0)
        val own = android.content.pm.ActivityInfo.CONFIG_UI_MODE or android.content.pm.ActivityInfo.CONFIG_FONT_SCALE or
            android.content.pm.ActivityInfo.CONFIG_DENSITY
        assertEquals("a change of look must not load it again", own, info.configChanges and own)
    }
}
