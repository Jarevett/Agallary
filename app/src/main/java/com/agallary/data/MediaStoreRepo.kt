package com.agallary.data

import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.MediaStore
import androidx.paging.PagingSource
import androidx.paging.PagingState
import com.agallary.util.AppLog
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * MediaStore 访问层。
 *
 * 设计要点（与需求文档 8.2 对应）：
 * 1. **keyset 分页**：游标是「上一页最后一条的 date_taken + _id」，不用 OFFSET。
 *    OFFSET 在万级库上是 O(n)，而且翻页途中增删会导致重复/漏项。
 * 2. **只查 files 表**：images / video / audio 是它的子集，混排图片+视频时
 *    查 files 一次就够，避免两个 Cursor 归并。
 * 3. **隐藏项在应用层过滤**：隐藏是「本地标记」，不进 MediaStore，
 *    因此无法写进 SQL，只能在取到一页后剔除（隐藏量很小，影响可忽略）。
 * 4. **列名用字符串常量**：部分列（is_favorite / is_trashed）API 30 才有，
 *    动态拼 projection，避免低版本查询直接抛 IllegalArgumentException。
 */
class MediaStoreRepo(
    private val context: Context,
    internal val albums: AlbumStore
) {

    companion object {
        const val PAGE_SIZE = 200
        private const val TAG = "MediaStore"

        /**
         * 图片+视频的判定。
         *
         * 除了标准的 media_type 1/3，还要捞 media_type=0 的「系统不认识」的图片：
         * JPEG XL 在 AOSP 里就是 media_type=0 + application/octet-stream，
         * 不特殊处理的话，用户在相册里永远看不到 .jxl —— 而这正是本应用的卖点之一。
         */
        internal const val EXTRA_IMAGE =
            "(media_type IN (1,3) OR (media_type = 0 AND (" +
                "_display_name LIKE '%.jxl' OR _display_name LIKE '%.svg' OR " +
                "_display_name LIKE '%.tif' OR _display_name LIKE '%.tiff')))"
    }

    private val resolver = context.contentResolver

    /** 当前隐藏的 Uri 集合，由 ViewModel 在隐藏/取消隐藏后刷新 */
    @Volatile
    var hiddenUris: Set<String> = emptySet()

    /** API 29 的本地收藏集合（30+ 直接用系统列） */
    @Volatile
    var localFavorites: Set<String> = emptySet()

    // ---------------- 对外：分页源 ----------------

    fun timelinePager(): PagingSource<String, MediaItem> =
        MediaPagingSource(this, QuerySpec.timeline())

    fun folderPager(bucketId: Long): PagingSource<String, MediaItem> =
        MediaPagingSource(this, QuerySpec.folder(bucketId))

    fun searchPager(filter: SearchFilter): PagingSource<String, MediaItem> =
        MediaPagingSource(this, QuerySpec.search(filter))

    fun audioPager(): PagingSource<String, MediaItem> =
        MediaPagingSource(this, QuerySpec.audio())

    /** 最近删除：需要 API 30（is_trashed） */
    fun trashPager(): PagingSource<String, MediaItem> =
        MediaPagingSource(this, QuerySpec.trash())

    /** 相簿：先从本地库拿 id 列表，再按 id 批量查 MediaStore */
    fun albumPager(albumId: Long): PagingSource<Int, MediaItem> =
        AlbumPagingSource(this, albumId)

    // ---------------- 文件夹聚合 ----------------

    suspend fun loadFolders(): List<FolderEntry> = withContext(Dispatchers.IO) {
        val started = System.currentTimeMillis()
        val map = LinkedHashMap<Long, MutableFolder>()
        val spec = QuerySpec.files()
        // 只取聚合需要的列：16 列全量投影在几万行时仅跨进程搬运就要几百毫秒
        val slim = arrayOf(
            "_id", "bucket_id", "bucket_display_name", "relative_path",
            "volume_name", "mime_type", "media_type"
        )
        newCursor(spec, null, 0, slim)?.use { c ->
            val idIdx = 0
            val bucketIdx = 1
            val nameIdx = 2
            val pathIdx = 3
            val volumeIdx = 4
            val mimeIdx = 5
            val typeIdx = 6
            val hidden = hiddenUris
            while (c.moveToNext()) {
                // 隐藏项不计数、也不能当封面（索引路径在 SQL 里 hidden=0 过滤，这里是首次安装时的兜底）
                if (hidden.isNotEmpty()) {
                    val vol = if (c.isNull(volumeIdx)) MediaStore.VOLUME_EXTERNAL_PRIMARY else c.getString(volumeIdx)
                    if (mediaUri(vol, c.getLong(idIdx)).toString() in hidden) continue
                }
                val bucketId = if (c.isNull(bucketIdx)) 0L else c.getLong(bucketIdx)
                val existing = map[bucketId]
                if (existing == null) {
                    val id = c.getLong(idIdx)
                    val volume = if (c.isNull(volumeIdx)) MediaStore.VOLUME_EXTERNAL_PRIMARY else c.getString(volumeIdx)
                    val mime = if (c.isNull(mimeIdx)) "" else c.getString(mimeIdx) ?: ""
                    val path = if (c.isNull(pathIdx)) "" else c.getString(pathIdx) ?: ""
                    val bucketName = if (c.isNull(nameIdx)) "" else c.getString(nameIdx) ?: ""
                    val type = if (c.isNull(typeIdx)) 0 else c.getInt(typeIdx)
                    // 封面只用于显示，不必构造完整的 MediaItem（名字/尺寸都不参与渲染）
                    val cover = MediaItem(
                        uri = mediaUri(volume, id),
                        id = id,
                        volume = volume,
                        name = bucketName,
                        mime = mime,
                        kind = kindOf(type, bucketName) ?: MediaKind.IMAGE,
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
                        path = ""
                    )
                    map[bucketId] = MutableFolder(
                        bucketId = bucketId,
                        name = bucketName.ifBlank { path.ifBlank { "未命名" } },
                        path = path,
                        count = 1,
                        cover = cover
                    )
                } else {
                    existing.count++
                }
            }
        }
        val list = map.values.map { FolderEntry(it.bucketId, it.name, it.path, it.count, it.cover) }
            .sortedByDescending { it.count }
        AppLog.i("[$TAG] 文件夹聚合：${list.size} 个，耗时 ${System.currentTimeMillis() - started}ms")
        list
    }

    private class MutableFolder(
        val bucketId: Long,
        val name: String,
        val path: String,
        var count: Int,
        val cover: MediaItem?
    )

    // ---------------- 单条 / 批量读取 ----------------

    /** 按 (volume, id) 批量读取，保持传入顺序。相簿详情用。 */
    suspend fun itemsByRefs(refs: List<Pair<String, Long>>): List<MediaItem> = withContext(Dispatchers.IO) {
        if (refs.isEmpty()) return@withContext emptyList()
        val byVolume = refs.groupBy({ it.first }, { it.second })
        val result = HashMap<String, MediaItem>()
        // 不用 MediaStore.Files.getContentUri(volume)：部分 ROM 的 MediaProvider
        // 对卷级 Uri 会抛 "Volume file not found"。统一查 external 集合，
        // 再用 volume_name 过滤 —— ID 在不同卷之间可能重复，必须带这个条件。
        val base = MediaStore.Files.getContentUri(MediaStore.VOLUME_EXTERNAL)
        byVolume.forEach { (volume, ids) ->
            ids.chunked(200).forEach { chunk ->
                val placeholders = chunk.joinToString(",") { "?" }
                val selection = "_id IN ($placeholders) AND volume_name = ?"
                val args = chunk.map { it.toString() } + volume.ifBlank { MediaStore.VOLUME_EXTERNAL_PRIMARY }
                runCatching {
                    resolver.query(base, projection(), selection, args.toTypedArray(), null)
                        ?.use { c ->
                            val cols = CursorCols(c)
                            while (c.moveToNext()) {
                                mapRow(c, cols)?.let { result[it.key] = it }
                            }
                        }
                }.onFailure { AppLog.e("[$TAG] 批量查询失败 volume=$volume：${it.message}") }
            }
        }
        refs.mapNotNull { (volume, id) -> result["$volume:$id"] }
    }

    /** 快速计数：合并前先判断规模，避免为了"决定合不合并"先全量读一遍 */
    suspend fun count(spec: QuerySpec = QuerySpec.files()): Int = withContext(Dispatchers.IO) {
        runCatching {
            // 只取 _id 一列，Cursor.count 即可拿到行数；比走 16 列投影快得多
            resolver.query(
                MediaStore.Files.getContentUri(MediaStore.VOLUME_EXTERNAL),
                arrayOf("_id"),
                spec.selection,
                spec.args.toTypedArray(),
                null
            )?.use { it.count } ?: 0
        }.onFailure { AppLog.w("[$TAG] 计数失败：${it.message}") }.getOrDefault(0)
    }

    // ---------------- 时间流索引同步用（MediaSync） ----------------

    /** 时间流可见行的判定，与 QuerySpec.timeline() 的 SQL 等价，增量查询拿到的行在应用层复核 */
    internal fun isTimelineRow(mediaType: Int, name: String): Boolean =
        mediaType == 1 || mediaType == 3 || (mediaType == 0 && kindOf(0, name) == MediaKind.IMAGE)

    /**
     * 流式读取某个卷的全部时间流可见行（全量重建用），不在内存里攒几万条列表。
     * 不排序：排序交给本地索引，省掉 MediaProvider 对表达式排序的全表扫描。
     * @return 读到的行数；查询失败返回 -1（调用方据此放弃本次重建，保留旧索引）
     */
    internal fun streamTimeline(volume: String, onRow: (MediaItem) -> Unit): Int {
        val spec = QuerySpec.timeline()
        val selection = "(${spec.selection}) AND volume_name = ?"
        var n = 0
        val c = queryFiles(projection(), selection, arrayOf(volume), includeTrashedPending = false) ?: return -1
        c.use {
            val cols = CursorCols(it)
            while (it.moveToNext()) {
                mapRow(it, cols)?.let { item -> onRow(item); n++ }
            }
        }
        return n
    }

    /**
     * 增量：generation_modified > since 的所有行（含回收站、待定项），
     * 回调里给出"现在是否仍应出现在时间流里"，不出现的由调用方从索引删掉。
     */
    internal fun streamChangedSince(volume: String, since: Long, onRow: (MediaItem, Boolean) -> Unit): Int {
        if (Build.VERSION.SDK_INT < 30) return -1
        val proj = projection() + arrayOf("is_trashed", "is_pending")
        var n = 0
        val c = queryFiles(
            proj, "generation_modified > CAST(? AS INTEGER) AND volume_name = ?",
            arrayOf(since.toString(), volume), includeTrashedPending = true
        ) ?: return -1
        c.use {
            val cols = CursorCols(it)
            val trashedIdx = it.getColumnIndex("is_trashed")
            val pendingIdx = it.getColumnIndex("is_pending")
            while (it.moveToNext()) {
                val id = cols.long(it, cols.id, -1L)
                if (id < 0) continue
                val type = cols.int(it, cols.mediaType, 0)
                val name = cols.str(it, cols.name, "")
                val trashed = cols.int(it, trashedIdx, 0) != 0
                val pending = cols.int(it, pendingIdx, 0) != 0
                val item = mapRow(it, cols)
                val visible = item != null && !trashed && !pending && isTimelineRow(type, name)
                // 不可见的行也要回调（只用到卷+id），索引里有就删
                onRow(item ?: placeholderItem(volume, id), visible)
                n++
            }
        }
        return n
    }

    /** 某卷当前时间流可见行的全部 _id（只取一列，几万行几十毫秒）；失败返回 null */
    internal fun liveTimelineIds(volume: String): LongArray? {
        val spec = QuerySpec.timeline()
        val c = queryFiles(arrayOf("_id"), "(${spec.selection}) AND volume_name = ?", arrayOf(volume), false)
            ?: return null
        return c.use {
            val out = LongArray(it.count)
            var i = 0
            while (it.moveToNext()) out[i++] = it.getLong(0)
            out
        }
    }

    /**
     * API 29 没有 generation：用 (行数, MAX(_id), MAX(date_modified)) 做签名，
     * 一次只取两列的游标算出来。签名变了就后台全量重建。
     */
    internal fun signature(volume: String): String? {
        val spec = QuerySpec.timeline()
        val c = queryFiles(arrayOf("_id", "date_modified"), "(${spec.selection}) AND volume_name = ?", arrayOf(volume), false)
            ?: return null
        return c.use {
            var maxId = 0L
            var maxMod = 0L
            while (it.moveToNext()) {
                maxId = maxOf(maxId, it.getLong(0))
                if (!it.isNull(1)) maxMod = maxOf(maxMod, it.getLong(1))
            }
            "${it.count}:$maxId:$maxMod"
        }
    }

    /** 按 id 批量取完整行（对账时补回索引里缺的行） */
    internal fun itemsByIds(volume: String, ids: List<Long>, onRow: (MediaItem) -> Unit) {
        ids.chunked(400).forEach { chunk ->
            val sel = "_id IN (${chunk.joinToString(",")}) AND volume_name = ?"
            queryFiles(projection(), sel, arrayOf(volume), false)?.use { c ->
                val cols = CursorCols(c)
                while (c.moveToNext()) mapRow(c, cols)?.let(onRow)
            }
        }
    }

    private fun queryFiles(
        projection: Array<String>,
        selection: String,
        args: Array<String>,
        includeTrashedPending: Boolean
    ): Cursor? {
        val uri = MediaStore.Files.getContentUri(MediaStore.VOLUME_EXTERNAL)
        return runCatching {
            if (Build.VERSION.SDK_INT >= 30) {
                val bundle = Bundle().apply {
                    putString(android.content.ContentResolver.QUERY_ARG_SQL_SELECTION, selection)
                    putStringArray(android.content.ContentResolver.QUERY_ARG_SQL_SELECTION_ARGS, args)
                    if (includeTrashedPending) {
                        putInt(MediaStore.QUERY_ARG_MATCH_TRASHED, MediaStore.MATCH_INCLUDE)
                        putInt(MediaStore.QUERY_ARG_MATCH_PENDING, MediaStore.MATCH_INCLUDE)
                    }
                }
                resolver.query(uri, projection, bundle, null)
            } else {
                resolver.query(uri, projection, selection, args, null)
            }
        }.onFailure { AppLog.e("[$TAG] 索引同步查询失败：${it.message}") }.getOrNull()
    }

    private fun placeholderItem(volume: String, id: Long) = MediaItem(
        uri = mediaUri(volume, id), id = id, volume = volume, name = "", mime = "",
        kind = MediaKind.IMAGE, dateTaken = 0, dateAdded = 0, durationMs = 0, sizeBytes = 0,
        width = 0, height = 0, bucketId = 0, bucketName = "", relativePath = "", isFavorite = false
    )

    /** 全量读取（仅全盘扫描开启时用）：返回图片+视频+音频的完整元数据 */
    suspend fun allItems(): List<MediaItem> = withContext(Dispatchers.IO) {
        val out = ArrayList<MediaItem>(8192)
        newCursor(QuerySpec.all(), null, 0)?.use { c ->
            val cols = CursorCols(c)
            while (c.moveToNext()) {
                mapRow(c, cols)?.let { out += it }
            }
        }
        AppLog.i("[$TAG] 全量读取 ${out.size} 条（全盘扫描合并用）")
        out
    }

    /** 把 content Uri 字符串还原成 (volume, id)，隐藏列表用 */
    fun refsFromUris(uris: Iterable<String>): List<Pair<String, Long>> = uris.mapNotNull { s ->
        runCatching {
            val segments = Uri.parse(s).pathSegments
            // content://media/external_primary/file/123 → "media" 是 authority，
            // pathSegments 只有 [external_primary, file, 123]，卷名在 0 位。
            val volume = segments.getOrNull(0) ?: MediaStore.VOLUME_EXTERNAL_PRIMARY
            val id = segments.lastOrNull()?.toLongOrNull() ?: return@mapNotNull null
            volume to id
        }.onFailure { AppLog.w("[$TAG] Uri 解析失败：$s ${it.message}") }.getOrNull()
    }

    /**
     * 单条读取。
     *
     * 不能拿 images/video 集合的 Uri 去套 Files 表的投影（没有 media_type 列，会崩），
     * 统一按 id 到 Files 集合里查，并用 volume_name 限定卷。
     */
    suspend fun itemOf(uri: Uri): MediaItem? = withContext(Dispatchers.IO) {
        // 只认 MediaStore 自己的 Uri：别的 provider 的 content://x/external/123 末段也是数字，
        // 以前会被当成 MediaStore _id=123，显示（还能删除）一张毫不相干的照片
        if (uri.authority != MediaStore.AUTHORITY) return@withContext null
        val id = runCatching { android.content.ContentUris.parseId(uri) }.getOrNull()
            ?: return@withContext null
        val volume = uri.pathSegments.firstOrNull()
            ?.takeIf { it != "external" && it != "file" }
            ?: MediaStore.VOLUME_EXTERNAL_PRIMARY
        runCatching {
            resolver.query(
                MediaStore.Files.getContentUri(MediaStore.VOLUME_EXTERNAL),
                projection(),
                "_id=? AND volume_name=?",
                arrayOf(id.toString(), volume),
                null
            )?.use { c ->
                if (c.moveToFirst()) mapRow(c, CursorCols(c)) else null
            }
        }.onFailure { AppLog.w("[$TAG] 单条读取失败：${it.message}") }.getOrNull()
    }

    // ---------------- 写操作 ----------------

    /**
     * 收藏：API 30+ 写系统 is_favorite（与系统相册互通）；
     * API 29 没有这一列，写本地表兜底。
     */
    /**
     * @return 是否真的写进去了。API 30+ 上别的应用的媒体 MediaProvider 会静默忽略这次 update（返回 0 行），
     *   这时调用方要改走 MediaStore.createFavoriteRequest（系统确认框）。
     */
    suspend fun setFavorite(item: MediaItem, favorite: Boolean): Boolean = withContext(Dispatchers.IO) {
        val ok = if (Build.VERSION.SDK_INT >= 30) {
            if (item.uri.authority != MediaStore.AUTHORITY) return@withContext false
            val values = ContentValues().apply { put("is_favorite", if (favorite) 1 else 0) }
            resolver.update(item.uri, values, null, null) > 0
        } else {
            albums.setLocalFavorite(item.uri, favorite)
            localFavorites = albums.localFavorites()
            true
        }
        AppLog.i("[$TAG] 收藏：${item.name} -> $favorite 写入=$ok")
        ok
    }

    /** 彻底删除（仅 API 29 使用；30+ 必须走系统确认弹窗） */
    suspend fun deletePermanently(items: List<MediaItem>): Int = withContext(Dispatchers.IO) {
        var ok = 0
        items.forEach { item ->
            runCatching { resolver.delete(item.uri, null, null) }
                .onSuccess { if (it > 0) ok++ }
                .onFailure { AppLog.e("[$TAG] 删除失败：${item.name} ${it.message}") }
        }
        AppLog.i("[$TAG] 删除：请求 ${items.size}，成功 $ok")
        ok
    }

    /** 恢复 / 移入回收站（API 30+，由 UI 侧发起 IntentSender） */
    fun trashUris(items: List<MediaItem>): List<Uri> = items.map { it.uri }

    // ---------------- 查询核心 ----------------

    data class QuerySpec(
        val selection: String,
        val args: List<String>,
        /**
         * 排序/游标表达式。必须与 [MediaItem.timelineTime] 完全一致（datetaken > 0 才用，否则退回
         * date_added 毫秒）：之前用 COALESCE，datetaken=0 或负数的行 SQL 排序值与写进游标的值不同，
         * 下一页会漏行或重复行（重复行 = LazyGrid key 重复 = 崩溃）。
         */
        val sortColumn: String = TIMELINE_SORT,
        val ascending: Boolean = false,
        val countOnly: Boolean = false,
        /** 映射后再按类型过滤一次，兜住系统 media_type 判错的文件 */
        val onlyKind: MediaKind? = null,
        /**
         * 回收站匹配模式。MediaProvider 默认把「已删除」的条目整个隐藏，
         * 只在 selection 里写 is_trashed != 0 是查不到的，
         * 必须通过 QUERY_ARG_MATCH_TRASHED 明确要求。
         */
        val trashMode: Int = MediaStore.MATCH_EXCLUDE
    ) {
        val sortOrder: String
            get() = "$sortColumn ${if (ascending) "ASC" else "DESC"}, _id ${if (ascending) "ASC" else "DESC"}"

        companion object {
            const val TIMELINE_SORT = "(CASE WHEN datetaken > 0 THEN datetaken ELSE date_added*1000 END)"

            private fun visibilityClauses(): MutableList<String> {
                val list = mutableListOf("is_pending = 0")
                if (Build.VERSION.SDK_INT >= 30) list += "is_trashed = 0"
                return list
            }

            fun timeline(): QuerySpec {
                val c = visibilityClauses()
                c += EXTRA_IMAGE
                return QuerySpec(c.joinToString(" AND "), emptyList())
            }

            fun files(): QuerySpec {
                val c = visibilityClauses()
                c += EXTRA_IMAGE
                return QuerySpec(c.joinToString(" AND "), emptyList())
            }

            fun folder(bucketId: Long): QuerySpec {
                val c = visibilityClauses()
                c += EXTRA_IMAGE
                c += "bucket_id = ?"
                return QuerySpec(c.joinToString(" AND "), listOf(bucketId.toString()))
            }

            fun all(): QuerySpec {
                val c = visibilityClauses()
                c += "media_type IN (1,2,3)"
                return QuerySpec(c.joinToString(" AND "), emptyList())
            }

            fun audio(): QuerySpec {
                val c = visibilityClauses()
                c += "media_type = 2"
                return QuerySpec(c.joinToString(" AND "), emptyList(), onlyKind = MediaKind.AUDIO)
            }

            fun trash(): QuerySpec {
                val c = mutableListOf("is_pending = 0")
                if (Build.VERSION.SDK_INT >= 30) c += "is_trashed != 0"
                else c += "0"
                return QuerySpec(
                    c.joinToString(" AND "),
                    emptyList(),
                    onlyKind = null,
                    trashMode = if (Build.VERSION.SDK_INT >= 30) MediaStore.MATCH_ONLY else MediaStore.MATCH_EXCLUDE
                )
            }

            fun search(filter: SearchFilter): QuerySpec {
                val c = visibilityClauses()
                val args = mutableListOf<String>()
                when (filter.kind) {
                    MediaKind.IMAGE -> c += "media_type = 1"
                    MediaKind.VIDEO -> c += "media_type = 3"
                    MediaKind.AUDIO -> c += "media_type = 2"
                    null -> c += "(" + EXTRA_IMAGE + ")"
                }
                if (filter.query.isNotBlank()) {
                    // 不做转义：LIKE 的 % _ 会被当通配符，宁可多匹配几条，
                    // 也不要在没有 ESCAPE 子句的情况下把 _ 转义成永远匹配不到的串。
                    c += "_display_name LIKE ?"
                    args += "%" + filter.query + "%"
                }
                // 列名是 datetaken（没有下划线）；写成 date_taken 会让带日期的搜索直接查询失败
                filter.fromDate?.let { c += "$TIMELINE_SORT >= CAST(? AS INTEGER)"; args += it.toString() }
                filter.toDate?.let { c += "$TIMELINE_SORT <= CAST(? AS INTEGER)"; args += it.toString() }
                return QuerySpec(c.joinToString(" AND "), args)
            }
        }
    }

    private fun projection(): Array<String> {
        val cols = mutableListOf(
            "_id", "_display_name", "mime_type", "datetaken", "date_added",
            "duration", "_size", "width", "height", "bucket_id", "bucket_display_name",
            "relative_path", "volume_name", "media_type", "_data", "date_modified"
        )
        if (Build.VERSION.SDK_INT >= 30) {
            cols += "is_favorite"
            cols += "generation_modified"
        }
        return cols.toTypedArray()
    }

    /** 一页的结果：双向游标，Paging 可以往前也可以往后翻 */
    internal data class PageData(
        val items: List<MediaItem>,
        val prevKey: String?,
        val nextKey: String?,
        val rawCount: Int
    )

    /**
     * 取一页，支持双向。
     *
     * 之前只返回 nextKey、prevKey 恒为 null：往回滚到顶时，已经被 Paging 回收的页
     * 没有任何办法重新取回来 —— 表现就是"滑到底再回到顶部，最上面两年的照片没了，
     * 2023 年的跑到最前面，必须重启 App"。现在往前翻会以"最新一条"为锚点向上查。
     *
     * key 格式：`d:时间:id`（向下/更旧） / `a:时间:id`（向上/更新）
     */
    internal fun page(spec: QuerySpec, limit: Int, key: String?): PageData {
        val prepend = key?.startsWith("a:") == true
        val (date, id) = parseKey(key)
        val raw = ArrayList<MediaItem>(limit)
        newCursor(spec, date to id, limit, projection(), forceAscending = prepend)?.use { c ->
            val cols = CursorCols(c)
            while (c.moveToNext()) {
                mapRow(c, cols)?.let { raw += it }
                if (raw.size >= limit) break
            }
        }
        // 向上查是按 ASC 取的，翻转回"新 → 旧"的顺序
        if (prepend) raw.reverse()
        val typed = if (spec.onlyKind == null) raw else raw.filter { it.kind == spec.onlyKind }
        val visible = typed.filterNot { it.uri.toString() in hiddenUris }
        val hasMore = raw.size >= limit
        val newest = raw.firstOrNull()
        val oldest = raw.lastOrNull()
        val nextKey = if (oldest != null && hasMore) "d:${oldest.timelineTime}:${oldest.id}" else null
        val prevKey = when {
            key == null -> null
            !hasMore -> null
            newest != null -> "a:${newest.timelineTime}:${newest.id}"
            else -> null
        }
        return PageData(visible, prevKey, nextKey, raw.size)
    }

    private fun parseKey(key: String?): Pair<Long, Long> {
        if (key.isNullOrBlank()) return 0L to 0L
        val body = key.substringAfter(':', key)
        val parts = body.split(":")
        return (parts.getOrNull(0)?.toLongOrNull() ?: 0L) to (parts.getOrNull(1)?.toLongOrNull() ?: 0L)
    }

    private fun newCursor(
        spec: QuerySpec,
        cursorKey: Pair<Long, Long>?,
        limit: Int,
        projection: Array<String> = projection(),
        forceAscending: Boolean = false
    ): Cursor? {
        var selection = spec.selection
        val args = spec.args.toMutableList()
        if (cursorKey != null && (cursorKey.first != 0L || cursorKey.second != 0L)) {
            val op = if (forceAscending || spec.ascending) ">" else "<"
            // 必须 CAST：游标参数只能是 String，而 COALESCE(...) 表达式没有类型亲和力，
            // SQLite 里"数字 < 文本"恒为真，不加 CAST 会导致每一页都返回同一批数据。
            selection = "($selection) AND (${spec.sortColumn} $op CAST(? AS INTEGER) " +
                "OR (${spec.sortColumn} = CAST(? AS INTEGER) AND _id $op CAST(? AS INTEGER)))"
            args += cursorKey.first.toString()
            args += cursorKey.first.toString()
            args += cursorKey.second.toString()
        }
        val uri = MediaStore.Files.getContentUri(MediaStore.VOLUME_EXTERNAL)

        val result = if (Build.VERSION.SDK_INT >= 30) {
            val bundle = Bundle().apply {
                putString(android.content.ContentResolver.QUERY_ARG_SQL_SELECTION, selection)
                putStringArray(android.content.ContentResolver.QUERY_ARG_SQL_SELECTION_ARGS, args.toTypedArray())
                putString(
                    android.content.ContentResolver.QUERY_ARG_SQL_SORT_ORDER,
                    if (forceAscending) "${spec.sortColumn} ASC, _id ASC" else spec.sortOrder
                )
                if (Build.VERSION.SDK_INT >= 30) {
                    putInt(MediaStore.QUERY_ARG_MATCH_TRASHED, spec.trashMode)
                }
                // limit=0 表示「不分页」（文件夹聚合要全量），不能传 0，否则一行都不返回
                if (limit > 0) putInt(android.content.ContentResolver.QUERY_ARG_LIMIT, limit)
            }
            resolver.query(uri, projection, bundle, null)
        } else {
            resolver.query(uri, projection, selection, args.toTypedArray(), spec.sortOrder)
        }
        if (result == null) AppLog.e("[$TAG] 查询返回 null：$selection")
        return result
    }

    private fun mapRow(c: Cursor, cols: CursorCols): MediaItem? {
        val type = cols.int(c, cols.mediaType, 0)
        val id = cols.long(c, cols.id, -1L)
        if (id < 0) return null
        val volume = cols.str(c, cols.volume, MediaStore.VOLUME_EXTERNAL_PRIMARY)
        val mime = cols.str(c, cols.mime, "")
        val name = cols.str(c, cols.name, "未命名")
        val kind = kindOf(type, name) ?: return null
        val dateTaken = cols.long(c, cols.dateTaken, 0L)
        val dateAddedSec = cols.long(c, cols.dateAdded, 0L)
        val favSystem = if (Build.VERSION.SDK_INT >= 30) cols.int(c, cols.isFavorite, 0) == 1 else false
        val uri = mediaUri(volume, id)
        return MediaItem(
            uri = uri,
            id = id,
            volume = volume,
            name = name,
            mime = mime,
            kind = kind,
            dateTaken = dateTaken,
            dateAdded = dateAddedSec * 1000,
            durationMs = cols.long(c, cols.duration, 0L),
            sizeBytes = cols.long(c, cols.size, 0L),
            width = cols.int(c, cols.width, 0),
            height = cols.int(c, cols.height, 0),
            bucketId = cols.long(c, cols.bucketId, 0L),
            bucketName = cols.str(c, cols.bucketName, ""),
            relativePath = cols.str(c, cols.relativePath, ""),
            isFavorite = favSystem || uri.toString() in localFavorites,
            path = cols.str(c, cols.path, ""),
            mediaType = type,
            dateModified = cols.long(c, cols.dateModified, 0L),
            generationModified = cols.long(c, cols.generationModified, 0L)
        )
    }
}

/**
 * Cursor 列索引缓存。
 *
 * 之前每行每列都调 getColumnIndex（一次字符串查找），5 万行 × 15 列 = 75 万次，
 * 在真机上能吃掉好几秒 —— 这是"大库一直转圈"的主要原因之一。
 * 现在每个 Cursor 只查一次列索引。
 */
private class CursorCols(c: Cursor) {
    val id = c.getColumnIndex("_id")
    val name = c.getColumnIndex("_display_name")
    val mime = c.getColumnIndex("mime_type")
    val dateTaken = c.getColumnIndex("datetaken")
    val dateAdded = c.getColumnIndex("date_added")
    val duration = c.getColumnIndex("duration")
    val size = c.getColumnIndex("_size")
    val width = c.getColumnIndex("width")
    val height = c.getColumnIndex("height")
    val bucketId = c.getColumnIndex("bucket_id")
    val bucketName = c.getColumnIndex("bucket_display_name")
    val relativePath = c.getColumnIndex("relative_path")
    val volume = c.getColumnIndex("volume_name")
    val mediaType = c.getColumnIndex("media_type")
    val isFavorite = c.getColumnIndex("is_favorite")
    val path = c.getColumnIndex("_data")
    val dateModified = c.getColumnIndex("date_modified")
    val generationModified = c.getColumnIndex("generation_modified")

    fun str(c: Cursor, i: Int, def: String): String =
        if (i >= 0 && !c.isNull(i)) c.getString(i) ?: def else def

    fun long(c: Cursor, i: Int, def: Long): Long =
        if (i >= 0 && !c.isNull(i)) c.getLong(i) else def

    fun int(c: Cursor, i: Int, def: Int): Int =
        if (i >= 0 && !c.isNull(i)) c.getInt(i) else def
}

// ---------------- Cursor 取值小工具（列可能不存在） ----------------

/**
 * 媒体类型判定。
 *
 * 不完全信 media_type：实测 VVC 的 .mp4 会被系统扫成 media_type=2 + audio/mp4，
 * 只按 media_type 分类会让视频跑进音频列表。这里用扩展名兜底纠正。
 */
internal fun kindOf(mediaType: Int, name: String): MediaKind? {
    val lower = name.lowercase()
    return when {
        mediaType == 1 -> MediaKind.IMAGE
        mediaType == 3 -> MediaKind.VIDEO
        mediaType == 2 -> if (
            lower.endsWith(".mp4") || lower.endsWith(".mkv") || lower.endsWith(".mov") ||
            lower.endsWith(".avi") || lower.endsWith(".ts") || lower.endsWith(".webm")
        ) MediaKind.VIDEO else MediaKind.AUDIO
        else -> if (
            lower.endsWith(".jxl") || lower.endsWith(".svg") || lower.endsWith(".tif") ||
            lower.endsWith(".tiff")
        ) MediaKind.IMAGE else null
    }
}


private fun Cursor.index(name: String): Int = getColumnIndex(name)

private fun Cursor.getStringOr(name: String, def: String): String {
    val i = index(name)
    return if (i >= 0 && !isNull(i)) getString(i) ?: def else def
}

private fun Cursor.getLongOr(name: String, def: Long): Long {
    val i = index(name)
    return if (i >= 0 && !isNull(i)) getLong(i) else def
}

private fun Cursor.getIntOr(name: String, def: Int): Int {
    val i = index(name)
    return if (i >= 0 && !isNull(i)) getInt(i) else def
}

// ---------------- PagingSource ----------------

/**
 * 通用 keyset 分页源。key 是 "dateTaken:id" 游标字符串。
 * 不支持向前翻页（prevKey 恒为 null）：相册浏览是从新到旧的单向流，
 * 已经加载过的页 Paging 会留在内存里，往回滚不会重新请求。
 */
private class MediaPagingSource(
    private val repo: MediaStoreRepo,
    private val spec: MediaStoreRepo.QuerySpec
) : PagingSource<String, MediaItem>() {

    override suspend fun load(params: LoadParams<String>): LoadResult<String, MediaItem> =
        withContext(Dispatchers.IO) {
            try {
                val started = android.os.SystemClock.elapsedRealtime()
                val data = repo.page(spec, params.loadSize, params.key)
                if (AppLog.verbose) {
                    AppLog.d(
                        "[MediaStore] page loaded: ${data.items.size}/${data.rawCount}" +
                            ", took=${android.os.SystemClock.elapsedRealtime() - started}ms" +
                            ", key=${params.key ?: "first"}, prev=${data.prevKey ?: "top"}, next=${data.nextKey ?: "end"}"
                    )
                }
                LoadResult.Page(data = data.items, prevKey = data.prevKey, nextKey = data.nextKey)
            } catch (t: Throwable) {
                AppLog.e("[MediaStore] 分页失败：${t.message}")
                LoadResult.Error(t)
            }
        }

    override fun getRefreshKey(state: PagingState<String, MediaItem>): String? = null
}

/**
 * 相簿分页：本地库拿 id 列表，再按段批量查 MediaStore。
 * id 列表每个分页源只读一次（以前每一页都整本相簿读一遍再切片，大相簿 O(n²)）；
 * 分页源本身在 tick/失效时整个重建，所以同一代内的快照是一致的。隐藏项在 SQL 里就排除了（偏移量才准）。
 */
private class AlbumPagingSource(
    private val repo: MediaStoreRepo,
    private val albumId: Long
) : PagingSource<Int, MediaItem>() {

    private var refsCache: List<Pair<String, Long>>? = null

    override suspend fun load(params: LoadParams<Int>): LoadResult<Int, MediaItem> =
        withContext(Dispatchers.IO) {
            try {
                val offset = params.key ?: 0
                val refs = refsCache ?: repo.albums.albumRefs(albumId).also { refsCache = it }
                val slice = refs.drop(offset).take(params.loadSize)
                val items = repo.itemsByRefs(slice)
                if (AppLog.verbose) AppLog.d("[Album] 详情分页：albumId=$albumId offset=$offset 取 ${items.size}/${slice.size}")
                LoadResult.Page(
                    data = items,
                    prevKey = if (offset == 0) null else (offset - params.loadSize).coerceAtLeast(0),
                    nextKey = if (offset + slice.size < refs.size) offset + slice.size else null
                )
            } catch (t: Throwable) {
                AppLog.e("[Album] 详情分页失败：${t.message}")
                LoadResult.Error(t)
            }
        }

    override fun getRefreshKey(state: PagingState<Int, MediaItem>): Int? = 0
}
