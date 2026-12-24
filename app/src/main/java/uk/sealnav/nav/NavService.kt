package uk.sealnav.nav

import android.Manifest
import android.app.*
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import uk.sealnav.R
import uk.sealnav.ui.MainActivity

/** Keeps guidance and camera warnings going with the screen off or another app in front. */
class NavService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var held = false

    override fun onBind(i: Intent?): IBinder? = null

    override fun onStartCommand(i: Intent?, flags: Int, id: Int): Int {
        Nav.init(this)
        if (i?.action == STOP) {
            Nav.stop()
            finish()
            return START_NOT_STICKY
        }
        try {
            ServiceCompat.startForeground(
                this,
                1,
                note(Nav.state.value),
                ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION,
            )
        } catch (e: Exception) {
            stopSelf()
            return START_NOT_STICKY
        }
        if (!held) {
            held = true
            Gps.hold(this)
            scope.launch {
                Nav.state
                    .map {
                        Triple(it.mode, it.step to (it.stepM / 50).toInt(), it.remainMin.toInt())
                    }
                    .distinctUntilChanged()
                    .collect {
                        (getSystemService(NOTIFICATION_SERVICE) as NotificationManager).notify(
                            1,
                            note(Nav.state.value),
                        )
                    }
            }
        }
        return START_NOT_STICKY
    }

    private fun finish() {
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onDestroy() {
        if (held) Gps.release(this)
        scope.cancel()
        super.onDestroy()
    }

    private fun note(s: NavState): Notification {
        val open =
            PendingIntent.getActivity(
                this,
                0,
                Intent(this, MainActivity::class.java),
                PendingIntent.FLAG_IMMUTABLE,
            )
        val end =
            PendingIntent.getService(
                this,
                1,
                Intent(this, NavService::class.java).setAction(STOP),
                PendingIntent.FLAG_IMMUTABLE,
            )
        val title =
            when (s.mode) {
                Mode.CHARGING -> "Charging to ${s.nextStop?.leave ?: 80}%"
                Mode.ARRIVED -> "You've arrived"
                else -> s.step?.let { "${miles(s.stepM)} · ${it.text}" } ?: "Plug Pilot is running"
            }
        val text =
            if (s.mode == Mode.DRIVING)
                "${duration(s.remainMin)} · ${miles(s.remainKm * 1000)} to ${s.dest?.name}"
            else s.dest?.name ?: ""
        return NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_nav)
            .setContentTitle(title)
            .setContentText(text)
            .setContentIntent(open)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setCategory(NotificationCompat.CATEGORY_NAVIGATION)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .addAction(0, "End", end)
            .build()
    }

    companion object {
        private const val CHANNEL = "nav"
        private const val STOP = "stop"

        fun start(c: Context) {
            if (!Gps.allowed(c)) return
            (c.getSystemService(NOTIFICATION_SERVICE) as NotificationManager)
                .createNotificationChannel(
                    NotificationChannel(CHANNEL, "Navigation", NotificationManager.IMPORTANCE_LOW)
                )
            runCatching {
                ContextCompat.startForegroundService(c, Intent(c, NavService::class.java))
            }
        }

        fun stop(c: Context) {
            c.stopService(Intent(c, NavService::class.java))
        }
    }
}

/** One GPS feed, running while anything needs it: the phone screen, the car screen or a trip. */
object Gps : android.location.LocationListener {
    private val holders = HashSet<Any>()
    private var on = false
    private var app: Context? = null

    fun allowed(c: Context) =
        ContextCompat.checkSelfPermission(c, Manifest.permission.ACCESS_FINE_LOCATION) ==
            PackageManager.PERMISSION_GRANTED

    fun hold(who: Context) {
        holders.add(who)
        app = who.applicationContext
        start()
    }

    fun release(who: Any) {
        holders.remove(who)
        if (holders.isEmpty() && on) {
            on = false
            lm()?.removeUpdates(this)
        }
    }

    private fun lm() =
        app?.getSystemService(Context.LOCATION_SERVICE) as? android.location.LocationManager

    @android.annotation.SuppressLint("MissingPermission")
    private fun start() {
        val c = app ?: return
        val m = lm() ?: return
        if (on || !allowed(c)) return
        val fused =
            if (android.os.Build.VERSION.SDK_INT >= 31)
                android.location.LocationManager.FUSED_PROVIDER
            else ""
        val all = m.allProviders
        if (Nav.state.value.pos == null)
            all.mapNotNull { runCatching { m.getLastKnownLocation(it) }.getOrNull() }
                .filter { System.currentTimeMillis() - it.time < 30 * 60_000 }
                .maxByOrNull { it.time }
                ?.let {
                    it.speed = 0f
                    Nav.onLocation(it)
                }
        val use =
            when {
                fused in all -> fused
                "gps" in all -> "gps"
                else -> all.firstOrNull { it != "passive" } ?: return
            }
        if (android.os.Build.VERSION.SDK_INT >= 31)
            m.requestLocationUpdates(
                use,
                android.location.LocationRequest.Builder(1000L)
                    .setQuality(android.location.LocationRequest.QUALITY_HIGH_ACCURACY)
                    .build(),
                c.mainExecutor,
                this,
            )
        else m.requestLocationUpdates(use, 1000L, 0f, this)
        on = true
    }

    override fun onLocationChanged(l: android.location.Location) = Nav.onLocation(l)

    override fun onProviderEnabled(p: String) {}

    override fun onProviderDisabled(p: String) {
        Nav.notice("Turn location on to navigate")
    }

    @Deprecated("Needed on Android 10")
    override fun onStatusChanged(p: String?, s: Int, e: android.os.Bundle?) {}
}
