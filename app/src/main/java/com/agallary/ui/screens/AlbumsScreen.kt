package com.agallary.ui.screens

import android.net.Uri
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items as lazyRowItems
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.LayoutDirection
import android.widget.Toast
import com.agallary.R
import com.agallary.data.AlbumNestingGraph
import com.agallary.data.NestedLibraryType
import com.agallary.data.ResolvedNestedLibrary
import com.agallary.ui.LibraryEntryKey
import com.agallary.ui.LibrarySelectionController
import com.agallary.ui.components.FastScroller
import com.agallary.ui.components.FastScrollerMath
import com.agallary.ui.components.NestedLibraryPickerSheet
import com.agallary.ui.components.ScrubChip
import com.agallary.ui.components.rememberPinchColumnZoom
import com.agallary.ui.icons.AppIcons
import com.agallary.util.Fmt
import kotlin.math.roundToInt
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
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
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.paging.compose.collectAsLazyPagingItems
import coil3.compose.AsyncImage
import coil3.request.ImageRequest
import coil3.request.allowRgb565
import coil3.request.crossfade
import coil3.size.Precision
import com.agallary.util.DevicePerfTier
import com.agallary.data.Album
import com.agallary.data.FolderEntry
import com.agallary.data.GridColumnPolicy
import com.agallary.data.MediaItem
import com.agallary.data.MediaKind
import com.agallary.data.thumbUri
import com.agallary.util.AppLog
import com.agallary.util.GridThumbTierPolicy
import com.agallary.util.ThumbnailFetcher
import com.agallary.ui.GalleryViewModel
import com.agallary.ui.SelectionController
import com.agallary.ui.components.BarAction
import com.agallary.ui.components.ConfirmDialog
import com.agallary.ui.components.EmptyState
import com.agallary.ui.components.GlassActionBar
import com.agallary.ui.components.GlassDropdownMenu
import com.agallary.ui.components.MediaCell
import com.agallary.ui.components.MediaGrid
import com.agallary.ui.components.RangeSelectButton
import com.agallary.ui.components.SelectionBottomBar
import com.agallary.ui.components.TactileIconButton
import com.agallary.ui.components.TextInputDialog
import com.agallary.ui.theme.GalleryTokens
import com.agallary.ui.theme.GlassScaffold
import com.agallary.ui.theme.LocalGlass
import com.agallary.ui.theme.Motion
import com.agallary.ui.theme.ReportGlassScrolling
import com.agallary.ui.theme.glassBarColors
import com.agallary.ui.theme.glassCard
import com.agallary.ui.theme.immutableListOf
import com.agallary.ui.theme.plus
import com.agallary.ui.theme.pressScale
import com.agallary.ui.theme.tabular
import com.agallary.ui.theme.toImmutableList

/**
 * 媒体库双指缩放策略（2.4.2，纯 JVM 可单测）：
 * 无论「文件夹」处于方格视图还是列表视图，只要未进入媒体库多选模式，始终允许双指缩放调整
 * 「我的组合」与「影集」的卡片列数（2–4 列）；文件夹在方格视图下同步列数，在列表视图下保持整行通栏。
 */
object LibraryPinchPolicy {
    const val MIN_COLUMNS = 2
    const val MAX_COLUMNS = 4
    const val MIN_LANDSCAPE_COLUMNS = 4
    const val MAX_LANDSCAPE_COLUMNS = 8

    fun isPinchEnabled(selectionActive: Boolean, @Suppress("UNUSED_PARAMETER") folderListView: Boolean): Boolean =
        !selectionActive

    fun minColumns(isLandscape: Boolean): Int =
        if (isLandscape) MIN_LANDSCAPE_COLUMNS else MIN_COLUMNS

    fun maxColumns(isLandscape: Boolean): Int =
        if (isLandscape) MAX_LANDSCAPE_COLUMNS else MAX_COLUMNS

    fun clampColumns(columns: Int): Int = columns.coerceIn(MIN_COLUMNS, MAX_COLUMNS)

    fun clampColumns(columns: Int, isLandscape: Boolean): Int =
        columns.coerceIn(minColumns(isLandscape), maxColumns(isLandscape))

    fun folderRowSpan(folderListView: Boolean, gridColumns: Int): Int =
        if (folderListView) clampColumns(gridColumns) else 1

    fun folderRowSpan(folderListView: Boolean, gridColumns: Int, isLandscape: Boolean): Int =
        if (folderListView) clampColumns(gridColumns, isLandscape) else 1
}

/**
 * 媒体库主视图（2.4.2 升级）：
 * 1. 「我的组合」放在最上面（包含「书签」+ 我的组合 + 新建组合），有分析数据时并列展示「影集」；
 * 2. 「文件夹」放在下方，右侧支持网格卡片 vs 列表视图平滑切换；
 * 3. 无论文件夹处于方格还是列表视图，始终支持双指缩放 2–4 列调整「影集」与「我的组合」列数（持久化到 SettingsStore，文件夹列表行不受影响）；
 * 4. 长按任意「我的组合」或「文件夹」进入媒体库多选模式（复选圆圈与时间轴一致）。
 */
@Composable
fun AlbumsScreen(
    vm: GalleryViewModel,
    librarySelection: LibrarySelectionController,
    onOpenFolder: (FolderEntry) -> Unit,
    onOpenAlbum: (Album) -> Unit,
    onOpenBookmarks: () -> Unit,
    onCreateAlbum: () -> Unit,
    onOpenSmartAlbum: (com.agallary.ui.SmartAlbumEntry) -> Unit = {},
    onPinchingChange: (Boolean) -> Unit = {},
    contentPadding: PaddingValues = PaddingValues(16.dp)
) {
    val albums by vm.albums.collectAsStateWithLifecycle()
    val folders by vm.folders.collectAsStateWithLifecycle()
    val smartAlbums by vm.smartAlbums.collectAsStateWithLifecycle()
    val prefs by vm.prefs.collectAsStateWithLifecycle()
    val visibleBookmarks by vm.visibleBookmarks.collectAsStateWithLifecycle()
    val showSmartAlbums = com.agallary.BuildConfig.ENABLE_AI &&
        com.agallary.ai.AiEngine.isAvailable &&
        smartAlbums.isNotEmpty()

    LaunchedEffect(Unit) { vm.ensureFoldersLoaded() }
    LaunchedEffect(albums, folders) { librarySelection.syncWith(albums, folders) }

    var foldersSettled by remember { mutableStateOf(folders.isNotEmpty()) }
    LaunchedEffect(folders.isNotEmpty()) {
        if (folders.isNotEmpty()) {
            foldersSettled = true
        } else if (!foldersSettled) {
            kotlinx.coroutines.delay(180L)
            foldersSettled = true
        }
    }

    val bookmarkCoverUri = remember(visibleBookmarks) {
        visibleBookmarks.firstOrNull { !it.isAudio }?.thumbUri
    }

    val listState = rememberLazyGridState()
    ReportGlassScrolling(listState)
    val context = LocalContext.current
    val density = LocalDensity.current
    val layoutDir = LocalLayoutDirection.current
    val config = LocalConfiguration.current
    val isLandscape = GridColumnPolicy.isLandscape(config.orientation, config.screenWidthDp, config.screenHeightDp)
    val pinch = rememberPinchColumnZoom(
        columns = prefs.effectiveLibraryGridColumns(isLandscape),
        minColumns = LibraryPinchPolicy.minColumns(isLandscape),
        maxColumns = LibraryPinchPolicy.maxColumns(isLandscape),
        enabled = LibraryPinchPolicy.isPinchEnabled(
            selectionActive = librarySelection.active,
            folderListView = prefs.folderViewList
        ),
        onColumnsCommit = { cols ->
            com.agallary.util.AppLog.i("[Library] pinch_columns landscape=$isLandscape -> $cols (folderListView=${prefs.folderViewList})")
            if (isLandscape) vm.setLandscapeLibraryGridColumns(cols) else vm.setLibraryGridColumns(cols)
        },
        onPinchingChange = onPinchingChange
    )
    val gridColumns = pinch.displayColumns
    val compactCards = GridColumnPolicy.isCompactLibraryColumns(gridColumns, isLandscape)
    val gridSpacing = if (compactCards) 10.dp else 14.dp
    var viewportWidthPx by remember { mutableIntStateOf(0) }
    val horizontalPadPx = with(density) {
        (contentPadding.calculateStartPadding(layoutDir) + contentPadding.calculateEndPadding(layoutDir)).toPx().roundToInt()
    }
    val fallbackWidthPx = with(density) { config.screenWidthDp.dp.toPx().roundToInt() }
    val effectiveContainerWidthPx = if (viewportWidthPx > 0) viewportWidthPx else fallbackWidthPx
    val gridSpacingPx = with(density) { gridSpacing.toPx().roundToInt() }
    val libraryCellPx = GridThumbTierPolicy.computeCellWidthPx(
        containerWidthPx = effectiveContainerWidthPx,
        horizontalPaddingPx = horizontalPadPx,
        cellGapPx = gridSpacingPx,
        columns = gridColumns
    )
    val libraryCoverPx = GridThumbTierPolicy.libraryCoverPx(
        containerWidthPx = effectiveContainerWidthPx,
        horizontalPaddingPx = horizontalPadPx,
        gridSpacingPx = gridSpacingPx,
        columns = gridColumns,
        isLowPerf = DevicePerfTier.isLowPerfHaze(context)
    )
    val libraryThumbBucket = ThumbnailFetcher.bucket(libraryCoverPx, libraryCoverPx)
    val libraryPyrTier = GridThumbTierPolicy.pyramidTierForPx(libraryCoverPx)
    LaunchedEffect(gridColumns, libraryThumbBucket, libraryPyrTier, isLandscape) {
        AppLog.i(
            "[Library] layout landscape=$isLandscape cols=$gridColumns compact=$compactCards " +
                "cellPx=$libraryCellPx coverPx=$libraryCoverPx bucket=$libraryThumbBucket pyrTier=$libraryPyrTier"
        )
    }
    val totalGridItems = remember(albums.size, folders.size, smartAlbums.size, showSmartAlbums, prefs.folderViewList, foldersSettled) {
        val base = 1 + 1 + albums.size + 1 + 1 // header1 + bookmarks + albums + new + header2
        val smartItems = if (showSmartAlbums) 1 + smartAlbums.size else 0
        val folderItems = if (folders.isEmpty()) (if (foldersSettled) 1 else 0) else folders.size
        base + smartItems + folderItems
    }
    val canScrollLibrary by remember(listState, totalGridItems) {
        derivedStateOf {
            FastScrollerMath.shouldShowScroller(
                canScrollForward = listState.canScrollForward,
                canScrollBackward = listState.canScrollBackward,
                totalItems = totalGridItems
            )
        }
    }

    Box(Modifier.fillMaxSize().onSizeChanged { viewportWidthPx = it.width }.then(pinch.gestureModifier)) {
        LazyVerticalGrid(
            columns = GridCells.Fixed(gridColumns),
            state = listState,
            contentPadding = contentPadding,
            horizontalArrangement = Arrangement.spacedBy(gridSpacing),
            verticalArrangement = Arrangement.spacedBy(gridSpacing),
            modifier = Modifier.fillMaxSize().then(pinch.visualModifier)
        ) {
            // ---- 第一段：我的组合 ----
            item(span = { GridItemSpan(maxLineSpan) }) {
                SectionHeader(stringResource(R.string.section_custom_libraries), stringResource(R.string.albums_count_short, albums.size + 1))
            }
            item(key = "bookmarks-library") {
                BookmarksLibraryCard(
                    count = visibleBookmarks.size,
                    cover = bookmarkCoverUri,
                    compact = compactCards,
                    targetPx = libraryCoverPx,
                    dimmed = librarySelection.active,
                    onClick = { if (!librarySelection.active) onOpenBookmarks() }
                )
            }
            items(albums, key = { "album-${it.id}" }) { album ->
                val selected = librarySelection.isAlbumSelected(album.id)
                AlbumCard(
                    album = album,
                    compact = compactCards,
                    targetPx = libraryCoverPx,
                    selectionActive = librarySelection.active,
                    selected = selected,
                    onClick = {
                        if (librarySelection.active) {
                            librarySelection.handleEntryClick(albums, folders, LibraryEntryKey.AlbumKey(album.id))
                        } else onOpenAlbum(album)
                    },
                    onLongClick = {
                        if (librarySelection.active) {
                            librarySelection.handleEntryClick(albums, folders, LibraryEntryKey.AlbumKey(album.id))
                        } else librarySelection.enterAlbum(album)
                    }
                )
            }
            item(key = "new-library") {
                NewAlbumTile(
                    compact = compactCards,
                    dimmed = librarySelection.active,
                    onClick = { if (!librarySelection.active) onCreateAlbum() }
                )
            }

            // ---- 影集（2.4.0 端侧 AI 智能场景分类，仅 Full 版且有分析结果时展示） ----
            if (showSmartAlbums) {
                item(key = "sec-smart-albums", span = { GridItemSpan(maxLineSpan) }) {
                    SectionHeader(
                        stringResource(R.string.ai_smart_albums_title),
                        stringResource(R.string.albums_count_short, smartAlbums.size)
                    )
                }
                items(smartAlbums, key = { "smart-${it.tag.id}" }) { entry ->
                    SmartAlbumCard(
                        entry = entry,
                        compact = compactCards,
                        targetPx = libraryCoverPx,
                        dimmed = librarySelection.active,
                        onClick = { if (!librarySelection.active) onOpenSmartAlbum(entry) }
                    )
                }
            }

            // ---- 第二段：文件夹 + 网格/列表滑动切换胶囊 ----
            item(span = { GridItemSpan(maxLineSpan) }) {
                FolderLibraryHeader(
                    count = folders.size,
                    isListView = prefs.folderViewList,
                    onSelectGrid = { vm.setFolderViewList(false) },
                    onSelectList = { vm.setFolderViewList(true) }
                )
            }
            if (folders.isEmpty()) {
                if (foldersSettled) {
                    item(span = { GridItemSpan(maxLineSpan) }) {
                        Text(
                            stringResource(R.string.empty_folder_libraries_inline),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(vertical = 8.dp)
                        )
                    }
                }
            } else if (prefs.folderViewList) {
                items(
                    items = folders,
                    key = { "folder-list-${it.bucketId}" },
                    span = { GridItemSpan(maxLineSpan) }
                ) { folder ->
                    val selected = librarySelection.isFolderSelected(folder.bucketId)
                    FolderRow(
                        folder = folder,
                        selectionActive = librarySelection.active,
                        selected = selected,
                        onLongClick = {
                            if (librarySelection.active) {
                                librarySelection.handleEntryClick(albums, folders, LibraryEntryKey.FolderKey(folder.bucketId))
                            } else librarySelection.enterFolder(folder)
                        },
                        onClick = {
                            if (librarySelection.active) {
                                librarySelection.handleEntryClick(albums, folders, LibraryEntryKey.FolderKey(folder.bucketId))
                            } else onOpenFolder(folder)
                        }
                    )
                }
            } else {
                items(folders, key = { "folder-grid-${it.bucketId}" }) { folder ->
                    val selected = librarySelection.isFolderSelected(folder.bucketId)
                    FolderAlbumCard(
                        folder = folder,
                        compact = compactCards,
                        targetPx = libraryCoverPx,
                        selectionActive = librarySelection.active,
                        selected = selected,
                        onClick = {
                            if (librarySelection.active) {
                                librarySelection.handleEntryClick(albums, folders, LibraryEntryKey.FolderKey(folder.bucketId))
                            } else onOpenFolder(folder)
                        },
                        onLongClick = {
                            if (librarySelection.active) {
                                librarySelection.handleEntryClick(albums, folders, LibraryEntryKey.FolderKey(folder.bucketId))
                            } else librarySelection.enterFolder(folder)
                        }
                    )
                }
            }
        }

        if (canScrollLibrary) {
            FastScroller(
                rowCount = totalGridItems,
                yearMarks = immutableListOf(),
                labelAt = { "" },
                gridState = listState,
                modifier = Modifier
                    .align(Alignment.CenterEnd)
                    .fillMaxHeight()
                    .padding(
                        top = contentPadding.calculateTopPadding() + 12.dp,
                        bottom = contentPadding.calculateBottomPadding() + 12.dp
                    )
                    .width(24.dp)
            )
        }
    }
}

@Composable
private fun SectionHeader(title: String, trailing: String) {
    Row(
        Modifier.fillMaxWidth().padding(top = 8.dp, bottom = 2.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(title, style = MaterialTheme.typography.titleMedium)
        Spacer(Modifier.width(8.dp))
        Text(
            trailing,
            style = MaterialTheme.typography.labelMedium.tabular(),
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

/** 文件夹媒体库标题栏：左侧名称+数量，右侧流光滑动胶囊切换（网格视图 vs 列表视图，需求 #14） */
@Composable
private fun FolderLibraryHeader(
    count: Int,
    isListView: Boolean,
    onSelectGrid: () -> Unit,
    onSelectList: () -> Unit
) {
    val scheme = MaterialTheme.colorScheme
    val spec = LocalGlass.current
    val thumbOffset by animateDpAsState(
        targetValue = if (isListView) 36.dp else 0.dp,
        animationSpec = if (spec.reduceMotion) Motion.standard(Motion.REDUCE) else Motion.gentleSpring(),
        label = "folderViewToggle"
    )
    val isRtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    val cdGridView = stringResource(R.string.cd_grid_view)
    val cdListView = stringResource(R.string.cd_list_view)
    Row(
        Modifier.fillMaxWidth().padding(top = 12.dp, bottom = 2.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Row(Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically) {
            Text(stringResource(R.string.section_folder_libraries), style = MaterialTheme.typography.titleMedium)
            Spacer(Modifier.width(8.dp))
            Text(
                stringResource(R.string.albums_count_short, count),
                style = MaterialTheme.typography.labelMedium.tabular(),
                color = scheme.onSurfaceVariant
            )
        }
        Box(
            Modifier
                .glassCard(CircleShape)
                .padding(3.dp)
        ) {
            // 滑动激活胶囊指示器（在 graphicsLayer 平移，零布局重排，支持 RTL）
            Box(
                Modifier
                    .graphicsLayer {
                        val px = thumbOffset.toPx()
                        translationX = if (isRtl) -px else px
                    }
                    .size(width = 36.dp, height = 30.dp)
                    .clip(CircleShape)
                    .background(scheme.primaryContainer.copy(alpha = if (spec.dark) 0.85f else 0.90f))
            )
            Row(verticalAlignment = Alignment.CenterVertically) {
                val gridTint by animateColorAsState(
                    if (!isListView) scheme.onPrimaryContainer else scheme.onSurfaceVariant,
                    Motion.standard(Motion.MICRO),
                    label = "gridIconTint"
                )
                val listTint by animateColorAsState(
                    if (isListView) scheme.onPrimaryContainer else scheme.onSurfaceVariant,
                    Motion.standard(Motion.MICRO),
                    label = "listIconTint"
                )
                val gridSource = remember { MutableInteractionSource() }
                val listSource = remember { MutableInteractionSource() }
                Box(
                    Modifier
                        .size(width = 36.dp, height = 30.dp)
                        .clip(CircleShape)
                        .pressScale(gridSource, 0.90f, enabled = !spec.reduceMotion)
                        .clickable(
                            interactionSource = gridSource,
                            indication = null,
                            role = Role.Button,
                            onClick = onSelectGrid
                        )
                        .semantics { contentDescription = cdGridView },
                    contentAlignment = Alignment.Center
                ) {
                    Icon(AppIcons.GridView, contentDescription = null, tint = gridTint, modifier = Modifier.size(18.dp))
                }
                Box(
                    Modifier
                        .size(width = 36.dp, height = 30.dp)
                        .clip(CircleShape)
                        .pressScale(listSource, 0.90f, enabled = !spec.reduceMotion)
                        .clickable(
                            interactionSource = listSource,
                            indication = null,
                            role = Role.Button,
                            onClick = onSelectList
                        )
                        .semantics { contentDescription = cdListView },
                    contentAlignment = Alignment.Center
                ) {
                    Icon(AppIcons.ViewList, contentDescription = null, tint = listTint, modifier = Modifier.size(18.dp))
                }
            }
        }
    }
}

/** 书签卡片（需求 #4） */
@Composable
private fun BookmarksLibraryCard(
    count: Int,
    cover: Uri?,
    compact: Boolean = false,
    targetPx: Int = 0,
    dimmed: Boolean = false,
    onClick: () -> Unit
) {
    val source = remember { MutableInteractionSource() }
    CoverCard(
        name = stringResource(R.string.bookmarks_title),
        count = count,
        cover = cover,
        placeholder = AppIcons.Bookmark,
        accentTint = true,
        compact = compact,
        targetPx = targetPx,
        dimmed = dimmed,
        source = source,
        clickModifier = Modifier.clickable(enabled = !dimmed, interactionSource = source, indication = ripple(), onClick = onClick)
    )
}

/** 文件夹卡片：封面 + 底部轻遮罩 + 数量胶囊 + 名称，支持多选复选圆圈 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun FolderAlbumCard(
    folder: FolderEntry,
    compact: Boolean = false,
    targetPx: Int = 0,
    selectionActive: Boolean = false,
    selected: Boolean = false,
    onClick: () -> Unit,
    onLongClick: () -> Unit
) {
    val source = remember { MutableInteractionSource() }
    val isAudioCover = folder.cover?.kind == MediaKind.AUDIO
    CoverCard(
        name = folder.name,
        count = folder.count,
        cover = if (isAudioCover) null else folder.cover?.thumbUri,
        placeholder = if (isAudioCover) AppIcons.MusicNoteRounded else AppIcons.Folder,
        accentTint = isAudioCover,
        compact = compact,
        targetPx = targetPx,
        selectionActive = selectionActive,
        selected = selected,
        source = source,
        clickModifier = Modifier.combinedClickable(
            interactionSource = source,
            indication = ripple(),
            onClick = onClick,
            onLongClick = onLongClick
        )
    )
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun AlbumCard(
    album: Album,
    compact: Boolean = false,
    targetPx: Int = 0,
    selectionActive: Boolean = false,
    selected: Boolean = false,
    onClick: () -> Unit,
    onLongClick: () -> Unit
) {
    val source = remember { MutableInteractionSource() }
    val isAudioCover = album.coverIsAudio || isLikelyAudioUri(album.coverUri)
    CoverCard(
        name = album.name,
        count = album.count,
        cover = if (isAudioCover) null else album.coverUri?.let { runCatching { Uri.parse(it) }.getOrNull() },
        placeholder = if (isAudioCover) AppIcons.MusicNoteRounded else AppIcons.PhotoAlbumOutlined,
        accentTint = isAudioCover,
        compact = compact,
        targetPx = targetPx,
        nestedCount = album.nestedCount,
        selectionActive = selectionActive,
        selected = selected,
        source = source,
        clickModifier = Modifier.combinedClickable(
            interactionSource = source,
            indication = ripple(),
            onClick = onClick,
            onLongClick = onLongClick
        )
    )
}

private fun isLikelyAudioUri(uri: String?): Boolean {
    if (uri.isNullOrBlank()) return false
    val lower = uri.lowercase()
    return lower.contains("/audio/") ||
        lower.endsWith(".mp3") || lower.endsWith(".wav") || lower.endsWith(".flac") ||
        lower.endsWith(".ogg") || lower.endsWith(".oga") || lower.endsWith(".opus") ||
        lower.endsWith(".m4a") || lower.endsWith(".aac") || lower.endsWith(".amr") ||
        lower.endsWith(".wma") || lower.endsWith(".ape")
}

private val CountPillBg = Color(0x880B0F14)
private val CountPillBorder = Color.White.copy(alpha = 0.24f)

@Composable
private fun CoverCard(
    name: String,
    count: Int,
    cover: Uri?,
    placeholder: ImageVector,
    source: MutableInteractionSource,
    clickModifier: Modifier,
    accentTint: Boolean = false,
    compact: Boolean = false,
    targetPx: Int = 0,
    nestedCount: Int = 0,
    selectionActive: Boolean = false,
    selected: Boolean = false,
    dimmed: Boolean = false
) {
    val context = LocalContext.current
    val spec = LocalGlass.current
    val scheme = MaterialTheme.colorScheme
    var loadFailed by remember(cover) { mutableStateOf(false) }
    val showPlaceholder = cover == null || loadFailed
    val shape = if (compact) GalleryTokens.ControlShape else GalleryTokens.MenuShape
    val radiusDp = if (compact) GalleryTokens.Radius.Control else GalleryTokens.Radius.Menu
    val borderColor = if (selectionActive && selected) scheme.primary else if (spec.isGlass) spec.hairline else spec.solidBorder
    val coverPx = remember(context, compact, targetPx) {
        val lowPerfCap = if (DevicePerfTier.isLowPerfHaze(context)) 384 else 512
        when {
            targetPx > 0 -> targetPx.coerceIn(128, lowPerfCap)
            compact -> 288
            DevicePerfTier.isLowPerfHaze(context) -> 384
            else -> 512
        }
    }
    val selInsetScale by animateFloatAsState(
        targetValue = if (selectionActive && selected) 0.94f else 1f,
        animationSpec = if (spec.reduceMotion) Motion.standard(Motion.REDUCE) else Motion.tactileSpring(),
        label = "cardSelScale"
    )
    val checkProgress by animateFloatAsState(
        targetValue = if (selected) 1f else 0f,
        animationSpec = if (spec.reduceMotion) Motion.standard(Motion.SHORT) else Motion.pop(),
        label = "cardSelMark"
    )
    val placeholderBg = if (showPlaceholder) {
        remember(scheme, accentTint) {
            if (accentTint) {
                Brush.linearGradient(
                    listOf(
                        scheme.primaryContainer.copy(alpha = 0.72f),
                        scheme.surfaceVariant.copy(alpha = 0.90f)
                    )
                )
            } else {
                Brush.linearGradient(
                    listOf(
                        scheme.surfaceContainerHigh,
                        scheme.surfaceVariant
                    )
                )
            }
        }
    } else null
    Column(
        Modifier
            .pressScale(source, 0.96f, enabled = !spec.reduceMotion && !dimmed)
            .graphicsLayer {
                if (dimmed) alpha = 0.45f
            }
    ) {
        Box(
            Modifier
                .fillMaxWidth()
                .aspectRatio(1f)
                .graphicsLayer {
                    if (selInsetScale != 1f) {
                        scaleX = selInsetScale
                        scaleY = selInsetScale
                    }
                }
                .clip(shape)
                .then(
                    if (placeholderBg != null) Modifier.background(placeholderBg, shape)
                    else Modifier.background(scheme.surfaceVariant)
                )
                .then(clickModifier)
                // 单次 drawWithCache 合并底部压暗渐变与轮廓发丝边：省去子 Box 节点与重复合成通道
                .drawWithCache {
                    val radiusPx = radiusDp.toPx()
                    val strokePx = ((if (selectionActive && selected) 1.5f else 0.75f) * density).coerceAtLeast(1f)
                    val stroke = Stroke(width = strokePx)
                    val half = strokePx * 0.5f
                    val scrimStart = size.height * 0.60f
                    val scrimBrush = if (!showPlaceholder) {
                        Brush.verticalGradient(
                            0f to Color.Transparent,
                            1f to Color(0x6E070A0E),
                            startY = scrimStart,
                            endY = size.height
                        )
                    } else null
                    onDrawWithContent {
                        drawContent()
                        if (scrimBrush != null) {
                            drawRect(
                                brush = scrimBrush,
                                topLeft = Offset(0f, scrimStart),
                                size = Size(size.width, size.height - scrimStart)
                            )
                        }
                        drawRoundRect(
                            color = borderColor,
                            topLeft = Offset(half, half),
                            size = Size(size.width - strokePx, size.height - strokePx),
                            cornerRadius = CornerRadius(radiusPx),
                            style = stroke
                        )
                    }
                }
        ) {
            if (!showPlaceholder) {
                val coverRequest = remember(context, cover, coverPx) {
                    ImageRequest.Builder(context)
                        .data(cover)
                        .size(coverPx)
                        .precision(Precision.INEXACT)
                        .allowRgb565(true)
                        .crossfade(false)
                        .build()
                }
                AsyncImage(
                    model = coverRequest,
                    contentDescription = name,
                    contentScale = ContentScale.Crop,
                    onError = { loadFailed = true },
                    modifier = Modifier.fillMaxSize()
                )
            } else {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Box(
                        Modifier
                            .size(if (compact) 44.dp else 60.dp)
                            .clip(CircleShape)
                            .background(
                                if (accentTint) scheme.primary.copy(alpha = 0.16f)
                                else scheme.onSurface.copy(alpha = 0.06f)
                            ),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            placeholder,
                            null,
                            tint = if (accentTint) scheme.primary else scheme.onSurfaceVariant,
                            modifier = Modifier.size(if (compact) 22.dp else 30.dp)
                        )
                    }
                }
            }
            if (nestedCount > 0 && !selectionActive) {
                Row(
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .padding(if (compact) 6.dp else 8.dp)
                        .clip(CircleShape)
                        .background(CountPillBg)
                        .border(0.65.dp, CountPillBorder, CircleShape)
                        .padding(horizontal = if (compact) 6.dp else 7.dp, vertical = 2.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        AppIcons.Collections,
                        contentDescription = null,
                        tint = Color.White,
                        modifier = Modifier.size(if (compact) 10.dp else 12.dp)
                    )
                    Spacer(Modifier.width(3.dp))
                    Text(
                        "$nestedCount",
                        style = MaterialTheme.typography.labelSmall.tabular(),
                        color = Color.White,
                        fontSize = if (compact) 9.sp else 10.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                }
            }
            Text(
                "$count",
                style = MaterialTheme.typography.labelSmall.tabular(),
                color = Color.White,
                fontSize = if (compact) 10.sp else 11.sp,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .padding(if (compact) 6.dp else 10.dp)
                    .drawWithCache {
                        val r = size.height * 0.5f
                        val sw = (0.65f * density).coerceAtLeast(1f)
                        val st = Stroke(width = sw)
                        val half = sw * 0.5f
                        onDrawBehind {
                            drawRoundRect(CountPillBg, cornerRadius = CornerRadius(r))
                            drawRoundRect(
                                CountPillBorder,
                                topLeft = Offset(half, half),
                                size = Size(size.width - sw, size.height - sw),
                                cornerRadius = CornerRadius(r),
                                style = st
                            )
                        }
                    }
                    .padding(horizontal = if (compact) 7.dp else 9.dp, vertical = if (compact) 2.5.dp else 3.5.dp)
            )

            // 与时间轴 MediaCell 完全一致的多选遮罩 + 左上角复选圆圈
            if (selectionActive) {
                Box(
                    Modifier
                        .fillMaxSize()
                        .graphicsLayer { alpha = checkProgress.coerceIn(0f, 1f) }
                        .background(scheme.primary.copy(alpha = 0.28f))
                )
                Box(
                    modifier = Modifier
                        .align(Alignment.TopStart)
                        .padding(if (compact) 6.dp else 8.dp)
                        .size(if (compact) 20.dp else 22.dp)
                        .clip(CircleShape)
                        .background(Color.Black.copy(alpha = 0.30f))
                        .border(1.5.dp, Color.White.copy(alpha = 0.9f), CircleShape),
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
                        Icon(
                            Icons.Default.Check,
                            null,
                            tint = scheme.onPrimary,
                            modifier = Modifier.size(if (compact) 13.dp else 15.dp)
                        )
                    }
                }
            }
        }
        Text(
            name,
            style = if (compact) MaterialTheme.typography.labelLarge else MaterialTheme.typography.titleSmall,
            color = scheme.onSurface,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(top = if (compact) 6.dp else 8.dp, start = 2.dp, end = 2.dp)
        )
    }
}

/** 新建组合：光学毛玻璃 + 柔和虚线描边 + 圆形青玉加号徽章 */
@Composable
private fun NewAlbumTile(
    compact: Boolean = false,
    dimmed: Boolean = false,
    onClick: () -> Unit
) {
    val source = remember { MutableInteractionSource() }
    val scheme = MaterialTheme.colorScheme
    val primary = scheme.primary
    val reduce = LocalGlass.current.reduceMotion
    val shape = if (compact) GalleryTokens.ControlShape else GalleryTokens.MenuShape
    val radiusDp = if (compact) GalleryTokens.Radius.Control else GalleryTokens.Radius.Menu
    Column(
        Modifier
            .pressScale(source, 0.96f, enabled = !reduce && !dimmed)
            .graphicsLayer { if (dimmed) alpha = 0.45f }
    ) {
        Column(
            Modifier
                .fillMaxWidth()
                .aspectRatio(1f)
                .glassCard(shape)
                .drawWithCache {
                    val stroke = Stroke(
                        width = 1.25.dp.toPx(),
                        pathEffect = PathEffect.dashPathEffect(floatArrayOf(6.dp.toPx(), 5.dp.toPx()))
                    )
                    val r = radiusDp.toPx()
                    onDrawWithContent {
                        drawContent()
                        val inset = stroke.width / 2f
                        drawRoundRect(
                            color = primary.copy(alpha = 0.40f),
                            topLeft = Offset(inset, inset),
                            size = Size(size.width - stroke.width, size.height - stroke.width),
                            cornerRadius = CornerRadius(r),
                            style = stroke
                        )
                    }
                }
                .clickable(enabled = !dimmed, interactionSource = source, indication = ripple(), onClick = onClick),
            verticalArrangement = Arrangement.Center,
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Box(
                Modifier
                    .size(if (compact) 36.dp else 48.dp)
                    .clip(CircleShape)
                    .background(scheme.primaryContainer.copy(alpha = 0.65f)),
                contentAlignment = Alignment.Center
            ) {
                Icon(Icons.Default.Add, null, tint = scheme.onPrimaryContainer, modifier = Modifier.size(if (compact) 20.dp else 26.dp))
            }
            Spacer(Modifier.height(if (compact) 6.dp else 10.dp))
            Text(
                stringResource(R.string.dialog_new_library),
                style = if (compact) MaterialTheme.typography.labelMedium else MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.SemiBold,
                color = primary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(horizontal = 6.dp)
            )
        }
    }
}

/** 书签媒体库详情页（需求 #4）：展示所有加入书签的图片/视频/音频 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun BookmarksScreen(
    vm: GalleryViewModel,
    selection: SelectionController,
    onBack: () -> Unit,
    onOpen: (List<MediaItem>, Int) -> Unit,
    onShare: (List<MediaItem>) -> Unit,
    onAddToAlbum: (List<MediaItem>) -> Unit,
    onHide: (List<MediaItem>) -> Unit,
    gridState: LazyGridState = rememberLazyGridState()
) {
    val resolved by vm.visibleBookmarks.collectAsStateWithLifecycle()
    val prefs by vm.prefs.collectAsStateWithLifecycle()
    var confirmClear by remember { mutableStateOf(false) }
    val config = LocalConfiguration.current
    val isLandscape = GridColumnPolicy.isLandscape(config.orientation, config.screenWidthDp, config.screenHeightDp)
    val pinch = rememberPinchColumnZoom(
        columns = prefs.columnsForBookmarks(isLandscape),
        minColumns = GridColumnPolicy.detailMin(isLandscape),
        maxColumns = GridColumnPolicy.detailMax(isLandscape),
        onColumnsCommit = { cols ->
            if (isLandscape) vm.setLandscapeBookmarksGridColumns(cols)
            else vm.setBookmarksGridColumns(cols)
        }
    )
    val columns = pinch.displayColumns
    val compact = GridColumnPolicy.isCompactDetailColumns(columns, isLandscape)
    val cellGap = if (compact) 1.dp else 2.dp
    val density = LocalDensity.current
    val layoutDir = LocalLayoutDirection.current
    var viewportWidthPx by remember { mutableIntStateOf(0) }
    var chipLabel by remember { mutableStateOf("") }
    var chipY by remember { mutableFloatStateOf(0f) }
    var chipTick by remember { mutableIntStateOf(0) }
    LaunchedEffect(chipTick) {
        if (chipLabel.isNotBlank()) {
            kotlinx.coroutines.delay(700)
            chipLabel = ""
        }
    }

    androidx.activity.compose.BackHandler(enabled = selection.active) { selection.clear() }

    GlassScaffold(
        topBar = {
            AnimatedContent(
                targetState = selection.active,
                transitionSpec = { Motion.titleSwap(up = targetState) using null },
                label = "bookmarkTopBar"
            ) { selecting ->
                if (selecting) {
                    TopAppBar(
                        colors = glassBarColors(MaterialTheme.colorScheme.surface),
                        navigationIcon = { TextButton(onClick = { selection.clear() }) { Text(stringResource(R.string.action_cancel)) } },
                        title = {
                            AnimatedContent(
                                targetState = selection.count,
                                transitionSpec = { Motion.titleSwap(up = targetState > initialState) using null },
                                label = "bmSelCount"
                            ) { n -> Text(stringResource(R.string.selected_count, n), style = MaterialTheme.typography.titleLarge.tabular()) }
                        },
                        actions = {
                            RangeSelectButton(selection)
                            if (resolved.isNotEmpty()) {
                                TextButton(onClick = { selection.selectAll(resolved) }) { Text(stringResource(R.string.action_select_all)) }
                            }
                        }
                    )
                } else {
                    TopAppBar(
                        colors = glassBarColors(),
                        navigationIcon = {
                            TactileIconButton(onClick = onBack) { Icon(AppIcons.ArrowBack, stringResource(R.string.cd_back)) }
                        },
                        title = {
                            Column {
                                Text(stringResource(R.string.bookmarks_title), style = MaterialTheme.typography.titleLarge)
                                if (resolved.isNotEmpty()) {
                                    Text(
                                        stringResource(R.string.items_count, resolved.size),
                                        style = MaterialTheme.typography.labelSmall.tabular(),
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                            }
                        },
                        actions = {
                            if (resolved.isNotEmpty()) {
                                TextButton(onClick = { confirmClear = true }) { Text(stringResource(R.string.action_clear)) }
                            }
                        }
                    )
                }
            }
        },
        bottomBar = {
            SelectionBottomBar(selection.active) {
                GlassActionBar(
                    immutableListOf(
                        BarAction(stringResource(R.string.action_remove_bookmark), AppIcons.BookmarkRemove, destructive = true) {
                            vm.removeBookmarks(selection.items.map { it.uri.toString() })
                            selection.clear()
                        },
                        BarAction(stringResource(R.string.action_share), Icons.Default.Share) { onShare(selection.items) },
                        BarAction(stringResource(R.string.action_add_to_library), AppIcons.PhotoAlbumOutlined) { onAddToAlbum(selection.items) },
                        BarAction(stringResource(R.string.action_hide), AppIcons.VisibilityOff) { onHide(selection.items) }
                    )
                )
            }
        }
    ) { padding ->
        if (resolved.isEmpty()) {
            Box(Modifier.fillMaxSize().padding(padding), contentAlignment = Alignment.Center) {
                EmptyState(
                    title = stringResource(R.string.empty_bookmarks_title),
                    subtitle = stringResource(R.string.empty_bookmarks_subtitle),
                    icon = AppIcons.BookmarkBorder
                )
            }
        } else {
            ReportGlassScrolling(gridState)
            val gridPad = padding.plus(horizontal = 2.dp, top = 2.dp, bottom = 8.dp)
            val horizontalPadPx = with(density) {
                (gridPad.calculateStartPadding(layoutDir) + gridPad.calculateEndPadding(layoutDir)).toPx().roundToInt()
            }
            val fallbackWidthPx = with(density) { config.screenWidthDp.dp.toPx().roundToInt() }
            val effectiveContainerWidthPx = if (viewportWidthPx > 0) viewportWidthPx else fallbackWidthPx
            val cellGapPx = with(density) { cellGap.toPx().roundToInt() }
            val cellWidthPx = GridThumbTierPolicy.computeCellWidthPx(
                containerWidthPx = effectiveContainerWidthPx,
                horizontalPaddingPx = horizontalPadPx,
                cellGapPx = cellGapPx,
                columns = columns
            )
            val thumbPx = GridThumbTierPolicy.detailThumbPx(
                cellWidthPx = cellWidthPx,
                columns = columns,
                isLandscape = isLandscape
            )
            val thumbBucket = ThumbnailFetcher.bucket(thumbPx, thumbPx)
            val pyrTier = GridThumbTierPolicy.pyramidTierForPx(thumbPx)
            LaunchedEffect(columns, thumbBucket, pyrTier, isLandscape) {
                AppLog.i(
                    "[Grid] bookmarks layout landscape=$isLandscape cols=$columns compact=$compact " +
                        "cellPx=$cellWidthPx thumbPx=$thumbPx bucket=$thumbBucket pyrTier=$pyrTier"
                )
            }
            val canScrollBm by remember(gridState, resolved.size) {
                derivedStateOf {
                    FastScrollerMath.shouldShowScroller(
                        canScrollForward = gridState.canScrollForward,
                        canScrollBackward = gridState.canScrollBackward,
                        totalItems = resolved.size
                    )
                }
            }
            Box(Modifier.fillMaxSize().onSizeChanged { viewportWidthPx = it.width }.then(pinch.gestureModifier)) {
                LazyVerticalGrid(
                    columns = GridCells.Fixed(columns),
                    state = gridState,
                    horizontalArrangement = Arrangement.spacedBy(cellGap),
                    verticalArrangement = Arrangement.spacedBy(cellGap),
                    contentPadding = gridPad,
                    modifier = Modifier.fillMaxSize().then(pinch.visualModifier)
                ) {
                    itemsIndexed(resolved, key = { _, it -> "bm-${it.uri}" }) { index, item ->
                        MediaCell(
                            item = item,
                            selection = selection,
                            thumbSize = thumbPx,
                            compact = compact,
                            onClick = {
                                if (selection.active) selection.handleListClick(resolved, index, item, scene = "bookmarks")
                                else onOpen(resolved, index)
                            },
                            onLongClick = { selection.enter(item, position = index) }
                        )
                    }
                }
                ScrubChip(chipLabel, chipY, gridPad.calculateTopPadding() + 12.dp, Modifier.align(Alignment.TopEnd))
                if (canScrollBm) {
                    FastScroller(
                        rowCount = resolved.size,
                        yearMarks = immutableListOf(),
                        labelAt = { idx -> resolved.getOrNull(idx)?.let { Fmt.year(it.timelineTime) }.orEmpty() },
                        gridState = gridState,
                        onScrub = { label, y ->
                            chipLabel = label
                            chipY = y
                            chipTick++
                        },
                        modifier = Modifier
                            .align(Alignment.CenterEnd)
                            .fillMaxHeight()
                            .padding(
                                top = gridPad.calculateTopPadding() + 12.dp,
                                bottom = gridPad.calculateBottomPadding() + 12.dp
                            )
                            .width(24.dp)
                    )
                }
            }
        }
    }

    if (confirmClear) {
        ConfirmDialog(
            title = stringResource(R.string.dialog_clear_bookmarks_title),
            text = stringResource(R.string.dialog_clear_bookmarks_text),
            confirmLabel = stringResource(R.string.action_clear),
            destructive = true,
            onConfirm = { vm.clearBookmarks(); confirmClear = false },
            onDismiss = { confirmClear = false }
        )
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
    onOpenAlbum: (Long, String) -> Unit,
    onOpenFolder: (Long, String) -> Unit,
    onShare: (List<MediaItem>) -> Unit,
    onDelete: (List<MediaItem>) -> Unit,
    onAddToAlbum: (List<MediaItem>) -> Unit,
    onRemoveFromAlbum: (List<MediaItem>) -> Unit,
    onSetCover: (MediaItem) -> Unit,
    onBookmark: ((List<MediaItem>) -> Unit)? = null,
    onHide: ((List<MediaItem>) -> Unit)? = null,
    gridState: LazyGridState = rememberLazyGridState()
) {
    val context = LocalContext.current
    val albums by vm.albums.collectAsStateWithLifecycle()
    val folders by vm.folders.collectAsStateWithLifecycle()
    val nestedMap by vm.nestedLibraries.collectAsStateWithLifecycle()
    val albumNestEdges by vm.albumNestEdges.collectAsStateWithLifecycle()
    val prefs by vm.prefs.collectAsStateWithLifecycle()
    val album = albums.firstOrNull { it.id == albumId }
    val nestedLibraries = nestedMap[albumId].orEmpty()
    val flow = com.agallary.ui.rememberPagingFlow(albumId) { vm.albumFlow(albumId) }
    val items = flow.collectAsLazyPagingItems()
    val list = items.itemSnapshotList.items

    LaunchedEffect(Unit) { vm.ensureFoldersLoaded() }

    val config = LocalConfiguration.current
    val isLandscape = GridColumnPolicy.isLandscape(config.orientation, config.screenWidthDp, config.screenHeightDp)
    val pinch = rememberPinchColumnZoom(
        columns = prefs.columnsForAlbum(albumId, isLandscape),
        minColumns = GridColumnPolicy.detailMin(isLandscape),
        maxColumns = GridColumnPolicy.detailMax(isLandscape),
        onColumnsCommit = { cols ->
            if (isLandscape) vm.setLandscapeAlbumGridColumns(albumId, cols)
            else vm.setAlbumGridColumns(albumId, cols)
        }
    )
    androidx.activity.compose.BackHandler(enabled = selection.active) { selection.clear() }

    var menu by remember { mutableStateOf(false) }
    var renaming by remember { mutableStateOf(false) }
    var deleting by remember { mutableStateOf(false) }
    var pickingNested by remember { mutableStateOf(false) }

    GlassScaffold(
        topBar = {
            AnimatedContent(
                targetState = selection.active,
                transitionSpec = { Motion.titleSwap(up = targetState) using null },
                label = "albumTopBar"
            ) { selecting ->
                if (selecting) {
                    TopAppBar(
                        colors = glassBarColors(MaterialTheme.colorScheme.surface),
                        navigationIcon = { TextButton(onClick = { selection.clear() }) { Text(stringResource(R.string.action_cancel)) } },
                        title = {
                            AnimatedContent(
                                targetState = selection.count,
                                transitionSpec = { Motion.titleSwap(up = targetState > initialState) using null },
                                label = "albumSelCount"
                            ) { n -> Text(stringResource(R.string.selected_count, n), style = MaterialTheme.typography.titleLarge.tabular()) }
                        },
                        actions = {
                            RangeSelectButton(selection)
                            if (list.isNotEmpty()) {
                                TextButton(onClick = { selection.selectAll(list) }) { Text(stringResource(R.string.action_select_all)) }
                            }
                        }
                    )
                } else {
                    TopAppBar(
                        colors = glassBarColors(),
                        navigationIcon = {
                            TactileIconButton(onClick = onBack) { Icon(AppIcons.ArrowBack, stringResource(R.string.cd_back)) }
                        },
                        title = {
                            Column {
                                Text(
                                    album?.name ?: title,
                                    style = MaterialTheme.typography.titleLarge,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                album?.let {
                                    Text(
                                        stringResource(R.string.items_count, it.count),
                                        style = MaterialTheme.typography.labelSmall.tabular(),
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                            }
                        },
                        actions = {
                            Box {
                                TactileIconButton(onClick = { menu = true }) { Icon(Icons.Default.MoreVert, stringResource(R.string.cd_more)) }
                                GlassDropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                                    DropdownMenuItem(
                                        leadingIcon = { Icon(Icons.Default.Add, null) },
                                        text = { Text(stringResource(R.string.dialog_add_nested_library), style = MaterialTheme.typography.bodyMedium) },
                                        onClick = { menu = false; pickingNested = true }
                                    )
                                    DropdownMenuItem(
                                        leadingIcon = { Icon(Icons.Outlined.Edit, null) },
                                        text = { Text(stringResource(R.string.action_rename), style = MaterialTheme.typography.bodyMedium) },
                                        onClick = { menu = false; renaming = true }
                                    )
                                    DropdownMenuItem(
                                        leadingIcon = { Icon(Icons.Outlined.Delete, null, tint = MaterialTheme.colorScheme.error) },
                                        text = { Text(stringResource(R.string.menu_delete_library), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error) },
                                        onClick = { menu = false; deleting = true }
                                    )
                                }
                            }
                        }
                    )
                }
            }
        },
        bottomBar = {
            SelectionBottomBar(selection.active) {
                val removeLbl = stringResource(R.string.action_remove)
                val shareLbl = stringResource(R.string.action_share)
                val addLbl = stringResource(R.string.action_add_to_library)
                val bmLbl = stringResource(R.string.action_bookmark)
                val hideLbl = stringResource(R.string.action_hide)
                val coverLbl = stringResource(R.string.action_set_cover)
                GlassActionBar(
                    buildList {
                        add(BarAction(removeLbl, Icons.Outlined.Delete, destructive = true) {
                            onRemoveFromAlbum(selection.items); selection.clear()
                        })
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
                        add(BarAction(coverLbl, Icons.Default.Star) {
                            selection.items.firstOrNull()?.let { onSetCover(it) }
                            selection.clear()
                        })
                    }.toImmutableList()
                )
            }
        }
    ) { padding ->
        val topNestedHeader: (@Composable () -> Unit)? = if (nestedLibraries.isNotEmpty()) {
            {
                NestedLibrariesStrip(
                    nested = nestedLibraries,
                    onOpen = { item ->
                        when (item.ref.targetType) {
                            NestedLibraryType.ALBUM -> onOpenAlbum(item.ref.targetId, item.name)
                            NestedLibraryType.FOLDER -> onOpenFolder(item.ref.targetId, item.name)
                        }
                    },
                    onRemove = { item ->
                        vm.removeNestedLibrary(albumId, item.ref.targetType, item.ref.targetId) {
                            Toast.makeText(context, context.getString(R.string.toast_nested_removed), Toast.LENGTH_SHORT).show()
                        }
                    }
                )
            }
        } else null

        MediaGrid(
            items = items,
            gridState = gridState,
            contentPadding = padding.plus(horizontal = 2.dp, top = 2.dp, bottom = 8.dp),
            columns = pinch.displayColumns,
            modifier = pinch.gestureModifier,
            pinchModifier = pinch.visualModifier,
            topHeaderContent = topNestedHeader,
            selection = selection,
            onOpen = { onOpen(list, it) },
            onSelectClick = { idx, item -> selection.handleListClick(list, idx, item, scene = "album") },
            showHeaders = false,
            emptyContent = {
                EmptyState(
                    title = stringResource(R.string.empty_album_title),
                    subtitle = stringResource(R.string.empty_album_subtitle)
                )
            }
        )
    }

    if (renaming) {
        TextInputDialog(
            title = stringResource(R.string.dialog_rename_library_title),
            label = stringResource(R.string.dialog_name_label),
            initial = album?.name ?: title,
            onConfirm = { vm.renameAlbum(albumId, it) },
            onDismiss = { renaming = false }
        )
    }
    if (deleting) {
        ConfirmDialog(
            title = stringResource(R.string.dialog_delete_library_title),
            text = stringResource(R.string.dialog_delete_library_short_text),
            confirmLabel = stringResource(R.string.action_dissolve),
            destructive = true,
            onConfirm = { vm.deleteAlbum(albumId); onBack() },
            onDismiss = { deleting = false }
        )
    }
    if (pickingNested) {
        val existingAlbumIds = remember(nestedLibraries) {
            nestedLibraries.filter { it.ref.targetType == NestedLibraryType.ALBUM }.map { it.ref.targetId }.toSet()
        }
        val existingFolderIds = remember(nestedLibraries) {
            nestedLibraries.filter { it.ref.targetType == NestedLibraryType.FOLDER }.map { it.ref.targetId }.toSet()
        }
        val eligibleChildAlbums = remember(albums, albumNestEdges, existingAlbumIds, albumId) {
            albums.filter { candidate ->
                candidate.id != albumId &&
                    candidate.id !in existingAlbumIds &&
                    !AlbumNestingGraph.wouldCreateCycle(albumId, candidate.id, albumNestEdges)
            }.toImmutableList()
        }
        val eligibleFolders = remember(folders, existingFolderIds) {
            folders.filter { it.bucketId !in existingFolderIds }.toImmutableList()
        }
        NestedLibraryPickerSheet(
            eligibleAlbums = eligibleChildAlbums,
            folders = eligibleFolders,
            onPickAlbum = { child ->
                vm.nestLibrariesIntoAlbum(albumId, listOf(child), emptyList()) { added, blocked ->
                    val msg = if (blocked > 0 && added == 0) {
                        context.getString(R.string.toast_nested_cycle_blocked)
                    } else {
                        context.getString(R.string.toast_added_to_library, album?.name ?: title)
                    }
                    Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
                }
                pickingNested = false
            },
            onPickFolder = { folder ->
                vm.nestLibrariesIntoAlbum(albumId, emptyList(), listOf(folder)) { _, _ ->
                    Toast.makeText(context, context.getString(R.string.toast_added_to_library, album?.name ?: title), Toast.LENGTH_SHORT).show()
                }
                pickingNested = false
            },
            onDismiss = { pickingNested = false }
        )
    }
}

/** 「我的组合」详情页顶部单行嵌套媒体库横排区：点击进入嵌套组合/文件夹，长按可移出组合 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun NestedLibrariesStrip(
    nested: List<ResolvedNestedLibrary>,
    onOpen: (ResolvedNestedLibrary) -> Unit,
    onRemove: (ResolvedNestedLibrary) -> Unit
) {
    val scheme = MaterialTheme.colorScheme
    Column(
        Modifier
            .fillMaxWidth()
            .padding(top = 6.dp, bottom = 10.dp)
    ) {
        Row(
            Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                stringResource(R.string.section_nested_libraries),
                style = MaterialTheme.typography.titleSmall,
                color = scheme.onSurface
            )
            Spacer(Modifier.width(8.dp))
            Text(
                stringResource(R.string.albums_count_short, nested.size),
                style = MaterialTheme.typography.labelMedium.tabular(),
                color = scheme.onSurfaceVariant
            )
        }
        LazyRow(
            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            modifier = Modifier.fillMaxWidth()
        ) {
            lazyRowItems(
                items = nested,
                key = { "${it.ref.targetType.name}-${it.ref.targetId}" }
            ) { item ->
                var menuOpen by remember { mutableStateOf(false) }
                val source = remember { MutableInteractionSource() }
                val isAlbum = item.ref.targetType == NestedLibraryType.ALBUM
                val isAudioCover = item.coverIsAudio || isLikelyAudioUri(item.coverUri)
                val nestedCardPx = with(LocalDensity.current) { 108.dp.toPx().roundToInt() }
                Box(Modifier.width(108.dp)) {
                    CoverCard(
                        name = item.name,
                        count = item.count,
                        cover = if (isAudioCover) null else item.coverUri?.let { runCatching { Uri.parse(it) }.getOrNull() },
                        placeholder = when {
                            isAudioCover -> AppIcons.MusicNoteRounded
                            isAlbum -> AppIcons.PhotoAlbumOutlined
                            else -> AppIcons.Folder
                        },
                        accentTint = isAudioCover || isAlbum,
                        compact = true,
                        targetPx = nestedCardPx,
                        source = source,
                        clickModifier = Modifier.combinedClickable(
                            interactionSource = source,
                            indication = ripple(),
                            onClick = { onOpen(item) },
                            onLongClick = { menuOpen = true }
                        )
                    )
                    GlassDropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                        DropdownMenuItem(
                            leadingIcon = { Icon(AppIcons.Remove, null, tint = scheme.error) },
                            text = { Text(stringResource(R.string.action_remove_nested), style = MaterialTheme.typography.bodyMedium, color = scheme.error) },
                            onClick = { menuOpen = false; onRemove(item) }
                        )
                    }
                }
            }
        }
    }
}

/** 媒体库「影集」智能场景分类卡片（2.4.0，仅 Full 版有分析结果时呈现） */
@Composable
private fun SmartAlbumCard(
    entry: com.agallary.ui.SmartAlbumEntry,
    compact: Boolean = false,
    targetPx: Int = 0,
    dimmed: Boolean = false,
    onClick: () -> Unit
) {
    val source = remember { MutableInteractionSource() }
    val coverUri = entry.cover?.let { if (it.isAudio) null else it.thumbUri }
    CoverCard(
        name = stringResource(entry.tag.labelRes),
        count = entry.count,
        cover = coverUri,
        placeholder = AppIcons.ImageOutlined,
        accentTint = true,
        compact = compact,
        targetPx = targetPx,
        dimmed = dimmed,
        source = source,
        clickModifier = Modifier.clickable(
            interactionSource = source,
            indication = ripple(),
            enabled = !dimmed,
            onClick = onClick
        )
    )
}

/**
 * 「影集」智能场景相册详情页（2.4.0）：
 * - 独立 3–12 列双指缩放与持久化（[AppPrefs.columnsForSmartAlbum]）；
 * - 完整支持 FastScroller 滚动条、范围多选、分享 / 加入组合 / 书签 / 隐藏 / 删除。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SmartAlbumDetailScreen(
    vm: GalleryViewModel,
    tag: com.agallary.ai.AiTag,
    selection: SelectionController,
    onBack: () -> Unit,
    onOpen: (List<MediaItem>, Int) -> Unit,
    onShare: (List<MediaItem>) -> Unit,
    onDelete: (List<MediaItem>) -> Unit,
    onAddToAlbum: (List<MediaItem>) -> Unit,
    onBookmark: (List<MediaItem>) -> Unit,
    onHide: (List<MediaItem>) -> Unit,
    gridState: LazyGridState = rememberLazyGridState()
) {
    val resolved by remember(tag) { vm.smartAlbumItemsFlow(tag) }.collectAsStateWithLifecycle(emptyList())
    val prefs by vm.prefs.collectAsStateWithLifecycle()
    val config = LocalConfiguration.current
    val isLandscape = GridColumnPolicy.isLandscape(config.orientation, config.screenWidthDp, config.screenHeightDp)
    val pinch = rememberPinchColumnZoom(
        columns = prefs.columnsForSmartAlbum(tag.id, isLandscape),
        minColumns = GridColumnPolicy.detailMin(isLandscape),
        maxColumns = GridColumnPolicy.detailMax(isLandscape),
        enabled = !selection.active,
        onColumnsCommit = { cols ->
            if (isLandscape) vm.setLandscapeSmartAlbumGridColumns(tag.id, cols)
            else vm.setSmartAlbumGridColumns(tag.id, cols)
        }
    )
    val columns = pinch.displayColumns
    val compact = GridColumnPolicy.isCompactDetailColumns(columns, isLandscape)
    val cellGap = if (compact) 1.dp else 2.dp
    val density = LocalDensity.current
    val layoutDir = LocalLayoutDirection.current
    var viewportWidthPx by remember { mutableIntStateOf(0) }
    var chipLabel by remember { mutableStateOf("") }
    var chipY by remember { mutableFloatStateOf(0f) }
    var chipTick by remember { mutableIntStateOf(0) }
    LaunchedEffect(chipTick) {
        if (chipLabel.isNotBlank()) {
            kotlinx.coroutines.delay(700)
            chipLabel = ""
        }
    }

    androidx.activity.compose.BackHandler(enabled = selection.active) { selection.clear() }

    GlassScaffold(
        topBar = {
            AnimatedContent(
                targetState = selection.active,
                transitionSpec = { Motion.titleSwap(up = targetState) using null },
                label = "smartAlbumTopBar"
            ) { selecting ->
                if (selecting) {
                    TopAppBar(
                        colors = glassBarColors(MaterialTheme.colorScheme.surface),
                        navigationIcon = { TextButton(onClick = { selection.clear() }) { Text(stringResource(R.string.action_cancel)) } },
                        title = {
                            AnimatedContent(
                                targetState = selection.count,
                                transitionSpec = { Motion.titleSwap(up = targetState > initialState) using null },
                                label = "smartSelCount"
                            ) { n -> Text(stringResource(R.string.selected_count, n), style = MaterialTheme.typography.titleLarge.tabular()) }
                        },
                        actions = {
                            RangeSelectButton(selection)
                            if (resolved.isNotEmpty()) {
                                TextButton(onClick = { selection.selectAll(resolved) }) { Text(stringResource(R.string.action_select_all)) }
                            }
                        }
                    )
                } else {
                    TopAppBar(
                        colors = glassBarColors(),
                        navigationIcon = {
                            TactileIconButton(onClick = onBack) { Icon(AppIcons.ArrowBack, stringResource(R.string.cd_back)) }
                        },
                        title = {
                            Column {
                                Text(stringResource(tag.labelRes), style = MaterialTheme.typography.titleLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                if (resolved.isNotEmpty()) {
                                    Text(
                                        stringResource(R.string.ai_smart_album_count, resolved.size),
                                        style = MaterialTheme.typography.labelSmall.tabular(),
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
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
                    immutableListOf(
                        BarAction(stringResource(R.string.action_share), Icons.Default.Share) { onShare(selection.items) },
                        BarAction(stringResource(R.string.action_add_to_library), AppIcons.PhotoAlbumOutlined) { onAddToAlbum(selection.items) },
                        BarAction(stringResource(R.string.action_bookmark), AppIcons.Bookmark) {
                            onBookmark(selection.items)
                            selection.clear()
                        },
                        BarAction(stringResource(R.string.action_hide), AppIcons.VisibilityOff) { onHide(selection.items) },
                        BarAction(stringResource(R.string.action_delete), Icons.Outlined.Delete, destructive = true) { onDelete(selection.items) }
                    )
                )
            }
        }
    ) { padding ->
        if (resolved.isEmpty()) {
            Box(Modifier.fillMaxSize().padding(padding), contentAlignment = Alignment.Center) {
                EmptyState(
                    title = stringResource(tag.labelRes),
                    subtitle = stringResource(R.string.ai_smart_album_empty),
                    icon = AppIcons.ImageOutlined
                )
            }
        } else {
            ReportGlassScrolling(gridState)
            val gridPad = padding.plus(horizontal = 2.dp, top = 2.dp, bottom = 8.dp)
            val horizontalPadPx = with(density) {
                (gridPad.calculateStartPadding(layoutDir) + gridPad.calculateEndPadding(layoutDir)).toPx().roundToInt()
            }
            val fallbackWidthPx = with(density) { config.screenWidthDp.dp.toPx().roundToInt() }
            val effectiveContainerWidthPx = if (viewportWidthPx > 0) viewportWidthPx else fallbackWidthPx
            val cellGapPx = with(density) { cellGap.toPx().roundToInt() }
            val cellWidthPx = GridThumbTierPolicy.computeCellWidthPx(
                containerWidthPx = effectiveContainerWidthPx,
                horizontalPaddingPx = horizontalPadPx,
                cellGapPx = cellGapPx,
                columns = columns
            )
            val thumbPx = GridThumbTierPolicy.detailThumbPx(
                cellWidthPx = cellWidthPx,
                columns = columns,
                isLandscape = isLandscape
            )
            val thumbBucket = ThumbnailFetcher.bucket(thumbPx, thumbPx)
            val pyrTier = GridThumbTierPolicy.pyramidTierForPx(thumbPx)
            LaunchedEffect(columns, thumbBucket, pyrTier, isLandscape) {
                AppLog.i(
                    "[Grid] smartAlbum(${tag.id}) layout landscape=$isLandscape cols=$columns compact=$compact " +
                        "cellPx=$cellWidthPx thumbPx=$thumbPx bucket=$thumbBucket pyrTier=$pyrTier"
                )
            }
            val canScroll by remember(gridState, resolved.size) {
                derivedStateOf {
                    FastScrollerMath.shouldShowScroller(
                        canScrollForward = gridState.canScrollForward,
                        canScrollBackward = gridState.canScrollBackward,
                        totalItems = resolved.size
                    )
                }
            }
            Box(Modifier.fillMaxSize().onSizeChanged { viewportWidthPx = it.width }.then(pinch.gestureModifier)) {
                LazyVerticalGrid(
                    columns = GridCells.Fixed(columns),
                    state = gridState,
                    horizontalArrangement = Arrangement.spacedBy(cellGap),
                    verticalArrangement = Arrangement.spacedBy(cellGap),
                    contentPadding = gridPad,
                    modifier = Modifier.fillMaxSize().then(pinch.visualModifier)
                ) {
                    itemsIndexed(resolved, key = { _, it -> "smart-${tag.id}-${it.key}" }) { index, item ->
                        MediaCell(
                            item = item,
                            selection = selection,
                            thumbSize = thumbPx,
                            compact = compact,
                            onClick = {
                                if (selection.active) selection.handleListClick(resolved, index, item, scene = "smart-${tag.id}")
                                else onOpen(resolved, index)
                            },
                            onLongClick = { selection.enter(item, position = index) }
                        )
                    }
                }
                ScrubChip(chipLabel, chipY, gridPad.calculateTopPadding() + 12.dp, Modifier.align(Alignment.TopEnd))
                if (canScroll) {
                    FastScroller(
                        rowCount = resolved.size,
                        yearMarks = immutableListOf(),
                        labelAt = { idx -> resolved.getOrNull(idx)?.let { Fmt.year(it.timelineTime) }.orEmpty() },
                        gridState = gridState,
                        onScrub = { label, y ->
                            chipLabel = label
                            chipY = y
                            chipTick++
                        },
                        modifier = Modifier
                            .align(Alignment.CenterEnd)
                            .fillMaxHeight()
                            .padding(
                                top = gridPad.calculateTopPadding() + 12.dp,
                                bottom = gridPad.calculateBottomPadding() + 12.dp
                            )
                            .width(24.dp)
                    )
                }
            }
        }
    }
}
