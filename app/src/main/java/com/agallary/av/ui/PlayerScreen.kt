package com.agallary.av.ui

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.net.Uri
import android.view.WindowManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsDraggedAsState
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.draw.shadow
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.core.view.WindowInsetsCompat
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Share
import com.agallary.ui.icons.AppIcons
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawOutline
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.common.Tracks
import androidx.media3.common.text.CueGroup
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.analytics.AnalyticsListener
import com.agallary.av.media.AudioMix
import com.agallary.av.media.MediaCapability
import com.agallary.av.media.MediaInfo
import com.agallary.model.Bookmark
import com.agallary.ui.ImmersiveMode
import com.agallary.model.RecentItem
import com.agallary.model.VideoDecodeMode
import com.agallary.ui.theme.GalleryTokens
import com.agallary.ui.theme.GlassEdge
import com.agallary.ui.theme.GlassMenuEntry
import com.agallary.ui.theme.GlassMenuHost
import com.agallary.ui.theme.ImmutableList
import com.agallary.ui.theme.LocalGlass
import com.agallary.ui.theme.LocalGlassMenuHost
import com.agallary.ui.theme.toImmutableList
import com.agallary.ui.theme.LocalGlassScrolling
import com.agallary.ui.theme.Motion
import com.agallary.ui.theme.glassCard
import com.agallary.ui.theme.glassSource
import com.agallary.ui.theme.glassSurface
import com.agallary.ui.theme.pressScale
import com.agallary.ui.theme.rememberUiFormFactor
import com.agallary.ui.theme.tabular
import com.agallary.util.AppLog
import com.agallary.util.ShareUtil
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * 播放页（视频 / 音频共用）。
 *
 * 1.4.5 的界面变化：
 * · 解码方式从右下角移到左上角的信息行末尾，只显示「硬件解码 / 软件解码」，点它切换；
 * · 点信息行本身 → 叠加显示实时帧率 / 视频码率 / 音频码率（无底色，控制条隐藏也不消失）；
 * · 三点菜单移到右上角（与图片页一致），加"用其它软件打开 / 复制文件地址"，去掉解码与锁定；
 * · 锁定按钮改成两侧的小锁，符合大多数播放器的习惯；
 * · 控件条不透明，跟随主题。
 */
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PlayerScreen(
    uri: Uri,
    info: MediaInfo,
    baseDecision: MediaCapability.Decision,
    displayName: String,
    vm: AppViewModel,
    onBack: () -> Unit,
    onEnterPip: () -> Unit,
    onExitApp: () -> Unit,
    /** 书签与续播使用的持久化 Uri（默认等于 uri） */
    bookmarkUri: Uri = uri,
    /** 将当前视频/音频加入媒体库 */
    onAddToLibrary: (() -> Unit)? = null,
    /** 隐藏当前视频/音频 */
    onHideItem: (() -> Unit)? = null,
    /** 锁屏状态通知给外层宿主（锁屏时禁止左右滑动切换） */
    onLockedChange: ((Boolean) -> Unit)? = null,
    /** 从「最近删除」打开时为 true（移除分享与书签，改为恢复图标） */
    permanentDelete: Boolean = false,
    /** 从「最近删除」或「隐藏媒体」一键恢复当前条目 */
    onRestoreItem: (() -> Unit)? = null,
    /** 第 0 帧视频缩略图封面：在首帧渲染完成前平滑占位，彻底消除播放前黑屏闪现 */
    posterBitmap: android.graphics.Bitmap? = null,
    /** 打开播放器时的起始时间戳（用于记录 [Player] ui-mounted-frame0 与 first-frame 耗时） */
    openStartElapsedMs: Long = 0L,
    /** true 表示当前使用基于 MediaItem 的第 0 帧快速初始信息，后台 MediaProbe 完成后原地补全 */
    isProvisional: Boolean = false,
    /** 外层 HorizontalPager 共享的控件栏显隐状态（避免切页闪动） */
    externalControlsVisible: Boolean? = null,
    onControlsVisibleChange: ((Boolean) -> Unit)? = null,
    /** 删除当前视频/音频成功后的通知回调（2.4.0 #19） */
    onDeletedItem: (() -> Unit)? = null
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val suppressHistory = LocalSuppressHistory.current
    val isTrash = permanentDelete
    val isHidden = suppressHistory
    val settings by vm.settings.collectAsStateWithLifecycle()
    val backgroundVideoPlay by vm.backgroundVideoPlay.collectAsStateWithLifecycle()
    val bookmarks by vm.bookmarks.collectAsStateWithLifecycle()
    val showShare = !isHidden && !isTrash
    val showBookmark = !isHidden && !isTrash && settings.bookmarksEnabled
    val showRestore = (isTrash || isHidden) && onRestoreItem != null
    val bookmarkUriStr = bookmarkUri.toString()
    val scheme = MaterialTheme.colorScheme
    // ---- 可重建的状态：切换解码通道 / 换字幕时重建 ExoPlayer，位置与播放状态要带过去
    var rebuildKey by remember { mutableIntStateOf(0) }
    val openStart = remember(uri) {
        if (openStartElapsedMs > 0L) openStartElapsedMs else android.os.SystemClock.elapsedRealtime()
    }
    // 需求 R4-4：第 0 帧挂载完整播放器 UI（视频缩略图封面 + 顶部文件名/按钮 + 底部悬浮毛玻璃 Dock 同帧呈现）
    remember(uri) {
        val took = (android.os.SystemClock.elapsedRealtime() - openStart).coerceAtLeast(0L)
        AppLog.i(
            "[Player] ui-mounted-frame0 took=${took}ms kind=${if (info.hasVideo) "VIDEO" else "AUDIO"} " +
                "poster=${posterBitmap != null} provisional=$isProvisional name=$displayName"
        )
        true
    }
    var firstFrameRendered by remember(uri) { mutableStateOf(!info.hasVideo) }
    var firstFrameLatched by remember(uri) { mutableStateOf(!info.hasVideo) }
    val surfaceCreationCount = remember(uri) { mutableIntStateOf(0) }
    LaunchedEffect(uri, info.hasVideo) {
        if (!info.hasVideo) {
            val took = (android.os.SystemClock.elapsedRealtime() - openStart).coerceAtLeast(0L)
            AppLog.i("[Player] first-frame took=${took}ms kind=AUDIO name=$displayName")
        }
    }
    var pendingSeek by remember { mutableLongStateOf(0L) }
    var playAfterRebuild by remember { mutableStateOf(true) }
    var subtitleUri by remember { mutableStateOf<Uri?>(null) }
    var subtitleName by remember { mutableStateOf<String?>(null) }
    /** 手动覆盖的解码通道（点左上角"硬件解码/软件解码"切换）；null = 跟随设置 */
    var channelOverride by remember(uri, settings.videoDecode) {
        mutableStateOf(
            when (settings.videoDecode) {
                VideoDecodeMode.AUTO -> null
                VideoDecodeMode.HARDWARE -> MediaCapability.Channel.HARDWARE
                VideoDecodeMode.SOFTWARE -> MediaCapability.Channel.SOFTWARE
            }
        )
    }

    val decision = remember(baseDecision, channelOverride) {
        val forced = channelOverride
        if (forced == null) baseDecision else baseDecision.copy(
            channel = forced,
            reason = when (forced) {
                MediaCapability.Channel.HARDWARE -> "手动指定：优先硬件解码（失败自动回落）"
                MediaCapability.Channel.SOFTWARE -> "手动指定：只用软件解码器"
                else -> baseDecision.reason
            },
            hardwareCodec = if (forced == MediaCapability.Channel.SOFTWARE) null else baseDecision.hardwareCodec
        )
    }

    var isPlaying by remember { mutableStateOf(false) }
    val positionState = remember(uri) { mutableLongStateOf(0L) }
    var durationMs by remember(uri) { mutableLongStateOf(info.durationMs) }
    var speed by remember { mutableFloatStateOf(1f) }
    var audioLoopState by remember(uri) { mutableStateOf(AudioLoopLogic.State()) }
    val audioLoopEnabled = AudioLoopLogic.resolveEffectiveEnabled(audioLoopState.enabled, hasVideo = info.hasVideo)
    var lockState by remember(uri) { mutableStateOf(PlayerLockLogic.State()) }
    val locked = lockState.locked
    val lockPillVisible = lockState.lockPillVisible
    var internalControlsVisible by remember { mutableStateOf(true) }
    val controlsVisible = if (locked) false else (externalControlsVisible ?: internalControlsVisible)
    fun setControlsVisible(visible: Boolean) {
        internalControlsVisible = visible
        onControlsVisibleChange?.invoke(visible)
    }
    val activity = remember(context) { context.findActivity() }
    val latestScreenOrientation by rememberUpdatedState(settings.screenOrientation)
    var playerOrientationOverridden by remember { mutableStateOf(false) }
    var showInfo by remember { mutableStateOf(false) }
    var showMoreMenu by remember { mutableStateOf(false) }
    var showDecodeMenu by remember { mutableStateOf(false) }
    var showSpeedMenu by remember { mutableStateOf(false) }
    var showAudioSheet by remember { mutableStateOf(false) }
    var showSleepDialog by remember { mutableStateOf(false) }
    var showDeleteDialog by remember { mutableStateOf(false) }
    var sleepInput by remember { mutableStateOf("30") }
    /** 实时信息叠加层（帧率/码率） */
    var showStats by remember(uri) { mutableStateOf(false) }
    var fps by remember(uri) { mutableFloatStateOf(0f) }
    var videoBps by remember(uri) { mutableIntStateOf(0) }
    var audioBps by remember(uri) { mutableIntStateOf(0) }
    /** 音频页：点中间图标在"音符"与"波形"之间切换 */
    var showWaveform by remember(uri) { mutableStateOf(false) }
    /** 从 Media3 Metadata 动态补全的拍摄机型 */
    var liveCameraModel by remember(uri) { mutableStateOf<String?>(null) }

    // 杜比视界 Profile 5 分治：有硬件 DV 解码器走 SurfaceView 硬解管线，否则走 HEVC + GLES IPTPQc2→sRGB 着色器
    var dv5RuntimeDetected by remember(uri) { mutableStateOf(false) }
    var forceDvGlFallback by remember(uri) { mutableStateOf(false) }
    val hwDvDecoder = remember(uri, info.video) {
        val v = info.video
        if (v != null && (v.isDolbyVisionProfile5 || v.mime.equals("video/dolby-vision", true))) {
            MediaCapability.findHardwareDolbyVisionDecoder(v.width, v.height, v.frameRate)
        } else null
    }
    val isDvProfile5 = (info.video?.isDolbyVisionProfile5 == true) || dv5RuntimeDetected
    val useHwDvPipeline = isDvProfile5 &&
        hwDvDecoder != null &&
        !forceDvGlFallback &&
        channelOverride != MediaCapability.Channel.SOFTWARE
    val useDvGlShader = isDvProfile5 && !useHwDvPipeline

    var dvViewRef by remember(uri) { mutableStateOf<DolbyVisionTextureView?>(null) }
    var playerViewRef by remember(uri) { mutableStateOf<VideoSurfaceContainer?>(null) }
    /** 2.2.0：单调累计画面内旋转角（0/90/180/270/360…），全格式兼容 60/120fps 丝滑动画旋转 */
    var userRotationDeg by remember(uri) { mutableIntStateOf(0) }
    val normalizedUserRotation = ((userRotationDeg % 360) + 360) % 360
    /** 2.2.0：全格式横竖屏切换瞬时帧快照与旋转弧过渡状态（仅旋转期临时合成，不触碰底层 SurfaceView 变换链） */
    var rotationSnapBmp by remember(uri) { mutableStateOf<android.graphics.Bitmap?>(null) }
    var rotationPending by remember(uri) { mutableStateOf(false) }
    var rotArcActive by remember(uri) { mutableStateOf(false) }
    val rotArcDeg = remember { Animatable(0f) }
    val rotArcScale = remember { Animatable(1f) }
    val rotArcAlpha = remember { Animatable(0f) }
    var subtitleLines by remember(uri) { mutableStateOf<List<String>>(emptyList()) }
    val inBackgroundRef = remember(uri) { booleanArrayOf(false) }
    // 记录最近一次实际绑定的 (player, surface)，避免控件显隐重组反复调用 setVideoSurface 引起解码器抖动
    val attachedDvPairRef = remember(uri) { arrayOfNulls<Any>(2) }
    var hasPlayerVideoSize by remember(uri) { mutableStateOf(false) }
    var dvVideoW by remember(uri) {
        val v = info.video
        val swapped = v != null && v.rotation % 180 != 0
        mutableIntStateOf(if (v == null) 0 else if (swapped) v.height else v.width)
    }
    var dvVideoH by remember(uri) {
        val v = info.video
        val swapped = v != null && v.rotation % 180 != 0
        mutableIntStateOf(if (v == null) 0 else if (swapped) v.width else v.height)
    }
    var dvPixelRatio by remember(uri) { mutableFloatStateOf(1f) }
    // MediaCodec 默认将容器旋转直接烘焙进 SurfaceTexture transformMatrix，
    // 仅当 ExoPlayer.onVideoSizeChanged 明确上报非零 unappliedRotationDegrees 时才额外旋转，严禁二次叠加容器 rotation。
    var dvUnappliedRot by remember(uri) { mutableIntStateOf(0) }
    var dvColorStd by remember(uri) { mutableIntStateOf(info.video?.colorStandard ?: 0) }
    var dvColorRange by remember(uri) { mutableIntStateOf(info.video?.colorRange ?: 0) }

    LaunchedEffect(isDvProfile5, useHwDvPipeline, useDvGlShader, hwDvDecoder) {
        if (isDvProfile5) {
            AppLog.i(
                "[Player] DV Profile 5：hwDv=${hwDvDecoder ?: "无"} " +
                    "useHwDvPipeline=$useHwDvPipeline useDvGlShader=$useDvGlShader"
            )
        }
    }

    var selectedAudio by remember { mutableStateOf<List<Int>>(emptyList()) }
    var extraVolume by remember { mutableFloatStateOf(0.7f) }
    var actualDecoder by remember { mutableStateOf<String?>(null) }
    /** 音频轨实际用的解码器（纯音频页的"硬件/软件解码"就靠它） */
    var actualAudioDecoder by remember { mutableStateOf<String?>(null) }
    /** 运行期从 ExoPlayer onTracksChanged 补充拿到的真实音/视频轨信息，彻底消除 MediaExtractor 漏轨或 audio/x-unknown */
    var liveAudioTracks by remember(uri) { mutableStateOf<List<com.agallary.av.media.TrackInfo>>(emptyList()) }
    var liveVideoTrack by remember(uri) { mutableStateOf<com.agallary.av.media.TrackInfo?>(null) }
    val effectiveInfo = remember(info, liveAudioTracks, liveVideoTrack) {
        MediaInfoTrackMerger.mergeLiveTracks(info, liveAudioTracks, liveVideoTrack)
    }
    var error by remember { mutableStateOf<String?>(null) }
    var tracksVersion by remember { mutableIntStateOf(0) }
    var sleepEndAt by remember { mutableStateOf<Long?>(null) }
    var sleepLeftSec by remember { mutableLongStateOf(0L) }
    var inPip by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val extraPlayers = remember { mutableStateListOf<ExoPlayer>() }

    // 帧计数（线程安全，VideoFrameMetadataListener 在渲染线程自增）与实时码率追踪器
    val frameCounter = remember(uri, rebuildKey) { java.util.concurrent.atomic.AtomicInteger(0) }
    val bitrateTracker = remember(uri, rebuildKey) { com.agallary.av.media.LiveBitrateTracker() }
    // 记录当前 ExoPlayer 构造时使用的通道与封装，后台 MediaProbe 补全后若判定通道变化（如 10-bit HEVC 需软解）再静默无缝切换
    val builtChannelRef = remember(uri) { arrayOf(decision.channel) }
    val builtFfRef = remember(uri) { booleanArrayOf(false) }

    // 需求 #6：跨 ExoPlayer 重建（杜比视界 P5 切着色器 / 10-bit HEVC 切软解 / FFmpeg 解封装切换）
    // 完整保留续播位置与最后已知进度，绝不在瞬态重建的 onDispose 里用 0ms 覆写持久记录。
    val activePlayerRef = remember(uri) { arrayOf<ExoPlayer?>(null) }
    val latestDurationRef = remember(uri) { longArrayOf(effectiveInfo.durationMs) }
    latestDurationRef[0] = durationMs.takeIf { it > 0L } ?: effectiveInfo.durationMs
    val latestCodecRef = remember(uri) {
        arrayOf(effectiveInfo.video?.mime ?: effectiveInfo.audioTracks.firstOrNull()?.mime ?: "unknown")
    }
    val currentCodecName = if (info.hasVideo) {
        VideoBadgeFormatter.formatTopBadge(effectiveInfo).ifBlank {
            effectiveInfo.video?.mime ?: effectiveInfo.audioTracks.firstOrNull()?.mime ?: "unknown"
        }
    } else {
        AudioFormatFormatter.formatTopBadge(
            info = effectiveInfo,
            liveAudioTracks = liveAudioTracks,
            displayName = displayName,
            subtitleName = null,
            isProvisional = isProvisional
        ).ifBlank { "AUDIO" }
    }
    latestCodecRef[0] = currentCodecName
    var resumeEvaluated by remember(uri) { mutableStateOf(false) }
    var lastKnownPositionMs by remember(uri) { mutableLongStateOf(0L) }
    var hasPlaybackOrSeekProgress by remember(uri) { mutableStateOf(false) }

    val player = remember(uri, rebuildKey, useDvGlShader) {
        builtChannelRef[0] = decision.channel
        bitrateTracker.reset()
        val mediaItem = buildMediaItem(uri, subtitleUri)
        val mainHandler = android.os.Handler(android.os.Looper.getMainLooper())
        val factory = com.agallary.av.media.LiveBitrateRenderersFactory(
            context = context,
            tracker = bitrateTracker,
            onVideoOutputColor = { std, range, w, h ->
                mainHandler.post {
                    dvColorStd = std
                    dvColorRange = range
                    // 仅在 Player.Listener.onVideoSizeChanged 尚未提供最终显示尺寸时兜底，严禁覆盖已旋转显示宽高
                    if (!hasPlayerVideoSize && dvVideoW == 0 && w > 0 && h > 0) {
                        dvVideoW = w
                        dvVideoH = h
                    }
                    dvViewRef?.updateColorParams(std, range)
                    if (!hasPlayerVideoSize && dvVideoW > 0 && dvVideoH > 0) {
                        dvViewRef?.updateVideoSize(dvVideoW, dvVideoH, dvUnappliedRot, dvPixelRatio)
                    }
                }
            }
        )
            .setExtensionRendererMode(DefaultRenderersFactory.EXTENSION_RENDERER_MODE_ON)
            .setEnableDecoderFallback(true)
            .setMediaCodecSelector(MediaCapability.BoundarySelector(decision))

        val extractorsFactory = com.agallary.av.media.MeteringExtractorsFactory(
            delegate = androidx.media3.extractor.DefaultExtractorsFactory(),
            tracker = bitrateTracker,
            rewriteDvProfile5ToHevc = useDvGlShader,
            onDvProfile5Detected = {
                mainHandler.post {
                    if (!dv5RuntimeDetected) {
                        dv5RuntimeDetected = true
                        if (hwDvDecoder == null) {
                            val curPos = runCatching { activePlayerRef[0]?.currentPosition?.coerceAtLeast(0L) ?: 0L }.getOrDefault(0L)
                            pendingSeek = com.agallary.av.data.ResumePolicy.resolveRebuildPosition(
                                currentPosMs = curPos,
                                pendingSeekMs = pendingSeek,
                                lastKnownPosMs = lastKnownPositionMs
                            )
                            rebuildKey++
                        }
                    }
                }
            }
        )
        val dataSourceFactory = androidx.media3.datasource.DefaultDataSource.Factory(context)
        val bufProfile = com.agallary.util.DevicePerfTier.localVideoBufferProfile(
            com.agallary.util.DevicePerfTier.isLowRam(context)
        )
        val loadControl = androidx.media3.exoplayer.DefaultLoadControl.Builder()
            .setBufferDurationsMs(
                bufProfile.minBufferMs,
                bufProfile.maxBufferMs,
                bufProfile.bufferForPlaybackMs,
                bufProfile.bufferForPlaybackAfterRebufferMs
            )
            .setPrioritizeTimeOverSizeThresholds(true)
            .build()

        val initialSeekPos = com.agallary.av.data.ResumePolicy.resolveRebuildPosition(
            currentPosMs = 0L,
            pendingSeekMs = pendingSeek,
            lastKnownPosMs = lastKnownPositionMs
        )
        ExoPlayer.Builder(context)
            .setLoadControl(loadControl)
            .setRenderersFactory(factory)
            .setMediaSourceFactory(
                androidx.media3.exoplayer.source.DefaultMediaSourceFactory(dataSourceFactory, extractorsFactory)
            )
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(C.USAGE_MEDIA)
                    .setContentType(if (info.hasVideo) C.AUDIO_CONTENT_TYPE_MOVIE else C.AUDIO_CONTENT_TYPE_MUSIC)
                    .build(),
                /* handleAudioFocus = */ true
            )
            .setHandleAudioBecomingNoisy(true)
            .build()
            .apply {
                activePlayerRef[0] = this
                // Media3 内置 DefaultExtractorsFactory 原生支持纯音频 Ogg（Vorbis/Opus）；
                // 仅在 libffdemux.so 可用时把 ASF(WMV) / MPEG-PS / Ogg 视频交给 FFmpeg 解封装，
                // 避免 x86_64 等无 libffdemux.so 的设备在 Loader 线程抛 UnsatisfiedLinkError 闪退。
                val ffContainer = hasFfmpegDemux && (
                    info.container.contains("ASF") ||
                        info.container.contains("MPEG-PS") ||
                        (info.container.contains("Ogg") && info.video != null)
                    )
                builtFfRef[0] = ffContainer
                if (ffContainer) {
                    runCatching {
                        val ff = io.github.anilbeesetti.nextlib.media3ext.ffdecoder.FfmpegMediaSourceFactory(
                            dataSourceFactory
                        )
                        setMediaSource(ff.createMediaSource(mediaItem))
                    }.onFailure {
                        AppLog.e("FFmpeg 解封装失败，回退默认：${it.message}")
                        setMediaItem(mediaItem)
                    }
                } else {
                    setMediaItem(mediaItem)
                }
                if (initialSeekPos > 0L) {
                    seekTo(initialSeekPos)
                    AppLog.i("[Resume] carry_over uri=$bookmarkUriStr codec=${latestCodecRef[0]} posMs=$initialSeekPos dvShader=$useDvGlShader")
                }
                repeatMode = AudioLoopLogic.toRepeatMode(audioLoopState.enabled, hasVideo = info.hasVideo)
                prepare()
                playWhenReady = playAfterRebuild
                var audioOverrideApplied = false
                addListener(object : Player.Listener {
                    override fun onIsPlayingChanged(playing: Boolean) {
                        isPlaying = playing
                        if (!playing && AudioLoopLogic.shouldStopBackgroundServiceOnNotPlaying(
                                inBackground = inBackgroundRef[0],
                                playWhenReady = playWhenReady,
                                playbackState = playbackState,
                                repeatMode = repeatMode
                            )
                        ) {
                            com.agallary.av.media.VideoBackgroundService.stop(context)
                        }
                        val pos = currentPosition.coerceAtLeast(0L)
                        positionState.longValue = pos
                        if (resumeEvaluated && pos > 0L) {
                            lastKnownPositionMs = pos
                            hasPlaybackOrSeekProgress = true
                        }
                    }

                    override fun onPositionDiscontinuity(
                        oldPosition: Player.PositionInfo,
                        newPosition: Player.PositionInfo,
                        reason: Int
                    ) {
                        val pos = newPosition.positionMs.coerceAtLeast(0L)
                        positionState.longValue = pos
                        if (reason == Player.DISCONTINUITY_REASON_AUTO_TRANSITION &&
                            repeatMode == Player.REPEAT_MODE_ONE &&
                            !info.hasVideo
                        ) {
                            AppLog.i(
                                "[AudioLoop] auto_repeat posMs=$pos inBackground=${inBackgroundRef[0]} uri=$bookmarkUriStr"
                            )
                            extraPlayers.forEach { runCatching { it.seekTo(pos) } }
                        }
                        if (resumeEvaluated && pos > 0L) {
                            lastKnownPositionMs = pos
                            hasPlaybackOrSeekProgress = true
                        }
                    }

                    override fun onRenderedFirstFrame() {
                        if (!firstFrameRendered) {
                            firstFrameRendered = true
                            val took = (android.os.SystemClock.elapsedRealtime() - openStart).coerceAtLeast(0L)
                            AppLog.i("[Player] first-frame took=${took}ms kind=VIDEO poster=${posterBitmap != null} name=$displayName")
                        }
                    }

                    override fun onVideoSizeChanged(videoSize: androidx.media3.common.VideoSize) {
                        if (videoSize.width > 0 && videoSize.height > 0) {
                            hasPlayerVideoSize = true
                            dvVideoW = videoSize.width
                            dvVideoH = videoSize.height
                            dvPixelRatio = videoSize.pixelWidthHeightRatio
                                .takeIf { it > 0f && it.isFinite() } ?: 1f
                            dvUnappliedRot = videoSize.unappliedRotationDegrees
                            dvViewRef?.updateVideoSize(
                                videoSize.width,
                                videoSize.height,
                                videoSize.unappliedRotationDegrees,
                                dvPixelRatio
                            )
                            AppLog.i(
                                "[DV] playerVideoSize=${videoSize.width}x${videoSize.height} " +
                                    "sar=${"%.3f".format(dvPixelRatio)} unappliedRot=${videoSize.unappliedRotationDegrees} " +
                                    "dvShader=$useDvGlShader hwDv=$useHwDvPipeline"
                            )
                        }
                    }

                    override fun onMetadata(metadata: androidx.media3.common.Metadata) {
                        var mk: String? = null
                        var md: String? = null
                        for (i in 0 until metadata.length()) {
                            val entry = metadata[i]
                            if (entry is androidx.media3.container.MdtaMetadataEntry &&
                                (entry.typeIndicator == androidx.media3.container.MdtaMetadataEntry.TYPE_INDICATOR_STRING ||
                                    entry.typeIndicator == 0)
                            ) {
                                val text = String(entry.value, Charsets.UTF_8)
                                when (entry.key.lowercase()) {
                                    "com.android.manufacturer", "com.apple.quicktime.make" -> mk = text
                                    "com.android.model", "com.apple.quicktime.model", "com.xiaomi.product.marketname" -> md = text
                                }
                            }
                        }
                        com.agallary.av.media.MediaProbe.mergeCameraModel(mk, md)?.let { merged ->
                            liveCameraModel = merged
                        }
                    }

                    override fun onPlaybackStateChanged(state: Int) {
                        if (state == Player.STATE_READY) {
                            durationMs = duration.coerceAtLeast(0L)
                            latestDurationRef[0] = durationMs
                        }
                        if (state == Player.STATE_ENDED) {
                            if (inBackgroundRef[0]) {
                                inBackgroundRef[0] = false
                                com.agallary.av.media.VideoBackgroundService.stop(context)
                            }
                            if (!suppressHistory) {
                                pendingSeek = 0L
                                lastKnownPositionMs = 0L
                                vm.forgetPosition(bookmarkUriStr)
                            }
                        }
                    }

                    override fun onTracksChanged(tracks: Tracks) {
                        tracksVersion++
                        // 2.1.0：从 ExoPlayer 实时轨道信息补齐音频/视频编码（解决 MKV/MP4/TS 电影音轨被平台 MediaExtractor 标成 unknown 的问题）
                        val flatAudios = AudioMix.flatten(tracks)
                        if (flatAudios.isNotEmpty()) {
                            val extractedAudios = flatAudios.map { ref ->
                                val f = ref.format
                                val rawMime = f.sampleMimeType.orEmpty()
                                val codecs = f.codecs.orEmpty()
                                val resolvedMime = if (MediaCapability.isUnknownMime(rawMime)) {
                                    MediaCapability.resolveMimeFromCodecTag(codecs) ?: rawMime
                                } else {
                                    rawMime
                                }
                                com.agallary.av.media.TrackInfo(
                                    isVideo = false,
                                    mime = resolvedMime,
                                    codecTag = codecs,
                                    bitrate = f.averageBitrate.takeIf { it > 0 } ?: 0,
                                    channels = f.channelCount.takeIf { it > 0 } ?: 0,
                                    sampleRate = f.sampleRate.takeIf { it > 0 } ?: 0,
                                    language = f.language,
                                    pcmEncoding = f.pcmEncoding
                                )
                            }
                            if (extractedAudios != liveAudioTracks) {
                                liveAudioTracks = extractedAudios
                            }
                        }
                        for (group in tracks.groups) {
                            if (group.type == C.TRACK_TYPE_VIDEO && group.length > 0) {
                                val f = group.getTrackFormat(0)
                                val vMime = f.sampleMimeType.orEmpty()
                                if (vMime.isNotBlank() && !MediaCapability.isUnknownMime(vMime)) {
                                    val candidate = com.agallary.av.media.TrackInfo(
                                        isVideo = true,
                                        mime = vMime,
                                        codecTag = f.codecs.orEmpty(),
                                        width = f.width.takeIf { it > 0 } ?: 0,
                                        height = f.height.takeIf { it > 0 } ?: 0,
                                        frameRate = f.frameRate.takeIf { it > 0f } ?: 0f,
                                        bitrate = f.averageBitrate.takeIf { it > 0 } ?: 0
                                    )
                                    if (candidate != liveVideoTrack) liveVideoTrack = candidate
                                    break
                                }
                            }
                        }
                        if (selectedAudio.isNotEmpty() && !audioOverrideApplied) {
                            val index = selectedAudio.first()
                            if (index < flatAudios.size) {
                                val (group, track) = flatAudios[index]
                                trackSelectionParameters = trackSelectionParameters
                                    .buildUpon()
                                    .clearOverridesOfType(C.TRACK_TYPE_AUDIO)
                                    .addOverride(TrackSelectionOverride(group.mediaTrackGroup, track))
                                    .build()
                                audioOverrideApplied = true
                            }
                        }
                    }

                    override fun onCues(cueGroup: CueGroup) {
                        val lines = cueGroup.cues.mapNotNull { cue ->
                            cue.text?.toString()?.trim()?.takeIf { it.isNotEmpty() }
                        }
                        if (lines != subtitleLines) subtitleLines = lines
                    }

                    override fun onPlayerError(e: PlaybackException) {
                        if (useHwDvPipeline && !forceDvGlFallback) {
                            AppLog.w("[Player] DV Profile 5 硬件管线失败，自动回落至 GLES IPTPQc2 着色器：${e.message}")
                            forceDvGlFallback = true
                            pendingSeek = com.agallary.av.data.ResumePolicy.resolveRebuildPosition(
                                currentPosMs = currentPosition.coerceAtLeast(0L),
                                pendingSeekMs = pendingSeek,
                                lastKnownPosMs = lastKnownPositionMs
                            )
                            playAfterRebuild = true
                            rebuildKey++
                            return
                        }
                        error = e.errorCodeName + "：" + (e.message ?: "")
                        AppLog.e("播放失败：${e.errorCodeName} ${e.message}")
                    }
                })
                addAnalyticsListener(object : AnalyticsListener {
                    override fun onVideoDecoderInitialized(
                        eventTime: AnalyticsListener.EventTime,
                        decoderName: String,
                        initializedTimestampMs: Long,
                        initializationDurationMs: Long
                    ) {
                        actualDecoder = decoderName
                        AppLog.i("实际视频解码器：$decoderName")
                    }

                    override fun onAudioDecoderInitialized(
                        eventTime: AnalyticsListener.EventTime,
                        decoderName: String,
                        initializedTimestampMs: Long,
                        initializationDurationMs: Long
                    ) {
                        actualAudioDecoder = decoderName
                        AppLog.i("实际音频解码器：$decoderName")
                    }
                })
            }
    }

    fun rebuild(channel: MediaCapability.Channel?, subtitle: Uri?, subtitleLabel: String?) {
        pendingSeek = com.agallary.av.data.ResumePolicy.resolveRebuildPosition(
            currentPosMs = player.currentPosition.coerceAtLeast(0L),
            pendingSeekMs = pendingSeek,
            lastKnownPosMs = lastKnownPositionMs
        )
        playAfterRebuild = player.isPlaying
        channelOverride = channel
        subtitleUri = subtitle
        subtitleName = subtitleLabel
        error = null
        actualDecoder = null
        rebuildKey++
    }

    // 需求 R4-4：后台 MediaProbe 完成后原地补全时长/色彩参数；仅当判定通道或 FFmpeg 容器与初始不同才无缝重建 ExoPlayer，绝不闪动 UI
    LaunchedEffect(info.durationMs) {
        if (info.durationMs > 0L && durationMs <= 0L) durationMs = info.durationMs
    }
    LaunchedEffect(info.video) {
        val v = info.video ?: return@LaunchedEffect
        if (!hasPlayerVideoSize && dvVideoW == 0 && v.width > 0 && v.height > 0) {
            val swapped = v.rotation % 180 != 0
            dvVideoW = if (swapped) v.height else v.width
            dvVideoH = if (swapped) v.width else v.height
        }
        if (v.colorStandard != 0) dvColorStd = v.colorStandard
        if (v.colorRange != 0) dvColorRange = v.colorRange
    }
    LaunchedEffect(isProvisional, decision.channel, info.container) {
        if (isProvisional) return@LaunchedEffect
        val nowFf = hasFfmpegDemux && (
            info.container.contains("ASF") ||
                info.container.contains("MPEG-PS") ||
                (info.container.contains("Ogg") && info.video != null)
            )
        val channelChanged = info.hasVideo && decision.channel != builtChannelRef[0]
        val ffChanged = nowFf != builtFfRef[0]
        if (channelChanged || ffChanged) {
            AppLog.i("[Player] 后台探测修正解码管线：channel=${builtChannelRef[0]}→${decision.channel} ff=${builtFfRef[0]}→$nowFf")
            pendingSeek = com.agallary.av.data.ResumePolicy.resolveRebuildPosition(
                currentPosMs = player.currentPosition.coerceAtLeast(0L),
                pendingSeekMs = pendingSeek,
                lastKnownPosMs = lastKnownPositionMs
            )
            playAfterRebuild = true
            error = null
            actualDecoder = null
            rebuildKey++
        }
    }

    LaunchedEffect(locked) {
        onLockedChange?.invoke(locked)
    }

    // 需求 #2：锁屏后短暂停留约 2.5s 自动淡出隐藏实现完全沉浸；点击画面重新唤出并重启倒计时
    LaunchedEffect(lockState.locked, lockState.lockPillVisible, lockState.revealGeneration) {
        if (!lockState.locked || !lockState.lockPillVisible) return@LaunchedEffect
        val gen = lockState.revealGeneration
        delay(PlayerLockLogic.LOCK_PILL_AUTO_HIDE_MS)
        val next = PlayerLockLogic.onAutoHideTimeout(lockState, gen)
        if (next != lockState) {
            lockState = next
            AppLog.i("[Player] lock_state locked=${next.locked} lockPillVisible=${next.lockPillVisible} reason=auto_hide")
        }
    }

    // 需求 #3：离开播放页时若切换过真横竖屏，自动恢复用户基线方向设置
    DisposableEffect(activity) {
        onDispose {
            val large = (activity?.resources?.configuration?.smallestScreenWidthDp ?: 0) >= 600
            val skipOrientationLock = android.os.Build.VERSION.SDK_INT >= 36 && large
            if (!skipOrientationLock && playerOrientationOverridden && activity != null) {
                val baseline = PlayerOrientationLogic.baselineOrientation(latestScreenOrientation)
                if (activity.requestedOrientation != baseline) {
                    activity.requestedOrientation = baseline
                }
                AppLog.i("[Player] rotate restore baseline=$baseline setting=$latestScreenOrientation")
            }
        }
    }

    // 仅在实时信息叠加层开启时挂接逐帧回调，常规播放期零每帧 Kotlin 回调开销
    DisposableEffect(player, showStats) {
        if (!showStats) return@DisposableEffect onDispose { }
        val listener = androidx.media3.exoplayer.video.VideoFrameMetadataListener { _, _, _, _ ->
            frameCounter.incrementAndGet()
        }
        player.setVideoFrameMetadataListener(listener)
        onDispose { player.clearVideoFrameMetadataListener(listener) }
    }

    val latestControlsVisible by rememberUpdatedState(controlsVisible)
    LaunchedEffect(player, controlsVisible) {
        if (controlsVisible) {
            positionState.longValue = player.currentPosition.coerceAtLeast(0L)
        }
    }
    LaunchedEffect(player, isPlaying) {
        if (latestControlsVisible) {
            positionState.longValue = player.currentPosition.coerceAtLeast(0L)
        }
        if (!isPlaying) return@LaunchedEffect
        var ticks = 0
        while (isPlaying) {
            delay(500)
            val pos = player.currentPosition.coerceAtLeast(0L)
            if (resumeEvaluated && pos > 0L) {
                lastKnownPositionMs = pos
                hasPlaybackOrSeekProgress = true
            }
            if (latestControlsVisible) {
                positionState.longValue = pos
            }
            // 每 5 秒落一次盘：即使进程被杀，也能从最近的进度续上（隐藏媒体不记录进度）
            if (++ticks % 10 == 0 && player.isPlaying && !suppressHistory && resumeEvaluated) {
                val dur = player.duration.coerceAtLeast(0L).takeIf { it > 0L } ?: latestDurationRef[0]
                vm.rememberPosition(bookmarkUriStr, pos, dur, latestCodecRef[0])
            }
        }
    }

    /**
     * 需求 #6：全视频类型（含杜比视界 Profile 5 / H.264 / H.265 / MKV / 短片）精准续播：
     * 直接等待 DataStore 首帧读取，不再盲等 300ms；把目标进度同步写入 pendingSeek/lastKnownPositionMs，
     * 即使后台 MediaProbe 触发 DV5/FFmpeg 重建 ExoPlayer，新播放器仍无缝继承该位置。
     */
    LaunchedEffect(uri) {
        if (suppressHistory) {
            resumeEvaluated = true
            return@LaunchedEffect
        }
        val (start, source) = vm.awaitResumeTarget(bookmarkUriStr)
        resumeEvaluated = true
        if (com.agallary.av.data.ResumePolicy.shouldRestore(start)) {
            pendingSeek = start
            lastKnownPositionMs = start
            positionState.longValue = start
            val p = activePlayerRef[0]
            if (p != null && abs(p.currentPosition - start) > 800L) {
                p.seekTo(start)
            }
            AppLog.i("[Resume] restore uri=$bookmarkUriStr codec=${latestCodecRef[0]} posMs=$start source=$source")
        } else {
            AppLog.i("[Resume] restore uri=$bookmarkUriStr codec=${latestCodecRef[0]} posMs=0 source=none")
        }
    }

    // 仅在真正离开当前媒体播放页时落盘并停止后台服务（绝不在内部 ExoPlayer 重建时误清空已存位置）
    DisposableEffect(uri) {
        onDispose {
            rotationSnapBmp?.let { bmp ->
                if (!bmp.isRecycled) runCatching { bmp.recycle() }
            }
            rotationSnapBmp = null
            inBackgroundRef[0] = false
            com.agallary.av.media.VideoBackgroundService.stop(context)
            if (!suppressHistory && resumeEvaluated) runCatching {
                val p = activePlayerRef[0]
                val curPos = p?.currentPosition?.coerceAtLeast(0L) ?: 0L
                val finalPos = if (curPos > 0L) curPos else lastKnownPositionMs
                if (hasPlaybackOrSeekProgress || finalPos > 0L) {
                    val finalDur = (p?.duration?.coerceAtLeast(0L) ?: 0L)
                        .takeIf { it > 0L } ?: latestDurationRef[0]
                    vm.rememberPosition(bookmarkUriStr, finalPos, finalDur, latestCodecRef[0])
                }
            }
        }
    }

    // 最近打开：视频/音频也要进历史（隐藏媒体不写历史）
    LaunchedEffect(uri) {
        if (suppressHistory) return@LaunchedEffect
        vm.rememberOpen(
            RecentItem(
                uri = bookmarkUriStr,
                displayName = displayName,
                width = info.video?.width ?: 0,
                height = info.video?.height ?: 0,
                sizeBytes = info.sizeBytes,
                timestamp = System.currentTimeMillis(),
                badge = info.video?.mime?.substringAfter('/')?.uppercase() ?: "音频"
            )
        )
    }

    // 实时信息：每 350ms 从 LiveBitrateTracker（1 秒 PTS 滑动窗口）读取真实瞬时视频/音频码率与实测帧率
    LaunchedEffect(showStats, player) {
        if (!showStats) return@LaunchedEffect
        var lastAt = android.os.SystemClock.elapsedRealtime()
        var lastCount = frameCounter.get()
        var lastMeasuredFps = 0f
        while (showStats) {
            delay(350)
            val now = android.os.SystemClock.elapsedRealtime()
            val dt = (now - lastAt).coerceAtLeast(1L)
            val curCount = frameCounter.get()
            val delta = curCount - lastCount
            val playing = runCatching { player.isPlaying }.getOrDefault(false)
            if (info.hasVideo) {
                val measured = if (delta > 0) delta * 1000f / dt else 0f
                val declared = (info.video?.frameRate ?: 0f).takeIf { it > 0f }
                    ?: (runCatching { player.videoFormat?.frameRate }.getOrNull() ?: 0f)
                val nominal = declared * player.playbackParameters.speed
                fps = when {
                    !playing -> 0f
                    measured > 0.5f -> measured.also { lastMeasuredFps = it }
                    lastMeasuredFps > 0.5f -> lastMeasuredFps
                    else -> nominal
                }
            }
            val posMs = runCatching { player.currentPosition.coerceAtLeast(0L) }.getOrDefault(0L)
            val liveV = bitrateTracker.currentVideoBps(posMs)
            val liveA = bitrateTracker.currentAudioBps(posMs)
            val fmtV = runCatching { player.videoFormat?.bitrate }.getOrNull() ?: 0
            val fmtA = runCatching { player.audioFormat?.bitrate }.getOrNull() ?: 0
            videoBps = when {
                liveV > 0 -> liveV
                fmtV > 0 -> fmtV
                else -> effectiveInfo.video?.bitrate ?: 0
            }
            audioBps = when {
                liveA > 0 -> liveA
                fmtA > 0 -> fmtA
                else -> effectiveInfo.audioTracks.firstOrNull()?.bitrate ?: 0
            }
            if (playing) {
                AppLog.i("[HUD] live source=player fps=%.1f vBitrate=%d aBitrate=%d".format(fps, videoBps, audioBps))
            }
            lastAt = now
            lastCount = curCount
        }
    }

    DisposableEffect(context) {
        val activity = context as? androidx.activity.ComponentActivity
        inPip = activity?.isInPictureInPictureMode == true
        val listener = androidx.core.util.Consumer<androidx.core.app.PictureInPictureModeChangedInfo> { pipInfo ->
            inPip = pipInfo.isInPictureInPictureMode
        }
        activity?.addOnPictureInPictureModeChangedListener(listener)
        onDispose {
            activity?.removeOnPictureInPictureModeChangedListener(listener)
        }
    }

    LaunchedEffect(sleepEndAt) {
        val end = sleepEndAt ?: return@LaunchedEffect
        while (true) {
            val left = end - System.currentTimeMillis()
            sleepLeftSec = (left / 1000).coerceAtLeast(0)
            if (left <= 0) {
                player.pause()
                onExitApp()
                break
            }
            delay(1000)
        }
    }

    // 2.4.0 (#20)：纯音频默认始终支持切后台与息屏持续播放（不受视频「后台播放」设置关闭影响），仅手动暂停/退出/播完停止
    val effectiveBackgroundPlay = !info.hasVideo || backgroundVideoPlay

    LaunchedEffect(player, audioLoopEnabled, info.hasVideo) {
        val targetRepeatMode = AudioLoopLogic.toRepeatMode(audioLoopEnabled, hasVideo = info.hasVideo)
        val modeName = AudioLoopLogic.repeatModeName(targetRepeatMode)
        if (player.repeatMode != targetRepeatMode) {
            player.repeatMode = targetRepeatMode
        }
        extraPlayers.forEach { runCatching { it.repeatMode = targetRepeatMode } }
        if (!info.hasVideo) {
            AppLog.i(
                "[AudioLoop] applied repeatMode=$modeName enabled=$audioLoopEnabled " +
                    "player=${System.identityHashCode(player)} uri=$bookmarkUriStr"
            )
        }
    }

    LaunchedEffect(player, effectiveBackgroundPlay) {
        val wakeMode = if (PlayerBackgroundLogic.shouldUseWakeLock(effectiveBackgroundPlay)) {
            C.WAKE_MODE_LOCAL
        } else {
            C.WAKE_MODE_NONE
        }
        runCatching { player.setWakeMode(wakeMode) }
    }

    DisposableEffect(player) {
        val token = System.identityHashCode(player)
        val mainHandler = android.os.Handler(android.os.Looper.getMainLooper())
        com.agallary.av.media.VideoBackgroundBridge.register(
            token = token,
            onPause = {
                mainHandler.post {
                    runCatching { player.pause() }
                    extraPlayers.forEach { runCatching { it.pause() } }
                    com.agallary.av.media.VideoBackgroundService.stop(context)
                }
            },
            onStop = {
                mainHandler.post {
                    inBackgroundRef[0] = false
                    runCatching { player.pause() }
                    extraPlayers.forEach { runCatching { it.pause() } }
                    com.agallary.av.media.VideoBackgroundService.stop(context)
                }
            }
        )
        onDispose {
            com.agallary.av.media.VideoBackgroundBridge.unregister(token)
            com.agallary.av.media.VideoBackgroundService.stop(context)
            player.release()
        }
    }

    val extraSelectionKey = selectedAudio.drop(1).take(2).joinToString(",")
    DisposableEffect(player, extraSelectionKey) {
        val created = ArrayList<ExoPlayer>()
        val extras = selectedAudio.drop(1).take(2)
        extras.forEachIndexed { offset, flatIndex ->
            runCatching {
                val extra = AudioMix.buildExtraPlayer(
                    context = context,
                    mediaItem = buildMediaItem(uri, null),
                    decision = decision,
                    targetIndex = flatIndex,
                    startPosition = player.currentPosition,
                    startPlaying = player.isPlaying,
                    volume = extraVolume
                ).apply {
                    repeatMode = AudioLoopLogic.toRepeatMode(audioLoopEnabled, hasVideo = info.hasVideo)
                }
                created.add(extra)
            }.onFailure { AppLog.w("附加音轨 ${offset + 1} 启动失败：${it.message}") }
        }
        extraPlayers.clear()
        extraPlayers.addAll(created)
        if (created.isNotEmpty()) {
            AppLog.i("合并播放：主轨 + ${created.size} 条附加音轨（共 ${created.size + 1} 路同时输出）")
        }
        onDispose {
            extraPlayers.clear()
            created.forEach { runCatching { it.release() } }
        }
    }

    LaunchedEffect(isPlaying, extraSelectionKey) {
        extraPlayers.forEach { runCatching { if (it.isPlaying != isPlaying) { if (isPlaying) it.play() else it.pause() } } }
    }

    LaunchedEffect(player, extraSelectionKey) {
        while (true) {
            delay(1200)
            extraPlayers.forEach { extra ->
                runCatching {
                    extra.volume = extraVolume
                    if (extra.isPlaying != player.isPlaying) {
                        if (player.isPlaying) extra.play() else extra.pause()
                    }
                    extra.setPlaybackSpeed(player.playbackParameters.speed)
                    if (extra.repeatMode != player.repeatMode) {
                        extra.repeatMode = player.repeatMode
                    }
                    val drift = player.currentPosition - extra.currentPosition
                    if (abs(drift) > 300) extra.seekTo(player.currentPosition)
                }
            }
        }
    }

    val latestEffectiveBackgroundPlay by rememberUpdatedState(effectiveBackgroundPlay)
    val latestInPip by rememberUpdatedState(inPip)
    val latestDisplayName by rememberUpdatedState(displayName)
    val latestUseDvGlShader by rememberUpdatedState(useDvGlShader)
    val latestHasVideo by rememberUpdatedState(info.hasVideo)
    val latestAudioLoopEnabled by rememberUpdatedState(audioLoopEnabled)

    DisposableEffect(lifecycleOwner, player) {
        val observer = LifecycleEventObserver { _, event ->
            val p = activePlayerRef[0] ?: player
            when (event) {
                Lifecycle.Event.ON_PAUSE -> {
                    val playingNow = runCatching {
                        p.isPlaying || (p.playWhenReady && p.playbackState == Player.STATE_BUFFERING)
                    }.getOrDefault(false)
                    val isConfigChange = activity?.isChangingConfigurations == true
                    if (PlayerBackgroundLogic.shouldStartForegroundService(
                            backgroundVideoPlay = latestEffectiveBackgroundPlay,
                            isPlaying = playingNow,
                            isChangingConfigurations = isConfigChange,
                            inPip = latestInPip
                        )
                    ) {
                        // 在 ON_PAUSE（仍处于前台/顶层窗口态）抢先拉起 mediaPlayback 前台服务，避免 Android 14/15 后台拉起受限
                        com.agallary.av.media.VideoBackgroundService.start(
                            context = context,
                            title = latestDisplayName,
                            isAudio = !latestHasVideo,
                            isLooping = !latestHasVideo && latestAudioLoopEnabled
                        )
                    }
                }

                Lifecycle.Event.ON_STOP -> {
                    if (!suppressHistory && resumeEvaluated) {
                        val curPos = runCatching { p.currentPosition.coerceAtLeast(0L) }.getOrDefault(0L)
                        val finalPos = if (curPos > 0L) curPos else lastKnownPositionMs
                        if (hasPlaybackOrSeekProgress || finalPos > 0L) {
                            val finalDur = runCatching { p.duration.coerceAtLeast(0L) }.getOrDefault(0L)
                                .takeIf { it > 0L } ?: latestDurationRef[0]
                            vm.rememberPosition(bookmarkUriStr, finalPos, finalDur, latestCodecRef[0])
                        }
                    }
                    val playingNow = runCatching {
                        p.isPlaying || (p.playWhenReady && p.playbackState == Player.STATE_BUFFERING)
                    }.getOrDefault(false)
                    val posMs = runCatching { p.currentPosition.coerceAtLeast(0L) }.getOrDefault(0L)
                    val curRepeatMode = runCatching { p.repeatMode }.getOrDefault(Player.REPEAT_MODE_OFF)
                    val keepPlaying = PlayerBackgroundLogic.shouldKeepPlayingOnStop(
                        backgroundVideoPlay = latestEffectiveBackgroundPlay,
                        isPlaying = playingNow,
                        inPip = latestInPip
                    )
                    AppLog.i(
                        "[Player] lifecycle_stop bgPlay=$latestEffectiveBackgroundPlay isPlaying=$playingNow " +
                            "posMs=$posMs hasVideo=$latestHasVideo dvShader=$latestUseDvGlShader " +
                            "repeatMode=${AudioLoopLogic.repeatModeName(curRepeatMode)} " +
                            "action=${if (keepPlaying) "keep_playing" else "pause"}"
                    )
                    if (keepPlaying) {
                        inBackgroundRef[0] = true
                        if (!latestHasVideo) {
                            AppLog.i(
                                "[AudioLoop] bg_keep_playing repeatMode=${AudioLoopLogic.repeatModeName(curRepeatMode)} " +
                                    "enabled=$latestAudioLoopEnabled posMs=$posMs uri=$bookmarkUriStr"
                            )
                        }
                        if (PlayerBackgroundLogic.shouldStartForegroundService(
                                backgroundVideoPlay = latestEffectiveBackgroundPlay,
                                isPlaying = playingNow,
                                isChangingConfigurations = activity?.isChangingConfigurations == true,
                                inPip = latestInPip
                            )
                        ) {
                            com.agallary.av.media.VideoBackgroundService.start(
                                context = context,
                                title = latestDisplayName,
                                isAudio = !latestHasVideo,
                                isLooping = !latestHasVideo && latestAudioLoopEnabled
                            )
                        }
                        if (PlayerBackgroundLogic.shouldDetachVideoSurfaceOnBackground(
                                hasVideo = latestHasVideo,
                                keepPlayingInBackground = keepPlaying,
                                inPip = latestInPip
                            )
                        ) {
                            // 主动分离视频 Surface，防止息屏/退后台后 SurfaceTexture / DV GLES 停止消费导致 MediaCodec 阻塞
                            if (latestUseDvGlShader) {
                                attachedDvPairRef[0] = null
                                attachedDvPairRef[1] = null
                                runCatching { p.clearVideoSurface() }
                                AppLog.i("[Player] bg_surface_detach kind=DV_SHADER posMs=$posMs")
                            } else {
                                runCatching { playerViewRef?.player = null }
                                runCatching { p.clearVideoSurface() }
                                AppLog.i("[Player] bg_surface_detach kind=PLAYER_VIEW posMs=$posMs")
                            }
                        }
                    } else {
                        inBackgroundRef[0] = false
                        com.agallary.av.media.VideoBackgroundService.stop(context)
                        runCatching { p.pause() }
                        extraPlayers.forEach { runCatching { it.pause() } }
                    }
                }

                Lifecycle.Event.ON_START -> {
                    val wasBg = inBackgroundRef[0]
                    val playingNow = runCatching { p.isPlaying }.getOrDefault(false)
                    val posMs = runCatching { p.currentPosition.coerceAtLeast(0L) }.getOrDefault(0L)
                    AppLog.i(
                        "[Player] lifecycle_start bgPlay=$latestEffectiveBackgroundPlay isPlaying=$playingNow " +
                            "posMs=$posMs wasBg=$wasBg hasVideo=$latestHasVideo dvShader=$latestUseDvGlShader"
                    )
                    if (wasBg) {
                        inBackgroundRef[0] = false
                        com.agallary.av.media.VideoBackgroundService.stop(context)
                        positionState.longValue = posMs
                        if (info.hasVideo) {
                            if (latestUseDvGlShader) {
                                val surf = dvViewRef?.currentDecoderSurface()
                                if (surf != null) {
                                    attachedDvPairRef[0] = p
                                    attachedDvPairRef[1] = surf
                                    runCatching { p.setVideoSurface(surf) }
                                    AppLog.i("[Player] bg_surface_reattach kind=DV_SHADER immediate=true posMs=$posMs")
                                } else {
                                    AppLog.i("[Player] bg_surface_reattach kind=DV_SHADER immediate=false awaiting_surface posMs=$posMs")
                                }
                            } else {
                                playerViewRef?.let { pv ->
                                    if (pv.player !== p) pv.player = p
                                }
                                AppLog.i("[Player] bg_surface_reattach kind=PLAYER_VIEW posMs=$posMs")
                            }
                        }
                    }
                }

                Lifecycle.Event.ON_RESUME -> {
                    com.agallary.av.media.VideoBackgroundService.stop(context)
                }

                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    val isMediaStore = uri.authority == android.provider.MediaStore.AUTHORITY
    val mediaTrashLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.StartIntentSenderForResult()
    ) { result ->
        AppLog.i("[Player] 删除确认返回 resultCode=${result.resultCode}")
        if (result.resultCode == Activity.RESULT_OK) {
            scope.launch {
                val ok = android.os.Build.VERSION.SDK_INT >= 30 ||
                    kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                        runCatching { context.contentResolver.delete(uri, null, null) > 0 }.getOrDefault(false)
                    }
                if (ok) {
                    runCatching { player.pause() }
                    extraPlayers.forEach { runCatching { it.pause() } }
                    com.agallary.av.media.VideoBackgroundService.stop(context)
                    vm.removeRecent(uri.toString())
                    vm.removeBookmark(bookmarkUriStr)
                    vm.forgetPosition(bookmarkUriStr)
                    android.widget.Toast.makeText(
                        context,
                        context.getString(
                            if (permanentDelete || android.os.Build.VERSION.SDK_INT < 30) {
                                com.agallary.R.string.media_deleted_permanent
                            } else {
                                com.agallary.R.string.media_moved_to_trash
                            }
                        ),
                        android.widget.Toast.LENGTH_SHORT
                    ).show()
                    onDeletedItem?.invoke()
                    onBack()
                } else {
                    android.widget.Toast.makeText(
                        context,
                        context.getString(com.agallary.R.string.media_delete_failed),
                        android.widget.Toast.LENGTH_SHORT
                    ).show()
                }
            }
        }
    }

    fun deleteMediaNow() {
        if (!isMediaStore) {
            scope.launch {
                val result = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                    deletePlayerDocument(context, uri)
                }
                if (result.isSuccess) {
                    runCatching { player.pause() }
                    extraPlayers.forEach { runCatching { it.pause() } }
                    com.agallary.av.media.VideoBackgroundService.stop(context)
                    vm.removeRecent(uri.toString())
                    vm.removeBookmark(bookmarkUriStr)
                    vm.forgetPosition(bookmarkUriStr)
                    android.widget.Toast.makeText(
                        context,
                        context.getString(com.agallary.R.string.media_deleted),
                        android.widget.Toast.LENGTH_SHORT
                    ).show()
                    onDeletedItem?.invoke()
                    onBack()
                } else {
                    android.widget.Toast.makeText(
                        context,
                        "${context.getString(com.agallary.R.string.media_delete_failed)}：${result.exceptionOrNull()?.message ?: ""}",
                        android.widget.Toast.LENGTH_SHORT
                    ).show()
                }
            }
            return
        }
        scope.launch {
            val sender = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                playerMediaStoreDeleteSender(context, uri, isVideo = info.hasVideo, permanent = permanentDelete)
            }
            sender.onSuccess { s ->
                if (s == null) {
                    runCatching { player.pause() }
                    extraPlayers.forEach { runCatching { it.pause() } }
                    com.agallary.av.media.VideoBackgroundService.stop(context)
                    vm.removeRecent(uri.toString())
                    vm.removeBookmark(bookmarkUriStr)
                    vm.forgetPosition(bookmarkUriStr)
                    android.widget.Toast.makeText(
                        context,
                        context.getString(com.agallary.R.string.media_deleted),
                        android.widget.Toast.LENGTH_SHORT
                    ).show()
                    onDeletedItem?.invoke()
                    onBack()
                } else {
                    runCatching {
                        mediaTrashLauncher.launch(androidx.activity.result.IntentSenderRequest.Builder(s).build())
                    }.onFailure {
                        android.widget.Toast.makeText(
                            context,
                            "${context.getString(com.agallary.R.string.media_delete_failed)}：${it.message}",
                            android.widget.Toast.LENGTH_SHORT
                        ).show()
                    }
                }
            }.onFailure {
                android.widget.Toast.makeText(
                    context,
                    "${context.getString(com.agallary.R.string.media_delete_failed)}：${it.message ?: ""}",
                    android.widget.Toast.LENGTH_SHORT
                ).show()
            }
        }
    }

    val subtitlePicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { picked ->
        if (picked == null) return@rememberLauncherForActivityResult
        runCatching {
            context.contentResolver.takePersistableUriPermission(
                picked, android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION
            )
        }
        val label = com.agallary.av.media.MediaProbe.displayName(context, picked)
        rebuild(channelOverride, picked, label)
    }

    val configuration = LocalConfiguration.current
    val formFactor = rememberUiFormFactor()
    val isLargeScreen = formFactor.isTablet || configuration.smallestScreenWidthDp >= 600
    val isLandscape = formFactor.isLandscape
    val isAudioOnly = !info.hasVideo
    val glassSpec = LocalGlass.current
    val reduceMotion = glassSpec.reduceMotion
    val hostView = LocalView.current
    // 需求 #17：视频横竖屏播放期间同时持有 Window FLAG_KEEP_SCREEN_ON 与 View keepScreenOn，暂停/退出立即释放
    val keepScreenOn = PlayerKeepScreenOnLogic.shouldKeepScreenOn(
        hasVideo = info.hasVideo,
        isPlaying = isPlaying,
        inPip = inPip
    )
    DisposableEffect(activity, hostView, keepScreenOn) {
        hostView.keepScreenOn = keepScreenOn
        val win = activity?.window
        if (win != null) {
            if (keepScreenOn) {
                win.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            } else {
                win.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            }
        }
        AppLog.i("[Player] keepScreenOn=$keepScreenOn hasVideo=${info.hasVideo} isPlaying=$isPlaying isLandscape=$isLandscape")
        onDispose {
            hostView.keepScreenOn = false
            activity?.window?.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }
    }
    // 需求 #4 & 2.2.0：横竖屏切换时配合 Window ROTATION_ANIMATION_ROTATE，在临时帧快照覆盖层上
    // 播放 320ms 非线性旋转弧（±90°→0°）+ 自适应缩放，新方向底图就绪后 80ms 淡出，全格式零黑闪零抽动
    val orientationSettle = remember { Animatable(1f) }
    var lastOrientationFlag by remember { mutableStateOf(isLandscape) }
    LaunchedEffect(isLandscape) {
        if (isLandscape != lastOrientationFlag) {
            lastOrientationFlag = isLandscape
            rotationPending = false
            val snap = rotationSnapBmp
            if (!reduceMotion) {
                coroutineScope {
                    launch {
                        orientationSettle.snapTo(0f)
                        orientationSettle.animateTo(1f, Motion.smooth(Motion.SHORT))
                    }
                    if (snap != null && !snap.isRecycled) {
                        launch {
                            rotArcActive = true
                            val startDeg = if (isLandscape) -90f else 90f
                            val shortDp = minOf(configuration.screenWidthDp, configuration.screenHeightDp).coerceAtLeast(1)
                            val longDp = maxOf(configuration.screenWidthDp, configuration.screenHeightDp).coerceAtLeast(1)
                            val startScale = (shortDp.toFloat() / longDp.toFloat()).coerceIn(0.58f, 0.90f)
                            rotArcDeg.snapTo(startDeg)
                            rotArcScale.snapTo(startScale)
                            rotArcAlpha.snapTo(1f)
                            coroutineScope {
                                launch { rotArcDeg.animateTo(0f, Motion.smooth(Motion.SHORT)) }
                                launch { rotArcScale.animateTo(1f, Motion.smooth(Motion.SHORT)) }
                            }
                            rotArcAlpha.animateTo(0f, tween(durationMillis = 80))
                            rotArcActive = false
                            if (rotationSnapBmp === snap) {
                                rotationSnapBmp = null
                            }
                            if (!snap.isRecycled) runCatching { snap.recycle() }
                        }
                    }
                }
            } else {
                orientationSettle.snapTo(1f)
                if (snap != null) {
                    if (rotationSnapBmp === snap) rotationSnapBmp = null
                    if (!snap.isRecycled) runCatching { snap.recycle() }
                }
            }
        }
    }
    // 紧凑手机横屏全沉浸；平板横屏/竖屏在控件可见时保留系统栏，隐藏控件或锁屏时沉浸全屏；纯音频仅紧凑手机横屏隐藏状态栏
    if (isAudioOnly) {
        ImmersiveMode(enabled = formFactor.hideAudioStatusBar, types = WindowInsetsCompat.Type.statusBars())
    } else {
        ImmersiveMode(enabled = locked || !controlsVisible || formFactor.hideVideoBarsWhenChromeVisible)
    }

    val bookmarked = bookmarks.any { it.uri == bookmarkUriStr }

    val density = LocalDensity.current
    val layoutDirection = LocalLayoutDirection.current
    val cutoutInsets = WindowInsets.displayCutout
    val sysBarInsets = WindowInsets.systemBars
    val physCutoutTop = with(density) { cutoutInsets.getTop(density).toDp() }
    val physCutoutBottom = with(density) { cutoutInsets.getBottom(density).toDp() }
    val physCutoutLeft = with(density) { cutoutInsets.getLeft(density, layoutDirection).toDp() }
    val physCutoutRight = with(density) { cutoutInsets.getRight(density, layoutDirection).toDp() }
    val physSysTop = with(density) { sysBarInsets.getTop(density).toDp() }
    val physSysBottom = with(density) { sysBarInsets.getBottom(density).toDp() }
    val physSysLeft = with(density) { sysBarInsets.getLeft(density, layoutDirection).toDp() }
    val physSysRight = with(density) { sysBarInsets.getRight(density, layoutDirection).toDp() }

    // 真实 Activity 方向下系统自动提供当前方向的刘海/系统栏安全边距，
    // 外层画布与顶/底栏背景铺满全屏（含刘海），仅内部控件避开安全区。
    val hideTopBar = if (isAudioOnly) {
        formFactor.hideAudioStatusBar
    } else {
        formFactor.hideVideoBarsWhenChromeVisible || locked
    }
    val hideBottomBar = !isAudioOnly && (formFactor.hideVideoBarsWhenChromeVisible || locked)
    val barTopInset = if (hideTopBar) physCutoutTop else maxOf(physSysTop, physCutoutTop)
    val barBottomInset = if (hideBottomBar) physCutoutBottom else maxOf(physSysBottom, physCutoutBottom)
    val barStartInset = maxOf(physCutoutLeft, if (isLandscape) physSysLeft else 0.dp)
    val barEndInset = maxOf(physCutoutRight, if (isLandscape) physSysRight else 0.dp)

    LaunchedEffect(formFactor.mode, configuration.screenWidthDp, configuration.screenHeightDp) {
        AppLog.i(
            "[Player] 布局 mode=${formFactor.mode.name} landscape=$isLandscape screen=${configuration.screenWidthDp}x${configuration.screenHeightDp}dp " +
                "cutout=(${physCutoutLeft.value.toInt()},${physCutoutTop.value.toInt()},${physCutoutRight.value.toInt()},${physCutoutBottom.value.toInt()}) " +
                "dvShader=$useDvGlShader hwDv=$useHwDvPipeline"
        )
    }

    LaunchedEffect(showMoreMenu, showDecodeMenu, showSpeedMenu, showInfo, showAudioSheet, showSleepDialog) {
        val activeMenu = when {
            showMoreMenu -> "more"
            showDecodeMenu -> "decode"
            showSpeedMenu -> "speed"
            showInfo -> "media_info"
            showAudioSheet -> "audio_tracks"
            showSleepDialog -> "sleep_timer"
            else -> null
        }
        if (activeMenu != null) {
            AppLog.i(
                "[Player] popupOrientation menu=$activeMenu isLandscape=$isLandscape " +
                    "screen=${configuration.screenWidthDp}x${configuration.screenHeightDp}dp"
            )
        }
    }

    // 需求 #1（1.7.0）& 2.4.1（#3）& 2.4.2（#2 防闪屏）：
    // - 除杜比视界 Profile 5 软解着色器外，所有 SDR / HDR10 / HDR10+ / HLG / 硬件 DV 视频从第 0 帧起一律稳定挂载
    //   单个 `SurfaceView`（2.4.1 已用 PixelCopy StackBlur 实现全格式实时真毛玻璃，不再为 SDR 挂载 TextureView），
    //   彻底消灭后台 MediaProbe 返回后 `TextureView -> SurfaceView` 销毁重建引起的剧烈黑/白闪屏（recreations=0）！
    // - 首帧渲染并经 1 帧 vsync 确认上屏（firstFrameLatched）前始终由全黑+封面幕布覆盖，彻底杜绝 SurfaceView 首帧打穿闪烁；
    // - 纯音频舞台为纯 Compose 绘制，继续走原生 Haze 实时模糊。
    val isHdrOrDvVideo = info.hasVideo && (isDvProfile5 || info.video?.hdr == true || info.video?.dolbyVision == true)
    val surfaceChannel = PlayerOpenPolicy.resolveSurfaceChannel(info.hasVideo, useDvGlShader)
    val useSurfaceView = surfaceChannel == PlayerOpenPolicy.SurfaceChannel.SURFACE_VIEW
    val canLiveBlurMedia = !info.hasVideo && glassSpec.isGlass && glassSpec.blurActive

    LaunchedEffect(uri, firstFrameRendered) {
        if (!info.hasVideo || !firstFrameRendered || firstFrameLatched) return@LaunchedEffect
        // 等待 1 帧 vsync 确保首帧已在 SurfaceFlinger 完成 latch，再柔和揭开全黑+封面幕布，杜绝黑闪/白闪
        withFrameNanos { }
        firstFrameLatched = true
        val took = (android.os.SystemClock.elapsedRealtime() - openStart).coerceAtLeast(0L)
        val created = surfaceCreationCount.intValue
        val mode = when {
            useDvGlShader -> "DV_GL_SHADER"
            isHdrOrDvVideo -> "SurfaceView(HDR)"
            else -> "SurfaceView(SDR)"
        }
        AppLog.i(
            "[PlayerOpen] mode=$mode surfaceCreated=$created firstFrameMs=$took " +
                "recreations=${(created - 1).coerceAtLeast(0)} poster=${posterBitmap != null} name=$displayName"
        )
    }
    val useVideoGlassBackdrop = info.hasVideo && glassSpec.isLiveBlurStyle && !inPip
    val hasModalOverVideo = showInfo || showAudioSheet || showDeleteDialog || showSleepDialog
    val controlsOrOverlayVisible = (!locked && controlsVisible) ||
        (locked && lockPillVisible) ||
        showMoreMenu || showDecodeMenu || showSpeedMenu || hasModalOverVideo
    val needVideoGlassSampling = PlayerGlassBackdrop.shouldSampleBackdrop(
        hasVideo = info.hasVideo,
        isLiveBlurStyle = glassSpec.isLiveBlurStyle,
        inPip = inPip,
        controlsOrOverlayVisible = controlsOrOverlayVisible
    )
    val videoBackdropState = remember(uri) { PlayerBackdropState() }
    var backdropRefreshToken by remember(uri) { mutableIntStateOf(0) }
    val copyScratchRef = remember(uri) { arrayOf<android.graphics.Bitmap?>(null) }

    DisposableEffect(uri) {
        onDispose {
            copyScratchRef[0]?.let { bmp ->
                if (!bmp.isRecycled) runCatching { bmp.recycle() }
            }
            copyScratchRef[0] = null
            videoBackdropState.image = null
        }
    }

    LaunchedEffect(useVideoGlassBackdrop) {
        if (!useVideoGlassBackdrop) {
            videoBackdropState.image = null
        }
    }

    LaunchedEffect(
        needVideoGlassSampling,
        isPlaying,
        useDvGlShader,
        useSurfaceView,
        isHdrOrDvVideo,
        firstFrameRendered,
        isLandscape,
        normalizedUserRotation,
        backdropRefreshToken
    ) {
        if (!needVideoGlassSampling) return@LaunchedEffect
        val blurPixelsRef = arrayOf<IntArray?>(null)
        val blurScratchRef = arrayOf<IntArray?>(null)

        // 首帧未到达（或极少数 DRM 流暂无法 PixelCopy）时，先用已有封面缩略图种下首张模糊底图，杜绝首帧生硬黑底
        if (videoBackdropState.image == null) {
            val poster = posterBitmap
            if (poster != null && !poster.isRecycled && poster.width > 0 && poster.height > 0) {
                val seeded = withContext(Dispatchers.Default) {
                    runCatching {
                        val (sw, sh) = PlayerGlassBackdrop.computeMicroFrameSize(poster.width, poster.height, 160)
                        val scaled = android.graphics.Bitmap.createScaledBitmap(poster, sw, sh, true)
                        val count = sw * sh
                        val px = IntArray(count)
                        scaled.getPixels(px, 0, sw, 0, 0, sw, sh)
                        if (scaled !== poster) scaled.recycle()
                        PlayerGlassBackdrop.stackBlurPixels(px, sw, sh, radius = 6, passes = 2)
                        android.graphics.Bitmap.createBitmap(px, sw, sh, android.graphics.Bitmap.Config.ARGB_8888)
                            .asImageBitmap()
                    }.getOrNull()
                }
                if (seeded != null && videoBackdropState.image == null) {
                    videoBackdropState.image = seeded
                    videoBackdropState.isFullRootBackdrop = false
                }
            }
        }

        var loggedSignature = ""
        while (isActive) {
            if (!firstFrameRendered) {
                delay(60L)
                continue
            }
            val rawFrame: android.graphics.Bitmap?
            val videoBounds: android.graphics.RectF
            val fullRoot: Boolean
            val modeLabel: String

            if (useDvGlShader) {
                val dv = dvViewRef
                rawFrame = dv?.captureMicroFrame(maxSide = 160, reuseTarget = copyScratchRef[0])
                videoBounds = dv?.activeVideoBoundsInView() ?: android.graphics.RectF()
                fullRoot = true
                modeLabel = "DolbyVisionTextureView(DV5)"
            } else {
                val pv = playerViewRef
                rawFrame = pv?.captureMicroFrame(maxSide = 160, timeoutMs = 60L, reuseTarget = copyScratchRef[0])
                videoBounds = pv?.activeVideoBoundsInContainer() ?: android.graphics.RectF()
                fullRoot = false
                val baseMode = pv?.activeCaptureModeLabel() ?: if (useSurfaceView) "SurfaceView" else "TextureView"
                modeLabel = if (isHdrOrDvVideo) "$baseMode(HDR)" else "$baseMode(SDR)"
            }

            if (rawFrame != null && !rawFrame.isRecycled && rawFrame.width > 0 && rawFrame.height > 0) {
                if (rawFrame !== copyScratchRef[0] && rawFrame.isMutable && rawFrame.config == android.graphics.Bitmap.Config.ARGB_8888) {
                    val prev = copyScratchRef[0]
                    copyScratchRef[0] = rawFrame
                    if (prev != null && !prev.isRecycled) runCatching { prev.recycle() }
                }
                val w = rawFrame.width
                val h = rawFrame.height
                val count = w * h
                val px = blurPixelsRef[0]?.takeIf { it.size == count } ?: IntArray(count).also { blurPixelsRef[0] = it }
                val tmp = blurScratchRef[0]?.takeIf { it.size == count } ?: IntArray(count).also { blurScratchRef[0] = it }

                val t0 = android.os.SystemClock.elapsedRealtimeNanos()
                val blurredImg = withContext(Dispatchers.Default) {
                    runCatching {
                        rawFrame.getPixels(px, 0, w, 0, 0, w, h)
                        if (rawFrame !== copyScratchRef[0] && !rawFrame.isRecycled) {
                            runCatching { rawFrame.recycle() }
                        }
                        PlayerGlassBackdrop.stackBlurPixels(px, w, h, radius = 6, passes = 2, scratch = tmp)
                        android.graphics.Bitmap.createBitmap(px, w, h, android.graphics.Bitmap.Config.ARGB_8888)
                            .asImageBitmap()
                    }.getOrNull()
                }
                val blurMs = (android.os.SystemClock.elapsedRealtimeNanos() - t0) / 1_000_000f

                if (blurredImg != null) {
                    videoBackdropState.videoInRoot = PlayerGlassBackdrop.RectBounds(
                        left = videoBounds.left,
                        top = videoBounds.top,
                        right = videoBounds.right,
                        bottom = videoBounds.bottom
                    )
                    videoBackdropState.isFullRootBackdrop = fullRoot
                    videoBackdropState.image = blurredImg
                    val sig = "$modeLabel:${w}x$h"
                    if (sig != loggedSignature) {
                        loggedSignature = sig
                        AppLog.i(
                            "[PlayerGlass] backdrop active mode=$modeLabel size=${w}x${h} " +
                                "blurMs=${"%.2f".format(blurMs)} playing=$isPlaying " +
                                "videoRect=${videoBounds.left.toInt()},${videoBounds.top.toInt()}," +
                                "${videoBounds.right.toInt()},${videoBounds.bottom.toInt()}"
                        )
                    }
                }
                // 暂停态只抓 1 帧即停驻，彻底零闲置开销；播放态约 12.5fps 平滑跟帧
                if (!isPlaying) break
                delay(80L)
            } else {
                // 首帧刚启动时等待解码帧送达再重试，避免死循环忙等
                if (!isPlaying && firstFrameRendered) break
                delay(90L)
            }
        }
    }

    LaunchedEffect(glassSpec.style, glassSpec.blurActive, isHdrOrDvVideo, useSurfaceView, useDvGlShader, useVideoGlassBackdrop) {
        if (info.hasVideo) {
            AppLog.i(
                "[Player] glass_mode style=${glassSpec.style} blurActive=${glassSpec.blurActive} " +
                    "hdrOrDv=$isHdrOrDvVideo surfaceView=$useSurfaceView dvShader=$useDvGlShader " +
                    "liveBlur=$canLiveBlurMedia videoBackdrop=$useVideoGlassBackdrop"
            )
        }
    }

    val playerHaze = remember { dev.chrisbanes.haze.HazeState() }
    val rawPlayerGlassNeeded = canLiveBlurMedia && !inPip && (
        (!locked && controlsVisible) ||
            (locked && lockPillVisible) ||
            showMoreMenu || showDecodeMenu || showSpeedMenu
        )
    var keepPlayerHaze by remember { mutableStateOf(rawPlayerGlassNeeded) }
    LaunchedEffect(rawPlayerGlassNeeded) {
        if (rawPlayerGlassNeeded) {
            keepPlayerHaze = true
        } else {
            delay(420L)
            keepPlayerHaze = false
        }
    }
    val playerHazeActive = canLiveBlurMedia && (rawPlayerGlassNeeded || keepPlayerHaze)
    val activePlayerHaze = if (playerHazeActive) playerHaze else null
    val videoHazeThrottle = remember { mutableStateOf(false) }
    LaunchedEffect(info.hasVideo, isPlaying) {
        videoHazeThrottle.value = info.hasVideo && isPlaying
    }

    CompositionLocalProvider(LocalGlassScrolling provides videoHazeThrottle) {
    // 根容器不叠加任何动态 graphicsLayer，确保 SurfaceView / DV TextureView 始终处于稳定零变换父链中
    Box(
        Modifier
            .fillMaxSize()
            .background(if (isAudioOnly) scheme.background else Color.Black)
            .onGloballyPositioned { coords ->
                videoBackdropState.rootCoords = coords
                if (videoBackdropState.rootSize != coords.size) {
                    videoBackdropState.rootSize = coords.size
                }
            }
    ) {
        PlayerVideoGlassOverlayContainer(
            haze = activePlayerHaze,
            useVideoGlassBackdrop = useVideoGlassBackdrop,
            backdropState = videoBackdropState,
            modifier = Modifier.fillMaxSize(),
            solidMenuColor = scheme.surface
        ) {
        // 1. 媒体画布层：仅在允许实时模糊（普通 SDR TextureView / 纯音频）且玻璃浮层可见时才挂接 Haze 来源
        Box(
            Modifier
                .fillMaxSize()
                .then(if (canLiveBlurMedia) Modifier.glassSource(playerHaze, enabled = playerHazeActive) else Modifier)
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    enabled = !inPip
                ) {
                    if (locked) {
                        val next = PlayerLockLogic.onSurfaceTap(lockState)
                        lockState = next
                        AppLog.i(
                            "[Player] lock_state locked=${next.locked} lockPillVisible=${next.lockPillVisible} " +
                                "reason=${if (next.lockPillVisible) "tap_reveal" else "tap_hide"}"
                        )
                    } else {
                        val nextVisible = !controlsVisible
                        setControlsVisible(nextVisible)
                        AppLog.i(
                            "[Player] controls_toggle visible=$nextVisible locked=$locked " +
                                "dvHw=$useHwDvPipeline dvShader=$useDvGlShader hdr=$isHdrOrDvVideo " +
                                "surfaceView=$useSurfaceView liveBlur=$canLiveBlurMedia"
                        )
                    }
                }
        ) {
            // 纯音频不需要 Video Surface：视频按稳定单一通道挂载（仅 DV Profile 5 软解走 GLES，其余全格式恒定单 SurfaceView，recreations=0）
            if (info.hasVideo) {
                when (surfaceChannel) {
                    PlayerOpenPolicy.SurfaceChannel.DV_GL_SHADER -> {
                        AndroidView(
                            factory = { ctx ->
                                surfaceCreationCount.intValue++
                                DolbyVisionTextureView(ctx).apply {
                                    dvViewRef = this
                                    updateVideoSize(dvVideoW, dvVideoH, dvUnappliedRot, dvPixelRatio)
                                    updateColorParams(dvColorStd, dvColorRange)
                                    onDecoderSurfaceReady = { surf ->
                                        if (!inBackgroundRef[0] && (attachedDvPairRef[0] !== player || attachedDvPairRef[1] !== surf)) {
                                            attachedDvPairRef[0] = player
                                            attachedDvPairRef[1] = surf
                                            runCatching { player.setVideoSurface(surf) }
                                            AppLog.i("[Player] surface_attach kind=DV_SHADER player=${System.identityHashCode(player)}")
                                        }
                                    }
                                    onDecoderSurfaceDestroyed = { surf ->
                                        if (attachedDvPairRef[1] === surf) {
                                            attachedDvPairRef[0] = null
                                            attachedDvPairRef[1] = null
                                        }
                                        runCatching { player.clearVideoSurface(surf) }
                                    }
                                    onFirstFrameRendered = {
                                        if (!firstFrameRendered) {
                                            firstFrameRendered = true
                                            val took = (android.os.SystemClock.elapsedRealtime() - openStart).coerceAtLeast(0L)
                                            AppLog.i("[Player] first-frame took=${took}ms kind=VIDEO_DV5 poster=${posterBitmap != null} name=$displayName")
                                        }
                                    }
                                }
                            },
                            update = { view ->
                                dvViewRef = view
                                view.onDecoderSurfaceReady = { surf ->
                                    if (!inBackgroundRef[0] && (attachedDvPairRef[0] !== player || attachedDvPairRef[1] !== surf)) {
                                        attachedDvPairRef[0] = player
                                        attachedDvPairRef[1] = surf
                                        runCatching { player.setVideoSurface(surf) }
                                        AppLog.i("[Player] surface_attach kind=DV_SHADER player=${System.identityHashCode(player)}")
                                    }
                                }
                                view.onDecoderSurfaceDestroyed = { surf ->
                                    if (attachedDvPairRef[1] === surf) {
                                        attachedDvPairRef[0] = null
                                        attachedDvPairRef[1] = null
                                    }
                                    runCatching { player.clearVideoSurface(surf) }
                                }
                                view.onFirstFrameRendered = {
                                    if (!firstFrameRendered) {
                                        firstFrameRendered = true
                                        val took = (android.os.SystemClock.elapsedRealtime() - openStart).coerceAtLeast(0L)
                                        AppLog.i("[Player] first-frame took=${took}ms kind=VIDEO_DV5 poster=${posterBitmap != null} name=$displayName")
                                    }
                                }
                                view.updateVideoSize(dvVideoW, dvVideoH, dvUnappliedRot, dvPixelRatio)
                                view.updateColorParams(dvColorStd, dvColorRange)
                                view.setAnimatedRotation(userRotationDeg, reduceMotion)
                                val surf = view.currentDecoderSurface()
                                if (!inBackgroundRef[0] && surf != null && (attachedDvPairRef[0] !== player || attachedDvPairRef[1] !== surf)) {
                                    attachedDvPairRef[0] = player
                                    attachedDvPairRef[1] = surf
                                    runCatching { player.setVideoSurface(surf) }
                                    AppLog.i("[Player] surface_attach kind=DV_SHADER_UPDATE player=${System.identityHashCode(player)}")
                                }
                            },
                            modifier = Modifier.fillMaxSize()
                        )
                    }

                    PlayerOpenPolicy.SurfaceChannel.SURFACE_VIEW -> {
                        // SDR / HDR10 / HDR10+ / HLG / 硬件杜比视界统一走单一 SurfaceView 硬件直出管线：
                        // 彻底杜绝后台 MediaProbe 返回后 TextureView <-> SurfaceView 重建闪屏，零 HWUI 拷贝、零抽动。
                        AndroidView(
                            factory = { ctx ->
                                surfaceCreationCount.intValue++
                                VideoSurfaceContainer(ctx, useTextureView = false).apply {
                                    playerViewRef = this
                                    if (!inBackgroundRef[0]) this.player = player
                                    AppLog.i("[Player] surface_attach kind=SURFACE_VIEW created=${surfaceCreationCount.intValue} player=${System.identityHashCode(player)}")
                                }
                            },
                            update = {
                                playerViewRef = it
                                if (!inBackgroundRef[0] && it.player !== player) {
                                    it.player = player
                                    AppLog.i("[Player] surface_attach kind=SURFACE_VIEW_UPDATE player=${System.identityHashCode(player)}")
                                }
                                it.setAnimatedRotation(userRotationDeg, reduceMotion)
                            },
                            modifier = Modifier.fillMaxSize()
                        )
                    }

                    null -> Unit
                }
                if (subtitleLines.isNotEmpty() && !inPip) {
                    Box(
                        modifier = Modifier
                            .align(Alignment.BottomCenter)
                            .padding(
                                start = 20.dp + barStartInset,
                                end = 20.dp + barEndInset,
                                bottom = if (controlsVisible && !locked) {
                                    formFactor.playerSubtitleBottomOffset + barBottomInset
                                } else {
                                    24.dp + barBottomInset
                                }
                            )
                            .clip(RoundedCornerShape(8.dp))
                            .background(Color.Black.copy(alpha = 0.62f))
                            .padding(horizontal = 12.dp, vertical = 6.dp)
                    ) {
                        Text(
                            text = subtitleLines.joinToString("\n"),
                            color = Color.White,
                            style = MaterialTheme.typography.bodyMedium,
                            fontWeight = FontWeight.Medium,
                            textAlign = androidx.compose.ui.text.style.TextAlign.Center
                        )
                    }
                }
                // 2.4.2 (#2)：全黑底 + 缩略图封面幕布，直到首帧渲染且经过 1 帧 vsync 稳态上屏（firstFrameLatched）后
                // 再柔和淡出，彻底遮蔽空白 SurfaceView 初始化打穿与尺寸变化，无论浅/深色主题或有无封面均零闪屏。
                val curtainAlpha by animateFloatAsState(
                    targetValue = if (PlayerOpenPolicy.shouldShowOpeningCurtain(info.hasVideo, firstFrameLatched)) 1f else 0f,
                    animationSpec = Motion.standard(if (reduceMotion) Motion.REDUCE else 160),
                    label = "videoOpeningCurtainAlpha"
                )
                if (curtainAlpha > 0.01f) {
                    val posterImg = remember(posterBitmap) { posterBitmap?.asImageBitmap() }
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .graphicsLayer { alpha = curtainAlpha }
                            .background(Color.Black),
                        contentAlignment = Alignment.Center
                    ) {
                        if (posterImg != null) {
                            androidx.compose.foundation.Image(
                                bitmap = posterImg,
                                contentDescription = null,
                                contentScale = ContentScale.Fit,
                                modifier = Modifier.fillMaxSize()
                            )
                        }
                    }
                }
                // 2.2.0：横竖屏切换临时帧快照旋转弧覆盖层（仅旋转动画期存在，非旋转态零组件零合成开销）
                val activeSnap = rotationSnapBmp
                if (rotArcActive && activeSnap != null && !activeSnap.isRecycled && rotArcAlpha.value > 0.01f) {
                    val snapImg = remember(activeSnap) { activeSnap.asImageBitmap() }
                    Box(
                        Modifier
                            .fillMaxSize()
                            .graphicsLayer { alpha = rotArcAlpha.value }
                            .background(Color.Black),
                        contentAlignment = Alignment.Center
                    ) {
                        androidx.compose.foundation.Image(
                            bitmap = snapImg,
                            contentDescription = null,
                            contentScale = ContentScale.Fit,
                            modifier = Modifier
                                .fillMaxSize()
                                .graphicsLayer {
                                    rotationZ = rotArcDeg.value
                                    scaleX = rotArcScale.value
                                    scaleY = rotArcScale.value
                                }
                        )
                    }
                }
            }

            // 音频：柔和主题氛围光晕背景（drawWithCache 缓存渐变 Brush，零逐帧对象分配）+ 光学玻璃圆盘音符/波形
            if (isAudioOnly && !inPip) {
                val primaryGlow = scheme.primary.copy(alpha = 0.28f)
                val tertiaryGlow = scheme.tertiary.copy(alpha = 0.26f)
                val secondaryGlow = scheme.secondary.copy(alpha = 0.18f)
                val bgColor = scheme.background
                val stageScale by animateFloatAsState(
                    targetValue = if (isPlaying && !reduceMotion) 1.03f else 0.98f,
                    animationSpec = Motion.gentleSpring(),
                    label = "audioStageScale"
                )
                val stageInteraction = remember { MutableInteractionSource() }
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
                            val b3 = Brush.radialGradient(
                                colors = listOf(secondaryGlow, Color.Transparent),
                                center = Offset(0.50f * w, 0.50f * h),
                                radius = 0.70f * w
                            )
                            onDrawBehind {
                                drawRect(bgColor)
                                drawRect(b1)
                                drawRect(b2)
                                drawRect(b3)
                            }
                        }
                )
                if (formFactor.useAudioTwoColumnStage) {
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .align(Alignment.Center)
                            .padding(
                                start = (if (formFactor.isTablet) 48.dp else 24.dp) + barStartInset,
                                end = (if (formFactor.isTablet) 48.dp else 24.dp) + barEndInset,
                                top = 16.dp,
                                bottom = if (formFactor.isTablet) 32.dp else 20.dp
                            ),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.Center
                    ) {
                        Box(
                            Modifier
                                .size(formFactor.audioArtSize)
                                .graphicsLayer {
                                    scaleX = stageScale
                                    scaleY = stageScale
                                }
                                .pressScale(stageInteraction, pressed = 0.94f, enabled = !reduceMotion)
                                .glassCard(CircleShape)
                                .background(scheme.primaryContainer.copy(alpha = 0.26f), CircleShape)
                                .clickable(
                                    interactionSource = stageInteraction,
                                    indication = null
                                ) { showWaveform = !showWaveform },
                            contentAlignment = Alignment.Center
                        ) {
                            AnimatedContent(
                                targetState = showWaveform,
                                transitionSpec = { Motion.fadeThrough() },
                                label = "audioVisualMode"
                            ) { wave ->
                                if (wave) {
                                    Waveform(playing = isPlaying, color = scheme.primary)
                                } else {
                                    Icon(
                                        AppIcons.MusicNote,
                                        contentDescription = "切换到波形",
                                        tint = scheme.primary,
                                        modifier = Modifier.size(formFactor.audioArtIconSize)
                                    )
                                }
                            }
                        }
                        Spacer(Modifier.width(formFactor.audioStageGap))
                        Column(
                            Modifier.widthIn(max = formFactor.audioTitleMaxWidth),
                            horizontalAlignment = Alignment.Start
                        ) {
                            Text(
                                text = displayName,
                                color = scheme.onBackground,
                                style = MaterialTheme.typography.titleMedium.copy(
                                    fontSize = formFactor.audioTitleFontSize,
                                    lineHeight = (formFactor.audioTitleFontSize.value * 1.32f).sp
                                ),
                                textAlign = androidx.compose.ui.text.style.TextAlign.Start,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis
                            )
                            Spacer(Modifier.height(if (formFactor.isTablet) 10.dp else 6.dp))
                            Text(
                                text = AudioFormatFormatter.formatTopBadge(
                                    info = effectiveInfo,
                                    liveAudioTracks = liveAudioTracks,
                                    displayName = displayName,
                                    subtitleName = subtitleName,
                                    isProvisional = isProvisional
                                ).ifBlank { effectiveInfo.container },
                                color = scheme.onSurfaceVariant,
                                style = MaterialTheme.typography.labelMedium.copy(fontSize = formFactor.audioSubtitleFontSize),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                } else {
                    Column(
                        Modifier
                            .fillMaxWidth()
                            .align(Alignment.Center)
                            .padding(bottom = 52.dp),
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        Box(
                            Modifier
                                .size(formFactor.audioArtSize)
                                .graphicsLayer {
                                    scaleX = stageScale
                                    scaleY = stageScale
                                }
                                .pressScale(stageInteraction, pressed = 0.94f, enabled = !reduceMotion)
                                .glassCard(CircleShape)
                                .background(scheme.primaryContainer.copy(alpha = 0.26f), CircleShape)
                                .clickable(
                                    interactionSource = stageInteraction,
                                    indication = null
                                ) { showWaveform = !showWaveform },
                            contentAlignment = Alignment.Center
                        ) {
                            AnimatedContent(
                                targetState = showWaveform,
                                transitionSpec = { Motion.fadeThrough() },
                                label = "audioVisualMode"
                            ) { wave ->
                                if (wave) {
                                    Waveform(playing = isPlaying, color = scheme.primary)
                                } else {
                                    Icon(
                                        AppIcons.MusicNote,
                                        contentDescription = "切换到波形",
                                        tint = scheme.primary,
                                        modifier = Modifier.size(formFactor.audioArtIconSize)
                                    )
                                }
                            }
                        }
                        Spacer(Modifier.height(formFactor.audioStageGap))
                        Text(
                            text = displayName,
                            color = scheme.onBackground,
                            style = MaterialTheme.typography.titleMedium.copy(
                                fontSize = formFactor.audioTitleFontSize,
                                lineHeight = (formFactor.audioTitleFontSize.value * 1.32f).sp
                            ),
                            textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 32.dp)
                        )
                    }
                }
            }
        }

        error?.let { message ->
            Box(
                modifier = Modifier
                    .align(Alignment.Center)
                    .padding(24.dp)
                    .widthIn(max = 360.dp)
                    .glassCard(GalleryTokens.CardShape)
                    .padding(20.dp)
            ) {
                Column {
                    Text(
                        "无法播放",
                        color = scheme.onSurface,
                        style = MaterialTheme.typography.titleMedium
                    )
                    Spacer(Modifier.height(8.dp))
                    Text(
                        message,
                        color = scheme.onSurfaceVariant,
                        style = MaterialTheme.typography.bodySmall
                    )
                    Spacer(Modifier.height(14.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(20.dp)) {
                        Text(
                            "试软解",
                            color = scheme.primary,
                            style = MaterialTheme.typography.labelLarge,
                            modifier = Modifier.clickable {
                                rebuild(MediaCapability.Channel.SOFTWARE, subtitleUri, subtitleName)
                            }
                        )
                        Text(
                            "试硬解",
                            color = scheme.primary,
                            style = MaterialTheme.typography.labelLarge,
                            modifier = Modifier.clickable {
                                rebuild(MediaCapability.Channel.HARDWARE, subtitleUri, subtitleName)
                            }
                        )
                    }
                }
            }
        }

        // 实时信息叠加层：无底色，控制条隐藏时也不消失（动态跳动的实时帧率 / 视频码率 / 音频码率）
        if (showStats && !inPip) {
            Column(
                Modifier
                    .align(Alignment.TopStart)
                    .padding(
                        start = formFactor.playerTopEdgePadding + barStartInset,
                        top = barTopInset + if (controlsVisible) formFactor.playerStatsTopOffset else 14.dp
                    )
            ) {
                if (info.hasVideo) {
                    StatLine("帧率", if (fps > 0.05f) "%.1f fps".format(fps) else "—")
                    StatLine("视频码率", formatLiveBitrate(videoBps))
                }
                StatLine("音频码率", formatLiveBitrate(audioBps))
            }
        }

        // 需求 #2：锁屏控件自动沉浸
        // - 解锁且控件栏可见时，左侧优雅浮现「锁定交互」毛玻璃圆钮；
        // - 锁定后短暂停留约 2.5s 自动丝滑淡出进入完全无遮挡沉浸态，点击画面重新唤出解锁胶囊并重启计时。
        if (!inPip) {
            val lockOrigin = TransformOrigin(0f, 0.5f)
            val lockAnchorModifier = Modifier
                .align(Alignment.CenterStart)
                .padding(start = formFactor.playerTopEdgePadding + barStartInset, top = 12.dp, bottom = 12.dp, end = 12.dp)

            AnimatedVisibility(
                visible = locked && lockPillVisible,
                enter = Motion.pillEnter(reduceMotion, lockOrigin),
                exit = Motion.pillExit(reduceMotion, lockOrigin),
                modifier = lockAnchorModifier,
                label = "playerUnlockPill"
            ) {
                val unlockInteraction = remember { MutableInteractionSource() }
                Row(
                    modifier = Modifier
                        .pressScale(unlockInteraction, pressed = 0.93f, enabled = !reduceMotion)
                        .playerGlassSurface(
                            haze = activePlayerHaze,
                            shape = GalleryTokens.PillShape,
                            solidColor = scheme.surface,
                            edge = GlassEdge.Outline,
                            useVideoGlassBackdrop = useVideoGlassBackdrop,
                            backdropState = videoBackdropState
                        )
                        .clickable(
                            interactionSource = unlockInteraction,
                            indication = null
                        ) {
                            val next = PlayerLockLogic.onUnlock(lockState)
                            lockState = next
                            setControlsVisible(true)
                            AppLog.i("[Player] lock_state locked=${next.locked} lockPillVisible=${next.lockPillVisible} reason=user_unlock")
                        }
                        .padding(
                            horizontal = if (formFactor.isTablet) 18.dp else 14.dp,
                            vertical = if (formFactor.isTablet) 12.dp else 10.dp
                        ),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(if (formFactor.isTablet) 8.dp else 6.dp)
                ) {
                    Icon(
                        Icons.Default.Lock,
                        contentDescription = "解锁",
                        tint = scheme.primary,
                        modifier = Modifier.size(formFactor.playerLockIconSize)
                    )
                    Text(
                        text = "解锁",
                        color = scheme.onSurface,
                        style = MaterialTheme.typography.labelLarge.copy(
                            fontSize = if (formFactor.isTablet) 15.sp else 14.sp
                        )
                    )
                }
            }

            AnimatedVisibility(
                visible = !locked && controlsVisible,
                enter = Motion.pillEnter(reduceMotion, lockOrigin),
                exit = Motion.pillExit(reduceMotion, lockOrigin),
                modifier = lockAnchorModifier,
                label = "playerLockButton"
            ) {
                val lockInteraction = remember { MutableInteractionSource() }
                Box(
                    modifier = Modifier
                        .pressScale(lockInteraction, pressed = 0.92f, enabled = !reduceMotion)
                        .playerGlassSurface(
                            haze = activePlayerHaze,
                            shape = CircleShape,
                            solidColor = scheme.surfaceVariant,
                            edge = GlassEdge.Outline,
                            useVideoGlassBackdrop = useVideoGlassBackdrop,
                            backdropState = videoBackdropState
                        )
                ) {
                    IconButton(
                        interactionSource = lockInteraction,
                        modifier = Modifier.size(formFactor.playerLockButtonSize),
                        onClick = {
                            val next = PlayerLockLogic.onLock(lockState)
                            lockState = next
                            setControlsVisible(false)
                            AppLog.i("[Player] lock_state locked=${next.locked} lockPillVisible=${next.lockPillVisible} reason=user_lock")
                        }
                    ) {
                        Icon(
                            AppIcons.LockOpen,
                            contentDescription = "锁定交互",
                            tint = scheme.onSurfaceVariant,
                            modifier = Modifier.size(formFactor.playerLockIconSize)
                        )
                    }
                }
            }
        }

        val topBadgeText = if (isAudioOnly) {
            AudioFormatFormatter.formatTopBadge(
                info = effectiveInfo,
                liveAudioTracks = liveAudioTracks,
                displayName = displayName,
                subtitleName = subtitleName,
                isProvisional = isProvisional
            )
        } else {
            VideoBadgeFormatter.formatTopBadge(effectiveInfo, subtitleName)
        }

        @Composable
        fun PlayerDecodeChip() {
            Box {
                Text(
                    decodeLabel(
                        context,
                        decision,
                        if (info.hasVideo) actualDecoder else actualAudioDecoder
                    ),
                    color = scheme.primary,
                    style = MaterialTheme.typography.labelSmall.copy(
                        fontSize = if (formFactor.isTablet) 12.5.sp else 11.sp,
                        fontWeight = FontWeight.SemiBold
                    ),
                    modifier = Modifier
                        .clip(RoundedCornerShape(GalleryTokens.Radius.Micro))
                        .background(scheme.surfaceVariant.copy(alpha = 0.85f))
                        .clickable { showDecodeMenu = true }
                        .padding(
                            horizontal = if (formFactor.isTablet) 10.dp else 7.dp,
                            vertical = if (formFactor.isTablet) 5.dp else 3.dp
                        )
                )
                com.agallary.ui.components.GlassDropdownMenu(
                    expanded = showDecodeMenu,
                    onDismissRequest = { showDecodeMenu = false }
                ) {
                    listOf(
                        stringResource(com.agallary.R.string.media_decode_auto) to null,
                        stringResource(com.agallary.R.string.media_decode_hw) to MediaCapability.Channel.HARDWARE,
                        stringResource(com.agallary.R.string.media_decode_sw) to MediaCapability.Channel.SOFTWARE
                    ).forEach { (label, channel) ->
                        DropdownMenuItem(
                            text = { Text(label) },
                            onClick = {
                                showDecodeMenu = false
                                rebuild(channel, subtitleUri, subtitleName)
                            }
                        )
                    }
                }
            }
        }

        @Composable
        fun PlayerMoreMenuDropdown() {
            com.agallary.ui.components.GlassDropdownMenu(
                expanded = showMoreMenu,
                onDismissRequest = { showMoreMenu = false }
            ) {
                if (!isHidden && !isTrash && onAddToLibrary != null) {
                    DropdownMenuItem(
                        text = { Text("加入媒体库") },
                        onClick = {
                            showMoreMenu = false
                            onAddToLibrary()
                        }
                    )
                }
                if (!isHidden && !isTrash && onHideItem != null) {
                    DropdownMenuItem(
                        text = { Text("隐藏") },
                        onClick = {
                            showMoreMenu = false
                            onHideItem()
                        }
                    )
                }
                DropdownMenuItem(
                    text = { Text("音轨") },
                    onClick = {
                        showMoreMenu = false
                        showAudioSheet = true
                    }
                )
                DropdownMenuItem(
                    text = { Text(if (subtitleName == null) "外挂字幕" else "更换字幕") },
                    onClick = {
                        showMoreMenu = false
                        subtitlePicker.launch(arrayOf("*/*"))
                    }
                )
                if (subtitleName != null) {
                    DropdownMenuItem(
                        text = { Text("关闭字幕") },
                        onClick = {
                            showMoreMenu = false
                            rebuild(channelOverride, null, null)
                        }
                    )
                }
                DropdownMenuItem(
                    text = { Text("睡眠定时") },
                    onClick = {
                        showMoreMenu = false
                        showSleepDialog = true
                    }
                )
                if (!suppressHistory) {
                    DropdownMenuItem(
                        text = { Text("使用其它软件打开") },
                        onClick = {
                            showMoreMenu = false
                            openWithOtherApp(context, uri)
                        }
                    )
                    DropdownMenuItem(
                        text = { Text("复制文件地址") },
                        onClick = {
                            showMoreMenu = false
                            copyText(context, bookmarkUriStr)
                        }
                    )
                }
            }
        }

        fun togglePlayerBookmark() {
            val wasBookmarked = bookmarked
            vm.toggleBookmark(
                Bookmark(
                    uri = bookmarkUriStr,
                    displayName = displayName,
                    kind = if (info.hasVideo) "VIDEO" else "AUDIO",
                    positionMs = player.currentPosition,
                    durationMs = durationMs,
                    sizeBytes = info.sizeBytes
                ),
                if (wasBookmarked) bookmarkUriStr else null
            )
            android.widget.Toast.makeText(
                context,
                if (wasBookmarked) "已取消书签" else "已添加书签",
                android.widget.Toast.LENGTH_SHORT
            ).show()
        }

        // 顶部光学毛玻璃栏：
        // - 横屏：去掉全宽 2 行大顶栏模糊，拆为左上（返回+标题+格式/解码）与右上（快捷操作+更多）局部胶囊，避开刘海/挖孔安全区；
        // - 竖屏：保持原有双行全宽毛玻璃顶栏。
        AnimatedVisibility(
            visible = !locked && controlsVisible && !inPip,
            enter = Motion.chromeTopEnter(),
            exit = Motion.chromeTopExit(),
            modifier = Modifier
                .align(Alignment.TopCenter)
                .graphicsLayer {
                    val p = orientationSettle.value
                    if (p < 0.999f) alpha = 0.72f + 0.28f * p
                },
            label = "playerTopBar"
        ) {
            if (formFactor.usePlayerFloatingTopPills) {
                Row(
                    Modifier
                        .fillMaxWidth()
                        .padding(
                            top = barTopInset + formFactor.playerTopOffset,
                            start = barStartInset + formFactor.playerTopEdgePadding,
                            end = barEndInset + formFactor.playerTopEdgePadding
                        ),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Row(
                        Modifier
                            .weight(1f, fill = false)
                            .height(formFactor.playerTopPillHeight)
                            .playerGlassSurface(
                                haze = activePlayerHaze,
                                shape = CircleShape,
                                solidColor = scheme.surface.copy(alpha = 0.94f),
                                edge = GlassEdge.Outline,
                                useVideoGlassBackdrop = useVideoGlassBackdrop,
                                backdropState = videoBackdropState
                            )
                            .padding(
                                start = if (formFactor.isTablet) 4.dp else 2.dp,
                                end = if (formFactor.isTablet) 16.dp else 10.dp
                            ),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        IconButton(onClick = onBack, modifier = Modifier.size(formFactor.playerTopButtonSize)) {
                            Icon(
                                AppIcons.ArrowBack,
                                contentDescription = stringResource(com.agallary.R.string.cd_back),
                                tint = scheme.onSurface,
                                modifier = Modifier.size(formFactor.playerTopBackIconSize)
                            )
                        }
                        Text(
                            displayName,
                            color = scheme.onSurface,
                            style = MaterialTheme.typography.titleMedium.copy(fontSize = formFactor.playerTopTitleFontSize),
                            maxLines = 1,
                            softWrap = false,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.widthIn(max = formFactor.playerTopTitleMaxWidth)
                        )
                        if (topBadgeText.isNotEmpty()) {
                            Spacer(Modifier.width(if (formFactor.isTablet) 12.dp else 8.dp))
                            Text(
                                text = topBadgeText,
                                color = scheme.onSurfaceVariant,
                                style = MaterialTheme.typography.labelSmall.copy(
                                    fontSize = if (formFactor.isTablet) 13.sp else 11.sp
                                ),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier
                                    .widthIn(max = formFactor.playerTopBadgeMaxWidth)
                                    .clickable { showStats = !showStats }
                            )
                        }
                        Spacer(Modifier.width(if (formFactor.isTablet) 10.dp else 6.dp))
                        PlayerDecodeChip()
                    }

                    Spacer(Modifier.width(if (formFactor.isTablet) 14.dp else 10.dp))

                    Row(
                        Modifier
                            .height(formFactor.playerTopPillHeight)
                            .playerGlassSurface(
                                haze = activePlayerHaze,
                                shape = CircleShape,
                                solidColor = scheme.surface.copy(alpha = 0.94f),
                                edge = GlassEdge.Outline,
                                useVideoGlassBackdrop = useVideoGlassBackdrop,
                                backdropState = videoBackdropState
                            )
                            .padding(horizontal = if (formFactor.isTablet) 4.dp else 2.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        if (showShare) {
                            IconButton(
                                onClick = {
                                    ShareUtil.share(
                                        context, uri,
                                        if (info.hasVideo) "video/*" else "audio/*",
                                        displayName
                                    )
                                },
                                modifier = Modifier.size(formFactor.playerTopButtonSize)
                            ) {
                                Icon(
                                    Icons.Default.Share,
                                    contentDescription = "分享",
                                    tint = scheme.onSurface,
                                    modifier = Modifier.size(formFactor.playerTopIconSize)
                                )
                            }
                        }
                        if (showRestore) {
                            IconButton(onClick = { onRestoreItem?.invoke() }, modifier = Modifier.size(formFactor.playerTopButtonSize)) {
                                Icon(
                                    if (isTrash) AppIcons.RestoreFromTrash else AppIcons.Restore,
                                    contentDescription = "恢复",
                                    tint = scheme.primary,
                                    modifier = Modifier.size(formFactor.playerTopIconSize)
                                )
                            }
                        } else if (showBookmark) {
                            IconButton(onClick = { togglePlayerBookmark() }, modifier = Modifier.size(formFactor.playerTopButtonSize)) {
                                Icon(
                                    if (bookmarked) AppIcons.Bookmark else AppIcons.BookmarkBorder,
                                    contentDescription = if (bookmarked) "取消书签" else "添加书签",
                                    tint = if (bookmarked) Color(0xFFFFC857) else scheme.onSurface,
                                    modifier = Modifier.size(formFactor.playerTopIconSize)
                                )
                            }
                        }
                        IconButton(onClick = { showInfo = true }, modifier = Modifier.size(formFactor.playerTopButtonSize)) {
                            Icon(
                                Icons.Default.Info,
                                contentDescription = "媒体信息",
                                tint = scheme.onSurface,
                                modifier = Modifier.size(formFactor.playerTopIconSize)
                            )
                        }
                        if (info.hasVideo && !suppressHistory) {
                            IconButton(onClick = { showDeleteDialog = true }, modifier = Modifier.size(formFactor.playerTopButtonSize)) {
                                Icon(
                                    Icons.Default.Delete,
                                    contentDescription = stringResource(com.agallary.R.string.media_delete),
                                    tint = scheme.onSurface,
                                    modifier = Modifier.size(formFactor.playerTopIconSize)
                                )
                            }
                        }
                        Box {
                            IconButton(onClick = { showMoreMenu = true }, modifier = Modifier.size(formFactor.playerTopButtonSize)) {
                                Icon(
                                    Icons.Default.MoreVert,
                                    contentDescription = "更多",
                                    tint = scheme.onSurface,
                                    modifier = Modifier.size(formFactor.playerTopIconSize)
                                )
                            }
                            PlayerMoreMenuDropdown()
                        }
                    }
                }
            } else {
                Column(
                    Modifier
                        .fillMaxWidth()
                        .playerGlassSurface(
                            haze = activePlayerHaze,
                            shape = RectangleShape,
                            solidColor = scheme.surface,
                            edge = GlassEdge.Bottom,
                            useVideoGlassBackdrop = useVideoGlassBackdrop,
                            backdropState = videoBackdropState
                        )
                        .padding(top = barTopInset, start = barStartInset, end = barEndInset)
                ) {
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .padding(start = 2.dp, end = 12.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        IconButton(onClick = onBack) {
                            Icon(
                                AppIcons.ArrowBack,
                                contentDescription = stringResource(com.agallary.R.string.cd_back),
                                tint = scheme.onSurface
                            )
                        }
                        Text(
                            displayName,
                            color = scheme.onSurface,
                            style = MaterialTheme.typography.titleMedium.copy(fontSize = formFactor.playerTopTitleFontSize),
                            maxLines = 1,
                            softWrap = false,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f)
                        )
                    }

                    Row(
                        Modifier
                            .fillMaxWidth()
                            .padding(start = 12.dp, end = 2.dp, bottom = 4.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Row(
                            Modifier
                                .weight(1f)
                                .clickable { showStats = !showStats },
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            if (topBadgeText.isNotEmpty()) {
                                Text(
                                    text = topBadgeText,
                                    color = scheme.onSurfaceVariant,
                                    style = MaterialTheme.typography.labelSmall,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f, fill = false)
                                )
                                Spacer(Modifier.width(8.dp))
                            }
                            PlayerDecodeChip()
                        }
                        if (showShare) {
                            IconButton(onClick = {
                                ShareUtil.share(
                                    context, uri,
                                    if (info.hasVideo) "video/*" else "audio/*",
                                    displayName
                                )
                            }) {
                                Icon(Icons.Default.Share, contentDescription = "分享", tint = scheme.onSurface)
                            }
                        }
                        if (showRestore) {
                            IconButton(onClick = { onRestoreItem?.invoke() }) {
                                Icon(
                                    if (isTrash) AppIcons.RestoreFromTrash else AppIcons.Restore,
                                    contentDescription = "恢复",
                                    tint = scheme.primary
                                )
                            }
                        } else if (showBookmark) {
                            IconButton(onClick = { togglePlayerBookmark() }) {
                                Icon(
                                    if (bookmarked) AppIcons.Bookmark else AppIcons.BookmarkBorder,
                                    contentDescription = if (bookmarked) "取消书签" else "添加书签",
                                    tint = if (bookmarked) Color(0xFFFFC857) else scheme.onSurface
                                )
                            }
                        }
                        IconButton(onClick = { showInfo = true }) {
                            Icon(Icons.Default.Info, contentDescription = "媒体信息", tint = scheme.onSurface)
                        }
                        if (info.hasVideo && !suppressHistory) {
                            IconButton(onClick = { showDeleteDialog = true }) {
                                Icon(
                                    Icons.Default.Delete,
                                    contentDescription = stringResource(com.agallary.R.string.media_delete),
                                    tint = scheme.onSurface
                                )
                            }
                        }
                        Box {
                            IconButton(onClick = { showMoreMenu = true }) {
                                Icon(Icons.Default.MoreVert, contentDescription = "更多", tint = scheme.onSurface)
                            }
                            PlayerMoreMenuDropdown()
                        }
                    }
                }
            }
        }

        // 底部悬浮毛玻璃胶囊 Dock：横屏收紧为单行 50dp 紧凑胶囊（大幅减小视频垂直遮挡），竖屏保持双行 33dp 胶囊
        AnimatedVisibility(
            visible = !locked && controlsVisible && !inPip,
            enter = Motion.chromeBottomEnter(),
            exit = Motion.chromeBottomExit(),
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .graphicsLayer {
                    val p = orientationSettle.value
                    if (p < 0.999f) alpha = 0.72f + 0.28f * p
                }
                .padding(
                    start = formFactor.playerTopEdgePadding + barStartInset,
                    end = formFactor.playerTopEdgePadding + barEndInset,
                    bottom = formFactor.playerDockBottomPadding + barBottomInset
                ),
            label = "playerBottomDock"
        ) {
            fun seekToFraction(fraction: Float) {
                if (durationMs > 0) {
                    val target = (fraction * durationMs).toLong()
                    positionState.longValue = target
                    lastKnownPositionMs = target
                    pendingSeek = target
                    hasPlaybackOrSeekProgress = true
                    player.seekTo(target)
                    extraPlayers.forEach { runCatching { it.seekTo(target) } }
                    backdropRefreshToken++
                }
            }

            fun seekDelta(deltaMs: Long) {
                val target = (player.currentPosition + deltaMs).coerceAtLeast(0L)
                lastKnownPositionMs = target
                pendingSeek = target
                hasPlaybackOrSeekProgress = true
                player.seekTo(target)
                extraPlayers.forEach { runCatching { it.seekTo(target) } }
                backdropRefreshToken++
            }

            fun togglePlayPause() {
                if (player.isPlaying) {
                    player.pause()
                } else {
                    if (player.playbackState == Player.STATE_ENDED) {
                        player.seekTo(0)
                        extraPlayers.forEach { runCatching { it.seekTo(0) } }
                    }
                    player.play()
                }
            }

            fun toggleAudioLoop() {
                val next = AudioLoopLogic.toggle(audioLoopState, hasVideo = info.hasVideo)
                audioLoopState = next
                val targetRepeatMode = AudioLoopLogic.toRepeatMode(next.enabled, hasVideo = info.hasVideo)
                val modeName = AudioLoopLogic.repeatModeName(targetRepeatMode)
                player.repeatMode = targetRepeatMode
                extraPlayers.forEach { runCatching { it.repeatMode = targetRepeatMode } }
                AppLog.i(
                    "[AudioLoop] toggled enabled=${next.enabled} repeatMode=$modeName " +
                        "hasVideo=${info.hasVideo} inBackground=${inBackgroundRef[0]} uri=$bookmarkUriStr"
                )
                if (AudioLoopLogic.shouldRestartOnEnable(next.enabled, info.hasVideo, player.playbackState)) {
                    player.seekTo(0L)
                    extraPlayers.forEach { runCatching { it.seekTo(0L) } }
                    player.play()
                    AppLog.i("[AudioLoop] restart_from_ended repeatMode=$modeName uri=$bookmarkUriStr")
                }
            }

            fun handleRotateClick() {
                val useInViewRotateChip = isLargeScreen
                if (useInViewRotateChip) {
                    userRotationDeg += 90
                    val norm = ((userRotationDeg % 360) + 360) % 360
                    AppLog.i(
                        "[Player] rotate_in_view_chip angle=$userRotationDeg normalized=$norm " +
                            "screen=${configuration.screenWidthDp}x${configuration.screenHeightDp}dp " +
                            "dvShader=$useDvGlShader hwDv=$useHwDvPipeline"
                    )
                } else if (!rotationPending) {
                    rotationPending = true
                    val target = PlayerOrientationLogic.toggleTargetOrientation(isLandscape)
                    scope.launch {
                        val snap = if (!reduceMotion) {
                            if (useDvGlShader) dvViewRef?.captureFrameSnapshot()
                            else playerViewRef?.captureFrameSnapshot(timeoutMs = 35L)
                        } else null
                        rotationSnapBmp?.let { prev ->
                            if (prev !== snap && !prev.isRecycled) runCatching { prev.recycle() }
                        }
                        rotationSnapBmp = snap
                        activity?.requestedOrientation = target
                        playerOrientationOverridden = true
                        AppLog.i(
                            "[Player] rotate fromLandscape=$isLandscape targetOrientation=$target " +
                                "snapshot=${snap != null} screen=${configuration.screenWidthDp}x${configuration.screenHeightDp}dp " +
                                "dvShader=$useDvGlShader hwDv=$useHwDvPipeline"
                        )
                        delay(700L)
                        if (rotationPending) {
                            rotationPending = false
                            if (!rotArcActive) {
                                rotationSnapBmp?.let { if (!it.isRecycled) runCatching { it.recycle() } }
                                rotationSnapBmp = null
                            }
                        }
                    }
                }
            }

            // 将毛玻璃背景层与动态刷新的进度条拆成兄弟节点：
            // 音频/暂停态 500ms 进度刻度仅重绘文字与滑块，不触发毛玻璃层重新执行全宽 GPU 模糊。
            if (formFactor.usePlayerSingleRowDock) {
                Box(
                    Modifier
                        .widthIn(max = formFactor.playerDockMaxWidth)
                        .fillMaxWidth()
                        .height(formFactor.playerDockHeight)
                ) {
                    Box(
                        Modifier
                            .matchParentSize()
                            .playerGlassSurface(
                                haze = activePlayerHaze,
                                shape = CircleShape,
                                solidColor = scheme.surfaceVariant.copy(alpha = 0.94f),
                                edge = GlassEdge.Outline,
                                useVideoGlassBackdrop = useVideoGlassBackdrop,
                                backdropState = videoBackdropState
                            )
                    )
                    Row(
                        Modifier
                            .fillMaxSize()
                            .padding(horizontal = if (formFactor.isTablet) 18.dp else 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(if (formFactor.isTablet) 10.dp else 4.dp)
                    ) {
                        val playInteraction = remember { MutableInteractionSource() }
                        Box(
                            Modifier
                                .size(formFactor.playerPlayButtonSize)
                                .pressScale(playInteraction, pressed = 0.90f, enabled = !reduceMotion)
                                .clip(CircleShape)
                                .background(scheme.primary.copy(alpha = 0.22f))
                                .clickable(
                                    interactionSource = playInteraction,
                                    indication = null
                                ) { togglePlayPause() },
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                if (isPlaying) AppIcons.Pause else Icons.Default.PlayArrow,
                                contentDescription = if (isPlaying) "暂停" else "播放",
                                tint = scheme.onSurface,
                                modifier = Modifier.size(formFactor.playerPlayIconSize)
                            )
                        }
                        val replayInteraction = remember { MutableInteractionSource() }
                        IconButton(
                            interactionSource = replayInteraction,
                            modifier = Modifier
                                .size(formFactor.playerSkipButtonSize)
                                .pressScale(replayInteraction, pressed = 0.90f, enabled = !reduceMotion),
                            onClick = { seekDelta(-10_000L) }
                        ) {
                            Icon(
                                AppIcons.Replay10,
                                contentDescription = "后退 10 秒",
                                tint = scheme.onSurface,
                                modifier = Modifier.size(formFactor.playerSkipIconSize)
                            )
                        }
                        PlayerSeekBarRow(
                            positionState = positionState,
                            durationMs = durationMs,
                            sleepLeftSec = sleepLeftSec,
                            scheme = scheme,
                            reduceMotion = reduceMotion,
                            modifier = Modifier.weight(1f),
                            compact = formFactor.isCompactLandscape,
                            trackHeight = formFactor.playerSeekTrackHeight,
                            thumbSize = formFactor.playerSeekThumbSize,
                            rowHeight = formFactor.playerSeekRowHeight,
                            timeFontSize = formFactor.playerTimeFontSize,
                            onSeekFraction = ::seekToFraction
                        )
                        val forwardInteraction = remember { MutableInteractionSource() }
                        IconButton(
                            interactionSource = forwardInteraction,
                            modifier = Modifier
                                .size(formFactor.playerSkipButtonSize)
                                .pressScale(forwardInteraction, pressed = 0.90f, enabled = !reduceMotion),
                            onClick = { seekDelta(10_000L) }
                        ) {
                            Icon(
                                AppIcons.Forward10,
                                contentDescription = "前进 10 秒",
                                tint = scheme.onSurface,
                                modifier = Modifier.size(formFactor.playerSkipIconSize)
                            )
                        }
                        SpeedChip(
                            current = speed,
                            expanded = showSpeedMenu,
                            onExpandedChange = { showSpeedMenu = it },
                            reduceMotion = reduceMotion,
                            fontSize = formFactor.playerChipFontSize,
                            horizontalPadding = formFactor.playerChipHorizontalPadding,
                            verticalPadding = formFactor.playerChipVerticalPadding
                        ) { newSpeed ->
                            speed = newSpeed
                            player.setPlaybackSpeed(newSpeed)
                        }
                        if (AudioLoopLogic.shouldShowLoopButton(hasVideo = info.hasVideo)) {
                            AudioLoopChip(
                                enabled = audioLoopEnabled,
                                reduceMotion = reduceMotion,
                                fontSize = formFactor.playerChipFontSize,
                                horizontalPadding = formFactor.playerChipHorizontalPadding,
                                verticalPadding = formFactor.playerChipVerticalPadding,
                                onToggle = ::toggleAudioLoop
                            )
                        }
                        if (info.hasVideo) {
                            RotateChip(
                                isLandscape = isLandscape,
                                inViewMode = isLargeScreen,
                                userRotationDeg = normalizedUserRotation,
                                reduceMotion = reduceMotion,
                                compact = formFactor.isCompactLandscape,
                                fontSize = formFactor.playerChipFontSize,
                                horizontalPadding = formFactor.playerChipHorizontalPadding,
                                verticalPadding = formFactor.playerChipVerticalPadding,
                                onClick = ::handleRotateClick
                            )
                        }
                    }
                }
            } else {
                Box(
                    Modifier
                        .widthIn(max = formFactor.playerDockMaxWidth)
                        .fillMaxWidth()
                ) {
                    Box(
                        Modifier
                            .matchParentSize()
                            .playerGlassSurface(
                                haze = activePlayerHaze,
                                shape = GalleryTokens.DockShape,
                                solidColor = scheme.surfaceVariant.copy(alpha = 0.94f),
                                edge = GlassEdge.Outline,
                                useVideoGlassBackdrop = useVideoGlassBackdrop,
                                backdropState = videoBackdropState
                            )
                    )
                    Column(
                        Modifier
                            .fillMaxWidth()
                            .padding(
                                horizontal = if (formFactor.isTablet) 22.dp else 16.dp,
                                vertical = if (formFactor.isTablet) 14.dp else 10.dp
                            )
                    ) {
                        PlayerSeekBarRow(
                            positionState = positionState,
                            durationMs = durationMs,
                            sleepLeftSec = sleepLeftSec,
                            scheme = scheme,
                            reduceMotion = reduceMotion,
                            trackHeight = formFactor.playerSeekTrackHeight,
                            thumbSize = formFactor.playerSeekThumbSize,
                            rowHeight = formFactor.playerSeekRowHeight,
                            timeFontSize = formFactor.playerTimeFontSize,
                            onSeekFraction = ::seekToFraction
                        )
                        Spacer(Modifier.height(if (formFactor.isTablet) 8.dp else 4.dp))
                        Row(
                            Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceEvenly
                        ) {
                            if (info.hasVideo) {
                                RotateChip(
                                    isLandscape = isLandscape,
                                    inViewMode = isLargeScreen,
                                    userRotationDeg = normalizedUserRotation,
                                    reduceMotion = reduceMotion,
                                    fontSize = formFactor.playerChipFontSize,
                                    horizontalPadding = formFactor.playerChipHorizontalPadding,
                                    verticalPadding = formFactor.playerChipVerticalPadding,
                                    onClick = ::handleRotateClick
                                )
                            }
                            val replayInteraction = remember { MutableInteractionSource() }
                            IconButton(
                                interactionSource = replayInteraction,
                                modifier = Modifier
                                    .size(formFactor.playerSkipButtonSize)
                                    .pressScale(replayInteraction, pressed = 0.90f, enabled = !reduceMotion),
                                onClick = { seekDelta(-10_000L) }
                            ) {
                                Icon(
                                    AppIcons.Replay10,
                                    contentDescription = "后退 10 秒",
                                    tint = scheme.onSurface,
                                    modifier = Modifier.size(formFactor.playerSkipIconSize)
                                )
                            }
                            val playInteraction = remember { MutableInteractionSource() }
                            Box(
                                Modifier
                                    .size(formFactor.playerPlayButtonSize)
                                    .pressScale(playInteraction, pressed = 0.90f, enabled = !reduceMotion)
                                    .clip(CircleShape)
                                    .background(scheme.primary.copy(alpha = 0.22f))
                                    .clickable(
                                        interactionSource = playInteraction,
                                        indication = null
                                    ) { togglePlayPause() },
                                contentAlignment = Alignment.Center
                            ) {
                                Icon(
                                    if (isPlaying) AppIcons.Pause else Icons.Default.PlayArrow,
                                    contentDescription = if (isPlaying) "暂停" else "播放",
                                    tint = scheme.onSurface,
                                    modifier = Modifier.size(formFactor.playerPlayIconSize)
                                )
                            }
                            val forwardInteraction = remember { MutableInteractionSource() }
                            IconButton(
                                interactionSource = forwardInteraction,
                                modifier = Modifier
                                    .size(formFactor.playerSkipButtonSize)
                                    .pressScale(forwardInteraction, pressed = 0.90f, enabled = !reduceMotion),
                                onClick = { seekDelta(10_000L) }
                            ) {
                                Icon(
                                    AppIcons.Forward10,
                                    contentDescription = "前进 10 秒",
                                    tint = scheme.onSurface,
                                    modifier = Modifier.size(formFactor.playerSkipIconSize)
                                )
                            }
                            SpeedChip(
                                current = speed,
                                expanded = showSpeedMenu,
                                onExpandedChange = { showSpeedMenu = it },
                                reduceMotion = reduceMotion,
                                fontSize = formFactor.playerChipFontSize,
                                horizontalPadding = formFactor.playerChipHorizontalPadding,
                                verticalPadding = formFactor.playerChipVerticalPadding
                            ) { newSpeed ->
                                speed = newSpeed
                                player.setPlaybackSpeed(newSpeed)
                            }
                            if (AudioLoopLogic.shouldShowLoopButton(hasVideo = info.hasVideo)) {
                                AudioLoopChip(
                                    enabled = audioLoopEnabled,
                                    reduceMotion = reduceMotion,
                                    fontSize = formFactor.playerChipFontSize,
                                    horizontalPadding = formFactor.playerChipHorizontalPadding,
                                    verticalPadding = formFactor.playerChipVerticalPadding,
                                    onToggle = ::toggleAudioLoop
                                )
                            }
                        }
                    }
                }
            }
        }

        // 仅当媒体信息/音轨/弹窗打开覆盖视频时，在底层放一张已模糊的微缩视频画布，让半透明 GlassBottomSheet / GlassAlertDialog
        // 透出真实流动模糊视频色彩；关闭弹窗瞬间即刻卸载，正常播放态绝不遮挡真 HDR / DV SurfaceView。
        if (useVideoGlassBackdrop && hasModalOverVideo) {
            val modalBackdrop = videoBackdropState.image
            if (modalBackdrop != null) {
                Canvas(Modifier.fillMaxSize()) {
                    val dstW = size.width.roundToInt().coerceAtLeast(1)
                    val dstH = size.height.roundToInt().coerceAtLeast(1)
                    drawImage(
                        image = modalBackdrop,
                        srcOffset = IntOffset.Zero,
                        srcSize = IntSize(modalBackdrop.width, modalBackdrop.height),
                        dstOffset = IntOffset.Zero,
                        dstSize = IntSize(dstW, dstH),
                        filterQuality = FilterQuality.Medium
                    )
                }
            }
        }

        if (showInfo) {
            MediaInfoSheet(
                info = effectiveInfo,
                decision = decision,
                actualDecoder = actualDecoder,
                name = displayName,
                onDismiss = { showInfo = false },
                liveCameraModel = liveCameraModel,
                actualAudioDecoder = actualAudioDecoder
            )
        }

        if (showAudioSheet) {
            AudioTrackSheet(
                player = player,
                tracksVersion = tracksVersion,
                selected = remember(selectedAudio) { selectedAudio.toImmutableList() },
                extraVolume = extraVolume,
                onVolume = { v ->
                    extraVolume = v
                    extraPlayers.forEach { runCatching { it.volume = v } }
                },
                onApply = { picked ->
                    val position = player.currentPosition
                    val playing = player.isPlaying
                    selectedAudio = picked
                    if (picked.isEmpty()) {
                        player.trackSelectionParameters = player.trackSelectionParameters
                            .buildUpon().clearOverridesOfType(C.TRACK_TYPE_AUDIO).build()
                    }
                    pendingSeek = position
                    playAfterRebuild = playing
                    rebuildKey++
                    showAudioSheet = false
                },
                onDismiss = { showAudioSheet = false }
            )
        }

        if (showDeleteDialog) {
            val isTrashCapable = isMediaStore && android.os.Build.VERSION.SDK_INT >= 30
            com.agallary.ui.components.GlassAlertDialog(
                onDismissRequest = { showDeleteDialog = false },
                title = {
                    Text(
                        stringResource(
                            if (permanentDelete) com.agallary.R.string.media_delete_video_permanent_title
                            else com.agallary.R.string.media_delete_video_title
                        )
                    )
                },
                text = {
                    Text(
                        when {
                            permanentDelete -> "系统会弹出确认框。永久删除后将无法恢复。"
                            isTrashCapable -> stringResource(com.agallary.R.string.dialog_delete_msg_trash)
                            isMediaStore -> stringResource(com.agallary.R.string.dialog_delete_msg_android10)
                            else -> "文件会从设备上删除，不进回收站，无法恢复。"
                        }
                    )
                },
                confirmButton = {
                    TextButton(onClick = {
                        showDeleteDialog = false
                        deleteMediaNow()
                    }) {
                        Text(
                            stringResource(
                                if (permanentDelete) com.agallary.R.string.action_delete_permanently
                                else com.agallary.R.string.action_delete
                            )
                        )
                    }
                },
                dismissButton = {
                    TextButton(onClick = { showDeleteDialog = false }) {
                        Text(stringResource(com.agallary.R.string.action_cancel))
                    }
                }
            )
        }

        // 睡眠定时：用户自己填分钟数，不预设
        if (showSleepDialog) {
            com.agallary.ui.components.GlassAlertDialog(
                onDismissRequest = { showSleepDialog = false },
                title = { Text("睡眠定时") },
                text = {
                    Column {
                        Text(
                            if (sleepLeftSec > 0) "当前剩余 ${fmtShort(sleepLeftSec)}" else "到点会暂停播放并退出",
                            style = MaterialTheme.typography.bodySmall.tabular(),
                            color = scheme.onSurfaceVariant
                        )
                        Spacer(Modifier.height(10.dp))
                        OutlinedTextField(
                            value = sleepInput,
                            onValueChange = { s -> sleepInput = s.filter { it.isDigit() }.take(4) },
                            singleLine = true,
                            label = { Text("分钟后关闭") }
                        )
                        if (sleepLeftSec > 0) {
                            Spacer(Modifier.height(10.dp))
                            Text(
                                "取消定时",
                                color = scheme.error,
                                style = MaterialTheme.typography.labelLarge,
                                modifier = Modifier.clickable {
                                    sleepEndAt = null
                                    sleepLeftSec = 0
                                    showSleepDialog = false
                                }
                            )
                        }
                    }
                },
                confirmButton = {
                    TextButton(onClick = {
                        val minutes = sleepInput.toIntOrNull()?.coerceIn(1, 999)
                        if (minutes != null) {
                            sleepEndAt = System.currentTimeMillis() + minutes * 60_000L
                        }
                        showSleepDialog = false
                    }) { Text("确定") }
                },
                dismissButton = {
                    TextButton(onClick = { showSleepDialog = false }) { Text("取消") }
                }
            )
        }
        }
    }
    }
}

// ---------------------------------------------------------------- 媒体项（含外挂字幕）

/**
 * FFmpeg 解封装库（libffdemux.so）仅随 arm64-v8a 打包；
 * FfmpegMediaSourceFactory 延迟到 Loader 线程才调 nativeOpen()，提前校验可用性防止闪退。
 */
private val hasFfmpegDemux: Boolean by lazy {
    runCatching {
        System.loadLibrary("ffdemux")
        true
    }.getOrElse {
        AppLog.i("[Player] libffdemux 不可用，回退 Media3 默认解封装：${it.message}")
        false
    }
}

private fun buildMediaItem(uri: Uri, subtitle: Uri?): MediaItem {
    val builder = MediaItem.Builder().setUri(uri)
    if (subtitle != null) {
        val name = subtitle.lastPathSegment?.lowercase().orEmpty()
        val mime = when {
            name.endsWith(".vtt") -> MimeTypes.TEXT_VTT
            name.endsWith(".ass") || name.endsWith(".ssa") -> MimeTypes.TEXT_SSA
            else -> MimeTypes.APPLICATION_SUBRIP
        }
        builder.setSubtitleConfigurations(
            listOf(
                MediaItem.SubtitleConfiguration.Builder(subtitle)
                    .setMimeType(mime)
                    .setLanguage("und")
                    .setSelectionFlags(C.SELECTION_FLAG_DEFAULT)
                    .build()
            )
        )
    }
    return builder.build()
}

// ---------------------------------------------------------------- 音轨

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun AudioTrackSheet(
    player: Player,
    tracksVersion: Int,
    selected: ImmutableList<Int>,
    extraVolume: Float,
    onVolume: (Float) -> Unit,
    onApply: (List<Int>) -> Unit,
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val tracks = remember(tracksVersion) { AudioMix.flatten(player.currentTracks) }
    var picked by remember(selected) { mutableStateOf<List<Int>>(selected) }

    com.agallary.ui.components.GlassBottomSheet(onDismissRequest = onDismiss, sheetState = sheetState) {
        Column(
            Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp)
                .padding(bottom = 24.dp)
        ) {
            Text(stringResource(com.agallary.R.string.media_audio_tracks_title), style = MaterialTheme.typography.titleLarge)
            Spacer(Modifier.height(4.dp))
            Text(
                stringResource(com.agallary.R.string.media_audio_tracks_hint, 1 + AudioMix.MAX_EXTRA_TRACKS),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Spacer(Modifier.height(12.dp))

            if (tracks.isEmpty()) {
                Text(stringResource(com.agallary.R.string.media_audio_tracks_empty), style = MaterialTheme.typography.bodyMedium)
            } else {
                Column(
                    Modifier
                        .fillMaxWidth()
                        .glassCard(GalleryTokens.CardShape)
                        .padding(horizontal = 12.dp, vertical = 6.dp)
                ) {
                    tracks.forEachIndexed { index, ref ->
                        val format = ref.format
                        val checked = picked.contains(index)
                        val label = buildString {
                            append(format.label ?: format.language ?: context.getString(com.agallary.R.string.media_audio_track_n, index + 1))
                            if (format.channelCount > 0) append(" · ").append(context.getString(com.agallary.R.string.media_channel_n, format.channelCount))
                            val codecText = MediaCapability.codecLabel(
                                format.sampleMimeType.orEmpty(),
                                format.codecs,
                                format.pcmEncoding
                            )
                            if (codecText.isNotBlank()) append(" · ").append(codecText)
                        }
                        Row(
                            Modifier
                                .fillMaxWidth()
                                .clip(GalleryTokens.ThumbShape)
                                .clickable {
                                    picked = when {
                                        checked -> picked - index
                                        picked.size >= 1 + AudioMix.MAX_EXTRA_TRACKS -> picked
                                        else -> picked + index
                                    }
                                }
                                .padding(vertical = 8.dp, horizontal = 4.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Checkbox(checked = checked, onCheckedChange = null)
                            Spacer(Modifier.width(8.dp))
                            Text(label, style = MaterialTheme.typography.bodyMedium)
                        }
                    }
                }
            }

            if (picked.size > 1) {
                Spacer(Modifier.height(14.dp))
                Text(
                    stringResource(com.agallary.R.string.media_audio_extra_volume, (extraVolume * 100).toInt()),
                    style = MaterialTheme.typography.labelMedium.tabular()
                )
                Slider(
                    value = extraVolume,
                    onValueChange = onVolume,
                    valueRange = 0.1f..1f,
                    modifier = Modifier.fillMaxWidth()
                )
                Text(
                    "多条音轨同时播放容易削顶，附加轨默认压到 70%",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }

            Spacer(Modifier.height(18.dp))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                TextButton(onClick = onDismiss) { Text("取消") }
                TextButton(onClick = { onApply(picked.sorted()) }) { Text("确定") }
            }
        }
    }
}

// ---------------------------------------------------------------- 小工具

/** 实时信息一行：无底色，带一点阴影保证在亮画面上也看得清 */
@Composable
private fun StatLine(label: String, value: String) {
    Row {
        Text(
            "$label ",
            color = Color.White.copy(alpha = 0.78f),
            style = MaterialTheme.typography.labelMedium.copy(
                shadow = androidx.compose.ui.graphics.Shadow(
                    color = Color.Black, offset = Offset(1f, 1f), blurRadius = 3f
                )
            )
        )
        Text(
            value,
            color = Color.White,
            style = MaterialTheme.typography.labelMedium.tabular().copy(
                fontWeight = FontWeight.SemiBold,
                shadow = androidx.compose.ui.graphics.Shadow(
                    color = Color.Black, offset = Offset(1f, 1f), blurRadius = 3f
                )
            )
        )
    }
}

/** 简易波形：播放时起伏，暂停时静止。纯视觉反馈，不做真实音频采样。 */
@Composable
private fun Waveform(playing: Boolean, color: Color) {
    var phase by remember { mutableFloatStateOf(0f) }
    LaunchedEffect(playing) {
        while (playing) {
            phase += 0.18f
            delay(50)
        }
    }
    Canvas(Modifier.fillMaxWidth(0.62f).height(72.dp)) {
        val bars = 36
        val gap = size.width / bars
        for (i in 0 until bars) {
            val seed = i * 0.7f
            val amp = if (playing) {
                (kotlin.math.sin(phase + seed) * 0.5f + 0.5f) *
                    (kotlin.math.sin(phase * 0.6f + seed * 0.4f) * 0.4f + 0.6f)
            } else {
                0.18f
            }
            val h = (0.12f + 0.88f * amp) * size.height
            val x = i * gap + gap * 0.25f
            drawRoundRect(
                color = color,
                topLeft = Offset(x, (size.height - h) / 2f),
                size = androidx.compose.ui.geometry.Size(gap * 0.5f, h),
                cornerRadius = androidx.compose.ui.geometry.CornerRadius(gap * 0.25f)
            )
        }
    }
}

@Composable
private fun RotateChip(
    isLandscape: Boolean,
    inViewMode: Boolean,
    userRotationDeg: Int,
    reduceMotion: Boolean,
    compact: Boolean = false,
    fontSize: TextUnit = 12.sp,
    horizontalPadding: Dp = if (compact) 8.dp else 10.dp,
    verticalPadding: Dp = if (compact) 5.dp else 6.dp,
    onClick: () -> Unit
) {
    val scheme = MaterialTheme.colorScheme
    val interaction = remember { MutableInteractionSource() }
    val active = if (inViewMode) userRotationDeg != 0 else isLandscape
    val desc = when {
        inViewMode && userRotationDeg != 0 -> stringResource(com.agallary.R.string.player_rotate_90_angle, userRotationDeg)
        inViewMode -> stringResource(com.agallary.R.string.player_rotate_90)
        isLandscape -> stringResource(com.agallary.R.string.player_switch_portrait)
        else -> stringResource(com.agallary.R.string.player_switch_landscape)
    }
    val label = when {
        inViewMode && userRotationDeg != 0 -> "${userRotationDeg}°"
        inViewMode -> stringResource(com.agallary.R.string.player_rotate_90)
        isLandscape -> stringResource(com.agallary.R.string.player_portrait)
        else -> stringResource(com.agallary.R.string.player_landscape)
    }
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(if (fontSize.value >= 13f) 6.dp else 4.dp),
        modifier = Modifier
            .semantics { contentDescription = desc }
            .pressScale(interaction, pressed = 0.92f, enabled = !reduceMotion)
            .clip(if (compact) CircleShape else GalleryTokens.ControlShape)
            .background(
                if (active) scheme.primary.copy(alpha = 0.22f)
                else scheme.surface.copy(alpha = 0.42f)
            )
            .clickable(
                interactionSource = interaction,
                indication = null,
                onClick = onClick
            )
            .padding(horizontal = horizontalPadding, vertical = verticalPadding)
    ) {
        Icon(
            AppIcons.Rotate90DegreesCcw,
            contentDescription = null,
            tint = if (active) scheme.primary else scheme.onSurface,
            modifier = Modifier.size(if (fontSize.value >= 13f) 16.dp else 14.dp)
        )
        if (!compact || inViewMode) {
            Text(
                text = label,
                color = if (active) scheme.primary else scheme.onSurface,
                style = MaterialTheme.typography.labelMedium.copy(fontSize = fontSize),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

@Composable
private fun SpeedChip(
    current: Float,
    expanded: Boolean,
    onExpandedChange: (Boolean) -> Unit,
    reduceMotion: Boolean,
    fontSize: TextUnit = 12.sp,
    horizontalPadding: Dp = 10.dp,
    verticalPadding: Dp = 6.dp,
    onPick: (Float) -> Unit
) {
    val presets = listOf(0.25f, 0.5f, 0.75f, 1f, 1.25f, 1.5f, 2f, 3f)
    val scheme = MaterialTheme.colorScheme
    val interaction = remember { MutableInteractionSource() }
    Box {
        Text(
            if (current == 1f) "倍速" else "${trimSpeed(current)}×",
            color = if (current == 1f) scheme.onSurface else scheme.primary,
            style = MaterialTheme.typography.labelMedium.tabular().copy(fontSize = fontSize),
            modifier = Modifier
                .pressScale(interaction, pressed = 0.92f, enabled = !reduceMotion)
                .clip(GalleryTokens.ControlShape)
                .background(
                    if (current == 1f) scheme.surface.copy(alpha = 0.42f)
                    else scheme.primary.copy(alpha = 0.22f)
                )
                .clickable(
                    interactionSource = interaction,
                    indication = null
                ) {
                    onExpandedChange(!expanded)
                }
                .padding(horizontal = horizontalPadding, vertical = verticalPadding)
        )
        com.agallary.ui.components.GlassDropdownMenu(
            expanded = expanded,
            onDismissRequest = { onExpandedChange(false) }
        ) {
            presets.forEach { s ->
                DropdownMenuItem(
                    text = {
                        Text(
                            if (s == 1f) "1×（正常）" else "${trimSpeed(s)}×",
                            style = MaterialTheme.typography.bodyMedium.tabular(),
                            color = if (s == current) scheme.primary else scheme.onSurface
                        )
                    },
                    onClick = {
                        onExpandedChange(false)
                        onPick(s)
                    }
                )
            }
        }
    }
}

@Composable
private fun AudioLoopChip(
    enabled: Boolean,
    reduceMotion: Boolean,
    fontSize: TextUnit = 12.sp,
    horizontalPadding: Dp = 10.dp,
    verticalPadding: Dp = 6.dp,
    onToggle: () -> Unit
) {
    val scheme = MaterialTheme.colorScheme
    val interaction = remember { MutableInteractionSource() }
    val label = stringResource(com.agallary.R.string.media_audio_loop)
    val stateDesc = stringResource(
        if (enabled) com.agallary.R.string.media_audio_loop_on
        else com.agallary.R.string.media_audio_loop_off
    )
    Text(
        text = label,
        color = if (enabled) scheme.primary else scheme.onSurface,
        style = MaterialTheme.typography.labelMedium.tabular().copy(fontSize = fontSize),
        maxLines = 1,
        softWrap = false,
        modifier = Modifier
            .semantics {
                selected = enabled
                stateDescription = stateDesc
            }
            .pressScale(interaction, pressed = 0.92f, enabled = !reduceMotion)
            .clip(GalleryTokens.ControlShape)
            .background(
                if (enabled) scheme.primary.copy(alpha = 0.24f)
                else scheme.surface.copy(alpha = 0.42f)
            )
            .then(
                if (enabled) {
                    Modifier.border(
                        width = 1.dp,
                        color = scheme.primary.copy(alpha = 0.65f),
                        shape = GalleryTokens.ControlShape
                    )
                } else {
                    Modifier
                }
            )
            .clickable(
                interactionSource = interaction,
                indication = null,
                onClick = onToggle
            )
            .padding(horizontal = horizontalPadding, vertical = verticalPadding)
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun PlayerSeekBarRow(
    positionState: androidx.compose.runtime.MutableLongState,
    durationMs: Long,
    sleepLeftSec: Long,
    scheme: androidx.compose.material3.ColorScheme,
    reduceMotion: Boolean,
    modifier: Modifier = Modifier,
    compact: Boolean = false,
    trackHeight: Dp = 4.dp,
    thumbSize: Dp = 14.dp,
    rowHeight: Dp = 28.dp,
    timeFontSize: TextUnit = 11.sp,
    onSeekFraction: (Float) -> Unit
) {
    val positionMs = positionState.longValue
    val sliderInteraction = remember { MutableInteractionSource() }
    val dragged by sliderInteraction.collectIsDraggedAsState()
    val pressed by sliderInteraction.collectIsPressedAsState()
    val thumbScale by animateFloatAsState(
        targetValue = if ((dragged || pressed) && !reduceMotion) 1.32f else 1f,
        animationSpec = Motion.tactileSpring(),
        label = "seekThumbScale"
    )
    Row(
        modifier,
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(if (compact) 6.dp else 10.dp)
    ) {
        Text(
            fmt(positionMs),
            color = scheme.onSurfaceVariant,
            style = MaterialTheme.typography.labelSmall.tabular().copy(fontSize = timeFontSize)
        )
        Slider(
            value = if (durationMs > 0) (positionMs.toFloat() / durationMs).coerceIn(0f, 1f) else 0f,
            onValueChange = onSeekFraction,
            interactionSource = sliderInteraction,
            modifier = Modifier
                .weight(1f)
                .height(rowHeight),
            thumb = {
                // 需求 R3-7：纯色实心圆点光标，零描边、零白边、零阴影间隙；拖动时在 graphicsLayer 层柔和放大
                Box(
                    Modifier
                        .size(thumbSize)
                        .graphicsLayer {
                            scaleX = thumbScale
                            scaleY = thumbScale
                        }
                        .background(scheme.primary, CircleShape)
                )
            },
            track = { sliderState ->
                androidx.compose.material3.SliderDefaults.Track(
                    sliderState = sliderState,
                    modifier = Modifier.height(trackHeight),
                    thumbTrackGapSize = 0.dp,
                    drawStopIndicator = null,
                    trackInsideCornerSize = trackHeight / 2,
                    colors = androidx.compose.material3.SliderDefaults.colors(
                        activeTrackColor = scheme.primary,
                        inactiveTrackColor = scheme.onSurface.copy(alpha = 0.22f)
                    )
                )
            }
        )
        Text(
            if (sleepLeftSec > 0) "${fmt(durationMs)} · ${fmtShort(sleepLeftSec)}" else fmt(durationMs),
            color = scheme.onSurfaceVariant,
            style = MaterialTheme.typography.labelSmall.tabular().copy(fontSize = timeFontSize)
        )
    }
}

private tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}

private fun formatLiveBitrate(bps: Int): String = when {
    bps <= 0 -> "—"
    bps >= 1_000_000 -> String.format("%.2f Mbps", bps / 1_000_000f)
    bps >= 1_000 -> "${bps / 1000} kbps"
    else -> "$bps bps"
}

private fun trimSpeed(v: Float): String =
    if (v == v.toInt().toFloat()) v.toInt().toString() else v.toString()

/**
 * 解码方式只显示"真实"结果：拿到实际解码器名就按它判断，拿不到才退回判定结果。
 */
private fun decodeLabel(
    context: Context,
    decision: MediaCapability.Decision,
    actual: String?
): String {
    val name = actual
    return when {
        name != null && isSoftwareCodec(name) -> context.getString(com.agallary.R.string.media_decode_sw)
        name != null -> context.getString(com.agallary.R.string.media_decode_hw)
        decision.channel == MediaCapability.Channel.SOFTWARE -> context.getString(com.agallary.R.string.media_decode_sw)
        decision.channel == MediaCapability.Channel.HARDWARE -> context.getString(com.agallary.R.string.media_decode_hw)
        decision.channel == MediaCapability.Channel.NONE -> context.getString(com.agallary.R.string.media_decode_none)
        else -> context.getString(com.agallary.R.string.media_decode_unsupported)
    }
}

/**
 * 判断解码器名是不是"软件实现"。
 * 注意：`c2.android.*` / `OMX.google.*` 是 AOSP 自带的软件解码器（xHE-AAC 就落在
 * c2.android.aac.decoder 上），不能因为前缀是 c2. 就当成硬件。
 */
internal fun isSoftwareCodec(name: String): Boolean =
    name.contains("ffmpeg", ignoreCase = true) ||
        name.startsWith("c2.android.", ignoreCase = true) ||
        name.startsWith("OMX.google.", ignoreCase = true)

private fun copyText(context: Context, text: String) {
    val manager = context.getSystemService(Context.CLIPBOARD_SERVICE)
        as? android.content.ClipboardManager ?: return
    manager.setPrimaryClip(android.content.ClipData.newPlainText("文件地址", text))
    android.widget.Toast.makeText(context, "已复制文件地址", android.widget.Toast.LENGTH_SHORT).show()
}

private fun openWithOtherApp(context: Context, uri: Uri) {
    if (ShareUtil.isPrivateUri(context, uri)) {
        android.widget.Toast.makeText(context, "不能把应用私有文件交给其他应用", android.widget.Toast.LENGTH_SHORT).show()
        return
    }
    val mime = context.contentResolver.getType(uri)
        ?: if (uri.toString().contains("audio", true)) "audio/*" else "video/*"
    val intent = android.content.Intent(android.content.Intent.ACTION_VIEW).apply {
        setDataAndType(uri, mime)
        addFlags(android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }
    runCatching {
        context.startActivity(android.content.Intent.createChooser(intent, "用其他应用打开"))
    }.onFailure {
        android.widget.Toast.makeText(context, "没有其他应用能打开这个文件", android.widget.Toast.LENGTH_SHORT).show()
    }
}

internal fun fmt(ms: Long): String {
    if (ms <= 0) return "00:00"
    val total = ms / 1000
    val h = total / 3600
    val m = (total % 3600) / 60
    val s = total % 60
    return if (h > 0) "%d:%02d:%02d".format(h, m, s) else "%02d:%02d".format(m, s)
}

internal fun fmtShort(sec: Long): String {
    val m = sec / 60
    val s = sec % 60
    return if (m > 0) "${m}分${s}秒" else "${s}秒"
}

/**
 * 2.4.2 (#2)：视频打开零闪屏表面与幕布策略（纯逻辑，支持 JVM 单元测试）：
 * - 除杜比视界 Profile 5 软解着色器外，SDR / HDR10 / HDR10+ / HLG / 硬件 DV 全部恒定单一 `SurfaceView`，
 *   从根源消除后台 `MediaProbe` 返回后 `TextureView <-> SurfaceView` 销毁重建闪屏（`recreations = 0`）；
 * - 仅在首帧渲染并经 1 帧 vsync 稳态落屏（`firstFrameLatched == true`）后才淡出全黑+封面幕布。
 */
internal object PlayerOpenPolicy {
    enum class SurfaceChannel { SURFACE_VIEW, DV_GL_SHADER }

    fun resolveSurfaceChannel(hasVideo: Boolean, useDvGlShader: Boolean): SurfaceChannel? = when {
        !hasVideo -> null
        useDvGlShader -> SurfaceChannel.DV_GL_SHADER
        else -> SurfaceChannel.SURFACE_VIEW
    }

    fun shouldShowOpeningCurtain(hasVideo: Boolean, firstFrameLatched: Boolean): Boolean =
        hasVideo && !firstFrameLatched
}

/**
 * 2.4.1 (#3)：视频实时模糊毛玻璃底图状态（在 Draw 阶段读取 `image`，~12fps 刷新零重组、零重排）。
 */
@Stable
private class PlayerBackdropState {
    var image by mutableStateOf<ImageBitmap?>(null)
    var videoInRoot by mutableStateOf(PlayerGlassBackdrop.RectBounds(0f, 0f, 0f, 0f))
    var rootSize by mutableStateOf(IntSize.Zero)
    var rootCoords: LayoutCoordinates? = null
    var isFullRootBackdrop by mutableStateOf(false)
}

/**
 * 2.4.1 (#3)：纯 Kotlin 播放器实时毛玻璃核心引擎（零 Android 依赖，100% JVM 可单测）：
 * - [computeMicroFrameSize]：按原画幅缩放至长边 160px 微缩尺寸（~57KB）；
 * - [stackBlurPixels]：2-Pass 可分离钳位滑动窗高斯近似模糊（160×90 耗时 <0.4ms，无暗边、无亮度漂移）；
 * - [computeBackdropSrcRect]：把任意毛玻璃控件在屏幕上的绝对坐标精确映射为模糊底图中的裁切子矩形；
 * - [shouldSampleBackdrop]：严格门控仅在毛玻璃风格 + 视频 + 控件/菜单/面板可见时激活，隐藏/省电/纯色零开销。
 */
internal object PlayerGlassBackdrop {

    data class RectBounds(val left: Float, val top: Float, val right: Float, val bottom: Float) {
        val width: Float get() = (right - left).coerceAtLeast(0f)
        val height: Float get() = (bottom - top).coerceAtLeast(0f)
    }

    data class SrcCrop(val x: Int, val y: Int, val width: Int, val height: Int)

    fun shouldSampleBackdrop(
        hasVideo: Boolean,
        isLiveBlurStyle: Boolean,
        inPip: Boolean,
        controlsOrOverlayVisible: Boolean
    ): Boolean = hasVideo && isLiveBlurStyle && !inPip && controlsOrOverlayVisible

    fun computeMicroFrameSize(width: Int, height: Int, maxSide: Int = 160): Pair<Int, Int> {
        val side = maxSide.coerceAtLeast(32)
        if (width <= 0 || height <= 0) return side to (side * 9 / 16).coerceAtLeast(32)
        val aspect = (width.toFloat() / height.toFloat()).coerceIn(0.1f, 10f)
        return if (aspect >= 1f) {
            side to (side / aspect).roundToInt().coerceIn(16, side)
        } else {
            (side * aspect).roundToInt().coerceIn(16, side) to side
        }
    }

    /**
     * 极速 2-Pass 可分离钳位滑动窗模糊（ARGB_8888 像素数组原地模糊）：
     * - 钳位边界（CLAMP）杜绝四周黑边；
     * - 整数四舍五入（`+ halfDiv`）杜绝多次迭代亮度衰减；
     * - 160×90 仅 14,400 像素，2-Pass 耗时 <0.4ms，全版本 Android 10–17 稳定呈现真实光学高斯柔焦。
     */
    fun stackBlurPixels(
        pixels: IntArray,
        width: Int,
        height: Int,
        radius: Int = 6,
        passes: Int = 2,
        scratch: IntArray? = null
    ) {
        if (width <= 1 || height <= 1 || radius <= 0 || passes <= 0) return
        if (pixels.size < width * height) return
        val tmp = if (scratch != null && scratch.size >= width * height) scratch else IntArray(width * height)
        val rx = radius.coerceAtMost((width - 1).coerceAtLeast(1))
        val ry = radius.coerceAtMost((height - 1).coerceAtLeast(1))
        val divX = rx * 2 + 1
        val halfX = divX / 2
        val divY = ry * 2 + 1
        val halfY = divY / 2

        repeat(passes) {
            // Horizontal pass: pixels -> tmp
            val maxX = width - 1
            for (y in 0 until height) {
                val rowOff = y * width
                var rSum = 0
                var gSum = 0
                var bSum = 0
                for (i in -rx..rx) {
                    val p = pixels[rowOff + i.coerceIn(0, maxX)]
                    rSum += (p ushr 16) and 0xFF
                    gSum += (p ushr 8) and 0xFF
                    bSum += p and 0xFF
                }
                for (x in 0 until width) {
                    val r = (rSum + halfX) / divX
                    val g = (gSum + halfX) / divX
                    val b = (bSum + halfX) / divX
                    tmp[rowOff + x] = (0xFF shl 24) or (r shl 16) or (g shl 8) or b
                    val outIdx = (x - rx).coerceIn(0, maxX)
                    val inIdx = (x + rx + 1).coerceIn(0, maxX)
                    val pOut = pixels[rowOff + outIdx]
                    val pIn = pixels[rowOff + inIdx]
                    rSum += ((pIn ushr 16) and 0xFF) - ((pOut ushr 16) and 0xFF)
                    gSum += ((pIn ushr 8) and 0xFF) - ((pOut ushr 8) and 0xFF)
                    bSum += (pIn and 0xFF) - (pOut and 0xFF)
                }
            }

            // Vertical pass: tmp -> pixels
            val maxY = height - 1
            for (x in 0 until width) {
                var rSum = 0
                var gSum = 0
                var bSum = 0
                for (i in -ry..ry) {
                    val p = tmp[i.coerceIn(0, maxY) * width + x]
                    rSum += (p ushr 16) and 0xFF
                    gSum += (p ushr 8) and 0xFF
                    bSum += p and 0xFF
                }
                for (y in 0 until height) {
                    val r = (rSum + halfY) / divY
                    val g = (gSum + halfY) / divY
                    val b = (bSum + halfY) / divY
                    pixels[y * width + x] = (0xFF shl 24) or (r shl 16) or (g shl 8) or b
                    val outIdx = (y - ry).coerceIn(0, maxY)
                    val inIdx = (y + ry + 1).coerceIn(0, maxY)
                    val pOut = tmp[outIdx * width + x]
                    val pIn = tmp[inIdx * width + x]
                    rSum += ((pIn ushr 16) and 0xFF) - ((pOut ushr 16) and 0xFF)
                    gSum += ((pIn ushr 8) and 0xFF) - ((pOut ushr 8) and 0xFF)
                    bSum += (pIn and 0xFF) - (pOut and 0xFF)
                }
            }
        }
    }

    /**
     * 将控件在播放器根容器中的坐标矩形 [ctrlInRoot] 映射为模糊底图中的精确像素裁切区：
     * - 当控件位于视频画面上方（横屏播放、竖屏 9:16、锁屏钮、下拉菜单等）时，1:1 精确裁切背后对应位置的模糊画面；
     * - 当控件位于竖屏 16:9 的上下黑边（或左右黑边）区时，平滑折射视频最近 18% 边缘柔焦色带，避免退化为纯黑平板。
     */
    fun computeBackdropSrcRect(
        ctrlInRoot: RectBounds?,
        videoInRoot: RectBounds,
        rootW: Float,
        rootH: Float,
        bmpW: Int,
        bmpH: Int,
        isFullRootBackdrop: Boolean
    ): SrcCrop {
        val safeW = bmpW.coerceAtLeast(1)
        val safeH = bmpH.coerceAtLeast(1)
        if (ctrlInRoot == null || ctrlInRoot.width <= 0.5f || ctrlInRoot.height <= 0.5f) {
            return SrcCrop(0, 0, safeW, safeH)
        }
        val refRect = if (videoInRoot.width > 1f && videoInRoot.height > 1f) {
            videoInRoot
        } else if (rootW > 1f && rootH > 1f) {
            RectBounds(0f, 0f, rootW, rootH)
        } else {
            return SrcCrop(0, 0, safeW, safeH)
        }

        val edgeBand = 0.18f
        var u0 = ((ctrlInRoot.left - refRect.left) / refRect.width).coerceIn(0f, 1f)
        var u1 = ((ctrlInRoot.right - refRect.left) / refRect.width).coerceIn(0f, 1f)
        var v0 = ((ctrlInRoot.top - refRect.top) / refRect.height).coerceIn(0f, 1f)
        var v1 = ((ctrlInRoot.bottom - refRect.top) / refRect.height).coerceIn(0f, 1f)

        if (u1 - u0 < 0.04f) {
            if (u1 <= 0.04f) {
                u0 = 0f; u1 = edgeBand
            } else {
                u0 = 1f - edgeBand; u1 = 1f
            }
        }
        if (v1 - v0 < 0.04f) {
            if (v1 <= 0.04f) {
                v0 = 0f; v1 = edgeBand
            } else {
                v0 = 1f - edgeBand; v1 = 1f
            }
        }

        // 若微缩底图覆盖完整根容器（如 DolbyVisionTextureView 含黑边），再映射回视频在完整底图内的归一化子区
        val finalU0: Float
        val finalU1: Float
        val finalV0: Float
        val finalV1: Float
        if (isFullRootBackdrop && rootW > 1f && rootH > 1f && videoInRoot.width > 1f && videoInRoot.height > 1f) {
            val vu0 = (videoInRoot.left / rootW).coerceIn(0f, 1f)
            val vu1 = (videoInRoot.right / rootW).coerceIn(0f, 1f)
            val vv0 = (videoInRoot.top / rootH).coerceIn(0f, 1f)
            val vv1 = (videoInRoot.bottom / rootH).coerceIn(0f, 1f)
            finalU0 = vu0 + u0 * (vu1 - vu0)
            finalU1 = vu0 + u1 * (vu1 - vu0)
            finalV0 = vv0 + v0 * (vv1 - vv0)
            finalV1 = vv0 + v1 * (vv1 - vv0)
        } else {
            finalU0 = u0
            finalU1 = u1
            finalV0 = v0
            finalV1 = v1
        }

        val x0 = (finalU0 * safeW).toInt().coerceIn(0, safeW - 1)
        val y0 = (finalV0 * safeH).toInt().coerceIn(0, safeH - 1)
        val x1 = (finalU1 * safeW).roundToInt().coerceIn(x0 + 1, safeW)
        val y1 = (finalV1 * safeH).roundToInt().coerceIn(y0 + 1, safeH)
        return SrcCrop(x = x0, y = y0, width = (x1 - x0).coerceAtLeast(1), height = (y1 - y0).coerceAtLeast(1))
    }
}

/**
 * 2.4.1 (#3)：播放器光学毛玻璃修饰符（支持 HDR / 杜比视界 / HDR10+ / SDR 全格式实时动态模糊）：
 * - 纯音频 / 透明模式（含省电自动切透明）/ 纯色模式：完全沿用统一 [glassSurface]；
 * - 视频 + 毛玻璃模式（`useVideoGlassBackdrop == true`）：在每个控件自身 `clip(shape)` 内按屏幕精确坐标
 *   绘制已实时 StackBlur 的底层视频画布，叠加通透光学雾面与方向性折射高光描边——绝不覆盖裸露的视频播放区，
 *   100% 保持 HDR / DV 硬件直出高亮与零抽动。
 */
@Composable
private fun Modifier.playerGlassSurface(
    haze: dev.chrisbanes.haze.HazeState?,
    shape: Shape,
    solidColor: Color,
    edge: GlassEdge,
    useVideoGlassBackdrop: Boolean,
    backdropState: PlayerBackdropState
): Modifier {
    if (!useVideoGlassBackdrop) {
        return this.glassSurface(state = haze, shape = shape, solidColor = solidColor, edge = edge)
    }
    val spec = LocalGlass.current
    val dark = spec.dark
    val ctrlBounds = remember { mutableStateOf<PlayerGlassBackdrop.RectBounds?>(null) }

    // 有实时模糊视频底图时采用通透磨砂雾层（让背后 HDR 视频模糊色光清晰透出），无底图兜底时略微加深确保可读性
    val liveTopFrost = if (dark) Color(0xFF141B24).copy(alpha = 0.38f) else Color(0xFFF6FAF8).copy(alpha = 0.48f)
    val liveMidFrost = if (dark) Color(0xFF10161E).copy(alpha = 0.44f) else Color(0xFFEEF5F2).copy(alpha = 0.54f)
    val liveBotFrost = if (dark) Color(0xFF0C1219).copy(alpha = 0.50f) else Color(0xFFE7F0EC).copy(alpha = 0.60f)

    val fallbackTopFrost = if (dark) Color(0xFF1F2835).copy(alpha = 0.58f) else Color(0xFFF3F8F6).copy(alpha = 0.68f)
    val fallbackBotFrost = if (dark) Color(0xFF0E141B).copy(alpha = 0.72f) else Color(0xFFE4EFEA).copy(alpha = 0.80f)

    val sheenTop = Color.White.copy(alpha = if (dark) 0.14f else 0.36f)
    val sheenMid = Color.White.copy(alpha = if (dark) 0.03f else 0.10f)
    val rimTop = Color.White.copy(alpha = if (dark) 0.40f else 0.92f)
    val rimMid = Color.White.copy(alpha = if (dark) 0.18f else 0.45f)
    val rimBot = if (dark) Color.White.copy(alpha = 0.11f) else Color(0xFF0E1B18).copy(alpha = 0.14f)

    return this
        .onGloballyPositioned { coords ->
            val root = backdropState.rootCoords
            val bounds = if (root != null && root.isAttached && coords.isAttached) {
                runCatching { root.localBoundingBoxOf(coords, clipBounds = false) }.getOrNull()?.let { r ->
                    PlayerGlassBackdrop.RectBounds(r.left, r.top, r.right, r.bottom)
                }
            } else null
            if (bounds != null && bounds != ctrlBounds.value) {
                ctrlBounds.value = bounds
            }
        }
        .clip(shape)
        .drawWithCache {
            val outline = shape.createOutline(size, layoutDirection, this)
            val w = size.width.coerceAtLeast(1f)
            val h = size.height.coerceAtLeast(1f)
            val dstSize = IntSize(w.roundToInt().coerceAtLeast(1), h.roundToInt().coerceAtLeast(1))
            val strokePx = (1.0f * density).coerceAtLeast(1f)
            val stroke = Stroke(width = strokePx)
            val liveFrostBrush = Brush.verticalGradient(
                0f to liveTopFrost,
                0.48f to liveMidFrost,
                1f to liveBotFrost,
                startY = 0f,
                endY = h
            )
            val fallbackFrostBrush = Brush.verticalGradient(
                0f to fallbackTopFrost,
                1f to fallbackBotFrost,
                startY = 0f,
                endY = h
            )
            val sheenBrush = Brush.linearGradient(
                0f to sheenTop,
                0.35f to sheenMid,
                0.75f to Color.Transparent,
                start = Offset(0f, 0f),
                end = Offset(w * 0.65f, h)
            )
            val rimBrush = Brush.linearGradient(
                0f to rimTop,
                0.42f to rimMid,
                1f to rimBot,
                start = Offset(0f, 0f),
                end = Offset(w * 0.85f, h)
            )
            onDrawWithContent {
                val img = backdropState.image
                if (img != null) {
                    val crop = PlayerGlassBackdrop.computeBackdropSrcRect(
                        ctrlInRoot = ctrlBounds.value,
                        videoInRoot = backdropState.videoInRoot,
                        rootW = backdropState.rootSize.width.toFloat(),
                        rootH = backdropState.rootSize.height.toFloat(),
                        bmpW = img.width,
                        bmpH = img.height,
                        isFullRootBackdrop = backdropState.isFullRootBackdrop
                    )
                    drawImage(
                        image = img,
                        srcOffset = IntOffset(crop.x, crop.y),
                        srcSize = IntSize(crop.width, crop.height),
                        dstOffset = IntOffset.Zero,
                        dstSize = dstSize,
                        filterQuality = FilterQuality.Medium
                    )
                    drawOutline(outline, liveFrostBrush)
                } else {
                    drawOutline(outline, fallbackFrostBrush)
                }
                drawOutline(outline, sheenBrush)
                drawContent()
                when (edge) {
                    GlassEdge.Outline -> drawOutline(outline, rimBrush, style = stroke)
                    GlassEdge.Bottom -> drawLine(rimMid, Offset(0f, h - strokePx / 2f), Offset(w, h - strokePx / 2f), strokePx)
                    GlassEdge.Top -> drawLine(rimTop, Offset(0f, strokePx / 2f), Offset(w, strokePx / 2f), strokePx)
                    GlassEdge.None -> Unit
                }
            }
        }
}

/**
 * 2.4.1 (#3)：播放器二级菜单容器（视频毛玻璃模式下让更多/解码/倍速下拉菜单同步呈现真实实时视频模糊底图；
 * 纯音频/透明/纯色模式完全委托通用 [com.agallary.ui.theme.GlassOverlayContainer]）。
 */
@Composable
private fun PlayerVideoGlassOverlayContainer(
    haze: dev.chrisbanes.haze.HazeState?,
    useVideoGlassBackdrop: Boolean,
    backdropState: PlayerBackdropState,
    modifier: Modifier = Modifier,
    solidMenuColor: Color? = null,
    content: @Composable BoxScope.() -> Unit
) {
    if (!useVideoGlassBackdrop) {
        com.agallary.ui.theme.GlassOverlayContainer(
            haze = haze,
            modifier = modifier,
            solidMenuColor = solidMenuColor,
            content = content
        )
        return
    }
    val menuHost = remember { GlassMenuHost() }
    CompositionLocalProvider(LocalGlassMenuHost provides menuHost) {
        Box(
            modifier
                .fillMaxSize()
                .onGloballyPositioned { coords ->
                    menuHost.rootCoords = coords
                    val origin = coords.positionInWindow()
                    if (menuHost.rootOrigin != origin) menuHost.rootOrigin = origin
                    if (menuHost.rootSize != coords.size) menuHost.rootSize = coords.size
                }
        ) {
            content()
            PlayerVideoGlassMenuOverlay(
                menuHost = menuHost,
                backdropState = backdropState,
                solidTopColor = solidMenuColor
            )
        }
    }
}

@Composable
private fun PlayerVideoGlassMenuOverlay(
    menuHost: GlassMenuHost,
    backdropState: PlayerBackdropState,
    solidTopColor: Color? = null
) {
    val active = menuHost.active
    var lastEntry by remember { mutableStateOf<GlassMenuEntry?>(null) }
    if (active != null) lastEntry = active
    val visibleState = remember { MutableTransitionState(false) }
    visibleState.targetState = active != null

    LaunchedEffect(visibleState.isIdle, visibleState.currentState, active) {
        if (visibleState.isIdle && !visibleState.currentState && active == null && lastEntry != null) {
            lastEntry = null
        }
    }

    val shown = active ?: lastEntry
    val spec = LocalGlass.current
    val solidBg = solidTopColor ?: MaterialTheme.colorScheme.surfaceContainerHigh
    val density = LocalDensity.current
    val shape = GalleryTokens.MenuShape

    if (active != null) {
        Box(
            Modifier
                .fillMaxSize()
                .pointerInput(active) {
                    detectTapGestures { active.onDismiss() }
                }
        )
    }

    if (shown == null) return

    val isRtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    val marginPx = with(density) { 10.dp.roundToPx() }
    val gapPx = with(density) { 6.dp.roundToPx() }
    val landscapeBottomSafePx = with(density) { 68.dp.roundToPx() }
    val anchorCenterXApprox = run {
        val local = shown.anchorInHost
        when {
            local != null && local != Rect.Zero -> (local.left + local.right) * 0.5f
            shown.anchorInWindow != Rect.Zero -> ((shown.anchorInWindow.left + shown.anchorInWindow.right) * 0.5f) - menuHost.rootOrigin.x
            else -> -1f
        }
    }
    val anchorCenterYApprox = run {
        val local = shown.anchorInHost
        when {
            local != null && local != Rect.Zero -> (local.top + local.bottom) * 0.5f
            shown.anchorInWindow != Rect.Zero -> ((shown.anchorInWindow.top + shown.anchorInWindow.bottom) * 0.5f) - menuHost.rootOrigin.y
            else -> 0f
        }
    }
    val expandUpward = menuHost.rootSize.height > 0 && anchorCenterYApprox > menuHost.rootSize.height * 0.5f
    val originX = when {
        anchorCenterXApprox >= 0f && menuHost.rootSize.width > 0 ->
            if (anchorCenterXApprox < menuHost.rootSize.width * 0.5f) 0.05f else 0.95f
        isRtl -> 0.05f
        else -> 0.95f
    }
    val menuOrigin = if (expandUpward) TransformOrigin(originX, 1f) else TransformOrigin(originX, 0f)
    Box(
        Modifier
            .fillMaxSize()
            .layout { measurable, constraints ->
                val maxW = constraints.maxWidth
                val maxH = constraints.maxHeight
                val isLandscape = maxW > maxH
                val bottomLimit = if (isLandscape) (maxH - landscapeBottomSafePx).coerceAtLeast(marginPx * 2) else (maxH - marginPx)
                val localAnchor = shown.anchorInHost
                val hasAnchor: Boolean
                val anchorLeft: Int
                val anchorRight: Int
                val anchorBottom: Int
                val anchorTop: Int
                if (localAnchor != null && localAnchor != Rect.Zero) {
                    hasAnchor = true
                    anchorLeft = localAnchor.left.roundToInt()
                    anchorRight = localAnchor.right.roundToInt()
                    anchorBottom = localAnchor.bottom.roundToInt()
                    anchorTop = localAnchor.top.roundToInt()
                } else if (shown.anchorInWindow != Rect.Zero) {
                    hasAnchor = true
                    val origin = menuHost.rootOrigin
                    anchorLeft = (shown.anchorInWindow.left - origin.x).roundToInt()
                    anchorRight = (shown.anchorInWindow.right - origin.x).roundToInt()
                    anchorBottom = (shown.anchorInWindow.bottom - origin.y).roundToInt()
                    anchorTop = (shown.anchorInWindow.top - origin.y).roundToInt()
                } else {
                    hasAnchor = false
                    anchorLeft = 0; anchorRight = 0; anchorBottom = 0; anchorTop = 0
                }
                val openAbove = hasAnchor && ((anchorTop + anchorBottom) / 2 > maxH / 2)
                val availMaxH = if (openAbove) {
                    (anchorTop - gapPx - marginPx).coerceAtLeast(120)
                } else if (isLandscape) {
                    val yBelowStart = if (hasAnchor) (anchorBottom + gapPx).coerceAtLeast(marginPx) else marginPx
                    (bottomLimit - yBelowStart).coerceAtLeast(120)
                } else {
                    (maxH - marginPx * 2).coerceAtLeast(120)
                }
                val loose = constraints.copy(minWidth = 0, minHeight = 0, maxHeight = availMaxH)
                val placeable = measurable.measure(loose)
                val maxX = (maxW - placeable.width - marginPx).coerceAtLeast(marginPx)
                val x = if (!hasAnchor) {
                    if (isRtl) marginPx else maxX
                } else if (isRtl) {
                    anchorLeft.coerceIn(marginPx, maxX)
                } else {
                    (anchorRight - placeable.width).coerceIn(marginPx, maxX)
                }
                val yBelowStart = (anchorBottom + gapPx).coerceAtLeast(marginPx)
                val yAbove = anchorTop - placeable.height - gapPx
                val y = when {
                    !hasAnchor -> marginPx
                    openAbove -> yAbove.coerceIn(marginPx, (maxH - placeable.height - marginPx).coerceAtLeast(marginPx))
                    yBelowStart + placeable.height <= bottomLimit -> yBelowStart
                    !isLandscape -> yAbove.coerceIn(marginPx, (maxH - placeable.height - marginPx).coerceAtLeast(marginPx))
                    else -> yBelowStart.coerceAtMost((bottomLimit - placeable.height).coerceAtLeast(marginPx))
                }
                layout(maxW, maxH) { placeable.place(x, y) }
            }
    ) {
        AnimatedVisibility(
            visibleState = visibleState,
            enter = Motion.menuEnter(spec.reduceMotion, menuOrigin),
            exit = Motion.menuExit(spec.reduceMotion, menuOrigin),
            label = "playerVideoGlassMenuOverlay"
        ) {
            val menuModifier = if (spec.isGlass) {
                Modifier
                    .width(IntrinsicSize.Max)
                    .widthIn(min = 180.dp, max = 280.dp)
                    .playerGlassSurface(
                        haze = null,
                        shape = shape,
                        solidColor = solidBg,
                        edge = GlassEdge.Outline,
                        useVideoGlassBackdrop = true,
                        backdropState = backdropState
                    )
            } else {
                Modifier
                    .width(IntrinsicSize.Max)
                    .widthIn(min = 180.dp, max = 280.dp)
                    .shadow(8.dp, shape, ambientColor = Color.Black.copy(alpha = 0.22f))
                    .clip(shape)
                    .background(solidBg, shape)
                    .border(0.75.dp, spec.solidBorder, shape)
            }
            CompositionLocalProvider(LocalContentColor provides MaterialTheme.colorScheme.onSurface) {
                Column(
                    modifier = menuModifier
                        .clickable(
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null,
                            onClick = {}
                        )
                        .verticalScroll(rememberScrollState())
                        .padding(vertical = 8.dp),
                    content = shown.content
                )
            }
        }
    }
}

/**
 * 2.4.0 (#21)：纯音频左上角格式徽标格式化器（纯逻辑，支持 JVM 单元测试）。
 * 彻底杜绝非 MP3 音频（FLAC/WAV/OGG/OPUS/M4A/AAC/ALAC/APE/WMA/AC-3/DTS/DSF 等）误显示为 `MP3`：
 * - 优先取 ExoPlayer `onTracksChanged` 运行期真实编码；
 * - 其次取 `MediaProbe` 真实容器与音轨信息；
 * - 在第 0 帧初始态（`isProvisional == true`）不盲信泛化回退 MIME `audio/mpeg`，优先按真实后缀与容器识别。
 */
internal object AudioFormatFormatter {

    fun formatTopBadge(
        info: MediaInfo,
        liveAudioTracks: List<com.agallary.av.media.TrackInfo>,
        displayName: String,
        subtitleName: String? = null,
        isProvisional: Boolean = false
    ): String {
        val ext = displayName.substringAfterLast('.', "").trim().lowercase(java.util.Locale.ROOT)
        val liveTrack = liveAudioTracks.firstOrNull { !MediaCapability.isUnknownMime(it.mime) }
        val probedTrack = info.audioTracks.firstOrNull { !MediaCapability.isUnknownMime(it.mime) }
        val chosenTrack = when {
            liveTrack != null -> liveTrack
            !isProvisional && probedTrack != null -> probedTrack
            probedTrack != null && (!probedTrack.mime.equals("audio/mpeg", true) || ext == "mp3" || ext.isEmpty()) ->
                probedTrack
            else -> null
        }

        val extDetected = com.agallary.av.media.MediaProbe.audioFormatFromExtension(ext)
        val rawContainer = info.container.trim()
        val containerIsGeneric = rawContainer.isEmpty() ||
            rawContainer.equals("AUDIO", true) ||
            rawContainer.equals("音频", true) ||
            rawContainer.equals("未知容器", true) ||
            rawContainer.equals("未知", true) ||
            rawContainer.equals("MP4 音频", true) ||
            (rawContainer.equals("MP3", true) && chosenTrack != null && !chosenTrack.mime.equals("audio/mpeg", true))

        val containerLabel = when {
            !containerIsGeneric -> normalizeContainerLabel(rawContainer)
            chosenTrack != null -> com.agallary.av.media.MediaProbe.audioFormatFromMime(chosenTrack.mime, ext)?.first
                ?: extDetected?.first
                ?: ""
            extDetected != null -> extDetected.first
            else -> ""
        }

        val codecLabel = chosenTrack?.let {
            MediaCapability.codecLabel(it.mime, it.codecTag, it.pcmEncoding)
        }.orEmpty()

        val parts = ArrayList<String>(3)
        if (containerLabel.isNotBlank()) parts.add(containerLabel)
        if (codecLabel.isNotBlank() && parts.none { it.equals(codecLabel, ignoreCase = true) }) {
            parts.add(codecLabel)
        }
        if (parts.isEmpty() && extDetected != null) {
            parts.add(extDetected.first)
        }
        if (!subtitleName.isNullOrBlank()) {
            parts.add("字幕: $subtitleName")
        }
        return parts.joinToString(" · ")
    }

    private fun normalizeContainerLabel(raw: String): String = when (raw.trim().lowercase(java.util.Locale.ROOT)) {
        "mp4 音频", "m4a", "m4b" -> "M4A"
        "ogg (opus)", "opus" -> "OPUS"
        "ogg (vorbis)", "ogg" -> "OGG"
        "asf (wma)", "wma" -> "WMA"
        "dsd (dsf)", "dsf" -> "DSF"
        "dsd (dff)", "dff" -> "DFF"
        "ac-3 / e-ac-3", "ac3" -> "AC-3"
        "flac" -> "FLAC"
        "wav" -> "WAV"
        "aac" -> "AAC"
        "alac" -> "ALAC"
        "ape" -> "APE"
        "dts" -> "DTS"
        "mp3" -> "MP3"
        else -> raw.trim().uppercase(java.util.Locale.ROOT)
    }
}

private fun playerMediaStoreDeleteSender(
    context: Context,
    uri: Uri,
    isVideo: Boolean,
    permanent: Boolean
): Result<android.content.IntentSender?> = runCatching {
    val collectionUri = playerMediaCollectionUri(uri, isVideo)
    if (android.os.Build.VERSION.SDK_INT >= 30) {
        val list = listOf(collectionUri)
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

/** 将 files 集合 Uri（content://media/<vol>/file/<id>）映射为 video / audio 集合 Uri 以兼容 createTrashRequest */
private fun playerMediaCollectionUri(uri: Uri, isVideo: Boolean): Uri {
    val seg = uri.pathSegments
    if (seg.size >= 3 && seg[1] == "file") {
        val id = seg.last().toLongOrNull() ?: return uri
        val base = if (isVideo) {
            android.provider.MediaStore.Video.Media.getContentUri(seg[0])
        } else {
            android.provider.MediaStore.Audio.Media.getContentUri(seg[0])
        }
        return android.content.ContentUris.withAppendedId(base, id)
    }
    return uri
}

private fun deletePlayerDocument(context: Context, uri: Uri): Result<Unit> = runCatching {
    when (uri.scheme) {
        "content" -> {
            val resolver = context.contentResolver
            var deleted = runCatching { resolver.delete(uri, null, null) }.getOrDefault(0)
            if (deleted <= 0 && android.provider.DocumentsContract.isDocumentUri(context, uri)) {
                deleted = if (android.provider.DocumentsContract.deleteDocument(resolver, uri)) 1 else 0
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
