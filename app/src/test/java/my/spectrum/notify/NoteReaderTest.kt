package my.spectrum.notify

import my.spectrum.notify.NoteReader.Kind.CLASS
import my.spectrum.notify.NoteReader.Kind.DUE
import my.spectrum.notify.NoteReader.Kind.EXAM
import my.spectrum.notify.NoteReader.Kind.TEST
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

/** Notes reworded from real ones: no names, links or ids. */
class NoteReaderTest {
    private val written = LocalDate.of(2026, 12, 20)

    private fun d(month: Int, day: Int) = LocalDate.of(if (month > 6) 2026 else 2027, month, day)

    private data class F(
        val kind: NoteReader.Kind, val date: LocalDate, val lecture: Boolean? = null, val mode: String = "",
        val start: Int? = null, val end: Int? = null, val title: String = "", val place: String = "",
    )

    private fun read(text: String, on: LocalDate = written) = NoteReader.read(text, on)
    private fun rows(r: NoteReader.Reading) = r.findings.map { F(it.kind, it.date, it.lecture, it.mode, it.start, it.end, it.title, it.place) }

    private fun check(text: String, unread: Boolean, vararg expected: F) {
        val r = read(text)
        assertEquals(text, expected.toList(), rows(r))
        assertEquals(text, unread, r.unread)
    }

    private fun lecture(date: LocalDate, mode: String, start: Int? = null, end: Int? = null) = F(CLASS, date, true, mode, start, end)
    private fun tutorial(date: LocalDate, mode: String) = F(CLASS, date, false, mode)

    // ---------------------------------------------------------------- the three samples

    private val sample1 = """
        Mode of classes
        28/12/26 [Lecture] : Recorded videos
        29/12/26 and 31/12/26 (Tutorial) : Recorded video for all OCCs.
        4/1/2027 [Lecture] : Test 2, in-person
        5/1/2027 and 7/1/2027 (Tutorial) : In-person
        Information of Assessments
        The test 2 will be held at 8:00am on 4 Jan 2027. Details will be released soon.
        The final examination will be held at 3:00pm on 25 January 2027 in the Examination Hall (not at the Faculty). Further details will be announced soon
    """.trimIndent()

    @Test fun modeOfClassesAndAssessments() {
        check(
            sample1, false,
            lecture(d(12, 28), "recorded"),
            tutorial(d(12, 29), "recorded"),
            tutorial(d(12, 31), "recorded"),
            lecture(d(1, 4), "inperson"),
            F(TEST, d(1, 4), start = 8 * 60, title = "Test 2"),
            tutorial(d(1, 5), "inperson"),
            tutorial(d(1, 7), "inperson"),
            F(EXAM, d(1, 25), start = 15 * 60, title = "Final exam", place = "Examination Hall (not at the Faculty)"),
        )
        val words = read(sample1).findings.map { it.words }
        assertEquals("28/12/26 [Lecture] : Recorded videos", words[0])
        assertEquals("The test 2 will be held at 8:00am on 4 Jan 2027.", words[4])
    }

    @Test fun weekAnnouncement() = check(
        """
        Week 11 (20-24 December) Announcement:
        Classes on Week 11 (20-24 December) will proceed as follows:
        Lecture (23 Dec 2026): Synchronous via your own OCC online meeting.
        Tutorial (21 or 24 Dec): Asynchronous - Self study Lab 6 to 8, Lab Assignment (Lab 9), Do Tutorial 8 - Please sign in to your asynchronous attendance via specific OCC attendance.
        """.trimIndent(), false,
        tutorial(d(12, 21), "recorded"),
        lecture(d(12, 23), "online"),
        tutorial(d(12, 24), "recorded"),
    )

    @Test fun midTermAnnouncement() {
        val text = """
            Mid Term Exam Announcement
            Date: 6 Januari 2027 (Wed)
            Time: 8.30-9:30 am (Ready by 8:15 am)
            Venue: OCC 20 in Room A, Others will be in Hall 1
            Topics: Until chapter 5
            Format: 20 MCQ Questions
            Lab Assignment (Lab 9): 10%
            Please submit your Lab Assignment (report and video) via your respective OCC tutorial link. The deadline for the report submission will be on the 4th January 2027, 3 pm.
            Presentations will begin in Week 13. Attendance is mandatory.
        """.trimIndent()
        check(
            text, true,
            F(DUE, d(1, 4), start = 15 * 60, title = "Lab Assignment (Lab 9)"),
            F(TEST, d(1, 6), start = 8 * 60 + 30, end = 9 * 60 + 30, title = "Mid Term Exam", place = "OCC 20 in Room A, Others will be in Hall 1"),
        )
        assertTrue(read(text).findings[1].words.contains("Ready by 8:15 am"))
    }

    // ---------------------------------------------------------------- dates

    @Test fun dateForms() {
        fun dates(written: String, vararg days: LocalDate) =
            check("Lecture $written: online", false, *days.map { lecture(it, "online") }.toTypedArray())
        dates("28/12/26", d(12, 28))
        dates("4/1/2027", d(1, 4))
        dates("28.12.2026", d(12, 28))
        dates("4 Jan 2027", d(1, 4))
        dates("4th January 2027", d(1, 4))
        dates("6 Januari 2027 (Wed)", d(1, 6))
        dates("23 Dec", d(12, 23))
        dates("21 or 24 Dec", d(12, 21), d(12, 24))
        dates("29/12/26 and 31/12/26", d(12, 29), d(12, 31))
        dates("20-24 December", d(12, 20), d(12, 21), d(12, 22), d(12, 23), d(12, 24))
        dates("5 & 7 Jan", d(1, 5), d(1, 7))
        dates("28 Dec - 1 Jan", d(12, 28), d(12, 29), d(12, 30), d(12, 31), d(1, 1))
        dates("on 4, 11 and 18 Jan", d(1, 4), d(1, 11), d(1, 18))
    }

    @Test fun dashedDates() {
        check("Lecture 28-12-2026: online", false, lecture(d(12, 28), "online"))
        check("Lecture 28-12-26: online", false, lecture(d(12, 28), "online"))
        check("Lecture 30/12/26-31/12/26: online", false, lecture(d(12, 30), "online"), lecture(d(12, 31), "online"))
        check("Lecture 28-12: online", true)
        check("Test 2 on 28-12", true)
        check("Test 2 on 2026-12-28", true)
    }

    @Test fun aRangeOfClasses() {
        fun all(mode: String, vararg days: LocalDate) = days.map { F(CLASS, it, null, mode) }.toTypedArray()
        check("All classes 28-31 Dec will be online", false, *all("online", d(12, 28), d(12, 29), d(12, 30), d(12, 31)))
        check("Classes 31 Dec - 1 Jan: online", false, *all("online", d(12, 31), d(1, 1)))
        check("Kelas 30 - 31 Disember: dalam talian", false, *all("online", d(12, 30), d(12, 31)))
    }

    @Test fun aPostedRecordingIsNoClassMode() {
        check("The recording will be uploaded on 4 Jan", false)
        check("We will share the recording of the lecture on 4 Jan.", true)
        check("Lecture 4 Jan: recorded video available online", true)
        check("Lecture 4 Jan: face to face, recording will be posted later", false, lecture(d(1, 4), "inperson"))
    }

    @Test fun anOnlineTestIsNotAnOnlineClass() {
        check("Lecture 4 Jan: online test", true, F(TEST, d(1, 4), title = "Online test"))
        check("Lecture 4 Jan: online quiz", true, F(TEST, d(1, 4), title = "Online quiz"))
        check("Lecture 4 Jan: online mid term", true, F(TEST, d(1, 4), title = "Mid term"))
    }

    @Test fun offMeansCancelled() {
        check("Class on 28 Dec is off", false, F(CLASS, d(12, 28), null, "none"))
        check("Classes on Monday 28 Dec are off.", false, F(CLASS, d(12, 28), null, "none"))
        check("Lecture 28 Dec: off", false, lecture(d(12, 28), "none"))
        check("The lecture on 28 Dec will be off.", false, lecture(d(12, 28), "none"))
        check("Lecture 28 Dec: off campus", false)
        check("Lecture 28 Dec: take off your shoes", false)
        check("Lecture 28 Dec: day off", false)
        check("Lecture 28 Dec: the projector will be off", false)
        check("Test 2 on 4 Jan is off", true)
    }

    @Test fun malayAndEnglishNames() {
        fun day(written: String, expected: LocalDate) = check("Kuliah $written: dalam talian", false, lecture(expected, "online"))
        day("Isnin, 4 Januari", d(1, 4))
        day("Selasa (29 Disember)", d(12, 29))
        day("Rabu 3 Mac 2027", d(3, 3))
        day("Khamis 6 Mei", d(5, 6))
        day("Jumaat 1 Januari", d(1, 1))
        day("Sabtu 2 Jan", d(1, 2))
        day("Ahad 3 January", d(1, 3))
        day("Monday, 28 December", d(12, 28))
        day("Thu 31 Dec", d(12, 31))
        check("Kuliah 6 Julai: fizikal", false, F(CLASS, LocalDate.of(2026, 7, 6), true, "inperson"))
        check("Kuliah 3 Ogos: fizikal", false, F(CLASS, LocalDate.of(2026, 8, 3), true, "inperson"))
        check("Kuliah 5 Oktober: fizikal", false, F(CLASS, LocalDate.of(2026, 10, 5), true, "inperson"))
    }

    @Test fun noYearTakesTheNearest() {
        val january = LocalDate.of(2027, 1, 3)
        assertEquals(LocalDate.of(2026, 12, 28), read("Lecture 28 Dec: online", january).findings.single().date)
        assertEquals(LocalDate.of(2027, 1, 4), read("Lecture 4 Jan: online").findings.single().date)
    }

    @Test fun weekHeadingGivesMonthAndYear() = check(
        "Week 11 (20-24 December 2026)\nLecture Wed 23: online\nTutorial 24 (Thu): recorded", false,
        lecture(d(12, 23), "online"),
        tutorial(d(12, 24), "recorded"),
    )

    @Test fun datesThatCannotBeTrusted() {
        check("Lecture 4 Jan 2027 (Tue): online", true)
        check("Lecture 31 Feb: online", true)
        check("Lecture 4 Jan 2025: online", true)
        check("Lecture 4/1: online", true)
        check("Test 2: 2027-01-04", true)
        check("Lecture Jan 4: online", true)
        check("Lecture 28 Dec and 4/1: online", true)
        check("Lecture 5, 28 Dec: online", true)
    }

    @Test fun aThingsNumberIsNoDay() {
        check("Test 2, 4 Jan 2027", false, F(TEST, d(1, 4), title = "Test 2"))
        check("Tutorial 8, 5 Jan: online", false, tutorial(d(1, 5), "online"))
        check("Lab 9 may be submitted later", false)
    }

    // ---------------------------------------------------------------- times

    @Test fun timeForms() {
        fun time(written: String, start: Int, end: Int? = null) =
            check("The lecture on 4 Jan will be online at $written.", false, lecture(d(1, 4), "online", start, end))
        time("8:00am", 8 * 60)
        time("8.30-9:30 am", 8 * 60 + 30, 9 * 60 + 30)
        time("3 pm", 15 * 60)
        time("3.00 petang", 15 * 60)
        time("14:00", 14 * 60)
        time("8:30 pagi", 8 * 60 + 30)
        time("11-1 pm", 11 * 60, 13 * 60)
        check("The lecture on 4 Jan will be online at 2:00.", true)
    }

    // ---------------------------------------------------------------- class kinds and modes

    @Test fun classKinds() {
        for (word in listOf("Lecture", "Kuliah", "[L]", "(L)", "L:")) check("4/1/2027 $word : online", false, lecture(d(1, 4), "online"))
        for (word in listOf("Tutorial", "Tutorial classes", "Lab", "Makmal", "Amali")) {
            check("4/1/2027 $word : online", false, tutorial(d(1, 4), "online"))
        }
        check("Lecture and tutorial on 4 Jan: online", false, F(CLASS, d(1, 4), null, "online"))
        check("All classes on 4 Jan will be online.", false, F(CLASS, d(1, 4), null, "online"))
        check("28/12/26 | L | Recorded videos", false, lecture(d(12, 28), "recorded"))
    }

    @Test fun modeWords() {
        fun mode(expected: String, vararg words: String) {
            for (w in words) check("Lecture 4 Jan: $w", false, lecture(d(1, 4), expected))
        }
        mode("recorded", "recorded video", "recorded videos", "recording", "asynchronous", "async", "self study", "self-paced", "rakaman",
            "Online recorded video", "asynchronous (online)")
        mode("online", "online", "synchronous online", "live on Teams", "live on Google Meet", "live on Zoom", "dalam talian")
        mode("inperson", "in-person", "physical", "face to face", "F2F", "on campus", "bersemuka", "fizikal")
        mode("none", "no class", "cancelled", "dibatalkan", "tiada kelas")
    }

    @Test fun sentenceAndDateBlockShapes() {
        check("The lecture on 28 Dec will be conducted online", false, lecture(d(12, 28), "online"))
        check("Lecture (28 Dec): online", false, lecture(d(12, 28), "online"))
        check("There is no class on 28 Dec.", false, F(CLASS, d(12, 28), null, "none"))
        check(
            "Test 1\nDate: 6 Jan 2027\nTime: 8pm\nVenue: DK1", false,
            F(TEST, d(1, 6), start = 20 * 60, title = "Test 1", place = "DK1"),
        )
    }

    @Test fun linesUnderAHeadingNamingAKind() {
        val r = read("Tutorial classes (recorded videos):\n28 Dec\n4 Jan 2027")
        assertEquals(listOf(tutorial(d(12, 28), "recorded"), tutorial(d(1, 4), "recorded")), rows(r))
        assertEquals("Tutorial classes (recorded videos):\n28 Dec", r.findings[0].words)
        assertEquals(false, r.unread)
        check("Lecture\n28 Dec - online\n4 Jan - recorded", false, lecture(d(12, 28), "online"), lecture(d(1, 4), "recorded"))
        // the heading's mode never reached a date
        check("All classes will be online until further notice.", true)
    }

    // ---------------------------------------------------------------- contradictions

    @Test fun contradictionsGiveNothing() {
        check("Lecture 4 Jan: online or physical", true)
        check("Lecture 4 Jan: hybrid", true)
        check("Lecture 4 Jan: not online", true)
        check("Lecture 4 Jan: no longer online", true)
        check("The lecture on 4 Jan will not be conducted online.", true)
        check("Lecture 4 Jan: physical, no recording", true)
        check("Lecture 4 Jan: online (tentative)", true)
        check("Is the lecture on 4 Jan online?", true)
        check("Lecture 4 Jan: online for OCC 3 only", true)
        check("Watch the recorded video before the lecture on 4 Jan.", true)
        check("Lectures are online until 4 Jan 2027", true)
        check("Date | Lecture | Tutorial\n28 Dec | Online | Physical", true)
        check("Recorded lecture on 28 Dec, the report is for 4 Jan.", true)
        check("The lecture on 28 Dec will not be held.", true)
        check("For OCC 3:\nLecture 4 Jan: online", true)
        check("Lecture\nDate: 4 Jan\nMode: Online", true)
    }

    @Test fun twoLinesThatDisagree() {
        check("Lecture 4 Jan: online\nLecture 4 Jan: recorded", true)
        check("Lecture 4 Jan: online\nThe lecture on 4 Jan has been postponed.", true)
        check("Lecture 4 Jan: online. It has been postponed.", true)
        check("Test 2 on 4 Jan at 8am.\nTest 2 on 4 Jan at 9am.", true)
        check("Test 2 on 4 Jan 2027.\nTest 2 on 11 Jan 2027.", true)
        check("4 Jan 2027: Test 2\nTest 2 on 4 Jan is postponed.", true)
    }

    // ---------------------------------------------------------------- tests, exams, deadlines

    @Test fun oneTestNamedTwice() = check(
        "4 Jan 2027: Test 2\nTest 2 will be held in DK1 at 8pm on 4 Jan 2027.", false,
        F(TEST, d(1, 4), start = 20 * 60, title = "Test 2", place = "DK1"),
    )

    @Test fun theExamIsTheFinalExam() = check(
        "Final exam: 25 Jan 2027\nThe exam will start at 3pm on 25 Jan 2027.", false,
        F(EXAM, d(1, 25), start = 15 * 60, title = "Final exam"),
    )

    @Test fun malayNames() {
        check("Ujian pertengahan semester pada 6 Jan, 8:30 pagi", false,
            F(TEST, d(1, 6), start = 8 * 60 + 30, title = "Ujian pertengahan semester"))
        check("Peperiksaan akhir pada 25 Jan", false, F(EXAM, d(1, 25), title = "Final exam"))
    }

    @Test fun deadlines() {
        check("Submit Assignment 1 by 4 Jan 2027, 11.59pm.", false, F(DUE, d(1, 4), start = 23 * 60 + 59, title = "Assignment 1"))
        check("Quiz 1 submission is due on 4 Jan.", false, F(DUE, d(1, 4), title = "Quiz 1"))
    }

    @Test fun aboutATestIsNotTheTest() {
        check("Revision for Test 2 on 28 Dec.", true)
        check("Test 2 results will be released on 10 Jan.", true)
        check("There is no quiz on 4 Jan.", true)
    }

    @Test fun setAsideWordsStaySilentOrUnread() {
        check("Lecture 4 Jan: face to face, attendance will be recorded", false, lecture(d(1, 4), "inperson"))
        check("Tutorial 5 Jan: submit your video recording", true)
        check("Lecture 4 Jan: Chapter 5", false)
        check("Lab 5 Jan: submit your recorded video", true)
    }

    // ---------------------------------------------------------------- review round 1

    private data class G(val kind: NoteReader.Kind, val date: LocalDate?, val lecture: Boolean? = null, val title: String = "")

    private fun gone(r: NoteReader.Reading) = r.gone.map { G(it.kind, it.date, it.lecture, it.title) }

    /** Nothing is stated, the note is unread, and exactly this is taken back. */
    private fun takesBack(text: String, vararg expected: G) {
        check(text, true)
        assertEquals(text, expected.toList(), gone(read(text)))
    }

    private fun lectureGone(date: LocalDate) = G(CLASS, date, true)

    @Test fun oneKindIsNotTheOther() {
        for (text in listOf(
            "No lecture on 28 Dec but the tutorial goes on as usual",
            "There is no tutorial this week, but the lecture on 28 Dec will be held as usual",
            "Tiada kuliah pada 28 Disember, tutorial berjalan seperti biasa",
            "The lecture on 28 Dec is online, tutorials as usual",
        )) takesBack(text, G(CLASS, d(12, 28)))
        for (both in listOf("Lecture and tutorial", "Lectures & tutorials", "Lecture/tutorial", "Kuliah dan tutorial")) {
            check("$both on 4 Jan: online", false, F(CLASS, d(1, 4), null, "online"))
        }
    }

    @Test fun whatIsTakenBack() {
        takesBack("Correction: the lecture on 28 Dec is in person, not online.", lectureGone(d(12, 28)))
        takesBack("Test 2 has been postponed to 11 Jan", G(TEST, null, title = "Test 2"))
        takesBack("Test 2 on 4 Jan has been moved to 11 Jan", G(TEST, d(1, 4), title = "Test 2"))
        takesBack("Test 2 is postponed from 4 Jan to 11 Jan", G(TEST, d(1, 4), title = "Test 2"))
        takesBack("Test 2 on 4 Jan is cancelled", G(TEST, d(1, 4), title = "Test 2"))
        takesBack("The deadline for Assignment 1 has been extended to 11 Jan", G(DUE, null, title = "Assignment 1"))
        takesBack("Test 2 on 4 Jan at 8am.\nTest 2 on 4 Jan at 9am.", G(TEST, d(1, 4), title = "Test 2"))
        takesBack("Test 2 on 4 Jan 2027.\nTest 2 on 11 Jan 2027.", G(TEST, null, title = "Test 2"))
        takesBack("Lecture 4 Jan: online\nLecture 4 Jan: recorded", lectureGone(d(1, 4)), lectureGone(d(1, 4)))
        takesBack("Lecture 4 Jan: online. It has been postponed.", G(CLASS, d(1, 4)))
        takesBack("The lecture will not be on 4 Jan.", lectureGone(d(1, 4)))
        takesBack("Test 2 will not be on 4 Jan.", G(TEST, d(1, 4), title = "Test 2"))
        takesBack("Assignment 1 is not due on 4 Jan.", G(DUE, d(1, 4), title = "Assignment 1"))
        assertEquals(emptyList<G>(), gone(read(sample1)))
    }

    @Test fun aLiveClassThatIsRecorded() {
        takesBack("Lecture 28 Dec will be recorded", lectureGone(d(12, 28)))
        takesBack("The lecture on 28 Dec is being recorded.", lectureGone(d(12, 28)))
        takesBack("Kuliah 28 Dec akan dirakam", lectureGone(d(12, 28)))
        takesBack("Tutorial classes will be recorded on:\n28 Dec", G(CLASS, d(12, 28), false))
        for (held in listOf("recorded video", "recorded lecture", "recorded class", "recorded session", "recording", "rakaman",
            "pre-recorded", "will be pre-recorded", "asynchronous")) {
            check("Lecture 28 Dec: $held", false, lecture(d(12, 28), "recorded"))
        }
    }

    @Test fun whatIsNoClassKindIsNoMode() {
        check("Lecture 28 Dec: no lecture notes", false)
        check("There are no tutorial questions for 29 Dec.", false)
        check("No lab sheet on 4 Jan.", false)
        check("There is no class test on 4 Jan.", false)
    }

    @Test fun aTopicIsNoMode() {
        check("Lecture 28 Dec: Asynchronous Programming", false)
        check("Lecture 28 Dec: Physical database design", false)
        check("Tutorial 29 Dec: Synchronous sequential circuits", false)
        check("Lecture 28 Dec: Virtual memory", false)
        check("Lecture 28 Dec: the quiz is online", true)
        check("Lecture 28 Dec: Physical-layer protocols", false)
        for (thing in listOf("Online attendance", "Online slides", "Recorded materials", "Online link",
            "Online activity", "Online submission", "Online registration")) {
            takesBack("$thing for the lecture on 28 Dec") // the word belongs to something else: nothing is taken back
        }
        check("Lecture 28 Dec: online learning", false, lecture(d(12, 28), "online"))
        check("Lecture 28 Dec: online via Teams", false, lecture(d(12, 28), "online"))
    }

    @Test fun oneGroupIsNotEveryone() {
        check("Test 2 for OCC 3 on 4 Jan", true)
        check("Submit Assignment 1 by 4 Jan (OCC 3)", true)
        check("For OCC 3:\nTest 2 on 4 Jan", true)
        check("These are the arrangements that have been made for the students who are registered in OCC 3:\nLecture 4 Jan: online", true)
        check("Please take note. This is for OCC 3:\nTest 2 on 4 Jan", true)
        check("All OCCs\nLecture 4 Jan: online", false, lecture(d(1, 4), "online"))
    }

    @Test fun malayWordsForOnlineAndAsUsual() {
        for (word in listOf("atas talian", "secara maya", "maya", "virtual", "virtually")) {
            check("Lecture 4 Jan: $word", false, lecture(d(1, 4), "online"))
        }
        for (usual in listOf("as usual", "as normal", "seperti biasa")) takesBack("Lecture 4 Jan: $usual", lectureGone(d(1, 4)))
    }

    @Test fun aboutAnExamAndNumberedRows() {
        check("Exam tips on 4 Jan", true)
        check("Past year exam on 4 Jan", true)
        check("Past-year final exam on 4 Jan", true)
        check("Soalan lepas peperiksaan akhir pada 4 Jan", true)
        check("4 Jan | Lecture | Tutorial 8 | Online", false, lecture(d(1, 4), "online"))
        check("4 Jan | Tutorial | Lecture 9 | Lab 3 | Online", false, tutorial(d(1, 4), "online"))
    }

    // ---------------------------------------------------------------- review round 2: only what is joined

    private val dec28 = d(12, 28)

    @Test fun whatBelongsToSomethingElseIsNotTheClass() {
        for (text in listOf(
            "The slides for the lecture on 28 Dec are available online.",
            "Attendance for the tutorial on 29 Dec will be taken online.",
            "The materials for the tutorial on 29 Dec have been uploaded online.",
            "Class rep meeting on 28 Dec will be online.",
            "Please sign your attendance online for the lecture on 28 Dec.",
            "Please read the online notes before the lecture on 28 Dec.",
            "Consultation for the lecture on 28 Dec will be online.",
            "Perbincangan untuk kuliah 28 Dis secara dalam talian",
            "Lecture 28 Dec and tutorial sheet online",
            "Kehadiran kuliah 28 Dis secara online",
            "Lecture attendance online 28 Dec",
        )) takesBack(text)
        for (text in listOf("Please let me know if you cannot attend the lecture on 28 Dec.", "Any questions about the lecture on 28 Dec?")) {
            takesBack(text)
        }
    }

    @Test fun aTestDuringTheLecture() {
        check("Quiz 2 will be held during the lecture on 4 Jan (online via Spectrum).", true, F(TEST, d(1, 4), title = "Quiz 2"))
        check("Test 2 will be held during the lecture on 4 Jan and it will be conducted online.", true, F(TEST, d(1, 4), title = "Test 2"))
    }

    @Test fun theTestTakesBackWhatTheNoteNames() {
        takesBack("Test 2: 4 Jan 2027, 9am.\nThe test has been postponed to 11 Jan.", G(TEST, null, title = "Test"))
        takesBack("Final exam: 25 Jan 2027, 9am.\nThe exam has been postponed to 27 Jan.", G(EXAM, null, title = "Exam"))
        takesBack("Mid-term test on 6 Jan 2027, 8.30pm.\nThe midterm has been postponed to 8 Jan.", G(TEST, null, title = "Midterm"))
        takesBack("Kuiz 2 dibatalkan", G(TEST, null, title = "Kuiz 2"))
    }

    @Test fun oneNameKey() {
        fun same(key: String, vararg titles: String) = titles.forEach { assertEquals(it, key, NoteReader.nameKey(it)) }
        same("mid", "Midterm", "Mid-term test", "Mid term exam", "Midterm examination", "Ujian pertengahan semester")
        same("mid2", "Mid term test 2")
        same("final", "Final exam", "Final examination", "Peperiksaan akhir", "Final test")
        same("test2", "Test 2", "Class test 2", "Ujian 2")
        same("quiz1", "Quiz 1", "Kuiz 1")
        same("test", "Test", "Ujian")
        same("finalproject", "Final project")
    }

    @Test fun anotherSittingIsNotTheTest() {
        for (text in listOf(
            "Test 2 for students who missed it will be on 11 Jan 2027, 9am.",
            "Special test for students who missed Test 2: 11 Jan 9am",
        )) takesBack(text)
    }

    @Test fun calledOffInOtherWords() {
        takesBack("Lecture 28 Dec: online\nWe will not have class on 28 Dec.", G(CLASS, dec28))
        takesBack("There won't be any class on 28 Dec.", G(CLASS, dec28))
        takesBack("There is no more lecture on 28 Dec.", lectureGone(dec28))
        takesBack("Kuliah pada 28 Dis tidak diadakan.", lectureGone(dec28))
    }

    @Test fun aTopicSaysNothing() {
        for (topic in listOf("Physical & Data Link Layer", "Physical, Data Link and Network Layers", "Synchronous/asynchronous counters",
            "Noise cancellation", "Chi-square test", "Hypothesis test", "Unit test", "t-test", "Turning off interrupts",
            "Physical Security", "Cancellation of orders")) check("Lecture 28 Dec: $topic", false)
        check("28 Dec | Lecture | Attendance online", false)
        check("28 Dec | Lecture | Physical layer", false)
    }

    @Test fun anExtraClassIsNotYours() {
        takesBack("Extra class on 28 Dec, online via Google Meet.")
        takesBack("Kelas tambahan pada 28 Dis secara dalam talian.")
    }

    @Test fun joinedClassLines() {
        check("Kelas online pada 28 Dis.", false, F(CLASS, dec28, null, "online"))
        check("Kuliah 28 Dis: fizikal di DK1", false, F(CLASS, dec28, true, "inperson", place = "DK1"))
        for (line in listOf("Lecture 28 Dec online due to a workshop.", "Lecture 28 Dec online because I am travelling.",
            "Lecture 28 Dec: online and on Spectrum", "Kuliah pada 28 Dis: online la", "Kuliah 28 Dis akan dibuat secara online",
            "Lecture 28 Dec: we will meet online", "Lecture 28 Dec: it will be online", "We will conduct the lecture online on 28 Dec.",
            "28 Dec | Lecture | Online (MS Teams)", "28 Dec | Lecture | Chapter 3 | Online")) {
            check(line, false, lecture(dec28, "online"))
        }
        check("Lab 29 Dis: bersemuka di makmal", false, tutorial(d(12, 29), "inperson"))
    }

    @Test fun notTheDatedClass() {
        for (line in listOf("online next week", "online from next week", "maybe online", "half online, half physical",
            "online for the first hour", "students who prefer online may email me", "online students must turn on camera")) {
            check("Lecture 28 Dec: $line", true)
        }
    }

    @Test fun testDatesThatAreJoined() {
        fun test2(line: String) = check(line, false, F(TEST, d(1, 4), title = "Test 2"))
        test2("Test 2 (20%) on 4 Jan")
        test2("Test 2 has been set on 4 Jan")
        test2("Test 2 date and time: 4 Jan")
        test2("Test 2 -> 4 Jan")
        check("Please submit your assignment on or before 4 Jan", false, F(DUE, d(1, 4), title = "Assignment"))
        for (line in listOf("Test 2 venue will be announced on 28 Dec", "Test 2 slot booking closes on 28 Dec", "Test 2 marks on 4 Jan",
            "Quiz 1 answers will be discussed on 4 Jan", "4 Jan 2027: the test will be in DK1")) check(line, true)
        check("Lecture 28 Dec: the final exam is online", true)
        // two dates for two things take back neither
        takesBack("Test 2 is on 4 Jan, assignment due 11 Jan")
        takesBack("Quiz 3 opens 4 Jan and closes 11 Jan")
    }

    // ---------------------------------------------------------------- common clear sentences

    @Test fun aCallAppIsOnline() {
        for (text in listOf("Lecture on 28 Dec will be conducted via Microsoft Teams.", "We will meet on MS Teams for the lecture on 28 Dec.",
            "Lecture 28 Dec: MS Teams", "Lecture 28 Dec will be held in Google Meet", "Lecture 28 Dec: online with Zoom")) {
            check(text, false, lecture(dec28, "online"))
        }
        for (text in listOf("Lecture 28 Dec: the recording is on Teams", "Lecture 28 Dec: slides are in Teams",
            "Join the Teams group for the lecture on 28 Dec")) takesBack(text)
        takesBack("Lecture 28 Dec will not be on Teams", lectureGone(dec28))
        takesBack("Lecture 28 Dec will be physical and on Teams", lectureGone(dec28))
        takesBack("Lecture 28 Dec: Zoom lens design") // an app is named: unread, but no mode
    }

    @Test fun twoClassesInOneLine() {
        val both = arrayOf(lecture(dec28, "online"), tutorial(d(12, 29), "inperson"))
        for (between in listOf(", ", "; ", " and ", " while ", " dan ", ", and ")) {
            check("Lecture 28 Dec online${between}tutorial 29 Dec physical", false, *both)
        }
        check("Lecture 28 Dec (online), tutorial 29 Dec (physical)", false, *both)
        check("Lecture 28 Dec online, tutorial 29 Dec physical, lab 30 Dec online", false, *both, tutorial(d(12, 30), "online"))
        // not complete by itself
        check("Lecture 28 Dec online, tutorial 29 Dec", true)
        check("If it rains, lecture 28 Dec online, tutorial 29 Dec physical", true)
    }

    @Test fun aNumberedClass() {
        check("Tutorial 8 - 29 Dec - online", false, tutorial(d(12, 29), "online"))
        check("Tutorial 8 - 15 Jan - online", false, tutorial(d(1, 15), "online"))
        check("Lecture 20 - 24 Dec: online", true)
    }

    @Test fun insteadOfTheOtherMode() {
        check("Lecture 28 Dec will be online instead of physical.", false, lecture(dec28, "online"))
        check("The lecture on 28 Dec is online, not physical.", false, lecture(dec28, "online"))
        check("Kuliah 28 Dis bersemuka bukan online", false, lecture(dec28, "inperson"))
    }

    @Test fun theLecturerCannotHoldIt() {
        takesBack("Due to a conference, I will not be able to conduct the lecture on 28 Dec. Please do self study.", lectureGone(dec28))
        takesBack("We are unable to hold the class on 28 Dec", G(CLASS, dec28))
        takesBack("Saya tidak dapat mengadakan kuliah pada 28 Dis", lectureGone(dec28))
        takesBack("If you cannot attend the lecture on 28 Dec, tell me.")
        takesBack("Lecture 28 Dec: online, not sure", lectureGone(dec28))
    }

    @Test fun theDateLineAfterAName() {
        check("Test 2: Chapter 1-5. Date: 4 Jan", false, F(TEST, d(1, 4), title = "Test 2"))
        check("Ujian 2: bab 1 hingga 5. Tarikh: 4 Jan", false, F(TEST, d(1, 4), title = "Ujian 2"))
        check("Test 2 results are out. Date: 4 Jan", true)
        check("Test 2 marks are out. Date: 4 Jan", true)
    }

    @Test fun aTopicAfterWithOrAColon() {
        check("Lecture 28 Dec: Face to face with ethics", true)
        check("Lecture 28 Dec: Online: the new frontier", true)
    }

    // ---------------------------------------------------------------- HTML, ordinary notes, speed

    @Test fun htmlToPlainText() {
        val html = """
            <p>Mode of <b>classes</b></p>
            <ul><li><span>28/12/26 [<span>Lecture</span>]&nbsp;:&nbsp;Recor<span>ded</span> videos</span></li>
            <li>29/12/26 (Tutorial) : <a href="https://example.com/x">In-person</a></li></ul>
            <table><tr><th>Date</th><th>Class</th><th>Mode</th></tr>
            <tr><td><p>4 Jan 2027</p></td><td><p>Lecture</p></td><td><p>Online</p></td></tr></table>Tom &amp;<br>Jerry
        """.trimIndent()
        val text = NoteReader.plain(html)
        assertEquals(
            "Mode of classes\n28/12/26 [Lecture] : Recorded videos\n29/12/26 (Tutorial) : In-person\n" +
                "Date | Class | Mode\n4 Jan 2027 | Lecture | Online\nTom &\nJerry",
            text,
        )
        check(text, false, lecture(d(12, 28), "recorded"), tutorial(d(12, 29), "inperson"), lecture(d(1, 4), "online"))
        // a layout table with one cell keeps its lines
        assertEquals("One\nTwo", NoteReader.plain("<table><tr><td><p>One</p><p>Two</p></td></tr></table>"))
    }

    @Test fun ordinaryNoteGivesNothing() = check(
        "Dear all,\nThe library will be closed on 25 Dec.\nPlease return your books by 4 Jan 2027.\nOffice hour: 5 Jan at 3pm in Room 2.",
        false,
    )

    @Test(timeout = 10000) fun longJunkEndsFast() {
        val junk = listOf(
            "lecture 1 Jan online test 2 ".repeat(700), "4 Jan 2027 ".repeat(1800), "1, ".repeat(7000), "9".repeat(20000),
            "not ".repeat(5000), "(".repeat(20000), "day: x\n".repeat(3000), "word ".repeat(4000),
        )
        // each takes about 0.2 s; tried again when something else held the computer up
        for (j in junk) assertTrue(j.take(30), (1..3).any {
            val start = System.nanoTime()
            read(j)
            System.nanoTime() - start < 1_000_000_000
        })
    }

    // ---------------------------------------------------------------- this university's words, and what was not understood

    @Test fun notFaceToFaceIsNotInARoom() {
        for (w in listOf("NFTF", "non face to face", "non-face-to-face", "Non F2F")) {
            check("Lecture 4 Jan: $w", false, lecture(d(1, 4), "online"))
            check("Lecture 4 Jan: $w (asynchronous)", false, lecture(d(1, 4), "recorded"))
            check("Lecture 4 Jan: $w, self study", false, lecture(d(1, 4), "recorded"))
        }
    }

    @Test fun aLiveClassSaysWhereOnlyWithAnotherWord() {
        check("Lecture 4 Jan: synchronous online", false, lecture(d(1, 4), "online"))
        check("Lecture 4 Jan: synchronous via Teams", false, lecture(d(1, 4), "online"))
        check("Lecture 4 Jan: synchronous NFTF", false, lecture(d(1, 4), "online"))
        check("Lecture 4 Jan: synchronous, face to face", false, lecture(d(1, 4), "inperson"))
        val r = read("Lecture 4 Jan: synchronous")
        assertEquals(emptyList<F>(), rows(r))
        assertEquals(listOf("Lecture 4 Jan: synchronous"), r.unclear)
    }

    @Test fun theSentencesNotUnderstoodAreGivenAndOnlyThoseWorthTelling() {
        val r = read("Lecture 28 Dec: online\nPresentations will begin in Week 13. Bring your card.")
        assertEquals(listOf("Presentations will begin in Week 13."), r.unclear)
        assertEquals(false, read("Mode: hybrid").unread)
    }

    @Test fun whatIsOverIsKnown() {
        val today = d(1, 10)
        fun over(s: String) = NoteReader.over(s, written, today) { it < 12 }
        assertEquals(true, over("Lab moved, was 4 Jan"))
        assertEquals(true, over("Presentations in weeks 10 and 11"))
        assertEquals(false, over("Presentations in Week 13"))
        assertEquals(false, over("Online from 4 Jan"))
        assertEquals(false, over("Presentations will begin soon"))
    }

    // ---------------------------------------------------------------- a teaching week with no date

    private fun weeks(text: String) = read(text).weeks.map { Triple(it.week, it.lecture, it.mode) }

    @Test fun aWeekAndAModeAreRead() {
        fun w(n: Int, lecture: Boolean?, mode: String) = Triple(n, lecture, mode)
        assertEquals(listOf(w(11, null, "online")), weeks("Dear students, NFTF for week 11."))
        assertEquals(listOf(w(11, null, "online")), weeks("Week 11: NFTF"))
        assertEquals(listOf(w(12, null, "online")), weeks("Class in week 12 will be online"))
        assertEquals(listOf(w(11, true, "online")), weeks("Kuliah minggu 11 secara dalam talian"))
        assertEquals(listOf(w(11, false, "recorded"), w(12, false, "recorded")), weeks("Tutorials in week 11 and 12 are recorded"))
        assertEquals(false, read("Week 11: NFTF").unread)
    }

    @Test fun anUnsureWeekIsToldNotUsed() {
        for (s in listOf("Class in week 12 will not be online", "Week 11 might be online", "Online from week 11 onwards",
            "Classes in weeks 9, 10 and 11 are online", "Weeks 9-12: NFTF", "Tuesday class in week 11 is online",
            "Lecture in week 11 will be recorded", "Week 11: online for OCC 3", "Presentations will begin in Week 13")) {
            val r = read(s)
            assertEquals(s, emptyList<Triple<Int, Boolean?, String>>(), weeks(s))
            assertEquals(s, listOf(s), r.unclear)
        }
    }

    @Test fun aTopicListIsNotAMode() {
        for (s in listOf("Week 5: Virtual Memory", "Week 9: Physical Layer", "Week 7 - Asynchronous JavaScript")) {
            val r = read(s)
            assertEquals(s, emptyList<Triple<Int, Boolean?, String>>(), weeks(s))
            assertEquals(s, emptyList<String>(), r.unclear)
        }
    }

    @Test fun aDateWinsOverTheWeek() {
        val r = read("Week 11 (28 December): online lecture")
        assertEquals(emptyList<Any>(), r.weeks)
    }
}
