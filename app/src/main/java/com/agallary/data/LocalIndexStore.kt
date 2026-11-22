package com.agallary.data

import android.content.ContentUris
import android.content.Context
import android.net.Uri
import android.os.Environment
import android.os.storage.StorageManager
import android.provider.MediaStore
import androidx.core.content.FileProvider
import com.agallary.util.AppLog
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.ensureActive
import java.io.File

/**
 * 全盘扫描：绕开 MediaStore，直接遍历外部存储，补上系统没收录的媒体文件。
 *
 * 为什么需要：MediaStore 只认识"它扫描过且愿意收录"的文件。命名不规范、放在
 * 应用私有子目录、或 ROM 的扫描器跳过的大文件，在相册里根本不会出现。
 * 打开本功能后（需要「所有文件访问」权限），应用自己建一份索引，并与 MediaStore 去重。
 *
 * 安全约束：
 * · 只读。扫描过程不移动、不删除、不修改任何文件；
 * · 只按扩展名收媒体，跳过 Android/、隐藏目录、.thumbnails 等；
 * · 去重依据 MediaStore 的 _data 绝对路径，避免同一张图出现两次。
 */

/** 一条本地索引记录 */
data class LocalEntry(
    val path: String,
    val name: String,
    val mime: String,
    val kind: MediaKind,
    val sizeBytes: Long,
    val mtime: Long
)

class LocalIndexStore(context: Context) :
    android.database.sqlite.SQLiteOpenHelper(context, "local_index.db", null, 1) {

    override fun onCreate(db: android.database.sqlite.SQLiteDatabase) {
        db.execSQL(
            """
            CREATE TABLE local_media(
              path TEXT PRIMARY KEY,
              name TEXT NOT NULL,
              mime TEXT NOT NULL,
              kind TEXT NOT NULL,
              size INTEGER NOT NULL,
              mtime INTEGER NOT NULL
            )
            """.trimIndent()
        )
        db.execSQL("CREATE INDEX idx_local_mtime ON local_media(mtime DESC)")
    }

    override fun onUpgrade(db: android.database.sqlite.SQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit

    suspend fun all(): List<LocalEntry> = withContext(Dispatchers.IO) {
        val out = ArrayList<LocalEntry>(4096)
        readableDatabase.rawQuery(
            "SELECT path,name,mime,kind,size,mtime FROM local_media ORDER BY mtime DESC",
            null
        ).use { c ->
            while (c.moveToNext()) {
                out += LocalEntry(
                    path = c.getString(0),
                    name = c.getString(1),
                    mime = c.getString(2),
                    kind = runCatching { MediaKind.valueOf(c.getString(3)) }.getOrDefault(MediaKind.IMAGE),
                    sizeBytes = c.getLong(4),
                    mtime = c.getLong(5)
                )
            }
        }
        out
    }

    suspend fun count(): Int = withContext(Dispatchers.IO) {
        readableDatabase.rawQuery("SELECT COUNT(*) FROM local_media", null).use {
            if (it.moveToFirst()) it.getInt(0) else 0
        }
    }

    suspend fun replaceAll(entries: List<LocalEntry>) = withContext(Dispatchers.IO) {
        val db = writableDatabase
        db.beginTransaction()
        try {
            db.delete("local_media", null, null)
            val stmt = db.compileStatement(
                "INSERT OR REPLACE INTO local_media(path,name,mime,kind,size,mtime) VALUES(?,?,?,?,?,?)"
            )
            entries.forEach {
                stmt.clearBindings()
                stmt.bindString(1, it.path)
                stmt.bindString(2, it.name)
                stmt.bindString(3, it.mime)
                stmt.bindString(4, it.kind.name)
                stmt.bindLong(5, it.sizeBytes)
                stmt.bindLong(6, it.mtime)
                stmt.executeInsert()
            }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
        AppLog.i("[Scan] 索引写入 ${entries.size} 条")
    }

    suspend fun clear() = withContext(Dispatchers.IO) {
        writableDatabase.delete("local_media", null, null)
    }
}

object FullScanner {

    private val IMAGE_EXT = setOf(
        "jpg", "jpeg", "png", "webp", "gif", "bmp", "avif", "heic", "heif", "jxl",
        "tif", "tiff", "svg", "dng", "cr2", "nef", "arw", "raf", "orf", "rw2"
    )
    private val VIDEO_EXT = setOf(
        "mp4", "mkv", "mov", "avi", "ts", "m2ts", "flv", "webm", "3gp", "m4v", "wmv", "mpg", "mpeg"
    )
    private val AUDIO_EXT = setOf(
        "mp3", "flac", "wav", "ogg", "oga", "opus", "m4a", "aac", "amr", "wma", "ape", "dsf", "dff"
    )

    private const val MAX_FILES = 200_000

    /**
     * 执行一次全量扫描。
     * @param onProgress 已处理的文件数 / 已找到的媒体数
     */
    suspend fun scan(
        context: Context,
        onProgress: (scanned: Int, found: Int) -> Unit = { _, _ -> }
    ): List<LocalEntry> = withContext(Dispatchers.IO) {
        val started = System.currentTimeMillis()
        val roots = scanRoots(context)
        val mediaPaths = mediaStorePaths(context)
        AppLog.i("[Scan] 开始：${roots.size} 个卷，MediaStore 已知路径 ${mediaPaths.size} 条")

        val found = ArrayList<LocalEntry>(4096)
        var scanned = 0
        // walkTopDown 本身不看协程取消：每 500 个文件检查一次，用户关掉开关后立刻停止 IO
        val job = kotlin.coroutines.coroutineContext[kotlinx.coroutines.Job]

        roots.forEach { root ->
            if (!root.exists() || !root.canRead()) return@forEach
            root.walkTopDown()
                .onEnter { dir ->
                    val n = dir.name
                    !n.startsWith(".") && n != "Android" && n != "LOST.DIR" && scanned < MAX_FILES
                }
                .forEach { file ->
                    scanned++
                    if (scanned % 500 == 0) {
                        job?.ensureActive()
                        onProgress(scanned, found.size)
                    }
                    if (!file.isFile) return@forEach
                    val ext = file.extension.lowercase()
                    val kind = when (ext) {
                        in IMAGE_EXT -> MediaKind.IMAGE
                        in VIDEO_EXT -> MediaKind.VIDEO
                        in AUDIO_EXT -> MediaKind.AUDIO
                        else -> return@forEach
                    }
                    // MediaStore 已经有的，不重复收
                    if (file.absolutePath in mediaPaths) return@forEach
                    found += LocalEntry(
                        path = file.absolutePath,
                        name = file.name,
                        mime = mimeOf(ext, kind),
                        kind = kind,
                        sizeBytes = file.length(),
                        mtime = file.lastModified()
                    )
                }
        }
        onProgress(scanned, found.size)
        AppLog.i(
            "[Scan] 完成：遍历 $scanned 个文件，补充 ${found.size} 条，" +
                "耗时 ${System.currentTimeMillis() - started}ms"
        )
        found
    }

    /** 全盘扫描需要读取其它应用的目录，Android 11+ 必须给「所有文件访问」 */
    fun hasAllFilesAccess(): Boolean =
        android.os.Build.VERSION.SDK_INT < 30 || Environment.isExternalStorageManager()

    fun scanRoots(context: Context): List<File> {
        val roots = LinkedHashSet<File>()
        runCatching { roots += Environment.getExternalStorageDirectory() }
        if (android.os.Build.VERSION.SDK_INT >= 30) {
            runCatching {
                val sm = context.getSystemService(StorageManager::class.java)
                sm.storageVolumes.forEach { v ->
                    runCatching { v.directory?.let { roots += it } }
                }
            }
        }
        return roots.filterNotNull().distinct()
    }

    /** MediaStore 已知的绝对路径（去重用） */
    private fun mediaStorePaths(context: Context): Set<String> {
        val set = HashSet<String>(8192)
        runCatching {
            context.contentResolver.query(
                MediaStore.Files.getContentUri(MediaStore.VOLUME_EXTERNAL),
                arrayOf("_data"),
                "media_type IN (1,2,3)",
                null,
                null
            )?.use { c ->
                while (c.moveToNext()) {
                    c.getString(0)?.let { set += it }
                }
            }
        }.onFailure { AppLog.w("[Scan] 读取 MediaStore 路径失败：${it.message}") }
        return set
    }

    private fun mimeOf(ext: String, kind: MediaKind): String = when (ext) {
        "jpg", "jpeg" -> "image/jpeg"
        "png" -> "image/png"
        "webp" -> "image/webp"
        "gif" -> "image/gif"
        "bmp" -> "image/bmp"
        "avif" -> "image/avif"
        "heic", "heif" -> "image/heic"
        "jxl" -> "image/jxl"
        "tif", "tiff" -> "image/tiff"
        "svg" -> "image/svg+xml"
        "mp4", "m4v" -> "video/mp4"
        "mkv" -> "video/x-matroska"
        "mov" -> "video/quicktime"
        "avi" -> "video/x-msvideo"
        "ts", "m2ts" -> "video/mp2t"
        "webm" -> "video/webm"
        "3gp" -> "video/3gpp"
        "flv" -> "video/x-flv"
        "mp3" -> "audio/mpeg"
        "flac" -> "audio/flac"
        "wav" -> "audio/wav"
        "ogg", "oga" -> "audio/ogg"
        "opus" -> "audio/opus"
        "m4a", "aac" -> "audio/mp4"
        else -> if (kind == MediaKind.IMAGE) "image/*" else "application/octet-stream"
    }

    /** 本地文件 → 可被 ContentResolver / FileProvider 读取的 Uri */
    fun fileUri(context: Context, path: String): Uri = runCatching {
        FileProvider.getUriForFile(context, "${context.packageName}.files", File(path))
    }.onFailure {
        // authority 写错 / 路径不在 file_paths.xml 里时会走到这里，必须留痕，否则只看到"打不开"
        com.agallary.util.AppLog.w("[Scan] FileProvider 失败，退回 file:// ：$path ${it.message}")
    }.getOrElse { Uri.fromFile(File(path)) }

    fun toMediaItem(context: Context, entry: LocalEntry): MediaItem {
        val uri = fileUri(context, entry.path)
        val id = idOf(entry.path)
        return MediaItem(
            uri = uri,
            id = id,
            volume = "local",
            name = entry.name,
            mime = entry.mime,
            kind = entry.kind,
            dateTaken = entry.mtime,
            dateAdded = entry.mtime,
            durationMs = 0,
            sizeBytes = entry.sizeBytes,
            width = 0,
            height = 0,
            bucketId = File(entry.path).parentFile?.absolutePath?.hashCode()?.toLong() ?: 0,
            bucketName = File(entry.path).parentFile?.name ?: "本地",
            relativePath = File(entry.path).parent ?: "",
            isFavorite = false,
            path = entry.path
        )
    }

    /**
     * 补充项的 id：路径 SHA-1 的前 8 字节、去掉符号位（63 位）。
     * 以前用 String.hashCode()（31 位，"Aa.jpg"/"BB.jpg" 这种就会撞），撞上后索引主键 (volume,id)
     * 静默丢一条，内存列表里出现重复 key，LazyGrid 直接崩（"Key was already used"）。
     */
    fun idOf(path: String): Long {
        val d = java.security.MessageDigest.getInstance("SHA-1").digest(path.toByteArray(Charsets.UTF_8))
        var v = 0L
        for (i in 0 until 8) v = (v shl 8) or (d[i].toLong() and 0xFF)
        return v and Long.MAX_VALUE
    }
}
