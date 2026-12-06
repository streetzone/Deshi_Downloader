package com.streetzone.deshidownloader

import android.app.Activity
import android.content.Context
import android.content.pm.ActivityInfo
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.media.AudioManager
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.TypedValue
import android.view.GestureDetector
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackParameters
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.PlayerView
import kotlin.math.abs

/**
 * MX Player-style native video/audio player powered by AndroidX Media3 (ExoPlayer).
 * Supports left-swipe brightness, right-swipe volume, horizontal-swipe seek,
 * double-tap +/-10s seek, playback speed cycling, rotation toggle, and touch lock.
 */
class PlayerActivity : Activity() {

    private var player: ExoPlayer? = null
    private lateinit var playerView: PlayerView
    private lateinit var topBar: LinearLayout
    private lateinit var hudText: TextView
    private lateinit var unlockBtn: TextView
    private lateinit var speedBtn: TextView

    private val handler = Handler(Looper.getMainLooper())
    private val speeds = floatArrayOf(0.5f, 0.75f, 1.0f, 1.25f, 1.5f, 2.0f)
    private var speedIndex = 2
    private var locked = false

    private lateinit var audioManager: AudioManager
    private var maxVolume = 15

    private enum class GestureMode { NONE, BRIGHTNESS, VOLUME, SEEK }
    private var gestureMode = GestureMode.NONE
    private var startX = 0f
    private var startY = 0f
    private var startVol = 0
    private var startBright = 0.5f
    private var startPos = 0L
    private var seekTarget = 0L

    private val hideHud = Runnable { hudText.visibility = View.GONE }
    private val hideBars = Runnable {
        if (!locked) topBar.visibility = View.GONE
        unlockBtn.visibility = View.GONE
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        applyFullscreen()

        audioManager = getSystemService(Context.AUDIO_SERVICE) as AudioManager
        maxVolume = audioManager.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1)

        val uriStr = intent.getStringExtra(EXTRA_URI) ?: ""
        val titleStr = intent.getStringExtra(EXTRA_TITLE) ?: "Deshi Player"

        val root = FrameLayout(this).apply {
            setBackgroundColor(Color.BLACK)
        }

        playerView = PlayerView(this).apply {
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
            useController = true
            controllerAutoShow = true
            controllerShowTimeoutMs = 2800
        }
        root.addView(playerView)

        // Top MX-style bar
        topBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(12), dp(14), dp(12), dp(14))
            setBackgroundColor(0x99000000.toInt())
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.TOP
            )
        }

        val backBtn = makePill("←") { finish() }
        val titleTv = TextView(this).apply {
            text = titleStr
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
            setPadding(dp(10), 0, dp(10), 0)
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        speedBtn = makePill("1.0x") { cycleSpeed() }
        val rotBtn = makePill("⟳") { toggleOrientation() }
        val lockBtn = makePill("🔒") { toggleLock(true) }

        topBar.addView(backBtn)
        topBar.addView(titleTv)
        topBar.addView(speedBtn)
        topBar.addView(spacer())
        topBar.addView(rotBtn)
        topBar.addView(spacer())
        topBar.addView(lockBtn)
        root.addView(topBar)

        // Center HUD for volume / brightness / seek
        hudText = TextView(this).apply {
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 17f)
            setPadding(dp(18), dp(10), dp(18), dp(10))
            background = GradientDrawable().apply {
                setColor(0xCC111827.toInt())
                cornerRadius = dp(14).toFloat()
                setStroke(dp(1), 0x4422D3EE)
            }
            visibility = View.GONE
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.CENTER
            )
        }
        root.addView(hudText)

        // Floating unlock button when locked
        unlockBtn = makePill("🔓 Unlock") { toggleLock(false) }.apply {
            visibility = View.GONE
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.TOP or Gravity.START
            ).apply {
                setMargins(dp(16), dp(20), 0, 0)
            }
        }
        root.addView(unlockBtn)

        setContentView(root)

        val detector = GestureDetector(this, object : GestureDetector.SimpleOnGestureListener() {
            override fun onDoubleTap(e: MotionEvent): Boolean {
                if (locked) return true
                val p = player ?: return true
                val w = root.width.coerceAtLeast(1)
                val delta = if (e.x < w / 2f) -10_000L else 10_000L
                val dur = p.duration.coerceAtLeast(0L)
                val next = (p.currentPosition + delta).coerceIn(0L, if (dur > 0) dur else Long.MAX_VALUE)
                p.seekTo(next)
                showHud(if (delta < 0) "⏪ -10s" else "⏩ +10s")
                return true
            }

            override fun onSingleTapConfirmed(e: MotionEvent): Boolean {
                if (locked) {
                    unlockBtn.visibility = View.VISIBLE
                    scheduleHideBars()
                    return true
                }
                val vis = topBar.visibility == View.VISIBLE
                topBar.visibility = if (vis) View.GONE else View.VISIBLE
                if (vis) playerView.hideController() else playerView.showController()
                if (!vis) scheduleHideBars()
                return true
            }
        })

        // Intercept gestures on an overlay or root touch listener
        playerView.setOnTouchListener { v, event ->
            detector.onTouchEvent(event)
            if (locked) return@setOnTouchListener true

            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    gestureMode = GestureMode.NONE
                    startX = event.x
                    startY = event.y
                    startVol = audioManager.getStreamVolume(AudioManager.STREAM_MUSIC)
                    val lp = window.attributes
                    startBright = if (lp.screenBrightness in 0f..1f) lp.screenBrightness else 0.5f
                    startPos = player?.currentPosition ?: 0L
                    seekTarget = startPos
                }

                MotionEvent.ACTION_MOVE -> {
                    val dx = event.x - startX
                    val dy = event.y - startY
                    val slop = dp(18)
                    if (gestureMode == GestureMode.NONE && (abs(dx) > slop || abs(dy) > slop)) {
                        gestureMode = if (abs(dx) > abs(dy)) {
                            GestureMode.SEEK
                        } else if (startX < v.width / 2f) {
                            GestureMode.BRIGHTNESS
                        } else {
                            GestureMode.VOLUME
                        }
                    }

                    when (gestureMode) {
                        GestureMode.BRIGHTNESS -> {
                            val h = v.height.coerceAtLeast(1).toFloat()
                            val nb = (startBright + (-dy / h) * 1.4f).coerceIn(0.02f, 1.0f)
                            val lp = window.attributes
                            lp.screenBrightness = nb
                            window.attributes = lp
                            showHud("☀ ${(nb * 100).toInt()}%")
                            return@setOnTouchListener true
                        }
                        GestureMode.VOLUME -> {
                            val h = v.height.coerceAtLeast(1).toFloat()
                            val delta = ((-dy / h) * maxVolume * 1.4f).toInt()
                            val nv = (startVol + delta).coerceIn(0, maxVolume)
                            audioManager.setStreamVolume(AudioManager.STREAM_MUSIC, nv, 0)
                            val pct = (nv * 100f / maxVolume).toInt()
                            showHud("🔊 $pct%")
                            return@setOnTouchListener true
                        }
                        GestureMode.SEEK -> {
                            val p = player ?: return@setOnTouchListener true
                            val dur = p.duration.coerceAtLeast(1L)
                            val w = v.width.coerceAtLeast(1).toFloat()
                            val deltaMs = ((dx / w) * 90_000L).toLong()
                            seekTarget = (startPos + deltaMs).coerceIn(0L, dur)
                            showHud("${fmtTime(seekTarget)} / ${fmtTime(dur)}")
                            return@setOnTouchListener true
                        }
                        GestureMode.NONE -> {}
                    }
                }

                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    if (gestureMode == GestureMode.SEEK) {
                        player?.seekTo(seekTarget)
                    }
                    gestureMode = GestureMode.NONE
                }
            }
            false
        }

        if (uriStr.isNotBlank()) {
            val exo = ExoPlayer.Builder(this).build()
            player = exo
            playerView.player = exo
            exo.setMediaItem(MediaItem.fromUri(Uri.parse(uriStr)))
            exo.prepare()
            exo.playWhenReady = true
        }
        scheduleHideBars()
    }

    private fun cycleSpeed() {
        speedIndex = (speedIndex + 1) % speeds.size
        val sp = speeds[speedIndex]
        player?.setPlaybackParameters(PlaybackParameters(sp))
        speedBtn.text = "${sp}x"
        showHud("Speed ${sp}x")
    }

    private fun toggleOrientation() {
        requestedOrientation = if (resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE) {
            ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
        } else {
            ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
        }
    }

    private fun toggleLock(lock: Boolean) {
        locked = lock
        playerView.useController = !lock
        if (lock) {
            topBar.visibility = View.GONE
            playerView.hideController()
            unlockBtn.visibility = View.VISIBLE
            showHud("🔒 Screen Locked")
        } else {
            unlockBtn.visibility = View.GONE
            topBar.visibility = View.VISIBLE
            playerView.showController()
            showHud("🔓 Unlocked")
        }
        scheduleHideBars()
    }

    private fun showHud(msg: String) {
        hudText.text = msg
        hudText.visibility = View.VISIBLE
        handler.removeCallbacks(hideHud)
        handler.postDelayed(hideHud, 1000)
    }

    private fun scheduleHideBars() {
        handler.removeCallbacks(hideBars)
        handler.postDelayed(hideBars, 2800)
    }

    private fun applyFullscreen() {
        @Suppress("DEPRECATION")
        window.decorView.systemUiVisibility = (
            View.SYSTEM_UI_FLAG_FULLSCREEN or
                View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or
                View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
            )
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) applyFullscreen()
    }

    override fun onStop() {
        super.onStop()
        player?.pause()
    }

    override fun onDestroy() {
        handler.removeCallbacksAndMessages(null)
        player?.release()
        player = null
        super.onDestroy()
    }

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

    private fun spacer(): View = View(this).apply {
        layoutParams = LinearLayout.LayoutParams(dp(8), 1)
    }

    private fun makePill(label: String, onClick: () -> Unit): TextView {
        return TextView(this).apply {
            text = label
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f)
            setPadding(dp(12), dp(6), dp(12), dp(6))
            background = GradientDrawable().apply {
                setColor(0x661F2937)
                cornerRadius = dp(99).toFloat()
                setStroke(dp(1), 0x44FFFFFF)
            }
            setOnClickListener { onClick() }
        }
    }

    private fun fmtTime(ms: Long): String {
        val totalSec = (ms / 1000).coerceAtLeast(0)
        val h = totalSec / 3600
        val m = (totalSec % 3600) / 60
        val s = totalSec % 60
        return if (h > 0) String.format("%d:%02d:%02d", h, m, s)
        else String.format("%d:%02d", m, s)
    }

    companion object {
        const val EXTRA_URI = "uri"
        const val EXTRA_TITLE = "title"
    }
}
