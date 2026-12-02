package fr.lnkhey.ytubelink.youtube

import okhttp3.OkHttpClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.TimeUnit

/**
 * Tests of the YouTube part. The "network" ones really query YouTube and
 * SponsorBlock: they check that their answers are still understood (YouTube
 * often changes its format). Run them on a computer.
 */
class YouTubeDataTest {
    private val http = OkHttpClient.Builder().readTimeout(30, TimeUnit.SECONDS).build()

    @Test
    fun links() {
        assertEquals("kJQP7kiw5Fk", YouTubeData.extractVideoId("https://www.youtube.com/watch?v=kJQP7kiw5Fk&list=PLx"))
        assertEquals("kJQP7kiw5Fk", YouTubeData.extractVideoId("https://youtu.be/kJQP7kiw5Fk?si=abc"))
        assertNull(YouTubeData.extractVideoId("https://youtube.com/playlist?list=PLFgquLnL59alCl_2TQvOiD5Vgm1hCaGSI"))
        assertEquals(
            "PLFgquLnL59alCl_2TQvOiD5Vgm1hCaGSI",
            YouTubeData.extractPlaylistId("https://youtube.com/playlist?list=PLFgquLnL59alCl_2TQvOiD5Vgm1hCaGSI&si=xyz"),
        )
        assertEquals("RDkJQP7kiw5Fk", YouTubeData.extractPlaylistId("https://m.youtube.com/watch?v=kJQP7kiw5Fk&list=RDkJQP7kiw5Fk"))
        assertNull(YouTubeData.extractPlaylistId("https://youtu.be/kJQP7kiw5Fk"))
    }

    @Test
    fun sponsorBlockParse() {
        val json = """[{"videoID":"aaaaaaaaaaa","segments":[{"category":"music_offtopic","actionType":"skip","segment":[0,5]}]},
            {"videoID":"kJQP7kiw5Fk","segments":[{"category":"music_offtopic","actionType":"skip","segment":[249.4,281.5]},
            {"category":"music_offtopic","actionType":"skip","segment":[0,21.8]},
            {"category":"music_offtopic","actionType":"mute","segment":[30,40]},
            {"category":"sponsor","actionType":"skip","segment":[50,60]}]}]"""
        val segs = SponsorBlock.parse(json, "kJQP7kiw5Fk")
        assertEquals(2, segs.size)
        assertEquals(0.0, segs[0].start, 0.01)
        assertEquals(21.8, segs[0].end, 0.01)
        assertEquals(249.4, segs[1].start, 0.01)
    }

    @Test
    fun networkSearch() {
        val r = YouTubeData.search(http, "daft punk around the world")
        println("search: ${r.size} results, 1st = ${r.firstOrNull()?.title}")
        assertTrue(r.size >= 5)
        assertTrue(r.all { it.videoId.length == 11 && it.title.isNotEmpty() })
        // Daft Punk has an official artist channel: "music note" badge.
        println("search badges: ${r.take(6).map { it.badge.ifEmpty { "-" } }}")
        assertTrue(r.any { it.badge == "artist" })
    }

    @Test
    fun networkSearchNextPage() {
        val first = YouTubeData.searchPage(http, "daft punk", null)
        assertTrue(first.next != null)
        val second = YouTubeData.searchPage(http, "", first.next)
        println("search page 2: ${second.results.size} results, 1st = ${second.results.firstOrNull()?.title}")
        assertTrue(second.results.size >= 5)
        assertTrue(second.results.any { r -> first.results.none { it.videoId == r.videoId } })
    }

    @Test
    fun networkCaptions() {
        // Despacito: many subtitle languages.
        val tracks = YouTubeData.captionTracks(http, "kJQP7kiw5Fk")
        println("subtitles: ${tracks.size} tracks, ${tracks.take(5).map { it.code + "=" + it.name }}")
        assertTrue(tracks.isNotEmpty())
        assertTrue(YouTubeData.pickCaption(tracks, listOf("en")) != null)
    }

    @Test
    fun suggestionsParse() {
        val body = """["daft pu",["daft punk","Daft Punk"," daft punk get lucky ",""],[],{"google:suggestsubtypes":[[512]]}]"""
        assertEquals(listOf("daft punk", "daft punk get lucky"), YouTubeData.parseSuggestions(body))
    }

    @Test
    fun networkSuggest() {
        val r = YouTubeData.suggest(http, "daft pu")
        println("suggestions: $r")
        assertTrue(r.size >= 3)
        assertTrue(r.all { it.startsWith("daft", ignoreCase = true) })
        // Accents must arrive intact (UTF-8).
        val fr = YouTubeData.suggest(http, "émi")
        println("accented suggestions: $fr")
        assertTrue(fr.any { it.contains('é') })
    }

    @Test
    fun networkVerifiedBadge() {
        val r = YouTubeData.search(http, "linus tech tips")
        println("badges (tech channel): ${r.take(6).map { it.badge.ifEmpty { "-" } }}")
        assertTrue(r.any { it.badge == "verified" })
    }

    @Test
    fun networkRelated() {
        val r = YouTubeData.related(http, "kJQP7kiw5Fk")
        println("related: ${r.size}, e.g. ${r.take(3).map { "${it.title} (${it.duration.toInt()} s)" }}")
        assertTrue(r.size >= 5)
        assertTrue(r.none { it.videoId == "kJQP7kiw5Fk" })
        assertTrue(r.count { it.duration in 60.0..900.0 } >= 3)
        println("related badges: ${r.take(6).map { it.badge.ifEmpty { "-" } }}")
        assertTrue(r.any { it.badge.isNotEmpty() })
    }

    @Test
    fun networkPlaylist() {
        // Public playlist of more than 100 videos: also checks the next page.
        val r = YouTubeData.playlist(http, "PLFgquLnL59alCl_2TQvOiD5Vgm1hCaGSI")
        println("playlist: ${r.size} videos, 1st = ${r.firstOrNull()?.title} / ${r.firstOrNull()?.author}")
        assertTrue(r.size > 100)
        assertEquals(r.size, r.map { it.videoId }.toSet().size)
        assertTrue(r.first().author.isNotEmpty())
    }

    @Test
    fun networkSongRadio() {
        val r = YouTubeData.mix(http, "kJQP7kiw5Fk")
        println("song radio: ${r.size} videos, e.g. ${r.take(4).map { it.title }}")
        assertTrue(r.count { it.videoId != "kJQP7kiw5Fk" } >= 10)
        assertTrue(r.all { it.title.isNotEmpty() })
    }

    @Test
    fun networkMix() {
        val r = YouTubeData.playlist(http, "RDkJQP7kiw5Fk")
        println("mix: ${r.size} videos, e.g. ${r.take(3).map { it.title }}")
        assertTrue(r.size >= 10)
    }

    @Test
    fun networkSponsorBlock() {
        val segs = SponsorBlock.segments(http, "kJQP7kiw5Fk")
        println("SponsorBlock Despacito: ${segs.map { "${it.start.toInt()}-${it.end.toInt()} s" }}")
        assertTrue(segs.isNotEmpty())
        assertTrue(segs.first().start < 5)
    }
}
