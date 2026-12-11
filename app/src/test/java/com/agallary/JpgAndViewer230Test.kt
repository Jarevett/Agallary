package com.agallary

import androidx.exifinterface.media.ExifInterface
import com.agallary.av.ui.isEditableStaticImage
import com.agallary.decode.FastImageDecoder
import com.agallary.format.ImageFormat
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Agallary 2.3.0 回归单元测试（纯 JVM，无设备依赖）：
 * 1. 单遍 JPEG 标记解析（SOF0/SOF2 宽高、大/小端 EXIF 方向 1..8、IFD1 内嵌缩略图偏移、UltraHDR/ISO 21496-1/MPF 与截断保守兜底）；
 * 2. PNG IHDR / WebP (VP8X / VP8L / VP8) 纯头部尺寸解析；
 * 3. JPEG 2 的幂次 DCT 采样级计算（12MP/24MP/50MP/108MP/200MP/超宽全景 + 1080p/1200p/2K 屏幕零画质退化）；
 * 4. BitmapFactory vs ImageDecoder 路由策略（UltraHDR 开/关 HDR、旋转/非旋转安全边界）；
 * 5. 查看器静态图片编辑入口门控（非隐藏、非回收站、非动图、非播放中）。
 */
class JpgAndViewer230Test {

    // -------------------------------------------------------------------------
    // 1. Single-pass JPEG Header Parser
    // -------------------------------------------------------------------------

    private fun writeSegment(out: ByteArrayOutputStream, marker: Int, payload: ByteArray) {
        val len = payload.size + 2
        out.write(0xFF)
        out.write(marker)
        out.write((len ushr 8) and 0xFF)
        out.write(len and 0xFF)
        out.write(payload)
    }

    private fun buildExifApp1Payload(
        orientation: Int,
        littleEndian: Boolean = true,
        thumbRelOffset: Int = 0,
        thumbLength: Int = 0
    ): ByteArray {
        val order = if (littleEndian) ByteOrder.LITTLE_ENDIAN else ByteOrder.BIG_ENDIAN
        val hasThumb = thumbRelOffset > 0 && thumbLength > 0
        // TIFF header (8) + IFD0 (2 + 12 + 4 = 18) + optional IFD1 (2 + 24 + 4 = 30)
        val tiffSize = if (hasThumb) 8 + 18 + 30 else 8 + 18
        val bb = ByteBuffer.allocate(6 + tiffSize).order(order)
        // "Exif\0\0"
        bb.put(byteArrayOf(0x45, 0x78, 0x69, 0x66, 0x00, 0x00))
        // TIFF header
        if (littleEndian) {
            bb.put(0x49.toByte()); bb.put(0x49.toByte())
        } else {
            bb.put(0x4D.toByte()); bb.put(0x4D.toByte())
        }
        bb.putShort(42)
        bb.putInt(8) // IFD0 offset

        // IFD0: 1 entry (Orientation 0x0112, SHORT, count=1)
        bb.putShort(1)
        bb.putShort(0x0112)
        bb.putShort(3) // SHORT
        bb.putInt(1)
        bb.putShort(orientation.toShort())
        bb.putShort(0) // padding
        bb.putInt(if (hasThumb) 26 else 0) // next IFD offset (IFD1 at 8 + 18 = 26)

        if (hasThumb) {
            bb.putShort(2) // 2 entries
            // JPEGInterchangeFormat (0x0201)
            bb.putShort(0x0201)
            bb.putShort(4) // LONG
            bb.putInt(1)
            bb.putInt(thumbRelOffset)
            // JPEGInterchangeFormatLength (0x0202)
            bb.putShort(0x0202)
            bb.putShort(4) // LONG
            bb.putInt(1)
            bb.putInt(thumbLength)
            bb.putInt(0)
        }
        return bb.array()
    }

    private fun buildSyntheticJpeg(
        width: Int,
        height: Int,
        sofMarker: Int = 0xC0,
        orientation: Int? = null,
        littleEndianExif: Boolean = true,
        thumbRelOffset: Int = 0,
        thumbLength: Int = 0,
        xmp: String? = null,
        app2Payload: ByteArray? = null,
        includeSos: Boolean = true
    ): ByteArray {
        val out = ByteArrayOutputStream()
        out.write(0xFF); out.write(0xD8) // SOI
        if (orientation != null) {
            writeSegment(
                out,
                0xE1,
                buildExifApp1Payload(orientation, littleEndianExif, thumbRelOffset, thumbLength)
            )
        }
        if (xmp != null) {
            val payload = ("http://ns.adobe.com/xap/1.0/\u0000" + xmp).toByteArray(Charsets.UTF_8)
            writeSegment(out, 0xE1, payload)
        }
        if (app2Payload != null) {
            writeSegment(out, 0xE2, app2Payload)
        }
        // SOF payload: precision(1) + height(2) + width(2) + components(1)
        val sof = byteArrayOf(
            8,
            ((height ushr 8) and 0xFF).toByte(), (height and 0xFF).toByte(),
            ((width ushr 8) and 0xFF).toByte(), (width and 0xFF).toByte(),
            3
        )
        writeSegment(out, sofMarker, sof)
        if (includeSos) {
            out.write(0xFF); out.write(0xDA)
            out.write(0x00); out.write(0x08)
            out.write(ByteArray(6))
        }
        return out.toByteArray()
    }

    @Test
    fun parseJpegHeader_readsStandardSdrAndProgressiveDimensionsWithoutGainmap() {
        val baseline = buildSyntheticJpeg(width = 8192, height = 6144, sofMarker = 0xC0, orientation = 1)
        val info = FastImageDecoder.parseJpegHeader(baseline)
        assertNotNull(info)
        assertEquals(8192, info!!.rawWidth)
        assertEquals(6144, info.rawHeight)
        assertEquals(8192, info.displayWidth)
        assertEquals(6144, info.displayHeight)
        assertEquals(ExifInterface.ORIENTATION_NORMAL, info.orientation)
        assertTrue(info.reachedSos)
        assertFalse(info.isLikelyHdr)
        assertFalse("Pure SDR JPEG reaching SOS must have mayHaveGainmap=false", info.mayHaveGainmap)

        val progressive = buildSyntheticJpeg(width = 12000, height = 9000, sofMarker = 0xC2)
        val pInfo = FastImageDecoder.parseJpegHeader(progressive)
        assertNotNull(pInfo)
        assertEquals(12000, pInfo!!.displayWidth)
        assertEquals(9000, pInfo.displayHeight)
        assertFalse(pInfo.mayHaveGainmap)
    }

    @Test
    fun parseJpegHeader_parsesLittleAndBigEndianExifOrientationAndIfd1Thumb() {
        val portraitLe = buildSyntheticJpeg(
            width = 4000,
            height = 3000,
            orientation = ExifInterface.ORIENTATION_ROTATE_90,
            littleEndianExif = true,
            thumbRelOffset = 128,
            thumbLength = 4096
        )
        val leInfo = FastImageDecoder.parseJpegHeader(portraitLe)
        assertNotNull(leInfo)
        assertEquals(ExifInterface.ORIENTATION_ROTATE_90, leInfo!!.orientation)
        assertTrue(leInfo.swapsAxes)
        assertEquals(3000, leInfo.displayWidth)
        assertEquals(4000, leInfo.displayHeight)
        assertTrue(leInfo.exifThumbOffset > 0)
        assertEquals(4096, leInfo.exifThumbLength)

        val portraitBe = buildSyntheticJpeg(
            width = 6000,
            height = 4000,
            orientation = ExifInterface.ORIENTATION_ROTATE_270,
            littleEndianExif = false
        )
        val beInfo = FastImageDecoder.parseJpegHeader(portraitBe)
        assertNotNull(beInfo)
        assertEquals(ExifInterface.ORIENTATION_ROTATE_270, beInfo!!.orientation)
        assertEquals(4000, beInfo.displayWidth)
        assertEquals(6000, beInfo.displayHeight)
    }

    @Test
    fun parseJpegHeader_detectsUltraHdrIso21496MpfAndTruncatedFallbackSafely() {
        // Google UltraHDR XMP
        val ultraHdr = buildSyntheticJpeg(
            width = 4032,
            height = 3024,
            xmp = """<rdf:Description hdrgm:Version="1.0" Item:Semantic="GainMap"/>"""
        )
        val uInfo = FastImageDecoder.parseJpegHeader(ultraHdr)
        assertNotNull(uInfo)
        assertTrue(uInfo!!.isLikelyHdr)
        assertTrue(uInfo.mayHaveGainmap)

        // ISO 21496-1 APP2 metadata
        val iso21496 = buildSyntheticJpeg(
            width = 8192,
            height = 6144,
            app2Payload = "urn:iso:std:iso:ts:21496:-1\u0000\u0000\u0000".toByteArray(Charsets.US_ASCII)
        )
        val iInfo = FastImageDecoder.parseJpegHeader(iso21496)
        assertNotNull(iInfo)
        assertTrue(iInfo!!.isLikelyHdr)
        assertTrue(iInfo.mayHaveGainmap)

        // MPF-only JPEG (e.g. non-HDR preview MPF): no HDR badge false positive, yet safely uses ImageDecoder when HDR ON
        val mpfOnly = buildSyntheticJpeg(
            width = 4000,
            height = 3000,
            app2Payload = byteArrayOf(0x4D, 0x50, 0x46, 0x00, 0x49, 0x49, 0x2A, 0x00)
        )
        val mInfo = FastImageDecoder.parseJpegHeader(mpfOnly)
        assertNotNull(mInfo)
        assertFalse(mInfo!!.isLikelyHdr)
        assertTrue(mInfo.mayHaveGainmap)

        // Truncated before SOS without EXIF -> conservative mayHaveGainmap = true & orientationKnown = false
        val truncated = buildSyntheticJpeg(width = 4000, height = 3000, includeSos = false)
        val tInfo = FastImageDecoder.parseJpegHeader(truncated)
        assertNotNull(tInfo)
        assertFalse(tInfo!!.reachedSos)
        assertTrue(tInfo.mayHaveGainmap)
        assertFalse("Truncated JPEG without EXIF must mark orientationKnown=false", tInfo.orientationKnown)

        // Truncated after EXIF APP1 -> orientation IS known even though SOS wasn't reached
        val truncatedAfterExif = buildSyntheticJpeg(
            width = 4000,
            height = 3000,
            orientation = ExifInterface.ORIENTATION_ROTATE_90,
            includeSos = false
        )
        val teInfo = FastImageDecoder.parseJpegHeader(truncatedAfterExif)
        assertNotNull(teInfo)
        assertFalse(teInfo!!.reachedSos)
        assertTrue(teInfo.orientationKnown)
        assertEquals(ExifInterface.ORIENTATION_ROTATE_90, teInfo.orientation)

        // Standard JPEG without EXIF reaching SOS -> orientationKnown = true
        val noExifSos = buildSyntheticJpeg(width = 4000, height = 3000, orientation = null, includeSos = true)
        val neInfo = FastImageDecoder.parseJpegHeader(noExifSos)
        assertNotNull(neInfo)
        assertTrue(neInfo!!.reachedSos)
        assertTrue(neInfo.orientationKnown)
    }

    // -------------------------------------------------------------------------
    // 2. PNG & WebP Pure Header Dimension Parsing
    // -------------------------------------------------------------------------

    @Test
    fun parsePngAndWebpDimensions_readsHeaderSizesWithoutBitmapAllocation() {
        val png = ByteBuffer.allocate(33).order(ByteOrder.BIG_ENDIAN).apply {
            put(byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A))
            putInt(13)
            put("IHDR".toByteArray(Charsets.US_ASCII))
            putInt(3840)
            putInt(2160)
        }.array()
        assertEquals(3840 to 2160, FastImageDecoder.parsePngDimensions(png))

        val vp8x = ByteArray(30)
        System.arraycopy("RIFF".toByteArray(Charsets.US_ASCII), 0, vp8x, 0, 4)
        System.arraycopy("WEBP".toByteArray(Charsets.US_ASCII), 0, vp8x, 8, 4)
        System.arraycopy("VP8X".toByteArray(Charsets.US_ASCII), 0, vp8x, 12, 4)
        // width - 1 = 4095 (0x000FFF), height - 1 = 3071 (0x000BFF)
        vp8x[24] = 0xFF.toByte(); vp8x[25] = 0x0F; vp8x[26] = 0x00
        vp8x[27] = 0xFF.toByte(); vp8x[28] = 0x0B; vp8x[29] = 0x00
        assertEquals(4096 to 3072, FastImageDecoder.parseWebpDimensions(vp8x))
    }

    // -------------------------------------------------------------------------
    // 3. JPEG Power-of-2 DCT Sample Size Selection
    // -------------------------------------------------------------------------

    @Test
    fun chooseJpegSampleSize_selectsLosslessPowerOfTwoDctAcrossAllResolutions() {
        // 1200x2608 flagship screen, cap=3200
        val sShort = 1200
        val sLong = 2608
        val cap = 3200

        // Screenshot & <= cap photos stay 1:1
        assertEquals(1, FastImageDecoder.chooseJpegSampleSize(1200, 2608, cap, sShort, sLong))
        assertEquals(1, FastImageDecoder.chooseJpegSampleSize(3000, 2000, cap, sShort, sLong))

        // 12MP & 24MP use 1/2 DCT (2000x1500 & 3000x2000 — strictly > 1.15x screen density!)
        assertEquals(2, FastImageDecoder.chooseJpegSampleSize(4000, 3000, cap, sShort, sLong))
        assertEquals(2, FastImageDecoder.chooseJpegSampleSize(4032, 3024, cap, sShort, sLong))
        assertEquals(2, FastImageDecoder.chooseJpegSampleSize(6000, 4000, cap, sShort, sLong))

        // 50MP & 108MP use 1/4 DCT; 200MP uses 1/8 DCT
        assertEquals(4, FastImageDecoder.chooseJpegSampleSize(8192, 6144, cap, sShort, sLong))
        assertEquals(4, FastImageDecoder.chooseJpegSampleSize(12000, 9000, cap, sShort, sLong))
        assertEquals(8, FastImageDecoder.chooseJpegSampleSize(16384, 12288, cap, sShort, sLong))

        // Ultra-wide 20000x3000 panorama respects hard cap
        assertEquals(8, FastImageDecoder.chooseJpegSampleSize(20000, 3000, cap, sShort, sLong))

        // QHD 1440x3200 screen keeps 12MP at sample=1 (avoiding any softness in landscape 1920x1440)
        assertEquals(1, FastImageDecoder.chooseJpegSampleSize(4000, 3000, cap, 1440, 3200))
        assertEquals(4, FastImageDecoder.chooseJpegSampleSize(8192, 6144, cap, 1440, 3200))

        // Budget sample size keeps 200MP inside a 25M pixel (~100MB) budget
        val budgetSample = FastImageDecoder.chooseBudgetSampleSize(16384, 12288, 25_000_000L)
        assertEquals(4, budgetSample)
    }

    // -------------------------------------------------------------------------
    // 4. BitmapFactory vs ImageDecoder Routing Policy
    // -------------------------------------------------------------------------

    @Test
    fun shouldPreferBitmapFactoryForJpeg_preservesUltraHdrAndAcceleratesSdrAndHdrOff() {
        // API 34+ UltraHDR with HDR ON -> MUST use ImageDecoder (false) to preserve GainMap
        assertFalse(
            FastImageDecoder.shouldPreferBitmapFactoryForJpeg(
                sdkInt = 35,
                wideColor = true,
                mayHaveGainmap = true,
                orientation = ExifInterface.ORIENTATION_NORMAL,
                sampleSize = 2
            )
        )
        // API 34+ UltraHDR with HDR OFF (or non-HDR LCD) -> BitmapFactory skips secondary GainMap decode!
        assertTrue(
            FastImageDecoder.shouldPreferBitmapFactoryForJpeg(
                sdkInt = 35,
                wideColor = false,
                mayHaveGainmap = true,
                orientation = ExifInterface.ORIENTATION_NORMAL,
                sampleSize = 2
            )
        )
        assertTrue(
            FastImageDecoder.shouldPreferBitmapFactoryForJpeg(
                sdkInt = 35,
                wideColor = false,
                mayHaveGainmap = true,
                orientation = ExifInterface.ORIENTATION_ROTATE_90,
                sampleSize = 2
            )
        )
        // Standard non-rotated SDR JPEG -> BitmapFactory fast path
        assertTrue(
            FastImageDecoder.shouldPreferBitmapFactoryForJpeg(
                sdkInt = 35,
                wideColor = true,
                mayHaveGainmap = false,
                orientation = ExifInterface.ORIENTATION_NORMAL,
                sampleSize = 4
            )
        )
        // Unknown orientation (header truncated before EXIF & SOS) -> MUST use ImageDecoder (false) to avoid wrong rotation!
        assertFalse(
            FastImageDecoder.shouldPreferBitmapFactoryForJpeg(
                sdkInt = 35,
                wideColor = false,
                mayHaveGainmap = true,
                orientation = ExifInterface.ORIENTATION_NORMAL,
                sampleSize = 2,
                orientationKnown = false
            )
        )
        assertFalse(
            FastImageDecoder.shouldPreferBitmapFactoryForJpeg(
                sdkInt = 30,
                wideColor = false,
                mayHaveGainmap = false,
                orientation = ExifInterface.ORIENTATION_NORMAL,
                sampleSize = 2,
                orientationKnown = false
            )
        )
        // Rotated SDR JPEG -> ImageDecoder native C++ orientation + setTargetSampleSize (zero extra Java copy)
        assertFalse(
            FastImageDecoder.shouldPreferBitmapFactoryForJpeg(
                sdkInt = 35,
                wideColor = true,
                mayHaveGainmap = false,
                orientation = ExifInterface.ORIENTATION_ROTATE_90,
                sampleSize = 2
            )
        )
    }

    // -------------------------------------------------------------------------
    // 5. ViewerScreen Editable Static Image Gate
    // -------------------------------------------------------------------------

    @Test
    fun isEditableStaticImage_onlyAllowsNonHiddenNonTrashStaticPhotos() {
        assertTrue(
            isEditableStaticImage(
                hasEditCallback = true,
                hasMediaItem = true,
                isHidden = false,
                isTrash = false,
                motionPlaying = false,
                isAnimated = false,
                format = ImageFormat.JPEG
            )
        )
        assertTrue(
            isEditableStaticImage(
                hasEditCallback = true,
                hasMediaItem = true,
                isHidden = false,
                isTrash = false,
                motionPlaying = false,
                isAnimated = false,
                format = ImageFormat.AVIF
            )
        )
        assertFalse(
            isEditableStaticImage(
                hasEditCallback = false,
                hasMediaItem = true,
                isHidden = false,
                isTrash = false,
                motionPlaying = false,
                isAnimated = false,
                format = ImageFormat.JPEG
            )
        )
        assertFalse(
            isEditableStaticImage(
                hasEditCallback = true,
                hasMediaItem = true,
                isHidden = true,
                isTrash = false,
                motionPlaying = false,
                isAnimated = false,
                format = ImageFormat.JPEG
            )
        )
        assertFalse(
            isEditableStaticImage(
                hasEditCallback = true,
                hasMediaItem = true,
                isHidden = false,
                isTrash = true,
                motionPlaying = false,
                isAnimated = false,
                format = ImageFormat.JPEG
            )
        )
        assertFalse(
            isEditableStaticImage(
                hasEditCallback = true,
                hasMediaItem = true,
                isHidden = false,
                isTrash = false,
                motionPlaying = false,
                isAnimated = true,
                format = ImageFormat.WEBP
            )
        )
        assertFalse(
            isEditableStaticImage(
                hasEditCallback = true,
                hasMediaItem = true,
                isHidden = false,
                isTrash = false,
                motionPlaying = false,
                isAnimated = false,
                format = ImageFormat.GIF
            )
        )
        assertFalse(
            isEditableStaticImage(
                hasEditCallback = true,
                hasMediaItem = true,
                isHidden = false,
                isTrash = false,
                motionPlaying = true,
                isAnimated = false,
                format = ImageFormat.JPEG
            )
        )
    }
}
