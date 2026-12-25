package my.spectrum.notify

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.text.SpannableString
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import android.text.style.RelativeSizeSpan
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.Toast
import java.util.Locale

/** Everything about one course's classes: one page, with a switch for lecture / tutorial / lab. Saved as you change it. */
class ClassSettingsActivity : BaseActivity() {
    companion object {
        private const val EXTRA_COURSE = "course"
        private const val EXTRA_KIND = "kind"
        private const val EXTRA_KEY = "key"
        private const val MATCH = ViewGroup.LayoutParams.MATCH_PARENT
        private const val WRAP = ViewGroup.LayoutParams.WRAP_CONTENT
        private const val SAME = "Same as default"
        private const val MINE = "Changed by you"
        private val ORDER = listOf(SlotKind.LECTURE, SlotKind.TUTORIAL, SlotKind.LAB, SlotKind.CLASS)
        private val MODE_NAMES = mapOf("" to "As timetable", "online" to "Online", "inperson" to "In person")

        fun intent(ctx: Context, course: String, kind: SlotKind? = null, key: String = ""): Intent =
            Intent(ctx, ClassSettingsActivity::class.java).putExtra(EXTRA_COURSE, course).putExtra(EXTRA_KIND, kind?.name).putExtra(EXTRA_KEY, key)

        private fun sp(ctx: Context) = ctx.getSharedPreferences("timetable", Context.MODE_PRIVATE)

        private fun slotsOf(ctx: Context, course: String) = Timetable.all(ctx).filter { it.course.equals(course, true) }

        /** How many settings of [course] differ from the default. */
        fun changes(ctx: Context, course: String): Int {
            val s = sp(ctx)
            val slots = slotsOf(ctx, course)
            val code = slots.firstOrNull()?.course ?: course
            val up = code.uppercase(Locale.ROOT)
            val kindOverrides = try { org.json.JSONObject(s.getString("kinds", "{}") ?: "{}") } catch (_: Exception) { org.json.JSONObject() }
            var n = 0
            for (k in SlotKind.values()) {
                if (ClassRemind.ownLead(ctx, code, k) != null) n++
                if (ClassRemind.ownSign(ctx, code, k) != null) n++
            }
            for (key in slots.map { it.key }.distinct()) {
                // a mode a room of yours made is part of the room, not a second change
                if (s.contains("cmode:$key") && !s.contains("croommode:$key")) n++
                if (s.contains("croom:$key")) n++
                if (s.contains("ttime:$key")) n++
                if (kindOverrides.has(key)) n++
            }
            n += listOf("mlink:$code", "mlink:$code:lec", "mlink:$code:tut", "att:$code", "att:$code:lec", "att:$code:tut")
                .count { !s.getString(it, "").isNullOrEmpty() }
            if (s.contains("attmark:$up") && Attendance.chosen(ctx, code) != Attendance.allOn(ctx)) n++
            if (Attendance.autoChosen(ctx, code)) n++
            if (Timetable.attMode(ctx, code).let { it.isNotEmpty() && it != "link" }) n++
            if (Timetable.courseMode(ctx, code).isNotEmpty()) n++
            if (Shorts.get(ctx, code).isNotEmpty()) n++
            if (Timetable.busStop(ctx, code).isNotEmpty()) n++
            return n
        }
    }

    private lateinit var course: String
    private var kind: SlotKind? = null
    private var key = ""
    private lateinit var col: LinearLayout
    private var courseId = 0L

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val asked = intent.getStringExtra(EXTRA_COURSE).orEmpty()
        if (asked.isEmpty()) return finish()
        course = slotsOf(this, asked).firstOrNull()?.course ?: asked
        key = intent.getStringExtra(EXTRA_KEY).orEmpty()
        kind = (savedInstanceState?.getString(EXTRA_KIND) ?: intent.getStringExtra(EXTRA_KIND))?.let { SlotKind.parse(it) }
        if (savedInstanceState == null) slotsOf(this, course).firstOrNull { it.key == key }?.let { kind = it.kind }
        col = screen(title())
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putString(EXTRA_KIND, kind?.name)
    }

    override fun onResume() {
        super.onResume()
        recreateIfLookChanged()
        if (::col.isInitialized) render()
    }

    /** After a change: alarms and widget follow, then the page shows it. */
    private fun saved() {
        Timetable.changed(this)
        render()
    }

    private fun preferLec(s: Slot?, k: SlotKind?): Boolean? = when (k) {
        SlotKind.LECTURE -> true
        SlotKind.TUTORIAL -> false
        else -> s?.let { Checker.preferLecOf(it.title) }
    }

    private fun title() = Shorts.get(this, course).ifEmpty { course } + " settings"

    private fun render() {
        col.removeAllViews()
        window.decorView.findViewWithTag<android.widget.TextView>("headerTitle")?.text = title()
        val all = slotsOf(this, course)
        val kinds = ORDER.filter { k -> all.any { it.kind == k } }
        if (kind !in kinds) kind = kinds.firstOrNull()
        val k = kind
        // the class you came from first
        val slots = all.filter { it.kind == k }.sortedByDescending { it.key == key }
        val c = Courses.all(this).firstOrNull { it.code.equals(course, true) }
        courseId = c?.id?.takeIf { it > 0L } ?: Links.courseIdForCode(this, course)
        val name = titleCase(Timetable.classTitle(course, c?.name.orEmpty(), ""))
        if (name.isNotEmpty()) col.label(name, Type.BODY, Ui.DIM, 0)
        if (kinds.size > 1) col.segmented(kinds.map { if (it == SlotKind.CLASS) "Other" else it.label }, kinds.indexOf(k)) {
            kind = kinds[it]
            key = ""
            render()
        }
        val pref = preferLec(slots.firstOrNull(), k)
        val both = AttendancePicker.hasBothKinds(this, course)
        val linkKind = if (!both) "" else when (pref) { true -> "lec"; false -> "tut"; null -> "" }
        classCard(all, slots, linkKind)
        if (k != null) remindersCard(k)
        attendanceCard(pref, linkKind)
        courseCard()
        bottom(all, slots, k, linkKind, both || kinds.size > 1)
    }

    // ------------------------------------------------------------ cards
    private fun classCard(all: List<Slot>, slots: List<Slot>, linkKind: String) {
        val box = card("Class")
        if (slots.isEmpty()) box.label("No class times known yet.", Type.BODY, Ui.DIM, 12).setPadding(dp(16), dp(12), dp(16), dp(4))
        for (s in slots) {
            val on = if (slots.size > 1) ", ${Timetable.DAYS[s.day - 1]}" else ""
            val spec = spectrumTimes(s)
            val moved = !s.manual && Timetable.timeOverride(this, s.key) != null
            box.row("Time$on", if (s.manual) "Tap to change days, times and name" else if (moved) MINE else SAME,
                "${Timetable.DAYS[s.day - 1]} ${Timetable.fmtMin(s.start)} – ${Timetable.fmtMin(s.end)}") {
                if (s.manual) startActivity(Intent(this, TimetableEditActivity::class.java).putExtra(TimetableEditActivity.EXTRA_GRP, s.grp))
                else editTime(s, spec)
            }
            val date = Timetable.shownDate(s)
            box.row("Room$on", if (Timetable.weeklyRoom(this, s.key).isNotEmpty()) MINE else SAME,
                Timetable.roomOf(this, s, date).ifEmpty { "Not set" }) {
                editRoom(course, date.atTime(s.start / 60, s.start % 60).atZone(zone()).toEpochSecond(), s, everyWeekFirst = true) { render() }
            }
            val own = sp(this).getString("cmode:${s.key}", "").orEmpty()
            val whole = MODE_NAMES.getValue(Timetable.courseMode(this, course))
            box.row("Online or in person$on", if (own.isEmpty()) SAME else MINE, if (own.isEmpty()) whole else MODE_NAMES[own] ?: own) {
                pickMode(s, own, whole, linkKind)
            }
            box.row("Type$on", "", s.kind.label.let { if (s.kind == SlotKind.CLASS) "Other" else it }) { pickKind(s) }
        }
        val learnedOccs = Groups.learnedPerCourse(this, State.readOnly(this))[course.uppercase()] ?: emptyList()
        val occs = (Catalog.find(this, course)?.occs() ?: emptyList()).ifEmpty { learnedOccs }
        val current = Regex(Regex.escape(course) + ":occ([0-9]+[a-z]?)", RegexOption.IGNORE_CASE)
            .find(Prefs(this).myGroups)?.groupValues?.get(1) ?: ""
        if (occs.isNotEmpty() || current.isNotEmpty()) box.row("Occ", "For every class of this course", current.ifEmpty { "Not set" }) {
            pickOcc(occs, current, Catalog.find(this, course)?.occs().isNullOrEmpty())
        }
        val link = Timetable.meetingLinkOf(this, course, when (linkKind) { "lec" -> true; "tut" -> false; else -> null })
        val found = link.isEmpty() && meetingLinkFor(course, linkKind).isNotEmpty()
        box.row("Meeting link", if (link.isEmpty()) SAME else MINE, if (link.isNotEmpty()) "Added" else if (found) "Found by app" else "None") {
            editMeetingLink(course, linkKind) { render() }
        }
    }

    private fun remindersCard(k: SlotKind) {
        val box = card("Reminders")
        val own = ClassRemind.ownLead(this, course, k)
        box.row("Before class", if (own == null) SAME else MINE, lead(ClassRemind.lead(this, course, k))) {
            val values = listOf<Int?>(null) + ClassRemind.CHOICES
            pick("Before class", listOf("$SAME (${lead(ClassRemind.defaultLead(this))})") + ClassRemind.CHOICES.map { lead(it) }, values.indexOf(own)) {
                ClassRemind.setLead(this, course, k, values[it])
                saved()
            }
        }
        val sign = ClassRemind.ownSign(this, course, k)
        box.addSwitch("Sign attendance", if (sign == null) SAME else MINE, ClassRemind.sign(this, course, k)) {
            ClassRemind.setSign(this, course, k, it)
            saved()
        }
    }

    private fun lead(min: Int) = if (min == 0) "Off" else "$min min"

    private fun attendanceCard(pref: Boolean?, linkKind: String) {
        val box = card("Attendance")
        val modes = listOf("link", "manual", "none")
        val names = listOf("Spectrum", "Lecturer", "None")
        val mode = modes.indexOf(Timetable.attMode(this, course)).coerceAtLeast(0)
        box.row("How attendance is taken", if (mode == 0) SAME else MINE, names[mode]) {
            pick("How is attendance taken?", listOf("Spectrum: the app finds the page", "Lecturer: marked in class, no link", "None"), mode) {
                Timetable.setAttMode(this, course, modes[it])
                saved()
            }
        }
        // nothing to sign where the lecturer takes it, or you chose None
        if (Timetable.attByLecturer(this, course) || mode == 2) return
        val s = sp(this)
        val chosen = (linkKind.isNotEmpty() && !s.getString("att:$course:$linkKind", "").isNullOrEmpty()) ||
            !s.getString("att:$course", "").isNullOrEmpty()
        val cid = courseId
        val label = AttendancePicker.label(this, course, cid, linkKind)
        val none = label.startsWith("none found")
        box.row("Attendance page", if (chosen) "$MINE · $label" else SAME,
            if (chosen) "Chosen by you" else if (none) "None found" else "Found by app") {
            AttendancePicker.open(this, course, cid, linkKind) { render() }
        }
        val inner = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(16), 0, dp(16), dp(12)) }
        box.addView(inner)
        val ownMark = s.contains("attmark:" + course.uppercase(Locale.ROOT))
        val mark = markSwitch(
            inner, "Offer Mark me present",
            (if (ownMark) "$MINE. " else "$SAME. ") +
                "A button on the class reminder that signs your attendance, for every class of this course." +
                if (kind?.let { ClassRemind.sign(this, course, it) } ?: Prefs(this).attStartAlert) "" else " Sign attendance above is off, so none are sent.",
            Attendance.chosen(this, course),
        ) { on ->
            Attendance.setOn(this, course, on)
            // goes off with this switch, so turning it on again never brings it back unasked
            if (!on) Attendance.setAuto(this, course, false)
            saved()
        }
        autoSwitch(inner, mark, Attendance.autoChosen(this, course)) { on ->
            if (on && (mark.checking || !Attendance.chosen(this, course))) {
                toast("Still checking Spectrum, so Sign by itself stays off.")
                render()
            } else {
                Attendance.setAuto(this, course, on)
                saved()
            }
        }
        // it signs only after a reminder you could cancel
        if (kind?.let { ClassRemind.lead(this, course, it) } == 0 && Attendance.autoChosen(this, course))
            inner.label("Before class is off, so this class is not signed by itself. Choose a reminder above.", Type.CAPTION, Ui.ORANGE, 4)
    }

    private fun courseCard() {
        val box = card("Course")
        val short = Shorts.get(this, course)
        box.row("Short name", if (short.isEmpty()) SAME else MINE, short.ifEmpty { "None" }) { editShortName(short) }
        val idx = Timetable.colourIndexOrNull(this, course) ?: Timetable.nextColourIndex(this)
        box.row("Colour", "For every class of this course", "●", Timetable.colorOf(idx), "colour ${idx + 1} of ${Timetable.PALETTE_SIZE}") { pickColour(idx) }
        val mode = Timetable.courseMode(this, course)
        box.row("Online or in person, whole course", if (mode.isEmpty()) SAME else MINE, MODE_NAMES.getValue(mode)) {
            val modes = Timetable.COURSE_MODES
            pick("Online or in person", modes.map { it.second }, modes.indexOfFirst { it.first == mode }) {
                val m = modes[it].first
                Timetable.setCourseMode(this, course, m)
                saved()
                if (m == "online") askMissingMeetingLinks(course) { render() }
            }
        }
        box.row("Lecturers' notes", "Kept from Spectrum for this course", "See all") {
            startActivity(LecturerNotesActivity.intent(this, course))
        }
        val places = Shuttle.placesForPicker(this)
        val guess = ShuttleModel.guessPlace(Shuttle.data(this), course)
        val auto = "Auto" + (guess?.let { " (${it.name})" } ?: " (not known)")
        val stop = Timetable.busStop(this, course)
        val inner = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(16), dp(10), dp(16), dp(10)) }
        inner.label("Nearest bus stop", Type.BODY, Ui.TEXT, 0).bold()
        inner.label(if (stop.isEmpty()) SAME else MINE, Type.CAPTION, Ui.DIM, 2)
        inner.addView(pickerField(places.firstOrNull { it.id == stop }?.label() ?: auto, "Nearest bus stop", none = auto, selected = stop) { id ->
            Timetable.setBusStop(this, course, id)
            saved()
        }, LinearLayout.LayoutParams(MATCH, WRAP).apply { topMargin = dp(6) })
        box.addView(inner)
        if (courseId > 0L) box.row("Notification pages", "", Sections.summary(this, courseId, State(this))) {
            startActivity(Intent(this, SectionsActivity::class.java)
                .putExtra(SectionsActivity.EXTRA_ID, courseId).putExtra(SectionsActivity.EXTRA_NAME, course))
        }
    }

    private fun bottom(all: List<Slot>, slots: List<Slot>, k: SlotKind?, linkKind: String, both: Boolean) {
        if (k != null) col.btn("Back to default") { askReset(slots, k, linkKind, both) }
        // one button per class; several days of one own entry are one
        val entries = slots.distinctBy { if (it.manual) it.grp else it.key }
        for (s in entries) {
            val which = if (entries.size > 1) " (${Timetable.DAYS[s.day - 1]} ${Timetable.fmtMin(s.start)})" else ""
            danger((if (s.manual) "Delete this class" else "Remove from my timetable") + which) {
                if (s.manual) confirmDelete(s) else remove(s)
            }
        }
        if (slots.any { !it.manual }) col.label("You can undo a removal right after, or bring removed classes back from the Timetable screen.", Type.CAPTION, Ui.DIM, 6)
    }

    // ------------------------------------------------------------ choosing
    private fun pick(title: String, names: List<String>, selected: Int, onPick: (Int) -> Unit) {
        this.appDialog().setTitle(title)
            .setSingleChoiceItems(names.toTypedArray(), selected) { d, i -> d.dismiss(); if (i != selected) onPick(i) }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun pickMode(s: Slot, own: String, whole: String, linkKind: String) {
        val modes = listOf("", "online", "inperson")
        // your own class on several days: every day of it
        val keys = if (s.manual) Timetable.manualGroup(this, s.grp).map { it.key }.ifEmpty { listOf(s.key) } else listOf(s.key)
        pick("Online or in person", listOf("$SAME ($whole)", "Online", "In person"), modes.indexOf(own)) { i ->
            val m = modes[i]
            keys.forEach { Timetable.setClassMode(this, it, null, m); Timetable.keepClassMode(this, it, null) }
            saved()
            if (m == "online" && meetingLinkFor(course, linkKind).isEmpty()) editMeetingLink(course, linkKind, ask = true) { render() }
        }
    }

    private fun pickKind(s: Slot) {
        pick("Type", listOf("Lecture", "Tutorial", "Lab", "Other"), ORDER.indexOf(s.kind)) { i ->
            val to = ORDER[i]
            if (s.manual) {
                val group = Timetable.manualGroup(this, s.grp)
                Timetable.saveManual(this, s.grp, s.course, s.title, group.map { it.day }, s.start, s.end, to, s.note)
            } else Timetable.setKind(this, s.key, to)
            kind = to
            saved()
        }
    }

    /** Spectrum's own times are in the key "course|day|start|end". */
    private fun spectrumTimes(s: Slot): Pair<Int, Int> {
        val parts = s.key.split("|")
        return (parts.getOrNull(2)?.toIntOrNull() ?: s.start) to (parts.getOrNull(3)?.toIntOrNull() ?: s.end)
    }

    private fun editTime(s: Slot, spec: Pair<Int, Int>) {
        var start = s.start
        var end = s.end
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(24), dp(4), dp(24), 0) }
        lateinit var endField: TimeField
        val startField = timeField(start) {
            start = it
            if (end <= it) { end = minOf(24 * 60 - 1, it + 60); endField.set(end) }
        }
        endField = timeField(end) { end = it }
        box.label("Starts", Type.CAPTION, Ui.DIM, 4)
        box.addView(startField.view, LinearLayout.LayoutParams(MATCH, WRAP))
        box.label("Ends", Type.CAPTION, Ui.DIM, 8)
        box.addView(endField.view, LinearLayout.LayoutParams(MATCH, WRAP))
        box.label("Spectrum lists ${Timetable.fmtMin(spec.first)} – ${Timetable.fmtMin(spec.second)}.", Type.CAPTION, Ui.DIM, 8)
        val d = this.appDialog().setTitle("Your class time").setView(box)
            .setPositiveButton("Save") { _, _ ->
                if (end <= start) toast("The end time must be after the start time")
                else {
                    if (start != spec.first || end != spec.second) Timetable.setTimeOverride(this, s.key, start, end)
                    else Timetable.clearTimeOverride(this, s.key)
                    saved()
                }
            }
            .setNegativeButton("Cancel", null)
        if (Timetable.timeOverride(this, s.key) != null) d.setNeutralButton("Use Spectrum's time") { _, _ ->
            Timetable.clearTimeOverride(this, s.key)
            saved()
        }
        d.show()
    }

    /** The Occ picker: saves, and one tap puts the old Occ and its classes back. */
    private fun pickOcc(occs: List<String>, current: String, learnedOnly: Boolean) {
        val names = (listOf("Not set") + occs.map { "Occ $it" }).toTypedArray()
        this.appDialog()
            .setTitle("Your Occ for $course")
            .apply {
                if (learnedOnly) setView(tv("These Occs were learned from Spectrum (the course is not in the UM list).", Type.LABEL, Ui.DIM)
                    .apply { setPadding(dp(24), dp(4), dp(24), 0) })
            }
            .setSingleChoiceItems(names, occs.indexOf(current) + 1) { d, pos ->
                d.dismiss()
                val picked = if (pos <= 0) "" else occs[pos - 1]
                if (picked == current) return@setSingleChoiceItems
                Timetable.setOcc(this, course, picked)
                render()
                val what = if (picked.isEmpty()) "Occ cleared for $course" else "$course set to Occ $picked"
                undoBar(if (current.isEmpty()) what else "$what (was Occ $current)") { Timetable.setOcc(this, course, current); render() }
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun editShortName(current: String) {
        val field = editText().apply {
            setText(current)
            setSelection(current.length)
            hint = "e.g. ENT, HCI"
            setSingleLine()
        }
        val wrap = LinearLayout(this).apply { setPadding(dp(24), dp(8), dp(24), 0); addView(field, LinearLayout.LayoutParams(MATCH, WRAP)) }
        val d = this.appDialog()
            .setTitle("Short name for $course")
            .setMessage("Shown next to $course everywhere in the app.")
            .setView(wrap)
            .setPositiveButton("Save") { _, _ -> Shorts.set(this, course, field.text.toString()); saved() }
            .setNegativeButton("Cancel", null)
        if (current.isNotEmpty()) d.setNeutralButton("Remove") { _, _ -> Shorts.set(this, course, ""); saved() }
        d.show()
    }

    private fun pickColour(current: Int) {
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(24), dp(8), dp(24), 0) }
        var picked = current
        box.swatches(current) { picked = it }
        this.appDialog().setTitle("Colour").setView(box)
            .setPositiveButton("Save") { _, _ -> Timetable.setColourIndex(this, course, picked); saved() }
            .setNegativeButton("Cancel", null)
            .show()
    }

    // ------------------------------------------------------------ back to default, remove
    /** Only what belongs to this kind: course-wide choices stay, and no class is deleted. */
    private fun askReset(slots: List<Slot>, k: SlotKind, linkKind: String, both: Boolean) {
        val what = (if (k == SlotKind.CLASS) "other class" else k.label.lowercase()) + " settings"
        this.appDialog()
            .setTitle("Back to default?")
            .setMessage((if (!both || linkKind.isNotEmpty()) "Your own reminders, room, online or in person, class time, meeting link and attendance page"
                else "Your own reminders, room, online or in person and class time") + " for these $what are cleared. " +
                "Your classes stay, and so do the course's settings" + (if (both && (linkKind.isEmpty() || sharesLink())) " and links used by its other classes." else "."))
            .setPositiveButton("Back to default") { _, _ -> reset(slots, k, linkKind, both, what) }
            .setNegativeButton("Keep", null)
            .show()
    }

    /** The course has a class that is no lecture or tutorial: it uses the links of the whole course. */
    private fun sharesLink() = slotsOf(this, course).any { it.kind != SlotKind.LECTURE && it.kind != SlotKind.TUTORIAL }

    private fun reset(slots: List<Slot>, k: SlotKind, linkKind: String, both: Boolean, what: String) {
        val s = sp(this)
        val id = course.trim().uppercase(Locale.ROOT) + ":" + k.name
        val scopes = slots.map { it.key }
        val names = listOf("rlead:$id", "rsign:$id", "loc:$course", "attpin:$course") +
            scopes.flatMap { listOf("cmode:$it", "croommode:$it", "croom:$it", "ttime:$it") } +
            listOf("mlink", "att").flatMap { listOf("$it:$course", "$it:$course:lec", "$it:$course:tut") }
        val before = names.associateWith { s.all[it] }
        ClassRemind.setLead(this, course, k, null)
        ClassRemind.setSign(this, course, k, null)
        val e = s.edit()
        scopes.forEach { e.remove("cmode:$it").remove("croommode:$it").remove("croom:$it").remove("ttime:$it") }
        e.apply()
        // a link shared by several kinds stays: [both] is true when the course has more than one
        if (linkKind.isNotEmpty() && sharesLink()) {
            // only this kind's own: a lab reads the link of the whole course, which clearing would hand to one kind
            s.edit().remove("mlink:$course:$linkKind").remove("att:$course:$linkKind").apply()
        } else if (!both || linkKind.isNotEmpty()) {
            fun has(p: String) = !s.getString("$p:$course", "").isNullOrEmpty() || (linkKind.isNotEmpty() && !s.getString("$p:$course:$linkKind", "").isNullOrEmpty())
            if (has("mlink")) Timetable.setMeetingLink(this, course, "", linkKind)
            if (has("att")) Timetable.setAttFor(this, course, linkKind, "")
            // a link pasted in the Location dialog (pre-0.25.1) would otherwise come back as yours
            if (!both && Timetable.locationOf(this, course).startsWith("online:")) Timetable.setLocation(this, course, "online:")
        }
        if (before == names.associateWith { s.all[it] }) return toast("These $what are already the default")
        saved()
        undoBar(what.replaceFirstChar { it.uppercase() } + " are back to default") {
            val u = s.edit()
            for ((n, v) in before) when (v) {
                is String -> u.putString(n, v)
                is Int -> u.putInt(n, v)
                is Long -> u.putLong(n, v)
                is Boolean -> u.putBoolean(n, v)
                else -> u.remove(n)
            }
            u.apply()
            saved()
        }
    }

    private fun confirmDelete(s: Slot) {
        this.appDialog()
            .setTitle("Delete this class?")
            .setMessage("It will be removed from your timetable. You can add it again, but you will have to re-enter the times.")
            .setPositiveButton("Delete") { _, _ ->
                Timetable.deleteManual(this, s.grp)
                Timetable.changed(this)
                if (slotsOf(this, course).isEmpty()) finish() else render()
            }
            .setNegativeButton("Keep", null)
            .show()
    }

    private fun remove(s: Slot) {
        Timetable.hide(this, s.key)
        saved()
        undoBar("Class removed from your timetable") { Timetable.unhide(this, s.key); saved() }
    }

    // ------------------------------------------------------------ parts
    private fun card(heading: String): LinearLayout {
        col.addView(sectionLabel(heading).apply { setPadding(0, dp(18), 0, dp(8)) })
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = roundBg(Ui.BAR, Ui.BORDER, this@ClassSettingsActivity, Radius.MD)
            showDividers = LinearLayout.SHOW_DIVIDER_MIDDLE
            dividerDrawable = android.graphics.drawable.GradientDrawable().apply { setColor(Ui.BORDER); setSize(0, dp(1)) }
        }
        col.addView(box, LinearLayout.LayoutParams(MATCH, WRAP))
        return box
    }

    /** Name, a small line under it, the value at the right: one element for TalkBack. */
    private fun LinearLayout.row(name: String, small: String, value: String, valueColour: Int = Ui.CYAN, spoken: String = value, tap: () -> Unit) {
        // at large text the value goes under the words, not squeezed beside them
        val stacked = textScale() > 1.1f
        addView(LinearLayout(context).apply {
            tag = "classRow"
            orientation = if (stacked) LinearLayout.VERTICAL else LinearLayout.HORIZONTAL
            gravity = if (stacked) Gravity.START else Gravity.CENTER_VERTICAL
            minimumHeight = dp(Ui.touch(48))
            setPadding(dp(16), dp(10), dp(16), dp(10))
            isClickable = true
            isFocusable = true
            pressRipple(Radius.MD)
            contentDescription = listOf(name, spoken, small).filter { it.isNotEmpty() }.joinToString(", ")
            setOnClickListener { tap() }
            val words = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                addView(context.tv(name, Type.BODY, Ui.TEXT, true))
                if (small.isNotEmpty()) addView(context.tv(small, Type.CAPTION, Ui.DIM))
            }
            addView(words, if (stacked) LinearLayout.LayoutParams(MATCH, WRAP) else LinearLayout.LayoutParams(0, WRAP, 1f))
            addView(context.tv(value, if (value == "●") Type.HEADLINE else Type.BODY, valueColour, true).apply { if (!stacked) gravity = Gravity.END },
                LinearLayout.LayoutParams(if (stacked) MATCH else WRAP, WRAP).apply { if (!stacked) marginStart = dp(12) })
            if (!stacked) getChildAt(1).let { (it as android.widget.TextView).maxWidth = resources.displayMetrics.widthPixels * 2 / 5 }
        }, LinearLayout.LayoutParams(MATCH, WRAP))
    }

    private fun LinearLayout.addSwitch(name: String, small: String, on: Boolean, change: (Boolean) -> Unit) {
        addView(appSwitch().apply {
            text = SpannableString("$name\n$small").apply {
                setSpan(RelativeSizeSpan(Type.CAPTION / Type.BODY), name.length + 1, length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                setSpan(ForegroundColorSpan(Ui.DIM), name.length + 1, length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            }
            textSize = Type.BODY * Ui.fontScale
            setTextColor(Ui.TEXT)
            minHeight = dp(Ui.touch(48))
            setPadding(dp(16), dp(10), dp(16), dp(10))
            isChecked = on
            setOnCheckedChangeListener { _, v -> post { change(v) } }
        }, LinearLayout.LayoutParams(MATCH, WRAP))
    }

    private fun danger(text: String, onClick: () -> Unit) {
        val b = col.btn(text, onClick)
        b.setTextColor(Ui.RED)
        b.background = roundBg(Ui.BAR, Ui.RED, this, Radius.SM)
    }

    private fun toast(m: String) = Toast.makeText(this, m, Toast.LENGTH_SHORT).show()
}
