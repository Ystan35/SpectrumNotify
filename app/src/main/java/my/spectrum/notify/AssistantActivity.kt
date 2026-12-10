package my.spectrum.notify

import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Bundle
import android.view.Gravity
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Toast

/**
 * Ask: a chat with the on-device assistant (Assistant.kt). Questions and answers stay on this screen only and are
 * gone when it closes (rule 8). Opened from the chat button in Home's header.
 */
class AssistantActivity : BaseActivity() {
    private lateinit var col: LinearLayout
    private lateinit var scroll: ScrollView
    private lateinit var input: android.widget.EditText
    private var mic: ImageButton? = null
    private var voice: Voice? = null
    private var before = ""                 // the box before listening: kept, and restored when nothing was heard
    private var downAt = 0L
    private var skipUp = false              // this press only cancelled or asked for the microphone
    private var pulse: android.animation.Animator? = null

    /**
     * The last few messages, in process memory only (rule 8: never written to disk). A mistaken back-press,
     * rotation or a switch away and back within KEEP_MS shows them again; when the process dies, so do they.
     */
    private class Msg(
        val mine: Boolean, val text: String, val source: String = "",
        /** Oli's whole reply and the question it answered, so a re-shown answer keeps its buttons (Open Timetable, Wrong answer?). */
        val reply: Assistant.Reply? = null, val asked: String? = null,
    )
    private companion object {
        val history = ArrayList<Msg>()
        var lastQ: String? = null          // the last question, for follow-ups
        var askFromTo: String? = null      // Oli just asked "Where from?"
        var at = 0L
        const val KEEP_MS = 10 * 60 * 1000L
        const val HINT = "Ask Oli a question"   // fits at large text; the welcome lists the topics (D7)
        const val REQ_MIC = 7
        var micDenied = false              // refused once: with "don't ask again" the next press points to Settings
        fun trim() { while (history.size > 6) history.removeAt(0) }
        fun add(m: Msg) { history.add(m); at = System.currentTimeMillis(); trim() }
    }

    override fun onResume() {
        super.onResume()
        recreateIfLookChanged()
        mic?.visibility = if (Prefs(this).voiceInput) View.VISIBLE else View.GONE
    }

    // never listening in the background (this also covers rotation: the new screen starts idle)
    override fun onPause() {
        super.onPause()
        cancelVoice()
    }

    override fun onDestroy() {
        voice?.cancel()
        super.onDestroy()
    }

    /** Press starts listening. Released after a long press: stop, the text goes into the box. A short tap: it ends by itself. */
    @android.annotation.SuppressLint("ClickableViewAccessibility")   // TalkBack clicks reach the click listener
    private fun micTouch(v: View, ev: MotionEvent): Boolean {
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                v.drawableHotspotChanged(ev.x, ev.y)
                v.isPressed = true
                downAt = ev.eventTime
                skipUp = if (voice != null) { cancelVoice(); true } else !listen("Listening… release when done")
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                v.isPressed = false
                val vc = voice
                if (!skipUp && vc != null) {
                    if (ev.actionMasked == MotionEvent.ACTION_CANCEL || ev.eventTime - downAt >= ViewConfiguration.getLongPressTimeout()) vc.stop()
                    else input.hint = "Listening…"
                }
            }
        }
        return true
    }

    /** Starts listening, or first asks for the microphone; false when it did not start. */
    private fun listen(hint: String): Boolean {
        if (!micAllowed()) return false
        before = input.text.toString()
        val v = Voice(this,
            onPartial = { fill(Voice.join(before, it)) },
            onFinal = { micDone(); fill(Voice.join(before, it)); input.announceForAccessibility("Added to the message. Tap Send to ask Oli.") },
            onError = { code -> micDone(); fill(before); Voice.errorText(code)?.let { Toast.makeText(this, it, Toast.LENGTH_LONG).show() } })
        voice = v
        try {
            v.start()
        } catch (_: Exception) {
            v.cancel()  // the recognizer may exist already: destroy it
            voice = null
            Toast.makeText(this, Voice.errorText(-1), Toast.LENGTH_LONG).show()
            return false
        }
        micLook(true)
        input.hint = hint
        return true
    }

    /** Text in the box, cursor at the end; the keyboard is not opened. */
    private fun fill(text: String) {
        input.setText(text)
        input.setSelection(input.length())
    }

    /** Drops the listen and puts the box back as it was. */
    private fun cancelVoice() {
        val v = voice ?: return
        v.cancel()
        micDone()
        fill(before)
    }

    private fun micDone() {
        voice = null
        micLook(false)
        input.hint = HINT
    }

    /** Idle: a quiet round button. Listening: red and pulsing. */
    private fun micLook(on: Boolean) {
        val m = mic ?: return
        val fillC = if (on) Ui.RED else Ui.BAR
        m.background = roundBg(fillC, if (on) Ui.RED else Ui.BORDER_STRONG, this, Radius.PILL)
        m.setColorFilter(if (on) onFill(Ui.RED) else Ui.TEXT)
        m.contentDescription = if (on) "Stop listening" else "Hold to talk to Oli"
        pulse?.cancel()
        pulse = null
        m.scaleX = 1f; m.scaleY = 1f; m.alpha = 1f
        if (on) pulse = android.animation.ObjectAnimator.ofPropertyValuesHolder(m,
            android.animation.PropertyValuesHolder.ofFloat(View.ALPHA, 1f, 0.7f),
        ).apply {
            duration = 600
            repeatCount = android.animation.ValueAnimator.INFINITE
            repeatMode = android.animation.ValueAnimator.REVERSE
            start()
        }
    }

    /** True when the microphone may be used; otherwise says why and asks (or points to Settings after "don't ask again"). */
    private fun micAllowed(): Boolean {
        val perm = android.Manifest.permission.RECORD_AUDIO
        if (checkSelfPermission(perm) == PackageManager.PERMISSION_GRANTED) return true
        val dlg = android.app.AlertDialog.Builder(this, Ui.dialogTheme).setTitle("Microphone")
        if (micDenied && !shouldShowRequestPermissionRationale(perm)) {
            dlg.setMessage("Microphone access is off for Spectrum Notify. Turn it on in the app's settings, under Permissions.")
                .setPositiveButton("Open settings") { _, _ ->
                    try { startActivity(Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", packageName, null))) } catch (_: Exception) { }
                }
        } else {
            dlg.setMessage("Oli needs the microphone only while you hold the button.")
                .setPositiveButton("Continue") { _, _ -> requestPermissions(arrayOf(perm), REQ_MIC) }
        }
        dlg.setNegativeButton("Not now", null).show()
        return false
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        // empty: the dialog was interrupted, not a refusal
        if (requestCode != REQ_MIC || grantResults.isEmpty()) return
        val ok = grantResults[0] == PackageManager.PERMISSION_GRANTED
        micDenied = !ok
        Toast.makeText(this, if (ok) "Microphone on. Hold the mic and speak." else "No microphone access. You can still type your question.", Toast.LENGTH_LONG).show()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        col = screen("Oli")
        scroll = col.parent as ScrollView
        val root = scroll.parent as LinearLayout

        val bar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            isBaselineAligned = false   // baseline alignment pushed the box down and cut off its bottom edge
            // room below the field so its bottom border is never cut off by the disclaimer under the bar
            setPadding(dp(12), dp(8), dp(8), dp(8))
            setBackgroundColor(Ui.BG)
            clipChildren = false
            clipToPadding = false
        }
        input = bar.field("", HINT).apply {
            imeOptions = EditorInfo.IME_ACTION_SEND
            maxLines = 1   // ellipsize on an EditText only applies to a single line
            ellipsize = android.text.TextUtils.TruncateAt.END   // a long placeholder ends in "…" instead of being cut mid-letter at large text
            setOnEditorActionListener { _, id, ev ->
                if (id == EditorInfo.IME_ACTION_SEND || ev?.keyCode == KeyEvent.KEYCODE_ENTER) { send(); true } else false
            }
        }
        (input.layoutParams as? LinearLayout.LayoutParams)?.let { it.width = 0; it.weight = 1f; it.topMargin = 0 } ?: run {
            input.layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        // push to talk: hidden when the phone has no speech service (and by the Settings switch, in onResume)
        if (Voice.available(this)) mic = ImageButton(this).apply {
            setImageResource(R.drawable.ic_mic)
            pressRipple(Radius.PILL, Ui.TEXT)
            // TalkBack's double tap is a click without touch events: tap mode, a second one cancels
            setOnClickListener { if (voice != null) cancelVoice() else listen("Listening…") }
            setOnTouchListener { v, ev -> micTouch(v, ev) }
        }.also {
            bar.addView(it, LinearLayout.LayoutParams(dp(Ui.touch(48)), dp(Ui.touch(48))).apply { leftMargin = dp(8) })
        }
        micLook(false)
        bar.addView(ImageButton(this).apply {
            setImageResource(R.drawable.ic_arrow_up)
            setColorFilter(onFill(Ui.SIGNAL))
            background = roundBg(Ui.SIGNAL, Ui.SIGNAL, this@AssistantActivity, Radius.PILL)
            contentDescription = "Send question"
            pressRipple(Radius.PILL, onFill(Ui.SIGNAL))
            setOnClickListener { send() }
        }, LinearLayout.LayoutParams(dp(Ui.touch(48)), dp(Ui.touch(48))).apply { leftMargin = dp(8) })
        root.addView(bar, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        // always in view under the box, not one message that scrolls away
        root.addView(tv("Oli is an AI assistant and can make mistakes. Check important details on Spectrum.", Type.CAPTION, Ui.DIM).apply {
            gravity = Gravity.CENTER
            setPadding(dp(16), dp(4), dp(16), dp(10))
            setBackgroundColor(Ui.BG)
        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))

        // a chat re-opened within KEEP_MS continues where it left off; older or first-open starts fresh
        val keep = System.currentTimeMillis() - at < KEEP_MS
        if (!keep) { history.clear(); lastQ = null; askFromTo = null }
        show(Assistant.Reply(
            "Hi, I'm Oli! Ask me about your classes, deadlines, reminders or the UM shuttle. I answer only from what this app has synced, " +
                "and our chat stays on this phone.",
            suggestions = Assistant.EXAMPLES.take(4)))
        if (keep) for (m in history) if (m.mine) bubble(m.text, mine = true)
        else show(m.reply ?: Assistant.Reply(m.text, source = m.source), m.asked, restored = true)
        intent.getStringExtra("q")?.let { ask(it) }
    }

    private fun send() {
        // Send while listening sends what is in the box now; a late result must not refill it
        voice?.let { it.cancel(); micDone() }
        val q = input.text.toString().trim()
        if (q.isEmpty()) return
        input.setText("")
        ask(q)
    }

    private fun ask(q: String) {
        val mine = bubble(q, mine = true)
        val wait = bubble("Oli is thinking…", mine = false)
        val prev = lastQ
        // the answer to "Where from?": "kk10" or "from kk10" becomes "from kk10 to kps"
        val dest = askFromTo
        val asked = if (dest != null && !Regex("""\bto\b""", RegexOption.IGNORE_CASE).containsMatchIn(q))
            (if (q.trim().startsWith("from ", true)) q.trim() else "from ${q.trim()}") + " to $dest" else q
        Thread {
            val r = Assistant.answer(this, asked, prev)
            runOnUiThread {
                if (isFinishing) return@runOnUiThread
                col.removeView(wait)
                // a password is never kept, not even as context
                lastQ = if (r.maskQuestion) null else asked
                askFromTo = r.askFromTo
                if (r.maskQuestion) mine.text = "•••••• (hidden: it looked like a password)"
                add(Msg(true, if (r.maskQuestion) "••••••" else asked))
                add(Msg(false, r.text, r.source, r, if (r.maskQuestion) null else asked))
                show(r, if (r.maskQuestion) null else asked)
                // a colour-mode change from Oli: the chat redraws in the new colours (it keeps its messages)
                recreateIfLookChanged()
            }
        }.start()
    }

    private fun bubble(text: String, mine: Boolean): android.widget.TextView {
        val t = tv(text, Type.BODY_L, if (mine) onFill(Ui.SIGNAL) else Ui.TEXT).apply {
            setPadding(dp(14), dp(10), dp(14), dp(10))
            background = roundBg(if (mine) Ui.SIGNAL else Ui.BAR, if (mine) Ui.SIGNAL else Ui.BORDER, this@AssistantActivity, Radius.MD)
            setTextIsSelectable(!mine)
        }
        col.addView(t, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            gravity = if (mine) Gravity.END else Gravity.START
            topMargin = dp(10)
            if (mine) leftMargin = dp(48) else rightMargin = dp(32)
        })
        scrollDown()
        return t
    }

    /** Oli's own follow-up message, for example "Done." with an Undo button. */
    fun say(r: Assistant.Reply) = show(r)

    /** Says [r] and keeps it in the chat history, so it is still there after the screen redraws (colour mode Undo / Redo). */
    fun sayAndKeep(r: Assistant.Reply) {
        add(Msg(false, r.text, r.source, r, null))
        show(r)
    }

    /** [asked] = the question this answers, for the small "wrong answer?" link; null for Oli's own follow-ups and hidden questions. */
    /** List lines ("• …") wrap under their text, not under the bullet (D8). */
    private fun hangingBullets(text: String, paint: android.text.TextPaint): CharSequence {
        if ("• " !in text) return text
        val out = android.text.SpannableStringBuilder(text)
        val indent = paint.measureText("• ").toInt()
        var at = 0
        for (line in text.split("\n")) {
            if (line.startsWith("• ")) out.setSpan(android.text.style.LeadingMarginSpan.Standard(0, indent), at, at + line.length,
                android.text.Spanned.SPAN_INCLUSIVE_EXCLUSIVE)
            at += line.length + 1
        }
        return out
    }

    private fun show(r: Assistant.Reply, asked: String? = null, restored: Boolean = false) {
        // red only for an emergency; a caring reply's counselling number stays calm
        val alarm = r.numbers.any { it.second == "999" }
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14), dp(10), dp(14), dp(12))
            background = roundBg(Ui.BAR, if (alarm) Ui.RED else Ui.BORDER, this@AssistantActivity, Radius.MD)
        }
        box.addView(tv("", Type.BODY_L, Ui.TEXT).apply { text = hangingBullets(r.text, paint); setTextIsSelectable(true) })
        if (r.source.isNotEmpty()) box.addView(tv(r.source, Type.CAPTION, Ui.DIM).apply { setPadding(0, dp(6), 0, 0) })
        fun add(v: View) = box.addView(v, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(8) })

        // rule 9: tap to dial (the phone app opens with the number; nothing is called by itself)
        for ((who, num) in r.numbers) add(button("Call $who  $num", if (alarm) Emphasis.PRIMARY else Emphasis.SECONDARY, if (alarm) Ui.RED else Ui.CYAN) { dial(num) })
        if (r.moreNumbers.isNotEmpty()) {
            val more = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; visibility = View.GONE }
            for ((who, num) in r.moreNumbers) more.addView(button("$who  $num", Emphasis.SECONDARY) { dial(num) },
                LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(6) })
            add(button("More numbers", Emphasis.TERTIARY) { more.visibility = View.VISIBLE }.also { b -> b.tag = more })
            box.addView(more)
        }
        // a re-shown answer (after a colour-mode switch or rotation) does not offer a reminder that may already be saved or cancelled
        (if (restored) null else r.confirm)?.let { e ->
            val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            row.addView(button("Add reminder", Emphasis.PRIMARY, Ui.SIGNAL) {
                Events.save(this, e)
                row.visibility = View.GONE
                show(Assistant.Reply("Added. I'll remind you then. You can change or delete it in Timetable.", source = "Your reminders on this phone"))
            })
            row.addView(button("Cancel", Emphasis.TERTIARY) { row.visibility = View.GONE; show(Assistant.Reply("Okay, nothing added.")) })
            add(row)
        }
        // actions (and the confirmed/undo ones) stay on a re-shown answer: Oli's applied flag stops a second run.
        // Side by side, wrapping to a new line only when they don't fit (they were one per line, Q5)
        if (r.actions.isNotEmpty()) add(FlowRow(this, dp(8)).apply {
            for (a in r.actions) addView(button(a.label, Emphasis.SECONDARY) { a.run(this@AssistantActivity) })
        }.also { it.layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT) })
        if (!restored && r.suggestions.isNotEmpty()) {
            val chips = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
            for (s in r.suggestions) chips.addView(chip(s, false) { ask(s) },
                LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(6) })
            add(chips)
        }
        // rule 11: only when the user taps, and they see the ticket before it is sent
        r.feedback?.let { q ->
            add(button("Send to the developer", Emphasis.TERTIARY) {
                FeedbackActivity.open(this, "question", "The assistant couldn't answer: \"$q\"")
            })
        }
        // ticket SN-TTW9E: every reply (except emergencies) gets the wrong-answer link under the box, left-aligned
        val side = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        side.addView(box, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        // under each reply: Ask AI again (with a key), Copy, and thumbs; thumbs down is the old "Wrong answer?" (Q5, ticket SN-TTW9E)
        if (!alarm && asked != null) side.addView(replyFooter(r, asked),
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        // Oli's avatar beside each reply
        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        row.addView(avatar(), LinearLayout.LayoutParams(dp(36), dp(36)).apply { rightMargin = dp(8); topMargin = dp(2) })
        row.addView(side,LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        col.addView(row, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            topMargin = dp(10); rightMargin = dp(8)
        })
        scrollDown()
        if (!restored) box.announceForAccessibility(r.text)
        if (!restored && !alarm && asked != null) maybeAskHowOliIsDoing(asked, r.text)
    }

    /** Ask AI again, Copy, thumbs up and thumbs down under a reply. Nothing is sent unless the user sends a ticket. */
    private fun replyFooter(r: Assistant.Reply, asked: String): View {
        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        fun icon(res: Int, desc: String, onTap: (android.widget.ImageButton) -> Unit) = android.widget.ImageButton(this).apply {
            setImageResource(res); setColorFilter(Ui.DIM)
            background = rippleBg(0, 0, this@AssistantActivity, Radius.PILL)
            contentDescription = desc
            setOnClickListener { onTap(this) }
        }.also { row.addView(it, LinearLayout.LayoutParams(dp(Ui.touch(48)), dp(Ui.touch(48)))) }
        if (Prefs(this).aiKey.isNotEmpty() && !Assistant.fromAi(r)) row.addView(button("Ask AI again", Emphasis.TERTIARY) { askAiAgain(asked) },
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { marginEnd = dp(4) })
        icon(R.drawable.ic_copy, "Copy the answer") {
            (getSystemService(CLIPBOARD_SERVICE) as android.content.ClipboardManager).setPrimaryClip(android.content.ClipData.newPlainText("Oli", r.text))
            Toast.makeText(this, "Copied", Toast.LENGTH_SHORT).show()
        }
        lateinit var down: android.widget.ImageButton
        val up = icon(R.drawable.ic_thumb_up, "Good answer") { b ->
            b.setColorFilter(Ui.CYAN); b.isEnabled = false; down.isEnabled = false
            b.contentDescription = "Good answer, thanks for telling"
            getSharedPreferences("ui", MODE_PRIVATE).let { it.edit().putInt("oliGood", it.getInt("oliGood", 0) + 1).apply() }
            Toast.makeText(this, "Thanks!", Toast.LENGTH_SHORT).show()
        }
        down = icon(R.drawable.ic_thumb_down, "Wrong answer? Tell the developer") {
            FeedbackActivity.open(this, "question", "The assistant answered wrongly.\nI asked: \"$asked\"\nIt said: \"${r.text.take(300)}\"")
        }
        return row
    }

    private fun askAiAgain(q: String) {
        val wait = bubble("Asking your AI…", mine = false)
        Thread {
            val r = Assistant.askAiAgain(this, q)
            runOnUiThread {
                if (isFinishing) return@runOnUiThread
                col.removeView(wait)
                if (r == null) { Toast.makeText(this, "The AI didn't answer. Check Settings → AI assistant.", Toast.LENGTH_LONG).show(); return@runOnUiThread }
                add(Msg(false, r.text, r.source, r, q))
                show(r, q)
            }
        }.start()
    }

    /**
     * Now and then (after at least 12 answers, and at most every 14 days) a small "How is Oli doing?" with Bad, Fine
     * and Good. Bad opens a feedback ticket with the question and answer attached (switchable); the others only say thanks.
     */
    private fun maybeAskHowOliIsDoing(asked: String, answer: String) {
        val sp = getSharedPreferences("ui", MODE_PRIVATE)
        val n = sp.getInt("oliAnswers", 0) + 1
        val now = System.currentTimeMillis()
        if (n < 12 || now - sp.getLong("oliAskedAt", 0L) < 14 * 86_400_000L) { sp.edit().putInt("oliAnswers", n).apply(); return }
        sp.edit().putInt("oliAnswers", 0).putLong("oliAskedAt", now).apply()
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14), dp(8), dp(8), dp(10))
            background = roundBg(Ui.RAISED, Ui.BORDER, this@AssistantActivity, Radius.MD)
        }
        val head = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        head.addView(tv("How is Oli doing?", Type.BODY, Ui.TEXT, true), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        head.addView(android.widget.ImageButton(this).apply {
            setImageResource(R.drawable.ic_close); setColorFilter(Ui.DIM)
            background = rippleBg(0, 0, this@AssistantActivity, Radius.PILL)
            contentDescription = "Not now"
            setOnClickListener { col.removeView(card) }
        }, LinearLayout.LayoutParams(dp(Ui.touch(48)), dp(Ui.touch(48))))
        card.addView(head)
        card.chips(listOf("Bad", "Fine", "Good"), emptySet(), false, names = listOf("Oli is doing badly", "Oli is doing fine", "Oli is doing well")) { sel ->
            val pick = sel.firstOrNull() ?: return@chips
            col.removeView(card)
            if (pick == 0) FeedbackActivity.open(this, "question", "", attach = "I asked Oli: \"$asked\"\nOli said: \"${answer.take(300)}\"")
            else Toast.makeText(this, "Thanks for telling me!", Toast.LENGTH_SHORT).show()
        }
        col.addView(card, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            topMargin = dp(10); leftMargin = dp(44); rightMargin = dp(8)
        })
        scrollDown()
    }

    private fun avatar() = android.widget.ImageView(this).apply {
        setImageResource(R.drawable.ic_oli)
        setPadding(dp(6), dp(6), dp(6), dp(6))
        background = roundBg(Ui.HERO_B, Ui.HERO_B, this@AssistantActivity, Radius.PILL)
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    private fun dial(num: String) = try {
        startActivity(Intent(Intent.ACTION_DIAL, Uri.parse("tel:" + num.replace(Regex("[^0-9+]"), ""))))
    } catch (_: Exception) {
        Toast.makeText(this, "Call $num", Toast.LENGTH_LONG).show()
    }

    private fun scrollDown() = scroll.post { scroll.fullScroll(View.FOCUS_DOWN) }
}
