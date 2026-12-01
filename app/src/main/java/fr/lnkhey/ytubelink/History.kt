package fr.lnkhey.ytubelink

import fr.lnkhey.ytubelink.youtube.VideoMeta
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * Recently played videos (most recent first), kept in history.json even when
 * the queue is cleared. Also feeds the radio mode, so it avoids repeats
 * after a restart.
 */
object History {
    private const val MAX = 100

    class Entry(val videoId: String, var title: String, var author: String, var duration: Double, val at: Long)

    private val entries = ArrayList<Entry>()
    private var file: File? = null

    @Synchronized
    fun load(f: File) {
        file = f
        entries.clear()
        val arr = Store.read(f)?.optJSONArray("items") ?: return
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val id = o.optString("videoId")
            if (id.length != 11) continue
            entries.add(Entry(id, o.optString("title"), o.optString("author"), o.optDouble("dur", 0.0), o.optLong("at")))
        }
    }

    private fun save() {
        val arr = JSONArray()
        for (e in entries) {
            arr.put(
                JSONObject().put("videoId", e.videoId).put("title", e.title).put("author", e.author)
                    .put("dur", Core.safe(e.duration)).put("at", e.at),
            )
        }
        file?.let { Store.write(it, JSONObject().put("items", arr)) }
    }

    /** A video starts: it moves to the top of the list. */
    @Synchronized
    fun add(item: QueueItem) {
        entries.removeAll { it.videoId == item.videoId }
        entries.add(0, Entry(item.videoId, item.title, item.author, item.duration, System.currentTimeMillis()))
        while (entries.size > MAX) entries.removeAt(entries.size - 1)
        save()
    }

    /** The title of a video arrived after it started. */
    @Synchronized
    fun fill(videoId: String, meta: VideoMeta) {
        var touched = false
        for (e in entries) {
            if (e.videoId != videoId) continue
            if (e.title.isEmpty()) { e.title = meta.title; touched = true }
            if (e.author.isEmpty()) { e.author = meta.author; touched = true }
        }
        if (touched) save()
    }

    @Synchronized
    fun clear() {
        entries.clear()
        save()
    }

    /** Video IDs, oldest first. */
    @Synchronized
    fun ids(): List<String> = entries.map { it.videoId }.reversed()

    @Synchronized
    fun toJson(): JSONArray {
        val arr = JSONArray()
        for (e in entries) {
            arr.put(
                JSONObject().put("videoId", e.videoId).put("title", e.title).put("author", e.author)
                    .put("dur", Core.safe(e.duration)).put("at", e.at),
            )
        }
        return arr
    }
}
