package com.agallary.ui.screens

import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.animation.core.Animatable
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
import com.agallary.ui.GalleryViewModel
import com.agallary.ui.SelectionController
import com.agallary.ui.components.EmptyState
import com.agallary.ui.components.MediaGrid
import com.agallary.ui.components.TimelineGrid
import com.agallary.ui.TimelineState
import com.agallary.ui.theme.Motion
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle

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
    /** 索引版面下的打开：带绝对位置与总数，查看器从索引按位置翻页 */
    onOpenIndexed: (position: Int, item: MediaItem, total: Int) -> Unit,
    gridState: LazyGridState = rememberLazyGridState(),
    /** 栏位压在内容上方：顶/底栏高度作为网格的 contentPadding */
    contentPadding: androidx.compose.foundation.layout.PaddingValues =
        androidx.compose.foundation.layout.PaddingValues(2.dp)
) {
    val state by vm.timelineState.collectAsStateWithLifecycle()

    val latestOnOpenIndexed by rememberUpdatedState(onOpenIndexed)
    val latestOnOpen by rememberUpdatedState(onOpen)

    val haptics = LocalHapticFeedback.current
    val currentColumns by rememberUpdatedState(columns)

    // 列数变化时给网格一个很短的"缩放回弹"，避免生硬跳变
    val gridScale = remember { Animatable(1f) }
    LaunchedEffect(columns) {
        gridScale.snapTo(0.985f)
        gridScale.animateTo(1f, Motion.standard(Motion.MEDIUM))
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
        when (val st = state) {
            is TimelineState.Ready -> {
                val items = vm.timeline.collectAsLazyPagingItems()
                // 冷启动打点：索引版面 + 第一页数据都到位后的第一帧（相对进程启动），每个进程只记一次
                if (!firstContentFrameLogged && items.itemCount > 0 && items.peek(0) != null) {
                    LaunchedEffect(Unit) {
                        androidx.compose.runtime.withFrameNanos { }
                        // 标记放在真正等到一帧之后：这个效果在那一帧之前被取消（条件又变回 false）时，
                        // 以前标记已经置位、这一进程就再也不打点（冷启动日志约一半缺这一行）
                        if (firstContentFrameLogged) return@LaunchedEffect
                        firstContentFrameLogged = true
                        val since = android.os.SystemClock.elapsedRealtime() - android.os.Process.getStartElapsedRealtime()
                        com.agallary.util.AppLog.i(
                            "[Index] first content frame +${since}ms since process start (total=${st.layout.total})"
                        )
                        // 首屏已上屏：放行冷启动的后台同步（不再和首帧抢 CPU）
                        vm.onFirstContentFrame()
                    }
                }
                val openCb = remember {
                    { pos: Int, item: MediaItem -> latestOnOpenIndexed(pos, item, items.itemCount) }
                }
                // 版面与分页数据必须同一帧切换：同步增删后版面先到、新数据晚一两帧才到，
                // 中间那帧"新版面 + 旧数据"的 key 是错位的，LazyGrid 按 key 追位置会漂一行。
                // 所以新版面先压着，等分页条数对上了（新数据到了）再一起换；条数没变的更新直接换。
                val holder = remember { LayoutHolder() }
                val layout = when {
                    holder.shown == null || items.itemCount == st.layout.total || items.itemCount == 0 ->
                        st.layout.also { holder.shown = it }
                    else -> holder.shown!!
                }
                TimelineGrid(
                    items = items,
                    layout = layout,
                    columns = columns,
                    selection = selection,
                    onOpen = openCb,
                    gridState = gridState,
                    contentPadding = contentPadding,
                    fastScrollThreshold = 40,
                    emptyContent = { EmptyContent(vm) }
                )
            }
            is TimelineState.NoIndex -> {
                // 首次安装：索引第一次全量建立期间，用 MediaStore 分页先出首屏
                val items = vm.timelineFallback.collectAsLazyPagingItems()
                val list = items.itemSnapshotList.items
                LaunchedEffect(list) { vm.lastTimelineSnapshot = list }
                val latestList by rememberUpdatedState(list)
                val openCb = remember { { i: Int -> latestOnOpen(latestList, i) } }
                MediaGrid(
                    items = items,
                    columns = columns,
                    selection = selection,
                    onOpen = openCb,
                    gridState = gridState,
                    contentPadding = contentPadding,
                    fastScrollThreshold = 40,
                    emptyContent = { EmptyContent(vm) }
                )
            }
            TimelineState.Loading -> Unit
        }
    }
}

private var firstContentFrameLogged = false

/** 当前网格正在用的版面（普通对象，不触发重组） */
private class LayoutHolder {
    var shown: com.agallary.data.TimelineLayout? = null
}

@Composable
private fun EmptyContent(vm: GalleryViewModel) {
    EmptyState(
        title = "还没有照片",
        subtitle = "如果系统相册里有照片，请检查权限是否只授予了「部分照片」。",
        actionLabel = "刷新",
        onAction = { vm.refresh() }
    )
}
