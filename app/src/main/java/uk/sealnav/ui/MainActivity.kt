package uk.sealnav.ui

import android.Manifest
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.*
import androidx.activity.compose.*
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.*
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import uk.sealnav.BuildConfig
import uk.sealnav.core.Pt
import uk.sealnav.data.*
import uk.sealnav.map.isNight
import uk.sealnav.nav.*

class MainActivity : ComponentActivity() {
    private val allowed = mutableStateOf(false)
    private val query = mutableStateOf<String?>(null)
    private val ask =
        registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
            allowed.value = Gps.allowed(this)
            if (allowed.value) Gps.hold(this)
        }

    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        enableEdgeToEdge()
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        Nav.init(this)
        allowed.value = Gps.allowed(this)
        if (!allowed.value) request()
        if (b == null) open(intent)
        setContent {
            val s by Store.settings.collectAsStateWithLifecycle()
            val sys = isSystemInDarkTheme()
            var sun by remember { mutableStateOf(isNight(Nav.state.value.pos)) }
            LaunchedEffect(Unit) {
                while (true) {
                    delay(60_000)
                    sun = isNight(Nav.state.value.pos)
                }
            }
            val night =
                when (s.theme) {
                    1 -> false
                    2 -> true
                    else -> sys || sun
                }
            LaunchedEffect(night) {
                val t = android.graphics.Color.TRANSPARENT
                val st = if (night) SystemBarStyle.dark(t) else SystemBarStyle.light(t, t)
                enableEdgeToEdge(st, st)
            }
            PlugPilotTheme(night) {
                Root(night, allowed.value, query.value, { query.value = null }, ::request)
            }
        }
    }

    private fun request() =
        ask.launch(
            buildList {
                add(Manifest.permission.ACCESS_FINE_LOCATION)
                add(Manifest.permission.ACCESS_COARSE_LOCATION)
                if (Build.VERSION.SDK_INT >= 33) add(Manifest.permission.POST_NOTIFICATIONS)
            }
                .toTypedArray()
        )

    override fun onStart() {
        super.onStart()
        allowed.value = Gps.allowed(this)
        if (allowed.value) Gps.hold(this)
    }

    override fun onStop() {
        Gps.release(this)
        super.onStop()
    }

    override fun onNewIntent(i: Intent) {
        super.onNewIntent(i)
        setIntent(i)
        open(i)
    }

    /** geo: and google.navigation: links from other apps. */
    private fun open(i: Intent?) {
        if (BuildConfig.DEBUG && i?.hasExtra("rate") == true)
            Nav.rate =
                i.getDoubleExtra("rate", 1.0).let { r ->
                    i.getStringExtra("rate")?.toDoubleOrNull() ?: r
                }
        val u = i?.data?.toString() ?: return
        Spoken.of(u)?.let {
            Nav.spoken(it)
            return
        }
        val (at, text) = parseGeo(u)
        lifecycleScope.launch {
            if (at == null) {
                query.value = text
                return@launch
            }
            var n = 0
            while (Nav.state.value.pos == null && n++ < 60) delay(500)
            Nav.preview(if (text.isNullOrBlank()) Places.nameOf(at) else Place(text, "", at))
        }
    }
}

/** Reads geo:lat,lon?q=... and google.navigation:q=... : a point if there is one, and any text. */
fun parseGeo(uri: String): Pair<Pt?, String?> {
    val body = java.net.URLDecoder.decode(uri.substringAfter(':').trimStart('/'), "UTF-8")
    val q = Regex("(?:^|[?&])q=([^&]*)").find(body)?.groupValues?.get(1)?.trim()
    fun pt(s: String?) =
        s?.let { Regex("^\\s*(-?\\d+(?:\\.\\d+)?)\\s*,\\s*(-?\\d+(?:\\.\\d+)?)").find(it) }
            ?.let { Pt(it.groupValues[1].toDouble(), it.groupValues[2].toDouble()) }
            ?.takeIf { it.lat != 0.0 || it.lon != 0.0 }
    val label = q?.let { Regex("\\(([^)]*)\\)\\s*$").find(it)?.groupValues?.get(1) }
    pt(q)?.let {
        return it to label
    }
    if (!q.isNullOrBlank()) return null to q
    return pt(body) to null
}
