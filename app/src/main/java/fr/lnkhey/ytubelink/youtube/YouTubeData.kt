package fr.lnkhey.ytubelink.youtube

import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import fr.lnkhey.ytubelink.I18n
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.util.Locale
import java.util.concurrent.TimeUnit

class VideoMeta(val title: String, val author: String, val duration: Double)

/**
 * A video found on YouTube. [badge]: channel badge, "artist" (music note:
 * official artist channel), "verified" (check mark) or "".
 */
class SearchResult(
    val videoId: String,
    val title: String,
    val author: String,
    val duration: Double,
    val badge: String = "",
) {
    fun toJson(): JSONObject = JSONObject()
        .put("videoId", videoId)
        .put("title", title)
        .put("author", author)
        .put("dur", duration)
        .put("badge", badge)
}

/**
 * YouTube data without an account and without quota: search through the
 * site's internal API (InnerTube) and titles through oEmbed. Nothing is played
 * or downloaded here: the TV plays the videos.
 */
object YouTubeData {
    private const val UA =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"
    private const val WEB_VERSION = "2.20251120.01.00"
    private val JSON = "application/json; charset=utf-8".toMediaType()

    private val ID_IN_URL = Regex("(?:[?&]v=|vi=|youtu\\.be/|/shorts/|/live/|/embed/|/v/)([A-Za-z0-9_-]{11})")
    private val BARE_ID = Regex("^[A-Za-z0-9_-]{11}$")
    private val LIST_IN_URL = Regex("[?&]list=([A-Za-z0-9_-]{10,64})")
    private val TIME = Regex("^\\d{1,2}(:\\d{2}){1,2}$")

    /** Finds the video ID in a link (youtube.com, youtu.be, shorts…). */
    fun extractVideoId(text: String): String? {
        val t = text.trim()
        ID_IN_URL.find(t)?.let { return it.groupValues[1] }
        return if (BARE_ID.matches(t)) t else null
    }

    /** Playlist ID in a link (…?list=PL…, RD… mixes). */
    fun extractPlaylistId(text: String): String? = LIST_IN_URL.find(text.trim())?.groupValues?.get(1)

    fun oembed(http: OkHttpClient, videoId: String): VideoMeta? {
        val url = "https://www.youtube.com/oembed".toHttpUrl().newBuilder()
            .addQueryParameter("url", "https://www.youtube.com/watch?v=$videoId")
            .addQueryParameter("format", "json")
            .build()
        val req = Request.Builder().url(url).header("User-Agent", UA).build()
        return http.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) return null
            val o = JSONObject(resp.body?.string() ?: "{}")
            val title = o.optString("title")
            if (title.isEmpty()) null else VideoMeta(title, o.optString("author_name"), 0.0)
        }
    }

    /** Interface language and the phone's country, so results fit the user. */
    private fun hl(): String = I18n.lang()
    private fun gl(): String = Locale.getDefault().country.ifEmpty { "US" }

    /**
     * Search suggestions (autocomplete), the same as on YouTube.
     * Response: ["query", ["suggestion 1", "suggestion 2", …], …].
     */
    fun suggest(http: OkHttpClient, query: String): List<String> {
        val url = "https://suggestqueries.google.com/complete/search".toHttpUrl().newBuilder()
            .addQueryParameter("client", "firefox")
            .addQueryParameter("ds", "yt")
            .addQueryParameter("hl", hl())
            .addQueryParameter("gl", gl())
            .addQueryParameter("q", query)
            .build()
        val req = Request.Builder().url(url).header("User-Agent", UA).build()
        val call = http.newCall(req)
        // People type fast: a late suggestion is useless.
        call.timeout().timeout(5, TimeUnit.SECONDS)
        return call.execute().use { resp ->
            if (!resp.isSuccessful) throw IOException(I18n.t("suggestions_unavailable") + " (HTTP ${resp.code})")
            parseSuggestions(resp.body?.string() ?: "")
        }
    }

    fun parseSuggestions(body: String): List<String> {
        val list = JSONArray(body).optJSONArray(1) ?: return emptyList()
        val out = ArrayList<String>()
        for (i in 0 until list.length()) {
            val s = list.optString(i).trim()
            if (s.isNotEmpty() && out.none { it.equals(s, ignoreCase = true) }) out.add(s)
        }
        return out.take(10)
    }

    fun search(http: OkHttpClient, query: String): List<SearchResult> {
        val root = innertube(http, "search", JSONObject().put("query", query), I18n.t("search_failed"))
        val out = ArrayList<SearchResult>()
        collect(root, out, HashSet())
        return out.take(30)
    }

    /** Videos suggested after a video (YouTube's "Up next" column): used by the radio mode. */
    fun related(http: OkHttpClient, videoId: String): List<SearchResult> {
        val root = innertube(http, "next", JSONObject().put("videoId", videoId), I18n.t("suggestions_unavailable"))
        val out = ArrayList<SearchResult>()
        val seen = HashSet<String>()
        seen.add(videoId)
        collect(root, out, seen)
        return out
    }

    /**
     * Videos of a playlist (up to [max]). Regular playlists are read page by
     * page; mixes (RD…) only open with the "next" endpoint.
     */
    fun playlist(http: OkHttpClient, listId: String, max: Int = 200): List<SearchResult> {
        val out = ArrayList<SearchResult>()
        val seen = HashSet<String>()
        if (!listId.startsWith("RD")) {
            var root = innertube(http, "browse", JSONObject().put("browseId", "VL$listId"), I18n.t("playlist_not_found"))
            var pages = 0
            while (true) {
                collect(root, out, seen)
                pages++
                if (out.size >= max || pages >= 5) break
                // Several possible tokens: take the first one that brings videos.
                var next: JSONObject? = null
                for (token in continuationTokens(root).take(3)) {
                    val page = innertube(http, "browse", JSONObject().put("continuation", token), I18n.t("playlist_not_found"))
                    val probe = ArrayList<SearchResult>()
                    collect(page, probe, HashSet(seen))
                    if (probe.isNotEmpty()) {
                        next = page
                        break
                    }
                }
                root = next ?: break
            }
        }
        if (out.isEmpty()) {
            val root = innertube(http, "next", JSONObject().put("playlistId", listId), I18n.t("playlist_not_found"))
            val panel = ArrayList<SearchResult>()
            collectPanel(root, panel, seen)
            out.addAll(panel)
        }
        return out.take(max)
    }

    private fun innertube(http: OkHttpClient, endpoint: String, extra: JSONObject, failure: String): JSONObject {
        val client = JSONObject()
            .put("clientName", "WEB")
            .put("clientVersion", WEB_VERSION)
            .put("hl", hl())
            .put("gl", gl())
        extra.put("context", JSONObject().put("client", client))
        val req = Request.Builder()
            .url("https://www.youtube.com/youtubei/v1/$endpoint?prettyPrint=false")
            .header("User-Agent", UA)
            .header("X-YouTube-Client-Name", "1")
            .header("X-YouTube-Client-Version", WEB_VERSION)
            .header("Origin", "https://www.youtube.com")
            .header("Cookie", "SOCS=CAI")
            .post(extra.toString().toRequestBody(JSON))
            .build()
        return http.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) throw IOException("$failure (HTTP ${resp.code})")
            JSONObject(resp.body?.string() ?: "{}")
        }
    }

    /**
     * "Next page" tokens, in document order. YouTube puts them in
     * `continuationItemRenderer` (old format) or `continuationItemViewModel`.
     */
    private fun continuationTokens(node: Any?, out: MutableList<String> = ArrayList()): List<String> {
        when (node) {
            is JSONObject -> {
                for (key in listOf("continuationItemRenderer", "continuationItemViewModel")) {
                    node.optJSONObject(key)?.let { c -> findToken(c)?.let { if (it !in out) out.add(it) } }
                }
                val keys = node.keys()
                while (keys.hasNext()) {
                    val key = keys.next()
                    if (key == "continuationItemRenderer" || key == "continuationItemViewModel") continue
                    continuationTokens(node.opt(key), out)
                }
            }
            is JSONArray -> for (i in 0 until node.length()) continuationTokens(node.opt(i), out)
        }
        return out
    }

    private fun findToken(node: Any?): String? {
        when (node) {
            is JSONObject -> {
                node.optJSONObject("continuationCommand")?.optString("token")?.ifEmpty { null }?.let { return it }
                val keys = node.keys()
                while (keys.hasNext()) findToken(node.opt(keys.next()))?.let { return it }
            }
            is JSONArray -> for (i in 0 until node.length()) findToken(node.opt(i))?.let { return it }
        }
        return null
    }

    private fun collectPanel(node: Any?, out: MutableList<SearchResult>, seen: MutableSet<String>) {
        when (node) {
            is JSONObject -> {
                node.optJSONObject("playlistPanelVideoRenderer")?.let { v ->
                    parseVideoRenderer(v)?.let { if (seen.add(it.videoId)) out.add(it) }
                }
                val keys = node.keys()
                while (keys.hasNext()) {
                    val key = keys.next()
                    if (key == "playlistPanelVideoRenderer") continue
                    collectPanel(node.opt(key), out, seen)
                }
            }
            is JSONArray -> for (i in 0 until node.length()) collectPanel(node.opt(i), out, seen)
        }
    }

    fun parseDuration(text: String): Double {
        val t = text.trim()
        if (!TIME.matches(t)) return 0.0
        var total = 0.0
        for (part in t.split(":")) total = total * 60 + (part.toIntOrNull() ?: return 0.0)
        return total
    }

    // Walks the whole response: YouTube often changes the structure, so the
    // videos are picked up wherever they are.
    private fun collect(node: Any?, out: MutableList<SearchResult>, seen: MutableSet<String>) {
        when (node) {
            is JSONObject -> {
                node.optJSONObject("videoRenderer")?.let { v ->
                    parseVideoRenderer(v)?.let { if (seen.add(it.videoId)) out.add(it) }
                }
                node.optJSONObject("lockupViewModel")?.let { v ->
                    parseLockup(v)?.let { if (seen.add(it.videoId)) out.add(it) }
                }
                val keys = node.keys()
                while (keys.hasNext()) {
                    val key = keys.next()
                    if (key == "videoRenderer" || key == "lockupViewModel") continue
                    collect(node.opt(key), out, seen)
                }
            }
            is JSONArray -> for (i in 0 until node.length()) collect(node.opt(i), out, seen)
        }
    }

    private fun text(o: JSONObject?): String {
        if (o == null) return ""
        val simple = o.optString("simpleText")
        if (simple.isNotEmpty()) return simple
        val runs = o.optJSONArray("runs") ?: return o.optString("content")
        val sb = StringBuilder()
        for (i in 0 until runs.length()) sb.append(runs.optJSONObject(i)?.optString("text") ?: "")
        return sb.toString()
    }

    private fun parseVideoRenderer(v: JSONObject): SearchResult? {
        val id = v.optString("videoId")
        if (id.length != 11) return null
        val title = text(v.optJSONObject("title"))
        if (title.isEmpty()) return null
        var author = text(v.optJSONObject("ownerText"))
        if (author.isEmpty()) author = text(v.optJSONObject("longBylineText"))
        if (author.isEmpty()) author = text(v.optJSONObject("shortBylineText"))
        val duration = parseDuration(text(v.optJSONObject("lengthText")))
        return SearchResult(id, title, author, duration, ownerBadge(v.optJSONArray("ownerBadges")))
    }

    /** Channel badge in the old format (`ownerBadges` of a videoRenderer). */
    private fun ownerBadge(badges: JSONArray?): String {
        if (badges == null) return ""
        var out = ""
        for (i in 0 until badges.length()) {
            val b = badges.optJSONObject(i)?.optJSONObject("metadataBadgeRenderer") ?: continue
            val style = b.optString("style")
            val icon = b.optJSONObject("icon")?.optString("iconType").orEmpty()
            when {
                style == "BADGE_STYLE_TYPE_VERIFIED_ARTIST" || icon == "AUDIO_BADGE" || icon == "OFFICIAL_ARTIST_BADGE" -> return "artist"
                style == "BADGE_STYLE_TYPE_VERIFIED" || icon.startsWith("CHECK_CIRCLE") -> out = "verified"
            }
        }
        return out
    }

    /** Channel badge in the new format: icon stuck to the channel name (`attachmentRuns`). */
    private fun attachmentBadge(part: JSONObject?): String {
        val runs = part?.optJSONObject("text")?.optJSONArray("attachmentRuns") ?: return ""
        val names = ArrayList<String>()
        collectImageNames(runs, names)
        return when {
            names.any { it == "AUDIO_BADGE" || it == "OFFICIAL_ARTIST_BADGE" } -> "artist"
            names.any { it.startsWith("CHECK_CIRCLE") } -> "verified"
            else -> ""
        }
    }

    private fun collectImageNames(node: Any?, out: MutableList<String>) {
        when (node) {
            is JSONObject -> {
                node.optJSONObject("clientResource")?.optString("imageName")?.let { if (it.isNotEmpty()) out.add(it) }
                val keys = node.keys()
                while (keys.hasNext()) collectImageNames(node.opt(keys.next()), out)
            }
            is JSONArray -> for (i in 0 until node.length()) collectImageNames(node.opt(i), out)
        }
    }

    private fun parseLockup(v: JSONObject): SearchResult? {
        if (v.optString("contentType") != "LOCKUP_CONTENT_TYPE_VIDEO") return null
        val id = v.optString("contentId")
        if (id.length != 11) return null
        val meta = v.optJSONObject("metadata")?.optJSONObject("lockupMetadataViewModel") ?: return null
        val title = meta.optJSONObject("title")?.optString("content") ?: ""
        if (title.isEmpty()) return null
        val authorPart = meta.optJSONObject("metadata")
            ?.optJSONObject("contentMetadataViewModel")
            ?.optJSONArray("metadataRows")
            ?.optJSONObject(0)
            ?.optJSONArray("metadataParts")
            ?.optJSONObject(0)
        val author = authorPart?.optJSONObject("text")?.optString("content") ?: ""
        val time = findBadge(v.optJSONObject("contentImage"))
        return SearchResult(id, title, author, if (time != null) parseDuration(time) else 0.0, attachmentBadge(authorPart))
    }

    private fun findBadge(node: Any?): String? {
        when (node) {
            is JSONObject -> {
                node.optJSONObject("thumbnailBadgeViewModel")?.optString("text")?.let {
                    if (TIME.matches(it.trim())) return it
                }
                val keys = node.keys()
                while (keys.hasNext()) findBadge(node.opt(keys.next()))?.let { return it }
            }
            is JSONArray -> for (i in 0 until node.length()) findBadge(node.opt(i))?.let { return it }
        }
        return null
    }
}
