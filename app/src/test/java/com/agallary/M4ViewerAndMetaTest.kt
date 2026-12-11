package com.agallary

import com.agallary.decode.AvifTiledRegionDecoder
import com.agallary.decode.SoftwareDecoders
import com.agallary.decode.TiledRegionDecoder
import com.agallary.format.FormatSniffer
import com.agallary.format.ImageFormat
import com.agallary.meta.MetaExtractor
import com.agallary.model.DecodeStrategy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.File

class M4ViewerAndMetaTest {

    private fun findSample(name: String): File? = listOf(
        File("格式样张/$name"),
        File("../格式样张/$name")
    ).firstOrNull { it.isFile }

    @Test
    fun `formatSniffer detects all supported formats including ICO and preserves TIFF for DNG`() {
        val jpeg = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE0.toByte()) + ByteArray(16)
        val png = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A) + ByteArray(16)
        val webp = "RIFF\u0000\u0000\u0000\u0000WEBP".toByteArray(Charsets.US_ASCII) + ByteArray(8)
        val jxlRaw = byteArrayOf(0xFF.toByte(), 0x0A, 0x41, 0x02) + ByteArray(12)
        val avif = buildBox("ftyp", "avif".toByteArray() + ByteArray(8))
        val heic = buildBox("ftyp", "heic".toByteArray() + ByteArray(8))
        val heix = buildBox("ftyp", "heix".toByteArray() + ByteArray(8))
        val hevc = buildBox("ftyp", "hevc".toByteArray() + ByteArray(8))
        val bmp = ByteArray(20).apply {
            this[0] = 'B'.code.toByte(); this[1] = 'M'.code.toByte()
            this[14] = 40 // BITMAPINFOHEADER
        }
        val svg = "<?xml version=\"1.0\"?><svg xmlns=\"http://www.w3.org/2000/svg\"></svg>".toByteArray()
        val tiffLe = ByteArray(16).apply { this[0] = 0x49; this[1] = 0x49; this[2] = 42; this[3] = 0 }
        val icoSynthetic = ByteArray(22).apply {
            this[2] = 1; this[4] = 1 // type=1, count=1
        }
        val icoBadType = ByteArray(22).apply {
            this[2] = 2; this[4] = 1 // CUR, not ICO
        }
        val icoTruncated = ByteArray(22).apply {
            this[2] = 1; this[4] = 2 // claims 2 entries = 38 bytes, only 22 bytes present
        }

        assertEquals(ImageFormat.JPEG, FormatSniffer.detect(jpeg))
        assertEquals(ImageFormat.PNG, FormatSniffer.detect(png))
        assertEquals(ImageFormat.WEBP, FormatSniffer.detect(webp))
        assertEquals(ImageFormat.JXL, FormatSniffer.detect(jxlRaw))
        assertEquals(ImageFormat.AVIF, FormatSniffer.detect(avif))
        assertEquals(ImageFormat.HEIF, FormatSniffer.detect(heic))
        assertEquals(ImageFormat.HEIF, FormatSniffer.detect(heix))
        assertEquals(ImageFormat.HEIF, FormatSniffer.detect(hevc))
        assertEquals(ImageFormat.BMP, FormatSniffer.detect(bmp))
        assertEquals(ImageFormat.SVG, FormatSniffer.detect(svg))
        assertEquals(ImageFormat.TIFF, FormatSniffer.detect(tiffLe))
        assertEquals(ImageFormat.ICO, FormatSniffer.detect(icoSynthetic))
        assertEquals(ImageFormat.UNKNOWN, FormatSniffer.detect(icoBadType))
        assertEquals(ImageFormat.UNKNOWN, FormatSniffer.detect(icoTruncated))

        findSample("12-ico-still.ico")?.let { f ->
            assertEquals(ImageFormat.ICO, FormatSniffer.detect(f.readBytes()))
        }
        findSample("13-tif-still.tif")?.let { f ->
            assertEquals(ImageFormat.TIFF, FormatSniffer.detect(f.readBytes()))
        }
        findSample("10-jxl-hdr.jxl")?.let { f ->
            assertEquals(ImageFormat.JXL, FormatSniffer.detect(f.readBytes()))
        }
    }

    @Test
    fun `metaExtractor fixes signed-byte JPEG and PNG bug and supports knownFormat override and elapsedMs`() {
        val jpegBytes = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE0.toByte()) + ByteArray(24)
        val jpgMeta = MetaExtractor.collectPure(
            uriString = "content://media/external/images/media/1",
            bytes = jpegBytes,
            name = "photo.jpg",
            sizeBytes = jpegBytes.size.toLong(),
            bitmapWidth = 3072,
            bitmapHeight = 4096,
            outputDepthLabel = "8 bit",
            colorSpaceName = "sRGB",
            colorSpaceWideGamut = false,
            decodedBy = "软件解码",
            fallbackReason = "系统 ImageDecoder",
            elapsedMs = 42L
        )
        assertEquals("JPEG", jpgMeta.fileRows.first { it.label == "格式" }.value)
        val decodedByIdx = jpgMeta.imageRows.indexOfFirst { it.label == "解码方式" }
        assertTrue(decodedByIdx >= 0)
        assertEquals("解码耗时", jpgMeta.imageRows[decodedByIdx + 1].label)
        assertEquals("42ms", jpgMeta.imageRows[decodedByIdx + 1].value)
        assertTrue(jpgMeta.toPlainText().contains("解码耗时: 42ms"))

        val pngBytes = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A) + ByteArray(24)
        val pngMeta = MetaExtractor.collectPure(
            uriString = "content://media/external/images/media/2",
            bytes = pngBytes,
            name = "icon.png",
            sizeBytes = pngBytes.size.toLong(),
            bitmapWidth = 512,
            bitmapHeight = 512,
            outputDepthLabel = "8 bit",
            colorSpaceName = "sRGB",
            colorSpaceWideGamut = false,
            decodedBy = "软件解码",
            elapsedMs = 7L
        )
        assertEquals("PNG", pngMeta.fileRows.first { it.label == "格式" }.value)

        // Simulates tiled / headerless streaming meta where knownFormat overrides UNKNOWN bytes
        val tiledOverrideMeta = MetaExtractor.collectPure(
            uriString = "content://media/external/images/media/3",
            bytes = ByteArray(0),
            name = "huge_8000x6000.jpg",
            sizeBytes = 18_000_000L,
            bitmapWidth = 2048,
            bitmapHeight = 1536,
            outputDepthLabel = "8 bit",
            colorSpaceName = "sRGB",
            colorSpaceWideGamut = false,
            decodedBy = "区域切块解码",
            fallbackReason = "按需切块（512px 瓦片）",
            sourceSize = 8000 to 6000,
            knownFormat = ImageFormat.JPEG,
            elapsedMs = 115L
        )
        assertEquals("JPEG", tiledOverrideMeta.fileRows.first { it.label == "格式" }.value)
        assertEquals("区域切块解码", tiledOverrideMeta.imageRows.first { it.label == "解码方式" }.value)
        assertEquals("115ms", tiledOverrideMeta.imageRows.first { it.label == "解码耗时" }.value)
    }

    @Test
    fun `metaExtractor distinguishes TIFF, DNG, RAW and ICO labels accurately`() {
        val plainTiff = buildLittleEndianTiff(
            extraHeader = ByteArray(4),
            entries = listOf(Triple(256, 4, 1600), Triple(257, 4, 1200), Triple(259, 3, 5), Triple(262, 3, 2))
        )
        val dng = buildLittleEndianTiff(
            extraHeader = ByteArray(4),
            entries = listOf(Triple(254, 4, 1), Triple(0x014A, 4, 128), Triple(0xC612, 1, 0x01040000))
        )
        val cr2 = buildLittleEndianTiff(
            extraHeader = byteArrayOf('C'.code.toByte(), 'R'.code.toByte(), 2, 0),
            entries = listOf(Triple(256, 4, 4000))
        )

        assertEquals("TIFF", MetaExtractor.displayFormatLabel(ImageFormat.TIFF, plainTiff))
        assertEquals("DNG", MetaExtractor.displayFormatLabel(ImageFormat.TIFF, dng))
        assertEquals("RAW", MetaExtractor.displayFormatLabel(ImageFormat.TIFF, cr2))
        assertEquals("ICO", MetaExtractor.displayFormatLabel(ImageFormat.ICO, ByteArray(22)))
        assertEquals("JPEG XL", MetaExtractor.displayFormatLabel(ImageFormat.JXL, ByteArray(16)))
    }

    @Test
    fun `metaExtractor preserves M2 HDR metadata rows on real sample files`() {
        findSample("08-avif-hdr.avif")?.let { file ->
            val bytes = file.readBytes()
            val meta = MetaExtractor.collectPure(
                uriString = file.toURI().toString(),
                bytes = bytes,
                name = file.name,
                sizeBytes = bytes.size.toLong(),
                bitmapWidth = 1600,
                bitmapHeight = 1200,
                outputDepthLabel = "16 bit 浮点（支持 10/12bit 宽色深）",
                colorSpaceName = null,
                colorSpaceWideGamut = false,
                decodedBy = "软件解码",
                fallbackReason = "libavif 软解（16bit HDR）",
                knownFormat = ImageFormat.AVIF,
                elapsedMs = 88L
            )
            val rows = meta.imageRows.associate { it.label to it.value }
            assertEquals("AVIF", meta.fileRows.first { it.label == "格式" }.value)
            assertEquals("High（进阶档）", rows["编码档次"])
            assertEquals("10 bit（Advanced Profile）", rows["源位深"])
            assertEquals("4:4:4", rows["色度采样"])
            assertEquals("16 bit 浮点（支持 10/12bit 宽色深）", rows["输出格式"])
            assertTrue(rows["色彩空间"]?.contains("Perceptual Quantizer Encoding") == true)
            assertEquals("峰值 1000 nits · 平均 400 nits", rows["HDR 亮度"])
            assertEquals("88ms", rows["解码耗时"])
        }

        findSample("09-heic-hdr.heic")?.let { file ->
            val bytes = file.readBytes()
            val meta = MetaExtractor.collectPure(
                uriString = file.toURI().toString(),
                bytes = bytes,
                name = file.name,
                sizeBytes = bytes.size.toLong(),
                bitmapWidth = 1600,
                bitmapHeight = 1200,
                outputDepthLabel = "16 bit 浮点（支持 10/12bit 宽色深）",
                colorSpaceName = null,
                colorSpaceWideGamut = false,
                decodedBy = "软件解码",
                fallbackReason = "libheif 软解（16bit HDR）",
                knownFormat = ImageFormat.HEIF,
                elapsedMs = 64L
            )
            val rows = meta.imageRows.associate { it.label to it.value }
            assertEquals("HEIC/HEIF", meta.fileRows.first { it.label == "格式" }.value)
            assertEquals("10 bit", rows["源位深"])
            assertEquals("16 bit 浮点（支持 10/12bit 宽色深）", rows["输出格式"])
            assertEquals("Perceptual Quantizer Encoding（BT.2020 · 广色域）", rows["色彩空间"])
            assertEquals("峰值 1000 nits · 平均 400 nits", rows["HDR 亮度"])
            assertEquals("64ms", rows["解码耗时"])
        }

        findSample("10-jxl-hdr.jxl")?.let { file ->
            val bytes = file.readBytes()
            val meta = MetaExtractor.collectPure(
                uriString = file.toURI().toString(),
                bytes = bytes,
                name = file.name,
                sizeBytes = bytes.size.toLong(),
                bitmapWidth = 1600,
                bitmapHeight = 1200,
                outputDepthLabel = "16 bit 浮点（支持 10/12bit 宽色深）",
                colorSpaceName = null,
                colorSpaceWideGamut = false,
                decodedBy = "软件解码",
                fallbackReason = "libjxl 软解（16bit HDR）",
                knownFormat = ImageFormat.JXL,
                elapsedMs = 55L
            )
            val rows = meta.imageRows.associate { it.label to it.value }
            assertEquals("JPEG XL", meta.fileRows.first { it.label == "格式" }.value)
            assertEquals("16 bit", rows["源位深"])
            assertEquals("Perceptual Quantizer Encoding（BT.2020 · 广色域）", rows["色彩空间"])
        }
    }

    @Test
    fun `resolveDecodeMethod unifies tiled, motion, animated, hardware, and software labels concisely`() {
        // 14-jpg实况.jpg (3072x4096) must NOT trigger tiled decode
        val motionJpgMethod = MetaExtractor.resolveDecodeMethod(
            hasError = false,
            isAnimated = false,
            used = DecodeStrategy.SOFTWARE,
            format = ImageFormat.JPEG,
            sourceWidth = 3072,
            sourceHeight = 4096
        )
        assertEquals("软件解码", motionJpgMethod)
        assertFalse(motionJpgMethod.contains("切块"))
        assertFalse(motionJpgMethod.contains("区域"))

        // Large JPEG (>6000px or >24MP) -> 区域切块解码
        assertEquals(
            "区域切块解码",
            MetaExtractor.resolveDecodeMethod(
                hasError = false,
                isAnimated = false,
                used = DecodeStrategy.SOFTWARE,
                format = ImageFormat.JPEG,
                sourceWidth = 8000,
                sourceHeight = 6000
            )
        )
        assertEquals(
            "区域切块解码",
            MetaExtractor.resolveDecodeMethod(
                hasError = false,
                isAnimated = false,
                used = DecodeStrategy.SOFTWARE,
                format = ImageFormat.JPEG,
                sourceWidth = 7000,
                sourceHeight = 512
            )
        )
        // Single-frame >24MP AVIF -> 区域切块解码
        assertEquals(
            "区域切块解码",
            MetaExtractor.resolveDecodeMethod(
                hasError = false,
                isAnimated = false,
                used = DecodeStrategy.SOFTWARE,
                format = ImageFormat.AVIF,
                sourceWidth = 6500,
                sourceHeight = 4000
            )
        )
        assertEquals(
            "动图解码",
            MetaExtractor.resolveDecodeMethod(
                hasError = false,
                isAnimated = true,
                used = DecodeStrategy.SOFTWARE,
                format = ImageFormat.JXL,
                sourceWidth = 800,
                sourceHeight = 600
            )
        )
        assertEquals(
            "硬件解码",
            MetaExtractor.resolveDecodeMethod(
                hasError = false,
                isAnimated = false,
                used = DecodeStrategy.HARDWARE_DIRECT,
                format = ImageFormat.AVIF,
                sourceWidth = 1600,
                sourceHeight = 1200
            )
        )
        assertEquals(
            "解码失败",
            MetaExtractor.resolveDecodeMethod(
                hasError = true,
                isAnimated = false,
                used = DecodeStrategy.SOFTWARE,
                format = ImageFormat.UNKNOWN,
                sourceWidth = 0,
                sourceHeight = 0
            )
        )

        // All decode method labels must be concise, single-line, and free of "未知"/"null"
        listOf("软件解码", "硬件解码", "区域切块解码", "动图解码", "解码失败").forEach { label ->
            assertTrue(label.isNotEmpty() && label.length <= 36)
            assertFalse(label.contains('\n'))
            assertFalse(label.contains("未知"))
            assertFalse(label.contains("null", ignoreCase = true))
        }
        assertNotNull(TiledRegionDecoder.needsTiling(8000, 6000))
        assertTrue(AvifTiledRegionDecoder.MAX_CACHE_BYTES > 0)
    }

    @Test
    fun `decodeIco rejects biClrUsed 0x20000000 without ArrayIndexOutOfBoundsException`() {
        val dib = buildIcoDib32(width = 2, rawHeight = 4, clrUsed = 0x20000000)
        val ico = buildIcoBytes(listOf(Triple(2, 2, dib)))
        val entries = SoftwareDecoders.parseIcoEntries(ico)
        assertEquals(1, entries.size)
        assertNull(SoftwareDecoders.decodeIcoEntryPure(ico, entries[0]))

        try {
            SoftwareDecoders.decodeIco(ico, 48L * 1024 * 1024, null)
            fail("Expected IllegalStateException for malformed ICO")
        } catch (e: IllegalStateException) {
            assertEquals("ICO 中没有可解码的图像条目", e.message)
        }
    }

    @Test
    fun `decodeIco rejects biClrUsed 0x40000000 without 32bit wrap to zero`() {
        val dib = buildIcoDib32(width = 2, rawHeight = 4, clrUsed = 0x40000000)
        val ico = buildIcoBytes(listOf(Triple(2, 2, dib)))
        val entries = SoftwareDecoders.parseIcoEntries(ico)
        assertEquals(1, entries.size)
        assertNull(SoftwareDecoders.decodeIcoEntryPure(ico, entries[0]))

        try {
            SoftwareDecoders.decodeIco(ico, 48L * 1024 * 1024, null)
            fail("Expected IllegalStateException for malformed ICO")
        } catch (e: IllegalStateException) {
            assertEquals("ICO 中没有可解码的图像条目", e.message)
        }
    }

    @Test
    fun `decodeIco rejects rawDibH Int MIN_VALUE without NegativeArraySizeException`() {
        for (w in listOf(1, 2)) {
            val dib = buildIcoDib32(width = w, rawHeight = Int.MIN_VALUE, clrUsed = 0)
            val ico = buildIcoBytes(listOf(Triple(w, 1, dib)))
            val entries = SoftwareDecoders.parseIcoEntries(ico)
            assertEquals(1, entries.size)
            assertNull(SoftwareDecoders.decodeIcoEntryPure(ico, entries[0]))

            try {
                SoftwareDecoders.decodeIco(ico, 48L * 1024 * 1024, null)
                fail("Expected IllegalStateException for Int.MIN_VALUE height")
            } catch (e: IllegalStateException) {
                assertEquals("ICO 中没有可解码的图像条目", e.message)
            }
        }
    }

    @Test
    fun `decodeIco skips malformed primary entry and decodes valid secondary entry and real sample`() {
        val malformedPrimary = buildIcoDib32(width = 4, rawHeight = 8, clrUsed = 0x20000000)
        // Bottom-up 2x2 BGRA pixels: row 0 = bottom (y=1), row 1 = top (y=0)
        val validPixelsBgra = byteArrayOf(
            0x11, 0x22, 0x33, 0xFF.toByte(),
            0x44, 0x55, 0x66, 0x80.toByte(),
            0x77, 0x88.toByte(), 0x99.toByte(), 0xFF.toByte(),
            0xAA.toByte(), 0xBB.toByte(), 0xCC.toByte(), 0xFF.toByte()
        )
        val validSecondary = buildIcoDib32(width = 2, rawHeight = 4, clrUsed = 0, pixelData = validPixelsBgra)
        val multiIco = buildIcoBytes(
            listOf(
                Triple(4, 4, malformedPrimary),
                Triple(2, 2, validSecondary)
            )
        )

        val entries = SoftwareDecoders.parseIcoEntries(multiIco)
        assertEquals(2, entries.size)
        // Largest entry (4x4) is tried first and must cleanly return null without throwing
        assertEquals(4, entries[0].width)
        assertNull(SoftwareDecoders.decodeIcoEntryPure(multiIco, entries[0]))

        // Fallback entry (2x2) must decode cleanly to the exact ARGB pixels
        assertEquals(2, entries[1].width)
        val parsed = SoftwareDecoders.decodeIcoEntryPure(multiIco, entries[1])
        assertTrue(parsed is SoftwareDecoders.IcoParsedEntry.Dib32)
        val dib32 = parsed as SoftwareDecoders.IcoParsedEntry.Dib32
        assertEquals(2, dib32.width)
        assertEquals(2, dib32.height)
        assertEquals(0xFF998877.toInt(), dib32.pixels[0])
        assertEquals(0xFFCCBBAA.toInt(), dib32.pixels[1])
        assertEquals(0xFF332211.toInt(), dib32.pixels[2])
        assertEquals(0x80665544.toInt(), dib32.pixels[3])

        // Real sample 12-ico-still.ico must remain parseable
        findSample("12-ico-still.ico")?.let { f ->
            val realBytes = f.readBytes()
            val realEntries = SoftwareDecoders.parseIcoEntries(realBytes)
            assertTrue(realEntries.isNotEmpty())
            assertEquals(256, realEntries[0].width)
            assertEquals(256, realEntries[0].height)
            assertNotNull(SoftwareDecoders.decodeIcoEntryPure(realBytes, realEntries[0]))
        }
    }

    private fun buildIcoDib32(
        width: Int,
        rawHeight: Int,
        clrUsed: Int,
        pixelData: ByteArray? = null
    ): ByteArray {
        val pixels = pixelData ?: ByteArray((width.coerceIn(1, 16)) * 4 * 4)
        val out = ByteArrayOutputStream(40 + pixels.size)
        writeU32Le(out, 40)        // biSize
        writeU32Le(out, width)     // biWidth
        writeU32Le(out, rawHeight) // biHeight
        writeU16Le(out, 1)         // biPlanes
        writeU16Le(out, 32)        // biBitCount
        writeU32Le(out, 0)         // biCompression = BI_RGB
        writeU32Le(out, pixels.size)
        writeU32Le(out, 0)         // biXPelsPerMeter
        writeU32Le(out, 0)         // biYPelsPerMeter
        writeU32Le(out, clrUsed)   // biClrUsed
        writeU32Le(out, 0)         // biClrImportant
        out.write(pixels)
        return out.toByteArray()
    }

    private fun buildIcoBytes(entries: List<Triple<Int, Int, ByteArray>>): ByteArray {
        val out = ByteArrayOutputStream()
        writeU16Le(out, 0) // reserved
        writeU16Le(out, 1) // type = 1 (ICO)
        writeU16Le(out, entries.size)
        var offset = 6 + entries.size * 16
        for ((w, h, payload) in entries) {
            out.write(if (w >= 256) 0 else w)
            out.write(if (h >= 256) 0 else h)
            out.write(0) // colorCount
            out.write(0) // reserved
            writeU16Le(out, 1) // planes
            writeU16Le(out, 32) // bpp
            writeU32Le(out, payload.size)
            writeU32Le(out, offset)
            offset += payload.size
        }
        for ((_, _, payload) in entries) {
            out.write(payload)
        }
        return out.toByteArray()
    }

    private fun buildBox(type: String, payload: ByteArray): ByteArray {
        val sz = 8 + payload.size
        val out = ByteArrayOutputStream(sz)
        out.write((sz ushr 24) and 0xFF)
        out.write((sz ushr 16) and 0xFF)
        out.write((sz ushr 8) and 0xFF)
        out.write(sz and 0xFF)
        out.write(type.toByteArray(Charsets.US_ASCII))
        out.write(payload)
        return out.toByteArray()
    }

    private fun buildLittleEndianTiff(
        extraHeader: ByteArray,
        entries: List<Triple<Int, Int, Int>>
    ): ByteArray {
        val out = ByteArrayOutputStream()
        out.write(0x49); out.write(0x49); out.write(42); out.write(0)
        writeU32Le(out, 12)
        out.write(extraHeader, 0, 4)
        writeU16Le(out, entries.size)
        for ((tag, type, value) in entries) {
            writeU16Le(out, tag)
            writeU16Le(out, type)
            writeU32Le(out, 1)
            if (type == 3) {
                writeU16Le(out, value)
                writeU16Le(out, 0)
            } else {
                writeU32Le(out, value)
            }
        }
        writeU32Le(out, 0)
        return out.toByteArray()
    }

    private fun writeU16Le(out: ByteArrayOutputStream, v: Int) {
        out.write(v and 0xFF)
        out.write((v ushr 8) and 0xFF)
    }

    private fun writeU32Le(out: ByteArrayOutputStream, v: Int) {
        out.write(v and 0xFF)
        out.write((v ushr 8) and 0xFF)
        out.write((v ushr 16) and 0xFF)
        out.write((v ushr 24) and 0xFF)
    }
}
