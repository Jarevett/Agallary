package com.agallary

import com.agallary.av.data.ResumePolicy
import com.agallary.av.media.MediaCapability
import com.agallary.av.media.MediaInfo
import com.agallary.av.media.TrackInfo
import com.agallary.av.ui.PlayerKeepScreenOnLogic
import com.agallary.av.ui.VideoBadgeFormatter
import com.agallary.decode.HdrSyncProbe
import com.agallary.format.ImageFormat
import com.agallary.meta.MetaExtractor
import com.agallary.meta.TiffData
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 1.6.1 核心修复 JVM 单元测试：
 * - Req #3: HDR 头部快探（UltraHDR JPEG / HEIF tmap / SDR 区分）
 * - Req #6: 全视频类型与杜比视界 P5 重建续播策略（ResumePolicy）
 * - Req #10: 视频左上角徽标精简格式化（VideoBadgeFormatter）
 * - Req #15: 图片元数据焦段解析与移除显示分辨率 / 位置来源（MetaExtractor）
 * - Req #17: 视频播放防熄屏策略（PlayerKeepScreenOnLogic）
 */
class Fixer161Test {

    // ---------------- Req #6：视频续播策略（含杜比视界与短片） ----------------

    @Test
    fun resumePolicy_longVideo_keepsMiddleAndSkipsHeadAndTail() {
        val duration = 120_000L
        assertFalse(ResumePolicy.shouldKeep(0L, duration))
        assertFalse(ResumePolicy.shouldKeep(2_500L, duration))
        assertTrue(ResumePolicy.shouldKeep(3_000L, duration))
        assertTrue(ResumePolicy.shouldKeep(60_000L, duration))
        assertTrue(ResumePolicy.shouldKeep(115_000L, duration))
        assertFalse(ResumePolicy.shouldKeep(116_000L, duration))
    }

    @Test
    fun resumePolicy_shortDolbyVisionClip_usesAdaptiveHeadTailBounds() {
        // 8 秒杜比视界测试片在 4 秒退出时应保留续播点（旧固定 3s/5s 阈值会全部丢弃）
        assertTrue(ResumePolicy.shouldKeep(4_000L, 8_000L))
        assertTrue(ResumePolicy.shouldKeep(5_000L, 10_000L))
        assertFalse(ResumePolicy.shouldKeep(500L, 8_000L))
        assertFalse(ResumePolicy.shouldKeep(7_500L, 8_000L))
        // 极短 <2s 片段不保存
        assertFalse(ResumePolicy.shouldKeep(1_000L, 1_800L))
    }

    @Test
    fun resumePolicy_rebuildPreservesPositionAcrossDvShaderSwitch() {
        // 后台 MediaProbe 触发 DV5 useDvGlShader=true 重建时，新播放器 currentPos=0 不得覆盖已恢复的 15s
        assertEquals(
            15_000L,
            ResumePolicy.resolveRebuildPosition(currentPosMs = 0L, pendingSeekMs = 15_000L, lastKnownPosMs = 0L)
        )
        assertEquals(
            22_500L,
            ResumePolicy.resolveRebuildPosition(currentPosMs = 0L, pendingSeekMs = 0L, lastKnownPosMs = 22_500L)
        )
        assertEquals(
            31_000L,
            ResumePolicy.resolveRebuildPosition(currentPosMs = 31_000L, pendingSeekMs = 15_000L, lastKnownPosMs = 22_500L)
        )
    }

    @Test
    fun resumePolicy_bookmarkTakesPriorityAndRespectsSetting() {
        assertEquals(12_000L to "bookmark", ResumePolicy.resolveResumeTarget(12_000L, 8_000L, resumeEnabled = true))
        assertEquals(8_000L to "resume", ResumePolicy.resolveResumeTarget(null, 8_000L, resumeEnabled = true))
        assertEquals(0L to "none", ResumePolicy.resolveResumeTarget(null, 8_000L, resumeEnabled = false))
    }

    // ---------------- Req #10：视频左上角精简徽标 ----------------

    @Test
    fun videoBadgeFormatter_stripsContainerAndSimplifiesHevcVvcDolbyVision() {
        assertEquals("H.265", MediaCapability.codecLabel("video/hevc"))
        assertEquals("H.266", MediaCapability.codecLabel("video/vvc"))
        assertEquals("H.264", MediaCapability.codecLabel("video/avc"))

        val hevcMp4 = MediaInfo(
            container = "MP4",
            durationMs = 60_000L,
            sizeBytes = 10_000_000L,
            video = TrackInfo(isVideo = true, mime = "video/hevc", width = 1920, height = 1080),
            audioTracks = listOf(TrackInfo(isVideo = false, mime = "audio/mp4a-latm"))
        )
        assertEquals("H.265 · AAC", VideoBadgeFormatter.formatTopBadge(hevcMp4))

        val vvcMp4 = MediaInfo(
            container = "MP4",
            durationMs = 60_000L,
            sizeBytes = 10_000_000L,
            video = TrackInfo(isVideo = true, mime = "video/vvc", width = 1920, height = 1080),
            audioTracks = listOf(TrackInfo(isVideo = false, mime = "audio/mp4a-latm"))
        )
        assertEquals("H.266 · AAC", VideoBadgeFormatter.formatTopBadge(vvcMp4))

        val dvP5Mp4 = MediaInfo(
            container = "MP4",
            durationMs = 30_000L,
            sizeBytes = 20_000_000L,
            video = TrackInfo(
                isVideo = true,
                mime = "video/dolby-vision",
                width = 3840,
                height = 2160,
                dolbyVision = true,
                dolbyVisionProfile = 5
            ),
            audioTracks = listOf(TrackInfo(isVideo = false, mime = "audio/eac3"))
        )
        assertEquals("Dolby Vision · E-AC-3", VideoBadgeFormatter.formatTopBadge(dvP5Mp4))

        // 即使容器写的是 HEVC + dolbyVision=true (Profile 8)，也精简显示为 Dolby Vision
        val dvP8Mkv = MediaInfo(
            container = "MKV",
            durationMs = 30_000L,
            sizeBytes = 20_000_000L,
            video = TrackInfo(
                isVideo = true,
                mime = "video/hevc",
                width = 3840,
                height = 2160,
                dolbyVision = true,
                dolbyVisionProfile = 8
            ),
            audioTracks = listOf(TrackInfo(isVideo = false, mime = "audio/ac3"))
        )
        assertEquals("Dolby Vision · AC-3", VideoBadgeFormatter.formatTopBadge(dvP8Mkv))

        // 带外挂字幕
        assertEquals("H.265 · AAC · 字幕: chs.srt", VideoBadgeFormatter.formatTopBadge(hevcMp4, "chs.srt"))

        // 初始占位信息（mime 为空）绝不显示 MP4 容器名
        val provisional = MediaInfo(
            container = "MP4",
            durationMs = 10_000L,
            sizeBytes = 1_000_000L,
            video = TrackInfo(isVideo = true, mime = "", width = 1920, height = 1080),
            audioTracks = emptyList()
        )
        assertEquals("", VideoBadgeFormatter.formatTopBadge(provisional))

        // 纯音频去重保留格式
        val audioFlac = MediaInfo(
            container = "FLAC",
            durationMs = 180_000L,
            sizeBytes = 30_000_000L,
            video = null,
            audioTracks = listOf(TrackInfo(isVideo = false, mime = "audio/flac"))
        )
        assertEquals("FLAC", VideoBadgeFormatter.formatTopBadge(audioFlac))
    }

    // ---------------- Req #15：元数据焦段 + 移除显示分辨率与位置来源 ----------------

    @Test
    fun metaExtractor_addsFocalLength_andRemovesDisplayResAndLocationSource() {
        assertEquals(5.7, MetaExtractor.parseRationalOrDouble("570/100")!!, 0.001)
        assertEquals("5.7mm（等效 26mm）", MetaExtractor.formatFocalDisplay("570/100", "26"))
        assertEquals("50mm", MetaExtractor.formatFocalDisplay("50/1", "50"))
        assertEquals("24mm", MetaExtractor.formatFocalDisplay("24", null))
        assertEquals("等效 35mm", MetaExtractor.formatFocalDisplay(null, "35"))
        assertNull(MetaExtractor.formatFocalDisplay(null, null))

        val tiff = TiffData(
            make = "Xiaomi",
            model = "15 Ultra",
            exposureTime = "1/250s",
            fNumber = "1.6",
            iso = "100",
            focalLength = "8.7",
            focalLength35 = "23",
            latitude = 31.2304,
            longitude = 121.4737
        )
        val meta = MetaExtractor.collectPure(
            uriString = "content://media/external/images/media/1",
            bytes = ByteArray(0),
            name = "IMG_001.jpg",
            sizeBytes = 4_500_000L,
            bitmapWidth = 2000,
            bitmapHeight = 1500,
            outputDepthLabel = "8 bit",
            colorSpaceName = "sRGB",
            colorSpaceWideGamut = false,
            decodedBy = "硬件解码",
            sourceSize = 8000 to 6000,
            knownFormat = ImageFormat.JPEG,
            elapsedMs = 18L,
            tiff = tiff
        )

        // 图像区只显示源分辨率，绝不出现"显示分辨率"
        assertTrue(meta.imageRows.any { it.label == "分辨率" && it.value == "8000 × 6000" })
        assertFalse(meta.imageRows.any { it.label == "显示分辨率" })
        assertFalse(meta.imageRows.any { it.label == "原始分辨率" })

        // 拍摄区包含独立"焦段"行
        assertTrue(meta.captureRows.any { it.label == "焦段" && it.value == "8.7mm（等效 23mm）" })

        // 位置区只显示经纬度，绝不出现"来源"
        assertTrue(meta.locationRows.any { it.label == "经纬度" })
        assertFalse(meta.locationRows.any { it.label == "来源" })
    }

    // ---------------- Req #17：视频播放防熄屏逻辑 ----------------

    @Test
    fun keepScreenOn_activeOnlyWhenVideoPlayingOutsidePip() {
        assertTrue(PlayerKeepScreenOnLogic.shouldKeepScreenOn(hasVideo = true, isPlaying = true, inPip = false))
        assertFalse(PlayerKeepScreenOnLogic.shouldKeepScreenOn(hasVideo = true, isPlaying = false, inPip = false))
        assertFalse(PlayerKeepScreenOnLogic.shouldKeepScreenOn(hasVideo = true, isPlaying = true, inPip = true))
        assertFalse(PlayerKeepScreenOnLogic.shouldKeepScreenOn(hasVideo = false, isPlaying = true, inPip = false))
    }

    // ---------------- Req #3：HDR 头部快速同步探测 ----------------

    @Test
    fun hdrSyncProbe_detectsUltraHdrJpegAndHeifGainmapHeaders() {
        val ultraHdrJpeg = ("....http://ns.adobe.com/hdr-gain-map/1.0/ hdrgm:Version=\"1.0\"....").toByteArray(Charsets.US_ASCII)
        assertTrue(HdrSyncProbe.isLikelyHdrHeader(ultraHdrJpeg, ImageFormat.JPEG))

        val sdrJpeg = "JFIF................Exif................".toByteArray(Charsets.US_ASCII)
        assertFalse(HdrSyncProbe.isLikelyHdrHeader(sdrJpeg, ImageFormat.JPEG))

        val heifTmap = "....ftypheic....meta....tmap....".toByteArray(Charsets.US_ASCII)
        assertTrue(HdrSyncProbe.isLikelyHdrHeader(heifTmap, ImageFormat.HEIF))
    }
}
