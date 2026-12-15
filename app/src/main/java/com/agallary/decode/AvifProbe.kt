package com.agallary.decode

/**
 * 极简 AVIF 容器探测：读取 `av1C` 配置记录（档次/等级/位深/色度）与 `auxl`（Alpha 辅助图）。
 *
 * 设计要点（性能相关）：
 * · AVIF 的 meta 盒（含 av1C/auxl）紧跟 ftyp，实际几乎都在文件最前面；
 *   因此先在**前 128KB** 里找，找不到才退回全文件扫描。
 *   原实现每次都对整块数组做二次全量扫描，35MB 的图光探测就要上百毫秒。
 * · 探测结果由调用方解析一次后复用（解码、元数据、界面共用同一份），
 *   避免同一份数据被重复扫描三遍。
 */
object AvifProbe {

    private val PIXI = byteArrayOf(0x70, 0x69, 0x78, 0x69) // 'pixi'
    private val AV1C = byteArrayOf(0x61, 0x76, 0x31, 0x43) // 'av1C'
    private val AUXL = byteArrayOf(0x61, 0x75, 0x78, 0x6C) // 'auxl'
    private val COLR = byteArrayOf(0x63, 0x6F, 0x6C, 0x72) // 'colr'
    private val CLLI = byteArrayOf(0x63, 0x6C, 0x6C, 0x69) // 'clli'

    /** 优先扫描的头部长度 */
    private const val HEAD_SCAN = 128 * 1024

    data class ColorInfo(
        val primaries: Int = 2,
        val transfer: Int = 2,
        val matrix: Int = 2,
        val fullRange: Boolean = true,
        val maxCll: Int = 0,
        val maxFall: Int = 0,
        val hasIcc: Boolean = false,
        val hasNclx: Boolean = false
    ) {
        val isPq: Boolean get() = transfer == 16
        val isHlg: Boolean get() = transfer == 18
        val isHdr: Boolean get() = isPq || isHlg
        val isWideGamut: Boolean get() = primaries == 9 || primaries == 11 || primaries == 12 || isPq || isHlg
    }

    /** 容器层面的关键信息（全部只读头部，几毫秒） */
    data class ContainerInfo(
        val width: Int,
        val height: Int,
        val av1: Av1Config?,
        /** 是否为分块（grid）派生图：平台解码器普遍不支持 */
        val grid: Boolean,
        val color: ColorInfo? = null,
        /** 复用已解析的 av01 单帧结构，避免解码前二次解析 meta 盒 */
        val parsedItem: AvifItemExtractor.Result? = null
    ) {
        val pixels: Long get() = width.toLong() * height.toLong()
        val maxEdge: Int get() = maxOf(width, height)
    }

    /**
     * 一次扫描得到"做判断需要的一切"：尺寸、位深/色度/档次/Alpha、是否分块。
     * 尺寸来自 `ispe`（图像空间范围），取头部扫描范围内**面积最大**的那个：
     * · 普通图：通常是主图（缩略图更小）
     * · grid 图：网格画布比单块大，也能取对
     */
    fun inspect(bytes: ByteArray): ContainerInfo {
        val av1 = av1Config(bytes)
        var (w, h) = spatialMaxArea(bytes)
        var color = colorInfo(bytes)
        if (w <= 0 || h <= 0) {
            val track = runCatching { AvifTrackParser.parse(bytes) }.getOrNull()
            if (track != null && track.width > 0 && track.height > 0) {
                val swapped = track.rotationDegrees % 180 != 0
                w = if (swapped) track.height else track.width
                h = if (swapped) track.width else track.height
                if (color == null) color = track.color
            }
        }
        return ContainerInfo(
            width = w,
            height = h,
            av1 = av1,
            grid = find(bytes, GRID) != null,
            color = color
        )
    }

    /**
     * 结构化探测：先用 [AvifItemExtractor] 一次性把 meta 解析出来，失败再退回字节扫描。
     *
     * 为什么值得单独做一条：旧实现为了拿"尺寸 + 位深/色度 + 是否 grid"，
     * 要在头部 128~256KB 上反复扫三遍（av1C、ispe、grid），大图上实测要 ~140ms，
     * 而它刚好压在"读取 → 解码"中间，是纯等待。结构化解析只需定位 meta 盒后顺着盒子走一遍，
     * 8K 图实测 1~3ms。
     *
     * grid 图在 AvifItemExtractor 里会抛异常，正好退回旧扫描（那里才认得 grid）。
     */
    fun inspectFast(bytes: ByteArray): ContainerInfo {
        val parsed = runCatching { AvifItemExtractor.parse(bytes) }.getOrNull()
        if (parsed != null) {
            val item = parsed.primary
            val av1 = item.av1c?.let { av1ConfigFromRecord(it, parsed.alpha != null) }
                ?: av1Config(bytes)
            return ContainerInfo(item.width, item.height, av1, grid = false, color = colorInfo(bytes), parsedItem = parsed)
        }
        return inspect(bytes)
    }

    /** 直接解析 av1C 记录（AV1CodecConfigurationRecord），不用再去文件里搜 */
    fun av1ConfigFromRecord(record: ByteArray, hasAlpha: Boolean): Av1Config? {
        if (record.size < 3) return null
        val p1 = record[1].toInt() and 0xFF
        val p2 = record[2].toInt() and 0xFF
        val profile = (p1 shr 5) and 0x07
        val levelIndex = p1 and 0x1F
        val highBitDepth = (p2 shr 6) and 0x01
        val twelveBit = (p2 shr 5) and 0x01
        val monochrome = (p2 shr 4) and 0x01
        val subX = (p2 shr 3) and 0x01
        val subY = (p2 shr 2) and 0x01
        val depth = when {
            twelveBit == 1 -> 12
            highBitDepth == 1 -> 10
            else -> 8
        }
        val chroma = when {
            subX == 0 && subY == 0 -> "4:4:4"
            subX == 1 && subY == 0 -> "4:2:2"
            else -> "4:2:0"
        }
        return Av1Config(profile, levelIndex, depth, chroma, monochrome == 1, hasAlpha)
    }

    private val ISPE = byteArrayOf(0x69, 0x73, 0x70, 0x65) // 'ispe'
    private val GRID = byteArrayOf(0x67, 0x72, 0x69, 0x64) // 'grid'

    /** 在头部范围内找所有 ispe，取面积最大的那个宽高；头部未找到时再退回全文件扫描（兼容 meta 位于 mdat 后的文件） */
    private fun spatialMaxArea(bytes: ByteArray): Pair<Int, Int> {
        fun scanRange(from: Int, to: Int): Pair<Int, Int> {
            var bestW = 0
            var bestH = 0
            var bestArea = 0L
            var i = maxOf(0, from)
            val end = minOf(to, bytes.size)
            while (i + 16 <= end) {
                if (bytes[i] == ISPE[0] && bytes[i + 1] == ISPE[1] &&
                    bytes[i + 2] == ISPE[2] && bytes[i + 3] == ISPE[3]
                ) {
                    // ispe: size(4) 'ispe'(4) version+flags(4) width(4) height(4)
                    val w = readU32(bytes, i + 8)
                    val h = readU32(bytes, i + 12)
                    if (w in 1..65535 && h in 1..65535) {
                        val area = w.toLong() * h
                        if (area > bestArea) {
                            bestArea = area
                            bestW = w
                            bestH = h
                        }
                    }
                }
                i++
            }
            return bestW to bestH
        }
        val headLimit = minOf(bytes.size, 256 * 1024)
        val headHit = scanRange(0, headLimit)
        if (headHit.first > 0 && headHit.second > 0) return headHit
        if (headLimit < bytes.size) {
            return scanRange(maxOf(0, headLimit - 16), bytes.size)
        }
        return 0 to 0
    }

    /** AVIF/AV1 的编码配置摘要 */
    data class Av1Config(
        val profile: Int,
        val levelIndex: Int,
        val bitDepth: Int,
        val chroma: String,
        val monochrome: Boolean,
        val hasAlpha: Boolean
    ) {
        val profileName: String
            get() = when (profile) {
                0 -> "Main（基线档）"
                1 -> "High（进阶档）"
                2 -> "Professional（专业档）"
                else -> "未知($profile)"
            }

        /** 是否超出 AVIF Baseline 常见范围（>10bit 或 High/Professional 档次） */
        val isAdvanced: Boolean
            get() = profile >= 1 || bitDepth > 10
    }

    fun av1Config(bytes: ByteArray): Av1Config? {
        val i = find(bytes, AV1C) ?: return null
        if (i + 6 >= bytes.size) return null
        val p1 = bytes[i + 5].toInt() and 0xFF
        val p2 = bytes[i + 6].toInt() and 0xFF
        val profile = (p1 shr 5) and 0x07
        val levelIndex = p1 and 0x1F
        val highBitDepth = (p2 shr 6) and 0x01
        val twelveBit = (p2 shr 5) and 0x01
        val monochrome = (p2 shr 4) and 0x01
        val subX = (p2 shr 3) and 0x01
        val subY = (p2 shr 2) and 0x01
        val depth = when {
            twelveBit == 1 -> 12
            highBitDepth == 1 -> 10
            else -> 8
        }
        val chroma = if (subX == 0 && subY == 0) {
            "4:4:4"
        } else if (subX == 1 && subY == 0) {
            "4:2:2"
        } else {
            "4:2:0"
        }
        return Av1Config(
            profile = profile,
            levelIndex = levelIndex,
            bitDepth = depth,
            chroma = chroma,
            monochrome = monochrome == 1,
            hasAlpha = find(bytes, AUXL) != null
        )
    }

    fun pixelBitDepth(bytes: ByteArray): Int? {
        // 优先用 av1C 的权威位深；读不到再退回 pixi
        av1Config(bytes)?.let { return it.bitDepth }
        if (bytes.size < 32) return null
        val limit = minOf(bytes.size, HEAD_SCAN) - 10
        fun scanFrom(from: Int, to: Int): Int? {
            var i = maxOf(4, from)
            while (i < to) {
                if (bytes[i] == PIXI[0] && bytes[i + 1] == PIXI[1] &&
                    bytes[i + 2] == PIXI[2] && bytes[i + 3] == PIXI[3]
                ) {
                    val boxSize = readU32Long(bytes, i - 4)
                    if (boxSize in 13L..(bytes.size - (i - 4)).toLong()) {
                        val channels = bytes[i + 8].toInt() and 0xFF
                        if (channels in 1..8 && i + 8 + channels < bytes.size) {
                            var bits = 0
                            for (c in 0 until channels) {
                                val b = bytes[i + 9 + c].toInt() and 0xFF
                                if (b > bits) bits = b
                            }
                            if (bits in 1..16) return bits
                        }
                    }
                }
                i++
            }
            return null
        }
        return scanFrom(4, limit) ?: scanFrom(limit, bytes.size - 10)
    }

    /** 先扫头部，找不到再全量扫描 */
    private fun find(haystack: ByteArray, needle: ByteArray): Int? {
        val headEnd = minOf(haystack.size, HEAD_SCAN + needle.size)
        return indexOf(haystack, needle, 0, headEnd) ?: indexOf(haystack, needle, 0, haystack.size)
    }

    private fun indexOf(haystack: ByteArray, needle: ByteArray, from: Int, to: Int): Int? {
        val last = minOf(to, haystack.size) - needle.size
        var i = from
        while (i <= last) {
            if (haystack[i] == needle[0]) {
                var k = 1
                while (k < needle.size && haystack[i + k] == needle[k]) k++
                if (k == needle.size) return i
            }
            i++
        }
        return null
    }

    fun colorInfo(bytes: ByteArray): ColorInfo? {
        if (bytes.size < 20) return null
        val headLimit = minOf(bytes.size, HEAD_SCAN)
        return scanColorRange(bytes, 4, headLimit)
            ?: if (headLimit < bytes.size) scanColorRange(bytes, headLimit, bytes.size) else null
    }

    private fun scanColorRange(bytes: ByteArray, from: Int, to: Int): ColorInfo? {
        // CICP 规范：2 表示 Unspecified（0 是 MC_IDENTITY/GBR，绝不能当未初始化默认值！）
        var primaries = 2
        var transfer = 2
        var matrix = 2
        var fullRange = true
        var maxCll = 0
        var maxFall = 0
        var hasIcc = false
        var hasNclx = false
        var foundAny = false

        var p = maxOf(4, from)
        val end = minOf(to, bytes.size)
        while (p + 8 <= end) {
            if (bytes[p] == COLR[0] && bytes[p + 1] == COLR[1] &&
                bytes[p + 2] == COLR[2] && bytes[p + 3] == COLR[3]
            ) {
                val boxSize = readU32Long(bytes, p - 4)
                val maxBox = (bytes.size - (p - 4)).toLong()
                if (boxSize in 12L..maxBox) {
                    val boxEnd = (p - 4) + boxSize.toInt()
                    val ctype = String(bytes, p + 4, 4, Charsets.US_ASCII)
                    if ((ctype == "nclx" || ctype == "nclc") && p + 14 <= boxEnd) {
                        val pr = readU16(bytes, p + 8)
                        val tr = readU16(bytes, p + 10)
                        val mx = readU16(bytes, p + 12)
                        val fr = p + 14 < boxEnd && (bytes[p + 14].toInt() and 0x80) != 0
                        if (pr in 0..255 && tr in 0..255 && mx in 0..255) {
                            if (!hasNclx || tr == 16 || tr == 18) {
                                primaries = pr
                                transfer = tr
                                matrix = mx
                                fullRange = fr
                                hasNclx = true
                            }
                            foundAny = true
                        }
                    } else if (ctype == "prof" || ctype == "rICC") {
                        hasIcc = true
                        foundAny = true
                    }
                }
            } else if (bytes[p] == CLLI[0] && bytes[p + 1] == CLLI[1] &&
                bytes[p + 2] == CLLI[2] && bytes[p + 3] == CLLI[3]
            ) {
                val boxSize = readU32Long(bytes, p - 4)
                if (boxSize == 12L && p + 8 <= bytes.size) {
                    maxCll = readU16(bytes, p + 4)
                    maxFall = readU16(bytes, p + 6)
                    foundAny = true
                }
            }
            p++
        }
        return if (foundAny) {
            ColorInfo(primaries, transfer, matrix, fullRange, maxCll, maxFall, hasIcc, hasNclx)
        } else null
    }

    private fun readU16(b: ByteArray, off: Int): Int {
        if (off < 0 || off + 2 > b.size) return 0
        return ((b[off].toInt() and 0xFF) shl 8) or (b[off + 1].toInt() and 0xFF)
    }

    private fun readU32(b: ByteArray, off: Int): Int {
        if (off < 0 || off + 4 > b.size) return -1
        return ((b[off].toInt() and 0xFF) shl 24) or
            ((b[off + 1].toInt() and 0xFF) shl 16) or
            ((b[off + 2].toInt() and 0xFF) shl 8) or
            (b[off + 3].toInt() and 0xFF)
    }

    private fun readU32Long(b: ByteArray, off: Int): Long {
        if (off < 0 || off + 4 > b.size) return -1L
        return ((b[off].toLong() and 0xFF) shl 24) or
            ((b[off + 1].toLong() and 0xFF) shl 16) or
            ((b[off + 2].toLong() and 0xFF) shl 8) or
            (b[off + 3].toLong() and 0xFF)
    }
}
