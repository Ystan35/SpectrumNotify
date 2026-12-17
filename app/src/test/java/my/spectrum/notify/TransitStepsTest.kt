package my.spectrum.notify

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.time.LocalDate

/** Train steps in Getting there: every Rapid KL line, changes from the official map, and the hidden fare slot. */
class TransitStepsTest {
    private fun asset(name: String) = listOf("src/main/assets/$name", "app/src/main/assets/$name").map { File(it) }.first { it.exists() }.readText()
    private val transit = Transit.parse(asset("transit_links.json"), asset("transit_platforms.json"), asset("transit_fares.json"))
    private val d = ShuttleModel.parse(asset("bus.json"), transit)
    private val weekday = LocalDate.of(2026, 12, 14)   // a Monday
    private fun p(id: String) = d.places.getValue(id)
    private fun lines(j: ShuttleModel.Journey) = j.buses.joinToString(">") { it.ride.route.id }
    private fun show(js: List<ShuttleModel.Journey>) = js.joinToString(" || ") { j -> ShuttleModel.fmt(j.depart) + "-" + ShuttleModel.fmt(j.arrive) + " " + lines(j) }

    @Test fun everyRapidKlLineWithItsMapNumber() {
        val rail = d.routes.filter { it.isRail }
        for ((id, no) in listOf("AGL" to "3", "SPL" to "4", "KJL" to "5", "MRL" to "8", "KGL" to "9", "PYL" to "12", "BRT" to "B1")) {
            val both = rail.filter { it.id == id }
            assertEquals(id, 2, both.size)
            assertTrue(id, both.all { it.mapNo == no && it.towards.isNotEmpty() && it.frequent })
        }
        assertEquals("Kelana Jaya line", rail.first { it.id == "KJL" }.name)
    }

    @Test fun everyListedStationIsInTheData() {
        // K… ids are KTM Komuter stations: they come with the KTM feed (tools/gtfs_to_bus.py --ktm), not shipped yet
        val ids = transit.links.flatMap { listOf(it.a, it.b) } + transit.platforms.map { it.station } + transit.fares.flatMap { listOf(it.from, it.to) }
        val missing = ids.filter { it !in d.places && !it.startsWith("K") }.distinct()
        assertTrue("not in bus.json: $missing", missing.isEmpty())
        assertTrue(transit.links.size >= 40)
        // fares are on hold: nothing ships
        assertFalse(transit.faresOn)
    }

    @Test fun universitiToKlSentralIsOneTrain() {
        val js = ShuttleModel.journeys(d, p("SKJ19"), p("SKJ15"), weekday, 9 * 60, false)
        println("Universiti -> KL Sentral: " + show(js))
        val r = js.first { !it.walkOnly }.buses.single().ride
        assertEquals("KJL", r.route.id)
        assertEquals("Kelana Jaya line towards Gombak · 4 stops", ShuttleModel.railStep(d, r))
    }

    // Tun Sambanthan is on the Monorail only: Kelana Jaya line to KL Sentral, then through NU Sentral
    @Test fun monorailByKelanaJayaThroughNuSentral() {
        val t0 = System.nanoTime()
        val js = ShuttleModel.journeys(d, p("SKJ19"), p("SMR2"), weekday, 9 * 60, false)
        println("Universiti -> Tun Sambanthan: ${(System.nanoTime() - t0) / 1_000_000} ms " + show(js))
        val j = js.first { j -> j.buses.any { it.ride.route.id == "MRL" } && j.buses.any { it.ride.route.id == "KJL" } }
        // the change at KL Sentral: out through the gates and through NU Sentral
        val i = j.legs.indexOfFirst { it is ShuttleModel.Leg.Walk && it.from.id == "SKJ15" && it.to.id == "SMR1" }
        assertTrue(i > 0)
        val w = j.legs[i] as ShuttleModel.Leg.Walk
        val text = ShuttleModel.changeStep(d, w, (j.legs[i - 1] as ShuttleModel.Leg.Bus).ride.route, (j.legs[i + 1] as ShuttleModel.Leg.Bus).ride.route)
        assertEquals("Go out through the gates and walk about 5 min through NU Sentral to Monorail KL Sentral", text)
        assertTrue(ShuttleModel.railStep(d, (j.legs[i + 1] as ShuttleModel.Leg.Bus).ride).startsWith("KL Monorail towards Titiwangsa"))
    }

    // Bukit Bintang: the quickest way by train, whichever line that is
    @Test fun bukitBintangByTrain() {
        val js = ShuttleModel.journeys(d, p("UMC"), p("SMR6"), weekday, 9 * 60, false)
        println("UMC -> Bukit Bintang: " + show(js))
        val first = js.first { !it.walkOnly }
        assertTrue(first.buses.any { it.ride.route.isRail })
        assertTrue(first.arrive - first.depart <= 75)
    }

    @Test fun merdekaChangesInsidePasarSeni() {
        val js = ShuttleModel.journeys(d, p("SKJ19"), p("SKG17"), weekday, 9 * 60, false)
        println("Universiti -> Merdeka: " + show(js))
        val j = js.first { lines(it) == "KJL>KGL" }
        val w = j.legs.filterIsInstance<ShuttleModel.Leg.Walk>().single { it.from.id == "SKJ14" }
        assertEquals("SKG16", w.to.id)
        assertEquals("Change to the Kajang line inside the station", ShuttleModel.changeStep(d, w, j.buses[0].ride.route, j.buses[1].ride.route))
    }

    // a bus stop near a station is still a change on foot; two stations are a change only where the map links them
    @Test fun stationsOnlyChangeWhereTheMapSays() {
        val js = ShuttleModel.journeys(d, p("SKJ19"), p("SKG17"), weekday, 9 * 60, false)
        for (j in js) for (w in j.legs.filterIsInstance<ShuttleModel.Leg.Walk>()) {
            if (w.from.isRail && w.to.isRail) assertTrue("${w.from.id}->${w.to.id}", transit.link(w.from.id, w.to.id) != null)
        }
    }

    @Test fun noFareRowWithoutFareData() {
        val j = ShuttleModel.journeys(d, p("SKJ19"), p("SMR2"), weekday, 9 * 60, false).first { !it.walkOnly }
        assertFalse(ShuttleModel.fare(d, j).shown)
    }

    @Test fun fareRowWithATestFareFile() {
        val fares = """{"source": "test table, 1 Jan 2026", "legs": [
            {"from": "SKJ19", "to": "SMR2", "operator": "rapid", "tng": 440, "concession": 220, "student": 220, "checked": "1 Jan 2026"}]}"""
        val dd = d.with(transit = Transit.parse(asset("transit_links.json"), null, fares))
        val all = ShuttleModel.journeys(dd, p("SKJ19"), p("SMR2"), weekday, 9 * 60, false)
        println("Universiti -> Tun Sambanthan: " + show(all))
        val j = all.first { j -> j.buses.map { it.ride.route.id } == listOf("KJL", "MRL") }
        val f = ShuttleModel.fare(dd, j)
        // one fare across the connecting station
        assertEquals(1, f.parts.size)
        assertEquals("RM 4.40 · student RM 2.20", ShuttleModel.fareSummary(f))
        val lines = ShuttleModel.fareBreakdown(dd, f)
        assertTrue(lines.toString(), lines.any { it.startsWith("Student concession") })
        assertTrue(lines.toString(), lines.last().contains("test table"))
        // a stretch not in the file: no guess
        val other = ShuttleModel.journeys(dd, p("SKJ19"), p("SKG17"), weekday, 9 * 60, false).first { !it.walkOnly }
        assertEquals("Fare shown at the gate", ShuttleModel.fareSummary(ShuttleModel.fare(dd, other)))
    }
}
