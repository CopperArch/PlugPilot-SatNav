package uk.sealnav.ui

import androidx.compose.animation.*
import androidx.compose.animation.core.*
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.draw.*
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.*
import androidx.compose.ui.unit.*
import kotlinx.coroutines.delay
import uk.sealnav.R
import uk.sealnav.core.*
import uk.sealnav.data.*
import uk.sealnav.map.*
import uk.sealnav.nav.*
import java.time.LocalTime
import java.time.format.DateTimeFormatter
import kotlin.math.roundToInt

private val HM = DateTimeFormatter.ofPattern("HH:mm")
fun clock(min: Double): String = LocalTime.now().plusSeconds((min * 60).toLong()).format(HM)
private val soft @Composable get() = MaterialTheme.colorScheme.onSurfaceVariant

@Composable fun Big(text: String, icon: Int? = null, modifier: Modifier = Modifier, enabled: Boolean = true, color: Color = MaterialTheme.colorScheme.primary, onClick: () -> Unit) =
    Button(onClick, modifier.heightIn(min = 54.dp), enabled, shape = RoundedCornerShape(18.dp), colors = ButtonDefaults.buttonColors(containerColor = color)) {
        if (icon != null) { Ic(icon, size = 22.dp); Spacer(Modifier.width(9.dp)) }; Text(text, fontSize = 17.sp, fontWeight = FontWeight.SemiBold, maxLines = 1) }

@Composable fun Quiet(text: String, modifier: Modifier = Modifier, onClick: () -> Unit) =
    FilledTonalButton(onClick, modifier.heightIn(min = 54.dp), shape = RoundedCornerShape(18.dp), colors = ButtonDefaults.filledTonalButtonColors(MaterialTheme.colorScheme.surfaceVariant, MaterialTheme.colorScheme.onSurface)) { Text(text, fontSize = 16.sp, fontWeight = FontWeight.SemiBold, maxLines = 1) }

// ---- Not driving ----

@Composable fun SearchPill(st: NavState, search: () -> Unit, settings: () -> Unit, battery: () -> Unit) = Panel(Modifier.fillMaxWidth(), shape = RoundedCornerShape(50)) {
    Row(Modifier.clickable(onClickLabel = "Search", onClick = search).padding(start = 18.dp, end = 6.dp).height(60.dp), verticalAlignment = Alignment.CenterVertically) {
        Ic(R.drawable.ic_search, tint = MaterialTheme.colorScheme.primary); Text("Where to?", Modifier.weight(1f).padding(start = 13.dp), fontSize = 18.sp, color = soft)
        BatteryPill(st.soc.roundToInt(), onClick = battery); IconButton(settings) { Ic(R.drawable.ic_settings, "Settings", soft) }
    }
}

@Composable fun HomeCard(st: NavState, set: (String) -> Unit, search: () -> Unit, show: (Charger) -> Unit) {
    val home by Store.home.collectAsState(); val work by Store.work.collectAsState(); val recents by Store.recents.collectAsState(); val saved by Store.saved.collectAsState(); val s by Store.settings.collectAsState()
    Panel(Modifier.fillMaxWidth()) { Column(Modifier.padding(12.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Shortcut(R.drawable.ic_home, "Home", home?.detail ?: "Set address", Modifier.weight(1f)) { home?.let { Nav.preview(it) } ?: set("Home") }
            Shortcut(R.drawable.ic_work, "Work", work?.detail ?: "Set address", Modifier.weight(1f)) { work?.let { Nav.preview(it) } ?: set("Work") }
            Shortcut(R.drawable.ic_bolt, "Charge", "Nearby", Modifier.weight(1f), Teal) { val p = st.pos; if (p == null) Nav.notice("Waiting for GPS") else Pois.nearest(p, s.copy(minKw = maxOf(s.minKw, 100)), 1).firstOrNull()?.let(show) ?: Nav.notice("No chargers found nearby") }
        }
        (saved.take(1).map { it to R.drawable.ic_star } + recents.filter { r -> saved.take(1).none { it.pos == r.pos } }.take(2).map { it to R.drawable.ic_history }).forEach { (p, i) ->
            Line(i, p.name, p.detail, trailing = { st.pos?.let { Text(miles(metres(it, p.pos)), color = soft, fontSize = 13.sp) } }) { Nav.preview(p) } }
        if (!s.batterySet) Text("Tap the battery at the top and set today's charge for an accurate plan.", Modifier.padding(start = 8.dp, top = 12.dp, end = 8.dp, bottom = 4.dp), color = soft, fontSize = 13.5.sp)
    } }
}

@Composable private fun Shortcut(icon: Int, title: String, detail: String, modifier: Modifier, tint: Color = MaterialTheme.colorScheme.primary, onClick: () -> Unit) =
    Column(modifier.clip(RoundedCornerShape(18.dp)).background(MaterialTheme.colorScheme.surfaceVariant).clickable(onClick = onClick).padding(12.dp)) {
        Ic(icon, tint = tint, size = 26.dp); Text(title, Modifier.padding(top = 8.dp), fontWeight = FontWeight.SemiBold, fontSize = 15.sp)
        Text(detail, fontSize = 12.sp, color = soft, maxLines = 1, overflow = TextOverflow.Ellipsis) }

@Composable fun PermissionCard(request: () -> Unit) { val ctx = androidx.compose.ui.platform.LocalContext.current
    Panel(Modifier.fillMaxWidth()) { Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text("Allow precise location", fontSize = 20.sp, fontWeight = FontWeight.Bold); Text("SealNav needs your position to give directions and warn you about cameras.", color = soft)
        Big("Allow location", R.drawable.ic_my_location, Modifier.fillMaxWidth(), onClick = request)
        TextButton({ ctx.startActivity(android.content.Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS, android.net.Uri.parse("package:" + ctx.packageName))) }) { Text("Open phone settings") } } } }

/** Loads details again each time a charger is opened, then every few minutes while it stays open. */
@Composable fun chargerInfo(c: Charger): Pair<ChargerInfo, Loading> { var info by remember(c.id) { mutableStateOf(ChargerDetails.saved(c)) }; var state by remember(c.id) { mutableStateOf(Loading.BUSY) }
    LaunchedEffect(c.id) { while (true) { state = Loading.BUSY
        state = try { ChargerDetails.fresh(c)?.let { info = it; Loading.DONE } ?: Loading.NONE } catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (e: Exception) { Loading.FAILED }
        delay(if (state == Loading.FAILED) 20_000 else 180_000) } }
    return info to state }
enum class Loading { BUSY, DONE, NONE, FAILED }

@OptIn(ExperimentalLayoutApi::class)
@Composable fun ChargerCard(c: Charger, st: NavState, close: () -> Unit, go: (() -> Unit)?) = Panel(Modifier.fillMaxWidth()) { val (info, state) = chargerInfo(c); val prefs by Store.settings.collectAsState()
    Column(Modifier.padding(18.dp)) {
    Row(verticalAlignment = Alignment.Top) {
        Column(Modifier.weight(1f)) { Text(c.operator.ifBlank { "Charging station" }, color = Teal, fontWeight = FontWeight.SemiBold, fontSize = 14.sp); Text(c.name, fontSize = 20.sp, fontWeight = FontWeight.Bold, maxLines = 2, overflow = TextOverflow.Ellipsis)
            Text(listOfNotNull(info.address.ifEmpty { c.address }.ifEmpty { null }, st.pos?.let { "${miles(metres(it, c.pos))} away" }).joinToString(" · "), color = soft, fontSize = 14.sp, maxLines = 2, overflow = TextOverflow.Ellipsis) }
        IconButton(close) { Ic(R.drawable.ic_close, "Close", soft) }
    }
    Column(Modifier.heightIn(max = (androidx.compose.ui.platform.LocalConfiguration.current.screenHeightDp * 0.38).dp).verticalScroll(rememberScrollState()).padding(top = 10.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        CostBox(c, info, state, st, prefs.car)
        info.plugs.forEach { PlugRow(it) }
        val facts = listOfNotNull(info.hours.ifEmpty { null }, if (info.card) "Card payment" else null)
        if (facts.isNotEmpty()) Text(facts.joinToString(" · "), fontSize = 14.sp)
        if (info.notes.isNotEmpty()) Text(info.notes, color = soft, fontSize = 13.5.sp, maxLines = 4, overflow = TextOverflow.Ellipsis)
        Text(when {
            state == Loading.BUSY && !info.live -> "Getting live status and price…"
            info.live -> "Status checked ${ago(info.statusAt!!)}" + (info.priceAt?.let { " · price ${ago(it)}" } ?: "") + if (state == Loading.FAILED) " · can't update, no connection" else ""
            state == Loading.FAILED -> "Can't get live details. Check your connection."
            else -> "No live status for this charger. Plug details may be out of date, so check the operator's app."
        }, color = soft, fontSize = 12.5.sp)
    }
    if (go != null) { Spacer(Modifier.height(12.dp)); Big(if (st.active) "Add as next stop" else "Go here", R.drawable.ic_nav, Modifier.fillMaxWidth(), onClick = go) }
} }

@Composable private fun PlugRow(p: Plug) = Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(MaterialTheme.colorScheme.surfaceVariant).padding(horizontal = 14.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
    Column(Modifier.weight(1f)) { Text(p.type + if (p.kw > 0) " · ${p.kw.roundToInt()} kW" else "", fontWeight = FontWeight.Bold, fontSize = 16.sp); Text(plugNote(p), color = soft, fontSize = 13.sp) }
    val f = p.free
    if (f != null) Text(if (f > 0) "$f of ${p.count} free" else if (p.broken == p.count) "Out of order" else "None free", color = if (f > 0) Teal else if (p.broken == p.count) Red else Amber, fontWeight = FontWeight.Bold, fontSize = 15.sp)
    else if (p.count > 0) Text("${p.count} ${if (p.count == 1) "plug" else "plugs"}", fontWeight = FontWeight.SemiBold, fontSize = 15.sp) }

/** What the plug means for the car, a Seal: CCS for rapid charging and Type 2 for slow. */
private fun plugNote(p: Plug) = listOfNotNull(when (p.type) { "CCS" -> "Fits your Seal, rapid"; "Type 2" -> "Fits your Seal, slow (up to ${minOf(11, maxOf(7, p.kw.roundToInt()))} kW)"; else -> "Doesn't fit your Seal" }, if (p.broken in 1 until p.count) "${p.broken} out of order" else null).joinToString(" · ")

@Composable private fun CostBox(c: Charger, info: ChargerInfo, state: Loading, st: NavState, car: Car) { val main = (info.ccs.ifEmpty { info.plugs }).firstOrNull { it.price.isNotEmpty() }; var all by remember(c.id) { mutableStateOf(false) }
    val p = info.pence
    if (main == null) { if (state != Loading.BUSY) Text("Price not published" + (if (c.operator.isBlank()) "" else ". See the ${c.operator} app") , fontSize = 14.5.sp, color = soft); return }
    Column { if (p != null) {
            Row(verticalAlignment = Alignment.Bottom) { Text(if (p == 0.0) "Free" else "%.0fp".format(p), fontSize = 26.sp, fontWeight = FontWeight.Bold); if (p > 0) Text(" per kWh" + (if (main.price.lines().size > 1) " right now" else ""), Modifier.padding(bottom = 3.dp), color = soft, fontSize = 14.5.sp) }
            val from = st.soc.roundToInt(); if (p > 0) Text(if (from < 75) "About ${chargeCost(car, from, 80, p)} from $from% to 80%" else "About ${chargeCost(car, 20, 80, p)} from 20% to 80%", fontSize = 14.5.sp)
        }
        // Parking fees and minimum charges must not hide behind a tap
        val extra = p != null && main.price.lines().size == 1 && Regex("plus|minimum", RegexOption.IGNORE_CASE).containsMatchIn(main.price)
        if (extra) Text(main.price, Modifier.padding(top = 4.dp), color = Amber, fontSize = 13.5.sp)
        val prices = info.plugs.filter { it.price.isNotEmpty() }.groupBy { it.price }
        if (p == null || prices.size > 1 || main.price.lines().size > 1 ) {
            if (p == null || all) prices.forEach { (text, l) -> Text((if (prices.size > 1) l.map { it.type }.distinct().joinToString(", ") + ": " else "") + text, Modifier.padding(top = 4.dp), color = soft, fontSize = 13.5.sp) }
            if (p != null) Text(if (all) "Hide prices" else "All prices", Modifier.clip(RoundedCornerShape(8.dp)).clickable { all = !all }.padding(vertical = 8.dp), color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.SemiBold, fontSize = 14.sp) } } }

@Composable private fun Fact(v: String, l: String) = Column { Text(v, fontSize = 20.sp, fontWeight = FontWeight.Bold); Text(l, fontSize = 12.5.sp, color = soft) }

@Composable fun PinCard(p: Place, st: NavState, close: () -> Unit, go: () -> Unit) { val saved by Store.saved.collectAsState(); val has = saved.any { metres(it.pos, p.pos) < 60 }
    Panel(Modifier.fillMaxWidth()) { Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Row { Column(Modifier.weight(1f)) { Text(p.name, fontSize = 20.sp, fontWeight = FontWeight.Bold, maxLines = 2); Text(listOfNotNull(p.detail.ifEmpty { null }, st.pos?.let { miles(metres(it, p.pos)) }).joinToString(" · "), color = soft) }
            IconButton({ Store.toggleSaved(p) }) { Ic(R.drawable.ic_star, if (has) "Remove from saved" else "Save place", if (has) Amber else soft) }; IconButton(close) { Ic(R.drawable.ic_close, "Close", soft) } }
        Big("Directions", R.drawable.ic_nav, Modifier.fillMaxWidth(), onClick = go) } } }

@Composable fun PlanningCard(st: NavState) = Panel(Modifier.fillMaxWidth()) { Row(Modifier.padding(20.dp), verticalAlignment = Alignment.CenterVertically) {
    CircularProgressIndicator(Modifier.size(28.dp), strokeWidth = 3.dp); Column(Modifier.weight(1f).padding(horizontal = 16.dp)) { Text("Planning your trip", fontWeight = FontWeight.SemiBold, fontSize = 17.sp); Text("Checking roads, weather, hills and chargers to ${st.dest?.name}", color = soft, fontSize = 13.5.sp) }
    TextButton({ Nav.stop() }) { Text("Cancel") } } }

// ---- Preview ----

@Composable fun PreviewCard(st: NavState, wide: Boolean, show: (Charger) -> Unit, battery: () -> Unit) {
    val o = st.options.getOrNull(st.chosen) ?: return; val t = o.trip; val stops = o.stops; val prefs by Store.settings.collectAsState()
    Panel(Modifier.fillMaxWidth()) { Column(Modifier.padding(16.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.Bottom) { Text(duration(o.totalMin), fontSize = 27.sp, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.primary); Text("  arrive ${clock(o.totalMin)}", Modifier.padding(bottom = 4.dp), color = soft, fontSize = 15.sp) }
                Text(listOfNotNull(st.dest?.name, miles((t?.route ?: o.route).km * 1000), if (o.route.toll) "tolls" else null, if (o.route.ferry) "ferry" else null).joinToString(" · "), color = soft, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            IconButton({ Nav.stop() }) { Ic(R.drawable.ic_close, "Cancel trip", soft) }
        }
        if (st.options.size > 1) Row(Modifier.padding(top = 10.dp).horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            st.options.forEachIndexed { i, x -> val on = i == st.chosen
                Surface({ Nav.choose(i) }, shape = RoundedCornerShape(14.dp), color = if (on) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceVariant) {
                    Column(Modifier.padding(horizontal = 14.dp, vertical = 8.dp)) { Text(duration(x.totalMin), fontWeight = FontWeight.Bold, fontSize = 15.sp); Text(via(x.route) + if (x.stops.isEmpty()) "" else " · ${x.stops.size} ⚡", fontSize = 12.5.sp, color = soft) } } } }
        Column(Modifier.padding(top = 12.dp).heightIn(max = if (wide) 210.dp else 260.dp).verticalScroll(rememberScrollState())) {
            Timeline(R.drawable.ic_my_location, "Now", clock(0.0), st.soc.roundToInt(), first = true, onBattery = battery)
            var at = 0.0; var from = 0.0
            stops.forEachIndexed { i, s ->
                val drive = if (t != null) t.route.minutesAt(t.route.legEnds[i]) - from else 0.0; if (t != null) { from += drive; at += drive }
                Timeline(R.drawable.ic_ev_station, s.charger.operator.ifBlank { s.charger.name }, if (t != null) clock(at) else "", s.arrive, s.leave,
                    "Charge ${s.minutes} min · ${s.charger.kw.roundToInt()} kW · ${s.charger.stalls} ${if (s.charger.stalls == 1) "plug" else "plugs"}", (if (s.charger.name.equals(s.charger.operator, true)) s.charger.address.substringAfter(", ").ifEmpty { null } else s.charger.name.takeIf { s.charger.operator.isNotBlank() }), onOpen = { show(s.charger) })
                at += s.minutes + Planner.STOP_OVERHEAD
            }
            Timeline(R.drawable.ic_flag, st.dest?.name ?: "", clock(o.totalMin), t?.plan?.arrivePercent ?: o.draft.arrivePercent, last = true)
        }
        val r = t?.route ?: o.route
        if (r.note.isNotEmpty()) Text(r.note, Modifier.padding(top = 8.dp), color = if (r.shut) Red else Teal, fontWeight = FontWeight.SemiBold, fontSize = 14.sp)
        Text(listOf(if (!r.liveTraffic) (if (Closures.current()) "England closures checked" else "No live traffic") else if (r.delayMin > 0) "${r.delayMin} min of traffic" else "Clear roads", if (o.cond.known) "${o.cond.tempC.roundToInt()}°C" else null, if (stops.isEmpty()) "no charging needed" else "charging ${stops.sumOf { it.minutes }} min").filterNotNull().joinToString(" · "),
            Modifier.padding(top = 8.dp, bottom = 12.dp), color = soft, fontSize = 13.sp)
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Quiet("Demo") { if (t != null) Nav.start(true) }
            Big(if (st.confirming) "Checking chargers…" else "Start", if (st.confirming) null else R.drawable.ic_nav, Modifier.weight(1f), enabled = t != null && !st.confirming) { Nav.start() }
        }
    } }
}

/** The biggest road on the route, which is how people tell routes apart. */
private fun via(r: Route): String = r.steps.filter { it.mainRoad.isNotBlank() }.let { all -> all.filter { Regex("[AMB]\\d+.*").matches(it.mainRoad) }.ifEmpty { all } }.groupBy { it.mainRoad.substringBefore(" / ") }.entries.sortedByDescending { (_, s) -> s.sumOf { it.minutes } }.take(2).joinToString(", ") { it.key }.ifEmpty { "Route" }

@Composable private fun Timeline(icon: Int, title: String, time: String, soc: Int, leave: Int? = null, detail: String? = null, detail2: String? = null, first: Boolean = false, last: Boolean = false, onOpen: (() -> Unit)? = null, onBattery: (() -> Unit)? = null) =
    Row(Modifier.clip(RoundedCornerShape(12.dp)).then(if (onOpen != null) Modifier.clickable(onClickLabel = "Charger details") { onOpen() } else Modifier).height(IntrinsicSize.Min)) {
        val c = MaterialTheme.colorScheme.outlineVariant; val charge = leave != null
        Column(Modifier.width(34.dp).fillMaxHeight(), horizontalAlignment = Alignment.CenterHorizontally) {
            Box(Modifier.width(3.dp).height(8.dp).background(if (first) Color.Transparent else c))
            Box(Modifier.size(28.dp).background(if (charge) Teal else MaterialTheme.colorScheme.surfaceVariant, CircleShape), contentAlignment = Alignment.Center) { Ic(icon, tint = if (charge) Color.White else MaterialTheme.colorScheme.onSurface, size = 16.dp) }
            Box(Modifier.width(3.dp).weight(1f).background(if (last) Color.Transparent else c))
        }
        Column(Modifier.weight(1f).padding(start = 10.dp, top = 9.dp, bottom = 9.dp)) {
            Text(title, fontWeight = FontWeight.SemiBold, fontSize = 16.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (detail2 != null) Text(detail2, fontSize = 13.sp, color = soft, maxLines = 1, overflow = TextOverflow.Ellipsis); if (detail != null) Text(detail, fontSize = 13.sp, color = soft)
        }
        Column(Modifier.padding(top = 6.dp), horizontalAlignment = Alignment.End) {
            if (leave != null) Row(verticalAlignment = Alignment.CenterVertically) { Text("$soc%", fontWeight = FontWeight.Bold, color = socColour(soc)); Text(" → ", color = soft); Text("$leave%", fontWeight = FontWeight.Bold, color = Teal) } else BatteryPill(soc, onClick = onBattery)
            if (time.isNotEmpty() && !first) Text(time, fontSize = 13.sp, color = soft)
        }
    }

// ---- Driving ----

@Composable fun Banner(st: NavState) = Panel(Modifier.fillMaxWidth(), color = Guide) { val s = st.step
    Column { Row(Modifier.padding(horizontal = 18.dp, vertical = 15.dp), verticalAlignment = Alignment.CenterVertically) {
        if (st.rerouting) { CircularProgressIndicator(Modifier.size(38.dp), Color.White, 4.dp); Text("Updating route", Modifier.padding(start = 18.dp), color = Color.White, fontSize = 23.sp, fontWeight = FontWeight.Bold) }
        else if (s == null) Text("Head to the route", color = Color.White, fontSize = 22.sp, fontWeight = FontWeight.Bold)
        else {
            Box(contentAlignment = Alignment.Center) { Ic(s.icon(), null, Color.White, 58.dp)
                if (s.turn == Turn.ROUNDABOUT && s.roundaboutExit > 0) Text("${s.roundaboutExit}", Modifier.align(Alignment.BottomEnd).background(Color.White, CircleShape).padding(horizontal = 7.dp, vertical = 1.dp), color = Guide, fontWeight = FontWeight.Black, fontSize = 15.sp) }
            Column(Modifier.padding(start = 16.dp).weight(1f)) {
                Text(miles(st.stepM), color = Color.White, fontSize = 32.sp, fontWeight = FontWeight.Black, lineHeight = 34.sp)
                Text(headline(s), color = Color.White.copy(alpha = 0.94f), fontSize = 18.sp, fontWeight = FontWeight.Medium, maxLines = 2, overflow = TextOverflow.Ellipsis, lineHeight = 22.sp)
            }
        } }
        val n = st.then
        if (s != null && n != null && !st.rerouting && (n.alongKm - s.alongKm) < 0.5) Row(Modifier.fillMaxWidth().background(Color.Black.copy(alpha = 0.2f)).padding(horizontal = 20.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) { Text("Then", color = Color.White.copy(alpha = 0.85f), fontSize = 15.sp); Spacer(Modifier.width(9.dp)); Ic(n.icon(), n.text, Color.White, 24.dp) }
    } }

/** Signs first: junction number and where it goes, then the road, then the plain instruction. */
fun headline(s: Step): String = when {
    s.turn == Turn.ARRIVE || s.turn == Turn.WAYPOINT -> s.text.trimEnd('.')
    s.exit.isNotEmpty() -> "Junction ${s.exit}" + (s.toward.ifEmpty { s.road }.let { if (it.isEmpty()) "" else " · $it" })
    s.toward.isNotEmpty() -> listOf(s.road, s.toward).filter { it.isNotEmpty() }.joinToString(" · ")
    s.road.isNotEmpty() -> s.road
    else -> s.text.trimEnd('.')
}

@Composable fun SpeedBadge(st: NavState, modifier: Modifier) { val over = st.limitMph > 0 && st.mph > st.limitMph + 2
    Row(modifier, verticalAlignment = Alignment.CenterVertically) {
        Surface(shape = CircleShape, color = if (over) Red else MaterialTheme.colorScheme.surface, contentColor = if (over) Color.White else MaterialTheme.colorScheme.onSurface, shadowElevation = 6.dp, modifier = Modifier.size(72.dp)) {
            Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) { Text("${st.mph}", fontSize = 27.sp, fontWeight = FontWeight.Black, lineHeight = 28.sp); Text("mph", fontSize = 11.sp, lineHeight = 12.sp) } }
        if (st.limitMph > 0) LimitSign(st.limitMph, Modifier.offset(x = (-10).dp), 52)
    } }

@Composable fun LimitSign(mph: Int, modifier: Modifier = Modifier, size: Int = 46) = Surface(modifier.size(size.dp), CircleShape, Color.White, Color(0xFF111111), shadowElevation = 6.dp, border = BorderStroke((size * 0.12f).dp, Color(0xFFD5202B))) {
    Box(contentAlignment = Alignment.Center) { Text("$mph", fontWeight = FontWeight.Black, fontSize = (size * 0.38f).sp) } }

@Composable fun AlertCard(a: Alert, mph: Int) { val c = a.kind?.let { Color(it.colour) } ?: Red
    Panel(shape = RoundedCornerShape(20.dp), color = MaterialTheme.colorScheme.surface) { Row(Modifier.padding(horizontal = 14.dp, vertical = 11.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(46.dp).background(c, CircleShape), contentAlignment = Alignment.Center) { Ic(a.kind?.icon ?: R.drawable.ic_speed_camera, null, Color.White, 27.dp) }
        Column(Modifier.padding(horizontal = 13.dp)) { Text(a.title, fontWeight = FontWeight.Bold, fontSize = 17.sp); Text(miles(a.metres), color = soft, fontWeight = FontWeight.SemiBold) }
        if (a.mph > 0) LimitSign(a.mph)
    } } }

@Composable fun AskCard(r: Report) = Panel(shape = RoundedCornerShape(20.dp)) { Column(Modifier.padding(14.dp)) { Text("${r.kind.label} still there?", fontWeight = FontWeight.Bold, fontSize = 17.sp)
    Row(Modifier.padding(top = 9.dp), horizontalArrangement = Arrangement.spacedBy(9.dp)) { Big("Yes", R.drawable.ic_check) { Nav.answer(r, true) }; Quiet("Gone") { Nav.answer(r, false) } } } }

@Composable fun TripBar(st: NavState, battery: () -> Unit, show: (Charger) -> Unit) {
    val t = st.trip ?: return; var open by remember { mutableStateOf(false) }; val stop = st.nextStop
    Panel(Modifier.fillMaxWidth()) { Column(Modifier.padding(start = 18.dp, end = 10.dp, top = 12.dp, bottom = 12.dp).animateContentSize()) {
        Row(Modifier.clickable(onClickLabel = if (open) "Hide details" else "Show details") { open = !open }, verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(clock(st.remainMin), fontSize = 27.sp, fontWeight = FontWeight.Bold, lineHeight = 30.sp)
                Text("${duration(st.remainMin)} · ${miles(st.remainKm * 1000)}", color = soft, fontSize = 15.sp, maxLines = 1)
            }
            BatteryPill(st.soc.roundToInt(), onClick = battery); Ic(R.drawable.ic_expand_more, null, soft, 28.dp, Modifier.padding(start = 6.dp).rotate(if (open) 0f else 180f))
        }
        val end = st.arriveSoc ?: 0
        Row(Modifier.fillMaxWidth().padding(top = 9.dp, end = 8.dp).clip(RoundedCornerShape(14.dp)).background((if (stop != null) Teal else MaterialTheme.colorScheme.onSurfaceVariant).copy(alpha = 0.12f)).then(if (stop != null) Modifier.clickable { show(stop.charger) } else Modifier).padding(horizontal = 12.dp, vertical = 9.dp), verticalAlignment = Alignment.CenterVertically) {
            Ic(if (stop != null) R.drawable.ic_ev_station else R.drawable.ic_flag, null, if (stop != null) Teal else soft, 21.dp)
            Text(if (stop != null) "${stop.charger.operator.ifBlank { stop.charger.name }} in ${miles((st.toStopKm ?: 0.0) * 1000)}" else t.dest.name, Modifier.weight(1f).padding(horizontal = 10.dp), fontWeight = FontWeight.Medium, fontSize = 15.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text("arrive $end%", color = socColour(end), fontWeight = FontWeight.Bold, fontSize = 15.sp)
        }
        if (open) Column(Modifier.padding(top = 10.dp, end = 8.dp)) {
            t.plan.stops.drop(st.stopIndex).forEach { s -> Line(R.drawable.ic_ev_station, s.charger.operator.ifBlank { s.charger.name }, "${s.arrive}% → ${s.leave}% · ${s.minutes} min · ${s.charger.kw.roundToInt()} kW", Teal) { show(s.charger) } }
            if (t.route.liveTraffic && t.route.delayMin > 0) Text("Includes ${t.route.delayMin} min of traffic", Modifier.padding(12.dp), color = Amber, fontWeight = FontWeight.Medium)
            Row(Modifier.padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                if (stop != null) Quiet("Skip charger", Modifier.weight(1f)) { open = false; Nav.skipStop() }
                Big("End trip", R.drawable.ic_close, Modifier.weight(1f), color = Red) { Nav.stop() }
            }
        }
    } }
}

@Composable fun ChargingCard(st: NavState) {
    val s = st.nextStop ?: return; var soc by remember { mutableDoubleStateOf(Nav.expectedSoc(st)) }; var dialog by remember { mutableStateOf(false) }
    LaunchedEffect(st.chargeStarted, st.soc) { while (true) { soc = Nav.expectedSoc(Nav.state.value); delay(5000) } }
    val left = st.trip?.car?.minutes(soc.toInt(), s.leave, s.charger.kw, st.trip.cond.tempC) ?: 0.0; val done = soc >= s.leave
    Panel(Modifier.fillMaxWidth()) { Column(Modifier.padding(20.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Text(if (done) "Ready to go" else "Charging", color = Teal, fontWeight = FontWeight.Bold); Text(s.charger.title, fontSize = 18.sp, fontWeight = FontWeight.SemiBold, textAlign = TextAlign.Center, maxLines = 2)
        val shown by animateFloatAsState((soc / 100).toFloat(), tween(900), label = "charge"); val track = MaterialTheme.colorScheme.surfaceVariant
        Box(Modifier.padding(vertical = 16.dp).size(150.dp), contentAlignment = Alignment.Center) {
            Canvas(Modifier.fillMaxSize().padding(7.dp)) { val w = androidx.compose.ui.graphics.drawscope.Stroke(13.dp.toPx(), cap = androidx.compose.ui.graphics.StrokeCap.Round); drawArc(track, -90f, 360f, false, style = w); drawArc(Teal, -90f, 360f * shown, false, style = w) }
            Column(horizontalAlignment = Alignment.CenterHorizontally) { Text("${soc.roundToInt()}%", fontSize = 36.sp, fontWeight = FontWeight.Black); Text("estimated", color = soft, fontSize = 12.sp) } }
        Text(if (done) "You have enough to continue." else "Charge to ${s.leave}%, about ${duration(left)} left", fontSize = 16.sp)
        Row(Modifier.padding(top = 16.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) { Quiet("End trip") { Nav.stop() }; Big("Continue trip", R.drawable.ic_nav, Modifier.weight(1f)) { dialog = true } }
    } }
    if (dialog) PercentDialog("Battery now", "Check the dashboard for an exact plan.", maxOf(soc.roundToInt(), 1), "Continue", { dialog = false }) { dialog = false; Nav.finishCharging(it) }
}

@Composable fun ArrivedCard(st: NavState) = Panel(Modifier.fillMaxWidth()) { Column(Modifier.padding(20.dp), horizontalAlignment = Alignment.CenterHorizontally) {
    Box(Modifier.size(60.dp).background(Teal, CircleShape), contentAlignment = Alignment.Center) { Ic(R.drawable.ic_check, null, Color.White, 34.dp) }
    Text("You've arrived", Modifier.padding(top = 12.dp), fontSize = 24.sp, fontWeight = FontWeight.Bold); Text("${st.dest?.name} · about ${st.soc.roundToInt()}% battery left", color = soft, textAlign = TextAlign.Center)
    Big("Done", null, Modifier.padding(top = 16.dp).fillMaxWidth()) { Nav.stop() } } }

// ---- Dialogs ----

@Composable fun BatteryDialog(st: NavState, close: () -> Unit) = PercentDialog("Battery now", "Copy the figure from your dashboard. SealNav learns how your Seal uses energy each time you update it on a trip.", st.soc.roundToInt(), "Save", close) { close(); Nav.setBattery(it.toDouble()) }

@Composable fun PercentDialog(title: String, detail: String, start: Int, ok: String, close: () -> Unit, done: (Int) -> Unit) { var v by remember { mutableIntStateOf(start.coerceIn(1, 100)) }
    AlertDialog(close, { Big(ok) { done(v) } }, dismissButton = { TextButton(close, Modifier.heightIn(min = 54.dp)) { Text("Cancel") } }, title = { Text(title, fontWeight = FontWeight.Bold) }, containerColor = MaterialTheme.colorScheme.surface, text = { Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Text(detail, color = soft); Row(Modifier.fillMaxWidth().padding(top = 16.dp), Arrangement.SpaceBetween, Alignment.CenterVertically) {
            Round(R.drawable.ic_remove, "Less", color = MaterialTheme.colorScheme.surfaceVariant) { v = (v - 1).coerceAtLeast(1) }; Text("$v%", fontSize = 46.sp, fontWeight = FontWeight.Black, color = socColour(v)); Round(R.drawable.ic_add, "More", color = MaterialTheme.colorScheme.surfaceVariant) { v = (v + 1).coerceAtMost(100) } }
        Slider(v.toFloat(), { v = it.roundToInt().coerceIn(1, 100) }, valueRange = 1f..100f) } }) }

@Composable fun MapIcons() { val s by Store.settings.collectAsState()
    Column { MapIcon.entries.forEach { m -> val on = m.name !in s.hidden; fun flip() = Store.update { it.copy(hidden = if (on) it.hidden + m.name else it.hidden - m.name) }
        Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).clickable { flip() }.padding(vertical = 3.dp), verticalAlignment = Alignment.CenterVertically) { Text(m.label, Modifier.weight(1f), fontSize = 16.sp); Switch(on, { flip() }) } } } }

@OptIn(ExperimentalMaterial3Api::class)
@Composable fun IconsSheet(close: () -> Unit) = ModalBottomSheet(close, containerColor = MaterialTheme.colorScheme.surface, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) { Column(Modifier.padding(horizontal = 20.dp).padding(bottom = 28.dp).verticalScroll(rememberScrollState())) {
    Text("Show on the map", fontSize = 22.sp, fontWeight = FontWeight.Bold); Text("Warnings still sound when an icon is hidden.", Modifier.padding(bottom = 10.dp), color = soft, fontSize = 13.5.sp); MapIcons() } }

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable fun ReportSheet(close: () -> Unit) = ModalBottomSheet(close, containerColor = MaterialTheme.colorScheme.surface, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) { Column(Modifier.padding(horizontal = 16.dp).padding(bottom = 24.dp).verticalScroll(rememberScrollState())) {
    Text("What do you see?", fontSize = 22.sp, fontWeight = FontWeight.Bold); Text(if (Reports.sharing) "Shared with other SealNav drivers near here." else "Saved on this phone. Set a report server in Settings to share.", color = soft, fontSize = 13.5.sp)
    Kind.entries.chunked(4).forEach { row -> Row(Modifier.fillMaxWidth().padding(top = 18.dp)) { row.forEach { k -> Column(Modifier.weight(1f).clip(RoundedCornerShape(16.dp)).clickable { close(); Nav.report(k) }.padding(vertical = 6.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Box(Modifier.size(62.dp).background(Color(k.colour), CircleShape), contentAlignment = Alignment.Center) { Ic(k.icon, null, Color.White, 34.dp) }; Text(k.label, Modifier.padding(top = 7.dp), fontSize = 13.sp, textAlign = TextAlign.Center, fontWeight = FontWeight.Medium, lineHeight = 15.sp) } } } }
} }
