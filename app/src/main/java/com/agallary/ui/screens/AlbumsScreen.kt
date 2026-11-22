package com.agallary.ui.screens

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.PhotoAlbum
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.PhotoAlbum
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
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
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.paging.compose.collectAsLazyPagingItems
import coil.compose.AsyncImage
import coil.request.ImageRequest
import com.agallary.data.Album
import com.agallary.data.MediaItem
import com.agallary.ui.GalleryViewModel
import com.agallary.ui.SelectionController
import com.agallary.ui.components.ConfirmDialog
import com.agallary.ui.components.EmptyState
import com.agallary.ui.components.MediaGrid
import com.agallary.ui.components.TextInputDialog
import com.agallary.ui.components.BarAction
import com.agallary.ui.components.GlassActionBar
import com.agallary.ui.components.GlassDropdownMenu
import com.agallary.ui.components.SelectionBottomBar
import com.agallary.ui.theme.GlassScaffold
import com.agallary.ui.theme.LocalGlass
import com.agallary.ui.theme.Motion
import com.agallary.ui.theme.glassBarColors
import com.agallary.ui.theme.glassCard
import com.agallary.ui.theme.plus
import com.agallary.ui.theme.pressScale
import androidx.compose.foundation.border
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.material3.ripple
import androidx.compose.ui.draw.drawWithCache

@Composable
fun AlbumsScreen(
    vm: GalleryViewModel,
    onOpenFolder: (com.agallary.data.FolderEntry) -> Unit,
    onOpenAlbum: (Album) -> Unit,
    onCreateAlbum: () -> Unit,
    contentPadding: androidx.compose.foundation.layout.PaddingValues = androidx.compose.foundation.layout.PaddingValues(12.dp)
) {
    val albums by vm.albums.collectAsStateWithLifecycle()
    val folders by vm.folders.collectAsStateWithLifecycle()
    var renaming by remember { mutableStateOf<Album?>(null) }
    var deleting by remember { mutableStateOf<Album?>(null) }

    androidx.compose.runtime.LaunchedEffect(Unit) { vm.ensureFoldersLoaded() }

    val listState = androidx.compose.foundation.lazy.grid.rememberLazyGridState()
    com.agallary.ui.theme.ReportGlassScrolling(listState)
    LazyVerticalGrid(
        columns = GridCells.Fixed(2),
        state = listState,
        contentPadding = contentPadding,
        horizontalArrangement = Arrangement.spacedBy(14.dp),
        verticalArrangement = Arrangement.spacedBy(18.dp),
        modifier = Modifier.fillMaxSize()
    ) {
        item(span = { androidx.compose.foundation.lazy.grid.GridItemSpan(maxLineSpan) }) {
            SectionHeader("文件夹相簿", "${folders.size} 个")
        }
        items(folders, key = { "folder-${it.bucketId}" }) { folder ->
            FolderAlbumCard(folder) { onOpenFolder(folder) }
        }
        if (folders.isEmpty()) {
            item(span = { androidx.compose.foundation.lazy.grid.GridItemSpan(maxLineSpan) }) {
                Text(
                    "还没有文件夹相簿（媒体库为空或权限未授予）",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(vertical = 8.dp)
                )
            }
        }

        item(span = { androidx.compose.foundation.lazy.grid.GridItemSpan(maxLineSpan) }) {
            SectionHeader("我的相簿", "${albums.size} 个")
        }
        items(albums, key = { it.id }) { album ->
            AlbumCard(
                album = album,
                onOpen = { onOpenAlbum(album) },
                onRename = { renaming = album },
                onDelete = { deleting = album }
            )
        }
        item {
            NewAlbumTile(onCreateAlbum)
        }
    }

    renaming?.let { album ->
        TextInputDialog(
            title = "重命名相簿",
            label = "名称",
            initial = album.name,
            onConfirm = { vm.renameAlbum(album.id, it) },
            onDismiss = { renaming = null }
        )
    }
    deleting?.let { album ->
        ConfirmDialog(
            title = "删除「${album.name}」？",
            text = "只删除相簿本身，照片文件不会被删除。",
            confirmLabel = "删除",
            destructive = true,
            onConfirm = { vm.deleteAlbum(album.id) },
            onDismiss = { deleting = null }
        )
    }
}

@Composable
private fun SectionHeader(title: String, trailing: String) {
    Row(
        // 与卡片左边缘对齐（contentPadding 已经给了 16dp）；层级与时间流日期组头一致，低于页面标题
        Modifier.fillMaxWidth().padding(top = 8.dp, bottom = 0.dp),
        verticalAlignment = Alignment.Bottom
    ) {
        Text(title, style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold))
        Text(
            "  $trailing",
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(bottom = 2.dp)
        )
    }
}

/** 文件夹相册卡片：封面 + 名称 + 数量，点击进入该文件夹 */
@Composable
private fun FolderAlbumCard(folder: com.agallary.data.FolderEntry, onClick: () -> Unit) {
    val source = remember { MutableInteractionSource() }
    CoverCard(
        name = folder.name,
        count = folder.count,
        cover = folder.cover?.uri,
        placeholder = Icons.Default.Folder,
        source = source,
        clickModifier = Modifier.clickable(interactionSource = source, indication = ripple(), onClick = onClick)
    )
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun AlbumCard(
    album: Album,
    onOpen: () -> Unit,
    onRename: () -> Unit,
    onDelete: () -> Unit
) {
    var menu by remember { mutableStateOf(false) }
    val source = remember { MutableInteractionSource() }
    Box {
        CoverCard(
            name = album.name,
            count = album.count,
            cover = album.coverUri?.let { android.net.Uri.parse(it) },
            placeholder = Icons.Outlined.PhotoAlbum,
            source = source,
            clickModifier = Modifier.combinedClickable(
                interactionSource = source,
                indication = ripple(),
                onClick = onOpen,
                onLongClick = { menu = true }
            )
        )
        GlassDropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
            DropdownMenuItem(text = { Text("重命名") }, onClick = { menu = false; onRename() })
            DropdownMenuItem(text = { Text("删除相簿") }, onClick = { menu = false; onDelete() })
        }
    }
}

/**
 * 相簿/文件夹封面卡：16dp 圆角、按压回弹、右下角半透明数量胶囊、名称在卡片下方。
 * 封面仍走全局 Coil（同步命中内存缓存、首帧出图），不做淡入。
 */
@Composable
private fun CoverCard(
    name: String,
    count: Int,
    cover: android.net.Uri?,
    placeholder: androidx.compose.ui.graphics.vector.ImageVector,
    source: MutableInteractionSource,
    clickModifier: Modifier
) {
    val context = LocalContext.current
    val reduce = LocalGlass.current.reduceMotion
    Column(Modifier.pressScale(source, 0.96f, enabled = !reduce)) {
        Box(
            Modifier
                .fillMaxWidth()
                .aspectRatio(1f)
                .clip(RoundedCornerShape(16.dp))
                .background(MaterialTheme.colorScheme.surfaceVariant)
                .then(clickModifier)
        ) {
            if (cover != null) {
                AsyncImage(
                    model = ImageRequest.Builder(context).data(cover).size(600).crossfade(false).build(),
                    contentDescription = name,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize()
                )
            } else {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Icon(
                        placeholder,
                        null,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(36.dp)
                    )
                }
            }
            Box(
                Modifier
                    .align(Alignment.BottomEnd)
                    .padding(8.dp)
                    .clip(RoundedCornerShape(50))
                    .background(Color.Black.copy(alpha = 0.50f))
                    .border(0.5.dp, Color.White.copy(alpha = 0.18f), RoundedCornerShape(50))
                    .padding(horizontal = 8.dp, vertical = 3.dp)
            ) {
                Text("$count", color = Color.White, fontSize = 11.sp, fontWeight = FontWeight.Medium)
            }
        }
        Text(
            name,
            style = MaterialTheme.typography.bodyMedium,
            fontWeight = FontWeight.Medium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(top = 8.dp)
        )
    }
}

/** 新建相簿：虚线描边的占位卡 */
@Composable
private fun NewAlbumTile(onClick: () -> Unit) {
    val source = remember { MutableInteractionSource() }
    val primary = MaterialTheme.colorScheme.primary
    val reduce = LocalGlass.current.reduceMotion
    Column(Modifier.pressScale(source, 0.96f, enabled = !reduce)) {
        Column(
            Modifier
                .fillMaxWidth()
                .aspectRatio(1f)
                .clip(RoundedCornerShape(16.dp))
                .glassCard(RoundedCornerShape(16.dp))
                .drawWithCache {
                    val stroke = androidx.compose.ui.graphics.drawscope.Stroke(
                        width = 1.5.dp.toPx(),
                        pathEffect = androidx.compose.ui.graphics.PathEffect.dashPathEffect(
                            floatArrayOf(6.dp.toPx(), 5.dp.toPx())
                        )
                    )
                    val r = 16.dp.toPx()
                    onDrawWithContent {
                        drawContent()
                        val inset = stroke.width / 2
                        drawRoundRect(
                            color = primary.copy(alpha = 0.5f),
                            topLeft = androidx.compose.ui.geometry.Offset(inset, inset),
                            size = androidx.compose.ui.geometry.Size(size.width - stroke.width, size.height - stroke.width),
                            cornerRadius = androidx.compose.ui.geometry.CornerRadius(r),
                            style = stroke
                        )
                    }
                }
                .clickable(interactionSource = source, indication = ripple(), onClick = onClick),
            verticalArrangement = Arrangement.Center,
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Icon(Icons.Default.Add, null, tint = primary, modifier = Modifier.size(32.dp))
            Text("新建相簿", style = MaterialTheme.typography.labelLarge, color = primary)
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AlbumDetailScreen(
    vm: GalleryViewModel,
    albumId: Long,
    title: String,
    selection: SelectionController,
    onBack: () -> Unit,
    onOpen: (List<MediaItem>, Int) -> Unit,
    onShare: (List<MediaItem>) -> Unit,
    onDelete: (List<MediaItem>) -> Unit,
    onAddToAlbum: (List<MediaItem>) -> Unit,
    onRemoveFromAlbum: (List<MediaItem>) -> Unit,
    onSetCover: (MediaItem) -> Unit,
    gridState: androidx.compose.foundation.lazy.grid.LazyGridState =
        androidx.compose.foundation.lazy.grid.rememberLazyGridState()
) {
    val albums by vm.albums.collectAsStateWithLifecycle()
    val album = albums.firstOrNull { it.id == albumId }
    val flow = com.agallary.ui.rememberPagingFlow(albumId) { vm.albumFlow(albumId) }
    val items = flow.collectAsLazyPagingItems()
    val list = items.itemSnapshotList.items

    var menu by remember { mutableStateOf(false) }
    var renaming by remember { mutableStateOf(false) }
    var deleting by remember { mutableStateOf(false) }

    GlassScaffold(
        topBar = {
            androidx.compose.animation.AnimatedContent(
                targetState = selection.active,
                transitionSpec = { Motion.titleSwap(up = targetState) using null },
                label = "albumTopBar"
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
                        title = { Text(album?.name ?: title, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                        actions = {
                            Box {
                                IconButton(onClick = { menu = true }) { Icon(Icons.Default.MoreVert, "更多") }
                                GlassDropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                                    DropdownMenuItem(text = { Text("重命名") }, onClick = { menu = false; renaming = true })
                                    DropdownMenuItem(text = { Text("删除相簿") }, onClick = { menu = false; deleting = true })
                                }
                            }
                        }
                    )
                }
            }
        },
        bottomBar = {
            SelectionBottomBar(selection.active) {
                GlassActionBar(
                    listOf(
                        BarAction("移出", Icons.Outlined.Delete, destructive = true) {
                            onRemoveFromAlbum(selection.items); selection.clear()
                        },
                        BarAction("分享", Icons.Default.Share) { onShare(selection.items) },
                        BarAction("加入相簿", Icons.Outlined.PhotoAlbum) { onAddToAlbum(selection.items) },
                        BarAction("设为封面", Icons.Default.Star) {
                            selection.items.firstOrNull()?.let { onSetCover(it) }
                            selection.clear()
                        }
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
            showHeaders = false,
            emptyContent = {
                EmptyState(
                    title = "这个相簿还是空的",
                    subtitle = "去时间流长按照片，选「加入相簿」即可。"
                )
            }
        )
    }

    if (renaming) {
        TextInputDialog(
            title = "重命名相簿",
            label = "名称",
            initial = album?.name ?: title,
            onConfirm = { vm.renameAlbum(albumId, it) },
            onDismiss = { renaming = false }
        )
    }
    if (deleting) {
        ConfirmDialog(
            title = "删除相簿？",
            text = "只删除相簿，照片文件保留。",
            confirmLabel = "删除",
            destructive = true,
            onConfirm = { vm.deleteAlbum(albumId); onBack() },
            onDismiss = { deleting = false }
        )
    }
}

@OptIn(ExperimentalFoundationApi::class)
fun Modifier.combinedClickableCompat(onClick: () -> Unit): Modifier =
    this.combinedClickable(onClick = onClick)

@OptIn(ExperimentalFoundationApi::class)
private fun Modifier.clickableCompat(onClick: () -> Unit): Modifier =
    this.combinedClickable(onClick = onClick)
