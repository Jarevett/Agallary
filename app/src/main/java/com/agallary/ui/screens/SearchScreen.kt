package com.agallary.ui.screens

import kotlinx.coroutines.flow.flatMapLatest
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
import com.agallary.ui.components.BarAction
import com.agallary.ui.components.GlassActionBar
import com.agallary.ui.components.SelectionBottomBar
import com.agallary.ui.theme.GlassScaffold
import com.agallary.ui.theme.LocalGlass
import com.agallary.ui.theme.Motion
import com.agallary.ui.theme.RegisterModal
import com.agallary.ui.theme.glassBarColors
import com.agallary.ui.theme.plus
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.PhotoAlbum
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.ui.graphics.Color

/** 搜索框底色：毛玻璃下是一层淡淡的 onSurface，纯色下是 surfaceVariant */
@Composable
private fun fieldColor(): Color {
    val spec = LocalGlass.current
    return if (spec.isGlass) MaterialTheme.colorScheme.onSurface.copy(alpha = if (spec.dark) 0.08f else 0.06f)
    else MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.6f)
}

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
    // 实际生效的筛选：放进 StateFlow，分页流对它 flatMapLatest —— 换关键词时旧的 Pager 被取消，
    // 不再每个关键词都留一条缓存流
    val activeFilter = remember { kotlinx.coroutines.flow.MutableStateFlow(SearchFilter()) }
    var active by remember { mutableStateOf(SearchFilter()) }
    var pickingStart by remember { mutableStateOf(false) }
    var pickingEnd by remember { mutableStateOf(false) }

    LaunchedEffect(query, fromDate, toDate, kind) {
        delay(320)
        active = SearchFilter(query = query, fromDate = fromDate, toDate = toDate, kind = kind)
        activeFilter.value = active
    }

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    val flow = com.agallary.ui.rememberPagingFlow(Unit) { activeFilter.flatMapLatest { vm.searchFlow(it) } }
    val items = flow.collectAsLazyPagingItems()
    val list = items.itemSnapshotList.items

    GlassScaffold(
        // 纯色下给整块顶部区域（栏 + 搜索框 + 筛选）补上今天的背景色
        solidTopColor = MaterialTheme.colorScheme.background,
        topBar = {
            Column {
                androidx.compose.animation.AnimatedContent(
                    targetState = selection.active,
                    transitionSpec = { Motion.titleSwap(up = targetState) using null },
                    label = "searchTopBar"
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
                            title = { Text("搜索") }
                        )
                    }
                }
                // 搜索框：玻璃上的胶囊输入框（无下划线指示条）
                TextField(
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
                    shape = RoundedCornerShape(24.dp),
                    colors = TextFieldDefaults.colors(
                        focusedIndicatorColor = Color.Transparent,
                        unfocusedIndicatorColor = Color.Transparent,
                        disabledIndicatorColor = Color.Transparent,
                        focusedContainerColor = fieldColor(),
                        unfocusedContainerColor = fieldColor()
                    ),
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 2.dp)
                )

                LazyRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.fillMaxWidth(),
                    contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 16.dp, vertical = 6.dp)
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
        Box(Modifier.fillMaxSize()) {
            if (active.isEmpty) {
                Box(Modifier.padding(padding)) {
                    EmptyState(
                        title = "输入关键字或选择筛选条件",
                        subtitle = "支持文件名、日期范围、媒体类型。",
                        icon = Icons.Default.Search
                    )
                }
            } else {
                MediaGrid(
                    items = items,
                    gridState = gridState,
                    contentPadding = padding.plus(horizontal = 2.dp, top = 4.dp, bottom = 8.dp),
                    columns = 3,
                    selection = selection,
                    onOpen = { onOpen(list, it) },
                    showHeaders = false,
                    emptyContent = {
                        if (items.loadState.refresh !is androidx.paging.LoadState.Loading) {
                            EmptyState(
                                title = "没有找到匹配的媒体",
                                subtitle = "试试更短的关键字，或放宽日期范围。",
                                icon = Icons.Default.Search
                            )
                        }
                    }
                )
            }
        }
    }

    if (pickingStart) {
        val state = rememberDatePickerState(initialSelectedDateMillis = fromDate)
        RegisterModal()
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
        RegisterModal()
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
