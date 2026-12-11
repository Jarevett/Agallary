package com.agallary.editor

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.agallary.R
import com.agallary.ui.components.TactileIconButton
import com.agallary.ui.theme.tabular
import kotlin.math.roundToInt

/** Crop, Straighten (-45°..+45°), 90° Rotation, and H/V Flip panel. */
@Composable
fun CropTransformPanel(
    transform: TransformState,
    imageAspect: Float,
    onPreview: (TransformState) -> Unit,
    onCommit: (TransformState) -> Unit,
    onCommitCurrent: () -> Unit
) {
    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        // Aspect ratio strip
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            CropAspectRatio.entries.forEach { ar ->
                val label = when (ar) {
                    CropAspectRatio.FREE -> stringResource(R.string.editor_crop_free)
                    CropAspectRatio.ORIGINAL -> stringResource(R.string.editor_crop_original)
                    CropAspectRatio.SQUARE_1_1 -> "1:1"
                    CropAspectRatio.RATIO_4_3 -> "4:3"
                    CropAspectRatio.RATIO_3_2 -> "3:2"
                    CropAspectRatio.RATIO_16_9 -> "16:9"
                    CropAspectRatio.RATIO_9_16 -> "9:16"
                    CropAspectRatio.RATIO_4_5 -> "4:5"
                }
                EditorChip(
                    label = label,
                    selected = transform.aspectRatio == ar,
                    onClick = {
                        val next = when (ar) {
                            CropAspectRatio.FREE -> transform.copy(aspectRatio = ar)
                            CropAspectRatio.ORIGINAL -> {
                                val c = EditorMath.centeredCropForAspect(imageAspect, imageAspect)
                                transform.copy(
                                    aspectRatio = ar,
                                    cropLeft = c.cropLeft, cropTop = c.cropTop,
                                    cropRight = c.cropRight, cropBottom = c.cropBottom
                                )
                            }
                            else -> {
                                val c = EditorMath.centeredCropForAspect(imageAspect, ar.ratio ?: 1f)
                                transform.copy(
                                    aspectRatio = ar,
                                    cropLeft = c.cropLeft, cropTop = c.cropTop,
                                    cropRight = c.cropRight, cropBottom = c.cropBottom
                                )
                            }
                        }
                        onCommit(next)
                    }
                )
            }
        }

        // Straighten angle slider (-45° .. +45°)
        EditorSlider(
            label = stringResource(R.string.editor_crop_straighten),
            value = transform.straightenDeg,
            valueRange = -45f..45f,
            defaultValue = 0f,
            valueFormatter = { String.format("%+.1f°", it) },
            onValueChange = { onPreview(transform.copy(straightenDeg = it)) },
            onValueChangeFinished = onCommitCurrent
        )

        // 90° Rotate + Flip H/V + Reset actions
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            EditorChip(
                label = "-90°",
                selected = false,
                icon = EditorIcons.RotateLeft,
                onClick = { onCommit(transform.copy(rotation90 = (transform.rotation90 + 270) % 360)) }
            )
            EditorChip(
                label = "+90°",
                selected = false,
                icon = EditorIcons.RotateRight,
                onClick = { onCommit(transform.copy(rotation90 = (transform.rotation90 + 90) % 360)) }
            )
            EditorChip(
                label = stringResource(R.string.editor_flip_h),
                selected = transform.flipH,
                icon = EditorIcons.FlipH,
                onClick = { onCommit(transform.copy(flipH = !transform.flipH)) }
            )
            EditorChip(
                label = stringResource(R.string.editor_flip_v),
                selected = transform.flipV,
                icon = EditorIcons.FlipV,
                onClick = { onCommit(transform.copy(flipV = !transform.flipV)) }
            )
            if (!transform.isIdentity) {
                EditorChip(
                    label = stringResource(R.string.action_reset),
                    selected = false,
                    onClick = { onCommit(TransformState()) }
                )
            }
        }
    }
}

/** 4-Corner Perspective Correction panel + quick vertical/horizontal keystone tilt sliders. */
@Composable
fun PerspectivePanel(
    transform: TransformState,
    onPreview: (TransformState) -> Unit,
    onCommit: (TransformState) -> Unit,
    onCommitCurrent: () -> Unit
) {
    var tiltV by remember(transform) {
        mutableFloatStateOf(((transform.perspectiveTL.x - transform.perspectiveBL.x) * 2.5f).coerceIn(-1f, 1f))
    }
    var tiltH by remember(transform) {
        mutableFloatStateOf(((transform.perspectiveTL.y - transform.perspectiveTR.y) * 2.5f).coerceIn(-1f, 1f))
    }

    fun applyKeystone(v: Float, h: Float): TransformState {
        val topInset = (v.coerceAtLeast(0f) * 0.25f)
        val botInset = ((-v).coerceAtLeast(0f) * 0.25f)
        val leftInset = (h.coerceAtLeast(0f) * 0.25f)
        val rightInset = ((-h).coerceAtLeast(0f) * 0.25f)
        return transform.copy(
            perspectiveTL = NormPoint(topInset, leftInset),
            perspectiveTR = NormPoint(1f - topInset, rightInset),
            perspectiveBR = NormPoint(1f - botInset, 1f - rightInset),
            perspectiveBL = NormPoint(botInset, 1f - leftInset)
        )
    }

    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        EditorSectionHeader(
            title = stringResource(R.string.editor_perspective_hint),
            trailing = {
                if (transform.hasPerspective) {
                    TextButton(onClick = {
                        tiltV = 0f
                        tiltH = 0f
                        onCommit(
                            transform.copy(
                                perspectiveTL = NormPoint(0f, 0f),
                                perspectiveTR = NormPoint(1f, 0f),
                                perspectiveBR = NormPoint(1f, 1f),
                                perspectiveBL = NormPoint(0f, 1f)
                            )
                        )
                    }) {
                        Text(stringResource(R.string.action_reset), style = MaterialTheme.typography.labelMedium)
                    }
                }
            }
        )
        EditorSlider(
            label = stringResource(R.string.editor_perspective_vertical),
            value = tiltV,
            valueRange = -1f..1f,
            defaultValue = 0f,
            onValueChange = { v ->
                tiltV = v
                onPreview(applyKeystone(v, tiltH))
            },
            onValueChangeFinished = onCommitCurrent
        )
        EditorSlider(
            label = stringResource(R.string.editor_perspective_horizontal),
            value = tiltH,
            valueRange = -1f..1f,
            defaultValue = 0f,
            onValueChange = { h ->
                tiltH = h
                onPreview(applyKeystone(tiltV, h))
            },
            onValueChangeFinished = onCommitCurrent
        )
    }
}

/** Resize panel: pixel width/height inputs, aspect-ratio lock, and percentage presets. */
@Composable
fun ResizePanel(
    baseWidth: Int,
    baseHeight: Int,
    resize: ResizeState,
    onCommit: (ResizeState) -> Unit
) {
    val curW = if (resize.enabled && resize.targetWidth > 0) resize.targetWidth else baseWidth
    val curH = if (resize.enabled && resize.targetHeight > 0) resize.targetHeight else baseHeight
    var wText by remember(curW) { mutableStateOf(curW.toString()) }
    var hText by remember(curH) { mutableStateOf(curH.toString()) }

    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            OutlinedTextField(
                value = wText,
                onValueChange = { input ->
                    val clean = input.filter { it.isDigit() }.take(5)
                    wText = clean
                    clean.toIntOrNull()?.takeIf { it >= 16 }?.let { nw ->
                        val (rw, rh) = EditorMath.computeResizeDimensions(
                            srcW = baseWidth,
                            srcH = baseHeight,
                            reqW = nw,
                            reqH = if (resize.lockAspect) null else curH,
                            lockAspect = resize.lockAspect
                        )
                        hText = rh.toString()
                        onCommit(resize.copy(enabled = true, targetWidth = rw, targetHeight = rh, percent = ((rw * 100f) / baseWidth.coerceAtLeast(1)).roundToInt()))
                    }
                },
                label = { Text(stringResource(R.string.editor_resize_width)) },
                singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                modifier = Modifier.weight(1f)
            )
            TactileIconButton(onClick = { onCommit(resize.copy(lockAspect = !resize.lockAspect)) }) {
                Icon(
                    imageVector = if (resize.lockAspect) Icons.Default.Lock else EditorIcons.LockOpen,
                    contentDescription = stringResource(R.string.editor_resize_lock_aspect),
                    tint = if (resize.lockAspect) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            OutlinedTextField(
                value = hText,
                onValueChange = { input ->
                    val clean = input.filter { it.isDigit() }.take(5)
                    hText = clean
                    clean.toIntOrNull()?.takeIf { it >= 16 }?.let { nh ->
                        val (rw, rh) = EditorMath.computeResizeDimensions(
                            srcW = baseWidth,
                            srcH = baseHeight,
                            reqW = if (resize.lockAspect) null else curW,
                            reqH = nh,
                            lockAspect = resize.lockAspect
                        )
                        wText = rw.toString()
                        onCommit(resize.copy(enabled = true, targetWidth = rw, targetHeight = rh, percent = ((rw * 100f) / baseWidth.coerceAtLeast(1)).roundToInt()))
                    }
                },
                label = { Text(stringResource(R.string.editor_resize_height)) },
                singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                modifier = Modifier.weight(1f)
            )
        }

        // Quick percentage presets
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            listOf(25, 50, 75, 100, 150, 200).forEach { pct ->
                val isSel = if (!resize.enabled) pct == 100 else resize.percent == pct
                EditorChip(
                    label = "$pct%",
                    selected = isSel,
                    onClick = {
                        if (pct == 100) {
                            wText = baseWidth.toString()
                            hText = baseHeight.toString()
                            onCommit(ResizeState(enabled = false, targetWidth = baseWidth, targetHeight = baseHeight, percent = 100, lockAspect = resize.lockAspect))
                        } else {
                            val nw = (baseWidth * pct / 100f).roundToInt().coerceIn(16, 16384)
                            val nh = (baseHeight * pct / 100f).roundToInt().coerceIn(16, 16384)
                            wText = nw.toString()
                            hText = nh.toString()
                            onCommit(resize.copy(enabled = true, targetWidth = nw, targetHeight = nh, percent = pct))
                        }
                    }
                )
            }
        }
        Text(
            text = stringResource(R.string.editor_resize_summary, baseWidth, baseHeight, curW, curH),
            style = MaterialTheme.typography.labelMedium.tabular(),
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

/** Draw & Retouch panel: Freehand Pen, Eraser, Clone Stamp, Local Mosaic Brush, Local Blur Brush. */
@Composable
fun DrawRetouchPanel(
    brushMode: BrushMode,
    onBrushModeChange: (BrushMode) -> Unit,
    colorArgb: Int,
    onColorChange: (Int) -> Unit,
    sizeFraction: Float,
    onSizeChange: (Float) -> Unit,
    opacity: Float,
    onOpacityChange: (Float) -> Unit,
    softness: Float,
    onSoftnessChange: (Float) -> Unit,
    strokeCount: Int,
    onClearStrokes: () -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            EditorChip(
                label = stringResource(R.string.editor_brush_pen),
                selected = brushMode == BrushMode.PEN,
                icon = EditorIcons.Brush,
                onClick = { onBrushModeChange(BrushMode.PEN) }
            )
            EditorChip(
                label = stringResource(R.string.editor_brush_eraser),
                selected = brushMode == BrushMode.ERASER,
                icon = EditorIcons.Eraser,
                onClick = { onBrushModeChange(BrushMode.ERASER) }
            )
            EditorChip(
                label = stringResource(R.string.editor_brush_clone),
                selected = brushMode == BrushMode.CLONE_STAMP,
                icon = EditorIcons.CloneStamp,
                onClick = { onBrushModeChange(BrushMode.CLONE_STAMP) }
            )
            EditorChip(
                label = stringResource(R.string.editor_brush_mosaic),
                selected = brushMode == BrushMode.MOSAIC_BRUSH,
                icon = EditorIcons.Mosaic,
                onClick = { onBrushModeChange(BrushMode.MOSAIC_BRUSH) }
            )
            EditorChip(
                label = stringResource(R.string.editor_brush_blur),
                selected = brushMode == BrushMode.BLUR_BRUSH,
                icon = EditorIcons.Blur,
                onClick = { onBrushModeChange(BrushMode.BLUR_BRUSH) }
            )
            if (strokeCount > 0) {
                EditorChip(
                    label = stringResource(R.string.action_clear),
                    selected = false,
                    onClick = onClearStrokes
                )
            }
        }

        if (brushMode == BrushMode.CLONE_STAMP) {
            Text(
                text = stringResource(R.string.editor_clone_hint),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.primary
            )
        }

        if (brushMode == BrushMode.PEN) {
            EditorColorSwatchRow(selectedArgb = colorArgb, onSelect = onColorChange)
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            EditorSlider(
                label = stringResource(R.string.editor_brush_size),
                value = sizeFraction,
                valueRange = 0.008f..0.15f,
                defaultValue = 0.035f,
                valueFormatter = { "${(it * 1000f).roundToInt()}" },
                onValueChange = onSizeChange,
                modifier = Modifier.weight(1f)
            )
            EditorSlider(
                label = stringResource(R.string.editor_brush_opacity),
                value = opacity,
                valueRange = 0.1f..1f,
                defaultValue = 1f,
                valueFormatter = { "${(it * 100f).roundToInt()}%" },
                onValueChange = onOpacityChange,
                modifier = Modifier.weight(1f)
            )
        }
        EditorSlider(
            label = stringResource(R.string.editor_brush_softness),
            value = softness,
            valueRange = 0f..1f,
            defaultValue = 0.25f,
            valueFormatter = { "${(it * 100f).roundToInt()}%" },
            onValueChange = onSoftnessChange
        )
    }
}

/** Overlays panel: Add Text, Shapes (Rect/Oval/Line/Arrow/Star/Polygon), Watermark/Sticker image + Layer inspector. */
@Composable
fun OverlaysPanel(
    overlays: List<OverlayLayer>,
    selectedId: Long?,
    onSelect: (Long?) -> Unit,
    onAddText: () -> Unit,
    onAddShape: (ShapeKind) -> Unit,
    onPickWatermark: () -> Unit,
    onUpdateLayer: (OverlayLayer) -> Unit,
    onDeleteLayer: (Long) -> Unit
) {
    val selected = overlays.firstOrNull { it.id == selectedId }
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        // Add buttons row
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            EditorChip(
                label = stringResource(R.string.editor_add_text),
                selected = false,
                icon = EditorIcons.TextFields,
                onClick = onAddText
            )
            EditorChip(
                label = stringResource(R.string.editor_add_watermark),
                selected = false,
                icon = EditorIcons.AddPhoto,
                onClick = onPickWatermark
            )
            ShapeKind.entries.forEach { kind ->
                val res = when (kind) {
                    ShapeKind.RECT -> R.string.editor_shape_rect
                    ShapeKind.OVAL -> R.string.editor_shape_oval
                    ShapeKind.LINE -> R.string.editor_shape_line
                    ShapeKind.ARROW -> R.string.editor_shape_arrow
                    ShapeKind.STAR -> R.string.editor_shape_star
                    ShapeKind.POLYGON -> R.string.editor_shape_polygon
                }
                EditorChip(
                    label = stringResource(res),
                    selected = false,
                    icon = EditorIcons.Shapes,
                    onClick = { onAddShape(kind) }
                )
            }
        }

        if (selected == null) {
            Text(
                text = stringResource(R.string.editor_overlay_hint),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            if (overlays.isNotEmpty()) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    overlays.forEachIndexed { i, layer ->
                        val title = when (layer) {
                            is OverlayLayer.TextLayer -> layer.text.take(10).ifBlank { "T${i + 1}" }
                            is OverlayLayer.ShapeLayer -> layer.kind.name
                            is OverlayLayer.ImageLayer -> stringResource(R.string.editor_add_watermark)
                        }
                        EditorChip(
                            label = "#${i + 1} $title",
                            selected = false,
                            onClick = { onSelect(layer.id) }
                        )
                    }
                }
            }
        } else {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = stringResource(R.string.editor_layer_selected),
                    style = MaterialTheme.typography.titleSmall,
                    modifier = Modifier.weight(1f)
                )
                TactileIconButton(onClick = { onDeleteLayer(selected.id) }) {
                    Icon(Icons.Default.Delete, contentDescription = stringResource(R.string.action_delete), tint = MaterialTheme.colorScheme.error)
                }
            }

            when (selected) {
                is OverlayLayer.TextLayer -> {
                    OutlinedTextField(
                        value = selected.text,
                        onValueChange = { onUpdateLayer(selected.copy(text = it)) },
                        label = { Text(stringResource(R.string.editor_text_content)) },
                        maxLines = 3,
                        modifier = Modifier.fillMaxWidth()
                    )
                    // Font & Alignment chips
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        EditorFontStyle.entries.forEach { fs ->
                            EditorChip(
                                label = fs.name,
                                selected = selected.fontStyle == fs,
                                onClick = { onUpdateLayer(selected.copy(fontStyle = fs)) }
                            )
                        }
                        EditorTextAlign.entries.forEach { al ->
                            EditorChip(
                                label = al.name,
                                selected = selected.align == al,
                                onClick = { onUpdateLayer(selected.copy(align = al)) }
                            )
                        }
                        EditorChip(
                            label = stringResource(R.string.editor_text_shadow),
                            selected = selected.shadowEnabled,
                            onClick = { onUpdateLayer(selected.copy(shadowEnabled = !selected.shadowEnabled)) }
                        )
                    }
                    EditorColorSwatchRow(
                        selectedArgb = selected.colorArgb,
                        onSelect = { onUpdateLayer(selected.copy(colorArgb = it)) }
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        EditorSlider(
                            label = stringResource(R.string.editor_text_stroke),
                            value = selected.strokeWidth,
                            valueRange = 0f..8f,
                            defaultValue = 0f,
                            valueFormatter = { String.format("%.1f", it) },
                            onValueChange = { onUpdateLayer(selected.copy(strokeWidth = it)) },
                            modifier = Modifier.weight(1f)
                        )
                        EditorSlider(
                            label = stringResource(R.string.editor_text_bubble),
                            value = selected.bgAlpha,
                            valueRange = 0f..1f,
                            defaultValue = 0f,
                            valueFormatter = { "${(it * 100f).roundToInt()}%" },
                            onValueChange = { onUpdateLayer(selected.copy(bgAlpha = it)) },
                            modifier = Modifier.weight(1f)
                        )
                    }
                }

                is OverlayLayer.ShapeLayer -> {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        EditorChip(
                            label = stringResource(R.string.editor_shape_fill),
                            selected = selected.fillEnabled,
                            onClick = { onUpdateLayer(selected.copy(fillEnabled = !selected.fillEnabled)) }
                        )
                    }
                    EditorColorSwatchRow(
                        selectedArgb = selected.strokeColorArgb,
                        onSelect = { col -> onUpdateLayer(selected.copy(strokeColorArgb = col, fillColorArgb = col)) }
                    )
                    EditorSlider(
                        label = stringResource(R.string.editor_shape_stroke_width),
                        value = selected.strokeWidth,
                        valueRange = 1f..20f,
                        defaultValue = 5f,
                        valueFormatter = { "${it.roundToInt()} px" },
                        onValueChange = { onUpdateLayer(selected.copy(strokeWidth = it)) }
                    )
                }

                is OverlayLayer.ImageLayer -> Unit
            }

            EditorSlider(
                label = stringResource(R.string.editor_brush_opacity),
                value = selected.opacity,
                valueRange = 0.1f..1f,
                defaultValue = 1f,
                valueFormatter = { "${(it * 100f).roundToInt()}%" },
                onValueChange = { onUpdateLayer(selected.withOpacity(it)) }
            )
        }
    }
}

/** Frame / Border panel: None, Solid, Rounded, Polaroid (with caption), Film strip. */
@Composable
fun FramePanel(
    frame: FrameState,
    onPreview: (FrameState) -> Unit,
    onCommit: (FrameState) -> Unit,
    onCommitCurrent: () -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            FrameStyle.entries.forEach { st ->
                val res = when (st) {
                    FrameStyle.NONE -> R.string.editor_frame_none
                    FrameStyle.SOLID -> R.string.editor_frame_solid
                    FrameStyle.ROUNDED -> R.string.editor_frame_rounded
                    FrameStyle.POLAROID -> R.string.editor_frame_polaroid
                    FrameStyle.FILM -> R.string.editor_frame_film
                }
                EditorChip(
                    label = stringResource(res),
                    selected = frame.style == st,
                    onClick = { onCommit(frame.copy(style = st)) }
                )
            }
        }
        if (frame.style != FrameStyle.NONE) {
            EditorColorSwatchRow(
                selectedArgb = frame.colorArgb,
                onSelect = { onCommit(frame.copy(colorArgb = it)) }
            )
            EditorSlider(
                label = stringResource(R.string.editor_frame_width),
                value = frame.widthFraction,
                valueRange = 0.01f..0.22f,
                defaultValue = 0.06f,
                valueFormatter = { "${(it * 100f).roundToInt()}%" },
                onValueChange = { onPreview(frame.copy(widthFraction = it)) },
                onValueChangeFinished = onCommitCurrent
            )
            if (frame.style == FrameStyle.ROUNDED) {
                EditorSlider(
                    label = stringResource(R.string.editor_frame_radius),
                    value = frame.cornerRadiusFraction,
                    valueRange = 0f..0.25f,
                    defaultValue = 0.05f,
                    valueFormatter = { "${(it * 100f).roundToInt()}%" },
                    onValueChange = { onPreview(frame.copy(cornerRadiusFraction = it)) },
                    onValueChangeFinished = onCommitCurrent
                )
            }
            if (frame.style == FrameStyle.POLAROID) {
                OutlinedTextField(
                    value = frame.caption,
                    onValueChange = { onCommit(frame.copy(caption = it)) },
                    label = { Text(stringResource(R.string.editor_frame_caption)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
            }
        }
    }
}

/** EXIF Metadata panel: Keep Original / Strip All / Edit fields + Strip GPS toggle. */
@Composable
fun ExifPanel(
    exif: ExifEditState,
    onCommit: (ExifEditState) -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            EditorChip(
                label = stringResource(R.string.editor_exif_keep),
                selected = exif.mode == ExifMode.KEEP,
                onClick = { onCommit(exif.copy(mode = ExifMode.KEEP)) }
            )
            EditorChip(
                label = stringResource(R.string.editor_exif_strip),
                selected = exif.mode == ExifMode.STRIP,
                onClick = { onCommit(exif.copy(mode = ExifMode.STRIP)) }
            )
            EditorChip(
                label = stringResource(R.string.editor_exif_edit),
                selected = exif.mode == ExifMode.EDIT,
                onClick = { onCommit(exif.copy(mode = ExifMode.EDIT)) }
            )
        }

        if (exif.mode != ExifMode.STRIP) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = stringResource(R.string.editor_exif_strip_gps),
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.weight(1f)
                )
                Switch(
                    checked = exif.stripGps,
                    onCheckedChange = { onCommit(exif.copy(stripGps = it)) }
                )
            }
        }

        if (exif.mode == ExifMode.EDIT) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = exif.make,
                    onValueChange = { onCommit(exif.copy(make = it)) },
                    label = { Text(stringResource(R.string.editor_exif_make)) },
                    singleLine = true,
                    modifier = Modifier.weight(1f)
                )
                OutlinedTextField(
                    value = exif.model,
                    onValueChange = { onCommit(exif.copy(model = it)) },
                    label = { Text(stringResource(R.string.editor_exif_model)) },
                    singleLine = true,
                    modifier = Modifier.weight(1f)
                )
            }
            OutlinedTextField(
                value = exif.dateTime,
                onValueChange = { onCommit(exif.copy(dateTime = it)) },
                label = { Text(stringResource(R.string.editor_exif_datetime)) },
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = exif.artist,
                    onValueChange = { onCommit(exif.copy(artist = it)) },
                    label = { Text(stringResource(R.string.editor_exif_artist)) },
                    singleLine = true,
                    modifier = Modifier.weight(1f)
                )
                OutlinedTextField(
                    value = exif.description,
                    onValueChange = { onCommit(exif.copy(description = it)) },
                    label = { Text(stringResource(R.string.editor_exif_desc)) },
                    singleLine = true,
                    modifier = Modifier.weight(1f)
                )
            }
        } else if (exif.mode == ExifMode.KEEP) {
            val summary = listOfNotNull(
                exif.make.takeIf { it.isNotBlank() },
                exif.model.takeIf { it.isNotBlank() },
                exif.dateTime.takeIf { it.isNotBlank() },
                exif.artist.takeIf { it.isNotBlank() },
                exif.description.takeIf { it.isNotBlank() },
                exif.shootingSummary.takeIf { it.isNotBlank() }
            ).joinToString(" · ")
            Text(
                text = summary.ifBlank { stringResource(R.string.editor_exif_empty) },
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}
