package fr.lnkhey.ytubelink

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.os.Build
import android.os.SystemClock
import android.util.Log
import fi.iki.elonen.NanoHTTPD
import fr.lnkhey.ytubelink.lounge.Dial
import fr.lnkhey.ytubelink.lounge.LoungeClient
import fr.lnkhey.ytubelink.lounge.Tv
import fr.lnkhey.ytubelink.web.Party
import fr.lnkhey.ytubelink.web.WebServer
import fr.lnkhey.ytubelink.youtube.SearchPage
import fr.lnkhey.ytubelink.youtube.SearchResult
import fr.lnkhey.ytubelink.youtube.SponsorBlock
import fr.lnkhey.ytubelink.youtube.ThumbColor
import fr.lnkhey.ytubelink.youtube.VideoMeta
import fr.lnkhey.ytubelink.youtube.YouTubeData
import okhttp3.OkHttpClient
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.Locale
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/** A video of the queue. `uid` is unique: the same video can be there twice. */
class QueueItem(
    val uid: String,
    val videoId: String,
    var title: String,
    var author: String,
    var duration: Double,
    val by: String = "", // nickname of the guest who added it (party mode)
) {
    /** Who liked it (party votes; not saved). */
    val likes = HashSet<String>()

    fun toJson(): JSONObject = JSONObject()
        .put("uid", uid)
        .put("videoId", videoId)
        .put("title", title)
        .put("author", author)
        .put("dur", Core.safe(duration))
        .put("by", by)
        .put("likes", likes.size)

    companion object {
        fun fromJson(o: JSONObject): QueueItem? {
            val vid = o.optString("videoId")
            if (vid.isEmpty()) return null
            return QueueItem(
                o.optString("uid").ifEmpty { Core.newUid() },
                vid,
                o.optString("title"),
                o.optString("author"),
                o.optDouble("dur", 0.0),
                o.optString("by").let { if (it == "Lecture auto") Core.AUTOPLAY else it }, // old name
            )
        }
    }
}

/** What the TV tells us about what is playing. */
class Playback {
    var videoId: String? = null
    var state: Int = -1 // -1 nothing, 0 ended, 1 playing, 2 paused, 3 buffering
    var position: Double = 0.0
    var duration: Double = 0.0
    var updatedAt: Long = 0L
    var volume: Int = -1
    var muted = false // sound muted on the TV (its remote, or our "Mute" button)
    var captions: String = "" // language of the subtitles shown on the TV ("" = none or unknown)
    var captionsName: String = "" // name of that language, as sent by the TV ("English")
    var speed: Double = 1.0 // playback speed
    var autoplay: String = "" // TV autoplay: "" unknown, ENABLED, DISABLED or UNSUPPORTED
    var upNext: String? = null // video the TV will start by itself at the end (autoplay)
    var ad = false // an ad is playing on the TV
    var adSkip = false // and it can be skipped
    var adUntil = 0L

    fun positionNow(): Double {
        if (state != 1) return position
        val p = position + (SystemClock.elapsedRealtime() - updatedAt) / 1000.0 * speed
        return if (duration > 0) minOf(p, duration) else p
    }

    /**
     * "Playing" with no news from the TV since well after the end of the
     * video: the TV was probably turned off without notice.
     */
    fun isStale(): Boolean {
        if (state != 1 || duration <= 0) return false
        val played = (SystemClock.elapsedRealtime() - updatedAt) / 1000.0 * speed
        return played > duration - position + 60
    }
}

/** Another device linked to the TV (YouTube app on a phone, browser…). [app] is the raw client type. */
class Remote(val id: String, val name: String, val app: String)

/**
 * The brain of the app: the list of TVs, the connection, the queue and its
 * synchronisation with the TV.
 *
 * Queue principle: the real list lives here. The TV only gets the current
 * video and the next one, so the queue can be reordered, trimmed or cleared
 * without ever cutting the video that is playing.
 */
object Core : LoungeClient.Listener {
    private const val TAG = "YTL.Core"
    const val PORT = 8765
    /** Value of `QueueItem.by` for videos added by the radio mode. */
    const val RADIO = "Radio"
    /** Value of `QueueItem.by` for videos started by the TV's autoplay. */
    const val AUTOPLAY = "autoplay"

    class NowInfo(
        val videoId: String?,
        val title: String,
        val author: String,
        val duration: Double,
        val position: Double,
        val playing: Boolean,
        val buffering: Boolean,
        val hasTv: Boolean,
        val status: String,
        val speed: Double = 1.0,
    )

    lateinit var appCtx: Context
        private set
    lateinit var http: OkHttpClient
        private set
    private lateinit var lounge: LoungeClient
    private var server: WebServer? = null
    private var initialized = false

    private val listeners = CopyOnWriteArrayList<() -> Unit>()
    private val background = Executors.newFixedThreadPool(3)
    private val timer = Executors.newSingleThreadScheduledExecutor()

    private var deviceId = ""
    private val tvs = ArrayList<Tv>()
    private var activeId: String? = null
    private val discovered = HashSet<String>()

    private val items = ArrayList<QueueItem>()
    private var current = -1
    private var savedPos = 0.0
    private var savedPosVideo: String? = null
    private var tvNext: String? = null // video we placed as "next" on the TV

    private val pb = Playback()
    private val remotes = LinkedHashMap<String, Remote>() // other devices linked to the TV
    private var volBeforeMute = -1
    private var loungeConnected = false
    private var screenOnline = false
    private var nowKnown = false // the TV told us what it plays since the connection
    private var external = false // the TV plays something outside our queue
    private var pendingVideo: String? = null
    private var pendingUntil = 0L
    private var pbCpn = "" // playback id ("cpn") of the TV's latest events: tells old events apart
    private var posAskAt = 0L // last time we asked the TV where it is (posTick)
    private var lastSave = 0L
    private var version = 0L

    private val metaCache = HashMap<String, VideoMeta>()
    private val metaLoading = HashSet<String>()

    // Dominant colour of thumbnails ("#rrggbb", "" if none): the interface matches it.
    private val colors = object : LinkedHashMap<String, String>(64, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, String>?) = size > 100
    }
    private val colorLoading = HashSet<String>()

    // Radio mode
    @Volatile private var radioBusy = false
    private val recent = ArrayDeque<String>() // latest videos played, to avoid repeats

    // SponsorBlock
    private var sbVideo: String? = null
    private var sbSegments: List<SponsorBlock.Segment> = emptyList()
    private val sbSkipped = HashSet<Int>()

    // Automatic relaunch of YouTube on the TV (DIAL)
    private var launchAt = 0L
    private var resumeAfterLaunch = false
    private val dialLearned = HashSet<String>()

    // ------------------------------------------------------------------ startup

    @Synchronized
    fun init(ctx: Context) {
        if (initialized) return
        initialized = true
        appCtx = ctx.applicationContext
        http = OkHttpClient.Builder()
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(20, TimeUnit.SECONDS)
            .writeTimeout(15, TimeUnit.SECONDS)
            .build()
        val pollHttp = http.newBuilder().readTimeout(70, TimeUnit.SECONDS).build()
        Settings.load(file("settings.json"))
        SavedLists.load(file("playlists.json"))
        History.load(file("history.json"))
        Party.loadWifi(file("wifi.json"))
        recent.addAll(History.ids())
        loadTvs()
        loadQueue()
        lounge = LoungeClient(http, pollHttp, deviceId, "YTubeLink · " + Build.MODEL, this)
        Thread({
            try {
                val s = WebServer(appCtx, "127.0.0.1", PORT)
                s.start(NanoHTTPD.SOCKET_READ_TIMEOUT, true)
                server = s
            } catch (e: Exception) {
                Log.e(TAG, "web server: ${e.message}", e)
            }
        }, "web-start").start()
        activeTv()?.let { lounge.start(it) }
        for (item in items) if (item.title.isEmpty()) resolveMeta(item.videoId)
        registerNetworkCallback()
        timer.scheduleWithFixedDelay({
            for ((name, tick) in listOf<Pair<String, () -> Unit>>(
                "SponsorBlock" to ::sbTick,
                "subtitles" to ::ccTick,
                "repeat" to ::repeatTick,
                "position" to ::posTick,
            )) {
                try {
                    tick()
                } catch (e: Exception) {
                    Journal.log(TAG, "$name: ${e.message}")
                }
            }
        }, 2, 1, TimeUnit.SECONDS)
        // New version on GitHub? Soon after startup, then regularly.
        timer.scheduleWithFixedDelay({
            background.execute { Updates.autoCheck(http, appCtx) }
        }, 20, 3600, TimeUnit.SECONDS)
    }

    /** Restarts the connection if it was stopped ("Quit" button). */
    @Synchronized
    fun ensureLounge() {
        val tv = activeTv() ?: return
        if (!lounge.isRunning()) {
            resetTvState()
            lounge.start(tv)
        }
    }

    @Synchronized
    fun shutdown() {
        lounge.stop()
        changed()
    }

    private fun registerNetworkCallback() {
        try {
            val cm = appCtx.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
            cm.registerDefaultNetworkCallback(object : ConnectivityManager.NetworkCallback() {
                override fun onAvailable(network: Network) {
                    lounge.kick()
                }
            })
        } catch (e: Exception) {
            Journal.log(TAG, "network watch: ${e.message}")
        }
    }

    fun addListener(l: () -> Unit) {
        listeners.add(l)
    }

    fun removeListener(l: () -> Unit) {
        listeners.remove(l)
    }

    private fun changed() {
        version++
        for (l in listeners) {
            try {
                l()
            } catch (e: Exception) {
                Journal.log(TAG, "listener: ${e.message}")
            }
        }
    }

    fun newUid(): String = UUID.randomUUID().toString().replace("-", "").substring(0, 12)

    fun safe(d: Double): Double = if (d.isNaN() || d.isInfinite()) 0.0 else d

    private fun now(): Long = SystemClock.elapsedRealtime()

    // ---------------------------------------------------------------- storage

    private fun file(name: String) = File(appCtx.filesDir, name)

    private fun loadTvs() {
        val o = Store.read(file("tvs.json")) ?: JSONObject()
        deviceId = o.optString("deviceId").ifEmpty { UUID.randomUUID().toString() }
        activeId = o.optString("active").ifEmpty { null }
        tvs.clear()
        val arr = o.optJSONArray("tvs") ?: JSONArray()
        for (i in 0 until arr.length()) {
            val tv = arr.optJSONObject(i)?.let { Tv.fromJson(it) } ?: continue
            tvs.add(tv)
        }
        if (tvs.none { it.screenId == activeId }) activeId = tvs.firstOrNull()?.screenId
        saveTvs()
    }

    private fun saveTvs() {
        val arr = JSONArray()
        for (tv in tvs) arr.put(tv.toJson())
        Store.write(
            file("tvs.json"),
            JSONObject().put("deviceId", deviceId).put("active", activeId ?: "").put("tvs", arr),
        )
    }

    private fun loadQueue() {
        val o = Store.read(file("queue.json")) ?: return
        items.clear()
        val arr = o.optJSONArray("items") ?: JSONArray()
        for (i in 0 until arr.length()) {
            val item = arr.optJSONObject(i)?.let { QueueItem.fromJson(it) } ?: continue
            items.add(item)
        }
        current = o.optInt("current", -1).coerceIn(-1, items.size - 1)
        savedPos = o.optDouble("pos", 0.0)
        savedPosVideo = o.optString("posVideo").ifEmpty { null }
        tvNext = o.optString("tvNext").ifEmpty { null }
    }

    private fun saveQueue() {
        lastSave = now()
        val arr = JSONArray()
        for (item in items) arr.put(item.toJson())
        Store.write(
            file("queue.json"),
            JSONObject()
                .put("items", arr)
                .put("current", current)
                .put("pos", safe(savedPos))
                .put("posVideo", savedPosVideo ?: "")
                .put("tvNext", tvNext ?: ""),
        )
    }

    // -------------------------------------------------------------------- TV

    private fun activeTv(): Tv? = tvs.firstOrNull { it.screenId == activeId }

    @Synchronized
    fun hasTv(): Boolean = activeTv() != null

    /** Pairing with the TV code (network call: outside the lock). */
    fun pairWithCode(code: String): Tv {
        val tv = LoungeClient.pairWithCode(http, code)
        addTv(tv)
        return tv
    }

    fun addTvFromScreenId(screenId: String, name: String, appUrl: String?): Tv {
        if (screenId.isEmpty()) throw IllegalArgumentException(I18n.t("tv_not_found"))
        val tv = LoungeClient.tvFromScreenId(http, screenId, name)
        tv.dialUrl = appUrl
        addTv(tv)
        return tv
    }

    @Synchronized
    private fun addTv(tv: Tv) {
        Journal.log(TAG, "TV paired: ${tv.name}")
        val old = tvs.firstOrNull { it.screenId == tv.screenId }
        if (tv.dialUrl == null) tv.dialUrl = old?.dialUrl
        if (old != null && old.renamed) {
            tv.name = old.name
            tv.renamed = true
        }
        tvs.removeAll { it.screenId == tv.screenId }
        tvs.add(tv)
        activeId = tv.screenId
        saveTvs()
        resetTvState()
        lounge.start(tv)
        changed()
    }

    @Synchronized
    fun selectTv(screenId: String) {
        val tv = tvs.firstOrNull { it.screenId == screenId } ?: return
        activeId = screenId
        saveTvs()
        resetTvState()
        lounge.start(tv)
        changed()
    }

    /** Renames a paired TV (only in the app: the TV knows nothing about it). */
    @Synchronized
    fun renameTv(screenId: String, name: String): String {
        val tv = tvs.firstOrNull { it.screenId == screenId } ?: throw IllegalArgumentException(I18n.t("tv_not_found"))
        val clean = name.filter { !it.isISOControl() }.trim().take(40)
        if (clean.isEmpty()) throw IllegalArgumentException(I18n.t("tv_name_needed"))
        tv.name = clean
        tv.renamed = true
        saveTvs()
        changed()
        return I18n.t("tv_renamed")
    }

    @Synchronized
    fun removeTv(screenId: String) {
        tvs.removeAll { it.screenId == screenId }
        if (activeId == screenId) {
            activeId = tvs.firstOrNull()?.screenId
            resetTvState()
            val tv = activeTv()
            if (tv != null) lounge.start(tv) else lounge.stop()
        }
        saveTvs()
        changed()
    }

    private fun resetTvState() {
        loungeConnected = false
        screenOnline = false
        nowKnown = false
        external = false
        tvNext = null
        pendingVideo = null
        pbCpn = ""
        pb.videoId = null
        pb.state = -1
        pb.position = 0.0
        pb.duration = 0.0
        pb.muted = false
        pb.speed = 1.0
        pb.autoplay = ""
        pb.upNext = null
        pb.ad = false
        remotes.clear()
    }

    fun discover(): List<Dial.Found> {
        val found = Dial.discover(appCtx, http)
        synchronized(this) {
            for (f in found) {
                discovered.add(f.appUrl)
                f.paired = f.screenId != null && tvs.any { it.screenId == f.screenId }
            }
        }
        return found
    }

    fun launchOnTv(appUrl: String): Boolean {
        val allowed = synchronized(this) { discovered.contains(appUrl) || tvs.any { it.dialUrl == appUrl } }
        if (!allowed) throw IllegalArgumentException(I18n.t("tv_address_unknown"))
        return Dial.launch(http, appUrl)
    }

    // ------------------------------------------------------------------ search

    fun search(query: String, token: String? = null): SearchPage {
        val page = YouTubeData.searchPage(http, query, token)
        synchronized(this) {
            for (r in page.results) {
                if (!metaCache.containsKey(r.videoId)) metaCache[r.videoId] = VideoMeta(r.title, r.author, r.duration)
            }
        }
        return page
    }

    private fun resolveMeta(videoId: String) {
        synchronized(this) {
            if (metaCache.containsKey(videoId) || !metaLoading.add(videoId)) return
        }
        background.execute {
            val meta = try {
                YouTubeData.oembed(http, videoId)
            } catch (e: Exception) {
                null
            }
            synchronized(Core) {
                metaLoading.remove(videoId)
                if (meta != null) {
                    metaCache[videoId] = meta
                    for (item in items) {
                        if (item.videoId == videoId) {
                            if (item.title.isEmpty()) item.title = meta.title
                            if (item.author.isEmpty()) item.author = meta.author
                        }
                    }
                    History.fill(videoId, meta)
                    saveQueue()
                    changed()
                }
            }
        }
    }

    // ------------------------------------------------------------------- queue

    /** Adds a video. mode: "now", "next" or "end" (at the end). */
    fun addVideo(videoId: String, mode: String, meta: VideoMeta?, by: String = ""): String {
        val known = meta ?: synchronized(this) { metaCache[videoId] }
        val message = addInternal(videoId, mode, known, by)
        if (known == null) resolveMeta(videoId)
        return message
    }

    @Synchronized
    private fun addInternal(videoId: String, mode: String, meta: VideoMeta?, by: String): String {
        if (mode == "now") snapshot()
        if (meta != null && !metaCache.containsKey(videoId)) metaCache[videoId] = meta
        val item = QueueItem(newUid(), videoId, meta?.title ?: "", meta?.author ?: "", meta?.duration ?: 0.0, by)
        val insertAt = if (current >= 0) current + 1 else items.size
        var started = false
        var endAt = -1
        when (mode) {
            "now" -> {
                items.add(insertAt, item)
                playIndex(insertAt, 0.0)
                started = true
            }
            "next" -> {
                items.add(insertAt, item)
                started = maybeAutostart()
                if (!started) syncNext()
            }
            else -> {
                endAt = endIndex(by)
                items.add(endAt, item)
                started = maybeAutostart()
                if (!started) syncNext()
            }
        }
        saveQueue()
        changed()
        maybeRadio()
        // How many songs play before this one (said in the message).
        val ahead = endAt - current - 1
        return when {
            started -> I18n.t("playing_on_tv")
            mode == "next" || ahead <= 0 -> I18n.t("plays_next")
            ahead == 1 -> I18n.t("added_after_one")
            else -> I18n.t("added_after", ahead)
        }
    }

    /**
     * Where to put a video added "at the end". With the fair queue, each person
     * gets turns: their 1st video plays before the others' 2nd ones, etc.
     * Radio videos (and the TV's autoplay ones) always play after the humans'.
     */
    private fun endIndex(by: String): Int {
        val bys = items.map { if (it.by == AUTOPLAY) RADIO else it.by }
        return Fair.insertIndex(bys, if (current >= 0) current + 1 else 0, by, RADIO, Settings.fair)
    }

    /** Adds several videos at once (imported or saved playlist). */
    @Synchronized
    fun addMany(videos: List<SearchResult>, mode: String, by: String): String {
        if (videos.isEmpty()) throw IllegalArgumentException(I18n.t("playlist_empty_or_missing"))
        if (mode == "now") snapshot()
        for (v in videos) if (!metaCache.containsKey(v.videoId)) metaCache[v.videoId] = VideoMeta(v.title, v.author, v.duration)
        val added = videos.map { QueueItem(newUid(), it.videoId, it.title, it.author, it.duration, by) }
        var started = false
        if (mode == "now" || mode == "next") {
            val at = if (current >= 0) current + 1 else items.size
            items.addAll(at, added)
            if (mode == "now") {
                playIndex(at, 0.0)
                started = true
            }
        } else {
            for (item in added) items.add(endIndex(by), item)
        }
        if (!started) {
            started = maybeAutostart()
            if (!started) syncNext()
        }
        saveQueue()
        changed()
        maybeRadio()
        val n = added.size
        return I18n.t(if (n > 1) "videos_added" else "video_added", n) + if (started) I18n.t("and_playing_on_tv") else ""
    }

    /** Reads a YouTube playlist (network call: outside the lock). */
    fun fetchPlaylist(listId: String): List<SearchResult> = YouTubeData.playlist(http, listId)

    // --------------------------------------------------------- saved playlists

    @Synchronized
    fun saveList(name: String): String {
        val videos = items.map { SearchResult(it.videoId, it.title, it.author, it.duration) }
        return SavedLists.put(name, videos)
    }

    @Synchronized
    fun loadList(id: String, replace: Boolean): String {
        val list = SavedLists.get(id) ?: throw IllegalArgumentException(I18n.t("playlist_not_found"))
        if (replace) {
            snapshot()
            clearLocked()
        }
        val message = addMany(list.videos, "end", "") + I18n.t("from_playlist", list.name)
        return message
    }

    // --------------------------------------------------------------- radio mode

    /** When the queue reaches its last video, a YouTube suggestion is added. */
    private fun maybeRadio() {
        if (!Settings.radio || radioBusy || Settings.repeat != "off") return
        if (current < 0 || current != items.size - 1 || external || activeTv() == null) return
        val seed = items[current].videoId
        radioBusy = true
        background.execute {
            try {
                val candidates = YouTubeData.related(http, seed)
                synchronized(this) { radioAdd(seed, candidates) }
            } catch (e: Exception) {
                Journal.log(TAG, "radio: ${e.message}")
            } finally {
                radioBusy = false
            }
        }
    }

    private fun radioAdd(seed: String, candidates: List<SearchResult>) {
        if (!Settings.radio || current != items.size - 1 || items.getOrNull(current)?.videoId != seed) return
        val avoid = HashSet<String>(recent)
        for (item in items) avoid.add(item.videoId)
        val fresh = candidates.filter { it.videoId !in avoid }
        // For music: avoid very long videos (one-hour mixes…).
        val pick = fresh.firstOrNull { it.duration in 60.0..900.0 }
            ?: fresh.firstOrNull { it.duration <= 0.0 }
            ?: fresh.firstOrNull()
        if (pick == null) {
            Journal.log(TAG, "radio: no new suggestion")
            return
        }
        if (!metaCache.containsKey(pick.videoId)) metaCache[pick.videoId] = VideoMeta(pick.title, pick.author, pick.duration)
        items.add(QueueItem(newUid(), pick.videoId, pick.title, pick.author, pick.duration, RADIO))
        Journal.log(TAG, "radio: adding \"${pick.title}\"")
        if (!maybeAutostart()) syncNext()
        saveQueue()
        changed()
    }

    /** Similar songs for a song's radio (network call: outside the lock). */
    fun fetchMix(videoId: String): List<SearchResult> = YouTubeData.mix(http, videoId)

    /**
     * "Radio" from a song (search button): it plays now, then [similar] songs
     * (YouTube's mix) come after the songs already waiting, like the radio
     * mode's ones (by = RADIO, so people's additions still go before them).
     * One radio at a time: they replace the previous radio's upcoming songs.
     * Can be undone.
     */
    @Synchronized
    fun startRadio(videoId: String, meta: VideoMeta?, similar: List<SearchResult>, by: String): String {
        if (similar.none { it.videoId != videoId }) throw IllegalArgumentException(I18n.t("suggestions_unavailable"))
        val known = meta ?: metaCache[videoId]
        if (known != null && !metaCache.containsKey(videoId)) metaCache[videoId] = known
        snapshot()
        items.subList((current + 1).coerceIn(0, items.size), items.size).removeAll { it.by == RADIO || it.by == AUTOPLAY }
        val at = if (current >= 0) current + 1 else items.size
        items.add(at, QueueItem(newUid(), videoId, known?.title ?: "", known?.author ?: "", known?.duration ?: 0.0, by))
        val waiting = items.drop(at).map { it.videoId }.toHashSet()
        var n = 0
        for (v in similar) {
            if (!waiting.add(v.videoId)) continue // the song itself, or already waiting
            if (!metaCache.containsKey(v.videoId)) metaCache[v.videoId] = VideoMeta(v.title, v.author, v.duration)
            items.add(QueueItem(newUid(), v.videoId, v.title, v.author, v.duration, RADIO))
            n++
        }
        Journal.log(TAG, "${by.ifEmpty { "host" }} starts a radio from $videoId ($n similar songs)")
        playIndex(at, 0.0)
        saveQueue()
        changed()
        if (known == null) resolveMeta(videoId)
        return I18n.t("radio_started", n)
    }

    /** A video starts: for the radio (no repeats) and the history. */
    private fun remember(item: QueueItem) {
        recent.remove(item.videoId)
        recent.addLast(item.videoId)
        while (recent.size > 100) recent.removeFirst()
        History.add(item)
    }

    /** Called after a setting changed. */
    @Synchronized
    fun settingsChanged() {
        maybeRadio()
        changed()
    }

    // ------------------------------------------------------------ SponsorBlock

    /** Every second: skips the non-music parts of the current video. */
    @Synchronized
    private fun sbTick() {
        if (!Settings.sponsorBlock) return
        val vid = pb.videoId ?: return
        if (vid != sbVideo) {
            sbVideo = vid
            sbSkipped.clear()
            val known = SponsorBlock.cached(vid)
            sbSegments = known ?: emptyList()
            if (known == null) {
                background.execute {
                    val segs = try {
                        SponsorBlock.segments(http, vid)
                    } catch (e: Exception) {
                        emptyList()
                    }
                    synchronized(this) {
                        if (sbVideo == vid) {
                            sbSegments = segs
                            if (segs.isNotEmpty()) Journal.log(TAG, "SponsorBlock: ${segs.size} non-music part(s) to skip")
                        }
                    }
                }
            }
            return
        }
        if (pb.state != 1 || external) return
        val pos = pb.positionNow()
        for ((i, seg) in sbSegments.withIndex()) {
            if (i in sbSkipped) continue
            if (pos >= seg.start - 0.5 && pos < seg.end - 1.0) {
                sbSkipped.add(i)
                val dur = if (pb.duration > 0) pb.duration else items.getOrNull(current)?.duration ?: 0.0
                if (dur > 0 && seg.end >= dur - 2 && current + 1 < items.size) {
                    Journal.log(TAG, "SponsorBlock: non-music ending, next video")
                    next()
                } else {
                    Journal.log(TAG, "SponsorBlock: skipping from ${seg.start.toInt()} s to ${seg.end.toInt()} s")
                    seek(seg.end)
                }
                return
            }
        }
    }

    // ------------------------------------------------------------------- D-pad

    private val DPAD_KEYS = setOf("UP", "DOWN", "LEFT", "RIGHT", "ENTER", "BACK")

    /** Remote key sent to the TV's YouTube app ("dpadCommand" command). */
    @Synchronized
    fun dpad(key: String) {
        val k = key.uppercase()
        if (k !in DPAD_KEYS) throw IllegalArgumentException(I18n.t("unknown_key"))
        if (activeTv() == null) throw IllegalArgumentException(I18n.t("no_tv"))
        lounge.command("dpadCommand", mapOf("key" to k))
    }

    // --------------------------------------------------------------- subtitles

    private var ccOffFor: String? = null // video for which subtitles were already turned off
    private var ccOffAt = 0L
    private var ccWantedFor: String? = null // video whose subtitles the user turned on: leave them
    private var ccLastLang = "" // last subtitle language seen on the TV, reused to turn them on

    /** Turns off the subtitles of the current video. */
    @Synchronized
    fun captionsOff() {
        val vid = pb.videoId ?: throw IllegalArgumentException(I18n.t("nothing_playing"))
        ccWantedFor = null
        sendCaptionsOff(vid)
        changed()
    }

    /**
     * "CC" button: turns subtitles off if they are shown, otherwise on, in the
     * first available language among the last one used, the app's and
     * English. Returns the message to show. Network call: outside the lock.
     */
    fun captionsToggle(): String {
        val (vid, shown, last) = synchronized(this) {
            Triple(pb.videoId ?: throw IllegalArgumentException(I18n.t("nothing_playing")), pb.captions.isNotEmpty(), ccLastLang)
        }
        if (shown) {
            captionsOff()
            return I18n.t("subtitles_off")
        }
        val wanted = listOf(last, I18n.lang(), I18n.appLang(), "en").filter { it.isNotEmpty() }
        val tracks = try {
            YouTubeData.captionTracks(http, vid)
        } catch (e: Exception) {
            Journal.log(TAG, "subtitle list: ${e.message}")
            null
        }
        if (tracks != null && tracks.isEmpty()) throw IllegalArgumentException(I18n.t("no_subtitles"))
        val pick = tracks?.let { YouTubeData.pickCaption(it, wanted) }
        val code = pick?.code ?: wanted.first()
        val name = pick?.name ?: code
        synchronized(this) {
            if (pb.videoId != vid) return I18n.t("nothing_playing")
            Journal.log(TAG, "subtitles on: $code (${tracks?.size ?: "?"} tracks)")
            lounge.command("setSubtitlesTrack", linkedMapOf("videoId" to vid, "languageCode" to code))
            ccWantedFor = vid
            pb.captions = code
            pb.captionsName = name
            changed()
        }
        return I18n.t("subtitles_on", name)
    }

    private fun sendCaptionsOff(vid: String) {
        lounge.command("setSubtitlesTrack", linkedMapOf("videoId" to vid, "languageCode" to ""))
        pb.captions = ""
        pb.captionsName = ""
        ccOffFor = vid
        ccOffAt = now()
    }

    /**
     * Every second, with "always without subtitles": turn them off once at the
     * start of each video (the TV doesn't always say it turned them on).
     */
    @Synchronized
    private fun ccTick() {
        if (!Settings.noCaptions || !loungeConnected) return
        val vid = pb.videoId ?: return
        if (vid == ccOffFor || vid == ccWantedFor || pb.state != 1) return
        if (pb.positionNow() < 1.0) return
        Journal.log(TAG, "subtitles turned off for the new video")
        sendCaptionsOff(vid)
    }

    /** The TV reports a subtitle change. */
    private fun onCaptionsChanged(d: JSONObject?) {
        val lang = d?.optString("languageCode").orEmpty()
        val vid = d?.optString("videoId")?.ifEmpty { null } ?: pb.videoId
        pb.captions = lang
        pb.captionsName = if (lang.isEmpty()) "" else d?.optString("languageName").orEmpty().ifEmpty { lang }
        if (lang.isNotEmpty()) ccLastLang = lang
        if (lang.isNotEmpty() && Settings.noCaptions && vid != null && vid == pb.videoId && vid != ccWantedFor) {
            // Known bug: subtitles come back by themselves. Turn them off again,
            // without looping if the TV insists (once every 3 s at most).
            if (now() - ccOffAt > 3000) {
                Journal.log(TAG, "the TV turned subtitles on ($lang): turning them off")
                sendCaptionsOff(vid)
            }
        }
        changed()
    }

    // ------------------------------------------------- YouTube relaunch (DIAL)

    /** We want to play but the TV's YouTube app is closed: relaunch it. */
    private fun maybeLaunch() {
        if (!Settings.autoLaunch) return
        val tv = activeTv() ?: return
        if (!loungeConnected || screenOnline) return
        if (launchAt != 0L && now() - launchAt < 30_000) return
        launchAt = now()
        resumeAfterLaunch = true
        Journal.log(TAG, "the TV's YouTube app looks closed: automatic relaunch")
        background.execute {
            try {
                val url = tv.dialUrl ?: findDialUrl(tv, allowSingle = true)
                if (url == null) {
                    Journal.log(TAG, "relaunch: TV not found on the Wi-Fi (DIAL)")
                } else {
                    val ok = Dial.launch(http, url)
                    Journal.log(TAG, if (ok) "relaunch: YouTube is starting on the TV" else "relaunch: the TV refused")
                }
            } catch (e: Exception) {
                Journal.log(TAG, "relaunch: ${e.message}")
            }
        }
    }

    /**
     * Looks for the TV's DIAL address: by its screenId (YouTube app open), or,
     * if allowed, the only DIAL TV of the network. Network call: outside the lock.
     */
    private fun findDialUrl(tv: Tv, allowSingle: Boolean): String? {
        val found = Dial.discover(appCtx, http)
        val match = found.firstOrNull { it.screenId == tv.screenId }
            ?: if (allowSingle) found.singleOrNull() else null
        if (match == null) return null
        synchronized(this) {
            discovered.add(match.appUrl)
            if (match.screenId == tv.screenId || tv.dialUrl == null) {
                tv.dialUrl = match.appUrl
                saveTvs()
            }
        }
        return match.appUrl
    }

    /** The TV's YouTube app just (re)joined the session. */
    private fun onScreenBack() {
        val tv = activeTv() ?: return
        // Learn its DIAL address once, to be able to relaunch it later.
        if (tv.dialUrl == null && dialLearned.add(tv.screenId)) {
            background.execute {
                try {
                    findDialUrl(tv, allowSingle = false)
                } catch (e: Exception) {
                    // not a problem
                }
            }
        }
        if (resumeAfterLaunch && now() - launchAt < 120_000) {
            timer.schedule(Runnable {
                synchronized(this) {
                    if (!resumeAfterLaunch) return@synchronized
                    resumeAfterLaunch = false
                    Journal.log(TAG, "YouTube is back on the TV: resuming the queue")
                    resumeInternal()
                    saveQueue()
                    changed()
                }
            }, 3, TimeUnit.SECONDS)
        }
    }

    /** If nothing plays, start the queue instead of waiting. */
    private fun maybeAutostart(): Boolean {
        if (current < 0) {
            if (items.isNotEmpty()) {
                playIndex(0, 0.0)
                return true
            }
            return false
        }
        if (!nowKnown) return false
        val curVideo = items.getOrNull(current)?.videoId
        val ended = pb.state == 0 && (pb.videoId == null || pb.videoId == curVideo)
        val idle = pb.videoId == null
        if (external && !ended && !idle) return false
        if ((ended || idle) && current + 1 < items.size) {
            playIndex(current + 1, 0.0)
            return true
        }
        return false
    }

    private fun playIndex(index: Int, startAt: Double) {
        if (index < 0 || index >= items.size) return
        Journal.log(TAG, "playing item ${index + 1}/${items.size} at ${startAt.toLong()} s")
        rememberPosition()
        current = index
        external = false
        val item = items[index]
        lounge.command(
            "setPlaylist",
            linkedMapOf(
                "videoId" to item.videoId,
                "currentTime" to startAt.toLong().coerceAtLeast(0L).toString(),
                "currentIndex" to "-1",
                "audioOnly" to "false",
                "listId" to "",
            ),
        )
        pendingVideo = item.videoId
        pendingUntil = now() + 8000
        tvNext = null
        pb.videoId = item.videoId
        pb.state = 3
        pb.position = startAt
        pb.duration = item.duration
        pb.updatedAt = now()
        syncNext()
        remember(item)
        maybeLaunch()
        maybeRadio()
    }

    /** Puts the next video of our queue on the TV, as its "next" one. */
    /** The video that follows the current one, according to the repeat mode. */
    private fun nextIndex(): Int? = when {
        current < 0 -> null
        repeatsSong() -> null // no "next" on the TV: we start the song again ourselves
        current + 1 < items.size -> current + 1
        Settings.repeat == "all" && items.size > 1 -> 0
        else -> null
    }

    private fun syncNext() {
        val desired = nextIndex()?.let { items[it].videoId }
        if (desired == tvNext) return
        val old = tvNext
        val playing = items.getOrNull(current)?.videoId
        if (old != null && old != playing) lounge.command("removeVideo", mapOf("videoId" to old))
        if (desired != null) lounge.command("addVideo", mapOf("videoId" to desired))
        tvNext = desired
    }

    private fun rememberPosition() {
        val item = items.getOrNull(current) ?: return
        if (pb.videoId == item.videoId) {
            savedPos = pb.positionNow()
            savedPosVideo = item.videoId
        }
    }

    private fun indexOf(uid: String): Int = items.indexOfFirst { it.uid == uid }

    @Synchronized
    fun playUid(uid: String) {
        val i = indexOf(uid)
        if (i < 0) return
        playIndex(i, 0.0)
        saveQueue()
        changed()
    }

    @Synchronized
    fun removeUid(uid: String) {
        val i = indexOf(uid)
        if (i < 0) return
        snapshot()
        when {
            i < current -> {
                items.removeAt(i)
                current--
            }
            i > current -> {
                items.removeAt(i)
                syncNext()
            }
            else -> {
                items.removeAt(i)
                if (i < items.size) {
                    playIndex(i, 0.0)
                } else {
                    current = i - 1
                    tvNext = null
                    lounge.command("pause")
                    pb.position = pb.positionNow()
                    pb.state = 2
                    external = pb.videoId != null
                }
            }
        }
        saveQueue()
        changed()
        maybeRadio()
    }

    /** Guest with limited rights: can only remove their own upcoming videos. */
    @Synchronized
    fun removeOwnUid(uid: String, by: String) {
        val i = indexOf(uid)
        if (i < 0) return
        if (by.isEmpty() || items[i].by != by || i <= current) {
            throw IllegalArgumentException(I18n.t("remove_own_only"))
        }
        removeUid(uid)
    }

    @Synchronized
    fun moveUid(uid: String, to: Int) {
        val from = indexOf(uid)
        if (from < 0) return
        val currentUid = items.getOrNull(current)?.uid
        val item = items.removeAt(from)
        items.add(to.coerceIn(0, items.size), item)
        current = if (currentUid != null) indexOf(currentUid) else -1
        syncNext()
        saveQueue()
        changed()
        maybeRadio()
    }

    /** Clears the queue, keeping only the current video. */
    @Synchronized
    fun clearQueue() {
        snapshot()
        clearLocked()
        saveQueue()
        changed()
        maybeRadio()
    }

    private fun clearLocked() {
        val keep = items.getOrNull(current)
        items.clear()
        if (keep != null) {
            items.add(keep)
            current = 0
        } else {
            current = -1
        }
        syncNext()
    }

    // -------------------------------------------------------- repeat, shuffle

    /** Repeat mode: "off", "all" or "one". Returns the message to show. */
    fun setRepeat(mode: String): String {
        val message = Settings.set("repeat", mode)
        synchronized(this) {
            Journal.log(TAG, "repeat: ${Settings.repeat} (${items.size} videos, current ${current + 1})")
            syncNext()
            changed()
        }
        return message
    }

    /** The current song plays again: "repeat this song", or "repeat the queue" with a single song. */
    private fun repeatsSong(): Boolean = Settings.repeat == "one" || (Settings.repeat == "all" && items.size == 1)

    private var repeatSeekAt = 0L
    private var repeatSyncAt = 0L

    /**
     * Every second, while a song repeats: shortly before its end, ask the TV
     * where it really is (our position is an estimate), then just before the
     * end go back to the start. If it is missed anyway, onNowPlaying and
     * endCheck catch the TV moving on or stopping.
     */
    @Synchronized
    private fun repeatTick() {
        if (!repeatsSong() || pb.state != 1 || external || pb.duration <= 0) return
        val item = items.getOrNull(current) ?: return
        if (item.videoId != pb.videoId || now() - repeatSeekAt < 5000) return
        val left = pb.duration - pb.positionNow()
        if (left in 2.5..12.0 && now() - repeatSyncAt > 8000) {
            repeatSyncAt = now()
            lounge.command("getNowPlaying")
        }
        if (left > 2.0) return
        repeatSeekAt = now()
        Journal.log(TAG, "repeat: back to the start of the song")
        seek(0.0)
    }

    /**
     * Shuffles the upcoming songs (the current one keeps playing). Radio and
     * autoplay songs stay after the others. Can be undone.
     */
    @Synchronized
    fun shuffle(): String {
        val from = current + 1
        if (items.size - from < 2) throw IllegalArgumentException(I18n.t("nothing_to_shuffle"))
        snapshot()
        val upcoming = items.subList(from, items.size)
        val (auto, people) = upcoming.partition { it.by == RADIO || it.by == AUTOPLAY }
        val mixed = people.shuffled() + auto.shuffled()
        upcoming.clear()
        upcoming.addAll(mixed)
        syncNext()
        saveQueue()
        changed()
        return I18n.t("queue_shuffled")
    }

    // ------------------------------------------------------------ party votes

    private val skipVoters = HashSet<String>()
    private var skipVotesFor: String? = null

    /** Votes needed to skip: a majority of the guests connected now. */
    private fun skipNeeded(): Int = Party.onlineCount() / 2 + 1

    private fun skipVotes(): Int = if (skipVotesFor != null && skipVotesFor == pb.videoId) skipVoters.size else 0

    /** A guest votes to skip the current song; at a majority, the next one plays. */
    @Synchronized
    fun voteSkip(voter: String): String {
        val vid = pb.videoId ?: throw IllegalArgumentException(I18n.t("nothing_playing"))
        if (skipVotesFor != vid) {
            skipVoters.clear()
            skipVotesFor = vid
        }
        val need = skipNeeded()
        if (!skipVoters.add(voter)) return I18n.t("vote_already", skipVoters.size, need)
        Journal.log(TAG, "skip vote ${skipVoters.size}/$need")
        if (skipVoters.size >= need) {
            skipVoters.clear()
            skipVotesFor = null
            next()
            return I18n.t("vote_skipped")
        }
        changed()
        return I18n.t("vote_counted", skipVoters.size, need)
    }

    /** 👍 on an upcoming song: it moves up one place (once per person). */
    @Synchronized
    fun like(uid: String, voter: String, voterName: String): String {
        val i = indexOf(uid)
        if (i < 0) throw IllegalArgumentException(I18n.t("not_in_queue"))
        if (i <= current) throw IllegalArgumentException(I18n.t("like_upcoming_only"))
        val item = items[i]
        if (voterName.isNotEmpty() && item.by == voterName) throw IllegalArgumentException(I18n.t("like_own"))
        if (!item.likes.add(voter)) return I18n.t("like_already")
        val moved = i > current + 1 && i > 0
        if (moved) {
            items.removeAt(i)
            items.add(i - 1, item)
            syncNext()
        }
        saveQueue()
        changed()
        return I18n.t(if (moved) "like_moved" else "like_counted")
    }

    // -------------------------------------------------------------------- undo

    /** The queue just before a change that can be undone ("Undo" in the message). */
    private class Undo(
        val id: String,
        val items: List<QueueItem>,
        val current: Int,
        val playing: String?,
        val position: Double,
        val at: Long,
    )

    private var lastUndo: Undo? = null
    /** Id of the snapshot taken during this web request, for its response. */
    private val undoOut = ThreadLocal<String?>()

    private fun snapshot() {
        val u = Undo(newUid(), ArrayList(items), current, pb.videoId, pb.positionNow(), now())
        lastUndo = u
        undoOut.set(u.id)
    }

    /** The undo id of the change made by this request (then forgotten), or null. */
    fun takeUndo(): String? {
        val id = undoOut.get()
        undoOut.remove()
        return id
    }

    /**
     * Puts the queue back as it was before the last change. If that change
     * started another video, the previous one plays again where it was.
     */
    @Synchronized
    fun undo(id: String): String {
        val u = lastUndo?.takeIf { it.id == id && now() - it.at < 60_000 }
            ?: throw IllegalArgumentException(I18n.t("undo_too_late"))
        lastUndo = null
        val nowPlaying = pb.videoId
        items.clear()
        items.addAll(u.items)
        current = u.current.coerceIn(-1, items.size - 1)
        val back = items.getOrNull(current)
        when {
            back != null && u.playing == back.videoId && nowPlaying != u.playing -> playIndex(current, u.position)
            u.playing == null && nowPlaying != null && items.none { it.videoId == nowPlaying } -> {
                // Nothing played before: stop what the change started.
                lounge.command("pause")
                pb.position = pb.positionNow()
                pb.state = 2
                syncNext()
            }
            else -> {
                if (back != null && back.videoId == nowPlaying) external = false
                syncNext()
            }
        }
        Journal.log(TAG, "undo: queue put back (${items.size} videos)")
        saveQueue()
        changed()
        return I18n.t("undone")
    }

    /** "Resume my queue": after a cut, or if the TV plays something else. */
    @Synchronized
    fun resumeQueue() {
        resumeInternal()
        saveQueue()
        changed()
    }

    private fun resumeInternal() {
        if (current < 0) {
            if (items.isNotEmpty()) playIndex(0, 0.0)
            return
        }
        val item = items[current]
        val start = if (savedPosVideo == item.videoId) savedPos else 0.0
        val finished = item.duration > 0 && start > item.duration - 10
        if (finished) {
            if (current + 1 < items.size) playIndex(current + 1, 0.0)
        } else {
            playIndex(current, start)
        }
    }

    // ------------------------------------------------------------ remote control

    @Synchronized
    fun play() {
        if (pb.videoId == null && current >= 0) {
            // The TV plays nothing: restart our queue where it stopped.
            resumeQueue()
            return
        }
        maybeLaunch()
        lounge.command("play")
        pb.position = pb.positionNow()
        pb.state = 1
        pb.updatedAt = now()
        changed()
    }

    @Synchronized
    fun pause() {
        lounge.command("pause")
        pb.position = pb.positionNow()
        pb.state = 2
        pb.updatedAt = now()
        rememberPosition()
        saveQueue()
        changed()
    }

    @Synchronized
    fun togglePlay() {
        if (pb.state == 1 || pb.state == 3) pause() else play()
    }

    @Synchronized
    fun next() {
        // At the end of the queue with "repeat the queue": back to the first song.
        val n = if (current + 1 < items.size) current + 1 else if (Settings.repeat == "all" && items.isNotEmpty() && !external) 0 else -1
        if (n >= 0) {
            playIndex(n, 0.0)
            saveQueue()
            changed()
        } else if (external) {
            lounge.command("next")
        }
    }

    @Synchronized
    fun prev() {
        if (pb.positionNow() > 5 || current <= 0) {
            seek(0.0)
        } else {
            playIndex(current - 1, 0.0)
            saveQueue()
            changed()
        }
    }

    @Synchronized
    fun seek(seconds: Double) {
        val s = seconds.coerceAtLeast(0.0)
        lounge.command("seekTo", mapOf("newTime" to s.toLong().toString()))
        pb.position = s
        pb.updatedAt = now()
        changed()
    }

    @Synchronized
    fun setVolume(value: Int) {
        val v = value.coerceIn(0, 100)
        val params = linkedMapOf("volume" to v.toString())
        if (v > 0) {
            // Turning the sound up cancels "mute".
            if (pb.muted) params["muted"] = "false"
            pb.muted = false
            volBeforeMute = -1
        }
        lounge.command("setVolume", params)
        pb.volume = v
        changed()
    }

    @Synchronized
    fun volumeStep(delta: Int) {
        // When muted, "+" brings the sound back to its previous level.
        if (delta > 0 && isMuted() && volBeforeMute > 0) setVolume(volBeforeMute) else setVolume(volumeOrDefault() + delta)
    }

    @Synchronized
    fun volumeOrDefault(): Int = if (pb.volume >= 0) pb.volume else 50

    private fun isMuted(): Boolean = pb.muted || pb.volume == 0

    /**
     * "Mute" button. pyytlounge knows no command for it: set the volume to 0,
     * then back. `muted` (read in `onVolumeChanged`) is added too, without
     * knowing whether the TV honours it.
     */
    @Synchronized
    fun toggleMute() {
        if (activeTv() == null) throw IllegalArgumentException(I18n.t("no_tv"))
        if (isMuted()) {
            val back = when {
                volBeforeMute > 0 -> volBeforeMute
                pb.volume > 0 -> pb.volume
                else -> 30
            }
            lounge.command("setVolume", linkedMapOf("volume" to back.toString(), "muted" to "false"))
            pb.volume = back
            pb.muted = false
            volBeforeMute = -1
        } else {
            volBeforeMute = volumeOrDefault()
            lounge.command("setVolume", linkedMapOf("volume" to "0", "muted" to "true"))
            pb.volume = 0
            pb.muted = true
        }
        changed()
    }

    /** The TV changed its speed (its own menu): the position moves at that speed. */
    private fun applySpeed(s: Double) {
        // From now on the position moves at the new speed.
        pb.position = pb.positionNow()
        pb.updatedAt = now()
        pb.speed = s
    }

    /** TV autoplay: what it starts by itself when nothing is left. */
    @Synchronized
    fun setTvAutoplay(on: Boolean): String {
        if (activeTv() == null) throw IllegalArgumentException(I18n.t("no_tv"))
        if (pb.autoplay == "UNSUPPORTED") throw IllegalArgumentException(I18n.t("autoplay_unsupported"))
        lounge.command("setAutoplayMode", mapOf("autoplayMode" to if (on) "ENABLED" else "DISABLED"))
        pb.autoplay = if (on) "ENABLED" else "DISABLED"
        changed()
        return I18n.t(if (on) "autoplay_on" else "autoplay_off")
    }

    /** Skips the current ad (useless with YouTube Premium, but just in case). */
    @Synchronized
    fun skipAd() {
        if (!adShown()) throw IllegalArgumentException(I18n.t("no_ad"))
        lounge.command("skipAd")
    }

    private fun adShown(): Boolean = pb.ad && now() < pb.adUntil

    // --------------------------------------------------------------- TV events

    @Synchronized
    override fun onConnectionChanged(connected: Boolean) {
        loungeConnected = connected
        if (connected) {
            screenOnline = true
            nowKnown = false
        }
        changed()
    }

    @Synchronized
    override fun onTokenRefreshed(tv: Tv) {
        saveTvs()
    }

    @Synchronized
    override fun onLoungeEvent(name: String, data: JSONObject?) {
        when (name) {
            "nowPlaying" -> onNowPlaying(data)
            "onStateChange" -> onStateChange(data)
            "onSubtitlesTrackChanged" -> onCaptionsChanged(data)
            "onVolumeChanged" -> {
                data?.optString("volume")?.toIntOrNull()?.let { pb.volume = it }
                data?.optString("muted")?.let { if (it.isNotEmpty()) pb.muted = it == "true" }
                changed()
            }
            "onPlaybackSpeedChanged" -> {
                val s = data?.optString("playbackSpeed")?.toDoubleOrNull()
                if (s != null && s > 0 && s != pb.speed) {
                    applySpeed(s)
                    lounge.command("getNowPlaying") // to resync the position
                }
                changed()
            }
            "onAutoplayModeChanged" -> {
                pb.autoplay = data?.optString("autoplayMode").orEmpty()
                changed()
            }
            "autoplayUpNext" -> {
                val vid = data?.optString("videoId")?.ifEmpty { null }
                pb.upNext = vid
                if (vid != null && !metaCache.containsKey(vid)) resolveMeta(vid)
                changed()
            }
            "adPlaying", "onAdStateChange" -> onAd(name, data)
            "loungeStatus" -> {
                val was = screenOnline
                screenOnline = readDevices(data)
                if (screenOnline && !was) onScreenBack()
                changed()
            }
            "remoteConnected" -> {
                // Not confirmed by pyytlounge: handled in case it comes.
                data?.let { addRemote(it) }
                changed()
            }
            "remoteDisconnected" -> {
                data?.optString("id")?.let { remotes.remove(it) }
                changed()
            }
            "loungeScreenDisconnected" -> {
                screenOnline = false
                changed()
            }
            "loungeScreenConnected" -> {
                val was = screenOnline
                screenOnline = true
                if (!was) onScreenBack()
                changed()
            }
        }
    }

    /**
     * Reads the session's device list (`devices`, a JSON string): is the TV
     * screen there, and which other devices are linked to it?
     */
    private fun readDevices(data: JSONObject?): Boolean {
        val raw = data?.optString("devices")?.ifEmpty { null } ?: return screenOnline
        return try {
            val arr = JSONArray(raw)
            var found = false
            remotes.clear()
            for (i in 0 until arr.length()) {
                val d = arr.optJSONObject(i) ?: continue
                if (d.optString("type") == "LOUNGE_SCREEN") found = true else addRemote(d)
            }
            found
        } catch (e: Exception) {
            screenOnline
        }
    }

    private fun addRemote(d: JSONObject) {
        val id = d.optString("id")
        val type = d.optString("type")
        if (id.isEmpty() || id == deviceId || (type.isNotEmpty() && type != "REMOTE_CONTROL")) return
        val info = try {
            JSONObject(d.optString("deviceInfo"))
        } catch (e: Exception) {
            null
        }
        val model = if (info != null) "${info.optString("brand")} ${info.optString("model")}".trim() else ""
        val name = d.optString("name").ifEmpty { model }.ifEmpty { "Appareil inconnu" }
        remotes[id] = Remote(id, name, d.optString("app"))
    }

    private fun appLabel(app: String): String {
        val a = app.lowercase()
        return when {
            a.contains("ios") -> I18n.t("remote_ios")
            a.contains("android") -> I18n.t("remote_android")
            a.contains("web") || a.contains("desktop") -> I18n.t("remote_browser")
            else -> app
        }
    }

    /** Ad on the TV ("adPlaying", "onAdStateChange"). Never with YouTube Premium. */
    private fun onAd(name: String, d: JSONObject?) {
        val state = d?.optString("adState")?.toIntOrNull()
        if (state == 0 || state == -1) {
            pb.ad = false
        } else {
            pb.ad = true
            pb.adSkip = d?.optString("isSkipEnabled") == "true"
            if (name == "adPlaying") {
                val left = (d?.optString("duration")?.toDoubleOrNull() ?: 0.0) - (d?.optString("currentTime")?.toDoubleOrNull() ?: 0.0)
                pb.adUntil = now() + ((if (left > 0) left else 60.0) * 1000).toLong() + 5000
            } else {
                pb.adUntil = maxOf(pb.adUntil, now() + 15_000)
            }
        }
        changed()
    }

    private fun applyPlayback(d: JSONObject) {
        d.optString("state").toIntOrNull()?.let { pb.state = it }
        val t = d.optString("currentTime").toDoubleOrNull()
        if (t != null && !t.isNaN()) {
            pb.position = t
            pb.updatedAt = now()
        }
        val du = d.optString("duration").toDoubleOrNull()
        if (du != null && du > 0) pb.duration = du
    }

    private fun trackOurPosition() {
        val item = items.getOrNull(current) ?: return
        if (external || pb.videoId != item.videoId) return
        if (item.duration <= 0 && pb.duration > 0) item.duration = pb.duration
        savedPos = pb.position
        savedPosVideo = item.videoId
        if (now() - lastSave > 15_000) saveQueue()
    }

    private fun onNowPlaying(d: JSONObject?) {
        nowKnown = true
        val vid = d?.optString("videoId")?.ifEmpty { null }
        val prevVid = pb.videoId
        val prevState = pb.state
        val prevLeft = if (pb.duration > 0) pb.duration - pb.positionNow() else Double.MAX_VALUE
        val prevAge = now() - pb.updatedAt
        val pending = pendingVideo
        if (pending != null && vid != pending && now() < pendingUntil) {
            // Old state received just before our command was applied: ignore
            // it entirely (its position and duration are the old video's).
            changed()
            return
        }
        pendingVideo = null
        if (vid != null && vid != prevVid) {
            // Another video: don't keep the previous one's position and
            // duration until the TV gives them (the bar stayed stuck at the
            // old song's end, and that duration could even be saved for this one).
            pb.position = 0.0
            pb.updatedAt = now()
            pb.duration = knownDuration(vid)
        }
        if (d != null) {
            applyPlayback(d)
            d.optString("cpn").let { if (it.isNotEmpty()) pbCpn = it }
        }
        if (vid == null) {
            pb.videoId = null
            pb.state = -1
            changed()
            return
        }
        // The TV left the previous video by itself, at its end (its next
        // video or its autoplay), not because someone chose another one.
        val movedOn = pending == null && prevVid != null && vid != prevVid &&
            QueueGuard.leftAtEnd(prevState, prevLeft, prevAge)
        // Repeating a song but the TV went on to something else: back to the song.
        val looping = items.getOrNull(current)
        if (movedOn && looping != null && repeatsSong() && prevVid == looping.videoId) {
            Journal.log(TAG, "repeat: the TV went on to $vid, back to the song")
            playIndex(current, 0.0)
            saveQueue()
            changed()
            return
        }
        // The TV went on with its autoplay while songs are still waiting in
        // the queue (it lost our "next", or never got it): the queue comes
        // first. Without this, the app went "external" and the autoplay kept
        // playing until "Resume my queue".
        if (movedOn && items.none { it.videoId == vid }) {
            val ours = looping != null && !external && prevVid == looping.videoId
            val next = if (ours) nextIndex() else if (current + 1 < items.size) current + 1 else null
            if (next != null) {
                Journal.log(TAG, "the TV went on with its autoplay ($vid) instead of the queue: back to the queue")
                if (ours) playIndex(next, 0.0) else resumeInternal()
                saveQueue()
                changed()
                return
            }
        }
        pb.videoId = vid
        when {
            current in items.indices && items[current].videoId == vid -> external = false
            current + 1 in items.indices && items[current + 1].videoId == vid -> {
                // The TV moved to the next one by itself: move along with it.
                Journal.log(TAG, "the TV moves on to the next video of the queue")
                current++
                external = false
                tvNext = null
                syncNext()
                saveQueue()
                remember(items[current])
                maybeRadio()
            }
            else -> {
                val idx = findNear(vid)
                if (idx >= 0) {
                    current = idx
                    external = false
                    tvNext = null
                    syncNext()
                    saveQueue()
                    maybeRadio()
                } else if (vid == pb.upNext && current >= 0 && current == items.size - 1) {
                    // End of our queue: the TV goes on with autoplay. Keep this
                    // video in the queue, so that later additions play after it.
                    Journal.log(TAG, "the TV goes on with autoplay ($vid): added to the queue")
                    val meta = metaCache[vid]
                    items.add(QueueItem(newUid(), vid, meta?.title ?: "", meta?.author ?: "", meta?.duration ?: 0.0, AUTOPLAY))
                    current = items.size - 1
                    external = false
                    tvNext = null
                    pb.upNext = null
                    if (meta == null) resolveMeta(vid)
                    syncNext()
                    saveQueue()
                    remember(items[current])
                    maybeRadio()
                } else {
                    if (!external) Journal.log(TAG, "the TV plays a video outside the queue ($vid)")
                    external = true
                    if (!metaCache.containsKey(vid)) resolveMeta(vid)
                }
            }
        }
        trackOurPosition()
        changed()
    }

    /** Duration of a video if we already know it (queue or search), otherwise 0. */
    private fun knownDuration(videoId: String): Double =
        items.firstOrNull { it.videoId == videoId && it.duration > 0 }?.duration
            ?: metaCache[videoId]?.duration?.takeIf { it > 0 }
            ?: 0.0

    /**
     * Every second: while playing, if the TV has said nothing for a minute,
     * ask where it really is. Our position is an estimate, and the TV doesn't
     * always report everything (pauses to load, its own skips…).
     */
    @Synchronized
    private fun posTick() {
        if (pb.state != 1 || !loungeConnected || !screenOnline || pendingVideo != null) return
        if (now() - pb.updatedAt < 60_000 || now() - posAskAt < 60_000) return
        posAskAt = now()
        lounge.command("getNowPlaying")
    }

    private fun findNear(videoId: String): Int {
        if (items.isEmpty()) return -1
        val start = current.coerceAtLeast(0)
        for (d in 0 until items.size) {
            val after = start + d
            if (after < items.size && items[after].videoId == videoId) return after
            val before = start - d
            if (d > 0 && before >= 0 && items[before].videoId == videoId) return before
        }
        return -1
    }

    private fun onStateChange(d: JSONObject?) {
        if (d == null) return
        val cpn = d.optString("cpn")
        if (pendingVideo != null && now() < pendingUntil) {
            // Our video is starting: a state of the old one (same playback id,
            // or "ended") would put its position on the bar, and "ended" could
            // even make endCheck skip the new song.
            if ((cpn.isNotEmpty() && cpn == pbCpn) || d.optString("state") == "0") {
                Journal.log(TAG, "old state ignored (the new video is starting)")
                return
            }
        }
        if (cpn.isNotEmpty()) pbCpn = cpn
        val previous = pb.state
        applyPlayback(d)
        if (pb.state == 1) pb.ad = false // the video is back: no more ad
        trackOurPosition()
        if (pb.state == 0 && previous != 0) {
            val vid = pb.videoId
            timer.schedule(Runnable { endCheck(vid) }, if (Settings.repeat == "off") 3L else 1L, TimeUnit.SECONDS)
        }
        changed()
    }

    /** Safety net: if the TV stays stopped at the end of a video, start the next one. */
    @Synchronized
    private fun endCheck(videoId: String?) {
        if (pb.state != 0 || pb.videoId != videoId) return
        if (external) {
            // A video from outside the queue ended and songs are waiting: back to the queue.
            if (current + 1 < items.size) {
                Journal.log(TAG, "a video outside the queue ended: back to the queue")
                resumeInternal()
                saveQueue()
                changed()
            }
            return
        }
        val ours = current in items.indices && items[current].videoId == videoId
        val next = if (ours && repeatsSong()) current else if (ours) nextIndex() else null
        if (next != null && Settings.repeat != "off") Journal.log(TAG, "repeat: the TV stopped, playing item ${next + 1} again")
        if (next != null) {
            playIndex(next, 0.0)
            saveQueue()
            changed()
        } else {
            maybeRadio()
        }
    }

    // ----------------------------------------------------------------- display

    @Synchronized
    fun nowInfo(): NowInfo = nowInfoLocked()

    private fun nowInfoLocked(): NowInfo {
        val vid = pb.videoId
        val item = if (!external && current in items.indices && (vid == null || items[current].videoId == vid)) {
            items[current]
        } else {
            null
        }
        val shownId = vid ?: item?.videoId
        val meta = if (shownId != null) metaCache[shownId] else null
        val title = item?.title?.ifEmpty { null } ?: meta?.title ?: if (shownId != null) I18n.t("youtube_video") else I18n.t("nothing_playing")
        val author = item?.author?.ifEmpty { null } ?: meta?.author ?: ""
        val tv = activeTv()
        val status = when {
            tv == null -> I18n.t("no_tv")
            !loungeConnected -> I18n.t("connecting_to", tv.name)
            !screenOnline -> I18n.t("youtube_closed_on", tv.name)
            else -> tv.name
        }
        val duration = if (pb.duration > 0) pb.duration else (item?.duration ?: 0.0)
        val live = tv != null && loungeConnected && screenOnline && !pb.isStale()
        return NowInfo(
            shownId,
            title,
            author,
            duration,
            pb.positionNow(),
            // For the lock screen and the volume buttons: only say "playing" if
            // the TV is really there (otherwise Android would keep the volume
            // for us while nothing plays).
            live && pb.state == 1,
            live && pb.state == 3,
            tv != null,
            status,
            pb.speed,
        )
    }

    /** Thumbnail colour of a video; computed in the background the 1st time. */
    private fun colorFor(videoId: String?): String {
        if (videoId == null) return ""
        colors[videoId]?.let { return it }
        if (colorLoading.add(videoId)) {
            background.execute {
                val c = try {
                    ThumbColor.fetch(http, videoId)
                } catch (e: Exception) {
                    null
                }
                synchronized(Core) {
                    colorLoading.remove(videoId)
                    colors[videoId] = if (c != null) String.format(Locale.ROOT, "#%06x", c and 0xFFFFFF) else ""
                    changed()
                }
            }
        }
        return ""
    }

    /** What the TV will start by itself at the end of the queue (autoplay), if anything. */
    private fun upNextJson(): Any {
        val vid = pb.upNext ?: return JSONObject.NULL
        if (pb.autoplay == "DISABLED" || pb.autoplay == "UNSUPPORTED") return JSONObject.NULL
        val meta = metaCache[vid]
        return JSONObject().put("videoId", vid).put("title", meta?.title ?: "").put("author", meta?.author ?: "")
    }

    /** The full state, sent to the interface (polled every second). */
    @Synchronized
    fun stateJson(): JSONObject {
        val o = JSONObject()
        o.put("v", version)
        val tv = activeTv()
        if (tv == null) {
            o.put("tv", JSONObject.NULL)
        } else {
            o.put(
                "tv",
                JSONObject()
                    .put("screenId", tv.screenId)
                    .put("name", tv.name)
                    .put("connected", loungeConnected)
                    .put("online", screenOnline)
                    .put("dial", tv.dialUrl ?: ""),
            )
        }
        val list = JSONArray()
        for (t in tvs) {
            list.put(JSONObject().put("screenId", t.screenId).put("name", t.name).put("active", t.screenId == activeId))
        }
        o.put("tvs", list)
        val info = nowInfoLocked()
        val curItem = items.getOrNull(current)?.takeIf { !external && it.videoId == info.videoId }
        o.put(
            "pb",
            JSONObject()
                .put("videoId", pb.videoId ?: "")
                .put("state", pb.state)
                .put("pos", safe(info.position))
                .put("dur", safe(info.duration))
                .put("vol", pb.volume)
                .put("known", nowKnown)
                .put("cc", pb.captions)
                .put("ccName", pb.captionsName)
                .put("muted", pb.muted)
                .put("speed", pb.speed)
                .put("autoplay", pb.autoplay)
                .put("upNext", upNextJson())
                .put("ad", adShown())
                .put("adSkip", adShown() && pb.adSkip),
        )
        val others = JSONArray()
        for (r in remotes.values) others.put(JSONObject().put("name", r.name).put("app", appLabel(r.app)))
        o.put("remotes", others)
        o.put(
            "now",
            JSONObject()
                .put("videoId", info.videoId ?: "")
                .put("title", info.title)
                .put("author", info.author)
                .put("by", curItem?.by ?: "")
                .put("external", external)
                .put("color", colorFor(info.videoId)),
        )
        val queue = JSONArray()
        for (item in items) queue.put(item.toJson())
        o.put("queue", JSONObject().put("current", current).put("items", queue))
        o.put("canResume", loungeConnected && nowKnown && pb.videoId == null && current >= 0 && !external)
        o.put("repeat", Settings.repeat)
        o.put("votes", JSONObject().put("skip", skipVotes()).put("need", skipNeeded()))
        return o
    }
}
