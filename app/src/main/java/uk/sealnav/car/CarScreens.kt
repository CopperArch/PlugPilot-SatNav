package uk.sealnav.car

import android.text.SpannableString
import android.text.Spanned
import androidx.car.app.*
import androidx.car.app.constraints.ConstraintManager
import androidx.car.app.model.*
import androidx.car.app.model.Action
import androidx.car.app.model.Alert
import androidx.car.app.navigation.model.*
import androidx.core.graphics.drawable.IconCompat
import androidx.lifecycle.lifecycleScope
import java.time.ZonedDateTime
import kotlin.math.roundToInt
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import uk.sealnav.R
import uk.sealnav.core.*
import uk.sealnav.core.Step
import uk.sealnav.data.*
import uk.sealnav.data.Place
import uk.sealnav.map.*
import uk.sealnav.nav.*
import uk.sealnav.nav.Mode
import uk.sealnav.ui.headline

fun CarContext.icon(id: Int, tint: CarColor? = null): CarIcon =
    CarIcon.Builder(IconCompat.createWithResource(this, id))
        .apply { if (tint != null) setTint(tint) }
        .build()

private fun limit(c: CarContext, type: Int, most: Int) = runCatching {
    c.getCarService(ConstraintManager::class.java).getContentLimit(type)
}
    .getOrDefault(6)
    .coerceIn(1, most)

fun distance(m: Double): Distance {
    if (Units.metric) {
        val d = m.coerceAtLeast(0.0)
        return when {
            d < 950 -> Distance.create((d / 10).roundToInt() * 10.0, Distance.UNIT_METERS)
            d < 9950 ->
                Distance.create((d / 100).roundToInt() / 10.0, Distance.UNIT_KILOMETERS_P1)
            else -> Distance.create((d / 1000).roundToInt().toDouble(), Distance.UNIT_KILOMETERS)
        }
    }
    val mi = m.coerceAtLeast(0.0) / 1609.344
    return if (mi < 0.19)
        Distance.create(
            (m.coerceAtLeast(0.0) * 1.09361 / 10).roundToInt() * 10.0,
            Distance.UNIT_YARDS,
        )
    else if (mi < 9.95) Distance.create((mi * 10).roundToInt() / 10.0, Distance.UNIT_MILES_P1)
    else Distance.create(mi.roundToInt().toDouble(), Distance.UNIT_MILES)
}

fun Step.car(c: CarContext): androidx.car.app.navigation.model.Step {
    val type =
        when (turn) {
            Turn.DEPART -> Maneuver.TYPE_DEPART
            Turn.STRAIGHT -> Maneuver.TYPE_STRAIGHT
            Turn.SLIGHT_LEFT -> Maneuver.TYPE_TURN_SLIGHT_LEFT
            Turn.LEFT -> Maneuver.TYPE_TURN_NORMAL_LEFT
            Turn.SHARP_LEFT -> Maneuver.TYPE_TURN_SHARP_LEFT
            Turn.SLIGHT_RIGHT -> Maneuver.TYPE_TURN_SLIGHT_RIGHT
            Turn.RIGHT -> Maneuver.TYPE_TURN_NORMAL_RIGHT
            Turn.SHARP_RIGHT -> Maneuver.TYPE_TURN_SHARP_RIGHT
            Turn.UTURN -> Maneuver.TYPE_U_TURN_RIGHT
            Turn.KEEP_LEFT -> Maneuver.TYPE_KEEP_LEFT
            Turn.KEEP_RIGHT -> Maneuver.TYPE_KEEP_RIGHT
            Turn.EXIT_LEFT -> Maneuver.TYPE_OFF_RAMP_NORMAL_LEFT
            Turn.EXIT_RIGHT -> Maneuver.TYPE_OFF_RAMP_NORMAL_RIGHT
            Turn.MERGE -> Maneuver.TYPE_MERGE_SIDE_UNSPECIFIED
            Turn.ROUNDABOUT ->
                if (roundaboutExit > 0) Maneuver.TYPE_ROUNDABOUT_ENTER_AND_EXIT_CW
                else Maneuver.TYPE_ROUNDABOUT_ENTER_CW
            Turn.FERRY -> Maneuver.TYPE_FERRY_BOAT
            Turn.WAYPOINT,
            Turn.ARRIVE -> Maneuver.TYPE_DESTINATION
        }
    val m = Maneuver.Builder(type).setIcon(c.icon(icon()))
    if (type == Maneuver.TYPE_ROUNDABOUT_ENTER_AND_EXIT_CW)
        m.setRoundaboutExitNumber(roundaboutExit)
    val cue =
        if (turn == Turn.ROUNDABOUT && roundaboutExit > 0)
            "Exit $roundaboutExit · ${headline(this)}"
        else headline(this)
    return androidx.car.app.navigation.model.Step.Builder(cue)
        .setManeuver(m.build())
        .setRoad(road.ifBlank { cue })
        .build()
}

/** The main screen: the map alone, or turn by turn while driving. */
class DriveScreen(c: CarContext, private val map: CarMap) : Screen(c) {
    init {
        lifecycleScope.launch {
            Nav.state
                .map {
                    listOf(
                        it.mode,
                        it.step,
                        if (it.stepM < 400) (it.stepM / 20).toInt()
                        else 1000 + (it.stepM / 160).toInt(),
                        it.remainMin.toInt(),
                        it.arriveSoc,
                        it.rerouting,
                        it.stopIndex,
                    )
                }
                .distinctUntilChanged()
                .conflate()
                .collect {
                    invalidate()
                    delay(700)
                }
        }
        lifecycleScope.launch {
            Nav.state.map { it.ask }.distinctUntilChanged().collect { r -> if (r != null) ask(r) }
        }
        lifecycleScope.launch {
            Nav.state
                .map { it.error ?: it.notice }
                .distinctUntilChanged()
                .collect { t ->
                    if (t != null) {
                        CarToast.makeText(carContext, t, CarToast.LENGTH_LONG).show()
                        delay(3000)
                        Nav.clearError()
                        Nav.notice(null)
                    }
                }
        }
    }

    private fun ask(r: Report) {
        if (carContext.carAppApiLevel < 5) return
        runCatching {
            carContext
                .getCarService(AppManager::class.java)
                .showAlert(
                    Alert.Builder(
                            r.id.hashCode(),
                            CarText.create("${r.kind.label} still there?"),
                            10_000,
                        )
                        .setIcon(carContext.icon(r.kind.icon))
                        .addAction(
                            Action.Builder()
                                .setTitle("Yes")
                                .setFlags(Action.FLAG_PRIMARY)
                                .setOnClickListener { Nav.answer(r, true) }
                                .build()
                        )
                        .addAction(
                            Action.Builder()
                                .setTitle("Gone")
                                .setOnClickListener { Nav.answer(r, false) }
                                .build()
                        )
                        .build()
                )
        }
    }

    override fun onGetTemplate(): Template {
        val s = Nav.state.value
        val b = NavigationTemplate.Builder().setBackgroundColor(CarColor.PRIMARY)
        val strip = ActionStrip.Builder()
        fun act(icon: Int, f: () -> Unit) =
            Action.Builder().setIcon(carContext.icon(icon)).setOnClickListener(f).build()
        if (s.active) {
            strip.addAction(
                Action.Builder().setTitle("End").setOnClickListener { Nav.stop() }.build()
            )
            strip.addAction(
                act(R.drawable.ic_battery_charging_full) {
                    screenManager.push(BatteryScreen(carContext))
                }
            )
        } else {
            strip.addAction(
                Action.Builder()
                    .setIcon(carContext.icon(R.drawable.ic_search))
                    .setTitle("Search")
                    .setOnClickListener { screenManager.push(SearchScreen(carContext)) }
                    .build()
            )
            strip.addAction(
                act(R.drawable.ic_battery_charging_full) {
                    screenManager.push(BatteryScreen(carContext))
                }
            )
        }
        strip.addAction(
            act(R.drawable.ic_ev_station) { screenManager.push(ChargersScreen(carContext)) }
        )
        strip.addAction(
            act(R.drawable.ic_campaign) { screenManager.push(ReportScreen(carContext)) }
        )
        b.setActionStrip(strip.build())
        if (carContext.carAppApiLevel >= 2)
            b.setMapActionStrip(
                ActionStrip.Builder()
                    .addAction(Action.PAN)
                    .addAction(act(R.drawable.ic_my_location) { map.recentre() })
                    .addAction(act(R.drawable.ic_add) { map.zoom(1.0) })
                    .addAction(act(R.drawable.ic_remove) { map.zoom(-1.0) })
                    .build()
            )
        val step = s.step
        when {
            s.mode == Mode.CHARGING -> {
                val stop = s.nextStop
                b.setNavigationInfo(
                    MessageInfo.Builder("Charging to ${stop?.leave}%")
                        .setText("Unplug when ready, then drive on. About ${stop?.minutes} min.")
                        .setImage(carContext.icon(R.drawable.ic_ev_station))
                        .build()
                )
            }
            s.mode == Mode.ARRIVED ->
                b.setNavigationInfo(
                    MessageInfo.Builder("You've arrived")
                        .setText("${s.dest?.name} · ${s.soc.roundToInt()}% battery")
                        .setImage(carContext.icon(R.drawable.ic_flag))
                        .build()
                )
            s.active && (s.rerouting || step == null) ->
                b.setNavigationInfo(RoutingInfo.Builder().setLoading(true).build())
            s.active -> {
                val r =
                    RoutingInfo.Builder().setCurrentStep(step!!.car(carContext), distance(s.stepM))
                s.then
                    ?.takeIf { it.alongKm - step.alongKm < 0.8 }
                    ?.let { r.setNextStep(it.car(carContext)) }
                b.setNavigationInfo(r.build())
            }
        }
        if (s.mode == Mode.DRIVING) {
            val soc = s.arriveSoc ?: 0
            val e =
                TravelEstimate.Builder(
                        distance(s.remainKm * 1000),
                        ZonedDateTime.now().plusSeconds((s.remainMin * 60).toLong()),
                    )
                    .setRemainingTimeSeconds((s.remainMin * 60).toLong().coerceAtLeast(0))
            if (carContext.carAppApiLevel >= 5)
                e.setTripText(
                        CarText.create(
                            s.nextStop?.let {
                                "$soc% at ${it.charger.operator.ifBlank { "charger" }}"
                            } ?: "$soc% on arrival"
                        )
                    )
                    .setTripIcon(
                        carContext.icon(
                            if (s.nextStop != null) R.drawable.ic_ev_station else R.drawable.ic_flag
                        )
                    )
            b.setDestinationTravelEstimate(e.build())
        }
        return b.build()
    }
}

class PermissionScreen(c: CarContext, private val done: () -> Unit) : Screen(c) {
    override fun onGetTemplate(): Template =
        MessageTemplate.Builder(
                "Plug Pilot needs your location to navigate. Allow it on your phone while parked."
            )
            .setTitle("Location")
            .setHeaderAction(Action.APP_ICON)
            .addAction(
                Action.Builder()
                    .setTitle("Allow")
                    .setOnClickListener(
                        ParkedOnlyOnClickListener.create {
                            carContext.requestPermissions(
                                listOf(
                                    android.Manifest.permission.ACCESS_FINE_LOCATION,
                                    android.Manifest.permission.ACCESS_COARSE_LOCATION,
                                )
                            ) { ok, _ ->
                                if (ok.isNotEmpty()) {
                                    done()
                                    finish()
                                }
                            }
                        }
                    )
                    .build()
            )
            .build()
}

/** Android keeps the car's battery level private until the driver allows it. Asked once. */
class BatteryPermissionScreen(c: CarContext, private val done: () -> Unit) : Screen(c) {
    override fun onGetTemplate(): Template =
        MessageTemplate.Builder(
                "Let Plug Pilot read the battery level from your car, if your car shares it? Allow it on your phone while parked."
            )
            .setTitle("Car battery level")
            .setHeaderAction(Action.APP_ICON)
            .addAction(
                Action.Builder()
                    .setTitle("Allow")
                    .setOnClickListener(
                        ParkedOnlyOnClickListener.create {
                            carContext.requestPermissions(listOf(CarBattery.PERMISSION)) { _, _ ->
                                CarBattery.asked()
                                done()
                                finish()
                            }
                        }
                    )
                    .build()
            )
            .addAction(
                Action.Builder()
                    .setTitle("Not now")
                    .setOnClickListener {
                        CarBattery.asked()
                        finish()
                    }
                    .build()
            )
            .build()
}

class SearchScreen(c: CarContext) : Screen(c) {
    private var found: List<Place>? = null
    private var fail: String? = null
    private var job: Job? = null
    private var asked = ""

    /**
     * The car allows only a few redraws in a short time and holds back the rest, so this draws once
     * per answer and never for "loading".
     */
    private fun find(q: String, wait: Long) {
        val t = q.trim()
        if (t.length < 2) {
            job?.cancel()
            asked = ""
            if (found != null) {
                found = null
                invalidate()
            }
            return
        }
        if (t == asked && (found != null || wait > 0)) return
        job?.cancel()
        job = lifecycleScope.launch {
            delay(wait)
            asked = t
            found = null
            fail = null
            found =
                try {
                    Places.search(t, Nav.state.value.pos, Store.settings.value.tomtomKey)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    fail = e.friendly()
                    emptyList()
                }
            invalidate()
        }
    }

    override fun onGetTemplate(): Template {
        val b =
            SearchTemplate.Builder(
                    object : SearchTemplate.SearchCallback {
                        override fun onSearchTextChanged(t: String) = find(t, 900)

                        override fun onSearchSubmitted(t: String) = find(t, 0)
                    }
                )
                .setHeaderAction(Action.BACK)
                .setSearchHint("Place or postcode")
                .setShowKeyboardByDefault(false)
        val rows =
            found?.map { it to R.drawable.ic_location_on }
                ?: (listOfNotNull(
                    Store.home.value?.copy(name = "Home")?.to(R.drawable.ic_home),
                    Store.work.value?.copy(name = "Work")?.to(R.drawable.ic_work),
                ) +
                    Store.saved.value.map { it to R.drawable.ic_star } +
                    Store.recents.value.map { it to R.drawable.ic_history })
        val list =
            ItemList.Builder()
                .setNoItemsMessage(
                    fail
                        ?: if (found == null)
                            "Search for a place, or set Home and Work on your phone"
                        else "Nothing found"
                )
        rows.take(limit(carContext, ConstraintManager.CONTENT_LIMIT_TYPE_LIST, 12)).forEach { (p, i)
            ->
            list.addItem(
                Row.Builder()
                    .setTitle(p.name)
                    .apply {
                        val d =
                            listOfNotNull(
                                    Nav.state.value.pos?.let { miles(metres(it, p.pos)) },
                                    p.detail.ifEmpty { null },
                                )
                                .joinToString(" · ")
                        if (d.isNotEmpty()) addText(d)
                    }
                    .setImage(carContext.icon(i, CarColor.DEFAULT))
                    .setOnClickListener { Nav.preview(p) }
                    .build()
            )
        }
        return b.setItemList(list.build()).build()
    }
}

class PreviewScreen(c: CarContext, private val map: CarMap) : Screen(c) {
    init {
        lifecycleScope.launch {
            Nav.state
                .map { listOf(it.mode, it.options, it.chosen, it.confirming) }
                .distinctUntilChanged()
                .collectLatest {
                    if (Nav.state.value.mode == Mode.FREE) screenManager.popToRoot()
                    else {
                        invalidate()
                        // Cars hold back quick updates and can drop one, which leaves the last trip listed
                        delay(2_000)
                        invalidate()
                    }
                }
        }
        carContext.onBackPressedDispatcher.addCallback(
            this,
            object : androidx.activity.OnBackPressedCallback(true) {
                override fun handleOnBackPressed() {
                    Nav.stop()
                }
            },
        )
    }

    override fun onGetTemplate(): Template {
        val s = Nav.state.value
        val b =
            RoutePreviewNavigationTemplate.Builder()
                .setTitle(s.dest?.name ?: "Route")
                .setHeaderAction(Action.BACK)
        if (s.mode != Mode.PREVIEW || s.options.isEmpty()) return b.setLoading(true).build()
        val l =
            ItemList.Builder()
                .setSelectedIndex(s.chosen.coerceAtMost(minOf(2, s.options.lastIndex)))
                .setOnSelectedListener { Nav.choose(it) }
        s.options.take(3).forEach { o ->
            val t = SpannableString("  · ${(o.trip?.route ?: o.route).let { miles(it.km * 1000) }}")
            t.setSpan(
                DurationSpan.create((o.totalMin * 60).toLong()),
                0,
                1,
                Spanned.SPAN_INCLUSIVE_INCLUSIVE,
            )
            val end = o.trip?.plan?.arrivePercent ?: o.draft.arrivePercent
            l.addItem(
                Row.Builder()
                    .setTitle(t)
                    .addText(
                        (o.trip?.route ?: o.route).note.let { if (it.isEmpty()) "" else "$it · " } +
                            if (o.stops.isEmpty()) "No charging · arrive $end%"
                            else
                                "${o.stops.size} ${if (o.stops.size == 1) "stop" else "stops"}, ${o.stops.sumOf { it.minutes }} min: ${o.stops.joinToString(", ") { it.charger.operator.ifBlank { it.charger.name } }} · arrive $end%"
                    )
                    .build()
            )
        }
        return b.setItemList(l.build())
            .setNavigateAction(
                Action.Builder()
                    .setTitle(if (s.confirming) "Checking chargers" else "Start")
                    .setOnClickListener { if (!Nav.state.value.confirming) Nav.start() }
                    .build()
            )
            .build()
    }
}

class ChargersScreen(c: CarContext) : Screen(c) {
    override fun onGetTemplate(): Template {
        val s = Nav.state.value
        val p = s.pos
        val b =
            PlaceListNavigationTemplate.Builder()
                .setTitle(if (s.active) "Chargers ahead" else "Chargers nearby")
                .setHeaderAction(Action.BACK)
        val f = Store.settings.value
        val t = s.trip
        val n = limit(carContext, ConstraintManager.CONTENT_LIMIT_TYPE_PLACE_LIST, 8)
        val near: List<Pair<Charger, Double>> =
            if (p == null) emptyList()
            else if (t != null)
                Pois.along(t.route, f, offKm = 2.0)
                    .filter { it.alongKm > s.alongKm + 0.5 }
                    .sortedBy { it.alongKm }
                    .take(n)
                    .map { it.charger to (it.alongKm - s.alongKm) * 1000 }
            else Pois.nearest(p, f, n).map { it to metres(p, it.pos) }
        val l =
            ItemList.Builder()
                .setNoItemsMessage(if (p == null) "Waiting for GPS" else "No chargers found")
        near.forEach { (x, d) ->
            val text =
                SpannableString(
                    "  · ${x.kw.roundToInt()} kW · ${x.stalls} ${if (x.stalls == 1) "plug" else "plugs"}"
                )
            text.setSpan(DistanceSpan.create(distance(d)), 0, 1, Spanned.SPAN_INCLUSIVE_INCLUSIVE)
            l.addItem(
                Row.Builder()
                    .setTitle(x.operator.ifBlank { x.name })
                    .addText(text)
                    .addText(
                        if (x.operator.isBlank()) x.address.ifBlank { "Charging station" }
                        else x.name
                    )
                    .setBrowsable(true)
                    .setOnClickListener { screenManager.push(ChargerScreen(carContext, x)) }
                    .build()
            )
        }
        return b.setItemList(l.build()).build()
    }
}

/** One charger: plugs, what is free and the price, fetched again each time it opens. */
class ChargerScreen(c: CarContext, private val x: Charger) : Screen(c) {
    private var info = ChargerDetails.saved(x)
    private var busy = true
    private var failed = false

    init {
        lifecycleScope.launch {
            while (true) {
                try {
                    ChargerDetails.fresh(x)?.let { info = it }
                    failed = false
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    failed = true
                }
                busy = false
                invalidate()
                delay(180_000)
            }
        }
    }

    override fun onGetTemplate(): Template {
        val rows = limit(carContext, ConstraintManager.CONTENT_LIMIT_TYPE_PANE, 4)
        val s = Nav.state.value
        val p = Pane.Builder()
        val price =
            info.pence?.let { if (it == 0.0) "Free" else "%.0fp per kWh".format(it) }
                ?: info.ccs.firstOrNull { it.price.isNotEmpty() }?.price?.lines()?.first()
        val from = if (s.soc < 75) s.soc.roundToInt() else 20
        p.addRow(
            Row.Builder()
                .setTitle(price ?: if (busy) "Getting the price…" else "Price not published")
                .apply {
                    info.pence
                        ?.takeIf { it > 0 }
                        ?.let {
                            addText(
                                "About ${chargeCost(Store.settings.value.car, from, 80, it)} from $from% to 80%"
                            )
                        }
                }
                .build()
        )
        info.plugs.take(rows - 2).forEach { g ->
            val f = g.free
            p.addRow(
                Row.Builder()
                    .setTitle(g.type + if (g.kw > 0) " · ${g.kw.roundToInt()} kW" else "")
                    .addText(
                        when {
                            f == null ->
                                if (g.count > 0)
                                    "${g.count} ${if (g.count == 1) "plug" else "plugs"}"
                                else "Status not known"
                            f > 0 -> "$f of ${g.count} free"
                            g.broken == g.count -> "Out of order"
                            else -> "None free"
                        } + if (g.fits) "" else " · doesn't fit your car"
                    )
                    .build()
            )
        }
        p.addRow(
            Row.Builder()
                .setTitle(info.address.ifEmpty { x.address }.ifEmpty { x.name })
                .addText(
                    info.statusAt?.let { "Status checked ${ago(it)}" }
                        ?: if (busy) "Checking status…"
                        else if (failed) "No connection" else "No live status"
                )
                .build()
        )
        p.addAction(
            Action.Builder()
                .setTitle(if (s.active) "Add stop" else "Go here")
                .setFlags(Action.FLAG_PRIMARY)
                .setOnClickListener {
                    if (Nav.state.value.active) {
                        Nav.addStop(x)
                        screenManager.popToRoot()
                    } else {
                        screenManager.pop()
                        Nav.preview(Place(x.title, x.address, x.pos))
                    }
                }
                .build()
        )
        return PaneTemplate.Builder(p.build())
            .setTitle(x.title)
            .setHeaderAction(Action.BACK)
            .build()
    }
}

class ReportScreen(c: CarContext) : Screen(c) {
    override fun onGetTemplate(): Template {
        val l = ItemList.Builder()
        Kind.entries
            .take(limit(carContext, ConstraintManager.CONTENT_LIMIT_TYPE_GRID, 8))
            .forEach { k ->
                l.addItem(
                    GridItem.Builder()
                        .setTitle(k.label)
                        .setImage(
                            carContext.icon(k.icon, CarColor.createCustom(k.carColour, k.carColour))
                        )
                        .setOnClickListener {
                            Nav.report(k)
                            screenManager.popToRoot()
                        }
                        .build()
                )
            }
        return GridTemplate.Builder()
            .setTitle("What do you see?")
            .setHeaderAction(Action.BACK)
            .setSingleList(l.build())
            .build()
    }
}

/** Five percent steps: quick to match to the dashboard without typing. */
class BatteryScreen(c: CarContext) : Screen(c) {
    private var v = Nav.state.value.soc.roundToInt().coerceIn(1, 100)

    override fun onGetTemplate(): Template =
        PaneTemplate.Builder(
                Pane.Builder()
                    .addRow(
                        Row.Builder()
                            .setTitle("$v%")
                            .addText("Match this to the car's dashboard")
                            .build()
                    )
                    .addAction(
                        Action.Builder().setTitle("Less").setOnClickListener { move(-1) }.build()
                    )
                    .addAction(
                        Action.Builder().setTitle("More").setOnClickListener { move(1) }.build()
                    )
                    .build()
            )
            .setTitle("Battery now")
            .setHeaderAction(Action.BACK)
            .setActionStrip(
                ActionStrip.Builder()
                    .addAction(
                        Action.Builder().setTitle("Save").setOnClickListener { save() }.build()
                    )
                    .build()
            )
            .build()

    private fun move(d: Int) {
        v = (if (d > 0) (v / 5 + 1) * 5 else (v - 1) / 5 * 5).coerceIn(1, 100)
        invalidate()
    }

    private fun save() {
        if (Nav.state.value.mode == Mode.CHARGING) Nav.finishCharging(v)
        else Nav.setBattery(v.toDouble())
        screenManager.popToRoot()
    }
}
