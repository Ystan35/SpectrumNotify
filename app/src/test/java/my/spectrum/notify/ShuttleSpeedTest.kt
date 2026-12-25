package my.spectrum.notify

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

/** The quicker planner gives what the plain way gave: the plain way is kept here and both are compared. */
class ShuttleSpeedTest {
    private val d = ShuttleModel.parse(listOf("src/main/assets/bus.json", "app/src/main/assets/bus.json").map { java.io.File(it) }.first { it.exists() }.readText())
    private val days = listOf(LocalDate.of(2026, 12, 14), LocalDate.of(2026, 12, 18), LocalDate.of(2026, 12, 19))   // Mon, Fri, Sat
    private val stops = d.places.values.filter { it.isStop }.map { it.id }

    private fun sig(r: ShuttleModel.Ride) = "${d.routes.indexOf(r.route)} ${r.fromIdx}-${r.toIdx} ${r.depart}-${r.arrive} ${r.wait}"

    private val centre = ShuttleModel.Place("", "", false, "", "", 3.121085, 101.653628)
    private val far = HashMap<String, Boolean>()
    private fun isFar(id: String) = far.getOrPut(id) { d.places[id]?.let { (ShuttleModel.meters(centre, it) ?: 0) > 5000 } ?: false }

    /** Every ride from stop [i] of run [k], as the planner lists them. */
    private fun ridesAt(r: ShuttleModel.Route, rs: List<ShuttleModel.Run>, k: Int, i: Int): List<ShuttleModel.Ride> {
        val run = rs[k]
        if (i < run.first || i >= r.stops.size - 1) return emptyList()
        val out = ArrayList<ShuttleModel.Ride>()
        val reached = hashSetOf(r.stops[i])
        val farFrom = !r.isRail && isFar(r.stops[i])
        for (j in i + 1 until r.stops.size) if (reached.add(r.stops[j])) {
            if (farFrom && isFar(r.stops[j])) continue
            out.add(ShuttleModel.Ride(r, i, j, run.at(i), run.at(j) + run.wait, run.wait))
        }
        if (r.frequent && r.loop) {
            for (j in 1 until i) if (reached.add(r.stops[j])) out.add(ShuttleModel.Ride(r, i, j, run.at(i), run.end + r.offsets[j] - r.offsets[0] + run.wait, run.wait))
        } else {
            val next = rs.getOrNull(k + 1)
            if (r.loop && next != null && next.first == 0 && next.start - run.end in 0..15)
                for (j in 1 until r.stops.size) if (reached.add(r.stops[j])) out.add(ShuttleModel.Ride(r, i, j, run.at(i), next.at(j)))
        }
        out.removeAll { it.arrive < it.depart }
        return out
    }

    @Test fun ridesToEveryStop() {
        var n = 0
        for (date in days) {
            val runs = d.routes.map { ShuttleModel.runs(it, date) }
            // the plain way for a loop: every ride of every run, kept to the stop
            val loops = d.routes.map { r ->
                if (!r.loop) emptyMap() else runs[d.routes.indexOf(r)].let { rs ->
                    rs.indices.flatMap { k -> (0 until r.stops.size - 1).flatMap { ridesAt(r, rs, k, it) } }.groupBy { r.stops[it.toIdx] }
                }
            }
            for (stop in stops) {
                val old = ArrayList<String>()
                d.routes.forEachIndexed { ri, r ->
                    if (stop !in r.stops) return@forEachIndexed
                    if (r.loop) { loops[ri][stop].orEmpty().forEach { old.add(sig(it)) }; return@forEachIndexed }
                    for (j in r.stops.indices) {
                        if (r.stops[j] != stop) continue
                        for (i in 0 until j) {
                            if ((i until j).any { r.stops[it] == stop }) continue
                            if (!r.isRail && isFar(r.stops[i]) && isFar(stop)) continue
                            for (run in runs[ri]) if (i >= run.first && run.at(j) + run.wait >= run.at(i))
                                old.add(sig(ShuttleModel.Ride(r, i, j, run.at(i), run.at(j) + run.wait, run.wait)))
                        }
                    }
                }
                val now = ShuttleModel.ridesTo(d, date, stop).map { sig(it) }
                assertEquals("$date $stop", old, now)
                n += now.size
            }
        }
        assertTrue(n > 10_000)
    }

    @Test fun theSecondBus() {
        var n = 0
        for (date in days) for (to in listOf("UMC", "FSKTM", "TAZ", "KL1397", "CFS").filter { it in d.places }) {
            for ((board, list) in ShuttleModel.ridesTo(d, date, to).groupBy { it.route.stops[it.fromIdx] }) {
                val quick = ShuttleModel.Soonest(list)
                val routes = list.map { it.route.id }.distinct() + "none"
                for (ready in listOf(0, 450, 451, 780, 1080, 1420, 1500, list[list.size / 2].depart)) for (not in routes) {
                    val old = list.filter { it.depart >= ready && it.route.id != not }.minByOrNull { it.arrive }
                    assertTrue("$date $board>$to at $ready not $not", old === quick.after(ready, not))
                    n++
                }
            }
        }
        assertTrue(n > 1000)
    }

    @Test fun nextBusesAndTheClassRide() {
        for ((date, time) in days.zip(listOf(450, 780, 1080)) + (days[0] to 1420)) {
            val runs = d.routes.map { ShuttleModel.runs(it, date) }
            for (stop in stops) {
                val old = ArrayList<Pair<String, Int>>()
                d.routes.forEachIndexed { ri, r ->
                    for (run in runs[ri]) for (i in run.first until r.stops.size - 1)
                        if (r.stops[i] == stop && run.at(i) >= time) old.add("$ri $i ${run.start}" to run.at(i))
                }
                assertEquals("$date $stop", old.sortedWith(compareBy({ it.second }, { d.routes[it.first.substringBefore(' ').toInt()].id })),
                    ShuttleModel.departures(d, stop, date, time).map { "${d.routes.indexOf(it.run.route)} ${it.idx} ${it.run.start}" to it.time })
            }
            for ((n, from) in stops.withIndex()) {
                if (n % 4 != 0) continue
                for (to in listOf("UMC", "TAZ")) {
                    var best: ShuttleModel.Ride? = null
                    fun consider(c: ShuttleModel.Ride) {
                        if (c.arrive > time + 60 - ShuttleModel.ARRIVE_EARLY || c.arrive < c.depart) return
                        val b = best
                        if (b == null || c.depart > b.depart || (c.depart == b.depart && c.arrive < b.arrive)) best = c
                    }
                    if (from != to) d.routes.forEachIndexed { ri, r ->
                        for ((k, run) in runs[ri].withIndex()) for (i in run.first until r.stops.size - 1) {
                            if (r.stops[i] != from) continue
                            val j = (i + 1 until r.stops.size).firstOrNull { r.stops[it] == to }
                            if (j != null) { consider(ShuttleModel.Ride(r, i, j, run.at(i), run.at(j) + run.wait, run.wait)); continue }
                            if (r.frequent && r.loop) {
                                (1 until i).firstOrNull { r.stops[it] == to }?.let { consider(ShuttleModel.Ride(r, i, it, run.at(i), run.end + r.offsets[it] - r.offsets[0] + run.wait, run.wait)) }
                                continue
                            }
                            val next = runs[ri].getOrNull(k + 1)
                            if (r.loop && next != null && next.first == 0 && next.start - run.end in 0..15)
                                (1 until r.stops.size).firstOrNull { r.stops[it] == to }?.let { consider(ShuttleModel.Ride(r, i, it, run.at(i), next.at(it))) }
                        }
                    }
                    assertEquals("$date $from>$to", best?.let { sig(it) }, ShuttleModel.ride(d, from, to, date, time + 60)?.let { sig(it) })
                }
            }
        }
    }
}
