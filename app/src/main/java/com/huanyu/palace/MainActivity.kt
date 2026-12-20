package com.huanyu.palace

import android.Manifest
import android.content.ContentUris
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.media.MediaMetadataRetriever
import android.media.ThumbnailUtils
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import android.provider.Settings
import android.text.Editable
import android.text.TextWatcher
import android.util.LruCache
import android.util.Size
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.*
import androidx.appcompat.app.AppCompatActivity
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.RecyclerView
import java.util.concurrent.Executors
import kotlin.random.Random

data class VideoItem(
    val uri: Uri,
    val path: String,
    val name: String,
    val durationMs: Long,
    val sizeBytes: Long
)

class MainActivity : AppCompatActivity() {

    private val executor = Executors.newFixedThreadPool(4)
    private val mainHandler = Handler(Looper.getMainLooper())
    private val thumbCache = LruCache<String, Bitmap>(80)

    private val allVideos = mutableListOf<VideoItem>()
    private val shownVideos = mutableListOf<VideoItem>()

    private lateinit var adapter: VideoAdapter
    private lateinit var statsText: TextView
    private lateinit var searchBox: EditText
    private lateinit var grid: RecyclerView

    // 优先扫描这些文件夹关键词；找不到时自动回退显示全手机视频
    private val folderKeywords = listOf("莎莉士", "six", "欢愉")

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.statusBarColor = Color.parseColor("#0b0b0e")
        window.navigationBarColor = Color.parseColor("#0b0b0e")
        buildUi()
        requestPermissionAndScan()
    }

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

    private fun buildUi() {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.parseColor("#0b0b0e"))
            setPadding(dp(16), dp(18), dp(16), dp(10))
        }

        val title = TextView(this).apply {
            text = "欢愉之环"
            textSize = 22f
            setTextColor(Color.parseColor("#ffb6c1"))
            setTypeface(typeface, android.graphics.Typeface.BOLD)
            setPadding(0, 0, 0, dp(12))
        }
        root.addView(title)

        val toolbar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }

        searchBox = EditText(this).apply {
            hint = "🔍 搜索视频..."
            setHintTextColor(Color.parseColor("#6b5a77"))
            setTextColor(Color.parseColor("#f0eef5"))
            textSize = 14f
            setSingleLine()
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#17171c"))
                setStroke(dp(1), Color.parseColor("#2e1e2e"))
                cornerRadius = dp(20).toFloat()
            }
            setPadding(dp(14), dp(8), dp(14), dp(8))
        }

        val searchLp = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        searchLp.marginEnd = dp(8)
        toolbar.addView(searchBox, searchLp)

        val randomBtn = Button(this).apply {
            text = "🎲 随机"
            textSize = 13f
            setTextColor(Color.parseColor("#ffb6c1"))
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#1f1a24"))
                setStroke(dp(1), Color.parseColor("#ff69b4"))
                cornerRadius = dp(20).toFloat()
            }
            setPadding(dp(12), dp(6), dp(12), dp(6))
            setOnClickListener { openRandomPlayer() }
        }
        toolbar.addView(randomBtn)
        root.addView(toolbar)

        statsText = TextView(this).apply {
            text = "正在扫描视频..."
            textSize = 12f
            setTextColor(Color.parseColor("#a88bb9"))
            setPadding(dp(4), dp(8), 0, dp(8))
        }
        root.addView(statsText)

        grid = RecyclerView(this).apply {
            layoutManager = GridLayoutManager(this@MainActivity, 2)
            setBackgroundColor(Color.TRANSPARENT)
            clipToPadding = false
            setPadding(0, dp(4), 0, dp(20))
        }
        adapter = VideoAdapter()
        grid.adapter = adapter
        root.addView(grid, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT
        ))

        setContentView(root)

        searchBox.addTextChangedListener(object : TextWatcher {
            override fun afterTextChanged(s: Editable?) {
                filterVideos(s?.toString().orEmpty())
            }
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
        })
    }

    private fun requestPermissionAndScan() {
        val perm = if (Build.VERSION.SDK_INT >= 33)
            Manifest.permission.READ_MEDIA_VIDEO
        else
            Manifest.permission.READ_EXTERNAL_STORAGE

        if (checkSelfPermission(perm) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(perm), 100)
        } else {
            scanVideos()
        }
    }

    override fun onRequestPermissionsResult(
        requestCode: Int, permissions: Array<out String>, grantResults: IntArray
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == 100 && grantResults.isNotEmpty() &&
            grantResults[0] == PackageManager.PERMISSION_GRANTED
        ) {
            scanVideos()
        } else {
            statsText.text = "未授予视频权限，无法扫描本地视频"
        }
    }

    private fun scanVideos() {
        statsText.text = "正在扫描本地视频..."
        executor.execute {
            val list = mutableListOf<VideoItem>()

            val projection = arrayOf(
                MediaStore.Video.Media._ID,
                MediaStore.Video.Media.DISPLAY_NAME,
                MediaStore.Video.Media.DURATION,
                MediaStore.Video.Media.SIZE,
                MediaStore.Video.Media.DATA,
                MediaStore.Video.Media.RELATIVE_PATH
            )

            val cursor = contentResolver.query(
                MediaStore.Video.Media.EXTERNAL_CONTENT_URI,
                projection,
                null, null,
                "${MediaStore.Video.Media.DATE_MODIFIED} DESC"
            )

            cursor?.use { c ->
                val idIdx = c.getColumnIndexOrThrow(MediaStore.Video.Media._ID)
                val nameIdx = c.getColumnIndexOrThrow(MediaStore.Video.Media.DISPLAY_NAME)
                val durIdx = c.getColumnIndexOrThrow(MediaStore.Video.Media.DURATION)
                val sizeIdx = c.getColumnIndexOrThrow(MediaStore.Video.Media.SIZE)
                val dataIdx = c.getColumnIndexOrThrow(MediaStore.Video.Media.DATA)
                val relIdx = if (Build.VERSION.SDK_INT >= 29)
                    c.getColumnIndex(MediaStore.Video.Media.RELATIVE_PATH) else -1

                while (c.moveToNext()) {
                    val id = c.getLong(idIdx)
                    val name = c.getString(nameIdx) ?: "video.mp4"
                    if (!name.lowercase().endsWith(".mp4")) continue

                    val dur = c.getLong(durIdx)
                    val size = c.getLong(sizeIdx)
                    val path = c.getString(dataIdx) ?: ""
                    val rel = if (relIdx >= 0) c.getString(relIdx) ?: "" else ""
                    val uri = ContentUris.withAppendedId(
                        MediaStore.Video.Media.EXTERNAL_CONTENT_URI, id
                    )

                    list.add(VideoItem(uri, path, name, dur, size))
                }
            }

            val preferred = list.filter { v ->
                folderKeywords.any { k ->
                    v.path.contains(k, ignoreCase = true) ||
                    v.name.contains(k, ignoreCase = true)
                }
            }

            val finalList = (if (preferred.isNotEmpty()) preferred else list).toMutableList()

// 每次打开 App 随机排列
            finalList.shuffle()

            mainHandler.post {
                allVideos.clear()
                allVideos.addAll(finalList)
                shownVideos.clear()
                shownVideos.addAll(finalList)
                adapter.notifyDataSetChanged()
                statsText.text = "共 ${finalList.size} 个视频 · 每次打开随机排列"
            }
        }
    }

    private fun filterVideos(keyword: String) {
        val k = keyword.trim().lowercase()
        shownVideos.clear()
        if (k.isEmpty()) {
            shownVideos.addAll(allVideos)
        } else {
            shownVideos.addAll(allVideos.filter {
                it.name.lowercase().contains(k) || it.path.lowercase().contains(k)
            })
        }
        adapter.notifyDataSetChanged()
        statsText.text = "共 ${shownVideos.size} 个视频"
    }

    private fun openPlayer(index: Int, randomMode: Boolean) {
        if (allVideos.isEmpty()) return
        val uris = ArrayList<String>()
        val titles = ArrayList<String>()
        allVideos.forEach {
            uris.add(it.uri.toString())
            titles.add(it.name)
        }
        val intent = Intent(this, PlayerActivity::class.java).apply {
            putStringArrayListExtra("uris", uris)
            putStringArrayListExtra("titles", titles)
            putExtra("index", index)
            putExtra("randomMode", randomMode)
        }
        startActivity(intent)
    }

    private fun openRandomPlayer() {
        if (allVideos.isEmpty()) {
            Toast.makeText(this, "还没有扫描到视频", Toast.LENGTH_SHORT).show()
            return
        }
        val idx = Random.nextInt(allVideos.size)
        openPlayer(idx, true)
    }

    private fun openMiniWindow(item: VideoItem) {
        if (!Settings.canDrawOverlays(this)) {
            Toast.makeText(this, "请先允许“显示在其他应用上层”权限", Toast.LENGTH_LONG).show()
            startActivity(
                Intent(
                    Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                    Uri.parse("package:$packageName")
                )
            )
            return
        }

        val svc = Intent(this, FloatingPlayerService::class.java).apply {
            putExtra("uri", item.uri.toString())
            putExtra("title", item.name)
        }
        startService(svc)
    }

    private fun loadThumb(uri: Uri, path: String): Bitmap? {
        return try {
            if (Build.VERSION.SDK_INT >= 29) {
                contentResolver.loadThumbnail(uri, Size(480, 270), null)
            } else {
                @Suppress("DEPRECATION")
                ThumbnailUtils.createVideoThumbnail(
                    path, MediaStore.Video.Thumbnails.MINI_KIND
                ) ?: run {
                    val mmr = MediaMetadataRetriever()
                    mmr.setDataSource(path)
                    val bmp = mmr.getFrameAtTime(0, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
                    mmr.release()
                    bmp
                }
            }
        } catch (e: Exception) {
            null
        }
    }

    private fun makePlaceholder(): GradientDrawable {
        return GradientDrawable(
            GradientDrawable.Orientation.TL_BR,
            intArrayOf(
                Color.parseColor("#ff69b4"),
                Color.parseColor("#ba55d3"),
                Color.parseColor("#1a0f1f")
            )
        )
    }

    private fun formatDuration(ms: Long): String {
        val sec = ms / 1000
        return "%d:%02d".format(sec / 60, sec % 60)
    }

    private fun formatSize(bytes: Long): String {
        return "%.1f MB".format(bytes / (1024.0 * 1024.0))
    }

    inner class VideoAdapter : RecyclerView.Adapter<VideoAdapter.VH>() {

        inner class VH(val card: LinearLayout) : RecyclerView.ViewHolder(card) {
            val thumb: ImageView = ImageView(this@MainActivity)
            val durationBadge: TextView = TextView(this@MainActivity)
            val sizeText: TextView = TextView(this@MainActivity)
            val miniBtn: TextView = TextView(this@MainActivity)
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
            val card = LinearLayout(this@MainActivity).apply {
                orientation = LinearLayout.VERTICAL
                background = GradientDrawable().apply {
                    setColor(Color.parseColor("#17171c"))
                    cornerRadius = dp(16).toFloat()
                    setStroke(dp(1), Color.parseColor("#2a1e2e"))
                }
                clipToOutline = true
            }

            val lp = RecyclerView.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                setMargins(dp(6), dp(6), dp(6), dp(6))
            }
            card.layoutParams = lp

            val vh = VH(card)

            val thumbWrapper = FrameLayout(this@MainActivity).apply {
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, dp(190)
                )
            }

            vh.thumb.apply {
                layoutParams = FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT
                )
                scaleType = ImageView.ScaleType.CENTER_CROP
                setBackgroundColor(Color.parseColor("#0d0d12"))
            }
            thumbWrapper.addView(vh.thumb)

            vh.durationBadge.apply {
                textSize = 11f
                setTextColor(Color.WHITE)
                background = GradientDrawable().apply {
                    setColor(Color.parseColor("#cc0a080e"))
                    cornerRadius = dp(4).toFloat()
                }
                setPadding(dp(6), dp(2), dp(6), dp(2))
                layoutParams = FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    Gravity.BOTTOM or Gravity.END
                ).apply {
                    setMargins(0, 0, dp(8), dp(8))
                }
            }
            thumbWrapper.addView(vh.durationBadge)

            vh.miniBtn.apply {
                text = "🪟"
                textSize = 13f
                gravity = Gravity.CENTER
                setTextColor(Color.parseColor("#ffb6c1"))
                background = GradientDrawable().apply {
                    setColor(Color.parseColor("#cc1e1a22"))
                    setStroke(dp(1), Color.parseColor("#ff69b4"))
                    cornerRadius = dp(14).toFloat()
                }
                layoutParams = FrameLayout.LayoutParams(dp(30), dp(30), Gravity.TOP or Gravity.END).apply {
                    setMargins(0, dp(8), dp(8), 0)
                }
            }
            thumbWrapper.addView(vh.miniBtn)

            card.addView(thumbWrapper)

            val info = LinearLayout(this@MainActivity).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(10), dp(8), dp(10), dp(10))
            }

            vh.sizeText.apply {
                textSize = 12f
                setTextColor(Color.parseColor("#b9a7c9"))
            }
            info.addView(vh.sizeText, LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f
            ))

            val tag = TextView(this@MainActivity).apply {
                text = "● MP4"
                textSize = 11f
                setTextColor(Color.parseColor("#ba55d3"))
            }
            info.addView(tag)

            card.addView(info)

            return vh
        }

        override fun onBindViewHolder(holder: VH, position: Int) {
            val item = shownVideos[position]

            holder.durationBadge.text = formatDuration(item.durationMs)
            holder.sizeText.text = formatSize(item.sizeBytes)

            val key = item.uri.toString()
            val cached = thumbCache.get(key)
            if (cached != null) {
                holder.thumb.setImageBitmap(cached)
                holder.thumb.tag = null
            } else {
                holder.thumb.setImageDrawable(makePlaceholder())
                holder.thumb.tag = key
                executor.execute {
                    val bmp = loadThumb(item.uri, item.path)
                    if (bmp != null) {
                        thumbCache.put(key, bmp)
                        mainHandler.post {
                            if (holder.thumb.tag == key) {
                                holder.thumb.setImageBitmap(bmp)
                            }
                        }
                    }
                }
            }

            holder.card.setOnClickListener {
                openPlayer(position, false)
            }

            holder.miniBtn.setOnClickListener {
                openMiniWindow(item)
            }
        }

        override fun getItemCount(): Int = shownVideos.size
    }

    override fun onDestroy() {
        super.onDestroy()
        executor.shutdown()
    }
}
