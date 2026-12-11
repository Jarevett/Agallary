package com.agallary.editor

import android.graphics.Bitmap
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateRotation
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChanged
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.agallary.R
import com.agallary.ui.theme.glassPill
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

/**
 * Interactive photo viewport supporting:
 * - Pinch-to-zoom & pan inspection (1x..8x, double-tap to reset)
 * - Long-press Before/After comparison
 * - Interactive Crop frame (4 corners, 4 edges, body drag, rule-of-thirds, aspect lock)
 * - Interactive 4-corner Perspective quad handles
 * - Interactive Draw & Retouch strokes (Pen, Eraser, Clone Stamp with movable source marker, Mosaic, Blur)
 * - Interactive Overlay layer selection, drag, pinch-scale & rotate (single undo commit on release)
 */
@Composable
fun EditorCanvas(
    previewBitmap: Bitmap?,
    originalBitmap: Bitmap?,
    showOriginal: Boolean,
    activeTool: EditorTool,
    doc: EditorDocument,
    // Draw settings
    brushMode: BrushMode,
    brushColorArgb: Int,
    brushSizeFraction: Float,
    brushOpacity: Float,
    brushSoftness: Float,
    cloneSource: NormPoint,
    onCloneSourceChange: (NormPoint) -> Unit,
    onCommitStroke: (DrawStroke) -> Unit,
    // Crop & perspective callbacks
    onTransformPreview: (TransformState) -> Unit,
    onTransformCommit: (TransformState) -> Unit,
    // Overlays callbacks
    selectedOverlayId: Long?,
    onSelectOverlay: (Long?) -> Unit,
    onOverlayPreview: (OverlayLayer) -> Unit,
    onOverlayCommit: (OverlayLayer) -> Unit,
    // Viewport zoom state
    zoomScale: Float,
    panOffset: Offset,
    onZoomPanChange: (Float, Offset) -> Unit,
    onLongPressCompareChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier
) {
    val activeBitmap = if (showOriginal && originalBitmap != null) originalBitmap else previewBitmap
    val scheme = MaterialTheme.colorScheme
    val density = LocalDensity.current

    // Keep latest mutable parameters accessible inside long-lived pointerInput blocks without restarting gestures
    val latestDoc by rememberUpdatedState(doc)
    val latestBrushMode by rememberUpdatedState(brushMode)
    val latestBrushColor by rememberUpdatedState(brushColorArgb)
    val latestBrushSize by rememberUpdatedState(brushSizeFraction)
    val latestBrushOpacity by rememberUpdatedState(brushOpacity)
    val latestBrushSoftness by rememberUpdatedState(brushSoftness)
    val latestCloneSource by rememberUpdatedState(cloneSource)
    val latestSelectedOverlayId by rememberUpdatedState(selectedOverlayId)
    val latestZoom by rememberUpdatedState(zoomScale)
    val latestPan by rememberUpdatedState(panOffset)

    // Live stroke points while finger is dragging in DRAW mode
    var liveStrokePoints by remember { mutableStateOf<List<NormPoint>>(emptyList()) }
    var liveStrokeStart by remember { mutableStateOf<NormPoint?>(null) }

    BoxWithConstraints(
        modifier = modifier.fillMaxSize(),
        contentAlignment = Alignment.Center
    ) {
        val boxW = constraints.maxWidth.toFloat().coerceAtLeast(1f)
        val boxH = constraints.maxHeight.toFloat().coerceAtLeast(1f)

        val bmpW = activeBitmap?.width?.toFloat()?.coerceAtLeast(1f) ?: 1f
        val bmpH = activeBitmap?.height?.toFloat()?.coerceAtLeast(1f) ?: 1f
        val fitScale = min(boxW / bmpW, boxH / bmpH)
        val dispW = bmpW * fitScale
        val dispH = bmpH * fitScale
        val imgRect = Rect(
            left = (boxW - dispW) * 0.5f,
            top = (boxH - dispH) * 0.5f,
            right = (boxW + dispW) * 0.5f,
            bottom = (boxH + dispH) * 0.5f
        )
        val latestImgRect by rememberUpdatedState(imgRect)
        val latestDispW by rememberUpdatedState(dispW)
        val latestDispH by rememberUpdatedState(dispH)
        val latestAspect by rememberUpdatedState(bmpW / bmpH)

        fun unproject(pt: Offset): Offset {
            val z = latestZoom
            val p = latestPan
            val cx = boxW * 0.5f
            val cy = boxH * 0.5f
            return Offset((pt.x - cx - p.x) / z + cx, (pt.y - cy - p.y) / z + cy)
        }

        fun screenToNorm(pt: Offset): NormPoint {
            val u = unproject(pt)
            val r = latestImgRect
            val nx = ((u.x - r.left) / latestDispW.coerceAtLeast(1f)).coerceIn(0f, 1f)
            val ny = ((u.y - r.top) / latestDispH.coerceAtLeast(1f)).coerceIn(0f, 1f)
            return NormPoint(nx, ny)
        }

        fun normToLocal(n: NormPoint): Offset =
            Offset(latestImgRect.left + n.x * latestDispW, latestImgRect.top + n.y * latestDispH)

        // Mode-specific gesture modifier (keyed ONLY on mode & showOriginal so drags never cancel mid-frame)
        val gestureModifier = when {
            activeTool == EditorTool.CROP_TRANSFORM && !showOriginal -> {
                Modifier.pointerInput(activeTool, showOriginal) {
                    var activeHandle = -1 // 0=TL,1=TR,2=BR,3=BL, 4=L,5=T,6=R,7=B, 8=MOVE
                    var curT = latestDoc.transform
                    val hitPx = with(density) { 30.dp.toPx() }
                    detectDragGestures(
                        onDragStart = { pos ->
                            curT = latestDoc.transform
                            val p = screenToNorm(pos)
                            val tl = normToLocal(NormPoint(curT.cropLeft, curT.cropTop))
                            val tr = normToLocal(NormPoint(curT.cropRight, curT.cropTop))
                            val br = normToLocal(NormPoint(curT.cropRight, curT.cropBottom))
                            val bl = normToLocal(NormPoint(curT.cropLeft, curT.cropBottom))
                            val unPos = unproject(pos)
                            activeHandle = when {
                                (unPos - tl).getDistance() < hitPx -> 0
                                (unPos - tr).getDistance() < hitPx -> 1
                                (unPos - br).getDistance() < hitPx -> 2
                                (unPos - bl).getDistance() < hitPx -> 3
                                abs(unPos.x - tl.x) < hitPx && unPos.y in tl.y..bl.y -> 4
                                abs(unPos.y - tl.y) < hitPx && unPos.x in tl.x..tr.x -> 5
                                abs(unPos.x - tr.x) < hitPx && unPos.y in tr.y..br.y -> 6
                                abs(unPos.y - bl.y) < hitPx && unPos.x in bl.x..br.x -> 7
                                p.x in curT.cropLeft..curT.cropRight && p.y in curT.cropTop..curT.cropBottom -> 8
                                else -> -1
                            }
                        },
                        onDrag = { change, dragAmount ->
                            if (activeHandle < 0) return@detectDragGestures
                            change.consume()
                            val dx = dragAmount.x / (latestDispW * latestZoom).coerceAtLeast(1f)
                            val dy = dragAmount.y / (latestDispH * latestZoom).coerceAtLeast(1f)
                            curT = updateCropTransform(curT, activeHandle, dx, dy, latestAspect)
                            onTransformPreview(curT)
                        },
                        onDragEnd = {
                            if (activeHandle >= 0) onTransformCommit(curT)
                            activeHandle = -1
                        },
                        onDragCancel = { activeHandle = -1 }
                    )
                }
            }

            activeTool == EditorTool.PERSPECTIVE && !showOriginal -> {
                Modifier.pointerInput(activeTool, showOriginal) {
                    var corner = -1 // 0=TL,1=TR,2=BR,3=BL
                    var curT = latestDoc.transform
                    val hitPx = with(density) { 36.dp.toPx() }
                    detectDragGestures(
                        onDragStart = { pos ->
                            curT = latestDoc.transform
                            val unPos = unproject(pos)
                            val pts = listOf(
                                normToLocal(curT.perspectiveTL),
                                normToLocal(curT.perspectiveTR),
                                normToLocal(curT.perspectiveBR),
                                normToLocal(curT.perspectiveBL)
                            )
                            var bestIdx = -1
                            var bestDist = hitPx
                            pts.forEachIndexed { idx, offset ->
                                val d = (unPos - offset).getDistance()
                                if (d < bestDist) {
                                    bestDist = d
                                    bestIdx = idx
                                }
                            }
                            corner = bestIdx
                        },
                        onDrag = { change, dragAmount ->
                            if (corner < 0) return@detectDragGestures
                            change.consume()
                            val dx = dragAmount.x / (latestDispW * latestZoom).coerceAtLeast(1f)
                            val dy = dragAmount.y / (latestDispH * latestZoom).coerceAtLeast(1f)
                            val candidate = when (corner) {
                                0 -> curT.copy(perspectiveTL = NormPoint((curT.perspectiveTL.x + dx).coerceIn(0f, 0.9f), (curT.perspectiveTL.y + dy).coerceIn(0f, 0.9f)))
                                1 -> curT.copy(perspectiveTR = NormPoint((curT.perspectiveTR.x + dx).coerceIn(0.1f, 1f), (curT.perspectiveTR.y + dy).coerceIn(0f, 0.9f)))
                                2 -> curT.copy(perspectiveBR = NormPoint((curT.perspectiveBR.x + dx).coerceIn(0.1f, 1f), (curT.perspectiveBR.y + dy).coerceIn(0.1f, 1f)))
                                else -> curT.copy(perspectiveBL = NormPoint((curT.perspectiveBL.x + dx).coerceIn(0f, 0.9f), (curT.perspectiveBL.y + dy).coerceIn(0.1f, 1f)))
                            }
                            if (EditorMath.isConvexQuad(candidate.perspectiveTL, candidate.perspectiveTR, candidate.perspectiveBR, candidate.perspectiveBL)) {
                                curT = candidate
                                onTransformPreview(curT)
                            }
                        },
                        onDragEnd = {
                            if (corner >= 0) onTransformCommit(curT)
                            corner = -1
                        },
                        onDragCancel = { corner = -1 }
                    )
                }
            }

            activeTool == EditorTool.DRAW && !showOriginal -> {
                Modifier.pointerInput(activeTool, showOriginal) {
                    var draggingCloneTarget = false
                    var curClone = latestCloneSource
                    val hitPx = with(density) { 28.dp.toPx() }
                    detectDragGestures(
                        onDragStart = { pos ->
                            val unPos = unproject(pos)
                            val srcLocal = normToLocal(latestCloneSource)
                            if (latestBrushMode == BrushMode.CLONE_STAMP && (unPos - srcLocal).getDistance() < hitPx) {
                                draggingCloneTarget = true
                                curClone = latestCloneSource
                            } else {
                                draggingCloneTarget = false
                                val p = screenToNorm(pos)
                                liveStrokeStart = p
                                liveStrokePoints = listOf(p)
                            }
                        },
                        onDrag = { change, dragAmount ->
                            change.consume()
                            if (draggingCloneTarget) {
                                val dx = dragAmount.x / (latestDispW * latestZoom).coerceAtLeast(1f)
                                val dy = dragAmount.y / (latestDispH * latestZoom).coerceAtLeast(1f)
                                curClone = NormPoint((curClone.x + dx).coerceIn(0f, 1f), (curClone.y + dy).coerceIn(0f, 1f))
                                onCloneSourceChange(curClone)
                            } else {
                                val p = screenToNorm(change.position)
                                val prev = liveStrokePoints.lastOrNull()
                                if (prev == null || hypot(p.x - prev.x, p.y - prev.y) > 0.002f) {
                                    liveStrokePoints = liveStrokePoints + p
                                }
                            }
                        },
                        onDragEnd = {
                            if (!draggingCloneTarget && liveStrokePoints.isNotEmpty()) {
                                val start = liveStrokeStart ?: liveStrokePoints.first()
                                val mode = latestBrushMode
                                val stroke = DrawStroke(
                                    id = System.nanoTime(),
                                    mode = mode,
                                    points = liveStrokePoints,
                                    colorArgb = latestBrushColor,
                                    sizeFraction = latestBrushSize,
                                    opacity = latestBrushOpacity,
                                    softness = latestBrushSoftness,
                                    cloneOffsetX = if (mode == BrushMode.CLONE_STAMP) latestCloneSource.x - start.x else 0f,
                                    cloneOffsetY = if (mode == BrushMode.CLONE_STAMP) latestCloneSource.y - start.y else 0f
                                )
                                onCommitStroke(stroke)
                            }
                            liveStrokePoints = emptyList()
                            liveStrokeStart = null
                            draggingCloneTarget = false
                        },
                        onDragCancel = {
                            liveStrokePoints = emptyList()
                            liveStrokeStart = null
                            draggingCloneTarget = false
                        }
                    )
                }
            }

            activeTool == EditorTool.OVERLAYS && !showOriginal -> {
                Modifier
                    .pointerInput(activeTool, showOriginal) {
                        detectTapGestures { pos ->
                            val p = screenToNorm(pos)
                            val hit = latestDoc.overlays.lastOrNull { layer ->
                                hypot(p.x - layer.x, p.y - layer.y) < 0.16f * layer.scale.coerceAtLeast(0.6f)
                            }
                            onSelectOverlay(hit?.id)
                        }
                    }
                    .pointerInput(activeTool, showOriginal) {
                        awaitEachGesture {
                            awaitFirstDown(requireUnconsumed = false)
                            var working: OverlayLayer? = latestDoc.overlays.firstOrNull { it.id == latestSelectedOverlayId }
                            var moved = false
                            do {
                                val event = awaitPointerEvent()
                                val target = working ?: latestDoc.overlays.firstOrNull { it.id == latestSelectedOverlayId }
                                if (target != null && event.changes.any { it.pressed }) {
                                    val zoom = event.calculateZoom()
                                    val pan = event.calculatePan()
                                    val rot = event.calculateRotation()
                                    val hasTransform = zoom != 1f || rot != 0f || pan != Offset.Zero
                                    if (hasTransform && (event.changes.size > 1 || pan.getDistance() > 1.5f || moved)) {
                                        val dx = pan.x / (latestDispW * latestZoom).coerceAtLeast(1f)
                                        val dy = pan.y / (latestDispH * latestZoom).coerceAtLeast(1f)
                                        val updated = target.withTransform(
                                            x = (target.x + dx).coerceIn(0f, 1f),
                                            y = (target.y + dy).coerceIn(0f, 1f),
                                            scale = (target.scale * zoom).coerceIn(0.2f, 5.0f),
                                            rotationDeg = (target.rotationDeg + rot) % 360f
                                        )
                                        working = updated
                                        moved = true
                                        onOverlayPreview(updated)
                                        event.changes.forEach { if (it.positionChanged()) it.consume() }
                                    }
                                }
                            } while (event.changes.any { it.pressed })
                            if (moved && working != null) {
                                onOverlayCommit(working)
                            }
                        }
                    }
            }

            else -> {
                Modifier
                    .pointerInput(activeTool, showOriginal) {
                        detectTransformGestures { _, pan, zoom, _ ->
                            val curScale = latestZoom
                            val curPan = latestPan
                            val newScale = (curScale * zoom).coerceIn(1f, 8f)
                            val maxPanX = (boxW * (newScale - 1f) * 0.5f).coerceAtLeast(0f)
                            val maxPanY = (boxH * (newScale - 1f) * 0.5f).coerceAtLeast(0f)
                            val newPan = if (newScale <= 1.01f) {
                                Offset.Zero
                            } else {
                                Offset(
                                    (curPan.x + pan.x).coerceIn(-maxPanX, maxPanX),
                                    (curPan.y + pan.y).coerceIn(-maxPanY, maxPanY)
                                )
                            }
                            onZoomPanChange(newScale, newPan)
                        }
                    }
                    .pointerInput(Unit) {
                        detectTapGestures(
                            onDoubleTap = { onZoomPanChange(1f, Offset.Zero) },
                            onLongPress = { onLongPressCompareChange(true) },
                            onPress = {
                                tryAwaitRelease()
                                onLongPressCompareChange(false)
                            }
                        )
                    }
            }
        }

        Box(
            modifier = Modifier
                .fillMaxSize()
                .then(gestureModifier)
        ) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .graphicsLayer {
                        scaleX = zoomScale
                        scaleY = zoomScale
                        translationX = panOffset.x
                        translationY = panOffset.y
                    }
            ) {
                if (activeBitmap != null && !activeBitmap.isRecycled) {
                    Image(
                        bitmap = activeBitmap.asImageBitmap(),
                        contentDescription = null,
                        contentScale = ContentScale.Fit,
                        modifier = Modifier.fillMaxSize()
                    )
                }

                Canvas(modifier = Modifier.fillMaxSize()) {
                    if (showOriginal) return@Canvas

                    when (activeTool) {
                        EditorTool.CROP_TRANSFORM -> {
                            val cl = imgRect.left + doc.transform.cropLeft * dispW
                            val ct = imgRect.top + doc.transform.cropTop * dispH
                            val cr = imgRect.left + doc.transform.cropRight * dispW
                            val cb = imgRect.top + doc.transform.cropBottom * dispH
                            val dim = Color.Black.copy(alpha = 0.56f)
                            drawRect(dim, Offset(imgRect.left, imgRect.top), Size(dispW, (ct - imgRect.top).coerceAtLeast(0f)))
                            drawRect(dim, Offset(imgRect.left, cb), Size(dispW, (imgRect.bottom - cb).coerceAtLeast(0f)))
                            drawRect(dim, Offset(imgRect.left, ct), Size((cl - imgRect.left).coerceAtLeast(0f), (cb - ct).coerceAtLeast(0f)))
                            drawRect(dim, Offset(cr, ct), Size((imgRect.right - cr).coerceAtLeast(0f), (cb - ct).coerceAtLeast(0f)))

                            val gridCol = Color.White.copy(alpha = 0.42f)
                            val w = cr - cl
                            val h = cb - ct
                            for (i in 1..2) {
                                val gx = cl + w * i / 3f
                                val gy = ct + h * i / 3f
                                drawLine(gridCol, Offset(gx, ct), Offset(gx, cb), strokeWidth = 1.dp.toPx())
                                drawLine(gridCol, Offset(cl, gy), Offset(cr, gy), strokeWidth = 1.dp.toPx())
                            }
                            drawRect(
                                color = Color.White,
                                topLeft = Offset(cl, ct),
                                size = Size(w, h),
                                style = Stroke(width = 1.5.dp.toPx())
                            )
                            val bLen = 18.dp.toPx()
                            val bStroke = 3.5.dp.toPx()
                            val accent = scheme.primary
                            fun cornerBracket(x: Float, y: Float, dx: Float, dy: Float) {
                                drawLine(accent, Offset(x, y), Offset(x + dx * bLen, y), bStroke, cap = StrokeCap.Round)
                                drawLine(accent, Offset(x, y), Offset(x, y + dy * bLen), bStroke, cap = StrokeCap.Round)
                            }
                            cornerBracket(cl, ct, 1f, 1f)
                            cornerBracket(cr, ct, -1f, 1f)
                            cornerBracket(cr, cb, -1f, -1f)
                            cornerBracket(cl, cb, 1f, -1f)
                        }

                        EditorTool.PERSPECTIVE -> {
                            val tl = Offset(imgRect.left + doc.transform.perspectiveTL.x * dispW, imgRect.top + doc.transform.perspectiveTL.y * dispH)
                            val tr = Offset(imgRect.left + doc.transform.perspectiveTR.x * dispW, imgRect.top + doc.transform.perspectiveTR.y * dispH)
                            val br = Offset(imgRect.left + doc.transform.perspectiveBR.x * dispW, imgRect.top + doc.transform.perspectiveBR.y * dispH)
                            val bl = Offset(imgRect.left + doc.transform.perspectiveBL.x * dispW, imgRect.top + doc.transform.perspectiveBL.y * dispH)
                            val quad = Path().apply {
                                moveTo(tl.x, tl.y); lineTo(tr.x, tr.y); lineTo(br.x, br.y); lineTo(bl.x, bl.y); close()
                            }
                            drawPath(quad, scheme.primary.copy(alpha = 0.10f))
                            drawPath(quad, scheme.primary, style = Stroke(width = 2.dp.toPx()))
                            val dash = PathEffect.dashPathEffect(floatArrayOf(10f, 8f))
                            drawLine(Color.White.copy(alpha = 0.6f), Offset((tl.x + tr.x) * 0.5f, (tl.y + tr.y) * 0.5f), Offset((bl.x + br.x) * 0.5f, (bl.y + br.y) * 0.5f), 1.dp.toPx(), pathEffect = dash)
                            drawLine(Color.White.copy(alpha = 0.6f), Offset((tl.x + bl.x) * 0.5f, (tl.y + bl.y) * 0.5f), Offset((tr.x + br.x) * 0.5f, (tr.y + br.y) * 0.5f), 1.dp.toPx(), pathEffect = dash)
                            listOf(tl, tr, br, bl).forEach { pt ->
                                drawCircle(Color.White, radius = 12.dp.toPx(), center = pt)
                                drawCircle(scheme.primary, radius = 9.dp.toPx(), center = pt)
                                drawCircle(Color.White, radius = 4.dp.toPx(), center = pt)
                            }
                        }

                        EditorTool.DRAW -> {
                            if (liveStrokePoints.isNotEmpty()) {
                                val strokePx = (brushSizeFraction * min(dispW, dispH)).coerceIn(2f, 200f)
                                val previewCol = when (brushMode) {
                                    BrushMode.PEN -> Color(brushColorArgb).copy(alpha = brushOpacity)
                                    BrushMode.ERASER -> Color.White.copy(alpha = 0.65f)
                                    BrushMode.CLONE_STAMP -> scheme.primary.copy(alpha = 0.65f)
                                    BrushMode.MOSAIC_BRUSH -> Color(0xFFFFD166).copy(alpha = 0.65f)
                                    BrushMode.BLUR_BRUSH -> Color(0xFF4CC9F0).copy(alpha = 0.65f)
                                }
                                if (liveStrokePoints.size == 1) {
                                    val np = liveStrokePoints[0]
                                    drawCircle(previewCol, strokePx * 0.5f, Offset(imgRect.left + np.x * dispW, imgRect.top + np.y * dispH))
                                } else {
                                    val p = Path()
                                    liveStrokePoints.forEachIndexed { idx, np ->
                                        val lp = Offset(imgRect.left + np.x * dispW, imgRect.top + np.y * dispH)
                                        if (idx == 0) p.moveTo(lp.x, lp.y) else p.lineTo(lp.x, lp.y)
                                    }
                                    drawPath(p, previewCol, style = Stroke(width = strokePx, cap = StrokeCap.Round, join = StrokeJoin.Round))
                                }
                            }
                            if (brushMode == BrushMode.CLONE_STAMP) {
                                val srcCenter = Offset(imgRect.left + cloneSource.x * dispW, imgRect.top + cloneSource.y * dispH)
                                val r = 16.dp.toPx()
                                drawCircle(Color.Black.copy(alpha = 0.45f), r + 2.dp.toPx(), srcCenter)
                                drawCircle(scheme.primary, r, srcCenter, style = Stroke(width = 2.dp.toPx()))
                                drawLine(Color.White, Offset(srcCenter.x - r * 0.65f, srcCenter.y), Offset(srcCenter.x + r * 0.65f, srcCenter.y), 1.8.dp.toPx())
                                drawLine(Color.White, Offset(srcCenter.x, srcCenter.y - r * 0.65f), Offset(srcCenter.x, srcCenter.y + r * 0.65f), 1.8.dp.toPx())
                            }
                        }

                        EditorTool.OVERLAYS -> {
                            val sel = doc.overlays.firstOrNull { it.id == selectedOverlayId }
                            if (sel != null) {
                                val center = Offset(imgRect.left + sel.x * dispW, imgRect.top + sel.y * dispH)
                                val radPx = min(dispW, dispH) * 0.14f * sel.scale
                                drawCircle(
                                    color = scheme.primary,
                                    radius = radPx.coerceIn(24.dp.toPx(), max(dispW, dispH) * 0.6f),
                                    center = center,
                                    style = Stroke(
                                        width = 1.8.dp.toPx(),
                                        pathEffect = PathEffect.dashPathEffect(floatArrayOf(12f, 8f))
                                    )
                                )
                                drawCircle(scheme.primary, 5.dp.toPx(), center)
                            }
                        }

                        else -> Unit
                    }
                }
            }

            if (showOriginal) {
                Box(
                    modifier = Modifier
                        .align(Alignment.TopCenter)
                        .padding(top = 12.dp)
                        .glassPill(CircleShape)
                        .padding(horizontal = 14.dp, vertical = 6.dp)
                ) {
                    Text(
                        text = stringResource(R.string.editor_original_badge),
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.SemiBold,
                        color = scheme.onSurface
                    )
                }
            }
        }
    }
}

private fun updateCropTransform(
    t: TransformState,
    handle: Int,
    dx: Float,
    dy: Float,
    imageAspect: Float
): TransformState {
    val minSpan = 0.08f
    var l = t.cropLeft
    var top = t.cropTop
    var r = t.cropRight
    var b = t.cropBottom

    when (handle) {
        0 -> { l = (l + dx).coerceIn(0f, r - minSpan); top = (top + dy).coerceIn(0f, b - minSpan) }
        1 -> { r = (r + dx).coerceIn(l + minSpan, 1f); top = (top + dy).coerceIn(0f, b - minSpan) }
        2 -> { r = (r + dx).coerceIn(l + minSpan, 1f); b = (b + dy).coerceIn(top + minSpan, 1f) }
        3 -> { l = (l + dx).coerceIn(0f, r - minSpan); b = (b + dy).coerceIn(top + minSpan, 1f) }
        4 -> { l = (l + dx).coerceIn(0f, r - minSpan) }
        5 -> { top = (top + dy).coerceIn(0f, b - minSpan) }
        6 -> { r = (r + dx).coerceIn(l + minSpan, 1f) }
        7 -> { b = (b + dy).coerceIn(top + minSpan, 1f) }
        8 -> {
            val w = r - l
            val h = b - top
            val nl = (l + dx).coerceIn(0f, 1f - w)
            val nt = (top + dy).coerceIn(0f, 1f - h)
            l = nl; r = nl + w; top = nt; b = nt + h
        }
    }

    val targetRatio = when (t.aspectRatio) {
        CropAspectRatio.FREE -> null
        CropAspectRatio.ORIGINAL -> imageAspect
        else -> t.aspectRatio.ratio
    }
    if (targetRatio != null && handle in 0..7) {
        val w = (r - l).coerceAtLeast(minSpan)
        val desiredH = (w * imageAspect / targetRatio).coerceIn(minSpan, 1f)
        when (handle) {
            0, 1, 5 -> {
                top = (b - desiredH).coerceIn(0f, b - minSpan)
                val actualW = ((b - top) * targetRatio / imageAspect).coerceIn(minSpan, 1f)
                if (handle == 0) l = (r - actualW).coerceIn(0f, r - minSpan)
                else r = (l + actualW).coerceIn(l + minSpan, 1f)
            }
            else -> {
                b = (top + desiredH).coerceIn(top + minSpan, 1f)
                val actualW = ((b - top) * targetRatio / imageAspect).coerceIn(minSpan, 1f)
                if (handle == 3 || handle == 4) l = (r - actualW).coerceIn(0f, r - minSpan)
                else r = (l + actualW).coerceIn(l + minSpan, 1f)
            }
        }
    }

    return t.copy(cropLeft = l, cropTop = top, cropRight = r, cropBottom = b)
}
