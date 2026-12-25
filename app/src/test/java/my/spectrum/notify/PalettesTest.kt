package my.spectrum.notify

import android.app.Application
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** Every preset reads at WCAG AA in all four variants, and an unknown saved id is Harbour. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class PalettesTest {
    @Test fun unknownOrMissingIdFallsBackToHarbour() {
        for (id in listOf(null, "", "nope", "HARBOUR")) assertSame(Palettes.harbour, Palettes.byId(id))
        assertSame(Palettes.sakura, Palettes.byId("sakura"))
        val ctx = RuntimeEnvironment.getApplication()
        Prefs(ctx).paletteId = "gone-in-a-later-version"
        Ui.setup(ctx)
        assertSame(Palettes.harbour, Ui.set)
    }

    @Test fun aSavedIdRecoloursAndChangesTheLook() {
        val ctx = RuntimeEnvironment.getApplication()
        Ui.setup(ctx)
        val before = Ui.look
        Prefs(ctx).paletteId = "winter"
        Ui.setup(ctx)
        assertSame(Palettes.winter, Ui.set)
        assertTrue(before != Ui.look)    // open screens recreate
        Prefs(ctx).paletteId = ""
        Ui.setup(ctx)
    }

    @Test fun textAndControlsKeepTheirContrast() {
        for (set in Palettes.all) for ((v, p) in set.variants.withIndex()) {
            fun check(name: String, fg: Int, bg: Int, need: Double = 4.5) =
                assertTrue("${set.id} #$v $name ${contrast(fg, bg)}", contrast(fg, bg) >= need)
            for (bg in listOf(p.background, p.surface, p.surfaceRaised)) {
                check("text", p.text, bg); check("quiet", p.quietText, bg); check("primary", p.primary, bg)
                check("outline", p.outline, bg, 3.0); check("focus", p.focus, bg, 3.0)
            }
            for (bg in listOf(p.background, p.surface)) {
                check("accentText", p.accentText, bg); check("signed", p.signed, bg); check("due", p.due, bg); check("error", p.error, bg)
                for (c in p.course) check("course", c, bg)
            }
            for (c in p.course) check("course on a sheet", c, p.surfaceRaised)
            for (c in p.course) check("onCourse", p.onCourse, c)
            check("onHeaderBand", p.onHeaderBand, p.headerBand); check("nowLine", p.nowLine, p.background)
            check("onTabPill", p.onTabPill, p.tabPill); check("onPrimary", p.onPrimary, p.primary); check("onPrimaryContainer", p.onPrimaryContainer, p.primaryContainer)
            check("onAccent", p.onAccent, p.accent); check("onSigned", p.onSigned, p.signed)
            check("onSignedContainer", p.onSignedContainer, p.signedContainer); check("onDue", p.onDue, p.due)
            check("onDueContainer", p.onDueContainer, p.dueContainer); check("onError", p.onError, p.error)
            check("onErrorContainer", p.onErrorContainer, p.errorContainer)
        }
    }

    /** Colours saved as the ninth and tenth keep a colour of their own, in every palette. */
    @Test fun everyPaletteHasTenDifferentCourseColours() {
        for (set in Palettes.all) for (p in set.variants) assertEquals(set.id, 10, p.course.toSet().size)
    }
}
