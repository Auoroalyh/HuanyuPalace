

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
import android.provider.DocumentsContract
import android.provider.Settings
import android.text.Editable
import android.text.TextWatcher
import android.util.LruCache
import android.util.Size
import android.view.Gravity
import android.view.ViewGroup
import android.widget.*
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

class MainActivity : Activity() {

    private val executor = Executors.newFixedThreadPool(4)
    private val mainHandler = Handler(Looper.getMainLooper())
    private val thumbCache = LruCache<String, Bitmap>(80)

    private val allVideos = mutableListOf<VideoItem>()
    private val shownVideos = mutableListOf<VideoItem>()

    private lateinit var adapter: VideoAdapter
    private lateinit var statsText: TextView
    private lateinit var searchBox: EditText
    private lateinit var grid: RecyclerView

    private val folderKeywords = listOf("莎莉士", "six", "欢愉")

    private val prefsName = "video_folder"
    private val treeUriKey = "tree_uri"
    private val pickFolderRequest = 200

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        window.statusBarColor = Color.parseColor("#0b0b0e")
        window.navigationBarColor = Color.parseColor("#0b0b0e")

        buildUi()
        loadSavedFolderOrChoose()
    }

    private fun dp(v: Int): Int =
        (v * resources.displayMetrics.density).toInt()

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
        )
        searchLp.marginEnd = dp(8)
        toolbar.addView(searchBox, searchLp)

        val folderBtn = Button(this).apply {
            text = "📁"
            textSize = 13f
            setOnClickListener {
                chooseVideoFolder()
            }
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
            setOnClickListener {
                openRandomPlayer()
            }
        }
        toolbar.addView(randomBtn)

        root.addView(toolbar)

        statsText = TextView(this).apply {
            text = "等待选择视频文件夹..."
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
                s: CharSequence?,
                start: Int,
                count: Int,
                after: Int
            ) {}

            override fun onTextChanged(
                s: CharSequence?,
                start: Int,
                before: Int,
                count: Int
            ) {}
        })
    }

    // 选择视频文件夹
    private fun chooseVideoFolder() {
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT_TREE)
        startActivityForResult(intent, pickFolderRequest)
    }

    // 接收文件夹授权
    @Deprecated("使用文件夹选择器返回结果")
    override fun onActivityResult(
        requestCode: Int,
        resultCode: Int,
        data: Intent?
    ) {
        super.onActivityResult(requestCode, resultCode, data)

        if (requestCode == pickFolderRequest &&
            resultCode == RESULT_OK
        ) {
            val uri = data?.data ?: return

            val flags = data.flags and (
                Intent.FLAG_GRANT_READ_URI_PERMISSION or
                Intent.FLAG_GRANT_WRITE_URI_PERMISSION
            )

            try {
                contentResolver.takePersistableUriPermission(
                    uri,
                    flags
                )

                getSharedPreferences(prefsName, MODE_PRIVATE)
                    .edit()
                    .putString(treeUriKey, uri.toString())
                    .apply()

                scanVideosFromFolder(uri)

            } catch (e: Exception) {
                statsText.text = "文件夹授权失败：${e.message}"
            }
        }
    }

    // 读取上次保存的文件夹
    private fun loadSavedFolderOrChoose() {
        val saved = getSharedPreferences(
            prefsName,
            MODE_PRIVATE
        ).getString(treeUriKey, null)

        if (saved == null) {
            chooseVideoFolder()
            return
        }

        try {
            scanVideosFromFolder(Uri.parse(saved))
        } catch (e: Exception) {
            chooseVideoFolder()
        }
    }

    // 扫描选择的目录及其子目录
    private fun scanVideosFromFolder(treeUri: Uri) {
        statsText.text = "正在扫描视频文件夹..."

        executor.execute {
            val list = mutableListOf<VideoItem>()
            val visited = mutableSetOf<String>()

            fun scanDirectory(documentId: String, depth: Int) {
                if (depth > 10 || !visited.add(documentId)) return

                val childrenUri =
                    DocumentsContract.buildChildDocumentsUriUsingTree(
                        treeUri,
                        documentId
                    )

                val projection = arrayOf(
                    DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                    DocumentsContract.Document.COLUMN_DISPLAY_NAME,
                    DocumentsContract.Document.COLUMN_MIME_TYPE,
                    DocumentsContract.Document.COLUMN_SIZE
                )

                contentResolver.query(
                    childrenUri,
                    projection,
                    null,
                    null,
                    null
                )?.use { cursor ->

                    val idIndex = cursor.getColumnIndex(
                        DocumentsContract.Document.COLUMN_DOCUMENT_ID
                    )
                    val nameIndex = cursor.getColumnIndex(
                        DocumentsContract.Document.COLUMN_DISPLAY_NAME
                    )
                    val mimeIndex = cursor.getColumnIndex(
                        DocumentsContract.Document.COLUMN_MIME_TYPE
                    )
                    val sizeIndex = cursor.getColumnIndex(
                        DocumentsContract.Document.COLUMN_SIZE
                    )

                    while (cursor.moveToNext()) {
                        val id = cursor.getString(idIndex) ?: continue
                        val name = cursor.getString(nameIndex) ?: continue
                        val mime = cursor.getString(mimeIndex) ?: ""

                        if (mime == DocumentsContract.Document.MIME_TYPE_DIR) {
                            scanDirectory(id, depth + 1)
                            continue
                        }

                        if (!name.endsWith(".mp4", ignoreCase = true)) {
                            continue
                        }

                        if (mime.isNotEmpty() && !mime.startsWith("video/")) {
                            continue
                        }

                        val size = if (sizeIndex >= 0 && !cursor.isNull(sizeIndex)) {
                            cursor.getLong(sizeIndex)
                        } else {
                            0L
                        }

                        val videoUri =
                            DocumentsContract.buildDocumentUriUsingTree(
                                treeUri,
                                id
                            )

                        val path = "$documentId/$name"

                        val duration = getVideoDuration(videoUri)

                        list.add(
                            VideoItem(
                                uri = videoUri,
                                path = path,
                                name = name,
                                durationMs = duration,
                                sizeBytes = size
                            )
                        )
                    }
                }
            }

            try {
                val rootId = DocumentsContract.getTreeDocumentId(treeUri)
                scanDirectory(rootId, 0)

                val preferred = list.filter { video ->
                    folderKeywords.any { keyword ->
                        video.path.contains(keyword, ignoreCase = true) ||
                        video.name.contains(keyword, ignoreCase = true)
                    }
                }

                val finalList = (
                    if (preferred.isNotEmpty()) preferred else list
                ).toMutableList()

                finalList.shuffle()

                mainHandler.post {
                    allVideos.clear()
                    allVideos.addAll(finalList)

                    shownVideos.clear()
                    shownVideos.addAll(finalList)

                    adapter.notifyDataSetChanged()

                    statsText.text =
                        "共 ${finalList.size} 个视频 · 每次打开随机排列"

                    if (finalList.isEmpty()) {
                        statsText.text = "没有找到 MP4 视频，请检查文件夹"
                    }
                }

            } catch (e: Exception) {
                mainHandler.post {
                    statsText.text = "扫描失败：${e.message}"
                }
            }
        }
    }

    // 读取视频时长
    private fun getVideoDuration(uri: Uri): Long {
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
    }

    private fun openPlayer(index: Int, randomMode: Boolean) {
        if (allVideos.isEmpty()) return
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
            Toast.makeText(
                this,
                "还没有扫描到视频",
                Toast.LENGTH_SHORT
            ).show()
            return
        }

        val idx = Random.nextInt(allVideos.size)
        openPlayer(idx, true)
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
        return try {
            if (android.os.Build.VERSION.SDK_INT >= 29) {
                contentResolver.loadThumbnail(
                    uri,
                    Size(480, 270),
                    null
                )
            } else {
                null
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

    inner class VideoAdapter :
        RecyclerView.Adapter<VideoAdapter.VH>() {

        inner class VH(val card: LinearLayout) :
            RecyclerView.ViewHolder(card) {

            val thumb = ImageView(this@MainActivity)
            val durationBadge = TextView(this@MainActivity)
            val sizeText = TextView(this@MainActivity)
            val miniBtn = TextView(this@MainActivity)
        }

        override fun onCreateViewHolder(
            parent: ViewGroup,
            viewType: Int
        ): VH {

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
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(10), dp(8), dp(10), dp(10))
            }

            vh.sizeText.apply {
                textSize = 12f
                setTextColor(Color.parseColor("#b9a7c9"))
            }

            info.addView(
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
                val actualIndex = allVideos.indexOf(item)
                if (actualIndex >= 0) {
                    openPlayer(actualIndex, false)
                }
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

