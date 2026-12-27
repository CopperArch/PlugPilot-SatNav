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

// One charger: plugs, live status, price.

/**
 * Loads details again each time a charger is opened, then every few minutes while it stays open.
 */
@Composable
fun chargerInfo(c: Charger): Pair<ChargerInfo, Loading> {
    var info by remember(c.id) { mutableStateOf(ChargerDetails.saved(c)) }
    var state by remember(c.id) { mutableStateOf(Loading.BUSY) }
    LaunchedEffect(c.id) {
        while (true) {
            state = Loading.BUSY
            state =
                try {
                    ChargerDetails.fresh(c)?.let {
                        info = it
                        Loading.DONE
                    } ?: Loading.NONE
                } catch (e: kotlinx.coroutines.CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Loading.FAILED
                }
            delay(if (state == Loading.FAILED) 20_000 else 180_000)
        }
    }
    return info to state
}

enum class Loading {
    BUSY,
    DONE,
    NONE,
    FAILED,
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ChargerCard(c: Charger, st: NavState, close: () -> Unit, go: (() -> Unit)?) =
    Panel(Modifier.fillMaxWidth()) {
        val (info, state) = chargerInfo(c)
        val prefs by Store.settings.collectAsState()
        Column(Modifier.padding(18.dp)) {
            Row(verticalAlignment = Alignment.Top) {
                Column(Modifier.weight(1f)) {
                    Text(
                        c.operator.ifBlank { "Charging station" },
                        color = Teal,
                        fontWeight = FontWeight.SemiBold,
                        fontSize = 14.sp,
                    )
                    Text(
                        c.name,
                        fontSize = 20.sp,
                        fontWeight = FontWeight.Bold,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        listOfNotNull(
                                info.address.ifEmpty { c.address }.ifEmpty { null },
                                st.pos?.let { "${miles(metres(it, c.pos))} away" },
                            )
                            .joinToString(" · "),
                        color = soft,
                        fontSize = 14.sp,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                IconButton(close) { Ic(R.drawable.ic_close, "Close", soft) }
            }
            Column(
                Modifier.heightIn(
                        max =
                            (androidx.compose.ui.platform.LocalConfiguration.current
                                    .screenHeightDp * 0.38)
                                .dp
                    )
                    .verticalScroll(rememberScrollState())
                    .padding(top = 10.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                CostBox(c, info, state, st, prefs.car)
                info.plugs.forEach { PlugRow(it) }
                val facts =
                    listOfNotNull(
                        info.hours.ifEmpty { null },
                    )
                if (facts.isNotEmpty()) Text(facts.joinToString(" · "), fontSize = 14.sp)
                PayBox(c, info.card)
                if (info.notes.isNotEmpty())
                    Text(
                        info.notes,
                        color = soft,
                        fontSize = 13.5.sp,
                        maxLines = 4,
                        overflow = TextOverflow.Ellipsis,
                    )
                Text(
                    when {
                        state == Loading.BUSY && !info.live -> "Getting live status and price…"
                        info.live ->
                            "Status checked ${ago(info.statusAt!!)}" +
                                (info.priceAt?.let { " · price ${ago(it)}" } ?: "") +
                                if (state == Loading.FAILED) " · can't update, no connection"
                                else ""
                        state == Loading.FAILED -> "Can't get live details. Check your connection."
                        else ->
                            "No live status for this charger. Plug details may be out of date, so check the operator's app."
                    },
                    color = soft,
                    fontSize = 12.5.sp,
                )
            }
            if (go != null) {
                Spacer(Modifier.height(12.dp))
                Big(
                    if (st.active) "Add as next stop" else "Go here",
                    R.drawable.ic_nav,
                    Modifier.fillMaxWidth(),
                    onClick = go,
                )
            }
        }
    }

/** How to pay, and the network's website so it can be sorted out before the trip. */
@Composable
private fun PayBox(c: Charger, card: Boolean) {
    val context = androidx.compose.ui.platform.LocalContext.current
    val pay = Networks.pay(c, card)
    val web = Networks.website(c)
    Column {
        Text(
            Networks.advice(c, card),
            color = if (pay == Pay.CARD || pay == Pay.ON_THE_SPOT) Teal else Amber,
            fontWeight = FontWeight.SemiBold,
            fontSize = 14.sp,
        )
        if (web != null) {
            Spacer(Modifier.height(8.dp))
            Quiet("Join or pay online") {
                if (!Updates.open(context, web)) Nav.notice("No web browser on this phone")
            }
            Text(
                web.substringAfter("://").removePrefix("www.").substringBefore('/'),
                Modifier.padding(top = 4.dp),
                color = soft,
                fontSize = 12.5.sp,
            )
        }
    }
}

@Composable
private fun PlugRow(p: Plug) =
    Row(
        Modifier.fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(MaterialTheme.colorScheme.surfaceVariant)
            .padding(horizontal = 14.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(
                p.type + if (p.kw > 0) " · ${p.kw.roundToInt()} kW" else "",
                fontWeight = FontWeight.Bold,
                fontSize = 16.sp,
            )
            Text(plugNote(p), color = soft, fontSize = 13.sp)
        }
        val f = p.free
        if (f != null)
            Text(
                if (f > 0) "$f of ${p.count} free"
                else if (p.broken == p.count) "Out of order" else "None free",
                color = if (f > 0) Teal else if (p.broken == p.count) Red else Amber,
                fontWeight = FontWeight.Bold,
                fontSize = 15.sp,
            )
        else if (p.count > 0)
            Text(
                "${p.count} ${if (p.count == 1) "plug" else "plugs"}",
                fontWeight = FontWeight.SemiBold,
                fontSize = 15.sp,
            )
    }

/** What the plug means for the car: CCS for rapid charging and Type 2 for slow. */
private fun plugNote(p: Plug) =
    listOfNotNull(
            when (p.type) {
                "CCS" -> "Fits your car, rapid"
                "Type 2" -> "Fits your car, slow"
                else -> "Doesn't fit your car"
            },
            if (p.broken in 1 until p.count) "${p.broken} out of order" else null,
        )
        .joinToString(" · ")

@Composable
private fun CostBox(c: Charger, info: ChargerInfo, state: Loading, st: NavState, car: Car) {
    val main = (info.ccs.ifEmpty { info.plugs }).firstOrNull { it.price.isNotEmpty() }
    var all by remember(c.id) { mutableStateOf(false) }
    val p = info.pence
    if (main == null) {
        if (state != Loading.BUSY)
            Text(
                "Price not published" +
                    (if (c.operator.isBlank()) "" else ". See the ${c.operator} app"),
                fontSize = 14.5.sp,
                color = soft,
            )
        return
    }
    Column {
        if (p != null) {
            Row(verticalAlignment = Alignment.Bottom) {
                Text(
                    if (p == 0.0) "Free" else "%.0fp".format(p),
                    fontSize = 26.sp,
                    fontWeight = FontWeight.Bold,
                )
                if (p > 0)
                    Text(
                        " per kWh" + (if (main.price.lines().size > 1) " right now" else ""),
                        Modifier.padding(bottom = 3.dp),
                        color = soft,
                        fontSize = 14.5.sp,
                    )
            }
            val from = st.soc.roundToInt()
            if (p > 0)
                Text(
                    if (from < 75) "About ${chargeCost(car, from, 80, p)} from $from% to 80%"
                    else "About ${chargeCost(car, 20, 80, p)} from 20% to 80%",
                    fontSize = 14.5.sp,
                )
        }
        // Parking fees and minimum charges must not hide behind a tap
        val extra =
            p != null &&
                main.price.lines().size == 1 &&
                Regex("plus|minimum", RegexOption.IGNORE_CASE).containsMatchIn(main.price)
        if (extra) Text(main.price, Modifier.padding(top = 4.dp), color = Amber, fontSize = 13.5.sp)
        val prices = info.plugs.filter { it.price.isNotEmpty() }.groupBy { it.price }
        if (p == null || prices.size > 1 || main.price.lines().size > 1) {
            if (p == null || all)
                prices.forEach { (text, l) ->
                    Text(
                        (if (prices.size > 1) l.map { it.type }.distinct().joinToString(", ") + ": "
                        else "") + text,
                        Modifier.padding(top = 4.dp),
                        color = soft,
                        fontSize = 13.5.sp,
                    )
                }
            if (p != null)
                Text(
                    if (all) "Hide prices" else "All prices",
                    Modifier.clip(RoundedCornerShape(8.dp))
                        .clickable { all = !all }
                        .padding(vertical = 8.dp),
                    color = MaterialTheme.colorScheme.primary,
                    fontWeight = FontWeight.SemiBold,
                    fontSize = 14.sp,
                )
        }
    }
}

@Composable
private fun Fact(v: String, l: String) = Column {
    Text(v, fontSize = 20.sp, fontWeight = FontWeight.Bold)
    Text(l, fontSize = 12.5.sp, color = soft)
}
