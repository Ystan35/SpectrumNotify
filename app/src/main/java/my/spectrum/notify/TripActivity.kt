package my.spectrum.notify

import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import org.osmdroid.util.GeoPoint

/**
 * The trip you started: what to do now (a countdown to the bus, live where Rapid KL reports it), the steps with the
 * one you are on marked, and the map with your way, you (a blue dot that moves as you walk and ride) and the live
 * buses on it, moving as they report. Follow me keeps you in the middle. End trip stops the notification too.
 */
class TripActivity : BaseActivity() {
    private lateinit var col: LinearLayout
    private lateinit var top: LinearLayout
    private lateinit var stepsBox: LinearLayout
    private lateinit var map: ShuttleMap
    /** The step the map was last zoomed to. */
    private var fittedLeg = -1
    /** Keep you in the middle of the map (off once you drag it). */
    private var follow = false
    private lateinit var followBtn: android.widget.TextView
    private lateinit var note: android.widget.TextView
    private lateinit var endBtn: android.widget.Button
    private var lastRender = 0L
    private val handler = Handler(Looper.getMainLooper())
    private val tick = object : Runnable {
        override fun run() {
            val live = TripTracker.needsLive(TripTracker.trip(this@TripActivity, Shuttle.data(this@TripActivity)))
            Thread { if (live) LiveBuses.refresh(); handler.post { render() } }.start()
            handler.postDelayed(this, 15_000)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        col = screen("Your trip")
        top = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        stepsBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        map = ShuttleMap(this) { }
        map.onDrag = { if (follow) { follow = false; showFollow() } }
        col.addView(top)
        // the map, with Follow me on it
        val frame = android.widget.FrameLayout(this)
        frame.addView(map.view, android.widget.FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        followBtn = chip("Follow me", false, size = Type.LABEL, padH = 14) {
            follow = !follow; showFollow()
            TripGps.fix(this)?.let { if (follow) map.centreOn(GeoPoint(it.lat, it.lng)) }
            if (!follow) { fittedLeg = -1; render() }
        }
        frame.addView(followBtn, android.widget.FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
            Gravity.BOTTOM or Gravity.END).apply { setMargins(dp(10), dp(10), dp(10), dp(30)) })
        col.addView(frame, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(340)).apply { topMargin = dp(12) })
        note = col.label("", Type.CAPTION, Ui.DIM, 4)
        col.addView(stepsBox)
        endBtn = col.btn("End trip", Emphasis.SECONDARY) {
            TripService.stop(this)
            finish()
        }
        render()
    }

    override fun onResume() {
        super.onResume(); recreateIfLookChanged(); map.onResume(); handler.post(tick)
        if (WalkRouter.loaded() == null) Thread { WalkRouter.graph(applicationContext); handler.post { if (!isFinishing) { map.redraw(); render() } } }.start()
        // each new location: move the dot now; the words and steps at most every 8 seconds
        TripGps.listener = { f -> handler.post { onFix(f) } }
    }
    override fun onPause() { super.onPause(); map.onPause(); handler.removeCallbacks(tick); TripGps.listener = null }

    private fun onFix(f: TripGps.Fix) {
        if (isFinishing) return
        val g = GeoPoint(f.lat, f.lng)
        map.setMe(g, f.acc)
        if (follow) map.centreOn(g)
        if (System.currentTimeMillis() - lastRender > 8_000) render()
    }

    private fun showFollow() {
        followBtn.text = if (follow) "Following you" else "Follow me"
        followBtn.background = roundBg(if (follow) Ui.CYAN else Ui.RAISED, Ui.CYAN, this, Radius.SM)
        followBtn.setTextColor(if (follow) onFill(Ui.CYAN) else Ui.TEXT)
        followBtn.contentDescription = if (follow) "Following you on the map. Tap to stop." else "Follow me on the map"
    }

    private fun canLocate() = checkSelfPermission(android.Manifest.permission.ACCESS_FINE_LOCATION) == android.content.pm.PackageManager.PERMISSION_GRANTED ||
        checkSelfPermission(android.Manifest.permission.ACCESS_COARSE_LOCATION) == android.content.pm.PackageManager.PERMISSION_GRANTED
    override fun onDestroy() { map.onDestroy(); super.onDestroy() }

    private fun render() {
        if (isFinishing) return
        lastRender = System.currentTimeMillis()
        val d = Shuttle.data(this)
        val t = TripTracker.trip(this, d)
        top.removeAllViews(); stepsBox.removeAllViews()
        if (t == null) {
            top.label("No trip running. Start one from the Shuttle screen: pick where to go, choose a way, then Start trip.", Type.BODY, Ui.DIM, 12)
            map.view.visibility = View.GONE; followBtn.visibility = View.GONE; note.visibility = View.GONE
            endBtn.visibility = View.GONE   // nothing to end
            return
        }
        endBtn.visibility = View.VISIBLE
        val s = TripTracker.status(this, d, t)
        // what to do now, big
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; setPadding(dp(16), dp(14), dp(16), dp(16))
            background = roundBg(Ui.tint(Ui.CYAN, 0x22), Ui.CYAN, this@TripActivity, Radius.MD)
        }
        if (s.live) card.addView(iconText(R.drawable.ic_dot, "Live", Type.LABEL, if (Ui.dark) 0xFF7DDC9C.toInt() else 0xFF0B6B2A.toInt(), true).apply { compoundDrawablePadding = dp(4) })
        card.addView(tv(s.title, Type.HEADLINE, Ui.TEXT, true).apply { setPadding(0, dp(2), 0, 0); if (android.os.Build.VERSION.SDK_INT >= 28) isAccessibilityHeading = true })
        card.addView(tv(s.text, Type.BODY_L, Ui.TEXT).apply { setPadding(0, dp(6), 0, 0) })
        if (s.done) card.addView(tv("The trip is over.", Type.LABEL, Ui.DIM))
        // walking now: turn by turn to the stop (or the end), with the bus after it for "Hurry"
        (t.journey.legs.getOrNull(s.leg) as? ShuttleModel.Leg.Walk)?.takeIf { !s.done && it.to.lat != null && (it.meters ?: 999) >= 60 }?.let { w ->
            val nb = t.journey.legs.getOrNull(s.leg + 1) as? ShuttleModel.Leg.Bus
            card.addView(chip("Walk me there", true, size = Type.LABEL, padH = 14) {
                val here = TripGps.fix(this)?.let { ShuttleModel.Place("me", "You", false, "", "", it.lat, it.lng) } ?: w.from
                WalkActivity.open(this, w.to, here, s.countdownTo.takeIf { nb != null }, nb?.ride?.route?.label?.removePrefix("Route "))
            }.apply { contentDescription = "Walk me there: turn by turn to ${w.to.name}" },
                LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(10) })
        }
        card.accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        top.addView(card, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(6) })
        top.label("${t.from.name} → ${t.to.name}", Type.LABEL, Ui.DIM, 8)
        // the fare, only once fares are loaded (on hold: none ship), as on the Directions card
        ShuttleModel.fare(d, t.journey).takeIf { it.shown }?.let { top.label("Fare: " + ShuttleModel.fareSummary(it), Type.LABEL, Ui.TEXT, 2) }

        // the map: your way, and the live buses of the routes you take
        map.view.visibility = View.VISIBLE
        map.show(d, null, t.journey, t.from, t.to)
        val live = t.journey.buses.map { it.ride.route }.distinct().flatMap { r ->
            LiveBuses.buses.filter { b -> System.currentTimeMillis() / 1000 - b.at < 180 && LiveBuses.onRoute(d, r, b) }
                .map { b -> Triple(GeoPoint(b.lat, b.lng), r.label.removePrefix("Rapid ").removePrefix("Route "), r.color) }
        }
        map.addBuses(live)
        val me = TripGps.fix(this)
        map.setMe(me?.let { GeoPoint(it.lat, it.lng) }, me?.acc ?: 0f)
        followBtn.visibility = if (me != null) View.VISIBLE else View.GONE
        showFollow()
        note.text = when {
            !canLocate() -> "Location is off for this app, so the steps follow the timetable. Allow location in the phone's settings to see yourself on the map and get told when to get off."
            me == null -> "Finding where you are… Until then the steps follow the timetable."
            else -> "The blue dot is you. Buses with a number badge are where Rapid KL reports them now. The UM shuttle has no live feed."
        }
        if (follow && me != null) map.centreOn(GeoPoint(me.lat, me.lng))
        // zoomed to the step you are on (your stop and the buses coming to it), once per step so your own panning stays
        if (s.leg != fittedLeg && !follow) {
            fittedLeg = s.leg
            val pts = ArrayList<GeoPoint>()
            // you too
            if (me != null) pts.add(GeoPoint(me.lat, me.lng))
            fun add(p: ShuttleModel.Place?) { if (p?.lat != null && p.lng != null) pts.add(GeoPoint(p.lat, p.lng)) }
            when (val leg = t.journey.legs[s.leg]) {
                is ShuttleModel.Leg.Walk -> { add(leg.from); add(leg.to) }
                is ShuttleModel.Leg.Bus -> {
                    val stop = d.places[leg.ride.route.stops[leg.ride.fromIdx]]
                    add(stop); add(d.places[leg.ride.route.stops[leg.ride.toIdx]])
                    // the coming buses within 4 km of your stop
                    for (b in live) if (stop?.lat != null && MyPlaces.metersBetween(stop.lat, stop.lng!!, b.first.latitude, b.first.longitude) < 4000) pts.add(b.first)
                }
            }
            // a step before a bus: that bus's stop too
            (t.journey.legs.getOrNull(s.leg + 1) as? ShuttleModel.Leg.Bus)?.let { add(d.places[it.ride.route.stops[it.ride.fromIdx]]) }
            map.fitTo(pts)
        }

        // the steps, the one you are on marked
        stepsBox.sectionHeading("Steps", 16)
        t.journey.legs.forEachIndexed { i, leg ->
            val on = i == s.leg
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(10), dp(8), dp(10), dp(8)); minimumHeight = dp(Ui.touch(48))
                background = if (on) pickedBg(true) else null
            }
            row.addView(tv("${i + 1}", Type.CAPTION, if (i < s.leg) Ui.DIM else Ui.TEXT, true).apply {
                gravity = Gravity.CENTER
                background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(if (on) Ui.CYAN else Ui.RAISED); setStroke(dp(1), Ui.BORDER_STRONG) }
                if (on) setTextColor(onFill(Ui.CYAN))
            }, LinearLayout.LayoutParams(dp(26), dp(26)).apply { rightMargin = dp(12) })
            val legs = t.journey.legs
            val text = when (leg) {
                // a change between two stations says so ("Change to the Kajang line inside the station"), as on the Directions card
                is ShuttleModel.Leg.Walk -> ShuttleModel.changeStep(d, leg, (legs.getOrNull(i - 1) as? ShuttleModel.Leg.Bus)?.ride?.route,
                    (legs.getOrNull(i + 1) as? ShuttleModel.Leg.Bus)?.ride?.route) ?: "Walk ${leg.end - leg.start} min to ${leg.to.name}"
                is ShuttleModel.Leg.Bus -> (if (leg.ride.route.isRail) ShuttleModel.railStep(d, leg.ride)
                    else "${leg.ride.route.label}" + (leg.ride.route.towards.takeIf { it.isNotEmpty() }?.let { " towards $it" } ?: "")) +
                    " from ${d.places[leg.ride.route.stops[leg.ride.fromIdx]]?.name}, get off at ${d.places[leg.ride.route.stops[leg.ride.toIdx]]?.name}"
            } + "  ·  " + ShuttleModel.fmt(leg.start)
            row.addView(tv(text, Type.BODY, if (i < s.leg) Ui.DIM else Ui.TEXT, on), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            if (on) row.contentDescription = "Now: $text"
            stepsBox.addView(row, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(4) })
        }
        if (s.done) TripService.stop(this)
    }
}
