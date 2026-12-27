package uk.sealnav.data

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import org.json.JSONObject
import uk.sealnav.BuildConfig

/** A newer version, and where to download it. */
data class Update(val version: String, val apk: String)

/**
 * Looks for a newer version when the driver asks. Copies installed by Google Play are updated only by
 * Google Play (its rules forbid anything else), so they never ask GitHub.
 */
object Updates {
    private const val REPO = "CopperArch/PlugPilot-SatNav"
    private const val PLAY = "com.android.vending"

    fun fromPlay(c: Context): Boolean =
        runCatching { c.packageManager.getInstallSourceInfo(c.packageName).installingPackageName }
            .getOrNull() == PLAY

    /** The newer version, or null when this one is the latest. */
    suspend fun check(): Update? {
        val r = JSONObject(Net.get("https://api.github.com/repos/$REPO/releases/latest"))
        val version = r.getString("tag_name").removePrefix("v")
        if (!newer(version, BuildConfig.VERSION_NAME)) return null
        val files = r.getJSONArray("assets")
        val apk =
            (0 until files.length())
                .map { files.getJSONObject(it).getString("browser_download_url") }
                .firstOrNull {
                    it.startsWith("https://github.com/$REPO/releases/download/") && it.endsWith(".apk")
                } ?: return null
        return Update(version, apk)
    }

    fun newer(a: String, b: String): Boolean {
        fun parts(v: String) = v.split('.').map { p -> p.takeWhile(Char::isDigit).toIntOrNull() ?: 0 }
        val x = parts(a)
        val y = parts(b)
        for (i in 0 until maxOf(x.size, y.size)) {
            val d = x.getOrElse(i) { 0 } - y.getOrElse(i) { 0 }
            if (d != 0) return d > 0
        }
        return false
    }

    /** False when the phone has nothing that can open the page. */
    fun open(c: Context, url: String): Boolean =
        try {
            c.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
            true
        } catch (_: ActivityNotFoundException) {
            false
        }

    fun openPlay(c: Context): Boolean =
        open(c, "market://details?id=${c.packageName}") ||
            open(c, "https://play.google.com/store/apps/details?id=${c.packageName}")
}
