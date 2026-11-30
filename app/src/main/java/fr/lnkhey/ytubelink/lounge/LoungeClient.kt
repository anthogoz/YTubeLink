package fr.lnkhey.ytubelink.lounge

import fr.lnkhey.ytubelink.I18n
import fr.lnkhey.ytubelink.Journal
import okhttp3.Call
import okhttp3.FormBody
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.io.BufferedReader
import java.io.IOException
import java.io.Reader
import java.net.SocketTimeoutException
import java.util.concurrent.Executors
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/** A paired TV (a "screen" in YouTube's Lounge API). */
class Tv(
    val screenId: String,
    var name: String,
    var loungeToken: String,
    var expiration: Long,
    var dialUrl: String? = null,
    var renamed: Boolean = false, // name chosen in the app: kept if the TV is paired again
) {
    fun toJson(): JSONObject = JSONObject()
        .put("screenId", screenId)
        .put("name", name)
        .put("token", loungeToken)
        .put("exp", expiration)
        .put("dial", dialUrl ?: "")
        .put("renamed", renamed)

    companion object {
        fun fromJson(o: JSONObject): Tv? {
            val id = o.optString("screenId")
            if (id.isEmpty()) return null
            return Tv(
                id,
                o.optString("name").ifEmpty { "TV" },
                o.optString("token"),
                o.optLong("exp", 0L),
                o.optString("dial").ifEmpty { null },
                o.optBoolean("renamed", false),
            )
        }
    }
}

class PairingException(message: String) : Exception(message)

private class AuthException : Exception("token refused")

private const val UA =
    "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"

private fun Request.Builder.yt(): Request.Builder =
    header("User-Agent", UA).header("Origin", "https://www.youtube.com")

/**
 * Client for YouTube's "Lounge" API: the protocol behind "Link with TV code".
 * Both the TV and this app go through YouTube's servers; we open a session
 * (bind), listen to events with long polling, and send commands.
 *
 * The loop reconnects on its own (expired session, network loss, outdated
 * token) with a growing delay.
 */
class LoungeClient(
    private val http: OkHttpClient,
    private val pollHttp: OkHttpClient,
    private val deviceId: String,
    private val deviceName: String,
    private val listener: Listener,
) {
    interface Listener {
        fun onLoungeEvent(name: String, data: JSONObject?)
        fun onConnectionChanged(connected: Boolean)
        fun onTokenRefreshed(tv: Tv)
    }

    companion object {
        private const val TAG = "YTL.Lounge"
        const val BASE = "https://www.youtube.com/api/lounge"

        /** Pairs a TV with the code shown in the TV's YouTube app. */
        fun pairWithCode(http: OkHttpClient, code: String): Tv {
            val digits = code.filter { it.isDigit() }
            if (digits.length < 6) throw PairingException(I18n.t("pair_code_invalid"))
            val req = Request.Builder()
                .url("$BASE/pairing/get_screen")
                .yt()
                .post(FormBody.Builder().add("pairing_code", digits).build())
                .build()
            return http.newCall(req).execute().use { resp ->
                val text = resp.body?.string() ?: ""
                if (!resp.isSuccessful) {
                    throw PairingException(
                        if (resp.code == 404) I18n.t("pair_code_unknown")
                        else I18n.t("pair_failed") + " (HTTP ${resp.code})"
                    )
                }
                val screen = try {
                    JSONObject(text).optJSONObject("screen")
                } catch (e: JSONException) {
                    null
                } ?: throw PairingException(I18n.t("youtube_unexpected_answer"))
                val id = screen.optString("screenId")
                val token = screen.optString("loungeToken")
                if (id.isEmpty() || token.isEmpty()) throw PairingException(I18n.t("youtube_incomplete_answer"))
                Tv(id, screen.optString("name").ifEmpty { "TV" }, token, normExpiration(screen.optLong("expiration", 0L)))
            }
        }

        /** Creates a TV from its screenId (found by the Wi-Fi discovery). */
        fun tvFromScreenId(http: OkHttpClient, screenId: String, name: String): Tv {
            val tv = Tv(screenId, name.ifEmpty { "TV" }, "", 0L)
            refreshToken(http, tv)
            return tv
        }

        /** Renews the session token of an already paired TV. */
        fun refreshToken(http: OkHttpClient, tv: Tv) {
            val req = Request.Builder()
                .url("$BASE/pairing/get_lounge_token_batch")
                .yt()
                .post(FormBody.Builder().add("screen_ids", tv.screenId).build())
                .build()
            http.newCall(req).execute().use { resp ->
                val text = resp.body?.string() ?: ""
                if (!resp.isSuccessful) throw IOException("token renewal: HTTP ${resp.code}")
                val screen = JSONObject(text).optJSONArray("screens")?.optJSONObject(0)
                    ?: throw IOException("token renewal: unknown TV")
                val token = screen.optString("loungeToken")
                if (token.isEmpty()) throw IOException("token renewal: empty token")
                tv.loungeToken = token
                tv.expiration = normExpiration(screen.optLong("expiration", 0L))
            }
        }

        private fun normExpiration(value: Long): Long {
            val now = System.currentTimeMillis()
            return if (value > now) value else now + 3L * 24 * 3600 * 1000
        }
    }

    @Volatile private var tv: Tv? = null
    @Volatile private var running = false
    private val generation = AtomicInteger(0)

    @Volatile private var sid: String? = null
    @Volatile private var gsessionId: String? = null
    @Volatile private var lastEventId = 0
    private val rid = AtomicInteger(1)
    private val offset = AtomicInteger(0)

    private val commands = Executors.newSingleThreadExecutor()
    private val wake = LinkedBlockingQueue<Int>()
    @Volatile private var currentPoll: Call? = null
    @Volatile private var needRefresh = true

    @Volatile var connected = false
        private set

    fun isRunning(): Boolean = running

    fun start(target: Tv) {
        stop()
        tv = target
        running = true
        needRefresh = true
        val gen = generation.incrementAndGet()
        val thread = Thread({ loop(gen) }, "lounge-$gen")
        thread.isDaemon = true
        thread.start()
    }

    fun stop() {
        running = false
        generation.incrementAndGet()
        currentPoll?.cancel()
        sid = null
        gsessionId = null
        wake.offer(1)
        setConnected(false)
    }

    /** Wakes the loop up (for instance when the Wi-Fi comes back). */
    fun kick() {
        wake.offer(1)
    }

    /** Sends a command to the TV (asynchronous, in call order). */
    fun command(name: String, params: Map<String, String> = emptyMap()) {
        val gen = generation.get()
        commands.execute { sendCommand(gen, name, params, true) }
    }

    private fun alive(gen: Int): Boolean = running && generation.get() == gen

    private fun setConnected(value: Boolean) {
        if (connected != value) {
            connected = value
            try {
                listener.onConnectionChanged(value)
            } catch (e: Exception) {
                Journal.log(TAG, "onConnectionChanged: ${e.message}")
            }
        }
    }

    private fun loop(gen: Int) {
        var backoff = 1000L
        while (alive(gen)) {
            val target = tv ?: return
            try {
                if (needRefresh || target.loungeToken.isEmpty() ||
                    System.currentTimeMillis() > target.expiration - 3_600_000L
                ) {
                    refreshToken(http, target)
                    Journal.log(TAG, "session token renewed")
                    needRefresh = false
                    listener.onTokenRefreshed(target)
                }
                if (sid == null) bind(target, gen)
                backoff = 1000L
                longPoll(target, gen)
            } catch (e: AuthException) {
                Journal.log(TAG, "token refused, renewing")
                needRefresh = true
                sid = null
                setConnected(false)
                pause(backoff)
                backoff = (backoff * 2).coerceAtMost(15_000L)
            } catch (e: Exception) {
                if (!alive(gen)) break
                Journal.log(TAG, "connection lost: ${e.javaClass.simpleName} ${e.message}")
                sid = null
                setConnected(false)
                pause(backoff)
                backoff = (backoff * 2).coerceAtMost(15_000L)
            }
        }
    }

    private fun pause(ms: Long) {
        wake.clear()
        try {
            wake.poll(ms, TimeUnit.MILLISECONDS)
        } catch (e: InterruptedException) {
            // just start again
        }
    }

    private fun bind(target: Tv, gen: Int) {
        sid = null
        gsessionId = null
        lastEventId = 0
        offset.set(0)
        rid.set(1)
        val url = "$BASE/bc/bind?RID=${rid.getAndIncrement()}&VER=8&CVER=1&auth_failure_option=send_error"
        val form = FormBody.Builder()
            .add("app", "web")
            .add("mdx-version", "3")
            .add("name", deviceName)
            .add("id", deviceId)
            .add("device", "REMOTE_CONTROL")
            .add("capabilities", "que,dsdtr,atp")
            .add("method", "setPlaylist")
            .add("magnaKey", "cloudPairedDevice")
            .add("ui", "false")
            .add("deviceContext", "user_agent=dunno&window_width_points=&window_height_points=&os_name=android&ms=")
            .add("theme", "cl")
            .add("loungeIdToken", target.loungeToken)
            .build()
        val req = Request.Builder().url(url).yt().post(form).build()
        http.newCall(req).execute().use { resp ->
            if (resp.code == 401 || resp.code == 403) throw AuthException()
            if (!resp.isSuccessful) throw IOException("bind: HTTP ${resp.code}")
            val body = resp.body ?: throw IOException("bind: empty response")
            // Stop as soon as we have the session IDs (in case the server
            // keeps the response open).
            parseChunks(body.charStream(), { sid != null && gsessionId != null }) { event ->
                if (alive(gen)) handle(event)
            }
        }
        if (sid == null || gsessionId == null) throw IOException("bind: no session ID")
        Journal.log(TAG, "connected to the TV (session open)")
        setConnected(true)
        command("getNowPlaying")
        command("getVolume")
    }

    private fun longPoll(target: Tv, gen: Int) {
        val s = sid ?: return
        val g = gsessionId ?: return
        val url = "$BASE/bc/bind".toHttpUrl().newBuilder()
            .addQueryParameter("name", deviceName)
            .addQueryParameter("loungeIdToken", target.loungeToken)
            .addQueryParameter("SID", s)
            .addQueryParameter("AID", lastEventId.toString())
            .addQueryParameter("gsessionid", g)
            .addQueryParameter("device", "REMOTE_CONTROL")
            .addQueryParameter("app", "youtube-desktop")
            .addQueryParameter("VER", "8")
            .addQueryParameter("v", "2")
            .addQueryParameter("RID", "rpc")
            .addQueryParameter("CI", "0")
            .addQueryParameter("TYPE", "xmlhttp")
            .build()
        val call = pollHttp.newCall(Request.Builder().url(url).yt().get().build())
        currentPoll = call
        try {
            call.execute().use { resp ->
                when (resp.code) {
                    200 -> {}
                    401, 403 -> throw AuthException()
                    400, 404, 410 -> {
                        Journal.log(TAG, "session expired (HTTP ${resp.code}), reopening it")
                        sid = null
                        return
                    }
                    else -> throw IOException("listen: HTTP ${resp.code}")
                }
                val body = resp.body ?: return
                parseChunks(body.charStream()) { event -> if (alive(gen)) handle(event) }
            }
        } catch (e: SocketTimeoutException) {
            // Nothing received for a while: just listen again.
        } finally {
            if (currentPoll === call) currentPoll = null
        }
    }

    private fun handle(event: JSONArray) {
        val id = event.optInt(0, -1)
        if (id > lastEventId) lastEventId = id
        val payload = event.optJSONArray(1) ?: return
        when (val name = payload.optString(0)) {
            "c" -> sid = payload.optString(1).ifEmpty { null }
            "S" -> gsessionId = payload.optString(1).ifEmpty { null }
            "noop", "" -> {}
            else -> try {
                Journal.log(TAG, "← $name " + (payload.opt(1)?.toString() ?: ""))
                listener.onLoungeEvent(name, payload.optJSONObject(1))
            } catch (e: Exception) {
                Journal.log(TAG, "event $name: ${e.message}")
            }
        }
    }

    private fun waitSession(timeoutMs: Long, gen: Int): Boolean {
        val end = System.currentTimeMillis() + timeoutMs
        while (alive(gen) && (sid == null || gsessionId == null)) {
            if (System.currentTimeMillis() > end) return false
            try {
                Thread.sleep(200)
            } catch (e: InterruptedException) {
                return false
            }
        }
        return alive(gen)
    }

    private fun sendCommand(gen: Int, name: String, params: Map<String, String>, allowRetry: Boolean) {
        if (!alive(gen)) return
        val target = tv ?: return
        if (!waitSession(8000, gen)) {
            Journal.log(TAG, "command $name dropped: not connected")
            return
        }
        val s = sid ?: return
        val g = gsessionId ?: return
        val form = FormBody.Builder()
            .add("count", "1")
            .add("ofs", offset.getAndIncrement().toString())
            .add("req0__sc", name)
        for ((k, v) in params) form.add("req0_$k", v)
        val url = "$BASE/bc/bind".toHttpUrl().newBuilder()
            .addQueryParameter("name", deviceName)
            .addQueryParameter("loungeIdToken", target.loungeToken)
            .addQueryParameter("SID", s)
            .addQueryParameter("AID", lastEventId.toString())
            .addQueryParameter("gsessionid", g)
            .addQueryParameter("VER", "8")
            .addQueryParameter("v", "2")
            .addQueryParameter("RID", rid.getAndIncrement().toString())
            .build()
        var retry = false
        Journal.log(TAG, "→ $name " + (if (params.isEmpty()) "" else params.toString()))
        try {
            http.newCall(Request.Builder().url(url).yt().post(form.build()).build()).execute().use { resp ->
                if (!resp.isSuccessful) {
                    Journal.log(TAG, "command $name: HTTP ${resp.code}")
                    if (resp.code in 400..410) {
                        // Outdated session: force a reconnection, then retry once.
                        if (sid == s) {
                            sid = null
                            currentPoll?.cancel()
                            wake.offer(1)
                        }
                        retry = true
                    }
                }
            }
        } catch (e: Exception) {
            Journal.log(TAG, "command $name failed: ${e.message}")
        }
        if (retry && allowRetry) sendCommand(gen, name, params, false)
    }
}

/**
 * Reads the "BrowserChannel" format: a line with a length, then a JSON array
 * (often over several lines) holding events [id, [name, data]].
 */
internal fun parseChunks(reader: Reader, shouldStop: () -> Boolean = { false }, onEvent: (JSONArray) -> Unit) {
    val br = BufferedReader(reader)
    val buf = StringBuilder()
    var inChunk = false
    while (true) {
        val line = br.readLine() ?: break
        if (!inChunk) {
            val trimmed = line.trim()
            if (trimmed.isEmpty() || trimmed.startsWith(")]}'")) continue
            inChunk = true
            buf.setLength(0)
            if (trimmed.all { it.isDigit() }) continue
        }
        buf.append(line).append('\n')
        val text = buf.toString().trim()
        if (text.startsWith("[") && text.endsWith("]")) {
            val arr = try {
                JSONArray(text)
            } catch (e: JSONException) {
                null
            }
            if (arr != null) {
                for (i in 0 until arr.length()) {
                    arr.optJSONArray(i)?.let(onEvent)
                }
                inChunk = false
                buf.setLength(0)
                if (shouldStop()) return
            }
        }
        if (buf.length > 4_000_000) {
            inChunk = false
            buf.setLength(0)
        }
    }
}
