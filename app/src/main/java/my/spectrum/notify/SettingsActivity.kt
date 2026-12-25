package my.spectrum.notify

import android.app.Activity
import android.content.Intent
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.View
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.Button
import android.webkit.CookieManager
import android.view.ViewGroup
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast

class SettingsActivity : BaseActivity() {
    companion object {
        /** The import dialog's warning about [n] values it will not take. */
        internal fun leftOut(n: Int) = when (n) {
            0 -> ""
            1 -> "\n\n1 value in the file looked unsafe or damaged and is left out."
            else -> "\n\n$n values in the file looked unsafe or damaged and are left out."
        }
        const val EXTRA_OPEN = "open_section"; private const val REQ_EXPORT = 41; private const val REQ_IMPORT = 42
        /** With [EXTRA_OPEN]: the page is being redrawn where you were, so it opens the section without scrolling to it. */
        private const val EXTRA_STAY = "stay"
        /** The settings from before an import, for the Undo bar shown once the page is rebuilt. */
        private var undoImport: String? = null }
    private lateinit var p: Prefs
    private lateinit var alarmBtn: Button
    private var alarmHelp: View? = null
    private lateinit var profileStatus: TextView
    private lateinit var siteField: EditText
    /** Settings → UM links list, redrawn when you come back (a course may have been added meanwhile). */
    private lateinit var linksBox: LinearLayout
    /** The course rows of the Classes card, redrawn when you come back from a class page. */
    private var courseBox: LinearLayout? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // opened from an "Online again / Keep in person" notification button
        AppLink.handle(this, intent)
        p = Prefs(this)
        val col = screen("Settings", navTo = SettingsActivity::class.java, onRefresh = {})
        var target: LinearLayout = col   // the open-able body of the current section

        col.label("Changes are saved as you make them.", Type.CAPTION, Ui.DIM, 4)
        // a heading in the primary colour, then the white card its rows go into
        fun group(t: String): LinearLayout {
            if (t.isNotEmpty()) col.addView(sectionLabel(t).apply {
                textSize = Type.LABEL * Ui.fontScale
                setTextColor(Ui.CYAN)
                letterSpacing = 0.06f
                setPadding(0, dp(20), 0, dp(8))
            })
            val card = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                background = roundBg(Ui.BAR, Ui.BORDER, this@SettingsActivity, Radius.MD)
                setPadding(dp(14), 0, dp(14), 0)
                tag = "card"   // its first row has no divider above it
            }
            col.addView(card, full().apply { if (t.isEmpty()) topMargin = dp(16) })
            return card
        }

        // search: type a keyword, matching sections are listed; tapping one opens it
        var searchBox: EditText? = null
        var searchResults: LinearLayout? = null
        fun buildSearch() {
            val results = searchResults ?: return
            results.removeAllViews()
            val q = searchBox?.text?.toString()?.trim()?.lowercase() ?: return
            if (q.isEmpty()) return
            val hits = sections.filter { s ->
                q in s.name.lowercase() || s.contents.any { q in it.lowercase() } || s.key.contains(q)
            }
            if (hits.isEmpty()) {
                results.label("Nothing matches \"$q\".", Type.LABEL, Ui.DIM, 8)
                return
            }
            for (s in hits) {
                val r = LinearLayout(this).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = android.view.Gravity.CENTER_VERTICAL
                    minimumHeight = dp(48)
                    isClickable = true
                    background = rippleBg(Ui.BG, 0, this@SettingsActivity, Radius.SM)
                }
                if (s.icon != 0) {
                    r.addView(ImageView(this).apply {
                        setImageResource(s.icon)
                        setColorFilter(Ui.CYAN)
                    }, LinearLayout.LayoutParams(dp(22), dp(22)).apply { rightMargin = dp(10) })
                }
                r.addView(TextView(this).apply {
                    text = sectionTitle(s.name)
                    textSize = Type.BODY * Ui.fontScale
                    setTextColor(Ui.TEXT)
                    setTypeface(typeface, android.graphics.Typeface.BOLD)
                }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
                r.addView(TextView(this).apply {
                    text = "Open"
                    setCompoundDrawablesRelativeWithIntrinsicBounds(0, 0, R.drawable.ic_chevron_right, 0)
                    compoundDrawableTintList = android.content.res.ColorStateList.valueOf(Ui.CYAN)
                    textSize = Type.LABEL * Ui.fontScale
                    setTextColor(Ui.CYAN)
                    setTypeface(typeface, android.graphics.Typeface.BOLD)
                })
                r.setOnClickListener {
                    openSection(s, col)
                    searchBox?.setText("")
                    // highlight the section briefly so the user can spot where it opened
                    s.body.post {
                        s.body.foreground = roundBg(Ui.tint(Ui.CYAN, 30), Ui.CYAN, this@SettingsActivity, Radius.MD)
                        android.os.Handler(android.os.Looper.getMainLooper()).postDelayed({
                            s.body.foreground = null
                        }, 1200)
                    }
                }
                results.addView(r, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(4) })
            }
        }

        col.label("Search settings", Type.LABEL, Ui.TEXT, 12).bold()
        searchBox = col.field("", "e.g. quiet, filter, theme, check", kind = 0).apply { tag = "guide:settingsSearch" }
        searchResults = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        col.addView(searchResults, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        searchBox?.addTextChangedListener(object : android.text.TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun afterTextChanged(s: android.text.Editable?) { buildSearch() }
        })

        // pickers, switches and chips save the moment you change them — nothing to type, nothing to get wrong
        fun heading(title: String, help: String) {
            target.label(title, Type.BODY_L, Ui.TEXT, 16).bold()
            target.label(help, Type.CAPTION, Ui.DIM, 2)
        }
        val hours = (0..23).map { h ->
            Timetable.fmtMin(h * 60) + when (h) { 0 -> " (midnight)"; 12 -> " (noon)"; else -> "" }
        }
        fun hourPicker(title: String, help: String, value: Int, onPick: (Int) -> Unit) {
            heading(title, help)
            target.addView(spinner(hours, value.coerceIn(0, 23)) { h -> onPick(h); Scheduler.scheduleAll(this) },
                LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(4) })
        }
        /** A daily message: on/off switch plus a clock picker; switching off keeps the time for next time. */
        fun dailyPicker(title: String, help: String, value: String, default: String, store: (String) -> Unit) {
            heading(title, help)
            var minutes = parseHm(value.ifEmpty { default })?.let { it.first * 60 + it.second } ?: 0
            val sw = this.appSwitch().apply {
                text = "Send this message"
                textSize = Type.BODY * Ui.fontScale
                setTextColor(Ui.TEXT)
                minHeight = dp(Ui.touch(48))
                isChecked = value.isNotEmpty()
            }
            val tf = timeField(minutes) { m ->
                minutes = m
                sw.isChecked = true
                store(Timetable.fmtMin(m))
                Scheduler.scheduleAll(this)
            }
            sw.setOnCheckedChangeListener { _, on ->
                store(if (on) Timetable.fmtMin(minutes) else "")
                tf.view.alpha = if (on) 1f else 0.5f
                Scheduler.scheduleAll(this)
            }
            tf.view.alpha = if (sw.isChecked) 1f else 0.5f
            target.addView(sw, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(4) })
            target.addView(tf.view, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(4) })
        }


        accordion(group(""), "PROFILE", icon = R.drawable.ic_account,
            contents = listOf("Site URL", "Log in / log out"),
            summary = loginWords()) { built ->
            target = built
            profileStatus = target.label("", Type.BODY_L, Ui.TEXT, 8)
            refreshProfile()
            target.label("Spectrum site URL", Type.CAPTION, Ui.DIM, 12)
            siteField = target.field(p.site)
            target.btn("Log in with Spectrum", Emphasis.PRIMARY) {
                p.site = siteField.text.toString()
                startActivity(Intent(this, LoginWebActivity::class.java))
            }
            target.btn("Log in with browser instead") {
                p.site = siteField.text.toString()
                Login.start(this)
            }
            target.btn("Log out") {
                confirm("Log out?", "The app forgets your Spectrum login, your planned attendance signing and the web sign-in. " +
                    "Nothing is checked until you log in again.", "Log out") {
                    p.clearToken()
                    Work.forget(this)   // first: a check still running can no longer save
                    Attendance.forget(this)
                    AppWidgets.updateAll(this)   // nothing of the account stays on the home screen
                    CookieManager.getInstance().removeAllCookies(null)
                    NotifyLog.sys(this, "Logged out")
                    refreshProfile()
                }
            }.apply {
                // red, so it never reads as another way in
                setTextColor(Ui.RED)
                background = rippleBg(Ui.BG, Ui.RED, this@SettingsActivity, Radius.SM)
            }
        }

        val classes = group("Classes")
        register("CLASSES", "yourclasses", classes, R.drawable.ic_cat_class,
            listOf("My Occ", "Lecturers' notes", "See lecturers' notes", "Online or in person", "Pick a course from the UM timetable"))
        fun classWords() = ClassRemind.defaultLead(this).let { if (it == 0) "No reminder before class" else "Reminder $it min before" } +
            " · sign attendance " + if (p.attStartAlert) "on" else "off"
        fun showClassWords() = classes.findViewWithTag<TextView>("summary:classdefault")?.let {
            it.text = classWords()
            (it.parent.parent as View).contentDescription = "Default for all classes: ${it.text}"
        }
        accordion(classes, "DEFAULT FOR ALL CLASSES", key = "classdefault", icon = R.drawable.ic_cat_class,
            contents = listOf("Reminder before class", "Attendance reminder", "Mark me present"), summary = classWords()) { built ->
            target = built
            heading("Reminder before class", "For every course without its own choice. A class that is only in your timetable, not on Spectrum, " +
                "is reminded when you choose a time in its own settings.")
            val radios = android.widget.RadioGroup(this)
            val unsigned = TextView(this).apply { textSize = Type.CAPTION * Ui.fontScale; setTextColor(Ui.ORANGE) }
            fun showUnsigned() {
                val names = Timetable.all(this).filter { Attendance.autoOn(this, it.course) && ClassRemind.lead(this, it.course, it.kind) == 0 }
                    .map { Shorts.display(this, it.course) }.distinct()
                unsigned.text = "Not signed by itself without a reminder: ${names.joinToString(", ")}"
                unsigned.visibility = if (names.isEmpty()) View.GONE else View.VISIBLE
            }
            val ids = ClassRemind.CHOICES.map { min ->
                val r = choiceRow(if (min == 0) "No reminder" else "$min minutes before")
                radios.addView(r)
                r.id
            }
            radios.check(ids[ClassRemind.CHOICES.indexOf(ClassRemind.defaultLead(this)).coerceAtLeast(0)])
            radios.setOnCheckedChangeListener { _, id ->
                ClassRemind.setDefaultLead(this, ClassRemind.CHOICES[ids.indexOf(id)])
                Scheduler.scheduleAll(this)
                showClassWords()
                showUnsigned()
            }
            target.addView(radios, full())
            target.addView(unsigned, full())
            showUnsigned()
            toggle(target, "Remind me to sign attendance",
                "When class starts and 10 minutes before it ends. Not where the lecturer takes attendance in class or by Teams recording.",
                p.attStartAlert) { p.attStartAlert = it; Scheduler.scheduleAll(this); showClassWords() }
            markSwitch(target, "Offer Mark me present for every course",
                "A button on the class reminder that signs your attendance. A course's own choice wins over this one.",
                Attendance.allOn(this)) { Attendance.setAll(this, it) }
        }
        courseBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        classes.addView(courseBox, full())
        drawCourses()
        if (Prefs.isUm(this)) row(classes, "Pick a course from the UM timetable", "Adds the class times and sets your Occ.") {
            startActivity(Intent(this, CatalogActivity::class.java))
        }
        toggle(classes, "Lecturers' notes", "Read notes and ask before a change", p.readNotes) {
            p.readNotes = it
            Timetable.changed(this)   // Home and the widgets drop or bring back the note card
        }
        row(classes, "See lecturers' notes", "Every note the app has kept") { startActivity(LecturerNotesActivity.intent(this)) }

        val alerts = group("Alerts")
        val quiet = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        alerts.addView(quiet, full())
        register("QUIET HOURS", "quiet hours", quiet, R.drawable.ic_moon, listOf("Quiet from", "Quiet until", "Keep checking at night"))
        fun quietWords() = if (!p.quietOn) "Off" else if (p.quietStart == p.quietEnd) "Same hour twice: no quiet time"
            else "%02d:00 to %02d:00".format(p.quietStart, p.quietEnd)
        val hoursBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(0, 0, 0, dp(12)) }
        var nightSwitch: android.widget.Switch? = null
        var quietSwitch: android.widget.Switch? = null
        fun drawQuiet() {
            quietSwitch?.text = twoLines("Quiet hours", quietWords())
            hoursBox.visibility = if (p.quietOn) View.VISIBLE else View.GONE
            nightSwitch?.let { it.isEnabled = p.quietOn && p.quietStart != p.quietEnd; it.alpha = if (it.isEnabled) 1f else 0.5f }
        }
        quietSwitch = toggle(quiet, "Quiet hours", quietWords(), p.quietOn) { on ->
            // never chosen hours, only "off" as two equal ones: the switch needs a period to turn on
            if (on && p.quietStart == p.quietEnd) { p.quietStart = 1; p.quietEnd = 7
                // redrawn where you are, so the pickers show the new hours
                Ui.keepScroll = findViewById<ViewGroup>(android.R.id.content)?.let { scrollOf(it) }
                recreate()
            }
            p.quietOn = on
            drawQuiet()
            Scheduler.scheduleAll(this)
        }
        target = hoursBox
        hoursBox.label("Nothing pops up in these hours; what would have alerted you still goes to the Inbox. Reminders on your own events still ring.",
            Type.CAPTION, Ui.DIM, 0)
        hourPicker("Quiet from", "Start of the quiet period.", p.quietStart) { p.quietOn = true; p.quietStart = it; drawQuiet() }
        hourPicker("Quiet until", "End of the quiet period.", p.quietEnd) { p.quietOn = true; p.quietEnd = it; drawQuiet() }
        quiet.addView(hoursBox, full())
        nightSwitch = toggle(quiet, "Keep checking at night", "No sound, pop-up in the morning", p.checkAtNight) { p.checkAtNight = it }
        drawQuiet()

        accordion(alerts, "DEADLINES AND TESTS", key = "deadlines", icon = R.drawable.ic_cat_deadline,
            contents = listOf("Remind me before a deadline", "Test reminders", "Hidden deadlines"),
            summary = if (p.deadlineList.isEmpty()) "No reminders" else p.deadlineList.sortedDescending().joinToString(", ") { "${it}h" } + " before") { built ->
            target = built
            heading("Remind me before a deadline",
                "Tap every time you want a reminder, for example 24h and 3h: one a day before, another 3 hours before. None selected = no deadline reminders.")
            val dlHours = listOf(1, 3, 6, 12, 24, 48, 72)
            target.chips(dlHours.map { "${it}h" }, dlHours.indices.filter { dlHours[it] in p.deadlineList }.toSet(), true, perRow = 4) { sel ->
                p.deadlineHours = sel.sorted().joinToString(",") { dlHours[it].toString() }
            }
            heading("Test reminders",
                "For tests and exams added from a lecturer's note from now on. None selected = no reminder.")
            val tests = Prefs.TEST_REMINDS
            target.chips(tests.map { Events.remindLabel(it) }, tests.indices.filter { tests[it] in p.testReminds }.toSet(), true, perRow = 3) { sel ->
                p.testReminds = sel.map { tests[it] }
            }
            hiddenTaskList(target)
        }

        accordion(alerts, "DAILY MESSAGES",
            "Short messages each day. Tap a time to change it; switch a message off if you do not want it.",
            icon = R.drawable.ic_cat_news, contents = listOf("Morning summary", "Afternoon check-in", "Evening before", "Umbrella reminder"),
            summary = "Morning " + p.summaryTime.ifEmpty { "off" } + "  ·  Afternoon " + p.afternoonTime.ifEmpty { "off" } +
                "  ·  Evening " + p.eveningTime.ifEmpty { "off" } +
                (if (p.umbrellaAlert) "  ·  Umbrella" else "")) { built ->
            target = built
            dailyPicker("Morning summary", "Sent once each morning with today's classes and deadlines.", p.summaryTime, "07:05") { p.summaryTime = it }
            dailyPicker("Afternoon check-in", "Sent in the afternoon about the rest of today's classes.", p.afternoonTime, "14:00") { p.afternoonTime = it }
            dailyPicker("Evening before", "Sent only when a lecturer's note says something about tomorrow: how a class is held, a test or a deadline.", p.eveningTime, "20:00") { p.eveningTime = it }
            heading("Umbrella reminder", "When rain is ${Weather.RAIN_PCT}% likely or more at UM around your classes: a line in the morning summary, " +
                "one \"Bring an umbrella\" notification that day (never more than one), and a note in the leave-by alert.")
            target.addView(this.appSwitch().apply {
                text = "Remind me to bring an umbrella"
                textSize = Type.BODY * Ui.fontScale
                setTextColor(Ui.TEXT)
                minHeight = dp(Ui.touch(48))
                isChecked = p.umbrellaAlert
                setOnCheckedChangeListener { _, on -> p.umbrellaAlert = on }
            }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(4) })
        }

        accordion(alerts, "BACKGROUND CHECKS", icon = R.drawable.ic_refresh,
            contents = listOf("Check every (minutes)"), summary = "Every ${p.pollMinutes} min") { built ->
            target = built
            heading("Check Spectrum every",
                "How often the app looks for new materials, announcements and notifications. " +
                    "Below 15 minutes the app uses alarms, so keep the battery setting on Unrestricted (see App & maintenance) or Android may delay checks while the phone sleeps.")
            val pollOpts = listOf(10, 15, 30, 60)
            val pollSel = pollOpts.indices.minByOrNull { Math.abs(pollOpts[it] - p.pollMinutes) } ?: 0
            target.chips(pollOpts.map { "$it min" }, setOf(pollSel), false) { sel ->
                sel.firstOrNull()?.let { p.pollMinutes = pollOpts[it]; Scheduler.ensurePolling(this) }
            }
        }

        val around = group("Getting around")
        accordion(around, "UM SHUTTLE",
            "Home shows which shuttle to take to your next class, or when walking is quicker, and an alert tells you when to leave.",
            key = "shuttle", icon = R.drawable.lk_bus,
            contents = listOf("Use UM shuttle", "Home stop", "Leave-by alert", "Shuttle times"),
            summary = if (Shuttle.enabled(this)) "" else "Off") { built ->
            target = built
            val shuttleSwitch = this.appSwitch().apply {
                text = "Use the UM shuttle"; setTextColor(Ui.TEXT); textSize = Type.BODY_L * Ui.fontScale
                minHeight = dp(Ui.touch(48)); isChecked = Shuttle.enabled(this@SettingsActivity)
            }
            target.addView(shuttleSwitch, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
            val shuttleBox = target
            val shuttleFrom = shuttleBox.childCount
            val shPlaces = Shuttle.placesForPicker(this).filter { it.isStop }
            heading("Home stop", "Where your day starts, usually your residential college. Your first class of the day is planned from here; " +
                "later classes from the class before.")
            // the same searchable picker as the Shuttle screen (short names like KK12), bus stops only
            val homeNow = shPlaces.firstOrNull { it.id == Shuttle.homeId(this) }
            target.addView(pickerField(homeNow?.label() ?: "Not set", "Home stop", only = { it.isStop }, none = "Not set", selected = homeNow?.id.orEmpty()) { id ->
                Shuttle.setHomeId(this, id)
                Scheduler.scheduleAll(this)
            }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(4) })
            heading("Leave-by alert", "How long before you must set off (for the bus, or on foot) the alert comes.")
            val leadOpts = listOf(0, 5, 10, 15)
            target.chips(leadOpts.map { if (it == 0) "Off" else "$it min" }, setOf(leadOpts.indexOf(Shuttle.leadMin(this)).coerceAtLeast(0)), false) { sel ->
                sel.firstOrNull()?.let { Shuttle.setLeadMin(this, leadOpts[it]); Scheduler.scheduleAll(this) }
            }
            target.label("Which stop each course uses is guessed from its code; change it in the class editor (Timetable → a class → Edit).", Type.CAPTION, Ui.DIM, 10)
            target.label("Where to? (Shuttle → Search the map) sends the words you type to OpenStreetMap's place search, and the place you open to Wikipedia for its photo. Nothing about you is sent.", Type.CAPTION, Ui.DIM, 6)
            target.btn("Open shuttle times") { startActivity(Intent(this, ShuttleActivity::class.java)) }
            // not at UM: off hides the rest of this section, the toolbox entry, Home's bus line and the leave-by alerts
            fun showShuttle(on: Boolean) { for (i in shuttleFrom until shuttleBox.childCount) shuttleBox.getChildAt(i).visibility = if (on) View.VISIBLE else View.GONE }
            showShuttle(shuttleSwitch.isChecked)
            shuttleSwitch.setOnCheckedChangeListener { _, on -> Shuttle.setEnabled(this, on); showShuttle(on); Scheduler.scheduleAll(this) }
        }

        accordion(around, "LINKS",
            "Your shortcuts in the toolbox (the Aa button). Pick an icon, rename, change the address, " +
                "drag the handle to reorder, or add a Spectrum course page.",
            key = "umlinks", icon = R.drawable.lk_link,
            // the contents stay for the search; the row says it in fewer words (the full list wrapped onto a lone dot)
            contents = listOf("Shortcuts", "Icons", "Add link", "Reorder", "Course pages", "Reset"), summary = "Your toolbox shortcuts") { built ->
            target = built
            linksBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
            target.addView(linksBox, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
            LinksEditor.renderSection(this, linksBox)
        }

        val app = group("App")
        accordion(app, "LOOK AND TEXT SIZE",
            "Change how the app looks. Tap one to use it.",
            icon = R.drawable.ic_palette, contents = listOf("Theme", "Colours", "Colour mode", "Text size", "High contrast"), key = "appearance",
            summary = paletteName(Palettes.byId(p.paletteId).id) + " · " + listOf("Phone", "Light", "Dark")[p.themeMode] + " · " + listOf("Normal", "Large", "Extra large")[p.textScale] + " text" +
                (if (p.highContrast) " · High contrast" else ""),
        ) { built ->
            target = built
            target.label("Theme", Type.BODY_L, Ui.TEXT, 16).bold()
            palettePicker(target)
            target.label("Colour mode", Type.BODY_L, Ui.TEXT, 16).bold()
            target.chips(listOf("Phone", "Light", "Dark"), setOf(p.themeMode), false) { sel ->
                val v = sel.firstOrNull() ?: 0
                if (v != p.themeMode) { p.themeMode = v; recreate() }
            }
            target.label("Text size", Type.BODY_L, Ui.TEXT, 20).bold()
            target.chips(listOf("Normal", "Large", "Extra large"), setOf(p.textScale), false) { sel ->
                val v = sel.firstOrNull() ?: 0
                if (v != p.textScale) { p.textScale = v; recreate() }
            }
            target.label("Easier to see and touch", Type.BODY_L, Ui.TEXT, 20).bold()
            val initial = buildSet {
                if (p.highContrast) add(0)
                if (p.bigTouch) add(1)
            }
            target.chips(listOf("High contrast", "Big touch targets"), initial, true) { sel ->
                val hc = 0 in sel
                val bt = 1 in sel
                if (hc != p.highContrast || bt != p.bigTouch) {
                    p.highContrast = hc
                    p.bigTouch = bt
                    recreate()
                }
            }
            target.label("High contrast uses stronger text colours. Big touch targets make every button and box taller, so it is easier to hit.", Type.CAPTION, Ui.DIM, 8)
            target.label("Oli's chat", Type.BODY_L, Ui.TEXT, 20).bold()
            target.addView(this.appSwitch().apply {
                text = "Plain background"
                textSize = Type.BODY * Ui.fontScale
                setTextColor(Ui.TEXT)
                minHeight = dp(Ui.touch(48))
                isChecked = OliScene.plain(this@SettingsActivity)
                setOnCheckedChangeListener { _, on -> OliScene.setPlain(this@SettingsActivity, on) }
            }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(4) })
        }
        accordion(app, "AI ASSISTANT", key = "ai", icon = R.drawable.ic_sparkle,
            contents = listOf("API key", "Endpoint", "Model", "Voice input", "Floating Oli", "Offers", "Hide during class", "Speak button", "Voice", "Speed"),
            summary = if (p.aiKey.isEmpty()) "Off" else "On: " + p.aiModel) { built ->
            target = built
            target.label("Optional. When Oli does not understand, it can ask an AI provider you choose (any OpenAI-compatible one). " +
                "The AI can look up your classes, deadlines, to-do list and reminders through the app, so those answers and your message are sent to that provider. It can only propose changes; nothing changes until you tap Yes. You pay your own provider; the key stays encrypted on this phone.", Type.CAPTION, Ui.DIM, 6)
            aiForm(target)
            target.addView(this.appSwitch().apply {
                text = "Voice input (push to talk)"
                textSize = Type.BODY * Ui.fontScale
                setTextColor(Ui.TEXT)
                minHeight = dp(Ui.touch(48))
                isChecked = p.voiceInput
                setOnCheckedChangeListener { _, on -> p.voiceInput = on }
            }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
            target.label("Speech is turned into text by your phone's speech service, on the phone when it can. If your phone has no offline voice pack, " +
                "that service (often Google) may use the internet. Oli only gets the text.", Type.CAPTION, Ui.DIM, 2)
            oliSettings(target)
        }
        accordion(app, "HELP & FEEDBACK", icon = R.drawable.lk_help, contents = listOf("Guide", "Feedback"),
            summary = "Tour of the app, report a problem") { built ->
            target = built
            target.action("Show the guide again", "The short tour of Home and the tabs, from the start.") {
                Guide.restart(this)
                startActivity(Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP))
            }
            target.action("Send feedback", "Report a problem, suggest an idea or ask a question. You get a ticket number, see its status and get a notification when it is fixed.") {
                FeedbackActivity.open(this)
            }
        }
        accordion(app, "APP & MAINTENANCE", icon = R.drawable.ic_settings,
            contents = listOf("Check now", "What's new", "Update", "Test notification", "Alarms", "Battery", "Diagnostic lines", "Phone calendar", "Export settings", "Import settings", "Backup"),
            summary = "Version " + packageManager.getPackageInfo(packageName, 0).versionName) { built ->
            target = built
            // tapping the version opens the AI key dialog as a shortcut
            target.label("Version " + packageManager.getPackageInfo(packageName, 0).versionName, Type.CAPTION, Ui.DIM, 4).apply {
                minHeight = dp(Ui.touch(48)); gravity = android.view.Gravity.CENTER_VERTICAL
                setOnClickListener { showAiDialog() }
            }
            target.addView(this.appSwitch().apply {
                text = "Sync my events to the phone calendar"
                textSize = Type.BODY * Ui.fontScale
                setTextColor(Ui.TEXT)
                minHeight = dp(Ui.touch(48))
                isChecked = p.calendarSync
                setOnCheckedChangeListener { _, on ->
                    if (!on) { p.calendarSync = false; return@setOnCheckedChangeListener }
                    // one-way, app to phone: ask once, then copy the events you have now; later edits follow
                    CalendarSync.withPermission(this@SettingsActivity) { ok ->
                        if (!ok) { isChecked = false; Toast.makeText(context, "Calendar access was not allowed.", Toast.LENGTH_LONG).show(); return@withPermission }
                        p.calendarSync = true
                        Thread { Events.all(this@SettingsActivity).forEach { Events.syncToPhone(this@SettingsActivity, it.id, false) } }.start()
                    }
                }
            }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
            target.label("Copies your own events (not classes) to the phone calendar, and keeps edits and deletes in step. Changes made in the calendar app do not come back.", Type.CAPTION, Ui.DIM, 2)
            val calBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
            fun drawCalendars() {
                calBox.removeAllViews()
                if (!p.phoneCalendarOn) return
                if (!PhoneCalendar.canRead(this)) {
                    calBox.label("Nothing shows because calendar access is off. Turn the switch off and on again to allow it.", Type.CAPTION, Ui.ORANGE, 4)
                    return
                }
                for (c in PhoneCalendar.calendars(this)) calBox.addView(this.appCheckBox().apply {
                    text = c.name + if (c.account.isNotEmpty() && c.account != c.name) "  ·  ${c.account}" else ""
                    textSize = Type.BODY * Ui.fontScale
                    setTextColor(Ui.TEXT)
                    buttonTintList = android.content.res.ColorStateList.valueOf(c.color)
                    minHeight = dp(Ui.touch(48))
                    isChecked = c.id.toString() in p.phoneCalendars
                    setOnCheckedChangeListener { _, on -> p.phoneCalendars = if (on) p.phoneCalendars + c.id.toString() else p.phoneCalendars - c.id.toString() }
                }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
            }
            target.addView(this.appSwitch().apply {
                text = "Show my phone calendar in the app"
                textSize = Type.BODY * Ui.fontScale
                setTextColor(Ui.TEXT)
                minHeight = dp(Ui.touch(48))
                isChecked = p.phoneCalendarOn
                setOnCheckedChangeListener { _, on ->
                    if (!on) { p.phoneCalendarOn = false; drawCalendars(); return@setOnCheckedChangeListener }
                    CalendarSync.withPermission(this@SettingsActivity) { ok ->
                        if (!ok) { isChecked = false; Toast.makeText(context, "Calendar access was not allowed.", Toast.LENGTH_LONG).show(); return@withPermission }
                        if (p.phoneCalendars.isEmpty()) p.phoneCalendars = PhoneCalendar.calendars(this@SettingsActivity).filter { it.visible }.map { it.id.toString() }.toSet()
                        p.phoneCalendarOn = true
                        drawCalendars()
                    }
                }
            }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
            target.addView(calBox)
            drawCalendars()
            target.label("Read only. Shown here, never sent to the AI or Oli, no reminders from this app (Calendar already reminds you).", Type.CAPTION, Ui.DIM, 2)
            target.action("Check now", "Looks at Spectrum right away. A new notification appears in the list if something is new.") {
                save()
                checkNow()
            }
            target.action("What's new", "What changed in this version and the last few.") {
                showWhatsNew(WhatsNew.recent(this))
            }
            target.action("Check for app update", "Compares this build with the latest release on GitHub. If a newer version exists, its download starts.") {
                Thread {
                    val msg = Updater.check(this, manual = true)
                    runOnUiThread {
                        Toast.makeText(this, msg ?: "You are on the latest version.", Toast.LENGTH_LONG).show()
                        // a newer version: start the download, as the notification's Get the update does
                        if (msg?.startsWith("Version ") == true) startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(Updater.DOWNLOAD_URL)))
                    }
                }.start()
            }
            // a new phone without setting everything up again (feedback SN-QRXWL); the login is never in the file
            target.action("Export settings", "Saves your course settings, links, reminders, alerts, shuttle places and your to-do list to a file. Your login is not included.") {
                val stamp = java.time.LocalDate.now().toString()
                try {
                    startActivityForResult(Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
                        .setType("application/json").putExtra(Intent.EXTRA_TITLE, "spectrum-notify-settings-$stamp.json"), REQ_EXPORT)
                } catch (_: Exception) { Toast.makeText(this, "No app to save files with", Toast.LENGTH_LONG).show() }
            }
            target.action("Import settings", "Replaces your settings with ones from an exported file. You can undo right after.") {
                try {
                    startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
                        .setType("*/*"), REQ_IMPORT)
                } catch (_: Exception) { Toast.makeText(this, "No app to open files with", Toast.LENGTH_LONG).show() }
            }
            target.action("Send test notification", "Sends one test message so you can see how notifications look and that tapping opens the app.") {
                Notifier.push(this, "Test", "Notifications are working.\nTap the button below to open Spectrum.", true, listOf(Pair("Open Spectrum", p.site)), ignoreQuiet = true)
            }
            heading("Diagnostic lines",
                "Also lists technical lines in the Inbox (\"Check OK\", skipped items). Useful when reporting a problem.")
            target.addView(this.appSwitch().apply {
                text = "Show diagnostic lines"
                textSize = Type.BODY * Ui.fontScale
                setTextColor(Ui.TEXT)
                minHeight = dp(Ui.touch(48))
                isChecked = p.debugLog
                setOnCheckedChangeListener { _, on ->
                    p.debugLog = on
                    // Off is immediate: lines already saved go too, not just new ones
                    if (!on) NotifyLog.purgeDebug(this@SettingsActivity)
                }
            }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
            alarmBtn = target.action("Allow exact alarms", "Needed so class reminders arrive on time.") {
                if (Build.VERSION.SDK_INT >= 31) {
                    startActivity(Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM, Uri.parse("package:$packageName")))
                }
            }
            alarmHelp = target.getChildAt(target.childCount - 1)
            // built later than onResume ran: show or hide it now
            (if (Scheduler.canExact(this)) View.GONE else View.VISIBLE).let { alarmBtn.visibility = it; alarmHelp?.visibility = it }
            target.action("Allow background checks", "Shows Android's prompt to let Spectrum Notify run in the background (Unrestricted battery), so the checks are not stopped.") {
                askBatteryUnrestricted()
            }
        }
        accordion(app, "DATA RESOURCES", key = "data", icon = R.drawable.lk_folder,
            contents = listOf("Sources", "Credits", "Licences", "Privacy", "Weather (Open-Meteo)"),
            summary = "Where information comes from, and what leaves your phone",
            go = { startActivity(Intent(this, DataActivity::class.java)) })
        // not logged in yet: open the Profile section so the login buttons are in view
        if (!p.loggedIn && sections.isNotEmpty()) {
            sections[0].ensureBuilt()
            sections[0].body.visibility = View.VISIBLE
            sections[0].arrow.rotation = 90f
        }
        // deep links: open a specific section (toolbox -> appearance, startup -> your classes)
        val stay = intent.getBooleanExtra(EXTRA_STAY, false)
        intent.removeExtra(EXTRA_STAY)   // for this redraw only
        intent.getStringExtra(EXTRA_OPEN)?.let { asked ->
            // "online or in person" lives on each class's own page now, reached from the Classes card
            val key = if (asked == "inperson") "yourclasses" else asked
            sections.firstOrNull { it.key == key }?.let {
                if (!it.fixed) {
                    it.ensureBuilt()
                    it.body.visibility = View.VISIBLE
                    it.arrow.rotation = 90f
                }
                if (!stay) scrollTo(it)
            }
        }
    }

    /** Brings a section into view (deep links land on sections far down the page). */
    private fun scrollTo(s: Section) {
        val card = if (s.fixed) s.body else s.body.parent as? View
        card?.post {
            var v: View? = card
            var y = 0
            while (v != null && v !is android.widget.ScrollView) { y += v.top; v = v.parent as? View }
            (v as? android.widget.ScrollView)?.smoothScrollTo(0, (y - dp(16)).coerceAtLeast(0))
        }
    }

    private fun full() = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)

    private fun divider(box: LinearLayout) {
        if (box.childCount > 0 || box.tag != "card" && ((box.parent as? ViewGroup)?.indexOfChild(box) ?: 0) > 0)
            box.addView(View(this).apply { setBackgroundColor(Ui.BORDER) }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(1)))
    }

    /** A name with a smaller line under it, one text so TalkBack reads the row as one. */
    private fun twoLines(name: String, line: String) = android.text.SpannableString("$name\n$line").apply {
        val from = name.length + 1
        setSpan(android.text.style.StyleSpan(android.graphics.Typeface.BOLD), 0, name.length, 0)
        setSpan(android.text.style.RelativeSizeSpan(Type.CAPTION / Type.BODY_L), from, length, 0)
        setSpan(android.text.style.ForegroundColorSpan(Ui.DIM), from, length, 0)
    }

    private fun toggle(box: LinearLayout, name: String, line: String, on: Boolean, set: (Boolean) -> Unit): android.widget.Switch {
        val sw = appSwitch().apply {
            text = twoLines(name, line)
            textSize = Type.BODY_L * Ui.fontScale
            setTextColor(Ui.TEXT)
            minHeight = dp(Ui.touch(56))
            setPadding(0, dp(8), 0, dp(8))
            isChecked = on
            setOnCheckedChangeListener { _, v -> set(v) }
        }
        divider(box)
        box.addView(sw, full())
        return sw
    }

    /** A row of a card that opens something: name, the line under it, a chevron. */
    private fun row(box: LinearLayout, name: String, line: String, go: () -> Unit) {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = android.view.Gravity.CENTER_VERTICAL
            minimumHeight = dp(Ui.touch(56))
            setPadding(0, dp(8), 0, dp(8))
            isClickable = true
            isFocusable = true
            pressRipple(Radius.SM)
            contentDescription = "$name: $line"
            accessibilityDelegate = object : View.AccessibilityDelegate() {
                override fun onInitializeAccessibilityNodeInfo(host: View, info: AccessibilityNodeInfo) {
                    super.onInitializeAccessibilityNodeInfo(host, info)
                    info.className = Button::class.java.name
                }
            }
            setOnClickListener { go() }
        }
        row.addView(TextView(this).apply {
            text = twoLines(name, line)
            textSize = Type.BODY_L * Ui.fontScale
            setTextColor(Ui.TEXT)
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        row.addView(ImageView(this).apply {
            setImageResource(R.drawable.ic_chevron_right)
            setColorFilter(Ui.DIM)
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }, LinearLayout.LayoutParams(dp(24), dp(24)))
        divider(box)
        box.addView(row, full())
    }

    private fun drawCourses() {
        val box = courseBox ?: return
        box.removeAllViews()
        val courses = LinkedHashSet<String>()
        Courses.all(this).forEach { courses.add(it.code.uppercase()) }
        Groups.learnedPerCourse(this).keys.forEach { courses.add(it.uppercase()) }
        if (courses.isEmpty()) {
            divider(box)
            box.label("Your courses appear here after the first check (or pick one from the UM timetable).", Type.LABEL, Ui.DIM, 8)
                .setPadding(0, 0, 0, dp(8))
        }
        for (code in courses) {
            val n = ClassSettingsActivity.changes(this, code)
            row(box, Shorts.display(this, code), if (n == 0) "Same as default" else "$n change${if (n == 1) "" else "s"} by you") {
                startActivity(ClassSettingsActivity.intent(this, code))
            }
        }
    }

    /** A part that is always on the page, known to the search and to links by [key]. */
    private fun register(name: String, key: String, body: LinearLayout, icon: Int, contents: List<String>) {
        sections.add(Section(body, ImageView(this), name, icon, contents, key, fixed = true))
    }

    private fun paletteName(id: String) = id.replaceFirstChar { it.uppercase() }

    /**
     * The themes as small previews: the header band with its still scene, a course tag and the amber dot,
     * the name under each. The chosen one has a check mark and an outline, so it is not told by colour alone.
     */
    private fun palettePicker(into: LinearLayout) {
        val chosen = Palettes.byId(p.paletteId).id
        // the phone's font size counts too, else the chosen tile showed its tick and no name
        val perRow = if (textScale() >= 1.4f) 2 else 3
        Palettes.all.chunked(perRow).forEachIndexed { rowAt, sets ->
            val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; isBaselineAligned = false }
            sets.forEachIndexed { i, set ->
                val v = set.of(Ui.dark, Ui.pal.highContrast)
                val on = set.id == chosen
                val name = paletteName(set.id)
                val tile = LinearLayout(this).apply {
                    orientation = LinearLayout.VERTICAL
                    setPadding(dp(4), dp(4), dp(4), dp(6))
                    background = pickedBg(on, Ui.BG)
                    pressRipple(Radius.MD)
                    isClickable = true
                    isFocusable = true
                    contentDescription = name + if (on) ", selected" else ""
                    setOnClickListener { if (!on) usePalette(set.id) }
                }
                val preview = LinearLayout(this).apply {
                    orientation = LinearLayout.VERTICAL
                    background = roundBg(v.background, v.divider, this@SettingsActivity, Radius.SM)
                    clipToOutline = true   // the band keeps the tile's round corners
                    importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
                }
                val band = SeasonScene(this, set.id, v, moves = false)
                preview.addView(band, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(40)))
                preview.addView(LinearLayout(this).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = android.view.Gravity.CENTER_VERTICAL
                    setPadding(dp(6), dp(8), dp(6), dp(8))
                    // a made-up course tag, in that palette's colours
                    addView(tv("ABC", Type.CAPTION, v.onCourse, true).apply {
                        maxLines = 1
                        setPadding(dp(4), 0, dp(4), dp(1))
                        background = roundBg(v.course[0], v.course[0], this@SettingsActivity, Radius.SM)
                    })
                    addView(View(this@SettingsActivity).apply { background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(v.accent) } },
                        LinearLayout.LayoutParams(dp(10), dp(10)).apply { leftMargin = dp(6) })
                })
                tile.addView(preview)
                tile.addView(tv((if (on) "✓ " else "") + name, Type.CAPTION, Ui.TEXT, on).apply {
                    gravity = android.view.Gravity.CENTER
                    maxLines = 1
                    setPadding(0, dp(4), 0, 0)
                    importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                })
                row.addView(tile, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { if (i > 0) leftMargin = dp(8) })
            }
            // a short last row keeps tiles of the same width
            repeat(perRow - sets.size) { row.addView(View(this), LinearLayout.LayoutParams(0, 0, 1f).apply { leftMargin = dp(8) }) }
            into.addView(row, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = if (rowAt == 0) dp(6) else dp(8) })
        }
        into.label("The header's weather follows the forecast for UM. " + Weather.CREDIT, Type.CAPTION, Ui.DIM, 6)
    }

    /** Saves the palette and redraws the page where it was; Home and the other screens follow when you go back. */
    private fun usePalette(id: String) {
        p.paletteId = id
        Timetable.changed(this)   // the widgets too
        intent.putExtra(EXTRA_OPEN, "appearance").putExtra(EXTRA_STAY, true)
        Ui.keepScroll = (findViewById<ViewGroup>(android.R.id.content))?.let { scrollOf(it) }
        Ui.afterRecreate = "${paletteName(id)} theme applied"
        recreate()
    }

    private fun scrollOf(v: View): Int? = if (v is android.widget.ScrollView) v.scrollY
        else (v as? ViewGroup)?.let { g -> (0 until g.childCount).firstNotNullOfOrNull { scrollOf(g.getChildAt(it)) } }

    /** Key (masked), endpoint and model with Save (then a connection check), Check connection and Clear; used in Settings and in the version-tap dialog. */
    private fun aiForm(into: LinearLayout) {
        // a label above each field, so a filled field still says what it is, and TalkBack reads it (A5)
        fun named(label: String, make: () -> EditText): EditText {
            val l = into.label(label, Type.LABEL, Ui.TEXT, 12).apply { setTypeface(typeface, android.graphics.Typeface.BOLD) }
            return make().also { f -> if (f.id == View.NO_ID) f.id = View.generateViewId(); l.labelFor = f.id }
        }
        val key = named("API key") { into.field("", if (p.aiKey.isEmpty()) "Paste your key" else "Paste a new key", password = true) }
        val keyNote = into.label("", Type.CAPTION, Ui.DIM, 4)
        fun drawKeyNote() {
            keyNote.text = if (p.aiKey.isEmpty()) "" else "A key is saved (ends in ••••" + p.aiKey.takeLast(4) + "). Leave this empty to keep it."
            keyNote.visibility = if (p.aiKey.isEmpty()) View.GONE else View.VISIBLE
        }
        drawKeyNote()
        val base = named("Server address") { into.field(p.aiBaseUrl, "e.g. https://api.openai.com/v1") }
        val model = named("Model") { into.field(p.aiModel, "e.g. gpt-4o-mini") }
        // a key belongs to the provider it came from: a new endpoint host needs its own key typed in
        fun keyFits(): Boolean {
            if (!Ai.keyNeedsReentry(p.aiBaseUrl, base.text.toString(), key.text.toString(), p.aiKey)) return true
            key.error = "Enter the key for this endpoint. The saved key is for ${Ai.host(p.aiBaseUrl)}."
            key.requestFocus()
            return false
        }
        fun save(): Boolean {
            if (!Ai.httpsOnly(base.text.toString())) { base.error = "Must start with https://"; return false }
            if (!keyFits()) return false
            if (key.text.isNotBlank()) { p.aiKey = key.text.toString(); key.setText("") }
            p.aiBaseUrl = base.text.toString(); p.aiModel = model.text.toString()
            key.hint = "Paste a new key"; drawKeyNote()
            return true
        }
        // saves at once, then checks the connection by itself and says how it went
        lateinit var saveBtn: Button
        saveBtn = into.btn("Save") {
            if (!save()) return@btn
            val b = p.aiBaseUrl; val k = p.aiKey; val m = p.aiModel.trim().ifEmpty { "gpt-4o-mini" }
            if (k.isEmpty()) { Toast.makeText(this, "Saved. Add a key to use it.", Toast.LENGTH_SHORT).show(); return@btn }
            saveBtn.isEnabled = false; saveBtn.text = "Saved · checking…"
            Thread {
                val problem = try { Ai.chat(b, k, m, "Reply with the word OK.", "ping"); null } catch (e: Exception) { e.message ?: "no answer" }
                runOnUiThread {
                    saveBtn.isEnabled = true; saveBtn.text = "Save"
                    if (isFinishing) return@runOnUiThread
                    if (problem == null) Toast.makeText(this, "Saved. Connected to ${Ai.host(b)}.", Toast.LENGTH_SHORT).show()
                    else this.appDialog().setTitle("Saved, but couldn't connect")
                        .setMessage(problem).setPositiveButton("OK", null).show()
                }
            }.start()
        }
        // just a check, nothing saved
        into.btn("Check connection") {
            if (!Ai.httpsOnly(base.text.toString())) { base.error = "Must start with https://"; return@btn }
            if (!keyFits()) return@btn
            val k = key.text.toString().trim().ifEmpty { p.aiKey }
            if (k.isEmpty()) { key.error = "Enter a key first"; return@btn }
            val b = base.text.toString(); val m = model.text.toString().trim().ifEmpty { "gpt-4o-mini" }
            Toast.makeText(this, "Checking…", Toast.LENGTH_SHORT).show()
            Thread {
                val msg = try { Ai.chat(b, k, m, "Reply with the word OK.", "ping"); "Connected to ${Ai.host(b)}." } catch (e: Exception) { "Failed: " + (e.message ?: "no answer") }
                runOnUiThread { Toast.makeText(this, msg, Toast.LENGTH_LONG).show() }
            }.start()
        }
        into.btn("Clear") {
            confirm("Remove the AI key?", "The key, server address and model are removed from this phone.", "Remove") {
                p.aiKey = ""; p.aiBaseUrl = ""; p.aiModel = ""
                key.setText(""); key.hint = "Paste your key"; drawKeyNote(); base.setText(p.aiBaseUrl); model.setText(p.aiModel)
                Toast.makeText(this, "AI key removed.", Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun confirm(title: String, message: String, yes: String, onYes: () -> Unit) {
        this.appDialog().setTitle(title).setMessage(message)
            .setPositiveButton(yes) { _, _ -> onYes() }.setNegativeButton("Cancel", null).show()
    }

    private fun showAiDialog() {
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(24), dp(10), dp(24), 0) }
        aiForm(box)
        this.appDialog().setTitle("AI assistant").setView(android.widget.ScrollView(this).apply { addView(box) })
            .setNegativeButton("Close", null).show()
    }

    /** "UM LINKS" → "UM links": sentence case for headings, keeping the UM and AI acronyms. */
    private fun sectionTitle(t: String): String =
        t.lowercase().replaceFirstChar { it.uppercase() }.replace(Regex("""\b(um|ai)\b""", RegexOption.IGNORE_CASE)) { it.value.uppercase() }

    /** One settings section: its views plus the metadata the search and headers show. */
    /** Oli in the bottom bar (O7) and the speak button (S7), under AI assistant. */
    private fun oliSettings(t: LinearLayout) {
        val o = OliSettings(this)
        fun head(text: String, top: Int = 20) = t.label(text, Type.BODY_L, Ui.TEXT, top).bold()
        fun switch(text: String, on: Boolean, set: (Boolean) -> Unit) = t.addView(this.appSwitch().apply {
            this.text = text; textSize = Type.BODY * Ui.fontScale; setTextColor(Ui.TEXT); minHeight = dp(Ui.touch(48))
            isChecked = on; setOnCheckedChangeListener { _, v -> set(v) }
        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        head("Oli")
        t.label("Oli is in the middle of the bottom bar on every tab: tap to ask, hold to talk.", Type.CAPTION, Ui.DIM, 2)
        t.label("Offers", Type.BODY, Ui.TEXT, 12)
        t.chips(listOf("Off", "Wave only", "Gentle"), setOf(o.offers), false) { sel -> o.offers = sel.firstOrNull() ?: OliOffers.MODE_GENTLE }
        t.label("Gentle: now and then a short note, such as a class in 15 minutes or a task due today, from what is on this phone only. " +
            "At most 3 a day, never at night.", Type.CAPTION, Ui.DIM, 4)
        t.label("Owl movement", Type.BODY, Ui.TEXT, 12)
        t.chips(listOf("Follow phone", "Still"), setOf(o.movement), false) { sel -> o.movement = sel.firstOrNull() ?: 0 }
        switch("No offers during class", o.quietInClass) { o.quietInClass = it }

        head("Reading answers aloud")
        switch("Speak button under Oli's answers", o.speakButton) { o.speakButton = it }
        t.label("Voice", Type.BODY, Ui.TEXT, 12)
        val hasAi = Prefs(this).aiKey.isNotEmpty()
        t.chips(listOf("Phone", "AI model"), setOf(if (hasAi) o.voice else OliSettings.VOICE_PHONE), false) { sel ->
            val v = sel.firstOrNull() ?: 0
            if (v == OliSettings.VOICE_AI && !hasAi) {
                Toast.makeText(this, "Add an AI key above first. Until then the phone's voice reads the answers.", Toast.LENGTH_LONG).show()
                return@chips
            }
            if (v == OliSettings.VOICE_AI && o.voice != v) this.appDialog().setTitle("AI voice")
                .setMessage("Each answer you play is sent to ${Ai.host(Prefs(this).aiBaseUrl).ifEmpty { "your AI provider" }} to be read aloud. " +
                    "The phone's voice works offline and sends nothing.")
                .setPositiveButton("Use AI voice") { _, _ -> o.voice = OliSettings.VOICE_AI }
                .setNegativeButton("Keep the phone's voice", null).show()
            else o.voice = v
        }
        t.label("Phone: your phone's own text-to-speech, in English or Malay by the answer's language, offline when the phone has the voice. " +
            "AI model: your provider's voice (a Gemini key uses Gemini's speech), more like a person; offline, the phone's voice reads instead. Oli sounds bright and friendly either way. " +
            "Oli's voice reads answers and Walk me there's directions. Sound only starts when you press the speaker or start a walk.", Type.CAPTION, Ui.DIM, 4)
        t.label("Speed", Type.BODY, Ui.TEXT, 12)
        t.chips(listOf("0.8x", "1x", "1.2x"), setOf(o.speedIdx), false) { sel -> o.speedIdx = sel.firstOrNull() ?: 1 }
        lateinit var hear: Button
        hear = t.btn("Hear Oli") {
            if (OliSpeech.speakingId == "preview") { OliSpeech.stop(); return@btn }
            hear.text = "Stop"
            OliSpeech.preview(this) { hear.text = "Hear Oli" }
        }
    }

    class Section(
        val body: LinearLayout,
        val arrow: ImageView,
        val name: String,
        val icon: Int,
        val contents: List<String>,
        val key: String,
        /** Fills [body]; run the first time the section opens, so Settings opens without building every section. */
        val build: (LinearLayout) -> Unit = {},
        /** A row that opens its own page instead of a body. */
        val go: (() -> Unit)? = null,
        /** Always shown: nothing to open or close. */
        val fixed: Boolean = false,
    ) {
        var built = false
        fun ensureBuilt() { if (!built) { built = true; build(body) } }
    }

    private val sections = ArrayList<Section>()

    /** Opens one section and closes the others (shared by headers and search results). */
    private fun openSection(s: Section, col: LinearLayout) {
        s.go?.let { it(); return }
        if (s.fixed) { scrollTo(s); return }
        if (!FloatingOli.still(this)) android.transition.TransitionManager.beginDelayedTransition(col, android.transition.AutoTransition().setDuration(160))
        for (x in sections) if (!x.fixed) { x.body.visibility = View.GONE; x.arrow.rotation = 0f }
        s.ensureBuilt()
        s.body.visibility = View.VISIBLE
        s.arrow.rotation = 90f
    }

    /** A tappable section header with icon, name and a one-line contents list; one open at a time. */
    /**
     * Tasks you hid ("Hide this (wrong?)"), one card each with its own Restore. Ones already past their due time
     * are dropped here (and after each check), so the list only holds tasks still to come.
     */
    private fun hiddenTaskList(box: LinearLayout) {
        val now = System.currentTimeMillis() / 1000
        val all = Checker.hiddenTasks(this)
        all.filter { it.due in 1 until now }.forEach { t -> t.keys.forEach { NotifyLog.unhideEvent(this, it) } }
        val tasks = all.filter { it.due !in 1 until now }
        if (tasks.isEmpty()) {
            box.label("Hidden deadlines", Type.LABEL, Ui.TEXT, 16).bold()
            box.label("None. \"Hide this (wrong?)\" on a task puts it here, so you can bring it back.", Type.CAPTION, Ui.DIM, 2)
            return
        }
        // folded by default: a tap on the header shows the list (ticket SN-GPWAE)
        val list = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; visibility = View.GONE }
        val arrow = ImageView(this).apply { setImageResource(R.drawable.ic_chevron_right); setColorFilter(Ui.DIM) }
        val head = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = android.view.Gravity.CENTER_VERTICAL
            minimumHeight = dp(Ui.touch(48))
            isClickable = true
            background = rippleBg(0, 0, this@SettingsActivity, Radius.SM)
            contentDescription = "Hidden deadlines, ${tasks.size}. Tap to show or hide"
        }
        head.addView(tv("Hidden deadlines (${tasks.size})", Type.LABEL, Ui.TEXT, true), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        head.addView(arrow, LinearLayout.LayoutParams(dp(22), dp(22)))
        head.setOnClickListener {
            val open = list.visibility != View.VISIBLE
            list.visibility = if (open) View.VISIBLE else View.GONE
            arrow.rotation = if (open) 90f else 0f
        }
        box.addView(head, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(12) })
        box.addView(list, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        list.label("Not on Home, in the Inbox or in reminders. Restore one to see it again after the next check.", Type.CAPTION, Ui.DIM, 2)
        val fmt = java.time.format.DateTimeFormatter.ofPattern("EEE d MMM, HH:mm", java.util.Locale.ENGLISH)
        for (t in tasks) {
            val card = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = android.view.Gravity.CENTER_VERTICAL
                setPadding(0, dp(8), 0, dp(8))
            }
            val text = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
            text.addView(tv(t.name, Type.BODY, Ui.TEXT, true).apply { maxLines = 2 })
            // a guessed time (older hides, see Checker.pruneHidden) is not shown as a due date
            val due = if (t.due > now + 15 * 86400 - 3600 || t.due == 0L) "" else "Due " + java.time.Instant.ofEpochSecond(t.due).atZone(zone()).format(fmt)
            val sub = listOf((Regex("""[A-Z]{3,4}\d{4}""").find(t.course)?.value?.let { Shorts.display(this, it) } ?: t.course), due).filter { it.isNotEmpty() }.joinToString(" · ")
            if (sub.isNotEmpty()) text.addView(tv(sub, Type.CAPTION, Ui.DIM).apply { setPadding(0, dp(2), 0, 0) })
            card.addView(text, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            card.addView(button("Restore", Emphasis.SECONDARY) {
                t.keys.forEach { NotifyLog.unhideEvent(this, it) }
                list.removeViewAt(list.indexOfChild(card) + 1)
                list.removeView(card)
                Toast.makeText(this, "${t.name} shows again after the next check.", Toast.LENGTH_SHORT).show()
            }.apply { contentDescription = "Restore ${t.name}" })
            list.addView(card, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
            list.addView(View(this).apply { setBackgroundColor(Ui.BORDER) }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(1)))
        }
    }

    private fun accordion(
        col: LinearLayout,
        title: String,
        intro: String = "",
        key: String = "",
        icon: Int = 0,
        contents: List<String> = emptyList(),
        summary: String = "",
        go: (() -> Unit)? = null,
        build: (LinearLayout) -> Unit = {},
    ): LinearLayout {
        val card = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val body = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
            setPadding(0, 0, 0, dp(16))
        }
        val arrow = ImageView(this).apply {
            setImageResource(R.drawable.ic_chevron_right)
            setColorFilter(Ui.DIM)
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        val head = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = android.view.Gravity.CENTER_VERTICAL
            minimumHeight = dp(maxOf(54, Ui.touch(48)))
            setPadding(0, dp(6), 0, dp(6))
            isClickable = true
            pressRipple(Radius.SM)
            contentDescription = "${sectionTitle(title)}: " + summary.ifEmpty { contents.joinToString(", ") }
            // TalkBack says "button", and collapsed / expanded
            accessibilityDelegate = object : View.AccessibilityDelegate() {
                override fun onInitializeAccessibilityNodeInfo(host: View, info: AccessibilityNodeInfo) {
                    super.onInitializeAccessibilityNodeInfo(host, info)
                    info.className = Button::class.java.name
                    // a row that opens its own page has nothing to expand
                    if (go == null) info.addAction(if (body.visibility == View.VISIBLE) AccessibilityNodeInfo.AccessibilityAction.ACTION_COLLAPSE
                        else AccessibilityNodeInfo.AccessibilityAction.ACTION_EXPAND)
                }

                override fun performAccessibilityAction(host: View, action: Int, args: Bundle?): Boolean =
                    if (action == AccessibilityNodeInfo.ACTION_EXPAND || action == AccessibilityNodeInfo.ACTION_COLLAPSE) host.performClick()
                    else super.performAccessibilityAction(host, action, args)
            }
        }
        head.addView(LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(TextView(this@SettingsActivity).apply {
                text = sectionTitle(title)
                textSize = Type.BODY_L * Ui.fontScale
                setTextColor(Ui.TEXT)
                setTypeface(typeface, android.graphics.Typeface.BOLD)
            })
            if (summary.isNotEmpty() || contents.isNotEmpty()) addView(TextView(this@SettingsActivity).apply {
                tag = "summary:" + key.ifEmpty { title.lowercase() }
                // the current values when the section has them ("01:00–07:00"), else what is inside
                text = summary.ifEmpty { contents.joinToString("  ·  ") }
                textSize = Type.CAPTION * Ui.fontScale
                setTextColor(Ui.DIM)
                // wraps (up to 4 lines) so the times are not cut off at large text sizes
                maxLines = 4
                ellipsize = android.text.TextUtils.TruncateAt.END
            })
        }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        head.addView(arrow, LinearLayout.LayoutParams(dp(24), dp(24)))
        val s = Section(body, arrow, title, icon, contents, key.ifEmpty { title.lowercase() }, build, go)
        head.setOnClickListener {
            if (body.visibility == View.VISIBLE) {
                // tapping the open section closes it again
                if (!FloatingOli.still(this)) android.transition.TransitionManager.beginDelayedTransition(col, android.transition.AutoTransition().setDuration(160))
                body.visibility = View.GONE
                arrow.rotation = 0f
            } else openSection(s, col)
        }
        divider(col)
        card.addView(head)
        card.addView(body)
        col.addView(card, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        if (intro.isNotEmpty()) body.label(intro, Type.CAPTION, Ui.DIM, 0)
        sections.add(s)
        return body
    }

    override fun onResume() {
        super.onResume()
        recreateIfLookChanged()
        // (parts of sections not opened yet are not built: nothing to refresh there)
        drawCourses()
        if (::linksBox.isInitialized) LinksEditor.renderSection(this, linksBox)
        undoImport?.let { before ->
            undoImport = null
            undoBar("Settings imported") {
                try { SettingsBackup.apply(this, SettingsBackup.read(before, keepCalendarLinks = true)); afterImport() }
                catch (_: Exception) { Toast.makeText(this, "Could not undo the import", Toast.LENGTH_LONG).show() }
            }
        }
        val vis = if (Scheduler.canExact(this)) View.GONE else View.VISIBLE
        if (::alarmBtn.isInitialized) alarmBtn.visibility = vis
        alarmHelp?.visibility = vis
        refreshProfile()
    }

    @Deprecated("Activity result API: this app uses plain Activity")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        val uri = data?.data
        if (resultCode != RESULT_OK || uri == null) return
        when (requestCode) {
            REQ_EXPORT -> try {
                contentResolver.openOutputStream(uri, "wt")!!.use { it.write(SettingsBackup.export(this).toByteArray()) }
                Toast.makeText(this, "Settings exported", Toast.LENGTH_SHORT).show()
            } catch (_: Exception) { Toast.makeText(this, "Could not save the file", Toast.LENGTH_LONG).show() }
            REQ_IMPORT -> {
                // read at most MAX_BYTES + 1: a huge or endless file is refused without filling memory
                val bytes = try { contentResolver.openInputStream(uri)!!.use { s -> s.readNBytesCompat(SettingsBackup.MAX_BYTES + 1) } }
                    catch (_: Exception) { Toast.makeText(this, "Could not read the file", Toast.LENGTH_LONG).show(); return }
                // checked in full before anything is written
                val plan = try { SettingsBackup.read(String(bytes, Charsets.UTF_8)) }
                    catch (e: IllegalArgumentException) { Toast.makeText(this, e.message, Toast.LENGTH_LONG).show(); return }
                    catch (_: Exception) { Toast.makeText(this, "This file is not a Spectrum Notify settings export.", Toast.LENGTH_LONG).show(); return }
                if (plan.count == 0) { Toast.makeText(this, "This file has no settings to import.", Toast.LENGTH_LONG).show(); return }
                val from = (if (plan.version.isNotEmpty()) " from version ${plan.version}" else "") +
                    (if (plan.exported > 0) ", saved " + java.time.Instant.ofEpochSecond(plan.exported).atZone(zone()).toLocalDate() else "")
                val full = SettingsBackup.overflow(this, plan)
                this.appDialog()
                    .setTitle("Import settings?")
                    .setMessage("${plan.count} settings$from. Your current settings are replaced; your login stays as it is." +
                        (if (!plan.todo.isNullOrEmpty()) " Your to-do items from the file are added to your list; nothing on it is removed." else "") +
                        (if (full > 0) "\n\n$full to-do items do not fit and are left out: an import fills the list up to ${SettingsBackup.MAX_ITEMS}." else "") +
                        leftOut(plan.skipped))
                    .setPositiveButton("Import") { _, _ -> importSettings(plan) }
                    .setNegativeButton("Cancel", null)
                    .show()
            }
        }
    }

    private fun importSettings(plan: SettingsBackup.Plan) {
        val before = SettingsBackup.export(this)
        SettingsBackup.apply(this, plan)
        undoImport = before
        afterImport()
    }

    /** Alarms and checks follow the new settings; the page is rebuilt to show them. */
    private fun afterImport() {
        Scheduler.ensurePolling(this)
        Scheduler.scheduleAll(this)
        recreate()
    }

    override fun onPause() {
        super.onPause()
        save()  // settings are saved when you leave the screen
    }

    private fun loginWords() =
        if (!p.loggedIn) "Not logged in" else "Logged in" + (if (p.userName.isNotEmpty()) " as ${p.userName}" else "")

    private fun refreshProfile() {
        // the row's own line was written when the page was built: a login since then must show there too
        window.decorView.findViewWithTag<TextView>("summary:profile")?.let {
            it.text = loginWords()
            (it.parent.parent as View).contentDescription = "Profile: ${it.text}"
        }
        if (!::profileStatus.isInitialized) return
        profileStatus.text = loginWords() + "\nLast check: ${p.lastRun}"
        profileStatus.setTextColor(if (p.loggedIn) Ui.GREEN else Ui.RED)
    }


    /** The remaining free-text boxes (course lists). Times, hours and choices save as soon as they change. */
    private fun save() {
        // the typed fields are gone; their saved values are left as they are
        Scheduler.ensurePolling(this)
        Scheduler.scheduleAll(this)
    }
}

/** Up to [max] bytes of the stream (InputStream.readNBytes needs Android 13). */
private fun java.io.InputStream.readNBytesCompat(max: Int): ByteArray {
    val out = java.io.ByteArrayOutputStream()
    val buf = ByteArray(8192)
    while (out.size() < max) {
        val n = read(buf, 0, minOf(buf.size, max - out.size()))
        if (n < 0) break
        out.write(buf, 0, n)
    }
    return out.toByteArray()
}
