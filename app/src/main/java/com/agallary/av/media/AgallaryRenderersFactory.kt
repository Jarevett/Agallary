package com.agallary.av.media

import android.content.Context
import android.os.Handler
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ForwardingRenderer
import androidx.media3.exoplayer.Renderer
import androidx.media3.exoplayer.RendererCapabilities
import androidx.media3.exoplayer.audio.AudioRendererEventListener
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.mediacodec.MediaCodecInfo
import androidx.media3.exoplayer.mediacodec.MediaCodecSelector
import androidx.media3.exoplayer.video.VideoRendererEventListener
import com.agallary.util.AppLog
import io.github.anilbeesetti.nextlib.media3ext.ffdecoder.FfmpegAudioRenderer
import io.github.anilbeesetti.nextlib.media3ext.ffdecoder.FfmpegVideoRenderer
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

/**
 * 随包 FFmpeg（`nextlib-media3ext-1.11.1-vvc.aar`）视频软解白名单与拦截策略。
 *
 * 根因说明（2.4.4 Samsung Galaxy Tab S9 FE `SM-X610` / Exynos 1380 客户日志）：
 * - `arm64-v8a/libavcodec.so` 编译时启用的 `--enable-decoder=av1` 是 FFmpeg 内置的
 *   **仅 hwaccel 桩（`libavcodec/av1dec.c`）**，并未链接 `libdav1d`；
 * - 但 `FfmpegLibrary.supportsFormat("video/av01")` 只查 `avcodec_find_decoder_by_name("av1") != null`，
 *   误报 `FORMAT_HANDLED`（`format_supported=YES`）；
 * - 当竖屏 AV1 实况视频（例如 `1296x1728` `av01.0.08M.08`）超出系统 MediaCodec 声明尺寸上限而返回
 *   `FORMAT_EXCEEDS_CAPABILITIES` 时，`DefaultTrackSelector` 会把轨抢给返回 `FORMAT_HANDLED` 的
 *   `FfmpegVideoRenderer`，后者在 `avcodec_open2("av1")` 时必定失败并抛出
 *   `ERROR_CODE_DECODER_INIT_FAILED: Failed to initialize decoder.`；
 * - Android 10+（本应用 `minSdk = 29`）系统原生内置 `c2.android.av1-dav1d.decoder` /
 *   `c2.android.av1.decoder` 及硬件 AV1 解码器，因此 **严禁 `FfmpegVideoRenderer` 声明支持 `video/av01`**，
 *   仅放行在 `arm64-v8a/libavcodec.so` 中确认具备纯软件解码能力的视频编码。
 */
object FfmpegVideoCodecPolicy {

    /**
     * 经 `arm64-v8a/libavcodec.so` 实测确认具备纯软件解码能力的视频 MIME 白名单
     * （与 `FfmpegLibrary.getCodecName()` 映射表逐一核对）。
     */
    val ALLOWED_SW_VIDEO_MIMES: Set<String> = setOf(
        MimeTypes.VIDEO_H264,        // h264
        MimeTypes.VIDEO_H265,        // hevc
        MimeTypes.VIDEO_H266,        // vvc
        MimeTypes.VIDEO_VP8,         // vp8
        MimeTypes.VIDEO_VP9,         // vp9
        MimeTypes.VIDEO_MPEG2,       // mpeg2video
        MimeTypes.VIDEO_MPEG,        // mpegvideo
        MimeTypes.VIDEO_MP4V,        // mpeg4
        "video/x-ms-wmv2"            // wmv2
    )

    /**
     * 显式禁止交给 `FfmpegVideoRenderer` 的视频 MIME：
     * - `video/av01`：arm64 FFmpeg 仅有 hwaccel-only `av1dec.c` 桩，无 `libdav1d`，必炸 `avcodec_open2`；
     * - `video/dolby-vision`：FFmpeg 无原生 DV 解码器，由 MediaCodec DV 或 HEVC+GLES 着色器处理。
     */
    val BLOCKED_VIDEO_MIMES: Set<String> = setOf(
        MimeTypes.VIDEO_AV1,
        MimeTypes.VIDEO_DOLBY_VISION
    )

    fun normalizeMime(mimeType: String?): String =
        mimeType?.trim()?.lowercase(Locale.ROOT).orEmpty()

    fun isBlockedVideoMime(mimeType: String?): Boolean {
        val m = normalizeMime(mimeType)
        return m.isNotEmpty() && m in BLOCKED_VIDEO_MIMES
    }

    /** 只有明确在纯软件解码白名单内且不在拦截表中的视频 MIME 才允许 `FfmpegVideoRenderer` 接管 */
    fun isAllowedVideoMime(mimeType: String?): Boolean {
        val m = normalizeMime(mimeType)
        if (m.isEmpty() || m in BLOCKED_VIDEO_MIMES) return false
        return m in ALLOWED_SW_VIDEO_MIMES
    }
}

/**
 * 包装 final 类 [FfmpegVideoRenderer] 的安全代理渲染器：
 * 在 `RendererCapabilities.supportsFormat()` 入口按 [FfmpegVideoCodecPolicy] 硬过滤，
 * 彻底杜绝 `FfmpegVideoRenderer` 误认 `video/av01` 等不可初始化的视频编码。
 */
@OptIn(UnstableApi::class)
class SafeFfmpegVideoRenderer(
    private val delegate: Renderer,
    private val isAllowedMime: (String?) -> Boolean = FfmpegVideoCodecPolicy::isAllowedVideoMime
) : ForwardingRenderer(delegate) {

    private val loggedRejectedMimes = ConcurrentHashMap.newKeySet<String>()

    private val filteredCapabilities = object : RendererCapabilities by delegate.capabilities {
        override fun supportsFormat(format: Format): Int {
            val mime = format.sampleMimeType
            if (!isAllowedMime(mime)) {
                val key = mime ?: "<null>"
                if (loggedRejectedMimes.add(key)) {
                    runCatching {
                        AppLog.i(
                            "[FFmpeg] SafeFfmpegVideoRenderer rejecting unsupported video mime=$key " +
                                "codecs=${format.codecs} size=${format.width}x${format.height} (defer to MediaCodec)"
                        )
                    }
                }
                return RendererCapabilities.create(C.FORMAT_UNSUPPORTED_SUBTYPE)
            }
            return delegate.capabilities.supportsFormat(format)
        }
    }

    override fun getCapabilities(): RendererCapabilities = filteredCapabilities
}

/**
 * MediaCodec 候选排序纯函数（JVM 单元测试可直接验证，不依赖 Android Framework 桩）。
 */
object MediaCodecOrdering {

    data class Candidate<T>(
        val item: T,
        val name: String,
        val hardwareAccelerated: Boolean
    )

    fun isDav1dDecoder(name: String): Boolean =
        name.contains("dav1d", ignoreCase = true)

    fun isAndroidPlatformSoftwareDecoder(name: String): Boolean =
        name.startsWith("c2.android.", ignoreCase = true) ||
            name.startsWith("OMX.google.", ignoreCase = true)

    /**
     * 常规播放排序：保持硬件解码器优先；同为软件 AV1 解码器时，
     * 优先 `c2.android.av1-dav1d.decoder`（dav1d 远快于 libgav1 `c2.android.av1.decoder`）。
     */
    fun <T> orderForNormalPlayback(mimeType: String, candidates: List<Candidate<T>>): List<T> {
        if (candidates.size <= 1) return candidates.map { it.item }
        val isAv1 = FfmpegVideoCodecPolicy.normalizeMime(mimeType) == MimeTypes.VIDEO_AV1
        if (!isAv1) return candidates.map { it.item }
        return candidates
            .withIndex()
            .sortedWith(
                compareBy<IndexedValue<Candidate<T>>>(
                    { if (it.value.hardwareAccelerated) 0 else 1 },
                    {
                        if (it.value.hardwareAccelerated) 0
                        else softwarePriority(it.value.name)
                    },
                    { it.index }
                )
            )
            .map { it.value.item }
    }

    /**
     * 软件解码回退排序（主通道触发 `ERROR_CODE_DECODER_INIT_FAILED` 等错误后的重试）：
     * 只保留软件解码器并按 `dav1d > c2.android.* > OMX.google.* > 其他软解` 排序；
     * 若设备没有声明软件解码器，兜底返回原列表避免无解码器可用。
     */
    fun <T> orderForSoftwareOnlyFallback(mimeType: String, candidates: List<Candidate<T>>): List<T> {
        if (candidates.isEmpty()) return emptyList()
        val sw = candidates.filter { !it.hardwareAccelerated }
        val pool = if (sw.isNotEmpty()) sw else candidates
        return pool
            .withIndex()
            .sortedWith(
                compareBy<IndexedValue<Candidate<T>>>(
                    { softwarePriority(it.value.name) },
                    { it.index }
                )
            )
            .map { it.value.item }
    }

    private fun softwarePriority(name: String): Int = when {
        isDav1dDecoder(name) -> 0
        name.startsWith("c2.android.", ignoreCase = true) -> 1
        name.startsWith("OMX.google.", ignoreCase = true) -> 2
        else -> 3
    }
}

/**
 * 常规播放 MediaCodec 选择器：
 * 保持硬件优先，同时对 AV1 软解确保 `c2.android.av1-dav1d.decoder` 排在 `c2.android.av1.decoder` 前面。
 */
@OptIn(UnstableApi::class)
class Av1PreferredMediaCodecSelector(
    private val delegate: MediaCodecSelector = MediaCodecSelector.DEFAULT
) : MediaCodecSelector {
    override fun getDecoderInfos(
        mimeType: String,
        requiresSecureDecoder: Boolean,
        requiresTunnelingDecoder: Boolean
    ): List<MediaCodecInfo> {
        val raw = delegate.getDecoderInfos(mimeType, requiresSecureDecoder, requiresTunnelingDecoder)
        if (!mimeType.startsWith("video/", ignoreCase = true) || raw.size <= 1) return raw
        return MediaCodecOrdering.orderForNormalPlayback(
            mimeType = mimeType,
            candidates = raw.map { MediaCodecOrdering.Candidate(it, it.name, it.hardwareAccelerated) }
        )
    }
}

/**
 * 实况照片 / 视频解码失败后的纯软件 MediaCodec 选择器：
 * 优先选择系统内置的 `c2.android.av1-dav1d.decoder` / `c2.android.av1.decoder` 等软件解码器，
 * 跳过可能对非常规分辨率/色彩参数不兼容的硬件解码器；音频轨原样透传。
 */
@OptIn(UnstableApi::class)
class SoftwarePreferredMediaCodecSelector(
    private val delegate: MediaCodecSelector = MediaCodecSelector.DEFAULT
) : MediaCodecSelector {
    override fun getDecoderInfos(
        mimeType: String,
        requiresSecureDecoder: Boolean,
        requiresTunnelingDecoder: Boolean
    ): List<MediaCodecInfo> {
        val raw = delegate.getDecoderInfos(mimeType, requiresSecureDecoder, requiresTunnelingDecoder)
        if (!mimeType.startsWith("video/", ignoreCase = true) || raw.isEmpty()) return raw
        val ordered = MediaCodecOrdering.orderForSoftwareOnlyFallback(
            mimeType = mimeType,
            candidates = raw.map { MediaCodecOrdering.Candidate(it, it.name, it.hardwareAccelerated) }
        )
        runCatching {
            AppLog.i("[MotionPhoto] sw_selector mime=$mimeType candidates=${ordered.joinToString { it.name }}")
        }
        return ordered
    }
}

/**
 * 实况照片解码器错误恢复策略（纯逻辑，供 [com.agallary.av.ui.MotionPhotoPlayer] 与单元测试共享）。
 */
object MotionPhotoRecoveryPolicy {

    /**
     * 首次遇到解码器初始化/解码能力相关失败时，允许自动切换为 [SoftwarePreferredMediaCodecSelector] 重试一次；
     * 已重试过一次则不再循环重试，交由调用方优雅结束回退静态图。
     */
    fun shouldRetryWithSoftwareMediaCodec(errorCode: Int, alreadyRetried: Boolean): Boolean {
        if (alreadyRetried) return false
        return errorCode == PlaybackException.ERROR_CODE_DECODER_INIT_FAILED ||
            errorCode == PlaybackException.ERROR_CODE_DECODING_FAILED ||
            errorCode == PlaybackException.ERROR_CODE_DECODER_QUERY_FAILED ||
            errorCode == PlaybackException.ERROR_CODE_DECODING_FORMAT_EXCEEDS_CAPABILITIES
    }
}

/**
 * 全应用共享的安全 RenderersFactory（`PlayerScreen`、`MotionPhotoPlayer`、`AudioMix` 统一基类）：
 * 1. 默认 `EXTENSION_RENDERER_MODE_ON` + `setEnableDecoderFallback(true)` + [Av1PreferredMediaCodecSelector]，
 *    优先使用系统 MediaCodec（硬件 AV1 或 Android 10+ 内置 `c2.android.av1-dav1d.decoder` / `c2.android.av1.decoder`）；
 * 2. 仅挂接 `SafeFfmpegVideoRenderer(FfmpegVideoRenderer)` + `FfmpegAudioRenderer`，
 *    字幕保留 Media3 默认 `TextRenderer`，彻底剥离未使用的 `FfmpegTextRenderer` 与 2.54 MiB `libass.so`；
 * 3. 通过 [SafeFfmpegVideoRenderer] 阻止 FFmpeg 渲染器抢占 `video/av01` 等不可初始化的视频编码。
 */
@OptIn(UnstableApi::class)
open class AgallaryRenderersFactory(context: Context) : DefaultRenderersFactory(context) {

    init {
        setExtensionRendererMode(DEFAULT_EXTENSION_RENDERER_MODE)
        setEnableDecoderFallback(DEFAULT_ENABLE_DECODER_FALLBACK)
        setMediaCodecSelector(Av1PreferredMediaCodecSelector())
    }

    override fun buildAudioRenderers(
        context: Context,
        extensionRendererMode: Int,
        mediaCodecSelector: MediaCodecSelector,
        enableDecoderFallback: Boolean,
        audioSink: AudioSink,
        eventHandler: Handler,
        eventListener: AudioRendererEventListener,
        out: ArrayList<Renderer>
    ) {
        super.buildAudioRenderers(
            context, extensionRendererMode, mediaCodecSelector,
            enableDecoderFallback, audioSink, eventHandler, eventListener, out
        )
        if (extensionRendererMode == EXTENSION_RENDERER_MODE_OFF) return
        var idx = out.size
        if (extensionRendererMode == EXTENSION_RENDERER_MODE_PREFER && idx > 0) idx--
        runCatching {
            out.add(idx, createFfmpegAudioRenderer(eventHandler, eventListener, audioSink))
        }.onFailure { AppLog.w("[FFmpeg] FfmpegAudioRenderer unavailable: ${it.message}") }
    }

    override fun buildVideoRenderers(
        context: Context,
        extensionRendererMode: Int,
        mediaCodecSelector: MediaCodecSelector,
        enableDecoderFallback: Boolean,
        eventHandler: Handler,
        eventListener: VideoRendererEventListener,
        allowedVideoJoiningTimeMs: Long,
        out: ArrayList<Renderer>
    ) {
        super.buildVideoRenderers(
            context, extensionRendererMode, mediaCodecSelector,
            enableDecoderFallback, eventHandler, eventListener, allowedVideoJoiningTimeMs, out
        )
        insertSafeFfmpegVideoRenderer(extensionRendererMode, out) {
            createRawFfmpegVideoRenderer(
                allowedVideoJoiningTimeMs = allowedVideoJoiningTimeMs,
                eventHandler = eventHandler,
                eventListener = eventListener
            )
        }
    }

    internal companion object {
        const val DEFAULT_EXTENSION_RENDERER_MODE: Int = EXTENSION_RENDERER_MODE_ON
        const val DEFAULT_ENABLE_DECODER_FALLBACK: Boolean = true

        fun insertSafeFfmpegVideoRenderer(
            extensionRendererMode: Int,
            out: ArrayList<Renderer>,
            createRaw: () -> Renderer
        ) {
            if (extensionRendererMode == EXTENSION_RENDERER_MODE_OFF) return
            var idx = out.size
            if (extensionRendererMode == EXTENSION_RENDERER_MODE_PREFER && idx > 0) idx--
            runCatching {
                out.add(idx, SafeFfmpegVideoRenderer(createRaw()))
            }.onFailure {
                runCatching { AppLog.w("[FFmpeg] FfmpegVideoRenderer unavailable: ${it.message}") }
            }
        }
    }

    internal open fun createFfmpegAudioRenderer(
        eventHandler: Handler,
        eventListener: AudioRendererEventListener,
        audioSink: AudioSink
    ): Renderer = FfmpegAudioRenderer(eventHandler, eventListener, audioSink)

    internal open fun createRawFfmpegVideoRenderer(
        allowedVideoJoiningTimeMs: Long,
        eventHandler: Handler,
        eventListener: VideoRendererEventListener
    ): Renderer = FfmpegVideoRenderer(
        allowedVideoJoiningTimeMs,
        eventHandler,
        eventListener,
        MAX_DROPPED_VIDEO_FRAME_COUNT_TO_NOTIFY
    )
}
