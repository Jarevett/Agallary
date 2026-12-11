package com.agallary.ui.components

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Paint as AndroidPaint
import android.graphics.Path as AndroidPath
import android.graphics.Rect as AndroidRect
import android.graphics.RectF as AndroidRectF
import android.text.TextPaint
import android.text.TextUtils
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.MutableIntState
import androidx.compose.runtime.Stable
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.paging.compose.LazyPagingItems
import coil3.ImageLoader
import com.agallary.data.MediaItem
import com.agallary.data.thumbUri
import com.agallary.ui.SelectionController
import com.agallary.util.Fmt
import com.agallary.util.GridThumbBatchLoader
import com.agallary.util.ThumbnailFetcher
import com.agallary.util.Thumbnails
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.roundToInt
/** 顶层可见行批量加载信号（loadedCount 覆盖中间行 Paging 占位符解析，默认 -1 保持完全向后兼容） */
internal data class VisibleRowBatchSignal(
    val first: Int,
    val last: Int,
    val scrolling: Boolean,
    val itemCount: Int,
    val headKey: String?,
    val tailKey: String?,
    val loadedCount: Int = -1
)

/** 删除过渡视口快照捕获信号（覆盖 Paging 占位符解析与刷新态切换） */
internal data class SnapshotCaptureSignal(
    val scrolling: Boolean,
    val first: Int,
    val last: Int,
    val itemCount: Int,
    val totalItemsCount: Int,
    val headKey: String?,
    val tailKey: String?,
    val refreshLoading: Boolean,
    val transitionActive: Boolean
)

internal class RowThumbTask(
    val packedRow: Int,
    val item: MediaItem,
    val cacheKey: String
)

/** 按打包行号维护的重绘计数：某行缩略图就绪时仅触发该行 drawBehind 重绘，零重组、不惊动其他行 */
@Stable
internal class RowRedrawRegistry {
    private val ticks = java.util.concurrent.ConcurrentHashMap<Int, androidx.compose.runtime.MutableIntState>()

    fun stateFor(packedRow: Int): androidx.compose.runtime.MutableIntState =
        ticks.getOrPut(packedRow) { mutableIntStateOf(0) }

    fun notifyRow(packedRow: Int) {
        ticks[packedRow]?.let { it.intValue++ }
    }

    fun pruneOutside(keepMin: Int, keepMax: Int) {
        if (ticks.size <= 160) return
        val it = ticks.keys.iterator()
        while (it.hasNext()) {
            val k = it.next()
            if (k < keepMin || k > keepMax) it.remove()
        }
    }
}

/** 行绘制共享画笔与主题颜色（按密度与紧凑模式缓存一次，绘制期零 Paint 分配） */
@Stable
internal class RowDrawPaints(
    val bitmapPaint: AndroidPaint,
    val fillPaint: AndroidPaint,
    val strokePaint: AndroidPaint,
    val pillPaint: AndroidPaint,
    val badgeTextPaint: TextPaint,
    val audioTitlePaint: TextPaint,
    val videoDurationTextSizePx: Float,
    val audioDurationTextSizePx: Float,
    val videoDurCenterOffsetY: Float,
    val audioDurCenterOffsetY: Float,
    val dp1: Float,
    val dotR: Float,
    val dotInset: Float,
    val pad4: Float,
    val pad2: Float,
    val corner4: Float,
    val audioCircleR: Float,
    val audioTitleOffsetPx: Float,
    val audioDurPillH: Float,
    val failBadgeMinR: Float,
    val failBadgeMaxR: Float,
    val failStrokeW: Float,
    val videoCompactR: Float,
    val videoIconS: Float,
    val videoPillH: Float,
    val selPad: Float,
    val selR: Float,
    val selBorderW: Float,
    val selCheckW: Float
) {
    internal class MeasuredDuration(
        val text: String,
        val videoWidthPx: Float,
        val audioWidthPx: Float
    )

    private val durCache = android.util.LruCache<Long, MeasuredDuration>(160)
    private val titleCache = android.util.LruCache<String, String>(128)
    private val ellipsizeCache = android.util.LruCache<String, CharSequence>(128)
    private var lastEllipsizeAvailW: Int = -1

    fun measuredDuration(ms: Long): MeasuredDuration {
        durCache.get(ms)?.let { return it }
        val text = Fmt.duration(ms)
        badgeTextPaint.textSize = videoDurationTextSizePx
        val vw = badgeTextPaint.measureText(text)
        badgeTextPaint.textSize = audioDurationTextSizePx
        val aw = badgeTextPaint.measureText(text)
        return MeasuredDuration(text, vw, aw).also { durCache.put(ms, it) }
    }

    fun baseTitle(name: String): String {
        titleCache.get(name)?.let { return it }
        return name.substringBeforeLast('.', name).also { titleCache.put(name, it) }
    }

    fun ellipsizedTitle(name: String, availW: Float): CharSequence {
        val wBucket = availW.toInt()
        if (wBucket != lastEllipsizeAvailW) {
            ellipsizeCache.evictAll()
            lastEllipsizeAvailW = wBucket
        }
        ellipsizeCache.get(name)?.let { return it }
        val title = baseTitle(name)
        return TextUtils.ellipsize(title, audioTitlePaint, availW, TextUtils.TruncateAt.END)
            .also { ellipsizeCache.put(name, it) }
    }
}

@Composable
internal fun rememberRowDrawPaints(density: androidx.compose.ui.unit.Density, compact: Boolean): RowDrawPaints {
    val onSurfaceArgb = MaterialTheme.colorScheme.onSurface.toArgb()
    return remember(density, compact, onSurfaceArgb) {
        val durSizePx = with(density) { 10.sp.toPx() }
        val audioDurSizePx = with(density) { 9.sp.toPx() }
        val audioTitleSizePx = with(density) { 10.sp.toPx() }
        val dp1 = with(density) { 1.dp.toPx() }
        val badgePaint = TextPaint(AndroidPaint.ANTI_ALIAS_FLAG).apply {
            color = android.graphics.Color.WHITE
            textSize = durSizePx
        }
        val videoFm = badgePaint.fontMetrics
        val videoCenterOffsetY = -(videoFm.ascent + videoFm.descent) * 0.5f
        badgePaint.textSize = audioDurSizePx
        val audioFm = badgePaint.fontMetrics
        val audioCenterOffsetY = -(audioFm.ascent + audioFm.descent) * 0.5f
        badgePaint.textSize = durSizePx
        RowDrawPaints(
            bitmapPaint = AndroidPaint(AndroidPaint.FILTER_BITMAP_FLAG),
            fillPaint = AndroidPaint(AndroidPaint.ANTI_ALIAS_FLAG).apply { style = AndroidPaint.Style.FILL },
            strokePaint = AndroidPaint(AndroidPaint.ANTI_ALIAS_FLAG).apply {
                style = AndroidPaint.Style.STROKE
                strokeCap = AndroidPaint.Cap.ROUND
                strokeJoin = AndroidPaint.Join.ROUND
            },
            pillPaint = AndroidPaint(AndroidPaint.ANTI_ALIAS_FLAG).apply {
                style = AndroidPaint.Style.FILL
                color = android.graphics.Color.argb(158, 10, 14, 18)
            },
            badgeTextPaint = badgePaint,
            audioTitlePaint = TextPaint(AndroidPaint.ANTI_ALIAS_FLAG).apply {
                color = onSurfaceArgb
                textSize = audioTitleSizePx
                textAlign = AndroidPaint.Align.CENTER
            },
            videoDurationTextSizePx = durSizePx,
            audioDurationTextSizePx = audioDurSizePx,
            videoDurCenterOffsetY = videoCenterOffsetY,
            audioDurCenterOffsetY = audioCenterOffsetY,
            dp1 = dp1,
            dotR = with(density) { (if (compact) 2.dp else 3.dp).toPx() },
            dotInset = with(density) { (if (compact) 2.dp else 4.dp).toPx() },
            pad4 = with(density) { 4.dp.toPx() },
            pad2 = with(density) { 2.dp.toPx() },
            corner4 = with(density) { 4.dp.toPx() },
            audioCircleR = with(density) { (if (compact) 11.dp else 17.dp).toPx() },
            audioTitleOffsetPx = with(density) { 12.dp.toPx() },
            audioDurPillH = with(density) { 13.dp.toPx() },
            failBadgeMinR = with(density) { 8.dp.toPx() },
            failBadgeMaxR = with(density) { 22.dp.toPx() },
            failStrokeW = with(density) { 1.2.dp.toPx() },
            videoCompactR = with(density) { 7.dp.toPx() },
            videoIconS = with(density) { 7.dp.toPx() },
            videoPillH = with(density) { 15.dp.toPx() },
            selPad = with(density) { (if (compact) 2.dp else 6.dp).toPx() },
            selR = with(density) { (if (compact) 7.dp else 11.dp).toPx() },
            selBorderW = if (compact) dp1 else with(density) { 1.5.dp.toPx() },
            selCheckW = with(density) { (if (compact) 1.4.dp else 2.dp).toPx() }
        )
    }
}

@Stable
internal class RowCellColors(
    val placeholderArgb: Int,
    val primaryArgb: Int,
    val onPrimaryArgb: Int,
    val audioBgArgb: Int,
    val primaryTintArgb: Int,
    val primaryRingArgb: Int,
    val selOverlayArgb: Int,
    val checkBgArgb: Int,
    val checkBorderArgb: Int
)

@Composable
internal fun rememberRowCellColors(): RowCellColors {
    val scheme = MaterialTheme.colorScheme
    return remember(scheme) {
        val c1 = scheme.primaryContainer
        val c2 = scheme.surfaceVariant
        val audioBgArgb = Color(
            red = c1.red * 0.36f + c2.red * 0.64f,
            green = c1.green * 0.36f + c2.green * 0.64f,
            blue = c1.blue * 0.36f + c2.blue * 0.64f,
            alpha = 1f
        ).toArgb()
        RowCellColors(
            placeholderArgb = scheme.surfaceVariant.toArgb(),
            primaryArgb = scheme.primary.toArgb(),
            onPrimaryArgb = scheme.onPrimary.toArgb(),
            audioBgArgb = audioBgArgb,
            primaryTintArgb = scheme.primary.copy(alpha = 0.16f).toArgb(),
            primaryRingArgb = scheme.primary.copy(alpha = 0.45f).toArgb(),
            selOverlayArgb = scheme.primary.copy(alpha = 0.28f).toArgb(),
            checkBgArgb = Color.Black.copy(alpha = 0.30f).toArgb(),
            checkBorderArgb = Color.White.copy(alpha = 0.90f).toArgb()
        )
    }
}

internal fun drawTimelineMediaCell(
    nc: android.graphics.Canvas,
    item: MediaItem?,
    left: Float,
    top: Float,
    cellF: Float,
    cellH: Float,
    compact: Boolean,
    selMap: Map<String, MediaItem>?,
    loader: ImageLoader,
    thumbBucket: Int,
    paints: RowDrawPaints,
    colors: RowCellColors,
    density: Density,
    srcRect: AndroidRect,
    dstRect: AndroidRect,
    dstRectF: AndroidRectF,
    scratchPath: AndroidPath,
    preFetchedBmp: Bitmap? = null,
    alpha255: Int = 255,
    scale: Float = 1f,
    missContext: Context? = null,
    missRowBindingId: Long = 0L
) {
    if (alpha255 <= 0) return
    val fillP = paints.fillPaint
    val strokeP = paints.strokePaint
    val bmpP = paints.bitmapPaint
    val pillP = paints.pillPaint
    val right = left + cellF
    val bottom = top + cellH

    val needSave = alpha255 < 255 || abs(scale - 1f) > 0.001f
    val saveCount = if (needSave) {
        val sc = if (alpha255 < 255) {
            nc.saveLayerAlpha(left - 2f, top - 2f, right + 2f, bottom + 2f, alpha255.coerceIn(0, 255))
        } else {
            nc.save()
        }
        if (abs(scale - 1f) > 0.001f) {
            nc.scale(scale, scale, (left + right) * 0.5f, (top + bottom) * 0.5f)
        }
        sc
    } else 0

    dstRect.set(left.roundToInt(), top.roundToInt(), right.roundToInt(), bottom.roundToInt())

    if (item == null) {
        fillP.color = colors.placeholderArgb
        nc.drawRect(dstRect, fillP)
        if (needSave) nc.restoreToCount(saveCount)
        return
    }

    val dp1 = paints.dp1
    val dotR = paints.dotR
    val dotInset = paints.dotInset
    val pad4 = paints.pad4
    val pad2 = paints.pad2
    val corner4 = paints.corner4

    if (item.isAudio) {
        fillP.color = colors.audioBgArgb
        nc.drawRect(dstRect, fillP)
        val cx = (left + right) * 0.5f
        val cy = top + (if (compact) cellH * 0.5f else cellH * 0.42f)
        val circleR = paints.audioCircleR
        fillP.color = colors.primaryTintArgb
        nc.drawCircle(cx, cy, circleR, fillP)
        drawNativeMusicNote(nc, cx, cy, circleR * 0.56f, colors.primaryArgb, fillP, strokeP, dp1)
        if (!compact) {
            val availW = (cellF - pad4 * 2f).coerceAtLeast(8f)
            val ellipsized = paints.ellipsizedTitle(item.name, availW)
            val titleY = cy + circleR + paints.audioTitleOffsetPx
            if (titleY < bottom - pad4) {
                nc.drawText(ellipsized, 0, ellipsized.length, cx, titleY, paints.audioTitlePaint)
            }
            if (item.durationMs > 0L) {
                val measured = paints.measuredDuration(item.durationMs)
                paints.badgeTextPaint.textSize = paints.audioDurationTextSizePx
                val ph = paints.audioDurPillH
                val pw = measured.audioWidthPx + pad4 * 2f
                dstRectF.set(right - pad4 - pw, bottom - pad4 - ph, right - pad4, bottom - pad4)
                val pillR = ph * 0.5f
                nc.drawRoundRect(dstRectF, pillR, pillR, pillP)
                val ty = dstRectF.centerY() + paints.audioDurCenterOffsetY
                nc.drawText(measured.text, dstRectF.left + pad4, ty, paints.badgeTextPaint)
            }
        }
    } else {
        val cacheKey = Thumbnails.cacheKey(item, thumbBucket)
        val exactBmp = GridThumbBatchLoader.peekMemory(loader, cacheKey)
        val bmp = exactBmp ?: preFetchedBmp?.takeIf { !it.isRecycled }
            ?: GridThumbBatchLoader.peekFallbackMemoryTier(loader, item, thumbBucket)
        if (exactBmp == null && preFetchedBmp == null && missContext != null && missRowBindingId > 0L) {
            // 可见格缺失精确档位位图：零阻塞登记到自愈恢复泵，确保滚动/亮屏/退出查看器后必加载必重绘
            GridThumbBatchLoader.onCellDrawMiss(
                context = missContext,
                loader = loader,
                bindingId = missRowBindingId,
                item = item,
                cacheKey = cacheKey,
                thumbPx = thumbBucket
            )
        }
        if (bmp != null) {
            val bw = bmp.width
            val bh = bmp.height
            if (bw > 0 && bh > 0) {
                val bmpScale = max(cellF / bw, cellH / bh)
                val sw = (cellF / bmpScale).roundToInt().coerceIn(1, bw)
                val sh = (cellH / bmpScale).roundToInt().coerceIn(1, bh)
                val sx = (bw - sw) ushr 1
                val sy = (bh - sh) ushr 1
                srcRect.set(sx, sy, sx + sw, sy + sh)
                nc.drawBitmap(bmp, srcRect, dstRect, bmpP)
            }
        } else if (GridThumbBatchLoader.isKnownFailed(cacheKey)) {
            fillP.color = colors.audioBgArgb
            nc.drawRect(dstRect, fillP)
            val cx = (left + right) * 0.5f
            val cy = top + cellH * 0.5f
            val badgeR = (minOf(cellF, cellH) * 0.22f).coerceIn(paints.failBadgeMinR, paints.failBadgeMaxR)
            fillP.color = colors.primaryTintArgb
            nc.drawCircle(cx, cy, badgeR, fillP)
            strokeP.color = colors.primaryRingArgb
            strokeP.strokeWidth = paints.failStrokeW
            nc.drawCircle(cx, cy, badgeR, strokeP)
            if (ThumbnailFetcher.isAudioOnlyVideo(item.thumbUri)) {
                drawNativeMusicNote(nc, cx, cy, badgeR * 0.56f, colors.primaryArgb, fillP, strokeP, dp1)
            } else if (item.isVideo) {
                drawNativePlayTriangle(nc, cx, cy, badgeR * 0.52f, colors.primaryArgb, fillP, scratchPath)
            }
        } else {
            fillP.color = colors.placeholderArgb
            nc.drawRect(dstRect, fillP)
        }

        if (item.isVideo) {
            if (compact) {
                val br = paints.videoCompactR
                val bcx = right - pad2 - br
                val bcy = bottom - pad2 - br
                nc.drawCircle(bcx, bcy, br, pillP)
                drawNativePlayTriangle(nc, bcx, bcy, br * 0.58f, android.graphics.Color.WHITE, fillP, scratchPath)
            } else {
                val measured = paints.measuredDuration(item.durationMs)
                paints.badgeTextPaint.textSize = paints.videoDurationTextSizePx
                val iconS = paints.videoIconS
                val ph = paints.videoPillH
                val pw = pad4 + iconS + pad2 + measured.videoWidthPx + pad4
                dstRectF.set(right - pad4 - pw, bottom - pad4 - ph, right - pad4, bottom - pad4)
                val pillR = ph * 0.5f
                nc.drawRoundRect(dstRectF, pillR, pillR, pillP)
                drawNativePlayTriangle(
                    nc,
                    dstRectF.left + pad4 + iconS * 0.45f,
                    dstRectF.centerY(),
                    iconS * 0.52f,
                    android.graphics.Color.WHITE,
                    fillP,
                    scratchPath
                )
                val ty = dstRectF.centerY() + paints.videoDurCenterOffsetY
                nc.drawText(measured.text, dstRectF.left + pad4 + iconS + pad2, ty, paints.badgeTextPaint)
            }
        }
    }

    if (item.isFavorite) {
        fillP.color = colors.primaryArgb
        nc.drawCircle(right - dotInset - dotR, top + dotInset + dotR, dotR, fillP)
    }

    if (selMap != null) {
        val selected = selMap.containsKey(item.key)
        if (selected) {
            fillP.color = colors.selOverlayArgb
            nc.drawRect(dstRect, fillP)
        }
        val bPad = paints.selPad
        val bR = paints.selR
        val bcx = left + bPad + bR
        val bcy = top + bPad + bR
        fillP.color = if (selected) colors.primaryArgb else colors.checkBgArgb
        nc.drawCircle(bcx, bcy, bR, fillP)
        strokeP.color = colors.checkBorderArgb
        strokeP.strokeWidth = paints.selBorderW
        nc.drawCircle(bcx, bcy, bR, strokeP)
        if (selected) {
            strokeP.color = colors.onPrimaryArgb
            strokeP.strokeWidth = paints.selCheckW
            scratchPath.reset()
            scratchPath.moveTo(bcx - bR * 0.42f, bcy + bR * 0.02f)
            scratchPath.lineTo(bcx - bR * 0.10f, bcy + bR * 0.34f)
            scratchPath.lineTo(bcx + bR * 0.46f, bcy - bR * 0.28f)
            nc.drawPath(scratchPath, strokeP)
        }
    }

    if (needSave) nc.restoreToCount(saveCount)
}

/** 行手势参数聚合盒（普通可变对象替代每行 6 个 rememberUpdatedState MutableState，降低滚动组合分配） */
private class RowGestureHolder(
    var startPos: Int,
    var rowCount: Int,
    var columns: Int,
    var gapPx: Float,
    var onOpen: (position: Int, item: MediaItem) -> Unit,
    var onSelectClick: ((position: Int, item: MediaItem) -> Unit)?
)

/**
 * 整行单 Canvas 媒体行：1 个叶子 Box 代替最多 12 个 MediaCell 子树。
 * 绘制期零分配复用 Rect/Path；手势按点击 x 精确换算列号（含最后一行局部填充空白区过滤）；
 * 内置绘制期缺失自愈绑定，彻底消灭滑动/退出查看器/息屏亮屏后缩略图丢加载。
 */
@Composable
internal fun TimelineMediaRow(
    packedRow: Int,
    startPos: Int,
    rowCount: Int,
    columns: Int,
    compact: Boolean,
    rowHeight: androidx.compose.ui.unit.Dp,
    cellGap: androidx.compose.ui.unit.Dp,
    items: LazyPagingItems<MediaItem>,
    selection: SelectionController,
    loader: ImageLoader,
    thumbBucket: Int,
    rowTick: androidx.compose.runtime.MutableIntState,
    paints: RowDrawPaints,
    cellColors: RowCellColors,
    onOpen: (position: Int, item: MediaItem) -> Unit,
    onSelectClick: ((position: Int, item: MediaItem) -> Unit)?
) {
    // 每行预分配 1 组复用几何对象：绘制期零分配
    val srcRect = remember { AndroidRect() }
    val dstRect = remember { AndroidRect() }
    val dstRectF = remember { AndroidRectF() }
    val scratchPath = remember { AndroidPath() }

    val context = LocalContext.current
    val density = LocalDensity.current
    val gapPx = with(density) { cellGap.toPx() }
    val holder = remember { RowGestureHolder(startPos, rowCount, columns, gapPx, onOpen, onSelectClick) }
    holder.startPos = startPos
    holder.rowCount = rowCount
    holder.columns = columns
    holder.gapPx = gapPx
    holder.onOpen = onOpen
    holder.onSelectClick = onSelectClick

    val rowBindingId = remember { GridThumbBatchLoader.nextRowBindingId() }
    DisposableEffect(rowBindingId, rowTick) {
        GridThumbBatchLoader.registerRowBinding(rowBindingId) { rowTick.intValue++ }
        onDispose { GridThumbBatchLoader.unregisterRowBinding(rowBindingId) }
    }

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .height(rowHeight)
            .drawBehind {
                // 仅在绘制阶段读行重绘计数与分页总数：到达时只重画这一行，零重组
                @Suppress("UNUSED_VARIABLE")
                val tick = rowTick.intValue
                val totalItems = items.itemCount
                val selActive = selection.active
                val selMap = if (selActive) selection.map else null
                val rowW = size.width
                val cellF = (rowW - gapPx * (columns - 1)) / columns
                val stride = cellF + gapPx
                val cellH = size.height

                drawIntoCanvas { canvas ->
                    val nc = canvas.nativeCanvas
                    for (c in 0 until rowCount) {
                        val pos = startPos + c
                        val item = if (pos in 0 until totalItems) items.peek(pos) else null
                        drawTimelineMediaCell(
                            nc = nc,
                            item = item,
                            left = c * stride,
                            top = 0f,
                            cellF = cellF,
                            cellH = cellH,
                            compact = compact,
                            selMap = selMap,
                            loader = loader,
                            thumbBucket = thumbBucket,
                            paints = paints,
                            colors = cellColors,
                            density = density,
                            srcRect = srcRect,
                            dstRect = dstRect,
                            dstRectF = dstRectF,
                            scratchPath = scratchPath,
                            missContext = context,
                            missRowBindingId = rowBindingId
                        )
                    }
                }
            }
            .pointerInput(selection) {
                detectTapGestures(
                    onTap = { offset ->
                        val cols = holder.columns
                        val cnt = holder.rowCount
                        val g = holder.gapPx
                        val cellPx = (size.width.toFloat() - g * (cols - 1)) / cols
                        val stride = cellPx + g
                        val col = ((offset.x + g * 0.5f) / stride).toInt()
                        if (col !in 0 until cnt) return@detectTapGestures
                        val pos = holder.startPos + col
                        val item = if (pos in 0 until items.itemCount) items.peek(pos) ?: items[pos] else null
                        if (item == null) return@detectTapGestures
                        if (selection.active) {
                            holder.onSelectClick?.invoke(pos, item) ?: selection.toggle(item)
                        } else {
                            holder.onOpen(pos, item)
                        }
                    },
                    onLongPress = { offset ->
                        val cols = holder.columns
                        val cnt = holder.rowCount
                        val g = holder.gapPx
                        val cellPx = (size.width.toFloat() - g * (cols - 1)) / cols
                        val stride = cellPx + g
                        val col = ((offset.x + g * 0.5f) / stride).toInt()
                        if (col !in 0 until cnt) return@detectTapGestures
                        val pos = holder.startPos + col
                        val item = if (pos in 0 until items.itemCount) items.peek(pos) ?: items[pos] else null
                        if (item == null) return@detectTapGestures
                        if (selection.active) {
                            holder.onSelectClick?.invoke(pos, item) ?: selection.toggle(item)
                        } else {
                            selection.enter(item)
                        }
                    }
                )
            }
            .semantics {
                contentDescription = "timeline-row-$packedRow"
            }
    )
}

/** 原生 Canvas 绘制居中音符图标（零分配） */
internal fun drawNativeMusicNote(
    canvas: android.graphics.Canvas,
    cx: Float,
    cy: Float,
    r: Float,
    colorArgb: Int,
    fillPaint: AndroidPaint,
    strokePaint: AndroidPaint,
    dp1: Float
) {
    val headR = r * 0.44f
    val headCx = cx - headR * 0.45f
    val headCy = cy + r * 0.42f
    fillPaint.color = colorArgb
    canvas.drawCircle(headCx, headCy, headR, fillPaint)
    val stemX = headCx + headR * 0.85f
    val stemTop = cy - r * 0.72f
    strokePaint.color = colorArgb
    strokePaint.strokeWidth = (dp1 * 1.6f).coerceAtLeast(1.5f)
    canvas.drawLine(stemX, headCy, stemX, stemTop, strokePaint)
    strokePaint.strokeWidth = (dp1 * 2.0f).coerceAtLeast(2f)
    canvas.drawLine(stemX, stemTop, stemX + r * 0.62f, stemTop + r * 0.30f, strokePaint)
}

/** 原生 Canvas 绘制居中播放三角（零分配复用 Path） */
internal fun drawNativePlayTriangle(
    canvas: android.graphics.Canvas,
    cx: Float,
    cy: Float,
    r: Float,
    colorArgb: Int,
    fillPaint: AndroidPaint,
    path: AndroidPath
) {
    path.reset()
    path.moveTo(cx - r * 0.48f, cy - r * 0.76f)
    path.lineTo(cx + r * 0.88f, cy)
    path.lineTo(cx - r * 0.48f, cy + r * 0.76f)
    path.close()
    fillPaint.color = colorArgb
    canvas.drawPath(path, fillPaint)
}

/** 未加载格子的占位：与格子同尺寸的底色块，不起任何协程（不裁圆角：每格一个裁剪在 RenderThread 上是额外的 clip 操作） */
@Composable
internal fun PlaceholderCell() {
    Box(
        Modifier
            .aspectRatio(1f)
            .background(MaterialTheme.colorScheme.surfaceVariant)
    )
}
