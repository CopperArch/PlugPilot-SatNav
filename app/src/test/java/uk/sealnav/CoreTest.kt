package uk.sealnav

import java.io.File
import org.junit.Assert.*
import org.junit.Test
import uk.sealnav.core.*
import uk.sealnav.data.*
import uk.sealnav.nav.*
import uk.sealnav.ui.parseGeo

/** A straight road north, 1 km between points, at a steady speed. */
fun road(
    km: Int,
    kmh: Double = 105.0,
    steps: List<Step> = emptyList(),
    ends: List<Int> = emptyList(),
): Route {
    val pts = (0..km).map { Pt(51.0 + it / 111.195, -1.5) }
    return Route(
        pts,
        steps.ifEmpty {
            listOf(
                Step(Turn.DEPART, "Go", "A1", 0.0, km / kmh * 60),
                Step(Turn.ARRIVE, "Arrive", "", km.toDouble(), 0.0),
            )
        },
        km / kmh * 60,
        waypointIndex = ends,
    )
}

class CoreTest {
    @Test
    fun longRoutesInParts() = kotlinx.coroutines.runBlocking {
        // 20 points a kilometre, due east for about 3,400 km
        val line = (0..68_000).map { Pt(50.0, it * 0.0007) }
        val v = Routing.split(listOf(Via(line.first()), Via(line.last()))) { _, _ -> line }
        assertTrue(v.size >= 4 && v.drop(1).dropLast(1).all { it.through && it.heading != null })
        val p = Routing.parts(v)
        assertEquals(v.size - 1, p.size)
        p.zipWithNext { a, b -> assertEquals(a.last(), b.first()) }
        assertTrue(p.all { x -> x.zipWithNext { a, b -> metres(a.pos, b.pos) }.sum() < 1_500_000 })
        // Charging stops add up too, without any single long stretch
        val stops = (0..12).map { Via(Pt(50.0, it * 2.5)) }
        val q = Routing.parts(stops)
        assertTrue(q.size > 1 && q.flatten().distinct() == stops)
        assertEquals(1, Routing.parts(stops.take(4)).size)
    }

    @Test
    fun partsJoinIntoOneTrip() {
        fun leg(a: Double, b: Double) =
            """{"shape":"${Polyline.encode(listOf(Pt(50.0, a), Pt(50.0, (a + b) / 2), Pt(50.0, b))).replace("\\", "\\\\")}","maneuvers":[
            {"type":1,"instruction":"Go.","time":60,"begin_shape_index":0},
            {"type":10,"instruction":"Turn right.","time":120,"begin_shape_index":1},
            {"type":4,"instruction":"Arrive.","time":0,"begin_shape_index":2}]}"""
        fun trip(a: Double, b: Double) =
            org.json.JSONObject("""{"legs":[${leg(a, b)}],"summary":{"time":180,"has_toll":${a > 0.5}}}""")
        val passed = Routing.join(listOf(trip(0.0, 1.0), trip(1.0, 2.0)), listOf(true, false))
        assertEquals(1, passed.getJSONArray("legs").length())
        val m = passed.getJSONArray("legs").getJSONObject(0).getJSONArray("maneuvers")
        assertEquals(listOf(1, 10, 10, 4), (0 until m.length()).map { m.getJSONObject(it).getInt("type") })
        assertEquals(listOf(0, 1, 3, 4), (0 until m.length()).map { m.getJSONObject(it).getInt("begin_shape_index") })
        assertEquals(180.0, m.getJSONObject(1).getDouble("time"), 0.01)
        assertEquals(360.0, passed.getJSONObject("summary").getDouble("time"), 0.01)
        assertTrue(passed.getJSONObject("summary").getBoolean("has_toll"))
        val stop = Routing.join(listOf(trip(0.0, 1.0), trip(1.0, 2.0)), listOf(false, false))
        assertEquals(2, stop.getJSONArray("legs").length())
    }

    @Test
    fun payingForACharge() {
        fun at(op: String, pay: String, cc: String = "GB") =
            Charger("Site", Pt(52.0, -1.0), 150.0, 4, op, country = cc, pay = pay)
        assertEquals(Pay.CARD, Networks.pay(at("Tesla", "M"), true))
        assertEquals(Pay.SIGN_UP, Networks.pay(at("Tesla", "P"), false))
        assertEquals(Pay.SIGN_UP, Networks.pay(at("Zest", "M"), false))
        assertEquals(Pay.ON_THE_SPOT, Networks.pay(at("Osprey", "P"), false))
        assertEquals(Pay.UNKNOWN, Networks.pay(at("Osprey", ""), false))
        assertNull(Networks.beforeTrip(listOf(at("Osprey", "P"))) { false })
        val t = Networks.beforeTrip(listOf(at("Tesla", ""), at("Zest", ""), at("Zest", ""))) { false }!!
        assertTrue(t, t.contains("set off: Tesla.") && t.contains("not confirmed: Zest."))
        val f = File("src/main/assets/networks.tsv").readLines()
        assertTrue(f.size > 100 && f.all { it.split('\t').let { x -> x.size == 3 && x[2].startsWith("http") } })
        Networks.load(f.asSequence())
        assertTrue(Networks.website(at("InstaVolt", ""))!!.contains("instavolt"))
        assertNull(Networks.website(at("", "")))
    }

    @Test
    fun chargersOnTheMap() {
        val r = road(100, 110.0)
        fun at(p: Pt, n: String) = Charger(n, p, 150.0, 4, "")
        val mid = r.pointAt(50.0)
        val beside = at(Pt(mid.lat, mid.lon + 0.05), "beside")
        val away = at(Pt(mid.lat, mid.lon + 0.4), "away")
        val far = at(Pt(mid.lat + 2, mid.lon), "far")
        Pois.set(listOf(beside, away, far), emptyList())
        assertEquals(listOf(beside), Pois.around(r, mid, Settings()))
        assertEquals(setOf(beside, away), Pois.around(null, mid, Settings()).toSet())
        assertTrue(Pois.around(null, null, Settings()).isEmpty())
    }

    @Test
    fun europeanChargers() {
        val a = File("src/main/assets")
        val eu = File(a, "chargers_eu.tsv").readLines()
        val ch = eu.mapNotNull(Pois::charger)
        assertEquals(eu.size, ch.size)
        assertTrue(ch.size > 30_000)
        assertTrue(ch.all { x -> x.country != "GB" && COUNTRIES.any { it.code == x.country } })
        Pois.set(File(a, "chargers.tsv").readLines().mapNotNull(Pois::charger) + ch, emptyList())
        for ((at, code) in
            listOf(
                Pt(53.8, -1.55) to "GB",
                Pt(51.12, 1.3) to "GB",
                Pt(50.95, 1.86) to "FR",
                Pt(52.52, 13.4) to "DE",
                Pt(53.35, -6.26) to "IE",
                Pt(40.4, -3.7) to "ES",
                Pt(41.9, 12.5) to "IT",
            )) assertEquals(code, Pois.countryAt(at))
    }

    @Test
    fun kilometresAbroad() {
        try {
            Units.metric = true
            Units.signsMetric = true
            // Every European limit survives being kept in mph
            for (k in 20..130 step 10) assertEquals(k, Units.limit((k / 1.609344).let(Math::round).toInt()))
            assertEquals("300 m", miles(295.0))
            assertEquals("2.5 km", miles(2500.0))
            assertEquals("300 metres", Guide.spoken(310.0))
        } finally {
            Units.metric = false
            Units.signsMetric = false
        }
        assertEquals(30, Units.limit(30))
        val json = """{"edges":[{"length":1.0,"speed_limit":130},{"length":1.0,"speed_limit":50}]}"""
        assertEquals(listOf(81, 31), Routing.parseLimits(json, 0.0, true).map { it.mph })
        assertEquals(listOf(0, 30), Routing.parseLimits(json, 0.0).map { it.mph })
    }

    @Test
    fun servicesAcrossTheRoad() {
        val r = road(10, 110.0)
        val east = Pt(51.0 + 5 / 111.195, -1.5 + 0.1 / 69.9)
        val at = r.snap(east, 0.0, 10.0)
        assertTrue(Pois.farSide(r, east, at, left = true))
        assertFalse(Pois.farSide(r, east, at, left = false))
    }

    @Test
    fun spokenRequests() {
        assertEquals("mute", Spoken.of("geo.action:?act=mute")?.act)
        assertEquals(Kind.CRASH, Spoken.of("geo.action:?act=report_crash&accident_type=major")?.report)
        assertEquals(Kind.STOPPED, Spoken.of("geo.action:?act=report_hazard&hazard_type=vehicle")?.report)
        assertNull(Spoken.of("geo.action:?act=mute")?.report)
        assertNull(Spoken.of("geo:0,0?q=Leeds"))
    }

    @Test
    fun speedAdvice() {
        assertFalse(Advice.speeding(34, 30))
        assertTrue(Advice.speeding(36, 30))
        assertFalse(Advice.speeding(90, 0))
        val l = listOf(Limit(5.0, 60), Limit(9.0, 30))
        assertEquals(30, Advice.limitDrop(l, 4.8, 25.0)?.mph)
        assertNull(Advice.limitDrop(l, 4.0, 25.0))
        assertNull(Advice.limitDrop(l, 4.95, 10.0))
        assertNull(Advice.limitDrop(l, 6.0, 25.0))
    }

    @Test
    fun bends() {
        assertNull(Advice.sharpBend(road(5), 2.0, 27.0))
        // North for a kilometre, then a right angle
        val a = Pt(51.0, -1.5)
        val b = Pt(51.0 + 1 / 111.195, -1.5)
        val c = Pt(b.lat, -1.5 + 1 / 69.9)
        fun bend(steps: List<Step>) = Route(listOf(a, b, c), steps, 2.0)
        val far = listOf(Step(Turn.DEPART, "Go", "", 0.0, 2.0))
        assertEquals(1.0, Advice.sharpBend(bend(far), 0.85, 25.0)!!, 0.05)
        assertNull(Advice.sharpBend(bend(far), 0.85, 8.0))
        assertNull(Advice.sharpBend(bend(far + Step(Turn.RIGHT, "Right", "", 1.0, 1.0)), 0.85, 25.0))
    }

    @Test
    fun returnBattery() {
        assertEquals(40, Advice.afterReturn(60, 80.0))
        assertEquals(-10, Advice.afterReturn(35, 80.0))
    }

    @Test
    fun newerVersions() {
        assertTrue(Updates.newer("1.1.2", "1.1.1"))
        assertTrue(Updates.newer("1.1.10", "1.1.9"))
        assertTrue(Updates.newer("1.2", "1.1.9"))
        assertFalse(Updates.newer("1.1.1", "1.1.1"))
        assertFalse(Updates.newer("1.1", "1.1.0"))
        assertFalse(Updates.newer("1.0.9", "1.1.0"))
    }

    private val car = CARS.first { it.id == "rwd" }

    private fun site(
        km: Double,
        kw: Double = 150.0,
        off: Double = 0.4,
        stalls: Int = 6,
        op: String = "X",
    ) = Site(Charger("c$km-$kw", Pt(51 + km / 111.195, -1.5), kw, stalls, op), km, off)

    private fun plan(
        km: Int,
        soc: Int,
        sites: List<Site>,
        reserve: Int = 10,
        arrive: Int = 10,
        pref: Set<String> = emptySet(),
    ): Plan? {
        val r = road(km)
        return Planner.plan(
            car,
            r.km,
            EnergyProfile.of(r, car, Conditions(15.0), 1.0),
            soc,
            sites,
            reserve,
            arrive,
            preferred = pref,
        )
    }

    @Test
    fun shortTripNeedsNoStop() = assertTrue(plan(150, 80, listOf(site(70.0)))!!.stops.isEmpty())

    @Test fun impossibleWithoutChargers() = assertNull(plan(600, 50, emptyList()))

    @Test
    fun longTripKeepsReserve() {
        val p = plan(900, 90, (1..17).map { site(it * 50.0) }, 12, 20)!!
        assertTrue(p.stops.isNotEmpty())
        assertTrue(p.stops.all { it.arrive >= 12 && it.leave in it.arrive + 1..100 })
        assertTrue(p.arrivePercent >= 20)
    }

    @Test
    fun prefersFasterCharger() =
        assertEquals(
            150.0,
            plan(500, 70, listOf(site(200.0, 50.0), site(205.0)))!!.stops.single().charger.kw,
            0.0,
        )

    @Test
    fun avoidsHiddenDetour() =
        assertEquals(
            210.0,
            plan(450, 70, listOf(site(200.0, off = 12.0), site(210.0)))!!.sites.single().alongKm,
            0.0,
        )

    @Test
    fun avoidsSinglePlugSites() =
        assertEquals(
            210.0,
            plan(450, 70, listOf(site(208.0, stalls = 1), site(210.0)))!!.sites.single().alongKm,
            0.0,
        )

    @Test
    fun preferredNetworkWinsWhenClose() =
        assertEquals(
            "P",
            plan(450, 70, listOf(site(208.0), site(212.0, op = "P")), pref = setOf("P"))!!
                .stops
                .single()
                .charger
                .operator,
        )

    @Test fun chargeTimeMatchesPublished() = assertTrue(car.minutes(10, 80, 150.0) in 32.0..42.0)

    @Test
    fun consumptionIsRealistic() {
        val mild = 1 / car.kwhPerKm(108.0, 15.0) / 1.609344
        val cold = 1 / car.kwhPerKm(108.0, 0.0) / 1.609344
        val town = 1 / car.kwhPerKm(40.0, 15.0) / 1.609344
        println(
            "mi/kWh motorway mild %.2f cold %.2f town %.2f awd %.2f"
                .format(
                    mild,
                    cold,
                    town,
                    1 / CARS.first { it.id == "awd" }.kwhPerKm(108.0, 15.0) / 1.609344,
                )
        )
        assertTrue(mild in 3.0..3.7)
        assertTrue(cold in 2.4..3.1)
        assertTrue(town > mild)
    }

    @Test
    fun hillsCostEnergy() {
        val r = road(100)
        val flat = EnergyProfile.of(r, car, Conditions(), 1.0)
        val up = EnergyProfile.of(r, car, Conditions(), 1.0, listOf(0.0, 500.0))
        assertTrue(up.between(0.0, 100.0) - flat.between(0.0, 100.0) in 3.0..4.0)
    }

    @Test
    fun headwindCostsEnergy() {
        val r = road(100)
        fun e(from: Double) =
            EnergyProfile.of(r, car, Conditions(10.0, 40.0, from), 1.0).between(0.0, 100.0)
        assertTrue(e(0.0) > e(180.0) * 1.15)
    }

    @Test
    fun refitRaisesCharge() {
        val c = site(100.0).charger
        val p =
            Planner.refit(
                car,
                60.0,
                listOf(Stop(c, 30, 40, 5)),
                listOf(20.0, 41.25),
                10,
                15,
                15.0,
            )!!
        assertEquals(65, p.stops[0].leave)
        assertEquals(15, p.arrivePercent)
        assertNull(
            Planner.refit(car, 60.0, listOf(Stop(c, 30, 40, 5)), listOf(50.0, 10.0), 10, 15, 15.0)
        )
    }

    @Test
    fun planningIsFast() {
        val sites = (1..200).map { site(it * 6.0, 50.0 + it % 5 * 60) }
        plan(1200, 80, sites)
        val t = System.nanoTime()
        assertNotNull(plan(1200, 80, sites))
        val ms = (System.nanoTime() - t) / 1e6
        println("plan 1200 km, 200 sites: %.0f ms".format(ms))
        assertTrue(ms < 1500)
    }

    @Test
    fun polylineMatchesGoogle() {
        val p = listOf(Pt(38.5, -120.2), Pt(40.7, -120.95), Pt(43.252, -126.453))
        assertEquals("_p~iF~ps|U_ulLnnqC_mqNvxq`@", Polyline.encode(p, 1e5))
        assertEquals(p, Polyline.decode(Polyline.encode(p)))
    }

    @Test
    fun snapFindsPlaceBetweenPoints() {
        val s = road(10).snap(Pt(51.0 + 4.5 / 111.195, -1.4995))
        assertEquals(4.5, s.alongKm, 0.02)
        assertEquals(35.0, s.offM, 2.0)
        assertEquals(0.0, s.bearing, 0.1)
    }

    @Test
    fun snapPicksOurDirectionOnThereAndBack() {
        val up = (0..10).map { Pt(51 + it / 111.195, -1.5) }
        val r = Route(up + up.reversed().map { it.copy(lon = -1.49985) }, emptyList(), 20.0)
        val p = Pt(51 + 5 / 111.195, -1.4999)
        assertEquals(5.0, r.snap(p, heading = 0.0).alongKm, 0.1)
        assertEquals(15.0, r.snap(p, heading = 180.0).alongKm, 0.1)
    }

    @Test
    fun angles() {
        assertEquals(20.0, angleBetween(350.0, 10.0), 1e-9)
        assertEquals(180.0, angleBetween(0.0, 180.0), 1e-9)
        assertEquals(90.0, bearing(Pt(0.0, 0.0), Pt(0.0, 1.0)), 1e-6)
    }

    @Test
    fun gridMatchesFullSearch() {
        val r = java.util.Random(4)
        val all = List(3000) { Pt(50 + r.nextDouble() * 5, -4 + r.nextDouble() * 5) }
        val g = Grid(all) { it }
        repeat(30) {
            val c = all[it]
            assertEquals(
                all.filter { x -> metres(c, x) <= 9000 }.toSet(),
                g.near(c, 9000.0).toSet(),
            )
        }
    }

    private val json
        get() = javaClass.getResource("/london-edinburgh.json")!!.readText()

    @Test
    fun parsesRealRoute() {
        val r = Routing.parseValhalla(json)
        assertEquals(3, r.size)
        val a = r[0]
        assertEquals(654.0, a.km, 4.0)
        assertEquals(Turn.DEPART, a.steps.first().turn)
        assertEquals(Turn.ARRIVE, a.steps.last().turn)
        assertTrue(a.steps.zipWithNext().all { (x, y) -> x.alongKm <= y.alongKm })
        assertEquals(a.minutes, a.minutesAt(a.km), 0.5)
        assertEquals(a.minutes, a.steps.sumOf { it.minutes }, 1.0)
        assertTrue(a.steps.any { it.exit.isNotEmpty() })
    }

    @Test
    fun parsesTomTom() {
        val r =
            Routing.parseTomTom(
                    """{"routes":[{"summary":{"lengthInMeters":2224,"travelTimeInSeconds":240,"trafficDelayInSeconds":120},"legs":[{"points":[{"latitude":52.0,"longitude":-1.0},{"latitude":52.01,"longitude":-1.0}]},{"points":[{"latitude":52.01,"longitude":-1.0},{"latitude":52.02,"longitude":-1.0}]}],
        "sections":[{"sectionType":"TRAFFIC","startPointIndex":0,"endPointIndex":1,"magnitudeOfDelay":3,"delayInSeconds":120}],"guidance":{"instructions":[{"maneuver":"DEPART","pointIndex":0,"travelTimeInSeconds":0,"message":"Leave"},{"maneuver":"WAYPOINT_REACHED","pointIndex":1,"travelTimeInSeconds":100,"message":"Stop"},{"maneuver":"FOLLOW","pointIndex":2,"travelTimeInSeconds":110,"message":"Follow"},{"maneuver":"ROUNDABOUT_LEFT","pointIndex":2,"travelTimeInSeconds":150,"roundaboutExitNumber":2,"roadNumbers":["A5"],"message":"At the roundabout"},{"maneuver":"ARRIVE","pointIndex":3,"travelTimeInSeconds":240,"message":"Arrive"}]}}]}"""
                )[0]
        assertTrue(r.liveTraffic)
        assertEquals(2, r.delayMin)
        assertEquals(2, r.legEnds.size)
        assertEquals(3, r.jams[0].severity)
        assertEquals(4, r.steps.size)
        assertEquals(2, r.steps[2].roundaboutExit)
        assertEquals(4.0, r.steps.sumOf { it.minutes }, 0.01)
    }

    @Test
    fun parsesOcm() =
        assertEquals(
            listOf("A"),
            Pois.parseOcm(
                    """[{"AddressInfo":{"Title":"A","Latitude":52.0,"Longitude":-1.0,"Town":null},"Connections":[{"ConnectionTypeID":33,"PowerKW":150,"Quantity":null}]},{"AddressInfo":{"Title":"slow","Latitude":52.0,"Longitude":-1.0},"Connections":[{"ConnectionTypeID":25,"PowerKW":7}]}]"""
                )
                .map { it.name },
        )

    @Test
    fun parsesLimits() =
        assertEquals(
            listOf(30, 0, 70),
            Routing.parseLimits(
                    """{"edges":[{"length":0.5,"speed_limit":48},{"length":0.5,"speed_limit":48},{"length":1.0},{"length":2.0,"speed_limit":113}]}""",
                    10.0,
                )
                .map { it.mph },
        )

    @Test
    fun bundledDataLoads() {
        val a = File("src/main/assets")
        val ch = File(a, "chargers.tsv").readLines()
        val cam = File(a, "cameras.tsv").readLines()
        assertEquals(ch.size, ch.mapNotNull(Pois::charger).size)
        assertEquals(cam.size, cam.mapNotNull(Pois::camera).size)
        assertTrue(ch.size > 3000)
    }

    @Test
    fun promptsOnceEach() {
        val r =
            road(
                20,
                110.0,
                listOf(
                    Step(Turn.DEPART, "Go", "M1", 0.0, 10.0),
                    Step(Turn.EXIT_LEFT, "Take exit 24.", "A50", 10.0, 1.0),
                    Step(Turn.ARRIVE, "Arrive.", "", 20.0, 0.0),
                ),
            )
        val g = Guide()
        val said = ArrayList<String>()
        var m = 5000.0
        while (m >= 0) {
            g.prompt(r, 1, m, 30.0)?.let(said::add)
            m -= 30
        }
        println(said)
        assertEquals(
            listOf(
                "In 2 miles, take exit 24",
                "In one mile, take exit 24",
                "In a quarter of a mile, take exit 24",
                "Take exit 24",
            ),
            said,
        )
    }

    @Test
    fun saysFollowingTurn() {
        val r =
            road(
                20,
                45.0,
                listOf(
                    Step(Turn.DEPART, "Go", "", 0.0, 10.0),
                    Step(Turn.LEFT, "Turn left.", "", 10.0, 0.1),
                    Step(Turn.RIGHT, "Turn right.", "", 10.1, 5.0),
                ),
            )
        assertEquals("Turn left, then turn right", Guide().prompt(r, 1, 30.0, 10.0))
    }

    @Test
    fun formats() {
        assertEquals("0.5 mi", miles(805.0))
        assertEquals("110 yd", miles(100.0))
        assertEquals("1 h 5 min", duration(65.2))
        assertEquals("12 mi", miles(19312.0))
    }

    @Test
    fun readsLinks() {
        assertEquals(Pt(53.8, -1.55) to null, parseGeo("geo:53.8,-1.55"))
        assertEquals(Pt(53.8, -1.55) to "Leeds", parseGeo("geo:0,0?q=53.8,-1.55(Leeds)"))
        assertEquals(null to "York Minster", parseGeo("geo:0,0?q=York+Minster"))
        assertEquals(null to "LS1 4DY", parseGeo("google.navigation:q=LS1%204DY&mode=d"))
        assertEquals(null to null, parseGeo("geo:0,0"))
    }

    @Test
    fun postcodes() {
        assertEquals("LS1 4DY", Places.postcode("ls14dy"))
        assertEquals("SW1A 1AA", Places.postcode(" sw1a  1aa "))
        assertNull(Places.postcode("Leeds"))
    }

    @Test
    fun nightFollowsTheSun() {
        val at = java.time.Instant::parse
        fun n(s: String) = uk.sealnav.map.isNight(Pt(53.0, -1.5), at(s).toEpochMilli())
        assertTrue(n("2026-12-24T17:00:00Z"))
        assertFalse(n("2026-12-24T12:00:00Z"))
        assertFalse(n("2026-06-21T20:00:00Z"))
        assertTrue(n("2026-06-21T23:30:00Z"))
    }

    private val site =
        """{"location":{"operator":{"name":"MFG EV Power"},"address":{"street":"Summit Avenue","city":"Farnborough","postal_code":"GU14 0NA"},"directions":null,"opening_hours":{"twenty_four_seven":true,"regular_hours":[]},
        "evses":[{"uid":"1","status":"available","capabilities":["credit_card_payable"],"connectors":[{"id":"a","standard":"IEC_62196_T2_COMBO","max_kw":300.0},{"id":"b","standard":"CHADEMO","max_kw":50.0}]},
                 {"uid":"2","status":"available","capabilities":[],"connectors":[{"id":"c","standard":"IEC_62196_T2_COMBO","max_kw":300.0}]}],"provenance":{"fetched_at":"2026-12-24T04:18:08Z"}},
        "prices":[{"evse_uid":"1","connector_id":"a","state":"priced","text":"79p per kWh including VAT"},{"evse_uid":"2","connector_id":"c","state":"priced","text":"79p per kWh including VAT"},{"evse_uid":"1","connector_id":"b","state":"unknown","text":"Price unknown"}]}"""

    @Test
    fun chargerDetailsUseTheNewestStatus() {
        val old = ChargerDetails.parse(site, null, "k")
        assertEquals(2, old.plugs[0].free)
        assertEquals("2026-12-24T04:18:08Z", old.statusAt.toString())
        val i =
            ChargerDetails.parse(
                site,
                """{"locations":{"k":{"fetched_at":"2026-12-24T07:31:22Z","evses":[{"uid":"1","status":"charging"},{"uid":"2","status":"out_of_order"}]}}}""",
                "k",
            )
        assertEquals(listOf("CCS", "CHAdeMO"), i.plugs.map { it.type })
        assertEquals(0, i.plugs[0].free)
        assertEquals(1, i.plugs[0].broken)
        assertEquals(2, i.plugs[0].count)
        assertEquals(79.0, i.pence!!, 0.0)
        assertEquals("", i.plugs[1].price)
        assertTrue(i.card)
        assertEquals("Open 24 hours", i.hours)
        assertEquals("2026-12-24T07:31:22Z", i.statusAt.toString())
        assertEquals("Summit Avenue, Farnborough, GU14 0NA", i.address)
    }

    @Test
    fun chargerPrices() {
        val t =
            "Every day:\nmidnight to 08:00: 30p per kWh\n08:00 to 18:00: 78p per kWh\n18:00 to midnight: 44.5p per kWh\nPlus 60p per minute"
        fun at(h: Int) = ChargerDetails.pence(t, java.time.LocalTime.of(h, 0))
        assertEquals(30.0, at(0)!!, 0.0)
        assertEquals(78.0, at(8)!!, 0.0)
        assertEquals(44.5, at(23)!!, 0.0)
        assertEquals(24.0, ChargerDetails.pence("£0.24/kWh", java.time.LocalTime.NOON)!!, 0.001)
        assertNull(
            ChargerDetails.pence(
                "Monday to Friday:\n08:00 to 18:00: 78p per kWh",
                java.time.LocalTime.NOON,
            )
        )
        assertNull(ChargerDetails.pence("79p per kWh\nor 85p per kWh", java.time.LocalTime.NOON))
        assertEquals("£41.20", chargeCost(CARS[0].copy(usableKwh = 82.0), 20, 80, 79.0))
    }

    @Test
    fun savedPlugsShowWithNoSignal() {
        val c = Pois.charger("51.0\t-1.0\t150\t2\tA\tMFG\tAddr\tabc,def\tCCS:150:2;Type 2:22:1")!!
        assertEquals(listOf("abc", "def"), c.live)
        assertEquals(2, ChargerDetails.saved(c).plugs.size)
        assertNull(ChargerDetails.saved(c).pence)
        assertFalse(ChargerDetails.saved(c).live)
    }

    // ---- Road closures. Shapes follow National Highways' published DATEX II format ----

    private val noon = java.time.Instant.parse("2026-12-24T12:00:00Z").toEpochMilli()

    private fun record(
        id: String,
        type: String,
        line: String,
        words: String = "",
        way: String = "",
        status: String = "active",
        start: String = "2026-12-24T11:00:00Z",
        end: String = "2026-12-24T11:15:00Z",
    ) =
        """{"sitRoadOrCarriagewayOrLaneManagement":{"idG":"$id","situationRecordVersionTime":"2026-12-24T11:30:00Z","validity":{"validityStatus":"$status","validityTimeSpecification":{"overallStartTime":"$start","overallEndTime":"$end"}},
        "roadOrCarriagewayOrLaneManagementType":{"value":"$type"},"generalPublicComment":[{"comment":{"values":[{"lang":"en","value":"$words"}]}}],"locationReference":{"locLinearLocation":{"gmlLineString":{"locGmlLineString":{"posList":"$line"}},
        "locSingleRoadLinearLocation":{"linearWithinLinearElement":[{"linearElement":{"locLinearElementByCode":{"roadName":"A1"}},"directionOnLinearSection":"$way"}]}}}}}"""

    private fun closures(planned: Boolean, vararg r: String) =
        Closures.parse(
            """{"D2Payload":{"situation":[{"idG":"S","situationRecord":[${r.joinToString(",")}]}]}}""",
            planned,
            noon,
        )

    private fun line(a: Double, b: Double, lon: Double = -1.5) =
        (0..10).joinToString(" ") { "${51 + (a + (b - a) * it / 10) / 111.195} $lon" }

    @Test
    fun readsClosures() {
        val c =
            closures(
                false,
                record("full", "roadClosed", line(20.0, 25.0)),
                record("lane", "laneClosures", line(1.0, 2.0), "Lane 2 closed"),
                record("over", "roadClosed", line(1.0, 2.0), status = "suspended"),
                """{"broken":1}""",
            )
        assertEquals(listOf("full", "lane"), c.map { it.id })
        assertTrue(c[0].full)
        assertFalse(c[1].full)
        assertEquals("A1", c[0].road)
        assertNull(c[0].end)
        assertEquals(11, c[0].stretches[0].points.size)
        assertFalse(
            closures(
                    false,
                    record(
                        "x",
                        "carriagewayClosures",
                        line(1.0, 2.0),
                        "M25 clockwise Jct 26 to Jct 27 lane 1 closure",
                    ),
                )[0]
                .full
        )
        fun planned(from: String) =
            closures(
                    true,
                    record(
                        "w",
                        "carriagewayClosures",
                        line(1.0, 2.0),
                        "A38 carriageway closure",
                        status = "planned",
                        start = from,
                        end = "2027-05-01T04:00:00Z",
                    ),
                )[0]
                .full
        assertFalse(planned("2026-03-27T21:00:00Z"))
        assertTrue(planned("2026-12-24T20:00:00Z"))
        assertTrue(planned("2026-12-24T11:30:00Z"))
        assertTrue(
            closures(true, record("ended", "roadClosed", line(1.0, 2.0), status = "active"))
                .isEmpty()
        )
    }

    @Test
    fun closureBlocksOnlyOurSide() {
        val r = road(100)
        val b =
            Closures.blocking(r, noon, closures(false, record("a", "roadClosed", line(20.0, 25.0))))
                .single()
        assertEquals(20.0, b.fromKm, 0.2)
        assertEquals(25.0, b.toKm, 0.2)
        assertTrue(
            Closures.blocking(r, noon, closures(false, record("b", "roadClosed", line(25.0, 20.0))))
                .isEmpty()
        )
        assertTrue(
            Closures.blocking(
                    r,
                    noon,
                    closures(false, record("d", "roadClosed", line(20.0, 25.0, -1.4985))),
                )
                .isEmpty()
        )
        assertTrue(
            Closures.blocking(
                    r,
                    noon,
                    closures(false, record("e", "roadClosed", line(20.0, 25.0))),
                    fromKm = 30.0,
                )
                .isEmpty()
        )
        assertTrue(
            Closures.blocking(
                    r,
                    noon,
                    closures(
                        false,
                        record(
                            "f",
                            "roadClosed",
                            line(20.0, 20.4, -1.49986),
                            "Exit slip road closed",
                        ),
                    ),
                )
                .isEmpty()
        )
    }

    @Test
    fun nightClosureCountsOnlyWhenWeGetThere() {
        val r = road(210) // 105 km/h, so 105 km is an hour away
        fun hit(from: String, to: String) =
            Closures.blocking(
                    r,
                    noon,
                    closures(
                        true,
                        record(
                            "n",
                            "carriagewayClosures",
                            line(105.0, 110.0),
                            status = "planned",
                            start = from,
                            end = to,
                        ),
                    ),
                )
                .size
        assertEquals(1, hit("2026-12-24T12:30:00Z", "2026-12-24T18:00:00Z"))
        assertEquals(0, hit("2026-12-24T21:00:00Z", "2026-12-25T05:00:00Z"))
        assertEquals(0, hit("2026-12-24T11:00:00Z", "2026-12-24T12:40:00Z"))
    }

    @Test
    fun warnsWhenThereIsNoWayRound() =
        kotlinx.coroutines.runBlocking {
            val r =
                Closures.around(
                        noon,
                        closures(false, record("a", "roadClosed", line(20.0, 25.0))),
                    ) {
                        listOf(road(100))
                    }
                    .single()
            assertTrue(r.shut)
            assertEquals("Closed ahead on A1", r.note)
        }

    /**
     * Shaped like a real "both directions" record: each piece has its own side and count of open
     * lanes.
     */
    @Test
    fun eachPieceIsJudgedAlone() {
        fun piece(
            l: String,
            open: Int,
            rel: String = "aligned",
            at: String = "A1 between J1 and J2",
        ) =
            """{"locLinearLocation":{"gmlLineString":{"locGmlLineString":{"posList":"$l"}},"supplementaryPositionalDescription":{"locationDescription":"$at","carriageway":[{"carriagewayExtensionG":{"impactOnCarriageway":{"numberOfOperationalLanes":$open}}}]}},"locSingleRoadLinearLocation":{"linearWithinLinearElement":[{"directionRelativeOnLinearSection":"$rel","linearElement":{"locLinearElementByCode":{"roadName":"A1"}}}]}}"""
        fun rec(words: String, vararg p: String) =
            closures(
                true,
                """{"x":{"idG":"p","situationRecordVersionTime":"2026-09-01T00:00:00Z","validity":{"validityStatus":"active","validityTimeSpecification":{"overallStartTime":"2026-08-01T00:00:00Z","overallEndTime":"2027-03-01T00:00:00Z"}},"roadOrCarriagewayOrLaneManagementType":{"value":"other"},"generalPublicComment":[{"comment":"$words"}],"locationReference":{"g":[${p.joinToString(",")}]}}}""",
            )
        val r = road(100)
        fun hit(c: List<Closure>) = Closures.blocking(r, noon, c)
        assertEquals(
            1,
            rec("A1 carriageway closure", piece(line(20.0, 21.0), 0)).size,
        ) // old but still running
        assertEquals(
            1,
            hit(
                    rec(
                        "A1 both directions carriageway closure",
                        piece(line(20.0, 21.0), 0),
                        piece(line(21.0, 21.05), 0),
                        piece(line(21.0, 20.0), 0),
                    )
                )
                .size,
        )
        assertTrue(
            hit(
                    rec(
                        "A1 both directions carriageway closure",
                        piece(line(20.0, 21.0), 2),
                        piece(line(21.0, 20.0), 0),
                    )
                )
                .isEmpty()
        )
        assertEquals(1, hit(rec("A1 road closure", piece(line(21.0, 20.0), 0, "both"))).size)
        assertTrue(
            hit(rec("A1 narrow lanes with speed restrictions", piece(line(20.0, 21.0), 0)))
                .isEmpty()
        )
        assertTrue(
            hit(
                    rec(
                        "A1 entry slip road closure",
                        piece(line(20.0, 20.4, -1.49986), 0, at = "A1 northbound access"),
                    )
                )
                .isEmpty()
        )
    }

    /**
     * Range at 70 mph in mild weather and 10 to 80 percent time must look like a real car, for
     * every one in the list.
     */
    @Test
    fun everyCarIsPlausible() {
        assertEquals(CARS.size, CARS.map { it.id }.toSet().size)
        assertEquals(CARS.size, CARS.map { it.name }.toSet().size)
        assertEquals("BYD Seal Excellence AWD", CARS[0].name)
        for (c in CARS) {
            val miles = c.usableKwh / c.kwhPerKm(112.65, 20.0) / 1.609344
            val min = c.minutes(10, 80, 350.0)
            println("%-46s %3.0f mi at 70 mph, 10-80%% in %.0f min".format(c.name, miles, min))
            assertTrue(c.name, miles in 95.0..400.0)
            assertTrue(c.name, min in 14.0..55.0)
        }
    }

    /**
     * Going north, services on the left are ours and services on the right are for the other side.
     */
    @Test
    fun servicesAcrossTheMotorway() {
        val north =
            Route((0..200).map { Pt(53.0 + it * 0.001, -2.4) }, emptyList(), 22.24 / 110 * 60)
        fun far(lon: Double) = Pt(53.1, lon).let { Pois.farSide(north, it, north.snap(it)) }
        assertTrue(far(-2.398))
        assertFalse(far(-2.402))
        assertFalse("a town a mile away is reached by a junction", far(-2.375))
        val slow = Route(north.points, emptyList(), 22.24 / 50 * 60)
        val p = Pt(53.1, -2.398)
        assertFalse("ordinary roads can turn right", Pois.farSide(slow, p, slow.snap(p)))
    }
}
