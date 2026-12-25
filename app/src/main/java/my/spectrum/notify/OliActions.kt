package my.spectrum.notify

import java.util.Locale

/**
 * What Oli reads out of a sentence when you ask it to DO something ("use this Teams link for WIX1003", "set my Occ for
 * GIG1017 to 2"). Plain functions, so they can be tested; Assistant adds the course lookup, the Yes step and the Undo.
 */
object OliActions {
    enum class LinkKind { MEETING, ATTENDANCE, UNKNOWN }

    class LinkAsk(val url: String, val kind: LinkKind)

    private val URL = Regex("""https://\S+""", RegexOption.IGNORE_CASE)

    /** The sentence without its web addresses: their letters must not be read as a course name ("zoom.us/j/abc"). */
    fun withoutUrls(q: String) = q.replace(URL, " ")
    private val MEETING_HOST = Regex("""(teams\.microsoft\.com|teams\.live\.com|zoom\.us|meet\.google\.com|webex\.com|whereby\.com)""", RegexOption.IGNORE_CASE)

    /** Words that say "change something" rather than "show me" ("give me the maya link" must stay a question). */
    private val DO_WORD = Regex("""\b(add|set|save|use|update|change|put|paste|switch|confirm|mark|here'?s|this is)\b|\bi'?m in\b|\bi am in\b|\bmy occ\b""", RegexOption.IGNORE_CASE)

    /** The link in the sentence and what it looks like; null when there is no link or the sentence does not ask for a change. */
    fun linkAsk(q: String): LinkAsk? {
        if (!DO_WORD.containsMatchIn(q) || QUESTION.containsMatchIn(withoutUrls(q))) return null
        val url = URL.find(q)?.value?.trimEnd('.', ',', ')', '!', '?', ';') ?: return null
        val kind = when {
            "/mod/attendance/" in url -> LinkKind.ATTENDANCE
            MEETING_HOST.containsMatchIn(url) -> LinkKind.MEETING
            else -> LinkKind.UNKNOWN
        }
        return LinkAsk(url, kind)
    }

    private val OCC = Regex("""\bocc(?:urrence)?\.?\s*(\d{1,2}[a-z]?)\b""", RegexOption.IGNORE_CASE)

    /** Verbs that really change an Occ; "my occ" or "this is" alone do not (they appear in plain questions). */
    private val OCC_VERB = Regex("""\b(set|change|switch|update|confirm|put)\b|\bi'?m in\b|\bi am in\b""", RegexOption.IGNORE_CASE)
    private val QUESTION = Regex("""\?|^\s*(when|where|what|which|who|how|why|should|is|are|can|could|do|does|did)\b""", RegexOption.IGNORE_CASE)

    /** "set my occ for gig1017 to 2": the word occ somewhere, and a number after "to" at the end. */
    private val OCC_TO = Regex("""\bto\s+(?:occ\.?\s*)?(\d{1,2}[a-z]?)\s*[.!]?\s*$""", RegexOption.IGNORE_CASE)
    private val OCC_WORD = Regex("""\bocc(?:urrence)?\b""", RegexOption.IGNORE_CASE)

    /** The Occ number asked for ("occ 2", "occ6", "occurrence 12a", "my occ for X to 2"), only when the sentence asks for a change; else null. */
    fun occAsk(q: String): String? {
        if (!OCC_VERB.containsMatchIn(q) || QUESTION.containsMatchIn(withoutUrls(q))) return null
        if (Regex("""\b(online|offline|in.?person|physical)\b""", RegexOption.IGNORE_CASE).containsMatchIn(q)) return null   // "set occ 2 tutorial to online" is a mode change
        OCC.find(q)?.let { return it.groupValues[1].lowercase(Locale.ROOT) }
        if (!OCC_WORD.containsMatchIn(q)) return null
        return OCC_TO.find(q.trim())?.groupValues?.get(1)?.lowercase(Locale.ROOT)
    }

    // ------------------------------------------------------------ the to-do list
    private const val LIST = """(?:(?:my|the)\s+)?(?:to[\s-]?do(?:[\s-]?list)?|list)"""
    private const val POLITE = """^\s*(?:(?:please|pls|can you|could you)\s+)?"""

    /** "add to my list: X" or "add X to my list". */
    private val TODO_ADD = Regex(POLITE + """(?:add|put)\s+(?:(?:to|on|in)\s+$LIST(?:\s*[:,]\s*|\s+)(.+?)|""" +
        """(.+?)\s+(?:to|on|in|onto|into)\s+$LIST(?:\s+(?:please|pls))?)\s*[.!?]*\s*$""", RegexOption.IGNORE_CASE)

    /** The whole sentence must ask for the list: "how many classes left today" is about classes. */
    private val TODO_LIST = Regex(POLITE + """(?:what(?:'s|s| is)?\s+(?:still\s+)?left(?:\s+for me)?(?:\s+to\s+do)?(?:\s+on\s+$LIST)?(?:\s+(?:for\s+)?today)?|""" +
        """what(?:'s|s| is)?\s+(?:on\s+)?$LIST(?:\s+(?:for\s+)?today)?|""" +
        """what\s+(?:else\s+)?(?:do i|have i)\s+(?:still\s+)?(?:have|need|got)\s+(?:left\s+)?to\s+do(?:\s+today)?|""" +
        """(?:(?:show|open|see|view|check|read)(?:\s+me)?\s+)?(?:my|the)\s+(?:to[\s-]?do(?:[\s-]?list)?|list)|""" +
        """to[\s-]?do(?:[\s-]?list)?)\s*[?.!]*\s*$""", RegexOption.IGNORE_CASE)

    /** "done with X", "I've finished X". */
    private val TODO_FINISHED = Regex("""^\s*(?:(?:i\s*am|i'?m|i(?:'ve|\s+have)?|ok|okay)\s+)?(?:(?:already|just)\s+)?""" +
        """(?:done|finished)(?:\s+with)?\s+(.+?)\s*[.!]*\s*$""", RegexOption.IGNORE_CASE)
    /** "tick off X", "mark X as done". */
    private val TODO_MARK = Regex(POLITE + """(?:(?:tick|cross)\s+off\s+(.+?)|(?:mark|tick|cross)\s+(.+?)\s+(?:as\s+)?(?:done|off|finished|completed?))""" +
        """\s*[.!?]*\s*$""", RegexOption.IGNORE_CASE)
    private val TODO_FILLER = setOf("the", "a", "an", "my", "with", "task", "item", "to", "on", "off", "for", "of", "and", "it", "this", "that", "from", "list", "todo")

    private fun plain(q: String) = q.replace('’', '\'')
    private fun words(s: String) = plain(s).lowercase(Locale.ROOT).split(Regex("""[^\p{L}\d]+""")).filter { it.isNotEmpty() }
    private fun said(m: MatchResult?) = m?.groupValues?.drop(1)?.firstOrNull { it.isNotBlank() }?.trim()

    private val NO_ITEM = setOf("list", "please", "pls", "it", "this", "that")

    /** What to put on the list, as typed; null when the sentence does not ask for that, or names nothing to add. */
    fun todoAdd(q: String): String? =
        said(TODO_ADD.find(q))?.takeUnless { what -> words(what).let { w -> w.isNotEmpty() && w.all { it in NO_ITEM } } }

    fun todoList(q: String): Boolean = TODO_LIST.containsMatchIn(plain(q))

    /** The words naming what was finished; null when the sentence does not say something is done. */
    fun todoDone(q0: String): String? {
        val q = plain(q0.trim())
        return said(TODO_MARK.find(q)) ?: if (q.endsWith("?")) null else said(TODO_FINISHED.find(q))
    }

    /** Is every word of [what] (little words aside) in [task]? A longer word may be its start ("calc" → calculator). */
    fun namesTask(what: String, task: String): Boolean {
        val wanted = words(what).filter { it !in TODO_FILLER }
        val have = words(task)
        return wanted.isNotEmpty() && wanted.all { w -> have.any { it == w || (w.length >= 4 && it.startsWith(w)) } }
    }
}
