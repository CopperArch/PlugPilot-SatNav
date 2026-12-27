package uk.sealnav.data

import kotlin.math.roundToInt
import kotlinx.coroutines.CancellationException
import org.json.JSONArray
import org.json.JSONObject
import uk.sealnav.core.*

/** [through] marks a point that is only passed, where two parts of a long route join. */
data class Via(val pos: Pt, val heading: Double? = null, val through: Boolean = false)

data class Prefs(
    val tolls: Boolean = true,
    val motorways: Boolean = true,
    val ferries: Boolean = true,
)

/** Speed limit for a stretch ending at endKm. mph is 0 when unknown. */
data class Limit(val endKm: Double, val mph: Int)

object Routing {
    private const val VALHALLA = "https://valhalla1.openstreetmap.de"

    /**
     * TomTom when a key is set, because it knows live traffic. Otherwise, or if it fails, Valhalla.
     */
    suspend fun routes(
        vias: List<Via>,
        prefs: Prefs,
        key: String,
        alternatives: Int = 0,
    ): List<Route> {
        if (key.isNotBlank())
            try {
                return tomtom(vias, prefs, key, alternatives)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                /* free service below */
            }
        return Closures.around { avoid -> valhalla(vias, prefs, alternatives, avoid) }
    }

    // ---- Valhalla ----

    /** The public server refuses more than 1,500 km in one request, measured straight between the points. */
    private const val MOST_M = 1_350_000.0

    /** A route of any length: long ones are asked for in parts and joined. */
    suspend fun valhalla(
        vias: List<Via>,
        prefs: Prefs,
        alternatives: Int = 0,
        avoid: List<Pt> = emptyList(),
    ): List<Route> {
        val parts = parts(split(vias) { a, b -> skeleton(a, b) })
        if (parts.size == 1) return parseValhalla(ask(parts[0], prefs, alternatives, avoid))
        val trips = parts.map { JSONObject(ask(it, prefs, 0, avoid)).getJSONObject("trip") }
        return listOf(trip(join(trips, parts.map { it.last().through })))
    }

    /** Puts passing points into any single stretch too long for one request. */
    suspend fun split(vias: List<Via>, between: suspend (Pt, Pt) -> List<Pt>): List<Via> {
        val out = arrayListOf(vias[0])
        for (v in vias.drop(1)) {
            val a = out.last()
            if (metres(a.pos, v.pos) > MOST_M) {
                val line = between(a.pos, v.pos)
                var last = a.pos
                for (i in 1 until line.size - 1) {
                    // Far enough on, or the next point would be too far
                    if (metres(last, line[i]) < 900_000) continue
                    if (metres(line[i], v.pos) < 150_000) break
                    // Widely spaced points are a ferry or tunnel, not a road to stop on
                    if (metres(line[i - 1], line[i]) > 400 || metres(line[i], line[i + 1]) > 400)
                        continue
                    out.add(Via(line[i], bearing(line[i], line[i + 1]), through = true))
                    last = line[i]
                }
            }
            out.add(v)
        }
        return out
    }

    /** Groups the points into requests the server accepts; each starts where the last one ended. */
    fun parts(vias: List<Via>): List<List<Via>> {
        val out = ArrayList<List<Via>>()
        var part = arrayListOf(vias[0])
        var m = 0.0
        for (v in vias.drop(1)) {
            val d = metres(part.last().pos, v.pos)
            if (part.size > 1 && (m + d > MOST_M || part.last().through || part.size >= 18)) {
                out.add(part)
                part = arrayListOf(part.last())
                m = 0.0
            }
            part.add(v)
            m += d
        }
        out.add(part)
        return out
    }

    /** The rough line of a very long route, from the same provider's service without that limit. */
    private suspend fun skeleton(a: Pt, b: Pt): List<Pt> {
        val o =
            JSONObject(
                try {
                    Net.get(
                        "https://routing.openstreetmap.de/routed-car/route/v1/driving/${a.lon},${a.lat};${b.lon},${b.lat}?overview=full&geometries=polyline6&steps=false",
                        timeoutMs = 30000,
                        retries = 1,
                    )
                } catch (e: HttpError) {
                    if (e.code == 400) throw PlanError("No road route found to that place.")
                    throw e
                }
            )
        return Polyline.decode(o.getJSONArray("routes").getJSONObject(0).getString("geometry"))
    }

    /** One trip out of several. [passing] says, for each part, whether its end is only passed through. */
    fun join(trips: List<JSONObject>, passing: List<Boolean>): JSONObject {
        val legs = ArrayList<JSONObject>()
        var time = 0.0
        var toll = false
        var ferry = false
        trips.forEachIndexed { n, t ->
            val s = t.getJSONObject("summary")
            time += s.getDouble("time")
            toll = toll || s.optBoolean("has_toll")
            ferry = ferry || s.optBoolean("has_ferry")
            val l = t.getJSONArray("legs")
            for (i in 0 until l.length()) {
                val leg = l.getJSONObject(i)
                if (i == 0 && n > 0 && passing[n - 1]) legs[legs.lastIndex] = weld(legs.last(), leg)
                else legs.add(leg)
            }
        }
        return JSONObject()
            .put("legs", JSONArray(legs))
            .put(
                "summary",
                JSONObject().put("time", time).put("has_toll", toll).put("has_ferry", ferry),
            )
    }

    /** Two legs as one, without the arriving and setting off in the middle. */
    private fun weld(a: JSONObject, b: JSONObject): JSONObject {
        val line = Polyline.decode(a.getString("shape"))
        val more = Polyline.decode(b.getString("shape"))
        val m = JSONArray()
        val x = a.getJSONArray("maneuvers")
        for (i in 0 until x.length()) if (x.getJSONObject(i).getInt("type") !in 4..6) m.put(x.getJSONObject(i))
        val y = b.getJSONArray("maneuvers")
        for (i in 0 until y.length()) {
            val o = y.getJSONObject(i)
            if (o.getInt("type") in 1..3 && m.length() > 0) {
                val p = m.getJSONObject(m.length() - 1)
                p.put("time", p.getDouble("time") + o.getDouble("time"))
            } else m.put(o.put("begin_shape_index", o.getInt("begin_shape_index") + line.size - 1))
        }
        return JSONObject().put("shape", Polyline.encode(line + more.drop(1))).put("maneuvers", m)
    }

    private suspend fun ask(
        vias: List<Via>,
        prefs: Prefs,
        alternatives: Int,
        avoid: List<Pt>,
    ): String {
        val loc = JSONArray()
        vias.forEach { v ->
            loc.put(
                JSONObject()
                    .put("lat", v.pos.lat)
                    .put("lon", v.pos.lon)
                    .put("type", "break")
                    .apply {
                        if (v.heading != null)
                            put("heading", v.heading.roundToInt() % 360)
                                .put("heading_tolerance", 60)
                    }
            )
        }
        val auto = JSONObject()
        if (!prefs.tolls) auto.put("use_tolls", 0)
        if (!prefs.motorways) auto.put("use_highways", 0)
        if (!prefs.ferries) auto.put("use_ferry", 0)
        val q =
            JSONObject()
                .put("locations", loc)
                .put("costing", "auto")
                .put("costing_options", JSONObject().put("auto", auto))
                .put("units", "kilometers")
                .put("language", "en-GB")
        if (avoid.isNotEmpty())
            q.put(
                "exclude_locations",
                JSONArray(avoid.map { JSONObject().put("lat", it.lat).put("lon", it.lon) }),
            )
        if (alternatives > 0 && vias.size == 2) q.put("alternates", alternatives)
        val text =
            try {
                Net.get("$VALHALLA/route", q.toString())
            } catch (e: HttpError) {
                if (e.code == 400) throw PlanError("No road route found to that place.")
                else throw e
            }
        return text
    }

    fun parseValhalla(json: String): List<Route> {
        val o = JSONObject(json)
        val trips = arrayListOf(o.getJSONObject("trip"))
        o.optJSONArray("alternates")?.let { a ->
            for (i in 0 until a.length()) trips.add(a.getJSONObject(i).getJSONObject("trip"))
        }
        return trips.map { trip(it) }
    }

    private class Raw(
        val turn: Turn,
        val text: String,
        val road: String,
        val index: Int,
        val minutes: Double,
        val rb: Int,
        val exit: String,
        val toward: String,
        val main: String = road,
    )

    private fun trip(t: JSONObject): Route {
        val pts = ArrayList<Pt>()
        val raws = ArrayList<Raw>()
        val ends = ArrayList<Int>()
        val legs = t.getJSONArray("legs")
        for (l in 0 until legs.length()) {
            val leg = legs.getJSONObject(l)
            val shape = Polyline.decode(leg.getString("shape"))
            val base = if (pts.isEmpty()) 0 else pts.size - 1
            pts.addAll(if (pts.isEmpty()) shape else shape.drop(1))
            val m = leg.getJSONArray("maneuvers")
            for (i in 0 until m.length()) {
                val x = m.getJSONObject(i)
                val type = x.getInt("type")
                val last = l == legs.length() - 1
                if (type == 27 && raws.isNotEmpty() && raws.last().turn == Turn.ROUNDABOUT) {
                    // The exit is part of the roundabout instruction already given
                    val r = raws.removeAt(raws.lastIndex)
                    raws.add(
                        Raw(
                            r.turn,
                            r.text,
                            streets(x).ifEmpty { r.road },
                            r.index,
                            r.minutes + x.getDouble("time") / 60,
                            r.rb,
                            r.exit,
                            r.toward,
                            r.main,
                        )
                    )
                    continue
                }
                if (type in 1..3 && l > 0) { // leaving a charger
                    raws.add(
                        Raw(
                            Turn.DEPART,
                            x.str("instruction"),
                            streets(x),
                            base,
                            x.getDouble("time") / 60,
                            0,
                            "",
                            "",
                        )
                    )
                    continue
                }
                val sign = x.optJSONObject("sign")
                raws.add(
                    Raw(
                        turn(type, last),
                        if (type in 4..6 && !last) "Arrive at your charging stop"
                        else x.str("instruction"),
                        streets(x),
                        base + x.getInt("begin_shape_index"),
                        x.getDouble("time") / 60,
                        x.optInt("roundabout_exit_count"),
                        signText(sign, "exit_number_elements"),
                        signText(sign, "exit_toward_elements"),
                        mainRoad(x),
                    )
                )
            }
            if (l < legs.length() - 1) ends.add(pts.size - 1)
        }
        val s = t.getJSONObject("summary")
        return build(
            pts,
            raws,
            s.getDouble("time") / 60,
            0,
            emptyList(),
            ends,
            false,
            s.optBoolean("has_toll"),
            s.optBoolean("has_ferry"),
        )
    }

    private fun build(
        pts: List<Pt>,
        raws: List<Raw>,
        minutes: Double,
        delay: Int,
        jams: List<Triple<Int, Int, Pair<Int, Int>>>,
        ends: List<Int>,
        live: Boolean,
        toll: Boolean,
        ferry: Boolean,
    ): Route {
        val cum = DoubleArray(pts.size)
        for (i in 1 until pts.size) cum[i] = cum[i - 1] + metres(pts[i - 1], pts[i]) / 1000
        fun at(i: Int) = cum[i.coerceIn(0, cum.lastIndex)]
        return Route(
            pts,
            raws.map {
                Step(
                    it.turn,
                    it.text,
                    it.road,
                    at(it.index),
                    it.minutes,
                    it.rb,
                    it.exit,
                    it.toward,
                    it.main,
                )
            },
            minutes,
            delay,
            jams.map { (a, b, s) -> Jam(at(a), at(b), s.first, s.second) },
            ends,
            live,
            toll,
            ferry,
        )
    }

    private val EURO = Regex("E ?\\d+")
    private val NUMBER = Regex("\\b([AMB]\\d+(?:\\(M\\))?)")

    /** Road names as signed in the UK, which leaves out European route numbers. */
    private fun names(x: JSONObject, k: String): List<String> =
        x.optJSONArray(k)
            ?.let { a -> (0 until a.length()).map { a.getString(it) } }
            ?.filterNot { EURO.matches(it) } ?: emptyList()

    private fun streets(x: JSONObject) =
        names(x, "begin_street_names")
            .ifEmpty { names(x, "street_names") }
            .take(2)
            .joinToString(" / ")

    /** The road most of this step is on. */
    private fun mainRoad(x: JSONObject): String {
        val n = names(x, "street_names")
        return n.lastOrNull { NUMBER.containsMatchIn(it) }
            ?: NUMBER.findAll(x.str("instruction")).lastOrNull()?.value
            ?: n.lastOrNull()
            ?: ""
    }

    private fun signText(s: JSONObject?, k: String): String {
        val a = s?.optJSONArray(k) ?: return ""
        return (0 until minOf(3, a.length())).joinToString(", ") { a.getJSONObject(it).str("text") }
    }

    private fun turn(t: Int, last: Boolean) =
        when (t) {
            1,
            2,
            3 -> Turn.DEPART
            4,
            5,
            6 -> if (last) Turn.ARRIVE else Turn.WAYPOINT
            9 -> Turn.SLIGHT_RIGHT
            10 -> Turn.RIGHT
            11 -> Turn.SHARP_RIGHT
            12,
            13 -> Turn.UTURN
            14 -> Turn.SHARP_LEFT
            15 -> Turn.LEFT
            16 -> Turn.SLIGHT_LEFT
            18 -> Turn.KEEP_RIGHT
            19 -> Turn.KEEP_LEFT
            20 -> Turn.EXIT_RIGHT
            21 -> Turn.EXIT_LEFT
            23 -> Turn.KEEP_RIGHT
            24 -> Turn.KEEP_LEFT
            25,
            37,
            38 -> Turn.MERGE
            26,
            27 -> Turn.ROUNDABOUT
            28,
            29 -> Turn.FERRY
            else -> Turn.STRAIGHT
        }

    /** Heights above sea level, evenly spaced along the route. */
    suspend fun heights(r: Route): List<Double> {
        val n = r.km.roundToInt().coerceIn(2, 99)
        val pts = (0..n).map { r.pointAt(r.km * it / n) }
        val f = java.util.Locale.ROOT
        val h =
            JSONObject(
                    Net.get(
                        "https://api.open-meteo.com/v1/elevation?latitude=${pts.joinToString(",") { "%.4f".format(f, it.lat) }}&longitude=${pts.joinToString(",") { "%.4f".format(f, it.lon) }}",
                        timeoutMs = 4000,
                        retries = 0,
                    )
                )
                .getJSONArray("elevation")
        val out = ArrayList<Double>()
        for (i in 0 until h.length()) out.add(
            if (h.isNull(i)) out.lastOrNull() ?: 0.0 else h.getDouble(i)
        )
        return out
    }

    /** Speed limits for a stretch of the route, at most 150 km. */
    suspend fun limits(r: Route, fromKm: Double, toKm: Double): List<Limit> {
        val pts = r.slice(fromKm, minOf(toKm, fromKm + 150, r.km))
        if (pts.size < 2) return emptyList()
        val q =
            JSONObject()
                .put("encoded_polyline", Polyline.encode(pts))
                .put("shape_match", "walk_or_snap")
                .put("costing", "auto")
                .put("units", "kilometers")
                .put(
                    "filters",
                    JSONObject()
                        .put("action", "include")
                        .put("attributes", JSONArray(listOf("edge.speed_limit", "edge.length"))),
                )
        return parseLimits(
            Net.get("$VALHALLA/trace_attributes", q.toString(), timeoutMs = 25000, retries = 1),
            fromKm,
            metricSigns(pts[0]),
        )
    }

    private fun metricSigns(p: Pt) =
        country(Pois.countryAt(p) ?: Store.settings.value.home).metric

    /** The limit on the road just driven, mph, when no route is running. 0 when unknown. */
    suspend fun limitHere(track: List<Pt>): Int {
        val q =
            JSONObject()
                .put("encoded_polyline", Polyline.encode(track))
                .put("shape_match", "map_snap")
                .put("costing", "auto")
                .put("units", "kilometers")
                .put(
                    "filters",
                    JSONObject()
                        .put("action", "include")
                        .put("attributes", JSONArray(listOf("edge.speed_limit", "edge.length"))),
                )
        return parseLimits(
                Net.get("$VALHALLA/trace_attributes", q.toString(), timeoutMs = 8000, retries = 0),
                0.0,
                metricSigns(track.last()),
            )
            .lastOrNull()
            ?.mph ?: 0
    }

    fun parseLimits(json: String, fromKm: Double, metric: Boolean = false): List<Limit> {
        val e = JSONObject(json).getJSONArray("edges")
        var at = fromKm
        val out = ArrayList<Limit>()
        for (i in 0 until e.length()) {
            val x = e.getJSONObject(i)
            at += x.getDouble("length")
            val v = x.opt("speed_limit")
            val raw = if (v is Number) v.toDouble() / 1.609344 else 0.0
            // UK signs are in fives of miles; elsewhere the exact figure turns back into kilometres
            val mph =
                (if (metric) raw.roundToInt() else (raw / 5).roundToInt() * 5).let {
                    if (it in 5..(if (metric) 90 else 70)) it else 0
                }
            if (out.isNotEmpty() && out.last().mph == mph) out[out.lastIndex] = Limit(at, mph)
            else out.add(Limit(at, mph))
        }
        return out
    }

    // ---- TomTom ----

    suspend fun tomtom(
        vias: List<Via>,
        prefs: Prefs,
        key: String,
        alternatives: Int = 0,
    ): List<Route> {
        val path = vias.joinToString(":") { "${it.pos.lat},${it.pos.lon}" }
        val avoid =
            (if (prefs.tolls) "" else "&avoid=tollRoads") +
                (if (prefs.motorways) "" else "&avoid=motorways") +
                (if (prefs.ferries) "" else "&avoid=ferries")
        val head = vias[0].heading?.let { "&vehicleHeading=${it.roundToInt() % 360}" } ?: ""
        val alt = if (alternatives > 0 && vias.size == 2) "&maxAlternatives=$alternatives" else ""
        return parseTomTom(
            Net.get(
                "https://api.tomtom.com/routing/1/calculateRoute/$path/json?traffic=true&travelMode=car&routeType=fastest" +
                    "&instructionsType=text&language=en-GB&sectionType=traffic&sectionType=tollRoad&sectionType=ferry$avoid$head$alt&key=${Net.enc(key)}"
            )
        )
    }

    fun parseTomTom(json: String): List<Route> {
        val a = JSONObject(json).getJSONArray("routes")
        return (0 until a.length()).map { tomtomRoute(a.getJSONObject(it)) }
    }

    private fun tomtomRoute(r: JSONObject): Route {
        val pts = ArrayList<Pt>()
        val ends = ArrayList<Int>()
        val legs = r.getJSONArray("legs")
        for (l in 0 until legs.length()) {
            val p = legs.getJSONObject(l).getJSONArray("points")
            for (i in 0 until p.length()) p.getJSONObject(i).let {
                pts.add(Pt(it.getDouble("latitude"), it.getDouble("longitude")))
            }
            if (l < legs.length() - 1) ends.add(pts.size - 1)
        }
        val s = r.getJSONObject("summary")
        val total = s.getDouble("travelTimeInSeconds") / 60
        val ins = r.optJSONObject("guidance")?.optJSONArray("instructions") ?: JSONArray()
        val raws = ArrayList<Raw>()
        for (i in 0 until ins.length()) {
            val x = ins.getJSONObject(i)
            val t = x.optDouble("travelTimeInSeconds", 0.0) / 60
            val next =
                if (i + 1 < ins.length())
                    ins.getJSONObject(i + 1).optDouble("travelTimeInSeconds", 0.0) / 60
                else total
            val roads = x.optJSONArray("roadNumbers")
            val num = if (roads != null && roads.length() > 0) roads.getString(0) else ""
            val turn = tomtomTurn(x.str("maneuver"))
            if (
                x.str("maneuver") == "FOLLOW"
            ) { // no action needed: give its time to the step before
                raws.removeLastOrNull()?.let { q ->
                    raws.add(
                        Raw(
                            q.turn,
                            q.text,
                            q.road,
                            q.index,
                            q.minutes + maxOf(0.0, next - t),
                            q.rb,
                            q.exit,
                            q.toward,
                        )
                    )
                }
                continue
            }
            raws.add(
                Raw(
                    turn,
                    x.str("message").replace(Regex("<[^>]+>"), ""),
                    listOf(num, x.str("street"))
                        .filter { it.isNotEmpty() }
                        .distinct()
                        .joinToString(" / "),
                    x.optInt("pointIndex"),
                    maxOf(0.0, next - t),
                    x.str("roundaboutExitNumber").toIntOrNull() ?: 0,
                    x.str("exitNumber"),
                    x.str("signpostText"),
                )
            )
        }
        val sec = r.optJSONArray("sections") ?: JSONArray()
        val jams = ArrayList<Triple<Int, Int, Pair<Int, Int>>>()
        var toll = false
        var ferry = false
        for (i in 0 until sec.length()) {
            val x = sec.getJSONObject(i)
            when (x.str("sectionType")) {
                "TRAFFIC" -> {
                    val mag = x.optInt("magnitudeOfDelay")
                    val delay = x.optInt("delayInSeconds") / 60
                    if (mag > 0)
                        jams.add(
                            Triple(
                                x.getInt("startPointIndex"),
                                x.getInt("endPointIndex"),
                                minOf(mag, 3) to delay,
                            )
                        )
                }
                "TOLL_ROAD" -> toll = true
                "FERRY" -> ferry = true
            }
        }
        return build(
            pts,
            raws,
            total,
            s.optInt("trafficDelayInSeconds") / 60,
            jams,
            ends,
            true,
            toll,
            ferry,
        )
    }

    private fun tomtomTurn(m: String) =
        when (m) {
            "ARRIVE",
            "ARRIVE_LEFT",
            "ARRIVE_RIGHT" -> Turn.ARRIVE
            "WAYPOINT_REACHED",
            "WAYPOINT_LEFT",
            "WAYPOINT_RIGHT" -> Turn.WAYPOINT
            "DEPART" -> Turn.DEPART
            "TURN_LEFT" -> Turn.LEFT
            "TURN_RIGHT" -> Turn.RIGHT
            "BEAR_LEFT" -> Turn.SLIGHT_LEFT
            "BEAR_RIGHT" -> Turn.SLIGHT_RIGHT
            "KEEP_LEFT" -> Turn.KEEP_LEFT
            "KEEP_RIGHT" -> Turn.KEEP_RIGHT
            "SHARP_LEFT" -> Turn.SHARP_LEFT
            "SHARP_RIGHT" -> Turn.SHARP_RIGHT
            "MAKE_UTURN",
            "TRY_MAKE_UTURN" -> Turn.UTURN
            "ROUNDABOUT_CROSS",
            "ROUNDABOUT_LEFT",
            "ROUNDABOUT_RIGHT",
            "ROUNDABOUT_BACK" -> Turn.ROUNDABOUT
            "TAKE_EXIT",
            "MOTORWAY_EXIT_LEFT" -> Turn.EXIT_LEFT
            "MOTORWAY_EXIT_RIGHT" -> Turn.EXIT_RIGHT
            "ENTER_MOTORWAY",
            "ENTER_FREEWAY",
            "ENTER_HIGHWAY" -> Turn.MERGE
            "TAKE_FERRY" -> Turn.FERRY
            else -> Turn.STRAIGHT
        }

    // ---- Weather ----

    suspend fun conditions(r: Route): Conditions {
        val pts = listOf(0.0, 0.5, 1.0).map { r.pointAt(r.km * it) }
        val f = java.util.Locale.ROOT
        val url =
            "https://api.open-meteo.com/v1/forecast?latitude=${pts.joinToString(",") { "%.3f".format(f, it.lat) }}&longitude=${pts.joinToString(",") { "%.3f".format(f, it.lon) }}&current=temperature_2m,wind_speed_10m,wind_direction_10m"
        return parseWeather(Net.get(url, timeoutMs = 5000, retries = 0))
    }

    fun parseWeather(json: String): Conditions {
        val a = JSONArray(json)
        val c = (0 until a.length()).map { a.getJSONObject(it).getJSONObject("current") }
        val u =
            c.sumOf {
                it.getDouble("wind_speed_10m") *
                    Math.sin(Math.toRadians(it.getDouble("wind_direction_10m")))
            } / c.size
        val v =
            c.sumOf {
                it.getDouble("wind_speed_10m") *
                    Math.cos(Math.toRadians(it.getDouble("wind_direction_10m")))
            } / c.size
        return Conditions(
            c.sumOf { it.getDouble("temperature_2m") } / c.size,
            Math.hypot(u, v),
            (Math.toDegrees(Math.atan2(u, v)) + 360) % 360,
            true,
        )
    }
}
