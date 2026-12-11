package com.agallary.editor

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.agallary.R
import com.agallary.ui.components.GlassBottomSheet
import com.agallary.ui.theme.GalleryTokens
import com.agallary.ui.theme.glassCard
import com.agallary.ui.theme.tabular
import kotlin.math.roundToInt

/**
 * Optical glass bottom sheet for exporting the edited photo in AVIF, JPEG, PNG, or WebP.
 *
 * Agallary 2.4.0 upgrades:
 * - Centered format selector row with JPEG default quality 95
 * - Save destination options: Source folder / Pictures/Gallary / Overwrite
 * - Timestamp option: Keep original time vs Current time
 * - Prominent HDR / Motion Photo loss warning (escalated for Overwrite)
 * - Removed redundant custom resolution selector (handled by Resize tool) & AV1-ready subtext
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun EditorExportSheet(
    config: ExportConfig,
    onConfigChange: (ExportConfig) -> Unit,
    estimatedWidth: Int,
    estimatedHeight: Int,
    avifAvailability: AvifEncoder.CodecAvailability,
    overwriteFormat: ExportFormat?,
    sourceRelativePath: String?,
    isHdr: Boolean,
    isMotionPhoto: Boolean,
    isExporting: Boolean,
    errorMessage: String?,
    onExport: () -> Unit,
    onDismiss: () -> Unit
) {
    val scheme = MaterialTheme.colorScheme
    val canOverwrite = overwriteFormat != null &&
        (overwriteFormat != ExportFormat.AVIF || avifAvailability.available)
    val canSaveToSource = !sourceRelativePath.isNullOrBlank()

    GlassBottomSheet(onDismissRequest = { if (!isExporting) onDismiss() }) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp, vertical = 6.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = stringResource(R.string.editor_export_title),
                    style = MaterialTheme.typography.titleLarge,
                    modifier = Modifier.weight(1f)
                )
                Box(
                    modifier = Modifier
                        .clip(CircleShape)
                        .background(scheme.primaryContainer.copy(alpha = 0.72f))
                        .padding(horizontal = 12.dp, vertical = 5.dp)
                ) {
                    Text(
                        text = "$estimatedWidth × $estimatedHeight",
                        style = MaterialTheme.typography.labelMedium.tabular(),
                        fontWeight = FontWeight.SemiBold,
                        color = scheme.onPrimaryContainer
                    )
                }
            }

            HorizontalDivider(thickness = 0.75.dp, color = scheme.outline.copy(alpha = 0.14f))

            // Prominent HDR / Motion Photo loss warning
            if (isHdr || isMotionPhoto) {
                val isOverwrite = config.saveMode == ExportSaveMode.OVERWRITE
                val warnText = when {
                    isOverwrite && isHdr && isMotionPhoto ->
                        stringResource(R.string.editor_warn_overwrite_hdr_motion)
                    isOverwrite && isHdr ->
                        stringResource(R.string.editor_warn_overwrite_hdr)
                    isOverwrite && isMotionPhoto ->
                        stringResource(R.string.editor_warn_overwrite_motion)
                    isHdr && isMotionPhoto ->
                        stringResource(R.string.editor_warn_hdr_motion)
                    isHdr ->
                        stringResource(R.string.editor_warn_hdr)
                    else ->
                        stringResource(R.string.editor_warn_motion)
                }
                val accentColor = if (isOverwrite) scheme.error else Color(0xFFE59A2B)
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(GalleryTokens.ControlShape)
                        .background(accentColor.copy(alpha = 0.14f))
                        .border(0.85.dp, accentColor.copy(alpha = 0.45f), GalleryTokens.ControlShape)
                        .padding(horizontal = 14.dp, vertical = 10.dp)
                ) {
                    Text(
                        text = warnText,
                        style = MaterialTheme.typography.bodySmall,
                        fontWeight = FontWeight.Medium,
                        color = if (isOverwrite) scheme.error else scheme.onSurface
                    )
                }
            }

            // Format selector: centered AVIF / JPEG / PNG / WebP
            Column(
                modifier = Modifier.fillMaxWidth(),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text(
                    text = stringResource(R.string.editor_export_format),
                    style = MaterialTheme.typography.titleSmall,
                    modifier = Modifier.fillMaxWidth()
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    ExportFormat.entries.forEach { fmt ->
                        val fmtEnabled = config.saveMode != ExportSaveMode.OVERWRITE || fmt == overwriteFormat
                        EditorChip(
                            label = fmt.label,
                            selected = config.format == fmt,
                            enabled = fmtEnabled,
                            onClick = {
                                val nextQuality = if (fmt == ExportFormat.JPEG && config.format != ExportFormat.JPEG) {
                                    95
                                } else {
                                    config.quality
                                }
                                onConfigChange(config.copy(format = fmt, quality = nextQuality))
                            },
                            modifier = Modifier.weight(1f)
                        )
                    }
                }
                if (config.format == ExportFormat.AVIF && !avifAvailability.available) {
                    Text(
                        text = stringResource(R.string.editor_avif_unavailable),
                        style = MaterialTheme.typography.bodySmall,
                        color = scheme.error,
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            }

            // Quality slider (1..100, default 95 for JPEG; PNG is lossless)
            if (config.format != ExportFormat.PNG) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .glassCard(GalleryTokens.ControlShape)
                        .padding(horizontal = 14.dp, vertical = 10.dp)
                ) {
                    EditorSlider(
                        label = stringResource(R.string.editor_export_quality),
                        value = config.quality.toFloat(),
                        valueRange = 1f..100f,
                        defaultValue = if (config.format == ExportFormat.JPEG) 95f else 90f,
                        valueFormatter = { "${it.roundToInt()}%" },
                        onValueChange = { onConfigChange(config.copy(quality = it.roundToInt().coerceIn(1, 100))) }
                    )
                }
            } else {
                Text(
                    text = stringResource(R.string.editor_export_png_lossless),
                    style = MaterialTheme.typography.bodySmall,
                    color = scheme.onSurfaceVariant
                )
            }

            // Save location: Source folder / Pictures/Gallary / Overwrite
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    text = stringResource(R.string.editor_export_save_mode),
                    style = MaterialTheme.typography.titleSmall
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    EditorChip(
                        label = stringResource(R.string.editor_save_source_folder),
                        selected = config.saveMode == ExportSaveMode.SAVE_SOURCE_FOLDER,
                        enabled = canSaveToSource,
                        onClick = { onConfigChange(config.copy(saveMode = ExportSaveMode.SAVE_SOURCE_FOLDER)) },
                        modifier = Modifier.weight(1f)
                    )
                    EditorChip(
                        label = stringResource(R.string.editor_save_copy),
                        selected = config.saveMode == ExportSaveMode.SAVE_COPY,
                        onClick = { onConfigChange(config.copy(saveMode = ExportSaveMode.SAVE_COPY)) },
                        modifier = Modifier.weight(1f)
                    )
                    EditorChip(
                        label = stringResource(R.string.editor_save_overwrite),
                        selected = config.saveMode == ExportSaveMode.OVERWRITE,
                        enabled = canOverwrite,
                        onClick = {
                            if (overwriteFormat != null) {
                                onConfigChange(
                                    config.copy(
                                        saveMode = ExportSaveMode.OVERWRITE,
                                        format = overwriteFormat
                                    )
                                )
                            }
                        },
                        modifier = Modifier.weight(1f)
                    )
                }
                Text(
                    text = when (config.saveMode) {
                        ExportSaveMode.SAVE_SOURCE_FOLDER -> stringResource(
                            R.string.editor_save_source_folder_hint,
                            sourceRelativePath ?: "Pictures/Gallary"
                        )
                        ExportSaveMode.SAVE_COPY -> stringResource(R.string.editor_save_copy_hint)
                        ExportSaveMode.OVERWRITE -> stringResource(R.string.editor_save_overwrite_hint)
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = scheme.onSurfaceVariant
                )
            }

            // Timestamp preservation: Keep original time vs Current time
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    text = stringResource(R.string.editor_export_timestamp),
                    style = MaterialTheme.typography.titleSmall
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    EditorChip(
                        label = stringResource(R.string.editor_time_original),
                        selected = config.preserveOriginalTime,
                        onClick = { onConfigChange(config.copy(preserveOriginalTime = true)) },
                        modifier = Modifier.weight(1f)
                    )
                    EditorChip(
                        label = stringResource(R.string.editor_time_current),
                        selected = !config.preserveOriginalTime,
                        onClick = { onConfigChange(config.copy(preserveOriginalTime = false)) },
                        modifier = Modifier.weight(1f)
                    )
                }
            }

            if (!errorMessage.isNullOrBlank()) {
                Text(
                    text = errorMessage,
                    style = MaterialTheme.typography.bodySmall,
                    color = scheme.error
                )
            }

            val canExport = !isExporting && (config.format != ExportFormat.AVIF || avifAvailability.available)
            Button(
                onClick = onExport,
                enabled = canExport,
                shape = CircleShape,
                colors = ButtonDefaults.buttonColors(
                    containerColor = scheme.primary,
                    contentColor = scheme.onPrimary
                ),
                modifier = Modifier
                    .fillMaxWidth()
                    .height(50.dp)
            ) {
                if (isExporting) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(20.dp),
                        strokeWidth = 2.dp,
                        color = scheme.onPrimary
                    )
                    Spacer(Modifier.width(10.dp))
                    Text(
                        text = stringResource(R.string.editor_exporting),
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.SemiBold
                    )
                } else {
                    Text(
                        text = stringResource(R.string.editor_export_action, config.format.label),
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.SemiBold
                    )
                }
            }

            Spacer(Modifier.height(8.dp))
        }
    }
}
