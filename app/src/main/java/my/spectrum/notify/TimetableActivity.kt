package my.spectrum.notify

import android.app.Activity
import android.content.Intent
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import java.time.LocalDate

/**
 * Weekly timetable. Day view = the chosen weekday on Home's rail ([DayTimeline]); Week view = a scrollable time grid.
 * One colour per course; the lecture / tutorial / lab tag is text only, so colour always means "which course".
 */
class TimetableActivity : BaseActivity() {
    companion object {
        private const val MATCH = ViewGroup.LayoutParams.MATCH_PARENT
        private const val WRAP = ViewGroup.LayoutParams.WRAP_CONTENT
        /** A slot key: open on that class's day with its popup showing (from the course page). */
        const val EXTRA_SLOT = "slot"
    }

    private lateinit var box: LinearLayout
    private var mode = 0                                   // 0 = Day, 1 = Week
    private var day = LocalDate.now(zone()).dayOfWeek.value // 1 = Mon .. 7 = Sun
    private var slots: List<Slot> = emptyList()
    private var colours: Map<String, Int> = emptyMap()
    private var zoom = 1.0f

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        box = screen("Timetable", navTo = TimetableActivity::class.java, onRefresh = {}, actionIcon = R.drawable.ic_add, actionDesc = "Add a class or an event", onAction = { showAddChoice() })
    }

    override fun onResume() {
        super.onResume()
        recreateIfLookChanged()
        resumed = true
        render()
        redrawWhenChanged(::stateSig) { render() }
        LocalDate.now(zone()).let { PhoneCalendar.refresh(this, it, it, force = true) { render() } }
        intent.getStringExtra(EXTRA_SLOT)?.let { k ->
            intent.removeExtra(EXTRA_SLOT)   // once: coming back must not reopen it
            slots.firstOrNull { it.key == k }?.let { s -> mode = 0; day = s.day; render(); slotDetail(s) }
        }
    }


    /** The data, and which of today's classes have ended or started: the page is rebuilt only when one of these moves. */
    private fun stateSig(): String {
        val now = DayTimeline.minutesNow()
        val phases = Timetable.on(Timetable.all(this), LocalDate.now(zone())).joinToString("") { if (it.end <= now) "2" else if (it.start <= now) "1" else "0" }
        // the Day view and the month's day list show them; the Week grid would lose its sideways scroll
        return dataSig() + if (mode != 1) phases else ""
    }

    /** Moves the now line in place between redraws. */
    private var moveNow: (() -> Unit)? = null
    private val minute = android.os.Handler(android.os.Looper.getMainLooper())
    private val tick: Runnable = object : Runnable {
        override fun run() {
            moveNow?.invoke()
            minute.postDelayed(this, 60_000L - System.currentTimeMillis() % 60_000L + 200)
        }
    }

    private var resumed = false

    override fun onPause() {
        super.onPause()
        resumed = false
        minute.removeCallbacks(tick)
    }

    private fun openEdit(s: Slot?, presetDay: Int = 0) {
        startActivity(
            if (s != null) ClassSettingsActivity.intent(this, s.course, s.kind, s.key)
            else Intent(this, TimetableEditActivity::class.java).apply { if (presetDay != 0) putExtra(TimetableEditActivity.EXTRA_DAY, presetDay) },
        )
    }

    // ------------------------------------------------------------ render
    private fun today(): LocalDate = LocalDate.now(zone())

    private fun render() {
        draw()
        markDrawn()
        // a late redraw (the phone calendar loading) must not restart the minute tick on a screen you have left
        minute.removeCallbacks(tick)
        if (resumed) tick.run()
    }

    private fun draw() {
        slots = Timetable.all(this)
        colours = Timetable.colours(this, slots.map { it.course }.toSet())
        box.removeAllViews()
        moveNow = null
        // Day and Week show this week: after a far month replaced the phone-calendar snapshot, load it again (fresh: no-op)
        if (mode != 2) PhoneCalendar.refresh(this, today(), today().plusDays(6)) { render() }

        if (slots.isEmpty() && Events.all(this).isEmpty() && LocalDate.now(zone()).let { PhoneCalendar.cached(this, it.minusDays(62), it.plusDays(120)) }.isEmpty()) {
            renderEmpty()
            return
        }

        box.segmented(listOf("Day", "Week", "Month"), mode) { mode = it; render() }.tag = "guide:ttViews"
        when (mode) {
            0 -> renderDay()
            1 -> renderWeek()
            else -> MonthGridView.render(this, box, onClass = { s, date -> slotDetail(s, date) }) { render() }
        }
        if (mode != 2) renderLegend()
        // shortcut to Settings → Online or in person, with how many courses are in person now (a setting, so it sits last)
        val nIn = Courses.all(this).count { Timetable.inPerson(this, it.code) }
        box.addView(iconText(
            if (nIn > 0) R.drawable.ic_place else R.drawable.ic_laptop,
            if (nIn > 0) "$nIn course" + (if (nIn > 1) "s" else "") + " in person" else "Classes online or in person",
            Type.LABEL, Ui.CYAN, true, trailing = R.drawable.ic_chevron_right,
        ).apply {
            minHeight = dp(Ui.touch(48))
            isClickable = true
            background = rippleBg(Ui.BG, Ui.BG, this@TimetableActivity, Radius.SM)
            contentDescription = "Set which classes are online or in person"
            setOnClickListener {
                startActivity(android.content.Intent(this@TimetableActivity, SettingsActivity::class.java)
                    .putExtra(SettingsActivity.EXTRA_OPEN, "inperson"))
            }
        }, LinearLayout.LayoutParams(WRAP, WRAP).apply { topMargin = dp(12) })
    }

    private fun renderEmpty() {
        val loggedIn = Prefs(this).loggedIn
        box.label("No classes yet", Type.HEADLINE, Ui.TEXT, 24).bold()
        box.label(
            if (loggedIn) "Your timetable fills in by itself from the classes Spectrum lists for you. " +
                "It usually appears after the next check. You can also add your own classes."
            else "Log in first, then your timetable fills in from Spectrum. You can also add your own classes without logging in.",
            Type.BODY, Ui.DIM, 8,
        )
        if (loggedIn) {
            box.btn("Check Spectrum now") {
                checkNow()
            }
        } else {
            box.btn("Log in") { startActivity(Intent(this, LoginWebActivity::class.java)) }
        }
        box.btn("Add a class") { openEdit(null) }
    }

    // ------------------------------------------------------------ day view
    private fun renderDay() {
        val today = LocalDate.now(zone()).dayOfWeek.value
        box.chips(Timetable.DAYS, setOf(day - 1), false, names = Timetable.DAY_FULL) { day = it.first() + 1; render() }

        val date = Timetable.thisWeek(day)
        val list = Timetable.on(slots, date)
        val heading = (if (day == today) "Today" else Timetable.DAY_FULL[day - 1]) + " ${date.dayOfMonth} ${shortMonth(date)}" +
            if (list.isEmpty()) "" else " · ${list.size} class" + (if (list.size == 1) "" else "es")
        box.addView(sectionLabel(heading), LinearLayout.LayoutParams(MATCH, WRAP).apply { topMargin = dp(16); bottomMargin = dp(8) })

        // your own events and Oli's reminders for this date sit on the same rail
        val events = (Events.all(this) + PhoneCalendar.cached(this, date, date)).filter { it.occursOn(date) }.sortedWith(compareBy({ !it.allDay }, { it.startTime }))
        if (list.isEmpty() && events.isEmpty()) box.label("Nothing scheduled on ${Timetable.DAY_FULL[day - 1]}.", Type.BODY, Ui.DIM, 0)
        val day0 = DayTimeline.build(this, date, list, events,
            onEvent = { e -> EventsUi.open(this, e, { render() }) }, onClass = null, classBody = ::classBody)
        box.addView(day0, LinearLayout.LayoutParams(MATCH, WRAP))
        // the now line's words follow the minute; its place changes with a redraw
        if (day == today) moveNow = { (day0.findViewWithTag<View>("nowLine")?.parent as? LinearLayout)?.let {
            (it.getChildAt(0) as TextView).text = "${Timetable.fmtMin(DayTimeline.minutesNow())} now"
        } }
        if (list.isEmpty()) box.btn("Add a class on ${Timetable.DAYS[day - 1]}") { openEdit(null, day) }
    }

    /** All-day events under the week grid, as rows of the rail: tap one to edit it. */
    private fun addEventRows(events: List<Events.Event>) {
        if (events.isEmpty()) return
        box.addView(sectionLabel(if (events.all { it.phone != null }) "From your calendar" else "Your events"),
            LinearLayout.LayoutParams(MATCH, WRAP).apply { topMargin = dp(20); bottomMargin = dp(4) })
        for (e in events) {
            val body = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(0, dp(8), 0, dp(10))
                addView(tv(e.title, Type.BODY, Ui.TEXT, true))
                val remind = e.reminders.firstOrNull { it > 0 }?.let { "reminder ${Events.remindLabel(it)} before" }.orEmpty()
                if (remind.isNotEmpty()) addView(tv(remind, Type.CAPTION, Ui.DIM))
            }
            box.addView(stopRow("All day", Mark.EVENT, body, e.tint()).apply {
                minimumHeight = dp(Ui.touch(48))
                isClickable = true; isFocusable = true
                pressRipple(Radius.SM)
                contentDescription = "All day, ${e.title}. Tap to open"
                setOnClickListener { EventsUi.open(this@TimetableActivity, e, { render() }) }
            }, LinearLayout.LayoutParams(MATCH, WRAP))
        }
    }

    /** One class of the Day view: everything about it, and its buttons. */
    private fun classBody(s: Slot, mark: Mark): View {
        val date = Timetable.shownDate(s)   // the day shown
        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            isClickable = true
            // the same class popup as Week and Month (Q4); Edit class is one more tap from there
            setOnClickListener { slotDetail(s, date) }
        }
        val dim = mark == Mark.DONE
        col.addView(courseTag(Shorts.display(this, s.course), colours[s.course] ?: Ui.CYAN), LinearLayout.LayoutParams(WRAP, WRAP))
        if (mark == Mark.NEXT) col.addView(tv(if (DayTimeline.minutesNow() >= s.start) "Happening now" else "Next", Type.LABEL, Ui.YELLOW, true)
            .apply { setPadding(0, dp(6), 0, 0) })
        // the course's name first, then type, end time, length and room, as the month list says it
        val name = DayTimeline.courseName(s.course, Courses.all(this).firstOrNull { it.code.equals(s.course, true) }?.name?.takeIf { it.isNotEmpty() }
            ?: Catalog.find(this, s.course)?.name ?: s.title)
        val named = name.isNotEmpty() && !name.equals(s.course, true) && !name.equals(s.kind.label, true)
        if (named) col.addView(tv(name, Type.BODY, if (dim) Ui.DIM else Ui.TEXT).apply {
            maxLines = 2; ellipsize = android.text.TextUtils.TruncateAt.END; setPadding(0, dp(3), 0, 0)
        })
        // location: your override first, else the meeting link (Online) or the room (a class of your own keeps it in its note)
        val userLoc = Timetable.locationOf(this, s.course)
        val autoMeeting = meetingOf(s, date)
        val place = DayTimeline.placeOf(this, s, date)
        val ownLink = place == "Online" && userLoc.startsWith("online:") && Timetable.meetingLinkOf(this, s.course, preferLecOf(s)).isNotEmpty()
        val facts = listOf(if (s.kind != SlotKind.CLASS) s.kind.label else "", "to ${Timetable.fmtMin(s.end)}", DayLine.length(s.end - s.start),
            place, if (ownLink) "your link" else "").filter { it.isNotEmpty() }.joinToString(" · ")
        col.addView(tv(facts, Type.BODY, if (dim) Ui.DIM else Ui.TEXT).apply { setPadding(0, dp(3), 0, 0) })
        val fromUm = s.grp.startsWith("cat-")
        // what your own entry or Spectrum's note adds beyond the lines above
        val extra = listOf(if (s.manual) s.title else "", if (fromUm) "" else s.note).filter { e ->
            e.isNotEmpty() && listOf(name, place, s.kind.label, s.course).none { e.equals(it, true) }
        }
        val oneOff = if (s.date != null) "This week only" else ""
        val source = when { fromUm -> "UM timetable"; s.manual -> "Added by you"; else -> "From Spectrum" }
        val about = (listOf(oneOff) + extra + source).filter { it.isNotEmpty() }.joinToString(" · ")
        col.addView(tv(about, Type.CAPTION, Ui.DIM).apply { setPadding(0, dp(2), 0, 0) })
        val status = if (mark == Mark.NEXT) (if (DayTimeline.minutesNow() >= s.start) "Happening now. " else "Next. ")
            else if (dim) "Ended. " else ""
        col.contentDescription = status + "${Shorts.display(this, s.course)}" + (if (named) ", $name" else "") +
            ", ${Timetable.fmtMin(s.start)} to ${Timetable.fmtMin(s.end)}" + (if (s.kind != SlotKind.CLASS) ", ${s.kind.label}" else "") +
            (if (place.isNotEmpty()) ", $place" else "") + ". $about. Tap for details"
        // attendance: auto-filled from the course's Spectrum attendance page, a link chooser when nothing is known
        val auto = Links.attendanceUrl(this, courseIdOf(s.course), preferLecOf(s))
        val user = Timetable.attFor(this, s.course, preferLecOf(s))
        val link = user.ifEmpty { auto }
        val att = FlowRow(this, dp(8))

        fun openBtn(label: String, url: String, filled: Boolean, then: () -> Unit = {}): TextView =
            button(label, if (filled) Emphasis.PRIMARY else Emphasis.SECONDARY) {
                try { startActivity(android.content.Intent(android.content.Intent.ACTION_VIEW, android.net.Uri.parse(url))) }
                catch (_: Exception) { Toast.makeText(this@TimetableActivity, "Cannot open link", Toast.LENGTH_SHORT).show() }
                then()
            }
        val kind = classKind(s)
        val pick = { AttendancePicker.open(this, s.course, courseIdOf(s.course), if (AttendancePicker.hasBothKinds(this, s.course)) kind else "") { render() } }
        // one filled button on a page: the running or next class's
        val main = mark == Mark.NEXT
        val meeting = autoMeeting
        // the pencil in Attendance's frame chooses which attendance page this class uses (the app's guess can be
        // wrong); holding Attendance does the same
        if (link.isNotEmpty() && !Timetable.attByLecturer(this, s.course)) {
            val open = openBtn("Attendance", link, main).apply {
                setOnClickListener { attendance(s, date, link) }
                setOnLongClickListener { pick(); true }
                contentDescription = "Attendance. Hold to choose the attendance page"
            }
            att.addView(withPencil(open, if (main) Emphasis.PRIMARY else Emphasis.SECONDARY, Ui.CYAN, "Choose the attendance page for ${s.course}") { pick() }
                .apply { getChildAt(childCount - 1).tag = "guide:attPencil" })
        }
        if (meeting.isNotEmpty()) att.addView(openBtn("Join class", meeting, main && link.isEmpty()) {
            AttendanceMark.joined(this, s.course, date, s.start, s.end)
        })
        // one quiet row for what is still missing: a place, and an attendance page (not for a class that has ended)
        fun quiet(icon: Int, words: String, said: String, tap: () -> Unit) = iconText(icon, words, Type.LABEL, Ui.CYAN, true).apply {
            minHeight = dp(Ui.touch(48)); minWidth = dp(Ui.touch(48)); gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(4), 0, dp(8), 0)
            isClickable = true; isFocusable = true
            pressRipple(Radius.SM)
            contentDescription = said
            setOnClickListener { tap() }
        }
        if (place.isEmpty()) att.addView(quiet(R.drawable.ic_place, "Set location", "Set location for ${s.course}") { editLocation(s, autoMeeting, date) })
        // the chooser lists the attendance pages found and has "Paste a link"
        if (link.isEmpty() && !dim) att.addView(quiet(R.drawable.lk_link, "Paste link", "Choose or paste an attendance link for ${s.course}") { pick() })
        col.addView(att, LinearLayout.LayoutParams(MATCH, WRAP).apply { topMargin = dp(8) })
        return col
    }

    private fun courseIdOf(courseCode: String): Long =
        Courses.all(this).firstOrNull { it.code.equals(courseCode, true) }?.id ?: 0L

    /** The room editor for this slot's class on [date]; once saved, [close] the popup so the undo bar shows. */
    private fun changeRoom(s: Slot, date: LocalDate, close: () -> Unit) {
        val ts = date.atTime(s.start / 60, s.start % 60).atZone(zone()).toEpochSecond()
        editRoom(s.course, ts, s) { close(); render() }
    }

    /** Location editor: Online (auto meeting link if found, else paste), or on to the room editor. */
    private fun editLocation(s: Slot, autoMeeting: String, date: LocalDate, close: () -> Unit = {}, after: () -> Unit = {}) {
        val course = s.course
        val names = listOf("Online class", "Physical room", "Clear")
        val current = Timetable.locationOf(this, course)
        val initial = when {
            current.startsWith("online:") -> 0
            current.startsWith("room:") -> 1
            else -> 2
        }
        val mode = intArrayOf(if (current.isEmpty()) 0 else initial)
        val linkField = editText().apply {
            hint = "Meeting link (https://…)"
            // the link this class uses now: yours (lecture / tutorial, else the course's), else the one found
            setText(Timetable.meetingLinkOf(this@TimetableActivity, course, preferLecOf(s)).ifEmpty { autoMeeting })
            setTextIsSelectable(true)
        }
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(24), dp(8), dp(24), 0) }
        box.label(
            "Online: the app looks for this course's meeting link automatically" +
                (if (autoMeeting.isNotEmpty()) " (one was found)" else " (none found — paste the link yourself)") + ". " +
                "Physical room: change it for this class or for every week.",
            Type.LABEL, Ui.DIM, 0,
        )
        box.addView(linkField)
        fun refresh() {
            linkField.visibility = if (mode[0] == 0) android.view.View.VISIBLE else android.view.View.GONE
        }
        refresh()
        this.appDialog()
            .setTitle("Location — $course")
            .setView(box)
            .setSingleChoiceItems(names.toTypedArray(), if (current.isEmpty()) 0 else initial) { d, which ->
                if (which == 1) { d.dismiss(); changeRoom(s, date, close) } else { mode[0] = which; refresh() }
            }
            .setPositiveButton("Save") { _, _ ->
                when (mode[0]) {
                    0 -> {
                        val link = linkField.text.toString().trim()
                        if (link.isEmpty() && autoMeeting.isEmpty()) {
                            Toast.makeText(this, "No meeting link found — paste one, or choose Physical room.", Toast.LENGTH_LONG).show()
                            return@setPositiveButton
                        }
                        // the Join buttons read the meeting-link override: a pasted link must land there,
                        // and keeping the found link means "follow whatever Spectrum posts next"
                        val pinned = Timetable.meetingLinkOf(this, course, preferLecOf(s)).isNotEmpty()
                        Timetable.setMeetingLink(this, course, if (link.isEmpty() || (link == autoMeeting && !pinned)) "" else link, mlinkKind(s))
                        Timetable.setLocation(this, course, "online:")
                    }
                    1 -> { changeRoom(s, date, close); return@setPositiveButton }
                    else -> Timetable.setLocation(this, course, "")
                }
                Timetable.changed(this)
                render()
                after()
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    // shared with the course page: in Timetable
    private fun choiceOf(s: Slot) = Timetable.choiceOf(this, s)
    private fun umOnline(s: Slot) = Timetable.umOnline(this, s)

    // ------------------------------------------------------------ week view
    private fun renderWeek() {
        box.addView(zoomBar(), LinearLayout.LayoutParams(MATCH, WRAP).apply { topMargin = dp(10) })
        val grid = weekGrid()
        attachPinch(grid)
        box.addView(grid, LinearLayout.LayoutParams(MATCH, WRAP).apply { topMargin = dp(14) })
        // all-day events have no time to place in the grid: listed under it
        val allDay = (Events.all(this) + PhoneCalendar.cached(this, today(), today().plusDays(6))).filter { it.allDay && (1..7).any { d -> it.occursOn(Timetable.thisWeek(d)) } }
        addEventRows(allDay)
    }

    /** +/- buttons next to a zoom % label; persisted for the session. */
    private fun zoomBar(): View {
        val row = LinearLayout(this).apply { gravity = Gravity.END }
        fun btn(t: String): TextView = TextView(this).apply {
            text = t; textSize = Type.TITLE * Ui.fontScale; setTextColor(Ui.CYAN)
            setTypeface(typeface, Typeface.BOLD); gravity = Gravity.CENTER
            minHeight = dp(Ui.touch(48)); minWidth = dp(Ui.touch(48))
            background = rippleBg(Ui.BAR, Ui.BORDER, this@TimetableActivity, Radius.PILL)
        }
        val minus = btn("−")
        minus.contentDescription = "Zoom out"
        minus.setOnClickListener { zoom = (zoom - 0.15f).coerceAtLeast(0.7f); render() }
        val label = tv("${(zoom * 100).toInt()}%", Type.CAPTION, Ui.DIM, true)
        label.gravity = Gravity.CENTER; label.minWidth = dp(48)
        val plus = btn("+")
        plus.contentDescription = "Zoom in"
        plus.setOnClickListener { zoom = (zoom + 0.15f).coerceAtMost(2f); render() }
        row.addView(minus); row.addView(label); row.addView(plus)
        return row
    }

    /** Pinch to zoom: adjusts [zoom] and re-renders on release. */
    private fun attachPinch(v: View) {
        val scale = android.view.ScaleGestureDetector(this, object : android.view.ScaleGestureDetector.SimpleOnScaleGestureListener() {
            override fun onScale(det: android.view.ScaleGestureDetector): Boolean {
                zoom = (zoom * det.scaleFactor).coerceIn(0.7f, 2f)
                return true
            }
            override fun onScaleEnd(det: android.view.ScaleGestureDetector) { render() }
        })
        v.setOnTouchListener { _, ev -> scale.onTouchEvent(ev); false }
    }

    private fun weekGrid(): View {
        val hourH = (dp(56) * zoom).toInt()
        val headH = dp(30)
        // the hour column fits its widest label at the current text size, on one line ("08:0" over "0" at large text, B5)
        val hourPaint = tv("", Type.CAPTION, Ui.DIM).paint
        val gutterW = maxOf(dp(44), (hourPaint.measureText("00:00") + dp(10)).toInt())
        val today = LocalDate.now(zone()).dayOfWeek.value
        // your events and Oli's reminders sit in the grid beside the classes (timed ones); all-day ones are listed below it
        val allEvents = Events.all(this) + PhoneCalendar.cached(this, today(), today().plusDays(6))
        val eventsOn = (1..7).associateWith { d -> allEvents.filter { it.occursOn(Timetable.thisWeek(d)) } }
        val timedEvents = eventsOn.values.flatten().filter { !it.allDay }
        val minH = minOf(8, listOf(slots.minOfOrNull { it.start }, timedEvents.minOfOrNull { it.startTime }).filterNotNull().minOrNull()?.div(60) ?: 8)
        val maxH = maxOf(17, ((listOf(slots.maxOfOrNull { it.end }, timedEvents.maxOfOrNull { it.endTime }).filterNotNull().maxOrNull() ?: 0) + 59) / 60)
        val totalH = headH + (maxH - minH) * hourH + dp(10)
        // Mon–Fri always; Saturday and Sunday only when they have a class or an event this week
        val byDay = (1..7).associateWith { d ->
            (Timetable.on(slots, Timetable.thisWeek(d)).map { WeekItem(it.start, it.end, it, null) } +
                eventsOn[d]!!.filter { !it.allDay }.map { WeekItem(it.startTime, it.endTime, null, it) }).sortedBy { it.start }
        }
        val days = (1..7).filter { it <= 5 || byDay[it]!!.isNotEmpty() || eventsOn[it]!!.isNotEmpty() }
        // wide enough that a class sharing its column still shows its whole code at the smallest text size (12sp)
        val codePaint = courseTag("", 0).paint.apply { textSize = sp12() }
        val colW = maxOf((dp(104) * zoom).toInt(), days.maxOf { d ->
            lanes(byDay[d]!!) * ((byDay[d]!!.maxOfOrNull { i -> i.slot?.let { codePaint.measureText(it.course) } ?: 0f } ?: 0f).toInt() + dp(29))
        })
        val gridW = days.size * colW

        val gutter = FrameLayout(this)
        val grid = FrameLayout(this)

        // today's column tint
        if (today in days) {
            grid.addView(View(this).apply { setBackgroundColor(Ui.tint(Ui.CYAN, 0x14)) },
                FrameLayout.LayoutParams(colW, totalH - headH).apply { leftMargin = days.indexOf(today) * colW; topMargin = headH })
        }

        for (h in minH..maxH) {
            val y = headH + (h - minH) * hourH
            gutter.addView(tv(String.format(java.util.Locale.ENGLISH, "%02d:00", h), Type.CAPTION, Ui.DIM).apply { maxLines = 1; isSingleLine = true },
                FrameLayout.LayoutParams(gutterW, WRAP).apply { topMargin = y - dp(8) })
            grid.addView(View(this).apply { setBackgroundColor(Ui.BORDER) },
                FrameLayout.LayoutParams(gridW, 1).apply { topMargin = y })
        }
        for ((col, d) in days.withIndex()) {
            grid.addView(tv("${Timetable.DAYS[d - 1]} ${Timetable.thisWeek(d).dayOfMonth}", Type.BODY, if (d == today) Ui.CYAN else Ui.TEXT, d == today).apply {
                gravity = Gravity.CENTER
                maxLines = 1
            }, FrameLayout.LayoutParams(colW, headH).apply { leftMargin = col * colW })
        }

        for ((col, d) in days.withIndex()) {
            val list = byDay[d]!!
            var i = 0
            while (i < list.size) {
                // a cluster = slots that overlap in time; they share the column side by side
                var j = i
                var clusterEnd = list[i].end
                val laneEnds = ArrayList<Int>()
                val placed = ArrayList<Pair<WeekItem, Int>>()
                while (j < list.size && list[j].start < clusterEnd) {
                    val s = list[j]
                    var lane = laneEnds.indexOfFirst { it <= s.start }
                    if (lane < 0) { laneEnds.add(s.end); lane = laneEnds.size - 1 } else laneEnds[lane] = s.end
                    placed.add(Pair(s, lane))
                    clusterEnd = maxOf(clusterEnd, s.end)
                    j++
                }
                val lanes = laneEnds.size
                for ((s, lane) in placed) {
                    val w = colW / lanes
                    val top = headH + (s.start - minH * 60) * hourH / 60
                    val h = maxOf(dp(36), (s.end - s.start) * hourH / 60 - dp(2))
                    grid.addView(s.slot?.let { weekBlock(it, w - dp(4), h) } ?: eventBlock(s.event!!),
                        FrameLayout.LayoutParams(w - dp(4), h).apply { leftMargin = col * colW + lane * w + dp(2); topMargin = top })
                }
                i = j
            }
        }

        if (today in days) {
            val line = View(this).apply {
                setBackgroundColor(Ui.pal.nowLine)
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            }
            val lp = FrameLayout.LayoutParams(colW, dp(3)).apply { leftMargin = days.indexOf(today) * colW }
            grid.addView(line, lp)
            moveNow = {
                val now = DayTimeline.minutesNow()
                lp.topMargin = headH + (now - minH * 60) * hourH / 60
                line.visibility = if (now in minH * 60..maxH * 60) View.VISIBLE else View.GONE
                line.requestLayout()
            }
        }

        val wrap = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        wrap.addView(gutter, LinearLayout.LayoutParams(gutterW, totalH))
        val hs = HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
            addView(grid, FrameLayout.LayoutParams(gridW, totalH))
        }
        // the next day peeks in at the right edge as a hint that the week scrolls; its name is drawn over the sliver (Q2)
        val peek = tv("", Type.BODY, Ui.TEXT).apply {
            gravity = Gravity.CENTER
            setPadding(dp(6), 0, dp(6), 0)
            background = GradientDrawable().apply { setColor(Ui.tint(Ui.BG, 0xE6)); cornerRadius = dp(Radius.SM).toFloat() }
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            visibility = View.GONE
        }
        fun drawPeek() {
            val right = hs.scrollX + hs.width
            val col = right / colW
            val shown = right - col * colW   // how much of that day shows
            peek.visibility = if (hs.width > 0 && col < days.size && shown in dp(4)..(colW - dp(40))) View.VISIBLE else View.GONE
            if (peek.visibility == View.VISIBLE) {
                val d = days[col]
                // only on a new day: setting text asks for a layout on every scroll frame
                if (peek.text.toString() != Timetable.DAYS[d - 1]) {
                    peek.text = Timetable.DAYS[d - 1]
                    peek.setTextColor(if (d == today) Ui.CYAN else Ui.TEXT)
                }
            }
        }
        hs.setOnScrollChangeListener { _, _, _, _, _ -> drawPeek() }
        val gridBox = FrameLayout(this)
        gridBox.addView(hs, FrameLayout.LayoutParams(MATCH, totalH))
        gridBox.addView(peek, FrameLayout.LayoutParams(WRAP, headH, Gravity.TOP or Gravity.END))
        wrap.addView(gridBox, LinearLayout.LayoutParams(0, totalH, 1f))
        hs.post { hs.scrollTo(maxOf(0, days.indexOf(today).coerceAtLeast(0) - 1) * colW, 0); hs.post { drawPeek() } }
        return wrap
    }

    private fun sp12(): Float = android.util.TypedValue.applyDimension(android.util.TypedValue.COMPLEX_UNIT_SP, 12f, resources.displayMetrics)

    /** The most items of one day (sorted by start) that run at the same time, so how many share the column. */
    private fun lanes(list: List<WeekItem>): Int {
        val ends = ArrayList<Int>()
        for (s in list) {
            val free = ends.indexOfFirst { it <= s.start }
            if (free < 0) ends.add(s.end) else ends[free] = s.end
        }
        return maxOf(1, ends.size)
    }

    /** One block of the week grid: a class or an event of yours. */
    private class WeekItem(val start: Int, val end: Int, val slot: Slot?, val event: Events.Event?)

    /** A block of the week grid: a tint of its colour with a spine in it, the shape of a class on the rail. */
    private fun blockBg(c: Int): android.graphics.drawable.Drawable {
        val r = dp(Radius.SM).toFloat()
        val fill = GradientDrawable().apply {
            cornerRadius = r
            setColor(blend(c, Ui.pal.surface, 0x26))
            if (Ui.pal.highContrast) setStroke(outline(), c)
        }
        val spine = GradientDrawable().apply { setColor(c); cornerRadii = floatArrayOf(r, r, 0f, 0f, 0f, 0f, r, r) }
        return android.graphics.drawable.LayerDrawable(arrayOf(fill, spine)).apply {
            setLayerGravity(1, Gravity.START or Gravity.FILL_VERTICAL)
            setLayerWidth(1, dp(4))
        }
    }

    private fun eventBlock(e: Events.Event): View {
        val c = e.tint()
        return LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = blockBg(c)
            setPadding(dp(8), dp(5), dp(4), dp(5))
            isClickable = true
            pressRipple(Radius.SM, c)
            setOnClickListener { EventsUi.open(this@TimetableActivity, e, { render() }) }
            // one line with the time first: a 30-minute event is a short block, a wrapped title was cut off
            addView(tv(EventsUi.fmtMin(e.startTime) + " " + e.title, Type.LABEL, Ui.TEXT, true).apply { maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END })
        }
    }

    private fun weekBlock(s: Slot, width: Int, height: Int): View {
        val c = colours[s.course] ?: Ui.CYAN
        val b = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = blockBg(c)
            setPadding(dp(8), dp(4), dp(4), dp(4))
            isClickable = true
            pressRipple(Radius.SM, c)
            setOnClickListener { slotDetail(s, Timetable.shownDate(s)) }   // tap anywhere: full detail popup
        }
        // line 1: the course tag, then the type in a lighter tone ("WIX1002 TUT"); the short name only fit as "WIX1002 · …"
        val head = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
        val tag = courseTag(s.course, c).apply { maxLines = 1 }
        val type = if (s.kind != SlotKind.CLASS) tv(s.kind.tag, Type.CAPTION, Ui.TEXT).apply { maxLines = 1; setPadding(dp(4), 0, 0, 0) } else null
        // room for the two texts: the block less its own padding and the tag's
        val (showType, shrink) = DayLine.tagFit((width - dp(24)).toFloat(), tag.paint.measureText(s.course),
            type?.let { it.paint.measureText(s.kind.tag) + it.paddingLeft } ?: 0f)
        if (shrink < 1f) tag.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, maxOf(sp12(), tag.textSize * shrink))
        head.addView(tag)
        if (type != null && showType) head.addView(type)
        b.addView(head)
        val line = Timetable.venueOf(this, s)
        // line 2: the venue with its icon, so the week shows where each class is without opening it.
        // Too short for two lines (zoomed out): the course alone; the venue is still read out and in the popup
        if (line.isNotEmpty() && height >= dp((46 * Ui.fontScale).toInt())) {
            b.addView(iconText(Timetable.venueIcon(line), line, Type.LABEL, Ui.TEXT, true).apply {
                maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END
            }, LinearLayout.LayoutParams(MATCH, WRAP).apply { topMargin = dp(2) })
        }
        b.contentDescription = "${Shorts.display(this, s.course)} ${s.kind.label}, ${Timetable.DAY_FULL[s.day - 1]} " +
            "${Timetable.fmtMin(s.start)} to ${Timetable.fmtMin(s.end)}" + (if (line.isNotEmpty()) ", $line" else "") + ". Tap for details."
        return b
    }

    private fun preferLecOf(s: Slot): Boolean? = when (s.kind) {
        SlotKind.LECTURE -> true
        SlotKind.TUTORIAL -> false
        else -> Checker.preferLecOf(s.title)
    }

    /** The meeting link for this exact class, resolved the same way as on the Home screen. */
    private fun meetingOf(s: Slot, date: LocalDate): String = if (Timetable.away(Timetable.venueOf(this, s, date))) "" else Links.linksForCourse(
        this, s.course, courseIdOf(s.course), Links.groupTokens(s.title + " " + s.note),
        preferLecOf(s), s.day, s.start, s.end, online = Timetable.classMode(this, s.key, date) == "online",
    ).first

    /** Which of the course's meeting links this class uses: its lecture or tutorial one when the course has both. */
    private fun mlinkKind(s: Slot): String =
        if (meetingKinds(s.course).size < 2) "" else when (preferLecOf(s)) { true -> "lec"; false -> "tut"; null -> "" }

    /** Attendance: the app's own screen for a Spectrum attendance page, else the browser. */
    private fun attendance(s: Slot, date: LocalDate, url: String) {
        val screen = AttendanceScreen.intent(this, s, date, courseIdOf(s.course), url)
        if (screen != null) startActivity(screen) else openUrl(url)
    }

    /** Everything for one class in a bottom sheet, as on Home. [tapped] = the day tapped; none = the next class not over. */
    private fun slotDetail(s: Slot, tapped: LocalDate? = null) {
        val date = Timetable.classDate(s.day, s.date, s.end, tapped)
        val c = colours[s.course] ?: Ui.CYAN
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        box.addView(courseTag(Shorts.display(this, s.course), c).apply { textSize = Type.TITLE * Ui.fontScale }, LinearLayout.LayoutParams(WRAP, WRAP))
        val whenLine = "${Timetable.DAY_FULL[s.day - 1]} ${date.dayOfMonth} ${shortMonth(date)} · ${Timetable.fmtMin(s.start)} – ${Timetable.fmtMin(s.end)}" +
            if (s.kind != SlotKind.CLASS) " · ${s.kind.label}" else ""
        box.addView(tv(whenLine, Type.BODY, Ui.TEXT, true).apply { setPadding(0, dp(6), 0, dp(8)) })
        val loc = Timetable.locationOf(this, s.course)
        val autoMeeting = meetingOf(s, date)
        val attUrl = Timetable.attFor(this, s.course, preferLecOf(s)).ifEmpty { Links.attendanceUrl(this, courseIdOf(s.course), preferLecOf(s)) }
        val room = Timetable.roomOf(this, s, date)
        // the one trusted rule, the same as the week view, Home and the course page
        val venueNow = Timetable.venueOf(this, s, date)
        val locLine = when {
            venueNow == "Online" && loc.startsWith("online:") && Timetable.meetingLinkOf(this, s.course, preferLecOf(s)).isNotEmpty() -> "Online · your link"
            else -> venueNow.ifEmpty { "Set the room or online link" }
        }
        lateinit var dlg: android.app.AlertDialog
        // a class with a room goes to the room editor; online or unknown, to the location dialog
        val change = {
            if (venueNow.isNotEmpty() && venueNow != "Online") changeRoom(s, date) { dlg.dismiss() }
            else editLocation(s, autoMeeting, date, { dlg.dismiss() }) { dlg.dismiss(); slotDetail(s, date) }
        }
        val icon = when {
            Timetable.away(venueNow) -> 0
            locLine.startsWith("Online") -> R.drawable.ic_laptop
            else -> R.drawable.ic_place
        }
        box.sheetRow(icon, locLine, choiceOf(s)?.detail() ?: "",
            (if (Timetable.away(venueNow)) venueNow else "Venue: $locLine") + ". Tap to change", change, change)
        // online or in person for this date only; every week is in Class settings
        val modes = listOf("", "online", "inperson", "recorded", "none")
        box.addView(tv("This class only (${date.dayOfMonth} ${shortMonth(date)})", Type.LABEL, Ui.TEXT, true).apply { setPadding(0, dp(14), 0, 0) })
        // this date's own saved choice, not the merged one
        val saved = getSharedPreferences("timetable", MODE_PRIVATE).getString("cmode:${s.key}:$date", "") ?: ""
        box.chips(listOf("Same as usual", "Online", "In person", "Recorded", "No class"), setOf(modes.indexOf(saved).coerceAtLeast(0)), false,
            byLength = true, perRow = 3) { sel ->
            val m = modes[sel.firstOrNull() ?: 0]
            Timetable.setClassMode(this, s.key, date, m)
            Timetable.keepClassMode(this, s.key, date)
            Timetable.changed(this)
            render()
            dlg.dismiss()
            // chose Online and Join class would have nothing to open: ask for the link now
            if (m == "online" && meetingOf(s, date).isEmpty()) editMeetingLink(s.course, mlinkKind(s), ask = true) { render(); slotDetail(s, date) }
            else slotDetail(s, date)
        }
        // Spectrum's note, unless it only repeats the room
        if (s.note.isNotEmpty() && !s.grp.startsWith("cat-") && !s.note.equals(room, true)) box.addView(tv(s.note, Type.CAPTION, Ui.DIM).apply { setPadding(0, dp(6), 0, 0) })
        box.sheetDivider()
        if (attUrl.isNotEmpty() && !Timetable.attByLecturer(this, s.course)) {
            val kind = if (AttendancePicker.hasBothKinds(this, s.course)) classKind(s) else ""
            box.sheetRow(R.drawable.ic_check, "Attendance", editSaid = "Choose the attendance page for ${s.course}", onEdit = {
                dlg.dismiss()
                AttendancePicker.open(this, s.course, courseIdOf(s.course), kind) { render(); slotDetail(s, date) }
            }) { attendance(s, date, attUrl) }
        }
        if (autoMeeting.isNotEmpty()) box.sheetRow(R.drawable.lk_video, "Join class") {
            openUrl(autoMeeting)
            AttendanceMark.joined(this, s.course, date, s.start, s.end)
        }
        val courseUrl = Prefs(this).site.let { if (it.isNotEmpty()) "$it/course/view.php?id=${courseIdOf(s.course)}" else "" }
        if (courseUrl.isNotEmpty()) box.sheetRow(R.drawable.ic_courses, "Course page") { openUrl(courseUrl) }
        box.sheetRow(R.drawable.ic_date_range, "Class settings") { dlg.dismiss(); openEdit(s) }
        dlg = showSheet(box)
    }

    private fun shortMonth(d: LocalDate) = d.month.getDisplayName(java.time.format.TextStyle.SHORT, java.util.Locale.ENGLISH)

    /** Which attendance page of a course with both kinds this class takes: "lec", "tut" or "". */
    private fun classKind(s: Slot): String = when (preferLecOf(s)) { true -> "lec"; false -> "tut"; null -> "" }

    // ------------------------------------------------------------ legend + hidden classes
    private fun renderLegend() {
        val courses = slots.map { it.course }.toSortedSet()
        box.addView(sectionLabel("Courses").apply { setPadding(0, dp(28), 0, 0) })
        val row = FlowRow(this, dp(8))
        for (c in courses) row.addView(courseTag(c, colours[c] ?: Ui.CYAN))
        box.addView(row, LinearLayout.LayoutParams(MATCH, WRAP).apply { topMargin = dp(8) })
        box.label("Tap any class to change its type or colour, or to remove it.", Type.CAPTION, Ui.DIM, 8)

        val hidden = Timetable.hiddenCount(this)
        if (hidden > 0) {
            box.btn("Show $hidden hidden Spectrum class" + (if (hidden == 1) "" else "es")) {
                Timetable.restoreHidden(this)
                Timetable.changed(this)
                render()
            }
        }
    }


    /** "+" opens a choice: a class (existing editor) or a calendar event. */
    private fun showAddChoice() {
        val names = arrayOf("Add a class", "Add an event")
        this.appDialog()
            .setTitle("What do you want to add?")
            .setItems(names) { _, which ->
                if (which == 0) openEdit(null) else EventsUi.editor(this, null, { render() })
            }
            .setNegativeButton("Cancel", null)
            .show()
    }
}