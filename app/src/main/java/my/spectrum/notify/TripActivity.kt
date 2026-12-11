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
 * one you are on marked, and the map with your way and the live buses on it, moving as they report. End trip stops
 * the notification too.
 */
class TripActivity : BaseActivity() {
    private lateinit var col: LinearLayout
    private lateinit var top: LinearLayout
    private lateinit var stepsBox: LinearLayout
    private lateinit var map: ShuttleMap
    /** The step the map was last zoomed to. */
    private var fittedLeg = -1
    private val handler = Handler(Looper.getMainLooper())
    private val tick = object : Runnable {
        override fun run() {
            Thread { LiveBuses.refresh(); handler.post { render() } }.start()
            handler.postDelayed(this, 15_000)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        col = screen("Your trip")
        top = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        stepsBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        map = ShuttleMap(this) { }
        col.addView(top)
        col.addView(map.view, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(300)).apply { topMargin = dp(12) })
        col.label("Buses with a number badge are where Rapid KL reports them now. The UM shuttle has no live feed.", Type.CAPTION, Ui.DIM, 4)
        col.addView(stepsBox)
        col.btn("End trip", Emphasis.SECONDARY) {
            TripService.stop(this)
            finish()
        }
        render()
    }

    override fun onResume() { super.onResume(); recreateIfLookChanged(); map.onResume(); handler.post(tick) }
    override fun onPause() { super.onPause(); map.onPause(); handler.removeCallbacks(tick) }
    override fun onDestroy() { map.onDestroy(); super.onDestroy() }

    private fun render() {
        if (isFinishing) return
        val d = Shuttle.data(this)
        val t = TripTracker.trip(this, d)
        top.removeAllViews(); stepsBox.removeAllViews()
        if (t == null) {
            top.label("No trip running. Start one from the Shuttle screen: pick where to go, choose a way, then Start trip.", Type.BODY, Ui.DIM, 12)
            map.view.visibility = View.GONE
            return
        }
        val s = TripTracker.status(this, d, t)
        // what to do now, big
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; setPadding(dp(16), dp(14), dp(16), dp(16))
            background = roundBg(Ui.tint(Ui.CYAN, 0x22), Ui.CYAN, this@TripActivity, Radius.LG)
        }
        if (s.live) card.addView(iconText(R.drawable.ic_dot, "Live", Type.LABEL, if (Ui.dark) 0xFF7DDC9C.toInt() else 0xFF0B6B2A.toInt(), true).apply { compoundDrawablePadding = dp(4) })
        card.addView(tv(s.title, Type.HEADLINE, Ui.TEXT, true).apply { setPadding(0, dp(2), 0, 0); if (android.os.Build.VERSION.SDK_INT >= 28) isAccessibilityHeading = true })
        card.addView(tv(s.text, Type.BODY_L, Ui.TEXT).apply { setPadding(0, dp(6), 0, 0) })
        if (s.done) card.addView(tv("The trip is over.", Type.LABEL, Ui.DIM))
        card.accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        top.addView(card, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(6) })
        top.label("${t.from.name} → ${t.to.name}", Type.LABEL, Ui.DIM, 8)

        // the map: your way, and the live buses of the routes you take
        map.view.visibility = View.VISIBLE
        map.show(d, null, t.journey, t.from, t.to)
        val live = t.journey.buses.map { it.ride.route }.distinct().flatMap { r ->
            LiveBuses.buses.filter { b -> System.currentTimeMillis() / 1000 - b.at < 180 && LiveBuses.onRoute(d, r, b) }
                .map { b -> Triple(GeoPoint(b.lat, b.lng), r.label.removePrefix("Rapid ").removePrefix("Route "), r.color) }
        }
        map.addBuses(live)
        // zoomed to the step you are on (your stop and the buses coming to it), once per step so your own panning stays
        if (s.leg != fittedLeg) {
            fittedLeg = s.leg
            val pts = ArrayList<GeoPoint>()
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
                background = if (on) roundBg(Ui.tint(Ui.CYAN, 0x22), Ui.CYAN, this@TripActivity, Radius.MD) else null
            }
            row.addView(tv("${i + 1}", Type.CAPTION, if (i < s.leg) Ui.DIM else Ui.TEXT, true).apply {
                gravity = Gravity.CENTER
                background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(if (on) Ui.CYAN else Ui.RAISED); setStroke(dp(1), Ui.BORDER_STRONG) }
                if (on) setTextColor(onFill(Ui.CYAN))
            }, LinearLayout.LayoutParams(dp(26), dp(26)).apply { rightMargin = dp(12) })
            val text = when (leg) {
                is ShuttleModel.Leg.Walk -> "Walk ${leg.end - leg.start} min to ${leg.to.name}"
                is ShuttleModel.Leg.Bus -> "${leg.ride.route.label}" + (leg.ride.route.towards.takeIf { it.isNotEmpty() }?.let { " towards $it" } ?: "") +
                    " from ${d.places[leg.ride.route.stops[leg.ride.fromIdx]]?.name}, get off at ${d.places[leg.ride.route.stops[leg.ride.toIdx]]?.name}"
            } + "  ·  " + ShuttleModel.fmt(leg.start)
            row.addView(tv(text, Type.BODY, if (i < s.leg) Ui.DIM else Ui.TEXT, on), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            if (on) row.contentDescription = "Now: $text"
            stepsBox.addView(row, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(4) })
        }
        if (s.done) TripService.stop(this)
    }
}
