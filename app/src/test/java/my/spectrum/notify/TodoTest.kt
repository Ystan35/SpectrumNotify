package my.spectrum.notify

import android.content.Context
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.time.LocalDate
import java.time.LocalDateTime

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
class TodoTest {
    private val ctx: Context get() = RuntimeEnvironment.getApplication()
    private val monday: LocalDate = LocalDate.of(2026, 3, 2)

    private fun at(d: LocalDate, hour: Int, minute: Int, second: Int = 0) =
        LocalDateTime.of(d.year, d.month, d.dayOfMonth, hour, minute, second).atZone(zone()).toEpochSecond()

    private fun names(d: LocalDate) = Todo.today(Todo.all(ctx), d).map { it.text }

    private fun add(text: String, d: LocalDate = monday) = Todo.add(ctx, text, d)!!

    @Test fun unfinishedItemsCarryOverToLaterDays() {
        add("buy calculator")
        add("print notes", monday.plusDays(1))
        assertEquals(listOf("buy calculator", "print notes"), names(monday.plusDays(9)))
        assertEquals(monday, Todo.all(ctx).first().added)
    }

    @Test fun tickedItemStaysForItsDayAndGoesAtMidnight() {
        Todo.tick(ctx, add("lab report").id, at(monday, 23, 59, 59))
        Todo.tick(ctx, add("pay fees").id, at(monday.plusDays(1), 0, 0))
        assertEquals(listOf("lab report"), names(monday))
        assertEquals(listOf("pay fees"), names(monday.plusDays(1)))
        assertEquals(emptyList<String>(), names(monday.plusDays(2)))
    }

    @Test fun untickBringsTheItemBack() {
        val id = add("lab report").id
        Todo.tick(ctx, id, at(monday, 10, 0))
        Todo.untick(ctx, id)
        assertNull(Todo.all(ctx).single().ticked)
        assertEquals(listOf("lab report"), names(monday.plusDays(1)))
    }

    @Test fun tickingAgainKeepsTheFirstTime() {
        val id = add("lab report").id
        Todo.tick(ctx, id, at(monday, 10, 0))
        Todo.tick(ctx, id, at(monday.plusDays(1), 10, 0))
        assertEquals(at(monday, 10, 0), Todo.all(ctx).single().ticked)
    }

    @Test fun removeTakesOnlyThatItem() {
        val first = add("same words")
        val second = add("same words")
        Todo.remove(ctx, first.id)
        assertEquals(listOf(second), Todo.all(ctx))
    }

    @Test fun blankTextIsNotAdded() {
        assertNull(Todo.add(ctx, "  \n\t ", monday))
        assertEquals(emptyList<Todo.Item>(), Todo.all(ctx))
    }

    @Test fun textIsTidiedAndCutToTheLimit() {
        assertEquals("buy a calculator", add("  buy\n a   calculator ").text)
        assertEquals("a".repeat(Todo.MAX_TEXT), add("a".repeat(Todo.MAX_TEXT)).text)
        assertEquals("a".repeat(Todo.MAX_TEXT - 1) + "…", add("a".repeat(5000)).text)
        // an emoji across the cut is dropped whole, never left as half a character
        assertEquals("a".repeat(Todo.MAX_TEXT - 2) + "…", add("a".repeat(Todo.MAX_TEXT - 2) + "😀".repeat(3)).text)
    }

    @Test fun addingDropsItemsTickedOnEarlierDays() {
        Todo.tick(ctx, add("old and done").id, at(monday, 9, 0))
        add("old and open")
        add("new", monday.plusDays(1))
        assertEquals(listOf("old and open", "new"), Todo.all(ctx).map { it.text })
    }

    @Test fun brokenSavedDataGivesAnEmptyList() {
        val sp = ctx.getSharedPreferences("todo", Context.MODE_PRIVATE)
        for (bad in listOf("not json", "{\"a\":1}", "[1,2", "")) {
            sp.edit().putString("list", bad).commit()
            assertEquals(bad, emptyList<Todo.Item>(), Todo.all(ctx))
        }
        sp.edit().putInt("list", 7).commit()
        assertEquals(emptyList<Todo.Item>(), Todo.all(ctx))
        add("starts again")
        assertEquals(listOf("starts again"), names(monday))
    }

    @Test fun aBrokenEntryLosesOnlyItself() {
        ctx.getSharedPreferences("todo", Context.MODE_PRIVATE).edit().putString(
            "list",
            """[null, 5, {"id":1,"text":"no date"}, {"id":2,"text":"bad date","added":"soon"},
                {"id":3,"text":"good","added":"2026-03-02"}]""",
        ).commit()
        assertEquals(listOf(Todo.Item(3, "good", monday)), Todo.all(ctx))
    }

    @Test fun anItemWithAnImpossibleTickTimeLosesOnlyItself() {
        ctx.getSharedPreferences("todo", Context.MODE_PRIVATE).edit().putString(
            "list",
            """[{"id":1,"text":"bad","added":"2026-03-02","ticked":9000000000000000000},{"id":2,"text":"good","added":"2026-03-02"}]""",
        ).commit()
        assertEquals(listOf("good"), names(monday))
        add("new")
        assertEquals(listOf("good", "new"), names(monday))
    }
}
