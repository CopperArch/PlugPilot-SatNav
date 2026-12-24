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

// Shown when no trip is running: search, shortcuts, a dropped pin.

@Composable
fun SearchPill(st: NavState, search: () -> Unit, settings: () -> Unit, battery: () -> Unit) =
    Panel(Modifier.fillMaxWidth(), shape = RoundedCornerShape(50)) {
        Row(
            Modifier.clickable(onClickLabel = "Search", onClick = search)
                .padding(start = 18.dp, end = 6.dp)
                .height(60.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Ic(R.drawable.ic_search, tint = MaterialTheme.colorScheme.primary)
            Text(
                "Where to?",
                Modifier.weight(1f).padding(start = 13.dp),
                fontSize = 18.sp,
                color = soft,
            )
            BatteryPill(st.soc.roundToInt(), onClick = battery)
            IconButton(settings) { Ic(R.drawable.ic_settings, "Settings", soft) }
        }
    }

@Composable
fun HomeCard(st: NavState, set: (String) -> Unit, search: () -> Unit, show: (Charger) -> Unit) {
    val home by Store.home.collectAsState()
    val work by Store.work.collectAsState()
    val recents by Store.recents.collectAsState()
    val saved by Store.saved.collectAsState()
    val s by Store.settings.collectAsState()
    Panel(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(12.dp)) {
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Shortcut(
                    R.drawable.ic_home,
                    "Home",
                    home?.detail ?: "Set address",
                    Modifier.weight(1f),
                ) {
                    home?.let { Nav.preview(it) } ?: set("Home")
                }
                Shortcut(
                    R.drawable.ic_work,
                    "Work",
                    work?.detail ?: "Set address",
                    Modifier.weight(1f),
                ) {
                    work?.let { Nav.preview(it) } ?: set("Work")
                }
                Shortcut(R.drawable.ic_bolt, "Charge", "Nearby", Modifier.weight(1f), Teal) {
                    val p = st.pos
                    if (p == null) Nav.notice("Waiting for GPS")
                    else
                        Pois.nearest(p, s.copy(minKw = maxOf(s.minKw, 100)), 1)
                            .firstOrNull()
                            ?.let(show) ?: Nav.notice("No chargers found nearby")
                }
            }
            (saved.take(1).map { it to R.drawable.ic_star } +
                    recents
                        .filter { r -> saved.take(1).none { it.pos == r.pos } }
                        .take(2)
                        .map { it to R.drawable.ic_history })
                .forEach { (p, i) ->
                    Line(
                        i,
                        p.name,
                        p.detail,
                        trailing = {
                            st.pos?.let {
                                Text(miles(metres(it, p.pos)), color = soft, fontSize = 13.sp)
                            }
                        },
                    ) {
                        Nav.preview(p)
                    }
                }
            if (!s.batterySet)
                Text(
                    "Tap the battery at the top and set today's charge for an accurate plan.",
                    Modifier.padding(start = 8.dp, top = 12.dp, end = 8.dp, bottom = 4.dp),
                    color = soft,
                    fontSize = 13.5.sp,
                )
        }
    }
}

@Composable
private fun Shortcut(
    icon: Int,
    title: String,
    detail: String,
    modifier: Modifier,
    tint: Color = MaterialTheme.colorScheme.primary,
    onClick: () -> Unit,
) =
    Column(
        modifier
            .clip(RoundedCornerShape(18.dp))
            .background(MaterialTheme.colorScheme.surfaceVariant)
            .clickable(onClick = onClick)
            .padding(12.dp)
    ) {
        Ic(icon, tint = tint, size = 26.dp)
        Text(
            title,
            Modifier.padding(top = 8.dp),
            fontWeight = FontWeight.SemiBold,
            fontSize = 15.sp,
        )
        Text(detail, fontSize = 12.sp, color = soft, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }

@Composable
fun PermissionCard(request: () -> Unit) {
    val ctx = androidx.compose.ui.platform.LocalContext.current
    Panel(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Logo(56.dp)
            Text("Allow precise location", fontSize = 20.sp, fontWeight = FontWeight.Bold)
            Text(
                "Plug Pilot needs your position to give directions and warn you about cameras.",
                color = soft,
            )
            Big(
                "Allow location",
                R.drawable.ic_my_location,
                Modifier.fillMaxWidth(),
                onClick = request,
            )
            TextButton({
                ctx.startActivity(
                    android.content.Intent(
                        android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                        android.net.Uri.parse("package:" + ctx.packageName),
                    )
                )
            }) {
                Text("Open phone settings")
            }
        }
    }
}

@Composable
fun PinCard(p: Place, st: NavState, close: () -> Unit, go: () -> Unit) {
    val saved by Store.saved.collectAsState()
    val has = saved.any { metres(it.pos, p.pos) < 60 }
    Panel(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Row {
                Column(Modifier.weight(1f)) {
                    Text(p.name, fontSize = 20.sp, fontWeight = FontWeight.Bold, maxLines = 2)
                    Text(
                        listOfNotNull(
                                p.detail.ifEmpty { null },
                                st.pos?.let { miles(metres(it, p.pos)) },
                            )
                            .joinToString(" · "),
                        color = soft,
                    )
                }
                IconButton({ Store.toggleSaved(p) }) {
                    Ic(
                        R.drawable.ic_star,
                        if (has) "Remove from saved" else "Save place",
                        if (has) Amber else soft,
                    )
                }
                IconButton(close) { Ic(R.drawable.ic_close, "Close", soft) }
            }
            Big("Directions", R.drawable.ic_nav, Modifier.fillMaxWidth(), onClick = go)
        }
    }
}
