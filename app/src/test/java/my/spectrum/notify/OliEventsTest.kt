package my.spectrum.notify

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.time.DayOfWeek
import java.time.LocalDate

/** Oli and your own events: weekly, all-day and alert times when adding; delete and edit, always with a Yes and Undo. */
class OliEventsTest : AppFixture() {
    private fun answer(q: String, p: Assistant.Parsed = Assistant.Parsed("other", 1f, emptyMap())): Assistant.Reply {
        Assistant.classifyForTest = { p }
        return Assistant.answer(ctx, q)
    }
    @Before fun morning() { Assistant.nowForTest = LocalDate.now(zone()).atTime(10, 0).atZone(zone()) }
    @After fun noModel() { Assistant.classifyForTest = null; Assistant.nowForTest = null }

    private val tomorrow = LocalDate.now(zone()).plusDays(1)
    private fun callMom() = Events.Event(Events.newId(), "Call mom", "", tomorrow, 17 * 60, 17 * 60 + 30, Events.REPEAT_NONE, listOf(0))
        .also { Events.save(ctx, it) }

    @Test fun alertTimes() {
        assertEquals(30, ReminderRules.offsetMinutes("remind me 30 min before"))
        assertEquals(30, ReminderRules.offsetMinutes("half an hour before"))
        assertEquals(15, ReminderRules.offsetMinutes("15 minutes before"))
        assertEquals(7 * 24 * 60, ReminderRules.offsetMinutes("a week before"))
        assertEquals(2 * 24 * 60, ReminderRules.offsetMinutes("2 days before"))
        assertEquals(60, ReminderRules.offsetMinutes("1 hour earlier"))
    }

    @Test fun weeklyWords() {
        assertEquals("monday", ReminderRules.weekly("remind me every monday at 9am to go gym"))
        assertEquals("monday", ReminderRules.weekly("ingatkan setiap isnin 9am"))
        assertEquals(ReminderRules.WEEK, ReminderRules.weekly("remind me weekly to water the plants at 8pm"))
        assertEquals(null, ReminderRules.weekly("remind me tomorrow at 9am"))
    }

    @Test fun everyMondayIsWeeklyOnAMonday() {
        val r = answer("remind me every monday at 9am to go gym", Assistant.Parsed("add_reminder", 1f, mapOf("TASK" to "go gym", "TIME" to "9am")))
        val e = r.confirm
        assertNotNull(r.text, e)
        assertEquals(Events.REPEAT_WEEKLY, e!!.repeat)
        assertEquals(DayOfWeek.MONDAY, e.date.dayOfWeek)
        assertEquals("Go gym", e.title)
        assertTrue(r.text, "Every Monday" in r.text)
    }

    @Test fun allDayEvent() {
        val r = answer("remind me friday all day to submit the form", Assistant.Parsed("add_reminder", 1f, mapOf("TASK" to "submit the form", "DATE" to "friday")))
        val e = r.confirm
        assertNotNull(r.text, e)
        assertTrue(e!!.allDay)
        assertEquals(DayOfWeek.FRIDAY, e.date.dayOfWeek)
        assertEquals("Submit the form", e.title)
        assertTrue(r.text, "09:00 that day" in r.text)
    }

    @Test fun deleteAsksFirst() {
        callMom()
        val r = answer("delete call mom")
        assertTrue(r.text, r.text.startsWith("Delete this event?\nCall mom"))
        assertEquals(listOf("Delete", "Open Timetable"), r.actions.map { it.label })
        assertEquals(1, Events.all(ctx).size)   // nothing gone until the Yes
    }

    @Test fun deleteWithAnEventWordButNoMatch() {
        callMom()
        val r = answer("delete the dentist reminder")
        assertTrue(r.text, r.text.startsWith("I can't find an event called \"dentist\""))
    }

    @Test fun otherChangesAreLeftAlone() {
        callMom()
        assertFalse(answer("change language").text.startsWith("I can't find"))
    }

    @Test fun moveToAnotherTime() {
        callMom()
        val r = answer("move call mom to 6pm")
        assertTrue(r.text, r.text.startsWith("Change this event?\nCall mom"))
        assertTrue(r.text, "at 17:00 → " in r.text && "at 18:00" in r.text)
        assertEquals(listOf("Change"), r.actions.map { it.label })
    }

    @Test fun renameAndAlert() {
        callMom()
        assertTrue(answer("rename call mom to call dad").text.contains("\"Call mom\" → \"Call dad\""))
        val a = answer("change call mom reminder to 1 hour before")
        assertTrue(a.text, "Reminder: 1 hour before" in a.text)
    }

    @Test fun editedEventKeepsLengthAndMovesDay() {
        val e = Events.Event(1, "Lab", "", LocalDate.of(2026, 12, 18), 14 * 60, 16 * 60, Events.REPEAT_NONE, listOf(0))
        val t = Assistant.editedEvent(e, "8pm", rename = false)!!
        assertEquals(20 * 60, t.startTime); assertEquals(22 * 60, t.endTime)
        val d = Assistant.editedEvent(e, "monday 9am", rename = false, today = LocalDate.of(2026, 12, 17))!!
        assertEquals(LocalDate.of(2026, 12, 21), d.date); assertEquals(9 * 60, d.startTime)
        assertEquals(null, Assistant.editedEvent(e, "something else", rename = false))
    }

    // ---- 0.47.1: "add an event" (SN-JKRX3, SN-UQ43P), asking what's missing, place, clash, "it"

    private fun ev(q: String) = answer(q, Assistant.Parsed("class_where", 1f, mapOf("DATE" to "tomorrow")))

    @Test fun theTicketSentenceAddsAnEventWithItsPlace() {
        val r = ev("add an event for tomorrow. Fop hackathon presentation, 8am, fsktm block b dk1")
        val e = r.confirm
        assertNotNull(r.text, e)
        assertEquals("Fop hackathon presentation", e!!.title)
        assertEquals(8 * 60, e.startTime)
        assertEquals(LocalDate.now(zone()).plusDays(1), e.date)
        assertEquals("fsktm block b dk1", e.place)
        assertEquals("Add event", r.confirmLabel)
        assertTrue(r.text, "Place: fsktm block b dk1" in r.text)
    }

    @Test fun noNameNoTimeAsksAndTheAnswersJoinIn() {
        OliChat.history.clear(); OliChat.eventDraft = null
        val r = ev("Add an event for tomorrow")
        assertTrue(r.text, r.text.startsWith("What's the event called, and what time"))
        assertEquals(listOf("8am", "10am", "2pm", "All day"), r.suggestions)
        OliChat.answered("Add an event for tomorrow", r)
        val q2 = OliChat.withContext("8am")
        val r2 = ev(q2)
        assertTrue(r2.text, r2.text.startsWith("What's the event called?"))
        OliChat.answered(q2, r2)
        val r3 = ev(OliChat.withContext("FOP hackathon"))
        assertEquals("FOP hackathon", r3.confirm?.title)
        assertEquals(8 * 60, r3.confirm?.startTime)
        // a new question is not read as the answer
        OliChat.answered("x", r2)
        assertEquals("when is my next class?", OliChat.withContext("when is my next class?"))
        OliChat.eventDraft = null
    }

    @Test fun afterMidnightTomorrowIsAskedBack() {
        val today = LocalDate.now(zone())
        Assistant.nowForTest = today.atTime(1, 24).atZone(zone())
        val r = ev("create a meeting called project sync tomorrow 3pm at fsktm")
        assertTrue(r.text, r.text.startsWith("It is past midnight. Which day do you mean"))
        assertEquals(null, r.confirm)
        assertEquals(2, r.suggestions.size)
    }

    @Test fun oneClauseWithAtPlace() {
        val e = ev("create a meeting called project sync tomorrow 3pm at fsktm").confirm
        assertEquals("Project sync", e?.title)
        assertEquals("fsktm", e?.place)
    }

    @Test fun eventWordsThatAreNotAdding() {
        assertFalse(Assistant.REMIND.containsMatchIn("any new events this week?"))
        assertTrue(Assistant.REMIND.containsMatchIn("can you add an event tomorrow"))
        assertTrue(Assistant.REMIND.containsMatchIn("tambah acara esok 8pagi"))
    }

    @Test fun itMeansTheLastEvent() {
        val e = callMom()
        OliChat.lastEvent = e.id
        val r = answer("move it to 7pm")
        assertTrue(r.text, r.text.startsWith("Change this event?\nCall mom"))
        assertTrue(answer("delete it").text.startsWith("Delete this event?\nCall mom"))
        OliChat.lastEvent = null
    }

    @Test fun whereIsItUsesThePlace() {
        val e = Events.Event(Events.newId(), "Hackathon", "", tomorrow, 8 * 60, 9 * 60, Events.REPEAT_NONE, listOf(0), place = "FSKTM block B")
        Events.save(ctx, e)
        OliChat.lastEvent = e.id
        val r = answer("where is it?")
        assertTrue(r.text, r.text.startsWith("Hackathon is at FSKTM block B."))
        OliChat.lastEvent = null
    }

    @Test fun placeKeptWhenSaved() {
        val e = Events.Event(Events.newId(), "Lab", "", tomorrow, 8 * 60, 9 * 60, Events.REPEAT_NONE, listOf(0), place = "DK1")
        Events.save(ctx, e)
        assertEquals("DK1", Events.all(ctx).first { it.id == e.id }.place)
    }
}
