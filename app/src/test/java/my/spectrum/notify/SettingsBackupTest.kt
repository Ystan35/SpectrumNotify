package my.spectrum.notify

import android.app.Application
import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.time.LocalDate

/**
 * Importing a settings file must not carry another phone's calendar row numbers, nor an events list the app cannot read.
 * The to-do list is added to, never replaced, and names that look like links are still only names.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class SettingsBackupTest {
    private val ev = """{"id":7,"title":"Viva","note":"","date":"2026-12-10","start":600,"end":660,"repeat":"none","reminders":[0],"allDay":false,"color":-1,"endDate":"","calId":42}"""

    private fun file(events: String, settings: String = "") = JSONObject().put("app", "SpectrumNotify settings").put("prefs", JSONObject()
        .put("events", JSONObject().put("list", JSONObject().put("t", "s").put("v", events)))
        .put("settings", JSONObject(if (settings.isEmpty()) "{}" else settings))).toString()

    private fun list(plan: SettingsBackup.Plan) = JSONArray(plan.values.getValue("events").getValue("list") as String)

    @Test fun anotherPhonesCalendarIdIsDropped() {
        val e = list(SettingsBackup.read(file("[$ev]"))).getJSONObject(0)
        assertFalse(e.has("calId"))
        assertEquals("Viva", e.getString("title"))
    }

    @Test fun undoKeepsThisPhonesCalendarId() =
        assertEquals(42L, list(SettingsBackup.read(file("[$ev]"), keepCalendarLinks = true)).getJSONObject(0).getLong("calId"))

    @Test fun anEventsListTheAppCannotReadIsLeftOut() {
        for (bad in listOf("not json", "[1]", """[{"id":1,"date":"tomorrow"}]""", """[{"id":1}]""")) {
            val plan = SettingsBackup.read(file(bad))
            assertNull(bad, plan.values.getValue("events")["list"])
            assertEquals(bad, 1, plan.skipped)
        }
    }

    @Test fun calendarSwitchAndOrphansStayOnThePhone() {
        val plan = SettingsBackup.read(file("[]", """{"calendarSync":{"t":"b","v":true},"quietStart":{"t":"i","v":2}}"""))
        assertFalse(plan.values.getValue("settings").containsKey("calendarSync"))
        assertEquals(0, plan.skipped)   // not counted as an unsafe value either
    }

    @Test fun reimportOnTheSamePhoneKeepsItsLink() {
        val imported = list(SettingsBackup.read(file("[$ev]"))).toString()
        assertEquals(42L, JSONArray(SettingsBackup.relink(imported, "[$ev]")).getJSONObject(0).getLong("calId"))
        // an event this phone does not have stays unlinked
        assertTrue(JSONArray(SettingsBackup.relink(imported, "[]")).getJSONObject(0).let { !it.has("calId") })
        assertTrue(JSONArray(SettingsBackup.relink(imported, null)).getJSONObject(0).let { !it.has("calId") })
    }

    // ---------------------------------------------------------------- the to-do list and ticks

    private val ctx: Context get() = RuntimeEnvironment.getApplication()
    private val monday = LocalDate.of(2026, 3, 2)

    private fun prefs(name: String) = ctx.getSharedPreferences(name, Context.MODE_PRIVATE)
    private fun add(text: String) = Todo.add(ctx, text, monday)!!
    private fun items() = Todo.all(ctx).map { Triple(it.text, it.added, it.ticked) }
    private fun texts() = Todo.all(ctx).map { it.text }
    private fun import(file: String) = SettingsBackup.apply(ctx, SettingsBackup.read(file))
    private fun newPhone() = listOf("todo", "health").forEach { prefs(it).edit().clear().commit() }

    private fun todoFile(list: String) = JSONObject().put("app", "SpectrumNotify settings").put("prefs", JSONObject()
        .put("todo", JSONObject().put("list", JSONObject().put("t", "s").put("v", list)))).toString()

    @Test fun toDoItemsTravelToANewPhoneLinkLookingOnesToo() {
        add("data: bring charger")
        Todo.tick(ctx, add("buy calculator").id, 1_772_000_000L)
        val before = items()
        val file = SettingsBackup.export(ctx)
        newPhone()
        val plan = SettingsBackup.read(file)
        assertEquals(0, plan.skipped)
        SettingsBackup.apply(ctx, plan)
        assertEquals(before, items())
    }

    @Test fun importingAddsToTheListAndNeverDeletesOrDoubles() {
        val a = add("print notes")
        val b = add("pay fees")
        val file = SettingsBackup.export(ctx)
        Todo.remove(ctx, b.id)
        // ticked on the day of the next add, which drops items ticked earlier
        val ticked = monday.atTime(9, 0).atZone(zone()).toEpochSecond()
        Todo.tick(ctx, a.id, ticked)
        add("new on this phone")
        repeat(2) { import(file) }
        assertEquals(listOf("print notes", "new on this phone", "pay fees"), texts())
        assertEquals(ticked, Todo.all(ctx).first().ticked)
        assertEquals(3, Todo.all(ctx).map { it.id }.toSet().size)
    }

    @Test fun anOldBackupWithoutAListLeavesTheListAlone() {
        add("print notes")
        val plan = SettingsBackup.read(file("[]"))
        assertNull(plan.todo)
        SettingsBackup.apply(ctx, plan)
        assertEquals(listOf("print notes"), texts())
    }

    @Test fun undoPutsTheListBackAsItWas() {
        add("from the file")
        val file = SettingsBackup.export(ctx)
        for (had in listOf(listOf("mine"), emptyList())) {
            newPhone()
            had.forEach { add(it) }
            val before = SettingsBackup.export(ctx)
            import(file)
            assertEquals(had + "from the file", texts())
            SettingsBackup.apply(ctx, SettingsBackup.read(before, keepCalendarLinks = true))
            assertEquals(had, texts())
        }
    }

    @Test fun aDamagedItemIsLeftOutAndTheOthersKept() {
        val long = "a".repeat(Todo.MAX_TEXT + 1)
        val plan = SettingsBackup.read(todoFile("""[{"id":1,"text":"good","added":"2026-03-02"}, 5, {"id":2,"text":" ","added":"2026-03-02"},
            {"id":3,"text":"no date"}, {"id":4,"text":"$long","added":"2026-03-02"}, {"id":5,"text":"file: taxes","added":"2026-03-02"}]"""))
        assertEquals(4, plan.skipped)
        SettingsBackup.apply(ctx, plan)
        assertEquals(listOf("good", "file: taxes"), texts())
        // a list that is no list at all changes nothing
        import(todoFile("not json"))
        assertEquals(listOf("good", "file: taxes"), texts())
    }

    @Test fun otherAccountsListsWorkAndMarksNeverGoIntoABackup() {
        add("mine")
        prefs("todo").edit().putString("list:42", """[{"id":1,"text":"another account","added":"2026-03-02"}]""").commit()
        prefs("work").edit().putString("handed", "secret work").commit()
        prefs("marks").edit().putString("items", "secret mark").commit()
        val file = SettingsBackup.export(ctx)
        for (kept in listOf("another account", "list:42", "secret work", "secret mark")) assertFalse(kept, kept in file)
        import(file)
        assertTrue("another account" in prefs("todo").getString("list:42", "")!!)
    }

    @Test fun ticksAndHiddenTasksNamedLikeLinksAreKept() {
        val done = setOf("lab 1\nbig data: methods", "quiz 1\nmathematics")
        val hidden = setOf("dn:data: lab 2", "dl:7")
        prefs("health").edit().putStringSet("doneTasks", done).putStringSet("hiddenEvents", hidden)
            .putString("hiddenMeta", """{"dn:data: lab 2":{"n":"Data: lab 2"}}""").commit()
        val file = SettingsBackup.export(ctx)
        newPhone()
        val plan = SettingsBackup.read(file)
        assertEquals(0, plan.skipped)
        SettingsBackup.apply(ctx, plan)
        assertEquals(done, prefs("health").getStringSet("doneTasks", null))
        assertEquals(hidden, prefs("health").getStringSet("hiddenEvents", null))
        assertTrue(prefs("health").contains("hiddenMeta"))
    }

    @Test fun oneUnsafeTickDoesNotCostTheOthers() {
        val file = JSONObject().put("app", "SpectrumNotify settings").put("prefs", JSONObject().put("health", JSONObject()
            .put("doneTasks", JSONObject().put("t", "set").put("v", JSONArray(listOf("good\n", "bad\u0007\n", 5)))))).toString()
        val plan = SettingsBackup.read(file)
        assertEquals(2, plan.skipped)
        assertEquals(setOf("good\n"), plan.values.getValue("health")["doneTasks"])
    }

    @Test fun anImportedItemWithAnImpossibleTickTimeIsLeftOut() {
        val plan = SettingsBackup.read(todoFile("""[{"id":1,"text":"bad","added":"2026-03-02","ticked":9000000000000000000},
            {"id":2,"text":"good","added":"2026-03-02"}]"""))
        assertEquals(1, plan.skipped)
        SettingsBackup.apply(ctx, plan)
        assertEquals(listOf("good"), texts())
    }

    @Test fun yourOwnExportAfterALoginWarnsAboutNothing() {
        Login.launchUrl(Prefs(ctx))   // a login in progress: a passport and the time it began
        val file = SettingsBackup.export(ctx)
        assertFalse("loginStartedAt" in file || "loginPassport" in file)
        assertEquals(0, SettingsBackup.read(file).skipped)
        assertEquals("", SettingsActivity.leftOut(0))
        assertTrue("1 value in" in SettingsActivity.leftOut(1))
        assertTrue("2 values in" in SettingsActivity.leftOut(2))
    }

    @Test fun anExportTimeThatMakesNoSenseCountsAsUnknown() {
        fun exported(v: String) = SettingsBackup.read("""{"app":"SpectrumNotify settings","exported":$v,"prefs":{}}""").exported
        for (bad in listOf("9000000000000000000", "-5", "\"soon\"")) assertEquals(bad, 0L, exported(bad))
        assertEquals(1_772_000_000L, exported("1772000000"))
    }

    private fun itemsJson(n: Int, words: String) = JSONArray((1..n).map {
        JSONObject().put("id", it).put("text", "$words $it").put("added", "2026-03-02")
    }).toString()

    @Test fun anImportFillsTheListToTheLimitAndCountsTheRest() {
        prefs("todo").edit().putString("list", itemsJson(5, "mine")).commit()
        val plan = SettingsBackup.read(todoFile(itemsJson(250, "theirs")))
        assertEquals(55, SettingsBackup.overflow(ctx, plan))
        SettingsBackup.apply(ctx, plan)
        assertEquals(SettingsBackup.MAX_ITEMS, texts().size)
        assertEquals(listOf("mine 1", "mine 2"), texts().take(2))
        // a full list takes nothing more, and keeps what it has
        assertEquals(250, SettingsBackup.overflow(ctx, SettingsBackup.read(todoFile(itemsJson(250, "others")))))
    }

    @Test fun undoWorksWhenThePhonesOwnExportIsBiggerThanAFileMayBe() {
        prefs("todo").edit().putString("list", itemsJson(3000, "x".repeat(150))).commit()
        val before = SettingsBackup.export(ctx)
        assertTrue(before.length > SettingsBackup.MAX_BYTES)
        import(todoFile(itemsJson(1, "new")))
        newPhone()
        val undo = SettingsBackup.read(before, keepCalendarLinks = true)
        assertEquals(0, SettingsBackup.overflow(ctx, undo))
        SettingsBackup.apply(ctx, undo)
        assertEquals(3000, texts().size)
        assertTrue(runCatching { SettingsBackup.read(before) }.isFailure)
    }

    @Test fun hiddenTaskNamesAreCleanedAfterTheyAreParsed() {
        // the control characters are escapes inside the value, so they pass a check of the text as it stands
        val meta = """{"dn:lab":{"n":"La\u202eb\u0007","c":"Ma\u2066ths","t":9000000000000000000}}"""
        fun file(v: String) = JSONObject().put("app", "SpectrumNotify settings").put("prefs", JSONObject().put("health", JSONObject()
            .put("hiddenMeta", JSONObject().put("t", "s").put("v", v)))).toString()
        SettingsBackup.apply(ctx, SettingsBackup.read(file(meta)))
        val saved = NotifyLog.hiddenMeta(ctx).getJSONObject("dn:lab")
        assertEquals("Lab", saved.getString("n"))
        assertEquals("Maths", saved.getString("c"))
        assertEquals(0L, saved.getLong("t"))
        // unreadable names change nothing
        val bad = SettingsBackup.read(file("not json"))
        assertEquals(1, bad.skipped)
        SettingsBackup.apply(ctx, bad)
        assertEquals("Lab", NotifyLog.hiddenMeta(ctx).getJSONObject("dn:lab").getString("n"))
    }
}
