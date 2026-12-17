package my.spectrum.notify

import android.app.Activity
import android.app.TimePickerDialog
import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.graphics.Typeface
import android.net.Uri
import kotlin.math.abs
import android.os.Build
import android.view.MotionEvent
import android.view.View
import android.view.Window
import android.text.InputType
import android.view.Gravity
import android.view.ViewGroup
import android.graphics.drawable.GradientDrawable
import android.widget.Button
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.ArrayAdapter
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast

/** Colours follow the phone's light/dark mode unless Settings > Appearance overrides it.
 *  Call Ui.setup(context) (or Activity.applyBars()) before reading them. */
object Ui {
    var dark = true
    var BG = 0
    var BAR = 0          // card / surface
    var BORDER = 0       // decorative card edges
    var BORDER_STRONG = 0 // edges that ARE the control (inputs, unselected chips): 3:1 or more
    var RAISED = 0       // sheets and pop-ups that sit above a card
    var RAISED_BORDER = 0
    var TEXT = 0
    var DIM = 0
    var CYAN = 0         // interactive accent (links, outlines, selected chips): slate blue
    var SIGNAL = 0       // pale-blue fill: the one primary action on a screen and "now" (deep blue text on it)
    var GREEN = 0
    var RED = 0
    var YELLOW = 0
    var ORANGE = 0
    var PURPLE = 0
    // Slate Horizon: the hero (when the class has no colour of its own) runs blue to deep blue
    // the light stop darkened from #2F6FB5: small white text on it read 4.2:1 (A1)
    val HERO_A = 0xFF285E9B.toInt()
    val HERO_B = 0xFF1B3F6B.toInt()

    /** Multiply every textSize by this (1.0 / 1.2 / 1.4 from Settings > Appearance). */
    @Volatile var fontScale = 1.0f
    /** Minimum touch target in dp (48 normally, 56 with Big touch targets on). */
    @Volatile var touchDp = 48
    /** Set when an appearance choice in the toolbox recreates the screen: the toolbox opens again and says this. */
    @Volatile var reopenToolbox: String? = null
    /** Said after the header toggle redraws the page ("Dark mode"). */
    @Volatile var afterRecreate: String? = null
    /** The page's scroll position kept across that redraw. */
    @Volatile var keepScroll: Int? = null
    /** Fingerprint of the last applied appearance; activities recreate when it changes. */
    @Volatile var look: String = ""

    /** Alert dialogs in the app's colour mode (the plain Dialog_Alert style is always dark). */
    val dialogTheme: Int
        get() = if (touchDp > 48) (if (dark) R.style.AppDialog_Big else R.style.AppDialog_Light_Big)
            else if (dark) R.style.AppDialog else R.style.AppDialog_Light
    init { palette(true, false) }

    /** d = dark mode, hc = Settings > High contrast (brighter text and accents, stronger edges). */
    private fun palette(d: Boolean, hc: Boolean) {
        dark = d
        if (d) {
            // slate night: the Slate Horizon ramp (#1B3F6B deepest) taken down to a page colour
            BG = 0xFF0F1722.toInt(); BAR = 0xFF162231.toInt(); BORDER = 0xFF243246.toInt()
            BORDER_STRONG = 0xFF6483A3.toInt(); RAISED = 0xFF1B2B3E.toInt(); RAISED_BORDER = 0xFF2D4560.toInt()
            TEXT = 0xFFEAF1F8.toInt(); DIM = 0xFF9FB3C8.toInt(); CYAN = 0xFF7CC4F5.toInt(); SIGNAL = 0xFFA9DAFB.toInt()
            GREEN = 0xFF5FD5A0.toInt(); RED = 0xFFF88C8C.toInt(); YELLOW = 0xFFEFC878.toInt()
            ORANGE = 0xFFF2A96A.toInt(); PURPLE = 0xFFD4A5F7.toInt()
        } else {
            // cool grey page, lighter raised cards, slate-blue ink.
            // every text colour reads at 4.5:1 or more on both BG and BAR
            BG = 0xFFE6EBF1.toInt(); BAR = 0xFFF3F6FA.toInt(); BORDER = 0xFFD3DBE5.toInt()
            BORDER_STRONG = 0xFF7A8796.toInt(); RAISED = 0xFFFAFBFD.toInt(); RAISED_BORDER = 0xFFCBD4DF.toInt()
            TEXT = 0xFF17212C.toInt(); DIM = 0xFF4F5C6B.toInt(); CYAN = 0xFF1A5AA0.toInt(); SIGNAL = 0xFFA9DAFB.toInt()
            GREEN = 0xFF2B7757.toInt(); RED = 0xFFB04747.toInt(); YELLOW = 0xFF85600C.toInt()
            ORANGE = 0xFF985417.toInt(); PURPLE = 0xFF8446AE.toInt()
        }
        if (!hc) return
        if (d) {
            // high contrast dark: brighter text/dim, stronger accents (still cool-tinted, never pure white)
            TEXT = 0xFFFAFDFF.toInt(); DIM = 0xFFC8D9EA.toInt(); CYAN = 0xFFC4E6FD.toInt(); SIGNAL = 0xFFCDE9FD.toInt()
            GREEN = 0xFF83E8B8.toInt(); RED = 0xFFFFA8A8.toInt(); YELLOW = 0xFFFFD98F.toInt()
            ORANGE = 0xFFFFC08A.toInt(); PURPLE = 0xFFE2C0FA.toInt()
            BORDER = 0xFF3C5675.toInt(); BORDER_STRONG = 0xFF8FB0D0.toInt(); RAISED_BORDER = 0xFF6483A3.toInt()
        } else {
            // high contrast light: near-black cool text, darker greys and accents
            TEXT = 0xFF0B131B.toInt(); DIM = 0xFF38444F.toInt(); CYAN = 0xFF124A86.toInt()
            GREEN = 0xFF1F5C42.toInt(); RED = 0xFF8F3030.toInt(); YELLOW = 0xFF6E4C08.toInt()
            ORANGE = 0xFF83490F.toInt(); PURPLE = 0xFF6A2F92.toInt()
            BORDER = 0xFFB3BECB.toInt(); BORDER_STRONG = 0xFF4D5966.toInt(); RAISED_BORDER = 0xFF7A8796.toInt()
        }
    }

    fun setup(ctx: Context) {
        val p = try { Prefs(ctx) } catch (_: Exception) { null }
        fontScale = when (p?.textScale ?: 0) { 1 -> 1.2f; 2 -> 1.4f; else -> 1.0f }
        touchDp = if (p?.bigTouch == true) 56 else 48
        val hc = p?.highContrast == true
        when (p?.themeMode ?: 0) {
            1 -> palette(false, hc)
            2 -> palette(true, hc)
            else -> {
                val night = ctx.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK
                palette(night == Configuration.UI_MODE_NIGHT_YES, hc)
            }
        }
        look = "${p?.themeMode ?: 0}:${p?.textScale ?: 0}:${p?.highContrast == true}:${p?.bigTouch == true}:$dark"
    }

    /** A dp amount for a touch target, honouring the Big touch targets setting. */
    fun touch(n: Int): Int = maxOf(touchDp, n)

    /** Same colour with a different opacity (0-255). */
    fun tint(color: Int, alpha: Int): Int = (color and 0x00FFFFFF) or (alpha shl 24)
}

/** The appearance each open screen was built with, so only screens built with an older look rebuild. */
private val builtLook = java.util.WeakHashMap<Activity, String>()

/** Applies the appearance settings and colours the system bars to match. */
fun Activity.applyBars() {
    // every page draws the shared header; hide the system title bar.
    // requestWindowFeature is only legal before setContentView; guard it so
    // recreate() paths (theme toggle, look change) can never crash here.
    try { requestWindowFeature(Window.FEATURE_NO_TITLE) } catch (_: Exception) { }
    Ui.setup(this)
    builtLook[this] = Ui.look
    window.statusBarColor = Ui.BG
    window.navigationBarColor = Ui.BG
    if (!Ui.dark) {
        var f = window.decorView.systemUiVisibility or View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR
        if (Build.VERSION.SDK_INT >= 26) f = f or View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR
        window.decorView.systemUiVisibility = f
    }
}

/**
 * Call at the top of onResume: rebuilds the screen when the appearance changed while it was in the background.
 * A screen that just rebuilt itself already has the new look, so it is not rebuilt a second time
 * (the old global flag made every theme change redraw twice, ~2-3 s of frozen frames).
 */
fun Activity.recreateIfLookChanged() {
    Ui.setup(this)
    val built = builtLook[this]
    if (built != null && built != Ui.look) recreate()
}

fun Context.dp(n: Int): Int = (n * resources.displayMetrics.density).toInt()

// ---------------------------------------------------------------- design tokens

/** The type scale: every text size in the app is one of these roles (always times Ui.fontScale). */
object Type {
    const val DISPLAY = 30f   // greeting, the class on the hero card
    const val HEADLINE = 24f  // page and sheet titles, hero headline
    const val TITLE = 18f     // card titles, large figures
    const val BODY_L = 16f    // setting names, emphasised body
    const val BODY = 14f      // body text, buttons
    const val LABEL = 13f     // chips, meta lines, section labels
    const val CAPTION = 12f   // help text, timestamps; nothing is smaller
}

/** Corner radii in dp: small controls, cards, big surfaces, and fully round (clamped to a pill). */
object Radius {
    const val SM = 10   // fields, small tiles
    const val MD = 16
    const val LG = 20   // cards and sheets (soft, like the styleguide)
    const val PILL = 100
}

/** Emoji that some texts start with (shared with notifications), drawn in the app as the matching vector icon. */
private val GLYPH_ICONS = listOf(
    "📍" to R.drawable.ic_place, "💻" to R.drawable.ic_laptop, "🚌" to R.drawable.lk_bus, "🚶" to R.drawable.ic_walk,
)

/** A plain text view in the app's type scale. A leading 📍 💻 🚌 or 🚶 becomes a tinted icon (see [iconText]). */
fun Context.tv(text: CharSequence, size: Float, color: Int, bold: Boolean = false): TextView {
    val g = if (text is String) GLYPH_ICONS.firstOrNull { text.startsWith(it.first) } else null
    if (g != null) return iconText(g.second, text.toString().removePrefix(g.first).trimStart(), size, color, bold)
    return TextView(this).apply {
        this.text = text
        textSize = size * Ui.fontScale
        setTextColor(color)
        if (bold) setTypeface(typeface, Typeface.BOLD)
    }
}

/**
 * Text with a vector icon in front (and optionally one after, e.g. a chevron), both tinted [color] and sized to the text.
 * Used instead of emoji and arrow characters, which look different per phone and are read aloud by TalkBack.
 */
fun Context.iconText(icon: Int, text: CharSequence, size: Float, color: Int, bold: Boolean = false, trailing: Int = 0): TextView =
    TextView(this).apply {
        this.text = text
        textSize = size * Ui.fontScale
        setTextColor(color)
        if (bold) setTypeface(typeface, Typeface.BOLD)
        val px = (size * Ui.fontScale * resources.displayMetrics.scaledDensity * 1.25f).toInt()
        fun d(res: Int) = if (res == 0) null else getDrawable(res)?.mutate()?.apply { setBounds(0, 0, px, px); setTint(color) }
        setCompoundDrawablesRelative(d(icon), null, d(trailing), null)
        compoundDrawablePadding = dp(6)
        gravity = Gravity.CENTER_VERTICAL
    }

/** A vector icon in front of a button's label, sized to the text and tinted like it. */
fun TextView.leadingIcon(res: Int) {
    val px = (textSize * 1.15f).toInt()
    val d = context.getDrawable(res)?.mutate()?.apply { setBounds(0, 0, px, px); setTint(currentTextColor) } ?: return
    setCompoundDrawablesRelative(d, null, null, null)
    compoundDrawablePadding = context.dp(6)
}

/** The one section heading style: a bold sentence-case line in TEXT ("Due soon"); callers that still pass capitals get sentence case. */
fun Context.sectionLabel(text: String): TextView =
    tv(if (text == text.uppercase()) text.lowercase().replaceFirstChar { it.uppercase() } else text, Type.BODY_L, Ui.TEXT, true).apply {
        if (Build.VERSION.SDK_INT >= 28) isAccessibilityHeading = true
    }

/** Button emphasis: one PRIMARY per card or screen, SECONDARY for the rest, TERTIARY for quiet text actions. */
enum class Emphasis { PRIMARY, SECONDARY, TERTIARY }

/** The one button: a pill at least one touch target tall. [accent] tints it (course colour, CYAN by default). */
fun Context.button(label: String, emphasis: Emphasis, accent: Int = Ui.CYAN, onClick: () -> Unit): TextView {
    val c = this
    return tv(label, Type.BODY, if (emphasis == Emphasis.PRIMARY) onFill(accent) else accent, true).apply {
        gravity = Gravity.CENTER
        minHeight = c.dp(Ui.touch(48))
        minWidth = c.dp(Ui.touch(48))
        // vertical padding so a label that wraps at large text sizes still fits inside the pill
        setPadding(c.dp(if (emphasis == Emphasis.TERTIARY) 12 else 18), c.dp(6), c.dp(if (emphasis == Emphasis.TERTIARY) 12 else 18), c.dp(6))
        background = GradientDrawable().apply {
            cornerRadius = c.dp(Radius.PILL).toFloat()
            when (emphasis) {
                Emphasis.PRIMARY -> setColor(accent)
                Emphasis.SECONDARY -> { setColor(0); setStroke(c.outline(), accent) }
                Emphasis.TERTIARY -> setColor(0)
            }
        }
        foreground = android.graphics.drawable.RippleDrawable(
            android.content.res.ColorStateList.valueOf(Ui.tint(if (emphasis == Emphasis.PRIMARY) onFill(accent) else accent, 60)),
            null, GradientDrawable().apply { cornerRadius = c.dp(Radius.PILL).toFloat(); setColor(0xFFFFFFFF.toInt()) },
        )
        isClickable = true
        setOnClickListener { onClick() }
    }
}

/**
 * The one header: the page title leads (no logo bar above it any more), then the toolbox ("Aa", tabs only)
 * and Oli (tabs), or the theme switch (other screens). The title view is tagged "headerTitle" and the switch "themeBtn".
 */
fun Activity.headerRow(title: String, toolbox: Boolean, back: Boolean = false): LinearLayout {
    val titleRow = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
    }
    if (back) titleRow.addView(ImageButton(this).apply {
        setImageResource(R.drawable.ic_back)
        setColorFilter(Ui.TEXT)
        background = android.graphics.drawable.RippleDrawable(
            android.content.res.ColorStateList.valueOf(Ui.tint(Ui.CYAN, 60)), null,
            roundBg(0xFFFFFFFF.toInt(), 0, this@headerRow, Radius.PILL),
        )
        contentDescription = "Back"
        setOnClickListener { finish() }
    }, LinearLayout.LayoutParams(dp(Ui.touch(48)), dp(Ui.touch(48))).apply { rightMargin = dp(4) })
    titleRow.addView(TextView(this).apply {
        tag = "headerTitle"
        text = title
        textSize = Type.HEADLINE * Ui.fontScale
        setTypeface(typeface, android.graphics.Typeface.BOLD)
        setTextColor(Ui.TEXT)
        if (Build.VERSION.SDK_INT >= 28) isAccessibilityHeading = true
        // a tab's title stays on one line at text 1.4 (ticket SN-NVV67: "Timetable" wrapped): it shrinks a little instead
        if (toolbox && title.isNotEmpty()) {
            maxLines = 1
            setAutoSizeTextTypeUniformWithConfiguration(16, (Type.HEADLINE * Ui.fontScale).toInt().coerceAtLeast(17), 1,
                android.util.TypedValue.COMPLEX_UNIT_SP)
        }
    }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
    if (toolbox) titleRow.addView(TextView(this).apply {
        tag = "toolboxBtn"
        text = "Aa"
        textSize = Type.TITLE * Ui.fontScale
        setTypeface(typeface, Typeface.BOLD)
        gravity = Gravity.CENTER
        setTextColor(Ui.CYAN)
        background = android.graphics.drawable.RippleDrawable(
            android.content.res.ColorStateList.valueOf(Ui.tint(Ui.CYAN, 60)), null,
            roundBg(0xFFFFFFFF.toInt(), 0, this@headerRow, Radius.PILL),
        )
        contentDescription = "Toolbox: appearance, links${if (Prefs.isUm(context)) ", semester dates" else ""}"
        isClickable = true
        setOnClickListener { openToolbox(this) }
        // back after a colour change from the toolbox: open it again where it was, and say what changed
        Ui.reopenToolbox?.let { said ->
            Ui.reopenToolbox = null
            val aa = this
            post { aa.post { openToolbox(aa); aa.announceForAccessibility(said) } }
        }
    }, LinearLayout.LayoutParams(dp(Ui.touch(48)), dp(Ui.touch(48))))
    // tabs: the day/night toggle is back where Oli was (Oli floats now, #52 T1): sun in light, moon in dark, the mode
    // in use. Other screens keep the switch that shows where a tap takes you.
    titleRow.addView(ImageButton(this).apply {
        tag = "themeBtn"
        setImageResource(if (toolbox == Ui.dark) R.drawable.ic_moon else R.drawable.ic_sun)
        setColorFilter(Ui.CYAN)
        background = android.graphics.drawable.RippleDrawable(
            android.content.res.ColorStateList.valueOf(Ui.tint(Ui.CYAN, 60)), null,
            roundBg(0xFFFFFFFF.toInt(), 0, this@headerRow, Radius.PILL),
        )
        contentDescription = if (toolbox) (if (Ui.dark) "Colour mode: dark. Switch to light" else "Colour mode: light. Switch to dark")
            else if (Ui.dark) "Switch to light colour mode" else "Switch to dark colour mode"
        setOnClickListener { toggleColourMode() }
    }, LinearLayout.LayoutParams(dp(Ui.touch(48)), dp(Ui.touch(48))).apply { if (toolbox) leftMargin = dp(4) })
    return titleRow
}

/**
 * The header's day/night toggle (T1, T2): Light and Dark only (Aa keeps Phone / Light / Dark). It says when the app
 * stops following the phone, keeps the page where it was across the redraw, and waits for a running check on Home.
 */
fun Activity.toggleColourMode() {
    if ((this as? MainActivity)?.isRefreshing() == true) {
        Toast.makeText(this, "Checking Spectrum… try again in a moment.", Toast.LENGTH_SHORT).show(); return
    }
    val pr = try { Prefs(this) } catch (_: Exception) { null } ?: run {
        Toast.makeText(this, "Couldn't change the colour mode just now.", Toast.LENGTH_SHORT).show(); return
    }
    val wasPhone = pr.themeMode == 0
    pr.themeMode = if (Ui.dark) 1 else 2
    val name = if (pr.themeMode == 2) "Dark mode" else "Light mode"
    Ui.afterRecreate = if (wasPhone) "$name. The app no longer follows your phone's setting; choose Phone in Aa to go back." else name
    Ui.keepScroll = findScroll(window.decorView)?.scrollY
    recreate()
}

private fun findScroll(v: View): ScrollView? {
    if (v is ScrollView && v.isShown) return v
    if (v is ViewGroup) for (i in 0 until v.childCount) findScroll(v.getChildAt(i))?.let { return it }
    return null
}

/** Opens the toolbox sheet under [anchor] (the header's Aa); the sheet places itself from the anchor's margins. */
fun Activity.openToolbox(anchor: View) {
    val root = findViewById<ViewGroup>(android.R.id.content)?.getChildAt(0) as? FrameLayout ?: return
    val a = IntArray(2); anchor.getLocationInWindow(a)
    val r = IntArray(2); root.getLocationInWindow(r)
    showQuickSheet(root, FrameLayout.LayoutParams(anchor.width, anchor.height).apply {
        rightMargin = root.width - (a[0] - r[0]) - anchor.width
        bottomMargin = root.height - (a[1] - r[1]) - anchor.height
    })
}

/** Dark screen with a top bar (back arrow + title) and a scrolling column; returns the column.
 *  Pass [navTo] (the activity of the tab to highlight) to also show the shared bottom nav bar. */
fun Activity.screen(
    title: String,
    actionIcon: Int = 0,
    actionDesc: String = "",
    onAction: (() -> Unit)? = null,
    navTo: Class<*>? = null,
    onRefresh: (() -> Unit)? = null,
): LinearLayout {
    applyBars()
    val root = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setBackgroundColor(Ui.BG)
    }

    val top = headerRow(title, toolbox = navTo != null, back = navTo == null).apply {
        setPadding(dp(if (navTo == null) 8 else 20), dp(10), dp(8), dp(6))
    }
    if (actionIcon != 0 && onAction != null) {
        // the page's own action sits right after the title, before the toolbox and theme switch
        top.addView(
            ImageButton(this).apply {
                setImageResource(actionIcon)
                setColorFilter(Ui.CYAN)
                background = rippleBg(Ui.BAR, Ui.BORDER, this@screen, Radius.PILL)
                contentDescription = actionDesc
                setOnClickListener { onAction() }
            },
            top.indexOfChild(top.findViewWithTag<View>("headerTitle")) + 1,
            LinearLayout.LayoutParams(dp(Ui.touch(48)), dp(Ui.touch(48))).apply { rightMargin = dp(4) },
        )
    }
    root.addView(top)
    val col = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        // tabs: 80dp at the end so the last row scrolls clear of the floating Aa button
        setPadding(dp(20), dp(4), dp(20), if (navTo != null) dp(80) else dp(32))
    }
    val sv = ScrollView(this).apply { addView(col) }
    if (onRefresh != null) attachPullToRefresh(sv, onRefresh)
    root.addView(sv, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
    if (navTo != null) addNavBar(root, navTo)
    if (navTo != null) {
        // tabs: the floating toolbox group (Aa + back to top) floats over the page
        val frame = FrameLayout(this)
        frame.addView(root, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        setContentView(frame)
        attachToolbox(frame, sv)
    } else {
        setContentView(root)
    }
    return col
}

/** Navigate back to the home screen, clearing whatever sub-page stack is open. */
fun Activity.goToHome() {
    val i = Intent(this, MainActivity::class.java)
        .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
    startActivity(i)
}

fun LinearLayout.label(t: String, size: Float = Type.CAPTION, color: Int = Ui.DIM, top: Int = 12): TextView {
    val tv = context.tv(t, size, color)
    tv.setPadding(0, context.dp(top), 0, 0)
    addView(tv)
    return tv
}

/** Outline width: 1dp broke into dashes along pill curves on some phones, so at least 1.5dp (and 2px). */
fun Context.outline(): Int = maxOf(2, Math.round(resources.displayMetrics.density * 1.5f))

fun roundBg(fill: Int, stroke: Int, ctx: Context, radius: Int = Radius.SM): GradientDrawable = GradientDrawable().apply {
    setColor(fill)
    setStroke(ctx.outline(), stroke)
    cornerRadius = ctx.dp(radius).toFloat()
}

/** roundBg with a ripple, so taps give visible feedback (HCI: pressed state on every control). */
/** Tap feedback for a card or row: a ripple drawn over the view's own background, clipped to its corners. */
fun View.pressRipple(radius: Int = Radius.MD, colour: Int = Ui.CYAN) {
    foreground = android.graphics.drawable.RippleDrawable(
        android.content.res.ColorStateList.valueOf(Ui.tint(colour, 80)), null,
        GradientDrawable().apply { cornerRadius = context.dp(radius).toFloat(); setColor(0xFFFFFFFF.toInt()) },
    )
}

fun rippleBg(fill: Int, stroke: Int, ctx: Context, radius: Int = Radius.SM): android.graphics.drawable.RippleDrawable {
    val bg = roundBg(fill, stroke, ctx, radius)
    return android.graphics.drawable.RippleDrawable(
        android.content.res.ColorStateList.valueOf(Ui.tint(Ui.CYAN, 60)), bg, bg
    )
}

/** kind: 0 = text, 1 = whole number, 2 = time (HH:MM keyboard). */
fun LinearLayout.field(value: String, hint: String = "", password: Boolean = false, kind: Int = 0): EditText {
    val et = EditText(context)
    et.setText(value)
    et.hint = hint
    et.setTextColor(Ui.TEXT)
    et.setHintTextColor(Ui.DIM)
    et.textSize = Type.BODY_L * Ui.fontScale
    et.background = rippleBg(Ui.BAR, Ui.BORDER_STRONG, context)
    et.minHeight = context.dp(Ui.touch(48))
    et.setPadding(context.dp(12), context.dp(10), context.dp(12), context.dp(10))
    if (password) {
        // a password field switches to monospace: keep the app's own font, hint included (A5)
        val tf = et.typeface
        et.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
        et.typeface = tf
    } else {
        when (kind) {
            1 -> et.inputType = InputType.TYPE_CLASS_NUMBER
            2 -> et.inputType = InputType.TYPE_CLASS_DATETIME or InputType.TYPE_DATETIME_VARIATION_TIME
            else -> et.setSingleLine()
        }
    }
    // setSingleLine() above sets a line count, which drops the TextView minHeight: the view-level minimum holds
    // (Oli's question box and the course search were 42dp, A7)
    et.minimumHeight = context.dp(Ui.touch(48))
    addView(et, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
        topMargin = context.dp(6)
    })
    return et
}

fun LinearLayout.btn(text: String, onClick: () -> Unit): Button = btn(text, Emphasis.SECONDARY, onClick)

/** A full-width button; same look as [button] (SECONDARY unless told otherwise). */
fun LinearLayout.btn(text: String, emphasis: Emphasis, onClick: () -> Unit): Button {
    val b = Button(context)
    b.text = text
    b.isAllCaps = false
    b.stateListAnimator = null
    b.textSize = Type.BODY * Ui.fontScale
    b.setTypeface(b.typeface, Typeface.BOLD)
    b.setTextColor(if (emphasis == Emphasis.PRIMARY) onFill(Ui.SIGNAL) else Ui.CYAN)
    b.background = when (emphasis) {
        Emphasis.PRIMARY -> rippleBg(Ui.SIGNAL, Ui.SIGNAL, context, Radius.PILL)
        Emphasis.SECONDARY -> rippleBg(Ui.BAR, Ui.CYAN, context, Radius.PILL)
        // no fill or edge (sits on any surface); the mask still shows the ripple
        Emphasis.TERTIARY -> android.graphics.drawable.RippleDrawable(
            android.content.res.ColorStateList.valueOf(Ui.tint(Ui.CYAN, 60)), null,
            roundBg(0xFFFFFFFF.toInt(), 0, context, Radius.PILL),
        )
    }
    b.setOnClickListener { onClick() }
    // grows with its text: a label that wraps at large text was cut in half by a fixed height (B6)
    b.minHeight = context.dp(Ui.touch(48)); b.minimumHeight = context.dp(Ui.touch(48))
    b.setPadding(context.dp(18), context.dp(8), context.dp(18), context.dp(8))
    addView(b, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
        topMargin = context.dp(10)
    })
    return b
}

/** Adds the one section heading style ([sectionLabel]) with [top] dp above it. */
fun LinearLayout.sectionHeading(t: String, top: Int = 24): TextView =
    context.sectionLabel(t).also { it.setPadding(0, context.dp(top), 0, 0); addView(it) }

/** Section heading on a settings page. */
fun LinearLayout.section(title: String, intro: String = "") {
    val t = context.sectionLabel(title)
    t.setPadding(0, context.dp(28), 0, 0)
    addView(t)
    val line = android.view.View(context)
    line.setBackgroundColor(Ui.BORDER)
    addView(line, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 1).apply { topMargin = context.dp(6) })
    if (intro.isNotEmpty()) label(intro, Type.CAPTION, Ui.DIM, 8)
}

/** One setting: bold name, plain-language explanation, then the input box. */
fun LinearLayout.setting(title: String, help: String, value: String, hint: String = "", kind: Int = 0): EditText {
    label(title, Type.BODY_L, Ui.TEXT, 16).setTypeface(null, android.graphics.Typeface.BOLD)
    label(help, Type.CAPTION, Ui.DIM, 2)
    return field(value, hint, false, kind)
}

/** A button with a one-line explanation under it. */
fun LinearLayout.action(text: String, help: String, onClick: () -> Unit): Button {
    val b = btn(text, onClick)
    label(help, Type.CAPTION, Ui.DIM, 4)
    return b
}

// ---------------------------------------------------------------- chips, swatches, time fields

/** Text on top of an accent-coloured fill (selected chip, "NOW" badge). */
fun onAccent(): Int = if (Ui.dark) Ui.BG else 0xFFFFFFFF.toInt()

/** WCAG contrast ratio of two opaque colours, 1 to 21. */
fun contrast(a: Int, b: Int): Double {
    fun lum(c: Int): Double {
        fun ch(v: Int) = (v / 255.0).let { if (it <= 0.03928) it / 12.92 else Math.pow((it + 0.055) / 1.055, 2.4) }
        return 0.2126 * ch(c shr 16 and 0xFF) + 0.7152 * ch(c shr 8 and 0xFF) + 0.0722 * ch(c and 0xFF)
    }
    val (x, y) = lum(a) to lum(b)
    return (maxOf(x, y) + 0.05) / (minOf(x, y) + 0.05)
}

/** Of two text colours, the one that reads better on [fill]; [usual] on a tie. */
fun readableOn(fill: Int, usual: Int, other: Int): Int = if (contrast(other, fill) > contrast(usual, fill)) other else usual

/** [tint] as text on [bg]; [fallback] when it reads under 3:1 (a pale phone-calendar colour). */
fun tintText(tint: Int, bg: Int, fallback: Int): Int = if (contrast(tint, bg) >= 3.0) tint else fallback

/** [fg] over [bg] at [alpha] (0-255), as drawn. */
fun blend(fg: Int, bg: Int, alpha: Int): Int {
    fun ch(sh: Int) = (((fg shr sh) and 0xFF) * alpha + ((bg shr sh) and 0xFF) * (255 - alpha)) / 255
    return 0xFF000000.toInt() or (ch(16) shl 16) or (ch(8) shl 8) or ch(0)
}

/** [col] darkened step by step until it reads at [ratio]:1 on [bg] (a chip's own tinted fill, A2). */
fun darkerFor(col: Int, bg: Int, ratio: Double = 4.5): Int {
    var c = col or 0xFF000000.toInt()
    var i = 0
    while (contrast(c, bg) < ratio && i++ < 20) c = blend(0xFF000000.toInt(), c, 20)
    return c
}

/** Text on a route badge, in both modes: white or dark (#0F1722), whichever contrasts more with [fill] (A6). */
fun routeInk(fill: Int): Int = readableOn(fill or 0xFF000000.toInt(), 0xFFFFFFFF.toInt(), 0xFF0F1722.toInt())

/** Text on a fill of any colour (a phone calendar's included): [onAccent] unless the theme's text colour reads better. */
fun onTint(fill: Int): Int = readableOn(fill, onAccent(), Ui.TEXT)

/** Text on a filled button: deep blue on the pale-blue fill (in both modes), else as [onAccent]. */
fun onFill(fill: Int): Int = if (fill == Ui.SIGNAL) Ui.HERO_B else onAccent()

/** A selectable chip: filled with the accent when selected, outlined otherwise. */
fun Context.chip(
    label: String,
    selected: Boolean,
    accent: Int = Ui.SIGNAL,
    size: Float = Type.BODY,
    padH: Int = 14,
    dot: Int = 0,
    onClick: () -> Unit,
): TextView {
    val c = this
    return TextView(c).apply {
        if (dot != 0) {
            val sp = android.text.SpannableString("\u25CF  $label")
            sp.setSpan(android.text.style.ForegroundColorSpan(dot), 0, 1, android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            text = sp
        } else {
            text = label
        }
        textSize = size * Ui.fontScale
        gravity = Gravity.CENTER
        minHeight = c.dp(Ui.touch(48))
        minWidth = c.dp(Ui.touch(48))   // route chips too follow Big touch (A7)
        setPadding(c.dp(padH), 0, c.dp(padH), 0)
        setTextColor(if (selected) onFill(accent) else Ui.TEXT)
        if (selected) setTypeface(typeface, Typeface.BOLD)
        background = GradientDrawable().apply {
            cornerRadius = c.dp(Radius.PILL).toFloat()
            if (selected) setColor(accent) else { setColor(Ui.BAR); setStroke(c.outline(), Ui.BORDER_STRONG) }
        }
        foreground = android.graphics.drawable.RippleDrawable(
            android.content.res.ColorStateList.valueOf(Ui.tint(accent, 80)),
            null,
            GradientDrawable().apply { cornerRadius = c.dp(Radius.PILL).toFloat() },
        )
        isClickable = true
        setOnClickListener { onClick() }
    }
}

/**
 * A segmented control: one outlined bar split into equal parts, the chosen part filled. For switching views
 * (Day / Week / Month); chips are for picking values, so the two never look alike.
 */
fun LinearLayout.segmented(labels: List<String>, selected: Int, onPick: (Int) -> Unit): LinearLayout {
    val ctx = context
    val bar = LinearLayout(ctx).apply {
        orientation = LinearLayout.HORIZONTAL
        setPadding(ctx.dp(3), ctx.dp(3), ctx.dp(3), ctx.dp(3))
        background = roundBg(Ui.BAR, Ui.BORDER, ctx, Radius.PILL)
    }
    labels.forEachIndexed { i, l ->
        val on = i == selected
        bar.addView(ctx.tv(l, Type.BODY, if (on) onFill(Ui.SIGNAL) else Ui.TEXT, on).apply {
            gravity = Gravity.CENTER
            minHeight = ctx.dp(Ui.touch(48))   // each part a full touch target (was 42, A4)
            background = if (on) roundBg(Ui.SIGNAL, Ui.SIGNAL, ctx, Radius.PILL)
                else android.graphics.drawable.RippleDrawable(
                    android.content.res.ColorStateList.valueOf(Ui.tint(Ui.CYAN, 60)), null,
                    roundBg(0xFFFFFFFF.toInt(), 0, ctx, Radius.PILL),
                )
            isClickable = true
            isSelected = on
            contentDescription = l + if (on) ", selected" else ""
            setOnClickListener { if (!on) onPick(i) }
        }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
    }
    addView(bar, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
        topMargin = ctx.dp(8)
    })
    return bar
}

/**
 * A row of equal-width chips. multi = any number can be on (days); otherwise exactly one (type, view).
 * onChange gets the selected positions. Returns the row.
 */
fun LinearLayout.chips(
    labels: List<String>, initial: Set<Int>, multi: Boolean,
    /** Spoken names when they should be longer than the visible label ("Monday" for "Mon"); each must start with or contain its label. */
    names: List<String>? = null,
    /** Widths follow the labels ("Same as usual" gets more room than "Online") instead of equal thirds. */
    byLength: Boolean = false,
    perRow: Int = 0,
    onChange: (Set<Int>) -> Unit,
): LinearLayout {
    val ctx = context
    val sel = initial.toMutableSet()
    /** More than [perRow] chips wrap onto further rows (0: all on one row). */
    val per = if (perRow > 0) perRow else labels.size
    val row = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
    fun draw() {
        row.removeAllViews()
        var line: LinearLayout? = null
        labels.forEachIndexed { i, l ->
            if (i % per == 0) line = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL }.also { ln ->
                row.addView(ln, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { if (i > 0) topMargin = ctx.dp(6) })
            }
            val c = ctx.chip(l, i in sel, size = Type.LABEL, padH = 2) {
                if (multi) { if (!sel.add(i)) sel.remove(i) } else { sel.clear(); sel.add(i) }
                draw()
                onChange(sel.toSet())
            }.apply {
                // equal-width chips: one line each, a long label shrinks a little instead of wrapping and being
                // cut off at the chip's bottom ("As the course", "Manual by lecturer")
                maxLines = 1
                setAutoSizeTextTypeUniformWithConfiguration(10, (Type.LABEL * Ui.fontScale).toInt().coerceAtLeast(11), 1, android.util.TypedValue.COMPLEX_UNIT_SP)
                // the chosen state is spoken, not only shown by colour and bold
                isSelected = i in sel
                // isSelected already makes TalkBack say "selected"; only override the spoken name when a fuller one is given
                names?.getOrNull(i)?.let { contentDescription = it }
            }
            line!!.addView(c, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, if (byLength) l.length + 4f else 1f).apply {
                if (i % per > 0) leftMargin = ctx.dp(6)
            })
        }
        // a short last row keeps the chips the same width as above
        val rest = labels.size % per
        if (perRow > 0 && rest > 0 && !byLength) repeat(per - rest) { line!!.addView(View(ctx), LinearLayout.LayoutParams(0, 0, 1f).apply { leftMargin = ctx.dp(6) }) }
    }
    draw()
    addView(row, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
        topMargin = ctx.dp(8)
    })
    return row
}

/**
 * Two rows of round colour swatches, one per palette colour. Returns a function that moves the tick to another index.
 */
fun LinearLayout.swatches(selected: Int, onPick: (Int) -> Unit): (Int) -> Unit {
    val ctx = context
    val n = Timetable.PALETTE_SIZE
    val perRow = (n + 1) / 2
    var cur = selected
    val box = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
    fun draw() {
        box.removeAllViews()
        var row: LinearLayout? = null
        for (i in 0 until n) {
            if (i % perRow == 0) {
                row = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL }
                box.addView(row, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                    if (i > 0) topMargin = ctx.dp(8)
                })
            }
            val on = i == cur
            val sw = TextView(ctx).apply {
                text = if (on) "\u2713" else ""
                textSize = Type.TITLE * Ui.fontScale
                gravity = Gravity.CENTER
                setTextColor(onAccent())
                setTypeface(typeface, Typeface.BOLD)
                background = GradientDrawable().apply {
                    shape = GradientDrawable.OVAL
                    setColor(Timetable.colorOf(i))
                    if (on) setStroke(ctx.dp(3), Ui.TEXT)
                }
                foreground = android.graphics.drawable.RippleDrawable(
                    android.content.res.ColorStateList.valueOf(Ui.tint(onAccent(), 80)), null,
                    GradientDrawable().apply { shape = GradientDrawable.OVAL },
                )
                contentDescription = "Colour ${i + 1}" + if (on) ", selected" else ""
                isClickable = true
                setOnClickListener { cur = i; draw(); onPick(i) }
            }
            row!!.addView(sw, LinearLayout.LayoutParams(ctx.dp(Ui.touch(48)), ctx.dp(Ui.touch(48))).apply {
                if (i % perRow > 0) leftMargin = ctx.dp(8)
            })
        }
    }
    draw()
    addView(box, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
        topMargin = ctx.dp(8)
    })
    return { i -> cur = i; draw() }
}

/** A field that shows HH:MM and opens the 24-hour clock dialog when tapped. set() changes the time from code. */
class TimeField(private val ctx: Context, minutes: Int, private val onPick: (Int) -> Unit) {
    var minutes: Int = minutes
        private set

    val view: TextView = TextView(ctx).apply {
        textSize = Type.BODY_L * Ui.fontScale
        setTextColor(Ui.TEXT)
        gravity = Gravity.CENTER_VERTICAL
        minHeight = ctx.dp(48)
        setPadding(ctx.dp(14), 0, ctx.dp(14), 0)
        background = rippleBg(Ui.BAR, Ui.BORDER_STRONG, ctx)
        isClickable = true
        setOnClickListener {
            TimePickerDialog(ctx, { _, h, m ->
                set(h * 60 + m)
                onPick(this@TimeField.minutes)
            }, this@TimeField.minutes / 60, this@TimeField.minutes % 60, true).show()
        }
    }

    init { show() }

    private fun show() {
        view.text = Timetable.fmtMin(minutes)
        view.contentDescription = "Time " + Timetable.fmtMin(minutes) + ", tap to change"
    }

    fun set(m: Int) {
        minutes = m
        show()
    }
}

fun Context.timeField(minutes: Int, onPick: (Int) -> Unit): TimeField = TimeField(this, minutes, onPick)

// ---------------------------------------------------------------- bottom navigation

/** One tab of the shared bottom bar. */
class NavTab(val icon: Int, val label: String, val cls: Class<*>, val withDot: Boolean = false)

/**
 * The shared bottom navigation bar. [active] is the currently shown tab: it gets a short
 * indicator bar above the icon plus cyan icon/label; the others stay dim until touched
 * (every tab has a ripple, so touch feedback is always visible).
 */
fun Activity.bottomNav(active: Class<*>): LinearLayout {
    val tabs = listOf(
        NavTab(R.drawable.ic_home, "Home", MainActivity::class.java),
        NavTab(R.drawable.ic_courses, "Courses", CoursesActivity::class.java),
        NavTab(R.drawable.ic_timetable, "Timetable", TimetableActivity::class.java),
        NavTab(R.drawable.ic_bell, "Notifications", NotificationsActivity::class.java, withDot = true),
        NavTab(R.drawable.ic_settings, "Settings", SettingsActivity::class.java),
    )
    val bar = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setBackgroundColor(Ui.BG)
        minimumHeight = dp(64)
        setPadding(dp(4), dp(2), dp(4), dp(2))
    }
    var dot: View? = null
    val activeIdx = tabs.indexOfFirst { it.cls == active }
    // one label size for all tabs, reduced only as far as the longest label needs to fit (large text cut "Notifications")
    val labelSp = Type.CAPTION * Ui.fontScale
    // measured with the label's own paint (a bold TextView, as the active tab draws it) and ~8% to spare:
    // a bare TextPaint came out a little narrower than the drawn label, which cut "Notifications" at large text (B4)
    val probe = TextView(this).apply { textSize = labelSp; setTypeface(typeface, Typeface.BOLD) }.paint
    val slot = (resources.displayMetrics.widthPixels - dp(8)) / tabs.size.toFloat()
    val fit = minOf(1f, slot / (1.08f * tabs.maxOf { probe.measureText(it.label) }))
    fun open(idx: Int) {
        val t = tabs[idx]
        val i = Intent(this, t.cls)
        if (t.cls == MainActivity::class.java) {
            i.addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        }
        startActivity(i)
        // tabs replace each other instead of piling up (Back from any tab goes Home)
        if (active != MainActivity::class.java && t.cls != MainActivity::class.java) finish()
        // slide toward the side the tab sits on, like switching tabs, not opening a page
        if (idx > activeIdx) overridePendingTransition(R.anim.tab_in_right, R.anim.tab_out_left)
        else overridePendingTransition(R.anim.tab_in_left, R.anim.tab_out_right)
    }
    // a sideways swipe on the page opens the neighbouring tab
    (this as? BaseActivity)?.tabSwipe = { dir -> (activeIdx + dir).takeIf { activeIdx >= 0 && it in tabs.indices }?.let { open(it) } }
    for ((idx, t) in tabs.withIndex()) {
        val isActive = t.cls == active
        val item = LinearLayout(this).apply {
            tag = "nav:" + t.label
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(0, dp(6), 0, dp(6))
            isClickable = true
            contentDescription = t.label + if (isActive) ", current screen" else ""
            background = rippleBg(Ui.BG, 0, this@bottomNav, Radius.MD)
            setOnClickListener { if (!isActive) open(idx) }
        }
        // short indicator above the active icon (3dp pill, 28dp wide)
        if (isActive) {
            item.addView(View(this).apply {
                background = GradientDrawable().apply { cornerRadius = dp(2).toFloat(); setColor(if (Ui.dark) Ui.SIGNAL else Ui.CYAN) }
            }, LinearLayout.LayoutParams(dp(28), dp(4)).apply { bottomMargin = dp(2) })
        } else {
            item.addView(View(this), LinearLayout.LayoutParams(dp(28), dp(3)).apply { bottomMargin = dp(3) })
        }
        val holder = android.widget.FrameLayout(this)
        holder.addView(android.widget.ImageView(this).apply {
            setImageResource(t.icon)
            setColorFilter(if (isActive) Ui.TEXT else Ui.DIM)
        }, android.widget.FrameLayout.LayoutParams(dp(26), dp(26), Gravity.CENTER))
        if (t.withDot) {
            dot = View(this).apply {
                background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(Ui.RED) }
                visibility = View.GONE
            }
            holder.addView(dot, android.widget.FrameLayout.LayoutParams(dp(10), dp(10), Gravity.TOP or Gravity.END).apply {
                rightMargin = dp(8)
            })
        }
        item.addView(holder, LinearLayout.LayoutParams(dp(46), dp(28)).apply { gravity = Gravity.CENTER_HORIZONTAL })
        item.addView(TextView(this).apply {
            text = t.label
            textSize = labelSp * fit
            setTextColor(if (isActive) Ui.TEXT else Ui.DIM)
            if (isActive) setTypeface(typeface, Typeface.BOLD)
            gravity = Gravity.CENTER
            maxLines = 1
            minHeight = dp(16)
            setPadding(0, dp(2), 0, 0)
        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        bar.addView(item, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
    }
    bar.tag = dot
    return bar
}

/** A styled dropdown (the same look as the UM-timetable picker). */
fun Activity.spinner(items: List<String>, selected: Int, onSelect: (Int) -> Unit): android.widget.Spinner {
    val sp = android.widget.Spinner(this)
    val ad = object : ArrayAdapter<String>(this, android.R.layout.simple_spinner_item, items) {
        private fun style(v: View, bg: Int): View {
            (v as TextView).apply {
                setTextColor(Ui.TEXT)
                textSize = Type.BODY * Ui.fontScale
                setPadding(dp(12), dp(12), dp(12), dp(12))
                setBackgroundColor(bg)
            }
            return v
        }
        override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
            val v = style(super.getView(position, convertView, parent), 0)
            (v as TextView).apply {
                gravity = android.view.Gravity.CENTER_VERTICAL or android.view.Gravity.START
                // the closed box: snug around its text; the Spinner itself keeps the 48dp touch height.
                // The arrow is drawn by the Spinner's background at the right edge (ticket SN-JVGLF), so leave room for it.
                setPadding(dp(12), dp(6), dp(36), dp(6))
                text = getItem(position) ?: ""
            }
            return v
        }
        override fun getDropDownView(position: Int, convertView: View?, parent: ViewGroup): View = style(super.getDropDownView(position, convertView, parent), Ui.BAR)
    }
    ad.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item)
    sp.adapter = ad
    val arrow = androidx.core.content.ContextCompat.getDrawable(this, R.drawable.ic_expand_more)!!.mutate().apply { setTint(Ui.DIM) }
    sp.background = android.graphics.drawable.LayerDrawable(arrayOf(roundBg(Ui.BAR, Ui.BORDER_STRONG, this), arrow)).apply {
        setLayerSize(1, dp(24), dp(24))
        setLayerGravity(1, android.view.Gravity.END or android.view.Gravity.CENTER_VERTICAL)
        setLayerInsetEnd(1, dp(8))
    }
    sp.setPopupBackgroundDrawable(roundBg(Ui.BAR, Ui.BORDER, this))
    sp.minimumHeight = dp(Ui.touch(48))   // 48dp touch target (the closed box was about 30dp tall)
    // the list opens as wide as the box (it was only as wide as its longest item, narrower than the box and left of it)
    sp.addOnLayoutChangeListener { v, l, _, r, _, _, _, _, _ -> (v as android.widget.Spinner).dropDownWidth = r - l }
    sp.setSelection(selected, false)
    // [onSelect] only for a real change: Android also reports the starting item once when the spinner is first
    // laid out, which wrote a value nobody picked (wrong Occ saved, or an Occ cleared when it was not in the list)
    var last = selected
    sp.onItemSelectedListener = object : android.widget.AdapterView.OnItemSelectedListener {
        override fun onItemSelected(parent: android.widget.AdapterView<*>?, view: View?, position: Int, id: Long) {
            if (position == last) return
            last = position
            onSelect(position)
        }
        override fun onNothingSelected(parent: android.widget.AdapterView<*>?) {}
    }
    return sp
}

/** Pull-down-to-refresh for any ScrollView: pull past 120dp at the very top to fire [onRefresh].
 *  Shows a small "pull / release" hint bar that grows with the finger. */
fun Activity.attachPullToRefresh(sv: ScrollView, onRefresh: () -> Unit) {
    var startY = 0f
    var pulling = false
    var fired = false
    var hint: TextView? = null
    var dist = 0f
    sv.setOnTouchListener { v, ev ->
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                startY = ev.rawY; pulling = sv.scrollY == 0; fired = false; dist = 0f
                false
            }
            MotionEvent.ACTION_MOVE -> {
                if (pulling && !fired) {
                    if (sv.scrollY > 0) { pulling = false; hint?.let { (it.parent as? ViewGroup)?.removeView(it) }; return@setOnTouchListener false }
                    dist = ev.rawY - startY
                    if (dist < 0) {
                        // going up is a scroll, not a pull: hand it to the page (this used to freeze pages at the top)
                        pulling = false
                        hint?.let { (it.parent as? ViewGroup)?.removeView(it) }
                        hint = null
                        return@setOnTouchListener false
                    }
                    if (dist > dp(24)) {
                        v.parent?.requestDisallowInterceptTouchEvent(true)
                        if (hint == null) {
                            hint = TextView(this).apply {
                                gravity = Gravity.CENTER
                                textSize = Type.CAPTION * Ui.fontScale
                                setTextColor(Ui.CYAN)
                                minHeight = dp(36)
                            }
                            (v.parent as? ViewGroup)?.addView(hint, 0, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(0)))
                        }
                        hint?.text = if (dist > dp(120)) "Release to check Spectrum" else "Pull down to check…"
                        hint?.layoutParams = (hint?.layoutParams ?: ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0)).also { it.height = (dist * 0.5f).toInt().coerceAtMost(dp(60)) }
                        hint?.requestLayout()
                    }
                    return@setOnTouchListener true   // consume while pulling so the list does not fight
                }
                false
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                if (pulling && !fired && dist > dp(120)) {
                    fired = true
                    onRefresh()
                }
                pulling = false
                hint?.let { h ->
                    h.animate().alpha(0f).setDuration(250).withEndAction { (h.parent as? ViewGroup)?.removeView(h) }.start()
                }
                hint = null
                false
            }
            else -> false
        }
    }
}

/** The unread dot on the bar's bell tab; returns null if this page's bar has no bell. */
fun LinearLayout.navBellDot(): View = tag as? View ?: View(this.context)

/** Standard top divider + nav bar, added to a page column (the weighted-content pattern). */
/**
 * A bar above the bottom navigation: "[message]   UNDO". Disappears after 6 s; tapping Undo runs [onUndo].
 * Used right after Hide / Remove instead of a confirm dialog and "restore it from Settings".
 */
fun Activity.undoBar(message: String, onUndo: () -> Unit) {
    val root = findViewById<FrameLayout>(android.R.id.content) ?: return
    root.findViewWithTag<View>("undoBar")?.let { root.removeView(it) }
    val bar = LinearLayout(this).apply {
        tag = "undoBar"
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(dp(16), dp(4), dp(4), dp(4))
        background = roundBg(if (Ui.dark) 0xFFE8EAF0.toInt() else 0xFF2A2F3A.toInt(), 0, this@undoBar, Radius.MD)
        elevation = dp(6).toFloat()
        isClickable = true   // the bar itself swallows taps meant for the list behind it
    }
    val fg = if (Ui.dark) 0xFF12151C.toInt() else 0xFFFFFFFF.toInt()
    bar.addView(TextView(this).apply {
        text = message
        textSize = Type.BODY * Ui.fontScale
        setTextColor(fg)
        maxLines = 2
    }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
    val dismiss = Runnable { root.removeView(bar) }
    bar.addView(TextView(this).apply {
        text = "UNDO"
        textSize = Type.BODY * Ui.fontScale
        setTextColor(if (Ui.dark) Ui.HERO_B else 0xFF7CC4F5.toInt())
        setTypeface(typeface, Typeface.BOLD)
        gravity = Gravity.CENTER
        minHeight = dp(Ui.touch(48)); minWidth = dp(Ui.touch(64))
        isClickable = true
        contentDescription = "Undo: $message"
        setOnClickListener { bar.removeCallbacks(dismiss); root.removeView(bar); onUndo() }
    })
    root.addView(bar, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM).apply {
        setMargins(dp(12), 0, dp(12), dp(88))   // clear of the bottom navigation
    })
    bar.announceForAccessibility("$message. Undo available.")
    bar.postDelayed(dismiss, 6000)
}

/**
 * Lets background checks run: Android's own one-tap "allow in background" prompt (this is exactly what
 * [batteryUnrestricted] reads), falling back to the battery list on phones that block the prompt.
 */
fun Activity.askBatteryUnrestricted() {
    try {
        startActivity(Intent(android.provider.Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:$packageName")))
    } catch (_: Exception) {
        try { startActivity(Intent(android.provider.Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)) }
        catch (_: Exception) { android.widget.Toast.makeText(this, "Open Settings → Apps → Spectrum Notify → Battery and choose Unrestricted", android.widget.Toast.LENGTH_LONG).show() }
    }
}

/** True when Android reports the app as not battery-optimised (Unrestricted). */
fun Context.batteryUnrestricted(): Boolean =
    getSystemService(android.os.PowerManager::class.java).isIgnoringBatteryOptimizations(packageName)

fun Activity.addNavBar(page: LinearLayout, active: Class<*>) {
    page.addView(View(this).apply { setBackgroundColor(Ui.BORDER) }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 1))
    page.addView(bottomNav(active), LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
}


// ---------------------------------------------------------------- floating toolbox (all tabs)

/** Tabs: the floating "back to top" button (the toolbox itself is the Aa in the header, see [headerRow]). */
fun Activity.attachToolbox(root: FrameLayout, scroll: ScrollView? = null) {
    // where the old floating Aa sat; "back to top" keeps that corner, just above the bottom bar
    val fabLp = FrameLayout.LayoutParams(dp(Ui.touch(48)), dp(Ui.touch(48)), Gravity.BOTTOM or Gravity.END).apply {
        rightMargin = dp(14); bottomMargin = dp(78) - dp(Ui.touch(48)) - dp(10)
    }
    // "back to top" ↑ sits just above Aa as one group: it follows Aa when dragged and only shows
    // once the page is scrolled down about a screen
    val upSize = dp(Ui.touch(44))
    val up = ImageView(this).apply {
        setImageResource(R.drawable.ic_arrow_up)
        setColorFilter(Ui.CYAN)
        scaleType = ImageView.ScaleType.CENTER_INSIDE
        setPadding(dp(10), dp(10), dp(10), dp(10))
        background = rippleBg(Ui.BAR, Ui.CYAN, this@attachToolbox, Radius.PILL)
        contentDescription = "Back to top"
        elevation = dp(6).toFloat()
        visibility = View.GONE
        alpha = 0f
    }
    val upLp = FrameLayout.LayoutParams(upSize, upSize, Gravity.BOTTOM or Gravity.END)
    // where the floating owlet is (null = hidden): "back to top" sits just above it, on its side
    var owl: Triple<Boolean, Int, Int>? = null
    fun sync() {
        val o = owl
        if (o != null) {
            upLp.gravity = Gravity.BOTTOM or (if (o.first) Gravity.END else Gravity.START)
            upLp.rightMargin = dp(14) + (o.third - upSize) / 2; upLp.leftMargin = upLp.rightMargin
            upLp.bottomMargin = o.second + o.third + dp(10)
        } else {
            upLp.gravity = Gravity.BOTTOM or Gravity.END
            upLp.rightMargin = fabLp.rightMargin + (fabLp.width - upSize) / 2
            upLp.bottomMargin = fabLp.bottomMargin + fabLp.height + dp(10)
        }
        if (up.parent != null) root.updateViewLayout(up, upLp)
    }
    sync()
    root.addView(up, upLp)
    FloatingOli.attach(this, root) { owl = it; sync() }
    // after the header toggle: back where the page was, and say what changed
    Ui.keepScroll?.let { y -> Ui.keepScroll = null; scroll?.post { scroll.scrollTo(0, y) } }
    Ui.afterRecreate?.let { said -> Ui.afterRecreate = null; root.post { root.announceForAccessibility(said); Toast.makeText(this, said, Toast.LENGTH_LONG).show() } }
    if (scroll != null) {
        fun show(on: Boolean) {
            if (on == (up.visibility == View.VISIBLE)) return
            up.animate().cancel()
            if (on) { up.visibility = View.VISIBLE; up.animate().alpha(1f).setDuration(150).start() }
            else up.animate().alpha(0f).setDuration(150).withEndAction { up.visibility = View.GONE }.start()
        }
        scroll.setOnScrollChangeListener { _, _, y, _, _ -> show(y > scroll.height * 0.8f) }
        up.setOnClickListener { scroll.smoothScrollTo(0, 0); show(false) }
    }
}

fun Activity.showQuickSheet(root: FrameLayout, fabLp: FrameLayout.LayoutParams) {
    if (root.findViewWithTag<View>("quicksheet") != null) return
    val p = Prefs(this)

    val sheet = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(8), dp(6), dp(8), dp(10))
    }
    // one row style for everything: icon, label, optional value, trailing icon (chevron = in the app, open = leaves it)
    fun row(icon: Int, name: String, value: String = "", trailing: Int = R.drawable.ic_chevron_right, desc: String = name, onTap: () -> Unit) {
        val r = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = dp(Ui.touch(48))
            setPadding(dp(8), 0, dp(8), 0)
            isClickable = true
            // no fill of its own (the sheet is the surface); the mask still shows the ripple
            background = android.graphics.drawable.RippleDrawable(
                android.content.res.ColorStateList.valueOf(Ui.tint(Ui.CYAN, 60)), null,
                roundBg(0xFFFFFFFF.toInt(), 0, this@showQuickSheet, Radius.SM),
            )
            contentDescription = desc + if (value.isNotEmpty()) ": $value" else ""
            setOnClickListener { onTap() }
        }
        r.addView(ImageView(this).apply {
            setImageResource(icon)
            setColorFilter(Ui.CYAN)
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }, LinearLayout.LayoutParams(dp(22), dp(22)).apply { rightMargin = dp(12) })
        r.addView(tv(name, Type.BODY, Ui.TEXT), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        if (value.isNotEmpty()) r.addView(tv(value, Type.LABEL, Ui.CYAN, true).apply { setPadding(dp(8), 0, dp(4), 0) })
        r.addView(ImageView(this).apply {
            setImageResource(trailing)
            setColorFilter(Ui.DIM)
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }, LinearLayout.LayoutParams(dp(18), dp(18)))
        sheet.addView(r)
    }
    /** Section label; [action] puts a small text button at its right end (always in view with its section). */
    fun header(t: String, first: Boolean = false, action: String = "", actionDesc: String = action, onAction: () -> Unit = {}) {
        val h = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(8), dp(if (first) 6 else 10), 0, 0)
        }
        h.addView(sectionLabel(t), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        if (action.isNotEmpty()) h.addView(iconText(R.drawable.ic_edit, action, Type.LABEL, Ui.CYAN, true).apply {
            minHeight = dp(Ui.touch(48))
            setPadding(dp(12), 0, dp(8), 0)
            isClickable = true
            background = android.graphics.drawable.RippleDrawable(
                android.content.res.ColorStateList.valueOf(Ui.tint(Ui.CYAN, 60)), null,
                roundBg(0xFFFFFFFF.toInt(), 0, this@showQuickSheet, Radius.PILL),
            )
            contentDescription = actionDesc
            setOnClickListener { onAction() }
        })
        sheet.addView(h)
    }

    header("Appearance", first = true)
    // the three colour modes side by side: the chosen one is marked and read out, one tap picks any of them,
    // and the sheet opens again after the screen redraws in the new colours (it used to cycle blind and close)
    sheet.addView(iconText(if (Ui.dark) R.drawable.ic_moon else R.drawable.ic_sun, "Colour mode", Type.BODY, Ui.TEXT).apply {
        setPadding(dp(8), dp(8), dp(8), 0)
        compoundDrawablePadding = dp(12)
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
    })
    val modeNames = listOf("Phone", "Light", "Dark")
    sheet.chips(modeNames, setOf(p.themeMode), false,
        names = listOf("Colour mode: follow the phone", "Colour mode: light", "Colour mode: dark")) { sel ->
        val m = sel.firstOrNull() ?: return@chips
        if (m != p.themeMode) {
            p.themeMode = m
            Ui.reopenToolbox = "Colour mode: " + listOf("follows the phone", "light", "dark")[m]
            recreate()
        }
    }.apply { setPadding(dp(8), 0, dp(8), dp(4)) }
    row(R.drawable.ic_text_size, "Text size", listOf("Normal", "Large", "Extra large")[p.textScale],
        desc = "Text size, tap to change") {
        p.textScale = (p.textScale + 1) % 3
        recreate()
    }
    row(R.drawable.ic_palette, "High contrast", if (p.highContrast) "On" else "Off",
        desc = "High contrast, tap to change") {
        p.highContrast = !p.highContrast
        recreate()
    }
    row(R.drawable.ic_settings, "More appearance settings") {
        closeQuickSheet(root)
        startActivity(Intent(this, SettingsActivity::class.java).putExtra(SettingsActivity.EXTRA_OPEN, "appearance"))
    }

    if (Shuttle.enabled(this) || Prefs.isUm(this)) header("Go to")
    if (Shuttle.enabled(this)) row(R.drawable.lk_bus, "UM Shuttle", desc = "UM Shuttle: plan a trip, next buses and routes") {
        closeQuickSheet(root)
        startActivity(Intent(this, ShuttleActivity::class.java))
    }
    // UM's semester dates: on another university's Moodle they are not used
    if (Prefs.isUm(this)) row(R.drawable.ic_date_range, "Semester dates") {
        closeQuickSheet(root)
        AcademicCalendarEditor.open(this) { recreate() }
    }

    // Edit sits in the heading: at the bottom of the list it was out of sight whenever the sheet had to scroll
    header("Links", action = "Edit", actionDesc = "Edit links") {
        closeQuickSheet(root)
        // the editor lives in Settings → UM links (icons, order, course pages)
        startActivity(Intent(this, SettingsActivity::class.java).putExtra(SettingsActivity.EXTRA_OPEN, "umlinks"))
    }
    for (l in Shortcuts.all(this)) {
        row(Shortcuts.iconRes(l.icon), l.name, trailing = R.drawable.ic_open_new, desc = "Open ${l.name}") {
            closeQuickSheet(root)
            try {
                startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(l.url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            } catch (_: Exception) { }
        }
    }

    // scrolls when the links make it taller than the space next to the button
    val sheetBox = ScrollView(this).apply {
        tag = "quicksheet"
        isVerticalScrollBarEnabled = false
        background = roundBg(Ui.RAISED, Ui.RAISED_BORDER, this@showQuickSheet, Radius.LG)
        elevation = dp(8).toFloat()
        clipToOutline = true
        addView(sheet)
    }

    val dim = View(this).apply {
        tag = "quicksheetdim"
        setBackgroundColor(0x66000000)
        elevation = dp(7).toFloat()
    }
    dim.setOnClickListener { closeQuickSheet(root) }
    root.addView(dim, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
    // Anchor the sheet to the toolbox wherever it was dragged: horizontal edge with more
    // room wins (sheet is 230dp wide), and it opens above the button unless the button is
    // near the top, in which case it opens below.
    val sheetW = dp(260)
    val sheetHGuess = dp(420)
    val spaceRight = root.width - fabLp.rightMargin - fabLp.width
    val spaceLeft = fabLp.rightMargin
    val onRight = spaceRight >= sheetW || spaceRight >= spaceLeft
    val fabTopY = root.height - fabLp.bottomMargin - fabLp.height
    val openBelow = fabTopY < sheetHGuess
    val lp = FrameLayout.LayoutParams(sheetW, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
        if (onRight) {
            gravity = Gravity.END
            rightMargin = dp(14)
        } else {
            gravity = Gravity.START
            leftMargin = dp(14)
        }
        if (openBelow) {
            gravity = gravity or Gravity.TOP
            topMargin = fabTopY + fabLp.height + dp(10)
            bottomMargin = dp(16)   // the far margin caps the height; the sheet scrolls past it
        } else {
            gravity = gravity or Gravity.BOTTOM
            bottomMargin = fabLp.bottomMargin + fabLp.height + dp(10)
            topMargin = dp(16)
        }
    }
    root.addView(sheetBox, lp)
}

fun Activity.closeQuickSheet(root: FrameLayout) {
    root.findViewWithTag<View>("quicksheet")?.let { root.removeView(it) }
    root.findViewWithTag<View>("quicksheetdim")?.let { root.removeView(it) }
}

/** Opens [url] in the browser (an "app:" link acts inside the app); a phone with no browser gets a short message. */
fun Activity.openUrl(url: String) {
    if (url.isEmpty()) return
    AppLink.intent(this, url)?.let { startActivity(it); return }
    try {
        startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
    } catch (e: Exception) {
        android.widget.Toast.makeText(this, "Cannot open link", android.widget.Toast.LENGTH_SHORT).show()
    }
}

/** Distance of [v]'s top edge from [ancestor]'s, through the views in between. */
fun yIn(v: View, ancestor: View): Int {
    var y = 0
    var c: View? = v
    while (c != null && c !== ancestor) {
        y += c.top
        c = c.parent as? View
    }
    return y
}

fun lp(w: Int, h: Int, weight: Float = 0f) = android.widget.LinearLayout.LayoutParams(w, h, weight)

/**
 * A Home section that folds like the Settings cards (R2): a header with an icon, the title, a one-line [summary]
 * and a chevron that always shows, over a [body]. Open the first time; the fold state is remembered per [key].
 * [hint] is the one-time "Tap a heading to fold it" line under the header; Home shows it on the first card only.
 */
class Fold(val card: LinearLayout, val body: LinearLayout, val hint: TextView, private val summaryTv: TextView) {
    internal var describe: () -> Unit = {}
    fun summary(s: String) { summaryTv.text = s; summaryTv.visibility = if (s.isEmpty()) View.GONE else View.VISIBLE; describe() }

    companion object {
        private fun sp(ctx: Context) = ctx.getSharedPreferences("ui", Context.MODE_PRIVATE)
        fun isOpen(ctx: Context, key: String) = sp(ctx).getBoolean("fold:$key", true)
        fun setOpen(ctx: Context, key: String, open: Boolean) = sp(ctx).edit().putBoolean("fold:$key", open).apply()
        /** The hint goes once anything has been folded. */
        fun hintDone(ctx: Context) = sp(ctx).getBoolean("foldHintDone", false)
        fun setHintDone(ctx: Context) = sp(ctx).edit().putBoolean("foldHintDone", true).apply()

        /** Shows the hint under the first visible card of [folds] only, until something has been folded. */
        fun showHint(ctx: Context, folds: List<Fold?>) {
            fun shown(v: View): Boolean { var x: View? = v; repeat(3) { if (x == null) return true; if (x!!.visibility != View.VISIBLE) return false; x = x!!.parent as? View }; return true }
            val first = if (hintDone(ctx)) null else folds.firstOrNull { it != null && it.card.parent != null && shown(it.card) }
            folds.forEach { it?.hint?.visibility = if (it === first && isOpenTag(it!!)) View.VISIBLE else View.GONE }
        }
        private fun isOpenTag(f: Fold) = f.body.visibility == View.VISIBLE
    }
}

/** A ring that fills clockwise from the top as [frac] (0..1) of something is done: "Get set up" before it is complete. */
class ProgressRing(private val frac: Float, private val track: Int, private val fill: Int, private val stroke: Float) : android.graphics.drawable.Drawable() {
    private val p = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply { style = android.graphics.Paint.Style.STROKE; strokeWidth = stroke; strokeCap = android.graphics.Paint.Cap.ROUND }
    override fun draw(c: android.graphics.Canvas) {
        val b = bounds; val r = android.graphics.RectF(b.left + stroke, b.top + stroke, b.right - stroke, b.bottom - stroke)
        p.color = track; c.drawArc(r, 0f, 360f, false, p)
        p.color = fill; c.drawArc(r, -90f, 360f * frac.coerceIn(0.03f, 1f), false, p)
    }
    override fun setAlpha(alpha: Int) {}
    override fun setColorFilter(cf: android.graphics.ColorFilter?) {}
    @Deprecated("Deprecated in Java")
    override fun getOpacity() = android.graphics.PixelFormat.TRANSLUCENT
}

fun Activity.foldCard(title: String, icon: Int, key: String, iconDrawable: android.graphics.drawable.Drawable? = null, onToggle: (Boolean) -> Unit = {}): Fold {
    val ctx = this
    val card = LinearLayout(ctx).apply {
        orientation = LinearLayout.VERTICAL
        background = roundBg(Ui.BAR, Ui.BORDER, ctx, Radius.LG)
    }
    val head = LinearLayout(ctx).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        minimumHeight = dp(Ui.touch(56))
        setPadding(dp(14), dp(6), dp(10), dp(6))
        isClickable = true
        background = rippleBg(0, 0, ctx, Radius.LG)
    }
    head.addView(ImageView(ctx).apply {
        if (iconDrawable != null) setImageDrawable(iconDrawable) else { setImageResource(icon); setColorFilter(Ui.CYAN) }
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
    },
        LinearLayout.LayoutParams(dp(24), dp(24)).apply { rightMargin = dp(12) })
    val texts = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
    texts.addView(tv(title, Type.BODY_L, Ui.TEXT, true).apply { if (Build.VERSION.SDK_INT >= 28) isAccessibilityHeading = true })
    val summary = tv("", Type.CAPTION, Ui.DIM).apply { visibility = View.GONE }
    texts.addView(summary)
    head.addView(texts, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
    val chevron = ImageView(ctx).apply { setImageResource(R.drawable.ic_chevron_right); setColorFilter(Ui.DIM); importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO }
    head.addView(chevron, LinearLayout.LayoutParams(dp(24), dp(24)))
    card.addView(head)
    val hint = tv("Tap a heading to fold it", Type.CAPTION, Ui.CYAN).apply { setPadding(dp(50), 0, dp(14), dp(8)); visibility = View.GONE }
    card.addView(hint)
    val body = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(12), 0, dp(12), dp(12)) }
    card.addView(body)
    val f = Fold(card, body, hint, summary)
    fun draw(open: Boolean) {
        body.visibility = if (open) View.VISIBLE else View.GONE
        chevron.rotation = if (open) 90f else 0f
        f.describe()
    }
    f.describe = {
        val open = body.visibility == View.VISIBLE
        head.contentDescription = "$title. ${summary.text}. " + if (open) "Open, tap to fold" else "Folded, tap to open"
    }
    draw(Fold.isOpen(ctx, key))
    head.setOnClickListener {
        val open = body.visibility != View.VISIBLE
        (card.parent as? ViewGroup)?.let { android.transition.TransitionManager.beginDelayedTransition(it, android.transition.AutoTransition().setDuration(160)) }
        Fold.setOpen(ctx, key, open)
        if (!open) { Fold.setHintDone(ctx); hint.visibility = View.GONE }
        draw(open)
        onToggle(open)
    }
    return f
}

/** Lays its children out left to right and wraps them onto the next line when they don't fit (Oli's reply buttons, Q5). */
class FlowRow(ctx: Context, private val gapPx: Int) : ViewGroup(ctx) {
    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val maxW = MeasureSpec.getSize(widthMeasureSpec) - paddingLeft - paddingRight
        var x = 0; var y = 0; var lineH = 0; var widest = 0
        for (i in 0 until childCount) {
            val c = getChildAt(i)
            if (c.visibility == View.GONE) continue
            c.measure(MeasureSpec.makeMeasureSpec(maxW, MeasureSpec.AT_MOST), MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED))
            if (x > 0 && x + c.measuredWidth > maxW) { x = 0; y += lineH + gapPx; lineH = 0 }
            x += c.measuredWidth + gapPx
            widest = maxOf(widest, x - gapPx)
            lineH = maxOf(lineH, c.measuredHeight)
        }
        setMeasuredDimension(resolveSize(widest + paddingLeft + paddingRight, widthMeasureSpec), y + lineH + paddingTop + paddingBottom)
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        val maxW = r - l - paddingLeft - paddingRight
        var x = 0; var y = 0; var lineH = 0
        val rtl = layoutDirection == View.LAYOUT_DIRECTION_RTL
        for (i in 0 until childCount) {
            val c = getChildAt(i)
            if (c.visibility == View.GONE) continue
            if (x > 0 && x + c.measuredWidth > maxW) { x = 0; y += lineH + gapPx; lineH = 0 }
            val left = if (rtl) maxW - x - c.measuredWidth else x
            c.layout(paddingLeft + left, paddingTop + y, paddingLeft + left + c.measuredWidth, paddingTop + y + c.measuredHeight)
            x += c.measuredWidth + gapPx
            lineH = maxOf(lineH, c.measuredHeight)
        }
    }
}
