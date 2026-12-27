package uk.sealnav.ui

import androidx.compose.animation.*
import androidx.compose.animation.core.*
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.shape.*
import androidx.compose.foundation.text.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.draw.*
import androidx.compose.ui.focus.*
import androidx.compose.ui.graphics.*
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.*
import androidx.compose.ui.text.style.*
import androidx.compose.ui.unit.*
import kotlin.math.roundToInt
import kotlinx.coroutines.*
import uk.sealnav.R
import uk.sealnav.core.*
import uk.sealnav.data.*
import uk.sealnav.map.*
import uk.sealnav.nav.*

// Planning a trip and choosing a route.

@Composable
fun PlanningCard(st: NavState) =
    Panel(Modifier.fillMaxWidth()) {
        Row(Modifier.padding(20.dp), verticalAlignment = Alignment.CenterVertically) {
            CircularProgressIndicator(Modifier.size(28.dp), strokeWidth = 3.dp)
            Column(Modifier.weight(1f).padding(horizontal = 16.dp)) {
                Text("Planning your trip", fontWeight = FontWeight.SemiBold, fontSize = 17.sp)
                Text(
                    "Checking roads, weather, hills and chargers to ${st.dest?.name}",
                    color = soft,
                    fontSize = 13.5.sp,
                )
            }
            TextButton({ Nav.stop() }) { Text("Cancel") }
        }
    }

@Composable
fun PreviewCard(st: NavState, wide: Boolean, show: (Charger) -> Unit, battery: () -> Unit) {
    val o = st.options.getOrNull(st.chosen) ?: return
    val t = o.trip
    val stops = o.stops
    val prefs by Store.settings.collectAsState()
    Panel(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Row(verticalAlignment = Alignment.Bottom) {
                        Text(
                            duration(o.totalMin),
                            fontSize = 27.sp,
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.primary,
                        )
                        Text(
                            "  arrive ${clock(o.totalMin)}",
                            Modifier.padding(bottom = 4.dp),
                            color = soft,
                            fontSize = 15.sp,
                        )
                    }
                    Text(
                        listOfNotNull(
                                st.dest?.name,
                                miles((t?.route ?: o.route).km * 1000),
                                if (o.route.toll) "tolls" else null,
                                if (o.route.ferry) "ferry" else null,
                            )
                            .joinToString(" · "),
                        color = soft,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                IconButton({ Nav.stop() }) { Ic(R.drawable.ic_close, "Cancel trip", soft) }
            }
            if (st.options.size > 1)
                Row(
                    Modifier.padding(top = 10.dp).horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    st.options.forEachIndexed { i, x ->
                        val on = i == st.chosen
                        Surface(
                            { Nav.choose(i) },
                            shape = RoundedCornerShape(14.dp),
                            color =
                                if (on) MaterialTheme.colorScheme.primaryContainer
                                else MaterialTheme.colorScheme.surfaceVariant,
                        ) {
                            Column(Modifier.padding(horizontal = 14.dp, vertical = 8.dp)) {
                                Text(
                                    duration(x.totalMin),
                                    fontWeight = FontWeight.Bold,
                                    fontSize = 15.sp,
                                )
                                Text(
                                    via(x.route) +
                                        if (x.stops.isEmpty()) "" else " · ${x.stops.size} ⚡",
                                    fontSize = 12.5.sp,
                                    color = soft,
                                )
                            }
                        }
                    }
                }
            Column(
                Modifier.padding(top = 12.dp)
                    .heightIn(max = if (wide) 210.dp else 260.dp)
                    .verticalScroll(rememberScrollState())
            ) {
                Timeline(
                    R.drawable.ic_my_location,
                    "Now",
                    clock(0.0),
                    st.soc.roundToInt(),
                    first = true,
                    onBattery = battery,
                )
                var at = 0.0
                var from = 0.0
                stops.forEachIndexed { i, s ->
                    val drive = if (t != null) t.route.minutesAt(t.route.legEnds[i]) - from else 0.0
                    if (t != null) {
                        from += drive
                        at += drive
                    }
                    Timeline(
                        R.drawable.ic_ev_station,
                        s.charger.operator.ifBlank { s.charger.name },
                        if (t != null) clock(at) else "",
                        s.arrive,
                        s.leave,
                        "Charge ${s.minutes} min · ${s.charger.kw.roundToInt()} kW · ${s.charger.stalls} ${if (s.charger.stalls == 1) "plug" else "plugs"}",
                        (if (s.charger.name.equals(s.charger.operator, true))
                            s.charger.address.substringAfter(", ").ifEmpty { null }
                        else s.charger.name.takeIf { s.charger.operator.isNotBlank() }),
                        onOpen = { show(s.charger) },
                    )
                    at += s.minutes + Planner.STOP_OVERHEAD
                }
                Timeline(
                    R.drawable.ic_flag,
                    st.dest?.name ?: "",
                    clock(o.totalMin),
                    t?.plan?.arrivePercent ?: o.draft.arrivePercent,
                    last = true,
                )
            }
            val r = t?.route ?: o.route
            if (r.note.isNotEmpty())
                Text(
                    r.note,
                    Modifier.padding(top = 8.dp),
                    color = if (r.shut) Red else Teal,
                    fontWeight = FontWeight.SemiBold,
                    fontSize = 14.sp,
                )
            Text(
                listOf(
                        if (!r.liveTraffic)
                            (if (Closures.current()) "England closures checked"
                            else "No live traffic")
                        else if (r.delayMin > 0) "${r.delayMin} min of traffic" else "Clear roads",
                        if (o.cond.known) "${o.cond.tempC.roundToInt()}°C" else null,
                        if (stops.isEmpty()) "no charging needed"
                        else "charging ${stops.sumOf { it.minutes }} min",
                    )
                    .filterNotNull()
                    .joinToString(" · "),
                Modifier.padding(top = 8.dp, bottom = 12.dp),
                color = soft,
                fontSize = 13.sp,
            )
            if (stops.isEmpty() && t != null) {
                val back = Advice.afterReturn(t.plan.arrivePercent, st.soc)
                Text(
                    if (back >= prefs.reserve) "Enough to get back too, with about $back% left"
                    else "You'll need to charge to get back",
                    Modifier.padding(bottom = 12.dp),
                    color = if (back >= prefs.reserve) Teal else Amber,
                    fontSize = 14.sp,
                )
            }
            Networks.beforeTrip(stops.map { it.charger }) { ChargerDetails.saved(it).card }?.let {
                Text(it, Modifier.padding(bottom = 12.dp), color = Amber, fontSize = 14.sp)
            }
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Quiet("Clear") { Nav.stop() }
                Quiet("Demo") { if (t != null) Nav.start(true) }
                Big(
                    if (st.confirming) "Checking chargers…" else "Start",
                    if (st.confirming) null else R.drawable.ic_nav,
                    Modifier.weight(1f),
                    enabled = t != null && !st.confirming,
                ) {
                    Nav.start()
                }
            }
        }
    }
}

/** The biggest road on the route, which is how people tell routes apart. */
private fun via(r: Route): String =
    r.steps
        .filter { it.mainRoad.isNotBlank() }
        .let { all -> all.filter { Regex("[AMB]\\d+.*").matches(it.mainRoad) }.ifEmpty { all } }
        .groupBy { it.mainRoad.substringBefore(" / ") }
        .entries
        .sortedByDescending { (_, s) -> s.sumOf { it.minutes } }
        .take(2)
        .joinToString(", ") { it.key }
        .ifEmpty { "Route" }

@Composable
private fun Timeline(
    icon: Int,
    title: String,
    time: String,
    soc: Int,
    leave: Int? = null,
    detail: String? = null,
    detail2: String? = null,
    first: Boolean = false,
    last: Boolean = false,
    onOpen: (() -> Unit)? = null,
    onBattery: (() -> Unit)? = null,
) =
    Row(
        Modifier.clip(RoundedCornerShape(12.dp))
            .then(
                if (onOpen != null)
                    Modifier.clickable(onClickLabel = "Charger details") { onOpen() }
                else Modifier
            )
            .height(IntrinsicSize.Min)
    ) {
        val c = MaterialTheme.colorScheme.outlineVariant
        val charge = leave != null
        Column(
            Modifier.width(34.dp).fillMaxHeight(),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Box(Modifier.width(3.dp).height(8.dp).background(if (first) Color.Transparent else c))
            Box(
                Modifier.size(28.dp)
                    .background(
                        if (charge) Teal else MaterialTheme.colorScheme.surfaceVariant,
                        CircleShape,
                    ),
                contentAlignment = Alignment.Center,
            ) {
                Ic(
                    icon,
                    tint = if (charge) Color.White else MaterialTheme.colorScheme.onSurface,
                    size = 16.dp,
                )
            }
            Box(Modifier.width(3.dp).weight(1f).background(if (last) Color.Transparent else c))
        }
        Column(Modifier.weight(1f).padding(start = 10.dp, top = 9.dp, bottom = 9.dp)) {
            Text(
                title,
                fontWeight = FontWeight.SemiBold,
                fontSize = 16.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (detail2 != null)
                Text(
                    detail2,
                    fontSize = 13.sp,
                    color = soft,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            if (detail != null) Text(detail, fontSize = 13.sp, color = soft)
        }
        Column(Modifier.padding(top = 6.dp), horizontalAlignment = Alignment.End) {
            if (leave != null)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("$soc%", fontWeight = FontWeight.Bold, color = socColour(soc))
                    Text(" → ", color = soft)
                    Text("$leave%", fontWeight = FontWeight.Bold, color = Teal)
                }
            else BatteryPill(soc, onClick = onBattery)
            if (time.isNotEmpty() && !first) Text(time, fontSize = 13.sp, color = soft)
        }
    }
