package my.spectrum.notify

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.text.Editable
import android.text.TextWatcher
import android.view.ViewGroup
import android.widget.EditText
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.Toast
import java.time.LocalDate
import java.util.Locale

/**
 * Add one class by hand, or change the days, times and name of one of your own entries.
 * Everything else about a class is in [ClassSettingsActivity].
 */
class TimetableEditActivity : BaseActivity() {
    companion object {
        const val EXTRA_GRP = "grp"   // id of one of your own entries
        const val EXTRA_DAY = "day"   // weekday to pre-select for a new entry (1 = Mon)
    }

    private val kinds = listOf(SlotKind.LECTURE, SlotKind.TUTORIAL, SlotKind.LAB, SlotKind.CLASS)
    private val kindLabels = listOf("Lecture", "Tutorial", "Lab", "Other")

    override fun onResume() {
        super.onResume()
        recreateIfLookChanged()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val grp = intent.getStringExtra(EXTRA_GRP) ?: ""
        val own = if (grp.isNotEmpty()) Timetable.manualGroup(this, grp) else emptyList()
        if (grp.isNotEmpty() && own.isEmpty()) {
            finish()
            return
        }
        buildOwn(grp, own)
    }

    private fun kindIndex(k: SlotKind) = maxOf(0, kinds.indexOf(k))

    /** Something typed or picked that is not saved yet (Add / Edit class); back asks before throwing it away. */
    private var unsaved: () -> Boolean = { false }
    private var leaving = false

    override fun finish() {
        if (!leaving && unsaved()) {
            this.appDialog()
                .setTitle("Discard your changes?")
                .setMessage("What you entered for this class is not saved.")
                .setPositiveButton("Keep editing", null)
                .setNegativeButton("Discard") { _, _ -> leaving = true; finish() }
                .show()
            return
        }
        super.finish()
    }

    /** Leaves without asking (saved, deleted, or on to another screen). */
    private fun done() { leaving = true; finish() }

    private fun buildOwn(grp: String, own: List<Slot>) {
        val editing = own.isNotEmpty()
        val col = screen(if (editing) "Edit class" else "Add class")
        val first = own.firstOrNull()

        if (!editing && Prefs.isUm(this)) {
            col.label("Studying at UM? Choose your course and your Lecture / Tutorial Occ from the UM timetable.", Type.CAPTION, Ui.DIM, 6)
            col.btn("Pick from UM timetable") {
                startActivity(Intent(this, CatalogActivity::class.java))
                done()
            }
            col.label("Or add a class by hand:", Type.CAPTION, Ui.DIM, 14)
        }

        var course = first?.course ?: ""
        var kindIdx = kindIndex(first?.kind ?: SlotKind.LECTURE)
        val days = own.map { it.day }.toMutableSet()
        if (days.isEmpty()) {
            val pre = intent.getIntExtra(EXTRA_DAY, 0)
            days.add(if (pre in 1..7) pre else LocalDate.now(zone()).dayOfWeek.value)
        }
        var start = first?.start ?: (9 * 60)
        var end = first?.end ?: (11 * 60)
        var colourIdx = Timetable.colourIndexOrNull(this, course) ?: Timetable.nextColourIndex(this)
        var colourTouched = false
        var setSwatch: (Int) -> Unit = {}
        var courseTyped: () -> Unit = {}

        // course code, with the courses already in the timetable as quick picks
        col.label("Course code", Type.LABEL, Ui.TEXT, 16).bold()
        col.label("For example WIA2010. Pick one below, or type a new one.", Type.CAPTION, Ui.DIM, 2)
        val courseField = col.field(course, "WIA2010")
        courseField.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, st: Int, c: Int, a: Int) {}
            override fun onTextChanged(s: CharSequence?, st: Int, b: Int, c: Int) {}
            override fun afterTextChanged(s: Editable?) {
                course = normCourse(s?.toString() ?: "")
                courseTyped()
                if (!colourTouched) {
                    colourIdx = Timetable.colourIndexOrNull(this@TimetableEditActivity, course) ?: Timetable.nextColourIndex(this@TimetableEditActivity)
                    setSwatch(colourIdx)
                }
            }
        })
        val known = Timetable.all(this).map { it.course }.toSortedSet()
        if (known.isNotEmpty()) {
            val colours = Timetable.colours(this, known)
            val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            for (c in known) {
                row.addView(chip(c, false, dot = colours[c] ?: Ui.CYAN) {
                    courseField.setText(c)
                    courseField.setSelection(c.length)
                }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { rightMargin = dp(8) })
            }
            col.addView(HorizontalScrollView(this).apply {
                isHorizontalScrollBarEnabled = false
                addView(row)
            }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(8) })
        }

        if (!editing) {
            col.label("Type", Type.LABEL, Ui.TEXT, 20).bold()
            col.chips(kindLabels, setOf(kindIdx), false) { kindIdx = it.first() }
        }

        col.label("Days", Type.LABEL, Ui.TEXT, 20).bold()
        col.label("Choose every day this class happens at the same time.", Type.CAPTION, Ui.DIM, 2)
        col.chips(Timetable.DAYS, days.map { it - 1 }.toSet(), true) { sel ->
            days.clear()
            days.addAll(sel.map { it + 1 })
        }

        col.label("Time", Type.LABEL, Ui.TEXT, 20).bold()
        val times = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        val startBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val endBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        lateinit var endField: TimeField
        val startField = timeField(start) {
            start = it
            if (end <= start) {
                end = minOf(24 * 60 - 1, start + 60)
                endField.set(end)
            }
        }
        endField = timeField(end) { end = it }
        val fieldLp = { LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(4) } }
        startBox.label("Starts", Type.CAPTION, Ui.DIM, 0)
        startBox.addView(startField.view, fieldLp())
        endBox.label("Ends", Type.CAPTION, Ui.DIM, 0)
        endBox.addView(endField.view, fieldLp())
        times.addView(startBox, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        times.addView(endBox, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { leftMargin = dp(12) })
        col.addView(times, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(6) })

        // older versions kept the attendance choice inside the note ("[att]links" / "[manual-att]"),
        // which wiped the room; read those once, then keep note and attendance apart
        val oldNote = first?.note ?: ""
        val legacyMode = when {
            oldNote.startsWith("[manual-att]") -> 1
            oldNote.startsWith("[att]") -> 0
            else -> -1
        }
        val legacyLinks = if (legacyMode == 0) oldNote.removePrefix("[att]").trim() else ""
        val cleanNote = if (legacyMode >= 0) "" else oldNote

        col.label("Name (optional)", Type.LABEL, Ui.TEXT, 20).bold()
        val titleField = col.field(first?.title ?: "", "Lecture, Group A")
        // a UM class's note is only a copy of the UM room and is never shown, so there the box is your room for every week
        val umSlot = first?.takeIf { grp.startsWith("cat-") }
        val oldDays = days.toSet()
        val myRoom = umSlot?.let { Timetable.weeklyRoom(this, it.key) }.orEmpty()
        // a UM class's room is set in Class settings
        var noteField: EditText? = null
        if (umSlot == null) {
            col.label("Room or note (optional)", Type.LABEL, Ui.TEXT, 16).bold()
            noteField = col.field(cleanNote, "Hall 3, bring laptop")
        }

        // the rest is asked once, when adding; afterwards it lives in Class settings
        val more = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        if (!editing) col.addView(more)
        more.label("Attendance", Type.LABEL, Ui.TEXT, 20).bold()
        more.label("How is attendance taken for this class?", Type.CAPTION, Ui.DIM, 2)
        // mode: Spectrum link (auto/paste) or manual by lecturer (no link needed)
        // short labels, so the three chips stay one line and line up (ticket SN-KGKUT)
        val attModes = listOf("Spectrum", "Lecturer", "None")
        val modeKeys = listOf("link", "manual", "none")
        var attMode = when {
            legacyMode >= 0 -> legacyMode
            course.isNotEmpty() -> modeKeys.indexOf(Timetable.attMode(this, course)).takeIf { it >= 0 } ?: 0
            else -> 0
        }
        val attLinks = legacyLinks.ifEmpty { if (course.isNotEmpty()) Timetable.userAttLinkRaw(this, course) else "" }
        lateinit var attLinksField: EditText
        lateinit var markBox: LinearLayout
        more.chips(attModes, setOf(attMode), false) { sel ->
            attMode = sel.firstOrNull() ?: 2
            attLinksField.visibility = if (attMode == 0) android.view.View.VISIBLE else android.view.View.GONE
            markBox.visibility = attLinksField.visibility
        }
        more.label("Spectrum: the app finds the page. Lecturer: marked in class, no link.", Type.CAPTION, Ui.DIM, 6)
        // only for Spectrum, so it sits under the choice
        attLinksField = more.field(attLinks, "Extra attendance links, one per line (optional)")
        attLinksField.visibility = if (attMode == 0) android.view.View.VISIBLE else android.view.View.GONE
        markBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; visibility = attLinksField.visibility }
        more.addView(markBox)
        val mark = courseMarkSwitch(markBox, course)
        val auto = autoSwitch(markBox, mark, Attendance.autoChosen(this, course))
        // until you touch them, they show the typed course's own setting
        courseTyped = {
            if (!mark.touched) mark.show(Attendance.chosen(this, course))
            if (!auto.touched) auto.show(Attendance.autoChosen(this, course))
        }

        // own entries have one slot per day ("m:grp:day"); the first one's value stands for the entry
        val modePicked = usualMode(more, "m:$grp:${days.minOrNull() ?: 1}")
        val stopPicked = busStopPicker(more, course)

        more.label("Colour", Type.LABEL, Ui.TEXT, 20).bold()
        more.label("One colour per course, so every class of the same course looks the same.", Type.CAPTION, Ui.DIM, 2)
        setSwatch = more.swatches(colourIdx) { colourIdx = it; colourTouched = true }

        // what the form holds, to tell an untouched form from one with changes
        val state = { listOf(courseField.text.toString().trim(), kindIdx, days.sorted(), start, end, titleField.text.toString().trim(),
            noteField?.text.toString().trim(), attMode, attLinksField.text.toString().trim(), modePicked(), stopPicked(), colourIdx, mark.view.isChecked, auto.view.isChecked).toString() }
        val initial = state()
        unsaved = { state() != initial }

        lateinit var save: () -> Unit
        col.btn("Save", Emphasis.PRIMARY) {
            val code = normCourse(courseField.text.toString())
            when {
                code.isEmpty() -> toast("Enter a course code, for example WIA2010")
                days.isEmpty() -> toast("Choose at least one day")
                end <= start -> toast("The end time must be after the start time")
                else -> {
                    // another class at the same time: say which, and let you save anyway
                    val hit = Timetable.clashes(Timetable.all(this), days, start, end, if (editing) grp else "")
                    if (hit.isEmpty()) save()
                    else this.appDialog()
                        .setTitle("Clashes with another class")
                        .setMessage("At the same time as " + hit.take(3).joinToString("; ") { Timetable.clashText(it) } + ".")
                        .setPositiveButton("Change time", null)
                        .setNegativeButton("Save anyway") { _, _ -> save() }
                        .show()
                }
            }
        }
        save = {
            val code = normCourse(courseField.text.toString())
            run {
                run {
                    val g = if (editing) grp else Timetable.newGroup()
                    val typed = noteField?.text?.toString()?.trim() ?: cleanNote
                    val newDays = days - oldDays
                    // a day added to an entry takes the online / in person choice of the others
                    val mode = if (editing) getSharedPreferences("timetable", MODE_PRIVATE).getString("cmode:m:$grp:${oldDays.min()}", "").orEmpty()
                        else modePicked()
                    Timetable.saveManual(
                        this, g, code, titleField.text.toString().trim(),
                        days, start, end, kinds[kindIdx], typed,
                    )
                    (if (editing) newDays else days).forEach { d -> Timetable.setClassMode(this, "m:$g:$d", null, mode) }
                    // your weekly room of a UM class goes along to a day the class was not on
                    if (myRoom.isNotEmpty()) for (s in Timetable.manualGroup(this, g).filter { it.day in newDays }) {
                        val ts = Timetable.shownDate(s).atTime(s.start / 60, s.start % 60).atZone(zone()).toEpochSecond()
                        Timetable.setRoom(this, code, ts, myRoom, true, s)
                        Timetable.setClassMode(this, s.key, null, mode)
                    }
                    if (!editing) {
                        Timetable.setAttMode(this, code, modeKeys[attMode])
                        if (attMode == 0) saveMark(code, mark, auto)
                        // pasted links feed the same resolver as the Attendance buttons everywhere
                        if (attMode == 0) Timetable.setAttendanceLink(this, code, attLinksField.text.toString().trim())
                        Timetable.setBusStop(this, code, stopPicked())
                    } else if (legacyMode >= 0) {
                        // an old note held the attendance choice: keep it now the note is written without it
                        Timetable.setAttMode(this, code, modeKeys[legacyMode])
                        if (legacyMode == 0) Timetable.setAttendanceLink(this, code, legacyLinks)
                    }

                    if (colourTouched || Timetable.colourIndexOrNull(this, code) == null) {
                        Timetable.setColourIndex(this, code, colourIdx)
                    }
                    Timetable.changed(this)
                    done()
                }
            }
        }
    }

    // ------------------------------------------------------------ helpers
    /** "Mark me present" for the whole course, saved with the form. */
    private fun courseMarkSwitch(col: LinearLayout, course: String): MarkSwitch = markSwitch(
        col, "Offer Mark me present",
        "A button on the class reminder that signs your attendance, for every class of this course." +
            if (SlotKind.values().any { ClassRemind.sign(this, course, it) }) "" else " Your attendance reminders are off (Settings → Default for all classes), so none are sent.",
        Attendance.chosen(this, course),
    )

    private fun saveMark(course: String, mark: MarkSwitch, auto: MarkSwitch) {
        // goes off with the switch above, so turning that one on again never brings it back unasked
        if (mark.touched || auto.touched)
            Attendance.setAuto(this, course, auto.view.isChecked && mark.view.isChecked && !mark.checking)
        if (!mark.touched) return   // untouched: the course keeps following the switch in Settings
        if (mark.checking) toast("Still checking Spectrum, so Mark me present stays off.")
        Attendance.setOn(this, course, mark.view.isChecked && !mark.checking)
    }

    /**
     * "Nearest bus stop" for the UM shuttle (Home's bus line and the leave-by alert): Auto = the guess from the
     * course code. Returns a getter for the chosen place id ("" = Auto), read when saving.
     */
    private fun busStopPicker(col: LinearLayout, course: String): () -> String {
        val places = Shuttle.placesForPicker(this)
        val guess = ShuttleModel.guessPlace(Shuttle.data(this), course)
        col.label("Nearest bus stop", Type.LABEL, Ui.TEXT, 20).bold()
        col.label("Where this course's classes are, for the UM shuttle on Home and the leave-by alert. Applies to every class of the course.", Type.CAPTION, Ui.DIM, 2)
        var picked = if (course.isNotEmpty()) Timetable.busStop(this, course) else ""
        // the same searchable picker as the Shuttle screen (short names like FSKTM, KK12)
        val auto = "Auto" + (guess?.let { " (${it.name})" } ?: " (not known)")
        col.addView(pickerField(places.firstOrNull { it.id == picked }?.label() ?: auto, "Nearest bus stop", none = auto, selected = picked) { id -> picked = id },
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(6) })
        return { picked }
    }

    /**
     * "Usually": this class online or in person every week, whatever the course is set to (a tutorial in person while
     * the lecture stays online). The same value as Every week in the Timetable popup. Returns a getter, read on Save.
     */
    private fun usualMode(col: LinearLayout, key: String): () -> String {
        val modes = listOf("", "online", "inperson")
        val now = getSharedPreferences("timetable", MODE_PRIVATE).getString("cmode:$key", "") ?: ""
        var picked = now
        col.label("Usually", Type.LABEL, Ui.TEXT, 20).bold()
        col.label("Online or in person every week. Course = as set in the class's settings. For one week only, tap the class in Timetable.", Type.CAPTION, Ui.DIM, 2)
        col.chips(listOf("Course", "Online", "In person"), setOf(modes.indexOf(now).coerceAtLeast(0)), false) { sel ->
            picked = modes[sel.firstOrNull() ?: 0]
        }
        return { picked }
    }

    private fun normCourse(s: String) = s.trim().uppercase(Locale.ROOT)

    private fun toast(m: String) = Toast.makeText(this, m, Toast.LENGTH_SHORT).show()
}
