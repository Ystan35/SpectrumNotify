package my.spectrum.notify

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** What the Next class widget shows at each size and phone font (B8, B9) and what the links widget fits (B10). */
class WidgetPlanTest {
    private fun next(w: Int, h: Int, font: Float) = NextClassWidget.plan(h, w, font, countdown = true, hasRoom = true, hasButtons = true)

    @Test fun twoByOneIsTwoLines() = next(176, 80, 1f).let {
        assertTrue(it.compact); assertFalse(it.label); assertFalse(it.room); assertFalse(it.buttons)
        assertTrue(it.countdownInline); assertTrue(it.timeInline)
    }

    @Test fun twoByOneAtBigFontKeepsTheCountdown() = next(176, 80, 1.3f).let { assertTrue(it.compact); assertTrue(it.countdownInline) }

    @Test fun twoByTwoShowsEverything() = next(176, 176, 1f).let {
        assertTrue(it.label); assertTrue(it.countdownOwnLine); assertTrue(it.room); assertTrue(it.buttons)
    }

    // B9: at a larger phone font the buttons stay; the room goes first, then the countdown joins the time line
    @Test fun twoByTwoAtBigFontKeepsTheButtons() = next(176, 176, 1.3f).let { assertTrue(it.buttons); assertFalse(it.room) }

    @Test fun atTheLargestFontTheCountdownJoinsTheTimeLine() = next(176, 176, 2f).let {
        assertTrue(it.buttons); assertFalse(it.countdownOwnLine); assertTrue(it.countdownInline)
    }

    @Test fun buttonsFitAtEveryFontOnTwoByTwo() = listOf(1f, 1.15f, 1.3f, 1.5f, 1.8f, 2f).forEach { f ->
        assertTrue("font $f", next(176, 176, f).buttons)
        assertTrue("font $f wide", next(360, 176, f).buttons)
    }

    @Test fun noCountdownForALaterDay() = NextClassWidget.plan(176, 176, 1f, countdown = false, hasRoom = true, hasButtons = true).let {
        assertFalse(it.countdownOwnLine); assertFalse(it.countdownInline)
    }

    // B10: tiles counted from 64dp, one slot shows a link, one row is icons only
    @Test fun linksTwoByTwoHasTwoRows() = assertEquals(2, UmLinksWidget.grid(176, 176, 8).rows)
    @Test fun linksOneByTwoHasTwoRows() = UmLinksWidget.grid(88, 176, 8).let { assertEquals(1, it.cols); assertEquals(2, it.rows) }
    @Test fun linksOneRowIsIconsOnly() = UmLinksWidget.grid(360, 80, 8).let { assertTrue(it.iconsOnly); assertEquals(1, it.rows) }
    @Test fun linksOneSlotShowsTheFirstLink() = UmLinksWidget.grid(88, 80, 8).let { assertEquals(1, it.shown); assertFalse(it.more) }
    @Test fun linksFullGridSaysHowManyMore() = UmLinksWidget.grid(176, 176, 8).let { assertEquals(3, it.shown); assertTrue(it.more) }
    @Test fun linksTallWidgetWithFewLinksHasNoEmptyRows() = assertEquals(1, UmLinksWidget.grid(176, 360, 2).rows)
}
