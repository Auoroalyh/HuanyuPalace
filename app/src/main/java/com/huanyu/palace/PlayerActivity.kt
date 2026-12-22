

package com.huanyu.palace

import android.app.Activity
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.media.MediaPlayer
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.MotionEvent
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.TextView
import kotlin.random.Random

class PlayerActivity : Activity(), SurfaceHolder.Callback {

    private lateinit var surfaceView: SurfaceView
    private lateinit var tvTitle: TextView
    private lateinit var tvCounter: TextView
    private lateinit var tvMute: TextView
    private lateinit var tvPlayPause: TextView
    private lateinit var tvCurrentTime: TextView
    private lateinit var tvTotalTime: TextView
    private lateinit var seekBar: SeekBar

    private lateinit var topBar: View
    private lateinit var sideBar: View
    private lateinit var bottomPanel: View

    private var mp: MediaPlayer? = null
    private var surfaceReady = false
    private var prepared = false
    private var userSeeking = false
    private var controlsVisible = true

    private var uris: ArrayList<String> = arrayListOf()
    private var titles: ArrayList<String> = arrayListOf()
    private var randomMode = false

    private var currentIndex = -1
    private val history = mutableListOf<Int>()
    private var muted = false

    private val handler = Handler(Looper.getMainLooper())

    private val autoHideRunnable = Runnable {
        val player = mp

        if (prepared && player != null) {
            try {
                if (player.isPlaying) {
                    setControlsVisible(false)
                }
            } catch (_: Exception) {
            }
        }
    }

    private val progressRunnable = object : Runnable {
        override fun run() {
            val player = mp

            if (player != null && prepared) {
                try {
                    val duration = player.duration
                    val position = player.currentPosition

                    if (duration > 0) {
                        if (!userSeeking) {
                            seekBar.progress =
                                ((position.toLong() * 1000L) / duration)
                                    .toInt()
                                    .coerceIn(0, 1000)
                        }

                        tvCurrentTime.text = formatTime(position)
                        tvTotalTime.text = formatTime(duration)
                    }

                    tvPlayPause.text =
                        if (player.isPlaying) "⏸" else "▶"

                } catch (_: Exception) {
                }
            }

            handler.postDelayed(this, 500)
        }
    }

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

        buildPlayerUi()

        mp = MediaPlayer().apply {

            setOnPreparedListener {
                prepared = true

                try {
                    it.setVolume(
                        if (muted) 0f else 1f,
                        if (muted) 0f else 1f
                    )

                    adjustVideoSize()

                    seekBar.progress = 0
                    tvCurrentTime.text = "00:00"
                    tvTotalTime.text = formatTime(it.duration)

                    it.start()
                    tvPlayPause.text = "⏸"

                    setControlsVisible(true)
                    scheduleAutoHide()

                } catch (e: Exception) {
                    e.printStackTrace()
                }
            }

            setOnCompletionListener {
                nextRandom()
            }

            setOnErrorListener { _, _, _ ->
                prepared = false
                tvPlayPause.text = "▶"
                setControlsVisible(true)
                true
            }

            setOnSeekCompleteListener {
                updateProgressNow()
            }
        }

        playIndex(currentIndex, recordHistory = true)

        handler.post(progressRunnable)
    }

    private fun dp(v: Int): Int {
        return (v * resources.displayMetrics.density).toInt()
    }

    private fun buildPlayerUi() {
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

        // Tap video to show/hide controls.
        // Swipe up/down to switch videos.
        var downY = 0f
        var downX = 0f

        surfaceView.setOnTouchListener { _, ev ->
            when (ev.action) {
                MotionEvent.ACTION_DOWN -> {
                    downY = ev.y
                    downX = ev.x
                    true
                }

                MotionEvent.ACTION_UP -> {
                    val dy = ev.y - downY
                    val dx = ev.x - downX

                    when {
                        dy < -dp(80) -> nextRandom()
                        dy > dp(80) -> prevRandom()
                        kotlin.math.abs(dx) > dp(80) -> {
                            toggleControlsManually()
                        }
                        else -> {
                            toggleControlsManually()
                        }
                    }

                    true
                }

                else -> true
            }
        }

        topBar = FrameLayout(this)

        tvTitle = TextView(this).apply {
            textSize = 15f
            setTextColor(Color.parseColor("#f5e9fc"))
            setPadding(dp(16), dp(16), dp(80), dp(8))
            setSingleLine()
            ellipsize = android.text.TextUtils.TruncateAt.END
        }

        (topBar as FrameLayout).addView(
            tvTitle,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        )

        tvCounter = TextView(this).apply {
            textSize = 12f
            setTextColor(Color.parseColor("#ffb6c1"))
            setPadding(dp(8), dp(4), dp(8), dp(4))
            background = roundedBackground("#b31e1a22", "#00000000")

            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.TOP or Gravity.END
            ).apply {
                setMargins(0, dp(12), dp(16), 0)
            }
        }

        (topBar as FrameLayout).addView(tvCounter)

        root.addView(
            topBar,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                dp(56),
                Gravity.TOP
            )
        )

        sideBar = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
        }

        (sideBar as LinearLayout).addView(
            makeButton("↑") { prevRandom() }
        )

        (sideBar as LinearLayout).addView(
            makeButton("↓") { nextRandom() }
        )

        tvMute = makeButton("🔊") {
            toggleMute()
            scheduleAutoHide()
        }

        (sideBar as LinearLayout).addView(tvMute)

        root.addView(
            sideBar,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.END or Gravity.CENTER_VERTICAL
            ).apply {
                setMargins(0, 0, dp(16), dp(30))
            }
        )

        bottomPanel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(12), dp(16), dp(18))
            background = GradientDrawable(
                GradientDrawable.Orientation.TOP_BOTTOM,
                intArrayOf(
                    Color.parseColor("#00100D14"),
                    Color.parseColor("#E6100D14")
                )
            )

            setOnTouchListener { _, _ ->
                scheduleAutoHide()
                false
            }
        }

        val timeRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }

        tvCurrentTime = TextView(this).apply {
            text = "00:00"
            textSize = 12f
            setTextColor(Color.WHITE)
        }

        tvTotalTime = TextView(this).apply {
            text = "00:00"
            textSize = 12f
            setTextColor(Color.parseColor("#c9b7d3"))
            gravity = Gravity.END
        }

        timeRow.addView(
            tvCurrentTime,
            LinearLayout.LayoutParams(
                0,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                1f
            )
        )

        timeRow.addView(tvTotalTime)

        (bottomPanel as LinearLayout).addView(timeRow)

        seekBar = SeekBar(this).apply {
            max = 1000
            progress = 0

            progressTintList =
                android.content.res.ColorStateList.valueOf(
                    Color.parseColor("#ff69b4")
                )

            thumbTintList =
                android.content.res.ColorStateList.valueOf(
                    Color.parseColor("#ffb6c1")
                )

            progressBackgroundTintList =
                android.content.res.ColorStateList.valueOf(
                    Color.parseColor("#66555555")
                )

            setOnSeekBarChangeListener(object :
                SeekBar.OnSeekBarChangeListener {

                override fun onStartTrackingTouch(bar: SeekBar) {
                    userSeeking = true
                    showControlsAndSchedule()
                }

                override fun onProgressChanged(
                    bar: SeekBar,
                    progress: Int,
                    fromUser: Boolean
                ) {
                    if (fromUser && prepared) {
                        val duration = mp?.duration ?: 0

                        if (duration > 0) {
                            val target =
                                (duration.toLong() * progress / 1000L).toInt()

                            tvCurrentTime.text = formatTime(target)
                        }
                    }
                }

                override fun onStopTrackingTouch(bar: SeekBar) {
                    val player = mp

                    if (player != null && prepared) {
                        try {
                            val duration = player.duration

                            val target =
                                (duration.toLong() * bar.progress / 1000L)
                                    .toInt()

                            player.seekTo(target)
                        } catch (e: Exception) {
                            e.printStackTrace()
                        }
                    }

                    userSeeking = false
                    scheduleAutoHide()
                }
            })
        }

        (bottomPanel as LinearLayout).addView(
            seekBar,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                dp(38)
            )
        )

        val buttonRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            setPadding(0, dp(4), 0, 0)
        }

        tvPlayPause = makeButton("▶") {
            togglePlayPause()
        }

        buttonRow.addView(tvPlayPause)

        val hint = TextView(this).apply {
            text = "  点击画面显示/隐藏 · 上下滑动切换"
            textSize = 11f
            setTextColor(Color.parseColor("#c9b7d3"))
            gravity = Gravity.CENTER_VERTICAL
        }

        buttonRow.addView(hint)

        (bottomPanel as LinearLayout).addView(buttonRow)

        root.addView(
            bottomPanel,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.BOTTOM
            )
        )

        setContentView(root)
    }

    private fun setControlsVisible(visible: Boolean) {
        controlsVisible = visible

        val visibility =
            if (visible) View.VISIBLE else View.GONE

        topBar.visibility = visibility
        sideBar.visibility = visibility
        bottomPanel.visibility = visibility

        if (!visible) {
            handler.removeCallbacks(autoHideRunnable)
        }
    }

    private fun scheduleAutoHide() {
        handler.removeCallbacks(autoHideRunnable)

        val player = mp

        if (prepared && player != null) {
            try {
                if (player.isPlaying) {
                    handler.postDelayed(autoHideRunnable, 3000)
                }
            } catch (_: Exception) {
            }
        }
    }

    private fun showControlsAndSchedule() {
        setControlsVisible(true)
        scheduleAutoHide()
    }

    private fun toggleControlsManually() {
        if (controlsVisible) {
            setControlsVisible(false)
        } else {
            showControlsAndSchedule()
        }
    }

    private fun roundedBackground(
        color: String,
        stroke: String
    ): GradientDrawable {
        return GradientDrawable().apply {
            setColor(Color.parseColor(color))
            setStroke(dp(1), Color.parseColor(stroke))
            cornerRadius = dp(20).toFloat()
        }
    }

    private fun makeButton(
        label: String,
        onClick: () -> Unit
    ): TextView {
        return TextView(this).apply {
            text = label
            textSize = 20f
            gravity = Gravity.CENTER
            setTextColor(Color.parseColor("#ffb6c1"))

            background = GradientDrawable().apply {
                setColor(Color.parseColor("#b31e1a22"))
                setStroke(dp(1), Color.parseColor("#ff69b4"))
                cornerRadius = dp(24).toFloat()
            }

            layoutParams = LinearLayout.LayoutParams(
                dp(48),
                dp(48)
            ).apply {
                setMargins(dp(5), dp(5), dp(5), dp(5))
            }

            setOnClickListener {
                onClick()
                scheduleAutoHide()
            }
        }
    }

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

        surfaceView.layoutParams =
            FrameLayout.LayoutParams(w, h, Gravity.CENTER)
    }

    private fun playIndex(idx: Int, recordHistory: Boolean) {
        if (idx !in uris.indices) return

        currentIndex = idx

        if (recordHistory) {
            history.add(idx)
        }

        tvTitle.text = titles.getOrElse(idx) {
            "视频 ${idx + 1}"
        }

        tvCounter.text = "${idx + 1} / ${uris.size}"

        prepared = false
        userSeeking = false

        handler.removeCallbacks(autoHideRunnable)

        seekBar.progress = 0
        tvCurrentTime.text = "00:00"
        tvTotalTime.text = "00:00"
        tvPlayPause.text = "▶"

        setControlsVisible(true)

        val player = mp ?: return

        try {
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

        mp?.setVolume(
            if (muted) 0f else 1f,
            if (muted) 0f else 1f
        )
    }

    private fun togglePlayPause() {
        val player = mp ?: return

        if (!prepared) return

        try {
            if (player.isPlaying) {
                player.pause()
                tvPlayPause.text = "▶"

                handler.removeCallbacks(autoHideRunnable)
                setControlsVisible(true)

            } else {
                player.start()
                tvPlayPause.text = "⏸"

                showControlsAndSchedule()
            }

        } catch (_: Exception) {
        }
    }

    private fun updateProgressNow() {
        val player = mp ?: return

        if (!prepared || userSeeking) return

        try {
            val duration = player.duration
            val position = player.currentPosition

            if (duration > 0) {
                seekBar.progress =
                    ((position.toLong() * 1000L) / duration)
                        .toInt()
                        .coerceIn(0, 1000)

                tvCurrentTime.text = formatTime(position)
                tvTotalTime.text = formatTime(duration)
            }
        } catch (_: Exception) {
        }
    }

    private fun formatTime(ms: Int): String {
        val totalSeconds = (ms / 1000).coerceAtLeast(0)
        val hours = totalSeconds / 3600
        val minutes = (totalSeconds % 3600) / 60
        val seconds = totalSeconds % 60

        return if (hours > 0) {
            "%d:%02d:%02d".format(hours, minutes, seconds)
        } else {
            "%02d:%02d".format(minutes, seconds)
        }
    }

    override fun surfaceCreated(holder: SurfaceHolder) {
        surfaceReady = true

        try {
            mp?.setDisplay(holder)
        } catch (_: Exception) {
        }
    }

    override fun surfaceChanged(
        holder: SurfaceHolder,
        width: Int,
        height: Int,
        format: Int
    ) {
    }

    override fun surfaceDestroyed(holder: SurfaceHolder) {
        surfaceReady = false
    }

    override fun onDestroy() {
        handler.removeCallbacks(progressRunnable)
        handler.removeCallbacks(autoHideRunnable)

        prepared = false

        try {
            mp?.release()
        } catch (_: Exception) {
        }

        mp = null

        super.onDestroy()
    }
}

