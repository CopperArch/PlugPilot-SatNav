package uk.sealnav.data

import uk.sealnav.core.Charger

/** How a charger is paid for, as far as the data says. */
enum class Pay {
    CARD,
    ON_THE_SPOT,
    SIGN_UP,
    UNKNOWN,
}

/** Charging networks: their websites, for joining and paying before a trip, and how each charger is paid. */
object Networks {
    /** Pays through its own app only at many sites, whatever the site's entry says. */
    private const val APP_NETWORK = "Tesla"

    @Volatile private var sites: Map<Pair<String, String>, String> = emptyMap()

    fun load(lines: Sequence<String>) {
        val m = HashMap<Pair<String, String>, String>()
        for (l in lines) {
            val f = l.split('\t')
            if (f.size >= 3 && f[2].startsWith("http")) m[f[0] to f[1]] = f[2]
        }
        sites = m
    }

    /** The network's own website for the charger's country, or null when it isn't known. */
    fun website(c: Charger): String? =
        if (c.operator.isBlank()) null else sites[c.operator to c.country]

    /** [card] is true when the network itself reports a card reader there. */
    fun pay(c: Charger, card: Boolean): Pay =
        when {
            card -> Pay.CARD
            c.operator == APP_NETWORK || c.pay == "M" -> Pay.SIGN_UP
            c.pay == "P" -> Pay.ON_THE_SPOT
            else -> Pay.UNKNOWN
        }

    fun advice(c: Charger, card: Boolean): String {
        val who = c.operator.ifBlank { "the network" }
        return when (pay(c, card)) {
            Pay.CARD -> "Takes card payment, so you don't need to sign up."
            Pay.ON_THE_SPOT -> "Listed as pay when you get there. You don't usually need to sign up."
            Pay.SIGN_UP ->
                "You may not be able to pay by card here. Sign up with $who before you set off."
            Pay.UNKNOWN ->
                "Card payment isn't confirmed here. To be safe, sign up with $who before you set off."
        }
    }

    /** What to sort out before a trip, for its charging stops. Null when every stop is fine. */
    fun beforeTrip(stops: List<Charger>, card: (Charger) -> Boolean): String? {
        fun names(p: Pay) =
            stops
                .filter { pay(it, card(it)) == p }
                .map { it.operator.ifBlank { it.name } }
                .distinct()
                .joinToString(", ")
        val join = names(Pay.SIGN_UP)
        val check = names(Pay.UNKNOWN)
        return listOfNotNull(
                if (join.isEmpty()) null else "Sign up before you set off: $join.",
                if (check.isEmpty()) null else "Card payment not confirmed: $check.",
            )
            .ifEmpty { null }
            ?.joinToString(" ", postfix = " Tap a stop to join or pay online.")
    }
}
