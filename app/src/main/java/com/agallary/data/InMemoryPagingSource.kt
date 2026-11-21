package com.agallary.data

import androidx.paging.PagingSource
import androidx.paging.PagingState

/**
 * 内存分页：全盘扫描开启时，把 MediaStore + 本地索引合并成一份有序列表后按页切片。
 *
 * 为什么不用 MediaStore keyset：两份数据源（系统库 + 文件系统）没法在一条 SQL 里排序，
 * 只能先合并再分页。列表规模按 5 万条估算约 10MB，可接受；合并只在刷新时做一次。
 */
class InMemoryPagingSource(
    private val items: List<MediaItem>
) : PagingSource<Int, MediaItem>() {

    override suspend fun load(params: LoadParams<Int>): LoadResult<Int, MediaItem> {
        val start = (params.key ?: 0).coerceIn(0, items.size)
        val end = (start + params.loadSize).coerceAtMost(items.size)
        val slice = if (start < end) items.subList(start, end) else emptyList()
        return LoadResult.Page(
            data = slice,
            prevKey = if (start == 0) null else (start - params.loadSize).coerceAtLeast(0),
            nextKey = if (end < items.size) end else null
        )
    }

    override fun getRefreshKey(state: PagingState<Int, MediaItem>): Int? = 0
}
