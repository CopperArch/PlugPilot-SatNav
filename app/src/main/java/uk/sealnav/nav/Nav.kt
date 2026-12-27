package uk.sealnav.nav

import android.content.Context
import android.location.Location
import kotlin.math.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import uk.sealnav.core.*
import uk.sealnav.data.*

enum class Mode {
    FREE,
    PLANNING,
    PREVIEW,
    DRIVING,
    CHARGING,
    ARRIVED,
}

/** A warning on screen. [mph] is the camera's limit, 0 if unknown. */
data class Alert(
    val key: String,
    val title: String,
    val metres: Double,
    val kind: Kind?,
    val mph: Int,
    val report: Report?,
)

/** Everything the phone and the car screens draw. */
data class NavState(
    val mode: Mode = Mode.FREE,
    val pos: Pt? = null,
    val heading: Double? = null,
    val mph: Int = 0,
    val gpsOk: Boolean = false,
    val dest: Place? = null,
    val options: List<Option> = emptyList(),
    val chosen: Int = 0,
    val confirming: Boolean = false,
    val trip: Trip? = null,
    val alongKm: Double = 0.0,
    val snapped: Pt? = null,
    val step: Step? = null,
    val stepM: Double = 0.0,
    val then: Step? = null,
    val remainKm: Double = 0.0,
    val remainMin: Double = 0.0,
    val soc: Double = 80.0,
    val stopIndex: Int = 0,
    val limitMph: Int = 0,
    val alert: Alert? = null,
    val ask: Report? = null,
    val rerouting: Boolean = false,
    val error: String? = null,
    val notice: String? = null,
    val chargeStarted: Long = 0,
    /** Where the car is now, as a two-letter code; empty until known. */
    val country: String = "",
    val metric: Boolean = false,
) {
    val active
        get() = mode == Mode.DRIVING || mode == Mode.CHARGING

    val nextStop
        get() = trip?.plan?.stops?.getOrNull(stopIndex)

    val toStopKm
        get() = if (nextStop == null) null else trip!!.route.legEnds[stopIndex] - alongKm

    /** Battery on reaching the next charger, or the destination. */
    val arriveSoc: Int?
        get() = trip?.let { t ->
            floor(
                    soc -
                        t.energy.between(
                            alongKm,
                            t.route.legEnds[stopIndex.coerceAtMost(t.route.legEnds.lastIndex)],
                        ) / t.car.usableKwh * 100
                )
                .toInt()
        }
}

/**
 * The one navigation session, shared by the phone screen and Android Auto. State only changes on
 * the main thread; slow work runs in coroutines that report back here.
 */
object Nav {
    val state = MutableStateFlow(NavState())
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private lateinit var app: Context
    private var voice: Voice? = null
    private val guide = Guide()
    private var planJob: Job? = null
    private var rerouteJob: Job? = null
    private var trafficJob: Job? = null
    private var limitJob: Job? = null
    private var limits = listOf<Limit>()
    private var limitsTo = 0.0
    private var offCount = 0
    private var lastFix: Location? = null
    private var lastTraffic = 0L
    private var lastReports = 0L
    private var lastRetry = 0L
    private var saidDelay = 0
    private var warnedLow = false
    private val warned = HashMap<String, Long>()
    private val asked = HashSet<String>()
    private var overSince = 0L
    private var saidOver = 0L
    private var saidEase = false
    private val advised = HashSet<String>()
    private var chargeJob: Job? = null
    private var borderAt: Pt? = null
    private var nextCountry = ""
    private val track = ArrayDeque<Pt>()
    private var limitAt: Pt? = null
    private var limitTime = 0L
    private var anchorKm = 0.0
    private var anchorSoc = 80.0
    private var freeKwh = 0.0
    private var leftCharger = 0
    var simulated = false
        private set

    private var simJob: Job? = null

    private inline fun set(f: (NavState) -> NavState) {
        state.value = f(state.value)
    }

    private val now
        get() = System.currentTimeMillis()

    fun init(c: Context) {
        if (::app.isInitialized) return
        app = c.applicationContext
        Store.init(app)
        Reports.init()
        set { it.copy(soc = Store.settings.value.battery.toDouble()) }
        anchorSoc = state.value.soc
        units()
        scope.launch(Dispatchers.IO) { Pois.load(app) }
    }

    fun say(text: String, urgent: Boolean = false) {
        if (Store.settings.value.voice) (voice ?: Voice(app).also { voice = it }).say(text, urgent)
    }

    /** Directions, which "alerts only" silences. */
    private fun direct(text: String) {
        if (!Store.settings.value.alertsOnly) say(text)
    }

    fun notice(text: String?) = set { it.copy(notice = text) }

    fun clearError() = set { it.copy(error = null) }

    // ---- Planning ----

    fun preview(dest: Place) {
        val st = state.value
        val from = st.pos
        if (from == null) {
            set { it.copy(error = "Waiting for GPS. Try again in a moment.") }
            return
        }
        planJob?.cancel()
        stopGuidance()
        set {
            it.copy(
                mode = Mode.PLANNING,
                dest = dest,
                options = emptyList(),
                chosen = 0,
                trip = null,
                error = null,
            )
        }
        planJob = scope.launch {
            try {
                withContext(Dispatchers.IO) { Pois.load(app) }
                val o =
                    TripPlanner.options(
                        from,
                        movingHeading(),
                        dest,
                        state.value.soc,
                        Store.settings.value,
                    )
                set { it.copy(mode = Mode.PREVIEW, options = o, chosen = 0, confirming = false) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                set { it.copy(mode = Mode.FREE, dest = null, error = e.friendly()) }
            }
        }
    }

    fun choose(i: Int) {
        val st = state.value
        val o = st.options.getOrNull(i) ?: return
        val dest = st.dest ?: return
        val from = st.pos ?: return
        set { it.copy(chosen = i) }
        if (o.trip != null) {
            planJob?.cancel()
            set { it.copy(confirming = false) }
            return
        }
        planJob?.cancel()
        set { it.copy(confirming = true) }
        planJob = scope.launch {
            try {
                val c =
                    TripPlanner.confirm(
                        from,
                        movingHeading(),
                        dest,
                        st.soc,
                        Store.settings.value,
                        o,
                    )
                set { s ->
                    s.copy(options = s.options.map { if (it === o) c else it }, confirming = false)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                set { it.copy(chosen = 0, confirming = false, error = e.friendly()) }
            }
        }
    }

    fun start(simulate: Boolean = false) {
        val st = state.value
        val t = st.options.getOrNull(st.chosen)?.trip ?: return
        Store.visited(t.dest)
        Store.park(null)
        advised.clear()
        saidEase = false
        begin(t)
        NavService.start(app)
        direct(
            "Starting route to ${t.dest.name}." +
                (t.plan.stops.firstOrNull()?.let {
                    " First charge at ${it.charger.operator.ifBlank { it.charger.name }}."
                } ?: "")
        )
        if (simulate) simulate(t)
    }

    private fun begin(t: Trip) {
        guide.reset()
        offCount = 0
        anchorKm = 0.0
        anchorSoc = t.startSoc
        limits = emptyList()
        limitsTo = 0.0
        limitJob?.cancel()
        lastTraffic = now
        saidDelay = t.route.delayMin
        warnedLow = false
        leftCharger = 0
        set {
            it.copy(
                mode = Mode.DRIVING,
                trip = t,
                dest = t.dest,
                options = emptyList(),
                stopIndex = 0,
                alongKm = 0.0,
                soc = t.startSoc,
                snapped = t.route.points[0],
                step = null,
                then = null,
                rerouting = false,
                limitMph = 0,
                error = null,
                remainKm = t.route.km,
                remainMin = t.totalMin,
            )
        }
        progress(0.0, 0.0)
        loadLimits(0.0)
    }

    fun stop() {
        planJob?.cancel()
        stopGuidance()
        stopSim()
        voice?.hush()
        Store.update { it.copy(battery = state.value.soc.roundToInt().coerceIn(1, 100)) }
        set {
            NavState(
                pos = it.pos,
                heading = it.heading,
                mph = it.mph,
                gpsOk = it.gpsOk,
                soc = it.soc,
                country = it.country,
                metric = it.metric,
            )
        }
        freeKwh = 0.0
        anchorSoc = state.value.soc
        NavService.stop(app)
    }

    private fun stopGuidance() {
        rerouteJob?.cancel()
        trafficJob?.cancel()
        limitJob?.cancel()
        guide.reset()
    }

    // ---- Battery ----

    /**
     * The real figure from the dashboard or the car. Learns this driver's consumption, then
     * re-checks the plan.
     */
    fun setBattery(pct: Double, fromCar: Boolean = false) {
        val st = state.value
        val v = pct.coerceIn(1.0, 100.0)
        val t = st.trip
        if (t != null && st.mode == Mode.DRIVING) {
            val guess = t.energy.between(anchorKm, st.alongKm) / t.car.usableKwh * 100
            val real = anchorSoc - v
            if (guess > 6 && real > 3)
                Store.update {
                    it.copy(
                        factor =
                            (it.factor * (0.5 + 0.5 * (real / guess).coerceIn(0.7, 1.5))).coerceIn(
                                0.7,
                                1.6,
                            )
                    )
                }
        }
        anchorKm = st.alongKm
        anchorSoc = v
        freeKwh = 0.0
        Store.update { it.copy(battery = v.roundToInt(), batterySet = true) }
        set { it.copy(soc = v) }
        if (
            t != null &&
                st.mode == Mode.DRIVING &&
                (abs(v - st.soc) >= 3 ||
                    (state.value.arriveSoc ?: 100) < Store.settings.value.reserve)
        )
            replan(if (fromCar) null else "Updating your charging plan")
        else if (st.mode == Mode.PREVIEW || st.mode == Mode.PLANNING) st.dest?.let { preview(it) }
    }

    /** Leaving a charger with this much battery. */
    fun finishCharging(pct: Int) {
        val st = state.value
        val t = st.trip ?: return
        if (st.mode != Mode.CHARGING) return
        leftCharger = st.stopIndex + 1
        anchorKm = t.route.legEnds[st.stopIndex]
        anchorSoc = pct.toDouble()
        Store.update { it.copy(battery = pct, batterySet = true) }
        set { it.copy(mode = Mode.DRIVING, stopIndex = it.stopIndex + 1, soc = pct.toDouble()) }
        guide.reset()
        progress(max(st.alongKm, anchorKm), 0.0)
        val need = state.value.arriveSoc ?: 100
        val s = Store.settings.value
        if (need < min(s.reserve, 8) || abs(pct - (st.nextStop?.leave ?: pct)) >= 8)
            replan("Updating your charging plan")
        resumeSim()
    }

    fun skipStop() {
        val st = state.value
        val t = st.trip ?: return
        val next = st.nextStop ?: return
        rerouteWith(
            t.plan.stops.drop(st.stopIndex + 1),
            "Skipping ${next.charger.operator.ifBlank { next.charger.name }}",
            avoid = next.charger,
        )
    }

    /** Drive to this charger next, then carry on with the trip. */
    fun addStop(c: Charger) {
        val st = state.value
        val t = st.trip
        if (t == null) {
            preview(Place(c.title, c.address, c.pos))
            return
        }
        val rest = t.plan.stops.drop(st.stopIndex).filter { it.charger.id != c.id }
        rerouteWith(listOf(Stop(c, 0, 0, 0)) + rest, "Adding ${c.operator.ifBlank { c.name }}")
    }

    // ---- Driving ----

    fun onLocation(l: Location) {
        if (simulated && l.provider != "sim") return
        val old = lastFix
        // Ignore wild jumps from a poor fix when a better one is moments old
        if (old != null && l.accuracy > 80 && old.accuracy < 30 && l.time - old.time < 8000) return
        lastFix = l
        val p = Pt(l.latitude, l.longitude)
        val mps = if (l.hasSpeed()) l.speed.toDouble() else 0.0
        val head = if (l.hasBearing() && mps > 1.5) l.bearing.toDouble() else state.value.heading
        val moved = old?.let { metres(Pt(it.latitude, it.longitude), p) } ?: 0.0
        set {
            it.copy(
                pos = p,
                heading = head,
                mph = (mps * 2.23694).roundToInt(),
                gpsOk = l.accuracy < 60,
            )
        }
        val st = state.value
        when (st.mode) {
            Mode.DRIVING -> drive(st, p, head, mps, l.accuracy.toDouble())
            Mode.CHARGING -> {
                // Driving away means charging finished, even if the button was never pressed
                val c = st.nextStop?.charger
                if (c != null && metres(p, c.pos) > 350 && mps > 4)
                    finishCharging(expectedSoc(st).roundToInt())
            }
            else ->
                if (old != null && moved in 1.0..400.0 && mps > 1.5) {
                    val s = Store.settings.value
                    freeKwh += s.car.kwhPerKm(mps * 3.6, 10.0) * s.factor * moved / 1000
                    set {
                        it.copy(
                            soc = (anchorSoc - freeKwh / s.car.usableKwh * 100).coerceAtLeast(1.0)
                        )
                    }
                }
        }
        border(p)
        if (st.mode == Mode.FREE) freeLimit(p, mps)
        alerts(p, head, mps)
        if (now - lastReports > 60_000) {
            lastReports = now
            scope.launch { Reports.refresh(p) }
            scope.launch {
                runCatching { Closures.refresh() }
                    .onFailure { if (it is CancellationException) throw it }
                checkClosures()
            }
        }
    }

    /** Battery now while plugged in, from the time spent and the car's charging curve. */
    fun expectedSoc(st: NavState): Double {
        val c = st.nextStop ?: return st.soc
        val t = st.trip ?: return st.soc
        var left = (now - st.chargeStarted) / 60000.0 - 1.5
        var soc = st.soc
        while (left > 0 && soc < 100) {
            val m = t.car.usableKwh / 100 / t.car.chargeKw(soc, c.charger.kw, t.cond.tempC) * 60
            if (m > left) return soc + left / m
            left -= m
            soc += 1
        }
        return min(soc, 100.0)
    }

    private fun drive(st: NavState, p: Pt, head: Double?, mps: Double, acc: Double) {
        val t = st.trip ?: return
        val r = t.route
        val snapHead = if (mps > 3) head else null
        // Look near where we were first, so a route that crosses itself never jumps ahead
        var sn = r.snap(p, st.alongKm - 0.15, st.alongKm + 1.5 + mps * 0.05, snapHead)
        val limit = 38 + min(acc, 45.0)
        if (sn.offM > limit)
            r.snap(p, st.alongKm - 0.5, st.alongKm + 25, snapHead).let { if (it.offM < 25) sn = it }
        val wrongWay =
            mps > 5 && head != null && sn.offM > 12 && angleBetween(head, sn.bearing) > 110
        if (sn.offM > limit || wrongWay) {
            offCount++
            if (
                offCount >= 3 && mps > 1.5 && rerouteJob?.isActive != true && now - lastRetry > 6000
            ) {
                lastRetry = now
                replan(null)
            }
            set { it.copy(snapped = null) }
            // Keep the battery honest while off the line
            return
        }
        offCount = 0
        progress(sn.alongKm, mps)
        if (state.value.mode != Mode.DRIVING) return
        if (
            Store.settings.value.tomtomKey.isNotBlank() &&
                now - lastTraffic > 240_000 &&
                rerouteJob?.isActive != true
        )
            refreshTraffic()
        if (limitsTo < r.km && sn.alongKm > limitsTo - 20 && limitJob?.isActive != true)
            loadLimits(limitsTo)
        val low = state.value.arriveSoc ?: 100
        if (!warnedLow && low < 4 && state.value.trip === t) {
            warnedLow = true
            say("Battery is lower than planned. Checking for a closer charger.")
            replan(null)
        }
    }

    private fun progress(alongKm: Double, mps: Double) {
        val st = state.value
        val t = st.trip ?: return
        val r = t.route
        val i = r.stepAt(alongKm)
        val next = min(i + 1, r.steps.lastIndex).coerceAtLeast(0)
        val s = r.steps.getOrNull(next)
        val toM = max(0.0, ((s?.alongKm ?: r.km) - alongKm) * 1000)
        val left = t.plan.stops.drop(st.stopIndex)
        val soc =
            (anchorSoc - t.energy.between(anchorKm, alongKm) / t.car.usableKwh * 100).coerceAtLeast(
                0.0
            )
        set {
            it.copy(
                alongKm = alongKm,
                snapped = r.pointAt(alongKm),
                step = s,
                stepM = toM,
                then = r.steps.getOrNull(next + 1),
                remainKm = r.km - alongKm,
                remainMin =
                    r.minutes - r.minutesAt(alongKm) +
                        left.sumOf { it.minutes + Planner.STOP_OVERHEAD },
                soc = soc,
                limitMph = limits.firstOrNull { it.endKm > alongKm }?.mph ?: 0,
            )
        }
        val end = r.legEnds[st.stopIndex.coerceAtMost(r.legEnds.lastIndex)]
        val toEnd = (end - alongKm) * 1000
        val stop = st.nextStop
        if (stop != null) {
            val by = metres(st.pos ?: r.pointAt(alongKm), stop.charger.pos)
            if ((toEnd < 60 || by < 60) && mps < 3 && alongKm > 0.05) {
                set { it.copy(mode = Mode.CHARGING, chargeStarted = now, alert = null) }
                watchCharge()
                say(
                    "You've reached your charger. Charge to ${stop.leave} percent, about ${stop.minutes} minutes."
                )
                return
            }
            if (toEnd < -250 || (toEnd <= 0 && by > 400)) {
                rerouteWith(
                    t.plan.stops.drop(st.stopIndex + 1),
                    "Charging stop passed",
                    avoid = stop.charger,
                )
                return
            }
        } else if (toEnd < 35) {
            say("You have arrived at ${t.dest.name}.")
            if (!simulated) park()
            limitJob?.cancel()
            stopSim()
            Store.update { it.copy(battery = soc.roundToInt().coerceIn(1, 100)) }
            set { it.copy(mode = Mode.ARRIVED, alert = null, limitMph = 0) }
            anchorSoc = soc
            freeKwh = 0.0
            return
        }
        if (s != null) guide.prompt(r, next, toM, mps)?.let { direct(it) }
        advise(state.value, mps)
    }

    /** Remembers where the car is, so the driver can find it again. */
    fun park() {
        val p = state.value.pos ?: return
        val time = java.time.LocalTime.now().format(java.time.format.DateTimeFormatter.ofPattern("HH:mm"))
        Store.park(Place("Parked car", "Left at $time", p))
    }

    /** Says once when there is enough charge to carry on. */
    private fun watchCharge() {
        chargeJob?.cancel()
        chargeJob = scope.launch {
            while (state.value.mode == Mode.CHARGING) {
                val st = state.value
                val leave = st.nextStop?.leave ?: return@launch
                if (expectedSoc(st) >= leave) {
                    say("You should now have $leave percent, enough to continue.")
                    notice("Charged enough to continue. Check the car shows $leave%.")
                    return@launch
                }
                delay(15_000)
            }
        }
    }

    private fun speedCheck(st: NavState) {
        if (!Store.settings.value.speedAlerts) return
        if (!Advice.speeding(st.mph, st.limitMph)) overSince = 0
        else if (overSince == 0L) overSince = now
        else if (now - overSince > 3000 && now - saidOver > 60_000) {
            saidOver = now
            say("Check your speed. The limit is ${Units.limit(st.limitMph)}.", true)
        }
    }

    /** Miles or kilometres, from the setting and the country the car is in. */
    fun units() {
        val s = Store.settings.value
        val here = country(state.value.country.ifEmpty { s.home })
        Units.signsMetric = here.metric
        Units.metric = if (s.units == 0) here.metric else s.units == 2
        if (state.value.metric != Units.metric) set { it.copy(metric = Units.metric) }
    }

    /** Notices a border crossing. Two checks must agree, because chargers near one can be either side's. */
    private fun border(p: Pt) {
        if (borderAt?.let { metres(it, p) < 1500 } == true) return
        // Not known until the charger list has loaded, so ask again on the next fix
        val code = Pois.countryAt(p) ?: return
        borderAt = p
        val was = state.value.country
        if (code == was) {
            nextCountry = ""
            return
        }
        if (was.isNotEmpty() && nextCountry != code) {
            nextCountry = code
            return
        }
        nextCountry = ""
        set { it.copy(country = code) }
        units()
        if (was.isEmpty()) return
        val s = Store.settings.value
        val now = country(code)
        val text = StringBuilder("You're now in ${if (code == "GB" || code == "NL") "the " else ""}${now.name}.")
        if (now.left != country(was).left) {
            text.append(" Drive on the ${if (now.left) "left" else "right"}.")
            // The driver sits by the kerb when the wheel is on the side they drive on
            if (now.left == s.leftHand)
                text.append(" Your steering wheel is on the kerb side, so take extra care when overtaking.")
        }
        if (now.metric != country(was).metric)
            text.append(" Speed limits are in ${if (now.metric) "kilometres" else "miles"} an hour.")
        if (code in NO_CAMERA_WARNINGS) text.append(" Camera and police warnings are off here because of local law.")
        say(text.toString())
        notice(text.toString())
    }

    /** The limit on this road when no route is running. */
    private fun freeLimit(p: Pt, mps: Double) {
        if (!Store.settings.value.freeLimit) {
            if (state.value.limitMph != 0) set { it.copy(limitMph = 0) }
            return
        }
        if (track.lastOrNull()?.let { metres(it, p) >= 25 } != false) track.addLast(p)
        while (track.size > 6) track.removeFirst()
        if (state.value.limitMph > 0) speedCheck(state.value)
        val far = limitAt?.let { metres(it, p) } ?: Double.MAX_VALUE
        if (mps < 4 || track.size < 3 || far < 250 || now - limitTime < 12_000 || limitJob?.isActive == true)
            return
        limitAt = p
        limitTime = now
        val pts = track.toList()
        limitJob = scope.launch {
            val v = runCatching { Routing.limitHere(pts) }.getOrDefault(0)
            if (state.value.mode == Mode.FREE) set { it.copy(limitMph = v) }
        }
    }

    /** Speed, bends, preheating and easing off: each said once where it applies. */
    private fun advise(st: NavState, mps: Double) {
        val t = st.trip ?: return
        val s = Store.settings.value
        val r = t.route
        speedCheck(st)
        if (s.speedAlerts) {
            Advice.limitDrop(limits, st.alongKm, mps)?.let {
                if (advised.add("limit${(it.atKm * 100).roundToInt()}${it.mph}"))
                    say("${Units.limit(it.mph)} limit ahead")
            }
        }
        if (s.bendAlerts)
            Advice.sharpBend(r, st.alongKm, mps)?.let { k ->
                val p = r.pointAt(k)
                // The same bend is found again at each fix, a few metres along
                if (now - (warned["bend"] ?: 0) > 12_000 && advised.add("bend%.3f,%.3f".format(p.lat, p.lon)))
                    say("Sharp bend ahead")
                warned["bend"] = now
            }
        val stop = st.nextStop
        val end = r.legEnds[st.stopIndex.coerceAtMost(r.legEnds.lastIndex)]
        val minutes = r.minutesAt(end) - r.minutesAt(st.alongKm)
        if (
            stop != null &&
                t.cond.known &&
                t.cond.tempC < 12 &&
                minutes in 10.0..25.0 &&
                advised.add("heat${stop.charger.id}")
        )
            say(
                "Charging in about ${minutes.roundToInt()} minutes. If your car can preheat its battery, start it now for faster charging."
            )
        val low = st.arriveSoc ?: return
        if (!saidEase && low in 4 until s.reserve && end - st.alongKm > 8) {
            val need = (s.reserve - low) / 100.0 * t.car.usableKwh
            Advice.easeOffTo(t, s.factor, st.alongKm, end, need)?.let {
                saidEase = true
                say("Battery is running lower than planned. Keep to ${Units.advice(it)} ${Units.spoken} to arrive with ${s.reserve} percent.")
                notice("Keep to ${Units.advice(it)} ${Units.label} to arrive with ${s.reserve}%")
            }
        }
    }

    // ---- Voice requests from the car's assistant ----

    fun spoken(x: Spoken) {
        val st = state.value
        fun reply(t: String) {
            notice(t)
            say(t)
        }
        fun prefer(t: String, f: (Settings) -> Settings) {
            Store.update(f)
            if (st.mode == Mode.PREVIEW) st.dest?.let { preview(it) }
            reply(if (st.active) "$t from your next route" else t)
        }
        val report = x.report
        when {
            report != null -> report(report)
            x.act == "mute" -> {
                voice?.hush()
                Store.update { it.copy(voice = false) }
                notice("Voice off")
            }
            x.act == "unmute" -> {
                Store.update { it.copy(voice = true) }
                reply("Voice on")
            }
            x.act == "avoid_tolls" -> prefer("Avoiding tolls") { it.copy(avoidTolls = true) }
            x.act == "allow_tolls" -> prefer("Allowing tolls") { it.copy(avoidTolls = false) }
            x.act == "avoid_highways" -> prefer("Avoiding motorways") { it.copy(avoidMotorways = true) }
            x.act == "allow_highways" -> prefer("Allowing motorways") { it.copy(avoidMotorways = false) }
            x.act == "avoid_ferries" -> prefer("Avoiding ferries") { it.copy(avoidFerries = true) }
            x.act == "allow_ferries" -> prefer("Allowing ferries") { it.copy(avoidFerries = false) }
            !st.active && x.act in ABOUT_TRIP -> reply("No trip is running")
            x.act == "exit_navigation" -> {
                stop()
                notice("Trip ended")
            }
            x.act == "eta" || x.act == "time_to_destination" ->
                reply("${duration(st.remainMin).replace(" h", " hours")} to go")
            x.act == "distance_to_destination" -> reply("${Guide.spoken(st.remainKm * 1000)} to go")
            x.act == "query_destination" -> reply("Going to ${st.dest?.name}")
            x.act == "query_next_turn" || x.act == "distance_to_next_turn" ->
                reply(st.step?.let { "In ${Guide.spoken(st.stepM)}, ${it.text}" } ?: "Carry straight on")
            else -> reply("Plug Pilot can't do that by voice yet")
        }
    }

    private val ABOUT_TRIP =
        setOf(
            "exit_navigation",
            "eta",
            "time_to_destination",
            "distance_to_destination",
            "query_destination",
            "query_next_turn",
            "distance_to_next_turn",
        )

    private fun loadLimits(from: Double) {
        val r = state.value.trip?.route ?: return
        limitJob = scope.launch {
            val got = runCatching { Routing.limits(r, from, from + 100) }.getOrNull()
            if (state.value.trip?.route !== r) return@launch
            if (got != null) {
                limits = limits + got
                limitsTo = from + 100
            } else {
                delay(60_000)
            }
        }
    }

    // ---- Changing course ----

    private fun movingHeading() = state.value.let { if (it.mph > 6) it.heading else null }

    /**
     * New route from here, keeping the charging stops if the battery still allows, otherwise
     * finding new ones.
     */
    private fun replan(why: String?) {
        val st = state.value
        rerouteWith(st.trip?.plan?.stops?.drop(st.stopIndex) ?: return, why)
    }

    private fun rerouteWith(stops: List<Stop>, why: String?, avoid: Charger? = null) {
        val st = state.value
        val t = st.trip ?: return
        val from = st.pos ?: return
        rerouteJob?.cancel()
        trafficJob?.cancel()
        set { it.copy(rerouting = true) }
        if (why != null) say(why)
        rerouteJob = scope.launch {
            try {
                val s = Store.settings.value
                val soc = state.value.soc
                val added = stops.firstOrNull()?.leave == 0
                val kept =
                    TripPlanner.withStops(from, movingHeading(), t.dest, soc, s, stops, t.cond)
                val best =
                    if (
                        kept != null &&
                            (stops.isNotEmpty() || kept.plan.arrivePercent >= s.arriveMin)
                    )
                        kept
                    else if (added) {
                        set { it.copy(rerouting = false, error = "That charger is out of reach.") }
                        return@launch
                    } else TripPlanner.options(from, movingHeading(), t.dest, soc, s, 0)[0].trip!!
                if (avoid != null && best.plan.stops.firstOrNull()?.charger?.id == avoid.id)
                    say("That charger is still needed to reach the next one.")
                begin(best)
                lastRetry = now
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                lastRetry = now + 8000
                set {
                    it.copy(
                        rerouting = false,
                        error =
                            if (e is PlanError) e.friendly()
                            else "Couldn't update the route. Still trying.",
                    )
                }
            }
        }
    }

    /**
     * A road closed since setting off: go round it if there is a way, and say so once if there
     * isn't.
     */
    private suspend fun checkClosures() {
        val st = state.value
        val t = st.trip ?: return
        if (
            st.mode != Mode.DRIVING ||
                st.rerouting ||
                t.route.shut ||
                Store.settings.value.tomtomKey.isNotBlank()
        )
            return
        val b =
            withContext(Dispatchers.Default) {
                    Closures.blocking(t.route, fromKm = st.alongKm + 0.5)
                }
                .firstOrNull() ?: return
        if (state.value.trip !== t || state.value.mode != Mode.DRIVING) return
        replan("${b.closure.label} is closed ahead. Finding a way round.")
    }

    private fun refreshTraffic() {
        val st = state.value
        val t = st.trip ?: return
        val from = st.pos ?: return
        lastTraffic = now
        trafficJob = scope.launch {
            try {
                val stops = t.plan.stops.drop(st.stopIndex)
                val fresh =
                    TripPlanner.withStops(
                        from,
                        movingHeading(),
                        t.dest,
                        state.value.soc,
                        Store.settings.value,
                        stops,
                        t.cond,
                    ) ?: return@launch
                if (
                    state.value.trip !== t ||
                        state.value.mode != Mode.DRIVING ||
                        !fresh.route.liveTraffic
                )
                    return@launch
                val said = saidDelay
                val delay = fresh.route.delayMin
                begin(fresh)
                saidDelay = said
                // Compared with the last figure spoken, so a delay that creeps up is still
                // announced
                if (delay >= said + 5) {
                    saidDelay = delay
                    say("Traffic is building. The delay is now $delay minutes.")
                } else if (delay < said - 5) saidDelay = delay
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                /* next refresh in a few minutes */
            }
        }
    }

    // ---- Alerts ----

    private fun alerts(p: Pt, head: Double?, mps: Double) {
        val st = state.value
        val s = Store.settings.value
        val t = st.trip.takeIf { st.mode == Mode.DRIVING && st.snapped != null }
        val reach = max(350.0, min(1100.0, mps * 22))
        /** Metres to it along our road, or null if it isn't ahead of us. */
        fun ahead(x: Pt, slackM: Double): Double? {
            val d = metres(p, x)
            if (d > reach * 1.3) return null
            if (t != null) {
                val sn = t.route.snap(x, st.alongKm - 0.05, st.alongKm + reach * 1.3 / 1000)
                return if (sn.offM < slackM && sn.alongKm >= st.alongKm - 0.02)
                    max(0.0, (sn.alongKm - st.alongKm) * 1000).takeIf { it <= reach }
                else null
            }
            if (head == null || mps < 3) return null
            val side = d * sin(Math.toRadians(angleBetween(head, bearing(p, x))))
            val a = angleBetween(head, bearing(p, x))
            return if (d <= reach && a < 60 && side < slackM + d * 0.12) d else null
        }
        val found = ArrayList<Alert>()
        val banned = st.country in NO_CAMERA_WARNINGS
        if (s.cameraAlerts && !banned)
            Pois.cameraGrid.near(p, reach * 1.3).forEach { c ->
                ahead(c.pos, 28.0)?.let {
                    found.add(Alert("c${c.pos}", "Speed camera", it, null, c.mph, null))
                }
            }
        if (s.reportAlerts)
            Reports.near(p, reach * 1.3)
                .filter { !banned || it.kind != Kind.VAN && it.kind != Kind.POLICE }
                .filter { !(it.mine && now - (it.until - it.kind.minutes * 60_000L) < 120_000) }
                .forEach { r ->
                    if (
                        r.heading == null ||
                            head == null ||
                            angleBetween(r.heading.toDouble(), head) < 100
                    )
                        ahead(r.pos, 60.0)?.let {
                            found.add(Alert("r${r.id}", r.kind.label, it, r.kind, 0, r))
                        }
                }
        val a = found.minByOrNull { it.metres }
        val old = st.alert
        // Just passed someone's report: ask whether it's still there
        if (
            old?.report != null &&
                a?.key != old.key &&
                old.metres < 150 &&
                !old.report.mine &&
                asked.add(old.report.id)
        ) {
            val r = old.report
            set { it.copy(ask = r) }
            scope.launch {
                delay(12_000)
                set { if (it.ask?.id == r.id) it.copy(ask = null) else it }
            }
        }
        if (a != old) set { it.copy(alert = a) }
        if (a != null && now - (warned[a.key] ?: 0) > 300_000) {
            val limit = if (a.mph > 0) ", ${Units.limit(a.mph)} ${Units.spoken}" else ""
            val fast = a.kind == null && a.mph > 0 && mps * 2.23694 > a.mph + 2
            voice(a.kind?.spoken ?: "Speed camera ahead$limit", fast)
            warned[a.key] = now
        }
    }

    private fun voice(text: String, chime: Boolean) = say(text, chime)

    fun report(k: Kind) {
        val st = state.value
        val p =
            st.pos
                ?: run {
                    set { it.copy(error = "Waiting for GPS.") }
                    return
                }
        scope.launch {
            val shared = Reports.add(k, p, st.heading?.roundToInt()?.rem(360))
            set {
                it.copy(
                    notice =
                        if (shared) "${k.label} reported. Thanks!"
                        else "${k.label} saved on this phone"
                )
            }
        }
    }

    fun answer(r: Report, there: Boolean) {
        set { it.copy(ask = null) }
        scope.launch { Reports.vote(r, there) }
    }

    // ---- Demo drive ----

    /**
     * Drives the route by itself at road speed times [speedUp], for a look round or for testing.
     */
    fun simulate(t: Trip, speedUp: Double = rate) {
        simJob?.cancel()
        simulated = true
        rate = speedUp
        simJob = scope.launch {
            var trip = t
            var km = 0.0
            var v = 0.0
            val dt = 1.0
            while (isActive) {
                delay(1000)
                val st = state.value
                val cur = st.trip ?: break
                if (cur !== trip) {
                    trip = cur
                    km = st.alongKm
                }
                if (st.mode == Mode.CHARGING) {
                    v = 0.0
                    feed(st.nextStop?.charger?.pos ?: continue, st.heading ?: 0.0, 0.0)
                    continue
                }
                if (st.mode != Mode.DRIVING) break
                val r = trip.route
                val endKm = r.legEnds[st.stopIndex.coerceAtMost(r.legEnds.lastIndex)]
                val want = r.speedAt(km) / 3.6 * rate
                val brake = sqrt(2 * 2.5 * rate * max(0.0, (endKm - km) * 1000))
                v = min(min(v + 2.5 * dt * rate, want), brake)
                km = min(endKm, km + v * dt / 1000)
                if (endKm - km < 0.006) {
                    km = endKm
                    v = 0.0
                }
                feed(r.pointAt(km), r.bearingAt(km), v)
            }
            simulated = false
        }
    }

    var rate = 1.0

    private fun resumeSim() {
        if (simulated && simJob?.isActive != true) state.value.trip?.let { simulate(it, rate) }
    }

    private fun stopSim() {
        simJob?.cancel()
        simJob = null
        simulated = false
    }

    private fun feed(p: Pt, brg: Double, mps: Double) =
        onLocation(
            Location("sim").apply {
                latitude = p.lat
                longitude = p.lon
                bearing = brg.toFloat()
                speed = mps.toFloat()
                accuracy = 5f
                time = now
                elapsedRealtimeNanos = android.os.SystemClock.elapsedRealtimeNanos()
            }
        )
}
