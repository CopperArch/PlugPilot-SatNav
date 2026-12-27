package uk.sealnav.nav

import kotlin.math.*
import uk.sealnav.core.*
import uk.sealnav.data.*

/** A lower speed limit coming up. */
data class LimitDrop(val mph: Int, val metres: Double, val atKm: Double)

/** Driving advice worked out from the route alone, kept free of Android so it can be tested. */
object Advice {
    private val CAPS = listOf(65, 60, 55, 50)

    /** Over the limit by more than speedometers and GPS disagree: 10 percent plus 2. */
    fun speeding(mph: Int, limit: Int) = limit > 0 && mph > limit * 1.1 + 2

    /** The next change of limit, when it is lower than the speed now and about ten seconds away. */
    fun limitDrop(limits: List<Limit>, alongKm: Double, mps: Double): LimitDrop? {
        val i = limits.indexOfFirst { it.endKm > alongKm }
        val here = limits.getOrNull(i) ?: return null
        val next = limits.getOrNull(i + 1) ?: return null
        val m = (here.endKm - alongKm) * 1000
        val drops = next.mph > 0 && here.mph > next.mph && mps * 2.23694 > next.mph + 2
        return if (drops && m <= max(120.0, mps * 10)) LimitDrop(next.mph, m, here.endKm) else null
    }

    /**
     * Where a bend too tight for this speed starts, km along the route. Junctions are left out,
     * because they have their own instruction.
     */
    fun sharpBend(r: Route, alongKm: Double, mps: Double): Double? {
        if (mps < 11) return null
        var k = alongKm + 0.05
        val to = min(r.km - 0.05, alongKm + mps * 9 / 1000)
        while (k <= to) {
            val turn =
                Math.toRadians(
                    angleBetween(
                        bearing(r.pointAt(k - 0.04), r.pointAt(k - 0.01)),
                        bearing(r.pointAt(k + 0.01), r.pointAt(k + 0.04)),
                    )
                )
            // 50 degrees within 50 m, taken at a sideways pull most drivers find uncomfortable
            if (turn > 0.87 && mps * mps * turn / 50 > 4 && r.steps.none { abs(it.alongKm - k) < 0.12 })
                return k
            k += 0.01
        }
        return null
    }

    /** The highest cruising speed, mph, that saves [needKwh] before [endKm]; null if none does. */
    fun easeOffTo(t: Trip, factor: Double, alongKm: Double, endKm: Double, needKwh: Double): Int? =
        CAPS.firstOrNull { mph ->
            val cap = mph * 1.609344
            var saved = 0.0
            var k = alongKm
            while (k < endKm) {
                val step = min(1.0, endKm - k)
                val v = t.route.speedAt(k + step / 2).let { if (it > 75) min(max(113.0, it), it * 1.12) else it }
                if (v > cap)
                    saved +=
                        (t.car.kwhPerKm(v, t.cond.tempC) - t.car.kwhPerKm(cap, t.cond.tempC)) *
                            step *
                            factor
                k += step
            }
            saved >= needKwh
        }

    /** Battery left after driving there and back without charging. */
    fun afterReturn(arrive: Int, start: Double): Int = (arrive - (start - arrive)).roundToInt()
}

/** A request made by voice: geo.action:?act=mute and so on. */
data class Spoken(val act: String, val extra: Map<String, String>) {
    companion object {
        fun of(uri: String): Spoken? {
            if (!uri.startsWith("geo.action:")) return null
            val q =
                uri.substringAfter('?', "").split('&').filter { '=' in it }.associate {
                    java.net.URLDecoder.decode(it.substringBefore('='), "UTF-8") to
                        java.net.URLDecoder.decode(it.substringAfter('='), "UTF-8")
                }
            return Spoken(q["act"] ?: return null, q)
        }
    }

    /** The road report this asks for, if it is one. */
    val report: Kind?
        get() =
            when (act) {
                "report_crash" -> Kind.CRASH
                "report_police" -> Kind.POLICE
                "report_road_closure" -> Kind.CLOSED
                "report_traffic" -> Kind.TRAFFIC
                "report_hazard" ->
                    when (extra["hazard_type"]) {
                        "object_on_road" -> Kind.OBSTRUCTION
                        "vehicle" -> Kind.STOPPED
                        else -> Kind.HAZARD
                    }
                else -> null
            }
}
