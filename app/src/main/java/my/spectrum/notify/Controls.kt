package my.spectrum.notify

import android.app.AlertDialog
import android.app.DatePickerDialog
import android.app.TimePickerDialog
import android.content.Context
import android.content.DialogInterface
import android.content.res.ColorStateList
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.InsetDrawable
import android.graphics.drawable.RippleDrawable
import android.text.SpannableString
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import android.text.style.RelativeSizeSpan
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.ArrayAdapter
import android.widget.CheckBox
import android.widget.CompoundButton
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ListAdapter
import android.widget.RadioButton
import android.widget.Switch
import android.widget.TextView
import java.time.LocalDate

// The one home of the shared controls: the dialog, the button, the field, the choice row, the ticks and the pickers.
// (The chip and the bottom sheet are in Ui.kt: Context.chip and Activity.showSheet.)

// ---------------------------------------------------------------- dialogs

/**
 * Every dialog of the app starts here: the system's AlertDialog, drawn like the app's sheets (22 corners, one outline,
 * the app's font, buttons and list rows). create() and show() both return the dialog, so a click handler set after
 * show() still keeps it open on a bad entry.
 */
fun Context.appDialog(): AlertDialog.Builder = AppDialogBuilder(this)

private class AppDialogBuilder(c: Context) : AlertDialog.Builder(c, Ui.dialogTheme) {
    override fun create(): AlertDialog = super.create().also {
        it.create()   // builds the title, message and buttons now, so they can be dressed before it shows
        it.dress()
    }

    override fun setItems(items: Array<out CharSequence>, listener: DialogInterface.OnClickListener?): AlertDialog.Builder =
        setAdapter(rows(context, items, radio = false), listener)

    override fun setSingleChoiceItems(items: Array<out CharSequence>, checkedItem: Int, listener: DialogInterface.OnClickListener?): AlertDialog.Builder =
        setSingleChoiceItems(rows(context, items, radio = true), checkedItem, listener)

    /** A dialog's list in the app's type: choice rows when one is ticked, plain rows otherwise. */
    private fun rows(c: Context, items: Array<out CharSequence>, radio: Boolean): ListAdapter =
        object : ArrayAdapter<CharSequence>(c, 0, items) {
            override fun hasStableIds() = true
            override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
                val row: TextView = if (radio) context.choiceRow(items[position]).apply { isClickable = false; isFocusable = false }
                    else context.tv(items[position], Type.BODY_L, Ui.TEXT).apply {
                        gravity = Gravity.CENTER_VERTICAL
                        minHeight = context.dp(Ui.touch(48))
                    }
                row.setPadding(context.dp(24), context.dp(6), context.dp(24), context.dp(6))
                return row
            }
        }
}

private fun AlertDialog.dress() {
    val c = context
    window?.setBackgroundDrawable(InsetDrawable(roundBg(Ui.RAISED, Ui.RAISED_BORDER, c, Radius.SHEET), c.dp(16)))
    val font = c.resources.getFont(R.font.atkinson)
    findViewById<TextView>(c.resources.getIdentifier("alertTitle", "id", "android"))?.apply {
        setTypeface(font, Typeface.BOLD)
        textSize = Type.TITLE * Ui.fontScale
        setTextColor(Ui.TEXT)
        isSingleLine = false
    }
    findViewById<TextView>(android.R.id.message)?.apply {
        typeface = font
        textSize = Type.BODY_L * Ui.fontScale
        setTextColor(Ui.TEXT)
    }
    keepButtonsWhole()
    val save = getButton(AlertDialog.BUTTON_POSITIVE) ?: return
    dressButtons()
    (save.layoutParams as? ViewGroup.MarginLayoutParams)?.marginStart = c.dp(8)
    // the filled button's edge sits at the 24 of the title and the body; a plain word has its own 12
    (save.parent as? View)?.setPadding(c.dp(12), c.dp(8), c.dp(24), c.dp(18))
}

/**
 * With tall content the system's dialog shrinks the button bar to its minimum, which cuts stacked buttons off. The bar's
 * own height becomes that minimum, so the content scrolls instead.
 */
private fun AlertDialog.keepButtonsWhole() {
    val panel = findViewById<View>(context.resources.getIdentifier("buttonPanel", "id", "android")) as? ViewGroup ?: return
    panel.getChildAt(0)?.addOnLayoutChangeListener { bar, _, _, _, _, _, _, _, _ ->
        if (panel.minimumHeight != bar.height) {
            panel.minimumHeight = bar.height
            panel.post { panel.requestLayout() }
        }
    }
}

private fun AlertDialog.dressButtons() {
    val font = context.resources.getFont(R.font.atkinson)
    for (which in listOf(AlertDialog.BUTTON_POSITIVE, AlertDialog.BUTTON_NEGATIVE, AlertDialog.BUTTON_NEUTRAL)) {
        val b = getButton(which) ?: continue
        b.typeface = font
        b.asButton(if (which == AlertDialog.BUTTON_POSITIVE) Emphasis.PRIMARY else Emphasis.TERTIARY)
    }
}

// ---------------------------------------------------------------- a card over the page

/**
 * While [over] is up, TalkBack and the keyboard do not reach the rest of this group, except [keep] (the control the guide
 * asks you to press). Returns what puts everything back as it was.
 */
internal fun ViewGroup.holdBack(over: View, keep: View? = null): () -> Unit {
    val undo = ArrayList<() -> Unit>()
    fun hold(v: View) {
        if (v === over || v === keep) return
        var up = keep?.parent
        while (up != null && up !== v) up = up.parent
        if (up != null) { val g = v as ViewGroup; for (i in 0 until g.childCount) hold(g.getChildAt(i)); return }
        val said = v.importantForAccessibility
        val focusable = v.focusable
        val inside = (v as? ViewGroup)?.descendantFocusability
        v.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        v.focusable = View.NOT_FOCUSABLE
        (v as? ViewGroup)?.descendantFocusability = ViewGroup.FOCUS_BLOCK_DESCENDANTS
        undo += {
            v.importantForAccessibility = said
            v.focusable = focusable
            if (inside != null) (v as ViewGroup).descendantFocusability = inside
        }
    }
    for (i in 0 until childCount) hold(getChildAt(i))
    return { undo.forEach { it() } }
}

/** Keyboard and TalkBack focus to this card. */
internal fun View.takeFocus() {
    requestFocus()
    performAccessibilityAction(AccessibilityNodeInfo.ACTION_ACCESSIBILITY_FOCUS, null)
}

// ---------------------------------------------------------------- button

/** The one button look, on any TextView or Button: 48dp (56 with Big touch), 8 corners, bold 14. */
fun TextView.asButton(emphasis: Emphasis, accent: Int = if (emphasis == Emphasis.PRIMARY) Ui.SIGNAL else Ui.CYAN) {
    val c = context
    val ink = if (emphasis == Emphasis.PRIMARY) onFill(accent) else accent
    isAllCaps = false
    stateListAnimator = null
    textSize = Type.BODY * Ui.fontScale
    setTypeface(typeface, Typeface.BOLD)
    setTextColor(ink)
    gravity = Gravity.CENTER
    // grows with its text: a label that wraps at large text was cut in half by a fixed height (B6)
    minHeight = c.dp(Ui.touch(48)); minimumHeight = c.dp(Ui.touch(48))
    minWidth = c.dp(Ui.touch(48)); minimumWidth = c.dp(Ui.touch(48))
    val side = c.dp(if (emphasis == Emphasis.TERTIARY) 12 else 18)
    setPadding(side, c.dp(6), side, c.dp(6))
    background = GradientDrawable().apply {
        cornerRadius = c.dp(Radius.SM).toFloat()
        when (emphasis) {
            Emphasis.PRIMARY -> setColor(accent)
            Emphasis.SECONDARY -> { setColor(0); setStroke(c.outline(), accent) }
            Emphasis.TERTIARY -> setColor(0)
        }
    }
    foreground = RippleDrawable(
        ColorStateList.valueOf(Ui.tint(ink, 60)), null,
        GradientDrawable().apply { cornerRadius = c.dp(Radius.SM).toFloat(); setColor(0xFFFFFFFF.toInt()) },
    )
}

// ---------------------------------------------------------------- text

/** Bold in the view's own font (setTypeface with no family falls back to the system's). */
fun <T : TextView> T.bold(): T = apply { setTypeface(typeface, Typeface.BOLD) }

// ---------------------------------------------------------------- field

/** The one text box: outlined, 8 corners, 48dp (56 with Big touch). */
fun Context.editText(): EditText = EditText(this).apply {
    setTextColor(Ui.TEXT)
    setHintTextColor(Ui.DIM)
    textSize = Type.BODY_L * Ui.fontScale
    background = rippleBg(Ui.BAR, Ui.BORDER_STRONG, this@editText)
    // the view-level minimum too: a later setSingleLine() drops the TextView one (A7)
    minHeight = dp(Ui.touch(48)); minimumHeight = dp(Ui.touch(48))
    setPadding(dp(12), dp(10), dp(12), dp(10))
}

// ---------------------------------------------------------------- choices and ticks

private fun states(on: Int, off: Int) = ColorStateList(
    arrayOf(intArrayOf(-android.R.attr.state_enabled), intArrayOf(android.R.attr.state_checked), intArrayOf()),
    intArrayOf(Ui.tint(Ui.DIM, 0x60), on, off),
)

/** One choice of several: the ring and the words, with an optional small second line [sub]. */
fun Context.choiceRow(words: CharSequence, sub: String = "", ringAtEnd: Boolean = false): RadioButton = RadioButton(this).apply {
    id = View.generateViewId()
    text = if (sub.isEmpty()) words else SpannableString("$words\n$sub").apply {
        setSpan(RelativeSizeSpan(Type.LABEL / Type.BODY_L), words.length + 1, length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        setSpan(ForegroundColorSpan(Ui.DIM), words.length + 1, length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
    }
    textSize = Type.BODY_L * Ui.fontScale
    setTextColor(Ui.TEXT)
    gravity = Gravity.CENTER_VERTICAL
    minHeight = dp(Ui.touch(48)); minimumHeight = dp(Ui.touch(48))
    setPadding(0, dp(6), 0, dp(6))
    buttonDrawable = null
    val ring = obtainStyledAttributes(intArrayOf(android.R.attr.listChoiceIndicatorSingle))
    val mark = ring.getDrawable(0)?.mutate()
    ring.recycle()
    setCompoundDrawablesRelativeWithIntrinsicBounds(mark.takeUnless { ringAtEnd }, null, mark.takeIf { ringAtEnd }, null)
    compoundDrawablePadding = dp(14)
    compoundDrawableTintList = states(Ui.CYAN, Ui.DIM)
}

/** Switches, tick boxes and rings in the theme's colour, not the phone's. */
private fun <T : CompoundButton> T.themed(): T = apply {
    if (this is Switch) {
        thumbTintList = states(Ui.CYAN, Ui.DIM)
        trackTintList = states(Ui.tint(Ui.CYAN, 0x80), Ui.tint(Ui.DIM, 0x60))
    } else buttonTintList = states(Ui.CYAN, Ui.DIM)
}

fun Context.appSwitch(): Switch = Switch(this).themed()
fun Context.appCheckBox(): CheckBox = CheckBox(this).themed()

/** A row or tile that is one of several: the chosen one is tinted and ringed 3dp. */
fun Context.pickedBg(on: Boolean, fill: Int = Ui.BAR): GradientDrawable =
    roundBg(if (on) blend(Ui.CYAN, fill, 0x22) else fill, if (on) Ui.CYAN else Ui.BORDER, this, Radius.MD).apply {
        if (on) setStroke(dp(3), Ui.CYAN)
    }

// ---------------------------------------------------------------- date and time

/** The system's date picker in the app's light or dark, not the phone's. */
fun Context.datePicker(initial: LocalDate, onPick: (LocalDate) -> Unit): DatePickerDialog =
    DatePickerDialog(this, Ui.dialogTheme, { _, y, m, d -> onPick(LocalDate.of(y, m + 1, d)) },
        initial.year, initial.monthValue - 1, initial.dayOfMonth).apply { setOnShowListener { dressButtons() } }

/** The 24-hour clock, the same way; [onPick] gets minutes from midnight. */
fun Context.timePicker(minutes: Int, onPick: (Int) -> Unit): TimePickerDialog =
    TimePickerDialog(this, Ui.dialogTheme, { _, h, m -> onPick(h * 60 + m) }, minutes / 60, minutes % 60, true).apply { setOnShowListener { dressButtons() } }
