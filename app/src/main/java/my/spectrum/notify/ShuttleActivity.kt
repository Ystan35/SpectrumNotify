package my.spectrum.notify

import android.content.Intent
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.LocalTime
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * UM shuttle: plan a trip from one place to another (leave now / leave at / arrive by, one change at most) on a map,
 * the next buses from a stop, and each route's stops and trips for today.
 * Opened from the toolbox, from Settings → UM shuttle, and by tapping the bus line on Home.
 */
class ShuttleActivity : BaseActivity() {
    companion object {
        const val EXTRA_ROUTE = "route"
        const val EXTRA_FROM = "from"
        const val EXTRA_TO = "to"
        /** Find where you are and show the next buses at the nearest stop (Oli: "nearest bus stop"). */
        const val EXTRA_NEAREST = "nearest"
        /** fromId / toId of your current location (not a place in bus.json). */
        const val ME = "@me"
        private const val REQ_LOCATION = 41
        /** How long a trip stays on screen before it goes into Recent trips. */
        private const val RECENT_AFTER_MS = 8_000L
        private const val REQ_WHERE_FROM = 42
        private const val REQ_NOTIFY = 45
        private const val REQ_WHERE_TO = 44
        /** A place found on the map (Where to?), not one of the app's: "@pt:lat,lng". */
        const val POINT = "@pt:"
    }

    /** Places found on the map for this trip, by id ([POINT] + the point). */
    private val points = HashMap<String, ShuttleModel.Place>()

    private lateinit var planBox: LinearLayout
    private lateinit var restBox: LinearLayout
    private lateinit var map: ShuttleMap
    private var fromId = ""
    /** Where you are, after "Use my location": a place of its own, its nearest stop as [ShuttleModel.Place.near]. */
    private var me: ShuttleModel.Place? = null
    private var toId = ""
    /** 0 = leave now, 1 = leave at [atMin], 2 = arrive by [atMin]. */
    private var mode = 0
    private var atMin = LocalTime.now(zone()).let { it.hour * 60 + it.minute }
    /** The day the trip is planned for (null = today), so tonight you can plan tomorrow morning. */
    private var planDay: LocalDate? = null
    /** Navigate: the journey drawn on the map (index in the list shown). */
    private var chosenJ = 0
    private var routeIdx = 0
    /** 0 = Navigate (plan a trip), 1 = Explore (next buses from a stop, routes and their times). */
    private var tab = 0
    /** Explore: the stop whose next buses are listed. */
    private var stopId = ""
    private lateinit var tabBox: LinearLayout
    private val handler = Handler(Looper.getMainLooper())
    private val tick = object : Runnable {
        override fun run() { renderQuietly(); handler.postDelayed(this, 60_000) }
    }
    /** A redraw on a timer that was held back while you typed. */
    private var stale = false
    /** A redraw would take the field being typed in away: wait until the focus leaves it. */
    private fun renderQuietly() { if (window.currentFocus is android.widget.EditText) stale = true else render() }


    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // the walking paths, for walks drawn along the footpaths (read once, off the main thread)
        // (walk times then go along the footpaths: the trips are worked out again)
        if (WalkRouter.loaded() == null) Thread { WalkRouter.graph(applicationContext); runOnUiThread {
            if (isFinishing) return@runOnUiThread
            if (editing.isEmpty()) { planKey = ""; renderQuietly() } else if (::map.isInitialized) map.redraw()
        } }.start()
        val col = screen("UM Shuttle")
        window.decorView.viewTreeObserver.addOnGlobalFocusChangeListener { _, now ->
            if (stale && now !is android.widget.EditText) handler.post { if (stale && !isFinishing) renderQuietly() }
        }
        val d = Shuttle.data(this)
        fromId = intent.getStringExtra(EXTRA_FROM)?.takeIf { it in d.places }
            ?: Shuttle.homeId(this).takeIf { id -> id in d.places }
            ?: "UMC"
        toId = intent.getStringExtra(EXTRA_TO)?.takeIf { it in d.places && it != fromId } ?: ""
        routeIdx = d.routes.indexOfFirst { it.id == intent.getStringExtra(EXTRA_ROUTE) }.coerceAtLeast(0)
        // from Home's bus line: Explore, on that route and stop
        if (intent.hasExtra(EXTRA_ROUTE)) tab = 1
        stopId = intent.getStringExtra(EXTRA_FROM)?.takeIf { d.places[it]?.isStop == true }
            ?: Shuttle.homeId(this).takeIf { d.places[it]?.isStop == true } ?: "UMC"
        tabBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        planBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        restBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        map = ShuttleMap(this) { p -> pickOnMap(p) }
        col.addView(tabBox)
        col.addView(planBox)
        col.addView(restBox)
        // a place shared from Google Maps: save it as yours, then plan a trip to it
        if (intent.action == Intent.ACTION_SEND) intent.getStringExtra(Intent.EXTRA_TEXT)?.let { text ->
            tab = 0
            MyPlaces.fromShare(this, text) { id -> setTrip(fromId.takeIf { it != id } ?: "", id) }
        }
        // rebuilt by Android (another screen took the memory, the theme or the rotation changed): carry on where you were
        if (savedInstanceState != null) { restore(savedInstanceState); return }
        // from Oli: a place the app does not have, to search the map for
        intent.getStringExtra(WhereToActivity.EXTRA_QUERY)?.let { whereTo(it, false) }
        // EXTRA_NEAREST: Explore at the nearest stop; EXTRA_FROM = ME (Oli's "Use my location"): plan the trip from here
        if (intent.getBooleanExtra(EXTRA_NEAREST, false) || intent.getStringExtra(EXTRA_FROM) == ME) locate()
    }

    /**
     * Back to the top after a choice made down the page (a dot on the map) or on another screen (Where to?): the trips
     * open at the top, and without this the screen stayed on the map and looked as if nothing happened.
     */
    private fun showTop(what: String) {
        var v: View? = planBox
        while (v != null && v !is android.widget.ScrollView) v = v.parent as? View
        (v as? android.widget.ScrollView)?.post { v.smoothScrollTo(0, 0) }
        Toast.makeText(this, what, Toast.LENGTH_SHORT).show()
    }

    /** A place for this trip only (your location, a place found on the map) as JSON, and back. */
    private fun placeJson(p: ShuttleModel.Place) = org.json.JSONObject().put("id", p.id).put("name", p.name).put("near", p.near)
        .put("lat", p.lat ?: Double.NaN).put("lng", p.lng ?: Double.NaN)
    private fun placeFrom(o: org.json.JSONObject): ShuttleModel.Place? {
        val lat = o.optDouble("lat"); val lng = o.optDouble("lng")
        if (lat.isNaN() || lng.isNaN()) return null
        return ShuttleModel.Place(o.optString("id"), o.optString("name"), false, o.optString("near"), "$lat,$lng", lat, lng)
    }

    override fun onSaveInstanceState(out: Bundle) {
        super.onSaveInstanceState(out)
        out.putString("from", fromId); out.putString("to", toId)
        out.putInt("mode", mode); out.putInt("at", atMin); out.putLong("day", planDay?.toEpochDay() ?: Long.MIN_VALUE)
        out.putInt("tab", tab); out.putString("stop", stopId); out.putInt("route", routeIdx); out.putInt("chosen", chosenJ)
        out.putString("points", org.json.JSONArray(points.values.map { placeJson(it) }).toString())
        me?.let { out.putString("me", placeJson(it).toString()) }
    }

    private fun restore(b: Bundle) {
        try {
            val a = org.json.JSONArray(b.getString("points") ?: "[]")
            for (i in 0 until a.length()) placeFrom(a.getJSONObject(i))?.let { points[it.id] = it }
            me = b.getString("me")?.let { placeFrom(org.json.JSONObject(it)) }
        } catch (_: Exception) { }
        fromId = b.getString("from") ?: fromId; toId = b.getString("to") ?: toId
        mode = b.getInt("mode", mode); atMin = b.getInt("at", atMin)
        planDay = b.getLong("day", Long.MIN_VALUE).takeIf { it != Long.MIN_VALUE }?.let { LocalDate.ofEpochDay(it) }
        tab = b.getInt("tab", tab); stopId = b.getString("stop") ?: stopId; routeIdx = b.getInt("route", routeIdx); chosenJ = b.getInt("chosen", 0)
    }

    private fun placeOf(d: ShuttleModel.Data, id: String): ShuttleModel.Place? = if (id == ME) me else points[id] ?: d.places[id]

    /** Where to? (R9) with what was typed; it answers in [onActivityResult]. */
    private fun whereTo(q: String, start: Boolean) {
        @Suppress("DEPRECATION")
        startActivityForResult(Intent(this, WhereToActivity::class.java).putExtra(WhereToActivity.EXTRA_QUERY, q)
            .putExtra(WhereToActivity.EXTRA_START, start), if (start) REQ_WHERE_FROM else REQ_WHERE_TO)
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        @Suppress("DEPRECATION") super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != REQ_WHERE_FROM && requestCode != REQ_WHERE_TO) return
        // Where to? also leaves its answer in the shuttle settings; take it from there (it is the same answer)
        WhereToActivity.takePick(this)
        if (resultCode != RESULT_OK || data == null) return
        applyPick(requestCode == REQ_WHERE_FROM, data.getStringExtra(WhereToActivity.RES_ID), data.getStringExtra(WhereToActivity.RES_NAME),
            data.getDoubleExtra(WhereToActivity.RES_LAT, Double.NaN), data.getDoubleExtra(WhereToActivity.RES_LNG, Double.NaN))
    }

    /** A place chosen in Where to?: one of the app's ([id]), or a point found on the map (a place of its own for this trip). */
    private fun applyPick(start: Boolean, id0: String?, name0: String?, lat: Double, lng: Double) {
        val d = Shuttle.data(this)
        val id = id0?.takeIf { it.isNotEmpty() } ?: run {
            if (lat.isNaN() || lng.isNaN()) return
            val name = name0.orEmpty().ifEmpty { "Picked place" }
            val bare = ShuttleModel.Place("", name, false, "", "$lat,$lng", lat, lng)
            val near = d.places.values.filter { it.isStop }.mapNotNull { s -> ShuttleModel.meters(bare, s)?.let { s to it } }.minByOrNull { it.second }
            val pid = POINT + "%.5f,%.5f".format(Locale.ROOT, lat, lng)
            points[pid] = ShuttleModel.Place(pid, name, false, near?.first?.id ?: "", "$lat,$lng", lat, lng)
            pid
        }
        tab = 0; editing = ""
        if (start) setTrip(id, toId.takeIf { it != id } ?: "")
        else setTrip(fromId.takeIf { it != id } ?: "", id)
        showTop(if (start) "From ${placeOf(d, id)?.name}" else "Directions to ${placeOf(d, id)?.name}")
    }

    /** "📍": asks for location permission the first time, then plans from where you are. */
    private fun useMyLocation() = locate()

    @Deprecated("Deprecated in Java")
    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == REQ_NOTIFY) {
            // without notifications the trip still runs on its screen; without location it follows the timetable
            val ok = android.content.pm.PackageManager.PERMISSION_GRANTED
            val granted = permissions.indices.filter { grantResults.getOrNull(it) == ok }.map { permissions[it] }.toSet()
            val notif = android.Manifest.permission.POST_NOTIFICATIONS
            val noNotif = notif in permissions && notif !in granted
            val noLoc = android.Manifest.permission.ACCESS_FINE_LOCATION in permissions && granted.none { it.endsWith("_LOCATION") }
            val msg = when {
                noNotif && noLoc -> "Notifications and location are off: the trip shows on its screen and follows the timetable."
                noNotif -> "Notifications are off: the trip shows on its screen only."
                noLoc -> "Location is off: the trip follows the timetable, not where you are."
                else -> null
            }
            if (msg != null) Toast.makeText(this, msg, Toast.LENGTH_LONG).show()
            pendingTrip?.invoke(); pendingTrip = null
            return
        }
        if (requestCode != REQ_LOCATION) return
        if (grantResults.any { it == android.content.pm.PackageManager.PERMISSION_GRANTED }) locate()
        else Toast.makeText(this, "Without location, pick where you are from the list or tap a dot on the map.", Toast.LENGTH_LONG).show()
    }

    /** A fresh fix (or one from the last 2 minutes), then From = your location. */
    private fun locate() = findLocation(REQ_LOCATION) { gotLocation(it) }

    private fun gotLocation(loc: android.location.Location) {
        if (isFinishing) return
        val d = Shuttle.data(this)
        val here = ShuttleModel.Place(ME, "Your location", false, "", "${loc.latitude},${loc.longitude}", loc.latitude, loc.longitude)
        // the nearest stop, for "Next buses from" and for a start too far from any stop to walk to
        val nearest = d.places.values.filter { it.isStop }.mapNotNull { s -> ShuttleModel.meters(here, s)?.let { Pair(s, it) } }.minByOrNull { it.second }
        me = ShuttleModel.Place(ME, "Your location", false, nearest?.first?.id ?: "", here.query, loc.latitude, loc.longitude)
        if (nearest != null && intent.getBooleanExtra(EXTRA_NEAREST, false)) {
            intent.removeExtra(EXTRA_NEAREST)
            stopId = nearest.first.id; tab = 1
            Toast.makeText(this, "Nearest stop: ${nearest.first.name}, about ${nearest.second.toInt()} m away.", Toast.LENGTH_LONG).show()
            render()
            return
        }
        if (nearest != null && nearest.second > 3000) {
            Toast.makeText(this, "You are ${"%.1f".format(nearest.second / 1000.0)} km from the nearest stop (${nearest.first.name}).", Toast.LENGTH_LONG).show()
        }
        setTrip(ME, toId.takeIf { it != ME } ?: "")
    }

    /** A dot on the map was tapped: use it as From or To, or see the next buses there. */
    private fun pickOnMap(p: ShuttleModel.Place) {
        val opts = arrayListOf("Go from here", "Go here")
        if (p.isStop) opts.add("Next buses from here")
        this.appDialog()
            .setTitle(p.name)
            .setItems(opts.toTypedArray()) { _, which ->
                when (which) {
                    0 -> { editing = ""; setTrip(p.id, toId.takeIf { it != p.id } ?: ""); showTop("From ${p.name}") }
                    1 -> { editing = ""; setTrip(fromId.takeIf { it != p.id } ?: fromId, p.id); showTop("Directions to ${p.name}") }
                    else -> { stopId = p.id; tab = 1; render(); showTop("Next buses from ${p.name}") }
                }
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun setTrip(from: String, to: String) {
        fromId = from
        toId = to
        chosenJ = 0
        // a trip goes into Recent trips once it has stayed on screen a while (or you leave with it), so changing one
        // end and then the other does not save the half-way pair ("Universiti → USJ7")
        handler.removeCallbacks(saveRecent)
        recentPending = from.isNotEmpty() && to.isNotEmpty() && from != to
        if (recentPending) handler.postDelayed(saveRecent, RECENT_AFTER_MS)
        render()
    }

    private var recentPending = false
    private val saveRecent = Runnable {
        recentPending = false
        if (fromId.isNotEmpty() && toId.isNotEmpty() && fromId != toId) Shuttle.addRecentTrip(this, fromId, toId)
    }

    override fun onResume() {
        super.onResume()
        // a place picked in Where to? whose answer did not come back (Android rebuilt this screen in between)
        WhereToActivity.takePick(this)?.let { p -> applyPick(p.optBoolean("start"), p.optString("id").ifEmpty { null }, p.optString("name"), p.optDouble("lat"), p.optDouble("lng")) }
        recreateIfLookChanged()
        map.onResume()
        handler.post(tick)
        handler.post(live)
    }

    override fun onPause() {
        super.onPause()
        map.onPause()
        // leaving with a trip on screen (Start trip, Walk me there, another app): it counts as planned
        if (recentPending) { handler.removeCallbacks(saveRecent); saveRecent.run() }
        handler.removeCallbacks(tick)
        handler.removeCallbacks(live)
    }

    /** Rapid KL's live positions, every 30 seconds while this screen is open (R5 step 2); redraws when they change. */
    private val live = object : Runnable {
        override fun run() {
            Thread {
                val before = LiveBuses.buses
                LiveBuses.refresh()
                if (LiveBuses.buses !== before) runOnUiThread { if (!isFinishing) renderQuietly() }
            }.start()
            handler.postDelayed(this, 30_000)
        }
    }

    override fun onDestroy() {
        map.onDestroy()
        super.onDestroy()
    }

    private fun open(url: String) = try {
        startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
    } catch (_: Exception) { Toast.makeText(this, "Cannot open this", Toast.LENGTH_SHORT).show() }

    /** Live green, readable on cards in light and dark. */
    private fun liveInk() = if (Ui.dark) 0xFF7DDC9C.toInt() else 0xFF0B6B2A.toInt()

    /** What the map's marks mean (R6): a round dot, a green square and the train sign. */
    private fun mapKey(): View {
        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(0, dp(6), 0, 0) }
        fun item(mark: View, text: String) {
            row.addView(mark, LinearLayout.LayoutParams(dp(12), dp(12)).apply { rightMargin = dp(5) })
            row.addView(tv(text, Type.CAPTION, Ui.DIM), LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { rightMargin = dp(12) })
        }
        item(dot(Ui.CYAN), "UM shuttle")
        item(View(this).apply { background = GradientDrawable().apply { cornerRadius = dp(Radius.PILL).toFloat(); setColor(ShuttleMap.RAPID) } }, "Rapid KL")
        item(android.widget.ImageView(this).apply { setImageResource(R.drawable.ic_train); setColorFilter(ShuttleMap.RAIL) }, "LRT / MRT")
        row.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        return android.widget.HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false; addView(row) }
    }

    private fun dot(color: Int): View = View(this).apply {
        background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(color) }
    }

    private fun place(d: ShuttleModel.Data, id: String) = d.places[id]?.name ?: id

    /** One bus or walk, as a line of a journey card. */
    private fun legText(d: ShuttleModel.Data, leg: ShuttleModel.Leg): String = when (leg) {
        is ShuttleModel.Leg.Walk -> "🚶 Walk " + (if (leg.meters == null) "about " else "") + "${leg.end - leg.start} min to ${leg.to.name}" +
            (leg.meters?.let { m -> " ($m m)" } ?: "")
        is ShuttleModel.Leg.Bus -> {
            val r = leg.ride
            val a = place(d, r.route.stops[r.fromIdx])
            val b = place(d, r.route.stops[r.toIdx])
            if (r.route.isRail) "🚆 ${ShuttleModel.railStep(d, r)} (line ${r.route.mapNo}, every ~${r.wait} min): be at $a by ${ShuttleModel.fmt(r.depart)} → $b, ~${ShuttleModel.fmt(r.arrive)}"
            else if (r.route.frequent) "🚌 ${r.route.label} (every ~${r.wait} min): be at $a by ${ShuttleModel.fmt(r.depart)} → $b, ~${ShuttleModel.fmt(r.arrive)}"
            else "🚌 ${r.route.label} ${ShuttleModel.fmt(r.depart)} from $a → $b, ~${ShuttleModel.fmt(r.arrive)}"
        }
    }

    /** Changing From or To on the form (from the Directions screen): which field to open, "" = none. */
    private var editing = ""

    /** Navigate: the form to choose From and To, or once both are set the Directions screen (R13). Returns the journey to draw. */
    private fun renderPlanner(d: ShuttleModel.Data, today: LocalDate, now: Int): ShuttleModel.Journey? {
        val from = placeOf(d, fromId)
        val to = placeOf(d, toId)
        return if (from != null && to != null && from.id != to.id && editing.isEmpty()) renderDirections(d, today, now, from, to)
        else { renderForm(d); null }
    }

    /** From and To, typed into on the screen (R4), and your recent trips. */
    private fun renderForm(d: ShuttleModel.Data) {
        val box = planBox
        val lp = { LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(6) } }
        box.sectionHeading("Plan a trip", 8)
        // changing one end of a trip from Directions: the way back, at the top where it is seen
        if (editing.isNotEmpty() && placeOf(d, fromId) != null && placeOf(d, toId) != null)
            box.addView(iconText(R.drawable.ic_back, "Back to directions", Type.LABEL, Ui.CYAN, true).apply {
                minHeight = dp(Ui.touch(44)); setPadding(dp(4), 0, dp(12), 0); compoundDrawablePadding = dp(6)
                background = rippleBg(Ui.BG, 0, this@ShuttleActivity, Radius.PILL); isClickable = true
                setOnClickListener { editing = ""; render() }
            }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(2) })
        // each field and its round button on one row, centred; the matches open full width under the row
        val round = { LinearLayout.LayoutParams(dp(Ui.touch(52)), dp(Ui.touch(52))).apply { leftMargin = dp(8) } }
        fun roundBtn(c: android.widget.TextView) = c.apply { minWidth = 0; minHeight = 0; setPadding(0, 0, 0, 0); gravity = Gravity.CENTER }
        box.label("From", Type.CAPTION, Ui.DIM, 6)
        val fromRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        val fromList = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        // type straight into From and To (R4); "Search the map" opens Where to? (R9)
        val fromField = placeField("From", "Where you start", fromId, shown = placeOf(d, fromId)?.name, onMore = { q -> whereTo(q, true) }, listHost = fromList) { id ->
            editing = ""
            if (id != fromId) setTrip(id, toId.takeIf { it != id } ?: "") else render()
        }
        fromRow.addView(fromField, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        fromRow.addView(roundBtn(chip("", fromId == ME, size = Type.BODY_L, padH = 0) { editing = ""; useMyLocation() }).apply {
            setCompoundDrawablesRelativeWithIntrinsicBounds(R.drawable.ic_place, 0, 0, 0)
            compoundDrawableTintList = android.content.res.ColorStateList.valueOf(if (fromId == ME) onAccent() else Ui.CYAN)
            // the icon alone, in the middle of the circle
            setPaddingRelative((dp(Ui.touch(52)) - dp(24)) / 2, 0, 0, 0)
            contentDescription = "Use my location as the start"
        }, round())
        box.addView(fromRow, lp())
        box.addView(fromList)
        box.label("To", Type.CAPTION, Ui.DIM, 8)
        val toRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        val toList = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val toField = placeField("To", "Where to?", toId, shown = placeOf(d, toId)?.name, onMore = { q -> whereTo(q, false) }, listHost = toList) { id ->
            editing = ""
            if (id != toId) setTrip(fromId, id.takeIf { it != fromId } ?: "") else render()
        }
        toRow.addView(toField, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        toRow.addView(roundBtn(chip("⇅", false, size = Type.BODY_L, padH = 0) {
            if (toId.isNotEmpty()) { editing = ""; setTrip(toId, fromId) }
        }).apply { contentDescription = "Swap from and to" }, round())
        box.addView(toRow, lp())
        box.addView(toList)
        // opened from Directions to change one end: that field, ready to type
        val open = when (editing) { "from" -> fromField; "to" -> toField; else -> null }
        open?.post { (open.getChildAt(0) as? LinearLayout)?.let { r -> (0 until r.childCount).map { r.getChildAt(it) }.filterIsInstance<android.widget.EditText>().firstOrNull()?.requestFocus() } }

        // your last trips, one tap to plan again
        val recent = Shuttle.recentTrips(this).filter { (a, b) -> a in d.places && b in d.places && !(a == fromId && b == toId) }
        if (recent.isNotEmpty()) {
            box.label("Recent trips", Type.CAPTION, Ui.DIM, 14)
            val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            for ((a, b) in recent) {
                fun short(id: String) = place(d, id).substringBefore(" (").let { if (it.length > 16) it.take(15) + "…" else it }
                row.addView(chip("${short(a)} → ${short(b)}", false, size = Type.CAPTION, padH = 10) { editing = ""; setTrip(a, b) }.apply {
                    contentDescription = "Plan again: ${place(d, a)} to ${place(d, b)}"
                }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { rightMargin = dp(6) })
            }
            box.addView(android.widget.HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false; addView(row) }, lp())
        }
        if (placeOf(d, fromId) == null || placeOf(d, toId) == null)
            box.label("Pick where you start and where to go, or tap a stop on the map. The trips open as soon as both are set.", Type.CAPTION, Ui.DIM, 10)
    }

    /** "Leave now", "Leave at 8:30", "Arrive by 9:00 · tomorrow": the time a trip is planned for. */
    private fun timeText(today: LocalDate): String {
        val day = planDay?.takeIf { it.isAfter(today) }
        val dayS = when (day) { null -> ""; today.plusDays(1) -> " · tomorrow"; else -> " · " + day.format(DateTimeFormatter.ofPattern("EEE d MMM", Locale.ENGLISH)) }
        return when (mode) { 0 -> "Leave now"; 1 -> "Leave at ${ShuttleModel.fmt(atMin)}"; else -> "Arrive by ${ShuttleModel.fmt(atMin)}" } + dayS
    }

    /** The time choices in a sheet: which day, leave now / leave at / arrive by, and the time. */
    private fun timeSheet(today: LocalDate) {
        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(24), dp(8), dp(24), 0) }
        var dlg: android.app.AlertDialog? = null
        fun redraw() {
            col.removeAllViews()
            val day = planDay?.takeIf { it.isAfter(today) } ?: today
            fun setDay(dd: LocalDate) {
                planDay = dd.takeIf { it.isAfter(today) }
                if (planDay != null && mode == 0) { mode = 1; atMin = 8 * 60 }
                chosenJ = 0; redraw(); render()
            }
            val dayFmt = DateTimeFormatter.ofPattern("EEE d MMM", Locale.ENGLISH)
            val picked = day.isAfter(today.plusDays(1))
            col.label("Day", Type.CAPTION, Ui.DIM, 4)
            col.chips(listOf("Today", "Tomorrow", if (picked) day.format(dayFmt) else "Pick a day"),
                setOf(if (day == today) 0 else if (day == today.plusDays(1)) 1 else 2), false) { sel ->
                when (sel.first()) {
                    0 -> setDay(today)
                    1 -> setDay(today.plusDays(1))
                    else -> datePicker(day) { setDay(it) }.apply { datePicker.minDate = System.currentTimeMillis() - 1000; show() }
                }
            }
            col.label("When", Type.CAPTION, Ui.DIM, 10)
            col.chips(listOf("Leave now", "Leave at", "Arrive by"), setOf(mode), false) {
                mode = it.first()
                if (mode == 0) planDay = null   // "now" is today
                chosenJ = 0; redraw(); render()
            }
            if (mode != 0) col.addView(timeField(atMin) { atMin = it; chosenJ = 0; render() }.view,
                LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(8) })
        }
        redraw()
        dlg = this.appDialog().setTitle("When").setView(col).setPositiveButton("Done", null).create()
        dlg.show()
    }

    /**
     * Directions (R13): From and To at the top (tap one to change it, ⇅ to swap), when to leave, and the ways there
     * sorted by arrival; the chosen one shows its steps and is drawn on the map.
     */
    private fun renderDirections(d: ShuttleModel.Data, today: LocalDate, now: Int, from: ShuttleModel.Place, to: ShuttleModel.Place): ShuttleModel.Journey? {
        val box = planBox
        val lp = { LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(6) } }
        box.sectionHeading("Directions", 8)
        val top = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(12), dp(6), dp(6), dp(6))
            background = roundBg(Ui.BAR, Ui.BORDER, this@ShuttleActivity, Radius.MD)
        }
        val ends = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        fun end(p: ShuttleModel.Place, filled: Boolean, which: String) {
            val r = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
                minimumHeight = dp(Ui.touch(48)); setPadding(dp(4), 0, dp(4), 0)
                background = rippleBg(Ui.BAR, 0, this@ShuttleActivity, Radius.SM); isClickable = true
                setOnClickListener { editing = which; render() }
                contentDescription = (if (which == "from") "From " else "To ") + p.name + ". Tap to change."
            }
            r.addView(View(this).apply {
                background = GradientDrawable().apply { shape = GradientDrawable.OVAL; if (filled) setColor(Ui.CYAN) else setColor(Ui.BAR); setStroke(dp(3), Ui.CYAN) }
            }, LinearLayout.LayoutParams(dp(14), dp(14)).apply { rightMargin = dp(12) })
            r.addView(tv(p.name, Type.BODY, Ui.TEXT, true).apply { maxLines = 2; ellipsize = android.text.TextUtils.TruncateAt.END },
                LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            if (p.id in d.places) r.addView(kindTag(p), LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { leftMargin = dp(6) })
            ends.addView(r)
        }
        end(from, false, "from")
        ends.addView(View(this).apply { setBackgroundColor(Ui.BORDER) }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 1).apply { leftMargin = dp(30) })
        end(to, true, "to")
        top.addView(ends, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        top.addView(chip("⇅", false, size = Type.BODY_L, padH = 10) { setTrip(toId, fromId) }.apply { contentDescription = "Swap from and to" },
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { leftMargin = dp(6) })
        box.addView(top, lp())
        box.addView(iconText(R.drawable.ic_timer, timeText(today), Type.LABEL, Ui.CYAN, true, trailing = R.drawable.ic_expand_more).apply {
            minHeight = dp(Ui.touch(44)); setPadding(dp(14), 0, dp(10), 0); compoundDrawablePadding = dp(6)
            background = rippleBg(Ui.tint(Ui.CYAN, 0x22), 0, this@ShuttleActivity, Radius.PILL); isClickable = true
            setOnClickListener { timeSheet(today) }
            contentDescription = timeText(today) + ". Tap to change the day or time."
        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(10) })

        val day = planDay?.takeIf { it.isAfter(today) } ?: today.also { planDay = null }
        val dayFmt = DateTimeFormatter.ofPattern("EEE d MMM", Locale.ENGLISH)
        val time = if (mode == 0) now else atMin
        val dayWord = when (day) { today -> "today"; today.plusDays(1) -> "tomorrow"; else -> "on " + day.format(dayFmt) }
        // a day the UM shuttle does not run, or outside teaching weeks: say so before the trips
        val umRuns = d.routes.any { it.isUm && ShuttleModel.runs(it, day).isNotEmpty() }
        when {
            !umRuns -> box.label("No UM shuttle $dayWord (it runs Monday to Friday). Rapid KL buses still run.", Type.CAPTION, Ui.ORANGE, 8)
            !AcademicCalendar.inTeaching(this, day) -> box.label("${dayWord.replaceFirstChar { it.uppercase() }} is outside teaching weeks: the UM shuttle may not run.", Type.CAPTION, Ui.ORANGE, 8)
            day.dayOfWeek == DayOfWeek.FRIDAY -> box.label("Friday: no UM shuttle 12:30 pm – 2:30 pm.", Type.CAPTION, Ui.DIM, 8)
        }
        val list = plans(d, from, to, day, time)
        // too far to walk and no bus goes there: hand the trip to Google Maps (trains, other buses, Grab)
        val far = (ShuttleModel.meters(from, to) ?: 0) > 3000
        if (far && list.all { it.walkOnly }) {
            box.label("${"%.1f".format((ShuttleModel.meters(from, to) ?: 0) / 1000.0)} km away, and no UM shuttle or Rapid KL bus in the app goes there.", Type.LABEL, Ui.TEXT, 8)
            box.addView(button("Directions in Google Maps", Emphasis.PRIMARY, Ui.SIGNAL) { open(ShuttleModel.mapsUrl(from, to, "transit")) },
                LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(8) })
            // a walk of hours is no option worth showing
            if (list.any { it.arrive - it.depart <= 45 }) box.label("Or walk:", Type.CAPTION, Ui.DIM, 12)
            else return null
        }
        if (list.isEmpty()) {
            box.label(if (mode == 2) "No bus gets there by ${ShuttleModel.fmt(time)} $dayWord." else "No more buses for this trip $dayWord.", Type.LABEL, Ui.ORANGE, 8)
            return null
        }
        if (day != today) box.label("Trips for ${day.format(dayFmt)}:", Type.CAPTION, Ui.CYAN, 8).bold()
        if (chosenJ >= list.size) chosenJ = 0
        list.forEachIndexed { i, j ->
            val on = i == chosenJ
            val card = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(12), dp(10), dp(12), dp(10))
                background = pickedBg(on)
                pressRipple(Radius.MD)
                isClickable = true
                setOnClickListener { chosenJ = i; render() }
            }
            val mins = j.arrive - j.depart
            // no-break spaces keep "1 change", "19 min" and "16:17 → 16:36" whole when the heading wraps (D9)
            val nb = '\u00A0'
            val kind = when (j.buses.size) { 0 -> "walk"; 1 -> "direct"; else -> "${j.buses.size - 1}${nb}change" + if (j.buses.size > 2) "s" else "" }
            val head = "${ShuttleModel.fmt(j.depart)}$nb→$nb${ShuttleModel.fmt(j.arrive)}  ·  $mins${nb}min  ·  $kind"
            card.addView(tv(head, Type.BODY_L, Ui.TEXT, true))
            // the ride at a glance: walk › bus › walk
            card.addView(tv(j.legs.joinToString("  ›  ") { l ->
                when (l) { is ShuttleModel.Leg.Walk -> "🚶 ${l.end - l.start}${nb}min"; is ShuttleModel.Leg.Bus -> glance(l.ride.route) }
            }, Type.LABEL, Ui.DIM).apply { setPadding(0, dp(2), 0, 0) })
            // roughly how long until the first bus comes, and until you have to set off (within the next day)
            // the soonest way's first bus, live where Rapid KL reports it (today only): it replaces the timetable's guess;
            // later ways keep their timetable times (the live bus is the one you would catch now)
            val liveFirst = if (i == 0 && day == today) j.buses.firstOrNull()?.ride?.takeIf { it.route.operator == "rapid" }?.let { r ->
                LiveBuses.minutesTo(d, r.route, r.fromIdx)?.let { m -> Pair(r, m) } } else null
            val waitLine = if (liveFirst != null) "" else waitText(j, java.time.temporal.ChronoUnit.DAYS.between(today, day) * 24 * 60 - now)
            if (waitLine.isNotEmpty()) card.addView(iconText(R.drawable.ic_timer, waitLine, Type.LABEL, Ui.CYAN, true).apply { setPadding(0, dp(4), 0, 0) })
            liveFirst?.let { (r, m) ->
                card.addView(iconText(R.drawable.ic_dot, "Live: ${r.route.label.removePrefix("Rapid ")} at ${place(d, r.route.stops[r.fromIdx])} " +
                    (if (m <= 0) "now" else "in $m min"), Type.LABEL, liveInk(), true).apply { setPadding(0, dp(4), 0, 0); compoundDrawablePadding = dp(6) })
            }
            // the chosen way, step by step
            if (on) {
                // the fare row: hidden while no fares are loaded (fares are on hold); tap for what each part costs
                val fare = ShuttleModel.fare(d, j)
                if (fare.shown) card.addView(fareRow(d, fare))
                card.addView(steps(d, j, day))
                // a train trip: or take a car the whole way (the app opens with the destination set; no fares)
                if (j.buses.any { it.ride.route.isRail }) card.addView(rideHail(to))
            }
            // start it: the bus you wait for stays in a notification (live where Rapid KL reports it), and a screen
            // with the map shows where the buses are
            if (on && !j.walkOnly && day == today) card.addView(button("Start trip", Emphasis.PRIMARY, Ui.SIGNAL) { startTrip(d, j, from, to, day) }.apply {
                setCompoundDrawablesRelativeWithIntrinsicBounds(R.drawable.lk_bus, 0, 0, 0)
                compoundDrawableTintList = android.content.res.ColorStateList.valueOf(onFill(Ui.SIGNAL)); compoundDrawablePadding = dp(8)
                contentDescription = "Start trip: follow the bus in a notification and on a live map"
            }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(10) })
            // a long walk: Google Maps' public transport directions instead of a walking route
            val longWalk = j.arrive - j.depart > 45
            // (a short walk has Walk me there in its step)
            if (on && j.walkOnly && longWalk) card.addView(button("Directions in Google Maps", Emphasis.SECONDARY) {
                open(ShuttleModel.mapsUrl(from, to, "transit"))
            }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(8) })
            card.contentDescription = head + ". " + waitLine.let { if (it.isEmpty()) "" else "$it. " } + j.legs.joinToString(". ") { legText(d, it).drop(2) } + if (on) ". Shown on the map." else ". Tap for the steps."
            box.addView(card, lp())
        }
        if (list.any { j -> j.buses.any { it.ride.route.frequent } }) box.label("Rapid KL times count the longest wait.", Type.CAPTION, Ui.DIM, 4)
        return list.getOrNull(chosenJ)
    }

    /** The last trips worked out, kept while the same trip is shown: the screen redraws each minute, and a long trip
     *  (four buses and trains) can take the phone a moment to work out. Leave now reuses them for 5 minutes. */
    private var planKey = ""
    private var planAt = 0
    private var planList: List<ShuttleModel.Journey> = emptyList()

    private fun plans(d: ShuttleModel.Data, from: ShuttleModel.Place, to: ShuttleModel.Place, day: LocalDate, time: Int): List<ShuttleModel.Journey> {
        val key = "${from.id}|${to.id}|$day|$mode|${if (mode == 0) "" else atMin}|${d.generatedAt}|${d.places.size}"
        if (key == planKey && (mode != 0 || time - planAt in 0..5)) {
            val left = if (mode == 0) planList.filter { it.depart >= time } else planList
            if (left.isNotEmpty()) return left
        }
        return ShuttleModel.journeys(d, from, to, day, time, mode == 2, max = 3).also { planKey = key; planAt = time; planList = it }
    }

    private var pendingTrip: (() -> Unit)? = null

    /** Start trip: keeps it, starts the notification, opens the trip screen (asks for notifications first if needed). */
    private fun startTrip(d: ShuttleModel.Data, j: ShuttleModel.Journey, from: ShuttleModel.Place, to: ShuttleModel.Place, day: LocalDate) {
        val go = {
            TripTracker.start(this, d, j, from, to, day)
            TripService.start(this)
            startActivity(Intent(this, TripActivity::class.java))
        }
        // notifications for the trip, and location so the steps follow where you are (both asked once, both optional)
        val ok = android.content.pm.PackageManager.PERMISSION_GRANTED
        val ask = ArrayList<String>()
        if (android.os.Build.VERSION.SDK_INT >= 33 && checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) != ok) ask.add(android.Manifest.permission.POST_NOTIFICATIONS)
        if (checkSelfPermission(android.Manifest.permission.ACCESS_FINE_LOCATION) != ok && checkSelfPermission(android.Manifest.permission.ACCESS_COARSE_LOCATION) != ok) {
            ask.add(android.Manifest.permission.ACCESS_FINE_LOCATION); ask.add(android.Manifest.permission.ACCESS_COARSE_LOCATION)
        }
        if (ask.isNotEmpty()) {
            pendingTrip = go
            requestPermissions(ask.toTypedArray(), REQ_NOTIFY)
        } else go()
    }

    /** The ride at a glance: "T789", or a train by its number on the official map and name ("5 Kelana Jaya"). */
    private fun glance(r: ShuttleModel.Route): String =
        if (r.isRail && r.mapNo.isNotEmpty()) "${r.mapNo}\u00A0${r.name.removeSuffix(" line")}" else r.label.removePrefix("Route ")

    /** A train line's chip: its number on the official map in the line's colour ("5" on red). */
    private fun lineChip(r: ShuttleModel.Route): TextView {
        val c = r.color
        return tv(r.mapNo, Type.CAPTION, ShuttleModel.chipText(c), true).apply {
            gravity = Gravity.CENTER
            minWidth = dp(22)
            setPadding(dp(5), dp(1), dp(5), dp(1))
            background = GradientDrawable().apply { cornerRadius = dp(Radius.SM).toFloat(); setColor(c) }
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
    }

    /** One numbered step: what to do, an optional second line, and a line chip for a train. */
    private class Step(val text: String, val sub: String = "", val line: ShuttleModel.Route? = null,
                       val walk: ShuttleModel.Leg.Walk? = null, val nextBus: ShuttleModel.Leg.Bus? = null)

    /** The steps of a way: walks, buses, and for a train where to get on (line, direction, platform), where to get off and how to change. */
    private fun stepList(d: ShuttleModel.Data, j: ShuttleModel.Journey): List<Step> {
        val out = ArrayList<Step>()
        j.legs.forEachIndexed { i, leg ->
            when (leg) {
                is ShuttleModel.Leg.Walk -> {
                    val prev = (j.legs.getOrNull(i - 1) as? ShuttleModel.Leg.Bus)?.ride?.route
                    val next = (j.legs.getOrNull(i + 1) as? ShuttleModel.Leg.Bus)?.ride?.route
                    out.add(Step(ShuttleModel.changeStep(d, leg, prev, next)
                        ?: ("Walk ${leg.end - leg.start} min to ${leg.to.name}" + (leg.meters?.let { " ($it m)" } ?: "")),
                        walk = leg, nextBus = j.legs.getOrNull(i + 1) as? ShuttleModel.Leg.Bus))
                }
                is ShuttleModel.Leg.Bus -> {
                    val r = leg.ride
                    val a = place(d, r.route.stops[r.fromIdx]); val b = place(d, r.route.stops[r.toIdx])
                    if (r.route.isRail) {
                        out.add(Step(ShuttleModel.railStep(d, r), "From $a: be there by ${ShuttleModel.fmt(r.depart)} (a ${ShuttleModel.vehicle(r.route)} every ~${r.wait} min)", r.route))
                        out.add(Step("Get off at $b", "~${ShuttleModel.fmt(r.arrive)}"))
                        return@forEachIndexed
                    }
                    val stopsN = r.toIdx - r.fromIdx
                    val way = r.route.towards.takeIf { it.isNotEmpty() }?.let { " towards $it" } ?: ""
                    out.add(Step(if (r.route.frequent) "${r.route.label}$way from $a: be there by ${ShuttleModel.fmt(r.depart)} (every ~${r.wait} min). Get off at $b, ~${ShuttleModel.fmt(r.arrive)}"
                    else "${r.route.label} at ${ShuttleModel.fmt(r.depart)} from $a" + (if (stopsN > 0) ", $stopsN stop${if (stopsN == 1) "" else "s"}" else "") +
                        ". Get off at $b, ~${ShuttleModel.fmt(r.arrive)}"))
                }
            }
        }
        return out
    }

    /** A way's steps as a numbered line down the side: walk, bus (where to get on and off), walk; a train gets its
     *  line chip, a walk has Walk me there. */
    private fun steps(d: ShuttleModel.Data, j: ShuttleModel.Journey, day: LocalDate): View {
        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(0, dp(8), 0, 0) }
        val list = stepList(d, j)
        list.forEachIndexed { i, st ->
            val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            val num = tv("${i + 1}", Type.CAPTION, Ui.TEXT, true).apply {
                gravity = Gravity.CENTER
                background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(Ui.RAISED); setStroke(dp(1), Ui.BORDER_STRONG) }
            }
            val rail = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL }
            rail.addView(num, LinearLayout.LayoutParams(dp(24), dp(24)))
            if (i < list.size - 1) rail.addView(View(this).apply { setBackgroundColor(Ui.BORDER_STRONG) }, LinearLayout.LayoutParams(dp(2), 0, 1f))
            row.addView(rail, LinearLayout.LayoutParams(dp(28), ViewGroup.LayoutParams.MATCH_PARENT).apply { rightMargin = dp(10) })
            val body = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(0, dp(2), 0, dp(10)) }
            val head = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
            st.line?.takeIf { it.mapNo.isNotEmpty() }?.let { head.addView(lineChip(it), LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { rightMargin = dp(8) }) }
            head.addView(tv(st.text, Type.LABEL, Ui.TEXT, st.line != null), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            body.addView(head)
            if (st.sub.isNotEmpty()) body.addView(tv(st.sub, Type.CAPTION, Ui.DIM).apply { setPadding(0, dp(2), 0, 0) })
            body.contentDescription = (st.line?.let { "Line ${it.mapNo}. " } ?: "") + st.text + if (st.sub.isNotEmpty()) ". ${st.sub}" else ""
            // a walk worth guiding (not the few metres across a station forecourt): turn-by-turn along the footpaths,
            // and whether you make the bus after it
            val leg = st.walk
            if (leg != null && leg.to.lat != null && (leg.meters ?: 999) >= 60) {
                val nextBus = st.nextBus
                val busAt = nextBus?.let { day.atStartOfDay(zone()).toInstant().toEpochMilli() + it.ride.depart * 60_000L }
                body.addView(chip("Walk me there", false, size = Type.LABEL, padH = 12) {
                    WalkActivity.open(this, leg.to, leg.from, busAt, nextBus?.ride?.route?.label?.removePrefix("Route "))
                }.apply { contentDescription = "Walk me there: turn by turn to ${leg.to.name}" },
                    LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(6) })
            }
            row.addView(body, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            col.addView(row, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        }
        return col
    }

    /** The fare row (only when fares are loaded): "RM 4.40 · student RM 2.20"; tap for each paid part, its source and date. */
    private fun fareRow(d: ShuttleModel.Data, f: ShuttleModel.Fare): View {
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(0, dp(6), 0, 0) }
        val head = tv("Fare: " + ShuttleModel.fareSummary(f), Type.LABEL, Ui.TEXT, true)
        val more = tv(ShuttleModel.fareBreakdown(d, f).joinToString("\n"), Type.CAPTION, Ui.DIM).apply { visibility = View.GONE; setPadding(0, dp(4), 0, 0) }
        box.addView(head); box.addView(more)
        box.isClickable = true
        box.contentDescription = head.text.toString() + ". Tap for each part of the fare."
        box.setOnClickListener { more.visibility = if (more.visibility == View.VISIBLE) View.GONE else View.VISIBLE }
        return box
    }

    /** Open Grab / Open Bolt, with the destination filled in where the apps take it (see [RideHailLinks]). */
    private fun rideHail(to: ShuttleModel.Place): View {
        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; setPadding(0, dp(4), 0, 0) }
        row.addView(button("Open Grab", Emphasis.SECONDARY) { RideHailLinks.openGrab(this, to) }.apply {
            contentDescription = "Open Grab with ${to.name} as the drop-off"
        }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { rightMargin = dp(8) })
        row.addView(button("Open Bolt", Emphasis.SECONDARY) { RideHailLinks.openBolt(this, to) }.apply {
            contentDescription = "Open Bolt with ${to.name} as the drop-off"
        }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        return row
    }

    /** "AB comes in ~14 min · leave in 7 min" (shown after a timer icon); [offset] = minutes from now to midnight of the planned day. */
    private fun waitText(j: ShuttleModel.Journey, offset: Long): String {
        fun dur(m: Long) = if (m < 60) "$m min" else "${m / 60} h" + (if (m % 60 > 0) " ${m % 60} min" else "")
        val leave = offset + j.depart
        if (leave < 0 || leave > 24 * 60) return ""
        val leaveS = if (leave <= 0) "leave now" else "leave in ${dur(leave)}"
        val bus = j.buses.firstOrNull() ?: return leaveS.replaceFirstChar { it.uppercase() }
        val wait = offset + bus.ride.depart
        val name = bus.ride.route.label.removePrefix("Route ")
        val comes = if (wait <= 0) "$name is due now" else "$name comes in ~${dur(wait)}"
        return comes + if (leave < wait) " · $leaveS" else ""
    }

    private fun render() {
        stale = false
        val d = Shuttle.data(this)
        val today = LocalDate.now(zone())
        val now = LocalTime.now(zone()).let { it.hour * 60 + it.minute }
        planBox.removeAllViews()
        restBox.removeAllViews()
        tabBox.removeAllViews()
        // a trip running: one tap back to it
        if (TripTracker.active(this)) tabBox.addView(iconText(R.drawable.lk_bus, "Your trip is running · Open", Type.LABEL, onFill(Ui.SIGNAL), true).apply {
            minHeight = dp(Ui.touch(48)); setPadding(dp(14), 0, dp(14), 0); compoundDrawablePadding = dp(8); gravity = Gravity.CENTER_VERTICAL
            background = rippleBg(Ui.SIGNAL, Ui.SIGNAL, this@ShuttleActivity, Radius.SM); isClickable = true
            setOnClickListener { startActivity(Intent(this@ShuttleActivity, TripActivity::class.java)) }
        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { bottomMargin = dp(8) })
        tabBox.chips(listOf("Navigate", "Explore"), setOf(tab), false) { tab = it.first(); render() }
        (map.view.parent as? ViewGroup)?.removeView(map.view)
        val mapLp = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(320)).apply { topMargin = dp(12) }
        planBox.visibility = if (tab == 0) View.VISIBLE else View.GONE
        restBox.visibility = if (tab == 1) View.VISIBLE else View.GONE
        if (tab == 0) {
            val shownJourney = try { renderPlanner(d, today, now) } catch (e: Exception) {
                Guard.record(this, "shuttle planner", e)
                planBox.removeAllViews()
                planBox.label("Could not show this trip (${e.javaClass.simpleName}). Choose the place again, or tell the developer from Settings → Feedback.", Type.LABEL, Ui.ORANGE, 12)
                planBox.addView(button("Start again", Emphasis.SECONDARY) { editing = ""; setTrip(Shuttle.homeId(this).ifEmpty { "UMC" }, "") },
                    LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(8) })
                null
            }
            planBox.addView(map.view, mapLp)
            planBox.addView(mapKey())
            planBox.label("Green: from · red: to · blue: you · orange: faculties. Tap a stop to choose it. Pinch to zoom.", Type.CAPTION, Ui.DIM, 4)
            map.show(d, null, shownJourney,
                placeOf(d, fromId), placeOf(d, toId))
            return
        }
        val col = restBox

        // ---- does it run today?
        val runsToday = d.routes.any { ShuttleModel.runs(it, today).isNotEmpty() }
        val status = when {
            !runsToday -> "No buses from here today."
            d.routes.none { it.isUm && ShuttleModel.runs(it, today).isNotEmpty() } -> "No UM shuttle today (it runs Monday to Friday). Rapid KL buses still run."
            !AcademicCalendar.inTeaching(this, today) -> "Outside teaching weeks: the shuttle may not run (breaks and study week)."
            today.dayOfWeek == DayOfWeek.FRIDAY -> "Friday: no buses 12:30 pm – 2:30 pm (Friday prayer)."
            else -> ""
        }
        if (status.isNotEmpty()) col.label(status, Type.LABEL, Ui.ORANGE, 6).bold()

        // ---- next buses from a stop
        col.sectionHeading("Next buses from", 16)
        // a building has no buses of its own: its stop's
        val busFrom = stopId.takeIf { d.places[it]?.isStop == true } ?: "UMC"
        // the same type-to-search field as Navigate, stops only (D10, R4)
        col.addView(placeField("Next buses from", "Type a stop: KK12, library, KL Gateway…", busFrom, only = { it.isStop }) { id ->
            if (id.isNotEmpty() && id != busFrom) { stopId = id; render() }
        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(6) })
        // a Rapid KL stop by a station says so (R6): "LRT Universiti, 2 min walk"
        d.places[busFrom]?.let { s ->
            // a walk is never shorter than the straight line: far stations need no footpath worked out
            d.places.values.filter { r -> r.isRail && (ShuttleModel.meters(s, r) ?: return@filter false) <= 700 }
                .mapNotNull { r -> ShuttleModel.walkEstimate(s, r)?.let { r to it } }
                .filter { it.second.first <= 700 }.minByOrNull { it.second.first }
                ?.let { (r, w) -> col.addView(iconText(R.drawable.ic_train, "${r.name}, ${w.second} min walk", Type.LABEL, Ui.TEXT).apply { setPadding(0, dp(6), 0, 0) }) }
        }
        val all = ShuttleModel.departures(d, busFrom, today, now)
        // a Rapid route shows once ("every 15 min"); UM shuttle trips by time
        val next = (all.filter { !it.run.route.frequent }.take(5) +
            all.filter { it.run.route.frequent }.distinctBy { it.run.route.id + "|" + it.run.route.towards }).sortedBy { it.time }
        if (next.isEmpty()) {
            // the first bus on the next day the shuttle runs
            val later = (1..7L).asSequence().map { today.plusDays(it) }
                .mapNotNull { day -> ShuttleModel.departures(d, busFrom, day).firstOrNull()?.let { Pair(day, it) } }
                .firstOrNull()
            col.label(
                "No more buses from here today." + (later?.let { (day, dep) ->
                    " Next: ${day.format(DateTimeFormatter.ofPattern("EEE d MMM", Locale.ENGLISH))} ${ShuttleModel.fmt(dep.time)}, route ${dep.run.route.id}."
                } ?: ""),
                Type.LABEL, Ui.DIM, 8,
            )
        }
        val liveShown = HashSet<String>()
        for (dep in next) {
            val r = dep.run.route
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(12), dp(10), dp(12), dp(10))
                background = rippleBg(Ui.BAR, Ui.BORDER, this@ShuttleActivity, Radius.MD)
                isClickable = true
                setOnClickListener { routeIdx = d.routes.indexOf(r); render() }
            }
            // white or dark ink, whichever reads better on this route's colour (white on BA, D, E read 3.3:1, A6)
            row.addView(tv(if (r.isRail) r.label.substringBefore(' ') else r.id, Type.BODY, routeInk(r.color), true).apply {
                gravity = Gravity.CENTER
                background = GradientDrawable().apply { cornerRadius = dp(Radius.SM).toFloat(); setColor(r.color) }
            }, LinearLayout.LayoutParams(dp(44), dp(32)))
            val texts = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(12), 0, 0, 0) }
            val mins = dep.time - now
            // a Rapid KL bus reporting where it is: "● Live · in 6 min" (R5 step 2)
            // only the first departure of a route's way from this stop: the live bus is that one (later trips keep their times)
            val liveMin = if (r.operator == "rapid" && liveShown.add("${r.id}|${r.towards}|${dep.idx}")) LiveBuses.minutesTo(d, r, dep.idx) else null
            val head = when {
                liveMin != null -> "Live · " + if (liveMin <= 0) "arriving" else "in $liveMin min"
                r.frequent -> "${if (r.isRail) "Train" else "Rapid"} · every ~${dep.run.wait} min (until ${ShuttleModel.fmt(r.bandsOn(today).maxOf { it.to })})"
                else -> "${ShuttleModel.fmt(dep.time)}  ·  " + (if (mins <= 0) "now" else "in $mins min")
            }
            if (liveMin != null) texts.addView(iconText(R.drawable.ic_dot, head, Type.BODY_L, liveInk(), true).apply { compoundDrawablePadding = dp(6) })
            else texts.addView(tv(head, Type.BODY_L, Ui.TEXT, true))
            // a Rapid KL bus with no live position: say the time is the timetable's
            if (r.operator == "rapid" && r.frequent && liveMin == null && LiveBuses.fresh)
                texts.addView(tv("Timetable: no bus on this route is reporting now", Type.CAPTION, Ui.DIM))
            else if (liveMin != null && r.frequent) texts.addView(tv("Then every ~${dep.run.wait} min", Type.CAPTION, Ui.DIM))
            texts.addView(tv("→ " + (r.towards.takeIf { it.isNotEmpty() }?.let { "towards $it: " } ?: "") +
                r.stops.drop(dep.idx + 1).joinToString(" → ") { Shuttle.stopName(this, it) }, Type.CAPTION, Ui.DIM).apply {
                maxLines = 2; ellipsize = android.text.TextUtils.TruncateAt.END
            })
            row.addView(texts, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            row.contentDescription = if (liveMin != null) "${r.label}, live: ${if (liveMin <= 0) "arriving now" else "in $liveMin minutes"}. Tap for the route."
                else if (r.frequent) "${r.label}, every ${dep.run.wait} minutes. Tap for the route."
                else "${r.label} at ${ShuttleModel.fmt(dep.time)}, ${if (mins <= 0) "now" else "in $mins minutes"}. Tap for the route."
            col.addView(row, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(6) })
        }
        if (Shuttle.homeId(this).isEmpty()) {
            col.label("Tip: set your home stop in Settings → UM shuttle, and Home shows which bus to take to each class.", Type.CAPTION, Ui.DIM, 8)
        }

        // ---- one route: stops in order with the next trip's time, then today's trips
        col.sectionHeading("Routes", 22)
        routeIdx = routeIdx.coerceIn(0, (d.routes.size - 1).coerceAtLeast(0))
        if (d.routes.isEmpty()) return
        // one chip per route; a Rapid KL route that runs both ways then asks which way
        val ids = d.routes.map { it.id }.distinct()
        val curId = d.routes[routeIdx].id
        val chipRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        for (rid in ids) chipRow.addView(chip(rid, rid == curId, size = Type.LABEL, padH = 12) {
            routeIdx = d.routes.indexOfFirst { it.id == rid }; render()
        }.apply { isSelected = rid == curId; contentDescription = d.routes.first { it.id == rid }.label },
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { rightMargin = dp(6) })
        col.addView(android.widget.HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false; addView(chipRow) },
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(6) })
        // a two-way route: which way; a route with a weekday and a weekend timetable: the one for today
        val sameId = d.routes.withIndex().filter { it.value.id == curId }
        val ways = sameId.filter { it.value.towards.isNotEmpty() }.distinctBy { it.value.towards }
        if (ways.isEmpty() && sameId.size > 1 && sameId.none { it.index == routeIdx && ShuttleModel.runs(it.value, today).isNotEmpty() })
            sameId.firstOrNull { ShuttleModel.runs(it.value, today).isNotEmpty() }?.let { routeIdx = it.index }
        if (ways.size > 1) col.chips(ways.map { "Towards " + it.value.towards }, setOf(ways.indexOfFirst { it.index == routeIdx }.coerceAtLeast(0)), false) { sel ->
            routeIdx = ways[sel.first()].index; render()
        }
        if (d.routes.any { it.frequent }) col.label(d.routes.filter { it.isUm }.map { it.id }.distinct().joinToString(", ") + ": UM shuttle · " +
            d.routes.filter { it.operator == "rapid" }.map { it.id }.distinct().joinToString(", ") + ": Rapid KL bus · " +
            d.routes.filter { it.isRail }.distinctBy { it.id }.joinToString(", ") { "${it.id}: ${it.label}" }, Type.CAPTION, Ui.DIM, 4)
        val r = d.routes[routeIdx]
        col.label("${r.label} · ${r.name}" + (if (r.towards.isNotEmpty()) " · towards ${r.towards}" else ""), Type.BODY_L, Ui.TEXT, 12).bold()
        // the route on the map, along the roads; your stop in green
        col.addView(map.view, mapLp)
        col.addView(mapKey())
        col.label("Blue: this route's stops · green: the stop above · orange: faculties. Tap a stop for its next buses.", Type.CAPTION, Ui.DIM, 4)
        map.show(d, r, null, d.places[busFrom], null)
        val runs = ShuttleModel.runs(r, today)
        // the trip to show along the stops: the one running now, else the next, else the first of the day
        // (a Rapid route has no fixed trips: its stops show minutes from the start instead)
        val shown = if (r.frequent) null else runs.firstOrNull { now <= it.end } ?: runs.firstOrNull()
        col.label(
            when {
                r.frequent -> "${if (r.isRail) "Train" else "Rapid KL bus"}, no fixed times. ${if (r.isRail) "Stations" else "Stops"}, with minutes from ${Shuttle.stopName(this, r.stops[0])}:"
                shown == null -> "No trips today. Stops, with minutes from the start:"
                now in shown.start..shown.end -> "On the road now (left ${ShuttleModel.fmt(shown.start)}):"
                else -> "Next trip, ${ShuttleModel.fmt(shown.start)} from ${Shuttle.stopName(this, r.stops[shown.first])}:"
            }, Type.CAPTION, Ui.DIM, 4,
        )
        r.stops.forEachIndexed { i, id ->
            val skipped = shown != null && i < shown.first
            val time = when {
                shown == null -> "+${r.offsets[i] - r.offsets[0]} min"
                skipped -> "—"
                else -> "~" + ShuttleModel.fmt(shown.at(i))
            }
            val passed = shown != null && !skipped && shown.at(i) < now
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                minimumHeight = dp(Ui.touch(48))
            }
            row.addView(dot(if (passed || skipped) Ui.tint(r.color, 0x66) else r.color), LinearLayout.LayoutParams(dp(12), dp(12)).apply { rightMargin = dp(12) })
            row.addView(tv(Shuttle.stopName(this, id), Type.BODY, if (passed || skipped) Ui.DIM else Ui.TEXT), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            row.addView(tv(time, Type.LABEL, if (passed || skipped) Ui.DIM else Ui.TEXT, !passed && !skipped))
            row.isClickable = true
            row.background = rippleBg(Ui.BG, 0, this, Radius.SM)
            row.setOnClickListener { if (d.places[id]?.isStop == true) { stopId = id; render() } }
            row.contentDescription = "${Shuttle.stopName(this, id)}, $time. Tap for the next buses from here."
            col.addView(row, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        }
        if (r.tailEstimated) col.label("The last stops' times are estimated.", Type.CAPTION, Ui.DIM, 2)
        if (shown != null && shown.first > 0) {
            col.label("Morning trips until ${ShuttleModel.fmt(r.farUntil)} start at ${Shuttle.stopName(this, r.farStop)}.", Type.CAPTION, Ui.DIM, 2)
        }

        if (r.frequent) {
            col.sectionHeading("How often", 16)
            val week = r.bands.filter { 1 in it.days }
            val weekend = r.bands.filter { 6 in it.days || 7 in it.days }
            fun bandText(bs: List<ShuttleModel.Band>) = bs.joinToString("\n") { "every ${it.every} min, ${ShuttleModel.fmt(it.from)}–${ShuttleModel.fmt(it.to)}" }
            if (week.isNotEmpty()) col.label("Weekdays\n" + bandText(week), Type.LABEL, Ui.TEXT, 4)
            if (weekend.isNotEmpty()) col.label("Weekends\n" + bandText(weekend), Type.LABEL, Ui.TEXT, 8)
            col.label("Runs in semester breaks too. Live arrivals: MyRapid PULSE app.", Type.CAPTION, Ui.DIM, 6)
            col.addView(chip("Open MyRapid PULSE", false, size = Type.LABEL, padH = 12) {
                open("https://play.google.com/store/search?q=MyRapid%20PULSE&c=apps")
            }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(8) })
        } else if (runs.isNotEmpty()) {
            col.sectionHeading("Today's trips (from the first stop)", 16)
            val sb = SpannableStringBuilder()
            for ((k, run) in runs.withIndex()) {
                if (k > 0) sb.append("   ")
                val s = sb.length
                sb.append(ShuttleModel.fmt(run.start) + if (run.first > 0) "*" else "")
                if (run.end < now) sb.setSpan(ForegroundColorSpan(Ui.tint(Ui.DIM, 0x88)), s, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            }
            col.addView(tv(sb, Type.BODY, Ui.TEXT).apply { setLineSpacing(dp(4).toFloat(), 1f); setPadding(0, dp(6), 0, 0) })
            if (runs.any { it.first > 0 }) col.label("* starts at ${Shuttle.stopName(this, r.farStop)}", Type.CAPTION, Ui.DIM, 4)
        }

        // ---- source and contact
        col.sectionHeading("About these times", 24)
        for (n in d.notes) col.label("• $n", Type.CAPTION, Ui.DIM, 4)
        col.label("Source: ${d.source}. Data as of ${d.generatedAt}.", Type.CAPTION, Ui.DIM, 8)
        val links = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        fun linkBtn(label: String, go: () -> Unit) = links.addView(chip(label, false, size = Type.LABEL, padH = 12) { go() },
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { if (links.childCount > 0) leftMargin = dp(6) })
        if (d.officialUrl.isNotEmpty()) linkBtn("Official page") { open(d.officialUrl) }
        if (d.phone.isNotEmpty()) linkBtn("Call") { open("tel:" + d.phone.replace(" ", "")) }
        if (d.email.isNotEmpty()) linkBtn("Email") { open("mailto:" + d.email) }
        if (links.childCount > 0) col.addView(links, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(10) })
    }
}
