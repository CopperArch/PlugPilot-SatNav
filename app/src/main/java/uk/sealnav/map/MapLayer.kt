package uk.sealnav.map

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.*
import android.location.Location
import androidx.core.content.ContextCompat
import androidx.core.graphics.drawable.toBitmap
import com.google.gson.JsonObject
import kotlin.math.*
import org.maplibre.android.camera.CameraPosition
import org.maplibre.android.camera.CameraUpdateFactory
import org.maplibre.android.geometry.LatLng
import org.maplibre.android.geometry.LatLngBounds
import org.maplibre.android.location.*
import org.maplibre.android.location.modes.CameraMode
import org.maplibre.android.location.modes.RenderMode
import org.maplibre.android.maps.MapLibreMap
import org.maplibre.android.maps.Style
import org.maplibre.android.style.expressions.Expression.*
import org.maplibre.android.style.layers.*
import org.maplibre.android.style.layers.PropertyFactory.*
import org.maplibre.android.style.sources.GeoJsonSource
import org.maplibre.geojson.*
import org.maplibre.geojson.Point
import uk.sealnav.R
import uk.sealnav.core.*
import uk.sealnav.data.*
import uk.sealnav.nav.*

/**
 * Draws a [NavState] on a MapLibre map. The phone and the car each own one, so both always look the
 * same.
 */
class MapLayer(
    private val c: Context,
    private val map: MapLibreMap,
    private val car: Boolean,
    private val onFollow: (Boolean) -> Unit = {},
) {
    private var style: Style? = null
    private var dark: Boolean? = null
    private var follow = true
    private var zoomBy = 0.0
    private var drawnRoute: Route? = null
    private var chunk = -1
    private var drawnOptions: Any? = null
    private var drawnReports: Any? = null
    private var pad = IntArray(4)
    private var last: NavState? = null
    private var moving = false
    private var fitted: Any? = null
    private var located = false
    /** The pin being looked at, not yet saved. */
    var marked: Pt? = null
    private var drawnPlaces: Any? = null
    private var drawnBanned = false
    private var chargersAsked = 0
    private var chargersRoute: Route? = null
    private var chargersAt: Pt? = null
    private val density = c.resources.displayMetrics.density * if (car) 0.9f else 1f

    init {
        map.uiSettings.apply {
            isLogoEnabled = false
            isAttributionEnabled = false
            isCompassEnabled = false
            isRotateGesturesEnabled = true
        }
        map.setMinZoomPreference(4.0)
        map.setMaxZoomPreference(18.5)
        map.addOnCameraMoveStartedListener { why ->
            if (why == MapLibreMap.OnCameraMoveStartedListener.REASON_API_GESTURE) free()
        }
    }

    fun theme(night: Boolean) {
        if (dark == night) return
        dark = night
        style = null
        val json =
            c.assets.open(if (night) "night.json" else "day.json").bufferedReader().use {
                it.readText()
            }
        map.setStyle(Style.Builder().fromJson(json)) { s ->
            prepare(s, night)
            style = s
            drawnRoute = null
            drawnOptions = null
            drawnReports = null
            drawnClosures = null
            drawnPlaces = null
            hidden = null
            chunk = -1
            located = false
            last?.let { draw(it) }
        }
    }

    /** Space covered by panels, in pixels: left, top, right, bottom. */
    fun padding(l: Int, t: Int, r: Int, b: Int) {
        if (pad[0] == l && pad[1] == t && pad[2] == r && pad[3] == b) return
        pad = intArrayOf(l, t, r, b)
        fitted = null
        last?.let { camera(it) }
    }

    fun free() {
        if (follow) {
            follow = false
            located().let { if (it != null) it.cameraMode = CameraMode.NONE }
            onFollow(false)
        }
    }

    fun recentre() {
        follow = true
        zoomBy = 0.0
        moving = false
        fitted = null
        onFollow(true)
        last?.let { camera(it) }
    }

    fun zoom(d: Double) {
        if (follow && fitted == null) {
            zoomBy = (zoomBy + d).coerceIn(-5.0, 3.0)
            last?.let { camera(it) }
        } else map.easeCamera(CameraUpdateFactory.zoomBy(d), 250)
    }

    fun scroll(dx: Float, dy: Float) {
        free()
        map.scrollBy(-dx, -dy)
    }

    fun show(p: Pt, zoom: Double = 14.5) {
        free()
        map.easeCamera(
            CameraUpdateFactory.newCameraPosition(
                CameraPosition.Builder()
                    .target(LatLng(p.lat, p.lon))
                    .zoom(zoom)
                    .tilt(0.0)
                    .padding(doubles(8))
                    .build()
            ),
            700,
        )
    }

    /** The spot on the ground under a point on the screen. */
    fun at(p: PointF): Pt = map.projection.fromScreenLocation(p).let { Pt(it.latitude, it.longitude) }

    fun chargerAt(at: PointF): Charger? {
        val r = 22 * density
        val f =
            map.queryRenderedFeatures(
                    RectF(at.x - r, at.y - r, at.x + r, at.y + r),
                    "chargers",
                    "stops",
                )
                .firstOrNull() ?: return null
        val g = f.geometry() as? Point ?: return null
        val p = Pt(g.latitude(), g.longitude())
        return Pois.at(p)
    }

    private fun located(): LocationComponent? =
        map.locationComponent.takeIf { it.isLocationComponentActivated }

    // ---- Style ----

    private fun prepare(s: Style, night: Boolean) {
        val blue = if (night) "#4C9BFF" else "#1A6DFF"
        val edge = if (night) "#0D3F86" else "#0B47B5"
        s.addImage("fast", pin(R.drawable.ic_bolt, 0xFF00A88F.toInt(), 26))
        s.addImage(
            "slow",
            pin(R.drawable.ic_bolt, if (night) 0xFF4E7F78.toInt() else 0xFF7FB5AC.toInt(), 20),
        )
        s.addImage("stop", pin(R.drawable.ic_ev_station, 0xFF00A88F.toInt(), 38))
        s.addImage("dest", pin(R.drawable.ic_flag, 0xFFE5484D.toInt(), 38))
        s.addImage("home", pin(R.drawable.ic_home, 0xFF2F6BFF.toInt(), 30))
        s.addImage("work", pin(R.drawable.ic_work, 0xFF2F6BFF.toInt(), 30))
        s.addImage("saved", pin(R.drawable.ic_star, 0xFFE0A100.toInt(), 28))
        s.addImage("parked", pin(R.drawable.ic_directions_car, 0xFF5B6B7F.toInt(), 32))
        s.addImage("marked", pin(R.drawable.ic_location_on, 0xFFE5484D.toInt(), 40))
        s.addImage("cam", pin(R.drawable.ic_speed_camera, 0xFFE5484D.toInt(), 24))
        Kind.entries.forEach { s.addImage(it.name, pin(it.icon, it.colour, 32)) }
        val under = s.layers.firstOrNull { it is SymbolLayer }?.id
        fun line(id: String, source: String, vararg p: PropertyValue<*>) {
            val l =
                LineLayer(id, source)
                    .withProperties(
                        lineCap(Property.LINE_CAP_ROUND),
                        lineJoin(Property.LINE_JOIN_ROUND),
                        *p,
                    )
            if (under != null) s.addLayerBelow(l, under) else s.addLayer(l)
        }
        listOf(
                "alts",
                "far",
                "near",
                "jams",
                "closures",
                "chargers",
                "cams",
                "reports",
                "stops",
                "places",
                "dest",
            )
            .forEach { s.addSource(GeoJsonSource(it, FeatureCollection.fromFeatures(emptyList()))) }
        fun w(a: Float, b: Float, d: Float) =
            lineWidth(interpolate(exponential(1.4f), zoom(), stop(6, a), stop(13, b), stop(18, d)))
        line("alts-case", "alts", w(5f, 9f, 20f), lineColor(if (night) "#2A3A52" else "#7D93B5"))
        line("alts", "alts", w(3f, 6f, 15f), lineColor(if (night) "#5A6F8F" else "#B4C4DC"))
        for (x in listOf("far", "near")) line("$x-case", x, w(6f, 11f, 26f), lineColor(edge))
        for (x in listOf("far", "near")) line(x, x, w(4f, 8f, 20f), lineColor(blue))
        line(
            "jams",
            "jams",
            w(4f, 8f, 20f),
            lineColor(
                match(
                    get("s"),
                    literal(1),
                    literal("#FFB020"),
                    literal(2),
                    literal("#FF6B2C"),
                    literal("#D92D3A"),
                )
            ),
        )
        line(
            "closures",
            "closures",
            w(2f, 5f, 12f),
            lineColor(match(get("s"), literal(1), literal("#C4122F"), literal("#F0A000"))),
            lineDasharray(arrayOf(1f, 1.6f)),
        )
        val chargers =
            SymbolLayer("chargers", "chargers")
                .withProperties(
                    iconImage(get("i")),
                    iconAllowOverlap(false),
                    iconPadding(1f),
                    symbolSortKey(get("o")),
                    textField(step(zoom(), literal(""), stop(12.5, get("k")))),
                    textSize(11f),
                    textFont(arrayOf("Noto Sans Bold")),
                    textOffset(arrayOf(0f, 1.3f)),
                    textAnchor(Property.TEXT_ANCHOR_TOP),
                    textOptional(true),
                    textColor(if (night) "#7FE0CF" else "#00705F"),
                    textHaloColor(if (night) "#0E141C" else "#FFFFFF"),
                    textHaloWidth(1.4f),
                )
        chargers.minZoom = 8.5f
        s.addLayer(chargers)
        val cams =
            SymbolLayer("cams", "cams").withProperties(iconImage("cam"), iconAllowOverlap(true))
        cams.minZoom = 11.5f
        s.addLayer(cams)
        s.addLayer(
            SymbolLayer("reports", "reports")
                .withProperties(iconImage(get("i")), iconAllowOverlap(true))
                .also { it.minZoom = 8f }
        )
        s.addLayer(
            SymbolLayer("stops", "stops")
                .withProperties(
                    iconImage("stop"),
                    iconAllowOverlap(true),
                    textField(get("t")),
                    textSize(12f),
                    textFont(arrayOf("Noto Sans Bold")),
                    textOffset(arrayOf(0f, 1.8f)),
                    textAnchor(Property.TEXT_ANCHOR_TOP),
                    textOptional(true),
                    textColor(if (night) "#FFFFFF" else "#1B2430"),
                    textHaloColor(if (night) "#0E141C" else "#FFFFFF"),
                    textHaloWidth(1.6f),
                )
        )
        s.addLayer(
            SymbolLayer("places", "places")
                .withProperties(iconImage(get("i")), iconAllowOverlap(true))
        )
        s.addLayer(
            SymbolLayer("dest", "dest").withProperties(iconImage("dest"), iconAllowOverlap(true))
        )
        chargers(s, last)
        s.getSourceAs<GeoJsonSource>("cams")
            ?.setGeoJson(
                FeatureCollection.fromFeatures(
                    Pois.cameras.map { Feature.fromGeometry(it.pos.point()) }
                )
            )
        poisDrawn = Pois.chargers.size
    }

    private var drawnClosures: List<Closure>? = null
    private var hidden: Set<String>? = null
    private var poisDrawn = 0
    private var filter: Any? = null

    private fun wanted(f: Settings) =
        listOf(f.minKw, f.tesla, f.allChargers, Pois.chargers.size)

    /** Chargers near the route, or near the car when there is no route. Built off the screen's thread. */
    private fun chargers(style: Style, st: NavState?) {
        val f = Store.settings.value
        val r = st?.let(::routeShown)
        val p = st?.pos ?: map.cameraPosition.target?.let { Pt(it.latitude, it.longitude) }
        filter = wanted(f)
        chargersRoute = r
        chargersAt = p
        val turn = ++chargersAsked
        Thread {
                val all =
                    if (f.allChargers) Pois.chargers.filter { Pois.usable(it, f) }
                    else Pois.around(r, p, f)
                val b = StringBuilder(all.size * 130 + 60)
                b.append("{\"type\":\"FeatureCollection\",\"features\":[")
                var first = true
                for (x in all) {
                    if (!first) b.append(',')
                    first = false
                    b.append("{\"type\":\"Feature\",\"geometry\":{\"type\":\"Point\",\"coordinates\":[")
                        .append(x.pos.lon).append(',').append(x.pos.lat)
                        .append("]},\"properties\":{\"i\":\"")
                        .append(if (x.kw >= 100) "fast" else "slow")
                        .append("\",\"k\":\"").append(x.kw.toInt())
                        .append(" kW\",\"o\":").append(-x.kw).append("}}")
                }
                val json = b.append("]}").toString()
                android.os.Handler(android.os.Looper.getMainLooper()).post {
                    // The style may have been replaced, or a newer list asked for, in the meantime
                    if (turn == chargersAsked && style.isFullyLoaded)
                        style.getSourceAs<GeoJsonSource>("chargers")?.setGeoJson(json)
                }
            }
            .start()
    }

    private fun pin(icon: Int, colour: Int, dp: Int): Bitmap {
        val px = (dp * density).toInt()
        val b = Bitmap.createBitmap(px, px, Bitmap.Config.ARGB_8888)
        val v = Canvas(b)
        val r = px / 2f
        val p = Paint(Paint.ANTI_ALIAS_FLAG)
        p.color = Color.WHITE
        v.drawCircle(r, r, r, p)
        p.color = colour
        v.drawCircle(r, r, r * 0.88f, p)
        val g = (px * 0.6f).toInt()
        val d = ContextCompat.getDrawable(c, icon)!!.mutate()
        d.setTint(Color.WHITE)
        v.drawBitmap(d.toBitmap(g, g), (px - g) / 2f, (px - g) / 2f, null)
        return b
    }

    // ---- Drawing ----

    fun draw(st: NavState) {
        last = st
        val s = style ?: return
        val f = Store.settings.value
        if (hidden != f.hidden) {
            hidden = f.hidden
            MapIcon.entries.forEach {
                s.getLayer(it.layer)
                    ?.setProperties(
                        visibility(if (it.name in f.hidden) Property.NONE else Property.VISIBLE)
                    )
            }
        }
        val shown = routeShown(st)
        // Without a route the 50 miles move along with the car
        val moved =
            shown == null &&
                st.pos != null &&
                chargersAt?.let { metres(it, st.pos) > 1500 } != false
        if (
            filter != wanted(f) || !f.allChargers && (shown !== chargersRoute || moved)
        )
            chargers(s, st)
        if (poisDrawn != Pois.chargers.size) {
            if (poisDrawn != Pois.chargers.size)
                s.getSourceAs<GeoJsonSource>("cams")
                    ?.setGeoJson(
                        FeatureCollection.fromFeatures(
                            Pois.cameras.map { Feature.fromGeometry(it.pos.point()) }
                        )
                    )
            poisDrawn = Pois.chargers.size
        }
        puck(s, st)
        route(s, st)
        val shut = Closures.all.value
        if (shut !== drawnClosures) {
            drawnClosures = shut
            val t = System.currentTimeMillis() + 3_600_000
            s.set(
                "closures",
                shut
                    .filter { it.start < t }
                    .flatMap { x ->
                        x.stretches.map { l ->
                            line(l.points).also { it.addNumberProperty("s", if (l.full) 1 else 0) }
                        }
                    },
            )
        }
        val places =
            listOfNotNull(
                Store.home.value?.let { it.pos to "home" },
                Store.work.value?.let { it.pos to "work" },
            ) +
                Store.saved.value.map { it.pos to "saved" } +
                listOfNotNull(
                    Store.parked.value?.let { it.pos to "parked" },
                    marked?.let { it to "marked" },
                )
        if (places != drawnPlaces) {
            drawnPlaces = places
            s.set(
                "places",
                places.map { (p, i) ->
                    Feature.fromGeometry(p.point(), JsonObject().apply { addProperty("i", i) })
                },
            )
        }
        val banned = st.country in NO_CAMERA_WARNINGS
        val rep = Reports.all.value
        if (rep !== drawnReports || banned != drawnBanned) {
            drawnReports = rep
            drawnBanned = banned
            s.getSourceAs<GeoJsonSource>("reports")
                ?.setGeoJson(
                    FeatureCollection.fromFeatures(
                        rep.filter { !banned || it.kind != Kind.VAN && it.kind != Kind.POLICE }.map { r ->
                            Feature.fromGeometry(
                                r.pos.point(),
                                JsonObject().apply { addProperty("i", r.kind.name) },
                            )
                        }
                    )
                )
        }
        camera(st)
    }

    private fun routeShown(st: NavState): Route? =
        st.trip?.route ?: st.options.getOrNull(st.chosen)?.let { it.trip?.route ?: it.route }

    private fun route(s: Style, st: NavState) {
        val opts = if (st.mode == Mode.PREVIEW) st.options to st.chosen else null
        val r = routeShown(st)
        if (opts != drawnOptions) {
            drawnOptions = opts
            s.set(
                "alts",
                opts
                    ?.first
                    ?.filterIndexed { i, _ -> i != opts.second }
                    ?.map { line(it.trip?.route?.points ?: it.route.points) } ?: emptyList(),
            )
        }
        val at = if (st.trip != null) st.alongKm else 0.0
        val size = 5.0
        val part = (at / size).toInt()
        if (r !== drawnRoute) {
            chunk = -1
            val stops =
                (st.trip?.plan?.stops ?: st.options.getOrNull(st.chosen)?.stops ?: emptyList())
            s.set(
                "stops",
                stops.map { x ->
                    Feature.fromGeometry(
                        x.charger.pos.point(),
                        JsonObject().apply { addProperty("t", "${x.minutes} min") },
                    )
                },
            )
            s.set(
                "dest",
                if (r != null) listOfNotNull(st.dest?.let { Feature.fromGeometry(it.pos.point()) })
                else emptyList(),
            )
        }
        if (r == null) {
            if (drawnRoute != null) {
                s.set("near", emptyList())
                s.set("far", emptyList())
                s.set("jams", emptyList())
            }
            drawnRoute = null
            return
        }
        val end = min(r.km, (part + 1) * size)
        // Only the few kilometres around the car change each second; the rest is redrawn every 5 km
        if (part != chunk || r !== drawnRoute) {
            s.set("far", listOf(line(r.slice(end, r.km))))
            s.set(
                "jams",
                r.jams
                    .filter { it.toKm > at }
                    .map { j ->
                        line(r.slice(max(j.fromKm, at), j.toKm)).also {
                            it.addNumberProperty("s", j.severity)
                        }
                    },
            )
            chunk = part
            drawnRoute = r
        }
        s.set("near", listOf(line(r.slice(max(0.0, at - 0.03), end))))
    }

    @SuppressLint("MissingPermission")
    private fun puck(s: Style, st: NavState) {
        val p = st.snapped?.takeIf { st.mode == Mode.DRIVING } ?: st.pos ?: return
        val lc = map.locationComponent
        if (!located) {
            val o =
                LocationComponentOptions.builder(c)
                    .gpsDrawable(R.drawable.puck)
                    .foregroundDrawable(R.drawable.puck_dot)
                    .backgroundDrawable(R.drawable.puck_ring)
                    .bearingDrawable(R.drawable.puck_none)
                    .accuracyAlpha(0f)
                    .elevation(0f)
                    .minZoomIconScale(0.7f)
                    .maxZoomIconScale(1f)
                    .trackingGesturesManagement(false)
                    .trackingAnimationDurationMultiplier(1.1f)
                    .build()
            lc.activateLocationComponent(
                LocationComponentActivationOptions.builder(c, s)
                    .locationComponentOptions(o)
                    .useDefaultLocationEngine(false)
                    .build()
            )
            lc.isLocationComponentEnabled = true
            lc.renderMode = RenderMode.GPS
            located = true
        }
        val r = st.trip?.route
        val head =
            if (st.mode == Mode.DRIVING && st.snapped != null && r != null) r.bearingAt(st.alongKm)
            else st.heading
        lc.forceLocationUpdate(
            Location("nav").apply {
                latitude = p.lat
                longitude = p.lon
                if (head != null) bearing = head.toFloat()
                speed = st.mph / 2.237f
                accuracy = 5f
                time = System.currentTimeMillis()
            }
        )
    }

    private fun camera(st: NavState) {
        if (style == null) return
        val lc = located()
        if (st.mode == Mode.PREVIEW) {
            val o = st.options.getOrNull(st.chosen) ?: return
            val key = o to st.chosen
            if (fitted == key) return
            fitted = key
            lc?.cameraMode = CameraMode.NONE
            moving = false
            val b = LatLngBounds.Builder()
            val pts = o.trip?.route?.points ?: o.route.points
            for (i in pts.indices step max(1, pts.size / 300)) b.include(
                LatLng(pts[i].lat, pts[i].lon)
            )
            b.include(LatLng(pts.last().lat, pts.last().lon))
            val m = (36 * density).toInt()
            runCatching {
                val to =
                    map.getCameraForLatLngBounds(
                        b.build(),
                        intArrayOf(pad[0] + m, pad[1] + m, pad[2] + m, pad[3] + m),
                        0.0,
                        0.0,
                    ) ?: return
                map.easeCamera(CameraUpdateFactory.newCameraPosition(to), 900)
            }
            return
        }
        if (fitted != null) {
            fitted = null
            if (!follow) {
                follow = true
                onFollow(true)
            }
        }
        if (!follow || lc == null) return
        val driving = st.mode == Mode.DRIVING
        val mode =
            if (driving || st.mph > 8) CameraMode.TRACKING_GPS else CameraMode.TRACKING_GPS_NORTH
        // Closer in for junctions and towns, further out at speed
        val base =
            if (!driving) (if (st.mph > 8) 15.5 else 14.8)
            else {
                val v =
                    when {
                        st.mph < 25 -> 17.2
                        st.mph < 45 -> 16.4
                        st.mph < 60 -> 15.6
                        else -> 14.9
                    }
                if (st.stepM < 250) max(v, 17.0) else if (st.stepM < 700) max(v, 16.0) else v
            }
        val zoom = (base + zoomBy).coerceIn(5.0, 18.5)
        val tilt = if (driving) 52.0 else if (st.mph > 8) 35.0 else 0.0
        val pads =
            if (driving || st.mph > 8)
                doubles(0).also {
                    val h = map.height
                    it[1] = pad[1] + (h - pad[1] - pad[3]) * 0.42
                }
            else doubles(0)
        if (lc.cameraMode != mode) {
            map.moveCamera(
                CameraUpdateFactory.paddingTo(pads)
            ) // changes asked for mid-transition are ignored, so set this first
            lc.setCameraMode(
                mode,
                700L,
                zoom,
                null,
                tilt,
                object : OnLocationCameraTransitionListener {
                    override fun onLocationCameraTransitionFinished(m: Int) {
                        moving = false
                    }

                    override fun onLocationCameraTransitionCanceled(m: Int) {
                        moving = false
                    }
                },
            )
            moving = true
            return
        }
        if (moving) return
        // Compared with where the camera really is, so an interrupted move puts itself right on the
        // next fix
        val now = map.cameraPosition
        val p = now.padding
        if (p == null || pads.indices.any { abs(p[it] - pads[it]) > 3 })
            lc.paddingWhileTracking(pads, 600L)
        if (abs(zoom - now.zoom) > 0.25) lc.zoomWhileTracking(zoom, 900L)
        if (abs(tilt - now.tilt) > 2) lc.tiltWhileTracking(tilt, 900L)
    }

    private fun doubles(extra: Int) = DoubleArray(4) { pad[it].toDouble() + extra }

    private fun Style.set(id: String, f: List<Feature>) {
        getSourceAs<GeoJsonSource>(id)?.setGeoJson(FeatureCollection.fromFeatures(f))
    }

    private fun line(p: List<Pt>) =
        Feature.fromGeometry(LineString.fromLngLats(p.map { it.point() }))

    private fun Pt.point() = Point.fromLngLat(lon, lat)
}

val Kind.icon
    get() =
        when (this) {
            Kind.POLICE -> R.drawable.ic_local_police
            Kind.VAN -> R.drawable.ic_airport_shuttle
            Kind.STOPPED -> R.drawable.ic_car_repair
            Kind.CRASH -> R.drawable.ic_car_crash
            Kind.HAZARD -> R.drawable.ic_warning
            Kind.OBSTRUCTION -> R.drawable.ic_barrier
            Kind.TRAFFIC -> R.drawable.ic_traffic
            Kind.CLOSED -> R.drawable.ic_block
            Kind.CHARGER -> R.drawable.ic_ev_station
        }
/** Brighter versions: car screens drop colours that lack contrast on black. */
val Kind.carColour
    get() =
        when (this) {
            Kind.POLICE -> 0xFF6EA0FF.toInt()
            Kind.VAN -> 0xFFB09CFF.toInt()
            Kind.CRASH -> 0xFFFF6B70.toInt()
            Kind.CLOSED -> 0xFFFF8F6B.toInt()
            Kind.OBSTRUCTION -> 0xFFFFA45C.toInt()
            Kind.CHARGER -> 0xFF4FD6C2.toInt()
            else -> colour
        }
val Kind.colour
    get() =
        when (this) {
            Kind.POLICE -> 0xFF2F6BFF.toInt()
            Kind.VAN -> 0xFF7A5AF8.toInt()
            Kind.STOPPED -> 0xFFF08A00.toInt()
            Kind.CRASH -> 0xFFD92D3A.toInt()
            Kind.HAZARD -> 0xFFE0A100.toInt()
            Kind.OBSTRUCTION -> 0xFFB4541A.toInt()
            Kind.TRAFFIC -> 0xFFE4572E.toInt()
            Kind.CLOSED -> 0xFF8C1D2B.toInt()
            Kind.CHARGER -> 0xFF5B6B7F.toInt()
        }

fun Step.icon() =
    when (turn) {
        Turn.LEFT -> R.drawable.ic_turn_left
        Turn.RIGHT -> R.drawable.ic_turn_right
        Turn.SLIGHT_LEFT -> R.drawable.ic_turn_slight_left
        Turn.SLIGHT_RIGHT -> R.drawable.ic_turn_slight_right
        Turn.SHARP_LEFT -> R.drawable.ic_turn_sharp_left
        Turn.SHARP_RIGHT -> R.drawable.ic_turn_sharp_right
        Turn.UTURN -> R.drawable.ic_u_turn_right
        Turn.KEEP_LEFT -> R.drawable.ic_fork_left
        Turn.KEEP_RIGHT -> R.drawable.ic_fork_right
        Turn.EXIT_LEFT -> R.drawable.ic_ramp_left
        Turn.EXIT_RIGHT -> R.drawable.ic_ramp_right
        Turn.MERGE -> R.drawable.ic_merge
        Turn.ROUNDABOUT -> R.drawable.ic_roundabout
        Turn.FERRY -> R.drawable.ic_directions_boat
        Turn.ARRIVE -> R.drawable.ic_flag
        Turn.WAYPOINT -> R.drawable.ic_ev_station
        else -> R.drawable.ic_straight
    }

/** True between sunset and sunrise where the car is. */
fun isNight(p: Pt?, at: Long = System.currentTimeMillis()): Boolean {
    val lat = p?.lat ?: 52.5
    val lon = p?.lon ?: -1.5
    val days = at / 86400000.0 + 2440587.5 - 2451545.0
    val g = Math.toRadians((357.529 + 0.98560028 * days) % 360)
    val q = (280.459 + 0.98564736 * days) % 360
    val l = Math.toRadians(q + 1.915 * sin(g) + 0.020 * sin(2 * g))
    val e = Math.toRadians(23.439)
    val dec = asin(sin(e) * sin(l))
    val ra = Math.toDegrees(atan2(cos(e) * sin(l), cos(l)))
    val gmst = (18.697374558 + 24.06570982441908 * days) % 24
    val h = Math.toRadians(gmst * 15 + lon - ra)
    return sin(Math.toRadians(lat)) * sin(dec) + cos(Math.toRadians(lat)) * cos(dec) * cos(h) <
        sin(Math.toRadians(-0.8))
}
