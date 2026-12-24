package uk.sealnav

import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import uk.sealnav.core.*
import uk.sealnav.data.*
import uk.sealnav.nav.*
import java.io.File

/** Real roads, real chargers, real services. Runs only with -Plive. */
class LiveTest {
    @Before fun ready() { assumeTrue(System.getProperty("live") == "1"); val a = File("src/main/assets"); if (Pois.chargers.isEmpty()) Pois.set(File(a, "chargers.tsv").readLines().mapNotNull(Pois::charger), File(a, "cameras.tsv").readLines().mapNotNull(Pois::camera)) }

    private fun trip(name: String, a: Pt, b: Pt, soc: Double, s: Settings = Settings(), minStops: Int = 0) = runBlocking {
        val t0 = System.nanoTime(); val o = TripPlanner.options(a, null, Place(name, "", b), soc, s); val sec = (System.nanoTime() - t0) / 1e9; val t = o[0].trip!!
        println("${name.replace("%", "%%")}: ${o.size} options in %.1f s, ${duration(t.totalMin)}, ${miles(t.route.km * 1000)} (direct ${miles(o[0].route.km * 1000)}), ${t.cond.tempC.toInt()}C, arrive ${t.plan.arrivePercent}%%".format(sec))
        t.plan.stops.forEach { println("   ${it.charger.title} ${it.charger.kw} kW x${it.charger.stalls}: ${it.arrive}% -> ${it.leave}% ${it.minutes} min") }
        assertTrue(t.plan.stops.size >= minStops); assertEquals(t.plan.stops.size + 1, t.route.legEnds.size)
        assertTrue("detour", t.route.km - o[0].route.km < 6.0 * t.plan.stops.size + 1); assertTrue(t.plan.stops.all { it.arrive >= 5 }); assertTrue(t.plan.arrivePercent >= 10)
        t.plan.stops.forEachIndexed { i, x -> assertTrue(metres(t.route.pointAt(t.route.legEnds[i]), x.charger.pos) < 400) }; t
    }
    @Test fun londonEdinburgh() { trip("Edinburgh", Pt(51.5, -0.12), Pt(55.95, -3.19), 90.0, minStops = 1) }
    @Test fun leedsBristolLow() { trip("Bristol", Pt(53.8, -1.55), Pt(51.454, -2.588), 35.0, minStops = 1) }
    @Test fun cornwallInverness() { trip("Inverness", Pt(50.266, -5.052), Pt(57.477, -4.225), 100.0, Settings(carId = "awd"), 3) }
    @Test fun aberdeenSouthamptonAndBack() {
        val a = Pt(57.1497, -2.0943); val b = Pt(50.9097, -1.4044)
        val out = trip("Aberdeen to Southampton from 100%", a, b, 100.0, minStops = 2); legs(out)
        val back = trip("Southampton to Aberdeen, no charge overnight", b, a, out.plan.arrivePercent.toDouble(), minStops = 3); legs(back)
        val full = trip("Southampton to Aberdeen, charged to 100% overnight", b, a, 100.0, minStops = 2); legs(full)
    }
    private fun legs(t: Trip) { var from = 0.0; var min = 0.0; t.plan.stops.forEachIndexed { i, x -> val e = t.route.legEnds[i]; val d = t.route.minutesAt(e) - t.route.minutesAt(from); min += d
        println("   drive ${duration(d)} (${miles((e - from) * 1000)}), at ${duration(min)} plug in at ${x.charger.title} [${"%.4f,%.4f".format(x.charger.pos.lat, x.charger.pos.lon)}] for ${x.minutes} min"); min += x.minutes + 5; from = e }
        println("   drive ${duration(t.route.minutes - t.route.minutesAt(from))} (${miles((t.route.km - from) * 1000)}), arrive after ${duration(t.totalMin)}: driving ${duration(t.route.minutes)}, charging ${t.plan.chargeMin} min") }
    /** Live details for one site of each big network, so a change in the data's format shows up here. */
    @Test fun chargerDetailsLive() = kotlinx.coroutines.runBlocking {
        for (op in listOf("MFG", "bp pulse", "Osprey", "Tesla", "IONITY", "Fastned", "GeniePoint", "Shell Recharge", "ChargePlace Scotland", "Lidl", "evyve", "Pod Point")) {
            val c = Pois.chargers.first { it.operator == op && it.live.isNotEmpty() && it.kw >= 50 }; val i = ChargerDetails.fresh(c, "")
            println("$op ${c.name}: " + (i?.let { "${it.plugs.joinToString { p -> "${p.type} ${p.kw.toInt()} kW ${p.free}/${p.count}" }} | ${it.pence}p | status ${it.statusAt?.let { t -> ago(t) }} | ${it.plugs.first().price.replace("\n", " / ").take(90)}" } ?: "gone").replace("%", "%%"))
            assertNotNull(op, i); assertTrue(op, i!!.plugs.any { it.type == "CCS" }); assertNotNull(op, i.statusAt)
        }
    }
    @Test fun shortHop() { val t = trip("Bradford", Pt(53.8, -1.55), Pt(53.795, -1.75), 60.0); assertTrue(t.plan.stops.isEmpty()) }
    @Test fun speedLimits() = runBlocking { val r = Routing.valhalla(listOf(Via(Pt(53.8, -1.55)), Via(Pt(53.38, -1.47))), Prefs())[0]; val l = Routing.limits(r, 0.0, 100.0); println("limits " + l.filter { it.mph > 0 }.map { it.mph }.distinct()); assertTrue(l.any { it.mph == 70 }); assertEquals(r.km, l.last().endKm, 1.5) }
    @Test fun search() = runBlocking { val near = Pt(53.8, -1.55); val a = Places.search("ls1 4dy", near, ""); assertEquals("LS1 4DY", a[0].name); val b = Places.search("Meadowhall", near, ""); println(b.take(3)); assertTrue(metres(b[0].pos, Pt(53.414, -1.411)) < 4000); assertTrue(Places.search("10 Downing Street", near, "").isNotEmpty()) }
}
