package my.spectrum.notify

import android.app.Application
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.osmdroid.util.GeoPoint
import org.osmdroid.views.overlay.Polyline
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** A route's line on the map runs along its road (or track) paths only: never straight from stop to stop. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class ShuttleLineTest {
    private fun drawn(d: ShuttleModel.Data, route: ShuttleModel.Route?, journey: ShuttleModel.Journey?): List<List<Pair<Double, Double>>> {
        val map = ShuttleMap(RuntimeEnvironment.getApplication()) { }
        map.show(d, route, journey, null, null)
        return map.view.overlays.filterIsInstance<Polyline>().map { l -> l.actualPoints.map { it.latitude to it.longitude } }
    }

    private fun ride(r: ShuttleModel.Route) =
        ShuttleModel.Journey(listOf(ShuttleModel.Leg.Bus(ShuttleModel.Ride(r, 0, r.stops.size - 1, 0, 10))))

    // A-B has a road, B-X-C goes through a stop with no coordinates, C-D has both stops but no road, D-E has a road,
    // and E-F's road starts about 150 m from where D-E's ended
    private val gaps = ShuttleModel.parse("""{
        "places": [
            {"id": "A", "stop": true, "lat": 3.10, "lng": 101.60}, {"id": "B", "stop": true, "lat": 3.11, "lng": 101.61},
            {"id": "X", "stop": true},
            {"id": "C", "stop": true, "lat": 3.12, "lng": 101.62}, {"id": "D", "stop": true, "lat": 3.13, "lng": 101.63},
            {"id": "E", "stop": true, "lat": 3.14, "lng": 101.64}, {"id": "F", "stop": true, "lat": 3.15, "lng": 101.65}],
        "routes": [{"id": "Z", "stops": ["A", "B", "X", "C", "D", "E", "F"], "offsets": [0, 1, 2, 3, 4, 5, 6],
            "shape": [[[3.10, 101.60], [3.105, 101.601], [3.11, 101.61]], [], [], [],
                      [[3.13, 101.63], [3.135, 101.631], [3.14, 101.64]], [[3.141, 101.641], [3.15, 101.65]]]}]
    }""")
    private val roads = gaps.routes[0].shape.filter { it.isNotEmpty() }

    @Test fun aWholeRouteIsNotDrawnAcrossAStretchWithNoRoad() = assertEquals(roads, drawn(gaps, gaps.routes[0], null))

    @Test fun aChosenJourneyIsNotDrawnAcrossAStretchWithNoRoad() = assertEquals(roads, drawn(gaps, null, ride(gaps.routes[0])))

    private fun appData() = ShuttleModel.parse(listOf("src/main/assets/bus.json", "app/src/main/assets/bus.json").map { java.io.File(it) }.first { it.exists() }.readText())

    /** Left off the map on purpose: SKIP_SEGMENTS in tools/route_shapes.py. */
    private val skipped = setOf(Triple("C", "ANGK", "PP"))

    @Test fun routeCIsDrawnInTwoLinesEitherSideOfAngkToPp() {
        val d = appData()
        val c = d.routes.first { it.id == "C" }
        val gap = c.stops.indexOf("ANGK")
        assertEquals("PP", c.stops[gap + 1])
        assertTrue(c.shape[gap].isEmpty())
        fun split(from: Int, to: Int) = listOf(c.shape.subList(from, gap).flatten(), c.shape.subList(gap + 1, to).flatten())
        assertEquals(split(0, c.stops.size - 1), drawn(d, c, null))
        assertEquals(split(0, c.stops.size - 1), drawn(d, null, ride(c)))
        val across = ShuttleModel.Journey(listOf(ShuttleModel.Leg.Bus(ShuttleModel.Ride(c, gap - 1, gap + 2, 0, 10))))
        assertEquals(split(gap - 1, gap + 2), drawn(d, null, across))
    }

    @Test fun everyRouteInTheAppFollowsItsPathsAllTheWay() {
        val d = appData()
        assertTrue(d.routes.any { it.isUm } && d.routes.any { it.operator == "rapid" } && d.routes.any { it.isRail })
        for (r in d.routes) {
            for (i in 0 until r.stops.size - 1)
                assertTrue("${r.id} ${r.stops[i]} to ${r.stops[i + 1]}",
                    r.shape.getOrNull(i).orEmpty().size >= 2 || Triple(r.id, r.stops[i], r.stops[i + 1]) in skipped)
            // only the paths' own points, and the one jump allowed between two points is the path's own or a short join
            val steps = r.shape.flatMap { it.zipWithNext() }.toSet()
            for (lines in listOf(drawn(d, r, null), drawn(d, null, ride(r)))) {
                assertEquals(r.id, r.shape.flatten(), lines.flatten())
                for (step in lines.flatMap { it.zipWithNext() }) assertTrue("${r.id} $step", step in steps ||
                    GeoPoint(step.first.first, step.first.second).distanceToAsDouble(GeoPoint(step.second.first, step.second.second)) <= 40.0)
            }
            if (r.id == "D") {
                assertEquals(1, drawn(d, r, null).size)
                // every stretch of D bends except International House to Rapid Stop 1: two points is a ruled line
                r.shape.forEachIndexed { i, s -> assertTrue("D ${r.stops[i]} to ${r.stops[i + 1]} is a straight line",
                    s.size > 2 || r.stops[i] == "IH") }
            }
        }
    }
}
