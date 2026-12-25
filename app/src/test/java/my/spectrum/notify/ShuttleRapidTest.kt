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
        // every Rapid KL route has times: "every N minutes" bands, or a timetable (the MRT feeders)
        assertTrue(rapid.all { it.bands.isNotEmpty() || it.schedule.starts.isNotEmpty() })
    }

    @Test fun stopsAndStationsHaveTheirKind() {
        val lrt = d.places.values.single { it.name == "LRT Universiti" }
        // a station is a stop of the train lines (R6 + trains): plans can change between bus and train there
        assertTrue(lrt.isRail); assertEquals("Kelana Jaya line", lrt.line); assertTrue(lrt.isStop)
        assertEquals("LRT USJ 7", d.places.getValue("SKJ31").name)
        assertTrue(d.places.values.any { it.name == "MRT Phileo Damansara" && it.isRail })
        assertTrue(d.places.getValue("R1102").isRapid)
        assertTrue(d.places.getValue("UMC").isUmStop)
        // PASUM is both a UM shuttle and a Rapid KL stop: it keeps its UM name
        assertTrue(d.places.getValue("CFS").isStop)
    }

    // one stop, one place: Rapid KL's "Perpustakaan UM (KL1109)" is UM Central, found by either name
    @Test fun aRapidStopAtAUmStopIsTheSamePlace() {
        val umc = d.places.getValue("UMC")
        assertEquals("Perpustakaan UM (KL1109)", umc.rapidName)
        assertTrue(placeMatches(umc, listOf("perpustakaan")) && placeMatches(umc, listOf("kl1109")))
        assertTrue("R1109" !in d.places)
        assertEquals("UMC", d.resolve("R1109"))
        // T789 now stops at UM Central itself, so no "walk 1 min from UM Central to Perpustakaan UM" step
        assertTrue("UMC" in d.routes.single { it.id == "T789" }.stops)
        val js = ShuttleModel.journeys(d, d.places.getValue("KK13"), d.places.values.single { it.name == "LRT Universiti" }, weekday, 8 * 60, false)
        assertTrue(js.none { j -> j.legs.any { it is ShuttleModel.Leg.Walk && it.from.id == "UMC" && it.to.id != j.legs.last().let { l -> (l as? ShuttleModel.Leg.Walk)?.to?.id } } })
        for (other in listOf("TAR" to "R1103", "FENG" to "R1104", "BSOUTH" to "R1438")) assertEquals(other.first, d.resolve(other.second))
    }

    @Test fun planningWithEveryRouteStaysQuick() {
        val from = d.places.getValue("UMC")
        val lrt = d.places.values.single { it.name == "LRT Universiti" }
        val t0 = System.nanoTime()
        val js = ShuttleModel.journeys(d, from, lrt, weekday, 8 * 60, false)
        val ms = (System.nanoTime() - t0) / 1_000_000
        println("UMC -> LRT Universiti: ${js.size} options in $ms ms; rides from UMC ${ShuttleModel.ridesFrom(d, weekday, "UMC").size}")
        assertTrue(js.isNotEmpty())
        // a wide bound (CI machines vary a lot): it catches a planner gone slow, not a busy machine
        assertTrue("took $ms ms", ms < 3000)
        // the next plan the same day reuses the day's rides (the same list, not built again)
        assertTrue(ShuttleModel.ridesFrom(d, weekday, "UMC") === ShuttleModel.ridesFrom(d, weekday, "UMC"))
        val t1 = System.nanoTime()
        ShuttleModel.journeys(d, d.places.getValue("KK13"), lrt, weekday, 9 * 60, false)
        println("again: ${(System.nanoTime() - t1) / 1_000_000} ms")
    }

    // two changes when one is not enough: TAZ (KK8) to Midvalley North Court, where T790 ends (it said no bus went there)
    @Test fun twoChangesWhenOneIsNotEnough() {
        val mv = d.places.values.single { it.name.startsWith("Midvalley North Court") }
        val t0 = System.nanoTime()
        val js = ShuttleModel.journeys(d, d.places.getValue("TAZ"), mv, LocalDate.of(2026, 12, 11), 10 * 60, false)
        val ms = (System.nanoTime() - t0) / 1_000_000
        println("TAZ -> Midvalley: ${js.size} options in $ms ms")
        // T815 (the MRT feeder through campus) then 751: one change now; before T815 it took two
        assertTrue(js.any { j -> !j.walkOnly && j.buses.any { it.ride.route.operator == "rapid" } })
        assertTrue("took $ms ms", ms < 3000)   // wide: CI machines vary
        // a trip one change covers still uses one (KK13 to LRT Universiti)
        val easy = ShuttleModel.journeys(d, d.places.getValue("KK13"), d.places.values.single { it.name == "LRT Universiti" }, weekday, 8 * 60, false)
        assertTrue(easy.filter { !it.walkOnly }.all { it.buses.size <= 2 })
    }

    // USJ 7 by train, as a student goes: bus to LRT Universiti, then the Kelana Jaya line towards Putra Heights
    @Test fun farAlongARouteStillPlans() {
        val usj7 = ShuttleModel.Place("@pt:usj7", "USJ7", false, "", "3.055,101.592", 3.0550, 101.5920)
        val js = ShuttleModel.journeys(d, d.places.getValue("TAZ"), usj7, weekday, 8 * 60, false)
        println("TAZ -> USJ7: " + js.joinToString(" || ") { j -> ShuttleModel.fmt(j.depart) + "-" + ShuttleModel.fmt(j.arrive) + " " + j.buses.joinToString(">") { it.ride.route.id } })
        assertTrue(js.any { j -> j.buses.any { it.ride.route.id == "KJL" && it.ride.route.towards == "Putra Heights" } })
        // and the station itself
        val toStation = ShuttleModel.journeys(d, d.places.getValue("TAZ"), d.places.getValue("SKJ31"), weekday, 8 * 60, false)
        assertTrue(toStation.first { !it.walkOnly }.buses.last().ride.route.isRail)
    }

    // KK8 and KK10: T815 stops there itself (it sent you to walk to the Computer Science stop); so at KK3, KK4 and KK7
    @Test fun theMrtFeederIsBoardedAtTheCollegeStopItself() {
        val mrt = d.places.values.single { it.name == "MRT Bandar Utama" }
        for ((id, old) in listOf("TAZ" to "R12000801", "KBZ" to "R12000804")) {
            assertEquals(id, d.resolve(old))
            val j = ShuttleModel.journeys(d, d.places.getValue(id), mrt, LocalDate.of(2026, 12, 25), 19 * 60 + 20, false).first { !it.walkOnly }
            val first = j.legs.first() as ShuttleModel.Leg.Bus
            assertEquals("T815", first.ride.route.id)
            assertEquals(id, first.ride.route.stops[first.ride.fromIdx])
        }
    }

    // the MRT feeder through campus, with its real timetable (no waiting time added)
    @Test fun t815IsTimedAndThroughCampus() {
        val t815 = d.routes.filter { it.id == "T815" }
        assertEquals(2, t815.size)   // weekdays and weekends
        assertTrue(t815.all { !it.frequent && it.loop && "UMC" in it.stops && it.schedule.fridayBreak == null })
        val js = ShuttleModel.journeys(d, d.places.getValue("UMC"), d.places.getValue("SKG12"), weekday, 9 * 60, false)
        val bus = js.first { j -> j.buses.any { it.ride.route.id == "T815" } }.buses.single().ride
        assertEquals(0, bus.wait)
        assertTrue(bus.arrive - bus.depart <= 35)
    }

    // trips that take far longer than walking are not offered (a 92-minute bus trip beside a 22-minute walk)
    @Test fun noOptionFarSlowerThanTheQuickest() {
        val js = ShuttleModel.journeys(d, d.places.getValue("FSKTM"), d.places.getValue("SKG12"), weekday, 17 * 60, false)
        val best = js.minOf { it.arrive - it.depart }
        assertTrue(js.all { it.arrive - it.depart <= minOf(best * 2, best + 45).coerceAtLeast(best + 10) })
    }
}
