package my.spectrum.notify

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Ticket SN-WFWLJ (#45): "set me an reminder tomorrow 830am …" was answered with tomorrow's classes. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
class OliReminderTest {
    private val asked = "set me an reminder tomorrow 830am to submit the tutorial 6b"
    private val retyped = "set me a reminder tomorrow 8.30am to submit the tutorial 6b"

    private fun time(q: String) = Assistant.minutes(Assistant.CLOCK.find(q)?.value)

    @Test fun theTicketSentenceIsAReminder() = assertTrue(Assistant.REMIND.containsMatchIn(asked))
    @Test fun theRetypedSentenceIsAReminder() = assertTrue(Assistant.REMIND.containsMatchIn(retyped))
    @Test fun theTicketTimeIs830() = assertEquals(8 * 60 + 30, time(asked))
    @Test fun theRetypedTimeIs830() = assertEquals(8 * 60 + 30, time(retyped))
    @Test fun theTicketDayIsTomorrow() = assertEquals("tomorrow", ReminderRules.dayWord(asked))
    @Test fun theTicketTaskIsTheTutorial() = assertEquals("submit the tutorial 6b", Assistant.reminderTask(asked))

    @Test fun otherWaysToAskForAReminder() = listOf(
        "set reminder for 9am to call mum", "create a reminder to pay the fees friday", "make a reminder at 5pm",
        "reminder to bring my laptop", "reminder at 7pm: gym", "add a reminder tomorrow 10am", "remind me to print notes",
    ).forEach { assertTrue(it, Assistant.REMIND.containsMatchIn(it)) }

    @Test fun questionsAboutRemindersAreNotNewOnes() = listOf(
        "what are my reminders", "show my reminders this week", "what classes do I have tomorrow",
    ).forEach { assertFalse(it, Assistant.REMIND.containsMatchIn(it)) }

    @Test fun clockWithoutColon() {
        assertEquals(8 * 60 + 30, Assistant.minutes("830am"))
        assertEquals(8 * 60 + 30, Assistant.minutes("0830"))
        assertEquals(8 * 60 + 30, Assistant.minutes("8.30am"))
        assertEquals(20 * 60 + 30, Assistant.minutes("830pm"))
        assertEquals(14 * 60 + 30, Assistant.minutes("1430h"))
        assertEquals(12 * 60 + 30, Assistant.minutes("1230pm"))
        assertEquals(9 * 60, Assistant.minutes("9am"))
    }

    @Test fun a24HourTimeIsFound() = assertEquals(8 * 60 + 30, time("remind me at 0830 to submit"))
    @Test fun aYearIsNotATime() = assertEquals(null, Assistant.CLOCK.find("remind me on 14 nov 2026 about dev fest")?.value)
    @Test fun aTutorialNumberIsNotATime() = assertEquals(null, Assistant.CLOCK.find("submit the tutorial 6b")?.value)

    // D8: Oli's "in" times round like Home
    @Test fun inTimesRoundLikeHome() {
        assertEquals("in about 3 h", Assistant.untilText(2 * 3600 + 59 * 60))
        assertEquals("in 12 min", Assistant.untilText(12 * 60))
        assertEquals("in about 1 h", Assistant.untilText(80 * 60))
    }
}
