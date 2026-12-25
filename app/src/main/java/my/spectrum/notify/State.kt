package my.spectrum.notify

import android.content.Context
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.concurrent.locks.ReentrantLock

/** Same idea as state.json in the Python bot: what was already seen/sent, plus cached calendar data. */
class State(ctx: Context, private val shared: Boolean = false) {
    private val f = File(ctx.applicationContext.filesDir, "state.json")
    val j: JSONObject = try { JSONObject(f.readText()) } catch (e: Exception) { JSONObject() }

    /** Saved links by course id, parsed once. Read it from [readOnly] only: a later change of [j] is not seen. */
    internal val links: Map<String, List<Links.Link>> by lazy { Links.linksFromJson(j.optJSONObject("links") ?: JSONObject()) }

    fun strings(k: String): MutableSet<String> {
        val a = j.optJSONArray(k) ?: return LinkedHashSet<String>()
        return LinkedHashSet(a.strs())
    }

    fun putStrings(k: String, v: Collection<String>) {
        check(!shared) { "State.readOnly() is shared: read a State(ctx) of your own to change it" }
        j.put(k, jarr(v))
    }

    fun save() {
        check(!shared) { "State.readOnly() is shared: read a State(ctx) of your own to save it" }
        val text = j.toString()
        // the same text is not written again: the new file time alone made every screen parse and build all over.
        // Compared with the file itself, so another writer's change in between is written over as before
        if (try { f.readText() == text } catch (_: IOException) { false }) return
        val tmp = File(f.path + ".tmp")
        tmp.writeText(text)
        // not File.renameTo: on Windows it returns false when state.json exists, and what was sent is forgotten.
        // A failed replace keeps the old file and does not crash the caller, as before.
        try {
            Files.move(tmp.toPath(), f.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
        } catch (_: IOException) { }
        // a write within the same millisecond at the same length keeps the stamp: the shared copy is read again anyway
        synchronized(Companion) { ro = null }
    }

    companion object {
        val lock = ReentrantLock()
        private var ro: State? = null
        private var roStamp = 0L

        /**
         * One shared copy for read-only hot paths (the link resolver ran once per class and parsed the whole file,
         * ~0.5 MB, each time); read again when the file changes. Never put() into it or save() it.
         */
        fun readOnly(ctx: Context): State = synchronized(this) {
            val f = File(ctx.applicationContext.filesDir, "state.json")
            val stamp = f.lastModified() * 31 + f.length()
            ro?.takeIf { stamp == roStamp } ?: State(ctx, shared = true).also { ro = it; roStamp = stamp }
        }
    }
}
