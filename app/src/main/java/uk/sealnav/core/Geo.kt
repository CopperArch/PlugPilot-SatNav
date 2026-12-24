package uk.sealnav.core

import kotlin.math.*

data class Pt(val lat: Double, val lon: Double)

fun metres(a: Pt, b: Pt): Double {
    val p = Math.toRadians(a.lat)
    val q = Math.toRadians(b.lat)
    val h =
        sin((q - p) / 2).pow(2) + cos(p) * cos(q) * sin(Math.toRadians(b.lon - a.lon) / 2).pow(2)
    return 2 * 6371000.0 * asin(sqrt(min(1.0, h)))
}

/** Compass bearing from a to b, 0 to 360. */
fun bearing(a: Pt, b: Pt): Double {
    val p = Math.toRadians(a.lat)
    val q = Math.toRadians(b.lat)
    val d = Math.toRadians(b.lon - a.lon)
    return (Math.toDegrees(atan2(sin(d) * cos(q), cos(p) * sin(q) - sin(p) * cos(q) * cos(d))) +
        360) % 360
}

/** Smallest angle between two bearings, 0 to 180. */
fun angleBetween(a: Double, b: Double): Double = abs(((a - b) % 360 + 540) % 360 - 180)

/** Nearest point of segment a-b to p: (fraction along the segment, metres away). */
fun project(p: Pt, a: Pt, b: Pt): Pair<Double, Double> {
    val k = cos(Math.toRadians(p.lat))
    val ax = (a.lon - p.lon) * k
    val ay = a.lat - p.lat
    val dx = (b.lon - a.lon) * k
    val dy = b.lat - a.lat
    val len = dx * dx + dy * dy
    val t = if (len == 0.0) 0.0 else (-(ax * dx + ay * dy) / len).coerceIn(0.0, 1.0)
    return t to hypot(ax + t * dx, ay + t * dy) * 111195
}

/** Encoded polyline, the format Valhalla (precision 6) and Open Charge Map (precision 5) use. */
object Polyline {
    fun decode(s: String, scale: Double = 1e6): List<Pt> {
        val out = ArrayList<Pt>()
        var i = 0
        var la = 0L
        var lo = 0L
        fun next(): Long {
            var r = 0L
            var shift = 0
            while (true) {
                val c = s[i++].code - 63
                r = r or ((c and 0x1f).toLong() shl shift)
                shift += 5
                if (c < 0x20) break
            }
            return if (r and 1L == 1L) (r shr 1).inv() else r shr 1
        }
        while (i < s.length) {
            la += next()
            lo += next()
            out.add(Pt(la / scale, lo / scale))
        }
        return out
    }

    fun encode(pts: List<Pt>, scale: Double = 1e6): String {
        val out = StringBuilder()
        var la = 0L
        var lo = 0L
        fun put(d: Long) {
            var v = if (d < 0) (d shl 1).inv() else d shl 1
            while (v >= 0x20) {
                out.append(((0x20L or (v and 0x1f)) + 63).toInt().toChar())
                v = v shr 5
            }
            out.append((v + 63).toInt().toChar())
        }
        for (p in pts) {
            val a = (p.lat * scale).roundToLong()
            val b = (p.lon * scale).roundToLong()
            put(a - la)
            put(b - lo)
            la = a
            lo = b
        }
        return out.toString()
    }
}

/** Fixed grid so "what is near here" never scans the whole country. */
class Grid<T>(items: List<T>, private val at: (T) -> Pt) {
    private val cell = 0.05

    private fun key(y: Int, x: Int) = y.toLong() shl 32 or (x.toLong() and 0xffffffffL)

    private val map = items.groupBy {
        at(it).let { p -> key(floor(p.lat / cell).toInt(), floor(p.lon / cell).toInt()) }
    }

    fun near(p: Pt, radiusM: Double): List<T> {
        val dy = radiusM / 111195
        val dx = dy / cos(Math.toRadians(p.lat))
        val out = ArrayList<T>()
        for (y in floor((p.lat - dy) / cell).toInt()..floor((p.lat + dy) / cell).toInt()) for (x in
            floor((p.lon - dx) / cell).toInt()..floor((p.lon + dx) / cell).toInt()) map[key(y, x)]
            ?.forEach { if (metres(p, at(it)) <= radiusM) out.add(it) }
        return out
    }
}
