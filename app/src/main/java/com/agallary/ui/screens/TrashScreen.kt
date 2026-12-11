package com.agallary.ui.screens

import android.app.Activity
import android.os.Build
import android.provider.MediaStore
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Delete
import com.agallary.R
import com.agallary.ui.icons.AppIcons
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.paging.compose.collectAsLazyPagingItems
import com.agallary.data.MediaItem
import com.agallary.data.collectionUri
import com.agallary.ui.GalleryViewModel
import com.agallary.ui.SelectionController
import com.agallary.ui.components.BarAction
import com.agallary.ui.components.ConfirmDialog
import com.agallary.ui.components.EmptyState
import com.agallary.ui.components.GlassActionBar
import com.agallary.ui.components.MediaGrid
import com.agallary.ui.components.RangeSelectButton
import com.agallary.ui.components.SelectionBottomBar
import com.agallary.ui.components.TactileIconButton
import com.agallary.ui.theme.GlassScaffold
import com.agallary.ui.theme.Motion
import com.agallary.ui.theme.glassBarColors
import com.agallary.ui.theme.immutableListOf
import com.agallary.ui.theme.plus
import com.agallary.ui.theme.tabular
import com.agallary.util.AppLog
import kotlinx.coroutines.launch

/**
 * 最近删除（系统回收站，30 天后自动清）。
 *
 * 第三轮 R3-1 / R3-2 / R3-3：
 * · 进入页面、回前台、MediaStore 变化及操作完成后自动刷新 `trashRefreshTick`，并过滤系统已删幽灵残留行；
 * · 永久删除/恢复前先二次核对文件是否存在，已消失条目直接同步清理；
 * · 多选操作栏仅保留「恢复」与「永久删除」，不显示「分享」「收藏/书签」。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TrashScreen(
    vm: GalleryViewModel,
    gridState: androidx.compose.foundation.lazy.grid.LazyGridState =
        androidx.compose.foundation.lazy.grid.rememberLazyGridState(),
    onBack: () -> Unit,
    onOpen: (List<MediaItem>, Int) -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val selection = remember { SelectionController() }
    var confirmPermanentDelete by remember { mutableStateOf<List<MediaItem>?>(null) }
    var pendingPermDelete by remember { mutableStateOf<List<MediaItem>>(emptyList()) }
    var pendingRestore by remember { mutableStateOf<List<MediaItem>>(emptyList()) }

    LaunchedEffect(Unit) { vm.refreshTrash("screen-enter") }
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val obs = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                vm.refreshTrash("screen-resume")
            }
        }
        lifecycleOwner.lifecycle.addObserver(obs)
        onDispose { lifecycleOwner.lifecycle.removeObserver(obs) }
    }

    androidx.activity.compose.BackHandler(enabled = selection.active) { selection.clear() }
    val items = vm.trash.collectAsLazyPagingItems()
    val list = items.itemSnapshotList.items

    val restoreLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.StartIntentSenderForResult()
    ) { result ->
        val restored = pendingRestore
        pendingRestore = emptyList()
        AppLog.i("[Trash] 恢复结果 resultCode=${result.resultCode} n=${restored.size}")
        if (result.resultCode == Activity.RESULT_OK) {
            vm.markTrashRemoved(restored, "restored")
            Toast.makeText(context, context.getString(R.string.toast_restored_count, restored.size), Toast.LENGTH_SHORT).show()
        } else {
            vm.refreshTrash("restore-cancel")
        }
        selection.clear()
    }

    val permanentDeleteLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.StartIntentSenderForResult()
    ) { result ->
        val deleted = pendingPermDelete
        pendingPermDelete = emptyList()
        AppLog.i("[Trash] 永久删除结果 resultCode=${result.resultCode} n=${deleted.size}")
        if (result.resultCode == Activity.RESULT_OK) {
            vm.markTrashRemoved(deleted, "perm-delete")
            Toast.makeText(context, context.getString(R.string.toast_perm_deleted_count, deleted.size), Toast.LENGTH_SHORT).show()
        } else {
            vm.refreshTrash("perm-delete-cancel")
        }
        selection.clear()
    }

    fun restore(target: List<MediaItem>) {
        if (target.isEmpty() || Build.VERSION.SDK_INT < 30) return
        scope.launch {
            val (alive, gone) = vm.filterAliveTrashItems(target)
            if (gone.isNotEmpty()) vm.markTrashRemoved(gone, "restore-already-gone")
            if (alive.isEmpty()) {
                selection.clear()
                items.refresh()
                Toast.makeText(context, context.getString(R.string.toast_trash_already_gone), Toast.LENGTH_SHORT).show()
                return@launch
            }
            runCatching {
                val pending = MediaStore.createTrashRequest(
                    context.contentResolver,
                    alive.map { it.collectionUri() },
                    false
                )
                pendingRestore = alive
                restoreLauncher.launch(IntentSenderRequest.Builder(pending.intentSender).build())
                AppLog.i("[Trash] 发起恢复：${alive.size} 项")
            }.onFailure {
                pendingRestore = emptyList()
                AppLog.e("[Trash] 恢复失败：${it.message}")
                vm.refreshTrash("restore-err")
                Toast.makeText(context, context.getString(R.string.toast_restore_failed, it.message.orEmpty()), Toast.LENGTH_SHORT).show()
            }
        }
    }

    fun deletePermanently(target: List<MediaItem>) {
        if (target.isEmpty()) return
        scope.launch {
            val (alive, gone) = vm.filterAliveTrashItems(target)
            if (gone.isNotEmpty()) vm.markTrashRemoved(gone, "delete-already-gone")
            if (alive.isEmpty()) {
                selection.clear()
                items.refresh()
                Toast.makeText(context, context.getString(R.string.toast_trash_already_gone), Toast.LENGTH_SHORT).show()
                return@launch
            }
            if (Build.VERSION.SDK_INT >= 30) {
                runCatching {
                    val pending = MediaStore.createDeleteRequest(
                        context.contentResolver,
                        alive.map { it.collectionUri() }
                    )
                    pendingPermDelete = alive
                    permanentDeleteLauncher.launch(IntentSenderRequest.Builder(pending.intentSender).build())
                    AppLog.i("[Trash] 发起永久删除确认：${alive.size} 项")
                }.onFailure {
                    pendingPermDelete = emptyList()
                    AppLog.e("[Trash] 永久删除失败：${it.message}")
                    vm.refreshTrash("perm-delete-err")
                    Toast.makeText(context, context.getString(R.string.toast_perm_delete_failed, it.message.orEmpty()), Toast.LENGTH_SHORT).show()
                }
            } else {
                vm.deleteDirect(alive) { n ->
                    vm.markTrashRemoved(alive, "perm-delete-29")
                    Toast.makeText(context, context.getString(R.string.toast_perm_deleted_count, n), Toast.LENGTH_SHORT).show()
                    selection.clear()
                    items.refresh()
                }
            }
        }
    }

    GlassScaffold(
        topBar = {
            AnimatedContent(
                targetState = selection.active,
                transitionSpec = { Motion.titleSwap(up = targetState) using null },
                label = "trashTopBar"
            ) { selecting ->
                if (selecting) {
                    TopAppBar(
                        colors = glassBarColors(MaterialTheme.colorScheme.surface),
                        navigationIcon = { TextButton(onClick = { selection.clear() }) { Text(stringResource(R.string.action_cancel)) } },
                        title = {
                            AnimatedContent(
                                targetState = selection.count,
                                transitionSpec = { Motion.titleSwap(up = targetState > initialState) using null },
                                label = "trashSelCount"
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
                        title = { Text(stringResource(R.string.trash_title), style = MaterialTheme.typography.titleLarge) }
                    )
                }
            }
        },
        bottomBar = {
            SelectionBottomBar(selection.active) {
                GlassActionBar(
                    immutableListOf(
                        BarAction(stringResource(R.string.action_restore), AppIcons.RestoreFromTrash) { restore(selection.items) },
                        BarAction(stringResource(R.string.action_delete_permanently), AppIcons.DeleteForever, destructive = true) {
                            confirmPermanentDelete = selection.items
                        }
                    )
                )
            }
        }
    ) { padding ->
        if (Build.VERSION.SDK_INT < 30) {
            Box(Modifier.padding(padding).fillMaxSize()) {
                EmptyState(
                    title = stringResource(R.string.trash_android10_title),
                    icon = Icons.Outlined.Delete,
                    subtitle = stringResource(R.string.trash_android10_subtitle)
                )
            }
        } else {
            MediaGrid(
                items = items,
                gridState = gridState,
                contentPadding = padding.plus(horizontal = 2.dp, top = 2.dp, bottom = 8.dp),
                columns = 3,
                selection = selection,
                onOpen = { onOpen(list, it) },
                onSelectClick = { idx, item -> selection.handleListClick(list, idx, item, scene = "trash") },
                showHeaders = false,
                emptyContent = {
                    EmptyState(
                        title = stringResource(R.string.empty_trash_title),
                        subtitle = stringResource(R.string.empty_trash_subtitle),
                        icon = Icons.Outlined.Delete
                    )
                }
            )
        }
    }

    confirmPermanentDelete?.let { target ->
        ConfirmDialog(
            title = stringResource(R.string.dialog_perm_delete_title, target.size),
            text = stringResource(R.string.dialog_perm_delete_text),
            confirmLabel = stringResource(R.string.action_delete_permanently),
            destructive = true,
            onConfirm = { deletePermanently(target); confirmPermanentDelete = null },
            onDismiss = { confirmPermanentDelete = null }
        )
    }
}
