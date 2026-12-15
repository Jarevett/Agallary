package com.agallary.av.ui

import android.content.res.Configuration
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.agallary.R
import com.agallary.av.media.MediaCapability
import com.agallary.av.media.MediaInfo
import com.agallary.av.media.TrackInfo
import com.agallary.ui.theme.GalleryTokens
import com.agallary.ui.theme.ImmutableList
import com.agallary.ui.theme.LocalGlass
import com.agallary.ui.theme.glassCard
import com.agallary.ui.theme.pressScale
import com.agallary.ui.theme.rememberUiFormFactor
import com.agallary.ui.theme.staggeredEntrance
import com.agallary.ui.theme.tabular
import com.agallary.ui.theme.toImmutableList

/**
 * 媒体信息面板（统一光学毛玻璃分组卡片 + 等宽数字排版）：容器 / 轨道 / 判定结果 / 实际解码器。
 *
 * 刻意把"判定"和"实际"分开显示：
 *  · 判定是我们进来之前算的（能不能硬解、为什么）；
 *  · 实际是 ExoPlayer 真正初始化的解码器名（ffmpeg 开头 = 软解）。
 * 两者不一致时，说明边界判断需要修正 —— 这正是真机调试最需要看的信息。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MediaInfoSheet(
    info: MediaInfo,
    decision: MediaCapability.Decision,
    actualDecoder: String?,
    name: String,
    onDismiss: () -> Unit,
    /** 运行期从 ExoPlayer Metadata 补充拿到的拍摄机型（优先或兜底显示） */
    liveCameraModel: String? = null,
    /** 运行期实际初始化的音频解码器名（如 ffmpeg9.0.1-ac3 / c2.android.aac.decoder） */
    actualAudioDecoder: String? = null
) {
    val context = LocalContext.current
    val formFactor = rememberUiFormFactor()
    val twoColumn = formFactor.useTwoColumnSheet
    val tabletSheet = formFactor.isTablet
    val cameraModel = liveCameraModel?.takeIf { it.isNotBlank() } ?: info.cameraModel
    val reduceMotion = LocalGlass.current.reduceMotion

    com.agallary.ui.components.GlassBottomSheet(
        onDismissRequest = onDismiss,
        fullScreen = true
    ) {
        com.agallary.ui.components.PredictiveBackContainer(
            enabled = true,
            onBack = onDismiss,
            tag = "MediaInfoSheet",
            style = com.agallary.ui.components.PredictiveBackStyle.SHEET,
            drawBackdropScrim = false
        ) {
        Box(
            modifier = Modifier.fillMaxSize(),
            contentAlignment = Alignment.TopCenter
        ) {
            Column(
                Modifier
                    .widthIn(max = formFactor.sheetMaxWidth)
                    .fillMaxSize()
                    .windowInsetsPadding(WindowInsets.navigationBars.only(WindowInsetsSides.Bottom))
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = formFactor.sheetHorizontalPadding)
                    .padding(bottom = GalleryTokens.Spacing.Section)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    if (twoColumn) {
                        Row(
                            modifier = Modifier.weight(1f),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(GalleryTokens.Spacing.Md)
                        ) {
                            Text(
                                stringResource(R.string.media_info_title),
                                style = if (tabletSheet) MaterialTheme.typography.headlineSmall else MaterialTheme.typography.titleLarge,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 1
                            )
                            Text(
                                name,
                                style = if (tabletSheet) MaterialTheme.typography.bodyMedium else MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f, fill = false)
                            )
                        }
                    } else {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                stringResource(R.string.media_info_title),
                                style = MaterialTheme.typography.titleLarge,
                                fontWeight = FontWeight.SemiBold
                            )
                            Spacer(Modifier.height(GalleryTokens.Spacing.Xs))
                            Text(
                                name,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                    val closeInteraction = remember { MutableInteractionSource() }
                    IconButton(
                        onClick = onDismiss,
                        interactionSource = closeInteraction,
                        modifier = Modifier.pressScale(closeInteraction, pressed = 0.90f, enabled = !reduceMotion)
                    ) {
                        Icon(
                            Icons.Default.Close,
                            contentDescription = stringResource(R.string.media_close),
                            tint = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }

            val cards = buildList<@Composable (Int) -> Unit> {
                val overviewRows = buildList {
                    add(context.getString(R.string.media_label_file) to name)
                    add(context.getString(R.string.media_label_container) to info.container)
                    add(context.getString(R.string.media_label_duration) to fmtDuration(context, info.durationMs))
                    add(context.getString(R.string.media_label_size) to fmtSize(context, info.sizeBytes))
                    if (!cameraModel.isNullOrBlank()) {
                        add(context.getString(R.string.media_label_camera) to cameraModel)
                    }
                }
                add { idx ->
                    MediaSectionCard(
                        context.getString(R.string.media_section_overview),
                        overviewRows.toImmutableList(),
                        idx,
                        reduceMotion,
                        labelWidth = formFactor.sheetLabelWidth,
                        spacious = tabletSheet
                    )
                }

                info.video?.let { v ->
                    val vCodec = MediaCapability.codecLabel(v.mime, v.codecTag)
                        .ifBlank { context.getString(R.string.media_unknown) }
                    val videoRows = buildList {
                        add(context.getString(R.string.media_label_codec) to "$vCodec ${v.profileName}".trim())
                        add(
                            context.getString(R.string.media_label_resolution) to (
                                "${v.width}×${v.height}" +
                                    (if (v.rotation != 0) context.getString(R.string.media_container_rotation, v.rotation) else "")
                                )
                        )
                        if (v.frameRate > 0) {
                            add(context.getString(R.string.media_label_framerate) to "%.2f fps".format(v.frameRate))
                        }
                        if (v.bitrate > 0) {
                            add(context.getString(R.string.media_label_bitrate) to "${v.bitrate / 1000} kbps")
                        }
                        add(
                            context.getString(R.string.media_label_bitdepth) to
                                ("${v.bitDepth} bit" + if (v.hdr) " (HDR)" else "")
                        )
                        add(context.getString(R.string.media_label_colorspace) to colorText(context, v))
                    }
                    add { idx ->
                        MediaSectionCard(
                            context.getString(R.string.media_section_video),
                            videoRows.toImmutableList(),
                            idx,
                            reduceMotion,
                            labelWidth = formFactor.sheetLabelWidth,
                            spacious = tabletSheet
                        )
                    }
                }

                if (info.audioTracks.isNotEmpty()) {
                    val audioRows = buildList {
                        info.audioTracks.forEachIndexed { index, a ->
                            val aCodec = MediaCapability.codecLabel(a.mime, a.codecTag, a.pcmEncoding)
                                .ifBlank { context.getString(R.string.media_audio) }
                            add(
                                (if (info.audioTracks.size > 1) {
                                    context.getString(R.string.media_label_track_n, index + 1)
                                } else {
                                    context.getString(R.string.media_label_codec)
                                }) to
                                    (aCodec +
                                        (if (a.channels > 0) " · ${channelTextOf(context, a)}" else ""))
                            )
                            if (a.sampleRate > 0) {
                                add(context.getString(R.string.media_label_samplerate) to "${a.sampleRate} Hz")
                            }
                            if (a.bitrate > 0) {
                                add(context.getString(R.string.media_label_bitrate) to "${a.bitrate / 1000} kbps")
                            }
                        }
                    }
                    add { idx ->
                        MediaSectionCard(
                            context.getString(R.string.media_section_audio),
                            audioRows.toImmutableList(),
                            idx,
                            reduceMotion,
                            labelWidth = formFactor.sheetLabelWidth,
                            spacious = tabletSheet
                        )
                    }
                }

                val primaryDecoder = if (info.hasVideo) actualDecoder else (actualAudioDecoder ?: actualDecoder)
                val decodeRows = buildList {
                    add(context.getString(R.string.media_label_decode_mode) to decodeModeText(context, decision, primaryDecoder))
                    add(
                        context.getString(R.string.media_label_actual_decoder) to
                            (primaryDecoder ?: context.getString(R.string.media_decoder_not_init))
                    )
                    if (info.hasVideo && !actualAudioDecoder.isNullOrBlank()) {
                        add(context.getString(R.string.media_label_audio_decoder) to actualAudioDecoder)
                    }
                }
                add { idx ->
                    MediaSectionCard(
                        context.getString(R.string.media_section_decode),
                        decodeRows.toImmutableList(),
                        idx,
                        reduceMotion,
                        labelWidth = formFactor.sheetLabelWidth,
                        spacious = tabletSheet
                    )
                }
            }

            if (twoColumn && cards.size >= 2) {
                val (leftCards, rightCards) = LandscapeLayoutPolicy.partitionTwoColumns(cards.mapIndexed { i, c -> i to c })
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(formFactor.sheetColumnGap),
                    verticalAlignment = Alignment.Top
                ) {
                    Column(Modifier.weight(1f)) {
                        leftCards.forEach { (idx, card) -> card(idx) }
                    }
                    Column(Modifier.weight(1f)) {
                        rightCards.forEach { (idx, card) -> card(idx) }
                    }
                }
            } else {
                cards.forEachIndexed { idx, card -> card(idx) }
            }
            }
        }
        }
    }
}

@Composable
private fun MediaSectionCard(
    title: String,
    rows: ImmutableList<Pair<String, String>>,
    index: Int,
    reduceMotion: Boolean,
    labelWidth: Dp = 84.dp,
    spacious: Boolean = false
) {
    if (rows.isEmpty()) return
    val scheme = MaterialTheme.colorScheme
    Spacer(Modifier.height(if (spacious) GalleryTokens.Spacing.Xl else GalleryTokens.Spacing.Lg))
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .staggeredEntrance(index = index, enabled = !reduceMotion)
            .glassCard(GalleryTokens.CardShape)
            .padding(
                horizontal = if (spacious) GalleryTokens.Spacing.Xl else GalleryTokens.Spacing.Lg,
                vertical = if (spacious) GalleryTokens.Spacing.Lg else GalleryTokens.Spacing.Md
            )
    ) {
        Text(
            text = title,
            style = if (spacious) MaterialTheme.typography.titleSmall else MaterialTheme.typography.labelLarge,
            color = scheme.primary,
            fontWeight = FontWeight.SemiBold
        )
        Spacer(Modifier.height(GalleryTokens.Spacing.Sm))
        rows.forEachIndexed { idx, (label, value) ->
            if (idx > 0) {
                HorizontalDivider(color = scheme.outlineVariant.copy(alpha = 0.45f))
            }
            Row(
                Modifier
                    .fillMaxWidth()
                    .padding(vertical = if (spacious) 9.dp else 7.dp),
                verticalAlignment = Alignment.Top
            ) {
                Text(
                    text = label,
                    style = if (spacious) MaterialTheme.typography.bodyMedium else MaterialTheme.typography.bodySmall,
                    color = scheme.onSurfaceVariant,
                    modifier = Modifier.width(labelWidth)
                )
                Text(
                    text = value,
                    style = (if (spacious) MaterialTheme.typography.bodyLarge else MaterialTheme.typography.bodyMedium)
                        .tabular()
                        .copy(fontWeight = FontWeight.Medium),
                    color = scheme.onSurface,
                    textAlign = TextAlign.End,
                    modifier = Modifier.weight(1f)
                )
            }
        }
    }
}

/** 只显示"硬件解码/软件解码"，具体通道名另起一行 */
private fun decodeModeText(
    context: android.content.Context,
    decision: MediaCapability.Decision,
    actual: String?
): String = when {
    actual != null && com.agallary.av.ui.isSoftwareCodec(actual) -> context.getString(R.string.media_decode_sw)
    actual != null -> context.getString(R.string.media_decode_hw)
    decision.channel == MediaCapability.Channel.SOFTWARE -> context.getString(R.string.media_decode_sw)
    decision.channel == MediaCapability.Channel.HARDWARE -> context.getString(R.string.media_decode_hw)
    decision.channel == MediaCapability.Channel.NONE -> context.getString(R.string.media_decode_none)
    else -> context.getString(R.string.media_decode_unsupported)
}

/**
 * 色域：把 MediaFormat 的 color-standard / color-transfer 常量翻成人话。
 * 取值来自 android.media.MediaFormat（1=BT709、2=BT601_PAL、4=BT2020、6=BT601_NTSC；
 * transfer 2=SDR、3=gamma2.2、6=ST2084(PQ)、7=HLG）。
 */
private fun colorText(context: android.content.Context, t: TrackInfo): String {
    val standard = when (t.colorStandard) {
        1 -> "BT.709"
        2 -> "BT.601 (PAL)"
        4 -> "BT.2020"
        6 -> "BT.601 (NTSC)"
        0 -> context.getString(R.string.media_untagged)
        else -> "Std=${t.colorStandard}"
    }
    val transfer = when (t.colorTransfer) {
        1 -> context.getString(R.string.media_color_linear)
        2 -> "SDR"
        3 -> "Gamma 2.2"
        4 -> "Gamma 2.8"
        6 -> "PQ (HDR10)"
        7 -> "HLG"
        0 -> null
        else -> "Transfer=${t.colorTransfer}"
    }
    val base = if (transfer != null) "$standard · $transfer" else standard
    return if (t.dolbyVision) {
        val dvLabel = context.getString(R.string.media_dolby_vision)
        val dv = if (t.dolbyVisionProfile > 0) "$dvLabel Profile ${t.dolbyVisionProfile}" else dvLabel
        if (t.isDolbyVisionProfile5) "$dv (IPTPQc2)" else "$dv · $base"
    } else {
        base
    }
}

private fun channelTextOf(context: android.content.Context, t: TrackInfo): String = when (t.channels) {
    1 -> context.getString(R.string.media_channel_mono)
    2 -> context.getString(R.string.media_channel_stereo)
    else -> context.getString(R.string.media_channel_n, t.channels)
}

private fun fmtDuration(context: android.content.Context, ms: Long): String {
    if (ms <= 0) return context.getString(R.string.media_unknown)
    val total = ms / 1000
    val h = total / 3600
    val m = (total % 3600) / 60
    val s = total % 60
    return if (h > 0) "%d:%02d:%02d".format(h, m, s) else "%02d:%02d".format(m, s)
}

private fun fmtSize(context: android.content.Context, bytes: Long): String = when {
    bytes <= 0 -> context.getString(R.string.media_unknown)
    bytes >= 1L shl 30 -> "%.2f GB".format(bytes / 1073741824.0)
    bytes >= 1L shl 20 -> "%.1f MB".format(bytes / 1048576.0)
    else -> "${bytes / 1024} KB"
}
