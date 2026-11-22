package com.agallary.ui

import android.net.Uri
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.height
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.agallary.av.media.MediaCapability
import com.agallary.av.media.MediaInfo
import com.agallary.av.media.MediaKind as AvMediaKind
import com.agallary.av.media.MediaProbe
import com.agallary.av.media.MediaSniffer
import com.agallary.av.ui.AppViewModel
import com.agallary.av.ui.PlayerScreen
import com.agallary.av.ui.ViewerScreen
import com.agallary.data.MediaItem
import com.agallary.util.AppLog
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.math.abs

/**
 * 查看器宿主：图片走 AvifViewer 的 ViewerScreen，音视频走 PlayerScreen，
 * 保证 UI 与控件和 AvifViewer 完全一致（不是重新画一套）。
 *
 * 相册需要"左右滑翻页"，而 AvifViewer 的查看器是单文件查看器。
 * 这里不改它的 UI，而是在外层用「屏幕边缘滑动」翻页：
 * 起点必须在左右 48dp 内，避免和图片缩放/拖动打架。中间区域的任何手势原样交给 ViewerScreen。
 */
@Composable
fun AvViewerHost(
    items: List<MediaItem>,
    startIndex: Int,
    onBack: () -> Unit,
    /** 从隐藏相册打开：不写打开历史 */
    hidden: Boolean = false
) {
    if (items.isEmpty()) {
        LaunchedEffect(Unit) { onBack() }
        return
    }
    // 必须以 (items, startIndex) 为 key：退出动画还没播完就点开下一张时，
    // 这个组合可能被复用，不带 key 的 remember 会留住上一张的 index。
    var index by remember(items, startIndex) { mutableIntStateOf(startIndex.coerceIn(0, items.lastIndex)) }
    // 列表可能在打开后变短（刷新/删除），越界时夹到末项而不是崩溃
    val item = items[index.coerceIn(0, items.lastIndex)]

    LaunchedEffect(item.key) {
        if (AppLog.verbose) {
            AppLog.d("[Viewer] startIndex=$startIndex index=$index key=${item.key} name=${item.name} n=${items.size}")
        }
    }
    androidx.compose.runtime.CompositionLocalProvider(com.agallary.av.ui.LocalSuppressHistory provides hidden) {
        ViewerBody(
            item = item,
            canPrev = index > 0,
            canNext = index < items.lastIndex,
            onPrev = { if (index > 0) index-- },
            onNext = { if (index < items.lastIndex) index++ },
            onBack = onBack
        )
    }
}

/**
 * 时间流（索引）里打开：路由只带"点中的那条 + 它的绝对位置"，左右翻页按位置从索引读一小段。
 *
 * 开了 placeholder 后，网格里大部分位置并没有加载，不能再把"已加载列表"传给查看器；
 * 快速滚动到 2021 年点开一张，也只需要这一条和位置。点中的那条直接显示（不等任何查询），
 * 打开后先用 (卷, id) 在索引里校准位置（打开前后可能刚好同步进新照片），再按需读前后窗口。
 */
@Composable
fun IndexedViewerHost(
    start: MediaItem,
    startPosition: Int,
    loadWindow: suspend (from: Int, count: Int) -> List<MediaItem>,
    positionOf: suspend (MediaItem) -> Int?,
    count: suspend () -> Int,
    onBack: () -> Unit
) {
    val cache = remember(start.key, startPosition) { androidx.compose.runtime.mutableStateMapOf(startPosition to start) }
    var position by remember(start.key, startPosition) { mutableIntStateOf(startPosition) }
    var total by remember(start.key, startPosition) { mutableIntStateOf(startPosition + 1) }
    var calibrated by remember(start.key, startPosition) { mutableStateOf(false) }

    LaunchedEffect(start.key, startPosition) {
        val actual = positionOf(start) ?: startPosition
        total = count().coerceAtLeast(actual + 1)
        if (actual != startPosition) {
            cache.clear()
            cache[actual] = start
            position = actual
        }
        calibrated = true
        AppLog.i("[Viewer] indexed start key=${start.key} pos=$startPosition→$actual total=$total")
    }
    // 当前位置附近没缓存就读一段（前后各 30 条），翻页不等待
    LaunchedEffect(position, calibrated) {
        if (!calibrated) return@LaunchedEffect
        val need = (position - 1..position + 1).filter { it in 0 until total && it !in cache }
        if (need.isEmpty()) return@LaunchedEffect
        val from = (position - 30).coerceAtLeast(0)
        loadWindow(from, 61).forEachIndexed { i, m -> cache.putIfAbsent(from + i, m) }
    }
    val item = cache[position]
    if (item == null) {
        Box(Modifier.fillMaxSize().background(Color.Black)) {
            CircularProgressIndicator(Modifier.align(Alignment.Center), color = Color.White, strokeWidth = 2.dp)
        }
        return
    }
    LaunchedEffect(item.key) {
        if (AppLog.verbose) AppLog.d("[Viewer] indexed position=$position key=${item.key} name=${item.name} total=$total")
    }
    ViewerBody(
        item = item,
        canPrev = position > 0,
        canNext = position < total - 1,
        onPrev = { if (position > 0) position-- },
        onNext = { if (position < total - 1) position++ },
        onBack = onBack
    )
}

/** 查看器本体：一条媒体 + 屏幕边缘滑动翻页 */
@Composable
private fun ViewerBody(
    item: MediaItem,
    canPrev: Boolean,
    canNext: Boolean,
    onPrev: () -> Unit,
    onNext: () -> Unit,
    onBack: () -> Unit
) {
    val context = LocalContext.current
    val avVm: AppViewModel = viewModel()
    val latestPrev by androidx.compose.runtime.rememberUpdatedState(onPrev)
    val latestNext by androidx.compose.runtime.rememberUpdatedState(onNext)
    val latestCanPrev by androidx.compose.runtime.rememberUpdatedState(canPrev)
    val latestCanNext by androidx.compose.runtime.rememberUpdatedState(canNext)

    var mediaInfo by remember(item.key) { mutableStateOf<MediaInfo?>(null) }
    var decision by remember(item.key) { mutableStateOf<MediaCapability.Decision?>(null) }
    var displayName by remember(item.key) { mutableStateOf(item.name) }
    var probing by remember(item.key) { mutableStateOf(item.isVideo || item.isAudio) }
    var probeError by remember(item.key) { mutableStateOf<String?>(null) }
    var probeToken by remember(item.key) { mutableIntStateOf(0) }

    // 查看器设置里的「屏幕方向」：只在查看器/播放器里生效，离开时还给系统
    val viewerSettings by avVm.settings.collectAsStateWithLifecycle()
    val activity = context as? android.app.Activity
    androidx.compose.runtime.DisposableEffect(viewerSettings.screenOrientation, activity) {
        val want = when (viewerSettings.screenOrientation) {
            com.agallary.model.ScreenOrientation.PORTRAIT -> android.content.pm.ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT
            com.agallary.model.ScreenOrientation.LANDSCAPE -> android.content.pm.ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
            com.agallary.model.ScreenOrientation.SYSTEM -> android.content.pm.ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
        }
        if (activity != null && activity.requestedOrientation != want) activity.requestedOrientation = want
        onDispose {
            if (activity != null && want != android.content.pm.ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED) {
                activity.requestedOrientation = android.content.pm.ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
            }
        }
    }

    LaunchedEffect(item.key, probeToken) {
        if (!item.isVideo && !item.isAudio) return@LaunchedEffect
        probing = true
        probeError = null
        withContext(Dispatchers.IO) {
            runCatching {
                val sniff = MediaSniffer.peek(context, item.uri)
                AppLog.i("[Av] 探测：${sniff.kind} / ${sniff.container} → ${item.uri}")
                // 相册条目自带大小和文件名：不再各查一次全列游标
                val info = MediaProbe.probe(context, item.uri, sniff.container, knownSize = item.sizeBytes)
                val d = MediaCapability.decide(info)
                val fromStore = item.uri.authority == android.provider.MediaStore.AUTHORITY && item.name.isNotBlank()
                val name = if (fromStore) item.name else MediaProbe.displayName(context, item.uri)
                Triple(info, d, name)
            }.onSuccess { (info, d, name) ->
                mediaInfo = info
                decision = d
                if (name.isNotBlank()) displayName = name
            }.onFailure {
                AppLog.e("[Av] 探测失败：${it.message}")
                probeError = it.message ?: it::class.java.simpleName
            }
        }
        probing = false
    }

    Box(
        Modifier
            .fillMaxSize()
            .background(Color.Black)
            .pointerInput(Unit) {
                // 只在屏幕左右边缘起手时接管，中间区域完全不碰
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                    val edge = 48.dp.toPx()
                    val width = size.width.toFloat()
                    val fromLeft = down.position.x <= edge
                    val fromRight = down.position.x >= width - edge
                    if (!fromLeft && !fromRight) return@awaitEachGesture

                    var dx = 0f
                    var dy = 0f
                    var pointers = 1
                    var pressed: Boolean
                    do {
                        val event = awaitPointerEvent(PointerEventPass.Initial)
                        pointers = maxOf(pointers, event.changes.size)
                        event.changes.firstOrNull()?.let {
                            val delta = it.positionChange()
                            dx += delta.x
                            dy += delta.y
                        }
                        pressed = event.changes.any { it.pressed }
                    } while (pressed)

                    if (pointers == 1 && abs(dx) > 56.dp.toPx() && abs(dx) > abs(dy) * 1.2f) {
                        if (dx > 0 && latestCanPrev) latestPrev()
                        else if (dx < 0 && latestCanNext) latestNext()
                    }
                }
            }
    ) {
        when {
            item.isVideo || item.isAudio -> {
                val info = mediaInfo
                val d = decision
                if (info != null && d != null) {
                    PlayerScreen(
                        uri = item.uri,
                        info = info,
                        baseDecision = d,
                        displayName = displayName,
                        vm = avVm,
                        onBack = onBack,
                        onEnterPip = {},
                        onExitApp = onBack
                    )
                } else if (probing) {
                    CircularProgressIndicator(
                        Modifier.align(Alignment.Center),
                        color = Color.White,
                        strokeWidth = 2.dp
                    )
                } else {
                    // 探测失败（文件损坏/读不了/权限没了）：以前只剩一块黑屏
                    ProbeErrorState(
                        name = displayName,
                        message = probeError ?: "无法读取这个文件",
                        onRetry = { probeToken++ },
                        onBack = onBack
                    )
                }
            }
            else -> ViewerScreen(uri = item.uri, vm = avVm, onBack = onBack)
        }
    }
}

@Composable
private fun ProbeErrorState(name: String, message: String, onRetry: () -> Unit, onBack: () -> Unit) {
    androidx.compose.foundation.layout.Column(
        Modifier.fillMaxSize().padding(32.dp),
        verticalArrangement = androidx.compose.foundation.layout.Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        androidx.compose.material3.Text(
            "无法播放「$name」",
            color = Color.White,
            style = androidx.compose.material3.MaterialTheme.typography.titleMedium
        )
        androidx.compose.foundation.layout.Spacer(Modifier.height(10.dp))
        androidx.compose.material3.Text(
            message,
            color = Color.White.copy(alpha = 0.7f),
            style = androidx.compose.material3.MaterialTheme.typography.bodySmall
        )
        androidx.compose.foundation.layout.Spacer(Modifier.height(22.dp))
        androidx.compose.foundation.layout.Row(
            horizontalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(10.dp)
        ) {
            androidx.compose.material3.OutlinedButton(onClick = onRetry) { androidx.compose.material3.Text("重试") }
            androidx.compose.material3.OutlinedButton(onClick = onBack) { androidx.compose.material3.Text("返回") }
        }
    }
}
