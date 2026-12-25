package my.spectrum.notify

import android.content.Context
import android.content.SharedPreferences
import org.json.JSONArray
import org.json.JSONObject

/**
 * Settings → Export / Import settings (feedback SN-QRXWL: set up a new phone without redoing everything).
 * Only what you chose is in the file: course settings (Occ, online or in person, links, rooms, times, colours, short
 * names, hidden classes), reminders and your events, alerts and quiet hours, your links, shuttle places, hidden and
 * done tasks, your own to-do list, your answers to lecturers' notes. Never the login (the token lives in encrypted prefs, not listed here), synced data,
 * caches, the feedback install id or this phone's push id.
 *
 * A file can be edited by anyone, so import trusts nothing in it: see [read].
 */
object SettingsBackup {
    private const val MARK = "SpectrumNotify settings"

    /** Bigger than any real export by far (one is a few KB): refused before it is read. */
    const val MAX_BYTES = 512 * 1024
    private const val MAX_KEYS = 5000
    private const val MAX_KEY_LEN = 200
    private const val MAX_TEXT = 20_000
    private const val MAX_SET = 2000
    /** An import never leaves more to-do items on the list than this: a huge one would make the next export too big. */
    const val MAX_ITEMS = 200
    /** The year 2100, in epoch seconds: no time in a file is later. */
    private const val MAX_TIME = 4_102_444_800L
    /** Longer than any answer the app saves. */
    private const val MAX_ANSWER = 600

    /** Whole files that hold only your choices. */
    private val FILES = listOf("settings", "timetable", "courses", "shortcuts", "shuttle", "sections", "events", "shorts", "home", "oli")

    /**
     * This phone's own: which app version it has seen (and shown What's new for), and its phone-calendar link (the switch, and
     * calendar entries still to delete) and which phone calendars it shows (row ids). Never exported, and kept on import.
     * fcmToken and cloudPush are the removed cloud push: old files still hold them, so they are passed over.
     */
    private val DEVICE = setOf("fcmToken", "cloudPush", "buildVersionCode", "updateSeenCode", "calendarSync", "calOrphans", "phoneCalendarOn", "phoneCalendars", "whatsNewSeen",
        // a login in progress on this phone
        "loginStartedAt", "loginPassport")

    /** "health" mixes run state with your choices: only these keys travel. */
    private val HEALTH = Regex("^(hiddenEvents|hiddenMeta|doneTasks|dueDone:.*)$")

    /** "oli" also counts its offers: only these keys are choices. */
    private val OLI = Regex("^(offersMode|movement|quietInClass|speak|voice|speed)$")

    private fun travels(file: String, k: String) = when (file) {
        "health" -> HEALTH.matches(k)
        "oli" -> OLI.matches(k)
        else -> k !in DEVICE
    }

    /**
     * The type the app reads each key with (by name, or by the part before ':'); every other key is read as text. A
     * value of another type would crash the screen that reads it, so it is left out.
     */
    private val TYPES: Map<String, String> = buildMap {
        listOf("attStartAlert", "batteryAsked", "batteryConfirmed", "bigTouch", "calLink", "debugLog", "highContrast", "oliPlain",
            "on", "setupNamed", "umbrellaAlert", "userEdited", "voiceInput", "dueDone", "occcheck", "occconf", "attpin", "attPinMigrated", "linkOrder2", "v031", "v2",
            "attmark", "attmarkAll", "attauto", "attMarkMigrated", "attCheckExplained", "quietOn", "checkAtNight", "readNotes", "rsign",
            "walkVoice", "noteTipSeen", "quietInClass", "speak")
            .forEach { put(it, "b") }
        listOf("pollMin", "quietStart", "quietEnd", "themeMode", "textScale", "lead", "rlead", "offersMode", "movement", "voice", "speed").forEach { put(it, "i") }
        listOf("inperson", "at").forEach { put(it, "l") }
        listOf("doneTasks", "hiddenEvents", "hiddenOwnSeen", "occOk").forEach { put(it, "set") }
    }

    /** Numbers the app uses as a list position or a timer: outside these they crash a screen or hammer Spectrum. */
    private val RANGES = mapOf(
        "themeMode" to 0..2, "textScale" to 0..2, "quietStart" to 0..23, "quietEnd" to 0..23,
        "pollMin" to 10..1440, "lead" to 0..120, "rlead" to 0..60,
        "offersMode" to 0..2, "movement" to 0..1, "voice" to 0..1, "speed" to 0..2,
    )

    /** Links may only be web pages: no javascript:, intent:, file:, content: or app links hidden in a value. */
    private val BAD_SCHEME = Regex("""(?i)\b(?:javascript|vbscript|intent|file|content|data|android-app|jar):""")
    private val ANY_SCHEME = Regex("""(?i)\b([a-z][a-z0-9+.-]*)://""")
    private val CONTROL = Regex("""[\u0000-\u0008\u000B\u000C\u000E-\u001F\u007F‪-‮⁦-⁩]""")

    fun export(ctx: Context): String {
        val prefs = JSONObject()
        for (f in FILES) prefs.put(f, dump(sp(ctx, f)) { travels(f, it) })
        prefs.put("health", dump(sp(ctx, "health")) { HEALTH.matches(it) })
        // only this account's list, as "list" in the file: other accounts' ("list:<id>") stay on the phone
        val key = Todo.key(ctx)
        val todo = JSONObject()
        dump(sp(ctx, "todo")) { it == key }.optJSONObject(key)?.let { todo.put("list", it) }
        prefs.put("todo", todo)
        // and the answers to lecturers' notes, the same way
        val answered = Notes.key(ctx)
        val notes = JSONObject()
        dump(sp(ctx, "classnotes")) { it == answered }.optJSONObject(answered)?.let { notes.put("answered", it) }
        prefs.put("classnotes", notes)
        val version = try { ctx.packageManager.getPackageInfo(ctx.packageName, 0).versionName } catch (_: Exception) { "" }
        return JSONObject().put("app", MARK).put("version", version).put("exported", System.currentTimeMillis() / 1000)
            .put("prefs", prefs).toString(2)
    }

    /** What an import would write, checked by [read]; nothing is written until [apply]. */
    class Plan(
        val values: Map<String, Map<String, Any>>, val rejected: Map<String, Set<String>>, val skipped: Int, val version: String, val exported: Long,
        /** The to-do items in the file; null when it has no list (made before there was one). */
        val todo: List<JSONObject>?,
        /** This phone's own earlier export (Undo): the list goes back as it was instead of being added to. */
        val own: Boolean,
        /** The answers to lecturers' notes in the file; null when it has none saved (made before there were any). */
        val answers: List<String>? = null,
    ) {
        val count get() = values.values.sumOf { it.size } + (if (todo.isNullOrEmpty()) 0 else 1) + if (answers.isNullOrEmpty()) 0 else 1
    }

    /**
     * Reads and checks the whole file first. Throws with a message for the user when it is not a settings export;
     * a single value that is unsafe (wrong type, out of range, a non-web link, a changed Spectrum address, hidden
     * control characters, too long) is left out and counted in [Plan.skipped].
     *
     * Each event's phone-calendar id (calId) is a row number in the calendar of the phone that made the file: on
     * another phone the same number is someone else's entry, which the next sync would overwrite or delete. So it is
     * dropped, unless [keepCalendarLinks] (Undo, which puts back this phone's own export, to-do list included).
     */
    fun read(text: String, keepCalendarLinks: Boolean = false): Plan {
        val notOurs = IllegalArgumentException("This file is not a Spectrum Notify settings export.")
        if (!keepCalendarLinks && text.length > MAX_BYTES) throw IllegalArgumentException("This file is too big to be a settings export.")
        val root = try { JSONObject(text) } catch (_: Exception) { throw notOurs }
        if (root.optString("app") != MARK) throw notOurs
        val prefs = root.optJSONObject("prefs") ?: throw notOurs
        val out = LinkedHashMap<String, Map<String, Any>>()
        val rejected = LinkedHashMap<String, Set<String>>()
        var skipped = 0
        var seen = 0
        for (f in FILES + "health") {
            val o = prefs.optJSONObject(f) ?: continue
            val m = LinkedHashMap<String, Any>()
            val bad = HashSet<String>()
            for (k in o.keys()) {
                if (++seen > MAX_KEYS && !keepCalendarLinks) throw IllegalArgumentException("This file has far more settings than the app makes.")
                // this phone's own keys and run state are not settings: ignored, not counted as unsafe
                if (!travels(f, k)) continue
                val v = value(f, k, o.optJSONObject(k)) { skipped++ }?.let {
                    when {
                        f == "events" && k == "list" -> events(it as String, keepCalendarLinks)
                        f == "health" && k == "hiddenMeta" -> hiddenMeta(it as String)
                        else -> it
                    }
                }
                if (v == null) { skipped++; bad.add(k) } else m[k] = v
            }
            out[f] = m
            rejected[f] = bad
        }
        var todo: List<JSONObject>? = null
        prefs.optJSONObject("todo")?.let { o ->
            val list = o.optJSONObject("list")
            // no "list" at all: the phone that made the file had nothing on it
            todo = if (list == null) emptyList() else try {
                val arr = JSONArray(list.getString("v"))
                (0 until arr.length()).mapNotNull { i -> todoItem(arr.opt(i)).also { if (it == null) skipped++ } }
            } catch (_: Exception) { skipped++; null }
        }
        var answers: List<String>? = null
        prefs.optJSONObject("classnotes")?.let { o ->
            val saved = o.optJSONObject("answered")
            answers = if (saved == null) emptyList() else try {
                JSONArray(saved.getString("v")).strs().filter { it.length <= MAX_ANSWER && !CONTROL.containsMatchIn(it) }
            } catch (_: Exception) { skipped++; null }
        }
        // shown as a date in the import dialog: a number no clock reaches would crash it
        val exported = root.optLong("exported").takeIf { it in 0..MAX_TIME } ?: 0L
        return Plan(out, rejected, skipped, clean(root.optString("version")).take(20), exported, todo, keepCalendarLinks, answers)
    }

    /**
     * The names of hidden tasks, or null when they cannot be read. They are JSON inside a value, so a control character
     * written as an escape only shows once parsed: it is taken out here, and a time no clock reaches becomes unknown.
     */
    private fun hiddenMeta(raw: String): String? = try {
        val o = JSONObject(raw)
        val out = JSONObject()
        for (k in o.keys()) {
            val m = o.optJSONObject(k) ?: continue
            out.put(k, JSONObject().put("n", clean(m.optString("n"))).put("c", clean(m.optString("c")))
                .put("t", m.optLong("t").takeIf { it in 0..MAX_TIME } ?: 0L))
        }
        out.toString()
    } catch (_: Exception) { null }

    /**
     * One to-do item, or null when it is damaged. No link check: an item is only ever shown as words, and "data: bring
     * charger" is a fine thing to write.
     */
    private fun todoItem(x: Any?): JSONObject? = try {
        val o = x as JSONObject
        val text = clean(o.getString("text")).replace(Regex("\\s+"), " ").trim()
        val added = java.time.LocalDate.parse(o.getString("added")).toString()
        val ticked = o.optLong("ticked")
        localDt(ticked)   // throws on an impossible time, which no screen could show
        if (text.isEmpty() || text.length > Todo.MAX_TEXT) null
        else JSONObject().put("id", o.optLong("id")).put("text", text).put("added", added).put("ticked", ticked)
    } catch (_: Exception) { null }

    /**
     * The list to save, and how many of the file's items did not fit: an import adds them to this phone's [local] list
     * and changes or removes none of those; one with the same words added the same day is already there. Undo ([own])
     * puts the earlier list back, however long it was.
     */
    private fun todoList(imported: List<JSONObject>, local: String?, own: Boolean): Pair<String, Int> {
        if (own) return jobjs(imported).toString() to 0
        val list = try { JSONArray(local ?: "[]") } catch (_: Exception) { JSONArray() }
        fun key(o: JSONObject) = o.optString("added") to clean(o.optString("text"))
        val have = list.objs().map(::key).toSet()
        // new ids: the file's may be taken on this phone
        var id = maxOf(System.currentTimeMillis(), (list.objs().maxOfOrNull { it.optLong("id") } ?: 0L) + 1)
        var over = 0
        for (o in imported.filter { key(it) !in have }) {
            if (list.length() < MAX_ITEMS) list.put(JSONObject(o.toString()).put("id", id++)) else over++
        }
        return list.toString() to over
    }

    private fun localList(ctx: Context, key: String = Todo.key(ctx)) = sp(ctx, "todo").all[key] as? String

    /** How many of the file's to-do items an import would leave out because this phone's list is full. */
    fun overflow(ctx: Context, plan: Plan): Int = plan.todo?.let { todoList(it, localList(ctx), plan.own).second } ?: 0

    /**
     * Writes a checked [Plan]: the keys it covers are replaced, the others (this phone's own, run state) stay, and a
     * setting the file had but that was left out as unsafe keeps your current value instead of resetting. The to-do
     * list is added to instead: see [todoList].
     */
    fun apply(ctx: Context, plan: Plan) {
        for ((f, m) in plan.values) {
            val p = sp(ctx, f)
            val e = p.edit()
            val keep = plan.rejected[f].orEmpty()
            p.all.keys.filter { travels(f, it) && it !in keep }.forEach { e.remove(it) }
            for ((k, v) in m) when (v) {
                is String -> e.putString(k, if (f == "events" && k == "list") relink(v, p.getString("list", null)) else v)
                is Int -> e.putInt(k, v)
                is Long -> e.putLong(k, v)
                is Float -> e.putFloat(k, v)
                is Boolean -> e.putBoolean(k, v)
                is Set<*> -> e.putStringSet(k, v.map { it.toString() }.toSet())
            }
            e.commit()
        }
        plan.todo?.let { items ->
            synchronized(Todo) {
                val key = Todo.key(ctx)
                sp(ctx, "todo").edit().putString(key, todoList(items, localList(ctx, key), plan.own).first).commit()
            }
        }
        plan.answers?.let { Notes.restore(ctx, it, plan.own) }
    }

    /** One value, or null when it is not safe to keep. [drop] is told of each entry left out of a set that is kept. */
    private fun value(file: String, k: String, x: JSONObject?, drop: () -> Unit): Any? {
        if (x == null || k.isEmpty() || k.length > MAX_KEY_LEN || CONTROL.containsMatchIn(k)) return null
        val t = x.optString("t")
        val want = TYPES[k] ?: TYPES[k.substringBefore(':')] ?: "s"
        if (t != want) return null
        val raw = x.opt("v") ?: return null
        // "health" holds task and course names, never links: a course called "Big Data: ..." is not a data: address
        val names = file == "health"
        fun safe(s: String) = if (names) s.length <= MAX_TEXT && !CONTROL.containsMatchIn(s) else safeText(s)
        return when (t) {
            "b" -> raw as? Boolean
            "i" -> (raw as? Number)?.toLong()?.takeIf { it in Int.MIN_VALUE..Int.MAX_VALUE }?.toInt()
                ?.takeIf { n -> (RANGES[k] ?: RANGES[k.substringBefore(':')])?.contains(n) ?: true }
            "l" -> (raw as? Number)?.toLong()?.takeIf { it >= 0 }
            "set" -> (raw as? JSONArray)?.takeIf { it.length() <= MAX_SET }?.let { a ->
                val all = (0 until a.length()).map { a.opt(it) as? String }
                val ok = all.filterNotNull().filter(::safe)
                // one bad tick or hidden task does not cost the others
                if (ok.size < all.size) { if (!names) return null; repeat(all.size - ok.size) { drop() } }
                ok.toSet()
            }
            else -> (raw as? String)?.takeIf { safe(it) && (file != "settings" || k != "site" || umSite(it)) }
        }
    }

    /**
     * The events list, or null when Events.all could not read it (it would fail on every screen that lists events).
     * Without [keepLinks] each event loses its phone-calendar id: see [read].
     */
    internal fun events(raw: String, keepLinks: Boolean): String? {
        return try {
            val arr = JSONArray(raw)
            for (i in 0 until arr.length()) {
                val o = arr.get(i) as? JSONObject ?: return null
                java.time.LocalDate.parse(o.getString("date"))
                o.optString("endDate").takeIf { it.isNotEmpty() }?.let { java.time.LocalDate.parse(it) }
                if (!keepLinks) o.remove("calId")
            }
            arr.toString()
        } catch (_: Exception) { null }
    }

    /**
     * An imported event that is already on this phone (same id) keeps this phone's calendar link, so importing your
     * own export again does not add its entries to the phone calendar a second time.
     */
    internal fun relink(imported: String, local: String?): String = try {
        val links = HashMap<Long, Long>()
        JSONArray(local ?: "[]").let { a -> for (i in 0 until a.length()) a.optJSONObject(i)?.takeIf { it.has("calId") }?.let { links[it.optLong("id")] = it.optLong("calId") } }
        val arr = JSONArray(imported)
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            if (!o.has("calId")) links[o.optLong("id")]?.let { o.put("calId", it) }
        }
        arr.toString()
    } catch (_: Exception) { imported }

    private fun safeText(s: String) = s.length <= MAX_TEXT && !CONTROL.containsMatchIn(s) && !BAD_SCHEME.containsMatchIn(s) &&
        ANY_SCHEME.findAll(s).all { it.groupValues[1].lowercase() in setOf("http", "https") }

    /** The Spectrum address decides where you log in: a file may only set UM's, never another site. */
    private fun umSite(s: String): Boolean {
        val host = s.trim().replace(Regex("^[a-zA-Z][a-zA-Z0-9+.-]*://"), "").substringBefore('/').substringBefore(':').lowercase()
        return host == "um.edu.my" || host.endsWith(".um.edu.my")
    }

    private fun clean(s: String) = s.replace(CONTROL, "")

    private fun sp(ctx: Context, name: String) = ctx.applicationContext.getSharedPreferences(name, Context.MODE_PRIVATE)

    // each value keeps its type ("s" string, "i" int, "l" long, "f" float, "b" boolean, "set"), since JSON numbers do not
    private fun dump(p: SharedPreferences, keep: (String) -> Boolean): JSONObject {
        val o = JSONObject()
        for ((k, v) in p.all) {
            if (!keep(k) || v == null) continue
            val t = when (v) { is String -> "s"; is Int -> "i"; is Long -> "l"; is Float -> "f"; is Boolean -> "b"; is Set<*> -> "set"; else -> continue }
            o.put(k, JSONObject().put("t", t).put("v", if (v is Set<*>) JSONArray(v.map { it.toString() }) else v))
        }
        return o
    }

    init {
        // the checks themselves, once: a crafted file must not get past them
        fun f(prefs: String) = """{"app":"$MARK","prefs":$prefs}"""
        check(read(f("""{"settings":{"themeMode":{"t":"i","v":2},"pollMin":{"t":"i","v":30}}}""")).count == 2)
        check(read(f("""{"settings":{"themeMode":{"t":"i","v":9}}}""")).skipped == 1)            // would crash Settings
        check(read(f("""{"settings":{"pollMin":{"t":"i","v":1}}}""")).skipped == 1)              // would hammer Spectrum
        check(read(f("""{"settings":{"themeMode":{"t":"s","v":"2"}}}""")).skipped == 1)          // wrong type
        check(read(f("""{"settings":{"site":{"t":"s","v":"https://evil.example"}}}""")).skipped == 1)
        check(read(f("""{"settings":{"site":{"t":"s","v":"https://spectrum.um.edu.my"}}}""")).count == 1)
        check(read(f("""{"timetable":{"mlink:X":{"t":"s","v":"javascript:alert(1)"}}}""")).skipped == 1)
        check(read(f("""{"timetable":{"mlink:X":{"t":"s","v":"intent://x#Intent;end"}}}""")).skipped == 1)
        check(read(f("""{"timetable":{"loc:X":{"t":"s","v":"online:https://teams.microsoft.com/l/x"}}}""")).count == 1)
        check(read(f("""{"settings":{"fcmToken":{"t":"s","v":"x"}},"health":{"lastRun":{"t":"s","v":"x"}}}""")).count == 0)
        check(runCatching { read("""{"app":"other"}""") }.isFailure)
    }
}
