package my.spectrum.notify

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File

class WorkTest : AppFixture() {
    private val soon = System.currentTimeMillis() / 1000 + 3600

    private fun health() = ctx.getSharedPreferences("health", Context.MODE_PRIVATE)

    private fun deadline(id: Long, name: String, course: String, ts: Long = soon) = JSONObject().put("id", id).put("name", name)
        .put("timesort", ts).put("course", JSONObject().put("fullname", course))

    private fun saveDeadlines(vararg e: JSONObject) =
        File(ctx.filesDir, "state.json").writeText(JSONObject().put("deadlines", JSONArray(e.toList())).toString())

    private fun row(course: String, ts: Long = soon) = "$course\nDue: ${fmtTime(ts)}"

    @Test fun twoTasksOfOneNameTickSeparately() {
        saveDeadlines(deadline(1, "Quiz 1", "A COURSE"), deadline(2, "Quiz 1", "B COURSE"))
        Checker.setTaskDone(ctx, "Quiz 1", true, 1, soon)
        assertTrue(Checker.isTaskDone(ctx, "Quiz 1", 1, soon))
        assertFalse(Checker.isTaskDone(ctx, "Quiz 1", 2, soon))
        assertTrue("its Notifications row", Checker.isTaskDone(ctx, "Quiz 1", text = row("A COURSE")))
        assertFalse("the other course's row", Checker.isTaskDone(ctx, "Quiz 1", text = row("B COURSE")))
    }

    @Test fun tickingFromNotificationsFindsTheDeadlineByCourseLine() {
        saveDeadlines(deadline(1, "Quiz 1", "A COURSE"), deadline(2, "Quiz 1", "B COURSE"))
        Checker.setTaskDone(ctx, "Quiz 1", true, text = "Still a draft: not handed in yet\n" + row("B COURSE"))
        assertFalse(Checker.isTaskDone(ctx, "Quiz 1", 1, soon))
        assertTrue(Checker.isTaskDone(ctx, "Quiz 1", 2, soon))
        Checker.setTaskDone(ctx, "Quiz 1", false, text = row("B COURSE"))
        assertFalse(Checker.isTaskDone(ctx, "Quiz 1", 2, soon))
        assertFalse(Checker.isTaskDone(ctx, "Quiz 1", text = row("B COURSE")))
    }

    @Test fun aRowStaysDoneAfterItsDeadlineLeavesTheList() {
        saveDeadlines(deadline(1, "Quiz 1", "A COURSE"))
        Checker.setTaskDone(ctx, "Quiz 1", true, 1, soon)
        saveDeadlines()
        assertTrue(Checker.isTaskDone(ctx, "Quiz 1", text = row("A COURSE")))
        assertFalse(Checker.isTaskDone(ctx, "Quiz 1", text = row("B COURSE")))
    }

    @Test fun oldNameTicksMoveOnceAndSpareLaterTasks() {
        health().edit().putStringSet("doneTasks", setOf("quiz 1")).commit()
        saveDeadlines(deadline(1, "Quiz 1", "A COURSE"), deadline(2, "Quiz 1", "B COURSE"))
        // as before the change, both that were listed then stay silent
        assertTrue(Checker.isTaskDone(ctx, "Quiz 1", 1, soon))
        assertTrue(Checker.isTaskDone(ctx, "Quiz 1", 2, soon))
        saveDeadlines(deadline(3, "Quiz 1", "C COURSE"))
        assertFalse("a later task of the same name still reminds", Checker.isTaskDone(ctx, "Quiz 1", 3, soon))
    }

    @Test fun nameTicksWaitForAFirstCheck() {
        health().edit().putStringSet("doneTasks", setOf("quiz 1")).commit()
        assertTrue(Checker.isTaskDone(ctx, "Quiz 1"))
        saveDeadlines(deadline(1, "Quiz 1", "A COURSE"))
        assertTrue(Checker.isTaskDone(ctx, "Quiz 1", 1, soon))
    }

    private fun near(h: Int, m: Int, course: String = "WIA2001") = Work.nearClass(ctx, at(h, m).toEpochSecond(), course)

    @Test fun classTimeGuardAtItsEdges() {
        session("WIA2001", 10 * 60, 60)
        assertFalse(near(9, 44))
        assertTrue(near(9, 45))
        assertTrue(near(11, 15))
        assertFalse(near(11, 16))
    }

    @Test fun aCorrectedClassCountsAtBothTimes() {
        session("WIA2001", 8 * 60, 60)
        Timetable.setTimeOverride(ctx, "WIA2001|$wd|480|540", 10 * 60, 11 * 60)
        assertTrue("Spectrum's time", near(8, 30))
        assertTrue("yours", near(10, 30))
    }

    @Test fun anIgnoredClassStillCounts() {
        Prefs(ctx).skipClasses = "WIA2001"
        session("WIA2001", 10 * 60, 60)
        assertTrue(near(10, 30))
    }

    @Test fun aCourseWithNoReadableNameIsNeverKnown() {
        session("", 23 * 60, 30).getJSONObject("course").put("fullname", "")
        saveCalendar()
        assertTrue(near(12, 0, "Class"))
        assertFalse(near(22, 0, "Class"))
    }

    @Test fun aSessionThatJustEndedStillCountsAfterTheNextCheck() {
        session("WIA2001", 9 * 60, 120)
        session("GIG1001", 15 * 60, 60)
        val st = State(ctx)
        Work.keepEnded(ctx, st, at(11, 5).toEpochSecond())
        st.j.put("cal", JSONArray().put(cal[1]))   // Spectrum's next reply: the ended one is gone
        st.save()
        assertTrue(near(11, 5, "GIG1001"))
        assertFalse(near(11, 16, "GIG1001"))
        val later = State(ctx)
        Work.keepEnded(ctx, later, at(11, 20).toEpochSecond())
        assertEquals(0, later.j.getJSONArray("calEnded").length())
    }

    @Test fun learnedAndOwnWeeklyClassesCount() {
        session("GIG1001", 20 * 60, 60)
        val st = State(ctx)
        st.j.put("tt_auto", JSONArray().put(JSONObject().put("key", "WIA2001|$wd|600|660").put("course", "WIA2001")
            .put("day", wd).put("start", 600).put("end", 660)))
        st.save()
        umClass("WIA2002", SlotKind.LECTURE, 13 * 60, 14 * 60)
        assertTrue(near(10, 30, "GIG1001"))
        assertTrue(near(13, 30, "GIG1001"))
        assertFalse(near(12, 0, "GIG1001"))
        assertFalse("known from the weekly class", near(12, 0, "WIA2001"))
        assertFalse("known from your own", near(12, 0, "WIA2002"))
    }

    @Test fun aRestoredNameTickCountsBeforeTheFirstCheck() {
        health().edit().putStringSet("doneTasks", setOf("quiz 1")).commit()
        assertTrue(Checker.isTaskDone(ctx, "Quiz 1", 5, soon))
        Checker.setTaskDone(ctx, "Quiz 1", false, 5, soon)
        assertFalse(Checker.isTaskDone(ctx, "Quiz 1", 5, soon))
    }

    @Test fun aCourseWithNoKnownClassCountsAllDay() {
        session("GIG1001", 23 * 60, 30)
        assertFalse(near(7, 59))
        assertTrue(near(8, 0))
        assertTrue(near(21, 59))
        assertFalse(near(22, 0))
        assertFalse("that course has a class", near(12, 0, "GIG1001"))
    }

    @Test fun onlyListedFunctionsAreOffered() {
        assertFalse(Work.can(ctx, "a_b"))
        Work.saveFunctions(ctx, JSONObject("""{"functions":[{"name":"a_b","version":"1"}]}"""))
        assertTrue(Work.can(ctx, "a_b"))
        assertFalse(Work.can(ctx, "c_d"))
    }

    @Test fun anotherAccountClearsTheOldResults() {
        val marks = ctx.getSharedPreferences("marks", Context.MODE_PRIVATE)
        fun fill() {
            marks.edit().putString("course:1", "x").commit()
            Attendance.record(ctx, "WIA2001", 100, "Present", 100)
        }
        Work.account(ctx, 5)
        fill()
        Work.account(ctx, 5)
        assertTrue(marks.contains("course:1"))
        Work.account(ctx, 6)
        assertFalse(marks.contains("course:1"))
        assertFalse(Attendance.marked(ctx, "WIA2001", 100))
        // Log out, then a different account: what an old check saved in between goes too
        Work.forget(ctx)
        fill()
        Work.account(ctx, 7)
        assertFalse(Attendance.marked(ctx, "WIA2001", 100))
    }

    @Test fun anotherAccountSeesNeitherTheListNorTheTicksOfTheFirst() {
        fun list() = Todo.all(ctx).map { it.text }
        Work.account(ctx, 5)
        Todo.add(ctx, "buy calculator")
        saveDeadlines(deadline(1, "Quiz 1", "A COURSE"))
        Checker.setTaskDone(ctx, "Quiz 1", true, 1, soon)
        Work.forget(ctx)
        assertEquals("Log out changes neither", listOf("buy calculator"), list())
        assertTrue(Checker.isTaskDone(ctx, "Quiz 1", 1, soon))
        State(ctx).apply { putStrings("deadlines_sent", listOf("dl:1:$soon:24")); save() }
        Work.account(ctx, 6)
        assertFalse("sent for the first account", State(ctx).j.has("deadlines_sent"))
        assertEquals(emptyList<String>(), list())
        assertFalse(Checker.isTaskDone(ctx, "Quiz 1", 1, soon))
        assertFalse(State(ctx).j.has("deadlines"))
        Todo.add(ctx, "print notes")
        Work.account(ctx, 5)
        assertEquals(listOf("buy calculator"), list())
        Work.account(ctx, 6)
        assertEquals(listOf("print notes"), list())
    }

    @Test fun eachAccountHasItsOwnNotificationHistory() {
        fun titles() = NotifyLog.entries(ctx).map { it.title }
        Work.account(ctx, 5)
        val mine = NotifyLog.add(ctx, "notif", "Due in ~20h: Draft essay")
        NotifyLog.markDone(ctx, mine)
        Prefs(ctx).lastSeen = 1000
        Work.forget(ctx)
        Work.account(ctx, 6)
        assertEquals(emptyList<String>(), titles())
        assertEquals(0L, Prefs(ctx).lastSeen)
        NotifyLog.add(ctx, "notif", "theirs")
        Prefs(ctx).lastSeen = 2000
        Work.account(ctx, 5)
        assertEquals(listOf("Due in ~20h: Draft essay"), titles())
        assertTrue(NotifyLog.isDone(ctx, mine))
        assertEquals(1000L, Prefs(ctx).lastSeen)
        Work.account(ctx, 6)
        assertEquals(listOf("theirs"), titles())
        assertEquals(2000L, Prefs(ctx).lastSeen)
    }

    private fun savedId(id: Long) = ctx.getSharedPreferences("work", Context.MODE_PRIVATE).edit().putLong("userid", id).commit()
    private fun history() = NotifyLog.entries(ctx).map { it.title }
    private fun todos() = Todo.all(ctx).map { it.text }

    private fun shows(title: String, seen: Long, item: String) {
        assertEquals(listOf(title), history())
        assertEquals(seen, Prefs(ctx).lastSeen)
        assertEquals(listOf(item), todos())
    }

    private fun showsNothing() {
        assertEquals(emptyList<String>(), history())
        assertEquals(0L, Prefs(ctx).lastSeen)
        assertEquals(emptyList<String>(), todos())
    }

    @Test fun aKillBetweenASwitchAndItsSaveLosesNothing() {
        Work.account(ctx, 5)
        NotifyLog.add(ctx, "notif", "mine"); Prefs(ctx).lastSeen = 1000; Todo.add(ctx, "my item")
        Work.account(ctx, 6)
        NotifyLog.add(ctx, "notif", "theirs"); Prefs(ctx).lastSeen = 2000; Todo.add(ctx, "their item")
        // what a kill can leave: the new account's data written, its id not yet on disk
        savedId(5)
        Work.account(ctx, 6)
        shows("theirs", 2000, "their item")
        Work.account(ctx, 5)
        shows("mine", 1000, "my item")
    }

    /** What an earlier version left: everything under the plain names. */
    private fun earlierVersion(userid: Long) {
        savedId(userid)
        File(ctx.filesDir, "console.json").writeText("""[{"ts":1,"at":900,"kind":"notif","title":"old news","body":""}]""")
        health().edit().putLong("lastSeen", 500).commit()
        ctx.getSharedPreferences("todo", Context.MODE_PRIVATE).edit()
            .putString("list", """[{"id":1,"text":"old item","added":"2026-03-02"}]""").commit()
    }

    private fun plainNamesAreGone() {
        assertFalse(File(ctx.filesDir, "console.json").exists())
        assertFalse(health().contains("lastSeen"))
        assertFalse(ctx.getSharedPreferences("todo", Context.MODE_PRIVATE).contains("list"))
    }

    @Test fun whatWasThereBeforeTheUpdateStaysWithTheSignedInAccount() {
        earlierVersion(userid = 5)
        shows("old news", 500, "old item")
        plainNamesAreGone()
        Work.account(ctx, 6)
        showsNothing()
        Work.account(ctx, 5)
        shows("old news", 500, "old item")
    }

    @Test fun anotherLoginStraightAfterTheUpdateDoesNotGetIt() {
        earlierVersion(userid = 5)
        Work.account(ctx, 6)   // before any screen or check has read anything
        showsNothing()
        Work.account(ctx, 5)
        shows("old news", 500, "old item")
    }

    @Test fun theFirstIdLearnedTakesWhatWasThere() {
        earlierVersion(userid = 0)
        shows("old news", 500, "old item")
        Work.account(ctx, 5)
        shows("old news", 500, "old item")
        plainNamesAreGone()
        Work.account(ctx, 6)
        showsNothing()
    }

    @Test fun theExportHoldsOnlyTheSignedInAccountsList() {
        Work.account(ctx, 5); Todo.add(ctx, "my item"); Prefs(ctx).lastSeen = 1000
        Work.account(ctx, 6); Todo.add(ctx, "their item"); Prefs(ctx).lastSeen = 2000
        val file = SettingsBackup.export(ctx)
        assertTrue(file, "their item" in file)
        assertFalse(file, "my item" in file || "list:" in file || "lastSeen" in file)
        Work.account(ctx, 5)
        SettingsBackup.apply(ctx, SettingsBackup.read(file))
        assertEquals(listOf("my item", "their item"), todos())
    }

    @Test fun aCheckStartedBeforeLogOutIsStale() {
        val before = Work.session()
        Work.forget(ctx)
        assertEquals(before, Work.account(ctx, 9, before))
        assertFalse(before == Work.session())
    }

    // ------------------------------------------------------------ against a stand-in Spectrum

    private val server = TinyHttp()
    private val calls = java.util.Collections.synchronizedList(ArrayList<String>())
    private var events = emptyList<JSONObject>()
    /** wsfunction to its reply; an assignment's status is keyed "status:<assignid>". */
    private val replies = HashMap<String, String>()

    @Before fun standIn() {
        server.route("/webservice/rest/server.php") { raw, _ ->
            val q = raw.toString(Charsets.UTF_8).split('&').associate { it.substringBefore('=') to java.net.URLDecoder.decode(it.substringAfter('='), "UTF-8") }
            val fn = q.getValue("wsfunction")
            val key = if (fn == Work.STATUS) "status:" + q["assignid"]
                else if (fn == grades) "grades:" + q["courseid"] else fn
            calls += key
            val out = if (fn == "core_calendar_get_action_events_by_timesort") {
                val from = q.getValue("timesortfrom").toLong()
                // as Spectrum does: soonest first, at most 50
                JSONObject().put("events", JSONArray(events.filter { it.optLong("timesort") >= from }.sortedBy { it.optLong("timesort") }.take(50))).toString()
            } else replies[key] ?: """{"exception":"x","errorcode":"nope","message":"no"}"""
            if (out == "drop") throw java.io.IOException("lost on purpose")
            out.toByteArray()
        }
        server.start()
        val names = listOf(Work.STATUS, "mod_assign_get_assignments", attempts, grades).map { JSONObject().put("name", it) }
        Work.saveFunctions(ctx, JSONObject().put("functions", JSONArray(names)))
    }

    @After fun closeStandIn() {
        server.stop()
        Work.clock = realClock
    }

    private val realClock = Work.clock

    /** 03:00, when no class is near; tasks are due a day later. */
    private val night get() = at(3, 0).toEpochSecond()

    private fun task(id: Long, mod: String = "assign", ts: Long = night + 86400) = deadline(id, "Task $id", "A COURSE", ts)
        .put("modulename", mod).put("instance", id * 10).put("url", "https://moodle.example.edu/mod/$mod/view.php?id=${id * 100}")
        .put("course", JSONObject().put("id", 152).put("shortname", "WIA2001").put("fullname", "A COURSE"))

    private fun handedIn(id: Long, status: String = "submitted") {
        replies["status:${id * 10}"] = """{"lastattempt":{"submission":{"status":"$status","timemodified":555}}}"""
    }

    /** One check, as [Checker.run] does it: the list it returns is what the next one compares with. */
    private fun check(now: Long = night, st: State = State(ctx), calendarRead: Boolean = true): List<String> {
        calls.clear()
        Work.clock = { now }
        val p = Prefs(ctx)
        val upcoming = Checker.checkDeadlines(ctx, Moodle("http://127.0.0.1:${server.port}", "T"), p, st, now, calendarRead = calendarRead)
        st.j.put("deadlines", JSONArray(upcoming))
        st.save()
        return calls.filter { it != "core_calendar_get_action_events_by_timesort" }
    }

    @Test fun aVanishedAssignmentIsAskedOnceAndRecordedOnlyIfSubmitted() {
        events = listOf(task(1), task(2), task(3))
        check()
        events = emptyList()
        handedIn(1); handedIn(2, "new")   // 3 has no reply: the call fails
        assertEquals(2, check().size)
        assertEquals(1, check().size)
        assertEquals(0, check().size)
        assertEquals("submitted", Work.record(ctx, 1)!!.getString("state"))
        assertEquals(555L, Work.record(ctx, 1)!!.getLong("handedIn"))
        assertEquals(null, Work.record(ctx, 2))
        assertEquals(null, Work.record(ctx, 3))
        // reopened: back on the list, so no longer handed in
        events = listOf(task(1))
        check()
        assertEquals(null, Work.record(ctx, 1))
    }

    @Test fun nearClassTheQuestionWaits() {
        session("WIA2001", 10 * 60, 60)
        events = listOf(task(1))
        check()
        events = emptyList()
        handedIn(1)
        assertEquals(emptyList<String>(), check(at(10, 30).toEpochSecond()))
        assertEquals(1, check(at(14, 0).toEpochSecond()).size)
        assertEquals("submitted", Work.record(ctx, 1)!!.getString("state"))
    }

    private val attempts = "mod_quiz_get_user_quiz_attempts"

    @Test fun aVanishedQuizCountsOnlyWithAFinishedAttempt() {
        events = listOf(task(1, "quiz"))
        check()
        events = emptyList()   // its date moved far ahead, or it was taken
        replies[attempts] = """{"attempts":[]}"""
        assertEquals(listOf(attempts), check())
        assertEquals(null, Work.record(ctx, 1))
        events = listOf(task(2, "quiz"))
        check()
        events = emptyList()
        replies[attempts] = """{"attempts":[{"state":"finished","timefinish":777}]}"""
        check()
        assertEquals("attempted", Work.record(ctx, 2)!!.getString("state"))
        assertEquals(777L, Work.record(ctx, 2)!!.getLong("handedIn"))
    }

    @Test fun nothingIsAskedWithoutThisChecksCalendar() {
        events = listOf(task(1))
        check()
        events = emptyList()
        handedIn(1)
        assertEquals(emptyList<String>(), check(calendarRead = false))
        // a class this check's calendar brought, not yet saved
        val st = State(ctx)
        st.j.put("cal", JSONArray().put(JSONObject().put("name", "Attendance").put("modulename", "attendance")
            .put("timestart", night - 600).put("timeduration", 3600)))
        assertEquals(emptyList<String>(), check(st = st))
        st.j.put("cal", JSONArray())
        assertEquals(1, check(st = st).size)
    }

    @Test fun aLostConnectionIsAskedAgainARefusalIsNot() {
        events = listOf(task(1), task(2))
        check()
        events = emptyList()
        replies["status:10"] = "drop"   // no reply at all
        check()                         // 2 has no reply set: Spectrum refuses
        handedIn(1)
        handedIn(2)
        assertEquals(listOf("status:10"), check())
        assertEquals("submitted", Work.record(ctx, 1)!!.getString("state"))
        assertEquals(null, Work.record(ctx, 2))
    }

    @Test fun withoutTheFunctionNothingIsAsked() {
        Work.saveFunctions(ctx, JSONObject().put("functions", JSONArray()))
        events = listOf(task(1))
        check()
        events = emptyList()
        assertEquals(emptyList<String>(), check())
    }

    @Test fun theGuardReadsTheClockNotTheTimeTheCheckBegan() {
        Prefs(ctx).deadlineHours = "24"
        session("WIA2001", 10 * 60, 60)
        events = listOf(task(1), task(2, ts = night + 2 * 86400))
        check()
        events = listOf(task(2, ts = night + 86400 - 60))   // task 1 gone, and a reminder due for task 2
        handedIn(1)
        calls.clear()
        Work.clock = { at(10, 30).toEpochSecond() }   // the check began at night and reached these calls in class
        Checker.checkDeadlines(ctx, Moodle("http://127.0.0.1:${server.port}", "T"), Prefs(ctx), State(ctx), night)
        assertEquals(listOf("core_calendar_get_action_events_by_timesort"), calls.toList())
    }

    @Test fun atMostTwoDraftQuestionsACheck() {
        Prefs(ctx).deadlineHours = "24"
        events = (1L..4L).map { task(it, ts = night + 3600 + it) }
        (1L..4L).forEach { handedIn(it, "draft") }
        assertEquals(listOf("status:10", "status:20"), check())
        assertEquals(listOf(true, true, false, false), drafts())
    }

    @Test fun anErrorInTheGuardLeavesTheReminder() {
        Prefs(ctx).deadlineHours = "24"
        events = listOf(task(1, ts = night + 3600))
        handedIn(1, "draft")
        Work.clock = { error("broken") }
        Checker.checkDeadlines(ctx, Moodle("http://127.0.0.1:${server.port}", "T"), Prefs(ctx), State(ctx), night)
        assertEquals(listOf(false), drafts())
    }

    @Test fun aSentReminderIsRememberedEvenWhenALaterOneFails() {
        Prefs(ctx).deadlineHours = "24"
        events = listOf(task(1, ts = night + 3600), task(2, ts = night + 3601))
        // a value of the wrong kind: reading the second task's tick throws
        health().edit().putString("dueDone:2:${night + 3601}", "x").commit()
        val st = State(ctx)
        val error = runCatching {
            Checker.checkDeadlines(ctx, Moodle("http://127.0.0.1:${server.port}", "T"), Prefs(ctx), st, night)
        }.exceptionOrNull()
        assertTrue(error is ClassCastException)
        assertEquals(setOf("dl:1:${night + 3600}:24"), st.strings("deadlines_sent"))
    }

    private fun overdue() = State(ctx).j.getJSONArray("overdue").objs().map { it.getLong("id") }
    private fun reminders() = NotifyLog.entries(ctx).filter { it.kind == "notif" }.map { it.title }

    private fun closes(vararg cutoffs: Pair<Long, Long>) {
        val list = JSONArray(cutoffs.map { JSONObject().put("id", it.first * 10).put("cutoffdate", it.second) })
        replies["mod_assign_get_assignments"] = JSONObject().put("courses", JSONArray().put(JSONObject().put("assignments", list))).toString()
    }

    @Test fun lateWorkIsKeptApartAndRemindersStayAsTheyWere() {
        Prefs(ctx).deadlineHours = "24"
        events = listOf(task(1, ts = night - 3600), task(2, "quiz", ts = night - 3600), task(3))
        replies["status:10"] = """{"lastattempt":{"canedit":true,"extensionduedate":${night + 7200}}}"""
        closes(1L to 0L)
        check()
        assertEquals(listOf("Due in ~24h: Task 3"), reminders())
        assertEquals(listOf(3L), State(ctx).j.getJSONArray("deadlines").objs().map { it.getLong("id") })
        assertEquals(listOf(1L), overdue())
        assertEquals("Extended to " + fmtTime(night + 7200), Work.lateNote(Work.record(ctx, 1), night))
        assertEquals("Late, no closing date given", Work.lateNote(Work.record(ctx, 1), night + 9000))
        assertEquals("asked once", emptyList<String>(), check())
        assertEquals(1, reminders().size)
        // handed in late: it leaves Spectrum's list
        events = listOf(task(3))
        handedIn(1)
        assertEquals(listOf("status:10"), check())
        assertEquals("submitted", Work.record(ctx, 1)!!.getString("state"))
        assertEquals(emptyList<Long>(), overdue())
    }

    @Test fun closedOrAlreadyHandedInIsNotLate() {
        events = listOf(task(1, ts = night - 3600), task(2, ts = night - 3600))
        replies["status:10"] = """{"lastattempt":{"canedit":false}}"""
        handedIn(2)
        check()
        assertEquals(emptyList<Long>(), overdue())
        assertEquals(emptyList<String>(), check())
        assertEquals("submitted", Work.record(ctx, 2)!!.getString("state"))
    }

    @Test fun aHiddenTaskStaysHiddenOnceLate() {
        ctx.getSharedPreferences("health", Context.MODE_PRIVATE).edit().putStringSet("hiddenEvents", setOf("dl:1")).commit()
        events = listOf(task(1))
        check()
        check(night + 2 * 86400)
        assertEquals(emptyList<String>(), check(night + 3 * 86400))
        assertEquals(emptyList<Long>(), overdue())
    }

    @Test fun aFullReplyIsFollowedByWhatIsStillToCome() {
        events = (1L..55L).map { task(it, "quiz", ts = night - 3600 - it) } + task(99)
        check()
        assertEquals(2, calls.count { it == "core_calendar_get_action_events_by_timesort" })
        assertEquals(listOf(99L), State(ctx).j.getJSONArray("deadlines").objs().map { it.getLong("id") })
    }

    private fun drafts() = NotifyLog.entries(ctx).filter { it.kind == "notif" }.map { it.body.startsWith("Still a draft: not handed in yet\n") }

    @Test fun aReminderSaysWhenTheWorkIsStillADraft() {
        Prefs(ctx).deadlineHours = "24"
        events = listOf(task(1, ts = night + 3600), task(2, "quiz", ts = night + 3600))
        handedIn(1, "draft")
        assertEquals(listOf("status:10"), check())
        assertEquals(listOf("Due in ~1h: Task 1", "Due in ~1h: Task 2"), reminders())
        assertEquals(listOf(true, false), drafts())
        assertEquals("no second alert", emptyList<String>(), check())
        assertEquals(2, reminders().size)
    }

    @Test fun whenTheStatusCannotBeAskedTheNormalReminderGoes() {
        Prefs(ctx).deadlineHours = "24"
        session("WIA2001", 10 * 60, 60)
        events = listOf(task(1))   // no status reply set: refused
        handedIn(2, "draft")
        check()
        events = listOf(task(2))
        assertEquals(emptyList<String>(), check(at(10, 30).toEpochSecond()))
        assertEquals(listOf(false, false), drafts())
    }

    private val grades = "gradereport_user_get_grade_items"

    private fun report(course: Long, mark: String?, feedback: String = "", hidden: Boolean = false) {
        val item = JSONObject().put("id", course * 10).put("itemname", "Test 1").put("graderaw", if (mark == null) JSONObject.NULL else 1)
            .put("gradeformatted", mark ?: "-").put("feedback", feedback).put("gradeishidden", hidden)
        replies["grades:$course"] = JSONObject().put("usergrades", JSONArray().put(JSONObject().put("gradeitems", JSONArray().put(item)))).toString()
    }

    private fun marks(now: Long, calendarRead: Boolean = true, session: Int = Work.session()): List<String> {
        calls.clear()
        Work.clock = { now }
        val st = State(ctx)
        st.j.put("courses", JSONArray(listOf(1L, 2L).map { JSONObject().put("id", it) }))
        st.save()
        Marks.check(ctx, Moodle("http://127.0.0.1:${server.port}", "T"), session, st, 7, now, calendarRead)
        return calls.toList()
    }

    private fun item(course: Long) = Marks.course(ctx, course)!!.getJSONArray("items").getJSONObject(0)

    @Test fun marksAreReadOneCourseAtATimeAndAtMostTwiceADay() {
        report(1, "87.65"); report(2, null)
        assertEquals(listOf("grades:1"), marks(night))
        assertEquals(listOf("grades:2"), marks(night))
        assertEquals(emptyList<String>(), marks(night))
        assertEquals("87.65", item(1).getString("mark"))
        assertFalse("the first read is already seen", item(1).getBoolean("new"))
        assertEquals("", item(2).getString("mark"))
        report(2, "43.21")
        marks(night + 86400); marks(night + 86400)
        assertFalse(item(1).getBoolean("new"))
        assertTrue(item(2).getBoolean("new"))
    }

    @Test fun hiddenMarksAndAClosedGradebookAreNotAvailable() {
        report(1, "87.65", "well done", hidden = true)
        marks(night)
        assertEquals("", item(1).getString("mark"))
        assertEquals("", item(1).getString("feedback"))
        marks(night)   // course 2 has no reply set: Spectrum refuses
        assertFalse(Marks.course(ctx, 2)!!.getBoolean("open"))
    }

    @Test fun noMarkIsReadNearAClassOrSavedAfterLogOut() {
        report(1, "87.65")
        assertEquals(emptyList<String>(), marks(night, calendarRead = false))
        assertEquals(emptyList<String>(), marks(at(10, 30).toEpochSecond()))   // no classes known: daytime
        val before = Work.session()
        Work.forget(ctx)
        Work.saveFunctions(ctx, JSONObject().put("functions", JSONArray().put(JSONObject().put("name", grades))))
        assertEquals(listOf("grades:1"), marks(night, session = before))
        assertEquals(null, Marks.course(ctx, 1))
    }

    @Test fun noMarkReachesTheLogStateOrBackup() {
        report(1, "87.65", "SECRETWORDS")
        marks(night)
        assertEquals("87.65", item(1).getString("mark"))
        val elsewhere = File(ctx.filesDir, "state.json").readText() + SettingsBackup.export(ctx) +
            NotifyLog.entries(ctx).joinToString { it.title + it.body }
        assertFalse("87.65" in elsewhere)
        assertFalse("SECRETWORDS" in elsewhere)
    }

    @Test fun aRowsNoteSaysDraftLateOrHandedIn() {
        Prefs(ctx).deadlineHours = "24"
        events = listOf(task(1, ts = night + 3600), task(2, ts = night - 3600))
        handedIn(1, "draft")
        replies["status:20"] = """{"lastattempt":{"canedit":true,"submission":{"status":"draft"}}}"""
        closes(2L to 0L)
        check()
        assertEquals("Draft at " + hhmm(night), Work.note(ctx, 1, 10, false, night))
        assertEquals("another day", "Draft at " + Work.stamp(night), Work.note(ctx, 1, 10, false, night + 86400))
        assertEquals("Late, no closing date given · Draft at " + hhmm(night), Work.note(ctx, 2, 20, true, night))
        assertEquals("nothing known, nothing said", "", Work.note(ctx, 3, 30, false, night))
        // handed in: gone from the list, so it is recorded
        events = listOf(task(2, ts = night - 3600))
        handedIn(1)
        check()
        assertEquals("Submitted " + Work.stamp(555), Work.note(ctx, 1, 10, false, night))
    }

    @Test fun marksSayWhenSpectrumLastAnswered() {
        report(1, "87.65")
        marks(night)
        assertEquals(night, Marks.shown(ctx, 1)!!.getLong("asOf"))
        marks(night)   // course 2 is refused, which is an answer too
        assertEquals(night, Marks.shown(ctx, 2)!!.getLong("asOf"))
        replies["grades:1"] = "drop"
        marks(night + 86400)
        assertEquals("a lost call keeps the old time", night, Marks.shown(ctx, 1)!!.getLong("asOf"))
    }

    @Test fun onlyAttendanceItemsWithAMarkGiveAFigure() {
        val course = JSONObject("""{"open":true,"items":[{"module":"attendance","name":"Lecture","percent":"92.00 %"},
            {"module":"attendance","name":"Lab","percent":""},{"module":"assign","name":"A1","percent":"50.00 %"}]}""")
        assertEquals(listOf("Lecture" to "92"), Marks.attendance(course))
        assertEquals(emptyList<Pair<String, String>>(), Marks.attendance(course.put("open", false)))
    }

    @Test fun groupWorkShowsTheGroupsRecord() {
        val s = Assignments.parseStatus(JSONObject("""{"lastattempt":{"submission":{"status":"new"},
            "teamsubmission":{"status":"submitted"},"submissiongroupmemberswhoneedtosubmit":[7,8]}}"""))
        assertEquals("submitted", s.state)
        assertEquals(2, s.waiting)
    }
}
