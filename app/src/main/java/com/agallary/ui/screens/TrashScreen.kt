package com.agallary.ui.screens

import android.os.Build
import android.provider.MediaStore
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material.icons.outlined.Restore
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.paging.compose.collectAsLazyPagingItems
import com.agallary.data.MediaItem
import com.agallary.data.collectionUri
import com.agallary.ui.GalleryViewModel
import com.agallary.ui.SelectionController
import com.agallary.ui.components.EmptyState
import com.agallary.ui.components.MediaGrid
import com.agallary.ui.components.BarAction
import com.agallary.ui.components.GlassActionBar
import com.agallary.ui.components.SelectionBottomBar
import com.agallary.ui.theme.GlassScaffold
import com.agallary.ui.theme.Motion
import com.agallary.ui.theme.glassBarColors
import com.agallary.ui.theme.plus
import com.agallary.util.AppLog

/**
 * 最近删除：直接查询 MediaStore 的 is_trashed 标记（系统级回收站，30 天后自动清）。
 *
 * Android 10（API 29）没有这个标记，页面会明确说明，
 * 而不是给一个永远空着的列表让人以为功能坏了。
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
    val selection = remember { SelectionController() }
    // 多选时按返回 = 退出多选（导航层的返回会直接离开本页）
    androidx.activity.compose.BackHandler(enabled = selection.active) { selection.clear() }
    val items = vm.trash.collectAsLazyPagingItems()
    val list = items.itemSnapshotList.items

    val restoreLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.StartIntentSenderForResult()
    ) { result ->
        AppLog.i("[Trash] 恢复结果 resultCode=${result.resultCode}")
        selection.clear()
        vm.refresh()
    }

    fun restore(items: List<MediaItem>) {
        if (items.isEmpty() || Build.VERSION.SDK_INT < 30) return
        runCatching {
            val pending = MediaStore.createTrashRequest(
                context.contentResolver,
                items.map { it.collectionUri() },
                false
            )
            restoreLauncher.launch(IntentSenderRequest.Builder(pending.intentSender).build())
            AppLog.i("[Trash] 发起恢复：${items.size} 项")
        }.onFailure { AppLog.e("[Trash] 恢复失败：${it.message}") }
    }

    GlassScaffold(
        topBar = {
            androidx.compose.animation.AnimatedContent(
                targetState = selection.active,
                transitionSpec = { Motion.titleSwap(up = targetState) using null },
                label = "trashTopBar"
            ) { selecting ->
                if (selecting) {
                    TopAppBar(
                        colors = glassBarColors(MaterialTheme.colorScheme.surface),
                        navigationIcon = { TextButton(onClick = { selection.clear() }) { Text("取消") } },
                        title = { Text("已选择 ${selection.count} 项") },
                        actions = { TextButton(onClick = { restore(selection.items) }) { Text("恢复") } }
                    )
                } else {
                    TopAppBar(
                        colors = glassBarColors(),
                        navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.Default.ArrowBack, "返回") } },
                        title = { Text("最近删除") }
                    )
                }
            }
        },
        bottomBar = {
            SelectionBottomBar(selection.active) {
                GlassActionBar(listOf(BarAction("恢复", Icons.Outlined.Restore) { restore(selection.items) }))
            }
        }
    ) { padding ->
        if (Build.VERSION.SDK_INT < 30) {
            Box(Modifier.padding(padding).fillMaxSize()) {
                EmptyState(
                    title = "Android 10 不支持系统回收站",
                    icon = androidx.compose.material.icons.Icons.Outlined.Delete,
                    subtitle = "「最近删除」依赖系统的 is_trashed 标记（Android 11 起提供）。在 Android 10 上删除的文件无法通过本应用恢复。"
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
                showHeaders = false,
                emptyContent = {
                    EmptyState(
                        title = "回收站是空的",
                        subtitle = "删除的照片会在这里保留 30 天。",
                        icon = androidx.compose.material.icons.Icons.Outlined.Delete
                    )
                }
            )
        }
    }
}
