package my.spectrum.notify

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.time.LocalDate
import java.time.ZonedDateTime

/**
 * The functions the AI may call (OpenAI "tools"). READ tools answer at once from the app's own data.
 * WRITE tools never change anything: they return a proposal (a Reply with a confirm or a button) and run only after the user taps Yes.
 * Not exposed, on purpose: deleting events or classes, any setting, the login, keys, Moodle and refresh calls.
 */
object AiTools {
    /** [text] goes back to the model; [proposal] (write tools) and the buttons of what was [looked] up are shown to the user. */
    class Result(val text: String, val proposal: Assistant.Reply? = null, val looked: List<Assistant.Action> = emptyList())

    class Tool(val name: String, val description: String, val params: JSONObject, val write: Boolean, val handler: (Context, JSONObject) -> Result)

    private fun prop(type: String, desc: String, extra: JSONObject.() -> Unit = {}) = JSONObject().put("type", type).put("description", desc).apply(extra)
    private fun schema(required: List<String>, vararg props: Pair<String, JSONObject>) = JSONObject().put("type", "object")
        .put("properties", JSONObject().apply { props.forEach { put(it.first, it.second) } })
        .put("required", JSONArray(required))

    private val DATE = "Date as YYYY-MM-DD"
    private fun err(msg: String) = Result("error: $msg")
    private fun answered(r: Assistant.Reply) = Result(r.text.take(2000), looked = r.actions)

    /**
     * Tool arguments from the model; null when it is not a JSON object (the model gets an error and may retry).
     * A null value counts as left out: models send {"course": null} for an optional field, and Android's org.json
     * reads that as the text "null" (a course called "null", a note "null").
     */
    fun parseArgs(raw: String): JSONObject? = try {
        JSONObject(raw.ifBlank { "{}" }).apply { keys().asSequence().toList().filter { isNull(it) }.forEach { remove(it) } }
    } catch (e: Exception) { null }

    private fun isoDate(s: String): LocalDate? = try { LocalDate.parse(s.trim()) } catch (e: Exception) { null }
    private fun hm(s: String): Int? = parseHm(s)?.let { it.first * 60 + it.second }

    /** The user taps the button, then answers Yes: the only way a WRITE tool changes anything. */
    private fun confirmedAction(label: String, message: String, run: (android.app.Activity) -> Unit) = Assistant.Action(label) { a ->
        a.appDialog().setMessage(message)
            .setPositiveButton("Yes") { _, _ -> run(a) }.setNegativeButton("Cancel", null).show()
    }

    private const val PENDING = "Shown to the user as a proposal. Nothing has changed yet: it only happens if they tap Yes. Tell them to check it."

    private fun read(name: String, description: String, params: JSONObject, run: (Context, JSONObject) -> Assistant.Reply) =
        Tool(name, description, params, false) { ctx, a -> answered(run(ctx, a)) }

    private fun slots(vararg kv: Pair<String, String?>) = kv.filter { !it.second.isNullOrBlank() }.associate { it.first to it.second!!.trim() }
    private fun parsed(intent: String, s: Map<String, String>) = Assistant.Parsed(intent, 1f, s)

    private fun range(a: JSONObject): String? {
        val f = a.optString("from"); val t = a.optString("to")
        return if (f.isBlank()) null else f.trim() + if (t.isBlank()) "" else ".." + t.trim()
    }

    val tools: List<Tool> = listOf(
        read("list_reminders", "The user's own reminders and events on this phone in a date range (default: the next 7 days).",
            schema(emptyList(), "from" to prop("string", DATE), "to" to prop("string", "Last day, $DATE"))) { ctx, a ->
            Assistant.reminders(ctx, parsed("reminders_list", slots("DATE" to range(a))))
        },
        read("get_deadlines", "Upcoming assignment and quiz deadlines synced from Spectrum, optionally in a date range or for one course.",
            schema(emptyList(), "from" to prop("string", DATE), "to" to prop("string", "Last day, $DATE"), "course" to prop("string", "Course code or name"))) { ctx, a ->
            Assistant.deadlines(ctx, parsed("deadlines", slots("DATE" to range(a), "COURSE" to a.optString("course"))), "")
        },
        read("classes_on", "The user's classes on a day or range (only the next two weeks are known).",
            schema(emptyList(), "from" to prop("string", "$DATE; default today"), "to" to prop("string", "Last day, $DATE"), "course" to prop("string", "Course code or name"))) { ctx, a ->
            Assistant.classesOn(ctx, parsed("classes_on", slots("DATE" to range(a), "COURSE" to a.optString("course"))), "")
        },
        read("next_class", "The user's next class, optionally for one course.",
            schema(emptyList(), "course" to prop("string", "Course code or name"))) { ctx, a ->
            Assistant.nextClass(ctx, parsed("next_class", slots("COURSE" to a.optString("course"))))
        },
        read("next_shuttle", "How to get to the user's next class (or a named course's class) by UM shuttle or on foot.",
            schema(emptyList(), "course" to prop("string", "Course code or name"))) { ctx, a ->
            val c = a.optString("course").trim()
            Assistant.route(ctx, parsed("route", slots("COURSE" to c)), if (c.isEmpty()) "bus to my next class" else "bus to my $c class")
        },
        read("plan_trip", "How to get to a place (stop, station, building, mall) by UM shuttle, Rapid KL bus, train or on foot, leaving now. " +
            "Use for any way to a place.",
            schema(listOf("to"), "to" to prop("string", "Where to go, e.g. 'FSKTM', 'KL Sentral', 'MRT Bandar Utama'"),
                "from" to prop("string", "Where the user starts, only when they said it"))) { ctx, a ->
            val to = a.optString("to").trim()
            if (to.isEmpty()) Assistant.Reply("error: to is required") else Assistant.planTrip(ctx, to, a.optString("from").trim())
        },
        read("weather", "Rain and temperature outlook at UM for today or tomorrow.",
            schema(emptyList(), "date" to prop("string", "$DATE; only today or tomorrow"))) { ctx, a ->
            val d = isoDate(a.optString("date"))
            Assistant.weather(ctx, if (d != null && d.isAfter(LocalDate.now(zone()))) "tomorrow" else "today")
        },
        read("search_materials", "Search the course files, links and pages the lecturers uploaded to Spectrum (saved on this phone). " +
            "Use for questions like 'what did the lecturer upload for HCI this week' or 'find the lab 5 brief'. Lists file names, pages and when they were added.",
            schema(emptyList(), "query" to prop("string", "Words to look for in file, folder or page names (e.g. 'lab 5 brief', 'week 3'); empty for everything"),
                "course" to prop("string", "Course code or name"), "newest" to prop("boolean", "Newest first"),
                "this_week" to prop("boolean", "Only files added in the last 7 days"))) { ctx, a ->
            Assistant.searchMaterials(ctx, a.optString("query"), a.optString("course"), a.optBoolean("newest"), a.optBoolean("this_week"))
        },
        Tool("academic_calendar", "What the UM academic calendar says about a date (teaching week, break, exam period).",
            schema(emptyList(), "date" to prop("string", "$DATE; default today")), false) { ctx, a ->
            val d = isoDate(a.optString("date")) ?: LocalDate.now(zone())
            Result(AcademicCalendar.describe(ctx, d) ?: "No academic calendar note for that date.")
        },

        Tool("create_reminder", "Propose a reminder or calendar event on the user's phone. Only a proposal: the user must confirm.",
            schema(listOf("title", "date", "start"),
                "title" to prop("string", "What it is, up to 120 characters"),
                "date" to prop("string", DATE),
                "start" to prop("string", "Start time HH:mm, 24 hour"),
                "end" to prop("string", "End time HH:mm; default 30 minutes after the start"),
                "repeat" to prop("string", "none or weekly") { put("enum", JSONArray(listOf(Events.REPEAT_NONE, Events.REPEAT_WEEKLY))) },
                "remindersMin" to prop("array", "Alerts, minutes before the start (0 = at the start); default [0]") { put("items", JSONObject().put("type", "integer")) },
                "note" to prop("string", "Optional note")), true) { _, a ->
            val title = a.optString("title").trim().take(120)
            if (title.isEmpty()) return@Tool err("title is required")
            val date = isoDate(a.optString("date")) ?: return@Tool err("date must be YYYY-MM-DD")
            val start = hm(a.optString("start")) ?: return@Tool err("start must be HH:mm")
            // no end given: 30 minutes, or the last minute of the day (a 23:59 start then has end == start)
            val end = if (a.optString("end").isBlank()) (start + 30).coerceAtMost(24 * 60 - 1) else hm(a.optString("end")) ?: return@Tool err("end must be HH:mm")
            if (a.optString("end").isNotBlank() && end <= start) return@Tool err("end must be after start")
            val repeat = a.optString("repeat", Events.REPEAT_NONE).ifEmpty { Events.REPEAT_NONE }
            if (repeat != Events.REPEAT_NONE && repeat != Events.REPEAT_WEEKLY) return@Tool err("repeat must be none or weekly")
            val arr = a.optJSONArray("remindersMin")
            val rem = if (arr == null) listOf(0) else (0 until minOf(arr.length(), 5)).map { arr.optInt(it, -1) }
            if (rem.any { it < 0 || it > 365 * 24 * 60 }) return@Tool err("remindersMin must be 0 to 525600 minutes")
            if (date.atTime(start / 60, start % 60).atZone(zone()).isBefore(ZonedDateTime.now(zone()))) return@Tool err("that time has already passed")
            val e = Events.Event(Events.newId(), title.replaceFirstChar { it.uppercase() }, a.optString("note").trim().take(500).ifEmpty { "Added by the assistant" },
                date, start, end, repeat, rem.distinct().sorted())
            Result(PENDING, Assistant.Reply("Add this reminder?\n${e.title}\n$date at ${"%02d:%02d".format(start / 60, start % 60)}" +
                (if (repeat == Events.REPEAT_WEEKLY) ", every week" else ""), confirm = e))
        },
        Tool("set_alarm", "Propose an alarm in the phone's clock app (next time the clock shows that hour and minute). The user confirms.",
            schema(listOf("time"), "time" to prop("string", "HH:mm, 24 hour"), "label" to prop("string", "Alarm name")), true) { _, a ->
            val min = hm(a.optString("time")) ?: return@Tool err("time must be HH:mm")
            val label = a.optString("label").trim().take(60).ifEmpty { "Alarm" }
            val at = "%02d:%02d".format(min / 60, min % 60)
            Result(PENDING, Assistant.Reply("Open your clock app with an alarm at $at ($label)?",
                actions = listOf(confirmedAction("Set alarm for $at", "Open the clock app with an alarm at $at?") { ClockAlarm.set(it, min, label) })))
        },
        Tool("add_to_phone_calendar", "Propose copying one of the user's own events to the phone calendar. The user confirms.",
            schema(listOf("title"), "title" to prop("string", "Title of the event as in list_reminders")), true) { ctx, a ->
            val t = a.optString("title").trim().lowercase()
            if (t.isEmpty()) return@Tool err("title is required")
            val e = Events.all(ctx).firstOrNull { it.title.lowercase().contains(t) } ?: return@Tool err("no event with that title")
            Result(PENDING, Assistant.Reply("Add \"${e.title}\" to your phone calendar?", actions = listOf(
                confirmedAction("Add to phone calendar", "Add \"${e.title}\" to your phone calendar?") { act -> CalendarSync.addToPhone(act, e) { } })))
        },
        read("list_todo", "The user's to-do list for today: their own items and the work due within 24 hours that is not ticked off.",
            schema(emptyList())) { ctx, _ -> Assistant.todoLeft(ctx) },
        Tool("add_todo", "Propose adding an item with no set time to the user's own to-do list. The user confirms.",
            schema(listOf("text"), "text" to prop("string", "What to do, up to ${Todo.MAX_TEXT} characters")), true) { _, a ->
            val text = a.optString("text").trim().take(Todo.MAX_TEXT)
            if (text.isEmpty()) return@Tool err("text is required")
            var added = false
            Result(PENDING, Assistant.Reply("Add \"$text\" to your to-do list?", actions = listOf(
                confirmedAction("Add to my list", "Add \"$text\" to your to-do list?") { if (!added) { added = true; Todo.add(it, text) } })))
        },
        Tool("tick_todo", "Propose ticking off one of the user's own to-do items (for Spectrum deadlines use mark_task_done). The user confirms.",
            schema(listOf("text"), "text" to prop("string", "The item's words, as in list_todo")), true) { ctx, a ->
            val what = a.optString("text").trim()
            if (what.isEmpty()) return@Tool err("text is required")
            val hits = Todo.all(ctx).filter { it.ticked == null && OliActions.namesTask(what, it.text) }
            if (hits.size != 1) return@Tool err(if (hits.isEmpty()) "no such item" else "several items match: " + hits.take(5).joinToString("; ") { it.text })
            val item = hits[0]
            Result(PENDING, Assistant.Reply("Tick off \"${item.text}\"?", actions = listOf(
                confirmedAction("Done: ${item.text}", "Tick off \"${item.text}\"?") { Todo.tick(it, item.id) })))
        },
        Tool("mark_task_done", "Propose marking a deadline/task as done (or not done). The user confirms.",
            schema(listOf("name"), "name" to prop("string", "Task name as in get_deadlines"), "done" to prop("boolean", "true (default) or false")), true) { ctx, a ->
            val n = a.optString("name").trim().lowercase()
            if (n.isEmpty()) return@Tool err("name is required")
            val hits = Checker.overview(ctx).due.filter { it.name.lowercase().contains(n) }
            if (hits.size != 1) return@Tool err(if (hits.isEmpty()) "no such task" else "several tasks match: " + hits.take(5).joinToString("; ") { it.name })
            val d = hits[0]; val done = a.optBoolean("done", true)
            Result(PENDING, Assistant.Reply((if (done) "Mark" else "Unmark") + " \"${d.name}\" as done?", actions = listOf(
                confirmedAction(if (done) "Done: ${d.name}" else "Not done: ${d.name}", (if (done) "Mark" else "Unmark") + " \"${d.name}\" as done?") {
                    Checker.setTaskDone(it, d.name, done, d.eventId, d.ts)
                })))
        },
    )

    fun find(name: String) = tools.firstOrNull { it.name == name }

    /** The `tools` array of the chat request. */
    fun toolsJson(): JSONArray = JSONArray().apply {
        tools.forEach { put(JSONObject().put("type", "function").put("function",
            JSONObject().put("name", it.name).put("description", it.description).put("parameters", it.params))) }
    }

    /** Runs one call from the model. Unknown tools and bad arguments give the model an error to read, never an exception. */
    fun call(ctx: Context, name: String, rawArgs: String, proposed: List<Assistant.Reply> = emptyList()): Result {
        val tool = find(name) ?: return err("unknown tool")
        // one confirm button per answer: a second reminder would be dropped silently
        if (name == "create_reminder" && proposed.any { it.confirm != null }) return err("only one reminder per request")
        val args = parseArgs(rawArgs) ?: return err("arguments are not a JSON object")
        return try { tool.handler(ctx, args) } catch (e: Exception) { err("could not run $name") }
    }
}
