package my.spectrum.notify

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.SpannableString
import android.text.Spanned
import android.text.TextUtils
import android.text.method.LinkMovementMethod
import android.text.style.URLSpan
import android.transition.AutoTransition
import android.transition.TransitionManager
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import java.io.File
import java.time.LocalDate

/**
 * Notification history (the bell in the bottom bar), grouped by day: filter chips, tap to expand, swipe to dismiss.
 * Tapping a phone notification opens this page on that record.
 */
class NotificationsActivity : BaseActivity() {
    companion object {
        const val EXTRA_TS = "record_ts"
        private const val MATCH = ViewGroup.LayoutParams.MATCH_PARENT
        private const val WRAP = ViewGroup.LayoutParams.WRAP_CONTENT
        private val SITE_RE = Regex("""https?://[^/]+""")
        private val COURSE_RE = Regex("""https?://[^\s"'<>)]*/course/view\.php\?id=(\d+)""")
        private val URL_RE = Regex("""https?://[^\s"'<>)]+""")
    }

    private lateinit var p: Prefs
    private lateinit var scroll: ScrollView
    private lateinit var content: LinearLayout
    private lateinit var chipRow: LinearLayout
    private lateinit var recordsBox: LinearLayout

    private val handler = Handler(Looper.getMainLooper())
    private var filter = ""                 // "" = all
    private var seenBefore = 0L             // records newer than this show a "new" dot
    private var openTs = -1L                // record to open when arriving from a notification
    private var chipSig = ""
    private var recSig = ""
    private var entries: List<NotifyLog.Entry> = emptyList()
    private var logStamp = -1L
    private val cards = HashMap<Long, View>()

    private val ticker = object : Runnable {
        override fun run() {
            render()
            handler.postDelayed(this, 2000)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        p = Prefs(this)
        content = screen("Inbox", navTo = NotificationsActivity::class.java, onRefresh = { Scheduler.pollNow(this) })
        scroll = content.parent as ScrollView

        // Clear all sits in the header, right after the title (the filter row has no room to spare); where that would
        // squeeze the title (large text, narrow phone) it gets its own line above the filters
        val title = window.decorView.findViewWithTag<TextView>("headerTitle")
        val header = title.parent as LinearLayout
        val inHeader = button("Clear all", Emphasis.TERTIARY, Ui.pal.onHeaderBand) { confirmClear() }
        if (fitsBeside(header, title, inHeader)) header.addView(inHeader, 1)
        else content.addView(button("Clear all", Emphasis.TERTIARY) { confirmClear() },
            LinearLayout.LayoutParams(WRAP, WRAP).apply { gravity = Gravity.END })
        // five equal icon buttons across the width: nothing scrolls sideways or hides off-screen
        chipRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; tag = "guide:notifFilter" }
        // chips take their natural width and the row scrolls sideways when they don't fit ("Deadli…" at large text, D1);
        // when they do fit, they share the row out as before
        content.addView(HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
            isFillViewport = true
            addView(chipRow, FrameLayout.LayoutParams(WRAP, WRAP))
        }, lp(MATCH, WRAP).apply { bottomMargin = dp(12) })
        recordsBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        content.addView(recordsBox, lp(MATCH, WRAP))

        seenBefore = p.lastSeen
        handleIntent(intent)
    }

    /** Whether [extra] fits in [header] beside the whole [title], at this text size and screen width. */
    private fun fitsBeside(header: LinearLayout, title: TextView, extra: View): Boolean {
        var need = header.paddingLeft + header.paddingRight + title.paint.measureText(title.text.toString())
        for (v in (0 until header.childCount).map { header.getChildAt(it) }.filter { it !== title } + extra) {
            val lp = v.layoutParams as? LinearLayout.LayoutParams
            need += (lp?.width?.takeIf { it > 0 } ?: v.apply { measure(0, 0) }.measuredWidth) + (lp?.leftMargin ?: 0) + (lp?.rightMargin ?: 0)
        }
        return need <= resources.displayMetrics.widthPixels
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleIntent(intent)
    }

    override fun onResume() {
        super.onResume()
        recreateIfLookChanged()
        seenBefore = p.lastSeen
        recSig = ""
        handler.post(ticker)
    }

    override fun onPause() {
        super.onPause()
        handler.removeCallbacks(ticker)
        p.lastSeen = System.currentTimeMillis() / 1000   // everything shown so far counts as seen
    }

    /** Opened from a phone notification with nothing behind it: go back to the home screen, not out of the app. */
    override fun finish() {
        if (isTaskRoot) startActivity(Intent(this, MainActivity::class.java))
        super.finish()
    }

    // ------------------------------------------------------------ small helpers




    private fun confirmClear() {
        if (entries.isEmpty()) return
        this.appDialog()
            .setTitle("Clear all notifications?")
            .setMessage("This only clears the list in the app. Nothing changes on Spectrum.")
            .setPositiveButton("Clear") { _, _ ->
                NotifyLog.clear(this)
                logStamp = -1L
                recSig = ""
                render()
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    // ------------------------------------------------------------ rendering
    private fun render() {
        val loggedIn = p.loggedIn
        val st = NotifyLog.stamp(this)
        if (st != logStamp) {
            logStamp = st
            val hiddenEvents = getSharedPreferences("health", MODE_PRIVATE).getStringSet("hiddenEvents", emptySet())!!
            entries = NotifyLog.entries(this).filter {
                !NotifyLog.isHidden(this, it.ts) &&
                // every reminder for a hidden task, not only the one that was hidden
                Checker.reminderTaskName(it.title)?.let { n -> Checker.hiddenNameKey(n) in hiddenEvents } != true &&
                !(it.kind == "sys" && it.title == "Check OK") &&
                (p.debugLog || it.kind != "sys" || it.title.startsWith("Check failed") || it.title.startsWith("Last crash") ||
                 it.title.startsWith("Logged in") || it.title.startsWith("Logged out") || it.title.startsWith("Token"))
            }.asReversed()
        }
        renderChips()
        renderRecords(loggedIn)
    }

    // ------------------------------------------------------------ chips and records
    private val filters = listOf("" to "All", Cat.CLASS to "Classes", Cat.DEADLINE to "Deadlines", Cat.MATERIAL to "Materials", Cat.NEWS to "News")
    private val filterIcons = listOf(R.drawable.ic_bell, R.drawable.ic_cat_class, R.drawable.ic_cat_deadline, R.drawable.ic_cat_material, R.drawable.ic_cat_news)

    /** Course page URL from a real /course/view.php link in the entry (never module ids). */
    private fun courseSiteId(anyUrl: String, e: NotifyLog.Entry): String? {
        val site = SITE_RE.find(anyUrl)?.value ?: return null
        val re = COURSE_RE
        val id = re.findAll(e.body).map { it.groupValues[1] }.firstOrNull()
            ?: e.buttons.firstOrNull()?.let { re.find(it.second)?.groupValues?.get(1) }
        return id?.let { "$site/course/view.php?id=$it" }
    }

    private fun catOf(e: NotifyLog.Entry) = Cat.of(e.title, e.body)

    private fun renderChips() {
        val notifs = entries.filter { it.kind == "notif" }
        // the bubbles count what is new since you last looked, not everything in the list
        val fresh = notifs.filter { NotifyLog.atOf(it) > seenBefore }
        val counts = filters.map { (k, _) -> if (k.isEmpty()) fresh.size else fresh.count { catOf(it) == k } }
        val sig = "$filter:${counts.joinToString(",")}"
        if (sig == chipSig) return
        chipSig = sig
        chipRow.removeAllViews()
        for ((i, f) in filters.withIndex()) {
            val sel = f.first == filter
            val fg = if (sel) onFill(Ui.SIGNAL) else Ui.TEXT
            val n = if (f.first.isNotEmpty()) counts[i] else 0
            // icon over a short label, every button the same width; a count sits on the icon's corner
            val item = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER
                minimumHeight = dp(Ui.touch(56))
                minimumWidth = dp(Ui.touch(56))
                setPadding(dp(12), dp(8), dp(12), dp(6))
                background = rippleBg(if (sel) Ui.SIGNAL else Ui.BAR, if (sel) Ui.SIGNAL else Ui.BORDER, this@NotificationsActivity, Radius.MD)
                isClickable = true
                isSelected = sel
                contentDescription = f.second + (if (n > 0) ", $n" else "")
                setOnClickListener {
                    filter = f.first
                    chipSig = ""
                    recSig = ""
                    render()
                }
            }
            val holder = FrameLayout(this)
            holder.addView(ImageView(this).apply {
                setImageResource(filterIcons[i])
                setColorFilter(fg)
            }, FrameLayout.LayoutParams(dp(22), dp(22), Gravity.CENTER))
            if (n > 0) holder.addView(tv(if (n > 99) "99+" else "$n", Type.CAPTION * 0.85f, if (sel) Ui.SIGNAL else onAccent(), true).apply {
                gravity = Gravity.CENTER
                minWidth = dp(16)
                setPadding(dp(3), 0, dp(3), 0)
                background = roundBg(if (sel) onFill(Ui.SIGNAL) else Ui.CYAN, 0, this@NotificationsActivity, Radius.PILL)
                // grows with large text (a fixed 16 dp cut the number off)
                minHeight = dp(16)
            }, FrameLayout.LayoutParams(WRAP, WRAP, Gravity.TOP or Gravity.END))
            item.addView(holder, lp(dp(40), dp(26)))
            item.addView(tv(f.second, Type.CAPTION, fg, sel).apply {
                gravity = Gravity.CENTER
                maxLines = 1
                setPadding(dp(2), dp(4), dp(2), 0)
            }, lp(WRAP, WRAP))
            chipRow.addView(item, lp(WRAP, WRAP, 1f).apply { if (i > 0) leftMargin = dp(6) })
        }
    }

    private fun renderRecords(loggedIn: Boolean) {
        val shown = entries.filter { filter.isEmpty() || (it.kind == "notif" && catOf(it) == filter) }
        val offline = loggedIn && !online()
        // the offline banner's "synced 5 min ago" counts on in place
        recordsBox.findViewWithTag<TextView>("offlineSince")?.let { v ->
            val words = offlineWords(p.lastRunTs)
            if (v.text.toString() != words) v.text = words
        }
        // nothing on the list moves with the clock, except "last checked" on an empty one
        val sig = "$loggedIn$offline:$filter:$seenBefore:${shown.size}:${shown.firstOrNull()?.ts}:${shown.firstOrNull()?.title}:${rowSig()}" +
            if (shown.isEmpty()) lastChecked() else ""
        if (sig == recSig) return
        recSig = sig
        if (!FloatingOli.still(this)) TransitionManager.beginDelayedTransition(recordsBox, AutoTransition().setDuration(180))
        recordsBox.removeAllViews()
        cards.clear()
        if (!loggedIn) recordsBox.addView(loggedOutBanner(), lp(MATCH, WRAP).apply { bottomMargin = dp(12) })
        if (offline) recordsBox.addView(offlineBanner(p.lastRunTs) { Scheduler.checkByHand(this) }, lp(MATCH, WRAP).apply { bottomMargin = dp(12) })
        if (shown.isEmpty()) {
            recordsBox.addView(emptyState(loggedIn), lp(MATCH, WRAP))
            return
        }
        val today = LocalDate.now(zone())
        val courses = Courses.all(this).map { it.code }
        val colours = Timetable.colours(this, courses)
        var heading = ""
        for (e in shown) {
            val day = DayLine.dayHeading(localDt(NotifyLog.atOf(e)).toLocalDate(), today)
            if (day != heading) {
                heading = day
                recordsBox.addView(sectionLabel(day), lp(MATCH, WRAP).apply { topMargin = dp(16); bottomMargin = dp(4) })
            }
            if (e.kind == "notif") {
                // a message about several courses carries no single one's label
                val about = if (!e.title.startsWith("Your lecturers' notes:")) 0
                    else courses.distinct().count { it in e.body || Shorts.display(this, it) in e.body }
                val code = if (about > 1) "" else DayLine.courseIn(e.title + " " + e.body, courses)
                val c = row(e, code, colours[code] ?: Ui.CYAN, if (about > 1) "$about courses" else "")
                cards[e.ts] = c
                recordsBox.addView(c, lp(MATCH, WRAP))
                recordsBox.addView(View(this).apply { setBackgroundColor(Ui.BORDER) }, lp(MATCH, dp(1)))
            } else {
                val count = if (e.n > 1) " (×${e.n})" else ""
                recordsBox.addView(tv("${hhmm(NotifyLog.atOf(e))} · ${NotifyLog.shown(e.title).text}$count", Type.CAPTION, Ui.YELLOW).apply { setPadding(0, dp(6), 0, dp(6)) })
            }
        }
        if (openTs > 0) {
            val target = cards[openTs]
            if (target != null) scroll.post { scroll.smoothScrollTo(0, maxOf(0, yIn(target, content) - dp(72))) }
            openTs = -1L
        }
    }

    private var savedStamp = ""
    private var savedSig = 0

    /**
     * What a row shows besides its record, read every 2 s: settings (course colours), the date (day headings), short
     * names, hidden and done marks, and the courses and deadlines in state.json. By content, as [dataSig], so a check
     * that saves nothing new does not fold an opened row; the content is read again only when the file changed.
     */
    internal fun rowSig(): String {
        fun prefs(n: String) = getSharedPreferences(n, MODE_PRIVATE).all
        val state = File(filesDir, "state.json")
        val settings = DataStamp.settingsVersion(this)
        val today = LocalDate.now(zone())
        val stamp = "${state.lastModified()}:${state.length()}:$settings:$today"
        if (stamp != savedStamp) {
            savedStamp = stamp
            val j = State.readOnly(this).j
            savedSig = listOf(Courses.all(this).map { it.code }, j.optJSONArray("deadlines")?.toString(), j.optJSONArray("overdue")?.toString()).hashCode()
        }
        // by prefix: "handDoneMs" (a check by hand) is not a mark
        val marks = prefs("health").filterKeys { k -> listOf("hidden", "done", "dueDone", "notif").any { k.startsWith(it) } }
        return "$settings:$today:$savedSig:${prefs("shorts").hashCode()}:${marks.hashCode()}"
    }

    private fun lastChecked(): String = if (p.lastRunTs == 0L) "Not checked yet." else "Last checked ${ago(p.lastRunTs)}."

    /** One calm line; the logged-out and offline states have their banner above it. */
    private fun emptyState(loggedIn: Boolean): View {
        val words = if (!loggedIn) "Nothing here yet." else
            (if (filter.isEmpty()) "You're all caught up." else "Nothing in this category.") + " " + lastChecked()
        return tv(words, Type.BODY, Ui.DIM).apply { setPadding(0, dp(24), 0, dp(24)) }
    }

    // ------------------------------------------------------------ one notification record
    private fun row(e: NotifyLog.Entry, code: String, tint: Int, several: String = ""): View {
        // a deadline reminder is done when its task is (marked here or on Home)
        val task = Checker.reminderTaskName(e.title)
        val done = NotifyLog.isDone(this, e.ts) || (task != null && Checker.isTaskDone(this, task, text = e.body))
        val cat = catOf(e)
        var open = e.ts == openTs
        val btns = if (e.buttons.isNotEmpty()) e.buttons else
            URL_RE.findAll(e.body).map { Pair("Open link", it.value) }.distinct().take(3).toList()

        // the swipe, the "Clear" button of an opened row and the accessibility action all do this
        val clear = {
            // hidden rather than deleted, so Undo can bring it straight back
            NotifyLog.hide(this, e.ts)
            logStamp = -1L
            recSig = ""
            render()
            undoBar("Notification removed") {
                NotifyLog.unhide(this, e.ts)
                logStamp = -1L
                recSig = ""
                render()
            }
        }
        val card = SwipeCard(this) { clear() }
        val clearAction = object : View.AccessibilityDelegate() {
            override fun onInitializeAccessibilityNodeInfo(v: View, info: AccessibilityNodeInfo) {
                super.onInitializeAccessibilityNodeInfo(v, info)
                info.addAction(AccessibilityNodeInfo.AccessibilityAction(AccessibilityNodeInfo.ACTION_DISMISS, "Clear"))
            }
            override fun performAccessibilityAction(v: View, action: Int, args: Bundle?): Boolean =
                if (action == AccessibilityNodeInfo.ACTION_DISMISS) { clear(); true } else super.performAccessibilityAction(v, action, args)
        }
        card.accessibilityDelegate = clearAction
        card.orientation = LinearLayout.VERTICAL
        card.setPadding(0, dp(12), 0, dp(12))

        val meta = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        if (code.isNotEmpty()) meta.addView(courseTag(Shorts.display(this, code), tint), lp(WRAP, WRAP).apply { rightMargin = dp(8) })
        if (several.isNotEmpty()) meta.addView(courseTag(several, tint), lp(WRAP, WRAP).apply { rightMargin = dp(8) })
        val kindWord = Cat.label(cat).lowercase().replaceFirstChar { it.uppercase() }
        meta.addView(iconText(Cat.icon(cat), "$kindWord · ${hhmm(NotifyLog.atOf(e))}", Type.CAPTION, Ui.DIM))
        card.addView(meta)

        var unread = NotifyLog.atOf(e) > seenBefore
        // a dot and bold, so it is not told by colour alone; TalkBack says "unread"
        val dot = View(this).apply {
            background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(Ui.CYAN) }
            contentDescription = "unread"
            visibility = if (unread) View.VISIBLE else View.GONE
        }
        val title = tv(NotifyLog.shown(unesc(e.title)).text, Type.BODY_L, Ui.TEXT).apply {
            ellipsize = TextUtils.TruncateAt.END
            setTypeface(typeface, if (unread) Typeface.BOLD else Typeface.NORMAL)
        }
        if (done) title.paintFlags = title.paintFlags or android.graphics.Paint.STRIKE_THRU_TEXT_FLAG
        card.addView(LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, dp(4), 0, 0)
            addView(dot, lp(dp(9), dp(9)).apply { topMargin = dp((7 * Ui.fontScale).toInt()); rightMargin = dp(8) })
            addView(title, lp(0, WRAP, 1f))
        })
        var body: TextView? = null
        val words = NotifyLog.shown(unesc(e.body.take(3000)))
        if (e.body.isNotEmpty()) {
            body = tv(words.text, Type.LABEL, Ui.DIM).apply {
                ellipsize = TextUtils.TruncateAt.END
                setLinkTextColor(Ui.CYAN)
                setPadding(0, dp(4), 0, 0)
                accessibilityDelegate = clearAction   // the text is its own TalkBack stop
            }
            card.addView(body)
        }

        // link buttons: the first is always visible, the rest appear when the card is opened
        val chips = ArrayList<TextView>()
        val extraChips = ArrayList<Pair<String, () -> Unit>>()
        if (cat == Cat.NEWS) {
            // announcement: open the course's forum instead of the one post
            val courseUrl = courseSiteId(e.body, e) ?: btns.firstOrNull()?.second?.let { courseSiteId(it, e) }
            val forumUrl = courseUrl?.replaceFirst("/course/view.php?id=", "/mod/forum/index.php?id=")
            if (!forumUrl.isNullOrEmpty()) extraChips.add(Pair("Check forum") { openUrl(forumUrl) })
        }
        if (cat == Cat.MATERIAL) {
            val courseUrl = courseSiteId(e.body, e) ?: btns.firstOrNull()?.second?.let { courseSiteId(it, e) }
            if (!courseUrl.isNullOrEmpty()) extraChips.add(Pair("View course materials") { openUrl(courseUrl) })
        }
        if (cat == Cat.DEADLINE) {
            extraChips.add(Pair(if (done) "Mark as not done" else "Mark as done") {
                if (done) {
                    NotifyLog.unmarkDone(this, e.ts)
                    if (task != null) Checker.setTaskDone(this, task, false, text = e.body)
                    logStamp = -1L; recSig = ""; render()
                } else {
                    // at once, as on Home
                    val mark = { on: Boolean ->
                        if (on) NotifyLog.markDone(this, e.ts) else NotifyLog.unmarkDone(this, e.ts)
                        if (task != null) Checker.setTaskDone(this, task, on, text = e.body)
                        logStamp = -1L; recSig = ""; render()
                    }
                    mark(true)
                    undoBar("Marked as done") { mark(false) }
                }
            })
            extraChips.add(Pair("Hide this (wrong?)") {
                // reminders carry only the task name ("Due in ~5h: Quiz 2"): hide that name everywhere
                // (Home, reminders, morning summary), not just this one line
                val taskName = Checker.reminderTaskName(e.title)
                val keys = listOfNotNull(taskName?.let { Checker.hiddenNameKey(it) })
                keys.forEach { NotifyLog.hideEvent(this, it, taskName.orEmpty()) }
                NotifyLog.hide(this, e.ts)
                logStamp = -1L
                recSig = ""
                render()
                undoBar("Deadline hidden") {
                    keys.forEach { NotifyLog.unhideEvent(this, it) }
                    NotifyLog.unhide(this, e.ts)
                    logStamp = -1L
                    recSig = ""
                    render()
                }
            })
        }
        val clearChip = button("Clear", Emphasis.TERTIARY, Ui.CYAN) { clear() }
        val chipLine = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, dp(8), 0, 0)
        }
        val chipScroll = HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
            addView(chipLine)
        }
        for ((i, b) in btns.withIndex()) {
            val chip = button(b.first, if (i == 0) Emphasis.SECONDARY else Emphasis.TERTIARY, Ui.CYAN) {
                if (b.second.startsWith(Notes.REVIEW)) review(b.second.removePrefix(Notes.REVIEW).toLongOrNull() ?: 0L) else openUrl(b.second)
            }
            // a document / slides / sheet / PDF / folder / video gets its icon (Drive, OneDrive, Spectrum files)
            FileKind.of(b.second, b.first)?.let { k ->
                chip.leadingIcon(k.icon)
                chip.contentDescription = "${b.first}, ${k.word}"
            }
            chips.add(chip)
            chipLine.addView(chip, lp(WRAP, WRAP).apply { rightMargin = dp(8) })
        }
        for (x in extraChips) {
            val chip = button(x.first, Emphasis.TERTIARY, Ui.CYAN) { x.second() }
            chips.add(chip)
            chipLine.addView(chip, lp(WRAP, WRAP).apply { rightMargin = dp(8) })
        }
        chipLine.addView(clearChip)
        card.addView(chipScroll)

        fun applyOpen() {
            title.maxLines = if (open) Int.MAX_VALUE else 2
            body?.maxLines = if (open) Int.MAX_VALUE else 2
            // a cut body ends in "…", so it shows there is more (D2)
            body?.ellipsize = if (open) null else android.text.TextUtils.TruncateAt.END
            // links make the text spannable, which turns ellipsizing off: folded, plain text (a tap opens the card);
            // open, the links come back
            body?.let { b ->
                b.movementMethod = null
                b.text = words.text
                if (open && words.links.isNotEmpty()) {
                    b.text = SpannableString(words.text).apply {
                        words.links.forEach { setSpan(URLSpan(it.url), it.from, it.to, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE) }
                    }
                    b.movementMethod = LinkMovementMethod.getInstance()
                }
            }
            body?.setTextColor(if (open) Ui.TEXT else Ui.DIM)
            for ((i, c) in chips.withIndex()) c.visibility = if (i == 0 || open) View.VISIBLE else View.GONE
            clearChip.visibility = if (open) View.VISIBLE else View.GONE
            chipScroll.visibility = if (chips.isNotEmpty() || open) View.VISIBLE else View.GONE
            if (open && unread) {
                unread = false
                dot.visibility = View.GONE
                title.setTypeface(Typeface.create(title.typeface, Typeface.NORMAL), Typeface.NORMAL)
            }
        }
        fun toggle() {
            if (!FloatingOli.still(this)) TransitionManager.beginDelayedTransition(recordsBox, AutoTransition().setDuration(180))
            open = !open
            applyOpen()
        }
        applyOpen()
        card.background = rippleBg(Ui.BG, Ui.BG, this, Radius.SM)
        card.setOnClickListener { toggle() }
        body?.setOnClickListener { toggle() }       // tapping plain text still expands; tapping a link opens it
        return card
    }

    /** The sheet a tapped note notification opens: Home's, which also says when nothing is left to answer. */
    private fun review(courseId: Long) = startActivity(Intent(this, MainActivity::class.java)
        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        .putExtra(MainActivity.EXTRA_NOTE, courseId))

    // ------------------------------------------------------------ intent from a phone notification
    private fun handleIntent(i: Intent?) {
        if (i == null) return
        val ts = i.getLongExtra(EXTRA_TS, -1L)
        if (ts > 0) {
            // opened from a notification: show that record, opened and scrolled into view
            i.removeExtra(EXTRA_TS)
            openTs = ts
            filter = ""
            chipSig = ""
            recSig = ""
            logStamp = -1L
            if (::recordsBox.isInitialized) render()
        }
    }
}
