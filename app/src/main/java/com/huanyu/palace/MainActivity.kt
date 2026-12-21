package com.huanyu.palace

import android.app.Activity
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.text.Editable
import android.text.TextWatcher
import android.util.LruCache
import android.util.Size
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.*
import androidx.documentfile.provider.DocumentFile
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.RecyclerView
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import kotlin.random.Random

data class VideoItem(
    val uri: Uri,
    val path: String,
    val name: String,
    val durationMs: Long,
    val sizeBytes: Long
)

class MainActivity : Activity() {

    // 3 workers are enough for visible thumbnails without overwhelming storage I/O.
    private val executor = Executors.newFixedThreadPool(3)
    private val mainHandler = Handler(Looper.getMainLooper())

    // In-memory cache only; it is cleared when Android destroys the app process.
    private val thumbCache =
        object : LruCache<String, Bitmap>(80 * 1024) {
            override fun sizeOf(key: String, value: Bitmap): Int {
                return (value.byteCount / 1024).coerceAtLeast(1)
            }
        }

    private val durationCache = ConcurrentHashMap<String, Long>()
    private val loadingKeys = ConcurrentHashMap.newKeySet<String>()

    private val allVideos = mutableListOf<VideoItem>()
    private val shownVideos = mutableListOf<VideoItem>()

    private lateinit var adapter: VideoAdapter
    private lateinit var statsText: TextView
    private lateinit var searchBox: EditText
    private lateinit var grid: RecyclerView

    private val prefs by lazy {
        getSharedPreferences("video_folder", MODE_PRIVATE)
    }

    companion object {
        private const val REQUEST_FOLDER = 200
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        window.statusBarColor = Color.parseColor("#0b0b0e")
        window.navigationBarColor = Color.parseColor("#0b0b0e")

        buildUi()
        loadSavedFolderOrChoose()
    }

    private fun dp(v: Int): Int {
        return (v * resources.displayMetrics.density).toInt()
    }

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

        val searchLp = LinearLayout.LayoutParams(
            0,
            ViewGroup.LayoutParams.WRAP_CONTENT,
            1f
        ).apply { marginEnd = dp(6) }
        toolbar.addView(searchBox, searchLp)

        val folderBtn = Button(this).apply {
            text = "📁"
            textSize = 13f
            setTextColor(Color.parseColor("#ffb6c1"))
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#1f1a24"))
                setStroke(dp(1), Color.parseColor("#ff69b4"))
                cornerRadius = dp(20).toFloat()
            }
            setPadding(dp(8), dp(6), dp(8), dp(6))
            setOnClickListener { chooseFolder() }
        }
        toolbar.addView(folderBtn)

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

        // Only schedule work for items currently on screen. When scrolling stops,
        // the newly visible cards are loaded first.
        grid.addOnScrollListener(object : RecyclerView.OnScrollListener() {
            override fun onScrolled(recyclerView: RecyclerView, dx: Int, dy: Int) {
                requestVisibleMedia()
            }

            override fun onScrollStateChanged(
                recyclerView: RecyclerView,
                newState: Int
            ) {
                if (newState == RecyclerView.SCROLL_STATE_IDLE) {
                    requestVisibleMedia()
                }
            }
        })

        root.addView(
            grid,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                0,
                1f
            )
        )
        setContentView(root)

        searchBox.addTextChangedListener(object : TextWatcher {
            override fun afterTextChanged(s: Editable?) {
                filterVideos(s?.toString().orEmpty())
            }
            override fun beforeTextChanged(
                s: CharSequence?, start: Int, count: Int, after: Int
            ) {}
            override fun onTextChanged(
                s: CharSequence?, start: Int, before: Int, count: Int
            ) {}
        })
    }

    private fun chooseFolder() {
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT_TREE).apply {
            addFlags(
                Intent.FLAG_GRANT_READ_URI_PERMISSION or
                    Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION
            )
        }
        startActivityForResult(intent, REQUEST_FOLDER)
    }

    @Deprecated("Deprecated in Android API")
    override fun onActivityResult(
        requestCode: Int,
        resultCode: Int,
        data: Intent?
    ) {
        super.onActivityResult(requestCode, resultCode, data)

        if (requestCode == REQUEST_FOLDER && resultCode == Activity.RESULT_OK) {
            val uri = data?.data ?: return
            val flags = data.flags and (
                Intent.FLAG_GRANT_READ_URI_PERMISSION or
                    Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                )

            try {
                contentResolver.takePersistableUriPermission(uri, flags)
            } catch (e: Exception) {
                android.util.Log.e("VideoFolder", "保存文件夹权限失败", e)
            }

            prefs.edit().putString("tree_uri", uri.toString()).apply()
            scanVideosFromFolder(uri)
        }
    }

    private fun loadSavedFolderOrChoose() {
        val saved = prefs.getString("tree_uri", null)
        if (saved.isNullOrEmpty()) {
            chooseFolder()
            return
        }

        try {
            scanVideosFromFolder(Uri.parse(saved))
        } catch (e: Exception) {
            chooseFolder()
        }
    }

    // Scan only files directly inside the selected folder; do not enter subfolders.
    // Duration and thumbnails are deliberately NOT read during this quick scan.
    private fun scanVideosFromFolder(treeUri: Uri) {
        statsText.text = "正在快速读取视频列表..."

        executor.execute {
            val found = mutableListOf<VideoItem>()

            try {
                val root = DocumentFile.fromTreeUri(this, treeUri)
                if (root != null && root.exists()) {
                    for (file in root.listFiles()) {
                        try {
                            if (!file.isFile) continue
                            val name = file.name ?: continue
                            if (!name.endsWith(".mp4", ignoreCase = true)) continue

                            found.add(
                                VideoItem(
                                    uri = file.uri,
                                    path = name,
                                    name = name,
                                    durationMs = 0L,
                                    sizeBytes = file.length()
                                )
                            )
                        } catch (e: Exception) {
                            android.util.Log.e("VideoFolder", "读取文件失败", e)
                        }
                    }
                }
            } catch (e: Exception) {
                android.util.Log.e("VideoFolder", "扫描失败", e)
            }

            found.shuffle()

            mainHandler.post {
                allVideos.clear()
                allVideos.addAll(found)
                shownVideos.clear()
                shownVideos.addAll(found)
                adapter.notifyDataSetChanged()
                statsText.text = "共 ${found.size} 个视频 · 每次打开随机排列"
                grid.post { requestVisibleMedia() }
            }
        }
    }

    private fun requestVisibleMedia() {
        if (!::grid.isInitialized || !::adapter.isInitialized) return
        val manager = grid.layoutManager as? GridLayoutManager ?: return
        val first = manager.findFirstVisibleItemPosition()
        val last = manager.findLastVisibleItemPosition()
        if (first == RecyclerView.NO_POSITION || last == RecyclerView.NO_POSITION) return

        // The visible range is normally just a few cards, so these jobs are
        // submitted before any later range is considered.
        for (position in first..last) {
            val item = shownVideos.getOrNull(position) ?: continue
            scheduleMediaLoad(item)
        }
    }

    private fun scheduleMediaLoad(item: VideoItem) {
        val key = item.uri.toString()
        val needThumb = thumbCache.get(key) == null
        val needDuration = !durationCache.containsKey(key)
        if (!needThumb && !needDuration) return
        if (!loadingKeys.add(key)) return

        executor.execute {
            var bitmap: Bitmap? = null
            if (needThumb) {
                bitmap = loadThumb(item.uri, item.path)
                if (bitmap != null) thumbCache.put(key, bitmap)
            }

            if (needDuration) {
                durationCache[key] = getDuration(item.uri)
            }

            loadingKeys.remove(key)

            mainHandler.post {
                val currentIndex = shownVideos.indexOf(item)
                if (currentIndex >= 0) {
                    adapter.notifyItemChanged(currentIndex)
                }
            }
        }
    }

    private fun getDuration(uri: Uri): Long {
        val retriever = MediaMetadataRetriever()
        return try {
            retriever.setDataSource(this, uri)
            retriever.extractMetadata(
                MediaMetadataRetriever.METADATA_KEY_DURATION
            )?.toLongOrNull() ?: 0L
        } catch (e: Exception) {
            0L
        } finally {
            try {
                retriever.release()
            } catch (_: Exception) {
            }
        }
    }

    private fun filterVideos(keyword: String) {
        val k = keyword.trim().lowercase()
        shownVideos.clear()

        if (k.isEmpty()) {
            shownVideos.addAll(allVideos)
        } else {
            shownVideos.addAll(
                allVideos.filter {
                    it.name.lowercase().contains(k) ||
                        it.path.lowercase().contains(k)
                }
            )
        }

        adapter.notifyDataSetChanged()
        statsText.text = "共 ${shownVideos.size} 个视频"
        grid.scrollToPosition(0)
        grid.post { requestVisibleMedia() }
    }

    private fun openPlayer(index: Int, randomMode: Boolean) {
        if (index !in allVideos.indices) return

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
        openPlayer(Random.nextInt(allVideos.size), true)
    }

    private fun openMiniWindow(item: VideoItem) {
        if (!Settings.canDrawOverlays(this)) {
            Toast.makeText(
                this,
                "请先允许“显示在其他应用上层”权限",
                Toast.LENGTH_LONG
            ).show()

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
        try {
            val bitmap = contentResolver.loadThumbnail(
                uri,
                Size(480, 270),
                null
            )
            if (bitmap != null) return bitmap
        } catch (e: Exception) {
            android.util.Log.e(
                "VideoThumb",
                "系统缩略图读取失败：$path",
                e
            )
        }

        val retriever = MediaMetadataRetriever()
        return try {
            contentResolver.openFileDescriptor(uri, "r")?.use { pfd ->
                retriever.setDataSource(pfd.fileDescriptor)
                retriever.getFrameAtTime(
                    1_000_000L,
                    MediaMetadataRetriever.OPTION_CLOSEST_SYNC
                ) ?: retriever.getFrameAtTime(
                    0L,
                    MediaMetadataRetriever.OPTION_CLOSEST_SYNC
                )
            }
        } catch (e: Exception) {
            android.util.Log.e(
                "VideoThumb",
                "视频帧提取失败：$path",
                e
            )
            null
        } finally {
            try {
                retriever.release()
            } catch (_: Exception) {
            }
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

    inner class VideoAdapter :
        RecyclerView.Adapter<VideoAdapter.VH>() {

        inner class VH(val card: LinearLayout) : RecyclerView.ViewHolder(card) {
            val thumb = ImageView(this@MainActivity)
            val durationBadge = TextView(this@MainActivity)
            val nameText = TextView(this@MainActivity)
            val sizeText = TextView(this@MainActivity)
            val miniBtn = TextView(this@MainActivity)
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

            card.layoutParams = RecyclerView.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                setMargins(dp(6), dp(6), dp(6), dp(6))
            }

            val vh = VH(card)
            val thumbWrapper = FrameLayout(this@MainActivity).apply {
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    dp(190)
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
                layoutParams = FrameLayout.LayoutParams(
                    dp(30),
                    dp(30),
                    Gravity.TOP or Gravity.END
                ).apply {
                    setMargins(0, dp(8), dp(8), 0)
                }
            }
            thumbWrapper.addView(vh.miniBtn)
            card.addView(thumbWrapper)

            val info = LinearLayout(this@MainActivity).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(10), dp(7), dp(10), dp(10))
            }

            vh.nameText.apply {
                textSize = 12f
                maxLines = 2
                ellipsize = android.text.TextUtils.TruncateAt.END
                setTextColor(Color.parseColor("#f0dce9"))
            }
            info.addView(
                vh.nameText,
                LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                )
            )

            val bottomInfo = LinearLayout(this@MainActivity).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(0, dp(5), 0, 0)
            }

            vh.sizeText.apply {
                textSize = 11f
                setTextColor(Color.parseColor("#b9a7c9"))
            }
            bottomInfo.addView(
                vh.sizeText,
                LinearLayout.LayoutParams(
                    0,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    1f
                )
            )

            val tag = TextView(this@MainActivity).apply {
                text = "● MP4"
                textSize = 11f
                setTextColor(Color.parseColor("#ba55d3"))
            }
            bottomInfo.addView(tag)
            info.addView(bottomInfo)
            card.addView(info)

            return vh
        }

        override fun onBindViewHolder(holder: VH, position: Int) {
            val item = shownVideos[position]
            val key = item.uri.toString()

            holder.nameText.text = item.name
            holder.sizeText.text = formatSize(item.sizeBytes)
            holder.durationBadge.text = durationCache[key]?.let {
                formatDuration(it)
            } ?: "…"

            val cached = thumbCache.get(key)
            if (cached != null) {
                holder.thumb.tag = key
                holder.thumb.setImageBitmap(cached)
            } else {
                holder.thumb.tag = key
                holder.thumb.setImageDrawable(makePlaceholder())
            }

            holder.card.setOnClickListener {
                val actualIndex = allVideos.indexOf(item)
                if (actualIndex >= 0) openPlayer(actualIndex, false)
            }

            holder.miniBtn.setOnClickListener {
                openMiniWindow(item)
            }

            // Do not start a thumbnail task for off-screen items.
            holder.itemView.post {
                if (holder.bindingAdapterPosition != RecyclerView.NO_POSITION) {
                    val current = shownVideos.getOrNull(holder.bindingAdapterPosition)
                    if (current == item) scheduleMediaLoad(item)
                }
            }
        }

        override fun getItemCount(): Int = shownVideos.size
    }

    override fun onDestroy() {
        super.onDestroy()
        executor.shutdownNow()
        loadingKeys.clear()
    }
}
