package com.huanyu.palace

import android.graphics.Color
import android.media.MediaPlayer
import android.net.Uri
import android.os.Bundle
import android.view.Gravity
import android.view.MotionEvent
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import kotlin.random.Random

class PlayerActivity : AppCompatActivity(), SurfaceHolder.Callback {

    private lateinit var surfaceView: SurfaceView
    private lateinit var tvTitle: TextView
    private lateinit var tvCounter: TextView
    private lateinit var tvMute: TextView

    private var mp: MediaPlayer? = null
    private var surfaceReady = false
    private var prepared = false

    private var uris: ArrayList<String> = arrayListOf()
    private var titles: ArrayList<String> = arrayListOf()
    private var randomMode = false

    private var currentIndex = -1
    private val history = mutableListOf<Int>()
    private var muted = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.statusBarColor = Color.BLACK
        window.navigationBarColor = Color.BLACK

        uris = intent.getStringArrayListExtra("uris") ?: arrayListOf()
        titles = intent.getStringArrayListExtra("titles") ?: arrayListOf()
        currentIndex = intent.getIntExtra("index", 0)
        randomMode = intent.getBooleanExtra("randomMode", false)

        if (uris.isEmpty()) {
            finish()
            return
        }

        val root = FrameLayout(this).apply {
            setBackgroundColor(Color.BLACK)
        }

        surfaceView = SurfaceView(this).apply {
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT,
                Gravity.CENTER
            )
        }
        surfaceView.holder.addCallback(this)
        root.addView(surfaceView)

        val topBar = FrameLayout(this).apply {
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(56)
            )
        }

        tvTitle = TextView(this).apply {
            textSize = 15f
            setTextColor(Color.parseColor("#f5e9fc"))
            setPadding(dp(16), dp(16), dp(80), dp(8))
            setSingleLine()
        }
        topBar.addView(tvTitle, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ))

        tvCounter = TextView(this).apply {
            textSize = 12f
            setTextColor(Color.parseColor("#ffb6c1"))
            setPadding(dp(8), dp(4), dp(8), dp(4))
            background = android.graphics.drawable.GradientDrawable().apply {
                setColor(Color.parseColor("#b31e1a22"))
                cornerRadius = dp(16).toFloat()
            }
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.TOP or Gravity.END
            ).apply {
                setMargins(0, dp(12), dp(16), 0)
            }
        }
        topBar.addView(tvCounter)

        root.addView(topBar)

        val sideBar = android.widget.LinearLayout(this).apply {
            orientation = android.widget.LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.END or Gravity.CENTER_VERTICAL
            ).apply {
                setMargins(0, 0, dp(16), 0)
            }
        }

        fun makeBtn(label: String, onClick: () -> Unit): TextView {
            return TextView(this).apply {
                text = label
                textSize = 20f
                gravity = Gravity.CENTER
                setTextColor(Color.parseColor("#ffb6c1"))
                background = android.graphics.drawable.GradientDrawable().apply {
                    setColor(Color.parseColor("#b31e1a22"))
                    setStroke(dp(1), Color.parseColor("#ff69b4"))
                    cornerRadius = dp(24).toFloat()
                }
                layoutParams = android.widget.LinearLayout.LayoutParams(dp(48), dp(48)).apply {
                    setMargins(0, dp(8), 0, dp(8))
                }
                setOnClickListener { onClick() }
            }
        }

        sideBar.addView(makeBtn("↑") { prevRandom() })
        sideBar.addView(makeBtn("↓") { nextRandom() })
        tvMute = makeBtn("🔊") { toggleMute() }
        sideBar.addView(tvMute)

        root.addView(sideBar)

        // 上下滑动切视频 / 单击暂停播放
        var downY = 0f
        root.setOnTouchListener { _, ev ->
            when (ev.action) {
                MotionEvent.ACTION_DOWN -> {
                    downY = ev.y
                    true
                }
                MotionEvent.ACTION_UP -> {
                    val dy = ev.y - downY
                    when {
                        dy < -120 -> nextRandom()
                        dy > 120 -> prevRandom()
                        else -> togglePlayPause()
                    }
                    true
                }
                else -> true
            }
        }

        setContentView(root)

        mp = MediaPlayer().apply {
            setOnPreparedListener {
                prepared = true
                it.setVolume(if (muted) 0f else 1f, if (muted) 0f else 1f)
                adjustVideoSize()
                it.start()
            }
            setOnCompletionListener { nextRandom() }
        }

        playIndex(currentIndex, recordHistory = true)
    }

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

    private fun adjustVideoSize() {
        val player = mp ?: return
        val vw = player.videoWidth.toFloat()
        val vh = player.videoHeight.toFloat()
        if (vw <= 0f || vh <= 0f) return

        val dm = resources.displayMetrics
        val screenW = dm.widthPixels
        val screenH = dm.heightPixels
        val videoRatio = vw / vh
        val screenRatio = screenW.toFloat() / screenH

        val w: Int
        val h: Int
        if (videoRatio > screenRatio) {
            w = screenW
            h = (screenW / videoRatio).toInt()
        } else {
            h = screenH
            w = (screenH * videoRatio).toInt()
        }

        surfaceView.layoutParams = FrameLayout.LayoutParams(w, h, Gravity.CENTER)
    }

    private fun playIndex(idx: Int, recordHistory: Boolean) {
        if (idx !in uris.indices) return
        currentIndex = idx
        if (recordHistory) history.add(idx)

        tvTitle.text = titles.getOrElse(idx) { "视频 ${idx + 1}" }
        tvCounter.text = "${idx + 1} / ${uris.size}"

        val player = mp ?: return
        try {
            prepared = false
            player.reset()
            player.setDataSource(this, Uri.parse(uris[idx]))
            if (surfaceReady) {
                player.setDisplay(surfaceView.holder)
            }
            player.prepareAsync()
        } catch (e: Exception) {
            e.printStackTrace()
        }
    }

    private fun nextRandom() {
        if (uris.size <= 1) return
        var idx: Int
        do {
            idx = Random.nextInt(uris.size)
        } while (idx == currentIndex)
        playIndex(idx, recordHistory = true)
    }

    private fun prevRandom() {
        if (history.size >= 2) {
            history.removeAt(history.lastIndex)
            val prev = history.removeAt(history.lastIndex)
            playIndex(prev, recordHistory = false)
        } else {
            nextRandom()
        }
    }

    private fun toggleMute() {
        muted = !muted
        tvMute.text = if (muted) "🔇" else "🔊"
        mp?.setVolume(if (muted) 0f else 1f, if (muted) 0f else 1f)
    }

    private fun togglePlayPause() {
        val player = mp ?: return
        if (!prepared) return
        try {
            if (player.isPlaying) player.pause() else player.start()
        } catch (_: Exception) {}
    }

    override fun surfaceCreated(holder: SurfaceHolder) {
        surfaceReady = true
        mp?.setDisplay(holder)
    }

    override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) {}

    override fun surfaceDestroyed(holder: SurfaceHolder) {
        surfaceReady = false
    }

    override fun onDestroy() {
        super.onDestroy()
        mp?.release()
        mp = null
    }
}
