package com.agallary

import com.agallary.decode.ImageRouter
import com.agallary.decode.RawDecoder
import com.agallary.format.FormatSniffer
import com.agallary.format.ImageFormat
import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.ByteArrayOutputStream

class M1RawSniffAndDecodeTest {

    @Test
    fun `formatSniffer detects RAW formats and preserves TIFF for TIFF-header RAWs`() {
        // CR3: ftyp box with brand "crx "
        val cr3 = ByteArray(24)
        cr3[0] = 0; cr3[1] = 0; cr3[2] = 0; cr3[3] = 24
        "ftyp".toByteArray(Charsets.US_ASCII).copyInto(cr3, 4)
        "crx ".toByteArray(Charsets.US_ASCII).copyInto(cr3, 8)
        "isom".toByteArray(Charsets.US_ASCII).copyInto(cr3, 16)
        assertEquals(ImageFormat.RAW, FormatSniffer.detect(cr3))

        // RAF: FUJIFILMCCD-RAW
        val raf = ByteArray(32)
        "FUJIFILMCCD-RAW".toByteArray(Charsets.US_ASCII).copyInto(raf, 0)
        assertEquals(ImageFormat.RAW, FormatSniffer.detect(raf))

        // X3F: FOVb
        val x3f = ByteArray(16)
        "FOVb".toByteArray(Charsets.US_ASCII).copyInto(x3f, 0)
        assertEquals(ImageFormat.RAW, FormatSniffer.detect(x3f))

        // ORF: IIRO / IIRS / MMOR
        val orf1 = ByteArray(16).also { "IIRO".toByteArray(Charsets.US_ASCII).copyInto(it, 0) }
        val orf2 = ByteArray(16).also { "IIRS".toByteArray(Charsets.US_ASCII).copyInto(it, 0) }
        val orf3 = ByteArray(16).also { "MMOR".toByteArray(Charsets.US_ASCII).copyInto(it, 0) }
        assertEquals(ImageFormat.RAW, FormatSniffer.detect(orf1))
        assertEquals(ImageFormat.RAW, FormatSniffer.detect(orf2))
        assertEquals(ImageFormat.RAW, FormatSniffer.detect(orf3))

        // RW2: IIU\0
        val rw2 = ByteArray(16).also {
            it[0] = 0x49; it[1] = 0x49; it[2] = 0x55; it[3] = 0x00
        }
        assertEquals(ImageFormat.RAW, FormatSniffer.detect(rw2))

        // Standard TIFF / DNG / CR2 keep ImageFormat.TIFF for Thumbnails compatibility
        val tiffLe = ByteArray(16).also { it[0] = 0x49; it[1] = 0x49; it[2] = 42; it[3] = 0 }
        val tiffBe = ByteArray(16).also { it[0] = 0x4D; it[1] = 0x4D; it[2] = 0; it[3] = 42 }
        assertEquals(ImageFormat.TIFF, FormatSniffer.detect(tiffLe))
        assertEquals(ImageFormat.TIFF, FormatSniffer.detect(tiffBe))
    }

    @Test
    fun `rawDecoder segment walker skips nested APP1 thumbnail FFD9 and finds true EOI`() {
        // Build outer JPEG with an APP1 containing a nested thumbnail (FF D8 ... FF D9),
        // then SOF0 + SOS with byte-stuffed FF 00 and RST0 FF D0 + final FF D9.
        val nestedThumb = byteArrayOf(
            0xFF.toByte(), 0xD8.toByte(),
            0xFF.toByte(), 0xDB.toByte(), 0x00, 0x04, 0x01, 0x02,
            0xFF.toByte(), 0xD9.toByte()
        )
        val out = ByteArrayOutputStream()
        // Outer prefix noise (to verify non-zero start offset works)
        out.write(byteArrayOf(0x49, 0x49, 0x2A, 0x00, 0x11, 0x22))
        val jpegStart = out.size()

        // Outer SOI
        out.write(0xFF); out.write(0xD8)
        // APP1 segment holding nested thumbnail
        val app1Len = 2 + 6 + nestedThumb.size
        out.write(0xFF); out.write(0xE1)
        out.write((app1Len ushr 8) and 0xFF); out.write(app1Len and 0xFF)
        out.write("Exif\u0000\u0000".toByteArray(Charsets.US_ASCII))
        out.write(nestedThumb)
        // SOF0 dummy
        out.write(0xFF); out.write(0xC0)
        out.write(0x00); out.write(0x05)
        out.write(0x08); out.write(0x00); out.write(0x10)
        // SOS header + entropy stream containing stuffed FF 00 + RST0 FF D0 + true EOI FF D9
        out.write(0xFF); out.write(0xDA)
        out.write(0x00); out.write(0x04)
        out.write(0x01); out.write(0x00)
        out.write(byteArrayOf(0x12, 0xFF.toByte(), 0x00, 0x34, 0xFF.toByte(), 0xD0.toByte(), 0x56))
        out.write(0xFF); out.write(0xD9)
        val jpegEnd = out.size()
        // Trailing bytes after JPEG
        out.write(ByteArray(32))

        val blob = out.toByteArray()
        assertEquals(jpegEnd, RawDecoder.findJpegEnd(blob, jpegStart))
        val ranges = RawDecoder.findEmbeddedJpegRanges(blob)
        assertEquals(listOf(jpegStart until jpegEnd), ranges)
        // Fallback minLongEdge tiers (<1024px) must allow smaller embedded previews (4KB+)
        assertEquals(32 * 1024, RawDecoder.minPreviewBytesForEdge(1024))
        assertEquals(4 * 1024, RawDecoder.minPreviewBytesForEdge(640))
        assertEquals(4 * 1024, RawDecoder.minPreviewBytesForEdge(320))
        assertEquals(4 * 1024, RawDecoder.minPreviewBytesForEdge(160))
    }

    @Test
    fun `imageRouter classifyTiff distinguishes DNG, CAMERA_RAW, and PLAIN_TIFF`() {
        // 1. Plain TIFF (Width, Height, Compression=5 LZW, Photometric=2 RGB)
        val plain = buildLittleEndianTiff(
            extraHeader = ByteArray(4),
            entries = listOf(
                Triple(256, 4, 1600), // ImageWidth
                Triple(257, 4, 1200), // ImageLength
                Triple(259, 3, 5),    // Compression = LZW
                Triple(262, 3, 2)     // Photometric = RGB
            )
        )
        assertEquals(ImageRouter.TiffKind.PLAIN_TIFF, ImageRouter.classifyTiff(plain))

        // 2. DNG (has tag 0xC612 DNGVersion, even with SubIFDs & NewSubfileType=1)
        val dng = buildLittleEndianTiff(
            extraHeader = ByteArray(4),
            entries = listOf(
                Triple(254, 4, 1),      // NewSubfileType = reduced-res preview
                Triple(0x014A, 4, 128), // SubIFDs
                Triple(0xC612, 1, 0x01040000) // DNGVersion
            )
        )
        assertEquals(ImageRouter.TiffKind.DNG, ImageRouter.classifyTiff(dng))

        // 3. Canon CR2 ("CR\x02\x00" at offset 8)
        val cr2 = buildLittleEndianTiff(
            extraHeader = byteArrayOf('C'.code.toByte(), 'R'.code.toByte(), 2, 0),
            entries = listOf(Triple(256, 4, 4000))
        )
        assertEquals(ImageRouter.TiffKind.CAMERA_RAW, ImageRouter.classifyTiff(cr2))

        // 4. NEF/ARW style (SubIFDs 0x014A + CFA Photometric=32803, no DNGVersion)
        val nef = buildLittleEndianTiff(
            extraHeader = ByteArray(4),
            entries = listOf(
                Triple(0x014A, 4, 256),
                Triple(262, 3, 32803)
            )
        )
        assertEquals(ImageRouter.TiffKind.CAMERA_RAW, ImageRouter.classifyTiff(nef))
    }

    private fun buildLittleEndianTiff(
        extraHeader: ByteArray,
        entries: List<Triple<Int, Int, Int>>
    ): ByteArray {
        val out = ByteArrayOutputStream()
        // Header: II*\0 + ifdOffset (12) + 4 extra bytes (e.g. CR\x02\x00)
        out.write(0x49); out.write(0x49); out.write(42); out.write(0)
        writeU32Le(out, 12)
        out.write(extraHeader, 0, 4)
        // IFD0 at offset 12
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
        writeU32Le(out, 0) // next IFD = 0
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
