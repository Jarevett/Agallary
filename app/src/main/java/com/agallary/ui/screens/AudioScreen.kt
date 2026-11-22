package com.agallary.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.outlined.MusicNote
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.paging.LoadState
import androidx.paging.compose.collectAsLazyPagingItems
import com.agallary.data.MediaItem
import com.agallary.ui.GalleryViewModel
import com.agallary.ui.components.EmptyState
import com.agallary.util.Fmt
import com.agallary.ui.theme.LocalGlass
import com.agallary.ui.theme.pressScale
import androidx.compose.runtime.remember

/**
 * 音频相册：单独一栏，按添加时间倒序。
 * 不显示波形/封面（系统缩略图对音频不可靠），用统一的音符图标 + 时长/大小，信息更实在。
 */
@Composable
fun AudioScreen(
    vm: GalleryViewModel,
    onOpen: (List<MediaItem>, Int) -> Unit,
    contentPadding: androidx.compose.foundation.layout.PaddingValues = androidx.compose.foundation.layout.PaddingValues(0.dp)
) {
    val items = vm.audio.collectAsLazyPagingItems()
    val list = items.itemSnapshotList.items

    if (items.itemCount == 0 && items.loadState.refresh is LoadState.Loading) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            CircularProgressIndicator(Modifier.size(28.dp), strokeWidth = 2.dp)
        }
        return
    }
    if (items.itemCount == 0) {
        Box(Modifier.fillMaxSize().padding(contentPadding), contentAlignment = Alignment.Center) {
            EmptyState(
                title = "没有音频文件",
                subtitle = "支持 MP3、AAC、FLAC、Opus、WAV、OGG",
                icon = Icons.Outlined.MusicNote
            )
        }
        return
    }

    val listState = androidx.compose.foundation.lazy.rememberLazyListState()
    com.agallary.ui.theme.ReportGlassScrolling(listState)
    LazyColumn(Modifier.fillMaxSize(), state = listState, contentPadding = contentPadding) {
        items(
            count = items.itemCount,
            key = { index -> items.peek(index)?.key ?: "audio-$index" }
        ) { index ->
            val item = items[index]
            if (item != null) {
                AudioRow(item) { onOpen(list, index) }
                HorizontalDivider(
                    color = MaterialTheme.colorScheme.outline.copy(alpha = 0.12f),
                    modifier = Modifier.padding(start = 76.dp, end = 16.dp)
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

@Composable
private fun AudioRow(item: MediaItem, onClick: () -> Unit) {
    val source = remember { androidx.compose.foundation.interaction.MutableInteractionSource() }
    Row(
        Modifier
            .fillMaxWidth()
            .pressScale(source, 0.98f, enabled = !LocalGlass.current.reduceMotion)
            .clickable(interactionSource = source, indication = androidx.compose.material3.ripple(), onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(
            Modifier
                .size(44.dp)
                .clip(RoundedCornerShape(12.dp))
                .background(MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.45f)),
            contentAlignment = Alignment.Center
        ) {
            Icon(Icons.Outlined.MusicNote, null, tint = MaterialTheme.colorScheme.onPrimaryContainer)
        }
        Column(Modifier.weight(1f).padding(start = 16.dp)) {
            Text(item.name, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(
                listOf(
                    Fmt.duration(item.durationMs),
                    Fmt.size(item.sizeBytes),
                    item.mime.substringAfter('/').uppercase()
                ).filter { it.isNotBlank() }.joinToString(" · "),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1
            )
        }
        Icon(Icons.Default.PlayArrow, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}
