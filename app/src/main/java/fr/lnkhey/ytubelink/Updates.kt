package fr.lnkhey.ytubelink

import android.content.Context
import android.os.Build
import android.os.SystemClock
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.io.IOException

/**
 * New versions: the app doesn't come from the Play Store, so it asks GitHub
 * for the latest release (tag "v0.1.<versionCode>") and offers to download it.
 */
object Updates {
    private const val TAG = "YTL.Updates"
    private const val API = "https://api.github.com/repos/anthogoz/YTubeLink/releases/latest"
    /** Only links of the project's releases can be opened from the interface. */
    const val RELEASES = "https://github.com/anthogoz/YTubeLink/releases/"

    class Release(val version: String, val code: Long, val url: String)

    /** Newer version than the installed one, or null. */
    @Volatile var available: Release? = null
        private set
    @Volatile private var lastCheck = 0L

    fun installedCode(ctx: Context): Long = try {
        val info = ctx.packageManager.getPackageInfo(ctx.packageName, 0)
        if (Build.VERSION.SDK_INT >= 28) info.longVersionCode else @Suppress("DEPRECATION") info.versionCode.toLong()
    } catch (e: Exception) {
        0L
    }

    fun installedName(ctx: Context): String = try {
        ctx.packageManager.getPackageInfo(ctx.packageName, 0).versionName ?: ""
    } catch (e: Exception) {
        ""
    }

    /** Automatic check (setting on, at most every 6 hours). */
    fun autoCheck(http: OkHttpClient, ctx: Context) {
        if (!Settings.updates) return
        if (lastCheck != 0L && SystemClock.elapsedRealtime() - lastCheck < 6 * 3600_000L) return
        try {
            check(http, ctx)
        } catch (e: Exception) {
            Journal.log(TAG, "check: ${e.message}")
        }
    }

    /** Asks GitHub. Returns the newer release, or null if the app is up to date. */
    fun check(http: OkHttpClient, ctx: Context): Release? {
        lastCheck = SystemClock.elapsedRealtime()
        val req = Request.Builder()
            .url(API)
            .header("Accept", "application/vnd.github+json")
            .header("User-Agent", "YTubeLink")
            .build()
        val o = http.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) throw IOException("HTTP ${resp.code}")
            JSONObject(resp.body?.string() ?: "{}")
        }
        val release = parse(o)
        val newer = release?.takeIf { it.code > installedCode(ctx) }
        if (newer != null && available?.code != newer.code) Journal.log(TAG, "version ${newer.version} available")
        available = newer
        return newer
    }

    /** Reads a GitHub release: version from the tag, link to the .apk (or to the page). */
    fun parse(o: JSONObject): Release? {
        val version = o.optString("tag_name").removePrefix("v")
        val code = version.substringAfterLast('.').toLongOrNull() ?: return null
        var url = o.optString("html_url")
        val assets = o.optJSONArray("assets")
        if (assets != null) {
            for (i in 0 until assets.length()) {
                val a = assets.optJSONObject(i) ?: continue
                if (a.optString("name").endsWith(".apk")) url = a.optString("browser_download_url")
            }
        }
        if (!url.startsWith(RELEASES)) return null
        return Release(version, code, url)
    }
}
