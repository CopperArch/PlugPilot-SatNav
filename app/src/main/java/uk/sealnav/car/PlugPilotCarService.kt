package uk.sealnav.car

import android.content.Intent
import android.content.res.Configuration
import androidx.car.app.*
import androidx.car.app.hardware.CarHardwareManager
import androidx.car.app.hardware.common.CarValue
import androidx.car.app.hardware.common.OnCarDataAvailableListener
import androidx.car.app.hardware.info.EnergyLevel
import androidx.car.app.navigation.NavigationManager
import androidx.car.app.navigation.NavigationManagerCallback
import androidx.car.app.validation.HostValidator
import androidx.core.content.ContextCompat
import androidx.lifecycle.*
import java.time.ZonedDateTime
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import uk.sealnav.BuildConfig
import uk.sealnav.data.*
import uk.sealnav.nav.*
import uk.sealnav.ui.parseGeo

class PlugPilotCarService : CarAppService() {
    override fun createHostValidator(): HostValidator =
        if (BuildConfig.DEBUG) HostValidator.ALLOW_ALL_HOSTS_VALIDATOR
        else
            HostValidator.Builder(applicationContext)
                .addAllowedHosts(androidx.car.app.R.array.hosts_allowlist_sample)
                .build()

    override fun onCreateSession(info: SessionInfo): Session = DriveSession()
}

class DriveSession : Session(), DefaultLifecycleObserver {
    lateinit var map: CarMap
        private set

    private var manager: NavigationManager? = null
    private var guiding = false
    private var readBattery = false

    override fun onCreateScreen(i: Intent): Screen {
        Nav.init(carContext)
        map = CarMap(carContext, lifecycle)
        lifecycle.addObserver(this)
        val home = DriveScreen(carContext, map)
        open(i)
        if (Gps.allowed(carContext)) return home
        carContext.getCarService(ScreenManager::class.java).push(home)
        return PermissionScreen(carContext) { Gps.hold(carContext) }
    }

    override fun onNewIntent(i: Intent) = open(i)

    override fun onCarConfigurationChanged(c: Configuration) = map.theme(carContext.isDarkMode)

    override fun onStart(owner: LifecycleOwner) {
        if (Gps.allowed(carContext)) Gps.hold(carContext)
        battery()
    }

    override fun onDestroy(owner: LifecycleOwner) {
        CarBattery.live.value = false
        val s = Nav.state.value
        // Unplugged with no trip running: this is where the car is
        if (s.mode == Mode.FREE && s.gpsOk && s.mph < 5) Nav.park()
        Gps.release(carContext)
        if (guiding) runCatching { manager?.navigationEnded() }
        runCatching { manager?.clearNavigationManagerCallback() }
    }

    override fun onCreate(owner: LifecycleOwner) {
        val m = carContext.getCarService(NavigationManager::class.java)
        manager = m
        m.setNavigationManagerCallback(
            ContextCompat.getMainExecutor(carContext),
            object : NavigationManagerCallback {
                override fun onStopNavigation() {
                    guiding = false
                    Nav.stop()
                }

                override fun onAutoDriveEnabled() {
                    Nav.state.value.trip?.let { Nav.simulate(it) }
                }
            },
        )
        owner.lifecycleScope.launch {
            Nav.state
                .map { it.active to Triple(it.step, (it.stepM / 20).toInt(), it.remainMin.toInt()) }
                .distinctUntilChanged()
                .collect { (active, _) ->
                    runCatching {
                        if (active && !guiding) {
                            m.navigationStarted()
                            guiding = true
                        } else if (!active && guiding) {
                            m.navigationEnded()
                            guiding = false
                        }
                        if (guiding) trip(Nav.state.value)?.let { m.updateTrip(it) }
                    }
                }
        }
        // Voice or phone may start a trip while the car shows another screen
        owner.lifecycleScope.launch {
            Nav.state
                .map { it.mode }
                .distinctUntilChanged()
                .collect { mode ->
                    val s = carContext.getCarService(ScreenManager::class.java)
                    when (mode) {
                        Mode.PREVIEW,
                        Mode.PLANNING ->
                            if (s.top !is PreviewScreen && s.stackSize > 0)
                                s.push(PreviewScreen(carContext, map))
                        else ->
                            if (s.stackSize > 1 && s.top !is PermissionScreen && mode != Mode.FREE)
                                s.popToRoot()
                    }
                }
        }
    }

    /** "Navigate to..." and other requests from the car's voice assistant, or a link. */
    private fun open(i: Intent) {
        val u = i.data?.toString() ?: return
        Spoken.of(u)?.let {
            Nav.spoken(it)
            return
        }
        if ("intent=add_a_stop" in u && Nav.state.value.active) {
            Nav.notice("Plug Pilot can't add a stop by voice yet")
            return
        }
        val (at, text) = parseGeo(u)
        lifecycleScope.launch {
            if (Nav.state.value.pos == null) Nav.notice("Waiting for GPS")
            var n = 0
            while (Nav.state.value.pos == null && n++ < 60) delay(500)
            if (at != null)
                Nav.preview(if (text.isNullOrBlank()) Places.nameOf(at) else Place(text, "", at))
            else if (text != null)
                try {
                    val p =
                        Places.search(text, Nav.state.value.pos, Store.settings.value.tomtomKey)
                            .firstOrNull()
                    if (p != null) Nav.preview(p) else Nav.notice("Couldn't find $text")
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Nav.notice(e.friendly())
                }
        }
    }

    /** Uses the car's own battery reading when the head unit shares it. */
    private fun battery() {
        if (readBattery || carContext.carAppApiLevel < 3) return
        if (!CarBattery.allowed(carContext)) {
            if (Gps.allowed(carContext) && CarBattery.shouldAsk() && Nav.state.value.mode == Mode.FREE)
                carContext
                    .getCarService(ScreenManager::class.java)
                    .takeIf { it.stackSize > 0 && it.top !is BatteryPermissionScreen }
                    ?.push(BatteryPermissionScreen(carContext) { battery() })
            return
        }
        readBattery = true
        runCatching {
            var last = -1f
            val l =
                OnCarDataAvailableListener<EnergyLevel> { e ->
                    val b = e.batteryPercent
                    val v = b.value
                    if (
                        b.status == CarValue.STATUS_SUCCESS &&
                            v != null &&
                            v in 1f..100f &&
                            kotlin.math.abs(v - last) >= 1f
                    ) {
                        last = v
                        CarBattery.live.value = true
                        if (
                            Nav.state.value.mode == Mode.FREE ||
                                Nav.state.value.mode == Mode.DRIVING
                        )
                            Nav.setBattery(v.toDouble(), fromCar = true)
                    }
                }
            carContext
                .getCarService(CarHardwareManager::class.java)
                .carInfo
                .addEnergyLevelListener(ContextCompat.getMainExecutor(carContext), l)
        }
    }

    private fun trip(s: NavState): androidx.car.app.navigation.model.Trip? {
        val b = androidx.car.app.navigation.model.Trip.Builder()
        val step = s.step
        if (s.rerouting || step == null) return b.setLoading(true).build()
        b.addStep(step.car(carContext), estimate(s.stepM, s.remainMin - 0.0, 0.0))
        b.addDestination(
            androidx.car.app.navigation.model.Destination.Builder()
                .setName(s.dest?.name ?: "Destination")
                .build(),
            estimate(s.remainKm * 1000, s.remainMin, s.remainMin),
        )
        return b.build()
    }

    private fun estimate(m: Double, arriveMin: Double, leftMin: Double) =
        androidx.car.app.navigation.model.TravelEstimate.Builder(
                distance(m),
                ZonedDateTime.now().plusSeconds((arriveMin * 60).toLong()),
            )
            .setRemainingTimeSeconds((leftMin * 60).toLong())
            .build()
}
