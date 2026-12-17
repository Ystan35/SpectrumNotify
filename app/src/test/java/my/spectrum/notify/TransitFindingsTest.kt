package my.spectrum.notify

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** What the PR 10 emulator run found: station search order, line chip text, the far-away distance, BRT wording. */
class TransitFindingsTest {
    private fun asset(name: String) = listOf("src/main/assets/$name", "app/src/main/assets/$name").map { java.io.File(it) }.first { it.exists() }.readText()
    private val d = ShuttleModel.parse(asset("bus.json"), Transit.parse(asset("transit_links.json"), asset("transit_platforms.json"), asset("transit_fares.json")))
    private fun first(q: String) = rankPlaces(d.places.values, q).firstOrNull()?.name

    @Test fun theStationYouTypedComesFirst() {
        assertEquals("LRT Ampang", first("LRT Ampang"))                 // not LRT Ampang Park
        assertEquals("MRT Putrajaya Sentral", first("Putrajaya Sentral")) // not Sri Damansara Sentral (on the Putrajaya line)
        assertEquals("Monorail Bukit Bintang", first("monorail bukit bintang"))
        // "KL Sentral": a KL Sentral place, not UM Central (whose Rapid KL code KL1109 starts with "kl")
        assertTrue(first("KL Sentral")!!.contains("KL Sentral"))
        // short names still win
        assertEquals("UM Central", first("sentral"))
    }

    @Test fun aMatchOnlyThroughTheLineComesAfterNameMatches() {
        val ids = rankPlaces(d.places.values, "Putrajaya Sentral").map { it.name }
        assertTrue(ids.toString(), ids.indexOf("MRT Putrajaya Sentral") < ids.indexOf("MRT Sri Damansara Sentral"))
    }

    @Test fun lineChipsUseTheMoreReadableText() {
        val dark = 0xFF1A1A1A.toInt(); val white = 0xFFFFFFFF.toInt()
        fun chip(id: String) = ShuttleModel.chipText(d.routes.first { it.id == id }.color)
        assertEquals(dark, chip("MRL"))   // lime: white was about 2.3:1
        assertEquals(dark, chip("PYL"))   // yellow
        assertEquals(white, chip("KJL"))
        assertEquals(white, chip("SPL"))
        assertEquals(white, chip("BRT"))
    }

    @Test fun farAwayIsTheShortWayRound() {
        // Mountain View (the emulator's default fix) to UM Central: about 13,600 km west, not 23,674 km east
        val m = TripGps.meters(37.422, -122.084, 3.121085, 101.653628)
        assertTrue("$m", m in 13_000_000.0..14_500_000.0)
        assertEquals("west", TripGps.direction(37.422, -122.084, 3.121085, 101.653628).substringAfterLast('-'))
        // near: unchanged
        val near = TripGps.meters(3.121085, 101.653628, 3.114616, 101.661639)
        assertTrue("$near", near in 1100.0..1250.0)
    }

    @Test fun theBrtIsABus() {
        assertEquals("bus", ShuttleModel.vehicle(d.routes.first { it.id == "BRT" }))
        assertEquals("train", ShuttleModel.vehicle(d.routes.first { it.id == "KJL" }))
    }
}
