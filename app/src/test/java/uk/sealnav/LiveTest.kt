package uk.sealnav

import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import uk.sealnav.core.*
import uk.sealnav.data.*
import uk.sealnav.nav.*

/** Real roads, real chargers, real services. Runs only with -Plive. */
class LiveTest {
    @Before
    fun ready() {
        assumeTrue(System.getProperty("live") == "1")
        val a = File("src/main/assets")
        if (Pois.chargers.isEmpty())
            Pois.set(
                (File(a, "chargers.tsv").readLines() + File(a, "chargers_eu.tsv").readLines())
                    .mapNotNull(Pois::charger),
                File(a, "cameras.tsv").readLines().mapNotNull(Pois::camera),
            )
    }

    private fun trip(
        name: String,
        a: Pt,
        b: Pt,
        soc: Double,
        s: Settings = Settings(),
        minStops: Int = 0,
    ) = runBlocking {
        val t0 = System.nanoTime()
        val o = TripPlanner.options(a, null, Place(name, "", b), soc, s)
        val sec = (System.nanoTime() - t0) / 1e9
        val t = o[0].trip!!
        println(
            "${name.replace("%", "%%")}: ${o.size} options in %.1f s, ${duration(t.totalMin)}, ${miles(t.route.km * 1000)} (direct ${miles(o[0].route.km * 1000)}), ${t.cond.tempC.toInt()}C, arrive ${t.plan.arrivePercent}%%"
                .format(sec)
        )
        t.plan.stops.forEach {
            println(
                "   ${it.charger.title} ${it.charger.kw} kW x${it.charger.stalls}: ${it.arrive}% -> ${it.leave}% ${it.minutes} min"
            )
        }
        assertTrue(t.plan.stops.size >= minStops)
        assertEquals(t.plan.stops.size + 1, t.route.legEnds.size)
        assertTrue("detour", t.route.km - o[0].route.km < 6.0 * t.plan.stops.size + 1)
        assertTrue(t.plan.stops.all { it.arrive >= 5 })
        assertTrue(t.plan.arrivePercent >= 10)
        t.plan.stops.forEachIndexed { i, x ->
            assertTrue(metres(t.route.pointAt(t.route.legEnds[i]), x.charger.pos) < 400)
        }
        t
    }

    @Test
    fun calaisLyon() {
        val t = trip("Lyon", Pt(50.951, 1.858), Pt(45.764, 4.836), 90.0, minStops = 1)
        assertTrue(t.plan.stops.all { it.charger.country != "GB" })
    }

    @Test
    fun munichBerlin() {
        trip("Berlin", Pt(48.137, 11.575), Pt(52.52, 13.405), 90.0, minStops = 1)
    }

    @Test
    fun leedsParis() {
        trip("Paris", Pt(53.8, -1.55), Pt(48.857, 2.352), 90.0, minStops = 1)
    }

    @Test
    fun limitWithoutRoute() = runBlocking {
        val leeds = listOf(Pt(53.7997, -1.5491), Pt(53.7999, -1.5478), Pt(53.8, -1.547))
        assertEquals(20, Routing.limitHere(leeds))
    }

    private fun far(name: String, lat: Double, lon: Double, atLeast: Double) {
        val t = trip(name, Pt(53.8, -1.55), Pt(lat, lon), 90.0, minStops = 4)
        assertTrue("${t.route.km}", t.route.km > atLeast)
        // One set of instructions: only the end arrives, and nothing sets off in the middle of the road
        assertEquals(1, t.route.steps.count { it.turn == Turn.ARRIVE })
        assertTrue(t.route.steps.zipWithNext().all { (a, b) -> b.alongKm >= a.alongKm - 0.001 })
    }

    @Test fun leedsGdansk() = far("Gdansk", 54.348, 18.654, 1800.0)

    @Test fun leedsLisbon() = far("Lisbon", 38.72, -9.14, 2100.0)

    @Test fun leedsAthens() = far("Athens", 37.98, 23.73, 2800.0)

    @Test fun leedsTromso() = far("Tromso", 69.65, 18.96, 3000.0)

    @Test
    fun londonEdinburgh() {
        trip("Edinburgh", Pt(51.5, -0.12), Pt(55.95, -3.19), 90.0, minStops = 1)
    }

    @Test
    fun leedsBristolLow() {
        trip("Bristol", Pt(53.8, -1.55), Pt(51.454, -2.588), 35.0, minStops = 1)
    }

    @Test
    fun cornwallInverness() {
        trip("Inverness", Pt(50.266, -5.052), Pt(57.477, -4.225), 100.0, Settings(carId = "awd"), 3)
    }

    @Test
    fun aberdeenSouthamptonAndBack() {
        val a = Pt(57.1497, -2.0943)
        val b = Pt(50.9097, -1.4044)
        val out = trip("Aberdeen to Southampton from 100%", a, b, 100.0, minStops = 2)
        legs(out)
        val back =
            trip(
                "Southampton to Aberdeen, no charge overnight",
                b,
                a,
                out.plan.arrivePercent.toDouble(),
                minStops = 3,
            )
        legs(back)
        val full =
            trip("Southampton to Aberdeen, charged to 100% overnight", b, a, 100.0, minStops = 2)
        legs(full)
    }

    private fun legs(t: Trip) {
        var from = 0.0
        var min = 0.0
        t.plan.stops.forEachIndexed { i, x ->
            val e = t.route.legEnds[i]
            val d = t.route.minutesAt(e) - t.route.minutesAt(from)
            min += d
            println(
                "   drive ${duration(d)} (${miles((e - from) * 1000)}), at ${duration(min)} plug in at ${x.charger.title} [${"%.4f,%.4f".format(x.charger.pos.lat, x.charger.pos.lon)}] for ${x.minutes} min"
            )
            min += x.minutes + 5
            from = e
        }
        println(
            "   drive ${duration(t.route.minutes - t.route.minutesAt(from))} (${miles((t.route.km - from) * 1000)}), arrive after ${duration(t.totalMin)}: driving ${duration(t.route.minutes)}, charging ${t.plan.chargeMin} min"
        )
    }

    /**
     * Live details for one site of each big network, so a change in the data's format shows up
     * here.
     */
    @Test
    fun chargerDetailsLive() =
        kotlinx.coroutines.runBlocking {
            for (op in
                listOf(
                    "MFG",
                    "bp pulse",
                    "Osprey",
                    "Tesla",
                    "IONITY",
                    "Fastned",
                    "GeniePoint",
                    "Shell Recharge",
                    "ChargePlace Scotland",
                    "Lidl",
                    "evyve",
                    "Pod Point",
                )) {
                val c =
                    Pois.chargers.first { it.operator == op && it.live.isNotEmpty() && it.kw >= 50 }
                val i = ChargerDetails.fresh(c, "")
                println(
                    "$op ${c.name}: " +
                        (i?.let {
                                "${it.plugs.joinToString { p -> "${p.type} ${p.kw.toInt()} kW ${p.free}/${p.count}" }} | ${it.pence}p | status ${it.statusAt?.let { t -> ago(t) }} | ${it.plugs.first().price.replace("\n", " / ").take(90)}"
                            } ?: "gone")
                            .replace("%", "%%")
                )
                assertNotNull(op, i)
                assertTrue(op, i!!.plugs.any { it.type == "CCS" })
                assertNotNull(op, i.statusAt)
            }
        }

    @Test
    fun shortHop() {
        val t = trip("Bradford", Pt(53.8, -1.55), Pt(53.795, -1.75), 60.0)
        assertTrue(t.plan.stops.isEmpty())
    }

    @Test
    fun speedLimits() = runBlocking {
        val r = Routing.valhalla(listOf(Via(Pt(53.8, -1.55)), Via(Pt(53.38, -1.47))), Prefs())[0]
        val l = Routing.limits(r, 0.0, 100.0)
        println("limits " + l.filter { it.mph > 0 }.map { it.mph }.distinct())
        assertTrue(l.any { it.mph == 70 })
        assertEquals(r.km, l.last().endKm, 1.5)
    }

    @Test
    fun search() = runBlocking {
        val near = Pt(53.8, -1.55)
        val a = Places.search("ls1 4dy", near, "")
        assertEquals("LS1 4DY", a[0].name)
        val b = Places.search("Meadowhall", near, "")
        println(b.take(3))
        assertTrue(metres(b[0].pos, Pt(53.414, -1.411)) < 4000)
        assertTrue(Places.search("10 Downing Street", near, "").isNotEmpty())
    }

    /**
     * A made-up closure on a real motorway: the route must go round it, and only on the side that
     * is shut.
     */
    @Test
    fun goesRoundClosure() = runBlocking {
        val a = Via(Pt(53.8, -1.55))
        val b = Via(Pt(53.38, -1.47))
        val r = Routing.valhalla(listOf(a, b), Prefs())[0]
        val now = System.currentTimeMillis()
        val mid = r.km / 2
        val c =
            listOf(
                Closure(
                    "t",
                    "M1",
                    "Carriageway closed",
                    listOf(Stretch(r.slice(mid, mid + 5), true)),
                    now - 60_000,
                    null,
                    false,
                )
            )
        assertEquals(1, Closures.blocking(r, now, c).size)
        val back = Routing.valhalla(listOf(b, a), Prefs())[0]
        assertTrue("other side", Closures.blocking(back, now, c).isEmpty())
        val n = Closures.around(now, c) { Routing.valhalla(listOf(a, b), Prefs(), 0, it) }[0]
        println(
            "closure: ${r.km.toInt()} km ${duration(r.minutes)} -> ${n.km.toInt()} km ${duration(n.minutes)}, ${n.note}"
        )
        assertFalse(n.shut)
        assertTrue(Closures.blocking(n, now, c).isEmpty())
        assertEquals("Avoids closure on M1", n.note)
    }

    /**
     * Real closures, when a key is given in NH_KEY: each big one must be found on the road it is
     * on, not on the other side, and be avoided.
     */
    @Test
    fun realClosures() = runBlocking {
        val k = System.getenv("NH_KEY") ?: ""
        assumeTrue(k.isNotEmpty())
        Store.settings.value = Settings(highwaysKey = k)
        val t0 = System.nanoTime()
        Closures.refresh()
        val c = Closures.all.value
        println(
            "closures ${c.size}, with a full stretch ${c.count { it.full }}, live ${c.count { !it.planned }}, ${(System.nanoTime() - t0) / 1000000} ms"
        )
        assertTrue(c.isNotEmpty())
        val big =
            c.filter { it.full }
                .distinctBy { it.text }
                .mapNotNull { x ->
                    x.stretches
                        .filter { it.full && !it.slip && !it.both }
                        .maxByOrNull { Route(it.points, emptyList(), 0.0).km }
                        ?.let { x to it }
                }
                .filter { Route(it.second.points, emptyList(), 0.0).km > 0.4 }
                .take(7)
        for ((x, p) in big) {
            val l = Route(p.points, emptyList(), 0.0)
            val at = maxOf(System.currentTimeMillis(), x.start)
            val a = Via(l.pointAt(0.0), l.bearingAt(0.05))
            val b = Via(l.pointAt(l.km), l.bearingAt(l.km - 0.05))
            val r = Routing.valhalla(listOf(a, b), Prefs())[0]
            val hit = Closures.blocking(r, at, listOf(x))
            println(
                "${x.text.take(80)}: piece ${"%.1f".format(l.km)} km, found ${hit.size}, ${java.time.Instant.ofEpochMilli(x.start)} to ${x.end?.let { java.time.Instant.ofEpochMilli(it) }}"
            )
            assertEquals(x.text, 1, hit.size)
        }
        // Whole trips past the named closures, both ways, as if driven while they are in force
        for ((n, a, b) in
            listOf(
                Triple("M5 northbound Jct 31 to 30", Pt(50.531, -3.608), Pt(51.015, -3.10)),
                Triple("A38 northbound Cappers Lane", Pt(52.655, -1.86), Pt(52.80, -1.64)),
            )) {
            val x = c.firstOrNull { it.text.startsWith(n) && it.full } ?: continue
            val at = maxOf(System.currentTimeMillis(), x.start)
            suspend fun go(p: Pt, q: Pt, avoid: List<Pt>) =
                Routing.valhalla(listOf(Via(p), Via(q)), Prefs(), 0, avoid)
            val r = go(a, b, emptyList())[0]
            val back = go(b, a, emptyList())[0]
            val round = Closures.around(at, listOf(x)) { go(a, b, it) }[0]
            val h = Closures.blocking(r, at, listOf(x))
            println(
                "$n: there blocked ${h.map { "%.1f-%.1f km".format(it.fromKm, it.toKm) }}, back blocked ${Closures.blocking(back, at, listOf(x)).size}; ${duration(r.minutes)} -> ${duration(round.minutes)} ${round.note}"
            )
            assertTrue(Closures.blocking(back, at, listOf(x)).isEmpty())
            if (h.isNotEmpty()) {
                assertFalse(round.shut)
                assertTrue(Closures.blocking(round, at, listOf(x)).isEmpty())
            }
        }
        assertTrue(big.isNotEmpty())
    }

    /** TomTom through the app's own code, when a key is given in TT_KEY. */
    @Test
    fun tomtomTraffic() = runBlocking {
        val k = System.getenv("TT_KEY") ?: ""
        assumeTrue(k.isNotEmpty())
        for ((n, a, b) in
            listOf(
                Triple("Leeds to Sheffield", Pt(53.8, -1.55), Pt(53.38, -1.47)),
                Triple("Heathrow to Dartford", Pt(51.47, -0.45), Pt(51.446, 0.217)),
            )) {
            val o = Routing.tomtom(listOf(Via(a), Via(b)), Prefs(), k, 2)
            val r = o[0]
            assertTrue(r.liveTraffic)
            assertTrue(r.steps.size > 3)
            assertTrue(r.km > 20)
            println(
                "tomtom $n: ${o.size} routes, ${r.km.toInt()} km, ${duration(r.minutes)}, delay ${r.delayMin} min, ${r.jams.size} jams, ${r.steps.size} steps: ${r.steps.take(4).map { it.text }}"
            )
        }
        val p = Places.search("Meadowhall", Pt(53.8, -1.55), k)
        println("tomtom search ${p.take(2).map { it.name }}")
        assertTrue(p.isNotEmpty())
        val t =
            TripPlanner.options(
                    Pt(51.5, -0.12),
                    null,
                    Place("Edinburgh", "", Pt(55.95, -3.19)),
                    90.0,
                    Settings(tomtomKey = k),
                    0,
                )[0]
                .trip!!
        println(
            "tomtom trip London to Edinburgh ${duration(t.totalMin)}, ${t.plan.stops.size} stops, traffic ${t.route.delayMin} min"
        )
        assertTrue(t.route.liveTraffic)
        assertTrue(t.plan.stops.isNotEmpty())
    }
}
