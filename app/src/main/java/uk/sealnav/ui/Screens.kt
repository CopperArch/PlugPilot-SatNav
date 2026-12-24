package uk.sealnav.ui

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.shape.*
import androidx.compose.foundation.text.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.*
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.*
import androidx.compose.ui.graphics.*
import androidx.compose.ui.text.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.*
import androidx.compose.ui.unit.*
import kotlinx.coroutines.*
import uk.sealnav.BuildConfig
import uk.sealnav.R
import uk.sealnav.core.*
import uk.sealnav.data.*
import uk.sealnav.nav.*
import kotlin.math.roundToInt

private val soft @Composable get() = MaterialTheme.colorScheme.onSurfaceVariant

@Composable fun SearchScreen(first: String, pick: String?, st: NavState, close: () -> Unit, chosen: (Place) -> Unit) {
    var q by remember { mutableStateOf(TextFieldValue(first, TextRange(first.length))) }; var found by remember { mutableStateOf<List<Place>?>(null) }
    var busy by remember { mutableStateOf(false) }; var fail by remember { mutableStateOf<String?>(null) }; val focus = remember { FocusRequester() }
    val recents by Store.recents.collectAsState(); val saved by Store.saved.collectAsState(); val home by Store.home.collectAsState(); val work by Store.work.collectAsState()
    LaunchedEffect(Unit) { delay(80); runCatching { focus.requestFocus() } }
    LaunchedEffect(q.text) {
        fail = null; if (q.text.trim().length < 2) { found = null; busy = false; return@LaunchedEffect }
        busy = true; delay(280)
        try { found = Places.search(q.text, st.pos, Store.settings.value.tomtomKey) } catch (e: CancellationException) { throw e } catch (e: Exception) { fail = e.friendly(); found = null }
        busy = false
    }
    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) { Column(Modifier.windowInsetsPadding(WindowInsets.safeDrawing).padding(horizontal = 12.dp)) {
        Panel(Modifier.padding(vertical = 12.dp).fillMaxWidth(), shape = RoundedCornerShape(50)) { Row(Modifier.height(60.dp).padding(horizontal = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(close) { Ic(R.drawable.ic_arrow_back, "Back") }
            Box(Modifier.weight(1f)) { if (q.text.isEmpty()) Text(if (pick != null) "$pick address or postcode" else "Place, address or postcode", color = soft, fontSize = 17.sp, maxLines = 1)
                BasicTextField(q, { q = it }, Modifier.fillMaxWidth().focusRequester(focus), textStyle = TextStyle(MaterialTheme.colorScheme.onSurface, 17.sp), singleLine = true, cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                    keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Words, imeAction = ImeAction.Search), keyboardActions = KeyboardActions(onSearch = { found?.firstOrNull()?.let(chosen) })) }
            if (busy) CircularProgressIndicator(Modifier.padding(12.dp).size(22.dp), strokeWidth = 2.5.dp) else if (q.text.isNotEmpty()) IconButton({ q = TextFieldValue("") }) { Ic(R.drawable.ic_close, "Clear", soft) }
        } }
        LazyColumn(Modifier.fillMaxSize()) {
            fail?.let { item { Text(it, Modifier.padding(16.dp), color = MaterialTheme.colorScheme.error) } }
            val f = found
            if (f == null) {
                if (pick == null) { home?.let { item { Line(R.drawable.ic_home, "Home", it.detail) { chosen(it) } } }; work?.let { item { Line(R.drawable.ic_work, "Work", it.detail) { chosen(it) } } } }
                items(saved) { p -> Line(R.drawable.ic_star, p.name, p.detail, Amber, { IconButton({ Store.toggleSaved(p) }) { Ic(R.drawable.ic_close, "Remove ${p.name}", soft, 20.dp) } }) { chosen(p) } }
                items(recents) { p -> Line(R.drawable.ic_history, p.name, p.detail, soft, { IconButton({ Store.forget(p) }) { Ic(R.drawable.ic_close, "Remove ${p.name}", soft, 20.dp) } }) { chosen(p) } }
            } else if (f.isEmpty() && !busy) item { Text("Nothing found. Try a postcode or add the town.", Modifier.padding(16.dp), color = soft) }
            else items(f) { p -> Line(R.drawable.ic_location_on, p.name, p.detail, trailing = { st.pos?.let { Text(miles(metres(it, p.pos)), color = soft, fontSize = 13.sp) } }) { chosen(p) } }
        }
    } }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable fun SettingsScreen(close: () -> Unit) { val s by Store.settings.collectAsState(); val home by Store.home.collectAsState(); val work by Store.work.collectAsState()
    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) { Column(Modifier.windowInsetsPadding(WindowInsets.safeDrawing)) {
        Row(Modifier.padding(6.dp), verticalAlignment = Alignment.CenterVertically) { IconButton(close) { Ic(R.drawable.ic_arrow_back, "Back") }; Text("Settings", Modifier.padding(start = 6.dp), fontSize = 24.sp, fontWeight = FontWeight.Bold) }
        Column(Modifier.verticalScroll(rememberScrollState()).padding(horizontal = 14.dp).padding(bottom = 30.dp).widthIn(max = 640.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
            Group("Your car") {
                var choosing by remember { mutableStateOf(false) }
                Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).clickable { choosing = true }.padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) { Text(s.car.name, fontWeight = FontWeight.Bold, fontSize = 17.sp); Text("${s.car.size} battery · up to ${s.car.maxKw.roundToInt()} kW", color = soft, fontSize = 13.5.sp) }
                    Text("Change", color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.SemiBold) }
                if (choosing) CarPicker { choosing = false }
                Slide("Lowest battery at a charger", "${s.reserve}%", s.reserve, 5..25) { v -> Store.update { it.copy(reserve = v) } }
                Slide("Battery left on arrival", "${s.arriveMin}%", s.arriveMin, 5..80) { v -> Store.update { it.copy(arriveMin = v) } }
                Row(verticalAlignment = Alignment.CenterVertically) { Column(Modifier.weight(1f)) { Text("Learned consumption"); Text(if (s.factor in 0.985..1.015) "Standard for your car" else "${((s.factor - 1) * 100).roundToInt().let { if (it > 0) "+$it" else "$it" }}% against standard", color = soft, fontSize = 13.5.sp) }; TextButton({ Store.update { it.copy(factor = 1.0) } }) { Text("Reset") } }
            }
            Group("Charging") {
                Text("Slowest charger to use"); val kws = listOf(50, 100, 150); Choice(kws.map { "$it kW" }, kws.indexOf(s.minKw).coerceAtLeast(0)) { i -> Store.update { it.copy(minKw = kws[i]) } }
                Text("Preferred networks"); FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) { listOf("InstaVolt", "Gridserve", "Osprey", "IONITY", "Fastned", "MFG", "bp pulse", "Shell Recharge", "Applegreen", "evyve").forEach { n -> val on = n in s.preferred
                    FilterChip(on, { Store.update { it.copy(preferred = if (on) it.preferred - n else it.preferred + n) } }, { Text(n) }) } }
                Toggle("Include Tesla Superchargers", "Only some are open to other cars. Check the Tesla app first.", s.tesla) { v -> Store.update { it.copy(tesla = v) } }
            }
            Group("Route") {
                Toggle("Avoid tolls", null, s.avoidTolls) { v -> Store.update { it.copy(avoidTolls = v) } }; Toggle("Avoid motorways", null, s.avoidMotorways) { v -> Store.update { it.copy(avoidMotorways = v) } }; Toggle("Avoid ferries", null, s.avoidFerries) { v -> Store.update { it.copy(avoidFerries = v) } } }
            Group("Alerts and voice") {
                Toggle("Spoken directions", null, s.voice) { v -> Store.update { it.copy(voice = v) } }; Toggle("Speed camera warnings", null, s.cameraAlerts) { v -> Store.update { it.copy(cameraAlerts = v) } }; Toggle("Road report warnings", null, s.reportAlerts) { v -> Store.update { it.copy(reportAlerts = v) } } }
            Group("Map") { Choice(listOf("Auto", "Day", "Night"), s.theme) { i -> Store.update { it.copy(theme = i) } }; MapIcons() }
            if (home != null || work != null) Group("Places") { home?.let { Line(R.drawable.ic_home, "Home", it.name, trailing = { TextButton({ Store.setHome(null) }) { Text("Clear") } }) {} }; work?.let { Line(R.drawable.ic_work, "Work", it.name, trailing = { TextButton({ Store.setWork(null) }) { Text("Clear") } }) {} } }
            Group("Connections") {
                Field("National Highways key, for road closures", s.highwaysKey, "Free at developer.data.nationalhighways.co.uk. Covers motorways and major A roads in England.") { v -> Store.update { it.copy(highwaysKey = v) }; Closures.reset() }
                Field("TomTom key, for live traffic (optional)", s.tomtomKey, "Free at developer.tomtom.com. Adds traffic delays everywhere. Without it, times ignore traffic.") { v -> Store.update { it.copy(tomtomKey = v) } }
                Field("Open Charge Map key", s.ocmKey, "Optional. Adds the newest chargers to the built-in list.") { v -> Store.update { it.copy(ocmKey = v) } }
                Field("Report server", s.reportsUrl, if (BuildConfig.REPORTS_URL.isEmpty()) "An https address shares road reports between phones." else "Leave empty to use the standard one.", false) { v -> Store.update { it.copy(reportsUrl = v) } }
            }
            var policy by remember { mutableStateOf(false) }
            TextButton({ policy = true }) { Text("Privacy policy") }
            if (policy) PrivacyScreen { policy = false }
            Logo(56.dp); Text("Plug Pilot SatNav ${BuildConfig.VERSION_NAME}\nMap © OpenStreetMap contributors, OpenMapTiles, OpenFreeMap. Routing by Valhalla (FOSSGIS). Road closures: Powered by National Highways’ Transport Data Feeds. Traffic © TomTom. Car figures based on EV Database. Chargers: Open Charge Map (CC BY 4.0), operators' open data under the Public Charge Point Regulations, gathered by OEVM (Open Government Licence v3.0), National Chargepoint Registry (OGL) and OpenStreetMap (ODbL). Weather by Open-Meteo. Search by Photon and postcodes.io.\nBattery figures are estimates. Obey road signs and check a charger is working before relying on it.", color = soft, fontSize = 12.5.sp)
        }
    } } }

@Composable private fun Group(title: String, content: @Composable ColumnScope.() -> Unit) = Column { Text(title, Modifier.padding(start = 6.dp, bottom = 7.dp), color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.SemiBold)
    Surface(Modifier.fillMaxWidth(), RoundedCornerShape(22.dp), MaterialTheme.colorScheme.surface) { Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp), content = content) } }

@Composable private fun Toggle(title: String, detail: String?, on: Boolean, set: (Boolean) -> Unit) = Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).clickable { set(!on) }, verticalAlignment = Alignment.CenterVertically) {
    Column(Modifier.weight(1f).padding(end = 12.dp)) { Text(title); if (detail != null) Text(detail, color = soft, fontSize = 13.5.sp) }; Switch(on, set) }

@OptIn(ExperimentalMaterial3Api::class)
@Composable private fun Choice(names: List<String>, at: Int, set: (Int) -> Unit) = SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) { names.forEachIndexed { i, n -> SegmentedButton(i == at, { set(i) }, SegmentedButtonDefaults.itemShape(i, names.size)) { Text(n, maxLines = 1) } } }

@Composable private fun Slide(title: String, value: String, v: Int, range: IntRange, set: (Int) -> Unit) = Column { Row { Text(title, Modifier.weight(1f)); Text(value, fontWeight = FontWeight.Bold) }; Slider(v.toFloat(), { set(it.roundToInt()) }, valueRange = range.first.toFloat()..range.last.toFloat()) }

@Composable private fun Field(title: String, v: String, help: String, secret: Boolean = true, set: (String) -> Unit) { var t by remember { mutableStateOf(v) }; var seen by remember { mutableStateOf(false) }
    OutlinedTextField(t, { t = it; set(it.trim()) }, Modifier.fillMaxWidth().onFocusChanged { seen = it.isFocused }, label = { Text(title) }, supportingText = { Text(help) }, singleLine = true, shape = RoundedCornerShape(14.dp),
        visualTransformation = if (secret && !seen) PasswordVisualTransformation() else VisualTransformation.None, keyboardOptions = KeyboardOptions(autoCorrectEnabled = false, keyboardType = KeyboardType.Uri)) }

/** The privacy policy, from the copy inside the app, so it opens with no signal. */
@Composable private fun PrivacyScreen(close: () -> Unit) = androidx.compose.ui.window.Dialog(close, androidx.compose.ui.window.DialogProperties(usePlatformDefaultWidth = false)) {
    Surface(Modifier.fillMaxSize()) { Column(Modifier.safeDrawingPadding()) {
        TextButton(close, Modifier.padding(horizontal = 8.dp)) { Text("Close") }
        androidx.compose.ui.viewinterop.AndroidView({ c -> android.webkit.WebView(c).apply { setBackgroundColor(0); loadUrl("file:///android_asset/privacy.html") } }, Modifier.fillMaxWidth().weight(1f).clipToBounds())
    } }
}

/** Every car the planner knows, by make, with a search box. */
@Composable fun CarPicker(close: () -> Unit) = androidx.compose.ui.window.Dialog(close, androidx.compose.ui.window.DialogProperties(usePlatformDefaultWidth = false)) {
    val s by Store.settings.collectAsState(); var q by remember { mutableStateOf("") }
    val found = remember(q) { val w = q.trim().lowercase().split(' ').filter { it.isNotEmpty() }; CARS.filter { c -> w.all { it in c.name.lowercase() } }.groupBy { it.make } }
    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) { Column(Modifier.safeDrawingPadding().padding(horizontal = 14.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) { Logo(42.dp); Text("Which car do you drive?", Modifier.weight(1f).padding(start = 12.dp, top = 14.dp, bottom = 14.dp), fontSize = 22.sp, fontWeight = FontWeight.Bold); TextButton(close) { Text("Close") } }
        OutlinedTextField(q, { q = it }, Modifier.fillMaxWidth(), placeholder = { Text("Search make or model") }, singleLine = true, shape = RoundedCornerShape(14.dp), leadingIcon = { Ic(R.drawable.ic_search, null) })
        LazyColumn(Modifier.fillMaxSize().padding(top = 8.dp)) {
            if (found.isEmpty()) item { Text("Not in the list yet. Pick the closest car by battery size. The app then learns from your driving.", Modifier.padding(14.dp), color = soft) }
            found.forEach { (make, cars) ->
                item(make) { Text(make, Modifier.padding(start = 6.dp, top = 14.dp, bottom = 4.dp), color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.SemiBold) }
                items(cars, { it.id }) { c -> Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).clickable { Store.choose(c); close() }.padding(horizontal = 6.dp, vertical = 11.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) { Text(c.model, fontSize = 16.5.sp); Text("${c.size} · up to ${c.maxKw.roundToInt()} kW", color = soft, fontSize = 13.sp) }
                    if (s.carChosen && c.id == s.carId) Ic(R.drawable.ic_check, "Chosen", MaterialTheme.colorScheme.primary) } }
            }
        }
    } }
}

/** The app's own icon, for headings. */
@Composable fun Logo(size: androidx.compose.ui.unit.Dp) = Box(Modifier.size(size).clip(RoundedCornerShape(size * .24f)).background(androidx.compose.ui.graphics.Brush.linearGradient(listOf(Color(0xFF12405F), Color(0xFF071826)))), contentAlignment = Alignment.Center) {
    androidx.compose.foundation.Image(androidx.compose.ui.res.painterResource(R.drawable.ic_launcher_fg), null, Modifier.requiredSize(size * 1.5f)) }
