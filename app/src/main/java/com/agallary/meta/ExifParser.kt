package com.agallary.meta

/**
 * AVIF 是 ISO-BMFF 容器，Exif 存在 meta/iinf 描述的 "Exif" 项里，再通过 iloc 定位。
 * 系统的 ExifInterface 对 AVIF 支持不完整，所以这里写一个最小可用的解析器兜底：
 *   ISO-BMFF 容器  →  找到 Exif 项的字节  →  按 TIFF 结构读标签
 *
 * 全部纯 Kotlin，无第三方依赖。任何异常都当作"读不到"处理，绝不抛给界面。
 */
internal object IsoBmffExif {

    /** 从完整的 AVIF 文件中取出 Exif 项的负载（已跳过 4 字节 tiff 偏移头） */
    fun findExifPayload(file: ByteArray): ByteArray? = runCatching { findExif(file) }.getOrNull()

    private fun findExif(file: ByteArray): ByteArray? {
        val meta = findBox(file, 0, file.size, "meta") ?: return null
        // meta 是 FullBox，前 4 字节是 version + flags
        val metaStart = meta.second + 4
        // box 内容区间 = 内容起点 ~ (内容起点 + 总长 - 8字节头)
        val metaEnd = meta.second + meta.first - 8
        if (metaStart >= metaEnd) return null

        // 1) 找出 item_id → "Exif"
        val exifItemId = findExifItemId(file, metaStart, metaEnd) ?: return null

        // 2) 用 iloc 定位该 item 的数据范围
        val range = findItemLocation(file, metaStart, metaEnd, exifItemId) ?: return null
        val start = range.first.toInt()
        val length = range.second.toInt()
        if (start < 0 || length <= 0 || start + length > file.size) return null

        val payload = file.copyOfRange(start, start + length)
        val tiff = trimToTiff(payload)
        return tiff.takeIf { it.size > 8 }
    }

    /**
     * Exif 项前面可能有 4 字节（或 6 字节 "Exif\0\0"）前缀，各家写法不一致。
     * 不猜偏移量，直接在前 32 字节里找 TIFF 魔数：
     *   "II*\0"（小端）或 "MM\0*"（大端）
     */
    private fun trimToTiff(payload: ByteArray): ByteArray {
        val maxScan = minOf(32, payload.size - 4)
        if (maxScan < 0) return payload
        for (i in 0..maxScan) {
            val b0 = payload[i].toInt() and 0xFF
            val b1 = payload[i + 1].toInt() and 0xFF
            val b2 = payload[i + 2].toInt() and 0xFF
            val b3 = payload[i + 3].toInt() and 0xFF
            val little = b0 == 0x49 && b1 == 0x49 && b2 == 0x2A && b3 == 0x00
            val big = b0 == 0x4D && b1 == 0x4D && b2 == 0x00 && b3 == 0x2A
            if (little || big) return payload.copyOfRange(i, payload.size)
        }
        return payload
    }

    /** 返回 (box总长, box内容起点) */
    private fun findBox(b: ByteArray, from: Int, to: Int, type: String): Pair<Int, Int>? {
        var p = from
        while (p + 8 <= to) {
            var size = readU32(b, p)
            val boxType = String(b, p + 4, 4, Charsets.US_ASCII)
            var header = 8
            if (size == 1L) {
                // 64 位长度
                if (p + 16 > to) return null
                size = readU64(b, p + 8)
                header = 16
            } else if (size == 0L) {
                size = (to - p).toLong()
            }
            if (size < header || p + size > to) {
                // 长度异常时直接停止，避免死循环
                if (boxType == type) return (to - p) to (p + header)
                return null
            }
            if (boxType == type) return size.toInt() to (p + header)
            p += size.toInt()
        }
        return null
    }

    /** 遍历 meta 下的子 box，在 iinf 里找 item_type == "Exif" 的 item_ID */
    private fun findExifItemId(b: ByteArray, from: Int, to: Int): Int? {
        var p = from
        while (p + 8 <= to) {
            val size = readU32(b, p).toInt()
            if (size < 8 || p + size > to) break
            val type = String(b, p + 4, 4, Charsets.US_ASCII)
            if (type == "iinf") {
                var q = p + 8
                val version = b[q].toInt() and 0xFF
                q += 4 // version + flags
                val entryCount = if (version == 0) {
                    val c = readU16(b, q); q += 2; c
                } else {
                    val c = readU32(b, q).toInt(); q += 4; c
                }
                var i = 0
                while (i < entryCount && q + 8 <= p + size) {
                    val infeSize = readU32(b, q).toInt()
                    if (infeSize < 8 || q + infeSize > p + size) break
                    val infeVersion = b[q + 8].toInt() and 0xFF
                    var r = q + 12 // size(4)+type(4)+version/flags(4)
                    val itemId = if (infeVersion >= 3) {
                        val v = readU32(b, r).toInt(); r += 4; v
                    } else {
                        val v = readU16(b, r); r += 2; v
                    }
                    r += 2 // protection index
                    val itemType = String(b, r, 4, Charsets.US_ASCII)
                    if (itemType == "Exif") return itemId
                    q += infeSize
                    i++
                }
            }
            p += size
        }
        return null
    }

    /** 从 iloc 读出指定 item 的 (offset, length) */
    private fun findItemLocation(b: ByteArray, from: Int, to: Int, itemId: Int): Pair<Long, Long>? {
        var p = from
        while (p + 8 <= to) {
            val size = readU32(b, p).toInt()
            if (size < 8 || p + size > to) break
            val type = String(b, p + 4, 4, Charsets.US_ASCII)
            if (type == "iloc") {
                var q = p + 8
                val version = b[q].toInt() and 0xFF
                q += 4
                val sizes = b[q].toInt() and 0xFF
                q += 1
                val offsetSize = (sizes shr 4) and 0x0F
                val lengthSize = sizes and 0x0F
                val sizes2 = b[q].toInt() and 0xFF
                q += 1
                val baseOffsetSize = (sizes2 shr 4) and 0x0F
                val indexSize = if (version >= 1) sizes2 and 0x0F else 0
                val itemCount = if (version < 2) {
                    val c = readU16(b, q); q += 2; c
                } else {
                    val c = readU32(b, q).toInt(); q += 4; c
                }
                var i = 0
                while (i < itemCount && q < p + size) {
                    val id = if (version < 2) {
                        val v = readU16(b, q); q += 2; v
                    } else {
                        val v = readU32(b, q).toInt(); q += 4; v
                    }
                    if (version >= 1) q += 2 // construction_method
                    q += 2 // data_reference_index
                    val baseOffset = readN(b, q, baseOffsetSize); q += baseOffsetSize
                    val extentCount = readU16(b, q); q += 2
                    var e = 0
                    while (e < extentCount && q < p + size) {
                        if (version >= 1 && indexSize > 0) q += indexSize
                        val extentOffset = readN(b, q, offsetSize); q += offsetSize
                        val extentLength = readN(b, q, lengthSize); q += lengthSize
                        if (id == itemId) {
                            return (baseOffset + extentOffset) to extentLength
                        }
                        e++
                    }
                    i++
                }
            }
            p += size
        }
        return null
    }

    /** 读取 n 字节大端整数（n 可能是 0/4/8） */
    private fun readN(b: ByteArray, off: Int, n: Int): Long {
        if (n <= 0) return 0L
        var v = 0L
        for (i in 0 until n) {
            if (off + i >= b.size) return v
            v = (v shl 8) or (b[off + i].toLong() and 0xFF)
        }
        return v
    }

    private fun readU16(b: ByteArray, off: Int): Int {
        if (off + 2 > b.size) return 0
        return ((b[off].toInt() and 0xFF) shl 8) or (b[off + 1].toInt() and 0xFF)
    }

    private fun readU32(b: ByteArray, off: Int): Long {
        if (off + 4 > b.size) return 0
        var v = 0L
        for (i in 0 until 4) v = (v shl 8) or (b[off + i].toLong() and 0xFF)
        return v
    }

    private fun readU64(b: ByteArray, off: Int): Long {
        if (off + 8 > b.size) return 0
        var v = 0L
        for (i in 0 until 8) v = (v shl 8) or (b[off + i].toLong() and 0xFF)
        return v
    }
}

/** 从 TIFF / RAW / EXIF 结构里读出来的拍摄信息 */
internal data class TiffData(
    val make: String? = null,
    val model: String? = null,
    val software: String? = null,
    val dateTime: String? = null,
    val dateTimeOriginal: String? = null,
    val exposureTime: String? = null,
    val fNumber: String? = null,
    val iso: String? = null,
    val focalLength: String? = null,
    val focalLength35: String? = null,
    val lensModel: String? = null,
    val latitude: Double? = null,
    val longitude: Double? = null,
    val exposureBias: String? = null,
    val whiteBalance: String? = null,
    val meteringMode: String? = null,
    val flash: String? = null,
    val orientation: Int = 0
) {
    val isEmpty: Boolean
        get() = listOf(
            make, model, software, dateTime, dateTimeOriginal, exposureTime,
            fNumber, iso, focalLength, focalLength35, lensModel,
            exposureBias, whiteBalance, meteringMode, flash,
            latitude?.toString(), longitude?.toString()
        ).all { it.isNullOrBlank() }

    fun populatedFieldCount(): Int = listOf(
        make, model, software, dateTime, dateTimeOriginal, exposureTime,
        fNumber, iso, focalLength, focalLength35, lensModel,
        exposureBias, whiteBalance, meteringMode, flash,
        latitude?.takeIf { it != 0.0 }?.toString(),
        longitude?.takeIf { it != 0.0 }?.toString()
    ).count { !it.isNullOrBlank() }

    /** 用备用解析结果补齐缺失字段，绝不覆盖已有非空字段 */
    fun merge(fallback: TiffData?): TiffData {
        if (fallback == null) return this
        return TiffData(
            make = make?.takeIf { it.isNotBlank() } ?: fallback.make?.takeIf { it.isNotBlank() },
            model = model?.takeIf { it.isNotBlank() } ?: fallback.model?.takeIf { it.isNotBlank() },
            software = software?.takeIf { it.isNotBlank() } ?: fallback.software?.takeIf { it.isNotBlank() },
            dateTime = dateTime?.takeIf { it.isNotBlank() } ?: fallback.dateTime?.takeIf { it.isNotBlank() },
            dateTimeOriginal = dateTimeOriginal?.takeIf { it.isNotBlank() } ?: fallback.dateTimeOriginal?.takeIf { it.isNotBlank() },
            exposureTime = exposureTime?.takeIf { it.isNotBlank() } ?: fallback.exposureTime?.takeIf { it.isNotBlank() },
            fNumber = fNumber?.takeIf { it.isNotBlank() } ?: fallback.fNumber?.takeIf { it.isNotBlank() },
            iso = iso?.takeIf { it.isNotBlank() } ?: fallback.iso?.takeIf { it.isNotBlank() },
            focalLength = focalLength?.takeIf { it.isNotBlank() } ?: fallback.focalLength?.takeIf { it.isNotBlank() },
            focalLength35 = focalLength35?.takeIf { it.isNotBlank() } ?: fallback.focalLength35?.takeIf { it.isNotBlank() },
            lensModel = lensModel?.takeIf { it.isNotBlank() } ?: fallback.lensModel?.takeIf { it.isNotBlank() },
            latitude = latitude?.takeIf { it != 0.0 } ?: fallback.latitude?.takeIf { it != 0.0 },
            longitude = longitude?.takeIf { it != 0.0 } ?: fallback.longitude?.takeIf { it != 0.0 },
            exposureBias = exposureBias?.takeIf { it.isNotBlank() } ?: fallback.exposureBias?.takeIf { it.isNotBlank() },
            whiteBalance = whiteBalance?.takeIf { it.isNotBlank() } ?: fallback.whiteBalance?.takeIf { it.isNotBlank() },
            meteringMode = meteringMode?.takeIf { it.isNotBlank() } ?: fallback.meteringMode?.takeIf { it.isNotBlank() },
            flash = flash?.takeIf { it.isNotBlank() } ?: fallback.flash?.takeIf { it.isNotBlank() },
            orientation = if (orientation in 1..8) orientation else fallback.orientation
        )
    }
}

/** 极简 TIFF/EXIF 读取器（只读本 App 需要的那十几个标签） */
internal object TiffReader {

    fun parse(tiff: ByteArray): TiffData? = runCatching { parseInternal(tiff) }.getOrNull()

    private fun parseInternal(t: ByteArray): TiffData? {
        if (t.size < 8) return null
        val little = when {
            t[0].toInt() == 0x49 && t[1].toInt() == 0x49 -> true
            t[0].toInt() == 0x4D && t[1].toInt() == 0x4D -> false
            else -> return null
        }
        val r = Reader(t, little)
        val ifd0 = r.u32(4)
        if (ifd0 <= 0 || ifd0 >= t.size) return null

        var make: String? = null
        var model: String? = null
        var software: String? = null
        var dateTime: String? = null
        var exifIfd = 0L
        var gpsIfd = 0L

        r.forEachEntry(ifd0) { tag, type, count, valueOffset, inlineValue ->
            when (tag) {
                0x010F -> make = r.ascii(type, count, valueOffset, inlineValue)
                0x0110 -> model = r.ascii(type, count, valueOffset, inlineValue)
                0x0131 -> software = r.ascii(type, count, valueOffset, inlineValue)
                0x0132 -> dateTime = r.ascii(type, count, valueOffset, inlineValue)
                0x8769 -> exifIfd = r.longValue(type, count, valueOffset, inlineValue)
                0x8825 -> gpsIfd = r.longValue(type, count, valueOffset, inlineValue)
            }
        }

        var dateTimeOriginal: String? = null
        var exposureTime: String? = null
        var fNumber: String? = null
        var iso: String? = null
        var focalLength: String? = null
        var focal35: String? = null
        var lensModel: String? = null

        if (exifIfd > 0) {
            r.forEachEntry(exifIfd) { tag, type, count, valueOffset, inlineValue ->
                when (tag) {
                    0x9003 -> dateTimeOriginal = r.ascii(type, count, valueOffset, inlineValue)
                    0x829A -> exposureTime = r.rationalText(type, count, valueOffset, inlineValue, true)
                    0x829D -> fNumber = r.rationalText(type, count, valueOffset, inlineValue, false)
                    0x8827 -> iso = r.longValue(type, count, valueOffset, inlineValue)
                        .takeIf { it > 0 }?.toString()
                    0x920A -> focalLength = r.rationalText(type, count, valueOffset, inlineValue, false)
                    0xA405 -> focal35 = r.longValue(type, count, valueOffset, inlineValue)
                        .takeIf { it > 0 }?.toString()
                    0xA434 -> lensModel = r.ascii(type, count, valueOffset, inlineValue)
                }
            }
        }

        var lat: Double? = null
        var lon: Double? = null
        if (gpsIfd > 0) {
            var latRef: String? = null
            var lonRef: String? = null
            var latArr: DoubleArray? = null
            var lonArr: DoubleArray? = null
            r.forEachEntry(gpsIfd) { tag, type, count, valueOffset, inlineValue ->
                when (tag) {
                    1 -> latRef = r.ascii(type, count, valueOffset, inlineValue)
                    2 -> latArr = r.rationalTriple(type, count, valueOffset, inlineValue)
                    3 -> lonRef = r.ascii(type, count, valueOffset, inlineValue)
                    4 -> lonArr = r.rationalTriple(type, count, valueOffset, inlineValue)
                }
            }
            lat = latArr?.let { dms ->
                val v = dms[0] + dms[1] / 60.0 + dms[2] / 3600.0
                if (latRef.equals("S", true)) -v else v
            }
            lon = lonArr?.let { dms ->
                val v = dms[0] + dms[1] / 60.0 + dms[2] / 3600.0
                if (lonRef.equals("W", true)) -v else v
            }
        }

        return TiffData(
            make = make?.trim()?.takeIf { it.isNotEmpty() },
            model = model?.trim()?.takeIf { it.isNotEmpty() },
            software = software?.trim()?.takeIf { it.isNotEmpty() },
            dateTime = dateTime?.trim()?.takeIf { it.isNotEmpty() },
            dateTimeOriginal = dateTimeOriginal?.trim()?.takeIf { it.isNotEmpty() },
            exposureTime = exposureTime,
            fNumber = fNumber,
            iso = iso,
            focalLength = focalLength,
            focalLength35 = focal35,
            lensModel = lensModel?.trim()?.takeIf { it.isNotEmpty() },
            latitude = lat,
            longitude = lon
        )
    }

    /** 小端/大端无关的字节读取器 */
    private class Reader(private val b: ByteArray, private val little: Boolean) {

        fun u16(off: Long): Int {
            val o = off.toInt()
            if (o < 0 || o + 2 > b.size) return 0
            return if (little) {
                (b[o].toInt() and 0xFF) or ((b[o + 1].toInt() and 0xFF) shl 8)
            } else {
                ((b[o].toInt() and 0xFF) shl 8) or (b[o + 1].toInt() and 0xFF)
            }
        }

        fun u32(off: Long): Long {
            val o = off.toInt()
            if (o < 0 || o + 4 > b.size) return 0
            var v = 0L
            if (little) {
                for (i in 3 downTo 0) v = (v shl 8) or (b[o + i].toLong() and 0xFF)
            } else {
                for (i in 0 until 4) v = (v shl 8) or (b[o + i].toLong() and 0xFF)
            }
            return v
        }

        private fun typeSize(type: Int): Int = when (type) {
            1, 2, 6, 7 -> 1
            3, 8 -> 2
            4, 9, 11 -> 4
            5, 10, 12 -> 8
            else -> 0
        }

        /**
         * 遍历一个 IFD。回调参数：tag、type、count、值的文件偏移、内联值原始偏移
         */
        fun forEachEntry(
            ifdOffset: Long,
            action: (tag: Int, type: Int, count: Long, valueOffset: Long, inlineOffset: Int) -> Unit
        ) {
            val count = u16(ifdOffset)
            if (count <= 0 || count > 512) return
            var entry = ifdOffset + 2
            for (i in 0 until count) {
                if (entry + 12 > b.size) return
                val tag = u16(entry)
                val type = u16(entry + 2)
                val n = u32(entry + 4)
                val size = typeSize(type).toLong() * n
                val inline = (entry + 8).toInt()
                val valueOffset = if (size <= 4) (entry + 8) else {
                    val p = u32(entry + 8)
                    if (p <= 0 || p >= b.size) entry + 8 else p
                }
                action(tag, type, n, valueOffset, inline)
                entry += 12
            }
        }

        fun ascii(type: Int, count: Long, valueOffset: Long, inlineOffset: Int): String? {
            if (type != 2 && type != 7) return null
            val len = count.toInt().coerceIn(0, 512)
            if (len <= 0) return null
            val off = valueOffset.toInt()
            if (off < 0 || off + len > b.size) return null
            var end = off
            while (end < off + len && b[end].toInt() != 0) end++
            return String(b, off, end - off, Charsets.UTF_8)
        }

        fun longValue(type: Int, count: Long, valueOffset: Long, inlineOffset: Int): Long = when (type) {
            3 -> u16(valueOffset).toLong()
            4 -> u32(valueOffset)
            else -> 0L
        }

        /** 有理数：快门显示成 1/250，光圈显示成 f/2.8 */
        fun rationalText(
            type: Int,
            count: Long,
            valueOffset: Long,
            inlineOffset: Int,
            isShutter: Boolean
        ): String? {
            if (type != 5 && type != 10) return null
            val num = u32(valueOffset)
            val den = u32(valueOffset + 4)
            if (den == 0L) return null
            val value = num.toDouble() / den.toDouble()
            return if (isShutter) {
                if (value in 0.0..0.99 && value > 0) "1/${Math.round(1 / value)}s"
                else String.format("%.1fs", value)
            } else {
                String.format("%.1f", value)
            }
        }

        fun rationalTriple(type: Int, count: Long, valueOffset: Long, inlineOffset: Int): DoubleArray? {
            if (type != 5 || count < 3) return null
            val out = DoubleArray(3)
            for (i in 0 until 3) {
                val num = u32(valueOffset + i * 8)
                val den = u32(valueOffset + i * 8 + 4)
                out[i] = if (den == 0L) 0.0 else num.toDouble() / den.toDouble()
            }
            return out
        }
    }
}
