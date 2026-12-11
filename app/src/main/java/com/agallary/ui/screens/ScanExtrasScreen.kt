package com.agallary.ui.screens

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.paging.LoadState
import androidx.paging.compose.collectAsLazyPagingItems
import com.agallary.R
import com.agallary.data.FullScanner
import com.agallary.data.MediaItem
import com.agallary.ui.GalleryViewModel
import com.agallary.ui.SelectionController
import com.agallary.ui.components.EmptyState
import com.agallary.ui.components.MediaGrid
import com.agallary.ui.components.TactileIconButton
import com.agallary.ui.icons.AppIcons
import com.agallary.ui.theme.GlassScaffold
import com.agallary.ui.theme.glassBarColors
import com.agallary.ui.theme.plus
import com.agallary.ui.theme.tabular
import com.agallary.util.AppLog

/**
 * 扫描补充：全盘扫描发现、但 MediaStore 里没有的文件。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ScanExtrasScreen(
    vm: GalleryViewModel,
    gridState: androidx.compose.foundation.lazy.grid.LazyGridState =
        androidx.compose.foundation.lazy.grid.rememberLazyGridState(),
    onBack: () -> Unit,
    onOpen: (List<MediaItem>, Int) -> Unit
) {
    val selection = remember { SelectionController() }
    androidx.activity.compose.BackHandler(enabled = selection.active) { selection.clear() }
    val flow = com.agallary.ui.rememberPagingFlow(Unit) { vm.scanExtrasFlow() }
    val items = flow.collectAsLazyPagingItems()
    val list = items.itemSnapshotList.items
    val hasAllFiles = FullScanner.hasAllFilesAccess()

    LaunchedEffect(Unit) {
        AppLog.i("[ScanExtras] 进入扫描补充页 hasAllFilesAccess=$hasAllFiles")
    }
    LaunchedEffect(items.itemCount, items.loadState.refresh) {
        if (items.loadState.refresh is LoadState.NotLoading) {
            AppLog.i("[ScanExtras] 加载结果 count=${items.itemCount} hasAllFilesAccess=$hasAllFiles")
        }
    }

    GlassScaffold(
        topBar = {
            TopAppBar(
                colors = glassBarColors(),
                navigationIcon = {
                    TactileIconButton(onClick = onBack) { Icon(AppIcons.ArrowBack, stringResource(R.string.cd_back)) }
                },
                title = {
                    Column {
                        Text(stringResource(R.string.scan_extras_title), style = MaterialTheme.typography.titleLarge)
                        if (items.itemCount > 0) {
                            Text(
                                stringResource(R.string.scan_extras_count, items.itemCount),
                                style = MaterialTheme.typography.labelSmall.tabular(),
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
            )
        }
    ) { padding ->
        Box(Modifier.fillMaxSize()) {
            MediaGrid(
                items = items,
                gridState = gridState,
                contentPadding = padding.plus(horizontal = 2.dp, top = 2.dp, bottom = 8.dp),
                columns = 3,
                selection = selection,
                onOpen = { onOpen(list, it) },
                emptyContent = {
                    EmptyState(
                        title = stringResource(R.string.empty_scan_extras_title),
                        subtitle = if (hasAllFiles) {
                            stringResource(R.string.empty_scan_extras_none_subtitle)
                        } else {
                            stringResource(R.string.empty_scan_extras_perm_subtitle)
                        }
                    )
                }
            )
        }
    }
}
