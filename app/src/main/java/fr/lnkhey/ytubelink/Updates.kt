package fr.lnkhey.ytubelink

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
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

    /** Installation: -1 nothing, 0 to 100 downloading (%), 101 waiting for Android. */
    @Volatile var progress = -1
        private set
    /** Last installation error, for the interface (shown once). */
    @Volatile var error = ""
        private set
    @Volatile var errorId = 0
        private set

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

    /**
     * Downloads the new version and hands it to Android's installer, which asks
     * the user to confirm (the result arrives in [InstallReceiver]). Android
     * checks that it is signed with the same key as the installed app.
     */
    fun install(ctx: Context, http: OkHttpClient) {
        val release = available ?: return
        if (progress in 0..100) return // already downloading (101: confirmation left open, start again)
        progress = 0
        Thread({
            val installer = ctx.packageManager.packageInstaller
            var id = -1
            try {
                Journal.log(TAG, "downloading ${release.version}")
                val req = Request.Builder().url(release.url).header("User-Agent", "YTubeLink").build()
                val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL)
                params.setAppPackageName(ctx.packageName)
                id = installer.createSession(params)
                installer.openSession(id).use { session ->
                    http.newCall(req).execute().use { resp ->
                        if (!resp.isSuccessful) throw IOException("HTTP ${resp.code}")
                        val body = resp.body ?: throw IOException("empty")
                        val total = body.contentLength()
                        session.openWrite("ytubelink.apk", 0, total).use { out ->
                            body.byteStream().use { input ->
                                val buf = ByteArray(64 * 1024)
                                var done = 0L
                                while (true) {
                                    val n = input.read(buf)
                                    if (n < 0) break
                                    out.write(buf, 0, n)
                                    done += n
                                    if (total > 0) progress = (done * 100 / total).toInt().coerceIn(0, 100)
                                }
                            }
                            session.fsync(out)
                        }
                    }
                    val flags = PendingIntent.FLAG_UPDATE_CURRENT or
                        (if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0)
                    val result = PendingIntent.getBroadcast(ctx, id, Intent(ctx, InstallReceiver::class.java), flags)
                    progress = 101
                    session.commit(result.intentSender)
                }
            } catch (e: Exception) {
                if (id >= 0) {
                    try {
                        installer.abandonSession(id)
                    } catch (ignored: Exception) {
                        // already closed
                    }
                }
                failed(I18n.t("update_failed", e.message ?: e.javaClass.simpleName))
            }
        }, "update-install").start()
    }

    /** The installation stopped (error, or cancelled by the user). */
    fun failed(message: String) {
        Journal.log(TAG, "install: $message")
        progress = -1
        error = message
        errorId++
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
