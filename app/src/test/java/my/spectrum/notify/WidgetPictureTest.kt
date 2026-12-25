package my.spectrum.notify

import org.junit.Assert.assertNotSame
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.robolectric.annotation.GraphicsMode

/** A widget's picture is drawn once and kept; anything that changes it gives another. */
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class WidgetPictureTest : AppFixture() {
    private val strip = Strip(wDp = 250, picDp = 102, chipRight = 90, chipBottom = 34, tile = false)
    private val pal = Palettes.byId("harbour").light

    private fun picture(theme: String = "harbour", colours: Palette = pal, sky: Sky = Sky.CLEAR, s: Strip = strip, density: Float = 2f) =
        AppWidgets.picture(theme, colours, sky, s, density, 22f)

    @Test fun theSameWidgetGetsTheSamePicture() {
        val first = picture()
        assertSame(first, picture())
        // and it is what a fresh drawing gives, also with the parts' places already known
        assertTrue(first.sameAs(WidgetScene.draw("harbour", pal, Sky.CLEAR, strip, 2f, 22f)))
    }

    @Test fun everyInputGivesItsOwnPicture() {
        val first = picture()
        val others = mapOf(
            "dark" to picture(colours = Palettes.byId("harbour").dark),
            "theme" to picture(theme = "winter", colours = Palettes.byId("winter").light),
            "contrast" to picture(colours = Palettes.byId("harbour").highContrastLight),
            "weather" to picture(sky = Sky.RAIN),
            "size" to picture(s = strip.copy(wDp = 330)),
            "density" to picture(density = 2.5f),
        )
        for ((what, b) in others) {
            assertNotSame(what, first, b)
            assertTrue(what, !first.sameAs(b))
        }
    }
}
