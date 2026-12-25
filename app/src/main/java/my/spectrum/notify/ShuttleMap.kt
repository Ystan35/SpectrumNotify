package my.spectrum.notify

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.drawable.BitmapDrawable
import android.view.MotionEvent
import org.osmdroid.config.Configuration
import org.osmdroid.tileprovider.tilesource.TileSourceFactory
import org.osmdroid.util.BoundingBox
import org.osmdroid.util.GeoPoint
import org.osmdroid.views.MapView
import org.osmdroid.views.overlay.CopyrightOverlay
import org.osmdroid.views.overlay.Marker
import org.osmdroid.views.overlay.Polyline
import java.io.File

/**
 * The OpenStreetMap map on the Shuttle screen (osmdroid): every place with coordinates as a dot, and either one
 * route's line or a planned journey (bus legs in the route colour, walks dashed). Tap a dot to pick it.
 */
class ShuttleMap(private val ctx: Context, private val onPlace: (ShuttleModel.Place) -> Unit) {
    companion object {
        /** Rapid KL green and the stations' violet, as on the tags in lists (R6). */
        const val RAPID = 0xFF0F6E2C.toInt()
        const val RAIL = 0xFF6A3FB0.toInt()
        /** Two road paths this far apart where they meet are still one line. */
        const val JOIN_M = 40.0
        private val PAREN = Regex("""\s*\(([^)]*)\)\s*$""")
        private val KK = Regex("""KK\d+""")
        private val STOP_CODE = Regex("""[A-Z]{2}\d+""")
    }

    val view: MapView

    /** What is drawn now, so a redraw with the same content keeps where you panned and zoomed. */
    private var shownKey = ""
    private var drawn: List<Any?>? = null

    init {
        // osmdroid keeps its settings and tile cache in the app's own folders; the user agent is required by OSM
        val conf = Configuration.getInstance()
        conf.load(ctx, ctx.getSharedPreferences("osmdroid", Context.MODE_PRIVATE))
        conf.userAgentValue = ctx.packageName
        conf.osmdroidBasePath = File(ctx.cacheDir, "osmdroid")
        conf.osmdroidTileCache = File(ctx.cacheDir, "osmdroid/tiles")
        view = MapView(ctx).apply {
            setTileSource(TileSourceFactory.MAPNIK)
            setMultiTouchControls(true)
            // the map moves between the Navigate and Explore tabs: keep it alive when detached (onDestroy ends it)
            setDestroyMode(false)
            zoomController.setVisibility(org.osmdroid.views.CustomZoomButtonsController.Visibility.SHOW_AND_FADEOUT)
            minZoomLevel = 13.0
            maxZoomLevel = 19.0
            isTilesScaledToDpi = true
            // dark theme: the map in dimmed, inverted greys (plain inversion turns parks purple)
            if (Ui.dark) overlayManager.tilesOverlay.setColorFilter(android.graphics.ColorMatrixColorFilter(floatArrayOf(
                -0.25f, -0.5f, -0.1f, 0f, 220f,
                -0.25f, -0.5f, -0.1f, 0f, 222f,
                -0.25f, -0.5f, -0.1f, 0f, 228f,
                0f, 0f, 0f, 1f, 0f,
            )))
            controller.setZoom(15.5)
            controller.setCenter(GeoPoint(3.1205, 101.6555))
            contentDescription = "Map of the UM shuttle and Rapid KL stops"
        }
        keepTouches(view)
        view.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> if (pendingFit != null) view.post { applyFit() } }
    }

    /** Told when a finger drags the map (a trip's "follow me" stops following then). */
    var onDrag: (() -> Unit)? = null

    /** Inside a scroll view: while a finger is on the map, the map pans and the page does not scroll. */
    @SuppressLint("ClickableViewAccessibility")
    private fun keepTouches(v: MapView) {
        v.setOnTouchListener { m, e ->
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> m.parent?.requestDisallowInterceptTouchEvent(true)
                MotionEvent.ACTION_MOVE -> { m.parent?.requestDisallowInterceptTouchEvent(true); onDrag?.invoke() }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> m.parent?.requestDisallowInterceptTouchEvent(false)
            }
            false
        }
    }

    private fun pt(p: ShuttleModel.Place): GeoPoint? = if (p.lat != null && p.lng != null) GeoPoint(p.lat, p.lng) else null

    /** Each kind of mark is drawn once and shared by its markers (colours are part of the key). */
    private val icons = HashMap<String, BitmapDrawable>()

    private fun dotIcon(fill: Int, ring: Int, sizeDp: Int): BitmapDrawable = icons.getOrPut("d$fill,$ring,$sizeDp") {
        val px = ctx.dp(sizeDp)
        val bmp = Bitmap.createBitmap(px, px, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        paint.color = ring
        c.drawCircle(px / 2f, px / 2f, px / 2f, paint)
        paint.color = fill
        c.drawCircle(px / 2f, px / 2f, px / 2f - ctx.dp(2), paint)
        BitmapDrawable(ctx.resources, bmp)
    }

    /** A Rapid KL stop: a small rounded square (R6), [fill] inside a white edge. */
    private fun squareIcon(fill: Int, sizeDp: Int): BitmapDrawable = icons.getOrPut("s$fill,$sizeDp") {
        val px = ctx.dp(sizeDp)
        val bmp = Bitmap.createBitmap(px, px, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        val r = px * 0.22f
        paint.color = 0xFFFFFFFF.toInt()
        c.drawRoundRect(0f, 0f, px.toFloat(), px.toFloat(), r, r, paint)
        paint.color = fill
        val e = ctx.dp(2).toFloat()
        c.drawRoundRect(e, e, px - e, px - e, r * 0.7f, r * 0.7f, paint)
        BitmapDrawable(ctx.resources, bmp)
    }

    /** An LRT / MRT station: the train sign on a violet badge (R6). */
    private fun railIcon(sizeDp: Int): BitmapDrawable = icons.getOrPut("r$sizeDp") {
        val px = ctx.dp(sizeDp)
        val bmp = Bitmap.createBitmap(px, px, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        paint.color = 0xFFFFFFFF.toInt()
        c.drawRoundRect(0f, 0f, px.toFloat(), px.toFloat(), px * 0.3f, px * 0.3f, paint)
        paint.color = RAIL
        val e = ctx.dp(2).toFloat()
        c.drawRoundRect(e, e, px - e, px - e, px * 0.25f, px * 0.25f, paint)
        ctx.getDrawable(R.drawable.ic_train)?.mutate()?.let { t ->
            val m = (px * 0.2f).toInt(); t.setBounds(m, m, px - m, px - m); t.setTint(0xFFFFFFFF.toInt()); t.draw(c)
        }
        BitmapDrawable(ctx.resources, bmp)
    }

    private fun line(points: List<GeoPoint>, color: Int, widthDp: Int, dashed: Boolean): Polyline = Polyline(view).apply {
        setPoints(points)
        outlinePaint.color = color
        outlinePaint.strokeWidth = ctx.dp(widthDp).toFloat()
        outlinePaint.strokeCap = Paint.Cap.ROUND
        if (dashed) outlinePaint.pathEffect = DashPathEffect(floatArrayOf(ctx.dp(6).toFloat(), ctx.dp(6).toFloat()), 0f)
        infoWindow = null
    }

    /** The stops a ride passes, in order (a frequent loop's ride can run past the first stop into the next lap). */
    private fun rideStops(r: ShuttleModel.Ride): List<String> {
        val s = r.route.stops
        return if (r.toIdx > r.fromIdx) s.subList(r.fromIdx, r.toIdx + 1) else s.subList(r.fromIdx, s.size) + s.subList(1, r.toIdx + 1)
    }

    /** Segment indices a ride covers (segment i = stops[i] → stops[i+1]); a frequent loop's ride can go past the start. */
    private fun rideSegments(r: ShuttleModel.Ride): List<Int> {
        val n = r.route.stops.size
        return if (r.toIdx > r.fromIdx) (r.fromIdx until r.toIdx).toList() else (r.fromIdx until n - 1).toList() + (0 until r.toIdx).toList()
    }

    /**
     * The lines along the road (or track) for [segs] of [route]. A segment with no path is left out and breaks the line,
     * as does a path that starts more than [JOIN_M] from where the last one ended: nothing is ever drawn straight across.
     */
    private fun roadLines(route: ShuttleModel.Route, segs: List<Int>): List<List<GeoPoint>> {
        val out = ArrayList<ArrayList<GeoPoint>>()
        var joined = false
        for (i in segs) {
            val road = route.shape.getOrNull(i).orEmpty()
            if (road.size >= 2) {
                if (!joined || out.last().last().distanceToAsDouble(GeoPoint(road[0].first, road[0].second)) > JOIN_M) out.add(ArrayList())
                road.forEach { out.last().add(GeoPoint(it.first, it.second)) }
            }
            joined = road.size >= 2
        }
        return out
    }

    /**
     * Draw [route] (its whole line), or [journey] when one is chosen. [from]/[to] get bigger dots.
     * The camera moves to fit only when what is drawn changed.
     */
    fun show(d: ShuttleModel.Data, route: ShuttleModel.Route?, journey: ShuttleModel.Journey?,
             from: ShuttleModel.Place?, to: ShuttleModel.Place?) {
        val key = (journey?.key ?: "r:${route?.id}") + "|${from?.id}|${to?.id}"
        val moved = key != shownKey
        shownKey = key
        last = { show(d, route, journey, from, to) }
        // everything the drawing is made from: the same again leaves the map as it is
        val content = listOf(
            d, route, WalkRouter.loaded() != null,
            journey?.legs?.map { leg -> when (leg) {
                is ShuttleModel.Leg.Bus -> listOf(leg.ride.route, leg.ride.fromIdx, leg.ride.toIdx)
                is ShuttleModel.Leg.Walk -> listOf(leg.from.id, pt(leg.from), leg.to.id, pt(leg.to))
            } },
            from?.id, from?.name, from?.let(::pt), to?.id, to?.name, to?.let(::pt),
        )
        if (content == drawn) return
        drawn = content
        view.overlays.clear()
        val fit = ArrayList<GeoPoint>()

        if (journey != null) {
            for (leg in journey.legs) when (leg) {
                is ShuttleModel.Leg.Bus -> {
                    for (pts in roadLines(leg.ride.route, rideSegments(leg.ride))) {
                        view.overlays.add(line(pts, leg.ride.route.color, 5, false))
                        fit.addAll(pts)
                    }
                    // the stops too, so a ride with a stretch left out is still all in view
                    rideStops(leg.ride).forEach { id -> d.places[id]?.let(::pt)?.let(fit::add) }
                }
                is ShuttleModel.Leg.Walk -> {
                    val a = pt(leg.from); val b = pt(leg.to)
                    if (a != null && b != null) {
                        // the footpaths when the walking map has been read (WalkRouter), else a straight dashed line
                        val path = walkPath(a, b)
                        view.overlays.add(line(path ?: listOf(a, b), Ui.DIM, 3, true)); fit.add(a); fit.add(b)
                    }
                }
            }
        } else if (route != null) {
            for (pts in roadLines(route, (0 until route.stops.size - 1).toList())) {
                view.overlays.add(line(pts, route.color, 4, false))
                fit.addAll(pts)
            }
            route.stops.forEach { id -> d.places[id]?.let(::pt)?.let(fit::add) }
        }

        // every place with coordinates: stops as dots, buildings as squares-ish (smaller, outlined)
        val onRoute = HashSet<String>()
        journey?.buses?.forEach { onRoute.addAll(rideStops(it.ride)) }
        if (journey == null) route?.stops?.let { onRoute.addAll(it) }
        for (p in d.places.values) {
            val g = pt(p) ?: continue
            val chosen = p.id == from?.id || p.id == to?.id
            val icon = when {
                chosen -> dotIcon(if (p.id == from?.id) Ui.GREEN else Ui.RED, 0xFFFFFFFF.toInt(), 18)
                p.isRail -> railIcon(20)
                !p.isStop -> dotIcon(0xFFFFFFFF.toInt(), Ui.ORANGE, 12)
                // Rapid KL stops are green squares, UM shuttle stops round dots (R6)
                p.isRapid -> squareIcon(if (p.id in onRoute) RAPID else 0xFF7FA98A.toInt(), if (p.id in onRoute) 12 else 10)
                p.id in onRoute -> dotIcon(0xFFFFFFFF.toInt(), Ui.CYAN, 12)
                else -> dotIcon(0xFFFFFFFF.toInt(), 0xFF8A8F98.toInt(), 10)
            }
            view.overlays.add(Marker(view).apply {
                position = g
                setAnchor(Marker.ANCHOR_CENTER, Marker.ANCHOR_CENTER)
                setIcon(icon)
                title = p.name
                infoWindow = null
                setOnMarkerClickListener { _, _ -> onPlace(p); true }
            })
            if (chosen) fit.add(g)
        }
        // your location (not one of the places): a blue dot
        for (p in listOfNotNull(from, to)) {
            if (p.id in d.places) continue
            val g = pt(p) ?: continue
            view.overlays.add(Marker(view).apply {
                position = g
                setAnchor(Marker.ANCHOR_CENTER, Marker.ANCHOR_CENTER)
                setIcon(dotIcon(0xFF4285F4.toInt(), 0xFFFFFFFF.toInt(), 20))
                title = p.name
                infoWindow = null
                setOnMarkerClickListener { _, _ -> true }
            })
            fit.add(g)
        }
        // names beside the dots: from/to first, then stops on the line, faculties, the rest (any that would overlap are left out)
        val ranked = d.places.values.filter { pt(it) != null }.sortedBy { p ->
            when { p.id == from?.id || p.id == to?.id -> 0; p.id in onRoute -> 1; p.isRail -> 1; !p.isStop -> 2; else -> 3 }
        }
        view.overlays.add(LabelOverlay(ranked.map { Triple(pt(it)!!, label(it), it.id == from?.id || it.id == to?.id) }))
        view.overlays.add(CopyrightOverlay(ctx).apply { setTextColor(Ui.DIM) })
        view.invalidate()

        if (moved && fit.isNotEmpty()) { pendingFit = fit; applyFit() }
    }

    /** Shows [points] (and what lies between) instead of what [show] chose: a trip's current step. */
    fun fitTo(points: List<GeoPoint>) {
        if (points.isEmpty()) return
        pendingFit = points; applyFit()
    }

    /** Live buses on top of what [show] drew (a started trip): the route's colour, its number, a white edge. */
    fun addBuses(buses: List<Triple<GeoPoint, String, Int>>) {
        view.overlays.removeAll { it is Marker && it.id == "live" }
        for ((g, label, color) in buses) view.overlays.add(Marker(view).apply {
            id = "live"
            position = g
            setAnchor(Marker.ANCHOR_CENTER, Marker.ANCHOR_CENTER)
            setIcon(busIcon(label, color))
            title = "$label, live"
            infoWindow = null
            setOnMarkerClickListener { _, _ -> true }
        })
        view.invalidate()
    }

    /** Where you are (a started trip): a blue dot in a faint circle as wide as the fix is unsure; on top of the rest. */
    fun setMe(g: GeoPoint?, accM: Float) {
        view.overlays.removeAll { (it is Marker && it.id == "me") || (it is org.osmdroid.views.overlay.Polygon && it.id == "me") }
        if (g != null) {
            view.overlays.add(org.osmdroid.views.overlay.Polygon(view).apply {
                id = "me"
                points = org.osmdroid.views.overlay.Polygon.pointsAsCircle(g, accM.coerceIn(8f, 150f).toDouble())
                fillPaint.color = 0x334285F4; outlinePaint.color = 0x664285F4; outlinePaint.strokeWidth = ctx.dp(1).toFloat()
                infoWindow = null
                setOnClickListener { _, _, _ -> false }
            })
            view.overlays.add(Marker(view).apply {
                id = "me"
                position = g
                setAnchor(Marker.ANCHOR_CENTER, Marker.ANCHOR_CENTER)
                setIcon(dotIcon(0xFF4285F4.toInt(), 0xFFFFFFFF.toInt(), 20))
                title = "You"
                infoWindow = null
                setOnMarkerClickListener { _, _ -> true }
            })
        }
        view.invalidate()
    }

    /** Draws what [show] drew last again (the walking paths have been read since), where the map is now. */
    private var last: (() -> Unit)? = null
    fun redraw() { last?.invoke() }

    /** Walks already worked out, by their two ends. */
    private val walks = HashMap<String, List<GeoPoint>?>()

    private fun walkPath(a: GeoPoint, b: GeoPoint): List<GeoPoint>? {
        val g = WalkRouter.loaded() ?: return null
        if (!g.covers(a.latitude, a.longitude) || !g.covers(b.latitude, b.longitude)) return null
        return walks.getOrPut("${a.latitude},${a.longitude}>${b.latitude},${b.longitude}") {
            WalkRouter.route(g, a.latitude, a.longitude, b.latitude, b.longitude)?.let { r -> r.lat.indices.map { GeoPoint(r.lat[it], r.lng[it]) } }
        }
    }

    /** "Walk me there": the way to walk (blue), and where it ends (a red dot); null clears it. */
    fun setWalk(points: List<GeoPoint>?, end: GeoPoint?) {
        view.overlays.removeAll { (it is Polyline && it.id == "walk") || (it is Marker && it.id == "walkEnd") }
        // under the dots: before the first marker
        val at = view.overlays.indexOfFirst { it is Marker }.let { if (it < 0) view.overlays.size else it }
        if (points != null && points.size >= 2) view.overlays.add(at, line(points, 0xFF1A73E8.toInt(), 6, false).apply { id = "walk" })
        if (end != null) view.overlays.add(Marker(view).apply {
            id = "walkEnd"; position = end
            setAnchor(Marker.ANCHOR_CENTER, Marker.ANCHOR_CENTER)
            setIcon(dotIcon(Ui.RED, 0xFFFFFFFF.toInt(), 18))
            infoWindow = null
            setOnMarkerClickListener { _, _ -> true }
        })
        view.invalidate()
    }

    /** Keeps [g] in the middle of the map (zoomed in to street level the first time). */
    fun centreOn(g: GeoPoint) {
        if (view.zoomLevelDouble < 16.0) view.controller.setZoom(17.0)
        view.controller.animateTo(g)
    }

    /** A bus: a rounded badge with its route number. */
    private fun busIcon(label: String, color: Int): BitmapDrawable {
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize = ctx.dp(12).toFloat(); typeface = android.graphics.Typeface.DEFAULT_BOLD }
        val w = (paint.measureText(label) + ctx.dp(22)).toInt(); val h = ctx.dp(22)
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        paint.color = 0xFFFFFFFF.toInt(); c.drawRoundRect(0f, 0f, w.toFloat(), h.toFloat(), h / 2f, h / 2f, paint)
        paint.color = color; val e = ctx.dp(2).toFloat(); c.drawRoundRect(e, e, w - e, h - e, h / 2f - e, h / 2f - e, paint)
        ctx.getDrawable(R.drawable.lk_bus)?.mutate()?.let { ic -> val s = ctx.dp(12); val t = (h - s) / 2; ic.setBounds(ctx.dp(5), t, ctx.dp(5) + s, t + s); ic.setTint(0xFFFFFFFF.toInt()); ic.draw(c) }
        paint.color = 0xFFFFFFFF.toInt()
        c.drawText(label, ctx.dp(19).toFloat(), h / 2f - (paint.descent() + paint.ascent()) / 2, paint)
        return BitmapDrawable(ctx.resources, bmp)
    }

    /**
     * A short map name: the abbreviation in brackets (API, FSKTM), "Engineering" for "Faculty of Engineering",
     * "Za'ba (KK7)" for a college, Rapid KL stops without their KL code.
     */
    private fun label(p: ShuttleModel.Place): String {
        val paren = PAREN.find(p.name)
        val base = paren?.let { p.name.substring(0, it.range.first) } ?: p.name
        val inner = paren?.groupValues?.get(1).orEmpty()
        val kk = p.aka.filter { KK.matches(it) }
        val s = when {
            // a Rapid KL stop's code (KL1109, PJ251, SA14) is dropped: its name is what people know
            inner.matches(STOP_CODE) -> base
            inner.isNotEmpty() && inner == inner.uppercase() -> inner
            base.startsWith("Faculty of ") -> base.removePrefix("Faculty of ") + if (inner.isNotEmpty()) " ($inner)" else ""
            base.endsWith(" RC") && kk.isNotEmpty() -> base.removeSuffix(" RC") + " (" + kk.joinToString("/") + ")"
            else -> p.name
        }
        return if (s.length > 26) s.take(25).trimEnd() + "…" else s
    }

    /** Draws the names; a name that would cover a dot or an earlier name is skipped, so zooming in shows more. */
    private inner class LabelOverlay(private val items: List<Triple<GeoPoint, String, Boolean>>) : org.osmdroid.views.overlay.Overlay() {
        private val text = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            textSize = ctx.dp(12).toFloat() * Ui.fontScale
            color = if (Ui.dark) 0xFFE8EAED.toInt() else 0xFF202124.toInt()
        }
        private val halo = Paint(text).apply {
            style = Paint.Style.STROKE
            strokeWidth = ctx.dp(3).toFloat()
            strokeJoin = Paint.Join.ROUND
            color = if (Ui.dark) 0xE0202124.toInt() else 0xE0FFFFFF.toInt()
        }
        private val bold = android.graphics.Typeface.DEFAULT_BOLD

        // kept from frame to frame: each name is measured once, and panning makes next to no objects
        private val widths = FloatArray(items.size) { -1f }
        private val xs = IntArray(items.size)
        private val ys = IntArray(items.size)
        private val point = android.graphics.Point()
        private val right = android.graphics.RectF()
        private val left = android.graphics.RectF()
        /** Boxes a name must not cover: the dots near the screen ([owner] = the item), then the names drawn (-1). */
        private val taken = ArrayList<android.graphics.RectF>()
        private val owner = IntArray(items.size * 2)

        private fun free(b: android.graphics.RectF, i: Int, width: Int): Boolean {
            if (b.left < 0 || b.right > width) return false
            for (k in 0 until taken.size) if (owner[k] != i && android.graphics.RectF.intersects(taken[k], b)) return false
            return true
        }

        override fun draw(c: Canvas, mv: MapView, shadow: Boolean) {
            if (shadow) return
            val proj = mv.projection
            val r = ctx.dp(6).toFloat()
            val gap = ctx.dp(9).toFloat()
            val h = text.textSize
            taken.clear()
            for (i in items.indices) {
                proj.toPixels(items[i].first, point)
                val x = point.x; val y = point.y
                xs[i] = x; ys[i] = y
                // only these dots can be under a name: a name lies across the screen, beside a dot at most 50 px above or below it
                if (x + r >= 0 && x - r <= mv.width && y + r >= -50 - h / 2 && y - r <= mv.height + 50 + h / 2) {
                    owner[taken.size] = i
                    taken.add(android.graphics.RectF(x - r, y - r, x + r, y + r))
                }
            }
            for (i in items.indices) {
                val x = xs[i]; val y = ys[i]
                if (x < -200 || y < -50 || x > mv.width + 50 || y > mv.height + 50) continue
                val name = items[i].second
                val main = items[i].third
                text.typeface = if (main) bold else android.graphics.Typeface.DEFAULT
                halo.typeface = text.typeface
                if (widths[i] < 0) widths[i] = text.measureText(name)
                val w = widths[i]
                // right of the dot, else left of it
                right.set(x + gap, y - h / 2, x + gap + w, y + h / 2)
                left.set(x - gap - w, y - h / 2, x - gap, y + h / 2)
                val box = if (free(right, i, mv.width)) right else if (free(left, i, mv.width)) left else if (main) right else continue
                owner[taken.size] = -1
                taken.add(android.graphics.RectF(box))
                val base = box.centerY() - (text.descent() + text.ascent()) / 2
                c.drawText(name, box.left, base, halo)
                c.drawText(name, box.left, base, text)
            }
        }
    }

    /** Points to fit the camera to once the map has a size (it has none right after moving between tabs). */
    private var pendingFit: List<GeoPoint>? = null

    private fun applyFit() {
        val fit = pendingFit ?: return
        if (view.width == 0 || view.height == 0) return   // the layout listener tries again
        pendingFit = null
        if (fit.size == 1) { view.controller.setZoom(17.0); view.controller.setCenter(fit[0]) }
        else view.zoomToBoundingBox(BoundingBox.fromGeoPoints(fit).increaseByScale(1.3f), false, ctx.dp(24))
    }

    fun onResume() = view.onResume()
    fun onPause() = view.onPause()
    fun onDestroy() = view.onDetach()
}
