package my.spectrum.notify

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

/** R5 / R6: Rapid KL routes near UM in both directions, LRT / MRT stations, and planning that stays quick. */
class ShuttleRapidTest {
    private val d = ShuttleModel.parse(listOf("src/main/assets/bus.json", "app/src/main/assets/bus.json").map { java.io.File(it) }.first { it.exists() }.readText())
    private val weekday = LocalDate.of(2026, 12, 14)   // a Monday

    @Test fun routesNearCampusInBothDirections() {
        val rapid = d.routes.filter { it.operator == "rapid" }
        for (id in listOf("T789", "750", "751", "770", "772", "780", "PJ01", "PJ02", "T786", "T790")) assertTrue(id, rapid.any { it.id == id })
        // a two-way route: one Route per direction, each saying where it goes
        val r750 = rapid.filter { it.id == "750" }
        assertEquals(2, r750.size)
        assertTrue(r750.any { it.towards == "Hab Pasar Seni" })
        // a loop is one Route with no "towards"
        assertEquals("", rapid.single { it.id == "T789" }.towards)
        assertTrue(rapid.all { it.bands.isNotEmpty() })
    }

    @Test fun stopsAndStationsHaveTheirKind() {
        val lrt = d.places.values.single { it.name == "LRT Universiti" }
        assertTrue(lrt.isRail); assertEquals("Kelana Jaya line", lrt.line); assertTrue(!lrt.isStop)
        assertTrue(d.places.values.any { it.name == "MRT Phileo Damansara" && it.isRail })
        assertTrue(d.places.getValue("R1109").isRapid)
        assertTrue(d.places.getValue("UMC").isUmStop)
        // PASUM is both a UM shuttle and a Rapid KL stop: it keeps its UM name
        assertTrue(d.places.getValue("CFS").isStop)
    }

    @Test fun planningWithEveryRouteStaysQuick() {
        val from = d.places.getValue("UMC")
        val lrt = d.places.values.single { it.name == "LRT Universiti" }
        val t0 = System.nanoTime()
        val js = ShuttleModel.journeys(d, from, lrt, weekday, 8 * 60, false)
        val ms = (System.nanoTime() - t0) / 1_000_000
        println("UMC -> LRT Universiti: ${js.size} options in $ms ms; rides/day ${ShuttleModel.allRides(d, weekday).size}")
        assertTrue(js.isNotEmpty())
        // a desktop JVM; a phone is several times slower, so keep a wide margin under a second
        assertTrue("took $ms ms", ms < 600)
        // the next plan the same day reuses the day's rides
        val t1 = System.nanoTime()
        ShuttleModel.journeys(d, d.places.getValue("KK13"), lrt, weekday, 9 * 60, false)
        val ms2 = (System.nanoTime() - t1) / 1_000_000
        println("again: $ms2 ms")
        assertTrue("again took $ms2 ms", ms2 < ms || ms2 < 60)
    }
}
