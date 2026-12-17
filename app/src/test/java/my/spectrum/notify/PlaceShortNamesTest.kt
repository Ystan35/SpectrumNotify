package my.spectrum.notify

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** College numbers and other short names in the place field: exact ones first, however they are typed. */
class PlaceShortNamesTest {
    private val d = ShuttleModel.parse(listOf("src/main/assets/bus.json", "app/src/main/assets/bus.json").map { java.io.File(it) }.first { it.exists() }.readText())
    private fun first(q: String) = rankPlaces(d.places.values, q).firstOrNull()?.id

    @Test fun anExactCollegeNumberComesFirst() {
        assertEquals("TAR", first("kk1"))     // not KK10–KK13, which also start with "kk1"
        assertEquals("TAZ", first("kk8"))
        assertEquals("TAZ", first("kk10"))    // KK8 and KK10 share Tun Ahmad Zaidi's stop
        assertEquals("RDNS", first("KK12"))
        assertEquals("KK13", first("kk13"))
        // the others that start with it still follow
        assertTrue(rankPlaces(d.places.values, "kk1").map { it.id }.containsAll(listOf("TAZ", "UA", "RDNS", "KK13")))
    }

    @Test fun howeverItIsWritten() {
        for (q in listOf("kk 8", "KK-8", "kolej 8", "kolej kediaman 8", "Kk8")) assertEquals(q, "TAZ", first(q))
        assertEquals(listOf("kk1", "library"), placeWords("KK 1 library"))
    }

    @Test fun otherShortNamesStillWork() {
        assertEquals("UMC", first("sentral"))
        assertEquals("UMC", first("perpustakaan"))
        assertTrue(rankPlaces(d.places.values, "fsktm").any { it.id == "FSKTM" })
    }
}

/** Names written apart or together find the same place, in the planner and in Oli. */
class PlaceJoinedNamesTest {
    private val d = ShuttleModel.parse(listOf("src/main/assets/bus.json", "app/src/main/assets/bus.json").map { java.io.File(it) }.first { it.exists() }.readText())

    @org.junit.Test fun apartOrTogether() {
        val mv = rankPlaces(d.places.values, "mid valley").map { it.name }
        org.junit.Assert.assertTrue(mv.toString(), mv.any { it.startsWith("Midvalley") })
        val bs = rankPlaces(d.places.values, "bangsarsouth").map { it.name }
        println("bangsarsouth → ${bs.take(3)}")
        // a short word alone is matched as before (by the start of a word), never across names
        org.junit.Assert.assertTrue(rankPlaces(d.places.values, "um").none { it.name.startsWith("Midvalley") })
    }
}
