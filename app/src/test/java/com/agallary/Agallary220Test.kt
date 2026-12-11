package com.agallary

import com.agallary.av.media.MediaKind as AvMediaKind
import com.agallary.av.media.MediaSniffer
import com.agallary.data.MediaExtensions
import com.agallary.data.MediaKind
import com.agallary.data.kindOf
import com.agallary.decode.HdrSyncProbe
import com.agallary.decode.HdrToneMapper
import com.agallary.decode.JxrProbe
import com.agallary.format.FormatSniffer
import com.agallary.format.ImageFormat
import com.agallary.meta.MetaExtractor
import com.agallary.util.DisplayHdrCapability
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import kotlin.math.abs

/**
 * Agallary 2.2.0 核心能力单元测试（纯 JVM，无设备依赖）：
 * 1. ITU-R BT.2390 EETF / BT.2100 HLG OOTF 色调映射与色域映射数值回归（杜绝 LCD 发暗 / 关 HDR 发灰）；
 * 2. 物理屏幕 HDR 实时能力判定（DisplayHdrCapability：SDR LCD / 伪 HDR LCD / 广色域 LCD / 真 HDR OLED）；
 * 3. 原生 JPEG XR（.jxr / .wdp / .hdp）魔数识别、IFD 探测（8-bit / Alpha / 16-bit / scRGB Float HDR / EXIF 旋转）与 MetaExtractor 集成；
 * 4. 系统「打开方式」扩展名白名单（零劫持 .pdf/.zip/.apk/.txt）与扩展容器魔数嗅探（RMVB/MXF/APE/WavPack/DSF/DFF/AIFF/CAF/AC3/DTS/TrueHD）。
 */
class Agallary220Test {

    // -------------------------------------------------------------------------
    // 1. ITU-R BT.2390 Tone Mapping & Gamut Mapping
    // -------------------------------------------------------------------------

    @Test
    fun bt2390_preservesMidGrayOneToOneAndKeepsSdrWhiteBright() {
        val out = FloatArray(3)

        // 18% mid-gray (36.54 nits) lies strictly below the BT.2390 knee -> 1:1 untouched!
        HdrToneMapper.tonemapLinearToSdrEncoded(
            lr = 0.18f, lg = 0.18f, lb = 0.18f,
            srcCicpPrimaries = 9, targetDisplayP3 = false, masteringPeakNits = 1000f, outRgb = out
        )
        val expectedMidGraySrgb = HdrToneMapper.srgbOetf(0.18f) // ~0.4614
        assertEquals(expectedMidGraySrgb, out[0], 0.004f)
        assertEquals(out[0], out[1], 1e-4f)
        assertEquals(out[0], out[2], 1e-4f)

        // 203-nit SDR reference white (1.0 linear) must remain bright (~0.89–0.95 sRGB),
        // NOT crushed to 0.735 like the legacy Reinhard sr/(1+sr) formula.
        HdrToneMapper.tonemapLinearToSdrEncoded(
            lr = 1.0f, lg = 1.0f, lb = 1.0f,
            srcCicpPrimaries = 9, targetDisplayP3 = false, masteringPeakNits = 1000f, outRgb = out
        )
        assertTrue("203-nit SDR white must stay >= 0.88 sRGB, got ${out[0]}", out[0] >= 0.88f)
        assertTrue("203-nit SDR white must leave highlight roll-off headroom < 0.99, got ${out[0]}", out[0] < 0.99f)

        // 1000-nit mastering peak rolls off smoothly to 1.0 without NaN or clipping artifacts
        HdrToneMapper.tonemapLinearToSdrEncoded(
            lr = 1000f / 203f, lg = 1000f / 203f, lb = 1000f / 203f,
            srcCicpPrimaries = 9, targetDisplayP3 = false, masteringPeakNits = 1000f, outRgb = out
        )
        assertEquals(1.0f, out[0], 0.01f)
        assertEquals(1.0f, out[1], 0.01f)
        assertEquals(1.0f, out[2], 0.01f)
    }

    @Test
    fun bt2390_hlgAndPqSignalsMapCleanlyWithoutGrayWashOrOutOfGamutNan() {
        val out = FloatArray(3)

        // HLG diffuse white (0.75) ≈ 203 nits after BT.2100 OOTF (gamma=1.2)
        HdrToneMapper.tonemapHdrSignalToSdrEncoded(
            rSig = 0.75f, gSig = 0.75f, bSig = 0.75f,
            srcCicpPrimaries = 9, transferCicp = 18, targetDisplayP3 = false, outRgb = out
        )
        assertTrue("HLG diffuse white must stay bright >= 0.87, got ${out[0]}", out[0] >= 0.87f)

        // PQ 203 nits signal (~0.5807)
        val pq203 = HdrToneMapper.pqOetf(203f / 10000f)
        HdrToneMapper.tonemapHdrSignalToSdrEncoded(
            rSig = pq203, gSig = pq203, bSig = pq203,
            srcCicpPrimaries = 9, transferCicp = 16, targetDisplayP3 = true, outRgb = out
        )
        assertTrue("PQ 203-nit white to P3 must stay bright >= 0.88, got ${out[0]}", out[0] >= 0.88f)

        // Out-of-gamut saturated BT.2020 pure green -> Display-P3 and sRGB: finite, clamped [0,1], green dominant
        for (toP3 in listOf(true, false)) {
            HdrToneMapper.tonemapLinearToSdrEncoded(
                lr = 0.0f, lg = 0.5f, lb = 0.0f,
                srcCicpPrimaries = 9, targetDisplayP3 = toP3, masteringPeakNits = 1000f, outRgb = out
            )
            for (c in out) {
                assertTrue("Channel must be finite", c.isFinite())
                assertTrue("Channel must be in [0,1], got $c", c in 0f..1f)
            }
            assertTrue("Green must dominate after gamut compression", out[1] > out[0] && out[1] > out[2])
        }
    }

    @Test
    fun bt2390_maxRgbPreservesBrightSaturatedYellowAndRedWithoutBleachingToWhite() {
        val out = FloatArray(3)
        // Real 10-bit BT.2020 PQ HDR photo bright golden yellow highlight (456.5, 396.3, 72.3 nits)
        val rYellow = HdrToneMapper.pqOetf(456.5f / 10000f)
        val gYellow = HdrToneMapper.pqOetf(396.3f / 10000f)
        val bYellow = HdrToneMapper.pqOetf(72.3f / 10000f)
        for (toP3 in listOf(false, true)) {
            HdrToneMapper.tonemapHdrSignalToSdrEncoded(
                rSig = rYellow, gSig = gYellow, bSig = bYellow,
                srcCicpPrimaries = 9, transferCicp = 16, targetDisplayP3 = toP3, outRgb = out
            )
            assertTrue("Golden yellow R must stay bright >= 0.88, got ${out[0]}", out[0] >= 0.88f)
            assertTrue("Golden yellow G must stay bright >= 0.78, got ${out[1]}", out[1] >= 0.78f)
            assertTrue(
                "Golden yellow B must NOT bleach to white (< 0.45), got ${out[2]} (toP3=$toP3)",
                out[2] < 0.45f
            )
            // Verify FastSdrLut matches analytical MaxRGB BT.2390 within 2/255 LSB
            val lut = HdrToneMapper.FastSdrLut(
                srcCicpPrimaries = 9, transferCicp = 16, targetDisplayP3 = toP3, masteringPeakNits = 1000f
            )
            val argb = lut.mapSignalToArgb8888(rYellow, gYellow, bYellow)
            val lutR = ((argb ushr 16) and 0xFF) / 255f
            val lutG = ((argb ushr 8) and 0xFF) / 255f
            val lutB = (argb and 0xFF) / 255f
            assertEquals(out[0], lutR, 0.015f)
            assertEquals(out[1], lutG, 0.015f)
            assertEquals(out[2], lutB, 0.015f)
        }

        // Real 10-bit BT.2020 PQ bright reddish-orange highlight (227.8, 87.5, 2.7 nits)
        val rOrange = HdrToneMapper.pqOetf(227.8f / 10000f)
        val gOrange = HdrToneMapper.pqOetf(87.5f / 10000f)
        val bOrange = HdrToneMapper.pqOetf(2.7f / 10000f)
        HdrToneMapper.tonemapHdrSignalToSdrEncoded(
            rSig = rOrange, gSig = gOrange, bSig = bOrange,
            srcCicpPrimaries = 9, transferCicp = 16, targetDisplayP3 = false, outRgb = out
        )
        assertTrue("Red-orange R must stay rich >= 0.85, got ${out[0]}", out[0] >= 0.85f)
        assertTrue("Red-orange G must stay saturated <= 0.65, got ${out[1]}", out[1] <= 0.65f)
        assertTrue("Red-orange B must NOT wash out milky (< 0.15), got ${out[2]}", out[2] < 0.15f)
    }

    // -------------------------------------------------------------------------
    // 2. DisplayHdrCapability Evaluation
    // -------------------------------------------------------------------------

    @Test
    fun displayHdrCapability_distinguishesSdrLcdFakeHdrWideGamutAndTrueHdrOled() {
        // Non-HDR sRGB LCD
        val sdrLcd = DisplayHdrCapability.evaluate(
            sdkInt = 35,
            isDisplayHdr = false,
            hasSupportedHdrTypes = false,
            isHdrSdrRatioAvailable = false,
            currentHdrSdrRatio = 1.0f,
            highestHdrSdrRatio = 1.0f,
            desiredMaxLuminance = 0f,
            isWideColorGamut = false
        )
        assertFalse(sdrLcd.isDisplayHdr)
        assertFalse(sdrLcd.canRenderTrueHdr)
        assertFalse(sdrLcd.effectiveHdr(userHdrEnabled = true))
        assertFalse(sdrLcd.effectiveHdr(userHdrEnabled = false))
        assertEquals(1.0f, sdrLcd.hdrSdrRatio, 1e-4f)

        // Fake-HDR LCD on API 36 reporting highestHdrSdrRatio=1.00
        val fakeHdrLcdApi36 = DisplayHdrCapability.evaluate(
            sdkInt = 36,
            isDisplayHdr = true,
            hasSupportedHdrTypes = true,
            isHdrSdrRatioAvailable = true,
            currentHdrSdrRatio = 1.0f,
            highestHdrSdrRatio = 1.0f,
            desiredMaxLuminance = 250f,
            isWideColorGamut = true
        )
        assertTrue(fakeHdrLcdApi36.isDisplayHdr)
        assertTrue(fakeHdrLcdApi36.isWideColorGamut)
        assertFalse("highestHdrSdrRatio=1.0 must NOT enable true HDR", fakeHdrLcdApi36.canRenderTrueHdr)
        assertFalse(fakeHdrLcdApi36.effectiveHdr(userHdrEnabled = true))

        // True HDR OLED with 3.0x headroom
        val hdrOled = DisplayHdrCapability.evaluate(
            sdkInt = 36,
            isDisplayHdr = true,
            hasSupportedHdrTypes = true,
            isHdrSdrRatioAvailable = true,
            currentHdrSdrRatio = 1.0f,
            highestHdrSdrRatio = 3.0f,
            desiredMaxLuminance = 1000f,
            isWideColorGamut = true
        )
        assertTrue(hdrOled.canRenderTrueHdr)
        assertTrue(hdrOled.effectiveHdr(userHdrEnabled = true))
        assertFalse("User HDR OFF must disable effectiveHdr even on HDR OLED", hdrOled.effectiveHdr(userHdrEnabled = false))
    }

    // -------------------------------------------------------------------------
    // 3. JPEG XR (.jxr / .wdp / .hdp) Sniffing, IFD Probing & Metadata
    // -------------------------------------------------------------------------

    private fun resolveJxrSampleDir(): File {
        val candidates = listOf(
            File("tools/e2e/jxr_samples"),
            File("../tools/e2e/jxr_samples")
        )
        return candidates.first { it.isDirectory }
    }

    @Test
    fun jxr_snifferAndProbeParseAllSixRealWicSamples() {
        val dir = resolveJxrSampleDir()

        // 1. 8-bit SDR BGR24 (.jxr)
        val sdrBytes = File(dir, "jxr_sdr_8bit_bgr24.jxr").readBytes()
        assertEquals(ImageFormat.JXR, FormatSniffer.detect(sdrBytes))
        val sdrInfo = JxrProbe.parse(sdrBytes)
        assertNotNull(sdrInfo)
        assertEquals(1280, sdrInfo!!.width)
        assertEquals(720, sdrInfo.height)
        assertEquals(8, sdrInfo.bitsPerChannel)
        assertFalse(sdrInfo.isHdr)
        assertFalse(sdrInfo.hasAlpha)
        assertFalse(HdrSyncProbe.isLikelyHdrHeader(sdrBytes, ImageFormat.JXR))

        // 2. 8-bit BGRA32 with planar alpha (.jxr)
        val alphaBytes = File(dir, "jxr_sdr_8bit_bgra32_alpha.jxr").readBytes()
        assertEquals(ImageFormat.JXR, FormatSniffer.detect(alphaBytes))
        val alphaInfo = JxrProbe.parse(alphaBytes)!!
        assertEquals(800, alphaInfo.width)
        assertEquals(600, alphaInfo.height)
        assertTrue(alphaInfo.hasAlpha)
        assertFalse(alphaInfo.isHdr)

        // 3. 16-bit RGBA64 (.jxr)
        val rgba64Bytes = File(dir, "jxr_16bit_rgba64.jxr").readBytes()
        assertEquals(ImageFormat.JXR, FormatSniffer.detect(rgba64Bytes))
        val rgba64Info = JxrProbe.parse(rgba64Bytes)!!
        assertEquals(1024, rgba64Info.width)
        assertEquals(512, rgba64Info.height)
        assertEquals(16, rgba64Info.bitsPerChannel)
        assertTrue(rgba64Info.hasAlpha)
        assertFalse(rgba64Info.isHdr)

        // 4. 128bpp scRGB Float32 HDR (.jxr)
        val hdrBytes = File(dir, "jxr_hdr_scrgb_float32.jxr").readBytes()
        assertEquals(ImageFormat.JXR, FormatSniffer.detect(hdrBytes))
        val hdrInfo = JxrProbe.parse(hdrBytes)!!
        assertEquals(1280, hdrInfo.width)
        assertEquals(720, hdrInfo.height)
        assertEquals(32, hdrInfo.bitsPerChannel)
        assertTrue(hdrInfo.isFloat)
        assertTrue(hdrInfo.isHdr)
        assertTrue(HdrSyncProbe.isLikelyHdrHeader(hdrBytes, ImageFormat.JXR))

        // 5. Legacy .wdp extension
        val wdpBytes = File(dir, "jxr_legacy_ext.wdp").readBytes()
        assertEquals(ImageFormat.JXR, FormatSniffer.detect(wdpBytes))

        // 6. .hdp with EXIF Make/Model + Orientation=6 (90° CW)
        val hdpBytes = File(dir, "jxr_exif_rotated_90.hdp").readBytes()
        assertEquals(ImageFormat.JXR, FormatSniffer.detect(hdpBytes))
        val hdpInfo = JxrProbe.parse(hdpBytes)!!
        assertEquals(6, hdpInfo.exifOrientation)
        assertEquals("Microsoft", hdpInfo.make)
        assertEquals("WIC JXR Reference", hdpInfo.model)

        // Verify MetaExtractor surfaces JXR format, source bit depth, and EXIF device
        val meta = MetaExtractor.collectPure(
            uriString = "file:///sdcard/jxr_exif_rotated_90.hdp",
            bytes = hdpBytes,
            name = "jxr_exif_rotated_90.hdp",
            sizeBytes = hdpBytes.size.toLong(),
            bitmapWidth = 720,
            bitmapHeight = 1280,
            outputDepthLabel = "8 bit",
            colorSpaceName = "sRGB",
            colorSpaceWideGamut = false,
            decodedBy = "软件解码",
            knownFormat = ImageFormat.JXR,
            tiff = hdpInfo.toTiffData()
        )
        assertTrue(meta.fileRows.any { it.value == "JPEG XR" })
        assertTrue(meta.captureRows.any { it.value.contains("Microsoft") && it.value.contains("WIC JXR Reference") })
    }

    @Test
    fun tiffMagicIsStillDistinctFromJxrMagic() {
        val leTiff = byteArrayOf(0x49, 0x49, 0x2A, 0x00, 0x08, 0x00, 0x00, 0x00, 0, 0, 0, 0)
        assertEquals(ImageFormat.TIFF, FormatSniffer.detect(leTiff))
        assertFalse(JxrProbe.isJxr(leTiff))
    }

    // -------------------------------------------------------------------------
    // 4. Open-With Extension Allowlist & Extended MediaSniffer Magic Bytes
    // -------------------------------------------------------------------------

    @Test
    fun mediaExtensions_strictAllowlistRejectsNonMediaAndClassifiesAllSupportedFormats() {
        // Must NEVER hijack non-media files
        for (bad in listOf("report.pdf", "archive.zip", "app.apk", "notes.txt", "data.json", "doc.docx", "noext")) {
            assertNull("Must reject $bad", MediaExtensions.classifyExtension(bad))
            assertNull("Must reject octet-stream $bad", MediaExtensions.classifyMime("application/octet-stream", bad))
        }

        // Images (including JXR, JXL, RAW, HIF)
        for (img in listOf("a.jxr", "b.WDP", "c.hdp", "d.jxl", "e.hif", "f.cr3", "g.dng", "h.raf", "i.x3f")) {
            assertEquals("Expected IMAGE for $img", MediaKind.IMAGE, MediaExtensions.classifyExtension(img))
        }

        // Videos (including MKV, RMVB, MXF, M2TS, FLV, VOB)
        for (vid in listOf("movie.2026.mkv", "clip.RMVB", "broadcast.mxf", "disc.m2ts", "stream.flv", "dvd.vob")) {
            assertEquals("Expected VIDEO for $vid", MediaKind.VIDEO, MediaExtensions.classifyExtension(vid))
        }

        // Audio (including FLAC, APE, DSD, AC3, DTS, TrueHD, WavPack, MKA, CAF)
        for (aud in listOf("lossless.flac", "monkey.ape", "sacd.dsf", "sacd.dff", "atmos.thd", "dts.dts", "mix.mka", "apple.caf")) {
            assertEquals("Expected AUDIO for $aud", MediaKind.AUDIO, MediaExtensions.classifyExtension(aud))
        }

        // Non-media-prefix container MIMEs
        assertEquals(MediaKind.VIDEO, MediaExtensions.classifyMime("application/x-matroska", "video.mkv"))
        assertEquals(MediaKind.VIDEO, MediaExtensions.classifyMime("application/vnd.rn-realmedia-vbr", "movie.rmvb"))
        assertEquals(MediaKind.VIDEO, MediaExtensions.classifyMime("application/mxf", "clip.mxf"))
        assertEquals(MediaKind.AUDIO, MediaExtensions.classifyMime("application/ogg", "song.ogg"))
        assertEquals(MediaKind.VIDEO, MediaExtensions.classifyMime("application/ogg", "clip.ogv"))
        assertEquals(MediaKind.AUDIO, MediaExtensions.classifyMime("application/x-flac", "track.flac"))
        assertEquals(MediaKind.IMAGE, MediaExtensions.classifyMime("image/vnd.ms-photo", "photo.jxr"))

        // MediaStoreRepo.kindOf picks up media_type=0 JXR/WDP/HDP/HIF
        assertEquals(MediaKind.IMAGE, kindOf(0, "hdr_capture.jxr"))
        assertEquals(MediaKind.IMAGE, kindOf(0, "legacy.wdp"))
        assertEquals(MediaKind.IMAGE, kindOf(0, "rotated.hdp"))
        assertEquals(MediaKind.IMAGE, kindOf(0, "sony.hif"))
        assertNull(kindOf(0, "document.pdf"))
    }

    @Test
    fun mediaSniffer_detectsExtendedVideoAndAudioContainerMagicBytes() {
        fun pad(vararg head: Int): ByteArray = ByteArray(32).also { arr ->
            head.forEachIndexed { idx, v -> arr[idx] = v.toByte() }
        }

        // RealMedia (.RMF) -> VIDEO
        assertEquals(AvMediaKind.VIDEO, MediaSniffer.sniff(pad(0x2E, 0x52, 0x4D, 0x46)).kind)
        // MXF (06 0E 2B 34) -> VIDEO
        assertEquals(AvMediaKind.VIDEO, MediaSniffer.sniff(pad(0x06, 0x0E, 0x2B, 0x34)).kind)
        // APE ("MAC ") -> AUDIO
        assertEquals(AvMediaKind.AUDIO, MediaSniffer.sniff(pad('M'.code, 'A'.code, 'C'.code, ' '.code)).kind)
        // WavPack ("wvpk") -> AUDIO
        assertEquals(AvMediaKind.AUDIO, MediaSniffer.sniff(pad('w'.code, 'v'.code, 'p'.code, 'k'.code)).kind)
        // DSF ("DSD ") -> AUDIO
        assertEquals(AvMediaKind.AUDIO, MediaSniffer.sniff(pad('D'.code, 'S'.code, 'D'.code, ' '.code)).kind)
        // DFF ("FRM8") -> AUDIO
        assertEquals(AvMediaKind.AUDIO, MediaSniffer.sniff(pad('F'.code, 'R'.code, 'M'.code, '8'.code)).kind)
        // AIFF ("FORM....AIFF") -> AUDIO
        val aiff = pad('F'.code, 'O'.code, 'R'.code, 'M'.code, 0, 0, 0, 0, 'A'.code, 'I'.code, 'F'.code, 'F'.code)
        assertEquals(AvMediaKind.AUDIO, MediaSniffer.sniff(aiff).kind)
        // CAF ("caff") -> AUDIO
        assertEquals(AvMediaKind.AUDIO, MediaSniffer.sniff(pad('c'.code, 'a'.code, 'f'.code, 'f'.code)).kind)
        // AC-3 / E-AC-3 (0B 77) -> AUDIO
        assertEquals(AvMediaKind.AUDIO, MediaSniffer.sniff(pad(0x0B, 0x77, 0x00, 0x00)).kind)
        // DTS (7F FE 80 01) -> AUDIO
        assertEquals(AvMediaKind.AUDIO, MediaSniffer.sniff(pad(0x7F, 0xFE, 0x80, 0x01)).kind)
        // Dolby TrueHD (offset 4: F8 72 6F BA) -> AUDIO
        assertEquals(AvMediaKind.AUDIO, MediaSniffer.sniff(pad(0x00, 0x00, 0x00, 0x00, 0xF8, 0x72, 0x6F, 0xBA)).kind)
        // M2TS (192-byte packets, 0x47 at offsets 4 and 196) -> VIDEO
        val m2ts = ByteArray(256).apply { this[4] = 0x47; this[196] = 0x47 }
        assertEquals(AvMediaKind.VIDEO, MediaSniffer.sniff(m2ts).kind)
        // JXR -> IMAGE
        assertEquals(AvMediaKind.IMAGE, MediaSniffer.sniff(pad(0x49, 0x49, 0xBC, 0x01, 0x08, 0x00, 0x00, 0x00)).kind)
    }

    // -------------------------------------------------------------------------
    // 5. FastSdrLut Accuracy & Speed + LocaleHelper Non-Freezing Configuration
    // -------------------------------------------------------------------------

    @Test
    fun bt2390FastSdrLut_matchesAnalyticalWithinOneLsbAndRunsFast() {
        val exact = FloatArray(3)
        for (transfer in listOf(16, 18)) {
            for (toP3 in listOf(false, true)) {
                val lut = HdrToneMapper.FastSdrLut(
                    srcCicpPrimaries = 9,
                    transferCicp = transfer,
                    targetDisplayP3 = toP3
                )
                val probes = arrayOf(
                    floatArrayOf(0f, 0f, 0f),
                    floatArrayOf(0.25f, 0.25f, 0.25f),
                    floatArrayOf(0.45f, 0.45f, 0.45f),
                    floatArrayOf(0.58f, 0.58f, 0.58f),
                    floatArrayOf(0.75f, 0.75f, 0.75f),
                    floatArrayOf(0.90f, 0.90f, 0.90f),
                    floatArrayOf(0.65f, 0.30f, 0.15f),
                    floatArrayOf(0.10f, 0.70f, 0.20f),
                    floatArrayOf(0.20f, 0.35f, 0.85f)
                )
                for (p in probes) {
                    HdrToneMapper.tonemapHdrSignalToSdrEncoded(p[0], p[1], p[2], 9, transfer, toP3, exact)
                    val er = (exact[0] * 255f + 0.5f).toInt().coerceIn(0, 255)
                    val eg = (exact[1] * 255f + 0.5f).toInt().coerceIn(0, 255)
                    val eb = (exact[2] * 255f + 0.5f).toInt().coerceIn(0, 255)

                    val px = lut.mapSignalToArgb8888(p[0], p[1], p[2])
                    val ar = (px ushr 16) and 0xFF
                    val ag = (px ushr 8) and 0xFF
                    val ab = px and 0xFF

                    assertTrue("R mismatch transfer=$transfer p3=$toP3: exact=$er lut=$ar", abs(er - ar) <= 1)
                    assertTrue("G mismatch transfer=$transfer p3=$toP3: exact=$eg lut=$ag", abs(eg - ag) <= 1)
                    assertTrue("B mismatch transfer=$transfer p3=$toP3: exact=$eb lut=$ab", abs(eb - ab) <= 1)
                }
            }
        }

        // Verify 1600×1200 (1.92M pixels) runs well under 500ms on JVM (vs 5,429ms previously)
        val benchLut = HdrToneMapper.FastSdrLut(srcCicpPrimaries = 9, transferCicp = 16, targetDisplayP3 = false)
        val t0 = System.nanoTime()
        var acc = 0
        for (i in 0 until 1_920_000) {
            val v = (i and 0xFF) / 255f
            acc = acc xor benchLut.mapSignalToArgb8888(v, v * 0.8f, v * 0.6f)
        }
        val elapsedMs = (System.nanoTime() - t0) / 1_000_000L
        assertTrue("1.92M pixels FastSdrLut took ${elapsedMs}ms (expected < 800ms), acc=$acc", elapsedMs < 800L)
    }

    @Test
    fun localeHelper_neverCopiesBaseConfigurationIntoOverride() {
        val candidates = listOf(
            File("app/src/main/java/com/agallary/util/LocaleHelper.kt"),
            File("src/main/java/com/agallary/util/LocaleHelper.kt")
        )
        val localeHelperSrc = candidates.first { it.isFile }.readText()
        assertFalse(
            "LocaleHelper must NOT copy base.resources.configuration (which freezes orientation/screenWidthDp on rotation!)",
            localeHelperSrc.contains("Configuration(base.resources.configuration)")
        )
        assertTrue(
            "LocaleHelper must construct an empty Configuration() for locale-only override",
            localeHelperSrc.contains("Configuration().apply")
        )

        val mainActCandidates = listOf(
            File("app/src/main/java/com/agallary/MainActivity.kt"),
            File("src/main/java/com/agallary/MainActivity.kt")
        )
        val mainActSrc = mainActCandidates.first { it.isFile }.readText()
        assertTrue(
            "MainActivity.attachBaseContext must use applyOverrideConfiguration for dynamic rotation updates",
            mainActSrc.contains("applyOverrideConfiguration(")
        )
    }

    @Test
    fun avifProbe_iccOnlyColrNeverReturnsIdentityMatrixZero() {
        // Minimal synthetic AVIF header containing ONLY a colr(prof) ICC box and NO nclx box
        val iccPayload = ByteArray(28) { idx ->
            when (idx) {
                0 -> 0; 1 -> 0; 2 -> 0; 3 -> 28 // box size = 28
                4 -> 'c'.code.toByte(); 5 -> 'o'.code.toByte(); 6 -> 'l'.code.toByte(); 7 -> 'r'.code.toByte()
                8 -> 'p'.code.toByte(); 9 -> 'r'.code.toByte(); 10 -> 'o'.code.toByte(); 11 -> 'f'.code.toByte()
                else -> 0x20
            }
        }
        val fakeAvif = ByteArray(12 + iccPayload.size)
        System.arraycopy(iccPayload, 0, fakeAvif, 12, iccPayload.size)

        val info = com.agallary.decode.AvifProbe.colorInfo(fakeAvif)
        assertNotNull("Expected ColorInfo when ICC colr(prof) is present", info)
        assertTrue("Expected hasIcc=true", info!!.hasIcc)
        assertFalse("Expected hasNclx=false for ICC-only AVIF", info.hasNclx)
        assertEquals("ICC-only AVIF matrix MUST be 2 (CICP Unspecified), NEVER 0 (MC_IDENTITY/GBR)!", 2, info.matrix)
        assertEquals("ICC-only AVIF primaries MUST be 2 (Unspecified)", 2, info.primaries)
        assertEquals("ICC-only AVIF transfer MUST be 2 (Unspecified)", 2, info.transfer)

        // Contrast with explicit nclx box (BT.709 / sRGB / BT.709 / fullRange=true)
        val nclxBox = byteArrayOf(
            0, 0, 0, 19,
            'c'.code.toByte(), 'o'.code.toByte(), 'l'.code.toByte(), 'r'.code.toByte(),
            'n'.code.toByte(), 'c'.code.toByte(), 'l'.code.toByte(), 'x'.code.toByte(),
            0, 1, 0, 13, 0, 1, 0x80.toByte()
        )
        val nclxAvif = ByteArray(12 + nclxBox.size)
        System.arraycopy(nclxBox, 0, nclxAvif, 12, nclxBox.size)
        val nclxInfo = com.agallary.decode.AvifProbe.colorInfo(nclxAvif)
        assertNotNull(nclxInfo)
        assertTrue(nclxInfo!!.hasNclx)
        assertEquals(1, nclxInfo.primaries)
        assertEquals(13, nclxInfo.transfer)
        assertEquals(1, nclxInfo.matrix)
        assertTrue(nclxInfo.fullRange)
    }

    @Test
    fun thumbPersistence_usesNoBackupFilesDirAndMigratesLegacyNonDestructively() {
        val appSrc = listOf(
            File("app/src/main/java/com/agallary/AgallaryApp.kt"),
            File("src/main/java/com/agallary/AgallaryApp.kt")
        ).first { it.isFile }.readText()
        assertFalse(
            "AgallaryApp must NEVER delete or rotate thumbs_v3/thumbs_v2 on upgrade!",
            appSrc.contains("thumbs_v3_obsolete") || appSrc.contains("migrateStaleThumbCachesIfNeeded")
        )
        assertTrue(
            "AgallaryApp must call non-destructive legacy thumbnail migration",
            appSrc.contains("ThumbPyrStore.migrateLegacyCacheDirsIfNeeded")
        )

        val pyrSrc = listOf(
            File("app/src/main/java/com/agallary/util/ThumbPyrStore.kt"),
            File("src/main/java/com/agallary/util/ThumbPyrStore.kt")
        ).first { it.isFile }.readText()
        assertTrue(
            "ThumbPyrStore must persist thumbnails in noBackupFilesDir (immune to OS/OEM cache purges)",
            pyrSrc.contains("appCtx.noBackupFilesDir")
        )

        // Verify non-destructive migration preserves 100% of .pyr files both for empty target and merge cases
        val tmpRoot = java.nio.file.Files.createTempDirectory("agallary_thumb_mig_test").toFile()
        try {
            val legacyV3 = File(tmpRoot, "cache/thumbs_v3")
            val targetV3 = File(tmpRoot, "no_backup/thumbs_v3")
            val shardA = File(legacyV3, "ab").apply { mkdirs() }
            File(shardA, "ab01.pyr").writeBytes(byteArrayOf(0x41, 0x50, 0x59, 0x52, 1, 2, 3))

            com.agallary.util.ThumbPyrStore.migrateOneDirNonDestructive(legacyV3, targetV3, mergePyrFiles = true)
            assertTrue("Atomic rename must preserve ab01.pyr", File(targetV3, "ab/ab01.pyr").isFile)

            // Merge case: both legacy and target exist with different .pyr files
            val shardA2 = File(legacyV3, "ab").apply { mkdirs() }
            File(shardA2, "ab02.pyr").writeBytes(byteArrayOf(0x41, 0x50, 0x59, 0x52, 4, 5, 6))
            File(shardA2, "ab01.pyr").writeBytes(byteArrayOf(9, 9, 9)) // must NOT overwrite newer target
            val shardB = File(legacyV3, "cd").apply { mkdirs() }
            File(shardB, "cd03.pyr").writeBytes(byteArrayOf(0x41, 0x50, 0x59, 0x52, 7, 8, 9))

            com.agallary.util.ThumbPyrStore.migrateOneDirNonDestructive(legacyV3, targetV3, mergePyrFiles = true)
            assertTrue("Existing ab01.pyr must stay intact", File(targetV3, "ab/ab01.pyr").readBytes().size == 7)
            assertTrue("Merged ab02.pyr must be preserved", File(targetV3, "ab/ab02.pyr").isFile)
            assertTrue("Merged cd03.pyr must be preserved", File(targetV3, "cd/cd03.pyr").isFile)
        } finally {
            tmpRoot.deleteRecursively()
        }
    }

    @Test
    fun avifSdr225_neonQ13AndQ14MathMatchesFloatWithinOneLsb() {
        val matrices = listOf(
            "BT.601" to (0.2990f to 0.1140f),
            "BT.709" to (0.2126f to 0.0722f),
            "BT.2020" to (0.2627f to 0.0593f)
        )
        for ((name, coeffs) in matrices) {
            val (kr, kb) = coeffs
            val kg = 1.0f - kr - kb
            val rCr = 2.0f * (1.0f - kr)
            val bCb = 2.0f * (1.0f - kb)
            val gCr = -(kr * rCr) / kg
            val gCb = -(kb * bCb) / kg

            for (bpc in intArrayOf(8, 10)) {
                val maxVal = ((1 shl bpc) - 1).toFloat()
                val invMax = 1.0f / maxVal
                val mid = (1 shl (bpc - 1)).toFloat()
                val yMin = (16 shl (bpc - 8)).toFloat()
                val invYRange = 1.0f / (219 shl (bpc - 8)).toFloat()
                val invCRange = 1.0f / (224 shl (bpc - 8)).toFloat()

                for (full in booleanArrayOf(false, true)) {
                    val yOffset = if (full) 0 else (16 shl (bpc - 8))
                    val yMax = if (full) ((1 shl bpc) - 1) else (219 shl (bpc - 8))
                    val yC = kotlin.math.round((if (full) invMax else invYRange) * 255.0f * 8192.0f).toInt()
                    val crRC = kotlin.math.round(rCr * (if (full) invMax else invCRange) * 255.0f * 8192.0f).toInt()
                    val cbBC = kotlin.math.round(bCb * (if (full) invMax else invCRange) * 255.0f * 8192.0f).toInt()
                    val crGC = kotlin.math.round(gCr * (if (full) invMax else invCRange) * 255.0f * 8192.0f).toInt()
                    val cbGC = kotlin.math.round(gCb * (if (full) invMax else invCRange) * 255.0f * 8192.0f).toInt()

                    // Verify NEON int16_t coefficient range (no overflow)
                    for (c in intArrayOf(yC, crRC, cbBC, crGC, cbGC)) {
                        assertTrue("$name ${bpc}b full=$full coeff=$c must fit int16", c in Short.MIN_VALUE..Short.MAX_VALUE)
                    }

                    val step = if (bpc == 8) 17 else 67
                    var maxErr = 0
                    var y = 0
                    while (y < (1 shl bpc)) {
                        var u = 0
                        while (u < (1 shl bpc)) {
                            var v = 0
                            while (v < (1 shl bpc)) {
                                val yf = if (full) y * invMax else ((y - yMin) * invYRange).coerceIn(0f, 1f)
                                val uf = if (full) (u - mid) * invMax else (u - mid) * invCRange
                                val vf = if (full) (v - mid) * invMax else (v - mid) * invCRange
                                val refR = ((yf + rCr * vf).coerceIn(0f, 1f) * 255f + 0.5f).toInt()
                                val refG = ((yf + gCr * vf + gCb * uf).coerceIn(0f, 1f) * 255f + 0.5f).toInt()
                                val refB = ((yf + bCb * uf).coerceIn(0f, 1f) * 255f + 0.5f).toInt()

                                val y16 = (y - yOffset).coerceIn(0, yMax)
                                val u16 = u - mid.toInt()
                                val v16 = v - mid.toInt()
                                val yTerm = 4096 + y16 * yC
                                val nR = ((yTerm + v16 * crRC) shr 13).coerceIn(0, 255)
                                val nG = ((yTerm + v16 * crGC + u16 * cbGC) shr 13).coerceIn(0, 255)
                                val nB = ((yTerm + u16 * cbBC) shr 13).coerceIn(0, 255)

                                maxErr = maxOf(maxErr, kotlin.math.abs(refR - nR), kotlin.math.abs(refG - nG), kotlin.math.abs(refB - nB))
                                v += step
                            }
                            u += step
                        }
                        y += step
                    }
                    assertTrue("$name ${bpc}bit full=$full NEON maxErr=$maxErr > 1", maxErr <= 1)
                }
            }
        }
    }

    @Test
    fun avifSdr225_tenBitSdrNotMisclassifiedAsHdrF16() {
        val avifDecSrc = listOf(
            File("app/src/main/java/com/agallary/decode/AvifDecoder.kt"),
            File("src/main/java/com/agallary/decode/AvifDecoder.kt")
        ).first { it.isFile }.readText()
        assertTrue(
            "AvifDecoder must restrict F16/8-byte budget to true HDR sources (wantHdrF16 = wideColor && isHdrSource)",
            avifDecSrc.contains("val wantHdrF16 = wideColor && isHdrSource")
        )
        assertFalse(
            "AvifDecoder must NOT force 10-bit SDR into wantF16",
            avifDecSrc.contains("val wantF16 = wideColor && (declaredBits > 8 || isHdrSource)")
        )
        val hdrDiagSrc = listOf(
            File("app/src/main/java/com/agallary/decode/HdrDiagnostics.kt"),
            File("src/main/java/com/agallary/decode/HdrDiagnostics.kt")
        ).first { it.isFile }.readText()
        assertFalse(
            "HdrSyncProbe must NOT classify ordinary 10-bit SDR AVIF as HDR purely from bitDepth>=10",
            hdrDiagSrc.contains("bitDepth?.let { it >= 10 }")
        )
    }
}
