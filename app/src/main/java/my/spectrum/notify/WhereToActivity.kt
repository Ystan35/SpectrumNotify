package my.spectrum.notify

import android.content.Intent
import android.graphics.BitmapFactory
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import org.json.JSONArray
import org.json.JSONObject
import org.osmdroid.util.GeoPoint
import java.util.Locale

/**
 * Where to? (R9): one screen to find any place, like a ride-hailing app's destination search. Your home stop and your
 * own places sit on top as one-tap chips; as you type, UM's places and stations show first, then any place on the
 * map (OpenStreetMap, nearest UM first; the phone's own place search when that cannot be reached), each with its
 * kind, area and distance from UM. A tap opens a confirm card over the map with a photo and a line about it
 * (Wikipedia, when it has an article) so you can see it is the right place before planning the trip.
 *
 * Answers the Shuttle screen with a place id ([RES_ID]), or a point and a name for a place that is not one of the
 * app's ([RES_NAME], [RES_LAT], [RES_LNG]).
 */
class WhereToActivity : BaseActivity() {
    companion object {
        const val EXTRA_QUERY = "q"
        /** Picking where you start, not where you go. */
        const val EXTRA_START = "start"
        const val RES_ID = "id"
        const val RES_NAME = "name"
        const val RES_LAT = "lat"
        const val RES_LNG = "lng"
        private const val RECENT = "recentDest"
        private const val PICK = "pendingPick"

        /**
         * The last place picked, kept for a minute in case its answer does not reach the Shuttle screen (Android may
         * rebuild that screen while this one is open). Taking it clears it.
         */
        fun takePick(a: android.app.Activity): JSONObject? {
            val sp = a.getSharedPreferences("shuttle", MODE_PRIVATE)
            val raw = sp.getString(PICK, null) ?: return null
            sp.edit().remove(PICK).apply()
            return try { JSONObject(raw).takeIf { System.currentTimeMillis() - it.optLong("t") < 60_000 } } catch (_: Exception) { null }
        }
    }

    private fun keepPick(o: JSONObject) =
        getSharedPreferences("shuttle", MODE_PRIVATE).edit().putString(PICK, o.put("start", start).put("t", System.currentTimeMillis()).toString()).commit()

    private lateinit var col: LinearLayout
    private lateinit var search: EditText
    private lateinit var results: LinearLayout
    private lateinit var listBox: LinearLayout
    private val handler = Handler(Looper.getMainLooper())
    private var seq = 0
    private var confirmMap: ShuttleMap? = null
    private val start get() = intent.getBooleanExtra(EXTRA_START, false)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        PlaceSearch.version = Feedback.versionName(this)
        col = screen(if (start) "Where from?" else "Where to?")
        listBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        col.addView(listBox)
        buildList()
        search.setText(intent.getStringExtra(EXTRA_QUERY).orEmpty())
        search.setSelection(search.text.length)
        search.requestFocus()
        search.postDelayed({ (getSystemService(INPUT_METHOD_SERVICE) as InputMethodManager).showSoftInput(search, 0) }, 200)
    }

    override fun onDestroy() { confirmMap?.onDestroy(); super.onDestroy() }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        // from the confirm card, back to the list
        if (confirmMap != null) { closeConfirm(); return }
        @Suppress("DEPRECATION") super.onBackPressed()
    }

    private fun buildList() {
        listBox.removeAllViews()
        // the search box: big, with ✕
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            minimumHeight = dp(Ui.touch(52)); setPadding(dp(14), 0, dp(4), 0)
            background = roundBg(Ui.RAISED, Ui.CYAN, this@WhereToActivity, Radius.SM)
        }
        row.addView(ImageView(this).apply { setImageResource(R.drawable.ic_search); setColorFilter(Ui.DIM); importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO },
            LinearLayout.LayoutParams(dp(22), dp(22)).apply { rightMargin = dp(10) })
        val old = if (::search.isInitialized) search.text.toString() else ""
        search = EditText(this).apply {
            background = null; setPadding(0, dp(12), 0, dp(12)); setSingleLine()
            textSize = Type.BODY_L * Ui.fontScale; setTextColor(Ui.TEXT); setHintTextColor(Ui.DIM)
            hint = "Search a place: mall, station, faculty…"; imeOptions = EditorInfo.IME_ACTION_SEARCH
            contentDescription = if (start) "Where from" else "Where to"
            setText(old)
        }
        row.addView(search, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        row.addView(ImageView(this).apply {
            setImageResource(R.drawable.ic_close); setColorFilter(Ui.DIM); setPadding(dp(12), dp(12), dp(12), dp(12))
            background = rippleBg(Ui.RAISED, 0, this@WhereToActivity, Radius.PILL); contentDescription = "Clear"
            setOnClickListener { search.setText(""); search.requestFocus() }
        }, LinearLayout.LayoutParams(dp(Ui.touch(48)), dp(Ui.touch(48))))
        listBox.addView(row, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(4) })

        // saved places as one-tap chips: home stop, your places, and "Save a place"
        val d = Shuttle.data(this)
        val chips = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        fun chip(icon: Int, label: String, desc: String, go: () -> Unit) = chips.addView(iconText(icon, label, Type.LABEL, Ui.TEXT, true).apply {
            minHeight = dp(Ui.touch(44)); setPadding(dp(12), 0, dp(14), 0); compoundDrawablePadding = dp(6)
            background = rippleBg(Ui.BAR, Ui.BORDER_STRONG, this@WhereToActivity, Radius.PILL); isClickable = true
            contentDescription = desc; setOnClickListener { go() }
        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { rightMargin = dp(8) })
        d.places[Shuttle.homeId(this)]?.let { h -> chip(R.drawable.lk_home, "Home", "Home: ${h.name}") { finishWith(h.id) } }
        d.places.values.filter { MyPlaces.isMine(it.id) }.forEach { p -> chip(R.drawable.lk_star, p.name.take(18), "Your place: ${p.name}") { finishWith(p.id) } }
        chip(R.drawable.ic_add, "Save a place", "Save a place of your own") { editPlace("", null, null, null) { id -> Shuttle.invalidate(); finishWith(id) } }
        listBox.addView(HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false; addView(chips) },
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(10) })
        // pick on the map: drop a pin (saved as one of your places)
        listBox.addView(iconText(R.drawable.ic_place, "Pick on the map", Type.BODY, Ui.CYAN, true).apply {
            minHeight = dp(Ui.touch(48)); setPadding(dp(4), dp(8), dp(4), dp(8)); compoundDrawablePadding = dp(10)
            background = rippleBg(Ui.BG, 0, this@WhereToActivity, Radius.SM); isClickable = true
            setOnClickListener { editPlace("", null, null, null) { id -> Shuttle.invalidate(); finishWith(id) } }
        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(6) })
        listBox.addView(View(this).apply { setBackgroundColor(Ui.BORDER) }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 1))
        results = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        listBox.addView(results)

        search.addTextChangedListener(object : android.text.TextWatcher {
            override fun afterTextChanged(e: android.text.Editable?) = fill(e?.toString().orEmpty())
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
        })
        search.setOnEditorActionListener { _, a, _ -> if (a == EditorInfo.IME_ACTION_SEARCH) { hideKeyboard(); true } else false }
        fill(old)
    }

    private fun hideKeyboard() = (getSystemService(INPUT_METHOD_SERVICE) as InputMethodManager).hideSoftInputFromWindow(search.windowToken, 0)

    private fun head(t: String) = results.addView(tv(t, Type.CAPTION, Ui.CYAN, true).apply {
        setPadding(0, dp(14), 0, dp(2)); if (android.os.Build.VERSION.SDK_INT >= 28) isAccessibilityHeading = true
    })

    /** One result: an icon in a rounded square, the name, its kind and area, and the distance from UM. */
    private fun row(icon: View, name: String, sub: String, km: Double?, at: Int = -1, go: () -> Unit) {
        val r = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            minimumHeight = dp(Ui.touch(60)); setPadding(dp(4), dp(8), dp(4), dp(8))
            background = rippleBg(Ui.BG, 0, this@WhereToActivity, Radius.SM); isClickable = true
            setOnClickListener { go() }
            contentDescription = listOfNotNull(name, sub.ifEmpty { null }, km?.let { kmText(it) + " from UM" }).joinToString(", ")
        }
        r.addView(icon, LinearLayout.LayoutParams(dp(36), dp(36)).apply { rightMargin = dp(12) })
        val texts = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        texts.addView(tv(name, Type.BODY, Ui.TEXT, true).apply { maxLines = 2 })
        if (sub.isNotEmpty()) texts.addView(tv(sub, Type.CAPTION, Ui.DIM).apply { maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END })
        r.addView(texts, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        if (km != null) r.addView(tv(kmText(km), Type.CAPTION, Ui.DIM).apply { setPadding(dp(8), 0, 0, 0) })
        if (at >= 0) results.addView(r, at) else results.addView(r)
    }

    private fun kmText(km: Double) = if (km < 1) "${(km * 1000).toInt() / 10 * 10} m" else "%.1f km".format(km)

    private fun foundIcon(f: PlaceSearch.Found): View {
        val k = when {
            f.osmValue == "bus_stop" || f.osmValue == "platform" || f.osmValue == "bus_station" -> PlaceKind.RAPID
            f.osmKey == "railway" || (f.osmKey == "public_transport" && f.osmValue == "station") -> PlaceKind.RAIL
            f.osmValue in setOf("university", "college", "school") -> PlaceKind.BUILDING
            else -> null
        }
        if (k != null) return kindIcon(k, 36)
        // any other place: a map pin, or a fork and knife for food, in plain grey (a star means one of your places)
        val (bg, ink) = PlaceKind.colours(PlaceKind.BUILDING)
        return android.widget.ImageView(this).apply {
            setImageResource(if (f.osmValue in setOf("restaurant", "fast_food", "cafe", "food_court")) R.drawable.lk_food else R.drawable.lk_map)
            setColorFilter(ink); val pad = dp(7); setPadding(pad, pad, pad, pad)
            background = android.graphics.drawable.GradientDrawable().apply { cornerRadius = dp(Radius.SM).toFloat(); setColor(bg) }
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
    }

    private fun fill(q: String) {
        results.removeAllViews()
        val mine = ++seq
        val d = Shuttle.data(this)
        val words = placeWords(q)
        if (words.isEmpty()) {
            results.label("What you type here goes to OpenStreetMap's place search, and a place you open to Wikipedia: only the words " +
                "and the place, never anything about you. UM's own places are found on the phone.", Type.CAPTION, Ui.DIM, 12)
            // before typing: your recent places
            val recentIds = RecentPlaces.get(this).mapNotNull { d.places[it] }
            val recentFound = recent()
            if (recentIds.isEmpty() && recentFound.isEmpty()) {
                results.label("Type a place: \"mid valley\", \"KL Sentral\", \"FSKTM\", \"LRT Universiti\".", Type.LABEL, Ui.DIM, 14)
                return
            }
            head("Recent")
            recentFound.forEach { f -> row(foundIcon(f), f.name, f.detail, MyPlaces.metersFromUm(f.lat, f.lng) / 1000.0) { confirm(f) } }
            recentIds.forEach { p -> row(kindIcon(PlaceKind.of(p), 36), p.label(), placeDetail(d, p), p.lat?.let { MyPlaces.metersFromUm(it, p.lng!!) / 1000.0 }) { finishWith(p.id) } }
            return
        }
        // UM's own places, stops and stations first (offline, instant)
        val local = rankPlaces(Shuttle.placesForPicker(this), q).take(6)
        if (local.isNotEmpty()) {
            head("UM, stops and stations")
            local.forEach { p -> row(kindIcon(PlaceKind.of(p), 36), p.label(), placeDetail(d, p), p.lat?.let { MyPlaces.metersFromUm(it, p.lng!!) / 1000.0 }) { finishWith(p.id) } }
        }
        head("Places")
        val status = results.label(if (q.trim().length < 3) "Type a little more to search the map." else "Searching…", Type.LABEL, Ui.DIM, 4)
        if (q.trim().length < 3) return
        // after a short pause in typing, so each letter does not send a search
        handler.postDelayed({
            if (mine != seq) return@postDelayed
            Thread {
                val found = PlaceSearch.search(q.trim())
                runOnUiThread {
                    if (mine != seq || isFinishing) return@runOnUiThread
                    if (found == null) {
                        // the search could not be reached: the phone's own place search
                        searchMap(q.trim()) { local2 ->
                            if (mine != seq) return@searchMap
                            showFound(status, local2.map { PlaceSearch.Found(it.name, "", it.detail, it.lat, it.lng) }, "Found by your phone's place search.")
                        }
                    } else if (found.isEmpty()) {
                        // nothing on OpenStreetMap: ask the phone too
                        searchMap(q.trim()) { local2 ->
                            if (mine != seq) return@searchMap
                            showFound(status, local2.map { PlaceSearch.Found(it.name, "", it.detail, it.lat, it.lng) }, "")
                        }
                    } else showFound(status, found, "")
                }
            }.start()
        }, 350)
    }

    private fun showFound(status: View, found: List<PlaceSearch.Found>, note: String) {
        val at = results.indexOfChild(status).coerceAtLeast(0)
        results.removeView(status)
        if (found.isEmpty()) { results.addView(tv("Nothing found. Try another name, or pick it on the map.", Type.LABEL, Ui.DIM).apply { setPadding(0, dp(6), 0, 0) }, at); return }
        found.forEachIndexed { i, f -> row(foundIcon(f), f.name, f.detail, MyPlaces.metersFromUm(f.lat, f.lng) / 1000.0, at + i) { confirm(f) } }
        val tail = results.label(listOf(note, "Map data © OpenStreetMap contributors").filter { it.isNotEmpty() }.joinToString(" "), Type.CAPTION, Ui.DIM, 8)
        results.removeView(tail); results.addView(tail, at + found.size)
    }

    // ------------------------------------------------------------ confirm card

    /** The place over the map, with a photo and a line about it; "Set as destination" plans the trip. */
    private fun confirm(f: PlaceSearch.Found) {
        hideKeyboard()
        listBox.visibility = View.GONE
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; tag = "confirm" }
        col.addView(box)
        val map = ShuttleMap(this) { }.also { confirmMap = it }
        map.view.minZoomLevel = 5.0
        map.view.controller.setZoom(16.5)
        map.view.controller.setCenter(GeoPoint(f.lat, f.lng))
        val frame = FrameLayout(this)
        frame.addView(map.view, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        // the place is where the pin points: the map's middle (drag the map to fine-tune)
        frame.addView(ImageView(this).apply {
            setImageResource(R.drawable.ic_place); setColorFilter(Ui.RED); translationY = -dp(18).toFloat()
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }, FrameLayout.LayoutParams(dp(40), dp(40), Gravity.CENTER))
        frame.addView(tv("Move the map to adjust the pin", Type.CAPTION, 0xFFFFFFFF.toInt(), true).apply {
            setPadding(dp(10), dp(5), dp(10), dp(5)); background = roundBg(0xD917212C.toInt(), 0, this@WhereToActivity, Radius.PILL)
        }, FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL).apply { bottomMargin = dp(10) })
        box.addView(frame, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(240)).apply { topMargin = dp(4) })
        map.onResume()

        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; setPadding(dp(16), dp(14), dp(16), dp(16))
            background = roundBg(Ui.RAISED, Ui.RAISED_BORDER, this@WhereToActivity, Radius.MD)
        }
        val photo = ImageView(this).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP; visibility = View.GONE; clipToOutline = true
            background = roundBg(Ui.BAR, 0, this@WhereToActivity, Radius.MD)
        }
        card.addView(photo, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(150)).apply { bottomMargin = dp(10) })
        card.addView(tv(f.name, Type.TITLE, Ui.TEXT, true).apply { if (android.os.Build.VERSION.SDK_INT >= 28) isAccessibilityHeading = true })
        val km = MyPlaces.metersFromUm(f.lat, f.lng) / 1000.0
        card.addView(tv(listOf(f.kind, f.area, kmText(km) + " from UM").filter { it.isNotEmpty() }.joinToString(" · "), Type.LABEL, Ui.DIM).apply { setPadding(0, dp(2), 0, 0) })
        val about = tv("Looking it up…", Type.BODY, Ui.TEXT).apply { setPadding(0, dp(8), 0, 0); maxLines = 4; ellipsize = android.text.TextUtils.TruncateAt.END }
        card.addView(about)
        val src = tv("Map data © OpenStreetMap contributors", Type.CAPTION, Ui.DIM).apply { setPadding(0, dp(6), 0, 0) }
        card.addView(src)
        card.btn(if (start) "Start from here" else "Set as destination", Emphasis.PRIMARY) {
            val c = map.view.mapCenter
            remember(f)
            finishWithPoint(f.name, c.latitude, c.longitude)
        }
        card.btn("Save this place", Emphasis.SECONDARY) {
            val c = map.view.mapCenter
            val id = MyPlaces.save(this, null, f.name, c.latitude, c.longitude)
            Shuttle.invalidate()
            finishWith(id)
        }
        card.btn("Choose another place", Emphasis.TERTIARY) { closeConfirm() }
        box.addView(card, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(10) })

        // Wikipedia's line and photo, when the place has an article (many small places have none)
        Thread {
            val a = PlaceSearch.about(f.name, f.lat, f.lng)
            val bytes = a?.photo?.let { PlaceSearch.photo(it) }
            val bmp = bytes?.let { b -> BitmapFactory.decodeByteArray(b, 0, b.size, BitmapFactory.Options().apply { inSampleSize = 1 }) }
            runOnUiThread {
                if (isFinishing || confirmMap !== map) return@runOnUiThread
                about.text = a?.text?.takeIf { it.isNotBlank() } ?: listOf(f.kind.ifEmpty { "A place" }, f.area.ifEmpty { null }?.let { "in $it" })
                    .filterNotNull().joinToString(" ") + "."
                if (a != null) src.text = "Description" + (if (bmp != null) " and photo" else "") + ": Wikipedia · Map data © OpenStreetMap contributors"
                if (bmp != null) { photo.setImageBitmap(bmp); photo.visibility = View.VISIBLE; photo.contentDescription = "Photo of ${f.name}" }
            }
        }.start()
    }

    private fun closeConfirm() {
        confirmMap?.onDestroy(); confirmMap = null
        col.findViewWithTag<View>("confirm")?.let { col.removeView(it) }
        listBox.visibility = View.VISIBLE
    }

    // ------------------------------------------------------------ recent places found on the map

    private fun recent(): List<PlaceSearch.Found> = try {
        val a = JSONArray(getSharedPreferences("shuttle", MODE_PRIVATE).getString(RECENT, "[]"))
        (0 until a.length()).mapNotNull { a.optJSONObject(it) }.map { o ->
            PlaceSearch.Found(o.optString("n"), o.optString("k"), o.optString("a"), o.optDouble("lat"), o.optDouble("lng"))
        }
    } catch (_: Exception) { emptyList() }

    private fun remember(f: PlaceSearch.Found) {
        val list = (listOf(f) + recent().filter { it.name != f.name }).take(5)
        val a = JSONArray(list.map { JSONObject().put("n", it.name).put("k", it.kind).put("a", it.area).put("lat", it.lat).put("lng", it.lng) })
        getSharedPreferences("shuttle", MODE_PRIVATE).edit().putString(RECENT, a.toString()).apply()
    }

    private fun finishWith(id: String) {
        RecentPlaces.add(this, id)
        keepPick(JSONObject().put("id", id))
        setResult(RESULT_OK, Intent().putExtra(RES_ID, id))
        finish()
    }

    private fun finishWithPoint(name: String, lat: Double, lng: Double) {
        keepPick(JSONObject().put("name", name).put("lat", lat).put("lng", lng))
        setResult(RESULT_OK, Intent().putExtra(RES_NAME, name).putExtra(RES_LAT, lat).putExtra(RES_LNG, lng))
        finish()
    }
}
