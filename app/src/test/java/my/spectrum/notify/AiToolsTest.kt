package my.spectrum.notify

import android.content.Context
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

/** The AI function registry: schemas, bad input, and that write tools only propose. */
class AiToolsTest {
    // WRITE tools used here never touch the context; a real use of it (saving, reading prefs) would fail the test
    private val ctx: Context = Class.forName("sun.misc.Unsafe").let { u ->
        val inst = u.getDeclaredField("theUnsafe").also { it.isAccessible = true }.get(null)
        u.getMethod("allocateInstance", Class::class.java).invoke(inst, android.content.ContextWrapper::class.java) as Context
    }

    private fun run(name: String, json: String) = AiTools.find(name)!!.handler(ctx, JSONObject(json))
    private val tomorrow get() = LocalDate.now(zone()).plusDays(1)

    @Test fun everyToolHasAValidSchema() {
        assertTrue(AiTools.tools.size >= 10)
        for (t in AiTools.tools) {
            assertTrue(t.name, Regex("^[a-z_]{1,64}$").matches(t.name))
            assertTrue(t.name, t.description.isNotBlank())
            assertEquals("object", t.params.getString("type"))
            val props = t.params.getJSONObject("properties")
            for (i in 0 until t.params.getJSONArray("required").length()) assertTrue(props.has(t.params.getJSONArray("required").getString(i)))
            for (k in props.keys()) {
                assertTrue("$k of ${t.name}", props.getJSONObject(k).getString("type") in listOf("string", "integer", "boolean", "array"))
                assertTrue(props.getJSONObject(k).getString("description").isNotBlank())
            }
        }
        assertEquals(AiTools.tools.size, AiTools.tools.map { it.name }.toSet().size)
        assertEquals(AiTools.tools.size, AiTools.toolsJson().length())
    }

    @Test fun dangerousFunctionsAreNotOffered() {
        val names = AiTools.tools.map { it.name }
        assertTrue(names.none { Regex("delete|remove|token|key|login|setting|refresh|moodle", RegexOption.IGNORE_CASE).containsMatchIn(it) })
        assertEquals(setOf("create_reminder", "set_alarm", "add_to_phone_calendar", "mark_task_done", "add_todo", "tick_todo"), AiTools.tools.filter { it.write }.map { it.name }.toSet())
    }

    @Test fun createReminderOnlyProposes() {
        val r = run("create_reminder", """{"title":"submit lab","date":"$tomorrow","start":"21:00","remindersMin":[0,30]}""")
        val e = r.proposal!!.confirm!!
        assertEquals("Submit lab", e.title)
        assertEquals(listOf(0, 30), e.reminders)
        assertEquals(21 * 60, e.startTime)
        assertEquals(21 * 60 + 30, e.endTime)
        assertNull(e.calendarId)
    }

    @Test fun lastMinuteOfTheDayStillWorksWithoutAnEnd() {
        val e = run("create_reminder", """{"title":"x","date":"$tomorrow","start":"23:59"}""").proposal!!.confirm!!
        assertEquals(24 * 60 - 1, e.endTime)
    }

    @Test fun onlyOneReminderPerAnswer() {
        val first = run("create_reminder", """{"title":"a","date":"$tomorrow","start":"09:00"}""").proposal!!
        val second = AiTools.call(ctx, "create_reminder", """{"title":"b","date":"$tomorrow","start":"10:00"}""", listOf(first))
        assertTrue(second.text.contains("only one reminder"))
        assertNull(second.proposal)
        // an alarm next to a reminder is fine
        assertNotNull(AiTools.call(ctx, "set_alarm", """{"time":"07:00"}""", listOf(first)).proposal)
    }

    @Test fun setAlarmOnlyProposesAButton() {
        val r = run("set_alarm", """{"time":"07:30","label":"Wake up"}""")
        assertEquals(1, r.proposal!!.actions.size)
        assertNull(r.proposal!!.confirm)
    }

    @Test fun badInputIsAnErrorNotAProposal() {
        val bad = listOf(
            "create_reminder" to """{"date":"$tomorrow","start":"09:00"}""",
            "create_reminder" to """{"title":"x","date":"tomorrow","start":"09:00"}""",
            "create_reminder" to """{"title":"x","date":"$tomorrow","start":"25:00"}""",
            "create_reminder" to """{"title":"x","date":"$tomorrow","start":"10:00","end":"09:00"}""",
            "create_reminder" to """{"title":"x","date":"$tomorrow","start":"10:00","repeat":"daily"}""",
            "create_reminder" to """{"title":"x","date":"$tomorrow","start":"10:00","remindersMin":[-5]}""",
            "create_reminder" to """{"title":"x","date":"2020-01-01","start":"10:00"}""",
            "set_alarm" to """{"time":"7am"}""",
            "set_alarm" to """{}""",
            "add_todo" to """{}""",
            "add_todo" to """{"text":"   "}""",
        )
        for ((n, a) in bad) {
            val r = run(n, a)
            assertTrue("$n $a", r.text.startsWith("error:"))
            assertNull("$n $a", r.proposal)
        }
    }

    @Test fun argumentParsing() {
        assertNotNull(AiTools.parseArgs(""))
        assertNotNull(AiTools.parseArgs("{\"a\":1}"))
        assertNull(AiTools.parseArgs("not json"))
        assertNull(AiTools.parseArgs("[1,2]"))
    }

    @Test fun nullArgumentsCountAsLeftOut() {
        // Android's org.json reads a JSON null as the text "null": a course called "null", an end time "null"
        val a = AiTools.parseArgs("""{"course":null,"end":null,"title":"x"}""")!!
        assertTrue(!a.has("course") && !a.has("end"))
        val e = AiTools.call(ctx, "create_reminder", """{"title":"x","date":"$tomorrow","start":"09:00","end":null,"note":null,"repeat":null,"remindersMin":null}""")
            .proposal!!.confirm!!
        assertEquals(9 * 60 + 30, e.endTime)
        assertEquals(Events.REPEAT_NONE, e.repeat)
        assertEquals(listOf(0), e.reminders)
        assertEquals("Added by the assistant", e.note)
    }

    @Test fun unknownToolOrBrokenArgsGiveTheModelAnError() {
        assertTrue(AiTools.call(ctx, "format_phone", "{}").text.startsWith("error:"))
        assertTrue(AiTools.call(ctx, "set_alarm", "oops").text.startsWith("error:"))
    }
}
