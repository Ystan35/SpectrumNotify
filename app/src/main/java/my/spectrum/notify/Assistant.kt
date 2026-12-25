package my.spectrum.notify

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.util.Log
import org.json.JSONObject
import org.tensorflow.lite.Interpreter
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * The assistant. A small on-device model (assets/assistant.tflite, trained in tools/assistant) only names the kind
 * of question and marks its details; every reply is a fixed sentence filled with the app's own data.
 * The rules it keeps are in tools/assistant/RULES.md (numbers in comments below refer to them).
 */
object Assistant {
    class Action(val label: String, val run: (Activity) -> Unit)

    data class Reply(
        val text: String,
        /** Where the answer came from and how fresh it is (rule 2); "" for none. */
        val source: String = "",
        val actions: List<Action> = emptyList(),
        /** Questions the user can tap to ask instead (rule 6). */
        val suggestions: List<String> = emptyList(),
        /** Offer "Send to the developer" with this question (rule 11). */
        val feedback: String? = null,
        /** A reminder waiting for the user's OK (rule 3: the only thing it changes). */
        val confirm: Events.Event? = null,
        /** Emergency numbers to dial (rule 9). */
        val numbers: List<Pair<String, String>> = emptyList(),
        val moreNumbers: List<Pair<String, String>> = emptyList(),
        /** The user's own message should be shown masked: it looked like a password (rule 4). */
        val maskQuestion: Boolean = false,
        /** Oli asked "Where from?" for a trip to this place; the next message is read as the start. */
        val askFromTo: String? = null,
        /** Oli asked for a missing part of an event ("What time?"); the next message is read together with this sentence. */
        val askEvent: String? = null,
        /** The button that saves [confirm]: "Add reminder", or "Add event" for an event. */
        val confirmLabel: String = "Add reminder",
        /** The AI was asked and gave no answer. */
        val aiFailed: Boolean = false,
    )

    // ---------------------------------------------------------------- model

    private class Model(val interp: Interpreter, val vocab: Map<String, Int>, val intents: List<String>, val tags: List<String>, val maxlen: Int)
    @Volatile private var model: Model? = null
    /** False when the tokeniser gives different ids than Python did for Colab's check sentences. */
    @Volatile var tokenizerOk = true; private set

    private fun model(ctx: Context): Model = model ?: synchronized(this) {
        model ?: run {
            val bytes = ctx.assets.open("assistant.tflite").use { it.readBytes() }
            val buf = ByteBuffer.allocateDirect(bytes.size).order(ByteOrder.nativeOrder()).apply { put(bytes); rewind() }
            val meta = JSONObject(ctx.assets.open("assistant_meta.json").use { it.readBytes().toString(Charsets.UTF_8) })
            val vocabArr = meta.getJSONArray("vocab")
            val vocab = (0 until vocabArr.length()).associate { vocabArr.getString(it) to it }
            fun list(k: String) = meta.getJSONArray(k).let { a -> (0 until a.length()).map { a.getString(it) } }
            val m = Model(Interpreter(buf), vocab, list("intents"), list("tags"), meta.getInt("maxlen"))
            // the app must cut sentences into words exactly as training did (gen_data.py tokens())
            val checks = meta.optJSONArray("checks")
            for (i in 0 until (checks?.length() ?: 0)) {
                val c = checks!!.getJSONObject(i)
                val want = c.getJSONArray("ids").let { a -> (0 until a.length()).map { a.getInt(it) } }
                val got = encode(m, tokens(c.getString("text")).map { it.second })
                if (got != want) { tokenizerOk = false; Log.w("Assistant", "tokeniser differs for \"${c.getString("text")}\": $got vs $want") }
            }
            Log.i("Assistant", "model loaded; tokeniser ${if (tokenizerOk) "matches" else "DIFFERS from"} training")
            model = m
            m
        }
    }

    private val CODE = Regex("^[a-z]{2,4}\\d{4,6}$")
    private val TIME = Regex("^(\\d{1,2}([:.]\\d{2})?(am|pm)|\\d{1,2}[:.]\\d{2})$")
    private val NUM = Regex("^\\d+$")

    /** Words as (as typed, as the model sees them). Mirrors tokens() in tools/assistant/gen_data.py. */
    fun tokens(text: String): List<Pair<String, String>> {
        var t = text.lowercase(Locale.ROOT).replace('’', '\'')
        t = t.replace(Regex("(\\d)\\s+(am|pm)\\b"), "$1$2")
        return t.split(Regex("[^a-z0-9:.']+")).mapNotNull { raw ->
            val w = raw.trim('.', '\'')
            if (w.isEmpty()) null
            else w to when { CODE.matches(w) -> "<code>"; TIME.matches(w) -> "<time>"; NUM.matches(w) -> "<num>"; else -> w }
        }
    }

    private fun encode(m: Model, words: List<String>): List<Int> {
        val ids = words.take(m.maxlen).map { m.vocab[it] ?: 1 }
        return ids + List(m.maxlen - ids.size) { 0 }
    }

    class Parsed(val intent: String, val confidence: Float, val slots: Map<String, String>)

    /** Tests only: what the model would say for a sentence (the TFLite model does not run on the test machine). */
    @androidx.annotation.VisibleForTesting @Volatile internal var classifyForTest: ((String) -> Parsed)? = null
    /** The moment a reminder is asked for: after midnight "tomorrow" is asked back, so tests set the hour. */
    @androidx.annotation.VisibleForTesting @Volatile internal var nowForTest: ZonedDateTime? = null

    fun classify(ctx: Context, text: String): Parsed {
        classifyForTest?.let { return it(text) }
        val m = model(ctx)
        val words = tokens(text)
        val input = arrayOf(encode(m, words.map { it.second }).toIntArray())
        val intentOut = Array(1) { FloatArray(m.intents.size) }
        val slotOut = Array(1) { Array(m.maxlen) { FloatArray(m.tags.size) } }
        // outputs are told apart by shape: [1, intents] and [1, maxlen, tags]
        val outs = HashMap<Int, Any>()
        for (i in 0 until m.interp.outputTensorCount) outs[i] = if (m.interp.getOutputTensor(i).shape().size == 2) intentOut else slotOut
        m.interp.runForMultipleInputsOutputs(arrayOf<Any>(input), outs)
        val probs = intentOut[0]
        val best = probs.indices.maxByOrNull { probs[it] } ?: 0
        // B-/I- tags to spans of the words as typed
        val slots = LinkedHashMap<String, String>()
        var cur = ""
        for ((i, w) in words.take(m.maxlen).withIndex()) {
            val tag = m.tags[slotOut[0][i].indices.maxByOrNull { slotOut[0][i][it] } ?: 0]
            when {
                tag.startsWith("B-") -> { cur = tag.substring(2); slots[cur] = ((slots[cur]?.plus(" ") ?: "") + w.first) }
                tag.startsWith("I-") && tag.substring(2) == cur -> slots[cur] = slots[cur] + " " + w.first
                else -> cur = ""
            }
        }
        return Parsed(m.intents[best], probs[best], slots)
    }

    // ---------------------------------------------------------------- answering

    private const val SURE = 0.7f
    /** The model alone shows the emergency card only this sure ("i need to be at UM Central by 9am" scored 0.86 once).
     *  Real danger words never wait for it: DANGER is checked first. */
    private const val EMERGENCY_SURE = 0.9f
    private const val ASK_FOR_HELP = "I need emergency help"

    val EXAMPLES = listOf("When is my next class?", "What classes do I have tomorrow?", "Where is my next class?",
        "Bus to FSKTM", "What's due this week?", "Remind me to submit the lab report tomorrow at 9pm")

    // rule 9: strong words are enough on their own, without the model (English and Malay)
    private val DANGER = Regex(
        "\\b(emergency|accident|fire|attack(ed)?|assault(ed)?|injur(ed|y)|bleeding|faint(ed)?|collapsed?|unconscious|" +
            "not breathing|suicid(e|al)|kill myself|end my life|want to die|wanna die|end(ing)? it all|hurt(ing)? myself|self.?harm|don'?t want to live|" +
            "harass(ed|ment)?|following me|unsafe|in danger|kecemasan|kebakaran|kemalangan|cedera|pengsan|bunuh diri|bahaya|" +
            "ular|darah|berdarah|ragut|(di)?rompak|pisau|cemas|lemas|terbakar|pecah masuk|dikejar)\\b",
        RegexOption.IGNORE_CASE)

    // a bare cry for help ("tolong!", "tolong saya") is an emergency; "tolong" inside a request ("tolong ingatkan saya...") is not
    private val CRY_HELP = Regex("^\\W*tolong(lah)?(\\s+(saya|aku|kami|cepat|cepatlah))?\\W*$", RegexOption.IGNORE_CASE)

    /** [previous] = the question before this one in the open chat, for short follow-ups like "from kk10" (ticket SN-4U7JL). */
    fun answer(ctx: Context, question: String, previous: String? = null, useAi: Boolean = true): Reply {
        // "nextweek" / "thisweek" typed as one word
        val q = question.trim().replace(Regex("""\b(next|this)week\b""", RegexOption.IGNORE_CASE), "$1 week")
        Feedback.secretProblem(ctx, q)?.let {
            return Reply("That looks like a password, token or key. I don't need it and haven't kept it. " +
                "Never share it in a chat, not even with this app.", maskQuestion = true)
        }
        if (DANGER.containsMatchIn(q) || CRY_HELP.containsMatchIn(q)) return emergency(ctx)
        // "add buy calculator to my list", "what's left today?", "done with the lab report": no model needed. Asked this
        // early so an item's own words ("buy an umbrella") are not taken for a weather or song question
        todo(ctx, q)?.let { return it }
        if (useAi && forAi(ctx, q)) aiFallback(ctx, q) { answer(ctx, q, previous, useAi = false) }?.let { return it }
        // small talk the model was trained to call "outside my job": recognised by its words instead
        if (CARE.containsMatchIn(q)) return care(ctx)
        if (WEATHER.containsMatchIn(q)) return weather(ctx, q)
        if (JOKE.containsMatchIn(q)) return joke()
        if (SONG.containsMatchIn(q) && !REMIND.containsMatchIn(q)) return song()
        if (isGreeting(q)) return greet(ctx)
        // "dark mode", "switch to light mode", "follow my phone's theme": changes the colour mode, with Undo
        colourModeAsk(q)?.let { return colourMode(ctx, it) }
        if (THANKS.matches(q.trim().trimEnd('!', '.', ' '))) return Reply(listOf("Anytime!", "You're welcome. Good luck today!", "Happy to help.").random())
        // "where is the location of fop classes if conducted as physical classes" (ticket SN-VFE7X): answered from the
        // timetable whatever the model would guess
        if (asksInPersonRoom(q) && !REMIND.containsMatchIn(q)) inPersonRoomAnswer(ctx, q)?.let { return it }
        // "find the lab 5 brief", "slides for week 3 cso", "latest slides for fop": a file from the saved materials (R8)
        if (!REMIND.containsMatchIn(q) && !DUE.containsMatchIn(q) && !HANTAR.containsMatchIn(q) && !SCHOOLWORK.containsMatchIn(q))
            findFilesAsked(ctx, q)?.let { return it }
        val p0 = try { classify(ctx, q) } catch (e: Exception) {
            Log.e("Assistant", "model failed", e)
            return Reply("Sorry, I can't answer questions on this phone right now.", feedback = q)
        }
        // "where is the location held for tutorial CSO": the model tagged "location held for tutorial" as the course;
        // a course named in the question (code, your short name or its initials) wins over the model's guess
        val named = if (p0.intent == "add_reminder") null else Checker.overview(ctx).classes.map { it.code.ifEmpty { it.course } }.distinct()
            .firstOrNull { it.length >= 3 && it != "Class" && (Regex("""\b""" + Regex.escape(it) + """\b""", RegexOption.IGNORE_CASE).containsMatchIn(q) || namesShort(ctx, it, q)) }
        // the model sometimes swaps course and kind ("lecture FOP") or tags a date from a plain word ("physical"): a kind is a kind word, a date a date word
        var sl = p0.slots
        val kindWord = q.lowercase(Locale.ROOT).split(Regex("""[^a-z0-9]+""")).firstNotNullOfOrNull { KIND_WORDS[it] }?.label?.lowercase(Locale.ROOT)
        // the model's KIND stays when it is a kind word; otherwise the question's own kind word (or none)
        if (sl["KIND"]?.let { KIND_WORDS[it.lowercase(Locale.ROOT)] } == null) sl = if (kindWord != null) sl + ("KIND" to kindWord) else sl - "KIND"
        if (sl["COURSE"]?.lowercase(Locale.ROOT) in KIND_WORDS) sl = sl - "COURSE"
        if (sl["DATE"]?.let { DATE_OK.containsMatchIn(it) } == false) sl = sl - "DATE"
        val p = Parsed(p0.intent, p0.confidence, if (named != null) sl + ("COURSE" to named) else sl)
        // asking for a reminder never gets the model's emergency guess ("remind me 2days before" got the danger card);
        // real danger words were already caught by DANGER above
        // "help me to login" got the reminder question: the model was never trained on signing in
        if (LOGIN.containsMatchIn(q)) return login(ctx)
        // "send previous question to developer" got the reminder question: the model never saw feedback requests
        if (TO_DEV.containsMatchIn(q)) return toDeveloper(previous)
        // "where is the setting for dark mode": a button that opens that Settings section
        if (SETTING_Q.containsMatchIn(q) && !REMIND.containsMatchIn(q)) return settingFor(q)
        // "use this teams link for cso" / "set my occ for gig1017 to 2": a Yes first, then Done with an Undo
        if (!REMIND.containsMatchIn(q)) doThing(ctx, q)?.let { return it }
        // "attendance link for monday classes" was refused as coursework
        if (ATTEND.containsMatchIn(q)) return attendance(ctx, p, q)
        // "give me maya link": a button to that link from your UM links list
        if (LINK_WORD.containsMatchIn(q) && !REMIND.containsMatchIn(q) && !COURSE_PAGE.containsMatchIn(q) && !MATERIAL.containsMatchIn(q)) umLink(ctx, q)?.let { return it }
        // "link for cso": the next CSO class with its Join class / Attendance / Course page buttons
        if (named != null && Regex("""\blinks?\b""", RegexOption.IGNORE_CASE).containsMatchIn(q) && !REMIND.containsMatchIn(q) &&
            !MATERIAL.containsMatchIn(q) && !COURSE_PAGE.containsMatchIn(q) && !DUE.containsMatchIn(q) && p.slots["DATE"] == null) return nextClass(ctx, p)
        // "set next week fop to online": needs a Yes before anything changes
        if (SET_MODE.containsMatchIn(q) && !REMIND.containsMatchIn(q)) return setMode(ctx, q)
        // "mark quiz 2 as done" / "hide quiz 2": buttons, so nothing changes until you tap
        if ((TASK_DONE.containsMatchIn(q) || TASK_HIDE.containsMatchIn(q)) && !REMIND.containsMatchIn(q)) return taskChange(ctx, q)
        // "delete call mom", "move call mom to 6pm", "rename gym to swim": your own events, a Yes first, then Undo
        itPlace(ctx, q)?.let { return it }
        eventChange(ctx, q)?.let { return it }
        // "where are fsktm" looked for a class called FSKTM: a place named exactly gets the place
        WHERE_IS.find(q)?.let { m -> exactPlace(ctx, m.groupValues[1])?.let { return placeReply(ctx, it) } }
        // "set an alarm for 7am": opens the phone's clock app with the alarm filled in
        if (ALARM_Q.containsMatchIn(q) && !REMIND.containsMatchIn(q)) return alarm(q)
        if (REMIND.containsMatchIn(q)) {
            // "remind me 2 days before" answers the reminder question just asked
            if (previous != null && ReminderRules.OFFSET.containsMatchIn(q) && absDate(q) == null && REMIND.containsMatchIn(previous)) return answer(ctx, "$previous $q", useAi = useAi)
            if (p.intent != "reminders_list" || ReminderRules.EVENT_ADD.containsMatchIn(q)) return addReminder(ctx, p, q)
        }
        if (COURSE_PAGE.containsMatchIn(q)) return coursePage(ctx, q)
        if (p.intent != "deadlines" && HOLIDAY.containsMatchIn(q)) return holidays(ctx)
        // "i want to see material for cso" got "not sure" (and emergency 0.97 from the Malay-trained model):
        // the model was never trained on course files; real danger words were already caught by DANGER above
        if (MATERIAL.containsMatchIn(q) && p.intent != "schoolwork" && !DUE.containsMatchIn(q) && !HANTAR.containsMatchIn(q) && !SCHOOLWORK.containsMatchIn(q)) return materials(ctx, q)
        if (p.intent == "emergency" && p.confidence >= EMERGENCY_SURE) return emergency(ctx)
        // between SURE and EMERGENCY_SURE: ask, with a one-tap way to the numbers (ASK_FOR_HELP contains "emergency", so DANGER catches it)
        if (p.intent == "emergency" && p.confidence >= SURE) return unsure(q, listOf(ASK_FOR_HELP) + EXAMPLES.take(2))
        if (SCHOOLWORK.containsMatchIn(q)) return schoolwork(ctx, p)
        if (NEAREST.containsMatchIn(q)) return nearestStop(ctx)
        // ticket SN-GDDNL: "what are my next event" was not in the training sentences
        if (NEXT_UP.containsMatchIn(q)) return nextClass(ctx, p)
        // ticket SN-G3MT4: "after the lecture, what is the class" was refused as coursework
        if (AFTER_CLASS.containsMatchIn(q) && !DUE.containsMatchIn(q) && p.intent != "add_reminder") return nextClass(ctx, p, after = true)
        // "my next class for cso" went to the model's "classes on a date" and answered "no class today": the next one, any day
        // ticket SN-XXY6F: "Bus to my next class" (a chip in the Oli card) told the class, not the bus: a trip to it is a trip
        if (NEXT_CLASS.containsMatchIn(q) && TRAVEL.containsMatchIn(q) && p.intent != "add_reminder") return route(ctx, p, q)
        if (NEXT_CLASS.containsMatchIn(q) && !DATE_WORDS.containsMatchIn(q) && p.intent != "add_reminder") return nextClass(ctx, p)
        // "remind me to rest until 5" is a reminder, not a free-time question
        if (REST.containsMatchIn(q) && !q.contains("remind", true)) return restTime(ctx)
        // deadline words always list deadlines ("deadline for nextweek?" got the "ask your lecturer" reply); asking to
        // extend one stays with the model (schoolwork / other)
        if (DUE.containsMatchIn(q) && !q.contains("extend", true) && p.intent != "add_reminder") return deadlines(ctx, p, q)
        // ticket SN-Q7D6X: "who are my professor for cso" had no answer; the UM timetable lists each class's lecturer
        if (LECTURER.containsMatchIn(q)) return lecturers(ctx, q)
        // "class for cso": the model calls a bare course + class "other"; the next class of that course
        if (named != null && p.intent == "other" && CLASS_WORD.containsMatchIn(q) && !DUE.containsMatchIn(q) && p.slots["DATE"] == null && !DATE_WORDS.containsMatchIn(q)) return nextClass(ctx, p)
        // ticket SN-WY76Y: "my friday class?" was too short for the model; a day and the word class lists that day
        if (DATE_WORDS.containsMatchIn(q) && CLASS_WORD.containsMatchIn(q) && !q.contains("where", true)) return classesOn(ctx, p, q)
        if (p.confidence < SURE) {
            // a trip to a place the app knows needs no model
            if (p.intent != "add_reminder" && tripKnown(ctx, q)) {
                val dest = tripDest(q)
                return route(ctx, if (fromTo(q).second == null && dest != null) Parsed("route", 1f, p.slots + ("TO" to dest)) else p, q)
            }
            // a short follow-up makes sense with the question before it: "go to kps" + "from kk10"
            // not after "add to my list: …": joined to it, this message would be added as an item
            if (previous != null && q.split(Regex("\\s+")).size <= 5 && OliActions.todoAdd(previous) == null) return answer(ctx, "$previous $q", useAi = useAi)
            return (if (useAi) aiFallback(ctx, q) else null) ?: unsure(q)
        }
        return when (p.intent) {
            "next_class" -> nextClass(ctx, p)
            "classes_on" -> classesOn(ctx, p, q)
            "class_where" -> classWhere(ctx, p, q)
            "route" -> route(ctx, p, q)
            "deadlines" -> deadlines(ctx, p, q)
            "reminders_list" -> reminders(ctx, p)
            "add_reminder" -> addReminder(ctx, p, q)
            "help" -> Reply("I'm Oli. I can tell you about your classes, deadlines, reminders, semester breaks and the UM shuttle, and set a reminder for you. " +
                "Everything I say comes from what this app has synced from Spectrum. Try one of these:", suggestions = EXAMPLES.take(4))
            "schoolwork" -> schoolwork(ctx, p)
            else -> (if (useAi) aiFallback(ctx, q) { other(q) } else null) ?: other(q)
        }
    }

    private val ALARM_Q = Regex("""\b(set|make|add|create|wake me)\b.{0,20}\balarm\b|\balarm\s+(for|at)\b""", RegexOption.IGNORE_CASE)
    private val ALARM_TIME = Regex("""\b\d{1,2}(?:[:.]\d{2})?\s*(?:am|pm)\b|\b\d{1,2}:\d{2}\b""", RegexOption.IGNORE_CASE)

    internal fun alarmReply(min: Int, label: String): Reply {
        val at = "%02d:%02d".format(min / 60, min % 60)
        return Reply("I can open your clock app with an alarm at $at. You confirm it there.",
            actions = listOf(Action("Set alarm for $at") { ClockAlarm.set(it, min, label) }))
    }

    private fun alarm(q: String): Reply {
        val min = ALARM_TIME.find(q)?.value?.let { minutes(it) }
            ?: return Reply("What time should the alarm be? For example: \"set an alarm for 7am\".")
        return alarmReply(min, "Alarm")
    }

    /**
     * Last resort when no rule or model intent fits: asks the user's own AI provider (Settings -> AI assistant), if a key is set.
     * The AI may call the app's read functions (AiTools) and propose changes; a change only happens after the user taps Yes.
     * null = no key, or the call failed: the caller gives the usual reply.
     */
    /** Oli's "Ask AI again" under a reply: the same question to the user's AI provider (null: no key). */
    fun askAiAgain(ctx: Context, q: String): Reply? = aiFallback(ctx, q, again = true)

    /** Is [r] already the AI's answer? Then "Ask AI again" is not offered under it. */
    fun fromAi(r: Reply) = r.source == AI_SOURCE

    /** "sure", "yes please", "what about tomorrow", "tell me more": a reply to what was just said. */
    private val FOLLOW_UP = Regex("""^\s*(yes|yeah|yep|ya|sure|ok(ay)?|please|pls|go ahead|do it|no|nope|nah|not now|why|how|more|tell me more|and\b.*|what about\b.*|how about\b.*|that one|the (first|second|third|last) one|boleh|ya|tak|tidak)\b[\s\S]{0,40}$""", RegexOption.IGNORE_CASE)

    /**
     * After an AI answer the next message goes back to the AI with the chat (ticket SN-XKP4M: "sure" went to plain Oli),
     * unless it is clearly one Oli answers itself. Passwords, danger words and to-do commands are dealt with before this.
     */
    internal fun forAi(ctx: Context, q: String): Boolean {
        val last = OliChat.history.lastOrNull { !it.mine }?.reply ?: return false
        return fromAi(last) && Prefs(ctx).aiKey.isNotEmpty() && !oliOwn(ctx, q)
    }

    private val ASKS = Regex("""\b(when|where|what|which|who|next|today|tomorrow|week|(mon|tues|wednes|thurs|fri|satur|sun)day|bila|mana|esok)\b""", RegexOption.IGNORE_CASE)
    private val OWN_EVENTS = Regex("""\b(my|any)\s+(reminders?|events?)\b""", RegexOption.IGNORE_CASE)

    private fun oliOwn(ctx: Context, q: String): Boolean {
        // what the on-device model takes for an emergency keeps Oli's card, or the question whether it is one
        if (try { classify(ctx, q).let { it.intent == "emergency" && it.confidence >= SURE } } catch (_: Exception) { false }) return true
        // a question to tap that Oli offered
        if (OliChat.history.any { m -> m.reply?.suggestions?.contains(q) == true }) return true
        if (isGreeting(q) || THANKS.matches(q.trim().trimEnd('!', '.', ' '))) return true
        // things to do, and what only the app may know (the AI gets no attendance and no login)
        if (listOf(REMIND, OWN_EVENTS, WEATHER, DUE, HANTAR, NEXT_UP, NEXT_CLASS, AFTER_CLASS, REST, NEAREST, ATTEND, LOGIN, HOLIDAY, SETTING_Q,
                JOKE, SONG, CARE, MATERIAL, COURSE_PAGE, LECTURER, ALARM_Q, SET_MODE, SCHOOLWORK, TASK_DONE, TASK_HIDE, TO_DEV).any { it.containsMatchIn(q) }) return true
        if (OliActions.todoAdd(q) != null || OliActions.todoList(q) || OliActions.todoDone(q) != null || OliActions.linkAsk(q) != null ||
            OliActions.occAsk(q) != null || colourModeAsk(q) != null) return true
        if (tripKnown(ctx, q) || WHERE_IS.find(q)?.let { exactPlace(ctx, it.groupValues[1]) } != null) return true
        if (EVENT_VERB.containsMatchIn(q) && eventChange(ctx, q) != null) return true
        if (LINK_WORD.containsMatchIn(q) && umLink(ctx, q) != null) return true
        if (FOLLOW_UP.containsMatchIn(q) || !ASKS.containsMatchIn(q)) return false
        // a question about a class: the word, or one of your courses
        return CLASS_WORD.containsMatchIn(q) || Regex("""\b(kelas|kuliah)\b""", RegexOption.IGNORE_CASE).containsMatchIn(q) ||
            Checker.overview(ctx).classes.map { it.code.ifEmpty { it.course } }.distinct()
                .any { it.length >= 3 && (q.contains(it, true) || namesShort(ctx, it, q)) }
    }

    private val TRIP_TO = Regex("""\b(?:bus|shuttle|bas|directions?|route|way|get|go|walk|going)\s+to\s+(.+?)\s*[?.!]*$""", RegexOption.IGNORE_CASE)

    private fun tripDest(q: String): String? = fromTo(q).second ?: TRIP_TO.find(q)?.groupValues?.get(1)

    /** A trip to a place the app knows, or to a class. */
    private fun tripKnown(ctx: Context, q: String): Boolean {
        val dest = tripDest(q) ?: return false
        return CLASS_WORD.containsMatchIn(dest) || knownPlace(ctx, dest) != null
    }

    /**
     * Last resort when no rule or model intent fits, and the follow-ups of an AI answer: asks the user's own AI provider
     * (Settings -> AI assistant). The AI may call the app's read functions (AiTools) and propose changes; a change only
     * happens after the user taps Yes. null = no key. No answer: says so, with [own] answer (Oli's, without the AI).
     */
    private fun aiFallback(ctx: Context, q: String, again: Boolean = false, own: () -> Reply? = { null }): Reply? {
        if (Prefs(ctx).aiKey.isEmpty()) return null
        // the chat so far goes along, so "sure" or "what about tomorrow" means something (ticket SN-XKP4M)
        val past = OliChat.history.toMutableList()
        // asked again: the question is in the chat already, and goes last
        if (again) past.indexOfLast { it.mine && it.text.equals(q, true) }.let { if (it >= 0) past.removeAt(it) }
        val history = past.takeLast(6).filter { it.text.isNotBlank() && it.text != "••••••" && it.reply?.aiFailed != true }
            // links stay on the phone: a saved meeting, or an attendance link pasted earlier
            .map { (if (it.mine) "user" else "assistant") to NotifyLog.shown(it.text).text }
        val out = Ai.ask(ctx, q, history)
        val text = out?.let { o -> (o.proposals.map { it.text } + o.text).filter { it.isNotBlank() }.joinToString("\n\n").take(1500) }.orEmpty()
        if (out == null || text.isEmpty()) return noAnswer(q, own())
        // the buttons of what the AI looked up; signing attendance and joining stay on Oli's own answers
        val looked = out.looked.filter { !it.label.startsWith("Attendance") && it.label != "Join class" }.distinctBy { it.label }.take(3)
        return Reply(text, source = AI_SOURCE, actions = (out.proposals.flatMap { it.actions } + looked).distinctBy { it.label },
            confirm = out.proposals.firstNotNullOfOrNull { it.confirm })
    }

    private fun noAnswer(q: String, own: Reply?): Reply {
        val retry = Action("Try again") { a -> if (a is AssistantActivity) a.askAiAgain(q) else FloatingOli.askAiAgain(a, q) }
        val mine = own?.takeUnless { it.text.startsWith(UNSURE) }
            ?: return Reply("Your AI didn't answer. Check your connection or Settings, AI assistant.", actions = listOf(retry), aiFailed = true)
        return mine.copy(text = "Your AI didn't answer, so this is from me:\n" + mine.text, actions = mine.actions + retry, aiFailed = true)
    }

    private const val AI_SOURCE = "AI answer, not from your app data. Check anything important."

    // rule 10 by its words too: the model is unsure on short requests like "do my essay"
    private val SCHOOLWORK = Regex("""\b(do|write|finish|solve|answer|complete)\s+(my|the|this|these|our)\s+""" +
        """(\w+\s+)?(essay|assignment|homework|report|quiz|tutorial|question|questions|exam|project|lab)""", RegexOption.IGNORE_CASE)

    private fun schoolwork(ctx: Context, p: Parsed) = Reply("I can't do coursework for you. Your lecturer and the course page " +
        "on Spectrum are the right place for help with the material.", actions = coursePageAction(ctx, p))

    /** "from X to Y" / "to Y from X" read straight from the text: exact where the model mixes the two up. */
    fun fromTo(q: String): Pair<String?, String?> {
        val stop = """(?=\s+(?:by|at|before|after|on|today|tomorrow|tonight|now|please|pls)\b|[?.!,]|${'$'})"""
        Regex("""\bfrom\s+(.+?)\s+to\s+(.+?)$stop""", RegexOption.IGNORE_CASE).find(q)?.let { return it.groupValues[1] to it.groupValues[2] }
        Regex("""\bto\s+(.+?)\s+from\s+(.+?)$stop""", RegexOption.IGNORE_CASE).find(q)?.let { return it.groupValues[2] to it.groupValues[1] }
        return null to null
    }

    // ---------------------------------------------------------------- weather, jokes, a kind word

    // "umbr…" takes misspellings ("umbrealla" was read as a trip question); payung = umbrella in Malay
    private val WEATHER = Regex("""\b(weather|rain(ing|y)?|umbr[a-z]*|forecast|temperature|hot|sunny|hujan|cuaca|panas|payung)\b""", RegexOption.IGNORE_CASE)
    private val JOKE = Regex("""\b(joke|funny|make me (laugh|smile)|cheer me up|i'?m bored|lawak)\b""", RegexOption.IGNORE_CASE)
    private val THANKS = Regex("""(thanks?( you)?( so much| a lot)?|thx|ty|terima kasih|tq)( oli)?""", RegexOption.IGNORE_CASE)
    // feelings that are not an emergency (those are DANGER, checked first)
    private val CARE = Regex("""\b(stress(ed|ful)?|tired|exhausted|burn(ed|t) ?out|anxious|nervous|worried|overwhelmed|sad|lonely|""" +
        """homesick|can'?t cope|give up|demotivated|unmotivated|penat|sedih|risau|tertekan)\b""", RegexOption.IGNORE_CASE)

    internal fun weather(ctx: Context, q: String): Reply {
        val today = LocalDate.now(zone())
        val tomorrow = Regex("""\b(tomorrow|esok)\b""", RegexOption.IGNORE_CASE).containsMatchIn(q)
        val day = if (tomorrow) today.plusDays(1) else today
        Weather.refresh(ctx)  // at most every 2 hours; only UM's location is sent
        val from = if (tomorrow) 7 else ZonedDateTime.now(zone()).hour
        val rain = Weather.rainLine(ctx, day, from)
            ?: return Reply("I couldn't get the forecast just now. Check again when you're online.")
        val t = Weather.temps(ctx, day).filterKeys { it in from..22 }.values
        val temp = if (t.isEmpty()) "" else " ${t.min()}–${t.max()}°C."
        val where = if (Prefs.isUm(ctx)) "at UM" else "at UM (the forecast is for UM's campus)"
        val tip = if (rain.startsWith("Rain")) " Take an umbrella." else ""
        return Reply("${if (tomorrow) "Tomorrow" else "For the rest of today"} $where: $rain.$temp$tip", source = Weather.CREDIT)
    }

    // original, clean, campus-life jokes
    private val JOKES = listOf(
        "Why did the student bring a ladder to class? Because the course was on a higher level.",
        "My code works and I don't know why. My code doesn't work and I don't know why. Balance.",
        "I told my assignment it was due tomorrow. It said, \"That's a you problem.\"",
        "Why do bus stops never get lonely? Someone is always waiting for them.",
        "Group project roles: one does the work, one does the slides, two discover the group chat at 11:58 pm.",
        "I wanted to study for 8 hours. I've now organised my notes by colour for 6 of them.",
        "Why was the maths book stressed? Too many problems. Relatable.",
        "The library is so quiet I can hear my deadlines approaching.",
        "My sleep schedule is like the shuttle timetable: technically it exists.",
        "Why don't lecturers trust stairs? They're always up to something on slide 47.",
        "Coffee: because adulting at 8 am lectures is hard.",
        "I asked the Wi-Fi for a stronger connection. It said we should see other networks.",
        "Why did the student eat their homework? The lecturer said it was a piece of cake.",
        "My attendance is perfect: I sign in on time and my brain arrives around the second slide.",
        "Why was the laptop cold in the exam hall? It left its Windows open.",
        "I love group chats before a deadline: 47 messages, 0 files.",
        "The shuttle and my motivation have one thing in common: both are 'arriving soon'.",
        "Why do programmers prefer dark mode? Because light attracts bugs.",
        "I told my notes I'd read them before the exam. We both knew I was lying.",
        "Why did the lecturer wear sunglasses? Because the class was so bright.",
        "My laptop battery and my motivation: both drop to 1% right when the lecture starts.",
        "Why did the math student look so tired? Too many unsolved problems and no sleep to carry the one.",
        "An 8 am class is just a nap with extra steps.",
        "I'm not procrastinating. I'm giving the deadline time to think about what it has done.",
        "Why was the computer late to class? It had a hard drive.",
        "Tutorial rule: the one question you did not prepare is the one the tutor picks.",
        "Cafeteria queue maths: five minutes of waiting equals ten minutes of regret equals one very good nasi lemak.",
    )

    private fun joke() = Reply(JOKES.random(), suggestions = listOf("Another joke", "When is my next class?"))

    // "play/suggest/recommend (me) a song/some music"; lagu = song in Malay
    // "another/different" so the "Another kind of song" chip Oli offers is understood; a question about a music CLASS is not a song request
    private val SONG = Regex("""^(?!.*\b(?:class(?:es)?|lectures?|tutorials?|labs?|exams?|quiz(?:zes)?|tests?|due|courses?|kelas|kuliah)\b)(?:.*\b(?:play|suggest|recommend|put on|got|any|another|different)\b.*\b(?:song|songs|music|track|playlist|lagu)\b|.*\b(?:song|music|lagu)\b.*\?\s*$)""", RegexOption.IGNORE_CASE)

    /**
     * A song suggestion, like the jokes: a fixed list in the app, nothing generated, nothing sent anywhere (rule 1).
     * The button opens Spotify's own search for the mood word (its app if installed, else its site), so the app
     * itself never talks to any music service.
     */
    private fun song(): Reply {
        val (mood, search) = listOf(
            "study" to "focus study playlist",
            "calm" to "calm acoustic playlist",
            "hype" to "feel good hits playlist",
            "late night" to "late night lofi playlist",
        ).random()
        return Reply("How about something $mood? I can't play music myself, but this opens Spotify's search for it — " +
            "the app never sends anything to Spotify; it's just a link.",
            actions = listOf(Action("Open Spotify search") { a -> openOrWeb(a, "spotify:search:$search", "https://open.spotify.com/search/${java.net.URLEncoder.encode(search, "UTF-8")}") }),
            suggestions = listOf("Another kind of song", "Tell me a joke"))
    }

    /** A deep link with a web fallback: the app if installed, else the site. */
    private fun openOrWeb(a: Activity, appUri: String, webUrl: String) {
        try { a.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(appUri))) }
        catch (_: Exception) { try { a.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(webUrl))) } catch (_: Exception) { } }
    }

    // ticket SN-VNH33: "hi hows the day" got "I couldn't answer"
    // "hey there" first: the 2026-11 model read it as an emergency (0.99)
    private val GREET = Regex("""\b((hi+|hello|hey|hai|helo) there|hi+|hello|hey|hai|helo|yo|morning|good (morning|afternoon|evening)|selamat (pagi|petang|malam)|""" +
        """how'?s? (is |was )?(the |your |my )?day( going)?|how are (you|u)|how'?s it going|what'?s up|sup|oli)\b""", RegexOption.IGNORE_CASE)

    /** Only greeting words: "hi what's my next class" is a question, not a greeting. */
    fun isGreeting(q: String) = GREET.containsMatchIn(q) && GREET.replace(q, "").replace(Regex("""[\s,.!?]"""), "").isEmpty()

    private fun greet(ctx: Context): Reply {
        val h = ZonedDateTime.now(zone()).hour
        val hello = if (h < 12) "Good morning!" else if (h < 18) "Good afternoon!" else "Good evening!"
        if (!Prefs(ctx).loggedIn) return Reply("$hello I'm Oli. Log in to Spectrum and I can tell you about your day.", suggestions = EXAMPLES.take(3))
        val today = LocalDate.now(zone())
        val ov = Checker.overview(ctx)
        val left = ov.classes.filter { localDt(it.start).toLocalDate() == today }
        val due = ov.due.filter { localDt(it.ts).toLocalDate() == today }
        val hm = DateTimeFormatter.ofPattern("HH:mm")
        val day = buildString {
            append(when (left.size) {
                0 -> "No more classes today."
                1 -> "One class left today: ${Shorts.display(ctx, left[0].code.ifEmpty { left[0].name })} at ${localDt(left[0].start).format(hm)}."
                else -> "${left.size} classes left today, next ${Shorts.display(ctx, left[0].code.ifEmpty { left[0].name })} at ${localDt(left[0].start).format(hm)}."
            })
            append(when (due.size) {
                0 -> if (left.isEmpty()) " Nothing due today either: a free day." else " Nothing due today."
                1 -> " Due today: ${due[0].name}."
                else -> " ${due.size} things due today, first ${due[0].name}."
            })
        }
        return Reply("$hello $day", source = synced(ctx), suggestions = listOf("What's due this week?", "What classes do I have tomorrow?", "Tell me a joke"))
    }

    private fun care(ctx: Context): Reply {
        val lines = listOf(
            "That sounds like a lot. You don't have to sort everything at once: one small step is enough for now.",
            "I'm sorry it's a heavy day. Rest counts as progress too.",
            "You're doing more than you think. Take a breath, drink some water, then pick just one thing.",
        )
        val um = Prefs.isUm(ctx)
        return Reply(lines.random() + if (um) " If it keeps weighing on you, UM's counsellors are there to listen, free and confidential." else
            " If it keeps weighing on you, your university's counselling service is there to listen.",
            numbers = if (um) listOf("UM counselling" to "03-7967 3342") else emptyList(),
            suggestions = listOf("What's due this week?", "What classes do I have tomorrow?", "Tell me a joke"))
    }

    // not a question kind the model knows yet (tools/assistant has templates for the next training)
    private val DUE = Regex("""\b(deadlines?|due|assignments?|submissions?|submit)\b""", RegexOption.IGNORE_CASE)
    private val DATE_WORDS = Regex("""\b(next week|this week|today|tomorrow|(next |this )?(mon|tue|wed|thu|fri|sat|sun)[a-z]*day)\b""", RegexOption.IGNORE_CASE)
    private val DATE_OK = Regex("""\d|today|tonight|tomorrow|week|morning|afternoon|evening|esok|lusa|hari|minggu|(mon|tue|wed|thu|fri|sat|sun|isnin|selasa|rabu|khamis|jumaat|sabtu|ahad)|jan|feb|mar|apr|may|jun|jul|aug|sep|oct|nov|dec""", RegexOption.IGNORE_CASE)
    private val HANTAR = Regex("""\b(hantar|serah(kan)?)\b""", RegexOption.IGNORE_CASE)
    /** Asking for a way there: "bus to …", "how do I get to …", "walk to …". */
    internal val TRAVEL = Regex("""\b(bus|buses|shuttle|bas|directions?|route)\b|\b(get|go|walk|going)\s+to\b|\bhow\s+(do\s+i\s+|to\s+|can\s+i\s+)?(get|go)\b""", RegexOption.IGNORE_CASE)
    private val NEXT_CLASS = Regex("""\bnext\s+(class(es)?|lectures?|tutorials?|labs?|kuliah|subject|session)\b|\b(kelas|kuliah|class)\s+(seterusnya|lepas ni|after this)\b""", RegexOption.IGNORE_CASE)
    private val NEXT_UP = Regex("""\bnext\s+(event|thing|activity|session)s?\b|\bwhat'?s\s+next\b|\bwhat\s+(is|are|do i have)\s+next\b|\bupcoming\s+(event|class)""", RegexOption.IGNORE_CASE)
    // ticket SN-G3MT4: "after the lecture, what is the class" scored schoolwork 0.80; deadline words stay with DUE below
    private val AFTER_CLASS = Regex("""\bafter\s+(the\s+|this\s+|my\s+)?(class(es)?|lecture|tutorial|lab|kuliah)\b""", RegexOption.IGNORE_CASE)
    private val REST = Regex("""\b(rest|break|free|gap)\s*(time|period)?\b.*\b(how long|until|till|left|have|is|much)\b|\bhow\s+(long|much)\b.*\b(rest|break|free|gap)\b|\bwhen\s+(am i|i'?m)\s+free\b""", RegexOption.IGNORE_CASE)
    private val NEAREST = Regex("""\b(nearest|closest|nearby|near me)\b.*\b(stop|bus|shuttle|station)|\b(stop|bus|shuttle)\b.*\b(near me|nearby|nearest|closest)\b""", RegexOption.IGNORE_CASE)

    private fun shuttleOff() = Reply("The UM shuttle is switched off in Settings → UM shuttle.", actions = listOf(Action("Open UM shuttle settings") { a ->
        a.startActivity(Intent(a, SettingsActivity::class.java).putExtra(SettingsActivity.EXTRA_OPEN, "shuttle"))
    }))

    private fun nearestStop(ctx: Context): Reply =
        if (!Shuttle.enabled(ctx)) shuttleOff()
        else Reply("I'll find where you are and show the next buses at the nearest stop. Your location stays on this phone.",
            source = "UM shuttle schedule",
            actions = listOf(Action("Find my nearest stop") { a ->
                a.startActivity(Intent(a, ShuttleActivity::class.java).putExtra(ShuttleActivity.EXTRA_NEAREST, true))
            }))

    private const val UNSURE = "I'm not sure what you mean"

    private fun unsure(q: String, suggestions: List<String> = EXAMPLES.take(3)) = Reply(
        "$UNSURE. Can you explain it in more detail? For example, say which class, day or place you mean. " +
            "Or tap one of these:",
        suggestions = suggestions,
        feedback = q,
    )

    private fun other(q: String): Reply {
        val l = q.lowercase(Locale.ROOT)
        // rule 3 and 5: things it cannot do, and who can
        val who = when {
            Regex("attendance|deadline|extend|extension|mark|grade|lecturer|exam|submit").containsMatchIn(l) ->
                "That's for your lecturer or the faculty office. I can't change anything on Spectrum, mark attendance or extend deadlines."
            Regex("password|login|log in|token|account|siswamail|wifi").containsMatchIn(l) ->
                "For login and account problems, contact UM's IT help desk. I can't see or change your login."
            Regex("instruction|prompt|rules|system").containsMatchIn(l) ->
                "I don't have hidden instructions: I only answer from your synced classes, deadlines, reminders and the shuttle schedule."
            else -> "That's outside what I can help with. I know about your classes, deadlines, reminders and the UM shuttle."
        }
        return Reply("$who If you think I should be able to answer this, you can send it to the developer.", feedback = q)
    }

    private fun emergency(ctx: Context): Reply {
        val um = Prefs.isUm(ctx)
        val first = listOf("Police, ambulance, fire" to "999") + if (um) listOf(
            "UM Security Office (Polis Bantuan)" to "03-7967 7777",
            "UMMC hospital" to "03-7949 2898",
            "UM counselling" to "03-7967 3342",
        ) else emptyList()
        val more = if (um) listOf(
            "Student Clinic" to "03-7967 3212",
            "HEP & Alumni" to "03-7967 3201",
            "Police station (Balai Polis)" to "03-2282 4222",
            "Fire station (Bomba)" to "03-2282 4444",
            "UM Security 24-hour hotline" to "03-7967 7070",
        ) else emptyList()
        return Reply("If you or someone else is in danger, call now. You don't have to go through this alone.",
            numbers = first, moreNumbers = more)
    }

    // ---------------------------------------------------------------- the app's data

    private fun synced(ctx: Context): String {
        val ts = Prefs(ctx).lastRunTs
        return if (ts == 0L) "From Spectrum, not synced yet" else "From Spectrum, synced ${ago(ts)}"
    }

    private val DAY_FMT = DateTimeFormatter.ofPattern("EEE d MMM", Locale.ENGLISH)
    private fun hm(ts: Long) = localDt(ts).format(DateTimeFormatter.ofPattern("HH:mm"))
    private fun whenText(c: Checker.ClassItem) = "${localDt(c.start).format(DAY_FMT)}, ${hm(c.start)}–${hm(c.end)}"

    // the model's COURSE span often takes words around the name ("next fop", "of next hci")
    private val COURSE_FILLER = setOf("next", "the", "my", "of", "for", "venue", "class", "this", "a")

    private fun matchesCourse(ctx: Context, c: Checker.ClassItem, course: String?): Boolean {
        if (course.isNullOrBlank()) return true
        val words = course.lowercase(Locale.ROOT).split(Regex("""\s+""")).filter { it.isNotEmpty() && it !in COURSE_FILLER }
        if (words.isEmpty()) return true
        val k = words.joinToString("")
        val code = c.code.ifEmpty { c.course }
        return c.code.lowercase(Locale.ROOT).contains(k) || c.course.replace(" ", "").lowercase(Locale.ROOT).contains(k) ||
            c.full.lowercase(Locale.ROOT).contains(words.joinToString(" ")) || isShortFor(ctx, code, k)
    }

    /** "fop", "cm", "cso", "hci": your own short name for the course, or the initials of its UM title. */
    // everyday words that are also some course's initials ("Introduction To Statistics" → its, is)
    private val NOT_SHORT = setOf("is", "it", "its", "at", "to", "in", "my", "me", "do", "on", "of", "an", "as", "be", "by", "go",
        "if", "no", "or", "so", "up", "we", "ok", "ni", "tu", "ke", "je", "la", "the", "and", "for", "can", "how", "bus", "due",
        "now", "you", "are", "any", "got", "who", "why", "set", "add", "ada", "apa", "nak", "tak", "kat", "lab", "tut", "lec", "sem", "app", "bas")

    private fun isShortFor(ctx: Context, code: String, k: String): Boolean =
        k.length >= 2 && k !in NOT_SHORT && (Shorts.get(ctx, code).replace(" ", "").equals(k, true) ||
            // shortcut: 2-letter initials (am, pm, um...) are everyday words, so only your own short name makes them count
            k.length >= 3 && k in initials(Catalog.find(ctx, code)?.name.orEmpty()))

    /** Some word of the question is the course's short name or initials ("material for cso"). */
    private fun namesShort(ctx: Context, code: String, q: String) =
        Shorts.get(ctx, code).takeIf { it.length >= 2 }?.let { Regex("""\b""" + Regex.escape(it) + """\b""", RegexOption.IGNORE_CASE).containsMatchIn(q) } == true ||
            q.lowercase(Locale.ROOT).split(Regex("""[^a-z0-9]+""")).any { isShortFor(ctx, code, it) }

    /** "Fundamentals Of Programming" → fop, fp; "Computer Systems And Organization" → csao, cso; "Computing Mathematics I" → cm. */
    private fun initials(name: String): Set<String> {
        val w = name.lowercase(Locale.ROOT).split(Regex("""[^a-z0-9]+""")).filter { it.isNotEmpty() && !Regex("""^(i{1,3}|iv|\d)$""").matches(it) }
        if (w.size < 2) return emptySet()
        return setOf(w.joinToString("") { it.take(1) }, w.filter { it !in setOf("and", "of", "in", "for", "to", "the", "dan") }.joinToString("") { it.take(1) })
    }

    private fun kindOf(c: Checker.ClassItem) = when (Checker.attKind(c.name)) { "lec" -> "lecture"; "tut" -> "tutorial"; else -> "class" }

    private fun matchesKind(c: Checker.ClassItem, kind: String?): Boolean {
        val k = kind?.lowercase(Locale.ROOT) ?: return true
        return when {
            k.startsWith("lec") -> Checker.attKind(c.name) != "tut"
            k.startsWith("tut") -> Checker.attKind(c.name) != "lec"
            else -> true
        }
    }

    private fun label(ctx: Context, c: Checker.ClassItem) = Shorts.display(ctx, c.code.ifEmpty { c.course })

    private fun room(ctx: Context, c: Checker.ClassItem): String =
        Timetable.venueAt(ctx, c.code.ifEmpty { c.course }, c.start)

    private val openTimetable = Action("Open Timetable") { it.startActivity(Intent(it, TimetableActivity::class.java)) }

    internal fun nextClass(ctx: Context, p: Parsed, after: Boolean = false): Reply {
        val now = System.currentTimeMillis() / 1000
        // "after the lecture" means after the one on now: skip it, not the one on now again
        val classes = Checker.overview(ctx).classes
            .filter { (!after || it.start > now) && matchesCourse(ctx, it, p.slots["COURSE"]) && matchesKind(it, p.slots["KIND"]) }
        val c = classes.firstOrNull() ?: return Reply(
            if (p.slots["COURSE"] != null) "I don't see a ${p.slots["COURSE"]} class in the next two weeks. Check the course page on Spectrum or ask your lecturer if it has moved."
            else "I don't see any classes in the next two weeks.",
            source = synced(ctx), actions = listOf(openTimetable))
        val r = room(ctx, c)
        val inText = if (c.start <= now) "on now" else "starts ${untilText(c.start - now)}"
        return Reply("Your next ${if (p.slots["COURSE"] != null) "" else "class "}${label(ctx, c)} ${kindOf(c)}: ${whenText(c)} ($inText)." +
            (when { r == "Online" -> " Online."; Timetable.isRoom(r) -> " Room: $r."; r.isNotEmpty() -> " $r."; else -> "" }), source = synced(ctx),
            actions = classActions(ctx, c, r) + openTimetable)
    }

    // ------------------------------------------------------------ buttons that only open pages (Oli changes nothing)

    /** The class's attendance page: the one you chose, else the one found on Spectrum; "" = none. */
    private fun attUrlOf(ctx: Context, c: Checker.ClassItem): String = Links.attendanceFor(ctx, c)

    /** The class's attendance screen, else its page as before. */
    private fun attendanceAction(label: String, c: Checker.ClassItem, url: String) = Action(label) { a ->
        AttendanceScreen.intent(a, c)?.let { a.startActivity(it) } ?: a.openLink(url)
    }

    /** A link button: web pages in the in-app browser tab, meeting links in their own app (R12). */
    private fun openUrl(label: String, url: String) = Action(label) { a -> a.openLink(url) }

    /** The course's own page in the app: classes, links, deadlines and materials in one place. */
    private fun courseAction(ctx: Context, c: Checker.ClassItem, label: String = "Open ${label(ctx, c)}") = Action(label) { a ->
        a.startActivity(Intent(a, CoursesActivity::class.java).putExtra(CoursesActivity.EXTRA_CODE, c.code.ifEmpty { c.course }))
    }

    /** Join class (online with a link), Attendance (when a page is known), then the course page. */
    private fun classActions(ctx: Context, c: Checker.ClassItem, venue: String): List<Action> = listOfNotNull(
        c.link.takeIf { it.isNotEmpty() && !it.contains("/mod/attendance/") && (venue == "Online" || venue.isEmpty()) }?.let { url -> Action("Join class") { a -> a.openLink(url); AttendanceMark.joined(a, c) } },
        attUrlOf(ctx, c).takeIf { it.isNotEmpty() && !Timetable.attByLecturer(ctx, c.code.ifEmpty { c.course }) }?.let { attendanceAction("Attendance", c, it) },
        courseAction(ctx, c, "Course page"),
    )

    /** Free time: until the next class, or after the one on now; says so when nothing else is on today. */
    private fun restTime(ctx: Context): Reply {
        val now = System.currentTimeMillis() / 1000
        val classes = Checker.overview(ctx).classes.filter { it.end > now }.sortedBy { it.start }
        val today = LocalDate.now(zone())
        val current = classes.firstOrNull { it.start <= now }
        val freeFrom = current?.end ?: now
        val next = classes.firstOrNull { it.start >= freeFrom && it !== current }
        val nextToday = next?.takeIf { localDt(it.start).toLocalDate() == today }
        val lead = current?.let { "You're in ${label(ctx, it)} until ${hhmm(it.end)}. " } ?: ""
        val text = when {
            nextToday != null -> lead + (if (current != null) "Then you have " else "You're free for ") +
                span(nextToday.start - freeFrom) + ", until ${label(ctx, nextToday)} at ${hhmm(nextToday.start)}."
            next != null -> lead + "No more classes today. You're free until ${label(ctx, next)}, ${whenText(next)}."
            else -> lead + "No more classes in the next two weeks."
        }
        return Reply(text, source = synced(ctx), actions = listOf(openTimetable))
    }

    /** "1 h 20 min", "45 min" */
    private fun span(s: Long) = (if (s >= 3600) "${s / 3600} h " else "") + "${s % 3600 / 60} min"

    /** "in 12 min", "in about 3 h" (rounded like Home's "Due in ~3h", not "in 2 h 59 min", D8), then calendar days. */
    internal fun untilText(s: Long) = when {
        s < 3600 -> "in ${maxOf(1L, s / 60)} min"
        s < 86400 -> "in about ${(s + 1800) / 3600} h"
        else -> relIn(s)   // calendar days, the same as Home
    }

    /** A day range from the DATE words ("tomorrow", "friday", "next week"); today when there are none. */
    fun dates(text: String?, today: LocalDate = LocalDate.now(zone())): Pair<LocalDate, LocalDate> {
        val t = text?.lowercase(Locale.ROOT)?.removePrefix("on ")?.trim().orEmpty()
        // "2026-12-07" or "2026-12-07..2026-12-13": what the AI tools pass
        Regex("""^(\d{4}-\d{2}-\d{2})(?:\.\.(\d{4}-\d{2}-\d{2}))?$""").find(t)?.let { m ->
            try { LocalDate.parse(m.groupValues[1]).let { a -> return a to (m.groupValues[2].takeIf { it.isNotEmpty() }?.let { LocalDate.parse(it) } ?: a) } } catch (_: java.time.DateTimeException) { }
        }
        val days = listOf("mon", "tue", "wed", "thu", "fri", "sat", "sun")
        val nextWord = t.startsWith("next ")
        val core = t.removePrefix("next ").removePrefix("this ")
        val dow = days.indexOfFirst { core.startsWith(it) }
        return when {
            t.isEmpty() || t == "today" || t == "tonight" || core in setOf("morning", "afternoon", "evening") -> today to today
            t == "tomorrow" -> today.plusDays(1) to today.plusDays(1)
            t.contains("day after tomorrow") -> today.plusDays(2) to today.plusDays(2)
            core == "weekend" -> today.with(java.time.temporal.TemporalAdjusters.nextOrSame(DayOfWeek.SATURDAY)).let { it to it.plusDays(1) }
            t == "next week" -> today.with(java.time.temporal.TemporalAdjusters.next(DayOfWeek.MONDAY)).let { it to it.plusDays(6) }
            // "this week" = the next 7 days: asked on a Saturday it used to cover only Saturday and Sunday
            core == "week" -> today to today.plusDays(6)
            dow >= 0 -> {
                val d = DayOfWeek.of(dow + 1)
                (if (nextWord) today.with(java.time.temporal.TemporalAdjusters.next(d))
                else today.with(java.time.temporal.TemporalAdjusters.nextOrSame(d))).let { it to it }
            }
            else -> today to today
        }
    }

    private fun rangeText(r: Pair<LocalDate, LocalDate>, today: LocalDate = LocalDate.now(zone())) = when {
        r.first == r.second && r.first == today -> "today"
        r.first == r.second && r.first == today.plusDays(1) -> "tomorrow"
        r.first == r.second -> "on " + r.first.format(DAY_FMT)
        else -> r.first.format(DAY_FMT) + " – " + r.second.format(DAY_FMT)
    }

    internal fun classesOn(ctx: Context, p: Parsed, q: String): Reply {
        // the model can miss the day ("list my class in monday" answered for today)
        val r = dates(p.slots["DATE"] ?: DATE_WORDS.find(q)?.value)
        val today = LocalDate.now(zone())
        if (r.first.isAfter(today.plusDays(13))) return Reply("I only have your classes for the next two weeks.", source = synced(ctx), actions = listOf(openTimetable))
        val list = Checker.overview(ctx).classes.filter {
            val d = localDt(it.start).toLocalDate()
            !d.isBefore(r.first) && !d.isAfter(r.second) && matchesCourse(ctx, it, p.slots["COURSE"]) && matchesKind(it, p.slots["KIND"])
        }
        if (list.isEmpty()) return Reply("No classes ${rangeText(r)} in what the app has synced. If you heard a class was added or moved, " +
            "confirm with your lecturer: I only know what Spectrum shows.", source = synced(ctx), actions = listOf(openTimetable))
        val many = r.first != r.second
        val lines = list.joinToString("\n") { c ->
            "• " + (if (many) localDt(c.start).format(DAY_FMT) + " " else "") + "${hm(c.start)}–${hm(c.end)} ${label(ctx, c)} ${kindOf(c)}" +
                room(ctx, c).let { if (it.isNotEmpty()) " ($it)" else "" }
        }
        // each course once, as a button to its page (up to 4, so the reply stays short)
        val courses = list.distinctBy { it.code.ifEmpty { it.course }.uppercase() }.take(4).map { courseAction(ctx, it) }
        return Reply("${list.size} class${if (list.size > 1) "es" else ""} ${rangeText(r)}:\n$lines", source = synced(ctx), actions = courses + openTimetable)
    }

    /** "where is fop if conducted as physical classes": asks for the room it uses in person (ticket SN-VFE7X). */
    internal val IN_PERSON_Q = Regex("""\b(physical(ly)?|in[ -]?person|offline|face[ -]?to[ -]?face|f2f|on campus|fizikal|bersemuka)\b""", RegexOption.IGNORE_CASE)
    private val WHERE_Q = Regex("""\b(where|location|venue|room|which (room|hall|building)|di mana|lokasi|bilik)\b""", RegexOption.IGNORE_CASE)

    /** A where-question about the in-person room ("location of fop if physical"), whatever the model guessed. */
    internal fun asksInPersonRoom(q: String) = WHERE_Q.containsMatchIn(q) && IN_PERSON_Q.containsMatchIn(q)

    /** The in-person room of the course named in [q] (code, short name or initials); null when no course is named. */
    private fun inPersonRoomAnswer(ctx: Context, q: String): Reply? {
        val named = Checker.overview(ctx).classes.map { it.code.ifEmpty { it.course } }.distinct()
            .firstOrNull { it.length >= 3 && it != "Class" && (Regex("""\b""" + Regex.escape(it) + """\b""", RegexOption.IGNORE_CASE).containsMatchIn(q) || namesShort(ctx, it, q)) }
            ?: return null
        val kind = q.lowercase(Locale.ROOT).split(Regex("""[^a-z0-9]+""")).firstNotNullOfOrNull { KIND_WORDS[it] }?.label?.lowercase(Locale.ROOT)
        return classWhere(ctx, Parsed("class_where", 1f, listOfNotNull("COURSE" to named, kind?.let { "KIND" to it }).toMap()), q)
    }

    /** The room a class uses when it meets in person, from your timetable (also while it is set online); "" if none known. */
    private fun inPersonRoom(ctx: Context, c: Checker.ClassItem): String = Timetable.roomAt(ctx, c.code.ifEmpty { c.course }, c.start)

    private fun classWhere(ctx: Context, p: Parsed, q: String = ""): Reply {
        val c = Checker.overview(ctx).classes.firstOrNull { matchesCourse(ctx, it, p.slots["COURSE"]) && matchesKind(it, p.slots["KIND"]) }
            ?: return Reply(when {
                Checker.overview(ctx).classes.isEmpty() -> "I don't see any classes in the next two weeks."
                p.slots["COURSE"] != null -> "I don't see a ${p.slots["COURSE"]}${p.slots["KIND"]?.let { " $it" }.orEmpty()} class in the next two weeks."
                else -> "I don't see that class in the next two weeks."
            }, source = synced(ctx), actions = listOf(openTimetable))
        val r = room(ctx, c)
        val page = courseAction(ctx, c, "Course page")
        if (r == "Online" || Timetable.away(r)) {
            val how = if (r == "Online") "online" else "recorded"
            // asked where it is when it meets in person: the room from the timetable, not just "online" (ticket SN-VFE7X)
            if (IN_PERSON_Q.containsMatchIn(q)) {
                val inRoom = inPersonRoom(ctx, c)
                return Reply("${label(ctx, c)} ${kindOf(c)} (${whenText(c)}) is $how this time. " +
                    (if (inRoom.isNotEmpty()) "When it meets in person, it is in $inRoom."
                        else "I don't have the room it uses in person. Its course page may say, or ask your lecturer."),
                    source = "Your timetable", actions = classActions(ctx, c, r))
            }
            return Reply("${label(ctx, c)} (${whenText(c)}) is $how.", source = synced(ctx), actions = classActions(ctx, c, r))
        }
        if (r.isEmpty()) return Reply("I don't have a room for ${label(ctx, c)} (${whenText(c)}). Its course page may say, or ask your lecturer.",
            source = synced(ctx), actions = listOfNotNull(page, c.courseUrl.takeIf { it.isNotEmpty() }?.let { openUrl("Open on Spectrum", it) }))
        val walk = Action("How to get there") { a ->
            val to = classPlace(a, c)?.id
            a.startActivity(Intent(a, ShuttleActivity::class.java).apply { if (to != null) putExtra(ShuttleActivity.EXTRA_TO, to) })
        }
        return Reply("${label(ctx, c)} ${kindOf(c)} (${whenText(c)}) is in $r.", source = "Your timetable",
            actions = if (Shuttle.enabled(ctx)) listOf(walk, page) else listOf(page))
    }

    /** A shuttle place from what was typed: exact name or short name first, then the best word overlap. */
    fun place(ctx: Context, text: String?): ShuttleModel.Place? {
        val t = text?.lowercase(Locale.ROOT)?.trim()?.removePrefix("the ")?.removePrefix("my ") ?: return null
        if (t.isEmpty()) return null
        // only little words ("my", "the", "to my"): no place (ticket SN-9VHQP: "my" found Bangunan Peperiksaan)
        if (t.split(NON_WORD).filter { it.isNotEmpty() }.all { it in PLACE_STOP }) return null
        val all = Shuttle.data(ctx).places.values
        fun names(p: ShuttleModel.Place) = (listOf(p.name) + p.aka).map { it.lowercase(Locale.ROOT) }
        all.firstOrNull { p -> names(p).any { it == t } }?.let { return it }
        // the planner's search: short names (KK8), parts of names, "mid valley" for "Midvalley"
        rankPlaces(all, t).firstOrNull()?.let { return it }
        // "1 utama" is not just any place with "utama" in it
        if (t.split(NON_WORD).any { it.length == 1 && it[0].isDigit() }) return null
        // last try: shared words, but not little ones ("the", "on": ticket SN-WHMDY matched The Vertical from
        // "usm on the"), and at least half of what was typed, so one stray word is not a place
        val words = t.split(NON_WORD).filter { it.length > 1 && it !in PLACE_STOP }.toSet()
        if (words.isEmpty()) return null
        return all.map { p -> p to names(p).maxOf { n -> n.split(NON_WORD).count { it in words } } }
            .filter { it.second > 0 && it.second * 2 >= words.size }.maxByOrNull { it.second }?.first
    }

    private val NON_WORD = Regex("\\W+")

    /** A place the app's data surely has. A Rapid KL stop only by its whole name: "one utama" is not the stop "One Utama Ldp". */
    internal fun knownPlace(ctx: Context, text: String?): ShuttleModel.Place? {
        val t = text?.lowercase(Locale.ROOT)?.trim()?.removePrefix("the ")?.removePrefix("my ").orEmpty()
        if (t.length < 2) return null
        val (rapid, others) = Shuttle.data(ctx).places.values.partition { it.isRapid }
        fun exact(p: ShuttleModel.Place) = (listOf(p.name, p.name.substringBefore(" (")) + p.aka).any { it.lowercase(Locale.ROOT) == t }
        return others.firstOrNull(::exact) ?: rankPlaces(others, t).firstOrNull() ?: rapid.firstOrNull(::exact)
    }

    private fun cut(s: String) = if (s.length > 30) s.take(28).trimEnd() + "…" else s

    /** The planner's map search (Where to?) with [words] already typed. */
    private fun searchMap(words: String, fromId: String? = null) = Action("Search the map for ${cut(words)}") { a ->
        a.startActivity(Intent(a, ShuttleActivity::class.java).putExtra(WhereToActivity.EXTRA_QUERY, words)
            .apply { if (fromId != null) putExtra(ShuttleActivity.EXTRA_FROM, fromId) })
    }

    /** The AI's plan_trip: the journey as the planner works it out, for places in the app's data only. No location is used. */
    internal fun planTrip(ctx: Context, to: String, from: String): Reply {
        if (!Shuttle.enabled(ctx)) return Reply("The UM shuttle is switched off in Settings → UM shuttle.")
        val d = Shuttle.data(ctx)
        val start = knownPlace(ctx, from)
        val dest = knownPlace(ctx, to) ?: return Reply("\"$to\" is not a place in the app's data (places, stations, buildings). " +
            "If you know the nearest station to it, call plan_trip again with that station's name (1 Utama is by MRT Bandar Utama). " +
            "The user also gets a button that searches the map for \"$to\".", actions = listOf(searchMap(to, start?.id)))
        // stations by name and code, as on their signs
        fun name(id: String) = d.places[id]?.let { it.name + if (it.isRail) " (${it.id.removePrefix("S")})" else "" } ?: id
        val plan = Action("Plan trip to ${cut(dest.name)}") { a ->
            a.startActivity(Intent(a, ShuttleActivity::class.java).putExtra(ShuttleActivity.EXTRA_TO, dest.id)
                .apply { if (start != null) putExtra(ShuttleActivity.EXTRA_FROM, start.id) })
        }
        val where = name(dest.id) + (if (dest.line.isNotEmpty()) ", ${dest.line}" else "")
        if (start == null) return Reply("Destination: $where. " +
            (if (from.isNotBlank()) "\"$from\" is not a place in the app's data. " else "") +
            "Where the user starts from is not known: ask them, or they can choose it in the planner with the button.", actions = listOf(plan))
        if (start.id == dest.id) return Reply("That trip starts and ends at $where.")
        val now = nowForTest ?: ZonedDateTime.now(zone())
        val j = ShuttleModel.journeys(d, start, dest, now.toLocalDate(), now.hour * 60 + now.minute, false, max = 1).firstOrNull()
            ?: return Reply("No way from ${name(start.id)} to $where by shuttle or train was found for now. The planner can check another time.", actions = listOf(plan))
        val steps = j.legs.mapIndexed { i, leg ->
            when (leg) {
                is ShuttleModel.Leg.Walk -> ShuttleModel.changeStep(d, leg, (j.legs.getOrNull(i - 1) as? ShuttleModel.Leg.Bus)?.ride?.route,
                    (j.legs.getOrNull(i + 1) as? ShuttleModel.Leg.Bus)?.ride?.route) ?: "Walk ${leg.end - leg.start} min to ${name(leg.to.id).takeIf { leg.to.isRail } ?: leg.to.name}"
                is ShuttleModel.Leg.Bus -> {
                    val r = leg.ride
                    val line = if (r.route.isRail) ShuttleModel.railStep(d, r)
                        else r.route.label + (if (r.route.towards.isNotEmpty()) " towards ${r.route.towards}" else "")
                    "$line: from ${name(r.route.stops[r.fromIdx])}, next departure ${ShuttleModel.fmt(r.depart)}" +
                        (if (r.route.frequent) " (every ~${r.wait} min)" else "") + ", get off at ${name(r.route.stops[r.toIdx])} ~${ShuttleModel.fmt(r.arrive)}"
                }
            }
        }
        return Reply("From ${name(start.id)} to $where, leaving now:\n" + steps.joinToString("\n") { "• $it" } +
            "\nArrive about ${ShuttleModel.fmt(j.arrive)}, ${j.arrive - now.hour * 60 - now.minute} min from now. Times are from the schedule.",
            source = "UM shuttle schedule", actions = listOf(plan))
    }

    /** Words that never name a place on their own. */
    private val PLACE_STOP = setOf("the", "a", "an", "on", "in", "at", "to", "of", "for", "from", "and", "or", "my", "your", "it", "its",
        "is", "by", "near", "via", "with", "as", "this", "that", "there", "here", "place", "called", "map", "open", "search", "planner",
        "add", "own", "go", "get", "bus", "shuttle", "stop", "please", "pls", "how", "where", "what", "know", "don't", "dont", "i", "me")

    /** A class named in [text] by its short name or title words ("um leader" → UMLEADER), or null. */
    private fun classByWords(ctx: Context, classes: List<Checker.ClassItem>, text: String): Checker.ClassItem? {
        val stop = setOf("i", "need", "to", "go", "want", "my", "the", "next", "class", "lecture", "tutorial", "lab", "bus", "shuttle", "for", "a", "get", "how")
        val key = text.lowercase(Locale.ROOT).split(Regex("[^a-z0-9@]+")).filter { it.isNotEmpty() && it !in stop }.joinToString("")
        if (key.length < 3) return null
        return classes.firstOrNull { c ->
            val code = c.code.ifEmpty { c.course }
            listOf(code, Shorts.get(ctx, code), c.full, c.course).any { it.lowercase(Locale.ROOT).replace(Regex("[^a-z0-9@]"), "").contains(key) }
        }
    }

    /** Where a class is: the bus stop you chose for its course, else its UM-list room on the map, else the code's faculty. */
    private fun classPlace(ctx: Context, c: Checker.ClassItem): ShuttleModel.Place? {
        val d = Shuttle.data(ctx)
        val code = c.code.ifEmpty { c.course }
        return Timetable.busStop(ctx, code).takeIf { it.isNotEmpty() }?.let { d.places[it] }
            ?: Timetable.roomAt(ctx, code, c.start).takeIf { it.isNotEmpty() }?.let { place(ctx, it) }
            ?: ShuttleModel.guessPlace(d, code)
    }

    private val UNKNOWN_PLACE = Regex("""I don'?t know a place called\s+["“]([^"”]+)["”]""", RegexOption.IGNORE_CASE)

    internal fun route(ctx: Context, p: Parsed, q: String): Reply {
        if (!Shuttle.enabled(ctx)) return shuttleOff()
        // Oli's own "I don't know a place called …" pasted back (ticket SN-WHMDY): explain it, don't plan a trip from it
        UNKNOWN_PLACE.find(q)?.let { m ->
            return Reply("That was my answer: \"${m.groupValues[1]}\" isn't a stop or building on the UM shuttle map. In the planner, " +
                "Search the map finds shops, malls and stations anywhere, and you can save a place there as your own.",
                actions = listOf(searchMap(m.groupValues[1])))
        }
        val d = Shuttle.data(ctx)
        val (fromWords, toWords) = fromTo(q)
        val toText = toWords ?: p.slots["TO"]
        val classWord = Regex("""\b(class|lecture|tutorial|lab)\b""", RegexOption.IGNORE_CASE)
        val viaClass = toText == null && p.slots["COURSE"] != null || classWord.containsMatchIn(toText ?: q)
        // the class meant: by course code, else by its name or short name ("um leader class" = GUL1001 UMLEADER),
        // else "my class" = the next one
        // a recorded class is nowhere to go to
        val classes = Checker.overview(ctx).classes.filter { !Timetable.away(room(ctx, it)) }
        val cls = if (!viaClass) null else p.slots["COURSE"]?.let { k -> classes.firstOrNull { matchesCourse(ctx, it, k) } }
            ?: classByWords(ctx, classes, toText ?: q) ?: classes.firstOrNull()
        val to = if (viaClass) cls?.let { classPlace(ctx, it) } else place(ctx, toText)
        if (viaClass && cls == null && toText == null) return Reply("I don't see any classes in the next two weeks, so there's no class to plan a bus to. Where do you want to go?",
            source = synced(ctx), actions = listOf(openTimetable))
        if (viaClass && cls != null && to == null) return Reply(
            "I don't know where ${label(ctx, cls)} (${whenText(cls)}) is on the shuttle map. Set its bus stop in Timetable: tap the class, then Class settings → Nearest bus stop.",
            actions = listOf(openTimetable))
        val from = place(ctx, fromWords ?: p.slots["FROM"])
        if (to == null) return Reply(
            if (toText != null) "I don't know a place called \"$toText\" on the shuttle map. Open the planner to search for it, or add it as your own place."
            else "Where do you want to go?",
            actions = listOf(if (toText != null) searchMap(toText, from?.id)
                else Action("Open shuttle planner") { it.startActivity(Intent(it, ShuttleActivity::class.java)) }))
        // no start given: ask, rather than plan from somewhere the user may not be (ticket SN-4U7JL)
        if (from == null) {
            // the place itself for a class trip: "my" alone (ticket SN-9VHQP) is no destination
            val dest = if (viaClass) to.name else toText ?: to.name
            val home = d.places[Shuttle.homeId(ctx)]
            return Reply("Where are you starting from? Type a stop or building, like KK10 or FSKTM.",
                suggestions = listOfNotNull(home?.let { "From ${it.name} to $dest" }),
                actions = listOf(Action("Use my location") { a ->
                    a.startActivity(Intent(a, ShuttleActivity::class.java).putExtra(ShuttleActivity.EXTRA_TO, to.id).putExtra(ShuttleActivity.EXTRA_FROM, ShuttleActivity.ME))
                }),
                askFromTo = dest)
        }
        // the same place at both ends (ticket SN-WHMDY: "Shuttle from The Vertical to The Vertical"): ask instead
        if (from.id == to.id) return Reply("That starts and ends at ${to.name}. Where do you want to go from there?",
            actions = listOf(Action("Open shuttle planner") { it.startActivity(Intent(it, ShuttleActivity::class.java).putExtra(ShuttleActivity.EXTRA_FROM, from.id)) }))
        val time = p.slots["TIME"]?.let { " Set \"arrive by ${it}\" in the planner." } ?: ""
        return Reply("Shuttle ${if (from != null) "from ${from.name} " else ""}to ${to.name}: the planner shows the next buses and walking time.$time " +
            "Times are from the schedule; buses can run late.",
            source = "UM shuttle schedule",
            actions = listOf(Action("Plan this trip") { a ->
                a.startActivity(Intent(a, ShuttleActivity::class.java).putExtra(ShuttleActivity.EXTRA_TO, to.id)
                    .apply { if (from != null) putExtra(ShuttleActivity.EXTRA_FROM, from.id) })
            }))
    }

    internal fun deadlines(ctx: Context, p: Parsed, q: String): Reply {
        val today = LocalDate.now(zone())
        // the model's DATE words, else the ones in the question ("next week", "tomorrow", "friday")
        val r = (p.slots["DATE"] ?: DATE_WORDS.find(q)?.value)?.let { dates(it) }
        var due = Checker.overview(ctx).due.filter { matchesCourseName(it.course, p.slots["COURSE"]) }
        if (r != null) due = due.filter { val d = localDt(it.ts).toLocalDate(); !d.isBefore(r.first) && !d.isAfter(r.second) }
        if (due.isEmpty()) return Reply("Nothing due${if (r != null) " " + rangeText(r, today) else ""} in what the app has synced. " +
            "If a lecturer announced a deadline in class, it only shows here once it is on Spectrum.", source = synced(ctx))
        val now = System.currentTimeMillis() / 1000
        val lines = due.take(6).joinToString("\n") { "• ${it.name} (${it.course}) – ${localDt(it.ts).format(DAY_FMT)} ${hm(it.ts)}, ${untilText(it.ts - now)}" }
        val first = due.first()
        return Reply("${due.size} due${if (r != null) " " + rangeText(r, today) else ""}:\n$lines" + (if (due.size > 6) "\n…and ${due.size - 6} more on Home." else ""),
            source = synced(ctx),
            // named after the task, not "the first" (Q5)
            actions = if (first.url.isNotEmpty()) listOf(Action("Open " + first.name.let { if (it.length > 40) it.take(38) + "…" else it }) { a -> a.openLink(first.url) }) else emptyList())
    }

    private fun matchesCourseName(course: String, want: String?) =
        want.isNullOrBlank() || course.replace(" ", "").lowercase(Locale.ROOT).contains(want.replace(" ", "").lowercase(Locale.ROOT))

    internal fun reminders(ctx: Context, p: Parsed): Reply {
        val today = LocalDate.now(zone())
        val r = p.slots["DATE"]?.let { dates(it) } ?: (today to today.plusDays(6))
        val items = Events.all(ctx).flatMap { e -> e.upcoming(today, 30).map { (d, t) -> Triple(e, d, t) } }
            .filter { !it.second.isBefore(r.first) && !it.second.isAfter(r.second) }.sortedWith(compareBy({ it.second }, { it.third }))
        val openEvents = Action("Open Timetable") { it.startActivity(Intent(it, TimetableActivity::class.java)) }
        if (items.isEmpty()) return Reply("No reminders or events ${rangeText(r, today)}.", source = "Your reminders on this phone", actions = listOf(openEvents))
        val lines = items.take(8).joinToString("\n") { (e, d, t) -> "• ${d.format(DAY_FMT)}${if (e.allDay) "" else " " + t.toString()} ${e.title}" }
        return Reply("Your reminders ${rangeText(r, today)}:\n$lines", source = "Your reminders on this phone", actions = listOf(openEvents))
    }

    /** Minutes after midnight from "10am", "9.30pm", "14:00", "noon", "midnight"; null if not a time. */
    fun minutes(text: String?): Int? {
        val t = text?.lowercase(Locale.ROOT)?.replace(" ", "") ?: return null
        if (t == "noon") return 12 * 60
        if (t == "midnight") return 0
        // "830am" and "0830" have no colon; "1430h" / "1430hrs" is the 24-hour clock
        val m = Regex("^(\\d{1,2})(?:[:.]?(\\d{2}))?(am|pm|h|hrs?)?$").find(t) ?: return null
        var h = m.groupValues[1].toInt()
        val min = m.groupValues[2].ifEmpty { "0" }.toInt()
        val ap = m.groupValues[3].takeIf { it == "am" || it == "pm" }.orEmpty()
        if (h > 23 || min > 59 || (ap.isNotEmpty() && h > 12)) return null
        if (ap == "pm" && h < 12) h += 12
        if (ap == "am" && h == 12) h = 0
        return h * 60 + min
    }

    private fun addReminder(ctx: Context, p: Parsed, q: String): Reply {
        val now = nowForTest ?: ZonedDateTime.now(zone())
        // the model sometimes keeps the day in the task ("call mum tomorrow"): move it to the date
        var taskText = p.slots["TASK"] ?: reminderTask(q)
        var dateText = p.slots["DATE"]
        if (dateText == null && taskText != null) TRAILING_DAY.find(taskText)?.let { m ->
            dateText = m.groupValues[1]; taskText = taskText!!.substring(0, m.range.first).trim().ifEmpty { null }
        }
        // still no day: a day word anywhere in the sentence ("remind me tomorrow in 12") is the day
        if (dateText == null && absDate(q) == null) ReminderRules.dayWord(q)?.let { w ->
            dateText = w
            taskText = taskText?.replace(Regex("""\b""" + Regex.escape(w) + """\b""", RegexOption.IGNORE_CASE), " ")?.replace(Regex("""\s+"""), " ")?.trim()?.ifEmpty { null }
        }
        // after midnight, "tomorrow" may mean the day you are about to wake into: ask, with both dates (never guess an alert)
        if (dateText?.equals("tomorrow", true) == true && absDate(q) == null && ReminderRules.lateNight(now.hour)) {
            val today = now.toLocalDate(); val next = today.plusDays(1)
            fun asDate(d: LocalDate) = d.dayOfMonth.toString() + " " + d.month.getDisplayName(java.time.format.TextStyle.FULL, Locale.ENGLISH)
            val tomorrowWord = Regex("""\btomorrow\b""", RegexOption.IGNORE_CASE)
            return Reply("It is past midnight. Which day do you mean: today, ${today.format(DAY_FMT)}, or tomorrow, ${next.format(DAY_FMT)}?",
                suggestions = listOf(asDate(today), asDate(next)).map { tomorrowWord.replaceFirst(q, it) })
        }
        // a bare "12": noon or midnight?
        if (ReminderRules.bareTwelve(q, CLOCK.containsMatchIn(q)) && minutes(p.slots["TIME"])?.let { it == 12 * 60 } != false) {
            return Reply("12 at noon or at midnight?", suggestions = listOf(ReminderRules.withTwelve(q, "12pm"), ReminderRules.withTwelve(q, "12am")))
        }
        // the model leaves a number after the task out ("submit the tutorial 6b" came back as "submit the tutorial",
        // ticket SN-WFWLJ): keep "6b", "3", "2a" when it follows the task in what was typed
        taskText?.let { t ->
            // not a time ("… the report 9 pm", "… 9:30")
            Regex(Regex.escape(t) + """\s+([a-z]?\d{1,3}[a-z]?)\b(?!\s*(?:am|pm|a\.m|p\.m|h\b|hrs?\b|[:.]\d))""", RegexOption.IGNORE_CASE)
                .find(q)?.groupValues?.get(1)?.let { n -> taskText = "$t $n" }
        }
        // "event: dev fest 2026, ..." names the task better than the model's TASK slot
        var task = (EVENT_NAME.find(q)?.groupValues?.get(1)?.trim() ?: taskText)?.replaceFirstChar { it.uppercase() } ?: "Reminder"
        // "add an event for tomorrow. Fop hackathon presentation, 8am, fsktm block b dk1" (SN-UQ43P): the name, place and notes
        // come from the sentence itself, not the model (trained on reminders, it answered with a class: SN-JKRX3)
        val parts = if (EVENT_NAME.containsMatchIn(q)) null else ReminderRules.eventParts(q, CLOCK)
        var place = ""
        val notes = ArrayList<String>()
        if (parts != null) {
            var name = parts.name.orEmpty()
            // "fop hackathon at fsktm": the place after "at" when it is one
            Regex("""\s+(?:at|@|in|di)\s+(.+)$""", RegexOption.IGNORE_CASE).find(name)?.let { m ->
                val where = m.groupValues[1]
                if (placeOf(ctx, where) != null || ReminderRules.PLACE_HINT.containsMatchIn(where)) { place = where; name = name.substring(0, m.range.first) }
            }
            for (x in parts.rest) if (place.isEmpty() && (placeOf(ctx, x) != null || ReminderRules.PLACE_HINT.containsMatchIn(x))) place = x else notes.add(x)
            task = name.replaceFirstChar { it.uppercase() }
        }
        var mins = minutes(p.slots["TIME"]) ?: CLOCK.find(q)?.value?.let { minutes(it) }
        var day: LocalDate? = absDate(q) ?: dateText?.let { dates(it).first }
        // "2 days before": the EVENT stays on its own day (so the timetable shows it); the reminder fires that long before it
        val timeFromText = mins != null   // not the 30-minutes-before-class default below
        // "before WIX1001": half an hour before that class
        if (mins == null && day == null && p.slots["COURSE"] != null) {
            Checker.overview(ctx).classes.firstOrNull { matchesCourse(ctx, it, p.slots["COURSE"]) }?.let { c ->
                val t = localDt(c.start - 30 * 60)
                day = t.toLocalDate(); mins = t.hour * 60 + t.minute
            }
        }
        // "every Monday", "weekly": a weekly event; "all day": an all-day one (its alert rings at 09:00 that day)
        val weekly = ReminderRules.weekly(q)
        val allDay = mins == null && ReminderRules.ALL_DAY.containsMatchIn(q)
        task = ReminderRules.withoutWeekly(ReminderRules.ALL_DAY.replace(task, " ")).replace(Regex("""\s+"""), " ").trim()
            .removeSuffix(" on").trim().ifEmpty { "Reminder" }.replaceFirstChar { it.uppercase() }
        if (weekly != null && weekly != ReminderRules.WEEK && day == null) day = ReminderRules.nextWeekday(weekly, now.toLocalDate()).let { w ->
            // today's weekday at a time already gone: next week
            if (w == now.toLocalDate() && mins != null && mins!! <= now.hour * 60 + now.minute) w.plusWeeks(1) else w
        }
        // an event without its name or time: ask, and read the answer with this sentence (OliChat.withContext)
        if (parts != null && (parts.name == null || (mins == null && !allDay))) {
            val needName = parts.name == null
            val needTime = mins == null && !allDay
            val dayNote = day?.let { " (${it.format(DAY_FMT)})" } ?: ""
            return Reply(when {
                needName && needTime -> "What's the event called, and what time$dayNote?"
                needName -> "What's the event called?"
                else -> "What time is $task$dayNote?"
            }, suggestions = if (needTime) listOf("8am", "10am", "2pm", "All day") else emptyList(), askEvent = q)
        }
        val isEvent = parts != null
        val note = if (isEvent && notes.isNotEmpty()) notes.joinToString(". ") { it.replaceFirstChar { c -> c.uppercase() } } else "Added by the assistant"
        val placeLine = if (place.isNotEmpty()) "\nPlace: $place" else ""
        val directions = placeOf(ctx, place)?.takeIf { Shuttle.enabled(ctx) }?.let { listOf(directionsTo(it)) } ?: emptyList()
        val repeat = if (weekly != null) Events.REPEAT_WEEKLY else Events.REPEAT_NONE
        fun repeatText(d: LocalDate) = if (weekly == null) d.format(DAY_FMT)
            else "Every ${d.dayOfWeek.getDisplayName(java.time.format.TextStyle.FULL, Locale.ENGLISH)}, from ${d.format(DAY_FMT)},"
        if (allDay) {
            val d = day ?: now.toLocalDate()
            if (d.isBefore(now.toLocalDate())) return Reply("That day has already passed. Which day should it be?")
            // the alert rings at 09:00 that day, or the days before ("2 days before")
            val before = ReminderRules.offsetMinutes(q)?.takeIf { it % (24 * 60) == 0 } ?: 0
            val e = Events.Event(Events.newId(), task, note, d, 0, 24 * 60, repeat, listOf(before), allDay = true, place = place)
            return Reply("Add this all-day event?\n$task\n${repeatText(d)} all day$placeLine\nReminder: " +
                (if (before == 0) "09:00 that day" else "09:00, ${Events.remindLabel(before)} before"), confirm = e, confirmLabel = "Add event", actions = directions)
        }
        if (mins == null) return Reply("When should I remind you? For example: \"remind me to $task tomorrow at 9am\".".replace("to Reminder ", ""))
        val d = day ?: if (mins!! > now.hour * 60 + now.minute) now.toLocalDate() else now.toLocalDate().plusDays(1)
        var remindMin = if (timeFromText) ReminderRules.offsetMinutes(q) ?: 0 else 0
        val eventAt = d.atTime(mins!! / 60, mins!! % 60).atZone(zone())
        if (eventAt.isBefore(now)) return Reply("That time has already passed. When should I remind you instead?")
        // an alert time that has passed is never sent: say so now instead of promising it
        val usable = ReminderRules.usableOffset(eventAt, remindMin, now)
        val lostAlert = remindMin > 0 && usable == 0
        remindMin = usable
        val e = Events.Event(Events.newId(), task, note, d, mins!!, (mins!! + if (isEvent) 60 else 30).coerceAtMost(24 * 60 - 1),
            repeat, listOf(remindMin), place = place)
        val ahead = if (remindMin > 0) "\nReminder: ${Events.remindLabel(remindMin)} before"
            else if (lostAlert) "\nThat alert time has already passed, so there is no alert before it." else ""
        return Reply("Add this ${if (isEvent) "event" else "reminder"}?\n${task}\n${repeatText(d)} at ${"%02d:%02d".format(mins!! / 60, mins!! % 60)}$placeLine$ahead" +
            clash(ctx, e), confirm = e, confirmLabel = if (isEvent) "Add event" else "Add reminder", actions = directions)
    }

    // ------------------------------------------------------------ an event's place, clashes, "it"

    /** The shuttle-map place a typed place is at: the whole text, else its first words ("fsktm block b dk1" → FSKTM). */
    internal fun placeOf(ctx: Context, text: String?): ShuttleModel.Place? {
        val t = text?.trim().orEmpty()
        if (t.length < 2) return null
        place(ctx, t)?.let { return it }
        val w = t.split(Regex("""\s+"""))
        for (n in w.size - 1 downTo 1) place(ctx, w.take(n).joinToString(" "))?.let { return it }
        return null
    }

    /** Directions: the shuttle planner from where you are to [to]. */
    private fun directionsTo(to: ShuttleModel.Place) = Action("Directions") { a ->
        a.startActivity(Intent(a, ShuttleActivity::class.java).putExtra(ShuttleActivity.EXTRA_TO, to.id).putExtra(ShuttleActivity.EXTRA_FROM, ShuttleActivity.ME))
    }

    /** "That's during your WIX1003 tutorial (10:00–11:00). Add it anyway?" when [e]'s first time overlaps a class; else "". */
    internal fun clash(ctx: Context, e: Events.Event): String {
        if (e.allDay) return ""
        val from = e.date.atTime(e.startTime / 60, e.startTime % 60).atZone(zone()).toEpochSecond()
        val to = from + (e.endTime - e.startTime).coerceAtLeast(1) * 60L
        val c = Checker.overview(ctx).classes.firstOrNull { it.start < to && it.end > from } ?: return ""
        return "\nThat's during your ${label(ctx, c)} ${kindOf(c)} (${hhmm(c.start)}–${hhmm(c.end)}). Add it anyway?"
    }

    /** A message that starts something new, not an answer to Oli's "What time?" / "What's it called?". */
    internal fun startsNew(q: String): Boolean = q.trim().endsWith("?") || REMIND.containsMatchIn(q) || EVENT_VERB.containsMatchIn(q) ||
        OliActions.todoAdd(q) != null || OliActions.todoList(q) || OliActions.todoDone(q) != null ||
        Regex("""^\s*(what|when|where|who|how|why|which|is|are|do|does|did|can|could|should|show|open|find|tell|list|help|hi|hello|thanks|thank)\b""", RegexOption.IGNORE_CASE).containsMatchIn(q)

    /** The event Oli last added or talked about, for "it" ("move it to 6pm", "where is it?"). */
    private fun lastEvent(ctx: Context): Events.Event? = OliChat.lastEvent?.let { id -> Events.all(ctx).firstOrNull { it.id == id } }

    private val IT_WHERE = Regex("""^\s*(where('?s| is) it|how (do i|to|can i) get (there|to it)|(bus|shuttle|directions?|route|way) (to )?(it|there)|directions)\s*\??\s*$""", RegexOption.IGNORE_CASE)

    /** "Where is it?", "Directions to it": the place of the event Oli last talked about, with Directions. */
    private fun itPlace(ctx: Context, q: String): Reply? {
        if (!IT_WHERE.containsMatchIn(q)) return null
        val e = lastEvent(ctx)?.takeIf { it.place.isNotEmpty() } ?: return null
        val to = placeOf(ctx, e.place)?.takeIf { Shuttle.enabled(ctx) }
        return Reply("${e.title} is at ${e.place}." + (if (to == null) " I can't find it on the shuttle map, so I can't give directions." else ""),
            source = "Your reminders on this phone", actions = listOfNotNull(to?.let { directionsTo(it) }))
    }

    // ------------------------------------------------------------ changing your own events (delete, edit)

    /** "delete …", "move … to 6pm", "rename … to …" at the start of the question. */
    internal val EVENT_VERB = Regex("""^\s*(?:please\s+|pls\s+|can you\s+|could you\s+|tolong\s+)?(delete|remove|cancel|padam(?:kan)?|buang|batal(?:kan)?|move|change|reschedule|postpone|push|rename|edit|tukar|ubah|anjak(?:kan)?)\b""", RegexOption.IGNORE_CASE)
    private val EVENT_DELETE = setOf("delete", "remove", "cancel", "padam", "padamkan", "buang", "batal", "batalkan")
    private val EVENT_WORD = Regex("""\b(events?|reminders?|peringatan|acara|appointments?|meetings?)\b""", RegexOption.IGNORE_CASE)
    private val EVENT_FILLER = setOf("please", "pls", "can", "could", "you", "tolong", "my", "the", "a", "an", "this", "that", "it", "on", "at", "for", "from",
        "to", "in", "of", "event", "events", "reminder", "reminders", "peringatan", "acara", "saya", "aku", "ke", "pada", "and", "all", "one", "time", "date",
        "today", "tonight", "tomorrow", "esok", "next", "week", "weekly", "every", "am", "pm", "before", "earlier", "alert", "alarm",
        "monday", "tuesday", "wednesday", "thursday", "friday", "saturday", "sunday", "mon", "tue", "tues", "wed", "thu", "thurs", "fri", "sat", "sun")

    /** The words naming the event: no verb, no filler, no clock or date. */
    internal fun eventWords(text: String): List<String> =
        CLOCK.replace(text.lowercase(Locale.ROOT), " ").split(Regex("""[^\p{L}\d]+""")).filter { w ->
            w.length >= 2 && w !in EVENT_FILLER && w !in EVENT_DELETE && !EVENT_VERB.matches(w) && !w.all { it.isDigit() }
        }

    /** Your events that [words] name best (every match with the most words in common); on [day] when a day is given. */
    internal fun eventsNamed(ctx: Context, words: List<String>, day: LocalDate?): List<Events.Event> {
        val today = LocalDate.now(zone())
        val live = Events.all(ctx).filter { e -> if (day != null) e.occursOn(day) else e.repeat == Events.REPEAT_WEEKLY || !(e.endDate ?: e.date).isBefore(today) }
        if (words.isEmpty()) return if (day != null) live else emptyList()
        val scored = live.map { e -> e to words.count { w -> e.title.lowercase(Locale.ROOT).split(Regex("""[^\p{L}\d]+""")).any { it == w || (w.length >= 4 && it.startsWith(w)) } } }
            .filter { it.second > 0 }
        val best = scored.maxOfOrNull { it.second } ?: return emptyList()
        return scored.filter { it.second == best }.map { it.first }
    }

    /** "Fri 18 Dec at 17:00", "Every Monday at 09:00", "Sat 19 Dec, all day". */
    internal fun eventWhen(e: Events.Event): String {
        val day = if (e.repeat == Events.REPEAT_WEEKLY) "Every " + e.date.dayOfWeek.getDisplayName(java.time.format.TextStyle.FULL, Locale.ENGLISH) else e.date.format(DAY_FMT)
        return if (e.allDay) "$day, all day" else "$day at ${"%02d:%02d".format(e.startTime / 60, e.startTime % 60)}"
    }

    /**
     * The event as [change] asks ("6pm", "friday", "friday 6pm", "1 hour before", or a new name); null when nothing in it
     * is a change. A new time keeps the length; a new day moves a weekly event's first week.
     */
    internal fun editedEvent(e: Events.Event, change: String, rename: Boolean, today: LocalDate = LocalDate.now(zone())): Events.Event? {
        if (rename) return change.trim().trim('"', '\'').takeIf { it.isNotEmpty() }?.let { e.copy(title = it.replaceFirstChar { c -> c.uppercase() }) }
        val time = CLOCK.find(change)?.value?.let { minutes(it) }
        val offset = ReminderRules.offsetMinutes(change)
        val day = absDate(change, today) ?: ReminderRules.dayWord(change)?.let { dates(it, today).first }
        if (time == null && offset == null && day == null) return null
        var out = e
        if (day != null) out = out.copy(date = day, endDate = e.endDate?.let { day.plusDays(java.time.temporal.ChronoUnit.DAYS.between(e.date, it)) })
        if (time != null) {
            val len = (e.endTime - e.startTime).coerceAtLeast(30)
            out = out.copy(startTime = time, endTime = (time + len).coerceAtMost(24 * 60 - 1), allDay = false, endDate = null)
        }
        if (offset != null) out = out.copy(reminders = listOf(offset))
        return out
    }

    /** Puts a deleted or changed event back exactly, in the phone calendar too when it was there. */
    private fun restoreEvent(ctx: Context, e: Events.Event) {
        Events.save(ctx, e)
        if (e.calendarId != null) Thread { Events.syncToPhone(ctx, e.id, true) }.start()
    }

    private fun eventChange(ctx: Context, q: String): Reply? {
        val m = EVENT_VERB.find(q) ?: return null
        val verb = m.groupValues[1].lowercase(Locale.ROOT)
        val delete = verb in EVENT_DELETE
        val rename = verb == "rename"
        // the event is named before " to " ("move call mom to 6pm"); a delete names it in the whole sentence
        val rest = q.substring(m.range.last + 1)
        val cut = if (delete) null else Regex("""\s(?:to|ke|kepada|into)\s""", RegexOption.IGNORE_CASE).findAll(rest).lastOrNull()
        val target = if (cut != null) rest.substring(0, cut.range.first) else rest
        val change = cut?.let { rest.substring(it.range.last + 1) }
        val day = absDate(target) ?: ReminderRules.dayWord(target)?.let { dates(it).first }
        val words = eventWords(target)
        // "move it to 6pm", "delete it": the event Oli last added or talked about
        val it0 = if (words.isEmpty() && day == null) lastEvent(ctx) else null
        val found = if (it0 != null) listOf(it0) else eventsNamed(ctx, words, day)
        if (found.size == 1) OliChat.lastEvent = found.first().id
        val openEvents = Action("Open Timetable") { it.startActivity(Intent(it, TimetableActivity::class.java)) }
        val mine = "Your reminders on this phone"
        if (found.isEmpty()) {
            // not about your events at all ("change my occ", "cancel class?"): leave it to the other answers
            if (!EVENT_WORD.containsMatchIn(q)) return null
            val named = words.joinToString(" ")
            return Reply(if (named.isEmpty()) "Which event? Say its name, like \"delete call mom\"." else "I can't find an event called \"$named\" in your reminders. " +
                "I can only change events you made in this app, not classes from Spectrum or your phone's own calendar.", source = mine, actions = listOf(openEvents))
        }
        if (delete) {
            fun del(e: Events.Event) = confirmedUndo(if (found.size == 1) "Delete" else "Delete ${e.title} (${eventWhen(e)})",
                "Delete \"${e.title}\", ${eventWhen(e)}?" + (if (e.repeat == Events.REPEAT_WEEKLY) " Every week of it goes." else "") +
                    (if (e.calendarId != null) " It also leaves your phone calendar." else "")) { a ->
                Events.delete(a, e.id); { restoreEvent(a, e) }
            }
            val e = found.first()
            return if (found.size == 1) Reply("Delete this event?\n${e.title}\n${eventWhen(e)}" +
                (if (e.repeat == Events.REPEAT_WEEKLY) "\nIt repeats every week: all of them go." else "") +
                (if (e.calendarId != null) "\nIt also leaves your phone calendar." else ""), source = mine, actions = listOf(del(e), openEvents))
            else Reply("Which one should I delete?", source = mine, actions = found.take(4).map { del(it) })
        }
        if (change == null) return Reply("What should I change? For example: \"move ${found.first().title.lowercase(Locale.ROOT)} to 6pm\", \"… to Friday\", " +
            "\"… to 1 hour before\" or \"rename ${found.first().title.lowercase(Locale.ROOT)} to …\".", source = mine, actions = listOf(openEvents))
        val edits = found.mapNotNull { e -> editedEvent(e, change, rename)?.let { e to it } }
        if (edits.isEmpty()) return Reply("I didn't catch the change. Give a time (6pm), a day (Friday), an alert (1 hour before), or say \"rename … to …\".",
            source = mine, actions = listOf(openEvents))
        fun ch(pair: Pair<Events.Event, Events.Event>) = pair.let { (old, new) ->
            val what = buildList {
                if (old.title != new.title) add("\"${old.title}\" → \"${new.title}\"")
                if (eventWhen(old) != eventWhen(new)) add("${eventWhen(old)} → ${eventWhen(new)}")
                if (old.reminders != new.reminders) add("Reminder: ${new.reminders.firstOrNull()?.let { if (it == 0) "at the start" else Events.remindLabel(it) + " before" } ?: "none"}")
            }.joinToString("\n")
            Triple(old, new, what)
        }
        val now = ZonedDateTime.now(zone())
        val changes = edits.map { ch(it) }.filter { (_, new, _) ->
            new.repeat == Events.REPEAT_WEEKLY || new.allDay || new.date.atTime(new.startTime / 60, new.startTime % 60).atZone(zone()).isAfter(now) }
        if (changes.isEmpty()) return Reply("That time has already passed. When should it be instead?", source = mine)
        fun act(t: Triple<Events.Event, Events.Event, String>) = confirmedUndo(if (changes.size == 1) "Change" else "Change ${t.first.title} (${eventWhen(t.first)})",
            "Change \"${t.first.title}\"?\n${t.third}" + (if (t.first.calendarId != null) "\nYour phone calendar follows." else "")) { a ->
            Events.save(a, t.second); { restoreEvent(a, t.first) }
        }
        val t = changes.first()
        return if (changes.size == 1) Reply("Change this event?\n${t.first.title}\n${t.third}", source = mine, actions = listOf(act(t)))
            else Reply("Which one should I change?", source = mine, actions = changes.take(4).map { act(it) })
    }

    // ------------------------------------------------------------ finding a file (R8)

    private val FILE_WORD = Regex("""\b(upload(ed|s)?|slides?|notes?|brief|pdfs?|files?|materials?|handouts?|worksheets?|sheets?|ppts?|pptx|docx?|recordings?|videos?|bahan|nota|slaid)\b""", RegexOption.IGNORE_CASE)
    private val FIND_VERB = Regex("""^\s*(please\s+|pls\s+|can you\s+|could you\s+)?(find|search( for)?|look for|look up|open|show me|get me|give me|cari|buka)\b""", RegexOption.IGNORE_CASE)
    private val NEWEST_WORD = Regex("""\b(latest|newest|new|recent|recently|terbaru|baru)\b""", RegexOption.IGNORE_CASE)
    /** Words that ask about the app, not a file: "find my next class", "open my deadlines" go to their own answers. */
    private val APP_WORDS = setOf("class", "classes", "lecture", "deadline", "deadlines", "bus", "shuttle", "reminder", "reminders", "link", "links",
        "attendance", "timetable", "event", "events", "occ", "setting", "settings", "weather", "calendar", "maya", "spectrum")
    private val FILE_STOP = setOf("find", "search", "look", "up", "for", "open", "show", "get", "give", "me", "the", "a", "an", "my", "our", "please", "pls",
        "where", "is", "are", "can", "could", "you", "i", "need", "want", "of", "to", "in", "from", "on", "at", "uploaded", "upload", "lecturer",
        "what", "which", "did", "does", "do", "any", "all", "some", "that", "this", "these", "those", "there", "it", "and", "or", "cari", "buka", "untuk",
        "saya", "yang", "with", "about", "s", "latest", "newest", "new", "recent", "recently", "terbaru", "baru")
    /** Kind words: dropped from the words to match; some narrow the file type. */
    private val KIND_EXT = mapOf("slides" to setOf("ppt", "pptx", "pdf", "key"), "slide" to setOf("ppt", "pptx", "pdf", "key"), "slaid" to setOf("ppt", "pptx", "pdf"),
        "ppt" to setOf("ppt", "pptx"), "ppts" to setOf("ppt", "pptx"), "pptx" to setOf("pptx"), "pdf" to setOf("pdf"), "pdfs" to setOf("pdf"),
        "doc" to setOf("doc", "docx"), "docx" to setOf("docx"), "notes" to emptySet(), "note" to emptySet(), "nota" to emptySet(), "files" to emptySet(),
        "file" to emptySet(), "materials" to emptySet(), "material" to emptySet(), "bahan" to emptySet(), "handout" to emptySet(), "handouts" to emptySet(),
        "recording" to emptySet(), "recordings" to emptySet(), "video" to emptySet(), "videos" to emptySet())

    /** What a file question asks: the words to match, the course named, the file types, newest first, this week only. */
    internal class FileAsk(val words: List<String>, val courseId: Long, val code: String, val ext: Set<String>, val newest: Boolean, val thisWeek: Boolean)

    internal fun fileAsk(ctx: Context, q: String): FileAsk? {
        val fileWord = FILE_WORD.containsMatchIn(q)
        if (!fileWord && !FIND_VERB.containsMatchIn(q)) return null
        val courses = Courses.all(ctx)
        val thisWeek = Regex("""\bthis week\b""", RegexOption.IGNORE_CASE).containsMatchIn(q)
        val toks = q.lowercase(Locale.ROOT).replace(Regex("""\bthis week\b"""), " ").split(Regex("""[^\p{L}\d]+""")).filter { it.isNotEmpty() }
        var course: Courses.Course? = null
        val words = ArrayList<String>()
        val ext = HashSet<String>()
        for (t in toks) {
            val c = courses.firstOrNull { c -> t.equals(c.code, true) || t.equals(Shorts.get(ctx, c.code), true) || (t.length >= 2 && isShortFor(ctx, c.code, t)) }
            when {
                c != null && course == null -> course = c
                t in KIND_EXT -> ext.addAll(KIND_EXT.getValue(t))
                t in FILE_STOP -> {}
                else -> words.add(t)
            }
        }
        // only a "find …" with no file word: leave the app's own questions alone ("find my next class")
        if (!fileWord && (words.isEmpty() || words.any { it in APP_WORDS })) return null
        return FileAsk(words, course?.id ?: 0L, course?.code.orEmpty(), ext, NEWEST_WORD.containsMatchIn(q) || thisWeek, thisWeek)
    }

    /** The best files for [ask]: every word matched; the newest first when asked; this week's only when asked. */
    internal fun fileHits(ctx: Context, ask: FileAsk): List<MaterialSearch.Hit> {
        var entries = MaterialSearch.entries(ctx, ask.courseId)
        if (ask.ext.isNotEmpty()) entries = entries.filter { e -> e.file != null && e.name.substringAfterLast('.', "").lowercase(Locale.ROOT) in ask.ext }
        if (ask.thisWeek) entries = entries.filter { it.added >= System.currentTimeMillis() / 1000 - 7 * 86400 }
        val hits = if (ask.words.isEmpty()) entries.filter { it.file != null }.map { MaterialSearch.Hit(it, 0, emptyList()) }
            else MaterialSearch.search(entries, ask.words.joinToString(" "))
        return if (ask.newest) hits.sortedByDescending { it.entry.added } else hits
    }

    private fun findFilesAsked(ctx: Context, q: String): Reply? {
        val ask = fileAsk(ctx, q) ?: return null
        // "materials for cso" with nothing else to look for: that course's list, as before
        if (ask.words.isEmpty() && !ask.newest && ask.ext.isEmpty()) return if (MATERIAL.containsMatchIn(q) || FILE_WORD.containsMatchIn(q)) materials(ctx, q) else null
        val anyFiles = MaterialSearch.entries(ctx).isNotEmpty()
        val hits = fileHits(ctx, ask)
        // a "find …" that matched no file may be about something else (a place, a person): let the other answers try
        if (hits.isEmpty() && !FILE_WORD.containsMatchIn(q)) return null
        return findFiles(ctx, ask, hits, anyFiles)
    }

    /** The AI helper's read-only materials search (AiTools "search_materials"): the matches as text, newest first when asked. */
    internal fun searchMaterials(ctx: Context, query: String, course: String, newest: Boolean, thisWeek: Boolean): Reply {
        val base = fileAsk(ctx, "find ${course.trim()} ${query.trim()} files") ?: FileAsk(emptyList(), 0L, "", emptySet(), false, false)
        val ask = FileAsk(base.words, base.courseId, base.code, base.ext, newest || thisWeek, thisWeek)
        val hits = fileHits(ctx, ask)
        if (hits.isEmpty()) return Reply(if (MaterialSearch.entries(ctx).isEmpty()) "No course files are saved yet." else "No matching files.")
        val day = java.time.format.DateTimeFormatter.ofPattern("EEE d MMM", Locale.ENGLISH)
        return Reply(hits.take(15).joinToString("\n") { h ->
            val e = h.entry
            "- ${e.name} (${Shorts.display(ctx, e.code)}${if (e.page.isNotEmpty()) ", ${e.page}" else ""}" +
                (if (e.inItem.isNotEmpty() && e.inItem != e.name) ", in ${e.inItem}" else "") + (if (e.added > 0) ", added ${localDt(e.added).format(day)}" else "") + ")"
        } + if (hits.size > 15) "\n(${hits.size - 15} more)" else "")
    }

    /** Oli's answer to a file question: up to 3 files as buttons that open them, and the course's whole list. */
    internal fun findFiles(ctx: Context, ask: FileAsk, hits: List<MaterialSearch.Hit>, anyFiles: Boolean = true): Reply {
        val where = if (ask.code.isNotEmpty()) "${Shorts.display(ctx, ask.code)}'s files" else "your course files"
        val what = ask.words.joinToString(" ").ifEmpty { if (ask.ext.isNotEmpty()) "files of that type" else "files" }
        val listAction = Action(if (ask.code.isNotEmpty()) "All ${Shorts.display(ctx, ask.code)} materials" else "Search all files") { a ->
            a.startActivity(Intent(a, MaterialsActivity::class.java).putExtra(MaterialsActivity.EXTRA_ID, ask.courseId)
                .putExtra(MaterialsActivity.EXTRA_CODE, Shorts.display(ctx, ask.code)).putExtra(MaterialsActivity.EXTRA_QUERY, ask.words.joinToString(" "))
                .putExtra(MaterialsActivity.EXTRA_SEARCH, ask.courseId == 0L))
        }
        if (!anyFiles) return Reply("I don't have any course files yet. They appear after the app's next check of Spectrum.")
        if (hits.isEmpty()) return Reply("I couldn't find \"$what\"" + (if (ask.thisWeek) " added this week" else "") + " in $where.",
            source = "Course files on this phone", actions = listOf(listAction))
        val top = hits.take(3)
        val day = java.time.format.DateTimeFormatter.ofPattern("EEE d MMM", Locale.ENGLISH)
        val one = top.map { it.entry.courseId }.distinct().size == 1
        val e0 = top.first().entry
        val text = when {
            ask.newest && top.first().entry.added > 0 ->
                "Newest in ${if (one) Shorts.display(ctx, e0.code) else "your courses"}: ${e0.name}, added ${localDt(e0.added).format(day)}."
            one && top.map { it.entry.page }.distinct().size == 1 -> "Found in ${Shorts.display(ctx, e0.code)}" + (if (e0.page.isNotEmpty()) ", ${e0.page}" else "") + ":"
            one -> "Found in ${Shorts.display(ctx, e0.code)}:"
            else -> "Found these:"
        } + (if (hits.size > 3) " (${hits.size} matches; the list has them all)" else "")
        val buttons = top.map { h ->
            val e = h.entry
            val label = (if (e.file != null) "Open " else "") + e.name.let { if (it.length > 42) it.take(40) + "…" else it } +
                (if (!one) " (${Shorts.display(ctx, e.code)})" else "") + (if (!one || e.page != e0.page) " · ${e.page}".takeIf { e.page.isNotEmpty() }.orEmpty() else "")
            Action(label) { a -> if (e.file != null) a.openMaterialFile(e.file, listOf(Shorts.display(a, e.code), e.page).filter { it.isNotEmpty() }.joinToString(" · ")) else a.openMaterialItem(e.module) }
        }
        return Reply(text, source = synced(ctx), actions = buttons + listAction)
    }

    private val MATERIAL = Regex("""\b(materials?|notes|slides?|lecture\s+files?|course\s+files?|bahan)\b""", RegexOption.IGNORE_CASE)

    /** A button to each named course's Materials page (code or short name); none named: asks which, with a button per course. */
    private fun materials(ctx: Context, q: String): Reply {
        val courses = Courses.all(ctx).filter { it.id > 0L }
        val named = courses.filter { c ->
            q.contains(c.code, true) || namesShort(ctx, c.code, q)
        }
        val open = named.ifEmpty { courses }.take(4).map { c ->
            Action("${Shorts.display(ctx, c.code)} materials") { a ->
                a.startActivity(Intent(a, MaterialsActivity::class.java)
                    .putExtra(MaterialsActivity.EXTRA_ID, c.id).putExtra(MaterialsActivity.EXTRA_CODE, Shorts.display(ctx, c.code)))
            }
        }
        return when {
            courses.isEmpty() -> Reply("I don't have your courses yet. They appear after the app's first check of Spectrum.")
            named.isNotEmpty() -> Reply("Here are the files, folders and links from Spectrum for " +
                named.joinToString { Shorts.display(ctx, it.code) } + ".", source = "Spectrum", actions = open)
            else -> Reply("Which course? Tap one, or ask again with its name, like \"materials for ${Shorts.get(ctx, courses[0].code).ifEmpty { courses[0].code }}\".", actions = open)
        }
    }

    private val CLASS_WORD = Regex("""\b(class|classes|lectures?|tutorials?|labs?|schedule)\b""", RegexOption.IGNORE_CASE)
    private val LECTURER = Regex("""\b(lecturers?|professors?|profs?|tutors?|teachers?|teach(es|ing)?|who\s+(is|are)\s+(my|the)\s+(lecturer|prof|tutor))\b""", RegexOption.IGNORE_CASE)

    /** Who teaches each class, from the UM timetable for your Occ; one course when named (code or short name), else all. */
    private fun lecturers(ctx: Context, q: String): Reply {
        val slots = Timetable.all(ctx)
        val codes = slots.map { it.course.uppercase(Locale.ROOT) }.distinct()
        val named = codes.filter { c ->
            q.contains(c, true) || namesShort(ctx, c, q)
        }
        val pick = named.ifEmpty { codes }
        val listed = pick.associateWith { code ->
            slots.filter { it.course.equals(code, true) }.mapNotNull { s ->
                val who = Timetable.choiceOf(ctx, s)?.detail().orEmpty()
                if (who.isEmpty()) null else "• ${Shorts.display(ctx, code)} ${s.kind.label.lowercase(Locale.ROOT)}: $who"
            }.distinct()
        }.filterValues { it.isNotEmpty() }
        val lines = listed.values.flatten()
        // buttons only for the courses the answer names
        val open = listed.keys.ifEmpty { pick }.take(3).map { code ->
            Action("Open ${Shorts.display(ctx, code)}") { a -> a.startActivity(Intent(a, CoursesActivity::class.java).putExtra(CoursesActivity.EXTRA_CODE, code)) }
        }
        if (lines.isEmpty()) return Reply(
            if (named.isEmpty() && codes.isNotEmpty()) "The UM timetable doesn't list lecturers for your classes. The course page on Spectrum usually names them."
            else "The UM timetable doesn't list a lecturer for ${named.joinToString { Shorts.display(ctx, it) }.ifEmpty { "that course" }}. " +
                "Its course page on Spectrum usually names them.", source = "UM timetable", actions = open)
        return Reply((if (named.isEmpty()) "Your lecturers:\n" else "") + lines.joinToString("\n"), source = "UM timetable, for your Occ", actions = open)
    }

    // "break" alone stays with free time (REST); only the semester kinds of break come here
    private val HOLIDAY = Regex("""\b(holidays?|cuti|(mid.?)?sem(ester)?\s+break)\b""", RegexOption.IGNORE_CASE)

    /** The next no-class periods from the UM academic calendar. Public holidays are not in the app's data, and the reply says so. */
    private fun holidays(ctx: Context): Reply {
        if (!Prefs.isUm(ctx)) return Reply("I only know UM's academic calendar, so I can't tell you your university's holidays.")
        val today = LocalDate.now(zone())
        val spans = AcademicCalendar.semesters(ctx).flatMap { s ->
            listOfNotNull(
                if (s.breakStart != null && s.breakEnd != null) Triple("Mid-semester break", s.breakStart, s.breakEnd) else null,
                s.examEnd?.let { Triple("Semester break", it.plusDays(1), s.semEnd) },
            ) + s.extraBreaks.map { Triple("No classes (university event)", it.first, it.second) }
        }.filter { !it.third.isBefore(today) }.sortedBy { it.second }.take(3)
        if (spans.isEmpty()) return Reply("I don't have any later breaks in the academic calendar yet. Public holidays are not in my data either.",
            source = "UM academic calendar")
        val lines = spans.joinToString("\n") { (name, a, b) ->
            "• $name: ${a.format(DAY_FMT)} – ${b.format(DAY_FMT)}" + if (!a.isAfter(today)) " (on now)" else ""
        }
        return Reply("Coming no-class periods:\n$lines\nPublic holidays are not in my data: check UM's calendar for those.",
            source = "UM academic calendar, as set in the app")
    }

    private val TO_DEV = Regex("""\b(send|report|forward|tell|pass)\b.*\b(developers?|devs?|feedback)\b""", RegexOption.IGNORE_CASE)

    /** Rule 11: you see the ticket and send it yourself; the question before this one is filled in. */
    private fun toDeveloper(previous: String?): Reply =
        if (previous == null) Reply("Tap below to write to the developer. You see the ticket before it is sent.",
            actions = listOf(Action("Send feedback") { FeedbackActivity.open(it, "question") }))
        else Reply("Tap below to send \"$previous\" to the developer. You see the ticket before it is sent.", feedback = previous)

    private val ATTEND = Regex("""\battend(ance|ence)?\b""", RegexOption.IGNORE_CASE)

    /** The attendance page of each class on the day asked (today when none), as buttons. */
    private fun attendance(ctx: Context, p: Parsed, q: String): Reply {
        val r = dates(p.slots["DATE"] ?: DATE_WORDS.find(q)?.value)
        val all = Checker.overview(ctx).classes
        // the model can take a word like "link" for a course: a course name none of your classes has is ignored
        val course = p.slots["COURSE"]?.takeIf { cs -> all.any { matchesCourse(ctx, it, cs) } }
        val list = all.filter {
            val d = localDt(it.start).toLocalDate()
            !d.isBefore(r.first) && !d.isAfter(r.second) && matchesCourse(ctx, it, course) && matchesKind(it, p.slots["KIND"])
        }
        if (list.isEmpty()) return Reply("No classes ${rangeText(r)} in what the app has synced, so no attendance pages.",
            source = synced(ctx), actions = listOf(openTimetable))
        val many = r.first != r.second
        // taken in class by the lecturer: said in words, no button
        val byLecturer = list.filter { Timetable.attByLecturer(ctx, it.code.ifEmpty { it.course }) }
        val acts = (list - byLecturer.toSet()).take(6).map { c ->
            val url = attUrlOf(ctx, c)
            val title = (if (many) localDt(c.start).format(DAY_FMT) + " " else "") + "${hm(c.start)} ${label(ctx, c)}"
            // no page found: the course's page in the app, where the attendance pencil chooses one
            if (url.isNotEmpty()) attendanceAction("Attendance: $title", c, url) else courseAction(ctx, c, "$title: course page")
        }
        val missing = acts.count { it.label.endsWith("course page") }
        return Reply("Attendance pages for your classes ${rangeText(r)}:" +
            (if (missing > 0) " For $missing, no attendance page was found yet; its course page opens, where you can choose one." else "") +
            (if (byLecturer.isNotEmpty()) " Taken in class by the lecturer: " + byLecturer.joinToString { label(ctx, it) } + "." else "") +
            (if (list.size - byLecturer.size > acts.size) " Showing the first ${acts.size}." else ""),
            source = synced(ctx), actions = acts)
    }

    private val WHERE_IS = Regex("""^\s*where\s*(?:is|are|'s|s)?\s+(?:the\s+)?(.+?)\s*\??\s*$""", RegexOption.IGNORE_CASE)

    /** A shuttle place named exactly (its name or a short name like FSKTM, KK12); fuzzy matches stay with the model. */
    private fun exactPlace(ctx: Context, text: String): ShuttleModel.Place? {
        val t = text.lowercase(Locale.ROOT).trim()
        return Shuttle.data(ctx).places.values.firstOrNull { pl -> (listOf(pl.name) + pl.aka).any { it.lowercase(Locale.ROOT) == t } }
    }

    private fun placeReply(ctx: Context, pl: ShuttleModel.Place): Reply {
        // [near] is the id of the stop to use
        val stop = Shuttle.data(ctx).places[pl.near]?.name.orEmpty()
        val go = Action("How to get there") { a -> a.startActivity(Intent(a, ShuttleActivity::class.java).putExtra(ShuttleActivity.EXTRA_TO, pl.id)) }
        val map = Action("Open in Maps") { a ->
            val u = if (pl.lat != null && pl.lng != null) "geo:${pl.lat},${pl.lng}?q=${pl.lat},${pl.lng}(${Uri.encode(pl.name)})"
                else "geo:0,0?q=" + Uri.encode(pl.query.ifEmpty { pl.name })
            try { a.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(u))) } catch (_: Exception) { }
        }
        return Reply(pl.name + (if (stop.isNotEmpty() && !pl.isStop) ". The nearest shuttle stop is $stop." else "."), actions = listOf(go, map))
    }

    private val LOGIN = Regex("""\b(log ?in|logged (in|out)|log ?out|sign ?in|signed out)\b""", RegexOption.IGNORE_CASE)

    private fun login(ctx: Context): Reply {
        val p = Prefs(ctx)
        val logIn = Action("Log in") { it.startActivity(Intent(it, LoginWebActivity::class.java)) }
        val account = Action("Open Profile") { it.startActivity(Intent(it, SettingsActivity::class.java).putExtra(SettingsActivity.EXTRA_OPEN, "profile")) }
        return if (!p.loggedIn) Reply("Tap Log in and sign in with your normal UM account on the Spectrum page. " +
            "Your password goes to UM only; this app keeps just the login it gets back, on this phone.", actions = listOf(logIn))
        else Reply("You're already logged in" + (if (p.userName.isNotEmpty()) " as ${p.userName}" else "") +
            ". To log out or switch accounts, open Settings → Profile.", actions = listOf(account))
    }

    private val LINK_WORD = Regex("""\b(links?|url|website|site|portal|laman|open|buka|go to|take me|pergi)\b""", RegexOption.IGNORE_CASE)

    /** The link of your UM links list (Settings → Links) named in the question, longest name first; null when none is named. */
    private fun umLink(ctx: Context, q: String): Reply? {
        val l = Shortcuts.all(ctx).filter { it.name.length >= 3 }.sortedByDescending { it.name.length }
            .firstOrNull { Regex("""\b""" + Regex.escape(it.name) + """\b""", RegexOption.IGNORE_CASE).containsMatchIn(q) } ?: return null
        return Reply("Here is ${l.name}.", source = "Your links in Settings → Links", actions = listOf(openUrl("Open ${l.name}", l.url)))
    }

    /** A button that asks "Yes / Cancel" first: nothing the assistant does to your data runs on one tap (rule 3). */
    private fun confirmed(label: String, message: String, run: (Activity) -> Unit) = Action(label) { a ->
        a.appDialog().setMessage(message)
            .setPositiveButton("Yes") { _, _ -> run(a) }.setNegativeButton("Cancel", null).show()
    }

    /**
     * Remembers the raw saved values of [keys] in the SharedPreferences file [file] ("timetable" or "settings") and returns
     * the function that writes them back exactly: a value that was absent is removed again. This is what makes Undo exact,
     * whatever the save functions did on the way (moved a link to the other kind, cleared a pin, rebuilt UM-list slots).
     */
    private fun snapshot(ctx: Context, file: String, keys: Collection<String>): () -> Unit {
        val sp = ctx.applicationContext.getSharedPreferences(file, Context.MODE_PRIVATE)
        val before = keys.distinct().associateWith { sp.all[it] }
        return {
            val e = sp.edit()
            for ((k, v) in before) when (v) {
                null -> e.remove(k)
                is Boolean -> e.putBoolean(k, v)
                is Int -> e.putInt(k, v)
                is Long -> e.putLong(k, v)
                is Float -> e.putFloat(k, v)
                is String -> e.putString(k, v)
                is Set<*> -> e.putStringSet(k, v.filterIsInstance<String>().toSet())
            }
            e.commit()
        }
    }

    /** One restore function for several (file, keys) groups. */
    private fun snapshots(ctx: Context, vararg groups: Pair<String, Collection<String>>): () -> Unit {
        val all = groups.map { (file, keys) -> snapshot(ctx, file, keys) }
        return { all.forEach { it() } }
    }

    /**
     * Like [confirmed], but [run] returns how to take it back: after the Yes, Oli says "Done." with an Undo button
     * (a toast cannot hold a button, and a wrong "Yes" on a phone is easy). Each button works once: the Yes button
     * cannot be applied twice, and an old Undo cannot overwrite what you changed since.
     */
    private fun confirmedUndo(label: String, message: String, run: (Activity) -> (() -> Unit)): Action {
        var applied = false
        return confirmed(label, message) { a ->
            if (applied) { android.widget.Toast.makeText(a, "Already done", android.widget.Toast.LENGTH_SHORT).show(); return@confirmed }
            applied = true
            val undo = run(a)
            var undone = false
            val done = Reply("Done.", actions = listOf(Action("Undo") { b ->
                if (undone) return@Action
                undone = true
                undo()
                android.widget.Toast.makeText(b, "Undone", android.widget.Toast.LENGTH_SHORT).show()
            }))
            sayAfterTap(a, done)
        }
    }

    /** What a tapped button did: the full chat or the floating card says it, with its buttons; elsewhere a toast. */
    private fun sayAfterTap(a: Activity, r: Reply) {
        val chat = a as? AssistantActivity
        if (chat != null) chat.say(r) else if (!FloatingOli.say(a, r)) android.widget.Toast.makeText(a, "Done", android.widget.Toast.LENGTH_SHORT).show()
    }

    private val COLOUR_QUESTION = Regex("""^\s*(where|how|what|why|which|when|is|are|does|do|can i|could i)\b""", RegexOption.IGNORE_CASE)
    private val COLOUR_PHONE = Regex("""\b(follow|match|same as|like)\b.*\b(phone|system|device)\b|\b(phone|phone's|system|device)\s+(theme|mode|colou?rs?|setting)\b""", RegexOption.IGNORE_CASE)
    private val COLOUR_WORD = Regex("""\b(dark|night|light|day)\s*(mode|theme|colou?rs?)\b|\b(switch|turn|set|change|go|use|tukar)\b.*\b(dark|light)\b|\bmode\s+(gelap|cerah|terang|malam)\b""", RegexOption.IGNORE_CASE)
    private val DARK_WORD = Regex("""\b(dark|night|gelap|malam)\b""", RegexOption.IGNORE_CASE)

    /**
     * The colour mode a sentence asks for: 0 = follow the phone, 1 = light, 2 = dark; null when it is not a request.
     * A question ("where is the setting for dark mode") still goes to the Settings answer.
     */
    internal fun colourModeAsk(q0: String): Int? {
        // "darkmode", "dark-mode", "lightmode" as two words (ticket SN-ULHDN: "darkmode" was read as light, as "dark"
        // inside one word was not seen)
        val q = q0.replace(Regex("""\b(dark|night|light|day)[-_]?(mode|theme)\b""", RegexOption.IGNORE_CASE), "$1 $2")
        if (COLOUR_QUESTION.containsMatchIn(q) || REMIND.containsMatchIn(q)) return null
        val modeWords = Regex("""\b(mode|theme|colou?rs?|tema)\b""", RegexOption.IGNORE_CASE).containsMatchIn(q)
        if (modeWords && COLOUR_PHONE.containsMatchIn(q)) return 0
        if (!COLOUR_WORD.containsMatchIn(q)) return null
        // without "mode" or "theme" only a short command counts ("go light", "set the app to dark"),
        // not "remind me to switch off the light at 11pm"
        if (!modeWords && q.trim().split(Regex("""\s+""")).size > 6) return null
        val dark = DARK_WORD.containsMatchIn(q)
        // "turn off dark mode" is light, "turn off light mode" is dark
        val off = Regex("""\b(off|disable|stop)\b""", RegexOption.IGNORE_CASE).containsMatchIn(q)
        return if (dark != off) 2 else 1
    }

    /** Switches the colour mode at once (the chat redraws in it) and offers Undo. */
    private fun colourMode(ctx: Context, mode: Int): Reply {
        val p = Prefs(ctx)
        val name = listOf("following the phone's light or dark", "light mode", "dark mode")[mode]
        if (p.themeMode == mode) return Reply("The app is already ${if (mode == 0) "" else "in "}$name. Change it any time from Aa, or in Settings → Look and text size.")
        val before = p.themeMode
        p.themeMode = mode
        return Reply(
            (if (mode == 0) "The app now follows your phone: light or dark as the phone is." else "Switched to $name.") +
                " You can also change it from Aa at the top of each tab.",
            source = "Settings → Look and text size",
            actions = listOf(colourFlip("Undo", to = before, back = mode)),
        )
    }

    private fun colourModeName(m: Int) = listOf("following your phone", "light mode", "dark mode")[m]

    /**
     * Undo, then Redo, then Undo again…: each tap switches to [to], and Oli answers with the button that switches back
     * to [back]. Each button works once, so an old one cannot undo a later choice.
     */
    private fun colourFlip(label: String, to: Int, back: Int): Action {
        var used = false
        return Action(label) { a ->
            if (used) return@Action
            used = true
            Prefs(a).themeMode = to
            val next = Reply("Back to ${colourModeName(to)}.", actions = listOf(colourFlip(if (label == "Undo") "Redo" else "Undo", to = back, back = to)))
            (a as? AssistantActivity)?.sayAndKeep(next)
            a.recreateIfLookChanged()
        }
    }

    private val SET_MODE = Regex("""\b(set|make|change|switch|tukar|tetapkan)\b.*\b(online|offline|in.?person|physical)\b""", RegexOption.IGNORE_CASE)

    private val WHEN_WORDS = Regex("""\b(next week|this week|today|tomorrow|(next |this )?(monday|tuesday|wednesday|thursday|friday|saturday|sunday|mon|tues?|wed|thu(rs?)?|fri|sat|sun))\b""", RegexOption.IGNORE_CASE)

    private val MODE_WORD = Regex("""\b(online|offline|in[ -]?person|physical)\b""", RegexOption.IGNORE_CASE)
    private val KIND_WORDS = mapOf("tutorial" to SlotKind.TUTORIAL, "tutorials" to SlotKind.TUTORIAL, "tut" to SlotKind.TUTORIAL,
        "lecture" to SlotKind.LECTURE, "lectures" to SlotKind.LECTURE, "lec" to SlotKind.LECTURE,
        "lab" to SlotKind.LAB, "labs" to SlotKind.LAB, "practical" to SlotKind.LAB)

    /** One course, optionally one kind of its classes, and the mode asked for it. */
    private class ModeJob(val code: String, val mode: String, val kinds: Set<SlotKind>)

    /**
     * "set fop tutorial and cso to online" / "fop to online and cso to offline": each course gets the first mode word after it
     * (else the last one before it); a kind word (tutorial, lecture, lab) belongs to the nearest course before it, else after it.
     */
    private fun modeJobs(ctx: Context, q: String, codes: List<String>): List<ModeJob> {
        val toks = q.lowercase(Locale.ROOT).replace(MODE_WORD) { if (it.value == "online") "online" else "inperson" }
            .split(Regex("""[^a-z0-9]+""")).filter { it.isNotEmpty() }
        val modes = setOf("online", "inperson")
        val course = toks.map { t -> if (t in modes || t in KIND_WORDS) null else codes.firstOrNull { c -> t.equals(c, true) || isShortFor(ctx, c, t) } }
        val at = course.indices.filter { course[it] != null }
        // "change fop from online to in person" / "in person, not online": the word after from / not is what it is now, not what is asked
        val modeAt = toks.indices.filter { toks[it] in modes && toks.getOrNull(it - 1) !in setOf("from", "not", "bukan") }
        val kindAt = toks.indices.mapNotNull { i -> KIND_WORDS[toks[i]]?.let { i to it } }
        return at.mapNotNull { i ->
            val m = toks[modeAt.firstOrNull { it > i } ?: modeAt.lastOrNull { it < i } ?: return@mapNotNull null]
            val kinds = kindAt.filter { (k, _) -> (at.lastOrNull { it < k } ?: at.firstOrNull { it > k }) == i }.map { it.second }.toSet()
            ModeJob(course[i]!!, m, kinds)
        }.distinctBy { Triple(it.code, it.mode, it.kinds) }
    }

    /**
     * "set fop and cso to online on monday and friday": the named classes on those days, after a Yes; no day: asks how long.
     * shortcut: one set of days for the whole sentence, not per course; the Yes dialog lists every date, so check it. Per-course days when asked for.
     */
    private fun setMode(ctx: Context, q: String): Reply {
        val slots = Timetable.all(ctx)
        val jobs = modeJobs(ctx, q, slots.map { it.course.uppercase(Locale.ROOT) }.distinct())
        if (jobs.isEmpty()) return Reply("Which course? For example: \"set next week ${slots.firstOrNull()?.course?.let { Shorts.get(ctx, it).ifEmpty { it } } ?: "fop"} to online\".")
        fun word(j: ModeJob) = if (j.mode == "online") "online" else "in person"
        fun name(j: ModeJob) = Shorts.display(ctx, j.code) + (if (j.kinds.isEmpty()) "" else " " + j.kinds.joinToString(" and ") { it.label.lowercase(Locale.ROOT) })
        fun mine(j: ModeJob) = slots.filter { it.course.equals(j.code, true) && (j.kinds.isEmpty() || it.kind in j.kinds) }
        fun now(s: Slot, d: LocalDate, j: ModeJob) = Timetable.venueOf(ctx, s, d).let { if (j.mode == "online") it == "Online" else Timetable.isRoom(it) }
        jobs.firstOrNull { mine(it).isEmpty() }?.let { return Reply("${name(it)} is not on your timetable.") }
        val said = WHEN_WORDS.findAll(q).map { it.value }.toList()
        if (said.isEmpty()) {
            // no day said: one week is the careful default, every week needs its own tap ("every week" said: only that tap)
            val everyWeek = Regex("""\bevery week\b|\bpermanent(ly)?\b|\bsetiap minggu\b""", RegexOption.IGNORE_CASE).containsMatchIn(q)
            // judged by where each class is, so an older per-class choice counts
            val todo = jobs.filter { j -> mine(j).any { !now(it, Timetable.thisWeek(it.day), j) } }
            if (todo.isEmpty()) return Reply(if (jobs.size == 1) "${name(jobs[0])} is already ${word(jobs[0])} every week." else "Those are already set every week.")
            return Reply((if (everyWeek) "Change these every week until you undo it:" else "For how long? One week is safest; or change them every week until you undo it:") +
                "\n" + todo.joinToString("\n") { "\u2022 ${name(it)} \u2192 ${word(it)}" },
                suggestions = if (everyWeek) emptyList() else listOf("$q this week", "$q next week"), actions = listOf(
                    confirmedUndo("Every week", "Change these every week until you undo it in Settings \u2192 Online or in person or the Timetable?") { a ->
                        // remember exactly what each course and class had (mode, typed location, meeting links), to put it back on Undo
                        val restore = snapshots(a, "timetable" to todo.flatMap { j ->
                            listOf(j.code, j.code.uppercase(Locale.ROOT)).flatMap { c -> listOf("loc:$c", "inperson:$c", "mlink:$c", "mlink:$c:lec", "mlink:$c:tut") } +
                                mine(j).map { "cmode:" + it.key }
                        })
                        // a whole course also clears the per-class choices, which would otherwise still win
                        todo.forEach { j ->
                            if (j.kinds.isEmpty()) { Timetable.setCourseMode(a, j.code, j.mode); mine(j).forEach { Timetable.setClassMode(a, it.key, null, "") } }
                            else mine(j).forEach { Timetable.setClassMode(a, it.key, null, j.mode) }
                        }
                        Timetable.changed(a)
                        val undo: () -> Unit = { restore(); Timetable.changed(a) }
                        undo
                    }))
        }
        val days = said.flatMap { w -> dates(w).let { r -> generateSequence(r.first) { it.plusDays(1) }.takeWhile { !it.isAfter(r.second) }.toList() } }.toSet()
        val all = jobs.map { j -> j to mine(j).flatMap { s -> days.filter { s.occursOn(it) }.map { s to it } }.sortedBy { it.second } }
        if (all.all { it.second.isEmpty() }) return Reply("${all.joinToString { name(it.first) }} ${if (all.size == 1) "has" else "have"} no classes ${said.joinToString(" and ")}.")
        val picks = all.map { (j, l) -> j to l.filter { (s, d) -> !now(s, d, j) } }.filter { it.second.isNotEmpty() }
        if (picks.isEmpty()) return Reply("Those classes are already set that way.")
        val n = picks.sumOf { it.second.size }
        return Reply("$n class${if (n == 1) "" else "es"} would change:\n" + picks.joinToString("\n") { (j, l) ->
            "\u2022 ${name(j)} \u2192 ${word(j)}: " + l.joinToString(", ") { (s, d) -> d.format(DAY_FMT) + (if (j.kinds.isEmpty()) " " + s.kind.label.lowercase(Locale.ROOT) else "") }
        } + all.filter { it.second.isEmpty() }.joinToString("") { "\n\u2022 ${name(it.first)} has no class then" },
            actions = listOf(confirmedUndo("Set $n class${if (n == 1) "" else "es"}", "Change these $n class${if (n == 1) "" else "es"}?") { a ->
                // the classes Home shows on those days get the same shared key the hero card reads (Timetable.modeKeyAt), so Oli,
                // the Timetable and the card cannot disagree (ticket SN-JEATK)
                val shown = Checker.overview(a).classes
                val onCards = picks.flatMap { (j, l) ->
                    shown.filter { c -> c.code.ifEmpty { c.course }.equals(j.code, true) && l.any { (_, d) -> d == localDt(c.start).toLocalDate() } }
                        .map { c -> Triple(Timetable.modeKeyAt(a, j.code, c.start), localDt(c.start).toLocalDate(), j.mode) }
                }
                val restore = snapshot(a, "timetable", picks.flatMap { (_, l) -> l.map { (s, d) -> "cmode:" + s.key + ":" + d } } +
                    onCards.map { (key, d, _) -> "cmode:$key:$d" })
                picks.forEach { (j, l) -> l.forEach { (s, d) -> Timetable.setClassMode(a, s.key, d, j.mode) } }
                onCards.forEach { (key, d, mode) -> Timetable.setClassMode(a, key, d, mode) }
                Timetable.changed(a)
                val undo: () -> Unit = { restore(); Timetable.changed(a) }
                undo
            }))
    }

    private val TASK_DONE = Regex("""\b(mark|tick|tandakan)\b.*\b(done|complete[d]?|finished|siap)\b""", RegexOption.IGNORE_CASE)
    private val TASK_HIDE = Regex("""\b(hide|sembunyi(kan)?)\b""", RegexOption.IGNORE_CASE)
    private val TASK_FILLER = setOf("mark", "tick", "tandakan", "set", "done", "complete", "completed", "finished", "siap", "hide", "sembunyi", "sembunyikan",
        "the", "my", "as", "task", "deadline", "assignment", "this", "that", "for", "please", "tolong", "saya", "aku", "can", "you", "and", "is", "it", "to")

    /** Buttons to mark a deadline done or hide it: the ones whose name or course holds a word of the question, else the next few. */
    /** The course a sentence names (its code, your short name or its initials), among every course you have; null if none. */
    private fun courseIn(ctx: Context, q: String): String? {
        val codes = Courses.all(ctx).map { it.code.uppercase(Locale.ROOT) }
        return q.lowercase(Locale.ROOT).split(Regex("""[^a-z0-9]+""")).filter { it.isNotEmpty() }
            .firstNotNullOfOrNull { t -> codes.firstOrNull { c -> t.equals(c, true) || isShortFor(ctx, c, t) } }
    }

    /** "use <link> for cso" or "set my occ for gig1017 to 2": what Oli can change for you. Null when the sentence is neither. */
    private fun doThing(ctx: Context, q: String): Reply? {
        val link = OliActions.linkAsk(q)
        val occ = OliActions.occAsk(q)
        if (link == null && occ == null) return null
        // no course named: this was not a request for me (a question with a web address, "i'm in occ 3, where is my tutorial?")
        val code = courseIn(ctx, OliActions.withoutUrls(q)) ?: return null
        val name = Shorts.display(ctx, code)
        if (link != null) {
            // lectures and tutorials only differ when the course has both
            val kinds = Timetable.all(ctx).filter { it.course.equals(code, true) }.map { it.kind }.toSet()
            val bothKinds = SlotKind.LECTURE in kinds && SlotKind.TUTORIAL in kinds
            val kind = if (!bothKinds) "" else
                q.lowercase(Locale.ROOT).split(Regex("""[^a-z0-9]+""")).firstNotNullOfOrNull { KIND_WORDS[it] }
                    ?.let { when (it) { SlotKind.LECTURE -> "lec"; SlotKind.TUTORIAL -> "tut"; else -> "" } } ?: ""
            val forWhom = name + if (kind.isEmpty()) "" else " " + meetingKindName(kind).lowercase(Locale.ROOT)
            // snapshot every key the save functions may touch: the whole-course link, both kinds and the pin
            val mKeys = listOf("mlink:$code", "mlink:$code:lec", "mlink:$code:tut")
            val aKeys = listOf("att:$code", "att:$code:lec", "att:$code:tut", "attpin:$code")
            // a link for "every class" would be shadowed by a lecture or tutorial link already saved: ask which, rather than say Done and change nothing
            val tt = ctx.getSharedPreferences("timetable", Context.MODE_PRIVATE)
            if (bothKinds && kind.isEmpty() && (mKeys.drop(1) + aKeys.drop(1).take(2)).any { !(tt.getString(it, "") ?: "").isBlank() })
                return Reply("$name has a lecture and a tutorial with their own links. Which one is this link for?",
                    suggestions = listOf("$q lecture", "$q tutorial"))
            val meeting = confirmedUndo("Use as Join class link", "Use this as the Join class link for $forWhom?\n${link.url}") { a ->
                val restore = snapshot(a, "timetable", mKeys)
                Timetable.setMeetingLink(a, code, link.url, kind)
                Timetable.changed(a)
                val undo: () -> Unit = { restore(); Timetable.changed(a) }
                undo
            }
            val attendance = confirmedUndo("Use as attendance page", "Use this as the attendance page for $forWhom? It stays your choice over the app's own guess.\n${link.url}") { a ->
                val restore = snapshot(a, "timetable", aKeys)
                Timetable.setAttFor(a, code, kind, link.url)
                Timetable.changed(a)
                val undo: () -> Unit = { restore(); Timetable.changed(a) }
                undo
            }
            // an attendance page must come from the Spectrum site: any other host is only offered as "what is this?"
            val onSpectrum = try { android.net.Uri.parse(link.url).host.equals(android.net.Uri.parse(Prefs(ctx).site).host, true) } catch (_: Exception) { false }
            val linkKind = if (link.kind == OliActions.LinkKind.ATTENDANCE && !onSpectrum) OliActions.LinkKind.UNKNOWN else link.kind
            return when (linkKind) {
                OliActions.LinkKind.MEETING -> Reply("A meeting link for $forWhom. Save it for Join class?\n${link.url}", actions = listOf(meeting))
                OliActions.LinkKind.ATTENDANCE -> Reply("An attendance page for $forWhom. Save it?\n${link.url}", actions = listOf(attendance))
                OliActions.LinkKind.UNKNOWN -> Reply("What is this link for $forWhom?\n${link.url}", actions = listOf(meeting, attendance))
            }
        }
        val want = occ!!
        val options = Catalog.find(ctx, code)?.occs().orEmpty()
        if (options.isNotEmpty() && options.none { it.equals(want, true) })
            return Reply("$name has no Occ $want in the UM list. Its Occs: ${options.joinToString(", ")}.")
        return Reply("Set your Occ for $name to $want? Its UM classes for that Occ replace the old ones.", actions = listOf(
            confirmedUndo("Set Occ $want", "Set your Occ for $name to $want?") { a ->
                val up = code.uppercase(Locale.ROOT)
                // the groups text (tutorial groups, "off"), the confirmed and check flags, and the UM-list classes (all in "manual")
                val restore = snapshots(a, "settings" to listOf("myGroups", "occconf:$up", "occcheck:$up"), "timetable" to listOf("manual"))
                Timetable.setOcc(a, code, want)
                val undo: () -> Unit = { restore(); Timetable.changed(a) }
                undo
            }))
    }

    private fun taskChange(ctx: Context, q: String): Reply {
        val due = Checker.overview(ctx).due
        if (due.isEmpty()) return Reply("There are no tasks in what the app has synced.", source = synced(ctx))
        val words = q.lowercase(Locale.ROOT).split(Regex("""[^a-z0-9]+""")).filter { it.length >= 3 && it !in TASK_FILLER }
        val named = due.filter { d -> words.any { w -> "${d.name} ${d.course}".lowercase(Locale.ROOT).contains(w) } }
        val hide = TASK_HIDE.containsMatchIn(q) && !TASK_DONE.containsMatchIn(q)
        val pick = named.ifEmpty { due }.take(3)
        val acts = pick.map { d ->
            if (hide) confirmedUndo("Hide ${d.name}", "Hide \"${d.name}\"? It leaves Home, Notifications and reminders.") { a ->
                if (d.eventId != 0L) NotifyLog.hideEvent(a, "dl:" + d.eventId, d.name, d.course, d.ts)
                NotifyLog.hideEvent(a, Checker.hiddenNameKey(d.name), d.name, d.course, d.ts)
                val undo: () -> Unit = {
                    if (d.eventId != 0L) NotifyLog.unhideEvent(a, "dl:" + d.eventId)
                    NotifyLog.unhideEvent(a, Checker.hiddenNameKey(d.name))
                }
                undo
            } else doneButton(d, detail = pick.count { it.name == d.name } > 1)
        }
        val what = if (hide) "hide" else "mark as done"
        return Reply(if (named.isEmpty()) "Which task should I $what? Tap one." else "Tap to $what:", source = synced(ctx), actions = acts)
    }

    /** Ticks one deadline after a Yes, by its event and due time; [detail] tells same-named ones apart. */
    private fun doneButton(d: Checker.DueItem, detail: Boolean): Action {
        val label = "Done: ${d.name}" + if (detail) " (${d.course}, ${localDt(d.ts).format(DAY_FMT)} ${hm(d.ts)})" else ""
        return confirmedUndo(label, "Mark \"${d.name}\" (${d.course}) as done? Its reminders stop.") { a ->
            Checker.setTaskDone(a, d.name, true, d.eventId, d.ts)
            val undo: () -> Unit = { Checker.setTaskDone(a, d.name, false, d.eventId, d.ts) }
            undo
        }
    }

    // ------------------------------------------------------------ the to-do list

    private const val TODO_SOURCE = "Your to-do list on this phone"

    private fun isDone(ctx: Context, d: Checker.DueItem) = Checker.isTaskDone(ctx, d.name, d.eventId, d.ts)

    private fun todo(ctx: Context, q: String): Reply? {
        // "add a reminder to my list" stays a reminder
        if (!REMIND.containsMatchIn(q)) OliActions.todoAdd(q)?.let { return todoAdded(ctx, it) }
        if (OliActions.todoList(q)) return todoLeft(ctx)
        return todoTick(ctx, OliActions.todoDone(q) ?: return null)
    }

    /** A button that does its job once: a second tap on an old one changes nothing. */
    private fun once(label: String, run: (Activity) -> Unit): Action {
        var used = false
        return Action(label) { a -> if (!used) { used = true; run(a) } }
    }

    private fun undoButton(undo: (Context) -> Unit) = once("Undo") { a ->
        undo(a)
        android.widget.Toast.makeText(a, "Undone", android.widget.Toast.LENGTH_SHORT).show()
    }

    /** Your own item: added at once, with Undo. */
    private fun todoAdded(ctx: Context, text: String): Reply? {
        val item = Todo.add(ctx, text) ?: return null
        return Reply("Added \"${item.text}\" to your list.", source = TODO_SOURCE, actions = listOf(undoButton { Todo.remove(it, item.id) }))
    }

    private fun tickOwn(ctx: Context, item: Todo.Item): Reply {
        Todo.tick(ctx, item.id)
        return Reply("Ticked off \"${item.text}\".", source = TODO_SOURCE, actions = listOf(undoButton { Todo.untick(it, item.id) }))
    }

    private fun dueDay(ts: Long) = dayLabel(ts).let {
        if (it == "Today" || it == "Tomorrow") it.lowercase() else localDt(ts).format(DAY_FMT)
    }

    /** What is still to do today: the unticked rows of Home's To do card ([TodayList]). */
    internal fun todoLeft(ctx: Context): Reply {
        val now = System.currentTimeMillis() / 1000
        val today = TodayList.of(ctx, now)
        val lines = today.filter { !it.done }.map { t ->
            val d = t.due ?: return@map "• ${t.title}"
            "• ${d.name} (${d.course}), " + if (d.ts <= now) "late" else "due ${dueDay(d.ts)} ${hm(d.ts)}"
        }
        val text = when {
            // not "left today": work due early tomorrow is listed too
            lines.isNotEmpty() -> "${lines.size} ${if (lines.size == 1) "thing" else "things"} to do:\n" + lines.take(12).joinToString("\n") +
                (if (lines.size > 12) "\n…and ${lines.size - 12} more." else "")
            today.isNotEmpty() -> "All done for today."
            else -> "Nothing left to do today."
        }
        return Reply(text, source = "$TODO_SOURCE. ${synced(ctx)}")
    }

    /**
     * "done with X": your own item is ticked at once; a deadline, or a choice between several matches, waits for a tap.
     * Null when nothing on the list is called that, so the other answers can try.
     */
    private fun todoTick(ctx: Context, what: String): Reply? {
        val mine = Todo.today(Todo.all(ctx), LocalDate.now(zone())).filter { OliActions.namesTask(what, it.text) }
        val work = (Checker.lateDue(ctx, System.currentTimeMillis() / 1000) + Checker.overview(ctx).due)
            .filter { OliActions.namesTask(what, "${it.name} ${it.course}") }
        val openMine = mine.filter { it.ticked == null }
        val openWork = work.filter { !isDone(ctx, it) }
        val n = openMine.size + openWork.size
        if (n == 0) {
            val name = mine.firstOrNull()?.text ?: work.firstOrNull()?.name ?: return null
            return Reply("\"$name\" is already ticked off.", source = TODO_SOURCE)
        }
        if (n == 1 && openMine.size == 1) return tickOwn(ctx, openMine[0])
        val buttons = openWork.map { doneButton(it, detail = n > 1) } +
            openMine.map { item -> once("Done: ${item.text}") { a -> sayAfterTap(a, tickOwn(a, item)) } }
        return Reply(if (n == 1) "Tap to mark it done:" else "Which one did you finish? Tap it." +
            (if (n > 4) " There are $n; say more of its name to see the others." else ""), source = TODO_SOURCE, actions = buttons.take(4))
    }

    private val SETTING_Q = Regex("""\b(settings?|tetapan)\b""", RegexOption.IGNORE_CASE)

    /** Settings sections by what people call them: (words, section key in SettingsActivity, name shown). */
    private val SETTING_TOPICS = listOf(
        Triple("quiet|silent|dnd|disturb|senyap", "quiet hours", "Quiet hours"),
        Triple("morning|afternoon|summary|daily|umbrella|rain", "daily messages", "Daily messages"),
        Triple("deadline|hidden", "deadlines", "Deadlines and tests"),
        Triple("attendance|occ|class|lecturer", "yourclasses", "Classes"),
        Triple("online|in.?person|physical", "inperson", "Classes"),
        Triple("shuttle|bus|home stop|leave.?by", "shuttle", "UM shuttle"),
        Triple("link", "umlinks", "Links"),
        Triple("dark|light|theme|colou?r|text size|font|contrast|appearance|accessib", "appearance", "Look and text size"),
        Triple("check every|interval|poll|background|refresh|how often", "background checks", "Background checks"),
        Triple("account|profile|site url|log ?in|log ?out", "profile", "Profile"),
        Triple("update|version|battery|alarm|test notif|diagnostic|export|import|backup|permission", "app & maintenance", "App & maintenance"),
        Triple("feedback|guide|tour|help", "help & feedback", "Help & feedback"),
    ).map { Triple(Regex("""\b(""" + it.first + """)""", RegexOption.IGNORE_CASE), it.second, it.third) }

    private fun settingFor(q: String): Reply {
        val hit = SETTING_TOPICS.firstOrNull { it.first.containsMatchIn(q) }
        val open = Action(if (hit != null) "Open ${hit.third}" else "Open Settings") { a ->
            a.startActivity(Intent(a, SettingsActivity::class.java).apply { hit?.let { putExtra(SettingsActivity.EXTRA_OPEN, it.second) } })
        }
        return Reply(if (hit != null) "That is in Settings → ${hit.third}. Tap to open it." else "Tap to open Settings. Each part is a section you can open; tell me what it is for and I will point to it.",
            actions = listOf(open))
    }

    private val COURSE_PAGE = Regex("""\b(course\s*page|page\s+(for|of)|halaman\s+(kursus|subjek))\b""", RegexOption.IGNORE_CASE)

    /** The course page (classes, links, deadlines, materials) of each course named; none named: a button per course. */
    private fun coursePage(ctx: Context, q: String): Reply {
        val all = Checker.overview(ctx).classes.distinctBy { it.code.ifEmpty { it.course } }
        if (all.isEmpty()) return Reply("I don't have your courses yet. They appear after the app's first check of Spectrum.")
        val named = all.filter { c -> val k = c.code.ifEmpty { c.course }; k.length >= 3 && (q.contains(k, true) || namesShort(ctx, k, q)) }
        return Reply(if (named.isEmpty()) "Which course? Tap one." else "Each course page has its classes, links, deadlines and materials.",
            actions = named.ifEmpty { all }.take(4).map { courseAction(ctx, it) })
    }

    // "set me an reminder tomorrow 830am …" fell through to tomorrow's classes (ticket SN-WFWLJ): "set me a/an reminder",
    // "set reminder", "create/make a reminder" and "reminder to/at" are reminders too
    // "add an event …", "create a meeting …" too (SN-JKRX3, SN-UQ43P), but not "any new events?"
    internal val REMIND = Regex("""\b(remind me|(set|add|create|make)( me)? (a |an )?reminder|reminder (on|for|to|at))\b|""" +
        """\b(?:add|create|make|set|schedule|tambah|buat)\s+(?:me\s+)?(?:a\s+|an\s+|one\s+)?(?:new\s+)?(?:event|appointment|meeting|acara|temujanji|mesyuarat)\b""", RegexOption.IGNORE_CASE)
    // "9am", "9.30pm", "14:00 pm" and, without the colon, "830am"; "0830" and "1430h" on a 24-hour clock (not "2026", a year)
    internal val CLOCK = Regex("""\b\d{1,2}(?:[:.]?\d{2})?\s*(?:am|pm)\b|\b0\d[0-5]\d\b|\b(?:[01]\d|2[0-3])[0-5]\d\s*(?:h|hrs?)\b""", RegexOption.IGNORE_CASE)
    private val REMIND_TASK = Regex("""\b(?:reminder|remind me)\b.*?\bto\s+(.+)$""", RegexOption.IGNORE_CASE)

    /** What to be reminded of, from the words after "to" ("… tomorrow 830am to submit the tutorial 6b"); null if none. */
    internal fun reminderTask(q: String): String? {
        val t = REMIND_TASK.find(q.trim().trimEnd('.', '!', '?'))?.groupValues?.get(1) ?: return null
        val cleaned = t.replace(CLOCK, " ").replace(Regex("""\b(at|on|by)\s*$""", RegexOption.IGNORE_CASE), " ")
            .let { TRAILING_DAY.find(it)?.let { m -> it.substring(0, m.range.first) } ?: it }
            .replace(Regex("""\s+"""), " ").trim().removeSuffix(" at").trim()
        return cleaned.ifEmpty { null }
    }
    private val EVENT_NAME = Regex("""\bevent\s*:\s*([^,.\n]+)""", RegexOption.IGNORE_CASE)
    private val MONTHS = listOf("jan", "feb", "mar", "apr", "may", "jun", "jul", "aug", "sep", "oct", "nov", "dec")
    private val ABS_DATE = Regex("""\b(\d{1,2})(?:st|nd|rd|th)?\s+(jan|feb|mar|apr|may|jun|jul|aug|sep|oct|nov|dec)[a-z]*\.?(?:,?\s+(20\d\d))?\b""", RegexOption.IGNORE_CASE)

    /** "14 nov 2026", "3rd December": that date; without a year, the next one still to come. */
    fun absDate(text: String, today: LocalDate = LocalDate.now(zone())): LocalDate? {
        val m = ABS_DATE.find(text) ?: return null
        val month = MONTHS.indexOf(m.groupValues[2].lowercase(Locale.ROOT)) + 1
        val y = m.groupValues[3].toIntOrNull()
        return try {
            val d = LocalDate.of(y ?: today.year, month, m.groupValues[1].toInt())
            if (y == null && d.isBefore(today)) d.plusYears(1) else d
        } catch (e: java.time.DateTimeException) { null }
    }

    private val TRAILING_DAY =Regex("""\s+((?:on\s+)?(?:today|tonight|tomorrow|the day after tomorrow|this weekend|next week|""" +
        """(?:next\s+|this\s+)?(?:mon|tue|wed|thu|fri|sat|sun)[a-z]*))$""", RegexOption.IGNORE_CASE)

    private fun coursePageAction(ctx: Context, p: Parsed): List<Action> {
        val c = Checker.overview(ctx).classes.firstOrNull { matchesCourse(ctx, it, p.slots["COURSE"]) && p.slots["COURSE"] != null } ?: return emptyList()
        return listOf(courseAction(ctx, c, "Course page"))
    }

    init {
        // the pure parts, checked once when the assistant first loads. A failed check only logs: thrown here it would break Oli for every user
        // on their own thread, so that the screen that first asks for Oli does not wait for them
        Thread { try {
        val mon = LocalDate.of(2026, 11, 2)
        check(dates("tomorrow", mon) == mon.plusDays(1) to mon.plusDays(1))
        check(dates("friday", mon).first == LocalDate.of(2026, 11, 6))
        check(dates("next monday", mon).first == LocalDate.of(2026, 11, 9))
        check(dates("monday", mon).first == mon)
        check(dates("next week", mon) == LocalDate.of(2026, 11, 9) to LocalDate.of(2026, 11, 15))
        check(minutes("9.30pm") == 21 * 60 + 30 && minutes("12am") == 0 && minutes("14:00") == 14 * 60 && minutes("25:00") == null)
        check(fromTo("bus from KK12 to FSKTM by 10am") == "KK12" to "FSKTM")
        check(fromTo("how do I get to the library from Za'ba?") == "Za'ba" to "the library")
        check(fromTo("bus to UM Central") == null to null)
        check(WEATHER.containsMatchIn("will it rain tomorrow?") && !WEATHER.containsMatchIn("when is my next class"))
        check(WEATHER.containsMatchIn("if i need to bring an umbrealla") && WEATHER.containsMatchIn("perlu bawa payung?") && !WEATHER.containsMatchIn("bus to KK12"))
        check(CARE.containsMatchIn("I'm so stressed about exams") && !CARE.containsMatchIn("what's due this week"))
        check(JOKE.containsMatchIn("tell me a joke") && THANKS.matches("thank you so much") && !THANKS.matches("thanks, when is my class"))
        check(SONG.containsMatchIn("play me a song") && SONG.containsMatchIn("suggest some music") && SONG.containsMatchIn("got lagu?") &&
            !SONG.containsMatchIn("remind me to play music at 8pm") && !SONG.containsMatchIn("when is my next class") &&
            SONG.containsMatchIn("Another kind of song") && !SONG.containsMatchIn("when is my music class?") &&
            !SONG.containsMatchIn("is my lecture about music?") && !SONG.containsMatchIn("any exams for music?"))
        check(REST.containsMatchIn("how long is my rest time") && REST.containsMatchIn("how much free time do i have") && REST.containsMatchIn("when am i free") &&
            !REST.containsMatchIn("when is my next class") && !REST.containsMatchIn("bus to FSKTM"))
        check(isGreeting("hi hows the day") && isGreeting("Good morning Oli!") && isGreeting("hello, how are you?") &&
            !isGreeting("hi what's my next class") && !isGreeting("history class"))
        check(isGreeting("hey there") && isGreeting("Hello there!") && !isGreeting("is there class today"))
        check(dates(DATE_WORDS.find("list my class in monday")?.value, mon) == mon to mon)
        check(LOGIN.containsMatchIn("help me to login") && LOGIN.containsMatchIn("how to sign in") && !LOGIN.containsMatchIn("remind me to submit the logbook"))
        val devfest ="help me to set reminder on 14 nov 2026, event: dev fest 2026, at sunway university, time: 9am - 5pm remind me 2days before"
        check(absDate(devfest, mon) == LocalDate.of(2026, 11, 14) && absDate("3rd jan", mon) == LocalDate.of(2027, 1, 3) && absDate("31 feb", mon) == null)
        check(minutes(CLOCK.find(devfest)?.value) == 9 * 60 && EVENT_NAME.find(devfest)?.groupValues?.get(1)?.trim() == "dev fest 2026")
        check(ReminderRules.OFFSET.find(devfest)?.groupValues?.get(1) == "2" && REMIND.containsMatchIn("remind me 2days before") && !REMIND.containsMatchIn("what are my reminders"))
        check(DUE.containsMatchIn("deadline for next week?") && DUE.containsMatchIn("what's due tomorrow") && !DUE.containsMatchIn("when is my next class"))
        check(DATE_WORDS.find("deadline for next week?")?.value == "next week" && DATE_WORDS.find("anything due on wednesday")?.value == "wednesday")
        LocalDate.of(2026, 11, 7).let { sat -> check(dates("this week", sat) == (sat to sat.plusDays(6))) }
        check(NEXT_UP.containsMatchIn("what are my next event") && NEXT_UP.containsMatchIn("what's next") && !NEXT_UP.containsMatchIn("next week deadlines"))
        check(NEAREST.containsMatchIn("where is my nearest bus stop") && NEAREST.containsMatchIn("any bus stop near me") && !NEAREST.containsMatchIn("bus to FSKTM"))
        check(TRAILING_DAY.find("call mum tomorrow")?.groupValues?.get(1) == "tomorrow" && TRAILING_DAY.find("print notes") == null)
        check(LECTURER.containsMatchIn("who are my professor for cso") && LECTURER.containsMatchIn("who teaches HCI") &&
            !LECTURER.containsMatchIn("my tutorial on friday") && !LECTURER.containsMatchIn("open my profile"))
        check(DATE_WORDS.containsMatchIn("my friday class?") && CLASS_WORD.containsMatchIn("my friday class?"))
        check(TO_DEV.containsMatchIn("send previous question to developer") && !TO_DEV.containsMatchIn("remind me to send the report"))
        check(HOLIDAY.containsMatchIn("when is my holiday?") && HOLIDAY.containsMatchIn("cuti bila") && HOLIDAY.containsMatchIn("when is sem break") &&
            !HOLIDAY.containsMatchIn("how long is my break") && !HOLIDAY.containsMatchIn("when is my next class"))
        check(ATTEND.containsMatchIn("give me the attendance link for monday classes") && !ATTEND.containsMatchIn("my assignment"))
        check("fop" in initials("Fundamentals Of Programming") && "cso" in initials("Computer Systems And Organization") &&
            "cm" in initials("Computing Mathematics I") && "hci" in initials("Human Computer Interaction") && initials("Programming").isEmpty())
        check(MATERIAL.containsMatchIn("i want to see material for cso?") && MATERIAL.containsMatchIn("lecture slides for fop") &&
            MATERIAL.containsMatchIn("cso notes") && !MATERIAL.containsMatchIn("show my notifications") && !MATERIAL.containsMatchIn("when is my next class"))
        check(WHERE_IS.find("where are fsktm")?.groupValues?.get(1) == "fsktm" && WHERE_IS.find("where is the KK12?")?.groupValues?.get(1) == "KK12")
        check(SETTING_Q.containsMatchIn("where is the setting for dark mode") && !SETTING_Q.containsMatchIn("when is my next class") &&
            SETTING_TOPICS.first { it.first.containsMatchIn("setting for quiet hours") }.second == "quiet hours" &&
            COURSE_PAGE.containsMatchIn("course page for wix1001") && !COURSE_PAGE.containsMatchIn("materials for cso"))
        check(TASK_DONE.containsMatchIn("mark quiz 2 as done") && TASK_HIDE.containsMatchIn("hide my quiz") && !TASK_DONE.containsMatchIn("when is my quiz due") &&
            LINK_WORD.containsMatchIn("give me maya link") && !LINK_WORD.containsMatchIn("when is my next class"))
        check(CRY_HELP.containsMatchIn("tolong!") && CRY_HELP.containsMatchIn("tolong saya") && !CRY_HELP.containsMatchIn("tolong ingatkan saya hantar report") &&
            DANGER.containsMatchIn("ada ular dalam bilik") && !DANGER.containsMatchIn("tolong ingatkan saya hantar report esok"))
        check(SET_MODE.containsMatchIn("set fop to online and cso to offline") && MODE_WORD.replace("a offline b in person c", "x") == "a x b x c")
        check(NEXT_CLASS.containsMatchIn("my next class for cso") && !NEXT_CLASS.containsMatchIn("classes on friday"))
        check(AFTER_CLASS.containsMatchIn("after the lecture, what is the class") && AFTER_CLASS.containsMatchIn("what do i have after this class") &&
            !AFTER_CLASS.containsMatchIn("what is my next class") && !AFTER_CLASS.containsMatchIn("deadline after the lab"))
        check(DATE_OK.containsMatchIn("next week") && !DATE_OK.containsMatchIn("physical") && HOLIDAY.containsMatchIn("when is mid semester break?") && HANTAR.containsMatchIn("slides perlu hantar"))
        check(SCHOOLWORK.containsMatchIn("do my essay") && SCHOOLWORK.containsMatchIn("write the lab report for me") && !SCHOOLWORK.containsMatchIn("when is my essay due"))
        check(tokens("Bus from KK12 to FSKTM by 10 am, WIX1001!").map { it.second } == listOf("bus", "from", "kk12", "to", "fsktm", "by", "<time>", "<code>"))
        } catch (e: Exception) { Log.e("Assistant", "self-check failed", e) } }.start()
    }
}
