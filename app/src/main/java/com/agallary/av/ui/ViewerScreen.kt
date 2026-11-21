package com.agallary.av.ui

import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.provider.DocumentsContract
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material.icons.filled.Bookmark
import androidx.compose.material.icons.filled.BookmarkBorder
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Rotate90DegreesCcw
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.filled.StarBorder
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
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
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
import com.agallary.util.FilePayload
import com.agallary.util.PerfTrace
import com.agallary.util.UriIo
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import com.agallary.ui.theme.Motion
import com.agallary.ui.theme.glassSource
import com.agallary.ui.theme.glassSurface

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
    onBack: () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val strategy by vm.effectiveStrategy.collectAsStateWithLifecycle()
    val settings by vm.settings.collectAsStateWithLifecycle()

    var reloadToken by remember(uri) { mutableIntStateOf(0) }
    var loading by remember(uri) { mutableStateOf(true) }
    var outcome by remember(uri) { mutableStateOf<DecodeOutcome?>(null) }
    var meta by remember(uri) { mutableStateOf<ImageMeta?>(null) }
    var fileName by remember(uri) { mutableStateOf("") }
    /** 当前文件是不是 AVIF：软件解码时徽标要标红 */
    var isAvif by remember(uri) { mutableStateOf(false) }
    val bookmarks by vm.bookmarks.collectAsStateWithLifecycle()
    val bookmarked = bookmarks.any { it.uri == uri.toString() }

    var imageBitmap by remember(uri) { mutableStateOf<ImageBitmap?>(null) }
    var animatedDrawable by remember(uri) { mutableStateOf<android.graphics.drawable.Drawable?>(null) }
    var chromeVisible by remember { mutableStateOf(true) }
    var showMetaSheet by remember { mutableStateOf(false) }

    var showSaveSheet by remember { mutableStateOf(false) }
    var showMoreMenu by remember { mutableStateOf(false) }
    var showDeleteDialog by remember { mutableStateOf(false) }
    var showRenameDialog by remember { mutableStateOf(false) }
    var renameText by remember { mutableStateOf("") }
    /** 显示旋转：0/90/180/270，只影响显示，不改文件 */
    var rotation by remember(uri) { mutableIntStateOf(0) }
    var pendingSaveFormat by remember { mutableStateOf<SaveFormat?>(null) }
    var tapEnabled by remember(uri) { mutableStateOf(false) }
    /** 动图是否在播放（AnimatedImageDrawable 不会自己动，必须显式 start） */
    var animRunning by remember(uri) { mutableStateOf(true) }
    var slowDecodeHint by remember(uri) { mutableStateOf(false) }
    /** 实况照片（JPEG 尾部嵌 MP4）：非空时显示"实况"按钮 */
    var motionSegment by remember(uri) { mutableStateOf<com.agallary.av.media.MotionPhoto.Segment?>(null) }
    var motionBytes by remember(uri) { mutableStateOf<ByteArray?>(null) }
    /** 解码时识别出的真实格式：content:// 的 URI 往往没有扩展名，不能靠后缀判断 */
    var decodedFormat by remember(uri) { mutableStateOf<ImageFormat?>(null) }
    /** 内嵌视频的临时文件 Uri，以及"正在原地播放"开关 */
    var motionVideoUri by remember(uri) { mutableStateOf<Uri?>(null) }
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
    /** 点徽标切换"实时信息"叠层，逻辑与视频播放页一致 */
    var showLiveInfo by remember(uri) { mutableStateOf(true) }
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

    LaunchedEffect(loading) {
        if (loading) {
            slowDecodeHint = false
            delay(3000)
            if (loading) slowDecodeHint = true
        } else {
            slowDecodeHint = false
        }
    }

    // 动图循环：设置项统一控制（系统 AnimatedImageDrawable 改 repeatCount，
    // 自绘的 JxlFrameDrawable / HeifFrameDrawable 走 forceLoop），不再"各动各的"
    LaunchedEffect(animatedDrawable, settings.motionPhotoLoop) {
        val loop = settings.motionPhotoLoop
        val d = animatedDrawable ?: return@LaunchedEffect
        (d as? android.graphics.drawable.AnimatedImageDrawable)?.let {
            it.repeatCount = if (loop) android.graphics.drawable.AnimatedImageDrawable.REPEAT_INFINITE else 0
        }
        (d as? com.agallary.decode.JxlFrameDrawable)?.forceLoop = loop
    }

    // 动图：给 Drawable 挂上回调后必须显式 start()，否则只是静止的第一帧
    DisposableEffect(animatedDrawable) {
        // 注意：onDispose 里必须用这里捕获的 d，不能读 animatedDrawable ——
        // key 变化时它已经指向新值了，读状态会把"新 drawable"当旧的释放掉
        val d = animatedDrawable
        val anim = d as? android.graphics.drawable.Animatable
        anim?.start()
        animRunning = anim?.isRunning ?: false
        onDispose {
            anim?.stop()
            // 自绘动图持有 native 解码器，离开页面要显式释放（GC 管不到 native 内存）
            (d as? com.agallary.decode.JxlFrameDrawable)?.release()
        }
    }

    // 实况照片检测：JPEG 尾部可能嵌着 MP4。独立跑一遍，命中解码缓存时按钮也不会消失。
    // 只对 .jpg/.jpeg 做，代价是读一次文件（实况照片通常几 MB，可接受）。
    LaunchedEffect(uri, decodedFormat) {
        // 等解码结果出来再判断格式（相册/文件管理器给的 content:// URI 常常没有 .jpg 后缀，
        // 1.4.9 靠后缀判断，导致这种入口下"实况"按钮根本不出现）
        if (decodedFormat != ImageFormat.JPEG) return@LaunchedEffect
        motionSegment = null
        motionBytes = null
        val raw = withContext(Dispatchers.IO) {
            runCatching { UriIo.read(context, uri).bytes }.getOrNull()
        } ?: return@LaunchedEffect
        val seg = withContext(Dispatchers.Default) {
            runCatching { com.agallary.av.media.MotionPhoto.detect(raw) }.getOrNull()
        }
        if (seg != null) {
            motionBytes = raw
            motionSegment = seg
            AppLog.i("实况照片：检测到内嵌视频 ${seg.length} 字节（偏移 ${seg.offset}）")
        }
    }

    LaunchedEffect(imageBitmap, animatedDrawable) {
        if (imageBitmap != null || animatedDrawable != null) {
            delay(400)
            tapEnabled = true
        } else {
            tapEnabled = false
        }
    }

    LaunchedEffect(uri, strategy, settings.hdrEnabled, reloadToken) {
        loading = true
        outcome = null
        imageBitmap = null
        meta = null
        motionSegment = null
        motionBytes = null
        val trace = PerfTrace()
        val cacheKey = "$uri|$strategy|${settings.hdrEnabled}|${settings.fullResolution}"

        vm.decodeCache.get(cacheKey)?.let { cached ->
            fileName = cached.name
            outcome = cached.outcome
            imageBitmap = cached.outcome.bitmap?.asImageBitmap()
            animatedDrawable = cached.outcome.drawable
            meta = cached.meta
            // 关键：缓存命中也要恢复真实格式，否则"关掉再打开"时实况按钮会消失
            decodedFormat = cached.format
            isAvif = cached.format == ImageFormat.AVIF
            loading = false
            trace.mark("命中缓存")
            trace.log("解码链路")
            return@LaunchedEffect
        }

        val stage = withContext(Dispatchers.Default) {
            var file: FilePayload? = null
            try {
                file = withContext(Dispatchers.IO) { UriIo.read(context, uri) }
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
                    file.bytes, strategy, settings.hdrEnabled, trace, info,
                    fullResolution = settings.fullResolution,
                    cacheDir = context.cacheDir
                )
                trace.mark("解码完成")
                Stage(file, info, decoded, format)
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
        }

        stage.file?.let { fileName = it.name }
        decodedFormat = stage.format
        isAvif = stage.format == ImageFormat.AVIF


        val result = stage.outcome
        outcome = result
        imageBitmap = result.bitmap?.asImageBitmap()
        animatedDrawable = result.drawable
        loading = false

        // HEIF 图像序列兜底：系统 ImageDecoder 在部分 ROM 上只给首帧（甚至直接抛异常），
        // 这时用 MediaMetadataRetriever 逐帧取图自己播。只对带 msf1 brand 的容器尝试。
        if (stage.format == ImageFormat.HEIF && !result.animated) {
            val raw = stage.file?.bytes
            val looksSequenced = raw != null && runCatching {
                String(raw, 0, minOf(64, raw.size), Charsets.ISO_8859_1).contains("msf1")
            }.getOrDefault(false)
            AppLog.i("HEIF 序列检查：format=${stage.format} animated=${result.animated} msf1=$looksSequenced")
            if (looksSequenced) {
                val fallback = withContext(Dispatchers.IO) {
                    runCatching {
                        com.agallary.decode.HeifFrameDrawable.open(
                            context, uri, com.agallary.decode.BitmapBudget.normalBytes()
                        )
                    }.getOrNull()
                }
                if (fallback != null) {
                    animatedDrawable = fallback.drawable
                    imageBitmap = null
                    outcome = result.copy(
                        animated = true,
                        sourceWidth = fallback.width,
                        sourceHeight = fallback.height,
                        fallbackReason = "HEIC：序列帧（MediaMetadataRetriever 兜底）"
                    )
                }
            }
        }
        withFrameNanos { }
        trace.mark("首帧上屏")

        val bitmap = result.bitmap
        val file = stage.file
        if (file == null || (bitmap == null && result.drawable == null)) {
            trace.log("解码链路")
            return@LaunchedEffect
        }
        if (bitmap != null) logDecoded(bitmap, result, stage.info) else
            AppLog.i("动图：${result.sourceWidth}×${result.sourceHeight}")

        val metaResult = withContext(Dispatchers.Default) {
            runCatching {
                vm.metaExtractor.collect(
                    uri = uri,
                    bytes = file.bytes,
                    name = file.name,
                    sizeBytes = file.sizeBytes,
                    bitmap = bitmap,
                    decodedBy = describeUsed(result),
                    fallbackReason = result.fallbackReason,
                    sourceSize = if (result.sourceWidth > 0) {
                        result.sourceWidth to result.sourceHeight
                    } else {
                        null
                    },
                    av1 = stage.info?.av1
                )
            }.getOrNull()
        }
        meta = metaResult
        trace.mark("元数据")
        trace.log("解码链路")

        if (bitmap != null) {
            vm.decodeCache.put(cacheKey, CachedImage(file.name, file.sizeBytes, result, metaResult, stage.format))
        }
        vm.rememberOpen(
            RecentItem(
                uri = uri.toString(),
                displayName = file.name,
                width = bitmap?.width ?: result.sourceWidth,
                height = bitmap?.height ?: result.sourceHeight,
                sizeBytes = if (file.sizeBytes > 0) file.sizeBytes else 0L,
                timestamp = System.currentTimeMillis(),
                badge = describeUsed(result)
            )
        )
    }

    // 图片页同样全屏：媒体铺满时状态栏留着会切掉一截
    val configuration = LocalConfiguration.current
    val isLandscape = configuration.orientation == android.content.res.Configuration.ORIENTATION_LANDSCAPE

    // 控件（顶栏/底栏）可见时保留状态栏，隐藏控件时全屏
    ImmersiveMode(enabled = !chromeVisible)

    val scheme = MaterialTheme.colorScheme

    // ---- 媒体操作（Dock / 横屏右上角共用一套实现）----
    fun toggleBookmarkNow() {
        vm.toggleBookmark(
            com.agallary.model.Bookmark(
                uri = uri.toString(),
                displayName = fileName.ifBlank { "图片" },
                kind = "IMAGE",
                sizeBytes = 0L
            ),
            if (bookmarked) uri.toString() else null
        )
    }

    fun openMetaSheet() {
        showMetaSheet = true
        val seg = motionSegment
        if (seg != null && motionVideoInfo == null) {
            val data = motionBytes
            if (data != null) {
                scope.launch {
                    val vUri = withContext(Dispatchers.IO) {
                        runCatching { com.agallary.av.media.MotionPhoto.extract(context, data, seg) }.getOrNull()
                    }
                    if (vUri != null) {
                        motionVideoInfo = withContext(Dispatchers.IO) {
                            runCatching { com.agallary.av.media.MediaProbe.probe(context, vUri, "MP4") }.getOrNull()
                        }
                    }
                }
            }
        }
    }

    fun startMotionPlayback() {
        val motion = motionSegment ?: return
        if (System.currentTimeMillis() < motionClickBlockedUntil) return
        val data = motionBytes ?: run { toast(context, "读取文件失败"); return }
        scope.launch {
            val videoUri = withContext(Dispatchers.IO) {
                com.agallary.av.media.MotionPhoto.extract(context, data, motion)
            }
            if (videoUri != null) {
                motionVideoUri = videoUri
                motionStarting = true
                motionPlaying = true
                chromeVisible = true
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
        if (a.isRunning) { a.stop(); animRunning = false } else { a.start(); animRunning = true }
    }


    // 毛玻璃：图片层是模糊来源，顶栏/程序坞是它的兄弟节点（Haze 要求不能嵌套）
    val viewerHaze = remember { dev.chrisbanes.haze.HazeState() }
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(scheme.background)
    ) {
        Box(Modifier.fillMaxSize().glassSource(viewerHaze)) {
        when {
            loading -> {
                Column(
                    modifier = Modifier.align(Alignment.Center),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    SlowSpinner()
                    Spacer(Modifier.height(16.dp))
                    Text(
                        text = "正在解码，请等待",
                        color = scheme.onBackground,
                        fontSize = 16.sp
                    )
                    if (slowDecodeHint) {
                        Spacer(Modifier.height(8.dp))
                        Text(
                            text = "这张图较大，解码需要更长时间，请勿退出",
                            color = scheme.onBackground.copy(alpha = 0.6f),
                            fontSize = 12.sp
                        )
                    }
                }
            }

            imageBitmap != null || animatedDrawable != null -> {
                ZoomableImage(
                    image = imageBitmap,
                    drawable = animatedDrawable,
                    rotation = rotation,
                    onTransform = { sc, off ->
                        zoomScale = sc
                        zoomOffset = off
                    },
                    modifier = Modifier.fillMaxSize(),
                    onSingleTap = { if (tapEnabled) chromeVisible = !chromeVisible }
                )
            }

            else -> {
                ErrorState(
                    message = outcome?.error ?: "解码失败",
                    onRetry = { reloadToken++ },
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
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .pointerInput(Unit) {
                        detectTapGestures {
                            motionPlaying = false
                            motionClickBlockedUntil = System.currentTimeMillis() + 250
                            chromeVisible = true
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
                        chromeVisible = true
                    },
                    rotation = rotation,
                    zoomScale = zoomScale,
                    zoomOffsetX = zoomOffset.x,
                    zoomOffsetY = zoomOffset.y,
                    fallbackVideoKbps = (motionVideoInfo?.video?.bitrate ?: 0) / 1000,
                    fallbackAudioKbps = (motionVideoInfo?.audioTracks?.firstOrNull()?.bitrate ?: 0) / 1000,
                    // 主图宽高比（旋转 90/270 时交换），视频要贴着这块区域显示
                    photoAspect = run {
                        val w = outcome?.sourceWidth ?: 0
                        val h = outcome?.sourceHeight ?: 0
                        if (w <= 0 || h <= 0) 0f
                        else if (rotation % 180 != 0) h.toFloat() / w else w.toFloat() / h
                    },
                    modifier = Modifier.fillMaxSize()
                )
            }
        }

        }

        // 实况播放时的实时统计：与视频播放页完全一致的叠加样式（白字 + 黑阴影，无底色）
        if (motionPlaying && showLiveInfo) {
            Column(
                Modifier
                    .align(Alignment.TopStart)
                    .statusBarsPadding()
                    .padding(start = 14.dp, top = if (chromeVisible) 112.dp else 14.dp)
            ) {
                StatLine("帧率", if (motionFps > 0.05f) "%.1f fps".format(motionFps) else "—")
                StatLine("视频码率", formatBitrate(motionVideoBitrate))
                StatLine("音频码率", formatBitrate(motionAudioBitrate))
            }
        }

        // 顶部工具条：毛玻璃（实况视频播放时退回不模糊的着色，TextureView 每帧都变），纯色下与原来一样不透明。
        // 第一行只放文件名（独占一行），第二行左边状态徽标、右边交互按钮。单击画面时滑入/滑出。
        androidx.compose.animation.AnimatedVisibility(
            visible = chromeVisible,
            enter = Motion.chromeTopEnter(),
            exit = Motion.chromeTopExit(),
            modifier = Modifier.align(Alignment.TopCenter),
            label = "viewerTop"
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .glassSurface(if (motionPlaying) null else viewerHaze, solidColor = scheme.surface)
                    .statusBarsPadding()
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 2.dp, end = 12.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    IconButton(onClick = onBack) {
                        Icon(Icons.Default.ArrowBack, contentDescription = "返回", tint = scheme.onSurface)
                    }
                    Text(
                        text = fileName.ifBlank { "图片" },
                        color = scheme.onSurface,
                        fontSize = 15.sp,
                        fontWeight = FontWeight.Medium,
                        maxLines = 2,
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
                        outcome?.let { o ->
                            val isLivePhoto = motionSegment != null
                            if (isLivePhoto) {
                                // 实况与其它动态照片统一叫"动图"。实时帧率/码率叠加在画面上，
                                // 点这个徽标就是那三个数字的总开关。
                                Box(Modifier.clickable { showLiveInfo = !showLiveInfo }) {
                                    Badge(text = "动图", highlight = motionPlaying && showLiveInfo)
                                }
                            } else {
                                Badge(text = describeUsed(o))
                            }
                            val bmp = o.bitmap
                            if (bmp != null) {
                                if (bmp.config == Bitmap.Config.RGBA_F16) {
                                    Badge(
                                        text = if (settings.hdrEnabled) "宽色深 F16" else "宽色深（HDR 已关）"
                                    )
                                } else if (bmp.config == Bitmap.Config.RGB_565) {
                                    Badge(text = "RGB_565")
                                }
                            }
                            if (o.hasGainmap) {
                                Badge(text = if (settings.hdrEnabled) "HDR" else "HDR（已关）")
                            }
                        }
                    }
                    if (isLandscape) {
                        // 横屏没有底栏，操作全部收进右上角
                        MediaActionIcons(
                            bookmarked = bookmarked,
                            showBookmarks = settings.bookmarksEnabled,
                            isMotion = motionSegment != null,
                            isAnimated = animatedDrawable != null,
                            animRunning = animRunning,
                            motionPlaying = motionPlaying,
                            onShare = { ShareUtilCompat.share(context, uri, fileName.ifBlank { "图片" }) },
                            onBookmark = { toggleBookmarkNow() },
                            onInfo = { openMetaSheet() },
                            onPlayMotion = { startMotionPlayback() },
                            onToggleAnim = { toggleAnim() }
                        )
                    }
                    IconButton(onClick = { rotation = (rotation + 90) % 360 }) {
                        Icon(
                            Icons.Default.Rotate90DegreesCcw,
                            contentDescription = "旋转 90°",
                            tint = if (rotation == 0) scheme.onSurface else scheme.primary
                        )
                    }
                    IconButton(onClick = { showDeleteDialog = true }) {
                        Icon(Icons.Default.Delete, contentDescription = "删除", tint = scheme.onSurface)
                    }
                    Box {
                        IconButton(onClick = { showMoreMenu = true }) {
                            Icon(Icons.Default.MoreVert, contentDescription = "更多", tint = scheme.onSurface)
                        }
                        com.agallary.ui.components.GlassDropdownMenu(
                            expanded = showMoreMenu,
                            onDismissRequest = { showMoreMenu = false }
                        ) {
                            DropdownMenuItem(
                                text = { Text("另存为") },
                                onClick = {
                                    showMoreMenu = false
                                    showSaveSheet = true
                                }
                            )
                            DropdownMenuItem(
                                text = { Text("重命名") },
                                onClick = {
                                    showMoreMenu = false
                                    renameText = fileName.substringBeforeLast('.', fileName)
                                    showRenameDialog = true
                                }
                            )
                            DropdownMenuItem(
                                text = { Text("复制图片") },
                                onClick = {
                                    showMoreMenu = false
                                    scope.launch {
                                        val ok = copyImageToClipboard(context, outcome?.bitmap, uri)
                                        toast(context, if (ok) "图片已复制到剪贴板" else "复制失败")
                                    }
                                }
                            )
                            DropdownMenuItem(
                                text = { Text("用其他应用打开") },
                                onClick = {
                                    showMoreMenu = false
                                    openWithOtherApp(context, uri)
                                }
                            )
                            DropdownMenuItem(
                                text = { Text("复制文件路径") },
                                onClick = {
                                    showMoreMenu = false
                                    copyToClipboard(context, uri.toString())
                                    toast(context, "已复制路径")
                                }
                            )
                            DropdownMenuItem(
                                text = { Text("重新解码") },
                                onClick = {
                                    showMoreMenu = false
                                    reloadToken++
                                }
                            )
                            androidx.compose.material3.HorizontalDivider()
                            DropdownMenuItem(
                                text = {
                                    Text(
                                        "速度 ${outcome?.elapsedMs ?: 0}ms",
                                        fontSize = 12.sp,
                                        color = scheme.onSurfaceVariant
                                    )
                                },
                                enabled = false,
                                onClick = {}
                            )
                        }
                    }
                }
            }
        }

        // 竖屏 Dock：悬浮圆角条（类似 macOS 程序坞），图标化
        // 横屏时不显示（操作都挪到右上角），非动态照片不出现播放键
        androidx.compose.animation.AnimatedVisibility(
            visible = !isLandscape && chromeVisible && !motionPlaying && (imageBitmap != null || animatedDrawable != null),
            enter = Motion.chromeBottomEnter(),
            exit = Motion.chromeBottomExit(),
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .navigationBarsPadding()
                .padding(bottom = 16.dp),
            label = "viewerDock"
        ) {
            Box(
                Modifier.glassSurface(
                    viewerHaze,
                    RoundedCornerShape(24.dp),
                    solidColor = scheme.surfaceVariant.copy(alpha = 0.96f)
                )
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
                    horizontalArrangement = Arrangement.spacedBy(2.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    DockIcon(Icons.Default.Share, "分享") {
                        ShareUtilCompat.share(context, uri, fileName.ifBlank { "图片" })
                    }
                    if (settings.bookmarksEnabled) {
                        DockIcon(
                            if (bookmarked) Icons.Default.Star else Icons.Default.StarBorder,
                            if (bookmarked) "取消收藏" else "收藏"
                        ) { toggleBookmarkNow() }
                    }
                    DockIcon(Icons.Default.Info, "详细信息") { openMetaSheet() }
                    if (motionSegment != null) {
                        DockIcon(Icons.Default.PlayArrow, "播放动态照片") { startMotionPlayback() }
                    } else if (animatedDrawable != null) {
                        DockIcon(
                            if (animRunning) Icons.Default.Pause else Icons.Default.PlayArrow,
                            if (animRunning) "暂停动图" else "播放动图"
                        ) { toggleAnim() }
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
                liveVideo = motionVideoInfo
            )
        } else {
            showMetaSheet = false
            toast(context, "元数据还没解析完")
        }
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
            title = { Text("删除这张图片？") },
            text = { Text("文件会从设备上删除，不进回收站，无法恢复。") },
            confirmButton = {
                TextButton(onClick = {
                    showDeleteDialog = false
                    scope.launch {
                        val result = withContext(Dispatchers.IO) { deleteDocument(context, uri) }
                        if (result.isSuccess) {
                            vm.removeRecent(uri.toString())
                            toast(context, "已删除")
                            onBack()
                        } else {
                            toast(context, "删除失败：${result.exceptionOrNull()?.message ?: "系统不允许"}")
                        }
                    }
                }) { Text("删除") }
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
                    scope.launch {
                        val result = withContext(Dispatchers.IO) { renameDocument(context, uri, newName) }
                        result.onSuccess {
                            fileName = newName
                            toast(context, "已重命名为 $newName")
                        }.onFailure {
                            toast(context, "重命名失败：${it.message ?: "系统不允许"}")
                        }
                    }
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
    val format: ImageFormat
)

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
private fun Badge(text: String, highlight: Boolean = false) {
    val scheme = MaterialTheme.colorScheme
    Surface(
        color = if (highlight) Color(0xCCB3261E) else scheme.surfaceVariant,
        shape = RoundedCornerShape(6.dp)
    ) {
        Text(
            text = text,
            color = if (highlight) Color.White else scheme.onSurfaceVariant,
            fontSize = 11.sp,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
        )
    }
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

private fun describeUsed(outcome: DecodeOutcome): String = when {
    outcome.error != null -> "失败"
    outcome.animated -> "动图"
    outcome.used == DecodeStrategy.HARDWARE_DIRECT -> "硬件解码"
    outcome.used == DecodeStrategy.NATIVE -> "硬件解码"
    else -> "软件解码"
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

private fun openWithOtherApp(context: Context, uri: Uri) {
    val mime = context.contentResolver.getType(uri) ?: "*/*"
    val intent = Intent(Intent.ACTION_VIEW).apply {
        setDataAndType(uri, mime)
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }
    runCatching {
        context.startActivity(Intent.createChooser(intent, "用其他应用打开"))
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
            color = androidx.compose.ui.graphics.Color.White.copy(alpha = 0.75f),
            fontSize = 12.sp,
            style = androidx.compose.ui.text.TextStyle(shadow = shadow)
        )
        Text(
            value,
            color = androidx.compose.ui.graphics.Color.White,
            fontSize = 12.sp,
            fontWeight = FontWeight.Medium,
            style = androidx.compose.ui.text.TextStyle(shadow = shadow)
        )
    }
}

/** 竖屏 Dock 里的图标按钮：比普通 IconButton 大一圈，方便手指点 */
@Composable
private fun DockIcon(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    label: String,
    onClick: () -> Unit
) {
    IconButton(onClick = onClick, modifier = Modifier.size(48.dp)) {
        Icon(
            imageVector = icon,
            contentDescription = label,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(24.dp)
        )
    }
}

/** 横屏右上角的紧凑操作图标（没有底栏，全收在这一行） */
@Composable
private fun MediaActionIcons(
    bookmarked: Boolean,
    showBookmarks: Boolean,
    isMotion: Boolean,
    isAnimated: Boolean,
    animRunning: Boolean,
    motionPlaying: Boolean,
    onShare: () -> Unit,
    onBookmark: () -> Unit,
    onInfo: () -> Unit,
    onPlayMotion: () -> Unit,
    onToggleAnim: () -> Unit
) {
    val tint = MaterialTheme.colorScheme.onSurface
    IconButton(onClick = onShare) {
        Icon(Icons.Default.Share, contentDescription = "分享", tint = tint, modifier = Modifier.size(20.dp))
    }
    if (showBookmarks) {
        IconButton(onClick = onBookmark) {
            Icon(
                if (bookmarked) Icons.Default.Star else Icons.Default.StarBorder,
                contentDescription = if (bookmarked) "取消收藏" else "收藏",
                tint = tint,
                modifier = Modifier.size(20.dp)
            )
        }
    }
    IconButton(onClick = onInfo) {
        Icon(Icons.Default.Info, contentDescription = "详细信息", tint = tint, modifier = Modifier.size(20.dp))
    }
    if (isMotion) {
        IconButton(onClick = onPlayMotion) {
            Icon(Icons.Default.PlayArrow, contentDescription = "播放动态照片", tint = tint, modifier = Modifier.size(20.dp))
        }
    } else if (isAnimated) {
        IconButton(onClick = onToggleAnim) {
            Icon(
                if (animRunning) Icons.Default.Pause else Icons.Default.PlayArrow,
                contentDescription = if (animRunning) "暂停动图" else "播放动图",
                tint = tint,
                modifier = Modifier.size(20.dp)
            )
        }
    }
}
