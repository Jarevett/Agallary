package com.agallary.ui.screens

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.PlayArrow
import com.agallary.ui.icons.AppIcons
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.paging.LoadState
import androidx.paging.compose.collectAsLazyPagingItems
import com.agallary.R
import com.agallary.data.MediaItem
import com.agallary.ui.GalleryViewModel
import com.agallary.ui.SelectionController
import com.agallary.ui.components.EmptyState
import com.agallary.ui.theme.GalleryTokens
import com.agallary.ui.theme.LocalGlass
import com.agallary.ui.theme.Motion
import com.agallary.ui.theme.ReportGlassScrolling
import com.agallary.ui.theme.glassCard
import com.agallary.ui.theme.plus
import com.agallary.ui.theme.pressScale
import com.agallary.ui.theme.tabular
import com.agallary.util.Fmt

private val AudioThumbShape = RoundedCornerShape(14.dp)

/**
 * 音频视图：
 * · 统一采用光学毛玻璃浮卡列表，不解码缩略图（零 IO 负载，需求 #21）；
 * · 支持长按多选（分享、加入媒体库、书签、隐藏加密、删除，需求 #12）；
 * · 常规滚动路径零 Animatable 分配，仅在多选模式启用勾选弹出动效。
 */
@Composable
fun AudioScreen(
    vm: GalleryViewModel,
    selection: SelectionController? = null,
    onOpen: (List<MediaItem>, Int) -> Unit,
    contentPadding: PaddingValues = PaddingValues(0.dp)
) {
    val items = vm.audio.collectAsLazyPagingItems()
    val list = items.itemSnapshotList.items
    val refreshState = items.loadState.refresh
    var refreshSeenLoading by remember(items) { mutableStateOf(false) }
    var refreshGraceElapsed by remember(items) { mutableStateOf(false) }
    var showSpinner by remember(items) { mutableStateOf(false) }
    LaunchedEffect(items, refreshState, items.itemCount) {
        if (refreshState is LoadState.Loading) {
            refreshSeenLoading = true
            if (items.itemCount == 0 && !showSpinner) {
                kotlinx.coroutines.delay(120L)
                if (items.itemCount == 0 && items.loadState.refresh is LoadState.Loading) {
                    showSpinner = true
                }
            }
        } else {
            showSpinner = false
            if (items.itemCount == 0 && !refreshSeenLoading && !refreshGraceElapsed) {
                kotlinx.coroutines.delay(140L)
                refreshGraceElapsed = true
            }
        }
    }

    if (items.itemCount == 0 && showSpinner && refreshState is LoadState.Loading) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            CircularProgressIndicator(Modifier.size(28.dp), strokeWidth = 2.dp)
        }
        return
    }
    val emptyConfirmed = items.itemCount == 0 &&
        refreshState is LoadState.NotLoading &&
        (refreshState.endOfPaginationReached || refreshSeenLoading || refreshGraceElapsed)
    if (emptyConfirmed) {
        Box(Modifier.fillMaxSize().padding(contentPadding), contentAlignment = Alignment.Center) {
            EmptyState(
                title = stringResource(R.string.empty_audio_title),
                subtitle = stringResource(R.string.empty_audio_subtitle),
                icon = AppIcons.MusicNoteOutlined
            )
        }
        return
    }
    if (items.itemCount == 0) {
        Box(Modifier.fillMaxSize())
        return
    }

    val listState = androidx.compose.foundation.lazy.rememberLazyListState()
    ReportGlassScrolling(listState)
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        state = listState,
        contentPadding = contentPadding.plus(horizontal = 14.dp, top = 6.dp, bottom = 12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        items(
            count = items.itemCount,
            key = { index -> items.peek(index)?.key ?: "audio-$index" }
        ) { index ->
            val item = items[index]
            if (item != null) {
                val selected by remember(selection, item.key) {
                    derivedStateOf { selection?.map?.containsKey(item.key) == true }
                }
                AudioRow(
                    item = item,
                    selecting = selection?.active == true,
                    selected = selected,
                    onClick = {
                        if (selection != null && selection.active) {
                            selection.handleListClick(list, index, item, scene = "audio")
                        } else {
                            onOpen(list, index)
                        }
                    },
                    onLongClick = { selection?.enter(item, position = index) }
                )
            }
        }
        if (items.loadState.append is LoadState.Loading) {
            item {
                Box(Modifier.fillMaxWidth().padding(16.dp), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                }
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun AudioRow(
    item: MediaItem,
    selecting: Boolean,
    selected: Boolean,
    onClick: () -> Unit,
    onLongClick: () -> Unit
) {
    val source = remember { MutableInteractionSource() }
    val scheme = MaterialTheme.colorScheme
    val spec = LocalGlass.current
    val artworkBrush = remember(scheme) {
        Brush.linearGradient(
            listOf(
                scheme.primaryContainer.copy(alpha = 0.78f),
                scheme.primary.copy(alpha = 0.22f)
            )
        )
    }
    Row(
        Modifier
            .fillMaxWidth()
            .pressScale(source, 0.975f, enabled = !spec.reduceMotion)
            .glassCard(GalleryTokens.ControlShape, clipContent = false)
            .then(
                if (selected) {
                    Modifier
                        .background(scheme.primaryContainer.copy(alpha = 0.24f), GalleryTokens.ControlShape)
                        .border(1.dp, scheme.primary.copy(alpha = 0.55f), GalleryTokens.ControlShape)
                } else Modifier
            )
            .combinedClickable(
                interactionSource = source,
                indication = null,
                onClick = onClick,
                onLongClick = onLongClick
            )
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        val thumbRim = if (spec.isGlass) spec.specularTop.copy(alpha = 0.35f) else spec.solidBorder
        Box(
            Modifier
                .size(46.dp)
                .drawWithCache {
                    val r = 14.dp.toPx()
                    val sw = (0.75f * density).coerceAtLeast(1f)
                    val st = Stroke(width = sw)
                    val half = sw * 0.5f
                    onDrawBehind {
                        drawRoundRect(artworkBrush, cornerRadius = CornerRadius(r))
                        drawRoundRect(
                            thumbRim,
                            topLeft = Offset(half, half),
                            size = Size(size.width - sw, size.height - sw),
                            cornerRadius = CornerRadius(r),
                            style = st
                        )
                    }
                },
            contentAlignment = Alignment.Center
        ) {
            Icon(AppIcons.MusicNoteRounded, null, tint = scheme.onPrimaryContainer, modifier = Modifier.size(22.dp))
        }
        Column(Modifier.weight(1f).padding(start = 14.dp, end = 10.dp)) {
            Text(
                item.name,
                style = MaterialTheme.typography.titleSmall,
                color = scheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            val subtitle = remember(item.key, item.durationMs, item.sizeBytes, item.mime) {
                listOf(
                    Fmt.duration(item.durationMs),
                    Fmt.size(item.sizeBytes),
                    item.mime.substringAfter('/').uppercase()
                ).filter { it.isNotBlank() }.joinToString(" · ")
            }
            Text(
                subtitle,
                style = MaterialTheme.typography.labelSmall.tabular(),
                color = scheme.onSurfaceVariant,
                maxLines = 1,
                modifier = Modifier.padding(top = 2.dp)
            )
        }
        if (selecting) {
            val checkProgress by animateFloatAsState(
                targetValue = if (selected) 1f else 0f,
                animationSpec = if (spec.reduceMotion) Motion.standard(Motion.REDUCE) else Motion.tactileSpring(),
                label = "audioSel"
            )
            Box(
                Modifier
                    .size(24.dp)
                    .clip(CircleShape)
                    .border(
                        width = 1.5.dp,
                        color = if (selected) scheme.primary else scheme.onSurfaceVariant.copy(alpha = 0.55f),
                        shape = CircleShape
                    ),
                contentAlignment = Alignment.Center
            ) {
                Box(
                    Modifier
                        .fillMaxSize()
                        .graphicsLayer {
                            scaleX = checkProgress
                            scaleY = checkProgress
                            alpha = checkProgress.coerceIn(0f, 1f)
                        }
                        .background(scheme.primary, CircleShape),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(Icons.Default.Check, null, tint = scheme.onPrimary, modifier = Modifier.size(15.dp))
                }
            }
        } else {
            val playBg = scheme.primaryContainer.copy(alpha = if (spec.dark) 0.45f else 0.58f)
            Box(
                Modifier
                    .size(34.dp)
                    .drawWithCache {
                        onDrawBehind { drawCircle(playBg) }
                    },
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    Icons.Default.PlayArrow,
                    contentDescription = null,
                    tint = scheme.onPrimaryContainer,
                    modifier = Modifier.size(18.dp)
                )
            }
        }
    }
}
