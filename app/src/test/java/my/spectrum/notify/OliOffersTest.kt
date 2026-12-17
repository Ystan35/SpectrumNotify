package my.spectrum.notify

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The floating owlet's offers (#52 O5): from data on the phone only, and never pushy. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
class OliOffersTest {
    private val open = 1_000_000L
    private val later = open + 60_000L          // past the first 30 s
    private val day = "2026-12-17"
    private fun o(k: OliOffers.Kind, key: String = k.name) = OliOffers.Offer(k, key, "text")
    private fun decide(st: OliOffers.State, cands: List<OliOffers.Offer> = listOf(o(OliOffers.Kind.CLASS_SOON)), mode: Int = OliOffers.MODE_GENTLE,
                       now: Long = later, hour: Int = 10, inClass: Boolean = false, used: Boolean = false, today: String = day) =
        OliOffers.decide(cands, st, mode, now, open, today, hour, inClass, used)

    @Test fun showsWhenNothingStopsIt() {
        assertTrue(decide(OliOffers.State()) is OliOffers.Decision.Show)
    }

    @Test fun quietTimes() {
        val st = OliOffers.State()
        assertTrue("first 30 s", decide(st, now = open + 29_000) is OliOffers.Decision.None)
        assertTrue("11 pm", decide(st, hour = 23) is OliOffers.Decision.None)
        assertTrue("7 am", decide(st, hour = 7) is OliOffers.Decision.None)
        assertTrue("8 am is fine", decide(st, hour = 8) is OliOffers.Decision.Show)
        assertTrue("during a class", decide(st, inClass = true) is OliOffers.Decision.None)
        assertTrue("this screen had one", decide(st, used = true) is OliOffers.Decision.None)
        assertTrue("setting off", decide(st, mode = OliOffers.MODE_OFF) is OliOffers.Decision.None)
        assertTrue("wave only", decide(st, mode = OliOffers.MODE_WAVE) is OliOffers.Decision.Wave)
    }

    @Test fun atMostThreeADayAndNeverTheSameTwice() {
        val st = OliOffers.State()
        for (i in 1..3) {
            val c = o(OliOffers.Kind.DUE_SOON, "due:$i")
            val d = decide(st, listOf(c))
            assertTrue("$i", d is OliOffers.Decision.Show)
            OliOffers.shown(st, c)
            OliOffers.acted(st, c)
        }
        assertTrue(decide(st, listOf(o(OliOffers.Kind.DUE_SOON, "due:4"))) is OliOffers.Decision.None)
        // next day: allowed again, but not the same task
        assertTrue(decide(st, listOf(o(OliOffers.Kind.DUE_SOON, "due:1")), today = "2026-12-18") is OliOffers.Decision.None)
        assertTrue(decide(st, listOf(o(OliOffers.Kind.DUE_SOON, "due:5")), today = "2026-12-18") is OliOffers.Decision.Show)
    }

    @Test fun aKindClosedTwiceRestsSevenDays() {
        val st = OliOffers.State()
        OliOffers.dismissed(st, o(OliOffers.Kind.CLASS_SOON, "a"), later)
        assertTrue(decide(st, listOf(o(OliOffers.Kind.CLASS_SOON, "b"))) is OliOffers.Decision.Show)
        OliOffers.dismissed(st, o(OliOffers.Kind.CLASS_SOON, "b"), later)
        assertTrue(decide(st, listOf(o(OliOffers.Kind.CLASS_SOON, "c"))) is OliOffers.Decision.None)
        // other kinds still come
        assertTrue(decide(st, listOf(o(OliOffers.Kind.CLASS_SOON, "c"), o(OliOffers.Kind.DUE_SOON, "d"))).let {
            it is OliOffers.Decision.Show && it.offer.kind == OliOffers.Kind.DUE_SOON })
        assertTrue(decide(st, listOf(o(OliOffers.Kind.CLASS_SOON, "c")), now = later + OliOffers.PAUSE_MS) is OliOffers.Decision.Show)
    }

    @Test fun threeIgnoredInARowOnlyWaveForTheDay() {
        val st = OliOffers.State()
        repeat(3) { OliOffers.ignored(st) }
        st.day = day
        assertTrue(decide(st) is OliOffers.Decision.Wave)
        assertTrue(decide(st, today = "2026-12-18") is OliOffers.Decision.Show)
    }

    @Test fun countersSurviveSaving() {
        val ctx = org.robolectric.RuntimeEnvironment.getApplication()
        val st = OliOffers.State(day = day, shown = 2, ignoredStreak = 1)
        OliOffers.dismissed(st, o(OliOffers.Kind.FIRST), later)
        st.seen.add("class:WIX1003:1")
        OliOffers.save(ctx, st)
        val back = OliOffers.load(ctx)
        assertEquals(2, back.shown); assertEquals(0, back.ignoredStreak)
        assertEquals(1, back.dismissed[OliOffers.Kind.FIRST]); assertTrue("class:WIX1003:1" in back.seen)
    }
}
