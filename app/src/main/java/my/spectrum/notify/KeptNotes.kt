package my.spectrum.notify

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/**
 * The lecturers' notes kept to look back at (files/notes-kept.json), for one account. state.json "classNotes" is what
 * Spectrum shows now; here a note stays after it is answered, edited or gone. Never logged, backed up or sent anywhere.
 * A broken or missing file counts as none, and what the app holds now is taken in again.
 */
internal object KeptNotes {
    /** A source as this fetch had it. */
    class Now(val title: String, val url: String, val text: String, val cut: Boolean, val hash: Int, val at: Long)

    class Entry(
        val courseId: Long, val course: String, val key: String, val title: String, val url: String, val text: String,
        val at: Long, val cut: Boolean, val gone: Boolean,
        val verdict: String, val answered: Long, val rows: List<String>,   // your answer, and what was asked then
        val earlier: List<Pair<Long, String>>,                              // older wordings, the first one first
        val stale: Boolean,                                                 // your answer was to other words than these
    )

    private const val MAX_PER_COURSE = 60   // the oldest is dropped
    private const val MAX_EARLIER = 5       // the first wording and the last four before this one

    private fun file(ctx: Context) = File(ctx.applicationContext.filesDir, "notes-kept.json")

    private fun load(ctx: Context, st: State): JSONObject {
        val saved = try { JSONObject(file(ctx).readText()) } catch (_: Exception) { null }
        val me = Work.userid(ctx)
        if (saved?.optJSONObject("courses") != null && (saved.optLong("owner") == 0L || me == 0L || saved.optLong("owner") == me)) {
            return saved.put("owner", me)
        }
        // first run: what the app holds now
        val courses = JSONObject()
        val held = st.j.optJSONObject("classNotes")
        for (cid in held?.keys()?.asSequence().orEmpty()) {
            val c = held?.optJSONObject(cid) ?: continue
            val notes = c.optJSONArray("sources")?.objs().orEmpty().map { JSONObject(it.toString()) }
            courses.put(cid, JSONObject().put("code", c.str("code")).put("notes", JSONArray(notes)))
        }
        return JSONObject().put("owner", me).put("courses", courses)
    }

    private fun write(ctx: Context, all: JSONObject) {
        val f = file(ctx)
        val text = all.toString()
        if (try { f.readText() == text } catch (_: IOException) { false }) return
        val tmp = File(f.path + ".tmp")
        try {
            tmp.writeText(text)
            Files.move(tmp.toPath(), f.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
        } catch (_: IOException) { }   // the old file stays
    }

    private fun notes(course: JSONObject?) = course?.optJSONArray("notes")?.objs().orEmpty()

    /**
     * One course's fetch. [present]: every source it had, null = there but not yours to read. [said]: those that say
     * something. [posts]: the announcements could be read, so a post that is not there is not there.
     */
    @Synchronized
    fun keep(ctx: Context, st: State, cid: Long, code: String, present: Map<String, Now?>, posts: Boolean, said: List<JSONObject>) {
        if (!Notes.yours(ctx, st)) return
        val all = load(ctx, st)
        val courses = all.getJSONObject("courses")
        val kept = notes(courses.optJSONObject("$cid")).filter { it.str("key").isNotEmpty() }.associateByTo(LinkedHashMap()) { it.str("key") }
        for (o in kept.values) {
            val key = o.str("key")
            if (key !in present) {
                if (posts || !key.startsWith("ann:")) o.put("gone", true)
                continue
            }
            o.remove("gone")
            val now = present[key] ?: continue
            if (now.text != o.str("text")) {
                // other words from the same HTML = the app reads it differently now: not an edit of the lecturer's
                if (now.hash != o.optInt("h")) {
                    val earlier = o.optJSONArray("earlier")?.objs().orEmpty() + JSONObject().put("text", o.str("text")).put("at", o.optLong("at"))
                    o.put("earlier", JSONArray(if (earlier.size <= MAX_EARLIER) earlier else earlier.take(1) + earlier.takeLast(MAX_EARLIER - 1)))
                    // an answer from before "of" was stored was to the words being replaced
                    if (o.str("verdict").isNotEmpty() && !o.has("of")) o.put("of", o.str("text").hashCode())
                    o.put("at", now.at).remove("rows")
                } else if (o.has("of") && o.optInt("of") == o.str("text").hashCode()) o.put("of", now.text.hashCode())
                o.put("text", now.text).put("cut", now.cut)
            }
            o.put("title", now.title).put("url", now.url).put("h", now.hash)
        }
        for (s in said) {
            val key = s.str("key")
            if (key in kept) continue
            kept[key] = JSONObject(s.toString()).also { o -> present[key]?.let { o.put("h", it.hash) } }
        }
        if (kept.isEmpty()) courses.remove("$cid")
        else courses.put("$cid", JSONObject().put("code", code)
            .put("notes", JSONArray(kept.values.sortedByDescending { it.optLong("at") }.take(MAX_PER_COURSE))))
        write(ctx, all)
    }

    @Synchronized
    fun list(ctx: Context, st: State): List<Entry> {
        val courses = load(ctx, st).getJSONObject("courses")
        return courses.keys().asSequence().toList().flatMap { cid ->
            val c = courses.optJSONObject(cid)
            notes(c).mapNotNull { entry(cid.toLongOrNull() ?: 0L, c!!.str("code"), it) }
        }.sortedByDescending { it.at }
    }

    private fun entry(cid: Long, code: String, o: JSONObject): Entry? {
        if (o.str("key").isEmpty() || o.str("text").isEmpty()) return null
        return Entry(cid, code, o.str("key"), o.str("title"), o.str("url"), o.str("text"), o.optLong("at"), o.optBoolean("cut"),
            o.optBoolean("gone"), o.str("verdict"), o.optLong("on"), o.optJSONArray("rows")?.strs().orEmpty(),
            o.optJSONArray("earlier")?.objs().orEmpty().map { it.optLong("at") to it.str("text") },
            o.has("of") && o.optInt("of") != o.str("text").hashCode())
    }

    /** Your answer to the note with this wording, and what was asked. Returns undo. */
    // shortcut: read and written on the main thread when you tap an answer; move off it if the file grows past a few MB
    @Synchronized
    fun answer(
        ctx: Context, st: State, cid: Long, url: String, text: String, verdict: String, now: Long, rows: (Entry) -> List<String>,
    ): () -> Unit {
        fun find(all: JSONObject) = notes(all.getJSONObject("courses").optJSONObject("$cid"))
            .firstOrNull { it.str("url") == url && it.str("text") == text }
        val all = load(ctx, st)
        val o = find(all) ?: return {}
        val entry = entry(cid, "", o) ?: return {}
        val before = listOf("verdict", "on", "rows", "of").associateWith { o.opt(it) }
        o.put("verdict", verdict).put("on", now).put("rows", jarr(rows(entry))).put("of", text.hashCode())
        write(ctx, all)
        return { restore(ctx, st, ::find, before) }
    }

    @Synchronized
    private fun restore(ctx: Context, st: State, find: (JSONObject) -> JSONObject?, before: Map<String, Any?>) {
        val all = load(ctx, st)
        val o = find(all) ?: return
        for ((k, v) in before) if (v == null) o.remove(k) else o.put(k, v)
        write(ctx, all)
    }

    /** Forgets the notes of courses not in [courses] any more. */
    @Synchronized
    fun prune(ctx: Context, st: State, courses: Set<Long>) {
        if (!file(ctx).exists()) return
        val all = load(ctx, st)
        val held = all.getJSONObject("courses")
        held.keys().asSequence().toList().filter { (it.toLongOrNull() ?: 0L) !in courses }.forEach { held.remove(it) }
        write(ctx, all)
    }

    /** Log out, or another account (Work.forget). */
    @Synchronized
    fun forget(ctx: Context) {
        file(ctx).delete()
        File(file(ctx).path + ".tmp").delete()
    }
}
