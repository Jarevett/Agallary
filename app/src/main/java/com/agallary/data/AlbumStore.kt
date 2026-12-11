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
class AlbumStore(context: Context) : SQLiteOpenHelper(context, "agallary.db", null, 2) {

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
        createNestedTable(db)
        AppLog.i("[DB] 数据库已创建")
    }

    private fun createNestedTable(db: SQLiteDatabase) {
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS album_nested(
              parent_album_id INTEGER NOT NULL,
              target_type TEXT NOT NULL,
              target_id INTEGER NOT NULL,
              target_name TEXT NOT NULL DEFAULT '',
              added_at INTEGER NOT NULL,
              PRIMARY KEY(parent_album_id, target_type, target_id)
            )
            """.trimIndent()
        )
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_album_nested_target ON album_nested(target_type, target_id)")
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        if (oldVersion < 2) {
            createNestedTable(db)
            AppLog.i("[DB] 数据库已升级：$oldVersion -> $newVersion（新增 album_nested 嵌套表）")
        }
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
        dissolveAlbumsInternal(listOf(id))
    }

    /** 批量解散组合：仅删除组合记录、组合媒体关联及嵌套关联，绝不删除原媒体文件 */
    suspend fun dissolveAlbums(ids: Collection<Long>): Int = withContext(Dispatchers.IO) {
        dissolveAlbumsInternal(ids)
    }

    private fun dissolveAlbumsInternal(ids: Collection<Long>): Int {
        val plan = AlbumNestingGraph.planDissolve(ids)
        if (plan.albumIdsToDelete.isEmpty()) return 0
        val db = writableDatabase
        var removed = 0
        db.beginTransaction()
        try {
            plan.albumIdsToDelete.forEach { id ->
                val idArg = arrayOf(id.toString())
                db.delete("album_item", "album_id=?", idArg)
                db.delete("album_nested", "parent_album_id=?", idArg)
                db.delete("album_nested", "target_type=? AND target_id=?", arrayOf(NestedLibraryType.ALBUM.name, id.toString()))
                if (db.delete("album", "id=?", idArg) > 0) removed++
            }
            db.setTransactionSuccessful()
            AppLog.i("[Album] 解散组合：请求=${plan.albumIdsToDelete.size} 实际=$removed（只删关联，不动文件）")
        } finally {
            db.endTransaction()
        }
        return removed
    }

    // ---------------- 嵌套媒体库（2.3.0） ----------------

    suspend fun listNested(parentAlbumId: Long): List<NestedLibraryRef> = withContext(Dispatchers.IO) {
        val out = mutableListOf<NestedLibraryRef>()
        readableDatabase.rawQuery(
            "SELECT parent_album_id, target_type, target_id, target_name, added_at " +
                "FROM album_nested WHERE parent_album_id=? ORDER BY added_at DESC",
            arrayOf(parentAlbumId.toString())
        ).use { c ->
            while (c.moveToNext()) {
                val type = runCatching { NestedLibraryType.valueOf(c.getString(1)) }.getOrNull() ?: continue
                out += NestedLibraryRef(
                    parentAlbumId = c.getLong(0),
                    targetType = type,
                    targetId = c.getLong(2),
                    targetName = c.getString(3) ?: "",
                    addedAt = c.getLong(4)
                )
            }
        }
        out
    }

    suspend fun allNested(): List<NestedLibraryRef> = withContext(Dispatchers.IO) {
        allNestedSync(readableDatabase)
    }

    private fun allNestedSync(db: SQLiteDatabase): List<NestedLibraryRef> {
        val out = mutableListOf<NestedLibraryRef>()
        db.rawQuery(
            "SELECT parent_album_id, target_type, target_id, target_name, added_at " +
                "FROM album_nested ORDER BY added_at DESC",
            null
        ).use { c ->
            while (c.moveToNext()) {
                val type = runCatching { NestedLibraryType.valueOf(c.getString(1)) }.getOrNull() ?: continue
                out += NestedLibraryRef(
                    parentAlbumId = c.getLong(0),
                    targetType = type,
                    targetId = c.getLong(2),
                    targetName = c.getString(3) ?: "",
                    addedAt = c.getLong(4)
                )
            }
        }
        return out
    }

    suspend fun albumNestedEdges(): Pair<Map<Long, Set<Long>>, Map<Long, Set<Long>>> = withContext(Dispatchers.IO) {
        buildEdgeMaps(allNestedSync(readableDatabase))
    }

    private fun buildEdgeMaps(refs: List<NestedLibraryRef>): Pair<Map<Long, Set<Long>>, Map<Long, Set<Long>>> {
        val albumEdges = HashMap<Long, MutableSet<Long>>()
        val folderEdges = HashMap<Long, MutableSet<Long>>()
        for (ref in refs) {
            when (ref.targetType) {
                NestedLibraryType.ALBUM -> albumEdges.getOrPut(ref.parentAlbumId) { LinkedHashSet() }.add(ref.targetId)
                NestedLibraryType.FOLDER -> folderEdges.getOrPut(ref.parentAlbumId) { LinkedHashSet() }.add(ref.targetId)
            }
        }
        return albumEdges to folderEdges
    }

    /**
     * 将另一个「我的组合」嵌套进 [parentAlbumId]。
     * 事务内强制做防循环嵌套检测：若 [parentAlbumId] == [childAlbumId] 或 [parentAlbumId] 是 [childAlbumId] 的后代，拒绝写入并返回 false。
     */
    suspend fun addNestedAlbum(parentAlbumId: Long, childAlbumId: Long, childName: String): Boolean = withContext(Dispatchers.IO) {
        val db = writableDatabase
        db.beginTransaction()
        try {
            val (albumEdges, _) = buildEdgeMaps(allNestedSync(db))
            if (AlbumNestingGraph.wouldCreateCycle(parentAlbumId, childAlbumId, albumEdges)) {
                AppLog.w("[Album] 拦截循环嵌套：parent=$parentAlbumId child=$childAlbumId")
                return@withContext false
            }
            val values = ContentValues().apply {
                put("parent_album_id", parentAlbumId)
                put("target_type", NestedLibraryType.ALBUM.name)
                put("target_id", childAlbumId)
                put("target_name", childName)
                put("added_at", System.currentTimeMillis())
            }
            db.insertWithOnConflict("album_nested", null, values, SQLiteDatabase.CONFLICT_REPLACE)
            db.setTransactionSuccessful()
            AppLog.i("[Album] 嵌套组合：parent=$parentAlbumId <- childAlbum=$childAlbumId ($childName)")
            true
        } finally {
            db.endTransaction()
        }
    }

    /** 将一个「文件夹」嵌套进 [parentAlbumId] */
    suspend fun addNestedFolder(parentAlbumId: Long, bucketId: Long, folderName: String): Boolean = withContext(Dispatchers.IO) {
        val values = ContentValues().apply {
            put("parent_album_id", parentAlbumId)
            put("target_type", NestedLibraryType.FOLDER.name)
            put("target_id", bucketId)
            put("target_name", folderName)
            put("added_at", System.currentTimeMillis())
        }
        writableDatabase.insertWithOnConflict("album_nested", null, values, SQLiteDatabase.CONFLICT_REPLACE)
        AppLog.i("[Album] 嵌套文件夹：parent=$parentAlbumId <- folder=$bucketId ($folderName)")
        true
    }

    suspend fun removeNested(parentAlbumId: Long, targetType: NestedLibraryType, targetId: Long) = withContext(Dispatchers.IO) {
        writableDatabase.delete(
            "album_nested",
            "parent_album_id=? AND target_type=? AND target_id=?",
            arrayOf(parentAlbumId.toString(), targetType.name, targetId.toString())
        )
        AppLog.i("[Album] 移除嵌套：parent=$parentAlbumId type=$targetType target=$targetId")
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

/**
 * 纯 Kotlin 嵌套组合图算法（2.3.0，纯 JVM 可单测）：
 * 1. 防循环嵌套检测（自嵌套、直连互嵌、多级祖先成环）；
 * 2. 筛选合法的目标父组合（排除已选组合及其所有后代）；
 * 3. 安全递归收集可达组合与文件夹（带 visited 防御，即使异常数据也不会死循环）；
 * 4. 解散计划与分享上限判定。
 */
object AlbumNestingGraph {
    const val SHARE_MAX_LIMIT = 500

    data class ReachableLibraries(
        val albumIds: Set<Long>,
        val folderBucketIds: Set<Long>
    )

    data class DissolvePlan(
        val albumIdsToDelete: Set<Long>,
        val deletesMediaFiles: Boolean = false
    )

    /** 判断将 [childAlbumId] 嵌套到 [parentAlbumId] 下是否会产生环（含自嵌套） */
    fun wouldCreateCycle(
        parentAlbumId: Long,
        childAlbumId: Long,
        albumEdges: Map<Long, Set<Long>>
    ): Boolean {
        if (parentAlbumId == childAlbumId) return true
        val visited = HashSet<Long>()
        val queue = ArrayDeque<Long>()
        queue.add(childAlbumId)
        visited.add(childAlbumId)
        while (queue.isNotEmpty()) {
            val cur = queue.removeFirst()
            val children = albumEdges[cur].orEmpty()
            for (next in children) {
                if (next == parentAlbumId) return true
                if (visited.add(next)) {
                    queue.add(next)
                }
            }
        }
        return false
    }

    /** 选中的 [selectedAlbumIds] 可以合法嵌套进哪些目标父组合（绝不包含自身或任何会成环的后代） */
    fun eligibleParentAlbums(
        selectedAlbumIds: Set<Long>,
        allAlbumIds: Collection<Long>,
        albumEdges: Map<Long, Set<Long>>
    ): Set<Long> {
        val out = LinkedHashSet<Long>()
        for (candidate in allAlbumIds) {
            val safe = selectedAlbumIds.none { child ->
                wouldCreateCycle(candidate, child, albumEdges)
            }
            if (safe) out.add(candidate)
        }
        return out
    }

    /** 从若干根组合出发，安全递归收集全部可达组合（含根自身）与可达文件夹 bucketId */
    fun collectReachable(
        rootAlbumIds: Collection<Long>,
        albumEdges: Map<Long, Set<Long>>,
        folderEdges: Map<Long, Set<Long>>
    ): ReachableLibraries {
        val visitedAlbums = LinkedHashSet<Long>()
        val folders = LinkedHashSet<Long>()
        val queue = ArrayDeque<Long>()
        for (root in rootAlbumIds) {
            if (visitedAlbums.add(root)) queue.add(root)
        }
        while (queue.isNotEmpty()) {
            val cur = queue.removeFirst()
            folderEdges[cur]?.let { folders.addAll(it) }
            albumEdges[cur]?.forEach { child ->
                if (visitedAlbums.add(child)) queue.add(child)
            }
        }
        return ReachableLibraries(albumIds = visitedAlbums, folderBucketIds = folders)
    }

    /** 解散所选组合：仅解散组合自身及其关联行，绝不删除任何原媒体文件 */
    fun planDissolve(selectedAlbumIds: Collection<Long>): DissolvePlan =
        DissolvePlan(albumIdsToDelete = selectedAlbumIds.toCollection(LinkedHashSet()), deletesMediaFiles = false)

    /** 媒体库多选分享按钮显隐判定：媒体总数超过上限时不显示分享按钮 */
    fun canShowShareAction(totalMediaCount: Int, limit: Int = SHARE_MAX_LIMIT): Boolean =
        totalMediaCount <= limit

    /** 合并多个来源的媒体条目并按稳定 key 去重 */
    fun <T> mergeUniqueByKey(sources: Iterable<Iterable<T>>, keyOf: (T) -> String): List<T> {
        val seen = HashSet<String>()
        val out = ArrayList<T>()
        for (src in sources) {
            for (item in src) {
                if (seen.add(keyOf(item))) out.add(item)
            }
        }
        return out
    }
}
