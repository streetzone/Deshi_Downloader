@file:OptIn(androidx.media3.common.util.UnstableApi::class)
package com.streetzone.deshidownloader

import android.app.Activity
import android.app.PictureInPictureParams
import android.content.Context
import android.content.pm.ActivityInfo
import android.content.res.Configuration
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.drawable.GradientDrawable
import android.media.AudioManager
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.Rational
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
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin

/**
 * Professional MX-style native player powered by Media3 (ExoPlayer).
 * Zero emojis: uses custom Canvas vector icons, vertical brightness/volume slider HUDs,
 * horizontal seek HUD, double-tap +/-10s, playback speed, aspect ratio (Fit/Zoom/Stretch),
 * Picture-in-Picture (PiP), background audio toggle, rotation, and touch lock.
 */
class PlayerActivity : Activity() {

    private var player: ExoPlayer? = null
    private lateinit var playerView: PlayerView
    private lateinit var topBar: LinearLayout
    private lateinit var unlockPill: LinearLayout
    private lateinit var speedBtn: TextView
    private lateinit var fitBtn: TextView
    private lateinit var bgAudioBtn: VectorIconView

    // Sleek vertical HUD (left = brightness, right = volume)
    private lateinit var vertHud: LinearLayout
    private lateinit var vertIcon: VectorIconView
    private lateinit var vertTrack: View
    private lateinit var vertFill: View
    private lateinit var vertPct: TextView

    // Center seek HUD
    private lateinit var seekHud: LinearLayout
    private lateinit var seekIcon: VectorIconView
    private lateinit var seekText: TextView

    private val handler = Handler(Looper.getMainLooper())
    private val speeds = floatArrayOf(0.5f, 0.75f, 1.0f, 1.25f, 1.5f, 2.0f)
    private var speedIndex = 2
    private val resizeModes = intArrayOf(
        AspectRatioFrameLayout.RESIZE_MODE_FIT,
        AspectRatioFrameLayout.RESIZE_MODE_ZOOM,
        AspectRatioFrameLayout.RESIZE_MODE_FILL
    )
    private val resizeLabels = arrayOf("FIT", "ZOOM", "FULL")
    private var resizeIndex = 0
    private var locked = false
    private var bgAudio = false
    private var currentMediaUri = ""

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

    private val hideHuds = Runnable {
        vertHud.visibility = View.GONE
        seekHud.visibility = View.GONE
    }
    private val hideBars = Runnable {
        if (!locked) topBar.visibility = View.GONE
        unlockPill.visibility = View.GONE
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        applyFullscreen()

        audioManager = getSystemService(Context.AUDIO_SERVICE) as AudioManager
        maxVolume = audioManager.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1)

        val uriStr = intent.getStringExtra(EXTRA_URI) ?: ""
        val titleStr = intent.getStringExtra(EXTRA_TITLE) ?: "Deshi Player"

        val root = FrameLayout(this).apply { setBackgroundColor(Color.BLACK) }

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

        // Top MX-style bar (no emojis)
        topBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(10), dp(12), dp(10), dp(12))
            setBackgroundColor(0xA6000000.toInt())
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.TOP
            )
        }

        val backBtn = makeIconBtn(IconType.BACK) { finish() }
        val titleTv = TextView(this).apply {
            text = titleStr
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14.5f)
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
            setPadding(dp(10), 0, dp(8), 0)
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }

        speedBtn = makeTextPill("1.0x") { cycleSpeed() }
        fitBtn = makeTextPill("FIT") { cycleResize() }
        bgAudioBtn = makeIconBtn(IconType.HEADPHONES) { toggleBgAudio() }
        val pipBtn = makeIconBtn(IconType.PIP) { enterPip() }
        val rotBtn = makeIconBtn(IconType.ROTATE) { toggleOrientation() }
        val lockBtn = makeIconBtn(IconType.LOCK) { toggleLock(true) }

        topBar.addView(backBtn)
        topBar.addView(titleTv)
        topBar.addView(speedBtn)
        topBar.addView(spacer(6))
        topBar.addView(fitBtn)
        topBar.addView(spacer(6))
        topBar.addView(bgAudioBtn)
        topBar.addView(spacer(6))
        topBar.addView(pipBtn)
        topBar.addView(spacer(6))
        topBar.addView(rotBtn)
        topBar.addView(spacer(6))
        topBar.addView(lockBtn)
        root.addView(topBar)

        // Vertical Slider HUD (Brightness / Volume)
        vertHud = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(dp(12), dp(14), dp(12), dp(14))
            background = GradientDrawable().apply {
                setColor(0xD90B0F1A.toInt())
                cornerRadius = dp(18).toFloat()
                setStroke(dp(1), 0x5522D3EE)
            }
            visibility = View.GONE
            layoutParams = FrameLayout.LayoutParams(
                dp(54),
                ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.CENTER_VERTICAL or Gravity.END
            ).apply {
                setMargins(dp(24), 0, dp(24), 0)
            }
        }
        vertIcon = VectorIconView(this, IconType.VOLUME, 0xFF22D3EE.toInt()).apply {
            layoutParams = LinearLayout.LayoutParams(dp(22), dp(22))
        }
        val barWrap = FrameLayout(this).apply {
            layoutParams = LinearLayout.LayoutParams(dp(8), dp(120)).apply {
                topMargin = dp(10)
                bottomMargin = dp(10)
            }
            background = GradientDrawable().apply {
                setColor(0x33FFFFFF)
                cornerRadius = dp(99).toFloat()
            }
        }
        vertTrack = barWrap
        vertFill = View(this).apply {
            background = GradientDrawable().apply {
                setColor(0xFF22D3EE.toInt())
                cornerRadius = dp(99).toFloat()
            }
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                dp(60),
                Gravity.BOTTOM
            )
        }
        barWrap.addView(vertFill)
        vertPct = TextView(this).apply {
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            gravity = Gravity.CENTER
            text = "50%"
        }
        vertHud.addView(vertIcon)
        vertHud.addView(barWrap)
        vertHud.addView(vertPct)
        root.addView(vertHud)

        // Center Seek / Toast HUD
        seekHud = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(16), dp(10), dp(16), dp(10))
            background = GradientDrawable().apply {
                setColor(0xD90B0F1A.toInt())
                cornerRadius = dp(16).toFloat()
                setStroke(dp(1), 0x5522D3EE)
            }
            visibility = View.GONE
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.CENTER
            )
        }
        seekIcon = VectorIconView(this, IconType.SEEK_FWD, 0xFF22D3EE.toInt()).apply {
            layoutParams = LinearLayout.LayoutParams(dp(20), dp(20)).apply { rightMargin = dp(8) }
        }
        seekText = TextView(this).apply {
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15.5f)
        }
        seekHud.addView(seekIcon)
        seekHud.addView(seekText)
        root.addView(seekHud)

        // Floating unlock pill
        unlockPill = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(12), dp(7), dp(14), dp(7))
            background = GradientDrawable().apply {
                setColor(0xCC111827.toInt())
                cornerRadius = dp(99).toFloat()
                setStroke(dp(1), 0x66F59E0B)
            }
            visibility = View.GONE
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.TOP or Gravity.START
            ).apply { setMargins(dp(16), dp(18), 0, 0) }
            setOnClickListener { toggleLock(false) }
        }
        unlockPill.addView(VectorIconView(this, IconType.UNLOCK, 0xFFF59E0B.toInt()).apply {
            layoutParams = LinearLayout.LayoutParams(dp(18), dp(18)).apply { rightMargin = dp(6) }
        })
        unlockPill.addView(TextView(this).apply {
            text = "Unlock"
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
        })
        root.addView(unlockPill)

        setContentView(root)

        val detector = GestureDetector(this, object : GestureDetector.SimpleOnGestureListener() {
            override fun onDoubleTap(e: MotionEvent): Boolean {
                if (locked) return true
                val p = player ?: return true
                val w = root.width.coerceAtLeast(1)
                val back = e.x < w / 2f
                val delta = if (back) -10_000L else 10_000L
                val dur = p.duration.coerceAtLeast(0L)
                val next = (p.currentPosition + delta).coerceIn(0L, if (dur > 0) dur else Long.MAX_VALUE)
                p.seekTo(next)
                showSeekHud(if (back) IconType.SEEK_BACK else IconType.SEEK_FWD, if (back) "-10s" else "+10s")
                return true
            }

            override fun onSingleTapConfirmed(e: MotionEvent): Boolean {
                if (locked) {
                    unlockPill.visibility = View.VISIBLE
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
                            showVertHud(true, IconType.BRIGHTNESS, nb)
                            return@setOnTouchListener true
                        }
                        GestureMode.VOLUME -> {
                            val h = v.height.coerceAtLeast(1).toFloat()
                            val delta = ((-dy / h) * maxVolume * 1.4f).toInt()
                            val nv = (startVol + delta).coerceIn(0, maxVolume)
                            audioManager.setStreamVolume(AudioManager.STREAM_MUSIC, nv, 0)
                            val frac = nv.toFloat() / maxVolume.toFloat()
                            showVertHud(false, if (nv == 0) IconType.MUTE else IconType.VOLUME, frac)
                            return@setOnTouchListener true
                        }
                        GestureMode.SEEK -> {
                            val p = player ?: return@setOnTouchListener true
                            val dur = p.duration.coerceAtLeast(1L)
                            val w = v.width.coerceAtLeast(1).toFloat()
                            val deltaMs = ((dx / w) * 90_000L).toLong()
                            seekTarget = (startPos + deltaMs).coerceIn(0L, dur)
                            val ic = if (deltaMs >= 0) IconType.SEEK_FWD else IconType.SEEK_BACK
                            showSeekHud(ic, "${fmtTime(seekTarget)} / ${fmtTime(dur)}")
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
            currentMediaUri = uriStr
            val exo = ExoPlayer.Builder(this).build()
            player = exo
            playerView.player = exo
            exo.setMediaItem(MediaItem.fromUri(Uri.parse(uriStr)))
            exo.prepare()
            val savedPos = getSharedPreferences("deshi_pos", MODE_PRIVATE).getLong(uriStr, 0L)
            if (savedPos > 3000L) exo.seekTo(savedPos)
            exo.playWhenReady = true
        }
        scheduleHideBars()
    }

    private fun showVertHud(leftSide: Boolean, icon: IconType, fraction: Float) {
        seekHud.visibility = View.GONE
        val lp = vertHud.layoutParams as FrameLayout.LayoutParams
        lp.gravity = Gravity.CENTER_VERTICAL or (if (leftSide) Gravity.START else Gravity.END)
        vertHud.layoutParams = lp
        val accent = if (leftSide) 0xFFF59E0B.toInt() else 0xFF22D3EE.toInt()
        vertIcon.setIcon(icon, accent)
        (vertFill.background as? GradientDrawable)?.setColor(accent)
        val f = fraction.coerceIn(0f, 1f)
        val flp = vertFill.layoutParams as FrameLayout.LayoutParams
        flp.height = (dp(120) * f).toInt().coerceAtLeast(dp(4))
        vertFill.layoutParams = flp
        vertPct.text = "${(f * 100).toInt()}%"
        vertHud.visibility = View.VISIBLE
        handler.removeCallbacks(hideHuds)
        handler.postDelayed(hideHuds, 1000)
    }

    private fun showSeekHud(icon: IconType, msg: String) {
        vertHud.visibility = View.GONE
        seekIcon.setIcon(icon, 0xFF22D3EE.toInt())
        seekText.text = msg
        seekHud.visibility = View.VISIBLE
        handler.removeCallbacks(hideHuds)
        handler.postDelayed(hideHuds, 1000)
    }

    private fun cycleSpeed() {
        speedIndex = (speedIndex + 1) % speeds.size
        val sp = speeds[speedIndex]
        player?.setPlaybackParameters(PlaybackParameters(sp))
        speedBtn.text = "${sp}x"
        showSeekHud(IconType.SEEK_FWD, "Speed ${sp}x")
    }

    private fun cycleResize() {
        resizeIndex = (resizeIndex + 1) % resizeModes.size
        playerView.resizeMode = resizeModes[resizeIndex]
        fitBtn.text = resizeLabels[resizeIndex]
        showSeekHud(IconType.FIT, "Screen: ${resizeLabels[resizeIndex]}")
    }

    private fun toggleBgAudio() {
        bgAudio = !bgAudio
        bgAudioBtn.setIcon(IconType.HEADPHONES, if (bgAudio) 0xFF22D3EE.toInt() else Color.WHITE)
        showSeekHud(IconType.HEADPHONES, if (bgAudio) "Background Audio: ON" else "Background Audio: OFF")
    }

    private fun enterPip() {
        try {
            val params = PictureInPictureParams.Builder()
                .setAspectRatio(Rational(16, 9))
                .build()
            enterPictureInPictureMode(params)
        } catch (_: Throwable) {
        }
    }

    override fun onUserLeaveHint() {
        super.onUserLeaveHint()
        if (player?.isPlaying == true && !bgAudio) {
            enterPip()
        }
    }

    override fun onPictureInPictureModeChanged(isInPictureInPictureMode: Boolean, newConfig: Configuration) {
        super.onPictureInPictureModeChanged(isInPictureInPictureMode, newConfig)
        if (isInPictureInPictureMode) {
            topBar.visibility = View.GONE
            playerView.useController = false
            vertHud.visibility = View.GONE
            seekHud.visibility = View.GONE
        } else {
            playerView.useController = !locked
            if (!locked) topBar.visibility = View.VISIBLE
        }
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
            unlockPill.visibility = View.VISIBLE
            showSeekHud(IconType.LOCK, "Screen Locked")
        } else {
            unlockPill.visibility = View.GONE
            topBar.visibility = View.VISIBLE
            playerView.showController()
            showSeekHud(IconType.UNLOCK, "Unlocked")
        }
        scheduleHideBars()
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
        player?.let { p ->
            if (currentMediaUri.isNotBlank() && p.currentPosition > 2000L) {
                getSharedPreferences("deshi_pos", MODE_PRIVATE).edit().putLong(currentMediaUri, p.currentPosition).apply()
            }
        }
        if (!bgAudio && !isInPictureInPictureMode) {
            player?.pause()
        }
    }

    override fun onDestroy() {
        handler.removeCallbacksAndMessages(null)
        player?.release()
        player = null
        super.onDestroy()
    }

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

    private fun spacer(dpVal: Int): View = View(this).apply {
        layoutParams = LinearLayout.LayoutParams(dp(dpVal), 1)
    }

    private fun makeTextPill(label: String, onClick: () -> Unit): TextView {
        return TextView(this).apply {
            text = label
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
            setPadding(dp(10), dp(5), dp(10), dp(5))
            background = GradientDrawable().apply {
                setColor(0x661F2937)
                cornerRadius = dp(99).toFloat()
                setStroke(dp(1), 0x44FFFFFF)
            }
            setOnClickListener { onClick() }
        }
    }

    private fun makeIconBtn(type: IconType, onClick: () -> Unit): VectorIconView {
        return VectorIconView(this, type, Color.WHITE).apply {
            layoutParams = LinearLayout.LayoutParams(dp(34), dp(34))
            setPadding(dp(7), dp(7), dp(7), dp(7))
            background = GradientDrawable().apply {
                setColor(0x661F2937)
                cornerRadius = dp(99).toFloat()
                setStroke(dp(1), 0x33FFFFFF)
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

    enum class IconType {
        BACK, VOLUME, MUTE, BRIGHTNESS, SEEK_FWD, SEEK_BACK, LOCK, UNLOCK, ROTATE, PIP, FIT, HEADPHONES
    }

    /** Crisp custom vector icon rendered directly on Canvas—zero emojis. */
    class VectorIconView(
        ctx: Context,
        private var type: IconType,
        private var tint: Int
    ) : View(ctx) {
        private val p = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
        }

        fun setIcon(newType: IconType, newTint: Int) {
            type = newType
            tint = newTint
            invalidate()
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            val l = paddingLeft.toFloat()
            val t = paddingTop.toFloat()
            val w = (width - paddingLeft - paddingRight).coerceAtLeast(1).toFloat()
            val h = (height - paddingTop - paddingBottom).coerceAtLeast(1).toFloat()
            p.color = tint
            p.strokeWidth = (minOf(w, h) * 0.095f).coerceAtLeast(2f)

            fun x(u: Float) = l + u * w
            fun y(v: Float) = t + v * h

            when (type) {
                IconType.BACK -> {
                    canvas.drawLine(x(0.8f), y(0.5f), x(0.2f), y(0.5f), p)
                    val path = Path().apply {
                        moveTo(x(0.45f), y(0.22f))
                        lineTo(x(0.18f), y(0.5f))
                        lineTo(x(0.45f), y(0.78f))
                    }
                    canvas.drawPath(path, p)
                }
                IconType.VOLUME -> {
                    val cone = Path().apply {
                        moveTo(x(0.15f), y(0.38f))
                        lineTo(x(0.35f), y(0.38f))
                        lineTo(x(0.56f), y(0.20f))
                        lineTo(x(0.56f), y(0.80f))
                        lineTo(x(0.35f), y(0.62f))
                        lineTo(x(0.15f), y(0.62f))
                        close()
                    }
                    canvas.drawPath(cone, p)
                    canvas.drawArc(RectF(x(0.52f), y(0.34f), x(0.74f), y(0.66f)), -55f, 110f, false, p)
                    canvas.drawArc(RectF(x(0.56f), y(0.22f), x(0.88f), y(0.78f)), -55f, 110f, false, p)
                }
                IconType.MUTE -> {
                    val cone = Path().apply {
                        moveTo(x(0.15f), y(0.38f))
                        lineTo(x(0.35f), y(0.38f))
                        lineTo(x(0.56f), y(0.20f))
                        lineTo(x(0.56f), y(0.80f))
                        lineTo(x(0.35f), y(0.62f))
                        lineTo(x(0.15f), y(0.62f))
                        close()
                    }
                    canvas.drawPath(cone, p)
                    canvas.drawLine(x(0.68f), y(0.38f), x(0.88f), y(0.62f), p)
                    canvas.drawLine(x(0.88f), y(0.38f), x(0.68f), y(0.62f), p)
                }
                IconType.BRIGHTNESS -> {
                    val cx = x(0.5f)
                    val cy = y(0.5f)
                    val r = minOf(w, h) * 0.20f
                    canvas.drawCircle(cx, cy, r, p)
                    val r1 = minOf(w, h) * 0.32f
                    val r2 = minOf(w, h) * 0.44f
                    for (i in 0 until 8) {
                        val a = Math.toRadians(i * 45.0)
                        canvas.drawLine(
                            cx + (r1 * cos(a)).toFloat(),
                            cy + (r1 * sin(a)).toFloat(),
                            cx + (r2 * cos(a)).toFloat(),
                            cy + (r2 * sin(a)).toFloat(),
                            p
                        )
                    }
                }
                IconType.SEEK_FWD -> {
                    val p1 = Path().apply {
                        moveTo(x(0.15f), y(0.25f)); lineTo(x(0.48f), y(0.5f)); lineTo(x(0.15f), y(0.75f)); close()
                    }
                    val p2 = Path().apply {
                        moveTo(x(0.52f), y(0.25f)); lineTo(x(0.85f), y(0.5f)); lineTo(x(0.52f), y(0.75f)); close()
                    }
                    canvas.drawPath(p1, p)
                    canvas.drawPath(p2, p)
                }
                IconType.SEEK_BACK -> {
                    val p1 = Path().apply {
                        moveTo(x(0.85f), y(0.25f)); lineTo(x(0.52f), y(0.5f)); lineTo(x(0.85f), y(0.75f)); close()
                    }
                    val p2 = Path().apply {
                        moveTo(x(0.48f), y(0.25f)); lineTo(x(0.15f), y(0.5f)); lineTo(x(0.48f), y(0.75f)); close()
                    }
                    canvas.drawPath(p1, p)
                    canvas.drawPath(p2, p)
                }
                IconType.LOCK -> {
                    canvas.drawRoundRect(RectF(x(0.22f), y(0.46f), x(0.78f), y(0.86f)), dpF(3), dpF(3), p)
                    canvas.drawArc(RectF(x(0.32f), y(0.16f), x(0.68f), y(0.58f)), 180f, 180f, false, p)
                }
                IconType.UNLOCK -> {
                    canvas.drawRoundRect(RectF(x(0.22f), y(0.46f), x(0.78f), y(0.86f)), dpF(3), dpF(3), p)
                    canvas.drawArc(RectF(x(0.32f), y(0.14f), x(0.68f), y(0.56f)), 180f, 130f, false, p)
                }
                IconType.ROTATE -> {
                    canvas.drawArc(RectF(x(0.18f), y(0.18f), x(0.82f), y(0.82f)), -60f, 280f, false, p)
                    val arr = Path().apply {
                        moveTo(x(0.66f), y(0.16f)); lineTo(x(0.84f), y(0.24f)); lineTo(x(0.74f), y(0.40f))
                    }
                    canvas.drawPath(arr, p)
                }
                IconType.PIP -> {
                    canvas.drawRoundRect(RectF(x(0.12f), y(0.20f), x(0.88f), y(0.80f)), dpF(2), dpF(2), p)
                    canvas.drawRoundRect(RectF(x(0.48f), y(0.48f), x(0.80f), y(0.72f)), dpF(1.5f), dpF(1.5f), p)
                }
                IconType.FIT -> {
                    val tl = Path().apply { moveTo(x(0.15f), y(0.35f)); lineTo(x(0.15f), y(0.15f)); lineTo(x(0.35f), y(0.15f)) }
                    val tr = Path().apply { moveTo(x(0.65f), y(0.15f)); lineTo(x(0.85f), y(0.15f)); lineTo(x(0.85f), y(0.35f)) }
                    val br = Path().apply { moveTo(x(0.85f), y(0.65f)); lineTo(x(0.85f), y(0.85f)); lineTo(x(0.65f), y(0.85f)) }
                    val bl = Path().apply { moveTo(x(0.35f), y(0.85f)); lineTo(x(0.15f), y(0.85f)); lineTo(x(0.15f), y(0.65f)) }
                    canvas.drawPath(tl, p); canvas.drawPath(tr, p); canvas.drawPath(br, p); canvas.drawPath(bl, p)
                }
                IconType.HEADPHONES -> {
                    canvas.drawArc(RectF(x(0.18f), y(0.18f), x(0.82f), y(0.82f)), 180f, 180f, false, p)
                    canvas.drawRoundRect(RectF(x(0.16f), y(0.50f), x(0.32f), y(0.80f)), dpF(3), dpF(3), p)
                    canvas.drawRoundRect(RectF(x(0.68f), y(0.50f), x(0.84f), y(0.80f)), dpF(3), dpF(3), p)
                }
            }
        }

        private fun dpF(v: Float): Float = v * resources.displayMetrics.density
        private fun dpF(v: Int): Float = v * resources.displayMetrics.density
    }

    companion object {
        const val EXTRA_URI = "uri"
        const val EXTRA_TITLE = "title"
    }
}
