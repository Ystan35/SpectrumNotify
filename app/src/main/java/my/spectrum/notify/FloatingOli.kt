package my.spectrum.notify

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Rect
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.LayerDrawable
import android.os.Bundle
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.view.WindowManager
import android.view.accessibility.AccessibilityNodeInfo
import android.view.inputmethod.EditorInfo
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import kotlin.math.abs
import kotlin.math.hypot

/** The owlet's picture on its disc: navy fill, amber ring (and a ring in the text colour outside it with High contrast). */
class OwletView(ctx: Context, private val sizePx: Int, raised: Boolean = true, private val still: () -> Boolean) : FrameLayout(ctx) {
    private val art = ImageView(ctx).apply { scaleType = ImageView.ScaleType.FIT_CENTER; importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO }
    private var anim: android.animation.Animator? = null
    var mood: OliMood = OliMood.IDLE; private set
    private val back = Runnable { show(OliMood.IDLE) }

    init {
        val ring = ctx.dp(3)
        val disc = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(Ui.HERO_B); setStroke(ring, Ui.ACCENT) }
        background = if (Prefs(ctx).highContrast) LayerDrawable(arrayOf(
            GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(Ui.TEXT) }, disc)).apply { setLayerInset(1, ring / 2, ring / 2, ring / 2, ring / 2) }
        else disc
        if (raised) elevation = ctx.dp(6).toFloat()
        val pad = sizePx / 12
        addView(art, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT).apply { setMargins(pad, pad, pad, pad) })
        show(OliMood.now)
    }

    /** Shows [m]; done and can't-help settle back to idle. With animations off (or Movement: Still) only the picture changes. */
    fun show(m: OliMood) {
        mood = m
        art.setImageResource(m.art)
        removeCallbacks(back)
        anim?.cancel(); anim = null
        translationY = 0f; scaleX = 1f; scaleY = 1f
        if (m == OliMood.DONE || m == OliMood.CANT) postDelayed(back, 2500)
        if (still()) return
        anim = when (m) {
            OliMood.THINKING -> android.animation.ObjectAnimator.ofFloat(this, View.TRANSLATION_Y, 0f, -context.dp(3).toFloat()).apply {
                duration = 450; repeatCount = android.animation.ValueAnimator.INFINITE; repeatMode = android.animation.ValueAnimator.REVERSE
            }
            OliMood.LISTENING, OliMood.SPEAKING -> android.animation.ObjectAnimator.ofPropertyValuesHolder(this,
                android.animation.PropertyValuesHolder.ofFloat(View.SCALE_X, 1f, 1.06f),
                android.animation.PropertyValuesHolder.ofFloat(View.SCALE_Y, 1f, 1.06f)).apply {
                duration = 550; repeatCount = android.animation.ValueAnimator.INFINITE; repeatMode = android.animation.ValueAnimator.REVERSE
            }
            else -> null
        }
        anim?.start()
    }

    /** The idle sway as a wave (an offer in "Wave only", or when offers were ignored). */
    fun wave() {
        if (still()) return
        pivotX = width / 2f; pivotY = height * 0.85f
        android.animation.ObjectAnimator.ofFloat(this, View.ROTATION, 0f, -14f, 11f, -7f, 4f, 0f).setDuration(1400).start()
    }

    override fun onDetachedFromWindow() { anim?.cancel(); removeCallbacks(back); super.onDetachedFromWindow() }
}

/** The phone's animations are switched off (reduced motion): draw one still picture. */
fun Context.animationsOff(): Boolean =
    android.provider.Settings.Global.getFloat(contentResolver, android.provider.Settings.Global.ANIMATOR_DURATION_SCALE, 1f) == 0f

/**
 * Oli in the middle of the bottom bar on every tab (the disc is made by [bottomNav]). Tap: a half-height sheet with
 * three chips that fit the moment, a box, the mic and "Open full chat" (same 10-minute history). Hold: push to talk
 * (Voice input on). It is never hidden or moved. It may offer help from data on this phone ([OliOffers]) in a short
 * note above the disc. (Positions saved by the old floating owlet are left in the preferences and not read.)
 */
object FloatingOli {
    private const val TAG_OWLET = "guide:ask"     // the guide's "Meet Oli" step and the idle sway find it by this
    private const val TAG_SHEET = "oliSheet"
    private const val TAG_PILL = "oliPill"
    private const val REQ_MIC = 7
    private val openedAt = System.currentTimeMillis()
    /** A colour change asked in the sheet recreates the tab: the sheet opens again on the new one. */
    @Volatile private var reopenSheet = false

    fun still(ctx: Context): Boolean = OliSettings(ctx).movement == 1 || ctx.animationsOff()

    /** Wires up the disc already in [root]'s bottom bar: tap, hold, TalkBack, the mood picture and offers. */
    fun attach(a: Activity, root: FrameLayout) {
        val owl = root.findViewWithTag<View>(TAG_OWLET) as? OwletView ?: return
        val s = OliSettings(a)
        val moodL: (OliMood) -> Unit = { m -> owl.post { owl.show(m) } }
        OliMood.listen(moodL)
        // offers only (each half minute): Oli itself is never shown or hidden by it
        val tick = object : Runnable {
            override fun run() {
                if (!owl.isAttachedToWindow) return
                val now = System.currentTimeMillis() / 1000
                val inClass = s.quietInClass && try { Checker.overview(a).classes.any { it.start <= now && now < it.end } } catch (_: Exception) { false }
                maybeOffer(a, root, owl, inClass)
                owl.postDelayed(this, 30_000)
            }
        }
        owl.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(v: View) {}
            override fun onViewDetachedFromWindow(v: View) { OliMood.unlisten(moodL) }
        })
        owl.post(tick)

        // tap, hold
        val slop = ViewConfiguration.get(a).scaledTouchSlop
        var downX = 0f; var downY = 0f; var moved = false; var held = false
        val hold = Runnable {
            held = true
            owl.performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS)
            if (Prefs(a).voiceInput && Voice.available(a)) openSheet(a, root, talk = true, hold = true)
            else openSheet(a, root)
        }
        @Suppress("ClickableViewAccessibility")
        owl.setOnTouchListener { v, ev ->
            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downX = ev.rawX; downY = ev.rawY; moved = false; held = false
                    v.alpha = 0.8f
                    v.postDelayed(hold, ViewConfiguration.getLongPressTimeout().toLong())
                }
                MotionEvent.ACTION_MOVE -> if (!held && !moved && hypot(ev.rawX - downX, ev.rawY - downY) > slop) {
                    moved = true; v.removeCallbacks(hold); v.alpha = 1f
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    v.removeCallbacks(hold); v.alpha = 1f
                    if (held) sheetOf(root)?.releaseHold()
                    else if (!moved && ev.actionMasked == MotionEvent.ACTION_UP) v.performClick()
                }
            }
            true
        }
        owl.setOnClickListener { if (sheetOf(root) != null) sheetOf(root)?.close() else openSheet(a, root) }
        // TalkBack: talking without the hold gesture
        owl.accessibilityDelegate = object : View.AccessibilityDelegate() {
            override fun onInitializeAccessibilityNodeInfo(host: View, info: AccessibilityNodeInfo) {
                super.onInitializeAccessibilityNodeInfo(host, info)
                if (Prefs(a).voiceInput && Voice.available(a)) info.addAction(AccessibilityNodeInfo.AccessibilityAction(R.id.oli_talk, "Talk to Oli"))
            }
            override fun performAccessibilityAction(host: View, action: Int, args: Bundle?): Boolean =
                if (action == R.id.oli_talk) { openSheet(a, root, talk = true); true } else super.performAccessibilityAction(host, action, args)
        }
        if (reopenSheet) { reopenSheet = false; owl.post { openSheet(a, root) } }
    }

    /** The bottom bar's height (0 on a root without one). */
    internal fun barHeight(root: View): Int = root.findViewWithTag<View>("navBar")?.height ?: 0

    // ---------------------------------------------------------------- offers (O5)

    private fun maybeOffer(a: Activity, root: FrameLayout, owl: OwletView, inClass: Boolean) {
        if (!owl.isShown || sheetOf(root) != null) return
        val st = OliOffers.load(a)
        val now = System.currentTimeMillis()
        val z = java.time.ZonedDateTime.now(zone())
        val used = root.getTag(R.id.oli_used) == true
        val d = OliOffers.decide(OliOffers.candidates(a), st, OliSettings(a).offers, now, openedAt, z.toLocalDate().toString(), z.hour, inClass, used)
        when (d) {
            is OliOffers.Decision.None -> return
            is OliOffers.Decision.Wave -> { OliOffers.shown(st, d.offer); owl.wave(); root.setTag(R.id.oli_used, true) }
            is OliOffers.Decision.Show -> {
                OliOffers.shown(st, d.offer)
                root.setTag(R.id.oli_used, true)
                if (d.offer.kind == OliOffers.Kind.FIRST) OliOffers.firstDone(a)
                OliMood.set(OliMood.OFFER)
                pill(a, root, d.offer.text,
                    onTap = { OliOffers.load(a).also { OliOffers.acted(it, d.offer); OliOffers.save(a, it) }; act(a, root, d.offer) },
                    onClose = { OliOffers.load(a).also { OliOffers.dismissed(it, d.offer, System.currentTimeMillis()); OliOffers.save(a, it) } },
                    onIgnored = { OliOffers.load(a).also { OliOffers.ignored(it); OliOffers.save(a, it) } })
            }
        }
        OliOffers.save(a, st)
    }

    private fun act(a: Activity, root: FrameLayout, o: OliOffers.Offer) = when (o.kind) {
        OliOffers.Kind.FIRST -> openSheet(a, root)
        // the note asks "Want the way there?"
        OliOffers.Kind.CLASS_SOON -> openSheet(a, root, ask = if (Shuttle.enabled(a)) "Bus to my next class" else "Where is my next class?")
        OliOffers.Kind.DUE_SOON -> openSheet(a, root, ask = "What's due today?")
        OliOffers.Kind.SYNC_FAILING -> { Scheduler.checkByHand(a); Toast.makeText(a, "Checking Spectrum now…", Toast.LENGTH_SHORT).show() }
    }

    /** A short note above the disc: at most 2 lines (also at large text), read politely once. */
    private fun pill(a: Activity, root: FrameLayout, text: String, onTap: () -> Unit, onClose: () -> Unit, onIgnored: () -> Unit) {
        root.findViewWithTag<View>(TAG_PILL)?.let { root.removeView(it) }
        val box = LinearLayout(a).apply {
            tag = TAG_PILL
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            setPadding(a.dp(14), a.dp(4), a.dp(2), a.dp(4))
            background = roundBg(Ui.RAISED, Ui.CYAN, a, Radius.MD)
            elevation = a.dp(8).toFloat()
            minimumHeight = a.dp(Ui.touch(48))
            isClickable = true
            setOnClickListener { root.removeView(this); OliMood.set(OliMood.IDLE); onTap() }
            contentDescription = text
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        }
        box.addView(a.tv(text, Type.BODY, Ui.TEXT).apply {
            maxLines = 2; ellipsize = android.text.TextUtils.TruncateAt.END
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        box.addView(ImageButton(a).apply {
            setImageResource(R.drawable.ic_close); setColorFilter(Ui.DIM)
            background = rippleBg(0, 0, a, Radius.PILL)
            contentDescription = "Not now"
            setOnClickListener { root.removeView(box); OliMood.set(OliMood.IDLE); onClose() }
        }, LinearLayout.LayoutParams(a.dp(Ui.touch(48)), a.dp(Ui.touch(48))))
        val width = minOf(a.dp(320), a.resources.displayMetrics.widthPixels - a.dp(24))
        root.addView(box, FrameLayout.LayoutParams(width, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL).apply {
            bottomMargin = barHeight(root) + a.dp(6)
        })
        // read once, then quiet (a redraw must not read it again)
        box.postDelayed({ box.accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_NONE }, 1500)
        box.postDelayed({
            if (box.parent != null) { root.removeView(box); OliMood.set(OliMood.IDLE); onIgnored() }
        }, 12_000)
    }

    // ---------------------------------------------------------------- the sheet

    private fun sheetOf(root: FrameLayout): OliSheet? = root.findViewWithTag<View>(TAG_SHEET)?.getTag(R.id.oli_sheet) as? OliSheet

    /** Opens the half-height sheet; [talk] starts the mic, [hold] = held on the owlet (release sends), [ask] asks at once. */
    fun openSheet(a: Activity, root: FrameLayout, talk: Boolean = false, hold: Boolean = false, ask: String? = null) {
        root.findViewWithTag<View>(TAG_PILL)?.let { root.removeView(it) }
        if (OliMood.now == OliMood.OFFER) OliMood.set(OliMood.IDLE)
        val sheet = sheetOf(root) ?: OliSheet(a, root).also { it.open() }
        if (ask != null) sheet.ask(ask)
        if (talk) sheet.listen(hold)
    }

    /** Oli says [r] in the open card (after a Yes: "Done." with Undo); false when no card is open. */
    fun say(a: Activity, r: Assistant.Reply): Boolean {
        val root = a.findViewById<ViewGroup>(android.R.id.content)?.getChildAt(0) as? FrameLayout ?: return false
        val s = sheetOf(root) ?: return false
        s.say(r); return true
    }

    /** "Try again" under an answer the AI did not give. */
    fun askAiAgain(a: Activity, q: String) {
        val root = a.findViewById<ViewGroup>(android.R.id.content)?.getChildAt(0) as? FrameLayout ?: return
        sheetOf(root)?.askAiAgain(q)
    }

    /** Back closes the sheet first. */
    fun closeSheet(a: Activity): Boolean {
        val root = a.findViewById<ViewGroup>(android.R.id.content)?.getChildAt(0) as? FrameLayout ?: return false
        val s = sheetOf(root) ?: return false
        s.close(); return true
    }

    /** A colour change from the sheet recreates the tab; the sheet comes back on the new one. */
    internal fun reopenAfterRecreate() { reopenSheet = true }

    // the sheet asks for the microphone from the tab; the answer only needs a toast
    fun onPermission(a: Activity, requestCode: Int, grants: IntArray) {
        if (requestCode != REQ_MIC || grants.isEmpty()) return
        Toast.makeText(a, if (grants[0] == PackageManager.PERMISSION_GRANTED) "Microphone on. Hold Oli and speak." else "No microphone access. You can still type.", Toast.LENGTH_LONG).show()
    }

    internal fun micAllowed(a: Activity): Boolean {
        val perm = android.Manifest.permission.RECORD_AUDIO
        if (a.checkSelfPermission(perm) == PackageManager.PERMISSION_GRANTED) return true
        a.appDialog().setTitle("Microphone")
            .setMessage("Oli needs the microphone only while you hold the button.")
            .setPositiveButton("Continue") { _, _ -> a.requestPermissions(arrayOf(perm), REQ_MIC) }
            .setNegativeButton("Not now", null).show()
        return false
    }
}

/** The half-height Oli sheet over a tab (O3). */
class OliSheet(private val a: Activity, private val root: FrameLayout) {
    private val scrim = FrameLayout(a)
    private val msgs = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL }
    private val scroll = ScrollView(a)
    private lateinit var input: android.widget.EditText
    private var mic: ImageButton? = null
    private var voice: Voice? = null
    private var holdSend = false
    private var before = ""
    private var oldSoft = 0
    private var release: () -> Unit = {}
    private var gen = 0

    private val chipScroll = android.widget.HorizontalScrollView(a)
    private val chipLine = LinearLayout(a).apply { orientation = LinearLayout.HORIZONTAL }
    /** A reply whose Add reminder / Cancel is still open (only the newest, never one shown again). */
    private var pending: Assistant.Reply? = null
    private lateinit var caption: TextView
    private lateinit var card: FrameLayout
    private val layoutL = android.view.ViewTreeObserver.OnGlobalLayoutListener { place() }

    fun open() {
        scrim.tag = "oliSheet"
        scrim.setTag(R.id.oli_sheet, this)
        scrim.setBackgroundColor(Ui.tint(Ui.pal.scrim, 0x8C))
        scrim.elevation = a.dp(20).toFloat()   // over the page, "back to top" and the toolbox
        scrim.isClickable = true
        scrim.setOnClickListener { close() }
        // a rounded card (#52 review: a plain rectangle, not a cloud), with room to read
        card = FrameLayout(a).apply {
            background = roundBg(Ui.RAISED, Ui.RAISED_BORDER, a, Radius.SHEET)
            isClickable = true
            elevation = a.dp(12).toFloat()
        }
        val scene = OliScene.view(a)
        // inside the card's outline, so its edge stays, and rounded by itself: cut by the card it left dark corners
        scene?.roundedTo(a.dp(Radius.SHEET) - a.outline().toFloat())
        scene?.let { card.addView(it, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT).apply { a.outline().let { o -> setMargins(o, o, o, o) } }) }
        val column = LinearLayout(a).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(a.dp(18), a.dp(10), a.dp(10), a.dp(12))
        }
        card.addView(column, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        val head = LinearLayout(a).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        caption = a.tv("What's on your mind?", Type.CAPTION, Ui.DIM).apply {
            setTypeface(typeface, android.graphics.Typeface.ITALIC)
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        }
        head.addView(caption, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        head.addView(a.button("Full chat", Emphasis.TERTIARY) { close(); a.startActivity(Intent(a, AssistantActivity::class.java)) }.apply {
            contentDescription = "Open the full chat with Oli"
        })
        head.addView(ImageButton(a).apply {
            setImageResource(R.drawable.ic_close); setColorFilter(Ui.DIM)
            background = rippleBg(0, 0, a, Radius.PILL); contentDescription = "Close Oli"
            setOnClickListener { close() }
        }, LinearLayout.LayoutParams(a.dp(Ui.touch(48)), a.dp(Ui.touch(48))))
        if (scene != null) {
            OliScene.back(head)
            head.setPadding(a.dp(10), 0, 0, 0)
        }
        column.addView(head)
        column.addView(View(a).apply { setBackgroundColor(Ui.RAISED_BORDER) },
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, maxOf(1, a.dp(1))).apply { rightMargin = a.dp(8) })
        msgs.gravity = Gravity.BOTTOM   // a short chat sits just above the box, like a chat app
        scroll.addView(msgs)
        scroll.isFillViewport = true
        column.addView(scroll, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        // questions to tap, in one row that scrolls sideways, just above the box (#55: they used to stack down the card)
        chipScroll.isHorizontalScrollBarEnabled = false
        chipScroll.addView(chipLine)
        column.addView(chipScroll, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = a.dp(2) })
        val bar = LinearLayout(a).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; isBaselineAligned = false }
        input = bar.field("", "Message Oli").apply {
            imeOptions = EditorInfo.IME_ACTION_SEND; maxLines = 1
            setOnEditorActionListener { _, id, _ -> if (id == EditorInfo.IME_ACTION_SEND) { send(); true } else false }
        }
        (input.layoutParams as? LinearLayout.LayoutParams)?.let { it.width = 0; it.weight = 1f; it.topMargin = 0 }
        if (Prefs(a).voiceInput && Voice.available(a)) mic = ImageButton(a).apply {
            setImageResource(R.drawable.ic_mic); setColorFilter(Ui.TEXT)
            background = roundBg(Ui.RAISED, Ui.BORDER_STRONG, a, Radius.PILL)
            contentDescription = "Talk to Oli"
            setOnClickListener { if (voice != null) cancelVoice() else listen(false) }
        }.also { bar.addView(it, LinearLayout.LayoutParams(a.dp(Ui.touch(48)), a.dp(Ui.touch(48))).apply { leftMargin = a.dp(8) }) }
        bar.addView(ImageButton(a).apply {
            setImageResource(R.drawable.ic_arrow_up); setColorFilter(onFill(Ui.SIGNAL))
            background = roundBg(Ui.SIGNAL, Ui.SIGNAL, a, Radius.PILL)
            contentDescription = "Send question"
            setOnClickListener { send() }
        }, LinearLayout.LayoutParams(a.dp(Ui.touch(48)), a.dp(Ui.touch(48))).apply { leftMargin = a.dp(8) })
        column.addView(bar, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = a.dp(4); rightMargin = a.dp(8) })

        scrim.addView(card, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        root.addView(scrim, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        place()
        release = root.holdBack(scrim)
        card.isFocusable = true
        card.post { card.takeFocus() }
        root.viewTreeObserver.addOnGlobalLayoutListener(layoutL)
        oldSoft = a.window.attributes.softInputMode
        a.window.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)

        // the chat so far (same 10-minute history as the full chat), else a hello
        OliChat.keepOrClear()
        render()
        card.announceForAccessibility("Oli is open")
        // grows out of the disc it came from
        if (!FloatingOli.still(a)) card.post {
            card.pivotX = card.width / 2f; card.pivotY = card.height.toFloat()
            card.scaleX = 0.96f; card.scaleY = 0.96f; card.alpha = 0f
            card.animate().scaleX(1f).scaleY(1f).alpha(1f).setDuration(220)
                .setInterpolator(android.view.animation.DecelerateInterpolator(2f)).start()
        }
    }

    /** The card from under the header to just above the bottom bar (or the keyboard), worked out on every layout. */
    private fun place() {
        val r = Rect(); root.getWindowVisibleDisplayFrame(r)
        val h = root.rootView.height
        val keyboard = h - r.bottom > h * 0.2f
        val bottom = if (keyboard) a.dp(10) else maxOf(a.dp(12), FloatingOli.barHeight(root) - a.dp(12))
        val lp = card.layoutParams as FrameLayout.LayoutParams
        if (lp.bottomMargin == bottom && lp.leftMargin != 0) return
        lp.leftMargin = a.dp(12); lp.rightMargin = a.dp(12); lp.topMargin = a.dp(16); lp.bottomMargin = bottom
        card.post { card.requestLayout() }
    }

    fun close() {
        gen++
        OliSpeech.stop()
        voice?.cancel(); voice = null
        if (OliMood.now != OliMood.DONE) OliMood.set(OliMood.IDLE)
        root.viewTreeObserver.removeOnGlobalLayoutListener(layoutL)
        root.removeView(scrim)
        release()
        a.window.setSoftInputMode(oldSoft)
        (a.getSystemService(Context.INPUT_METHOD_SERVICE) as android.view.inputmethod.InputMethodManager).hideSoftInputFromWindow(root.windowToken, 0)
    }

    /** Three questions for now: what is soon comes first. */
    private fun momentChips(): List<String> {
        val now = System.currentTimeMillis() / 1000
        val ov = try { Checker.overview(a) } catch (_: Exception) { null }
        val out = ArrayList<String>()
        val next = ov?.classes?.firstOrNull { it.end > now }
        if (next != null && next.start - now in 0..3 * 3600) out.add("Where is my next class?") else out.add("When is my next class?")
        if (ov?.due?.any { it.ts - now in 0..24 * 3600 } == true) out.add("What's due today?") else out.add("What's due this week?")
        out.add(if (Shuttle.enabled(a) && next != null) "Bus to my next class" else "Remind me to…")
        return out
    }

    private fun add(v: View, top: Int = 8, width: Int = ViewGroup.LayoutParams.MATCH_PARENT, gravity: Int = Gravity.START) {
        msgs.addView(v, LinearLayout.LayoutParams(width, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = a.dp(top); this.gravity = gravity; rightMargin = a.dp(8) })
    }

    /** The questions to tap, in the row above the box. */
    private fun setChips(items: List<String>) {
        chipLine.removeAllViews()
        for ((i, q) in items.withIndex()) chipLine.addView(slim(a.chip(q, false, size = Type.LABEL, padH = 12) {
            // "Remind me to…" is the start of a sentence for you to finish
            if (q.endsWith("…")) { fill(q.dropLast(1) + " "); input.requestFocus() } else ask(q)
        }),
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { if (i > 0) leftMargin = a.dp(6) })
        chipScroll.scrollTo(0, 0)
    }

    /** A pill drawn 12 dp shorter than its touch area: the card's buttons look small and are as easy to hit (#55). */
    private fun <T : View> slim(v: T): T = v.apply {
        val i = a.dp(6)
        background = android.graphics.drawable.InsetDrawable(background, 0, i, 0, i)
        foreground?.let { foreground = android.graphics.drawable.InsetDrawable(it, 0, i, 0, i) }
        if (this is TextView) { textSize = Type.LABEL * Ui.fontScale; setPadding(a.dp(12), 0, a.dp(12), 0) }
    }

    /** The whole chat (the same 10-minute history as the full chat), or a hello; the newest answer has its icon row. */
    private fun render() {
        msgs.removeAllViews()
        val h = OliChat.history
        if (h.isEmpty()) {
            caption.text = "What's on your mind?"
            oli(LinearLayout(a).apply {
                orientation = LinearLayout.VERTICAL
                addView(a.tv("Hi, I'm Oli.", Type.BODY, Ui.TEXT, true))
                addView(a.tv("Ask me about your classes, deadlines, reminders or the UM shuttle. Our chat stays on this phone.", Type.BODY, Ui.TEXT).apply { setPadding(0, a.dp(2), 0, 0) })
            })
            setChips(momentChips())
            return
        }
        caption.text = "Oli thought about…"
        val lastOli = h.indexOfLast { !it.mine }
        var lastMine: View? = null
        for ((i, m) in h.withIndex()) {
            if (m.mine) { lastMine = mine(m.text); continue }
            val r = m.reply ?: Assistant.Reply(m.text, source = m.source)
            answer(r, m.asked, newest = i == lastOli)
        }
        val r = h.getOrNull(lastOli)?.reply
        // under an AI answer only what belongs to it: no general questions
        setChips(if (r != null && r.suggestions.isNotEmpty()) r.suggestions.take(3) else if (r != null && Assistant.fromAi(r)) emptyList() else momentChips())
        // the newest question at the top when the answer is long, else the end of the chat
        val q = lastMine
        scroll.post {
            val end = maxOf(0, msgs.height - scroll.height)
            scroll.scrollTo(0, if (q != null) minOf(end, maxOf(0, q.top - a.dp(8))) else end)
        }
    }

    /** One of Oli's messages: a bubble on the left with the owlet beside it. */
    private fun oli(body: View, under: View? = null): LinearLayout {
        val row = LinearLayout(a).apply { orientation = LinearLayout.HORIZONTAL }
        row.addView(android.widget.ImageView(a).apply {
            setImageResource(R.drawable.oli_owlet_idle)
            setPadding(a.dp(2), a.dp(2), a.dp(2), a.dp(2))
            background = roundBg(Ui.HERO_B, Ui.HERO_B, a, Radius.PILL)
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }, LinearLayout.LayoutParams(a.dp(26), a.dp(26)).apply { rightMargin = a.dp(8); topMargin = a.dp(2) })
        val col = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL }
        col.addView(body.apply {
            setPadding(a.dp(12), a.dp(8), a.dp(12), a.dp(8))
            background = roundBg(Ui.BG, Ui.RAISED_BORDER, a, Radius.MD)
        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        under?.let { col.addView(it, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = a.dp(2) }) }
        row.addView(col, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { rightMargin = a.dp(24) })
        add(row, top = 10)
        return row
    }

    /** Your message, as a bubble on the right. */
    private fun mine(q: String): View = a.tv(q, Type.BODY, onFill(Ui.SIGNAL)).apply {
        setPadding(a.dp(12), a.dp(7), a.dp(12), a.dp(7))
        background = roundBg(Ui.SIGNAL, Ui.SIGNAL, a, Radius.MD)
    }.also { msgs.addView(it, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
        topMargin = a.dp(10); gravity = Gravity.END; rightMargin = a.dp(8); leftMargin = a.dp(48) }) }

    /** An answer: text, where it came from and its buttons in the bubble; the newest one has the icon row under it. */
    private fun answer(r: Assistant.Reply, asked: String?, newest: Boolean) {
        val body = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL }
        // wrap, not match: a bubble's width is its widest line, never just the button row's (#55 check: "Change / this / event?")
        val wrap = { LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT) }
        body.addView(a.tv(r.text, Type.BODY, Ui.TEXT).apply { setTextIsSelectable(true) }, wrap())
        if (r.source.isNotEmpty()) body.addView(a.tv(r.source, Type.CAPTION, Ui.DIM).apply { setPadding(0, a.dp(3), 0, 0) }, wrap())
        val row = FlowRow(a, a.dp(6))
        if (newest && pending === r) r.confirm?.let { e ->
            row.addView(slim(a.button(r.confirmLabel, Emphasis.PRIMARY, Ui.SIGNAL) {
                Events.save(a, e); OliChat.lastEvent = e.id; OliMood.set(OliMood.DONE); pending = null
                OliChat.add(OliChat.Msg(false, "Added. I'll remind you then. You can change or delete it in Timetable.")); render()
            }))
            row.addView(slim(a.button("Cancel", Emphasis.TERTIARY) { pending = null; OliChat.add(OliChat.Msg(false, "Okay, nothing added.")); render() }))
        }
        for (x in r.actions) row.addView(slim(a.button(x.label, Emphasis.SECONDARY) { x.run(a) }))
        if (newest) r.feedback?.let { q -> row.addView(slim(a.button("Send to the developer", Emphasis.TERTIARY) {
            FeedbackActivity.open(a, "question", "The assistant couldn't answer: \"$q\"") })) }
        if (row.childCount > 0) body.addView(row, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = a.dp(2) })
        // thumbs, copy, read aloud: under the newest answer only, so older ones stay small
        oli(body, if (newest) oliReplyFooter(a, r, asked, null, small = true) else null)
    }

    /** A message from Oli that answers no question ("Done." with Undo). */
    fun say(r: Assistant.Reply) {
        OliChat.add(OliChat.Msg(false, r.text, r.source, r))
        render()
    }

    private fun send() {
        voice?.let { it.cancel(); voice = null; micLook(false) }
        val q = input.text.toString().trim()
        if (q.isEmpty()) return
        input.setText("")
        ask(q)
    }

    /** Asks Oli: your message and Oli thinking ("Still working…" after 8 s) join the chat, then the answer. An emergency goes straight to the chat's emergency card. */
    fun ask(q: String) {
        val my = ++gen
        OliSpeech.stop()
        pending = null
        render()
        caption.text = "Oli is thinking about…"
        mine(q)
        val wait = a.tv("Oli is thinking…", Type.BODY, Ui.DIM)
        oli(wait)
        scroll.post { scroll.fullScroll(View.FOCUS_DOWN) }
        OliMood.set(OliMood.THINKING)
        wait.postDelayed({ if (my == gen) wait.text = "Still working…" }, 8000)
        val asked = OliChat.withContext(q)
        val prev = OliChat.lastQ
        val modeBefore = Prefs(a).themeMode
        Thread {
            val r = try { Assistant.answer(a, asked, prev) } catch (e: Exception) { Assistant.Reply("Sorry, something went wrong. Try again, or open the full chat.") }
            a.runOnUiThread {
                if (my != gen || a.isFinishing) return@runOnUiThread
                if (r.numbers.any { it.second == "999" }) {
                    // emergency: no animation, straight to the emergency card
                    OliMood.set(OliMood.IDLE)
                    close()
                    a.startActivity(Intent(a, AssistantActivity::class.java).putExtra("q", q))
                    return@runOnUiThread
                }
                OliChat.answered(asked, r)
                // you see what you typed; Oli keeps the question it was asked ("from kk10 to kps")
                OliChat.history.getOrNull(OliChat.history.size - 2)?.takeIf { it.mine && !r.maskQuestion }?.let {
                    OliChat.history[OliChat.history.size - 2] = OliChat.Msg(true, q)
                }
                OliMood.set(if (r.feedback != null) OliMood.CANT else if (r.actions.any { it.label == "Undo" }) OliMood.DONE else OliMood.IDLE)
                pending = r.confirm?.let { r }
                render()
                scroll.announceForAccessibility(r.text)
                // a colour-mode change: the tab redraws in the new colours and the card comes back
                if (Prefs(a).themeMode != modeBefore) { FloatingOli.reopenAfterRecreate(); a.recreate() }
            }
        }.start()
    }

    fun askAiAgain(q: String) {
        val my = ++gen
        OliSpeech.stop()
        pending = null
        render()
        caption.text = "Oli is thinking about…"
        oli(a.tv("Asking your AI…", Type.BODY, Ui.DIM))
        scroll.post { scroll.fullScroll(View.FOCUS_DOWN) }
        OliMood.set(OliMood.THINKING)
        Thread {
            val r = Assistant.askAiAgain(a, q)
            a.runOnUiThread {
                if (my != gen || a.isFinishing) return@runOnUiThread
                OliMood.set(OliMood.IDLE)
                if (r != null) { OliChat.aiAnswered(q, r); pending = r.confirm?.let { r } }
                render()
                r?.let { scroll.announceForAccessibility(it.text) }
            }
        }.start()
    }

    // ---------------------------------------------------------------- push to talk

    /** Starts the mic; [hold] = held on the owlet: releasing it stops and sends. */
    fun listen(hold: Boolean) {
        if (!FloatingOli.micAllowed(a)) return
        OliSpeech.stop()
        holdSend = hold
        before = input.text.toString()
        val v = Voice(a,
            onPartial = { fill(Voice.join(before, it)) },
            onFinal = { t -> voice = null; micLook(false); fill(Voice.join(before, t)); if (holdSend) send() else OliMood.set(OliMood.IDLE) },
            onError = { code -> voice = null; micLook(false); fill(before); OliMood.set(OliMood.IDLE)
                Voice.errorText(code)?.let { Toast.makeText(a, it, Toast.LENGTH_LONG).show() } })
        voice = v
        try { v.start() } catch (_: Exception) { v.cancel(); voice = null; Toast.makeText(a, Voice.errorText(-1), Toast.LENGTH_LONG).show(); return }
        OliMood.set(OliMood.LISTENING)
        micLook(true)
        input.hint = if (hold) "Listening… let go when done" else "Listening…"
    }

    /** The owlet was let go after a hold: stop recording; the text is sent when it arrives. */
    fun releaseHold() { voice?.stop() }

    private fun cancelVoice() { voice?.cancel(); voice = null; micLook(false); fill(before); OliMood.set(OliMood.IDLE) }

    private fun fill(t: String) { input.setText(t); input.setSelection(input.length()) }

    private fun micLook(on: Boolean) {
        val m = mic ?: return
        m.background = roundBg(if (on) Ui.RED else Ui.BAR, if (on) Ui.RED else Ui.BORDER_STRONG, a, Radius.PILL)
        m.setColorFilter(if (on) onFill(Ui.RED) else Ui.TEXT)
        m.contentDescription = if (on) "Stop listening" else "Talk to Oli"
        if (!on) input.hint = "Ask Oli a question"
    }
}

/**
 * The row under each of Oli's answers (full chat and the card), left to right: Good answer, Wrong answer,
 * Ask AI again (the reload icon, only with an AI key), Copy, Read aloud. One row of 48 dp icons, so nothing is
 * pushed off at large text (#52 review); it used to mix a text button with the icons.
 */
fun oliReplyFooter(a: Activity, r: Assistant.Reply, asked: String?, aiAgain: (() -> Unit)?, small: Boolean = false): LinearLayout {
    val row = LinearLayout(a).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
    val size = a.dp(Ui.touch(if (small) 40 else 48))
    fun icon(res: Int, desc: String, onTap: (ImageButton) -> Unit) = ImageButton(a).apply {
        setImageResource(res); setColorFilter(Ui.DIM)
        background = rippleBg(0, 0, a, Radius.PILL)
        contentDescription = desc
        setOnClickListener { onTap(this) }
    }.also { row.addView(it, LinearLayout.LayoutParams(size, size)) }
    if (asked != null) {
        lateinit var down: ImageButton
        icon(R.drawable.ic_thumb_up, "Good answer") { b ->
            b.setColorFilter(Ui.CYAN); b.isEnabled = false; down.isEnabled = false
            b.contentDescription = "Good answer, thanks for telling"
            a.getSharedPreferences("ui", Context.MODE_PRIVATE).let { it.edit().putInt("oliGood", it.getInt("oliGood", 0) + 1).apply() }
            Toast.makeText(a, "Thanks!", Toast.LENGTH_SHORT).show()
        }
        down = icon(R.drawable.ic_thumb_down, "Wrong answer? Tell the developer") {
            FeedbackActivity.open(a, "question", "The assistant answered wrongly.\nI asked: \"$asked\"\nIt said: \"${r.text.take(300)}\"")
        }
    }
    if (aiAgain != null) icon(R.drawable.ic_refresh, "Ask the AI model again") { aiAgain() }
    icon(R.drawable.ic_copy, "Copy the answer") {
        (a.getSystemService(Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager).setPrimaryClip(android.content.ClipData.newPlainText("Oli", r.text))
        Toast.makeText(a, "Copied", Toast.LENGTH_SHORT).show()
    }
    if (OliSettings(a).speakButton) row.addView(speakButton(a, r.text), LinearLayout.LayoutParams(size, size))
    if (!OliScene.hidden(a)) OliScene.back(row)
    return row
}

/** The speaker under a reply (S1, S6): reads it aloud; tap again stops. 48 dp, labelled for TalkBack. */
fun speakButton(a: Activity, text: String): ImageButton {
    val id = Any()
    return ImageButton(a).apply {
        fun look(on: Boolean) {
            setImageResource(if (on) R.drawable.ic_speaker_stop else R.drawable.ic_speaker)
            setColorFilter(if (on) Ui.CYAN else Ui.DIM)
            contentDescription = if (on) "Stop reading" else "Read the answer aloud"
        }
        background = rippleBg(0, 0, a, Radius.PILL)
        look(false)
        minimumWidth = a.dp(Ui.touch(48)); minimumHeight = a.dp(Ui.touch(48))
        layoutParams = ViewGroup.LayoutParams(a.dp(Ui.touch(48)), a.dp(Ui.touch(48)))
        setOnClickListener {
            if (OliSpeech.speakingId === id) OliSpeech.stop()
            else { look(true); OliSpeech.speak(a, id, text) { post { look(false) } } }
        }
    }
}
