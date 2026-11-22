package com.agallary.data

import androidx.paging.PagingSource
import androidx.paging.PagingState
import com.agallary.util.AppLog
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * 文件夹详情分页源：从本地时间流索引按 bucket_id 分页（LIMIT/OFFSET 走 idx_media_bucket_t）。
 *
 * 与 [IndexedTimelinePagingSource] 同样的过期规则：构造时记下索引写入版本，索引被改写过就返回 Invalid，
 * 由 Pager 按锚点重建（偏移错位会产生重复 key，LazyGrid 会崩）。不开 placeholder：
 * 页面把 itemSnapshotList 交给查看器，必须是连续的已加载列表。
 */
class IndexedFolderPagingSource(
    private val index: TimelineIndexStore,
    private val bucketId: Long,
    private val favorites: () -> Set<String>
) : PagingSource<Int, MediaItem>() {

    private val createdAt = index.version

    override suspend fun load(params: LoadParams<Int>): LoadResult<Int, MediaItem> = withContext(Dispatchers.IO) {
        if (index.version != createdAt) return@withContext LoadResult.Invalid()
        try {
            val key = params.key ?: 0
            val (offset, limit) = when (params) {
                is LoadParams.Prepend -> {
                    val start = (key - params.loadSize).coerceAtLeast(0)
                    start to (key - start)
                }
                else -> key.coerceAtLeast(0) to params.loadSize
            }
            val started = android.os.SystemClock.elapsedRealtime()
            val data = index.folderPage(bucketId, offset, limit, favorites())
            if (index.version != createdAt) return@withContext LoadResult.Invalid()
            if (AppLog.verbose) {
                AppLog.d(
                    "[Folder] index page bucket=$bucketId offset=$offset n=${data.size}/$limit " +
                        "took=${android.os.SystemClock.elapsedRealtime() - started}ms"
                )
            }
            LoadResult.Page(
                data = data,
                prevKey = if (offset > 0) offset else null,
                nextKey = if (data.size >= limit) offset + data.size else null
            )
        } catch (t: Throwable) {
            AppLog.e("[Folder] 索引分页失败：${t.message}")
            LoadResult.Error(t)
        }
    }

    override fun getRefreshKey(state: PagingState<Int, MediaItem>): Int? =
        state.anchorPosition?.let { (it - state.config.initialLoadSize / 2).coerceAtLeast(0) }
}
