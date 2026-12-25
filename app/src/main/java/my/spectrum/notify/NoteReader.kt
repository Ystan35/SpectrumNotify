package my.spectrum.notify

import java.time.LocalDate
import java.time.temporal.ChronoUnit
import java.util.Locale
import kotlin.math.abs

/**
 * What a lecturer's note says about class modes, tests, exams and deadlines, read by plain rules on the phone.
 * Precision first: a line that is contradictory or only half understood gives nothing and sets [Reading.unread].
 */
object NoteReader {
    enum class Kind { CLASS, TEST, EXAM, DUE }

    /** One thing a note says about one date. */
    data class Finding(
        val kind: Kind,
        val date: LocalDate,
        val lecture: Boolean?,     // CLASS: true lecture, false tutorial or lab, null not said
        val mode: String,          // CLASS: "online", "recorded", "inperson" or "none" (cancelled); else ""
        val start: Int?,           // minutes after midnight; null not said
        val end: Int?,
        val title: String,         // "Test 2", "Midterm exam", "Final exam", "Lab Assignment (Lab 9)"; CLASS: ""
        val place: String,         // as written, "" not said
        val words: String,         // the lecturer's own line or sentence, at most 300 characters
    )

    /** What a note takes back or speaks of without being understood: an older note must not stand for it any more. */
    data class Gone(val kind: Kind, val date: LocalDate?, val lecture: Boolean?, val title: String, val words: String)

    /** A class mode said of a teaching week with no date: [Notes] finds the week's days and your classes on them. */
    data class Weekly(val week: Int, val lecture: Boolean?, val mode: String, val words: String)

    /**
     * [findings] by date; [unread] = it talks about how or when classes or tests are, but not everything in it was
     * understood: [unclear] has those sentences (empty when the reader failed on the whole text).
     */
    data class Reading(val findings: List<Finding>, val unread: Boolean, val gone: List<Gone> = emptyList(), val unclear: List<String> = emptyList(),
                       val weeks: List<Weekly> = emptyList())

    /** [text] is plain text with line breaks; [written] is the day the note was posted or first seen, for dates without a year. */
    fun read(text: String, written: LocalDate): Reading =
        runCatching { Reader(written).read(text) }.getOrElse { Reading(emptyList(), true) }

    /**
     * Whether [words] speaks only of dates and teaching weeks before [today]; [weekOver] says whether a week of the
     * semester is.
     */
    fun over(words: String, written: LocalDate, today: LocalDate, weekOver: (Int) -> Boolean): Boolean {
        if (GOES_ON.containsMatchIn(words)) return false
        val found = runCatching { Reader(written).dates(words) }.getOrNull() ?: return false
        val weeks = WEEKS.findAll(words).flatMap { m -> NUMBERS.findAll(m.value).map { it.value.toInt() } }.toList()
        if (found.broken || found.days.isEmpty() && weeks.isEmpty()) return false
        return found.days.all { it.date < today } && weeks.all(weekOver)
    }

    // ------------ "NFTF for week 11": read only when nothing else is in the sentence, so a "not" or a doubt stops it

    private val WEEK_SAID = Regex("""(?i)\b(?:weeks?|minggu(?:\s+ke)?)[\s-]*(\d{1,2})""" +
        """(?:\s*(&|and\b|dan\b|,|-|to\b)\s*(?:(?:week|minggu)\s*)?(\d{1,2}))?\b""")
    private val GREETING = Regex("""(?i)^\W*(?:dear|hi|hello)\s+(?:all|students|everyone)\b""")
    private val WEEK_FILLER = Regex("""(?i)\b(?:for|in|on|of|during|the|this|our|all|a|an|will|shall|be|is|are|held|conducted|delivered|done|""" +
        """run|fully|as|via|mode|we|have|also|pada|akan|secara|di|diadakan|dijalankan|dibuat)\b""")
    private val WILL_RECORD = Regex("""(?i)\b(?:will|shall|akan)\b.*\b(?:recorded|dirakam)""")

    /** [s] has no date; null = it names a week and a mode but is not clear enough to use. */
    private fun weekly(s: String, words: String): List<Weekly>? {
        val said = WEEK_SAID.findAll(s).singleOrNull() ?: return null
        val (first, join, second) = said.destructured
        val a = first.toInt()
        val b = second.toIntOrNull()
        // a range of more than two weeks
        if (b != null && (join == "-" || join.equals("to", true)) && b != a + 1) return null
        var left = WEEK_SAID.replace(GREETING.replace(s, " "), " ")
        if (WILL_RECORD.containsMatchIn(left)) return null
        val modes = MODE.findAll(left).map { m ->
            when {
                IS_REC.matches(m.value) -> "recorded"
                IS_ONL.matches(m.value) -> "online"
                IS_PERSON.matches(m.value) -> "inperson"
                IS_SYNC.matches(m.value) -> "sync"
                IS_HYBRID.matches(m.value) -> "hybrid"
                IS_APP.matches(m.value) -> "app"
                m.value.equals(FAR, true) -> FAR
                else -> "none"
            }
        }.toMutableSet()
        if (modes.remove(FAR) && "recorded" !in modes) modes.add("online")
        val app = modes.remove("app")
        val sync = modes.remove("sync")
        if (app && modes.isEmpty() || sync && (app || "recorded" in modes)) modes.add("online")
        val lecture = LECTURE.containsMatchIn(left)
        val tutorial = TUTORIAL.containsMatchIn(left)
        for (r in listOf(MODE, JOINED, LECTURE, TUTORIAL, CLASSES, WEEK_FILLER)) left = r.replace(left, " ")
        val mode = modes.singleOrNull()?.takeIf { it != "hybrid" } ?: return null
        if ('?' in s || left.any { it.isLetterOrDigit() }) return null
        return listOfNotNull(a, b).distinct().map { Weekly(it, if (lecture == tutorial) null else lecture, mode, words) }
    }

    private val GOES_ON = Regex("""(?i)\b(?:onwards?|from|starting|beginning|since|mulai|seterusnya|until further notice)\b""")
    private val WEEKS = Regex("""(?i)\b(?:weeks?|minggu)\s*\d{1,2}(?:\s*(?:-|–|to|and|&|,)\s*\d{1,2}(?!\d|\s*(?:%|[a-z])))*""")
    private val NUMBERS = Regex("""\d{1,2}""")

    // ------------------------------------------------------------ HTML

    private val HIDDEN = Regex("""(?is)<!--.*?-->|<(script|style)\b[^>]*>.*?</\1\s*>|<![^>]*>|<\?[^>]*>""")
    private val TAG = Regex("""<(/?)([a-zA-Z][a-zA-Z0-9:-]*)(?:[^<>"']++|"[^"]*+"|'[^']*+')*+>""")
    private val BLOCKS = setOf("address", "article", "aside", "blockquote", "br", "caption", "dd", "div", "dl", "dt", "figure", "footer",
        "h1", "h2", "h3", "h4", "h5", "h6", "header", "hr", "li", "nav", "ol", "p", "pre", "section", "table", "tbody", "tfoot", "thead", "ul")
    private val ROW = Regex("\u0002([^\u0002\u0003]*)\u0003")
    private val MARKS = Regex("[\u0001-\u0003]")
    private val SPACES = Regex("""[\s\p{Zs}]+""")
    private val INVISIBLE = Regex("[\u00AD\u200B-\u200F\u2060\uFEFF]")

    /** Moodle HTML to plain text: a line for each block, list item, table row and <br>; entities decoded; links keep only their words. */
    fun plain(html: String): String {
        var s = SPACES.replace(HIDDEN.replace(MARKS.replace(html, " "), " "), " ")
        s = TAG.replace(s) { m ->
            val close = m.groupValues[1] == "/"
            when (m.groupValues[2].lowercase(Locale.ROOT)) {
                "tr" -> if (close) "\u0003" else "\u0002"
                "td", "th" -> if (close) "\u0001" else ""
                in BLOCKS -> "\n"
                else -> ""
            }
        }
        // a row with two cells or more is one line; a one-cell (layout) table keeps its lines
        s = ROW.replace(s) { m ->
            val cells = m.groupValues[1].split('\u0001').map { it.replace('\n', ' ').trim() }.filter { it.isNotEmpty() }
            "\n" + (if (cells.size > 1) cells.joinToString(" | ") else m.groupValues[1]) + "\n"
        }
        return INVISIBLE.replace(unesc(MARKS.replace(s, "\n")), "").lines()
            .map { SPACES.replace(it, " ").trim() }.filter { it.isNotEmpty() }.joinToString("\n")
    }

    // ------------------------------------------------------------ dates and times

    private const val WD = """(?:(?i:monday|tuesday|wednesday|thursday|friday|saturday|sunday|isnin|selasa|rabu|khamis|jumaat|sabtu|ahad)|""" +
        """Mon|Tues?|Wed|Thu(?:rs?)?|Fri|Sat|Sun|MON|TUE|WED|THU|FRI|SAT|SUN)"""
    private const val ORD = """(?:\s?(?i:st|nd|rd|th|hb)\b)?"""
    private const val MONTH = """(?i:jan(?:uary|uari)?|feb(?:ruary|ruari)?|march|mar|mac|apr(?:il)?|may|mei|june?|july|julai|jul|""" +
        """august|aug|ogos|sep(?:t(?:ember)?)?|oct(?:ober)?|okt(?:ober)?|nov(?:ember)?|dec(?:ember)?|dis(?:ember)?)"""
    private val MONTHS = mapOf("jan" to 1, "feb" to 2, "mar" to 3, "mac" to 3, "apr" to 4, "may" to 5, "mei" to 5, "jun" to 6, "jul" to 7,
        "aug" to 8, "ogo" to 8, "sep" to 9, "oct" to 10, "okt" to 10, "nov" to 11, "dec" to 12, "dis" to 12)
    private val DAYS = mapOf("mon" to 1, "tue" to 2, "wed" to 3, "thu" to 4, "fri" to 5, "sat" to 6, "sun" to 7,
        "isn" to 1, "sel" to 2, "rab" to 3, "kha" to 4, "jum" to 5, "sab" to 6, "aha" to 7)

    private val WEEKDAY = Regex("""\b($WD)s?\b""")
    /** 28/12/26, 28.12.2026, 28-12-2026: day first. */
    private val NUMERIC = Regex("""(?<![\d./:])(\d{1,2})([/.\-])(\d{1,2})\2(\d{4}|\d{2})(?![\d/]|\.\d)""")
    private val TEXTUAL = Regex("""(?<![\d./:])\b(\d{1,2})$ORD(?:\s*\(\s*$WD\s*\))?(?:\s+of\s+|\s*-?\s*)($MONTH)\b\.?""" +
        """(?:\s*[,-]?\s*(20\d\d|'\d\d)(?!\d|:\d))?""")
    /** The day numbers before "Dec" in "21 or 24 Dec", "5 & 7 Jan", "20-24 December". */
    private val LIST_DAY = Regex("""(?<![\d./:])\b(\d{1,2})$ORD(?:\s*\(\s*$WD\s*\))?\s*""" +
        """(,\s*(?:and\b|or\b|&)|,|&|/|-|\b(?:and|or|dan|atau|to|hingga|until)\b)\s*$""").toPattern()
    private val LIST_WORD = Regex("""(?i),?\s*(?:&|and|or|dan|atau)|to|hingga|until""")
    /** A number after one of these is that thing's number, not a day of the month. */
    private val COUNTED = Regex("""(?i)\b(test|quiz|kuiz|ujian|exam|chapter|bab|week|minggu|assignment|tugasan|project|projek|exercise|group|""" +
        """kumpulan|occ|room|bilik|hall|dewan|level|topic|part|no|number|lecture|kuliah|tutorial|lab|class)s?\.?\s*#?\s*$""")
    private val CLASS_NOUN = setOf("lecture", "kuliah", "tutorial", "lab", "class")
    private val RANGE = Regex("""(?i)\s*(?:-|to|until|till|hingga|sampai)\s*""")
    private val WEEK_HEAD = Regex("""(?i)\b(?:week|minggu)\s*\d{1,2}\s*[(,:\[-]*\s*$""")
    private val WEEKDAY_NUMBER = Regex("""\b(?:($WD),?\s*(\d{1,2})$ORD|(\d{1,2})$ORD\s*\(\s*($WD)\s*\))(?![\d./]|:\d|\s*(?i:am|pm))""")
    private val MONTH_FIRST = Regex("""\b(?:(?i:january|february|march|april|june|july|august|september|october|november|december|""" +
        """januari|februari|ogos|oktober|disember|jan|feb|apr|aug|sept?|oct|nov|dec)|May)\b\.?\s*\d{1,2}\b""")
    /** 4/1 and 28-12 without a year, 2026-12-28: dates in a form that is not read. */
    private val OTHER_DATE = Regex("""(?<![\d/-])(?:\d{1,2}/\d{1,2}|\d{4}-\d{1,2}-\d{1,2})(?![\d/-])|""" +
        """(?<![\d./:-])(?:1[3-9]|2\d|3[01])-(?:0?[1-9]|1[0-2])(?![\d/-]|[.:]\d)""")
    private val BOUND_BEFORE = Regex("""(?i)\b(before|after|until|till|since|sebelum|selepas|sehingga|starting|beginning|mulai|from|not(?:\s+(?:be|being|due|held))*|won't(?:\s+(?:be|being))?|no longer|tidak|bukan|w\.?e\.?f\.?)""" +
        """\s+(?:(?:on|from|the|pada)\s+)?(?:$WD,?\s+)?\(?\s*$""")
    private val BOUND_AFTER = Regex("""(?i)^\s*\)?\s*(?:and\s+)?(?:onwards?|seterusnya)\b""")

    private const val AP = """(?:(?:a\.?m\.?|p\.?m\.?|pagi|petang|malam|tengah ?hari|noon)(?![a-z]))"""
    private val TIME = Regex("""(?i)(?<![\d.:/])(\d{1,2})(?:[.:](\d{2}))?(?!\d)\s*($AP)?""" +
        """(?:\s*(?:-|\bto\b|\buntil\b|\btill\b|\bhingga\b|\bsampai\b)\s*(\d{1,2})(?:[.:](\d{2}))?(?!\d)\s*($AP)?)?(?![\d/%])""")
    private val PARENS = Regex("""\([^()]*\)""")

    // ------------------------------------------------------------ words

    private val NOT_KIND = Regex("""(?i)\b(?:lab(?:oratory)?|tutorial|lecture)\s+(?:assignment|report|test|quiz|exercise|sheet|question|link|note|slide|material|attendance|registration)s?""" +
        """(?:\s*\([^()]{0,30}\))?|\bcomputer\s+lab\b|\bmakmal\s+komputer\b|\b(?:in|at|di)\s+(?:the\s+)?(?:lab|makmal)\b|""" +
        """\blecture\s+(?:hall|theatre|room)\b|\b(?:dewan|bilik)\s+(?:kuliah|tutorial)\b|""" +
        """\bclass\s+(?:test|quiz|note|slide|sheet|material|rep(?:resentative)?|registration|participation|attendance)s?\b""")
    private val A_PLACE = Regex("""(?i)^(?:in|at|di)\b|hall|theatre|room|dewan|bilik|comput|komput""")
    /** In a table row "Tutorial 8" is the sheet's number, not the kind of the class. */
    private val NUMBERED = Regex("""(?i)\b(?:tutorials?|labs?|lectures?|kuliah)\s*\d{1,2}\b""")
    private const val AND = """\s*(?:and\b|dan\b|&|/|\+)\s*"""
    /** "lecture and tutorial", "lecture/tutorial": what is said is said of both. */
    private val JOINED = Regex("""(?i)\b(?:lectures?|kuliah)$AND(?:tutorials?|labs?)\b|\b(?:tutorials?|labs?)$AND(?:lectures?|kuliah)\b""")
    private val LECTURE = Regex("""(?i)\b(?:lectures?|kuliah)\b""")
    private val L_ALONE = Regex("""(?:^|[\[(|:,])\s*L\s*(?=$|[\])|:,])""")
    private val TUTORIAL = Regex("""(?i)\b(?:tutorials?|labs?|laboratory|makmal|amali)\b""")
    private val CLASSES = Regex("""(?i)\b(?:class(?:es)?|kelas)\b""")
    private const val CLASS_WORDS = """(?:class(?:es)?|lectures?|tutorials?|labs?|kelas|kuliah)"""
    /** "the slides for the lecture": the class word (group 1) belongs to something else. */
    private val PART_OF = Regex("""(?i)\b(?:(?:tests?|quiz(?:zes)?|kuiz|ujian|exam(?:ination)?s?|attendance|slides?|materials?|notes?|links?|""" +
        """activit(?:y|ies)|questions?|assignments?|videos?|recordings?|rakaman|""" +
        """consultations?|discussions?|briefings?|revision|meetings?|perbincangan|taklimat|kehadiran|nota|slaid)\b[^.,;:|()]{0,40}?\b(?:for|of|during|in|semasa|untuk|bagi)\s+""" +
        """(?:(?:the|our|this|your)\s+)?|(?:kehadiran|nota|slaid|bahan|perbincangan|taklimat)\s+)($CLASS_WORDS)\b""")
    private val EXTRA = Regex("""(?i)\b(?:extra|additional|replacement|make[- ]?up|tambahan|ganti(?:an)?)\s+(?:(?:online|physical)\s+)?$CLASS_WORDS\b|""" +
        """\b(?:class|kelas|kuliah|tutorial|lab)\s+(?:tambahan|ganti(?:an)?)\b""")

    /** "attendance will be recorded" is about attendance alone. */
    private val TAKEN = Regex("""(?i)\b(?:attendance|marks?)\s+(?:\w+\s+){0,3}?(?:recorded|taken)\b|\brecord(?:ed)?\s+(?:your\s+)?attendance\b""")
    /** "will be recorded": a live class that is recorded, not a class that is not held live. */
    private val LIVE_RECORDED = Regex("""(?i)\b(?:will|shall|is|are|be|being|akan)\s+(?:(?:be|being|also|all)\s+){0,3}(?:recorded|dirakam(?:kan)?)\b""" +
        """(?!\s+(?:videos?|lectures?|class(?:es)?|sessions?)\b)""")
    private val ONLINE_BEFORE = Regex("""(?i)\bonline[\s(-]+(?=(?:recorded|recording|asynchronous|async|self)\b)""")
    private val ONLINE_AFTER = Regex("""(?i)\b(asynchronous|async|recorded)[\s(-]+online\b""")
    private const val REC = """(?:pre-?recorded|recorded|recordings?|(?:a-?|non-?)synchronous(?:ly)?|async|self[- ]?stud(?:y|ies)|self[- ]?paced|rakaman|dirakam)"""
    /** A live class, online or in a room: says where only with another word. */
    private const val SYNC = """(?:synchronous(?:ly)?|sync)"""
    /** Not face to face: not in a room. Every spelling is written this way before the rules look. */
    private const val FAR = "nftf"
    private val NOT_IN_ROOM = Regex("""(?i)\b(?:nftf|non[- ]?(?:face[- ]?to[- ]?face|f2f))\b""")
    private const val ONL = """(?:online|on-line|dalam talian|atas talian|(?:secara )?maya|virtual(?:ly)?|live (?:on|via|in) (?:(?:ms|microsoft|google) )?(?:teams|meet|zoom))"""
    private const val PERSON = """(?:in[- ]?person|physical(?:ly)?|face[- ]?to[- ]?face|f2f|on[- ]campus|bersemuka|fizikal)"""
    private const val HYBRID = """(?:hybrid|hibrid|blended)"""
    private const val APP_NAME = """(?:(?:(?:ms|microsoft)\s+)?(?:teams|zoom)|google\s+meet|webex)"""
    private const val APP = """(?:(?:via|on|in|through|using|melalui|menerusi|di)\s+)?$APP_NAME"""
    private val IS_APP = Regex("""(?i)$APP""")
    /** What may be kept in an app: then the app says nothing of how the class is held. */
    private val APP_OWNER = Regex("""(?i)\b(?:record\w*|rakaman|slides?|slaid|links?|notes?|nota|materials?|videos?|tests?|quiz(?:zes)?|kuiz|""" +
        """ujian|exams?|attendance|kehadiran|groups?|files?|assignments?|submi\w+|upload\w*|posted)\b""")
    private val AND_BEFORE = Regex("""(?i)(?:\b(?:and|or|dan|atau)|&)\s+$""")
    private val FOR_CLASS = Regex("""(?i)^\s*+for\s+(?:the|our|this)\s+$CLASS_WORDS\b""")
    private const val OFF = """(?:cancel(?:l?ed|lation)?|dibatalkan|batal|tidak\s+(?:akan\s+)?(?:diadakan|dijalankan))"""
    private val IS_REC = Regex("""(?i)$REC""")
    private val IS_ONL = Regex("""(?i)$ONL""")
    private val IS_PERSON = Regex("""(?i)$PERSON""")
    private val IS_SYNC = Regex("""(?i)$SYNC""")
    private val IS_HYBRID = Regex("""(?i)$HYBRID""")
    /** Every word that says how, or whether, a class is held; "off" and "cancellation" count only when joined. */
    private val MODE = Regex("""(?i)\b(?:no\s+$CLASS_WORDS|tiada\s+(?:kelas|kuliah|tutorial|makmal|amali)|$REC|$ONL|$SYNC|$FAR|$PERSON|$HYBRID|""" +
        """cancel(?:l?ed|lation)|dibatalkan|batal|off|$APP)\b""")
    private val QUIET = Regex("""(?i)off|cancell?ation""")
    /** Mode words that are also the names of topics: set aside without a word. */
    private val TOPIC = Regex("""(?i)synchronous|async|physical|virtual|maya""")
    private val NEGATED = Regex("""(?i)\b(?:not|no longer|no more|never|non|isn't|aren't|won't|can't|cannot|tidak|bukan|without)\b""" +
        """(?:[\s-]+[\w']+){0,3}?[\s-]+(?:$REC|$ONL|$SYNC|$FAR|$PERSON|$OFF|$APP)\b|\bno\s+(?:online|physical|recorded|recording|in[- ]?person|face|f2f)\b""")

    /** "online instead of physical", "online, not physical": the second mode (not group 1) only stresses the first. */
    private val NOT_THE_OTHER = Regex("""(?i)\b($REC|$ONL|$SYNC|$FAR|$PERSON)(?:\s*,)?\s+(?:instead of|rather than|bukan|not)\s+(?:(?:a|the)\s+)?""" +
        """(?:$REC|$ONL|$SYNC|$FAR|$PERSON)\b""")

    // What may follow a mode word: it ends there, or goes on to when, where and why. "Physical & Data Link" does not.
    private const val AFTER_WORDS = """(?:via|on|in|through|using|at|for all|for occ|only|sahaja|this|today|tonight|tomorrow|as|instead|""" +
        // "online from next week" is not about the dated class
        """(?:next|from|starting)(?!\s+(?:next|week|the next|lecture|class|tutorial|lab))|until|till|seperti|pada|di|melalui|menerusi|due|because|since|kerana|ya|la|lah|too|also|(?:and|dan)\s+(?:on|via|in|through)|[db]k\s?\d+|dewan|bilik|room|hall|with\s+$APP_NAME)"""
    private const val AFTER_COLON = """(?:via|on|at|in|week|minggu|[db]k\s?\d+|room|hall|dewan|bilik|$APP_NAME)"""
    private const val NOT_A_TOPIC = """(?:please|sila|week|lecture|tutorial|lab|class|kelas|kuliah|room|dewan|bilik|occ|google|zoom|ms|microsoft|teams|[db]k\d*)"""
    private val DIRECT = Regex("""(?i)^[\s-]*+$CLASS_WORDS\b""")
    private const val ENDS = """(?:$|\d|[^\p{L}\p{N}\s&/+,:-]|$AFTER_WORDS\b|:\s*+(?=$|\d|$AFTER_COLON\b)|""" +
        // a comma or a dash starts a new thought, not another topic word or mode
        """(?:,|-(?=\s|$))\s*+(?!(?:$REC|$ONL|$SYNC|$FAR|$PERSON)\b)(?!(?-i:(?!(?i:$NOT_A_TOPIC)\b)\p{Lu}))|""" +
        // "face to face, recording will be posted later"
        """,\s*+(?=$REC\s+(?:will|is|are|can)\b))"""
    private val HELD = Regex("""(?i)^\s*+(?:$ENDS|(?:(?:[-&/+,:]\s*+|(?:and|or|dan|atau)\s++)?(?:$REC|$ONL|$SYNC|$FAR|$PERSON|$CLASS_WORDS|videos?|meetings?|""" +
        """learning|mode|sessions?|lessons?|self[- ]?study)\b\s*+)++$ENDS)""")
    /** Words that go with a mode in a table cell of its own. */
    private val MEDIA = Regex("""(?i)\b(?:videos?|meetings?|learning|lessons?)\b""")

    // ------------ what may stand between two words that belong together

    private val ROOM_OR_APP = Regex("""(?i)\b(?:[db]k\s?\d+|mm\s?\d+|examination hall|exam hall|(?:room|hall|dewan|bilik|auditorium)(?:\s+[a-z]?\d*[a-z]?\b)?|""" +
        """(?:(?:ms|microsoft) )?teams|google meet|google classroom|zoom|webex|spectrum)\b""")
    private const val SMALL = """on|at|from|to|for|the|this|our|all|next|a|an|will|be|is|are|held|conducted|delivered|done|run|fully|as|via|in|mode|""" +
        """changed|switched|pada|ini|akan|dibuat|buat|kita|kami|diadakan|dijalankan|secara|melalui|menerusi|ialah|adalah|di|only|also|sahaja|we|have|has|been|week|minggu|""" +
        """occs?|groups?|students|kumpulan|pelajar|$WD"""
    private val BETWEEN = Regex("""(?i)\b(?:$SMALL)\b""")
    /** Dates are blanked out: an "and" between two blanks joins two of them. */
    private val DATE_AND = Regex("""(?i)(?<=  )(?:and|or|dan|atau|&)(?=  )""")
    /** Between a class word and its mode. */
    private val CLASS_GAP = Regex("""(?i)\b(?:test|quiz)\s*\d+\s*,|\b(?:classes|class|sessions?|kelas|not|no longer|no more|no|never|tidak|bukan|""" +
        """isn't|aren't|won't|can't|cannot|being|shall|meet|it(?=\s+(?:will|is)\b))\b""")
    private const val WORK_WORDS = """date (?:and|&) time|on or before|take(?:s)? place|set|your|our|during|semasa|by|before|until|till|sebelum|sehingga|worth|starts?|starting|begins?|scheduled|there|it|sit|""" +
        """must|should|need|submit(?:ted|ting)?|submissions?|deadline|due|hand[- ]?in|hantar(?:kan)?|penghantaran|serah(?:an|kan)?|""" +
        """tarikh|akhir|tutup|closing|date|$CLASS_WORDS"""
    /** Between the name of a test or a piece of work and its date. */
    private val WORK_GAP = Regex("""(?i)\b(?:$WORK_WORDS)\b|\d+\s?%""")
    private val CLASS_THEN_THE = Regex("""(?i)\b(?:$CLASS_WORDS)\b.*\bthe\s+$|^[^\p{L}]*:\s*the\s+$""")
    /** A name goes on into a date, a verb or a mark, not into another noun: "Test 2 answers", "exam scripts". */
    private val NAME_END = Regex("""(?i)^\s*+(?:$|[^\p{L}\s]|(?:$SMALL|$WORK_WORDS|[db]k\s?\d+)\b)""")
    /** A name with no number must start the thought or follow one of these: "Unit test" is a topic. */
    private val NAME_START = Regex("""(?i)(?:^|[^\p{L}\p{N}\s-]|\b(?:$SMALL|$CLASS_WORDS|online|mid[- ]?term|final|written|physical|""" +
        """first|second|third|short|upcoming|there|have)\b)\s*+$""")
    private val NUMBERED_NAME = Regex("""(?i)\d|\b(?-i:II|III|IV)\b""")
    /** Not the test itself. */
    private val SPECIAL = Regex("""(?i)\b(?:special|missed|absent(?:ees?)?|make[- ]?up|replacement|tidak hadir|ganti(?:an)?)\b""")
    private val ASSIGNMENT = Regex("""(?i)assignment|project|report|essay|proposal|tugasan|projek|laporan|portfolio|reflection|exercise|worksheet|homework|case study""")

    private val AS_USUAL = Regex("""(?i)\b(?:as (?:usual|normal)|seperti biasa)\b""")
    private val CALLED_OFF = Regex("""(?i)\b(?:(?:will|shall) not|won't|not going to)\s+(?:be\s+)?(?:have|having|be|hold|holding|conduct(?:ing)?)\s+""" +
        """(?:(?:any|a|an|the|our)\s+)?$CLASS_WORDS\b|\bno more\s+$CLASS_WORDS\b|\btiada lagi\s+(?:kelas|kuliah)\b|""" +
        """\btidak\s+(?:akan\s+)?(?:diadakan|dijalankan)\b|""" +
        // the lecturer's own "I cannot hold it"; a student who cannot attend is not this
        """\b(?:i|we|saya|kami)(?:\s+(?:will|shall|am|are|would|be|akan)){0,2}\s+(?:not be able to|not able to|cannot|can't|unable to|""" +
        """won't be able to|tidak dapat|tak dapat)\s+(?:conduct|hold|have|give|deliver|mengadakan|menjalankan)\s+""" +
        """(?:(?:any|a|an|the|our|this)\s+)?$CLASS_WORDS\b""")
    /** A question or a condition: nothing is taken back by it. */
    private val ASKING = Regex("""(?i)\?\s*$|\bif\b|\b(?:cannot|can't|unable to)\s+attend\b|\btidak dapat hadir\b""")
    private const val SWITCHED_OFF = """(?:is|are|will be)\s+off\b(?!-|\s*campus)"""
    private val CANCEL = Regex("""(?i)\b(?:$OFF\b|$SWITCHED_OFF)""")
    /** A change that moves something: the date said before it is the old one. */
    private val MOVED = Regex("""(?i)\b(?:postpon\w+|reschedul\w+|moved|shifted|pushed|brought forward|extend\w+|ditunda|ditangguhkan|""" +
        """dipinda(?:hkan)?|dianjak|dilanjutkan)\b""")
    private val NEW_DATE = Regex("""(?i)\b(?:to|until|till|ke|kepada|hingga|sehingga)\s+(?:$WD,?\s+)?\(?\s*$""")
    private val OLD_DATE = Regex("""(?i)\b(?:from|dari)\s+(?:$WD,?\s+)?\(?\s*$""")

    private val CHANGED = Regex("""(?i)\b(?:postpon\w+|reschedul\w+|extend\w+|extension|dilanjutkan|tentative(?:ly)?|tbc|to be confirmed|will be confirmed|moved|shifted|pushed|""" +
        """brought forward|ditunda|ditangguhkan|dipinda(?:hkan)?|dianjak|instead|rather than|replac\w+|ganti(?:an)?|make[- ]?up|correction|pembetulan)\b""")
    private val UNSURE = Regex("""(?i)\b(?:not (?:yet )?(?:confirmed|final\w*)|not sure|unsure|belum pasti|changed from|except|excluding|kecuali|unless|jika|sekiranya|might|may be|""" +
        """maybe|previously|formerly|initially|originally|not be (?:held|conducted))\b|\bif\b(?!\s+(?:any\b|you (?:have|need)\b))|\?\s*$""")
    /** It points at another class than the dated one. */
    private val OTHER_CLASS = Regex("""(?i)\b(?:before|after|prior to|sebelum|selepas)\s+(?:(?:the|our|your)\s+)?(?:next\s+)?""" +
        """(?:lecture|tutorial|lab|class|kuliah|kelas)\b|\b(?:previous|last|past)\s+(?:week|lecture|class|tutorial|lab|session)""")
    private val ONE_GROUP = Regex("""\b[TK]\d{1,2}\b|(?i:\bkumpulan\s*\d)""")
    private val EVERYONE = Regex("""(?i)\b(?:all|semua)\s+(?:occ|groups?|students|kumpulan|pelajar)""")
    private val RELATIVE = Regex("""(?i)\b(?:tomorrow|today|tonight|next\s+(?:week|class|lecture|tutorial|lab|\w+day)|this\s+(?:week|\w+day)|""" +
        """esok|lusa|minggu\s+(?:depan|ini)|hari ini|(?:week|minggu)\s*\d{1,2}|until further notice)\b""")
    private val CALL_APP = Regex("""(?i)\b(?:teams|zoom|google meet|webex)\b""")

    private val ASSESS = Regex("""(?i)\b(?:(?:(?:final|mid[- ]?(?:term|sem(?:ester)?)|lab|online|written|practical)\s+){0,2}(?:test|quiz|exam(?:ination)?)|""" +
        """mid[- ]?(?:term|sem(?:ester)?)|(?:peperiksaan|ujian|kuiz)(?:\s+(?:akhir|pertengahan(?:\s+semester)?))?)""" +
        """(?:\s+(?:\d{1,2}|(?-i:III|II|IV))\b)?(?![\w-])""")
    private val NOT_ASSESS_BEFORE = Regex("""(?i)\b(?:before|after|until|since|sebelum|selepas|prior to|to|no class)\s+(?:(?:the|your|our)\s+)?$""")
    /** Something about a test on that date that is not the test itself. */
    private val ABOUT_TEST = Regex("""(?i)\b(?:revision|consultation|briefing|discussion|review|registration|register|mock|practice|recap|""" +
        """go(?:ing)? through|tips|past[- ]?year|soalan lepas|ulang ?kaji|persediaan|preparation|prepare|results?|keputusan|markah|returned|distributed|topics? (?:for|of|in)|""" +
        """opens?|cancel\w*|dibatalkan|batal|no (?:test|quiz|exam))\b|\b$SWITCHED_OFF|\b(?:released?|announced?|uploaded|posted|published)\b(?!\s+(?:soon|later|nanti))""")
    private val TEST_OFF = Regex("""(?i)\b(?:test|quiz|exam(?:ination)?|mid[- ]?term|kuiz|ujian|peperiksaan)\b[^,;:|.]{0,30}\b(?:$OFF\b|$SWITCHED_OFF)|\b(?:no|no more)\s+(?:test|quiz|exam)\b|""" +
        """\b(?:won't|will not)\s+be\s+(?:any|a)\s+(?:test|quiz|exam)\b""")
    private val OTHER_ASSESS = Regex("""(?i)\b(?:presentations?|assessments?|pembentangan|viva)\b""")

    private val DEADLINE = Regex("""(?i)\b(?:deadline|due(?!\s+to\b)|submit(?:ted|ting)?|submissions?|hand[- ]?in|hantar(?:kan)?|penghantaran|""" +
        """serah(?:an|kan)?|tarikh (?:akhir|tutup)|closing date)\b""")
    private val NOT_DEADLINE = Regex("""(?i)\b(?:opens?|results?|briefing|consultation|will be released)\b""")
    private val WORK = Regex("""(?i)\b((?:(?:lab|group|individual|tutorial|final|course|mini|term)\s+){0,2}(?:assignment|project|report|quiz|essay|""" +
        """proposal|tugasan|projek|laporan|kuiz|portfolio|reflection|exercise|worksheet|homework|case study))s?\b""" +
        """(\s*\d{1,2}\b|\s*\([^()\d]{0,20}\d[^()]{0,20}\))?""")

    private val PLACE_LABEL = Regex("""(?i)\b(?:venue|tempat|location)\s*:\s*([^;|]{1,100})""")
    private val PLACE_IN = Regex("""\b(?i:in|at|di)\s+(?:(?i:the)\s+)?(?!\d{1,2}[.:]\d{2}|\d{1,2}\s?(?i:am|pm|pagi|petang|malam|noon))""" +
        """([A-Z0-9][^.;,|]{0,80}?)(?=$|[.;,|]|\s+(?i:on|at|from|pada|jam)\s+\d)""")

    private val LABEL = Regex("""(?i)^(?:[-*•·▪]\s*)?(date(?:\s*(?:and|&|/)\s*time)?|tarikh|time|masa|venue|tempat|location|mode|platform|day|hari|""" +
        """duration|tempoh|topics?|topik|format)\s*[|:]\s*(.*)$""")
    private val CLAUSE = Regex("""(?i)\s*[,;]\s*(?:(?:and|while|dan)\s+)?|\s+(?:and|while|dan)\s+""")
    /** What may follow a name whose date is on the next "Date:" line: what it covers. */
    private val COVERS = Regex("""(?i)(?:[^\p{L}]|\b(?:chapters?|bab|topics?|topik|covers?|covering|and|dan|to|hingga)\b)*+""")
    private val DATE_LABEL = Regex("""(?i)^\s*(?:date(?:\s*(?:and|&)\s*time)?|tarikh)\s*:""")
    private val SENTENCE = Regex("""(?<=[.!?])(?<!\b(?:Dr|Mr|Mrs|Ms|Prof|Assoc|En|Pn|No|vs|Sdr)\.) +(?=[A-Z(\["])""")
    private val BULLET = Regex("""^(?:[\s\-*•·▪>]+|\(?\d{1,2}[.)]\s+)""")
    private val FILLER = Regex("""(?i)\b(?:and|or|dan|atau)\b|$WD|[^A-Za-z]""")

    /** What makes a sentence that was not understood worth telling. */
    private val NAMES by lazy {
        listOf(WEEKDAY, NUMERIC, TEXTUAL, OTHER_DATE, MONTH_FIRST, RELATIVE, WEEKS, LECTURE, L_ALONE, TUTORIAL, CLASSES,
            ASSESS, OTHER_ASSESS, WORK, DEADLINE, CHANGED, CANCEL, CALLED_OFF)
    }

    // ------------------------------------------------------------ reading

    private class Day(val at: Int, val end: Int, val date: LocalDate)

    /** The dates of one sentence; [rest] is the sentence with them blanked out, [listed]: only "and", commas and the like between them. */
    private class Found(val days: List<Day>, val rest: String, val broken: Boolean, val listed: Boolean,
                        val bounds: Set<String>)

    private class Times(val start: Int?, val end: Int?, val conflict: Boolean)

    /** A line naming a kind of class, over the dated lines that follow it. */
    private class Heading(val words: String, val lecture: Boolean, val tutorial: Boolean, val modes: Set<String>, val colon: Boolean, val bad: Boolean) {
        var used = false
    }

    private class Named(val title: String, val kind: Kind, val line: Int)

    /** What one sentence was about, for a following one that has no date of its own. */
    private class Said(val days: List<LocalDate>, val asked: List<Named>, val classed: Boolean, val undated: Named?)

    /** The words between two things that belong together say nothing of their own. */
    private fun clear(gap: String, also: Regex): Boolean {
        // [also] first: "Test 2," loses its number to TIME otherwise
        val left = BETWEEN.replace(TIME.replace(MODE.replace(ROOM_OR_APP.replace(also.replace(DATE_AND.replace(gap, " "), " "), " "), " "), " "), " ")
        return left.none { it.isLetter() }
    }

    private fun mask(what: Regex, s: String) = what.replace(s) { " ".repeat(it.value.length) }

    private fun classWords(s: String) = listOf(JOINED, LECTURE, L_ALONE, TUTORIAL, CLASSES).flatMap { r -> r.findAll(s).map { it.range }.toList() }

    private fun joined(s: String, mode: IntRange, classes: List<IntRange>) = classes.any { c ->
        when {
            c.first - mode.last > 100 || mode.first - c.last > 100 || (c.first > mode.last && mode.first > 100) -> false
            c.first <= mode.last && mode.first <= c.last -> true
            // "online lecture", or "Online on 28 Dec: lecture" where nothing else stands before "Online"
            c.first > mode.last -> s.substring(mode.last + 1, c.first).let { gap ->
                gap.all { it == ' ' || it == '-' } || (clear(gap, CLASS_GAP) && clear(s.substring(0, mode.first), CLASS_GAP))
            }
            else -> clear(s.substring(c.last + 1, mode.first), CLASS_GAP)
        }
    }

    private fun onlyMode(cell: String, mode: IntRange) = clear(MEDIA.replace(cell.removeRange(mode), " "), CLASS_GAP)

    /** [said]: modes joined to a class word; [loose]: a mode word that is not; [odd]: used in some other way. */
    private class Modes(val said: Set<String>, val loose: Boolean, val odd: Boolean, val live: Boolean, val app: Boolean, val sync: Boolean)

    /** [s] is the sentence without its dates; [classes] the text class words are looked for in; [under] a heading gave the class. */
    private fun modes(s: String, classes: String, under: Boolean): Modes {
        val said = LinkedHashSet<String>()
        val loose = HashSet<String>()
        var odd = false
        var live = false
        var app = false
        val recorded = LIVE_RECORDED.findAll(s).map { it.range }.toList()
        val row = '|' in s
        val rowHasClass = under || classWords(classes).isNotEmpty()
        var from = 0
        // in a table row each cell is looked at alone
        for (cell in if (row) s.split('|') else listOf(s)) {
            val here = classWords(classes.substring(from, from + cell.length))
            for (m in MODE.findAll(cell)) {
                val value = when {
                    IS_REC.matches(m.value) -> "recorded"
                    IS_ONL.matches(m.value) -> "online"
                    IS_PERSON.matches(m.value) -> "inperson"
                    IS_SYNC.matches(m.value) -> "sync"
                    m.value.equals(FAR, true) -> FAR
                    IS_HYBRID.matches(m.value) -> "hybrid"
                    IS_APP.matches(m.value) -> "app"
                    else -> "none"
                }
                // an app that is not joined is just a place where something is
                val quiet = value == "app" || QUIET.matches(m.value)
                val after = PARENS.replace(cell.substring(m.range.last + 1).take(120), " ")
                if (!DIRECT.containsMatchIn(after) && !HELD.containsMatchIn(after) && !(value == "app" && FOR_CLASS.containsMatchIn(after))) {
                    if (!quiet && !TOPIC.containsMatchIn(m.value)) odd = true
                    continue
                }
                val alone = here.isEmpty() && (row || under)
                val ok = when {
                    !alone -> joined(cell, m.range, here)
                    // a cell that is only a mode goes with the row's class; a line under a heading with the heading's
                    row -> rowHasClass && onlyMode(cell, m.range)
                    else -> clear(cell.substring(0, m.range.first), CLASS_GAP)
                }
                if (!ok) {
                    // "physical and on Teams" is both: not a place to pass over
                    if (value == "app" && AND_BEFORE.containsMatchIn(cell.substring(0, m.range.first))) loose.add("online")
                    // a cell with other words is a topic
                    if (!quiet && !(row && alone && !onlyMode(cell, m.range))) loose.add(value)
                } else if (value == "app") app = true
                else if (recorded.any { from + m.range.first in it }) live = true
                else said.add(value)
            }
            from += cell.length + 1
        }
        // not in a room: recorded when it says so, else online
        if (said.remove(FAR) && "recorded" !in said) said.add("online")
        if (loose.remove(FAR) && "recorded" !in said) loose.add("online")
        // a live class: where is said by another word, or not at all
        var sync = false
        if (said.remove("sync") && "online" !in said && "inperson" !in said) when {
            app || "online" in loose || "recorded" in said -> said.add("online")
            "inperson" in loose -> said.add("inperson")
            else -> sync = true
        }
        if (loose.remove("sync") && said.isEmpty()) sync = true
        return Modes(said, loose.any { it !in said }, odd, live, app, sync)
    }

    /** One name for a test or a piece of work, however the note writes it. */
    fun nameKey(title: String): String {
        val k = title.lowercase(Locale.ROOT).replace("examination", "exam").replace("peperiksaan", "exam").replace("kuiz", "quiz")
            .replace("ujian", "test").filter { it.isLetterOrDigit() }.removePrefix("class")
        val mid = k.startsWith("mid") || "pertengahan" in k
        val final = k.startsWith("final") || "akhir" in k
        if (!(mid || final) || ASSIGNMENT.containsMatchIn(title)) return k
        return (if (mid) "mid" else "final") + k.filter { it.isDigit() }
    }

    /** "Test 2" and "Final exam" happen once; "Quiz" can be many. */
    private fun once(title: String) = nameKey(title).let { k -> k.any { it.isDigit() } || k.startsWith("final") || k.startsWith("mid") }

    /** A taken back "the test", "the exam" or "the quiz" takes back every one of its kind. */
    private fun takes(off: String, f: Finding) = nameKey(f.title).let { k ->
        off == k || (off == "test" && f.kind == Kind.TEST) || (off == "exam" && (f.kind == Kind.EXAM || k.startsWith("mid"))) ||
            (off == "quiz" && "quiz" in k)
    }

    private fun namesGroup(s: String) =
        Groups.tokens(s).any { Groups.family(it) == "occ" || Groups.family(it) == "group" } || ONE_GROUP.containsMatchIn(s)

    private fun day(year: Int, month: Int, day: Int): LocalDate? = runCatching { LocalDate.of(year, month, day) }.getOrNull()
    private fun apart(a: LocalDate, b: LocalDate) = abs(ChronoUnit.DAYS.between(a, b))
    private fun cap(s: String) = SPACES.replace(s, " ").trim().replaceFirstChar { it.uppercase() }

    private fun blank(chars: CharArray, from: Int, to: Int) { for (i in from until to) chars[i] = ' ' }

    private fun clock(hour: Int, min: Int, ap: String): Int? {
        if (min > 59) return null
        val a = ap.lowercase(Locale.ROOT).replace(".", "").replace(" ", "")
        // "2:00" with no am or pm: afternoon or night, not said
        if (a.isEmpty()) return if (hour in 7..23 || hour == 0) hour * 60 + min else null
        val pm = a == "pm" || a == "petang" || a == "malam" || a == "noon" || (a == "tengahhari" && hour != 11)
        if (hour !in 1..12) return if (pm && hour in 13..23) hour * 60 + min else null
        if (a == "malam" && hour == 12) return min
        return (hour % 12 + if (pm) 12 else 0) * 60 + min
    }

    private fun times(rest: String): Times {
        fun scan(s: String): List<Pair<Int?, Int?>> = TIME.findAll(s).mapNotNull { m ->
            val g = m.groupValues
            if (g[3].isEmpty() && g[6].isEmpty() && ':' !in m.value) return@mapNotNull null
            val h = g[1].toInt()
            val min = g[2].ifEmpty { "0" }.toInt()
            // "8.30-9:30 am": the am or pm at the end counts for both
            var start = clock(h, min, g[3].ifEmpty { g[6] })
            if (g[4].isEmpty()) return@mapNotNull start to null
            val end = clock(g[4].toInt(), g[5].ifEmpty { "0" }.toInt(), g[6].ifEmpty { g[3] })
            if (g[3].isEmpty() && start != null && end != null && start > end) start = clock(h, min, "am")
            if (start == null || end == null || start >= end) null to null else start to end
        }.toList()
        val all = scan(PARENS.replace(rest, " ")).ifEmpty { scan(rest) }
        val starts = all.map { it.first }.distinct()
        val ends = all.mapNotNull { it.second }.distinct()
        return Times(starts.firstOrNull(), ends.firstOrNull(), starts.size > 1 || ends.size > 1 || (all.isNotEmpty() && starts[0] == null))
    }

    private fun place(s: String): String {
        val raw = PLACE_LABEL.find(s)?.groupValues?.get(1)
            ?: PLACE_IN.findAll(s).map { it.groupValues[1] }.firstOrNull { ReminderRules.PLACE_HINT.containsMatchIn(it) }
        return raw?.trim()?.trimEnd('.', ',', ';', ':')?.take(100).orEmpty()
    }

    private class Reader(val written: LocalDate) {
        private val classes = ArrayList<Finding>()
        private val works = ArrayList<Finding>()
        private val offClasses = HashSet<Pair<LocalDate, Boolean?>>()
        private val offTitles = HashSet<String>()
        private val gone = ArrayList<Gone>()
        private val unclear = LinkedHashSet<String>()
        private fun miss(words: String) { unclear.add(words.trim().take(300)) }
        private val weeks = LinkedHashSet<Weekly>()
        /** The year of undated days follows the last week heading, else the day the note was written. */
        private var ref = written
        private var week: Pair<LocalDate, LocalDate>? = null
        private var heading: Heading? = null
        private var test: Named? = null
        private var work: Named? = null
        private var line = 0
        /** A line named one Occ or group: what follows may be for them only. */
        private var scoped = false
        /** The line is about a sitting for those who could not sit the test itself. */
        private var special = false

        fun read(text: String): Reading {
            val lines = text.split('\n').map { SPACES.replace(INVISIBLE.replace(it, ""), " ").trim() }.filter { it.isNotEmpty() }
            var i = 0
            while (i < lines.size) {
                line = i
                var j = i
                while (recent(test) != null && j < lines.size && LABEL.containsMatchIn(lines[j])) j++
                if (j > i && block(lines.subList(i, j))) { close(); i = j; continue }
                sentences(lines[i])
                i++
            }
            close()
            val findings = merged()
            // a sentence that names no date, class, test or work is not worth a warning
            // ("Mode: online" names none itself, but belongs to a date the note does give)
            val dated = listOf(NUMERIC, TEXTUAL, OTHER_DATE).any { it.containsMatchIn(text) }
            val worth = unclear.filter { s -> NAMES.any { it.containsMatchIn(straight(s)) } || dated && LABEL.containsMatchIn(s) }
            return Reading(findings, worth.isNotEmpty(), gone.distinct(), worth, weeks.toList())
        }

        private fun close() {
            val h = heading ?: return
            if (h.modes.isNotEmpty() && !h.used) miss(h.words)
            heading = null
        }

        private fun recent(n: Named?) = n?.takeIf { line - it.line <= 4 }

        private fun straight(s: String) = NOT_IN_ROOM.replace(
            s.replace('‒', '-').replace('–', '-').replace('—', '-').replace('−', '-').replace('’', '\''),
        ) { FAR.padEnd(it.value.length) }

        /** "Date: / Time: / Venue:" lines under a heading that names the test. False: not such a block. */
        private fun block(lines: List<String>): Boolean {
            val named = recent(test) ?: return false
            val fields = lines.map { straight(it) }.map { l -> LABEL.find(l)!!.let { it.groupValues[1].lowercase(Locale.ROOT) to it.groupValues[2] } }
            val dated = fields.filter { it.first.startsWith("date") || it.first == "tarikh" }
            if (dated.isEmpty()) return false
            val found = dates(dated.joinToString(" ") { it.second })
            val timed = fields.filter { it.first == "time" || it.first == "masa" }.joinToString(" ") { it.second }
            val t = times(timed.ifEmpty { found.rest })
            val days = found.days.map { it.date }.distinct()
            val said = dated.joinToString(" ") { it.second } + " " + timed
            if (scoped || namesGroup(said) || lines.any { SPECIAL.containsMatchIn(it) }) { miss(lines.joinToString("\n")); return true }
            if (found.broken || days.size != 1 || t.conflict || found.bounds.isNotEmpty() || CHANGED.containsMatchIn(said) ||
                UNSURE.containsMatchIn(said) || ABOUT_TEST.containsMatchIn(said) || !clear(found.rest, WORK_GAP)) {
                miss(lines.joinToString("\n"))
                val changed = CHANGED.containsMatchIn(said)
                if (changed) offTitles.add(nameKey(named.title))
                if (changed || days.size > 1 || t.conflict) gone.add(Gone(named.kind, null, null, named.title, lines.joinToString("\n").take(300)))
                return true
            }
            val words = lines.filterIndexed { n, _ -> fields[n].first.let { !it.startsWith("topi") && it != "format" } }.joinToString("\n")
            val where = fields.firstOrNull { it.first == "venue" || it.first == "tempat" || it.first == "location" }?.second.orEmpty()
            works.add(Finding(named.kind, days[0], null, "", t.start, t.end, named.title, where.trim().take(100), words.take(300)))
            return true
        }

        private fun sentences(text: String) {
            val norm = straight(text)
            val bare = BULLET.replace(norm, "")
            special = SPECIAL.containsMatchIn(norm)
            val first = dates(bare).days.firstOrNull()
            val startsDated = first != null && WEEKDAY.replace(bare.substring(0, first.at), "").none { it.isLetterOrDigit() }
            if (!startsDated) close()
            var from = 0
            var prev: Said? = null
            val cuts = SENTENCE.findAll(norm).map { it.range.first to it.range.last + 1 }.toList() + (norm.length to norm.length)
            for ((end, next) in cuts) {
                val orig = text.substring(from, end)
                val whole = norm.substring(from, end)
                val parts = clauses(whole)
                for (part in parts ?: listOf(whole))
                    prev = sentence(orig, part, if (startsDated) heading else null, parts == null && cuts.size == 1, prev)
                from = next
            }
        }

        /** "Lecture 28 Dec online, tutorial 29 Dec physical": the parts, when each is complete by itself; else null. */
        private fun clauses(s: String): List<String>? {
            if (s.length > 300 || '|' in s || !CLAUSE.containsMatchIn(s) || !MODE.containsMatchIn(s)) return null
            // a doubt, a change or a group may be meant for the whole line
            if (UNSURE.containsMatchIn(s) || CHANGED.containsMatchIn(NOT_THE_OTHER.replace(s, "$1")) ||
                CALLED_OFF.containsMatchIn(s) || namesGroup(s)) return null
            for (cut in CLAUSE.findAll(s)) {
                val left = s.substring(0, cut.range.first)
                if (!complete(left)) continue
                val right = s.substring(cut.range.last + 1)
                (clauses(right) ?: listOf(right).takeIf { complete(right) })?.let { return listOf(left) + it }
            }
            return null
        }

        private fun complete(part: String): Boolean {
            val found = dates(part)
            if (found.days.isEmpty() || found.broken) return false
            val x = mask(NOT_KIND, found.rest)
            val m = modes(x, x, false)
            return !m.loose && (m.said.size == 1 || (m.said.isEmpty() && m.app))
        }

        private fun sentence(orig: String, s: String, under: Heading?, wholeLine: Boolean, prev: Said?): Said {
            var lost = false
            val found = dates(s)
            val rest = NOT_THE_OTHER.replace(found.rest) { it.groupValues[1].padEnd(it.value.length) }
            val days = found.days.map { it.date }.distinct()
            val t = times(rest)

            var kinds = mask(NOT_KIND, rest)
            if ('|' in s) kinds = mask(NUMBERED, kinds)
            val own = PART_OF.replace(kinds) { m -> m.value.dropLast(m.groupValues[1].length) + " ".repeat(m.groupValues[1].length) }
            var lecture = LECTURE.containsMatchIn(own) || L_ALONE.containsMatchIn(own)
            var tutorial = TUTORIAL.containsMatchIn(own)
            var classish = lecture || tutorial || CLASSES.containsMatchIn(own)
            val mention = classish || LECTURE.containsMatchIn(kinds) || TUTORIAL.containsMatchIn(kinds) || CLASSES.containsMatchIn(kinds)
            // "no lecture, the tutorial goes on": two kinds, and what is said need not be said of both
            val split = lecture && tutorial && !JOINED.containsMatchIn(own)

            // "attendance will be recorded" says nothing of the class; "online recorded" is recorded
            var stated = NOT_KIND.replace(mask(TAKEN, rest)) { m ->
                (if (A_PLACE.containsMatchIn(m.value)) " " else "x").repeat(m.value.length)
            }
            stated = ONLINE_AFTER.replace(mask(ONLINE_BEFORE, stated)) { it.groupValues[1].padEnd(it.value.length) }
            // a table header naming both kinds does not say which column a row's mode is in
            val inherit = under != null && days.isNotEmpty() && !classish &&
                !(under.words.contains('|') && under.lecture && under.tutorial)
            val heard = modes(stated, own, inherit)
            val modes = LinkedHashSet(heard.said)
            if (heard.app && !APP_OWNER.containsMatchIn(rest)) modes.add("online")
            val live = heard.live
            val negated = NEGATED.containsMatchIn(stated) && (modes.isNotEmpty() || heard.loose)
            val modeWord = modes.isNotEmpty() || heard.loose || live || heard.sync
            var inherited = false
            if (under != null && days.isNotEmpty()) {
                if (inherit) { lecture = under.lecture; tutorial = under.tutorial; classish = true; inherited = true }
                if (classish && !modeWord && !heard.odd && under.modes.isNotEmpty() &&
                    (under.colon || FILLER.replace(TIME.replace(rest, " "), "").isEmpty())) {
                    modes.addAll(under.modes); inherited = true; under.used = true
                }
                if (under.bad) inherited = true
            }

            val hits = ASSESS.findAll(rest).filter { m ->
                !NOT_ASSESS_BEFORE.containsMatchIn(rest.substring(maxOf(0, m.range.first - 30), m.range.first)) &&
                    (NUMBERED_NAME.containsMatchIn(m.value) || ABOUT_TEST.containsMatchIn(rest) ||
                        NAME_START.containsMatchIn(rest.substring(maxOf(0, m.range.first - 40), m.range.first)))
            }.toList()
            val asked = hits.map { named(it.value) }.distinctBy { nameKey(it.title) }
            val deadline = DEADLINE.containsMatchIn(rest)
            val works0 = WORK.findAll(rest).toList()
            val strong = works0.firstOrNull { it.groupValues[2].isNotEmpty() || it.groupValues[1].contains(' ') }
            val strongTitle = strong?.let { cap(it.groupValues[1] + it.groupValues[2]) }
            val workTitle = if (!deadline) null else strongTitle ?: recent(work)?.title ?: works0.firstOrNull()?.let { cap(it.value) }

            val changed = CHANGED.containsMatchIn(rest)
            val unsure = UNSURE.containsMatchIn(rest)
            val usual = AS_USUAL.containsMatchIn(rest)
            val denied = found.bounds.any { it.startsWith("not") || it == "no longer" || it == "tidak" || it == "bukan" }
            val calledOff = CALLED_OFF.containsMatchIn(rest)
            // an extra class at no said time is no statement about your class
            val extra = t.start == null && EXTRA.containsMatchIn(rest)
            val bad = found.broken || t.conflict || changed || unsure || negated || "hybrid" in modes || modes.size > 1 || under?.bad == true
            // not understood for the class alone: a test on the same line may still be clear
            val classBad = heard.loose || live || usual || denied || calledOff || extra || (split && modeWord)
            val oneGroup = scoped || namesGroup(s)
            var classFound = false
            var workFound = false
            val words = (if (inherited) under!!.words + "\n" + orig else orig).trim().take(300)
            val where = if (days.isEmpty()) "" else place(s)
            val kind = if (lecture == tutorial) null else lecture

            if (!bad && days.isNotEmpty()) {
                // a class line
                if (classish && !classBad && modes.size == 1) {
                    // "lecture on 28 Dec, report by 4 Jan": the mode is not said of both dates
                    if (oneGroup || !found.listed || found.bounds.isNotEmpty() || OTHER_CLASS.containsMatchIn(rest)) {
                        lost = true
                    } else {
                        for (d in days) classes.add(Finding(Kind.CLASS, d, kind, modes.first(), t.start, t.end, "", where, words))
                        classFound = true
                    }
                }
                // the date is given only to the name it is joined to
                fun dated(at: IntRange): Boolean {
                    val day = found.days.first()
                    val before = day.end <= at.first
                    val gap = when {
                        day.at > at.last && day.at - at.last <= 150 -> rest.substring(at.last + 1, day.at)
                        before && at.first - day.end <= 150 -> rest.substring(day.end, at.first)
                        else -> return false
                    }
                    // "Lecture 28 Dec: the exam is online" speaks of the exam, it does not date it
                    return !(before && CLASS_THEN_THE.containsMatchIn(gap)) && clear(gap, WORK_GAP)
                }
                if (!oneGroup && !special && asked.isNotEmpty() && days.size == 1 && found.bounds.isEmpty() &&
                    !ABOUT_TEST.containsMatchIn(rest)) {
                    val granted = hits.filter { dated(it.range) && NAME_END.containsMatchIn(rest.substring(it.range.last + 1).take(40)) }
                        .map { nameKey(named(it.value).title) }.toSet()
                    for (a in asked) {
                        if (nameKey(a.title) !in granted) {
                            if (NUMBERED_NAME.containsMatchIn(a.title)) lost = true
                            continue
                        }
                        // a quiz with a deadline is handed in, not sat; a test or exam with one is not clear
                        if (deadline) { if ("quiz" !in nameKey(a.title)) lost = true; continue }
                        works.add(Finding(a.kind, days[0], null, "", t.start, t.end, a.title, where, words))
                        workFound = true
                    }
                }
                if (!oneGroup && !special && workTitle != null && days.size == 1 && !NOT_DEADLINE.containsMatchIn(rest) &&
                    found.bounds.all { it in setOf("before", "until", "till", "sebelum", "sehingga") } &&
                    (asked.isEmpty() || asked.all { "quiz" in nameKey(it.title) }) &&
                    (works0 + DEADLINE.findAll(rest)).any { dated(it.range) }) {
                    works.add(Finding(Kind.DUE, days[0], null, "", t.start, t.end, workTitle, where, words))
                    workFound = true
                }
            }

            // "Test 2: Chapter 1-5. Date: 4 Jan": the date of the name before, or unread
            if (prev != null && prev.asked.isNotEmpty() && (days.isNotEmpty() || found.broken) && DATE_LABEL.containsMatchIn(s)) {
                val named = prev.undated
                if (named != null && !bad && !oneGroup && !special && days.size == 1 && found.bounds.isEmpty() &&
                    !ABOUT_TEST.containsMatchIn(rest) && clear(DATE_LABEL.replace(rest, " "), WORK_GAP)) {
                    works.add(Finding(named.kind, days[0], null, "", t.start, t.end, named.title, where, words))
                    workFound = true
                } else lost = true
            }

            // what it talks about but did not give
            val dated = days.isNotEmpty() || found.broken
            val timeHint = dated || RELATIVE.containsMatchIn(rest) || WEEKDAY.containsMatchIn(rest)
            val aboutTest = asked.isNotEmpty() || OTHER_ASSESS.containsMatchIn(rest)
            val aboutWork = aboutTest || workTitle != null
            // "Mode of classes", "Tutorial (recorded):"; not a plain sentence that only mentions a class
            val headLike = wholeLine && !dated && classish && orig.length <= 80
            val mayHead = headLike && !bad && !classBad && !(modes.isEmpty() && orig.last() in ".!")
            if (classish && dated && classBad) lost = true
            if (mention && dated && !classFound && heard.odd) lost = true
            if (bad) {
                if ((modeWord && (classish || aboutTest || dated)) || (timeHint && (classish || aboutWork)) ||
                    (changed && prev != null && prev.days.isNotEmpty())) lost = true
            } else {
                if (modeWord && !classFound && !workFound && !mayHead && (classish || LABEL.containsMatchIn(s) || (dated && modes != setOf("none")))) lost = true
                if (heard.loose && dated) lost = true
                if (aboutWork && timeHint && !workFound) lost = true
                // a time, a room or an app: it says something about the class
                if (classish && dated && !modeWord && !workFound && !classFound &&
                    (t.start != null || where.isNotEmpty() || CALL_APP.containsMatchIn(rest))) lost = true
                if (recent(test) != null && dated && t.start != null && !workFound && !classFound) lost = true
            }

            // a class on a date that was spoken of and not understood: no older note may stand for it
            val classed = classish || under != null
            val asking = ASKING.containsMatchIn(rest)
            if (classed && !classFound && !extra && !asking &&
                (modes.isNotEmpty() || live || heard.sync || changed || usual || denied || calledOff || under?.bad == true)) {
                for (d in days) gone.add(Gone(Kind.CLASS, d, kind, "", words))
            }
            // a change or a "not" takes back what other lines said about the same class or test
            if (!extra && !asking && (changed || denied || calledOff || (bad && modes.isNotEmpty()))) {
                // "It has been postponed." with no date of its own is about the sentence before it
                val off = if (days.isEmpty()) prev?.days.orEmpty() else if (classish || modeWord) days else emptyList()
                for (d in off) offClasses.add(d to kind)
                if (days.isEmpty() && prev?.classed == true) for (d in off) gone.add(Gone(Kind.CLASS, d, kind, "", words))
            }
            val cancelled = TEST_OFF.containsMatchIn(rest)
            val old = if (days.isEmpty()) prev?.days?.singleOrNull() else oldDate(found, s, changed)
            // a make-up sitting takes nothing back from the test itself
            val tests = if (special) emptyList() else asked.ifEmpty { if (days.isEmpty()) prev?.asked.orEmpty() else emptyList() }
            for (a in tests) {
                if (changed || cancelled || denied) {
                    offTitles.add(nameKey(a.title))
                    gone.add(Gone(a.kind, old, null, a.title, words))
                    lost = true
                } else if (once(a.title) && (t.conflict || days.size > 1) && !deadline && !ABOUT_TEST.containsMatchIn(rest)) {
                    gone.add(Gone(a.kind, days.singleOrNull(), null, a.title, words))
                }
            }
            val due = strongTitle ?: workTitle
            if (due != null && !special && (asked.isEmpty() || deadline) && (changed || denied || (!classish && CANCEL.containsMatchIn(rest)))) {
                offTitles.add(nameKey(due))
                gone.add(Gone(Kind.DUE, old, null, due, words))
                lost = true
            }

            // "For OCC 3:" over what follows
            if (!dated) {
                if (EVERYONE.containsMatchIn(s)) scoped = false
                else if (namesGroup(s) && (orig.length <= 80 || orig.endsWith(":"))) scoped = true
            }
            // headings for the lines that follow
            if (!dated && wholeLine && orig.length <= 80) {
                // a heading that was not understood ("will be recorded on:") still says what the dates below are
                if (mayHead || (headLike && orig.endsWith(":"))) {
                    heading = Heading(orig.trim(), lecture, tutorial, modes, orig.endsWith(":"), bad || classBad || namesGroup(s))
                }
                asked.firstOrNull()?.let { test = Named(it.title, it.kind, line) }
                val name = strong ?: works0.firstOrNull()
                if (name != null && (strong != null || recent(work) == null))
                    work = Named(cap(name.groupValues[1] + name.groupValues[2]), Kind.DUE, line)
            }
            // the name alone, with what it covers: "Marks for Test 2" or "Test 2 marks are out" waits for no date
            val undated = hits.singleOrNull()
                ?.takeIf { days.isEmpty() && !bad && !oneGroup && !special && !ABOUT_TEST.containsMatchIn(rest) &&
                    it.range.first <= 60 && clear(rest.substring(0, it.range.first), WORK_GAP) && COVERS.matches(rest.substring(it.range.last + 1).take(120)) }
                ?.let { asked.single() }
            // a date in the sentence wins over its week; a ":" introduces the lines below
            if (days.isEmpty() && !found.broken && !orig.trimEnd().endsWith(":") && NUMERIC.find(s) == null && TEXTUAL.find(s) == null &&
                WEEK_SAID.containsMatchIn(rest) && MODE.containsMatchIn(rest)) {
                val ahead = if (oneGroup || special) null else weekly(rest, orig.trim().take(300))
                // "Week 5: Virtual Memory" is a topic, not a mode
                if (ahead == null) lost = lost || modeWord || MODE.findAll(rest).any { !TOPIC.containsMatchIn(it.value) } else {
                    weeks.addAll(ahead)
                    lost = false
                    heading?.takeIf { it.words == orig.trim() }?.used = true
                }
            }
            if (lost) miss(orig)
            return Said(days, asked, classed, undated)
        }

        /** The date a changed or cancelled test had before, when the sentence says it; null = not said. */
        private fun oldDate(found: Found, s: String, changed: Boolean): LocalDate? {
            // the days filled into "from 4 Jan to 11 Jan" stand at the first one's place
            var said = found.days.distinctBy { it.at }
            if (changed) {
                // only a move says which date is the old one: the one before the verb, or after "from"
                val verb = MOVED.find(found.rest)?.range?.first ?: return null
                said = said.filter {
                    val before = s.substring(maxOf(0, it.at - 20), it.at)
                    OLD_DATE.containsMatchIn(before) || (it.at < verb && !NEW_DATE.containsMatchIn(before))
                }
            }
            return said.map { it.date }.distinct().singleOrNull()
        }

        private fun named(phrase: String): Named {
            val low = SPACES.replace(phrase.lowercase(Locale.ROOT), " ")
            val mid = low.contains("mid") || low.contains("pertengahan")
            val exam = low.contains("exam") || low.contains("peperiksaan")
            val final = !mid && ((low.startsWith("final") && exam) || low.contains("akhir"))
            return Named(if (final) "Final exam" else cap(phrase), if (!mid && (final || exam)) Kind.EXAM else Kind.TEST, line)
        }

        private fun resolve(d: Int, month: Int, year: Int?): LocalDate? {
            // a written year more than six months away is taken for a typing mistake
            if (year != null) return day(year, month, d)?.takeIf { apart(written, it) <= 184 }
            return (ref.year - 1..ref.year + 1).mapNotNull { day(it, month, d) }.minByOrNull { apart(ref, it) }?.takeIf { apart(ref, it) <= 184 }
        }

        fun dates(s: String): Found {
            var raw = ArrayList<Day>()
            val chars = s.toCharArray()
            var broken = false
            fun add(at: Int, end: Int, date: LocalDate?) { if (date == null) broken = true else raw.add(Day(at, end, date)) }

            for (m in NUMERIC.findAll(s)) {
                val (d, _, mo, y) = m.destructured
                add(m.range.first, m.range.last + 1, resolve(d.toInt(), mo.toInt(), y.toInt().let { if (y.length == 2) 2000 + it else it }))
                blank(chars, m.range.first, m.range.last + 1)
            }
            val list = LIST_DAY.matcher(s).useTransparentBounds(true)
            for (m in TEXTUAL.findAll(s)) {
                val name = m.groupValues[2]
                // "Lab 9 may be submitted" is no date
                if (name == "may" || (name.equals("may", true) && s.startsWith(" be ", m.range.last + 1))) continue
                val month = MONTHS.getValue(name.lowercase(Locale.ROOT).take(3))
                val year = m.groupValues[3].removePrefix("'").toIntOrNull()?.let { if (it < 100) 2000 + it else it }
                val anchor = m.groupValues[1].toInt()
                // walk back over the list: (where the number stands, its value, whether it is surely joined as days)
                val chain = ArrayList<Pair<IntRange, Pair<Int, Boolean>>>()
                var pos = m.range.first
                while (chain.size < 8 && list.region(maxOf(0, pos - 60), pos).find()) {
                    pos = list.start()
                    val sep = list.group(2)!!
                    // "20-24" with no spaces is a range
                    val days = LIST_WORD.matches(sep) || (sep == "-" && s[list.start(2) - 1].isDigit() && s.getOrNull(list.end(2))?.isDigit() == true)
                    chain.add((pos until list.start(2)) to (list.group(1)!!.toInt() to days))
                }
                if (chain.isNotEmpty()) {
                    val numbers = chain.map { it.second.first }.reversed() + anchor
                    val ascending = numbers.zipWithNext().all { (a, b) -> a < b }
                    val noun = COUNTED.find(s.substring(maxOf(0, pos - 20), pos))?.groupValues?.get(1)?.lowercase(Locale.ROOT)
                    val joined = chain.all { it.second.second }
                    if (noun != null && !(noun in CLASS_NOUN && joined && ascending)) {
                        // "Lecture 5, 28 Dec": the lecture's number or a day? Not said when the numbers rise
                        val numbered = chain.size == 1 && !joined && s.substring(chain[0].first.last + 1, m.range.first).trim() == "-" &&
                            (anchor - chain[0].second.first > 14 || s.substring(m.range.last + 1).trimStart().startsWith("- "))
                        if (noun in CLASS_NOUN && ascending && !numbered) broken = true
                        chain.clear()
                    } else if (!ascending) broken = true
                }
                for ((at, v) in chain.reversed()) add(at.first, at.last + 1, resolve(v.first, month, year))
                add(m.range.first, m.range.last + 1, resolve(anchor, month, year))
                blank(chars, chain.lastOrNull()?.first?.first ?: m.range.first, m.range.last + 1)
            }
            raw.sortBy { it.at }

            week?.let { w ->
                for (m in WEEKDAY_NUMBER.findAll(String(chars))) {
                    val number = m.groupValues[2].ifEmpty { m.groupValues[3] }.toInt()
                    val date = generateSequence(w.first) { it.plusDays(1) }.takeWhile { it <= w.second }.firstOrNull { it.dayOfMonth == number }
                    add(m.range.first, m.range.last + 1, date)
                    blank(chars, m.range.first, m.range.last + 1)
                }
                raw.sortBy { it.at }
            }

            // a weekday that does not fit its date
            if (raw.isNotEmpty()) for (m in WEEKDAY.findAll(s)) {
                var before = m.range.first - 1
                while (before >= 0 && s[before] == ' ') before--
                val after = m.range.last + 1
                val near = (if (before >= 0 && s[before] == '(') raw.lastOrNull { it.at < m.range.first } else null)
                    ?: raw.minByOrNull { if (m.range.first >= it.end) m.range.first - it.end else maxOf(0, it.at - after) }!!
                if (DAYS[m.groupValues[1].lowercase(Locale.ROOT).take(3)] != near.date.dayOfWeek.value) broken = true
            }

            fun joinedByRange(a: Day, b: Day) = b.at - a.end in 0..12 && RANGE.matches(s.substring(a.end, b.at))
            // "Week 11 (20-24 December)": the week of the lines below, not a date of its own
            if (raw.size >= 2 && WEEK_HEAD.containsMatchIn(s.substring(maxOf(0, raw[0].at - 30), raw[0].at)) && joinedByRange(raw[0], raw[1]) &&
                raw[0].date <= raw[1].date) {
                week = raw[0].date to raw[1].date
                ref = raw[0].date
                raw = ArrayList(raw.drop(2))
            }

            val out = ArrayList<Day>()
            var ranged = false
            val bounds = HashSet<String>()
            for ((n, d) in raw.withIndex()) {
                if (n > 0 && joinedByRange(raw[n - 1], d)) {
                    val first = raw[n - 1]
                    val length = ChronoUnit.DAYS.between(first.date, d.date)
                    if (length in 1..14) for (k in 1 until length) out.add(Day(first.at, first.end, first.date.plusDays(k))) else broken = true
                    ranged = true
                } else {
                    BOUND_BEFORE.find(s.substring(maxOf(0, d.at - 30), d.at))?.let { bounds.add(it.groupValues[1].lowercase(Locale.ROOT)) }
                }
                if (BOUND_AFTER.containsMatchIn(s.substring(d.end, minOf(s.length, d.end + 20)))) bounds.add("onwards")
                out.add(d)
            }
            if (ranged) bounds.remove("from")
            val listed = raw.zipWithNext().all { (a, b) ->
                joinedByRange(a, b) || (a.end <= b.at && b.at - a.end <= 30 && FILLER.replace(TIME.replace(s.substring(a.end, b.at), " "), "").isEmpty())
            }
            val rest = String(chars)
            if (MONTH_FIRST.containsMatchIn(rest) || OTHER_DATE.containsMatchIn(rest)) broken = true
            return Found(out, rest, broken, listed, bounds)
        }

        /** One finding for each class and each test; what contradicts itself is left out. */
        private fun merged(): List<Finding> {
            val out = ArrayList<Finding>()
            fun off(f: Finding) = offClasses.any { it.first == f.date && (it.second == null || f.lecture == null || it.second == f.lecture) }
            for (same in classes.filterNot(::off).groupBy { it.date }.values) {
                val clash = same.filter { a -> same.any { b -> a.mode != b.mode && (a.lecture == null || b.lecture == null || a.lecture == b.lecture) } }
                clash.forEach { miss(it.words) }
                for (f in clash) gone.add(Gone(f.kind, f.date, f.lecture, "", f.words))
                for (g in same.filterNot { it in clash }.groupBy { it.lecture }.values) {
                    val best = g.firstOrNull { it.start != null } ?: g[0]
                    out.add(best.copy(place = g.firstOrNull { it.place.isNotEmpty() }?.place.orEmpty()))
                }
            }

            val generic = setOf("test", "exam", "quiz")
            // "the exam" on the day of the "Final exam" is that exam
            val named = works.map { f ->
                val other = if (nameKey(f.title) !in generic) emptyList()
                else works.filter { it.kind == f.kind && it.date == f.date && nameKey(it.title) !in generic }.map { it.title }.distinctBy { nameKey(it) }
                if (other.size == 1) f.copy(title = other[0]) else f
            }
            for ((id, g) in named.filterNot { f -> offTitles.any { takes(it, f) } }.groupBy { it.kind to nameKey(it.title) }) {
                if (once(g[0].title) && g.map { it.date }.distinct().size > 1) {
                    miss(g[0].words)
                    gone.add(Gone(id.first, null, null, g[0].title, g[0].words))
                    continue
                }
                for (dayOf in g.groupBy { it.date }.values) {
                    val starts = dayOf.mapNotNull { it.start }.distinct()
                    val ends = dayOf.mapNotNull { it.end }.distinct()
                    if (starts.size > 1 || ends.size > 1) {
                        miss(dayOf[0].words)
                        gone.add(Gone(id.first, dayOf[0].date, null, dayOf[0].title, dayOf[0].words))
                        continue
                    }
                    val places = dayOf.map { it.place }.filter { it.isNotEmpty() }.distinctBy { it.lowercase(Locale.ROOT) }
                    if (places.size > 1) dayOf.forEach { miss(it.words) }
                    val best = dayOf.firstOrNull { it.start != null } ?: dayOf.firstOrNull { it.place.isNotEmpty() } ?: dayOf[0]
                    out.add(best.copy(start = starts.firstOrNull(), end = ends.firstOrNull(), place = places.singleOrNull().orEmpty()))
                }
            }
            return out.sortedBy { it.date }
        }
    }
}
