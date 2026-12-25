package my.spectrum.notify

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/** History shown on the main screen: every notification sent (with its link buttons), plus short system lines. */
object NotifyLog {
    private const val MAX = 200

    data class Entry(
        val ts: Long,
        val kind: String,
        val title: String,
        val body: String,
        val buttons: List<Pair<String, String>> = emptyList(),
        /** Wall-clock seconds for display/unread; ts is only a unique id. Old records have no "at" and fall back to ts. */
        val at: Long = ts,
        /** How many times this repeated sys line has fired (1 = once). */
        val n: Int = 1,
    )

    /**
     * The signed-in account's history, console-<userid>.json, so a login as someone else moves nothing (console.json
     * while no id is known). What an earlier version left in console.json becomes the first known account's, once.
     * Files never go into a backup (allowBackup is off, the export is prefs only). Ask once per read and write: the
     * account can change in between.
     */
    @Synchronized
    private fun file(ctx: Context): File {
        val dir = ctx.applicationContext.filesDir
        val plain = File(dir, "console.json")
        val id = Work.userid(ctx)
        if (id == 0L) return plain
        val own = File(dir, "console-$id.json")
        // a rename that fails leaves it shown from where it is
        return if (!own.exists() && plain.exists() && !plain.renameTo(own)) plain else own
    }

    /** Takes over console.json for the account signed in now, before another one is saved. */
    fun claim(ctx: Context) { file(ctx) }

    private fun readArr(f: File): JSONArray =
        try { JSONArray(f.readText()) } catch (e: Exception) { JSONArray() }

    /** Changes whenever the history file changes; lets the screen skip re-reading it. */
    fun stamp(ctx: Context): Long = file(ctx).let { it.lastModified() * 31 + it.length() }

    @Synchronized
    fun add(
        ctx: Context,
        kind: String,
        title: String,
        body: String = "",
        buttons: List<Pair<String, String>> = emptyList(),
    ): Long {
        val f = file(ctx)
        val old = readArr(f)
        val last = old.optJSONObject(old.length() - 1)
        // sys lines repeat every poll (Check OK, or the same failure while the host is down):
        // collapse into the previous one, keeping the latest text and a repeat count.
        val collapse = kind == "sys" && last != null && last.optString("kind") == "sys" &&
            (title == last.optString("title") || (title == "Check OK" && last.optString("title") == "Check OK") ||
                (title.startsWith("Check failed") && last.optString("title").startsWith("Check failed")))
        val end = if (collapse) old.length() - 1 else old.length()
        val out = JSONArray()
        for (i in maxOf(0, end - (MAX - 1)) until end) out.put(old.opt(i))
        // NanoTime, not wall-clock seconds: two notifications in the same poll second
        // would otherwise share an id (tap-to-open picks the wrong record, swipe deletes two).
        val ts = System.nanoTime()
        val bs = JSONArray()
        for ((l, u) in buttons.take(3)) if (u.isNotEmpty()) bs.put(JSONObject().put("l", l).put("u", u))
        val o = JSONObject().put("ts", ts).put("at", System.currentTimeMillis() / 1000)
            .put("kind", kind).put("title", title).put("body", body).put("buttons", bs)
        if (collapse) o.put("n", last.optInt("n", 1) + 1)
        out.put(o)
        try { f.writeText(out.toString()) } catch (e: Exception) { }
        return ts
    }

    /** System/debug line. Hidden while the debug toggle is off, except lines that matter. */
    fun sys(ctx: Context, text: String) {
        // shown even with debug off: check failures and login events (the user must know)
        val important = text.startsWith("Check failed") || text.startsWith("Last crash") ||
            text.startsWith("Logged in") || text.startsWith("Logged out") || text.startsWith("Token")
        if (!important && !Prefs(ctx).debugLog) return
        add(ctx, "sys", text)
    }

    @Synchronized
    fun entries(ctx: Context): List<Entry> =
        readArr(file(ctx)).objs().map { o ->
            val bs = (o.optJSONArray("buttons") ?: JSONArray()).objs().map { Pair(it.str("l"), it.str("u")) }
            Entry(o.optLong("ts"), o.str("kind"), o.str("title"), o.str("body"), bs, o.optLong("at", o.optLong("ts")), o.optInt("n", 1))
        }

    /** A tappable stretch of [Shown.text]. */
    data class Link(val from: Int, val to: Int, val url: String)
    data class Shown(val text: String, val links: List<Link>)

    // with a scheme or www., or a bare domain followed by a path (so "Lab5.zip" is not one, nor "Dr.Tan/Dr.Lim")
    private val URL_RE = Regex("""(?i)(?:https?://|www\.)[^\s<>"']+|(?<![\w@.-])(?:[a-z0-9-]+\.)+(?:com|org|net|edu|gov|my|sg|uk|io|co|me|ly|gl|gle|be|ee|app|dev|page|site|link)/[^\s<>"']*""")
    /** The app's own address lines: "  url" under the item it belongs to, or "  url  (label)". */
    private val OWN_LINE = Regex("""^ {2}(\S+)(?:  \((.*)\))?$""")

    /**
     * Saved text as it is shown: no web address. An address the app wrote under an item makes that item the link; one
     * in a lecturer's words reads "link". What is stored keeps the addresses (buttons are made from them).
     */
    fun shown(s: String): Shown {
        val out = StringBuilder()
        val links = ArrayList<Link>()
        var item: IntRange? = null   // the last written line with words, not linked yet
        fun full(u: String) = if (u.startsWith("http", true)) u else "https://$u"
        fun trimmed(u: String): String {
            var t = u.trimEnd('.', ',', ';', ':', '!', '?')
            while (t.endsWith(")") && t.count { it == ')' } > t.count { it == '(' } || t.endsWith("]")) t = t.dropLast(1).trimEnd('.', ',')
            return t
        }
        fun line(text: String, spans: List<Link>) {
            if (out.isNotEmpty()) out.append('\n')
            val at = out.length
            out.append(text)
            spans.forEach { links.add(Link(at + it.from, at + it.to, it.url)) }
            item = if (spans.isEmpty() && text.isNotBlank()) at until out.length else null
        }
        for (raw in s.lines()) {
            val own = OWN_LINE.matchEntire(raw)?.takeIf { URL_RE.matches(it.groupValues[1]) }
            if (own != null) {
                val url = full(own.groupValues[1])
                val label = own.groups[2]?.value?.let { URL_RE.replace(it, "link") }
                val above = item
                when {
                    label != null -> line("  $label", listOf(Link(2, 2 + label.length, url)))
                    above != null -> { links.add(Link(above.first, above.last + 1, url)); item = null }
                    else -> line("  link", listOf(Link(2, 6, url)))
                }
                continue
            }
            val text = StringBuilder()
            val spans = ArrayList<Link>()
            var done = 0
            for (m in URL_RE.findAll(raw)) {
                val url = trimmed(m.value)
                text.append(raw, done, m.range.first)
                spans.add(Link(text.length, text.length + 4, full(url)))
                text.append("link")
                done = m.range.first + url.length
            }
            text.append(raw, done, raw.length)
            line(text.toString(), spans)
        }
        return Shown(out.toString(), links)
    }

    /** Wall-clock seconds a record was created (for "X min ago" and unread marks). */
    fun atOf(e: Entry): Long = e.at

    @Synchronized
    fun remove(ctx: Context, ts: Long) {
        val f = file(ctx)
        val old = readArr(f)
        val out = JSONArray()
        for (i in 0 until old.length()) {
            val o = old.optJSONObject(i) ?: continue
            if (o.optLong("ts") != ts) out.put(o)
        }
        try { f.writeText(out.toString()) } catch (e: Exception) { }
    }

    @Synchronized
    fun clear(ctx: Context) { file(ctx).delete() }

    /** "Mark as done" flags: kept in prefs (not the log file) so Clear-all can't lose them. */
    private const val donePref = "notifDone"
    private fun doneSetFor(ctx: Context): MutableSet<String> =
        ctx.getSharedPreferences("health", Context.MODE_PRIVATE)
            .getStringSet(donePref, emptySet())!!.toMutableSet()

    // asked for every record of the Inbox: no copy of the set
    fun isDone(ctx: Context, ts: Long): Boolean =
        ctx.getSharedPreferences("health", Context.MODE_PRIVATE).getStringSet(donePref, emptySet())!!.contains(ts.toString())

    fun markDone(ctx: Context, ts: Long) {
        val s = doneSetFor(ctx); s.add(ts.toString())
        ctx.getSharedPreferences("health", Context.MODE_PRIVATE).edit().putStringSet(donePref, s).apply()
    }

    fun unmarkDone(ctx: Context, ts: Long) {
        val s = doneSetFor(ctx); s.remove(ts.toString())
        ctx.getSharedPreferences("health", Context.MODE_PRIVATE).edit().putStringSet(donePref, s).apply()
    }

    /** Hidden notifications ("Hide this (wrong?)"): excluded from the list. */
    private const val hiddenPref = "notifHidden"
    private fun hiddenSetFor(ctx: Context): MutableSet<String> =
        ctx.getSharedPreferences("health", Context.MODE_PRIVATE)
            .getStringSet(hiddenPref, emptySet())!!.toMutableSet()

    fun hide(ctx: Context, ts: Long) {
        val s = hiddenSetFor(ctx); s.add(ts.toString())
        ctx.getSharedPreferences("health", Context.MODE_PRIVATE).edit().putStringSet(hiddenPref, s).apply()
    }

    fun unhide(ctx: Context, ts: Long) {
        val s = hiddenSetFor(ctx); s.remove(ts.toString())
        ctx.getSharedPreferences("health", Context.MODE_PRIVATE).edit().putStringSet(hiddenPref, s).apply()
    }

    fun isHidden(ctx: Context, ts: Long): Boolean =
        ctx.getSharedPreferences("health", Context.MODE_PRIVATE).getStringSet(hiddenPref, emptySet())!!.contains(ts.toString())

    /**
     * Silence a deadline's SOURCE event so re-polls don't resurrect it ("dl:<eventId>" / "dn:<name>" keys).
     * [name], [course] and [due] (epoch seconds, 0 = not known) are kept for Settings' list of hidden tasks.
     */
    fun hideEvent(ctx: Context, key: String, name: String = "", course: String = "", due: Long = 0L) {
        val sp = ctx.getSharedPreferences("health", Context.MODE_PRIVATE)
        val s = sp.getStringSet("hiddenEvents", emptySet())!!.toMutableSet()
        s.add(key)
        val e = sp.edit().putStringSet("hiddenEvents", s)
        if (name.isNotEmpty()) e.putString("hiddenMeta", hiddenMeta(ctx).put(key, JSONObject().put("n", name).put("c", course).put("t", due)).toString())
        e.apply()
    }

    /** Undo of [hideEvent]. */
    fun unhideEvent(ctx: Context, key: String) {
        val sp = ctx.getSharedPreferences("health", Context.MODE_PRIVATE)
        val s = sp.getStringSet("hiddenEvents", emptySet())!!.toMutableSet()
        s.remove(key)
        sp.edit().putStringSet("hiddenEvents", s).putString("hiddenMeta", hiddenMeta(ctx).apply { remove(key) }.toString()).apply()
    }

    /** What each hidden key was: {"n": name, "c": course, "t": due (epoch s, 0 = not known)}. */
    fun hiddenMeta(ctx: Context): JSONObject =
        try { JSONObject(ctx.getSharedPreferences("health", Context.MODE_PRIVATE).getString("hiddenMeta", "{}")!!) } catch (_: Exception) { JSONObject() }

    fun setHiddenMeta(ctx: Context, m: JSONObject) =
        ctx.getSharedPreferences("health", Context.MODE_PRIVATE).edit().putString("hiddenMeta", m.toString()).apply()

    /** Remove debug-class sys lines (keeps Check failed / crash / login events). */
    @Synchronized
    fun purgeDebug(ctx: Context) {
        val f = file(ctx)
        val old = readArr(f)
        val out = JSONArray()
        for (i in 0 until old.length()) {
            val o = old.optJSONObject(i) ?: continue
            val t = o.optString("title")
            val keep = o.optString("kind") != "sys" ||
                t.startsWith("Check failed") || t.startsWith("Last crash") ||
                t.startsWith("Logged in") || t.startsWith("Logged out") || t.startsWith("Token")
            if (keep) out.put(o)
        }
        try { f.writeText(out.toString()) } catch (_: Exception) { }
    }
}
