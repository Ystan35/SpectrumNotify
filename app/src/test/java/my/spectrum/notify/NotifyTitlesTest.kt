package my.spectrum.notify

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Every title Notifier.push sends lands in the right Notifications filter (B1: class alerts showed under "Update").
 * The titles are read from the source, so a new or renamed push title fails here until it is sorted.
 */
class NotifyTitlesTest {
    private val src = File("src/main/java/my/spectrum/notify").let { if (it.isDirectory) it else File("app/src/main/java/my/spectrum/notify") }

    /** Each literal push title (with its templates filled in) and the filter it belongs under. */
    private val expected = mapOf(
        "Leave by X for X" to Cat.CLASS,
        "X has started: sign your attendance" to Cat.CLASS,
        "X: signed your attendance?" to Cat.CLASS,
        "X: in class? Mark me present" to Cat.CLASS,
        "Upcoming class in ~X min: X (no link yet)" to Cat.CLASS,
        "Tomorrow: X X" to Cat.CLASS,   // the evening before, from a lecturer's note
        "Tomorrow: X X is X" to Cat.CLASS,
        "Tomorrow: X X: read your lecturer's note" to Cat.CLASS,
        "X: your lecturer's note about your class" to Cat.CLASS,
        "Nothing was changed" to Cat.OTHER,
        "Upcoming: X" to Cat.CLASS,
        "X posted a meeting link" to Cat.CLASS,
        "Bring an umbrella" to Cat.DAILY,
        "X: 2 new" to Cat.MATERIAL,
        "Due in ~Xh: X" to Cat.DEADLINE,
        "Spectrum Notify recovered" to Cat.OTHER,
        "Log in to Spectrum again" to Cat.OTHER,
        "Spectrum Notify is failing" to Cat.OTHER,
        "Spectrum Notify update" to Cat.OTHER,
        "Test" to Cat.OTHER,
    )

    /** Titles built in a variable before the push: the values that variable can take. */
    private val built = mapOf(
        "Online link posted: X" to Cat.CLASS,
        "X: attendance recorded" to Cat.CLASS,
        "X: attendance not signed" to Cat.CLASS,
        "X: check your attendance" to Cat.CLASS,
        "X: class password needed" to Cat.CLASS,
        "X: wrong class password" to Cat.CLASS,
        "X: attendance will be signed at 12:00" to Cat.CLASS,
        "X: attendance will not be signed" to Cat.CLASS,
        "X: nothing was signed" to Cat.CLASS,
        "Upcoming class in ~X min: X" to Cat.CLASS,   // only on the timetable, for a course that signs by itself
        "Upcoming class in ~X min: X · in person" to Cat.CLASS,
        "Recorded class today: X" to Cat.CLASS,
        "Your lecturers' notes: 1 thing to check" to Cat.CLASS,
        "Your lecturers' notes: 3 things to check" to Cat.CLASS,
        "WIA2001: your lecturer changed 1 class" to Cat.CLASS,
        "WIA2001: your lecturer changed 3 classes" to Cat.CLASS,
        "WIA2001: your lecturer's note about your class" to Cat.CLASS,
        "WIA2001: Test 2 on Mon 4 Jan" to Cat.CLASS,
        "WIA2001: Lab Assignment (Lab 9) on Mon 4 Jan and 1 more" to Cat.CLASS,
        "Good morning - Thu 10 Dec" to Cat.DAILY,
        "Classes done for today" to Cat.DAILY,
        "One class to go" to Cat.DAILY,
        "Two classes to go" to Cat.DAILY,
        "4 classes to go" to Cat.DAILY,
        "SN-WFWLJ is fixed in 0.39.1" to Cat.OTHER,
        "Reply to SN-WFWLJ" to Cat.OTHER,
    )

    /** The push calls whose title is not a literal, by file: each is covered by [built] (or is Spectrum's own subject). */
    private val variableTitles = mapOf("Alerts.kt" to 6, "AttendanceMark.kt" to 2, "Feedback.kt" to 1, "Checker.kt" to 1,
        "Notes.kt" to 1)

    // each ${...} (braces may nest) becomes X, or 2 for a count (Cat.of reads ": 2 new"); each $name becomes X
    private fun fill(t: String): String {
        val b = StringBuilder(); var i = 0
        while (i < t.length) {
            if (t.startsWith("\${", i)) {
                var depth = 0; var j = i + 1
                while (j < t.length) { if (t[j] == '{') depth++; if (t[j] == '}' && --depth == 0) break; j++ }
                val inner = t.substring(i, j + 1)
                b.append(if ("size" in inner || "count" in inner) "2" else "X"); i = j + 1
            } else b.append(t[i++])
        }
        return b.toString().replace(Regex("""\$[A-Za-z_][A-Za-z0-9_]*"""), "X")
    }

    private fun pushCalls(): List<Pair<String, String>> {
        val out = ArrayList<Pair<String, String>>()
        val call = Regex("""Notifier\.push\(\s*(?:ctx|this|context)\s*,\s*(?:if \(atStart\) )?""")
        for (f in src.listFiles()!!.filter { it.name.endsWith(".kt") && it.name != "Notifier.kt" }) {
            val text = f.readText()
            for (m in call.findAll(text)) {
                val rest = text.substring(m.range.last + 1)
                out.add(f.name to if (rest.startsWith("\"")) literal(rest) else "")
                // "if (atStart) A else B": the else branch is a title too
                if (m.value.endsWith("if (atStart) ")) {
                    val after = rest.substring(literal(rest).length + 2).trimStart()
                    if (after.startsWith("else")) out.add(f.name to literal(after.removePrefix("else").trimStart()))
                }
            }
        }
        return out
    }

    /** The string literal at the start of [s] (handles ${...} with quotes inside). */
    private fun literal(s: String): String {
        var i = 1; var depth = 0
        val b = StringBuilder()
        while (i < s.length) {
            val c = s[i]
            if (depth == 0 && c == '"') break
            if (c == '$' && s.getOrNull(i + 1) == '{') depth++
            if (c == '}' && depth > 0) depth--
            b.append(c); i++
        }
        return b.toString()
    }

    @Test fun everyPushTitleIsSorted() {
        val calls = pushCalls()
        assertTrue("found the push calls", calls.size >= 20)
        val literals = calls.filter { it.second.isNotEmpty() }.map { fill(it.second) }.toSet()
        for (t in literals) {
            val want = expected[t] ?: throw AssertionError("New push title \"$t\": add it to NotifyTitlesTest with its filter")
            assertEquals("Cat.of(\"$t\")", want, Cat.of(t, ""))
        }
        val vars = calls.filter { it.second.isEmpty() }.groupingBy { it.first }.eachCount()
        assertEquals("push calls with a title built elsewhere", variableTitles, vars)
    }

    @Test fun builtTitlesAreSorted() = built.forEach { (t, want) -> assertEquals("Cat.of(\"$t\")", want, Cat.of(t, "")) }

    @Test fun announcementsAndMaterials() {
        assertEquals(Cat.NEWS, Cat.of("WIA2001: 1 new", "Announcement: exam moved"))
        assertEquals(Cat.MATERIAL, Cat.of("WIA2001: 2 new", "Lab 5 brief.pdf"))
    }

    @Test fun realClassAlertsAreClasses() {
        assertEquals(Cat.CLASS, Cat.of("WIA2001 has started: sign your attendance", ""))
        assertEquals(Cat.CLASS, Cat.of("Upcoming class in ~10 min: WIA2001 · in person", ""))
        assertEquals(Cat.CLASS, Cat.of("Leave by 14:35 for WIA2001", ""))
    }
}
