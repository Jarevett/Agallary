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
import java.util.concurrent.ConcurrentHashMap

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
    private val filter: TimelineFilter = TimelineFilter.ALL,
    private val favorites: () -> Set<String>
) : PagingSource<Int, MediaItem>() {

    private val createdAt = index.version
    private val nextCursors = ConcurrentHashMap<Int, Pair<Long, Long>>()

    override val jumpingSupported: Boolean get() = true

    override suspend fun load(params: LoadParams<Int>): LoadResult<Int, MediaItem> = withContext(Dispatchers.IO) {
        if (index.version != createdAt) return@withContext LoadResult.Invalid()
        try {
            val started = SystemClock.elapsedRealtime()
            val total = index.count(filter)
            val key = params.key ?: 0
            val (offset, limit) = when (params) {
                is LoadParams.Prepend -> {
                    val start = (key - params.loadSize).coerceAtLeast(0)
                    start to (key - start)
                }
                else -> key.coerceIn(0, total) to params.loadSize
            }
            val cursor = if (params is LoadParams.Append) nextCursors[offset] else null
            val data = if (cursor != null) {
                index.pageAfter(cursor.first, cursor.second, limit, favorites(), filter)
            } else {
                index.page(offset, limit, favorites(), filter)
            }
            if (index.version != createdAt) return@withContext LoadResult.Invalid()
            val end = offset + data.size
            if (data.isNotEmpty()) {
                val last = data.last()
                val prev = data.getOrNull(data.lastIndex - 1)
                if (prev == null || prev.timelineTime != last.timelineTime || prev.id != last.id) {
                    nextCursors[end] = last.timelineTime to last.id
                }
            }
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
    /** 本地 epochDay，新 → 旧；0 表示未知日期；按月分组时存当月 1 日的 epochDay */
    val days: LongArray,
    val counts: IntArray,
    /** 构建时的索引版本，仅用于日志/比较 */
    val version: Long,
    /** 9–12 列自动按月分组（R4-3） */
    val groupByMonth: Boolean = false
) {
    /** 第 k 组第一个格子的绝对位置 */
    val startPos = IntArray(days.size)
    /** 第 k 组组头的条目下标 */
    val headerRow = IntArray(days.size)
    val total: Int
    val rowCount: Int
    @Volatile
    private var monthlyCache: TimelineLayout? = null
    private val packedCache = ConcurrentHashMap<Int, PackedTimelineLayout>()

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

    /** 条目下标所在的组（组头或其后格子都算这组） */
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

    /** 组头的稳定 key（按天与按月前缀区分，切换时 LazyGrid 不混 key） */
    fun headerKey(groupIndex: Int): String =
        if (groupByMonth) "hm-${days[groupIndex]}" else "h-${days[groupIndex]}"

    /** 组头标题文字（3–8 列按天「2026年11月22日 · 星期日」，9–12 列按月「2026年11月」） */
    fun headerLabel(groupIndex: Int): String =
        if (groupByMonth) monthLabel(days[groupIndex]) else dayLabel(days[groupIndex])

    /**
     * 在内存中按 (year, month) 聚合生成按月分组版面（O(days)，零 SQLite 查询）。
     * `days[k]` 保留当月 1 日的 epochDay，因此 yearMarks / scrubLabel / rowOfPosition 全链路无缝兼容。
     */
    fun groupBy(byMonth: Boolean): TimelineLayout {
        if (byMonth == groupByMonth) return this
        if (!byMonth) return this
        monthlyCache?.let { return it }
        if (days.isEmpty()) {
            return TimelineLayout(days, counts, version, groupByMonth = true).also { monthlyCache = it }
        }
        val outDays = ArrayList<Long>(days.size / 10 + 16)
        val outCounts = ArrayList<Int>(days.size / 10 + 16)
        var curMonthKey = Long.MIN_VALUE
        var curEpoch = 0L
        var curSum = 0
        for (i in days.indices) {
            val d = days[i]
            val mKey = if (d == 0L) 0L else {
                val ld = LocalDate.ofEpochDay(d)
                ld.year * 12L + (ld.monthValue - 1)
            }
            if (mKey == curMonthKey) {
                curSum += counts[i]
            } else {
                if (curMonthKey != Long.MIN_VALUE) {
                    outDays += curEpoch
                    outCounts += curSum
                }
                curMonthKey = mKey
                curEpoch = if (d == 0L) 0L else LocalDate.ofEpochDay(d).withDayOfMonth(1).toEpochDay()
                curSum = counts[i]
            }
        }
        if (curMonthKey != Long.MIN_VALUE) {
            outDays += curEpoch
            outCounts += curSum
        }
        return TimelineLayout(outDays.toLongArray(), outCounts.toIntArray(), version, groupByMonth = true)
            .also { monthlyCache = it }
    }

    /** 按列数打包的行视图（1.5.2 高密度行打包优化：12 列子组合数直降 12 倍），按列数缓存 */
    fun packedFor(columns: Int): PackedTimelineLayout {
        val c = columns.coerceAtLeast(1)
        return packedCache.getOrPut(c) { PackedTimelineLayout(this, c) }
    }

    /** 条目下标 → 绝对位置；组头返回 -1 */
    fun positionOfRow(row: Int): Int {
        if (days.isEmpty()) return -1
        val k = dayIndexOfRow(row)
        val h = headerRow[k]
        return if (row == h) -1 else startPos[k] + (row - h - 1)
    }

    /** 绝对位置 → 条目下标（查看器返回与双指缩放锚点对齐用） */
    fun rowOfPosition(position: Int): Int {
        if (days.isEmpty()) return 0
        val clamped = position.coerceIn(0, (total - 1).coerceAtLeast(0))
        var lo = 0
        var hi = startPos.size - 1
        var k = 0
        while (lo <= hi) {
            val mid = (lo + hi) ushr 1
            if (startPos[mid] <= clamped) { k = mid; lo = mid + 1 } else hi = mid - 1
        }
        return headerRow[k] + 1 + (clamped - startPos[k])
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
        if (d == 0L) return Fmt.unknownShort()
        return Fmt.formatYearMonth(LocalDate.ofEpochDay(d))
    }

    companion object {
        /** 组头文字（按天），随当前应用语言动态格式化 */
        fun dayLabel(day: Long): String {
            if (day == 0L) return Fmt.unknownDate()
            return Fmt.formatLocalDate(LocalDate.ofEpochDay(day))
        }

        /** 组头文字（按月，9–12 列用），随当前应用语言动态格式化 */
        fun monthLabel(day: Long): String {
            if (day == 0L) return Fmt.unknownDate()
            return Fmt.formatYearMonth(LocalDate.ofEpochDay(day))
        }

        fun from(index: TimelineIndexStore, filter: TimelineFilter = TimelineFilter.ALL): TimelineLayout {
            val v = index.version
            val (days, counts) = index.dayHistogram(filter)
            return TimelineLayout(days, counts, v)
        }
    }
}

/**
 * 按列数打包的时间流行视图（1.5.2 超多列性能优化核心索引）。
 *
 * 将原本「每张图 1 个 LazyGrid item」改为「每组 = 1 组头行 + ceil(groupCount / columns) 媒体行」：
 * · 12 列下每屏子组合数由 ~312 骤降至 ~26，彻底消除甩动时的子组合与协程风暴；
 * · 所有索引换算均为 O(log groups) 二分查找，热路径方法（mediaRowStartPos / mediaRowCount）无 Pair 装箱。
 */
@androidx.compose.runtime.Immutable
class PackedTimelineLayout(
    val layout: TimelineLayout,
    val columns: Int
) {
    private val cols = columns.coerceAtLeast(1)

    /** 第 k 组组头在打包列表中的行号 */
    val groupHeaderRow = IntArray(layout.days.size)
    val packedRowCount: Int

    init {
        var row = 0
        for (k in layout.days.indices) {
            groupHeaderRow[k] = row
            val c = layout.counts[k]
            val mediaRows = if (c <= 0) 0 else (c + cols - 1) / cols
            row += 1 + mediaRows
        }
        packedRowCount = row
    }

    val isEmpty: Boolean get() = layout.isEmpty

    /** 打包行号 → 所属分组下标（组头及其下方媒体行均归属该组） */
    fun groupIndexOfPackedRow(packedRow: Int): Int {
        if (groupHeaderRow.isEmpty()) return 0
        val clamped = packedRow.coerceIn(0, (packedRowCount - 1).coerceAtLeast(0))
        var lo = 0
        var hi = groupHeaderRow.size - 1
        var ans = 0
        while (lo <= hi) {
            val mid = (lo + hi) ushr 1
            if (groupHeaderRow[mid] <= clamped) { ans = mid; lo = mid + 1 } else hi = mid - 1
        }
        return ans
    }

    /** 该打包行是否为日期/月份组头 */
    fun isHeader(packedRow: Int): Boolean {
        if (groupHeaderRow.isEmpty() || packedRow !in 0 until packedRowCount) return false
        val g = groupIndexOfPackedRow(packedRow)
        return groupHeaderRow[g] == packedRow
    }

    /** 媒体行起始绝对位置；组头行或越界返回 -1（绘制/布局热路径无装箱） */
    fun mediaRowStartPos(packedRow: Int): Int {
        if (groupHeaderRow.isEmpty() || packedRow !in 0 until packedRowCount) return -1
        val g = groupIndexOfPackedRow(packedRow)
        val header = groupHeaderRow[g]
        if (packedRow == header) return -1
        val rowInGroup = packedRow - header - 1
        val start = layout.startPos[g] + rowInGroup * cols
        return if (start < layout.startPos[g] + layout.counts[g]) start else -1
    }

    /** 媒体行条目数（1..columns）；组头行或越界返回 0（绘制/布局热路径无装箱） */
    fun mediaRowCount(packedRow: Int): Int {
        if (groupHeaderRow.isEmpty() || packedRow !in 0 until packedRowCount) return 0
        val g = groupIndexOfPackedRow(packedRow)
        val header = groupHeaderRow[g]
        if (packedRow == header) return 0
        val rowInGroup = packedRow - header - 1
        val remaining = layout.counts[g] - rowInGroup * cols
        return remaining.coerceIn(0, cols)
    }

    /** 媒体行区间 (startPos to count)；组头行返回 (-1 to 0) */
    fun mediaRowRange(packedRow: Int): Pair<Int, Int> {
        val start = mediaRowStartPos(packedRow)
        return if (start < 0) -1 to 0 else start to mediaRowCount(packedRow)
    }

    /** 绝对位置 → 所在媒体行的打包行号（用于锚点保位与查看器返回对齐） */
    fun packedRowOfPosition(position: Int): Int {
        if (layout.days.isEmpty() || layout.total <= 0) return 0
        val clamped = position.coerceIn(0, layout.total - 1)
        var lo = 0
        var hi = layout.startPos.size - 1
        var g = 0
        while (lo <= hi) {
            val mid = (lo + hi) ushr 1
            if (layout.startPos[mid] <= clamped) { g = mid; lo = mid + 1 } else hi = mid - 1
        }
        val offsetInGroup = clamped - layout.startPos[g]
        return groupHeaderRow[g] + 1 + offsetInGroup / cols
    }

    /** 打包行号 → 绝对位置（媒体行返回首张位置；组头行返回该组首项位置；空版面返回 -1） */
    fun positionOfPackedRow(packedRow: Int): Int {
        if (groupHeaderRow.isEmpty() || layout.total <= 0) return -1
        val clamped = packedRow.coerceIn(0, (packedRowCount - 1).coerceAtLeast(0))
        val g = groupIndexOfPackedRow(clamped)
        val header = groupHeaderRow[g]
        if (clamped == header) {
            return layout.startPos[g].coerceIn(0, layout.total - 1)
        }
        val rowInGroup = clamped - header - 1
        val pos = layout.startPos[g] + rowInGroup * cols
        return pos.coerceIn(0, layout.total - 1)
    }

    /** 年份分界：按 packedRowCount 归一化，供 FastScroller 直接使用 */
    fun yearMarks(): List<Pair<Float, Int>> {
        val out = ArrayList<Pair<Float, Int>>()
        val denom = (packedRowCount - 1).coerceAtLeast(1).toFloat()
        var last = Int.MIN_VALUE
        for (k in layout.days.indices) {
            val y = layout.yearOfDay(k)
            if (y != last) {
                last = y
                if (y > 0) out += (groupHeaderRow[k] / denom) to y
            }
        }
        return out
    }

    /** 快速滚动条气泡文字：年 + 月 */
    fun scrubLabel(packedRow: Int): String {
        if (layout.days.isEmpty()) return ""
        val d = layout.days[groupIndexOfPackedRow(packedRow)]
        if (d == 0L) return Fmt.unknownShort()
        return Fmt.formatYearMonth(LocalDate.ofEpochDay(d))
    }
}
