package my.spectrum.notify

import android.Manifest
import android.animation.ObjectAnimator
import android.animation.ValueAnimator
import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.content.pm.PackageManager
import org.json.JSONArray
import org.json.JSONObject
import android.graphics.Typeface
import android.view.MotionEvent
import kotlin.math.abs
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.TextUtils
import android.text.method.LinkMovementMethod
import android.text.util.Linkify
import android.transition.AutoTransition
import android.transition.TransitionManager
import android.view.Gravity
import android.view.Window
import android.view.View
import android.view.ViewGroup
import android.view.animation.LinearInterpolator
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * Home ("Today"): the day as one line. Classes and events hang off a time rail with a "now" line; the next class is a
 * card with its leave-by time and buttons; then the To do card (every deadline, TodoCard.kt), the next day's classes
 * and your events.
 * The order is worked out by [DayLine.arrange]. Settings (and the login there) is the gear in the header.
 */
class MainActivity : BaseActivity() {
    companion object {
        private const val MATCH = ViewGroup.LayoutParams.MATCH_PARENT
        private const val WRAP = ViewGroup.LayoutParams.WRAP_CONTENT
        /** A course id (Long): open the question about that course's note (NoteCard.kt). The notification sends it. */
        const val EXTRA_NOTE = "note"
        /** The To do widget's "+": open the add window. */
        const val EXTRA_ADD_TODO = "addTodo"
    }

    internal lateinit var p: Prefs
    internal val setup = SetupState()
    internal lateinit var scroll: ScrollView
    private lateinit var content: LinearLayout
    private lateinit var greetTitle: TextView
    private lateinit var greetSub: TextView
    private lateinit var syncLabel: TextView
    private lateinit var refreshBtn: ImageButton
    internal lateinit var setupBox: LinearLayout
    private lateinit var heroBox: LinearLayout   // the day line down to the next class
    private lateinit var restBox: LinearLayout   // what comes after it today
    private lateinit var noteCard: NoteCard      // a lecturer's note to answer, between the two
    private lateinit var nextBox: LinearLayout   // the next day with classes, below the To do card
    internal lateinit var whatsNewBox: LinearLayout
    internal var whatsNewSig = "-"
    private lateinit var todoSection: LinearLayout
    private lateinit var todoFold: Fold
    private lateinit var eventsFold: Fold
    /** The Get set up card's fold, while the card shows (SetupGuide). */
    internal var setupFold: Fold? = null
    private lateinit var todoList: LinearLayout
    private lateinit var eventsSection: LinearLayout
    private lateinit var eventsList: LinearLayout
    private lateinit var bellDot: View

    private val handler = Handler(Looper.getMainLooper())
    private var heroSig = ""
    private var todoSig = ""
    private var eventsSig = ""
    private var ov = Checker.Overview(emptyList(), emptyList())
    internal var ovAt = 0L
    private var entries: List<NotifyLog.Entry> = emptyList()
    private var logStamp = -1L
    private var refreshing = false
    /** The header toggle redraws the page; a running check would be lost, so it waits. */
    fun isRefreshing() = refreshing
    private lateinit var pull: PullLayout
    private var spin: ObjectAnimator? = null
    private lateinit var refreshBar: android.widget.ProgressBar
    private var skelAnim: ObjectAnimator? = null
    private var wasLoading = false
    /** Logged in, but the first check has not finished yet: Home has nothing to show. */
    private fun firstLoad() = p.loggedIn && p.lastRunTs == 0L && p.lastError.isEmpty()
    /** "3 earlier today" opened. */
    private var showEarlier = false
    /** The day line's words and bar that move with the clock; refreshed in place, so TalkBack keeps its place. */
    private val ticks = ArrayList<(Long) -> Unit>()

    private fun <V : TextView> V.ticking(now: Long, words: (Long) -> String): V {
        text = words(now)
        ticks.add { t ->
            val w = words(t)
            if (text.toString() != w) { text = w }
        }
        return this
    }
    /** The now line draws itself once per visit. */
    private var drawNow = true

    private val ticker = object : Runnable {
        override fun run() {
            render()
            // 30s: only the countdown text needs frequent updates; during the first check, look for its result every 1.5 s
            handler.postDelayed(this, if (firstLoad()) 1500 else 30000)
        }
    }

    // ------------------------------------------------------------ lifecycle
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        p = Prefs(this)
        applyBars()
        // the notification permission is asked from the "Get set up" card, with the reason shown first
        buildUi()
        // rebuilt by Android: the widget's "+" was tapped long ago
        if (savedInstanceState != null) intent.removeExtra(EXTRA_ADD_TODO)
        handleIntent(intent)
        // auto-detect courses + Occ on open when data is stale; it reads the login token from the encrypted store,
        // which can take seconds to unlock on a slow phone, so not on the main thread
        Thread { Scheduler.startupCheck(applicationContext) }.start()
        Scheduler.ensurePolling(this)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleIntent(intent)
    }

    override fun onUserInteraction() {
        super.onUserInteraction()
        if (::noteCard.isInitialized) noteCard.touched()
        SeasonScene.touched()   // wakes the header's scene from its rest
    }

    override fun onResume() {
        super.onResume()
        recreateIfLookChanged()
        // the timetable's UM classes follow your saved Occ (repairs ones Settings left on an old Occ)
        Timetable.migrateAttPins(this)
        if (Timetable.syncOccs(this).isNotEmpty()) Timetable.changed(this)
        ovAt = 0L
        heroSig = ""
        todoSig = ""   // a course may have been renamed in Courses
        drawNow = true
        java.time.LocalDate.now(zone()).let { PhoneCalendar.refresh(this, it, it.plusDays(7), force = true) { todoSig = ""; render() } }
        handler.post(ticker)
        pull.sync()
        // the Occ dialog was still open when the screen was rebuilt (you switched apps): bring it back, picks kept
        if (getSharedPreferences("health", MODE_PRIVATE).getBoolean(semFlag("occDialogOpen"), false)) confirmOccDialog(manual = true)
        else confirmOccDialog()
    }

    override fun onDestroy() {
        // the screen is going (e.g. rebuilt while you were in another app): close the Occ dialog quietly, without
        // counting it as answered, so onResume of the new screen reopens it with your picks
        setup.occDialog?.let { it.setOnDismissListener(null); it.dismiss() }
        setup.occDialog = null
        super.onDestroy()
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        setup.sig = ""
        render()
    }

    override fun onPause() {
        super.onPause()
        handler.removeCallbacks(ticker)
    }

    // ------------------------------------------------------------ small helpers



    private fun firstName(): String {
        val n = p.userName.trim().split(" ").firstOrNull().orEmpty()
        return if (n.isEmpty()) "" else n.lowercase().replaceFirstChar { it.uppercase() }
    }

    // ------------------------------------------------------------ layout
    internal fun buildUi() {
        val root = FrameLayout(this).apply { setBackgroundColor(Ui.BG) }
        content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(8), dp(20), dp(80))   // the last row scrolls clear of Oli and "back to top"
        }
        scroll = ScrollView(this).apply {
            isVerticalScrollBarEnabled = false
            addView(content)
        }
        // scrollable column, bottom bar pinned under it (weighted heights so scrolling works)
        val page = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        // the page scrolls under the floating What's new note (whatsNewBox, added once it exists below)
        val scrollHolder = FrameLayout(this)
        pull = PullLayout(this, scroll)
        scrollHolder.addView(pull, FrameLayout.LayoutParams(MATCH, MATCH))
        page.addView(scrollHolder, lp(MATCH, 0, 1f))

        // app title row: THE shared header (same implementation as every page)
        // the date is the page title, in the same header as every tab (toolbox, theme switch and Settings at its end)
        val topRow = headerRow("", toolbox = true)
        greetTitle = topRow.findViewWithTag<TextView>("headerTitle").apply {
            maxLines = 1
            setAutoSizeTextTypeUniformWithConfiguration(16, (Type.HEADLINE * Ui.fontScale).toInt(), 1, android.util.TypedValue.COMPLEX_UNIT_SP)
        }
        // pinned above the scrolling page, like every other tab's header (it used to scroll away)
        topRow.setPadding(dp(20), dp(10), dp(8), dp(6))
        // a season theme puts its drawing behind the date (Home only; the other tabs stay flat)
        page.addView(seasonHeader(topRow), 0, lp(MATCH, WRAP))

        // greeting and sync state under it, with the refresh button; no card of their own
        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val texts = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        greetSub = tv("", Type.BODY, Ui.DIM)
        syncLabel = tv("", Type.CAPTION, Ui.DIM).apply { setPadding(0, dp(4), 0, 0) }
        texts.addView(greetSub)
        texts.addView(syncLabel)
        header.addView(texts, lp(0, WRAP, 1f))
        refreshBtn = ImageButton(this).apply {
            tag = "guide:refresh"
            setImageResource(R.drawable.ic_refresh)
            setColorFilter(Ui.CYAN)
            background = android.graphics.drawable.RippleDrawable(
                android.content.res.ColorStateList.valueOf(Ui.tint(Ui.CYAN, 60)), null,
                roundBg(0xFFFFFFFF.toInt(), 0, this@MainActivity, Radius.PILL),
            )
            contentDescription = "Check Spectrum now"
            setOnClickListener { startRefresh() }
        }
        header.addView(refreshBtn, lp(dp(Ui.touch(48)), dp(Ui.touch(48))))
        content.addView(header, lp(MATCH, WRAP).apply { bottomMargin = dp(8) })
        // shows a check is running, so you are not left counting (ticket SN-N3UAY)
        refreshBar = android.widget.ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
            isIndeterminate = true
            indeterminateTintList = android.content.res.ColorStateList.valueOf(Ui.CYAN)
            visibility = View.INVISIBLE
            contentDescription = "Checking Spectrum"
        }
        content.addView(refreshBar, lp(MATCH, dp(4)).apply { bottomMargin = dp(8) })

        // after an update, once: a small note floating above the bottom bar (WhatsNew.kt, R1); empty the rest of the time
        whatsNewBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }

        // the day line
        heroBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        content.addView(heroBox, lp(MATCH, WRAP))
        noteCard = NoteCard(this, { ovAt = 0L; heroSig = ""; todoSig = ""; render() })
        content.addView(noteCard.box, lp(MATCH, WRAP))
        restBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        content.addView(restBox, lp(MATCH, WRAP))

        // right after today's last stop: what there is to do, and the deadlines further off
        todoSection = LinearLayout(this).apply {
            tag = "guide:due"
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
        }
        // folds like the Settings cards, with a one-line summary (R2)
        todoFold = foldCard("To do", R.drawable.ic_check, "todo") { render() }
        todoSection.addView(todoFold.card, lp(MATCH, WRAP).apply { topMargin = dp(16) })
        todoList = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        todoFold.body.addView(todoList)
        content.addView(todoSection, lp(MATCH, WRAP))

        nextBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        content.addView(nextBox, lp(MATCH, WRAP))
        // the setup guide comes after the day (it used to push the class below the fold)
        setupBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        content.addView(setupBox, lp(MATCH, WRAP))   // its gap lives on the card, so an empty box adds none

        // user-created events, next 7 days: a simple list, tap to edit
        eventsSection = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
        }
        eventsFold = foldCard("Your events", R.drawable.ic_date_range, "events") { render() }
        eventsSection.addView(eventsFold.card, lp(MATCH, WRAP).apply { topMargin = dp(16) })
        eventsList = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        eventsFold.body.addView(eventsList)
        content.addView(eventsSection, lp(MATCH, WRAP))

        scrollHolder.addView(whatsNewBox, FrameLayout.LayoutParams(MATCH, WRAP, Gravity.BOTTOM).apply {
            leftMargin = dp(12); rightMargin = dp(12); bottomMargin = dp(12)
        })

        // shared bottom bar; keep a reference to the Inbox dot for the unread marker
        bellDot = addNavBar(page, MainActivity::class.java).navBellDot()
        root.addView(page, FrameLayout.LayoutParams(MATCH, MATCH))

        // "back to top" and Oli in the bar
        attachToolbox(root, scroll)
        setContentView(root)
        topRow.findViewWithTag<View>("headerTitle").accessibilityDelegate = pull.refreshAction()
        pull.onChange = { render() }
    }

    // ------------------------------------------------------------ refresh button
    private fun startRefresh() {
        pull.check()
    }

    /** Home's button, bar and line follow the check every page shares ([PullCheck]). True when one just ended. */
    private fun syncRefresh(): Boolean {
        val running = PullCheck.running(this)
        if (running == refreshing) return false
        refreshing = running
        if (running) {
            if (!animationsOff()) spin = ObjectAnimator.ofFloat(refreshBtn, View.ROTATION, 0f, 360f).apply {
                duration = 900
                repeatCount = ValueAnimator.INFINITE
                interpolator = LinearInterpolator()
                start()
            }
            return false
        }
        spin?.cancel()
        refreshBtn.rotation = 0f
        ovAt = 0L
        heroSig = ""
        todoSig = ""
        return true
    }

    /** Dot on the bell while there are notifications you have not opened yet. */
    private fun renderBell() {
        val unread = entries.any { it.kind == "notif" && NotifyLog.atOf(it) > p.lastSeen }
        bellDot.visibility = if (unread) View.VISIBLE else View.GONE
    }

    // ------------------------------------------------------------ rendering
    internal fun render() {
        syncRefresh()
        val loggedIn = p.loggedIn
        val loading = firstLoad()
        // the first check just finished: read its data now, not up to 15 s later
        if (wasLoading && !loading) { ovAt = 0L; heroSig = ""; todoSig = "" }
        wasLoading = loading
        refreshBar.visibility = if (refreshing || loading) View.VISIBLE else View.INVISIBLE
        val nowMs = System.currentTimeMillis()
        if (nowMs - ovAt > 15000) {
            ov = try { Checker.overview(this) } catch (e: Exception) { Checker.Overview(emptyList(), emptyList()) }
            ovAt = nowMs
        }
        val st = NotifyLog.stamp(this)
        if (st != logStamp) {
            logStamp = st
            entries = NotifyLog.entries(this).filter { !(it.kind == "sys" && it.title == "Check OK") }.asReversed()
        }
        renderHeader(loggedIn)
        renderWhatsNew()
        renderSetup(loggedIn)
        renderDay(loggedIn)
        noteCard.show(loggedIn && !loading, intent)
        renderTodo(loggedIn)
        renderEvents()
        Fold.showHint(this, listOf(todoFold, setupFold, eventsFold))
        renderBell()
    }

    private fun renderHeader(loggedIn: Boolean) {
        val h = LocalDateTime.now(zone()).hour
        val hello = if (h < 12) "Good morning" else if (h < 18) "Good afternoon" else "Good evening"
        val name = if (loggedIn) firstName() else ""
        val greeting = if (name.isEmpty()) hello else "$hello, $name"
        greetTitle.text = LocalDateTime.now(zone()).format(DateTimeFormatter.ofPattern("EEE d MMM", Locale.ENGLISH))
        val left = ov.classes.count { isToday(it.start) }
        // while the first check runs the count is not known yet
        greetSub.text = if (!loggedIn || firstLoad()) greeting else
            greeting + " · " + (if (left == 0) "no more classes today" else if (left == 1) "1 class left today" else "$left classes left today")

        val ts = p.lastRunTs
        when {
            !loggedIn -> { syncLabel.text = "● Not logged in"; syncLabel.setTextColor(Ui.RED) }
            refreshing || firstLoad() -> { syncLabel.text = "● Checking Spectrum…"; syncLabel.setTextColor(Ui.CYAN) }
            "invalidtoken" in p.lastError -> { syncLabel.text = "● Spectrum ended the login. Tap refresh to log in again."; syncLabel.setTextColor(Ui.RED) }
            p.lastError.isNotEmpty() -> {
                // a failure with no plain words would show as raw text (codes, addresses): leave it out
                val why = Checker.friendly(p.lastError).takeIf { it != p.lastError }?.let { "$it " }.orEmpty()
                syncLabel.text = "● Last check failed. ${why}Tap refresh to retry."; syncLabel.setTextColor(Ui.RED)
            }
            ts == 0L -> { syncLabel.text = "● Not checked yet. Tap refresh."; syncLabel.setTextColor(Ui.DIM) }
            else -> { syncLabel.text = "● Synced ${ago(ts)}"; syncLabel.setTextColor(Ui.GREEN) }
        }

    }

    /** The pencil beside Join class or Attendance: the same pickers the Courses page uses, then everything redraws. */
    private fun editHeroLink(c: Checker.ClassItem, join: Boolean) {
        val code = c.code.ifEmpty { c.course }
        val pref = Links.prefOf(this, c)
        val kind = if (!AttendancePicker.hasBothKinds(this, code)) "" else when (pref) { true -> "lec"; false -> "tut"; null -> "" }
        val done = { ovAt = 0L; heroSig = ""; render() }   // the pickers already call Timetable.changed; re-read the class list now
        if (join) editMeetingLink(code, kind, after = done)
        else AttendancePicker.open(this, code, if (c.courseId != 0L) c.courseId else Links.courseIdForCode(this, code), kind, done)
    }

    /**
     * [onEdit]: the button and a pencil share one frame, so the link behind the button can be changed from here
     * (ticket SN-CYA4Y). The pencil is read out as [editSaid].
     */
    private fun action(
        label: String, emphasis: Emphasis, accent: Int = Ui.CYAN,
        editSaid: String = "", onEdit: (() -> Unit)? = null, onClick: () -> Unit,
    ): View {
        val main = button(label, emphasis, accent, onClick)
        if (accent == Ui.ACCENT) main.setTextColor(Ui.ON_ACCENT)
        return if (onEdit == null) main else withPencil(main, emphasis, accent, editSaid, onEdit)
    }

    private fun column() = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(0, dp(8), 0, dp(10)) }

    /** Grey stops in the shape of the day line, pulsing while the first check runs. */
    private fun skeleton(): View {
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        box.addView(tv("Getting your classes and deadlines from Spectrum…", Type.LABEL, Ui.DIM).apply { setPadding(0, 0, 0, dp(8)) })
        val rows = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS }
        for (tall in listOf(24, 96, 24, 24)) {
            val body = column()
            body.addView(View(this).apply { background = roundBg(Ui.BORDER, Ui.BORDER, this@MainActivity, Radius.SM) }, lp(dp(160), dp(16)))
            body.addView(View(this).apply { background = roundBg(Ui.BORDER, Ui.BORDER, this@MainActivity, Radius.SM) }, lp(MATCH, dp(tall)).apply { topMargin = dp(8) })
            rows.addView(stopRow("", Mark.LATER, body), lp(MATCH, WRAP))
        }
        box.addView(rows)
        // with animations off in system settings this ends at once and the blocks stay still
        skelAnim = ObjectAnimator.ofFloat(rows, View.ALPHA, 1f, 0.4f).apply {
            duration = 800; repeatMode = ValueAnimator.REVERSE; repeatCount = ValueAnimator.INFINITE; start()
        }
        return box
    }


    /** Your events and the phone calendar's from today for [days] days, one row per event (not one per day it crosses). */
    private fun eventRows(today: java.time.LocalDate): List<Pair<Events.Event, java.time.LocalDate>> {
        // heals the list when a far-month load from another screen replaced the cache
        if (!PhoneCalendar.covers(today, today.plusDays(7))) PhoneCalendar.refresh(this, today, today.plusDays(7)) { heroSig = ""; todoSig = ""; render() }
        return (Events.all(this) + PhoneCalendar.firstPieces(PhoneCalendar.cached(this, today, today.plusDays(7))))
            .flatMap { e -> e.upcoming(today, 7).map { (d, _) -> e to d } }
    }

    private fun dayItems(today: java.time.LocalDate): List<DayLine.Item<Any>> {
        fun at(d: java.time.LocalDate, min: Int) = d.atStartOfDay(zone()).toEpochSecond() + min * 60L
        val classes = Checker.classes(this).map {
            DayLine.Item<Any>(DayLine.Kind.CLASS, it.start, it.end, it, off = Timetable.cancelledAt(this, it.code.ifEmpty { it.course }, it.start))
        }
        val events = eventRows(today).map { (e, d) ->
            val start = if (e.allDay) at(d, 0) else at(d, e.startTime)
            val end = if (e.allDay) at(d.plusDays(e.days.toLong()), 0)
                else at(if (e.endTime < e.startTime) d.plusDays(1) else d, e.endTime)
            DayLine.Item<Any>(DayLine.Kind.EVENT, start, end, e to d, e.allDay)
        }
        return classes + events
    }

    private fun renderDay(loggedIn: Boolean) {
        val now = System.currentTimeMillis() / 1000
        val loading = firstLoad()
        val offline = loggedIn && !online()
        val today = java.time.LocalDate.now(zone())
        val items = if (loading) emptyList() else try { dayItems(today) } catch (_: Exception) { emptyList() }
        val plan = DayLine.arrange(items, now, zone())
        // with no class ahead, the header counts what is left to do
        val left = if (loggedIn && plan.next == null) TodayList.of(this, now, ov.due).count { !it.done } else 0
        // no clock in the signature: the page is rebuilt when the line or its data changes, not every minute
        val sig = "$loggedIn$loading$offline$showEarlier$today${DataStamp.settingsVersion(this)}:$left${ov.due.isEmpty()}:" +
            DayLine.signature<Any>(plan, now) { it.toString() }
        if (sig == heroSig) { ticks.forEach { it(now) }; return }
        heroSig = sig
        ticks.clear()
        skelAnim?.cancel(); skelAnim = null
        heroBox.removeAllViews()
        restBox.removeAllViews()
        nextBox.removeAllViews()
        if (loading) { heroBox.addView(skeleton(), lp(MATCH, WRAP)); return }

        if (!loggedIn) heroBox.addView(loggedOutBanner(), lp(MATCH, WRAP).apply { bottomMargin = dp(8) })
        if (offline) {
            val banner = offlineBanner(p.lastRunTs) { startRefresh() }
            banner.findViewWithTag<TextView>("offlineSince").ticking(now) { offlineWords(p.lastRunTs) }
            heroBox.addView(banner, lp(MATCH, WRAP).apply { bottomMargin = dp(8) })
        }
        val next = plan.next
        val nextToday = next != null && localDt(next.start).toLocalDate() == today
        val timedToday = plan.done.isNotEmpty() || plan.before.isNotEmpty() || nextToday || plan.after.isNotEmpty()
        if (!nextToday) heroBox.addView(noClassHeader(loggedIn, plan.done.isNotEmpty(), next, left), lp(MATCH, WRAP).apply { bottomMargin = dp(8) })
        for (i in plan.allDay) heroBox.addView(stop(i, now, "All day"), lp(MATCH, WRAP))

        // ended classes: the last two show, older ones fold into one line so the next class stays in view
        val (folded, ended) = DayLine.foldDone(plan.done, showEarlier)
        if (folded > 0) {
            val more = tv("$folded ${if (folded == 1) "class" else "classes"} earlier today. Show", Type.LABEL, Ui.CYAN, true).apply {
                minHeight = dp(Ui.touch(48)); gravity = Gravity.CENTER_VERTICAL
                isClickable = true; pressRipple(Radius.SM)
                setOnClickListener { showEarlier = true; heroSig = ""; render() }
            }
            heroBox.addView(stopRow("", Mark.DONE, more), lp(MATCH, WRAP))
        }
        for (i in ended) heroBox.addView(stop(i, now), lp(MATCH, WRAP))
        // while a class is on, its own card says so; the line comes back when it ends
        val classOn = nextToday && next!!.start <= now
        if (timedToday && !classOn) {
            val line = nowLine(hhmm(now))
            (line.getChildAt(0) as TextView).ticking(now) { "${hhmm(it)} now" }
            heroBox.addView(line, lp(MATCH, WRAP))
            if (drawNow && !FloatingOli.still(this)) line.findViewWithTag<View>("nowLine").apply {
                pivotX = 0f; scaleX = 0f
                animate().scaleX(1f).setDuration(250).setInterpolator(android.view.animation.DecelerateInterpolator(2f)).start()
            }
            drawNow = false
        }
        for (i in plan.before) heroBox.addView(stop(i, now), lp(MATCH, WRAP))
        if (nextToday) {
            heroBox.addView(nextStop(next!!.ref as Checker.ClassItem, now), lp(MATCH, WRAP))
            for (i in plan.after) restBox.addView(stop(i, now), lp(MATCH, WRAP))
        }

        val day = plan.nextDay
        if (day != null) {
            val name = if (day == today.plusDays(1)) "Tomorrow" else day.format(DateTimeFormatter.ofPattern("EEEE d MMM", Locale.ENGLISH))
            nextBox.addView(sectionLabel(name), lp(MATCH, WRAP).apply { topMargin = dp(16); bottomMargin = dp(4) })
            // a cancelled class before that day's first real one keeps its place above the card
            val card = next?.takeIf { !nextToday }
            val (above, below) = plan.later.partition { card != null && it.start < card.start }
            for (i in above) nextBox.addView(stop(i, now), lp(MATCH, WRAP))
            card?.let { nextBox.addView(nextStop(it.ref as Checker.ClassItem, now), lp(MATCH, WRAP)) }
            for (i in below) nextBox.addView(stop(i, now), lp(MATCH, WRAP))
        }
        if (loggedIn && !nextToday) nextBox.addView(FlowRow(this, dp(8)).apply {
            addView(action("Add an event", Emphasis.PRIMARY) { EventsUi.editor(this@MainActivity, null, { heroSig = ""; todoSig = ""; render() }, today) })
            addView(action("Open week", Emphasis.SECONDARY) { startActivity(Intent(this@MainActivity, TimetableActivity::class.java)) })
        }, lp(MATCH, WRAP).apply { topMargin = dp(12) })
    }

    /** Above the line when no class is left today: why, and when the next one is. */
    private fun noClassHeader(loggedIn: Boolean, hadClass: Boolean, next: DayLine.Item<Any>?, left: Int): View = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        tag = "guide:hero"
        setPadding(0, dp(8), 0, 0)
        val today = java.time.LocalDate.now(zone())
        val inBreak = loggedIn && !AcademicCalendar.inTeaching(this@MainActivity, today)
        // say which part of the calendar it is (break, revision, exams…), not "semester break" for all of them
        val period = AcademicCalendar.describe(this@MainActivity, today) ?: "No teaching today"
        // logged out the app knows nothing about today, so it does not say there is no class
        if (loggedIn) addView(tv(
            if (inBreak) "$period: classes are hidden until teaching resumes" else if (hadClass) "No more classes today" else "No classes today",
            Type.HEADLINE, Ui.TEXT, true,
        ))
        val more = when {
            next != null -> "Your next class is ${dayLabel(next.start)} ${hhmm(next.start)}."
            left > 0 -> "$left ${if (left == 1) "thing" else "things"} left to do."
            loggedIn && ov.due.isEmpty() -> "Enjoy the free time. New updates will appear below."
            else -> ""
        }
        if (more.isNotEmpty()) addView(tv(more, Type.BODY, Ui.DIM).apply { setPadding(0, dp(4), 0, 0) })
    }

    /** A stop that is not the big card: a class or an event. Tap opens what the old cards opened. */
    private fun stop(i: DayLine.Item<Any>, now: Long, time: String = hhmm(i.start)): View {
        val body = column()
        var mark = Mark.LATER
        var colour = Ui.PURPLE
        val tap: () -> Unit
        val said: String
        when (val r = i.ref) {
            is Checker.ClassItem -> {
                val ended = r.end <= now
                val code = r.code.ifEmpty { r.course }
                val venue = Timetable.venueAt(this, code, r.start)
                val live = !ended && now >= r.start && venue != Timetable.NO_CLASS
                mark = if (ended) Mark.DONE else Mark.LATER
                val name = Shorts.display(this, r.course)
                body.addView(courseTag(name, courseColour(r.course)), lp(WRAP, WRAP))
                val sub = DayTimeline.courseTitle(this, code, r.full, r.name)
                if (sub.isNotEmpty()) body.addView(tv(sub, Type.BODY, if (ended) Ui.DIM else Ui.TEXT).apply {
                    maxLines = 2; ellipsize = TextUtils.TruncateAt.END; setPadding(0, dp(3), 0, 0)
                })
                body.addView(tv("", Type.CAPTION, if (live) Ui.TEXT else Ui.DIM, live).ticking(now) { t ->
                    (if (ended) "Ended ${hhmm(r.end)}" else if (live) "Now, ends ${relIn(r.end - t)}" else "To ${hhmm(r.end)}") +
                        (if (venue.isNotEmpty()) " · $venue" else "")
                })
                if (!ended && r.link.isJoinable() && (venue == "Online" || venue.isEmpty()))
                    body.addView(action("Join class", Emphasis.SECONDARY, editSaid = "Change meeting link", onEdit = { editHeroLink(r, join = true) }) { openUrl(r.link); AttendanceMark.joined(this, r) },
                        lp(WRAP, WRAP).apply { topMargin = dp(6) })
                tap = { courseSheet(r) }
                said = "$name, ${hhmm(r.start)} to ${hhmm(r.end)}" + (if (venue.isNotEmpty()) ", $venue" else "") +
                    (if (ended) ", ended" else if (live) ", happening now" else "")
            }
            else -> {
                val (e, d) = @Suppress("UNCHECKED_CAST") (r as Pair<Events.Event, java.time.LocalDate>)
                mark = Mark.EVENT
                colour = e.tint()
                body.addView(tv(e.title, Type.BODY, Ui.TEXT, true))
                body.addView(tv(EventsUi.timeRange(e) + if (e.place.isNotEmpty()) " · ${e.place}" else "", Type.CAPTION, Ui.DIM))
                tap = { EventsUi.open(this, e) { heroSig = ""; todoSig = ""; render() } }
                said = "Your event: ${e.title}, ${EventsUi.whenLabel(e, d)}"
            }
        }
        return stopRow(time, mark, body, colour).apply {
            minimumHeight = dp(Ui.touch(48))
            isClickable = true; isFocusable = true
            pressRipple(Radius.SM)
            contentDescription = said
            setOnClickListener { tap() }
        }
    }

    private fun courseColour(course: String): Int = Timetable.colours(this, setOf(course))[course] ?: Ui.CYAN

    /** The next (or running) class: the card with everything you need before leaving. */
    private fun nextStop(c: Checker.ClassItem, now: Long): View {
        val live = now >= c.start
        val code = c.code.ifEmpty { c.course }
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            tag = "guide:hero"
            setPadding(dp(14), dp(12), dp(14), dp(12))
            background = roundBg(Ui.BAR, Ui.BORDER, this@MainActivity, Radius.MD)
            elevation = dp(1).toFloat()
        }
        val name = Shorts.display(this, c.course)
        card.addView(courseTag(name, courseColour(c.course)), lp(WRAP, WRAP))
        val sub = DayTimeline.courseTitle(this, code, c.full, c.name)
        if (sub.isNotEmpty()) card.addView(tv(sub, Type.TITLE, Ui.TEXT, true).apply {
            maxLines = 3; ellipsize = TextUtils.TruncateAt.END; setPadding(0, dp(6), 0, 0)
        })
        // ticket SN-CKHNR: who teaches it, from the UM timetable for your Occ; HCI's event name
        // already carries "(DR LECTURER)", so only add the line when the name does not say
        val who = Timetable.choiceOf(this, Timetable.slotAt(this, code, c.start))?.detail().orEmpty()
        if (who.isNotEmpty() && !nameHasLecturer(c.name, who)) card.addView(tv(who, Type.BODY, Ui.DIM).apply { setPadding(0, dp(2), 0, 0) })
        card.addView(tv("${dayLabel(c.start)}, ${hhmm(c.start)}–${hhmm(c.end)}", Type.BODY_L, Ui.TEXT).apply { setPadding(0, dp(4), 0, 0) })
        val status: (Long) -> String = { if (live) "Happening now, ends ${relIn(c.end - it)}" else "Starts ${relIn(c.start - it)}" }
        card.addView(tv("", Type.BODY, Ui.TEXT, true).ticking(now, status))
        var leaveBy: ((Long) -> String)? = null

        // getting there: when to leave, then the shuttle to catch or the walk
        var walk: String? = null
        if (!live) {
            val z = localDt(c.start)
            val trip = try { Shuttle.tripFor(this, code, z.toLocalDate(), z.hour * 60 + z.minute) } catch (_: Exception) { null }
            val line = trip?.let { Shuttle.line(this, it) }
            if (trip != null && line != null) {
                walk = Shuttle.walkUrl(trip)
                trip.leaveAt?.let { at ->
                    val leave = z.toLocalDate().atStartOfDay(zone()).toEpochSecond() + at * 60L
                    val words: (Long) -> String = { t ->
                        if (leave <= t) "Leave now" else "Leave by ${ShuttleModel.fmt(at)}" + if (leave - t < 12 * 3600) ", ${relIn(leave - t)}" else ""
                    }
                    leaveBy = words
                    card.addView(tv("", Type.TITLE, Ui.YELLOW, true).apply { setPadding(0, dp(8), 0, 0) }.ticking(now, words))
                }
                val text = line.removePrefix("🚌 ").removePrefix("🚶 ").replace(Regex(""", leave by \d{1,2}:\d{2}"""), "")
                val bus = walk == null
                card.addView(iconText(if (bus) R.drawable.lk_bus else R.drawable.ic_walk, text, Type.LABEL, Ui.DIM, trailing = if (bus) R.drawable.ic_chevron_right else 0).apply {
                    setPadding(0, dp(6), 0, dp(2))
                    if (bus) {
                        minHeight = dp(Ui.touch(48))
                        isClickable = true; pressRipple(Radius.SM)
                        contentDescription = "$text. Tap for shuttle times"
                        setOnClickListener {
                            val ride = (trip.plan as? ShuttleModel.Plan.Bus)?.ride
                            startActivity(Intent(this@MainActivity, ShuttleActivity::class.java)
                                .putExtra(ShuttleActivity.EXTRA_ROUTE, ride?.route?.id)
                                .putExtra(ShuttleActivity.EXTRA_FROM, ride?.let { r -> r.route.stops[r.fromIdx] }))
                        }
                    }
                }, lp(MATCH, WRAP))
            }
        }
        // where the class is, from trusted data only (your choice, the course setting, the UM timetable);
        // a link found on Spectrum gives Join class only when the class is not known to be in a room
        val venue = Timetable.venueAt(this, code, c.start)
        val hasLink = c.link.isJoinable() && (venue == "Online" || venue.isEmpty())
        fun note(v: View) = card.addView(v.apply { setPadding(0, dp(8), 0, 0) }, lp(MATCH, WRAP))
        if (c.manual) note(tv("Attendance for this course is by Teams recording.", Type.LABEL, Ui.DIM))
        AttendanceRow.view(this, c)?.let { note(it) }
        if (Timetable.isRoom(venue)) note(iconText(R.drawable.ic_place, venue, Type.BODY_L, Ui.TEXT, true).apply { contentDescription = "Venue: $venue" })
        else if (Timetable.away(venue)) note(tv(venue, Type.BODY_L, Ui.TEXT, true))
        if (!hasLink && !c.manual) {
            if (venue == "Online") note(iconText(R.drawable.ic_laptop, "Online · no meeting link yet. Tap to add", Type.BODY, Ui.CYAN, true).apply {
                minHeight = dp(Ui.touch(48))
                contentDescription = "Online. No meeting link yet. Double tap to add one"
                isClickable = true; pressRipple(Radius.SM)
                setOnClickListener { editHeroLink(c, join = true) }
            })
            else if (venue.isEmpty()) note(tv("No online link yet. It may be in person, or not posted. The app keeps checking.", Type.LABEL, Ui.DIM))
        } else if (venue == "Online") note(iconText(R.drawable.ic_laptop, "Online", Type.BODY, Ui.TEXT))
        // dismissed per course and times: a different clash of yours shows again
        val noteKey = "$code|${c.hiddenOwn}"
        val seenNotes = getSharedPreferences("home", MODE_PRIVATE)
        if (c.hiddenOwn.isNotEmpty() && noteKey !in seenNotes.getStringSet("hiddenOwnSeen", emptySet())!!) {
            val msg = "Your own ${Shorts.display(this, code)} entry (${c.hiddenOwn}) is hidden: Spectrum lists this class at the same time."
            note(iconText(0, msg, Type.CAPTION, Ui.DIM, trailing = R.drawable.ic_close).apply {
                minHeight = dp(Ui.touch(48))
                contentDescription = "$msg Double tap to dismiss."
                setOnClickListener {
                    seenNotes.edit().putStringSet("hiddenOwnSeen", seenNotes.getStringSet("hiddenOwnSeen", emptySet())!! + noteKey).apply()
                    (parent as? ViewGroup)?.removeView(this)
                }
            })
        }
        // buttons wrap to a second line at large text rather than squeezing
        val actions = FlowRow(this, dp(8))
        // a real meeting link exists → Join class is the primary action, whatever kind of slot the class came from
        if (hasLink) actions.addView(action("Join class", Emphasis.PRIMARY, editSaid = "Change meeting link", onEdit = { editHeroLink(c, join = true) }) { openUrl(c.link); AttendanceMark.joined(this, c) })
        walk?.let { url -> actions.addView(action("Walk me there", Emphasis.PRIMARY, Ui.ACCENT) { openUrl(url) }) }
        // taken in class by the lecturer: nothing to open, so no Attendance button
        if (!Timetable.attByLecturer(this, code)) actions.addView(action("Attendance", if (!hasLink && walk == null) Emphasis.PRIMARY else Emphasis.SECONDARY,
            editSaid = "Change attendance page", onEdit = { editHeroLink(c, join = false) }) {
            // the one resolver every screen uses (Links.attendanceFor), then the course page
            val screen = AttendanceScreen.intent(this, c)
            val target = Links.attendanceFor(this, c).ifEmpty { c.courseUrl }
            if (screen != null) startActivity(screen) else if (target.isNotEmpty()) openUrl(target)
            else Toast.makeText(this, "No attendance page found for ${c.course} yet.", Toast.LENGTH_LONG).show()
        })
        actions.addView(action("Course page", Emphasis.SECONDARY) { openUrl(c.courseUrl) })
        card.addView(actions, lp(MATCH, WRAP).apply { topMargin = dp(10) })
        // how far into the wait (or the class itself)
        val fraction: (Long) -> Float = { t ->
            val span = if (live) maxOf(1, c.end - c.start) else maxOf(1, (c.start - t) + (c.end - c.start))
            val done = if (live) t - c.start else (c.start - t).coerceAtLeast(0)
            (done.toFloat() / span).coerceIn(0f, 1f)
        }
        val (track, show) = progressTrack()
        val fill: (Long) -> Unit = { t -> show(fraction(t)) }
        fill(now); ticks.add(fill)
        card.addView(track, lp(MATCH, dp(4)).apply { topMargin = dp(12) })
        // a plain tap opens the course sheet
        card.isClickable = true
        card.pressRipple(Radius.MD)
        // the card reads as one item, so its words carry what the lines on it say
        val place = if (Timetable.isRoom(venue)) "Venue: $venue" else venue
        val linkNote = when {
            c.manual -> "Attendance for this course is by Teams recording"
            hasLink -> ""
            venue == "Online" -> "No meeting link yet"
            venue.isEmpty() -> "No online link yet. It may be in person, or not posted"
            else -> ""
        }
        fun say(t: Long) {
            val words = listOf("$name, ${dayLabel(c.start)} ${hhmm(c.start)}", status(t), leaveBy?.invoke(t).orEmpty(), place, linkNote, "Tap for links and options")
                .filter { it.isNotEmpty() }.joinToString(". ")
            if (card.contentDescription?.toString() != words) card.contentDescription = words
        }
        say(now); ticks.add { say(it) }
        card.setOnClickListener { courseSheet(c) }
        return stopRow(hhmm(c.start), Mark.NEXT, LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, dp(4), 0, dp(10))
            addView(card, lp(MATCH, WRAP))
        })
    }

    private var sheetTag: android.app.AlertDialog? = null
    private fun sheetDismiss() { sheetTag?.dismiss(); sheetTag = null }

    /** Everything for one class in a bottom sheet: where to go, then what to change. Tapping the hero card opens it. */
    internal fun courseSheet(c: Checker.ClassItem) {
        sheetDismiss()
        val sheet = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val code = c.code.ifEmpty { c.course }
        sheet.addView(courseTag(Shorts.display(this, c.course), courseColour(c.course)), lp(WRAP, WRAP))
        val sub = DayTimeline.courseTitle(this, code, c.full, c.name)
        if (sub.isNotEmpty()) sheet.addView(tv(sub, Type.BODY, Ui.DIM).apply { setPadding(0, dp(6), 0, 0) })
        val who = Timetable.choiceOf(this, Timetable.slotAt(this, code, c.start))?.detail().orEmpty()
        if (who.isNotEmpty() && !nameHasLecturer(c.name, who)) sheet.addView(tv(who, Type.LABEL, Ui.DIM).apply { setPadding(0, dp(2), 0, 0) })
        val nowS = System.currentTimeMillis() / 1000
        val status = if (nowS >= c.end) "ended" else if (nowS >= c.start) "happening now, ends ${relIn(c.end - nowS)}" else "starts ${relIn(c.start - nowS)}"
        sheet.addView(tv("${dayLabel(c.start)} · ${hhmm(c.start)}–${hhmm(c.end)} · $status", Type.BODY, Ui.TEXT, true).apply {
            setPadding(0, dp(6), 0, dp(8))
        })

        val d2 = localDt(c.start).dayOfWeek.value
        val s2 = localDt(c.start).let { it.hour * 60 + it.minute }
        val e2 = localDt(c.end).let { it.hour * 60 + it.minute }
        val (meetingResolved, _, coursePage) = Links.linksForCourse(this, code, c.courseId, Links.groupTokens(c.name), preferLec = Links.prefOf(this, c), day = d2, startMin = s2, endMin = e2, online = Timetable.onlineAt(this, code, c.start))
        // c.link may hold the MEETING link (event description scores 100 in linksForEvent) —
        // the Attendance row must open the attendance PAGE, the Join row the meeting. Keep separate.
        val venueNow = Timetable.venueAt(this, code, c.start)   // how THIS class is now
        val away = Timetable.away(venueNow)
        val meeting = c.link.ifEmpty { meetingResolved }
        val att = Links.attendanceFor(this, c)
        // every tap closes the sheet first
        fun row(icon: Int, title: String, line: String = "", editSaid: String = "", onEdit: (() -> Unit)? = null, onTap: (() -> Unit)?) =
            sheet.sheetRow(icon, title, line, editSaid,
                onEdit?.let { edit -> { sheetDismiss(); edit() } }, onTap?.let { tap -> { sheetDismiss(); tap() } })
        if (away) { /* recorded or cancelled: nothing to join */ }
        else if (meeting.isEmpty()) row(R.drawable.lk_video, "Add meeting link") { editHeroLink(c, join = true) }
        else row(R.drawable.lk_video, "Join class", meetingName(meeting), "Change meeting link", { editHeroLink(c, join = true) }) { openUrl(meeting); AttendanceMark.joined(this, c) }
        if (Timetable.attByLecturer(this, code)) row(R.drawable.ic_check, "Attendance", "Taken in class by the lecturer", onTap = null)
        else if (att.isEmpty()) row(R.drawable.ic_check, "Add attendance page") { editHeroLink(c, join = false) }
        else {
            val screen = AttendanceScreen.intent(this, c)
            row(R.drawable.ic_check, "Attendance", if (screen != null) "See and submit it here" else "Opens the Spectrum page",
                "Change attendance page", { editHeroLink(c, join = false) }) { if (screen != null) startActivity(screen) else openUrl(att) }
        }
        if (coursePage.isNotEmpty()) row(R.drawable.ic_courses, "Course page") { openUrl(coursePage) }
        sheet.sheetDivider()
        // switch the course between online and in person here (same as Settings → Online or in person)
        val wasInPerson = venueNow != "Online" && !away
        val modeName = Shorts.display(this, code)
        // this week's classes of the course only; the course's own setting (Courses page) is not touched
        fun redraw() {
            Timetable.changed(this)
            ovAt = 0L; heroSig = ""; render()
        }
        /** Sets the mode and returns how to take it back, to exactly what was there. */
        fun setMode(inPerson: Boolean): () -> Unit {
            val m = if (inPerson) "inperson" else "online"
            // the week of the class shown (the card may be next week's), not of today
            val monday = localDt(c.start).toLocalDate().with(java.time.temporal.TemporalAdjusters.previousOrSame(java.time.DayOfWeek.MONDAY))
            // the class on this card: the same key the card reads (Timetable.modeKeyAt), whether or not it matches a UM slot
            val picks = arrayListOf(Timetable.modeKeyAt(this, code, c.start) to localDt(c.start).toLocalDate())
            // a recorded or cancelled class is put right alone, and the week's switch leaves the others like that
            if (!away) for (s in Timetable.all(this, null).filter { it.course.equals(code, true) }) {
                val d = monday.plusDays(s.day - 1L)
                if (!Timetable.away(Timetable.venueOf(this, s, d))) picks.add(s.key to d)
            }
            val tt = getSharedPreferences("timetable", MODE_PRIVATE)
            val before = picks.flatMap { (k, d) -> listOf("cmode:$k:$d", "croommode:$k:$d") }.associateWith { tt.getString(it, null) }
            picks.forEach { (k, d) -> Timetable.setClassMode(this, k, d, m) }
            redraw()
            return {
                val e = tt.edit()
                for ((k, v) in before) if (v == null) e.remove(k) else e.putString(k, v)
                e.apply()
                redraw()
            }
        }
        row(if (wasInPerson) R.drawable.ic_laptop else R.drawable.ic_place, if (wasInPerson) "Mark online" else "Mark in person",
            if (away) "This class only" else "This week only") {
            val undo = setMode(!wasInPerson)
            val span = if (away) "for this class" else "this week"
            undoBar(if (wasInPerson) "$modeName is online $span" else "$modeName is in person $span") { undo() }
        }
        val mine = Timetable.yourRoom(this, Timetable.modeKeyAt(this, code, c.start), localDt(c.start).toLocalDate()).isNotEmpty()
        row(R.drawable.ic_place, "Change room",
            listOf(Timetable.roomAt(this, code, c.start), if (mine) "changed by you" else "").filter { it.isNotEmpty() }.joinToString(" · ")) {
            editRoom(code, c.start) { ovAt = 0L; heroSig = ""; render() }
        }
        // the class's settings: find the real slot, so the page opens on its kind
        val day = localDt(c.start).dayOfWeek.value
        val startMin = localDt(c.start).let { it.hour * 60 + it.minute }
        val ofCourse = Timetable.all(this, null).filter { it.course.equals(c.course, true) }
        // exact time first, else the nearest class of this course that day (a moved or overridden class)
        val sameDay = ofCourse.filter { it.day == day }
        val slot = sameDay.firstOrNull { it.start == startMin }
            ?: sameDay.minByOrNull { abs(it.start - startMin) }?.takeIf { abs(it.start - startMin) <= 180 }
        row(R.drawable.ic_date_range, if (ofCourse.isNotEmpty()) "Class settings" else "Open timetable",
            if (ofCourse.isNotEmpty()) "Time, room, reminders, attendance" else "Not in your timetable yet") {
            startActivity(if (ofCourse.isNotEmpty()) ClassSettingsActivity.intent(this, c.course, slot?.kind, slot?.key.orEmpty())
                else Intent(this, TimetableActivity::class.java))
        }
        if (c.courseId != 0L) row(R.drawable.ic_bell, "Notification pages") {
            startActivity(Intent(this, SectionsActivity::class.java)
                .putExtra(SectionsActivity.EXTRA_ID, c.courseId)
                .putExtra(SectionsActivity.EXTRA_NAME, sub))
        }

        sheetTag = showSheet(sheet)
    }

    /** Home "Your events": the next 7 days after today (today's are on the day line), tap to edit. */
    private fun renderEvents() {
        val today = java.time.LocalDate.now(zone())
        val rows = eventRows(today).filter { it.second.isAfter(today) }
            .sortedWith(compareBy({ it.second }, { if (it.first.allDay) 0 else it.first.startTime }))
        eventsSection.visibility = if (rows.isEmpty()) View.GONE else View.VISIBLE
        if (rows.isEmpty()) return
        val sig = "$today$rows"
        if (sig == eventsSig) return
        eventsSig = sig
        eventsList.removeAllViews()
        val (first, firstDay) = rows.first()
        eventsFold.summary("${rows.size} event" + (if (rows.size == 1) "" else "s") + " · next " + EventsUi.fmtDate(firstDay) +
            if (first.allDay) "" else " " + EventsUi.fmtMin(first.startTime))
        for ((i, row) in rows.take(5).withIndex()) {
            val (e, d) = row
            val view = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(4), dp(10), dp(4), dp(10))
                minimumHeight = dp(Ui.touch(48))
                isClickable = true
                pressRipple(Radius.SM)
                setOnClickListener { EventsUi.open(this@MainActivity, e, { heroSig = ""; todoSig = ""; render() }) }
            }
            view.addView(tv(e.title, Type.BODY_L, Ui.TEXT, true).apply { maxLines = 2; ellipsize = TextUtils.TruncateAt.END })
            view.addView(tv(if (e.allDay) EventsUi.whenLabel(e, d) else EventsUi.fmtDate(d) + " · " + EventsUi.fmtMin(e.startTime),
                Type.CAPTION, tintText(e.tint(), Ui.BAR, Ui.DIM), true))
            if (i > 0) eventsList.addView(View(this).apply { setBackgroundColor(Ui.BORDER) }, lp(MATCH, maxOf(1, dp(1))))
            eventsList.addView(view, lp(MATCH, WRAP))
        }
    }

    /** The To do card: today's list (the same one Oli reads out), then the deadlines further off. */
    private fun renderTodo(loggedIn: Boolean) {
        // not during the first check: it would say nothing is left before the deadlines are in
        todoSection.visibility = if (loggedIn && !firstLoad()) View.VISIBLE else View.GONE
        if (todoSection.visibility == View.GONE) return
        val now = System.currentTimeMillis() / 1000
        val today = TodayList.of(this, now, ov.due)
        val handed = today.filter { it.handedIn > 0 }.mapNotNull { it.due?.eventId }.toSet()
        fun done(d: Checker.DueItem) = Checker.isTaskDone(this, d.name, d.eventId, d.ts)
        // finished ones move behind the open ones
        val later = ov.due.filter { it.ts - now > 86400 && it.ts - now < 14 * 86400 && it.eventId !in handed }.sortedBy { done(it) }
        val shown = later.take(8)
        val left = today.count { !it.done }
        val open = later.count { !done(it) }
        // rebuilt only when a row would read or look different (done state can change on the Inbox tab), so TalkBack keeps its place
        val sig = today.joinToString("|") { "${it.title}${it.done}${it.handedIn}${it.due}${it.own?.id}${it.due?.let { d -> d.ts <= now }}" } +
            "/" + shown.joinToString("|") { "$it${done(it)}${relShort(it.ts - now)}${it.ts - now < 3 * 86400}" } +
            "/$open/${localDt(now).toLocalDate()}"
        if (sig == todoSig) return
        todoSig = sig
        val first = if (left > 0) "$left left today" else if (today.isEmpty()) "Nothing left today" else "All done for today"
        todoFold.summary(first + if (open > 0) " · $open later" else "")
        fillTodo(todoList, today, shown, now) { ovAt = 0L; heroSig = ""; todoSig = ""; render() }
    }

    // ------------------------------------------------------------ intents (login redirect)
    private fun handleIntent(i: Intent?) {
        if (i == null) return
        // once: not again when Android brings the screen back from the recent apps list
        if (i.getBooleanExtra(EXTRA_ADD_TODO, false) && i.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY == 0) {
            i.removeExtra(EXTRA_ADD_TODO)
            window.decorView.post { if (!isFinishing) addDialog { todoSig = ""; render() } }
        }
        val raw = i.dataString ?: return
        if (!raw.startsWith("spectrumnotify://")) return
        i.data = null
        val parsed = Login.parseRedirect(p, raw)
        val tok = parsed.first
        if (tok == null) {
            NotifyLog.sys(this, parsed.second ?: "Login failed")
            return
        }
        Login.saveAndVerify(this, tok) { msg ->
            runOnUiThread {
                Toast.makeText(this, msg, Toast.LENGTH_LONG).show()
                heroSig = ""
                ovAt = 0L
                render()
            }
        }
    }
}

/** A link Join class can open: not empty and not an attendance page (that is the Attendance button's). */
private fun String.isJoinable() = isNotEmpty() && !contains("/mod/attendance/", true)

/** Does the event name already say who teaches? Compares the name words, not the title ("DR" is inside "Address"). */
private fun nameHasLecturer(name: String, who: String) =
    who.split(' ').any { it.length > 3 && name.contains(it, true) }
