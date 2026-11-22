package com.agallary.data

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import android.net.Uri
import com.agallary.util.AppLog
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * 用户数据：相簿、相簿条目、隐藏项、本地收藏（Android 10 没有 is_favorite 列时兜底）。
 *
 * 为什么不用 Room：这里只有 4 张表、不到 200 行 SQL，手写 SQLiteOpenHelper
 * 可以完全避开注解处理器与 Kotlin 2.3 的版本对齐问题（构建稳定性优先）。
 *
 * 关键安全约束：**删除相簿只删关联行，绝不动媒体文件**；隐藏同理，只记录 Uri。
 */
class AlbumStore(context: Context) : SQLiteOpenHelper(context, "agallary.db", null, 1) {

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(
            """
            CREATE TABLE album(
              id INTEGER PRIMARY KEY AUTOINCREMENT,
              name TEXT NOT NULL,
              cover_uri TEXT,
              sort_index INTEGER NOT NULL DEFAULT 0,
              created_at INTEGER NOT NULL
            )
            """.trimIndent()
        )
        db.execSQL(
            """
            CREATE TABLE album_item(
              album_id INTEGER NOT NULL,
              media_uri TEXT NOT NULL,
              media_id INTEGER NOT NULL,
              volume TEXT NOT NULL,
              added_at INTEGER NOT NULL,
              PRIMARY KEY(album_id, media_uri)
            )
            """.trimIndent()
        )
        db.execSQL("CREATE INDEX idx_album_item_media ON album_item(media_uri)")
        db.execSQL(
            """
            CREATE TABLE hidden_item(
              media_uri TEXT PRIMARY KEY,
              added_at INTEGER NOT NULL
            )
            """.trimIndent()
        )
        db.execSQL(
            """
            CREATE TABLE favorite_item(
              media_uri TEXT PRIMARY KEY,
              added_at INTEGER NOT NULL
            )
            """.trimIndent()
        )
        AppLog.i("[DB] 数据库已创建")
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        // V1 只有版本 1；后续升级在这里写迁移，不 drop 用户数据
    }

    // ---------------- 相簿 ----------------

    suspend fun listAlbums(): List<Album> = withContext(Dispatchers.IO) {
        // 隐藏项不计数，也不能当封面：封面被隐藏时换成相簿里最新加入的未隐藏条目（没有就不显示封面）
        val sql = """
            SELECT a.id, a.name,
              CASE WHEN a.cover_uri IS NOT NULL AND a.cover_uri NOT IN (SELECT media_uri FROM hidden_item)
                   THEN a.cover_uri
                   ELSE (SELECT j.media_uri FROM album_item j
                         WHERE j.album_id = a.id AND j.media_uri NOT IN (SELECT media_uri FROM hidden_item)
                         ORDER BY j.added_at DESC LIMIT 1)
              END AS cover,
              a.created_at,
              (SELECT COUNT(*) FROM album_item i
               WHERE i.album_id = a.id AND i.media_uri NOT IN (SELECT media_uri FROM hidden_item)) AS cnt
            FROM album a
            ORDER BY a.sort_index ASC, a.created_at DESC
        """.trimIndent()
        val out = mutableListOf<Album>()
        readableDatabase.rawQuery(sql, null).use { c ->
            while (c.moveToNext()) {
                out += Album(
                    id = c.getLong(0),
                    name = c.getString(1),
                    coverUri = if (c.isNull(2)) null else c.getString(2),
                    createdAt = c.getLong(3),
                    count = c.getInt(4)
                )
            }
        }
        out
    }

    suspend fun createAlbum(name: String): Long = withContext(Dispatchers.IO) {
        val values = ContentValues().apply {
            put("name", name)
            put("created_at", System.currentTimeMillis())
            put("sort_index", System.currentTimeMillis())
        }
        val id = writableDatabase.insert("album", null, values)
        AppLog.i("[Album] 创建：id=$id name=$name")
        id
    }

    suspend fun renameAlbum(id: Long, name: String) = withContext(Dispatchers.IO) {
        val values = ContentValues().apply { put("name", name) }
        writableDatabase.update("album", values, "id=?", arrayOf(id.toString()))
        AppLog.i("[Album] 重命名：id=$id name=$name")
    }

    suspend fun deleteAlbum(id: Long) = withContext(Dispatchers.IO) {
        val db = writableDatabase
        db.beginTransaction()
        try {
            db.delete("album_item", "album_id=?", arrayOf(id.toString()))
            db.delete("album", "id=?", arrayOf(id.toString()))
            db.setTransactionSuccessful()
            AppLog.i("[Album] 删除：id=$id（只删关联，不动文件）")
        } finally {
            db.endTransaction()
        }
    }

    suspend fun setCover(id: Long, uri: String?) = withContext(Dispatchers.IO) {
        val values = ContentValues().apply { put("cover_uri", uri) }
        writableDatabase.update("album", values, "id=?", arrayOf(id.toString()))
    }

    /** 加入相簿：同一条媒体重复加入会被主键挡掉，不报错 */
    suspend fun addToAlbum(albumId: Long, items: List<MediaItem>): Int = withContext(Dispatchers.IO) {
        if (items.isEmpty()) return@withContext 0
        val db = writableDatabase
        var added = 0
        db.beginTransaction()
        try {
            items.forEach { item ->
                val values = ContentValues().apply {
                    put("album_id", albumId)
                    put("media_uri", item.uri.toString())
                    put("media_id", item.id)
                    put("volume", item.volume)
                    put("added_at", System.currentTimeMillis())
                }
                if (db.insertWithOnConflict("album_item", null, values, SQLiteDatabase.CONFLICT_IGNORE) != -1L) {
                    added++
                }
            }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
        AppLog.i("[Album] 加入相簿：albumId=$albumId 请求=${items.size} 实际新增=$added")
        added
    }

    suspend fun removeFromAlbum(albumId: Long, uris: List<String>) = withContext(Dispatchers.IO) {
        if (uris.isEmpty()) return@withContext
        val placeholders = uris.joinToString(",") { "?" }
        writableDatabase.delete(
            "album_item",
            "album_id=? AND media_uri IN ($placeholders)",
            arrayOf(albumId.toString(), *uris.toTypedArray())
        )
        AppLog.i("[Album] 移出相簿：albumId=$albumId 数量=${uris.size}")
    }

    /** 相簿内的 Uri 列表，按加入时间倒序 */
    suspend fun albumUris(albumId: Long): List<String> = withContext(Dispatchers.IO) {
        val out = mutableListOf<String>()
        readableDatabase.rawQuery(
            "SELECT media_uri FROM album_item WHERE album_id=? ORDER BY added_at DESC",
            arrayOf(albumId.toString())
        ).use { c -> while (c.moveToNext()) out += c.getString(0) }
        out
    }

    /** 相簿内的 (volume, id) 引用，供 MediaStore 批量查询 */
    suspend fun albumRefs(albumId: Long): List<Pair<String, Long>> = withContext(Dispatchers.IO) {
        val out = mutableListOf<Pair<String, Long>>()
        readableDatabase.rawQuery(
            // 隐藏项在这里排除：相簿详情、它的查看器都不再出现隐藏的照片
            "SELECT i.volume, i.media_id FROM album_item i LEFT JOIN hidden_item h ON h.media_uri = i.media_uri " +
                "WHERE i.album_id=? AND h.media_uri IS NULL ORDER BY i.added_at DESC",
            arrayOf(albumId.toString())
        ).use { c ->
            while (c.moveToNext()) out += (c.getString(0) ?: "external_primary") to c.getLong(1)
        }
        out
    }

    suspend fun albumCount(albumId: Long): Int = withContext(Dispatchers.IO) {
        readableDatabase.rawQuery(
            "SELECT COUNT(*) FROM album_item i LEFT JOIN hidden_item h ON h.media_uri = i.media_uri " +
                "WHERE i.album_id=? AND h.media_uri IS NULL",
            arrayOf(albumId.toString())
        ).use { c -> if (c.moveToFirst()) c.getInt(0) else 0 }
    }

    // ---------------- 隐藏 ----------------

    suspend fun hiddenUris(): Set<String> = withContext(Dispatchers.IO) {
        val out = mutableSetOf<String>()
        readableDatabase.rawQuery("SELECT media_uri FROM hidden_item", null).use { c ->
            while (c.moveToNext()) out += c.getString(0)
        }
        out
    }

    suspend fun hide(items: List<MediaItem>): Int = withContext(Dispatchers.IO) {
        var n = 0
        val db = writableDatabase
        db.beginTransaction()
        try {
            items.forEach {
                val v = ContentValues().apply {
                    put("media_uri", it.uri.toString())
                    put("added_at", System.currentTimeMillis())
                }
                if (db.insertWithOnConflict("hidden_item", null, v, SQLiteDatabase.CONFLICT_IGNORE) != -1L) n++
            }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
        AppLog.i("[Hidden] 隐藏 ${items.size} 项，实际新增 $n")
        n
    }

    suspend fun unhide(uris: List<String>) = withContext(Dispatchers.IO) {
        if (uris.isEmpty()) return@withContext
        val ph = uris.joinToString(",") { "?" }
        writableDatabase.delete("hidden_item", "media_uri IN ($ph)", uris.toTypedArray())
        AppLog.i("[Hidden] 取消隐藏 ${uris.size} 项")
    }

    // ---------------- 本地收藏（API 29 兜底） ----------------

    suspend fun localFavorites(): Set<String> = withContext(Dispatchers.IO) {
        val out = mutableSetOf<String>()
        readableDatabase.rawQuery("SELECT media_uri FROM favorite_item", null).use { c ->
            while (c.moveToNext()) out += c.getString(0)
        }
        out
    }

    suspend fun setLocalFavorite(uri: Uri, favorite: Boolean) = withContext(Dispatchers.IO) {
        if (favorite) {
            writableDatabase.insertWithOnConflict(
                "favorite_item", null,
                ContentValues().apply {
                    put("media_uri", uri.toString())
                    put("added_at", System.currentTimeMillis())
                },
                SQLiteDatabase.CONFLICT_REPLACE
            )
        } else {
            writableDatabase.delete("favorite_item", "media_uri=?", arrayOf(uri.toString()))
        }
    }
}
