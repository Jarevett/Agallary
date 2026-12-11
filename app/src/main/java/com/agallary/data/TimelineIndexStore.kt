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
 * · `hidden` 与 `excluded` 列在 SQL 里过滤，总数/偏移量才精确（应用层过滤会让 placeholder 位置错位）；
 * · 全盘扫描补充项以 volume='local' 入同一张表，`uri` 列存 FileProvider 地址，其余行 uri 为空（按卷+id 拼）。
 */
class TimelineIndexStore(context: Context) :
    SQLiteOpenHelper(context.applicationContext, "timeline_index.db", null, SCHEMA) {

    companion object {
        /** v3：新增 excluded 列用于全局排除文件夹过滤（第二轮需求 #3） */
        const val SCHEMA = 3
        const val LOCAL_VOLUME = "local"
        private const val COLS =
            "volume,id,t,date_taken,date_added,date_modified,gen,name,mime,media_type,kind," +
                "w,h,dur,size,bucket_id,bucket_name,rel_path,path,fav,uri"
    }

    init {
        // WAL：同步在一个事务里整批写入时，分页读仍然读到提交前的旧快照，不会读到一半
        setWriteAheadLoggingEnabled(true)
    }

    override fun onConfigure(db: SQLiteDatabase) {
        super.onConfigure(db)
        // 本地缓存库（可随时从 MediaStore 重建）：WAL + synchronous=NORMAL + 内存临时表 + 16MB mmap 加速冷启动与扫描读写
        runCatching {
            db.enableWriteAheadLogging()
            db.rawQuery("PRAGMA synchronous=NORMAL", null).close()
            db.rawQuery("PRAGMA temp_store=MEMORY", null).close()
            db.rawQuery("PRAGMA mmap_size=16777216", null).close()
        }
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
              excluded INTEGER NOT NULL DEFAULT 0,
              uri TEXT,
              PRIMARY KEY(volume, id)
            )
            """.trimIndent()
        )
        db.execSQL("CREATE INDEX idx_media_t ON media(hidden, excluded, t DESC, id DESC)")
        db.execSQL("CREATE INDEX idx_media_day ON media(hidden, excluded, day)")
        db.execSQL("CREATE INDEX idx_media_bucket ON media(bucket_id)")
        db.execSQL("CREATE INDEX idx_media_bucket_t ON media(hidden, excluded, bucket_id, t DESC, id DESC)")
        db.execSQL("CREATE INDEX idx_media_kind_t ON media(hidden, excluded, kind, t DESC, id DESC)")
        db.execSQL("CREATE INDEX idx_media_kind_day ON media(hidden, excluded, kind, day)")
        db.execSQL("CREATE TABLE meta(k TEXT PRIMARY KEY, v TEXT)")
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        // 索引只是 MediaStore 的缓存：结构变了直接重建，下次同步会全量补回
        db.execSQL("DROP TABLE IF EXISTS media")
        db.execSQL("DROP TABLE IF EXISTS meta")
        onCreate(db)
    }

    private val extraIndexesEnsured = java.util.concurrent.atomic.AtomicBoolean(false)

    /**
     * 延后在首帧渲染后的后台低优先级任务中补齐旧库的附加复合索引，
     * 绝不在冷启动 `onOpen` 临界路径上执行 `CREATE INDEX` DDL 抢占写锁。
     */
    fun ensureExtraIndexes() {
        if (!extraIndexesEnsured.compareAndSet(false, true)) return
        runCatching {
            val db = writableDatabase
            db.execSQL("CREATE INDEX IF NOT EXISTS idx_media_bucket_t ON media(hidden, excluded, bucket_id, t DESC, id DESC)")
            db.execSQL("CREATE INDEX IF NOT EXISTS idx_media_kind_t ON media(hidden, excluded, kind, t DESC, id DESC)")
            db.execSQL("CREATE INDEX IF NOT EXISTS idx_media_kind_day ON media(hidden, excluded, kind, day)")
        }.onFailure { AppLog.w("[Index] 建附加索引失败：${it.message}") }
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

    private fun filterClause(filter: TimelineFilter): String = when (filter) {
        TimelineFilter.ALL -> "hidden=0 AND excluded=0"
        TimelineFilter.VISUAL -> "hidden=0 AND excluded=0 AND kind IN (0, 1)"
        TimelineFilter.AUDIO -> "hidden=0 AND excluded=0 AND kind = 2"
    }

    /** 时间流可见条数（不含隐藏与排除） */
    fun count(filter: TimelineFilter = TimelineFilter.ALL): Int =
        readableDatabase.rawQuery("SELECT COUNT(*) FROM media WHERE ${filterClause(filter)}", null).use {
            if (it.moveToFirst()) it.getInt(0) else 0
        }

    /** 某个卷（不含隐藏/排除过滤）的行数，同步时和 MediaStore 的实际行数比对 */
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
    fun dayHistogram(filter: TimelineFilter = TimelineFilter.ALL): Pair<LongArray, IntArray> =
        readableDatabase.rawQuery(
            "SELECT day, COUNT(*) FROM media WHERE ${filterClause(filter)} GROUP BY day ORDER BY day DESC",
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
        readableDatabase.rawQuery("SELECT MIN(t), MAX(t), COUNT(*) FROM media WHERE hidden=0 AND excluded=0", null).use {
            if (it.moveToFirst() && it.getInt(2) > 0) it.getLong(0) to it.getLong(1) else null
        }

    /** 一页：ORDER BY t DESC, id DESC 走 idx_media_t / idx_media_kind_t 索引，本地 OFFSET 只需几毫秒 */
    fun page(
        offset: Int,
        limit: Int,
        favorites: Set<String>,
        filter: TimelineFilter = TimelineFilter.ALL
    ): List<MediaItem> {
        if (limit <= 0) return emptyList()
        return readableDatabase.rawQuery(
            "SELECT $COLS FROM media WHERE ${filterClause(filter)} ORDER BY t DESC, id DESC LIMIT ? OFFSET ?",
            arrayOf(limit.toString(), offset.coerceAtLeast(0).toString())
        ).use { c ->
            val out = ArrayList<MediaItem>(c.count)
            while (c.moveToNext()) out += rowToItem(c, favorites)
            out
        }
    }

    /** 游标快路径：顺序翻页时走索引 B-Tree 定位，避免大 OFFSET 线性扫描 */
    fun pageAfter(
        afterT: Long,
        afterId: Long,
        limit: Int,
        favorites: Set<String>,
        filter: TimelineFilter = TimelineFilter.ALL
    ): List<MediaItem> {
        if (limit <= 0) return emptyList()
        return readableDatabase.rawQuery(
            "SELECT $COLS FROM media WHERE ${filterClause(filter)} " +
                "AND (t < ? OR (t = ? AND id < ?)) ORDER BY t DESC, id DESC LIMIT ?",
            arrayOf(afterT.toString(), afterT.toString(), afterId.toString(), limit.toString())
        ).use { c ->
            val out = ArrayList<MediaItem>(c.count)
            while (c.moveToNext()) out += rowToItem(c, favorites)
            out
        }
    }

    /** 某个文件夹的可见条数 */
    fun folderCount(bucketId: Long): Int =
        readableDatabase.rawQuery(
            "SELECT COUNT(*) FROM media WHERE hidden=0 AND excluded=0 AND bucket_id=? AND volume != ?",
            arrayOf(bucketId.toString(), LOCAL_VOLUME)
        ).use { if (it.moveToFirst()) it.getInt(0) else 0 }

    /** 文件夹详情的一页（与时间流同一排序），走 idx_media_bucket_t */
    fun folderPage(bucketId: Long, offset: Int, limit: Int, favorites: Set<String>): List<MediaItem> {
        if (limit <= 0) return emptyList()
        return readableDatabase.rawQuery(
            "SELECT $COLS FROM media WHERE hidden=0 AND excluded=0 AND bucket_id=? AND volume != ? ORDER BY t DESC, id DESC LIMIT ? OFFSET ?",
            arrayOf(bucketId.toString(), LOCAL_VOLUME, limit.toString(), offset.coerceAtLeast(0).toString())
        ).use { c ->
            val out = ArrayList<MediaItem>(c.count)
            while (c.moveToNext()) out += rowToItem(c, favorites)
            out
        }
    }

    private fun buildSearchWhere(filter: SearchFilter): Pair<String, Array<String>> {
        val clauses = ArrayList<String>(6)
        val args = ArrayList<String>(4)
        clauses += "hidden=0 AND excluded=0"
        when (filter.kind) {
            MediaKind.IMAGE -> clauses += "kind=0"
            MediaKind.VIDEO -> clauses += "kind=1"
            MediaKind.AUDIO -> clauses += "kind=2"
            null -> clauses += "kind IN (0, 1, 2)"
        }
        val q = filter.query.trim()
        if (q.isNotEmpty()) {
            clauses += "(name LIKE ? OR bucket_name LIKE ? OR rel_path LIKE ?)"
            val pattern = "%$q%"
            args += pattern
            args += pattern
            args += pattern
        }
        filter.fromDate?.let {
            clauses += "t >= ?"
            args += it.toString()
        }
        filter.toDate?.let {
            clauses += "t <= ?"
            args += it.toString()
        }
        return clauses.joinToString(" AND ") to args.toTypedArray()
    }

    /**
     * 拉取满足类型与时间范围的候选条目（供多条件 `&` / 星期 / AI 标签内存精准过滤）。
     * 已通过索引过滤 hidden=0、excluded=0、kind 与 [fromDate, toDate]，按 t DESC, id DESC 排序。
     */
    fun searchCandidates(
        kind: MediaKind?,
        fromDate: Long?,
        toDate: Long?,
        favorites: Set<String>
    ): List<MediaItem> {
        val (where, args) = buildSearchWhere(
            SearchFilter(query = "", kind = kind, fromDate = fromDate, toDate = toDate)
        )
        return readableDatabase.rawQuery(
            "SELECT $COLS FROM media WHERE $where ORDER BY t DESC, id DESC",
            args
        ).use { c ->
            val out = ArrayList<MediaItem>(c.count)
            while (c.moveToNext()) out += rowToItem(c, favorites)
            out
        }
    }

    fun searchCount(filter: SearchFilter): Int {
        val (where, args) = buildSearchWhere(filter)
        return readableDatabase.rawQuery(
            "SELECT COUNT(*) FROM media WHERE $where",
            args
        ).use { if (it.moveToFirst()) it.getInt(0) else 0 }
    }

    fun searchPage(
        filter: SearchFilter,
        offset: Int,
        limit: Int,
        favorites: Set<String>
    ): List<MediaItem> {
        if (limit <= 0) return emptyList()
        val (where, args) = buildSearchWhere(filter)
        val allArgs = args + arrayOf(limit.toString(), offset.coerceAtLeast(0).toString())
        return readableDatabase.rawQuery(
            "SELECT $COLS FROM media WHERE $where ORDER BY t DESC, id DESC LIMIT ? OFFSET ?",
            allArgs
        ).use { c ->
            val out = ArrayList<MediaItem>(c.count)
            while (c.moveToNext()) out += rowToItem(c, favorites)
            out
        }
    }

    /** 全部可见项（全选用）；几万条约 100ms，必须在 IO 线程调用 */
    fun all(favorites: Set<String>, filter: TimelineFilter = TimelineFilter.ALL): List<MediaItem> =
        page(0, Int.MAX_VALUE, favorites, filter)

    /** 时间轴闭区间 [startPos, endPos] 全部可见项（R4-6 跨页范围连选用），必须在 IO 线程调用 */
    fun rangeItems(
        startPos: Int,
        endPos: Int,
        favorites: Set<String>,
        filter: TimelineFilter = TimelineFilter.ALL
    ): List<MediaItem> {
        val lo = minOf(startPos, endPos).coerceAtLeast(0)
        val hi = maxOf(startPos, endPos).coerceAtLeast(lo)
        return page(lo, hi - lo + 1, favorites, filter)
    }

    /** 文件夹内全部可见项（文件夹全选用），必须在 IO 线程调用 */
    fun folderAll(bucketId: Long, favorites: Set<String>): List<MediaItem> =
        folderPage(bucketId, 0, Int.MAX_VALUE, favorites)

    /** 文件夹内某条的绝对位置（R4-6 文件夹跨页范围连选用） */
    fun folderPositionOf(bucketId: Long, volume: String, id: Long): Int? {
        val db = readableDatabase
        val t = db.rawQuery(
            "SELECT t FROM media WHERE hidden=0 AND excluded=0 AND bucket_id=? AND volume=? AND id=?",
            arrayOf(bucketId.toString(), volume, id.toString())
        ).use { if (it.moveToFirst()) it.getLong(0) else null } ?: return null
        return db.rawQuery(
            "SELECT COUNT(*) FROM media WHERE hidden=0 AND excluded=0 AND bucket_id=? AND volume != ? " +
                "AND (t > ? OR (t = ? AND id > ?))",
            arrayOf(bucketId.toString(), LOCAL_VOLUME, t.toString(), t.toString(), id.toString())
        ).use { if (it.moveToFirst()) it.getInt(0) else null }
    }

    /** 文件夹闭区间 [startPos, endPos] 全部可见项（R4-6） */
    fun folderRangeItems(bucketId: Long, startPos: Int, endPos: Int, favorites: Set<String>): List<MediaItem> {
        val lo = minOf(startPos, endPos).coerceAtLeast(0)
        val hi = maxOf(startPos, endPos).coerceAtLeast(lo)
        return folderPage(bucketId, lo, hi - lo + 1, favorites)
    }

    /** 某条在时间流里的位置（查看器从索引按位置翻页时用来校准）；不在表里返回 null */
    fun positionOf(volume: String, id: Long, filter: TimelineFilter = TimelineFilter.ALL): Int? {
        val db = readableDatabase
        val clause = filterClause(filter)
        val t = db.rawQuery(
            "SELECT t FROM media WHERE volume=? AND id=? AND $clause", arrayOf(volume, id.toString())
        ).use { if (it.moveToFirst()) it.getLong(0) else null } ?: return null
        return db.rawQuery(
            "SELECT COUNT(*) FROM media WHERE $clause AND (t > ? OR (t = ? AND id > ?))",
            arrayOf(t.toString(), t.toString(), id.toString())
        ).use { if (it.moveToFirst()) it.getInt(0) else null }
    }

    /** 按 (volume, id) 批量查本地索引（支持 MediaStore 与 local 全盘扫描项，供自定义媒体库/书签快速反查） */
    fun itemsByRefs(refs: List<Pair<String, Long>>, favorites: Set<String>): Map<String, MediaItem> {
        if (refs.isEmpty()) return emptyMap()
        val out = HashMap<String, MediaItem>(refs.size)
        val byVol = refs.groupBy({ it.first }, { it.second })
        byVol.forEach { (vol, ids) ->
            ids.chunked(400).forEach { chunk ->
                val ph = chunk.joinToString(",") { "?" }
                val args = arrayOf(vol) + chunk.map { it.toString() }.toTypedArray()
                readableDatabase.rawQuery(
                    "SELECT $COLS FROM media WHERE volume=? AND id IN ($ph)",
                    args
                ).use { c ->
                    while (c.moveToNext()) {
                        val item = rowToItem(c, favorites)
                        out[item.key] = item
                    }
                }
            }
        }
        return out
    }

    /** 按 Uri 字符串反查索引中的条目（先按 MediaStore 卷+id，再按 local uri 列） */
    fun itemByUri(uriStr: String, favorites: Set<String>): MediaItem? {
        val ref = refOf(uriStr)
        if (ref != null) {
            return readableDatabase.rawQuery(
                "SELECT $COLS FROM media WHERE volume=? AND id=?",
                arrayOf(ref.first, ref.second.toString())
            ).use { if (it.moveToFirst()) rowToItem(it, favorites) else null }
        }
        return readableDatabase.rawQuery(
            "SELECT $COLS FROM media WHERE volume=? AND uri=?",
            arrayOf(LOCAL_VOLUME, uriStr)
        ).use { if (it.moveToFirst()) rowToItem(it, favorites) else null }
    }

    /**
     * 文件夹聚合：GROUP BY bucket_id，封面取该组最新一条（SQLite 的 MAX() 裸列语义）。
     * 自动排除 hidden=1 与 excluded=1 的条目。
     */
    fun folders(): List<FolderEntry> =
        readableDatabase.rawQuery(
            "SELECT bucket_id, bucket_name, rel_path, COUNT(*), MAX(t), volume, id, mime, media_type, name, date_modified " +
                "FROM media WHERE hidden=0 AND excluded=0 AND volume != ? GROUP BY bucket_id ORDER BY COUNT(*) DESC",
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

        fun upsert(item: MediaItem, hidden: Boolean, excluded: Boolean = false) {
            val st = upsertStmt ?: db.compileStatement(
                "INSERT OR REPLACE INTO media($COLS,day,hidden,excluded) VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)"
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
            st.bindLong(24, if (excluded) 1 else 0)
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
                    db.execSQL("UPDATE media SET hidden=1 WHERE volume=? AND uri=?", arrayOf<Any>(LOCAL_VOLUME, s))
                }
                n++
            }
            return n
        }

        /**
         * 把排除文件夹前缀整体落到 excluded 列（第二轮需求 #3）。
         * 用 SUBSTR 精确前缀匹配（不用 LIKE，避免目录名里的 `_`/`%` 如 Trip_2026 被当通配符误匹配），
         * 同时匹配 path 绝对路径与 MediaStore rel_path 相对路径。
         */
        fun applyExcluded(prefixes: Set<String>, extRoot: String = FullScanner.externalRootPath()): Int {
            db.execSQL("UPDATE media SET excluded=0 WHERE excluded!=0")
            if (prefixes.isEmpty()) return 0
            val cleanRoot = extRoot.trimEnd('/')
            var affected = 0
            prefixes.forEach { raw ->
                val p = raw.trimEnd('/')
                if (p.isEmpty()) return@forEach
                val withSlash = "$p/"
                val stPath = db.compileStatement(
                    "UPDATE media SET excluded=1 WHERE path = ? OR SUBSTR(path, 1, ?) = ?"
                )
                try {
                    stPath.bindString(1, p)
                    stPath.bindLong(2, withSlash.codePointCount(0, withSlash.length).toLong())
                    stPath.bindString(3, withSlash)
                    affected += stPath.executeUpdateDelete()
                } finally {
                    stPath.close()
                }

                val rel = when {
                    p.startsWith("$cleanRoot/") -> p.removePrefix("$cleanRoot/")
                    p.startsWith("/sdcard/") -> p.removePrefix("/sdcard/")
                    else -> null
                }?.trimEnd('/')
                if (!rel.isNullOrEmpty()) {
                    val relSlash = "$rel/"
                    val stRel = db.compileStatement(
                        "UPDATE media SET excluded=1 WHERE rel_path = ? OR rel_path = ? OR SUBSTR(rel_path, 1, ?) = ?"
                    )
                    try {
                        stRel.bindString(1, rel)
                        stRel.bindString(2, relSlash)
                        stRel.bindLong(3, relSlash.codePointCount(0, relSlash.length).toLong())
                        stRel.bindString(4, relSlash)
                        affected += stRel.executeUpdateDelete()
                    } finally {
                        stRel.close()
                    }
                }
            }
            return affected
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
