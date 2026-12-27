package uk.sealnav.core

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlin.math.roundToInt

/** A country the app covers: how it measures speed and which side it drives on. */
data class Country(val code: String, val name: String, val left: Boolean = false, val metric: Boolean = true)

val COUNTRIES =
    listOf(
        Country("GB", "United Kingdom", left = true, metric = false),
        Country("IE", "Ireland", left = true),
        Country("AL", "Albania"),
        Country("AD", "Andorra"),
        Country("AT", "Austria"),
        Country("BE", "Belgium"),
        Country("BA", "Bosnia and Herzegovina"),
        Country("BG", "Bulgaria"),
        Country("HR", "Croatia"),
        Country("CY", "Cyprus", left = true),
        Country("CZ", "Czechia"),
        Country("DK", "Denmark"),
        Country("EE", "Estonia"),
        Country("FI", "Finland"),
        Country("FR", "France"),
        Country("DE", "Germany"),
        Country("GR", "Greece"),
        Country("HU", "Hungary"),
        Country("IS", "Iceland"),
        Country("IT", "Italy"),
        Country("XK", "Kosovo"),
        Country("LV", "Latvia"),
        Country("LI", "Liechtenstein"),
        Country("LT", "Lithuania"),
        Country("LU", "Luxembourg"),
        Country("MT", "Malta", left = true),
        Country("MD", "Moldova"),
        Country("MC", "Monaco"),
        Country("ME", "Montenegro"),
        Country("NL", "Netherlands"),
        Country("MK", "North Macedonia"),
        Country("NO", "Norway"),
        Country("PL", "Poland"),
        Country("PT", "Portugal"),
        Country("RO", "Romania"),
        Country("SM", "San Marino"),
        Country("RS", "Serbia"),
        Country("SK", "Slovakia"),
        Country("SI", "Slovenia"),
        Country("ES", "Spain"),
        Country("SE", "Sweden"),
        Country("CH", "Switzerland"),
        Country("UA", "Ukraine"),
    )

fun country(code: String): Country = COUNTRIES.firstOrNull { it.code == code } ?: COUNTRIES[0]

/** Countries whose law bans warning drivers of speed cameras and police checks. */
val NO_CAMERA_WARNINGS = setOf("FR", "DE", "CH", "CY")

/** Miles or kilometres. Speeds are kept in mph inside the app and turned into the shown unit here.
 * Compose state, so everything on screen redraws when the unit changes. */
object Units {
    /** Show kilometres. */
    var metric by mutableStateOf(false)
    /** The road signs here are in kilometres. */
    var signsMetric by mutableStateOf(false)

    val label
        get() = if (metric) "km/h" else "mph"

    val spoken
        get() = if (metric) "kilometres an hour" else "miles an hour"

    fun speed(mph: Int) = if (metric) (mph * 1.609344).roundToInt() else mph

    /** A speed limit as signed: whole tens where signs are in kilometres. */
    fun limit(mph: Int) =
        when {
            !metric -> mph
            signsMetric -> (mph * 1.609344 / 10).roundToInt() * 10
            else -> (mph * 1.609344).roundToInt()
        }

    /** A speed to aim for, in steps of five. */
    fun advice(mph: Int) = if (metric) (mph * 1.609344 / 5).toInt() * 5 else mph
}
