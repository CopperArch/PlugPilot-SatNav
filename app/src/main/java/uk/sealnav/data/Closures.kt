package uk.sealnav.data

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.sync.Mutex
import org.json.JSONArray
import org.json.JSONObject
import uk.sealnav.BuildConfig
import uk.sealnav.core.*
import java.time.Instant
import java.time.OffsetDateTime
import java.time.ZoneOffset
import java.time.temporal.ChronoUnit
import kotlin.math.max
import kotlin.math.min

/** Roadworks or an incident on England's motorways and major A roads. [full] means nobody gets through on that side. */
data class Closure(val id: String, val road: String, val text: String, val full: Boolean, val lines: List<List<Pt>>, val start: Long, val end: Long?, val planned: Boolean) {
    val label get() = road.ifEmpty { "Road" }
}

/** A full closure found on a route, and where. */
data class Blocked(val closure: Closure, val fromKm: Double, val toKm: Double)

/** Live closures from National Highways' free service. The key allows 10 requests a minute, so this asks seldom. */
object Closures {
    private const val API = BuildConfig.HIGHWAYS_URL + "/roads/v2.0/closures"
    private const val LIVE_EVERY = 5 * 60_000L; private const val PLANNED_EVERY = 30 * 60_000L
    val all = MutableStateFlow<List<Closure>>(emptyList())
    private var live = emptyList<Closure>(); private var planned = emptyList<Closure>()
    private var liveAt = 0L; private var plannedAt = 0L; private var waitUntil = 0L; private val busy = Mutex()

    fun key() = Store.settings.value.highwaysKey.ifBlank { BuildConfig.HIGHWAYS_KEY }.trim()
    /** True when the closures shown are recent enough to trust. */
    fun current(now: Long = System.currentTimeMillis()) = liveAt > 0 && now - liveAt < 20 * 60_000 && key().isNotEmpty()
    /** Forgets old failures, for when the key changes. */
    fun reset() { waitUntil = 0; liveAt = 0; plannedAt = 0; live = emptyList(); planned = emptyList(); all.value = emptyList() }

    /** Fetches what is due. Failures keep the last list; [current] says when it has gone stale. */
    suspend fun refresh(now: Long = System.currentTimeMillis()) {
        val key = key(); if (key.isEmpty() || now < waitUntil || !busy.tryLock()) return
        try {
            if (now - liveAt >= LIVE_EVERY) { live = fetch("unplanned", now - 24 * 3_600_000L, now + 2 * 3_600_000L, key, now); liveAt = now; show(now) }
            if (now - plannedAt >= PLANNED_EVERY) { planned = fetch("planned", now, now + 18 * 3_600_000L, key, now); plannedAt = now; show(now) }
        } catch (e: CancellationException) { throw e }
        catch (e: HttpError) { waitUntil = now + if (e.code == 401 || e.code == 403) 30 * 60_000L else 2 * 60_000L; if (e.code == 401 || e.code == 403) throw e }
        catch (e: Exception) { waitUntil = now + 60_000 }
        finally { busy.unlock() }
    }
    private fun show(now: Long) { all.value = (live + planned).filter { it.end == null || it.end > now } }

    private suspend fun fetch(type: String, from: Long, to: Long, key: String, now: Long): List<Closure> {
        // The service refuses times that carry a zone
        fun t(ms: Long) = Instant.ofEpochMilli(ms).atOffset(ZoneOffset.UTC).truncatedTo(ChronoUnit.SECONDS).toLocalDateTime().format(java.time.format.DateTimeFormatter.ISO_LOCAL_DATE_TIME)
        val first = "$API?closureType=$type&startDateTime=${Net.enc(t(from))}&endDateTime=${Net.enc(t(to))}"
        val out = ArrayList<Closure>(); var url: String? = first; val seen = HashSet<String>()
        while (url != null && seen.add(url) && seen.size <= 5) {
            var next: String? = null
            out += parse(Net.get(url, headers = mapOf("Ocp-Apim-Subscription-Key" to key, "X-Response-MediaType" to "application/json"), timeoutMs = 20000, retries = 0) { next = it.getHeaderField("x-next") }, type == "planned", now)
            url = next?.ifBlank { null }?.let { if (it.startsWith("https://api.data.nationalhighways.co.uk/")) it else if (it.contains("://")) null else "$first&pageCursor=${Net.enc(it)}" }
        }
        return out.distinctBy { it.id }
    }

    // ---- Reading DATEX II, whose nesting changes between releases, so fields are found by name ----

    private fun find(x: Any?, key: String, out: MutableList<Any> = ArrayList(), depth: Int = 0): List<Any> {
        if (depth < 40) when (x) {
            is JSONObject -> for (k in x.keys()) { val v = x.opt(k); if (v == null || v == JSONObject.NULL) continue; if (k == key) out.add(v); find(v, key, out, depth + 1) }
            is JSONArray -> for (i in 0 until x.length()) find(x.opt(i), key, out, depth + 1)
        }
        return out
    }
    private fun text(x: Any?): String = when (x) {
        is String -> x.trim(); is Number -> x.toString()
        is JSONArray -> (0 until x.length()).firstNotNullOfOrNull { text(x.opt(it)).ifEmpty { null } } ?: ""
        is JSONObject -> listOf("value", "values", "comment", "_", "#text", "text").firstNotNullOfOrNull { k -> x.opt(k)?.let { text(it).ifEmpty { null } } } ?: ""
        else -> ""
    }
    private fun first(x: Any?, key: String) = find(x, key).firstNotNullOfOrNull { text(it).ifEmpty { null } } ?: ""
    private fun time(s: String): Long? = runCatching { OffsetDateTime.parse(s).toInstant().toEpochMilli() }.getOrNull() ?: runCatching { Instant.parse(s + "Z").toEpochMilli() }.getOrNull()

    private val LANES = Regex("\\blanes?\\b|hard shoulder|narrow|contraflow", RegexOption.IGNORE_CASE)
    private val WHOLE = Regex("carriageway clos|road clos|full clos|closed (?:in )?both|carriageway (?:is )?closed|road (?:is )?closed", RegexOption.IGNORE_CASE)

    fun parse(json: String, planned: Boolean, now: Long): List<Closure> = find(JSONObject(json), "situationRecord").flatMap { r -> if (r is JSONArray) (0 until r.length()).map { r.opt(it) } else listOf(r) }.mapNotNull { runCatching { one(it, planned, now) }.getOrNull() }

    private fun one(r: Any?, planned: Boolean, now: Long): Closure? {
        val status = first(r, "validityStatus").lowercase(); if (status == "suspended") return null
        val start = time(first(r, "overallStartTime")) ?: return null
        // Live records always claim to end 15 minutes after they start, so that end means nothing
        val end = if (!planned && status == "active") null else time(first(r, "overallEndTime"))
        if (end != null && end <= now) return null
        val updated = time(first(r, "situationRecordVersionTime")); if (start < now && updated != null && now - updated > 28 * 86_400_000L) return null
        val comments = find(r, "generalPublicComment").map { c -> if (c is JSONArray) (0 until c.length()).joinToString(" ") { text(c.opt(it)) } else text(c) }.filter { it.isNotEmpty() }
        val said = comments.joinToString(" "); val type = first(r, "roadOrCarriagewayOrLaneManagementType").lowercase()
        val full = when { type.contains("lane") || type.contains("narrow") || type.contains("contraflow") -> false
            type.contains("roadclosed") || type.contains("carriagewayclosure") -> !LANES.containsMatchIn(said) || WHOLE.containsMatchIn(said)
            else -> WHOLE.containsMatchIn(said) && !LANES.containsMatchIn(said) }
        val lines = find(r, "posList").flatMap { p -> if (p is JSONArray && p.length() > 0 && p.opt(0) !is Number) (0 until p.length()).map { text(p.opt(it)) } else listOf(if (p is JSONArray) (0 until p.length()).joinToString(" ") { p.opt(it).toString() } else text(p)) }
            .map { t -> t.split(Regex("[\\s,]+")).mapNotNull { it.toDoubleOrNull() }.chunked(2).filter { it.size == 2 && it[0] in 49.0..61.5 && it[1] in -9.0..2.5 }.map { Pt(it[0], it[1]) } }.filter { it.size > 1 }
        if (lines.isEmpty()) return null
        val way = first(r, "directionOnLinearSection").lowercase()
        return Closure(first(r, "idG").ifEmpty { "$start${lines[0][0]}" }, first(r, "roadName"), said.ifEmpty { first(r, "locationDescription") }, full, lines.map { facing(it, way) }, start, end, planned)
    }

    /** The line in the direction of travel. Turned round when it plainly runs against the direction the record names. */
    private fun facing(l: List<Pt>, way: String): List<Pt> {
        val want = when { way.startsWith("north") -> 0.0; way.startsWith("east") -> 90.0; way.startsWith("south") -> 180.0; way.startsWith("west") -> 270.0; else -> return l }
        return if (kotlin.math.cos(Math.toRadians(bearing(l.first(), l.last()) - want)) < -0.5) l.reversed() else l
    }

    // ---- Is it on our road? ----

    /** Full closures on this side of the road that will be in force when the car gets there. */
    fun blocking(r: Route, now: Long = System.currentTimeMillis(), closures: List<Closure> = all.value, fromKm: Double = 0.0): List<Blocked> {
        val full = closures.filter { it.full }; if (full.isEmpty() || r.km < 0.1) return emptyList()
        val marks = ArrayList<Pair<Pt, Double>>(); var k = fromKm; while (k < r.km) { marks.add(r.pointAt(k) to k); k += 0.25 }
        val grid = Grid(marks) { it.first }; val out = ArrayList<Blocked>()
        for (c in full) for (l in c.lines) {
            // A slip road runs right beside the motorway, so one that is shut on its own must match closely
            val slip = c.text.contains("slip", true) && !c.text.contains("carriageway", true); val near = if (slip) 7 else 15
            // Points every 100 m or so along the closure, each matched to our road
            val pts = l.flatMapIndexed { i, a -> val b = l.getOrNull(i + 1) ?: return@flatMapIndexed listOf(a); val n = max(1, (metres(a, b) / 100).toInt()); (0 until n).map { j -> Pt(a.lat + (b.lat - a.lat) * j / n, a.lon + (b.lon - a.lon) * j / n) } }
            var last = -1.0; var on = 0; var forward = 0; var lo = Double.MAX_VALUE; var hi = -1.0
            for (p in pts) { val m = grid.near(p, 220.0).minByOrNull { metres(it.first, p) } ?: continue
                val s = r.snap(p, max(fromKm, m.second - 0.4), min(r.km, m.second + 0.4)); if (s.offM > near) continue
                on++; if (last >= 0 && s.alongKm > last + 0.005) forward++; if (last >= 0 && s.alongKm < last - 0.005) forward--; last = s.alongKm; lo = min(lo, s.alongKm); hi = max(hi, s.alongKm) }
            // The line must run our way: the same stretch of motorway closed on the other side does not matter
            if (on < 3 || forward <= on / 3 || hi - lo < 0.12) continue
            // Joining or leaving beside a closure touches it for a moment; being on it for most of its length or a good distance does not
            if (slip && on < pts.size * 0.8) continue
            if (on < pts.size * 0.6 && hi - lo < 0.5) continue
            val at = now + (r.minutesAt(lo) - r.minutesAt(fromKm)).toLong() * 60_000
            if (at < c.start - 10 * 60_000 || (c.end != null && at > c.end)) continue
            if (c.end == null && at - now > 3 * 3_600_000L) continue // an incident hours ahead will probably have cleared
            out.add(Blocked(c, lo, hi))
        }
        return out.sortedBy { it.fromKm }
    }

    /**
     * Routes from [ask], asked again with the closed stretches left out until they are clear. [ask] takes the places to avoid.
     * When there is no way round, the first route comes back with a warning.
     */
    suspend fun around(now: Long = System.currentTimeMillis(), closures: List<Closure> = all.value, ask: suspend (List<Pt>) -> List<Route>): List<Route> {
        val first = ask(emptyList()); if (closures.none { it.full }) return first
        val hit = blocking(first[0], now, closures); val clear = first.filter { it === first[0] || blocking(it, now, closures).isEmpty() }
        if (hit.isEmpty()) return clear
        val avoid = ArrayList<Pt>(); val names = LinkedHashSet<String>(); var found = hit; var from = first[0]
        for (round in 1..3) {
            found.forEach { b -> names.add(b.closure.label); avoid.add(from.pointAt((b.fromKm + b.toKm) / 2)); if (b.toKm - b.fromKm > 3) { avoid.add(from.pointAt(b.fromKm + 0.5)); avoid.add(from.pointAt(b.toKm - 0.5)) } }
            val next = try { ask(avoid.take(45)) } catch (e: CancellationException) { throw e } catch (e: Exception) { break }
            val ok = next.filter { blocking(it, now, closures).isEmpty() }
            if (ok.isNotEmpty()) return ok.onEach { it.note = "Avoids closure on ${names.joinToString(" and ")}" }
            from = next[0]; found = blocking(from, now, closures)
        }
        return listOf(first[0].also { it.note = "Closed ahead on ${hit.map { b -> b.closure.label }.distinct().joinToString(" and ")}"; it.shut = true })
    }
}
