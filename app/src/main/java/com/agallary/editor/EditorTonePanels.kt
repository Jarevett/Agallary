package com.agallary.editor

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.agallary.R
import com.agallary.ui.theme.GalleryTokens
import com.agallary.ui.theme.LocalGlass
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.roundToInt

/** Color adjustments panel: 12 precision sliders + Auto-Levels / Auto-Contrast chips. */
@Composable
fun ColorToolPanel(
    color: ColorAdjustments,
    onPreview: (ColorAdjustments) -> Unit,
    onCommit: (ColorAdjustments) -> Unit,
    onCommitCurrent: () -> Unit
) {
    var selectedParam by remember { mutableIntStateOf(0) }
    val params = listOf(
        R.string.editor_color_exposure,
        R.string.editor_color_brightness,
        R.string.editor_color_contrast,
        R.string.editor_color_saturation,
        R.string.editor_color_vibrance,
        R.string.editor_color_temperature,
        R.string.editor_color_tint,
        R.string.editor_color_hue,
        R.string.editor_color_highlights,
        R.string.editor_color_shadows,
        R.string.editor_color_gamma
    )

    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        // Quick Auto-Levels / Auto-Contrast + Reset row
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            EditorChip(
                label = stringResource(R.string.editor_auto_levels),
                selected = color.autoLevels,
                icon = EditorIcons.AutoFix,
                onClick = { onCommit(color.copy(autoLevels = !color.autoLevels, autoContrast = false)) }
            )
            EditorChip(
                label = stringResource(R.string.editor_auto_contrast),
                selected = color.autoContrast,
                icon = EditorIcons.AutoFix,
                onClick = { onCommit(color.copy(autoContrast = !color.autoContrast, autoLevels = false)) }
            )
            if (!color.isIdentity) {
                EditorChip(
                    label = stringResource(R.string.action_reset),
                    selected = false,
                    onClick = { onCommit(ColorAdjustments()) }
                )
            }
        }

        // Parameter selector strip
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            params.forEachIndexed { idx, resId ->
                EditorChip(
                    label = stringResource(resId),
                    selected = selectedParam == idx,
                    onClick = { selectedParam = idx }
                )
            }
        }

        // Active precision slider
        when (selectedParam) {
            0 -> EditorSlider(
                label = stringResource(R.string.editor_color_exposure),
                value = color.exposure,
                valueRange = -2f..2f,
                defaultValue = 0f,
                valueFormatter = { String.format("%+.2f EV", it) },
                onValueChange = { onPreview(color.copy(exposure = it)) },
                onValueChangeFinished = onCommitCurrent
            )
            1 -> EditorSlider(
                label = stringResource(R.string.editor_color_brightness),
                value = color.brightness,
                valueRange = -1f..1f,
                defaultValue = 0f,
                onValueChange = { onPreview(color.copy(brightness = it)) },
                onValueChangeFinished = onCommitCurrent
            )
            2 -> EditorSlider(
                label = stringResource(R.string.editor_color_contrast),
                value = color.contrast,
                valueRange = -1f..1f,
                defaultValue = 0f,
                onValueChange = { onPreview(color.copy(contrast = it)) },
                onValueChangeFinished = onCommitCurrent
            )
            3 -> EditorSlider(
                label = stringResource(R.string.editor_color_saturation),
                value = color.saturation,
                valueRange = -1f..1f,
                defaultValue = 0f,
                onValueChange = { onPreview(color.copy(saturation = it)) },
                onValueChangeFinished = onCommitCurrent
            )
            4 -> EditorSlider(
                label = stringResource(R.string.editor_color_vibrance),
                value = color.vibrance,
                valueRange = -1f..1f,
                defaultValue = 0f,
                onValueChange = { onPreview(color.copy(vibrance = it)) },
                onValueChangeFinished = onCommitCurrent
            )
            5 -> EditorSlider(
                label = stringResource(R.string.editor_color_temperature),
                value = color.temperature,
                valueRange = -1f..1f,
                defaultValue = 0f,
                onValueChange = { onPreview(color.copy(temperature = it)) },
                onValueChangeFinished = onCommitCurrent
            )
            6 -> EditorSlider(
                label = stringResource(R.string.editor_color_tint),
                value = color.tint,
                valueRange = -1f..1f,
                defaultValue = 0f,
                onValueChange = { onPreview(color.copy(tint = it)) },
                onValueChangeFinished = onCommitCurrent
            )
            7 -> EditorSlider(
                label = stringResource(R.string.editor_color_hue),
                value = color.hue,
                valueRange = -180f..180f,
                defaultValue = 0f,
                valueFormatter = { "${it.roundToInt()}°" },
                onValueChange = { onPreview(color.copy(hue = it)) },
                onValueChangeFinished = onCommitCurrent
            )
            8 -> EditorSlider(
                label = stringResource(R.string.editor_color_highlights),
                value = color.highlights,
                valueRange = -1f..1f,
                defaultValue = 0f,
                onValueChange = { onPreview(color.copy(highlights = it)) },
                onValueChangeFinished = onCommitCurrent
            )
            9 -> EditorSlider(
                label = stringResource(R.string.editor_color_shadows),
                value = color.shadows,
                valueRange = -1f..1f,
                defaultValue = 0f,
                onValueChange = { onPreview(color.copy(shadows = it)) },
                onValueChangeFinished = onCommitCurrent
            )
            else -> EditorSlider(
                label = stringResource(R.string.editor_color_gamma),
                value = color.gamma,
                valueRange = 0.2f..3.0f,
                defaultValue = 1f,
                valueFormatter = { String.format("%.2f", it) },
                onValueChange = { onPreview(color.copy(gamma = it)) },
                onValueChangeFinished = onCommitCurrent
            )
        }
    }
}

/** Interactive RGB / R / G / B monotone cubic spline curve editor with live histogram backdrop. */
@Composable
fun CurvesToolPanel(
    curves: CurvesState,
    histogram: HistogramData,
    onPreview: (CurvesState) -> Unit,
    onCommit: (CurvesState) -> Unit
) {
    var channel by remember { mutableStateOf(CurveChannel.RGB) }
    val latestCurves by rememberUpdatedState(curves)
    val scheme = MaterialTheme.colorScheme
    val spec = LocalGlass.current
    val pts = curves.pointsFor(channel)
    val curveColor = when (channel) {
        CurveChannel.RGB -> scheme.primary
        CurveChannel.RED -> Color(0xFFFF5A5F)
        CurveChannel.GREEN -> Color(0xFF38D39F)
        CurveChannel.BLUE -> Color(0xFF4CC9F0)
    }

    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            CurveChannel.entries.forEach { ch ->
                val lbl = when (ch) {
                    CurveChannel.RGB -> "RGB"
                    CurveChannel.RED -> "R"
                    CurveChannel.GREEN -> "G"
                    CurveChannel.BLUE -> "B"
                }
                EditorChip(
                    label = lbl,
                    selected = channel == ch,
                    onClick = { channel = ch }
                )
            }
            Spacer(Modifier.weight(1f))
            TextButton(onClick = { onCommit(curves.withChannel(channel, CurvesState.DEFAULT_CURVE)) }) {
                Text(stringResource(R.string.action_reset), style = MaterialTheme.typography.labelMedium)
            }
        }

        // Interactive Curve Graph Box
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(152.dp)
                .clip(GalleryTokens.ControlShape)
                .background(if (spec.dark) Color(0xFF0E1217).copy(alpha = 0.72f) else scheme.surfaceContainer)
                .border(0.85.dp, if (spec.isGlass) spec.hairline else spec.solidBorder, GalleryTokens.ControlShape)
        ) {
            EditorHistogramView(
                histogram = histogram,
                highlightChannel = channel,
                modifier = Modifier.fillMaxSize()
            )
            Canvas(
                modifier = Modifier
                    .fillMaxSize()
                    .pointerInput(channel) {
                        detectTapGestures(
                            onTap = { pos ->
                                val nx = (pos.x / size.width.coerceAtLeast(1)).coerceIn(0.02f, 0.98f)
                                val ny = (1f - pos.y / size.height.coerceAtLeast(1)).coerceIn(0f, 1f)
                                val cur = latestCurves.pointsFor(channel)
                                // Avoid adding on top of an existing point
                                val near = cur.indexOfFirst { hypot(it.x - nx, it.y - ny) < 0.08f }
                                if (near < 0 && cur.size < 10) {
                                    val next = (cur + CurvePoint(nx, ny)).sortedBy { it.x }
                                    onCommit(latestCurves.withChannel(channel, next))
                                }
                            },
                            onDoubleTap = { pos ->
                                val nx = (pos.x / size.width.coerceAtLeast(1)).coerceIn(0f, 1f)
                                val ny = (1f - pos.y / size.height.coerceAtLeast(1)).coerceIn(0f, 1f)
                                val cur = latestCurves.pointsFor(channel)
                                // Remove interior control point on double-tap
                                val idx = cur.indexOfFirst { hypot(it.x - nx, it.y - ny) < 0.11f }
                                if (idx > 0 && idx < cur.lastIndex) {
                                    val next = cur.toMutableList().apply { removeAt(idx) }
                                    onCommit(latestCurves.withChannel(channel, next))
                                }
                            }
                        )
                    }
                    .pointerInput(channel) {
                        var activeIdx = -1
                        var workingPts = latestCurves.pointsFor(channel)
                        detectDragGestures(
                            onDragStart = { pos ->
                                workingPts = latestCurves.pointsFor(channel)
                                val nx = (pos.x / size.width.coerceAtLeast(1)).coerceIn(0f, 1f)
                                val ny = (1f - pos.y / size.height.coerceAtLeast(1)).coerceIn(0f, 1f)
                                var best = -1
                                var bestD = 0.14f
                                workingPts.forEachIndexed { idx, pt ->
                                    val d = hypot(pt.x - nx, pt.y - ny)
                                    if (d < bestD) {
                                        bestD = d
                                        best = idx
                                    }
                                }
                                if (best >= 0) {
                                    activeIdx = best
                                } else if (workingPts.size < 10) {
                                    val inserted = (workingPts + CurvePoint(nx, ny)).sortedBy { it.x }
                                    activeIdx = inserted.indexOfFirst { abs(it.x - nx) < 1e-4f && abs(it.y - ny) < 1e-4f }
                                    workingPts = inserted
                                    onPreview(latestCurves.withChannel(channel, workingPts))
                                }
                            },
                            onDrag = { change, _ ->
                                if (activeIdx !in workingPts.indices) return@detectDragGestures
                                change.consume()
                                val nx = (change.position.x / size.width.coerceAtLeast(1)).coerceIn(0f, 1f)
                                val ny = (1f - change.position.y / size.height.coerceAtLeast(1)).coerceIn(0f, 1f)
                                val minX = if (activeIdx == 0) 0f else (workingPts[activeIdx - 1].x + 0.02f)
                                val maxX = if (activeIdx == workingPts.lastIndex) 1f else (workingPts[activeIdx + 1].x - 0.02f)
                                val clampedX = if (activeIdx == 0) nx.coerceIn(0f, maxX)
                                else if (activeIdx == workingPts.lastIndex) nx.coerceIn(minX, 1f)
                                else nx.coerceIn(minX, maxX)
                                val updated = workingPts.toMutableList().apply {
                                    this[activeIdx] = CurvePoint(clampedX, ny)
                                }
                                workingPts = updated
                                onPreview(latestCurves.withChannel(channel, workingPts))
                            },
                            onDragEnd = {
                                if (activeIdx >= 0) onCommit(latestCurves.withChannel(channel, workingPts))
                                activeIdx = -1
                            },
                            onDragCancel = { activeIdx = -1 }
                        )
                    }
            ) {
                val w = size.width
                val h = size.height
                val grid = scheme.onSurface.copy(alpha = 0.12f)
                for (i in 1..3) {
                    val x = w * i / 4f
                    val y = h * i / 4f
                    drawLine(grid, Offset(x, 0f), Offset(x, h), 1.dp.toPx())
                    drawLine(grid, Offset(0f, y), Offset(w, y), 1.dp.toPx())
                }
                // Diagonal identity guide
                drawLine(scheme.onSurface.copy(alpha = 0.18f), Offset(0f, h), Offset(w, 0f), 1.dp.toPx())

                // Render evaluated monotone cubic spline LUT
                val lut = EditorMath.buildCurveLut(pts)
                val path = Path()
                for (i in 0..255 step 2) {
                    val x = (i / 255f) * w
                    val y = (1f - lut[i] / 255f) * h
                    if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
                }
                path.lineTo(w, (1f - lut[255] / 255f) * h)
                drawPath(path, curveColor, style = Stroke(width = 2.4.dp.toPx(), cap = StrokeCap.Round))

                // Draw control nodes
                pts.forEach { pt ->
                    val cx = pt.x * w
                    val cy = (1f - pt.y) * h
                    drawCircle(Color.White, radius = 6.5.dp.toPx(), center = Offset(cx, cy))
                    drawCircle(curveColor, radius = 4.5.dp.toPx(), center = Offset(cx, cy))
                }
            }
        }
        Text(
            text = stringResource(R.string.editor_curves_hint),
            style = MaterialTheme.typography.bodySmall,
            color = scheme.onSurfaceVariant
        )
    }
}

/** Levels tool panel: live histogram + Input Black / Midtones (Gamma) / White + Output Black / White. */
@Composable
fun LevelsToolPanel(
    levels: LevelsState,
    histogram: HistogramData,
    onPreview: (LevelsState) -> Unit,
    onCommit: (LevelsState) -> Unit,
    onCommitCurrent: () -> Unit
) {
    val scheme = MaterialTheme.colorScheme
    val spec = LocalGlass.current
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        EditorSectionHeader(
            title = stringResource(R.string.editor_tool_levels),
            trailing = {
                if (!levels.isIdentity) {
                    TextButton(onClick = { onCommit(LevelsState()) }) {
                        Text(stringResource(R.string.action_reset), style = MaterialTheme.typography.labelMedium)
                    }
                }
            }
        )
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(74.dp)
                .clip(GalleryTokens.ControlShape)
                .background(if (spec.dark) Color(0xFF0E1217).copy(alpha = 0.72f) else scheme.surfaceContainer)
                .border(0.85.dp, if (spec.isGlass) spec.hairline else spec.solidBorder, GalleryTokens.ControlShape)
        ) {
            EditorHistogramView(histogram = histogram, modifier = Modifier.fillMaxSize())
            Canvas(modifier = Modifier.fillMaxSize()) {
                val bx = levels.inBlack * size.width
                val wx = levels.inWhite * size.width
                drawLine(Color.Black.copy(alpha = 0.7f), Offset(bx, 0f), Offset(bx, size.height), 2.dp.toPx())
                drawLine(Color.White.copy(alpha = 0.85f), Offset(wx, 0f), Offset(wx, size.height), 2.dp.toPx())
            }
        }
        EditorSlider(
            label = stringResource(R.string.editor_levels_in_black),
            value = levels.inBlack,
            valueRange = 0f..0.90f,
            defaultValue = 0f,
            valueFormatter = { "${(it * 255f).roundToInt()}" },
            onValueChange = { v -> onPreview(levels.copy(inBlack = v.coerceAtMost(levels.inWhite - 0.05f))) },
            onValueChangeFinished = onCommitCurrent
        )
        EditorSlider(
            label = stringResource(R.string.editor_levels_midtones),
            value = levels.inMid,
            valueRange = 0.2f..3.0f,
            defaultValue = 1f,
            valueFormatter = { String.format("%.2f", it) },
            onValueChange = { onPreview(levels.copy(inMid = it)) },
            onValueChangeFinished = onCommitCurrent
        )
        EditorSlider(
            label = stringResource(R.string.editor_levels_in_white),
            value = levels.inWhite,
            valueRange = 0.10f..1f,
            defaultValue = 1f,
            valueFormatter = { "${(it * 255f).roundToInt()}" },
            onValueChange = { v -> onPreview(levels.copy(inWhite = v.coerceAtLeast(levels.inBlack + 0.05f))) },
            onValueChangeFinished = onCommitCurrent
        )
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            EditorSlider(
                label = stringResource(R.string.editor_levels_out_black),
                value = levels.outBlack,
                valueRange = 0f..1f,
                defaultValue = 0f,
                valueFormatter = { "${(it * 255f).roundToInt()}" },
                onValueChange = { onPreview(levels.copy(outBlack = it)) },
                onValueChangeFinished = onCommitCurrent,
                modifier = Modifier.weight(1f)
            )
            EditorSlider(
                label = stringResource(R.string.editor_levels_out_white),
                value = levels.outWhite,
                valueRange = 0f..1f,
                defaultValue = 1f,
                valueFormatter = { "${(it * 255f).roundToInt()}" },
                onValueChange = { onPreview(levels.copy(outWhite = it)) },
                onValueChangeFinished = onCommitCurrent,
                modifier = Modifier.weight(1f)
            )
        }
    }
}

/** Effects & Presets panel: 10 curated filter presets + 9 pro spatial/artistic effects. */
@Composable
fun EffectsToolPanel(
    effects: EffectsState,
    onPreview: (EffectsState) -> Unit,
    onCommit: (EffectsState) -> Unit,
    onCommitCurrent: () -> Unit
) {
    var tab by remember { mutableIntStateOf(0) } // 0 = Presets, 1 = Pro Effects
    var selectedEffect by remember { mutableIntStateOf(0) }

    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            EditorChip(
                label = stringResource(R.string.editor_effects_tab_presets),
                selected = tab == 0,
                onClick = { tab = 0 }
            )
            EditorChip(
                label = stringResource(R.string.editor_effects_tab_pro),
                selected = tab == 1,
                onClick = { tab = 1 }
            )
            Spacer(Modifier.weight(1f))
            if (!effects.isIdentity) {
                TextButton(onClick = { onCommit(EffectsState()) }) {
                    Text(stringResource(R.string.action_reset), style = MaterialTheme.typography.labelMedium)
                }
            }
        }

        if (tab == 0) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                FilterPreset.entries.forEach { preset ->
                    val labelRes = when (preset) {
                        FilterPreset.ORIGINAL -> R.string.editor_preset_original
                        FilterPreset.VIVID -> R.string.editor_preset_vivid
                        FilterPreset.SOFT -> R.string.editor_preset_soft
                        FilterPreset.FILM -> R.string.editor_preset_film
                        FilterPreset.VINTAGE -> R.string.editor_preset_vintage
                        FilterPreset.BW_HIGH_CONTRAST -> R.string.editor_preset_bw
                        FilterPreset.JAPANESE -> R.string.editor_preset_japanese
                        FilterPreset.COOL -> R.string.editor_preset_cool
                        FilterPreset.WARM_SUN -> R.string.editor_preset_warm
                        FilterPreset.CINEMA -> R.string.editor_preset_cinema
                    }
                    EditorChip(
                        label = stringResource(labelRes),
                        selected = effects.preset == preset,
                        onClick = { onCommit(effects.copy(preset = preset)) }
                    )
                }
            }
            if (effects.preset != FilterPreset.ORIGINAL) {
                EditorSlider(
                    label = stringResource(R.string.editor_preset_intensity),
                    value = effects.presetIntensity,
                    valueRange = 0f..1f,
                    defaultValue = 1f,
                    valueFormatter = { "${(it * 100f).roundToInt()}%" },
                    onValueChange = { onPreview(effects.copy(presetIntensity = it)) },
                    onValueChangeFinished = onCommitCurrent
                )
            }
        } else {
            val proItems = listOf(
                R.string.editor_fx_blur,
                R.string.editor_fx_sharpen,
                R.string.editor_fx_vignette,
                R.string.editor_fx_grain,
                R.string.editor_fx_sketch,
                R.string.editor_fx_oil,
                R.string.editor_fx_posterize,
                R.string.editor_fx_pixelate,
                R.string.editor_fx_invert
            )
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                proItems.forEachIndexed { idx, resId ->
                    EditorChip(
                        label = stringResource(resId),
                        selected = selectedEffect == idx,
                        onClick = { selectedEffect = idx }
                    )
                }
            }
            when (selectedEffect) {
                0 -> EditorSlider(
                    label = stringResource(R.string.editor_fx_blur),
                    value = effects.blurRadius,
                    valueRange = 0f..25f,
                    defaultValue = 0f,
                    valueFormatter = { "${it.roundToInt()} px" },
                    onValueChange = { onPreview(effects.copy(blurRadius = it)) },
                    onValueChangeFinished = onCommitCurrent
                )
                1 -> EditorSlider(
                    label = stringResource(R.string.editor_fx_sharpen),
                    value = effects.sharpen,
                    valueRange = 0f..1f,
                    defaultValue = 0f,
                    valueFormatter = { "${(it * 100f).roundToInt()}%" },
                    onValueChange = { onPreview(effects.copy(sharpen = it)) },
                    onValueChangeFinished = onCommitCurrent
                )
                2 -> EditorSlider(
                    label = stringResource(R.string.editor_fx_vignette),
                    value = effects.vignette,
                    valueRange = 0f..1f,
                    defaultValue = 0f,
                    valueFormatter = { "${(it * 100f).roundToInt()}%" },
                    onValueChange = { onPreview(effects.copy(vignette = it)) },
                    onValueChangeFinished = onCommitCurrent
                )
                3 -> EditorSlider(
                    label = stringResource(R.string.editor_fx_grain),
                    value = effects.grain,
                    valueRange = 0f..1f,
                    defaultValue = 0f,
                    valueFormatter = { "${(it * 100f).roundToInt()}%" },
                    onValueChange = { onPreview(effects.copy(grain = it)) },
                    onValueChangeFinished = onCommitCurrent
                )
                4 -> EditorSlider(
                    label = stringResource(R.string.editor_fx_sketch),
                    value = effects.sketch,
                    valueRange = 0f..1f,
                    defaultValue = 0f,
                    valueFormatter = { "${(it * 100f).roundToInt()}%" },
                    onValueChange = { onPreview(effects.copy(sketch = it)) },
                    onValueChangeFinished = onCommitCurrent
                )
                5 -> EditorSlider(
                    label = stringResource(R.string.editor_fx_oil),
                    value = effects.oilPaint,
                    valueRange = 0f..1f,
                    defaultValue = 0f,
                    valueFormatter = { "${(it * 100f).roundToInt()}%" },
                    onValueChange = { onPreview(effects.copy(oilPaint = it)) },
                    onValueChangeFinished = onCommitCurrent
                )
                6 -> EditorSlider(
                    label = stringResource(R.string.editor_fx_posterize),
                    value = effects.posterize.toFloat(),
                    valueRange = 0f..16f,
                    defaultValue = 0f,
                    valueFormatter = { v -> if (v.roundToInt() < 2) "Off" else "${v.roundToInt()}" },
                    onValueChange = { v ->
                        val lvl = v.roundToInt()
                        onPreview(effects.copy(posterize = if (lvl < 2) 0 else lvl))
                    },
                    onValueChangeFinished = onCommitCurrent
                )
                7 -> EditorSlider(
                    label = stringResource(R.string.editor_fx_pixelate),
                    value = effects.pixelate,
                    valueRange = 0f..1f,
                    defaultValue = 0f,
                    valueFormatter = { "${(it * 100f).roundToInt()}%" },
                    onValueChange = { onPreview(effects.copy(pixelate = it)) },
                    onValueChangeFinished = onCommitCurrent
                )
                else -> Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = stringResource(R.string.editor_fx_invert),
                        style = MaterialTheme.typography.bodyMedium,
                        modifier = Modifier.weight(1f)
                    )
                    Switch(
                        checked = effects.invert,
                        onCheckedChange = { onCommit(effects.copy(invert = it)) }
                    )
                }
            }
        }
    }
}
