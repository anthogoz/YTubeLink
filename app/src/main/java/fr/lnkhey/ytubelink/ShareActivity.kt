package fr.lnkhey.ytubelink

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.widget.Toast
import fr.lnkhey.ytubelink.youtube.YouTubeData

/**
 * Receives a shared link (from the YouTube app for instance) and sends it to
 * the queue, without opening the app. Three entries appear in the Share
 * menu: play now, play next, at the end.
 */
class ShareActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Core.init(this)
        val received = intent
        val text = received?.getStringExtra(Intent.EXTRA_TEXT) ?: received?.dataString ?: ""
        val component = received?.component?.className ?: ""
        val mode = when {
            component.endsWith("ShareNow") -> "now"
            component.endsWith("ShareEnd") -> "end"
            else -> "next"
        }
        val videoId = YouTubeData.extractVideoId(text)
        val listId = if (videoId == null) YouTubeData.extractPlaylistId(text) else null
        when {
            videoId == null && listId == null -> toast(I18n.t("link_not_recognized"))
            !Core.hasTv() -> {
                toast(I18n.t("pair_tv_first"))
                startActivity(Intent(this, MainActivity::class.java))
            }
            videoId != null -> {
                Core.ensureLounge()
                PlaybackService.start(this)
                toast(Core.addVideo(videoId, mode, null))
            }
            else -> {
                // Shared playlist: read it in the background (network call).
                Core.ensureLounge()
                PlaybackService.start(this)
                toast(I18n.t("importing_playlist"))
                val app = applicationContext
                val main = Handler(Looper.getMainLooper())
                Thread({
                    val message = try {
                        Core.addMany(Core.fetchPlaylist(listId!!), mode, "")
                    } catch (e: Exception) {
                        I18n.t("import_failed", e.message ?: "")
                    }
                    main.post { Toast.makeText(app, message, Toast.LENGTH_LONG).show() }
                }, "playlist-import").start()
            }
        }
        finish()
    }

    private fun toast(message: String) {
        Toast.makeText(applicationContext, message, Toast.LENGTH_SHORT).show()
    }
}
