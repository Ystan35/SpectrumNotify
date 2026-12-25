package my.spectrum.notify

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.graphics.Typeface
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast

/** All your courses: class times, and a button to each course's Spectrum home page. */
class CoursesActivity : BaseActivity() {
    companion object {
        private const val MATCH = ViewGroup.LayoutParams.MATCH_PARENT
        private const val WRAP = ViewGroup.LayoutParams.WRAP_CONTENT
        /** A course code: this screen becomes that course's page, with everything about the course in one place. */
        const val EXTRA_CODE = "code"
        /** The course's Spectrum id, where the opener knows it: a retaken course has the same code twice. */
        const val EXTRA_ID = "id"
    }

    private lateinit var box: LinearLayout
    private val only: String? by lazy { intent.getStringExtra(EXTRA_CODE) }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        box = only?.let { screen(Shorts.display(this, it)) }
            ?: screen("Courses", navTo = CoursesActivity::class.java, onRefresh = {})
    }

    override fun onResume() {
        super.onResume()
        recreateIfLookChanged()
        render()
        ticker.run()
        redrawWhenChanged(::stateSig) { render() }
    }

    override fun onPause() {
        super.onPause()
        tickHandler.removeCallbacks(ticker)
    }

    /** Updates the course page's Next class countdown each minute while the page is open (R3). */
    private var countdownTick: (() -> Unit)? = null
    private val tickHandler = android.os.Handler(android.os.Looper.getMainLooper())
    private val ticker: Runnable = object : Runnable {
        override fun run() {
            tickHandler.removeCallbacks(this)
            countdownTick?.invoke()
            // on the next whole minute
            tickHandler.postDelayed(this, 60_000L - System.currentTimeMillis() % 60_000L + 200)
        }
    }


    /** The course page's links: web pages in the in-app browser tab, Join class in the meeting app (R12). */
    private fun open(url: String) = openLink(url)

    /** The list's order while this screen is open: sorted once, so a row never moves under your finger. */
    private val order = LinkedHashMap<String, Int>()
    /** Keeps each row's class line current, in place. */
    private val rowTicks = ArrayList<(Long) -> Unit>()

    /** The data; on a course page also which classes have started or gone (its "Now" and "Next" marks). */
    private fun stateSig(): String {
        if (only == null) return dataSig()
        val now = System.currentTimeMillis() / 1000
        // the course page also shows your work, late tasks and marks
        val work = listOf("work", "marks").map { getSharedPreferences(it, MODE_PRIVATE).all.hashCode() }
        val late = State.readOnly(this).j.optJSONArray("overdue")?.toString().hashCode()
        return dataSig() + "$work$late" + Checker.classes(this).filter { it.end > now }.joinToString { "${it.start}${it.start <= now}" }
    }

    private fun render() {
        draw()
        markDrawn()
    }

    private fun draw() {
        val fresh = Courses.all(this)
        only?.let { code -> renderCourse(code, fresh); return }
        box.removeAllViews()
        rowTicks.clear()
        countdownTick = { val t = System.currentTimeMillis() / 1000; rowTicks.forEach { it(t) } }
        if (fresh.isEmpty()) {
            val loggedIn = Prefs(this).loggedIn
            box.label("No courses yet", Type.HEADLINE, Ui.TEXT, 24).bold()
            box.label(
                if (loggedIn) "Your courses appear after the next check of Spectrum."
                else "Log in first, then your courses are listed here.",
                Type.BODY, Ui.DIM, 8,
            )
            if (loggedIn) {
                box.btn("Check Spectrum now") {
                    checkNow()
                }
            } else {
                box.btn("Log in") { startActivity(Intent(this, LoginWebActivity::class.java)) }
            }
            return
        }
        // read once for the whole page: state.json is large, and every read parses all of it
        val st = State.readOnly(this)   // never written here
        val learned = Groups.learnedPerCourse(this, st)
        val colours = Timetable.colours(this, fresh.map { it.code }.toSet())
        val ov = try { Checker.overview(this) } catch (_: Exception) { Checker.Overview(emptyList(), emptyList()) }
        fun nextOf(c: Courses.Course) = ov.classes.firstOrNull { it.code.equals(c.code, true) }
        // the next class first, then by name; courses that turn up later go to the end
        fresh.filter { it.code !in order }.sortedWith(compareBy<Courses.Course>({ nextOf(it)?.start ?: Long.MAX_VALUE }, { nameOf(it) }))
            .forEach { order[it.code] = order.size }
        val list = fresh.sortedBy { order[it.code] }
        // search every course's files (R7): opens Materials with the box focused
        box.addView(iconText(R.drawable.ic_search, "Search your course files", Type.BODY, Ui.DIM).apply {
            minHeight = dp(Ui.touch(48))
            setPadding(dp(12), dp(10), dp(12), dp(10))
            compoundDrawablePadding = dp(8)
            background = rippleBg(Ui.BAR, Ui.BORDER_STRONG, this@CoursesActivity, Radius.SM)
            isClickable = true
            contentDescription = "Search your course files"
            setOnClickListener { startActivity(Intent(this@CoursesActivity, MaterialsActivity::class.java).putExtra(MaterialsActivity.EXTRA_SEARCH, true)) }
        }, LinearLayout.LayoutParams(MATCH, WRAP).apply { topMargin = dp(8); bottomMargin = dp(4) })
        list.forEachIndexed { i, c ->
            if (i > 0) box.addView(divider(), LinearLayout.LayoutParams(MATCH, dp(1)))
            box.addView(row(c, colours[c.code] ?: Ui.CYAN, learned[c.code.uppercase()] ?: emptyList(), ov, Checker.classes(this)).apply {
                if (i == 0) tag = "guide:course"
            }, LinearLayout.LayoutParams(MATCH, WRAP))
        }
        box.addView(divider(), LinearLayout.LayoutParams(MATCH, dp(1)))
        // page actions, under the courses: two equal SECONDARY buttons, then a quiet text action
        box.label("${list.size} course" + (if (list.size == 1) "" else "s"), Type.CAPTION, Ui.DIM, 12)
        val actions = FlowRow(this, dp(8))
        actions.addView(button("Refresh classes", Emphasis.SECONDARY) { refreshClasses() }.apply {
            contentDescription = "Refresh my classes from Spectrum"
        })
        actions.addView(button("Short names", Emphasis.SECONDARY) { batchShorts(list) }.apply {
            contentDescription = "Set short names for all courses"
        })
        box.addView(actions, LinearLayout.LayoutParams(MATCH, WRAP).apply { topMargin = dp(8) })
        if (Prefs.isUm(this)) box.addView(button("+  Add a course from the UM timetable", Emphasis.TERTIARY) {
            startActivity(Intent(this, CatalogActivity::class.java))
        }.apply { gravity = Gravity.START or Gravity.CENTER_VERTICAL }, LinearLayout.LayoutParams(WRAP, WRAP).apply { topMargin = dp(4) })   // stays left when it wraps (D5)
    }

    private fun divider() = View(this).apply { setBackgroundColor(Ui.BORDER) }

    private fun nameOf(c: Courses.Course) = titleCase(Timetable.classTitle(c.code, c.name, "").ifEmpty { c.code })

    private fun occsOf(c: Courses.Course, learned: List<String>): List<String> =
        (Catalog.find(this, c.code)?.occs() ?: emptyList()).ifEmpty { learned }

    private fun occNow(code: String): String = Regex(Regex.escape(code) + ":occ([0-9]+[a-z]?)", RegexOption.IGNORE_CASE)
        .find(Prefs(this).myGroups)?.groupValues?.get(1) ?: ""

    /** Spectrum's weekly classes this Occ does not have (the Occ may be wrong). */
    private fun notInOcc(c: Courses.Course): List<Slot> {
        val fromList = c.slots.filter { it.grp.startsWith("cat-") }
        return c.slots.filter { s -> !s.manual && fromList.none { it.day == s.day && it.start < s.end && s.start < it.end } }
    }

    private fun mismatch(c: Courses.Course, current: String) = current.isNotEmpty() && c.slots.any { it.grp.startsWith("cat-") } &&
        notInOcc(c).isNotEmpty() && "${c.code.uppercase()}|$current" !in occOk()

    /** By course id, which every saved task carries; by the code in the short name only where there is no id. */
    private fun isOf(c: Courses.Course, id: Long, short: String?) =
        if (c.id > 0L && id > 0L) id == c.id else short?.contains(c.code, true) == true

    /** One course on the list: tag, name, the next class, and how much is due. A tap opens its page. */
    private fun row(c: Courses.Course, colour: Int, learned: List<String>, ov: Checker.Overview, classes: List<Checker.ClassItem>): View {
        val now = System.currentTimeMillis() / 1000
        val title = nameOf(c)
        val current = occNow(c.code)
        val occMissing = current.isEmpty() && occsOf(c, learned).isNotEmpty()
        val occCheck = current.isNotEmpty() && (Prefs(this).occNeedsCheck(c.code) || mismatch(c, current))
        fun nextAt(t: Long) = classes.firstOrNull {
            it.code.equals(c.code, true) && it.end > t && it.start < t + 7 * 86400L && !Timetable.cancelledAt(this, c.code, it.start)
        }
        // the next class, else the weekly times
        fun words(t: Long): String {
            val next = nextAt(t) ?: return DayLine.weeklyTimes(c.slots.map { it.day to it.start }).ifEmpty { "No class times known yet" }
            val venue = Timetable.venueAt(this, c.code, next.start)
            return (if (next.start <= t) "Now, ends " + hhmm(next.end) else "Next: " + dayLabel(next.start) + " " + hhmm(next.start)) +
                if (venue.isNotEmpty()) " · $venue" else ""
        }
        val due = ov.due.count { isOf(c, it.courseId, it.course) && !Checker.isTaskDone(this, it.name, it.eventId, it.ts) }

        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val head = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        head.addView(courseTag(Shorts.display(this, c.code.uppercase()), colour))
        if (current.isNotEmpty()) head.addView(tv("Occ $current", Type.CAPTION, Ui.DIM).apply { setPadding(dp(8), 0, 0, 0) })
        col.addView(head)
        col.addView(tv(title, Type.BODY_L, Ui.TEXT, true).apply {
            maxLines = 2; ellipsize = android.text.TextUtils.TruncateAt.END; setPadding(0, dp(4), 0, 0)
        })
        val whenLine = tv("", Type.LABEL, Ui.DIM).apply { setPadding(0, dp(2), 0, 0) }
        col.addView(whenLine)
        if (occMissing || occCheck) col.addView(tv(if (occMissing) "Set your Occ" else "Check your Occ", Type.LABEL, Ui.YELLOW, true)
            .apply { setPadding(0, dp(2), 0, 0) })

        return LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = dp(Ui.touch(64))
            setPadding(0, dp(12), 0, dp(12))
            addView(col, LinearLayout.LayoutParams(0, WRAP, 1f))
            if (due > 0) addView(tv("$due due", Type.LABEL, Ui.PURPLE, true).apply { setPadding(dp(8), 0, 0, 0) })
            addView(chevron(), LinearLayout.LayoutParams(dp(24), dp(24)).apply { leftMargin = dp(4) })
            isClickable = true
            pressRipple(Radius.SM)
            val row = this
            var said = ""
            val show: (Long) -> Unit = show@{ t ->
                val w = words(t)
                if (w == said) return@show
                said = w
                whenLine.text = w
                whenLine.setTextColor(if (nextAt(t) != null) Ui.TEXT else Ui.DIM)
                row.contentDescription = "${c.code}, $title. $w." + (if (due > 0) " $due due." else "") +
                    (if (occMissing) " Set your Occ." else if (occCheck) " Check your Occ." else "") + " Tap for its classes, deadlines and materials"
            }
            show(now)
            rowTicks.add(show)
            setOnClickListener { startActivity(Intent(this@CoursesActivity, CoursesActivity::class.java).putExtra(EXTRA_CODE, c.code).putExtra(EXTRA_ID, c.id)) }
        }
    }

    private fun chevron() = android.widget.ImageView(this).apply {
        setImageResource(R.drawable.ic_chevron_right)
        setColorFilter(Ui.DIM)
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    /** The top of a course's page: short name, Occ, name, class times, attendance and the Occ check. */
    private fun top(c: Courses.Course, colour: Int, learned: List<String>, ov: Checker.Overview): View {
        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }

        val pp = Prefs(this)
        val occs = occsOf(c, learned)
        val current = occNow(c.code)
        val occMissing = current.isEmpty() && occs.isNotEmpty()

        // the course tag (with your short form), the Occ pill at the end of the same line
        val head = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        head.addView(android.widget.FrameLayout(this).apply {
            addView(courseTag(Shorts.display(this@CoursesActivity, c.code.uppercase()), colour).apply { textSize = Type.TITLE * Ui.fontScale },
                android.widget.FrameLayout.LayoutParams(WRAP, WRAP, Gravity.CENTER_VERTICAL))
            minimumHeight = dp(Ui.touch(48))
        }, LinearLayout.LayoutParams(0, WRAP, 1f))
        val settings = { startActivity(ClassSettingsActivity.intent(this, c.code)) }
        // not set: a filled "Set Occ" you cannot miss
        if (occMissing) head.addView(chip("Set Occ", true, Ui.SIGNAL, Type.LABEL, 14) { settings() }.apply {
            tag = "guide:occ"   // the first-run guide points at the first one
            setTextColor(onFill(Ui.SIGNAL))
            contentDescription = "Occ for ${c.code}: not set. Tap to choose it"
        }, LinearLayout.LayoutParams(WRAP, WRAP))
        else if (current.isNotEmpty()) head.addView(tv("Occ $current", Type.LABEL, Ui.DIM))
        col.addView(head)
        col.addView(tv(nameOf(c), Type.TITLE, Ui.TEXT, true).apply {
            if (Build.VERSION.SDK_INT >= 28) isAccessibilityHeading = true
        })

        // ONE notice when the Occ needs a look: just picked (check it against MAYA), or Spectrum has
        // weekly classes this Occ does not. "Looks right" settles both.
        val notInOcc = notInOcc(c)
        val okKey = "${c.code.uppercase()}|$current"
        val mismatch = mismatch(c, current)
        val occCheck = current.isNotEmpty() && (pp.occNeedsCheck(c.code) || mismatch)

        // class times: each one with where it is and who teaches it; tap for the class popup in Timetable
        if (c.slots.isEmpty()) {
            // without an Occ the UM times are not in the timetable yet, though Spectrum may still show a next class
            val nh = tv(if (occMissing) "Set your Occ to add the class times from the UM timetable." else "No class times known yet",
                Type.BODY, Ui.DIM).apply { setPadding(0, dp(10), 0, 0) }
            col.addView(nh)
            col.addView(button("Refresh class times", Emphasis.TERTIARY) {
                Scheduler.checkByHand(this)
                nh.text = "Checking Spectrum…"
                Toast.makeText(this, "Checking Spectrum — class times update when the check finishes.", Toast.LENGTH_SHORT).show()
            }, LinearLayout.LayoutParams(WRAP, WRAP).apply { leftMargin = dp(-12) })
        } else {
            val times = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(0, dp(8), 0, 0) }
            // which weekly slot the next class is (same day, overlapping times)
            val nextSlot = ov.classes.firstOrNull { it.code.equals(c.code, true) }?.let { n ->
                val st0 = localDt(n.start); val m0 = st0.hour * 60 + st0.minute
                val et0 = localDt(n.end); val m1 = et0.hour * 60 + et0.minute
                c.slots.filter { it.day == st0.dayOfWeek.value && it.start < m1 && m0 < it.end }
                    .minByOrNull { kotlin.math.abs(it.start - m0) }
                    ?.let { it.key to if (System.currentTimeMillis() / 1000 >= n.start) "Now" else "Next" }
            }
            for (s in c.slots) {
                val kind = if (s.kind == SlotKind.CLASS) "" else "  ·  ${s.kind.label}"
                val venue = Timetable.venueOf(this, s)
                val online = venue == "Online"
                val lecturer = Timetable.choiceOf(this, s)?.detail().orEmpty()
                val row = LinearLayout(this).apply {
                    orientation = LinearLayout.VERTICAL
                    setPadding(dp(8), dp(8), dp(8), dp(8))
                    background = rippleBg(Ui.BG, 0, this@CoursesActivity, Radius.SM)
                    contentDescription = "${Timetable.DAY_FULL[s.day - 1]} ${Timetable.fmtMin(s.start)} to ${Timetable.fmtMin(s.end)}$kind, " +
                        venue.ifEmpty { "place not known" } + (if (lecturer.isNotEmpty()) ", $lecturer" else "") + ". Tap for details"
                    setOnClickListener {
                        startActivity(Intent(this@CoursesActivity, TimetableActivity::class.java).putExtra(TimetableActivity.EXTRA_SLOT, s.key))
                    }
                }
                // the weekly slot of the next class says so: "Now" while it runs, else "Next" (R3)
                val tag = nextSlot?.takeIf { it.first == s.key }?.second
                val line = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
                line.addView(iconText(R.drawable.ic_cat_deadline,
                    "${Timetable.DAY_FULL[s.day - 1]}  ${Timetable.fmtMin(s.start)} – ${Timetable.fmtMin(s.end)}$kind",
                    Type.BODY, Ui.TEXT), LinearLayout.LayoutParams(0, WRAP, 1f))
                if (tag != null) {
                    line.addView(tv(tag, Type.CAPTION, Ui.ON_ACCENT, true).apply {
                        setPadding(dp(9), dp(2), dp(9), dp(2))
                        background = roundBg(Ui.ACCENT, Ui.ACCENT, this@CoursesActivity, Radius.SM)
                    }, LinearLayout.LayoutParams(WRAP, WRAP).apply { marginEnd = dp(6) })
                    row.contentDescription = "$tag. " + row.contentDescription
                }
                line.addView(android.widget.ImageView(this).apply {
                    setImageResource(R.drawable.ic_chevron_right); setColorFilter(Ui.TEXT)
                    importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                }, LinearLayout.LayoutParams(dp(20), dp(20)))
                row.addView(line)
                if (venue.isNotEmpty()) row.addView(iconText(Timetable.venueIcon(venue), venue,
                    Type.LABEL, if (online) Ui.CYAN else Ui.TEXT, true).apply { setPadding(0, dp(4), 0, 0) })
                if (lecturer.isNotEmpty()) row.addView(tv(lecturer, Type.LABEL, Ui.DIM).apply { setPadding(dp(28), dp(2), 0, 0) })
                times.addView(row, LinearLayout.LayoutParams(MATCH, WRAP).apply { topMargin = dp(2) })
            }
            col.addView(times)
        }

        // today's class: the one on now, else one you can say you are going to, else the last one
        val now = System.currentTimeMillis() / 1000
        val today = Checker.classes(this).filter { it.code.equals(c.code, true) && localDt(it.start).toLocalDate() == localDt(now).toLocalDate() }
            .sortedBy { it.start }
        val started = today.lastOrNull { it.start <= now }
        listOfNotNull(started?.takeIf { now < it.end }, today.firstOrNull { it.start > now }, started)
            .firstNotNullOfOrNull { AttendanceRow.view(this, it) }?.let { col.addView(it, LinearLayout.LayoutParams(MATCH, WRAP)) }

        // what Spectrum's own gradebook says, when it has attendance in it
        val percents = Marks.shown(this, c.id)?.let { Marks.attendance(it) }.orEmpty()
        if (percents.isNotEmpty()) {
            val figures = percents.singleOrNull()?.let { "${it.second}%" }
                ?: percents.joinToString(", ") { "${it.first} ${it.second}%" }.let { ": $it" }
            col.addView(tv("Attendance so far" + (if (percents.size == 1) " " else "") + "$figures, from Spectrum's marks", Type.LABEL, Ui.TEXT)
                .apply { setPadding(0, dp(4), 0, dp(4)) })
        }

        if (occCheck) {
            val note = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(14), dp(12), dp(14), dp(12))
                background = roundBg(Ui.tint(Ui.YELLOW, 0x2A), Ui.tint(Ui.YELLOW, 0x2A), this@CoursesActivity, Radius.MD)
            }
            note.addView(tv("Check your Occ", Type.BODY, Ui.TEXT, true))
            val whenText = notInOcc.take(2).joinToString(", ") { "${Timetable.DAYS[it.day - 1]} ${Timetable.fmtMin(it.start)}" }
            note.addView(tv(
                (if (mismatch) "Spectrum also has ${c.code} on $whenText, which Occ $current doesn't. " else "") +
                    "Do the times above match MAYA?",
                Type.LABEL, Ui.TEXT,
            ).apply { setPadding(0, dp(4), 0, dp(10)) })
            val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            row.addView(button("Looks right", Emphasis.SECONDARY, Ui.CYAN) {
                pp.setOccNeedsCheck(c.code, false)
                occOkAdd(okKey)
                render()
            }.apply { contentDescription = "Occ $current for ${c.code} looks right" }, LinearLayout.LayoutParams(0, WRAP, 1f).apply { rightMargin = dp(8) })
            row.addView(button("Change Occ", Emphasis.SECONDARY, Ui.CYAN) { settings() }, LinearLayout.LayoutParams(0, WRAP, 1f))
            note.addView(row)
            col.addView(note, LinearLayout.LayoutParams(MATCH, WRAP).apply { topMargin = dp(12) })
        }

        return col
    }

    /** The course page: its card at the top, then next class, online or in person, deadlines, materials and notifications. */
    private fun renderCourse(code: String, all: List<Courses.Course>) {
        box.removeAllViews()
        val wanted = intent.getLongExtra(EXTRA_ID, 0L)
        val c = all.firstOrNull { wanted > 0L && it.id == wanted } ?: all.firstOrNull { it.code.equals(code, true) }
        if (c == null) {
            box.label("$code is not in your courses any more.", Type.BODY, Ui.DIM, 8)
            return
        }
        val st = State(this)
        val colour = Timetable.colours(this, all.map { it.code }.toSet())[c.code] ?: Ui.CYAN
        val ov = try { Checker.overview(this) } catch (_: Exception) { Checker.Overview(emptyList(), emptyList()) }
        countdownTick = null
        box.addView(top(c, colour, Groups.learnedPerCourse(this, st)[c.code.uppercase()] ?: emptyList(), ov),
            LinearLayout.LayoutParams(MATCH, WRAP).apply { topMargin = dp(8) })

        fun section(t: String) = box.addView(sectionLabel(t).apply { setPadding(0, dp(24), 0, dp(8)) })
        // [said]: what a screen reader hears, one sentence; [go] null = a row to read, not to tap
        fun navRow(title: String, sub: String, said: String = "$title. $sub", full: Boolean = false, go: (() -> Unit)?) {
            box.addView(LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                minimumHeight = dp(Ui.touch(48))
                setPadding(0, dp(10), 0, dp(10))
                contentDescription = said
                isFocusable = true
                if (go != null) {
                    pressRipple(Radius.SM)
                    setOnClickListener { go() }
                }
                addView(LinearLayout(this@CoursesActivity).apply {
                    orientation = LinearLayout.VERTICAL
                    addView(tv(title, Type.BODY_L, Ui.TEXT, true))
                    if (sub.isNotEmpty()) addView(tv(sub, Type.CAPTION, Ui.DIM).apply { setPadding(0, dp(2), 0, 0); if (!full) maxLines = 2 })
                }, LinearLayout.LayoutParams(0, WRAP, 1f))
                if (go != null) addView(chevron(), LinearLayout.LayoutParams(dp(24), dp(24)))
            }, LinearLayout.LayoutParams(MATCH, WRAP))
            box.addView(divider(), LinearLayout.LayoutParams(MATCH, dp(1)))
        }

        // next class: a highlighted card right under the course, with a countdown that updates each minute (R3, B3),
        // and Join when it has a meeting link (the same rule as Home)
        ov.classes.firstOrNull { it.code.equals(c.code, true) }?.let { n ->
            // the same rule as the class rows above and Home: trusted data only, never "a link was found"
            val venue = Timetable.venueAt(this, c.code, n.start)
            val online = venue == "Online"
            val nc = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(16), dp(14), dp(16), dp(14))
                background = roundBg(Ui.BAR, Ui.BORDER, this@CoursesActivity, Radius.MD)
                elevation = dp(1).toFloat()
            }
            val kicker = tv("Next class", Type.LABEL, Ui.CYAN, true).apply { if (Build.VERSION.SDK_INT >= 28) isAccessibilityHeading = true }
            nc.addView(kicker)
            nc.addView(tv(dayLabel(n.start) + ", " + hhmm(n.start) + "–" + hhmm(n.end) + (if (venue.isNotEmpty() && !online) " · $venue" else ""),
                Type.BODY_L, Ui.TEXT, true).apply { setPadding(0, dp(2), 0, 0) })
            if (online) nc.addView(iconText(R.drawable.ic_laptop, venue, Type.BODY, Ui.CYAN, true).apply { setPadding(0, dp(4), 0, 0) })
            val pill = tv("", Type.TITLE, Ui.TEXT, true).apply {
                accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_NONE
            }
            nc.addView(pill, LinearLayout.LayoutParams(WRAP, WRAP).apply { topMargin = dp(6) })
            val (bar, showProgress) = progressTrack()
            nc.addView(bar, LinearLayout.LayoutParams(MATCH, dp(4)).apply { topMargin = dp(12) })
            fun tick() {
                val now = System.currentTimeMillis() / 1000
                val live = now >= n.start
                pill.text = nextClassCountdown(n.start, n.end, now)
                bar.visibility = if (live) View.VISIBLE else View.GONE
                if (live) showProgress(((now - n.start).toFloat() / (n.end - n.start).coerceAtLeast(1)).coerceIn(0f, 1f))
                kicker.text = if (live) "Happening now" else "Next class"
                nc.contentDescription = "${kicker.text}, ${dayLabel(n.start)}, ${hhmm(n.start)} to ${hhmm(n.end)}" +
                    (if (venue.isNotEmpty()) ", $venue" else "") + ". ${pill.text}"
            }
            tick()
            countdownTick = { if (System.currentTimeMillis() / 1000 >= n.end) render() else tick() }
            if (n.link.isNotEmpty() && (online || venue.isEmpty())) nc.addView(button("Join class", Emphasis.PRIMARY, Ui.SIGNAL) { open(n.link); AttendanceMark.joined(this, n) },
                LinearLayout.LayoutParams(MATCH, WRAP).apply { topMargin = dp(12) })
            box.addView(nc, LinearLayout.LayoutParams(MATCH, WRAP).apply { topMargin = dp(12) })
        }

        navRow("Class settings", "Room, time, Occ, reminders, attendance, meeting link, short name and colour") {
            startActivity(ClassSettingsActivity.intent(this, c.code))
        }

        // this course's work: late but still open, what is due (each opening the same sheet as on Home), handed in
        section("Due")
        val now = System.currentTimeMillis() / 1000
        fun row(name: String, parts: List<String>, go: (() -> Unit)?) {
            val words = parts.filter { it.isNotEmpty() }
            navRow(name, words.joinToString(" · "), said = (listOf(name) + words).joinToString(", "), full = true, go = go)
        }
        fun openTask(url: String): (() -> Unit)? = if (url.isEmpty()) null else ({ open(url) })
        val late = st.j.optJSONArray("overdue")?.objs().orEmpty().filter {
            val course = it.optJSONObject("course")
            isOf(c, course?.optLong("id") ?: 0L, course?.str("shortname")) && Work.stillOpen(this, it.optLong("id"), now) &&
                !Checker.isHiddenDeadline(this, it)
        }
        for (e in late) {
            val id = e.optLong("id")
            row(unesc(e.str("name")).ifEmpty { "Deadline" }, listOf(Work.note(this, id, e.optLong("instance"), true, now)), openTask(e.str("url")))
        }
        val due = ov.due.filter { isOf(c, it.courseId, it.course) }
        for (d in due.take(10)) {
            row(d.name, listOf("Due in " + relShort(d.ts - now), dayLabel(d.ts) + ", " + hhmm(d.ts), Work.note(this, d.eventId, if (d.mod == "assign") d.instance else 0L, false, now))) {
                showDueSheet(d) { render() }
            }
        }
        // handed-in work leaves Spectrum's list: shown until a week after it was due
        val above = late.map { it.optLong("id") }.toSet() + due.map { it.eventId }
        val handedIn = Work.records(this).filter {
            it.str("state") in setOf("submitted", "attempted") && isOf(c, it.optLong("courseid"), it.str("course")) &&
                it.optLong("id") !in above && it.optLong("due") > now - 7 * 86400
        }.sortedBy { it.optLong("due") }
        for (r in handedIn) row(r.str("name"), listOf(Work.note(this, r.optLong("id"), 0L, false, now)), openTask(r.str("url")))
        if (late.isEmpty() && due.isEmpty() && handedIn.isEmpty()) {
            box.addView(tv("Nothing due for ${c.code} in what the app has synced.", Type.BODY, Ui.DIM))
        }

        // read from what the last check saved: this screen never asks Spectrum
        Marks.shown(this, c.id)?.let { marks ->
            section("Marks")
            box.addView(tv("as of " + Work.stamp(marks.optLong("asOf")), Type.CAPTION, Ui.DIM))
            if (!marks.optBoolean("open")) {
                box.addView(tv("Not available", Type.BODY, Ui.DIM).apply { setPadding(0, dp(6), 0, 0) })
                return@let
            }
            val items = marks.optJSONArray("items")?.objs().orEmpty()
            if (items.isEmpty()) box.addView(tv("No items in Spectrum's gradebook yet.", Type.BODY, Ui.DIM).apply { setPadding(0, dp(6), 0, 0) })
            for (item in items) {
                val name = item.str("name").ifEmpty {
                    when (item.str("type")) { "course" -> "Course total"; "category" -> "Category total"; else -> "Item" }
                }
                val mark = item.str("mark")
                val max = item.optDouble("max", 0.0)
                val words = when {
                    mark.isEmpty() -> "No mark shown yet"
                    // a scale's word has no "out of"
                    max > 0 && mark.replace(",", "").toDoubleOrNull() != null -> "$mark out of " + java.math.BigDecimal.valueOf(max).stripTrailingZeros().toPlainString()
                    else -> mark
                }
                val feedback = Assignments.plainText(item.str("feedback"))
                // said in words too: the arrow alone does not say there is something to read
                navRow(name, if (feedback.isEmpty()) words else "$words · Feedback",
                    said = "$name, $words" + (if (feedback.isEmpty()) "" else ", tap for feedback"), full = true,
                    go = if (feedback.isEmpty()) null else ({
                        this.appDialog().setTitle(name).setMessage(feedback).setPositiveButton("Close", null).show()
                        Unit
                    }))
            }
        }

        section("Materials and notifications")
        if (c.id > 0L) {
            navRow("Materials", "Files, folders and links, by Spectrum page") {
                startActivity(Intent(this, MaterialsActivity::class.java)
                    .putExtra(MaterialsActivity.EXTRA_ID, c.id)
                    .putExtra(MaterialsActivity.EXTRA_CODE, c.code + Timetable.classTitle(c.code, c.name, "").let { if (it.isNotEmpty()) ", " + titleCase(it) else "" }))
            }
            navRow("Notification pages", Sections.summary(this, c.id, st)) {
                startActivity(Intent(this, SectionsActivity::class.java)
                    .putExtra(SectionsActivity.EXTRA_ID, c.id)
                    .putExtra(SectionsActivity.EXTRA_NAME, c.code + Timetable.classTitle(c.code, c.name, "").let { if (it.isNotEmpty()) " · " + titleCase(it) else "" }))
            }
        }
        if (c.url.isNotEmpty()) navRow("Open on Spectrum", "The course's own page") { open(c.url) }
    }

    /** Courses whose Occ you said looks right despite Spectrum's extra times ("CODE|occ"). */
    private fun occOk(): Set<String> = getSharedPreferences("courses", MODE_PRIVATE).getStringSet("occOk", emptySet())!!
    private fun occOkAdd(k: String) = getSharedPreferences("courses", MODE_PRIVATE).edit().putStringSet("occOk", occOk() + k).apply()

    /** Rebuilds timetable entries for every course with a set Occ. */
    private fun refreshClasses() {
        val p = Prefs(this)
        val rebuilt = ArrayList<String>()
        val failed = ArrayList<String>()
        val occRe = Regex("(\\w+):occ([0-9]+[a-z]?)", RegexOption.IGNORE_CASE)
        for (m in occRe.findAll(p.myGroups)) {
            val code = m.groupValues[1].uppercase()
            val occ = m.groupValues[2]
            if (Timetable.autoSetup(this, code, occ)) rebuilt.add("$code occ$occ") else failed.add(code)
        }
        val msg = when {
            rebuilt.isEmpty() -> "Nothing to refresh — no course has an Occ set."
            failed.isEmpty() -> "Timetable updated: " + rebuilt.joinToString(", ") + "."
            else -> "Updated " + rebuilt.joinToString(", ") + ". Not in the UM list (learned from Spectrum instead): " + failed.joinToString(", ") + "."
        }
        Toast.makeText(this, msg, Toast.LENGTH_LONG).show()
    }

    /** Every course, one row each: code + full name on the left, short-form field on the right. One Save writes all. */
    private fun batchShorts(list: List<Courses.Course>) {
        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(24), dp(10), dp(24), 0) }
        val fields = LinkedHashMap<String, EditText>()
        for (c in list) {
            val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
            val left = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
            left.addView(tv(c.code, Type.BODY, Ui.TEXT, true))
            // the name without the code in front ("GIG1003 BASIC …" repeated the code and cut the name off)
            val name = titleCase(Timetable.classTitle(c.code, c.name, ""))
            if (name.isNotEmpty()) {
                left.addView(tv(name, Type.CAPTION, Ui.DIM).apply { maxLines = 2; ellipsize = android.text.TextUtils.TruncateAt.END })
            }
            row.addView(left, LinearLayout.LayoutParams(0, WRAP, 1f).apply { rightMargin = dp(8) })
            val f = editText().apply {
                setText(Shorts.get(this@CoursesActivity, c.code))
                hint = "short name"
                textSize = Type.BODY * Ui.fontScale
                setSingleLine()
                minWidth = dp(90)
            }
            fields[c.code] = f
            row.addView(f, LinearLayout.LayoutParams(dp(120), WRAP))
            col.addView(row, LinearLayout.LayoutParams(MATCH, WRAP).apply { topMargin = dp(8) })
        }
        val scroll = android.widget.ScrollView(this).apply { addView(col) }
        scroll.layoutParams = LinearLayout.LayoutParams(
            MATCH,
            (resources.displayMetrics.heightPixels * 0.5).toInt().coerceAtLeast(dp(180)),
        )
        this.appDialog()
            .setTitle("Short names")
            .setMessage("Blank = code only.")
            .setView(scroll)
            .setPositiveButton("Save all") { _, _ ->
                var n = 0
                for ((code, f) in fields) {
                    val v = f.text.toString().trim()
                    if (v != Shorts.get(this, code)) { Shorts.set(this, code, v); n++ }
                }
                Toast.makeText(this, "Saved $n short name" + (if (n == 1) "" else "s") + ".", Toast.LENGTH_SHORT).show()
                render()
            }
            .setNegativeButton("Cancel", null)
            .show()
    }
}

/** Spectrum sends course names in capitals; show them in title case (roman numerals and short codes stay). */
fun titleCase(t: String): String {
    if (t != t.uppercase()) return t
    val small = setOf("and", "of", "the", "in", "for", "to", "a", "an", "on", "with", "dan", "di")
    return t.split(" ").mapIndexed { i, w ->
        when {
            w.matches(Regex("[IVX]+")) || w.any { it.isDigit() } -> w
            i > 0 && w.lowercase() in small -> w.lowercase()
            else -> w.lowercase().replaceFirstChar { it.uppercase() }
        }
    }.joinToString(" ")
}
