package com.agallary.av.ui

import android.net.Uri
import android.view.TextureView
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import com.agallary.util.AppLog

/**
 * 实况照片的"原地播放"：把内嵌视频直接盖在照片位置上播，不带任何播放器控件。
 *
 * 播放视图用 `PlayerView`（SurfaceView + AspectRatioFrameLayout）：
 * 容器尺寸由调用方按"照片矩形 → 视频比例"预先算成**视频精确的显示矩形**，
 * 所以 PlayerView 内部 FIT 之后正好铺满容器，既不会贴角、也不会留黑边。
 * 试过 `TextureView`（可透明、可截图），但它的 SurfaceTexture 缓冲区按视频原始像素分配，
 * 和 view 尺寸不匹配时视频会原样贴在 View 的一角（用户报的"只在右上角一小部分"就是这个），
 * 手动 setTransform 在不同机型上时序又不稳，最终回到 PlayerView。
 *
 * @param loop 由设置项「动图循环播放」决定；false 时播一遍就回调 [onFinished]
 * @param statsSink 实时统计回调：帧率 / 视频码率 / 音频码率
 */
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
@Composable
fun MotionPhotoPlayer(
    uri: Uri,
    loop: Boolean,
    onFinished: () -> Unit,
    /** 首次进入 READY（首帧可显示）时回调，用于收掉"加载中"提示 */
    onReady: () -> Unit = {},
    statsSink: ((Float, Int, Int) -> Unit)? = null,
    /** 主照片的宽高比（已按 rotation 交换过）。视频要"贴在照片的显示矩形里" */
    photoAspect: Float = 0f,
    /** 看图页当前的旋转角（0/90/180/270）。视频要跟着一起转，并交换宽高 */
    rotation: Int = 0,
    /** 图片当前的缩放倍数（1 = 铺满）；视频要一起缩放 */
    zoomScale: Float = 1f,
    /** 图片当前的平移量（像素）；视频要一起平移 */
    zoomOffsetX: Float = 0f,
    zoomOffsetY: Float = 0f,
    /** 容器没写 bitrate 时的兜底（由 MediaProbe 按"文件大小/时长"估算） */
    fallbackVideoKbps: Int = 0,
    fallbackAudioKbps: Int = 0,
    /** 非空时启用零拷贝切片流式播放（直接按 [offset, offset+length) 读取原文件，免 8K/100MB 落盘拷贝） */
    segment: com.agallary.av.media.MotionPhoto.Segment? = null,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val finish by rememberUpdatedState(onFinished)
    val stats by rememberUpdatedState(statsSink)

    var textureRef by remember { mutableStateOf<TextureView?>(null) }
    val rotationNow by rememberUpdatedState(rotation)
    // 视频原始尺寸与视觉宽高比（含 pixelWidthHeightRatio 与 unappliedRotationDegrees 校正）
    var videoW by remember { mutableStateOf(0) }
    var videoH by remember { mutableStateOf(0) }
    var videoVisualAspect by remember { mutableStateOf(0f) }

    /**
     * 只做「让整个 TextureView 图层绕自己中心转 rotation 度」。
     *
     * 为什么不用 setTransform(Matrix) 旋转内容（ExoPlayer issue #3275 的推荐做法）：
     * ExoPlayer 会在 onVideoSizeChanged / onSurfaceTextureSizeChanged 里自己 updateMatrix，
     * 我们在它之后设的矩阵随时可能被覆盖。实测 180° 时矩阵被冲掉，视频既没转、位置也偏了
     * （画面里出现"两个火锅"）。View 的 rotation 是 RenderNode 属性，ExoPlayer 不会碰，
     * 一次设置就一直有效。
     *
     * 前提：View 的尺寸必须**等于旋转前的视频显示矩形**（比例 = 视频比例），
     * 这样 ExoPlayer 的 fit 正好 1:1 填满，不会有任何裁剪或变形。
     */
    fun applyRotation(tv: TextureView) {
        if (tv.rotation == rotationNow.toFloat()) return
        tv.rotation = rotationNow.toFloat()
        AppLog.i("实况旋转：view.rotation=${tv.rotation} view=${tv.width}x${tv.height} video=${videoW}x${videoH}")
    }

    val bitrateTracker = remember(uri, segment) { com.agallary.av.media.LiveBitrateTracker() }
    // 主通道若遇硬解/初始化异常（ERROR_CODE_DECODER_INIT_FAILED 等），自动单次切换系统软解（c2.android.av1-dav1d.decoder 等）重试
    var retryWithSoftwareMediaCodec by remember(uri, segment) { mutableStateOf(false) }
    var readySent by remember(uri, segment) { mutableStateOf(false) }

    val player = remember(uri, segment, retryWithSoftwareMediaCodec) {
        bitrateTracker.reset()
        val codecSelector = if (retryWithSoftwareMediaCodec) {
            com.agallary.av.media.SoftwarePreferredMediaCodecSelector()
        } else {
            com.agallary.av.media.Av1PreferredMediaCodecSelector()
        }
        val renderersFactory = com.agallary.av.media.LiveBitrateRenderersFactory(context, bitrateTracker)
            .setExtensionRendererMode(androidx.media3.exoplayer.DefaultRenderersFactory.EXTENSION_RENDERER_MODE_ON)
            .setEnableDecoderFallback(true)
            .setMediaCodecSelector(codecSelector)
        // 放宽视频分辨率与硬解能力限制，避免 8K HEVC / 10-bit HEVC / 小米 AV1 实况轨被 TrackSelector 直接丢弃
        val trackSelector = androidx.media3.exoplayer.trackselection.DefaultTrackSelector(context).apply {
            setParameters(
                buildUponParameters()
                    .setExceedVideoConstraintsIfNecessary(true)
                    .setExceedRendererCapabilitiesIfNecessary(true)
            )
        }
        val extractorsFactory = com.agallary.av.media.MeteringExtractorsFactory(
            delegate = androidx.media3.extractor.DefaultExtractorsFactory(),
            tracker = bitrateTracker
        )
        val useSlice = segment != null
        val dataSourceFactory: androidx.media3.datasource.DataSource.Factory = if (useSlice) {
            com.agallary.av.media.MotionPhotoSliceDataSource.Factory(context, uri, segment!!)
        } else {
            androidx.media3.datasource.DefaultDataSource.Factory(context)
        }
        AppLog.i(
            "[MotionPhoto] play_start mode=${if (useSlice) "slice" else "extract"} " +
                "brand=${segment?.brand?.name ?: "?"} protocol=${segment?.protocol?.name ?: "?"} " +
                "offset=${segment?.offset ?: 0L} length=${segment?.length ?: 0L} swRetry=$retryWithSoftwareMediaCodec"
        )
        ExoPlayer.Builder(context)
            .setRenderersFactory(renderersFactory)
            .setTrackSelector(trackSelector)
            .setMediaSourceFactory(
                androidx.media3.exoplayer.source.DefaultMediaSourceFactory(dataSourceFactory, extractorsFactory)
            )
            .build()
            .apply {
                setMediaItem(MediaItem.fromUri(uri))
                playWhenReady = true
                prepare()
            }
    }

    LaunchedEffect(rotation) {
        textureRef?.let { tv -> applyRotation(tv) }
    }

    LaunchedEffect(player, loop) {
        player.repeatMode = if (loop) Player.REPEAT_MODE_ONE else Player.REPEAT_MODE_OFF
    }

    // 软解重试重建 player 时，LaunchedEffect 会在旧 player 的 DisposableEffect.onDispose 释放之后执行，
    // 确保旧 Surface 彻底解绑后再把 TextureView 绑定给新 player。
    LaunchedEffect(player, textureRef) {
        val tv = textureRef ?: return@LaunchedEffect
        if (tv.surfaceTexture != null) {
            player.setVideoTextureView(tv)
            applyRotation(tv)
        }
    }

    // 实时帧率与码率：VideoFrameMetadataListener 仅做原子计数，主线程每 350ms 读取 1 秒滑动窗口实时码率
    val frameCounter = remember(player) { java.util.concurrent.atomic.AtomicInteger(0) }
    DisposableEffect(player) {
        val frameListener = androidx.media3.exoplayer.video.VideoFrameMetadataListener { _, _, _, _ ->
            frameCounter.incrementAndGet()
        }
        player.setVideoFrameMetadataListener(frameListener)
        onDispose { player.clearVideoFrameMetadataListener(frameListener) }
    }

    LaunchedEffect(player) {
        var lastFrames = frameCounter.get()
        var lastAt = android.os.SystemClock.elapsedRealtime()
        var lastFps = 0f
        while (true) {
            kotlinx.coroutines.delay(350)
            val now = android.os.SystemClock.elapsedRealtime()
            val dt = (now - lastAt).coerceAtLeast(1L)
            val curFrames = frameCounter.get()
            val deltaFrames = curFrames - lastFrames
            val playing = runCatching { player.isPlaying }.getOrDefault(false)
            val liveFps = when {
                !playing -> 0f
                deltaFrames > 0 -> (deltaFrames * 1000f / dt).also { lastFps = it }
                else -> lastFps
            }
            lastFrames = curFrames
            lastAt = now

            val posMs = runCatching { player.currentPosition.coerceAtLeast(0L) }.getOrDefault(0L)
            var vb = bitrateTracker.currentVideoBps(posMs)
            var ab = bitrateTracker.currentAudioBps(posMs)
            if (vb <= 0 || ab <= 0) {
                runCatching {
                    for (group in player.currentTracks.groups) {
                        for (i in 0 until group.length) {
                            val f = group.getTrackFormat(i)
                            if (vb <= 0 && group.type == androidx.media3.common.C.TRACK_TYPE_VIDEO && f.bitrate > 0) vb = f.bitrate
                            if (ab <= 0 && group.type == androidx.media3.common.C.TRACK_TYPE_AUDIO && f.bitrate > 0) ab = f.bitrate
                        }
                    }
                }
            }
            if (vb <= 0 && fallbackVideoKbps > 0) vb = fallbackVideoKbps * 1000
            if (ab <= 0 && fallbackAudioKbps > 0) ab = fallbackAudioKbps * 1000
            if (playing && (vb > 0 || ab > 0)) {
                AppLog.i("[HUD] live source=motion fps=%.1f vBitrate=%d aBitrate=%d".format(liveFps, vb, ab))
            }
            stats?.invoke(liveFps, vb, ab)
        }
    }

    DisposableEffect(player) {
        val listener = object : Player.Listener {
            override fun onVideoSizeChanged(videoSize: androidx.media3.common.VideoSize) {
                videoW = videoSize.width
                videoH = videoSize.height
                val par = videoSize.pixelWidthHeightRatio.takeIf { it > 0f } ?: 1f
                val unappliedRot = ((videoSize.unappliedRotationDegrees % 360) + 360) % 360
                val rawW = videoSize.width.toFloat() * par
                val rawH = videoSize.height.toFloat()
                videoVisualAspect = if (rawW > 0f && rawH > 0f) {
                    if (unappliedRot == 90 || unappliedRot == 270) rawH / rawW else rawW / rawH
                } else 0f
                AppLog.i(
                    "实况播放：视频尺寸 ${videoSize.width}×${videoSize.height} " +
                        "像素比=${videoSize.pixelWidthHeightRatio} " +
                        "未应用旋转=${videoSize.unappliedRotationDegrees} " +
                        "视觉比例=${"%.3f".format(videoVisualAspect)}"
                )
                // 尺寸变化后我们自己重算矩阵（ExoPlayer 也会重设一次，post 保证在它之后）
                textureRef?.let { applyRotation(it) }
            }

            override fun onPlaybackStateChanged(state: Int) {
                if (state == Player.STATE_READY && !readySent) {
                    readySent = true
                    onReady()
                }
                // 注意：ExoPlayer 的 Listener 可能在内部线程回调，直接读 player.currentPosition
                // 会抛 "Player is accessed on the wrong thread"（实测就把播放整挂了）。
                AppLog.i("实况播放：state=${stateName(state)} loop=$loop swRetry=$retryWithSoftwareMediaCodec")
                if (state == Player.STATE_ENDED && !loop) {
                    finish()
                }
            }

            override fun onPlayerError(error: androidx.media3.common.PlaybackException) {
                AppLog.e(
                    "实况播放失败：${error.errorCodeName} ${error.message} " +
                        "cause=${error.cause?.javaClass?.simpleName}:${error.cause?.message} " +
                        "swRetry=$retryWithSoftwareMediaCodec"
                )
                if (com.agallary.av.media.MotionPhotoRecoveryPolicy.shouldRetryWithSoftwareMediaCodec(
                        errorCode = error.errorCode,
                        alreadyRetried = retryWithSoftwareMediaCodec
                    )
                ) {
                    AppLog.w(
                        "[MotionPhoto] decoder_retry error=${error.errorCodeName} " +
                            "switching to SoftwarePreferredMediaCodecSelector"
                    )
                    textureRef?.let { tv -> runCatching { player.clearVideoTextureView(tv) } }
                    retryWithSoftwareMediaCodec = true
                } else {
                    finish()
                }
            }

            override fun onRenderedFirstFrame() {
                AppLog.i("[MotionPhoto] rendered_first_frame swRetry=$retryWithSoftwareMediaCodec")
                AppLog.i("实况播放：首帧已渲染")
            }
        }
        val analyticsListener = object : androidx.media3.exoplayer.analytics.AnalyticsListener {
            override fun onVideoDecoderInitialized(
                eventTime: androidx.media3.exoplayer.analytics.AnalyticsListener.EventTime,
                decoderName: String,
                initializedTimestampMs: Long,
                initializationDurationMs: Long
            ) {
                AppLog.i(
                    "[MotionPhoto] video_decoder_init decoder=$decoderName " +
                        "initMs=$initializationDurationMs swRetry=$retryWithSoftwareMediaCodec"
                )
            }

            override fun onVideoInputFormatChanged(
                eventTime: androidx.media3.exoplayer.analytics.AnalyticsListener.EventTime,
                format: androidx.media3.common.Format,
                decoderReuseEvaluation: androidx.media3.exoplayer.DecoderReuseEvaluation?
            ) {
                AppLog.i(
                    "[MotionPhoto] video_format mime=${format.sampleMimeType} codecs=${format.codecs} " +
                        "size=${format.width}x${format.height} fps=${"%.2f".format(format.frameRate)} " +
                        "swRetry=$retryWithSoftwareMediaCodec"
                )
            }

            override fun onAudioDecoderInitialized(
                eventTime: androidx.media3.exoplayer.analytics.AnalyticsListener.EventTime,
                decoderName: String,
                initializedTimestampMs: Long,
                initializationDurationMs: Long
            ) {
                AppLog.i("[MotionPhoto] audio_decoder_init decoder=$decoderName initMs=$initializationDurationMs")
            }
        }
        player.addListener(listener)
        player.addAnalyticsListener(analyticsListener)
        onDispose {
            AppLog.i("实况播放：释放播放器")
            player.removeAnalyticsListener(analyticsListener)
            player.removeListener(listener)
            player.release()
        }
    }

    // 容器按"照片的显示矩形"来定，视频再 fit 进这个矩形 —— 不按屏幕算。
    // 实况照片的主图和内嵌视频分辨率/比例常常不一致（有的 4:3、有的 16:9，还可能带旋转），
    // 只按屏幕 fit 会出现"视频跑到照片外面/偏到一边"。
    val videoAspect = if (videoVisualAspect > 0f) {
        videoVisualAspect
    } else if (videoW > 0 && videoH > 0) {
        videoW.toFloat() / videoH
    } else {
        0f
    }
    // 旋转 90/270 后，视频的"视觉宽高比"要取倒数；布局尺寸也要交换，
    // 否则视频会横着躺在竖屏框里（或者只占一半）。
    val rotated = rotation % 180 != 0
    val effVideoAspect = if (rotated && videoAspect > 0f) 1f / videoAspect else videoAspect

    androidx.compose.foundation.layout.BoxWithConstraints(
        modifier = modifier,
        contentAlignment = androidx.compose.ui.Alignment.Center
    ) {
        // 尺寸未知时也必须有真实 view：TextureView 要先存在，ExoPlayer 才会解码并回调
        // onVideoSizeChanged。之前用 if (videoAspect > 0f) 包着，一旦回调没来就永远不渲染，
        // 表现就是"点了没反应/黑屏"。
        run {
            val maxW = maxWidth
            val maxH = maxHeight
            val boxAspect = maxW / maxH
            // ① 先算照片矩形（和看图页的 fit 规则一致）
            val pa = if (photoAspect > 0f) photoAspect else videoAspect
            val photoW: androidx.compose.ui.unit.Dp
            val photoH: androidx.compose.ui.unit.Dp
            if (pa <= 0f) {
                photoW = maxW
                photoH = maxH
            } else if (pa > boxAspect) {
                photoW = maxW
                photoH = maxW / pa
            } else {
                photoH = maxH
                photoW = maxH * pa
            }
            val targetW: androidx.compose.ui.unit.Dp
            val targetH: androidx.compose.ui.unit.Dp
            if (effVideoAspect <= 0f) {
                // 还没拿到视频尺寸：先铺满照片矩形，拿到后立刻按比例收缩
                targetW = photoW
                targetH = photoH
            } else if (effVideoAspect > (photoW / photoH)) {
                targetW = photoW
                targetH = photoW / effVideoAspect
            } else {
                targetH = photoH
                targetW = photoH * effVideoAspect
            }
            val orientation = androidx.compose.ui.platform.LocalConfiguration.current.orientation
            androidx.compose.runtime.LaunchedEffect(pa, videoAspect, maxW, maxH, targetW, targetH, orientation) {
                AppLog.i(
                    "实况布局：照片比例=%.3f 视频比例=%.3f 容器=%.0fx%.0f 目标=%.0fx%.0f %s".format(
                        pa, videoAspect,
                        maxW.value, maxH.value,
                        targetW.value, targetH.value,
                        if (orientation == android.content.res.Configuration.ORIENTATION_LANDSCAPE) "横屏" else "竖屏"
                    )
                )
            }
            // 布局：外层是一个「能装下旋转前后两种包围盒」的正方形（边长 = max(targetW,targetH)），
            // 里面放一块「旋转前尺寸」的 TextureView，再对这块 View 做 rotation。
            //
            // 为什么外层要正方形：View 旋转 90° 后包围盒是 targetH×targetW，如果外层还是 targetW×targetH，
            // 旋转后的部分会被父布局/屏幕裁掉（用户看到的那条接缝就是这么来的）。
            //
            // 为什么必须 requiredSize：普通 size() 会被父约束 clamp 回照片宽度（实测 549dp 被压成 411dp，
            // 视频 fit 后只剩 411×308，转 90° 只覆盖中间一块 —— 症状和没改一样）。
            // 溢出的部分落在屏幕外或透明，看不见；真正有画面的 targetW×targetH 始终在屏内。
            val side = maxOf(targetW, targetH)
            androidx.compose.foundation.layout.Box(
                modifier = Modifier
                    .requiredSize(side)
                    // 图片的 scale / offset / rotation 原样套过来：
                    // 视频层是图片的兄弟节点，不共享变换就会"图片转了视频没转、图片放大了视频不动"。
                    // 等比缩放与绕中心旋转可交换，所以这里的变换顺序和图片那边等价。
                    .graphicsLayer {
                        scaleX = zoomScale
                        scaleY = zoomScale
                        translationX = zoomOffsetX
                        translationY = zoomOffsetY
                    },
                contentAlignment = androidx.compose.ui.Alignment.Center
            ) {
            val currentPlayer by rememberUpdatedState(player)
            AndroidView(
                factory = { ctx ->
                    // 用 TextureView（可透明、可截图）+ View.rotation 旋转整个图层。
                    // 尺寸取「旋转前」的视频显示矩形：这样 ExoPlayer 的 fit 正好 1:1 填满，
                    // 不裁不拉伸；旋转交给 RenderNode，ExoPlayer 重设矩阵也不会影响它。
                    TextureView(ctx).apply {
                        surfaceTextureListener = object : TextureView.SurfaceTextureListener {
                            override fun onSurfaceTextureAvailable(st: android.graphics.SurfaceTexture, w: Int, h: Int) {
                                currentPlayer.setVideoTextureView(this@apply)
                                applyRotation(this@apply)
                            }
                            override fun onSurfaceTextureSizeChanged(st: android.graphics.SurfaceTexture, w: Int, h: Int) {
                                applyRotation(this@apply)
                            }
                            override fun onSurfaceTextureDestroyed(st: android.graphics.SurfaceTexture): Boolean = true
                            override fun onSurfaceTextureUpdated(st: android.graphics.SurfaceTexture) = Unit
                        }
                        textureRef = this
                    }
                },
                update = { tv ->
                    textureRef = tv
                    if (tv.surfaceTexture != null) currentPlayer.setVideoTextureView(tv)
                    applyRotation(tv)
                },
                modifier = Modifier
                    // 旋转前尺寸：90/270 时宽高互换。比例 = 视频比例，所以 fit 之后严丝合缝。
                    .requiredSize(
                        if (rotated) targetH else targetW,
                        if (rotated) targetW else targetH
                    )
            )
            }
        }
    }
}

private fun stateName(state: Int): String = when (state) {
    Player.STATE_IDLE -> "IDLE"
    Player.STATE_BUFFERING -> "BUFFERING"
    Player.STATE_READY -> "READY"
    Player.STATE_ENDED -> "ENDED"
    else -> "UNKNOWN($state)"
}
