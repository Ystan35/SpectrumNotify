package my.spectrum.notify

import android.text.Spanned
import android.text.style.StyleSpan
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** What's new reads CHANGELOG.md (bundled as whatsnew.md) and shows each version's card once, after an update. */
class WhatsNewTest : AppFixture() {
    private val sample = """
        # Changelog
        > Entries for 0.9 – 0.25.0 live in the git history.
        ## Unreleased
        - **Not out yet:** never shown on a phone.
        ## 0.39.0 (versionCode 105)
        Summary one.
        - **What's new:** a card `after` an update.
        - **Behind the scenes:** tests.
          more behind.
        - **Phone calendar in the app:** read only.
        ## 0.38.1 (versionCode 104)
        - Plain item without bold. More words.
        - **Dropdown arrows** sit at the right edge
          and wrap here.
        ## 0.38.0 (versionCode 103)
        After a developer-only item, the next summary is still read.
        - **Alarm:** rings.
        - **Behind the scenes:** tests.
        ## 0.37.0 (versionCode 102)
        Still read.
        - **Links:** one place.
        ## 0.8.3
        - ancient
    """.trimIndent()

    @Before fun clean() {
        WhatsNew.resetForTest()
        Prefs(ctx).apply { whatsNewSeen = 0; buildVersionCode = 0 }
    }

    @Test fun readsVersionsSummaryAndItems() {
        val e = WhatsNew.parse(sample)
        assertEquals(listOf(105, 104, 103, 102), e.map { it.code })
        assertEquals("Still read.", e[3].summary)
        assertEquals("0.39.0", e[0].name)
        assertEquals("Summary one.", e[0].summary)
        // developer-only lines are left out, wrapped lines too
        assertEquals(listOf("What's new", "Phone calendar in the app"), e[0].items.map { it.headline })
        assertEquals("**What's new:** a card after an update.", e[0].items[0].text)
        assertEquals("", e[1].summary)
        assertEquals(listOf("Plain item without bold", "Dropdown arrows"), e[1].items.map { it.headline })
        assertTrue(e[1].items[1].text.endsWith("sit at the right edge and wrap here."))
    }

    @Test fun nothingToReadIsNotAnError() {
        assertTrue(WhatsNew.parse("").isEmpty())
        assertTrue(WhatsNew.parse("garbage\n## not a version\n- item").isEmpty())
    }

    @Test fun boldPartsAreBold() {
        val s = WhatsNew.styled("**Alarm:** rings **once**.") as Spanned
        assertEquals("Alarm: rings once.", s.toString())
        val bold = s.getSpans(0, s.length, StyleSpan::class.java).map { s.subSequence(s.getSpanStart(it), s.getSpanEnd(it)).toString() }
        assertEquals(listOf("Alarm:", "once"), bold)
    }

    /** The real changelog, as the app bundles it: every version the app can be updated to has something to show. */
    @Test fun theBundledChangelogHasThisVersion() {
        val all = WhatsNew.entries(ctx)
        assertTrue("whatsnew.md is bundled and readable", all.size > 10)
        val installed = ctx.packageManager.getPackageInfo(ctx.packageName, 0).longVersionCode.toInt()
        val mine = all.first { it.code == installed }
        assertTrue(mine.summary.isNotEmpty())
        assertTrue(mine.items.isNotEmpty())
        for (e in all) {
            assertTrue(e.name, e.name.isNotEmpty() && e.items.isNotEmpty())
            assertFalse(e.name, e.items.any { it.headline.equals("Behind the scenes", true) })
            assertFalse(e.name, e.items.any { "`" in it.text })
        }
        assertEquals(all.sortedByDescending { it.code }, all)
    }

    @Test fun cardShowsOnceAfterAnUpdate() {
        val p = Prefs(ctx)
        p.buildVersionCode = 105
        p.whatsNewSeen = 104
        assertEquals(listOf(105), WhatsNew.pending(ctx).map { it.code })
        WhatsNew.markSeen(ctx)
        assertTrue(WhatsNew.pending(ctx).isEmpty())
    }

    @Test fun skippedVersionsAreCombinedButCapped() {
        Prefs(ctx).buildVersionCode = 105
        assertEquals(listOf(105, 104, 103), WhatsNew.pending(ctx).map { it.code })
        assertEquals(WhatsNew.PAGE_MAX, WhatsNew.recent(ctx).size)
        assertEquals(105, WhatsNew.recent(ctx).first().code)
    }

    @Test fun newInstallGetsTheTourNotTheCard() {
        Prefs(ctx).buildVersionCode = 105
        WhatsNew.onVersionChange(ctx, 105, freshInstall = true)
        assertTrue(WhatsNew.pending(ctx).isEmpty())
        // an update keeps what was seen before
        Prefs(ctx).whatsNewSeen = 103
        WhatsNew.onVersionChange(ctx, 105, freshInstall = false)
        assertEquals(listOf(105, 104), WhatsNew.pending(ctx).map { it.code })
    }

    @Test fun notShownWhileTheTourRuns() {
        val guide = ctx.getSharedPreferences("guide", 0)
        guide.edit().putString("stage", "tour").commit()
        assertFalse(Guide.idle(ctx))
        guide.edit().putString("stage", "done").commit()
        assertTrue(Guide.idle(ctx))
    }

    @Test fun anotherPhonesSettingsDoNotHideTheCard() {
        val file = JSONObject().put("app", "SpectrumNotify settings").put("prefs", JSONObject()
            .put("settings", JSONObject().put("whatsNewSeen", JSONObject().put("t", "i").put("v", 999))
                .put("quietStart", JSONObject().put("t", "i").put("v", 2)))).toString()
        val settings = SettingsBackup.read(file).values.getValue("settings")
        assertFalse(settings.containsKey("whatsNewSeen"))
        assertTrue(settings.containsKey("quietStart"))
    }
}
