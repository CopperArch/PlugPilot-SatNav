package uk.sealnav

import android.app.Application
import org.maplibre.android.MapLibre
import uk.sealnav.nav.Nav

class PlugPilotApp : Application() {
    override fun onCreate() {
        super.onCreate()
        Nav.init(this)
    }

    companion object {
        private var ready = false

        /** Loads the native map library the first time a map is needed. */
        fun maps(c: android.content.Context) {
            if (ready) return
            ready = true
            MapLibre.getInstance(c.applicationContext)
            org.maplibre.android.offline.OfflineManager.getInstance(c.applicationContext)
                .setMaximumAmbientCacheSize(300L * 1024 * 1024, null)
        }
    }
}
