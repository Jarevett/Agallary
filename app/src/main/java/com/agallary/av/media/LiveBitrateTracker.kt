package com.agallary.av.media

import android.content.Context
import android.media.MediaFormat
import android.net.Uri
import android.os.Handler
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.DataReader
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.ParsableByteArray
import androidx.media3.common.util.UnstableApi
import androidx.media3.decoder.DecoderInputBuffer
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.Renderer
import androidx.media3.exoplayer.audio.AudioRendererEventListener
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.MediaCodecAudioRenderer
import androidx.media3.exoplayer.mediacodec.MediaCodecAdapter
import androidx.media3.exoplayer.mediacodec.MediaCodecSelector
import androidx.media3.exoplayer.video.MediaCodecVideoRenderer
import androidx.media3.exoplayer.video.VideoRendererEventListener
import androidx.media3.extractor.Extractor
import androidx.media3.extractor.ExtractorInput
import androidx.media3.extractor.ExtractorOutput
import androidx.media3.extractor.ExtractorsFactory
import androidx.media3.extractor.PositionHolder
import androidx.media3.extractor.SeekMap
import androidx.media3.extractor.SniffFailure
import androidx.media3.extractor.TrackOutput
import com.agallary.util.AppLog
import io.github.anilbeesetti.nextlib.media3ext.ffdecoder.FfmpegAudioRenderer
import io.github.anilbeesetti.nextlib.media3ext.ffdecoder.FfmpegVideoRenderer
import java.util.ArrayDeque
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong

/**
 * 真正实时的音视频码率追踪器（需求 #12）。
 *
 * 双路径统计，覆盖硬件解码、系统软件解码与 NextLib FFmpeg 软解：
 * 1. 主路径（`MediaCodecVideoRenderer` / `MediaCodecAudioRenderer` 覆写 `onQueueInputBuffer`）：
 *    每帧压缩包入队解码器时记录 `(buffer.timeUs, buffer.data.remaining())`，维护 1 秒 PTS 滑动窗口，
 *    实时算出当前播放时刻的真实瞬时视频码率与音频码率（bps），seek/循环跳变自动重置窗口。
 * 2. 兜底路径（`MeteringExtractorsFactory` 包装 `TrackOutput.sampleMetadata`）：
 *    按 250ms PTS 桶记录解封装包大小，在 FFmpeg 软解器（final 类无法覆写 `onQueueInputBuffer`）工作时，
 *    按当前播放位置读取最近 1 秒桶合计字节数，同样得到随画面/声音实时跳动的码率。
 */
class LiveBitrateTracker {

    private data class Sample(val ptsUs: Long, val bytes: Int)

    private class SlidingWindow {
        private val lock = Any()
        private val queue = ArrayDeque<Sample>(128)
        private var totalBytes = 0L
        private var lastPtsUs = Long.MIN_VALUE
        @Volatile
        private var seenAny = false

        fun record(ptsUs: Long, bytes: Int) {
            if (bytes <= 0 || ptsUs < 0L) return
            synchronized(lock) {
                if (lastPtsUs != Long.MIN_VALUE && (ptsUs < lastPtsUs - 200_000L || ptsUs - lastPtsUs > 3_000_000L)) {
                    queue.clear()
                    totalBytes = 0L
                }
                queue.addLast(Sample(ptsUs, bytes))
                totalBytes += bytes
                lastPtsUs = ptsUs
                seenAny = true
                while (queue.size > 1 && ptsUs - queue.peekFirst()!!.ptsUs > WINDOW_US) {
                    val oldest = queue.removeFirst()
                    totalBytes -= oldest.bytes
                }
            }
        }

        fun hasSamples(): Boolean = seenAny

        fun currentBps(): Int {
            synchronized(lock) {
                val n = queue.size
                if (n == 0 || totalBytes <= 0L) return 0
                if (n == 1) {
                    // 只有首帧时先按 33ms 帧周期近似，下一帧到达后立即切精确窗口
                    return ((totalBytes * 8L * 30L).coerceIn(0L, Int.MAX_VALUE.toLong())).toInt()
                }
                val spanUs = (queue.peekLast()!!.ptsUs - queue.peekFirst()!!.ptsUs).coerceAtLeast(1L)
                val avgStepUs = (spanUs / (n - 1)).coerceIn(1_000L, 200_000L)
                val windowUs = (spanUs + avgStepUs).coerceAtLeast(100_000L)
                return ((totalBytes * 8_000_000L) / windowUs).coerceIn(0L, Int.MAX_VALUE.toLong()).toInt()
            }
        }

        fun reset() {
            synchronized(lock) {
                queue.clear()
                totalBytes = 0L
                lastPtsUs = Long.MIN_VALUE
                seenAny = false
            }
        }
    }

    private val videoWindow = SlidingWindow()
    private val audioWindow = SlidingWindow()
    private val demuxVideoBuckets = ConcurrentHashMap<Long, AtomicLong>()
    private val demuxAudioBuckets = ConcurrentHashMap<Long, AtomicLong>()

    fun recordVideoPacket(ptsUs: Long, bytes: Int) {
        videoWindow.record(ptsUs, bytes)
    }

    fun recordAudioPacket(ptsUs: Long, bytes: Int) {
        audioWindow.record(ptsUs, bytes)
    }

    fun recordDemuxSample(isVideo: Boolean, ptsUs: Long, bytes: Int) {
        if (bytes <= 0 || ptsUs < 0L) return
        val slot = ptsUs / BUCKET_US
        val map = if (isVideo) demuxVideoBuckets else demuxAudioBuckets
        map.computeIfAbsent(slot) { AtomicLong(0L) }.addAndGet(bytes.toLong())
    }

    /** 当前播放时刻的实时视频码率（bps），无样本时返回 0 */
    fun currentVideoBps(positionMs: Long): Int {
        if (videoWindow.hasSamples()) {
            val v = videoWindow.currentBps()
            if (v > 0) return v
        }
        return queryBuckets(demuxVideoBuckets, positionMs)
    }

    /** 当前播放时刻的实时音频码率（bps），无样本时返回 0 */
    fun currentAudioBps(positionMs: Long): Int {
        if (audioWindow.hasSamples()) {
            val a = audioWindow.currentBps()
            if (a > 0) return a
        }
        return queryBuckets(demuxAudioBuckets, positionMs)
    }

    private fun queryBuckets(map: ConcurrentHashMap<Long, AtomicLong>, positionMs: Long): Int {
        if (map.isEmpty() || positionMs < 0L) return 0
        val centerSlot = (positionMs * 1_000L) / BUCKET_US
        var sumBytes = 0L
        var activeSlots = 0
        for (s in (centerSlot - 3L)..centerSlot) {
            if (s < 0L) continue
            val v = map[s]?.get() ?: 0L
            if (v > 0L) {
                sumBytes += v
                activeSlots++
            }
        }
        if (sumBytes <= 0L || activeSlots == 0) return 0
        val spanUs = activeSlots * BUCKET_US
        return ((sumBytes * 8_000_000L) / spanUs).coerceIn(0L, Int.MAX_VALUE.toLong()).toInt()
    }

    fun reset() {
        videoWindow.reset()
        audioWindow.reset()
        demuxVideoBuckets.clear()
        demuxAudioBuckets.clear()
    }

    private companion object {
        const val WINDOW_US = 1_000_000L
        const val BUCKET_US = 250_000L
    }
}

/**
 * 轻量 FFmpeg RenderersFactory（2.0.0 替代 `NextRenderersFactory`）：
 * 仅挂接 `FfmpegVideoRenderer` + `FfmpegAudioRenderer`，字幕保留 Media3 默认 `TextRenderer`
 * （由 `PlayerScreen` Compose 字幕层绘制），彻底剥离未使用的 `FfmpegTextRenderer` 与 2.54 MiB `libass.so`。
 */
@OptIn(UnstableApi::class)
open class AgallaryFfmpegRenderersFactory(context: Context) : DefaultRenderersFactory(context) {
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
            out.add(idx, FfmpegAudioRenderer(eventHandler, eventListener, audioSink))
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
        if (extensionRendererMode == EXTENSION_RENDERER_MODE_OFF) return
        var idx = out.size
        if (extensionRendererMode == EXTENSION_RENDERER_MODE_PREFER && idx > 0) idx--
        runCatching {
            out.add(
                idx,
                FfmpegVideoRenderer(
                    allowedVideoJoiningTimeMs,
                    eventHandler,
                    eventListener,
                    MAX_DROPPED_VIDEO_FRAME_COUNT_TO_NOTIFY
                )
            )
        }.onFailure { AppLog.w("[FFmpeg] FfmpegVideoRenderer unavailable: ${it.message}") }
    }
}

/**
 * 带实时码率采样的 RenderersFactory：继承 [AgallaryFfmpegRenderersFactory] 保留全部 FFmpeg 音视频软解扩展，
 * 同时把标准的 `MediaCodecVideoRenderer` / `MediaCodecAudioRenderer` 替换为带 `onQueueInputBuffer` 采样的子类。
 */
@OptIn(UnstableApi::class)
class LiveBitrateRenderersFactory(
    context: Context,
    private val tracker: LiveBitrateTracker,
    /** 视频解码器实际输出的色彩标准与范围回调（供 DV Profile 5 GLES 着色器精确逆转 YCbCr→RGB） */
    private val onVideoOutputColor: ((colorStandard: Int, colorRange: Int, width: Int, height: Int) -> Unit)? = null
) : AgallaryFfmpegRenderersFactory(context) {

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
        val temp = ArrayList<Renderer>()
        super.buildVideoRenderers(
            context,
            extensionRendererMode,
            mediaCodecSelector,
            enableDecoderFallback,
            eventHandler,
            eventListener,
            allowedVideoJoiningTimeMs,
            temp
        )
        for (renderer in temp) {
            if (renderer is MediaCodecVideoRenderer) {
                out.add(
                    MeteringMediaCodecVideoRenderer(
                        context = context,
                        codecAdapterFactory = codecAdapterFactory,
                        mediaCodecSelector = mediaCodecSelector,
                        allowedJoiningTimeMs = allowedVideoJoiningTimeMs,
                        enableDecoderFallback = enableDecoderFallback,
                        eventHandler = eventHandler,
                        eventListener = eventListener,
                        maxDroppedFramesToNotify = MAX_DROPPED_VIDEO_FRAME_COUNT_TO_NOTIFY,
                        tracker = tracker,
                        onVideoOutputColor = onVideoOutputColor
                    )
                )
            } else {
                out.add(renderer)
            }
        }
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
        val temp = ArrayList<Renderer>()
        super.buildAudioRenderers(
            context,
            extensionRendererMode,
            mediaCodecSelector,
            enableDecoderFallback,
            audioSink,
            eventHandler,
            eventListener,
            temp
        )
        for (renderer in temp) {
            if (renderer is MediaCodecAudioRenderer) {
                out.add(
                    MeteringMediaCodecAudioRenderer(
                        context = context,
                        codecAdapterFactory = codecAdapterFactory,
                        mediaCodecSelector = mediaCodecSelector,
                        enableDecoderFallback = enableDecoderFallback,
                        eventHandler = eventHandler,
                        eventListener = eventListener,
                        audioSink = audioSink,
                        tracker = tracker
                    )
                )
            } else {
                out.add(renderer)
            }
        }
    }
}

@OptIn(UnstableApi::class)
private class MeteringMediaCodecVideoRenderer(
    context: Context,
    codecAdapterFactory: MediaCodecAdapter.Factory,
    mediaCodecSelector: MediaCodecSelector,
    allowedJoiningTimeMs: Long,
    enableDecoderFallback: Boolean,
    eventHandler: Handler,
    eventListener: VideoRendererEventListener,
    maxDroppedFramesToNotify: Int,
    private val tracker: LiveBitrateTracker,
    private val onVideoOutputColor: ((colorStandard: Int, colorRange: Int, width: Int, height: Int) -> Unit)?
) : MediaCodecVideoRenderer(
    context,
    codecAdapterFactory,
    mediaCodecSelector,
    allowedJoiningTimeMs,
    enableDecoderFallback,
    eventHandler,
    eventListener,
    maxDroppedFramesToNotify
) {
    override fun onOutputFormatChanged(format: Format, mediaFormat: MediaFormat?) {
        super.onOutputFormatChanged(format, mediaFormat)
        if (mediaFormat != null && onVideoOutputColor != null) {
            val std = runCatching { mediaFormat.getInteger(FormatKeys.COLOR_STANDARD) }.getOrDefault(0)
            val range = runCatching { mediaFormat.getInteger(FormatKeys.COLOR_RANGE) }.getOrDefault(0)
            val w = runCatching { mediaFormat.getInteger(MediaFormat.KEY_WIDTH) }.getOrDefault(format.width)
            val h = runCatching { mediaFormat.getInteger(MediaFormat.KEY_HEIGHT) }.getOrDefault(format.height)
            onVideoOutputColor.invoke(std, range, w, h)
        }
    }

    override fun onQueueInputBuffer(buffer: DecoderInputBuffer) {
        val bytes = buffer.data?.remaining() ?: 0
        if (bytes > 0 && buffer.timeUs >= 0L) {
            tracker.recordVideoPacket(buffer.timeUs, bytes)
        }
        super.onQueueInputBuffer(buffer)
    }
}

@OptIn(UnstableApi::class)
private class MeteringMediaCodecAudioRenderer(
    context: Context,
    codecAdapterFactory: MediaCodecAdapter.Factory,
    mediaCodecSelector: MediaCodecSelector,
    enableDecoderFallback: Boolean,
    eventHandler: Handler,
    eventListener: AudioRendererEventListener,
    audioSink: AudioSink,
    private val tracker: LiveBitrateTracker
) : MediaCodecAudioRenderer(
    context,
    codecAdapterFactory,
    mediaCodecSelector,
    enableDecoderFallback,
    eventHandler,
    eventListener,
    audioSink
) {
    override fun onQueueInputBuffer(buffer: DecoderInputBuffer) {
        val bytes = buffer.data?.remaining() ?: 0
        if (bytes > 0 && buffer.timeUs >= 0L) {
            tracker.recordAudioPacket(buffer.timeUs, bytes)
        }
        super.onQueueInputBuffer(buffer)
    }
}

/**
 * 包装 [ExtractorsFactory] 实现两个能力：
 * 1. FFmpeg 软解兜底时的解封装级 PTS 码率采样（写入 [LiveBitrateTracker]）；
 * 2. 当设备无硬件杜比视界解码器时（[rewriteDvProfile5ToHevc] = true），把 DV Profile 5 的
 *    `video/dolby-vision` 样本头改写为 `video/hevc`（保留完整 hvcC 初始化数据），
 *    让标准 HEVC 解码器解出原始 IPTPQc2 帧并交由 GLES 着色器完成色彩还原。
 */
@OptIn(UnstableApi::class)
class MeteringExtractorsFactory(
    private val delegate: ExtractorsFactory,
    private val tracker: LiveBitrateTracker,
    private val rewriteDvProfile5ToHevc: Boolean = false,
    private val onDvProfile5Detected: (() -> Unit)? = null
) : ExtractorsFactory {

    override fun createExtractors(): Array<Extractor> =
        delegate.createExtractors().map { wrap(it) }.toTypedArray()

    override fun createExtractors(uri: Uri, responseHeaders: Map<String, List<String>>): Array<Extractor> =
        delegate.createExtractors(uri, responseHeaders).map { wrap(it) }.toTypedArray()

    private fun wrap(extractor: Extractor): Extractor = object : Extractor {
        override fun sniff(input: ExtractorInput): Boolean = extractor.sniff(input)
        override fun getSniffFailureDetails(): List<SniffFailure> = extractor.getSniffFailureDetails()
        override fun init(output: ExtractorOutput) {
            extractor.init(object : ExtractorOutput {
                override fun track(id: Int, type: Int): TrackOutput {
                    val upstream = output.track(id, type)
                    if (type != C.TRACK_TYPE_VIDEO && type != C.TRACK_TYPE_AUDIO) return upstream
                    val isVideo = type == C.TRACK_TYPE_VIDEO
                    return object : TrackOutput {
                        override fun durationUs(durationUs: Long) = upstream.durationUs(durationUs)

                        override fun format(format: Format) {
                            val isDvMime = format.sampleMimeType == MimeTypes.VIDEO_DOLBY_VISION
                            val codecs = format.codecs.orEmpty()
                            val looksDv5 = isDvMime && (
                                codecs.startsWith("dvh1.05", ignoreCase = true) ||
                                    codecs.startsWith("dvhe.05", ignoreCase = true) ||
                                    codecs.contains(".05.")
                                )
                            if (looksDv5) onDvProfile5Detected?.invoke()
                            val outFormat = if (isVideo && rewriteDvProfile5ToHevc && isDvMime) {
                                AppLog.i("[Player] DV Profile 5：解封装层将 ${format.sampleMimeType} (${format.codecs}) 改写为 video/hevc 供 GLES IPTPQc2 着色器还原")
                                format.buildUpon()
                                    .setSampleMimeType(MimeTypes.VIDEO_H265)
                                    .setCodecs(null)
                                    .build()
                            } else {
                                format
                            }
                            upstream.format(outFormat)
                        }

                        override fun sampleData(
                            input: DataReader,
                            length: Int,
                            allowEndOfInput: Boolean,
                            sampleDataPart: Int
                        ): Int = upstream.sampleData(input, length, allowEndOfInput, sampleDataPart)

                        override fun sampleData(data: ParsableByteArray, length: Int, sampleDataPart: Int) =
                            upstream.sampleData(data, length, sampleDataPart)

                        override fun sampleMetadata(
                            timeUs: Long,
                            flags: Int,
                            size: Int,
                            offset: Int,
                            cryptoData: TrackOutput.CryptoData?
                        ) {
                            tracker.recordDemuxSample(isVideo, timeUs, size)
                            upstream.sampleMetadata(timeUs, flags, size, offset, cryptoData)
                        }
                    }
                }

                override fun endTracks() = output.endTracks()
                override fun seekMap(seekMap: SeekMap) = output.seekMap(seekMap)
            })
        }

        override fun read(input: ExtractorInput, seekPosition: PositionHolder): Int =
            extractor.read(input, seekPosition)

        override fun seek(position: Long, timeUs: Long) = extractor.seek(position, timeUs)
        override fun release() = extractor.release()
        override fun getUnderlyingImplementation(): Extractor = extractor.getUnderlyingImplementation()
    }
}
