package fr.lnkhey.ytubelink

import android.app.PendingIntent
import android.content.Intent
import android.graphics.drawable.Icon
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService

/**
 * Quick Settings tile (the panel pulled down from the top of the screen):
 * play / pause on the TV without opening the app. Shows the current song.
 */
class PlayTile : TileService() {
    private val main = Handler(Looper.getMainLooper())
    private val refresher = Runnable { refresh() }
    private val coreListener: () -> Unit = {
        main.removeCallbacks(refresher)
        main.postDelayed(refresher, 150)
    }

    override fun onStartListening() {
        super.onStartListening()
        Core.init(this)
        Core.addListener(coreListener)
        refresh()
    }

    override fun onStopListening() {
        Core.removeListener(coreListener)
        main.removeCallbacks(refresher)
        super.onStopListening()
    }

    override fun onClick() {
        super.onClick()
        if (!Core.hasTv()) {
            openApp()
            return
        }
        Core.ensureLounge()
        PlaybackService.start(this)
        try {
            Core.togglePlay()
        } catch (e: Exception) {
            Journal.log("YTL.Tile", "toggle: ${e.message}")
        }
        refresh()
    }

    private fun openApp() {
        val intent = Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        if (Build.VERSION.SDK_INT >= 34) {
            startActivityAndCollapse(
                PendingIntent.getActivity(this, 0, intent, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT),
            )
        } else {
            @Suppress("DEPRECATION")
            startActivityAndCollapse(intent)
        }
    }

    private fun refresh() {
        val tile = qsTile ?: return
        val info = Core.nowInfo()
        val active = info.playing || info.buffering
        tile.state = when {
            !info.hasTv -> Tile.STATE_INACTIVE
            active -> Tile.STATE_ACTIVE
            else -> Tile.STATE_INACTIVE
        }
        tile.icon = Icon.createWithResource(this, if (active) R.drawable.ic_pause else R.drawable.ic_play)
        val hasVideo = info.videoId != null
        tile.label = if (info.hasTv && hasVideo) info.title else getString(R.string.tile_label)
        if (Build.VERSION.SDK_INT >= 29) {
            tile.subtitle = when {
                !info.hasTv -> I18n.t("no_tv")
                active -> I18n.t("tile_playing")
                hasVideo -> I18n.t("tile_paused")
                else -> info.status
            }
        }
        tile.contentDescription = getString(R.string.tile_label)
        tile.updateTile()
    }
}
