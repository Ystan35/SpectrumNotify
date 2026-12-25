package my.spectrum.notify

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.time.LocalDate

/**
 * User reports, run through Oli with what the model answered for them (checked offline with tools/assistant):
 * SN-WHMDY (#54) a trip from a place to itself, SN-WFWLJ (#45) "6b" dropped from the reminder.
 */
class OliTicketsTest : AppFixture() {
    private fun answer(q: String, p: Assistant.Parsed): Assistant.Reply {
        Assistant.classifyForTest = { p }
        return Assistant.answer(ctx, q)
    }
    @Before fun morning() { Assistant.nowForTest = LocalDate.now(zone()).atTime(10, 0).atZone(zone()) }
    @After fun noModel() { Assistant.classifyForTest = null; Assistant.nowForTest = null }

    private val pasted = "I don't know a place called \"usm\" on the shuttle map. Open the planner to search for it, or add it as your own place."

    @Test fun olisOwnAnswerPastedBackIsExplainedNotPlanned() {
        Shuttle.setEnabled(ctx, true)
        // the model's slots for the pasted sentence
        val r = answer(pasted, Assistant.Parsed("route", 1f, linkedMapOf("TO" to "place map open the planner search", "FROM" to "usm on the")))
        assertFalse(r.text, r.text.startsWith("Shuttle from"))
        assertTrue(r.text, "\"usm\" isn't a stop or building" in r.text)
    }

    @Test fun littleWordsAreNotAPlace() {
        assertNull(Assistant.place(ctx, "usm on the"))
        assertNull(Assistant.place(ctx, "place map open the planner search"))
        // real places still found
        assertEquals("UMC", Assistant.place(ctx, "um central")?.id)
        assertNotNull(Assistant.place(ctx, "kk12"))
    }

    @Test fun noTripFromAPlaceToItself() {
        Shuttle.setEnabled(ctx, true)
        val r = answer("bus from um central to um central", Assistant.Parsed("route", 1f, mapOf("FROM" to "um central", "TO" to "um central")))
        assertTrue(r.text, r.text.startsWith("That starts and ends at UM Central"))
    }

    @Test fun theNumberAfterTheTaskIsKept() {
        val r = answer("set me an reminder tomorrow 830am to submit the tutorial 6b",
            Assistant.Parsed("add_reminder", 1f, mapOf("DATE" to "tomorrow", "TASK" to "submit the tutorial")))
        assertEquals(r.text, "Submit the tutorial 6b", r.confirm?.title)
        assertEquals(8 * 60 + 30, r.confirm?.startTime)
        // a time right after the task is not part of it
        val t = answer("remind me to call mum 9 pm tomorrow", Assistant.Parsed("add_reminder", 1f, mapOf("DATE" to "tomorrow", "TASK" to "call mum")))
        assertEquals(t.text, "Call mum", t.confirm?.title)
        val u = answer("remind me to submit lab 3 tomorrow at 9am", Assistant.Parsed("add_reminder", 1f, mapOf("DATE" to "tomorrow", "TIME" to "9am", "TASK" to "submit lab")))
        assertEquals(u.text, "Submit lab 3", u.confirm?.title)
    }

    @Test fun busToMyNextClassPlansATrip() {
        Shuttle.setEnabled(ctx, true)
        // SN-XXY6F: the card's "Bus to my next class" chip got the class's time and room, no bus
        val r = answer("Bus to my next class", Assistant.Parsed("next_class", 1f, emptyMap()))
        assertTrue(r.text, "no class to plan a bus to" in r.text)
        assertTrue(Assistant.TRAVEL.containsMatchIn("how do i get to my next class") && Assistant.TRAVEL.containsMatchIn("walk to my next lecture"))
        assertFalse(Assistant.TRAVEL.containsMatchIn("where is my next class") || Assistant.TRAVEL.containsMatchIn("when is my next class"))
    }

    @Test fun littleWordsAloneAreNoDestination() {
        // SN-9VHQP: the chip "From Tun Ahmad Zaidi RC to my" planned a trip to Bangunan Peperiksaan
        assertNull(Assistant.place(ctx, "my"))
        assertNull(Assistant.place(ctx, "to my"))
        assertNotNull(Assistant.place(ctx, "kk12"))
    }

    @Test fun aFollowUpWithoutAnAiAnswerStaysWithOli() {
        // SN-XKP4M: "sure" after an AI answer goes back to the AI; with no AI answer (or no key) Oli answers as before
        OliChat.history.clear()
        val r = answer("sure", Assistant.Parsed("other", 1f, emptyMap()))
        assertFalse(r.source.startsWith("AI answer"))
    }
}
