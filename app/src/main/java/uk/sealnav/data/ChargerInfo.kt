package uk.sealnav.data

import java.io.IOException
import java.time.Instant
import java.time.LocalTime
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import org.json.JSONArray
import org.json.JSONObject
import uk.sealnav.core.*

/** One kind of plug at a site. [free] is null when the operator doesn't say. */
data class Plug(
    val type: String,
    val kw: Double,
    val count: Int,
    val free: Int? = null,
    val broken: Int = 0,
    val price: String = "",
) {
    val fits
        get() = type == "CCS" || type == "Type 2"
}

data class ChargerInfo(
    val plugs: List<Plug>,
    val address: String = "",
    val hours: String = "",
    val notes: String = "",
    val card: Boolean = false,
    /** Pence per kWh right now for the plug the car would use, when known. */
    val pence: Double? = null,
    val statusAt: Instant? = null,
    val priceAt: Instant? = null,
    val source: String = "",
) {
    val live
        get() = statusAt != null

    val ccs
        get() = plugs.filter { it.type == "CCS" }
}

/**
 * What a charger offers, what it costs and what is free. Saved details show at once; fresh ones are
 * fetched every time.
 */
object ChargerDetails {
    private const val BASE = "https://mcrdavid.github.io/OEVM/data"
    private val last = ConcurrentHashMap<String, ChargerInfo>()

    /** The newest details already on the phone. */
    fun saved(c: Charger): ChargerInfo =
        last[c.id]
            ?: ChargerInfo(
                sort(
                    c.plugs
                        .split(';')
                        .mapNotNull { p ->
                            val f = p.split(':')
                            if (f.size < 3) null
                            else
                                Plug(
                                    f[0],
                                    f[1].toDoubleOrNull() ?: return@mapNotNull null,
                                    f[2].toIntOrNull() ?: 0,
                                )
                        }
                        .ifEmpty { listOf(Plug("CCS", c.kw, c.stalls)) }
                )
            )

    /** Fetches status and prices now. Null when no live source covers this charger. */
    suspend fun fresh(c: Charger, ocmKey: String = Store.settings.value.ocmKey): ChargerInfo? {
        val parts = coroutineScope {
            c.live
                .map { key ->
                    async {
                        // Status is refreshed hourly in a separate file. Without it the daily
                        // status still shows, with its own time
                        val status = async {
                            try {
                                Net.get(
                                    "$BASE/live/${key.take(2)}.json",
                                    timeoutMs = 9000,
                                    retries = 0,
                                )
                            } catch (e: IOException) {
                                null
                            }
                        }
                        val site =
                            try {
                                Net.get(
                                    "$BASE/loc/${key.take(2)}/$key.json",
                                    timeoutMs = 9000,
                                    retries = 1,
                                )
                            } catch (e: HttpError) {
                                if (e.code == 404) null else throw e
                            }
                        site?.let { parse(it, status.await(), key) }
                    }
                }
                .awaitAll()
                .filterNotNull()
        }
        val info =
            when {
                parts.isNotEmpty() -> merge(parts)
                ocmKey.isNotBlank() ->
                    parseOcm(
                        Net.get(
                            "https://api.openchargemap.io/v3/poi?latitude=${c.pos.lat}&longitude=${c.pos.lon}&distance=0.15&distanceunit=KM&maxresults=5&compact=false&verbose=false&key=${Net.enc(ocmKey)}",
                            timeoutMs = 9000,
                            retries = 1,
                        )
                    )
                else -> null
            }
        if (info != null) last[c.id] = info
        return info
    }

    private val TYPES =
        mapOf(
            "IEC_62196_T2_COMBO" to "CCS",
            "CHADEMO" to "CHAdeMO",
            "IEC_62196_T2" to "Type 2",
            "IEC_62196_T1" to "Type 1",
            "DOMESTIC_G" to "3-pin",
        )
    private val ORDER = listOf("CCS", "Type 2", "CHAdeMO")

    fun parse(
        site: String,
        status: String?,
        key: String,
        at: LocalTime = LocalTime.now(),
    ): ChargerInfo {
        val o = JSONObject(site)
        val l = o.getJSONObject("location")
        val evses = l.getJSONArray("evses")
        val now = status?.let { JSONObject(it).optJSONObject("locations")?.optJSONObject(key) }
        val fresh = HashMap<String, String>()
        now?.optJSONArray("evses")?.each { fresh[it.str("uid")] = it.str("status") }
        val prices = HashMap<String, String>()
        o.optJSONArray("prices")?.each {
            if (it.str("state") != "unknown")
                prices[it.str("evse_uid") + "/" + it.str("connector_id")] =
                    if (it.str("state") == "free_confirmed") "Free" else it.str("text")
        }
        class Tally(
            var count: Int = 0,
            var free: Int = 0,
            var broken: Int = 0,
            var unknown: Int = 0,
            val prices: LinkedHashSet<String> = LinkedHashSet(),
        )
        val t = LinkedHashMap<Pair<String, Double>, Tally>()
        var card = false
        evses.each { e ->
            val st = fresh[e.str("uid")] ?: e.str("status")
            if (st == "removed" || st == "planned") return@each
            e.optJSONArray("capabilities")?.let { a ->
                for (i in 0 until a.length()) if (
                    a.optString(i) in
                        setOf(
                            "credit_card_payable",
                            "debit_card_payable",
                            "contactless_card_support",
                        )
                )
                    card = true
            }
            // One bay can offer several plugs, so each kind counts once per bay
            val seen = HashSet<Pair<String, Double>>()
            e.getJSONArray("connectors").each { c ->
                val k =
                    (TYPES[c.str("standard")] ?: c.str("standard").replace('_', ' ')) to
                        c.optDouble("max_kw", 0.0).let { if (it.isNaN()) 0.0 else it }
                val x = t.getOrPut(k) { Tally() }
                prices[e.str("uid") + "/" + c.str("id")]?.let { x.prices.add(it) }
                if (seen.add(k)) {
                    x.count++
                    when (st) {
                        "available" -> x.free++
                        "out_of_order",
                        "inoperative",
                        "blocked" -> x.broken++
                        "charging",
                        "reserved" -> {}
                        else -> x.unknown++
                    }
                }
            }
        }
        val plugs =
            sort(
                t.map { (k, x) ->
                    Plug(
                        k.first,
                        k.second,
                        x.count,
                        if (x.unknown == x.count) null else x.free,
                        x.broken,
                        x.prices.joinToString("\nor "),
                    )
                }
            )
        val a = l.optJSONObject("address")
        val h = l.optJSONObject("opening_hours")
        val p = l.optJSONObject("provenance")
        return ChargerInfo(
            plugs,
            listOf("street", "city", "postal_code")
                .mapNotNull { a?.str(it)?.ifEmpty { null } }
                .joinToString(", "),
            if (h?.optBoolean("twenty_four_seven") == true) "Open 24 hours"
            else hours(h?.optJSONArray("regular_hours")),
            l.str("directions"),
            card,
            best(plugs)?.let { pence(it.price, at) },
            instant(now?.str("fetched_at") ?: p?.str("fetched_at")),
            instant(p?.str("fetched_at")),
            l.optJSONObject("operator")?.str("name") ?: "",
        )
    }

    fun parseOcm(json: String): ChargerInfo? {
        val o =
            JSONArray(json)
                .let { a -> (0 until a.length()).map { a.getJSONObject(it) } }
                .firstOrNull { it.optJSONArray("Connections")?.length() ?: 0 > 0 } ?: return null
        val n = LinkedHashMap<Pair<String, Double>, Int>()
        o.getJSONArray("Connections").each { c ->
            val type =
                when (c.optInt("ConnectionTypeID")) {
                    33 -> "CCS"
                    2 -> "CHAdeMO"
                    25,
                    1036 -> "Type 2"
                    1 -> "Type 1"
                    else -> "Other"
                }
            n.merge(
                type to c.optDouble("PowerKW", 0.0).let { if (it.isNaN()) 0.0 else it },
                maxOf(1, c.optInt("Quantity", 1)),
                Int::plus,
            )
        }
        val a = o.getJSONObject("AddressInfo")
        val cost = o.str("UsageCost")
        return ChargerInfo(
            sort(n.map { (k, q) -> Plug(k.first, k.second, q, price = cost) }),
            listOf("AddressLine1", "Town", "Postcode")
                .map { a.str(it) }
                .filter { it.isNotEmpty() }
                .joinToString(", "),
            pence = pence(cost, LocalTime.now()),
            priceAt = if (cost.isEmpty()) null else instant(o.str("DateLastVerified")),
            source = "Open Charge Map",
        )
    }

    private fun merge(p: List<ChargerInfo>): ChargerInfo {
        if (p.size == 1) return p[0]
        val plugs =
            sort(
                p.flatMap { it.plugs }
                    .groupBy { it.type to it.kw }
                    .map { (k, l) ->
                        Plug(
                            k.first,
                            k.second,
                            l.sumOf { it.count },
                            if (l.all { it.free == null }) null else l.sumOf { it.free ?: 0 },
                            l.sumOf { it.broken },
                            l.map { it.price }
                                .filter { it.isNotEmpty() }
                                .distinct()
                                .joinToString("\nor "),
                        )
                    }
            )
        return p[0].copy(
            plugs = plugs,
            card = p.any { it.card },
            pence = p.firstNotNullOfOrNull { it.pence },
            statusAt = p.mapNotNull { it.statusAt }.minOrNull(),
            priceAt = p.mapNotNull { it.priceAt }.minOrNull(),
        )
    }

    private fun sort(l: List<Plug>) =
        l.sortedWith(
            compareBy({ ORDER.indexOf(it.type).let { i -> if (i < 0) 9 else i } }, { -it.kw })
        )

    private fun best(l: List<Plug>) =
        l.filter { it.type == "CCS" && it.price.isNotEmpty() }.maxByOrNull { it.kw }

    private val FLAT =
        Regex("^(?:£(\\d+\\.\\d+)|(\\d+(?:\\.\\d+)?)p) ?(?:per |/)kWh", RegexOption.IGNORE_CASE)
    private val BAND =
        Regex("^(midnight|\\d\\d:\\d\\d) to (midnight|\\d\\d:\\d\\d): (\\d+(?:\\.\\d+)?)p per kWh")

    /**
     * The price per kWh at a time of day. Only wordings understood in full give a figure; anything
     * else is left as text.
     */
    fun pence(text: String, at: LocalTime): Double? {
        if (text == "Free") return 0.0
        val lines = text.lines()
        if (lines.any { it.startsWith("or ") }) return null
        FLAT.find(lines[0])?.let { m ->
            return m.groupValues[1].toDoubleOrNull()?.times(100) ?: m.groupValues[2].toDouble()
        }
        if (lines[0] != "Every day:") return null
        fun min(s: String) =
            if (s == "midnight") 0 else s.take(2).toInt() * 60 + s.takeLast(2).toInt()
        val t = at.hour * 60 + at.minute
        return lines.firstNotNullOfOrNull { l ->
            BAND.find(l)?.let { m ->
                val a = min(m.groupValues[1])
                val b = min(m.groupValues[2]).let { if (it == 0) 1440 else it }
                if (if (a < b) t in a until b else t >= a || t < b) m.groupValues[3].toDouble()
                else null
            }
        }
    }

    private val DAYS = listOf("", "Mon", "Tue", "Wed", "Thu", "Fri", "Sat", "Sun")

    private fun hours(a: JSONArray?): String {
        if (a == null || a.length() == 0) return ""
        val l = ArrayList<Pair<Int, String>>()
        a.each {
            val d = it.optInt("weekday")
            if (d in 1..7) l.add(d to "${it.str("period_begin")}–${it.str("period_end")}")
        }
        return if (l.size == 7 && l.map { it.second }.distinct().size == 1)
            "Open ${l[0].second} daily"
        else l.joinToString(", ") { "${DAYS[it.first]} ${it.second}" }
    }

    private fun instant(s: String?): Instant? =
        s?.ifEmpty { null }?.let { runCatching { Instant.parse(it) }.getOrNull() }

    private inline fun JSONArray.each(f: (JSONObject) -> Unit) {
        for (i in 0 until length()) f(getJSONObject(i))
    }
}

/**
 * "about £31 to charge from 20% to 80%", energy into the battery plus typical losses at the
 * charger.
 */
fun chargeCost(car: Car, from: Int, to: Int, pence: Double): String =
    "£%.2f"
        .format(
            java.util.Locale.UK,
            car.usableKwh * (to - from).coerceAtLeast(0) / 100 * 1.06 * pence / 100,
        )

fun ago(t: Instant, now: Instant = Instant.now()): String {
    val m = java.time.Duration.between(t, now).toMinutes().coerceAtLeast(0)
    return when {
        m < 2 -> "just now"
        m < 60 -> "$m min ago"
        m < 120 -> "1 hour ago"
        m < 48 * 60 -> "${m / 60} hours ago"
        else -> "${m / 1440} days ago"
    }
}
