package my.spectrum.notify

import android.app.Notification
import android.app.NotificationManager
import android.content.Context
import my.spectrum.notify.NoteReader.Kind
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.robolectric.Shadows.shadowOf
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale

/** What the app does with a note once it is read: the reader's findings are given here, keyed by the note's text. */
class NotesTest : AppFixture() {
    private val code = "WIA3000"   // not in the UM list
    private val said = HashMap<String, List<NoteReader.Finding>>()
    private val takes = HashMap<String, List<NoteReader.Gone>>()
    private val now = System.currentTimeMillis() / 1000

    @Before fun fakeReader() {
        ctx.getSharedPreferences("login_state", 0).edit().putBoolean("hasToken", true).commit()
        Notes.reader = { text, _ -> NoteReader.Reading(said[text.trim()].orEmpty(), "??" in text, takes[text.trim()].orEmpty()) }
    }

    @After fun realReader() { Notes.reader = NoteReader::read }

    private fun cls(mode: String, lecture: Boolean? = true, date: LocalDate = day) =
        NoteReader.Finding(Kind.CLASS, date, lecture, mode, null, null, "", "", "The class is $mode")

    private fun dated(kind: Kind, title: String, date: LocalDate, start: Int? = 9 * 60) =
        NoteReader.Finding(kind, date, null, "", start, null, title, "DK1", "$title is on $date")

    private fun post(id: String, text: String, posted: Long = now - 3600, title: String = "Post $id") =
        Notes.Source("ann:$id", title, "https://moodle.example.edu/mod/forum/discuss.php?d=$id", posted, text, own = title)

    /** What a check does with one course's texts. */
    private fun keep(vararg sources: Notes.Source, posts: Boolean = true) {
        val st = State(ctx)
        val fetched = Notes.Fetched().also { it.sources.addAll(sources); it.posts = posts }
        Notes.keep(ctx, st, Prefs(ctx), 152L, code, fetched, now)
        st.save()
    }

    private fun kept(): List<JSONObject> =
        State(ctx).j.getJSONObject("classNotes").getJSONObject("152").getJSONArray("sources").objs()

    private fun lectureAtTen() = umClass(code, SlotKind.LECTURE, 10 * 60, 11 * 60)
    private val tenOnDay get() = at(10, 0).toEpochSecond()
    private fun items() = Notes.open(ctx, now).flatMap { it.items }

    @Test fun onlyTextsThatSaySomethingAreKeptAndAFailedForumKeepsThePosts() {
        said["A"] = listOf(cls("recorded"))
        keep(post("1", "A"), post("2", "hello"))
        assertEquals(listOf("ann:1"), kept().map { it.getString("key") })
        keep(posts = false)
        assertEquals(listOf("ann:1"), kept().map { it.getString("key") })
        keep()
        assertTrue(kept().isEmpty())
        State(ctx).also { Notes.prune(ctx, it, emptySet()); it.save() }
        assertEquals(0, State(ctx).j.getJSONObject("classNotes").length())
    }

    @Test fun anotherOccsSectionIsNotRead() {
        Prefs(ctx).myGroups = "$code:occ2"
        said["A"] = listOf(cls("recorded"))
        keep(
            Notes.Source("sec:1", "OCC 3", "u", 0L, "A", section = "OCC 3"),
            Notes.Source("sec:2", "OCC 2", "u", 0L, "A", section = "OCC 2"),
        )
        assertEquals(listOf("sec:2"), kept().map { it.getString("key") })
    }

    @Test fun aLongTextIsCutAndCountsAsNotFullyRead() {
        lectureAtTen()
        keep(post("1", "??" + "x".repeat(7000)))
        assertEquals(6000, kept().single().getString("text").length)
        assertTrue(Notes.open(ctx, now).single().unread)
    }

    @Test fun aClassFindingIsAboutYourOwnClassOfThatDayAndKind() {
        lectureAtTen()
        said["A"] = listOf(cls("recorded"), cls("online", lecture = false), cls("online", date = day.plusDays(1)))
        keep(post("1", "A"))
        val item = items().single()
        assertEquals("recorded", item.finding.mode)
        assertEquals(tenOnDay, item.start)
        assertEquals(code, item.course)
    }

    @Test fun whatTheAppAlreadyShowsIsNotAskedUnlessATestIsOnIt() {
        lectureAtTen()
        Timetable.setClassMode(ctx, Timetable.modeKeyAt(ctx, code, tenOnDay), day, "online")
        said["A"] = listOf(cls("online"))
        keep(post("1", "A"))
        assertTrue(Notes.open(ctx, now).isEmpty())
        said["B"] = listOf(cls("online"), dated(Kind.TEST, "Test 1", day))
        keep(post("1", "B"))
        // the class row changes nothing: the test's row says how that day is held
        assertEquals(listOf(Kind.TEST to "online"), items().map { it.finding.kind to it.held })
    }

    @Test fun aNewerNoteThatLeavesTheTimeOutKeepsItAndAsksAgain() {
        val testDay = day.plusDays(5)
        said["bare"] = listOf(dated(Kind.TEST, "Test 2", testDay, null).copy(place = ""))
        said["full"] = listOf(dated(Kind.TEST, "Test 2", testDay, 8 * 60))
        keep(post("2", "bare", now - 60))
        useAll()
        assertTrue(Events.all(ctx).single().allDay)
        keep(post("1", "full", now - 7200), post("2", "bare", now - 60))
        val item = items().single()
        assertEquals("Test 2: 08:00, DK1", item.moved)
        assertEquals("Test 2 is on $testDay\nTest 2 is on $testDay", item.finding.words)
        useAll()
        assertEquals(listOf(8 * 60), Events.all(ctx).map { it.startTime })
    }

    @Test fun aNewerDateOrTimeStillWinsAlone() {
        said["old"] = listOf(dated(Kind.TEST, "Test 2", day.plusDays(5), 8 * 60))
        said["new"] = listOf(dated(Kind.TEST, "Test 2", day.plusDays(9), null).copy(place = ""))
        keep(post("1", "old", now - 7200), post("2", "new", now - 60))
        assertEquals(listOf(null to ""), items().map { it.finding.start to it.place })
    }

    @Test fun aWarningAboutWhatIsOverIsNotShown() {
        val past = LocalDate.now(zone()).minusDays(3)
        Notes.reader = { _, _ -> NoteReader.Reading(emptyList(), true, unclear = listOf("The lab on ${past.dayOfMonth}/${past.monthValue}/${past.year} is moved")) }
        keep(post("1", "A"))
        assertTrue(Notes.open(ctx, now).isEmpty())
    }

    @Test fun yourOwnPlaceWhenYourOccIsSureAndTheSameId() {
        val where = "OCC 4 in Room A, Occ 5 and 6 in Room B; others will be in Main Hall 1"
        said["A"] = listOf(dated(Kind.TEST, "Test 2", day.plusDays(5)).copy(place = where))
        keep(post("1", "A"))
        val before = items().single()
        assertEquals(where, before.place)
        fun occ(n: Int): Notes.Item { Prefs(ctx).myGroups = "$code:occ$n"; return items().single() }
        assertEquals("Room A", occ(4).place)
        assertEquals("Room B", occ(6).place)
        assertEquals("Main Hall 1", occ(9).place)
        assertEquals(before.id, occ(4).id)
        useAll()
        assertEquals("Room A", Events.all(ctx).single().place)
        assertTrue(items().isEmpty())
    }

    @Test fun aTestYouHaveAndADeadlineSpectrumHasAreLeftOut() {
        val later = day.plusDays(5)
        said["A"] = listOf(dated(Kind.TEST, "Test 2", later), dated(Kind.DUE, "Lab 9", later), dated(Kind.DUE, "Essay", later.plusDays(1)))
        keep(post("1", "A"))
        assertEquals(3, items().size)
        Events.save(ctx, Events.Event(1L, "$code Test 2", "", later, 540, 600, Events.REPEAT_NONE, emptyList()))
        val st = State(ctx)
        st.j.put("deadlines", JSONArray().put(JSONObject().put("timesort", later.atTime(23, 0).atZone(zone()).toEpochSecond())
            .put("course", JSONObject().put("id", 152L).put("shortname", code))))
        st.save()
        assertEquals(listOf("Essay"), items().map { it.finding.title })
    }

    @Test fun usingSetsTheClassAndAddsTheTestAndUndoTakesBothBack() {
        lectureAtTen()
        val testDay = day.plusDays(5)
        said["A"] = listOf(cls("recorded"), dated(Kind.TEST, "Test 2", testDay))
        keep(post("1", "A"))
        val was = Timetable.venueAt(ctx, code, tenOnDay)
        val note = Notes.open(ctx, now).single()
        val undo = Notes.use(ctx, note, note.items)
        assertEquals("Recorded", Timetable.venueAt(ctx, code, tenOnDay))
        val event = Events.all(ctx).single()
        assertEquals("$code Test 2", event.title)
        assertEquals(testDay, event.date)
        assertEquals(540 to 600, event.startTime to event.endTime)
        assertEquals("DK1", event.place)
        assertEquals("Test 2 is on $testDay", event.note)
        assertEquals(listOf(120, 1440), event.reminders)
        assertTrue(Notes.open(ctx, now).isEmpty())
        undo()
        assertEquals(was, Timetable.venueAt(ctx, code, tenOnDay))
        assertTrue(Events.all(ctx).isEmpty())
        assertEquals(2, items().size)
    }

    @Test fun eachUndoTakesBackOnlyItsOwn() {
        lectureAtTen()
        said["A"] = listOf(cls("recorded"))
        said["B"] = listOf(dated(Kind.DUE, "Lab 9", day.plusDays(5)))
        keep(post("1", "A"), post("2", "B"))
        val notes = Notes.open(ctx, now)
        val undos = notes.map { Notes.use(ctx, it, it.items) }
        undos[notes.indexOfFirst { n -> n.items.any { it.finding.kind == Kind.DUE } }]()
        assertEquals("Recorded", Timetable.venueAt(ctx, code, tenOnDay))
        assertTrue(Events.all(ctx).isEmpty())
        assertEquals(listOf("Lab 9"), items().map { it.finding.title })
    }

    @Test fun noClassDropsAPlanAndUndoBringsItBack() {
        lectureAtTen()
        said["A"] = listOf(cls("none"))
        keep(post("1", "A"))
        for (how in listOf(Attendance.AUTO, Attendance.TAP)) {
            Attendance.setPlan(ctx, Attendance.Plan(code, tenOnDay, tenOnDay + 3600, how, 1, 152, "p"), now)
            val note = Notes.open(ctx, now).single()
            val undo = Notes.use(ctx, note, note.items)
            assertNull(how, Attendance.plan(ctx, code, tenOnDay))
            undo()
            assertEquals(how, Attendance.plan(ctx, code, tenOnDay))
        }
    }

    @Test fun homeNeverReadsOnTheMainThreadAndEachTextIsReadOnce() {
        var reads = 0
        Notes.reader = { _, _ -> reads++; NoteReader.Reading(emptyList(), true) }
        assertTrue("nothing saved, nothing read", Notes.open(ctx, now).isEmpty() && reads == 0)
        keep(post("1", "?? one"), post("2", "?? two"))
        reads = 0
        Notes.reader = { _, _ -> reads++; NoteReader.Reading(emptyList(), true) }   // forgets what keep() read
        assertTrue(Notes.open(ctx, now).isEmpty() && reads == 0 && !Notes.isRead(ctx))
        Notes.read(ctx)
        repeat(3) { assertEquals(2, Notes.open(ctx, now).size) }
        assertEquals(2, reads)
    }

    @Test fun everyStoredTextStaysInMemory() {
        val st = State(ctx)
        for (cid in 1L..26L) {
            val fetched = Notes.Fetched()
            repeat(12) { fetched.sources.add(post("$cid-$it", "?? $cid $it")) }
            Notes.keep(ctx, st, Prefs(ctx), cid, code, fetched, now)
        }
        st.save()
        assertTrue(Notes.isRead(ctx))
    }

    @Test fun dontUseIsNotAskedAgainAndAnEditedNoteAsksOnlyWhatChanged() {
        lectureAtTen()
        said["A"] = listOf(cls("recorded"))
        keep(post("1", "A"))
        Notes.dismiss(ctx, Notes.open(ctx, now).single())
        keep(post("1", "A"))
        assertTrue(Notes.open(ctx, now).isEmpty())
        said["B"] = listOf(cls("recorded"), dated(Kind.TEST, "Test 2", day.plusDays(5)))
        keep(post("1", "B"))
        assertEquals(listOf(Kind.TEST), items().map { it.finding.kind })
    }

    @Test fun theNewestNoteCounts() {
        lectureAtTen()
        said["old"] = listOf(cls("online"), dated(Kind.TEST, "Test 2", day.plusDays(9)))
        said["new"] = listOf(cls("recorded"), dated(Kind.TEST, "Test 2", day.plusDays(5)))
        keep(post("1", "old", now - 7200), post("2", "new", now - 60))
        assertEquals(listOf("recorded", ""), items().map { it.finding.mode })
        assertEquals(day.plusDays(5), items().last().finding.date)
    }

    @Test fun twoWaysForOneClassInOneNoteIsNotUnderstood() {
        lectureAtTen()
        said["A"] = listOf(cls("recorded"), cls("online", lecture = null))
        keep(post("1", "A"))
        val note = Notes.open(ctx, now).single()
        assertTrue(note.items.isEmpty())
        assertTrue(note.unread)
    }

    @Test fun aNoteNotUnderstoodIsShownUntilAnsweredAndNotWhenOld() {
        keep(post("1", "?? see you", now - 20 * 86400), post("2", "?? check this"))
        val note = Notes.open(ctx, now).single()
        assertEquals("Post 2", note.title)
        val undo = Notes.dismiss(ctx, note)
        assertTrue(Notes.open(ctx, now).isEmpty())
        undo()
        assertEquals(1, Notes.open(ctx, now).size)
    }

    @Test fun anotherAccountIsAskedForItself() {
        fun signedIn(id: Long) = ctx.getSharedPreferences("work", Context.MODE_PRIVATE).edit().putLong("userid", id).commit()
        lectureAtTen()
        said["A"] = listOf(cls("recorded"))
        keep(post("1", "A"))
        signedIn(5)
        Notes.dismiss(ctx, Notes.open(ctx, now).single())
        signedIn(6)
        assertEquals(1, items().size)
        signedIn(5)
        assertTrue(items().isEmpty())
    }

    @Test fun answersTravelInTheSettingsBackup() {
        said["A"] = listOf(dated(Kind.TEST, "Test 2", day.plusDays(5)))
        keep(post("1", "A"))
        Notes.dismiss(ctx, Notes.open(ctx, now).single())
        val file = SettingsBackup.export(ctx)
        ctx.getSharedPreferences("classnotes", Context.MODE_PRIVATE).edit().clear().commit()
        assertEquals(1, items().size)
        SettingsBackup.apply(ctx, SettingsBackup.read(file))
        assertTrue(items().isEmpty())
    }

    @Test fun revisionIsInFreeEveningsBeforeTheTest() {
        val testDay = day.plusDays(5)
        said["A"] = listOf(dated(Kind.TEST, "Test 2", testDay))
        keep(post("1", "A"))
        Events.save(ctx, Events.Event(1L, "Club", "", testDay.minusDays(1), 20 * 60, 21 * 60, Events.REPEAT_NONE, emptyList()))
        val item = items().single()
        val slots = Notes.revision(ctx, item, now)
        assertEquals(listOf(testDay.minusDays(3) to 1200, testDay.minusDays(2) to 1200, testDay.minusDays(1) to 1140), slots)
        val undo = Notes.addRevision(ctx, item, slots)
        assertEquals(3, Events.all(ctx).count { it.title == "$code revision: Test 2" })
        undo()
        assertEquals(1, Events.all(ctx).size)
    }

    // ------------------------------------------------------------ notices

    private fun posted(run: () -> Unit): List<NotifyLog.Entry> {
        val before = NotifyLog.entries(ctx).size
        run()
        return NotifyLog.entries(ctx).drop(before).filter { it.kind == "notif" }
    }

    private fun tell() = posted { val st = State(ctx); Notes.tell(ctx, st, Prefs(ctx), now); st.save() }

    /** The check at [hour]:[minute] on the evening before [day]. */
    private fun evening(hour: Int = 20, minute: Int = 5) = posted {
        val st = State(ctx)
        Notes.evening(ctx, st, Prefs(ctx), day.minusDays(1).atTime(hour, minute).atZone(zone()))
        st.save()
    }

    private fun nm() = ctx.getSystemService(NotificationManager::class.java)

    /** Online for that day, and a note that says recorded. */
    private fun onlineButNoteSaysRecorded() {
        lectureAtTen()
        Timetable.setClassMode(ctx, Timetable.modeKeyAt(ctx, code, tenOnDay), day, "online")
        said["A"] = listOf(cls("recorded"))
        keep(post("1", "A"))
    }

    /** The course has been looked at before: what comes now is news. */
    private fun lookedBefore() {
        keep()
        tell()
    }

    @Test fun aNewQuestionIsToldOnceAndOpensIt() {
        lookedBefore()
        onlineButNoteSaysRecorded()
        val n = tell()
        assertEquals(listOf("$code: your lecturer changed 1 class"), n.map { it.title })
        assertTrue(n.single().body, n.single().body.endsWith("Lecture: Online → Recorded"))
        val tap = shadowOf(nm()).allNotifications.single().contentIntent
        assertEquals(152L, shadowOf(tap).savedIntent.getLongExtra(MainActivity.EXTRA_NOTE, 0L))
        assertTrue(tell().isEmpty())
    }

    @Test fun aNewTestIsToldByName() {
        val testDay = day.plusDays(5)
        said["A"] = listOf(dated(Kind.TEST, "Test 2", testDay))
        lookedBefore()
        keep(post("1", "A"))
        val date = testDay.format(DateTimeFormatter.ofPattern("EEE d MMM", Locale.ENGLISH))
        assertEquals(listOf("$code: Test 2 on $date"), tell().map { it.title })
    }

    @Test fun theEveningBeforeAnUnansweredNoteOffersToUseIt() {
        onlineButNoteSaysRecorded()
        assertTrue("not before its time", evening(19, 0).isEmpty())
        val n = evening().single()
        assertEquals("Tomorrow: $code lecture", n.title)
        assertEquals("Your lecturer's note says recorded. The app still shows Online.\n\"The class is recorded\"", n.body)
        assertEquals(listOf("Use it"), shadowOf(nm()).allNotifications.single().actions.map { it.title.toString() })
        assertTrue("once an evening", evening(21, 0).isEmpty())
    }

    @Test fun theAlarmsRunSendsIt() {
        onlineButNoteSaysRecorded()
        val n = sendAt(day.minusDays(1).atTime(20, 5).atZone(zone()))
        assertTrue(text(n), n.any { it.title == "Tomorrow: $code lecture" })
    }

    @Test fun useItOnTheNoticeMakesThatOneChange() {
        onlineButNoteSaysRecorded()
        val id = items().single().id
        val n = posted { Notes.useItem(ctx, id, now) }
        assertEquals("Recorded", Timetable.venueAt(ctx, code, tenOnDay))
        assertEquals(listOf("Tomorrow: $code lecture is recorded"), shadowOf(nm()).allNotifications.map {
            it.extras.getCharSequence(Notification.EXTRA_TITLE).toString()
        })
        assertTrue("not listed again", n.isEmpty())
        assertTrue(items().isEmpty())
    }

    @Test fun anAnsweredNoteSaysWhatTomorrowIs() {
        onlineButNoteSaysRecorded()
        val note = Notes.open(ctx, now).single()
        Notes.use(ctx, note, note.items)
        assertEquals(listOf("Tomorrow: $code lecture is recorded"), evening().map { it.title })
    }

    @Test fun anAnswerTheNoteContradictsSaysBoth() {
        onlineButNoteSaysRecorded()
        Notes.dismiss(ctx, Notes.open(ctx, now).single())
        val n = evening().single()
        assertTrue(n.body, n.body.startsWith("Your lecturer's note says recorded, but the app shows Online."))
        assertTrue(shadowOf(nm()).allNotifications.single().actions.orEmpty().isEmpty())
    }

    @Test fun aTestTomorrowIsSaidAndNothingElseIsSilent() {
        said["A"] = listOf(dated(Kind.TEST, "Test 2", day.plusDays(2)))
        keep(post("1", "A"))
        assertTrue(evening().isEmpty())
        said["B"] = listOf(dated(Kind.TEST, "Test 2", day))
        keep(post("1", "B"))
        val n = evening().single()
        assertEquals("Tomorrow: $code Test 2", n.title)
        assertEquals("09:00 · DK1\n\"Test 2 is on $day\"", n.body)
    }

    @Test fun theEveningLeavesOutSpectrumsDeadlineButNotADismissedTest() {
        said["A"] = listOf(dated(Kind.DUE, "Essay", day), dated(Kind.TEST, "Test 2", day))
        keep(post("1", "A"))
        Notes.dismiss(ctx, Notes.open(ctx, now).single())
        val st = State(ctx)
        st.j.put("deadlines", JSONArray().put(JSONObject().put("timesort", day.atTime(23, 0).atZone(zone()).toEpochSecond())
            .put("course", JSONObject().put("id", 152L).put("shortname", code))))
        st.save()
        assertEquals(listOf("Tomorrow: $code Test 2"), evening().map { it.title })
    }

    @Test fun anEmptyTimeTurnsTheEveningNoticeOff() {
        onlineButNoteSaysRecorded()
        Prefs(ctx).eveningTime = ""
        assertTrue(evening().isEmpty())
    }

    // ------------------------------------------------------------ what a newer note takes back

    private fun gone(kind: Kind, date: LocalDate?, title: String = "") =
        NoteReader.Gone(kind, date, if (kind == Kind.CLASS) true else null, title, "It is postponed")

    /** An older note, and a newer one ("??" = not all read) that takes [g] back. */
    private fun takenBack(old: NoteReader.Finding, g: NoteReader.Gone) {
        said["old"] = listOf(old)
        takes["?? new"] = listOf(g)
        keep(post("1", "old", now - 7200), post("2", "?? new", now - 60))
    }

    @Test fun aClassTakenBackIsNeverSaidFromTheOlderNote() {
        lectureAtTen()
        takenBack(cls("recorded"), gone(Kind.CLASS, day))
        val note = Notes.open(ctx, now).single()
        assertEquals("Post 2", note.title)
        assertTrue(note.items.isEmpty() && note.unread)
        val n = evening().single()
        assertEquals("Tomorrow: $code lecture: read your lecturer's note", n.title)
        assertEquals("A newer note talks about this class, and the app could not read all of it.\n\"It is postponed\"", n.body)
        val sent = shadowOf(nm()).allNotifications.single()
        assertTrue(sent.actions.orEmpty().isEmpty())
        assertEquals(152L, shadowOf(sent.contentIntent).savedIntent.getLongExtra(MainActivity.EXTRA_NOTE, 0L))
    }

    @Test fun aTestTakenBackByNameIsNotAskedFromAnOlderNote() {
        takenBack(dated(Kind.TEST, "Test 2", day), gone(Kind.TEST, null, "Test 2"))
        assertTrue(items().isEmpty())
        assertEquals("Tomorrow: $code Test 2: read your lecturer's note", evening().single().title)
    }

    @Test fun whatYouHadUsedAndANewerNoteTakesBackIsToldOnce() {
        lectureAtTen()
        said["old"] = listOf(cls("recorded"))
        keep(post("1", "old", now - 7200))
        tell()
        val note = Notes.open(ctx, now).single()
        Notes.use(ctx, note, note.items)
        takenBack(cls("recorded"), gone(Kind.CLASS, day))
        assertEquals(listOf("$code: your lecturer's note about your class"), tell().map { it.title })
        assertTrue(tell().isEmpty())
    }

    @Test fun onlyANameThatMeansOneThingIsOneTest() {
        said["old"] = listOf(dated(Kind.TEST, "Quiz", day.plusDays(2)), dated(Kind.EXAM, "Final exam", day.plusDays(20)))
        said["new"] = listOf(dated(Kind.TEST, "Quiz", day.plusDays(9)), dated(Kind.EXAM, "Final exam", day.plusDays(22)))
        keep(post("1", "old", now - 7200), post("2", "new", now - 60))
        assertEquals(listOf("Quiz" to day.plusDays(9), "Final exam" to day.plusDays(22), "Quiz" to day.plusDays(2)),
            items().map { it.finding.title to it.finding.date })
    }

    @Test fun theTestWithoutANumberTakesBackEveryTest() {
        takenBack(dated(Kind.TEST, "Test 2", day), gone(Kind.TEST, null, "Test"))
        assertTrue(items().isEmpty())
        assertEquals("Tomorrow: $code Test 2: read your lecturer's note", evening().single().title)
    }

    @Test fun theExamTakesBackTheFinalAndTheMidtermButNoTest() {
        val later = day.plusDays(20)
        said["old"] = listOf(dated(Kind.TEST, "Test 2", day.plusDays(3)), dated(Kind.TEST, "Midterm exam", day.plusDays(9)),
            dated(Kind.EXAM, "Final exam", later))
        takes["?? new"] = listOf(gone(Kind.EXAM, null, "Exam"))
        keep(post("1", "old", now - 7200), post("2", "?? new", now - 60))
        assertEquals(listOf("Test 2"), items().map { it.finding.title })
    }

    @Test fun aMidtermSpelledAnotherWayMovesTheSameEvent() {
        said["A"] = listOf(dated(Kind.TEST, "Mid-term test", day.plusDays(5)))
        keep(post("1", "A", now - 7200))
        useAll()
        val made = Events.all(ctx).single()
        said["B"] = listOf(dated(Kind.TEST, "Midterm test", day.plusDays(7)))
        keep(post("1", "A", now - 7200), post("2", "B", now - 60))
        assertTrue(items().single().moved.isNotEmpty())
        useAll()
        assertEquals(listOf(made.id to day.plusDays(7)), Events.all(ctx).map { it.id to it.date })
    }

    // ------------------------------------------------------------ events made from notes

    private fun useAll() = Notes.open(ctx, now).map { Notes.use(ctx, it, it.items) }

    /** A test at 14:00 used, then a newer note that says 08:00. */
    private fun usedThenEarlier(between: () -> Unit = {}) {
        val testDay = day.plusDays(5)
        said["A"] = listOf(dated(Kind.TEST, "Test 2", testDay, 14 * 60))
        keep(post("1", "A", now - 7200))
        useAll()
        between()
        said["B"] = listOf(dated(Kind.TEST, "Test 2", testDay, 8 * 60))
        keep(post("1", "A", now - 7200), post("2", "B", now - 60))
    }

    @Test fun aNewerTimeMovesTheEventMadeFromTheNoteAndUndoPutsItBack() {
        usedThenEarlier()
        val made = Events.all(ctx).single()
        assertEquals("Test 2: 14:00 → 08:00", items().single().moved)
        val undo = useAll().single()
        assertEquals(listOf(made.id to 8 * 60), Events.all(ctx).map { it.id to it.startTime })
        undo()
        assertEquals(listOf(made), Events.all(ctx))
    }

    @Test fun anEventYouChangedIsNeverMoved() {
        usedThenEarlier { Events.save(ctx, Events.all(ctx).single().copy(startTime = 15 * 60, endTime = 16 * 60)) }
        val item = items().single()
        assertEquals(0L to "", item.replaces to item.moved)
        useAll()
        assertEquals(listOf(8 * 60, 15 * 60), Events.all(ctx).map { it.startTime }.sorted())
    }

    // ------------------------------------------------------------ which class

    @Test fun aTimeFarFromYourClassIsAnotherClass() {
        lectureAtTen()
        said["A"] = listOf(cls("recorded").copy(start = 14 * 60))
        keep(post("1", "A"))
        val note = Notes.open(ctx, now).single()
        assertTrue(note.items.isEmpty() && note.unread)
    }

    @Test fun theSlotsKindCountsBeforeTheEventsName() {
        umClass(code, SlotKind.LAB, 10 * 60, 11 * 60)
        session(code, 10 * 60, 60, "Lecture attendance")
        said["A"] = listOf(cls("recorded", lecture = true))
        keep(post("1", "A"))
        assertTrue(items().isEmpty())
        said["B"] = listOf(cls("online", lecture = false))
        keep(post("1", "B"))
        assertEquals(listOf("online"), items().map { it.finding.mode })
    }

    // ------------------------------------------------------------ the first look, and who is asked

    @Test fun aFirstLookIsOneNoticeForAll() {
        lectureAtTen()
        said["A"] = listOf(cls("recorded"), dated(Kind.TEST, "Test 2", day.plusDays(30)))
        keep(post("1", "A"))
        assertEquals(listOf("Your lecturers' notes: 2 things to check"), tell().map { it.title })
        val tap = shadowOf(nm()).allNotifications.single().contentIntent
        assertTrue(!shadowOf(tap).savedIntent.hasExtra(MainActivity.EXTRA_NOTE))
        keep(post("1", "A"))
        assertTrue(tell().isEmpty())
    }

    @Test fun noteMessagesGroupByCourseAndHaveAReviewButton() {
        said["A"] = listOf(dated(Kind.TEST, "Test 2", day.plusDays(2)), dated(Kind.TEST, "Test 3", day.plusDays(3)))
        keep(post("1", "A"))
        val n = tell().single()
        assertEquals(listOf("Review" to "spectrumnotify://review/0"), n.buttons)
        assertEquals(1, n.body.lines().count { code in it })
        assertEquals(3, n.body.lines().size)
    }

    @Test fun aFirstLookWithNothingCloseIsSilentAndStaysSo() {
        said["A"] = listOf(dated(Kind.TEST, "Test 2", day.plusDays(30)))
        keep(post("1", "A"))
        assertTrue(tell().isEmpty())
        keep(post("1", "A"))
        assertTrue(tell().isEmpty())
    }

    @Test fun anUnreadTextIsShownWhenItChangesNotWhenFirstMet() {
        fun week(key: String, text: String) = Notes.Source(key, "Week", "u$key", 0L, text)
        keep(week("sec:1", "?? a"))
        assertTrue(Notes.open(ctx, now).isEmpty())
        keep(week("sec:1", "?? a"), week("sec:2", "?? new section"))
        assertTrue(Notes.open(ctx, now).isEmpty())
        keep(week("sec:1", "?? b"), week("sec:2", "?? new section"))
        assertEquals(listOf("?? b"), Notes.open(ctx, now).map { it.text })
    }

    @Test fun afterLogOutOrBeforeTheFirstCheckNothingIsShownToldOrUsed() {
        onlineButNoteSaysRecorded()
        val id = items().single().id
        Work.unconfirmed(ctx)
        assertTrue(items().isEmpty())
        ctx.getSharedPreferences("work", Context.MODE_PRIVATE).edit().remove("unchecked").commit()
        assertEquals(1, items().size)
        Prefs(ctx).clearToken()
        assertTrue(items().isEmpty())
        assertTrue(tell().isEmpty() && evening().isEmpty())
        assertTrue(posted { Notes.useItem(ctx, id, now) }.isEmpty())
        assertEquals("Online", Timetable.venueAt(ctx, code, tenOnDay))
    }

    @Test fun savedDataOfAnotherAccountShowsTellsAndSavesNothing() {
        onlineButNoteSaysRecorded()
        val id = items().single().id
        State(ctx).also { it.j.put("owner", 999L); it.save() }
        assertTrue(items().isEmpty())
        val before = State(ctx).j.toString()
        assertTrue(tell().isEmpty() && evening().isEmpty())
        assertEquals(before, State(ctx).j.toString())
        assertTrue(posted { Notes.useItem(ctx, id, now) }.isEmpty())
        assertEquals("Online", Timetable.venueAt(ctx, code, tenOnDay))
    }

    // ------------------------------------------------------------ teaching weeks

    @Test fun theBreakHasNoWeekNumber() {
        Prefs(ctx).site = "https://spectrum.um.edu.my"
        val written = LocalDate.of(2026, 11, 20)
        assertEquals(LocalDate.of(2026, 11, 23), Notes.weekDays(ctx, written, 8)?.first)
        assertEquals(LocalDate.of(2026, 12, 7) to LocalDate.of(2026, 12, 13), Notes.weekDays(ctx, written, 9))
        assertNull(Notes.weekDays(ctx, written, 18))
        assertNull(Notes.weekDays(ctx, LocalDate.of(2026, 8, 1), 3))
    }

    @Test fun aWeekIsEachOfYourClassesInItAndAWeekThatIsOverIsNothing() {
        Prefs(ctx).site = "https://spectrum.um.edu.my"
        Notes.reader = NoteReader::read
        // the semester a class you add now belongs to
        val sem = AcademicCalendar.bundled().first { it.label == AcademicCalendar.planningLabel(ctx) }
        val monday = sem.teachStart.plusWeeks(1)   // week 2
        fun slot(n: Int, kind: SlotKind, day: Int) =
            Timetable.saveManual(ctx, "cat-$code-$n", code, "${kind.label} $n", listOf(day), 600, 660, kind, "MM4")
        slot(1, SlotKind.LECTURE, 1)
        slot(2, SlotKind.TUTORIAL, 3)
        slot(3, SlotKind.TUTORIAL, 5)
        fun ts(plus: Long) = monday.plusDays(plus).atTime(10, 0).atZone(zone()).toEpochSecond()
        Timetable.setRoom(ctx, code, ts(4), "Lab 7", false)
        val then = monday.minusDays(2).atTime(9, 0).atZone(zone()).toEpochSecond()
        fun asked(text: String, at: Long): List<Notes.Item> {
            val st = State(ctx)
            val fetched = Notes.Fetched().also { it.sources.add(post("1", text, then)); it.posts = true }
            Notes.keep(ctx, st, Prefs(ctx), 152L, code, fetched, then)
            st.save()
            return Notes.open(ctx, at).flatMap { it.items }
        }
        val all = asked("Dear students, NFTF for week 2.", then)
        assertEquals(listOf(ts(0), ts(2), ts(4)), all.map { it.start })
        assertEquals(listOf("MM4", "MM4", "Lab 7"), all.map { it.now })
        assertEquals(listOf(ts(2), ts(4)), asked("Tutorials in week 2 are recorded", then).map { it.start })
        assertTrue(asked("Week 2: NFTF", ts(8)).isEmpty())
        assertTrue(Notes.open(ctx, ts(8)).isEmpty())
        assertTrue(asked("Week 19: NFTF", then).isEmpty())
        assertEquals(listOf("Week 19: NFTF"), Notes.open(ctx, then).single().unclear)
    }
}
