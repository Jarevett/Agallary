package com.agallary.editor

import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Fill
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.agallary.ui.theme.LocalGlass
import com.agallary.ui.theme.Motion
import com.agallary.ui.theme.pressScale
import com.agallary.ui.theme.tabular
import kotlin.math.abs

/** Shared curated color swatch palette for brush, text, shapes, and frames. */
internal val EditorColorSwatches: List<Int> = listOf(
    0xFFFFFFFF.toInt(),
    0xFF14181C.toInt(),
    0xFFF4EFE6.toInt(),
    0xFF7EE0BA.toInt(),
    0xFF00695A.toInt(),
    0xFFFF5A5F.toInt(),
    0xFFFF9F1C.toInt(),
    0xFFFFD166.toInt(),
    0xFF4CC9F0.toInt(),
    0xFF4361EE.toInt(),
    0xFF9B5DE5.toInt(),
    0xFFF15BB5.toInt()
)

/**
 * Optical glass selectable chip aligned with Agallary's Glass / Transparent / Solid design system.
 */
@Composable
fun EditorChip(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    icon: ImageVector? = null,
    enabled: Boolean = true
) {
    val spec = LocalGlass.current
    val scheme = MaterialTheme.colorScheme
    val source = remember { MutableInteractionSource() }
    val bg by animateColorAsState(
        targetValue = when {
            selected && spec.isGlass -> scheme.primaryContainer.copy(alpha = if (spec.dark) 0.85f else 0.90f)
            selected -> scheme.primaryContainer
            spec.isGlass -> spec.cardTint
            else -> scheme.surfaceContainerHigh
        },
        animationSpec = Motion.standard(if (spec.reduceMotion) Motion.REDUCE else Motion.MICRO),
        label = "editorChipBg"
    )
    val fg by animateColorAsState(
        targetValue = when {
            !enabled -> scheme.onSurfaceVariant.copy(alpha = 0.45f)
            selected -> scheme.onPrimaryContainer
            else -> scheme.onSurface
        },
        animationSpec = Motion.standard(if (spec.reduceMotion) Motion.REDUCE else Motion.MICRO),
        label = "editorChipFg"
    )
    val borderCol = when {
        selected -> scheme.primary.copy(alpha = 0.55f)
        spec.isGlass -> spec.hairline
        else -> spec.solidBorder
    }

    Surface(
        shape = CircleShape,
        color = bg,
        border = BorderStroke(0.85.dp, borderCol),
        modifier = modifier
            .pressScale(source, 0.94f, enabled = enabled && !spec.reduceMotion)
            .clip(CircleShape)
            .clickable(
                enabled = enabled,
                interactionSource = source,
                indication = null,
                onClick = onClick
            )
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 13.dp, vertical = 7.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterHorizontally)
        ) {
            if (icon != null) {
                Icon(icon, contentDescription = null, tint = fg, modifier = Modifier.size(16.dp))
            }
            Text(
                text = label,
                style = MaterialTheme.typography.labelMedium.copy(
                    fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium
                ),
                color = fg,
                textAlign = TextAlign.Center,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

/**
 * Precision slider with tabular monospace value badge and double-tap-to-reset.
 */
@Composable
fun EditorSlider(
    label: String,
    value: Float,
    valueRange: ClosedFloatingPointRange<Float>,
    onValueChange: (Float) -> Unit,
    onValueChangeFinished: () -> Unit = {},
    defaultValue: Float = 0f,
    valueFormatter: (Float) -> String = { v ->
        if (abs(v) < 0.005f) "0" else String.format("%+.0f", v * 100f)
    },
    modifier: Modifier = Modifier
) {
    val scheme = MaterialTheme.colorScheme
    val isChanged = abs(value - defaultValue) > 0.005f
    val latestOnValueChange by rememberUpdatedState(onValueChange)
    val latestOnFinished by rememberUpdatedState(onValueChangeFinished)
    Column(modifier = modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .pointerInput(defaultValue) {
                    detectTapGestures(onDoubleTap = {
                        latestOnValueChange(defaultValue)
                        latestOnFinished()
                    })
                },
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = label,
                style = MaterialTheme.typography.labelLarge,
                color = if (isChanged) scheme.primary else scheme.onSurface,
                fontWeight = if (isChanged) FontWeight.SemiBold else FontWeight.Medium,
                modifier = Modifier.weight(1f),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                text = valueFormatter(value),
                style = MaterialTheme.typography.labelMedium.tabular(),
                color = if (isChanged) scheme.primary else scheme.onSurfaceVariant
            )
        }
        Slider(
            value = value.coerceIn(valueRange.start, valueRange.endInclusive),
            onValueChange = onValueChange,
            onValueChangeFinished = onValueChangeFinished,
            valueRange = valueRange,
            modifier = Modifier
                .fillMaxWidth()
                .height(34.dp),
            colors = SliderDefaults.colors(
                thumbColor = scheme.primary,
                activeTrackColor = scheme.primary,
                inactiveTrackColor = scheme.onSurface.copy(alpha = 0.16f)
            )
        )
    }
}

/** Horizontal swatch row for choosing colors cleanly. */
@Composable
fun EditorColorSwatchRow(
    selectedArgb: Int,
    onSelect: (Int) -> Unit,
    modifier: Modifier = Modifier,
    colors: List<Int> = EditorColorSwatches
) {
    val scheme = MaterialTheme.colorScheme
    val spec = LocalGlass.current
    Row(
        modifier = modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        colors.forEach { argb ->
            val selected = argb == selectedArgb
            val source = remember { MutableInteractionSource() }
            Box(
                modifier = Modifier
                    .size(if (selected) 32.dp else 28.dp)
                    .pressScale(source, 0.88f, enabled = !spec.reduceMotion)
                    .clip(CircleShape)
                    .background(Color(argb))
                    .border(
                        width = if (selected) 2.5.dp else 1.dp,
                        color = if (selected) scheme.primary else scheme.outline.copy(alpha = 0.5f),
                        shape = CircleShape
                    )
                    .clickable(interactionSource = source, indication = null) { onSelect(argb) }
            )
        }
    }
}

/** Real-time RGB + Luminance histogram overlay canvas (used in Curves and Levels panels). */
@Composable
fun EditorHistogramView(
    histogram: HistogramData,
    modifier: Modifier = Modifier,
    highlightChannel: CurveChannel = CurveChannel.RGB
) {
    val lumaColor = MaterialTheme.colorScheme.onSurface.copy(alpha = if (highlightChannel == CurveChannel.RGB) 0.30f else 0.14f)
    Canvas(modifier = modifier) {
        val w = size.width
        val h = size.height
        if (w <= 1f || h <= 1f) return@Canvas

        fun drawChannel(bins: FloatArray, fillCol: Color, strokeCol: Color) {
            if (bins.isEmpty()) return
            val path = Path()
            val strokePath = Path()
            val stepX = w / (bins.size - 1).coerceAtLeast(1)
            path.moveTo(0f, h)
            for (i in bins.indices) {
                val x = i * stepX
                val y = h - bins[i].coerceIn(0f, 1f) * h * 0.92f
                path.lineTo(x, y)
                if (i == 0) strokePath.moveTo(x, y) else strokePath.lineTo(x, y)
            }
            path.lineTo(w, h)
            path.close()
            drawPath(path, fillCol, style = Fill)
            drawPath(strokePath, strokeCol, style = Stroke(width = 1.2.dp.toPx(), cap = StrokeCap.Round))
        }

        drawChannel(
            histogram.red,
            Color(0xFFFF5A5F).copy(alpha = if (highlightChannel == CurveChannel.RED) 0.38f else 0.14f),
            Color(0xFFFF5A5F).copy(alpha = if (highlightChannel == CurveChannel.RED) 0.85f else 0.30f)
        )
        drawChannel(
            histogram.green,
            Color(0xFF38D39F).copy(alpha = if (highlightChannel == CurveChannel.GREEN) 0.38f else 0.14f),
            Color(0xFF38D39F).copy(alpha = if (highlightChannel == CurveChannel.GREEN) 0.85f else 0.30f)
        )
        drawChannel(
            histogram.blue,
            Color(0xFF4CC9F0).copy(alpha = if (highlightChannel == CurveChannel.BLUE) 0.38f else 0.14f),
            Color(0xFF4CC9F0).copy(alpha = if (highlightChannel == CurveChannel.BLUE) 0.85f else 0.30f)
        )
        drawChannel(
            histogram.luma,
            lumaColor,
            lumaColor.copy(alpha = (lumaColor.alpha * 1.8f).coerceAtMost(0.75f))
        )
    }
}

/** Compact section label inside tool panels. */
@Composable
fun EditorSectionHeader(
    title: String,
    trailing: (@Composable () -> Unit)? = null,
    modifier: Modifier = Modifier
) {
    Row(
        modifier = modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = title,
            style = MaterialTheme.typography.titleSmall,
            color = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.weight(1f)
        )
        trailing?.invoke()
    }
}
