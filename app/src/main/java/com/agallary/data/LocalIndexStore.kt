package com.agallary.data

import android.content.ContentUris
import android.content.Context
import android.net.Uri
import android.os.Environment
import android.os.storage.StorageManager
import android.provider.MediaStore
import androidx.core.content.FileProvider
import com.agallary.util.ActiveLoadCoordinator
import com.agallary.util.AppLog
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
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
        db.execSQL("CREATE INDEX idx_local_kind_mtime ON local_media(kind, mtime DESC)")
    }

    override fun onOpen(db: android.database.sqlite.SQLiteDatabase) {
        super.onOpen(db)
        if (!db.isReadOnly) {
            runCatching {
                db.execSQL("CREATE INDEX IF NOT EXISTS idx_local_kind_mtime ON local_media(kind, mtime DESC)")
            }
        }
    }

    override fun onUpgrade(db: android.database.sqlite.SQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit

    private fun cursorToEntry(c: android.database.Cursor): LocalEntry = LocalEntry(
        path = c.getString(0),
        name = c.getString(1),
        mime = c.getString(2),
        kind = runCatching { MediaKind.valueOf(c.getString(3)) }.getOrDefault(MediaKind.IMAGE),
        sizeBytes = c.getLong(4),
        mtime = c.getLong(5)
    )

    suspend fun all(): List<LocalEntry> = withContext(Dispatchers.IO) {
        val out = ArrayList<LocalEntry>(4096)
        readableDatabase.rawQuery(
            "SELECT path,name,mime,kind,size,mtime FROM local_media ORDER BY mtime DESC",
            null
        ).use { c ->
            while (c.moveToNext()) out += cursorToEntry(c)
        }
        out
    }

    suspend fun queryByKind(kind: MediaKind): List<LocalEntry> = withContext(Dispatchers.IO) {
        val out = ArrayList<LocalEntry>(256)
        readableDatabase.rawQuery(
            "SELECT path,name,mime,kind,size,mtime FROM local_media WHERE kind=? ORDER BY mtime DESC",
            arrayOf(kind.name)
        ).use { c ->
            while (c.moveToNext()) out += cursorToEntry(c)
        }
        out
    }

    suspend fun queryByNames(names: Collection<String>): List<LocalEntry> = withContext(Dispatchers.IO) {
        val distinct = names.filter { it.isNotEmpty() }.distinct()
        if (distinct.isEmpty()) return@withContext emptyList()
        val out = ArrayList<LocalEntry>(distinct.size)
        distinct.chunked(400).forEach { chunk ->
            val ph = chunk.joinToString(",") { "?" }
            readableDatabase.rawQuery(
                "SELECT path,name,mime,kind,size,mtime FROM local_media WHERE name IN ($ph) ORDER BY mtime DESC",
                chunk.toTypedArray()
            ).use { c ->
                while (c.moveToNext()) out += cursorToEntry(c)
            }
        }
        out
    }

    suspend fun queryPage(offset: Int, limit: Int): List<LocalEntry> = withContext(Dispatchers.IO) {
        if (limit <= 0) return@withContext emptyList()
        val out = ArrayList<LocalEntry>(limit)
        readableDatabase.rawQuery(
            "SELECT path,name,mime,kind,size,mtime FROM local_media ORDER BY mtime DESC LIMIT ? OFFSET ?",
            arrayOf(limit.toString(), offset.coerceAtLeast(0).toString())
        ).use { c ->
            while (c.moveToNext()) out += cursorToEntry(c)
        }
        out
    }

    suspend fun forEachEntry(consumer: (LocalEntry) -> Unit) = withContext(Dispatchers.IO) {
        readableDatabase.rawQuery(
            "SELECT path,name,mime,kind,size,mtime FROM local_media ORDER BY mtime DESC",
            null
        ).use { c ->
            while (c.moveToNext()) consumer(cursorToEntry(c))
        }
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

    suspend fun removeByPaths(paths: Collection<String>) = withContext(Dispatchers.IO) {
        if (paths.isEmpty()) return@withContext
        val db = writableDatabase
        db.beginTransaction()
        try {
            paths.forEach { db.delete("local_media", "path=?", arrayOf(it)) }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }
}

object FullScanner {

    private val IMAGE_EXT = MediaExtensions.IMAGE_EXTS
    private val VIDEO_EXT = MediaExtensions.VIDEO_EXTS
    private val AUDIO_EXT = MediaExtensions.AUDIO_EXTS

    private const val MAX_FILES = 200_000

    /**
     * 执行一次全量扫描。
     * @param excludedDirs 用户在设置页排除的文件夹路径集合（需求 #8）
     * @param onProgress 已处理的文件数 / 已找到的媒体数
     */
    suspend fun scan(
        context: Context,
        excludedDirs: Set<String> = emptySet(),
        onProgress: (scanned: Int, found: Int) -> Unit = { _, _ -> }
    ): List<LocalEntry> = withContext(Dispatchers.IO) {
        val started = System.currentTimeMillis()
        val roots = scanRoots(context)
        val mediaPaths = mediaStorePaths(context)
        val normalizedExcluded = expandExcludedPrefixes(excludedDirs)
        AppLog.i(
            "[Scan] 开始：${roots.size} 个卷，MediaStore 已知路径 ${mediaPaths.size} 条，" +
                "排除目录 ${normalizedExcluded.size} 个"
        )

        val found = ArrayList<LocalEntry>(4096)
        var scanned = 0
        var skippedDots = 0
        var skippedExcluded = 0
        val extRoot = externalRootPath()
        // 使用显式目录栈 + listFiles() + 纯词法前缀排除，避免 walkTopDown 20 万次 canonicalPath 系统调用；
        // 降到 BACKGROUND 优先级并在高负载滚动/看图时协作让步。
        val job = kotlin.coroutines.coroutineContext[kotlinx.coroutines.Job]
        val tid = android.os.Process.myTid()
        val prevPrio = runCatching { android.os.Process.getThreadPriority(tid) }
            .getOrDefault(android.os.Process.THREAD_PRIORITY_DEFAULT)
        runCatching { android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_BACKGROUND) }
        try {
            val stack = ArrayDeque<File>(64)
            for (i in roots.lastIndex downTo 0) {
                val root = roots[i]
                if (root.exists() && root.canRead()) stack.addLast(root)
            }
            while (stack.isNotEmpty() && scanned < MAX_FILES) {
                val dir = stack.removeLast()
                val dirName = dir.name
                if (dirName.startsWith(".") || dirName == "Android" || dirName == "LOST.DIR") continue
                if (normalizedExcluded.isNotEmpty() && isExcludedLexical(dir.absolutePath, normalizedExcluded, extRoot)) {
                    skippedExcluded++
                    continue
                }
                val children = dir.listFiles() ?: continue
                for (child in children) {
                    if (scanned >= MAX_FILES) break
                    if (child.isDirectory) {
                        val cn = child.name
                        if (!cn.startsWith(".") && cn != "Android" && cn != "LOST.DIR") {
                            stack.addLast(child)
                        }
                        continue
                    }
                    scanned++
                    if (scanned % 250 == 0) {
                        job?.ensureActive()
                        if (ActiveLoadCoordinator.shouldYield()) delay(16L)
                        if (scanned % 500 == 0) onProgress(scanned, found.size)
                    }
                    if (!child.isFile) continue
                    // 需求 #8：严格过滤点开头隐藏文件（安卓默认隐藏规则）
                    if (child.name.startsWith(".")) {
                        skippedDots++
                        continue
                    }
                    val abs = child.absolutePath
                    if (normalizedExcluded.isNotEmpty() && isExcludedLexical(abs, normalizedExcluded, extRoot)) {
                        skippedExcluded++
                        continue
                    }
                    val ext = child.extension.lowercase()
                    val kind = when (ext) {
                        in IMAGE_EXT -> MediaKind.IMAGE
                        in VIDEO_EXT -> MediaKind.VIDEO
                        in AUDIO_EXT -> MediaKind.AUDIO
                        else -> continue
                    }
                    // MediaStore 已经有的，不重复收
                    if (abs in mediaPaths) continue
                    found += LocalEntry(
                        path = abs,
                        name = child.name,
                        mime = mimeOf(ext, kind),
                        kind = kind,
                        sizeBytes = child.length(),
                        mtime = child.lastModified()
                    )
                }
            }
        } finally {
            runCatching { android.os.Process.setThreadPriority(prevPrio) }
        }
        onProgress(scanned, found.size)
        val audioCount = found.count { it.kind == MediaKind.AUDIO }
        AppLog.i(
            "[Scan] 完成：遍历 $scanned 个文件，补充 ${found.size} 条（含音频 $audioCount 条），" +
                "跳过点文件 $skippedDots / 排除命中 $skippedExcluded，耗时 ${System.currentTimeMillis() - started}ms"
        )
        found
    }

    /** 外部存储主根目录（一般为 /storage/emulated/0） */
    fun externalRootPath(): String =
        runCatching { Environment.getExternalStorageDirectory().absolutePath.trimEnd('/') }
            .getOrDefault("/storage/emulated/0")

    /** 归一化排除路径：兼容 /sdcard/... 与 /storage/emulated/0/...，同时保留 canonicalPath */
    fun normalizePath(raw: String): String {
        val extRoot = externalRootPath()
        val trimmed = raw.trim().trimEnd('/')
        val mapped = when {
            trimmed == "/sdcard" -> extRoot
            trimmed.startsWith("/sdcard/") -> extRoot + trimmed.removePrefix("/sdcard")
            else -> trimmed
        }
        return runCatching { File(mapped).canonicalPath.trimEnd('/') }.getOrDefault(mapped)
    }

    /** 展开排除目录集合：同时包含原始写法、/storage/emulated/0 与 /sdcard 别名，便于全局快速前缀匹配 */
    fun expandExcludedPrefixes(dirs: Set<String>): Set<String> {
        if (dirs.isEmpty()) return emptySet()
        val extRoot = externalRootPath()
        val out = LinkedHashSet<String>(dirs.size * 3)
        dirs.forEach { raw ->
            val trimmed = raw.trim().trimEnd('/')
            if (trimmed.isNotEmpty()) {
                out += trimmed
                val norm = normalizePath(trimmed)
                out += norm
                if (norm == extRoot) {
                    out += "/sdcard"
                } else if (norm.startsWith("$extRoot/")) {
                    out += "/sdcard" + norm.removePrefix(extRoot)
                }
            }
        }
        return out
    }

    /** 判断某条媒体（绝对路径 path 或 MediaStore relativePath）是否命中排除文件夹及其子目录 */
    fun isMediaExcluded(path: String, relativePath: String, prefixes: Set<String>): Boolean {
        if (prefixes.isEmpty()) return false
        val p = path.trim().trimEnd('/')
        if (p.isNotEmpty() && prefixes.any { ex -> p == ex || p.startsWith("$ex/") }) return true
        val rel = relativePath.trim().trimStart('/').trimEnd('/')
        if (rel.isNotEmpty()) {
            val absFromRel = "${externalRootPath()}/$rel"
            if (prefixes.any { ex -> absFromRel == ex || absFromRel.startsWith("$ex/") }) return true
        }
        return false
    }

    internal fun isExcludedLexical(
        absPath: String,
        normalizedExcluded: Set<String>,
        extRoot: String = externalRootPath()
    ): Boolean {
        if (normalizedExcluded.isEmpty()) return false
        val clean = absPath.trimEnd('/')
        if (clean.isEmpty()) return false
        if (normalizedExcluded.any { ex -> clean == ex || clean.startsWith("$ex/") }) return true
        val cleanRoot = extRoot.trimEnd('/')
        if (cleanRoot.isNotEmpty() && clean.startsWith("$cleanRoot/")) {
            val sdAlias = "/sdcard" + clean.removePrefix(cleanRoot)
            if (normalizedExcluded.any { ex -> sdAlias == ex || sdAlias.startsWith("$ex/") }) return true
        } else if (clean == cleanRoot && "/sdcard" in normalizedExcluded) {
            return true
        }
        return false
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

    private fun mimeOf(ext: String, kind: MediaKind): String =
        MediaExtensions.mimeForExtension(ext, kind)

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
