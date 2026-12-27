package uk.sealnav.nav

import uk.sealnav.core.*

/** Turns the route into spoken prompts, each once, at distances that suit the speed. */
class Guide {
    private var step = -1
    private var said = 0

    fun reset() {
        step = -1
        said = 0
    }

    /** next: index of the instruction ahead. toM: metres to it. */
    fun prompt(route: Route, next: Int, toM: Double, mps: Double): String? {
        if (next !in route.steps.indices) return null
        if (next != step) {
            step = next
            said = 0
        }
        val s = route.steps[next]
        val fast = mps > 22 || route.speedAt(s.alongKm - 0.2) > 85
        val marks = if (fast) doubleArrayOf(3300.0, 1650.0, 420.0) else doubleArrayOf(820.0, 330.0)
        val now = maxOf(if (fast) 170.0 else 45.0, mps * 4)
        if (toM <= now) {
            if (said >= 9) return null
            said = 9
            return s.text.trimEnd('.') + follow(route, next)
        }
        if (s.turn == Turn.STRAIGHT && !fast) return null
        for (i in marks.indices.reversed()) if (toM <= marks[i]) {
            if (said > i) return null
            said = i + 1
            // Too late for a distance call: the "now" prompt is seconds away
            if (toM < now * 1.6) return null
            return "In ${spoken(toM)}, ${s.text.replaceFirstChar { it.lowercase() }.trimEnd('.')}"
        }
        return null
    }

    private fun follow(route: Route, i: Int): String {
        val n = route.steps.getOrNull(i + 1) ?: return ""
        return if (n.turn != Turn.STRAIGHT && (n.alongKm - route.steps[i].alongKm) < 0.16)
            ", then ${n.text.replaceFirstChar { it.lowercase() }.trimEnd('.')}"
        else ""
    }

    companion object {
        fun spoken(m: Double): String {
            if (Units.metric)
                return when {
                    m >= 1750 -> "${Math.round(m / 1000)} kilometres"
                    m >= 1250 -> "one and a half kilometres"
                    m >= 875 -> "one kilometre"
                    m >= 250 -> "${Math.round(m / 100) * 100} metres"
                    else -> "${maxOf(50, (Math.round(m / 50) * 50).toInt())} metres"
                }
            val mi = m / 1609.344
            return when {
                mi > 1.75 -> "${Math.round(mi)} miles"
                mi > 1.3 -> "one and a half miles"
                mi > 0.88 -> "one mile"
                mi > 0.62 -> "three quarters of a mile"
                mi > 0.4 -> "half a mile"
                mi > 0.21 -> "a quarter of a mile"
                else -> "${maxOf(50, (Math.round(m * 1.09361 / 50) * 50).toInt())} yards"
            }
        }
    }
}
