package uk.sealnav.data

import android.content.Context
import org.json.JSONArray
import uk.sealnav.core.*

data class Camera(val pos: Pt, val mph: Int)

/**
 * Chargers for the UK and Europe, and UK speed cameras, bundled so they load instantly and work with no
 * signal.
 */
object Pois {
    @Volatile
    var chargers: List<Charger> = emptyList()
        private set

    @Volatile
    var cameras: List<Camera> = emptyList()
        private set

    @Volatile private var chargerGrid = Grid(emptyList<Charger>()) { it.pos }
    @Volatile
    var cameraGrid = Grid(emptyList<Camera>()) { it.pos }
        private set

    @Synchronized
    fun load(c: Context) {
        if (chargers.isNotEmpty()) return
        val ch =
            c.assets.open("chargers.tsv").bufferedReader().useLines { l ->
                l.mapNotNull(::charger).toList()
            }
        val eu =
            c.assets.open("chargers_eu.tsv").bufferedReader().useLines { l ->
                l.mapNotNull(::charger).toList()
            }
        val cam =
            c.assets.open("cameras.tsv").bufferedReader().useLines { l ->
                l.mapNotNull(::camera).toList()
            }
        c.assets.open("networks.tsv").bufferedReader().useLines(Networks::load)
        set(ch + eu, cam)
    }

    fun set(ch: List<Charger>, cam: List<Camera>) {
        cameraGrid = Grid(cam) { it.pos }
        cameras = cam
        chargerGrid = Grid(ch) { it.pos }
        chargers = ch
    }

    fun charger(line: String): Charger? {
        val f = line.split('\t')
        if (f.size < 7) return null
        return Charger(
            f[4],
            Pt(f[0].toDouble(), f[1].toDouble()),
            f[2].toDouble(),
            f[3].toInt(),
            f[5],
            f[6],
            f.getOrElse(7) { "" }.split(',').filter { it.isNotEmpty() },
            f.getOrElse(8) { "" },
            f.getOrElse(9) { "GB" },
            f.getOrElse(10) { "" },
        )
    }

    fun camera(line: String): Camera? {
        val f = line.split('\t')
        if (f.size < 3) return null
        return Camera(Pt(f[0].toDouble(), f[1].toDouble()), f[2].toInt())
    }

    fun usable(c: Charger, s: Settings) = c.kw >= s.minKw && (s.tesla || c.operator != "Tesla")

    /** Chargers within [offKm] of the route, with where along it they sit. */
    fun along(
        r: Route,
        s: Settings,
        extra: List<Charger> = emptyList(),
        offKm: Double = 4.0,
    ): List<Site> {
        val seen = HashSet<Charger>()
        var km = 0.0
        val step = 3.0
        while (km <= r.km + step) {
            chargerGrid.near(r.pointAt(minOf(km, r.km)), (offKm + step) * 1000).let {
                seen.addAll(it)
            }
            km += step
        }
        extra.forEach { x -> if (seen.none { metres(it.pos, x.pos) < 150 }) seen.add(x) }
        return seen
            .filter { usable(it, s) }
            .mapNotNull { c ->
                val at = coarse(r, c.pos)
                val sn = r.snap(c.pos, at - 6, at + 6)
                val off = sn.offM / 1000 * 1.35
                when {
                    sn.offM > offKm * 1000 -> null
                    farSide(r, c.pos, sn, country(c.country).left) ->
                        Site(c, sn.alongKm, off + 5, off * 1.6 + 6, farSide = true)
                    else -> Site(c, sn.alongKm, off)
                }
            }
    }

    /**
     * True for services beside a fast road but across it: on its right where traffic drives on the
     * left, as in the UK, and on its left elsewhere. Those usually belong to the other carriageway. A first guess only: the planner measures the real
     * way in if it still wants to stop there.
     */
    fun farSide(r: Route, p: Pt, at: Snap, left: Boolean = true): Boolean {
        if (at.offM !in 25.0..600.0 || r.speedAt(at.alongKm) < 85) return false
        val ahead = bearing(r.pointAt(at.alongKm - 0.3), r.pointAt(at.alongKm + 0.3))
        return Math.floorMod((bearing(at.point, p) - ahead).toInt(), 360) in
            (if (left) 20..160 else 200..340)
    }

    /** Rough position first, so the exact search only looks at a few kilometres of road. */
    private fun coarse(r: Route, p: Pt): Double {
        var best = 0
        var d = Double.MAX_VALUE
        val step = maxOf(1, r.points.size / 1500)
        for (i in r.points.indices step step) {
            val m = metres(p, r.points[i])
            if (m < d) {
                d = m
                best = i
            }
        }
        return r.cum[best]
    }

    /** Chargers for the map: within [NEAR_ROUTE_M] of the route, or [NEAR_ME_M] of a place without one. */
    fun around(r: Route?, p: Pt?, s: Settings): List<Charger> {
        if (r == null)
            return if (p == null) emptyList()
            else chargerGrid.near(p, NEAR_ME_M).filter { usable(it, s) }
        val seen = LinkedHashSet<Charger>()
        var km = 0.0
        while (km < r.km + 2) {
            seen.addAll(chargerGrid.near(r.pointAt(minOf(km, r.km)), NEAR_ROUTE_M))
            km += 2
        }
        return seen.filter { usable(it, s) }
    }

    const val NEAR_ME_M = 50 * 1609.344
    const val NEAR_ROUTE_M = 5 * 1609.344

    /** The country at a place, from the chargers around it, so it works with no signal. */
    fun countryAt(p: Pt): String? {
        for (km in listOf(15, 60, 250)) {
            val l = chargerGrid.near(p, km * 1000.0)
            if (l.isEmpty()) continue
            return l.sortedBy { metres(p, it.pos) }
                .take(3)
                .groupingBy { it.country }
                .eachCount()
                .maxByOrNull { it.value }!!
                .key
        }
        return null
    }

    /** The charger drawn at this spot. */
    fun at(p: Pt): Charger? = chargerGrid.near(p, 60.0).minByOrNull { metres(p, it.pos) }

    fun nearest(p: Pt, s: Settings, n: Int = 30): List<Charger> {
        for (km in listOf(8, 25, 80, 250)) {
            val l = chargerGrid.near(p, km * 1000.0).filter { usable(it, s) }
            // Nearest first, but a rapid site a little further away beats a slow single plug
            if (l.size >= n || km == 250)
                return l.sortedBy {
                        metres(p, it.pos) +
                            (if (it.kw < 100) 4000 else 0) +
                            (if (it.stalls < 2) 2500 else 0)
                    }
                    .take(n)
        }
        return emptyList()
    }

    /** Fresh chargers from Open Charge Map along a route, when the user has a key. */
    suspend fun live(r: Route, key: String): List<Charger> {
        if (key.isBlank()) return emptyList()
        val pts = ArrayList<Pt>()
        var km = 0.0
        while (km < r.km) {
            pts.add(r.pointAt(km))
            km += 2
        }
        pts.add(r.pointAt(r.km))
        return pts.chunked(100)
            .flatMap { part ->
                if (part.size < 2) emptyList()
                else
                    parseOcm(
                        Net.get(
                            "https://api.openchargemap.io/v3/poi?maxresults=1000&distance=4&distanceunit=KM" +
                                "&connectiontypeid=33&minpowerkw=50&compact=false&verbose=false&key=${Net.enc(key)}&polyline=${Net.enc(Polyline.encode(part, 1e5))}",
                            timeoutMs = 9000,
                            retries = 0,
                        )
                    )
            }
            .distinctBy { it.pos }
    }

    fun parseOcm(json: String): List<Charger> {
        val a = JSONArray(json)
        val out = ArrayList<Charger>()
        for (i in 0 until a.length()) {
            val o = a.getJSONObject(i)
            val info = o.getJSONObject("AddressInfo")
            val conns = o.optJSONArray("Connections") ?: continue
            var kw = 0.0
            var n = 0
            for (j in 0 until conns.length()) conns.getJSONObject(j).let {
                val p = it.optDouble("PowerKW", 0.0)
                if (it.optInt("ConnectionTypeID") == 33 && p >= 50) {
                    kw = maxOf(kw, p)
                    n += maxOf(1, it.optInt("Quantity", 1))
                }
            }
            if (kw < 50) continue
            val st = o.optJSONObject("StatusType")
            if (st != null && !st.isNull("IsOperational") && !st.optBoolean("IsOperational"))
                continue
            out.add(
                Charger(
                    info.str("Title").ifEmpty { "Charger" },
                    Pt(info.getDouble("Latitude"), info.getDouble("Longitude")),
                    kw,
                    n,
                    o.optJSONObject("OperatorInfo")
                        ?.str("Title")
                        ?.replace(Regex("\\s*\\(.*?\\)"), "") ?: "",
                    listOf(info.str("AddressLine1"), info.str("Town"), info.str("Postcode"))
                        .filter { it.isNotEmpty() }
                        .joinToString(", "),
                )
            )
        }
        return out
    }
}
