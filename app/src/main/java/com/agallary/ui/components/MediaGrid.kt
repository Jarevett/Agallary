package com.agallary.ui.components

import android.graphics.Paint as AndroidPaint
import android.graphics.Path as AndroidPath
import android.graphics.Rect as AndroidRect
import android.graphics.RectF as AndroidRectF
import android.text.TextPaint
import android.text.TextUtils
import androidx.compose.foundation.Canvas
import android.content.Context
import android.graphics.Bitmap
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.runtime.Stable
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.Density
import com.agallary.data.GridColumnPolicy
import com.agallary.data.PackedTimelineLayout
import com.agallary.util.ActiveLoadCoordinator
import com.agallary.util.DevicePerfTier
import com.agallary.util.GridThumbBatchLoader
import com.agallary.util.GridThumbTierPolicy
import com.agallary.util.Thumbnails
import kotlinx.coroutines.coroutineScope
import java.util.Collections
import java.util.concurrent.atomic.AtomicInteger
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.onLongClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.IntSize
import coil3.ImageLoader
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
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
import com.agallary.ui.icons.AppIcons
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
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
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.graphics.TransformOrigin
import kotlin.math.hypot
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.paging.LoadState
import androidx.paging.compose.LazyPagingItems
import androidx.compose.ui.graphics.asImageBitmap
import com.agallary.util.ThumbPrefetcher
import com.agallary.util.ThumbnailFetcher
import com.agallary.util.ThumbStats
import com.agallary.R
import com.agallary.data.MediaItem
import com.agallary.data.TimelineLayout
import com.agallary.ui.SelectionController
import com.agallary.data.thumbUri
import com.agallary.util.AppLog
import com.agallary.util.Fmt
import com.agallary.ui.theme.LocalGlass
import com.agallary.ui.theme.LocalGlassScrubHost
import com.agallary.ui.theme.Motion
import com.agallary.ui.theme.glassPill
import com.agallary.ui.theme.immutableListOf
import com.agallary.ui.theme.tabular
import com.agallary.ui.theme.toImmutableList
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.withFrameNanos
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.foundation.border
import android.os.SystemClock
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.withContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.AnimationVector1D
import androidx.compose.animation.core.tween
import androidx.compose.ui.input.pointer.PointerInputScope
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.layout.layout
import androidx.compose.ui.unit.Constraints
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.roundToInt

/** 选中格子的统一内缩圆角（文件级常量，绘制期零分配） */
private val SelectedCellShape = RoundedCornerShape(10.dp)

/**
 * 双指缩放列数核心算法（2.3.0，与时间轴 R6-1 捏合阈值触发 + 非线性缓动切列动画完全一致，纯 JVM 可单测）。
 */
internal object PinchColumnMath {
    const val ZOOM_IN_RATIO = 1.32f
    const val ZOOM_OUT_RATIO = 0.76f

    /** 计算松手前柔和橡皮筋预览缩放系数（0.90..1.10；边缘阻尼 0.958..1.042；死区 0.988..1.012） */
    fun computeRubberBandScale(
        ratio: Float,
        currentColumns: Int,
        minColumns: Int,
        maxColumns: Int,
        deadzoneCleared: Boolean
    ): Float {
        val clampedRatio = ratio.coerceIn(0.25f, 4f)
        if (!deadzoneCleared) {
            return (1f + ((clampedRatio - 1f) * 0.10f)).coerceIn(0.988f, 1.012f)
        }
        val atMinEdge = currentColumns <= minColumns && clampedRatio > 1f
        val atMaxEdge = currentColumns >= maxColumns && clampedRatio < 1f
        val rawOffset = if (clampedRatio >= 1f) {
            ((clampedRatio - 1f) / (ZOOM_IN_RATIO - 1f)) * 0.10f
        } else {
            -((1f - clampedRatio) / (1f - ZOOM_OUT_RATIO)) * 0.10f
        }
        val damped = if (atMinEdge || atMaxEdge) {
            (rawOffset * 0.42f).coerceIn(-0.042f, 0.042f)
        } else {
            rawOffset.coerceIn(-0.10f, 0.10f)
        }
        return 1f + damped
    }

    /** 若满足倍率与物理指距阈值，返回本次单次提交的新列数；未达阈值或已到边界返回 null */
    fun resolveCommitTarget(
        ratio: Float,
        absSpanDeltaPx: Float,
        minSpanDeltaPx: Float,
        currentColumns: Int,
        minColumns: Int,
        maxColumns: Int
    ): Int? {
        if (absSpanDeltaPx < minSpanDeltaPx) return null
        val zoomIn = ratio >= ZOOM_IN_RATIO && currentColumns > minColumns
        val zoomOut = ratio <= ZOOM_OUT_RATIO && currentColumns < maxColumns
        return when {
            zoomIn -> (currentColumns - 1).coerceAtLeast(minColumns)
            zoomOut -> (currentColumns + 1).coerceAtMost(maxColumns)
            else -> null
        }
    }
}

@Stable
class PinchColumnZoomState(
    val displayColumns: Int,
    val gestureModifier: Modifier,
    val visualModifier: Modifier
)

/**
 * 可复用的网格双指缩放列数控制器（用于媒体库方格视图 2–4 列，以及文件夹/我的组合/书签详情页 3–12 列）：
 * 捏合阈值、死区、橡皮筋阻尼、单次 ±1 列提交、480ms SmoothDecelerate 切列缓动与松手弹簧回弹均与时间轴完全一致。
 */
@Composable
fun rememberPinchColumnZoom(
    columns: Int,
    minColumns: Int,
    maxColumns: Int,
    enabled: Boolean = true,
    onColumnsCommit: (Int) -> Unit,
    onPinchingChange: (Boolean) -> Unit = {}
): PinchColumnZoomState {
    val scope = rememberCoroutineScope()
    val haptics = LocalHapticFeedback.current
    var displayColumns by remember(minColumns, maxColumns) {
        mutableIntStateOf(columns.coerceIn(minColumns, maxColumns))
    }
    var pinching by remember { mutableStateOf(false) }
    var committedVisual by remember { mutableStateOf(false) }
    var livePinchScale by remember { mutableFloatStateOf(1f) }
    val settleScale = remember { Animatable(1f) }
    val settleAlpha = remember { Animatable(1f) }
    var pinchPivotX by remember { mutableFloatStateOf(0.5f) }
    var pinchPivotY by remember { mutableFloatStateOf(0.35f) }

    val latestDisplayColumns by rememberUpdatedState(displayColumns)
    val latestEnabled by rememberUpdatedState(enabled)
    val latestOnCommit by rememberUpdatedState(onColumnsCommit)
    val latestOnPinching by rememberUpdatedState(onPinchingChange)

    LaunchedEffect(columns, minColumns, maxColumns) {
        val next = columns.coerceIn(minColumns, maxColumns)
        if (!pinching && next != displayColumns) {
            displayColumns = next
        }
    }

    val visualModifier = Modifier.graphicsLayer {
        val useLive = pinching && !committedVisual
        val s = if (useLive) livePinchScale else settleScale.value
        val a = if (useLive) 1f else settleAlpha.value
        if (s != 1f) {
            scaleX = s
            scaleY = s
            transformOrigin = TransformOrigin(pinchPivotX, pinchPivotY)
        }
        if (a != 1f) {
            alpha = a
        }
    }

    val gestureModifier = Modifier.pointerInput(minColumns, maxColumns) {
        val deadzonePx = 16.dp.toPx()
        val minSpanDeltaPx = 40.dp.toPx()

        awaitEachGesture {
            awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
            var multi = false
            var gestureStartSpan = 0f
            var deadzoneCleared = false
            var gestureCommitted = false
            var prevPointerCount = 0

            do {
                val event = awaitPointerEvent(PointerEventPass.Initial)
                val pressedChanges = event.changes.filter { it.pressed }
                val count = pressedChanges.size
                if (count >= 2 && latestEnabled) {
                    val p0 = pressedChanges[0].position
                    val p1 = pressedChanges[1].position
                    val currentSpan = hypot(p1.x - p0.x, p1.y - p0.y)

                    if (!multi) {
                        multi = true
                        pinching = true
                        committedVisual = false
                        latestOnPinching(true)
                        gestureStartSpan = currentSpan
                        deadzoneCleared = false
                        gestureCommitted = false
                        val avgX = (p0.x + p1.x) * 0.5f
                        val avgY = (p0.y + p1.y) * 0.5f
                        if (size.width > 0) pinchPivotX = (avgX / size.width).coerceIn(0.15f, 0.85f)
                        if (size.height > 0) pinchPivotY = (avgY / size.height).coerceIn(0.15f, 0.85f)
                        livePinchScale = 1f
                        scope.launch {
                            settleScale.snapTo(1f)
                            settleAlpha.snapTo(1f)
                        }
                    } else if (!gestureCommitted && count != prevPointerCount) {
                        gestureStartSpan = currentSpan
                    }

                    val absSpanDelta = abs(currentSpan - gestureStartSpan)
                    if (!gestureCommitted) {
                        if (!deadzoneCleared && absSpanDelta >= deadzonePx) {
                            deadzoneCleared = true
                        }
                        val safeBase = gestureStartSpan.coerceAtLeast(1f)
                        val ratio = (currentSpan / safeBase).coerceIn(0.25f, 4f)
                        val curCols = latestDisplayColumns
                        livePinchScale = PinchColumnMath.computeRubberBandScale(
                            ratio = ratio,
                            currentColumns = curCols,
                            minColumns = minColumns,
                            maxColumns = maxColumns,
                            deadzoneCleared = deadzoneCleared
                        )
                        if (deadzoneCleared) {
                            val target = PinchColumnMath.resolveCommitTarget(
                                ratio = ratio,
                                absSpanDeltaPx = absSpanDelta,
                                minSpanDeltaPx = minSpanDeltaPx,
                                currentColumns = curCols,
                                minColumns = minColumns,
                                maxColumns = maxColumns
                            )
                            if (target != null) {
                                val zoomIn = target < curCols
                                gestureCommitted = true
                                committedVisual = true
                                livePinchScale = 1f
                                displayColumns = target
                                latestOnCommit(target)
                                haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                                val fromScale = if (zoomIn) 0.93f else 1.07f
                                scope.launch {
                                    settleScale.snapTo(fromScale)
                                    settleAlpha.snapTo(0.86f)
                                    val animSpec = Motion.smooth<Float>(Motion.LONG)
                                    launch { settleScale.animateTo(1f, animSpec) }
                                    launch { settleAlpha.animateTo(1f, animSpec) }
                                }
                            }
                        }
                    }
                    event.changes.forEach { it.consume() }
                } else if (multi) {
                    event.changes.forEach { it.consume() }
                }
                prevPointerCount = count
            } while (event.changes.any { it.pressed })

            if (multi) {
                val endScale = livePinchScale
                pinching = false
                latestOnPinching(false)
                livePinchScale = 1f
                if (!gestureCommitted) {
                    scope.launch {
                        settleScale.snapTo(endScale)
                        settleAlpha.snapTo(1f)
                        settleScale.animateTo(
                            targetValue = 1f,
                            animationSpec = Motion.gentleSpring()
                        )
                    }
                }
            }
        }
    }

    return remember(displayColumns, gestureModifier, visualModifier) {
        PinchColumnZoomState(displayColumns, gestureModifier, visualModifier)
    }
}

/** 网格里的一项：日期组头或媒体格子 */
sealed interface GridEntry {
    data class Header(val key: String, val label: String, val count: Int, val year: Int) : GridEntry
    data class Cell(val item: MediaItem, val index: Int) : GridEntry
}

/** 分组用的月序号（同一年月返回值相同），纯数值计算避免 Calendar 分配 */
private fun monthKey(ms: Long): Long {
    if (ms <= 0L) return 0L
    val d = java.time.Instant.ofEpochMilli(ms).atZone(java.time.ZoneId.systemDefault()).toLocalDate()
    return d.year * 12L + (d.monthValue - 1)
}

/**
 * 把分页结果按「天」或「月」（9–12 列高密度模式）切成组头 + 格子。
 * 用 timelineTime（拍摄时间缺失时退回添加时间），避免出现 1970 年的组。
 */
fun buildGridEntries(
    items: List<MediaItem>,
    groupByMonth: Boolean = false,
    unknownDateLabel: String = "Unknown date"
): List<GridEntry> {
    if (items.isEmpty()) return emptyList()
    val out = ArrayList<GridEntry>(items.size + 32)
    var runStart = 0
    while (runStart < items.size) {
        val t0 = items[runStart].timelineTime
        val gKey = if (groupByMonth) monthKey(t0) else Fmt.dayKey(t0)
        var end = runStart
        while (end < items.size) {
            val k = if (groupByMonth) monthKey(items[end].timelineTime) else Fmt.dayKey(items[end].timelineTime)
            if (k != gKey) break
            end++
        }
        val label = when {
            t0 <= 0 -> unknownDateLabel
            groupByMonth -> Fmt.month(t0)
            else -> Fmt.day(t0)
        }
        val headerKey = if (groupByMonth) "hm-$gKey" else "h-$gKey"
        out += GridEntry.Header(headerKey, label, end - runStart, Fmt.yearOf(t0))
        for (i in runStart until end) out += GridEntry.Cell(items[i], i)
        runStart = end
    }
    return out
}

/**
 * 增量构建分组：旧条目直接复用，只把"最后一个日期组及其之后"重算。
 *
 * @return 新条目，以及是否退化成了全量重建（日志用）
 */
private fun appendGridEntries(
    old: List<GridEntry>,
    oldCount: Int,
    all: List<MediaItem>,
    groupByMonth: Boolean = false,
    unknownDateLabel: String = "Unknown date"
): Pair<List<GridEntry>, Boolean> {
    if (all.isEmpty()) return emptyList<GridEntry>() to false
    if (old.isEmpty() || oldCount <= 0 || all.size < oldCount) return buildGridEntries(all, groupByMonth, unknownDateLabel) to true
    val lastHeader = old.indexOfLast { it is GridEntry.Header }
    if (lastHeader < 0) return buildGridEntries(all, groupByMonth, unknownDateLabel) to true
    val firstCellOfLastGroup = old.getOrNull(lastHeader + 1) as? GridEntry.Cell
        ?: return buildGridEntries(all, groupByMonth, unknownDateLabel) to true
    val runFrom = firstCellOfLastGroup.index
    // 只支持"尾部追加"：如果头部被插入/替换（prepend、刷新），旧条目的下标全都错了，老实全量重建
    val firstOld = old.getOrNull(1) as? GridEntry.Cell
    if (runFrom >= all.size ||
        all[runFrom].key != firstCellOfLastGroup.item.key ||
        (firstOld != null && all.getOrNull(firstOld.index)?.key != firstOld.item.key)
    ) {
        return buildGridEntries(all, groupByMonth, unknownDateLabel) to true
    }

    val out = ArrayList<GridEntry>(all.size + all.size / 4 + 32)
    out.addAll(old.subList(0, lastHeader))
    var runStart = runFrom
    while (runStart < all.size) {
        val t0 = all[runStart].timelineTime
        val gKey = if (groupByMonth) monthKey(t0) else Fmt.dayKey(t0)
        var end = runStart
        while (end < all.size) {
            val k = if (groupByMonth) monthKey(all[end].timelineTime) else Fmt.dayKey(all[end].timelineTime)
            if (k != gKey) break
            end++
        }
        val label = when {
            t0 <= 0 -> unknownDateLabel
            groupByMonth -> Fmt.month(t0)
            else -> Fmt.day(t0)
        }
        val headerKey = if (groupByMonth) "hm-$gKey" else "h-$gKey"
        out += GridEntry.Header(headerKey, label, end - runStart, Fmt.yearOf(t0))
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
    /** 按月分组（9–12 列高密度视图自动开启，组头显示「2026年11月  N」） */
    groupByMonth: Boolean = false,
    /** 兼容保留参数（2.3.0 起滚动条按内容是否超出屏幕自动显隐，不再受固定条数限制） */
    @Suppress("UNUSED_PARAMETER")
    fastScrollThreshold: Int = 50,
    /** 多选模式下点击格子的可选拦截回调（服务 R4-6 范围连选）；未传时默认 selection.toggle */
    onSelectClick: ((index: Int, item: MediaItem) -> Unit)? = null,
    /** 可选施加在内部网格上的手势/视觉变换修饰符（不影响右侧滚动条） */
    pinchModifier: Modifier = Modifier,
    /** 可选顶置通栏头部内容（如「我的组合」内嵌媒体库单行区域）；存在时即使直属媒体为空也展示网格 */
    topHeaderContent: (@Composable () -> Unit)? = null,
    emptyContent: @Composable () -> Unit = {}
) {
    val list = items.itemSnapshotList.items
    val unknownDateLabel = LocalContext.current.getString(R.string.unknown_date)
    val entriesCache = remember { EntriesCache() }
    // 只在"页数/尾项/分组模式"变化时增量重建条目，避免每帧 O(n) 重算
    val lastKey = list.lastOrNull()?.key
    val entries = remember(items.itemCount, lastKey, showHeaders, groupByMonth, unknownDateLabel) {
        val started = if (AppLog.verbose) SystemClock.elapsedRealtime() else 0L
        val (built, full) = if (!showHeaders) {
            list.mapIndexed { i, m -> GridEntry.Cell(m, i) } to true
        } else if (entriesCache.groupByMonth != groupByMonth) {
            buildGridEntries(list, groupByMonth, unknownDateLabel) to true
        } else {
            appendGridEntries(entriesCache.entries, entriesCache.count, list, groupByMonth, unknownDateLabel)
        }
        if (AppLog.verbose) {
            val headers = built.count { it is GridEntry.Header }
            AppLog.d(
                "[Grid] rebuild n=${built.size} took=${SystemClock.elapsedRealtime() - started}ms " +
                    "items=${list.size} cells=${built.size - headers} headers=$headers byMonth=$groupByMonth fallbackFull=$full"
            )
        }
        built
    }
    // 复用本次结果，下一页到来时只需重排"最后一个日期组"
    entriesCache.entries = entries
    entriesCache.count = items.itemCount
    entriesCache.groupByMonth = groupByMonth

    val config = LocalConfiguration.current
    val isLandscape = GridColumnPolicy.isLandscape(config.orientation, config.screenWidthDp, config.screenHeightDp)
    val compact = GridColumnPolicy.isCompactDetailColumns(columns, isLandscape)
    val cellGap = if (compact) 1.dp else 2.dp
    val density = LocalDensity.current
    val layoutDir = LocalLayoutDirection.current
    var viewportWidthPx by remember { mutableIntStateOf(0) }
    val horizontalPadPx = with(density) {
        (contentPadding.calculateStartPadding(layoutDir) + contentPadding.calculateEndPadding(layoutDir)).toPx().roundToInt()
    }
    val fallbackWidthPx = with(density) { config.screenWidthDp.dp.toPx().roundToInt() }
    val effectiveContainerWidthPx = if (viewportWidthPx > 0) viewportWidthPx else fallbackWidthPx
    val cellGapPx = with(density) { cellGap.toPx().roundToInt() }
    val cellWidthPx = GridThumbTierPolicy.computeCellWidthPx(
        containerWidthPx = effectiveContainerWidthPx,
        horizontalPaddingPx = horizontalPadPx,
        cellGapPx = cellGapPx,
        columns = columns
    )
    val thumbPx = GridThumbTierPolicy.detailThumbPx(
        cellWidthPx = cellWidthPx,
        columns = columns,
        isLandscape = isLandscape
    )

    // 回调走 rememberUpdatedState：格子里的 lambda 只随格子本身变化，父级重组时格子可以跳过
    val latestOnOpen by rememberUpdatedState(onOpen)
    val latestOnSelectClick by rememberUpdatedState(onSelectClick)
    val latestEntries by rememberUpdatedState(entries)

    val hasTopHeader = topHeaderContent != null
    val headerOffset = if (hasTopHeader) 1 else 0

    // 预取：可见范围（条目下标）→ 最近的格子（媒体下标）→ items.get()。
    // 每次可见范围或条目数变化都发一次，交给 Paging 的 prefetchDistance 判断要不要加载。
    LaunchedEffect(gridState, items, headerOffset) {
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
            val lastCell = cellAtOrBefore(e, (s.last - headerOffset).coerceAtLeast(0))
            val firstCell = cellAtOrAfter(e, (s.first - headerOffset).coerceAtLeast(0))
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

    // 视口前后智能预加载（需求 #21 + R4-3 适配 12 列高密度）
    val prefetchContext = LocalContext.current
    val prefetchLoader = remember(prefetchContext) { GridThumbLoader.get(prefetchContext) }
    val thumbBucket = ThumbnailFetcher.bucket(thumbPx, thumbPx)
    val pyrTier = GridThumbTierPolicy.pyramidTierForPx(thumbPx)
    LaunchedEffect(columns, thumbBucket, pyrTier, isLandscape) {
        AppLog.i(
            "[Grid] media layout landscape=$isLandscape cols=$columns compact=$compact " +
                "cellPx=$cellWidthPx thumbPx=$thumbPx bucket=$thumbBucket pyrTier=$pyrTier"
        )
    }
    val aheadBatch = (columns * 16).coerceIn(48, if (isLandscape) 240 else 120)
    val behindBatch = (columns * 6).coerceIn(18, if (isLandscape) 96 else 48)
    LaunchedEffect(gridState, thumbPx, thumbBucket, aheadBatch, headerOffset) {
        var prevFirst = 0
        snapshotFlow {
            val info = gridState.layoutInfo
            val first = info.visibleItemsInfo.firstOrNull()?.index ?: -1
            val last = info.visibleItemsInfo.lastOrNull()?.index ?: -1
            Triple(first, last, gridState.isScrollInProgress)
        }.distinctUntilChanged().collectLatest { (first, last, scrolling) ->
            if (last < 0) return@collectLatest
            val e = latestEntries
            if (e.isEmpty()) return@collectLatest
            val adjFirst = (first - headerOffset).coerceAtLeast(0)
            val adjLast = (last - headerOffset).coerceAtLeast(0)
            val down = adjFirst >= prevFirst
            prevFirst = adjFirst
            if (scrolling) delay(35)
            val near = collectEntriesForPrefetch(
                entries = e,
                firstRow = adjFirst,
                lastRow = adjLast,
                ahead = if (down) aheadBatch else behindBatch,
                behind = if (down) behindBatch else aheadBatch,
                bucket = thumbBucket
            )
            ThumbPrefetcher.prefetchToMemoryAndDisk(prefetchContext, prefetchLoader, near, thumbPx)
            if (!scrolling) {
                delay(450)
                val farStart = if (down) adjLast + 49 else (adjFirst - 108).coerceAtLeast(0)
                val farEnd = if (down) (adjLast + 120).coerceAtMost(e.lastIndex) else (adjFirst - 49).coerceAtLeast(-1)
                if (farStart <= farEnd) {
                    val far = ArrayList<Pair<MediaItem, String>>(64)
                    for (idx in farStart..farEnd) {
                        val cell = e.getOrNull(idx) as? GridEntry.Cell ?: continue
                        if (!cell.item.isAudio) far += cell.item to thumbCacheKey(cell.item, thumbBucket)
                        if (far.size >= 60) break
                    }
                    ThumbPrefetcher.warmupDiskOnly(prefetchContext, prefetchLoader, far, thumbPx)
                }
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
    // Req #2：防止 Paging3 首帧 refresh 默认为 NotLoading(endOfPaginationReached=false) 时闪现 1 帧 EmptyState
    var refreshSeenLoading by remember(items) { mutableStateOf(false) }
    var refreshGraceElapsed by remember(items) { mutableStateOf(false) }
    var showInitialSpinner by remember(items) { mutableStateOf(false) }
    val refreshState = items.loadState.refresh
    LaunchedEffect(items, refreshState, items.itemCount) {
        if (refreshState is LoadState.Loading) {
            refreshSeenLoading = true
            if (items.itemCount == 0 && !showInitialSpinner) {
                delay(120L)
                if (items.itemCount == 0 && items.loadState.refresh is LoadState.Loading) {
                    showInitialSpinner = true
                }
            }
        } else {
            showInitialSpinner = false
            if (items.itemCount == 0 && !refreshSeenLoading && !refreshGraceElapsed) {
                delay(140L)
                refreshGraceElapsed = true
            }
        }
    }
    val emptyConfirmed = !hasTopHeader &&
        items.itemCount == 0 &&
        entries.isEmpty() &&
        refreshState is LoadState.NotLoading &&
        (refreshState.endOfPaginationReached || refreshSeenLoading || refreshGraceElapsed)

    var prevFallbackCount by remember { mutableIntStateOf(items.itemCount) }
    LaunchedEffect(items.itemCount, columns) {
        val cur = items.itemCount
        if (prevFallbackCount > 0 && cur < prevFallbackCount && !gridState.isScrollInProgress) {
            AppLog.i("[Anim] fallback_grid_delete oldCount=$prevFallbackCount newCount=$cur cols=$columns")
        }
        prevFallbackCount = cur
    }

    Box(modifier.fillMaxSize().onSizeChanged { viewportWidthPx = it.width }) {
        if (emptyConfirmed) {
            // 内容铺在半透明栏位下面：空状态要让开栏位
            Box(Modifier.fillMaxSize().padding(contentPadding)) { emptyContent() }
        } else if (hasTopHeader || items.itemCount > 0 || entries.isNotEmpty()) {
            com.agallary.ui.theme.ReportGlassScrolling(gridState)
            LaunchedEffect(gridState) {
                var reported = false
                try {
                    snapshotFlow { gridState.isScrollInProgress }
                        .distinctUntilChanged()
                        .collect { scrolling ->
                            if (scrolling && !reported) {
                                ActiveLoadCoordinator.beginScrolling()
                                reported = true
                            } else if (!scrolling && reported) {
                                ActiveLoadCoordinator.endScrolling()
                                reported = false
                            }
                        }
                } finally {
                    if (reported) ActiveLoadCoordinator.endScrolling()
                }
            }
            val reduce = LocalGlass.current.reduceMotion
            LazyVerticalGrid(
                columns = GridCells.Fixed(columns),
                state = gridState,
                contentPadding = contentPadding,
                horizontalArrangement = Arrangement.spacedBy(cellGap),
                verticalArrangement = Arrangement.spacedBy(cellGap),
                modifier = Modifier.fillMaxSize().then(pinchModifier)
            ) {
                if (topHeaderContent != null) {
                    item(
                        key = "__top_header__",
                        span = { GridItemSpan(maxLineSpan) },
                        contentType = "top_header"
                    ) {
                        topHeaderContent()
                    }
                }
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
                            is GridEntry.Cell -> when {
                                e.item.isAudio -> "audio"
                                e.item.isVideo -> "video"
                                else -> "image"
                            }
                        }
                    }
                ) { i ->
                    val itemAnimMod = Modifier.animateItem(
                        fadeInSpec = Motion.enter(if (reduce) Motion.SHORT else Motion.MEDIUM),
                        placementSpec = Motion.timelineMoveSpec(reduce),
                        fadeOutSpec = tween(Motion.SHORT, easing = Motion.EmphasizedAccelerate)
                    )
                    when (val entry = entries[i]) {
                        is GridEntry.Header -> DayHeader(entry, modifier = itemAnimMod)
                        is GridEntry.Cell -> {
                            val onClick = remember(entry.item.key, entry.index) {
                                {
                                    if (selection.active) {
                                        latestOnSelectClick?.invoke(entry.index, entry.item)
                                            ?: selection.toggle(entry.item)
                                    } else {
                                        latestOnOpen(entry.index)
                                    }
                                }
                            }
                            val onLongClick = remember(entry.item.key) { { selection.enter(entry.item) } }
                            MediaCell(
                                item = entry.item,
                                selection = selection,
                                thumbSize = thumbPx,
                                compact = compact,
                                onClick = onClick,
                                onLongClick = onLongClick,
                                modifier = itemAnimMod
                            )
                        }
                    }
                }
            }
        }

        if (showInitialSpinner && items.itemCount == 0 && items.loadState.refresh is LoadState.Loading) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                CircularProgressIndicator(Modifier.size(28.dp), strokeWidth = 2.dp)
            }
        }

        // 追加中的转圈放在覆盖层：放进网格内容的话，它的出现/消失会让整个网格内容重建一次
        if (appendLoading && items.itemCount > 0) {
            CircularProgressIndicator(
                Modifier
                    .align(Alignment.BottomCenter)
                    .padding(bottom = contentPadding.calculateBottomPadding() + 16.dp)
                    .size(22.dp),
                strokeWidth = 2.dp
            )
        }

        ScrubChip(chipLabel, chipY, contentPadding.calculateTopPadding() + 12.dp, Modifier.align(Alignment.TopEnd))

        val totalGridItems = entries.size + headerOffset
        val canScrollGrid by remember(gridState, totalGridItems) {
            derivedStateOf {
                FastScrollerMath.shouldShowScroller(
                    canScrollForward = gridState.canScrollForward,
                    canScrollBackward = gridState.canScrollBackward,
                    totalItems = totalGridItems
                )
            }
        }
        if (canScrollGrid) {
            // 年份分界：每个年份第一条记录在列表中的位置。上万条目的遍历放到后台线程算。
            val yearMarks by produceState(initialValue = immutableListOf<Pair<Float, Int>>(), entries) {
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
                    marks.toImmutableList()
                }
            }
            FastScroller(
                rowCount = totalGridItems,
                yearMarks = yearMarks,
                labelAt = { index ->
                    val entryIdx = (index - headerOffset).coerceAtLeast(0)
                    when (val e = latestEntries.getOrNull(entryIdx)) {
                        is GridEntry.Header -> if (e.year > 0) prefetchContext.getString(R.string.year_label, e.year) else prefetchContext.getString(R.string.unknown)
                        is GridEntry.Cell -> Fmt.year(e.item.timelineTime)
                        null -> ""
                    }
                },
                gridState = gridState,
                onScrub = { label, y ->
                    chipLabel = label
                    chipY = y
                    chipTick++
                },
                // 滚动条留在两栏之间（内容本身会从玻璃栏位下面经过）
                modifier = Modifier
                    .align(Alignment.CenterEnd)
                    .fillMaxHeight()
                    .padding(
                        top = contentPadding.calculateTopPadding() + 12.dp,
                        bottom = contentPadding.calculateBottomPadding() + 12.dp
                    )
                    .width(24.dp)
            )
        }
    }
}

/**
 * 时间流网格（索引版面驱动 + 整行单 Canvas 批量绘制，1.5.2 性能架构）：
 *
 * 1. 每行（3–12 列统一）打包为 1 个 `LazyVerticalGrid(GridCells.Fixed(1))` 条目：
 *    12 列下每屏子组合数由 312 骤降至 ~26（直降 12 倍），零 per-cell `LaunchedEffect` / `pointerInput` / `semantics`；
 * 2. 每行内仅 1 个 `drawBehind` + 复用 `AndroidRect`/`AndroidPaint` 原生 `drawBitmap`，绘制期零对象分配；
 * 3. 顶层单协程批量监听可见行，优先直查内存缓存与 12 路 `thumbs_v2` 本地磁盘通道（绕过 Coil 请求构造），
 *    高速甩动期间跳过慢速系统 IPC 防雪崩，停稳瞬间补齐并温和预加载前后视口；
 * 4. 10–12 列自动走 96px 微缩略图档（RGB_565 单张仅 18KB，内存可常驻 4,000+ 张）。
 */
@Composable
fun TimelineGrid(
    items: LazyPagingItems<MediaItem>,
    layout: TimelineLayout,
    columns: Int,
    selection: SelectionController,
    onOpen: (position: Int, item: MediaItem) -> Unit,
    modifier: Modifier = Modifier,
    gridState: LazyGridState = rememberLazyGridState(),
    contentPadding: PaddingValues = PaddingValues(2.dp),
    fastScrollThreshold: Int = 40,
    /** 多选模式下点击格子的可选拦截回调（服务 R4-6 跨页索引区间连选）；未传时默认 selection.toggle */
    onSelectClick: ((position: Int, item: MediaItem) -> Unit)? = null,
    /** 可选施加在内部网格上的手势/视觉变换修饰符（不影响右侧滚动条） */
    pinchModifier: Modifier = Modifier,
    /** 用于隔离筛选切换（如 ALL <-> VISUAL），切换时重置快照避免跨筛选误触删除动画 */
    snapshotKey: String = "",
    /** 查看器遮挡期间暂缓启动过渡，待查看器退出动画开始瞬间同步播放 */
    isOccluded: Boolean = false,
    emptyContent: @Composable () -> Unit = {}
) {
    val config = LocalConfiguration.current
    val isLandscape = GridColumnPolicy.isLandscape(config.orientation, config.screenWidthDp, config.screenHeightDp)
    val compact = GridColumnPolicy.isCompactDetailColumns(columns, isLandscape)
    val cellGap = if (compact) 1.dp else 2.dp
    val density = LocalDensity.current
    val layoutDir = LocalLayoutDirection.current
    var viewportSize by remember { mutableStateOf(IntSize.Zero) }
    val horizontalPadDp = contentPadding.calculateStartPadding(layoutDir) + contentPadding.calculateEndPadding(layoutDir)
    val containerWidthDp = if (viewportSize.width > 0) with(density) { viewportSize.width.toDp() } else config.screenWidthDp.dp
    val rowHeightDp = remember(containerWidthDp, horizontalPadDp, columns, cellGap) {
        ((containerWidthDp - horizontalPadDp - cellGap * (columns - 1)) / columns).coerceAtLeast(16.dp)
    }
    val fallbackWidthPx = with(density) { config.screenWidthDp.dp.toPx().roundToInt() }
    val effectiveContainerWidthPx = if (viewportSize.width > 0) viewportSize.width else fallbackWidthPx
    val horizontalPadPx = with(density) { horizontalPadDp.toPx().roundToInt() }
    val cellGapPxInt = with(density) { cellGap.toPx().roundToInt() }
    val cellWidthPx = GridThumbTierPolicy.computeCellWidthPx(
        containerWidthPx = effectiveContainerWidthPx,
        horizontalPaddingPx = horizontalPadPx,
        cellGapPx = cellGapPxInt,
        columns = columns
    )
    val thumbPx = GridThumbTierPolicy.detailThumbPx(
        cellWidthPx = cellWidthPx,
        columns = columns,
        isLandscape = isLandscape
    )
    val packed = remember(layout, columns) { layout.packedFor(columns) }
    val latestOnOpen by rememberUpdatedState(onOpen)
    val latestOnSelectClick by rememberUpdatedState(onSelectClick)
    val latestPacked by rememberUpdatedState(packed)
    val latestIsOccluded by rememberUpdatedState(isOccluded)

    val context = LocalContext.current
    val loader = remember(context) { GridThumbLoader.get(context) }
    val thumbBucket = ThumbnailFetcher.bucket(thumbPx, thumbPx)
    val pyrTier = GridThumbTierPolicy.pyramidTierForPx(thumbPx)
    LaunchedEffect(columns, thumbBucket, pyrTier, isLandscape) {
        AppLog.i(
            "[Grid] timeline layout landscape=$isLandscape cols=$columns compact=$compact " +
                "cellPx=$cellWidthPx thumbPx=$thumbPx bucket=$thumbBucket pyrTier=$pyrTier"
        )
    }
    val rowRedraws = remember { RowRedrawRegistry() }
    val rowPaints = rememberRowDrawPaints(density, compact)
    val thumbCacheEpoch by Thumbnails.cacheEpoch.collectAsState()

    // 顶层唯一可见行批量加载与预热协程：取代 312 个 per-cell LaunchedEffect，滑出即刻取消旧批次防雪崩；
    // 监听 Thumbnails.cacheEpoch：清空所有缩略图后立即自动重建当前可见行，杜绝空白格
    LaunchedEffect(gridState, items, packed, thumbPx, thumbBucket, columns, thumbCacheEpoch) {
        var prevFirst = 0
        snapshotFlow {
            val info = gridState.layoutInfo
            val first = info.visibleItemsInfo.firstOrNull()?.index ?: -1
            val last = info.visibleItemsInfo.lastOrNull()?.index ?: -1
            val p = latestPacked
            val cnt = items.itemCount
            // 采样首尾可见媒体行及中间已填充条数，确保 Paging 占位符逐步解析时立刻触发缩略图批量加载
            var headKey: String? = null
            var tailKey: String? = null
            var loadedCount = 0
            if (first >= 0 && last >= first && cnt > 0 && p.packedRowCount > 0) {
                val lo = first.coerceIn(0, p.packedRowCount - 1)
                val hi = last.coerceIn(lo, p.packedRowCount - 1)
                for (r in lo..hi) {
                    if (!p.isHeader(r)) {
                        val sp = p.mediaRowStartPos(r)
                        val rc = p.mediaRowCount(r)
                        for (c in 0 until rc) {
                            val pos = sp + c
                            if (pos >= cnt) break
                            val item = items.peek(pos)
                            if (item != null) {
                                loadedCount++
                                if (headKey == null) headKey = item.key
                                tailKey = item.key
                            }
                        }
                    }
                }
            }
            VisibleRowBatchSignal(first, last, gridState.isScrollInProgress, cnt, headKey, tailKey, loadedCount = loadedCount)
        }.distinctUntilChanged().collectLatest { sig ->
            val p = latestPacked
            val cnt = sig.itemCount
            if (sig.last < 0 || p.packedRowCount <= 0 || cnt <= 0) return@collectLatest
            val lo = sig.first.coerceIn(0, p.packedRowCount - 1)
            val hi = sig.last.coerceIn(lo, p.packedRowCount - 1)
            val down = lo >= prevFirst
            prevFirst = lo
            // 活跃滚动期间仅走内存+本地磁盘极速通道，停稳瞬间由 collectLatest 立即补齐未缓存项，避免双核滑屏抢占 CPU
            val diskOnlyWhileScrolling = sig.scrolling
            rowRedraws.pruneOutside(lo - 32, hi + 32)

            // 1. 屏幕可见行优先：直接走内存/本地 thumbs_v3/v2 极速通道
            val visibleTasks = ArrayList<RowThumbTask>((hi - lo + 1) * columns)
            for (r in lo..hi) {
                if (p.isHeader(r)) continue
                val startPos = p.mediaRowStartPos(r)
                val rowCnt = p.mediaRowCount(r)
                for (c in 0 until rowCnt) {
                    val pos = startPos + c
                    if (pos >= cnt) break
                    val item = items.peek(pos) ?: continue
                    if (item.isAudio) continue
                    val key = Thumbnails.cacheKey(item, thumbBucket)
                    if (GridThumbBatchLoader.peekMemory(loader, key) != null) continue
                    if (GridThumbBatchLoader.isKnownFailed(key)) continue
                    visibleTasks += RowThumbTask(r, item, key)
                }
            }
            if (visibleTasks.isNotEmpty()) {
                val workerCount = DevicePerfTier.cores().coerceIn(2, 6).coerceAtMost(visibleTasks.size)
                val nextIdx = AtomicInteger(0)
                val dirtyRows = Collections.synchronizedSet(HashSet<Int>())
                val flushIntervalMs = if (sig.scrolling) 32L else 16L
                coroutineScope {
                    val flushJob = launch {
                        while (true) {
                            delay(flushIntervalMs)
                            if (dirtyRows.isNotEmpty()) {
                                val batch = synchronized(dirtyRows) {
                                    if (dirtyRows.isEmpty()) emptyList()
                                    else dirtyRows.toList().also { dirtyRows.clear() }
                                }
                                if (batch.isNotEmpty()) {
                                    withContext(Dispatchers.Main.immediate) {
                                        for (rowIdx in batch) rowRedraws.notifyRow(rowIdx)
                                    }
                                }
                            }
                        }
                    }
                    try {
                        val workers = ArrayList<kotlinx.coroutines.Job>(workerCount)
                        repeat(workerCount) {
                            workers += launch(Dispatchers.Default) {
                                while (true) {
                                    val i = nextIdx.getAndIncrement()
                                    if (i >= visibleTasks.size) break
                                    val t = visibleTasks[i]
                                    val changed = GridThumbBatchLoader.loadOne(
                                        context = context,
                                        loader = loader,
                                        item = t.item,
                                        cacheKey = t.cacheKey,
                                        thumbPx = thumbPx,
                                        diskOnly = diskOnlyWhileScrolling
                                    )
                                    if (changed) {
                                        dirtyRows.add(t.packedRow)
                                    }
                                }
                            }
                        }
                        for (w in workers) w.join()
                    } finally {
                        flushJob.cancel()
                        val remaining = synchronized(dirtyRows) {
                            if (dirtyRows.isEmpty()) emptyList()
                            else dirtyRows.toList().also { dirtyRows.clear() }
                        }
                        if (remaining.isNotEmpty()) {
                            withContext(Dispatchers.Main.immediate) {
                                for (rowIdx in remaining) rowRedraws.notifyRow(rowIdx)
                            }
                        }
                    }
                }
            }

            // 2. 停稳后才做前后视口预加载与远处仅落盘预热，避免甩动期抢占 CPU/IO
            if (!sig.scrolling) {
                delay(30)
                val aheadCount = (columns * 8).coerceIn(36, if (isLandscape) 192 else 96)
                val behindCount = (columns * 3).coerceIn(12, if (isLandscape) 72 else 36)
                val near = collectPackedForPrefetch(
                    packed = p,
                    items = items,
                    firstPackedRow = lo,
                    lastPackedRow = hi,
                    ahead = if (down) aheadCount else behindCount,
                    behind = if (down) behindCount else aheadCount,
                    bucket = thumbBucket
                )
                ThumbPrefetcher.prefetchToMemoryAndDisk(context, loader, near, thumbPx)

                delay(400)
                val far = collectPackedFarDiskWarmup(
                    packed = p,
                    items = items,
                    firstPackedRow = lo,
                    lastPackedRow = hi,
                    down = down,
                    bucket = thumbBucket
                )
                ThumbPrefetcher.warmupDiskOnly(context, loader, far, thumbPx)
            }
        }
    }

    var chipLabel by remember { mutableStateOf("") }
    var chipY by remember { mutableFloatStateOf(0f) }
    var chipTick by remember { mutableIntStateOf(0) }
    LaunchedEffect(chipTick) {
        if (chipLabel.isNotBlank()) {
            delay(700)
            chipLabel = ""
        }
    }

    val rowHeightPx = with(density) { rowHeightDp.toPx() }
    val gapPx = with(density) { cellGap.toPx() }
    val startPadPx = with(density) { contentPadding.calculateStartPadding(layoutDir).toPx() }
    val snapshotHolder = remember { TimelineSnapshotHolder() }
    val transitionSeq = remember { AtomicLong(0L) }
    var activeTransition by remember { mutableStateOf<TimelineDeleteTransition?>(null) }
    val reduceMotion = LocalGlass.current.reduceMotion
    val rowCellColors = rememberRowCellColors()
    val textMeasurer = rememberTextMeasurer()
    val typography = MaterialTheme.typography
    val scheme = MaterialTheme.colorScheme

    if (snapshotHolder.lastSnapshotKey != snapshotKey) {
        snapshotHolder.lastSnapshotKey = snapshotKey
        snapshotHolder.latest = null
        activeTransition = null
    }

    val transitionTrigger = remember(snapshotKey, packed, items.itemCount, columns, viewportSize.width) {
        val w = viewportSize.width
        val currentActive = activeTransition
        val baseOld = when (currentActive) {
            is TimelineDeleteTransition.Running -> currentActive.captureCurrentSnapshot()
            is TimelineDeleteTransition.Preparing -> currentActive.oldSnapshot
            null -> snapshotHolder.latest
        }
        if (w > 0 && shouldStartDeleteTransition(baseOld, packed, items.itemCount, columns, w, gridState.isScrollInProgress, items)) {
            TimelineDeleteTransition.Preparing(
                id = transitionSeq.incrementAndGet(),
                oldSnapshot = baseOld!!,
                newPacked = packed,
                newTotal = packed.layout.total,
                columns = columns
            ).also { snapshotHolder.pendingId = it.id }
        } else {
            null
        }
    }

    val effectiveTransition: TimelineDeleteTransition? =
        activeTransition?.takeIf { it.id >= (transitionTrigger?.id ?: 0L) }
            ?: transitionTrigger?.takeIf { it.id > snapshotHolder.handledId }

    LaunchedEffect(transitionTrigger?.id) {
        val prep = transitionTrigger ?: return@LaunchedEffect
        snapshotHolder.handledId = prep.id
        snapshotHolder.latest = null
        activeTransition = prep

        try {
            val oldSnap = prep.oldSnapshot
            val newPacked = prep.newPacked
            var waited = 0
            while (waited < 6) {
                val info = gridState.layoutInfo
                val layoutReady = if (newPacked.isEmpty) {
                    true
                } else {
                    items.itemCount == newPacked.layout.total &&
                        info.totalItemsCount == newPacked.packedRowCount &&
                        info.visibleItemsInfo.isNotEmpty()
                }
                if (layoutReady) {
                    val hasNullVisible = if (newPacked.isEmpty || items.itemCount == 0) {
                        false
                    } else {
                        var missing = false
                        for (vi in info.visibleItemsInfo) {
                            if (!newPacked.isHeader(vi.index)) {
                                val sp = newPacked.mediaRowStartPos(vi.index)
                                val rc = newPacked.mediaRowCount(vi.index)
                                for (c in 0 until rc) {
                                    val p = sp + c
                                    if (p in 0 until items.itemCount && items.peek(p) == null) {
                                        missing = true
                                        break
                                    }
                                }
                                if (missing) break
                            }
                        }
                        missing
                    }
                    if (!hasNullVisible) break
                }
                withFrameNanos { }
                waited++
            }

            val running = buildTimelineDeleteRunningPlan(
                prep = prep,
                layoutInfo = gridState.layoutInfo,
                items = items,
                columns = columns,
                rowHeightPx = rowHeightPx,
                gapPx = gapPx,
                startPadPx = startPadPx,
                loader = loader,
                thumbBucket = thumbBucket,
                textMeasurer = textMeasurer,
                typography = typography,
                onSurface = scheme.onSurface,
                onSurfaceVariant = scheme.onSurfaceVariant,
                density = density
            )

            if (running.isNoop) {
                AppLog.i("[Anim] timeline_delete finish reason=offscreen_noop elapsedMs=0 frames=0")
                if (activeTransition?.id == prep.id) {
                    snapshotHolder.latest = null
                    activeTransition = null
                }
                withFrameNanos { }
                if (newPacked.isEmpty) {
                    snapshotHolder.latest = null
                } else if (
                    !gridState.isScrollInProgress &&
                    activeTransition == null &&
                    items.itemCount == newPacked.layout.total &&
                    items.loadState.refresh !is LoadState.Loading
                ) {
                    captureTimelineViewport(
                        layoutInfo = gridState.layoutInfo,
                        packed = newPacked,
                        items = items,
                        columns = columns,
                        rowHeightPx = rowHeightPx,
                        gapPx = gapPx,
                        startPadPx = startPadPx,
                        loader = loader,
                        thumbBucket = thumbBucket
                    )?.let { snapshotHolder.latest = it }
                }
                return@LaunchedEffect
            }

            var occWaited = 0
            while (latestIsOccluded && occWaited < 50) {
                withFrameNanos { }
                occWaited++
            }

            val durationMs = if (reduceMotion) Motion.SHORT else Motion.TIMELINE_DELETE_MS
            AppLog.i(
                "[Anim] timeline_delete start oldTotal=${oldSnap.totalItems} newTotal=${prep.newTotal} " +
                    "removed=${oldSnap.totalItems - prep.newTotal} cols=$columns reduceMotion=$reduceMotion durationMs=$durationMs"
            )
            AppLog.i(
                "[Anim] timeline_delete items_shifted moved=${running.movedCount} wrapped=${running.wrappedCount} " +
                    "entered=${running.enteredCount} deletedVis=${running.deletedVisCount} " +
                    "headersMoved=${running.headersMovedCount} headersRemoved=${running.headersRemovedCount}"
            )
            activeTransition = running
            val animStartMs = SystemClock.elapsedRealtime()
            var finishReason = "completed"
            try {
                coroutineScope {
                    val interruptWatcher = launch {
                        snapshotFlow { gridState.isScrollInProgress }.filter { it }.collect {
                            finishReason = "interrupted_scroll"
                            throw kotlinx.coroutines.CancellationException("scroll_interrupt")
                        }
                    }
                    val moveJob = launch {
                        running.moveAnim.animateTo(1f, Motion.timelineMoveSpec(reduceMotion))
                    }
                    val exitJob = launch {
                        running.exitAnim.animateTo(1f, Motion.timelineDeleteExitSpec(reduceMotion))
                    }
                    moveJob.join()
                    exitJob.join()
                    interruptWatcher.cancel()
                }
            } catch (c: kotlinx.coroutines.CancellationException) {
                if (finishReason == "completed") {
                    finishReason = if (snapshotHolder.pendingId > running.id || activeTransition?.id != running.id) {
                        "interrupted_layout"
                    } else {
                        "cancelled"
                    }
                }
                val elapsed = SystemClock.elapsedRealtime() - animStartMs
                AppLog.i("[Anim] timeline_delete finish reason=$finishReason elapsedMs=$elapsed frames=${running.frameCount}")
                if (activeTransition?.id == running.id) {
                    snapshotHolder.latest = null
                    activeTransition = null
                }
                throw c
            }

            val elapsed = SystemClock.elapsedRealtime() - animStartMs
            AppLog.i("[Anim] timeline_delete finish reason=completed elapsedMs=$elapsed frames=${running.frameCount}")
            if (activeTransition?.id == running.id) {
                snapshotHolder.latest = null
                activeTransition = null
            }
            withFrameNanos { }
            if (newPacked.isEmpty) {
                snapshotHolder.latest = null
            } else if (
                !gridState.isScrollInProgress &&
                activeTransition == null &&
                items.itemCount == newPacked.layout.total &&
                items.loadState.refresh !is LoadState.Loading
            ) {
                captureTimelineViewport(
                    layoutInfo = gridState.layoutInfo,
                    packed = newPacked,
                    items = items,
                    columns = columns,
                    rowHeightPx = rowHeightPx,
                    gapPx = gapPx,
                    startPadPx = startPadPx,
                    loader = loader,
                    thumbBucket = thumbBucket
                )?.let { snapshotHolder.latest = it }
            }
        } catch (c: kotlinx.coroutines.CancellationException) {
            if (activeTransition?.id == prep.id) {
                snapshotHolder.latest = null
                activeTransition = null
            }
            throw c
        }
    }

    LaunchedEffect(snapshotKey, gridState, items, packed, columns, viewportSize.width, loader, thumbBucket) {
        snapshotFlow {
            // 活跃滚动/过渡/刷新期直接短路，避免每帧重复读取 layoutInfo 与 items.peek
            if (gridState.isScrollInProgress || activeTransition != null || items.loadState.refresh is LoadState.Loading) {
                return@snapshotFlow null
            }
            val info = gridState.layoutInfo
            val first = info.visibleItemsInfo.firstOrNull()?.index ?: -1
            val last = info.visibleItemsInfo.lastOrNull()?.index ?: -1
            val cnt = items.itemCount
            var headKey: String? = null
            var tailKey: String? = null
            if (first >= 0 && last >= first && cnt > 0 && packed.packedRowCount > 0) {
                val lo = first.coerceIn(0, packed.packedRowCount - 1)
                val hi = last.coerceIn(lo, packed.packedRowCount - 1)
                for (r in lo..hi) {
                    if (!packed.isHeader(r)) {
                        val sp = packed.mediaRowStartPos(r)
                        if (sp in 0 until cnt) headKey = items.peek(sp)?.key
                        break
                    }
                }
                for (r in hi downTo lo) {
                    if (!packed.isHeader(r)) {
                        val sp = packed.mediaRowStartPos(r)
                        if (sp in 0 until cnt) tailKey = items.peek(sp)?.key
                        break
                    }
                }
            }
            SnapshotCaptureSignal(
                scrolling = false,
                first = first,
                last = last,
                itemCount = cnt,
                totalItemsCount = info.totalItemsCount,
                headKey = headKey,
                tailKey = tailKey,
                refreshLoading = false,
                transitionActive = false
            )
        }.distinctUntilChanged().collect { sig ->
            if (sig == null) return@collect
            if (packed.isEmpty || items.itemCount == 0) {
                if (activeTransition == null && snapshotHolder.pendingId <= snapshotHolder.handledId) {
                    snapshotHolder.latest = null
                }
                return@collect
            }
            if (sig.scrolling || sig.transitionActive || sig.refreshLoading) return@collect
            if (activeTransition != null || snapshotHolder.pendingId > snapshotHolder.handledId) return@collect
            withFrameNanos { }
            if (gridState.isScrollInProgress ||
                activeTransition != null ||
                snapshotHolder.pendingId > snapshotHolder.handledId ||
                items.loadState.refresh is LoadState.Loading
            ) {
                return@collect
            }
            if (packed.isEmpty || items.itemCount == 0) {
                snapshotHolder.latest = null
                return@collect
            }
            val info = gridState.layoutInfo
            if (info.totalItemsCount != packed.packedRowCount || items.itemCount != packed.layout.total) return@collect
            captureTimelineViewport(
                layoutInfo = info,
                packed = packed,
                items = items,
                columns = columns,
                rowHeightPx = rowHeightPx,
                gapPx = gapPx,
                startPadPx = startPadPx,
                loader = loader,
                thumbBucket = thumbBucket
            )?.let { snapshotHolder.latest = it }
        }
    }

    // 【仅调试版】版面变化（同步增删）后 1.5 秒内记录首个可见条目，确认网格按 key 停在原位
    if (AppLog.verbose) {
        LaunchedEffect(packed) {
            kotlinx.coroutines.withTimeoutOrNull(1500) {
                snapshotFlow {
                    val first = gridState.layoutInfo.visibleItemsInfo.firstOrNull()
                    Triple(gridState.firstVisibleItemIndex, first?.key, items.itemCount)
                }.distinctUntilChanged().collect { (i, k, n) ->
                    AppLog.d("[Grid] after-layout first=$i key=$k packedRows=${packed.packedRowCount} cols=$columns itemCount=$n")
                }
            }
        }
    }

    Box(modifier.fillMaxSize().onSizeChanged { viewportSize = it }) {
        if (layout.isEmpty && effectiveTransition == null) {
            Box(Modifier.fillMaxSize().padding(contentPadding)) { emptyContent() }
        } else {
            if (!layout.isEmpty) {
                com.agallary.ui.theme.ReportGlassScrolling(gridState)
                LaunchedEffect(gridState) {
                    var reported = false
                    try {
                        snapshotFlow { gridState.isScrollInProgress }
                            .distinctUntilChanged()
                            .collect { scrolling ->
                                if (scrolling && !reported) {
                                    ActiveLoadCoordinator.beginScrolling()
                                    reported = true
                                } else if (!scrolling && reported) {
                                    ActiveLoadCoordinator.endScrolling()
                                    reported = false
                                }
                            }
                    } finally {
                        if (reported) ActiveLoadCoordinator.endScrolling()
                    }
                }
                LazyVerticalGrid(
                    columns = GridCells.Fixed(1),
                    state = gridState,
                    contentPadding = contentPadding,
                    verticalArrangement = Arrangement.spacedBy(cellGap),
                    modifier = Modifier
                        .fillMaxSize()
                        .then(pinchModifier)
                        .graphicsLayer {
                            alpha = if (effectiveTransition != null) 0f else 1f
                        }
                ) {
                    items(
                        count = packed.packedRowCount,
                        key = { packedRow ->
                            if (packed.isHeader(packedRow)) {
                                packed.layout.headerKey(packed.groupIndexOfPackedRow(packedRow))
                            } else {
                                val sp = packed.mediaRowStartPos(packedRow)
                                val firstKey = if (sp in 0 until items.itemCount) items.peek(sp)?.key else null
                                if (firstKey != null) "mr-$firstKey" else "mp-$packedRow"
                            }
                        },
                        contentType = { packedRow -> if (packed.isHeader(packedRow)) "header" else "media_row" }
                    ) { packedRow ->
                        if (packed.isHeader(packedRow)) {
                            val k = packed.groupIndexOfPackedRow(packedRow)
                            val label = remember(layout, k) { layout.headerLabel(k) }
                            DayHeader(label, layout.counts[k])
                        } else {
                            val startPos = packed.mediaRowStartPos(packedRow)
                            val rowCount = packed.mediaRowCount(packedRow)
                            // 每行只发首/尾两次 Paging 加载提示（替代原先 12 次），覆盖跨页边界且极低主线程开销
                            val totalItems = items.itemCount
                            if (startPos in 0 until totalItems) items[startPos]
                            if (rowCount > 1 && startPos + rowCount - 1 in 0 until totalItems) {
                                items[startPos + rowCount - 1]
                            }
                            TimelineMediaRow(
                                packedRow = packedRow,
                                startPos = startPos,
                                rowCount = rowCount,
                                columns = columns,
                                compact = compact,
                                rowHeight = rowHeightDp,
                                cellGap = cellGap,
                                items = items,
                                selection = selection,
                                loader = loader,
                                thumbBucket = thumbBucket,
                                rowTick = rowRedraws.stateFor(packedRow),
                                paints = rowPaints,
                                cellColors = rowCellColors,
                                onOpen = latestOnOpen,
                                onSelectClick = latestOnSelectClick
                            )
                        }
                    }
                }
            }
            if (effectiveTransition != null) {
                TimelineDeleteTransitionOverlay(
                    transition = effectiveTransition,
                    compact = compact,
                    loader = loader,
                    thumbBucket = thumbBucket,
                    paints = rowPaints,
                    colors = rowCellColors,
                    textMeasurer = textMeasurer,
                    typography = typography,
                    onSurface = scheme.onSurface,
                    onSurfaceVariant = scheme.onSurfaceVariant,
                    modifier = Modifier
                        .fillMaxSize()
                        .clipToBounds()
                        .then(pinchModifier)
                )
            }
        }

        ScrubChip(chipLabel, chipY, contentPadding.calculateTopPadding() + 12.dp, Modifier.align(Alignment.TopEnd))

        val canScrollTimeline by remember(gridState, packed.packedRowCount) {
            derivedStateOf {
                FastScrollerMath.shouldShowScroller(
                    canScrollForward = gridState.canScrollForward,
                    canScrollBackward = gridState.canScrollBackward,
                    totalItems = packed.packedRowCount
                )
            }
        }
        if (canScrollTimeline) {
            val yearMarks = remember(packed) { packed.yearMarks().toImmutableList() }
            FastScroller(
                rowCount = packed.packedRowCount,
                yearMarks = yearMarks,
                labelAt = { r -> packed.scrubLabel(r) },
                gridState = gridState,
                onScrub = { label, y ->
                    chipLabel = label
                    chipY = y
                    chipTick++
                },
                // 滚动条留在两栏之间（内容本身会从玻璃栏位下面经过）
                modifier = Modifier
                    .align(Alignment.CenterEnd)
                    .fillMaxHeight()
                    .padding(
                        top = contentPadding.calculateTopPadding() + 12.dp,
                        bottom = contentPadding.calculateBottomPadding() + 12.dp
                    )
                    .width(24.dp)
            )
        }
    }
}

@Composable
private fun DayHeader(entry: GridEntry.Header, modifier: Modifier = Modifier) =
    DayHeader(entry.label, entry.count, modifier)

internal fun buildDayHeaderAnnotatedString(
    label: String,
    count: Int,
    typography: androidx.compose.material3.Typography,
    countColor: Color
) = buildAnnotatedString {
    withStyle(SpanStyle(fontWeight = FontWeight.SemiBold)) { append(label) }
    withStyle(
        typography.labelMedium.tabular().toSpanStyle().copy(
            color = countColor.copy(alpha = 0.85f),
            fontWeight = FontWeight.Medium
        )
    ) {
        append("  $count")
    }
}

/**
 * 日期组头：一个 Text（AnnotatedString 两段样式），不再是 Row + 两个 Text。
 * 12000 张的库有 2000 多个日期组，甩动时组头和格子一样要现场组合/测量，少两个布局节点、一次文字排版。
 */
@Composable
private fun DayHeader(label: String, count: Int, modifier: Modifier = Modifier) {
    val typography = MaterialTheme.typography
    val countColor = MaterialTheme.colorScheme.onSurfaceVariant
    val text = remember(label, count, typography, countColor) {
        buildDayHeaderAnnotatedString(label, count, typography, countColor)
    }
    Text(
        text = text,
        style = typography.titleMedium,
        maxLines = 1,
        modifier = modifier
            .fillMaxWidth()
            .padding(start = 14.dp, top = 18.dp, bottom = 9.dp)
    )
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
    thumbSize: Int = 420,
    /** 9–12 列高密度紧凑模式：缩小角标与勾选圆点，音频仅显示居中音符 */
    compact: Boolean = false
) {
    // 需求 #21：音频不发起任何缩略图加载请求，直接绘制美观的音频符号占位格
    if (item.isAudio) {
        AudioMediaCell(
            item = item,
            selection = selection,
            onClick = onClick,
            onLongClick = onLongClick,
            modifier = modifier,
            compact = compact
        )
        return
    }
    val selected by remember(selection, item.key) {
        derivedStateOf { selection.map.containsKey(item.key) }
    }
    val thumb = rememberCellThumb(item, thumbSize)
    val scheme = MaterialTheme.colorScheme
    val placeholder = scheme.surfaceVariant
    val dotColor = scheme.primary
    val fallbackBgTop = scheme.primaryContainer.copy(alpha = 0.36f)
    val fallbackBgBottom = scheme.surfaceVariant.copy(alpha = 0.94f)
    val fallbackIconColor = scheme.primary
    val favorite = item.isFavorite
    val isVideo = item.isVideo
    val latestClick by rememberUpdatedState(onClick)
    val latestLongClick by rememberUpdatedState(onLongClick)
    val reduce = LocalGlass.current.reduceMotion
    // 仅在多选激活时启用内缩动画，常规滚动零 Animatable 分配
    val selInsetScale = if (selection.active) {
        androidx.compose.animation.core.animateFloatAsState(
            targetValue = if (selected) 0.90f else 1f,
            animationSpec = if (reduce) Motion.standard(Motion.REDUCE) else Motion.tactileSpring(),
            label = "cellSelScale"
        ).value
    } else 1f
    Box(
        modifier = modifier
            .aspectRatio(1f)
            .background(if (selection.active && selected) scheme.primaryContainer.copy(alpha = 0.25f) else Color.Transparent)
            .graphicsLayer {
                if (selInsetScale != 1f) {
                    scaleX = selInsetScale
                    scaleY = selInsetScale
                    clip = true
                    shape = SelectedCellShape
                }
            }
            // 缩略图、占位底色、无缩略图视频/伪装音频兜底符号、收藏点都在这一个绘制块里画：
            // 状态到达只让本格重画，不重组、不重新测量
            .drawWithCache {
                val bmp = thumb.bitmap?.takeIf { !it.isRecycled }?.asImageBitmap()
                val failed = thumb.failed
                val audioOnly = thumb.audioOnly
                var src = IntOffset.Zero
                var srcSize = IntSize.Zero
                if (bmp != null) {
                    // 居中裁剪（等价于 ContentScale.Crop）
                    val scale = max(size.width / bmp.width, size.height / bmp.height)
                    val w = (size.width / scale).roundToInt().coerceIn(1, bmp.width)
                    val h = (size.height / scale).roundToInt().coerceIn(1, bmp.height)
                    src = IntOffset((bmp.width - w) / 2, (bmp.height - h) / 2)
                    srcSize = IntSize(w, h)
                }
                val dst = IntSize(size.width.roundToInt(), size.height.roundToInt())
                val dotR = (if (compact) 2.dp else 3.dp).toPx()
                val dotInset = (if (compact) 2.dp else 4.dp).toPx()
                val dotCenter = Offset(size.width - dotInset - dotR, dotInset + dotR)
                val fallbackGradient = if (bmp == null && failed) {
                    Brush.linearGradient(
                        colors = listOf(fallbackBgTop, fallbackBgBottom),
                        start = Offset.Zero,
                        end = Offset(size.width, size.height)
                    )
                } else null
                val cx = size.width / 2f
                val cy = size.height / 2f
                val badgeR = (size.minDimension * 0.22f).coerceIn(12.dp.toPx(), 24.dp.toPx())
                val playPath = if (bmp == null && failed && isVideo && !audioOnly) {
                    val tri = badgeR * 0.56f
                    Path().apply {
                        moveTo(cx - tri * 0.45f, cy - tri * 0.72f)
                        lineTo(cx + tri * 0.85f, cy)
                        lineTo(cx - tri * 0.45f, cy + tri * 0.72f)
                        close()
                    }
                } else null
                val strokeW = 1.5.dp.toPx()
                onDrawBehind {
                    if (bmp != null) {
                        drawImage(bmp, src, srcSize, IntOffset.Zero, dst)
                    } else if (failed && fallbackGradient != null) {
                        drawRect(fallbackGradient)
                        drawCircle(fallbackIconColor.copy(alpha = 0.16f), badgeR, Offset(cx, cy))
                        drawCircle(fallbackIconColor.copy(alpha = 0.45f), badgeR, Offset(cx, cy), style = Stroke(strokeW))
                        if (audioOnly) {
                            // 无视频轨的纯音频伪装容器：绘制音符符号
                            val headR = badgeR * 0.26f
                            val headCenter = Offset(cx - headR * 0.45f, cy + badgeR * 0.25f)
                            drawCircle(fallbackIconColor, headR, headCenter)
                            val stemX = headCenter.x + headR * 0.85f
                            val stemTopY = cy - badgeR * 0.42f
                            drawLine(fallbackIconColor, Offset(stemX, headCenter.y), Offset(stemX, stemTopY), strokeW * 1.4f, cap = StrokeCap.Round)
                            drawLine(
                                fallbackIconColor,
                                Offset(stemX, stemTopY),
                                Offset(stemX + badgeR * 0.36f, stemTopY + badgeR * 0.18f),
                                strokeW * 1.6f,
                                cap = StrokeCap.Round
                            )
                        } else if (playPath != null) {
                            // 解码器不支持的视频（如 x86_64 无 VVC 解码器）：绘制精致视频播放图标而非死灰块
                            drawPath(playPath, color = fallbackIconColor)
                        }
                    } else {
                        drawRect(placeholder)
                    }
                    if (favorite) drawCircle(dotColor, dotR, dotCenter)
                }
            }
            // 轻量手势：一个 pointerInput 代替 combinedClickable（后者每格带焦点/悬停/按键/涟漪等一串节点）
            .pointerInput(selection) {
                // 选择模式下长按 = 点按（与旧 clickable 一致：长按松手也算一次点击，切换选中）
                detectTapGestures(
                    onLongPress = { if (selection.active) latestClick() else latestLongClick() },
                    onTap = { latestClick() }
                )
            }
            .semantics {
                contentDescription = item.name
                onClick { latestClick(); true }
                onLongClick { if (selection.active) latestClick() else latestLongClick(); true }
            }
    ) {
        if (item.isVideo) {
            if (compact) {
                // 9–12 列高密度紧凑模式：极简微型播放角标，避免时长文字撑破小格子
                Box(
                    modifier = Modifier
                        .align(Alignment.BottomEnd)
                        .padding(2.dp)
                        .size(14.dp)
                        .clip(CircleShape)
                        .background(Color.Black.copy(alpha = 0.55f)),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(Icons.Default.PlayArrow, null, tint = Color.White, modifier = Modifier.size(10.dp))
                }
            } else {
                Row(
                    modifier = Modifier
                        .align(Alignment.BottomEnd)
                        .padding(5.dp)
                        .clip(CircleShape)
                        .background(Color(0x9E0A0E12))
                        .padding(horizontal = 6.dp, vertical = 2.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(Icons.Default.PlayArrow, null, tint = Color.White, modifier = Modifier.size(11.dp))
                    Text(
                        text = Fmt.duration(item.durationMs),
                        style = MaterialTheme.typography.labelSmall.tabular(),
                        color = Color.White,
                        fontSize = 10.sp,
                        maxLines = 1
                    )
                }
            }
        }

        if (selection.active) {
            SelectionMarks(selected, compact = compact)
        }
    }
}

/**
 * 音频专用格子（需求 #21 + R4-3 紧凑模式）：不解码缩略图，绘制柔和渐变底色 + 居中音符符号；
 * 常规列数附带文件名与时长，9–12 列紧凑模式仅保留居中清晰音符图标。
 */
@Composable
private fun AudioMediaCell(
    item: MediaItem,
    selection: SelectionController,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
    modifier: Modifier = Modifier,
    compact: Boolean = false
) {
    val selected by remember(selection, item.key) {
        derivedStateOf { selection.map.containsKey(item.key) }
    }
    val scheme = MaterialTheme.colorScheme
    val dotColor = scheme.primary
    val favorite = item.isFavorite
    val latestClick by rememberUpdatedState(onClick)
    val latestLongClick by rememberUpdatedState(onLongClick)
    val displayTitle = remember(item.name) { item.name.substringBeforeLast('.', item.name) }
    val bgTop = scheme.primaryContainer.copy(alpha = 0.42f)
    val bgBottom = scheme.surfaceVariant.copy(alpha = 0.92f)
    Box(
        modifier = modifier
            .aspectRatio(1f)
            .drawWithCache {
                val gradient = Brush.linearGradient(
                    colors = listOf(bgTop, bgBottom),
                    start = Offset.Zero,
                    end = Offset(size.width, size.height)
                )
                val dotR = (if (compact) 2.dp else 3.dp).toPx()
                val dotInset = (if (compact) 2.dp else 4.dp).toPx()
                val dotCenter = Offset(size.width - dotInset - dotR, dotInset + dotR)
                onDrawBehind {
                    drawRect(gradient)
                    if (favorite) drawCircle(dotColor, dotR, dotCenter)
                }
            }
            .pointerInput(selection) {
                detectTapGestures(
                    onLongPress = { if (selection.active) latestClick() else latestLongClick() },
                    onTap = { latestClick() }
                )
            }
            .semantics {
                contentDescription = item.name
                onClick { latestClick(); true }
                onLongClick { if (selection.active) latestClick() else latestLongClick(); true }
            }
    ) {
        if (compact) {
            Box(
                modifier = Modifier
                    .align(Alignment.Center)
                    .size(22.dp)
                    .clip(CircleShape)
                    .background(scheme.primary.copy(alpha = 0.16f)),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = AppIcons.MusicNote,
                    contentDescription = null,
                    tint = scheme.primary,
                    modifier = Modifier.size(14.dp)
                )
            }
        } else {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(horizontal = 6.dp, vertical = 6.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center
            ) {
                Box(
                    modifier = Modifier
                        .size(34.dp)
                        .clip(CircleShape)
                        .background(scheme.primary.copy(alpha = 0.16f)),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = AppIcons.MusicNote,
                        contentDescription = null,
                        tint = scheme.primary,
                        modifier = Modifier.size(20.dp)
                    )
                }
                Spacer(Modifier.height(4.dp))
                Text(
                    text = displayTitle,
                    color = scheme.onSurface,
                    fontSize = 10.sp,
                    lineHeight = 12.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            if (item.durationMs > 0L) {
                Row(
                    modifier = Modifier
                        .align(Alignment.BottomEnd)
                        .padding(4.dp)
                        .clip(RoundedCornerShape(4.dp))
                        .background(Color.Black.copy(alpha = 0.50f))
                        .padding(horizontal = 4.dp, vertical = 1.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = Fmt.duration(item.durationMs),
                        color = Color.White,
                        fontSize = 9.sp,
                        maxLines = 1
                    )
                }
            }
        }
        if (selection.active) {
            SelectionMarks(selected, compact = compact)
        }
    }
}

/**
 * 多选标记：选中时蓝绿遮罩淡入、勾选圆点弹出。只在多选模式下组合（不在普通滚动的热路径上）；
 * animateFloatAsState 首次组合直接取目标值，滚动中新出现的格子不会播动画。
 */
@Composable
private fun androidx.compose.foundation.layout.BoxScope.SelectionMarks(
    selected: Boolean,
    compact: Boolean = false
) {
    val scheme = MaterialTheme.colorScheme
    val reduce = LocalGlass.current.reduceMotion
    val p by androidx.compose.animation.core.animateFloatAsState(
        if (selected) 1f else 0f,
        if (reduce) Motion.standard(Motion.SHORT) else Motion.pop(),
        label = "selected"
    )
    val badgePadding = if (compact) 2.dp else 6.dp
    val badgeSize = if (compact) 14.dp else 22.dp
    val borderWidth = if (compact) 1.dp else 1.5.dp
    val iconSize = if (compact) 10.dp else 15.dp
    Box(
        Modifier
            .fillMaxSize()
            .graphicsLayer { alpha = p.coerceIn(0f, 1f) }
            .background(scheme.primary.copy(alpha = 0.28f))
    )
    Box(
        // 左上角：右上角是快速滚动条的位置（右列格子的勾会被拇指压住/点到滚动条上），也避开收藏点
        modifier = Modifier
            .align(Alignment.TopStart)
            .padding(badgePadding)
            .size(badgeSize)
            .clip(CircleShape)
            .background(Color.Black.copy(alpha = 0.30f))
            .border(borderWidth, Color.White.copy(alpha = 0.9f), CircleShape),
        contentAlignment = Alignment.Center
    ) {
        Box(
            Modifier
                .fillMaxSize()
                .graphicsLayer {
                    scaleX = p
                    scaleY = p
                    alpha = p.coerceIn(0f, 1f)
                }
                .background(scheme.primary, CircleShape),
            contentAlignment = Alignment.Center
        ) {
            Icon(Icons.Default.Check, null, tint = scheme.onPrimary, modifier = Modifier.size(iconSize))
        }
    }
}
