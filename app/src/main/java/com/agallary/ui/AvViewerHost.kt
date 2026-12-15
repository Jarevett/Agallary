package com.agallary.ui

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.res.Configuration
import android.net.Uri
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.agallary.R
import com.agallary.av.media.MediaCapability
import com.agallary.av.media.MediaInfo
import com.agallary.av.media.MediaProbe
import com.agallary.av.media.MediaSniffer
import com.agallary.av.media.TrackInfo
import com.agallary.av.ui.AppViewModel
import com.agallary.av.ui.LocalSuppressHistory
import com.agallary.av.ui.PlayerOrientationLogic
import com.agallary.av.ui.PlayerScreen
import com.agallary.av.ui.ViewerScreen
import com.agallary.data.MediaItem
import com.agallary.ui.icons.AppIcons
import com.agallary.ui.theme.GalleryTokens
import com.agallary.ui.theme.GlassEdge
import com.agallary.ui.theme.glassCard
import com.agallary.ui.theme.glassSurface
import com.agallary.ui.theme.rememberUiFormFactor
import com.agallary.ui.theme.tabular
import com.agallary.util.AppLog
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * 查看器宿主（需求 R4-1 & R4-4）：
 *
 * - 使用 Compose Foundation `HorizontalPager`（`beyondViewportPageCount = 1`, `pageSpacing = 16.dp`）
 *   实现 iOS / 小米相册级的 1:1 跟手平整滑页：相邻 ±1 媒体在离屏页已提前就绪，手指拖动时并排平整平移，
 *   绝不出现「松手切换后才开始加载」的闪白或卡顿；
 * - 音视频资源克制：仅当前停稳活跃页（`settledPage == page`）挂载 ExoPlayer，离屏相邻视频/音频页
 *   只渲染轻量封面预览（零额外解码器占用）；
 * - 第 0 帧零闪屏（R4-4）：点击视频与音频均通过 `quickVideoInfo` / `quickAudioInfo` 在第 0 帧直接挂载
 *   完整 `PlayerScreen`（封面图 + 顶部文件名/按钮 + 底部悬浮毛玻璃 Dock 同帧呈现），后台 `MediaProbe` 静默补全元信息。
 */
@Composable
fun AvViewerHost(
    items: List<MediaItem>,
    startIndex: Int,
    onBack: () -> Unit,
    /** 从隐藏媒体打开：不写打开历史与续播进度 */
    hidden: Boolean = false,
    /** 从「最近删除」打开：查看器内删除走永久删除（createDeleteRequest） */
    permanentDelete: Boolean = false,
    /** 将当前媒体加入媒体库（图片/视频/音频） */
    onAddToLibrary: ((MediaItem) -> Unit)? = null,
    /** 隐藏当前媒体（图片/视频/音频） */
    onHideItem: ((MediaItem) -> Unit)? = null,
    /** 从「最近删除」或「隐藏媒体」恢复当前媒体 */
    onRestoreItem: ((MediaItem) -> Unit)? = null,
    /** 查看器内删除成功后的通知回调 */
    onDeletedItem: ((MediaItem) -> Unit)? = null,
    /** 加密隐藏媒体按需解密：返回可读的临时 Uri（file:// 或 content://），普通项返回 null 使用原 item.uri */
    resolveMediaUri: (suspend (MediaItem) -> Uri?)? = null,
    /** 切换条目或退出查看器时清理临时解密文件 */
    onReleaseMediaUri: ((Uri) -> Unit)? = null,
    /** 编辑当前静态图片回调（2.3.0 路由到 PhotoEditorScreen） */
    onEditItem: ((MediaItem) -> Unit)? = null,
    /** AI 标签手动修改回调（2.4.0，Lite 版不触发） */
    onAiTagsUpdated: ((Uri, Set<com.agallary.ai.AiTag>) -> Unit)? = null,
    /** 是否启用预测性返回手势（外部「打开方式」且返回即 finish Activity 时可交由系统接管） */
    predictiveBackEnabled: Boolean = true,
    /** 预测性返回进度（0f..1f），用于外层宿主同步显露底层页面 */
    onPredictiveBackProgress: ((Float) -> Unit)? = null
) {
    if (items.isEmpty()) {
        LaunchedEffect(Unit) { onBack() }
        return
    }
    val avVm: AppViewModel = viewModel()
    val initialItem = items.getOrNull(startIndex.coerceIn(0, items.lastIndex))
    var activeMediaIsHdr by remember(items, startIndex) {
        mutableStateOf(initialItem?.isImage == true && com.agallary.decode.HdrSyncProbe.isCachedHdr(initialItem.uri) == true)
    }
    ViewerOrientationEffect(avVm)
    ViewerHdrWindowEffect(avVm, activeMediaIsHdr)

    // 以 (items, startIndex) 为 key：退出动画还没播完就点开下一张时，保证从新的 startIndex 开始
    key(items, startIndex) {
        val safeStart = startIndex.coerceIn(0, items.lastIndex)
        val pagerState = rememberPagerState(initialPage = safeStart) { items.size }
        var sharedChromeVisible by remember { mutableStateOf(true) }
        var activePageLocked by remember { mutableStateOf(false) }

        val dismissProgress = remember { mutableFloatStateOf(0f) }

        LaunchedEffect(pagerState.currentPage) {
            activePageLocked = false
            dismissProgress.floatValue = 0f
            val cur = items.getOrNull(pagerState.currentPage)
            // 切页时仅对静态图读取 HdrSyncProbe 缓存；视频走 MediaCodec dataspace 直出 HDR，不触碰 window.colorMode 防闪屏
            activeMediaIsHdr = cur?.isImage == true && com.agallary.decode.HdrSyncProbe.isCachedHdr(cur.uri) == true
            if (cur != null) {
                AppLog.i("[Viewer] pager page=${pagerState.currentPage}/${items.size} key=${cur.key} name=${cur.name}")
            }
        }

        val activeItem = items.getOrNull(pagerState.currentPage) ?: initialItem
        val backdropColor = if (activeItem?.isVideo == true) Color.Black else MaterialTheme.colorScheme.background
        CompositionLocalProvider(LocalSuppressHistory provides hidden) {
            com.agallary.ui.components.PredictiveBackContainer(
                enabled = predictiveBackEnabled,
                onBack = onBack,
                tag = "AvViewerHost",
                style = com.agallary.ui.components.PredictiveBackStyle.VIEWER,
                drawBackdropScrim = true,
                scrimBaseColor = Color.Black,
                onProgressChange = onPredictiveBackProgress
            ) {
            Box(Modifier.fillMaxSize()) {
                Box(
                    Modifier
                        .fillMaxSize()
                        .graphicsLayer { alpha = (1f - dismissProgress.floatValue * 0.85f).coerceIn(0.15f, 1f) }
                        .background(backdropColor)
                )
                HorizontalPager(
                    state = pagerState,
                    modifier = Modifier.fillMaxSize(),
                    beyondViewportPageCount = 1,
                    pageSpacing = 16.dp,
                    userScrollEnabled = !activePageLocked,
                    key = { page -> items.getOrNull(page)?.key ?: page }
                ) { page ->
                    val item = items.getOrNull(page) ?: return@HorizontalPager
                    val isActive = page == pagerState.currentPage
                    val isSettled = page == pagerState.settledPage
                    val isScrolling = pagerState.isScrollInProgress
                    ViewerPage(
                        item = item,
                        prevItem = items.getOrNull(page - 1),
                        nextItem = items.getOrNull(page + 1),
                        canPrev = page > 0,
                        canNext = page < items.lastIndex,
                        isActivePage = isActive,
                        isSettledPage = isSettled,
                        isPagerScrolling = isScrolling,
                        chromeVisible = sharedChromeVisible,
                        onChromeVisibleChange = { sharedChromeVisible = it },
                        onLockedChange = { if (isActive) activePageLocked = it },
                        onHdrContentChange = { if (isActive) activeMediaIsHdr = it },
                        onDismissProgress = { p -> if (isActive) dismissProgress.floatValue = p },
                        avVm = avVm,
                        onBack = onBack,
                        hidden = hidden,
                        permanentDelete = permanentDelete,
                        onAddToLibrary = onAddToLibrary,
                        onHideItem = onHideItem,
                        onRestoreItem = onRestoreItem,
                        onDeletedItem = onDeletedItem,
                        resolveMediaUri = resolveMediaUri,
                        onReleaseMediaUri = onReleaseMediaUri,
                        onEditItem = onEditItem,
                        onAiTagsUpdated = onAiTagsUpdated
                    )
                }
            }
            }
        }
    }
}

/**
 * 时间流（万级索引）查看器宿主：
 *
 * 路由只带"点中的那条 + 它的绝对位置"，HorizontalPager 的 `pageCount` 直接对齐索引 `total`，
 * 随 `pagerState.currentPage` 提前预取 ±30 条窗口进内存缓存，保证 12,000+ 大库任意位置点开
 * 都能与相邻媒体 1:1 跟手平整左右滑动。
 */
@Composable
fun IndexedViewerHost(
    start: MediaItem,
    startPosition: Int,
    loadWindow: suspend (from: Int, count: Int) -> List<MediaItem>,
    positionOf: suspend (MediaItem) -> Int?,
    count: suspend () -> Int,
    onBack: () -> Unit,
    onAddToLibrary: ((MediaItem) -> Unit)? = null,
    onHideItem: ((MediaItem) -> Unit)? = null,
    onDeletedItem: ((MediaItem) -> Unit)? = null,
    onEditItem: ((MediaItem) -> Unit)? = null,
    onAiTagsUpdated: ((Uri, Set<com.agallary.ai.AiTag>) -> Unit)? = null,
    predictiveBackEnabled: Boolean = true,
    onPredictiveBackProgress: ((Float) -> Unit)? = null
) {
    val avVm: AppViewModel = viewModel()
    var activeMediaIsHdr by remember(start.key) {
        mutableStateOf(start.isImage && com.agallary.decode.HdrSyncProbe.isCachedHdr(start.uri) == true)
    }
    ViewerOrientationEffect(avVm)
    ViewerHdrWindowEffect(avVm, activeMediaIsHdr)

    key(start.key, startPosition) {
        val cache = remember { mutableStateMapOf(startPosition to start) }
        var total by remember { mutableIntStateOf(startPosition + 1) }
        var calibrated by remember { mutableStateOf(false) }
        val pagerState = rememberPagerState(initialPage = startPosition) { total }
        var sharedChromeVisible by remember { mutableStateOf(true) }
        var activePageLocked by remember { mutableStateOf(false) }

        LaunchedEffect(start.key, startPosition) {
            val actual = positionOf(start) ?: startPosition
            total = count().coerceAtLeast(actual + 1)
            if (actual != startPosition) {
                cache.clear()
                cache[actual] = start
                pagerState.scrollToPage(actual)
            }
            // 校准后立刻预取首屏 ±30 窗口，让 beyondViewportPageCount=1 的 ±1 相邻页第一时间完成预渲染
            val from = (actual - 30).coerceAtLeast(0)
            loadWindow(from, 61).forEachIndexed { i, m -> cache.putIfAbsent(from + i, m) }
            calibrated = true
            AppLog.i("[Viewer] indexed pager start key=${start.key} pos=$startPosition→$actual total=$total")
        }

        val dismissProgress = remember { mutableFloatStateOf(0f) }

        // 随滑页提前预取（±5 触发 ±30 窗口），连续快速翻页时相邻页永远已缓存
        LaunchedEffect(pagerState.currentPage, calibrated) {
            activePageLocked = false
            dismissProgress.floatValue = 0f
            val cur = pagerState.currentPage
            val curItem = cache[cur]
            activeMediaIsHdr = curItem?.isImage == true && com.agallary.decode.HdrSyncProbe.isCachedHdr(curItem.uri) == true
            curItem?.let { m ->
                AppLog.i("[Viewer] indexed pager page=$cur/$total key=${m.key} name=${m.name}")
            }
            if (!calibrated) return@LaunchedEffect
            val need = (cur - 5..cur + 5).any { it in 0 until total && it !in cache }
            if (!need) return@LaunchedEffect
            val from = (cur - 30).coerceAtLeast(0)
            loadWindow(from, 61).forEachIndexed { i, m -> cache.putIfAbsent(from + i, m) }
        }

        val activeItem = cache[pagerState.currentPage] ?: start
        val backdropColor = if (activeItem.isVideo) Color.Black else MaterialTheme.colorScheme.background
        com.agallary.ui.components.PredictiveBackContainer(
            enabled = predictiveBackEnabled,
            onBack = onBack,
            tag = "IndexedViewerHost",
            style = com.agallary.ui.components.PredictiveBackStyle.VIEWER,
            drawBackdropScrim = true,
            scrimBaseColor = Color.Black,
            onProgressChange = onPredictiveBackProgress
        ) {
        Box(Modifier.fillMaxSize()) {
            Box(
                Modifier
                    .fillMaxSize()
                    .graphicsLayer { alpha = (1f - dismissProgress.floatValue * 0.85f).coerceIn(0.15f, 1f) }
                    .background(backdropColor)
            )
            HorizontalPager(
                state = pagerState,
                modifier = Modifier.fillMaxSize(),
                beyondViewportPageCount = 1,
                pageSpacing = 16.dp,
                userScrollEnabled = !activePageLocked,
                // 用稳定的绝对索引做 Pager key，避免异步窗口加载补齐条目时触发 Pager 页位移
                key = { page -> page }
            ) { page ->
                val item = cache[page]
                if (item == null) {
                    Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
                        CircularProgressIndicator(
                            Modifier.align(Alignment.Center),
                            color = MaterialTheme.colorScheme.primary,
                            strokeWidth = 2.dp
                        )
                    }
                    return@HorizontalPager
                }
                val isActive = page == pagerState.currentPage
                val isSettled = page == pagerState.settledPage
                val isScrolling = pagerState.isScrollInProgress
                key(item.key) {
                    ViewerPage(
                        item = item,
                        prevItem = cache[page - 1],
                        nextItem = cache[page + 1],
                        canPrev = page > 0,
                        canNext = page < total - 1,
                        isActivePage = isActive,
                        isSettledPage = isSettled,
                        isPagerScrolling = isScrolling,
                        chromeVisible = sharedChromeVisible,
                        onChromeVisibleChange = { sharedChromeVisible = it },
                        onLockedChange = { if (isActive) activePageLocked = it },
                        onHdrContentChange = { if (isActive) activeMediaIsHdr = it },
                        onDismissProgress = { p -> if (isActive) dismissProgress.floatValue = p },
                        avVm = avVm,
                        onBack = onBack,
                        onAddToLibrary = onAddToLibrary,
                        onHideItem = onHideItem,
                        onDeletedItem = onDeletedItem,
                        onEditItem = onEditItem,
                        onAiTagsUpdated = onAiTagsUpdated
                    )
                }
            }
        }
        }
    }
}

/** 查看器设置里的「屏幕方向」：整个宿主只生效一次，离开时无条件归还系统（防止播放页切横屏后残留） */
@Composable
private fun ViewerOrientationEffect(avVm: AppViewModel) {
    val context = LocalContext.current
    val viewerSettings by avVm.settings.collectAsStateWithLifecycle()
    val configuration = androidx.compose.ui.platform.LocalConfiguration.current
    val isLargeScreen = configuration.smallestScreenWidthDp >= 600
    val activity = remember(context) { context.findHostActivity() }
    DisposableEffect(viewerSettings.screenOrientation, activity, isLargeScreen) {
        // Android 16+ (API 36+) 在 sw>=600dp 大屏设备上系统会忽略方向锁，跳过写入避免无意义的重建/告警
        val skipOrientationLock = android.os.Build.VERSION.SDK_INT >= 36 && isLargeScreen
        val want = PlayerOrientationLogic.baselineOrientation(viewerSettings.screenOrientation)
        if (!skipOrientationLock && activity != null && activity.requestedOrientation != want) {
            activity.requestedOrientation = want
        }
        onDispose {
            if (!skipOrientationLock && activity != null &&
                activity.requestedOrientation != android.content.pm.ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
            ) {
                activity.requestedOrientation = android.content.pm.ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
            }
        }
    }
}

/**
 * 查看器宿主级 HDR 窗口色彩模式管理（2.2.0 联动 DisplayHdrCapability）：
 * - 仅当屏幕物理支持真 HDR（`canRenderTrueHdr`）、用户开启 HDR 且当前媒体为 HDR 时启用 `COLOR_MODE_HDR` / `desiredHdrHeadroom = 0f`；
 * - 在非 HDR LCD 屏、关闭 HDR 开关或浏览普通 SDR 媒体时严格保持 `COLOR_MODE_DEFAULT` / `desiredHdrHeadroom = 1f`，
 *   彻底消灭 LCD 屏幕被 SurfaceFlinger 压暗 50–75% 的问题。
 */
@Composable
private fun ViewerHdrWindowEffect(avVm: AppViewModel, activeMediaIsHdr: Boolean) {
    val context = LocalContext.current
    val viewerSettings by avVm.settings.collectAsStateWithLifecycle()
    val hdrInfo = com.agallary.util.DisplayHdrCapability.rememberDisplayHdrInfo()
    val activity = remember(context) { context.findHostActivity() }
    val powerSaveSuppressHdr = com.agallary.ui.theme.LocalPowerSaveDisableHdr.current
    val effectiveUserHdr = com.agallary.data.PowerSavePolicy.effectiveHdrEnabled(
        userHdrEnabled = viewerSettings.hdrEnabled,
        isPowerSave = powerSaveSuppressHdr,
        disableHdrOnPowerSave = true
    )
    val wantWindowHdr = hdrInfo.effectiveHdr(effectiveUserHdr) && activeMediaIsHdr

    if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O && activity != null) {
        androidx.compose.runtime.SideEffect {
            val targetMode = if (wantWindowHdr) {
                android.content.pm.ActivityInfo.COLOR_MODE_HDR
            } else {
                android.content.pm.ActivityInfo.COLOR_MODE_DEFAULT
            }
            val prevMode = activity.window.colorMode
            if (prevMode != targetMode) {
                activity.window.colorMode = targetMode
                AppLog.i(
                    "[HDR] host_window_mode $prevMode->$targetMode wantWindowHdr=$wantWindowHdr " +
                        "canTrueHdr=${hdrInfo.canRenderTrueHdr} curRatio=${"%.2f".format(hdrInfo.hdrSdrRatio)} " +
                        "maxRatio=${"%.2f".format(hdrInfo.maxHdrSdrRatio)}"
                )
            }
            if (android.os.Build.VERSION.SDK_INT >= 35) {
                val desired = if (wantWindowHdr) 0f else 1f
                if (activity.window.desiredHdrHeadroom != desired) {
                    activity.window.desiredHdrHeadroom = desired
                }
            }
        }
    }

    DisposableEffect(activity) {
        onDispose {
            if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O && activity != null) {
                val w = activity.window
                if (w.colorMode != android.content.pm.ActivityInfo.COLOR_MODE_DEFAULT) {
                    w.colorMode = android.content.pm.ActivityInfo.COLOR_MODE_DEFAULT
                }
                if (android.os.Build.VERSION.SDK_INT >= 35 && w.desiredHdrHeadroom != 1f) {
                    w.desiredHdrHeadroom = 1f
                }
            }
        }
    }
}

private tailrec fun Context.findHostActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findHostActivity()
    else -> null
}

/** HorizontalPager 内的单页媒体：图片走 ViewerScreen，活跃音视频第 0 帧直接挂 PlayerScreen，离屏音视频显示轻量封面 */
@Composable
private fun ViewerPage(
    item: MediaItem,
    prevItem: MediaItem?,
    nextItem: MediaItem?,
    canPrev: Boolean,
    canNext: Boolean,
    isActivePage: Boolean,
    isSettledPage: Boolean,
    isPagerScrolling: Boolean = false,
    chromeVisible: Boolean,
    onChromeVisibleChange: (Boolean) -> Unit,
    onLockedChange: (Boolean) -> Unit,
    onHdrContentChange: (Boolean) -> Unit = {},
    onDismissProgress: ((Float) -> Unit)? = null,
    avVm: AppViewModel,
    onBack: () -> Unit,
    hidden: Boolean = false,
    permanentDelete: Boolean = false,
    onAddToLibrary: ((MediaItem) -> Unit)? = null,
    onHideItem: ((MediaItem) -> Unit)? = null,
    onRestoreItem: ((MediaItem) -> Unit)? = null,
    onDeletedItem: ((MediaItem) -> Unit)? = null,
    resolveMediaUri: (suspend (MediaItem) -> Uri?)? = null,
    onReleaseMediaUri: ((Uri) -> Unit)? = null,
    onEditItem: ((MediaItem) -> Unit)? = null,
    onAiTagsUpdated: ((Uri, Set<com.agallary.ai.AiTag>) -> Unit)? = null
) {
    val context = LocalContext.current
    val scheme = MaterialTheme.colorScheme
    val openStartElapsedMs = remember(item.key) { android.os.SystemClock.elapsedRealtime() }
    val latestResolve by rememberUpdatedState(resolveMediaUri)
    val latestRelease by rememberUpdatedState(onReleaseMediaUri)

    // 需求 R3-5 / R4-4：视频第 0 帧同步取网格内存缓存缩略图做封面，未命中时 3–10ms 极速读 thumbs_v2
    val instantVideoPoster = remember(item.key) {
        if (item.isVideo) com.agallary.util.Thumbnails.peekMemoryThumb(context, item) else null
    }
    var videoPoster by remember(item.key) { mutableStateOf(instantVideoPoster) }
    LaunchedEffect(item.key) {
        if (item.isVideo && videoPoster == null) {
            val disk = com.agallary.util.Thumbnails.readDiskThumbFast(context, item)
            if (disk != null) videoPoster = disk
        }
    }

    // 需求 R4-4：第 0 帧直接基于 MediaItem 构造初始音视频元信息，无需等待 MediaProbe 即可同帧渲染完整 UI 与 Dock
    val provisionalVideoInfo = remember(item.key) { if (item.isVideo) quickVideoInfo(item) else null }
    val provisionalVideoDecision = remember(item.key) {
        if (item.isVideo) MediaCapability.Decision(MediaCapability.Channel.HARDWARE, "探测中…") else null
    }
    val provisionalAudioInfo = remember(item.key) { if (item.isAudio) quickAudioInfo(item) else null }
    val provisionalAudioDecision = remember {
        MediaCapability.Decision(MediaCapability.Channel.NONE, "纯音频，无需视频解码")
    }

    // 加密隐藏媒体：仅活跃页按需解密到临时缓存文件，切走或离开立刻清理，保障安全与省电
    val needsResolve = resolveMediaUri != null && (hidden || item.uri.scheme == "vault")
    var resolvedUri by remember(item.key, needsResolve) { mutableStateOf<Uri?>(if (needsResolve) null else item.uri) }
    var resolving by remember(item.key, needsResolve) { mutableStateOf(false) }
    var resolveError by remember(item.key, needsResolve) { mutableStateOf<String?>(null) }
    var resolveToken by remember(item.key) { mutableIntStateOf(0) }

    LaunchedEffect(item.key, needsResolve, isActivePage, resolveToken) {
        if (!needsResolve) {
            resolvedUri = item.uri
            resolving = false
            resolveError = null
            return@LaunchedEffect
        }
        if (!isActivePage) {
            resolvedUri = null
            resolving = false
            resolveError = null
            return@LaunchedEffect
        }
        resolving = true
        resolveError = null
        var created: Uri? = null
        try {
            val u = withContext(Dispatchers.IO) { latestResolve?.invoke(item) }
            created = u
            resolvedUri = u ?: item.uri
            resolving = false
        } catch (c: kotlinx.coroutines.CancellationException) {
            if (created != null && created != item.uri) {
                runCatching { latestRelease?.invoke(created) }
            }
            throw c
        } catch (t: Throwable) {
            AppLog.e("[Viewer] 解密隐藏媒体失败 key=${item.key}：${t.message}")
            resolveError = t.message ?: "无法解密该媒体"
            resolving = false
        }
    }

    DisposableEffect(item.key, resolvedUri, needsResolve) {
        val temp = resolvedUri
        val shouldRelease = needsResolve && temp != null && temp != item.uri
        onDispose {
            if (shouldRelease && temp != null) {
                runCatching { latestRelease?.invoke(temp) }
            }
        }
    }

    val activeUri = resolvedUri
    var mediaInfo by remember(item.key, activeUri) { mutableStateOf<MediaInfo?>(null) }
    var decision by remember(item.key, activeUri) { mutableStateOf<MediaCapability.Decision?>(null) }
    var displayName by remember(item.key) { mutableStateOf(item.name) }
    var probeError by remember(item.key, activeUri) { mutableStateOf<String?>(null) }
    var probeToken by remember(item.key) { mutableIntStateOf(0) }

    // 仅当前停稳页对音视频做后台 MediaProbe（静默补全精确编码/机型/DV5 信息，绝不阻塞第 0 帧 UI）
    LaunchedEffect(item.key, activeUri, isSettledPage, probeToken) {
        if (!isSettledPage || (!item.isVideo && !item.isAudio)) return@LaunchedEffect
        val targetUri = activeUri ?: return@LaunchedEffect
        if (mediaInfo != null && probeToken == 0) return@LaunchedEffect
        probeError = null
        withContext(Dispatchers.IO) {
            runCatching {
                val sniff = MediaSniffer.peek(context, targetUri)
                AppLog.i("[Av] 探测：${sniff.kind} / ${sniff.container} → $targetUri")
                val info = MediaProbe.probe(context, targetUri, sniff.container, knownSize = item.sizeBytes)
                val d = MediaCapability.decide(info)
                val fromStore = targetUri.authority == android.provider.MediaStore.AUTHORITY && item.name.isNotBlank()
                val name = when {
                    hidden && item.name.isNotBlank() -> item.name
                    fromStore -> item.name
                    item.name.isNotBlank() && targetUri.scheme == "file" -> item.name
                    else -> MediaProbe.displayName(context, targetUri)
                }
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
    }

    // 2.4.2 视频零闪屏：SurfaceView 播 HDR10/HLG/DV 视频由 MediaCodec dataspace 直出真 HDR，
    // 严禁异步 MediaProbe 返回后翻 Activity window.colorMode(DEFAULT→HDR) 迫使 SurfaceFlinger 重建缓冲闪屏；
    // 仅 HDR 静态图需要 COLOR_MODE_HDR，音视频页统一上报 false。
    LaunchedEffect(isActivePage, item.isVideo, item.isAudio) {
        if (isActivePage && (item.isVideo || item.isAudio)) {
            onHdrContentChange(false)
        }
    }

    Box(
        Modifier
            .fillMaxSize()
            .then(if (item.isVideo) Modifier.background(Color.Black) else Modifier)
    ) {
        when {
            needsResolve && !isActivePage -> {
                // 离屏隐藏项：未划入前不解密，保持干净背景占位
                Box(Modifier.fillMaxSize().background(if (item.isVideo) Color.Black else scheme.background))
            }

            resolving -> {
                CircularProgressIndicator(
                    Modifier.align(Alignment.Center),
                    color = if (item.isVideo) Color.White else scheme.primary,
                    strokeWidth = 2.dp
                )
            }

            resolveError != null || activeUri == null -> {
                ProbeErrorState(
                    name = displayName,
                    message = resolveError ?: "无法读取这个文件",
                    onRetry = { resolveToken++ },
                    onBack = onBack
                )
            }

            item.isVideo || item.isAudio -> {
                if (!isSettledPage) {
                    // 需求 R4-1：离屏相邻音视频页只渲染轻量封面与基础框体，不创建多余 ExoPlayer
                    if (item.isVideo) {
                        VideoPreviewPage(
                            name = displayName,
                            container = provisionalVideoInfo?.container ?: "视频",
                            durationMs = item.durationMs,
                            posterBitmap = videoPoster,
                            chromeVisible = chromeVisible,
                            onBack = onBack
                        )
                    } else {
                        AudioPreviewPage(
                            name = displayName,
                            container = provisionalAudioInfo?.container ?: "音频",
                            durationMs = item.durationMs,
                            chromeVisible = chromeVisible,
                            onBack = onBack
                        )
                    }
                } else {
                    val info = mediaInfo ?: if (item.isVideo) provisionalVideoInfo else provisionalAudioInfo
                    val d = decision ?: if (item.isVideo) provisionalVideoDecision else provisionalAudioDecision
                    if (info != null && d != null) {
                        key(item.key, activeUri) {
                            PlayerScreen(
                                uri = activeUri,
                                info = info,
                                baseDecision = d,
                                displayName = displayName,
                                vm = avVm,
                                onBack = onBack,
                                onEnterPip = {},
                                onExitApp = onBack,
                                bookmarkUri = item.uri,
                                onAddToLibrary = onAddToLibrary?.let { cb -> { cb(item) } },
                                onHideItem = onHideItem?.let { cb -> { cb(item) } },
                                onLockedChange = onLockedChange,
                                permanentDelete = permanentDelete,
                                onRestoreItem = onRestoreItem?.let { cb -> { cb(item) } },
                                posterBitmap = if (item.isVideo) videoPoster else null,
                                openStartElapsedMs = openStartElapsedMs,
                                isProvisional = mediaInfo == null,
                                externalControlsVisible = chromeVisible,
                                onControlsVisibleChange = onChromeVisibleChange,
                                onDeletedItem = onDeletedItem?.let { cb -> { cb(item) } }
                            )
                        }
                    } else {
                        ProbeErrorState(
                            name = displayName,
                            message = probeError ?: "无法读取这个文件",
                            onRetry = { probeToken++ },
                            onBack = onBack
                        )
                    }
                }
            }

            else -> ViewerScreen(
                uri = activeUri,
                vm = avVm,
                onBack = onBack,
                onSwipeLeft = null,
                onSwipeRight = null,
                canSwipeLeft = canNext,
                canSwipeRight = canPrev,
                displayNameOverride = item.name.takeIf { it.isNotBlank() },
                knownSizeBytes = item.sizeBytes,
                bookmarkUri = item.uri,
                permanentDelete = permanentDelete,
                onAddToLibrary = onAddToLibrary?.let { cb -> { cb(item) } },
                onHideItem = onHideItem?.let { cb -> { cb(item) } },
                onRestoreItem = onRestoreItem?.let { cb -> { cb(item) } },
                onDeletedItem = onDeletedItem?.let { cb -> { cb(item) } },
                mediaItem = item,
                prevItem = prevItem,
                nextItem = nextItem,
                isActivePage = isActivePage,
                isSettledPage = isSettledPage,
                isPagerScrolling = isPagerScrolling,
                pagerManaged = true,
                externalChromeVisible = chromeVisible,
                onChromeVisibleChange = onChromeVisibleChange,
                onDismissProgress = onDismissProgress,
                onLockedChange = onLockedChange,
                onHdrContentChange = onHdrContentChange,
                onEdit = if (hidden || permanentDelete) null else onEditItem,
                onAiTagsUpdated = if (hidden || permanentDelete || !com.agallary.BuildConfig.ENABLE_AI) null else onAiTagsUpdated
            )
        }
    }
}

/** 离屏相邻视频页轻量预览：铺满缓存缩略图 + 对齐 PlayerScreen 的顶栏与底栏骨架，零 ExoPlayer 占用 */
@Composable
private fun VideoPreviewPage(
    name: String,
    container: String,
    durationMs: Long,
    posterBitmap: android.graphics.Bitmap?,
    chromeVisible: Boolean,
    onBack: () -> Unit
) {
    val scheme = MaterialTheme.colorScheme
    val formFactor = rememberUiFormFactor()
    val isLandscape = formFactor.isLandscape
    val hideBars = formFactor.hideVideoBarsWhenChromeVisible
    val density = LocalDensity.current
    val layoutDirection = LocalLayoutDirection.current
    val sysBars = WindowInsets.systemBars
    val cutouts = WindowInsets.displayCutout
    val topInset = with(density) {
        maxOf(if (hideBars) 0 else sysBars.getTop(density), cutouts.getTop(density)).toDp()
    }
    val bottomInset = with(density) {
        maxOf(if (hideBars) 0 else sysBars.getBottom(density), cutouts.getBottom(density)).toDp()
    }
    val startInset = with(density) { maxOf(cutouts.getLeft(density, layoutDirection), sysBars.getLeft(density, layoutDirection)).toDp() }
    val endInset = with(density) { maxOf(cutouts.getRight(density, layoutDirection), sysBars.getRight(density, layoutDirection)).toDp() }

    // 离屏/滑页过渡预览页不分配独立 Haze 离屏层，零额外显存与翻页 GPU 抖动
    Box(Modifier.fillMaxSize().background(Color.Black)) {
        Box(Modifier.fillMaxSize()) {
            val posterImg = remember(posterBitmap) { posterBitmap?.asImageBitmap() }
            if (posterImg != null) {
                Image(
                    bitmap = posterImg,
                    contentDescription = null,
                    contentScale = ContentScale.Fit,
                    modifier = Modifier.fillMaxSize()
                )
            }
        }
        if (chromeVisible) {
            if (formFactor.usePlayerFloatingTopPills) {
                Row(
                    Modifier
                        .align(Alignment.TopStart)
                        .padding(
                            top = topInset + formFactor.playerTopOffset,
                            start = startInset + formFactor.playerTopEdgePadding,
                            end = endInset + formFactor.playerTopEdgePadding
                        )
                        .height(formFactor.playerTopPillHeight)
                        .glassSurface(null, shape = CircleShape, solidColor = scheme.surface.copy(alpha = 0.94f), edge = GlassEdge.Outline)
                        .padding(
                            start = if (formFactor.isTablet) 4.dp else 2.dp,
                            end = if (formFactor.isTablet) 16.dp else 12.dp
                        ),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    IconButton(onClick = onBack, modifier = Modifier.size(formFactor.playerTopButtonSize)) {
                        Icon(
                            AppIcons.ArrowBack,
                            contentDescription = stringResource(R.string.cd_back),
                            tint = scheme.onSurface,
                            modifier = Modifier.size(formFactor.playerTopBackIconSize)
                        )
                    }
                    Text(
                        name,
                        color = scheme.onSurface,
                        style = MaterialTheme.typography.titleMedium.copy(fontSize = formFactor.playerTopTitleFontSize),
                        maxLines = 1,
                        softWrap = false,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.widthIn(max = formFactor.playerTopTitleMaxWidth)
                    )
                    Spacer(Modifier.width(if (formFactor.isTablet) 12.dp else 8.dp))
                    Text(
                        container,
                        color = scheme.onSurfaceVariant,
                        style = MaterialTheme.typography.labelSmall.copy(fontSize = if (formFactor.isTablet) 13.sp else 11.sp),
                        maxLines = 1
                    )
                }

                Box(
                    Modifier
                        .align(Alignment.BottomCenter)
                        .padding(
                            start = formFactor.playerTopEdgePadding + startInset,
                            end = formFactor.playerTopEdgePadding + endInset,
                            bottom = formFactor.playerDockBottomPadding + bottomInset
                        )
                        .widthIn(max = formFactor.playerDockMaxWidth)
                        .fillMaxWidth()
                        .height(formFactor.playerDockHeight)
                        .glassSurface(
                            state = null,
                            shape = CircleShape,
                            solidColor = scheme.surfaceVariant.copy(alpha = 0.94f),
                            edge = GlassEdge.Outline
                        )
                        .padding(horizontal = if (formFactor.isTablet) 18.dp else 12.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Row(
                        Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(if (formFactor.isTablet) 14.dp else 10.dp)
                    ) {
                        Box(
                            Modifier
                                .size(formFactor.playerPlayButtonSize)
                                .clip(CircleShape)
                                .background(scheme.primary.copy(alpha = 0.22f)),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                Icons.Default.PlayArrow,
                                contentDescription = null,
                                tint = scheme.onSurface,
                                modifier = Modifier.size(formFactor.playerPlayIconSize)
                            )
                        }
                        Text(
                            "00:00",
                            color = scheme.onSurfaceVariant,
                            style = MaterialTheme.typography.labelSmall.tabular().copy(fontSize = formFactor.playerTimeFontSize)
                        )
                        Box(
                            Modifier
                                .weight(1f)
                                .height(formFactor.playerSeekTrackHeight)
                                .clip(CircleShape)
                                .background(scheme.onSurface.copy(alpha = 0.22f))
                        )
                        Text(
                            formatPreviewDuration(durationMs),
                            color = scheme.onSurfaceVariant,
                            style = MaterialTheme.typography.labelSmall.tabular().copy(fontSize = formFactor.playerTimeFontSize)
                        )
                    }
                }
            } else {
                Column(
                    Modifier
                        .align(Alignment.TopCenter)
                        .fillMaxWidth()
                        .glassSurface(null, solidColor = scheme.surface, edge = GlassEdge.Bottom)
                        .padding(top = topInset, start = startInset, end = endInset)
                ) {
                    Row(
                        Modifier.fillMaxWidth().padding(start = 2.dp, end = 12.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        IconButton(onClick = onBack) {
                            Icon(AppIcons.ArrowBack, contentDescription = stringResource(R.string.cd_back), tint = scheme.onSurface)
                        }
                        Text(
                            name,
                            color = scheme.onSurface,
                            style = MaterialTheme.typography.titleMedium.copy(fontSize = 15.sp),
                            maxLines = 1,
                            softWrap = false,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f)
                        )
                    }
                    Row(
                        Modifier.fillMaxWidth().padding(start = 12.dp, end = 12.dp, bottom = 10.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(container, color = scheme.onSurfaceVariant, style = MaterialTheme.typography.labelSmall, maxLines = 1)
                    }
                }

                Box(
                    Modifier
                        .align(Alignment.BottomCenter)
                        .padding(start = 16.dp + startInset, end = 16.dp + endInset, bottom = 14.dp + bottomInset)
                        .widthIn(max = 520.dp)
                        .fillMaxWidth()
                        .glassSurface(
                            state = null,
                            shape = GalleryTokens.DockShape,
                            solidColor = scheme.surfaceVariant.copy(alpha = 0.94f),
                            edge = GlassEdge.Outline
                        )
                        .padding(horizontal = 16.dp, vertical = 14.dp)
                ) {
                    Row(
                        Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text("00:00", color = scheme.onSurfaceVariant, style = MaterialTheme.typography.labelSmall.tabular())
                        Box(
                            Modifier
                                .size(48.dp)
                                .clip(CircleShape)
                                .background(scheme.primary.copy(alpha = 0.22f)),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(Icons.Default.PlayArrow, contentDescription = null, tint = scheme.onSurface, modifier = Modifier.size(28.dp))
                        }
                        Text(formatPreviewDuration(durationMs), color = scheme.onSurfaceVariant, style = MaterialTheme.typography.labelSmall.tabular())
                    }
                }
            }
        }
    }
}

/** 离屏相邻音频页轻量预览：柔和主题光晕（drawWithCache 零分配）+ 光学玻璃音符圆盘，零 ExoPlayer/Haze 占用 */
@Composable
private fun AudioPreviewPage(
    name: String,
    container: String,
    durationMs: Long,
    chromeVisible: Boolean,
    onBack: () -> Unit
) {
    val scheme = MaterialTheme.colorScheme
    val formFactor = rememberUiFormFactor()
    val isLandscape = formFactor.isLandscape
    val hideStatusBar = formFactor.hideAudioStatusBar
    val density = LocalDensity.current
    val layoutDirection = LocalLayoutDirection.current
    val sysBars = WindowInsets.systemBars
    val cutouts = WindowInsets.displayCutout
    val topInset = with(density) {
        maxOf(if (hideStatusBar) 0 else sysBars.getTop(density), cutouts.getTop(density)).toDp()
    }
    val bottomInset = with(density) { maxOf(sysBars.getBottom(density), cutouts.getBottom(density)).toDp() }
    val startInset = with(density) { maxOf(cutouts.getLeft(density, layoutDirection), if (isLandscape) sysBars.getLeft(density, layoutDirection) else 0).toDp() }
    val endInset = with(density) { maxOf(cutouts.getRight(density, layoutDirection), if (isLandscape) sysBars.getRight(density, layoutDirection) else 0).toDp() }
    val primaryGlow = scheme.primary.copy(alpha = 0.28f)
    val tertiaryGlow = scheme.tertiary.copy(alpha = 0.26f)
    val bgColor = scheme.background

    Box(Modifier.fillMaxSize().background(bgColor)) {
        Box(Modifier.fillMaxSize()) {
            Spacer(
                Modifier
                    .fillMaxSize()
                    .drawWithCache {
                        val w = size.width.coerceAtLeast(1f)
                        val h = size.height.coerceAtLeast(1f)
                        val b1 = Brush.radialGradient(
                            colors = listOf(primaryGlow, Color.Transparent),
                            center = Offset(0.22f * w, 0.18f * h),
                            radius = 0.85f * w
                        )
                        val b2 = Brush.radialGradient(
                            colors = listOf(tertiaryGlow, Color.Transparent),
                            center = Offset(0.82f * w, 0.84f * h),
                            radius = 0.90f * w
                        )
                        onDrawBehind {
                            drawRect(bgColor)
                            drawRect(b1)
                            drawRect(b2)
                        }
                    }
            )
            if (formFactor.useAudioTwoColumnStage) {
                Row(
                    Modifier
                        .align(Alignment.Center)
                        .padding(start = 24.dp + startInset, end = 24.dp + endInset),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(formFactor.audioStageGap)
                ) {
                    Box(
                        Modifier
                            .size(formFactor.audioArtSize)
                            .glassCard(CircleShape),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            AppIcons.MusicNote,
                            contentDescription = null,
                            tint = scheme.primary,
                            modifier = Modifier.size(formFactor.audioArtIconSize)
                        )
                    }
                    Column(Modifier.widthIn(max = formFactor.audioTitleMaxWidth)) {
                        Text(
                            name,
                            color = scheme.onBackground,
                            style = MaterialTheme.typography.titleMedium.copy(
                                fontSize = formFactor.audioTitleFontSize,
                                lineHeight = (formFactor.audioTitleFontSize.value * 1.32f).sp
                            ),
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis
                        )
                        Spacer(Modifier.height(if (formFactor.isTablet) 8.dp else 4.dp))
                        Text(
                            container,
                            color = scheme.onSurfaceVariant,
                            style = MaterialTheme.typography.labelMedium.copy(fontSize = formFactor.audioSubtitleFontSize)
                        )
                    }
                }
            } else {
                Box(
                    Modifier
                        .align(Alignment.Center)
                        .size(formFactor.audioArtSize)
                        .glassCard(CircleShape),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        AppIcons.MusicNote,
                        contentDescription = null,
                        tint = scheme.primary,
                        modifier = Modifier.size(formFactor.audioArtIconSize)
                    )
                }
            }
        }
        if (chromeVisible) {
            if (formFactor.usePlayerFloatingTopPills) {
                Row(
                    Modifier
                        .align(Alignment.TopStart)
                        .padding(
                            top = topInset + formFactor.playerTopOffset,
                            start = startInset + formFactor.playerTopEdgePadding,
                            end = endInset + formFactor.playerTopEdgePadding
                        )
                        .height(formFactor.playerTopPillHeight)
                        .glassSurface(null, shape = CircleShape, solidColor = scheme.surface.copy(alpha = 0.94f), edge = GlassEdge.Outline)
                        .padding(
                            start = if (formFactor.isTablet) 4.dp else 2.dp,
                            end = if (formFactor.isTablet) 16.dp else 12.dp
                        ),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    IconButton(onClick = onBack, modifier = Modifier.size(formFactor.playerTopButtonSize)) {
                        Icon(
                            AppIcons.ArrowBack,
                            contentDescription = stringResource(R.string.cd_back),
                            tint = scheme.onSurface,
                            modifier = Modifier.size(formFactor.playerTopBackIconSize)
                        )
                    }
                    Text(
                        name,
                        color = scheme.onSurface,
                        style = MaterialTheme.typography.titleMedium.copy(fontSize = formFactor.playerTopTitleFontSize),
                        maxLines = 1,
                        softWrap = false,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.widthIn(max = formFactor.playerTopTitleMaxWidth)
                    )
                    Spacer(Modifier.width(if (formFactor.isTablet) 12.dp else 8.dp))
                    Text(
                        container,
                        color = scheme.onSurfaceVariant,
                        style = MaterialTheme.typography.labelSmall.copy(fontSize = if (formFactor.isTablet) 13.sp else 11.sp),
                        maxLines = 1
                    )
                }
                Box(
                    Modifier
                        .align(Alignment.BottomCenter)
                        .padding(
                            start = formFactor.playerTopEdgePadding + startInset,
                            end = formFactor.playerTopEdgePadding + endInset,
                            bottom = formFactor.playerDockBottomPadding + bottomInset
                        )
                        .widthIn(max = formFactor.playerDockMaxWidth)
                        .fillMaxWidth()
                        .height(formFactor.playerDockHeight)
                        .glassSurface(
                            state = null,
                            shape = CircleShape,
                            solidColor = scheme.surfaceVariant.copy(alpha = 0.94f),
                            edge = GlassEdge.Outline
                        )
                        .padding(horizontal = if (formFactor.isTablet) 18.dp else 12.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Row(
                        Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(if (formFactor.isTablet) 14.dp else 10.dp)
                    ) {
                        Box(
                            Modifier
                                .size(formFactor.playerPlayButtonSize)
                                .clip(CircleShape)
                                .background(scheme.primary.copy(alpha = 0.22f)),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                Icons.Default.PlayArrow,
                                contentDescription = null,
                                tint = scheme.onSurface,
                                modifier = Modifier.size(formFactor.playerPlayIconSize)
                            )
                        }
                        Text(
                            "00:00",
                            color = scheme.onSurfaceVariant,
                            style = MaterialTheme.typography.labelSmall.tabular().copy(fontSize = formFactor.playerTimeFontSize)
                        )
                        Box(
                            Modifier
                                .weight(1f)
                                .height(formFactor.playerSeekTrackHeight)
                                .clip(CircleShape)
                                .background(scheme.onSurface.copy(alpha = 0.22f))
                        )
                        Text(
                            formatPreviewDuration(durationMs),
                            color = scheme.onSurfaceVariant,
                            style = MaterialTheme.typography.labelSmall.tabular().copy(fontSize = formFactor.playerTimeFontSize)
                        )
                    }
                }
            } else {
                Column(
                    Modifier
                        .align(Alignment.TopCenter)
                        .fillMaxWidth()
                        .glassSurface(null, solidColor = scheme.surface, edge = GlassEdge.Bottom)
                        .padding(top = topInset)
                ) {
                    Row(
                        Modifier.fillMaxWidth().padding(start = 2.dp, end = 12.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        IconButton(onClick = onBack) {
                            Icon(AppIcons.ArrowBack, contentDescription = stringResource(R.string.cd_back), tint = scheme.onSurface)
                        }
                        Text(
                            name,
                            color = scheme.onSurface,
                            style = MaterialTheme.typography.titleMedium.copy(fontSize = 15.sp),
                            maxLines = 1,
                            softWrap = false,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f)
                        )
                    }
                    Row(
                        Modifier.fillMaxWidth().padding(start = 12.dp, end = 12.dp, bottom = 10.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(container, color = scheme.onSurfaceVariant, style = MaterialTheme.typography.labelSmall, maxLines = 1)
                    }
                }
                Box(
                    Modifier
                        .align(Alignment.BottomCenter)
                        .padding(start = 16.dp, end = 16.dp, bottom = 14.dp + bottomInset)
                        .widthIn(max = 520.dp)
                        .fillMaxWidth()
                        .glassSurface(
                            state = null,
                            shape = GalleryTokens.DockShape,
                            solidColor = scheme.surfaceVariant.copy(alpha = 0.94f),
                            edge = GlassEdge.Outline
                        )
                        .padding(horizontal = 16.dp, vertical = 14.dp)
                ) {
                    Row(
                        Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text("00:00", color = scheme.onSurfaceVariant, style = MaterialTheme.typography.labelSmall.tabular())
                        Box(
                            Modifier
                                .size(48.dp)
                                .clip(CircleShape)
                                .background(scheme.primary.copy(alpha = 0.22f)),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(Icons.Default.PlayArrow, contentDescription = null, tint = scheme.onSurface, modifier = Modifier.size(28.dp))
                        }
                        Text(formatPreviewDuration(durationMs), color = scheme.onSurfaceVariant, style = MaterialTheme.typography.labelSmall.tabular())
                    }
                }
            }
        }
    }
}

@Composable
private fun ProbeErrorState(name: String, message: String, onRetry: () -> Unit, onBack: () -> Unit) {
    Column(
        Modifier.fillMaxSize().padding(32.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Text(
            name,
            color = MaterialTheme.colorScheme.onBackground,
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.SemiBold,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis
        )
        Spacer(Modifier.height(10.dp))
        Text(
            message,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            style = MaterialTheme.typography.bodySmall
        )
        Spacer(Modifier.height(22.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            OutlinedButton(onClick = onRetry) { Text(stringResource(R.string.action_retry)) }
            OutlinedButton(onClick = onBack) { Text(stringResource(R.string.cd_back)) }
        }
    }
}

private fun quickVideoInfo(item: MediaItem): MediaInfo {
    val ext = item.name.substringAfterLast('.', "").uppercase().ifBlank { "VIDEO" }
    val mime = item.mime.takeIf { it.startsWith("video/", ignoreCase = true) } ?: "video/mp4"
    return MediaInfo(
        container = ext,
        durationMs = item.durationMs.coerceAtLeast(0L),
        sizeBytes = item.sizeBytes.coerceAtLeast(0L),
        video = TrackInfo(
            isVideo = true,
            mime = mime,
            width = item.width,
            height = item.height
        ),
        audioTracks = emptyList()
    )
}

private fun quickAudioInfo(item: MediaItem): MediaInfo {
    val ext = item.name.substringAfterLast('.', "").uppercase().ifBlank { "AUDIO" }
    val mime = item.mime.takeIf { it.startsWith("audio/", ignoreCase = true) } ?: "audio/mpeg"
    return MediaInfo(
        container = ext,
        durationMs = item.durationMs.coerceAtLeast(0L),
        sizeBytes = item.sizeBytes.coerceAtLeast(0L),
        video = null,
        audioTracks = listOf(TrackInfo(isVideo = false, mime = mime))
    )
}

private fun formatPreviewDuration(ms: Long): String {
    val totalSec = (ms / 1000L).coerceAtLeast(0L)
    val h = totalSec / 3600L
    val m = (totalSec % 3600L) / 60L
    val s = totalSec % 60L
    return if (h > 0L) "%d:%02d:%02d".format(h, m, s) else "%02d:%02d".format(m, s)
}
