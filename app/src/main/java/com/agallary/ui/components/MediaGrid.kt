package com.agallary.ui.components

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import coil.imageLoader
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.paging.LoadState
import androidx.paging.compose.LazyPagingItems
import androidx.compose.foundation.Image
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.painter.BitmapPainter
import android.graphics.drawable.BitmapDrawable
import coil.memory.MemoryCache
import coil.request.SuccessResult
import com.agallary.util.ThumbnailFetcher
import coil.request.ImageRequest
import coil.request.ImageResult
import coil.size.Precision
import com.agallary.data.MediaItem
import com.agallary.ui.SelectionController
import com.agallary.data.thumbUri
import com.agallary.util.AppLog
import com.agallary.util.Fmt
import android.os.SystemClock
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.withContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.max
import kotlin.math.roundToInt

/** 网格里的一项：日期组头或媒体格子 */
sealed interface GridEntry {
    data class Header(val key: String, val label: String, val count: Int, val year: Int) : GridEntry
    data class Cell(val item: MediaItem, val index: Int) : GridEntry
}

/**
 * 把分页结果按「天」切成组头 + 格子。
 * 用 timelineTime（拍摄时间缺失时退回添加时间），避免出现 1970 年的组。
 */
fun buildGridEntries(items: List<MediaItem>): List<GridEntry> {
    if (items.isEmpty()) return emptyList()
    val out = ArrayList<GridEntry>(items.size + 32)
    var runStart = 0
    while (runStart < items.size) {
        val day = Fmt.dayKey(items[runStart].timelineTime)
        var end = runStart
        while (end < items.size && Fmt.dayKey(items[end].timelineTime) == day) end++
        val label = if (items[runStart].timelineTime <= 0) "未知日期" else Fmt.day(items[runStart].timelineTime)
        out += GridEntry.Header("h-$day", label, end - runStart, Fmt.yearOf(items[runStart].timelineTime))
        for (i in runStart until end) out += GridEntry.Cell(items[i], i)
        runStart = end
    }
    return out
}

/**
 * 增量构建分组：旧条目直接复用，只把"最后一个日期组及其之后"重算。
 *
 * 不这么做的话，每次翻页都要对已加载的几千条重新算一遍日期，
 * 滚动中掉帧几乎全部来自这里（实测 p50 从 32ms 掉到 90ms+）。
 *
 * 注意下标：old 里的位置是"条目下标"（含组头），all 里的是"媒体下标"。
 * 旧实现把 lastHeader+1（条目下标）当成媒体下标去重算，每追加一页就丢掉
 * "已加载组头数"那么多张照片（12000 张的库实测丢 1822 张），所以必须从
 * 最后一组第一个格子的 Cell.index 重新开始。
 *
 * @return 新条目，以及是否退化成了全量重建（日志用）
 */
private fun appendGridEntries(
    old: List<GridEntry>,
    oldCount: Int,
    all: List<MediaItem>
): Pair<List<GridEntry>, Boolean> {
    if (all.isEmpty()) return emptyList<GridEntry>() to false
    if (old.isEmpty() || oldCount <= 0 || all.size < oldCount) return buildGridEntries(all) to true
    val lastHeader = old.indexOfLast { it is GridEntry.Header }
    if (lastHeader < 0) return buildGridEntries(all) to true
    val firstCellOfLastGroup = old.getOrNull(lastHeader + 1) as? GridEntry.Cell
        ?: return buildGridEntries(all) to true
    val runFrom = firstCellOfLastGroup.index
    // 只支持"尾部追加"：如果头部被插入/替换（prepend、刷新），旧条目的下标全都错了，老实全量重建
    val firstOld = old.getOrNull(1) as? GridEntry.Cell
    if (runFrom >= all.size ||
        all[runFrom].key != firstCellOfLastGroup.item.key ||
        (firstOld != null && all.getOrNull(firstOld.index)?.key != firstOld.item.key)
    ) {
        return buildGridEntries(all) to true
    }

    val out = ArrayList<GridEntry>(all.size + all.size / 4 + 32)
    out.addAll(old.subList(0, lastHeader))
    var runStart = runFrom
    while (runStart < all.size) {
        val day = Fmt.dayKey(all[runStart].timelineTime)
        var end = runStart
        while (end < all.size && Fmt.dayKey(all[end].timelineTime) == day) end++
        val label = if (all[runStart].timelineTime <= 0) "未知日期" else Fmt.day(all[runStart].timelineTime)
        out += GridEntry.Header("h-$day", label, end - runStart, Fmt.yearOf(all[runStart].timelineTime))
        for (i in runStart until end) out += GridEntry.Cell(all[i], i)
        runStart = end
    }
    return out to false
}

/** 条目下标 [pos] 处或之前最近的格子（组头/越界时往前找） */
private fun cellAtOrBefore(entries: List<GridEntry>, pos: Int): GridEntry.Cell? {
    var i = pos.coerceAtMost(entries.lastIndex)
    while (i >= 0) {
        (entries[i] as? GridEntry.Cell)?.let { return it }
        i--
    }
    return null
}

/** 条目下标 [pos] 处或之后最近的格子 */
private fun cellAtOrAfter(entries: List<GridEntry>, pos: Int): GridEntry.Cell? {
    var i = pos.coerceAtLeast(0)
    while (i < entries.size) {
        (entries[i] as? GridEntry.Cell)?.let { return it }
        i++
    }
    return null
}

/**
 * 媒体网格。
 *
 * 分页数据直接吃 [LazyPagingItems]；组头用整行 span 实现。
 *
 * 性能相关的几个关键点：
 * 1. 预取：分组条目绕过了 Paging 的 items() 扩展，所以把"可见范围"换算成媒体下标后
 *    每次变化都 get() 一次首/尾可见项，由 Paging 自己按 prefetchDistance 决定何时加载；
 *    不再等到"距末尾 30 个条目"才触发（那时快速滑动已经撞墙）。
 * 2. 组头计算：按 dayKey 比对（纯数值），不再每条调两次 Calendar；翻页只重算最后一组。
 * 3. 网格内容用一个 items(count) 区间，而不是上万次 item {}：后者每次翻页都要重建上万个区间。
 * 4. 缩略图：按当前列数请求目标像素，8 列时不再白白解 420px。
 */
@Composable
fun MediaGrid(
    items: LazyPagingItems<MediaItem>,
    columns: Int,
    selection: SelectionController,
    onOpen: (index: Int) -> Unit,
    modifier: Modifier = Modifier,
    gridState: LazyGridState = rememberLazyGridState(),
    contentPadding: PaddingValues = PaddingValues(2.dp),
    showHeaders: Boolean = true,
    /** 超过这个数量才显示右侧快速滚动条 */
    fastScrollThreshold: Int = 50,
    emptyContent: @Composable () -> Unit = {}
) {
    val list = items.itemSnapshotList.items
    val entriesCache = remember { EntriesCache() }
    // 只在"页数/尾项"变化时增量重建条目，避免每帧 O(n) 重算
    val lastKey = list.lastOrNull()?.key
    val entries = remember(items.itemCount, lastKey, showHeaders) {
        val started = if (AppLog.verbose) SystemClock.elapsedRealtime() else 0L
        val (built, full) = if (!showHeaders) {
            list.mapIndexed { i, m -> GridEntry.Cell(m, i) } to true
        } else {
            appendGridEntries(entriesCache.entries, entriesCache.count, list)
        }
        if (AppLog.verbose) {
            val headers = built.count { it is GridEntry.Header }
            AppLog.d(
                "[Grid] rebuild n=${built.size} took=${SystemClock.elapsedRealtime() - started}ms " +
                    "items=${list.size} cells=${built.size - headers} headers=$headers fallbackFull=$full"
            )
        }
        built
    }
    // 复用本次结果，下一页到来时只需重排"最后一个日期组"
    entriesCache.entries = entries
    entriesCache.count = items.itemCount

    val density = LocalDensity.current
    val screenWidthDp = LocalConfiguration.current.screenWidthDp
    val thumbPx = with(density) {
        ((screenWidthDp.dp - 4.dp) / columns).toPx().roundToInt().coerceIn(120, 720)
    }

    // 回调走 rememberUpdatedState：格子里的 lambda 只随格子本身变化，父级重组时格子可以跳过
    val latestOnOpen by rememberUpdatedState(onOpen)
    val latestEntries by rememberUpdatedState(entries)

    // 预取：可见范围（条目下标）→ 最近的格子（媒体下标）→ items.get()。
    // 每次可见范围或条目数变化都发一次，交给 Paging 的 prefetchDistance 判断要不要加载。
    LaunchedEffect(gridState, items) {
        var lastHitEnd = false
        var sentFirst = -1
        var sentLast = -1
        var sentCount = -1
        snapshotFlow {
            val info = gridState.layoutInfo
            val first = info.visibleItemsInfo.firstOrNull()?.index ?: -1
            val last = info.visibleItemsInfo.lastOrNull()?.index ?: -1
            PrefetchSignal(first, last, info.totalItemsCount, items.itemCount, items.loadState.append)
        }.collect { s ->
            if (s.itemCount <= 0 || s.last < 0) return@collect
            val e = latestEntries
            if (e.isEmpty()) return@collect
            val lastCell = cellAtOrBefore(e, s.last)
            val firstCell = cellAtOrAfter(e, s.first)
            // 只在映射后的媒体下标变化时才发 hint：滚动中每帧都 get() 会让 Paging 在主线程上空转
            val f = firstCell?.index ?: -1
            val l = lastCell?.index ?: -1
            if (f != sentFirst || l != sentLast || s.itemCount != sentCount) {
                sentFirst = f; sentLast = l; sentCount = s.itemCount
                // 顶部：访问首个可见项，Paging 才会用 prevKey 往前补页（页被回收后回到顶部不会"消失"）
                if (f in 0 until s.itemCount) items.get(f)
                // 底部：访问最后一个可见项
                if (l in 0 until s.itemCount && l != f) items.get(l)
            }
            if (AppLog.verbose) {
                val hitEnd = l >= s.itemCount - 1 && s.append is LoadState.Loading
                if (hitEnd && !lastHitEnd) {
                    AppLog.d("[Grid] HIT END last=$l itemCount=${s.itemCount}")
                }
                lastHitEnd = hitEnd
            }
        }
    }

    var chipLabel by remember { mutableStateOf("") }
    var chipY by remember { mutableFloatStateOf(0f) }
    var chipTick by remember { mutableIntStateOf(0) }

    // 任何一次拖动都会让 tick 自增；停下来 700ms 后自动收起提示
    LaunchedEffect(chipTick) {
        if (chipLabel.isNotBlank()) {
            delay(700)
            chipLabel = ""
        }
    }

    val appendLoading by remember(items) { derivedStateOf { items.loadState.append is LoadState.Loading } }

    Box(modifier.fillMaxSize()) {
        if (items.itemCount == 0 && items.loadState.refresh is LoadState.NotLoading && entries.isEmpty()) {
            emptyContent()
        } else {
            LazyVerticalGrid(
                columns = GridCells.Fixed(columns),
                state = gridState,
                contentPadding = contentPadding,
                horizontalArrangement = Arrangement.spacedBy(2.dp),
                verticalArrangement = Arrangement.spacedBy(2.dp),
                modifier = Modifier.fillMaxSize()
            ) {
                items(
                    count = entries.size,
                    key = { i ->
                        when (val e = entries[i]) {
                            is GridEntry.Header -> e.key
                            is GridEntry.Cell -> e.item.key
                        }
                    },
                    span = { i -> if (entries[i] is GridEntry.Header) GridItemSpan(maxLineSpan) else GridItemSpan(1) },
                    contentType = { i ->
                        when (val e = entries[i]) {
                            is GridEntry.Header -> "header"
                            is GridEntry.Cell -> if (e.item.isVideo) "video" else "image"
                        }
                    }
                ) { i ->
                    when (val entry = entries[i]) {
                        is GridEntry.Header -> DayHeader(entry)
                        is GridEntry.Cell -> {
                            val onClick = remember(entry.item.key, entry.index) {
                                {
                                    if (selection.active) selection.toggle(entry.item)
                                    else latestOnOpen(entry.index)
                                }
                            }
                            val onLongClick = remember(entry.item.key) { { selection.enter(entry.item) } }
                            MediaCell(
                                item = entry.item,
                                selection = selection,
                                thumbSize = thumbPx,
                                onClick = onClick,
                                onLongClick = onLongClick
                            )
                        }
                    }
                }
            }
        }

        if (items.itemCount == 0 && items.loadState.refresh is LoadState.Loading) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                CircularProgressIndicator(Modifier.size(28.dp), strokeWidth = 2.dp)
            }
        }

        // 追加中的转圈放在覆盖层：放进网格内容的话，它的出现/消失会让整个网格内容重建一次
        if (appendLoading && items.itemCount > 0) {
            CircularProgressIndicator(
                Modifier
                    .align(Alignment.BottomCenter)
                    .padding(bottom = 16.dp)
                    .size(22.dp),
                strokeWidth = 2.dp
            )
        }

        if (chipLabel.isNotBlank()) {
            Surface(
                shape = RoundedCornerShape(10.dp),
                color = MaterialTheme.colorScheme.surface.copy(alpha = 0.97f),
                shadowElevation = 8.dp,
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .offset {
                        IntOffset(
                            x = -with(density) { 64.dp.roundToPx() },
                            y = chipY.roundToInt().coerceAtLeast(0)
                        )
                    }
            ) {
                Text(
                    chipLabel,
                    color = MaterialTheme.colorScheme.onSurface,
                    style = MaterialTheme.typography.labelLarge,
                    maxLines = 1,
                    softWrap = false,
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp)
                )
            }
        }

        if (entries.size > fastScrollThreshold) {
            FastScroller(
                entries = entries,
                gridState = gridState,
                onScrub = { label, y ->
                    chipLabel = label
                    chipY = y
                    chipTick++
                },
                modifier = Modifier
                    .align(Alignment.CenterEnd)
                    .fillMaxHeight()
                    .width(40.dp)
                    .padding(vertical = 12.dp)
            )
        }
    }
}

@Composable
private fun DayHeader(entry: GridEntry.Header) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = 8.dp, top = 14.dp, bottom = 6.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = entry.label,
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.SemiBold
        )
        Text(
            text = "  ${entry.count}",
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

private data class PrefetchSignal(
    val first: Int,
    val last: Int,
    val total: Int,
    val itemCount: Int,
    val append: LoadState
)

/**
 * 快速滚动条。
 *
 * 视觉：外层柔和阴影 + 半透明细芯 + 1dp 描边，颜色全部取自主题的 onSurface，
 * 黑白模式都不会突兀；轨道上按年份画短横线做分界。
 *
 * 交互：拇指最小 56dp；按在轨道任意位置直接跳；拖动时只在滚动条旁边浮出年份，
 * 不再在屏幕中间弹日期（会挡住内容）。
 *
 * 手势：pointerInput 的 key 固定为 Unit，条目通过 rememberUpdatedState 读最新值 ——
 * 之前以 entries.size 为 key，拖动中新页到达就会取消正在进行的手势。
 * 跳转节流：拖动只更新目标下标，由一个协程按帧消费，同一下标不重复 scrollToItem。
 */
@Composable
private fun FastScroller(
    entries: List<GridEntry>,
    gridState: LazyGridState,
    modifier: Modifier = Modifier,
    onScrub: (String, Float) -> Unit = { _, _ -> }
) {
    val scope = rememberCoroutineScope()
    var trackH by remember { mutableIntStateOf(1) }
    var dragging by remember { mutableStateOf(false) }
    var frac by remember { mutableFloatStateOf(0f) }
    var targetIndex by remember { mutableIntStateOf(-1) }
    val latestEntries by rememberUpdatedState(entries)
    val latestOnScrub by rememberUpdatedState(onScrub)

    val density = LocalDensity.current
    val minThumbPx = with(density) { 56.dp.toPx() }
    val railPx = with(density) { 4.dp.toPx() }
    val glowPx = with(density) { 12.dp.toPx() }
    val tickPx = with(density) { 7.dp.toPx() }
    val colors = MaterialTheme.colorScheme

    // 年份分界：每个年份第一条记录在列表中的位置。上万条目的遍历放到后台线程算。
    val yearMarks by produceState(initialValue = emptyList<Pair<Float, Int>>(), entries) {
        value = withContext(Dispatchers.Default) {
            val marks = ArrayList<Pair<Float, Int>>()
            var lastYear = Int.MIN_VALUE
            val denom = (entries.size - 1).coerceAtLeast(1)
            entries.forEachIndexed { i, e ->
                if (e is GridEntry.Header && e.year != lastYear) {
                    lastYear = e.year
                    if (e.year > 0) marks += (i.toFloat() / denom) to e.year
                }
            }
            marks
        }
    }

    // 拖动跳转：按帧取最新目标，下标没变就不滚
    LaunchedEffect(gridState) {
        snapshotFlow { targetIndex }
            .filter { it >= 0 }
            .distinctUntilChanged()
            .collect { gridState.scrollToItem(it) }
    }

    fun thumbHeight(): Float {
        val vis = gridState.layoutInfo.visibleItemsInfo.size
        val tot = gridState.layoutInfo.totalItemsCount.coerceAtLeast(1)
        return max(minThumbPx, trackH.toFloat() * (vis.toFloat() / tot))
            .coerceAtMost(trackH.toFloat())
    }

    fun progress(): Float {
        val total = gridState.layoutInfo.totalItemsCount
        if (total <= 1) return 0f
        val idx = gridState.firstVisibleItemIndex
        val offset = gridState.firstVisibleItemScrollOffset.toFloat() / trackH.coerceAtLeast(1)
        return ((idx + offset) / (total - 1)).coerceIn(0f, 1f)
    }

    fun scrub(y: Float) {
        val list = latestEntries
        if (list.isEmpty()) return
        val track = trackH.toFloat().coerceAtLeast(1f)
        val thumb = thumbHeight()
        val travel = (track - thumb).coerceAtLeast(1f)
        frac = ((y - thumb / 2f) / travel).coerceIn(0f, 1f)
        val index = (frac * (list.size - 1)).roundToInt().coerceIn(0, list.size - 1)
        val text = when (val e = list.getOrNull(index)) {
            is GridEntry.Header -> if (e.year > 0) "${e.year}年" else "未知"
            is GridEntry.Cell -> Fmt.year(e.item.timelineTime)
            null -> ""
        }
        latestOnScrub(text, frac * (trackH - thumb).coerceAtLeast(1f))
        targetIndex = index
    }

    Box(
        modifier = modifier
            .onSizeChanged { trackH = it.height.coerceAtLeast(1) }
            .pointerInput(Unit) {
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    dragging = true
                    scrub(down.position.y)
                    down.consume()
                    do {
                        val event = awaitPointerEvent()
                        val change = event.changes.firstOrNull() ?: break
                        if (change.pressed) {
                            scrub(change.position.y)
                            change.consume()
                        }
                    } while (event.changes.any { it.pressed })
                    dragging = false
                    targetIndex = -1
                    scope.launch { delay(650); latestOnScrub("", frac * (trackH - thumbHeight()).coerceAtLeast(1f)) }
                }
            }
    ) {
        Canvas(Modifier.align(Alignment.Center).width(12.dp).fillMaxHeight()) {
            val cx = size.width / 2f
            val thumb = thumbHeight()
            val top = (size.height - thumb) * (if (dragging) frac else progress())

            // 年份分界线（在轨道上，不抢视觉）
            yearMarks.forEach { (f, _) ->
                val y = f * size.height
                drawLine(
                    color = colors.onSurface.copy(alpha = 0.30f),
                    start = Offset(cx - tickPx, y),
                    end = Offset(cx + tickPx, y),
                    strokeWidth = 1.dp.toPx()
                )
            }

            // 轨道：柔光底 + 细芯
            drawRoundRect(
                color = colors.onSurface.copy(alpha = if (dragging) 0.16f else 0.09f),
                topLeft = Offset(cx - railPx * 1.6f, 0f),
                size = Size(railPx * 3.2f, size.height),
                cornerRadius = CornerRadius(railPx * 1.6f)
            )

            // 拇指阴影
            drawRoundRect(
                color = colors.onSurface.copy(alpha = 0.20f),
                topLeft = Offset(cx - railPx - 1.5.dp.toPx(), top - 1.5.dp.toPx()),
                size = Size(railPx * 2 + 3.dp.toPx(), thumb + 3.dp.toPx()),
                cornerRadius = CornerRadius(railPx + 1.5.dp.toPx())
            )
            // 拇指本体
            drawRoundRect(
                color = colors.onSurface.copy(alpha = if (dragging) 0.88f else 0.55f),
                topLeft = Offset(cx - railPx, top),
                size = Size(railPx * 2, thumb),
                cornerRadius = CornerRadius(railPx)
            )
            // 描边：让拇指在浅色照片上也有边界
            drawRoundRect(
                color = colors.surfaceVariant.copy(alpha = 0.9f),
                topLeft = Offset(cx - railPx, top),
                size = Size(railPx * 2, thumb),
                cornerRadius = CornerRadius(railPx),
                style = Stroke(width = 1.dp.toPx())
            )
        }

    }
}

/** 单个缩略图格子 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun MediaCell(
    item: MediaItem,
    selection: SelectionController,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
    modifier: Modifier = Modifier,
    thumbSize: Int = 420
) {
    val selected = selection.map.containsKey(item.key)
    Box(
        modifier = modifier
            .aspectRatio(1f)
            .clip(RoundedCornerShape(2.dp))
            .background(MaterialTheme.colorScheme.surfaceVariant)
            .then(
                if (selection.active) Modifier.clickable(onClick = onClick)
                else Modifier.combinedClickable(onClick = onClick, onLongClick = onLongClick)
            )
    ) {
        CellThumbnail(item = item, thumbSize = thumbSize)

        if (item.isVideo) {
            Row(
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .padding(4.dp)
                    .clip(RoundedCornerShape(4.dp))
                    .background(Color.Black.copy(alpha = 0.55f))
                    .padding(horizontal = 4.dp, vertical = 1.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(Icons.Default.PlayArrow, null, tint = Color.White, modifier = Modifier.size(11.dp))
                Text(
                    text = Fmt.duration(item.durationMs),
                    color = Color.White,
                    fontSize = 10.sp,
                    maxLines = 1
                )
            }
        }

        if (item.isFavorite) {
            Box(
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(4.dp)
                    .size(6.dp)
                    .clip(CircleShape)
                    .background(MaterialTheme.colorScheme.primary)
            )
        }

        if (selection.active) {
            Box(
                Modifier
                    .fillMaxSize()
                    .background(if (selected) MaterialTheme.colorScheme.primary.copy(alpha = 0.28f) else Color.Transparent)
            )
            Box(
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(6.dp)
                    .size(20.dp)
                    .clip(CircleShape)
                    .background(if (selected) MaterialTheme.colorScheme.primary else Color.Black.copy(alpha = 0.35f)),
                contentAlignment = Alignment.Center
            ) {
                if (selected) {
                    Icon(Icons.Default.Check, null, tint = MaterialTheme.colorScheme.onPrimary, modifier = Modifier.size(14.dp))
                }
            }
        }
    }
}

/**
 * 格子缩略图。
 *
 * 不用 Coil 的 AsyncImage：它每个格子都要建 CoroutineScope + snapshotFlow + 拦截器链，
 * 格子滑出时还要逐个取消（实测 debug 包滚动时主线程约 15–20% 花在 AsyncImagePainter 的
 * onRemembered/onForgotten 上）。这里改成：
 * 1. 先用固定 key 同步查 Coil 内存缓存，命中就直接画，不起协程；
 * 2. 未命中才起一个 LaunchedEffect 走 ImageLoader.execute（仍用 ThumbnailFetcher + 内存缓存）。
 *
 * key 方案与后续持久缓存统一：th:v1:卷:id:修改时间:尺寸档位。
 */
@Composable
private fun CellThumbnail(item: MediaItem, thumbSize: Int) {
    val context = LocalContext.current
    val loader = context.imageLoader
    val bucket = ThumbnailFetcher.bucket(thumbSize, thumbSize)
    val cacheKey = remember(item.key, item.dateModified, bucket) { thumbCacheKey(item, bucket) }
    var bitmap by remember(cacheKey) {
        mutableStateOf(loader.memoryCache?.get(MemoryCache.Key(cacheKey))?.bitmap)
    }
    if (bitmap == null) {
        LaunchedEffect(cacheKey) {
            val request = ImageRequest.Builder(context)
                // images/video 集合 Uri：能拿到 MediaProvider 的持久缩略图缓存
                .data(item.thumbUri)
                .size(thumbSize)
                .precision(Precision.INEXACT)
                .memoryCacheKey(cacheKey)
                .build()
            val result = loader.execute(request)
            bitmap = ((result as? SuccessResult)?.drawable as? BitmapDrawable)?.bitmap
        }
    }
    val b = bitmap ?: return
    val painter = remember(b) { BitmapPainter(b.asImageBitmap()) }
    Image(
        painter = painter,
        contentDescription = item.name,
        contentScale = ContentScale.Crop,
        modifier = Modifier.fillMaxSize()
    )
}

/** 缩略图缓存 key：内存缓存现在用、持久缓存将来也用同一套 */
fun thumbCacheKey(item: MediaItem, bucket: Int): String =
    "th:v1:${item.volume}:${item.id}:${item.dateModified}:$bucket"

/** 分组缓存：用普通对象而不是 snapshot 状态，避免在组合期间写状态引发额外重组 */
private class EntriesCache {
    var entries: List<GridEntry> = emptyList()
    var count: Int = 0
}
