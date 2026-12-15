package com.agallary.av.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.net.Uri
import android.widget.Toast
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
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
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.util.Locale
import com.agallary.BuildConfig
import com.agallary.R
import com.agallary.ai.AiMediaTag
import com.agallary.ai.AiTag
import com.agallary.model.ImageMeta
import com.agallary.model.MetaRow
import com.agallary.ui.theme.GalleryTokens
import com.agallary.ui.theme.GlassEdge
import com.agallary.ui.theme.ImmutableList
import com.agallary.ui.theme.LocalGlass
import com.agallary.ui.theme.Motion
import com.agallary.ui.theme.glassCard
import com.agallary.ui.theme.glassPill
import com.agallary.ui.theme.glassSource
import com.agallary.ui.theme.glassSurface
import com.agallary.ui.theme.pressScale
import com.agallary.ui.theme.rememberUiFormFactor
import com.agallary.ui.theme.staggeredEntrance
import com.agallary.ui.theme.tabular
import com.agallary.ui.theme.toImmutableList
import com.agallary.util.AppLog
import dev.chrisbanes.haze.HazeState

/**
 * 需求④：元数据面板（统一光学毛玻璃分组卡片 + 等宽数字排版）。
 * 缺失的字段整行隐藏，不留一堆"未知"占位。
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class, ExperimentalFoundationApi::class)
@Composable
fun MetadataSheet(
    meta: ImageMeta,
    fileName: String,
    onDismiss: () -> Unit,
    /** 实况照片的内嵌视频信息（普通图片为 null） */
    liveVideo: com.agallary.av.media.MediaInfo? = null,
    /** 实况照片的协议与切片信息（用于展示品牌/协议及零延迟内嵌大小） */
    motionSegment: com.agallary.av.media.MotionPhoto.Segment? = null,
    /** 360° 全景照片投影信息（非全景图为 null） */
    panoramaInfo: com.agallary.meta.PanoramaInfo? = null,
    /** 2.4.0：该图片已识别的 AI 影集分类标签（未分析或 Lite 版为空，不显示区块） */
    aiTags: List<AiMediaTag> = emptyList(),
    /** 2.4.0：长按标签手动指定/增删分类后的保存回调 */
    onUpdateAiTags: ((Set<AiTag>) -> Unit)? = null
) {
    val context = LocalContext.current
    val formFactor = rememberUiFormFactor()
    val twoColumn = formFactor.useTwoColumnSheet
    val tabletSheet = formFactor.isTablet
    val spec = LocalGlass.current
    val reduceMotion = spec.reduceMotion
    var showEditAiTagsDialog by remember { mutableStateOf(false) }
    val showAiTagOverlay = BuildConfig.ENABLE_AI && showEditAiTagsDialog && onUpdateAiTags != null
    val sheetHazeState = remember { HazeState() }

    com.agallary.ui.components.GlassBottomSheet(
        onDismissRequest = onDismiss,
        fullScreen = true
    ) {
        val overlayBgBlur by animateDpAsState(
            targetValue = if (showAiTagOverlay && spec.blurActive) 10.dp else 0.dp,
            animationSpec = Motion.standard(Motion.MEDIUM),
            label = "metaAiOverlayBgBlur"
        )
        com.agallary.ui.components.PredictiveBackContainer(
            enabled = !showAiTagOverlay,
            onBack = onDismiss,
            tag = "MetadataSheet",
            style = com.agallary.ui.components.PredictiveBackStyle.SHEET,
            drawBackdropScrim = false
        ) {
        Box(modifier = Modifier.fillMaxSize()) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .glassSource(sheetHazeState, enabled = showAiTagOverlay),
                contentAlignment = Alignment.TopCenter
            ) {
                Column(
                    modifier = Modifier
                        .widthIn(max = formFactor.sheetMaxWidth)
                        .fillMaxSize()
                        .then(if (overlayBgBlur > 0.5.dp) Modifier.blur(overlayBgBlur) else Modifier)
                        .windowInsetsPadding(WindowInsets.navigationBars.only(WindowInsetsSides.Bottom))
                        .padding(horizontal = formFactor.sheetHorizontalPadding)
                        .verticalScroll(rememberScrollState())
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
                                text = stringResource(R.string.media_photo_meta_title),
                                style = if (tabletSheet) MaterialTheme.typography.headlineSmall else MaterialTheme.typography.titleLarge,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 1
                            )
                            Text(
                                text = fileName,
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
                                text = stringResource(R.string.media_photo_meta_title),
                                style = MaterialTheme.typography.titleLarge,
                                fontWeight = FontWeight.SemiBold
                            )
                            Spacer(Modifier.height(GalleryTokens.Spacing.Xs))
                            Text(
                                text = fileName,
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
                if (BuildConfig.ENABLE_AI && aiTags.isNotEmpty()) {
                    add { idx ->
                        AiTagsSectionCard(
                            tags = aiTags,
                            index = idx,
                            reduceMotion = reduceMotion,
                            canEdit = onUpdateAiTags != null,
                            onLongPressTag = {
                                if (onUpdateAiTags != null) {
                                    AppLog.i("[MetadataSheet] ai_tags_overlay open=true style=${spec.style} blurActive=${spec.blurActive}")
                                    showEditAiTagsDialog = true
                                }
                            }
                        )
                    }
                }
                if (meta.fileRows.isNotEmpty()) {
                    add { idx ->
                        SectionCard(
                            context.getString(R.string.media_section_file),
                            meta.fileRows.toImmutableList(),
                            idx,
                            reduceMotion,
                            labelWidth = formFactor.sheetLabelWidth,
                            spacious = tabletSheet
                        )
                    }
                }
                if (meta.imageRows.isNotEmpty() || panoramaInfo?.isConfirmed360 == true) {
                    val imgRows = buildList {
                        addAll(meta.imageRows)
                        if (panoramaInfo?.isConfirmed360 == true) {
                            val projText = when (panoramaInfo.projectionType?.lowercase(Locale.ROOT)) {
                                "cylindrical" -> context.getString(R.string.media_pano_cylinder)
                                else -> context.getString(R.string.media_pano_sphere)
                            }
                            add(MetaRow(context.getString(R.string.media_label_pano_projection), projText))
                            if (panoramaInfo.initialHeadingDeg != 0f || panoramaInfo.initialPitchDeg != 0f) {
                                add(
                                    MetaRow(
                                        context.getString(R.string.media_label_pano_initial_view),
                                        context.getString(
                                            R.string.media_pano_initial_view_fmt,
                                            panoramaInfo.initialHeadingDeg,
                                            panoramaInfo.initialPitchDeg
                                        )
                                    )
                                )
                            }
                            panoramaInfo.stitchingSoftware?.takeIf { it.isNotBlank() }?.let { sw ->
                                add(MetaRow(context.getString(R.string.media_label_pano_stitcher), sw))
                            }
                        }
                    }
                    if (imgRows.isNotEmpty()) {
                        add { idx ->
                            SectionCard(
                                context.getString(R.string.media_section_image),
                                imgRows.toImmutableList(),
                                idx,
                                reduceMotion,
                                labelWidth = formFactor.sheetLabelWidth,
                                spacious = tabletSheet
                            )
                        }
                    }
                }
                if (motionSegment != null || liveVideo != null) {
                    val rows = buildList {
                        motionSegment?.let { seg ->
                            add(MetaRow(context.getString(R.string.media_label_motion_protocol), "${seg.brand.displayName} (${seg.protocol.name})"))
                        }
                        liveVideo?.let { info ->
                            info.video?.let { v ->
                                add(MetaRow(context.getString(R.string.media_label_codec), codecLabel(v.mime)))
                                add(MetaRow(context.getString(R.string.media_label_dimensions), "${v.width}×${v.height}"))
                                if (v.frameRate > 0f) {
                                    add(MetaRow(context.getString(R.string.media_label_framerate), String.format(Locale.US, "%.1f fps", v.frameRate)))
                                }
                                if (v.bitrate > 0) {
                                    add(MetaRow(context.getString(R.string.media_label_video_bitrate), bitrateText(v.bitrate)))
                                }
                            }
                            info.audioTracks.firstOrNull()?.let { a ->
                                add(MetaRow(context.getString(R.string.media_label_audio_codec), codecLabel(a.mime)))
                                if (a.channels > 0) {
                                    add(MetaRow(context.getString(R.string.media_label_channels), context.getString(R.string.media_channel_n, a.channels)))
                                }
                                if (a.bitrate > 0) {
                                    add(MetaRow(context.getString(R.string.media_label_audio_bitrate), bitrateText(a.bitrate)))
                                }
                                if (a.sampleRate > 0) {
                                    add(MetaRow(context.getString(R.string.media_label_samplerate), "${a.sampleRate} Hz"))
                                }
                            }
                            if (info.durationMs > 0) {
                                add(MetaRow(context.getString(R.string.media_label_duration), context.getString(R.string.media_duration_seconds, info.durationMs / 1000f)))
                            }
                            if (info.sizeBytes > 0) {
                                add(MetaRow(context.getString(R.string.media_label_embedded_size), "${info.sizeBytes / 1024} KB"))
                            }
                        } ?: motionSegment?.let { seg ->
                            if (seg.length > 0L) {
                                add(MetaRow(context.getString(R.string.media_label_embedded_size), "${seg.length / 1024} KB"))
                            }
                        }
                    }
                    if (rows.isNotEmpty()) {
                        add { idx ->
                            SectionCard(
                                context.getString(R.string.media_section_motion),
                                rows.toImmutableList(),
                                idx,
                                reduceMotion,
                                labelWidth = formFactor.sheetLabelWidth,
                                spacious = tabletSheet
                            )
                        }
                    }
                }
                if (meta.captureRows.isNotEmpty()) {
                    add { idx ->
                        SectionCard(
                            context.getString(R.string.media_section_capture),
                            meta.captureRows.toImmutableList(),
                            idx,
                            reduceMotion,
                            labelWidth = formFactor.sheetLabelWidth,
                            spacious = tabletSheet
                        )
                    }
                }
                if (meta.locationRows.isNotEmpty()) {
                    add { idx ->
                        SectionCard(
                            context.getString(R.string.media_section_location),
                            meta.locationRows.toImmutableList(),
                            idx,
                            reduceMotion,
                            labelWidth = formFactor.sheetLabelWidth,
                            spacious = tabletSheet
                        )
                    }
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

            if (meta.captureRows.isEmpty()) {
                Spacer(Modifier.height(GalleryTokens.Spacing.Md))
                Text(
                    text = stringResource(R.string.media_no_exif_hint),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }

            Spacer(Modifier.height(GalleryTokens.Spacing.Xl))
            Row(horizontalArrangement = Arrangement.spacedBy(GalleryTokens.Spacing.Md)) {
                val copyInteraction = remember { MutableInteractionSource() }
                OutlinedButton(
                    onClick = {
                        copyToClipboard(context, meta.toPlainText())
                        Toast.makeText(context, context.getString(R.string.media_copied_all), Toast.LENGTH_SHORT).show()
                    },
                    shape = GalleryTokens.ControlShape,
                    interactionSource = copyInteraction,
                    modifier = Modifier.pressScale(copyInteraction, pressed = 0.94f, enabled = !reduceMotion)
                ) { Text(stringResource(R.string.media_copy_all)) }

                val lat = meta.latitude
                val lon = meta.longitude
                if (lat != null && lon != null) {
                    val mapInteraction = remember { MutableInteractionSource() }
                    OutlinedButton(
                        onClick = {
                            val geo = Uri.parse("geo:$lat,$lon?q=$lat,$lon")
                            runCatching {
                                context.startActivity(Intent(Intent.ACTION_VIEW, geo))
                            }.onFailure {
                                Toast.makeText(context, context.getString(R.string.media_no_maps_app), Toast.LENGTH_SHORT).show()
                            }
                        },
                        shape = GalleryTokens.ControlShape,
                        interactionSource = mapInteraction,
                        modifier = Modifier.pressScale(mapInteraction, pressed = 0.94f, enabled = !reduceMotion)
                    ) { Text(stringResource(R.string.media_open_in_maps)) }
                }
            }
            Spacer(Modifier.height(GalleryTokens.Spacing.Section))
        }
        }
            // 2.4.1 (#2)：同窗口光学毛玻璃分类编辑浮层，直接采样当前 MetadataSheet 的 sheetHazeState，
            // 彻底解决 AlertDialog 独立 Window 无法采样底层内容导致毛玻璃丢失的问题；同时严格兼容毛玻璃/透明/纯色与省电模式。
            androidx.compose.animation.AnimatedVisibility(
                visible = showAiTagOverlay,
                enter = fadeIn(Motion.standard(if (reduceMotion) Motion.REDUCE else Motion.MEDIUM)),
                exit = fadeOut(Motion.standard(if (reduceMotion) Motion.REDUCE else Motion.SHORT)),
                modifier = Modifier.fillMaxSize(),
                label = "aiTagsEditOverlayBackdrop"
            ) {
                com.agallary.ui.components.PredictiveBackContainer(
                    enabled = showAiTagOverlay,
                    onBack = { showEditAiTagsDialog = false },
                    tag = "MetadataAiTagsOverlay",
                    style = com.agallary.ui.components.PredictiveBackStyle.SHEET,
                    drawBackdropScrim = false
                ) {
                    AiTagsEditOverlay(
                        hazeState = sheetHazeState,
                        initialTags = remember(aiTags) { aiTags.map { it.tag }.toSet() },
                        cardModifier = Modifier.animateEnterExit(
                            enter = scaleIn(
                                initialScale = 0.92f,
                                animationSpec = if (reduceMotion) Motion.standard(Motion.REDUCE) else Motion.expressiveSpring()
                            ),
                            exit = scaleOut(
                                targetScale = 0.95f,
                                animationSpec = Motion.exit(if (reduceMotion) Motion.REDUCE else Motion.SHORT)
                            )
                        ),
                        onDismiss = { showEditAiTagsDialog = false },
                        onConfirm = { picked ->
                            showEditAiTagsDialog = false
                            onUpdateAiTags?.invoke(picked)
                        }
                    )
                }
            }
        }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class, ExperimentalFoundationApi::class)
@Composable
private fun AiTagsSectionCard(
    tags: List<AiMediaTag>,
    index: Int,
    reduceMotion: Boolean,
    canEdit: Boolean,
    onLongPressTag: () -> Unit
) {
    val scheme = MaterialTheme.colorScheme
    Spacer(Modifier.height(GalleryTokens.Spacing.Lg))
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .staggeredEntrance(index = index, enabled = !reduceMotion)
            .glassCard(GalleryTokens.CardShape)
            .padding(horizontal = GalleryTokens.Spacing.Lg, vertical = GalleryTokens.Spacing.Md)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = stringResource(R.string.ai_tags_section_title),
                style = MaterialTheme.typography.labelLarge,
                color = scheme.primary,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.weight(1f)
            )
            if (canEdit) {
                Text(
                    text = stringResource(R.string.ai_tags_long_press_hint),
                    style = MaterialTheme.typography.labelSmall,
                    color = scheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
        Spacer(Modifier.height(GalleryTokens.Spacing.Sm))
        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            val manualLabel = stringResource(R.string.ai_tags_manual_badge)
            tags.forEach { mediaTag ->
                val interaction = remember { MutableInteractionSource() }
                val tagText = stringResource(mediaTag.tag.labelRes)
                val pillMod = if (mediaTag.isManual) {
                    Modifier
                        .clip(GalleryTokens.PillShape)
                        .background(scheme.primaryContainer.copy(alpha = 0.72f), GalleryTokens.PillShape)
                        .border(0.75.dp, scheme.primary.copy(alpha = 0.55f), GalleryTokens.PillShape)
                } else {
                    Modifier.glassPill(GalleryTokens.PillShape)
                }
                Box(
                    modifier = pillMod
                        .pressScale(interaction, pressed = 0.93f, enabled = !reduceMotion && canEdit)
                        .combinedClickable(
                            interactionSource = interaction,
                            indication = null,
                            enabled = canEdit,
                            onClick = {},
                            onLongClick = onLongPressTag
                        )
                        .padding(horizontal = 12.dp, vertical = 6.dp)
                ) {
                    Text(
                        text = if (mediaTag.isManual) "$tagText · $manualLabel" else tagText,
                        style = MaterialTheme.typography.labelMedium,
                        color = if (mediaTag.isManual) scheme.onPrimaryContainer else scheme.onSurface,
                        fontWeight = if (mediaTag.isManual) FontWeight.SemiBold else FontWeight.Medium
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun AiTagsEditOverlay(
    hazeState: HazeState,
    initialTags: Set<AiTag>,
    cardModifier: Modifier = Modifier,
    onDismiss: () -> Unit,
    onConfirm: (Set<AiTag>) -> Unit
) {
    val scheme = MaterialTheme.colorScheme
    val spec = LocalGlass.current
    var selected by remember(initialTags) { mutableStateOf(initialTags) }
    val allTags = remember { AiTag.entries.sortedBy { it.sortOrder } }
    val scrimColor = if (spec.isGlass) {
        spec.scrimTint
    } else {
        Color.Black.copy(alpha = 0.45f)
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(scrimColor)
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = onDismiss
            )
            .windowInsetsPadding(WindowInsets.navigationBars.only(WindowInsetsSides.Bottom))
            .padding(horizontal = 22.dp, vertical = 20.dp),
        contentAlignment = Alignment.Center
    ) {
        Column(
            modifier = cardModifier
                .widthIn(max = 380.dp)
                .fillMaxWidth()
                .glassSurface(
                    state = hazeState,
                    shape = GalleryTokens.DialogShape,
                    solidColor = scheme.surfaceContainerHigh,
                    edge = GlassEdge.Outline,
                    blurRadius = spec.barBlur
                )
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    onClick = {}
                )
                .padding(horizontal = 22.dp, vertical = 20.dp)
        ) {
            Text(
                text = stringResource(R.string.ai_tags_edit_title),
                style = MaterialTheme.typography.headlineSmall,
                color = scheme.onSurface,
                fontWeight = FontWeight.SemiBold
            )
            Spacer(Modifier.height(10.dp))
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 360.dp)
                    .verticalScroll(rememberScrollState())
            ) {
                Text(
                    text = stringResource(R.string.ai_tags_edit_hint),
                    style = MaterialTheme.typography.bodySmall,
                    color = scheme.onSurfaceVariant
                )
                Spacer(Modifier.height(12.dp))
                FlowRow(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    allTags.forEach { tag ->
                        val isSelected = tag in selected
                        val pillMod = if (isSelected) {
                            Modifier
                                .clip(GalleryTokens.PillShape)
                                .background(scheme.primaryContainer, GalleryTokens.PillShape)
                                .border(1.dp, scheme.primary, GalleryTokens.PillShape)
                        } else {
                            Modifier.glassPill(GalleryTokens.PillShape)
                        }
                        Box(
                            modifier = pillMod
                                .clickable {
                                    selected = if (isSelected) selected - tag else selected + tag
                                }
                                .padding(horizontal = 12.dp, vertical = 7.dp)
                        ) {
                            Text(
                                text = stringResource(tag.labelRes),
                                style = MaterialTheme.typography.labelMedium,
                                color = if (isSelected) scheme.onPrimaryContainer else scheme.onSurface,
                                fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Normal
                            )
                        }
                    }
                }
            }
            Spacer(Modifier.height(16.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.End,
                verticalAlignment = Alignment.CenterVertically
            ) {
                TextButton(onClick = onDismiss) {
                    Text(stringResource(R.string.action_cancel))
                }
                if (selected.isNotEmpty()) {
                    TextButton(onClick = { selected = emptySet() }) {
                        Text(stringResource(R.string.ai_tags_clear_selection))
                    }
                }
                TextButton(onClick = { onConfirm(selected) }) {
                    Text(stringResource(R.string.ai_tags_save))
                }
            }
        }
    }
}

@Composable
private fun SectionCard(
    title: String,
    rows: ImmutableList<MetaRow>,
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
        rows.forEachIndexed { idx, row ->
            if (idx > 0) {
                HorizontalDivider(color = scheme.outlineVariant.copy(alpha = 0.45f))
            }
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = if (spacious) 9.dp else 7.dp),
                verticalAlignment = Alignment.Top
            ) {
                Text(
                    text = row.label,
                    style = if (spacious) MaterialTheme.typography.bodyMedium else MaterialTheme.typography.bodySmall,
                    color = scheme.onSurfaceVariant,
                    modifier = Modifier.width(labelWidth)
                )
                Text(
                    text = row.value,
                    style = (if (spacious) MaterialTheme.typography.bodyLarge else MaterialTheme.typography.bodyMedium).tabular(),
                    color = scheme.onSurface,
                    modifier = Modifier.weight(1f)
                )
            }
        }
    }
}

private fun copyToClipboard(context: Context, text: String) {
    val manager = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager ?: return
    manager.setPrimaryClip(ClipData.newPlainText("图片元数据", text))
}


private fun codecLabel(mime: String): String =
    com.agallary.av.media.MediaCapability.codecLabel(mime).ifBlank { mime.substringAfter('/').uppercase(Locale.US) }

private fun bitrateText(bps: Int): String = when {
    bps >= 1_000_000 -> String.format(Locale.US, "%.2f Mbps", bps / 1_000_000f)
    else -> "${bps / 1000} kbps"
}
