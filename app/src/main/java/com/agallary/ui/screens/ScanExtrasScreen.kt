package com.agallary.ui.screens

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.paging.compose.collectAsLazyPagingItems
import com.agallary.data.MediaItem
import com.agallary.ui.GalleryViewModel
import com.agallary.ui.SelectionController
import com.agallary.ui.components.EmptyState
import com.agallary.ui.components.MediaGrid
import com.agallary.ui.theme.GlassScaffold
import com.agallary.ui.theme.glassBarColors
import com.agallary.ui.theme.plus

/**
 * 扫描补充：全盘扫描发现、但 MediaStore 里没有的文件。
 *
 * 单独成页而不是硬塞进时间流：几十万条的库做内存归并会把首屏拖垮，
 * 这里按文件时间倒序展示，点开仍然是 AvifViewer 的查看器。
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

    GlassScaffold(
        topBar = {
            TopAppBar(
                colors = glassBarColors(),
                navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.Default.ArrowBack, "返回") } },
                title = { Text("扫描补充") }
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
                        title = "没有补充项",
                        subtitle = "全盘扫描没有发现 MediaStore 之外的新媒体。"
                    )
                }
            )
        }
    }
}
