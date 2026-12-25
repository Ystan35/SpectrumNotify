package my.spectrum.notify

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** What the widgets show at each size and phone font (B8, B9) and what the links widget fits (B10). */
class WidgetPlanTest {
    private fun next(h: Int, font: Float) = AppWidgets.plan(h, font, chip = true, sub = true, extra = false, button = true)

    // 2x1: the countdown, the course and its time; no room for a button or the picture
    @Test fun twoByOneKeepsTheCountdown() = next(80, 1f).let {
        assertTrue(it.chip); assertTrue(it.sub); assertFalse(it.button); assertEquals(0, it.pic)
    }

    @Test fun twoByTwoShowsEverything() = next(160, 1f).let {
        assertTrue(it.chip); assertTrue(it.sub); assertTrue(it.button); assertEquals(50, it.pic)
    }

    @Test fun atEveryFontTheButtonStays() = listOf(1f, 1.15f, 1.3f, 1.5f, 1.8f, 2f).forEach {
        assertTrue("font $it", next(176, it).button)
    }

    @Test fun aTallWidgetGetsMorePicture() = assertTrue(next(250, 1f).pic > 50)

    @Test fun inClassKeepsItsButtonBeforeTheChip() =
        AppWidgets.plan(80, 1f, chip = true, sub = false, extra = true, button = true, buttonFirst = true).let {
            assertTrue(it.button); assertFalse(it.chip)
        }

    @Test fun anEmptyStateShowsMorePicture() {
        assertEquals(102, AppWidgets.plan(160, 1f, chip = false, sub = true, extra = false, button = false, big = true).pic)
        assertEquals(188, AppWidgets.plan(250, 1f, chip = false, sub = true, extra = false, button = false, big = true).pic)
    }

    @Test fun aLongButtonShrinksButStaysReadable() {
        assertEquals(14f, AppWidgets.buttonText("Attendance", 136, 1f), 0.01f)
        assertTrue(AppWidgets.buttonText("Mark me present", 136, 2f) in 11f..19f)
    }

    // B10: tiles counted from 64dp, one slot shows a link, one row is icons only
    @Test fun linksTwoByTwoHasTwoRows() = assertEquals(2, UmLinksWidget.grid(176, 176, 8).rows)
    @Test fun linksOneByTwoHasTwoRows() = UmLinksWidget.grid(88, 176, 8).let { assertEquals(1, it.cols); assertEquals(2, it.rows) }
    @Test fun linksOneRowIsIconsOnly() = UmLinksWidget.grid(360, 80, 8).let { assertTrue(it.iconsOnly); assertEquals(1, it.rows) }
    @Test fun linksOneSlotShowsTheFirstLink() = UmLinksWidget.grid(88, 80, 8).let { assertEquals(1, it.shown); assertFalse(it.more) }
    @Test fun linksFullGridSaysHowManyMore() = UmLinksWidget.grid(176, 176, 8).let { assertEquals(3, it.shown); assertTrue(it.more) }
    @Test fun linksTallWidgetWithFewLinksHasNoEmptyRows() = assertEquals(1, UmLinksWidget.grid(176, 360, 2).rows)
}
