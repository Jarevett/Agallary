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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.outlined.Folder
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.PhotoAlbum
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.paging.compose.collectAsLazyPagingItems
import coil.compose.AsyncImage
import coil.request.ImageRequest
import com.agallary.data.FolderEntry
import com.agallary.data.MediaItem
import com.agallary.ui.GalleryViewModel
import com.agallary.ui.SelectionController
import com.agallary.ui.components.EmptyState
import com.agallary.ui.components.MediaGrid
import com.agallary.ui.components.BarAction
import com.agallary.ui.components.GlassActionBar
import com.agallary.ui.components.SelectionBottomBar
import com.agallary.ui.theme.GlassScaffold
import com.agallary.ui.theme.LocalGlass
import com.agallary.ui.theme.Motion
import com.agallary.ui.theme.glassBarColors
import com.agallary.ui.theme.plus
import com.agallary.ui.theme.pressScale

@Composable
fun FoldersScreen(
    folders: List<FolderEntry>,
    onOpen: (FolderEntry) -> Unit,
    contentPadding: androidx.compose.foundation.layout.PaddingValues = androidx.compose.foundation.layout.PaddingValues(0.dp)
) {
    if (folders.isEmpty()) {
        Box(Modifier.fillMaxSize().padding(contentPadding), contentAlignment = Alignment.Center) {
            EmptyState(
                title = "没有找到文件夹",
                subtitle = "媒体库为空，或者权限未授予完整。",
                icon = androidx.compose.material.icons.Icons.Outlined.Folder
            )
        }
        return
    }
    val listState = androidx.compose.foundation.lazy.rememberLazyListState()
    com.agallary.ui.theme.ReportGlassScrolling(listState)
    LazyColumn(Modifier.fillMaxSize(), state = listState, contentPadding = contentPadding) {
        items(folders, key = { it.bucketId }) { folder ->
            FolderRow(folder) { onOpen(folder) }
            HorizontalDivider(
                color = MaterialTheme.colorScheme.outline.copy(alpha = 0.12f),
                modifier = Modifier.padding(start = 88.dp, end = 16.dp)
            )
        }
    }
}

@Composable
private fun FolderRow(folder: FolderEntry, onClick: () -> Unit) {
    val context = LocalContext.current
    val source = remember { androidx.compose.foundation.interaction.MutableInteractionSource() }
    Row(
        Modifier
            .fillMaxWidth()
            .pressScale(source, 0.98f, enabled = !LocalGlass.current.reduceMotion)
            .clickable(interactionSource = source, indication = androidx.compose.material3.ripple(), onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(
            Modifier
                .size(56.dp)
                .clip(RoundedCornerShape(12.dp))
                .background(MaterialTheme.colorScheme.surfaceVariant),
            contentAlignment = Alignment.Center
        ) {
            val cover = folder.cover
            if (cover != null) {
                AsyncImage(
                    model = ImageRequest.Builder(context).data(cover.uri).size(200).crossfade(false).build(),
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize()
                )
            } else {
                Icon(Icons.Default.Folder, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        Column(Modifier.weight(1f).padding(start = 16.dp)) {
            Text(folder.name, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(
                folder.path.ifBlank { folder.name },
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
        Text(
            "${folder.count}",
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier
                .padding(start = 8.dp)
                .clip(RoundedCornerShape(50))
                .background(MaterialTheme.colorScheme.onSurface.copy(alpha = 0.07f))
                .padding(horizontal = 8.dp, vertical = 2.dp)
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun FolderDetailScreen(
    vm: GalleryViewModel,
    bucketId: Long,
    title: String,
    selection: SelectionController,
    onBack: () -> Unit,
    onOpen: (List<MediaItem>, Int) -> Unit,
    onShare: (List<MediaItem>) -> Unit,
    onDelete: (List<MediaItem>) -> Unit,
    onAddToAlbum: (List<MediaItem>) -> Unit,
    gridState: androidx.compose.foundation.lazy.grid.LazyGridState =
        androidx.compose.foundation.lazy.grid.rememberLazyGridState()
) {
    val flow = com.agallary.ui.rememberPagingFlow(bucketId) { vm.folderFlow(bucketId) }
    val items = flow.collectAsLazyPagingItems()
    val list = items.itemSnapshotList.items

    GlassScaffold(
        topBar = {
            androidx.compose.animation.AnimatedContent(
                targetState = selection.active,
                transitionSpec = { Motion.titleSwap(up = targetState) using null },
                label = "folderTopBar"
            ) { selecting ->
                if (selecting) {
                    TopAppBar(
                        colors = glassBarColors(MaterialTheme.colorScheme.surface),
                        navigationIcon = { TextButton(onClick = { selection.clear() }) { Text("取消") } },
                        title = { Text("已选择 ${selection.count} 项") }
                    )
                } else {
                    TopAppBar(
                        colors = glassBarColors(),
                        navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.Default.ArrowBack, "返回") } },
                        title = { Text(title, maxLines = 1, overflow = TextOverflow.Ellipsis) }
                    )
                }
            }
        },
        bottomBar = {
            SelectionBottomBar(selection.active) {
                GlassActionBar(
                    listOf(
                        BarAction("分享", Icons.Default.Share) { onShare(selection.items) },
                        BarAction("加入相簿", Icons.Outlined.PhotoAlbum) { onAddToAlbum(selection.items) },
                        BarAction("删除", Icons.Outlined.Delete, destructive = true) { onDelete(selection.items) }
                    )
                )
            }
        }
    ) { padding ->
        MediaGrid(
            items = items,
            gridState = gridState,
            contentPadding = padding.plus(horizontal = 2.dp, top = 2.dp, bottom = 8.dp),
            fastScrollThreshold = 50,
            columns = 3,
            selection = selection,
            onOpen = { onOpen(list, it) },
            emptyContent = { EmptyState(title = "这个文件夹是空的", icon = androidx.compose.material.icons.Icons.Outlined.Folder) }
        )
    }
}
