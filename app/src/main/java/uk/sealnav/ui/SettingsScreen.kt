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
import uk.sealnav.BuildConfig
import uk.sealnav.R
import uk.sealnav.car.CarBattery
import uk.sealnav.core.*
import uk.sealnav.data.*
import uk.sealnav.map.*
import uk.sealnav.nav.*

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SettingsScreen(close: () -> Unit) {
    val s by Store.settings.collectAsState()
    val home by Store.home.collectAsState()
    val work by Store.work.collectAsState()
    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
        Column(Modifier.windowInsetsPadding(WindowInsets.safeDrawing)) {
            Row(Modifier.padding(6.dp), verticalAlignment = Alignment.CenterVertically) {
                IconButton(close) { Ic(R.drawable.ic_arrow_back, "Back") }
                Text(
                    "Settings",
                    Modifier.padding(start = 6.dp),
                    fontSize = 24.sp,
                    fontWeight = FontWeight.Bold,
                )
            }
            Column(
                Modifier.verticalScroll(rememberScrollState())
                    .padding(horizontal = 14.dp)
                    .padding(bottom = 30.dp)
                    .widthIn(max = 640.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                Group("Your car") {
                    var choosing by remember { mutableStateOf(false) }
                    Row(
                        Modifier.fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .clickable { choosing = true }
                            .padding(vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text(s.car.name, fontWeight = FontWeight.Bold, fontSize = 17.sp)
                            Text(
                                "${s.car.size} battery · up to ${s.car.maxKw.roundToInt()} kW",
                                color = soft,
                                fontSize = 13.5.sp,
                            )
                        }
                        Text(
                            "Change",
                            color = MaterialTheme.colorScheme.primary,
                            fontWeight = FontWeight.SemiBold,
                        )
                    }
                    if (choosing) CarPicker { choosing = false }
                    Slide("Lowest battery at a charger", "${s.reserve}%", s.reserve, 5..25) { v ->
                        Store.update { it.copy(reserve = v) }
                    }
                    Slide("Battery left on arrival", "${s.arriveMin}%", s.arriveMin, 5..80) { v ->
                        Store.update { it.copy(arriveMin = v) }
                    }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text("Learned consumption")
                            Text(
                                if (s.factor in 0.985..1.015) "Standard for your car"
                                else
                                    "${((s.factor - 1) * 100).roundToInt().let { if (it > 0) "+$it" else "$it" }}% against standard",
                                color = soft,
                                fontSize = 13.5.sp,
                            )
                        }
                        TextButton({ Store.update { it.copy(factor = 1.0) } }) { Text("Reset") }
                    }
                }
                Group("Country and driving") {
                    var countries by remember { mutableStateOf(false) }
                    Row(
                        Modifier.fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .clickable { countries = true }
                            .padding(vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text("Country you're from", color = soft, fontSize = 13.5.sp)
                            Text(country(s.home).name, fontWeight = FontWeight.Bold, fontSize = 17.sp)
                        }
                        Text(
                            "Change",
                            color = MaterialTheme.colorScheme.primary,
                            fontWeight = FontWeight.SemiBold,
                        )
                    }
                    if (countries)
                        CountryPicker({ countries = false }) { c ->
                            Store.update { it.copy(home = c.code, leftHand = !c.left) }
                            Nav.units()
                            countries = false
                        }
                    Text("Steering wheel")
                    Choice(listOf("On the right", "On the left"), if (s.leftHand) 1 else 0) { i ->
                        Store.update { it.copy(leftHand = i == 1) }
                    }
                    Text("Distances and speed")
                    Choice(listOf("Local", "Miles", "Kilometres"), s.units) { i ->
                        Store.update { it.copy(units = i) }
                        Nav.units()
                    }
                    Text(
                        "Local follows the road signs of the country you're driving in.",
                        color = soft,
                        fontSize = 13.5.sp,
                    )
                }
                Group("Battery level from the car") { CarBatteryRow() }
                Group("Charging") {
                    Text("Chargers on the map")
                    Choice(listOf("Nearby", "All"), if (s.allChargers) 1 else 0) { i ->
                        Store.update { it.copy(allChargers = i == 1) }
                    }
                    Text(
                        "Nearby shows those within 5 miles of your route, or 50 miles of you when there is no route.",
                        color = soft,
                        fontSize = 13.5.sp,
                    )
                    Text("Slowest charger to use")
                    val kws = listOf(50, 100, 150)
                    Choice(kws.map { "$it kW" }, kws.indexOf(s.minKw).coerceAtLeast(0)) { i ->
                        Store.update { it.copy(minKw = kws[i]) }
                    }
                    Text("Preferred networks")
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        listOf(
                                "InstaVolt",
                                "Gridserve",
                                "Osprey",
                                "IONITY",
                                "Fastned",
                                "MFG",
                                "bp pulse",
                                "Shell Recharge",
                                "Applegreen",
                                "evyve",
                            )
                            .forEach { n ->
                                val on = n in s.preferred
                                FilterChip(
                                    on,
                                    {
                                        Store.update {
                                            it.copy(
                                                preferred =
                                                    if (on) it.preferred - n else it.preferred + n
                                            )
                                        }
                                    },
                                    { Text(n) },
                                )
                            }
                    }
                    Toggle(
                        "Include Tesla Superchargers",
                        "Only some are open to other cars. Check the Tesla app first.",
                        s.tesla,
                    ) { v ->
                        Store.update { it.copy(tesla = v) }
                    }
                }
                Group("Route") {
                    Toggle("Avoid tolls", null, s.avoidTolls) { v ->
                        Store.update { it.copy(avoidTolls = v) }
                    }
                    Toggle("Avoid motorways", null, s.avoidMotorways) { v ->
                        Store.update { it.copy(avoidMotorways = v) }
                    }
                    Toggle("Avoid ferries", null, s.avoidFerries) { v ->
                        Store.update { it.copy(avoidFerries = v) }
                    }
                }
                Group("Alerts and voice") {
                    Toggle("Spoken directions", null, s.voice) { v ->
                        Store.update { it.copy(voice = v) }
                    }
                    Toggle("Warnings only", "No turn-by-turn speech, just warnings.", s.alertsOnly) { v ->
                        Store.update { it.copy(alertsOnly = v) }
                    }
                    Toggle("Speed limit warnings", "When you're over, or a lower limit is coming.", s.speedAlerts) { v ->
                        Store.update { it.copy(speedAlerts = v) }
                    }
                    Toggle(
                        "Speed limit without a route",
                        "Sends your position to the map service while you drive.",
                        s.freeLimit,
                    ) { v ->
                        Store.update { it.copy(freeLimit = v) }
                    }
                    Toggle("Sharp bend warnings", null, s.bendAlerts) { v ->
                        Store.update { it.copy(bendAlerts = v) }
                    }
                    Toggle("Speed camera warnings", null, s.cameraAlerts) { v ->
                        Store.update { it.copy(cameraAlerts = v) }
                    }
                    Toggle("Road report warnings", null, s.reportAlerts) { v ->
                        Store.update { it.copy(reportAlerts = v) }
                    }
                }
                Group("Map") {
                    Choice(listOf("Auto", "Day", "Night"), s.theme) { i ->
                        Store.update { it.copy(theme = i) }
                    }
                    MapIcons()
                }
                if (home != null || work != null)
                    Group("Places") {
                        home?.let {
                            Line(
                                R.drawable.ic_home,
                                "Home",
                                it.name,
                                trailing = {
                                    TextButton({ Store.setHome(null) }) { Text("Clear") }
                                },
                            ) {}
                        }
                        work?.let {
                            Line(
                                R.drawable.ic_work,
                                "Work",
                                it.name,
                                trailing = {
                                    TextButton({ Store.setWork(null) }) { Text("Clear") }
                                },
                            ) {}
                        }
                    }
                Group("Connections") {
                    Field(
                        "National Highways key, for road closures",
                        s.highwaysKey,
                        "Free at developer.data.nationalhighways.co.uk. Covers motorways and major A roads in England.",
                    ) { v ->
                        Store.update { it.copy(highwaysKey = v) }
                        Closures.reset()
                    }
                    Field(
                        "TomTom key, for live traffic (optional)",
                        s.tomtomKey,
                        "Free at developer.tomtom.com. Adds traffic delays everywhere. Without it, times ignore traffic.",
                    ) { v ->
                        Store.update { it.copy(tomtomKey = v) }
                    }
                    Field(
                        "Open Charge Map key",
                        s.ocmKey,
                        "Optional. Adds the newest chargers to the built-in list.",
                    ) { v ->
                        Store.update { it.copy(ocmKey = v) }
                    }
                    Field(
                        "Report server",
                        s.reportsUrl,
                        if (Reports.builtIn.isEmpty())
                            "An https address shares road reports between phones."
                        else "Leave empty to use the standard one.",
                        false,
                    ) { v ->
                        Store.update { it.copy(reportsUrl = v) }
                    }
                }
                Group("App version") { UpdateCheck() }
                var policy by remember { mutableStateOf(false) }
                TextButton({ policy = true }) { Text("Privacy policy") }
                if (policy) PrivacyScreen { policy = false }
                Logo(56.dp)
                Text(
                    "Plug Pilot SatNav ${BuildConfig.VERSION_NAME}\nMap © OpenStreetMap contributors, OpenMapTiles, OpenFreeMap. Routing by Valhalla (FOSSGIS). Road closures: Powered by National Highways’ Transport Data Feeds. Traffic © TomTom. Car figures based on EV Database. Chargers: Open Charge Map (CC BY 4.0), operators' open data under the Public Charge Point Regulations, gathered by OEVM (Open Government Licence v3.0), National Chargepoint Registry (OGL) and OpenStreetMap (ODbL). Weather by Open-Meteo. Search by Photon and postcodes.io.\nBattery figures are estimates. Obey road signs and check a charger is working before relying on it.",
                    color = soft,
                    fontSize = 12.5.sp,
                )
            }
        }
    }
}

@Composable
private fun Group(title: String, content: @Composable ColumnScope.() -> Unit) = Column {
    Text(
        title,
        Modifier.padding(start = 6.dp, bottom = 7.dp),
        color = MaterialTheme.colorScheme.primary,
        fontWeight = FontWeight.SemiBold,
    )
    Surface(Modifier.fillMaxWidth(), RoundedCornerShape(22.dp), MaterialTheme.colorScheme.surface) {
        Column(
            Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
            content = content,
        )
    }
}

@Composable
private fun Toggle(title: String, detail: String?, on: Boolean, set: (Boolean) -> Unit) =
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).clickable { set(!on) },
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f).padding(end = 12.dp)) {
            Text(title)
            if (detail != null) Text(detail, color = soft, fontSize = 13.5.sp)
        }
        Switch(on, set)
    }

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun Choice(names: List<String>, at: Int, set: (Int) -> Unit) =
    SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
        names.forEachIndexed { i, n ->
            SegmentedButton(i == at, { set(i) }, SegmentedButtonDefaults.itemShape(i, names.size)) {
                Text(n, maxLines = 1)
            }
        }
    }

@Composable
private fun Slide(title: String, value: String, v: Int, range: IntRange, set: (Int) -> Unit) =
    Column {
        Row {
            Text(title, Modifier.weight(1f))
            Text(value, fontWeight = FontWeight.Bold)
        }
        Slider(
            v.toFloat(),
            { set(it.roundToInt()) },
            valueRange = range.first.toFloat()..range.last.toFloat(),
        )
    }

@Composable
private fun Field(
    title: String,
    v: String,
    help: String,
    secret: Boolean = true,
    set: (String) -> Unit,
) {
    var t by remember { mutableStateOf(v) }
    var seen by remember { mutableStateOf(false) }
    OutlinedTextField(
        t,
        {
            t = it
            set(it.trim())
        },
        Modifier.fillMaxWidth().onFocusChanged { seen = it.isFocused },
        label = { Text(title) },
        supportingText = { Text(help) },
        singleLine = true,
        shape = RoundedCornerShape(14.dp),
        visualTransformation =
            if (secret && !seen) PasswordVisualTransformation() else VisualTransformation.None,
        keyboardOptions =
            KeyboardOptions(autoCorrectEnabled = false, keyboardType = KeyboardType.Uri),
    )
}

@Composable
private fun CountryPicker(close: () -> Unit, pick: (Country) -> Unit) =
    AlertDialog(
        close,
        confirmButton = { TextButton(close) { Text("Cancel") } },
        title = { Text("Country you're from") },
        text = {
            LazyColumn {
                items(COUNTRIES) { c ->
                    Text(
                        c.name,
                        Modifier.fillMaxWidth().clickable { pick(c) }.padding(vertical = 13.dp),
                        fontSize = 17.sp,
                    )
                }
            }
        },
    )

@Composable
private fun CarBatteryRow() {
    val c = androidx.compose.ui.platform.LocalContext.current
    val live by CarBattery.live.collectAsState()
    var allowed by remember { mutableStateOf(CarBattery.allowed(c)) }
    val ask =
        androidx.activity.compose.rememberLauncherForActivityResult(
            androidx.activity.result.contract.ActivityResultContracts.RequestPermission()
        ) {
            allowed = it
        }
    Text(
        when {
            live -> "Your car is sending its battery level. There is nothing to type in."
            allowed ->
                "Allowed. The level updates by itself in Android Auto if your car shares it. If it doesn't, tap the battery on the map to set it."
            else -> "In Android Auto, some cars share their battery level so you don't have to type it in."
        },
        color = soft,
        fontSize = 14.sp,
    )
    if (!allowed)
        Quiet("Allow", Modifier.fillMaxWidth()) { ask.launch(CarBattery.PERMISSION) }
}

/** Looks for a newer version when tapped, then offers the download. */
@Composable
private fun UpdateCheck() {
    val c = androidx.compose.ui.platform.LocalContext.current
    val scope = rememberCoroutineScope()
    val play = remember { Updates.fromPlay(c) }
    var busy by remember { mutableStateOf(false) }
    var found by remember { mutableStateOf<Update?>(null) }
    var note by remember { mutableStateOf("You have version ${BuildConfig.VERSION_NAME}.") }
    Text(note, Modifier.semantics { liveRegion = LiveRegionMode.Polite })
    Button(
        {
            val u = found
            when {
                play -> if (!Updates.openPlay(c)) note = "Google Play could not be opened."
                u != null ->
                    note =
                        if (Updates.open(c, u.apk))
                            "Downloading version ${u.version}. Open the file when it finishes to install it. Your settings are kept."
                        else "No web browser found to download the update."
                else ->
                    scope.launch {
                        busy = true
                        note = "Checking for updates…"
                        try {
                            found = Updates.check()
                            note =
                                found?.let { "Version ${it.version} is ready to download." }
                                    ?: "You have the latest version, ${BuildConfig.VERSION_NAME}."
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            note = e.friendly()
                        } finally {
                            busy = false
                        }
                    }
            }
        },
        Modifier.fillMaxWidth(),
        enabled = !busy,
    ) {
        Text(
            when {
                busy -> "Checking…"
                play -> "Update in Google Play"
                found != null -> "Download version ${found!!.version}"
                else -> "Check for updates"
            }
        )
    }
}

/** The privacy policy, from the copy inside the app, so it opens with no signal. */
@Composable
private fun PrivacyScreen(close: () -> Unit) =
    androidx.compose.ui.window.Dialog(
        close,
        androidx.compose.ui.window.DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Surface(Modifier.fillMaxSize()) {
            Column(Modifier.safeDrawingPadding()) {
                TextButton(close, Modifier.padding(horizontal = 8.dp)) { Text("Close") }
                androidx.compose.ui.viewinterop.AndroidView(
                    { c ->
                        android.webkit.WebView(c).apply {
                            setBackgroundColor(0)
                            loadUrl("file:///android_asset/privacy.html")
                        }
                    },
                    Modifier.fillMaxWidth().weight(1f).clipToBounds(),
                )
            }
        }
    }
