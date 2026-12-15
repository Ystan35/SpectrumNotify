package my.spectrum.notify

import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Walking ways around UM from the bundled OpenStreetMap paths: routes that exist, are sensible, and say where to turn. */
class WalkRouterTest {
    private fun asset(name: String) = listOf("src/main/assets/$name", "app/src/main/assets/$name").map { java.io.File(it) }.first { it.exists() }
    private val g = WalkRouter.parse(asset("walk.json").readText())
    private val d = ShuttleModel.parse(asset("bus.json").readText())

    private fun walk(a: String, b: String): WalkRouter.Route {
        val p = d.places.getValue(a); val q = d.places.getValue(b)
        val r = WalkRouter.route(g, p.lat!!, p.lng!!, q.lat!!, q.lng!!, q.name)
        assertNotNull("$a → $b", r)
        val straight = WalkRouter.meters(p.lat!!, p.lng!!, q.lat!!, q.lng!!)
        println("$a → $b: ${r!!.meters.toInt()} m (straight ${straight.toInt()} m), ${r.minutes} min")
        r.steps.forEach { println("   ${it.atM.toInt()} m  ${it.text}") }
        // a real path: longer than the straight line, but not absurdly
        assertTrue("${r.meters} vs $straight", r.meters >= straight * 0.98 && r.meters <= straight * 2.6 + 150)
        assertTrue(r.steps.first().text.startsWith("Head "))
        assertTrue(r.steps.last().text.startsWith("You're"))
        return r
    }

    @Test fun walksAroundCampus() {
        walk("KK13", "UMC")
        walk("UMC", "SKJ19")
        walk("FSKTM", "UMC")
    }

    @Test fun quick() {
        val p = d.places.getValue("KK13"); val q = d.places.getValue("SKJ19")
        WalkRouter.route(g, p.lat!!, p.lng!!, q.lat!!, q.lng!!)
        val t = System.nanoTime()
        repeat(5) { WalkRouter.route(g, p.lat!!, p.lng!!, q.lat!!, q.lng!!) }
        val ms = (System.nanoTime() - t) / 5_000_000
        println("route: $ms ms")
        assertTrue("$ms ms", ms < 1500)
    }

    @Test fun outsideTheAreaNoRoute() {
        // Putrajaya: far outside the paths
        assertNull(WalkRouter.route(g, 2.93, 101.69, 3.12, 101.65))
        assertTrue(g.covers(3.12, 101.655))
    }
}

/** The planner's walks along the footpaths: KK13's way out is to the north, so its nearest stop is further than it looks. */
class PlannerFootpathTest {
    private fun asset(name: String) = listOf("src/main/assets/$name", "app/src/main/assets/$name").map { java.io.File(it) }.first { it.exists() }

    @org.junit.Test fun walksFollowThePaths() {
        val d = ShuttleModel.parse(asset("bus.json").readText())
        val g = WalkRouter.parse(asset("walk.json").readText())
        val from = d.places.getValue("KK13"); val stop = d.places.getValue("R271")
        val before = ShuttleModel.walkEstimate(from, stop)!!
        ShuttleModel.clearPaths()
        ShuttleModel.paths = { a, b -> WalkRouter.route(g, a.lat!!, a.lng!!, b.lat!!, b.lng!!)?.meters?.let { Math.round(it).toInt() } }
        try {
            val after = ShuttleModel.walkEstimate(from, stop)!!
            println("KK13 → PJ271: estimate ${before.first} m ${before.second} min, footpaths ${after.first} m ${after.second} min")
            org.junit.Assert.assertTrue("${after.first}", after.first in 540..640)
            org.junit.Assert.assertTrue(after.second > before.second)
            // planning stays quick with the paths (first time: the walks are worked out; again: remembered)
            val day = java.time.LocalDate.of(2026, 12, 14)
            val to = d.places.getValue("SKJ31")
            val t0 = System.nanoTime()
            val j = ShuttleModel.journeys(d, from, to, day, 8 * 60, false)
            val first = (System.nanoTime() - t0) / 1_000_000
            val t1 = System.nanoTime()
            ShuttleModel.journeys(d, from, to, day, 8 * 60, false)
            val again = (System.nanoTime() - t1) / 1_000_000
            println("plan with footpaths: first $first ms, again $again ms, ${j.size} ways")
            org.junit.Assert.assertTrue(j.isNotEmpty())
            org.junit.Assert.assertTrue("$first ms", first < 6000)
            // the first walk of each way is the real one
            val w = j.first { !it.walkOnly }.legs.first() as? ShuttleModel.Leg.Walk
            if (w != null) println("first walk: ${w.meters} m to ${w.to.name}, ${w.end - w.start} min")
        } finally { ShuttleModel.paths = null; ShuttleModel.clearPaths() }
    }
}
