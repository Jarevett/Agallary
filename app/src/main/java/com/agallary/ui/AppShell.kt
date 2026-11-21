package com.agallary.ui

import android.content.Intent
import android.os.Build
import android.provider.MediaStore
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.filled.Photo
import androidx.compose.material.icons.filled.PhotoAlbum
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material.icons.outlined.Collections
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Folder
import androidx.compose.material.icons.outlined.MusicNote
import androidx.compose.material.icons.outlined.Photo
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.agallary.data.Album
import com.agallary.data.MediaItem
import com.agallary.data.collectionUri
import com.agallary.ui.components.AlbumPickerSheet
import com.agallary.ui.components.ConfirmDialog
import com.agallary.ui.screens.AlbumDetailScreen
import com.agallary.ui.screens.AlbumsScreen
import com.agallary.ui.screens.AudioScreen
import com.agallary.ui.screens.FolderDetailScreen
import com.agallary.ui.screens.FoldersScreen
import com.agallary.ui.screens.HiddenScreen
import com.agallary.ui.screens.PermissionScreen
import com.agallary.ui.screens.SearchScreen
import com.agallary.ui.screens.SettingsScreen
import com.agallary.ui.screens.TimelineScreen
import com.agallary.ui.screens.TrashScreen
import com.agallary.util.AppLog
import com.agallary.util.Permissions
import kotlinx.coroutines.launch

/** 页面栈里的目标。用密封类而不是字符串路由：编译期就能发现漏处理的分支。 */
sealed interface Route {
    data object Home : Route
    data class AlbumDetail(val id: Long, val name: String) : Route
    data class FolderDetail(val bucketId: Long, val name: String) : Route
    data class Viewer(
        val items: List<MediaItem>,
        val index: Int,
        val albumId: Long? = null,
        val hidden: Boolean = false,
        /**
         * 每次入栈生成的唯一令牌。覆盖层用它做 key()：同一位置连续打开两张图，
         * 查看器也必定是全新的组合，不会复用上一张的 index/状态。
         * 不能用 data class 的 equals 做 key —— 它会逐项比较整个 items 列表。
         */
        val navToken: Long = System.nanoTime(),
        /**
         * 时间流（索引版面）打开时为点中条目的绝对位置：items 只放点中的那一条，
         * 查看器按位置从索引读前后（placeholder 下"已加载列表"不完整，不能再传它）。
         */
        val timelinePosition: Int? = null
    ) : Route

    data object Search : Route
    data object Settings : Route
    data object Trash : Route
    data object Hidden : Route
    data object ScanExtras : Route
}

@Composable
fun GalleryRoot(vm: GalleryViewModel) {
    val context = LocalContext.current
    var granted by remember { mutableStateOf(Permissions.granted(context)) }

    // 外部「打开方式」进来的文件：直接进 AvifViewer 的查看器，不经过相册首页
    val incoming by vm.incoming.collectAsStateWithLifecycle()
    if (incoming != null) {
        var external by remember(incoming) { mutableStateOf<MediaItem?>(null) }
        LaunchedEffect(incoming) { external = vm.itemForUri(incoming!!) }
        BackHandler { vm.clearIncoming() }
        val item = external
        if (item != null) {
            AvViewerHost(items = listOf(item), startIndex = 0, onBack = { vm.clearIncoming() })
        } else {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                androidx.compose.material3.CircularProgressIndicator()
            }
        }
        return
    }

    val launcher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { result ->
        granted = Permissions.granted(context)
        AppLog.i(
            "[Perm] 申请结果=${result.entries.joinToString { "${it.key.substringAfterLast('.')}=${it.value}" }} " +
                "granted=$granted partial=${Permissions.partial(context)}"
        )
    }

    // 从系统设置页回来、或权限被系统回收后，必须重新判定，不能缓存旧结论
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                val now = Permissions.granted(context)
                if (now != granted) AppLog.i("[Perm] 权限状态变化：$granted -> $now")
                granted = now
                // 只授权了部分照片时，用户可能刚在系统里改了选择（不一定触发媒体库回调），回来时对账一次
                if (now && Permissions.partial(context)) vm.requestSync("resume-partial")
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    if (!granted) {
        PermissionScreen(
            partial = Permissions.partial(context),
            onRequest = {
                AppLog.i("[Perm] 发起申请：${Permissions.requested().joinToString()}")
                launcher.launch(Permissions.requested())
            }
        )
    } else {
        // 之前因为没有权限跳过的索引同步，授权后补一次
        LaunchedEffect(Unit) { vm.onPermissionGranted() }
        AppNavigation(vm, onRequestMore = { launcher.launch(Permissions.requested()) })
    }
}

@Composable
private fun AppNavigation(vm: GalleryViewModel, onRequestMore: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val stack = remember { mutableStateListOf<Route>(Route.Home) }
    val selection = remember { SelectionController() }
    val albums by vm.albums.collectAsStateWithLifecycle()

    // 网格滚动位置放在导航层：查看器/详情页是覆盖在上面的路由，
    // Home 卸载后这些 state 仍然活着，返回时能回到原来的位置。
    val timelineGridState = rememberLazyGridState()
    val albumGridStates = remember { mutableStateMapOf<Long, LazyGridState>() }
    val folderGridStates = remember { mutableStateMapOf<Long, LazyGridState>() }
    val searchGridState = rememberLazyGridState()
    val trashGridState = rememberLazyGridState()
    val extrasGridState = rememberLazyGridState()

    var albumPickerItems by remember { mutableStateOf<List<MediaItem>?>(null) }
    var confirmDelete by remember { mutableStateOf<List<MediaItem>?>(null) }

    fun toast(text: String) = Toast.makeText(context, text, Toast.LENGTH_SHORT).show()

    val deleteLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.StartIntentSenderForResult()
    ) { result ->
        AppLog.i("[Delete] 系统确认返回：resultCode=${result.resultCode}")
        selection.clear()
        vm.refresh()
    }

    fun performDelete(items: List<MediaItem>) {
        if (items.isEmpty()) return
        if (Build.VERSION.SDK_INT >= 30) {
            runCatching {
                // 用 createTrashRequest 而不是 createDeleteRequest：
                // 后者是永久删除（不进回收站），产品要求"删除后可找回"。
                val pending = MediaStore.createTrashRequest(
                    context.contentResolver,
                    items.map { it.collectionUri() },
                    true
                )
                deleteLauncher.launch(IntentSenderRequest.Builder(pending.intentSender).build())
                AppLog.i("[Delete] 发起系统删除确认：${items.size} 项")
            }.onFailure {
                AppLog.e("[Delete] 无法发起删除确认：${it.message}")
                toast("删除失败：${it.message}")
            }
        } else {
            vm.deleteDirect(items) { n ->
                toast("已删除 $n 项")
                selection.clear()
            }
        }
    }

    fun share(items: List<MediaItem>) {
        if (items.isEmpty()) return
        val intent = Intent(Intent.ACTION_SEND_MULTIPLE).apply {
            type = "*/*"
            putParcelableArrayListExtra(Intent.EXTRA_STREAM, ArrayList(items.map { it.uri }))
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        context.startActivity(Intent.createChooser(intent, "分享 ${items.size} 项"))
        AppLog.i("[Share] 分享 ${items.size} 项")
    }

    BackHandler(enabled = stack.size > 1) {
        stack.removeAt(stack.lastIndex)
        selection.clear()
    }

    val route = stack.last()

    // 首页常驻：查看器/详情页是"盖"在首页上的路由，不再把首页销毁重建。
    // 这样返回时网格的滚动位置、已加载分页、缩略图缓存全都还在，也避免了重建卡顿。
    Box(Modifier.fillMaxSize()) {
        HomeScaffold(
            vm = vm,
            selection = selection,
            onRequestMore = onRequestMore,
            onOpenViewer = { list, index -> stack.add(Route.Viewer(list, index)) },
            onOpenViewerIndexed = { pos, item -> stack.add(Route.Viewer(listOf(item), 0, timelinePosition = pos)) },
            onOpenAlbum = { stack.add(Route.AlbumDetail(it.id, it.name)) },
            onOpenFolder = { stack.add(Route.FolderDetail(it.bucketId, it.name)) },
            onOpenSearch = { stack.add(Route.Search) },
            onOpenSettings = { stack.add(Route.Settings) },
            onOpenTrash = { stack.add(Route.Trash) },
            onOpenHidden = { stack.add(Route.Hidden) },
            onShare = ::share,
            onDelete = { confirmDelete = it },
            onAddToAlbum = { albumPickerItems = it },
            timelineGridState = timelineGridState
        )

        // 覆盖层显示哪个路由：在组合期直接由 route 推出，不能再用 LaunchedEffect 复制一份。
        // LaunchedEffect 要晚一帧才执行 —— 第一帧画的还是"上一个"覆盖层，
        // 而查看器在那一帧就用旧的 items/index 组合并 remember 住了，表现就是
        // "点第二张显示第一张、点第三张显示第二张"。
        // lastOverlay 只用于退出动画期间（route 已回到 Home）继续画刚关掉的那一页。
        val lastOverlay = remember { arrayOfNulls<Route>(1) }
        val shownRoute: Route? = if (route !is Route.Home) route else lastOverlay[0]
        androidx.compose.runtime.SideEffect { if (route !is Route.Home) lastOverlay[0] = route }
        androidx.compose.animation.AnimatedVisibility(
            visible = route !is Route.Home,
            enter = androidx.compose.animation.fadeIn(androidx.compose.animation.core.tween(220)) +
                androidx.compose.animation.scaleIn(androidx.compose.animation.core.tween(240), initialScale = 0.94f),
            exit = androidx.compose.animation.fadeOut(androidx.compose.animation.core.tween(180)) +
                androidx.compose.animation.scaleOut(androidx.compose.animation.core.tween(200), targetScale = 0.97f),
            label = "route"
        ) {
            val r = shownRoute
            if (r != null && r !is Route.Home) {
            if (AppLog.verbose) {
                val drawn = routeTag(r)
                androidx.compose.runtime.SideEffect { AppLog.d("[Nav] route=${routeTag(route)} drawn=$drawn") }
            }
            // Viewer 按入栈令牌分组：每次打开都是新的查看器实例（含退出动画还没结束就再次点开的情况）
            androidx.compose.runtime.key(if (r is Route.Viewer) r.navToken else r) {
            Box(
                Modifier
                    .fillMaxSize()
                    .background(MaterialTheme.colorScheme.background)
                    // 吞掉落在空白处的点击，避免穿透到下面的首页
                    .pointerInput(Unit) { detectTapGestures { } }
            ) {
                when (r) {
                    is Route.AlbumDetail -> AlbumDetailScreen(
                        vm = vm,
                        albumId = r.id,
                        title = r.name,
                        selection = selection,
                        onBack = { stack.removeAt(stack.lastIndex); selection.clear() },
                        onOpen = { list, index -> stack.add(Route.Viewer(list, index, albumId = r.id)) },
                        onShare = ::share,
                        onDelete = { confirmDelete = it },
                        onAddToAlbum = { albumPickerItems = it },
                        onRemoveFromAlbum = { vm.removeFromAlbum(r.id, it); selection.clear(); toast("已移出相簿") },
                        onSetCover = { vm.setAlbumCover(r.id, it); toast("已设为相簿封面") },
                        gridState = albumGridStates.getOrPut(r.id) { LazyGridState() }
                    )

                    is Route.FolderDetail -> FolderDetailScreen(
                        vm = vm,
                        bucketId = r.bucketId,
                        title = r.name,
                        selection = selection,
                        onBack = { stack.removeAt(stack.lastIndex); selection.clear() },
                        onOpen = { list, index -> stack.add(Route.Viewer(list, index)) },
                        onShare = ::share,
                        onDelete = { confirmDelete = it },
                        onAddToAlbum = { albumPickerItems = it },
                        gridState = folderGridStates.getOrPut(r.bucketId) { LazyGridState() }
                    )

                    is Route.Viewer -> if (r.timelinePosition != null && r.items.isNotEmpty()) {
                        IndexedViewerHost(
                            start = r.items[0],
                            startPosition = r.timelinePosition,
                            loadWindow = vm::timelineWindow,
                            positionOf = vm::timelinePositionOf,
                            count = vm::timelineCount,
                            onBack = { stack.removeAt(stack.lastIndex) }
                        )
                    } else {
                        AvViewerHost(
                            items = r.items,
                            startIndex = r.index,
                            onBack = { stack.removeAt(stack.lastIndex) }
                        )
                    }

                    is Route.Search -> SearchScreen(
                        vm = vm,
                        gridState = searchGridState,
                        selection = selection,
                        onBack = { stack.removeAt(stack.lastIndex); selection.clear() },
                        onOpen = { list, index -> stack.add(Route.Viewer(list, index)) },
                        onShare = ::share,
                        onDelete = { confirmDelete = it },
                        onAddToAlbum = { albumPickerItems = it }
                    )

                    is Route.Settings -> SettingsScreen(
                        vm = vm,
                        onBack = { stack.removeAt(stack.lastIndex) },
                        onOpenScanExtras = { stack.add(Route.ScanExtras) }
                    )

                    is Route.Trash -> TrashScreen(
                        vm = vm,
                        gridState = trashGridState,
                        onBack = { stack.removeAt(stack.lastIndex) },
                        onOpen = { list, index -> stack.add(Route.Viewer(list, index)) }
                    )

                    is Route.ScanExtras -> com.agallary.ui.screens.ScanExtrasScreen(
                        vm = vm,
                        gridState = extrasGridState,
                        onBack = { stack.removeAt(stack.lastIndex) },
                        onOpen = { list, index -> stack.add(Route.Viewer(list, index)) }
                    )

                    is Route.Hidden -> HiddenScreen(
                        vm = vm,
                        onBack = { stack.removeAt(stack.lastIndex) },
                        onOpen = { list, index -> stack.add(Route.Viewer(list, index, hidden = true)) }
                    )

                    is Route.Home -> Unit
                }
            }
            }
            }
        }
    }

    albumPickerItems?.let { items ->
        AlbumPickerSheet(
            albums = albums,
            onPick = { album ->
                vm.addToAlbum(album.id, items)
                toast("已加入「${album.name}」")
                selection.clear()
                albumPickerItems = null
            },
            onCreate = { name ->
                vm.createAlbum(name) { newId ->
                    vm.addToAlbum(newId, items)
                    toast("已加入「$name」")
                    selection.clear()
                }
                albumPickerItems = null
            },
            onDismiss = { albumPickerItems = null }
        )
    }

    confirmDelete?.let { items ->
        ConfirmDialog(
            title = "删除 ${items.size} 项？",
            text = if (Build.VERSION.SDK_INT >= 30) {
                "系统会弹出确认框。删除后可在「最近删除」中找回（30 天内）。"
            } else {
                "Android 10 上没有系统回收站，删除后无法找回。"
            },
            confirmLabel = "删除",
            destructive = true,
            onConfirm = { performDelete(items); confirmDelete = null },
            onDismiss = { confirmDelete = null }
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun HomeScaffold(
    vm: GalleryViewModel,
    selection: SelectionController,
    onRequestMore: () -> Unit,
    onOpenViewer: (List<MediaItem>, Int) -> Unit,
    onOpenViewerIndexed: (Int, MediaItem) -> Unit,
    onOpenAlbum: (Album) -> Unit,
    onOpenFolder: (com.agallary.data.FolderEntry) -> Unit,
    onOpenSearch: () -> Unit,
    onOpenSettings: () -> Unit,
    onOpenTrash: () -> Unit,
    onOpenHidden: () -> Unit,
    onShare: (List<MediaItem>) -> Unit,
    onDelete: (List<MediaItem>) -> Unit,
    onAddToAlbum: (List<MediaItem>) -> Unit,
    timelineGridState: LazyGridState = rememberLazyGridState()
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val prefs by vm.prefs.collectAsStateWithLifecycle()
    val albums by vm.albums.collectAsStateWithLifecycle()
    val folders by vm.folders.collectAsStateWithLifecycle()

    var tab by rememberSaveable { mutableIntStateOf(0) }
    var menuOpen by remember { mutableStateOf(false) }
    var showNewAlbum by remember { mutableStateOf(false) }

    val titles = listOf("照片", "相簿", "文件夹", "音频")

    androidx.compose.runtime.LaunchedEffect(tab) {
        if (tab == 1 || tab == 2) vm.ensureFoldersLoaded()
    }

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        topBar = {
            if (selection.active) {
                TopAppBar(
                    colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.surface),
                    navigationIcon = {
                        TextButton(onClick = { selection.clear() }) { Text("取消") }
                    },
                    title = { Text("已选择 ${selection.count} 项") },
                    actions = {
                        TextButton(onClick = {
                            // 只有「照片」页有可多选的网格；全选取索引里的全部可见项（不是已加载的那几页）
                            if (tab == 0) scope.launch {
                                val all = vm.timelineAll()
                                if (all.isNotEmpty()) selection.selectAll(all)
                                AppLog.i("[Select] 全选 ${all.size} 项")
                            }
                        }) { Text("全选") }
                    }
                )
            } else {
                TopAppBar(
                    colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.background),
                    title = { Text(titles.getOrElse(tab) { "照片" }, style = MaterialTheme.typography.headlineSmall) },
                    actions = {
                        IconButton(onClick = onOpenSearch) {
                            Icon(Icons.Default.Search, contentDescription = "搜索")
                        }
                        Box {
                            IconButton(onClick = { menuOpen = true }) {
                                Icon(Icons.Default.MoreVert, contentDescription = "更多")
                            }
                            DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                                DropdownMenuItem(
                                    text = { Text("最近删除") },
                                    onClick = { menuOpen = false; onOpenTrash() }
                                )
                                DropdownMenuItem(
                                    text = { Text("隐藏相册") },
                                    onClick = { menuOpen = false; onOpenHidden() }
                                )
                                DropdownMenuItem(
                                    text = { Text("设置") },
                                    onClick = { menuOpen = false; onOpenSettings() }
                                )
                                DropdownMenuItem(
                                    text = { Text("刷新媒体库") },
                                    onClick = { menuOpen = false; vm.refresh(); Toast.makeText(context, "正在刷新", Toast.LENGTH_SHORT).show() }
                                )
                            }
                        }
                    }
                )
            }
        },
        bottomBar = {
            if (selection.active) {
                SelectionActionBar(
                    onShare = { onShare(selection.items) },
                    onAlbum = { onAddToAlbum(selection.items) },
                    onFavorite = {
                        vm.toggleFavorite(selection.items, true)
                        Toast.makeText(context, "已收藏 ${selection.count} 项", Toast.LENGTH_SHORT).show()
                        selection.clear()
                    },
                    onHide = {
                        vm.hideItems(selection.items)
                        Toast.makeText(context, "已隐藏 ${selection.count} 项", Toast.LENGTH_SHORT).show()
                        selection.clear()
                    },
                    onDelete = { onDelete(selection.items) }
                )
            } else {
                val navColors = NavigationBarItemDefaults.colors(
                    selectedIconColor = MaterialTheme.colorScheme.onPrimaryContainer,
                    selectedTextColor = MaterialTheme.colorScheme.primary,
                    indicatorColor = MaterialTheme.colorScheme.primaryContainer,
                    unselectedIconColor = MaterialTheme.colorScheme.onSurfaceVariant,
                    unselectedTextColor = MaterialTheme.colorScheme.onSurfaceVariant
                )
                NavigationBar(containerColor = MaterialTheme.colorScheme.surface) {
                    NavigationBarItem(
                        selected = tab == 0,
                        onClick = { tab = 0 },
                        icon = { Icon(if (tab == 0) Icons.Filled.Photo else Icons.Outlined.Photo, null) },
                        label = { Text("照片") },
                        colors = navColors
                    )
                    NavigationBarItem(
                        selected = tab == 1,
                        onClick = { tab = 1 },
                        icon = { Icon(if (tab == 1) Icons.Filled.PhotoAlbum else Icons.Outlined.Collections, null) },
                        label = { Text("相簿") },
                        colors = navColors
                    )
                    NavigationBarItem(
                        selected = tab == 2,
                        onClick = { tab = 2 },
                        icon = { Icon(if (tab == 2) Icons.Filled.Folder else Icons.Outlined.Folder, null) },
                        label = { Text("文件夹") },
                        colors = navColors
                    )
                    NavigationBarItem(
                        selected = tab == 3,
                        onClick = { tab = 3 },
                        icon = { Icon(if (tab == 3) Icons.Filled.MusicNote else Icons.Outlined.MusicNote, null) },
                        label = { Text("音频") },
                        colors = navColors
                    )
                }
            }
        }
    ) { padding ->
        Column(Modifier.padding(padding).fillMaxSize()) {
            if (Permissions.partial(context)) {
                Surface(color = MaterialTheme.colorScheme.primaryContainer) {
                    Row(
                        Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            "当前只授权了部分照片",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onPrimaryContainer,
                            modifier = Modifier.weight(1f)
                        )
                        TextButton(onClick = onRequestMore) { Text("管理") }
                    }
                }
            }
            androidx.compose.animation.AnimatedContent(
                targetState = tab,
                transitionSpec = {
                    val forward = targetState > initialState
                    androidx.compose.animation.ContentTransform(
                        targetContentEnter = androidx.compose.animation.fadeIn(androidx.compose.animation.core.tween(180)) +
                            androidx.compose.animation.slideInHorizontally(
                                androidx.compose.animation.core.tween(220)
                            ) { w -> if (forward) w / 10 else -w / 10 },
                        initialContentExit = androidx.compose.animation.fadeOut(androidx.compose.animation.core.tween(120)) +
                            androidx.compose.animation.slideOutHorizontally(
                                androidx.compose.animation.core.tween(180)
                            ) { w -> if (forward) -w / 12 else w / 12 }
                    )
                },
                label = "tab"
            ) { t ->
            when (t) {
                0 -> TimelineScreen(
                    vm = vm,
                    selection = selection,
                    columns = prefs.gridColumns,
                    onOpen = onOpenViewer,
                    onOpenIndexed = { pos, item, _ -> onOpenViewerIndexed(pos, item) },
                    gridState = timelineGridState
                )
                1 -> AlbumsScreen(
                    vm = vm,
                    onOpenFolder = onOpenFolder,
                    onOpenAlbum = onOpenAlbum,
                    onCreateAlbum = { showNewAlbum = true }
                )
                2 -> FoldersScreen(folders = folders, onOpen = onOpenFolder)
                else -> AudioScreen(vm = vm, onOpen = onOpenViewer)
            }
            }
        }
    }

    if (showNewAlbum) {
        com.agallary.ui.components.TextInputDialog(
            title = "新建相簿",
            label = "相簿名称",
            onConfirm = { name -> vm.createAlbum(name) },
            onDismiss = { showNewAlbum = false }
        )
    }
}

@Composable
private fun SelectionActionBar(
    onShare: () -> Unit,
    onAlbum: () -> Unit,
    onFavorite: () -> Unit,
    onHide: () -> Unit,
    onDelete: () -> Unit
) {
    Surface(color = MaterialTheme.colorScheme.surface, tonalElevation = 3.dp) {
        Row(Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
            SelectionAction("分享", Icons.Default.Share, onShare)
            SelectionAction("加入相簿", Icons.Default.PhotoAlbum, onAlbum)
            SelectionAction("收藏", Icons.Default.Star, onFavorite)
            SelectionAction("隐藏", Icons.Default.VisibilityOff, onHide)
            SelectionAction("删除", Icons.Outlined.Delete, onDelete)
        }
    }
}

@Composable
private fun androidx.compose.foundation.layout.RowScope.SelectionAction(
    label: String,
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    onClick: () -> Unit
) {
    Column(
        modifier = Modifier
            .weight(1f)
            .background(Color.Transparent)
            .padding(vertical = 6.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        IconButton(onClick = onClick, modifier = Modifier.size(34.dp)) {
            Icon(icon, contentDescription = label, modifier = Modifier.size(21.dp))
        }
        Text(label, fontSize = 10.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

/** 日志用的路由简写：Viewer 只打 index/key/令牌，不把整个列表 toString 出来 */
private fun routeTag(r: Route?): String = when (r) {
    null -> "null"
    is Route.Viewer -> "Viewer(i=${r.index},pos=${r.timelinePosition},key=${r.items.getOrNull(r.index)?.key},n=${r.items.size},tok=${r.navToken % 100000})"
    is Route.AlbumDetail -> "AlbumDetail(${r.id})"
    is Route.FolderDetail -> "FolderDetail(${r.bucketId})"
    else -> r::class.simpleName ?: "?"
}
