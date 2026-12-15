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
