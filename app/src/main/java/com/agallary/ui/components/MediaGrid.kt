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
import coil.compose.AsyncImage
import coil.request.ImageRequest
import coil.request.ImageResult
import coil.size.Precision
import android.graphics.Bitmap
import com.agallary.data.MediaItem
import com.agallary.ui.SelectionController
import com.agallary.util.Fmt
import kotlinx.coroutines.Job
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
 */
private fun appendGridEntries(
    old: List<GridEntry>,
    oldCount: Int,
    all: List<MediaItem>
): List<GridEntry> {
    if (all.isEmpty()) return emptyList()
    if (old.isEmpty() || oldCount <= 0 || all.size < oldCount) return buildGridEntries(all)
    val lastHeader = old.indexOfLast { it is GridEntry.Header }
    if (lastHeader < 0) return buildGridEntries(all)
    val startIndex = lastHeader + 1
    if (startIndex > all.size) return buildGridEntries(all)

    val out = ArrayList<GridEntry>(all.size + 32)
    out.addAll(old.subList(0, lastHeader))
    var runStart = startIndex
    while (runStart < all.size) {
        val day = Fmt.dayKey(all[runStart].timelineTime)
        var end = runStart
        while (end < all.size && Fmt.dayKey(all[end].timelineTime) == day) end++
        val label = if (all[runStart].timelineTime <= 0) "未知日期" else Fmt.day(all[runStart].timelineTime)
        out += GridEntry.Header("h-$day", label, end - runStart, Fmt.yearOf(all[runStart].timelineTime))
        for (i in runStart until end) out += GridEntry.Cell(all[i], i)
        runStart = end
    }
    return out
}

/**
 * 媒体网格。
 *
 * 分页数据直接吃 [LazyPagingItems]；组头用整行 span 实现。
 *
 * 性能相关的三个关键点：
 * 1. 预取：分组条目绕过了 Paging 的 items() 扩展，必须自己监听"快到底"，
 *    并且把 itemCount 也放进监听信号 —— 否则新一页到达后不会再次触发，滚到底就卡住。
 * 2. 组头计算：按 dayKey 比对（纯数值），不再每条调两次 Calendar。
 * 3. 缩略图：按当前列数请求目标像素，8 列时不再白白解 420px。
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
        if (!showHeaders) {
            list.mapIndexed { i, m -> GridEntry.Cell(m, i) }
        } else {
            appendGridEntries(entriesCache.entries, entriesCache.count, list)
        }
    }
    // 复用本次结果，下一页到来时只需重排"最后一个日期组"
    entriesCache.entries = entries
    entriesCache.count = items.itemCount

    val density = LocalDensity.current
    val screenWidthDp = LocalConfiguration.current.screenWidthDp
    val thumbPx = with(density) {
        ((screenWidthDp.dp - 4.dp) / columns).toPx().roundToInt().coerceIn(120, 720)
    }

    // 预取：只要"最后一个可见项"接近末尾，就访问一次末项，让 Paging 继续加载。
    // 把 itemCount / append 状态一起作为信号，追加完成后能立刻再检查一次。
    LaunchedEffect(gridState, items) {
        snapshotFlow {
            val info = gridState.layoutInfo
            val first = info.visibleItemsInfo.firstOrNull()?.index ?: -1
            val last = info.visibleItemsInfo.lastOrNull()?.index ?: -1
            PrefetchSignal(first, last, info.totalItemsCount, items.itemCount, items.loadState.append)
        }.collect { s ->
            if (s.itemCount <= 0) return@collect
            // 顶部：访问首项，Paging 才会用 prevKey 往前补页。
            // 少了这一步，页被回收后回到顶部就只剩当前窗口，前面两年的照片"消失"。
            if (s.first in 0..30) items.get(0)
            // 底部：访问末项，触发下一页
            if (s.last >= 0 && s.last >= s.total - 30) items.get(s.itemCount - 1)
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
                entries.forEach { entry ->
                    when (entry) {
                        is GridEntry.Header -> item(
                            key = entry.key,
                            span = { GridItemSpan(maxLineSpan) },
                            contentType = "header"
                        ) {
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
                        is GridEntry.Cell -> item(
                            key = entry.item.key,
                            contentType = if (entry.item.isVideo) "video" else "image"
                        ) {
                            MediaCell(
                                item = entry.item,
                                selection = selection,
                                thumbSize = thumbPx,
                                onClick = {
                                    if (selection.active) selection.toggle(entry.item)
                                    else onOpen(entry.index)
                                },
                                onLongClick = { selection.enter(entry.item) }
                            )
                        }
                    }
                }
                if (items.loadState.append is LoadState.Loading) {
                    item(span = { GridItemSpan(maxLineSpan) }, contentType = "footer") {
                        Box(Modifier.fillMaxWidth().padding(16.dp), contentAlignment = Alignment.Center) {
                            CircularProgressIndicator(Modifier.size(22.dp), strokeWidth = 2.dp)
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
 * 手势：pointerInput 的 key 只保留 entries.size —— 拖动中可见项数量变化会让
 * 拇指高度变化，把 thumbH 放进 key 会直接取消手势。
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
    var scrollJob by remember { mutableStateOf<Job?>(null) }

    val density = LocalDensity.current
    val minThumbPx = with(density) { 56.dp.toPx() }
    val railPx = with(density) { 4.dp.toPx() }
    val glowPx = with(density) { 12.dp.toPx() }
    val tickPx = with(density) { 7.dp.toPx() }
    val colors = MaterialTheme.colorScheme

    // 年份分界：每个年份第一条记录在列表中的位置
    val yearMarks = remember(entries) {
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
        val track = trackH.toFloat().coerceAtLeast(1f)
        val thumb = thumbHeight()
        val travel = (track - thumb).coerceAtLeast(1f)
        frac = ((y - thumb / 2f) / travel).coerceIn(0f, 1f)
        val index = (frac * (entries.size - 1)).roundToInt().coerceIn(0, entries.size - 1)
        val text = when (val e = entries.getOrNull(index)) {
            is GridEntry.Header -> if (e.year > 0) "${e.year}年" else "未知"
            is GridEntry.Cell -> Fmt.year(e.item.timelineTime)
            null -> ""
        }
        onScrub(text, frac * (trackH - thumb).coerceAtLeast(1f))
        scrollJob?.cancel()
        scrollJob = scope.launch { gridState.scrollToItem(index) }
    }

    Box(
        modifier = modifier
            .onSizeChanged { trackH = it.height.coerceAtLeast(1) }
            .pointerInput(entries.size) {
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
                    scope.launch { delay(650); onScrub("", frac * (trackH - thumbHeight()).coerceAtLeast(1f)) }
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
    val context = LocalContext.current
    val selected = selection.map.containsKey(item.key)
    val request = remember(item.uri, thumbSize) {
        ImageRequest.Builder(context)
            .data(item.uri)
            .size(thumbSize)
            .crossfade(false)
            .precision(Precision.INEXACT)
            .bitmapConfig(Bitmap.Config.RGB_565)
            .build()
    }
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
        AsyncImage(
            model = request,
            contentDescription = item.name,
            contentScale = ContentScale.Crop,
            modifier = Modifier.fillMaxSize()
        )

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

/** 分组缓存：用普通对象而不是 snapshot 状态，避免在组合期间写状态引发额外重组 */
private class EntriesCache {
    var entries: List<GridEntry> = emptyList()
    var count: Int = 0
}
