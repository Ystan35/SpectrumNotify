package my.spectrum.notify

import android.content.Context
import android.content.Intent
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.TextView
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.robolectric.Robolectric

/** The Settings page: what its search finds, and what its Profile row says after a login. */
class SettingsScreenTest : AppFixture() {
    private fun all(v: View): List<View> = listOf(v) + if (v is ViewGroup) (0 until v.childCount).flatMap { all(v.getChildAt(it)) } else emptyList()
    private fun words(v: View) = all(v).filterIsInstance<TextView>().map { it.text.toString() }

    @Test fun theProfileRowFollowsALoginMadeWhileThePageWasOpen() {
        val controller = Robolectric.buildActivity(SettingsActivity::class.java).setup()
        val row = controller.get().window.decorView.findViewWithTag<TextView>("summary:profile")
        assertEquals("Not logged in", row.text.toString())
        // what a login leaves behind (there is no Android Keystore here to hold a real token)
        ctx.getSharedPreferences("login_state", Context.MODE_PRIVATE).edit().putBoolean("hasToken", true).commit()
        Prefs(ctx).userName = "Stand In"
        // back on the page: only onResume, as pausing saves the page, which needs WorkManager
        SettingsActivity::class.java.getDeclaredMethod("onResume").apply { isAccessible = true }.invoke(controller.get())
        assertEquals("Logged in as Stand In", row.text.toString())
    }

    @Test fun theThemeTilesShowTheSeasonScenesInHighContrast() {
        Prefs(ctx).highContrast = true
        val open = Intent(ctx, SettingsActivity::class.java).putExtra(SettingsActivity.EXTRA_OPEN, "appearance")
        val page = Robolectric.buildActivity(SettingsActivity::class.java, open).setup().get()
        assertEquals(6, all(page.window.decorView).count { it.tag == "seasonScene" })
        // the header follows the forecast, so the data's credit stands under the tiles
        assertTrue(all(page.window.decorView).any { it is android.widget.TextView && Weather.CREDIT in it.text })
        Ui.use(false, false, "")
    }

    @Test fun searchFindsExportImportAndBackup() {
        val page = Robolectric.buildActivity(SettingsActivity::class.java).setup().get()
        val root = page.window.decorView
        val box = root.findViewWithTag<EditText>("guide:settingsSearch")
        val results = (box.parent as ViewGroup).let { it.getChildAt(it.indexOfChild(box) + 1) }
        for (word in listOf("export", "import", "backup")) {
            box.setText(word)
            assertTrue(word, words(results).any { it.contains("maintenance", ignoreCase = true) })
        }
    }
}
