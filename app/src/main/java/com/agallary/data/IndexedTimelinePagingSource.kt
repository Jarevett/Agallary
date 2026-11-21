package com.agallary.data

import android.os.SystemClock
import androidx.paging.PagingSource
import androidx.paging.PagingState
import com.agallary.util.AppLog
import com.agallary.util.Fmt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.time.LocalDate
import java.time.ZoneId

/**
 * 时间流分页源：直接读本地索引，按绝对位置（OFFSET）分页。
 *
 * · 每页都带 itemsBefore / itemsAfter：开 placeholder 后，LazyPagingItems.itemCount 在第一帧就等于全库条数，
 *   2021 年的位置一开始就"存在"，快速滚动条拖到底时由 jumping 直接加载那一段；
 * · getRefreshKey 取锚点附近：invalidate()（同步发现变化、隐藏/收藏）后停在原位，不再回到今天；
 * · 构造时记下索引的写入版本，之后索引被改写过就返回 Invalid，
 *   避免拿旧偏移去读新数据（偏移错一位 = 同一个 key 出现两次 = LazyGrid 崩溃）。
 */
class IndexedTimelinePagingSource(
    private val index: TimelineIndexStore,
    private val favorites: () -> Set<String>
) : PagingSource<Int, MediaItem>() {

    private val createdAt = index.version

    override val jumpingSupported: Boolean get() = true

    override suspend fun load(params: LoadParams<Int>): LoadResult<Int, MediaItem> = withContext(Dispatchers.IO) {
        if (index.version != createdAt) return@withContext LoadResult.Invalid()
        try {
            val started = SystemClock.elapsedRealtime()
            val total = index.count()
            val key = params.key ?: 0
            val (offset, limit) = when (params) {
                is LoadParams.Prepend -> {
                    val start = (key - params.loadSize).coerceAtLeast(0)
                    start to (key - start)
                }
                else -> key.coerceIn(0, total) to params.loadSize
            }
            val data = index.page(offset, limit, favorites())
            if (index.version != createdAt) return@withContext LoadResult.Invalid()
            val end = offset + data.size
            if (AppLog.verbose) {
                AppLog.d(
                    "[Index] page ${params.javaClass.simpleName} offset=$offset n=${data.size}/$limit total=$total " +
                        "took=${SystemClock.elapsedRealtime() - started}ms"
                )
            }
            LoadResult.Page(
                data = data,
                prevKey = if (offset > 0) offset else null,
                nextKey = if (end < total && data.isNotEmpty()) end else null,
                itemsBefore = offset,
                itemsAfter = (total - end).coerceAtLeast(0)
            )
        } catch (t: Throwable) {
            AppLog.e("[Index] 分页失败：${t.message}")
            LoadResult.Error(t)
        }
    }

    override fun getRefreshKey(state: PagingState<Int, MediaItem>): Int? =
        state.anchorPosition?.let { (it - state.config.initialLoadSize / 2).coerceAtLeast(0) }
}

/**
 * 时间流版面：由按天直方图算出，冷启动直接从索引读，不等 MediaStore。
 *
 * 网格条目（行）= 每天一个组头 + 当天的格子；第 k 个组头的条目下标 = k + 之前所有天的条数。
 * 条目下标 → 组头/格子(绝对位置) 用二分查找，O(log 天数)。
 */
@androidx.compose.runtime.Immutable
class TimelineLayout(
    /** 本地 epochDay，新 → 旧；0 表示未知日期 */
    val days: LongArray,
    val counts: IntArray,
    /** 构建时的索引版本，仅用于日志/比较 */
    val version: Long
) {
    /** 第 k 天第一个格子的绝对位置 */
    val startPos = IntArray(days.size)
    /** 第 k 天组头的条目下标 */
    val headerRow = IntArray(days.size)
    val total: Int
    val rowCount: Int

    init {
        var pos = 0
        for (k in days.indices) {
            startPos[k] = pos
            headerRow[k] = pos + k
            pos += counts[k]
        }
        total = pos
        rowCount = pos + days.size
    }

    val isEmpty: Boolean get() = total == 0

    /** 条目下标所在的天（组头或其后格子都算这天） */
    fun dayIndexOfRow(row: Int): Int {
        var lo = 0
        var hi = headerRow.size - 1
        var ans = 0
        while (lo <= hi) {
            val mid = (lo + hi) ushr 1
            if (headerRow[mid] <= row) { ans = mid; lo = mid + 1 } else hi = mid - 1
        }
        return ans
    }

    /** 条目下标 → 绝对位置；组头返回 -1 */
    fun positionOfRow(row: Int): Int {
        if (days.isEmpty()) return -1
        val k = dayIndexOfRow(row)
        val h = headerRow[k]
        return if (row == h) -1 else startPos[k] + (row - h - 1)
    }

    /** 绝对位置 → 条目下标（查看器返回时定位用） */
    fun rowOfPosition(position: Int): Int {
        if (days.isEmpty()) return 0
        var lo = 0
        var hi = startPos.size - 1
        var k = 0
        while (lo <= hi) {
            val mid = (lo + hi) ushr 1
            if (startPos[mid] <= position) { k = mid; lo = mid + 1 } else hi = mid - 1
        }
        return headerRow[k] + 1 + (position - startPos[k])
    }

    fun yearOfDay(k: Int): Int = if (days[k] == 0L) 0 else LocalDate.ofEpochDay(days[k]).year

    /** 年份分界：每年第一个组头在条目里的比例（快速滚动条刻度），冷启动就有 2021–2026 */
    fun yearMarks(): List<Pair<Float, Int>> {
        val out = ArrayList<Pair<Float, Int>>()
        val denom = (rowCount - 1).coerceAtLeast(1).toFloat()
        var last = Int.MIN_VALUE
        for (k in days.indices) {
            val y = yearOfDay(k)
            if (y != last) {
                last = y
                if (y > 0) out += (headerRow[k] / denom) to y
            }
        }
        return out
    }

    /** 快速滚动条气泡文字：年 + 月 */
    fun scrubLabel(row: Int): String {
        if (days.isEmpty()) return ""
        val d = days[dayIndexOfRow(row)]
        if (d == 0L) return "未知"
        val date = LocalDate.ofEpochDay(d)
        return "${date.year}年${date.monthValue}月"
    }

    companion object {
        /** 组头文字，与旧版 buildGridEntries 的 Fmt.day 完全一致 */
        fun dayLabel(day: Long): String {
            if (day == 0L) return "未知日期"
            val ms = LocalDate.ofEpochDay(day).atStartOfDay(ZoneId.systemDefault()).toInstant().toEpochMilli()
            return Fmt.day(ms)
        }

        fun from(index: TimelineIndexStore): TimelineLayout {
            val v = index.version
            val (days, counts) = index.dayHistogram()
            return TimelineLayout(days, counts, v)
        }
    }
}
