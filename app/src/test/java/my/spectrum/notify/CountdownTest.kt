package my.spectrum.notify

import org.junit.Assert.assertEquals
import org.junit.Test

/** The course page's Next class countdown (R3) and the running-class wording (B3). */
class CountdownTest {
    private val start = 1_800_000_000L
    private val end = start + 2 * 3600

    // B3: 41 minutes into a 2-hour class it said "in under a minute"
    @Test fun runningClassSaysNowAndWhenItEnds() = assertEquals("Now · ends in 1h\u00a019m", nextClassCountdown(start, end, start + 41 * 60))
    @Test fun upcomingClassCountsDown() = assertEquals("Starts in 2h\u00a015m", nextClassCountdown(start, end, start - (2 * 3600 + 15 * 60)))
    @Test fun soonClassInMinutes() = assertEquals("Starts in 12\u00a0min", nextClassCountdown(start, end, start - 12 * 60))
    @Test fun atTheStartItIsNow() = assertEquals("Now · ends in 2h", nextClassCountdown(start, end, start))
}
