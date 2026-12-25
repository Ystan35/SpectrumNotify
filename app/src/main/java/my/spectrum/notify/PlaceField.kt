package my.spectrum.notify

import android.app.Activity
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.text.Editable
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import java.util.Locale

/**
 * What a place is (R6), with the tag, colour and icon it gets in every list and on the map: a UM shuttle stop, a
 * Rapid KL stop, an LRT / MRT station, a residential college, a faculty or building, or one of your own places.
 */
enum class PlaceKind(val tag: String, val head: String) {
    MINE("Your place", "Your places"),
    BUILDING("Building", "Faculties and buildings"),
    COLLEGE("College", "Residential colleges"),
    UM_STOP("UM shuttle", "UM shuttle stops"),
    RAIL("Station", "LRT and MRT stations"),
    RAPID("Rapid KL", "Rapid KL stops");

    companion object {
        fun of(p: ShuttleModel.Place): PlaceKind {
            val n = p.name.lowercase(Locale.ROOT)
            return when {
                MyPlaces.isMine(p.id) -> MINE
                p.isRail -> RAIL
                p.isRapid -> RAPID
                // a college is a college, with or without a stop of its own (KK2 has none: bus to KK1, then walk)
                " rc" in "$n " || "residential" in n || "kolej kediaman" in n || "international house" in n -> COLLEGE
                !p.isStop || n.startsWith("faculty") || n.startsWith("academy") || n.startsWith("fakulti") || "pasum" in n -> BUILDING
                else -> UM_STOP
            }
        }

        /** The tag's text: a station says LRT or MRT. */
        fun tagOf(p: ShuttleModel.Place): String = of(p).let { k ->
            when {
                k == RAIL -> p.name.substringBefore(' ').ifEmpty { k.tag }
                // one stop for both (UM Central is Rapid KL's Perpustakaan UM)
                k == UM_STOP && p.rapidName.isNotEmpty() -> "UM + Rapid KL"
                else -> k.tag
            }
        }

        fun icon(k: PlaceKind): Int = when (k) {
            MINE -> R.drawable.lk_star
            BUILDING -> R.drawable.lk_school
            COLLEGE -> R.drawable.lk_home
            UM_STOP -> R.drawable.lk_bus
            RAIL -> R.drawable.ic_train
            RAPID -> R.drawable.lk_bus
        }

        /** Tag background and ink, readable in light and dark (4.5:1 or more). */
        fun colours(k: PlaceKind): Pair<Int, Int> = when (k) {
            RAPID -> if (Ui.dark) 0xFF1F3A27.toInt() to 0xFF9BE3AE.toInt() else 0xFFD7EEDD.toInt() to 0xFF0B4F20.toInt()
            RAIL -> if (Ui.dark) 0xFF33284A.toInt() to 0xFFD4C2FF.toInt() else 0xFFE8E2F4.toInt() to 0xFF4A2D82.toInt()
            UM_STOP -> if (Ui.dark) 0xFF1B2F48.toInt() to 0xFFB5D6FF.toInt() else 0xFFDCE9F7.toInt() to 0xFF123A66.toInt()
            else -> if (Ui.dark) 0xFF2A323C.toInt() to 0xFFC9D3DE.toInt() else 0xFFE6EBF1.toInt() to 0xFF33404E.toInt()
        }
    }
}

/** The routes that stop at [id]: "AB, BA, D" (UM shuttle) or "750 · 751 · T789" (Rapid KL), each once. */
fun routesAt(d: ShuttleModel.Data, id: String): String =
    d.routes.filter { id in it.stops }.map { it.id }.distinct().joinToString(" · ")

/** One line under a place's name: its kind, and the routes or line that serve it. */
fun placeDetail(d: ShuttleModel.Data, p: ShuttleModel.Place): String {
    val k = PlaceKind.of(p)
    val routes = routesAt(d, p.id)
    return when (k) {
        PlaceKind.RAIL -> p.line.ifEmpty { "Station" }
        PlaceKind.RAPID -> "Rapid KL" + if (routes.isNotEmpty()) " · $routes" else ""
        PlaceKind.UM_STOP -> umAndRapid(d, p)
        PlaceKind.MINE -> "Your place"
        else -> listOfNotNull(k.tag, p.aka.filter { a -> !p.name.contains(a, true) && a.none { it == ' ' } }.joinToString(", ").ifEmpty { null },
            routes.ifEmpty { null }?.let { "stop: $it" }).joinToString(" · ")
    }
}

/** "UM shuttle AB · D · Rapid KL T789 · 750, its stop Perpustakaan UM (KL1109)" for a stop both use. */
private fun umAndRapid(d: ShuttleModel.Data, p: ShuttleModel.Place): String {
    val at = d.routes.filter { p.id in it.stops }
    val um = at.filter { it.operator != "rapid" }.map { it.id }.distinct()
    val rapid = at.filter { it.operator == "rapid" }.map { it.id }.distinct()
    return listOfNotNull(
        "UM shuttle" + if (um.isNotEmpty()) " " + um.joinToString(" · ") else "",
        if (rapid.isNotEmpty()) "Rapid KL " + rapid.joinToString(" · ") + (if (p.rapidName.isNotEmpty()) ", its stop ${p.rapidName}" else "") else null,
    ).joinToString(" · ")
}

/** A small rounded tag ("Rapid KL", "LRT") in the kind's colours. */
fun Activity.kindTag(p: ShuttleModel.Place): TextView {
    val (bg, ink) = PlaceKind.colours(PlaceKind.of(p))
    return tv(PlaceKind.tagOf(p), Type.CAPTION, ink, true).apply {
        setPadding(dp(8), dp(2), dp(8), dp(2))
        background = GradientDrawable().apply { cornerRadius = dp(Radius.PILL).toFloat(); setColor(bg) }
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        maxLines = 1
    }
}

/** The kind's icon in a rounded square of its colours. */
fun Activity.kindIcon(k: PlaceKind, sizeDp: Int = 32): View {
    val (bg, ink) = PlaceKind.colours(k)
    return ImageView(this).apply {
        setImageResource(PlaceKind.icon(k)); setColorFilter(ink)
        val pad = dp(sizeDp / 5); setPadding(pad, pad, pad, pad)
        background = GradientDrawable().apply { cornerRadius = dp(Radius.SM).toFloat(); setColor(bg) }
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
    }
}

/** The ids you picked lately in any place field, newest first (shown before you type). */
object RecentPlaces {
    private fun sp(a: Activity) = a.applicationContext.getSharedPreferences("shuttle", Activity.MODE_PRIVATE)
    fun get(a: Activity): List<String> = sp(a).getString("recentPlaces", "").orEmpty().split(';').filter { it.isNotEmpty() }
        .map { Shuttle.data(a).resolve(it) }.distinct()
    fun add(a: Activity, id: String) {
        if (id.isEmpty() || id.startsWith("@")) return
        sp(a).edit().putString("recentPlaces", (listOf(id) + get(a).filter { it != id }).take(5).joinToString(";")).apply()
    }
}

/**
 * What was typed, ready to match: lower case, and a college number however it is written ("kk 8", "KK-8",
 * "kolej 8", "kolej kediaman 8" are all "kk8").
 */
fun placeWords(q: String): List<String> =
    q.lowercase(Locale.ROOT).replace(COLLEGE_NO, "kk$1").split(SPACES).filter { it.isNotBlank() }

// compiled once: matching runs these for every place at every key typed
private val COLLEGE_NO = Regex("""\b(?:kk|kolej(?:\s+kediaman)?)[\s\-]*(\d{1,2})\b""")
private val SPACES = Regex("\\s+")
private val NAME_BREAK = Regex("[^a-z0-9']+")
private val NOT_ALNUM = Regex("[^a-z0-9]")

/** A station's name without the mode in front ("MRT Putrajaya Sentral" → "putrajaya sentral"), lower case. */
private val MODE = Regex("""^(?:lrt|mrt|monorail|brt|ktm)\s+""")
private fun bareName(p: ShuttleModel.Place) = p.name.lowercase(Locale.ROOT).replace(MODE, "")

/**
 * How well a place answers [words]: 0 = its name, its name without "LRT"/"MRT"/…, a short name or its id is exactly
 * what was typed ("kk1" is TAR, before KK10–KK13; "LRT Ampang" before LRT Ampang Park), 1 = the name (with or
 * without the mode) or a short name starts with it, 2 = every word starts a word of the name, 3 = a match only
 * through the line or a short name ("Putrajaya Sentral" finds Sri Damansara Sentral on the Putrajaya line last).
 */
fun placeRank(p: ShuttleModel.Place, words: List<String>): Int {
    val q = words.joinToString(" ")
    val name = p.name.lowercase(Locale.ROOT)
    val bare = bareName(p)
    val akas = p.aka.map { it.lowercase(Locale.ROOT) }
    val parts = name.split(NAME_BREAK).filter { it.isNotEmpty() }
    return when {
        name == q || bare == q || akas.any { it == q } || p.id.lowercase(Locale.ROOT) == q -> 0
        name.startsWith(q) || bare.startsWith(q) || akas.any { it.startsWith(q) } -> 1
        words.all { w -> parts.any { it.startsWith(w) } } -> 2
        else -> 3
    }
}

/**
 * Places matching what was typed, best first: exact short names, then names that start with it, then the rest; within
 * each, nearer UM first ("perpustakaan" is UM Central, Rapid KL's Perpustakaan UM, before a library in PJ).
 */
fun rankPlaces(all: Collection<ShuttleModel.Place>, typed: String): List<ShuttleModel.Place> {
    val words = placeWords(typed)
    if (words.isEmpty()) return emptyList()
    // each hit's sort keys once, not at every comparison: rank, then in steps of 500 m (campus first), then name
    class Hit(val place: ShuttleModel.Place, val rank: Int, val far: Int, val name: String)
    return all.filter { placeMatches(it, words) }
        .map { p -> Hit(p, placeRank(p, words), p.lat?.let { MyPlaces.metersFromUm(it, p.lng ?: 0.0) / 500 } ?: 0, p.name.lowercase(Locale.ROOT)) }
        .sortedWith(compareBy<Hit> { it.rank }.thenBy { it.far }.thenBy { it.name })
        .map { it.place }
}

/** Does every word of [q] start a word of the place's name, one of its short names, or its id ("api" finds "(API)", not "Rapid")? */
fun placeMatches(p: ShuttleModel.Place, words: List<String>): Boolean {
    val parts = p.name.lowercase(Locale.ROOT).split(NAME_BREAK).filter { it.isNotEmpty() }
    val akas = p.aka.flatMap { it.lowercase(Locale.ROOT).split(" ") }
    val line = p.line.lowercase(Locale.ROOT).split(" ")
    if (words.all { w -> parts.any { it.startsWith(w) } || akas.any { it.startsWith(w) } || line.any { it.startsWith(w) } ||
        p.id.lowercase(Locale.ROOT).startsWith(w) }) return true
    // written apart or together: "mid valley" finds "Midvalley", "bangsarsouth" finds "Bangsar South"
    if (words.size < 2 && words.none { it.length >= 6 }) return false
    val joined = words.joinToString("")
    val names = (listOf(p.name) + p.aka).map { it.lowercase(Locale.ROOT) }
    return names.any { n ->
        val flat = n.replace(NOT_ALNUM, "")
        val wordsOf = n.split(NAME_BREAK).filter { it.isNotEmpty() }
        // from the start of a word of the name, ignoring the spaces
        wordsOf.indices.any { i -> wordsOf.drop(i).joinToString("").startsWith(joined) } || (words.size == 1 && flat.startsWith(joined))
    }
}

/**
 * One field for choosing a place (R4): you type into it on the screen itself, and the matches appear right under it,
 * grouped (your places, faculties and buildings, colleges, UM shuttle stops, stations, Rapid KL stops) with a tag
 * for each kind. Before you type it lists [none], your home stop and your recent picks. ✕ clears what you typed.
 * [onMore] adds "Search the map for …" (the Where to? screen) after the matches. [shown] is what the field says when
 * [selected] is not one of the places ("Your location").
 */
fun Activity.placeField(
    title: String, hint: String, selected: String, only: (ShuttleModel.Place) -> Boolean = { true },
    none: String? = null, shown: String? = null, onMore: ((String) -> Unit)? = null,
    /** Where the matches open: under the field (default), or a full-width box the caller puts under the field's row. */
    listHost: LinearLayout? = null, onPick: (String) -> Unit,
): LinearLayout {
    val d = Shuttle.data(this)
    val all = Shuttle.placesForPicker(this).filter(only)
    // the box takes the screen's first focus, so no list opens until you tap the field
    val box = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        isFocusableInTouchMode = true; descendantFocusability = ViewGroup.FOCUS_BEFORE_DESCENDANTS
    }
    var current = selected
    // the box shows the name only (its short names are in the list, and would push the tag off)
    fun labelOf(id: String): String = d.places[id]?.name ?: if (id.isEmpty()) none.orEmpty() else shown ?: id

    val row = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
        minimumHeight = dp(Ui.touch(48)); setPadding(dp(12), 0, dp(4), 0)
        background = roundBg(Ui.BAR, Ui.BORDER_STRONG, this@placeField, Radius.SM)
    }
    row.addView(ImageView(this).apply { setImageResource(R.drawable.ic_search); setColorFilter(Ui.DIM); importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO },
        LinearLayout.LayoutParams(dp(20), dp(20)).apply { rightMargin = dp(8) })
    val edit = EditText(this).apply {
        background = null; setPadding(0, dp(10), 0, dp(10))
        textSize = Type.BODY * Ui.fontScale; setTextColor(Ui.TEXT); setHintTextColor(Ui.DIM)
        this.hint = hint; setSingleLine(); imeOptions = EditorInfo.IME_ACTION_SEARCH
        // after setSingleLine (which sets the height in lines): the whole row height is the place to tap
        minHeight = dp(Ui.touch(48))
        setText(labelOf(selected)); contentDescription = title
    }
    row.addView(edit, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
    val tagBox = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
    row.addView(tagBox, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { leftMargin = dp(6) })
    val clear = ImageView(this).apply {
        setImageResource(R.drawable.ic_close); setColorFilter(Ui.DIM); setPadding(dp(12), dp(12), dp(12), dp(12))
        background = rippleBg(Ui.BAR, 0, this@placeField, Radius.PILL); contentDescription = "Clear"
    }
    row.addView(clear, LinearLayout.LayoutParams(dp(Ui.touch(48)), dp(Ui.touch(48))))
    box.addView(row, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
    val list = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL; visibility = View.GONE
        setPadding(0, dp(4), 0, dp(6))
        background = roundBg(Ui.RAISED, Ui.RAISED_BORDER, this@placeField, Radius.MD)
        elevation = dp(3).toFloat()
    }
    (listHost ?: box).addView(list, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(4) })

    fun showTag() {
        tagBox.removeAllViews()
        val p = d.places[current]
        if (p != null && !edit.hasFocus()) tagBox.addView(kindTag(p))
        clear.visibility = if (edit.hasFocus() && edit.text.isNotEmpty()) View.VISIBLE else View.GONE
    }
    fun close() {
        list.visibility = View.GONE
        edit.clearFocus()
        (getSystemService(android.content.Context.INPUT_METHOD_SERVICE) as InputMethodManager).hideSoftInputFromWindow(edit.windowToken, 0)
    }
    fun pick(id: String) {
        current = id
        RecentPlaces.add(this, id)
        edit.setText(labelOf(id))
        close(); showTag()
        onPick(id)
    }
    var firstHit: String? = null

    fun fill(q: String) {
        list.removeAllViews()
        firstHit = null
        val words = placeWords(q)
        fun head(t: String) = list.addView(tv(t, Type.CAPTION, Ui.CYAN, true).apply {
            setPadding(dp(12), dp(10), dp(12), dp(2)); if (android.os.Build.VERSION.SDK_INT >= 28) isAccessibilityHeading = true
        })
        fun row(p: ShuttleModel.Place?, label: String, sub: String, kind: PlaceKind?, onClick: () -> Unit) {
            val r = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
                minimumHeight = dp(Ui.touch(52)); setPadding(dp(12), dp(6), dp(12), dp(6))
                background = rippleBg(Ui.RAISED, 0, this@placeField, Radius.SM); isClickable = true
                setOnClickListener { onClick() }
                contentDescription = listOf(label, sub).filter { it.isNotEmpty() }.joinToString(", ")
            }
            if (kind != null) r.addView(kindIcon(kind), LinearLayout.LayoutParams(dp(32), dp(32)).apply { rightMargin = dp(12) })
            val texts = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
            texts.addView(tv(label, Type.BODY, Ui.TEXT, true).apply { maxLines = 2 })
            if (sub.isNotEmpty()) texts.addView(tv(sub, Type.CAPTION, Ui.DIM).apply { maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END })
            r.addView(texts, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            // your own places: hold to move, rename or delete
            if (p != null && MyPlaces.isMine(p.id)) r.setOnLongClickListener { manageMyPlace(p) { Shuttle.invalidate(); close() }; true }
            list.addView(r, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        }
        fun placeRow(p: ShuttleModel.Place) = row(p, p.label(), placeDetail(d, p), PlaceKind.of(p)) { pick(p.id) }

        if (words.isEmpty()) {
            if (none != null) row(null, none, "", null) { pick("") }
            val home = Shuttle.homeId(this)
            val starters = (listOf(home) + RecentPlaces.get(this)).distinct().mapNotNull { d.places[it] }.filter(only).take(5)
            if (starters.isNotEmpty()) {
                head("Your home stop and recent picks")
                starters.forEach { placeRow(it) }
            }
            if (starters.isEmpty() && none == null) list.addView(tv("Type a name or a short name: FSKTM, KK12, library, LRT…", Type.LABEL, Ui.DIM).apply { setPadding(dp(12), dp(12), dp(12), dp(12)) })
            onMore?.let { more -> row(null, "Search the map", "Shops, malls, stations, anywhere", PlaceKind.MINE) { close(); more("") } }
            return
        }
        // the matches, by kind; an exact short name ("kk1") or a name that starts with what you typed first
        val hits = rankPlaces(all, q)
        firstHit = hits.firstOrNull()?.id
        // the group with the best match first ("KL Sentral": the stations, not UM Central's Rapid KL code KL1109);
        // groups that match as well keep their usual order
        val byKind = hits.groupBy { PlaceKind.of(it) }
        val kinds = PlaceKind.entries.sortedBy { k -> byKind[k]?.minOf { placeRank(it, words) } ?: 9 }
        for (k in kinds) {
            val inK = byKind[k] ?: continue
            head(k.head)
            // long groups (Rapid KL has many stops) show a few, then the rest on request
            val cap = if (k == PlaceKind.RAPID || k == PlaceKind.UM_STOP) 4 else 6
            inK.take(cap).forEach { placeRow(it) }
            if (inK.size > cap) row(null, "Show ${inK.size - cap} more: ${k.head}", "", null) {
                val at = list.indexOfChild(list.getChildAt(list.childCount - 1))
                list.removeViewAt(at)
                inK.drop(cap).forEachIndexed { i, p -> placeRow(p); list.addView(list.getChildAt(list.childCount - 1).also { list.removeViewAt(list.childCount - 1) }, at + i) }
            }
        }
        if (hits.isEmpty() && onMore == null) list.addView(tv("Nothing matches \"${q.trim()}\".", Type.LABEL, Ui.DIM).apply { setPadding(dp(12), dp(12), dp(12), dp(12)) })
        onMore?.let { more ->
            head("Anywhere else")
            row(null, "Search the map for \"${q.trim()}\"", "Shops, malls, stations, anywhere: with a photo to check it's the one", PlaceKind.MINE) { close(); more(q.trim()) }
        }
    }

    edit.setOnFocusChangeListener { _, has ->
        if (has) {
            // start from an empty box (what was picked is still kept until you pick again)
            edit.setText("")
            fill(""); list.visibility = View.VISIBLE
        } else {
            // another field took over: this one's list closes and shows what is picked
            list.visibility = View.GONE
            edit.setText(labelOf(current))
        }
        showTag()
    }
    edit.addTextChangedListener(object : TextWatcher {
        override fun afterTextChanged(e: Editable?) { if (edit.hasFocus()) { fill(e?.toString().orEmpty()); list.visibility = View.VISIBLE }; showTag() }
        override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
        override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
    })
    // Search on the keyboard: the first match
    edit.setOnEditorActionListener { _, action, _ ->
        if (action == EditorInfo.IME_ACTION_SEARCH) { firstHit?.let { pick(it) } ?: onMore?.let { m -> close(); m(edit.text.toString().trim()) }; true } else false
    }
    clear.setOnClickListener { edit.setText(""); edit.requestFocus() }
    showTag()
    return box
}

/**
 * The field as before for Settings → Home stop and the class editor (now [placeField]): [selected] is the place's
 * id, [text] what to show when it is none of the places.
 */
fun Activity.pickerField(
    text: String, title: String, only: (ShuttleModel.Place) -> Boolean = { true }, none: String? = null, selected: String = "",
    onPick: (String) -> Unit,
): View = placeField(title, "Search, e.g. FSKTM, KK12, library", selected, only, none, shown = text) { onPick(it) }
