package my.spectrum.notify

import org.junit.Assert.assertEquals
import org.junit.Test

/** Q6: walking is listed among the buses by when it gets you there, not always last. */
class ShuttleWalkOrderTest {
    private val kk13 = ShuttleModel.Place("kk13", "KK13", true, "", "KK13", null, null)
    private val fsktm = ShuttleModel.Place("fsktm", "FSKTM", true, "", "FSKTM", null, null)
    private fun hm(h: Int, m: Int) = h * 60 + m
    /** A trip from [dep] to [arr]; the legs' kind does not matter to the order. */
    private fun trip(dep: Int, arr: Int) = ShuttleModel.Journey(listOf(ShuttleModel.Leg.Walk(kk13, fsktm, null, dep, arr)))

    // KK13 to FSKTM at 16:10: the walk arrives 16:44, between the buses arriving 16:40 and 17:16
    @Test fun walkSitsBetweenBusesByArrival() {
        val buses = listOf(trip(hm(16, 15), hm(16, 40)), trip(hm(16, 50), hm(17, 16)), trip(hm(17, 20), hm(17, 46)))
        val walk = trip(hm(16, 10), hm(16, 44))
        val got = ShuttleModel.withWalk(buses, walk, arriveBy = false).map { it.arrive }
        assertEquals(listOf(hm(16, 40), hm(16, 44), hm(17, 16), hm(17, 46)), got)
    }

    @Test fun walkFirstWhenItBeatsEveryBus() {
        val walk = trip(hm(16, 10), hm(16, 30))
        assertEquals(walk, ShuttleModel.withWalk(listOf(trip(hm(16, 15), hm(16, 40))), walk, false).first())
    }

    @Test fun walkLastWhenEveryBusIsFaster() {
        val walk = trip(hm(16, 10), hm(17, 0))
        assertEquals(walk, ShuttleModel.withWalk(listOf(trip(hm(16, 15), hm(16, 40))), walk, false).last())
    }

    @Test fun onATieTheWalkComesFirst() {
        val walk = trip(hm(16, 10), hm(16, 40))
        assertEquals(walk, ShuttleModel.withWalk(listOf(trip(hm(16, 15), hm(16, 40))), walk, false).first())
    }

    // arrive by: the latest departure first
    @Test fun arriveByListsTheLatestDepartureFirst() {
        val walk = trip(hm(16, 20), hm(16, 54))
        val got = ShuttleModel.withWalk(listOf(trip(hm(16, 25), hm(16, 50)), trip(hm(16, 5), hm(16, 30))), walk, true).map { it.depart }
        assertEquals(listOf(hm(16, 25), hm(16, 20), hm(16, 5)), got)
    }
}
