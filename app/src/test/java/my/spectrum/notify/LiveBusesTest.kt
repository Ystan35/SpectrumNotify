package my.spectrum.notify

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** R5 step 2: Rapid KL's live feed read by hand, and the minutes until the next bus. */
class LiveBusesTest {
    private val d = ShuttleModel.parse(listOf("src/main/assets/bus.json", "app/src/main/assets/bus.json").map { java.io.File(it) }.first { it.exists() }.readText())

    @Test fun readsARecordedFeed() {
        val b = LiveBusesTest::class.java.classLoader!!.getResource("live_rapid_bus_kl.pb").readBytes()
        val buses = LiveBuses.parse(b)
        assertEquals(68, buses.size)   // as Python's reading of the same file
        val one = buses.first { it.routeId == "U2538" }
        assertEquals("weekday_U2538_U253802_2", one.tripId)
        assertEquals(3.1956, one.lat, 0.001); assertEquals(101.7633, one.lng, 0.001)
        assertTrue(one.at > 1_700_000_000)
    }

    @Test fun minutesFromWhereTheBusIs() {
        val t789 = d.routes.single { it.id == "T789" }
        // a bus at T789's 3rd stop, reporting now; your stop is further on
        val at = d.places.getValue(t789.stops[2])
        val now = 1_800_000_000L
        val field = LiveBuses::class.java.getDeclaredField("buses").apply { isAccessible = true }
        field.set(LiveBuses, listOf(LiveBuses.Bus("T7890", "weekday_T7890_T789002_1", at.lat!!, at.lng!!, now - 20)))
        val idx = 8
        assertEquals(t789.offsets[idx] - t789.offsets[2], LiveBuses.minutesTo(d, t789, idx, now))
        // too old: not live
        field.set(LiveBuses, listOf(LiveBuses.Bus("T7890", "x", at.lat!!, at.lng!!, now - 600)))
        assertNull(LiveBuses.minutesTo(d, t789, idx, now))
        // the other way's bus does not count for this way
        val toPasarSeni = d.routes.first { it.id == "750" && it.towards == "Hab Pasar Seni" }
        val s = d.places.getValue(toPasarSeni.stops[3])
        field.set(LiveBuses, listOf(LiveBuses.Bus("U7508", "weekday_U7508_U750801_4", s.lat!!, s.lng!!, now)))
        assertNull(LiveBuses.minutesTo(d, toPasarSeni, 10, now))
        field.set(LiveBuses, listOf(LiveBuses.Bus("U7508", "weekday_U7508_U750802_4", s.lat!!, s.lng!!, now)))
        assertEquals(toPasarSeni.offsets[10] - toPasarSeni.offsets[3], LiveBuses.minutesTo(d, toPasarSeni, 10, now))
        field.set(LiveBuses, emptyList<LiveBuses.Bus>())
    }
}
