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

// Dialogs and pull-up sheets.

@Composable
fun BatteryDialog(st: NavState, close: () -> Unit) =
    PercentDialog(
        "Battery now",
        "Copy the figure from your dashboard. Plug Pilot learns how your car uses energy each time you update it on a trip.",
        st.soc.roundToInt(),
        "Save",
        close,
    ) {
        close()
        Nav.setBattery(it.toDouble())
    }

@Composable
fun PercentDialog(
    title: String,
    detail: String,
    start: Int,
    ok: String,
    close: () -> Unit,
    done: (Int) -> Unit,
) {
    var v by remember { mutableIntStateOf(start.coerceIn(1, 100)) }
    AlertDialog(
        close,
        { Big(ok) { done(v) } },
        dismissButton = { TextButton(close, Modifier.heightIn(min = 54.dp)) { Text("Cancel") } },
        title = { Text(title, fontWeight = FontWeight.Bold) },
        containerColor = MaterialTheme.colorScheme.surface,
        text = {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Text(detail, color = soft)
                Row(
                    Modifier.fillMaxWidth().padding(top = 16.dp),
                    Arrangement.SpaceBetween,
                    Alignment.CenterVertically,
                ) {
                    Round(
                        R.drawable.ic_remove,
                        "Less",
                        color = MaterialTheme.colorScheme.surfaceVariant,
                    ) {
                        v = (v - 1).coerceAtLeast(1)
                    }
                    Text(
                        "$v%",
                        fontSize = 46.sp,
                        fontWeight = FontWeight.Black,
                        color = socColour(v),
                    )
                    Round(
                        R.drawable.ic_add,
                        "More",
                        color = MaterialTheme.colorScheme.surfaceVariant,
                    ) {
                        v = (v + 1).coerceAtMost(100)
                    }
                }
                Slider(v.toFloat(), { v = it.roundToInt().coerceIn(1, 100) }, valueRange = 1f..100f)
            }
        },
    )
}

@Composable
fun MapIcons() {
    val s by Store.settings.collectAsState()
    Column {
        MapIcon.entries.forEach { m ->
            val on = m.name !in s.hidden
            fun flip() = Store.update {
                it.copy(hidden = if (on) it.hidden + m.name else it.hidden - m.name)
            }
            Row(
                Modifier.fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .clickable { flip() }
                    .padding(vertical = 3.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(m.label, Modifier.weight(1f), fontSize = 16.sp)
                Switch(on, { flip() })
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun IconsSheet(close: () -> Unit) =
    ModalBottomSheet(
        close,
        containerColor = MaterialTheme.colorScheme.surface,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
    ) {
        Column(
            Modifier.padding(horizontal = 20.dp)
                .padding(bottom = 28.dp)
                .verticalScroll(rememberScrollState())
        ) {
            Text("Show on the map", fontSize = 22.sp, fontWeight = FontWeight.Bold)
            Text(
                "Warnings still sound when an icon is hidden.",
                Modifier.padding(bottom = 10.dp),
                color = soft,
                fontSize = 13.5.sp,
            )
            MapIcons()
        }
    }

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun ReportSheet(close: () -> Unit) =
    ModalBottomSheet(
        close,
        containerColor = MaterialTheme.colorScheme.surface,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
    ) {
        Column(
            Modifier.padding(horizontal = 16.dp)
                .padding(bottom = 24.dp)
                .verticalScroll(rememberScrollState())
        ) {
            Text("What do you see?", fontSize = 22.sp, fontWeight = FontWeight.Bold)
            Text(
                if (Reports.sharing) "Shared with other Plug Pilot drivers near here."
                else "Saved on this phone. Set a report server in Settings to share.",
                color = soft,
                fontSize = 13.5.sp,
            )
            Kind.entries.chunked(3).forEach { row ->
                Row(Modifier.fillMaxWidth().padding(top = 18.dp)) {
                    row.forEach { k ->
                        Column(
                            Modifier.weight(1f)
                                .clip(RoundedCornerShape(16.dp))
                                .clickable {
                                    close()
                                    Nav.report(k)
                                }
                                .padding(vertical = 6.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                        ) {
                            Box(
                                Modifier.size(62.dp).background(Color(k.colour), CircleShape),
                                contentAlignment = Alignment.Center,
                            ) {
                                Ic(k.icon, null, Color.White, 34.dp)
                            }
                            Text(
                                k.label,
                                Modifier.padding(top = 7.dp),
                                fontSize = 13.sp,
                                textAlign = TextAlign.Center,
                                fontWeight = FontWeight.Medium,
                                lineHeight = 15.sp,
                            )
                        }
                    }
                }
            }
        }
    }
