package my.spectrum.notify

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.time.LocalDate

/** A started trip: kept across restarts, and what it says at each stage (leave, wait, on the bus, over). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
class TripTrackerTest {
    private val ctx get() = RuntimeEnvironment.getApplication()
    private val d = ShuttleModel.parse(listOf("src/main/assets/bus.json", "app/src/main/assets/bus.json").map { java.io.File(it) }.first { it.exists() }.readText())
    private val mon = LocalDate.of(2026, 12, 14)
    private fun at(min: Int) = mon.atStartOfDay(zone()).toInstant().toEpochMilli() + min * 60_000L
    private fun setLive(b: List<LiveBuses.Bus>) = LiveBuses::class.java.getDeclaredField("buses").apply { isAccessible = true }.set(LiveBuses, b)

    @Test fun stagesOfATrip() {
        val from = d.places.getValue("KK13"); val to = d.places.getValue("SKJ19")
        val j = ShuttleModel.journeys(d, from, to, mon, 8 * 60, false).first { !it.walkOnly }
        TripTracker.start(ctx, d, j, from, to, mon)
        val t = TripTracker.trip(ctx, d)!!
        assertEquals(j.legs.size, t.journey.legs.size)
        assertEquals(j.buses.first().ride.route.id, t.journey.buses.first().ride.route.id)
        setLive(emptyList())
        val first = j.legs.first()
        // before setting off
        val s0 = TripTracker.status(ctx, d, t, at(first.start - 10))
        assertTrue(s0.text, s0.text.startsWith("Leave in") || s0.title.startsWith("Walk") || s0.text.startsWith("Wait"))
        assertTrue(!s0.done)
        // on the first bus
        val bus = t.journey.buses.first()
        val s1 = TripTracker.status(ctx, d, t, at(bus.ride.depart + 1))
        assertTrue(s1.title, s1.title.startsWith("On "))
        // well after arriving: over
        val s2 = TripTracker.status(ctx, d, t, at(j.arrive + 30))
        assertTrue(s2.done)
        TripTracker.end(ctx)
        assertNull(TripTracker.trip(ctx, d))
    }

    @Test fun aLiveBusIsCountedDownTo() {
        // TAZ to LRT Universiti: a Rapid leg (T789) to wait for
        val from = d.places.getValue("UMC"); val to = d.places.getValue("SKJ19")
        val j = ShuttleModel.journeys(d, from, to, mon, 9 * 60, false).first { jj -> jj.buses.firstOrNull()?.ride?.route?.operator == "rapid" }
        TripTracker.start(ctx, d, j, from, to, mon)
        val t = TripTracker.trip(ctx, d)!!
        val ride = t.journey.buses.first().ride
        // a bus of that route three stops before yours, reporting now
        val near = d.places.getValue(ride.route.stops[(ride.fromIdx - 3 + ride.route.stops.size) % ride.route.stops.size])
        val now = at(ride.depart - 1)
        setLive(listOf(LiveBuses.Bus(ride.route.gtfsId, "weekday_x_${ride.route.shapes.firstOrNull().orEmpty()}_1", near.lat!!, near.lng!!, now / 1000 - 10)))
        val s = TripTracker.status(ctx, d, t, now)
        assertTrue(s.title, s.live && s.title.contains("· live"))
        assertNotNull(s.countdownTo)
        setLive(emptyList())
        TripTracker.end(ctx)
    }

    @Test fun theLiveFeedIsReadOnlyForATripWithARapidBus() {
        val from = d.places.getValue("UMC"); val to = d.places.getValue("SKJ19")
        val bus = ShuttleModel.journeys(d, from, to, mon, 9 * 60, false).first { jj -> jj.buses.any { it.ride.route.operator == "rapid" } }
        assertTrue(TripTracker.needsLive(TripTracker.Trip(mon, from, to, bus)))
        val walk = ShuttleModel.Journey(listOf(ShuttleModel.Leg.Walk(from, to, 100, 0, 2)))
        assertFalse(TripTracker.needsLive(TripTracker.Trip(mon, from, to, walk)))
        assertFalse(TripTracker.needsLive(null))
    }

    @Test fun eachAlertOnce() {
        TripTracker.end(ctx)
        assertTrue(TripTracker.firstTime(ctx, "leave0"))
        assertTrue(!TripTracker.firstTime(ctx, "leave0"))
        TripTracker.end(ctx)
    }
}
