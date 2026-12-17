package my.spectrum.notify

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

/** The AI reply reader and the calendar repeat rule: both pure, no phone needed. */
class AiCalendarTest {
    @Test fun readsToolCalls() {
        val m = org.json.JSONObject("{\"role\":\"assistant\",\"tool_calls\":[{\"id\":\"c1\",\"type\":\"function\",\"function\":{\"name\":\"next_class\",\"arguments\":\"{}\"}},{\"id\":\"c2\",\"function\":{}}]}")
        val calls = Ai.toolCalls(m)
        assertEquals(1, calls.size)
        assertEquals("c1", calls[0].id)
        assertEquals("next_class", calls[0].name)
    }
    @Test fun plainAnswerHasNoToolCalls() = assertTrue(Ai.toolCalls(org.json.JSONObject("{\"content\":\"hi\"}")).isEmpty())
    @Test fun redirectsAndErrorsAreReportedNotFollowed() {
        assertNull(Ai.statusProblem(200))
        assertEquals("The provider answered 302", Ai.statusProblem(302))
        assertEquals("The provider answered 401", Ai.statusProblem(401))
        // the provider's own reason goes with the code (Google's list form and OpenAI's object form)
        assertEquals("API key not valid. Please pass a valid API key.",
            Ai.errorMessage("""[{"error":{"code":400,"message":"API key not valid. Please pass a valid API key.","status":"INVALID_ARGUMENT"}}]"""))
        assertEquals("Incorrect API key provided", Ai.errorMessage("""{"error":{"message":"Incorrect API key provided","type":"invalid_request_error"}}"""))
        assertEquals("", Ai.errorMessage("<html>Unauthorized</html>"))
    }
    @Test fun nullContentIsNoAnswer() {
        assertEquals("", Ai.answerText(org.json.JSONObject("{\"role\":\"assistant\",\"content\":null,\"refusal\":\"no\"}")))
        assertEquals("hi", Ai.answerText(org.json.JSONObject("{\"content\":\" hi \"}")))
        val c = Ai.toolCalls(org.json.JSONObject("{\"tool_calls\":[{\"id\":null,\"function\":{\"name\":\"next_class\",\"arguments\":null}}]}"))
        assertEquals("", c[0].args)
        assertEquals("", c[0].id)
    }
    @Test fun savedKeyIsNotSentToAnotherHost() {
        val openai = "https://api.openai.com/v1"
        assertTrue(Ai.keyNeedsReentry(openai, "https://openrouter.ai/api/v1", "", "sk-old"))
        assertTrue(Ai.keyNeedsReentry(openai, "https://api.openai.com.evil.example/v1", " ", "sk-old"))
        assertFalse(Ai.keyNeedsReentry(openai, "https://API.openai.com/v1/", "", "sk-old"))   // same host
        assertFalse(Ai.keyNeedsReentry(openai, "https://openrouter.ai/api/v1", "sk-new", "sk-old"))   // a new key typed
        assertFalse(Ai.keyNeedsReentry(openai, "https://openrouter.ai/api/v1", "", ""))   // nothing saved
    }
    @Test fun onlyHttpsEndpoints() {
        assertTrue(Ai.httpsOnly("https://api.openai.com/v1"))
        assertFalse(Ai.httpsOnly("http://api.openai.com/v1"))
    }

    private fun ev(repeat: String, allDay: Boolean = false, end: LocalDate? = null) =
        Events.Event(1, "x", "", LocalDate.of(2026, 12, 7), 600, 690, repeat, listOf(30), allDay, -1, end)

    @Test fun weeklyRule() = assertEquals("FREQ=WEEKLY", CalendarSync.rrule(ev(Events.REPEAT_WEEKLY)))
    @Test fun oneOffHasNoRule() = assertNull(CalendarSync.rrule(ev(Events.REPEAT_NONE)))
    @Test fun timedDurationIsInSeconds() = assertEquals("PT5400S", CalendarSync.duration(ev(Events.REPEAT_WEEKLY)))
    @Test fun allDayDurationIsInDays() = assertEquals("P3D", CalendarSync.duration(ev(Events.REPEAT_WEEKLY, true, LocalDate.of(2026, 12, 9))))
    @Test fun allDayAlertCountsFromMidnight() {
        val e = ev(Events.REPEAT_NONE, true)
        assertEquals(1440 - 540, CalendarSync.alertMinutes(e, 1440))
        assertEquals(0, CalendarSync.alertMinutes(e, 0))
    }
}
