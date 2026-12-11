package com.agallary.meta

import android.content.Context
import android.net.Uri
import android.os.ParcelFileDescriptor
import java.io.File
import java.io.FileInputStream
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * 零全文件堆读取的流式 RAW / TIFF / CR3 / RAF EXIF 解析器：
 *
 * 仅按结构偏移读取数 KB 的 IFD / box 目录，彻底避免把 15–80MB RAW 文件读入 Java 堆，同时完整覆盖：
 * - **Canon CR3 (`ftypcrx `)**：`moov/uuid(85c0b687820f11e08111f4ce462b6a48)` 内的 `CMT1` (IFD0)、`CMT2` (ExifIFD)、`CMT4` (GPSIFD)；
 * - **Fujifilm RAF (`FUJIFILMCCD-RAW `)**：头偏移 `84..91` 指向的内嵌 JPEG APP1 `Exif\0\0`；
 * - **TIFF 系 RAW**：DNG / CR2 / NEF / ARW / PEF（magic 42）、Olympus ORF（`IIRO`/`IIRS`/`MMOR`）、
 *   Panasonic RW2（`IIU\0` magic `0x55` + tag `0x0017` ISO + tag `0x002E` 内嵌 JPEG EXIF 补全）。
 */
internal object RawExifParser {

    private val CR3_CANON_META_UUID = byteArrayOf(
        0x85.toByte(), 0xC0.toByte(), 0xB6.toByte(), 0x87.toByte(),
        0x82.toByte(), 0x0F, 0x11, 0xE0.toByte(),
        0x81.toByte(), 0x11, 0xF4.toByte(), 0xCE.toByte(),
        0x46, 0x2B, 0x6A, 0x48
    )
    private val EXIF_HEADER = byteArrayOf('E'.code.toByte(), 'x'.code.toByte(), 'i'.code.toByte(), 'f'.code.toByte(), 0, 0)

    internal interface RandomSource {
        val size: Long
        fun readRange(offset: Long, length: Int): ByteArray?
    }

    internal class ByteArraySource(private val data: ByteArray) : RandomSource {
        override val size: Long = data.size.toLong()
        override fun readRange(offset: Long, length: Int): ByteArray? {
            if (offset < 0L || length <= 0 || offset >= size) return null
            val s = offset.toInt()
            val e = minOf(size, offset + length).toInt()
            return if (e > s) data.copyOfRange(s, e) else null
        }
    }

    internal class FileChannelSource(
        private val ch: FileChannel,
        override val size: Long = ch.size()
    ) : RandomSource {
        override fun readRange(offset: Long, length: Int): ByteArray? {
            if (offset < 0L || length <= 0 || offset >= size) return null
            val want = minOf(length.toLong(), size - offset).toInt()
            if (want <= 0) return null
            val buf = ByteArray(want)
            val bb = ByteBuffer.wrap(buf)
            var pos = offset
            while (bb.hasRemaining()) {
                val n = ch.read(bb, pos)
                if (n <= 0) break
                pos += n
            }
            val got = bb.position()
            return when {
                got <= 0 -> null
                got == want -> buf
                else -> buf.copyOf(got)
            }
        }
    }

    fun parse(file: File): TiffData? = runCatching {
        if (!file.isFile || file.length() < 16L) return null
        RandomAccessFile(file, "r").use { raf ->
            raf.channel.use { ch -> parse(FileChannelSource(ch, ch.size())) }
        }
    }.getOrNull()

    fun parse(channel: FileChannel, size: Long = channel.size()): TiffData? = runCatching {
        parse(FileChannelSource(channel, size))
    }.getOrNull()

    fun parse(bytes: ByteArray): TiffData? = runCatching {
        if (bytes.size < 16) return null
        parse(ByteArraySource(bytes))
    }.getOrNull()

    fun parse(context: Context, uri: Uri): TiffData? = runCatching {
        val pfd = openReadPfd(context, uri) ?: return null
        pfd.use { descriptor ->
            FileInputStream(descriptor.fileDescriptor).channel.use { ch ->
                val sz = ch.size()
                if (sz < 16L) null else parse(FileChannelSource(ch, sz))
            }
        }
    }.getOrNull()

    internal fun parse(source: RandomSource): TiffData? {
        if (source.size < 16L) return null
        val head = source.readRange(0L, minOf(96L, source.size).toInt()) ?: return null
        if (head.size < 16) return null

        // 1. Canon CR3: ISO-BMFF ftyp "crx "
        if (ascii(head, 4, 4) == "ftyp" && ascii(head, 8, 4).equals("crx ", ignoreCase = true)) {
            return parseCr3(source)
        }
        // 2. Fujifilm RAF: "FUJIFILMCCD-RAW "，84..91 为内嵌 JPEG 偏移与长度
        if (head.size >= 92 && ascii(head, 0, 15) == "FUJIFILMCCD-RAW") {
            return parseRaf(source, head)
        }
        // 3. TIFF 系 RAW（DNG / CR2 / NEF / ARW / PEF / ORF / RW2）
        if (isSupportedTiffHeader(head, 0)) {
            return parseTiffStream(source, baseOffset = 0L, mode = RootMode.IFD0)
        }
        // 4. JPEG（用于嵌套调用或常规图兜底）
        if ((head[0].toInt() and 0xFF) == 0xFF && (head[1].toInt() and 0xFF) == 0xD8) {
            return parseJpegExifAt(source, 0L, minOf(source.size, 256L * 1024L))
        }
        return null
    }

    /** Canon CR3：遍历顶层 box → moov → Canon meta uuid → CMT1 (IFD0) / CMT2 (ExifIFD) / CMT4 (GPSIFD) */
    private fun parseCr3(source: RandomSource): TiffData? {
        var off = 0L
        var steps = 0
        while (off + 8L <= source.size && steps < 64) {
            steps++
            val hdr = source.readRange(off, minOf(16L, source.size - off).toInt()) ?: break
            if (hdr.size < 8) break
            var sz = u32Be(hdr, 0)
            val bt = ascii(hdr, 4, 4)
            var hLen = 8
            if (sz == 1L && hdr.size >= 16) {
                sz = u64Be(hdr, 8)
                hLen = 16
            } else if (sz == 0L) {
                sz = source.size - off
            }
            if (sz < hLen.toLong() || off + sz > source.size) break
            if (bt == "moov") {
                return parseCr3Moov(source, off + hLen, off + sz)
            }
            off += sz
        }
        return null
    }

    private fun parseCr3Moov(source: RandomSource, start: Long, end: Long): TiffData? {
        var off = start
        var steps = 0
        while (off + 24L <= end && steps < 64) {
            steps++
            val hdr = source.readRange(off, minOf(32L, end - off).toInt()) ?: break
            if (hdr.size < 8) break
            var sz = u32Be(hdr, 0)
            val bt = ascii(hdr, 4, 4)
            var hLen = 8
            if (sz == 1L && hdr.size >= 16) {
                sz = u64Be(hdr, 8)
                hLen = 16
            } else if (sz == 0L) {
                sz = end - off
            }
            if (sz < hLen.toLong() || off + sz > end) break
            if (bt == "uuid" && hdr.size >= hLen + 16 && matchesBytes(hdr, hLen, CR3_CANON_META_UUID)) {
                return parseCr3CanonMetaUuid(source, off + hLen + 16L, off + sz)
            }
            off += sz
        }
        return null
    }

    private fun parseCr3CanonMetaUuid(source: RandomSource, start: Long, end: Long): TiffData? {
        var cmt1: TiffData? = null
        var cmt2: TiffData? = null
        var cmt4: TiffData? = null
        var off = start
        var steps = 0
        while (off + 8L <= end && steps < 64) {
            steps++
            val hdr = source.readRange(off, minOf(16L, end - off).toInt()) ?: break
            if (hdr.size < 8) break
            var sz = u32Be(hdr, 0)
            val bt = ascii(hdr, 4, 4)
            var hLen = 8
            if (sz == 1L && hdr.size >= 16) {
                sz = u64Be(hdr, 8)
                hLen = 16
            } else if (sz == 0L) {
                sz = end - off
            }
            if (sz < hLen.toLong() || off + sz > end) break
            val payloadStart = off + hLen
            val payloadLen = (sz - hLen).coerceAtMost(256L * 1024L).toInt()
            if (payloadLen >= 12) {
                when (bt) {
                    "CMT1" -> {
                        val b = source.readRange(payloadStart, payloadLen)
                        if (b != null) cmt1 = parseTiffStream(ByteArraySource(b), 0L, RootMode.IFD0)
                    }
                    "CMT2" -> {
                        val b = source.readRange(payloadStart, payloadLen)
                        if (b != null) cmt2 = parseTiffStream(ByteArraySource(b), 0L, RootMode.EXIF_IFD)
                    }
                    "CMT4" -> {
                        val b = source.readRange(payloadStart, payloadLen)
                        if (b != null) cmt4 = parseTiffStream(ByteArraySource(b), 0L, RootMode.GPS_IFD)
                    }
                }
            }
            off += sz
        }
        val merged = (cmt1 ?: TiffData()).merge(cmt2).merge(cmt4)
        return merged.takeIf { !it.isEmpty || it.orientation in 1..8 }
    }

    /** Fujifilm RAF：读取偏移 84..91 指向的内嵌 JPEG 中的 APP1 Exif */
    private fun parseRaf(source: RandomSource, head: ByteArray): TiffData? {
        val jpegOff = u32Be(head, 84)
        val jpegLen = u32Be(head, 88)
        if (jpegOff < 92L || jpegLen < 64L || jpegOff + jpegLen > source.size) return null
        return parseJpegExifAt(source, jpegOff, minOf(jpegLen, 196L * 1024L))
    }

    private fun parseJpegExifAt(source: RandomSource, jpegOff: Long, maxScan: Long): TiffData? {
        val slice = source.readRange(jpegOff, maxScan.toInt()) ?: return null
        val idx = indexOfBytes(slice, EXIF_HEADER)
        if (idx < 0 || idx + 14 > slice.size) return null
        val tiffBytes = slice.copyOfRange(idx + 6, slice.size)
        return parseTiffStream(ByteArraySource(tiffBytes), 0L, RootMode.IFD0)
    }

    private enum class RootMode { IFD0, EXIF_IFD, GPS_IFD }

    private fun parseTiffStream(source: RandomSource, baseOffset: Long, mode: RootMode): TiffData? {
        val hdr = source.readRange(baseOffset, 8) ?: return null
        if (hdr.size < 8) return null
        val little = when {
            hdr[0].toInt() == 0x49 && hdr[1].toInt() == 0x49 -> true
            hdr[0].toInt() == 0x4D && hdr[1].toInt() == 0x4D -> false
            else -> return null
        }
        val magic = u16(hdr, 2, little)
        if (!isSupportedTiffMagic(magic)) return null
        val rootIfdOff = u32(hdr, 4, little)
        if (rootIfdOff < 8L || baseOffset + rootIfdOff >= source.size) return null

        val r = StreamTiffReader(source, baseOffset, little)
        var make: String? = null
        var model: String? = null
        var software: String? = null
        var dateTime: String? = null
        var dateTimeOriginal: String? = null
        var dateTimeDigitized: String? = null
        var exposureTime: String? = null
        var fNumber: String? = null
        var iso: String? = null
        var panasonicIso: String? = null
        var rw2JpgOff: Long = -1L
        var rw2JpgLen: Long = 0L
        var focalLength: String? = null
        var focalLength35: String? = null
        var lensMake: String? = null
        var lensModel: String? = null
        var exposureBias: String? = null
        var whiteBalance: String? = null
        var meteringMode: String? = null
        var flash: String? = null
        var orientation = 0
        var exifIfd = 0L
        var gpsIfd = 0L
        val subIfds = ArrayList<Long>(4)

        fun readExifEntries(ifdOff: Long) {
            r.forEachEntry(ifdOff) { tag, type, count, valueOff ->
                when (tag) {
                    0x9003 -> if (dateTimeOriginal == null) dateTimeOriginal = r.ascii(type, count, valueOff)
                    0x9004 -> if (dateTimeDigitized == null) dateTimeDigitized = r.ascii(type, count, valueOff)
                    0x829A -> if (exposureTime == null) exposureTime = r.shutterText(type, valueOff)
                    0x829D -> if (fNumber == null) fNumber = r.fNumberText(type, valueOff)
                    0x8827, 0x8833, 0x8832 -> if (iso == null) {
                        val v = r.longValue(type, valueOff)
                        if (v in 1L..10_000_000L) iso = v.toString()
                    }
                    0x920A -> if (focalLength == null) focalLength = r.focalText(type, valueOff)
                    0xA405 -> if (focalLength35 == null) {
                        val v = r.longValue(type, valueOff)
                        if (v in 1L..10_000L) focalLength35 = v.toString()
                    }
                    0xA433 -> if (lensMake == null) lensMake = r.ascii(type, count, valueOff)
                    0xA434 -> if (lensModel == null) lensModel = r.ascii(type, count, valueOff)
                    0x9204 -> if (exposureBias == null) exposureBias = r.exposureBiasText(type, valueOff)
                    0xA403 -> if (whiteBalance == null) whiteBalance = formatWhiteBalance(r.longValue(type, valueOff).toInt())
                    0x9207 -> if (meteringMode == null) meteringMode = formatMeteringMode(r.longValue(type, valueOff).toInt())
                    0x9209 -> if (flash == null) flash = formatFlash(r.longValue(type, valueOff).toInt())
                }
            }
        }

        fun readGpsEntries(ifdOff: Long): Pair<Double?, Double?> {
            var latRef: String? = null
            var lonRef: String? = null
            var latArr: DoubleArray? = null
            var lonArr: DoubleArray? = null
            r.forEachEntry(ifdOff) { tag, type, count, valueOff ->
                when (tag) {
                    1 -> latRef = r.ascii(type, count, valueOff)
                    2 -> latArr = r.rationalTriple(type, count, valueOff)
                    3 -> lonRef = r.ascii(type, count, valueOff)
                    4 -> lonArr = r.rationalTriple(type, count, valueOff)
                }
            }
            val lat = latArr?.let { dms ->
                val v = dms[0] + dms[1] / 60.0 + dms[2] / 3600.0
                if (latRef.equals("S", true)) -v else v
            }
            val lon = lonArr?.let { dms ->
                val v = dms[0] + dms[1] / 60.0 + dms[2] / 3600.0
                if (lonRef.equals("W", true)) -v else v
            }
            return lat to lon
        }

        var lat: Double? = null
        var lon: Double? = null

        when (mode) {
            RootMode.IFD0 -> {
                r.forEachEntry(rootIfdOff) { tag, type, count, valueOff ->
                    when (tag) {
                        0x010F -> make = r.ascii(type, count, valueOff)
                        0x0110 -> model = r.ascii(type, count, valueOff)
                        0x0112 -> {
                            val o = r.longValue(type, valueOff).toInt()
                            if (o in 1..8) orientation = o
                        }
                        0x0131 -> software = r.ascii(type, count, valueOff)
                        0x0132 -> dateTime = r.ascii(type, count, valueOff)
                        0x8769 -> exifIfd = r.longValue(type, valueOff)
                        0x8825 -> gpsIfd = r.longValue(type, valueOff)
                        0x014A -> {
                            val cnt = count.coerceAtMost(8L).toInt()
                            for (i in 0 until cnt) {
                                val sub = r.u32At(valueOff + i * 4L)
                                if (sub > 0L) subIfds.add(sub)
                            }
                        }
                        // Panasonic RW2 专属：tag 0x0017 = ISO，tag 0x002E = JpgFromRaw（含完整 EXIF）
                        0x0017 -> if (magic == 0x0055) {
                            val v = r.longValue(type, valueOff)
                            if (v in 1L..10_000_000L) panasonicIso = v.toString()
                        }
                        0x002E -> if (magic == 0x0055 && count > 64L) {
                            rw2JpgOff = valueOff
                            rw2JpgLen = count
                        }
                    }
                }
                if (exifIfd > 0L) readExifEntries(exifIfd)
                if (gpsIfd > 0L) {
                    val g = readGpsEntries(gpsIfd)
                    lat = g.first
                    lon = g.second
                }
                // 部分 DNG/NEF 把部分标签放在 SubIFD 里，仅当主 IFD 未拿到时补充
                if (exposureTime == null || fNumber == null || iso == null) {
                    for (sub in subIfds) {
                        readExifEntries(sub)
                    }
                }
            }
            RootMode.EXIF_IFD -> readExifEntries(rootIfdOff)
            RootMode.GPS_IFD -> {
                val g = readGpsEntries(rootIfdOff)
                lat = g.first
                lon = g.second
            }
        }

        val resolvedLens = when {
            !lensModel.isNullOrBlank() -> lensModel!!.trim()
            !lensMake.isNullOrBlank() -> lensMake!!.trim()
            else -> null
        }

        var result = TiffData(
            make = make?.trim()?.takeIf { it.isNotEmpty() },
            model = model?.trim()?.takeIf { it.isNotEmpty() },
            software = software?.trim()?.takeIf { it.isNotEmpty() },
            dateTime = dateTime?.trim()?.takeIf { it.isNotEmpty() },
            dateTimeOriginal = (dateTimeOriginal ?: dateTimeDigitized)?.trim()?.takeIf { it.isNotEmpty() },
            exposureTime = exposureTime,
            fNumber = fNumber,
            iso = iso ?: panasonicIso,
            focalLength = focalLength,
            focalLength35 = focalLength35,
            lensModel = resolvedLens,
            latitude = lat,
            longitude = lon,
            exposureBias = exposureBias,
            whiteBalance = whiteBalance,
            meteringMode = meteringMode,
            flash = flash,
            orientation = orientation
        )

        // Panasonic RW2：从内嵌 JpgFromRaw (0x002E) 的 APP1 EXIF 补全任何缺失字段（如 ISO / 镜头 / 曝光补偿）
        if (rw2JpgOff > 0L && rw2JpgLen > 64L && baseOffset + rw2JpgOff + 64L <= source.size) {
            val embeddedExif = parseJpegExifAt(
                source,
                baseOffset + rw2JpgOff,
                minOf(rw2JpgLen, 96L * 1024L)
            )
            result = result.merge(embeddedExif)
        }

        return result.takeIf { !it.isEmpty || it.orientation in 1..8 }
    }

    private class StreamTiffReader(
        private val source: RandomSource,
        private val baseOffset: Long,
        private val little: Boolean
    ) {
        fun u32At(relOff: Long): Long {
            val b = source.readRange(baseOffset + relOff, 4) ?: return 0L
            return if (b.size >= 4) u32(b, 0, little) else 0L
        }

        fun forEachEntry(
            ifdRelOffset: Long,
            action: (tag: Int, type: Int, count: Long, valueRelOffset: Long) -> Unit
        ) {
            if (ifdRelOffset <= 0L || baseOffset + ifdRelOffset + 2L > source.size) return
            val cntBytes = source.readRange(baseOffset + ifdRelOffset, 2) ?: return
            if (cntBytes.size < 2) return
            val count = u16(cntBytes, 0, little)
            if (count <= 0 || count > 512) return

            val tableBytes = source.readRange(baseOffset + ifdRelOffset + 2L, count * 12) ?: return
            val actualCount = minOf(count, tableBytes.size / 12)
            for (i in 0 until actualCount) {
                val p = i * 12
                val tag = u16(tableBytes, p, little)
                val type = u16(tableBytes, p + 2, little)
                val n = u32(tableBytes, p + 4, little)
                val byteSize = typeSize(type).toLong() * n
                val valueRelOffset = if (byteSize in 1L..4L) {
                    ifdRelOffset + 2L + p + 8L
                } else {
                    u32(tableBytes, p + 8, little)
                }
                action(tag, type, n, valueRelOffset)
            }
        }

        fun ascii(type: Int, count: Long, valueRelOffset: Long): String? {
            if (type != 2 && type != 7) return null
            val len = count.coerceIn(0L, 512L).toInt()
            if (len <= 0) return null
            val b = source.readRange(baseOffset + valueRelOffset, len) ?: return null
            var end = 0
            while (end < b.size && b[end].toInt() != 0) end++
            return String(b, 0, end, Charsets.UTF_8).trim().takeIf { it.isNotEmpty() }
        }

        fun longValue(type: Int, valueRelOffset: Long): Long = when (type) {
            1, 6 -> source.readRange(baseOffset + valueRelOffset, 1)?.firstOrNull()?.let { it.toLong() and 0xFF } ?: 0L
            3 -> source.readRange(baseOffset + valueRelOffset, 2)?.takeIf { it.size >= 2 }?.let { u16(it, 0, little).toLong() } ?: 0L
            4 -> source.readRange(baseOffset + valueRelOffset, 4)?.takeIf { it.size >= 4 }?.let { u32(it, 0, little) } ?: 0L
            8 -> source.readRange(baseOffset + valueRelOffset, 2)?.takeIf { it.size >= 2 }?.let { u16(it, 0, little).toShort().toLong() } ?: 0L
            9 -> source.readRange(baseOffset + valueRelOffset, 4)?.takeIf { it.size >= 4 }?.let { s32(it, 0, little).toLong() } ?: 0L
            else -> 0L
        }

        fun shutterText(type: Int, valueRelOffset: Long): String? {
            val v = rationalDouble(type, valueRelOffset) ?: return null
            if (!v.isFinite() || v <= 0.0) return null
            return if (v < 0.995) {
                "1/${(1.0 / v).roundToInt().coerceAtLeast(1)}s"
            } else {
                String.format(Locale.US, "%.1fs", v)
            }
        }

        fun fNumberText(type: Int, valueRelOffset: Long): String? {
            val v = rationalDouble(type, valueRelOffset) ?: return null
            if (!v.isFinite() || v <= 0.0) return null
            return String.format(Locale.US, "%.1f", v)
        }

        fun focalText(type: Int, valueRelOffset: Long): String? {
            val v = rationalDouble(type, valueRelOffset) ?: return null
            if (!v.isFinite() || v <= 0.0) return null
            val rounded = v.roundToInt()
            return if (abs(v - rounded) < 0.05) rounded.toString() else String.format(Locale.US, "%.1f", v)
        }

        fun exposureBiasText(type: Int, valueRelOffset: Long): String? {
            val v = rationalDouble(type, valueRelOffset) ?: return null
            if (!v.isFinite() || abs(v) > 20.0) return null
            return formatExposureBiasValue(v)
        }

        fun rationalTriple(type: Int, count: Long, valueRelOffset: Long): DoubleArray? {
            if ((type != 5 && type != 10) || count < 3L) return null
            val b = source.readRange(baseOffset + valueRelOffset, 24) ?: return null
            if (b.size < 24) return null
            val out = DoubleArray(3)
            for (i in 0 until 3) {
                val num = u32(b, i * 8, little)
                val den = u32(b, i * 8 + 4, little)
                out[i] = if (den == 0L) 0.0 else num.toDouble() / den.toDouble()
            }
            return out
        }

        private fun rationalDouble(type: Int, valueRelOffset: Long): Double? {
            if (type != 5 && type != 10) return null
            val b = source.readRange(baseOffset + valueRelOffset, 8) ?: return null
            if (b.size < 8) return null
            return if (type == 10) {
                val num = s32(b, 0, little)
                val den = s32(b, 4, little)
                if (den == 0) null else num.toDouble() / den.toDouble()
            } else {
                val num = u32(b, 0, little)
                val den = u32(b, 4, little)
                if (den == 0L) null else num.toDouble() / den.toDouble()
            }
        }
    }

    internal fun formatExposureBiasValue(ev: Double): String {
        if (abs(ev) < 0.05) return "0 EV"
        val sign = if (ev > 0) "+" else ""
        return String.format(Locale.US, "%s%.1f EV", sign, ev)
    }

    internal fun formatWhiteBalance(code: Int): String? = when (code) {
        0 -> "自动"
        1 -> "手动"
        else -> null
    }

    internal fun formatMeteringMode(code: Int): String? = when (code) {
        1 -> "平均测光"
        2 -> "中央重点测光"
        3 -> "点测光"
        4 -> "多点测光"
        5 -> "评价测光"
        6 -> "局部测光"
        else -> null
    }

    internal fun formatFlash(code: Int): String? {
        if (code < 0) return null
        return if ((code and 1) != 0) "已闪光" else "未闪光"
    }

    private fun isSupportedTiffHeader(b: ByteArray, off: Int): Boolean {
        if (off + 8 > b.size) return false
        val little = when {
            b[off].toInt() == 0x49 && b[off + 1].toInt() == 0x49 -> true
            b[off].toInt() == 0x4D && b[off + 1].toInt() == 0x4D -> false
            else -> return false
        }
        return isSupportedTiffMagic(u16(b, off + 2, little))
    }

    private fun isSupportedTiffMagic(magic: Int): Boolean =
        magic == 42 || magic == 0x4F52 || magic == 0x524F || magic == 0x5352 || magic == 0x0055

    private fun typeSize(type: Int): Int = when (type) {
        1, 2, 6, 7 -> 1
        3, 8 -> 2
        4, 9, 11 -> 4
        5, 10, 12 -> 8
        else -> 0
    }

    private fun u16(b: ByteArray, off: Int, little: Boolean): Int =
        if (little) (b[off].toInt() and 0xFF) or ((b[off + 1].toInt() and 0xFF) shl 8)
        else ((b[off].toInt() and 0xFF) shl 8) or (b[off + 1].toInt() and 0xFF)

    private fun u32(b: ByteArray, off: Int, little: Boolean): Long = if (little) {
        (b[off].toLong() and 0xFF) or
            ((b[off + 1].toLong() and 0xFF) shl 8) or
            ((b[off + 2].toLong() and 0xFF) shl 16) or
            ((b[off + 3].toLong() and 0xFF) shl 24)
    } else {
        ((b[off].toLong() and 0xFF) shl 24) or
            ((b[off + 1].toLong() and 0xFF) shl 16) or
            ((b[off + 2].toLong() and 0xFF) shl 8) or
            (b[off + 3].toLong() and 0xFF)
    }

    private fun s32(b: ByteArray, off: Int, little: Boolean): Int = u32(b, off, little).toInt()

    private fun u32Be(b: ByteArray, off: Int): Long = u32(b, off, false)

    private fun u64Be(b: ByteArray, off: Int): Long =
        (u32Be(b, off) shl 32) or (u32Be(b, off + 4) and 0xFFFF_FFFFL)

    private fun ascii(b: ByteArray, off: Int, len: Int): String =
        if (off < 0 || off + len > b.size) "" else String(b, off, len, Charsets.US_ASCII)

    private fun matchesBytes(b: ByteArray, off: Int, target: ByteArray): Boolean {
        if (off < 0 || off + target.size > b.size) return false
        for (i in target.indices) if (b[off + i] != target[i]) return false
        return true
    }

    private fun indexOfBytes(haystack: ByteArray, needle: ByteArray): Int {
        val limit = haystack.size - needle.size
        var i = 0
        while (i <= limit) {
            if (haystack[i] == needle[0]) {
                var ok = true
                for (j in 1 until needle.size) {
                    if (haystack[i + j] != needle[j]) { ok = false; break }
                }
                if (ok) return i
            }
            i++
        }
        return -1
    }

    internal fun openReadPfd(context: Context, uri: Uri): ParcelFileDescriptor? = runCatching {
        if (uri.scheme == "file" && !uri.path.isNullOrBlank()) {
            ParcelFileDescriptor.open(File(uri.path!!), ParcelFileDescriptor.MODE_READ_ONLY)
        } else {
            context.contentResolver.openFileDescriptor(uri, "r")
        }
    }.getOrNull()
}
