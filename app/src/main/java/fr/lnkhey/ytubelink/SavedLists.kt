package fr.lnkhey.ytubelink

import fr.lnkhey.ytubelink.youtube.SearchResult
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/** Playlists saved in the app ("Saturday party", "Chill"…), in playlists.json. */
object SavedLists {
    class SavedList(val id: String, val name: String, val videos: List<SearchResult>, val savedAt: Long)

    private val lists = ArrayList<SavedList>()
    private var file: File? = null

    @Synchronized
    fun load(f: File) {
        file = f
        lists.clear()
        val arr = Store.read(f)?.optJSONArray("lists") ?: return
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val vids = ArrayList<SearchResult>()
            val va = o.optJSONArray("videos") ?: JSONArray()
            for (j in 0 until va.length()) {
                val v = va.optJSONObject(j) ?: continue
                val id = v.optString("videoId")
                if (id.length == 11) vids.add(SearchResult(id, v.optString("title"), v.optString("author"), v.optDouble("dur", 0.0)))
            }
            lists.add(SavedList(o.optString("id").ifEmpty { Core.newUid() }, o.optString("name"), vids, o.optLong("savedAt")))
        }
    }

    private fun save() {
        val arr = JSONArray()
        for (l in lists) {
            val va = JSONArray()
            for (v in l.videos) va.put(v.toJson())
            arr.put(JSONObject().put("id", l.id).put("name", l.name).put("savedAt", l.savedAt).put("videos", va))
        }
        file?.let { Store.write(it, JSONObject().put("lists", arr)) }
    }

    /** Saves a playlist (or replaces it, if the name already exists). */
    @Synchronized
    fun put(name: String, videos: List<SearchResult>): String {
        val clean = name.filter { !it.isISOControl() }.trim().take(40)
        if (clean.isEmpty()) throw IllegalArgumentException(I18n.t("playlist_name_needed"))
        if (videos.isEmpty()) throw IllegalArgumentException(I18n.t("queue_empty_nothing_to_save"))
        val old = lists.indexOfFirst { it.name.equals(clean, ignoreCase = true) }
        val entry = SavedList(if (old >= 0) lists[old].id else Core.newUid(), clean, videos, System.currentTimeMillis())
        if (old >= 0) lists[old] = entry else lists.add(0, entry)
        save()
        return I18n.t(if (old >= 0) "playlist_updated" else "playlist_saved", clean, videos.size)
    }

    @Synchronized
    fun get(id: String): SavedList? = lists.firstOrNull { it.id == id }

    @Synchronized
    fun remove(id: String) {
        if (lists.removeAll { it.id == id }) save()
    }

    @Synchronized
    fun toJson(): JSONArray {
        val arr = JSONArray()
        for (l in lists) arr.put(JSONObject().put("id", l.id).put("name", l.name).put("count", l.videos.size).put("savedAt", l.savedAt))
        return arr
    }
}
