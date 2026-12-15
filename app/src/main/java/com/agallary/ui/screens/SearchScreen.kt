package com.agallary.ui.screens

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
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
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.ui.res.stringResource
import com.agallary.R
import com.agallary.ui.icons.AppIcons
import androidx.compose.material3.DatePicker
import androidx.compose.material3.DatePickerDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.rememberDatePickerState
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.paging.compose.collectAsLazyPagingItems
import com.agallary.BuildConfig
import com.agallary.data.GridColumnPolicy
import com.agallary.data.MediaItem
import com.agallary.data.MediaKind
import com.agallary.data.SearchDateBounds
import com.agallary.data.SearchFilter
import com.agallary.ui.GalleryViewModel
import com.agallary.ui.SelectionController
import com.agallary.ui.components.BarAction
import com.agallary.ui.components.EmptyState
import com.agallary.ui.components.GlassActionBar
import com.agallary.ui.components.MediaGrid
import com.agallary.ui.components.RangeSelectButton
import com.agallary.ui.components.SelectionBottomBar
import com.agallary.ui.components.TactileIconButton
import com.agallary.ui.components.rememberPinchColumnZoom
import com.agallary.ui.theme.GlassScaffold
import com.agallary.ui.theme.LocalGlass
import com.agallary.ui.theme.Motion
import com.agallary.ui.theme.RegisterModal
import com.agallary.ui.theme.glassBarColors
import com.agallary.ui.theme.plus
import com.agallary.ui.theme.pressScale
import com.agallary.ui.theme.tabular
import com.agallary.ui.theme.toImmutableList
import com.agallary.util.Fmt
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.flatMapLatest

/** 搜索框底色：毛玻璃下柔和半透光晕，纯色下低对比容器色 */
@Composable
private fun fieldColor(): Color {
    val spec = LocalGlass.current
    return if (spec.isGlass) MaterialTheme.colorScheme.onSurface.copy(alpha = if (spec.dark) 0.09f else 0.06f)
    else MaterialTheme.colorScheme.surfaceContainerHigh
}

/**
 * 搜索：文件名 + 日期范围 + 类型。
 * 320ms 防抖避免万级媒体库逐字击穿查询；搭配悬浮玻璃胶囊输入框与触感筛选药丸。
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
    onAddToAlbum: (List<MediaItem>) -> Unit,
    onBookmark: ((List<MediaItem>) -> Unit)? = null,
    onHide: ((List<MediaItem>) -> Unit)? = null
) {
    val prefs by vm.prefs.collectAsState()
    val config = LocalConfiguration.current
    val isLandscape = GridColumnPolicy.isLandscape(config.orientation, config.screenWidthDp, config.screenHeightDp)
    androidx.activity.compose.BackHandler(enabled = selection.active) { selection.clear() }
    val pinch = rememberPinchColumnZoom(
        columns = prefs.columnsForSearch(isLandscape),
        minColumns = GridColumnPolicy.detailMin(isLandscape),
        maxColumns = GridColumnPolicy.detailMax(isLandscape),
        enabled = !selection.active,
        onColumnsCommit = { cols ->
            if (isLandscape) vm.setLandscapeSearchGridColumns(cols)
            else vm.setSearchGridColumns(cols)
        }
    )
    var query by rememberSaveable { mutableStateOf("") }
    var fromDate by rememberSaveable { mutableStateOf<Long?>(null) }
    var toDate by rememberSaveable { mutableStateOf<Long?>(null) }
    var kind by rememberSaveable { mutableStateOf<MediaKind?>(null) }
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
    val spec = LocalGlass.current

    GlassScaffold(
        solidTopColor = MaterialTheme.colorScheme.background,
        topBar = {
            Column {
                AnimatedContent(
                    targetState = selection.active,
                    transitionSpec = { Motion.titleSwap(up = targetState) using null },
                    label = "searchTopBar"
                ) { selecting ->
                    if (selecting) {
                        TopAppBar(
                            colors = glassBarColors(MaterialTheme.colorScheme.surface),
                            navigationIcon = { TextButton(onClick = { selection.clear() }) { Text(stringResource(R.string.action_cancel)) } },
                            title = {
                                AnimatedContent(
                                    targetState = selection.count,
                                    transitionSpec = { Motion.titleSwap(up = targetState > initialState) using null },
                                    label = "searchSelCount"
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
                            title = { Text(stringResource(R.string.search_title), style = MaterialTheme.typography.titleLarge) }
                        )
                    }
                }
                // 玻璃胶囊搜索框
                val searchShape = RoundedCornerShape(26.dp)
                TextField(
                    value = query,
                    onValueChange = { query = it },
                    placeholder = {
                        Text(
                            stringResource(if (BuildConfig.ENABLE_AI) R.string.search_hint_ai else R.string.search_hint),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1
                        )
                    },
                    leadingIcon = {
                        Icon(
                            Icons.Default.Search,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    },
                    trailingIcon = {
                        AnimatedVisibility(
                            visible = query.isNotEmpty(),
                            enter = Motion.pillEnter(spec.reduceMotion),
                            exit = Motion.pillExit(spec.reduceMotion),
                            label = "clearSearch"
                        ) {
                            TactileIconButton(onClick = { query = "" }) {
                                Icon(Icons.Default.Close, stringResource(R.string.cd_clear), modifier = Modifier.size(18.dp))
                            }
                        }
                    },
                    singleLine = true,
                    shape = searchShape,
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
                        .border(
                            0.75.dp,
                            if (spec.isGlass) spec.hairline else spec.solidBorder,
                            searchShape
                        )
                )

                val dateRangeLabel = stringResource(R.string.filter_date_range)
                val unlimitedLabel = stringResource(R.string.filter_unlimited)
                val imagesLabel = stringResource(R.string.filter_images)
                val videosLabel = stringResource(R.string.filter_videos)
                val audioLabel = stringResource(R.string.filter_audio)
                val resetLabel = stringResource(R.string.action_reset)
                LazyRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.fillMaxWidth(),
                    contentPadding = PaddingValues(horizontal = 16.dp, vertical = 10.dp)
                ) {
                    item {
                        GlassFilterPill(
                            label = if (fromDate == null && toDate == null) dateRangeLabel
                            else "${fromDate?.let { Fmt.full(it).take(10) } ?: unlimitedLabel} ~ ${toDate?.let { Fmt.full(it).take(10) } ?: unlimitedLabel}",
                            icon = AppIcons.CalendarToday,
                            selected = fromDate != null || toDate != null,
                            onClick = { pickingStart = true }
                        )
                    }
                    item {
                        GlassFilterPill(
                            label = imagesLabel,
                            icon = AppIcons.ImageOutlined,
                            selected = kind == MediaKind.IMAGE,
                            onClick = { kind = if (kind == MediaKind.IMAGE) null else MediaKind.IMAGE }
                        )
                    }
                    item {
                        GlassFilterPill(
                            label = videosLabel,
                            icon = AppIcons.Videocam,
                            selected = kind == MediaKind.VIDEO,
                            onClick = { kind = if (kind == MediaKind.VIDEO) null else MediaKind.VIDEO }
                        )
                    }
                    item {
                        GlassFilterPill(
                            label = audioLabel,
                            icon = AppIcons.MusicNoteOutlined,
                            selected = kind == MediaKind.AUDIO,
                            onClick = { kind = if (kind == MediaKind.AUDIO) null else MediaKind.AUDIO }
                        )
                    }
                    item {
                        GlassFilterPill(
                            label = resetLabel,
                            icon = AppIcons.RestartAlt,
                            selected = false,
                            onClick = {
                                query = ""
                                fromDate = null
                                toDate = null
                                kind = null
                            }
                        )
                    }
                }
            }
        },
        bottomBar = {
            SelectionBottomBar(selection.active) {
                val shareLbl = stringResource(R.string.action_share)
                val addLbl = stringResource(R.string.action_add_to_library)
                val bookmarkLbl = stringResource(R.string.action_bookmark)
                val hideLbl = stringResource(R.string.action_hide)
                val delLbl = stringResource(R.string.action_delete)
                GlassActionBar(
                    buildList {
                        add(BarAction(shareLbl, Icons.Default.Share) { onShare(selection.items) })
                        add(BarAction(addLbl, AppIcons.PhotoAlbumOutlined) { onAddToAlbum(selection.items) })
                        if (onBookmark != null) {
                            add(BarAction(bookmarkLbl, AppIcons.Bookmark) {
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
        AnimatedContent(
            targetState = active.isEmpty,
            transitionSpec = { Motion.fadeThrough() },
            modifier = Modifier.fillMaxSize(),
            label = "searchBody"
        ) { isPrompt ->
            if (isPrompt) {
                Box(Modifier.fillMaxSize().padding(padding), contentAlignment = Alignment.Center) {
                    EmptyState(
                        title = stringResource(R.string.empty_search_prompt_title),
                        subtitle = stringResource(
                            if (BuildConfig.ENABLE_AI) R.string.empty_search_prompt_subtitle_ai
                            else R.string.empty_search_prompt_subtitle
                        ),
                        icon = Icons.Default.Search
                    )
                }
            } else {
                MediaGrid(
                    items = items,
                    gridState = gridState,
                    modifier = pinch.gestureModifier,
                    contentPadding = padding.plus(horizontal = 2.dp, top = 4.dp, bottom = 8.dp),
                    columns = pinch.displayColumns,
                    pinchModifier = pinch.visualModifier,
                    selection = selection,
                    onOpen = { onOpen(list, it) },
                    onSelectClick = { idx, item -> selection.handleListClick(list, idx, item, scene = "search") },
                    showHeaders = false,
                    emptyContent = {
                        if (items.loadState.refresh !is androidx.paging.LoadState.Loading) {
                            EmptyState(
                                title = stringResource(R.string.empty_search_none_title),
                                subtitle = stringResource(R.string.empty_search_none_subtitle),
                                icon = Icons.Default.Search
                            )
                        }
                    }
                )
            }
        }
    }

    if (pickingStart) {
        val state = rememberDatePickerState(
            initialSelectedDateMillis = fromDate?.let { SearchDateBounds.localMillisToUtcPicker(it) }
        )
        RegisterModal()
        DatePickerDialog(
            onDismissRequest = { pickingStart = false },
            confirmButton = {
                TextButton(onClick = {
                    val pickedStart = state.selectedDateMillis?.let { SearchDateBounds.utcPickerToLocalStartOfDay(it) }
                    fromDate = pickedStart
                    if (pickedStart != null && toDate != null && pickedStart > toDate!!) {
                        toDate = SearchDateBounds.utcPickerToLocalEndOfDay(state.selectedDateMillis!!)
                    }
                    pickingStart = false
                    pickingEnd = true
                }) { Text(stringResource(R.string.action_ok)) }
            },
            dismissButton = { TextButton(onClick = { pickingStart = false }) { Text(stringResource(R.string.action_cancel)) } }
        ) {
            LocalizedDatePicker(
                state = state,
                titleText = stringResource(R.string.search_pick_start_date)
            )
        }
    }
    if (pickingEnd) {
        val state = rememberDatePickerState(
            initialSelectedDateMillis = toDate?.let { SearchDateBounds.localMillisToUtcPicker(it) }
                ?: fromDate?.let { SearchDateBounds.localMillisToUtcPicker(it) }
        )
        RegisterModal()
        DatePickerDialog(
            onDismissRequest = { pickingEnd = false },
            confirmButton = {
                TextButton(onClick = {
                    val pickedUtc = state.selectedDateMillis
                    if (pickedUtc == null) {
                        toDate = null
                    } else {
                        val pickedEnd = SearchDateBounds.utcPickerToLocalEndOfDay(pickedUtc)
                        val curStart = fromDate
                        if (curStart != null && pickedEnd < curStart) {
                            val startUtc = SearchDateBounds.localMillisToUtcPicker(curStart)
                            fromDate = SearchDateBounds.utcPickerToLocalStartOfDay(pickedUtc)
                            toDate = SearchDateBounds.utcPickerToLocalEndOfDay(startUtc)
                        } else {
                            toDate = pickedEnd
                        }
                    }
                    pickingEnd = false
                }) { Text(stringResource(R.string.action_ok)) }
            },
            dismissButton = { TextButton(onClick = { pickingEnd = false }) { Text(stringResource(R.string.action_cancel)) } }
        ) {
            LocalizedDatePicker(
                state = state,
                titleText = stringResource(R.string.search_pick_end_date)
            )
        }
    }
}

/**
 * 10 国语言全本地化日期选择器（2.4.0 需求 #15）：
 * 自定义标题与所选日期副标题，并关闭 `showModeToggle` 彻底消除 Material3 英文 `Select date` / `Entered date`。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun LocalizedDatePicker(
    state: androidx.compose.material3.DatePickerState,
    titleText: String
) {
    val selectedDateText = state.selectedDateMillis?.let {
        SearchDateBounds.utcPickerToLocalDate(it).toString()
    } ?: stringResource(R.string.search_select_date_placeholder)
    DatePicker(
        state = state,
        showModeToggle = false,
        title = {
            Text(
                text = titleText,
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(start = 24.dp, end = 12.dp, top = 16.dp)
            )
        },
        headline = {
            Text(
                text = selectedDateText,
                style = MaterialTheme.typography.headlineMedium.tabular(),
                maxLines = 1,
                modifier = Modifier.padding(start = 24.dp, end = 12.dp, bottom = 12.dp)
            )
        }
    )
}

/** 统一玻璃筛选药丸：平滑颜色过渡 + 光学细描边 + 柔和按压缩放 */
@Composable
private fun GlassFilterPill(
    label: String,
    icon: ImageVector,
    selected: Boolean,
    onClick: () -> Unit
) {
    val scheme = MaterialTheme.colorScheme
    val spec = LocalGlass.current
    val source = remember { MutableInteractionSource() }
    val bg by animateColorAsState(
        targetValue = when {
            selected -> scheme.primaryContainer
            spec.isGlass -> scheme.onSurface.copy(alpha = if (spec.dark) 0.08f else 0.055f)
            else -> scheme.surfaceContainerHigh
        },
        animationSpec = Motion.standard(if (spec.reduceMotion) Motion.REDUCE else Motion.MICRO),
        label = "chipBg"
    )
    val fg by animateColorAsState(
        targetValue = if (selected) scheme.onPrimaryContainer else scheme.onSurfaceVariant,
        animationSpec = Motion.standard(if (spec.reduceMotion) Motion.REDUCE else Motion.MICRO),
        label = "chipFg"
    )
    val border by animateColorAsState(
        targetValue = when {
            selected -> scheme.primary.copy(alpha = 0.50f)
            spec.isGlass -> spec.hairline
            else -> spec.solidBorder
        },
        animationSpec = Motion.standard(if (spec.reduceMotion) Motion.REDUCE else Motion.MICRO),
        label = "chipBorder"
    )
    Row(
        Modifier
            .pressScale(source, 0.93f, enabled = !spec.reduceMotion)
            .clip(CircleShape)
            .background(bg, CircleShape)
            .border(0.85.dp, border, CircleShape)
            .clickable(
                interactionSource = source,
                indication = ripple(),
                role = Role.Checkbox,
                onClick = onClick
            )
            .padding(horizontal = 13.dp, vertical = 7.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(icon, contentDescription = null, tint = fg, modifier = Modifier.size(15.dp))
        Spacer(Modifier.width(6.dp))
        Text(
            label,
            style = MaterialTheme.typography.labelMedium.tabular().copy(
                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium
            ),
            color = fg,
            maxLines = 1
        )
    }
}
