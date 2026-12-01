package fr.lnkhey.ytubelink

import android.app.KeyguardManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.drawable.Icon
import android.media.AudioAttributes
import android.media.MediaMetadata
import android.media.VolumeProvider
import android.media.session.MediaSession
import android.media.session.PlaybackState
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.util.Log
import okhttp3.Request

/**
 * Foreground service: keeps the app alive while the phone is locked, shows the
 * controls on the lock screen (MediaSession) and lets the phone's volume
 * buttons control the TV while the phone is locked. Unlocked, in another app,
 * the buttons control the phone (in the open app, MainActivity sends them to
 * the TV).
 */
class PlaybackService : Service() {
    companion object {
        private const val TAG = "YTL.Service"
        private const val CHANNEL = "playback"
        private const val NOTIF_ID = 42
        const val ACTION_TOGGLE = "fr.lnkhey.ytubelink.TOGGLE"
        const val ACTION_NEXT = "fr.lnkhey.ytubelink.NEXT"
        const val ACTION_PREV = "fr.lnkhey.ytubelink.PREV"
        const val ACTION_QUIT = "fr.lnkhey.ytubelink.QUIT"

        fun start(ctx: Context) {
            try {
                ctx.startForegroundService(Intent(ctx, PlaybackService::class.java))
            } catch (e: Exception) {
                Log.w(TAG, "service start: ${e.message}")
            }
        }
    }

    private val main = Handler(Looper.getMainLooper())
    private lateinit var session: MediaSession
    private lateinit var volumeProvider: VolumeProvider
    private var wakeLock: PowerManager.WakeLock? = null
    private var artId: String? = null
    private var art: Bitmap? = null
    private var stopped = false
    private var remoteVolume: Boolean? = null // do the volume buttons go to the TV?
    private val screenReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            updateVolumeRouting()
        }
    }
    private val refresher = Runnable { refresh() }
    private val coreListener: () -> Unit = {
        main.removeCallbacks(refresher)
        main.postDelayed(refresher, 120)
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        Core.init(this)
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val channel = NotificationChannel(CHANNEL, I18n.t("notif_channel"), NotificationManager.IMPORTANCE_LOW)
        channel.setShowBadge(false)
        nm.createNotificationChannel(channel)

        session = MediaSession(this, "YTubeLink")
        session.setCallback(object : MediaSession.Callback() {
            override fun onPlay() {
                Core.play()
            }

            override fun onPause() {
                Core.pause()
            }

            override fun onSkipToNext() {
                Core.next()
            }

            override fun onSkipToPrevious() {
                Core.prev()
            }

            override fun onSeekTo(pos: Long) {
                Core.seek(pos / 1000.0)
            }

            override fun onStop() {
                Core.pause()
            }
        })
        volumeProvider = object : VolumeProvider(VolumeProvider.VOLUME_CONTROL_ABSOLUTE, 100, Core.volumeOrDefault()) {
            override fun onSetVolumeTo(volume: Int) {
                Core.setVolume(volume)
                currentVolume = volume.coerceIn(0, 100)
            }

            override fun onAdjustVolume(direction: Int) {
                if (direction != 0) {
                    Core.volumeStep(direction * 5)
                    currentVolume = Core.volumeOrDefault()
                }
            }
        }
        updateVolumeRouting()
        // Screen off, on, unlocked: check again where the volume buttons go.
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_SCREEN_OFF)
            addAction(Intent.ACTION_SCREEN_ON)
            addAction(Intent.ACTION_USER_PRESENT)
        }
        if (Build.VERSION.SDK_INT >= 33) {
            registerReceiver(screenReceiver, filter, Context.RECEIVER_NOT_EXPORTED)
        } else {
            registerReceiver(screenReceiver, filter)
        }
        session.setSessionActivity(openAppIntent())
        session.isActive = true
        goForeground()
        Core.addListener(coreListener)
        refresh()
    }

    /**
     * Phone locked (or screen off): the volume buttons control the TV.
     * Unlocked: they control the phone, as usual, so that other apps keep
     * their volume.
     */
    private fun updateVolumeRouting() {
        val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
        val km = getSystemService(Context.KEYGUARD_SERVICE) as KeyguardManager
        val locked = !pm.isInteractive || km.isKeyguardLocked
        if (remoteVolume == locked) return
        remoteVolume = locked
        if (locked) {
            session.setPlaybackToRemote(volumeProvider)
        } else {
            session.setPlaybackToLocal(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                    .build(),
            )
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_TOGGLE -> Core.togglePlay()
            ACTION_NEXT -> Core.next()
            ACTION_PREV -> Core.prev()
            ACTION_QUIT -> {
                quit()
                return START_NOT_STICKY
            }
        }
        stopped = false
        goForeground()
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        Core.removeListener(coreListener)
        main.removeCallbacks(refresher)
        try {
            unregisterReceiver(screenReceiver)
        } catch (e: Exception) {
            // already removed
        }
        releaseWake()
        try {
            session.release()
        } catch (e: Exception) {
            // already released
        }
        super.onDestroy()
    }

    private fun quit() {
        stopped = true
        Core.removeListener(coreListener)
        Core.shutdown()
        releaseWake()
        session.isActive = false
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    private fun goForeground() {
        if (stopped) return
        val notification = buildNotification(Core.nowInfo())
        try {
            if (Build.VERSION.SDK_INT >= 29) {
                startForeground(NOTIF_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK)
            } else {
                startForeground(NOTIF_ID, notification)
            }
        } catch (e: Exception) {
            Log.w(TAG, "premier plan : ${e.message}")
        }
    }

    private fun openAppIntent(): PendingIntent = PendingIntent.getActivity(
        this,
        1,
        // Notification and lock screen: open the app on the player.
        Intent(this, MainActivity::class.java).putExtra(MainActivity.EXTRA_OPEN, "player"),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )

    private fun action(icon: Int, title: String, act: String, requestCode: Int): Notification.Action {
        val pi = PendingIntent.getService(
            this,
            requestCode,
            Intent(this, PlaybackService::class.java).setAction(act),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        return Notification.Action.Builder(Icon.createWithResource(this, icon), title, pi).build()
    }

    private fun buildNotification(info: Core.NowInfo): Notification {
        val busy = info.playing || info.buffering
        val subtitle = if (info.author.isNotEmpty()) "${info.author} · ${info.status}" else info.status
        val builder = Notification.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_notif)
            .setContentTitle(info.title)
            .setContentText(subtitle)
            .setContentIntent(openAppIntent())
            .setOngoing(true)
            .setShowWhen(false)
            .setOnlyAlertOnce(true)
            .setVisibility(Notification.VISIBILITY_PUBLIC)
            .addAction(action(R.drawable.ic_prev, I18n.t("previous"), ACTION_PREV, 2))
            .addAction(action(if (busy) R.drawable.ic_pause else R.drawable.ic_play, I18n.t(if (busy) "pause" else "play"), ACTION_TOGGLE, 3))
            .addAction(action(R.drawable.ic_next, I18n.t("next"), ACTION_NEXT, 4))
            .addAction(action(R.drawable.ic_close, I18n.t("quit"), ACTION_QUIT, 5))
            .setStyle(Notification.MediaStyle().setMediaSession(session.sessionToken).setShowActionsInCompactView(0, 1, 2))
        val picture = art
        if (picture != null && info.videoId != null && info.videoId == artId) builder.setLargeIcon(picture)
        return builder.build()
    }

    private fun refresh() {
        main.removeCallbacks(refresher)
        if (stopped) return
        updateVolumeRouting()
        val info = Core.nowInfo()
        val videoId = info.videoId

        val metadata = MediaMetadata.Builder()
            .putString(MediaMetadata.METADATA_KEY_TITLE, info.title)
            .putString(MediaMetadata.METADATA_KEY_ARTIST, if (info.author.isNotEmpty()) info.author else info.status)
            .putLong(MediaMetadata.METADATA_KEY_DURATION, (info.duration * 1000).toLong())
        val picture = art
        if (videoId != null && videoId == artId && picture != null) {
            metadata.putBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART, picture)
        }
        session.setMetadata(metadata.build())
        if (videoId != null && videoId != artId) loadArt(videoId)

        val state = when {
            info.playing -> PlaybackState.STATE_PLAYING
            info.buffering -> PlaybackState.STATE_BUFFERING
            else -> PlaybackState.STATE_PAUSED
        }
        val actions = PlaybackState.ACTION_PLAY or PlaybackState.ACTION_PAUSE or PlaybackState.ACTION_PLAY_PAUSE or
            PlaybackState.ACTION_SKIP_TO_NEXT or PlaybackState.ACTION_SKIP_TO_PREVIOUS or
            PlaybackState.ACTION_SEEK_TO or PlaybackState.ACTION_STOP
        session.setPlaybackState(
            PlaybackState.Builder()
                .setActions(actions)
                .setState(state, (info.position * 1000).toLong(), if (info.playing) info.speed.toFloat() else 0f, SystemClock.elapsedRealtime())
                .build(),
        )

        val volume = Core.volumeOrDefault()
        if (volumeProvider.currentVolume != volume) volumeProvider.currentVolume = volume

        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        nm.notify(NOTIF_ID, buildNotification(info))

        // While playing, keep the phone from fully sleeping so that the queue
        // can go on even with the screen off.
        if (info.playing || info.buffering) acquireWake() else releaseWake()
        // While playing, check again from time to time: if the TV went silent
        // (turned off without notice), the session goes back to paused and
        // gives the volume back.
        if (info.playing || info.buffering) main.postDelayed(refresher, 30_000)
    }

    private fun loadArt(videoId: String) {
        artId = videoId
        art = null
        Thread {
            val bitmap: Bitmap? = try {
                val req = Request.Builder().url("https://i.ytimg.com/vi/$videoId/mqdefault.jpg").build()
                Core.http.newCall(req).execute().use { resp ->
                    if (resp.isSuccessful) resp.body?.byteStream()?.let { BitmapFactory.decodeStream(it) } else null
                }
            } catch (e: Exception) {
                null
            }
            main.post {
                if (artId == videoId && bitmap != null) {
                    art = bitmap
                    refresh()
                }
            }
        }.start()
    }

    private fun acquireWake() {
        val lock = wakeLock ?: (getSystemService(Context.POWER_SERVICE) as PowerManager)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "YTubeLink:tv")
            .also {
                it.setReferenceCounted(false)
                wakeLock = it
            }
        if (!lock.isHeld) lock.acquire(3L * 60 * 60 * 1000)
    }

    private fun releaseWake() {
        val lock = wakeLock ?: return
        if (lock.isHeld) lock.release()
    }
}
