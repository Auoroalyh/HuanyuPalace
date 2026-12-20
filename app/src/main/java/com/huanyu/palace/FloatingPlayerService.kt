package com.huanyu.palace

import android.app.Service
import android.content.Context
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.media.MediaPlayer
import android.net.Uri
import android.os.Build
import android.os.IBinder
import android.view.Gravity
import android.view.MotionEvent
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.view.View
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView

class FloatingPlayerService : Service() {

    private lateinit var windowManager: WindowManager
    private val handles = mutableListOf<Handle>()

    data class Handle(
        val root: FrameLayout,
        val params: WindowManager.LayoutParams,
        val mp: MediaPlayer
    )

    override fun onCreate() {
        super.onCreate()
        windowManager = getSystemService(Context.WINDOW_SERVICE) as WindowManager
    }

    override fun onBind(intent: android.content.Intent?): IBinder? = null

    override fun onStartCommand(intent: android.content.Intent?, flags: Int, startId: Int): Int {
        val uriStr = intent?.getStringExtra("uri") ?: return START_NOT_STICKY
        val title = intent.getStringExtra("title") ?: ""
        addWindow(Uri.parse(uriStr), title)
        return START_STICKY
    }

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

    private fun addWindow(uri: Uri, title: String) {
        val root = FrameLayout(this).apply {
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#17171c"))
                setStroke(dp(2), Color.parseColor("#ff69b4"))
                cornerRadius = dp(12).toFloat()
            }
            clipToOutline = true
        }

        val width = dp(280)
        val height = dp(190)

        val type = if (Build.VERSION.SDK_INT >= 26)
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        else
            @Suppress("DEPRECATION") WindowManager.LayoutParams.TYPE_PHONE

        val params = WindowManager.LayoutParams(
            width,
            height,
            type,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                    WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = dp(30) + handles.size * dp(24)
            y = dp(160) + handles.size * dp(36)
        }

        val surface = SurfaceView(this).apply {
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
        }
        root.addView(surface)

        val topBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(8), dp(4), dp(8), dp(4))
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#cc0b0b0e"))
                cornerRadius = dp(8).toFloat()
            }
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.WRAP_CONTENT,
                Gravity.TOP
            )
        }

        val tvTitle = TextView(this).apply {
            text = title
            textSize = 11f
            setTextColor(Color.parseColor("#f5e9fc"))
            setSingleLine()
        }
        topBar.addView(tvTitle, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))

        val muteBtn = TextView(this).apply {
            text = "🔊"
            textSize = 14f
            setTextColor(Color.parseColor("#ffb6c1"))
            setPadding(dp(8), 0, dp(8), 0)
        }
        topBar.addView(muteBtn)

        val closeBtn = TextView(this).apply {
            text = "✕"
            textSize = 14f
            setTextColor(Color.parseColor("#ffb6c1"))
            setPadding(dp(8), 0, dp(4), 0)
        }
        topBar.addView(closeBtn)

        root.addView(topBar)

        val mp = MediaPlayer()
        var muted = false

        muteBtn.setOnClickListener {
            muted = !muted
            muteBtn.text = if (muted) "🔇" else "🔊"
            mp.setVolume(if (muted) 0f else 1f, if (muted) 0f else 1f)
        }

        val handle = Handle(root, params, mp)
        handles.add(handle)

        closeBtn.setOnClickListener {
            removeHandle(handle)
        }

        // 拖动
        var startX = 0
        var startY = 0
        var touchX = 0f
        var touchY = 0f
        topBar.setOnTouchListener { _, ev ->
            when (ev.action) {
                MotionEvent.ACTION_DOWN -> {
                    startX = params.x
                    startY = params.y
                    touchX = ev.rawX
                    touchY = ev.rawY
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    params.x = startX + (ev.rawX - touchX).toInt()
                    params.y = startY + (ev.rawY - touchY).toInt()
                    windowManager.updateViewLayout(root, params)
                    true
                }
                else -> false
            }
        }

        surface.holder.addCallback(object : SurfaceHolder.Callback {
            override fun surfaceCreated(holder: SurfaceHolder) {
                try {
                    mp.setDataSource(applicationContext, uri)
                    mp.setDisplay(holder)
                    mp.setOnPreparedListener {
                        it.isLooping = true
                        it.setVolume(1f, 1f)
                        it.start()
                    }
                    mp.prepareAsync()
                } catch (e: Exception) {
                    e.printStackTrace()
                }
            }
            override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) {}
            override fun surfaceDestroyed(holder: SurfaceHolder) {}
        })

        try {
            windowManager.addView(root, params)
        } catch (e: Exception) {
            e.printStackTrace()
            handles.remove(handle)
            mp.release()
        }
    }

    private fun removeHandle(handle: Handle) {
        try {
            handle.mp.release()
        } catch (_: Exception) {}
        try {
            windowManager.removeView(handle.root)
        } catch (_: Exception) {}
        handles.remove(handle)
        if (handles.isEmpty()) stopSelf()
    }

    override fun onDestroy() {
        super.onDestroy()
        handles.toList().forEach { removeHandle(it) }
    }
}
