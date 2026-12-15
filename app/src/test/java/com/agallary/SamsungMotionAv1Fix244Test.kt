package com.agallary

import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Timeline
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.MediaClock
import androidx.media3.exoplayer.Renderer
import androidx.media3.exoplayer.RendererCapabilities
import androidx.media3.exoplayer.RendererConfiguration
import androidx.media3.exoplayer.analytics.PlayerId
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.exoplayer.source.SampleStream
import com.agallary.av.media.AgallaryRenderersFactory
import com.agallary.av.media.FfmpegVideoCodecPolicy
import com.agallary.av.media.MediaCodecOrdering
import com.agallary.av.media.MotionPhoto
import com.agallary.av.media.MotionPhotoBrand
import com.agallary.av.media.MotionPhotoProtocol
import com.agallary.av.media.MotionPhotoRecoveryPolicy
import com.agallary.av.media.SafeFfmpegVideoRenderer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.charset.StandardCharsets

/**
 * 2.4.4 Samsung Galaxy Tab S9 FE (`SM-X610`, Exynos 1380 `s5e8835`, SDK 35)
 * AVIF Motion Photo (`video/av01`, `1296x1728`, `av01.0.08M.08`) 实况播放修复回归测试。
 */
class SamsungMotionAv1Fix244Test {

    // ---------------------------------------------------------------------
    // 1. FfmpegVideoCodecPolicy 白名单/黑名单核验
    // ---------------------------------------------------------------------

    @Test
    fun policy_blocksAv1AndDolbyVision_allowsVerifiedArm64SwCodecs() {
        // 客户日志中的精确罪魁：video/av01（arm64 libavcodec.so 仅含 hwaccel-only av1dec 桩）
        assertTrue(FfmpegVideoCodecPolicy.isBlockedVideoMime(MimeTypes.VIDEO_AV1))
        assertTrue(FfmpegVideoCodecPolicy.isBlockedVideoMime("VIDEO/AV01"))
        assertFalse(FfmpegVideoCodecPolicy.isAllowedVideoMime(MimeTypes.VIDEO_AV1))
        assertFalse(FfmpegVideoCodecPolicy.isAllowedVideoMime(" video/av01 "))

        // Dolby Vision 也绝不交给 FFmpeg
        assertTrue(FfmpegVideoCodecPolicy.isBlockedVideoMime(MimeTypes.VIDEO_DOLBY_VISION))
        assertFalse(FfmpegVideoCodecPolicy.isAllowedVideoMime(MimeTypes.VIDEO_DOLBY_VISION))

        // arm64 libavcodec.so 确认具备纯软件解码能力的 9 种视频编码必须放行
        val expectedAllowed = listOf(
            MimeTypes.VIDEO_H264,
            MimeTypes.VIDEO_H265,
            MimeTypes.VIDEO_H266,
            MimeTypes.VIDEO_VP8,
            MimeTypes.VIDEO_VP9,
            MimeTypes.VIDEO_MPEG2,
            MimeTypes.VIDEO_MPEG,
            MimeTypes.VIDEO_MP4V,
            "video/x-ms-wmv2"
        )
        for (mime in expectedAllowed) {
            assertTrue("Expected FFmpeg SW allowlist to include $mime", FfmpegVideoCodecPolicy.isAllowedVideoMime(mime))
            assertFalse("Expected $mime not to be blocked", FfmpegVideoCodecPolicy.isBlockedVideoMime(mime))
        }

        // 未知/空/音频 MIME 不在视频白名单中
        assertFalse(FfmpegVideoCodecPolicy.isAllowedVideoMime(null))
        assertFalse(FfmpegVideoCodecPolicy.isAllowedVideoMime(""))
        assertFalse(FfmpegVideoCodecPolicy.isAllowedVideoMime(MimeTypes.AUDIO_AAC))
        assertFalse(FfmpegVideoCodecPolicy.isAllowedVideoMime("video/x-unknown"))
    }

    // ---------------------------------------------------------------------
    // 2. SafeFfmpegVideoRenderer 阻断 video/av01 抢占 MediaCodecVideoRenderer
    // ---------------------------------------------------------------------

    @Test
    fun safeFfmpegVideoRenderer_rejectsCustomerSamsungAv1Format_allowsHevcAndAvc() {
        val rawFfmpeg = FakeFfmpegVideoRenderer(
            // 模拟原生 FfmpegVideoRenderer 的 bug：对 video/av01 也误报 FORMAT_HANDLED
            claimedMimes = setOf(
                MimeTypes.VIDEO_AV1,
                MimeTypes.VIDEO_H264,
                MimeTypes.VIDEO_H265,
                MimeTypes.VIDEO_H266
            )
        )
        val safeRenderer = SafeFfmpegVideoRenderer(rawFfmpeg)

        // 客户日志精确复现格式：1296x1728 @ 30.254827fps, av01.0.08M.08
        val customerAv1Format = Format.Builder()
            .setId("1")
            .setContainerMimeType(MimeTypes.VIDEO_MP4)
            .setSampleMimeType(MimeTypes.VIDEO_AV1)
            .setCodecs("av01.0.08M.08")
            .setWidth(1296)
            .setHeight(1728)
            .setFrameRate(30.254827f)
            .build()

        // 未包装前：误报 FORMAT_HANDLED
        assertEquals(
            C.FORMAT_HANDLED,
            RendererCapabilities.getFormatSupport(rawFfmpeg.capabilities.supportsFormat(customerAv1Format))
        )

        // 包装后：坚决返回 FORMAT_UNSUPPORTED_SUBTYPE，且不再调用底层 FFmpeg 查询
        val countBeforeSafeQuery = rawFfmpeg.av1QueryCount
        val av1Support = RendererCapabilities.getFormatSupport(
            safeRenderer.capabilities.supportsFormat(customerAv1Format)
        )
        assertEquals(C.FORMAT_UNSUPPORTED_SUBTYPE, av1Support)
        assertEquals(countBeforeSafeQuery, rawFfmpeg.av1QueryCount)

        // 对比 DefaultTrackSelector 选择逻辑：
        // MediaCodecVideoRenderer 对 1296x1728 竖屏 AV1 返回 FORMAT_EXCEEDS_CAPABILITIES (3)
        // SafeFfmpegVideoRenderer 返回 FORMAT_UNSUPPORTED_SUBTYPE (1)
        // 3 > 1 -> TrackSelector 必选 index=0 MediaCodecVideoRenderer（开启 exceedRendererCapabilities 后正常软解）
        val mediaCodecSupport = C.FORMAT_EXCEEDS_CAPABILITIES
        assertTrue(mediaCodecSupport > av1Support)

        // 合法的 HEVC / H.264 / VVC 仍正常放行给 FFmpeg 兜底
        val hevcFormat = Format.Builder()
            .setSampleMimeType(MimeTypes.VIDEO_H265)
            .setWidth(7680)
            .setHeight(4320)
            .build()
        assertEquals(
            C.FORMAT_HANDLED,
            RendererCapabilities.getFormatSupport(safeRenderer.capabilities.supportsFormat(hevcFormat))
        )

        val vvcFormat = Format.Builder()
            .setSampleMimeType(MimeTypes.VIDEO_H266)
            .setWidth(1920)
            .setHeight(1080)
            .build()
        assertEquals(
            C.FORMAT_HANDLED,
            RendererCapabilities.getFormatSupport(safeRenderer.capabilities.supportsFormat(vvcFormat))
        )
    }

    // ---------------------------------------------------------------------
    // 3. MediaCodecOrdering 排序与软解回退策略
    // ---------------------------------------------------------------------

    @Test
    fun mediaCodecOrdering_normalMode_keepsHardwareFirstAndPrefersDav1dOverGav1() {
        val candidates = listOf(
            MediaCodecOrdering.Candidate("c2.android.av1.decoder", "c2.android.av1.decoder", hardwareAccelerated = false),
            MediaCodecOrdering.Candidate("c2.exynos.av1.decoder", "c2.exynos.av1.decoder", hardwareAccelerated = true),
            MediaCodecOrdering.Candidate("c2.android.av1-dav1d.decoder", "c2.android.av1-dav1d.decoder", hardwareAccelerated = false)
        )

        val ordered = MediaCodecOrdering.orderForNormalPlayback(MimeTypes.VIDEO_AV1, candidates)
        assertEquals(
            listOf(
                "c2.exynos.av1.decoder",
                "c2.android.av1-dav1d.decoder",
                "c2.android.av1.decoder"
            ),
            ordered
        )
    }

    @Test
    fun mediaCodecOrdering_softwareFallback_dropsHardwareAndPrefersDav1dThenC2Android() {
        val candidates = listOf(
            MediaCodecOrdering.Candidate("c2.exynos.av1.decoder", "c2.exynos.av1.decoder", hardwareAccelerated = true),
            MediaCodecOrdering.Candidate("OMX.google.av1.decoder", "OMX.google.av1.decoder", hardwareAccelerated = false),
            MediaCodecOrdering.Candidate("c2.android.av1.decoder", "c2.android.av1.decoder", hardwareAccelerated = false),
            MediaCodecOrdering.Candidate("c2.android.av1-dav1d.decoder", "c2.android.av1-dav1d.decoder", hardwareAccelerated = false)
        )

        val ordered = MediaCodecOrdering.orderForSoftwareOnlyFallback(MimeTypes.VIDEO_AV1, candidates)
        assertEquals(
            listOf(
                "c2.android.av1-dav1d.decoder",
                "c2.android.av1.decoder",
                "OMX.google.av1.decoder"
            ),
            ordered
        )
    }

    @Test
    fun mediaCodecOrdering_softwareFallback_fallsBackToHardwareWhenNoSoftwareExists() {
        val hwOnly = listOf(
            MediaCodecOrdering.Candidate("c2.qti.hevc.decoder", "c2.qti.hevc.decoder", hardwareAccelerated = true)
        )
        assertEquals(
            listOf("c2.qti.hevc.decoder"),
            MediaCodecOrdering.orderForSoftwareOnlyFallback(MimeTypes.VIDEO_H265, hwOnly)
        )
    }

    // ---------------------------------------------------------------------
    // 4. MotionPhotoRecoveryPolicy 单次软解重试恢复策略
    // ---------------------------------------------------------------------

    @Test
    fun motionPhotoRecoveryPolicy_retriesOnceOnDecoderFailuresOnly() {
        assertTrue(
            MotionPhotoRecoveryPolicy.shouldRetryWithSoftwareMediaCodec(
                PlaybackException.ERROR_CODE_DECODER_INIT_FAILED,
                alreadyRetried = false
            )
        )
        assertTrue(
            MotionPhotoRecoveryPolicy.shouldRetryWithSoftwareMediaCodec(
                PlaybackException.ERROR_CODE_DECODING_FAILED,
                alreadyRetried = false
            )
        )
        assertTrue(
            MotionPhotoRecoveryPolicy.shouldRetryWithSoftwareMediaCodec(
                PlaybackException.ERROR_CODE_DECODING_FORMAT_EXCEEDS_CAPABILITIES,
                alreadyRetried = false
            )
        )

        // 绝不无限重试
        assertFalse(
            MotionPhotoRecoveryPolicy.shouldRetryWithSoftwareMediaCodec(
                PlaybackException.ERROR_CODE_DECODER_INIT_FAILED,
                alreadyRetried = true
            )
        )

        // 非解码器错误不走软解重试
        assertFalse(
            MotionPhotoRecoveryPolicy.shouldRetryWithSoftwareMediaCodec(
                PlaybackException.ERROR_CODE_IO_FILE_NOT_FOUND,
                alreadyRetried = false
            )
        )
        assertFalse(
            MotionPhotoRecoveryPolicy.shouldRetryWithSoftwareMediaCodec(
                PlaybackException.ERROR_CODE_PARSING_CONTAINER_MALFORMED,
                alreadyRetried = false
            )
        )
    }

    // ---------------------------------------------------------------------
    // 5. 小米 HyperOS AVIF + 内嵌 AV1 MP4 实况照片端到端探测验证
    // ---------------------------------------------------------------------

    @Test
    fun xiaomiHyperOsAvifAv1MotionPhoto_detectedCleanlyAndRoutedAwayFromFfmpeg() {
        val embeddedAv1Mp4 = buildMinimalAv1Mp4(width = 1296, height = 1728)
        val xmp = """
            <x:xmpmeta xmlns:x="adobe:ns:meta/">
              <rdf:RDF xmlns:rdf="http://www.w3.org/1999/02/22-rdf-syntax-ns#">
                <rdf:Description xmlns:GCamera="http://ns.google.com/photos/1.0/camera/"
                  xmlns:MiCamera="http://ns.xiaomi.com/photos/1.0/camera/"
                  GCamera:MotionPhoto="1"
                  GCamera:MotionPhotoVersion="1"
                  GCamera:MotionPhotoPresentationTimestampUs="299970"
                  MiCamera:XMPMeta="1"/>
              </rdf:RDF>
            </x:xmpmeta>
        """.trimIndent().toByteArray(StandardCharsets.UTF_8)

        val avifHeader = ftypBox("avif", listOf("avif", "mif1", "miaf"))
        val metaBox = box("meta", byteArrayOf(0, 0, 0, 0) + box("free", xmp))
        val stillMdat = box("mdat", ByteArray(512) { 0x5A })
        val mpvdBox = box("mpvd", embeddedAv1Mp4)

        val fullFile = avifHeader + metaBox + stillMdat + mpvdBox
        val seg = MotionPhoto.detect(fullFile)
        assertNotNull("Expected AVIF + mpvd AV1 Motion Photo to be detected", seg)
        seg!!
        assertEquals(MotionPhotoBrand.XIAOMI, seg.brand)
        assertEquals(MotionPhotoProtocol.XIAOMI_HYPEROS_HEIC, seg.protocol)
        assertEquals((avifHeader.size + metaBox.size + stillMdat.size + 8).toLong(), seg.offset)
        assertEquals(embeddedAv1Mp4.size.toLong(), seg.length)
        assertEquals(0L, seg.trailingBytesTrimmed)
    }

    @Test
    fun craftedRealAv1MotionPhotoFixture_detectedCleanlyIfPresent() {
        val fixture = File("D:\\Temp\\1\\Andriod\\Agallary\\tmp\\crafted_xiaomi_avif_av1_1296x1728_live.jpg")
        if (!fixture.isFile) return
        val seg = MotionPhoto.detect(fixture)
        assertNotNull("Expected crafted real 1296x1728 AV1 AVIF Motion Photo to be detected", seg)
        seg!!
        assertTrue("Expected positive offset", seg.offset > 0L)
        assertTrue("Expected non-trivial AV1 MP4 length", seg.length > 50_000L)
        assertEquals(0L, seg.trailingBytesTrimmed)
    }

    // ---------------------------------------------------------------------
    // 6. AgallaryRenderersFactory 渲染器顺序与 SafeFfmpegVideoRenderer 包装验证
    // ---------------------------------------------------------------------

    @Test
    fun renderersFactory_placesMediaCodecBeforeSafeFfmpegUnderModeOn() {
        assertEquals(
            DefaultRenderersFactory.EXTENSION_RENDERER_MODE_ON,
            AgallaryRenderersFactory.DEFAULT_EXTENSION_RENDERER_MODE
        )
        assertTrue(AgallaryRenderersFactory.DEFAULT_ENABLE_DECODER_FALLBACK)

        val fakeMediaCodec = FakeFfmpegVideoRenderer(setOf(MimeTypes.VIDEO_AV1, MimeTypes.VIDEO_H265))
        val fakeRawFfmpeg = FakeFfmpegVideoRenderer(setOf(MimeTypes.VIDEO_AV1, MimeTypes.VIDEO_H265))

        // EXTENSION_RENDERER_MODE_ON：index 0 = MediaCodec, index 1 = SafeFfmpegVideoRenderer
        val renderersOn = arrayListOf<Renderer>(fakeMediaCodec)
        AgallaryRenderersFactory.insertSafeFfmpegVideoRenderer(
            DefaultRenderersFactory.EXTENSION_RENDERER_MODE_ON,
            renderersOn
        ) { fakeRawFfmpeg }
        assertEquals(2, renderersOn.size)
        assertEquals(fakeMediaCodec, renderersOn[0])
        assertTrue(renderersOn[1] is SafeFfmpegVideoRenderer)

        val av1Format = Format.Builder()
            .setSampleMimeType(MimeTypes.VIDEO_AV1)
            .setCodecs("av01.0.08M.08")
            .setWidth(1296)
            .setHeight(1728)
            .build()
        assertEquals(
            C.FORMAT_HANDLED,
            RendererCapabilities.getFormatSupport(renderersOn[0].capabilities.supportsFormat(av1Format))
        )
        assertEquals(
            C.FORMAT_UNSUPPORTED_SUBTYPE,
            RendererCapabilities.getFormatSupport(renderersOn[1].capabilities.supportsFormat(av1Format))
        )

        // EXTENSION_RENDERER_MODE_OFF：不追加 FFmpeg 渲染器
        val renderersOff = arrayListOf<Renderer>(fakeMediaCodec)
        AgallaryRenderersFactory.insertSafeFfmpegVideoRenderer(
            DefaultRenderersFactory.EXTENSION_RENDERER_MODE_OFF,
            renderersOff
        ) { fakeRawFfmpeg }
        assertEquals(1, renderersOff.size)
    }

    // ---------------------------------------------------------------------
    // Helpers
    // ---------------------------------------------------------------------

    private class FakeFfmpegVideoRenderer(
        private val claimedMimes: Set<String>
    ) : Renderer, RendererCapabilities {
        var av1QueryCount = 0

        override fun getName(): String = "FfmpegVideoRenderer"
        override fun getTrackType(): Int = C.TRACK_TYPE_VIDEO
        override fun getCapabilities(): RendererCapabilities = this
        override fun supportsFormat(format: Format): Int {
            if (format.sampleMimeType == MimeTypes.VIDEO_AV1) av1QueryCount++
            return if (format.sampleMimeType in claimedMimes) {
                RendererCapabilities.create(C.FORMAT_HANDLED)
            } else {
                RendererCapabilities.create(C.FORMAT_UNSUPPORTED_SUBTYPE)
            }
        }
        override fun supportsMixedMimeTypeAdaptation(): Int = RendererCapabilities.ADAPTIVE_NOT_SUPPORTED
        override fun init(index: Int, playerId: PlayerId, clock: androidx.media3.common.util.Clock) = Unit
        override fun getMediaClock(): MediaClock? = null
        override fun getState(): Int = Renderer.STATE_DISABLED
        override fun enable(
            configuration: RendererConfiguration,
            formats: Array<out Format>,
            stream: SampleStream,
            positionUs: Long,
            joining: Boolean,
            mayRenderStartOfStream: Boolean,
            startPositionUs: Long,
            offsetUs: Long,
            mediaPeriodId: MediaSource.MediaPeriodId
        ) = Unit
        override fun start() = Unit
        override fun replaceStream(
            formats: Array<out Format>,
            stream: SampleStream,
            startPositionUs: Long,
            offsetUs: Long,
            mediaPeriodId: MediaSource.MediaPeriodId
        ) = Unit
        override fun getStream(): SampleStream? = null
        override fun hasReadStreamToEnd(): Boolean = true
        override fun getReadingPositionUs(): Long = C.TIME_END_OF_SOURCE
        override fun setCurrentStreamFinal() = Unit
        override fun isCurrentStreamFinal(): Boolean = true
        override fun maybeThrowStreamError() = Unit
        override fun resetPosition(positionUs: Long, sampleStreamIsResetToKeyFrame: Boolean) = Unit
        override fun setTimeline(timeline: Timeline) = Unit
        override fun render(positionUs: Long, elapsedRealtimeUs: Long) = Unit
        override fun isReady(): Boolean = true
        override fun isEnded(): Boolean = false
        override fun stop() = Unit
        override fun disable() = Unit
        override fun reset() = Unit
        override fun release() = Unit
        override fun handleMessage(messageType: Int, message: Any?) = Unit
    }

    private fun buildMinimalAv1Mp4(width: Int, height: Int): ByteArray {
        val av1c = box("av1C", byteArrayOf(0x81.toByte(), 0x08, 0x0C, 0x00))
        val av01Payload = ByteArrayOutputStream().apply {
            write(ByteArray(6)) // reserved
            write(u16(1))       // data_reference_index
            write(ByteArray(16))
            write(u16(width))
            write(u16(height))
            write(u32(0x00480000))
            write(u32(0x00480000))
            write(u32(0))
            write(u16(1))
            write(ByteArray(32))
            write(u16(0x0018))
            write(u16(0xFFFF))
            write(av1c)
        }.toByteArray()
        val stsd = box("stsd", byteArrayOf(0, 0, 0, 0) + u32(1) + box("av01", av01Payload))
        val moov = box("moov", box("trak", box("mdia", box("minf", box("stbl", stsd)))))
        val mdat = box("mdat", ByteArray(256) { 0x11 })
        return ftypBox("isom", listOf("isom", "av01", "mp41")) + moov + mdat
    }

    private fun ftypBox(major: String, compat: List<String>): ByteArray {
        val out = ByteArrayOutputStream()
        out.write(major.toByteArray(StandardCharsets.US_ASCII))
        out.write(u32(0))
        for (c in compat) out.write(c.toByteArray(StandardCharsets.US_ASCII))
        return box("ftyp", out.toByteArray())
    }

    private fun box(type: String, payload: ByteArray): ByteArray {
        val size = 8 + payload.size
        val out = ByteArrayOutputStream(size)
        out.write(u32(size))
        out.write(type.toByteArray(StandardCharsets.US_ASCII))
        out.write(payload)
        return out.toByteArray()
    }

    private fun u32(v: Int): ByteArray = byteArrayOf(
        ((v ushr 24) and 0xFF).toByte(),
        ((v ushr 16) and 0xFF).toByte(),
        ((v ushr 8) and 0xFF).toByte(),
        (v and 0xFF).toByte()
    )

    private fun u16(v: Int): ByteArray = byteArrayOf(
        ((v ushr 8) and 0xFF).toByte(),
        (v and 0xFF).toByte()
    )
}
