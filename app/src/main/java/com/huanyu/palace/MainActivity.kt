


package com.huanyu.palace

import android.app.Activity
import android.content.Intent
import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.DocumentsContract
import android.text.Editable
import android.text.TextWatcher
import android.util.LruCache
import android.util.Size
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.documentfile.provider.DocumentFile
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.RecyclerView
import java.util.concurrent.Executors

data class VideoItem(
    val uri: Uri,
    val path: String,
    val name: String,
    val durationMs: Long,
    val sizeBytes: Long
)

class MainActivity : AppCompatActivity() {

    private lateinit var recyclerView: RecyclerView
    private lateinit var adapter: VideoAdapter
    private lateinit var searchInput: EditText

    private val allVideos = mutableListOf<VideoItem>()
    private val shownVideos = mutableListOf<VideoItem>()

    private val executor = Executors.newFixedThreadPool(4)
    private val mainHandler = Handler(Looper.getMainLooper())

    private val thumbCache =
        object : LruCache<String, Bitmap>(30 * 1024 * 1024) {
            override fun sizeOf(key: String, bitmap: Bitmap): Int {
                return bitmap.byteCount
            }
        }

    private val prefs by lazy {
        getSharedPreferences("video_folder", MODE_PRIVATE)
    }

    companion object {
        private const val REQUEST_FOLDER = 200
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        createLayout()
        loadSavedFolderOrChoose()
    }

    private fun createLayout() {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(12, 12, 12, 12)
            setBackgroundColor(0xFF100D18.toInt())
        }

        val topBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
        }

        val folderButton = Button(this).apply {
            text = "选择视频文件夹"
            setOnClickListener { chooseFolder() }
        }

        val randomButton = Button(this).apply {
            text = "随机播放"
            setOnClickListener { playRandom() }
        }

        topBar.addView(
            folderButton,
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        )

        topBar.addView(
            randomButton,
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        )

        searchInput = EditText(this).apply {
            hint = "搜索视频名称"
            setTextColor(0xFFFFFFFF.toInt())
            setHintTextColor(0xFFAAAAAA.toInt())

            addTextChangedListener(object : TextWatcher {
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
                ) {
                    filterVideos(s?.toString().orEmpty())
                }

                override fun afterTextChanged(s: Editable?) {}
            })
        }

        recyclerView = RecyclerView(this).apply {
            layoutManager = GridLayoutManager(this@MainActivity, 2)
        }

        adapter = VideoAdapter()
        recyclerView.adapter = adapter

        root.addView(topBar)
        root.addView(searchInput)

        root.addView(
            recyclerView,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                0,
                1f
            )
        )

        setContentView(root)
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

        if (requestCode == REQUEST_FOLDER &&
            resultCode == Activity.RESULT_OK
        ) {
            val uri = data?.data ?: return

            val takeFlags = data.flags and (
                Intent.FLAG_GRANT_READ_URI_PERMISSION or
                    Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                )

            try {
                contentResolver.takePersistableUriPermission(
                    uri,
                    takeFlags
                )
            } catch (_: Exception) {
            }

            prefs.edit()
                .putString("tree_uri", uri.toString())
                .apply()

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
        } catch (_: Exception) {
            chooseFolder()
        }
    }

    private fun scanVideosFromFolder(treeUri: Uri) {
        Toast.makeText(this, "正在扫描视频…", Toast.LENGTH_SHORT).show()

        executor.execute {
            val found = mutableListOf<VideoItem>()

            try {
                val root = DocumentFile.fromTreeUri(this, treeUri)

                if (root != null && root.exists()) {
                    scanDirectory(root, found, "", 0)
                }
            } catch (_: Exception) {
            }

            mainHandler.post {
                allVideos.clear()
                allVideos.addAll(found)

                filterVideos(searchInput.text.toString())

                Toast.makeText(
                    this,
                    "扫描完成，共找到 ${found.size} 个视频",
                    Toast.LENGTH_LONG
                ).show()
            }
        }
    }

    private fun scanDirectory(
        directory: DocumentFile,
        result: MutableList<VideoItem>,
        parentPath: String,
        depth: Int
    ) {
        if (depth > 10) return

        val children = try {
            directory.listFiles()
        } catch (_: Exception) {
            return
        }

        for (file in children) {
            try {
                val name = file.name ?: continue
                val relativePath = if (parentPath.isEmpty()) {
                    name
                } else {
                    "$parentPath/$name"
                }

                if (file.isDirectory) {
                    scanDirectory(
                        file,
                        result,
                        relativePath,
                        depth + 1
                    )
                } else if (
                    file.isFile &&
                    name.endsWith(".mp4", ignoreCase = true)
                ) {
                    result.add(
                        VideoItem(
                            uri = file.uri,
                            path = relativePath,
                            name = name,
                            durationMs = getDuration(file.uri),
                            sizeBytes = file.length()
                        )
                    )
                }
            } catch (_: Exception) {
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
        } catch (_: Exception) {
            0L
        } finally {
            try {
                retriever.release()
            } catch (_: Exception) {
            }
        }
    }

    private fun filterVideos(query: String) {
        val keyword = query.trim().lowercase()

        shownVideos.clear()

        if (keyword.isEmpty()) {
            shownVideos.addAll(allVideos)
        } else {
            shownVideos.addAll(
                allVideos.filter {
                    it.name.lowercase().contains(keyword) ||
                        it.path.lowercase().contains(keyword)
                }
            )
        }

        adapter.notifyDataSetChanged()
    }

    private fun playRandom() {
        if (allVideos.isEmpty()) {
            Toast.makeText(
                this,
                "没有可播放的视频",
                Toast.LENGTH_SHORT
            ).show()
            return
        }

        openPlayer(allVideos.indices.random(), true)
    }

    private fun openPlayer(index: Int, randomMode: Boolean) {
        if (index !in allVideos.indices) return

        val intent = Intent(this, PlayerActivity::class.java)

        intent.putParcelableArrayListExtra(
            "uris",
            ArrayList(allVideos.map { it.uri })
        )

        intent.putStringArrayListExtra(
            "titles",
            ArrayList(allVideos.map { it.name })
        )

        intent.putExtra("index", index)
        intent.putExtra("randomMode", randomMode)

        startActivity(intent)
    }

    // 缩略图：先尝试系统接口，失败后提取视频帧
    private fun loadThumb(uri: Uri, path: String): Bitmap? {

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            try {
                val bitmap = contentResolver.loadThumbnail(
                    uri,
                    Size(480, 270),
                    null
                )

                if (bitmap != null) return bitmap
            } catch (_: Exception) {
            }
        }

        val retriever = MediaMetadataRetriever()

        return try {
            retriever.setDataSource(this, uri)

            retriever.getFrameAtTime(
                1_000_000L,
                MediaMetadataRetriever.OPTION_CLOSEST_SYNC
            ) ?: retriever.getFrameAtTime(
                0L,
                MediaMetadataRetriever.OPTION_CLOSEST_SYNC
            )
        } catch (_: Exception) {
            null
        } finally {
            try {
                retriever.release()
            } catch (_: Exception) {
            }
        }
    }

    private inner class VideoAdapter :
        RecyclerView.Adapter<VideoAdapter.VideoHolder>() {

        inner class VideoHolder(itemView: View) :
            RecyclerView.ViewHolder(itemView) {

            val thumb: ImageView =
                itemView.findViewById(1001)

            val title: TextView =
                itemView.findViewById(1002)
        }

        override fun onCreateViewHolder(
            parent: ViewGroup,
            viewType: Int
        ): VideoHolder {

            val container = LinearLayout(this@MainActivity).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(6, 6, 6, 12)
                setBackgroundColor(0xFF241B31.toInt())
            }

            val thumb = ImageView(this@MainActivity).apply {
                id = 1001
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    150
                )
                scaleType = ImageView.ScaleType.CENTER_CROP
                setBackgroundColor(0xFF393044.toInt())
            }

            val title = TextView(this@MainActivity).apply {
                id = 1002
                setTextColor(0xFFFFFFFF.toInt())
                textSize = 13f
                maxLines = 2
                setPadding(6, 8, 6, 4)
            }

            container.addView(thumb)
            container.addView(title)

            return VideoHolder(container)
        }

        override fun getItemCount(): Int = shownVideos.size

        override fun onBindViewHolder(
            holder: VideoHolder,
            position: Int
        ) {
            val item = shownVideos[position]
            val key = item.uri.toString()

            holder.title.text = item.name
            holder.thumb.tag = key
            holder.thumb.setImageDrawable(null)

            val cached = thumbCache.get(key)

            if (cached != null) {
                holder.thumb.setImageBitmap(cached)
            } else {
                executor.execute {
                    val bitmap = loadThumb(item.uri, item.path)

                    if (bitmap != null) {
                        thumbCache.put(key, bitmap)
                    }

                    mainHandler.post {
                        if (holder.thumb.tag == key && bitmap != null) {
                            holder.thumb.setImageBitmap(bitmap)
                        }
                    }
                }
            }

            holder.itemView.setOnClickListener {
                val actualIndex = allVideos.indexOf(item)

                if (actualIndex >= 0) {
                    openPlayer(actualIndex, false)
                }
            }
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        executor.shutdown()
    }
}


