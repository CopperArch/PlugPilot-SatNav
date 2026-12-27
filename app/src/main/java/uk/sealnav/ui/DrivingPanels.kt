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

// Shown during a trip.

@Composable
fun Banner(st: NavState) =
    Panel(Modifier.fillMaxWidth(), color = Guide) {
        val s = st.step
        Column {
            Row(
                Modifier.padding(horizontal = 18.dp, vertical = 15.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (st.rerouting) {
                    CircularProgressIndicator(Modifier.size(38.dp), Color.White, 4.dp)
                    Text(
                        "Updating route",
                        Modifier.padding(start = 18.dp),
                        color = Color.White,
                        fontSize = 23.sp,
                        fontWeight = FontWeight.Bold,
                    )
                } else if (s == null)
                    Text(
                        "Head to the route",
                        color = Color.White,
                        fontSize = 22.sp,
                        fontWeight = FontWeight.Bold,
                    )
                else {
                    Box(contentAlignment = Alignment.Center) {
                        Ic(s.icon(), null, Color.White, 58.dp)
                        if (s.turn == Turn.ROUNDABOUT && s.roundaboutExit > 0)
                            Text(
                                "${s.roundaboutExit}",
                                Modifier.align(Alignment.BottomEnd)
                                    .background(Color.White, CircleShape)
                                    .padding(horizontal = 7.dp, vertical = 1.dp),
                                color = Guide,
                                fontWeight = FontWeight.Black,
                                fontSize = 15.sp,
                            )
                    }
                    Column(Modifier.padding(start = 16.dp).weight(1f)) {
                        Text(
                            miles(st.stepM),
                            color = Color.White,
                            fontSize = 32.sp,
                            fontWeight = FontWeight.Black,
                            lineHeight = 34.sp,
                        )
                        Text(
                            headline(s),
                            color = Color.White.copy(alpha = 0.94f),
                            fontSize = 18.sp,
                            fontWeight = FontWeight.Medium,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                            lineHeight = 22.sp,
                        )
                    }
                }
            }
            val n = st.then
            if (s != null && n != null && !st.rerouting && (n.alongKm - s.alongKm) < 0.5)
                Row(
                    Modifier.fillMaxWidth()
                        .background(Color.Black.copy(alpha = 0.2f))
                        .padding(horizontal = 20.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text("Then", color = Color.White.copy(alpha = 0.85f), fontSize = 15.sp)
                    Spacer(Modifier.width(9.dp))
                    Ic(n.icon(), n.text, Color.White, 24.dp)
                }
        }
    }

/** Signs first: junction number and where it goes, then the road, then the plain instruction. */
fun headline(s: Step): String =
    when {
        s.turn == Turn.ARRIVE || s.turn == Turn.WAYPOINT -> s.text.trimEnd('.')
        s.exit.isNotEmpty() ->
            "Junction ${s.exit}" +
                (s.toward.ifEmpty { s.road }.let { if (it.isEmpty()) "" else " · $it" })
        s.toward.isNotEmpty() ->
            listOf(s.road, s.toward).filter { it.isNotEmpty() }.joinToString(" · ")
        s.road.isNotEmpty() -> s.road
        else -> s.text.trimEnd('.')
    }

@Composable
fun SpeedBadge(st: NavState, modifier: Modifier) {
    val over = st.limitMph > 0 && st.mph > st.limitMph + 2
    Row(modifier, verticalAlignment = Alignment.CenterVertically) {
        Surface(
            shape = CircleShape,
            color = if (over) Red else MaterialTheme.colorScheme.surface,
            contentColor = if (over) Color.White else MaterialTheme.colorScheme.onSurface,
            shadowElevation = 6.dp,
            modifier = Modifier.size(72.dp),
        ) {
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center,
            ) {
                Text(
                    "${Units.speed(st.mph)}",
                    fontSize = 27.sp,
                    fontWeight = FontWeight.Black,
                    lineHeight = 28.sp,
                )
                Text(Units.label, fontSize = 11.sp, lineHeight = 12.sp)
            }
        }
        if (st.limitMph > 0) LimitSign(st.limitMph, Modifier.offset(x = (-10).dp), 52)
    }
}

@Composable
fun LimitSign(mph: Int, modifier: Modifier = Modifier, size: Int = 46) =
    Surface(
        modifier.size(size.dp),
        CircleShape,
        Color.White,
        Color(0xFF111111),
        shadowElevation = 6.dp,
        border = BorderStroke((size * 0.12f).dp, Color(0xFFD5202B)),
    ) {
        Box(contentAlignment = Alignment.Center) {
            Text("${Units.limit(mph)}", fontWeight = FontWeight.Black, fontSize = (size * 0.38f).sp)
        }
    }

@Composable
fun AlertCard(a: Alert, mph: Int) {
    val c = a.kind?.let { Color(it.colour) } ?: Red
    Panel(shape = RoundedCornerShape(20.dp), color = MaterialTheme.colorScheme.surface) {
        Row(
            Modifier.padding(horizontal = 14.dp, vertical = 11.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                Modifier.size(46.dp).background(c, CircleShape),
                contentAlignment = Alignment.Center,
            ) {
                Ic(a.kind?.icon ?: R.drawable.ic_speed_camera, null, Color.White, 27.dp)
            }
            Column(Modifier.padding(horizontal = 13.dp)) {
                Text(a.title, fontWeight = FontWeight.Bold, fontSize = 17.sp)
                Text(miles(a.metres), color = soft, fontWeight = FontWeight.SemiBold)
            }
            if (a.mph > 0) LimitSign(a.mph)
        }
    }
}

@Composable
fun AskCard(r: Report) =
    Panel(shape = RoundedCornerShape(20.dp)) {
        Column(Modifier.padding(14.dp)) {
            Text("${r.kind.label} still there?", fontWeight = FontWeight.Bold, fontSize = 17.sp)
            Row(Modifier.padding(top = 9.dp), horizontalArrangement = Arrangement.spacedBy(9.dp)) {
                Big("Yes", R.drawable.ic_check) { Nav.answer(r, true) }
                Quiet("Gone") { Nav.answer(r, false) }
            }
        }
    }

@Composable
fun TripBar(st: NavState, battery: () -> Unit, show: (Charger) -> Unit) {
    val t = st.trip ?: return
    var open by remember { mutableStateOf(false) }
    val stop = st.nextStop
    Panel(Modifier.fillMaxWidth()) {
        Column(
            Modifier.padding(start = 18.dp, end = 10.dp, top = 12.dp, bottom = 12.dp)
                .animateContentSize()
        ) {
            Row(
                Modifier.clickable(onClickLabel = if (open) "Hide details" else "Show details") {
                    open = !open
                },
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f)) {
                    Text(
                        clock(st.remainMin),
                        fontSize = 27.sp,
                        fontWeight = FontWeight.Bold,
                        lineHeight = 30.sp,
                    )
                    Text(
                        "${duration(st.remainMin)} · ${miles(st.remainKm * 1000)}",
                        color = soft,
                        fontSize = 15.sp,
                        maxLines = 1,
                    )
                }
                BatteryPill(st.soc.roundToInt(), onClick = battery)
                Ic(
                    R.drawable.ic_expand_more,
                    null,
                    soft,
                    28.dp,
                    Modifier.padding(start = 6.dp).rotate(if (open) 0f else 180f),
                )
            }
            val end = st.arriveSoc ?: 0
            Row(
                Modifier.fillMaxWidth()
                    .padding(top = 9.dp, end = 8.dp)
                    .clip(RoundedCornerShape(14.dp))
                    .background(
                        (if (stop != null) Teal else MaterialTheme.colorScheme.onSurfaceVariant)
                            .copy(alpha = 0.12f)
                    )
                    .then(if (stop != null) Modifier.clickable { show(stop.charger) } else Modifier)
                    .padding(horizontal = 12.dp, vertical = 9.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Ic(
                    if (stop != null) R.drawable.ic_ev_station else R.drawable.ic_flag,
                    null,
                    if (stop != null) Teal else soft,
                    21.dp,
                )
                Text(
                    if (stop != null)
                        "${stop.charger.operator.ifBlank { stop.charger.name }} in ${miles((st.toStopKm ?: 0.0) * 1000)}"
                    else t.dest.name,
                    Modifier.weight(1f).padding(horizontal = 10.dp),
                    fontWeight = FontWeight.Medium,
                    fontSize = 15.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    "arrive $end%",
                    color = socColour(end),
                    fontWeight = FontWeight.Bold,
                    fontSize = 15.sp,
                )
            }
            if (open)
                Column(Modifier.padding(top = 10.dp, end = 8.dp)) {
                    t.plan.stops.drop(st.stopIndex).forEach { s ->
                        Line(
                            R.drawable.ic_ev_station,
                            s.charger.operator.ifBlank { s.charger.name },
                            "${s.arrive}% → ${s.leave}% · ${s.minutes} min · ${s.charger.kw.roundToInt()} kW",
                            Teal,
                        ) {
                            show(s.charger)
                        }
                    }
                    if (t.route.liveTraffic && t.route.delayMin > 0)
                        Text(
                            "Includes ${t.route.delayMin} min of traffic",
                            Modifier.padding(12.dp),
                            color = Amber,
                            fontWeight = FontWeight.Medium,
                        )
                    val c = androidx.compose.ui.platform.LocalContext.current
                    Quiet("Share arrival time", Modifier.padding(top = 8.dp).fillMaxWidth()) {
                        val text =
                            "I'm on my way to ${t.dest.name}. I should arrive about ${clock(st.remainMin)}."
                        c.startActivity(
                            android.content.Intent.createChooser(
                                android.content.Intent(android.content.Intent.ACTION_SEND)
                                    .setType("text/plain")
                                    .putExtra(android.content.Intent.EXTRA_TEXT, text),
                                "Share arrival time",
                            )
                        )
                    }
                    Row(
                        Modifier.padding(top = 8.dp),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        if (stop != null)
                            Quiet("Skip charger", Modifier.weight(1f)) {
                                open = false
                                Nav.skipStop()
                            }
                        Big("End trip", R.drawable.ic_close, Modifier.weight(1f), color = Red) {
                            Nav.stop()
                        }
                    }
                }
        }
    }
}

@Composable
fun ChargingCard(st: NavState) {
    val s = st.nextStop ?: return
    var soc by remember { mutableDoubleStateOf(Nav.expectedSoc(st)) }
    var dialog by remember { mutableStateOf(false) }
    LaunchedEffect(st.chargeStarted, st.soc) {
        while (true) {
            soc = Nav.expectedSoc(Nav.state.value)
            delay(5000)
        }
    }
    val left = st.trip?.car?.minutes(soc.toInt(), s.leave, s.charger.kw, st.trip.cond.tempC) ?: 0.0
    val done = soc >= s.leave
    Panel(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(20.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            Text(
                if (done) "Ready to go" else "Charging",
                color = Teal,
                fontWeight = FontWeight.Bold,
            )
            Text(
                s.charger.title,
                fontSize = 18.sp,
                fontWeight = FontWeight.SemiBold,
                textAlign = TextAlign.Center,
                maxLines = 2,
            )
            val shown by animateFloatAsState((soc / 100).toFloat(), tween(900), label = "charge")
            val track = MaterialTheme.colorScheme.surfaceVariant
            Box(
                Modifier.padding(vertical = 16.dp).size(150.dp),
                contentAlignment = Alignment.Center,
            ) {
                Canvas(Modifier.fillMaxSize().padding(7.dp)) {
                    val w =
                        androidx.compose.ui.graphics.drawscope.Stroke(
                            13.dp.toPx(),
                            cap = androidx.compose.ui.graphics.StrokeCap.Round,
                        )
                    drawArc(track, -90f, 360f, false, style = w)
                    drawArc(Teal, -90f, 360f * shown, false, style = w)
                }
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Text("${soc.roundToInt()}%", fontSize = 36.sp, fontWeight = FontWeight.Black)
                    Text("estimated", color = soft, fontSize = 12.sp)
                }
            }
            Text(
                if (done) "You have enough to continue."
                else "Charge to ${s.leave}%, about ${duration(left)} left",
                fontSize = 16.sp,
            )
            Row(
                Modifier.padding(top = 16.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Quiet("End trip") { Nav.stop() }
                Big("Continue trip", R.drawable.ic_nav, Modifier.weight(1f)) { dialog = true }
            }
        }
    }
    if (dialog)
        PercentDialog(
            "Battery now",
            "Check the dashboard for an exact plan.",
            maxOf(soc.roundToInt(), 1),
            "Continue",
            { dialog = false },
        ) {
            dialog = false
            Nav.finishCharging(it)
        }
}

@Composable
fun ArrivedCard(st: NavState) =
    Panel(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(20.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            Box(
                Modifier.size(60.dp).background(Teal, CircleShape),
                contentAlignment = Alignment.Center,
            ) {
                Ic(R.drawable.ic_check, null, Color.White, 34.dp)
            }
            Text(
                "You've arrived",
                Modifier.padding(top = 12.dp),
                fontSize = 24.sp,
                fontWeight = FontWeight.Bold,
            )
            Text(
                "${st.dest?.name} · about ${st.soc.roundToInt()}% battery left",
                color = soft,
                textAlign = TextAlign.Center,
            )
            Big("Done", null, Modifier.padding(top = 16.dp).fillMaxWidth()) { Nav.stop() }
        }
    }
