package my.spectrum.notify

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.time.LocalDate

/** A started trip that follows where you are: walk to the stop, wait, ride (stops to go), get off, arrive. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
class TripGpsTest {
    private val ctx get() = RuntimeEnvironment.getApplication()
    private val d = ShuttleModel.parse(listOf("src/main/assets/bus.json", "app/src/main/assets/bus.json").map { java.io.File(it) }.first { it.exists() }.readText())
    private val mon = LocalDate.of(2026, 12, 14)
    private fun at(min: Int) = mon.atStartOfDay(zone()).toInstant().toEpochMilli() + min * 60_000L
    private fun setLive(b: List<LiveBuses.Bus>) = LiveBuses::class.java.getDeclaredField("buses").apply { isAccessible = true }.set(LiveBuses, b)

    /** A way to the LRT whose first bus rides at least four stops. */
    private fun trip(): TripTracker.Trip {
        val to = d.places.getValue("SKJ19")
        for (id in listOf("KK13", "KK12", "KK8", "FSKTM", "UMC")) {
            val from = d.places[id] ?: continue
            val j = ShuttleModel.journeys(d, from, to, mon, 8 * 60, false).firstOrNull { jj ->
                !jj.walkOnly && TripGps.rideStops(jj.buses[0].ride).size >= 4
            } ?: continue
            TripTracker.start(ctx, d, j, from, to, mon)
            return TripTracker.trip(ctx, d)!!
        }
        throw AssertionError("no way with a bus of four stops")
    }

    private fun fixAt(p: ShuttleModel.Place, nowMs: Long) = TripGps.Fix(p.lat!!, p.lng!!, 10f, nowMs)

    @Test fun followsYouAlongTheTrip() {
        setLive(emptyList())
        val t = trip()
        val legs = t.journey.legs
        val bi = legs.indexOfFirst { it is ShuttleModel.Leg.Bus }
        val ride = (legs[bi] as ShuttleModel.Leg.Bus).ride
        val seq = TripGps.rideStops(ride)
        val stop = { k: Int -> d.places.getValue(ride.route.stops[seq[k]]) }
        val now = at(legs.first().start)

        // walking to the stop: how far and which way
        (legs.first() as? ShuttleModel.Leg.Walk)?.takeIf { it.from.lat != null && ShuttleModel.meters(it.from, stop(0))!! > 100 }?.let { w ->
            val s0 = TripTracker.status(ctx, d, t, now, fixAt(w.from, now))
            assertTrue(s0.text, s0.text.contains(" m ") || s0.text.contains(" km "))
            assertEquals(0, s0.leg)
        }

        // at the stop: waiting, and it says so
        val s1 = TripTracker.status(ctx, d, t, now, fixAt(stop(0), now))
        assertEquals(bi, s1.leg)
        assertTrue(s1.text, s1.text.startsWith("You're at the stop."))

        // moving along the line, two stops on: on the bus, stops counted down (the clock still says waiting)
        val s2 = TripTracker.status(ctx, d, t, now, fixAt(stop(2), now))
        assertEquals(bi, s2.leg)
        assertTrue(s2.title, s2.title.startsWith("On ") && s2.title.contains("${seq.size - 3} stop"))
        assertTrue(TripGps.progress(ctx).boarded)

        // one stop before yours: get off next
        val s3 = TripTracker.status(ctx, d, t, now, fixAt(stop(seq.size - 2), now))
        assertTrue(s3.title, s3.title.startsWith("Get off at the next stop"))
        assertEquals("off$bi", s3.alert)

        // at your stop: the step after the bus
        val s4 = TripTracker.status(ctx, d, t, now, fixAt(stop(seq.size - 1), now))
        assertEquals(bi + 1, TripGps.progress(ctx).leg)
        if (bi + 1 < legs.size && legs.drop(bi + 1).all { it is ShuttleModel.Leg.Walk } && legs.last().let { (it as ShuttleModel.Leg.Walk).to.lat != null }) {
            assertEquals(bi + 1, s4.leg)
            // at the end of the last walk: arrived
            val end = (legs.last() as ShuttleModel.Leg.Walk).to
            val s5 = TripTracker.status(ctx, d, t, now, fixAt(end, now))
            assertTrue(s5.done); assertEquals("arrived", s5.alert)
        } else if (bi + 1 >= legs.size) assertTrue(s4.done)
        TripTracker.end(ctx)
    }

    @Test fun backwardsNeverAndOldFixesNot() {
        setLive(emptyList())
        val t = trip()
        val bi = t.journey.legs.indexOfFirst { it is ShuttleModel.Leg.Bus }
        val ride = (t.journey.legs[bi] as ShuttleModel.Leg.Bus).ride
        val seq = TripGps.rideStops(ride)
        val now = at(t.journey.legs.first().start)
        TripTracker.status(ctx, d, t, now, fixAt(d.places.getValue(ride.route.stops[seq[2]]), now))
        // a fix back near the first stop (a jump in the signal) does not undo being on the bus
        TripTracker.status(ctx, d, t, now, fixAt(d.places.getValue(ride.route.stops[seq[0]]), now))
        assertTrue(TripGps.progress(ctx).boarded)
        assertEquals(bi, TripGps.progress(ctx).leg)
        // a saved fix three minutes old is not used: the timetable decides
        TripGps.save(ctx, TripGps.Fix(1.0, 1.0, 10f, now - 3 * 60_000))
        assertNull(TripGps.fix(ctx, now))
        TripTracker.end(ctx)
        assertEquals(0, TripGps.progress(ctx).leg)
    }

    @Test fun wayAndDirection() {
        assertEquals("north", TripGps.direction(3.12, 101.65, 3.13, 101.65))
        assertEquals("east", TripGps.direction(3.12, 101.65, 3.12, 101.66))
        assertEquals("south-west", TripGps.direction(3.12, 101.65, 3.11, 101.64))
        val m = TripGps.meters(3.12, 101.65, 3.13, 101.65)
        assertTrue("$m", m in 1100.0..1110.0)
    }
}
