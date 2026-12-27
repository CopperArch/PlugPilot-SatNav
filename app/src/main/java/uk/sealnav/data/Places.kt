package uk.sealnav.data

import org.json.JSONObject
import uk.sealnav.core.COUNTRIES
import uk.sealnav.core.Pt
import uk.sealnav.core.metres

/**
 * Destination search: UK postcodes from postcodes.io, everything else from Photon, or TomTom when a
 * key is set.
 */
object Places {
    private val POSTCODE = Regex("^([A-Z]{1,2}[0-9][A-Z0-9]?) ?([0-9][A-Z]{2})$")
    private val LATLON = Regex("^(-?\\d{1,2}\\.\\d+)[ ,]+(-?\\d{1,3}\\.\\d+)$")

    fun postcode(q: String): String? =
        POSTCODE.find(q.trim().uppercase().replace(Regex("\\s+"), " "))?.let {
            "${it.groupValues[1]} ${it.groupValues[2]}"
        }

    suspend fun search(q: String, near: Pt?, tomtomKey: String): List<Place> {
        val t = q.trim()
        if (t.length < 2) return emptyList()
        LATLON.find(t)?.let { m ->
            val p = Pt(m.groupValues[1].toDouble(), m.groupValues[2].toDouble())
            if (p.lat in -90.0..90.0 && p.lon in -180.0..180.0)
                return listOf(Place("Dropped pin", "%.5f, %.5f".format(p.lat, p.lon), p))
        }
        postcode(t)?.let { pc ->
            try {
                return listOf(
                    parsePostcode(Net.get("https://api.postcodes.io/postcodes/${Net.enc(pc)}"))
                )
            } catch (e: HttpError) {
                if (e.code != 404) throw e
            }
        }
        if (tomtomKey.isNotBlank())
            try {
                val bias = near?.let { "&lat=${it.lat}&lon=${it.lon}" } ?: ""
                return parseTomTom(
                    Net.get(
                        "https://api.tomtom.com/search/2/search/${Net.enc(t)}.json?countrySet=${COUNTRIES.filter { it.code != "XK" }.joinToString(",") { it.code }}&limit=10&typeahead=true&language=en-GB$bias&key=${Net.enc(tomtomKey)}"
                    )
                )
            } catch (e: HttpError) {
                /* fall through to the free service */
            }
        val bias =
            near?.let { "&lat=${it.lat}&lon=${it.lon}&zoom=10&location_bias_scale=0.4" }
                ?: "&lat=52.8&lon=-1.6&zoom=6"
        return parsePhoton(
            Net.get(
                "https://photon.komoot.io/api/?q=${Net.enc(t)}&limit=15&lang=en&bbox=-25,34,34.6,71.5$bias"
            ),
            here(near),
        )
    }

    suspend fun nameOf(p: Pt): Place {
        val r = runCatching {
            parsePhoton(
                    Net.get(
                        "https://photon.komoot.io/reverse?lat=${p.lat}&lon=${p.lon}&lang=en&limit=1",
                        retries = 0,
                        timeoutMs = 5000,
                    )
                )
                .firstOrNull()
        }
            .getOrNull()
        return Place(r?.name ?: "Dropped pin", r?.detail ?: "%.5f, %.5f".format(p.lat, p.lon), p)
    }

    fun parsePostcode(json: String): Place {
        val r = JSONObject(json).getJSONObject("result")
        val area =
            listOf(r.str("admin_district"), r.str("region").ifEmpty { r.str("country") })
                .filter { it.isNotEmpty() }
                .distinct()
        return Place(
            r.getString("postcode"),
            area.joinToString(", "),
            Pt(r.getDouble("latitude"), r.getDouble("longitude")),
        )
    }

    /** The country the driver is in, or comes from when that isn't known. */
    private fun here(p: Pt?) = p?.let { Pois.countryAt(it) } ?: Store.settings.value.home

    /** Places outside the [local] country say which country they are in. */
    fun parsePhoton(json: String, local: String = "GB"): List<Place> {
        val f = JSONObject(json).getJSONArray("features")
        val out = ArrayList<Place>()
        for (i in 0 until f.length()) {
            val o = f.getJSONObject(i)
            val c = o.getJSONObject("geometry").getJSONArray("coordinates")
            val p = o.getJSONObject("properties")
            val street =
                listOf(p.str("housenumber"), p.str("street"))
                    .filter { it.isNotEmpty() }
                    .joinToString(" ")
            val name = p.str("name").ifEmpty { street }.ifEmpty { p.str("postcode") }
            if (name.isEmpty()) continue
            val detail =
                listOf(
                        if (street == name) "" else street,
                        p.str("city").ifEmpty { p.str("district") },
                        p.str("county"),
                        p.str("postcode"),
                    )
                    .filter { it.isNotEmpty() && it != name }
                    .distinct()
                    .joinToString(", ")
                    .ifEmpty { p.str("country") }
            val cc = p.str("countrycode").uppercase()
            val abroad = cc.isNotEmpty() && cc != local
            val place =
                Place(
                    name,
                    if (abroad && !detail.endsWith(p.str("country"))) "$detail, ${p.str("country")}"
                    else detail,
                    Pt(c.getDouble(1), c.getDouble(0)),
                )
            if (out.none { it.name == name && metres(it.pos, place.pos) < 400 }) out.add(place)
        }
        return out
    }

    fun parseTomTom(json: String): List<Place> {
        val r = JSONObject(json).getJSONArray("results")
        return (0 until r.length())
            .map { r.getJSONObject(it) }
            .map { o ->
                val a = o.getJSONObject("address")
                val pos = o.getJSONObject("position")
                val full = a.str("freeformAddress")
                val poi = o.optJSONObject("poi")?.str("name") ?: ""
                Place(
                    poi.ifEmpty { full },
                    if (poi.isEmpty()) a.str("countrySubdivision") else full,
                    Pt(pos.getDouble("lat"), pos.getDouble("lon")),
                )
            }
    }
}

/** optString returns the word "null" for JSON nulls; this does not. */
fun JSONObject.str(k: String): String = if (isNull(k)) "" else optString(k).trim()
