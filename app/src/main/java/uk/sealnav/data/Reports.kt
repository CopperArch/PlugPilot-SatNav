package uk.sealnav.data

import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import org.json.JSONArray
import org.json.JSONObject
import uk.sealnav.BuildConfig
import uk.sealnav.core.Pt
import uk.sealnav.core.metres

/** What drivers can report. [minutes] is how long one stays up without anyone confirming it. */
enum class Kind(val label: String, val spoken: String, val minutes: Int) {
    POLICE("Police", "Police reported ahead", 60),
    VAN("Speed van", "Speed van reported ahead", 90),
    STOPPED("Stopped vehicle", "Stopped vehicle ahead", 45),
    CRASH("Crash", "Crash reported ahead", 90),
    HAZARD("Hazard", "Hazard on the road ahead", 120),
    OBSTRUCTION("Obstruction", "Obstruction on the road ahead", 120),
    TRAFFIC("Traffic jam", "Traffic jam ahead", 30),
    CLOSED("Road closed", "Road closure reported ahead", 720),
    CHARGER("Charger fault", "Charger fault reported here", 720),
}

data class Report(
    val id: String,
    val kind: Kind,
    val pos: Pt,
    val heading: Int?,
    val until: Long,
    val votes: Int,
    val mine: Boolean,
    val shared: Boolean,
)

/**
 * Community reports. Shared through the report server when one is set, otherwise kept on this
 * phone.
 */
object Reports {
    val all = MutableStateFlow<List<Report>>(emptyList())
    private var local = listOf<Report>()
    private var remote = listOf<Report>()
    private val hidden = HashSet<String>()
    private val now
        get() = System.currentTimeMillis()

    /** The report server built into this copy of the app ("" when none), unscrambled only in memory. */
    val builtIn: String by lazy {
        val b = BuildConfig.REPORTS_URL; val k = BuildConfig.REPORTS_KEY
        String(ByteArray(b.size) { (b[it].toInt() xor k[it % k.size].toInt()).toByte() })
    }

    private fun url() =
        Store.settings.value.reportsUrl.ifBlank { builtIn }.trim().trimEnd('/')

    val sharing
        get() = url().startsWith("https://") || (BuildConfig.DEBUG && url().startsWith("http://"))

    @Synchronized
    private fun publish() {
        local = local.filter { it.until > now }
        remote = remote.filter { it.until > now }
        all.value =
            (remote + local.filter { l -> remote.none { it.id == l.id } }).filter {
                it.id !in hidden
            }
    }

    fun init() {
        local =
            runCatching { parse(JSONArray(Store.text("reports") ?: "[]"), false) }
                .getOrDefault(emptyList())
        publish()
    }

    @Synchronized
    private fun save() =
        Store.put(
            "reports",
            JSONArray(
                    local.map {
                        JSONObject()
                            .put("id", it.id)
                            .put("kind", it.kind.name)
                            .put("lat", it.pos.lat)
                            .put("lon", it.pos.lon)
                            .put("heading", it.heading ?: JSONObject.NULL)
                            .put("until", it.until / 1000)
                            .put("votes", it.votes)
                            .put("mine", true)
                    }
                )
                .toString(),
        )

    /** Returns true when other drivers can see it. */
    suspend fun add(kind: Kind, pos: Pt, heading: Int?): Boolean {
        val r =
            Report(
                "local-${java.util.UUID.randomUUID()}",
                kind,
                pos,
                heading,
                now + kind.minutes * 60_000L,
                0,
                mine = true,
                shared = false,
            )
        synchronized(this) { local = local + r }
        publish()
        save()
        if (!sharing) return false
        return try {
            val o =
                JSONObject(
                    Net.get(
                        url() + "/reports",
                        JSONObject()
                            .put("kind", kind.name)
                            .put("lat", pos.lat)
                            .put("lon", pos.lon)
                            .put("heading", heading ?: JSONObject.NULL)
                            .toString(),
                        headers = auth(),
                        timeoutMs = 8000,
                    )
                )
            synchronized(this) {
                local = local - r
                remote =
                    remote.filter { it.id != o.getString("id") } + parse(JSONArray().put(o), true)
            }
            publish()
            save()
            true
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            false
        }
    }

    /** Still there, or gone. */
    suspend fun vote(r: Report, there: Boolean) {
        if (!there) {
            hidden.add(r.id)
            if (!r.shared) {
                synchronized(this) { local = local.filter { it.id != r.id } }
                save()
            }
            publish()
        }
        if (r.shared && sharing)
            runCatching {
                Net.get(
                    url() + "/reports/${Net.enc(r.id)}/vote",
                    JSONObject().put("there", there).toString(),
                    headers = auth(),
                    timeoutMs = 8000,
                )
            }
    }

    suspend fun refresh(near: Pt) {
        if (!sharing) {
            publish()
            return
        }
        try {
            val a =
                JSONObject(
                        Net.get(
                            url() + "/reports?lat=${rough(near.lat)}&lon=${rough(near.lon)}&km=60",
                            headers = auth(),
                            timeoutMs = 8000,
                            retries = 0,
                        )
                    )
                    .getJSONArray("reports")
            synchronized(this) { remote = parse(a, true) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            /* keep the last list */
        }
        publish()
    }

    /** To about 1 km, which is all the server needs to know. */
    private fun rough(x: Double) = Math.round(x * 100) / 100.0

    /** A random id made on this phone. It stops double votes and is not linked to the person. */
    private fun auth() = mapOf("X-Device" to Store.deviceId)

    private fun parse(a: JSONArray, shared: Boolean): List<Report> =
        (0 until a.length()).mapNotNull { i ->
            val o = a.getJSONObject(i)
            val k = Kind.entries.firstOrNull { it.name == o.str("kind") } ?: return@mapNotNull null
            Report(
                o.getString("id"),
                k,
                Pt(o.getDouble("lat"), o.getDouble("lon")),
                if (o.isNull("heading")) null else o.getInt("heading"),
                o.getLong("until") * 1000,
                o.optInt("votes"),
                o.optBoolean("mine"),
                shared,
            )
        }

    fun near(p: Pt, m: Double) = all.value.filter { metres(p, it.pos) < m }
}
