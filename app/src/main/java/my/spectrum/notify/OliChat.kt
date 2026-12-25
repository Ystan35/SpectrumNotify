package my.spectrum.notify

/**
 * Oli's chat memory, shared by the full chat ([AssistantActivity]) and the floating owlet's sheet ([FloatingOli]):
 * a question asked in the sheet is still there in "Open full chat". Process memory only (rule 8: never written to
 * disk); a chat re-opened within [KEEP_MS] continues, older starts fresh.
 */
object OliChat {
    class Msg(
        val mine: Boolean, val text: String, val source: String = "",
        /** Oli's whole reply and the question it answered, so a re-shown answer keeps its buttons (Open Timetable, Wrong answer?). */
        val reply: Assistant.Reply? = null, val asked: String? = null,
    )

    val history = ArrayList<Msg>()
    /** The last question, for follow-ups. */
    var lastQ: String? = null
    /** Oli just asked "Where from?" for this destination. */
    var askFromTo: String? = null
    /** Oli asked for a missing part of this event sentence ("What time?"). */
    var eventDraft: String? = null
    /** The event Oli last added or talked about, for "it". */
    var lastEvent: Long? = null
    var at = 0L
    const val KEEP_MS = 10 * 60 * 1000L

    fun add(m: Msg) {
        history.add(m); at = System.currentTimeMillis()
        while (history.size > 6) history.removeAt(0)
    }

    /** True when the chat is recent enough to continue; otherwise it is cleared. */
    fun keepOrClear(now: Long = System.currentTimeMillis()): Boolean {
        val keep = now - at < KEEP_MS
        if (!keep) { history.clear(); lastQ = null; askFromTo = null; eventDraft = null }
        return keep
    }

    /** The question as Oli should get it: the answer to "Where from?" ("kk10") becomes "from kk10 to kps". */
    fun withContext(q: String): String {
        // the answer to "What time?" / "What's it called?" joins the event sentence; a new question does not
        eventDraft?.let { d -> if (!Assistant.startsNew(q)) return "$d. ${q.trim()}" }
        val dest = askFromTo ?: return q
        if (Regex("""\bto\b""", RegexOption.IGNORE_CASE).containsMatchIn(q)) return q
        return (if (q.trim().startsWith("from ", true)) q.trim() else "from ${q.trim()}") + " to $dest"
    }

    /** Keeps the AI's answer to a question asked again. It takes the place of Oli's open question ("Where from?"). */
    fun aiAnswered(q: String, r: Assistant.Reply) {
        if (!r.aiFailed) { askFromTo = null; eventDraft = null }
        add(Msg(false, r.text, r.source, r, q))
    }

    /** Keeps an answered question and its reply (a password-looking question is never kept, not even as context). */
    fun answered(asked: String, r: Assistant.Reply) {
        lastQ = if (r.maskQuestion) null else asked
        askFromTo = r.askFromTo
        eventDraft = r.askEvent
        add(Msg(true, if (r.maskQuestion) "••••••" else asked))
        add(Msg(false, r.text, r.source, r, if (r.maskQuestion) null else asked))
    }
}
