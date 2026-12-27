package uk.sealnav.ui

import android.graphics.PointF
import androidx.activity.compose.BackHandler
import androidx.compose.animation.*
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.*
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.*
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.*
import org.maplibre.android.maps.*
import uk.sealnav.PlugPilotApp
import uk.sealnav.R
import uk.sealnav.core.*
import uk.sealnav.data.*
import uk.sealnav.map.MapLayer
import uk.sealnav.nav.*

@Composable
fun Root(
    night: Boolean,
    allowed: Boolean,
    incoming: String?,
    taken: () -> Unit,
    request: () -> Unit,
) {
    val st by Nav.state.collectAsStateWithLifecycle()
    val reports by Reports.all.collectAsStateWithLifecycle()
    val prefs by Store.settings.collectAsStateWithLifecycle()
    var layer by remember { mutableStateOf<MapLayer?>(null) }
    var follow by remember { mutableStateOf(true) }
    var search by remember { mutableStateOf<String?>(null) }
    var pick by remember { mutableStateOf<String?>(null) }
    var settings by remember { mutableStateOf(false) }
    var battery by remember { mutableStateOf(false) }
    var reporting by remember { mutableStateOf(false) }
    var icons by remember { mutableStateOf(false) }
    var charger by remember { mutableStateOf<Charger?>(null) }
    var pin by remember { mutableStateOf<Place?>(null) }
    // What is being chosen by tapping the map: Home, Work, or empty for any place
    val focus = androidx.compose.ui.platform.LocalFocusManager.current
    val keyboard = androidx.compose.ui.platform.LocalSoftwareKeyboardController.current
    var pointing by remember { mutableStateOf<String?>(null) }
    val home by Store.home.collectAsStateWithLifecycle()
    val work by Store.work.collectAsStateWithLifecycle()
    val saved by Store.saved.collectAsStateWithLifecycle()
    val parked by Store.parked.collectAsStateWithLifecycle()
    var topPx by remember { mutableIntStateOf(0) }
    var bottomPx by remember { mutableIntStateOf(0) }
    val scope = rememberCoroutineScope()
    fun drop(p: Pt) {
        pin = Place("Dropped pin", "", p)
        scope.launch {
            val named = Places.nameOf(p)
            if (pin?.pos == p) pin = named
        }
    }
    LaunchedEffect(incoming) {
        if (incoming != null) {
            search = incoming
            taken()
        }
    }

    BoxWithConstraints(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
        val wide = maxWidth > maxHeight && maxWidth > 560.dp
        val side = 390.dp
        val sidePx = with(LocalDensity.current) { (side + 24.dp).roundToPx() }
        MapBox(
            night,
            { layer = it },
            { follow = it },
            tap = { p, l ->
                val c = if (pointing == null) l.chargerAt(p) else null
                val open = charger != null || pin != null
                charger = c
                when {
                    c != null -> pin = null
                    pointing != null -> drop(l.at(p))
                    // A tap beside an open card closes it; otherwise it picks that spot
                    open -> pin = null
                    st.mode == Mode.FREE -> drop(l.at(p))
                }
            },
            hold = { p ->
                if (!st.active) {
                    charger = null
                    drop(p)
                }
            },
        )
        LaunchedEffect(layer, st, reports, prefs, home, work, saved, parked, pin) {
            layer?.marked = pin?.pos
            layer?.draw(st)
        }
        LaunchedEffect(layer, topPx, bottomPx, wide) {
            layer?.padding(
                if (wide) sidePx else 0,
                if (wide) 0 else topPx,
                0,
                if (wide) 0 else bottomPx,
            )
        }
        val area =
            if (wide) Modifier.width(side + 24.dp).fillMaxHeight() else Modifier.fillMaxSize()

        // Top panel
        Column(
            area.windowInsetsPadding(WindowInsets.safeDrawing).padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Column(Modifier.onSizeChanged { topPx = it.height + 90 }) {
                AnimatedContent(
                    st.mode == Mode.DRIVING,
                    label = "top",
                    transitionSpec = {
                        (slideInVertically { -it } + fadeIn()) togetherWith
                            (slideOutVertically { -it } + fadeOut())
                    },
                ) { driving ->
                    if (driving) Banner(st)
                    else if (st.mode == Mode.FREE)
                        SearchPill(st, { search = "" }, { settings = true }, { battery = true })
                    else Spacer(Modifier.fillMaxWidth())
                }
            }
            AnimatedVisibility(
                st.alert != null,
                enter = slideInVertically { -it / 2 } + fadeIn(),
                exit = fadeOut(),
            ) {
                var a by remember { mutableStateOf(st.alert) }
                st.alert?.let { a = it }
                a?.let { AlertCard(it, st.mph) }
            }
            AnimatedVisibility(
                st.ask != null,
                enter = fadeIn() + expandVertically(),
                exit = fadeOut() + shrinkVertically(),
            ) {
                var r by remember { mutableStateOf(st.ask) }
                st.ask?.let { r = it }
                r?.let { AskCard(it) }
            }
        }

        // Buttons on the map
        val bottomPad = with(LocalDensity.current) { if (wide) 0.dp else bottomPx.toDp() }
        Column(
            Modifier.align(Alignment.BottomEnd)
                .windowInsetsPadding(
                    WindowInsets.safeDrawing.only(
                        WindowInsetsSides.Horizontal +
                            if (wide) WindowInsetsSides.Bottom else WindowInsetsSides.Horizontal
                    )
                )
                .padding(end = 14.dp, bottom = bottomPad + 14.dp),
            horizontalAlignment = Alignment.End,
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            if (st.mode == Mode.DRIVING)
                Round(
                    if (prefs.voice) R.drawable.ic_volume_up else R.drawable.ic_volume_off,
                    if (prefs.voice) "Mute voice" else "Turn voice on",
                    size = 48.dp,
                ) {
                    Store.update { it.copy(voice = !it.voice) }
                }
            if (st.mode == Mode.FREE)
                Round(R.drawable.ic_layers, "Map icons", size = 48.dp) { icons = true }
            AnimatedVisibility(
                !follow && st.mode != Mode.PREVIEW,
                enter = scaleIn(),
                exit = scaleOut(),
            ) {
                Round(
                    R.drawable.ic_my_location,
                    "Centre on my car",
                    tint = MaterialTheme.colorScheme.secondary,
                ) {
                    charger = null
                    pin = null
                    layer?.recentre()
                }
            }
            if (st.mode == Mode.FREE || st.active)
                Round(
                    R.drawable.ic_campaign,
                    "Report something on the road",
                    size = 60.dp,
                    color = Amber,
                    tint = Color(0xFF2A1C00),
                ) {
                    reporting = true
                }
        }
        if (st.active || st.mph > 5)
            SpeedBadge(
                st,
                Modifier.align(if (wide) Alignment.TopEnd else Alignment.BottomStart)
                    .then(
                        if (wide) Modifier.windowInsetsPadding(WindowInsets.safeDrawing)
                        else Modifier
                    )
                    .padding(start = 14.dp, end = 14.dp, top = 14.dp, bottom = bottomPad + 14.dp),
            )

        // Bottom panel
        Box(area.align(Alignment.BottomStart), contentAlignment = Alignment.BottomCenter) {
            Column(
                Modifier.fillMaxWidth()
                    .onSizeChanged { bottomPx = it.height }
                    .windowInsetsPadding(
                        WindowInsets.safeDrawing.only(
                            WindowInsetsSides.Bottom + WindowInsetsSides.Horizontal
                        )
                    )
                    .padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Notices(st)
                val c = charger
                val p = pin
                when {
                    !allowed -> PermissionCard(request)
                    pointing != null && st.mode == Mode.FREE ->
                        PointCard(
                            pointing!!,
                            p,
                            {
                                pointing = null
                                pin = null
                            },
                        ) { x ->
                            when (pointing) {
                                "Home" -> Store.setHome(x)
                                "Work" -> Store.setWork(x)
                                else -> Nav.preview(x)
                            }
                            if (pointing != "") Nav.notice("$pointing set")
                            pointing = null
                            pin = null
                        }
                    c != null ->
                        ChargerCard(
                            c,
                            st,
                            { charger = null },
                            if (st.mode == Mode.PREVIEW) null
                            else {
                                {
                                    charger = null
                                    if (st.active) Nav.addStop(c)
                                    else Nav.preview(Place(c.title, c.address, c.pos))
                                }
                            },
                        )
                    p != null && st.mode == Mode.FREE ->
                        PinCard(p, st, { pin = null }) {
                            pin = null
                            Nav.preview(p)
                        }
                    st.mode == Mode.FREE ->
                        HomeCard(
                            st,
                            { pick = it },
                            { search = "" },
                            {
                                layer?.show(it.pos)
                                charger = it
                            },
                            {
                                layer?.show(it.pos, 16.5)
                                pin = it
                            },
                        )
                    st.mode == Mode.PLANNING -> PlanningCard(st)
                    st.mode == Mode.PREVIEW ->
                        PreviewCard(st, wide, { charger = it }) { battery = true }
                    st.mode == Mode.DRIVING ->
                        TripBar(st, { battery = true }) {
                            layer?.show(it.pos)
                            charger = it
                        }
                    st.mode == Mode.CHARGING -> ChargingCard(st)
                    st.mode == Mode.ARRIVED -> ArrivedCard(st)
                }
            }
        }

        AnimatedVisibility(
            search != null || pick != null,
            enter = fadeIn() + slideInVertically { it / 12 },
            exit = fadeOut(),
        ) {
            SearchScreen(
                search ?: "",
                pick,
                st,
                close = {
                    search = null
                    pick = null
                },
                onMap = {
                    focus.clearFocus()
                    keyboard?.hide()
                    pointing = pick ?: ""
                    charger = null
                    pin = null
                    search = null
                    pick = null
                },
            ) { place ->
                when (pick) {
                    "Home" -> Store.setHome(place)
                    "Work" -> Store.setWork(place)
                    else -> {
                        charger = null
                        pin = null
                        Nav.preview(place)
                    }
                }
                search = null
                pick = null
            }
        }
        AnimatedVisibility(
            settings,
            enter = fadeIn() + slideInHorizontally { it / 8 },
            exit = fadeOut() + slideOutHorizontally { it / 8 },
        ) {
            SettingsScreen { settings = false }
        }
        // First run: ask for the car once the map is up, so it never slows the start.
        var asked by remember { mutableStateOf(prefs.carChosen) }
        var settled by remember { mutableStateOf(false) }
        LaunchedEffect(Unit) {
            kotlinx.coroutines.delay(1500)
            settled = true
        }
        if (settled && !asked && st.pos != null && st.mode == Mode.FREE && search == null)
            CarPicker { asked = true }
        if (battery) BatteryDialog(st) { battery = false }
        if (icons) IconsSheet { icons = false }
        if (reporting) ReportSheet { reporting = false }

        BackHandler(charger != null || pin != null || pointing != null) {
            pointing = null
            charger = null
            pin = null
        }
        BackHandler(
            st.mode == Mode.PREVIEW || st.mode == Mode.PLANNING || st.mode == Mode.ARRIVED
        ) {
            Nav.stop()
        }
        BackHandler(search != null || pick != null) {
            search = null
            pick = null
        }
        BackHandler(settings) { settings = false }
    }
}

@Composable
private fun MapBox(
    night: Boolean,
    ready: (MapLayer) -> Unit,
    follow: (Boolean) -> Unit,
    tap: (PointF, MapLayer) -> Unit,
    hold: (Pt) -> Unit,
) {
    val ctx = LocalContext.current
    val life = LocalLifecycleOwner.current.lifecycle
    val onTap by rememberUpdatedState(tap)
    val onHold by rememberUpdatedState(hold)
    val onFollow by rememberUpdatedState(follow)
    var layer by remember { mutableStateOf<MapLayer?>(null) }
    val view = remember {
        PlugPilotApp.maps(ctx)
        MapView(
                ctx,
                MapLibreMapOptions.createFromAttributes(ctx)
                    .textureMode(false)
                    .foregroundLoadColor(if (night) 0xFF121821.toInt() else 0xFFF2F4F7.toInt())
                    .camera(
                        org.maplibre.android.camera.CameraPosition.Builder()
                            .target(
                                (Nav.state.value.pos ?: Pt(53.0, -1.8)).let {
                                    org.maplibre.android.geometry.LatLng(it.lat, it.lon)
                                }
                            )
                            .zoom(if (Nav.state.value.pos == null) 5.5 else 14.0)
                            .build()
                    ),
            )
            .apply {
                onCreate(null)
                getMapAsync { m ->
                    val l = MapLayer(ctx, m, false, { onFollow(it) })
                    layer = l
                    ready(l)
                    m.addOnMapClickListener {
                        onTap(m.projection.toScreenLocation(it), l)
                        true
                    }
                    m.addOnMapLongClickListener {
                        onHold(Pt(it.latitude, it.longitude))
                        true
                    }
                }
            }
    }
    DisposableEffect(life) {
        val o = LifecycleEventObserver { _, e ->
            when (e) {
                Lifecycle.Event.ON_START -> view.onStart()
                Lifecycle.Event.ON_RESUME -> view.onResume()
                Lifecycle.Event.ON_PAUSE -> view.onPause()
                Lifecycle.Event.ON_STOP -> view.onStop()
                else -> {}
            }
        }
        life.addObserver(o)
        onDispose {
            life.removeObserver(o)
            view.onDestroy()
        }
    }
    LaunchedEffect(layer, night) { layer?.theme(night) }
    AndroidView({ view }, Modifier.fillMaxSize())
}

@Composable
private fun Notices(st: NavState) {
    LaunchedEffect(st.notice) {
        if (st.notice != null) {
            delay(3500)
            Nav.notice(null)
        }
    }
    LaunchedEffect(st.error) {
        if (st.error != null) {
            delay(9000)
            Nav.clearError()
        }
    }
    AnimatedVisibility(st.error != null) {
        var t by remember { mutableStateOf("") }
        st.error?.let { t = it }
        Panel(Modifier.fillMaxWidth(), color = Red, shape = RoundedCornerShape(18.dp)) {
            Row(Modifier.padding(start = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(
                    t,
                    Modifier.weight(1f).padding(vertical = 14.dp),
                    color = Color.White,
                    fontWeight = FontWeight.Medium,
                )
                IconButton({ Nav.clearError() }) { Ic(R.drawable.ic_close, "Dismiss", Color.White) }
            }
        }
    }
    AnimatedVisibility(st.notice != null) {
        var t by remember { mutableStateOf("") }
        st.notice?.let { t = it }
        Panel(color = Color(0xFF1C2734), shape = RoundedCornerShape(50)) {
            Text(
                t,
                Modifier.padding(horizontal = 18.dp, vertical = 11.dp),
                color = Color.White,
                fontSize = 14.sp,
            )
        }
    }
}
