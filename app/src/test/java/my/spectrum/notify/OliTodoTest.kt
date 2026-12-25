package my.spectrum.notify

import android.app.Activity
import android.content.DialogInterface
import android.os.Looper
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.robolectric.Robolectric
import org.robolectric.Shadows.shadowOf
import org.robolectric.shadows.ShadowAlertDialog
import java.io.File

/** Oli and the to-do list: your own items change at once with Undo, a deadline only after a tap and a Yes. */
class OliTodoTest : AppFixture() {
    private val now get() = System.currentTimeMillis() / 1000
    private val screen by lazy { Robolectric.buildActivity(Activity::class.java).setup().get() }

    // none of this needs the model: asked for it, Oli would only say sorry
    @Before fun noModel() { OliChat.history.clear(); Assistant.classifyForTest = { error("the model was asked") } }
    @After fun modelBack() { Assistant.classifyForTest = null }

    private fun ask(q: String) = Assistant.answer(ctx, q)
    private fun items() = Todo.all(ctx)

    private fun deadline(id: Long, name: String, course: String, inSeconds: Long) =
        JSONObject().put("id", id).put("name", name).put("timesort", now + inSeconds).put("course", JSONObject().put("shortname", course))

    private fun deadlines(vararg d: JSONObject) {
        File(ctx.filesDir, "state.json").writeText(JSONObject().put("deadlines", JSONArray(d.toList())).toString())
        DataStamp.resetForTest()
    }

    private fun done(d: JSONObject) = Checker.isTaskDone(ctx, d.getString("name"), d.getLong("id"), d.getLong("timesort"))

    private fun tap(a: Assistant.Action) {
        a.run(screen)
        shadowOf(Looper.getMainLooper()).idle()
    }

    private fun yes() {
        ShadowAlertDialog.getLatestAlertDialog().getButton(DialogInterface.BUTTON_POSITIVE).performClick()
        shadowOf(Looper.getMainLooper()).idle()
    }

    @Test fun addingChangesTheListAtOnceAndUndoTakesItBack() {
        val r = ask("add buy calculator to my list")
        assertEquals("Added \"buy calculator\" to your list.", r.text)
        assertEquals(listOf("buy calculator"), items().map { it.text })
        tap(r.actions.single())
        assertTrue(items().isEmpty())
    }

    @Test fun anItemWordedLikeAnotherQuestionStillGoesOnTheList() {
        ask("add buy an umbrella to my list")
        assertEquals(listOf("buy an umbrella"), items().map { it.text })
    }

    @Test fun whatsLeftShowsWorkDueWithinADayAndYourOwnItems() {
        val soon = deadline(1, "Lab report", "WIA1002", 3 * 3600)
        val ticked = deadline(2, "Old quiz", "WIA1002", 4 * 3600)
        deadlines(soon, ticked, deadline(3, "Essay", "GIG1012", 3 * 86400))
        Checker.setTaskDone(ctx, "Old quiz", true, 2, ticked.getLong("timesort"))
        Todo.add(ctx, "buy calculator")
        Todo.tick(ctx, Todo.add(ctx, "pay fees")!!.id)
        val text = ask("what's left today?").text
        assertTrue(text, text.startsWith("2 things to do:"))
        // "today 17:00" or "tomorrow 04:29", never a date to work out
        assertTrue(text, Regex("""Lab report \(\w+\), due (today|tomorrow) \d\d:\d\d""").containsMatchIn(text))
        assertTrue(text, "Lab report" in text && "buy calculator" in text)
        assertFalse(text, "Old quiz" in text || "pay fees" in text || "Essay" in text)
    }

    @Test fun howManyClassesLeftIsStillAboutClasses() {
        Todo.add(ctx, "buy calculator")
        Assistant.classifyForTest = { Assistant.Parsed("next_class", 1f, emptyMap()) }
        val r = ask("how many classes left today")
        assertTrue(r.text, "class" in r.text)
        assertFalse(r.text, "calculator" in r.text)
    }

    @Test fun doneWithYourOwnItemTicksItAtOnceWithUndo() {
        Todo.add(ctx, "lab report")
        val r = ask("done with the lab report")
        assertEquals("Ticked off \"lab report\".", r.text)
        assertTrue(items().single().ticked != null)
        assertEquals("\"lab report\" is already ticked off.", ask("done with the lab report").text)
        tap(r.actions.single())
        assertNull(items().single().ticked)
    }

    @Test fun aDeadlineIsTickedOnlyAfterAYes() {
        val d = deadline(1, "Lab report", "WIA1002", 3 * 86400)
        deadlines(d)
        val r = ask("done with the lab report")
        assertFalse(done(d))
        tap(r.actions.single())
        yes()
        assertTrue(done(d))
    }

    @Test fun twoTasksWithTheSameNameAreAskedAndOnlyTheChosenOneTicked() {
        val a = deadline(1, "Quiz 1", "WIA1002", 86400 * 2)
        val b = deadline(2, "Quiz 1", "GIG1012", 86400 * 3)
        deadlines(a, b)
        val r = ask("mark quiz 1 as done")
        assertTrue(r.text, r.text.startsWith("Which one"))
        assertEquals(2, r.actions.size)
        assertTrue(r.actions[1].label, "GIG1012" in r.actions[1].label)
        tap(r.actions[1])
        yes()
        assertFalse(done(a))
        assertTrue(done(b))
    }

    @Test fun yourItemAndADeadlineThatBothMatchAreAsked() {
        deadlines(deadline(1, "Lab report", "WIA1002", 86400))
        Todo.add(ctx, "print lab report")
        val r = ask("tick off lab report")
        assertEquals(2, r.actions.size)
        assertNull(items().single().ticked)
        tap(r.actions.single { "print" in it.label })
        assertTrue(items().single().ticked != null)
    }

    @Test fun somethingNotOnTheListIsLeftToTheOtherAnswers() {
        Todo.add(ctx, "buy calculator")
        Assistant.classifyForTest = { Assistant.Parsed("help", 1f, emptyMap()) }
        val r = ask("done with the laundry")
        assertTrue(r.text, r.text.startsWith("I'm Oli."))
        assertNull(items().single().ticked)
    }

    @Test fun noReminderIsOfferedForATickedTask() {
        val d = deadline(1, "Lab report", "WIA1002", 3 * 3600)
        deadlines(d)
        fun offered() = OliOffers.candidates(ctx).any { it.kind == OliOffers.Kind.DUE_SOON }
        assertTrue(offered())
        Checker.setTaskDone(ctx, "Lab report", true, 1, d.getLong("timesort"))
        assertFalse(offered())
    }

    @Test fun theAiReadsTheListButOnlyProposesChanges() {
        val add = AiTools.call(ctx, "add_todo", """{"text":"buy calculator"}""").proposal!!
        assertTrue(items().isEmpty())
        tap(add.actions.single())
        yes()
        assertEquals(listOf("buy calculator"), items().map { it.text })
        assertTrue("buy calculator" in AiTools.call(ctx, "list_todo", "{}").text)
        val tick = AiTools.call(ctx, "tick_todo", """{"text":"calculator"}""").proposal!!
        assertNull(items().single().ticked)
        tap(tick.actions.single())
        yes()
        assertTrue(items().single().ticked != null)
        assertTrue(AiTools.call(ctx, "tick_todo", """{"text":"calculator"}""").text.startsWith("error:"))
    }
}
