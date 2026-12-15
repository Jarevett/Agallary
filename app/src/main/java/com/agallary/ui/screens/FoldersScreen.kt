package com.agallary.ui.screens

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.material.icons.filled.Check
import androidx.compose.runtime.getValue
import com.agallary.ui.components.rememberPinchColumnZoom
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.ui.res.stringResource
import com.agallary.R
import com.agallary.ui.icons.AppIcons
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.paging.compose.collectAsLazyPagingItems
import coil3.compose.AsyncImage
import coil3.request.ImageRequest
import coil3.request.allowRgb565
import coil3.request.crossfade
import coil3.size.Precision
import com.agallary.data.FolderEntry
import com.agallary.data.GridColumnPolicy
import com.agallary.data.MediaItem
import com.agallary.data.MediaKind
import com.agallary.data.thumbUri
import com.agallary.ui.GalleryViewModel
import com.agallary.ui.SelectionController
import com.agallary.ui.components.BarAction
import com.agallary.ui.components.EmptyState
import com.agallary.ui.components.GlassActionBar
import com.agallary.ui.components.MediaGrid
import com.agallary.ui.components.RangeSelectButton
import com.agallary.ui.components.SelectionBottomBar
import com.agallary.ui.components.TactileIconButton
import com.agallary.ui.theme.GalleryTokens
import com.agallary.ui.theme.GlassScaffold
import com.agallary.ui.theme.ImmutableList
import com.agallary.ui.theme.LocalGlass
import com.agallary.ui.theme.Motion
import com.agallary.ui.theme.ReportGlassScrolling
import com.agallary.ui.theme.glassBarColors
import com.agallary.ui.theme.glassCard
import com.agallary.ui.theme.plus
import com.agallary.ui.theme.pressScale
import com.agallary.ui.theme.tabular
import com.agallary.ui.theme.toImmutableList
import com.agallary.util.AppLog
import kotlinx.coroutines.launch

private val FolderThumbShape = RoundedCornerShape(14.dp)

@Composable
fun FoldersScreen(
    folders: ImmutableList<FolderEntry>,
    onOpen: (FolderEntry) -> Unit,
    contentPadding: PaddingValues = PaddingValues(16.dp)
) {
    if (folders.isEmpty()) {
        Box(Modifier.fillMaxSize().padding(contentPadding), contentAlignment = Alignment.Center) {
            EmptyState(
                title = stringResource(R.string.empty_folders_title),
                subtitle = stringResource(R.string.empty_folders_subtitle),
                icon = AppIcons.FolderOutlined
            )
        }
        return
    }
    val listState = androidx.compose.foundation.lazy.rememberLazyListState()
    ReportGlassScrolling(listState)
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        state = listState,
        contentPadding = contentPadding,
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        items(folders, key = { it.bucketId }) { folder ->
            FolderRow(folder) { onOpen(folder) }
        }
    }
}

/** 文件夹毛玻璃列表行：统一光学卡片容器、14dp 缩略图 + 发丝边、等宽数字数量胶囊 + 轻箭头，支持媒体库多选复选圆圈 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun FolderRow(
    folder: FolderEntry,
    modifier: Modifier = Modifier,
    selectionActive: Boolean = false,
    selected: Boolean = false,
    onLongClick: (() -> Unit)? = null,
    onClick: () -> Unit
) {
    val context = LocalContext.current
    val source = remember { MutableInteractionSource() }
    val spec = LocalGlass.current
    val scheme = MaterialTheme.colorScheme
    val cover = folder.cover
    val thumbShape = FolderThumbShape
    val checkProgress by animateFloatAsState(
        targetValue = if (selected) 1f else 0f,
        animationSpec = if (spec.reduceMotion) Motion.standard(Motion.SHORT) else Motion.pop(),
        label = "folderRowSel"
    )
    Row(
        modifier
            .fillMaxWidth()
            .pressScale(source, 0.975f, enabled = !spec.reduceMotion)
            .glassCard(GalleryTokens.ControlShape, clipContent = false)
            .then(
                if (selectionActive && selected) {
                    Modifier
                        .clip(GalleryTokens.ControlShape)
                        .background(scheme.primary.copy(alpha = 0.14f))
                        .border(1.25.dp, scheme.primary.copy(alpha = 0.65f), GalleryTokens.ControlShape)
                } else Modifier
            )
            .then(
                if (onLongClick != null) {
                    Modifier.combinedClickable(
                        interactionSource = source,
                        indication = null,
                        onClick = onClick,
                        onLongClick = onLongClick
                    )
                } else {
                    Modifier.clickable(interactionSource = source, indication = null, onClick = onClick)
                }
            )
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        if (selectionActive) {
            Box(
                modifier = Modifier
                    .padding(end = 10.dp)
                    .size(22.dp)
                    .clip(CircleShape)
                    .background(Color.Black.copy(alpha = 0.24f))
                    .border(1.5.dp, scheme.onSurface.copy(alpha = 0.65f), CircleShape),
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
        }
        Box(
            Modifier
                .size(54.dp)
                .clip(thumbShape)
                .background(
                    if (cover?.kind == MediaKind.AUDIO) scheme.primaryContainer.copy(alpha = 0.58f)
                    else scheme.surfaceVariant
                )
                .border(0.75.dp, if (spec.isGlass) spec.hairline else spec.solidBorder, thumbShape),
            contentAlignment = Alignment.Center
        ) {
            when {
                cover == null -> Icon(AppIcons.Folder, null, tint = scheme.onSurfaceVariant)
                cover.kind == MediaKind.AUDIO -> Icon(
                    AppIcons.MusicNoteOutlined,
                    null,
                    tint = scheme.onPrimaryContainer
                )
                else -> {
                    val thumbRequest = remember(context, cover.thumbUri, cover.dateModified) {
                        ImageRequest.Builder(context)
                            .data(cover.thumbUri)
                            .size(192)
                            .precision(Precision.INEXACT)
                            .allowRgb565(true)
                            .crossfade(false)
                            .build()
                    }
                    AsyncImage(
                        model = thumbRequest,
                        contentDescription = null,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.fillMaxSize()
                    )
                }
            }
        }
        Column(Modifier.weight(1f).padding(start = 14.dp, end = 8.dp)) {
            Text(
                folder.name,
                style = MaterialTheme.typography.titleSmall,
                color = scheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                folder.path.ifBlank { folder.name },
                style = MaterialTheme.typography.labelSmall,
                color = scheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(top = 2.dp)
            )
        }
        Box(
            Modifier
                .clip(CircleShape)
                .background(scheme.onSurface.copy(alpha = if (spec.dark) 0.09f else 0.06f))
                .padding(horizontal = 9.dp, vertical = 3.dp)
        ) {
            Text(
                "${folder.count}",
                style = MaterialTheme.typography.labelMedium.tabular(),
                fontWeight = FontWeight.Medium,
                color = scheme.onSurfaceVariant
            )
        }
        if (!selectionActive) {
            Spacer(Modifier.width(4.dp))
            Icon(
                AppIcons.ChevronRight,
                contentDescription = null,
                tint = scheme.onSurfaceVariant.copy(alpha = 0.55f),
                modifier = Modifier.size(18.dp)
            )
        }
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
    onBookmark: ((List<MediaItem>) -> Unit)? = null,
    onHide: ((List<MediaItem>) -> Unit)? = null,
    gridState: androidx.compose.foundation.lazy.grid.LazyGridState =
        androidx.compose.foundation.lazy.grid.rememberLazyGridState()
) {
    val flow = com.agallary.ui.rememberPagingFlow(bucketId) { vm.folderFlow(bucketId) }
    val items = flow.collectAsLazyPagingItems()
    val list = items.itemSnapshotList.items
    val prefs by vm.prefs.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    val config = LocalConfiguration.current
    val isLandscape = GridColumnPolicy.isLandscape(config.orientation, config.screenWidthDp, config.screenHeightDp)
    val pinch = rememberPinchColumnZoom(
        columns = prefs.columnsForFolder(bucketId, isLandscape),
        minColumns = GridColumnPolicy.detailMin(isLandscape),
        maxColumns = GridColumnPolicy.detailMax(isLandscape),
        onColumnsCommit = { cols ->
            if (isLandscape) vm.setLandscapeFolderGridColumns(bucketId, cols)
            else vm.setFolderGridColumns(bucketId, cols)
        }
    )
    androidx.activity.compose.BackHandler(enabled = selection.active) { selection.clear() }

    GlassScaffold(
        topBar = {
            AnimatedContent(
                targetState = selection.active,
                transitionSpec = { Motion.titleSwap(up = targetState) using null },
                label = "folderTopBar"
            ) { selecting ->
                if (selecting) {
                    TopAppBar(
                        colors = glassBarColors(MaterialTheme.colorScheme.surface),
                        navigationIcon = { TextButton(onClick = { selection.clear() }) { Text(stringResource(R.string.action_cancel)) } },
                        title = {
                            AnimatedContent(
                                targetState = selection.count,
                                transitionSpec = { Motion.titleSwap(up = targetState > initialState) using null },
                                label = "folderSelCount"
                            ) { n -> Text(stringResource(R.string.selected_count, n), style = MaterialTheme.typography.titleLarge.tabular()) }
                        },
                        actions = {
                            RangeSelectButton(selection)
                            TextButton(onClick = {
                                scope.launch {
                                    val all = vm.folderAll(bucketId).ifEmpty { list }
                                    if (all.isNotEmpty()) selection.selectAll(all)
                                    AppLog.i("[Select] 全选文件夹 bucket=$bucketId ${all.size} 项")
                                }
                            }) { Text(stringResource(R.string.action_select_all)) }
                        }
                    )
                } else {
                    TopAppBar(
                        colors = glassBarColors(),
                        navigationIcon = {
                            TactileIconButton(onClick = onBack) { Icon(AppIcons.ArrowBack, stringResource(R.string.cd_back)) }
                        },
                        title = {
                            Text(
                                title,
                                style = MaterialTheme.typography.titleLarge,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    )
                }
            }
        },
        bottomBar = {
            SelectionBottomBar(selection.active) {
                val shareLbl = stringResource(R.string.action_share)
                val addLbl = stringResource(R.string.action_add_to_library)
                val bmLbl = stringResource(R.string.action_bookmark)
                val hideLbl = stringResource(R.string.action_hide)
                val delLbl = stringResource(R.string.action_delete)
                GlassActionBar(
                    buildList {
                        add(BarAction(shareLbl, Icons.Default.Share) { onShare(selection.items) })
                        add(BarAction(addLbl, AppIcons.PhotoAlbumOutlined) { onAddToAlbum(selection.items) })
                        if (onBookmark != null) {
                            add(BarAction(bmLbl, AppIcons.Bookmark) {
                                onBookmark(selection.items)
                                selection.clear()
                            })
                        }
                        if (onHide != null) {
                            add(BarAction(hideLbl, AppIcons.VisibilityOff) { onHide(selection.items) })
                        }
                        add(BarAction(delLbl, Icons.Outlined.Delete, destructive = true) { onDelete(selection.items) })
                    }.toImmutableList()
                )
            }
        }
    ) { padding ->
        MediaGrid(
            items = items,
            gridState = gridState,
            contentPadding = padding.plus(horizontal = 2.dp, top = 2.dp, bottom = 8.dp),
            columns = pinch.displayColumns,
            groupByMonth = GridColumnPolicy.shouldGroupByMonth(pinch.displayColumns, isLandscape),
            modifier = pinch.gestureModifier,
            pinchModifier = pinch.visualModifier,
            selection = selection,
            onOpen = { onOpen(list, it) },
            onSelectClick = { idx, item ->
                if (selection.rangeMode) {
                    val anchorPosHint = selection.rangeAnchorPosition
                    val anchorKey = selection.rangeAnchorKey
                    scope.launch {
                        val startPos = anchorPosHint
                            ?: anchorKey?.let { vm.folderPositionOfKey(bucketId, it) }
                        if (startPos != null) {
                            val range = vm.folderRange(bucketId, startPos, idx)
                            if (range.isNotEmpty()) {
                                selection.selectRange(range, endItem = item, endPosition = idx)
                                AppLog.i("[Select] 文件夹范围多选 bucket=$bucketId [$startPos..$idx] 命中=${range.size}")
                                return@launch
                            }
                        }
                        selection.handleListClick(list, idx, item, scene = "folder")
                    }
                } else {
                    selection.toggle(item, position = idx)
                }
            },
            emptyContent = { EmptyState(title = stringResource(R.string.empty_folder_detail_title), icon = AppIcons.FolderOutlined) }
        )
    }
}
