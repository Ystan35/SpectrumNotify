package my.spectrum.notify

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.tts.TextToSpeech
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.TextView
import org.osmdroid.util.GeoPoint
import java.util.Locale

/**
 * Walk me there: the way along the footpaths on a map, you on it as you walk, and the next turn in large type
 * ("Turn left onto the footpath · in 40 m"). At each turn the phone buzzes and, with Voice on, says it. If you leave
 * the way it finds a new one from where you are. Walking to a bus, it says whether you will make it ("Hurry: the bus
 * comes in 3 min"). Outside the area the paths cover, Google Maps takes over. Location is read only while this screen
 * is open, and the screen stays on.
 */
class WalkActivity : BaseActivity() {
    companion object {
        const val EXTRA_TO_LAT = "toLat"; const val EXTRA_TO_LNG = "toLng"; const val EXTRA_TO_NAME = "toName"
        const val EXTRA_FROM_LAT = "fromLat"; const val EXTRA_FROM_LNG = "fromLng"
        /** Walking to a bus: when it comes (epoch ms) and its name, for "Hurry". */
        const val EXTRA_BUS_AT = "busAt"; const val EXTRA_BUS_NAME = "busName"
        private const val REQ_LOCATION = 47
        /** Off the way by more than this (plus the fix's doubt): find a new way. */
        private const val OFF_M = 30.0
        /** The turn is said this far before it. */
        private const val SAY_M = 20.0

        /** Opens Walk me there to [to] (from [from] until the phone knows where you are). */
        fun open(ctx: Context, to: ShuttleModel.Place, from: ShuttleModel.Place? = null, busAt: Long? = null, busName: String? = null) {
            if (to.lat == null || to.lng == null) return
            ctx.startActivity(Intent(ctx, WalkActivity::class.java).apply {
                // the name people know, without Rapid KL's stop code ("Lembaga Farmasi Malaysia", not "… (PJ271)")
                putExtra(EXTRA_TO_LAT, to.lat); putExtra(EXTRA_TO_LNG, to.lng); putExtra(EXTRA_TO_NAME, to.name.replace(Regex("""\s*\([A-Z]{2}\d+\)$"""), ""))
                if (from?.lat != null && from.lng != null) { putExtra(EXTRA_FROM_LAT, from.lat); putExtra(EXTRA_FROM_LNG, from.lng) }
                if (busAt != null) { putExtra(EXTRA_BUS_AT, busAt); putExtra(EXTRA_BUS_NAME, busName) }
            })
        }

        /** Google Maps walking directions to a point. */
        fun googleMaps(ctx: Context, lat: Double, lng: Double) {
            val u = Uri.parse("https://www.google.com/maps/dir/?api=1&destination=$lat,$lng&travelmode=walking")
            try { ctx.startActivity(Intent(Intent.ACTION_VIEW, u)) } catch (_: Exception) { }
        }
    }

    private val handler = Handler(Looper.getMainLooper())
    private lateinit var map: ShuttleMap
    private lateinit var card: LinearLayout
    private lateinit var nextText: TextView
    private lateinit var nextIn: TextView
    private lateinit var summary: TextView
    private lateinit var hurry: TextView
    private lateinit var stepsBox: LinearLayout
    private lateinit var followBtn: TextView
    private lateinit var voiceBtn: TextView
    private lateinit var mapsBtn: TextView

    private var toLat = 0.0; private var toLng = 0.0; private var toName = ""
    private var graph: WalkRouter.Graph? = null
    private var route: WalkRouter.Route? = null
    private var fix: TripGps.Fix? = null
    /** Metres walked along [route], and the point of it you are at. */
    private var along = 0.0
    private var seg = 0
    private var offCount = 0
    private var lastReroute = 0L
    private val said = HashSet<Int>()
    private var arrived = false
    private var follow = true
    private var voice = true
    private var tts: TextToSpeech? = null
    private var ttsReady = false
    private var lm: android.location.LocationManager? = null

    private val onLoc = object : android.location.LocationListener {
        override fun onLocationChanged(loc: android.location.Location) {
            val cur = fix
            if (loc.provider != android.location.LocationManager.GPS_PROVIDER && cur != null && cur.acc < loc.accuracy && System.currentTimeMillis() - cur.at < 20_000) return
            gotFix(TripGps.Fix(loc.latitude, loc.longitude, if (loc.hasAccuracy()) loc.accuracy else 50f, System.currentTimeMillis()))
        }
        @Deprecated("Deprecated in Java")
        override fun onStatusChanged(p: String?, s: Int, e: Bundle?) {}
        override fun onProviderEnabled(p: String) {}
        override fun onProviderDisabled(p: String) {}
    }

    /** Every few seconds: the bus countdown and "Hurry" move on even when you stand still. */
    private val tick = object : Runnable {
        override fun run() { showProgress(); handler.postDelayed(this, 5_000) }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        toLat = intent.getDoubleExtra(EXTRA_TO_LAT, 0.0); toLng = intent.getDoubleExtra(EXTRA_TO_LNG, 0.0)
        toName = intent.getStringExtra(EXTRA_TO_NAME).orEmpty()
        voice = getSharedPreferences("shuttle", MODE_PRIVATE).getBoolean("walkVoice", true)

        val col = screen("Walk to ${toName.ifEmpty { "there" }}")
        card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; setPadding(dp(16), dp(14), dp(16), dp(16))
            background = roundBg(Ui.tint(Ui.CYAN, 0x22), Ui.CYAN, this@WalkActivity, Radius.LG)
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        }
        nextText = tv("Finding the way…", Type.HEADLINE, Ui.TEXT, true).apply { if (android.os.Build.VERSION.SDK_INT >= 28) isAccessibilityHeading = true }
        nextIn = tv("", Type.BODY_L, Ui.TEXT).apply { setPadding(0, dp(4), 0, 0) }
        card.addView(nextText); card.addView(nextIn)
        col.addView(card, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(6) })
        summary = col.label("", Type.LABEL, Ui.DIM, 8)
        hurry = col.label("", Type.BODY, Ui.TEXT, 4).apply { visibility = View.GONE; setTypeface(typeface, android.graphics.Typeface.BOLD) }

        map = ShuttleMap(this) { }
        map.onDrag = { if (follow) { follow = false; showButtons() } }
        val frame = android.widget.FrameLayout(this)
        frame.addView(map.view, android.widget.FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        followBtn = chip("Follow me", false, size = Type.LABEL, padH = 14) {
            follow = !follow; showButtons()
            fix?.let { if (follow) map.centreOn(GeoPoint(it.lat, it.lng)) } ?: fitAll()
        }
        frame.addView(followBtn, android.widget.FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
            Gravity.BOTTOM or Gravity.END).apply { setMargins(dp(10), dp(10), dp(10), dp(30)) })
        col.addView(frame, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(360)).apply { topMargin = dp(12) })

        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        voiceBtn = chip("Voice on", voice, size = Type.LABEL, padH = 14) {
            voice = !voice
            getSharedPreferences("shuttle", MODE_PRIVATE).edit().putBoolean("walkVoice", voice).apply()
            if (!voice) tts?.stop()
            showButtons()
        }
        row.addView(voiceBtn)
        mapsBtn = chip("Open in Google Maps", false, size = Type.LABEL, padH = 14) { googleMaps(this, toLat, toLng) }
        row.addView(mapsBtn,
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { leftMargin = dp(8) })
        col.addView(row, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(10) })

        stepsBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        col.addView(stepsBox)
        col.label("Paths from OpenStreetMap (© OpenStreetMap contributors). Look out for traffic: the way may cross roads without a crossing. Your location stays on the phone.", Type.CAPTION, Ui.DIM, 12)
        col.btn("Stop walking", Emphasis.SECONDARY) { finish() }
        showButtons()

        // the stops and places, and the end of the walk
        map.show(Shuttle.data(this), null, null, null, null)
        map.setWalk(null, GeoPoint(toLat, toLng))
        map.fitTo(listOf(GeoPoint(toLat, toLng)))

        tts = TextToSpeech(applicationContext) { st ->
            ttsReady = st == TextToSpeech.SUCCESS && tts?.setLanguage(Locale.UK).let { it != null && it >= 0 }
        }
        // the paths (read once), then a first way from where the trip says you are
        Thread {
            val g = WalkRouter.graph(applicationContext)
            handler.post {
                if (isFinishing) return@post
                graph = g
                val fromLat = intent.getDoubleExtra(EXTRA_FROM_LAT, Double.NaN); val fromLng = intent.getDoubleExtra(EXTRA_FROM_LNG, Double.NaN)
                val f = fix
                when {
                    f != null -> reroute(f.lat, f.lng, false)
                    !fromLat.isNaN() -> reroute(fromLat, fromLng, false)
                    else -> showProgress()
                }
            }
        }.start()
    }

    override fun onResume() {
        super.onResume(); recreateIfLookChanged(); map.onResume()
        startLocation()
        handler.post(tick)
    }

    override fun onPause() {
        super.onPause(); map.onPause()
        try { lm?.removeUpdates(onLoc) } catch (_: Exception) { }
        lm = null
        handler.removeCallbacks(tick)
    }

    override fun onDestroy() {
        map.onDestroy()
        tts?.shutdown(); tts = null
        handler.removeCallbacksAndMessages(null)
        super.onDestroy()
    }

    private fun canLocate() = checkSelfPermission(android.Manifest.permission.ACCESS_FINE_LOCATION) == android.content.pm.PackageManager.PERMISSION_GRANTED ||
        checkSelfPermission(android.Manifest.permission.ACCESS_COARSE_LOCATION) == android.content.pm.PackageManager.PERMISSION_GRANTED

    @android.annotation.SuppressLint("MissingPermission")
    private fun startLocation() {
        if (lm != null) return
        if (!canLocate()) {
            requestPermissions(arrayOf(android.Manifest.permission.ACCESS_FINE_LOCATION, android.Manifest.permission.ACCESS_COARSE_LOCATION), REQ_LOCATION)
            return
        }
        val m = getSystemService(Context.LOCATION_SERVICE) as android.location.LocationManager
        lm = m
        for ((p, ms) in listOf(android.location.LocationManager.GPS_PROVIDER to 2_000L, android.location.LocationManager.NETWORK_PROVIDER to 5_000L)) {
            try { if (m.isProviderEnabled(p)) m.requestLocationUpdates(p, ms, 2f, onLoc, Looper.getMainLooper()) } catch (_: Exception) { }
        }
        // a recent fix to start with
        val recent = listOf(android.location.LocationManager.GPS_PROVIDER, android.location.LocationManager.NETWORK_PROVIDER)
            .mapNotNull { try { m.getLastKnownLocation(it) } catch (_: Exception) { null } }
            .filter { System.currentTimeMillis() - it.time < 60_000 }.minByOrNull { it.accuracy }
        recent?.let { onLoc.onLocationChanged(it) }
    }

    @Deprecated("Deprecated in Java")
    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode != REQ_LOCATION) return
        if (grantResults.any { it == android.content.pm.PackageManager.PERMISSION_GRANTED }) startLocation()
        else { summary.text = "Location is off, so the map cannot show where you are. The way is from the start of this step."; }
    }

    private fun showButtons() {
        // following needs a location
        followBtn.visibility = if (fix != null) View.VISIBLE else View.GONE
        followBtn.text = if (follow) "Following you" else "Follow me"
        followBtn.background = roundBg(if (follow) Ui.CYAN else Ui.RAISED, Ui.CYAN, this, Radius.LG)
        followBtn.setTextColor(if (follow) onFill(Ui.CYAN) else Ui.TEXT)
        followBtn.contentDescription = if (follow) "Following you on the map. Tap to stop." else "Follow me on the map"
        voiceBtn.text = if (voice) "Voice on" else "Voice off"
        voiceBtn.background = roundBg(if (voice) Ui.CYAN else Ui.RAISED, Ui.CYAN, this, Radius.LG)
        voiceBtn.setTextColor(if (voice) onFill(Ui.CYAN) else Ui.TEXT)
        voiceBtn.contentDescription = if (voice) "Spoken turns on. Tap to turn off." else "Spoken turns off. Tap to turn on."
    }

    private fun fitAll() {
        val r = route ?: return
        map.fitTo(r.lat.indices.map { GeoPoint(r.lat[it], r.lng[it]) })
    }

    /** A new way from [lat],[lng]; [said] says so when it replaces one you left. */
    private fun reroute(lat: Double, lng: Double, announce: Boolean) {
        lastReroute = System.currentTimeMillis()
        val g = graph
        route = if (g != null && g.covers(lat, lng) && g.covers(toLat, toLng)) WalkRouter.route(g, lat, lng, toLat, toLng, toName) else null
        along = 0.0; seg = 0; offCount = 0; said.clear()
        val r = route
        map.setWalk(r?.let { rr -> rr.lat.indices.map { GeoPoint(rr.lat[it], rr.lng[it]) } } ?: listOf(GeoPoint(lat, lng), GeoPoint(toLat, toLng)), GeoPoint(toLat, toLng))
        if (r != null) {
            if (fix == null || !follow) fitAll()
            renderSteps()
            if (announce) say("New way. " + (r.steps.getOrNull(1)?.text ?: r.steps.first().text), buzz = true)
            else say(r.steps.first().text + ". ${far(r.meters)}, about ${r.minutes} minutes.", buzz = false)
        } else {
            stepsBox.removeAllViews()
        }
        showProgress()
    }

    private fun far(m: Double) = if (m >= 950) "%.1f km".format(m / 1000) else "${(m / 10).toInt() * 10} m"

    private fun gotFix(f: TripGps.Fix) {
        if (isFinishing) return
        val first = fix == null
        fix = f
        if (first) showButtons()
        val g = GeoPoint(f.lat, f.lng)
        map.setMe(g, f.acc)
        if (follow) map.centreOn(g)
        val r = route
        if (r == null) {
            if (graph != null && System.currentTimeMillis() - lastReroute > 10_000) reroute(f.lat, f.lng, false) else showProgress()
            return
        }
        // where on the way you are: the nearest point, looking a little back and well ahead of the last one
        var best = Double.MAX_VALUE; var bestSeg = seg; var bestAlong = along
        val from = maxOf(0, seg - 3); val to = minOf(r.lat.size - 2, seg + 80)
        for (s in from..to) {
            val (m, frac) = toSegment(f.lat, f.lng, r.lat[s], r.lng[s], r.lat[s + 1], r.lng[s + 1])
            if (m < best) { best = m; bestSeg = s; bestAlong = r.cum[s] + frac * (r.cum[s + 1] - r.cum[s]) }
        }
        if (best > OFF_M + minOf(f.acc.toDouble(), 30.0)) {
            // off the way twice running: a new way from here (not more than every 8 seconds)
            offCount++
            if (offCount >= 2 && System.currentTimeMillis() - lastReroute > 8_000 && !arrived) { reroute(f.lat, f.lng, true); return }
        } else {
            offCount = 0
            if (bestAlong >= along - 10) { along = bestAlong; seg = bestSeg }
        }
        showProgress()
    }

    private fun toSegment(la: Double, lo: Double, aLa: Double, aLo: Double, bLa: Double, bLo: Double): Pair<Double, Double> {
        val k = Math.cos(Math.toRadians(la)) * 111_320.0
        val ax = (aLo - lo) * k; val ay = (aLa - la) * 110_574.0
        val bx = (bLo - lo) * k; val by = (bLa - la) * 110_574.0
        val dx = bx - ax; val dy = by - ay
        val len2 = dx * dx + dy * dy
        val fr = if (len2 == 0.0) 0.0 else (-(ax * dx + ay * dy) / len2).coerceIn(0.0, 1.0)
        val x = ax + fr * dx; val y = ay + fr * dy
        return Pair(Math.sqrt(x * x + y * y), fr)
    }

    /** The next turn, how far, the rest of the walk, the bus, and the spoken turn when it comes. */
    private fun showProgress() {
        if (isFinishing) return
        val r = route
        val f = fix
        val now = System.currentTimeMillis()
        val left: Double
        if (r == null) {
            // no paths here: straight-line help, and Google Maps
            val g = graph
            if (g == null) { nextText.text = "Finding the way…"; nextIn.text = ""; return }
            if (f == null && intent.getDoubleExtra(EXTRA_FROM_LAT, Double.NaN).isNaN()) {
                nextText.text = "Finding where you are…"; nextIn.text = "Go outdoors if this takes long."
                return
            }
            val la = f?.lat ?: intent.getDoubleExtra(EXTRA_FROM_LAT, 0.0); val lo = f?.lng ?: intent.getDoubleExtra(EXTRA_FROM_LNG, 0.0)
            left = WalkRouter.meters(la, lo, toLat, toLng)
            if (left > 3000) {
                // no walk: say so, and hand over
                nextText.text = "Too far to walk"
                nextIn.text = "${toName.ifEmpty { "It" }} is ${far(left)} away in a straight line. Use Open in Google Maps for directions (bus, train or car)."
            } else {
                nextText.text = "Head ${TripGps.direction(la, lo, toLat, toLng)} to ${toName.ifEmpty { "there" }}"
                nextIn.text = "${far(left)} in a straight line. The walking map covers UM and around it only: use Open in Google Maps for the way."
            }
            summary.text = ""
            // Google Maps is the way here: make it the button that stands out
            mapsBtn.background = roundBg(Ui.CYAN, Ui.CYAN, this, Radius.LG); mapsBtn.setTextColor(onFill(Ui.CYAN))
        } else {
            left = (r.meters - along).coerceAtLeast(0.0)
            val nearEnd = f != null && WalkRouter.meters(f.lat, f.lng, toLat, toLng) <= 15 + minOf(f.acc.toDouble(), 15.0)
            if (!arrived && (left <= 12 || nearEnd) && f != null) {
                arrived = true
                say(r.steps.last().text, buzz = true, long = true)
            }
            if (arrived) {
                nextText.text = r.steps.last().text
                nextIn.text = "You have arrived."
                summary.text = ""
            } else {
                val i = r.steps.indexOfFirst { it.atM > along + 3 }.let { if (it < 0) r.steps.size - 1 else it }
                val next = r.steps[i]
                val toNext = (next.atM - along).coerceAtLeast(0.0)
                // before setting off (no location yet): the first instruction
                val showFirst = f == null || along < 1 && i == 1 && toNext > 60
                nextText.text = if (showFirst && i == 1) r.steps[0].text else next.text
                nextIn.text = if (showFirst && i == 1) "then ${next.text.replaceFirstChar { it.lowercase() }} in ${far(toNext)}" else if (toNext < 8) "now" else "in ${far(toNext)}"
                if (f != null && toNext <= SAY_M && i !in said) { said.add(i); say(next.text, buzz = true) }
                val arrive = java.time.LocalTime.now(zone()).plusMinutes(Math.round(left / ShuttleModel.WALK_M_PER_MIN))
                summary.text = "${far(left)} · about ${maxOf(1, Math.round(left / ShuttleModel.WALK_M_PER_MIN))} min · arrive ${ShuttleModel.fmt(arrive.hour * 60 + arrive.minute)}"
                markStep(i)
            }
        }
        // walking to a bus: will you make it?
        val busAt = intent.getLongExtra(EXTRA_BUS_AT, 0L)
        if (busAt > 0 && !arrived) {
            val busIn = ((busAt - now) / 60_000.0)
            val walkMin = left / ShuttleModel.WALK_M_PER_MIN
            val name = intent.getStringExtra(EXTRA_BUS_NAME).orEmpty().ifEmpty { "The bus" }
            hurry.visibility = View.VISIBLE
            when {
                busIn < 0 -> { hurry.text = "$name was due ${(-busIn).toInt()} min ago."; hurry.setTextColor(Ui.DIM) }
                walkMin > busIn -> { hurry.text = "Hurry: $name comes in ${busIn.toInt()} min, about ${Math.ceil(walkMin).toInt()} min walk."; hurry.setTextColor(Ui.RED) }
                else -> { hurry.text = "$name comes in ${busIn.toInt()} min: you'll be there with about ${(busIn - walkMin).toInt()} min to spare."; hurry.setTextColor(Ui.TEXT) }
            }
        } else hurry.visibility = View.GONE
    }

    /** The steps, listed under the map; the next one marked. */
    private var marked = -1
    private fun renderSteps() {
        marked = -1
        stepsBox.removeAllViews()
        val r = route ?: return
        stepsBox.sectionHeading("Steps", 16)
        r.steps.forEachIndexed { i, s ->
            // "Turn left · after 40 m": the turn first, then how far after the one before
            val t = tv(s.text + (if (i > 0 && i < r.steps.size - 1) "  ·  after ${far(s.atM - r.steps[i - 1].atM)}" else ""), Type.BODY, Ui.TEXT).apply {
                setPadding(dp(10), dp(8), dp(10), dp(8)); minHeight = dp(Ui.touch(44)); gravity = Gravity.CENTER_VERTICAL
            }
            stepsBox.addView(t, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(2) })
        }
    }

    private fun markStep(i: Int) {
        if (i == marked) return
        val off = 1   // the heading
        for (k in 0 until stepsBox.childCount - off) {
            val v = stepsBox.getChildAt(k + off) as? TextView ?: continue
            v.background = if (k == i) roundBg(Ui.tint(Ui.CYAN, 0x22), Ui.CYAN, this, Radius.MD) else null
            v.setTextColor(if (k < i) Ui.DIM else Ui.TEXT)
            v.setTypeface(null, if (k == i) android.graphics.Typeface.BOLD else android.graphics.Typeface.NORMAL)
        }
        marked = i
    }

    /** A buzz, and the words when Voice is on. */
    private fun say(text: String, buzz: Boolean, long: Boolean = false) {
        if (buzz) try {
            val v = if (android.os.Build.VERSION.SDK_INT >= 31) getSystemService(android.os.VibratorManager::class.java).defaultVibrator
            else @Suppress("DEPRECATION") getSystemService(Context.VIBRATOR_SERVICE) as android.os.Vibrator
            v.vibrate(if (long) android.os.VibrationEffect.createWaveform(longArrayOf(0, 300, 150, 300), -1) else android.os.VibrationEffect.createOneShot(250, android.os.VibrationEffect.DEFAULT_AMPLITUDE))
        } catch (_: Exception) { }
        if (voice && ttsReady) tts?.speak(text, TextToSpeech.QUEUE_FLUSH, null, "walk")
    }
}
