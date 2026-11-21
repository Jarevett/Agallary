package com.agallary.ui.screens

import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.paging.compose.collectAsLazyPagingItems
import com.agallary.data.MediaItem
import com.agallary.data.thumbUri
import kotlinx.coroutines.flow.first
import com.agallary.ui.GalleryViewModel
import com.agallary.ui.SelectionController
import com.agallary.ui.components.EmptyState
import com.agallary.ui.components.MediaGrid

/**
 * 时间流。
 *
 * 与上一版的差别：
 * · 网格状态由外部传入（AppNavigation 持有），从查看器返回后不会跳回顶部；
 * · 快速滚动条移到 MediaGrid 内部统一实现（相簿/文件夹/回收站也能用）；
 * · 支持双指捏合改列数（3–8），横向捏合等价于系统相册的"缩小/放大缩略图"。
 */
@Composable
fun TimelineScreen(
    vm: GalleryViewModel,
    selection: SelectionController,
    columns: Int,
    onOpen: (List<MediaItem>, Int) -> Unit,
    gridState: LazyGridState = rememberLazyGridState()
) {
    val context = androidx.compose.ui.platform.LocalContext.current
    val items = vm.timeline.collectAsLazyPagingItems()
    val list = items.itemSnapshotList.items

    LaunchedEffect(list) { vm.lastTimelineSnapshot = list }

    // 打开回调保持同一个实例，内部总是读最新的列表；不必每次重组都给网格一个新 lambda
    val latestList by rememberUpdatedState(list)
    val latestOnOpen by rememberUpdatedState(onOpen)
    val openCb = remember { { i: Int -> latestOnOpen(latestList, i) } }

    // 【仅调试版】一次性探针：同一个 id 用 files / images 两种 Uri 取系统缩略图的耗时
    if (com.agallary.util.AppLog.verbose) {
        LaunchedEffect(Unit) {
            val probe = androidx.compose.runtime.snapshotFlow { latestList }
                .first { l -> l.size > 350 }
                .drop(300)
                .firstOrNull { it.mediaType == android.provider.MediaStore.Files.FileColumns.MEDIA_TYPE_IMAGE }
            if (probe != null) {
                kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                    com.agallary.util.ThumbnailFetcher.probeOnce(context, probe.uri, probe.thumbUri)
                }
            }
        }
    }

    val haptics = LocalHapticFeedback.current
    val currentColumns by rememberUpdatedState(columns)

    // 列数变化时给网格一个很短的"缩放回弹"，避免生硬跳变
    val gridScale = remember { Animatable(1f) }
    LaunchedEffect(columns) {
        gridScale.snapTo(0.985f)
        gridScale.animateTo(1f, tween(200, easing = FastOutSlowInEasing))
    }

    Box(
        Modifier
            .fillMaxSize()
            .graphicsLayer {
                scaleX = gridScale.value
                scaleY = gridScale.value
            }
            .pointerInput(Unit) {
                // 双指捏合：只处理两指及以上的手势，单指滚动完全不碰。
                awaitEachGesture {
                    awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                    var zoom = 1f
                    var multi = false
                    do {
                        val event = awaitPointerEvent(PointerEventPass.Initial)
                        val pressed = event.changes.count { it.pressed }
                        if (pressed >= 2) {
                            multi = true
                            zoom *= event.calculateZoom()
                            event.changes.forEach { it.consume() }
                        }
                    } while (event.changes.any { it.pressed })

                    if (multi) {
                        com.agallary.util.AppLog.i("[Pinch] zoom=$zoom columns=$currentColumns")
                        when {
                            zoom > 1.25f -> {
                                val next = (currentColumns - 1).coerceAtLeast(3)
                                if (next != currentColumns) {
                                    vm.setGridColumns(next)
                                    haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                }
                            }
                            zoom < 0.8f -> {
                                val next = (currentColumns + 1).coerceAtMost(8)
                                if (next != currentColumns) {
                                    vm.setGridColumns(next)
                                    haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                }
                            }
                        }
                    }
                }
            }
    ) {
        MediaGrid(
            items = items,
            columns = columns,
            selection = selection,
            onOpen = openCb,
            gridState = gridState,
            fastScrollThreshold = 40,
            emptyContent = {
                EmptyState(
                    title = "还没有照片",
                    subtitle = "如果系统相册里有照片，请检查权限是否只授予了「部分照片」。",
                    actionLabel = "刷新",
                    onAction = { vm.refresh() }
                )
            }
        )
    }
}
