package com.agallary.av.ui

import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.graphics.Bitmap
import android.net.Uri
import android.provider.DocumentsContract
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.Star
import com.agallary.ui.icons.AppIcons
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import kotlinx.coroutines.flow.first
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.agallary.R
import com.agallary.av.data.CachedImage
import com.agallary.decode.AvifProbe
import com.agallary.format.ImageFormat
import com.agallary.model.DecodeOutcome
import com.agallary.ui.ImmersiveMode
import com.agallary.ui.ZoomableImage
import com.agallary.model.DecodeStrategy
import com.agallary.model.ImageMeta
import com.agallary.model.RecentItem
import com.agallary.model.SaveFormat
import com.agallary.util.AppLog
import com.agallary.decode.releaseIfNative
import com.agallary.util.FilePayload
import com.agallary.util.PerfTrace
import com.agallary.util.UriIo
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import com.agallary.ui.theme.GalleryTokens
import com.agallary.ui.theme.GlassEdge
import com.agallary.ui.theme.LocalGlass
import com.agallary.ui.theme.Motion
import com.agallary.ui.theme.glassCard
import com.agallary.ui.theme.glassPill
import com.agallary.ui.theme.glassSource
import com.agallary.ui.theme.glassSurface
import com.agallary.ui.theme.pressScale
import com.agallary.ui.theme.rememberUiFormFactor
import com.agallary.ui.theme.tabular

/**
 * 图片查看页。
 *
 * 交互（1.4.5 重构）：
 * · 全屏看图，底部不再放控件；所有操作集中在右上角：旋转 / 删除 / 分享 / 收藏 / 信息 / 更多。
 * · "更多"里有：另存为、重命名、复制图片、用其他应用打开、复制文件路径、重新解码。
 * · 控件条不透明（跟主题同色），不再用半透明黑条。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ViewerScreen(
    uri: Uri,
    vm: AppViewModel,
    onBack: () -> Unit,
    /** 相册查看器全屏左右滑翻页 */
    onSwipeLeft: (() -> Unit)? = null,
    onSwipeRight: (() -> Unit)? = null,
    canSwipeLeft: Boolean = false,
    canSwipeRight: Boolean = false,
    /** 覆盖显示名（隐藏媒体临时解密文件显示原文件名） */
    displayNameOverride: String? = null,
    /** 已知文件大小（字节），用于书签与动图码率估算 */
    knownSizeBytes: Long = 0L,
    /** 书签使用的持久化 Uri（默认等于 uri） */
    bookmarkUri: Uri = uri,
    /** 从「最近删除」打开时走永久删除（createDeleteRequest） */
    permanentDelete: Boolean = false,
    /** 将当前图片加入媒体库 */
    onAddToLibrary: (() -> Unit)? = null,
    /** 隐藏当前图片 */
    onHideItem: (() -> Unit)? = null,
    /** 从「最近删除」或「隐藏媒体」一键恢复当前条目 */
    onRestoreItem: (() -> Unit)? = null,
    /** 查看器内删除成功后的通知回调 */
    onDeletedItem: (() -> Unit)? = null,
    /** 当前及相邻媒体条目（用于第 0 帧缩略图无缝占位与 ±1 低功耗预热） */
    mediaItem: com.agallary.data.MediaItem? = null,
    prevItem: com.agallary.data.MediaItem? = null,
    nextItem: com.agallary.data.MediaItem? = null,
    /** 当前页是否为 HorizontalPager 活跃页（离屏相邻页仅预解并静默渲染，不抢 ImmersiveMode 与历史记录） */
    isActivePage: Boolean = true,
    /** 当前页是否为 HorizontalPager 停稳页（用于门控重型 DNG 解拜耳，避免滑页中卡顿） */
    isSettledPage: Boolean = isActivePage,
    /** 外层 HorizontalPager 是否正在滑动（滑页期间抑制重型 RAW 解码与并发竞争） */
    isPagerScrolling: Boolean = false,
    /** 是否由外层 HorizontalPager 接管 1:1 跟手滑页 */
    pagerManaged: Boolean = false,
    /** 外层 Pager 共享的顶/底栏显隐状态（跨页平滑同步，避免切换闪动） */
    externalChromeVisible: Boolean? = null,
    onChromeVisibleChange: ((Boolean) -> Unit)? = null,
    /** 下拉关闭进度回调（0f..1f），由外层宿主平滑淡出背景幕布 */
    onDismissProgress: ((Float) -> Unit)? = null,
    /** 锁定外层 HorizontalPager 左右翻页（进入 360° 球面全景交互时阻止翻页手势冲突） */
    onLockedChange: ((Boolean) -> Unit)? = null,
    /** 上报当前活跃图片是否为 HDR 媒体，供宿主级窗口色彩模式精准门控 COLOR_MODE_HDR */
    onHdrContentChange: ((Boolean) -> Unit)? = null,
    /** 编辑当前静态图片回调（2.3.0 预留入口，由宿主路由到 PhotoEditorScreen） */
    onEdit: ((com.agallary.data.MediaItem) -> Unit)? = null,
    /** 可选：AI 标签在元数据面板长按手动更新后的通知回调（2.4.0，Lite 版不触发） */
    onAiTagsUpdated: ((Uri, Set<com.agallary.ai.AiTag>) -> Unit)? = null
) {
    val context = LocalContext.current
    val suppressHistory = LocalSuppressHistory.current
    val isTrash = permanentDelete
    val isHidden = suppressHistory
    /** 相册条目（content://media/...）：删除进回收站、重命名走 MediaStore 的系统确认框 */
    val isMediaStore = uri.authority == android.provider.MediaStore.AUTHORITY
    /** 捏合/拖动中：栏位暂停实时模糊（与网格滚动时同一套"雾"） */
    val transforming = remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val strategy by vm.effectiveStrategy.collectAsStateWithLifecycle()
    val settings by vm.settings.collectAsStateWithLifecycle()
    val showShare = !isHidden && !isTrash
    val showBookmark = !isHidden && !isTrash && settings.bookmarksEnabled
    val showRestore = (isTrash || isHidden) && onRestoreItem != null
    val bookmarks by vm.bookmarks.collectAsStateWithLifecycle()
    val bookmarkUriStr = bookmarkUri.toString()
    val bookmarked = bookmarks.any { it.uri == bookmarkUriStr }

    val hdrInfo = com.agallary.util.DisplayHdrCapability.rememberDisplayHdrInfo()
    val powerSaveDisableHdr = com.agallary.ui.theme.LocalPowerSaveDisableHdr.current
    val hdrAllowed = settings.hdrEnabled && !powerSaveDisableHdr
    val effectiveHdr = hdrInfo.effectiveHdr(hdrAllowed)
    val preferP3 = hdrInfo.isWideColorGamut

    val localeKey = remember(context.resources.configuration) {
        context.resources.configuration.locales[0]?.toLanguageTag().orEmpty()
    }
    val cacheKey = "$uri|$strategy|$effectiveHdr|$preferP3|${settings.fullResolution}|$localeKey"
    // 需求 #3 & #18：组合期 O(1) 同步命中 DecodeCache（零延迟、零 SDR 缩略图闪烁）；
    // 未命中时仅在真 HDR 生效状态下对疑似 HDR 图片压制 8-bit SDR 缩略图占位，避免先出 SDR 再跳 HDR 增益图。
    val instantCached = remember(cacheKey, suppressHistory) {
        if (!suppressHistory) vm.decodeCache.get(cacheKey) else null
    }
    val instantThumb = remember(uri, mediaItem?.key) {
        if (mediaItem != null) com.agallary.util.Thumbnails.peekMemoryThumb(context, mediaItem)?.asImageBitmap()
        else null
    }
    val isActiveState = rememberUpdatedState(isActivePage)
    val isSettledState = rememberUpdatedState(isSettledPage)
    val isScrollingState = rememberUpdatedState(isPagerScrolling)
    val isLikelyRawByName = remember(mediaItem?.name, displayNameOverride) {
        isRawLikeFileName(displayNameOverride ?: mediaItem?.name)
    }
    val cachedHdrHint = remember(uri) { com.agallary.decode.HdrSyncProbe.isCachedHdr(uri) }
    var likelyHdr by remember(uri) { mutableStateOf(!isLikelyRawByName && cachedHdrHint == true) }
    // 2.3.0：所有图片（含超大图与 UltraHDR）未命中缓存时首帧立即展示已有缩略图，由模糊平滑变清晰，绝不弹加载菊花
    var previewBitmap by remember(uri) {
        mutableStateOf<ImageBitmap?>(if (instantCached == null) instantThumb else null)
    }
    var probedOrientation by remember(uri) { mutableStateOf<Int?>(null) }
    var probedStatic by remember(uri) { mutableStateOf<com.agallary.decode.FastImageDecoder.StaticProbeResult?>(null) }

    var reloadToken by remember(uri) { mutableIntStateOf(0) }
    var loading by remember(uri) { mutableStateOf(instantCached == null) }
    var outcome by remember(uri) { mutableStateOf<DecodeOutcome?>(instantCached?.outcome) }
    var meta by remember(uri) { mutableStateOf<ImageMeta?>(instantCached?.meta) }
    var fileName by remember(uri, displayNameOverride) {
        mutableStateOf(displayNameOverride?.takeIf { it.isNotBlank() } ?: instantCached?.name.orEmpty())
    }
    var fileSizeBytes by remember(uri, knownSizeBytes) {
        mutableStateOf(instantCached?.sizeBytes?.takeIf { it > 0L } ?: knownSizeBytes)
    }
    /** 当前文件是不是 AVIF：软件解码时徽标要标红 */
    var isAvif by remember(uri) { mutableStateOf(instantCached?.format == ImageFormat.AVIF) }

    var imageBitmap by remember(uri) { mutableStateOf<ImageBitmap?>(instantCached?.outcome?.bitmap?.asImageBitmap()) }
    var animatedDrawable by remember(uri) { mutableStateOf<android.graphics.drawable.Drawable?>(instantCached?.outcome?.drawable) }
    /** 超大图金字塔区域切块解码器（平台 BitmapRegionDecoder / AVIF 切块共用，离开或划离自动关闭释放） */
    var tiledDecoder by remember(uri) { mutableStateOf<com.agallary.decode.TileDecoder?>(null) }
    /** 首帧直连屏幕分辨率解码后是否需要放大 >1.8× 时按需升级全分辨率（切块图不走整图升级） */
    var isScreenScaled by remember(uri) { mutableStateOf(instantCached?.outcome?.scaledDown == true) }
    var fullResUpgradeStarted by remember(uri) { mutableStateOf(false) }
    var internalChromeVisible by remember { mutableStateOf(true) }
    val chromeVisible = externalChromeVisible ?: internalChromeVisible
    fun setChromeVisible(visible: Boolean) {
        internalChromeVisible = visible
        onChromeVisibleChange?.invoke(visible)
    }
    var recordedOpen by remember(uri) { mutableStateOf(false) }

    // 2.1.0：360° 全景照片流式探测与交互状态（GPano XMP 确认后自动进入 360° 球面模式，2:1 无标签全景图允许手动切换）
    var panoramaInfo by remember(uri) { mutableStateOf<com.agallary.meta.PanoramaInfo?>(null) }
    var in360Mode by remember(uri) { mutableStateOf(false) }
    var panoUserToggled by remember(uri) { mutableStateOf(false) }
    var panoGyroEnabled by remember(uri) { mutableStateOf(false) }
    val hasGyroSensor = remember(context) { hasPanoramaGyroSensor(context) }

    LaunchedEffect(uri, outcome?.sourceWidth, outcome?.sourceHeight, meta) {
        val srcW = outcome?.sourceWidth?.takeIf { it > 0 } ?: outcome?.bitmap?.width ?: 0
        val srcH = outcome?.sourceHeight?.takeIf { it > 0 } ?: outcome?.bitmap?.height ?: 0
        val deviceLabel = context.getString(R.string.media_meta_device)
        val cameraMake = meta?.captureRows?.firstOrNull {
            it.label == deviceLabel || it.label == "设备" || it.label == "厂商"
        }?.value
        val detected = withContext(Dispatchers.IO) {
            com.agallary.meta.PanoramaProbe.probe(
                context = context,
                uri = uri,
                width = srcW,
                height = srcH,
                make = cameraMake,
                model = null
            )
        }
        panoramaInfo = detected
        if (detected != null) {
            AppLog.i(
                "[Pano360] probe confirmed=${detected.isConfirmed360} likely=${detected.isLikelyEquirectangular} " +
                    "reason=${detected.sourceReason} heading=${detected.initialHeadingDeg} pitch=${detected.initialPitchDeg}"
            )
            if (detected.isConfirmed360 && !panoUserToggled && !in360Mode && animatedDrawable == null) {
                in360Mode = true
            }
        }
    }

    LaunchedEffect(in360Mode, isActivePage) {
        if (isActivePage) {
            onLockedChange?.invoke(in360Mode)
        }
    }
    DisposableEffect(uri) {
        onDispose {
            onLockedChange?.invoke(false)
        }
    }
    var showMetaSheet by remember(uri) { mutableStateOf(false) }

    // 2.4.0 AI 能力状态（严格由 BuildConfig.ENABLE_AI && AiEngine.isAvailable 门控，Lite 版零 UI 零调用）
    val aiAvailable = com.agallary.BuildConfig.ENABLE_AI && com.agallary.ai.AiEngine.isAvailable && !suppressHistory
    val aiChangeVersion by if (aiAvailable) {
        com.agallary.ai.AiEngine.changeVersionFlow(context).collectAsStateWithLifecycle()
    } else {
        remember { mutableIntStateOf(0) }
    }
    var aiMediaTags by remember(uri) { mutableStateOf<List<com.agallary.ai.AiMediaTag>>(emptyList()) }
    LaunchedEffect(uri, aiAvailable, showMetaSheet, aiChangeVersion) {
        if (!aiAvailable) {
            aiMediaTags = emptyList()
            return@LaunchedEffect
        }
        if (showMetaSheet) {
            aiMediaTags = withContext(Dispatchers.IO) {
                runCatching { com.agallary.ai.AiEngine.getTagsForMedia(context, bookmarkUriStr) }
                    .getOrDefault(emptyList())
            }
        }
    }
    var showOcrSheet by remember(uri) { mutableStateOf(false) }
    var ocrRunning by remember(uri) { mutableStateOf(false) }
    var ocrResult by remember(uri) { mutableStateOf<com.agallary.ai.OcrResult?>(null) }
    fun startOcrRecognition() {
        if (!aiAvailable) return
        showOcrSheet = true
        ocrRunning = true
        ocrResult = null
        scope.launch {
            val res = withContext(Dispatchers.Default) {
                runCatching {
                    val item = mediaItem
                    if (item != null) {
                        com.agallary.ai.AiEngine.recognizeText(context, item)
                    } else {
                        com.agallary.ai.AiEngine.recognizeText(context, uri, name = fileName)
                    }
                }.getOrElse { err ->
                    com.agallary.ai.OcrResult(
                        fullText = "",
                        blocks = emptyList(),
                        elapsedMs = 0L,
                        error = err.message ?: err.javaClass.simpleName
                    )
                }
            }
            ocrResult = res
            ocrRunning = false
            AppLog.i("[AI-OCR] viewer result hasText=${res.hasText} blocks=${res.blocks.size} took=${res.elapsedMs}ms format=${res.sourceFormat} err=${res.error}")
        }
    }

    var showSaveSheet by remember(uri) { mutableStateOf(false) }
    var showMoreMenu by remember(uri) { mutableStateOf(false) }
    var showDeleteDialog by remember(uri) { mutableStateOf(false) }
    var showRenameDialog by remember(uri) { mutableStateOf(false) }
    var renameText by remember(uri) { mutableStateOf("") }
    /** 需求 #4：单调累计旋转角（0/90/180/270/360…），避免 270°→0° 反向回旋 */
    var rotation by remember(uri) { mutableIntStateOf(0) }
    val normalizedRotation = ((rotation % 360) + 360) % 360
    var pendingSaveFormat by remember(uri) { mutableStateOf<SaveFormat?>(null) }
    var tapEnabled by remember(uri) { mutableStateOf(instantCached != null) }
    /** 动图是否在播放（AnimatedImageDrawable 不会自己动，必须显式 start） */
    var animRunning by remember(uri) { mutableStateOf(true) }
    /** GIF/WebP/HEIF/JXL 动图实时帧率计数与平均码率估算 */
    val animFrameCounter = remember(uri) { java.util.concurrent.atomic.AtomicInteger(0) }
    var animFps by remember(uri) { mutableStateOf(0f) }
    var animBitrateBps by remember(uri) { mutableIntStateOf(0) }
    /** 实况照片（JPEG / HEIC / AVIF 嵌入式 MP4）：非空时显示"动图"按钮与播放键 */
    var motionSegment by remember(uri) { mutableStateOf<com.agallary.av.media.MotionPhoto.Segment?>(instantCached?.motion) }
    var motionBytes by remember(uri) { mutableStateOf<ByteArray?>(instantCached?.motionBytes) }
    /** 解码时识别出的真实格式：content:// 的 URI 往往没有扩展名，不能靠后缀判断 */
    var decodedFormat by remember(uri) { mutableStateOf<ImageFormat?>(instantCached?.format) }
    /** 实况播放视频 Uri（零拷贝切片直播时直接指向原图 Uri，非 seekable 时指向临时文件）及播放开关 */
    var motionVideoUri by remember(uri) { mutableStateOf<Uri?>(null) }
    var motionUsingSlice by remember(uri) { mutableStateOf(false) }
    var motionPlaying by remember(uri) { mutableStateOf(false) }
    /** 刚点播放、解码器还没出首帧时的等待提示，避免"点了没反应"的错觉 */
    var motionStarting by remember(uri) { mutableStateOf(false) }
    // 播放结束的 tap-up 会落到刚冒出来的按钮上，导致"抽一次→播→停→又抽"死循环。
    // 停止后短暂屏蔽按钮点击，等这一下触摸彻底结束。
    var motionClickBlockedUntil by remember(uri) { mutableStateOf(0L) }
    /** 实况播放时的实时统计：fps / 视频码率 / 音频码率 */
    var motionFps by remember(uri) { mutableStateOf(0f) }
    var motionVideoBitrate by remember(uri) { mutableStateOf(0) }
    var motionAudioBitrate by remember(uri) { mutableStateOf(0) }
    /** 动图/实况默认不显示实时帧率/码率，可在右上角更多菜单切换显示/隐藏 */
    var showLiveInfo by remember(uri) { mutableStateOf(false) }
    /** 图片当前的缩放/平移，实况视频层要套用同一套变换 */
    var zoomScale by remember(uri) { mutableStateOf(1f) }
    var zoomOffset by remember(uri) { mutableStateOf(androidx.compose.ui.geometry.Offset.Zero) }
    /** 实况视频的轨道信息（点"详细信息"时才去探测，避免每次开图都多读一遍） */
    var motionVideoInfo by remember(uri) { mutableStateOf<com.agallary.av.media.MediaInfo?>(null) }

    val saveLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        val target = result.data?.data
        val format = pendingSaveFormat
        val bitmap = outcome?.bitmap
        if (result.resultCode == Activity.RESULT_OK && target != null && format != null && bitmap != null) {
            scope.launch {
                val saved = withContext(Dispatchers.IO) {
                    runCatching {
                        val bytes = UriIo.encodeBitmap(bitmap, format.mime)
                        UriIo.writeBytes(context, target, bytes)
                        bytes.size.toLong()
                    }
                }
                saved.onSuccess { toast(context, "已保存为 ${format.label}（${UriIo.humanSize(it)}）") }
                    .onFailure { toast(context, "保存失败：${it.message ?: "未知错误"}") }
            }
        }
        pendingSaveFormat = null
    }

    // 动图循环：设置项统一控制（系统 AnimatedImageDrawable 改 repeatCount，
    // 自绘的 AnimatedPlayable 走 forceLoop），不再"各动各的"
    LaunchedEffect(animatedDrawable, settings.motionPhotoLoop) {
        val loop = settings.motionPhotoLoop
        val d = animatedDrawable ?: return@LaunchedEffect
        (d as? android.graphics.drawable.AnimatedImageDrawable)?.let {
            it.repeatCount = if (loop) android.graphics.drawable.AnimatedImageDrawable.REPEAT_INFINITE else 0
        }
        (d as? com.agallary.decode.AnimatedPlayable)?.forceLoop = loop
        AppLog.i("[Anim] loop=$loop drawable=${d.javaClass.simpleName}")
    }

    // 动图：在 ZoomableImage 挂载并启动前设置 repeatCount/forceLoop 与播放结束回调，
    // 确保播完一轮后 animRunning 置为 false，Dock 播放按钮同步变回三角形图标
    DisposableEffect(animatedDrawable) {
        // 注意：onDispose 里必须用这里捕获的 d，不能读 animatedDrawable ——
        // key 变化时它已经指向新值了，读状态会把"新 drawable"当旧的释放掉
        val d = animatedDrawable
        val anim = d as? android.graphics.drawable.Animatable
        val loop = settings.motionPhotoLoop
        var animCallback: android.graphics.drawable.Animatable2.AnimationCallback? = null
        if (d is android.graphics.drawable.AnimatedImageDrawable) {
            d.repeatCount = if (loop) android.graphics.drawable.AnimatedImageDrawable.REPEAT_INFINITE else 0
            val cb = object : android.graphics.drawable.Animatable2.AnimationCallback() {
                override fun onAnimationStart(drawable: android.graphics.drawable.Drawable?) {
                    animRunning = true
                    AppLog.i("[Anim] AnimatedImageDrawable onAnimationStart type=${d.javaClass.simpleName} repeatCount=${d.repeatCount}")
                }

                override fun onAnimationEnd(drawable: android.graphics.drawable.Drawable?) {
                    animRunning = false
                    AppLog.i("[Anim] AnimatedImageDrawable onAnimationEnd type=${d.javaClass.simpleName} animRunning=false")
                }
            }
            animCallback = cb
            d.registerAnimationCallback(cb)
        }
        if (d is com.agallary.decode.AnimatedPlayable) {
            d.forceLoop = loop
            d.onAnimationEnd = {
                animRunning = false
                AppLog.i("[Anim] callback onAnimationEnd type=${d.javaClass.simpleName} animRunning=false")
            }
        }
        animRunning = isActivePage && (anim != null)
        onDispose {
            if (d is android.graphics.drawable.AnimatedImageDrawable && animCallback != null) {
                d.unregisterAnimationCallback(animCallback)
            }
            if (d is com.agallary.decode.AnimatedPlayable) {
                d.onAnimationEnd = null
            }
            anim?.stop()
            // 自绘动图（JXL 帧序列 / AVIF / HEIF 序列）持有 native 解码器、MediaCodec 和解码线程，
            // 离开页面或被替换时要显式释放（GC 管不到）
            d.releaseIfNative()
        }
    }

    LaunchedEffect(isActivePage, animatedDrawable) {
        val anim = animatedDrawable as? android.graphics.drawable.Animatable ?: return@LaunchedEffect
        if (isActivePage) {
            if (!anim.isRunning) anim.start()
            animRunning = anim.isRunning
        } else {
            if (anim.isRunning) anim.stop()
            animRunning = false
        }
    }

    LaunchedEffect(isActivePage) {
        if (!isActivePage) {
            motionPlaying = false
            motionStarting = false
            showMoreMenu = false
        }
    }

    // 仅当页面成为活跃页且解码就绪后写一次打开历史（离屏相邻预渲染页绝不污染最近打开）
    LaunchedEffect(uri, isActivePage, outcome, fileName, fileSizeBytes) {
        val o = outcome ?: return@LaunchedEffect
        if (!isActivePage || suppressHistory || recordedOpen) return@LaunchedEffect
        if (o.bitmap == null && o.drawable == null) return@LaunchedEffect
        recordedOpen = true
        val resolvedW = o.sourceWidth.takeIf { it > 0 } ?: (o.bitmap?.width ?: 0)
        val resolvedH = o.sourceHeight.takeIf { it > 0 } ?: (o.bitmap?.height ?: 0)
        vm.rememberOpen(
            RecentItem(
                uri = bookmarkUriStr,
                displayName = fileName.ifBlank { "图片" },
                width = resolvedW,
                height = resolvedH,
                sizeBytes = fileSizeBytes.coerceAtLeast(0L),
                timestamp = System.currentTimeMillis(),
                badge = describeUsed(o)
            )
        )
    }

    // 实况照片检测（JPEG 尾部嵌 MP4）在下面的解码流程里用同一份字节做，结果连同解码一起进缓存。
    // 以前单独再读一遍整个文件：每张 JPEG 都读两次，缓存命中时还要再读一次。

    LaunchedEffect(imageBitmap, previewBitmap, animatedDrawable) {
        if (imageBitmap != null || previewBitmap != null || animatedDrawable != null) {
            delay(180)
            tapEnabled = true
        } else {
            tapEnabled = false
        }
    }

    // 2.3.0：首帧缩略图极速补全（内存 → 本地 thumbs_v3/v2 磁盘 → EXIF/系统 512px 兜底），
    // 并对非 JPEG/PNG/WebP 静态格式提前补探 HDR 属性（静态格式已由主流程单遍 probeStaticImage 同步预热，零重复 IO）。
    LaunchedEffect(uri, mediaItem?.key, isLikelyRawByName) {
        if (imageBitmap == null && animatedDrawable == null && previewBitmap == null) {
            if (instantThumb != null) {
                previewBitmap = instantThumb
            } else if (mediaItem != null) {
                val disk = com.agallary.util.Thumbnails.readDiskThumbFast(context, mediaItem)
                if (disk != null && imageBitmap == null) {
                    previewBitmap = disk.asImageBitmap()
                }
            }
            // 冷启动/外部文件管理器打开且无磁盘缩略图缓存时，毫秒级提取 EXIF 内嵌缩略图或系统 512px 预览
            if (previewBitmap == null && imageBitmap == null && animatedDrawable == null &&
                (mediaItem == null || mediaItem.sizeBytes <= 0L || mediaItem.sizeBytes > 2L * 1024L * 1024L)
            ) {
                val quick = withContext(Dispatchers.IO) {
                    com.agallary.decode.FastImageDecoder.decodeQuickPreview(
                        context = context,
                        uri = uri,
                        localPath = mediaItem?.path
                    )
                }
                if (quick != null && imageBitmap == null && previewBitmap == null) {
                    previewBitmap = quick.asImageBitmap()
                }
            }
        }
        if (!isLikelyRawByName && com.agallary.decode.HdrSyncProbe.isCachedHdr(uri) == null) {
            val mime = mediaItem?.mime.orEmpty()
            val handledByStaticProbe = mime.equals("image/jpeg", ignoreCase = true) ||
                mime.equals("image/jpg", ignoreCase = true) ||
                mime.equals("image/png", ignoreCase = true) ||
                mime.equals("image/webp", ignoreCase = true)
            if (!handledByStaticProbe) {
                val isHdrCandidate = withContext(Dispatchers.IO) {
                    com.agallary.decode.HdrSyncProbe.peekIsLikelyHdr(context, uri)
                }
                likelyHdr = isHdrCandidate
            }
        }
    }

    // 屏幕物理尺寸与首帧匹配上限（长边 × 1.5，夹在 1600..3200px；API 30+ 走 WindowMetrics 兼容多窗口/折叠屏）
    val screenDims = remember(context) {
        val (w, h) = if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.R) {
            val wm = context.getSystemService(android.view.WindowManager::class.java)
            val bounds = wm?.currentWindowMetrics?.bounds
            if (bounds != null && bounds.width() > 0 && bounds.height() > 0) {
                bounds.width() to bounds.height()
            } else {
                val dm = context.resources.displayMetrics
                dm.widthPixels to dm.heightPixels
            }
        } else {
            val dm = context.resources.displayMetrics
            dm.widthPixels to dm.heightPixels
        }
        minOf(w, h) to maxOf(w, h)
    }
    val screenShortPx = screenDims.first
    val screenLongPx = screenDims.second
    val screenMaxSidePx = remember(screenLongPx) {
        (screenLongPx * 1.5f).toInt().coerceIn(1600, 3200)
    }

    // 切块解码器生命周期：切换图片或离开查看器时立刻释放 BitmapRegionDecoder 与 LRU 切块缓存
    DisposableEffect(tiledDecoder) {
        val d = tiledDecoder
        onDispose { d?.close() }
    }

    // 需求 R6-4 & R6-5 & 2.2.6：活跃页且为 >24MP 或单边 >6000px 的静态图按需挂接流式 TileDecoder；
    // 但在真 HDR 模式下跳过 SDR 瓦片解码器（BitmapRegionDecoder / AvifTiledRegionDecoder 仅输出 8-bit SDR，会盖死 48/50MP UltraHDR/HDR 亮度）
    LaunchedEffect(uri, decodedFormat, outcome, isActivePage, effectiveHdr, likelyHdr) {
        val fmt = decodedFormat ?: return@LaunchedEffect
        val o = outcome ?: return@LaunchedEffect
        if (o.drawable != null || o.bitmap == null) return@LaunchedEffect
        val hdrProtected = effectiveHdr && isHdrBitmapOutcome(o, likelyHdr)
        if (!isActivePage || hdrProtected) {
            if (tiledDecoder != null) tiledDecoder = null
            if (hdrProtected) {
                AppLog.i("[Tile] skip src=${o.sourceWidth}x${o.sourceHeight} format=${fmt.label} reason=preserve_hdr_brightness")
            }
            return@LaunchedEffect
        }
        if (tiledDecoder != null) return@LaunchedEffect
        val px = o.sourceWidth.toLong() * o.sourceHeight.toLong()
        val mp = px / 1_000_000.0
        val formatEligible = fmt == ImageFormat.AVIF || com.agallary.decode.TiledRegionDecoder.isFormatEligible(fmt)
        if (!formatEligible) {
            AppLog.i("[Tile] skip src=${o.sourceWidth}x${o.sourceHeight} (${"%.1f".format(mp)}MP) format=${fmt.label} reason=ineligible_format")
            return@LaunchedEffect
        }
        if (!com.agallary.decode.TiledRegionDecoder.needsTiling(o.sourceWidth, o.sourceHeight)) {
            AppLog.i(
                "[Tile] skip src=${o.sourceWidth}x${o.sourceHeight} (${"%.1f".format(mp)}MP) " +
                    "px=$px format=${fmt.label} reason=below_threshold(>${com.agallary.decode.TiledRegionDecoder.MIN_PIXELS_FOR_TILING}px||>${com.agallary.decode.TiledRegionDecoder.MIN_SIDE_FOR_TILING}px)"
            )
            return@LaunchedEffect
        }
        val opened: com.agallary.decode.TileDecoder? = withContext(Dispatchers.IO) {
            when {
                fmt == ImageFormat.AVIF -> {
                    com.agallary.decode.AvifTiledRegionDecoder.tryOpenGrid(context, uri)
                        ?: com.agallary.decode.AvifTiledRegionDecoder.tryOpenSingleFrame(
                            context = context,
                            uri = uri,
                            displayWidth = o.sourceWidth,
                            displayHeight = o.sourceHeight,
                            av1Config = null
                        )
                }
                com.agallary.decode.TiledRegionDecoder.isFormatEligible(fmt) -> {
                    com.agallary.decode.TiledRegionDecoder.tryOpen(
                        context = context,
                        uri = uri,
                        format = fmt,
                        localPath = mediaItem?.path,
                        knownOrientation = probedOrientation
                    )
                }
                else -> null
            }
        }
        if (opened != null) {
            tiledDecoder = opened
        } else {
            AppLog.w("[Tile] skip src=${o.sourceWidth}x${o.sourceHeight} (${"%.1f".format(mp)}MP) format=${fmt.label} reason=open_failed")
        }
    }

    // 放大超过 1.35× 时按需将屏幕适配图原地无感升级为全分辨率（含 48/50MP DNG/RAW 与跳切块的高像素 HDR 照片）；
    // 2.2.6：严禁将 fullResUpgradeStarted / 连续动画 zoomScale / outcome 放入 LaunchedEffect key，
    // 否则设置 fullResUpgradeStarted=true 或下一帧缩放动画会立刻取消正在挂起的升级协程导致 100% 自杀夭折！
    LaunchedEffect(uri, effectiveHdr, preferP3, reloadToken) {
        snapshotFlow {
            isActivePage && isScreenScaled && !fullResUpgradeStarted && zoomScale > 1.35f && outcome != null
        }.first { it }
        val curOutcome = outcome ?: return@LaunchedEffect
        val curFmt = decodedFormat
        val hdrSkipsTiling = effectiveHdr && isHdrBitmapOutcome(curOutcome, likelyHdr)
        val tileManaged = !hdrSkipsTiling && (tiledDecoder != null || (curFmt != null &&
            (curFmt == ImageFormat.AVIF || com.agallary.decode.TiledRegionDecoder.isFormatEligible(curFmt)) &&
            com.agallary.decode.TiledRegionDecoder.needsTiling(curOutcome.sourceWidth, curOutcome.sourceHeight)))
        if (tileManaged) {
            return@LaunchedEffect
        }
        fullResUpgradeStarted = true
        val rawKindForZoom = if (curFmt == ImageFormat.RAW || curFmt == ImageFormat.TIFF) {
            withContext(Dispatchers.IO) { com.agallary.decode.RawStreamDecoder.peekRawKind(context, uri) }
        } else null
        if (rawKindForZoom != null) {
            val rawUp = withContext(com.agallary.decode.RawStreamDecoder.rawDispatcher) {
                runCatching {
                    com.agallary.decode.RawStreamDecoder.tryDecodeStreaming(
                        context = context,
                        uri = uri,
                        rawKind = rawKindForZoom,
                        maxSidePx = screenMaxSidePx,
                        fullResolution = true,
                        allowHeavyDemosaic = true
                    )?.also { it.outcome.bitmap?.prepareToDraw() }
                }.getOrNull()
            }
            val rawBmp = rawUp?.outcome?.bitmap
            if (rawUp != null && rawBmp != null) {
                imageBitmap = rawBmp.asImageBitmap()
                outcome = rawUp.outcome
                isScreenScaled = false
                AppLog.i("[Viewer] RAW 放大触发全尺寸流式升级：${rawBmp.width}×${rawBmp.height} (zoom=${"%.2f".format(zoomScale)})")
                val rebuiltMeta = withContext(com.agallary.decode.RawStreamDecoder.rawDispatcher) {
                    runCatching {
                        val fileMeta = UriIo.queryMeta(context, uri)
                        vm.metaExtractor.collectStreaming(
                            uri = uri,
                            name = fileName.ifBlank { fileMeta.name },
                            sizeBytes = fileMeta.sizeBytes.takeIf { it > 0L } ?: fileSizeBytes,
                            bitmap = rawBmp,
                            decodedBy = resolveDecodedBy(rawUp.outcome, rawUp.format, tiledDecoder),
                            fallbackReason = rawUp.outcome.fallbackReason,
                            sourceSize = if (rawUp.outcome.sourceWidth > 0) rawUp.outcome.sourceWidth to rawUp.outcome.sourceHeight else null,
                            knownFormat = rawUp.format,
                            elapsedMs = rawUp.outcome.elapsedMs
                        )
                    }.getOrNull()
                }
                if (rebuiltMeta != null) meta = rebuiltMeta
                if (!suppressHistory) {
                    vm.decodeCache.put(
                        cacheKey,
                        CachedImage(fileName, fileSizeBytes, rawUp.outcome, rebuiltMeta ?: meta, rawUp.format, null, null)
                    )
                }
            }
            return@LaunchedEffect
        }
        // 2.3.0：静态格式（JPG / UltraHDR JPG / PNG / WebP / HEIF）放大升级直接零堆拷贝流式全解，
        // 避免先 UriIo.read 把 15–50MB 整文件拷进 Java 堆
        val streamFullOutcome = if (curFmt == ImageFormat.JPEG || curFmt == ImageFormat.PNG ||
            curFmt == ImageFormat.WEBP || curFmt == ImageFormat.HEIF
        ) {
            withContext(Dispatchers.IO) {
                runCatching {
                    com.agallary.decode.FastImageDecoder.decodeFullResolution(
                        context = context,
                        uri = uri,
                        format = curFmt,
                        wideColor = effectiveHdr,
                        preferP3 = preferP3,
                        fullResolution = hdrSkipsTiling || settings.fullResolution,
                        localPath = mediaItem?.path,
                        probeHint = probedStatic
                    )
                }.getOrNull()
            }
        } else null
        val streamFullBmp = streamFullOutcome?.bitmap
        if (streamFullOutcome != null && streamFullBmp != null && curFmt != null) {
            imageBitmap = streamFullBmp.asImageBitmap()
            outcome = streamFullOutcome
            isScreenScaled = false
            AppLog.i("[Viewer] 放大触发流式原图升级：${streamFullBmp.width}×${streamFullBmp.height} (zoom=${"%.2f".format(zoomScale)})")
            val rebuiltMeta = withContext(Dispatchers.IO) {
                runCatching {
                    val resolvedSz = fileSizeBytes.takeIf { it > 0L }
                        ?: UriIo.queryMeta(context, uri).sizeBytes
                    vm.metaExtractor.collectStreaming(
                        uri = uri,
                        name = fileName.ifBlank { mediaItem?.name.orEmpty() },
                        sizeBytes = resolvedSz,
                        bitmap = streamFullBmp,
                        decodedBy = resolveDecodedBy(streamFullOutcome, curFmt, tiledDecoder),
                        fallbackReason = streamFullOutcome.fallbackReason,
                        sourceSize = if (streamFullOutcome.sourceWidth > 0) {
                            streamFullOutcome.sourceWidth to streamFullOutcome.sourceHeight
                        } else null,
                        knownFormat = curFmt,
                        elapsedMs = streamFullOutcome.elapsedMs
                    )
                }.getOrNull()
            }
            if (rebuiltMeta != null) meta = rebuiltMeta
            if (!suppressHistory) {
                vm.decodeCache.put(
                    cacheKey,
                    CachedImage(
                        fileName.ifBlank { mediaItem?.name.orEmpty() },
                        fileSizeBytes,
                        streamFullOutcome,
                        rebuiltMeta ?: meta,
                        curFmt,
                        motionSegment,
                        motionBytes
                    )
                )
            }
            return@LaunchedEffect
        }
        val upgraded = withContext(Dispatchers.Default) {
            runCatching {
                val f = withContext(Dispatchers.IO) { UriIo.read(context, uri, localPath = mediaItem?.path) }
                val decoded = vm.router.decode(
                    f.bytes, strategy, effectiveHdr, null, null,
                    fullResolution = hdrSkipsTiling || settings.fullResolution,
                    cacheDir = context.cacheDir,
                    preferP3 = preferP3
                )
                decoded.bitmap?.prepareToDraw()
                f to decoded
            }.getOrNull()
        }
        val bmp = upgraded?.second?.bitmap
        if (bmp != null) {
            val f = upgraded.first
            val newOutcome = upgraded.second
            val fmt = decodedFormat ?: com.agallary.format.FormatSniffer.detect(f.bytes)
            imageBitmap = bmp.asImageBitmap()
            outcome = newOutcome
            isScreenScaled = false
            AppLog.i("[Viewer] 放大触发原图升级：${bmp.width}×${bmp.height} (zoom=${"%.2f".format(zoomScale)})")
            val rebuiltMeta = withContext(Dispatchers.Default) {
                runCatching {
                    vm.metaExtractor.collect(
                        uri = uri,
                        bytes = f.bytes,
                        name = fileName.ifBlank { f.name },
                        sizeBytes = f.sizeBytes,
                        bitmap = bmp,
                        decodedBy = resolveDecodedBy(newOutcome, fmt, tiledDecoder),
                        fallbackReason = newOutcome.fallbackReason,
                        sourceSize = if (newOutcome.sourceWidth > 0) newOutcome.sourceWidth to newOutcome.sourceHeight else null,
                        av1 = if (fmt == ImageFormat.AVIF) AvifProbe.av1Config(f.bytes) else null,
                        knownFormat = fmt,
                        elapsedMs = newOutcome.elapsedMs
                    )
                }.getOrNull()
            }
            if (rebuiltMeta != null) meta = rebuiltMeta
            if (!suppressHistory) {
                vm.decodeCache.put(
                    cacheKey,
                    CachedImage(
                        fileName.ifBlank { f.name },
                        f.sizeBytes,
                        newOutcome,
                        rebuiltMeta ?: meta,
                        fmt,
                        motionSegment,
                        motionBytes
                    )
                )
            }
        }
    }

    // 克制低功耗相邻预热（仅 ±1）：仅活跃页停稳 150ms 后静默补热 DecodeCache（HorizontalPager 离屏页会直接命中）
    LaunchedEffect(uri, isActivePage, loading, nextItem?.key, prevItem?.key, strategy, effectiveHdr, preferP3, settings.fullResolution, localeKey) {
        if (!isActivePage || loading || suppressHistory) return@LaunchedEffect
        if (imageBitmap == null && animatedDrawable == null) return@LaunchedEffect
        val pm = context.getSystemService(Context.POWER_SERVICE) as? android.os.PowerManager
        if (pm?.isPowerSaveMode == true) return@LaunchedEffect
        delay(150)
        val lowRam = com.agallary.util.DevicePerfTier.isLowRam(context)
        if (lowRam && vm.decodeCache.utilization() >= 0.65f) return@LaunchedEffect
        val neighbors = if (lowRam) {
            listOfNotNull(nextItem).filter { it.isImage && it.uri != uri }
        } else {
            listOfNotNull(nextItem, prevItem).filter { it.isImage && it.uri != uri }
        }
        for (nb in neighbors) {
            // HorizontalPager(beyondViewportPageCount=1) 已挂载 ±1 页并自带停稳预热；此处跳过 RAW 避免重复解码
            if (pagerManaged && isRawLikeFileName(nb.name)) continue
            val nbKey = "${nb.uri}|$strategy|$effectiveHdr|$preferP3|${settings.fullResolution}|$localeKey"
            if (vm.decodeCache.get(nbKey) != null) continue
            val nbIsAvif = nb.mime.equals("image/avif", ignoreCase = true) ||
                nb.name.endsWith(".avif", ignoreCase = true)
            val cached = vm.decodeCache.getOrDecode(nbKey, cacheOnSuccess = true) {
                if (nbIsAvif) {
                    // 2.2.5：AVIF 相邻低优先级静默预热（主用 12MP/50MP AVIF 滑页 0ms 秒出）
                    if (nb.sizeBytes > 24L * 1024 * 1024L || com.agallary.util.ActiveLoadCoordinator.isViewerDecoding()) {
                        return@getOrDecode null
                    }
                    withContext(Dispatchers.Default) {
                        val prevPrio = runCatching { android.os.Process.getThreadPriority(android.os.Process.myTid()) }.getOrNull()
                        runCatching { android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_BACKGROUND) }
                        try {
                            val metaHint = if (nb.sizeBytes > 0L) UriIo.Meta(nb.name, nb.sizeBytes) else null
                            val payload = withContext(Dispatchers.IO) {
                                runCatching { UriIo.read(context, nb.uri, metaHint, localPath = nb.path) }.getOrNull()
                            } ?: return@withContext null
                            val fmt = com.agallary.format.FormatSniffer.detect(payload.bytes)
                            if (fmt != ImageFormat.AVIF) return@withContext null
                            val avifInfo = runCatching { AvifProbe.inspectFast(payload.bytes) }.getOrNull()
                            val decoded = vm.router.decode(
                                bytes = payload.bytes,
                                strategy = strategy,
                                wideColor = effectiveHdr,
                                trace = null,
                                info = avifInfo,
                                fullResolution = settings.fullResolution,
                                cacheDir = context.cacheDir,
                                preferP3 = preferP3,
                                maxSidePx = screenMaxSidePx
                            )
                            val bmp = decoded.bitmap ?: return@withContext null
                            bmp.prepareToDraw()
                            CachedImage(nb.name, payload.sizeBytes, decoded, null, ImageFormat.AVIF, null, null)
                        } finally {
                            if (prevPrio != null) runCatching { android.os.Process.setThreadPriority(prevPrio) }
                        }
                    }
                } else {
                    val fast = withContext(Dispatchers.IO) {
                        val prevPrio = runCatching { android.os.Process.getThreadPriority(android.os.Process.myTid()) }.getOrNull()
                        runCatching { android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_BACKGROUND) }
                        try {
                            com.agallary.decode.FastImageDecoder.tryDecodeFast(
                                context = context,
                                uri = nb.uri,
                                maxSidePx = screenMaxSidePx,
                                wideColor = effectiveHdr,
                                preferP3 = preferP3,
                                localPath = nb.path,
                                screenShortPx = screenShortPx,
                                screenLongPx = screenLongPx
                            )
                        } finally {
                            if (prevPrio != null) runCatching { android.os.Process.setThreadPriority(prevPrio) }
                        }
                    }
                    if (fast != null && fast.outcome.bitmap != null) {
                        CachedImage(nb.name, nb.sizeBytes, fast.outcome, null, fast.format, null, null)
                    } else null
                }
            }
            if (cached != null && AppLog.verbose) {
                AppLog.d("[Viewer] 预热相邻图完成：${nb.name} ${cached.outcome.elapsedMs}ms")
            }
        }
    }

    // 动图（GIF / 动态 WebP / HEIF / JXL）开启实时信息时按 800ms 窗口采样帧率
    LaunchedEffect(animatedDrawable, showLiveInfo, animRunning) {
        if (animatedDrawable == null || !showLiveInfo || !animRunning) {
            animFps = 0f
            return@LaunchedEffect
        }
        var lastCount = animFrameCounter.get()
        var lastAt = android.os.SystemClock.elapsedRealtime()
        while (true) {
            delay(800)
            val now = android.os.SystemClock.elapsedRealtime()
            val cur = animFrameCounter.get()
            val dt = (now - lastAt).coerceAtLeast(1L)
            val delta = cur - lastCount
            animFps = if (delta > 0) delta * 1000f / dt else 0f
            lastCount = cur
            lastAt = now
        }
    }

    LaunchedEffect(uri, strategy, effectiveHdr, preferP3, settings.fullResolution, localeKey, reloadToken) {
        val trace = PerfTrace()
        val activeCacheKey = "$uri|$strategy|$effectiveHdr|$preferP3|${settings.fullResolution}|$localeKey"

        if (!suppressHistory && reloadToken == 0) vm.decodeCache.get(activeCacheKey)?.let { cached ->
            fileName = displayNameOverride?.takeIf { it.isNotBlank() } ?: cached.name
            if (cached.sizeBytes > 0L) fileSizeBytes = cached.sizeBytes
            outcome = cached.outcome
            imageBitmap = cached.outcome.bitmap?.asImageBitmap()
            animatedDrawable = cached.outcome.drawable
            meta = cached.meta
            // 关键：缓存命中也要恢复真实格式和实况信息，否则"关掉再打开"时实况按钮会消失
            decodedFormat = cached.format
            isAvif = cached.format == ImageFormat.AVIF
            motionSegment = cached.motion
            motionBytes = cached.motionBytes
            isScreenScaled = cached.outcome.scaledDown
            loading = false
            AppLog.i("[Viewer] thumb-instant=${instantThumb != null} decode-fast=0ms cache-hit=true name=$fileName")
            trace.mark("命中缓存")
            trace.log("解码链路")
            // 解码完、元数据或实况信息还没解析完就切走/预热进来的条目：首帧显示后再异步补全
            val bmp = cached.outcome.bitmap
            if ((cached.meta == null || (com.agallary.av.media.MotionPhoto.isCandidateFormat(cached.format) && cached.motion == null)) && bmp != null) {
                val cachedFmt = cached.format ?: ImageFormat.UNKNOWN
                val isCachedRaw = cachedFmt == ImageFormat.RAW || cachedFmt == ImageFormat.TIFF
                if (isCachedRaw) {
                    // RAW 元数据仅在当前页停稳且不在滑页时于低优先级后台线程补全，避免滑页抢占 UI/RenderThread
                    snapshotFlow { isActiveState.value && !isScrollingState.value }.first { it }
                }
                withFrameNanos { }
                val decodedByLabel = resolveDecodedBy(cached.outcome, cachedFmt, tiledDecoder)
                val metaDispatcher = if (isCachedRaw) com.agallary.decode.RawStreamDecoder.rawDispatcher else Dispatchers.IO
                val extra = withContext(metaDispatcher) {
                    runCatching {
                        val fileMeta = UriIo.queryMeta(context, uri)
                        val m = cached.meta ?: vm.metaExtractor.collectStreaming(
                            uri = uri,
                            name = fileName.ifBlank { fileMeta.name },
                            sizeBytes = fileMeta.sizeBytes,
                            bitmap = bmp,
                            decodedBy = decodedByLabel,
                            fallbackReason = cached.outcome.fallbackReason,
                            sourceSize = if (cached.outcome.sourceWidth > 0) cached.outcome.sourceWidth to cached.outcome.sourceHeight else null,
                            knownFormat = cachedFmt,
                            elapsedMs = cached.outcome.elapsedMs
                        )
                        val seg = cached.motion ?: if (com.agallary.av.media.MotionPhoto.isCandidateFormat(cached.format)) {
                            runCatching { com.agallary.av.media.MotionPhoto.detect(context, uri) }.getOrNull()
                        } else null
                        Triple(m, seg, null as ByteArray?)
                    }.getOrNull()
                }
                if (extra != null) {
                    meta = extra.first
                    if (extra.second != null) {
                        if (cached.motion == null) {
                            logMotionDetected(extra.second!!, cached.format, fileName)
                        }
                        motionSegment = extra.second
                        motionBytes = extra.third
                    }
                    vm.decodeCache.put(
                        activeCacheKey,
                        cached.copy(meta = extra.first, motion = extra.second, motionBytes = extra.third)
                    )
                }
            }
            return@LaunchedEffect
        }

        loading = true
        outcome = null
        imageBitmap = null
        tiledDecoder = null
        meta = null
        motionSegment = null
        motionBytes = null
        animBitrateBps = 0
        isScreenScaled = false
        fullResUpgradeStarted = false

        // 2.2.5：利用 mediaItem 已知格式/尺寸减少无谓的 ContentResolver/FUSE 重复打开
        val hintName = displayNameOverride?.takeIf { it.isNotBlank() } ?: mediaItem?.name.orEmpty()
        val isAvifHint = mediaItem?.mime.equals("image/avif", ignoreCase = true) ||
            hintName.endsWith(".avif", ignoreCase = true)
        val knownBelowTileThreshold = mediaItem != null && mediaItem.width > 0 && mediaItem.height > 0 &&
            !com.agallary.decode.TiledRegionDecoder.needsTiling(mediaItem.width, mediaItem.height)

        // 需求 R6-5：高像素 ISO BMFF `grid` AVIF 流式零全图切块通道（只读 ~8KB meta 盒，彻底解除大文件堆上限）
        // 2.2.4：在真 HDR 屏幕上浏览 HDR Grid AVIF（如 50MP PQ/HLG 网格图）时跳过 8-bit SDR 切块，
        // 改走原生 8 核并行 `nativeDecodeAvifGrid` 直出 16-bit RGBA_F16 真 HDR！
        // 2.2.5：已知 ≤24MP 且单边 ≤6000px（如 12MP 4096×3072）直接跳过 tryOpenGrid，省去一次完整 FD 打开与容器解析。
        val skipGridForTrueHdr = effectiveHdr && likelyHdr
        val shouldTryGrid = !skipGridForTrueHdr && !knownBelowTileThreshold &&
            (isAvifHint || mediaItem == null || mediaItem.mime.isBlank() || mediaItem.mime.equals("image/heif", ignoreCase = true))
        val gridAvif = if (shouldTryGrid) {
            withContext(Dispatchers.IO) {
                com.agallary.decode.AvifTiledRegionDecoder.tryOpenGrid(context, uri)
            }
        } else null
        if (gridAvif != null) {
            val startedMs = android.os.SystemClock.elapsedRealtime()
            val baseBmp = try {
                withContext(Dispatchers.Default) {
                    gridAvif.decodeBaseBitmap(minOf(screenMaxSidePx, 2048))
                }
            } catch (c: kotlinx.coroutines.CancellationException) {
                gridAvif.close()
                throw c
            } catch (t: Throwable) {
                AppLog.w("[AvifTile] grid 底图拼装失败，回退常规通道：${t.message}")
                null
            }
            if (baseBmp != null) {
                val elapsed = (android.os.SystemClock.elapsedRealtime() - startedMs).coerceAtLeast(0L)
                val resolvedName = displayNameOverride?.takeIf { it.isNotBlank() }
                    ?: fileName.ifBlank { withContext(Dispatchers.IO) { UriIo.queryMeta(context, uri).name } }
                val avifOutcome = DecodeOutcome(
                    bitmap = baseBmp,
                    used = DecodeStrategy.HARDWARE_DIRECT,
                    sourceWidth = gridAvif.displayWidth,
                    sourceHeight = gridAvif.displayHeight,
                    elapsedMs = elapsed,
                    fallbackReason = gridAvif.describeMode()
                )
                fileName = resolvedName
                decodedFormat = ImageFormat.AVIF
                isAvif = true
                outcome = avifOutcome
                imageBitmap = baseBmp.asImageBitmap()
                if (isActivePage) {
                    tiledDecoder = gridAvif
                } else {
                    gridAvif.close()
                }
                isScreenScaled = false
                loading = false
                AppLog.i(
                    "[Viewer] thumb-instant=${instantThumb != null} avif-grid-base=${elapsed}ms " +
                        "${baseBmp.width}x${baseBmp.height} src=${gridAvif.displayWidth}x${gridAvif.displayHeight} name=$resolvedName"
                )
                if (!suppressHistory) {
                    vm.decodeCache.put(
                        cacheKey,
                        CachedImage(resolvedName, fileSizeBytes, avifOutcome, null, ImageFormat.AVIF, null, null)
                    )
                }
                withFrameNanos { }
                val metaInfo = withContext(Dispatchers.IO) {
                    runCatching {
                        val fileMeta = UriIo.queryMeta(context, uri)
                        val m = vm.metaExtractor.collectStreaming(
                            uri = uri,
                            name = resolvedName.ifBlank { fileMeta.name },
                            sizeBytes = fileMeta.sizeBytes.takeIf { it > 0L } ?: fileSizeBytes,
                            bitmap = baseBmp,
                            decodedBy = gridAvif.channelLabel,
                            fallbackReason = avifOutcome.fallbackReason,
                            sourceSize = gridAvif.displayWidth to gridAvif.displayHeight,
                            av1 = gridAvif.av1Config,
                            knownFormat = ImageFormat.AVIF,
                            elapsedMs = avifOutcome.elapsedMs
                        )
                        val seg = runCatching { com.agallary.av.media.MotionPhoto.detect(context, uri) }.getOrNull()
                        Triple(fileMeta.sizeBytes, m, seg)
                    }.getOrNull()
                }
                if (metaInfo != null) {
                    if (metaInfo.first > 0L) fileSizeBytes = metaInfo.first
                    meta = metaInfo.second
                    if (metaInfo.third != null) {
                        motionSegment = metaInfo.third
                        motionBytes = null
                        logMotionDetected(metaInfo.third!!, ImageFormat.AVIF, resolvedName)
                    }
                    if (!suppressHistory) {
                        vm.decodeCache.put(
                            cacheKey,
                            CachedImage(resolvedName, fileSizeBytes, avifOutcome, metaInfo.second, ImageFormat.AVIF, metaInfo.third, null)
                        )
                    }
                }
                return@LaunchedEffect
            } else {
                gridAvif.close()
            }
        }

        // 2.3.0 单遍头部探测直连底图通道：
        // 一次 64KB 探测同时拿齐真实格式、显示宽高、EXIF 方向、UltraHDR/GainMap/cICP 标记并预热 HdrSyncProbe，
        // 彻底消除原流程中 peekStaticFormat + peekDimensions + tryDecodeFast + ExifInterface + HdrSyncProbe 五次重复打开。
        val staticProbe = if (!isAvifHint) {
            withContext(Dispatchers.IO) {
                com.agallary.decode.FastImageDecoder.probeStaticImage(
                    context = context,
                    uri = uri,
                    localPath = mediaItem?.path
                )
            }
        } else null
        probedStatic = staticProbe
        probedOrientation = staticProbe?.orientation?.takeIf { staticProbe.orientationKnown }
        if (staticProbe != null) {
            likelyHdr = staticProbe.isLikelyHdr
        }
        val staticFastFmt = staticProbe?.format
        val peekedDims = when {
            staticProbe == null -> null
            staticProbe.hasDimensions -> staticProbe.displayWidth to staticProbe.displayHeight
            com.agallary.decode.TiledRegionDecoder.isFormatEligible(staticProbe.format) -> {
                withContext(Dispatchers.IO) {
                    com.agallary.decode.FastImageDecoder.peekDimensions(
                        context = context,
                        uri = uri,
                        format = staticProbe.format,
                        localPath = mediaItem?.path
                    )
                }
            }
            else -> null
        }
        val isLargeForTiling = peekedDims != null &&
            com.agallary.decode.TiledRegionDecoder.needsTiling(peekedDims.first, peekedDims.second)
        val useFastPath = staticFastFmt != null && (
            isLargeForTiling ||
                (!settings.fullResolution && strategy != DecodeStrategy.SOFTWARE && reloadToken == 0)
            )
        if (staticFastFmt != null) {
            AppLog.i(
                "[Viewer] fast-gate format=${staticFastFmt.label} dims=${peekedDims?.first ?: 0}x${peekedDims?.second ?: 0} " +
                    "isLarge=$isLargeForTiling useFastPath=$useFastPath fullRes=${settings.fullResolution} " +
                    "strategy=$strategy reload=$reloadToken"
            )
        }
        if (useFastPath) {
            com.agallary.util.ActiveLoadCoordinator.beginViewerDecode()
            val fastCached = try {
                vm.decodeCache.getOrDecode(cacheKey, cacheOnSuccess = !suppressHistory) {
                    val fast = withContext(Dispatchers.IO) {
                        com.agallary.decode.FastImageDecoder.tryDecodeFast(
                            context = context,
                            uri = uri,
                            maxSidePx = screenMaxSidePx,
                            wideColor = effectiveHdr,
                            preferP3 = preferP3,
                            localPath = mediaItem?.path,
                            screenShortPx = screenShortPx,
                            screenLongPx = screenLongPx,
                            probeHint = staticProbe
                        )
                    }
                    if (fast != null && fast.outcome.bitmap != null) {
                        // 首帧关键路径优先复用 mediaItem 已知名称与体积，免一次同步 ContentResolver DB 往返
                        val hasKnownMeta = (displayNameOverride?.isNotBlank() == true || fileName.isNotBlank() || !mediaItem?.name.isNullOrBlank()) &&
                            (fileSizeBytes > 0L || (mediaItem?.sizeBytes ?: 0L) > 0L)
                        val metaQuick = if (hasKnownMeta) null else withContext(Dispatchers.IO) {
                            runCatching { UriIo.queryMeta(context, uri) }.getOrNull()
                        }
                        val resolved = displayNameOverride?.takeIf { it.isNotBlank() }
                            ?: fileName.ifBlank { mediaItem?.name?.takeIf { it.isNotBlank() } ?: metaQuick?.name.orEmpty() }
                        val resolvedSz = fileSizeBytes.takeIf { it > 0L }
                            ?: mediaItem?.sizeBytes?.takeIf { it > 0L }
                            ?: (metaQuick?.sizeBytes ?: 0L)
                        CachedImage(
                            name = resolved,
                            sizeBytes = resolvedSz,
                            outcome = fast.outcome,
                            meta = null,
                            format = fast.format,
                            motion = null,
                            motionBytes = null
                        )
                    } else null
                }
            } finally {
                com.agallary.util.ActiveLoadCoordinator.endViewerDecode()
            }
            val fastOutcome = fastCached?.outcome
            val fastBmp = fastOutcome?.bitmap
            val fastFormat = fastCached?.format
            if (fastCached != null && fastOutcome != null && fastBmp != null && fastFormat != null) {
                val resolvedName = displayNameOverride?.takeIf { it.isNotBlank() } ?: fastCached.name
                val isTiledCandidate = com.agallary.decode.TiledRegionDecoder.isFormatEligible(fastFormat) &&
                    com.agallary.decode.TiledRegionDecoder.needsTiling(fastOutcome.sourceWidth, fastOutcome.sourceHeight)
                fileName = resolvedName
                if (fastCached.sizeBytes > 0L) fileSizeBytes = fastCached.sizeBytes
                decodedFormat = fastFormat
                isAvif = false
                outcome = fastOutcome
                imageBitmap = fastBmp.asImageBitmap()
                isScreenScaled = fastOutcome.scaledDown && !isTiledCandidate
                loading = false
                AppLog.i(
                    "[Viewer] thumb-instant=${instantThumb != null} decode-fast=${fastOutcome.elapsedMs}ms " +
                        "format=${fastFormat} tiled=$isTiledCandidate ${fastBmp.width}x${fastBmp.height} " +
                        "src=${fastOutcome.sourceWidth}x${fastOutcome.sourceHeight} name=$resolvedName"
                )
                // 先让高清首帧上屏，再流式异步补全 EXIF 与实况照片检测（绝不把 24MB 整文件读入 Java 堆）
                withFrameNanos { }
                val decodedByLabel = resolveDecodedBy(fastOutcome, fastFormat, tiledDecoder)
                val secondary = withContext(Dispatchers.IO) {
                    runCatching {
                        val fileMeta = UriIo.queryMeta(context, uri)
                        val m = vm.metaExtractor.collectStreaming(
                            uri = uri,
                            name = resolvedName.ifBlank { fileMeta.name },
                            sizeBytes = fileMeta.sizeBytes,
                            bitmap = fastBmp,
                            decodedBy = decodedByLabel,
                            fallbackReason = fastOutcome.fallbackReason,
                            sourceSize = if (fastOutcome.sourceWidth > 0) fastOutcome.sourceWidth to fastOutcome.sourceHeight else null,
                            knownFormat = fastFormat,
                            elapsedMs = fastOutcome.elapsedMs
                        )
                        val seg = if (com.agallary.av.media.MotionPhoto.isCandidateFormat(fastFormat)) {
                            runCatching { com.agallary.av.media.MotionPhoto.detect(context, uri) }.getOrNull()
                        } else null
                        Triple(fileMeta.sizeBytes, seg, m)
                    }.getOrNull()
                }
                if (secondary != null) {
                    val (sz, seg, m) = secondary
                    if (sz > 0L) fileSizeBytes = sz
                    if (seg != null) {
                        motionSegment = seg
                        motionBytes = null
                        logMotionDetected(seg, fastFormat, resolvedName)
                    }
                    meta = m
                    if (!suppressHistory) {
                        vm.decodeCache.put(
                            cacheKey,
                            CachedImage(resolvedName, sz, fastOutcome, m, fastFormat, seg, null)
                        )
                    }
                }
                return@LaunchedEffect
            }
        }

        // 1.7.2 流式 RAW 快速通道（零 15–80MB 全文件进堆 + Pager 滑动门控 + DecodeCache 并发合并 + 低优先级单线程）：
        // - 所有 RAW 解码统一经 DecodeCache.getOrDecode 去重合并并运行在 THREAD_PRIORITY_BACKGROUND 单线程调度器，
        //   双核低配机上始终留 1 核给 UI/RenderThread，彻底消除双线程重复解码与 slow_ui；
        // - 滑动中（isPagerScrolling）不做任何 RAW 解码/EXIF，仅展示缓存图或缩略图保证 60fps；
        // - 翻页首帧按 ≤1600px 智能选切片（零 CPU createScaledBitmap，GPU 纹理降 4×），放大 >1.8× 再升格全尺寸。
        val rawKind = if (staticFastFmt == null && !isAvifHint) {
            withContext(com.agallary.decode.RawStreamDecoder.rawDispatcher) {
                com.agallary.decode.RawStreamDecoder.peekRawKind(context, uri)
            }
        } else null
        if (rawKind != null) {
            if (rawKind == com.agallary.decode.RawStreamDecoder.RawKind.DNG) {
                // DNG 解拜耳偏重：等页停稳且 Pager 停止滑动后再稳态延迟 80ms 才启动，连滑经过的 DNG 零启动开销
                while (true) {
                    snapshotFlow { isSettledState.value && !isScrollingState.value }.first { it }
                    delay(80L)
                    if (isSettledState.value && !isScrollingState.value) break
                }
            } else if (!isActiveState.value) {
                // 离屏 ±1 相机 RAW 页：等停稳且延迟 220ms 让活跃页先解完；连滑翻页期间自动取消零浪费
                while (true) {
                    snapshotFlow { !isScrollingState.value }.first { it }
                    delay(220L)
                    if (!isScrollingState.value) break
                }
            } else {
                // 活跃相机 RAW 页：等滑动手势/动画落稳后再触发解码与纹理上传，避免滑页中掉帧
                snapshotFlow { !isScrollingState.value }.first { it }
            }

            // 全通道经 DecodeCache.getOrDecode 合并去重（离屏页 / 活跃页并发命中同一 URI 仅解一次）
            val rawCached = vm.decodeCache.getOrDecode(
                key = activeCacheKey,
                cacheOnSuccess = !suppressHistory && reloadToken == 0
            ) {
                com.agallary.util.ActiveLoadCoordinator.beginViewerDecode()
                try {
                    withContext(com.agallary.decode.RawStreamDecoder.rawDispatcher) {
                        val allowHeavy = isSettledState.value && !isScrollingState.value
                        val decoded = com.agallary.decode.RawStreamDecoder.tryDecodeStreaming(
                            context = context,
                            uri = uri,
                            rawKind = rawKind,
                            maxSidePx = screenMaxSidePx,
                            fullResolution = settings.fullResolution,
                            allowHeavyDemosaic = allowHeavy
                        )
                        val bmp = decoded?.outcome?.bitmap
                        if (decoded != null && bmp != null) {
                            bmp.prepareToDraw()
                            val quickMeta = runCatching { UriIo.queryMeta(context, uri) }.getOrNull()
                            val resolved = displayNameOverride?.takeIf { it.isNotBlank() }
                                ?: fileName.ifBlank { quickMeta?.name.orEmpty() }
                            val resolvedSz = quickMeta?.sizeBytes?.takeIf { it > 0L } ?: fileSizeBytes
                            CachedImage(
                                name = resolved,
                                sizeBytes = resolvedSz,
                                outcome = decoded.outcome,
                                meta = null,
                                format = decoded.format,
                                motion = null,
                                motionBytes = null
                            )
                        } else null
                    }
                } finally {
                    com.agallary.util.ActiveLoadCoordinator.endViewerDecode()
                }
            }

            // 极少数无 ≥1024px 内嵌预览的相机 RAW 若因未停稳返回 null，等停稳后再走一次流式全解
            val finalRawCached = rawCached ?: if (isActiveState.value) {
                snapshotFlow { isSettledState.value && !isScrollingState.value }.first { it }
                vm.decodeCache.getOrDecode(
                    key = activeCacheKey,
                    cacheOnSuccess = !suppressHistory && reloadToken == 0
                ) {
                    com.agallary.util.ActiveLoadCoordinator.beginViewerDecode()
                    try {
                        withContext(com.agallary.decode.RawStreamDecoder.rawDispatcher) {
                            val decoded = com.agallary.decode.RawStreamDecoder.tryDecodeStreaming(
                                context = context,
                                uri = uri,
                                rawKind = rawKind,
                                maxSidePx = screenMaxSidePx,
                                fullResolution = settings.fullResolution,
                                allowHeavyDemosaic = true
                            )
                            val bmp = decoded?.outcome?.bitmap
                            if (decoded != null && bmp != null) {
                                bmp.prepareToDraw()
                                val quickMeta = runCatching { UriIo.queryMeta(context, uri) }.getOrNull()
                                val resolved = displayNameOverride?.takeIf { it.isNotBlank() }
                                    ?: fileName.ifBlank { quickMeta?.name.orEmpty() }
                                val resolvedSz = quickMeta?.sizeBytes?.takeIf { it > 0L } ?: fileSizeBytes
                                CachedImage(resolved, resolvedSz, decoded.outcome, null, decoded.format, null, null)
                            } else null
                        }
                    } finally {
                        com.agallary.util.ActiveLoadCoordinator.endViewerDecode()
                    }
                }
            } else null

            val rawBmp = finalRawCached?.outcome?.bitmap
            if (finalRawCached != null && rawBmp != null) {
                val resolvedName = displayNameOverride?.takeIf { it.isNotBlank() } ?: finalRawCached.name
                val resolvedSize = finalRawCached.sizeBytes.takeIf { it > 0L } ?: fileSizeBytes
                val rawFormat = finalRawCached.format ?: ImageFormat.RAW
                fileName = resolvedName
                if (resolvedSize > 0L) fileSizeBytes = resolvedSize
                decodedFormat = rawFormat
                isAvif = false
                outcome = finalRawCached.outcome
                imageBitmap = rawBmp.asImageBitmap()
                meta = finalRawCached.meta
                isScreenScaled = finalRawCached.outcome.scaledDown
                loading = false

                // 仅当前活跃且已停稳页在低优先级后台线程补全 RAW EXIF（离屏预解页不做多余 EXIF I/O）
                if (finalRawCached.meta == null) {
                    snapshotFlow { isActiveState.value && !isScrollingState.value }.first { it }
                    withFrameNanos { }
                    val rawMeta = withContext(com.agallary.decode.RawStreamDecoder.rawDispatcher) {
                        runCatching {
                            vm.metaExtractor.collectStreaming(
                                uri = uri,
                                name = resolvedName,
                                sizeBytes = resolvedSize,
                                bitmap = rawBmp,
                                decodedBy = resolveDecodedBy(finalRawCached.outcome, rawFormat, tiledDecoder),
                                fallbackReason = finalRawCached.outcome.fallbackReason,
                                sourceSize = if (finalRawCached.outcome.sourceWidth > 0) {
                                    finalRawCached.outcome.sourceWidth to finalRawCached.outcome.sourceHeight
                                } else null,
                                knownFormat = rawFormat,
                                elapsedMs = finalRawCached.outcome.elapsedMs
                            )
                        }.getOrNull()
                    }
                    if (rawMeta != null) {
                        meta = rawMeta
                        if (!suppressHistory) {
                            vm.decodeCache.put(activeCacheKey, finalRawCached.copy(meta = rawMeta))
                        }
                    }
                }
                return@LaunchedEffect
            }
        }

        // 2.2.5：Pager 离屏 ±1 页遇到 AVIF/JXL 等重型解码时主动避让活跃页与滑页期，
        // 保证活跃页独占 100% 全部 8 核极速首帧，活跃页完成后再静默预解离屏页进入 DecodeCache。
        if (pagerManaged && !isActiveState.value) {
            while (!isActiveState.value) {
                snapshotFlow { isActiveState.value || !isScrollingState.value }.first { it }
                if (isActiveState.value) break
                delay(150L)
                if (isActiveState.value) break
                if (!com.agallary.util.ActiveLoadCoordinator.isViewerDecoding() && !isScrollingState.value) break
            }
            if (!suppressHistory && reloadToken == 0) {
                vm.decodeCache.get(activeCacheKey)?.let { cached ->
                    fileName = displayNameOverride?.takeIf { it.isNotBlank() } ?: cached.name
                    if (cached.sizeBytes > 0L) fileSizeBytes = cached.sizeBytes
                    outcome = cached.outcome
                    imageBitmap = cached.outcome.bitmap?.asImageBitmap()
                    animatedDrawable = cached.outcome.drawable
                    meta = cached.meta
                    decodedFormat = cached.format
                    isAvif = cached.format == ImageFormat.AVIF
                    motionSegment = cached.motion
                    motionBytes = cached.motionBytes
                    isScreenScaled = cached.outcome.scaledDown
                    loading = false
                    return@LaunchedEffect
                }
            }
        }

        // 解码出来的自绘动图：协程在 withContext 返回前后被取消（快速划走/返回）时结果会被丢掉，
        // 这里记住它，取消时立刻释放 native 资源
        var produced: android.graphics.drawable.Drawable? = null
        val activeDecodeFlag = isActiveState.value
        if (activeDecodeFlag) com.agallary.util.ActiveLoadCoordinator.beginViewerDecode()
        val stage = try { withContext(Dispatchers.Default) {
            var file: FilePayload? = null
            try {
                val fileMeta = if (mediaItem != null && mediaItem.sizeBytes > 0L && mediaItem.name.isNotBlank()) {
                    UriIo.Meta(mediaItem.name, mediaItem.sizeBytes)
                } else {
                    withContext(Dispatchers.IO) { UriIo.queryMeta(context, uri) }
                }
                // 超大文件（几百 MB 的 TIFF/全景）整个读进 Java 堆会直接 OOM：超过堆上限的 1/3 时
                // 改用系统缩略图（2048px）预览，并在徽标说明里写清楚
                val heapCap = Runtime.getRuntime().maxMemory() / 3
                if (fileMeta.sizeBytes > heapCap) {
                    val previewStarted = android.os.SystemClock.elapsedRealtime()
                    val preview = withContext(Dispatchers.IO) {
                        runCatching { context.contentResolver.loadThumbnail(uri, android.util.Size(2048, 2048), null) }.getOrNull()
                    }
                    val previewElapsed = (android.os.SystemClock.elapsedRealtime() - previewStarted).coerceAtLeast(0L)
                    val peekFmt = withContext(Dispatchers.IO) {
                        com.agallary.decode.FastImageDecoder.peekStaticFormat(context, uri)
                            ?: peekHeaderFormat(context, uri)
                    } ?: ImageFormat.UNKNOWN
                    val seg = if (com.agallary.av.media.MotionPhoto.isCandidateFormat(peekFmt)) {
                        withContext(Dispatchers.IO) {
                            runCatching { com.agallary.av.media.MotionPhoto.detect(context, uri) }.getOrNull()
                        }
                    } else null
                    AppLog.w("[Viewer] 文件 ${fileMeta.sizeBytes / 1048576}MB 超过 ${heapCap / 1048576}MB，显示预览 ok=${preview != null}")
                    return@withContext Stage(
                        file = null, info = null,
                        outcome = if (preview != null) DecodeOutcome(
                            bitmap = preview, used = strategy,
                            elapsedMs = previewElapsed,
                            fallbackReason = "超大文件预览（2048px）"
                        ) else DecodeOutcome(
                            error = "文件过大（${fileMeta.sizeBytes / 1048576}MB），无法完整读取",
                            used = strategy,
                            elapsedMs = previewElapsed
                        ),
                        format = peekFmt,
                        motion = seg,
                        name = fileMeta.name
                    )
                }
                file = withContext(Dispatchers.IO) {
                    UriIo.read(context, uri, fileMeta, localPath = mediaItem?.path)
                }
                trace.mark("读取")
                val format = com.agallary.format.FormatSniffer.detect(file.bytes)
                trace.mark("探测格式")
                val info = if (format == ImageFormat.AVIF) {
                    runCatching { AvifProbe.inspectFast(file.bytes) }.getOrNull()
                } else {
                    null
                }
                trace.mark("探测")
                val decoded = vm.router.decode(
                    file.bytes, strategy, effectiveHdr, trace, info,
                    fullResolution = settings.fullResolution,
                    cacheDir = context.cacheDir,
                    preferP3 = preferP3,
                    maxSidePx = screenMaxSidePx
                )
                produced = decoded.drawable
                if (!isActive) throw kotlinx.coroutines.CancellationException()
                trace.mark("解码完成")
                // 纹理上传提前到解码线程做：否则大图的第一帧要在 RenderThread 上同步上传几十 MB，
                // 正好撞在查看器的入场动画里
                decoded.bitmap?.prepareToDraw()
                // 2.2.5：实况照片检测挪至首帧上屏之后异步执行，不阻塞首帧显示
                Stage(file, info, decoded, format, motion = null)
            } catch (t: kotlinx.coroutines.CancellationException) {
                throw t
            } catch (t: Throwable) {
                Stage(
                    file = file,
                    info = null,
                    outcome = DecodeOutcome(
                        error = "读取文件失败：${t.message ?: t::class.java.simpleName}",
                        used = strategy
                    ),
                    format = ImageFormat.UNKNOWN
                )
            }
        } } catch (c: kotlinx.coroutines.CancellationException) {
            produced.releaseIfNative()
            throw c
        } finally {
            if (activeDecodeFlag) com.agallary.util.ActiveLoadCoordinator.endViewerDecode()
        }
        fileName = displayNameOverride?.takeIf { it.isNotBlank() }
            ?: (stage.file?.name ?: stage.name ?: fileName)
        if ((stage.file?.sizeBytes ?: 0L) > 0L) fileSizeBytes = stage.file!!.sizeBytes
        decodedFormat = stage.format
        isAvif = stage.format == ImageFormat.AVIF
        if (stage.motion != null) {
            motionBytes = stage.file?.bytes
            motionSegment = stage.motion
            logMotionDetected(stage.motion, stage.format, fileName)
        }
        if (stage.outcome.drawable != null && stage.file != null) {
            animBitrateBps = estimateAnimatedBitrateBps(stage.file.bytes)
        }

        val result = stage.outcome
        val isTiledResult = stage.format == ImageFormat.AVIF &&
            com.agallary.decode.TiledRegionDecoder.needsTiling(result.sourceWidth, result.sourceHeight)
        outcome = result
        imageBitmap = result.bitmap?.asImageBitmap()
        animatedDrawable = result.drawable
        isScreenScaled = result.scaledDown && !isTiledResult
        loading = false
        // 位图一出来就进缓存（元数据随后补）：隐藏媒体不进内存缓存，避免解密位图滞留
        if (!suppressHistory && result.bitmap != null && result.drawable == null && stage.file != null) {
            vm.decodeCache.put(
                cacheKey,
                CachedImage(fileName.ifBlank { stage.file.name }, stage.file.sizeBytes, result, null, stage.format, stage.motion, null)
            )
        }
        withFrameNanos { }
        trace.mark("首帧上屏")

        val bitmap = result.bitmap
        val file = stage.file
        if (file == null || (bitmap == null && result.drawable == null)) {
            if (file == null && (bitmap != null || result.drawable != null)) {
                val previewMeta = withContext(Dispatchers.IO) {
                    runCatching {
                        val fileMeta = UriIo.queryMeta(context, uri)
                        vm.metaExtractor.collectStreaming(
                            uri = uri,
                            name = fileName.ifBlank { fileMeta.name },
                            sizeBytes = fileMeta.sizeBytes.takeIf { it > 0L } ?: fileSizeBytes,
                            bitmap = bitmap,
                            decodedBy = resolveDecodedBy(result, stage.format, tiledDecoder),
                            fallbackReason = result.fallbackReason,
                            sourceSize = if (result.sourceWidth > 0) result.sourceWidth to result.sourceHeight else null,
                            knownFormat = stage.format,
                            elapsedMs = result.elapsedMs
                        )
                    }.getOrNull()
                }
                if (previewMeta != null) meta = previewMeta
            }
            trace.log("解码链路")
            return@LaunchedEffect
        }
        if (bitmap != null) logDecoded(bitmap, result, stage.info) else
            AppLog.i("动图：${result.sourceWidth}×${result.sourceHeight}")

        val postResult = withContext(Dispatchers.Default) {
            val m = runCatching {
                vm.metaExtractor.collect(
                    uri = uri,
                    bytes = file.bytes,
                    name = fileName.ifBlank { file.name },
                    sizeBytes = file.sizeBytes,
                    bitmap = bitmap,
                    decodedBy = resolveDecodedBy(result, stage.format, tiledDecoder),
                    fallbackReason = result.fallbackReason,
                    sourceSize = if (result.sourceWidth > 0) {
                        result.sourceWidth to result.sourceHeight
                    } else {
                        null
                    },
                    av1 = stage.info?.av1,
                    knownFormat = stage.format,
                    elapsedMs = result.elapsedMs
                )
            }.getOrNull()
            val seg = if (stage.motion != null) {
                stage.motion
            } else if (com.agallary.av.media.MotionPhoto.isCandidateFormat(stage.format)) {
                runCatching { com.agallary.av.media.MotionPhoto.detect(file.bytes) }.getOrNull()
            } else null
            m to seg
        }
        val metaResult = postResult.first
        val detectedMotion = postResult.second
        meta = metaResult
        if (detectedMotion != null && motionSegment == null) {
            motionBytes = file.bytes
            motionSegment = detectedMotion
            logMotionDetected(detectedMotion, stage.format, fileName)
        }
        trace.mark("元数据")
        trace.log("解码链路")

        if (!suppressHistory && bitmap != null && result.drawable == null) {
            vm.decodeCache.put(
                cacheKey,
                CachedImage(fileName.ifBlank { file.name }, file.sizeBytes, result, metaResult, stage.format, detectedMotion, null)
            )
        }
    }

    // 图片页同样全屏：紧凑手机横屏始终隐藏系统栏；竖屏与平板横屏在控件可见时保留系统栏，隐藏控件时全屏沉浸
    val formFactor = rememberUiFormFactor()
    val isLandscape = formFactor.isLandscape
    val hideBarsForChrome = formFactor.hideViewerBarsWhenChromeVisible

    if (isActivePage) {
        ImmersiveMode(enabled = !chromeVisible || hideBarsForChrome)
    }

    // 需求 #3 & 2.2.6：结合 DisplayHdrCapability 精准门控 COLOR_MODE_HDR：
    // - 2.2.5 防回退：`RGBA_1010102` 仅在结合 `isWideHdrColorSpace` 或 `likelyHdr` 时才判为 HDR（普通 10-bit SDR AVIF 不误报）；
    // - Pager 内仅由 AvViewerHost.ViewerHdrWindowEffect 单一权威写 window.colorMode / desiredHdrHeadroom，消除同帧争抢；
    // - 独立打开（!pagerManaged）时由本页直接写入。
    val isHdrBitmap = isHdrBitmapOutcome(outcome, likelyHdr)
    val isHdrContent = isHdrBitmap || likelyHdr
    val wantWindowHdr = effectiveHdr && isHdrContent
    LaunchedEffect(isActivePage, isHdrContent) {
        if (isActivePage) {
            onHdrContentChange?.invoke(isHdrContent)
        }
    }
    val activity = remember(context) { context.findViewerActivity() }
    if (!pagerManaged && isActivePage && android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O && activity != null) {
        androidx.compose.runtime.SideEffect {
            val targetMode = if (wantWindowHdr) {
                android.content.pm.ActivityInfo.COLOR_MODE_HDR
            } else {
                android.content.pm.ActivityInfo.COLOR_MODE_DEFAULT
            }
            if (activity.window.colorMode != targetMode) {
                activity.window.colorMode = targetMode
            }
            if (android.os.Build.VERSION.SDK_INT >= 35) {
                val desired = if (wantWindowHdr) 0f else 1f
                if (activity.window.desiredHdrHeadroom != desired) {
                    activity.window.desiredHdrHeadroom = desired
                }
            }
        }
    }
    LaunchedEffect(isActivePage, effectiveHdr, preferP3, wantWindowHdr, isHdrBitmap, isHdrContent, outcome?.bitmap) {
        if (!isActivePage || activity == null) return@LaunchedEffect
        val bmp = outcome?.bitmap
        if (bmp != null && (effectiveHdr || isHdrBitmap)) {
            com.agallary.decode.HdrSyncProbe.markHdr(uri, isHdrContent)
        }
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O) {
            val targetMode = if (wantWindowHdr) {
                android.content.pm.ActivityInfo.COLOR_MODE_HDR
            } else {
                android.content.pm.ActivityInfo.COLOR_MODE_DEFAULT
            }
            AppLog.i(
                "[HDR] sync_load windowColorMode=${activity.window.colorMode} " +
                    "(target=$targetMode) hdrEnabled=${settings.hdrEnabled} effectiveHdr=$effectiveHdr " +
                    "preferP3=$preferP3 canTrueHdr=${hdrInfo.canRenderTrueHdr} ratio=${"%.2f".format(hdrInfo.hdrSdrRatio)} " +
                    "isHdrContent=$isHdrContent isHdrBitmap=$isHdrBitmap likelyHdr=$likelyHdr " +
                    "hasGainmap=${outcome?.hasGainmap == true} cs=${bmp?.colorSpace?.name ?: "null"}"
            )
            if (isHdrBitmap && bmp != null) {
                com.agallary.decode.HdrDiagnostics.log("Viewer:${decodedFormat?.label ?: "?"}", bmp)
            }
        }
    }
    // 仅在独立调用 ViewerScreen（非 AvViewerHost 管理）时由本页归还 COLOR_MODE_DEFAULT；
    // 在 HorizontalPager 内由 AvViewerHost.ViewerHdrWindowEffect 统一归还，避免滑页时窗口色彩模式反复抖动。
    if (isActivePage && !pagerManaged) {
        DisposableEffect(Unit) {
            onDispose {
                if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O) {
                    activity?.window?.let { w ->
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
    }

    val scheme = MaterialTheme.colorScheme

    // ---- 删除 / 重命名：相册条目走 MediaStore 的系统确认框 ----
    // 以前直接 resolver.delete / 要求 DocumentsContract Uri：别的应用拍的照片一律失败；
    // 有「所有文件访问」时 delete 又会绕过回收站永久删除（与网格里的删除不一致）。
    var pendingRename by remember(uri) { mutableStateOf<String?>(null) }
    val trashLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.StartIntentSenderForResult()
    ) { result ->
        AppLog.i("[Viewer] 删除确认返回 resultCode=${result.resultCode}")
        if (result.resultCode == Activity.RESULT_OK) {
            scope.launch {
                // API 29：系统只是授了权，还要再删一次；API 30+ 的回收站请求确认后已经生效
                val ok = android.os.Build.VERSION.SDK_INT >= 30 ||
                    withContext(Dispatchers.IO) { runCatching { context.contentResolver.delete(uri, null, null) > 0 }.getOrDefault(false) }
                if (ok) {
                    vm.removeRecent(uri.toString())
                    vm.removeBookmark(bookmarkUriStr)
                    toast(
                        context,
                        if (permanentDelete || android.os.Build.VERSION.SDK_INT < 30) "已永久删除" else "已移到「最近删除」"
                    )
                    onDeletedItem?.invoke()
                    onBack()
                } else {
                    toast(context, "删除失败")
                }
            }
        }
    }
    val writeLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.StartIntentSenderForResult()
    ) { result ->
        val name = pendingRename
        pendingRename = null
        if (result.resultCode == Activity.RESULT_OK && name != null) {
            scope.launch {
                val r = withContext(Dispatchers.IO) { renameMediaStore(context, uri, name) }
                r.onSuccess { fileName = name; toast(context, "已重命名为 $name") }
                    .onFailure { toast(context, "重命名失败：${it.message ?: "系统不允许"}") }
            }
        }
    }

    fun deleteNow() {
        if (!isMediaStore) {
            scope.launch {
                val result = withContext(Dispatchers.IO) { deleteDocument(context, uri) }
                if (result.isSuccess) {
                    vm.removeRecent(uri.toString())
                    vm.removeBookmark(bookmarkUriStr)
                    toast(context, "已删除")
                    onDeletedItem?.invoke()
                    onBack()
                } else {
                    toast(context, "删除失败：${result.exceptionOrNull()?.message ?: "系统不允许"}")
                }
            }
            return
        }
        scope.launch {
            val sender = withContext(Dispatchers.IO) { mediaStoreDeleteSender(context, uri, permanentDelete) }
            sender.onSuccess { s ->
                if (s == null) {
                    // API 29 且是旧存储模式 / 本应用自己的文件：已经直接删掉了
                    vm.removeRecent(uri.toString())
                    vm.removeBookmark(bookmarkUriStr)
                    toast(context, "已删除")
                    onDeletedItem?.invoke()
                    onBack()
                } else {
                    runCatching { trashLauncher.launch(androidx.activity.result.IntentSenderRequest.Builder(s).build()) }
                        .onFailure { toast(context, "删除失败：${it.message}") }
                }
            }.onFailure { toast(context, "删除失败：${it.message ?: "系统不允许"}") }
        }
    }

    fun renameNow(newName: String) {
        if (!isMediaStore) {
            scope.launch {
                val result = withContext(Dispatchers.IO) { renameDocument(context, uri, newName) }
                result.onSuccess {
                    fileName = newName
                    toast(context, "已重命名为 $newName")
                }.onFailure {
                    toast(context, "重命名失败：${it.message ?: "系统不允许"}")
                }
            }
            return
        }
        scope.launch {
            val r = withContext(Dispatchers.IO) { renameMediaStore(context, uri, newName) }
            r.onSuccess {
                fileName = newName
                toast(context, "已重命名为 $newName")
            }.onFailure { e ->
                // 别的应用的文件：API 30+ 申请写权限（系统确认框），API 29 用异常里带的授权动作
                val sender = when {
                    android.os.Build.VERSION.SDK_INT >= 30 -> runCatching {
                        android.provider.MediaStore.createWriteRequest(context.contentResolver, listOf(imageCollectionUri(uri))).intentSender
                    }.getOrNull()
                    e is android.app.RecoverableSecurityException -> e.userAction.actionIntent.intentSender
                    else -> null
                }
                if (sender != null) {
                    pendingRename = newName
                    runCatching { writeLauncher.launch(androidx.activity.result.IntentSenderRequest.Builder(sender).build()) }
                        .onFailure { toast(context, "重命名失败：${it.message}") }
                } else {
                    toast(context, "重命名失败：${e.message ?: "系统不允许"}")
                }
            }
        }
    }

    fun openMetaSheet() {
        showMetaSheet = true
        val seg = motionSegment
        if (seg != null && motionVideoInfo == null) {
            val data = motionBytes
            scope.launch {
                val vUri = withContext(Dispatchers.IO) {
                    runCatching {
                        if (data != null) com.agallary.av.media.MotionPhoto.extract(context, data, seg)
                        else com.agallary.av.media.MotionPhoto.extract(context, uri, seg)
                    }.getOrNull()
                }
                if (vUri != null) {
                    motionVideoInfo = withContext(Dispatchers.IO) {
                        runCatching { com.agallary.av.media.MediaProbe.probe(context, vUri, "MP4") }.getOrNull()
                    }
                }
            }
        }
    }

    fun startMotionPlayback() {
        val motion = motionSegment ?: return
        if (System.currentTimeMillis() < motionClickBlockedUntil) return
        val data = motionBytes
        scope.launch {
            // 优先零拷贝切片流式直放（免去 8K / 100MB 实况视频落盘拷贝与首帧延迟）
            val canSlice = withContext(Dispatchers.IO) {
                com.agallary.av.media.MotionPhotoSliceDataSource.canStream(context, uri, motion)
            }
            if (canSlice) {
                motionUsingSlice = true
                motionVideoUri = uri
                motionStarting = true
                motionPlaying = true
                setChromeVisible(true)
                return@launch
            }
            val videoUri = withContext(Dispatchers.IO) {
                if (data != null) com.agallary.av.media.MotionPhoto.extract(context, data, motion)
                else com.agallary.av.media.MotionPhoto.extract(context, uri, motion)
            }
            if (videoUri != null) {
                motionUsingSlice = false
                motionVideoUri = videoUri
                motionStarting = true
                motionPlaying = true
                setChromeVisible(true)
                // 异步补一次探测：容器没写码率时，用"文件大小/时长"做兜底显示
                if (motionVideoInfo == null) {
                    val info = withContext(Dispatchers.IO) {
                        runCatching { com.agallary.av.media.MediaProbe.probe(context, videoUri, "MP4") }.getOrNull()
                    }
                    if (info != null) motionVideoInfo = info
                }
            } else {
                toast(context, "抽取实况视频失败")
            }
        }
    }

    fun toggleAnim() {
        val a = animatedDrawable as? android.graphics.drawable.Animatable ?: return
        val wasRunning = a.isRunning
        if (wasRunning) {
            a.stop()
            animRunning = false
        } else {
            a.start()
            animRunning = true
        }
        AppLog.i("[Anim] toggleAnim wasRunning=$wasRunning nowRunning=$animRunning type=${a.javaClass.simpleName}")
    }

    fun toggleBookmarkNow() {
        val wasBookmarked = bookmarked
        vm.toggleBookmark(
            com.agallary.model.Bookmark(
                uri = bookmarkUriStr,
                displayName = fileName.ifBlank { "图片" },
                kind = "IMAGE",
                positionMs = 0L,
                durationMs = 0L,
                sizeBytes = fileSizeBytes
            ),
            existsUri = if (wasBookmarked) bookmarkUriStr else null
        )
        toast(context, if (wasBookmarked) "已取消书签" else "已添加书签")
    }


    // 毛玻璃按需启停：
    // - 离屏 ±1 Pager 页绝不挂接 Haze 离屏层（省 ~10–20MB 原生显存与翻页 GPU 开销）；
    // - 隐藏栏位后在 420ms 退场动画完成即卸载离屏层；
    // - 50MP+ 切块图积极缩放/拖拽期间暂停全屏离屏捕获，避免 60fps 全屏 tile canvas 双重 GPU 渲染，松手立刻恢复实时毛玻璃。
    val viewerHaze = remember { dev.chrisbanes.haze.HazeState() }
    val glassSpec = LocalGlass.current
    val reduceMotion = glassSpec.reduceMotion
    val dismissProgress = remember(uri) { mutableFloatStateOf(0f) }
    val predictiveBackProgress = com.agallary.ui.components.LocalPredictiveBackProgress.current
    val rawChromeGlassNeeded = isActivePage && glassSpec.isGlass && glassSpec.blurActive &&
        (chromeVisible || showMoreMenu)
    var keepViewerHaze by remember(uri) { mutableStateOf(rawChromeGlassNeeded) }
    LaunchedEffect(rawChromeGlassNeeded) {
        if (rawChromeGlassNeeded) {
            keepViewerHaze = true
        } else {
            delay(420L)
            keepViewerHaze = false
        }
    }
    val panoSurfaceActive = in360Mode && outcome?.bitmap != null && !motionPlaying && animatedDrawable == null
    val viewerHazeActive = isActivePage && (rawChromeGlassNeeded || keepViewerHaze) && !panoSurfaceActive
    val activeViewerHaze = if (viewerHazeActive) viewerHaze else null
    androidx.compose.runtime.CompositionLocalProvider(
        com.agallary.ui.theme.LocalGlassScrolling provides transforming,
        com.agallary.ui.theme.LocalGlassHeavySource provides (tiledDecoder != null)
    ) {
    com.agallary.ui.theme.GlassOverlayContainer(
        haze = activeViewerHaze,
        modifier = Modifier
            .fillMaxSize()
            .then(
                if (onDismissProgress == null) {
                    Modifier.background(scheme.background)
                } else {
                    Modifier
                }
            ),
        solidMenuColor = scheme.surface
    ) {
        Box(Modifier.fillMaxSize().glassSource(viewerHaze, enabled = viewerHazeActive)) {
        val hasVisualContent = imageBitmap != null || animatedDrawable != null || (loading && previewBitmap != null)
        when {
            panoSurfaceActive -> {
                val panoBmp = outcome?.bitmap
                if (panoBmp != null && !panoBmp.isRecycled) {
                    Panorama360View(
                        bitmap = panoBmp,
                        panoramaInfo = panoramaInfo,
                        gyroEnabled = panoGyroEnabled,
                        onSingleTap = { if (tapEnabled) setChromeVisible(!chromeVisible) },
                        modifier = Modifier.fillMaxSize()
                    )
                }
            }

            hasVisualContent -> {
                val needsTransformUpdates = motionPlaying || (isScreenScaled && !fullResUpgradeStarted)
                ZoomableImage(
                    image = imageBitmap,
                    previewImage = previewBitmap,
                    contentKey = uri,
                    drawable = animatedDrawable,
                    rotation = rotation,
                    onTransform = if (needsTransformUpdates) {
                        { sc, off ->
                            zoomScale = sc
                            zoomOffset = off
                        }
                    } else null,
                    onSwipeLeft = onSwipeLeft,
                    onSwipeRight = onSwipeRight,
                    canSwipeLeft = canSwipeLeft,
                    canSwipeRight = canSwipeRight,
                    modifier = Modifier.fillMaxSize(),
                    onSingleTap = { if (tapEnabled) setChromeVisible(!chromeVisible) },
                    onAnimFrame = { animFrameCounter.incrementAndGet() },
                    transforming = transforming,
                    pagerManaged = pagerManaged,
                    isActivePage = isActivePage,
                    tiledDecoder = tiledDecoder,
                    onSwipeDownDismiss = if (motionPlaying) null else onBack,
                    onDismissProgress = { p ->
                        dismissProgress.floatValue = p
                        onDismissProgress?.invoke(p)
                    }
                )
            }

            loading -> {
                // 2.3.0：彻底去除大图打开时的加载中转圈/遮罩文案；缩略图就绪后即在 ZoomableImage 中由模糊平滑变清晰
                Box(Modifier.fillMaxSize())
            }

            else -> {
                ErrorState(
                    message = outcome?.error ?: stringResource(R.string.media_decode_failed),
                    onRetry = {
                        vm.decodeCache.evictByUri(uri)
                        reloadToken++
                    },
                    onBack = onBack
                )
            }
        }

        // 实况照片原地播放：直接把视频盖在图片位置上，不带播放器控件。
        // 点画面任意处 = 结束播放，回到静态图并让「实况」按钮重新出现。
        if (!motionPlaying) {
            androidx.compose.runtime.LaunchedEffect(motionPlaying) { motionStarting = false }
        }

        if (motionPlaying && motionVideoUri != null) {
            val motionRevealAlpha by animateFloatAsState(
                targetValue = if (motionStarting) 0f else 1f,
                animationSpec = Motion.standard(if (reduceMotion) Motion.REDUCE else Motion.MICRO),
                label = "motionPhotoReveal"
            )
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .pointerInput(Unit) {
                        detectTapGestures {
                            motionPlaying = false
                            motionClickBlockedUntil = System.currentTimeMillis() + 250
                            setChromeVisible(true)
                        }
                    }
            ) {
                if (motionStarting) {
                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        SlowSpinner(size = 30.dp, strokeWidth = 2.dp)
                    }
                }
                MotionPhotoPlayer(
                    uri = motionVideoUri!!,
                    onReady = { motionStarting = false },
                    loop = settings.motionPhotoLoop,
                    statsSink = { fps, vb, ab ->
                        motionFps = fps
                        motionVideoBitrate = vb
                        motionAudioBitrate = ab
                    },
                    onFinished = {
                        motionPlaying = false
                        motionClickBlockedUntil = System.currentTimeMillis() + 250
                        setChromeVisible(true)
                    },
                    rotation = normalizedRotation,
                    zoomScale = zoomScale,
                    zoomOffsetX = zoomOffset.x,
                    zoomOffsetY = zoomOffset.y,
                    fallbackVideoKbps = (motionVideoInfo?.video?.bitrate ?: 0) / 1000,
                    fallbackAudioKbps = (motionVideoInfo?.audioTracks?.firstOrNull()?.bitrate ?: 0) / 1000,
                    segment = if (motionUsingSlice) motionSegment else null,
                    // 主图宽高比（旋转 90/270 时交换），视频要贴着这块区域显示
                    photoAspect = run {
                        val w = outcome?.sourceWidth ?: 0
                        val h = outcome?.sourceHeight ?: 0
                        if (w <= 0 || h <= 0) 0f
                        else if (normalizedRotation % 180 != 0) h.toFloat() / w else w.toFloat() / h
                    },
                    modifier = Modifier
                        .fillMaxSize()
                        .graphicsLayer { alpha = motionRevealAlpha }
                )
            }
        }

        }

        val density = LocalDensity.current
        val layoutDir = LocalLayoutDirection.current
        val cutoutInsets = WindowInsets.displayCutout
        val sysBarInsets = WindowInsets.systemBars
        val safeTopInset = with(density) {
            maxOf(cutoutInsets.getTop(density), if (hideBarsForChrome) 0 else sysBarInsets.getTop(density)).toDp()
        }
        val safeBottomInset = with(density) {
            maxOf(cutoutInsets.getBottom(density), if (hideBarsForChrome) 0 else sysBarInsets.getBottom(density)).toDp()
        }
        val safeStartInset = with(density) {
            maxOf(cutoutInsets.getLeft(density, layoutDir), sysBarInsets.getLeft(density, layoutDir)).toDp()
        }
        val safeEndInset = with(density) {
            maxOf(cutoutInsets.getRight(density, layoutDir), sysBarInsets.getRight(density, layoutDir)).toDp()
        }

        // 需求 #9：点击左上角「动图」徽标切换实时帧率/码率叠加层（逻辑与视频一致，白字 + 黑阴影，无底色）
        if (showLiveInfo && (motionPlaying || animatedDrawable != null || motionSegment != null)) {
            Column(
                Modifier
                    .align(Alignment.TopStart)
                    .padding(
                        start = safeStartInset + formFactor.viewerTopEdgePadding,
                        top = safeTopInset + (if (chromeVisible) formFactor.viewerStatsTopOffset else 14.dp)
                    )
            ) {
                if (motionPlaying) {
                    StatLine("帧率", if (motionFps > 0.05f) "%.1f fps".format(motionFps) else "—")
                    StatLine("视频码率", formatBitrate(motionVideoBitrate))
                    StatLine("音频码率", formatBitrate(motionAudioBitrate))
                } else if (animatedDrawable != null) {
                    StatLine("帧率", if (animRunning && animFps > 0.05f) "%.1f fps".format(animFps) else "—")
                    StatLine("码率", formatBitrate(animBitrateBps))
                } else {
                    val vFps = motionVideoInfo?.video?.frameRate ?: 0f
                    val vBps = motionVideoInfo?.video?.bitrate ?: 0
                    val aBps = motionVideoInfo?.audioTracks?.firstOrNull()?.bitrate ?: 0
                    StatLine("帧率", if (vFps > 0.05f) "%.1f fps".format(vFps) else "—")
                    StatLine("视频码率", formatBitrate(vBps))
                    if (aBps > 0) StatLine("音频码率", formatBitrate(aBps))
                }
            }
        }

        val isAnimatedPhoto = motionSegment != null || animatedDrawable != null || outcome?.animated == true
        fun toggleMotionStats() {
            showLiveInfo = !showLiveInfo
            AppLog.i("[Viewer] 动图实时信息开关：showLiveInfo=$showLiveInfo")
            val seg = motionSegment
            if (showLiveInfo && seg != null && motionVideoInfo == null) {
                val data = motionBytes
                scope.launch {
                    val vUri = withContext(Dispatchers.IO) {
                        runCatching {
                            if (data != null) com.agallary.av.media.MotionPhoto.extract(context, data, seg)
                            else com.agallary.av.media.MotionPhoto.extract(context, uri, seg)
                        }.getOrNull()
                    }
                    if (vUri != null) {
                        motionVideoInfo = withContext(Dispatchers.IO) {
                            runCatching { com.agallary.av.media.MediaProbe.probe(context, vUri, "MP4") }.getOrNull()
                        }
                    }
                }
            }
        }

        @Composable
        fun ViewerMoreMenuDropdown() {
            com.agallary.ui.components.GlassDropdownMenu(
                expanded = showMoreMenu,
                onDismissRequest = { showMoreMenu = false }
            ) {
                if (!suppressHistory && !isTrash && onAddToLibrary != null) {
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.media_add_to_library)) },
                        onClick = {
                            showMoreMenu = false
                            onAddToLibrary()
                        }
                    )
                }
                if (!suppressHistory && !isTrash) {
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.media_save_as)) },
                        onClick = {
                            showMoreMenu = false
                            showSaveSheet = true
                        }
                    )
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.media_rename)) },
                        onClick = {
                            showMoreMenu = false
                            renameText = fileName.substringBeforeLast('.', fileName)
                            showRenameDialog = true
                        }
                    )
                }
                if (aiAvailable) {
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.ai_ocr_action)) },
                        onClick = {
                            showMoreMenu = false
                            startOcrRecognition()
                        }
                    )
                }
                if (!suppressHistory) {
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.action_open_with_other)) },
                        onClick = {
                            showMoreMenu = false
                            openWithOtherApp(context, uri, mediaItem?.mime)
                        }
                    )
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.media_copy_image)) },
                        onClick = {
                            showMoreMenu = false
                            scope.launch {
                                val ok = copyImageToClipboard(context, outcome?.bitmap, uri)
                                toast(
                                    context,
                                    context.getString(if (ok) R.string.media_copied_image else R.string.media_copy_failed)
                                )
                            }
                        }
                    )
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.media_copy_path)) },
                        onClick = {
                            showMoreMenu = false
                            copyToClipboard(context, uri.toString())
                            toast(context, context.getString(R.string.media_copied_path))
                        }
                    )
                }
                DropdownMenuItem(
                    text = { Text(stringResource(R.string.media_redecode)) },
                    onClick = {
                        showMoreMenu = false
                        vm.decodeCache.evictByUri(uri)
                        reloadToken++
                    }
                )
            }
        }

        // 顶部控件：
        // - 横屏：去掉全宽大顶栏模糊，拆为左上（返回+标题+状态徽标）与右上（旋转+更多）局部玻璃胶囊，避开刘海/挖孔安全区；
        // - 竖屏：保持原有双行光学毛玻璃顶栏。
        androidx.compose.animation.AnimatedVisibility(
            visible = chromeVisible,
            enter = Motion.chromeTopEnter(),
            exit = Motion.chromeTopExit(),
            modifier = Modifier
                .align(Alignment.TopCenter)
                .graphicsLayer {
                    val p = maxOf(dismissProgress.floatValue * 2.2f, predictiveBackProgress() * 1.4f)
                    alpha = (1f - p).coerceIn(0f, 1f)
                },
            label = "viewerTop"
        ) {
            if (formFactor.useViewerFloatingTopPills) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(
                            top = safeTopInset + formFactor.viewerTopOffset,
                            start = safeStartInset + formFactor.viewerTopEdgePadding,
                            end = safeEndInset + formFactor.viewerTopEdgePadding
                        ),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Row(
                        modifier = Modifier.weight(1f, fill = false),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(if (formFactor.isTablet) 10.dp else 8.dp)
                    ) {
                        Row(
                            modifier = Modifier
                                .weight(1f, fill = false)
                                .height(formFactor.viewerTopPillHeight)
                                .glassSurface(
                                    state = activeViewerHaze,
                                    shape = CircleShape,
                                    solidColor = scheme.surface.copy(alpha = 0.94f),
                                    edge = GlassEdge.Outline
                                )
                                .padding(
                                    start = if (formFactor.isTablet) 4.dp else 2.dp,
                                    end = if (formFactor.isTablet) 18.dp else 12.dp
                                ),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            IconButton(onClick = onBack, modifier = Modifier.size(formFactor.viewerTopButtonSize)) {
                                Icon(
                                    AppIcons.ArrowBack,
                                    contentDescription = stringResource(R.string.media_back),
                                    tint = scheme.onSurface,
                                    modifier = Modifier.size(formFactor.viewerTopIconSize)
                                )
                            }
                            Text(
                                text = fileName.ifBlank { stringResource(R.string.media_photo) },
                                color = scheme.onSurface,
                                style = MaterialTheme.typography.titleMedium.copy(fontSize = formFactor.viewerTopTitleFontSize),
                                maxLines = 1,
                                softWrap = false,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.widthIn(max = formFactor.viewerTopTitleMaxWidth)
                            )
                        }
                        if (isHdrContent) {
                            Badge(
                                text = if (hdrAllowed) "HDR" else stringResource(R.string.media_badge_hdr_off),
                                large = formFactor.isTablet
                            )
                        }
                        if (panoramaInfo?.canEnter360 == true && outcome?.bitmap != null && animatedDrawable == null) {
                            Badge(
                                text = stringResource(R.string.media_badge_360),
                                active = in360Mode,
                                large = formFactor.isTablet,
                                onClick = {
                                    panoUserToggled = true
                                    in360Mode = !in360Mode
                                    if (!in360Mode) panoGyroEnabled = false
                                    AppLog.i("[Pano360] toggle mode in360Mode=$in360Mode")
                                }
                            )
                            if (in360Mode && hasGyroSensor) {
                                Badge(
                                    text = stringResource(R.string.media_badge_gyro),
                                    active = panoGyroEnabled,
                                    large = formFactor.isTablet,
                                    onClick = {
                                        panoGyroEnabled = !panoGyroEnabled
                                        AppLog.i("[Pano360] toggle gyro=$panoGyroEnabled")
                                    }
                                )
                            }
                        }
                        if (isAnimatedPhoto) {
                            Badge(
                                text = stringResource(R.string.media_badge_motion),
                                active = showLiveInfo,
                                large = formFactor.isTablet,
                                onClick = { toggleMotionStats() }
                            )
                        }
                    }

                    Spacer(Modifier.width(if (formFactor.isTablet) 14.dp else 10.dp))

                    Row(
                        modifier = Modifier
                            .height(formFactor.viewerTopPillHeight)
                            .glassSurface(
                                state = activeViewerHaze,
                                shape = CircleShape,
                                solidColor = scheme.surface.copy(alpha = 0.94f),
                                edge = GlassEdge.Outline
                            )
                            .padding(horizontal = if (formFactor.isTablet) 4.dp else 2.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        IconButton(
                            onClick = {
                                rotation += 90
                                val norm = ((rotation % 360) + 360) % 360
                                AppLog.i("[Viewer] rotate angle=$rotation normalized=$norm")
                            },
                            modifier = Modifier.size(formFactor.viewerTopButtonSize)
                        ) {
                            Icon(
                                AppIcons.Rotate90DegreesCcw,
                                contentDescription = stringResource(R.string.media_rotate_90),
                                tint = if (normalizedRotation == 0) scheme.onSurface else scheme.primary,
                                modifier = Modifier.size(formFactor.viewerTopIconSize)
                            )
                        }
                        Box {
                            IconButton(
                                onClick = { showMoreMenu = true },
                                modifier = Modifier.size(formFactor.viewerTopButtonSize)
                            ) {
                                Icon(
                                    Icons.Default.MoreVert,
                                    contentDescription = stringResource(R.string.media_more),
                                    tint = scheme.onSurface,
                                    modifier = Modifier.size(formFactor.viewerTopIconSize)
                                )
                            }
                            ViewerMoreMenuDropdown()
                        }
                    }
                }
            } else {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .glassSurface(activeViewerHaze, solidColor = scheme.surface, edge = GlassEdge.Bottom)
                        .statusBarsPadding()
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(start = 2.dp, end = 12.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        IconButton(onClick = onBack) {
                            Icon(AppIcons.ArrowBack, contentDescription = stringResource(R.string.media_back), tint = scheme.onSurface)
                        }
                        Text(
                            text = fileName.ifBlank { stringResource(R.string.media_photo) },
                            color = scheme.onSurface,
                            style = MaterialTheme.typography.titleMedium.copy(fontSize = formFactor.viewerTopTitleFontSize),
                            maxLines = 1,
                            softWrap = false,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f)
                        )
                    }

                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(start = 12.dp, end = 4.dp, bottom = 4.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Row(
                            modifier = Modifier.weight(1f),
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            if (isHdrContent) {
                                Badge(text = if (hdrAllowed) "HDR" else stringResource(R.string.media_badge_hdr_off))
                            }
                            if (panoramaInfo?.canEnter360 == true && outcome?.bitmap != null && animatedDrawable == null) {
                                Badge(
                                    text = stringResource(R.string.media_badge_360),
                                    active = in360Mode,
                                    onClick = {
                                        panoUserToggled = true
                                        in360Mode = !in360Mode
                                        if (!in360Mode) panoGyroEnabled = false
                                        AppLog.i("[Pano360] toggle mode in360Mode=$in360Mode")
                                    }
                                )
                                if (in360Mode && hasGyroSensor) {
                                    Badge(
                                        text = stringResource(R.string.media_badge_gyro),
                                        active = panoGyroEnabled,
                                        onClick = {
                                            panoGyroEnabled = !panoGyroEnabled
                                            AppLog.i("[Pano360] toggle gyro=$panoGyroEnabled")
                                        }
                                    )
                                }
                            }
                            if (isAnimatedPhoto) {
                                Badge(
                                    text = stringResource(R.string.media_badge_motion),
                                    active = showLiveInfo,
                                    onClick = { toggleMotionStats() }
                                )
                            }
                        }
                        IconButton(onClick = {
                            rotation += 90
                            val norm = ((rotation % 360) + 360) % 360
                            AppLog.i("[Viewer] rotate angle=$rotation normalized=$norm")
                        }) {
                            Icon(
                                AppIcons.Rotate90DegreesCcw,
                                contentDescription = stringResource(R.string.media_rotate_90),
                                tint = if (normalizedRotation == 0) scheme.onSurface else scheme.primary
                            )
                        }
                        Box {
                            IconButton(onClick = { showMoreMenu = true }) {
                                Icon(Icons.Default.MoreVert, contentDescription = stringResource(R.string.media_more), tint = scheme.onSurface)
                            }
                            ViewerMoreMenuDropdown()
                        }
                    }
                }
            }
        }

        // 竖屏 Dock（2.4.2 #3）：严格对齐时间轴底部毛玻璃 Dock（66dp 高 / 光学毛玻璃 / 图标 + 下方短文字），
        // 且将「删除」从右上角移至 Dock 正中间：
        // - 普通静态照片（5 槽对称）：[分享, 编辑, 删除, 书签, 详情]
        // - 动图（5 槽对称）：[分享, 暂停/播放, 删除, 书签, 详情]
        // - 实况照片（6 槽紧凑，对齐 GlassActionBar）：[分享, 编辑, 删除, 实况, 书签, 详情]
        // - 回收站（3 槽对称）：[恢复, 删除, 详情]
        val showDockEdit = isEditableStaticImage(
            hasEditCallback = onEdit != null,
            hasMediaItem = mediaItem != null,
            isHidden = isHidden,
            isTrash = isTrash,
            motionPlaying = motionPlaying,
            isAnimated = animatedDrawable != null || outcome?.animated == true,
            format = decodedFormat
        )
        val dockSlots = ViewerDockLayout.resolveSlots(
            showShare = showShare,
            showEdit = showDockEdit,
            showDelete = !suppressHistory,
            showRestore = showRestore,
            showBookmark = showBookmark,
            hasMotion = motionSegment != null,
            hasAnimated = animatedDrawable != null
        )
        val compactDock = dockSlots.size >= 6
        val showDockChrome = chromeVisible && !motionPlaying && (imageBitmap != null || animatedDrawable != null || (loading && previewBitmap != null))

        // 紧凑手机横屏右侧极简竖向操作胶囊（仅 COMPACT_LANDSCAPE_PHONE 启用；平板横屏有充足高度，显示带文字底部悬浮 Dock）
        androidx.compose.animation.AnimatedVisibility(
            visible = formFactor.useViewerRightRail && showDockChrome,
            enter = if (reduceMotion) fadeIn(Motion.standard(Motion.REDUCE))
            else fadeIn(Motion.smooth(Motion.MEDIUM)) +
                slideInHorizontally(Motion.smooth(Motion.LONG - 40)) { it / 2 } +
                scaleIn(Motion.smooth(Motion.LONG - 40), initialScale = 0.92f, transformOrigin = TransformOrigin(1f, 0.5f)),
            exit = if (reduceMotion) fadeOut(Motion.exit(Motion.REDUCE))
            else fadeOut(Motion.exit(Motion.SHORT)) +
                slideOutHorizontally(Motion.exit(Motion.SHORT)) { it / 2 } +
                scaleOut(Motion.exit(Motion.SHORT), targetScale = 0.94f, transformOrigin = TransformOrigin(1f, 0.5f)),
            modifier = Modifier
                .align(Alignment.CenterEnd)
                .padding(
                    end = safeEndInset + 12.dp,
                    top = safeTopInset + 56.dp,
                    bottom = safeBottomInset + 12.dp
                )
                .graphicsLayer {
                    val p = maxOf(dismissProgress.floatValue * 2.2f, predictiveBackProgress() * 1.4f)
                    alpha = (1f - p).coerceIn(0f, 1f)
                },
            label = "viewerLandscapeRail"
        ) {
            Box(
                Modifier
                    .width(formFactor.viewerRailWidth)
                    .glassSurface(
                        state = activeViewerHaze,
                        shape = CircleShape,
                        solidColor = scheme.surfaceVariant.copy(alpha = 0.94f),
                        edge = GlassEdge.Outline
                    )
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .verticalScroll(rememberScrollState())
                        .padding(vertical = 6.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(2.dp)
                ) {
                    for (slot in dockSlots) {
                        when (slot) {
                            ViewerDockSlot.SHARE -> RailIcon(
                                icon = Icons.Default.Share,
                                contentDesc = stringResource(R.string.media_share),
                                reduceMotion = reduceMotion
                            ) {
                                ShareUtilCompat.share(context, uri, fileName.ifBlank { context.getString(R.string.media_photo) })
                            }
                            ViewerDockSlot.EDIT -> RailIcon(
                                icon = Icons.Default.Edit,
                                contentDesc = stringResource(R.string.action_edit),
                                reduceMotion = reduceMotion
                            ) {
                                mediaItem?.let { onEdit?.invoke(it) }
                            }
                            ViewerDockSlot.DELETE -> RailIcon(
                                icon = Icons.Default.Delete,
                                contentDesc = stringResource(R.string.media_delete),
                                tint = scheme.error,
                                reduceMotion = reduceMotion
                            ) {
                                showDeleteDialog = true
                            }
                            ViewerDockSlot.RESTORE -> RailIcon(
                                icon = if (isTrash) AppIcons.RestoreFromTrash else AppIcons.Restore,
                                contentDesc = stringResource(R.string.media_restore),
                                tint = scheme.primary,
                                reduceMotion = reduceMotion
                            ) { onRestoreItem?.invoke() }
                            ViewerDockSlot.BOOKMARK -> RailIcon(
                                icon = if (bookmarked) AppIcons.Bookmark else AppIcons.BookmarkBorder,
                                contentDesc = stringResource(if (bookmarked) R.string.media_bookmark_remove else R.string.media_bookmark_add),
                                tint = if (bookmarked) Color(0xFFFFC857) else scheme.onSurface,
                                reduceMotion = reduceMotion
                            ) { toggleBookmarkNow() }
                            ViewerDockSlot.INFO -> RailIcon(
                                icon = Icons.Default.Info,
                                contentDesc = stringResource(R.string.media_more_info),
                                reduceMotion = reduceMotion
                            ) { openMetaSheet() }
                            ViewerDockSlot.PLAY_MOTION -> RailIcon(
                                icon = Icons.Default.PlayArrow,
                                contentDesc = stringResource(R.string.media_play_motion),
                                reduceMotion = reduceMotion
                            ) { startMotionPlayback() }
                            ViewerDockSlot.TOGGLE_ANIM -> RailIcon(
                                icon = if (animRunning) AppIcons.Pause else Icons.Default.PlayArrow,
                                contentDesc = stringResource(if (animRunning) R.string.media_pause_anim else R.string.media_play_anim),
                                reduceMotion = reduceMotion
                            ) { toggleAnim() }
                        }
                    }
                }
            }
        }

        val dockIconSize = formFactor.viewerDockIconSize(compactDock)
        val dockLabelFontSize = formFactor.viewerDockLabelFontSize(compactDock)
        val dockEdgePad = if (compactDock && !formFactor.isTablet) 10.dp else formFactor.viewerTopEdgePadding.coerceAtLeast(18.dp)
        androidx.compose.animation.AnimatedVisibility(
            visible = !formFactor.useViewerRightRail && showDockChrome,
            enter = Motion.chromeBottomEnter(),
            exit = Motion.chromeBottomExit(),
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .padding(
                    start = safeStartInset + dockEdgePad,
                    end = safeEndInset + dockEdgePad,
                    bottom = safeBottomInset + formFactor.viewerDockBottomPadding
                )
                .graphicsLayer {
                    val p = maxOf(dismissProgress.floatValue * 2.2f, predictiveBackProgress() * 1.4f)
                    alpha = (1f - p).coerceIn(0f, 1f)
                },
            label = "viewerDock"
        ) {
            Box(
                modifier = Modifier.fillMaxWidth(),
                contentAlignment = Alignment.Center
            ) {
                Box(
                    Modifier
                        .widthIn(max = formFactor.viewerDockMaxWidth(compactDock))
                        .fillMaxWidth()
                        .height(formFactor.viewerDockHeight)
                        .glassSurface(
                            state = activeViewerHaze,
                            shape = GalleryTokens.DockShape,
                            solidColor = scheme.surfaceVariant.copy(alpha = 0.96f),
                            edge = GlassEdge.Outline
                        )
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(horizontal = if (formFactor.isTablet) 14.dp else if (compactDock) 4.dp else 8.dp),
                        horizontalArrangement = Arrangement.SpaceEvenly,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        for (slot in dockSlots) {
                            when (slot) {
                                ViewerDockSlot.SHARE -> DockIcon(
                                    icon = Icons.Default.Share,
                                    label = stringResource(R.string.media_share),
                                    iconSize = dockIconSize,
                                    labelFontSize = dockLabelFontSize,
                                    modifier = Modifier.weight(1f).fillMaxHeight()
                                ) {
                                    ShareUtilCompat.share(context, uri, fileName.ifBlank { context.getString(R.string.media_photo) })
                                }
                                ViewerDockSlot.EDIT -> DockIcon(
                                    icon = Icons.Default.Edit,
                                    label = stringResource(R.string.action_edit),
                                    iconSize = dockIconSize,
                                    labelFontSize = dockLabelFontSize,
                                    modifier = Modifier.weight(1f).fillMaxHeight()
                                ) {
                                    mediaItem?.let { onEdit?.invoke(it) }
                                }
                                ViewerDockSlot.DELETE -> DockIcon(
                                    icon = Icons.Default.Delete,
                                    label = stringResource(R.string.media_delete),
                                    destructive = true,
                                    iconSize = dockIconSize,
                                    labelFontSize = dockLabelFontSize,
                                    modifier = Modifier.weight(1f).fillMaxHeight()
                                ) {
                                    showDeleteDialog = true
                                }
                                ViewerDockSlot.RESTORE -> DockIcon(
                                    icon = if (isTrash) AppIcons.RestoreFromTrash else AppIcons.Restore,
                                    label = stringResource(R.string.media_restore),
                                    tint = scheme.primary,
                                    labelTint = scheme.primary,
                                    iconSize = dockIconSize,
                                    labelFontSize = dockLabelFontSize,
                                    modifier = Modifier.weight(1f).fillMaxHeight()
                                ) { onRestoreItem?.invoke() }
                                ViewerDockSlot.BOOKMARK -> DockIcon(
                                    icon = if (bookmarked) AppIcons.Bookmark else AppIcons.BookmarkBorder,
                                    label = stringResource(R.string.action_bookmark),
                                    contentDesc = stringResource(if (bookmarked) R.string.media_bookmark_remove else R.string.media_bookmark_add),
                                    tint = if (bookmarked) Color(0xFFFFC857) else scheme.onSurface,
                                    labelTint = if (bookmarked) Color(0xFFFFC857) else scheme.onSurfaceVariant,
                                    iconSize = dockIconSize,
                                    labelFontSize = dockLabelFontSize,
                                    modifier = Modifier.weight(1f).fillMaxHeight()
                                ) { toggleBookmarkNow() }
                                ViewerDockSlot.INFO -> DockIcon(
                                    icon = Icons.Default.Info,
                                    label = stringResource(R.string.viewer_dock_info),
                                    contentDesc = stringResource(R.string.media_more_info),
                                    iconSize = dockIconSize,
                                    labelFontSize = dockLabelFontSize,
                                    modifier = Modifier.weight(1f).fillMaxHeight()
                                ) { openMetaSheet() }
                                ViewerDockSlot.PLAY_MOTION -> DockIcon(
                                    icon = Icons.Default.PlayArrow,
                                    label = stringResource(R.string.media_badge_motion),
                                    contentDesc = stringResource(R.string.media_play_motion),
                                    iconSize = dockIconSize,
                                    labelFontSize = dockLabelFontSize,
                                    modifier = Modifier.weight(1f).fillMaxHeight()
                                ) { startMotionPlayback() }
                                ViewerDockSlot.TOGGLE_ANIM -> DockIcon(
                                    icon = if (animRunning) AppIcons.Pause else Icons.Default.PlayArrow,
                                    label = stringResource(if (animRunning) R.string.media_action_pause else R.string.viewer_dock_play),
                                    contentDesc = stringResource(if (animRunning) R.string.media_pause_anim else R.string.media_play_anim),
                                    iconSize = dockIconSize,
                                    labelFontSize = dockLabelFontSize,
                                    modifier = Modifier.weight(1f).fillMaxHeight()
                                ) { toggleAnim() }
                            }
                        }
                    }
                }
            }
        }
    }

    }

    if (showMetaSheet) {
        val currentMeta = meta
        if (currentMeta != null) {
            MetadataSheet(
                meta = currentMeta,
                fileName = fileName,
                onDismiss = { showMetaSheet = false },
                liveVideo = motionVideoInfo,
                motionSegment = motionSegment,
                panoramaInfo = panoramaInfo,
                aiTags = if (aiAvailable) aiMediaTags else emptyList(),
                onUpdateAiTags = if (aiAvailable) { pickedTags ->
                    scope.launch {
                        withContext(Dispatchers.IO) {
                            runCatching {
                                com.agallary.ai.AiEngine.setManualTags(
                                    context = context,
                                    uri = bookmarkUriStr,
                                    tags = pickedTags,
                                    mediaKey = mediaItem?.key.orEmpty(),
                                    dateModified = mediaItem?.dateModified ?: 0L
                                )
                            }
                        }
                        aiMediaTags = withContext(Dispatchers.IO) {
                            runCatching { com.agallary.ai.AiEngine.getTagsForMedia(context, bookmarkUriStr) }
                                .getOrDefault(emptyList())
                        }
                        onAiTagsUpdated?.invoke(bookmarkUri, pickedTags)
                        toast(context, context.getString(R.string.ai_tags_saved))
                    }
                } else null
            )
        } else {
            showMetaSheet = false
            toast(context, "元数据还没解析完")
        }
    }

    if (aiAvailable && showOcrSheet) {
        ViewerOcrSheet(
            running = ocrRunning,
            result = ocrResult,
            onDismiss = { showOcrSheet = false },
            onCopyAll = { text ->
                copyToClipboard(context, text)
                toast(context, context.getString(R.string.ai_ocr_copied))
            }
        )
    }

    if (showSaveSheet) {
        com.agallary.ui.components.GlassBottomSheet(onDismissRequest = { showSaveSheet = false }) {
            Column(Modifier.padding(20.dp)) {
                Text("另存为", style = MaterialTheme.typography.titleLarge)
                Spacer(Modifier.height(6.dp))
                Text(
                    "选一种格式，然后选择保存位置。原文件不会被修改。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(Modifier.height(14.dp))
                SaveFormat.entries.forEach { format ->
                    OutlinedButton(
                        onClick = {
                            showSaveSheet = false
                            pendingSaveFormat = format
                            val base = fileName.substringBeforeLast('.', fileName)
                            val intent = Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
                                addCategory(Intent.CATEGORY_OPENABLE)
                                type = format.mime
                                putExtra(Intent.EXTRA_TITLE, "$base.${format.ext}")
                            }
                            runCatching { saveLauncher.launch(intent) }
                                .onFailure { toast(context, "无法打开保存对话框") }
                        },
                        shape = GalleryTokens.ControlShape,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 4.dp)
                    ) {
                        Text("保存为 ${format.label}")
                    }
                }
                Spacer(Modifier.height(20.dp))
            }
        }
    }

    if (showDeleteDialog) {
        com.agallary.ui.components.GlassAlertDialog(
            onDismissRequest = { showDeleteDialog = false },
            title = { Text(if (permanentDelete) "永久删除这张图片？" else "删除这张图片？") },
            text = {
                Text(
                    when {
                        permanentDelete -> "系统会弹出确认框。永久删除后将无法恢复。"
                        isMemberOfTrash(isMediaStore) -> "系统会弹出确认框。删除后可在「最近删除」中找回（30 天内）。"
                        isMediaStore -> "Android 10 上没有系统回收站，删除后无法找回。"
                        else -> "文件会从设备上删除，不进回收站，无法恢复。"
                    }
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    showDeleteDialog = false
                    deleteNow()
                }) { Text(if (permanentDelete) "永久删除" else "删除") }
            },
            dismissButton = {
                TextButton(onClick = { showDeleteDialog = false }) { Text("取消") }
            }
        )
    }

    if (showRenameDialog) {
        com.agallary.ui.components.GlassAlertDialog(
            onDismissRequest = { showRenameDialog = false },
            title = { Text("重命名") },
            text = {
                Column {
                    OutlinedTextField(
                        value = renameText,
                        onValueChange = { renameText = it },
                        singleLine = true,
                        label = { Text("新文件名") }
                    )
                    Spacer(Modifier.height(6.dp))
                    Text(
                        "扩展名保持不变：${fileName.substringAfterLast('.', "")}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    showRenameDialog = false
                    val ext = fileName.substringAfterLast('.', "")
                    val newName = if (ext.isNotBlank()) "$renameText.$ext" else renameText
                    renameNow(newName)
                }) { Text("确定") }
            },
            dismissButton = {
                TextButton(onClick = { showRenameDialog = false }) { Text("取消") }
            }
        )
    }
}

/** 解码任务的结果包 */
private data class Stage(
    val file: FilePayload?,
    val info: AvifProbe.ContainerInfo?,
    val outcome: DecodeOutcome,
    val format: ImageFormat,
    val motion: com.agallary.av.media.MotionPhoto.Segment? = null,
    /** 没读文件（超大文件只取预览）时的显示名 */
    val name: String? = null
)

/** API 30+ 的相册条目：删除进系统回收站 */
private fun isMemberOfTrash(isMediaStore: Boolean) = isMediaStore && android.os.Build.VERSION.SDK_INT >= 30

/**
 * 相册条目的删除：API 30+ 默认返回 createTrashRequest（进回收站），
 * permanent=true 时返回 createDeleteRequest（从「最近删除」永久删除）；
 * API 29 直接删（旧存储模式下有 WRITE_EXTERNAL_STORAGE 即可），被拒时返回系统给的授权动作。
 * 返回 null = 已经删掉了。
 */
private fun mediaStoreDeleteSender(
    context: Context,
    uri: Uri,
    permanent: Boolean = false
): Result<android.content.IntentSender?> = runCatching {
    if (android.os.Build.VERSION.SDK_INT >= 30) {
        val list = listOf(imageCollectionUri(uri))
        if (permanent) {
            android.provider.MediaStore.createDeleteRequest(context.contentResolver, list).intentSender
        } else {
            android.provider.MediaStore.createTrashRequest(context.contentResolver, list, true).intentSender
        }
    } else {
        try {
            if (context.contentResolver.delete(uri, null, null) > 0) null
            else throw IllegalStateException("系统未删除该文件")
        } catch (e: android.app.RecoverableSecurityException) {
            e.userAction.actionIntent.intentSender
        }
    }
}

/** 相册条目改名：只改 DISPLAY_NAME，MediaProvider 会同步改磁盘上的文件名 */
private fun renameMediaStore(context: Context, uri: Uri, newName: String): Result<Unit> = runCatching {
    val values = android.content.ContentValues().apply {
        put(android.provider.MediaStore.MediaColumns.DISPLAY_NAME, newName)
    }
    if (context.contentResolver.update(imageCollectionUri(uri), values, null, null) <= 0) throw SecurityException("系统未授权修改该文件")
}

/**
 * 相册条目用的是 files 集合的 Uri（content://media/<卷>/file/<id>）；createTrashRequest / createWriteRequest
 * 只接受 images/video/audio 集合的 Uri（否则 "All requested items must be Media items"）。查看器里都是图片。
 */
private fun imageCollectionUri(uri: Uri): Uri {
    val seg = uri.pathSegments
    if (seg.size >= 3 && seg[1] == "file") {
        val id = seg.last().toLongOrNull() ?: return uri
        return android.content.ContentUris.withAppendedId(android.provider.MediaStore.Images.Media.getContentUri(seg[0]), id)
    }
    return uri
}

private val RAW_EXTENSIONS = setOf(
    "dng", "cr2", "cr3", "nef", "nrw", "arw", "srf", "sr2",
    "raf", "orf", "rw2", "rwl", "pef", "srw", "x3f", "iiq", "3fr"
)

private fun isRawLikeFileName(name: String?): Boolean {
    if (name.isNullOrBlank()) return false
    val ext = name.substringAfterLast('.', "").lowercase()
    return ext in RAW_EXTENSIONS
}

private fun logMotionDetected(
    seg: com.agallary.av.media.MotionPhoto.Segment,
    format: ImageFormat?,
    name: String
) {
    AppLog.i(
        "[MotionPhoto] detect brand=${seg.brand.name} protocol=${seg.protocol.name} " +
            "format=${format?.label ?: "?"} offset=${seg.offset} length=${seg.length} " +
            "trimmed=${seg.trailingBytesTrimmed} ptsUs=${seg.presentationTimestampUs} name=$name"
    )
}

private fun logDecoded(
    bitmap: Bitmap,
    outcome: DecodeOutcome,
    info: AvifProbe.ContainerInfo?
) {
    val av1 = info?.av1
    AppLog.i(
        "查看解码成功：${bitmap.width}×${bitmap.height}，" +
            "配置=${bitmap.config}，" +
            "源位深=${av1?.bitDepth ?: "?"}bit/${av1?.chroma ?: "?"}/" +
            "档次=${av1?.profileName ?: "?"}/alpha辅助图=${av1?.hasAlpha ?: false}，" +
            "通道=${describeUsed(outcome)}，" +
            "回退=${outcome.fellBack}，耗时=${outcome.elapsedMs}ms" +
            (outcome.fallbackReason?.let { "，说明=$it" } ?: "")
    )
}

/**
 * 低帧率转圈指示器（约 3.6fps）——见旧版本注释：60fps 的动画会抢走解码 CPU。
 */
@Composable
private fun SlowSpinner(size: Dp = 40.dp, strokeWidth: Dp = 3.dp) {
    var angle by remember { mutableIntStateOf(0) }
    LaunchedEffect(Unit) {
        while (true) {
            delay(280)
            angle = (angle + 30) % 360
        }
    }
    val color = MaterialTheme.colorScheme.primary
    Canvas(Modifier.size(size)) {
        rotate(angle.toFloat()) {
            drawArc(
                color = color,
                startAngle = -90f,
                sweepAngle = 280f,
                useCenter = false,
                style = Stroke(width = strokeWidth.toPx(), cap = StrokeCap.Round)
            )
        }
    }
}

@Composable
private fun Badge(
    text: String,
    highlight: Boolean = false,
    active: Boolean = false,
    large: Boolean = false,
    onClick: (() -> Unit)? = null
) {
    val scheme = MaterialTheme.colorScheme
    val reduceMotion = LocalGlass.current.reduceMotion
    val interaction = remember { MutableInteractionSource() }
    val baseMod = when {
        highlight -> Modifier.background(Color(0xCCB3261E), GalleryTokens.PillShape)
        active -> Modifier
            .glassPill(GalleryTokens.PillShape)
            .background(scheme.primary.copy(alpha = 0.22f), GalleryTokens.PillShape)
        else -> Modifier.glassPill(GalleryTokens.PillShape)
    }
    val finalMod = if (onClick != null) {
        baseMod
            .pressScale(interaction, pressed = 0.92f, enabled = !reduceMotion)
            .clickable(interactionSource = interaction, indication = null, onClick = onClick)
    } else {
        baseMod
    }
    Box(modifier = finalMod) {
        Text(
            text = text,
            color = if (highlight) Color.White else scheme.primary,
            style = MaterialTheme.typography.labelSmall.copy(
                fontSize = if (large) 12.5.sp else 11.sp,
                fontWeight = FontWeight.SemiBold
            ),
            modifier = Modifier.padding(
                horizontal = if (large) 12.dp else 9.dp,
                vertical = if (large) 6.dp else 3.dp
            )
        )
    }
}

private tailrec fun Context.findViewerActivity(): Activity? = when (this) {
    is Activity -> this
    is android.content.ContextWrapper -> baseContext.findViewerActivity()
    else -> null
}

@Composable
private fun InfoLine(label: String, value: String) {
    Row(Modifier.fillMaxWidth().padding(vertical = 3.dp)) {
        Text(
            label,
            modifier = Modifier.width(64.dp),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Text(value, style = MaterialTheme.typography.bodySmall)
    }
}

@Composable
private fun BottomIcon(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    label: String,
    onClick: () -> Unit
) {
    IconButton(onClick = onClick) {
        Icon(
            imageVector = icon,
            contentDescription = label,
            tint = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.size(24.dp)
        )
    }
}

@Composable
private fun ErrorState(
    message: String,
    onRetry: () -> Unit,
    onBack: () -> Unit
) {
    val scheme = MaterialTheme.colorScheme
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(32.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Text(
            text = "这张图解码失败了",
            color = scheme.onBackground,
            style = MaterialTheme.typography.titleLarge,
            fontWeight = FontWeight.SemiBold
        )
        Spacer(Modifier.height(10.dp))
        Text(
            text = message,
            color = scheme.onBackground.copy(alpha = 0.7f),
            style = MaterialTheme.typography.bodySmall,
            modifier = Modifier.padding(horizontal = 8.dp)
        )
        Spacer(Modifier.height(22.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            OutlinedButton(onClick = onRetry) { Text("重试") }
            OutlinedButton(onClick = onBack) { Text("返回") }
        }
    }
}

/**
 * 徽标只回答一个问题：**这张图是硬件解的，还是软件解的**。
 */
/** bps → 便于阅读的字符串 */
private fun formatBitrate(bps: Int): String = when {
    bps <= 0 -> "—"
    bps >= 1_000_000 -> String.format("%.1fMbps", bps / 1_000_000f)
    else -> "${bps / 1000}kbps"
}

private fun describeUsed(outcome: DecodeOutcome): String =
    com.agallary.meta.MetaExtractor.resolveDecodeMethod(
        hasError = outcome.error != null,
        isAnimated = outcome.animated || outcome.drawable != null,
        used = outcome.used,
        format = null,
        sourceWidth = 0,
        sourceHeight = 0,
        hasTileDecoder = false
    )

private fun resolveDecodedBy(
    outcome: DecodeOutcome,
    format: ImageFormat?,
    tiled: com.agallary.decode.TileDecoder? = null
): String = com.agallary.meta.MetaExtractor.resolveDecodeMethod(
    hasError = outcome.error != null,
    isAnimated = outcome.animated || outcome.drawable != null,
    used = outcome.used,
    format = format,
    sourceWidth = outcome.sourceWidth,
    sourceHeight = outcome.sourceHeight,
    hasTileDecoder = tiled != null
)

private fun peekHeaderFormat(context: Context, uri: Uri): ImageFormat? = runCatching {
    val stream = if (uri.scheme == "file" && !uri.path.isNullOrBlank()) {
        java.io.File(uri.path!!).inputStream()
    } else {
        context.contentResolver.openInputStream(uri)
    } ?: return null
    stream.use { input ->
        val buf = ByteArray(4096)
        var off = 0
        while (off < buf.size) {
            val n = input.read(buf, off, buf.size - off)
            if (n <= 0) break
            off += n
        }
        if (off > 0) com.agallary.format.FormatSniffer.detect(buf.copyOf(off)) else null
    }
}.getOrNull()

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ViewerOcrSheet(
    running: Boolean,
    result: com.agallary.ai.OcrResult?,
    onDismiss: () -> Unit,
    onCopyAll: (String) -> Unit
) {
    val scheme = MaterialTheme.colorScheme
    com.agallary.ui.components.GlassBottomSheet(onDismissRequest = onDismiss) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(horizontal = 20.dp, vertical = 12.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = stringResource(R.string.ai_ocr_title),
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.SemiBold
                    )
                    if (!running && result != null && result.elapsedMs > 0L) {
                        val sub = buildString {
                            if (result.sourceFormat.isNotBlank()) {
                                append(result.sourceFormat)
                                append(" · ")
                            }
                            append("${result.elapsedMs} ms")
                        }
                        Text(
                            text = sub,
                            style = MaterialTheme.typography.labelSmall.tabular(),
                            color = scheme.onSurfaceVariant
                        )
                    }
                }
                TextButton(onClick = onDismiss) {
                    Text(stringResource(R.string.media_close))
                }
            }
            Spacer(Modifier.height(12.dp))
            when {
                running -> {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 28.dp),
                        horizontalArrangement = Arrangement.Center,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        androidx.compose.material3.CircularProgressIndicator(
                            modifier = Modifier.size(22.dp),
                            strokeWidth = 2.5.dp
                        )
                        Spacer(Modifier.width(12.dp))
                        Text(
                            text = stringResource(R.string.ai_ocr_recognizing),
                            style = MaterialTheme.typography.bodyMedium,
                            color = scheme.onSurface
                        )
                    }
                }
                result == null || !result.error.isNullOrBlank() -> {
                    Text(
                        text = buildString {
                            append(stringResource(R.string.ai_ocr_failed))
                            result?.error?.takeIf { it.isNotBlank() }?.let {
                                append("\n")
                                append(it)
                            }
                        },
                        style = MaterialTheme.typography.bodyMedium,
                        color = scheme.error,
                        modifier = Modifier.padding(vertical = 18.dp)
                    )
                }
                !result.hasText -> {
                    Text(
                        text = stringResource(R.string.ai_ocr_empty),
                        style = MaterialTheme.typography.bodyMedium,
                        color = scheme.onSurfaceVariant,
                        modifier = Modifier.padding(vertical = 22.dp)
                    )
                }
                else -> {
                    Text(
                        text = stringResource(R.string.ai_ocr_select_hint),
                        style = MaterialTheme.typography.labelSmall,
                        color = scheme.onSurfaceVariant
                    )
                    Spacer(Modifier.height(8.dp))
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(max = 360.dp)
                            .glassCard(GalleryTokens.CardShape)
                            .verticalScroll(rememberScrollState())
                            .padding(14.dp)
                    ) {
                        SelectionContainer {
                            Text(
                                text = result.fullText,
                                style = MaterialTheme.typography.bodyMedium,
                                color = scheme.onSurface
                            )
                        }
                    }
                    Spacer(Modifier.height(14.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.End
                    ) {
                        OutlinedButton(
                            onClick = { onCopyAll(result.fullText) },
                            shape = GalleryTokens.ControlShape
                        ) {
                            Text(stringResource(R.string.ai_ocr_copy_all))
                        }
                    }
                }
            }
            Spacer(Modifier.height(12.dp))
        }
    }
}

private fun toast(context: Context, message: String) {
    Toast.makeText(context, message, Toast.LENGTH_SHORT).show()
}

private fun copyToClipboard(context: Context, text: String) {
    val manager = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager ?: return
    manager.setPrimaryClip(ClipData.newPlainText("图片信息", text))
}

/**
 * 复制"图片本身"到剪贴板：把当前位图编码成 PNG 写进 cache，再用 FileProvider
 * 提供一个可读的 content:// 交给剪贴板。微信/QQ 这类应用能直接粘贴出图片。
 */
private suspend fun copyImageToClipboard(
    context: Context,
    bitmap: Bitmap?,
    fallbackUri: Uri
): Boolean = withContext(Dispatchers.IO) {
    runCatching {
        val manager = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
            ?: return@runCatching false
        val uriToCopy = if (bitmap != null) {
            val dir = java.io.File(context.cacheDir, "clip").apply { mkdirs() }
            val file = java.io.File(dir, "image_${System.currentTimeMillis()}.png")
            file.outputStream().use { out ->
                bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)
            }
            androidx.core.content.FileProvider.getUriForFile(
                context, "${context.packageName}.files", file
            )
        } else {
            fallbackUri
        }
        manager.setPrimaryClip(ClipData.newUri(context.contentResolver, "图片", uriToCopy))
        true
    }.getOrDefault(false)
}

/** 删除文件：content:// 走 DocumentsContract，file:// 直接删 */
private fun deleteDocument(context: Context, uri: Uri): Result<Unit> = runCatching {
    when (uri.scheme) {
        "content" -> {
            val resolver = context.contentResolver
            var deleted = runCatching { resolver.delete(uri, null, null) }.getOrDefault(0)
            if (deleted <= 0 && DocumentsContract.isDocumentUri(context, uri)) {
                deleted = if (DocumentsContract.deleteDocument(resolver, uri)) 1 else 0
            }
            if (deleted <= 0) throw IllegalStateException("系统未授权删除该文件")
        }
        "file" -> {
            val file = java.io.File(uri.path ?: throw IllegalStateException("路径无效"))
            if (!file.delete()) throw IllegalStateException("无法删除文件")
        }
        else -> throw IllegalStateException("不支持删除该来源")
    }
}

/** 重命名：content:// 走 DocumentsContract.renameDocument（需要 provider 支持），file:// 直接改名 */
private fun renameDocument(context: Context, uri: Uri, newName: String): Result<Unit> = runCatching {
    when (uri.scheme) {
        "content" -> {
            if (!DocumentsContract.isDocumentUri(context, uri)) {
                throw IllegalStateException("该来源不支持重命名")
            }
            DocumentsContract.renameDocument(context.contentResolver, uri, newName)
                ?: throw IllegalStateException("系统拒绝重命名")
        }
        "file" -> {
            val file = java.io.File(uri.path ?: throw IllegalStateException("路径无效"))
            val target = java.io.File(file.parentFile, newName)
            if (target.exists()) throw IllegalStateException("同名文件已存在")
            if (!file.renameTo(target)) throw IllegalStateException("无法重命名文件")
        }
        else -> throw IllegalStateException("不支持重命名该来源")
    }
}

private fun openWithOtherApp(context: Context, uri: Uri, fallbackMime: String? = null) {
    if (com.agallary.util.ShareUtil.isPrivateUri(context, uri)) {
        toast(context, "不能把应用私有文件交给其他应用")
        return
    }
    val targetUri = if (uri.scheme == "file" && !uri.path.isNullOrBlank()) {
        runCatching {
            androidx.core.content.FileProvider.getUriForFile(
                context,
                "${context.packageName}.files",
                java.io.File(uri.path!!)
            )
        }.getOrDefault(uri)
    } else {
        uri
    }
    val mime = context.contentResolver.getType(targetUri)
        ?: fallbackMime?.takeIf { it.isNotBlank() }
        ?: "image/*"
    val intent = Intent(Intent.ACTION_VIEW).apply {
        setDataAndType(targetUri, mime)
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }
    runCatching {
        context.startActivity(Intent.createChooser(intent, context.getString(R.string.action_open_with_other)))
    }.onFailure {
        toast(context, "没有其他应用能打开这个文件")
    }
}

/** 分享统一入口（带 MIME 兜底） */
private object ShareUtilCompat {
    fun share(context: Context, uri: Uri, title: String) {
        val mime = context.contentResolver.getType(uri) ?: "image/*"
        com.agallary.util.ShareUtil.share(context, uri, mime, title)
    }
}

/** 叠在画面上的统计行：白字 + 黑阴影，亮画面也看得清（与播放页一致） */
@Composable
private fun StatLine(label: String, value: String) {
    val shadow = androidx.compose.ui.graphics.Shadow(
        color = androidx.compose.ui.graphics.Color.Black,
        offset = androidx.compose.ui.geometry.Offset(1f, 1f),
        blurRadius = 3f
    )
    Row {
        Text(
            "$label ",
            color = androidx.compose.ui.graphics.Color.White.copy(alpha = 0.78f),
            style = MaterialTheme.typography.labelMedium.copy(shadow = shadow)
        )
        Text(
            value,
            color = androidx.compose.ui.graphics.Color.White,
            style = MaterialTheme.typography.labelMedium.tabular().copy(
                fontWeight = FontWeight.SemiBold,
                shadow = shadow
            )
        )
    }
}

/** 估算 GIF / 动态 WebP 动图的平均码率（bps），解析不到时返回 0 */
private fun estimateAnimatedBitrateBps(bytes: ByteArray): Int = runCatching {
    if (bytes.size < 16) return@runCatching 0
    var totalMs = 0L
    // GIF87a / GIF89a：扫描 Graphic Control Extension (0x21 0xF9 0x04) 取每帧 1/100 秒延时
    if (bytes[0] == 'G'.code.toByte() && bytes[1] == 'I'.code.toByte() && bytes[2] == 'F'.code.toByte()) {
        var i = 13
        while (i + 7 < bytes.size) {
            if (bytes[i] == 0x21.toByte() && bytes[i + 1] == 0xF9.toByte() && bytes[i + 2] == 0x04.toByte()) {
                val cs = (bytes[i + 4].toInt() and 0xFF) or ((bytes[i + 5].toInt() and 0xFF) shl 8)
                totalMs += (if (cs <= 1) 10 else cs) * 10L
                i += 8
            } else {
                i++
            }
        }
    } else if (bytes[0] == 'R'.code.toByte() && bytes[1] == 'I'.code.toByte() &&
        bytes[2] == 'F'.code.toByte() && bytes[3] == 'F'.code.toByte() &&
        bytes[8] == 'W'.code.toByte() && bytes[9] == 'E'.code.toByte() &&
        bytes[10] == 'B'.code.toByte() && bytes[11] == 'P'.code.toByte()
    ) {
        // 动态 WebP：遍历 RIFF chunk，累加所有 ANMF 帧时长（24-bit LE 毫秒）
        var pos = 12
        while (pos + 8 <= bytes.size) {
            val chunkSize = (bytes[pos + 4].toInt() and 0xFF) or
                ((bytes[pos + 5].toInt() and 0xFF) shl 8) or
                ((bytes[pos + 6].toInt() and 0xFF) shl 16) or
                ((bytes[pos + 7].toInt() and 0xFF) shl 24)
            if (chunkSize < 0) break
            if (bytes[pos] == 'A'.code.toByte() && bytes[pos + 1] == 'N'.code.toByte() &&
                bytes[pos + 2] == 'M'.code.toByte() && bytes[pos + 3] == 'F'.code.toByte() &&
                chunkSize >= 16 && pos + 8 + 15 <= bytes.size
            ) {
                val d = pos + 8 + 12
                val ms = (bytes[d].toInt() and 0xFF) or
                    ((bytes[d + 1].toInt() and 0xFF) shl 8) or
                    ((bytes[d + 2].toInt() and 0xFF) shl 16)
                totalMs += ms.coerceAtLeast(10)
            }
            val padded = chunkSize + (chunkSize and 1)
            pos += 8 + padded
        }
    } else if (bytes.size >= 16 && String(bytes, 4, 4, Charsets.US_ASCII) == "ftyp") {
        // AVIF / HEIC 序列：扫描 moov/trak/mdia/mdhd 拿 timescale 与 duration
        var p = 0
        while (p + 8 <= bytes.size && totalMs <= 0L) {
            val sz = ((bytes[p].toLong() and 0xFF) shl 24) or ((bytes[p + 1].toLong() and 0xFF) shl 16) or
                ((bytes[p + 2].toLong() and 0xFF) shl 8) or (bytes[p + 3].toLong() and 0xFF)
            if (sz < 8) break
            val type = String(bytes, p + 4, 4, Charsets.US_ASCII)
            val boxEnd = (p + sz.toInt()).coerceAtMost(bytes.size)
            if (type == "moov") {
                var q = p + 8
                while (q + 8 <= boxEnd && totalMs <= 0L) {
                    val s2 = ((bytes[q].toLong() and 0xFF) shl 24) or ((bytes[q + 1].toLong() and 0xFF) shl 16) or
                        ((bytes[q + 2].toLong() and 0xFF) shl 8) or (bytes[q + 3].toLong() and 0xFF)
                    if (s2 < 8) break
                    val t2 = String(bytes, q + 4, 4, Charsets.US_ASCII)
                    val end2 = (q + s2.toInt()).coerceAtMost(boxEnd)
                    if (t2 == "mvhd" && q + 28 <= end2) {
                        val ver = bytes[q + 8].toInt() and 0xFF
                        val tsOff = if (ver == 0) q + 20 else q + 28
                        val durOff = if (ver == 0) q + 24 else q + 32
                        if (durOff + 4 <= end2) {
                            val ts = ((bytes[tsOff].toLong() and 0xFF) shl 24) or ((bytes[tsOff + 1].toLong() and 0xFF) shl 16) or
                                ((bytes[tsOff + 2].toLong() and 0xFF) shl 8) or (bytes[tsOff + 3].toLong() and 0xFF)
                            val dur = ((bytes[durOff].toLong() and 0xFF) shl 24) or ((bytes[durOff + 1].toLong() and 0xFF) shl 16) or
                                ((bytes[durOff + 2].toLong() and 0xFF) shl 8) or (bytes[durOff + 3].toLong() and 0xFF)
                            if (ts > 0L && dur > 0L) totalMs = dur * 1000L / ts
                        }
                    }
                    q = end2
                }
            }
            p = boxEnd
        }
    }
    if (totalMs <= 0L) 0 else ((bytes.size.toLong() * 8_000L) / totalMs).toInt()
}.getOrDefault(0)

internal fun evaluateIsHdrBitmap(
    hasGainmap: Boolean,
    isRgbaF16: Boolean,
    isRgba1010102: Boolean,
    isWideHdrColorSpace: Boolean,
    likelyHdr: Boolean
): Boolean = hasGainmap ||
    isRgbaF16 ||
    isWideHdrColorSpace ||
    (isRgba1010102 && (isWideHdrColorSpace || likelyHdr))

private fun isHdrBitmapOutcome(o: DecodeOutcome?, likelyHdr: Boolean): Boolean {
    if (o == null) return false
    val bmp = o.bitmap
    val wideHdrCs = isWideHdrColorSpace(bmp?.colorSpace)
    val is1010102 = android.os.Build.VERSION.SDK_INT >= 33 && bmp?.config == Bitmap.Config.RGBA_1010102
    return evaluateIsHdrBitmap(
        hasGainmap = o.hasGainmap,
        isRgbaF16 = bmp?.config == Bitmap.Config.RGBA_F16,
        isRgba1010102 = is1010102,
        isWideHdrColorSpace = wideHdrCs,
        likelyHdr = likelyHdr
    )
}

private fun isWideHdrColorSpace(cs: android.graphics.ColorSpace?): Boolean {
    if (cs == null) return false
    if (android.os.Build.VERSION.SDK_INT >= 34) {
        if (cs == android.graphics.ColorSpace.get(android.graphics.ColorSpace.Named.BT2020_PQ) ||
            cs == android.graphics.ColorSpace.get(android.graphics.ColorSpace.Named.BT2020_HLG)
        ) {
            return true
        }
    }
    if (cs == android.graphics.ColorSpace.get(android.graphics.ColorSpace.Named.EXTENDED_SRGB) ||
        cs == android.graphics.ColorSpace.get(android.graphics.ColorSpace.Named.LINEAR_EXTENDED_SRGB)
    ) {
        return true
    }
    val name = cs.name
    return cs.isWideGamut && (
        name.contains("PQ", ignoreCase = true) ||
            name.contains("HLG", ignoreCase = true) ||
            name.contains("Perceptual Quantizer", ignoreCase = true)
        )
}

internal enum class ViewerDockSlot {
    SHARE, EDIT, TOGGLE_ANIM, DELETE, PLAY_MOTION, RESTORE, BOOKMARK, INFO
}

/**
 * 照片查看器竖屏底部毛玻璃 Dock 槽位编排（纯逻辑，支持 JVM 单元测试，2.4.2 #3）：
 * 将「删除」从右上角移至 Dock 正中间，且所有槽位均显示图标 + 下方短文字：
 * - 普通静态照片（5 槽对称，删除居正中 index=2）：[SHARE, EDIT, DELETE, BOOKMARK, INFO]；
 * - 动图（5 槽对称，删除居正中 index=2）：[SHARE, TOGGLE_ANIM, DELETE, BOOKMARK, INFO]；
 * - 实况照片（6 槽紧凑，删除居中 index=2）：[SHARE, EDIT, DELETE, PLAY_MOTION, BOOKMARK, INFO]；
 * - 最近删除（3 槽对称，删除居正中 index=1）：[RESTORE, DELETE, INFO]；
 * - 隐藏媒体（无删除，2 槽）：[RESTORE, INFO]。
 */
internal object ViewerDockLayout {
    fun resolveSlots(
        showShare: Boolean,
        showEdit: Boolean,
        showDelete: Boolean,
        showRestore: Boolean,
        showBookmark: Boolean,
        hasMotion: Boolean,
        hasAnimated: Boolean
    ): List<ViewerDockSlot> {
        val left = ArrayList<ViewerDockSlot>(2)
        val right = ArrayList<ViewerDockSlot>(3)

        if (showShare) left.add(ViewerDockSlot.SHARE)
        if (showEdit) {
            left.add(ViewerDockSlot.EDIT)
        } else if (hasAnimated) {
            left.add(ViewerDockSlot.TOGGLE_ANIM)
        }
        if (showRestore && left.size < 2) {
            left.add(ViewerDockSlot.RESTORE)
        } else if (showRestore) {
            right.add(ViewerDockSlot.RESTORE)
        }

        if (hasMotion) right.add(ViewerDockSlot.PLAY_MOTION)
        if (!showRestore && showBookmark) right.add(ViewerDockSlot.BOOKMARK)
        right.add(ViewerDockSlot.INFO)

        val slots = ArrayList<ViewerDockSlot>(left.size + right.size + 1)
        slots.addAll(left)
        if (showDelete) slots.add(ViewerDockSlot.DELETE)
        slots.addAll(right)
        return slots
    }
}

/** 竖屏 Dock 里的图文操作项：图标 + 下方单行短文字，严格对齐时间轴底部 Dock（GlassBars.kt ActionItem） */
@Composable
private fun DockIcon(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    label: String,
    modifier: Modifier = Modifier,
    contentDesc: String = label,
    destructive: Boolean = false,
    iconSize: Dp = 22.dp,
    labelFontSize: TextUnit = 11.sp,
    tint: Color = if (destructive) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface,
    labelTint: Color = if (destructive) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
    onClick: () -> Unit
) {
    val reduceMotion = LocalGlass.current.reduceMotion
    val interaction = remember { MutableInteractionSource() }
    Column(
        modifier = modifier
            .pressScale(interaction, pressed = 0.89f, enabled = !reduceMotion)
            .clickable(
                interactionSource = interaction,
                indication = androidx.compose.material3.ripple(bounded = false, radius = 28.dp),
                role = Role.Button,
                onClick = onClick
            )
            .padding(horizontal = 2.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        Icon(
            imageVector = icon,
            contentDescription = contentDesc,
            tint = tint,
            modifier = Modifier.size(iconSize)
        )
        Spacer(Modifier.height(3.dp))
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            fontSize = labelFontSize,
            fontWeight = FontWeight.Medium,
            color = labelTint,
            maxLines = 1,
            softWrap = false,
            overflow = TextOverflow.Ellipsis
        )
    }
}

internal fun isEditableStaticImage(
    hasEditCallback: Boolean,
    hasMediaItem: Boolean,
    isHidden: Boolean,
    isTrash: Boolean,
    motionPlaying: Boolean,
    isAnimated: Boolean,
    format: ImageFormat?
): Boolean = hasEditCallback &&
    hasMediaItem &&
    !isHidden &&
    !isTrash &&
    !motionPlaying &&
    !isAnimated &&
    format != ImageFormat.GIF

/** 横屏右侧竖向操作条的紧凑纯图标按钮（38dp 触控区 + 按压缩放） */
@Composable
private fun RailIcon(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    contentDesc: String,
    tint: Color = MaterialTheme.colorScheme.onSurface,
    reduceMotion: Boolean = false,
    onClick: () -> Unit
) {
    val interaction = remember { MutableInteractionSource() }
    Box(
        modifier = Modifier
            .size(38.dp)
            .clip(CircleShape)
            .pressScale(interaction, pressed = 0.88f, enabled = !reduceMotion)
            .clickable(
                interactionSource = interaction,
                indication = androidx.compose.material3.ripple(bounded = false, radius = 20.dp),
                role = Role.Button,
                onClick = onClick
            ),
        contentAlignment = Alignment.Center
    ) {
        Icon(
            imageVector = icon,
            contentDescription = contentDesc,
            tint = tint,
            modifier = Modifier.size(20.dp)
        )
    }
}

