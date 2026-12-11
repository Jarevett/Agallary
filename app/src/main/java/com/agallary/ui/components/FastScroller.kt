package com.agallary.ui.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.PointerInputScope
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.paging.LoadState
import com.agallary.ui.theme.ImmutableList
import com.agallary.ui.theme.LocalGlass
import com.agallary.ui.theme.LocalGlassScrubHost
import com.agallary.ui.theme.Motion
import com.agallary.ui.theme.glassPill
import com.agallary.ui.theme.tabular
import com.agallary.util.AppLog
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.launch
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * 快速滚动条旁的年份/月份气泡：
 * - 在 GlassScaffold 内时，通过 [LocalGlassScrubHost] 渲染在 `glassSource(haze)` 外部的兄弟覆盖层上，
 *   应用真正的 `Modifier.glassSurface(haze)` 实时毛玻璃；
 * - 无宿主时回退为网格内的 `glassPill` 气泡。
 */
@Composable
internal fun ScrubChip(label: String, y: Float, top: Dp, modifier: Modifier) {
    val density = LocalDensity.current
    val scrubHost = LocalGlassScrubHost.current
    if (scrubHost != null) {
        val ownerId = remember { Any() }
        val anchorTopRight = remember { floatArrayOf(0f, 0f) }
        val topPx = with(density) { top.toPx() }
        Box(
            modifier
                .size(0.dp)
                .onGloballyPositioned { coords ->
                    val rc = scrubHost.rootCoords
                    val local = if (rc != null && rc.isAttached && coords.isAttached) {
                        runCatching { rc.localPositionOf(coords, Offset.Zero) }.getOrNull()
                    } else null
                    if (local != null) {
                        anchorTopRight[0] = local.x
                        anchorTopRight[1] = local.y
                    } else {
                        val win = coords.positionInWindow()
                        anchorTopRight[0] = win.x - scrubHost.rootOrigin.x
                        anchorTopRight[1] = win.y - scrubHost.rootOrigin.y
                    }
                    if (Snapshot.withoutReadObservation { scrubHost.ownerId } === ownerId) {
                        scrubHost.anchorRightX = anchorTopRight[0]
                        scrubHost.anchorY = anchorTopRight[1] + topPx + y.coerceAtLeast(0f)
                    }
                }
        )
        SideEffect {
            if (label.isNotBlank()) {
                scrubHost.ownerId = ownerId
                scrubHost.anchorRightX = anchorTopRight[0]
                scrubHost.anchorY = anchorTopRight[1] + topPx + y.coerceAtLeast(0f)
                if (Snapshot.withoutReadObservation { scrubHost.label } != label) {
                    scrubHost.label = label
                }
            } else if (Snapshot.withoutReadObservation { scrubHost.ownerId } === ownerId) {
                if (Snapshot.withoutReadObservation { scrubHost.label }.isNotEmpty()) {
                    scrubHost.label = ""
                }
            }
        }
        DisposableEffect(scrubHost, ownerId) {
            onDispose {
                if (Snapshot.withoutReadObservation { scrubHost.ownerId } === ownerId) {
                    scrubHost.label = ""
                    scrubHost.ownerId = null
                }
            }
        }
        return
    }

    val last = remember { arrayOf("") }
    if (label.isNotBlank()) last[0] = label
    val reduce = LocalGlass.current.reduceMotion
    val originX = if (LocalLayoutDirection.current == LayoutDirection.Rtl) 0f else 1f
    AnimatedVisibility(
        visible = label.isNotBlank(),
        enter = Motion.pillEnter(reduce, TransformOrigin(originX, 0.5f)),
        exit = Motion.pillExit(reduce, TransformOrigin(originX, 0.5f)),
        modifier = modifier.offset {
            IntOffset(
                x = -with(density) { 58.dp.roundToPx() },
                y = y.roundToInt().coerceAtLeast(0) + with(density) { top.roundToPx() } -
                    with(density) { 19.dp.roundToPx() }
            )
        },
        label = "scrubChip"
    ) {
        Text(
            last[0],
            color = MaterialTheme.colorScheme.onSurface,
            style = MaterialTheme.typography.labelLarge.tabular().copy(fontWeight = FontWeight.SemiBold),
            maxLines = 1,
            softWrap = false,
            modifier = Modifier
                .shadow(8.dp, CircleShape)
                .glassPill(CircleShape)
                .padding(horizontal = 16.dp, vertical = 9.dp)
        )
    }
}

@Stable
internal data class PrefetchSignal(
    val first: Int,
    val last: Int,
    val total: Int,
    val itemCount: Int,
    val append: LoadState
)

/**
 * 快速滚动条纯算法辅助（2.3.0，纯 JVM 可单测）：
 * 1. 只要内容超出视口（可向前或向后滚动）即显示滑块与滚动条，彻底移除固定条数阈值限制；
 * 2. 兼容「略微超出屏幕（如 15–40 张）」与「数万张长列表」的平滑进度换算与双向拖动定位。
 */
internal object FastScrollerMath {
    fun shouldShowScroller(
        canScrollForward: Boolean,
        canScrollBackward: Boolean,
        totalItems: Int
    ): Boolean = totalItems > 0 && (canScrollForward || canScrollBackward)

    fun computeThumbHeight(
        usableTrackPx: Float,
        visibleItemCount: Int,
        totalItemCount: Int,
        minThumbPx: Float
    ): Float {
        val safeUsable = usableTrackPx.coerceAtLeast(1f)
        val tot = totalItemCount.coerceAtLeast(1)
        val vis = visibleItemCount.coerceIn(1, tot)
        // 略微超出屏幕时限制滑块最大占比，确保滑块始终有清晰的上下拖动行程
        val maxThumb = (safeUsable * 0.72f).coerceAtLeast(minThumbPx).coerceAtMost(safeUsable)
        return max(minThumbPx, safeUsable * (vis.toFloat() / tot)).coerceAtMost(maxThumb)
    }

    fun computeProgress(
        firstVisibleIndex: Int,
        firstVisibleOffsetPx: Int,
        firstItemHeightPx: Int,
        itemsInFirstRow: Int,
        visibleItemCount: Int,
        totalItemCount: Int,
        canScrollForward: Boolean,
        canScrollBackward: Boolean
    ): Float {
        if (totalItemCount <= 0 || (!canScrollForward && !canScrollBackward)) return 0f
        if (!canScrollBackward) return 0f
        if (!canScrollForward) return 1f
        val maxStart = (totalItemCount - visibleItemCount).coerceAtLeast(1)
        val rowFraction = if (firstItemHeightPx > 0) {
            (firstVisibleOffsetPx.toFloat() / firstItemHeightPx.toFloat()).coerceIn(0f, 1f)
        } else 0f
        val effectiveIndex = firstVisibleIndex.toFloat() + rowFraction * itemsInFirstRow.coerceAtLeast(1)
        return (effectiveIndex / maxStart.toFloat()).coerceIn(0f, 1f)
    }

    /** 返回 (scrollTargetIndex, labelIndex) */
    fun computeScrubTarget(
        fraction: Float,
        totalItemCount: Int,
        visibleItemCount: Int
    ): Pair<Int, Int> {
        if (totalItemCount <= 1) return 0 to 0
        val f = fraction.coerceIn(0f, 1f)
        val labelIdx = (f * (totalItemCount - 1)).roundToInt().coerceIn(0, totalItemCount - 1)
        val scrollIdx = when {
            f <= 0f -> 0
            f >= 0.995f -> totalItemCount - 1
            else -> {
                val maxStart = (totalItemCount - visibleItemCount).coerceAtLeast(1)
                (f * maxStart).roundToInt().coerceIn(0, totalItemCount - 1)
            }
        }
        return scrollIdx to labelIdx
    }
}

/**
 * 快速滚动条：上下各缩减 10% 视觉轨道（居中占 80%），默认隐藏轨道仅保留滑块，
 * 触屏拖动时非线性淡入轨道并按帧跳转。
 */
@Composable
internal fun FastScroller(
    rowCount: Int,
    yearMarks: ImmutableList<Pair<Float, Int>>,
    labelAt: (Int) -> String,
    gridState: LazyGridState,
    modifier: Modifier = Modifier,
    onScrub: (String, Float) -> Unit = { _, _ -> }
) {
    val scope = rememberCoroutineScope()
    var trackH by remember { mutableIntStateOf(1) }
    var dragging by remember { mutableStateOf(false) }
    var frac by remember { mutableFloatStateOf(0f) }
    var targetIndex by remember { mutableIntStateOf(-1) }
    val latestCount by rememberUpdatedState(rowCount)
    val latestLabelAt by rememberUpdatedState(labelAt)
    val latestOnScrub by rememberUpdatedState(onScrub)

    val density = LocalDensity.current
    val minThumbPx = with(density) { 56.dp.toPx() }
    val railPx = with(density) { 4.dp.toPx() }
    val tickPx = with(density) { 7.dp.toPx() }
    val colors = MaterialTheme.colorScheme

    val railAlpha = remember { Animatable(0f) }
    LaunchedEffect(Unit) {
        snapshotFlow { dragging }.collectLatest { on ->
            railAlpha.animateTo(
                targetValue = if (on) 1f else 0f,
                animationSpec = if (on) Motion.smooth(Motion.SHORT) else Motion.exit(Motion.MEDIUM)
            )
        }
    }
    val thumbHitY = remember { floatArrayOf(0f) }
    val thumbHitH = remember { intArrayOf(0) }
    val slopPx = with(density) { 16.dp.toPx() }

    LaunchedEffect(gridState) {
        snapshotFlow { targetIndex }
            .filter { it >= 0 }
            .distinctUntilChanged()
            .collect { gridState.scrollToItem(it) }
    }

    fun trackInset(outerH: Float): Float = outerH * 0.10f
    fun usableTrackHeight(outerH: Float): Float = (outerH - trackInset(outerH) * 2f).coerceAtLeast(1f)

    fun thumbHeight(): Float {
        val usable = usableTrackHeight(trackH.toFloat())
        val info = gridState.layoutInfo
        return FastScrollerMath.computeThumbHeight(
            usableTrackPx = usable,
            visibleItemCount = info.visibleItemsInfo.size,
            totalItemCount = info.totalItemsCount.coerceAtLeast(latestCount),
            minThumbPx = minThumbPx
        )
    }

    fun progress(): Float {
        val info = gridState.layoutInfo
        val visItems = info.visibleItemsInfo
        val firstItem = visItems.firstOrNull()
        val firstY = firstItem?.offset?.y
        var itemsInFirstRow = 1
        if (firstY != null && visItems.size > 1) {
            itemsInFirstRow = 0
            for (vi in visItems) {
                if (vi.offset.y == firstY) itemsInFirstRow++ else break
            }
            if (itemsInFirstRow <= 0) itemsInFirstRow = 1
        }
        return FastScrollerMath.computeProgress(
            firstVisibleIndex = gridState.firstVisibleItemIndex,
            firstVisibleOffsetPx = gridState.firstVisibleItemScrollOffset,
            firstItemHeightPx = firstItem?.size?.height ?: 0,
            itemsInFirstRow = itemsInFirstRow,
            visibleItemCount = visItems.size,
            totalItemCount = info.totalItemsCount.coerceAtLeast(latestCount),
            canScrollForward = gridState.canScrollForward,
            canScrollBackward = gridState.canScrollBackward
        )
    }

    fun scrub(y: Float) {
        val n = latestCount
        if (n <= 0) return
        val outer = trackH.toFloat().coerceAtLeast(1f)
        val inset = trackInset(outer)
        val usable = usableTrackHeight(outer)
        val thumb = thumbHeight()
        val travel = (usable - thumb).coerceAtLeast(1f)
        frac = ((y - inset - thumb / 2f) / travel).coerceIn(0f, 1f)
        val visCount = gridState.layoutInfo.visibleItemsInfo.size
        val (scrollIdx, labelIdx) = FastScrollerMath.computeScrubTarget(frac, n, visCount)
        latestOnScrub(latestLabelAt(labelIdx), inset + frac * travel)
        targetIndex = scrollIdx
    }

    suspend fun PointerInputScope.scrubGesture(offsetY: () -> Float) {
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false)
            dragging = true
            scrub(down.position.y + offsetY())
            down.consume()
            if (AppLog.verbose) AppLog.d("[Scrub] down y=${down.position.y + offsetY()} off=${offsetY()}")
            var lastY = down.position.y + offsetY()
            var n = 0
            do {
                val event = awaitPointerEvent()
                val change = event.changes.firstOrNull() ?: break
                if (change.pressed) {
                    lastY = change.position.y + offsetY()
                    scrub(lastY)
                    change.consume()
                    n++
                } else if (event.type == PointerEventType.Release) {
                    lastY = change.position.y + offsetY()
                    scrub(lastY)
                    change.consume()
                }
            } while (event.changes.any { it.pressed })
            if (AppLog.verbose) AppLog.d("[Scrub] up lastY=$lastY moves=$n frac=$frac target=$targetIndex type=${currentEvent.type}")
            val last = targetIndex
            if (last >= 0) scope.launch { gridState.scrollToItem(last) }
            dragging = false
            targetIndex = -1
            val outer = trackH.toFloat().coerceAtLeast(1f)
            val inset = trackInset(outer)
            val travel = (usableTrackHeight(outer) - thumbHeight()).coerceAtLeast(1f)
            scope.launch { delay(650); latestOnScrub("", inset + frac * travel) }
        }
    }

    Box(
        modifier = modifier.onSizeChanged { trackH = it.height.coerceAtLeast(1) }
    ) {
        Box(
            Modifier
                .fillMaxWidth()
                .layout { measurable, c ->
                    val full = c.maxHeight
                    val outerF = full.toFloat().coerceAtLeast(1f)
                    val inset = trackInset(outerF)
                    val usable = usableTrackHeight(outerF)
                    val th = thumbHeight()
                    val top = inset + (usable - th) * (if (dragging) frac else progress())
                    val h = (th + 2 * slopPx).roundToInt().coerceIn(0, full)
                    val y = (top - slopPx).roundToInt().coerceIn(0, (full - h).coerceAtLeast(0))
                    val p = measurable.measure(Constraints.fixed(c.maxWidth, h))
                    layout(c.maxWidth, full) {
                        thumbHitY[0] = y.toFloat()
                        thumbHitH[0] = h
                        p.place(0, y)
                    }
                }
                .pointerInput(Unit) { scrubGesture { thumbHitY[0] } }
        )
        Canvas(Modifier.align(Alignment.Center).width(12.dp).fillMaxHeight()) {
            val cx = size.width / 2f
            val inset = trackInset(size.height)
            val usable = usableTrackHeight(size.height)
            val thumb = thumbHeight()
            val top = inset + (usable - thumb) * (if (dragging) frac else progress())
            val ra = railAlpha.value

            if (ra > 0.01f) yearMarks.forEach { (f, _) ->
                val y = inset + f * usable
                drawLine(
                    color = Color.Transparent,
                    start = Offset(cx - tickPx, y),
                    end = Offset(cx + tickPx, y),
                    strokeWidth = 1.dp.toPx()
                )
            }

            if (ra > 0.01f) drawRoundRect(
                color = colors.onSurface.copy(alpha = 0.14f * ra),
                topLeft = Offset(cx - railPx * 1.45f, inset),
                size = Size(railPx * 2.9f, usable),
                cornerRadius = CornerRadius(railPx * 1.45f)
            )

            val halfW = railPx * (0.95f + 0.35f * ra)
            drawRoundRect(
                color = (if (ra > 0.1f) colors.primary else colors.onSurface).copy(alpha = 0.22f + 0.14f * ra),
                topLeft = Offset(cx - halfW - 1.5.dp.toPx(), top - 1.5.dp.toPx()),
                size = Size(halfW * 2 + 3.dp.toPx(), thumb + 3.dp.toPx()),
                cornerRadius = CornerRadius(halfW + 1.5.dp.toPx())
            )
            drawRoundRect(
                color = if (ra > 0.35f) colors.primary.copy(alpha = 0.90f)
                else colors.onSurface.copy(alpha = 0.56f + 0.32f * ra),
                topLeft = Offset(cx - halfW, top),
                size = Size(halfW * 2, thumb),
                cornerRadius = CornerRadius(halfW)
            )
            drawRoundRect(
                color = Color.White.copy(alpha = 0.65f),
                topLeft = Offset(cx - halfW, top),
                size = Size(halfW * 2, thumb),
                cornerRadius = CornerRadius(halfW),
                style = Stroke(width = 0.85.dp.toPx())
            )
        }
    }
}
