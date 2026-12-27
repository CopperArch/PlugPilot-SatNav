package uk.sealnav.core

import kotlin.math.*

/**
 * Physics estimate, not makers' data. [fit] scales the result to published real-world range and the
 * app then learns each driver's own factor from the battery readings they enter.
 */
data class Car(
    val id: String,
    val make: String,
    val model: String,
    val usableKwh: Double,
    val maxKw: Double,
    val massKg: Double,
    val fit: Double,
    val pace: Double = 1.0,
) {
    /** Battery size as drivers write it: "82.5 kWh". */
    val size
        get() = "${"%.1f".format(usableKwh).removeSuffix(".0")} kWh"

    val name
        get() = if (model.startsWith(make)) model else "$make $model"

    /**
     * Approximate taper. A [pace] of 1 is about 37 minutes from 10 to 80 percent on a 150 kW
     * charger.
     */
    fun chargeKw(soc: Double, chargerKw: Double, tempC: Double = 15.0): Double {
        val car =
            when {
                soc < 50 -> 125.0
                soc < 70 -> 95.0
                soc < 80 -> 70.0
                soc < 90 -> 45.0
                else -> 20.0
            }
        val cold = if (tempC >= 12) 1.0 else (1 - (12 - tempC) * 0.015).coerceAtLeast(0.65)
        return minOf(car * pace * cold, maxKw, chargerKw * 0.96)
    }

    fun minutes(from: Int, to: Int, chargerKw: Double, tempC: Double = 15.0) =
        (from until to).sumOf { usableKwh / 100 / chargeKw(it + 0.5, chargerKw, tempC) * 60 }

    /** kWh for one km at a steady speed on level road. */
    fun kwhPerKm(kmh: Double, tempC: Double, headwindKmh: Double = 0.0): Double {
        val v = kmh.coerceIn(10.0, 140.0) / 3.6
        val air = max(0.0, v + headwindKmh / 3.6)
        val density = 1.293 * 273 / (273 + tempC)
        val drag = 0.5 * density * 0.219 * 2.36 * air * air
        val roll = 0.0095 * (1 + max(0.0, 20 - tempC) * 0.006) * massKg * 9.81
        val stopStart = if (kmh < 50) (50 - kmh) * 3.2 else 0.0 // braking losses in town
        val climate = 0.4 + max(0.0, 18 - tempC) * 0.075 + max(0.0, tempC - 23) * 0.08 // kW
        return ((drag + roll + stopStart) / 3600 / 0.87 + climate / kmh.coerceAtLeast(10.0)) * fit
    }

    /** Net kWh for climbing; descents return part of it. */
    fun climbKwh(m: Double): Double = massKg * 9.81 * m / 3.6e6 * (if (m > 0) 1 / 0.88 else 0.7)
}

data class Conditions(
    val tempC: Double = 10.0,
    val windKmh: Double = 0.0,
    val windFromDeg: Double = 0.0,
    val known: Boolean = false,
)

/** Energy used along a route: cumulative kWh, sampled every [stepKm]. */
class EnergyProfile(private val cum: DoubleArray, private val stepKm: Double) {
    fun kwhAt(km: Double): Double {
        val x = (km / stepKm).coerceIn(0.0, (cum.size - 1).toDouble())
        val i = min(x.toInt(), cum.size - 2).coerceAtLeast(0)
        return if (cum.size < 2) 0.0 else cum[i] + (cum[i + 1] - cum[i]) * (x - i)
    }

    fun between(a: Double, b: Double) = kwhAt(b) - kwhAt(a)

    companion object {
        /**
         * heights: metres above sea level, evenly spaced from the start to the end of the route.
         */
        fun of(
            route: Route,
            car: Car,
            cond: Conditions,
            factor: Double,
            heights: List<Double> = emptyList(),
        ): EnergyProfile {
            val n = max(1, ceil(route.km).toInt())
            val step = max(route.km / n, 1e-6)
            fun height(km: Double): Double {
                if (heights.size < 2) return 0.0
                val x = (km / route.km * (heights.size - 1)).coerceIn(0.0, heights.size - 1.0)
                val i = min(x.toInt(), heights.size - 2)
                return heights[i] + (heights[i + 1] - heights[i]) * (x - i)
            }
            val cum = DoubleArray(n + 1)
            for (i in 0 until n) {
                val a = i * step
                val mid = a + step / 2
                // Wind near the road is about half the forecast 10 m wind
                val head =
                    cond.windKmh *
                        0.5 *
                        cos(Math.toRadians(cond.windFromDeg - route.bearingAt(mid)))
                // Routers give average speeds. On fast roads people cruise nearer the limit, which
                // uses more
                val v = route.speedAt(mid).let { if (it > 75) minOf(maxOf(113.0, it), it * 1.12) else it }
                val level = car.kwhPerKm(v, cond.tempC, head) * step * factor
                cum[i + 1] = cum[i] + level + car.climbKwh(height(a + step) - height(a))
            }
            return EnergyProfile(cum, step)
        }
    }
}
