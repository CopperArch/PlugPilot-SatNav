package uk.sealnav.core

import kotlin.math.*

data class Charger(
    val name: String,
    val pos: Pt,
    val kw: Double,
    val stalls: Int,
    val operator: String,
    val address: String = "",
    /** Names of its live data files, and its plugs as type:kW:count. */
    val live: List<String> = emptyList(),
    val plugs: String = "",
    /** Two-letter country code. */
    val country: String = "GB",
    /** P pay on the spot, M membership or app needed, empty when not known. */
    val pay: String = "",
) {
    val id
        get() = "%.4f,%.4f".format(java.util.Locale.ROOT, pos.lat, pos.lon)

    val title
        get() =
            if (operator.isBlank() || name.contains(operator, true)) name else "$operator · $name"
}

/** A charger beside a route. offKm and offMin are one way: leaving the route, then coming back. */
data class Site(
    val charger: Charger,
    val alongKm: Double,
    val offKm: Double,
    val offMin: Double = offKm * 1.6,
    val measured: Boolean = false,
    /** Probably serves the other carriageway; offKm and offMin allow for turning round. */
    val farSide: Boolean = false,
)

data class Stop(val charger: Charger, val arrive: Int, val leave: Int, val minutes: Int)

data class Plan(
    val stops: List<Stop>,
    val arrivePercent: Int,
    val chargeMin: Int,
    val sites: List<Site>,
)

object Planner {
    /** Finding the bay, plugging in and paying. */
    const val STOP_OVERHEAD = 5.0

    private fun waitRisk(stalls: Int) =
        when {
            stalls <= 1 -> 9.0
            stalls == 2 -> 5.0
            stalls <= 4 -> 2.0
            else -> 0.0
        }

    /** The best few chargers in each stretch of road, so long trips plan in milliseconds. */
    fun thin(
        all: List<Site>,
        car: Car,
        preferred: Set<String> = emptySet(),
        bucketKm: Double = 14.0,
        keep: Int = 3,
    ): List<Site> =
        all.groupBy { (it.alongKm / bucketKm).toInt() }
            .flatMap { (_, g) ->
                g.sortedBy { cost(it, car, preferred) }.take(keep)
            }
            .sortedBy { it.alongKm }

    private fun cost(s: Site, car: Car, preferred: Set<String>) =
        car.minutes(15, 65, s.charger.kw) + s.offMin * 2 + waitRisk(s.charger.stalls) -
            (if (s.charger.operator in preferred) 8 else 0)

    /**
     * Quickest door to door plan over (charger, battery percent). Null if no safe plan exists.
     * reserve is the least battery allowed at any charger, arriveMin at the destination.
     */
    fun plan(
        car: Car,
        routeKm: Double,
        use: EnergyProfile,
        startSoc: Int,
        chargers: List<Site>,
        reserve: Int = 10,
        arriveMin: Int = 10,
        tempC: Double = 15.0,
        factor: Double = 1.0,
        preferred: Set<String> = emptySet(),
    ): Plan? {
        val sites =
            chargers.filter { it.alongKm > 0.0 && it.alongKm < routeKm }.sortedBy { it.alongKm }
        val n = sites.size
        val pos =
            DoubleArray(n + 2) {
                if (it == 0) 0.0 else if (it == n + 1) routeKm else sites[it - 1].alongKm
            }
        val kwh = DoubleArray(n + 2) { use.kwhAt(pos[it]) }
        val offKwh =
            DoubleArray(n + 2) {
                if (it == 0 || it == n + 1) 0.0
                else sites[it - 1].offKm * car.kwhPerKm(45.0, tempC) * factor
            }
        val offMin =
            DoubleArray(n + 2) { if (it == 0 || it == n + 1) 0.0 else sites[it - 1].offMin }
        val fixed =
            DoubleArray(n + 2) {
                if (it == 0 || it == n + 1) 0.0
                else
                    STOP_OVERHEAD + waitRisk(sites[it - 1].charger.stalls) -
                        (if (sites[it - 1].charger.operator in preferred) 6.0 else 0.0)
            }
        // Minutes to charge one percent, by site and level
        val perPct =
            Array(n + 2) { i ->
                if (i == 0 || i == n + 1) DoubleArray(0)
                else DoubleArray(100) { car.minutes(it, it + 1, sites[i - 1].charger.kw, tempC) }
            }
        // Driving time along the route is the same for every plan, so only extra minutes are
        // compared
        val best = Array(n + 2) { DoubleArray(101) { Double.MAX_VALUE } }
        val back =
            Array(n + 2) {
                arrayOfNulls<IntArray>(101)
            } // previous node, percent on arrival there, percent on leaving
        best[0][startSoc.coerceIn(0, 100)] = 0.0
        for (i in 0..n) {
            // Percent needed for each onward hop; 101 when out of reach
            val need = IntArray(n + 2)
            var last = i
            for (j in i + 1..n + 1) {
                val k = max(0.0, kwh[j] - kwh[i]) + offKwh[i] + offKwh[j]
                need[j] = ceil(k / car.usableKwh * 100 - 1e-9).toInt().coerceIn(0, 101)
                if (need[j] <= 100) last = j
            }
            for (arrive in 0..100) {
                val t = best[i][arrive]
                if (t == Double.MAX_VALUE) continue
                var charge = 0.0
                for (leave in (if (i == 0) arrive..arrive else arrive + 1..100)) {
                    if (i > 0) charge += perPct[i][leave - 1]
                    for (j in i + 1..last) {
                        val left = leave - need[j]
                        if (left < (if (j == n + 1) arriveMin else reserve)) continue
                        val c = t + charge + fixed[i] + offMin[i] + offMin[j]
                        if (c < best[j][left]) {
                            best[j][left] = c
                            back[j][left] = intArrayOf(i, arrive, leave)
                        }
                    }
                }
            }
        }
        var soc =
            (0..100)
                .filter { best[n + 1][it] < Double.MAX_VALUE }
                .minByOrNull { best[n + 1][it] - it * 0.01 } ?: return null
        val end = soc
        val stops = ArrayList<Stop>()
        val used = ArrayList<Site>()
        var node = n + 1
        while (node != 0) {
            val (prev, arrive, leave) = back[node][soc]!!
            if (prev > 0) {
                val s = sites[prev - 1]
                stops.add(
                    0,
                    Stop(
                        s.charger,
                        arrive,
                        leave,
                        ceil(car.minutes(arrive, leave, s.charger.kw, tempC)).toInt(),
                    ),
                )
                used.add(0, s)
            }
            node = prev
            soc = arrive
        }
        return Plan(stops, end, stops.sumOf { it.minutes }, used)
    }

    /**
     * Re-works battery levels for a route that already visits [stops], raising a charge where the
     * real road needs more. legKwh has one entry per leg. Null if a leg cannot be driven even from
     * a full battery, or the first from here.
     */
    fun refit(
        car: Car,
        startSoc: Double,
        stops: List<Stop>,
        legKwh: List<Double>,
        reserve: Int,
        arriveMin: Int,
        tempC: Double,
    ): Plan? {
        require(legKwh.size == stops.size + 1)
        var soc = startSoc
        val out = ArrayList<Stop>()
        for (i in stops.indices) {
            val arrive = floor(soc - legKwh[i] / car.usableKwh * 100).toInt()
            if (arrive < min(reserve, 5)) return null
            val floorNext = if (i == stops.lastIndex) arriveMin else reserve
            val need = ceil(legKwh[i + 1] / car.usableKwh * 100).toInt() + floorNext
            if (need > 100) return null
            val leave = max(arrive, max(need, stops[i].leave))
            out.add(
                stops[i].copy(
                    arrive = arrive,
                    leave = leave,
                    minutes = ceil(car.minutes(arrive, leave, stops[i].charger.kw, tempC)).toInt(),
                )
            )
            soc = leave.toDouble()
        }
        val end = floor(soc - legKwh.last() / car.usableKwh * 100).toInt()
        if (end < min(arriveMin, 5)) return null
        return Plan(out, end, out.sumOf { it.minutes }, emptyList())
    }
}
