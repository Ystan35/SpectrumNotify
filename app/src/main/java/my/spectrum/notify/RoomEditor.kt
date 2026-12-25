package my.spectrum.notify

import android.app.Activity
import android.app.AlertDialog
import android.text.InputFilter
import android.widget.LinearLayout
import android.widget.RadioGroup
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * The one room editor, from Home's class panel and the Timetable popup: the room of [code]'s class at [ts] ([s] = its
 * timetable slot, if it is on it), for that date only or for every week. [after] redraws once saved or undone.
 */
fun Activity.editRoom(
    code: String, ts: Long, s: Slot? = Timetable.slotAt(this, code, ts), everyWeekFirst: Boolean = false, after: () -> Unit,
) {
    val date = localDt(ts).toLocalDate()
    val day = date.format(DateTimeFormatter.ofPattern("EEE d MMM", Locale.ENGLISH))
    val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(24), dp(4), dp(24), 0) }
    val field = box.field(if (s != null) Timetable.roomOf(this, s, date) else Timetable.roomAt(this, code, ts), "Room, e.g. DK2")
    field.filters = arrayOf(InputFilter.LengthFilter(Timetable.ROOM_MAX))
    field.setSelectAllOnFocus(true)
    val um = Timetable.listedRoom(this, code, ts, s)
    if (um.isNotEmpty()) box.label("UM timetable: $um", Type.LABEL, Ui.DIM, 6)
    var everyWeek = everyWeekFirst
    val one = choiceRow("This class only", day).apply { contentDescription = "This class only ($day)" }
    val every = choiceRow("Every week")
    box.addView(RadioGroup(this).apply {
        val wide = { RadioGroup.LayoutParams(RadioGroup.LayoutParams.MATCH_PARENT, RadioGroup.LayoutParams.WRAP_CONTENT) }
        addView(one, wide()); addView(every, wide())
        check(if (everyWeekFirst) every.id else one.id)
        setOnCheckedChangeListener { _, id -> everyWeek = id == every.id }
    })

    fun save(room: String?) {
        val undo = Timetable.setRoom(this, code, ts, room, everyWeek, s)
        Timetable.changed(this)
        after()
        val scope = if (everyWeek) "every week" else "on $day"
        val now = if (s != null) Timetable.roomOf(this, s, date) else Timetable.roomAt(this, code, ts)
        undoBar(
            when {
                room == null -> "$code uses the UM timetable's room"
                room.isBlank() -> "Your room for $code $scope is cleared"
                else -> "$code is in $now $scope"
            },
        ) { undo(); Timetable.changed(this); after() }
    }

    val dialog = this.appDialog()
        .setTitle("Room for ${Shorts.display(this, code)}")
        .setView(box)
        .setPositiveButton("Save") { _, _ -> save(field.text.toString()) }
        .setNegativeButton("Cancel", null)
    val key = s?.key ?: Timetable.modeKeyAt(this, code, ts)
    if (Timetable.yourRoom(this, key, date).isNotEmpty()) dialog.setNeutralButton("Use the UM timetable's room") { _, _ -> save(null) }
    dialog.show()
    field.requestFocus()
}
