package my.spectrum.notify

import android.app.Activity
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.robolectric.Robolectric
import java.io.File

/** Settings → Data resources: the list covers every web address in the app, and the page reads in every colour setting. */
class DataSourcesTest : AppFixture() {
    private fun all(v: View): List<View> = listOf(v) + if (v is ViewGroup) (0 until v.childCount).flatMap { all(v.getChildAt(it)) } else emptyList()

    private val main = File("src/main").let { if (it.isDirectory) it else File("app/src/main") }

    /** Addresses that are not a source, and why. */
    private val notSources = mapOf(
        "schemas.android.com" to "XML namespace, never fetched",
        "evil.example" to "made-up address in SettingsBackup's self-check",
    )

    // a literal host only: "https://$host" and "https://…" are what the user typed or a comment's example
    private fun hosts(text: String) = Regex("""https?://([A-Za-z0-9-]+(?:\.[A-Za-z0-9-]+)+)""").findAll(text).map { it.groupValues[1].lowercase() }

    private fun unlisted(found: Set<String>) = found - DataSources.all.flatMap { it.hosts }.toSet() - notSources.keys

    @Test fun everyWebHostInTheAppHasARow() {
        // shortcut: only hosts written as http(s)://name are seen; one kept as a bare name (Gemini's) is listed by hand
        val found = main.walk().filter { it.isFile && it.extension in setOf("kt", "java", "json", "xml") }
            .flatMap { hosts(it.readText()) }.toSet()
        assertTrue("the sources were read", "api.open-meteo.com" in found)
        assertEquals("add a row to DataSources for these", emptySet<String>(), unlisted(found))
        assertEquals(setOf("new.example.org"), unlisted(hosts("URL(\"https://new.example.org/x\")").toSet()))
    }

    private fun opens(themeMode: Int, contrast: Boolean) {
        val p = Prefs(ctx)
        p.themeMode = themeMode
        p.textScale = 2
        p.highContrast = contrast
        val page = Robolectric.buildActivity(DataActivity::class.java).setup().get()
        val views = all(page.window.decorView)
        val words = views.filterIsInstance<TextView>().map { it.text.toString() }
        assertTrue(DataSources.NOT_OFFICIAL in words)
        for (s in DataSources.all) if (s.credit.isNotEmpty()) assertTrue(s.name, s.credit in words)
        assertEquals(DataSources.all.count { it.credit == DataSources.UM_CREDIT }, words.count { it == DataSources.UM_CREDIT })
        val rows = views.filter { it.tag == "sheetRow" }
        assertEquals(DataSources.all.size, rows.size)
        // rows are drawn group by group
        for ((row, s) in rows.zip(DataGroup.values().flatMap { g -> DataSources.all.filter { it.group == g } })) {
            val said = row.contentDescription.toString()
            assertTrue(said, s.name in said && s.tag.words in said)
            assertTrue(s.name, all(row).filterIsInstance<TextView>().any { s.tag.words in it.text })
            assertTrue(s.name, s.line.isNotBlank() && s.sent.isNotBlank() && s.licence.isNotBlank())
        }
        assertFalse("no web address is shown", words.any { "://" in it || "www." in it })
        Ui.use(false, false, "")
    }

    @Test fun thePageOpensInLightAtTheLargestText() = opens(1, false)
    @Test fun thePageOpensInDarkAtTheLargestText() = opens(2, false)
    @Test fun thePageOpensInHighContrastAtTheLargestText() = opens(2, true)

    @Test fun aRowOpensItsDetails() {
        val page = Robolectric.buildActivity(DataActivity::class.java).setup().get()
        for (row in all(page.window.decorView).filter { it.tag == "sheetRow" }) {
            row.performClick()
            val sheet = org.robolectric.shadows.ShadowDialog.getLatestDialog()
            assertTrue(sheet.isShowing)
            val words = all(sheet.window!!.decorView).filterIsInstance<TextView>().map { it.text.toString() }
            assertTrue("What is sent and when" in words && "Licence and credit" in words)
            assertFalse(words.any { "://" in it || "www." in it })
            sheet.dismiss()
        }
    }

    @Test fun theSettingsRowOpensThePage() {
        val page = Robolectric.buildActivity(SettingsActivity::class.java).setup().get()
        val summary = page.window.decorView.findViewWithTag<View>("summary:data")
        (summary.parent.parent as View).performClick()
        assertEquals(DataActivity::class.java.name, org.robolectric.Shadows.shadowOf(page).nextStartedActivity.component?.className)
    }

    @Test fun aBackupWithTheOldPushSettingsStillImports() {
        val old = """{"app":"SpectrumNotify settings","prefs":{"settings":{
            "cloudPush":{"t":"b","v":true},"fcmToken":{"t":"s","v":"made-up"},"quietStart":{"t":"i","v":2}}}}"""
        val plan = SettingsBackup.read(old)
        assertEquals(setOf("quietStart"), plan.values.getValue("settings").keys)
        assertEquals(0, plan.skipped)
        SettingsBackup.apply(ctx, plan)
        assertEquals(2, Prefs(ctx).quietStart)
    }
}
