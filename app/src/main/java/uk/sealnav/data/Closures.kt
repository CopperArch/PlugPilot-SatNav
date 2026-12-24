package uk.sealnav.data

import java.time.Instant
import java.time.OffsetDateTime
import java.time.ZoneOffset
import java.time.temporal.ChronoUnit
import kotlin.math.max
import kotlin.math.min
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import uk.sealnav.BuildConfig
import uk.sealnav.core.*

/**
 * One piece of road in a closure, drawn in the direction of travel. [full] means nobody gets
 * through, [both] that it is one road for both directions.
 */
data class Stretch(
    val points: List<Pt>,
    val full: Boolean,
    val slip: Boolean = false,
    val both: Boolean = false,
)

/** Roadworks or an incident on England's motorways and major A roads. */
data class Closure(
    val id: String,
    val road: String,
    val text: String,
    val stretches: List<Stretch>,
    val start: Long,
    val end: Long?,
    val planned: Boolean,
) {
    val full
        get() = stretches.any { it.full }

    val label
        get() = road.ifEmpty { "Road" }
}

/** A full closure found on a route, and where. */
data class Blocked(val closure: Closure, val fromKm: Double, val toKm: Double)

/**
 * Live closures from National Highways' free service. The key allows 10 requests a minute, so this
 * asks seldom.
 */
object Closures {
    private const val API = BuildConfig.HIGHWAYS_URL + "/roads/v2.0/closures"
    private const val LIVE_EVERY = 5 * 60_000L
    private const val PLANNED_EVERY = 30 * 60_000L
    val all = MutableStateFlow<List<Closure>>(emptyList())
    private var live = emptyList<Closure>()
    private var planned = emptyList<Closure>()
    private var liveAt = 0L
    private var plannedAt = 0L
    private var waitUntil = 0L
    private val busy = Mutex()

    fun key() = Store.settings.value.highwaysKey.ifBlank { BuildConfig.HIGHWAYS_KEY }.trim()

    /** True when the closures shown are recent enough to trust. */
    fun current(now: Long = System.currentTimeMillis()) =
        liveAt > 0 && now - liveAt < 20 * 60_000 && key().isNotEmpty()

    /** Forgets old failures, for when the key changes. */
    fun reset() {
        waitUntil = 0
        liveAt = 0
        plannedAt = 0
        live = emptyList()
        planned = emptyList()
        all.value = emptyList()
    }

    /** Fetches what is due. Failures keep the last list; [current] says when it has gone stale. */
    suspend fun refresh(now: Long = System.currentTimeMillis()) {
        val key = key()
        if (key.isEmpty()) return
        busy.lock() // someone planning a trip must wait for a download already under way
        try {
            if (now < waitUntil) return
            if (now - liveAt >= LIVE_EVERY) {
                live = fetch("unplanned", now - 24 * 3_600_000L, now + 2 * 3_600_000L, key, now)
                liveAt = now
                show(now)
            }
            if (now - plannedAt >= PLANNED_EVERY) {
                planned = fetch("planned", now, now + 18 * 3_600_000L, key, now)
                plannedAt = now
                show(now)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: HttpError) {
            waitUntil = now + if (e.code == 401 || e.code == 403) 30 * 60_000L else 2 * 60_000L
            if (e.code == 401 || e.code == 403) throw e
        } catch (e: Exception) {
            waitUntil = now + 60_000
        } finally {
            busy.unlock()
        }
    }

    private fun show(now: Long) {
        all.value = (live + planned).filter { it.end == null || it.end > now }
    }

    private suspend fun fetch(
        type: String,
        from: Long,
        to: Long,
        key: String,
        now: Long,
    ): List<Closure> {
        // The service refuses times that carry a zone
        fun t(ms: Long) =
            Instant.ofEpochMilli(ms)
                .atOffset(ZoneOffset.UTC)
                .truncatedTo(ChronoUnit.SECONDS)
                .toLocalDateTime()
                .format(java.time.format.DateTimeFormatter.ISO_LOCAL_DATE_TIME)
        val first =
            "$API?closureType=$type&startDateTime=${Net.enc(t(from))}&endDateTime=${Net.enc(t(to))}"
        val out = ArrayList<Closure>()
        var url: String? = first
        val seen = HashSet<String>()
        while (url != null && seen.add(url) && seen.size <= 5) {
            var next: String? = null
            val text =
                Net.get(
                    url,
                    headers =
                        mapOf(
                            "Ocp-Apim-Subscription-Key" to key,
                            "X-Response-MediaType" to "application/json",
                        ),
                    timeoutMs = 20000,
                    retries = 0,
                ) {
                    next = it.getHeaderField("x-next")
                }
            out += withContext(Dispatchers.Default) { parse(text, type == "planned", now) }
            url =
                next
                    ?.ifBlank { null }
                    ?.let {
                        if (it.startsWith("https://api.data.nationalhighways.co.uk/")) it
                        else if (it.contains("://")) null else "$first&pageCursor=${Net.enc(it)}"
                    }
        }
        return out.distinctBy { it.id }
    }

    // ---- Reading DATEX II, whose nesting changes between releases, so fields are found by name
    // ----

    private fun find(
        x: Any?,
        key: String,
        out: MutableList<Any> = ArrayList(),
        depth: Int = 0,
    ): List<Any> {
        if (depth < 40)
            when (x) {
                is JSONObject ->
                    for (k in x.keys()) {
                        val v = x.opt(k)
                        if (v == null || v == JSONObject.NULL) continue
                        if (k == key) out.add(v)
                        find(v, key, out, depth + 1)
                    }
                is JSONArray -> for (i in 0 until x.length()) find(x.opt(i), key, out, depth + 1)
            }
        return out
    }

    private fun text(x: Any?): String =
        when (x) {
            is String -> x.trim()
            is Number -> x.toString()
            is JSONArray ->
                (0 until x.length()).firstNotNullOfOrNull { text(x.opt(it)).ifEmpty { null } } ?: ""
            is JSONObject ->
                listOf("value", "values", "comment", "_", "#text", "text").firstNotNullOfOrNull { k
                    ->
                    x.opt(k)?.let { text(it).ifEmpty { null } }
                } ?: ""
            else -> ""
        }

    private fun first(x: Any?, key: String) =
        find(x, key).firstNotNullOfOrNull { text(it).ifEmpty { null } } ?: ""

    private fun time(s: String): Long? =
        runCatching { OffsetDateTime.parse(s).toInstant().toEpochMilli() }.getOrNull()
            ?: runCatching { Instant.parse(s + "Z").toEpochMilli() }.getOrNull()

    private val LANES =
        Regex(
            "\\blanes?\\b|hard shoulder|narrow|contraflow|speed restriction",
            RegexOption.IGNORE_CASE,
        )
    private val WHOLE =
        Regex(
            "(?:carriageway|road|slip|roundabout)s? (?:is )?clos|full clos|closed (?:in )?both",
            RegexOption.IGNORE_CASE,
        )
    private val SLIP =
        Regex("\\b(?:access|exit|link road|connector|slip)\\b", RegexOption.IGNORE_CASE)

    /** The separate pieces of road in a record. */
    private fun pieces(x: Any?, out: MutableList<Any> = ArrayList()): List<Any> {
        when (x) {
            is JSONObject ->
                if (x.has("locLinearLocation")) out.add(x)
                else for (k in x.keys()) pieces(x.opt(k), out)
            is JSONArray -> for (i in 0 until x.length()) pieces(x.opt(i), out)
        }
        return out
    }

    fun parse(json: String, planned: Boolean, now: Long): List<Closure> =
        find(JSONObject(json), "situationRecord")
            .flatMap { r ->
                if (r is JSONArray) (0 until r.length()).map { r.opt(it) } else listOf(r)
            }
            .mapNotNull { runCatching { one(it, planned, now) }.getOrNull() }

    private fun one(r: Any?, planned: Boolean, now: Long): Closure? {
        val status = first(r, "validityStatus").lowercase()
        if (status == "suspended") return null
        val start = time(first(r, "overallStartTime")) ?: return null
        // Live records always claim to end 15 minutes after they start, so that end means nothing
        val end = if (!planned && status == "active") null else time(first(r, "overallEndTime"))
        if (end != null && end <= now) return null
        val updated = time(first(r, "situationRecordVersionTime"))
        if (end == null && updated != null && now - updated > 28 * 86_400_000L) return null
        val comments =
            find(r, "generalPublicComment")
                .map { c ->
                    if (c is JSONArray) (0 until c.length()).joinToString(" ") { text(c.opt(it)) }
                    else text(c)
                }
                .filter { it.isNotEmpty() }
        val said = comments.joinToString(" ")
        val type = first(r, "roadOrCarriagewayOrLaneManagementType").lowercase()
        // Still only "planned" long after its start: a window for possible work, not a road that is
        // shut
        val idle = status == "planned" && start < now - 12 * 3_600_000L
        val shut = !idle && (WHOLE.containsMatchIn(said) || !LANES.containsMatchIn(said))
        val typed = (type.contains("roadclosed") || type.contains("carriagewayclosure")) && shut
        val stretches =
            pieces(r)
                .ifEmpty { listOfNotNull(r) }
                .flatMap { p ->
                    // Narrow lanes are sometimes sent with no lanes open, so the count must agree
                    // with the words
                    val open = first(p, "numberOfOperationalLanes").toDoubleOrNull()
                    val full = if (open != null) open == 0.0 && shut else typed
                    val where = first(p, "locationDescription")
                    val slip =
                        SLIP.containsMatchIn(where.ifEmpty { said }) &&
                            !(where.isEmpty() && said.contains("carriageway", true))
                    find(p, "posList")
                        .map { points(it) }
                        .filter { it.size > 1 }
                        .map {
                            Stretch(
                                it,
                                full,
                                slip,
                                first(p, "directionRelativeOnLinearSection") == "both",
                            )
                        }
                }
        if (stretches.isEmpty()) return null
        val road =
            find(r, "roadName")
                .map { text(it) }
                .filter { it.isNotEmpty() }
                .groupingBy { it }
                .eachCount()
                .maxByOrNull { it.value }
                ?.key ?: ""
        return Closure(
            first(r, "idG").ifEmpty { "$start${stretches[0].points[0]}" },
            road,
            said.ifEmpty { first(r, "locationDescription") },
            stretches,
            start,
            end,
            planned,
        )
    }

    private fun points(x: Any): List<Pt> =
        (if (x is JSONArray) (0 until x.length()).joinToString(" ") { x.opt(it).toString() }
            else text(x))
            .split(' ', ',', '\n')
            .mapNotNull { it.toDoubleOrNull() }
            .chunked(2)
            .filter { it.size == 2 && it[0] in 49.0..61.5 && it[1] in -9.0..2.5 }
            .map { Pt(it[0], it[1]) }

    // ---- Is it on our road? ----

    /** Full closures on this side of the road that will be in force when the car gets there. */
    fun blocking(
        r: Route,
        now: Long = System.currentTimeMillis(),
        closures: List<Closure> = all.value,
        fromKm: Double = 0.0,
    ): List<Blocked> {
        val full = closures.filter { it.full }
        if (full.isEmpty() || r.km < 0.1) return emptyList()
        val marks = ArrayList<Pair<Pt, Double>>()
        var k = fromKm
        while (k < r.km) {
            marks.add(r.pointAt(k) to k)
            k += 0.25
        }
        val grid = Grid(marks) { it.first }
        val out = ArrayList<Blocked>()
        for (c in full) {
            val on =
                c.stretches
                    .filter { it.full }
                    .mapNotNull { on(r, it, grid, fromKm) }
                    .sortedBy { it.first }
            var a = -1.0
            var b = -1.0
            val spans = ArrayList<Pair<Double, Double>>()
            for ((x, y) in on) if (a >= 0 && x - b < 1.0) b = max(b, y)
            else {
                if (a >= 0) spans.add(a to b)
                a = x
                b = y
            }
            if (a >= 0) spans.add(a to b)
            for ((x, y) in spans) {
                val at = now + ((r.minutesAt(x) - r.minutesAt(fromKm)) * 60_000).toLong()
                if (at < c.start - 10 * 60_000 || (c.end != null && at > c.end)) continue
                if (c.end == null && at - now > 3 * 3_600_000L)
                    continue // an incident hours ahead will probably have cleared
                out.add(Blocked(c, x, y))
            }
        }
        return out.sortedBy { it.fromKm }
    }

    /**
     * Where our route drives along this piece of road, or null if it only crosses it, runs beside
     * it or goes the other way.
     */
    private fun on(
        r: Route,
        p: Stretch,
        grid: Grid<Pair<Pt, Double>>,
        fromKm: Double,
    ): Pair<Double, Double>? {
        val km = (1 until p.points.size).sumOf { metres(p.points[it - 1], p.points[it]) } / 1000
        if (km < 0.02) return null
        val line = Route(p.points, emptyList(), 0.0)
        val n = (km * 1000 / 50).toInt().coerceIn(4, 400)
        // A slip road runs right beside the motorway, so it must match more closely
        val near = if (p.slip) 7 else 15
        val hits = ArrayList<Double>()
        for (i in 0..n) {
            val x = line.pointAt(km * i / n)
            val m = grid.near(x, 220.0).minByOrNull { metres(it.first, x) } ?: continue
            val s = r.snap(x, max(fromKm, m.second - 0.4), min(r.km, m.second + 0.4))
            if (s.offM <= near) hits.add(s.alongKm)
        }
        if (hits.size < 3) return null
        val part = hits.size / (n + 1.0)
        if (part < 0.8 && (p.slip || part * km < 0.4)) return null
        val went = hits.last() - hits.first()
        if ((if (p.both) kotlin.math.abs(went) else went) < part * km * 0.6) return null
        return hits.min() to hits.max()
    }

    /**
     * Routes from [ask], asked again with the closed stretches left out until they are clear. [ask]
     * takes the places to avoid. When there is no way round, the first route comes back with a
     * warning.
     */
    suspend fun around(
        now: Long = System.currentTimeMillis(),
        closures: List<Closure> = all.value,
        ask: suspend (List<Pt>) -> List<Route>,
    ): List<Route> =
        withContext(Dispatchers.Default) {
            val first = ask(emptyList())
            if (closures.none { it.full }) return@withContext first
            val hit = blocking(first[0], now, closures)
            val clear = first.filter { it === first[0] || blocking(it, now, closures).isEmpty() }
            if (hit.isEmpty()) return@withContext clear
            val avoid = ArrayList<Pt>()
            val names = LinkedHashSet<String>()
            var found = hit
            var from = first[0]
            for (round in 1..3) {
                found.forEach { b ->
                    names.add(b.closure.label)
                    avoid.add(from.pointAt((b.fromKm + b.toKm) / 2))
                    if (b.toKm - b.fromKm > 3) {
                        avoid.add(from.pointAt(b.fromKm + 0.5))
                        avoid.add(from.pointAt(b.toKm - 0.5))
                    }
                }
                val next =
                    try {
                        ask(avoid.take(45))
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        break
                    }
                val ok = next.filter { blocking(it, now, closures).isEmpty() }
                if (ok.isNotEmpty())
                    return@withContext ok.onEach {
                        it.note = "Avoids closure on ${names.joinToString(" and ")}"
                    }
                from = next[0]
                found = blocking(from, now, closures)
            }
            listOf(
                first[0].also {
                    it.note =
                        "Closed ahead on ${hit.map { b -> b.closure.label }.distinct().joinToString(" and ")}"
                    it.shut = true
                }
            )
        }
}
