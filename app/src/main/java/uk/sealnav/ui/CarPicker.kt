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

/** Every car the planner knows, by make, with a search box. */
@Composable
fun CarPicker(close: () -> Unit) =
    androidx.compose.ui.window.Dialog(
        close,
        androidx.compose.ui.window.DialogProperties(usePlatformDefaultWidth = false),
    ) {
        val s by Store.settings.collectAsState()
        // Keeps its own text, so fast typing never lands out of order.
        val field = androidx.compose.foundation.text.input.rememberTextFieldState()
        val q = field.text.toString()
        val found =
            remember(q) {
                val w = q.trim().lowercase().split(' ').filter { it.isNotEmpty() }
                CARS.filter { c -> w.all { it in c.name.lowercase() } }.groupBy { it.make }
            }
        Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
            Column(Modifier.safeDrawingPadding().padding(horizontal = 14.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Logo(42.dp)
                    Text(
                        "Which car do you drive?",
                        Modifier.weight(1f).padding(start = 12.dp, top = 14.dp, bottom = 14.dp),
                        fontSize = 22.sp,
                        fontWeight = FontWeight.Bold,
                    )
                    TextButton(close) { Text("Close") }
                }
                OutlinedTextField(
                    field,
                    Modifier.fillMaxWidth(),
                    placeholder = { Text("Search make or model") },
                    lineLimits =
                        androidx.compose.foundation.text.input.TextFieldLineLimits.SingleLine,
                    shape = RoundedCornerShape(14.dp),
                    leadingIcon = { Ic(R.drawable.ic_search, null) },
                )
                LazyColumn(Modifier.fillMaxSize().padding(top = 8.dp)) {
                    if (found.isEmpty())
                        item {
                            Text(
                                "Not in the list yet. Pick the closest car by battery size. The app then learns from your driving.",
                                Modifier.padding(14.dp),
                                color = soft,
                            )
                        }
                    found.forEach { (make, cars) ->
                        item(make) {
                            Text(
                                make,
                                Modifier.padding(start = 6.dp, top = 14.dp, bottom = 4.dp),
                                color = MaterialTheme.colorScheme.primary,
                                fontWeight = FontWeight.SemiBold,
                            )
                        }
                        items(cars, { it.id }) { c ->
                            Row(
                                Modifier.fillMaxWidth()
                                    .clip(RoundedCornerShape(12.dp))
                                    .clickable {
                                        Store.choose(c)
                                        close()
                                    }
                                    .padding(horizontal = 6.dp, vertical = 11.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Column(Modifier.weight(1f)) {
                                    Text(c.model, fontSize = 16.5.sp)
                                    Text(
                                        "${c.size} · up to ${c.maxKw.roundToInt()} kW",
                                        color = soft,
                                        fontSize = 13.sp,
                                    )
                                }
                                if (s.carChosen && c.id == s.carId)
                                    Ic(
                                        R.drawable.ic_check,
                                        "Chosen",
                                        MaterialTheme.colorScheme.primary,
                                    )
                            }
                        }
                    }
                }
            }
        }
    }
