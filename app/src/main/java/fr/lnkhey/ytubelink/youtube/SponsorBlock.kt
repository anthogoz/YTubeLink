package fr.lnkhey.ytubelink.youtube

import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import java.security.MessageDigest

/**
 * SponsorBlock, "music_offtopic" category: the non-music parts of music
 * videos (spoken intro, closing sketch…). The API is queried with only the
 * first 4 characters of the ID's hash: the server doesn't know exactly which
 * video is being watched.
 */
object SponsorBlock {
    private const val API = "https://sponsor.ajay.app/api/skipSegments/"
    const val CATEGORY = "music_offtopic"

    class Segment(val start: Double, val end: Double)

    private val cache = object : LinkedHashMap<String, List<Segment>>(64, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, List<Segment>>?) = size > 200
    }

    @Synchronized
    fun cached(videoId: String): List<Segment>? = cache[videoId]

    /** Segments to skip (empty list if none). Network call: never under a lock. */
    fun segments(http: OkHttpClient, videoId: String): List<Segment> {
        cached(videoId)?.let { return it }
        val prefix = sha256(videoId).substring(0, 4)
        val url = (API + prefix).toHttpUrl().newBuilder()
            .addQueryParameter("categories", "[\"$CATEGORY\"]")
            .build()
        val req = Request.Builder().url(url).header("User-Agent", "YTubeLink").build()
        val list = http.newCall(req).execute().use { resp ->
            when {
                resp.code == 404 -> emptyList() // no known video with this prefix
                !resp.isSuccessful -> return emptyList() // we'll try again later
                else -> parse(resp.body?.string() ?: "[]", videoId)
            }
        }
        synchronized(this) { cache[videoId] = list }
        return list
    }

    fun parse(json: String, videoId: String): List<Segment> {
        val out = ArrayList<Segment>()
        val arr = JSONArray(json)
        for (i in 0 until arr.length()) {
            val v = arr.optJSONObject(i) ?: continue
            if (v.optString("videoID") != videoId) continue
            val segs = v.optJSONArray("segments") ?: continue
            for (j in 0 until segs.length()) {
                val s = segs.optJSONObject(j) ?: continue
                if (s.optString("category") != CATEGORY) continue
                if (s.optString("actionType", "skip") != "skip") continue
                val range = s.optJSONArray("segment") ?: continue
                val start = range.optDouble(0, -1.0)
                val end = range.optDouble(1, -1.0)
                if (start >= 0 && end - start >= 1.0) out.add(Segment(start, end))
            }
        }
        out.sortBy { it.start }
        return out
    }

    private fun sha256(text: String): String =
        MessageDigest.getInstance("SHA-256").digest(text.toByteArray()).joinToString("") { "%02x".format(it) }
}
