package com.agallary.av.ui

import android.app.Activity
import android.content.Context
import android.net.Uri
import android.view.LayoutInflater
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material.icons.filled.Bookmark
import androidx.compose.material.icons.filled.BookmarkBorder
import androidx.compose.material.icons.filled.Forward10
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.LockOpen
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Replay10
import androidx.compose.material.icons.filled.Rotate90DegreesCcw
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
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
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.analytics.AnalyticsListener
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import com.agallary.R
import com.agallary.av.media.AudioMix
import com.agallary.av.media.MediaCapability
import com.agallary.av.media.MediaInfo
import com.agallary.model.Bookmark
import com.agallary.ui.ImmersiveMode
import com.agallary.model.RecentItem
import com.agallary.model.VideoDecodeMode
import com.agallary.util.AppLog
import com.agallary.util.ShareUtil
import io.github.anilbeesetti.nextlib.media3ext.ffdecoder.NextRenderersFactory
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import com.agallary.ui.theme.glassSurface
import kotlin.math.abs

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
    onExitApp: () -> Unit
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val settings by vm.settings.collectAsStateWithLifecycle()
    val bookmarks by vm.bookmarks.collectAsStateWithLifecycle()
    val scheme = MaterialTheme.colorScheme

    // ---- 可重建的状态：切换解码通道 / 换字幕时重建 ExoPlayer，位置与播放状态要带过去
    var rebuildKey by remember { mutableIntStateOf(0) }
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
    var positionMs by remember { mutableLongStateOf(0L) }
    var durationMs by remember { mutableLongStateOf(info.durationMs) }
    var speed by remember { mutableFloatStateOf(1f) }
    var rotation by remember { mutableStateOf(0) }
    var controlsVisible by remember { mutableStateOf(true) }
    var locked by remember { mutableStateOf(false) }
    var showInfo by remember { mutableStateOf(false) }
    var showMoreMenu by remember { mutableStateOf(false) }
    var showDecodeMenu by remember { mutableStateOf(false) }
    var showAudioSheet by remember { mutableStateOf(false) }
    var showSleepDialog by remember { mutableStateOf(false) }
    var sleepInput by remember { mutableStateOf("30") }
    /** 实时信息叠加层（帧率/码率） */
    var showStats by remember { mutableStateOf(false) }
    var fps by remember { mutableFloatStateOf(0f) }
    var videoKbps by remember { mutableIntStateOf(0) }
    var audioKbps by remember { mutableIntStateOf(0) }
    /** 音频页：点中间图标在"音符"与"波形"之间切换 */
    var showWaveform by remember { mutableStateOf(false) }

    var selectedAudio by remember { mutableStateOf<List<Int>>(emptyList()) }
    var extraVolume by remember { mutableFloatStateOf(0.7f) }
    var actualDecoder by remember { mutableStateOf<String?>(null) }
    /** 音频轨实际用的解码器（纯音频页的"硬件/软件解码"就靠它） */
    var actualAudioDecoder by remember { mutableStateOf<String?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var tracksVersion by remember { mutableIntStateOf(0) }
    var sleepEndAt by remember { mutableStateOf<Long?>(null) }
    var sleepLeftSec by remember { mutableLongStateOf(0L) }
    var inPip by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val extraPlayers = remember { mutableStateListOf<ExoPlayer>() }

    // 帧计数：AnalyticsListener 给的是累计值，按时间差算实时帧率
    var frameCounter by remember { mutableIntStateOf(0) }
    var lastFrameCount by remember { mutableIntStateOf(0) }
    var lastFrameAt by remember { mutableLongStateOf(0L) }

    val player = remember(uri, rebuildKey) {
        val mediaItem = buildMediaItem(uri, subtitleUri)
        val factory = NextRenderersFactory(context)
            .setExtensionRendererMode(DefaultRenderersFactory.EXTENSION_RENDERER_MODE_ON)
            .setEnableDecoderFallback(true)
            .setMediaCodecSelector(MediaCapability.BoundarySelector(decision))

        ExoPlayer.Builder(context)
            .setRenderersFactory(factory)
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(C.USAGE_MEDIA)
                    .setContentType(C.AUDIO_CONTENT_TYPE_MOVIE)
                    .build(),
                /* handleAudioFocus = */ true
            )
            .setHandleAudioBecomingNoisy(true)
            .build()
            .apply {
                // Media3 自带 Extractor 不认 Ogg / ASF(WMV) / MPEG-PS，这几类交给 FFmpeg 解封装；
                // 其余容器仍走默认路径，避免影响已经验证过的 MP4/MKV/TS。
                val ffContainer = info.container.contains("Ogg") ||
                    info.container.contains("ASF") ||
                    info.container.contains("MPEG-PS")
                if (ffContainer) {
                    runCatching {
                        val ff = io.github.anilbeesetti.nextlib.media3ext.ffdecoder.FfmpegMediaSourceFactory(
                            androidx.media3.datasource.DefaultDataSource.Factory(context)
                        )
                        setMediaSource(ff.createMediaSource(mediaItem))
                    }.onFailure {
                        com.agallary.util.AppLog.e("FFmpeg 解封装失败，回退默认：${it.message}")
                        setMediaItem(mediaItem)
                    }
                } else {
                    setMediaItem(mediaItem)
                }
                if (pendingSeek > 0) seekTo(pendingSeek)
                prepare()
                playWhenReady = playAfterRebuild
                var audioOverrideApplied = false
                addListener(object : Player.Listener {
                    override fun onIsPlayingChanged(playing: Boolean) {
                        isPlaying = playing
                    }

                    override fun onPlaybackStateChanged(state: Int) {
                        if (state == Player.STATE_READY) durationMs = duration.coerceAtLeast(0L)
                        if (state == Player.STATE_ENDED) vm.forgetPosition(uri.toString())
                    }

                    override fun onTracksChanged(tracks: Tracks) {
                        tracksVersion++
                        if (selectedAudio.isNotEmpty() && !audioOverrideApplied) {
                            val flat = AudioMix.flatten(tracks)
                            val index = selectedAudio.first()
                            if (index < flat.size) {
                                val (group, track) = flat[index]
                                trackSelectionParameters = trackSelectionParameters
                                    .buildUpon()
                                    .clearOverridesOfType(C.TRACK_TYPE_AUDIO)
                                    .addOverride(TrackSelectionOverride(group.mediaTrackGroup, track))
                                    .build()
                                audioOverrideApplied = true
                            }
                        }
                    }

                    override fun onPlayerError(e: PlaybackException) {
                        error = e.errorCodeName + "：" + (e.message ?: "")
                        AppLog.e("播放失败：${e.errorCodeName} ${e.message}")
                    }
                })
                // 逐帧回调：每帧"即将渲染"时触发，是 Media3 里唯一真正的逐帧钩子。
                // （onVideoFrameProcessingOffset 只有部分渲染链路会回调，实测拿不到数据）
                setVideoFrameMetadataListener { _, _, _, _ -> frameCounter++ }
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

                    override fun onVideoFrameProcessingOffset(
                        eventTime: AnalyticsListener.EventTime,
                        totalProcessingOffsetUs: Long,
                        frameCount: Int
                    ) {
                        frameCounter = frameCount
                    }
                })
            }
    }

    fun rebuild(channel: MediaCapability.Channel?, subtitle: Uri?, subtitleLabel: String?) {
        pendingSeek = player.currentPosition.coerceAtLeast(0L)
        playAfterRebuild = player.isPlaying
        channelOverride = channel
        subtitleUri = subtitle
        subtitleName = subtitleLabel
        error = null
        actualDecoder = null
        rebuildKey++
    }

    LaunchedEffect(player) {
        var ticks = 0
        while (true) {
            positionMs = player.currentPosition.coerceAtLeast(0L)
            // 每 5 秒落一次盘：即使进程被杀，也能从最近的进度续上
            if (++ticks % 10 == 0 && player.isPlaying) {
                vm.rememberPosition(uri.toString(), positionMs, durationMs)
            }
            delay(500)
        }
    }

    /**
     * 书签续播：带书签的媒体打开后直接跳到上次记录的进度。
     * 只做一次 —— 切解码通道会重建 player，不能每次都往回跳。
     * 进度太靠前（< 1.5 秒）就不跳，否则等于没记。
     */
    var resumedOnce by remember(uri) { mutableStateOf(false) }
    val resumePositions by vm.resumePositions.collectAsStateWithLifecycle()
    LaunchedEffect(player, bookmarks, resumePositions) {
        if (resumedOnce) return@LaunchedEffect
        // 等 DataStore 首帧读完（否则会拿着空表把"没有记录"当成结论）
        delay(300)
        val key = uri.toString()
        val fromBookmark = bookmarks.firstOrNull { it.uri == key }?.positionMs ?: 0L
        val fromResume = if (settings.resumePlayback) resumePositions[key] ?: 0L else 0L
        // 书签是用户显式标的，优先；自动续播只是兜底
        val start = if (fromBookmark > 1500) fromBookmark else fromResume
        resumedOnce = true
        if (start > 1500) {
            player.seekTo(start)
            AppLog.i("续播：从 ${start / 1000} 秒继续（${if (fromBookmark > 1500) "书签" else "上次进度"}）")
        }
    }

    // 离开播放页时再落一次盘（轮询是 5 秒一次，可能差最后几秒）
    DisposableEffect(Unit) {
        onDispose {
            runCatching {
                vm.rememberPosition(
                    uri.toString(),
                    player.currentPosition.coerceAtLeast(0L),
                    player.duration.coerceAtLeast(0L)
                )
            }
        }
    }

    // 最近打开：视频/音频也要进历史（之前只有图片会进）
    LaunchedEffect(uri) {
        vm.rememberOpen(
            RecentItem(
                uri = uri.toString(),
                displayName = displayName,
                width = info.video?.width ?: 0,
                height = info.video?.height ?: 0,
                sizeBytes = info.sizeBytes,
                timestamp = System.currentTimeMillis(),
                badge = info.video?.mime?.substringAfter('/')?.uppercase() ?: "音频"
            )
        )
    }

    // 实时信息：只有叠加层打开时才每秒算一次，避免无谓开销
    LaunchedEffect(showStats, player) {
        lastFrameAt = android.os.SystemClock.elapsedRealtime()
        lastFrameCount = frameCounter
        while (showStats) {
            val now = android.os.SystemClock.elapsedRealtime()
            val dt = (now - lastFrameAt).coerceAtLeast(1)
            val delta = frameCounter - lastFrameCount
            if (info.hasVideo) {
                // 优先用实测帧计数（Media3 的 onVideoFrameProcessingOffset）；
                // 部分内核/渲染链路不回调这个事件，退回"声明帧率 × 当前倍速"。
                val measured = if (delta > 0) delta * 1000f / dt else 0f
                val declared = (info.video?.frameRate ?: 0f).takeIf { it > 0f }
                    ?: (runCatching { player.videoFormat?.frameRate }.getOrNull() ?: 0f)
                val nominal = declared * player.playbackParameters.speed
                fps = when {
                    !player.isPlaying -> 0f
                    measured > 0.5f -> measured
                    else -> nominal
                }
            }
            // 本地文件 Format.bitrate 多半是 0，退回 MediaProbe 的估算值（文件大小/时长），
            // 否则这两个数字永远显示"—"。轨道切换时仍会跟着变（player.videoFormat 会更新）。
            val liveV = runCatching { player.videoFormat?.bitrate }.getOrNull() ?: 0
            val liveA = runCatching { player.audioFormat?.bitrate }.getOrNull() ?: 0
            videoKbps = ((if (liveV > 0) liveV else (info.video?.bitrate ?: 0)) / 1000)
            audioKbps = ((if (liveA > 0) liveA else (info.audioTracks.firstOrNull()?.bitrate ?: 0)) / 1000)
            lastFrameAt = now
            lastFrameCount = frameCounter
            delay(1000)
        }
    }

    LaunchedEffect(Unit) {
        val activity = context as? Activity
        while (true) {
            inPip = activity?.isInPictureInPictureMode == true
            delay(400)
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

    DisposableEffect(player) { onDispose { player.release() } }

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
                )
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
                    val drift = player.currentPosition - extra.currentPosition
                    if (abs(drift) > 300) extra.seekTo(player.currentPosition)
                }
            }
        }
    }

    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_STOP) player.pause()
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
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

    // 播放页进入即全屏（状态栏/导航栏隐藏，边缘上滑临时唤出）
    val isAudioOnlyForBars = !info.hasVideo
    // 控件可见 → 显示状态栏；隐藏控件（沉浸观感）→ 收起；纯音频始终显示状态栏
    ImmersiveMode(enabled = !controlsVisible && !isAudioOnlyForBars)

    val bookmarked = bookmarks.any { it.uri == uri.toString() }
    val isAudioOnly = !info.hasVideo

    // 旋转时把整块内容（视频 + 控件）一起转，解决"视频转了控件没转"的问题。
    // 90/270 时给容器换成交换后的尺寸，转完正好填满屏幕。
    BoxWithConstraints(
        Modifier
            .fillMaxSize()
            .background(if (isAudioOnly) scheme.background else Color.Black)
    ) {
        val rotated = rotation % 180 != 0
        Box(
            Modifier
                .then(if (rotated) Modifier.size(maxHeight, maxWidth) else Modifier.fillMaxSize())
                .align(Alignment.Center)
                .graphicsLayer { rotationZ = rotation.toFloat() }
                .clickable(enabled = !locked && !inPip) { controlsVisible = !controlsVisible }
        ) {
        // 纯音频不需要 Surface：不放 PlayerView，背景才能跟着主题走
        if (info.hasVideo) AndroidView(
            factory = {
                (LayoutInflater.from(context).inflate(R.layout.view_player, null) as PlayerView).apply {
                    useController = false
                    setShutterBackgroundColor(android.graphics.Color.BLACK)
                    resizeMode = AspectRatioFrameLayout.RESIZE_MODE_FIT
                    setPlayer(player)
                }
            },
            update = {
                it.player = player
                // 旋转 90/270 时用 ZOOM 铺满整屏（居中裁剪），FIT 会留两条大黑边
                val target = if (rotated) AspectRatioFrameLayout.RESIZE_MODE_ZOOM
                else AspectRatioFrameLayout.RESIZE_MODE_FIT
                if (it.resizeMode != target) it.resizeMode = target
            },
            modifier = Modifier.fillMaxSize()
        )

        // 音频：中间是"音符 / 波形"开关，点一下切换（不再显示解码说明文字）
        if (isAudioOnly && !inPip) {
            Column(
                Modifier.align(Alignment.Center),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Box(
                    Modifier
                        .size(140.dp)
                        .clip(CircleShape)
                        .clickable { showWaveform = !showWaveform },
                    contentAlignment = Alignment.Center
                ) {
                    if (showWaveform) {
                        Waveform(playing = isPlaying, color = scheme.primary)
                    } else {
                        Icon(
                            Icons.Default.MusicNote,
                            contentDescription = "切换到波形",
                            tint = scheme.onBackground,
                            modifier = Modifier.size(72.dp)
                        )
                    }
                }
                Spacer(Modifier.height(10.dp))
                Text(
                    displayName,
                    color = scheme.onBackground,
                    fontSize = 15.sp,
                    fontWeight = FontWeight.Medium,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(horizontal = 40.dp)
                )
            }
        }

        error?.let { message ->
            Surface(
                modifier = Modifier.align(Alignment.Center).padding(24.dp),
                color = scheme.surface,
                shape = RoundedCornerShape(14.dp)
            ) {
                Column(Modifier.padding(20.dp)) {
                    Text("无法播放", color = scheme.onSurface, fontWeight = FontWeight.SemiBold)
                    Spacer(Modifier.height(8.dp))
                    Text(message, color = scheme.onSurfaceVariant, fontSize = 12.sp)
                    Spacer(Modifier.height(12.dp))
                    Row {
                        Text(
                            "试软解",
                            color = scheme.primary,
                            fontSize = 13.sp,
                            modifier = Modifier.clickable {
                                rebuild(MediaCapability.Channel.SOFTWARE, subtitleUri, subtitleName)
                            }
                        )
                        Spacer(Modifier.width(20.dp))
                        Text(
                            "试硬解",
                            color = scheme.primary,
                            fontSize = 13.sp,
                            modifier = Modifier.clickable {
                                rebuild(MediaCapability.Channel.HARDWARE, subtitleUri, subtitleName)
                            }
                        )
                    }
                }
            }
        }

        // 实时信息叠加层：无底色，控制条隐藏时也不消失
        if (showStats && !inPip) {
            Column(
                Modifier
                    .align(Alignment.TopStart)
                    .statusBarsPadding()
                    .padding(start = 14.dp, top = if (controlsVisible) 76.dp else 14.dp)
            ) {
                if (info.hasVideo) {
                    StatLine("帧率", if (fps > 0.05f) "%.1f fps".format(fps) else "—")
                    StatLine("视频码率", if (videoKbps > 0) "$videoKbps kbps" else "—")
                }
                StatLine("音频码率", if (audioKbps > 0) "$audioKbps kbps" else "—")
            }
        }

        // 锁：解锁时是两侧的半透明小锁；锁上后只留一个解锁按钮
        if (!inPip) {
            val lockModifier = Modifier
                .align(if (isAudioOnly) Alignment.CenterStart else Alignment.CenterStart)
                .padding(12.dp)
            if (locked) {
                Surface(color = scheme.surface, shape = CircleShape, modifier = lockModifier) {
                    IconButton(onClick = { locked = false; controlsVisible = true }) {
                        Icon(Icons.Default.Lock, contentDescription = "解锁", tint = scheme.onSurface)
                    }
                }
            } else if (controlsVisible) {
                Surface(color = scheme.surfaceVariant, shape = CircleShape, modifier = lockModifier) {
                    IconButton(onClick = { locked = true; controlsVisible = false }) {
                        Icon(
                            Icons.Default.LockOpen,
                            contentDescription = "锁定交互",
                            tint = scheme.onSurfaceVariant
                        )
                    }
                }
            }
        }

        if (locked) return@Box

        // 控件显隐：淡入淡出（统一的 Motion 令牌）；毛玻璃下是不模糊的半透明着色（视频每帧都变，不做实时模糊）
        androidx.compose.animation.AnimatedVisibility(
            visible = controlsVisible && !inPip,
            enter = androidx.compose.animation.fadeIn(com.agallary.ui.theme.Motion.standard(com.agallary.ui.theme.Motion.SHORT)),
            exit = androidx.compose.animation.fadeOut(com.agallary.ui.theme.Motion.exit()),
            modifier = Modifier.fillMaxSize(),
            label = "playerChrome"
        ) {
        Box(Modifier.fillMaxSize()) {
            // 顶部：第一行只放文件名；第二行左边是格式/编码/解码方式，右边是交互按钮
            Column(
                Modifier
                    .fillMaxWidth()
                    .glassSurface(null, solidColor = scheme.surface)
                    .statusBarsPadding()
            ) {
                Row(
                    Modifier
                        .fillMaxWidth()
                        .padding(start = 2.dp, end = 12.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    IconButton(onClick = onBack) {
                        Icon(Icons.Default.ArrowBack, contentDescription = "返回", tint = scheme.onSurface)
                    }
                    Text(
                        displayName,
                        color = scheme.onSurface,
                        fontSize = 15.sp,
                        fontWeight = FontWeight.Medium,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f)
                    )
                }

                Row(
                    Modifier
                        .fillMaxWidth()
                        .padding(start = 12.dp, end = 2.dp, bottom = 2.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(
                        Modifier
                            .weight(1f)
                            .clickable { showStats = !showStats },
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            buildString {
                                append(info.container)
                                info.video?.let {
                                    append(" · ").append(MediaCapability.codecLabel(it.mime))
                                    // 杜比视界：设备没有 DV 解码器时普通 HEVC 解出来会偏绿，先如实标注
                                    if (it.dolbyVision) append(" · 杜比视界")
                                }
                                info.audioTracks.firstOrNull()?.let {
                                    append(" · ").append(MediaCapability.codecLabel(it.mime))
                                }
                                subtitleName?.let { append(" · 字幕: ").append(it) }
                            },
                            color = scheme.onSurfaceVariant,
                            fontSize = 11.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f, fill = false)
                        )
                        Spacer(Modifier.width(8.dp))
                        Box {
                            Text(
                                decodeLabel(
                                    decision,
                                    if (info.hasVideo) actualDecoder else actualAudioDecoder
                                ),
                                color = scheme.primary,
                                fontSize = 11.sp,
                                fontWeight = FontWeight.SemiBold,
                                modifier = Modifier
                                    .clip(RoundedCornerShape(4.dp))
                                    .background(scheme.surfaceVariant)
                                    .clickable { showDecodeMenu = true }
                                    .padding(horizontal = 6.dp, vertical = 2.dp)
                            )
                            DropdownMenu(
                                expanded = showDecodeMenu,
                                onDismissRequest = { showDecodeMenu = false },
                                containerColor = scheme.surface
                            ) {
                                listOf(
                                    "自动判断" to null,
                                    "硬件解码" to MediaCapability.Channel.HARDWARE,
                                    "软件解码" to MediaCapability.Channel.SOFTWARE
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
                    IconButton(onClick = {
                        ShareUtil.share(
                            context, uri,
                            if (info.hasVideo) "video/*" else "audio/*",
                            displayName
                        )
                    }) {
                        Icon(Icons.Default.Share, contentDescription = "分享", tint = scheme.onSurface)
                    }
                    if (settings.bookmarksEnabled) {
                        IconButton(onClick = {
                            vm.toggleBookmark(
                                Bookmark(
                                    uri = uri.toString(),
                                    displayName = displayName,
                                    kind = if (info.hasVideo) "VIDEO" else "AUDIO",
                                    positionMs = player.currentPosition,
                                    durationMs = durationMs,
                                    sizeBytes = info.sizeBytes
                                ),
                                if (bookmarked) uri.toString() else null
                            )
                        }) {
                            Icon(
                                if (bookmarked) Icons.Default.Bookmark else Icons.Default.BookmarkBorder,
                                contentDescription = if (bookmarked) "取消收藏" else "收藏",
                                tint = if (bookmarked) Color(0xFFFFC857) else scheme.onSurface
                            )
                        }
                    }
                    IconButton(onClick = { showInfo = true }) {
                        Icon(Icons.Default.Info, contentDescription = "媒体信息", tint = scheme.onSurface)
                    }
                    Box {
                        IconButton(onClick = { showMoreMenu = true }) {
                            Icon(Icons.Default.MoreVert, contentDescription = "更多", tint = scheme.onSurface)
                        }
                        DropdownMenu(
                            expanded = showMoreMenu,
                            onDismissRequest = { showMoreMenu = false },
                            containerColor = scheme.surface
                        ) {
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
                            if (info.hasVideo) {
                                DropdownMenuItem(
                                    text = { Text("小窗播放") },
                                    onClick = {
                                        showMoreMenu = false
                                        scope.launch {
                                            delay(400)
                                            onEnterPip()
                                        }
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
                                    copyText(context, uri.toString())
                                }
                            )
                        }
                    }
                }
            }

            // 底部：进度 + 主控（不透明）
            Column(
                Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    .glassSurface(null, solidColor = scheme.surface, edge = com.agallary.ui.theme.GlassEdge.Top)
                    .navigationBarsPadding()
                    .padding(horizontal = 12.dp, vertical = 6.dp)
            ) {
                Slider(
                    value = if (durationMs > 0) (positionMs.toFloat() / durationMs).coerceIn(0f, 1f) else 0f,
                    onValueChange = { fraction ->
                        if (durationMs > 0) {
                            val target = (fraction * durationMs).toLong()
                            positionMs = target
                            player.seekTo(target)
                            extraPlayers.forEach { runCatching { it.seekTo(target) } }
                        }
                    },
                    modifier = Modifier.fillMaxWidth()
                )
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Text("${fmt(positionMs)} / ${fmt(durationMs)}", color = scheme.onSurfaceVariant, fontSize = 12.sp)
                    if (sleepLeftSec > 0) {
                        Text("睡眠 ${fmtShort(sleepLeftSec)}", color = scheme.onSurfaceVariant, fontSize = 12.sp)
                    }
                }
                Row(
                    Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.Center
                ) {
                    if (info.hasVideo) {
                        RotateChip(rotation) { rotation = (rotation + 90) % 360 }
                        Spacer(Modifier.width(6.dp))
                    }
                    IconButton(onClick = {
                        val target = (player.currentPosition - 10_000).coerceAtLeast(0)
                        player.seekTo(target)
                        extraPlayers.forEach { runCatching { it.seekTo(target) } }
                    }) {
                        Icon(Icons.Default.Replay10, contentDescription = "后退 10 秒", tint = scheme.onSurface)
                    }
                    Spacer(Modifier.width(10.dp))
                    Box(
                        Modifier
                            .size(52.dp)
                            .clip(CircleShape)
                            .background(scheme.surfaceVariant)
                            .clickable {
                                if (player.isPlaying) {
                                    player.pause()
                                } else {
                                    // 播到结尾后按播放键要从头放，否则画面停在最后一帧不动
                                    if (player.playbackState == Player.STATE_ENDED) {
                                        player.seekTo(0)
                                        extraPlayers.forEach { runCatching { it.seekTo(0) } }
                                    }
                                    player.play()
                                }
                            },
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            if (isPlaying) Icons.Default.Pause else Icons.Default.PlayArrow,
                            contentDescription = if (isPlaying) "暂停" else "播放",
                            tint = scheme.onSurface,
                            modifier = Modifier.size(30.dp)
                        )
                    }
                    Spacer(Modifier.width(10.dp))
                    IconButton(onClick = {
                        val target = player.currentPosition + 10_000
                        player.seekTo(target)
                        extraPlayers.forEach { runCatching { it.seekTo(target) } }
                    }) {
                        Icon(Icons.Default.Forward10, contentDescription = "前进 10 秒", tint = scheme.onSurface)
                    }
                    Spacer(Modifier.width(6.dp))
                    SpeedChip(speed) { newSpeed ->
                        speed = newSpeed
                        player.setPlaybackSpeed(newSpeed)
                    }
                }
            }
        }
        }

        if (showInfo) {
            MediaInfoSheet(
                info = info,
                decision = decision,
                actualDecoder = actualDecoder,
                name = displayName,
                onDismiss = { showInfo = false }
            )
        }

        if (showAudioSheet) {
            AudioTrackSheet(
                player = player,
                tracksVersion = tracksVersion,
                selected = selectedAudio,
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

        // 睡眠定时：用户自己填分钟数，不预设
        if (showSleepDialog) {
            com.agallary.ui.components.GlassAlertDialog(
                onDismissRequest = { showSleepDialog = false },
                title = { Text("睡眠定时") },
                text = {
                    Column {
                        Text(
                            if (sleepLeftSec > 0) "当前剩余 ${fmtShort(sleepLeftSec)}" else "到点会暂停播放并退出",
                            fontSize = 12.sp,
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
                                fontSize = 13.sp,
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

// ---------------------------------------------------------------- 媒体项（含外挂字幕）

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
    selected: List<Int>,
    extraVolume: Float,
    onVolume: (Float) -> Unit,
    onApply: (List<Int>) -> Unit,
    onDismiss: () -> Unit
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val tracks = remember(tracksVersion) { AudioMix.flatten(player.currentTracks) }
    var picked by remember(selected) { mutableStateOf(selected) }

    com.agallary.ui.components.GlassBottomSheet(onDismissRequest = onDismiss, sheetState = sheetState) {
        Column(
            Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp)
                .padding(bottom = 24.dp)
        ) {
            Text("音轨", fontWeight = FontWeight.SemiBold, fontSize = 17.sp)
            Spacer(Modifier.height(4.dp))
            Text(
                "可多选：勾选多条会同时播放（系统混音），最多 ${1 + AudioMix.MAX_EXTRA_TRACKS} 条",
                fontSize = 11.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Spacer(Modifier.height(10.dp))

            if (tracks.isEmpty()) {
                Text("这个文件没有可切换的音轨", fontSize = 13.sp)
            }

            tracks.forEachIndexed { index, ref ->
                val format = ref.format
                val checked = picked.contains(index)
                val label = buildString {
                    append(format.label ?: format.language ?: "音轨 ${index + 1}")
                    if (format.channelCount > 0) append(" · ${format.channelCount} 声道")
                    format.sampleMimeType?.let { append(" · ").append(MediaCapability.codecLabel(it)) }
                }
                Row(
                    Modifier
                        .fillMaxWidth()
                        .clickable {
                            picked = when {
                                checked -> picked - index
                                picked.size >= 1 + AudioMix.MAX_EXTRA_TRACKS -> picked
                                else -> picked + index
                            }
                        }
                        .padding(vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Checkbox(checked = checked, onCheckedChange = null)
                    Spacer(Modifier.width(8.dp))
                    Text(label, fontSize = 14.sp)
                }
            }

            if (picked.size > 1) {
                Spacer(Modifier.height(10.dp))
                Text("附加音轨音量 ${(extraVolume * 100).toInt()}%", fontSize = 12.sp)
                Slider(
                    value = extraVolume,
                    onValueChange = onVolume,
                    valueRange = 0.1f..1f,
                    modifier = Modifier.fillMaxWidth()
                )
                Text(
                    "多条音轨同时播放容易削顶，附加轨默认压到 70%",
                    fontSize = 11.sp,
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
            color = Color.White.copy(alpha = 0.75f),
            fontSize = 12.sp,
            style = androidx.compose.ui.text.TextStyle(shadow = androidx.compose.ui.graphics.Shadow(
                color = Color.Black, offset = Offset(1f, 1f), blurRadius = 3f
            ))
        )
        Text(
            value,
            color = Color.White,
            fontSize = 12.sp,
            fontWeight = FontWeight.Medium,
            style = androidx.compose.ui.text.TextStyle(shadow = androidx.compose.ui.graphics.Shadow(
                color = Color.Black, offset = Offset(1f, 1f), blurRadius = 3f
            ))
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
private fun RotateChip(rotation: Int, onClick: () -> Unit) {
    val scheme = MaterialTheme.colorScheme
    Text(
        text = if (rotation == 0) "旋转" else "${rotation}°",
        color = scheme.onSurface,
        fontSize = 13.sp,
        modifier = Modifier
            .clip(RoundedCornerShape(8.dp))
            .background(scheme.surfaceVariant)
            .clickable(onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 6.dp)
    )
}

@Composable
private fun SpeedChip(current: Float, onPick: (Float) -> Unit) {
    var expanded by remember { mutableStateOf(false) }
    val presets = listOf(0.25f, 0.5f, 0.75f, 1f, 1.25f, 1.5f, 2f, 3f)
    val scheme = MaterialTheme.colorScheme
    Box {
        Text(
            if (current == 1f) "倍速" else "${trimSpeed(current)}×",
            color = scheme.onSurface,
            fontSize = 13.sp,
            modifier = Modifier
                .clip(RoundedCornerShape(8.dp))
                .background(scheme.surfaceVariant)
                .clickable { expanded = true }
                .padding(horizontal = 10.dp, vertical = 6.dp)
        )
        DropdownMenu(
            expanded = expanded,
            onDismissRequest = { expanded = false },
            containerColor = scheme.surface
        ) {
            presets.forEach { s ->
                DropdownMenuItem(
                    text = { Text(if (s == 1f) "1×（正常）" else "${trimSpeed(s)}×") },
                    onClick = {
                        expanded = false
                        onPick(s)
                    }
                )
            }
        }
    }
}

private fun trimSpeed(v: Float): String =
    if (v == v.toInt().toFloat()) v.toInt().toString() else v.toString()

/**
 * 解码方式只显示"真实"结果：拿到实际解码器名就按它判断，拿不到才退回判定结果。
 */
private fun decodeLabel(decision: MediaCapability.Decision, actual: String?): String {
    val name = actual
    return when {
        name != null && isSoftwareCodec(name) -> "软件解码"
        name != null -> "硬件解码"
        decision.channel == MediaCapability.Channel.SOFTWARE -> "软件解码"
        decision.channel == MediaCapability.Channel.HARDWARE -> "硬件解码"
        decision.channel == MediaCapability.Channel.NONE -> "无需解码"
        else -> "无法解码"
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
