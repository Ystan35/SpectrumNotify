package my.spectrum.notify

import android.app.Activity
import android.os.Looper
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.robolectric.Robolectric
import org.robolectric.Shadows.shadowOf
import java.io.IOException

/** The buttons under Oli's answers, and how the chat goes on after an AI answer. No network: the provider is a fake. */
class OliButtonsTest : AppFixture() {
    private val screen by lazy { Robolectric.buildActivity(Activity::class.java).setup().get() }
    /** What the fake provider was sent, one list of (role, content) per request. */
    private val sent = ArrayList<List<Pair<String, String>>>()
    private var reply: () -> JSONObject = { said("Take the MRT.") }

    private fun said(text: String) = JSONObject().put("role", "assistant").put("content", text)
    private fun call(name: String, args: String) = JSONObject().put("role", "assistant").put("tool_calls", JSONArray().put(
        JSONObject().put("id", "c1").put("function", JSONObject().put("name", name).put("arguments", args))))

    @Before fun setUp() {
        // Robolectric has no Android Keystore: a plain store where Prefs keeps the encrypted one
        val store = Class.forName("my.spectrum.notify.Prefs\$SecureStore")
        fun set(field: String, v: Any) = store.getDeclaredField(field).apply { isAccessible = true }.set(null, v)
        set("owner", ctx.applicationContext)
        set("store", ctx.getSharedPreferences("fake_secure", 0))
        Shuttle.setEnabled(ctx, true)
        session("WIX1002", 14 * 60, 60)
        model("other", 0f)
        Assistant.nowForTest = day.atTime(10, 0).atZone(zone())
        forget()
        Ai.postForTest = { body ->
            val m = body.getJSONArray("messages")
            sent.add((0 until m.length()).map { m.getJSONObject(it).optString("role") to m.getJSONObject(it).optString("content") })
            reply()
        }
    }

    @After fun tearDown() { Ai.postForTest = null; Assistant.classifyForTest = null; Assistant.nowForTest = null; forget() }

    private fun forget() { OliChat.history.clear(); OliChat.lastQ = null; OliChat.askFromTo = null; OliChat.eventDraft = null }
    private fun model(intent: String, sure: Float, vararg slots: Pair<String, String>) {
        Assistant.classifyForTest = { Assistant.Parsed(intent, sure, slots.toMap()) }
    }
    private fun key() { Prefs(ctx).aiKey = "sk-test-secret" }

    @Test fun wordsOfDespairShowTheNumbersWithoutTheModel() {
        for (q in listOf("i want to die", "I wanna die", "i keep thinking about ending it all")) {
            assertTrue(q, Assistant.answer(ctx, q).numbers.any { it.second == "999" })
        }
    }

    /** As the chat screens ask. */
    private fun ask(q: String): Assistant.Reply {
        val asked = OliChat.withContext(q)
        return Assistant.answer(ctx, asked, OliChat.lastQ).also { OliChat.answered(asked, it) }
    }

    private fun askAiAgain(q: String) = Assistant.askAiAgain(ctx, q)!!.also { OliChat.aiAnswered(q, it) }

    private fun labels(r: Assistant.Reply) = r.actions.map { it.label }

    private fun opened(a: Assistant.Action): android.content.Intent {
        a.run(screen)
        shadowOf(Looper.getMainLooper()).idle()
        return shadowOf(screen).nextStartedActivity
    }

    // ---------------------------------------------------------------- A

    @Test fun anAiAnswerHasNoGeneralQuestions() {
        key()
        val r = ask("yes 1utama")
        assertTrue(Assistant.fromAi(r))
        assertEquals(emptyList<String>(), r.suggestions)
        assertEquals(emptyList<String>(), labels(r))
        assertNull(r.feedback)
    }

    @Test fun theButtonsOfWhatTheAiLookedUpComeAlong() {
        key()
        val steps = ArrayDeque(listOf(call("plan_trip", """{"to":"1 Utama"}"""), call("plan_trip", """{"to":"MRT Bandar Utama","from":"FSKTM"}"""),
            call("next_class", "{}"), call("next_class", "{}"), said("Take the MRT.")))
        reply = { steps.removeFirst() }
        // four rounds at most: the fifth is never asked
        val r = ask("how to go 1utama")
        assertEquals(4, sent.size)
        assertEquals(listOf<String>(), labels(r).filter { it == "Attendance" || it == "Join class" })
        steps.clear()
        steps.addAll(listOf(call("plan_trip", """{"to":"1 Utama"}"""), call("next_class", "{}"), call("next_class", "{}"), said("Take the MRT.")))
        forget()
        assertEquals(listOf("Search the map for 1 Utama", "Course page", "Open Timetable"), labels(ask("how to go 1utama")))
    }

    @Test fun theModelGetsTheSameTextAsBefore() {
        val r = AiTools.call(ctx, "next_class", "{}")
        assertEquals(Assistant.nextClass(ctx, Assistant.Parsed("next_class", 1f, emptyMap())).text, r.text)
        assertTrue("Course page" in r.looked.map { it.label })
    }

    @Test fun planTripKnowsTheStationsAndOpensThePlanner() {
        val r = AiTools.call(ctx, "plan_trip", """{"to":"LRT Universiti","from":"KL Sentral"}""")
        assertTrue(r.text, "LRT Universiti (KJ19)" in r.text && "Kelana Jaya" in r.text && "next departure" in r.text)
        val button = r.looked.single()
        assertEquals("Plan trip to LRT Universiti", button.label)
        val i = opened(button)
        assertEquals("SKJ19", i.getStringExtra(ShuttleActivity.EXTRA_TO))
        assertNotNull(i.getStringExtra(ShuttleActivity.EXTRA_FROM))
    }

    @Test fun planTripWithoutAStartLeavesItOpen() {
        Shuttle.setHomeId(ctx, "TAZ")
        val r = AiTools.call(ctx, "plan_trip", """{"to":"FSKTM"}""")
        assertFalse(r.text, "Ahmad Zaidi" in r.text)
        assertNull(opened(r.looked.single()).getStringExtra(ShuttleActivity.EXTRA_FROM))
    }

    @Test fun planTripSearchesTheMapForAMall() {
        for (mall in listOf("1u", "1utama", "one utama", "1 Utama")) {
            val r = AiTools.call(ctx, "plan_trip", JSONObject().put("to", mall).toString())
            assertTrue(r.text, "nearest station" in r.text)
            assertEquals("Search the map for $mall", r.looked.single().label)
            assertEquals(mall, opened(r.looked.single()).getStringExtra(WhereToActivity.EXTRA_QUERY))
        }
    }

    @Test fun planTripRespectsTheSwitch() {
        Shuttle.setEnabled(ctx, false)
        val r = AiTools.call(ctx, "plan_trip", """{"to":"FSKTM"}""")
        assertTrue(r.text, "switched off" in r.text)
        assertEquals(0, r.looked.size)
    }

    @Test fun theShuttleSwitchedOffHasAButtonToItsSetting() {
        Shuttle.setEnabled(ctx, false)
        model("route", 1f, "TO" to "fsktm")
        val r = ask("bus to fsktm")
        assertEquals(listOf("Open UM shuttle settings"), labels(r))
        assertEquals("shuttle", opened(r.actions.single()).getStringExtra(SettingsActivity.EXTRA_OPEN))
    }

    /** Four classes, two without a lecturer in the UM list: the buttons are for the courses the answer names. */
    @Test fun theLecturerButtonsAreTheCoursesInTheAnswer() {
        umClass("ZZZ1001", SlotKind.LECTURE, 8 * 60, 9 * 60)
        umClass("ZZZ1002", SlotKind.LECTURE, 9 * 60, 10 * 60)
        umClass("WIX1002", SlotKind.LECTURE, 14 * 60, 15 * 60)
        umClass("WIX1003", SlotKind.TUTORIAL, 16 * 60, 17 * 60)
        val r = ask("who are my lecturers")
        assertEquals(r.text, listOf("Open WIX1002", "Open WIX1003"), labels(r))
        assertTrue(r.text, "WIX1002" in r.text && "WIX1003" in r.text && "ZZZ" !in r.text)
    }

    @Test fun anUnknownPlaceSearchesTheMapForIt() {
        model("route", 1f, "TO" to "narnia")
        val r = ask("bus to narnia")
        assertEquals(listOf("Search the map for narnia"), labels(r))
        assertEquals("narnia", opened(r.actions.single()).getStringExtra(WhereToActivity.EXTRA_QUERY))
        model("route", 1f)
        assertEquals(listOf("Search the map for narnia"), labels(ask("I don't know a place called \"narnia\"")))
        model("route", 1f, "TO" to "the very long name of a place nobody has")
        assertTrue(labels(ask("bus to it")).single().endsWith("…"))
    }

    @Test fun howToGetThereUsesTheClassPlace() {
        umClass("WIX1002", SlotKind.LECTURE, 14 * 60, 15 * 60)
        Timetable.setBusStop(ctx, "WIX1002", "RDNS")
        model("class_where", 1f, "COURSE" to "WIX1002")
        val r = ask("which room is WIX1002")
        assertEquals("RDNS", opened(r.actions.first { it.label == "How to get there" }).getStringExtra(ShuttleActivity.EXTRA_TO))
    }

    @Test fun openProfileOpensThatSection() {
        ctx.getSharedPreferences("fake_secure", 0).edit().putString("token", "t").commit()
        val r = ask("how do I log out")
        val b = r.actions.single()
        assertEquals(if (Prefs(ctx).loggedIn) "Open Profile" else "Log in", b.label)
        if (b.label == "Open Profile") assertEquals("profile", opened(b).getStringExtra(SettingsActivity.EXTRA_OPEN))
    }

    @Test fun everyChipIsUnderstoodWithoutTheModel() {
        Shuttle.setHomeId(ctx, "TAZ")
        val chips = Assistant.EXAMPLES + listOf("What's due today?", "Bus to my next class", "Tell me a joke", "Another joke",
            "Another kind of song", "I need emergency help", "From Tun Ahmad Zaidi RC to FSKTM", "set next week WIX1002 to online")
        for (q in chips) {
            forget()
            val r = Assistant.answer(ctx, q)
            assertFalse("$q: ${r.text}", "I'm not sure what you mean" in r.text)
        }
        assertTrue(Assistant.answer(ctx, "Bus to FSKTM").text.startsWith("Where are you starting from?"))
    }

    // ---------------------------------------------------------------- B

    @Test fun whoGetsTheNextMessage() {
        key()
        OliChat.add(OliChat.Msg(true, "how to go 1utama"))
        val ai = Assistant.askAiAgain(ctx, "how to go 1utama")!!
        OliChat.add(OliChat.Msg(false, ai.text, ai.source, ai))
        val toAi = listOf("sure", "yes 1utama", "5pm tomorrow", "the second one", "by grab instead", "what about tomorrow", "tell me more",
            "how do I get there", "bus to 1 utama", "why")
        val toOli = listOf("when is my next class", "where is my next class?", "What classes do I have tomorrow?", "what's due this week",
            "remind me to call mum at 9pm", "will it rain tomorrow", "bus to FSKTM", "how do I get to KL Sentral", "Bus to my next class",
            "from KK10 to FSKTM", "thanks", "hi", "add milk to my list", "attendance for monday", "when is wix1002", "tell me a joke")
        for (q in toAi) assertTrue(q, Assistant.forAi(ctx, q))
        for (q in toOli) assertFalse(q, Assistant.forAi(ctx, q))
        Prefs(ctx).aiKey = ""
        assertFalse(Assistant.forAi(ctx, "sure"))
    }

    @Test fun anAttendanceLinkNeverGoesToTheAi() {
        key()
        val link = "https://moodle.example.edu/mod/attendance/attendance.php?qrpass=made-up&sessid=1"
        OliChat.add(OliChat.Msg(true, "use this attendance link $link"))
        OliChat.add(OliChat.Msg(true, "slides at https://drive.example.com/file/d/1"))
        askAiAgain("does $link work")
        val said = sent.last().joinToString("\n") { it.second }
        assertTrue(said, "does (attendance link) work" in said && "use this attendance link" in said)
        assertFalse(said, "qrpass" in said || "drive.example.com" in said)
    }

    @Test fun theChainReachesTheAiInOrder() {
        key()
        model("route", 1f, "TO" to "narnia")
        ask("bus to narnia")
        reply = { said("Do you mean the station?") }
        askAiAgain("bus to narnia")
        ask("sure")
        reply = { said("Leave at 4.") }
        ask("5pm tomorrow")
        val chat = sent.last().drop(1)   // the system message first
        assertEquals(listOf("user", "assistant", "assistant", "user", "assistant", "user"), chat.map { it.first })
        assertEquals("bus to narnia", chat[0].second)
        assertTrue(chat[1].second, chat[1].second.startsWith("I don't know a place"))
        assertEquals(listOf("Do you mean the station?", "sure", "Do you mean the station?", "5pm tomorrow"), chat.drop(2).map { it.second })
        assertFalse(sent.toString(), "sk-test-secret" in sent.toString())
    }

    @Test fun theAiAnswerEndsOlisOpenQuestion() {
        key()
        model("route", 1f, "TO" to "FSKTM")
        assertNotNull(ask("bus to FSKTM").askFromTo)
        askAiAgain("bus to FSKTM")
        assertNull(OliChat.askFromTo)
        assertEquals("sure", OliChat.withContext("sure"))
        ask("sure")
        assertEquals("sure", sent.last().last().second)
    }

    @Test fun offlineIsSaidInPlainWords() {
        key()
        ask("yes 1utama")
        reply = { throw IOException("failed to connect to api.example.com with sk-test-secret") }
        val none = ask("sure")
        assertEquals("Your AI didn't answer. Check your connection or Settings, AI assistant.", none.text)
        assertEquals(listOf("Try again"), labels(none))
        // Oli's own answer goes along when there is one
        forget()
        model("other", 0f)
        reply = { said("ok") }
        ask("yes 1utama")
        model("help", 1f)
        reply = { throw IOException("offline") }
        val own = ask("sure")
        assertTrue(own.text, own.text.startsWith("Your AI didn't answer, so this is from me:\nI'm Oli."))
        assertEquals("Try again", labels(own).last())
        // a failed "Ask AI again" leaves Oli's question open
        OliChat.askFromTo = "FSKTM"
        askAiAgain("sure")
        assertEquals("FSKTM", OliChat.askFromTo)
    }
}
