package com.example.app.ui

import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.TextureView
import android.view.View
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import androidx.annotation.OptIn
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.VideoSize
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import com.example.app.MainActivity
import com.example.app.service.MusicService

@OptIn(UnstableApi::class)
object FloatingVideoOverlay {
    private var wm: WindowManager? = null
    private var root: FrameLayout? = null
    private var exo: ExoPlayer? = null

    fun show(ctx: Context) {
        val app = ctx.applicationContext
        val svcPlayer = MusicService.playerInstance ?: return
        val uriStr = svcPlayer.currentMediaItem?.localConfiguration?.uri?.toString()
            ?: svcPlayer.currentMediaItem?.mediaId ?: return
        val startPos = svcPlayer.currentPosition.coerceAtLeast(0L)
        svcPlayer.pause()
        hide()
        val m = app.getSystemService(Context.WINDOW_SERVICE) as WindowManager
        wm = m
        fun dp(v: Int): Int = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v.toFloat(), app.resources.displayMetrics).toInt()
        var ratio = if (svcPlayer.videoSize.width > 0 && svcPlayer.videoSize.height > 0) (svcPlayer.videoSize.width.toFloat() / svcPlayer.videoSize.height.toFloat()).coerceIn(0.45f, 2.2f) else 16f / 9f
        var wDp = 170
        fun hPx(): Int = (dp(wDp) / ratio).toInt().coerceAtLeast(dp(34))
        val type = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY else @Suppress("DEPRECATION") WindowManager.LayoutParams.TYPE_PHONE
        val lp = WindowManager.LayoutParams(dp(wDp), hPx(), type, WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS or WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED, PixelFormat.TRANSLUCENT).apply {
            gravity = Gravity.TOP or Gravity.START; x = dp(16); y = dp(80)
        }
        val box = FrameLayout(app).apply {
            background = GradientDrawable().apply { setColor(Color.BLACK); cornerRadius = dp(10).toFloat(); setStroke(dp(1), 0xFF1DB954.toInt()) }
            clipToOutline = true; keepScreenOn = true
        }
        val texView = TextureView(app)
        box.addView(texView, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
        val player = ExoPlayer.Builder(app).build().apply {
            setVideoTextureView(texView)
            setMediaItem(MediaItem.fromUri(Uri.parse(uriStr)))
            repeatMode = Player.REPEAT_MODE_ONE
            addListener(object : Player.Listener {
                override fun onVideoSizeChanged(vs: VideoSize) {
                    if (vs.width > 0 && vs.height > 0) {
                        ratio = (vs.width.toFloat() / vs.height.toFloat()).coerceIn(0.45f, 2.2f)
                        lp.width = dp(wDp); lp.height = hPx(); runCatching { m.updateViewLayout(box, lp) }
                    }
                }
            })
            prepare()
            seekTo(startPos)
            playWhenReady = true
        }
        exo = player
        val bar = LinearLayout(app).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER; setBackgroundColor(0x99000000.toInt())
        }
        fun applySize(newDp: Int) {
            wDp = newDp.coerceIn(56, 320); lp.width = dp(wDp); lp.height = hPx(); runCatching { m.updateViewLayout(box, lp) }
        }
        fun btn(txt: String, col: Int, fn: () -> Unit): TextView = TextView(app).apply {
            text = txt; setTextColor(col); textSize = 13f; gravity = Gravity.CENTER
            setPadding(dp(7), dp(2), dp(7), dp(2)); setOnClickListener { fn() }
        }
        bar.addView(btn("-", Color.WHITE) { applySize(wDp - 28) })
        bar.addView(btn("+", Color.WHITE) { applySize(wDp + 28) })
        bar.addView(btn("[]", 0xFF1DB954.toInt()) {
            val pos = exo?.currentPosition ?: 0L
            hide()
            MusicService.playerInstance?.let { it.seekTo(pos); it.play() }
            app.startActivity(Intent(app, MainActivity::class.java).apply { addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP) })
        })
        bar.addView(btn("X", 0xFFFF5252.toInt()) { hide() })
        box.addView(bar, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.TOP))
        val scaler = ScaleGestureDetector(app, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
            override fun onScale(d: ScaleGestureDetector): Boolean { applySize((wDp * d.scaleFactor).toInt()); return true }
        })
        var sx = 0; var sy = 0; var tx = 0f; var ty = 0f; var moved = false
        box.setOnTouchListener { _, ev ->
            scaler.onTouchEvent(ev)
            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> { sx = lp.x; sy = lp.y; tx = ev.rawX; ty = ev.rawY; moved = false; true }
                MotionEvent.ACTION_MOVE -> {
                    val dx = (ev.rawX - tx).toInt(); val dy = (ev.rawY - ty).toInt()
                    if (kotlin.math.abs(dx) > 6 || kotlin.math.abs(dy) > 6) moved = true
                    lp.x = sx + dx; lp.y = sy + dy; runCatching { m.updateViewLayout(box, lp) }; true
                }
                MotionEvent.ACTION_UP -> { if (!moved) bar.visibility = if (bar.visibility == View.VISIBLE) View.GONE else View.VISIBLE; true }
                else -> false
            }
        }
        root = box; m.addView(box, lp)
    }

    fun hide() {
        runCatching {
            exo?.stop()
            exo?.release()
            root?.let { wm?.removeView(it) }
        }
        exo = null; root = null; wm = null
    }
}
