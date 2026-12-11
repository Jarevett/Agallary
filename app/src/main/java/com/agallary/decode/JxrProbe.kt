package com.agallary.decode

import com.agallary.meta.TiffData

/**
 * 纯 Kotlin JPEG XR（`.jxr` / `.wdp` / `.hdp`，ITU-T T.832 / ISO/IEC 29199-2）头部与 IFD 探测器。
 *
 * - 零 Android 依赖，可在 JVM 单元测试与 `HdrSyncProbe` 64KB 头部预扫中直接调用；
 * - 识别 WMP IFD 中的像素格式 GUID（`0xBC01`），精准区分：
 *   - 8-bit SDR（BGR24 / RGB24 / BGRA32 / Gray8 / CMYK32）
 *   - 10-bit / 16-bit 整型（RGB101010 / RGB48 / RGBA64 / Gray16 / CMYK64）
 *   - Windows / Xbox / NVIDIA scRGB HDR（32-bit Float / 16-bit Half / FixedPoint / RGBE）
 * - 同时提取图像宽高（`0xBC80`/`0xBC81`）、EXIF Orientation（`0x0112`）与 WMP Transformation（`0xBC02`）、
 *   相机厂商/型号/时间等基础 EXIF 字段（Android `ExifInterface` 不识别 `49 49 BC 01` 头）。
 */
object JxrProbe {

    data class Info(
        val width: Int,
        val height: Int,
        val bitsPerChannel: Int,
        val isFloat: Boolean,
        val isHdr: Boolean,
        val hasAlpha: Boolean,
        val pixelFormatName: String,
        /** EXIF Orientation（1..8），优先 `0x0112`，缺失时回退 `0xBC02` 转换 */
        val exifOrientation: Int,
        val make: String? = null,
        val model: String? = null,
        val software: String? = null,
        val dateTime: String? = null,
        val dateTimeOriginal: String? = null
    ) {
        internal fun toTiffData(): TiffData? {
            if (make == null && model == null && software == null &&
                dateTime == null && dateTimeOriginal == null && exifOrientation <= 1
            ) {
                return null
            }
            return TiffData(
                make = make,
                model = model,
                software = software,
                dateTime = dateTime,
                dateTimeOriginal = dateTimeOriginal,
                orientation = exifOrientation
            )
        }
    }

    private data class PixelFormatMeta(
        val name: String,
        val bitsPerChannel: Int,
        val isFloat: Boolean,
        val isHdr: Boolean,
        val hasAlpha: Boolean
    )

    // 标准 Microsoft/WIC WMP PixelFormat GUID 公共前 15 字节（小端 GUID 内存布局）：
    // {6fddc324-4e03-4bfe-b185-3d77768dc9XX}
    private val MS_PF_PREFIX = byteArrayOf(
        0x24, 0xC3.toByte(), 0xDD.toByte(), 0x6F,
        0x03, 0x4E, 0xFE.toByte(), 0x4B,
        0xB1.toByte(), 0x85.toByte(), 0x3D, 0x77,
        0x76, 0x8D.toByte(), 0xC9.toByte()
    )

    // GUID_PKPixelFormat96bppRGBFloat = {e3fed78f-e8db-4acf-84c1-e97f6136b327}
    private val GUID_96BPP_RGB_FLOAT = byteArrayOf(
        0x8F.toByte(), 0xD7.toByte(), 0xFE.toByte(), 0xE3.toByte(),
        0xDB.toByte(), 0xE8.toByte(), 0xCF.toByte(), 0x4A,
        0x84.toByte(), 0xC1.toByte(), 0xE9.toByte(), 0x7F,
        0x61, 0x36, 0xB3.toByte(), 0x27
    )

    // GUID_PKPixelFormat32bppPRGBA = {3cc4a650-a527-4d37-a916-3142c7ebedba}
    private val GUID_32BPP_PRGBA = byteArrayOf(
        0x50, 0xA6.toByte(), 0xC4.toByte(), 0x3C,
        0x27, 0xA5.toByte(), 0x37, 0x4D,
        0xA9.toByte(), 0x16, 0x31, 0x42,
        0xC7.toByte(), 0xEB.toByte(), 0xED.toByte(), 0xBA.toByte()
    )

    fun isJxr(bytes: ByteArray): Boolean =
        bytes.size >= 8 &&
            (bytes[0].toInt() and 0xFF) == 0x49 &&
            (bytes[1].toInt() and 0xFF) == 0x49 &&
            (bytes[2].toInt() and 0xFF) == 0xBC &&
            (bytes[3].toInt() and 0xFF) == 0x01

    fun isLikelyHdr(bytes: ByteArray): Boolean = parse(bytes)?.isHdr == true

    fun parse(bytes: ByteArray): Info? {
        if (!isJxr(bytes)) return null
        val ifdOffset = u32le(bytes, 4)
        if (ifdOffset < 8 || ifdOffset + 2 > bytes.size) return null
        val entryCount = u16le(bytes, ifdOffset)
        if (entryCount <= 0 || entryCount > 256) return null
        val entriesStart = ifdOffset + 2
        if (entriesStart + entryCount * 12 > bytes.size) return null

        var width = 0
        var height = 0
        var pfMeta: PixelFormatMeta? = null
        var hasPlanarAlpha = false
        var exifOrient = 0
        var wmpTransform = -1
        var make: String? = null
        var model: String? = null
        var software: String? = null
        var dateTime: String? = null
        var dateTimeOriginal: String? = null
        var exifIfdOffset = 0

        for (i in 0 until entryCount) {
            val base = entriesStart + i * 12
            val tag = u16le(bytes, base)
            val type = u16le(bytes, base + 2)
            val count = u32le(bytes, base + 4)
            val valOrOff = u32le(bytes, base + 8)

            when (tag) {
                0xBC01 -> { // WMP PixelFormat (16-byte GUID)
                    if (count == 16 && valOrOff >= 8 && valOrOff + 16 <= bytes.size) {
                        pfMeta = classifyPixelFormat(bytes, valOrOff)
                    }
                }
                0xBC02 -> { // WMP Transformation (0..7)
                    wmpTransform = readIntValue(bytes, type, count, base + 8)
                }
                0xBC80 -> { // WMP ImageWidth
                    width = readIntValue(bytes, type, count, base + 8)
                }
                0xBC81 -> { // WMP ImageHeight
                    height = readIntValue(bytes, type, count, base + 8)
                }
                0xBCC3 -> { // AlphaByteCount
                    if (readIntValue(bytes, type, count, base + 8) > 0) hasPlanarAlpha = true
                }
                0x0112 -> { // EXIF Orientation (1..8)
                    val o = readIntValue(bytes, type, count, base + 8)
                    if (o in 1..8) exifOrient = o
                }
                0x010F -> make = readAscii(bytes, type, count, base + 8)
                0x0110 -> model = readAscii(bytes, type, count, base + 8)
                0x0131 -> software = readAscii(bytes, type, count, base + 8)
                0x0132 -> dateTime = readAscii(bytes, type, count, base + 8)
                0x8769 -> { // ExifIFD pointer
                    if (valOrOff >= 8 && valOrOff + 2 <= bytes.size) exifIfdOffset = valOrOff
                }
            }
        }

        if (exifIfdOffset > 0 && exifIfdOffset + 2 <= bytes.size) {
            val subCount = u16le(bytes, exifIfdOffset).coerceAtMost(256)
            val subStart = exifIfdOffset + 2
            if (subStart + subCount * 12 <= bytes.size) {
                for (i in 0 until subCount) {
                    val base = subStart + i * 12
                    val tag = u16le(bytes, base)
                    val type = u16le(bytes, base + 2)
                    val count = u32le(bytes, base + 4)
                    if (tag == 0x9003 || tag == 0x9004) { // DateTimeOriginal / DateTimeDigitized
                        if (dateTimeOriginal == null) {
                            dateTimeOriginal = readAscii(bytes, type, count, base + 8)
                        }
                    }
                }
            }
        }

        val resolvedOrientation = when {
            exifOrient in 1..8 -> exifOrient
            wmpTransform in 0..7 -> wmpTransformToExif(wmpTransform)
            else -> 1
        }
        val pf = pfMeta ?: PixelFormatMeta("Unknown", 8, isFloat = false, isHdr = false, hasAlpha = hasPlanarAlpha)

        return Info(
            width = width,
            height = height,
            bitsPerChannel = pf.bitsPerChannel,
            isFloat = pf.isFloat,
            isHdr = pf.isHdr,
            hasAlpha = pf.hasAlpha || hasPlanarAlpha,
            pixelFormatName = pf.name,
            exifOrientation = resolvedOrientation,
            make = make,
            model = model,
            software = software,
            dateTime = dateTime,
            dateTimeOriginal = dateTimeOriginal
        )
    }

    /** WMP Transformation (0..7) → EXIF Orientation (1..8) */
    internal fun wmpTransformToExif(wmp: Int): Int = when (wmp) {
        0 -> 1 // O_NONE
        1 -> 4 // O_FLIPV
        2 -> 2 // O_FLIPH
        3 -> 3 // O_FLIPVH (180°)
        4 -> 5 // O_RCW_FLIPV (Transpose)
        5 -> 6 // O_RCW (90° CW)
        6 -> 8 // O_RCW_FLIPVH (270° CW)
        7 -> 7 // O_RCW_FLIPH (Transverse)
        else -> 1
    }

    private fun classifyPixelFormat(b: ByteArray, off: Int): PixelFormatMeta {
        if (matchesBytes(b, off, GUID_96BPP_RGB_FLOAT)) {
            return PixelFormatMeta("96bppRGBFloat (scRGB HDR)", 32, isFloat = true, isHdr = true, hasAlpha = false)
        }
        if (matchesBytes(b, off, GUID_32BPP_PRGBA)) {
            return PixelFormatMeta("32bppPRGBA", 8, isFloat = false, isHdr = false, hasAlpha = true)
        }
        if (matchesBytes(b, off, MS_PF_PREFIX)) {
            val code = b[off + 15].toInt() and 0xFF
            return when (code) {
                0x19 -> PixelFormatMeta("128bppRGBAFloat (scRGB HDR)", 32, isFloat = true, isHdr = true, hasAlpha = true)
                0x1A -> PixelFormatMeta("128bppPRGBAFloat (scRGB HDR)", 32, isFloat = true, isHdr = true, hasAlpha = true)
                0x1B -> PixelFormatMeta("128bppRGBFloat (scRGB HDR)", 32, isFloat = true, isHdr = true, hasAlpha = false)
                0x11 -> PixelFormatMeta("32bppGrayFloat (scRGB HDR)", 32, isFloat = true, isHdr = true, hasAlpha = false)
                0x3A -> PixelFormatMeta("64bppRGBAHalf (scRGB HDR)", 16, isFloat = true, isHdr = true, hasAlpha = true)
                0x3B -> PixelFormatMeta("48bppRGBHalf (scRGB HDR)", 16, isFloat = true, isHdr = true, hasAlpha = false)
                0x42 -> PixelFormatMeta("64bppRGBHalf (scRGB HDR)", 16, isFloat = true, isHdr = true, hasAlpha = false)
                0x3E -> PixelFormatMeta("16bppGrayHalf (scRGB HDR)", 16, isFloat = true, isHdr = true, hasAlpha = false)
                0x1D -> PixelFormatMeta("64bppRGBAFixedPoint (scRGB HDR)", 16, isFloat = false, isHdr = true, hasAlpha = true)
                0x12 -> PixelFormatMeta("48bppRGBFixedPoint (scRGB HDR)", 16, isFloat = false, isHdr = true, hasAlpha = false)
                0x40 -> PixelFormatMeta("64bppRGBFixedPoint (scRGB HDR)", 16, isFloat = false, isHdr = true, hasAlpha = false)
                0x13 -> PixelFormatMeta("16bppGrayFixedPoint (scRGB HDR)", 16, isFloat = false, isHdr = true, hasAlpha = false)
                0x1E -> PixelFormatMeta("128bppRGBAFixedPoint (scRGB HDR)", 32, isFloat = false, isHdr = true, hasAlpha = true)
                0x18 -> PixelFormatMeta("96bppRGBFixedPoint (scRGB HDR)", 32, isFloat = false, isHdr = true, hasAlpha = false)
                0x41 -> PixelFormatMeta("128bppRGBFixedPoint (scRGB HDR)", 32, isFloat = false, isHdr = true, hasAlpha = false)
                0x3F -> PixelFormatMeta("32bppGrayFixedPoint (scRGB HDR)", 32, isFloat = false, isHdr = true, hasAlpha = false)
                0x3D -> PixelFormatMeta("32bppRGBE (HDR)", 8, isFloat = true, isHdr = true, hasAlpha = false)
                0x14 -> PixelFormatMeta("32bppRGB101010", 10, isFloat = false, isHdr = false, hasAlpha = false)
                0x16 -> PixelFormatMeta("64bppRGBA", 16, isFloat = false, isHdr = false, hasAlpha = true)
                0x17 -> PixelFormatMeta("64bppPRGBA", 16, isFloat = false, isHdr = false, hasAlpha = true)
                0x15 -> PixelFormatMeta("48bppRGB", 16, isFloat = false, isHdr = false, hasAlpha = false)
                0x0B -> PixelFormatMeta("16bppGray", 16, isFloat = false, isHdr = false, hasAlpha = false)
                0x1F -> PixelFormatMeta("64bppCMYK", 16, isFloat = false, isHdr = false, hasAlpha = false)
                0x2D -> PixelFormatMeta("80bppCMYKAlpha", 16, isFloat = false, isHdr = false, hasAlpha = true)
                0x0C -> PixelFormatMeta("24bppBGR", 8, isFloat = false, isHdr = false, hasAlpha = false)
                0x0D -> PixelFormatMeta("24bppRGB", 8, isFloat = false, isHdr = false, hasAlpha = false)
                0x0E -> PixelFormatMeta("32bppBGR", 8, isFloat = false, isHdr = false, hasAlpha = false)
                0x0F -> PixelFormatMeta("32bppBGRA", 8, isFloat = false, isHdr = false, hasAlpha = true)
                0x10 -> PixelFormatMeta("32bppPBGRA", 8, isFloat = false, isHdr = false, hasAlpha = true)
                0x08 -> PixelFormatMeta("8bppGray", 8, isFloat = false, isHdr = false, hasAlpha = false)
                0x1C -> PixelFormatMeta("32bppCMYK", 8, isFloat = false, isHdr = false, hasAlpha = false)
                0x2C -> PixelFormatMeta("40bppCMYKAlpha", 8, isFloat = false, isHdr = false, hasAlpha = true)
                else -> PixelFormatMeta("JXR(0x${code.toString(16)})", 8, isFloat = false, isHdr = false, hasAlpha = false)
            }
        }
        return PixelFormatMeta("JXR", 8, isFloat = false, isHdr = false, hasAlpha = false)
    }

    private fun matchesBytes(buf: ByteArray, off: Int, pattern: ByteArray): Boolean {
        if (off < 0 || off + pattern.size > buf.size) return false
        for (i in pattern.indices) {
            if (buf[off + i] != pattern[i]) return false
        }
        return true
    }

    private fun readIntValue(b: ByteArray, type: Int, count: Int, fieldOff: Int): Int {
        if (count <= 0) return 0
        return when (type) {
            1 -> b[fieldOff].toInt() and 0xFF // BYTE
            3 -> u16le(b, fieldOff)           // SHORT
            4 -> u32le(b, fieldOff)           // LONG
            else -> u32le(b, fieldOff)
        }
    }

    private fun readAscii(b: ByteArray, type: Int, count: Int, fieldOff: Int): String? {
        if (type != 2 || count <= 0 || count > 4096) return null
        val start = if (count <= 4) fieldOff else u32le(b, fieldOff)
        if (start < 0 || start + count > b.size) return null
        var len = count
        while (len > 0 && b[start + len - 1] == 0.toByte()) len--
        if (len <= 0) return null
        return String(b, start, len, Charsets.UTF_8).trim().ifEmpty { null }
    }

    private fun u16le(b: ByteArray, off: Int): Int =
        (b[off].toInt() and 0xFF) or ((b[off + 1].toInt() and 0xFF) shl 8)

    private fun u32le(b: ByteArray, off: Int): Int =
        (b[off].toInt() and 0xFF) or
            ((b[off + 1].toInt() and 0xFF) shl 8) or
            ((b[off + 2].toInt() and 0xFF) shl 16) or
            ((b[off + 3].toInt() and 0xFF) shl 24)
}
