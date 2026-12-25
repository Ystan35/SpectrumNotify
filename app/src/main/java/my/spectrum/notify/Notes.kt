package my.spectrum.notify

import android.app.Notification
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Looper
import my.spectrum.notify.NoteReader.Kind
import org.json.JSONArray
import org.json.JSONObject
import java.time.LocalDate
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.abs

/**
 * What lecturers' notes on Spectrum say about your classes, tests and deadlines. [NoteReader] reads the words; this
 * keeps the notes (state.json "classNotes"), matches them to your own classes, remembers your answers (per account,
 * SharedPreferences "classnotes") and sends the notices. Nothing changes until you say so. A newer note that takes
 * something back ([NoteReader.Gone]) silences the older one: then you are asked to read it.
 */
object Notes {
    data class Item(
        val id: String,              // stable for the same finding of the same note
        val courseId: Long, val course: String,        // code as the timetable uses it
        val finding: NoteReader.Finding,
        val now: String,             // CLASS: what the app shows for that class today (Timetable.venueAt), "" = unknown
        val start: Long,             // CLASS: start of your own class it is about (epoch s); else 0
        val noteTitle: String, val noteUrl: String,
        val replaces: Long = 0L,     // your event, made from an earlier note, that this one changes; 0 = adds one
        val moved: String = "",      // then what changes: "Test 2: 14:00 → 08:00"
        val held: String = "",       // TEST, EXAM: how that day's class is held, when that needs no row of its own
        val place: String = finding.place,   // your own part of a place given per Occ
    )

    /** [unclear]: the sentences of the note that were not understood. */
    data class Note(
        val courseId: Long, val course: String, val title: String, val url: String, val text: String, val items: List<Item>,
        val unread: Boolean, val unclear: List<String> = emptyList(),
    )

    /**
     * A text of a course as Spectrum sent it. [posted] is 0 when Spectrum gives no time; [section] and [own] are
     * where another Occ would be named; [heading] (subject or page name) is read as the text's first line.
     */
    class Source(
        val key: String, val title: String, val url: String, val posted: Long, val html: String,
        val section: String = "", val own: String = "", val heading: String = "",
    )

    /** What one course fetch found; [posts] = its announcements could be read. */
    class Fetched {
        val sources = ArrayList<Source>()
        var posts = false
    }

    private const val STORE = "classNotes"   // "notes" in state.json is Spectrum's popup notifications
    private const val TOLD = "classNotesTold"
    private const val EVENING = "classNotesEvening"
    private const val MAX_TEXT = 6000
    private const val MAX_SOURCES = 12
    private const val MAX_ANSWERS = 1000
    private const val UNREAD_DAYS = 14L
    /** Hours a revision slot may start at, the best first. */
    private val REVISION_HOURS = listOf(20, 19, 21, 18, 17, 16)

    // ------------------------------------------------------------ reading
    private val memo = ConcurrentHashMap<Pair<String, LocalDate>, NoteReader.Reading>()

    /** Tests put their own findings here. */
    internal var reader: (String, LocalDate) -> NoteReader.Reading = NoteReader::read
        set(value) { field = value; memo.clear() }

    /** A text the reader fails on counts as not understood. */
    private fun readingOf(ctx: Context, text: String, written: LocalDate): NoteReader.Reading =
        memo[text to written] ?: Guard.step(ctx, "notes: reading", NoteReader.Reading(emptyList(), true)) { reader(text, written) }
            .also { memo[text to written] = it }

    /** Whether every saved text is in memory, so [open] costs nothing. */
    fun isRead(ctx: Context): Boolean = !Prefs(ctx).readNotes || stored(State.readOnly(ctx)).all { memo.containsKey(it.text to it.written) }

    /** Reads the saved texts that are not in memory yet. Not for the main thread. */
    fun read(ctx: Context) {
        if (Prefs(ctx).readNotes) stored(State.readOnly(ctx)).forEach { readingOf(ctx, it.text, it.written) }
    }

    // ------------------------------------------------------------ what a check keeps
    /** Keeps the texts of [fetched] that say something, newest first. Runs in the check, which saves [st]. */
    fun keep(ctx: Context, st: State, p: Prefs, cid: Long, code: String, fetched: Fetched, now: Long) {
        val all = st.j.optJSONObject(STORE) ?: JSONObject().also { st.j.put(STORE, it) }
        val before = all.optJSONObject("$cid")
        val old = before?.optJSONArray("sources")?.objs().orEmpty().associateBy { it.str("key") }
        // every text looked at, also those that say nothing: what tells a changed one from one met for the first time
        val seen = before?.optJSONObject("seen")?.let { JSONObject(it.toString()) } ?: JSONObject()
        val mine = Groups.mineSure(p, code)
        val out = ArrayList<JSONObject>()
        val present = HashMap<String, KeptNotes.Now?>()
        for (s in fetched.sources) {
            if (Groups.isForeign("${s.section} ${s.own}", mine)) {
                if (s.key !in present) present[s.key] = null
                continue
            }
            val body = NoteReader.plain(s.html).trim()
            val text = listOf(s.heading.trim(), body).filter { it.isNotEmpty() }.joinToString("\n")
            // shortcut: the first 6,000 characters are kept, a longer note counts as not fully read
            val kept = if (text.length <= MAX_TEXT) text else text.take(MAX_TEXT).let { it.substringBeforeLast('\n', it) }
            val was = seen.optJSONObject(s.key)
            val same = was?.takeIf { it.optInt("h") == kept.hashCode() }
            // written = posted, else the day this wording was first seen
            val at = if (s.posted > 0) s.posted else same?.optLong("at") ?: now
            // newest first: a text with no time of its own is older than the posts on the first look, newer when it changes later
            val order = if (s.posted > 0) s.posted else same?.optLong("t") ?: if (before == null) 0L else now
            val changed = same?.optBoolean("changed") ?: (was != null)
            seen.put(s.key, JSONObject().put("h", kept.hashCode()).put("at", at).put("t", order).put("changed", changed))
            // a post can say it all in its subject; a page's name alone is not a note
            if (text.isEmpty() || body.isEmpty() && !s.key.startsWith("ann:")) continue
            present[s.key] = KeptNotes.Now(s.title, s.url, kept, kept.length < text.length,
                (s.heading + "\n" + s.html).hashCode(), if (s.posted > 0) s.posted else now)
            // "q": this reader version found nothing in this wording, so a later check does not read it again
            val quiet = text.length <= MAX_TEXT && same != null && same.optBoolean("q") &&
                same.optInt("v") == p.buildVersionCode && same.optLong("at") == at
            val reading = if (quiet) null else readingOf(ctx, text, localDt(at).toLocalDate())
            if (reading == null || reading.findings.isEmpty() && reading.weeks.isEmpty() && !reading.unread) {
                seen.getJSONObject(s.key).put("q", true).put("v", p.buildVersionCode)
                continue
            }
            // what [open] will look for is the cut text
            if (kept.length < text.length) readingOf(ctx, kept, localDt(at).toLocalDate())
            out.add(JSONObject().put("key", s.key).put("title", s.title).put("url", s.url).put("at", at).put("t", order)
                .put("text", kept).put("cut", kept.length < text.length).put("posted", s.posted > 0).put("changed", changed))
        }
        if (!fetched.posts) out.addAll(old.values.filter { o -> o.str("key").startsWith("ann:") && out.none { it.str("key") == o.str("key") } })
        out.sortByDescending { it.optLong("t") }
        // before the course's list is replaced: the first run takes that list in
        KeptNotes.keep(ctx, st, cid, code, present, fetched.posts, out)
        // saved also when empty: the course has been looked at. "first" stays until [tell] has had it
        all.put("$cid", JSONObject().put("code", code).put("sources", jobjs(out.take(MAX_SOURCES))).put("seen", seen)
            .put("first", before == null || before.optBoolean("first")))
    }

    /** Forgets the notes of courses not in [courses] any more. */
    fun prune(ctx: Context, st: State, courses: Set<Long>) {
        KeptNotes.prune(ctx, st, courses)
        val all = st.j.optJSONObject(STORE) ?: return
        all.keys().asSequence().toList().filter { (it.toLongOrNull() ?: 0L) !in courses }.forEach { all.remove(it) }
        // memory holds what is stored, no more
        memo.keys.retainAll(stored(st).mapTo(HashSet()) { it.text to it.written })
    }

    // ------------------------------------------------------------ matching your classes
    private class Stored(
        val courseId: Long, val course: String, val key: String, val title: String, val url: String, val text: String,
        val at: Long, val order: Long, val cut: Boolean, val posted: Boolean, val changed: Boolean,
    ) {
        /** The day the note was written: what dates without a year are read from. */
        val written: LocalDate get() = localDt(at).toLocalDate()
    }

    private fun stored(st: State): List<Stored> {
        val all = st.j.optJSONObject(STORE) ?: return emptyList()
        val out = ArrayList<Stored>()
        for (cid in all.keys()) {
            val c = all.optJSONObject(cid) ?: continue
            for (s in c.optJSONArray("sources")?.objs().orEmpty()) out.add(
                Stored(cid.toLongOrNull() ?: 0L, c.str("code"), s.str("key"), s.str("title"), s.str("url"), s.str("text"),
                    s.optLong("at"), s.optLong("t"), s.optBoolean("cut"), s.optBoolean("posted"), s.optBoolean("changed")),
            )
        }
        return out.sortedByDescending { it.order }
    }

    private class Held(val code: String, val start: Long, val end: Long, val lecture: Boolean?)

    /** What older notes said and a newer one, [by], took back with [words]: newest first in [older]. */
    private class Back(val by: Stored, val words: String) {
        val older = ArrayList<Item>()
        val item get() = older.first()
    }

    private val ANY = setOf("test", "exam", "quiz")

    private class Gathered(val notes: List<Pair<Note, Stored>>, val back: List<Back>)

    /** Not after Log out, before a new account's first check, or with data saved for another account. */
    internal fun yours(ctx: Context, st: State = State.readOnly(ctx)) = Work.confirmed(ctx) && Prefs(ctx).loggedIn &&
        st.j.optLong("owner", 0L).let { it == 0L || it == Work.userid(ctx) }

    private fun minuteOf(ts: Long) = localDt(ts).let { it.hour * 60 + it.minute }

    /** A name that means one thing: "Test 2", "Final exam". "Quiz" or "Assignment" can be more than one. */
    private fun once(kind: Kind, title: String) = NoteReader.nameKey(title).let { k ->
        k.any(Char::isDigit) || kind != Kind.DUE && (k.startsWith("final") || k.startsWith("mid"))
    }

    /** Your classes on [date]: as the app shows them, and your timetable's for the days those don't reach. */
    private fun classesOn(ctx: Context, shown: List<Checker.ClassItem>, date: LocalDate): List<Held> {
        val listed = shown.filter { localDt(it.start).toLocalDate() == date }.map {
            val code = it.code.ifEmpty { it.course }.uppercase(Locale.ROOT)
            // the kind you gave the slot first, then what the event is called
            val lecture = when (Timetable.slotAt(ctx, code, it.start)?.kind) {
                SlotKind.LECTURE -> true
                SlotKind.TUTORIAL, SlotKind.LAB -> false
                else -> Checker.preferLecOf(it.name)
            }
            Held(code, it.start, it.end, lecture)
        }
        if (!AcademicCalendar.inTeaching(ctx, date)) return listed
        val midnight = date.atStartOfDay(zone()).toEpochSecond()
        return listed + Timetable.on(Timetable.all(ctx, AcademicCalendar.labelFor(ctx, date)), date).map {
            val lecture = when (it.kind) { SlotKind.LECTURE -> true; SlotKind.CLASS -> Checker.preferLecOf(it.title); else -> false }
            Held(it.course.uppercase(Locale.ROOT), midnight + it.start * 60L, midnight + it.end * 60L, lecture)
        }.filter { m -> listed.none { it.code == m.code && it.start < m.end && m.start < it.end } }
    }

    /**
     * Every kept note with what it says about your coming classes and dates, newest first. Answered or not. The newest
     * note that speaks of a class or a named date is the one that counts, also when it only takes it back.
     * Nothing saved = nothing else is looked at; [classes] is asked only then.
     */
    private fun gather(ctx: Context, st: State, classes: () -> List<Checker.ClassItem>, now: Long): Gathered {
        val notes = if (Prefs(ctx).readNotes && yours(ctx, st)) stored(st) else emptyList()
        if (notes.isEmpty()) return Gathered(emptyList(), emptyList())
        val shown = classes()
        val events = Events.all(ctx)
        val today = localDt(now).toLocalDate()
        val minute = minuteOf(now)
        val days = HashMap<LocalDate, List<Held>>()
        // what a newer note already speaks of: null = it says it, else that note and the words that took it back
        val claimed = HashMap<String, Pair<Stored, String>?>()
        // "the test has been postponed": every name of that kind, in the older notes of that course
        val anyOfKind = HashMap<String, Pair<Stored, String>>()
        val back = LinkedHashMap<String, Back>()
        val readings = notes.map { readingOf(ctx, it.text, it.written) }
        val read = notes.mapIndexed { n, s ->
            val reading = readings[n]
            // what is over by now is not worth a warning
            val unclear = reading.unclear.filterNot { words ->
                NoteReader.over(words, s.written, today) { n -> weekDays(ctx, s.written, n)?.let { it.second < today } == true }
            }.toMutableList()
            // a teaching week becomes its dates; one the calendar does not know is only told
            val ahead = reading.weeks.flatMap { w ->
                val (first, last) = weekDays(ctx, s.written, w.week) ?: run { unclear.add(w.words); return@flatMap emptyList() }
                generateSequence(first) { it.plusDays(1) }.takeWhile { it <= last }
                    .map { NoteReader.Finding(Kind.CLASS, it, w.lecture, w.mode, null, null, "", "", w.words) }.toList()
            }.filterNot { f ->
                // what the note says of a date itself wins over its week
                fun same(kind: Kind, date: LocalDate?, lecture: Boolean?) =
                    kind == Kind.CLASS && date == f.date && (lecture == null || f.lecture == null || lecture == f.lecture)
                reading.findings.any { same(it.kind, it.date, it.lecture) } || reading.gone.any { same(it.kind, it.date, it.lecture) }
            }
            var unread = s.cut || unclear.isNotEmpty() || reading.unclear.isEmpty() && reading.unread
            val items = ArrayList<Item>()
            fun item(f: NoteReader.Finding, start: Long): Item {
                val id = listOf(s.courseId, s.key, f.kind, f.date, f.lecture, f.mode, if (f.kind == Kind.CLASS) start else f.start,
                    f.title, if (f.kind == Kind.CLASS) "" else f.place).joinToString("|")
                val venue = if (f.kind == Kind.CLASS) Timetable.venueAt(ctx, s.course, start) else ""
                val had = if (f.kind == Kind.CLASS) null else made(ctx, events, s.course, f)
                val moved = had?.let { moved(f, ownPlace(ctx, s.course, f.place), it) }.orEmpty()
                return Item(id, s.courseId, s.course, f, venue, start, s.title, s.url,
                    if (had == null || moved.isEmpty()) 0L else had.id, moved, place = ownPlace(ctx, s.course, f.place))
            }
            fun takenBack(by: Pair<Stored, String>, key: String, old: Item) {
                back.getOrPut(key) { Back(by.first, by.second) }.older.add(old)
            }
            fun dayClasses(date: LocalDate) = days.getOrPut(date) { classesOn(ctx, shown, date) }
            fun about(c: Held, lecture: Boolean?) =
                c.code.equals(s.course, true) && (lecture == null || c.lecture == null || lecture == c.lecture)

            val said = LinkedHashMap<Long, ArrayList<NoteReader.Finding>>()
            for (f in (reading.findings + ahead).filter { it.kind == Kind.CLASS && it.date >= today }) {
                var theirs = dayClasses(f.date).filter { about(it, f.lecture) }
                val from = f.start
                if (from != null && theirs.isNotEmpty()) {
                    // more than an hour from yours: another class
                    theirs = theirs.filter { abs(minuteOf(it.start) - from) <= 60 }
                    if (theirs.isEmpty()) unread = true
                }
                for (c in theirs) if (c.end > now) said.getOrPut(c.start) { ArrayList() }.add(f)
            }
            for ((start, findings) in said) {
                val key = "${s.course}|$start"
                // two ways of holding one class in one note: not understood
                val clear = findings.distinctBy { it.mode }.size == 1
                if (key !in claimed) {
                    claimed[key] = null
                    if (clear) items.add(item(findings.first(), start)) else unread = true
                } else {
                    claimed[key]?.let { if (clear) takenBack(it, key, item(findings.first(), start)) }
                }
            }

            fun name(title: String) = "${s.courseId}|${NoteReader.nameKey(title)}"
            val claims = ArrayList<Pair<String, Pair<Stored, String>?>>()
            for (f in reading.findings.filter { it.kind != Kind.CLASS }.map { filled(notes, readings, n, it) }) {
                val alone = name(f.title)
                val on = "$alone|${f.date}"
                val held = if (on in claimed) on else alone.takeIf { it in claimed }   // a newer note has this one
                val by = if (held != null) claimed[held]
                    else anyOfKind["${s.courseId}|${f.kind}|${f.date}"] ?: anyOfKind["${s.courseId}|${f.kind}"]
                claims.add((if (once(f.kind, f.title)) alone else on) to by)
                val time = f.start
                if (f.date < today || f.date == today && time != null && time <= minute) continue
                if (by != null) takenBack(by, on, item(f, 0L)) else if (held == null) items.add(item(f, 0L))
            }
            // after the whole note: it may name one thing twice
            for ((key, by) in claims) if (key !in claimed) claimed[key] = by

            // what this note takes back: older notes must not stand for it
            for (g in reading.gone) {
                val date = g.date
                if (g.kind == Kind.CLASS) {
                    if (date == null || date < today) continue
                    for (c in dayClasses(date)) {
                        val key = "${s.course}|${c.start}"
                        if (c.end > now && about(c, g.lecture) && key !in claimed) claimed[key] = s to g.words
                    }
                } else {
                    val onDate = date?.let { "|$it" }.orEmpty()
                    fun claim(alone: String) {
                        if (alone !in claimed && alone + onDate !in claimed) claimed[alone + onDate] = s to g.words
                    }
                    claim(name(g.title))
                    // "the test has been postponed": it can be any of that kind; "the lab test" cannot
                    if (NoteReader.nameKey(g.title) in ANY) {
                        anyOfKind.putIfAbsent("${s.courseId}|${g.kind}$onDate", s to g.words)
                        // a midterm exam counts as a test for the reader: "the exam" takes it back too
                        if (g.kind == Kind.EXAM) claim(name("Midterm"))
                    }
                }
            }

            items.sortWith(compareBy<Item>({ it.finding.date }, { it.start }, { it.finding.start ?: 0 }))
            Note(s.courseId, s.course, s.title, s.url, s.text, items, unread, unclear) to s
        }
        return Gathered(read, back.values.toList())
    }

    /** Whether [g] takes back what an older note of the same course said of [f]. */
    private fun takesBack(g: NoteReader.Gone, f: NoteReader.Finding): Boolean {
        if (g.kind == Kind.CLASS || g.date != null && g.date != f.date) return false
        val off = NoteReader.nameKey(g.title)
        val name = NoteReader.nameKey(f.title)
        return off == name || off in ANY && (g.kind == f.kind || g.kind == Kind.EXAM && name.startsWith("mid"))
    }

    /**
     * [found] with the time, end and place it leaves out, taken from the newest older note of the course that says
     * them for the same name and date. Stops at one that takes it back or says another date or time.
     */
    private fun filled(notes: List<Stored>, readings: List<NoteReader.Reading>, n: Int, found: NoteReader.Finding): NoteReader.Finding {
        var f = found
        if (readings[n].gone.any { takesBack(it, f) }) return f
        val key = NoteReader.nameKey(f.title)
        for (i in n + 1 until notes.size) {
            if (notes[i].courseId != notes[n].courseId) continue
            val same = readings[i].findings.filter { it.kind == f.kind && NoteReader.nameKey(it.title) == key }
            val old = same.firstOrNull { it.date == f.date }
            if (old == null && same.isNotEmpty() && once(f.kind, f.title)) break
            if (old != null) {
                if (f.start != null && old.start != null && f.start != old.start || f.end != null && old.end != null && f.end != old.end) break
                val more = f.copy(start = f.start ?: old.start, end = f.end ?: old.end, place = f.place.ifEmpty { old.place })
                if (more != f) f = more.copy(words = (f.words + "\n" + old.words).take(300))
            }
            if (readings[i].gone.any { takesBack(it, f) }) break
        }
        return f
    }

    private val PART = Regex("""(?i)\b(?:(occ|group)s?\.?\s*(\d{1,2}(?:\s*(?:,|&|\band\b)\s*(?:(?:occ|group)s?\.?\s*)?\d{1,2}(?!\d))*)|""" +
        """(?:the\s+)?(?:others|rest)(?:\s+(?:of\s+)?(?:the\s+)?(?:occs?|groups?|students))?)\s*(?::\s*|(?:(?:will|shall)\s+(?:be\s+)?)?(?:in|at)\s+)""")
    private val PART_END = Regex("""(?i)(?:\s*(?:[,;.]|\band\b))+\s*$""")
    private val MORE_PARTS = Regex("""(?i)\b(?:occ|group|others|rest)""")

    /** "OCC 3 in Room A, others in Hall 1": your own place when your Occ is sure, else the text as it is. */
    private fun ownPlace(ctx: Context, course: String, place: String): String {
        val heads = PART.findAll(place).toList()
        // 100 characters: the reader may have cut it
        if (place.length >= 100 || heads.isEmpty() || heads[0].range.first != 0) return place
        val mine = Groups.mineSure(Prefs(ctx), course)
        val own = LinkedHashSet<String>()
        var rest = ""
        var sure = false
        for ((i, m) in heads.withIndex()) {
            val where = PART_END.replace(place.substring(m.range.last + 1, heads.getOrNull(i + 1)?.range?.first ?: place.length), "").trim()
            if (where.isEmpty() || MORE_PARTS.containsMatchIn(where)) return place
            val kind = m.groupValues[1].lowercase(Locale.ROOT)
            if (kind.isEmpty()) { rest = where; continue }
            val theirs = Regex("""\d+""").findAll(m.groupValues[2]).flatMap { Groups.tokens("$kind ${it.value}") }.toList()
            if (mine.any { Groups.family(it) == kind }) sure = true
            if (theirs.any { it in mine }) own.add(where)
        }
        if (!sure) return place
        return own.singleOrNull() ?: rest.takeIf { own.isEmpty() && it.isNotEmpty() } ?: place
    }

    /** First and last day of teaching week [n] of the semester [written] falls in; null when the calendar doesn't know. */
    internal fun weekDays(ctx: Context, written: LocalDate, n: Int): Pair<LocalDate, LocalDate>? {
        val s = AcademicCalendar.forDate(ctx, written) ?: return null
        if (n !in 1..20) return null
        // the mid-semester break has no week number
        val start = generateSequence(s.teachStart) { it.plusWeeks(1) }
            .filter { s.breakStart == null || s.breakEnd == null || it < s.breakStart || it > s.breakEnd }
            .elementAt(n - 1)
        return if (start > s.teachEnd) null else start to start.plusDays(6)
    }

    private fun modeShown(venue: String) = when (venue) {
        "" -> ""
        "Online" -> "online"
        Timetable.RECORDED -> "recorded"
        Timetable.NO_CLASS -> "none"
        else -> "inperson"
    }

    private fun eventTitle(item: Item) = "${item.course} ${item.finding.title}"

    private fun sameTitle(e: Events.Event, item: Item): Boolean {
        val bare = if (e.title.startsWith("${item.course} ", true)) e.title.substring(item.course.length + 1) else e.title
        return NoteReader.nameKey(bare) == NoteReader.nameKey(item.finding.title)
    }

    /** Whether [item] would still change something. */
    private fun asks(st: State, events: List<Events.Event>, item: Item): Boolean {
        val f = item.finding
        if (f.kind == Kind.CLASS) return modeShown(item.now) != f.mode
        if (item.replaces != 0L) return true
        val time = f.start?.let { eventTimes(f).first }
        if (events.any { it.occursOn(f.date) && sameTitle(it, item) && (time == null || it.allDay || it.startTime == time) }) return false
        return f.kind != Kind.DUE || !onSpectrum(st, item)
    }

    /** Spectrum's own deadline list has one for that course on that date. */
    private fun onSpectrum(st: State, item: Item): Boolean {
        val due = st.j.optJSONArray("deadlines")?.objs().orEmpty() + st.j.optJSONArray("overdue")?.objs().orEmpty()
        return due.any {
            val course = it.optJSONObject("course")
            (course?.optLong("id") == item.courseId || Timetable.courseCode(course).equals(item.course, true)) &&
                localDt(it.optLong("timesort")).toLocalDate() == item.finding.date
        }
    }

    private fun marker(courseId: Long, url: String, text: String) = "note|$courseId|$url|${text.hashCode()}"
    private fun marker(note: Note) = marker(note.courseId, note.url, note.text)
    private fun marker(s: Stored) = marker(s.courseId, s.url, s.text)

    /** Notes with something still to answer, today or later; newest note first. On the main thread: none until [isRead]. */
    fun open(ctx: Context, now: Long): List<Note> {
        if (Looper.getMainLooper().isCurrentThread && !isRead(ctx)) return emptyList()
        val st = State.readOnly(ctx)
        return toAnswer(ctx, st, gather(ctx, st, { Checker.classes(ctx) }, now), now)
    }

    private fun toAnswer(ctx: Context, st: State, all: Gathered, now: Long): List<Note> {
        if (all.notes.isEmpty()) return emptyList()
        val answered = answers(ctx)
        val events = Events.all(ctx)
        val oldest = localDt(now).toLocalDate().minusDays(UNREAD_DAYS)
        // a class row that changes nothing is not listed: the test on that day says how it is held
        val held = all.notes.flatMap { it.first.items }.filter { it.finding.kind == Kind.CLASS && modeShown(it.now) == it.finding.mode }
            .groupBy({ it.courseId to it.finding.date }) { says(it.finding).lowercase(Locale.ROOT) }
        val takers = all.back.mapTo(HashSet()) { marker(it.by) }
        return all.notes.mapNotNull { (note, s) ->
            val items = note.items.filter { it.id !in answered && asks(st, events, it) }.map { i ->
                if (i.finding.kind != Kind.TEST && i.finding.kind != Kind.EXAM) i
                else i.copy(held = held[i.courseId to i.finding.date]?.distinct()?.singleOrNull().orEmpty())
            }
            // a note not fully understood is shown for a while, so you can read it yourself: a recent post, or a text
            // that changed; not what was simply met for the first time. One that takes something back is shown anyway
            val show = items.isNotEmpty() || note.unread && marker(note) !in answered &&
                (marker(note) in takers || !s.written.isBefore(oldest) && (s.posted || s.changed))
            if (show) note.copy(items = items) else null
        }
    }

    // ------------------------------------------------------------ looking back
    enum class Answer { WAITING, USED, DISMISSED, ANSWERED, NONE }

    /** A kept note as the "Lecturers' notes" page shows it. */
    data class Past(
        val id: String, val courseId: Long, val course: String, val title: String, val url: String, val at: Long,
        val text: String,
        val rows: List<String>,                   // what the app understood, in the Home card's words
        val unread: Boolean,
        val answer: Answer, val answered: Long,   // answered 0 = no date stored
        val gone: String,                         // "" = still on Spectrum
        val earlier: List<Pair<Long, String>>,    // older wordings with their dates, the first one first
        val earlierAnswer: Boolean = false,       // the answer was to an earlier wording, not to [text]
    )

    /** Every kept note, newest first; readable also with the switch off. Reads files and texts: not for the main thread. */
    fun history(ctx: Context, now: Long): List<Past> {
        val st = State.readOnly(ctx)
        if (!yours(ctx, st)) return emptyList()
        val kept = KeptNotes.list(ctx, st)
        if (kept.isEmpty()) return emptyList()
        val open = toAnswer(ctx, st, gather(ctx, st, { Checker.classes(ctx) }, now), now).associateBy { marker(it) }
        val answered = answers(ctx)
        return kept.map { k ->
            val waiting = open[marker(k.courseId, k.url, k.text)]
            val reading = readingOf(ctx, k.text, localDt(k.at).toLocalDate())
            // answered before this app kept notes: that you answered is stored, not how or when
            val current = marker(k.courseId, k.url, k.text) in answered
            fun before() = current || k.earlier.any { marker(k.courseId, k.url, it.second) in answered } ||
                answered.any { it.startsWith("${k.courseId}|${k.key}|") }
            val answer = when {
                waiting != null -> Answer.WAITING
                k.verdict == "used" -> Answer.USED
                k.verdict == "dismissed" -> Answer.DISMISSED
                k.verdict.isNotEmpty() || before() -> Answer.ANSWERED
                else -> Answer.NONE
            }
            Past(
                "${k.courseId}|${k.key}", k.courseId, k.course, k.title, k.url, k.at, k.text,
                if (waiting == null && k.rows.isNotEmpty()) k.rows else rows(k.course, reading, waiting?.items.orEmpty()),
                k.cut || reading.unread, answer, if (answer == Answer.USED || answer == Answer.DISMISSED) k.answered else 0L,
                if (!k.gone) "" else if (k.key.startsWith("ann:")) "No longer in the course's latest posts" else "No longer on the course page",
                k.earlier,
                when {
                    waiting != null -> false
                    k.verdict.isNotEmpty() -> k.stale
                    // no verdict stored: an edited note's answer is for these words only if their own marker says so
                    else -> answer == Answer.ANSWERED && !current && k.earlier.isNotEmpty()
                },
            )
        }
    }

    /** A line for everything [reading] found; where [items] has your own class or event, its line. */
    private fun rows(course: String, reading: NoteReader.Reading, items: List<Item>): List<String> {
        val left = items.toMutableList()
        val found = reading.findings.flatMap { f ->
            val mine = left.filter {
                val g = it.finding
                g.kind == f.kind && g.date == f.date && (if (f.kind == Kind.CLASS) g.lecture == f.lecture else g.title == f.title)
            }
            left.removeAll(mine)
            mine.ifEmpty { listOf(Item("", 0L, course, f, "", 0L, "", "")) }.map(::row)
        }
        fun String.capital() = replaceFirstChar { it.uppercase() }
        // a teaching week: its own dates when they are asked about, else the week as said
        val weeks = if (left.isNotEmpty()) left.map(::row)
            else reading.weeks.map { "Week ${it.week} · ${kindWord(it.lecture).capital()}: ${held(it.mode).capital()}" }
        return found + weeks
    }

    private fun record(ctx: Context, note: Note, verdict: String): () -> Unit =
        KeptNotes.answer(ctx, State.readOnly(ctx), note.courseId, note.url, note.text, verdict, System.currentTimeMillis() / 1000) { k ->
            rows(note.course, readingOf(ctx, k.text, localDt(k.at).toLocalDate()), note.items)
        }

    // ------------------------------------------------------------ events made from notes
    /**
     * Where the signed-in account's map is: course and name -> the event made from that note finding and what it
     * looked like then.
     */
    // shortcut: not in the settings backup; on a restored phone those events count as your own and are not moved
    @Synchronized
    fun eventsKey(ctx: Context): String = Work.ownKey(ctx, sp(ctx), "events")

    private fun madeAll(ctx: Context): JSONObject =
        try { JSONObject(sp(ctx).getString(eventsKey(ctx), "{}") ?: "{}") } catch (e: Exception) { JSONObject() }

    private fun madeName(course: String, f: NoteReader.Finding) =
        "$course|${NoteReader.nameKey(f.title)}" + (if (once(f.kind, f.title)) "" else "|${f.date}")

    private fun fingerprint(e: Events.Event) = e.copy(calendarId = null).hashCode()

    /** The event made from an earlier note about this, if you have not touched it since. */
    private fun made(ctx: Context, events: List<Events.Event>, course: String, f: NoteReader.Finding): Events.Event? {
        val o = madeAll(ctx).optJSONObject(madeName(course, f)) ?: return null
        return events.firstOrNull { it.id == o.optLong("id") && fingerprint(it) == o.optInt("was") }
    }

    private fun remember(ctx: Context, name: String, o: JSONObject?) {
        val all = madeAll(ctx)
        if (o == null) all.remove(name) else all.put(name, o)
        sp(ctx).edit().putString(eventsKey(ctx), all.toString()).apply()
    }

    /** No time = all day, no end = one hour, a deadline ends at its time. */
    private fun eventTimes(f: NoteReader.Finding): Pair<Int, Int> {
        val time = f.start
        return when {
            time == null -> 0 to 24 * 60
            f.kind == Kind.DUE -> maxOf(0, time - 15) to time
            else -> time to (f.end?.takeIf { it > time } ?: minOf(time + 60, 24 * 60 - 1))
        }
    }

    /** "Test 2: 14:00 → 08:00": how the note differs from the event [old]; null = not in date, time or place. */
    private fun moved(f: NoteReader.Finding, place: String, old: Events.Event): String? {
        val changes = ArrayList<String>()
        if (f.date != old.date) changes.add("${day(old.date)} → ${day(f.date)}")
        val time = f.start
        if (time != null && (old.allDay || eventTimes(f).first != old.startTime)) {
            val had = if (old.allDay) "" else Timetable.fmtMin(if (f.kind == Kind.DUE) old.endTime else old.startTime) + " → "
            changes.add(had + Timetable.fmtMin(time))
        }
        // the whole text, saved before your Occ was known, is the same place
        if (place.isNotEmpty() && !place.equals(old.place, true) && !f.place.equals(old.place, true)) {
            changes.add((if (old.place.isEmpty()) "" else "${old.place} → ") + place)
        }
        return if (changes.isEmpty()) null else "${f.title}: ${changes.joinToString(", ")}"
    }

    // ------------------------------------------------------------ your answers
    private fun sp(ctx: Context) = ctx.getSharedPreferences("classnotes", Context.MODE_PRIVATE)

    /** Where the signed-in account's answers are saved. */
    @Synchronized
    fun key(ctx: Context): String = Work.ownKey(ctx, sp(ctx), "answered")

    private fun load(ctx: Context, key: String): Set<String> =
        try { LinkedHashSet(JSONArray(sp(ctx).getString(key, "[]") ?: "[]").strs()) } catch (e: Exception) { emptySet() }

    private fun save(ctx: Context, key: String, ids: Collection<String>) =
        sp(ctx).edit().putString(key, jarr(ids.toList().takeLast(MAX_ANSWERS)).toString()).apply()

    @Synchronized
    private fun answers(ctx: Context): Set<String> = load(ctx, key(ctx))

    /** Returns the ones that were not answered before: only those an undo takes back. */
    @Synchronized
    private fun answer(ctx: Context, ids: List<String>): List<String> {
        val key = key(ctx)
        val old = load(ctx, key)
        val added = ids.distinct().filter { it !in old }
        save(ctx, key, old + added)
        return added
    }

    @Synchronized
    private fun unanswer(ctx: Context, ids: List<String>) {
        val key = key(ctx)
        save(ctx, key, load(ctx, key) - ids.toSet())
    }

    /** From a settings backup: added to what is here, or put back exactly ([own], the import's Undo). */
    @Synchronized
    fun restore(ctx: Context, ids: List<String>, own: Boolean) {
        val key = key(ctx)
        save(ctx, key, if (own) ids else load(ctx, key) + ids)
    }

    /**
     * Uses the ticked items: sets the class mode for that date, adds tests, exams and deadlines as events. The rest of
     * [note]'s items count as answered. Returns undo.
     */
    fun use(ctx: Context, note: Note, ticked: Collection<Item>): () -> Unit {
        val back = apply(ctx, ticked)
        val added = answer(ctx, (note.items + ticked).map { it.id } + marker(note))
        val said = record(ctx, note, if (ticked.isNotEmpty()) "used" else if (note.items.isNotEmpty()) "dismissed" else "answered")
        return { back(); unanswer(ctx, added); said() }
    }

    /** "Don't use": nothing changes, not asked again unless the note changes. Returns undo. */
    fun dismiss(ctx: Context, note: Note): () -> Unit {
        val added = answer(ctx, note.items.map { it.id } + marker(note))
        val said = record(ctx, note, "dismissed")
        return { unanswer(ctx, added); said() }
    }

    /** Makes the changes of [items]; returns how to take back these changes and no others. */
    private fun apply(ctx: Context, items: Collection<Item>): () -> Unit {
        val tt = ctx.getSharedPreferences("timetable", Context.MODE_PRIVATE)
        val before = LinkedHashMap<String, String?>()
        val plans = Attendance.plans(ctx)
        val events = ArrayList<() -> Unit>()
        for (item in items) {
            if (item.finding.kind != Kind.CLASS) {
                events.add(putEvent(ctx, item))
                continue
            }
            val key = Timetable.modeKeyAt(ctx, item.course, item.start)
            val date = localDt(item.start).toLocalDate()
            for (k in listOf("cmode:$key:$date", "croommode:$key:$date")) if (k !in before) before[k] = tt.getString(k, null)
            Timetable.setClassMode(ctx, key, date, item.finding.mode)
        }
        // "no class" drops what was planned to sign: undo brings it back
        val dropped = plans.filter {
            it.how != Attendance.NO && Timetable.cancelledAt(ctx, it.course, it.start) && Attendance.planOf(ctx, it.course, it.start) == null
        }
        if (before.isNotEmpty()) Timetable.changed(ctx)
        return {
            events.asReversed().forEach { it() }
            if (before.isNotEmpty()) {
                val e = tt.edit()
                for ((k, v) in before) if (v == null) e.remove(k) else e.putString(k, v)
                e.apply()
                AttendanceMark.replan(ctx, dropped, System.currentTimeMillis() / 1000)
                Timetable.changed(ctx)
            }
        }
    }

    /** Adds [item]'s test, exam or deadline, or moves the event an earlier note made; returns how to take it back. */
    private fun putEvent(ctx: Context, item: Item): () -> Unit {
        val f = item.finding
        // looked up again: you may have changed the event since the question was drawn
        val old = made(ctx, Events.all(ctx), item.course, f)?.takeIf { it.id == item.replaces }
        // what the note does not repeat stays, on the same day
        val same = old?.takeIf { it.date == f.date }
        val (from, to) = if (f.start == null && same != null) same.startTime to same.endTime else eventTimes(f)
        val event = (old ?: Events.Event(Events.newId(), "", "", f.date, from, to, Events.REPEAT_NONE, Prefs(ctx).testReminds))
            .copy(title = eventTitle(item), note = f.words, date = f.date, startTime = from, endTime = to,
                allDay = f.start == null && (same == null || same.allDay), place = item.place.ifEmpty { same?.place.orEmpty() })
        val name = madeName(item.course, f)
        val before = madeAll(ctx).optJSONObject(name)
        Events.save(ctx, event)
        Events.all(ctx).firstOrNull { it.id == event.id }
            ?.let { remember(ctx, name, JSONObject().put("id", it.id).put("was", fingerprint(it))) }
        return {
            if (old != null) Events.save(ctx, old) else Events.delete(ctx, event.id)
            remember(ctx, name, before)
        }
    }

    // ------------------------------------------------------------ revision
    /**
     * Up to 3 free hours before a test, latest last: evenings first (20:00), else 16:00-22:00, not over a class or
     * event, never on the test's own day, none in the past. The Int is minutes after midnight.
     */
    fun revision(ctx: Context, item: Item, now: Long): List<Pair<LocalDate, Int>> {
        val today = localDt(now).toLocalDate()
        val shown = Checker.classes(ctx)
        val events = Events.all(ctx).filter { !it.allDay }
        // the days before the test, the nearest to it first
        val days = generateSequence(item.finding.date.minusDays(1)) { it.minusDays(1) }.takeWhile { !it.isBefore(today) }.take(21).toList()
        val free = days.flatMap { day ->
            val held = classesOn(ctx, shown, day).filter { !Timetable.cancelledAt(ctx, it.code, it.start) }
            REVISION_HOURS.filter { hour ->
                val ts = day.atTime(hour, 0).atZone(zone()).toEpochSecond()
                ts > now && held.none { it.start < ts + 3600 && it.end > ts } &&
                    events.none { it.occursOn(day) && it.startTime < (hour + 1) * 60 && it.endTime > hour * 60 }
            }.map { day to it * 60 }
        }
        // one a day while there are days
        val spread = free.distinctBy { it.first }
        return (spread + (free - spread.toSet())).take(3).sortedWith(compareBy<Pair<LocalDate, Int>>({ it.first }, { it.second }))
    }

    fun addRevision(ctx: Context, item: Item, slots: List<Pair<LocalDate, Int>>): () -> Unit {
        val ids = slots.map { (date, from) ->
            val id = Events.newId()
            Events.save(ctx, Events.Event(id, "${item.course} revision: ${item.finding.title}", "", date, from,
                minOf(from + 60, 24 * 60 - 1), Events.REPEAT_NONE, emptyList()))
            id
        }
        return { ids.forEach { Events.delete(ctx, it) } }
    }

    // ------------------------------------------------------------ notices
    private fun day(date: LocalDate) = date.format(DateTimeFormatter.ofPattern("EEE d MMM", Locale.ENGLISH))

    private fun kindWord(lecture: Boolean?) = when (lecture) { true -> "lecture"; false -> "tutorial or lab"; else -> "class" }

    private fun held(mode: String) = when (mode) { "online" -> "online"; "recorded" -> "recorded"; "none" -> "cancelled"; else -> "in person" }

    private fun row(item: Item): String {
        val f = item.finding
        if (item.moved.isNotEmpty()) return "${day(f.date)} · ${item.moved}"
        if (f.kind != Kind.CLASS) return day(f.date) + (f.start?.let { ", " + Timetable.fmtMin(it) } ?: "") +
            (if (item.held.isEmpty()) "" else ", ${item.held}") + " · " + f.title
        return "${day(f.date)} · ${kindWord(f.lecture).replaceFirstChar { it.uppercase() }}: ${change(item)}"
    }

    private val SELF_PACED = Regex("""(?i)\basync|\bself[- ]?(?:paced|stud)""")

    /** How a class finding says the class is held. */
    internal fun says(f: NoteReader.Finding) = when (f.mode) {
        "online" -> "Online"
        "recorded" -> Timetable.RECORDED + if (SELF_PACED.containsMatchIn(f.words)) " (self-paced)" else ""
        "none" -> Timetable.NO_CLASS
        else -> "In person"
    }

    /** What the app shows now, a room as "In person (DK1)". */
    internal fun shown(now: String) = if (now in setOf("", "In person", "Online", Timetable.RECORDED, Timetable.NO_CLASS)) now else "In person ($now)"

    /** "In person (DK1) → Recorded"; only the new one when the present state is not known. */
    internal fun change(item: Item) = if (item.now.isEmpty()) says(item.finding) else "${shown(item.now)} → ${says(item.finding)}"

    /** Opens the question on Home; no course = just Home, where the card is. */
    private fun question(ctx: Context, courseId: Long?) = Intent(ctx, MainActivity::class.java)
        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        .apply { if (courseId != null) putExtra(MainActivity.EXTRA_NOTE, courseId) }

    /** The Inbox button of a note message; the course id follows, 0 = every course. */
    const val REVIEW = "spectrumnotify://review/"

    /** A note message: its Inbox record gets a Review button, the phone notification stays as it was. */
    private fun notice(ctx: Context, title: String, body: String, id: Int, courseId: Long, tap: Intent) {
        NotifyLog.add(ctx, "notif", title, body, listOf("Review" to "$REVIEW$courseId"))
        Notifier.push(ctx, title, body, true, id = id, open = "note", openWith = tap, log = false)
    }

    private fun toldBack(back: Back) = "back|${back.item.id}|${marker(back.by)}"

    /** You used an older statement and the app still shows it: the newer note is something new to answer. */
    private fun accepted(back: Back, answered: Set<String>, events: List<Events.Event>) = back.older.any { old ->
        val f = old.finding
        val still = if (f.kind == Kind.CLASS) modeShown(old.now) == f.mode
            else events.any { it.occursOn(f.date) && sameTitle(it, old) }
        old.id in answered && still
    }

    /**
     * After a check: one notification a course for what is new to answer, never twice. A course looked at for the first
     * time is not news: at most one notification for all of them, when something is close. True = [st] changed.
     */
    fun tell(ctx: Context, st: State, p: Prefs, now: Long): Boolean {
        val all = st.j.optJSONObject(STORE) ?: return false
        if (!yours(ctx, st)) return false
        val first = all.keys().asSequence().filter { all.optJSONObject(it)?.optBoolean("first") == true }.toList()
        val firstIds = first.mapNotNull { it.toLongOrNull() }.toSet()
        val told = st.strings(TOLD)
        val gathered = gather(ctx, st, { Checker.classItems(ctx, st, p) }, now)
        val (unseen, fresh) = toAnswer(ctx, st, gathered, now).flatMap { it.items }.filter { it.id !in told }
            .partition { it.courseId in firstIds }
        val answered = answers(ctx)
        val events = Events.all(ctx)
        val back = gathered.back.filter { toldBack(it) !in told && marker(it.by) !in answered && accepted(it, answered, events) }
        if (first.isEmpty() && fresh.isEmpty() && back.isEmpty()) return false

        told.addAll(gathered.notes.filter { it.first.courseId in firstIds }.flatMap { n -> n.first.items.map { it.id } })
        first.forEach { all.optJSONObject(it)?.remove("first") }
        val week = localDt(now).toLocalDate().plusDays(7)
        if (unseen.any { it.finding.date <= week }) {
            val count = unseen.size
            val title = "Your lecturers' notes: $count ${if (count == 1) "thing" else "things"} to check"
            // by course, each named once
            val body = unseen.sortedBy { it.finding.date }.groupBy { it.course }.entries
                .joinToString("\n") { (course, of) -> Shorts.display(ctx, course) + "\n" + of.joinToString("\n", transform = ::row) }
            notice(ctx, title, body, "notes:first".hashCode(), 0L, question(ctx, null))
        }
        for ((courseId, items) in fresh.groupBy { it.courseId }) {
            val name = Shorts.display(ctx, items.first().course)
            val changed = items.count { it.finding.kind == Kind.CLASS && modeShown(it.now) != it.finding.mode }
            val dated = items.filter { it.finding.kind != Kind.CLASS }.sortedBy { it.finding.date }
            val title = when {
                changed > 0 -> "$name: your lecturer changed $changed ${if (changed == 1) "class" else "classes"}"
                dated.isNotEmpty() -> "$name: ${dated[0].finding.title} on ${day(dated[0].finding.date)}" +
                    (if (dated.size > 1) " and ${dated.size - 1} more" else "")
                else -> "$name: your lecturer's note about your class"
            }
            notice(ctx, title, items.sortedBy { it.finding.date }.joinToString("\n", transform = ::row), "notes:$courseId".hashCode(),
                courseId, question(ctx, courseId))
        }
        for ((courseId, of) in back.groupBy { it.by.courseId }) {
            val name = Shorts.display(ctx, of.first().by.course)
            val words = of.map { "\"${it.words}\"" }.distinct().joinToString("\n")
            notice(ctx, "$name: your lecturer's note about your class",
                "A newer note talks about something you had accepted, and the app could not read all of it.\n$words",
                "notes-back:$courseId".hashCode(), courseId, question(ctx, courseId))
        }
        st.putStrings(TOLD, (told + fresh.map { it.id } + back.map(::toldBack)).toList().takeLast(500))
        return true
    }

    /**
     * The evening before (Settings → Daily messages), from saved data: what your notes say about tomorrow. Answered or
     * not, and also when the app shows something else. Once a day; quiet hours count.
     */
    fun evening(ctx: Context, st: State, p: Prefs, now: ZonedDateTime) {
        val hm = parseHm(p.eveningTime) ?: return
        val today = now.toLocalDate()
        if (st.j.optString(EVENING) == today.toString()) return
        if (now.isBefore(now.withHour(hm.first).withMinute(hm.second).withSecond(0).withNano(0))) return
        val all = gather(ctx, st, { Checker.classItems(ctx, st, p) }, now.toEpochSecond())
        val items = all.notes.flatMap { it.first.items }
            // Spectrum's own deadlines have their own reminders; a test is worth a line, also after "Don't use"
            .filter { it.finding.date == today.plusDays(1) && !(it.finding.kind == Kind.DUE && onSpectrum(st, it)) }
        val back = all.back.filter { it.item.finding.date == today.plusDays(1) && it.item.finding.kind != Kind.DUE }
        if (items.isEmpty() && back.isEmpty()) return
        st.j.put(EVENING, today.toString())
        val answered = answers(ctx)
        items.distinctBy { "${it.courseId}|${it.start}|${if (it.start == 0L) it.finding.title else ""}" }
            .forEach { tomorrow(ctx, it, it.id in answered) }
        back.forEach { readIt(ctx, it, marker(it.by) in answered) }
    }

    /** Tomorrow's class or test that a newer note took back without saying it clearly: never the older statement. */
    private fun readIt(ctx: Context, back: Back, answered: Boolean) {
        val item = back.item
        val f = item.finding
        val name = Shorts.display(ctx, item.course)
        val what = if (f.kind == Kind.CLASS) kindWord(f.lecture) else f.title
        val about = when (f.kind) { Kind.CLASS -> "class"; Kind.EXAM -> "exam"; else -> "test" }
        // an answered note is not on Home any more: its page on Spectrum then
        Notifier.push(
            ctx, "Tomorrow: $name $what: read your lecturer's note",
            "A newer note talks about this $about, and the app could not read all of it.\n\"${back.words}\"", true,
            id = "evening:back:${item.id}".hashCode(),
            open = if (answered) back.by.url else "note", openWith = if (answered) null else question(ctx, item.courseId),
        )
    }

    private fun tomorrow(ctx: Context, item: Item, answered: Boolean) {
        val f = item.finding
        val name = Shorts.display(ctx, item.course)
        val words = "\"${f.words}\""
        val id = "evening:${item.id}".hashCode()
        if (f.kind != Kind.CLASS) {
            val facts = item.moved.ifEmpty {
                listOfNotNull(f.start?.let { Timetable.fmtMin(it) }, item.place.takeIf { it.isNotEmpty() }).joinToString(" · ")
            }
            Notifier.push(ctx, "Tomorrow: $name ${f.title}", if (facts.isEmpty()) words else "$facts\n$words", true, id = id)
            return
        }
        if (modeShown(item.now) == f.mode) {
            Notifier.push(ctx, "Tomorrow: $name ${kindWord(f.lecture)} is ${held(f.mode)}", words, true, id = id)
            return
        }
        val shows = when {
            item.now.isEmpty() -> "."
            answered -> ", but the app shows ${item.now}."
            else -> ". The app still shows ${item.now}."
        }
        Notifier.push(
            ctx, "Tomorrow: $name ${kindWord(f.lecture)}", "Your lecturer's note says ${held(f.mode)}$shows\n$words", true,
            actions = if (answered) emptyList() else listOf(useButton(ctx, item.id, id)), id = id,
            open = if (answered) "" else "note", openWith = if (answered) null else question(ctx, item.courseId),
        )
    }

    private fun useButton(ctx: Context, itemId: String, requestCode: Int): Notification.Action {
        val i = Intent(ctx, NoteReceiver::class.java).setData(Uri.parse("spectrumnotify://note/${Uri.encode(itemId)}"))
            .putExtra(NoteReceiver.EXTRA_ITEM, itemId)
        return AttendanceMark.action("Use it",
            PendingIntent.getBroadcast(ctx, requestCode, i, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE))
    }

    /** "Use it" on the evening notice: that one change, if the note still says it. */
    fun useItem(ctx: Context, itemId: String, now: Long = System.currentTimeMillis() / 1000) {
        val st = State.readOnly(ctx)
        if (!yours(ctx, st)) return
        val note = gather(ctx, st, { Checker.classItems(ctx, st, Prefs(ctx)) }, now).notes.map { it.first }
            .firstOrNull { n -> n.items.any { it.id == itemId } }
        val item = note?.items?.first { it.id == itemId }
        val id = "evening:$itemId".hashCode()
        if (note == null || item == null) {
            Notifier.push(ctx, "Nothing was changed", "The note or your class has changed since this reminder.", true,
                id = id, log = false, ignoreQuiet = true)
            return
        }
        apply(ctx, listOf(item))
        answer(ctx, listOf(item.id))
        record(ctx, note.copy(items = listOf(item)), "used")
        Notifier.push(ctx, "Tomorrow: ${Shorts.display(ctx, item.course)} ${kindWord(item.finding.lecture)} is ${held(item.finding.mode)}",
            "The app shows it that way now.\n\"${item.finding.words}\"", true, id = id, log = false, ignoreQuiet = true)
    }
}
