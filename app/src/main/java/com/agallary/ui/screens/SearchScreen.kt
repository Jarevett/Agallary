package com.agallary.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.DatePicker
import androidx.compose.material3.DatePickerDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.rememberDatePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.paging.compose.collectAsLazyPagingItems
import com.agallary.data.MediaItem
import com.agallary.data.MediaKind
import com.agallary.data.SearchFilter
import com.agallary.ui.GalleryViewModel
import com.agallary.ui.SelectionController
import com.agallary.ui.components.EmptyState
import com.agallary.ui.components.MediaGrid
import com.agallary.util.Fmt
import kotlinx.coroutines.delay

/**
 * 搜索：文件名 + 日期范围 + 类型。
 *
 * 输入做 320ms 防抖：每敲一个字就查一次 MediaStore，在万级库上会明显卡顿。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SearchScreen(
    vm: GalleryViewModel,
    gridState: androidx.compose.foundation.lazy.grid.LazyGridState =
        androidx.compose.foundation.lazy.grid.rememberLazyGridState(),
    selection: SelectionController,
    onBack: () -> Unit,
    onOpen: (List<MediaItem>, Int) -> Unit,
    onShare: (List<MediaItem>) -> Unit,
    onDelete: (List<MediaItem>) -> Unit,
    onAddToAlbum: (List<MediaItem>) -> Unit
) {
    var query by rememberSaveable { mutableStateOf("") }
    var fromDate by rememberSaveable { mutableStateOf<Long?>(null) }
    var toDate by rememberSaveable { mutableStateOf<Long?>(null) }
    var kind by rememberSaveable { mutableStateOf<MediaKind?>(null) }
    var active by remember { mutableStateOf(SearchFilter()) }
    var pickingStart by remember { mutableStateOf(false) }
    var pickingEnd by remember { mutableStateOf(false) }

    LaunchedEffect(query, fromDate, toDate, kind) {
        delay(320)
        active = SearchFilter(query = query, fromDate = fromDate, toDate = toDate, kind = kind)
    }

    val flow = remember(active) { vm.searchFlow(active) }
    val items = flow.collectAsLazyPagingItems()
    val list = items.itemSnapshotList.items

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        topBar = {
            if (selection.active) {
                TopAppBar(
                    colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.surface),
                    navigationIcon = { TextButton(onClick = { selection.clear() }) { Text("取消") } },
                    title = { Text("已选择 ${selection.count} 项") }
                )
            } else {
                TopAppBar(
                    colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.background),
                    navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.Default.ArrowBack, "返回") } },
                    title = { Text("搜索") }
                )
            }
        },
        bottomBar = {
            if (selection.active) {
                com.agallary.ui.components.SelectionBar(
                    onShare = { onShare(selection.items) },
                    onAlbum = { onAddToAlbum(selection.items) },
                    onDelete = { onDelete(selection.items) }
                )
            }
        }
    ) { padding ->
        Column(Modifier.padding(padding).fillMaxSize()) {
            OutlinedTextField(
                value = query,
                onValueChange = { query = it },
                placeholder = { Text("文件名关键字") },
                leadingIcon = { Icon(Icons.Default.Search, null) },
                trailingIcon = {
                    if (query.isNotEmpty()) {
                        IconButton(onClick = { query = "" }) { Icon(Icons.Default.Close, "清空") }
                    }
                },
                singleLine = true,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 4.dp)
            )

            LazyRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp),
                contentPadding = androidx.compose.foundation.layout.PaddingValues(vertical = 4.dp)
            ) {
                item {
                    FilterChip(
                        selected = fromDate != null || toDate != null,
                        onClick = { pickingStart = true },
                        label = {
                            Text(
                                if (fromDate == null && toDate == null) "日期范围"
                                else "${fromDate?.let { Fmt.full(it).take(10) } ?: "不限"} ~ ${toDate?.let { Fmt.full(it).take(10) } ?: "不限"}"
                            )
                        }
                    )
                }
                item {
                    FilterChip(
                        selected = kind == MediaKind.IMAGE,
                        onClick = { kind = if (kind == MediaKind.IMAGE) null else MediaKind.IMAGE },
                        label = { Text("图片") }
                    )
                }
                item {
                    FilterChip(
                        selected = kind == MediaKind.VIDEO,
                        onClick = { kind = if (kind == MediaKind.VIDEO) null else MediaKind.VIDEO },
                        label = { Text("视频") }
                    )
                }
                item {
                    FilterChip(
                        selected = kind == MediaKind.AUDIO,
                        onClick = { kind = if (kind == MediaKind.AUDIO) null else MediaKind.AUDIO },
                        label = { Text("音频") }
                    )
                }
                item {
                    FilterChip(
                        selected = false,
                        onClick = {
                            query = ""
                            fromDate = null
                            toDate = null
                            kind = null
                        },
                        label = { Text("重置") }
                    )
                }
            }

            Box(Modifier.fillMaxSize()) {
                if (active.isEmpty) {
                    EmptyState(title = "输入关键字或选择筛选条件", subtitle = "支持文件名、日期范围、媒体类型。")
                } else {
                    MediaGrid(
                        items = items,
                        gridState = gridState,
                        columns = 3,
                        selection = selection,
                        onOpen = { onOpen(list, it) },
                        showHeaders = false,
                        emptyContent = {
                            if (items.loadState.refresh !is androidx.paging.LoadState.Loading) {
                                EmptyState(title = "没有找到匹配的媒体", subtitle = "试试更短的关键字，或放宽日期范围。")
                            }
                        }
                    )
                }
            }
        }
    }

    if (pickingStart) {
        val state = rememberDatePickerState(initialSelectedDateMillis = fromDate)
        DatePickerDialog(
            onDismissRequest = { pickingStart = false },
            confirmButton = {
                TextButton(onClick = {
                    fromDate = state.selectedDateMillis
                    pickingStart = false
                    pickingEnd = true
                }) { Text("确定") }
            },
            dismissButton = { TextButton(onClick = { pickingStart = false }) { Text("取消") } }
        ) { DatePicker(state) }
    }
    if (pickingEnd) {
        val state = rememberDatePickerState(initialSelectedDateMillis = toDate)
        DatePickerDialog(
            onDismissRequest = { pickingEnd = false },
            confirmButton = {
                TextButton(onClick = {
                    toDate = state.selectedDateMillis
                    pickingEnd = false
                }) { Text("确定") }
            },
            dismissButton = { TextButton(onClick = { pickingEnd = false }) { Text("取消") } }
        ) { DatePicker(state) }
    }
}
