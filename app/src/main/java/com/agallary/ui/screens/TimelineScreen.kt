package com.agallary.ui.screens

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.paging.compose.collectAsLazyPagingItems
import com.agallary.R
import com.agallary.data.GridColumnPolicy
import com.agallary.data.MediaItem
import com.agallary.data.PackedTimelineLayout
import com.agallary.data.TimelineLayout
import com.agallary.ui.GalleryViewModel
import com.agallary.ui.SelectionController
import com.agallary.ui.TimelineState
import com.agallary.ui.components.EmptyState
import com.agallary.ui.components.MediaGrid
import com.agallary.ui.components.PinchColumnMath
import com.agallary.ui.components.TimelineGrid
import com.agallary.ui.theme.Motion
import com.agallary.util.AppLog
import com.agallary.util.Thumbnails
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.roundToInt

/**
 * 时间轴（第四轮 R4-3 / R4-5 / R4-6）：
 * · 支持 3–12 列，9–12 列自动按月分组（`2026年11月  N`），3–8 列按天分组；
 * · 双指捏合实时视觉跟手缩放（绘制阶段读 graphicsLayer 零重组）、锚点保位（跨 8↔9 天/月边界不乱跳）、
 *   单次捏合可连续跨多档、松手无弹跳阻尼弹簧归位并延迟一次落盘 DataStore，彻底消除卡顿感；
 * · 支持 R4-6 跨未加载页的索引闭区间范围多选。
 */
@Composable
fun TimelineScreen(
    vm: GalleryViewModel,
    selection: SelectionController,
    columns: Int,
    onOpen: (List<MediaItem>, Int) -> Unit,
    /** 索引版面下的打开：带绝对位置与总数，查看器从索引按位置翻页 */
    onOpenIndexed: (position: Int, item: MediaItem, total: Int) -> Unit,
    gridState: LazyGridState = rememberLazyGridState(),
    /** 栏位压在内容上方：顶/底栏高度作为网格的 contentPadding */
    contentPadding: PaddingValues = PaddingValues(2.dp),
    /** 双指缩放进行中通知上层暂停主页 HorizontalPager 横滑，防止手势打架 */
    onPinchingChange: (Boolean) -> Unit = {},
    /** 顶层查看器仍在遮挡时间轴时，暂缓开始删除动画直到查看器开始退场 */
    isOccluded: Boolean = false
) {
    val state by vm.timelineState.collectAsStateWithLifecycle()
    val filter by vm.timelineFilter.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    val readyTotal = (state as? TimelineState.Ready)?.layout?.total
    LaunchedEffect(state::class, readyTotal) {
        AppLog.i("[Timeline] state=${state::class.simpleName} total=${readyTotal ?: -1} filter=$filter")
    }

    val latestOnOpenIndexed by rememberUpdatedState(onOpenIndexed)
    val latestOnOpen by rememberUpdatedState(onOpen)
    val latestOnPinchingChange by rememberUpdatedState(onPinchingChange)

    val haptics = LocalHapticFeedback.current
    val lifecycleOwner = LocalLifecycleOwner.current

    // 息屏亮屏 / 切后台返回恢复：触发轻量可见行重检，把 onTrimMemory 驱逐的缩略图瞬时从本地盘拉回
    DisposableEffect(lifecycleOwner) {
        var pausedOrStopped = false
        val obs = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_PAUSE, Lifecycle.Event.ON_STOP -> pausedOrStopped = true
                Lifecycle.Event.ON_RESUME -> {
                    if (pausedOrStopped) {
                        pausedOrStopped = false
                        Thumbnails.requestVisibleReload("timeline_on_resume")
                    }
                }
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(obs)
        onDispose { lifecycleOwner.lifecycle.removeObserver(obs) }
    }

    // 查看器退出返回时间轴：若查看器解码大图期间 LRU 驱逐了网格缩略图，退场瞬间自动补齐可见行
    var wasOccluded by remember { mutableStateOf(isOccluded) }
    LaunchedEffect(isOccluded) {
        if (wasOccluded && !isOccluded) {
            Thumbnails.requestVisibleReload("viewer_exit")
        }
        wasOccluded = isOccluded
    }

    val prefs by vm.prefs.collectAsStateWithLifecycle()
    val config = LocalConfiguration.current
    val isLandscape = GridColumnPolicy.isLandscape(config.orientation, config.screenWidthDp, config.screenHeightDp)
    val minCols = GridColumnPolicy.detailMin(isLandscape)
    val maxCols = GridColumnPolicy.detailMax(isLandscape)
    val resolvedColumns = GridColumnPolicy.resolveDetailColumns(
        portraitColumns = columns,
        landscapeOverride = prefs.landscapeGridColumns,
        isLandscape = isLandscape
    )
    val latestIsLandscape by rememberUpdatedState(isLandscape)
    val latestMinCols by rememberUpdatedState(minCols)
    val latestMaxCols by rememberUpdatedState(maxCols)

    // 内存实时列数（R6-1：双指手势期间单次阈值触发，绝不随手指连跳；横屏 6..24 / 竖屏 3..12）
    var displayColumns by remember { mutableIntStateOf(resolvedColumns) }
    var pinching by remember { mutableStateOf(false) }
    var committedVisual by remember { mutableStateOf(false) }

    // 绘制期读取的视觉缩放与过渡透明度（未提交前橡皮筋跟手，提交后 280ms 非线性缓动落位）
    var livePinchScale by remember { mutableFloatStateOf(1f) }
    val settleScale = remember { Animatable(1f) }
    val settleAlpha = remember { Animatable(1f) }
    var pinchPivotX by remember { mutableFloatStateOf(0.5f) }
    var pinchPivotY by remember { mutableFloatStateOf(0.35f) }

    // 供手势中捕获当前锚点照片绝对位置（跨 8↔9 / 17↔18 天/月与行打包列数切换时锁定同一张照片位置）
    val currentBaseLayout = (state as? TimelineState.Ready)?.layout
    val groupByMonth = GridColumnPolicy.shouldGroupByMonth(displayColumns, isLandscape)
    val effectiveLayout = remember(currentBaseLayout, groupByMonth) {
        currentBaseLayout?.groupBy(groupByMonth)
    }
    val effectivePacked = remember(effectiveLayout, displayColumns) {
        effectiveLayout?.packedFor(displayColumns)
    }
    val latestEffectivePacked by rememberUpdatedState(effectivePacked)
    val latestDisplayColumns by rememberUpdatedState(displayColumns)

    // 追踪按天↔按月与任意列数切换（双指缩放、旋转横竖屏或设置页改列数均锚定当前可见照片位置）
    var pendingAnchorPos by remember { mutableIntStateOf(-1) }

    fun captureViewportAnchorPos(packed: PackedTimelineLayout?): Int {
        if (packed == null || packed.isEmpty) return -1
        val visible = gridState.layoutInfo.visibleItemsInfo
        if (visible.isEmpty()) return -1
        // 取视口中上方第一个真实媒体行的起始照片绝对位置（跳过组头，若全为组头则取组首位置）
        val midIdx = (visible.size / 3).coerceIn(0, visible.lastIndex)
        for (i in midIdx..visible.lastIndex) {
            val pos = packed.mediaRowStartPos(visible[i].index)
            if (pos >= 0) return pos
        }
        for (i in midIdx - 1 downTo 0) {
            val pos = packed.mediaRowStartPos(visible[i].index)
            if (pos >= 0) return pos
        }
        return packed.positionOfPackedRow(visible[midIdx].index)
    }

    LaunchedEffect(resolvedColumns, minCols, maxCols) {
        val next = resolvedColumns.coerceIn(minCols, maxCols)
        if ((!pinching || displayColumns !in minCols..maxCols) && next != displayColumns) {
            val anchor = captureViewportAnchorPos(effectivePacked)
            if (anchor >= 0) pendingAnchorPos = anchor
            displayColumns = next
        }
    }

    LaunchedEffect(displayColumns, effectivePacked, isLandscape) {
        val nowMonth = GridColumnPolicy.shouldGroupByMonth(displayColumns, isLandscape)
        val packed = effectivePacked
        if (packed != null && pendingAnchorPos >= 0) {
            val targetRow = packed.packedRowOfPosition(pendingAnchorPos)
            AppLog.i(
                "[Pinch] 对齐锚点 landscape=$isLandscape columns=$displayColumns byMonth=$nowMonth " +
                    "anchorPos=$pendingAnchorPos -> packedRow=$targetRow"
            )
            gridState.scrollToItem(targetRow)
            pendingAnchorPos = -1
        }
    }

    // 仅加在 LazyVerticalGrid 上（不缩放右侧 FastScroller），且只在绘制阶段读状态零重组；remember 保持 Modifier 引用稳定
    val pinchVisualModifier = remember {
        Modifier.graphicsLayer {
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
    }

    Box(
        Modifier
            .fillMaxSize()
            .pointerInput(Unit) {
                // R6-1 小米相册式单次阈值触发 + 非线性动画切列：
                // 1) 手势中绝不连续改列，仅对网格施加 0.90..1.10 柔和橡皮筋预览；
                // 2) 同时跨过倍率(>=1.32 / <=0.76)与物理指距增量(>=40dp)时，本次手势仅提交 1 次 ±1 列，
                //    并触发 280ms EmphasizedDecelerate 非线性过渡动画与锚点保位；
                // 3) 未达阈值松手则无弹跳弹簧回弹，零切列；已提交后在全部手指抬起前绝不二次触发。
                val deadzonePx = 16.dp.toPx()
                val minSpanDeltaPx = 40.dp.toPx()

                awaitEachGesture {
                    awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                    var multi = false
                    var startCols = latestDisplayColumns
                    var anchorPos = -1
                    var gestureStartSpan = 0f
                    var deadzoneCleared = false
                    var gestureCommitted = false
                    var prevPointerCount = 0
                    var maxAbsSpanDelta = 0f

                    do {
                        val event = awaitPointerEvent(PointerEventPass.Initial)
                        val changes = event.changes
                        // 零分配遍历触点：单指 120Hz 滚动期间彻底避免每帧 filter 分配 ArrayList
                        var count = 0
                        var idx0 = -1
                        var idx1 = -1
                        for (i in changes.indices) {
                            if (changes[i].pressed) {
                                if (count == 0) idx0 = i
                                else if (count == 1) idx1 = i
                                count++
                            }
                        }
                        if (count >= 2) {
                            val p0 = changes[idx0].position
                            val p1 = changes[idx1].position
                            val currentSpan = hypot(p1.x - p0.x, p1.y - p0.y)

                            if (!multi) {
                                multi = true
                                pinching = true
                                committedVisual = false
                                latestOnPinchingChange(true)
                                startCols = latestDisplayColumns
                                anchorPos = captureViewportAnchorPos(latestEffectivePacked)
                                gestureStartSpan = currentSpan
                                deadzoneCleared = false
                                gestureCommitted = false
                                maxAbsSpanDelta = 0f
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
                                // 手指数变化时平滑重同步基准，避免假跳变
                                gestureStartSpan = currentSpan
                            }

                            val spanDelta = currentSpan - gestureStartSpan
                            val absSpanDelta = abs(spanDelta)
                            if (absSpanDelta > maxAbsSpanDelta) {
                                maxAbsSpanDelta = absSpanDelta
                            }

                            if (!gestureCommitted) {
                                if (!deadzoneCleared && absSpanDelta >= deadzonePx) {
                                    deadzoneCleared = true
                                }
                                val safeBase = gestureStartSpan.coerceAtLeast(1f)
                                val ratio = (currentSpan / safeBase).coerceIn(0.25f, 4f)
                                val curCols = latestDisplayColumns
                                val curMin = latestMinCols
                                val curMax = latestMaxCols

                                livePinchScale = PinchColumnMath.computeRubberBandScale(
                                    ratio = ratio,
                                    currentColumns = curCols,
                                    minColumns = curMin,
                                    maxColumns = curMax,
                                    deadzoneCleared = deadzoneCleared
                                )

                                if (deadzoneCleared) {
                                    // 单次手势阈值提交：跨过倍率 + 物理指距后立即切 ±1 列并锁死本轮手势
                                    val target = PinchColumnMath.resolveCommitTarget(
                                        ratio = ratio,
                                        absSpanDeltaPx = absSpanDelta,
                                        minSpanDeltaPx = minSpanDeltaPx,
                                        currentColumns = curCols,
                                        minColumns = curMin,
                                        maxColumns = curMax
                                    )
                                    if (target != null) {
                                        val zoomIn = target < curCols
                                        gestureCommitted = true
                                        committedVisual = true
                                        livePinchScale = 1f
                                        if (anchorPos >= 0) pendingAnchorPos = anchorPos
                                        displayColumns = target
                                        if (latestIsLandscape) {
                                            vm.setLandscapeGridColumns(target)
                                        } else {
                                            vm.setGridColumns(target)
                                        }
                                        haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                                        AppLog.i(
                                            "[Pinch] commit landscape=$latestIsLandscape $curCols->$target " +
                                                "ratio=${"%.2f".format(java.util.Locale.US, ratio)} " +
                                                "spanDeltaPx=${spanDelta.roundToInt()} anchorPos=$anchorPos"
                                        )
                                        // 舒展非线性缓动过渡动画（顺势缩放 0.93/1.07 + 轻微淡入 0.86→1f，480ms SmoothDecelerate）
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
                            // 捏合结束错峰抬手期间消费余留单指事件，防止误触发列表惯性滚动
                            event.changes.forEach { it.consume() }
                        }
                        prevPointerCount = count
                    } while (event.changes.any { it.pressed })

                    if (multi) {
                        val endScale = livePinchScale
                        pinching = false
                        latestOnPinchingChange(false)
                        livePinchScale = 1f
                        val finalCols = latestDisplayColumns
                        if (gestureCommitted) {
                            AppLog.i(
                                "[Pinch] end cols=$startCols->$finalCols committed=true " +
                                    "maxSpanDeltaPx=${maxAbsSpanDelta.roundToInt()}"
                            )
                        } else {
                            AppLog.i(
                                "[Pinch] cancel cols=$startCols maxSpanDeltaPx=${maxAbsSpanDelta.roundToInt()}"
                            )
                            // 未达阈值松手：温柔高阻尼弹簧回弹至 1f，不切列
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
    ) {
        when (val st = state) {
            is TimelineState.Ready -> {
                val items = vm.timeline.collectAsLazyPagingItems()
                if (!firstContentFrameLogged && ((items.itemCount > 0 && items.peek(0) != null) || st.layout.total == 0)) {
                    LaunchedEffect(Unit) {
                        androidx.compose.runtime.withFrameNanos { }
                        if (firstContentFrameLogged) return@LaunchedEffect
                        firstContentFrameLogged = true
                        val since = android.os.SystemClock.elapsedRealtime() - android.os.Process.getStartElapsedRealtime()
                        AppLog.i(
                            "[Index] first content frame +${since}ms since process start (total=${st.layout.total})"
                        )
                        vm.onFirstContentFrame()
                    }
                }
                val latestItems by rememberUpdatedState(items)
                val openCb = remember {
                    { pos: Int, item: MediaItem -> latestOnOpenIndexed(pos, item, latestItems.itemCount) }
                }
                val emptyContentCb: @Composable () -> Unit = remember(vm) { { EmptyContent(vm) } }
                // R4-6：时间轴索引跨页范围连选（即使跨越几千张未加载照片，也能 10ms 闭区间精准全选）
                val selectCb: (Int, MediaItem) -> Unit = remember(selection, vm) {
                    { pos, item ->
                        if (selection.rangeMode) {
                            val anchorPosHint = selection.rangeAnchorPosition
                            val anchorKey = selection.rangeAnchorKey
                            scope.launch {
                                val startPos = anchorPosHint
                                    ?: anchorKey?.let { vm.timelinePositionOfKey(it) }
                                if (startPos != null) {
                                    val range = vm.timelineRange(startPos, pos)
                                    selection.selectRange(range, endItem = item, endPosition = pos)
                                    AppLog.i(
                                        "[Select] 时间轴范围多选 pos=$startPos..$pos 命中=${range.size} 总已选=${selection.count}"
                                    )
                                } else {
                                    selection.exitRangeMode()
                                    selection.toggle(item, position = pos)
                                }
                            }
                        } else {
                            selection.toggle(item, position = pos)
                        }
                    }
                }
                val baseHolder = remember(st.filter) { LayoutHolder() }
                val syncedBase = when {
                    baseHolder.shown == null || items.itemCount == st.layout.total || items.itemCount == 0 ->
                        st.layout.also { baseHolder.shown = it }
                    else -> baseHolder.shown!!
                }
                LaunchedEffect(items.itemCount, st.layout.version, st.layout.total) {
                    if (items.itemCount == st.layout.total) {
                        vm.reportTimelineSynced(st.layout.version)
                    }
                }
                val shownLayout = remember(syncedBase, groupByMonth) {
                    syncedBase.groupBy(groupByMonth)
                }
                TimelineGrid(
                    items = items,
                    layout = shownLayout,
                    columns = displayColumns,
                    selection = selection,
                    onOpen = openCb,
                    onSelectClick = selectCb,
                    pinchModifier = pinchVisualModifier,
                    gridState = gridState,
                    contentPadding = contentPadding,
                    fastScrollThreshold = 40,
                    snapshotKey = st.filter.toString(),
                    isOccluded = isOccluded,
                    emptyContent = emptyContentCb
                )
            }
            is TimelineState.NoIndex -> {
                val items = vm.timelineFallback.collectAsLazyPagingItems()
                val list = items.itemSnapshotList.items
                LaunchedEffect(list) { vm.lastTimelineSnapshot = list }
                val latestList by rememberUpdatedState(list)
                val openCb = remember { { i: Int -> latestOnOpen(latestList, i) } }
                val selectCb = remember(selection) {
                    { i: Int, item: MediaItem ->
                        selection.handleListClick(latestList, i, item, scene = "timeline-fallback")
                    }
                }
                MediaGrid(
                    items = items,
                    columns = displayColumns,
                    selection = selection,
                    onOpen = openCb,
                    onSelectClick = selectCb,
                    pinchModifier = pinchVisualModifier,
                    groupByMonth = groupByMonth,
                    gridState = gridState,
                    contentPadding = contentPadding,
                    fastScrollThreshold = 40,
                    emptyContent = { EmptyContent(vm) }
                )
            }
            TimelineState.Loading -> Unit
        }
    }
}

private var firstContentFrameLogged = false

/** 当前网格正在用的基础按天版面（普通对象，不触发重组） */
private class LayoutHolder {
    var shown: TimelineLayout? = null
}

@Composable
private fun EmptyContent(vm: GalleryViewModel) {
    EmptyState(
        title = stringResource(R.string.empty_timeline_title),
        subtitle = stringResource(R.string.empty_timeline_subtitle),
        actionLabel = stringResource(R.string.action_refresh),
        onAction = { vm.refresh() }
    )
}
