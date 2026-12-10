package my.spectrum.notify

import android.app.Activity
import android.content.Context
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.TextUtils
import android.text.style.StyleSpan
import android.view.Gravity
import android.view.View
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView

/**
 * What changed in each version, for the people using the app. The words are CHANGELOG.md's, bundled at build time
 * as the asset whatsnew.md (see app/build.gradle.kts), so the app, the GitHub release and the changelog never differ.
 *
 * After an update Home shows a card once ([pending]); Settings → App & maintenance → What's new shows the last few
 * versions any time. "Behind the scenes" items are for the developer and are left out.
 */
object WhatsNew {
    /** One change: [headline] is its bold lead ("Phone calendar in the app"); [text] is the whole line, ** marks kept. */
    data class Item(val headline: String, val text: String)
    data class Entry(val name: String, val code: Int, val summary: String, val items: List<Item>)

    /** Versions combined on the Home card when several were skipped; the Settings page shows [PAGE_MAX]. */
    const val CARD_MAX = 3
    const val PAGE_MAX = 5
    private const val ASSET = "whatsnew.md"

    private val HEAD = Regex("""^##\s+(\S+)\s+\(versionCode\s+(\d+)\)""")
    private val LEAD = Regex("""^\*\*(.+?)\*\*""")
    private val BOLD = Regex("""\*\*(.+?)\*\*""")

    /**
     * Reads the changelog: "## 0.39.0 (versionCode 105)", then the one-line summary, then "- " items. Sections
     * without a versionCode ("## Unreleased", the oldest ones) are skipped: phones never run them.
     */
    fun parse(md: String): List<Entry> {
        val out = ArrayList<Entry>()
        var name = ""
        var code = -1
        var summary = ""
        var items = ArrayList<Item>()
        var skipping = false   // inside a "Behind the scenes" item: its wrapped lines go too
        fun flush() {
            if (code > 0) out.add(Entry(name, code, summary, items.toList()))
            code = -1
        }
        for (raw in md.lineSequence()) {
            val line = raw.trim().replace("`", "")
            if (line.startsWith("## ")) {
                flush()
                skipping = false
                val m = HEAD.find(line) ?: continue
                name = m.groupValues[1]
                code = m.groupValues[2].toInt()
                summary = ""
                items = ArrayList()
                continue
            }
            if (code < 0 || line.isEmpty() || line.startsWith(">") || line.startsWith("#")) continue
            if (line.startsWith("- ") || line.startsWith("* ")) {
                val body = line.drop(2).trim()
                val headline = LEAD.find(body)?.groupValues?.get(1)?.trim()?.trimEnd(':', '.')?.trim() ?: shortHead(body)
                skipping = headline.equals("Behind the scenes", ignoreCase = true)
                if (!skipping) items.add(Item(headline, body))
            } else if (items.isEmpty() && !skipping && summary.isEmpty()) {
                summary = line
            } else if (!skipping && items.isNotEmpty()) {
                // a long item wrapped onto the next line
                val last = items.removeAt(items.size - 1)
                items.add(last.copy(text = last.text + " " + line))
            }
        }
        flush()
        return out.sortedByDescending { it.code }
    }

    /** An item with no bold lead: its first words, up to the first colon or full stop. */
    private fun shortHead(body: String): String {
        val plain = body.replace("**", "")
        val cut = plain.indexOfFirst { it == ':' || it == '.' }.let { if (it in 1..60) it else -1 }
        return if (cut > 0) plain.substring(0, cut).trim()
        else if (plain.length <= 60) plain else plain.take(57).substringBeforeLast(' ') + "…"
    }

    /** [text] with its **bold** parts in bold, ready for a TextView. */
    fun styled(text: String): CharSequence {
        val sb = SpannableStringBuilder()
        var at = 0
        for (m in BOLD.findAll(text)) {
            sb.append(text, at, m.range.first)
            val start = sb.length
            sb.append(m.groupValues[1])
            sb.setSpan(StyleSpan(Typeface.BOLD), start, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            at = m.range.last + 1
        }
        sb.append(text, at, text.length)
        return sb
    }

    @Volatile private var cache: List<Entry>? = null

    /** Every version, newest first; empty (and the error recorded) if the bundled file is missing or broken. */
    fun entries(ctx: Context): List<Entry> = cache ?: Guard.step(ctx, "what's new", emptyList()) {
        ctx.assets.open(ASSET).bufferedReader().use { parse(it.readText()) }.also { cache = it }
    }

    internal fun resetForTest() { cache = null }

    /** This version and the ones before it that this phone has not shown yet (at most [CARD_MAX]), newest first. */
    fun pending(ctx: Context): List<Entry> {
        val p = Prefs(ctx)
        val now = p.buildVersionCode
        if (now <= 0 || p.whatsNewSeen >= now) return emptyList()
        return entries(ctx).filter { it.code > p.whatsNewSeen && it.code <= now }.take(CARD_MAX)
    }

    /** The last [PAGE_MAX] versions up to this one, for Settings. */
    fun recent(ctx: Context): List<Entry> {
        val now = Prefs(ctx).buildVersionCode
        return entries(ctx).filter { now <= 0 || it.code <= now }.take(PAGE_MAX)
    }

    fun markSeen(ctx: Context) {
        val p = Prefs(ctx)
        p.whatsNewSeen = p.buildVersionCode
    }

    /** The installed version changed (App.onCreate): a new install has nothing to catch up on, the tour comes first. */
    fun onVersionChange(ctx: Context, code: Int, freshInstall: Boolean) {
        if (freshInstall) Prefs(ctx).whatsNewSeen = code
    }
}

/**
 * Home's card after an update: the version, its summary, up to 4 headlines, See all and Got it. Drawn into
 * whatsNewBox; whatsNewSig keeps it from being rebuilt every 30 s. Never shown while the guide's tour is running.
 */
internal fun MainActivity.renderWhatsNew() {
    val pending = if (Guide.idle(this)) WhatsNew.pending(this) else emptyList()
    val sig = pending.joinToString(",") { it.code.toString() }
    if (sig == whatsNewSig) return
    whatsNewSig = sig
    val box = whatsNewBox
    box.removeAllViews()
    val newest = pending.firstOrNull() ?: return
    val items = pending.flatMap { it.items }

    val card = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(16), dp(6), dp(6), dp(10))
        background = roundBg(Ui.BAR, Ui.BORDER, this@renderWhatsNew, Radius.MD)
    }
    val head = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
    head.addView(tv("What's new in ${newest.name}", Type.BODY_L, Ui.TEXT, true).apply {
        if (Build.VERSION.SDK_INT >= 28) isAccessibilityHeading = true
    }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
    head.addView(ImageView(this).apply {
        setImageResource(R.drawable.ic_close)
        setColorFilter(Ui.DIM)
        scaleType = ImageView.ScaleType.CENTER
        contentDescription = "Hide what's new"
        background = rippleBg(Ui.BAR, 0, this@renderWhatsNew, Radius.PILL)
        setOnClickListener { WhatsNew.markSeen(this@renderWhatsNew); render() }
    }, LinearLayout.LayoutParams(dp(Ui.touch(48)), dp(Ui.touch(48))))
    card.addView(head)
    val inner = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(0, 0, dp(10), 0) }
    if (newest.summary.isNotEmpty()) inner.addView(tv(newest.summary, Type.BODY, Ui.TEXT))
    for (item in items.take(4)) inner.addView(tv("•  " + item.headline, Type.BODY, Ui.TEXT).apply {
        setPadding(0, dp(6), 0, 0); maxLines = 2; ellipsize = TextUtils.TruncateAt.END
    })
    val more = items.size - 4
    val older = pending.drop(1).map { it.name }
    val tail = listOfNotNull(
        if (more > 0) "+ $more more" else null,
        if (older.isNotEmpty()) "Also " + older.joinToString(" and ") else null,
    ).joinToString(" · ")
    if (tail.isNotEmpty()) inner.addView(tv(tail, Type.CAPTION, Ui.DIM).apply { setPadding(0, dp(6), 0, 0) })
    val buttons = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.END }
    buttons.addView(button("See all", Emphasis.SECONDARY) {
        WhatsNew.markSeen(this)
        render()
        showWhatsNew(pending)
    })
    buttons.addView(button("Got it", Emphasis.PRIMARY) { WhatsNew.markSeen(this); render() },
        LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { leftMargin = dp(8) })
    inner.addView(buttons, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(10) })
    card.addView(inner)
    box.addView(card, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { bottomMargin = dp(12) })
}

/** The full list as a bottom sheet: each version's summary and every item, bold leads kept. */
fun Activity.showWhatsNew(entries: List<WhatsNew.Entry>): android.app.AlertDialog {
    var dialog: android.app.AlertDialog? = null
    val sheet = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(20), dp(18), dp(20), dp(12))
        background = GradientDrawable().apply {
            cornerRadius = dp(Radius.LG).toFloat()
            setColor(Ui.RAISED)
            setStroke(dp(1), Ui.RAISED_BORDER)
        }
    }
    sheet.addView(tv("What's new", Type.HEADLINE, Ui.TEXT, true).apply {
        if (Build.VERSION.SDK_INT >= 28) isAccessibilityHeading = true
    })
    // the list scrolls inside the sheet; the sheet itself stops at 70% of the screen
    val maxH = (resources.displayMetrics.heightPixels * 0.7f).toInt()
    val scroll = object : ScrollView(this) {
        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) =
            super.onMeasure(widthMeasureSpec, View.MeasureSpec.makeMeasureSpec(maxH, View.MeasureSpec.AT_MOST))
    }
    val list = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
    if (entries.isEmpty()) list.addView(tv("Nothing to show for this version.", Type.BODY, Ui.DIM).apply { setPadding(0, dp(12), 0, 0) })
    entries.forEachIndexed { i, e ->
        list.addView(tv("Version ${e.name}", Type.LABEL, Ui.CYAN, true).apply {
            setPadding(0, dp(if (i == 0) 12 else 24), 0, 0)
            if (Build.VERSION.SDK_INT >= 28) isAccessibilityHeading = true
        })
        if (e.summary.isNotEmpty()) list.addView(tv(e.summary, Type.BODY_L, Ui.TEXT, true).apply { setPadding(0, dp(4), 0, 0) })
        for (item in e.items) list.addView(tv(WhatsNew.styled(item.text), Type.BODY, Ui.TEXT).apply {
            setPadding(0, dp(10), 0, 0)
            setLineSpacing(0f, 1.15f)
        })
    }
    scroll.addView(list)
    sheet.addView(scroll, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
    val close = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.END }
    close.addView(button("Close", Emphasis.PRIMARY) { dialog?.dismiss() })
    sheet.addView(close, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(12) })

    val dlg = android.app.AlertDialog.Builder(this, Ui.dialogTheme).setView(sheet).create()
    dialog = dlg
    dlg.show()
    dlg.window?.setLayout(android.view.WindowManager.LayoutParams.MATCH_PARENT, android.view.WindowManager.LayoutParams.WRAP_CONTENT)
    dlg.window?.setGravity(Gravity.BOTTOM)
    dlg.window?.setBackgroundDrawable(android.graphics.drawable.ColorDrawable(0))
    dlg.window?.addFlags(android.view.WindowManager.LayoutParams.FLAG_DIM_BEHIND)
    dlg.window?.setDimAmount(0.55f)
    return dlg
}
