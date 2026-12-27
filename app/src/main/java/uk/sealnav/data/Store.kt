package uk.sealnav.data

import android.content.Context
import android.content.SharedPreferences
import java.util.UUID
import kotlinx.coroutines.flow.MutableStateFlow
import org.json.JSONArray
import org.json.JSONObject
import uk.sealnav.core.*

data class Place(val name: String, val detail: String, val pos: Pt)

/** Things drawn on the map that can be switched off, with the map layer that draws each. */
enum class MapIcon(val label: String, val layer: String) {
    CHARGERS("Chargers", "chargers"),
    CAMERAS("Speed cameras", "cams"),
    REPORTS("Road reports", "reports"),
    CLOSURES("Road closures", "closures"),
    PLACES("Shops and places", "poi_r1"),
    TRANSIT("Bus stops and stations", "poi_transit"),
    BUILDINGS("3D buildings", "building-3d"),
}

data class Settings(
    val carId: String = "awd",
    val battery: Int = 80,
    val batterySet: Boolean = false,
    val reserve: Int = 10,
    val arriveMin: Int = 15,
    val factor: Double = 1.0,
    val minKw: Int = 50,
    val tesla: Boolean = false,
    val preferred: Set<String> = emptySet(),
    val avoidTolls: Boolean = false,
    val avoidMotorways: Boolean = false,
    val avoidFerries: Boolean = false,
    val voice: Boolean = true,
    val cameraAlerts: Boolean = true,
    val reportAlerts: Boolean = true,
    val theme: Int = 0,
    val tomtomKey: String = "",
    val ocmKey: String = "",
    val reportsUrl: String = "",
    /** National Highways key, for live road closures. */
    val highwaysKey: String = "",
    /** False until the driver says which car they have. */
    val carChosen: Boolean = false,
    /** Map icons switched off, by [MapIcon] name. */
    val hidden: Set<String> = setOf(MapIcon.TRANSIT.name, MapIcon.PLACES.name),
    /** Speak warnings but not directions. */
    val alertsOnly: Boolean = false,
    /** Over the limit, and lower limits ahead. */
    val speedAlerts: Boolean = true,
    val bendAlerts: Boolean = true,
    /** Country the driver comes from. */
    val home: String = "GB",
    /** Steering wheel on the left of the car. */
    val leftHand: Boolean = false,
    /** 0 follows the country being driven in, 1 miles, 2 kilometres. */
    val units: Int = 0,
    /** Look up the limit when no route is running, which sends the position to the map service. */
    val freeLimit: Boolean = true,
    /** Draw every charger on the map, not just those near the route or the car. */
    val allChargers: Boolean = false,
) {
    val car
        get() = CARS.firstOrNull { it.id == carId } ?: CARS[0]
}

/**
 * Everything the app remembers. Kept on the phone only; excluded from backups because it holds keys
 * and places.
 */
object Store {
    private lateinit var p: SharedPreferences
    val settings = MutableStateFlow(Settings())
    val home = MutableStateFlow<Place?>(null)
    val work = MutableStateFlow<Place?>(null)
    val recents = MutableStateFlow<List<Place>>(emptyList())
    val saved = MutableStateFlow<List<Place>>(emptyList())
    /** Where the car was left after the last trip. */
    val parked = MutableStateFlow<Place?>(null)
    lateinit var deviceId: String
        private set

    fun init(c: Context) {
        if (::p.isInitialized) return
        p = c.applicationContext.getSharedPreferences("s", Context.MODE_PRIVATE)
        deviceId =
            p.getString("device", null)
                ?: UUID.randomUUID().toString().also { p.edit().putString("device", it).apply() }
        val d = Settings()
        settings.value =
            Settings(
                p.getString("carId", d.carId)!!,
                p.getInt("battery", d.battery),
                p.getBoolean("batterySet", false),
                p.getInt("reserve", d.reserve),
                p.getInt("arriveMin", d.arriveMin),
                p.getFloat("factor", 1f).toDouble(),
                p.getInt("minKw", d.minKw),
                p.getBoolean("tesla", false),
                p.getStringSet("preferred", emptySet())!!.toSet(),
                p.getBoolean("noTolls", false),
                p.getBoolean("noMotorways", false),
                p.getBoolean("noFerries", false),
                p.getBoolean("voice", true),
                p.getBoolean("camAlerts", true),
                p.getBoolean("repAlerts", true),
                p.getInt("theme", 0),
                p.getString("tt", "")!!,
                p.getString("ocm", "")!!,
                p.getString("reportsUrl", "")!!,
                p.getString("nh", "")!!,
                p.getBoolean("carChosen", p.contains("carId")),
                p.getStringSet("hidden", d.hidden)!!.toSet(),
                p.getBoolean("alertsOnly", false),
                p.getBoolean("speedAlerts", true),
                p.getBoolean("bendAlerts", true),
                p.getString("country", null) ?: phoneCountry(),
                p.getBoolean("leftHand", !country(phoneCountry()).left),
                p.getInt("units", 0),
                p.getBoolean("freeLimit", true),
                p.getBoolean("allChargers", false),
            )
        home.value = place(p.getString("home", null))
        work.value = place(p.getString("work", null))
        recents.value = places(p.getString("recents", null))
        saved.value = places(p.getString("saved", null))
        parked.value = place(p.getString("parked", null))
    }

    fun park(x: Place?) {
        parked.value = x
        put("parked", x?.json()?.toString())
    }

    private fun phoneCountry() = country(java.util.Locale.getDefault().country).code

    /** A different car starts again from standard consumption. */
    fun choose(c: Car) = update {
        it.copy(carId = c.id, carChosen = true, factor = if (c.id == it.carId) it.factor else 1.0)
    }

    fun update(f: (Settings) -> Settings) {
        val s = f(settings.value)
        settings.value = s
        p.edit()
            .putString("carId", s.carId)
            .putInt("battery", s.battery)
            .putBoolean("batterySet", s.batterySet)
            .putInt("reserve", s.reserve)
            .putInt("arriveMin", s.arriveMin)
            .putFloat("factor", s.factor.toFloat())
            .putInt("minKw", s.minKw)
            .putBoolean("tesla", s.tesla)
            .putStringSet("preferred", s.preferred)
            .putBoolean("noTolls", s.avoidTolls)
            .putBoolean("noMotorways", s.avoidMotorways)
            .putBoolean("noFerries", s.avoidFerries)
            .putBoolean("voice", s.voice)
            .putBoolean("camAlerts", s.cameraAlerts)
            .putBoolean("repAlerts", s.reportAlerts)
            .putInt("theme", s.theme)
            .putString("tt", s.tomtomKey)
            .putString("ocm", s.ocmKey)
            .putString("reportsUrl", s.reportsUrl)
            .putString("nh", s.highwaysKey)
            .putBoolean("carChosen", s.carChosen)
            .putStringSet("hidden", s.hidden)
            .putBoolean("alertsOnly", s.alertsOnly)
            .putBoolean("speedAlerts", s.speedAlerts)
            .putBoolean("bendAlerts", s.bendAlerts)
            .putString("country", s.home)
            .putBoolean("leftHand", s.leftHand)
            .putInt("units", s.units)
            .putBoolean("freeLimit", s.freeLimit)
            .putBoolean("allChargers", s.allChargers)
            .apply()
    }

    fun setHome(x: Place?) {
        home.value = x
        put("home", x?.json()?.toString())
    }

    fun setWork(x: Place?) {
        work.value = x
        put("work", x?.json()?.toString())
    }

    fun visited(x: Place) {
        recents.value = (listOf(x) + recents.value.filter { metres(it.pos, x.pos) > 60 }).take(20)
        put("recents", JSONArray(recents.value.map { it.json() }).toString())
    }

    fun forget(x: Place) {
        recents.value = recents.value - x
        put("recents", JSONArray(recents.value.map { it.json() }).toString())
    }

    fun forgetAll() {
        recents.value = emptyList()
        put("recents", null)
    }

    fun toggleSaved(x: Place) {
        val had = saved.value.any { metres(it.pos, x.pos) < 60 }
        saved.value =
            if (had) saved.value.filter { metres(it.pos, x.pos) >= 60 } else listOf(x) + saved.value
        put("saved", JSONArray(saved.value.map { it.json() }).toString())
    }

    fun text(k: String): String? = p.getString(k, null)

    fun put(k: String, v: String?) = p.edit().putString(k, v).apply()

    private fun Place.json() =
        JSONObject().put("n", name).put("d", detail).put("a", pos.lat).put("o", pos.lon)

    private fun of(o: JSONObject) =
        Place(o.getString("n"), o.optString("d"), Pt(o.getDouble("a"), o.getDouble("o")))

    private fun place(s: String?) = s?.let { runCatching { of(JSONObject(it)) }.getOrNull() }

    private fun places(s: String?) =
        s?.let {
            runCatching {
                JSONArray(it).let { a ->
                    (0 until a.length()).map { i -> of(a.getJSONObject(i)) }
                }
            }
                .getOrNull()
        } ?: emptyList()
}
