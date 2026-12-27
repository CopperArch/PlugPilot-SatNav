package uk.sealnav.nav

import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.max
import kotlinx.coroutines.*
import uk.sealnav.core.*
import uk.sealnav.data.*

/** A route that can be driven: road, charging stops and the energy they are based on. */
class Trip(
    val dest: Place,
    val route: Route,
    val plan: Plan,
    val energy: EnergyProfile,
    val cond: Conditions,
    val startSoc: Double,
    val car: Car,
    val heights: List<Double> = emptyList(),
) {
    val driveMin
        get() = route.minutes

    val totalMin
        get() = route.minutes + plan.chargeMin + plan.stops.size * Planner.STOP_OVERHEAD

    /** Expected battery at a distance along the route. */
    fun socAt(km: Double): Double {
        var soc = startSoc
        var from = 0.0
        plan.stops.forEachIndexed { i, s ->
            val end = route.legEnds[i]
            if (km <= end) return soc - energy.between(from, km) / car.usableKwh * 100
            soc = s.leave.toDouble()
            from = end
        }
        return soc - energy.between(from, km) / car.usableKwh * 100
    }
}

/**
 * One choice on the preview screen. [trip] is filled in once its charging stops are confirmed on
 * real roads.
 */
class Option(
    val route: Route,
    val draft: Plan,
    val energy: EnergyProfile,
    val cond: Conditions,
    val sites: List<Site>,
    val heights: List<Double>,
    val trip: Trip?,
) {
    val totalMin
        get() =
            trip?.totalMin
                ?: (route.minutes +
                    draft.chargeMin +
                    draft.stops.size * Planner.STOP_OVERHEAD +
                    draft.sites.sumOf { it.offMin * 2 })

    val stops
        get() = trip?.plan?.stops ?: draft.stops
}

object TripPlanner {
    suspend fun options(
        from: Pt,
        heading: Double?,
        dest: Place,
        soc: Double,
        s: Settings,
        alternatives: Int = 2,
    ): List<Option> = coroutineScope {
        if (metres(from, dest.pos) < 40) throw PlanError("You're already there.")
        runCatching { withTimeoutOrNull(10_000) { Closures.refresh() } }
            .onFailure { if (it is CancellationException) throw it }
        val routes =
            Routing.routes(
                listOf(Via(from, heading), Via(dest.pos)),
                prefs(s),
                s.tomtomKey,
                alternatives,
            )
        val weather = async {
            runCatching { Routing.conditions(routes[0]) }.getOrDefault(Conditions())
        }
        val live = async {
            runCatching { Pois.live(routes[0], s.ocmKey) }.getOrDefault(emptyList())
        }
        val hs = routes.map { r ->
            async { runCatching { Routing.heights(r) }.getOrDefault(emptyList()) }
        }
        val cond = weather.await()
        val extra = live.await()
        val found =
            routes
                .mapIndexed { i, r ->
                    val h = hs[i].await()
                    withContext(Dispatchers.Default) {
                        val e = EnergyProfile.of(r, s.car, cond, s.factor, h)
                        val direct =
                            Planner.plan(
                                s.car,
                                r.km,
                                e,
                                soc.toInt(),
                                emptyList(),
                                s.reserve,
                                s.arriveMin,
                            )
                        val sites =
                            if (direct != null) emptyList()
                            else Planner.thin(Pois.along(r, s, extra), s.car, s.preferred)
                        val p = direct ?: solve(r, e, soc, sites, s, cond)
                        if (p == null) null else Option(r, p, e, cond, sites, h, null)
                    }
                }
                .filterNotNull()
                .sortedBy { it.totalMin }
        if (found.isEmpty()) {
            val near = Pois.nearest(from, s, 1).firstOrNull()
            throw PlanError(
                "No safe plan from ${soc.toInt()}%. " +
                    if (near != null)
                        "Charge first at ${near.title}, ${miles(metres(from, near.pos))} away."
                    else "Charge before setting off."
            )
        }
        val out = ArrayList<Option>()
        for ((i, o) in found.withIndex()) out.add(
            if (i == 0 || o.draft.stops.isEmpty()) confirm(from, heading, dest, soc, s, o) else o
        )
        out
    }

    fun prefs(s: Settings) = Prefs(!s.avoidTolls, !s.avoidMotorways, !s.avoidFerries)

    /** Falls back to a slimmer safety margin only when nothing meets the driver's own. */
    private fun solve(
        r: Route,
        e: EnergyProfile,
        soc: Double,
        sites: List<Site>,
        s: Settings,
        cond: Conditions,
    ): Plan? =
        Planner.plan(
            s.car,
            r.km,
            e,
            soc.toInt(),
            sites,
            s.reserve,
            s.arriveMin,
            cond.tempC,
            s.factor,
            s.preferred,
        )
            ?: Planner.plan(
                s.car,
                r.km,
                e,
                soc.toInt(),
                sites,
                minOf(5, s.reserve),
                minOf(10, s.arriveMin),
                cond.tempC,
                s.factor,
                s.preferred,
            )

    /**
     * Drives the plan on real roads. If that turns out longer than expected, a charger is probably
     * on the far side of a dual carriageway, so its true detour is measured and the plan is made
     * again.
     */
    suspend fun confirm(
        from: Pt,
        heading: Double?,
        dest: Place,
        soc: Double,
        s: Settings,
        o: Option,
    ): Option {
        if (o.trip != null) return o
        if (o.draft.stops.isEmpty())
            return Option(
                o.route,
                o.draft,
                o.energy,
                o.cond,
                o.sites,
                o.heights,
                Trip(dest, o.route, o.draft, o.energy, o.cond, soc, s.car, o.heights),
            )
        var sites = o.sites
        // Some sites on the far side can be reached from a junction. Check the ones that would
        // help.
        repeat(2) {
            val hopeful = sites.map {
                if (it.farSide && !it.measured) it.copy(offKm = 0.3, offMin = 1.0) else it
            }
            val wanted =
                withContext(Dispatchers.Default) {
                        solve(o.route, o.energy, soc, hopeful, s, o.cond)
                    }
                    ?.sites
                    .orEmpty()
                    .filter { it.farSide && !it.measured }
                    .map { it.charger }
            if (wanted.isEmpty()) return@repeat
            val real = measure(o.route, sites.filter { it.charger in wanted }.toSet(), s)
            sites = sites.map { x -> real[x] ?: x }
        }
        var plan =
            withContext(Dispatchers.Default) { solve(o.route, o.energy, soc, sites, s, o.cond) }
                ?: o.draft
        var best: Option? = null
        for (round in 1..ROUNDS) {
            val trip = withStops(from, heading, dest, soc, s, plan.stops, o.cond, o.heights)
            // Distance always. Time only without live traffic, which changes it on its own. Leaving
            // and rejoining a motorway costs about five minutes.
            val extraKm = (trip?.route?.km ?: 0.0) - o.route.km
            val extraMin =
                if (s.tomtomKey.isEmpty()) (trip?.route?.minutes ?: 0.0) - o.route.minutes else 0.0
            val stops = plan.stops.size
            val asExpected =
                trip != null &&
                    extraKm < plan.sites.sumOf { it.offKm * 2 } + 2.5 + stops &&
                    extraMin < plan.sites.sumOf { it.offMin * 2 } + 4 + stops * 5
            if (trip != null) {
                val now = Option(o.route, plan, o.energy, o.cond, sites, o.heights, trip)
                if (asExpected) return now
                if (best == null || now.totalMin < best.totalMin) best = now
            }
            if (round == ROUNDS || plan.sites.all { it.measured }) break
            val real = measure(o.route, withNeighbours(plan.sites, sites), s)
            sites = sites.map { x -> real[x] ?: x }
            plan =
                withContext(Dispatchers.Default) { solve(o.route, o.energy, soc, sites, s, o.cond) }
                    ?: break
        }
        return best ?: throw PlanError("No safe plan found. Charge before setting off.")
    }

    private const val ROUNDS = 4

    /**
     * The planned chargers and the nearest others to each: the likely picks if one falls through.
     */
    private fun withNeighbours(planned: List<Site>, all: List<Site>): Set<Site> {
        val open = all.filter { !it.measured }
        return planned
            .flatMap { p -> listOf(p) + open.sortedBy { abs(it.alongKm - p.alongKm) }.take(1) }
            .toSet()
    }

    /** True distance and time added by each charger. One request visits up to five of them. */
    private suspend fun measure(r: Route, all: Set<Site>, s: Settings): Map<Site, Site> =
        coroutineScope {
            all.filter { !it.measured }
                .chunked(5)
                .map { async { measureFew(r, it, s) } }
                .awaitAll()
                .fold(emptyMap()) { a, b -> a + b }
        }

    private suspend fun measureFew(r: Route, part: List<Site>, s: Settings): Map<Site, Site> {
        val out = HashMap<Site, Site>()
        run {
            fun a(x: Site) = max(0.0, x.alongKm - 4)
            fun b(x: Site) = minOf(r.km, x.alongKm + 4)
            try {
                // Always the free router: this is a road-shape question, so it needn't spend
                // traffic quota
                val d =
                    Routing.valhalla(
                            part.flatMap { x ->
                                listOf(
                                    Via(r.pointAt(a(x)), r.bearingAt(a(x))),
                                    Via(x.charger.pos),
                                    Via(r.pointAt(b(x)), r.bearingAt(b(x))),
                                )
                            },
                            prefs(s),
                        )[0]
                part.forEachIndexed { i, x ->
                    val start = if (i == 0) 0.0 else d.legEnds[i * 3 - 1]
                    val end = d.legEnds[i * 3 + 1]
                    out[x] =
                        x.copy(
                            offKm = max(0.1, end - start - (b(x) - a(x))) / 2,
                            offMin =
                                max(
                                    0.5,
                                    d.minutesAt(end) -
                                        d.minutesAt(start) -
                                        (r.minutesAt(b(x)) - r.minutesAt(a(x))),
                                ) / 2,
                            measured = true,
                        )
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: PlanError) {
                part.forEach { out[it] = it.copy(offKm = 40.0, offMin = 60.0, measured = true) }
            } // no road in
            catch (e: Exception) {
                part.forEach { out[it] = it.copy(measured = true) }
            }
        }
        return out
    }

    /** A trip through known stops. Null when the battery can't cover it. */
    suspend fun withStops(
        from: Pt,
        heading: Double?,
        dest: Place,
        soc: Double,
        s: Settings,
        stops: List<Stop>,
        cond: Conditions,
        heights: List<Double>? = null,
    ): Trip? {
        val r =
            Routing.routes(
                    listOf(Via(from, heading)) + stops.map { Via(it.charger.pos) } + Via(dest.pos),
                    prefs(s),
                    s.tomtomKey,
                )[0]
        val h = heights ?: runCatching { Routing.heights(r) }.getOrDefault(emptyList())
        return withContext(Dispatchers.Default) { fit(r, dest, soc, s, stops, cond, h) }
    }

    fun fit(
        r: Route,
        dest: Place,
        soc: Double,
        s: Settings,
        stops: List<Stop>,
        cond: Conditions,
        heights: List<Double>,
    ): Trip? {
        val e = EnergyProfile.of(r, s.car, cond, s.factor, heights)
        var a = 0.0
        val legs = r.legEnds.map { b -> e.between(a, b).also { a = b } }
        if (legs.size != stops.size + 1) return null
        val p =
            Planner.refit(s.car, soc, stops, legs, s.reserve, s.arriveMin, cond.tempC)
                ?: return null
        return Trip(dest, r, p, e, cond, soc, s.car, heights)
    }
}

/** Road distances for the screen: yards then miles, or metres then kilometres. */
fun miles(m: Double): String {
    if (Units.metric)
        return when {
            m < 9 -> "Now"
            m < 950 -> "${(ceil(m / 10) * 10).toInt()} m"
            m < 9950 -> "%.1f km".format(java.util.Locale.UK, m / 1000)
            else -> "${Math.round(m / 1000)} km"
        }
    val mi = m / 1609.344
    return when {
        m < 9 -> "Now"
        mi < 0.19 -> "${(ceil(m * 1.09361 / 10) * 10).toInt()} yd"
        mi < 9.95 -> "%.1f mi".format(java.util.Locale.UK, mi)
        else -> "${Math.round(mi)} mi"
    }
}

fun duration(min: Double): String {
    val m = Math.round(min).toInt().coerceAtLeast(0)
    return if (m < 60) "$m min" else if (m % 60 == 0) "${m / 60} h" else "${m / 60} h ${m % 60} min"
}
