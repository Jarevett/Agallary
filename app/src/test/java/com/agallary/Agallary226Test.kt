package com.agallary

import com.agallary.av.ui.evaluateIsHdrBitmap
import com.agallary.decode.HdrSyncProbe
import com.agallary.decode.RawStreamDecoder
import com.agallary.format.FormatSniffer
import com.agallary.format.ImageFormat
import com.agallary.util.DisplayHdrCapability
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Agallary 2.2.6 回归单元测试（纯 JVM，无设备依赖）：
 * 1. 高像素 DNG SubIFD 真实传感器尺寸探测（`NewSubfileType == 0` + `DefaultCropSize 0xC620` + Orientation）与 LibRaw 升格判定；
 * 2. `DisplayHdrCapability` API 29–33 / 34–35 / 36+ 打破 `idle hdrSdrRatio == 1.0f` 鸡生蛋死锁 + 假 HDR LCD 保护；
 * 3. PNG `cICP`（PQ=16 / HLG=18）HDR 探测；
 * 4. 2.2.5 防回退：10-bit SDR AVIF（`RGBA_1010102` + 非 HDR 色域）绝不误报 HDR。
 */
class Agallary226Test {

    // -------------------------------------------------------------------------
    // 1. DNG SubIFD Sensor Dimension Probing & High-Res Upgrade Trigger
    // -------------------------------------------------------------------------

    private fun buildSyntheticMultiSubIfdDng(
        previewW: Int,
        previewH: Int,
        sensorW: Int,
        sensorH: Int,
        cropW: Int? = null,
        cropH: Int? = null,
        orientation: Int = 1
    ): ByteArray {
        // Layout (little-endian TIFF):
        //   0..7:     Header ("II", 42, ifd0Offset = 8)
        //   8..:      IFD0 (NewSubfileType=1, Width=previewW, Height=previewH, Orientation, SubIFDs -> subIfdOff, DNGVersion)
        //   subIfdOff: SubIFD (NewSubfileType=0, Width=sensorW, Height=sensorH, optional DefaultCropSize)
        val ifd0Count = 6
        val ifd0Offset = 8
        val ifd0Size = 2 + ifd0Count * 12 + 4
        val subIfdOffset = ifd0Offset + ifd0Size
        val subIfdCount = if (cropW != null && cropH != null) 4 else 3
        val subIfdSize = 2 + subIfdCount * 12 + 4
        val cropDataOffset = subIfdOffset + subIfdSize
        val totalSize = cropDataOffset + 16

        val bb = ByteBuffer.allocate(totalSize).order(ByteOrder.LITTLE_ENDIAN)
        // TIFF LE header
        bb.put(0x49.toByte()); bb.put(0x49.toByte())
        bb.putShort(42)
        bb.putInt(ifd0Offset)

        fun putEntry(tag: Int, type: Int, count: Int, valueOrOffset: Int) {
            bb.putShort(tag.toShort())
            bb.putShort(type.toShort())
            bb.putInt(count)
            bb.putInt(valueOrOffset)
        }

        // IFD0: reduced-resolution preview (NewSubfileType = 1)
        bb.position(ifd0Offset)
        bb.putShort(ifd0Count.toShort())
        putEntry(0x00FE, 4, 1, 1) // NewSubfileType = 1 (preview)
        putEntry(0x0100, 4, 1, previewW)
        putEntry(0x0101, 4, 1, previewH)
        putEntry(0x0112, 3, 1, orientation)
        putEntry(0x014A, 4, 1, subIfdOffset) // SubIFDs
        putEntry(0xC612, 1, 4, 0x00000401) // DNGVersion 1.4.0.0
        bb.putInt(0) // nextIFD = 0

        // SubIFD: full-resolution sensor image (NewSubfileType = 0)
        bb.position(subIfdOffset)
        bb.putShort(subIfdCount.toShort())
        putEntry(0x00FE, 4, 1, 0) // NewSubfileType = 0 (full-res main image)
        putEntry(0x0100, 4, 1, sensorW)
        putEntry(0x0101, 4, 1, sensorH)
        if (cropW != null && cropH != null) {
            // DefaultCropSize (0xC620): LONG[2] stored at cropDataOffset
            putEntry(0xC620, 4, 2, cropDataOffset)
        }
        bb.putInt(0) // nextIFD = 0

        if (cropW != null && cropH != null) {
            bb.position(cropDataOffset)
            bb.putInt(cropW)
            bb.putInt(cropH)
        }
        return bb.array()
    }

    @Test
    fun dngSubIfdProbe_readsTrueSensorDimsPreferringDefaultCropSizeAndOrientation() {
        val tmp = File.createTempFile("test_50mp_", ".dng")
        try {
            val bytes = buildSyntheticMultiSubIfdDng(
                previewW = 1600,
                previewH = 1200,
                sensorW = 8192,
                sensorH = 6144,
                cropW = 8000,
                cropH = 6000,
                orientation = 6 // 90° CW -> display dimensions swapped to 6000x8000
            )
            tmp.writeBytes(bytes)
            assertEquals(RawStreamDecoder.RawKind.DNG, RawStreamDecoder.classifyFile(tmp))

            val dims = RawStreamDecoder.probeSensorDimensions(tmp)
            assertNotNull("Must detect SubIFD sensor dimensions", dims)
            assertEquals(6000, dims!!.first)
            assertEquals(8000, dims.second)
        } finally {
            tmp.delete()
        }
    }

    @Test
    fun dngSubIfdProbe_withoutDefaultCropSizeUsesFullSubIfdWidthAndHeight() {
        val tmp = File.createTempFile("test_48mp_", ".dng")
        try {
            val bytes = buildSyntheticMultiSubIfdDng(
                previewW = 1440,
                previewH = 1080,
                sensorW = 8064,
                sensorH = 6048,
                orientation = 1
            )
            tmp.writeBytes(bytes)

            val dims = RawStreamDecoder.probeSensorDimensions(tmp)
            assertNotNull(dims)
            assertEquals(8064, dims!!.first)
            assertEquals(6048, dims.second)
        } finally {
            tmp.delete()
        }
    }

    @Test
    fun rawStreamDecoder_upgradePolicyAndTargetSideAllowTrueHighResWithout3200Cap() {
        // First-frame raised to 2560px; fullResolution=true returns 0 (unbounded up to BitmapBudget.fullBytes())
        assertEquals(2560, RawStreamDecoder.INITIAL_PREVIEW_MAX_SIDE)
        assertEquals(2560, RawStreamDecoder.resolveTargetMaxSide(maxSidePx = 3200, fullResolution = false))
        assertEquals(0, RawStreamDecoder.resolveTargetMaxSide(maxSidePx = 3200, fullResolution = true))

        // IFD0 low-res preview (1600x1200) vs 50MP sensor (8000x6000) -> MUST upgrade via LibRaw
        assertTrue(RawStreamDecoder.shouldUpgradeToLibRaw(1600, 1200, 8000, 6000))
        // Small ARW embedded preview (1616x1080) vs 24MP sensor (6000x4000) -> MUST upgrade via LibRaw
        assertTrue(RawStreamDecoder.shouldUpgradeToLibRaw(1616, 1080, 6000, 4000))
        // Already near full resolution (>= 75% of sensor long edge) -> no redundant LibRaw re-decode
        assertFalse(RawStreamDecoder.shouldUpgradeToLibRaw(6400, 4800, 8000, 6000))
        assertFalse(RawStreamDecoder.shouldUpgradeToLibRaw(8000, 6000, 8000, 6000))
    }

    // -------------------------------------------------------------------------
    // 2. DisplayHdrCapability — Break Android 14–17 Idle hdrSdrRatio==1.0f Deadlock
    // -------------------------------------------------------------------------

    @Test
    fun displayHdrCapability_api34And35RealOledDoesNotDeadlockWhenIdleRatioIsOne() {
        for (sdk in listOf(34, 35)) {
            val oledIdle = DisplayHdrCapability.evaluate(
                sdkInt = sdk,
                isDisplayHdr = true,
                hasSupportedHdrTypes = true,
                isHdrSdrRatioAvailable = true,
                currentHdrSdrRatio = 1.0f, // Idle SurfaceFlinger ALWAYS reports 1.0f before HDR layer activates!
                highestHdrSdrRatio = 1.0f,
                desiredMaxLuminance = 1000f,
                isWideColorGamut = true
            )
            assertTrue("API $sdk real HDR OLED must NOT deadlock at idle ratio=1.0", oledIdle.canRenderTrueHdr)
            assertTrue("API $sdk real HDR OLED with HDR toggle ON must enable effectiveHdr", oledIdle.effectiveHdr(true))
            assertFalse("User HDR toggle OFF must still disable effectiveHdr", oledIdle.effectiveHdr(false))
        }
    }

    @Test
    fun displayHdrCapability_api34And35BlocksFakeLowNitLcdAndSdrLcd() {
        // Fake-HDR LCD: no hdrSdrRatio support AND panel peak <= 280 nits
        val fakeLcd = DisplayHdrCapability.evaluate(
            sdkInt = 35,
            isDisplayHdr = true,
            hasSupportedHdrTypes = true,
            isHdrSdrRatioAvailable = false,
            currentHdrSdrRatio = 1.0f,
            highestHdrSdrRatio = 1.0f,
            desiredMaxLuminance = 250f,
            isWideColorGamut = false
        )
        assertFalse("Fake <=280 nit LCD must be blocked from HDR window mode", fakeLcd.canRenderTrueHdr)
        assertFalse(fakeLcd.effectiveHdr(true))

        // Standard non-HDR LCD across API 29, 34, 35, 36
        for (sdk in listOf(29, 34, 35, 36)) {
            val sdrLcd = DisplayHdrCapability.evaluate(
                sdkInt = sdk,
                isDisplayHdr = false,
                hasSupportedHdrTypes = false,
                isHdrSdrRatioAvailable = false,
                currentHdrSdrRatio = 1.0f,
                highestHdrSdrRatio = 1.0f,
                desiredMaxLuminance = 0f,
                isWideColorGamut = true
            )
            assertFalse("Non-HDR LCD on API $sdk must never enable HDR", sdrLcd.canRenderTrueHdr)
        }
    }

    @Test
    fun displayHdrCapability_api36UsesHighestHdrSdrRatioNotIdleCurrentRatio() {
        // Real HDR OLED at idle on Android 16 (API 36): current=1.0f, highest=5.0f -> true HDR!
        val api36OledIdle = DisplayHdrCapability.evaluate(
            sdkInt = 36,
            isDisplayHdr = true,
            hasSupportedHdrTypes = true,
            isHdrSdrRatioAvailable = true,
            currentHdrSdrRatio = 1.0f,
            highestHdrSdrRatio = 5.0f,
            desiredMaxLuminance = 1600f,
            isWideColorGamut = true
        )
        assertTrue(api36OledIdle.canRenderTrueHdr)
        assertTrue(api36OledIdle.effectiveHdr(true))
        assertEquals(1.0f, api36OledIdle.hdrSdrRatio, 1e-4f)
        assertEquals(5.0f, api36OledIdle.maxHdrSdrRatio, 1e-4f)

        // Fake-HDR LCD on Android 16 (API 36): highest=1.0f -> blocked!
        val api36FakeLcd = DisplayHdrCapability.evaluate(
            sdkInt = 36,
            isDisplayHdr = true,
            hasSupportedHdrTypes = true,
            isHdrSdrRatioAvailable = true,
            currentHdrSdrRatio = 1.0f,
            highestHdrSdrRatio = 1.0f,
            desiredMaxLuminance = 300f,
            isWideColorGamut = true
        )
        assertFalse(api36FakeLcd.canRenderTrueHdr)
    }

    // -------------------------------------------------------------------------
    // 3. PNG cICP (PQ=16 / HLG=18) HDR Detection
    // -------------------------------------------------------------------------

    private fun buildSyntheticPngWithCicp(transferCharacteristics: Int?): ByteArray {
        val out = ByteArrayOutputStream()
        // PNG signature
        out.write(byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A))

        fun writeChunk(type: String, data: ByteArray) {
            val lenBuf = ByteBuffer.allocate(4).order(ByteOrder.BIG_ENDIAN).putInt(data.size).array()
            out.write(lenBuf)
            out.write(type.toByteArray(Charsets.US_ASCII))
            out.write(data)
            out.write(byteArrayOf(0, 0, 0, 0)) // dummy CRC
        }

        // IHDR (13 bytes)
        writeChunk("IHDR", ByteArray(13).apply { this[3] = 1; this[7] = 1; this[8] = 16; this[9] = 2 })
        if (transferCharacteristics != null) {
            // cICP: primaries=9 (BT.2020), transfer, matrix=0 (RGB), fullRange=1
            writeChunk("cICP", byteArrayOf(9, transferCharacteristics.toByte(), 0, 1))
        }
        writeChunk("IDAT", byteArrayOf(0x78, 0x9C.toByte(), 0x03, 0x00, 0x00, 0x00, 0x00, 0x01))
        writeChunk("IEND", ByteArray(0))
        return out.toByteArray()
    }

    @Test
    fun pngCicpProbe_detectsPqAndHlgWhileRejectingSdrPng() {
        val pqPng = buildSyntheticPngWithCicp(transferCharacteristics = 16)
        assertEquals(ImageFormat.PNG, FormatSniffer.detect(pqPng))
        assertTrue("PNG cICP PQ (16) must be detected as HDR", HdrSyncProbe.isLikelyHdrHeader(pqPng, ImageFormat.PNG))

        val hlgPng = buildSyntheticPngWithCicp(transferCharacteristics = 18)
        assertTrue("PNG cICP HLG (18) must be detected as HDR", HdrSyncProbe.isLikelyHdrHeader(hlgPng, ImageFormat.PNG))

        val srgbPng = buildSyntheticPngWithCicp(transferCharacteristics = 13)
        assertFalse("PNG cICP sRGB (13) must NOT be detected as HDR", HdrSyncProbe.isLikelyHdrHeader(srgbPng, ImageFormat.PNG))

        val plainPng = buildSyntheticPngWithCicp(transferCharacteristics = null)
        assertFalse("Plain PNG without cICP must NOT be detected as HDR", HdrSyncProbe.isLikelyHdrHeader(plainPng, ImageFormat.PNG))
    }

    // -------------------------------------------------------------------------
    // 4. 2.2.5 Anti-Regression: 10-bit SDR AVIF RGBA_1010102 Must Not False-Positive HDR
    // -------------------------------------------------------------------------

    @Test
    fun hdrBitmapEvaluation_neverFalsePositives10BitSdrAvifRgba1010102() {
        // 10-bit SDR AVIF decoded to RGBA_1010102 in sRGB/P3 with likelyHdr=false -> MUST be false!
        assertFalse(
            evaluateIsHdrBitmap(
                hasGainmap = false,
                isRgbaF16 = false,
                isRgba1010102 = true,
                isWideHdrColorSpace = false,
                likelyHdr = false
            )
        )
        // 10-bit HDR PQ/HLG AVIF decoded to RGBA_1010102 with wide HDR colorSpace -> true!
        assertTrue(
            evaluateIsHdrBitmap(
                hasGainmap = false,
                isRgbaF16 = false,
                isRgba1010102 = true,
                isWideHdrColorSpace = true,
                likelyHdr = false
            )
        )
        // 10-bit HDR content in RGBA_1010102 with likelyHdr=true -> true!
        assertTrue(
            evaluateIsHdrBitmap(
                hasGainmap = false,
                isRgbaF16 = false,
                isRgba1010102 = true,
                isWideHdrColorSpace = false,
                likelyHdr = true
            )
        )
        // UltraHDR JPEG Gainmap -> true!
        assertTrue(
            evaluateIsHdrBitmap(
                hasGainmap = true,
                isRgbaF16 = false,
                isRgba1010102 = false,
                isWideHdrColorSpace = false,
                likelyHdr = false
            )
        )
        // RGBA_F16 HDR -> true!
        assertTrue(
            evaluateIsHdrBitmap(
                hasGainmap = false,
                isRgbaF16 = true,
                isRgba1010102 = false,
                isWideHdrColorSpace = false,
                likelyHdr = false
            )
        )
    }
}
