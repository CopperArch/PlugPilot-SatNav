package uk.sealnav.core

enum class Turn {
    DEPART,
    STRAIGHT,
    SLIGHT_LEFT,
    LEFT,
    SHARP_LEFT,
    SLIGHT_RIGHT,
    RIGHT,
    SHARP_RIGHT,
    UTURN,
    KEEP_LEFT,
    KEEP_RIGHT,
    EXIT_LEFT,
    EXIT_RIGHT,
    MERGE,
    ROUNDABOUT,
    FERRY,
    WAYPOINT,
    ARRIVE,
}

/** One instruction. alongKm is where it happens; the step runs until the next one. */
data class Step(
    val turn: Turn,
    val text: String,
    val road: String,
    val alongKm: Double,
    val minutes: Double,
    val roundaboutExit: Int = 0,
    val exit: String = "",
    val toward: String = "",
    val mainRoad: String = road,
)

/** A slow stretch reported by the traffic service. severity 1 slow to 3 stationary or closed. */
data class Jam(val fromKm: Double, val toKm: Double, val severity: Int, val delayMin: Int)

data class Snap(
    val index: Int,
    val alongKm: Double,
    val offM: Double,
    val point: Pt,
    val bearing: Double,
)

class Route(
    val points: List<Pt>,
    val steps: List<Step>,
    val minutes: Double,
    val delayMin: Int = 0,
    val jams: List<Jam> = emptyList(),
    waypointIndex: List<Int> = emptyList(),
    val liveTraffic: Boolean = false,
    val toll: Boolean = false,
    val ferry: Boolean = false,
) {
    /** What was done about road closures, for the driver. [shut] when one could not be avoided. */
    @Volatile var note = ""
    @Volatile var shut = false
    /** Distance from the start, km, at each point. */
    val cum =
        DoubleArray(points.size).also {
            for (i in 1 until points.size) it[i] =
                it[i - 1] + metres(points[i - 1], points[i]) / 1000
        }
    val km
        get() = cum.last()

    /** Where each leg ends, km from the start. The last one is the destination. */
    val legEnds: List<Double> = waypointIndex.map { cum[it.coerceIn(0, points.lastIndex)] } + km

    private val stepKm = DoubleArray(steps.size) { steps[it].alongKm }
    private val stepMin =
        DoubleArray(steps.size + 1).also {
            for (i in steps.indices) it[i + 1] = it[i] + steps[i].minutes
        }

    /** Index of the instruction being driven at this distance. */
    fun stepAt(alongKm: Double): Int {
        var lo = 0
        var hi = steps.lastIndex
        while (lo < hi) {
            val m = (lo + hi + 1) / 2
            if (stepKm[m] <= alongKm) lo = m else hi = m - 1
        }
        return lo.coerceAtLeast(0)
    }

    private fun stepEnd(i: Int) = if (i + 1 < steps.size) stepKm[i + 1] else km

    /** Driving minutes from the start to a point along the route. */
    fun minutesAt(alongKm: Double): Double {
        if (steps.isEmpty()) return if (km > 0) minutes * alongKm / km else 0.0
        val i = stepAt(alongKm)
        val len = stepEnd(i) - stepKm[i]
        val f = if (len <= 0) 1.0 else ((alongKm - stepKm[i]) / len).coerceIn(0.0, 1.0)
        val total = stepMin.last()
        return (stepMin[i] + f * steps[i].minutes) * (if (total > 0) minutes / total else 1.0)
    }

    /** Average speed, km/h, of the stretch at this distance. */
    fun speedAt(alongKm: Double): Double {
        if (steps.isEmpty()) return if (minutes > 0) km / minutes * 60 else 50.0
        val i = stepAt(alongKm)
        val h = steps[i].minutes / 60
        return if (h <= 0) 50.0 else ((stepEnd(i) - stepKm[i]) / h).coerceIn(8.0, 125.0)
    }

    private fun indexAt(alongKm: Double): Int {
        val r = cum.binarySearch(alongKm)
        return (if (r >= 0) r else -r - 2).coerceIn(0, maxOf(0, points.size - 2))
    }

    fun pointAt(alongKm: Double): Pt {
        val i = indexAt(alongKm)
        val a = points[i]
        val b = points[minOf(i + 1, points.lastIndex)]
        val len = cum[minOf(i + 1, points.lastIndex)] - cum[i]
        val f = if (len <= 0) 0.0 else ((alongKm - cum[i]) / len).coerceIn(0.0, 1.0)
        return Pt(a.lat + (b.lat - a.lat) * f, a.lon + (b.lon - a.lon) * f)
    }

    fun bearingAt(alongKm: Double): Double {
        val a = pointAt((alongKm - 0.01).coerceAtLeast(0.0))
        val b = pointAt((alongKm + 0.02).coerceAtMost(km))
        return bearing(a, b)
    }

    /** Nearest place on the route between two distances. */
    fun snap(p: Pt, fromKm: Double = 0.0, toKm: Double = km, heading: Double? = null): Snap {
        var best = -1
        var bestT = 0.0
        var bestScore = Double.MAX_VALUE
        var bestOff = Double.MAX_VALUE
        val start = indexAt(fromKm.coerceIn(0.0, km))
        val end = indexAt(toKm.coerceIn(0.0, km))
        for (i in start..minOf(end, points.size - 2)) {
            val (t, off) = project(p, points[i], points[i + 1])
            if (off > bestScore) continue
            // A road driven the other way (hairpin, dual carriageway) is a worse match than one in
            // our direction
            val wrong =
                heading != null &&
                    cum[i + 1] > cum[i] &&
                    angleBetween(heading, bearing(points[i], points[i + 1])) > 100
            val score = off + if (wrong) 40 else 0
            if (score < bestScore) {
                bestScore = score
                bestOff = off
                best = i
                bestT = t
            }
        }
        if (best < 0) return Snap(0, 0.0, metres(p, points[0]), points[0], 0.0)
        val along = cum[best] + (cum[best + 1] - cum[best]) * bestT
        return Snap(best, along, bestOff, pointAt(along), bearing(points[best], points[best + 1]))
    }

    /** Points between two distances, for drawing. */
    fun slice(fromKm: Double, toKm: Double): List<Pt> {
        if (toKm <= fromKm) return emptyList()
        val out = arrayListOf(pointAt(fromKm))
        for (i in indexAt(fromKm) + 1..points.lastIndex) {
            if (cum[i] >= toKm) break
            if (cum[i] > fromKm) out.add(points[i])
        }
        out.add(pointAt(toKm))
        return out
    }
}
