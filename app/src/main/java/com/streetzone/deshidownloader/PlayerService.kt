package com.streetzone.deshidownloader

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Shader
import android.media.MediaMetadata
import android.media.MediaMetadataRetriever
import android.media.audiofx.BassBoost
import android.media.audiofx.Equalizer
import android.media.session.MediaSession
import android.media.session.PlaybackState
import android.net.Uri
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import kotlin.concurrent.thread

/**
 * Foreground Media Playback Service owning ExoPlayer, MediaSession (with album art + duration
 * for blurred notification & wavy seekbar on Android 13/14+), Equalizer/BassBoost, and Sleep Timer.
 */
class PlayerService : Service() {

    private var mediaSession: MediaSession? = null
    private val handler = Handler(Looper.getMainLooper())

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        createChannel()
        mediaSession = MediaSession(this, "DeshiPlayerSession").apply {
            isActive = true
            setCallback(object : MediaSession.Callback() {
                override fun onPlay() {
                    exoPlayer?.play()
                    updateNotification()
                }
                override fun onPause() {
                    exoPlayer?.pause()
                    updateNotification()
                }
                override fun onStop() {
                    stopPlayback(this@PlayerService)
                }
                override fun onFastForward() {
                    seekBy(10_000L)
                }
                override fun onRewind() {
                    seekBy(-10_000L)
                }
                override fun onSeekTo(pos: Long) {
                    exoPlayer?.seekTo(pos)
                    updateNotification()
                }
            })
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_PLAY_PAUSE -> {
                exoPlayer?.let { p -> if (p.isPlaying) p.pause() else p.play() }
                updateNotification()
            }
            ACTION_REWIND -> {
                seekBy(-10_000L)
                updateNotification()
            }
            ACTION_FORWARD -> {
                seekBy(10_000L)
                updateNotification()
            }
            ACTION_STOP -> {
                stopPlayback(this)
                return START_NOT_STICKY
            }
            ACTION_REFRESH -> updateNotification()
        }
        return START_NOT_STICKY
    }

    private fun seekBy(deltaMs: Long) {
        val p = exoPlayer ?: return
        val dur = p.duration.coerceAtLeast(0L)
        val next = (p.currentPosition + deltaMs).coerceIn(0L, if (dur > 0) dur else Long.MAX_VALUE)
        p.seekTo(next)
    }

    private fun createChannel() {
        val nm = getSystemService(NotificationManager::class.java)
        val ch = NotificationChannel(CHANNEL_ID, "Media Player", NotificationManager.IMPORTANCE_DEFAULT).apply { setSound(null, null); enableVibration(false) }.apply {
            description = "Playback controls for Deshi Player"
            setShowBadge(false)
        }
        nm.createNotificationChannel(ch)
    }

    private fun updateNotification() {
        val p = exoPlayer
        if (p == null || currentUri.isBlank()) {
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
            return
        }

        val isPlaying = p.isPlaying
        val dur = p.duration.coerceAtLeast(0L)
        val meta = MediaMetadata.Builder()
            .putString(MediaMetadata.METADATA_KEY_TITLE, currentTitle.ifBlank { "Deshi Player" })
            .putString(MediaMetadata.METADATA_KEY_ARTIST, "Deshi Downloader")
            .putLong(MediaMetadata.METADATA_KEY_DURATION, if (dur > 0) dur else -1L)
            .apply {
                currentArt?.let { putBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART, it) }
            }
            .build()
        mediaSession?.setMetadata(meta)

        val state = PlaybackState.Builder()
            .setActions(
                PlaybackState.ACTION_PLAY_PAUSE or
                    PlaybackState.ACTION_PLAY or
                    PlaybackState.ACTION_PAUSE or
                    PlaybackState.ACTION_STOP or
                    PlaybackState.ACTION_FAST_FORWARD or
                    PlaybackState.ACTION_REWIND or
                    PlaybackState.ACTION_SEEK_TO
            )
            .setState(
                if (isPlaying) PlaybackState.STATE_PLAYING else PlaybackState.STATE_PAUSED,
                p.currentPosition,
                if (isPlaying) 1.0f else 0.0f
            )
            .build()
        mediaSession?.setPlaybackState(state)

        val reopen = PendingIntent.getActivity(
            this, 10,
            Intent(this, PlayerActivity::class.java).apply {
                putExtra(PlayerActivity.EXTRA_URI, currentUri)
                putExtra(PlayerActivity.EXTRA_TITLE, currentTitle)
                putExtra(PlayerActivity.EXTRA_REOPEN, true)
                addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_NEW_TASK)
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        fun actionPi(reqCode: Int, action: String): PendingIntent =
            PendingIntent.getService(
                this, reqCode,
                Intent(this, PlayerService::class.java).setAction(action),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )

        val style = Notification.MediaStyle()
            .setMediaSession(mediaSession?.sessionToken)
            .setShowActionsInCompactView(0, 1, 2)

        val notif = Notification.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_download)
            .setOnlyAlertOnce(true)
            .setVisibility(Notification.VISIBILITY_PUBLIC)
            .setContentTitle(currentTitle.ifBlank { "Deshi Player" })
            .setContentText(if (isPlaying) "Playing · Tap to open player" else "Paused · Tap to open player")
            .setContentIntent(reopen)
            .setOngoing(isPlaying)
            .setStyle(style)
            .addAction(Notification.Action.Builder(android.R.drawable.ic_media_rew, "-10s", actionPi(11, ACTION_REWIND)).build())
            .addAction(
                Notification.Action.Builder(
                    if (isPlaying) android.R.drawable.ic_media_pause else android.R.drawable.ic_media_play,
                    if (isPlaying) "Pause" else "Play",
                    actionPi(12, ACTION_PLAY_PAUSE)
                ).build()
            )
            .addAction(Notification.Action.Builder(android.R.drawable.ic_media_ff, "+10s", actionPi(13, ACTION_FORWARD)).build())
            .addAction(Notification.Action.Builder(android.R.drawable.ic_menu_close_clear_cancel, "Stop", actionPi(14, ACTION_STOP)).build())
            .build()

        try {
            startForeground(NOTIF_ID, notif, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK)
        } catch (_: Throwable) {
            try {
                getSystemService(NotificationManager::class.java).notify(NOTIF_ID, notif)
            } catch (_: Throwable) {}
        }
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        if (!bgAudioEnabled || exoPlayer?.isPlaying != true) {
            stopPlayback(this)
        }
        super.onTaskRemoved(rootIntent)
    }

    override fun onDestroy() {
        handler.removeCallbacksAndMessages(null)
        mediaSession?.release()
        mediaSession = null
        super.onDestroy()
    }

    companion object {
        private const val CHANNEL_ID = "media_player"
        private const val NOTIF_ID = 202
        const val ACTION_PLAY_PAUSE = "com.streetzone.deshidownloader.PLAY_PAUSE"
        const val ACTION_REWIND = "com.streetzone.deshidownloader.REWIND"
        const val ACTION_FORWARD = "com.streetzone.deshidownloader.FORWARD"
        const val ACTION_STOP = "com.streetzone.deshidownloader.STOP"
        const val ACTION_REFRESH = "com.streetzone.deshidownloader.REFRESH"

        @Volatile var exoPlayer: ExoPlayer? = null
        @Volatile var currentUri: String = ""
        @Volatile var currentTitle: String = ""
        @Volatile var currentArt: Bitmap? = null
        @Volatile var bgAudioEnabled: Boolean = false
        @Volatile var currentIsAudio: Boolean = false
        @Volatile var repeatEnabled: Boolean = false
        @Volatile var eqPresetIndex: Int = 0 // 0=Off, 1=Bass, 2=Pop, 3=Rock, 4=Classic

        private var equalizer: Equalizer? = null
        private var bassBoost: BassBoost? = null
        private val sleepHandler = Handler(Looper.getMainLooper())
        private var sleepTask: Runnable? = null


        fun isAudioMedia(ctx: Context, uriStr: String, titleStr: String): Boolean {
            val lowUri = uriStr.lowercase().substringBefore("?")
            val lowTitle = titleStr.lowercase()
            val exts = listOf(".mp3", ".m4a", ".aac", ".ogg", ".wav", ".flac", ".opus")
            if (exts.any { lowUri.endsWith(it) || lowTitle.endsWith(it) }) return true
            if (lowUri.contains("/audio/")) return true
            return try {
                val mime = ctx.contentResolver.getType(Uri.parse(uriStr)) ?: ""
                mime.startsWith("audio/")
            } catch (_: Throwable) {
                false
            }
        }

        fun ensurePlayer(ctx: Context, uriStr: String, titleStr: String, reopen: Boolean): ExoPlayer {
            val app = ctx.applicationContext
            val existing = exoPlayer
            if (existing != null && (reopen || currentUri == uriStr)) {
                refreshNotification(app)
                return existing
            }
            existing?.let { savePosition(app, currentUri, it.currentPosition) }
            releaseAudioFx()
            existing?.release()

            currentUri = uriStr
            currentTitle = titleStr.ifBlank { "Deshi Player" }
            currentIsAudio = isAudioMedia(app, uriStr, titleStr)
            if (currentIsAudio) {
                bgAudioEnabled = true
            }
            currentArt = makeFallbackArt()
            loadArtAsync(app, uriStr)

            val p = ExoPlayer.Builder(app).build()
            p.repeatMode = if (repeatEnabled) Player.REPEAT_MODE_ONE else Player.REPEAT_MODE_OFF
            p.addListener(object : Player.Listener {
                override fun onIsPlayingChanged(isPlaying: Boolean) {
                    refreshNotification(app)
                }
                override fun onPlaybackStateChanged(playbackState: Int) {
                    if (playbackState == Player.STATE_READY) {
                        applyEqPreset(eqPresetIndex)
                        refreshNotification(app)
                    } else if (playbackState == Player.STATE_ENDED && !repeatEnabled) {
                        savePosition(app, currentUri, 0L)
                        refreshNotification(app)
                    }
                }
            })
            p.setMediaItem(MediaItem.fromUri(Uri.parse(uriStr)))
            p.prepare()
            val saved = app.getSharedPreferences("deshi_pos", Context.MODE_PRIVATE).getLong(uriStr, 0L)
            if (saved > 3000L) p.seekTo(saved)
            p.playWhenReady = true
            exoPlayer = p
            refreshNotification(app)
            return p
        }

        fun applyEqPreset(idx: Int) {
            eqPresetIndex = idx
            val p = exoPlayer ?: return
            val sid = p.audioSessionId
            if (sid == 0) return
            try {
                if (equalizer == null) equalizer = Equalizer(0, sid)
                if (bassBoost == null) bassBoost = BassBoost(0, sid)
                val eq = equalizer ?: return
                val bb = bassBoost ?: return
                if (idx == 0) {
                    eq.enabled = false
                    bb.enabled = false
                    return
                }
                eq.enabled = true
                val bands = eq.numberOfBands.toInt()
                val range = eq.bandLevelRange
                val minL = range[0].toInt()
                val maxL = range[1].toInt()
                fun setBand(b: Int, frac: Float) {
                    if (b < bands) eq.setBandLevel(b.toShort(), (frac * maxL).toInt().coerceIn(minL, maxL).toShort())
                }
                when (idx) {
                    1 -> { // Bass Boost
                        bb.enabled = true
                        bb.setStrength(750)
                        setBand(0, 0.7f); setBand(1, 0.45f); setBand(2, 0.0f); setBand(3, 0.1f); setBand(4, 0.2f)
                    }
                    2 -> { // Pop
                        bb.enabled = false
                        setBand(0, 0.2f); setBand(1, 0.45f); setBand(2, 0.55f); setBand(3, 0.4f); setBand(4, 0.2f)
                    }
                    3 -> { // Rock
                        bb.enabled = true
                        bb.setStrength(400)
                        setBand(0, 0.55f); setBand(1, 0.3f); setBand(2, -0.15f); setBand(3, 0.4f); setBand(4, 0.65f)
                    }
                    4 -> { // Classic
                        bb.enabled = false
                        setBand(0, 0.45f); setBand(1, 0.25f); setBand(2, 0.0f); setBand(3, 0.35f); setBand(4, 0.5f)
                    }
                }
            } catch (_: Throwable) {
            }
        }

        private fun releaseAudioFx() {
            try { equalizer?.release() } catch (_: Throwable) {}
            try { bassBoost?.release() } catch (_: Throwable) {}
            equalizer = null
            bassBoost = null
        }

        private fun loadArtAsync(app: Context, uriStr: String) {
            thread(isDaemon = true) {
                val mmr = MediaMetadataRetriever()
                try {
                    val u = Uri.parse(uriStr)
                    if (uriStr.startsWith("content://")) {
                        mmr.setDataSource(app, u)
                    } else {
                        mmr.setDataSource(uriStr, HashMap())
                    }
                    val embedded = mmr.embeddedPicture
                    val bmp = if (embedded != null) {
                        android.graphics.BitmapFactory.decodeByteArray(embedded, 0, embedded.size)
                    } else {
                        mmr.getFrameAtTime(1_000_000L, MediaMetadataRetriever.OPTION_CLOSEST_SYNC) ?: mmr.frameAtTime
                    }
                    if (bmp != null) {
                        currentArt = Bitmap.createScaledBitmap(bmp, 256, 256, true)
                        refreshNotification(app)
                    }
                } catch (_: Throwable) {
                } finally {
                    try { mmr.release() } catch (_: Throwable) {}
                }
            }
        }

        private fun makeFallbackArt(): Bitmap {
            val bmp = Bitmap.createBitmap(256, 256, Bitmap.Config.ARGB_8888)
            val c = Canvas(bmp)
            val p = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                shader = LinearGradient(0f, 0f, 256f, 256f, 0xFF1E1B4B.toInt(), 0xFF0E7490.toInt(), Shader.TileMode.CLAMP)
            }
            c.drawRect(0f, 0f, 256f, 256f, p)
            return bmp
        }

        fun refreshNotification(ctx: Context) {
            val app = ctx.applicationContext
            try {
                app.startForegroundService(
                    Intent(app, PlayerService::class.java).setAction(ACTION_REFRESH)
                )
            } catch (_: Throwable) {
                try {
                    app.startService(
                        Intent(app, PlayerService::class.java).setAction(ACTION_REFRESH)
                    )
                } catch (_: Throwable) {}
            }
        }

        fun togglePlayPause(ctx: Context) {
            exoPlayer?.let { p ->
                if (p.isPlaying) p.pause() else p.play()
                refreshNotification(ctx)
            }
        }

        fun stopPlayback(ctx: Context) {
            val app = ctx.applicationContext
            exoPlayer?.let { p ->
                savePosition(app, currentUri, p.currentPosition)
                releaseAudioFx()
                p.release()
            }
            exoPlayer = null
            currentUri = ""
            currentTitle = ""
            currentArt = null
            bgAudioEnabled = false
            currentIsAudio = false
            cancelSleepTimer()
            try {
                app.stopService(Intent(app, PlayerService::class.java))
            } catch (_: Throwable) {
            }
        }

        fun setSleepTimer(ctx: Context, minutes: Int) {
            cancelSleepTimer()
            if (minutes <= 0) return
            val app = ctx.applicationContext
            val r = Runnable { stopPlayback(app) }
            sleepTask = r
            sleepHandler.postDelayed(r, minutes * 60_000L)
        }

        fun cancelSleepTimer() {
            sleepTask?.let { sleepHandler.removeCallbacks(it) }
            sleepTask = null
        }

        private fun savePosition(ctx: Context, uri: String, pos: Long) {
            if (uri.isBlank()) return
            ctx.getSharedPreferences("deshi_pos", Context.MODE_PRIVATE)
                .edit()
                .putLong(uri, if (pos > 2000L) pos else 0L)
                .apply()
        }
    }
}
