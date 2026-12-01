package fr.lnkhey.ytubelink

import fr.lnkhey.ytubelink.youtube.CaptionTrack
import fr.lnkhey.ytubelink.youtube.YouTubeData
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** Update check (GitHub release reading) and subtitle language choice. */
class UpdatesTest {
    @Test
    fun readsTheApkOfARelease() {
        val o = JSONObject(
            """{"tag_name":"v0.1.18","html_url":"https://github.com/anthogoz/YTubeLink/releases/tag/v0.1.18",
            "assets":[{"name":"YTubeLink-0.1.18.apk",
            "browser_download_url":"https://github.com/anthogoz/YTubeLink/releases/download/v0.1.18/YTubeLink-0.1.18.apk"}]}""",
        )
        val r = Updates.parse(o)!!
        assertEquals("0.1.18", r.version)
        assertEquals(18L, r.code)
        assertEquals("https://github.com/anthogoz/YTubeLink/releases/download/v0.1.18/YTubeLink-0.1.18.apk", r.url)
    }

    @Test
    fun refusesLinksOutsideTheProject() {
        val o = JSONObject(
            """{"tag_name":"v0.1.18","html_url":"https://example.com/x",
            "assets":[{"name":"a.apk","browser_download_url":"https://example.com/a.apk"}]}""",
        )
        assertNull(Updates.parse(o))
        assertNull(Updates.parse(JSONObject("""{"tag_name":"latest"}""")))
    }

    private val tracks = listOf(
        CaptionTrack("en", "English", false),
        CaptionTrack("fr", "French (auto-generated)", true),
        CaptionTrack("fr-FR", "French", false),
        CaptionTrack("es", "Spanish", false),
    )

    @Test
    fun picksTheWantedLanguageRealTrackFirst() {
        assertEquals("fr-FR", YouTubeData.pickCaption(tracks, listOf("fr", "en"))?.code)
        assertEquals("es", YouTubeData.pickCaption(tracks, listOf("es-ES"))?.code)
    }

    @Test
    fun fallsBackToTheFirstRealTrack() {
        assertEquals("en", YouTubeData.pickCaption(tracks, listOf("de"))?.code)
        assertEquals("fr", YouTubeData.pickCaption(listOf(CaptionTrack("fr", "auto", true)), listOf("de"))?.code)
        assertNull(YouTubeData.pickCaption(emptyList(), listOf("fr")))
    }
}
