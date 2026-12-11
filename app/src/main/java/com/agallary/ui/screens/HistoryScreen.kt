package com.agallary.ui.screens

import android.net.Uri
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.PlayArrow
import com.agallary.ui.icons.AppIcons
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil3.compose.AsyncImage
import coil3.request.ImageRequest
import coil3.request.allowRgb565
import coil3.request.crossfade
import coil3.size.Precision
import com.agallary.R
import com.agallary.data.MediaItem
import com.agallary.model.RecentItem
import com.agallary.ui.GalleryViewModel
import com.agallary.ui.components.ConfirmDialog
import com.agallary.ui.components.EmptyState
import com.agallary.ui.components.TactileIconButton
import com.agallary.ui.theme.GalleryTokens
import com.agallary.ui.theme.GlassScaffold
import com.agallary.ui.theme.LocalGlass
import com.agallary.ui.theme.Motion
import com.agallary.ui.theme.ReportGlassScrolling
import com.agallary.ui.theme.glassBarColors
import com.agallary.ui.theme.glassCard
import com.agallary.ui.theme.plus
import com.agallary.ui.theme.pressScale
import com.agallary.ui.theme.tabular
import com.agallary.util.Fmt
import kotlinx.coroutines.launch

private val HistoryThumbShape = RoundedCornerShape(14.dp)

/**
 * 最近打开历史列表（需求 #9）。
 * 统一采用光学毛玻璃卡片列表与舒展的条目移除补位动画。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HistoryScreen(
    vm: GalleryViewModel,
    onBack: () -> Unit,
    onOpen: (List<MediaItem>, Int) -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val recent by vm.recentItems.collectAsStateWithLifecycle()
    var confirmClear by remember { mutableStateOf(false) }
    val reduce = LocalGlass.current.reduceMotion

    GlassScaffold(
        topBar = {
            TopAppBar(
                colors = glassBarColors(),
                navigationIcon = {
                    TactileIconButton(onClick = onBack) { Icon(AppIcons.ArrowBack, stringResource(R.string.cd_back)) }
                },
                title = {
                    Column {
                        Text(stringResource(R.string.history_title), style = MaterialTheme.typography.titleLarge)
                        if (recent.isNotEmpty()) {
                            Text(
                                stringResource(R.string.records_count, recent.size),
                                style = MaterialTheme.typography.labelSmall.tabular(),
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                },
                actions = {
                    if (recent.isNotEmpty()) {
                        TextButton(onClick = { confirmClear = true }, shape = CircleShape) { Text(stringResource(R.string.action_clear)) }
                    }
                }
            )
        }
    ) { padding ->
        if (recent.isEmpty()) {
            Box(Modifier.fillMaxSize().padding(padding), contentAlignment = Alignment.Center) {
                EmptyState(
                    title = stringResource(R.string.empty_history_title),
                    subtitle = stringResource(R.string.empty_history_subtitle),
                    icon = AppIcons.History
                )
            }
        } else {
            val listState = rememberLazyListState()
            ReportGlassScrolling(listState)
            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                state = listState,
                contentPadding = padding.plus(horizontal = 14.dp, top = 8.dp, bottom = 20.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                items(recent, key = { it.uri }) { entry ->
                    HistoryRow(
                        item = entry,
                        onClick = {
                            scope.launch {
                                val resolved = runCatching { vm.itemForRecent(entry) }.getOrNull()
                                if (resolved != null) {
                                    onOpen(listOf(resolved), 0)
                                } else {
                                    Toast.makeText(context, context.getString(R.string.toast_cannot_open_file), Toast.LENGTH_SHORT).show()
                                }
                            }
                        },
                        onRemove = { vm.removeRecent(entry.uri) },
                        modifier = Modifier.animateItem(
                            fadeInSpec = Motion.smooth(if (reduce) Motion.REDUCE else Motion.MEDIUM),
                            placementSpec = Motion.smooth(if (reduce) Motion.REDUCE else Motion.MEDIUM),
                            fadeOutSpec = Motion.exit(if (reduce) Motion.REDUCE else Motion.SHORT)
                        )
                    )
                }
            }
        }
    }

    if (confirmClear) {
        ConfirmDialog(
            title = stringResource(R.string.dialog_clear_history_title),
            text = stringResource(R.string.dialog_clear_history_text),
            confirmLabel = stringResource(R.string.action_clear),
            destructive = true,
            onConfirm = { vm.clearHistory(); confirmClear = false },
            onDismiss = { confirmClear = false }
        )
    }
}

@Composable
private fun HistoryRow(
    item: RecentItem,
    onClick: () -> Unit,
    onRemove: () -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val source = remember { MutableInteractionSource() }
    val spec = LocalGlass.current
    val scheme = MaterialTheme.colorScheme
    val isAudio = remember(item.badge, item.displayName) {
        val b = item.badge.lowercase()
        val n = item.displayName.lowercase()
        b.contains("audio") || b.contains("音频") ||
            n.endsWith(".mp3") || n.endsWith(".wav") || n.endsWith(".flac") ||
            n.endsWith(".ogg") || n.endsWith(".opus") || n.endsWith(".m4a") || n.endsWith(".aac")
    }
    val isVideo = remember(item.badge, item.displayName) {
        val b = item.badge.lowercase()
        val n = item.displayName.lowercase()
        b.contains("video") || b.contains("视频") ||
            n.endsWith(".mp4") || n.endsWith(".mkv") || n.endsWith(".mov") || n.endsWith(".webm")
    }

    Row(
        modifier
            .fillMaxWidth()
            .pressScale(source, 0.975f, enabled = !spec.reduceMotion)
            .glassCard(GalleryTokens.ControlShape, clipContent = false)
            .clickable(interactionSource = source, indication = null, onClick = onClick)
            .padding(start = 12.dp, end = 6.dp, top = 10.dp, bottom = 10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(
            Modifier
                .size(54.dp)
                .clip(HistoryThumbShape)
                .background(
                    if (isAudio) scheme.primaryContainer.copy(alpha = 0.58f)
                    else scheme.surfaceVariant
                )
                .border(0.75.dp, if (spec.isGlass) spec.hairline else spec.solidBorder, HistoryThumbShape),
            contentAlignment = Alignment.Center
        ) {
            if (isAudio) {
                Icon(AppIcons.MusicNoteOutlined, null, tint = scheme.onPrimaryContainer)
            } else {
                AsyncImage(
                    model = ImageRequest.Builder(context)
                        .data(runCatching { Uri.parse(item.uri) }.getOrNull())
                        .size(192)
                        .precision(Precision.INEXACT)
                        .allowRgb565(true)
                        .crossfade(false)
                        .build(),
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize()
                )
                if (isVideo) {
                    Box(
                        Modifier
                            .size(24.dp)
                            .clip(CircleShape)
                            .background(Color(0x99080C10)),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            Icons.Default.PlayArrow,
                            null,
                            tint = Color.White,
                            modifier = Modifier.size(15.dp)
                        )
                    }
                }
            }
        }
        Column(Modifier.weight(1f).padding(start = 14.dp, end = 4.dp)) {
            Text(
                item.displayName.ifBlank { stringResource(R.string.unnamed) },
                style = MaterialTheme.typography.titleSmall,
                color = scheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            val meta = buildList {
                if (item.badge.isNotBlank()) add(item.badge)
                if (item.width > 0 && item.height > 0) add("${item.width}×${item.height}")
                if (item.sizeBytes > 0) add(Fmt.size(item.sizeBytes))
                if (item.timestamp > 0) add(Fmt.full(item.timestamp))
            }.joinToString(" · ")
            if (meta.isNotEmpty()) {
                Text(
                    meta,
                    style = MaterialTheme.typography.labelSmall.tabular(),
                    color = scheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(top = 2.dp)
                )
            }
        }
        TactileIconButton(onClick = onRemove) {
            Icon(
                Icons.Default.Close,
                contentDescription = stringResource(R.string.cd_remove_record),
                tint = scheme.onSurfaceVariant,
                modifier = Modifier.size(18.dp)
            )
        }
    }
}
