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
import androidx.compose.ui.text.input.*
import androidx.compose.ui.text.style.*
import androidx.compose.ui.unit.*
import kotlinx.coroutines.*
import uk.sealnav.R
import uk.sealnav.core.*
import uk.sealnav.data.*
import uk.sealnav.map.*
import uk.sealnav.nav.*

@Composable
fun SearchScreen(
    first: String,
    pick: String?,
    st: NavState,
    close: () -> Unit,
    onMap: () -> Unit,
    chosen: (Place) -> Unit,
) {
    var q by remember { mutableStateOf(TextFieldValue(first, TextRange(first.length))) }
    var found by remember { mutableStateOf<List<Place>?>(null) }
    var busy by remember { mutableStateOf(false) }
    var fail by remember { mutableStateOf<String?>(null) }
    val focus = remember { FocusRequester() }
    val recents by Store.recents.collectAsState()
    val saved by Store.saved.collectAsState()
    val home by Store.home.collectAsState()
    val work by Store.work.collectAsState()
    LaunchedEffect(Unit) {
        delay(80)
        runCatching { focus.requestFocus() }
    }
    LaunchedEffect(q.text) {
        fail = null
        if (q.text.trim().length < 2) {
            found = null
            busy = false
            return@LaunchedEffect
        }
        busy = true
        delay(280)
        try {
            found = Places.search(q.text, st.pos, Store.settings.value.tomtomKey)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            fail = e.friendly()
            found = null
        }
        busy = false
    }
    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
        Column(Modifier.windowInsetsPadding(WindowInsets.safeDrawing).padding(horizontal = 12.dp)) {
            Panel(
                Modifier.padding(vertical = 12.dp).fillMaxWidth(),
                shape = RoundedCornerShape(50),
            ) {
                Row(
                    Modifier.height(60.dp).padding(horizontal = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    IconButton(close) { Ic(R.drawable.ic_arrow_back, "Back") }
                    Box(Modifier.weight(1f)) {
                        if (q.text.isEmpty())
                            Text(
                                if (pick != null) "$pick address or postcode"
                                else "Place, address or postcode",
                                color = soft,
                                fontSize = 17.sp,
                                maxLines = 1,
                            )
                        BasicTextField(
                            q,
                            { q = it },
                            Modifier.fillMaxWidth().focusRequester(focus),
                            textStyle = TextStyle(MaterialTheme.colorScheme.onSurface, 17.sp),
                            singleLine = true,
                            cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                            keyboardOptions =
                                KeyboardOptions(
                                    capitalization = KeyboardCapitalization.Words,
                                    imeAction = ImeAction.Search,
                                ),
                            keyboardActions =
                                KeyboardActions(onSearch = { found?.firstOrNull()?.let(chosen) }),
                        )
                    }
                    if (busy)
                        CircularProgressIndicator(
                            Modifier.padding(12.dp).size(22.dp),
                            strokeWidth = 2.5.dp,
                        )
                    else if (q.text.isNotEmpty())
                        IconButton({ q = TextFieldValue("") }) {
                            Ic(R.drawable.ic_close, "Clear", soft)
                        }
                }
            }
            LazyColumn(Modifier.fillMaxSize()) {
                fail?.let {
                    item {
                        Text(it, Modifier.padding(16.dp), color = MaterialTheme.colorScheme.error)
                    }
                }
                val f = found
                if (f == null) {
                    item { Line(R.drawable.ic_location_on, "Choose on the map", "Tap the exact spot", onClick = onMap) }
                    if (pick == null) {
                        home?.let {
                            item { Line(R.drawable.ic_home, "Home", it.detail) { chosen(it) } }
                        }
                        work?.let {
                            item { Line(R.drawable.ic_work, "Work", it.detail) { chosen(it) } }
                        }
                    }
                    items(saved) { p ->
                        Line(
                            R.drawable.ic_star,
                            p.name,
                            p.detail,
                            Amber,
                            {
                                IconButton({ Store.toggleSaved(p) }) {
                                    Ic(R.drawable.ic_close, "Remove ${p.name}", soft, 20.dp)
                                }
                            },
                        ) {
                            chosen(p)
                        }
                    }
                    if (recents.isNotEmpty())
                        item {
                            Row(
                                Modifier.fillMaxWidth().padding(start = 16.dp, end = 4.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text("Recent trips", Modifier.weight(1f), color = soft)
                                TextButton({ Store.forgetAll() }) { Text("Clear all") }
                            }
                        }
                    items(recents) { p ->
                        Line(
                            R.drawable.ic_history,
                            p.name,
                            p.detail,
                            soft,
                            {
                                IconButton({ Store.forget(p) }) {
                                    Ic(R.drawable.ic_close, "Remove ${p.name}", soft, 20.dp)
                                }
                            },
                        ) {
                            chosen(p)
                        }
                    }
                } else if (f.isEmpty() && !busy)
                    item {
                        Text(
                            "Nothing found. Try a postcode or add the town.",
                            Modifier.padding(16.dp),
                            color = soft,
                        )
                    }
                else
                    items(f) { p ->
                        Line(
                            R.drawable.ic_location_on,
                            p.name,
                            p.detail,
                            trailing = {
                                st.pos?.let {
                                    Text(miles(metres(it, p.pos)), color = soft, fontSize = 13.sp)
                                }
                            },
                        ) {
                            chosen(p)
                        }
                    }
            }
        }
    }
}
