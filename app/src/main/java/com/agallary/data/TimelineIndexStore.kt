package com.agallary.data

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import android.database.sqlite.SQLiteStatement
import android.net.Uri
import android.provider.MediaStore
import com.agallary.util.AppLog
import com.agallary.util.Fmt
import java.util.concurrent.atomic.AtomicLong

/**
 * 持久化的时间流索引（timeline_index.db）。
 *
 * 解决"每次进相册都从今天开始重新读、记不住照片一直到 2021 年"：
 * 时间流的排序、总数、按天直方图、文件夹聚合都从这张本地表出，
 * MediaStore 只在后台做增量同步（见 [MediaSync]）。
 *
 * 与 LocalIndexStore 一样用 SQLiteOpenHelper，不引 Room/KSP（项目刻意不用注解处理器）。
 *
 * 约定：
 * · `t` 与 [MediaItem.timelineTime] / QuerySpec.TIMELINE_SORT 完全同一表达式（datetaken>0 用拍摄时间，否则 date_added 毫秒）；
 * · `day` 是本地时区的 epochDay（与 Fmt.dayKey 一致），时区变化时由 MediaSync 整表重建；
 * · `hidden` 列在 SQL 里过滤，总数/偏移量才精确（应用层过滤会让 placeholder 位置错位）；
 * · 全盘扫描补充项以 volume='local' 入同一张表，`uri` 列存 FileProvider 地址，其余行 uri 为空（按卷+id 拼）。
 */
class TimelineIndexStore(context: Context) :
    SQLiteOpenHelper(context.applicationContext, "timeline_index.db", null, SCHEMA) {

    companion object {
        const val SCHEMA = 1
        const val LOCAL_VOLUME = "local"
        private const val COLS =
            "volume,id,t,date_taken,date_added,date_modified,gen,name,mime,media_type,kind," +
                "w,h,dur,size,bucket_id,bucket_name,rel_path,path,fav,uri"
    }

    init {
        // WAL：同步在一个事务里整批写入时，分页读仍然读到提交前的旧快照，不会读到一半
        setWriteAheadLoggingEnabled(true)
    }

    /** 每次写入提交后 +1；分页源据此判断自己是否过期（过期直接 Invalid，避免偏移错位产生重复 key） */
    private val versionCounter = AtomicLong(1)
    val version: Long get() = versionCounter.get()

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(
            """
            CREATE TABLE media(
              volume TEXT NOT NULL,
              id INTEGER NOT NULL,
              t INTEGER NOT NULL,
              day INTEGER NOT NULL,
              date_taken INTEGER NOT NULL,
              date_added INTEGER NOT NULL,
              date_modified INTEGER NOT NULL,
              gen INTEGER NOT NULL,
              name TEXT NOT NULL,
              mime TEXT NOT NULL,
              media_type INTEGER NOT NULL,
              kind INTEGER NOT NULL,
              w INTEGER NOT NULL,
              h INTEGER NOT NULL,
              dur INTEGER NOT NULL,
              size INTEGER NOT NULL,
              bucket_id INTEGER NOT NULL,
              bucket_name TEXT NOT NULL,
              rel_path TEXT NOT NULL,
              path TEXT NOT NULL,
              fav INTEGER NOT NULL,
              hidden INTEGER NOT NULL DEFAULT 0,
              uri TEXT,
              PRIMARY KEY(volume, id)
            )
            """.trimIndent()
        )
        db.execSQL("CREATE INDEX idx_media_t ON media(hidden, t DESC, id DESC)")
        db.execSQL("CREATE INDEX idx_media_day ON media(hidden, day)")
        db.execSQL("CREATE INDEX idx_media_bucket ON media(bucket_id)")
        db.execSQL("CREATE TABLE meta(k TEXT PRIMARY KEY, v TEXT)")
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        // 索引只是 MediaStore 的缓存：结构变了直接重建，下次同步会全量补回
        db.execSQL("DROP TABLE IF EXISTS media")
        db.execSQL("DROP TABLE IF EXISTS meta")
        onCreate(db)
    }

    /**
     * 不改 SCHEMA（onUpgrade 会删表 = 下次启动全量重建）：后加的索引用 IF NOT EXISTS 在打开时补上。
     * 文件夹详情按 bucket 分页：WHERE hidden=0 AND bucket_id=? ORDER BY t DESC, id DESC 直接走这个索引。
     */
    override fun onOpen(db: SQLiteDatabase) {
        super.onOpen(db)
        if (!db.isReadOnly) {
            runCatching { db.execSQL("CREATE INDEX IF NOT EXISTS idx_media_bucket_t ON media(hidden, bucket_id, t DESC, id DESC)") }
                .onFailure { AppLog.w("[Index] 建文件夹索引失败：${it.message}") }
        }
    }

    override fun onDowngrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) = onUpgrade(db, oldVersion, newVersion)

    // ---------------- meta ----------------

    fun meta(k: String): String? =
        readableDatabase.rawQuery("SELECT v FROM meta WHERE k=?", arrayOf(k)).use {
            if (it.moveToFirst()) it.getString(0) else null
        }

    fun metaAll(): Map<String, String> {
        val out = HashMap<String, String>()
        readableDatabase.rawQuery("SELECT k,v FROM meta", null).use { c ->
            while (c.moveToNext()) out[c.getString(0)] = c.getString(1) ?: ""
        }
        return out
    }

    // ---------------- 读 ----------------

    /** 时间流可见条数（不含隐藏） */
    fun count(): Int =
        readableDatabase.rawQuery("SELECT COUNT(*) FROM media WHERE hidden=0", null).use {
            if (it.moveToFirst()) it.getInt(0) else 0
        }

    /** 某个卷（不含隐藏过滤）的行数，同步时和 MediaStore 的实际行数比对 */
    fun countVolume(volume: String): Int =
        readableDatabase.rawQuery("SELECT COUNT(*) FROM media WHERE volume=?", arrayOf(volume)).use {
            if (it.moveToFirst()) it.getInt(0) else 0
        }

    fun volumes(): List<String> =
        readableDatabase.rawQuery("SELECT DISTINCT volume FROM media", null).use { c ->
            val out = ArrayList<String>()
            while (c.moveToNext()) out += c.getString(0)
            out
        }

    /** 某卷的全部 id（同步时做删除对账用；几万个 long 也就几百 KB） */
    fun idsOfVolume(volume: String): LongArray =
        readableDatabase.rawQuery("SELECT id FROM media WHERE volume=?", arrayOf(volume)).use { c ->
            val out = LongArray(c.count)
            var i = 0
            while (c.moveToNext()) out[i++] = c.getLong(0)
            out
        }

    /** 按天直方图（新 → 旧）：5 年大约 2k 行，冷启动就能画出整条时间轴 */
    fun dayHistogram(): Pair<LongArray, IntArray> =
        readableDatabase.rawQuery(
            "SELECT day, COUNT(*) FROM media WHERE hidden=0 GROUP BY day ORDER BY day DESC",
            null
        ).use { c ->
            val days = LongArray(c.count)
            val counts = IntArray(c.count)
            var i = 0
            while (c.moveToNext()) {
                days[i] = c.getLong(0)
                counts[i] = c.getInt(1)
                i++
            }
            days to counts
        }

    /** 最新/最旧的时间（日志与范围展示用） */
    fun range(): Pair<Long, Long>? =
        readableDatabase.rawQuery("SELECT MIN(t), MAX(t), COUNT(*) FROM media WHERE hidden=0", null).use {
            if (it.moveToFirst() && it.getInt(2) > 0) it.getLong(0) to it.getLong(1) else null
        }

    /** 一页：ORDER BY t DESC, id DESC 走 idx_media_t 索引，本地 OFFSET 在几万行上也只要几毫秒 */
    fun page(offset: Int, limit: Int, favorites: Set<String>): List<MediaItem> {
        if (limit <= 0) return emptyList()
        return readableDatabase.rawQuery(
            "SELECT $COLS FROM media WHERE hidden=0 ORDER BY t DESC, id DESC LIMIT ? OFFSET ?",
            arrayOf(limit.toString(), offset.coerceAtLeast(0).toString())
        ).use { c ->
            val out = ArrayList<MediaItem>(c.count)
            while (c.moveToNext()) out += rowToItem(c, favorites)
            out
        }
    }

    /** 某个文件夹的可见条数 */
    fun folderCount(bucketId: Long): Int =
        readableDatabase.rawQuery(
            "SELECT COUNT(*) FROM media WHERE hidden=0 AND bucket_id=? AND volume != ?",
            arrayOf(bucketId.toString(), LOCAL_VOLUME)
        ).use { if (it.moveToFirst()) it.getInt(0) else 0 }

    /** 文件夹详情的一页（与时间流同一排序），走 idx_media_bucket_t */
    fun folderPage(bucketId: Long, offset: Int, limit: Int, favorites: Set<String>): List<MediaItem> {
        if (limit <= 0) return emptyList()
        return readableDatabase.rawQuery(
            "SELECT $COLS FROM media WHERE hidden=0 AND bucket_id=? AND volume != ? ORDER BY t DESC, id DESC LIMIT ? OFFSET ?",
            arrayOf(bucketId.toString(), LOCAL_VOLUME, limit.toString(), offset.coerceAtLeast(0).toString())
        ).use { c ->
            val out = ArrayList<MediaItem>(c.count)
            while (c.moveToNext()) out += rowToItem(c, favorites)
            out
        }
    }

    /** 全部可见项（全选用）；几万条约 100ms，必须在 IO 线程调用 */
    fun all(favorites: Set<String>): List<MediaItem> = page(0, Int.MAX_VALUE, favorites)

    /** 某条在时间流里的位置（查看器从索引按位置翻页时用来校准）；不在表里返回 null */
    fun positionOf(volume: String, id: Long): Int? {
        val db = readableDatabase
        val t = db.rawQuery(
            "SELECT t FROM media WHERE volume=? AND id=? AND hidden=0", arrayOf(volume, id.toString())
        ).use { if (it.moveToFirst()) it.getLong(0) else null } ?: return null
        return db.rawQuery(
            "SELECT COUNT(*) FROM media WHERE hidden=0 AND (t > ? OR (t = ? AND id > ?))",
            arrayOf(t.toString(), t.toString(), id.toString())
        ).use { if (it.moveToFirst()) it.getInt(0) else null }
    }

    /**
     * 文件夹聚合：GROUP BY bucket_id，封面取该组最新一条（SQLite 的 MAX() 裸列语义：
     * 其余列取自 MAX(t) 所在行）。代替 loadFolders() 每次把整库从 MediaStore 流一遍。
     */
    fun folders(): List<FolderEntry> =
        readableDatabase.rawQuery(
            "SELECT bucket_id, bucket_name, rel_path, COUNT(*), MAX(t), volume, id, mime, media_type, name, date_modified " +
                "FROM media WHERE hidden=0 AND volume != ? GROUP BY bucket_id ORDER BY COUNT(*) DESC",
            arrayOf(LOCAL_VOLUME)
        ).use { c ->
            val out = ArrayList<FolderEntry>(c.count)
            while (c.moveToNext()) {
                val bucketId = c.getLong(0)
                val bucketName = c.getString(1) ?: ""
                val path = c.getString(2) ?: ""
                val volume = c.getString(5)
                val id = c.getLong(6)
                val mediaType = c.getInt(8)
                val name = c.getString(9) ?: ""
                val cover = MediaItem(
                    uri = mediaUri(volume, id),
                    id = id,
                    volume = volume,
                    name = name,
                    mime = c.getString(7) ?: "",
                    kind = kindOf(mediaType, name) ?: MediaKind.IMAGE,
                    dateTaken = 0,
                    dateAdded = 0,
                    durationMs = 0,
                    sizeBytes = 0,
                    width = 0,
                    height = 0,
                    bucketId = bucketId,
                    bucketName = bucketName,
                    relativePath = path,
                    isFavorite = false,
                    path = "",
                    mediaType = mediaType,
                    dateModified = c.getLong(10)
                )
                out += FolderEntry(
                    bucketId = bucketId,
                    name = bucketName.ifBlank { path.ifBlank { "未命名" } },
                    path = path,
                    count = c.getInt(3),
                    cover = cover
                )
            }
            out
        }

    private fun rowToItem(c: android.database.Cursor, favorites: Set<String>): MediaItem {
        val volume = c.getString(0)
        val id = c.getLong(1)
        val mediaType = c.getInt(9)
        val uri = if (volume == LOCAL_VOLUME && !c.isNull(20)) Uri.parse(c.getString(20)) else mediaUri(volume, id)
        val uriStr = uri.toString()
        return MediaItem(
            uri = uri,
            id = id,
            volume = volume,
            name = c.getString(7),
            mime = c.getString(8),
            kind = MediaKind.entries.getOrElse(c.getInt(10)) { MediaKind.IMAGE },
            dateTaken = c.getLong(3),
            dateAdded = c.getLong(4),
            durationMs = c.getLong(13),
            sizeBytes = c.getLong(14),
            width = c.getInt(11),
            height = c.getInt(12),
            bucketId = c.getLong(15),
            bucketName = c.getString(16),
            relativePath = c.getString(17),
            isFavorite = c.getInt(19) == 1 || (favorites.isNotEmpty() && uriStr in favorites),
            path = c.getString(18),
            mediaType = mediaType,
            dateModified = c.getLong(5),
            generationModified = c.getLong(6)
        )
    }

    // ---------------- 写 ----------------

    /**
     * 一次写事务。所有写入都走这里：提交后 version+1，持有旧 version 的分页源会自己失效。
     */
    fun <T> write(block: Writer.() -> T): T {
        val db = writableDatabase
        db.beginTransactionNonExclusive()
        try {
            val w = Writer(db)
            val r = w.block()
            db.setTransactionSuccessful()
            return r
        } finally {
            db.endTransaction()
            versionCounter.incrementAndGet()
        }
    }

    inner class Writer(val db: SQLiteDatabase) {
        private var upsertStmt: SQLiteStatement? = null
        private var deleteStmt: SQLiteStatement? = null

        fun upsert(item: MediaItem, hidden: Boolean) {
            val st = upsertStmt ?: db.compileStatement(
                "INSERT OR REPLACE INTO media($COLS,day,hidden) VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)"
            ).also { upsertStmt = it }
            val t = item.timelineTime
            st.clearBindings()
            st.bindString(1, item.volume)
            st.bindLong(2, item.id)
            st.bindLong(3, t)
            st.bindLong(4, item.dateTaken)
            st.bindLong(5, item.dateAdded)
            st.bindLong(6, item.dateModified)
            st.bindLong(7, item.generationModified)
            st.bindString(8, item.name)
            st.bindString(9, item.mime)
            st.bindLong(10, item.mediaType.toLong())
            st.bindLong(11, item.kind.ordinal.toLong())
            st.bindLong(12, item.width.toLong())
            st.bindLong(13, item.height.toLong())
            st.bindLong(14, item.durationMs)
            st.bindLong(15, item.sizeBytes)
            st.bindLong(16, item.bucketId)
            st.bindString(17, item.bucketName)
            st.bindString(18, item.relativePath)
            st.bindString(19, item.path)
            st.bindLong(20, if (item.isFavorite) 1 else 0)
            if (item.volume == LOCAL_VOLUME) st.bindString(21, item.uri.toString()) else st.bindNull(21)
            st.bindLong(22, Fmt.dayKey(t))
            st.bindLong(23, if (hidden) 1 else 0)
            st.executeInsert()
        }

        fun delete(volume: String, id: Long): Boolean {
            val st = deleteStmt ?: db.compileStatement("DELETE FROM media WHERE volume=? AND id=?")
                .also { deleteStmt = it }
            st.clearBindings()
            st.bindString(1, volume)
            st.bindLong(2, id)
            return st.executeUpdateDelete() > 0
        }

        fun clearVolume(volume: String): Int = db.delete("media", "volume=?", arrayOf(volume))

        fun clearAll(): Int = db.delete("media", null, null)

        fun setMeta(k: String, v: String) {
            db.execSQL("INSERT OR REPLACE INTO meta(k,v) VALUES(?,?)", arrayOf(k, v))
        }

        fun removeMeta(k: String) {
            db.delete("meta", "k=?", arrayOf(k))
        }

        fun setFavorite(volume: String, id: Long, fav: Boolean) {
            db.execSQL(
                "UPDATE media SET fav=? WHERE volume=? AND id=?",
                arrayOf<Any>(if (fav) 1 else 0, volume, id)
            )
        }

        /**
         * 把隐藏集合整体落到 hidden 列。隐藏集合存的是 files Uri 字符串
         * （content://media/<卷>/file/<id>），按卷+id 回写；量很小，逐条 UPDATE 即可。
         */
        fun applyHidden(hiddenUris: Set<String>): Int {
            db.execSQL("UPDATE media SET hidden=0 WHERE hidden!=0")
            var n = 0
            hiddenUris.forEach { s ->
                val ref = refOf(s)
                if (ref != null) {
                    db.execSQL("UPDATE media SET hidden=1 WHERE volume=? AND id=?", arrayOf<Any>(ref.first, ref.second))
                } else {
                    // 全盘扫描补充项：uri 列存的就是 FileProvider 地址，按它匹配
                    db.execSQL("UPDATE media SET hidden=1 WHERE volume=? AND uri=?", arrayOf<Any>(LOCAL_VOLUME, s))
                }
                n++
            }
            return n
        }
    }

    /** files/images/video Uri → (卷, id)；本地文件（FileProvider）按 uri 列匹配不了，返回 null */
    private fun refOf(uri: String): Pair<String, Long>? = runCatching {
        val u = Uri.parse(uri)
        if (u.authority != MediaStore.AUTHORITY) return null
        val seg = u.pathSegments
        val volume = seg.getOrNull(0) ?: return null
        val id = seg.lastOrNull()?.toLongOrNull() ?: return null
        volume to id
    }.getOrNull()

    /** 日志用：时间范围 "2021-01..2026-11" */
    fun rangeLabel(): String {
        val r = range() ?: return "空"
        fun ym(ms: Long): String {
            if (ms <= 0) return "未知"
            val d = java.time.Instant.ofEpochMilli(ms).atZone(java.time.ZoneId.systemDefault())
            return "%04d-%02d".format(d.year, d.monthValue)
        }
        return "${ym(r.first)}..${ym(r.second)}"
    }

    fun logState(tag: String) {
        AppLog.i("[Index] $tag total=${count()} range=${rangeLabel()} v=$version")
    }
}
