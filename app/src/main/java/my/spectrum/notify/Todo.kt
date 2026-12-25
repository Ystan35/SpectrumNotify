package my.spectrum.notify

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.time.LocalDate

/** The student's own to-do items, kept on the phone (SharedPreferences "todo"), one list per account: see [Work.ownKey]. */
object Todo {
    const val MAX_TEXT = 200

    /** [ticked] is when it was ticked off, in epoch seconds; null = still to do. */
    data class Item(val id: Long, val text: String, val added: LocalDate, val ticked: Long? = null)

    private fun sp(ctx: Context) = ctx.getSharedPreferences("todo", Context.MODE_PRIVATE)

    /** Where the signed-in account's list is saved. Ask once per read and write: the account can change in between. */
    @Synchronized
    fun key(ctx: Context): String = Work.ownKey(ctx, sp(ctx), "list")

    /** Every saved item, oldest first. Data that cannot be read counts as no items. */
    @Synchronized
    fun all(ctx: Context): List<Item> = load(ctx, key(ctx))

    private fun load(ctx: Context, key: String): List<Item> = try {
        JSONArray(sp(ctx).getString(key, "[]") ?: "[]").objs().mapNotNull(::read)
    } catch (e: Exception) { emptyList() }

    private fun read(o: JSONObject): Item? = try {
        val ticked = o.optLong("ticked").takeIf { it > 0 }
        ticked?.let { localDt(it) }   // an impossible time would make today() throw for the whole list
        Item(o.getLong("id"), o.getString("text"), LocalDate.parse(o.getString("added")), ticked)
    } catch (e: Exception) { null }

    private fun save(ctx: Context, key: String, items: List<Item>) {
        val list = jobjs(items.map {
            JSONObject().put("id", it.id).put("text", it.text).put("added", it.added.toString()).put("ticked", it.ticked ?: 0L)
        })
        sp(ctx).edit().putString(key, list.toString()).apply()
    }

    private fun change(ctx: Context, how: (List<Item>) -> List<Item>) {
        val key = key(ctx)
        save(ctx, key, how(load(ctx, key)))
    }

    /** Adds [text] as one line and returns the new item, or null when it is blank. */
    @Synchronized
    fun add(ctx: Context, text: String, day: LocalDate = LocalDate.now(zone())): Item? {
        var line = text.replace(Regex("\\s+"), " ").trim()
        if (line.isEmpty()) return null
        if (line.length > MAX_TEXT) line = line.take(MAX_TEXT - 1).dropLastWhile { it.isHighSurrogate() } + "…"
        val key = key(ctx)
        val old = load(ctx, key)
        // never an id used before, so a late "Undo" cannot hit a newer item
        val item = Item(maxOf(System.currentTimeMillis(), (old.maxOfOrNull { it.id } ?: 0L) + 1), line, day)
        // items ticked on an earlier day are never shown again, so they are dropped here
        save(ctx, key, today(old, day) + item)
        return item
    }

    /** Ticks the item off; one already ticked keeps its first time. */
    @Synchronized
    fun tick(ctx: Context, id: Long, now: Long = System.currentTimeMillis() / 1000) =
        change(ctx) { items -> items.map { if (it.id == id && it.ticked == null) it.copy(ticked = now) else it } }

    @Synchronized
    fun untick(ctx: Context, id: Long) = change(ctx) { items -> items.map { if (it.id == id) it.copy(ticked = null) else it } }

    @Synchronized
    fun remove(ctx: Context, id: Long) = change(ctx) { items -> items.filter { it.id != id } }

    /** Puts a removed item back where it was (oldest first, which is id order). */
    @Synchronized
    fun restore(ctx: Context, item: Item) = change(ctx) { items -> (items.filter { it.id != item.id } + item).sortedBy { it.id } }

    /** What the list shows on [date]: everything still to do, plus what was ticked that day. */
    fun today(items: List<Item>, date: LocalDate): List<Item> =
        items.filter { it.ticked == null || localDt(it.ticked).toLocalDate() == date }
}
