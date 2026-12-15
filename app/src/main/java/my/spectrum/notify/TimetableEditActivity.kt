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
 * Add or edit one class.
 *  - New / own entry: course, name, type, days, start and end time, room or note, colour.
 *  - Class learned from Spectrum: the time comes from Spectrum so it is shown read-only;
 *    you can change its type and the course colour, or remove it from your timetable.
 */
class TimetableEditActivity : BaseActivity() {
    companion object {
        const val EXTRA_GRP = "grp"   // id of one of your own entries
        const val EXTRA_KEY = "key"   // key of a class learned from Spectrum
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
        val key = intent.getStringExtra(EXTRA_KEY) ?: ""
        val own = if (grp.isNotEmpty()) Timetable.manualGroup(this, grp) else emptyList()
        val learned = if (key.isNotEmpty()) Timetable.all(this, null).firstOrNull { it.key == key } else null
        if ((grp.isNotEmpty() && own.isEmpty()) || (key.isNotEmpty() && learned == null)) {
            finish()
            return
        }
        if (learned != null) buildLearned(learned) else buildOwn(grp, own)
    }

    private fun kindIndex(k: SlotKind) = maxOf(0, kinds.indexOf(k))

    /** Something typed or picked that is not saved yet (Add / Edit class); back asks before throwing it away. */
    private var unsaved: () -> Boolean = { false }
    private var leaving = false

    override fun finish() {
        if (!leaving && unsaved()) {
            android.app.AlertDialog.Builder(this, Ui.dialogTheme)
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

    // ------------------------------------------------------------ own entries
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

        // course code, with the courses already in the timetable as quick picks
        col.label("Course code", Type.LABEL, Ui.TEXT, 16).setTypeface(null, android.graphics.Typeface.BOLD)
        col.label("For example WIA2010. Pick one below, or type a new one.", Type.CAPTION, Ui.DIM, 2)
        val courseField = col.field(course, "WIA2010")
        courseField.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, st: Int, c: Int, a: Int) {}
            override fun onTextChanged(s: CharSequence?, st: Int, b: Int, c: Int) {}
            override fun afterTextChanged(s: Editable?) {
                course = normCourse(s?.toString() ?: "")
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

        col.label("Type", Type.LABEL, Ui.TEXT, 20).setTypeface(null, android.graphics.Typeface.BOLD)
        col.chips(kindLabels, setOf(kindIdx), false) { kindIdx = it.first() }

        col.label("Days", Type.LABEL, Ui.TEXT, 20).setTypeface(null, android.graphics.Typeface.BOLD)
        col.label("Choose every day this class happens at the same time.", Type.CAPTION, Ui.DIM, 2)
        col.chips(Timetable.DAYS, days.map { it - 1 }.toSet(), true) { sel ->
            days.clear()
            days.addAll(sel.map { it + 1 })
        }

        col.label("Time", Type.LABEL, Ui.TEXT, 20).setTypeface(null, android.graphics.Typeface.BOLD)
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

        col.label("Name (optional)", Type.LABEL, Ui.TEXT, 20).setTypeface(null, android.graphics.Typeface.BOLD)
        val titleField = col.field(first?.title ?: "", "Lecture, Group A")
        col.label("Room or note (optional)", Type.LABEL, Ui.TEXT, 16).setTypeface(null, android.graphics.Typeface.BOLD)
        val noteField = col.field(cleanNote, "Hall 3, bring laptop")

        col.label("Attendance", Type.LABEL, Ui.TEXT, 20).setTypeface(null, android.graphics.Typeface.BOLD)
        col.label("How is attendance taken for this class?", Type.CAPTION, Ui.DIM, 2)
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
        col.chips(attModes, setOf(attMode), false) { sel ->
            attMode = sel.firstOrNull() ?: 2
            attLinksField.visibility = if (attMode == 0) android.view.View.VISIBLE else android.view.View.GONE
        }
        col.label("Spectrum: the app finds the page. Lecturer: marked in class, no link.", Type.CAPTION, Ui.DIM, 6)
        // only for Spectrum, so it sits under the choice
        attLinksField = col.field(attLinks, "Extra attendance links, one per line (optional)")
        attLinksField.visibility = if (attMode == 0) android.view.View.VISIBLE else android.view.View.GONE

        // own entries have one slot per day ("m:grp:day"); the first one's value stands for the entry
        val modePicked = usualMode(col, "m:$grp:${days.minOrNull() ?: 1}")
        val stopPicked = busStopPicker(col, course)

        col.label("Colour", Type.LABEL, Ui.TEXT, 20).setTypeface(null, android.graphics.Typeface.BOLD)
        col.label("One colour per course, so every class of the same course looks the same.", Type.CAPTION, Ui.DIM, 2)
        setSwatch = col.swatches(colourIdx) { colourIdx = it; colourTouched = true }

        // what the form holds, to tell an untouched form from one with changes
        val state = { listOf(courseField.text.toString().trim(), kindIdx, days.sorted(), start, end, titleField.text.toString().trim(),
            noteField.text.toString().trim(), attMode, attLinksField.text.toString().trim(), modePicked(), stopPicked(), colourIdx).toString() }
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
                    else android.app.AlertDialog.Builder(this, Ui.dialogTheme)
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
                    Timetable.saveManual(
                        this, g, code, titleField.text.toString().trim(),
                        days, start, end, kinds[kindIdx], noteField.text.toString().trim(),
                    )
                    days.forEach { d -> Timetable.setClassMode(this, "m:$g:$d", null, modePicked()) }
                    Timetable.setAttMode(this, code, modeKeys[attMode])
                    // pasted links feed the same resolver as the Attendance buttons everywhere
                    if (attMode == 0) Timetable.setAttendanceLink(this, code, attLinksField.text.toString().trim())
                    Timetable.setBusStop(this, code, stopPicked())

                    if (colourTouched || Timetable.colourIndexOrNull(this, code) == null) {
                        Timetable.setColourIndex(this, code, colourIdx)
                    }
                    Timetable.changed(this)
                    done()
                }
            }
        }
        if (editing) {
            dangerBtn(col, "Delete this class") {
                android.app.AlertDialog.Builder(this, Ui.dialogTheme)
                    .setTitle("Delete this class?")
                    .setMessage("It will be removed from your timetable. You can add it again, but you will have to re-enter the times.")
                    .setPositiveButton("Delete") { _, _ ->
                        Timetable.deleteManual(this, grp)
                        Timetable.changed(this)
                        done()
                    }
                    .setNegativeButton("Keep", null)
                    .show()
            }
        }
    }

    // ------------------------------------------------------------ classes learned from Spectrum
    private fun buildLearned(s: Slot) {
        val col = screen("Class details")
        var kindIdx = kindIndex(s.kind)
        var colourIdx = Timetable.colourIndexOrNull(this, s.course) ?: Timetable.nextColourIndex(this)
        // s already carries any time override; Spectrum's own time is in the key "course|day|start|end"
        val keyParts = s.key.split("|")
        val specStart = keyParts.getOrNull(2)?.toIntOrNull() ?: s.start
        val specEnd = keyParts.getOrNull(3)?.toIntOrNull() ?: s.end

        col.label(s.course, Type.HEADLINE, Timetable.colours(this, setOf(s.course))[s.course] ?: Ui.TEXT, 8).setTypeface(null, android.graphics.Typeface.BOLD)
        col.label(
            "${Timetable.DAY_FULL[s.day - 1]}, ${Timetable.fmtMin(specStart)} – ${Timetable.fmtMin(specEnd)}" +
                (if (specStart != s.start || specEnd != s.end) "  (yours: ${Timetable.fmtMin(s.start)} – ${Timetable.fmtMin(s.end)})" else "") +
                if (s.title.isNotEmpty()) "\n${s.title}" else "",
            Type.BODY_L, Ui.TEXT, 4,
        )
        col.label("This class comes from Spectrum. You can override its time and meeting link below.", Type.CAPTION, Ui.DIM, 6)

        // time override (the Spectrum event may cover all sessions; yours may differ)
        val ov = Timetable.timeOverride(this, s.key)
        col.label("Time override", Type.LABEL, Ui.TEXT, 20).setTypeface(null, android.graphics.Typeface.BOLD)
        col.label("Only if your session time differs from what Spectrum lists. Leave untouched to follow Spectrum.", Type.CAPTION, Ui.DIM, 2)
        val times = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        val startBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val endBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        var newStart = ov?.first ?: specStart
        var newEnd = ov?.second ?: specEnd
        lateinit var endOvField: TimeField
        val startOvField = timeField(newStart) {
            newStart = it
            if (newEnd <= it) { newEnd = minOf(24 * 60 - 1, it + 60); endOvField.set(newEnd) }
        }
        endOvField = timeField(newEnd) { newEnd = it }
        startBox.label("Starts", Type.CAPTION, Ui.DIM, 0)
        startBox.addView(startOvField.view, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(4) })
        endBox.label("Ends", Type.CAPTION, Ui.DIM, 0)
        endBox.addView(endOvField.view, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(4) })
        times.addView(startBox, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        times.addView(endBox, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { leftMargin = dp(12) })
        col.addView(times, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(6) })

        // both fields start with the link this class uses now (yours, else the app's pick), the same as its buttons
        val preferLec = when (s.kind) { SlotKind.LECTURE -> true; SlotKind.TUTORIAL -> false; else -> Checker.preferLecOf(s.title) }
        val attKind = if (!AttendancePicker.hasBothKinds(this, s.course)) "" else when (preferLec) { true -> "lec"; false -> "tut"; null -> "" }
        val cid = Courses.all(this).firstOrNull { it.code.equals(s.course, true) }?.id ?: 0L
        val links = Links.linksForCourse(
            this, s.course, cid, Links.groupTokens(s.title + " " + s.note), preferLec, s.day, s.start, s.end,
        )
        val shownMeeting = links.first
        var shownAtt = links.second

        col.label("Attendance link", Type.LABEL, Ui.TEXT, 20).setTypeface(null, android.graphics.Typeface.BOLD)
        col.label("The page the Attendance button opens. Paste another to replace it, or clear to let the app choose.", Type.CAPTION, Ui.DIM, 2)
        val attLinkField = col.field(shownAtt, "https://…/mod/attendance/view.php?id=…")
        // the same chooser as the pencil on the Timetable card; it saves at once, so the field just shows the result
        if (cid > 0L) col.btn("Choose from the course's pages", Emphasis.SECONDARY) {
            AttendancePicker.open(this, s.course, cid, attKind) {
                shownAtt = Timetable.attFor(this, s.course, preferLec).ifEmpty { Links.attendanceUrl(this, cid, preferLec) }
                attLinkField.setText(shownAtt)
            }
        }

        col.label("Meeting link", Type.LABEL, Ui.TEXT, 20).setTypeface(null, android.graphics.Typeface.BOLD)
        col.label("The link Join class opens. Paste another to replace it, or clear to let the app choose.", Type.CAPTION, Ui.DIM, 2)
        val mlinkField = col.field(shownMeeting, "https://teams.microsoft.com/…")

        col.label("Type", Type.LABEL, Ui.TEXT, 24).setTypeface(null, android.graphics.Typeface.BOLD)
        col.label(
            if (s.kind == SlotKind.CLASS) "Spectrum did not say whether this is a lecture, tutorial or lab. Choose one if you know."
            else "Spotted from the class name on Spectrum. Change it if it is wrong.",
            Type.CAPTION, Ui.DIM, 2,
        )
        col.chips(kindLabels, setOf(kindIdx), false) { kindIdx = it.first() }

        val modePicked = usualMode(col, s.key)
        val stopPicked = busStopPicker(col, s.course)

        col.label("Colour", Type.LABEL, Ui.TEXT, 20).setTypeface(null, android.graphics.Typeface.BOLD)
        col.label("Applies to every ${s.course} class.", Type.CAPTION, Ui.DIM, 2)
        col.swatches(colourIdx) { colourIdx = it }

        col.btn("Save") {
            if (newEnd <= newStart) {
                toast("The end time must be after the start time")
                return@btn
            }
            Timetable.setKind(this, s.key, kinds[kindIdx])
            Timetable.setColourIndex(this, s.course, colourIdx)
            Timetable.setBusStop(this, s.course, stopPicked())
            Timetable.setClassMode(this, s.key, null, modePicked())
            // write overrides only when they differ from Spectrum's values
            val hasChanged = newStart != specStart || newEnd != specEnd
            if (hasChanged) Timetable.setTimeOverride(this, s.key, newStart, newEnd)
            else Timetable.clearTimeOverride(this, s.key)
            // saved only when edited, so an untouched field keeps following the app's pick
            val m = mlinkField.text.toString().trim()
            if (m != shownMeeting) Timetable.setMeetingLink(this, s.course, m, attKind)
            val a = attLinkField.text.toString().trim()
            if (a != shownAtt) Timetable.setAttFor(this, s.course, attKind, a)
            Timetable.changed(this)   // the class alarm moves with the new time right away
            finish()
        }
        if (Timetable.timeOverride(this, s.key) != null || Timetable.meetingLinkOf(this, s.course, preferLec).isNotEmpty() ||
            Timetable.attFor(this, s.course, preferLec).isNotEmpty()
        ) {
            dangerBtn(col, "Reset to Spectrum values") {
                Timetable.clearTimeOverride(this, s.key)
                Timetable.setMeetingLink(this, s.course, "")
                Timetable.setAttFor(this, s.course, "", "")   // also clears the lecture / tutorial choices
                // a link pasted in the Location dialog (pre-0.25.1) would otherwise come back as the override
                if (Timetable.locationOf(this, s.course).startsWith("online:")) Timetable.setLocation(this, s.course, "online:")
                Timetable.changed(this)
                finish()
            }
        }
        dangerBtn(col, "Remove from my timetable") {
            Timetable.hide(this, s.key)
            Timetable.justHidden = s.key   // the Timetable screen offers Undo when it comes back
            Timetable.changed(this)
            finish()
        }
        col.label("You can undo this right after, or bring removed classes back from the Timetable screen.", Type.CAPTION, Ui.DIM, 6)
    }

    // ------------------------------------------------------------ helpers
    /**
     * "Nearest bus stop" for the UM shuttle (Home's bus line and the leave-by alert): Auto = the guess from the
     * course code. Returns a getter for the chosen place id ("" = Auto), read when saving.
     */
    private fun busStopPicker(col: LinearLayout, course: String): () -> String {
        val places = Shuttle.placesForPicker(this)
        val guess = ShuttleModel.guessPlace(Shuttle.data(this), course)
        col.label("Nearest bus stop", Type.LABEL, Ui.TEXT, 20).setTypeface(null, android.graphics.Typeface.BOLD)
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
        col.label("Usually", Type.LABEL, Ui.TEXT, 20).setTypeface(null, android.graphics.Typeface.BOLD)
        col.label("Online or in person every week. Course = as set in Settings → Online or in person. For one week only, tap the class in Timetable.", Type.CAPTION, Ui.DIM, 2)
        col.chips(listOf("Course", "Online", "In person"), setOf(modes.indexOf(now).coerceAtLeast(0)), false) { sel ->
            picked = modes[sel.firstOrNull() ?: 0]
        }
        return { picked }
    }

    private fun normCourse(s: String) = s.trim().uppercase(Locale.ROOT)

    private fun toast(m: String) = Toast.makeText(this, m, Toast.LENGTH_SHORT).show()

    private fun dangerBtn(col: LinearLayout, text: String, onClick: () -> Unit) {
        val b = col.btn(text, onClick)
        b.setTextColor(Ui.RED)
        b.background = roundBg(Ui.BAR, Ui.RED, this, Radius.PILL)
    }
}
