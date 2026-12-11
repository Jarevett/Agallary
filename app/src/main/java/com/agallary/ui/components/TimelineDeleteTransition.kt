package com.agallary.ui.components

import android.graphics.Bitmap
import android.graphics.Path as AndroidPath
import android.graphics.Rect as AndroidRect
import android.graphics.RectF as AndroidRectF
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.AnimationVector1D
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.drawText
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.paging.compose.LazyPagingItems
import coil3.ImageLoader
import com.agallary.data.MediaItem
import com.agallary.data.PackedTimelineLayout
import com.agallary.ui.theme.Motion
import com.agallary.util.AppLog
import com.agallary.util.GridThumbBatchLoader
import com.agallary.util.Thumbnails
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.roundToInt
@Stable
internal class CapturedCell(
    val key: String,
    val item: MediaItem,
    val pos: Int,
    val packedRow: Int,
    val col: Int,
    val left: Float,
    val top: Float,
    val width: Float,
    val height: Float,
    val cachedBitmap: Bitmap?
)

@Stable
internal class CapturedHeader(
    val key: String,
    val label: String,
    val count: Int,
    val packedRow: Int,
    val groupStartPos: Int,
    val left: Float,
    val top: Float,
    val width: Float,
    val height: Float
)

@Stable
internal class CapturedTimelineViewport(
    val totalItems: Int,
    val columns: Int,
    val groupByMonth: Boolean,
    val viewportW: Int,
    val viewportH: Int,
    val rowHeightPx: Float,
    val cellGapPx: Float,
    val cells: LinkedHashMap<String, CapturedCell>,
    val headers: LinkedHashMap<String, CapturedHeader>,
    val minPos: Int,
    val maxPos: Int,
    val bottomY: Float
)

@Stable
internal class TimelineSnapshotHolder {
    var latest: CapturedTimelineViewport? = null
    var pendingId: Long = 0L
    var handledId: Long = 0L
    var lastSnapshotKey: String = ""
}

@Stable
internal class AnimatedCell(
    val key: String,
    val item: MediaItem,
    val pos: Int,
    val packedRow: Int,
    val col: Int,
    val fromLeft: Float,
    val fromTop: Float,
    val toLeft: Float,
    val toTop: Float,
    val cellW: Float,
    val cellH: Float,
    val fromAlpha: Float,
    val toAlpha: Float,
    val fromScale: Float,
    val toScale: Float,
    val cachedBmp: Bitmap?,
    val isDeleted: Boolean
)

@Stable
internal class AnimatedHeader(
    val key: String,
    val label: String,
    val count: Int,
    val packedRow: Int,
    val groupStartPos: Int,
    val layoutResult: TextLayoutResult,
    val left: Float,
    val fromTop: Float,
    val toTop: Float,
    val width: Float,
    val height: Float,
    val fromAlpha: Float,
    val toAlpha: Float
)

@Stable
internal sealed interface TimelineDeleteTransition {
    val id: Long
    val oldSnapshot: CapturedTimelineViewport

    class Preparing(
        override val id: Long,
        override val oldSnapshot: CapturedTimelineViewport,
        val newPacked: PackedTimelineLayout,
        val newTotal: Int,
        val columns: Int
    ) : TimelineDeleteTransition

    class Running(
        override val id: Long,
        override val oldSnapshot: CapturedTimelineViewport,
        val newPacked: PackedTimelineLayout,
        val newTotal: Int,
        val columns: Int,
        val cells: List<AnimatedCell>,
        val headers: List<AnimatedHeader>,
        val movedCount: Int,
        val wrappedCount: Int,
        val enteredCount: Int,
        val deletedVisCount: Int,
        val headersMovedCount: Int,
        val headersRemovedCount: Int,
        val moveAnim: Animatable<Float, AnimationVector1D>,
        val exitAnim: Animatable<Float, AnimationVector1D>,
        val isNoop: Boolean
    ) : TimelineDeleteTransition {
        var frameCount: Int = 0

        fun captureCurrentSnapshot(): CapturedTimelineViewport {
            val t = moveAnim.value.coerceIn(0f, 1f)
            val snapCells = LinkedHashMap<String, CapturedCell>(cells.size)
            val snapHeaders = LinkedHashMap<String, CapturedHeader>(headers.size)
            var minP = Int.MAX_VALUE
            var maxP = Int.MIN_VALUE
            var botY = 0f
            for (c in cells) {
                if (c.isDeleted) continue
                val curL = c.fromLeft + (c.toLeft - c.fromLeft) * t
                val curT = c.fromTop + (c.toTop - c.fromTop) * t
                snapCells[c.key] = CapturedCell(
                    key = c.key,
                    item = c.item,
                    pos = c.pos,
                    packedRow = c.packedRow,
                    col = c.col,
                    left = curL,
                    top = curT,
                    width = c.cellW,
                    height = c.cellH,
                    cachedBitmap = c.cachedBmp
                )
                if (c.pos < minP) minP = c.pos
                if (c.pos > maxP) maxP = c.pos
                if (curT + c.cellH > botY) botY = curT + c.cellH
            }
            for (h in headers) {
                if (h.toAlpha <= 0f) continue
                val curT = h.fromTop + (h.toTop - h.fromTop) * t
                snapHeaders[h.key] = CapturedHeader(
                    key = h.key,
                    label = h.label,
                    count = h.count,
                    packedRow = h.packedRow,
                    groupStartPos = h.groupStartPos,
                    left = h.left,
                    top = curT,
                    width = h.width,
                    height = h.height
                )
                if (curT + h.height > botY) botY = curT + h.height
            }
            return CapturedTimelineViewport(
                totalItems = newTotal,
                columns = columns,
                groupByMonth = newPacked.layout.groupByMonth,
                viewportW = oldSnapshot.viewportW,
                viewportH = oldSnapshot.viewportH,
                rowHeightPx = oldSnapshot.rowHeightPx,
                cellGapPx = oldSnapshot.cellGapPx,
                cells = snapCells,
                headers = snapHeaders,
                minPos = if (minP == Int.MAX_VALUE) 0 else minP,
                maxPos = if (maxP == Int.MIN_VALUE) 0 else maxP,
                bottomY = botY.coerceAtLeast(oldSnapshot.bottomY)
            )
        }
    }
}

internal fun captureTimelineViewport(
    layoutInfo: androidx.compose.foundation.lazy.grid.LazyGridLayoutInfo,
    packed: PackedTimelineLayout,
    items: LazyPagingItems<MediaItem>,
    columns: Int,
    rowHeightPx: Float,
    gapPx: Float,
    startPadPx: Float,
    loader: ImageLoader,
    thumbBucket: Int
): CapturedTimelineViewport? {
    val visible = layoutInfo.visibleItemsInfo
    val cnt = items.itemCount
    if (visible.isEmpty() || packed.isEmpty || cnt <= 0) return null
    val beforePad = layoutInfo.beforeContentPadding.toFloat()
    val cells = LinkedHashMap<String, CapturedCell>(visible.size * columns)
    val headers = LinkedHashMap<String, CapturedHeader>(8)
    var minPos = Int.MAX_VALUE
    var maxPos = Int.MIN_VALUE
    var bottomY = 0f

    for (vi in visible) {
        val r = vi.index
        if (r !in 0 until packed.packedRowCount) continue
        val rowLeft = startPadPx + vi.offset.x.toFloat()
        val rowTop = vi.offset.y.toFloat() + beforePad
        val rowW = vi.size.width.toFloat()
        val rowH = vi.size.height.toFloat()
        bottomY = max(bottomY, rowTop + rowH)
        if (packed.isHeader(r)) {
            val g = packed.groupIndexOfPackedRow(r)
            val hk = packed.layout.headerKey(g)
            headers[hk] = CapturedHeader(
                key = hk,
                label = packed.layout.headerLabel(g),
                count = packed.layout.counts[g],
                packedRow = r,
                groupStartPos = packed.layout.startPos[g],
                left = rowLeft,
                top = rowTop,
                width = rowW,
                height = rowH
            )
        } else {
            val startPos = packed.mediaRowStartPos(r)
            val rowCnt = packed.mediaRowCount(r)
            if (startPos < 0 || rowCnt <= 0) continue
            val cellF = (rowW - gapPx * (columns - 1)) / columns
            val stride = cellF + gapPx
            for (c in 0 until rowCnt) {
                val pos = startPos + c
                if (pos !in 0 until cnt) break
                val item = items.peek(pos) ?: continue
                val bmp = if (!item.isAudio) {
                    GridThumbBatchLoader.peekMemory(loader, Thumbnails.cacheKey(item, thumbBucket))
                } else null
                cells[item.key] = CapturedCell(
                    key = item.key,
                    item = item,
                    pos = pos,
                    packedRow = r,
                    col = c,
                    left = rowLeft + c * stride,
                    top = rowTop,
                    width = cellF,
                    height = rowH,
                    cachedBitmap = bmp
                )
                if (pos < minPos) minPos = pos
                if (pos > maxPos) maxPos = pos
            }
        }
    }
    if (cells.isEmpty()) return null
    return CapturedTimelineViewport(
        totalItems = packed.layout.total,
        columns = columns,
        groupByMonth = packed.layout.groupByMonth,
        viewportW = layoutInfo.viewportSize.width,
        viewportH = layoutInfo.viewportSize.height,
        rowHeightPx = rowHeightPx,
        cellGapPx = gapPx,
        cells = cells,
        headers = headers,
        minPos = if (minPos == Int.MAX_VALUE) 0 else minPos,
        maxPos = if (maxPos == Int.MIN_VALUE) 0 else maxPos,
        bottomY = bottomY
    )
}

internal fun shouldStartDeleteTransition(
    old: CapturedTimelineViewport?,
    newPacked: PackedTimelineLayout,
    newItemCount: Int,
    columns: Int,
    viewportW: Int,
    isScrolling: Boolean,
    items: LazyPagingItems<MediaItem>
): Boolean {
    if (old == null) return false
    val newTotal = newPacked.layout.total
    if (old.totalItems <= newTotal) return false
    if (old.columns != columns || old.groupByMonth != newPacked.layout.groupByMonth) return false
    if (viewportW <= 0 || old.viewportW != viewportW) return false
    if (isScrolling) return false
    if (old.cells.isEmpty()) return false
    if (newPacked.isEmpty) return true
    if (newItemCount == 0) return false
    val lo = (old.minPos - columns * 4).coerceIn(0, newItemCount - 1)
    val hi = (old.maxPos + columns * 4).coerceIn(lo, newItemCount - 1)
    var anyLoaded = false
    for (p in lo..hi) {
        val k = items.peek(p)?.key ?: continue
        anyLoaded = true
        if (k in old.cells) return true
    }
    if (!anyLoaded) return true
    return (old.totalItems - newTotal) >= old.cells.size
}

internal fun buildTimelineDeleteRunningPlan(
    prep: TimelineDeleteTransition.Preparing,
    layoutInfo: androidx.compose.foundation.lazy.grid.LazyGridLayoutInfo,
    items: LazyPagingItems<MediaItem>,
    columns: Int,
    rowHeightPx: Float,
    gapPx: Float,
    startPadPx: Float,
    loader: ImageLoader,
    thumbBucket: Int,
    textMeasurer: TextMeasurer,
    typography: androidx.compose.material3.Typography,
    onSurface: Color,
    onSurfaceVariant: Color,
    density: Density
): TimelineDeleteTransition.Running {
    val oldSnap = prep.oldSnapshot
    val newPacked = prep.newPacked
    val newSnap = if (newPacked.isEmpty) null else captureTimelineViewport(
        layoutInfo = layoutInfo,
        packed = newPacked,
        items = items,
        columns = columns,
        rowHeightPx = rowHeightPx,
        gapPx = gapPx,
        startPadPx = startPadPx,
        loader = loader,
        thumbBucket = thumbBucket
    )
    val newCells = newSnap?.cells ?: LinkedHashMap()
    val newHeaders = newSnap?.headers ?: LinkedHashMap()
    val cnt = items.itemCount
    val marginMin = if (newSnap != null) (newSnap.minPos - columns * 3).coerceAtLeast(0) else 0
    val marginMax = if (newSnap != null) (newSnap.maxPos + columns * 3).coerceAtMost(cnt - 1) else (minOf(cnt - 1, columns * 6))
    val survivingOffscreen = HashSet<String>()
    if (cnt > 0 && marginMin <= marginMax) {
        for (p in marginMin..marginMax) {
            val k = items.peek(p)?.key ?: continue
            if (k !in newCells) survivingOffscreen.add(k)
        }
    }

    val animCells = ArrayList<AnimatedCell>(oldSnap.cells.size + newCells.size)
    var movedCount = 0
    var wrappedCount = 0
    var enteredCount = 0
    var deletedVisCount = 0
    var minSurvivingNewTop = Float.POSITIVE_INFINITY
    var maxDownShift = 0f
    val rowStridePx = rowHeightPx + gapPx

    for ((key, oldCell) in oldSnap.cells) {
        val newCell = newCells[key]
        if (newCell != null) {
            if (newCell.top < minSurvivingNewTop) minSurvivingNewTop = newCell.top
            if (newCell.top > oldCell.top + 0.5f) {
                maxDownShift = max(maxDownShift, newCell.top - oldCell.top)
            }
            val dx = abs(newCell.left - oldCell.left)
            val dy = abs(newCell.top - oldCell.top)
            if (dx > 0.5f || dy > 0.5f) movedCount++
            if (newCell.packedRow != oldCell.packedRow || (newCell.top < oldCell.top - 1f && newCell.left > oldCell.left + 1f)) {
                wrappedCount++
            }
            animCells += AnimatedCell(
                key = key,
                item = newCell.item,
                pos = newCell.pos,
                packedRow = newCell.packedRow,
                col = newCell.col,
                fromLeft = oldCell.left,
                fromTop = oldCell.top,
                toLeft = newCell.left,
                toTop = newCell.top,
                cellW = newCell.width,
                cellH = newCell.height,
                fromAlpha = 1f,
                toAlpha = 1f,
                fromScale = 1f,
                toScale = 1f,
                cachedBmp = newCell.cachedBitmap ?: oldCell.cachedBitmap,
                isDeleted = false
            )
        } else if (key !in survivingOffscreen) {
            deletedVisCount++
            animCells += AnimatedCell(
                key = key,
                item = oldCell.item,
                pos = oldCell.pos,
                packedRow = oldCell.packedRow,
                col = oldCell.col,
                fromLeft = oldCell.left,
                fromTop = oldCell.top,
                toLeft = oldCell.left,
                toTop = oldCell.top,
                cellW = oldCell.width,
                cellH = oldCell.height,
                fromAlpha = 1f,
                toAlpha = 0f,
                fromScale = 1f,
                toScale = 0.80f,
                cachedBmp = oldCell.cachedBitmap,
                isDeleted = true
            )
        }
    }

    for ((key, newCell) in newCells) {
        if (key in oldSnap.cells) continue
        enteredCount++
        val fromTop = if (newCell.pos < oldSnap.minPos) {
            minOf(newCell.top - rowStridePx, newCell.top - maxDownShift)
        } else {
            max(oldSnap.bottomY + gapPx, newCell.top + rowStridePx)
        }
        animCells += AnimatedCell(
            key = key,
            item = newCell.item,
            pos = newCell.pos,
            packedRow = newCell.packedRow,
            col = newCell.col,
            fromLeft = newCell.left,
            fromTop = fromTop,
            toLeft = newCell.left,
            toTop = newCell.top,
            cellW = newCell.width,
            cellH = newCell.height,
            fromAlpha = 0f,
            toAlpha = 1f,
            fromScale = 1f,
            toScale = 1f,
            cachedBmp = newCell.cachedBitmap,
            isDeleted = false
        )
    }

    val padStartPx = with(density) { 14.dp.toPx() }
    val headerBaseStyle = typography.titleMedium.copy(color = onSurface)
    fun measureHeader(label: String, count: Int, width: Float): TextLayoutResult {
        val maxW = (width - padStartPx * 2f).roundToInt().coerceAtLeast(1)
        val annotated = buildDayHeaderAnnotatedString(label, count, typography, onSurfaceVariant)
        return textMeasurer.measure(
            text = annotated,
            style = headerBaseStyle,
            maxLines = 1,
            softWrap = false,
            constraints = Constraints(maxWidth = maxW)
        )
    }

    val animHeaders = ArrayList<AnimatedHeader>(oldSnap.headers.size + newHeaders.size)
    var headersMovedCount = 0
    var headersRemovedCount = 0

    for ((hk, oldH) in oldSnap.headers) {
        val newH = newHeaders[hk]
        if (newH != null) {
            if (newH.top < minSurvivingNewTop) minSurvivingNewTop = newH.top
            if (newH.top > oldH.top + 0.5f) {
                maxDownShift = max(maxDownShift, newH.top - oldH.top)
            }
            if (abs(newH.top - oldH.top) > 0.5f) headersMovedCount++
            animHeaders += AnimatedHeader(
                key = hk,
                label = newH.label,
                count = newH.count,
                packedRow = newH.packedRow,
                groupStartPos = newH.groupStartPos,
                layoutResult = measureHeader(newH.label, newH.count, newH.width),
                left = newH.left,
                fromTop = oldH.top,
                toTop = newH.top,
                width = newH.width,
                height = newH.height,
                fromAlpha = 1f,
                toAlpha = 1f
            )
        } else {
            headersRemovedCount++
            animHeaders += AnimatedHeader(
                key = hk,
                label = oldH.label,
                count = oldH.count,
                packedRow = oldH.packedRow,
                groupStartPos = oldH.groupStartPos,
                layoutResult = measureHeader(oldH.label, oldH.count, oldH.width),
                left = oldH.left,
                fromTop = oldH.top,
                toTop = oldH.top,
                width = oldH.width,
                height = oldH.height,
                fromAlpha = 1f,
                toAlpha = 0f
            )
        }
    }

    var headersEnteredAbove = 0
    var headersEnteredBelow = 0
    for ((hk, newH) in newHeaders) {
        if (hk in oldSnap.headers) continue
        val enteredFromAbove = newH.groupStartPos < oldSnap.minPos ||
            (minSurvivingNewTop < Float.POSITIVE_INFINITY && newH.top < minSurvivingNewTop) ||
            (newH.groupStartPos == oldSnap.minPos && maxDownShift > 0.5f && newH.top < oldSnap.viewportH * 0.5f)
        val fromTop = if (enteredFromAbove) {
            headersEnteredAbove++
            minOf(newH.top - rowStridePx, newH.top - maxDownShift)
        } else {
            headersEnteredBelow++
            max(oldSnap.bottomY, newH.top + rowStridePx)
        }
        if (abs(newH.top - fromTop) > 0.5f) headersMovedCount++
        animHeaders += AnimatedHeader(
            key = hk,
            label = newH.label,
            count = newH.count,
            packedRow = newH.packedRow,
            groupStartPos = newH.groupStartPos,
            layoutResult = measureHeader(newH.label, newH.count, newH.width),
            left = newH.left,
            fromTop = fromTop,
            toTop = newH.top,
            width = newH.width,
            height = newH.height,
            fromAlpha = 0f,
            toAlpha = 1f
        )
    }
    if (headersEnteredAbove > 0 || headersEnteredBelow > 0) {
        AppLog.i("[Anim] timeline_delete headers_entered above=$headersEnteredAbove below=$headersEnteredBelow")
    }

    val isNoop = movedCount == 0 &&
        deletedVisCount == 0 &&
        enteredCount == 0 &&
        headersMovedCount == 0 &&
        headersRemovedCount == 0

    return TimelineDeleteTransition.Running(
        id = prep.id,
        oldSnapshot = oldSnap,
        newPacked = newPacked,
        newTotal = prep.newTotal,
        columns = columns,
        cells = animCells,
        headers = animHeaders,
        movedCount = movedCount,
        wrappedCount = wrappedCount,
        enteredCount = enteredCount,
        deletedVisCount = deletedVisCount,
        headersMovedCount = headersMovedCount,
        headersRemovedCount = headersRemovedCount,
        moveAnim = Animatable(0f),
        exitAnim = Animatable(0f),
        isNoop = isNoop
    )
}

@Composable
internal fun TimelineDeleteTransitionOverlay(
    transition: TimelineDeleteTransition,
    compact: Boolean,
    loader: ImageLoader,
    thumbBucket: Int,
    paints: RowDrawPaints,
    colors: RowCellColors,
    textMeasurer: TextMeasurer,
    typography: androidx.compose.material3.Typography,
    onSurface: Color,
    onSurfaceVariant: Color,
    modifier: Modifier = Modifier
) {
    val density = LocalDensity.current
    val srcRect = remember { AndroidRect() }
    val dstRect = remember { AndroidRect() }
    val dstRectF = remember { AndroidRectF() }
    val scratchPath = remember { AndroidPath() }
    val padStartPx = with(density) { 14.dp.toPx() }
    val padTopPx = with(density) { 18.dp.toPx() }

    val prepHeaderLayouts = remember(transition.id, transition is TimelineDeleteTransition.Preparing) {
        if (transition is TimelineDeleteTransition.Preparing) {
            val style = typography.titleMedium.copy(color = onSurface)
            transition.oldSnapshot.headers.values.map { h ->
                val maxW = (h.width - padStartPx * 2f).roundToInt().coerceAtLeast(1)
                val annotated = buildDayHeaderAnnotatedString(h.label, h.count, typography, onSurfaceVariant)
                val res = textMeasurer.measure(
                    text = annotated,
                    style = style,
                    maxLines = 1,
                    softWrap = false,
                    constraints = Constraints(maxWidth = maxW)
                )
                h to res
            }
        } else emptyList()
    }

    Canvas(modifier = modifier) {
        when (transition) {
            is TimelineDeleteTransition.Preparing -> {
                for ((h, layoutRes) in prepHeaderLayouts) {
                    drawText(
                        textLayoutResult = layoutRes,
                        topLeft = Offset(h.left + padStartPx, h.top + padTopPx)
                    )
                }
                drawIntoCanvas { canvas ->
                    val nc = canvas.nativeCanvas
                    for (c in transition.oldSnapshot.cells.values) {
                        drawTimelineMediaCell(
                            nc = nc,
                            item = c.item,
                            left = c.left,
                            top = c.top,
                            cellF = c.width,
                            cellH = c.height,
                            compact = compact,
                            selMap = null,
                            loader = loader,
                            thumbBucket = thumbBucket,
                            paints = paints,
                            colors = colors,
                            density = density,
                            srcRect = srcRect,
                            dstRect = dstRect,
                            dstRectF = dstRectF,
                            scratchPath = scratchPath,
                            preFetchedBmp = c.cachedBitmap
                        )
                    }
                }
            }
            is TimelineDeleteTransition.Running -> {
                val t = transition.moveAnim.value.coerceIn(0f, 1f)
                val e = transition.exitAnim.value.coerceIn(0f, 1f)
                transition.frameCount++

                for (h in transition.headers) {
                    val curTop = h.fromTop + (h.toTop - h.fromTop) * t
                    val hFrac = if (h.toAlpha < h.fromAlpha) e else t
                    val alpha = (h.fromAlpha + (h.toAlpha - h.fromAlpha) * hFrac).coerceIn(0f, 1f)
                    if (alpha > 0.01f) {
                        drawText(
                            textLayoutResult = h.layoutResult,
                            topLeft = Offset(h.left + padStartPx, curTop + padTopPx),
                            alpha = alpha
                        )
                    }
                }

                drawIntoCanvas { canvas ->
                    val nc = canvas.nativeCanvas
                    // 先画正在退出的被删格子，再画前移/进入格子，避免遮挡运动路径
                    for (c in transition.cells) {
                        if (!c.isDeleted) continue
                        val alpha = (c.fromAlpha + (c.toAlpha - c.fromAlpha) * e).coerceIn(0f, 1f)
                        val scale = c.fromScale + (c.toScale - c.fromScale) * e
                        drawTimelineMediaCell(
                            nc = nc,
                            item = c.item,
                            left = c.fromLeft,
                            top = c.fromTop,
                            cellF = c.cellW,
                            cellH = c.cellH,
                            compact = compact,
                            selMap = null,
                            loader = loader,
                            thumbBucket = thumbBucket,
                            paints = paints,
                            colors = colors,
                            density = density,
                            srcRect = srcRect,
                            dstRect = dstRect,
                            dstRectF = dstRectF,
                            scratchPath = scratchPath,
                            preFetchedBmp = c.cachedBmp,
                            alpha255 = (alpha * 255f).roundToInt(),
                            scale = scale
                        )
                    }
                    for (c in transition.cells) {
                        if (c.isDeleted) continue
                        val curLeft = c.fromLeft + (c.toLeft - c.fromLeft) * t
                        val curTop = c.fromTop + (c.toTop - c.fromTop) * t
                        val alpha = (c.fromAlpha + (c.toAlpha - c.fromAlpha) * t).coerceIn(0f, 1f)
                        drawTimelineMediaCell(
                            nc = nc,
                            item = c.item,
                            left = curLeft,
                            top = curTop,
                            cellF = c.cellW,
                            cellH = c.cellH,
                            compact = compact,
                            selMap = null,
                            loader = loader,
                            thumbBucket = thumbBucket,
                            paints = paints,
                            colors = colors,
                            density = density,
                            srcRect = srcRect,
                            dstRect = dstRect,
                            dstRectF = dstRectF,
                            scratchPath = scratchPath,
                            preFetchedBmp = c.cachedBmp,
                            alpha255 = (alpha * 255f).roundToInt()
                        )
                    }
                }
            }
        }
    }
}
