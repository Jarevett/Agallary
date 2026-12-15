package com.agallary.decode

import java.nio.ByteBuffer

/**
 * HEIC/HEIF 容器的最小解析：只拿"能不能硬解、要不要软件解"必需的几项。
 *
 * 不解码像素，只顺着 ISO BMFF 的盒子走一遍：
 * · ftyp 里的 brand → 是否 HEVC 系、是否是图像序列（动图）
 * · ipco 里的 ispe → 尺寸
 * · ipco 里的 hvcC → 位深（判断 HDR）
 */
object HeifProbe {

    data class Info(
        val width: Int,
        val height: Int,
        /** 每通道位深：8 / 10 / 12（未知时给 8） */
        val bitDepth: Int,
        /** 是否是图像序列（动图） */
        val animated: Boolean,
        val brands: List<String>,
        val colorPrimaries: Int = 0,
        val transferCharacteristics: Int = 0,
        val matrixCoefficients: Int = 0,
        val fullRange: Boolean = false,
        val maxCll: Int = 0,
        val maxFall: Int = 0,
        val chromaFormat: Int = 0,
        val hasIccProfile: Boolean = false
    ) {
        val maxEdge: Int get() = maxOf(width, height)
        val isPq: Boolean get() = transferCharacteristics == 16
        val isHlg: Boolean get() = transferCharacteristics == 18
        val isHdr: Boolean get() = isPq || isHlg || bitDepth > 8
        val isWideGamut: Boolean get() = colorPrimaries == 9 || colorPrimaries == 11 || colorPrimaries == 12 || isPq || isHlg
    }

    private val HEVC_BRANDS = setOf("heic", "heix", "hevc", "hevx", "heim", "heis", "hevm", "hevs")
    /**
     * 只有 `msf1` 才是"图像序列"（动图）。
     * `hevc/hevx` 是静态 HEIC 也会带的编码 brand —— 早先误把它们当序列，
     * 结果静态图被当成动图，白走一次 ImageDecoder 动图通路。
     */
    private val SEQUENCE_BRANDS = setOf("msf1")

    /** HEVC 系（HEIC）而不是 AVIF/AV2/VVC */
    fun isHevc(brands: List<String>): Boolean = brands.any { it in HEVC_BRANDS }

    fun parse(bytes: ByteArray): Info? {
        val buf = ByteBuffer.wrap(bytes)
        val brands = readBrands(buf) ?: return null
        var width = 0
        var height = 0
        var bitDepth = 8
        var hasMoov = false
        var colorPrimaries = 0
        var transferCharacteristics = 0
        var matrixCoefficients = 0
        var fullRange = false
        var maxCll = 0
        var maxFall = 0
        var chromaFormat = 0
        var hasIccProfile = false

        var p = 0L
        val limit = bytes.size.toLong()
        while (0L <= p && p + 8L <= limit) {
            val pi = p.toInt()
            var size = readU32(bytes, pi)
            var hdr = 8
            if (size == 1L) {
                if (p + 16L > limit) break
                size = readU64(bytes, pi + 8)
                hdr = 16
            } else if (size == 0L) {
                size = limit - p
            }
            if (size < hdr.toLong() || size > limit - p) break
            val type = String(bytes, pi + 4, 4, Charsets.US_ASCII)
            val boxEnd = (p + size).toInt()
            if (type == "moov") hasMoov = true
            if (type == "meta" && pi + hdr + 4 <= boxEnd) {
                walkMeta(bytes, pi + hdr + 4, boxEnd) { props ->
                    if (props.w > width) width = props.w
                    if (props.h > height) height = props.h
                    if (props.bits > bitDepth) bitDepth = props.bits
                    if (props.chroma > chromaFormat) chromaFormat = props.chroma
                    if (props.primaries > 0 && (colorPrimaries == 0 || props.transfer == 16 || props.transfer == 18)) {
                        colorPrimaries = props.primaries
                    }
                    if (props.transfer > 0 && (transferCharacteristics == 0 || props.transfer == 16 || props.transfer == 18)) {
                        transferCharacteristics = props.transfer
                        matrixCoefficients = props.matrix
                        fullRange = props.fullRange
                    }
                    if (props.maxCll > maxCll) maxCll = props.maxCll
                    if (props.maxFall > maxFall) maxFall = props.maxFall
                    if (props.hasIcc) hasIccProfile = true
                }
            }
            p += size
        }
        if ((width <= 0 || height <= 0) && hasMoov) {
            val track = HeifSequenceExtractor.parse(bytes)
            if (track != null && track.width > 0 && track.height > 0) {
                width = track.width
                height = track.height
            }
        }
        if (width <= 0 || height <= 0) return null
        val animated = brands.any { it in SEQUENCE_BRANDS } || hasMoov
        return Info(
            width = width,
            height = height,
            bitDepth = bitDepth,
            animated = animated,
            brands = brands,
            colorPrimaries = colorPrimaries,
            transferCharacteristics = transferCharacteristics,
            matrixCoefficients = matrixCoefficients,
            fullRange = fullRange,
            maxCll = maxCll,
            maxFall = maxFall,
            chromaFormat = chromaFormat,
            hasIccProfile = hasIccProfile
        )
    }

    private class IpcoProps(
        val w: Int,
        val h: Int,
        val bits: Int,
        val chroma: Int,
        val primaries: Int,
        val transfer: Int,
        val matrix: Int,
        val fullRange: Boolean,
        val maxCll: Int,
        val maxFall: Int,
        val hasIcc: Boolean
    )

    private fun walkMeta(
        bytes: ByteArray,
        start: Int,
        end: Int,
        onProps: (IpcoProps) -> Unit
    ) {
        var p = start.toLong()
        val limit = end.toLong().coerceAtMost(bytes.size.toLong())
        while (0L <= p && p + 8L <= limit) {
            val pi = p.toInt()
            val size = readU32(bytes, pi)
            if (size < 8L || size > limit - p) return
            val type = String(bytes, pi + 4, 4, Charsets.US_ASCII)
            val payload = pi + 8
            val boxEnd = (p + size).toInt()
            when (type) {
                "iprp" -> {
                    var q = payload.toLong()
                    val boxLimit = boxEnd.toLong()
                    while (0L <= q && q + 8L <= boxLimit) {
                        val qi = q.toInt()
                        val s2 = readU32(bytes, qi)
                        if (s2 < 8L || s2 > boxLimit - q) break
                        val t2 = String(bytes, qi + 4, 4, Charsets.US_ASCII)
                        if (t2 == "ipco") {
                            walkIpco(bytes, qi + 8, (q + s2).toInt(), onProps)
                        }
                        q += s2
                    }
                }
            }
            p += size
        }
    }

    private fun walkIpco(
        bytes: ByteArray,
        start: Int,
        end: Int,
        onProps: (IpcoProps) -> Unit
    ) {
        var w = 0
        var h = 0
        var area = 0L
        var bits = 0
        var pixiBits = 0
        var chroma = 0
        var primaries = 0
        var transfer = 0
        var matrix = 0
        var fullRange = false
        var maxCll = 0
        var maxFall = 0
        var hasIcc = false
        var p = start.toLong()
        val limit = end.toLong().coerceAtMost(bytes.size.toLong())
        while (0L <= p && p + 8L <= limit) {
            val pi = p.toInt()
            val size = readU32(bytes, pi)
            if (size < 8L || size > limit - p) return
            val type = String(bytes, pi + 4, 4, Charsets.US_ASCII)
            val payload = pi + 8
            val boxEnd = (p + size).toInt()
            when (type) {
                "ispe" -> {
                    if (payload + 12 <= boxEnd) {
                        val cwL = readU32(bytes, payload + 4)
                        val chL = readU32(bytes, payload + 8)
                        if (cwL in 1L..Int.MAX_VALUE.toLong() && chL in 1L..Int.MAX_VALUE.toLong()) {
                            val cw = cwL.toInt()
                            val ch = chL.toInt()
                            // ipco 里可能同时有主图和缩略图的 ispe：取面积最大的那个才是主图
                            val a = cwL * chL
                            if (a > area) {
                                area = a
                                w = cw
                                h = ch
                            }
                        }
                    }
                }
                // hvcC：chromaFormat 在偏移 16，bitDepthLumaMinus8 在偏移 17
                "hvcC" -> {
                    if (payload + 18 <= boxEnd) {
                        chroma = bytes[payload + 16].toInt() and 0x03
                        bits = (bytes[payload + 17].toInt() and 0x07) + 8
                    }
                }
                "pixi" -> {
                    if (payload + 5 <= boxEnd) {
                        val ch = bytes[payload + 4].toInt() and 0xFF
                        if (ch in 1..8 && payload + 5 + ch <= boxEnd) {
                            var mx = 0
                            for (c in 0 until ch) {
                                val b = bytes[payload + 5 + c].toInt() and 0xFF
                                if (b > mx) mx = b
                            }
                            if (mx in 1..16) pixiBits = mx
                        }
                    }
                }
                "colr" -> {
                    if (payload + 4 <= boxEnd) {
                        val ctype = String(bytes, payload, 4, Charsets.US_ASCII)
                        if ((ctype == "nclx" || ctype == "nclc") && payload + 10 <= boxEnd) {
                            val pr = readU16(bytes, payload + 4)
                            val tr = readU16(bytes, payload + 6)
                            val mx = readU16(bytes, payload + 8)
                            val fr = payload + 10 < boxEnd && (bytes[payload + 10].toInt() and 0x80) != 0
                            if (transfer == 0 || tr == 16 || tr == 18) {
                                primaries = pr
                                transfer = tr
                                matrix = mx
                                fullRange = fr
                            }
                        } else if (ctype == "prof" || ctype == "rICC") {
                            hasIcc = true
                        }
                    }
                }
                "clli" -> {
                    if (payload + 4 <= boxEnd) {
                        maxCll = readU16(bytes, payload)
                        maxFall = readU16(bytes, payload + 2)
                    }
                }
            }
            p += size
        }
        val resolvedBits = when {
            bits > 0 -> bits
            pixiBits > 0 -> pixiBits
            else -> 8
        }
        if (w > 0 && h > 0) {
            onProps(
                IpcoProps(
                    w = w,
                    h = h,
                    bits = resolvedBits,
                    chroma = chroma,
                    primaries = primaries,
                    transfer = transfer,
                    matrix = matrix,
                    fullRange = fullRange,
                    maxCll = maxCll,
                    maxFall = maxFall,
                    hasIcc = hasIcc
                )
            )
        }
    }

    private fun readBrands(buf: ByteBuffer): List<String>? {
        val total = buf.remaining()
        if (total < 16) return null
        if (String(ByteArray(4).also { buf.position(4); buf.get(it) }, Charsets.US_ASCII) != "ftyp") return null
        val sizeL = buf.getInt(0).toLong() and 0xFFFFFFFFL
        var p = 8
        var end = total
        if (sizeL == 1L) {
            if (total < 24) return null
            val ext = buf.getLong(8)
            if (ext < 24L) return null
            p = 16
            end = minOf(ext, total.toLong()).toInt()
        } else if (sizeL == 0L) {
            end = total
        } else {
            if (sizeL < 16L) return null
            end = minOf(sizeL, total.toLong()).toInt()
        }
        val brands = ArrayList<String>()
        // p 是 major brand；p+4..p+7 是 minor version（不是 brand），之后是兼容 brand 列表
        val minorOff = p + 4
        while (p + 4 <= end) {
            if (p == minorOff) {
                p += 4
                continue
            }
            val b = ByteArray(4)
            buf.position(p)
            buf.get(b)
            brands.add(String(b, Charsets.US_ASCII))
            p += 4
        }
        return brands
    }

    private fun readU16(b: ByteArray, p: Int): Int {
        if (p < 0 || p + 1 >= b.size) return 0
        return ((b[p].toInt() and 0xFF) shl 8) or (b[p + 1].toInt() and 0xFF)
    }

    private fun readU32(b: ByteArray, p: Int): Long {
        if (p < 0 || p + 3 >= b.size) return 0
        return ((b[p].toLong() and 0xFF) shl 24) or
            ((b[p + 1].toLong() and 0xFF) shl 16) or
            ((b[p + 2].toLong() and 0xFF) shl 8) or
            (b[p + 3].toLong() and 0xFF)
    }

    private fun readU64(b: ByteArray, p: Int): Long {
        if (p < 0 || p + 7 >= b.size) return 0
        val hi = readU32(b, p)
        val lo = readU32(b, p + 4)
        return (hi shl 32) or lo
    }
}
