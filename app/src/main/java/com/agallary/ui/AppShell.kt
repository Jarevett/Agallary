package com.agallary.ui

import android.app.Activity
import android.content.Intent
import android.content.res.Configuration
import android.os.Build
import android.os.SystemClock
import android.provider.MediaStore
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.core.view.WindowInsetsCompat
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.Settings
import com.agallary.ui.icons.AppIcons
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.agallary.R
import com.agallary.data.Album
import com.agallary.data.AlbumNestingGraph
import com.agallary.data.FolderEntry
import com.agallary.data.MediaItem
import com.agallary.data.TimelineIndexStore
import com.agallary.data.collectionUri
import com.agallary.ui.components.AlbumPickerSheet
import com.agallary.ui.components.BarAction
import com.agallary.ui.components.ConfirmDialog
import com.agallary.ui.components.GlassActionBar
import com.agallary.ui.components.GlassDropdownMenu
import com.agallary.ui.components.GlassNavBar
import com.agallary.ui.components.LibraryRangeSelectButton
import com.agallary.ui.components.NavSpec
import com.agallary.ui.components.RangeSelectButton
import com.agallary.ui.components.TactileIconButton
import com.agallary.ui.screens.AlbumDetailScreen
import com.agallary.ui.screens.AlbumsScreen
import com.agallary.ui.screens.AudioScreen
import com.agallary.ui.screens.BookmarksScreen
import com.agallary.ui.screens.FolderDetailScreen
import com.agallary.ui.screens.HiddenAccessMode
import com.agallary.ui.screens.HiddenScreen
import com.agallary.ui.screens.HistoryScreen
import com.agallary.ui.screens.PermissionScreen
import com.agallary.ui.screens.SearchScreen
import com.agallary.ui.screens.SettingsScreen
import com.agallary.ui.screens.SmartAlbumDetailScreen
import com.agallary.ui.screens.TimelineScreen
import com.agallary.ui.screens.TrashScreen
import com.agallary.ui.screens.VaultPinDialog
import com.agallary.ui.screens.VaultUnlockDialog
import com.agallary.ui.theme.GalleryTokens
import com.agallary.ui.theme.GlassScaffold
import com.agallary.ui.theme.LocalGlass
import com.agallary.ui.theme.LocalPowerSaveDisableHdr
import com.agallary.ui.theme.LocalScreenOccluded
import com.agallary.ui.theme.Motion
import com.agallary.ui.theme.UiFormFactor
import com.agallary.ui.theme.glassBarColors
import com.agallary.ui.theme.glassPill
import com.agallary.ui.theme.immutableListOf
import com.agallary.ui.theme.plus
import com.agallary.ui.theme.rememberUiFormFactor
import com.agallary.ui.theme.tabular
import com.agallary.ui.theme.toImmutableList
import com.agallary.util.AppLog
import com.agallary.util.Permissions
import kotlinx.coroutines.launch

/** 页面栈里的目标。用密封类而不是字符串路由：编译期就能发现漏处理的分支。 */
@Immutable
sealed interface Route {
    @Immutable data object Home : Route
    @Immutable data class AlbumDetail(val id: Long, val name: String) : Route
    @Immutable data class FolderDetail(val bucketId: Long, val name: String) : Route
    @Immutable data class SmartAlbumDetail(val tag: com.agallary.ai.AiTag) : Route
    @Immutable data object Bookmarks : Route
    @Immutable data object History : Route
    @Immutable
    data class Viewer(
        val items: List<MediaItem>,
        val index: Int,
        val albumId: Long? = null,
        val hidden: Boolean = false,
        /** 从「最近删除」打开：查看器内删除走永久删除（需求 #2） */
        val permanentDelete: Boolean = false,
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
    @Immutable
    data class PhotoEditor(
        val item: MediaItem,
        val navToken: Long = System.nanoTime()
    ) : Route
}

@Composable
fun GalleryRoot(vm: GalleryViewModel) {
    val powerSaveSuppressHdr by vm.powerSaveSuppressHdr.collectAsStateWithLifecycle()
    androidx.compose.runtime.CompositionLocalProvider(
        LocalPowerSaveDisableHdr provides powerSaveSuppressHdr
    ) {
        GalleryRootContent(vm)
    }
}

@Composable
private fun GalleryRootContent(vm: GalleryViewModel) {
    val context = LocalContext.current
    var granted by remember { mutableStateOf(Permissions.granted(context)) }

    // 外部「打开方式」进来的文件：直接进查看器，不经过相册首页
    val incoming by vm.incoming.collectAsStateWithLifecycle()
    if (incoming != null) {
        var external by remember(incoming) { mutableStateOf<MediaItem?>(null) }
        LaunchedEffect(incoming) { external = vm.itemForUri(incoming!!) }
        val leave = {
            if (vm.finishOnIncomingBack) (context as? Activity)?.finish()
            vm.clearIncoming()
        }
        val item = external
        // 当从外部「打开方式」进入且返回会直接 finish Activity 时，不注册多余的 BackHandler，
        // 让 Android 13+ 系统原生预测性返回上一应用/桌面动画自然生效。
        BackHandler(enabled = !vm.finishOnIncomingBack && item == null) { leave() }
        if (item != null) {
            var editingExternal by remember(incoming) { mutableStateOf<MediaItem?>(null) }
            var externalEditGen by remember(incoming) { mutableIntStateOf(0) }
            val avVm: com.agallary.av.ui.AppViewModel = androidx.lifecycle.viewmodel.compose.viewModel()
            if (editingExternal != null) {
                com.agallary.editor.PhotoEditorScreen(
                    item = editingExternal!!,
                    onClose = { editingExternal = null },
                    onSaved = { savedUri ->
                        avVm.decodeCache.evictByUri(item.uri)
                        avVm.decodeCache.evictByUri(savedUri)
                        vm.refresh()
                        if (savedUri == item.uri) externalEditGen++
                        editingExternal = null
                    }
                )
            } else {
                androidx.compose.runtime.key(externalEditGen) {
                    AvViewerHost(
                        items = listOf(item),
                        startIndex = 0,
                        onBack = leave,
                        onEditItem = { editingExternal = it },
                        predictiveBackEnabled = !vm.finishOnIncomingBack
                    )
                }
            }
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

    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                val now = Permissions.granted(context)
                if (now != granted) AppLog.i("[Perm] 权限状态变化：$granted -> $now")
                granted = now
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
        LaunchedEffect(Unit) { vm.onPermissionGranted() }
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
    val librarySelection = remember { LibrarySelectionController() }
    val albums by vm.albums.collectAsStateWithLifecycle()

    // 网格滚动位置放在导航层
    val timelineGridState = rememberLazyGridState()
    val albumGridStates = remember { mutableStateMapOf<Long, LazyGridState>() }
    val folderGridStates = remember { mutableStateMapOf<Long, LazyGridState>() }
    val smartAlbumGridStates = remember { mutableStateMapOf<String, LazyGridState>() }
    val bookmarksGridState = rememberLazyGridState()
    val searchGridState = rememberLazyGridState()
    val trashGridState = rememberLazyGridState()
    val extrasGridState = rememberLazyGridState()

    var albumPickerItems by remember { mutableStateOf<List<MediaItem>?>(null) }
    var confirmDelete by remember { mutableStateOf<List<MediaItem>?>(null) }
    var confirmLibraryDelete by remember { mutableStateOf<List<MediaItem>?>(null) }
    var confirmDissolveAlbums by remember { mutableStateOf<List<Album>?>(null) }
    var nestPickerSource by remember { mutableStateOf<Pair<List<Album>, List<FolderEntry>>?>(null) }
    var renamingSelectedAlbum by remember { mutableStateOf<Album?>(null) }

    // 隐藏加密流程状态（需求 #13）
    var pendingHideItems by remember { mutableStateOf<List<MediaItem>?>(null) }
    var showSetPinForHide by remember { mutableStateOf(false) }
    var showUnlockForHide by remember { mutableStateOf(false) }
    var pendingVaultPrepared by remember { mutableStateOf<GalleryViewModel.PreparedHide?>(null) }
    // 从「最近删除」查看器单张恢复（R3-3）
    var pendingViewerTrashRestore by remember { mutableStateOf<MediaItem?>(null) }
    var pendingDeleteStoreItems by remember { mutableStateOf<List<MediaItem>>(emptyList()) }

    fun toast(text: String) = Toast.makeText(context, text, Toast.LENGTH_SHORT).show()

    val viewerTrashRestoreLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.StartIntentSenderForResult()
    ) { result ->
        val item = pendingViewerTrashRestore
        pendingViewerTrashRestore = null
        AppLog.i("[Trash] 查看器单张恢复结果：resultCode=${result.resultCode} key=${item?.key}")
        if (result.resultCode == Activity.RESULT_OK && item != null) {
            vm.markTrashRemoved(listOf(item), "viewer-restore")
            if (stack.lastOrNull() is Route.Viewer) stack.removeAt(stack.lastIndex)
            toast(context.getString(R.string.toast_restored_to_timeline))
        } else {
            vm.refreshTrash("viewer-restore-cancel")
        }
    }

    fun requestRestoreFromTrash(item: MediaItem) {
        if (Build.VERSION.SDK_INT < 30) return
        scope.launch {
            val (alive, gone) = vm.filterAliveTrashItems(listOf(item))
            if (gone.isNotEmpty()) vm.markTrashRemoved(gone, "viewer-restore-gone")
            val target = alive.firstOrNull()
            if (target == null) {
                if (stack.lastOrNull() is Route.Viewer) stack.removeAt(stack.lastIndex)
                toast(context.getString(R.string.toast_file_already_deleted))
                return@launch
            }
            runCatching {
                val pending = MediaStore.createTrashRequest(
                    context.contentResolver,
                    listOf(target.collectionUri()),
                    false
                )
                pendingViewerTrashRestore = target
                viewerTrashRestoreLauncher.launch(IntentSenderRequest.Builder(pending.intentSender).build())
                AppLog.i("[Trash] 查看器发起单张恢复：${target.name}")
            }.onFailure {
                pendingViewerTrashRestore = null
                AppLog.e("[Trash] 查看器恢复失败：${it.message}")
                toast(context.getString(R.string.toast_restore_failed, it.message.orEmpty()))
            }
        }
    }

    fun restoreHiddenItem(item: MediaItem) {
        scope.launch {
            toast(context.getString(R.string.toast_decrypting_restoring))
            val n = vm.unhideVaultItems(listOf(item))
            vm.notifyHiddenChanged()
            if (n > 0) {
                if (stack.lastOrNull() is Route.Viewer) stack.removeAt(stack.lastIndex)
                toast(context.getString(R.string.toast_decrypted_restored))
            } else {
                toast(context.getString(R.string.toast_restore_failed_short))
            }
        }
    }

    val deleteLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.StartIntentSenderForResult()
    ) { result ->
        val pending = pendingDeleteStoreItems
        pendingDeleteStoreItems = emptyList()
        val ok = result.resultCode == Activity.RESULT_OK
        AppLog.i("[Delete] 系统确认返回：resultCode=${result.resultCode} ok=$ok count=${pending.size}")
        if (ok) {
            selection.clear()
            librarySelection.clear()
            if (pending.isNotEmpty()) {
                vm.onMediaDeleted(pending, "grid-delete")
            } else {
                vm.refresh()
            }
        }
    }

    val vaultDeleteLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.StartIntentSenderForResult()
    ) { result ->
        val prepared = pendingVaultPrepared
        pendingVaultPrepared = null
        if (prepared == null) return@rememberLauncherForActivityResult
        val ok = result.resultCode == Activity.RESULT_OK
        AppLog.i("[Vault] 移入私有库删除原文件确认返回：resultCode=${result.resultCode} ok=$ok")
        scope.launch {
            val committed = vm.commitHideToVault(prepared, mediaStoreDeleted = ok)
            selection.clear()
            librarySelection.clear()
            if (ok) {
                if (stack.lastOrNull() is Route.Viewer) stack.removeAt(stack.lastIndex)
                toast(context.getString(R.string.toast_hidden_count, committed))
            } else {
                toast(
                    if (committed > 0) context.getString(R.string.toast_hidden_partial, committed)
                    else context.getString(R.string.toast_hide_cancelled)
                )
            }
        }
    }

    fun executeHideToVault(items: List<MediaItem>) {
        if (items.isEmpty()) return
        scope.launch {
            toast(context.getString(R.string.toast_encrypting_hiding))
            val prepared = vm.prepareHideToVault(items)
            if (prepared.localVaultIds.isEmpty() && prepared.mediaVaultIds.isEmpty()) {
                toast(context.getString(R.string.toast_hide_failed))
                return@launch
            }
            if (prepared.mediaItems.isEmpty()) {
                val n = vm.commitHideToVault(prepared, mediaStoreDeleted = true)
                selection.clear()
                librarySelection.clear()
                if (stack.lastOrNull() is Route.Viewer) stack.removeAt(stack.lastIndex)
                toast(context.getString(R.string.toast_hidden_count, n))
            } else if (Build.VERSION.SDK_INT >= 30) {
                runCatching {
                    val pending = MediaStore.createDeleteRequest(
                        context.contentResolver,
                        prepared.mediaItems.map { it.collectionUri() }
                    )
                    pendingVaultPrepared = prepared
                    vaultDeleteLauncher.launch(IntentSenderRequest.Builder(pending.intentSender).build())
                }.onFailure {
                    AppLog.e("[Vault] 发起原文件删除确认失败，回滚密文：${it.message}")
                    vm.commitHideToVault(prepared, mediaStoreDeleted = false)
                    toast(context.getString(R.string.toast_remove_original_failed, it.message.orEmpty()))
                }
            } else {
                val n = vm.deleteAndCommitHideApi29(prepared)
                selection.clear()
                librarySelection.clear()
                if (stack.lastOrNull() is Route.Viewer) stack.removeAt(stack.lastIndex)
                toast(context.getString(R.string.toast_hidden_count, n))
            }
        }
    }

    fun requestHide(items: List<MediaItem>) {
        if (items.isEmpty()) return
        scope.launch {
            when {
                vm.isVaultUnlocked -> executeHideToVault(items)
                !vm.isVaultPinSet() -> {
                    pendingHideItems = items
                    showSetPinForHide = true
                }
                else -> {
                    pendingHideItems = items
                    showUnlockForHide = true
                }
            }
        }
    }

    fun performDelete(items: List<MediaItem>) {
        if (items.isEmpty()) return
        val (localItems, storeItems) = items.partition { it.volume == TimelineIndexStore.LOCAL_VOLUME }
        AppLog.i("[Delete] 确认删除 count=${items.size} local=${localItems.size} store=${storeItems.size}")
        if (localItems.isNotEmpty()) {
            vm.deleteDirect(localItems) { n ->
                AppLog.i("[Delete] 本地直删完成 deleted=$n")
                if (storeItems.isEmpty()) {
                    toast(context.getString(R.string.toast_deleted_count, n))
                    selection.clear()
                    librarySelection.clear()
                }
            }
        }
        if (storeItems.isEmpty()) return
        if (Build.VERSION.SDK_INT >= 30) {
            runCatching {
                val pending = MediaStore.createTrashRequest(
                    context.contentResolver,
                    storeItems.map { it.collectionUri() },
                    true
                )
                pendingDeleteStoreItems = storeItems
                deleteLauncher.launch(IntentSenderRequest.Builder(pending.intentSender).build())
                AppLog.i("[Delete] 发起系统删除确认：${storeItems.size} 项")
            }.onFailure {
                pendingDeleteStoreItems = emptyList()
                AppLog.e("[Delete] 无法发起删除确认：${it.message}")
                toast(context.getString(R.string.toast_delete_failed, it.message.orEmpty()))
            }
        } else {
            vm.deleteDirect(storeItems) { n ->
                toast(context.getString(R.string.toast_deleted_count, n))
                selection.clear()
                librarySelection.clear()
            }
        }
    }

    fun share(items: List<MediaItem>) {
        if (items.isEmpty()) return
        if (items.size > SHARE_MAX) {
            toast(context.getString(R.string.toast_share_max, SHARE_MAX, items.size))
            AppLog.w("[Share] 超过上限：${items.size} > $SHARE_MAX")
            return
        }
        val intent = Intent(Intent.ACTION_SEND_MULTIPLE).apply {
            type = "*/*"
            putParcelableArrayListExtra(Intent.EXTRA_STREAM, ArrayList(items.map { it.uri }))
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        runCatching { context.startActivity(Intent.createChooser(intent, context.getString(R.string.chooser_share_items, items.size))) }
            .onSuccess { AppLog.i("[Share] 分享 ${items.size} 项") }
            .onFailure {
                AppLog.e("[Share] 分享失败：${it.message}")
                toast(context.getString(R.string.toast_share_failed, it.message ?: it::class.java.simpleName))
            }
    }

    fun bookmark(items: List<MediaItem>) {
        if (items.isEmpty()) return
        vm.addBookmarks(items) { n ->
            toast(context.getString(R.string.toast_bookmarked_count, n))
        }
    }

    // ---- 隐藏媒体：解锁模式放在导航层（LOCKED / REAL / DECOY，R3-9 输错 PIN 进入诱饵模式）----
    var hiddenMode by remember { mutableStateOf(HiddenAccessMode.LOCKED) }
    val hiddenInStack = stack.any { it is Route.Hidden }
    var wasHiddenInStack by remember { mutableStateOf(false) }
    LaunchedEffect(hiddenInStack) {
        if (wasHiddenInStack && !hiddenInStack) {
            hiddenMode = HiddenAccessMode.LOCKED
            vm.lockVault()
        }
        wasHiddenInStack = hiddenInStack
    }

    // 隐藏媒体（及从它打开的查看器）在栈里时：最近任务里不留缩略图（API 33+），更早的系统用 FLAG_SECURE
    val activity = context as? Activity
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

    // 退到后台超过 30 秒再回来：重新上锁、清空临时解密缓存并关闭隐藏媒体上的查看器
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        var stoppedAt = 0L
        val obs = LifecycleEventObserver { _, e ->
            when (e) {
                Lifecycle.Event.ON_STOP -> stoppedAt = SystemClock.elapsedRealtime()
                Lifecycle.Event.ON_START -> {
                    val away = if (stoppedAt == 0L) 0L else SystemClock.elapsedRealtime() - stoppedAt
                    if ((hiddenMode != HiddenAccessMode.LOCKED || vm.isVaultUnlocked) && away > HIDDEN_RELOCK_MS) {
                        hiddenMode = HiddenAccessMode.LOCKED
                        vm.lockVault()
                        val at = stack.indexOfFirst { it is Route.Hidden }
                        if (at >= 0) while (stack.lastIndex > at) stack.removeAt(stack.lastIndex)
                        AppLog.i("[Hidden] 后台 ${away / 1000}s，已重新上锁并清空解密缓存")
                    }
                }
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(obs)
        onDispose { lifecycleOwner.lifecycle.removeObserver(obs) }
    }

    val route = stack.last()
    val editorRoute = route as? Route.PhotoEditor
    val viewerRoute = when (route) {
        is Route.Viewer -> route
        is Route.PhotoEditor -> stack.lastOrNull { it is Route.Viewer } as? Route.Viewer
        else -> null
    }
    val baseRoute = stack.lastOrNull { it !is Route.Viewer && it !is Route.PhotoEditor } ?: Route.Home
    val baseRouteCount = stack.count { it !is Route.Viewer && it !is Route.PhotoEditor }
    val previousBaseIsHome = baseRouteCount <= 2

    var detailBackProgress by remember { mutableFloatStateOf(0f) }
    var viewerBackProgress by remember { mutableFloatStateOf(0f) }
    LaunchedEffect(baseRoute) { detailBackProgress = 0f }
    LaunchedEffect(viewerRoute?.navToken) { viewerBackProgress = 0f }

    // 安全兜底：各层（详情页 / 查看器 / 编辑器）均自带返回处理器；
    // 根节点 Home（stack.size == 1 且无多选/弹窗）绝不启用任何 BackHandler/PredictiveBackHandler，
    // 确保 Android 13+ 系统原生预测性返回桌面动画无缝生效。
    BackHandler(enabled = stack.size > 1 && baseRoute is Route.Home && viewerRoute == null && editorRoute == null) {
        val popped = stack.removeAt(stack.lastIndex)
        if (popped is Route.Viewer && popped.permanentDelete) {
            vm.refreshTrash("viewer-sys-back")
        }
        selection.clear()
    }

    val hasRootModalOverlay = albumPickerItems != null ||
        confirmDelete != null ||
        confirmLibraryDelete != null ||
        confirmDissolveAlbums != null ||
        nestPickerSource != null ||
        renamingSelectedAlbum != null ||
        showSetPinForHide ||
        showUnlockForHide
    val isRootPassthrough = com.agallary.ui.components.PredictiveBackPolicy.isRootBackToHomePassthrough(
        sdkInt = Build.VERSION.SDK_INT,
        stackDepth = stack.size,
        hasActiveSelection = selection.active || librarySelection.active,
        hasActiveOverlay = hasRootModalOverlay
    )
    LaunchedEffect(route, stack.size, isRootPassthrough) {
        AppLog.i(
            "[PredictiveBack] route=${routeTag(route)} depth=${stack.size} " +
                "rootPassthrough=$isRootPassthrough " +
                "mode=${com.agallary.ui.components.PredictiveBackPolicy.capability(Build.VERSION.SDK_INT).mode.name}"
        )
    }

    val formFactor = rememberUiFormFactor()
    ImmersiveMode(
        enabled = formFactor.hideHomeStatusBar && baseRoute is Route.Home,
        types = WindowInsetsCompat.Type.statusBars()
    )
    val avVm: com.agallary.av.ui.AppViewModel = androidx.lifecycle.viewmodel.compose.viewModel()
    // 1.6.1 Req #1/#2/#7：按目标路由实例/令牌绑定 settled 状态，彻底杜绝返回 Home 后再次 push
    // Settings / Album / Hidden 时沿用上一页的 stale settled=true 导致首帧 Home 与新页同时 alpha=0 闪黑！
    val settledViewerToken = remember { mutableLongStateOf(0L) }
    val settledBaseRoute = remember { mutableStateOf<Route?>(null) }
    LaunchedEffect(route) {
        AppLog.i("[Nav] active=${routeTag(route)} depth=${stack.size}")
    }

    val reduceMotion = LocalGlass.current.reduceMotion
    val coveredByEditor = editorRoute != null
    val viewerRevealing = viewerBackProgress > com.agallary.ui.components.PredictiveBackTransform.ACTIVE_EPSILON
    val detailRevealingHome = previousBaseIsHome &&
        detailBackProgress > com.agallary.ui.components.PredictiveBackTransform.ACTIVE_EPSILON
    val coveredByViewer = coveredByEditor || (viewerRoute != null && settledViewerToken.longValue == viewerRoute.navToken)
    val coveredByBase = baseRoute !is Route.Home && settledBaseRoute.value === baseRoute

    val hideHomeLayer = (coveredByViewer && !(viewerRevealing && baseRoute is Route.Home)) ||
        (coveredByBase && !detailRevealingHome)
    val homeTargetScale = when {
        viewerRevealing && baseRoute is Route.Home -> com.agallary.ui.components.PredictiveBackPolicy.underlyingRevealScale(
            progress = viewerBackProgress,
            style = com.agallary.ui.components.PredictiveBackStyle.VIEWER,
            reduceMotion = reduceMotion
        )
        detailRevealingHome -> com.agallary.ui.components.PredictiveBackPolicy.underlyingRevealScale(
            progress = detailBackProgress,
            style = com.agallary.ui.components.PredictiveBackStyle.SUB_SCREEN,
            reduceMotion = reduceMotion
        )
        else -> 1f
    }
    val homeRevealScale by androidx.compose.animation.core.animateFloatAsState(
        targetValue = homeTargetScale,
        animationSpec = Motion.standard(if (reduceMotion) Motion.REDUCE else 160),
        label = "homePredictiveRevealScale"
    )

    val hideDetailLayer = coveredByViewer && !(viewerRevealing && baseRoute !is Route.Home)
    val detailTargetScale = if (viewerRevealing && baseRoute !is Route.Home) {
        com.agallary.ui.components.PredictiveBackPolicy.underlyingRevealScale(
            progress = viewerBackProgress,
            style = com.agallary.ui.components.PredictiveBackStyle.VIEWER,
            reduceMotion = reduceMotion
        )
    } else {
        1f
    }
    val detailRevealScale by androidx.compose.animation.core.animateFloatAsState(
        targetValue = detailTargetScale,
        animationSpec = Motion.standard(if (reduceMotion) Motion.REDUCE else 160),
        label = "detailPredictiveRevealScale"
    )

    Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
        Box(
            Modifier
                .fillMaxSize()
                .graphicsLayer {
                    alpha = if (hideHomeLayer) 0f else 1f
                    if (homeRevealScale < 0.999f) {
                        scaleX = homeRevealScale
                        scaleY = homeRevealScale
                    }
                }
        ) {
            androidx.compose.runtime.CompositionLocalProvider(
                // 详情页（如设置页/相册详情）一推入即卸下底层 Home 的实时 Haze FBO，避免转场期间双层全屏模糊叠算
                LocalScreenOccluded provides (coveredByViewer || baseRoute !is Route.Home)
            ) {
            val onHomeOpenViewer = remember(stack) { { list: List<MediaItem>, index: Int -> stack.add(Route.Viewer(list, index)); Unit } }
            val onHomeOpenViewerIndexed = remember(stack) { { pos: Int, item: MediaItem -> stack.add(Route.Viewer(listOf(item), 0, timelinePosition = pos)); Unit } }
            val onHomeOpenAlbum = remember(stack) { { a: Album -> stack.add(Route.AlbumDetail(a.id, a.name)); Unit } }
            val onHomeOpenFolder = remember(stack) { { f: com.agallary.data.FolderEntry -> stack.add(Route.FolderDetail(f.bucketId, f.name)); Unit } }
            val onHomeOpenSmartAlbum = remember(stack) { { s: SmartAlbumEntry -> stack.add(Route.SmartAlbumDetail(s.tag)); Unit } }
            val onHomeOpenBookmarks = remember(stack) { { stack.add(Route.Bookmarks); Unit } }
            val onHomeOpenHistory = remember(stack) { { stack.add(Route.History); Unit } }
            val onHomeOpenSearch = remember(stack) { { stack.add(Route.Search); Unit } }
            val onHomeOpenSettings = remember(stack) { { stack.add(Route.Settings); Unit } }
            val onHomeOpenTrash = remember(stack) { { stack.add(Route.Trash); Unit } }
            val onHomeOpenHidden = remember(stack) { { stack.add(Route.Hidden); Unit } }
            val onHomeDelete = remember { { list: List<MediaItem> -> confirmDelete = list } }
            val onHomeAddToAlbum = remember { { list: List<MediaItem> -> albumPickerItems = list } }
            HomeScaffold(
                vm = vm,
                selection = selection,
                librarySelection = librarySelection,
                onRequestMore = onRequestMore,
                onOpenViewer = onHomeOpenViewer,
                onOpenViewerIndexed = onHomeOpenViewerIndexed,
                onOpenAlbum = onHomeOpenAlbum,
                onOpenFolder = onHomeOpenFolder,
                onOpenSmartAlbum = onHomeOpenSmartAlbum,
                onOpenBookmarks = onHomeOpenBookmarks,
                onOpenHistory = onHomeOpenHistory,
                onOpenSearch = onHomeOpenSearch,
                onOpenSettings = onHomeOpenSettings,
                onOpenTrash = onHomeOpenTrash,
                onOpenHidden = onHomeOpenHidden,
                onShare = ::share,
                onDelete = onHomeDelete,
                onAddToAlbum = onHomeAddToAlbum,
                onBookmark = ::bookmark,
                onHide = ::requestHide,
                onLibraryDeleteMedia = { mediaList ->
                    if (mediaList.isEmpty()) toast(context.getString(R.string.toast_selected_libraries_empty))
                    else confirmLibraryDelete = mediaList
                },
                onLibraryDissolveAlbums = { selectedAlbums ->
                    if (selectedAlbums.isNotEmpty()) confirmDissolveAlbums = selectedAlbums
                },
                onLibraryNestIntoAlbum = { selectedAlbums, selectedFolders ->
                    nestPickerSource = selectedAlbums to selectedFolders
                },
                onLibraryRenameAlbum = { album -> renamingSelectedAlbum = album },
                timelineGridState = timelineGridState,
                isViewerOpen = viewerRoute != null || editorRoute != null
            )
            }
        }

        // 第一层（详情页）
        Box(
            Modifier
                .fillMaxSize()
                .graphicsLayer {
                    alpha = if (hideDetailLayer) 0f else 1f
                    if (detailRevealScale < 0.999f) {
                        scaleX = detailRevealScale
                        scaleY = detailRevealScale
                    }
                }
        ) {
            androidx.compose.runtime.CompositionLocalProvider(
                LocalScreenOccluded provides coveredByViewer
            ) {
            androidx.compose.animation.AnimatedContent(
                targetState = baseRoute,
                transitionSpec = {
                    val push = stack.any { it === initialState }
                    if (push) {
                        val exit = if (initialState is Route.Home) androidx.compose.animation.ExitTransition.None
                        else androidx.compose.animation.ExitTransition.KeepUntilTransitionsFinished
                        (Motion.detailEnter() togetherWith exit) using null
                    } else {
                        (androidx.compose.animation.EnterTransition.None togetherWith Motion.detailExit()).apply {
                            targetContentZIndex = -1f
                        } using null
                    }
                },
                modifier = Modifier.fillMaxSize(),
                label = "route"
            ) { r ->
                if (r is Route.Home) {
                    Box(Modifier.fillMaxSize())
                    if (baseRoute is Route.Home) {
                        androidx.compose.runtime.SideEffect { settledBaseRoute.value = null }
                    }
                    return@AnimatedContent
                }
                val settled = transition.currentState == androidx.compose.animation.EnterExitState.Visible &&
                    transition.targetState == androidx.compose.animation.EnterExitState.Visible
                if (r === baseRoute) {
                    androidx.compose.runtime.SideEffect {
                        settledBaseRoute.value = if (settled) r else null
                    }
                }
                if (AppLog.verbose) {
                    androidx.compose.runtime.SideEffect { AppLog.d("[Nav] route=${routeTag(route)} base=${routeTag(r)}") }
                }
                val popDetailRoute = {
                    val idx = stack.indexOfLast { it === r }
                    if (idx > 0) {
                        stack.removeAt(idx)
                    } else if (stack.size > 1) {
                        stack.removeAt(stack.lastIndex)
                    }
                    selection.clear()
                }
                val isActiveSubScreen = r === baseRoute && viewerRoute == null && editorRoute == null
                com.agallary.ui.components.PredictiveBackContainer(
                    enabled = isActiveSubScreen && !selection.active,
                    onBack = popDetailRoute,
                    tag = "SubScreen(${routeTag(r)})",
                    style = com.agallary.ui.components.PredictiveBackStyle.SUB_SCREEN,
                    drawBackdropScrim = true,
                    scrimBaseColor = Color.Black,
                    onProgressChange = { p -> if (r === baseRoute) detailBackProgress = p }
                ) {
                Box(
                    Modifier
                        .fillMaxSize()
                        .background(MaterialTheme.colorScheme.background)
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
                            onOpenAlbum = { subId, subName -> stack.add(Route.AlbumDetail(subId, subName)) },
                            onOpenFolder = { bucketId, folderName -> stack.add(Route.FolderDetail(bucketId, folderName)) },
                            onShare = ::share,
                            onDelete = { confirmDelete = it },
                            onAddToAlbum = { albumPickerItems = it },
                            onRemoveFromAlbum = { vm.removeFromAlbum(r.id, it); selection.clear(); toast(context.getString(R.string.toast_removed_from_library)) },
                            onSetCover = { vm.setAlbumCover(r.id, it); toast(context.getString(R.string.toast_set_as_cover)) },
                            onBookmark = ::bookmark,
                            onHide = ::requestHide,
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
                            onBookmark = ::bookmark,
                            onHide = ::requestHide,
                            gridState = folderGridStates.getOrPut(r.bucketId) { LazyGridState() }
                        )

                        is Route.SmartAlbumDetail -> SmartAlbumDetailScreen(
                            vm = vm,
                            tag = r.tag,
                            selection = selection,
                            onBack = { stack.removeAt(stack.lastIndex); selection.clear() },
                            onOpen = { list, index -> stack.add(Route.Viewer(list, index)) },
                            onShare = ::share,
                            onDelete = { confirmDelete = it },
                            onAddToAlbum = { albumPickerItems = it },
                            onBookmark = ::bookmark,
                            onHide = ::requestHide,
                            gridState = smartAlbumGridStates.getOrPut(r.tag.id) { LazyGridState() }
                        )

                        is Route.Bookmarks -> BookmarksScreen(
                            vm = vm,
                            selection = selection,
                            onBack = { stack.removeAt(stack.lastIndex); selection.clear() },
                            onOpen = { list, index -> stack.add(Route.Viewer(list, index)) },
                            onShare = ::share,
                            onAddToAlbum = { albumPickerItems = it },
                            onHide = ::requestHide,
                            gridState = bookmarksGridState
                        )

                        is Route.History -> HistoryScreen(
                            vm = vm,
                            onBack = { stack.removeAt(stack.lastIndex) },
                            onOpen = { list, index -> stack.add(Route.Viewer(list, index)) }
                        )

                        is Route.Search -> SearchScreen(
                            vm = vm,
                            gridState = searchGridState,
                            selection = selection,
                            onBack = { stack.removeAt(stack.lastIndex); selection.clear() },
                            onOpen = { list, index -> stack.add(Route.Viewer(list, index)) },
                            onShare = ::share,
                            onDelete = { confirmDelete = it },
                            onAddToAlbum = { albumPickerItems = it },
                            onBookmark = ::bookmark,
                            onHide = ::requestHide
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
                            onOpen = { list, index -> stack.add(Route.Viewer(list, index, permanentDelete = true)) }
                        )

                        is Route.ScanExtras -> com.agallary.ui.screens.ScanExtrasScreen(
                            vm = vm,
                            gridState = extrasGridState,
                            onBack = { stack.removeAt(stack.lastIndex) },
                            onOpen = { list, index -> stack.add(Route.Viewer(list, index)) }
                        )

                        is Route.Hidden -> HiddenScreen(
                            vm = vm,
                            mode = hiddenMode,
                            onModeChange = { hiddenMode = it },
                            onBack = { stack.removeAt(stack.lastIndex) },
                            onOpen = { list, index -> stack.add(Route.Viewer(list, index, hidden = true)) }
                        )

                        is Route.Viewer, is Route.Home, is Route.PhotoEditor -> Unit
                    }
                }
                }
            }
            }
        }

        // 第二层（查看器）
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
                Box(Modifier.fillMaxSize())
                if (viewerRoute == null) {
                    androidx.compose.runtime.SideEffect { settledViewerToken.longValue = 0L }
                }
                return@AnimatedContent
            }
            val settled = transition.currentState == androidx.compose.animation.EnterExitState.Visible &&
                transition.targetState == androidx.compose.animation.EnterExitState.Visible
            if (r === viewerRoute) {
                androidx.compose.runtime.SideEffect {
                    settledViewerToken.longValue = if (settled) r.navToken else 0L
                }
            }
            if (AppLog.verbose) {
                val drawn = routeTag(r)
                androidx.compose.runtime.SideEffect { AppLog.d("[Nav] route=${routeTag(route)} drawn=$drawn") }
            }
            val viewerContainerBg = if (r.items.getOrNull(r.index)?.isVideo == true) {
                Color.Black
            } else {
                MaterialTheme.colorScheme.background
            }
            Box(
                Modifier
                    .fillMaxSize()
                    .then(if (viewerRevealing) Modifier else Modifier.background(viewerContainerBg))
                    .pointerInput(Unit) { detectTapGestures { } }
            ) {
                var deleteInFlight by remember(r.navToken) { mutableStateOf(false) }
                var revealReady by remember(r.navToken) { mutableStateOf(false) }
                var backRequested by remember(r.navToken) { mutableStateOf(false) }
                val popViewerRoute = {
                    val idx = stack.indexOfLast { it === r }
                    if (idx >= 0) {
                        stack.removeAt(idx)
                        if (r.permanentDelete) vm.refreshTrash("viewer-back")
                    }
                }
                LaunchedEffect(r.navToken, backRequested) {
                    if (backRequested && deleteInFlight && !revealReady) {
                        kotlinx.coroutines.delay(900L)
                        popViewerRoute()
                    }
                }
                val viewerOnBack: () -> Unit = {
                    if (deleteInFlight && !revealReady) {
                        backRequested = true
                    } else {
                        popViewerRoute()
                    }
                }
                val viewerPredictiveEnabled = r === viewerRoute && editorRoute == null
                val viewerPredictiveProgressCb: (Float) -> Unit = { p ->
                    if (r === viewerRoute) viewerBackProgress = p
                }
                if (r.timelinePosition != null && r.items.isNotEmpty()) {
                    IndexedViewerHost(
                        start = r.items[0],
                        startPosition = r.timelinePosition,
                        loadWindow = vm::timelineWindow,
                        positionOf = vm::timelinePositionOf,
                        count = vm::timelineCount,
                        onBack = viewerOnBack,
                        onAddToLibrary = { albumPickerItems = listOf(it) },
                        onHideItem = { requestHide(listOf(it)) },
                        onDeletedItem = { item ->
                            deleteInFlight = true
                            revealReady = false
                            vm.onMediaDeleted(listOf(item), "viewer-indexed") {
                                revealReady = true
                                if (backRequested) popViewerRoute()
                            }
                        },
                        onEditItem = { item -> stack.add(Route.PhotoEditor(item)) },
                        onAiTagsUpdated = { _, _ -> vm.notifyAiTagsUpdated() },
                        predictiveBackEnabled = viewerPredictiveEnabled,
                        onPredictiveBackProgress = viewerPredictiveProgressCb
                    )
                } else {
                    AvViewerHost(
                        items = r.items,
                        startIndex = r.index,
                        onBack = viewerOnBack,
                        hidden = r.hidden,
                        permanentDelete = r.permanentDelete,
                        onAddToLibrary = if (r.hidden || r.permanentDelete) null else { item -> albumPickerItems = listOf(item) },
                        onHideItem = if (r.hidden || r.permanentDelete) null else { item -> requestHide(listOf(item)) },
                        onRestoreItem = when {
                            r.permanentDelete -> { item -> requestRestoreFromTrash(item) }
                            r.hidden -> { item -> restoreHiddenItem(item) }
                            else -> null
                        },
                        onDeletedItem = if (r.permanentDelete) {
                            { item -> vm.markTrashRemoved(listOf(item), "viewer-perm-delete") }
                        } else {
                            { item ->
                                deleteInFlight = true
                                revealReady = false
                                vm.onMediaDeleted(listOf(item), "viewer") {
                                    revealReady = true
                                    if (backRequested) popViewerRoute()
                                }
                            }
                        },
                        resolveMediaUri = if (r.hidden) { item -> vm.decryptHiddenForPreview(item) } else null,
                        onReleaseMediaUri = if (r.hidden) { uri -> vm.releaseHiddenPreview(uri) } else null,
                        onEditItem = if (r.hidden || r.permanentDelete) null else { item -> stack.add(Route.PhotoEditor(item)) },
                        onAiTagsUpdated = if (r.hidden || r.permanentDelete) null else { _, _ -> vm.notifyAiTagsUpdated() },
                        predictiveBackEnabled = viewerPredictiveEnabled,
                        onPredictiveBackProgress = viewerPredictiveProgressCb
                    )
                }
            }
        }

        // 第三层（内置图片编辑器，2.3.0）
        androidx.compose.animation.AnimatedContent(
            targetState = editorRoute,
            contentKey = { r -> r?.navToken ?: 0L },
            transitionSpec = {
                if (targetState != null) {
                    (Motion.detailEnter() togetherWith androidx.compose.animation.ExitTransition.None) using null
                } else {
                    (androidx.compose.animation.EnterTransition.None togetherWith Motion.detailExit()).apply {
                        targetContentZIndex = -1f
                    } using null
                }
            },
            modifier = Modifier.fillMaxSize(),
            label = "photoEditor"
        ) { r ->
            if (r == null) {
                Box(Modifier.fillMaxSize())
                return@AnimatedContent
            }
            val popEditorRoute = {
                val idx = stack.indexOfLast { it === r }
                if (idx >= 0) stack.removeAt(idx)
            }
            Box(
                Modifier
                    .fillMaxSize()
                    .background(MaterialTheme.colorScheme.background)
                    .pointerInput(Unit) { detectTapGestures { } }
            ) {
                com.agallary.editor.PhotoEditorScreen(
                    item = r.item,
                    onClose = { popEditorRoute() },
                    onSaved = { savedUri ->
                        avVm.decodeCache.evictByUri(r.item.uri)
                        avVm.decodeCache.evictByUri(savedUri)
                        vm.refresh()
                        if (savedUri == r.item.uri) {
                            val vIdx = stack.indexOfLast { it is Route.Viewer }
                            if (vIdx >= 0) {
                                val v = stack[vIdx] as Route.Viewer
                                stack[vIdx] = if (v.timelinePosition != null) {
                                    v.copy(items = listOf(r.item), index = 0, navToken = System.nanoTime())
                                } else {
                                    val targetIdx = v.items.indexOfFirst { it.key == r.item.key }.takeIf { it >= 0 } ?: v.index
                                    v.copy(index = targetIdx, navToken = System.nanoTime())
                                }
                            }
                        }
                        popEditorRoute()
                    }
                )
            }
        }
    }

    albumPickerItems?.let { items ->
        val stableAlbums = remember(albums) { albums.toImmutableList() }
        AlbumPickerSheet(
            albums = stableAlbums,
            onPick = { album ->
                vm.addToAlbum(album.id, items)
                toast(context.getString(R.string.toast_added_to_library, album.name))
                selection.clear()
                albumPickerItems = null
            },
            onCreate = { name ->
                vm.createAlbum(name) { newId ->
                    vm.addToAlbum(newId, items)
                    toast(context.getString(R.string.toast_added_to_library, name))
                    selection.clear()
                }
                albumPickerItems = null
            },
            onDismiss = { albumPickerItems = null }
        )
    }

    confirmDelete?.let { items ->
        ConfirmDialog(
            title = stringResource(R.string.dialog_delete_title, items.size),
            text = stringResource(
                if (Build.VERSION.SDK_INT >= 30) R.string.dialog_delete_msg_trash
                else R.string.dialog_delete_msg_android10
            ),
            confirmLabel = stringResource(R.string.action_delete),
            destructive = true,
            onConfirm = { performDelete(items); confirmDelete = null },
            onDismiss = { confirmDelete = null }
        )
    }

    confirmLibraryDelete?.let { items ->
        ConfirmDialog(
            title = stringResource(R.string.dialog_delete_library_media_title, items.size),
            text = stringResource(
                if (Build.VERSION.SDK_INT >= 30) R.string.dialog_delete_library_media_text_trash
                else R.string.dialog_delete_library_media_text_android10
            ),
            confirmLabel = stringResource(R.string.action_delete),
            destructive = true,
            onConfirm = { performDelete(items); confirmLibraryDelete = null },
            onDismiss = { confirmLibraryDelete = null }
        )
    }

    confirmDissolveAlbums?.let { selectedAlbums ->
        ConfirmDialog(
            title = stringResource(R.string.dialog_dissolve_title, selectedAlbums.size),
            text = stringResource(R.string.dialog_dissolve_text),
            confirmLabel = stringResource(R.string.action_dissolve),
            destructive = true,
            onConfirm = {
                vm.dissolveAlbums(selectedAlbums.map { it.id }) { n ->
                    toast(context.getString(R.string.toast_dissolved_count, n))
                }
                librarySelection.clear()
                confirmDissolveAlbums = null
            },
            onDismiss = { confirmDissolveAlbums = null }
        )
    }

    nestPickerSource?.let { (selectedAlbums, selectedFolders) ->
        val albumNestEdges by vm.albumNestEdges.collectAsStateWithLifecycle()
        val eligibleTargets = remember(albums, albumNestEdges, selectedAlbums) {
            val selIds = selectedAlbums.map { it.id }.toSet()
            val okIds = AlbumNestingGraph.eligibleParentAlbums(selIds, albums.map { it.id }, albumNestEdges)
            albums.filter { it.id in okIds }.toImmutableList()
        }
        AlbumPickerSheet(
            albums = eligibleTargets,
            title = stringResource(R.string.dialog_nest_into_combo_title),
            subtitle = stringResource(R.string.dialog_nest_into_combo_subtitle),
            emptyHint = stringResource(R.string.toast_no_eligible_combo_target),
            onPick = { target ->
                vm.nestLibrariesIntoAlbum(target.id, selectedAlbums, selectedFolders) { added, blocked ->
                    val msg = if (blocked > 0 && added == 0) {
                        context.getString(R.string.toast_nested_cycle_blocked)
                    } else {
                        context.getString(R.string.toast_added_to_library, target.name)
                    }
                    toast(msg)
                }
                librarySelection.clear()
                nestPickerSource = null
            },
            onCreate = { newName ->
                vm.createAlbum(newName) { newId ->
                    vm.nestLibrariesIntoAlbum(newId, selectedAlbums, selectedFolders) { _, _ ->
                        toast(context.getString(R.string.toast_added_to_library, newName))
                    }
                }
                librarySelection.clear()
                nestPickerSource = null
            },
            onDismiss = { nestPickerSource = null }
        )
    }

    renamingSelectedAlbum?.let { album ->
        com.agallary.ui.components.TextInputDialog(
            title = stringResource(R.string.dialog_rename_library_title),
            label = stringResource(R.string.dialog_name_label),
            initial = album.name,
            onConfirm = { newName ->
                vm.renameAlbum(album.id, newName)
                librarySelection.clear()
            },
            onDismiss = { renamingSelectedAlbum = null }
        )
    }

    if (showSetPinForHide) {
        VaultPinDialog(
            firstTime = true,
            onConfirm = { pin ->
                val items = pendingHideItems.orEmpty()
                pendingHideItems = null
                showSetPinForHide = false
                scope.launch {
                    vm.setupVaultPin(pin)
                    executeHideToVault(items)
                }
            },
            onDismiss = {
                pendingHideItems = null
                showSetPinForHide = false
            }
        )
    }

    if (showUnlockForHide) {
        VaultUnlockDialog(
            vm = vm,
            onUnlocked = {
                val items = pendingHideItems.orEmpty()
                pendingHideItems = null
                showUnlockForHide = false
                executeHideToVault(items)
            },
            onDismiss = {
                pendingHideItems = null
                showUnlockForHide = false
            }
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun HomeScaffold(
    vm: GalleryViewModel,
    selection: SelectionController,
    librarySelection: LibrarySelectionController,
    onRequestMore: () -> Unit,
    onOpenViewer: (List<MediaItem>, Int) -> Unit,
    onOpenViewerIndexed: (Int, MediaItem) -> Unit,
    onOpenAlbum: (Album) -> Unit,
    onOpenFolder: (com.agallary.data.FolderEntry) -> Unit,
    onOpenSmartAlbum: (SmartAlbumEntry) -> Unit = {},
    onOpenBookmarks: () -> Unit,
    onOpenHistory: () -> Unit,
    onOpenSearch: () -> Unit,
    onOpenSettings: () -> Unit,
    onOpenTrash: () -> Unit,
    onOpenHidden: () -> Unit,
    onShare: (List<MediaItem>) -> Unit,
    onDelete: (List<MediaItem>) -> Unit,
    onAddToAlbum: (List<MediaItem>) -> Unit,
    onBookmark: (List<MediaItem>) -> Unit,
    onHide: (List<MediaItem>) -> Unit,
    onLibraryDeleteMedia: (List<MediaItem>) -> Unit,
    onLibraryDissolveAlbums: (List<Album>) -> Unit,
    onLibraryNestIntoAlbum: (List<Album>, List<FolderEntry>) -> Unit,
    onLibraryRenameAlbum: (Album) -> Unit,
    timelineGridState: LazyGridState = rememberLazyGridState(),
    isViewerOpen: Boolean = false
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val formFactor = rememberUiFormFactor()
    val isLandscape = formFactor.isLandscape
    val useCompactTopBar = formFactor.useCompactHomeTopBar
    val glassSpec = LocalGlass.current
    val prefs by vm.prefs.collectAsStateWithLifecycle()
    val albums by vm.albums.collectAsStateWithLifecycle()
    val folders by vm.folders.collectAsStateWithLifecycle()
    val historyEnabled by vm.historyEnabled.collectAsStateWithLifecycle()

    // R4-2 + 1.5.2：主页三页签 HorizontalPager 平整跟手切换；beyondViewportPageCount = 1 避免时间轴高速滑动时离屏第 3 页空转
    val homePagerState = rememberPagerState(initialPage = 0, pageCount = { 3 })
    val tab = homePagerState.currentPage
    var timelinePinching by remember { mutableStateOf(false) }
    var menuOpen by remember { mutableStateOf(false) }
    var showNewAlbum by remember { mutableStateOf(false) }

    // 媒体库多选：精确去重统计所选文件夹/组合（含嵌套）的媒体总数，用于精准控制「分享」按钮显隐（超 500 项隐藏）
    val libSelAlbumsKey = librarySelection.albumIds
    val libSelFoldersKey = librarySelection.folderBucketIds
    var exactLibraryMediaCount by remember { mutableIntStateOf(0) }
    LaunchedEffect(librarySelection.active, libSelAlbumsKey, libSelFoldersKey) {
        if (!librarySelection.active) {
            exactLibraryMediaCount = 0
            return@LaunchedEffect
        }
        exactLibraryMediaCount = librarySelection.estimatedMediaCount
        val exact = vm.collectSelectedLibrariesMedia(libSelAlbumsKey, libSelFoldersKey)
        exactLibraryMediaCount = exact.size
    }
    LaunchedEffect(tab) {
        if (tab != 1 && librarySelection.active) librarySelection.clear()
        if (tab == 1 && selection.active) selection.clear()
    }

    val anySelecting = selection.active || librarySelection.active

    val pageOffsetProvider = remember(homePagerState) {
        { homePagerState.currentPage + homePagerState.currentPageOffsetFraction }
    }
    val onOpenIndexedStable = remember(onOpenViewerIndexed) {
        { pos: Int, item: MediaItem, _: Int -> onOpenViewerIndexed(pos, item) }
    }
    val onPinchingChangeStable = remember { { active: Boolean -> timelinePinching = active } }
    val onCreateAlbumStable = remember { { showNewAlbum = true } }

    LaunchedEffect(homePagerState.currentPage, homePagerState.targetPage) {
        if (homePagerState.currentPage == 1 || homePagerState.targetPage == 1) {
            vm.ensureFoldersLoaded()
        }
    }
    // 后台温和预热设置页与隐藏媒体 PIN 存在态缓存，打开设置页/隐藏空间首帧即命中真实状态，零首帧跳变
    LaunchedEffect(Unit) {
        kotlinx.coroutines.delay(350L)
        com.agallary.ui.screens.prewarmSettingsCache(context)
        com.agallary.ui.screens.prewarmHiddenPinCache(vm)
    }
    BackHandler(enabled = anySelecting) {
        if (librarySelection.active) librarySelection.clear()
        if (selection.active) selection.clear()
    }

    val navTimelineLabel = stringResource(R.string.nav_timeline)
    val navLibraryLabel = stringResource(R.string.nav_library)
    val navAudioLabel = stringResource(R.string.nav_audio)
    val navItems = remember(navTimelineLabel, navLibraryLabel, navAudioLabel) {
        immutableListOf(
            NavSpec(navTimelineLabel, AppIcons.PhotoOutlined, AppIcons.Photo),
            NavSpec(navLibraryLabel, AppIcons.Collections, AppIcons.PhotoAlbum),
            NavSpec(navAudioLabel, AppIcons.MusicNoteOutlined, AppIcons.MusicNote)
        )
    }

    val landscapeTopInsets = WindowInsets.displayCutout
        .only(WindowInsetsSides.Horizontal + WindowInsetsSides.Top)
        .union(WindowInsets.statusBars.only(WindowInsetsSides.Top))

    GlassScaffold(
        topBar = {
            androidx.compose.animation.AnimatedContent(
                targetState = anySelecting,
                transitionSpec = { Motion.titleSwap(up = targetState) using null },
                label = "homeTopBar"
            ) { selecting ->
                if (selecting) {
                    val isLibMode = librarySelection.active
                    val activeCount = if (isLibMode) librarySelection.count else selection.count
                    if (useCompactTopBar || formFactor.isTabletLandscape) {
                        Row(
                            Modifier
                                .fillMaxWidth()
                                .then(if (!glassSpec.isGlass) Modifier.background(MaterialTheme.colorScheme.surface) else Modifier)
                                .windowInsetsPadding(landscapeTopInsets)
                                .height(formFactor.homeTopBarHeight)
                                .padding(horizontal = if (useCompactTopBar) 6.dp else formFactor.homeTopHorizontalPadding - 8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            TextButton(onClick = {
                                if (isLibMode) librarySelection.clear() else selection.clear()
                            }) { Text(stringResource(R.string.action_cancel)) }
                            Spacer(Modifier.width(if (useCompactTopBar) 4.dp else 8.dp))
                            Box(Modifier.weight(1f)) {
                                androidx.compose.animation.AnimatedContent(
                                    targetState = activeCount,
                                    transitionSpec = {
                                        Motion.titleSwap(up = targetState > initialState) using null
                                    },
                                    label = "selCount"
                                ) { n ->
                                    Text(
                                        stringResource(R.string.selected_count, n),
                                        style = (if (useCompactTopBar) MaterialTheme.typography.titleMedium else MaterialTheme.typography.titleLarge).tabular()
                                    )
                                }
                            }
                            if (isLibMode) {
                                if (librarySelection.onlyAlbums && librarySelection.count == 1) {
                                    TactileIconButton(
                                        onClick = {
                                            librarySelection.albums.firstOrNull()?.let(onLibraryRenameAlbum)
                                        },
                                        modifier = Modifier.size(formFactor.homeTopActionTouchSize)
                                    ) {
                                        Icon(
                                            Icons.Outlined.Edit,
                                            contentDescription = stringResource(R.string.action_rename),
                                            modifier = Modifier.size(formFactor.homeTopActionIconSize)
                                        )
                                    }
                                }
                                LibraryRangeSelectButton(librarySelection)
                            } else {
                                if (tab == 0 || tab == 2) {
                                    RangeSelectButton(selection)
                                }
                                TextButton(onClick = {
                                    when (tab) {
                                        0 -> scope.launch {
                                            val all = vm.timelineAll()
                                            if (all.isNotEmpty()) selection.selectAll(all)
                                            AppLog.i("[Select] 全选时间轴 ${all.size} 项")
                                        }
                                        2 -> scope.launch {
                                            val all = vm.audioAll()
                                            if (all.isNotEmpty()) selection.selectAll(all)
                                            AppLog.i("[Select] 全选音频 ${all.size} 项")
                                        }
                                    }
                                }) { Text(stringResource(R.string.action_select_all)) }
                            }
                        }
                    } else {
                        TopAppBar(
                            colors = glassBarColors(MaterialTheme.colorScheme.surface),
                            navigationIcon = {
                                TextButton(onClick = {
                                    if (isLibMode) librarySelection.clear() else selection.clear()
                                }) { Text(stringResource(R.string.action_cancel)) }
                            },
                            title = {
                                androidx.compose.animation.AnimatedContent(
                                    targetState = activeCount,
                                    transitionSpec = {
                                        Motion.titleSwap(up = targetState > initialState) using null
                                    },
                                    label = "selCount"
                                ) { n -> Text(stringResource(R.string.selected_count, n), style = MaterialTheme.typography.titleLarge.tabular()) }
                            },
                            actions = {
                                if (isLibMode) {
                                    if (librarySelection.onlyAlbums && librarySelection.count == 1) {
                                        TactileIconButton(onClick = {
                                            librarySelection.albums.firstOrNull()?.let(onLibraryRenameAlbum)
                                        }) {
                                            Icon(Icons.Outlined.Edit, contentDescription = stringResource(R.string.action_rename))
                                        }
                                    }
                                    LibraryRangeSelectButton(librarySelection)
                                } else {
                                    if (tab == 0 || tab == 2) {
                                        RangeSelectButton(selection)
                                    }
                                    TextButton(onClick = {
                                        when (tab) {
                                            0 -> scope.launch {
                                                val all = vm.timelineAll()
                                                if (all.isNotEmpty()) selection.selectAll(all)
                                                AppLog.i("[Select] 全选时间轴 ${all.size} 项")
                                            }
                                            2 -> scope.launch {
                                                val all = vm.audioAll()
                                                if (all.isNotEmpty()) selection.selectAll(all)
                                                AppLog.i("[Select] 全选音频 ${all.size} 项")
                                            }
                                        }
                                    }) { Text(stringResource(R.string.action_select_all)) }
                                }
                            }
                        )
                    }
                } else if (useCompactTopBar || formFactor.isTablet) {
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .then(if (!glassSpec.isGlass) Modifier.background(MaterialTheme.colorScheme.background) else Modifier)
                            .windowInsetsPadding(landscapeTopInsets)
                            .height(formFactor.homeTopBarHeight)
                            .padding(
                                start = formFactor.homeTopHorizontalPadding,
                                end = if (useCompactTopBar) 4.dp else (formFactor.homeTopHorizontalPadding - 10.dp).coerceAtLeast(8.dp)
                            ),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Box(Modifier.weight(1f)) {
                            HomeTitle(
                                vm = vm,
                                tab = tab,
                                compactInline = useCompactTopBar,
                                formFactor = formFactor,
                                onSecretHiddenEntry = onOpenHidden
                            )
                        }
                        if (historyEnabled) {
                            TactileIconButton(
                                onClick = onOpenHistory,
                                modifier = Modifier.size(formFactor.homeTopActionTouchSize)
                            ) {
                                Icon(
                                    AppIcons.History,
                                    contentDescription = stringResource(R.string.cd_recent_opened),
                                    modifier = Modifier.size(formFactor.homeTopActionIconSize)
                                )
                            }
                        }
                        TactileIconButton(
                            onClick = onOpenSearch,
                            modifier = Modifier.size(formFactor.homeTopActionTouchSize)
                        ) {
                            Icon(
                                Icons.Default.Search,
                                contentDescription = stringResource(R.string.cd_search),
                                modifier = Modifier.size(formFactor.homeTopActionIconSize)
                            )
                        }
                        Box {
                            TactileIconButton(
                                onClick = { menuOpen = true },
                                modifier = Modifier.size(formFactor.homeTopActionTouchSize)
                            ) {
                                Icon(
                                    Icons.Default.MoreVert,
                                    contentDescription = stringResource(R.string.cd_more),
                                    modifier = Modifier.size(formFactor.homeTopActionIconSize)
                                )
                            }
                            GlassDropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                                DropdownMenuItem(
                                    leadingIcon = { Icon(Icons.Outlined.Delete, null) },
                                    text = { Text(stringResource(R.string.menu_trash), style = MaterialTheme.typography.bodyMedium) },
                                    onClick = { menuOpen = false; onOpenTrash() }
                                )
                                DropdownMenuItem(
                                    leadingIcon = { Icon(Icons.Outlined.Settings, null) },
                                    text = { Text(stringResource(R.string.menu_settings), style = MaterialTheme.typography.bodyMedium) },
                                    onClick = { menuOpen = false; onOpenSettings() }
                                )
                                DropdownMenuItem(
                                    leadingIcon = { Icon(Icons.Outlined.Refresh, null) },
                                    text = { Text(stringResource(R.string.menu_refresh_library), style = MaterialTheme.typography.bodyMedium) },
                                    onClick = {
                                        menuOpen = false
                                        vm.refresh()
                                        Toast.makeText(context, context.getString(R.string.toast_refreshing), Toast.LENGTH_SHORT).show()
                                    }
                                )
                            }
                        }
                    }
                } else {
                    TopAppBar(
                        colors = glassBarColors(),
                        title = {
                            HomeTitle(
                                vm = vm,
                                tab = tab,
                                formFactor = formFactor,
                                onSecretHiddenEntry = onOpenHidden
                            )
                        },
                        actions = {
                            // 需求 #9：开启打开历史记录后，在搜索图标旁显示「最近打开」入口
                            if (historyEnabled) {
                                TactileIconButton(onClick = onOpenHistory) {
                                    Icon(AppIcons.History, contentDescription = stringResource(R.string.cd_recent_opened))
                                }
                            }
                            TactileIconButton(onClick = onOpenSearch) {
                                Icon(Icons.Default.Search, contentDescription = stringResource(R.string.cd_search))
                            }
                            Box {
                                TactileIconButton(onClick = { menuOpen = true }) {
                                    Icon(Icons.Default.MoreVert, contentDescription = stringResource(R.string.cd_more))
                                }
                                // 需求 #5 使用 GlassDropdownMenu；需求 #6 已移除「隐藏相册」菜单项
                                GlassDropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                                    DropdownMenuItem(
                                        leadingIcon = { Icon(Icons.Outlined.Delete, null) },
                                        text = { Text(stringResource(R.string.menu_trash), style = MaterialTheme.typography.bodyMedium) },
                                        onClick = { menuOpen = false; onOpenTrash() }
                                    )
                                    DropdownMenuItem(
                                        leadingIcon = { Icon(Icons.Outlined.Settings, null) },
                                        text = { Text(stringResource(R.string.menu_settings), style = MaterialTheme.typography.bodyMedium) },
                                        onClick = { menuOpen = false; onOpenSettings() }
                                    )
                                    DropdownMenuItem(
                                        leadingIcon = { Icon(Icons.Outlined.Refresh, null) },
                                        text = { Text(stringResource(R.string.menu_refresh_library), style = MaterialTheme.typography.bodyMedium) },
                                        onClick = {
                                            menuOpen = false
                                            vm.refresh()
                                            Toast.makeText(context, context.getString(R.string.toast_refreshing), Toast.LENGTH_SHORT).show()
                                        }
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
                targetState = anySelecting,
                transitionSpec = { Motion.barSwap() using null },
                label = "homeBottomBar"
            ) { selecting ->
                if (selecting) {
                    val shareLbl = stringResource(R.string.action_share)
                    val addLbl = stringResource(R.string.action_add_to_library)
                    val bmLbl = stringResource(R.string.action_bookmark)
                    val hideLbl = stringResource(R.string.action_hide)
                    val dissolveLbl = stringResource(R.string.action_dissolve)
                    val delLbl = stringResource(R.string.action_delete)
                    if (librarySelection.active) {
                        val showShare = AlbumNestingGraph.canShowShareAction(exactLibraryMediaCount, SHARE_MAX)
                        val hasAlbums = librarySelection.hasAlbums
                        val libActions = remember(
                            librarySelection,
                            showShare,
                            hasAlbums,
                            shareLbl,
                            addLbl,
                            bmLbl,
                            hideLbl,
                            dissolveLbl,
                            delLbl
                        ) {
                            buildList {
                                if (showShare) {
                                    add(BarAction(shareLbl, Icons.Default.Share) {
                                        val aIds = librarySelection.albumIds
                                        val fIds = librarySelection.folderBucketIds
                                        scope.launch {
                                            val all = vm.collectSelectedLibrariesMedia(aIds, fIds)
                                            if (all.isEmpty()) {
                                                Toast.makeText(context, context.getString(R.string.toast_selected_libraries_empty), Toast.LENGTH_SHORT).show()
                                            } else {
                                                onShare(all)
                                            }
                                        }
                                    })
                                }
                                add(BarAction(addLbl, AppIcons.PhotoAlbum) {
                                    onLibraryNestIntoAlbum(librarySelection.albums, librarySelection.folders)
                                })
                                add(BarAction(bmLbl, AppIcons.Bookmark) {
                                    val aIds = librarySelection.albumIds
                                    val fIds = librarySelection.folderBucketIds
                                    scope.launch {
                                        val all = vm.collectSelectedLibrariesMedia(aIds, fIds)
                                        if (all.isEmpty()) {
                                            Toast.makeText(context, context.getString(R.string.toast_selected_libraries_empty), Toast.LENGTH_SHORT).show()
                                        } else {
                                            onBookmark(all)
                                            librarySelection.clear()
                                        }
                                    }
                                })
                                add(BarAction(hideLbl, AppIcons.VisibilityOff) {
                                    val aIds = librarySelection.albumIds
                                    val fIds = librarySelection.folderBucketIds
                                    scope.launch {
                                        val all = vm.collectSelectedLibrariesMedia(aIds, fIds)
                                        if (all.isEmpty()) {
                                            Toast.makeText(context, context.getString(R.string.toast_selected_libraries_empty), Toast.LENGTH_SHORT).show()
                                        } else {
                                            onHide(all)
                                        }
                                    }
                                })
                                if (hasAlbums) {
                                    add(BarAction(dissolveLbl, AppIcons.FolderOff) {
                                        onLibraryDissolveAlbums(librarySelection.albums)
                                    })
                                }
                                add(BarAction(delLbl, Icons.Outlined.Delete, destructive = true) {
                                    val aIds = librarySelection.albumIds
                                    val fIds = librarySelection.folderBucketIds
                                    scope.launch {
                                        val all = vm.collectSelectedLibrariesMedia(aIds, fIds)
                                        onLibraryDeleteMedia(all)
                                    }
                                })
                            }.toImmutableList()
                        }
                        GlassActionBar(libActions)
                    } else {
                        val actions = remember(selection, onShare, onAddToAlbum, onBookmark, onHide, onDelete, shareLbl, addLbl, bmLbl, hideLbl, delLbl) {
                            immutableListOf(
                                BarAction(shareLbl, Icons.Default.Share) { onShare(selection.items) },
                                BarAction(addLbl, AppIcons.PhotoAlbum) { onAddToAlbum(selection.items) },
                                BarAction(bmLbl, AppIcons.Bookmark) {
                                    onBookmark(selection.items)
                                    selection.clear()
                                },
                                BarAction(hideLbl, AppIcons.VisibilityOff) { onHide(selection.items) },
                                BarAction(delLbl, Icons.Outlined.Delete, destructive = true) { onDelete(selection.items) }
                            )
                        }
                        GlassActionBar(actions)
                    }
                } else {
                    val reduceMotion = LocalGlass.current.reduceMotion
                    GlassNavBar(
                        items = navItems,
                        selected = tab.coerceIn(0, navItems.lastIndex),
                        pageOffsetProvider = pageOffsetProvider,
                        onSelect = { target ->
                            if (target == 1) vm.ensureFoldersLoaded()
                            scope.launch {
                                homePagerState.animateScrollToPage(
                                    page = target,
                                    animationSpec = if (reduceMotion) Motion.standard(Motion.REDUCE)
                                    else Motion.smooth(Motion.LONG)
                                )
                            }
                        },
                        onReselect = { t ->
                            if (t == 0) scope.launch { timelineGridState.animateScrollToItem(0) }
                        }
                    )
                }
            }
        }
    ) { padding ->
        com.agallary.ui.theme.ReportGlassScrolling(homePagerState)
        val partial = Permissions.partial(context)
        val banner = if (partial) 52.dp else 0.dp
        val firstFrameDrawn by vm.firstFrameDrawn.collectAsStateWithLifecycle()
        val pagerBeyondCount by androidx.compose.runtime.produceState(0, firstFrameDrawn) {
            if (firstFrameDrawn) {
                kotlinx.coroutines.delay(350L)
                value = 1
            } else {
                kotlinx.coroutines.delay(2_200L)
                value = 1
            }
        }
        val dir = LocalLayoutDirection.current
        val cutoutPads = if (isLandscape) {
            WindowInsets.displayCutout.only(WindowInsetsSides.Horizontal).asPaddingValues()
        } else {
            PaddingValues(0.dp)
        }
        val cutoutStart = cutoutPads.calculateStartPadding(dir)
        val cutoutEnd = cutoutPads.calculateEndPadding(dir)
        fun PaddingValues.withCutout(horizontal: Dp = 0.dp, top: Dp = 0.dp, bottom: Dp = 0.dp): PaddingValues =
            PaddingValues(
                start = calculateStartPadding(dir) + cutoutStart + horizontal,
                end = calculateEndPadding(dir) + cutoutEnd + horizontal,
                top = calculateTopPadding() + top,
                bottom = calculateBottomPadding() + bottom
            )
        Box(Modifier.fillMaxSize()) {
            HorizontalPager(
                state = homePagerState,
                beyondViewportPageCount = pagerBeyondCount,
                userScrollEnabled = !anySelecting && !timelinePinching,
                modifier = Modifier.fillMaxSize()
            ) { t ->
                when (t) {
                    0 -> TimelineScreen(
                        vm = vm,
                        selection = selection,
                        columns = prefs.gridColumns,
                        onOpen = onOpenViewer,
                        onOpenIndexed = onOpenIndexedStable,
                        gridState = timelineGridState,
                        contentPadding = padding.withCutout(horizontal = 2.dp, top = 2.dp + banner, bottom = 8.dp),
                        onPinchingChange = onPinchingChangeStable,
                        isOccluded = isViewerOpen
                    )
                    1 -> AlbumsScreen(
                        vm = vm,
                        librarySelection = librarySelection,
                        onOpenFolder = onOpenFolder,
                        onOpenAlbum = onOpenAlbum,
                        onOpenBookmarks = onOpenBookmarks,
                        onCreateAlbum = onCreateAlbumStable,
                        onOpenSmartAlbum = onOpenSmartAlbum,
                        onPinchingChange = onPinchingChangeStable,
                        contentPadding = padding.withCutout(horizontal = 16.dp, top = 8.dp + banner, bottom = 16.dp)
                    )
                    else -> AudioScreen(
                        vm = vm,
                        selection = selection,
                        onOpen = onOpenViewer,
                        contentPadding = padding.withCutout(top = 4.dp + banner, bottom = 12.dp)
                    )
                }
            }
            if (partial) {
                Row(
                    Modifier
                        .align(Alignment.TopCenter)
                        .padding(
                            top = padding.calculateTopPadding() + 6.dp,
                            start = cutoutStart + 16.dp,
                            end = cutoutEnd + 16.dp
                        )
                        .fillMaxWidth()
                        .glassPill(GalleryTokens.CardShape)
                        .padding(start = 16.dp, end = 6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        stringResource(R.string.banner_partial_access),
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier.weight(1f)
                    )
                    TextButton(onClick = onRequestMore) { Text(stringResource(R.string.action_manage)) }
                }
            }
        }
    }

    if (showNewAlbum) {
        com.agallary.ui.components.TextInputDialog(
            title = stringResource(R.string.dialog_new_library),
            label = stringResource(R.string.dialog_new_library_label),
            onConfirm = { name -> vm.createAlbum(name) },
            onDismiss = { showNewAlbum = false }
        )
    }
}

/**
 * 首页标题：
 * · tab 0：时间轴 + 当前总数；
 * · tab 1：媒体库，**连续点击大字 5 下进入「隐藏媒体」**（需求 #13）；
 * · tab 2：音频 + 音频总数。
 */
@Composable
private fun HomeTitle(
    vm: GalleryViewModel,
    tab: Int,
    compactInline: Boolean = false,
    formFactor: UiFormFactor? = null,
    onSecretHiddenEntry: () -> Unit
) {
    val t0 = stringResource(R.string.nav_timeline)
    val t1 = stringResource(R.string.nav_library)
    val t2 = stringResource(R.string.nav_audio)
    val titles = remember(t0, t1, t2) { listOf(t0, t1, t2) }
    val haptics = LocalHapticFeedback.current

    var tapCount by remember { mutableIntStateOf(0) }
    var lastTapMs by remember { mutableLongStateOf(0L) }
    LaunchedEffect(tab) { tapCount = 0 }

    androidx.compose.animation.AnimatedContent(
        targetState = tab,
        transitionSpec = { Motion.titleSwap(up = targetState > initialState) using null },
        label = "homeTitle"
    ) { t ->
        val sub = when (t) {
            0 -> {
                val tl by vm.timelineState.collectAsStateWithLifecycle()
                (tl as? TimelineState.Ready)?.layout?.total?.let { stringResource(R.string.items_count_formatted, it) }
            }
            1 -> {
                val albums by vm.albums.collectAsStateWithLifecycle()
                val folders by vm.folders.collectAsStateWithLifecycle()
                stringResource(R.string.library_summary, albums.size + 1, folders.size)
            }
            else -> {
                val audioCount by vm.audioCount.collectAsStateWithLifecycle()
                audioCount?.let { stringResource(R.string.items_count_formatted, it) }
            }
        }
        val titleModifier = if (t == 1) {
            val source = remember { MutableInteractionSource() }
            Modifier.clickable(interactionSource = source, indication = null) {
                val now = SystemClock.elapsedRealtime()
                tapCount = if (now - lastTapMs <= SECRET_TAP_WINDOW_MS) tapCount + 1 else 1
                lastTapMs = now
                if (tapCount >= SECRET_TAP_COUNT) {
                    tapCount = 0
                    haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                    AppLog.i("[Hidden] 连续点击「媒体库」5 下，进入隐藏媒体")
                    onSecretHiddenEntry()
                }
            }
        } else Modifier

        if (compactInline) {
            Row(
                titleModifier,
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text(
                    titles.getOrElse(t) { t0 },
                    style = MaterialTheme.typography.titleMedium.copy(
                        fontSize = formFactor?.homeTitleFontSize ?: MaterialTheme.typography.titleMedium.fontSize
                    ),
                    maxLines = 1
                )
                if (sub != null) {
                    Text(
                        sub,
                        style = MaterialTheme.typography.labelMedium.tabular().copy(
                            fontSize = formFactor?.homeSubtitleFontSize ?: MaterialTheme.typography.labelMedium.fontSize
                        ),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1
                    )
                }
            }
        } else {
            Column(titleModifier) {
                Text(
                    titles.getOrElse(t) { t0 },
                    style = MaterialTheme.typography.headlineSmall.copy(
                        fontSize = formFactor?.homeTitleFontSize ?: MaterialTheme.typography.headlineSmall.fontSize
                    ),
                    maxLines = 1
                )
                if (sub != null) {
                    Text(
                        sub,
                        style = MaterialTheme.typography.labelMedium.tabular().copy(
                            fontSize = formFactor?.homeSubtitleFontSize ?: MaterialTheme.typography.labelMedium.fontSize
                        ),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1
                    )
                }
            }
        }
    }
}

/** 一次分享的上限：Uri 列表走 binder，约 220B/项且写两份，500 项约 220KB，远低于 1MB 的事务上限 */
private const val SHARE_MAX = 500

/** 隐藏媒体：退到后台超过这么久再回来就重新上锁 */
private const val HIDDEN_RELOCK_MS = 30_000L

/** 媒体库大字 5 连击进入隐藏媒体（需求 #13） */
private const val SECRET_TAP_COUNT = 5
private const val SECRET_TAP_WINDOW_MS = 1_500L

/** 日志用的路由简写 */
private fun routeTag(r: Route?): String = when (r) {
    null -> "null"
    is Route.Viewer -> "Viewer(i=${r.index},pos=${r.timelinePosition},key=${r.items.getOrNull(r.index)?.key},n=${r.items.size},tok=${r.navToken % 100000})"
    is Route.AlbumDetail -> "AlbumDetail(${r.id})"
    is Route.FolderDetail -> "FolderDetail(${r.bucketId})"
    is Route.SmartAlbumDetail -> "SmartAlbumDetail(${r.tag.id})"
    is Route.PhotoEditor -> "PhotoEditor(key=${r.item.key},tok=${r.navToken % 100000})"
    else -> r::class.simpleName ?: "?"
}
