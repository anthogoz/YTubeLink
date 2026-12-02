package fr.lnkhey.ytubelink.web

import android.content.Context
import android.util.Log
import fi.iki.elonen.NanoHTTPD
import fi.iki.elonen.NanoHTTPD.IHTTPSession
import fi.iki.elonen.NanoHTTPD.Method
import fi.iki.elonen.NanoHTTPD.Response
import fr.lnkhey.ytubelink.AppLocale
import fr.lnkhey.ytubelink.Core
import fr.lnkhey.ytubelink.History
import fr.lnkhey.ytubelink.I18n
import fr.lnkhey.ytubelink.Journal
import fr.lnkhey.ytubelink.SavedLists
import fr.lnkhey.ytubelink.Settings
import fr.lnkhey.ytubelink.Updates
import fr.lnkhey.ytubelink.lounge.PairingException
import fr.lnkhey.ytubelink.youtube.VideoMeta
import fr.lnkhey.ytubelink.youtube.YouTubeData
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.io.IOException
import java.net.URLDecoder

/**
 * Small web server: it serves the interface (assets/web folder) and the JSON
 * API it uses. There are two instances:
 *  - the owner's one, on the phone itself (127.0.0.1);
 *  - the guests' one (party mode, see [Party]), open on the Wi-Fi: every call
 *    must carry the key of the QR code, and only music actions are allowed
 *    (no TVs, no log).
 *
 * Messages are written in the language of the page that made the request
 * (header X-YTL-Lang), so each guest reads them in their own language.
 */
class WebServer(
    private val ctx: Context,
    host: String?,
    port: Int,
    private val guest: Boolean = false,
) : NanoHTTPD(host, port) {

    override fun serve(session: IHTTPSession): Response = I18n.withLang(session.headers["x-ytl-lang"]) {
        try {
            route(session)
        } catch (e: PairingException) {
            error(Response.Status.BAD_REQUEST, e.message ?: I18n.t("pair_failed"))
        } catch (e: IllegalArgumentException) {
            error(Response.Status.BAD_REQUEST, e.message ?: I18n.t("bad_request"))
        } catch (e: Exception) {
            Journal.log(TAG, "error on ${session.uri}: ${e.message}")
            error(Response.Status.INTERNAL_ERROR, I18n.t("error", e.message ?: e.javaClass.simpleName))
        }
    }

    private fun route(session: IHTTPSession): Response {
        val uri = session.uri ?: "/"
        if (session.method == Method.OPTIONS) return text(Response.Status.OK, "")
        if (uri.startsWith("/api/")) return api(session, uri.substring(5), session.method == Method.POST)
        return asset(uri)
    }

    private fun api(session: IHTTPSession, path: String, post: Boolean): Response {
        val b = if (post) body(session) else JSONObject()
        // Party guests: the key, then the right needed for this request (admins have them all).
        var admin = false
        var gid = ""
        if (guest) {
            if (!Party.checkKey(session.headers["x-ytl-key"])) {
                return error(Response.Status.FORBIDDEN, I18n.t("party_closed"))
            }
            gid = guestId(session)
            admin = Party.touch(gid, guestName(session)).admin
            val need = neededRight(path, b)
            if (need == OWNER) return error(Response.Status.FORBIDDEN, I18n.t("owner_only"))
            if (need != null && !admin && !Settings.can(need)) return error(Response.Status.FORBIDDEN, I18n.t("not_allowed"))
        }
        val allowed = { right: String -> !guest || admin || Settings.can(right) }
        Core.takeUndo() // forget what an earlier request on this thread left
        return when (path) {
            "state" -> json(
                if (guest) {
                    guestState(admin)
                } else {
                    Core.stateJson()
                        .put("party", Party.stateJson(ctx))
                        .put("settings", Settings.toJson())
                        .put("lists", SavedLists.toJson())
                        .put(
                            "update",
                            Updates.available?.let {
                                JSONObject().put("version", it.version).put("url", it.url)
                                    .put("progress", Updates.progress).put("error", Updates.error).put("errorId", Updates.errorId)
                            } ?: JSONObject.NULL,
                        )
                },
            )

            "settings" -> {
                val key = b.optString("key")
                val message = Settings.set(key, b.opt("value"))
                if (key == "lang") AppLocale.apply()
                Core.settingsChanged()
                ok(message)
            }

            "history" -> json(JSONObject().put("items", History.toJson()))

            "history/clear" -> {
                History.clear()
                ok(I18n.t("history_cleared"))
            }

            "update/check" -> {
                val r = Updates.check(Core.http, ctx)
                ok(if (r != null) I18n.t("update_available", r.version) else I18n.t("up_to_date", Updates.installedName(ctx)))
            }

            "dpad" -> {
                Core.dpad(b.optString("key"))
                ok()
            }

            "lists/save" -> ok(Core.saveList(b.optString("name")))

            "lists/load" -> okUndo(Core.loadList(b.optString("id"), b.optBoolean("replace", false)))

            "lists/get" -> json(SavedLists.detailJson(b.optString("id")))

            "lists/edit" -> {
                val arr = b.optJSONArray("order")
                val order = ArrayList<Int>()
                if (arr != null) for (i in 0 until arr.length()) order.add(arr.optInt(i, -1))
                ok(SavedLists.edit(b.optString("id"), b.optString("name"), order))
            }

            "lists/delete" -> {
                SavedLists.remove(b.optString("id"))
                ok(I18n.t("playlist_deleted"))
            }

            "party/start" -> ok(Party.start(ctx))

            "wifi/get" -> json(Party.wifiJson())

            "wifi/set" -> ok(Party.setWifi(b.optString("ssid"), b.optString("password")))

            "wifi/clear" -> ok(Party.clearWifi())

            "party/stop" -> {
                Party.stop()
                ok(I18n.t("party_off"))
            }

            "log" -> text(Response.Status.OK, Journal.dump())

            "add" -> {
                val input = b.optString("input")
                val mode = b.optString("mode", "end")
                val by = if (guest) guestName(session) else ""
                val id = YouTubeData.extractVideoId(input)
                val listId = if (id == null) YouTubeData.extractPlaylistId(input) else null
                if (id == null && listId == null) return error(Response.Status.BAD_REQUEST, I18n.t("link_not_recognized"))
                val message = if (id != null) {
                    val title = b.optString("title")
                    val meta = if (title.isNotEmpty()) VideoMeta(title, b.optString("author"), b.optDouble("dur", 0.0)) else null
                    if (by.isNotEmpty()) Journal.log(TAG, "$by adds $id ($mode)")
                    Core.addVideo(id, mode, meta, by)
                } else {
                    val videos = Core.fetchPlaylist(listId!!)
                    // A guest can't flood the queue: 25 videos at most.
                    val limited = if (guest) videos.take(25) else videos
                    Journal.log(TAG, "${by.ifEmpty { "host" }} imports playlist $listId (${limited.size} videos)")
                    Core.addMany(limited, mode, by)
                }
                okUndo(message)
            }

            "radio" -> {
                // Radio from a song: it plays now, then similar songs (YouTube's mix).
                val id = YouTubeData.extractVideoId(b.optString("videoId"))
                    ?: return error(Response.Status.BAD_REQUEST, I18n.t("link_not_recognized"))
                val title = b.optString("title")
                val meta = if (title.isNotEmpty()) VideoMeta(title, b.optString("author"), b.optDouble("dur", 0.0)) else null
                val similar = Core.fetchMix(id)
                // A guest can't flood the queue: 25 videos at most.
                okUndo(Core.startRadio(id, meta, if (guest) similar.take(25) else similar, if (guest) guestName(session) else ""))
            }

            "undo" -> ok(Core.undo(b.optString("id")))

            "vote/skip" -> ok(Core.voteSkip(if (guest) gid else "host"))

            "vote/like" -> ok(Core.like(b.optString("uid"), if (guest) gid else "host", if (guest) guestName(session) else ""))

            "guests/admin" -> ok(Party.setAdmin(b.optString("id"), b.optBoolean("on")))

            "control" -> {
                // "cc" answers with a message (language turned on, or no subtitles).
                if (b.optString("action") == "cc") return ok(Core.captionsToggle())
                if (b.optString("action") == "repeat") return ok(Core.setRepeat(b.optString("value")))
                control(b)
                ok()
            }

            "queue/play" -> {
                Core.playUid(b.optString("uid"))
                ok()
            }

            "queue/remove" -> {
                // Their own upcoming songs, always; the others' with the "remove" right.
                if (!allowed("remove")) {
                    Core.removeOwnUid(b.optString("uid"), guestName(session))
                } else {
                    Core.removeUid(b.optString("uid"))
                }
                okUndo(I18n.t("removed_from_queue"))
            }

            "queue/move" -> {
                Core.moveUid(b.optString("uid"), b.optInt("to", 0))
                ok()
            }

            "queue/shuffle" -> okUndo(Core.shuffle())

            "queue/clear" -> {
                Core.clearQueue()
                okUndo(I18n.t("queue_cleared"))
            }

            "resume" -> {
                Core.resumeQueue()
                ok()
            }

            "search" -> {
                val q = session.parameters["q"]?.firstOrNull()?.trim().orEmpty()
                // "next": token of the following page (more results when scrolling down).
                val token = session.parameters["next"]?.firstOrNull()?.takeIf { it.isNotEmpty() && it.length < 2000 }
                if (q.isEmpty() && token == null) return error(Response.Status.BAD_REQUEST, I18n.t("type_something"))
                val page = Core.search(q, token)
                val arr = JSONArray()
                for (r in page.results) arr.put(r.toJson())
                json(JSONObject().put("results", arr).put("next", page.next ?: ""))
            }

            "suggest" -> {
                // Search autocomplete: on failure, no suggestion and no error.
                val q = session.parameters["q"]?.firstOrNull()?.trim().orEmpty().take(100)
                val arr = JSONArray()
                if (q.isNotEmpty()) {
                    try {
                        for (s in YouTubeData.suggest(Core.http, q)) arr.put(s)
                    } catch (e: Exception) {
                        Log.d(TAG, "suggestions: ${e.message}")
                    }
                }
                json(JSONObject().put("suggestions", arr))
            }

            "tv/pair" -> {
                val tv = Core.pairWithCode(b.optString("code"))
                json(JSONObject().put("ok", true).put("message", I18n.t("tv_paired", tv.name)))
            }

            "tv/discover" -> {
                val arr = JSONArray()
                for (f in Core.discover()) arr.put(f.toJson())
                json(JSONObject().put("devices", arr))
            }

            "tv/adddial" -> {
                val tv = Core.addTvFromScreenId(
                    b.optString("screenId"),
                    b.optString("name"),
                    b.optString("appUrl").ifEmpty { null },
                )
                json(JSONObject().put("ok", true).put("message", I18n.t("tv_paired", tv.name)))
            }

            "tv/launch" -> {
                val launched = Core.launchOnTv(b.optString("appUrl"))
                if (launched) ok(I18n.t("youtube_launching")) else error(Response.Status.INTERNAL_ERROR, I18n.t("tv_no_answer"))
            }

            "tv/select" -> {
                Core.selectTv(b.optString("screenId"))
                ok()
            }

            "tv/remove" -> {
                Core.removeTv(b.optString("screenId"))
                ok(I18n.t("tv_removed"))
            }

            "tv/rename" -> ok(Core.renameTv(b.optString("screenId"), b.optString("name")))

            "tv/autoplay" -> ok(Core.setTvAutoplay(b.optBoolean("on", false)))

            else -> error(Response.Status.NOT_FOUND, I18n.t("unknown_route", path))
        }
    }

    /** Party guest id: random, kept by their browser (header X-YTL-Id). */
    private fun guestId(session: IHTTPSession): String {
        val raw = session.headers["x-ytl-id"].orEmpty()
        return if (raw.matches(Regex("[A-Za-z0-9_-]{8,64}"))) raw else "name:" + guestName(session)
    }

    /**
     * The right a guest needs for a request: null if none, [OWNER] if it is
     * the owner's only (TVs, settings, party mode, playlists, log…).
     */
    private fun neededRight(path: String, b: JSONObject): String? = when (path) {
        "state", "search", "suggest", "undo", "queue/remove" -> null
        "add" -> if (b.optString("mode", "end") == "end") "add" else "jump"
        "control" -> when (b.optString("action")) {
            "next" -> "skip"
            "volume", "volup", "voldown", "mute" -> "volume"
            else -> "playback"
        }
        "resume" -> "playback"
        "queue/play", "radio" -> "jump"
        "queue/move", "queue/shuffle" -> "reorder"
        "queue/clear" -> "remove"
        "vote/skip", "vote/like" -> "votes"
        else -> OWNER
    }

    /** The state seen by a guest: without the TV identifiers. */
    private fun guestState(admin: Boolean): JSONObject {
        val o = Core.stateJson()
        o.remove("tvs")
        o.remove("remotes")
        o.optJSONObject("tv")?.let {
            it.remove("screenId")
            it.remove("dial")
        }
        val rights = JSONObject()
        for (r in Settings.RIGHTS) rights.put(r, admin || Settings.can(r))
        return o.put("guest", true).put("admin", admin).put("rights", rights).put("radio", Settings.radio)
    }

    /** Guest nickname (sent encoded, because HTTP headers are ASCII). */
    private fun guestName(session: IHTTPSession): String {
        val raw = session.headers["x-ytl-name"] ?: return ""
        val name = try {
            URLDecoder.decode(raw, "UTF-8")
        } catch (e: Exception) {
            ""
        }
        val clean = name.filter { !it.isISOControl() }.trim().take(24)
        // "Radio" and the autoplay label are reserved for videos added automatically.
        val reserved = clean.equals(Core.RADIO, ignoreCase = true) || clean.equals(Core.AUTOPLAY, ignoreCase = true)
        return if (reserved) "$clean (guest)" else clean
    }

    private fun control(b: JSONObject) {
        when (b.optString("action")) {
            "play" -> Core.play()
            "pause" -> Core.pause()
            "toggle" -> Core.togglePlay()
            "next" -> Core.next()
            "prev" -> Core.prev()
            "seek" -> Core.seek(b.optDouble("value", 0.0))
            "volume" -> Core.setVolume(b.optInt("value", 50))
            "volup" -> Core.volumeStep(5)
            "voldown" -> Core.volumeStep(-5)
            "ccoff" -> Core.captionsOff()
            "mute" -> Core.toggleMute()
            "skipad" -> Core.skipAd()
            else -> throw IllegalArgumentException(I18n.t("unknown_action"))
        }
    }

    private fun body(session: IHTTPSession): JSONObject {
        val length = session.headers["content-length"]?.toIntOrNull() ?: 0
        if (length <= 0) return JSONObject()
        if (length > 1_000_000) throw IllegalArgumentException(I18n.t("request_too_big"))
        val bytes = ByteArray(length)
        val input = session.inputStream
        var read = 0
        while (read < length) {
            val n = input.read(bytes, read, length - read)
            if (n < 0) break
            read += n
        }
        return try {
            JSONObject(String(bytes, 0, read, Charsets.UTF_8))
        } catch (e: JSONException) {
            JSONObject()
        }
    }

    private fun asset(uri: String): Response {
        var path = uri.substringBefore('?').trimStart('/')
        if (path.isEmpty()) path = "index.html"
        if (path.contains("..")) return text(Response.Status.FORBIDDEN, "Forbidden")
        return try {
            val bytes = ctx.assets.open("web/$path").use { it.readBytes() }
            val r = NanoHTTPD.newFixedLengthResponse(Response.Status.OK, mime(path), ByteArrayInputStream(bytes), bytes.size.toLong())
            r.addHeader("Cache-Control", "no-cache")
            r
        } catch (e: IOException) {
            text(Response.Status.NOT_FOUND, "Not found")
        }
    }

    private fun mime(path: String): String = when (path.substringAfterLast('.', "").lowercase()) {
        "html" -> "text/html; charset=utf-8"
        "js" -> "application/javascript; charset=utf-8"
        "css" -> "text/css; charset=utf-8"
        "svg" -> "image/svg+xml"
        "png" -> "image/png"
        "json", "webmanifest" -> "application/json; charset=utf-8"
        else -> "application/octet-stream"
    }

    private fun json(o: JSONObject, status: Response.Status = Response.Status.OK): Response {
        val r = NanoHTTPD.newFixedLengthResponse(status, "application/json; charset=utf-8", o.toString())
        r.addHeader("Cache-Control", "no-store")
        return r
    }

    /** Answer with the id to undo the change, if it can be undone ("Undo" button). */
    private fun okUndo(message: String?): Response {
        val o = JSONObject().put("ok", true)
        if (message != null) o.put("message", message)
        Core.takeUndo()?.let { o.put("undo", it) }
        return json(o)
    }

    private fun ok(message: String? = null): Response {
        val o = JSONObject().put("ok", true)
        if (message != null) o.put("message", message)
        return json(o)
    }

    private fun error(status: Response.Status, message: String): Response =
        json(JSONObject().put("ok", false).put("error", message), status)

    private fun text(status: Response.Status, body: String): Response =
        NanoHTTPD.newFixedLengthResponse(status, "text/plain; charset=utf-8", body)

    companion object {
        private const val TAG = "YTL.Web"
        /** [neededRight] for requests only the owner can make. */
        private const val OWNER = "owner"
    }
}
