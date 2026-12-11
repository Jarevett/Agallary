package com.agallary

import androidx.media3.common.C
import com.agallary.av.media.FgsLifecycleGate
import com.agallary.av.media.MediaCapability
import com.agallary.av.media.MediaInfo
import com.agallary.av.media.MediaProbe
import com.agallary.av.media.TrackInfo
import com.agallary.av.ui.AudioFormatFormatter
import com.agallary.av.ui.PlayerBackgroundLogic
import com.agallary.av.ui.PlayerGlassBackdrop
import com.agallary.av.ui.PlayerOpenPolicy
import com.agallary.av.ui.ViewerDockLayout
import com.agallary.av.ui.ViewerDockSlot
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream

/**
 * Agallary 2.4.0 回归单元测试（纯 JVM，无设备依赖）：
 * 1. 照片查看器底部 Dock 槽位数量（普通静态照片 4 个控件、实况照片 5 个控件、动图 5 个控件）；
 * 2. 纯音频文件头/ID3v2 跳过/MIME/扩展名全格式识别（FLAC/WAV/OGG/OPUS/M4A/AAC/ALAC/APE/WMA/AC-3/DTS/DSF/MP3）；
 * 3. 纯音频左上角格式徽标格式化（杜绝非 MP3 音频误显 MP3 及重复拼接）；
 * 4. 纯音频切后台与息屏默认持续播放策略（不受视频后台播放关闭开关限制）。
 */
class ViewerPlayer240Test {

    // -------------------------------------------------------------------------
    // 1. Viewer Bottom Dock Slot Count & Centered Delete (2.4.2 #3)
    // -------------------------------------------------------------------------

    @Test
    fun viewerDockLayout_placesDeleteAtCenterAcrossPhotoTypes() {
        // Normal static photo: 5 symmetric slots, DELETE strictly at center index 2
        val staticSlots = ViewerDockLayout.resolveSlots(
            showShare = true,
            showEdit = true,
            showDelete = true,
            showRestore = false,
            showBookmark = true,
            hasMotion = false,
            hasAnimated = false
        )
        assertEquals(
            listOf(
                ViewerDockSlot.SHARE,
                ViewerDockSlot.EDIT,
                ViewerDockSlot.DELETE,
                ViewerDockSlot.BOOKMARK,
                ViewerDockSlot.INFO
            ),
            staticSlots
        )
        assertEquals(5, staticSlots.size)
        assertEquals(ViewerDockSlot.DELETE, staticSlots[staticSlots.size / 2])

        // Animated photo (GIF / WebP / AVIF / JXL): 5 symmetric slots, DELETE strictly at center index 2
        val animatedSlots = ViewerDockLayout.resolveSlots(
            showShare = true,
            showEdit = false,
            showDelete = true,
            showRestore = false,
            showBookmark = true,
            hasMotion = false,
            hasAnimated = true
        )
        assertEquals(
            listOf(
                ViewerDockSlot.SHARE,
                ViewerDockSlot.TOGGLE_ANIM,
                ViewerDockSlot.DELETE,
                ViewerDockSlot.BOOKMARK,
                ViewerDockSlot.INFO
            ),
            animatedSlots
        )
        assertEquals(5, animatedSlots.size)
        assertEquals(ViewerDockSlot.DELETE, animatedSlots[animatedSlots.size / 2])

        // Motion photo: 6 compact slots preserving all controls, DELETE in the middle (index 2)
        val motionSlots = ViewerDockLayout.resolveSlots(
            showShare = true,
            showEdit = true,
            showDelete = true,
            showRestore = false,
            showBookmark = true,
            hasMotion = true,
            hasAnimated = false
        )
        assertEquals(
            listOf(
                ViewerDockSlot.SHARE,
                ViewerDockSlot.EDIT,
                ViewerDockSlot.DELETE,
                ViewerDockSlot.PLAY_MOTION,
                ViewerDockSlot.BOOKMARK,
                ViewerDockSlot.INFO
            ),
            motionSlots
        )
        assertEquals(6, motionSlots.size)
        assertEquals(2, motionSlots.indexOf(ViewerDockSlot.DELETE))

        // Recently Deleted (Trash): 3 symmetric slots, DELETE strictly at center index 1
        val trashSlots = ViewerDockLayout.resolveSlots(
            showShare = false,
            showEdit = false,
            showDelete = true,
            showRestore = true,
            showBookmark = false,
            hasMotion = false,
            hasAnimated = false
        )
        assertEquals(
            listOf(ViewerDockSlot.RESTORE, ViewerDockSlot.DELETE, ViewerDockSlot.INFO),
            trashSlots
        )
        assertEquals(ViewerDockSlot.DELETE, trashSlots[trashSlots.size / 2])

        // Hidden Vault: no delete, [RESTORE, INFO]
        val hiddenSlots = ViewerDockLayout.resolveSlots(
            showShare = false,
            showEdit = false,
            showDelete = false,
            showRestore = true,
            showBookmark = false,
            hasMotion = false,
            hasAnimated = false
        )
        assertEquals(listOf(ViewerDockSlot.RESTORE, ViewerDockSlot.INFO), hiddenSlots)
    }

    // -------------------------------------------------------------------------
    // 2. Audio Format Detection (including ID3v2-wrapped FLAC/WAV/AAC)
    // -------------------------------------------------------------------------

    private fun wrapWithId3v2(payload: ByteArray, paddingLen: Int = 32): ByteArray {
        val out = ByteArrayOutputStream()
        val tagSize = paddingLen
        out.write("ID3".toByteArray(Charsets.US_ASCII))
        out.write(3); out.write(0) // v2.3
        out.write(0) // flags
        // synchsafe 4-byte size
        out.write((tagSize ushr 21) and 0x7F)
        out.write((tagSize ushr 14) and 0x7F)
        out.write((tagSize ushr 7) and 0x7F)
        out.write(tagSize and 0x7F)
        out.write(ByteArray(paddingLen))
        out.write(payload)
        return out.toByteArray()
    }

    private fun padHeader(prefix: ByteArray, total: Int = 32): ByteArray =
        ByteArray(maxOf(total, prefix.size)).also { System.arraycopy(prefix, 0, it, 0, prefix.size) }

    @Test
    fun detectAudioHeaderFormat_identifiesAllMajorFormatsAndSkipsId3v2() {
        // Plain FLAC & ID3v2-prefixed FLAC (must NOT be misclassified as MP3!)
        val flac = padHeader("fLaC".toByteArray(Charsets.US_ASCII))
        assertEquals("FLAC" to "audio/flac", MediaProbe.detectAudioHeaderFormat(flac))

        val id3Flac = wrapWithId3v2(flac, paddingLen = 40)
        assertEquals("FLAC" to "audio/flac", MediaProbe.detectAudioHeaderFormat(id3Flac))

        // WAV
        val wav = padHeader("RIFF\u0024\u0000\u0000\u0000WAVEfmt ".toByteArray(Charsets.ISO_8859_1))
        assertEquals("WAV" to "audio/raw", MediaProbe.detectAudioHeaderFormat(wav))

        // OGG Opus vs Vorbis
        val opus = padHeader(("OggS" + "\u0000".repeat(24) + "OpusHead").toByteArray(Charsets.ISO_8859_1), 64)
        assertEquals("OPUS" to "audio/opus", MediaProbe.detectAudioHeaderFormat(opus))

        val vorbis = padHeader(("OggS" + "\u0000".repeat(24) + "\u0001vorbis").toByteArray(Charsets.ISO_8859_1), 64)
        assertEquals("OGG" to "audio/vorbis", MediaProbe.detectAudioHeaderFormat(vorbis))

        // APE, DSF, WMA, AC-3, DTS, ADTS AAC, MP3
        assertEquals("APE" to "audio/ape", MediaProbe.detectAudioHeaderFormat(padHeader("MAC ".toByteArray())))
        assertEquals("DSF" to "audio/dsf", MediaProbe.detectAudioHeaderFormat(padHeader("DSD ".toByteArray())))
        assertEquals(
            "WMA" to "audio/x-ms-wma",
            MediaProbe.detectAudioHeaderFormat(padHeader(byteArrayOf(0x30, 0x26, 0xB2.toByte(), 0x75)))
        )
        assertEquals(
            "AC-3" to "audio/ac3",
            MediaProbe.detectAudioHeaderFormat(padHeader(byteArrayOf(0x0B, 0x77, 0x00, 0x00)))
        )
        assertEquals(
            "DTS" to "audio/vnd.dts",
            MediaProbe.detectAudioHeaderFormat(padHeader(byteArrayOf(0x7F, 0xFE.toByte(), 0x80.toByte(), 0x01)))
        )
        assertEquals(
            "AAC" to "audio/aac",
            MediaProbe.detectAudioHeaderFormat(padHeader(byteArrayOf(0xFF.toByte(), 0xF1.toByte(), 0x50, 0x80.toByte())))
        )
        assertEquals(
            "MP3" to "audio/mpeg",
            MediaProbe.detectAudioHeaderFormat(padHeader(byteArrayOf(0xFF.toByte(), 0xFB.toByte(), 0x90.toByte(), 0x00)))
        )

        // Huge ID3v2 > 64KB fallback trusts MediaExtractor real MIME rather than guessing MP3
        val hugeId3Header = ByteArray(64).apply {
            this[0] = 'I'.code.toByte(); this[1] = 'D'.code.toByte(); this[2] = '3'.code.toByte()
            this[6] = 0x01 // synchsafe 2MB tag exceeds buffer
        }
        val detected = MediaProbe.detectAudioHeaderFormat(
            head = hugeId3Header,
            trackMime = "audio/flac",
            fileNameHint = "track.flac"
        )
        assertNotNull(detected)
        assertEquals("FLAC", detected!!.first)
        assertEquals("audio/flac", detected.second)
    }

    // -------------------------------------------------------------------------
    // 3. Audio Top-Left Format Badge Formatting
    // -------------------------------------------------------------------------

    @Test
    fun audioFormatFormatter_neverStuckOnMp3ForNonMp3Files() {
        // Provisional frame-0 FLAC where MediaStore mime was empty and fallback used audio/mpeg
        val provisionalFlac = MediaInfo(
            container = "FLAC",
            durationMs = 180_000,
            sizeBytes = 32_000_000,
            video = null,
            audioTracks = listOf(TrackInfo(isVideo = false, mime = "audio/mpeg"))
        )
        assertEquals(
            "FLAC",
            AudioFormatFormatter.formatTopBadge(
                info = provisionalFlac,
                liveAudioTracks = emptyList(),
                displayName = "symphony.flac",
                isProvisional = true
            )
        )

        // Mis-sniffed "MP3" container overridden by live ExoPlayer audio/opus track
        val liveOpus = MediaInfo(
            container = "MP3",
            durationMs = 120_000,
            sizeBytes = 2_000_000,
            video = null,
            audioTracks = listOf(TrackInfo(isVideo = false, mime = "audio/opus"))
        )
        assertEquals(
            "OPUS",
            AudioFormatFormatter.formatTopBadge(
                info = liveOpus,
                liveAudioTracks = listOf(TrackInfo(isVideo = false, mime = "audio/opus")),
                displayName = "voice.opus",
                isProvisional = false
            )
        )

        // WAV with PCM 16-bit
        val wavInfo = MediaInfo(
            container = "WAV",
            durationMs = 60_000,
            sizeBytes = 10_000_000,
            video = null,
            audioTracks = listOf(TrackInfo(isVideo = false, mime = "audio/raw", pcmEncoding = C.ENCODING_PCM_16BIT))
        )
        assertEquals(
            "WAV · PCM 16-bit",
            AudioFormatFormatter.formatTopBadge(wavInfo, emptyList(), "sample.wav", isProvisional = false)
        )

        // M4A with ALAC
        val alacInfo = MediaInfo(
            container = "M4A",
            durationMs = 200_000,
            sizeBytes = 25_000_000,
            video = null,
            audioTracks = listOf(TrackInfo(isVideo = false, mime = "audio/alac"))
        )
        assertEquals(
            "M4A · ALAC",
            AudioFormatFormatter.formatTopBadge(alacInfo, emptyList(), "lossless.m4a", isProvisional = false)
        )

        // Real MP3 (deduplicated)
        val mp3Info = MediaInfo(
            container = "MP3",
            durationMs = 200_000,
            sizeBytes = 5_000_000,
            video = null,
            audioTracks = listOf(TrackInfo(isVideo = false, mime = "audio/mpeg"))
        )
        assertEquals(
            "MP3",
            AudioFormatFormatter.formatTopBadge(mp3Info, emptyList(), "song.mp3", isProvisional = false)
        )

        // MediaCapability codecLabel covers DSF / AIFF / OGG
        assertEquals("DSF", MediaCapability.codecLabel("audio/dsf"))
        assertEquals("AIFF", MediaCapability.codecLabel("audio/aiff"))
        assertEquals("OGG", MediaCapability.codecLabel("audio/ogg"))
    }

    // -------------------------------------------------------------------------
    // 4. Audio Always Continues in Background & Screen Off
    // -------------------------------------------------------------------------

    @Test
    fun audioBackgroundPlayback_remainsActiveEvenWhenVideoBackgroundSettingIsOff() {
        val hasVideo = false
        val videoBgSetting = false
        val effectiveBg = !hasVideo || videoBgSetting

        assertTrue(PlayerBackgroundLogic.shouldUseWakeLock(effectiveBg))
        assertTrue(PlayerBackgroundLogic.shouldKeepPlayingOnStop(effectiveBg, isPlaying = true, inPip = false))
        assertTrue(
            PlayerBackgroundLogic.shouldStartForegroundService(
                backgroundVideoPlay = effectiveBg,
                isPlaying = true,
                isChangingConfigurations = false,
                inPip = false
            )
        )
        assertFalse(
            PlayerBackgroundLogic.shouldDetachVideoSurfaceOnBackground(
                hasVideo = false,
                keepPlayingInBackground = true,
                inPip = false
            )
        )
        // Manual pause stops background playback
        assertFalse(PlayerBackgroundLogic.shouldKeepPlayingOnStop(effectiveBg, isPlaying = false, inPip = false))
    }

    // -------------------------------------------------------------------------
    // 5. Android 12-14 FGS Race Protection (ForegroundServiceDidNotStartInTimeException)
    // -------------------------------------------------------------------------

    @Test
    fun fgsLifecycleGate_defersStopUntilStartForegroundCompletesAndDedupesStart() {
        val gate = FgsLifecycleGate()

        // 1. start() followed immediately by stop() BEFORE onStartCommand -> MUST defer, never stopService()
        assertEquals(FgsLifecycleGate.StartAction.START_FGS, gate.onRequestStart("song.flac", isAudio = true))
        // Duplicate start() (e.g. ON_PAUSE then ON_STOP) must NOT issue a second startForegroundService()
        assertEquals(FgsLifecycleGate.StartAction.NO_OP, gate.onRequestStart("song.flac", isAudio = true))
        // Immediate stop() 0.5s later while FGS start is still in-flight
        assertEquals(FgsLifecycleGate.StopAction.DEFER_UNTIL_FOREGROUND, gate.onRequestStop())

        // When onStartCommand arrives, it MUST call startForeground() first and then immediately stopSelf()
        val plan = gate.onStartCommand(isStartAction = true, isStopAction = false)
        assertTrue(plan.mustCallStartForeground)
        assertTrue(plan.shouldStopAfterForeground)
        assertTrue(gate.onForegroundPromoted(isStartAction = true, shouldStopAfter = plan.shouldStopAfterForeground))
        gate.onServiceDestroyed()

        // Subsequent redundant stop() is a clean NO_OP
        assertEquals(FgsLifecycleGate.StopAction.NO_OP, gate.onRequestStop())

        // 2. Normal lifecycle: start -> onStartCommand(active) -> update title -> stop -> STOP_NOW
        assertEquals(FgsLifecycleGate.StartAction.START_FGS, gate.onRequestStart("track1.mp3", isAudio = true))
        val plan2 = gate.onStartCommand(isStartAction = true, isStopAction = false)
        assertTrue(plan2.mustCallStartForeground)
        assertFalse(plan2.shouldStopAfterForeground)
        assertFalse(gate.onForegroundPromoted(isStartAction = true, shouldStopAfter = false))

        // While already foreground: same title is NO_OP, changed title updates notification in-place (no new FGS!)
        assertEquals(FgsLifecycleGate.StartAction.NO_OP, gate.onRequestStart("track1.mp3", isAudio = true))
        assertEquals(FgsLifecycleGate.StartAction.UPDATE_NOTIFICATION, gate.onRequestStart("track2.flac", isAudio = true))

        // Safe to call stopService() once foreground is active and no pending FGS start exists
        assertEquals(FgsLifecycleGate.StopAction.STOP_NOW, gate.onRequestStop())
        gate.onServiceDestroyed()

        // 3. Deferred stop cancelled by a fresh start() before onStartCommand arrives
        assertEquals(FgsLifecycleGate.StartAction.START_FGS, gate.onRequestStart("video.mp4", isAudio = false))
        assertEquals(FgsLifecycleGate.StopAction.DEFER_UNTIL_FOREGROUND, gate.onRequestStop())
        assertEquals(FgsLifecycleGate.StartAction.NO_OP, gate.onRequestStart("video.mp4", isAudio = false))
        val plan3 = gate.onStartCommand(isStartAction = true, isStopAction = false)
        assertTrue(plan3.mustCallStartForeground)
        assertFalse(plan3.shouldStopAfterForeground)
        assertFalse(gate.onForegroundPromoted(isStartAction = true, shouldStopAfter = false))
    }

    // -------------------------------------------------------------------------
    // 6. Real-Time Video Glass Backdrop: Micro-Frame StackBlur & Viewport Crop (2.4.1 #3)
    // -------------------------------------------------------------------------

    @Test
    fun playerGlassBackdrop_stackBlurPreservesUniformColorAndSmoothsEdges() {
        // 1. Micro-frame sizing preserves aspect ratio with maxSide=160
        assertEquals(160 to 90, PlayerGlassBackdrop.computeMicroFrameSize(3840, 2160, 160))
        assertEquals(90 to 160, PlayerGlassBackdrop.computeMicroFrameSize(1080, 1920, 160))
        assertEquals(160 to 160, PlayerGlassBackdrop.computeMicroFrameSize(1000, 1000, 160))

        // 2. Uniform color must NOT darken or shift across 2-pass blur
        val w = 32
        val h = 18
        val uniformColor = 0xFF3388CC.toInt()
        val uniform = IntArray(w * h) { uniformColor }
        PlayerGlassBackdrop.stackBlurPixels(uniform, w, h, radius = 6, passes = 2)
        for (px in uniform) {
            assertEquals(uniformColor, px)
        }

        // 3. Sharp red|blue vertical split becomes a smooth monotonic gradient across the seam
        val red = 0xFFFF0000.toInt()
        val blue = 0xFF0000FF.toInt()
        val split = IntArray(w * h) { idx -> if (idx % w < w / 2) red else blue }
        PlayerGlassBackdrop.stackBlurPixels(split, w, h, radius = 4, passes = 2)
        val midRow = (h / 2) * w
        val farLeftR = (split[midRow + 0] ushr 16) and 0xFF
        val seamLeftR = (split[midRow + (w / 2 - 1)] ushr 16) and 0xFF
        val seamRightR = (split[midRow + (w / 2)] ushr 16) and 0xFF
        val farRightR = (split[midRow + (w - 1)] ushr 16) and 0xFF
        assertTrue("Expected monotonic smooth blur transition: $farLeftR > $seamLeftR > $seamRightR > $farRightR",
            farLeftR > seamLeftR && seamLeftR > seamRightR && seamRightR > farRightR)
        // Seam center must blend both red and blue channels cleanly (not sharp 255/0)
        val seamLeftB = split[midRow + (w / 2 - 1)] and 0xFF
        assertTrue("Expected blended blue at seam: $seamLeftB", seamLeftB in 40..200)

        // 4. Tiny 1x1 / 2x2 buffers do not crash
        val tiny = intArrayOf(red)
        PlayerGlassBackdrop.stackBlurPixels(tiny, 1, 1, radius = 6, passes = 2)
        assertEquals(red, tiny[0])
    }

    @Test
    fun playerGlassBackdrop_viewportCropMappingAndSamplingPolicy() {
        // Landscape 16:9 full screen: Top Bar maps 1:1 to top strip of 160x90 blurred video
        val landscapeVideo = PlayerGlassBackdrop.RectBounds(0f, 0f, 1920f, 1080f)
        val topBarLandscape = PlayerGlassBackdrop.RectBounds(0f, 0f, 1920f, 180f)
        val cropTopLandscape = PlayerGlassBackdrop.computeBackdropSrcRect(
            ctrlInRoot = topBarLandscape,
            videoInRoot = landscapeVideo,
            rootW = 1920f,
            rootH = 1080f,
            bmpW = 160,
            bmpH = 90,
            isFullRootBackdrop = false
        )
        assertEquals(0, cropTopLandscape.x)
        assertEquals(0, cropTopLandscape.y)
        assertEquals(160, cropTopLandscape.width)
        assertEquals(15, cropTopLandscape.height)

        // Portrait 16:9 letterboxed video (y = 896..1504): Top Bar (y = 0..220) samples top 18% ambient edge band
        val portraitVideo = PlayerGlassBackdrop.RectBounds(0f, 896f, 1080f, 1504f)
        val topBarPortrait = PlayerGlassBackdrop.RectBounds(0f, 0f, 1080f, 220f)
        val cropTopPortrait = PlayerGlassBackdrop.computeBackdropSrcRect(
            ctrlInRoot = topBarPortrait,
            videoInRoot = portraitVideo,
            rootW = 1080f,
            rootH = 2400f,
            bmpW = 160,
            bmpH = 90,
            isFullRootBackdrop = false
        )
        assertEquals(0, cropTopPortrait.y)
        assertTrue("Top bar above letterboxed video must refract non-empty top edge strip", cropTopPortrait.height >= 14)

        // Bottom Dock (y = 2060..2340) below portrait letterbox samples bottom 18% ambient edge band
        val dockPortrait = PlayerGlassBackdrop.RectBounds(40f, 2060f, 1040f, 2340f)
        val cropDockPortrait = PlayerGlassBackdrop.computeBackdropSrcRect(
            ctrlInRoot = dockPortrait,
            videoInRoot = portraitVideo,
            rootW = 1080f,
            rootH = 2400f,
            bmpW = 160,
            bmpH = 90,
            isFullRootBackdrop = false
        )
        assertTrue("Bottom dock must sample bottom edge of video", cropDockPortrait.y >= 70)
        assertEquals(90, cropDockPortrait.y + cropDockPortrait.height)

        // Full-root DV backdrop maps strictly inside the video sub-region (never dead black bars)
        val cropDvDock = PlayerGlassBackdrop.computeBackdropSrcRect(
            ctrlInRoot = dockPortrait,
            videoInRoot = portraitVideo,
            rootW = 1080f,
            rootH = 2400f,
            bmpW = 72,
            bmpH = 160,
            isFullRootBackdrop = true
        )
        assertTrue("DV full-root crop must stay inside video vertical bounds", cropDvDock.y in 59..100)
        assertTrue("DV full-root crop bottom must stay <= video bottom", cropDvDock.y + cropDvDock.height <= 102)

        // Sampling gate: ONLY active for Video + GLASS + !PiP + visible controls/menus/sheets
        assertTrue(PlayerGlassBackdrop.shouldSampleBackdrop(true, true, false, true))
        assertFalse(PlayerGlassBackdrop.shouldSampleBackdrop(true, true, false, false)) // hidden controls -> 0 overhead
        assertFalse(PlayerGlassBackdrop.shouldSampleBackdrop(true, false, false, true)) // TRANSPARENT / Power-Save / SOLID
        assertFalse(PlayerGlassBackdrop.shouldSampleBackdrop(true, true, true, true))   // PiP -> off
        assertFalse(PlayerGlassBackdrop.shouldSampleBackdrop(false, true, false, true)) // Audio uses native Haze
    }

    // -------------------------------------------------------------------------
    // 7. Zero-Flicker Video Open Policy (2.4.2 #2)
    // -------------------------------------------------------------------------

    @Test
    fun playerOpenPolicy_keepsSingleStableSurfaceAndHoldsCurtainUntilFirstFrameLatched() {
        // Audio uses no video surface
        assertNull(PlayerOpenPolicy.resolveSurfaceChannel(hasVideo = false, useDvGlShader = false))
        // Both provisional SDR and probed HDR10/HLG/HW-DV resolve identically to SURFACE_VIEW (0 recreations)
        assertEquals(
            PlayerOpenPolicy.SurfaceChannel.SURFACE_VIEW,
            PlayerOpenPolicy.resolveSurfaceChannel(hasVideo = true, useDvGlShader = false)
        )
        // Software DV Profile 5 shader resolves to DV_GL_SHADER
        assertEquals(
            PlayerOpenPolicy.SurfaceChannel.DV_GL_SHADER,
            PlayerOpenPolicy.resolveSurfaceChannel(hasVideo = true, useDvGlShader = true)
        )

        // Curtain hides uninitialized SurfaceView until firstFrameLatched == true
        assertTrue(PlayerOpenPolicy.shouldShowOpeningCurtain(hasVideo = true, firstFrameLatched = false))
        assertFalse(PlayerOpenPolicy.shouldShowOpeningCurtain(hasVideo = true, firstFrameLatched = true))
        // Audio never shows video black curtain
        assertFalse(PlayerOpenPolicy.shouldShowOpeningCurtain(hasVideo = false, firstFrameLatched = false))
    }
}
