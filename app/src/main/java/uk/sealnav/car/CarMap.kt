package uk.sealnav.car

import android.app.Presentation
import android.graphics.Color
import android.graphics.Rect
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import androidx.car.app.*
import androidx.lifecycle.*
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import org.maplibre.android.camera.CameraPosition
import org.maplibre.android.geometry.LatLng
import org.maplibre.android.maps.MapLibreMapOptions
import org.maplibre.android.maps.MapView
import uk.sealnav.core.Units
import uk.sealnav.PlugPilotApp
import uk.sealnav.core.Pt
import uk.sealnav.data.Reports
import uk.sealnav.data.Store
import uk.sealnav.map.*
import uk.sealnav.nav.*

/** Runs a real map view on a virtual display whose picture is the car's screen. */
class CarMap(private val car: CarContext, private val life: Lifecycle) :
    SurfaceCallback, DefaultLifecycleObserver {
    private var display: VirtualDisplay? = null
    private var show: Presentation? = null
    private var view: MapView? = null
    private var layer: MapLayer? = null
    private var job: Job? = null
    private var width = 0
    private var height = 0
    private var area: Rect? = null
    private lateinit var speed: TextView
    private lateinit var limit: TextView
    private lateinit var alert: TextView
    private lateinit var badgeRow: LinearLayout
    private var scale = 1f

    init {
        life.addObserver(this)
    }

    override fun onCreate(owner: LifecycleOwner) {
        car.getCarService(AppManager::class.java).setSurfaceCallback(this)
    }

    override fun onSurfaceAvailable(c: SurfaceContainer) {
        val s = c.surface ?: return
        if (c.width <= 0 || c.height <= 0) return
        close()
        width = c.width
        height = c.height
        val dpi = c.dpi.coerceAtLeast(120)
        scale = dpi / 160f
        val d =
            car.getSystemService(DisplayManager::class.java)
                .createVirtualDisplay(
                    "Plug Pilot",
                    width,
                    height,
                    dpi,
                    s,
                    DisplayManager.VIRTUAL_DISPLAY_FLAG_OWN_CONTENT_ONLY,
                ) ?: return
        display = d
        PlugPilotApp.maps(car)
        val p = Presentation(car, d.display)
        show = p
        val ctx = p.context
        val at = Nav.state.value.pos ?: Pt(53.0, -1.8)
        val v =
            MapView(
                ctx,
                MapLibreMapOptions.createFromAttributes(ctx)
                    .textureMode(true)
                    .camera(
                        CameraPosition.Builder().target(LatLng(at.lat, at.lon)).zoom(14.0).build()
                    ),
            )
        view = v
        val root = FrameLayout(ctx)
        root.addView(v)
        overlay(ctx, root)
        p.setContentView(root)
        v.onCreate(null)
        v.onStart()
        v.onResume()
        p.show()
        v.getMapAsync { m ->
            if (view !== v) return@getMapAsync
            val l = MapLayer(ctx, m, true)
            layer = l
            theme(car.isDarkMode)
            pad()
            job =
                life.coroutineScope.launch {
                    combine(Nav.state, Reports.all, Store.settings) { a, _, _ -> a }
                        .collect {
                            l.draw(it)
                            badges(it)
                        }
                }
        }
    }

    override fun onSurfaceDestroyed(c: SurfaceContainer) = close()

    override fun onDestroy(owner: LifecycleOwner) = close()

    private fun close() {
        job?.cancel()
        layer = null
        view?.let {
            runCatching {
                it.onPause()
                it.onStop()
                it.onDestroy()
            }
        }
        view = null
        runCatching { show?.dismiss() }
        show = null
        display?.release()
        display = null
    }

    override fun onVisibleAreaChanged(r: Rect) {
        if (area == null) {
            area = r
            pad()
        }
    }

    override fun onStableAreaChanged(r: Rect) {
        if (r.width() > 0 && r.height() > 0) {
            area = r
            pad()
        }
    }

    override fun onScroll(dx: Float, dy: Float) {
        layer?.scroll(dx, dy)
    }

    override fun onFling(vx: Float, vy: Float) {}

    override fun onScale(x: Float, y: Float, f: Float) {
        layer?.zoom(kotlin.math.ln(f.toDouble()) / kotlin.math.ln(2.0))
    }

    fun theme(dark: Boolean) {
        layer?.theme(
            when (Store.settings.value.theme) {
                1 -> false
                2 -> true
                else -> dark
            }
        )
    }

    fun zoom(d: Double) {
        layer?.zoom(d)
    }

    fun recentre() {
        layer?.recentre()
    }

    private fun pad() {
        val a = area ?: return
        if (width == 0) return
        layer?.padding(
            a.left.coerceIn(0, width),
            a.top.coerceIn(0, height),
            (width - a.right).coerceIn(0, width),
            (height - a.bottom).coerceIn(0, height),
        )
        if (::badgeRow.isInitialized)
            (badgeRow.layoutParams as FrameLayout.LayoutParams).let {
                it.leftMargin = a.left + px(10)
                it.bottomMargin = height - a.bottom + px(10)
                badgeRow.layoutParams = it
            }
    }

    private fun px(dp: Int) = (dp * scale).toInt()

    private fun round(fill: Int, stroke: Int = 0, w: Int = 0) =
        GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(fill)
            if (w > 0) setStroke(w, stroke)
        }

    /** Speed, limit and warnings, which the car's own templates have no place for. */
    private fun overlay(ctx: android.content.Context, root: FrameLayout) {
        fun text(size: Float) =
            TextView(ctx).apply {
                textSize = size
                gravity = Gravity.CENTER
                typeface = Typeface.create("sans-serif", Typeface.BOLD)
                visibility = View.GONE
                includeFontPadding = false
            }
        speed = text(24f)
        limit =
            text(20f).apply {
                setTextColor(Color.BLACK)
                background = round(Color.WHITE, 0xFFD5202B.toInt(), px(6))
            }
        alert =
            text(17f).apply {
                setTextColor(Color.WHITE)
                setPadding(px(16), px(12), px(16), px(12))
            }
        badgeRow =
            LinearLayout(ctx).apply {
                gravity = Gravity.CENTER_VERTICAL
                addView(speed, LinearLayout.LayoutParams(px(60), px(60)))
                addView(
                    limit,
                    LinearLayout.LayoutParams(px(52), px(52)).apply { leftMargin = px(6) },
                )
                addView(alert, LinearLayout.LayoutParams(-2, -2).apply { leftMargin = px(8) })
            }
        root.addView(
            badgeRow,
            FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM or Gravity.START).apply {
                leftMargin = px(10)
                bottomMargin = px(10)
            },
        )
    }

    private fun badges(s: NavState) {
        val on = s.active || s.mph > 5
        val over = s.limitMph > 0 && s.mph > s.limitMph + 2
        speed.visibility = if (on) View.VISIBLE else View.GONE
        speed.text = "${Units.speed(s.mph)}"
        speed.setTextColor(Color.WHITE)
        speed.background = round(if (over) 0xFFE5484D.toInt() else 0xF018212D.toInt())
        limit.visibility = if (on && s.limitMph > 0) View.VISIBLE else View.GONE
        limit.text = "${Units.limit(s.limitMph)}"
        val a = s.alert
        alert.visibility = if (a != null) View.VISIBLE else View.GONE
        if (a != null) {
            alert.text = a.title + (if (a.mph > 0) " ${Units.limit(a.mph)}" else "") + "  " + miles(a.metres)
            alert.background =
                GradientDrawable().apply {
                    cornerRadius = px(16).toFloat()
                    setColor(a.kind?.colour ?: 0xFFE5484D.toInt())
                }
        }
    }
}
