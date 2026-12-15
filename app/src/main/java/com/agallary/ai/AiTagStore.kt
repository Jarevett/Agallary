package com.agallary.ai

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import com.agallary.util.AppLog
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * 本地端侧 AI 分析结果持久化数据库（`ai_tags.db`，WAL 模式，零 Room 注解开销）。
 *
 * 表结构：
 * - `ai_media`：记录每条已分析图片的 `media_uri`、`media_key`、`date_modified`、`analyzed_at`、`has_manual`；
 *   二次点击「一键分析」时通过 `date_modified` 精准跳过已分析且未修改的图片；
 * - `ai_media_tag`：多对多存储自动识别标签（带置信度）与用户长按手动指定标签（`is_manual=1`）；
 *   一张图可拥有多个标签，并同时出现在多个「影集」分类中；手动覆盖标签后不会被后续自动分析覆写。
 */
class AiTagStore(context: Context) : SQLiteOpenHelper(
    context.applicationContext,
    DB_NAME,
    null,
    DB_VERSION
) {
    private val _changeVersion = MutableStateFlow(0)
    /** 每次写入/改标签/清空时递增，UI 监听即可自动刷新影集、统计与元数据标签 */
    val changeVersion: StateFlow<Int> = _changeVersion.asStateFlow()

    override fun onConfigure(db: SQLiteDatabase) {
        super.onConfigure(db)
        runCatching { db.enableWriteAheadLogging() }
        runCatching { db.rawQuery("PRAGMA synchronous = NORMAL", null).use { it.moveToFirst() } }
        runCatching { db.rawQuery("PRAGMA temp_store = MEMORY", null).use { it.moveToFirst() } }
    }

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(
            """
            CREATE TABLE ai_media(
                media_uri TEXT PRIMARY KEY,
                media_key TEXT NOT NULL DEFAULT '',
                date_modified INTEGER NOT NULL DEFAULT 0,
                analyzed_at INTEGER NOT NULL DEFAULT 0,
                has_manual INTEGER NOT NULL DEFAULT 0
            )
            """.trimIndent()
        )
        db.execSQL(
            """
            CREATE TABLE ai_media_tag(
                media_uri TEXT NOT NULL,
                tag_id TEXT NOT NULL,
                confidence REAL NOT NULL DEFAULT 1.0,
                is_manual INTEGER NOT NULL DEFAULT 0,
                PRIMARY KEY(media_uri, tag_id)
            )
            """.trimIndent()
        )
        db.execSQL("CREATE INDEX idx_ai_tag_lookup ON ai_media_tag(tag_id, confidence DESC)")
        db.execSQL("CREATE INDEX idx_ai_tag_uri ON ai_media_tag(media_uri)")
        AppLog.i("[AI-DB] ai_tags.db initialized")
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        // 未来升级预留
    }

    private fun bumpVersion() {
        _changeVersion.value = _changeVersion.value + 1
    }

    /** 一次性读取全部已分析记录的 `(media_uri -> date_modified)`，供批量分析 O(1) 跳过已分析项 */
    fun loadAnalyzedMtimes(): Map<String, Long> {
        val result = HashMap<String, Long>(1024)
        readableDatabase.rawQuery("SELECT media_uri, date_modified FROM ai_media", null).use { c ->
            while (c.moveToNext()) {
                result[c.getString(0)] = c.getLong(1)
            }
        }
        return result
    }

    /** 查询单条记录是否已有手动标签（自动分析绝不覆盖用户手动分类） */
    fun hasManualTags(mediaUri: String): Boolean {
        readableDatabase.rawQuery(
            "SELECT has_manual FROM ai_media WHERE media_uri = ? LIMIT 1",
            arrayOf(mediaUri)
        ).use { c ->
            return c.moveToFirst() && c.getInt(0) != 0
        }
    }

    /**
     * 批量事务写入自动分析结果（单次 `IN` 查询替代 N 次逐行查询 + 编译 `SQLiteStatement` 零 `ContentValues` 分配，显著降低 SQLite 开销）。
     * 若某条媒体已被用户手动指定分类（`has_manual = 1`），仅更新 `date_modified` 而保留用户手动标签！
     */
    fun saveAutoBatch(
        entries: List<AutoBatchEntry>,
        notify: Boolean = true
    ) {
        if (entries.isEmpty()) return
        val db = writableDatabase
        val now = System.currentTimeMillis()
        db.beginTransactionNonExclusive()
        var upsertMediaStmt: android.database.sqlite.SQLiteStatement? = null
        var deleteAutoTagsStmt: android.database.sqlite.SQLiteStatement? = null
        var upsertTagStmt: android.database.sqlite.SQLiteStatement? = null
        try {
            val manualSet = HashSet<String>()
            val chunkSize = 500
            var offset = 0
            while (offset < entries.size) {
                val end = minOf(offset + chunkSize, entries.size)
                val count = end - offset
                val args = Array(count) { i -> entries[offset + i].mediaUri }
                val sb = StringBuilder(64 + count * 2)
                sb.append("SELECT media_uri FROM ai_media WHERE has_manual = 1 AND media_uri IN (")
                for (i in 0 until count) {
                    if (i > 0) sb.append(',')
                    sb.append('?')
                }
                sb.append(')')
                db.rawQuery(sb.toString(), args).use { c ->
                    while (c.moveToNext()) {
                        manualSet.add(c.getString(0))
                    }
                }
                offset = end
            }

            upsertMediaStmt = db.compileStatement(
                "INSERT OR REPLACE INTO ai_media(media_uri, media_key, date_modified, analyzed_at, has_manual) VALUES(?,?,?,?,?)"
            )
            deleteAutoTagsStmt = db.compileStatement(
                "DELETE FROM ai_media_tag WHERE media_uri = ? AND is_manual = 0"
            )
            upsertTagStmt = db.compileStatement(
                "INSERT OR REPLACE INTO ai_media_tag(media_uri, tag_id, confidence, is_manual) VALUES(?,?,?,0)"
            )

            for (e in entries) {
                val isManual = e.mediaUri in manualSet
                upsertMediaStmt.clearBindings()
                upsertMediaStmt.bindString(1, e.mediaUri)
                upsertMediaStmt.bindString(2, e.mediaKey)
                upsertMediaStmt.bindLong(3, e.dateModified)
                upsertMediaStmt.bindLong(4, now)
                upsertMediaStmt.bindLong(5, if (isManual) 1L else 0L)
                upsertMediaStmt.executeInsert()

                if (!isManual) {
                    deleteAutoTagsStmt.clearBindings()
                    deleteAutoTagsStmt.bindString(1, e.mediaUri)
                    deleteAutoTagsStmt.executeUpdateDelete()

                    for ((tag, conf) in e.tags) {
                        upsertTagStmt.clearBindings()
                        upsertTagStmt.bindString(1, e.mediaUri)
                        upsertTagStmt.bindString(2, tag.id)
                        upsertTagStmt.bindDouble(3, conf.coerceIn(0f, 1f).toDouble())
                        upsertTagStmt.executeInsert()
                    }
                }
            }
            db.setTransactionSuccessful()
        } finally {
            runCatching { upsertMediaStmt?.close() }
            runCatching { deleteAutoTagsStmt?.close() }
            runCatching { upsertTagStmt?.close() }
            db.endTransaction()
        }
        if (notify) bumpVersion()
    }

    /**
     * 用户长按手动指定/覆盖单张图片的 AI 分类标签（支持多标签，也可传空集清除该图标签）。
     */
    fun setManualTags(
        mediaUri: String,
        tags: Set<AiTag>,
        mediaKey: String = "",
        dateModified: Long = 0L
    ) {
        val db = writableDatabase
        val now = System.currentTimeMillis()
        db.beginTransactionNonExclusive()
        try {
            val existingKey: String
            val existingMtime: Long
            db.rawQuery(
                "SELECT media_key, date_modified FROM ai_media WHERE media_uri = ? LIMIT 1",
                arrayOf(mediaUri)
            ).use { c ->
                if (c.moveToFirst()) {
                    existingKey = c.getString(0)
                    existingMtime = c.getLong(1)
                } else {
                    existingKey = mediaKey
                    existingMtime = dateModified
                }
            }
            val mediaCv = ContentValues(5).apply {
                put("media_uri", mediaUri)
                put("media_key", mediaKey.ifBlank { existingKey })
                put("date_modified", if (dateModified > 0L) dateModified else existingMtime)
                put("analyzed_at", now)
                put("has_manual", 1)
            }
            db.insertWithOnConflict("ai_media", null, mediaCv, SQLiteDatabase.CONFLICT_REPLACE)
            db.delete("ai_media_tag", "media_uri = ?", arrayOf(mediaUri))
            for (tag in tags) {
                val tagCv = ContentValues(4).apply {
                    put("media_uri", mediaUri)
                    put("tag_id", tag.id)
                    put("confidence", 1.0f)
                    put("is_manual", 1)
                }
                db.insertWithOnConflict("ai_media_tag", null, tagCv, SQLiteDatabase.CONFLICT_REPLACE)
            }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
        bumpVersion()
    }

    /** 读取单张图片已识别/手动指定的全部标签（手动优先，其次按置信度降序） */
    fun getTagsForMedia(mediaUri: String): List<AiMediaTag> {
        val list = ArrayList<AiMediaTag>(4)
        readableDatabase.rawQuery(
            """
            SELECT tag_id, confidence, is_manual
            FROM ai_media_tag
            WHERE media_uri = ?
            ORDER BY is_manual DESC, confidence DESC
            """.trimIndent(),
            arrayOf(mediaUri)
        ).use { c ->
            while (c.moveToNext()) {
                val tag = AiTag.fromId(c.getString(0)) ?: continue
                list.add(AiMediaTag(tag = tag, confidence = c.getFloat(1), isManual = c.getInt(2) != 0))
            }
        }
        return list
    }

    /**
     * 获取全部非空「影集」列表（未分析或清空后返回空列表）。
     * 封面优先取该标签下置信度最高的一张图片 URI。
     */
    fun getSmartAlbums(): List<AiSmartAlbum> {
        val counts = HashMap<AiTag, Int>()
        val covers = HashMap<AiTag, String>()
        readableDatabase.rawQuery(
            """
            SELECT tag_id, COUNT(DISTINCT media_uri) AS cnt
            FROM ai_media_tag
            GROUP BY tag_id
            """.trimIndent(),
            null
        ).use { c ->
            while (c.moveToNext()) {
                val tag = AiTag.fromId(c.getString(0)) ?: continue
                val cnt = c.getInt(1)
                if (cnt > 0) counts[tag] = cnt
            }
        }
        if (counts.isEmpty()) return emptyList()

        for (tag in counts.keys) {
            readableDatabase.rawQuery(
                """
                SELECT media_uri
                FROM ai_media_tag
                WHERE tag_id = ?
                ORDER BY is_manual DESC, confidence DESC
                LIMIT 1
                """.trimIndent(),
                arrayOf(tag.id)
            ).use { c ->
                if (c.moveToFirst()) covers[tag] = c.getString(0)
            }
        }
        return counts.entries
            .map { (tag, cnt) -> AiSmartAlbum(tag = tag, count = cnt, coverUri = covers[tag]) }
            .sortedWith(compareByDescending<AiSmartAlbum> { it.count }.thenBy { it.tag.sortOrder })
    }

    /** 查询某个「影集」分类下的全部媒体 URI（按置信度降序） */
    fun getUrisForTag(tag: AiTag): List<String> {
        val out = ArrayList<String>(64)
        readableDatabase.rawQuery(
            """
            SELECT media_uri
            FROM ai_media_tag
            WHERE tag_id = ?
            ORDER BY is_manual DESC, confidence DESC
            """.trimIndent(),
            arrayOf(tag.id)
        ).use { c ->
            while (c.moveToNext()) out.add(c.getString(0))
        }
        return out
    }

    /**
     * 根据搜索词（支持 10 国语言标签名与中英别名）同步查询匹配的媒体 URI 集合。
     * 供 `&` 多重搜索直接交集过滤使用。
     */
    fun searchUrisByTagQuery(token: String): Set<String> {
        val matchedTags = AiTag.matchQueryToken(token)
        if (matchedTags.isEmpty()) return emptySet()
        val placeholders = matchedTags.joinToString(",") { "?" }
        val args = matchedTags.map { it.id }.toTypedArray()
        val out = HashSet<String>(64)
        readableDatabase.rawQuery(
            "SELECT DISTINCT media_uri FROM ai_media_tag WHERE tag_id IN ($placeholders)",
            args
        ).use { c ->
            while (c.moveToNext()) out.add(c.getString(0))
        }
        return out
    }

    /** 快速判断是否存在任何已生成的 AI 影集数据（用于控制「影集」大类显隐） */
    fun hasAnyAnalysisData(): Boolean {
        readableDatabase.rawQuery("SELECT 1 FROM ai_media_tag LIMIT 1", null).use { c ->
            return c.moveToFirst()
        }
    }

    /** 读取 AI 分析统计（已分析图片数、标签关联数、非空影集数） */
    fun getStats(): AiStats {
        var analyzed = 0
        var links = 0
        var albums = 0
        readableDatabase.rawQuery("SELECT COUNT(*) FROM ai_media", null).use { c ->
            if (c.moveToFirst()) analyzed = c.getInt(0)
        }
        readableDatabase.rawQuery("SELECT COUNT(*), COUNT(DISTINCT tag_id) FROM ai_media_tag", null).use { c ->
            if (c.moveToFirst()) {
                links = c.getInt(0)
                albums = c.getInt(1)
            }
        }
        return AiStats(analyzedMediaCount = analyzed, totalTagLinks = links, smartAlbumCount = albums)
    }

    /** 一键清空全部 AI 分析数据（清空后影集大类自动隐藏） */
    fun clearAll() {
        val db = writableDatabase
        db.beginTransactionNonExclusive()
        try {
            db.delete("ai_media_tag", null, null)
            db.delete("ai_media", null, null)
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
        bumpVersion()
        AppLog.i("[AI-DB] All AI analysis data cleared")
    }

    data class AutoBatchEntry(
        val mediaUri: String,
        val mediaKey: String,
        val dateModified: Long,
        val tags: List<Pair<AiTag, Float>>
    )

    companion object {
        private const val DB_NAME = "ai_tags.db"
        private const val DB_VERSION = 1

        @Volatile
        private var instance: AiTagStore? = null

        fun get(context: Context): AiTagStore {
            return instance ?: synchronized(this) {
                instance ?: AiTagStore(context.applicationContext).also { instance = it }
            }
        }
    }
}
