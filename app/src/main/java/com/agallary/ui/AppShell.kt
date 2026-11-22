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
import androidx.compose.ui.graphics.graphicsLayer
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
import com.agallary.ui.components.BarAction
import com.agallary.ui.components.GlassActionBar
import com.agallary.ui.components.GlassDropdownMenu
import com.agallary.ui.components.GlassNavBar
import com.agallary.ui.components.NavSpec
import com.agallary.ui.theme.GlassScaffold
import com.agallary.ui.theme.LocalGlass
import com.agallary.ui.theme.Motion
import com.agallary.ui.theme.glassBarColors
import com.agallary.ui.theme.glassPill
import com.agallary.ui.theme.plus
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.shape.RoundedCornerShape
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
        // 别的应用「打开方式」冷启动进来的：返回要回到那个应用（finish），而不是落到相册首页/权限页；
        // 相册本来就开着、经 onNewIntent 进来的，返回回到相册
        val leave = {
            if (vm.finishOnIncomingBack) (context as? android.app.Activity)?.finish()
            vm.clearIncoming()
        }
        BackHandler { leave() }
        val item = external
        if (item != null) {
            AvViewerHost(items = listOf(item), startIndex = 0, onBack = leave)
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
        // 老用户升级：以前没申请过 ACCESS_MEDIA_LOCATION（以及 Android 10 的删除权限），补申请一次（每个进程最多一次）
        val extrasLauncher = rememberLauncherForActivityResult(
            ActivityResultContracts.RequestMultiplePermissions()
        ) { r -> AppLog.i("[Perm] 补充申请结果：${r.entries.joinToString { "${it.key.substringAfterLast('.')}=${it.value}" }}") }
        LaunchedEffect(Unit) {
            val missing = Permissions.missingExtras(context)
            if (missing.isNotEmpty() && !vm.extrasRequested) {
                vm.extrasRequested = true
                runCatching { extrasLauncher.launch(missing) }
            }
        }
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
        // Uri 列表要整个塞进 binder（EXTRA_STREAM + createChooser 迁移出的 ClipData 各一份，每项约 220B），
        // 超过 1MB 直接 TransactionTooLargeException 崩在主线程：「全选」1.2 万张再分享就是这样。
        if (items.size > SHARE_MAX) {
            toast("一次最多分享 $SHARE_MAX 项（已选 ${items.size} 项）")
            AppLog.w("[Share] 超过上限：${items.size} > $SHARE_MAX")
            return
        }
        val intent = Intent(Intent.ACTION_SEND_MULTIPLE).apply {
            type = "*/*"
            putParcelableArrayListExtra(Intent.EXTRA_STREAM, ArrayList(items.map { it.uri }))
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        runCatching { context.startActivity(Intent.createChooser(intent, "分享 ${items.size} 项")) }
            .onSuccess { AppLog.i("[Share] 分享 ${items.size} 项") }
            .onFailure {
                AppLog.e("[Share] 分享失败：${it.message}")
                toast("分享失败：${it.message ?: it::class.java.simpleName}")
            }
    }

    // 收藏：别的应用的照片要经系统确认框（MediaStore.createFavoriteRequest），确认后才同步到索引
    var pendingFavorite by remember { mutableStateOf<List<MediaItem>?>(null) }
    val favoriteLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.StartIntentSenderForResult()
    ) { result ->
        val items = pendingFavorite.orEmpty()
        pendingFavorite = null
        AppLog.i("[Favorite] 系统确认返回：resultCode=${result.resultCode} 项=${items.size}")
        if (result.resultCode == android.app.Activity.RESULT_OK) {
            vm.applyFavoriteResult(items, true)
            toast("已收藏 ${items.size} 项")
        }
    }

    fun favorite(items: List<MediaItem>) {
        if (items.isEmpty()) return
        vm.toggleFavorite(
            items, true,
            onNeedsRequest = { need ->
                runCatching {
                    val pending = MediaStore.createFavoriteRequest(context.contentResolver, need.map { it.collectionUri() }, true)
                    pendingFavorite = need
                    favoriteLauncher.launch(IntentSenderRequest.Builder(pending.intentSender).build())
                }.onFailure {
                    AppLog.e("[Favorite] 无法发起收藏确认：${it.message}")
                    toast("收藏失败：${it.message}")
                }
            },
            onDone = { n -> toast("已收藏 $n 项") }
        )
    }

    // ---- 隐藏相册：解锁状态放在导航层（查看器盖上来时隐藏页不再被销毁、不用每张都重输 PIN）----
    var hiddenUnlocked by remember { mutableStateOf(false) }
    val hiddenInStack = stack.any { it is Route.Hidden }
    LaunchedEffect(hiddenInStack) { if (!hiddenInStack) hiddenUnlocked = false }
    // 隐藏相册（及从它打开的查看器）在栈里时：最近任务里不留缩略图（API 33+），更早的系统用 FLAG_SECURE
    val activity = context as? android.app.Activity
    DisposableEffect(hiddenInStack, activity) {
        if (hiddenInStack && activity != null) {
            if (Build.VERSION.SDK_INT >= 33) activity.setRecentsScreenshotEnabled(false)
            else activity.window.addFlags(android.view.WindowManager.LayoutParams.FLAG_SECURE)
        }
        onDispose {
            if (hiddenInStack && activity != null) {
                if (Build.VERSION.SDK_INT >= 33) activity.setRecentsScreenshotEnabled(true)
                else activity.window.clearFlags(android.view.WindowManager.LayoutParams.FLAG_SECURE)
            }
        }
    }
    // 退到后台超过 30 秒再回来：重新上锁，并把隐藏相册上面的页面（查看器）全部关掉。
    // 宽限 30 秒是为了分享面板 / 用其他应用打开回来时不用重输
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        var stoppedAt = 0L
        val obs = LifecycleEventObserver { _, e ->
            when (e) {
                Lifecycle.Event.ON_STOP -> stoppedAt = android.os.SystemClock.elapsedRealtime()
                Lifecycle.Event.ON_START -> {
                    val away = if (stoppedAt == 0L) 0L else android.os.SystemClock.elapsedRealtime() - stoppedAt
                    if (hiddenUnlocked && away > HIDDEN_RELOCK_MS) {
                        hiddenUnlocked = false
                        val at = stack.indexOfFirst { it is Route.Hidden }
                        if (at >= 0) while (stack.lastIndex > at) stack.removeAt(stack.lastIndex)
                        AppLog.i("[Hidden] 后台 ${away / 1000}s，已重新上锁")
                    }
                }
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(obs)
        onDispose { lifecycleOwner.lifecycle.removeObserver(obs) }
    }

    BackHandler(enabled = stack.size > 1) {
        stack.removeAt(stack.lastIndex)
        selection.clear()
    }

    val route = stack.last()
    /** 栈顶的查看器（查看器只会在栈顶） */
    val viewerRoute = route as? Route.Viewer
    /** 查看器下面那一页：查看器盖上来时它**保持组合**（搜索词、结果、滚动位置、隐藏相册解锁状态都在） */
    val baseRoute = stack.lastOrNull { it !is Route.Viewer } ?: Route.Home
    // 入场动画结束、完全盖住下面时为 true：被盖住的层用 alpha=0 跳过绘制
    // （Compose/HWUI 不做遮挡剔除，视频/动图/缩放的每一帧都会把下面的网格和模糊栏再合成一遍）
    val viewerSettled = remember { mutableStateOf(false) }
    val baseSettled = remember { mutableStateOf(false) }

    // 首页常驻：查看器/详情页是"盖"在首页上的路由，不再把首页销毁重建。
    // 这样返回时网格的滚动位置、已加载分页、缩略图缓存全都还在，也避免了重建卡顿。
    Box(Modifier.fillMaxSize()) {
        Box(
            Modifier
                .fillMaxSize()
                .graphicsLayer {
                    // 在绘制阶段读：盖上/揭开不触发首页重组。出栈那一帧 stack 已变，首页同帧恢复可见
                    val top = stack.lastOrNull()
                    val base = stack.lastOrNull { it !is Route.Viewer }
                    val coveredByViewer = top is Route.Viewer && viewerSettled.value
                    val coveredByBase = base != null && base !is Route.Home && baseSettled.value
                    alpha = if (coveredByViewer || coveredByBase) 0f else 1f
                }
        ) {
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
                onFavorite = ::favorite,
                timelineGridState = timelineGridState
            )
        }

        // 第一层（详情页）：AnimatedContent 的 targetState 就是组合期由栈推出的 route，不经过任何 LaunchedEffect 副本。
        // （LaunchedEffect 要晚一帧才执行 —— 第一帧画的还是"上一个"覆盖层。）
        // 查看器不在这一层：从搜索/隐藏相册/回收站打开查看器时，这一层的目标不变，页面原样留着。
        Box(
            Modifier
                .fillMaxSize()
                .graphicsLayer { alpha = if (stack.lastOrNull() is Route.Viewer && viewerSettled.value) 0f else 1f }
        ) {
            androidx.compose.animation.AnimatedContent(
                targetState = baseRoute,
                transitionSpec = {
                    // 起始页还在栈里 = 压栈（打开），否则是出栈（返回）
                    val push = stack.any { it === initialState }
                    if (push) {
                        val exit = if (initialState is Route.Home) androidx.compose.animation.ExitTransition.None
                        else androidx.compose.animation.ExitTransition.KeepUntilTransitionsFinished
                        (Motion.detailEnter() togetherWith exit) using null
                    } else {
                        // 返回时要露出来的那页直接在下面，离开的那页画在上面
                        (androidx.compose.animation.EnterTransition.None togetherWith Motion.detailExit()).apply {
                            targetContentZIndex = -1f
                        } using null
                    }
                },
                modifier = Modifier.fillMaxSize(),
                label = "route"
            ) { r ->
                if (r is Route.Home) {
                    // 首页本身在下面常驻；这里只占位（没有 pointerInput，不挡触摸）
                    Box(Modifier.fillMaxSize())
                    return@AnimatedContent
                }
                val settled = transition.currentState == androidx.compose.animation.EnterExitState.Visible &&
                    transition.targetState == androidx.compose.animation.EnterExitState.Visible
                if (r === baseRoute) androidx.compose.runtime.SideEffect { baseSettled.value = settled }
                if (AppLog.verbose) {
                    androidx.compose.runtime.SideEffect { AppLog.d("[Nav] route=${routeTag(route)} base=${routeTag(r)}") }
                }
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
                            unlocked = hiddenUnlocked,
                            onUnlockedChange = { hiddenUnlocked = it },
                            onBack = { stack.removeAt(stack.lastIndex) },
                            onOpen = { list, index -> stack.add(Route.Viewer(list, index, hidden = true)) }
                        )

                        is Route.Viewer, is Route.Home -> Unit
                    }
                }
            }
        }

        // 第二层（查看器）：盖在详情页/首页之上。contentKey 用入栈令牌：同一位置连续打开两张图，必定是全新的查看器实例。
        androidx.compose.animation.AnimatedContent(
            targetState = viewerRoute,
            contentKey = { r -> r?.navToken ?: 0L },
            transitionSpec = {
                if (targetState != null) {
                    (Motion.viewerEnter() togetherWith androidx.compose.animation.ExitTransition.None) using null
                } else {
                    (androidx.compose.animation.EnterTransition.None togetherWith Motion.viewerExit()).apply {
                        targetContentZIndex = -1f
                    } using null
                }
            },
            modifier = Modifier.fillMaxSize(),
            label = "viewer"
        ) { r ->
            if (r == null) {
                // 没有查看器：空占位，不挡触摸
                Box(Modifier.fillMaxSize())
                androidx.compose.runtime.SideEffect { viewerSettled.value = false }
                return@AnimatedContent
            }
            val settled = transition.currentState == androidx.compose.animation.EnterExitState.Visible &&
                transition.targetState == androidx.compose.animation.EnterExitState.Visible
            if (r === viewerRoute) androidx.compose.runtime.SideEffect { viewerSettled.value = settled }
            if (AppLog.verbose) {
                val drawn = routeTag(r)
                androidx.compose.runtime.SideEffect { AppLog.d("[Nav] route=${routeTag(route)} drawn=$drawn") }
            }
            Box(
                Modifier
                    .fillMaxSize()
                    .background(MaterialTheme.colorScheme.background)
                    .pointerInput(Unit) { detectTapGestures { } }
            ) {
                if (r.timelinePosition != null && r.items.isNotEmpty()) {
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
                        onBack = { stack.removeAt(stack.lastIndex) },
                        hidden = r.hidden
                    )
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
    onFavorite: (List<MediaItem>) -> Unit,
    timelineGridState: LazyGridState = rememberLazyGridState()
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val prefs by vm.prefs.collectAsStateWithLifecycle()
    val folders by vm.folders.collectAsStateWithLifecycle()

    var tab by rememberSaveable { mutableIntStateOf(0) }
    var menuOpen by remember { mutableStateOf(false) }
    var showNewAlbum by remember { mutableStateOf(false) }

    androidx.compose.runtime.LaunchedEffect(tab) {
        if (tab == 1 || tab == 2) vm.ensureFoldersLoaded()
    }
    // 多选时按返回 = 退出多选（之前会直接离开应用）
    BackHandler(enabled = selection.active) { selection.clear() }

    val navItems = remember {
        listOf(
            NavSpec("照片", Icons.Outlined.Photo, Icons.Filled.Photo),
            NavSpec("相簿", Icons.Outlined.Collections, Icons.Filled.PhotoAlbum),
            NavSpec("文件夹", Icons.Outlined.Folder, Icons.Filled.Folder),
            NavSpec("音频", Icons.Outlined.MusicNote, Icons.Filled.MusicNote)
        )
    }

    GlassScaffold(
        topBar = {
            androidx.compose.animation.AnimatedContent(
                targetState = selection.active,
                transitionSpec = { Motion.titleSwap(up = targetState) using null },
                label = "homeTopBar"
            ) { selecting ->
                if (selecting) {
                    TopAppBar(
                        colors = glassBarColors(MaterialTheme.colorScheme.surface),
                        navigationIcon = {
                            TextButton(onClick = { selection.clear() }) { Text("取消") }
                        },
                        title = {
                            androidx.compose.animation.AnimatedContent(
                                targetState = selection.count,
                                transitionSpec = {
                                    Motion.titleSwap(up = targetState > initialState) using null
                                },
                                label = "selCount"
                            ) { n -> Text("已选择 $n 项") }
                        },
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
                        colors = glassBarColors(),
                        title = { HomeTitle(vm, tab, folders.size) },
                        actions = {
                            IconButton(onClick = onOpenSearch) {
                                Icon(Icons.Default.Search, contentDescription = "搜索")
                            }
                            Box {
                                IconButton(onClick = { menuOpen = true }) {
                                    Icon(Icons.Default.MoreVert, contentDescription = "更多")
                                }
                                GlassDropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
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
            }
        },
        bottomBar = {
            androidx.compose.animation.AnimatedContent(
                targetState = selection.active,
                transitionSpec = { Motion.barSwap() using null },
                label = "homeBottomBar"
            ) { selecting ->
                if (selecting) {
                    GlassActionBar(
                        listOf(
                            BarAction("分享", Icons.Default.Share) { onShare(selection.items) },
                            BarAction("加入相簿", Icons.Default.PhotoAlbum) { onAddToAlbum(selection.items) },
                            BarAction("收藏", Icons.Default.Star) {
                                onFavorite(selection.items)
                                selection.clear()
                            },
                            BarAction("隐藏", Icons.Default.VisibilityOff) {
                                vm.hideItems(selection.items)
                                Toast.makeText(context, "已隐藏 ${selection.count} 项", Toast.LENGTH_SHORT).show()
                                selection.clear()
                            },
                            BarAction("删除", Icons.Outlined.Delete, destructive = true) { onDelete(selection.items) }
                        )
                    )
                } else {
                    GlassNavBar(
                        items = navItems,
                        selected = tab,
                        onSelect = { tab = it },
                        onReselect = { t ->
                            // 再点一次「照片」回到顶部
                            if (t == 0) scope.launch { timelineGridState.animateScrollToItem(0) }
                        }
                    )
                }
            }
        }
    ) { padding ->
        val partial = Permissions.partial(context)
        val banner = if (partial) 52.dp else 0.dp
        Box(Modifier.fillMaxSize()) {
            androidx.compose.animation.AnimatedContent(
                targetState = tab,
                transitionSpec = { Motion.fadeThrough() using null },
                label = "tab"
            ) { t ->
                when (t) {
                    0 -> TimelineScreen(
                        vm = vm,
                        selection = selection,
                        columns = prefs.gridColumns,
                        onOpen = onOpenViewer,
                        onOpenIndexed = { pos, item, _ -> onOpenViewerIndexed(pos, item) },
                        gridState = timelineGridState,
                        contentPadding = padding.plus(horizontal = 2.dp, top = 2.dp + banner, bottom = 8.dp)
                    )
                    1 -> AlbumsScreen(
                        vm = vm,
                        onOpenFolder = onOpenFolder,
                        onOpenAlbum = onOpenAlbum,
                        onCreateAlbum = { showNewAlbum = true },
                        contentPadding = padding.plus(horizontal = 16.dp, top = 8.dp + banner, bottom = 16.dp)
                    )
                    2 -> FoldersScreen(
                        folders = folders,
                        onOpen = onOpenFolder,
                        contentPadding = padding.plus(top = 4.dp + banner, bottom = 12.dp)
                    )
                    else -> AudioScreen(
                        vm = vm,
                        onOpen = onOpenViewer,
                        contentPadding = padding.plus(top = 4.dp + banner, bottom = 12.dp)
                    )
                }
            }
            if (partial) {
                // 只授权了部分照片：悬浮在顶栏下方的提示胶囊，不再把网格往下挤
                Row(
                    Modifier
                        .align(Alignment.TopCenter)
                        .padding(top = padding.calculateTopPadding() + 6.dp, start = 16.dp, end = 16.dp)
                        .fillMaxWidth()
                        .glassPill(RoundedCornerShape(20.dp))
                        .padding(start = 14.dp, end = 4.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        "当前只授权了部分照片",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier.weight(1f)
                    )
                    TextButton(onClick = onRequestMore) { Text("管理") }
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

/** 首页标题：页签名 + 一行计数（照片页是索引总数）。只有这里读时间流状态，不带动整个首页重组 */
@Composable
private fun HomeTitle(vm: GalleryViewModel, tab: Int, folderCount: Int) {
    val titles = listOf("照片", "相簿", "文件夹", "音频")
    val tl by vm.timelineState.collectAsStateWithLifecycle()
    val albums by vm.albums.collectAsStateWithLifecycle()
    val total = (tl as? TimelineState.Ready)?.layout?.total
    androidx.compose.animation.AnimatedContent(
        targetState = tab,
        transitionSpec = { Motion.titleSwap(up = targetState > initialState) using null },
        label = "homeTitle"
    ) { t ->
        val sub = when (t) {
            0 -> total?.let { "%,d 项".format(it) }
            1 -> "${albums.size} 个相簿 · $folderCount 个文件夹"
            2 -> "$folderCount 个文件夹"
            else -> null
        }
        Column {
            Text(titles.getOrElse(t) { "照片" }, style = MaterialTheme.typography.headlineSmall)
            if (sub != null) {
                Text(
                    sub,
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}

/** 一次分享的上限：Uri 列表走 binder，约 220B/项且写两份，500 项约 220KB，远低于 1MB 的事务上限 */
private const val SHARE_MAX = 500

/** 隐藏相册：退到后台超过这么久再回来就重新上锁 */
private const val HIDDEN_RELOCK_MS = 30_000L

/** 日志用的路由简写：Viewer 只打 index/key/令牌，不把整个列表 toString 出来 */
private fun routeTag(r: Route?): String = when (r) {
    null -> "null"
    is Route.Viewer -> "Viewer(i=${r.index},pos=${r.timelinePosition},key=${r.items.getOrNull(r.index)?.key},n=${r.items.size},tok=${r.navToken % 100000})"
    is Route.AlbumDetail -> "AlbumDetail(${r.id})"
    is Route.FolderDetail -> "FolderDetail(${r.bucketId})"
    else -> r::class.simpleName ?: "?"
}
