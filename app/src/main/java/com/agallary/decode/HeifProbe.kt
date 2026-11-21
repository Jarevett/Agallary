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
        val brands: List<String>
    ) {
        val maxEdge: Int get() = maxOf(width, height)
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

        var p = 0
        while (p + 8 <= bytes.size) {
            val size = readU32(bytes, p)
            if (size < 8) break
            val type = String(bytes, p + 4, 4, Charsets.US_ASCII)
            if (type == "moov") hasMoov = true
            if (type == "meta") {
                walkMeta(bytes, p + 8 + 4, (p + size.toInt()).coerceAtMost(bytes.size)) { w, h, bits ->
                    if (w > width) width = w
                    if (h > height) height = h
                    if (bits > bitDepth) bitDepth = bits
                }
            }
            p += size.toInt()
        }
        if (width <= 0 || height <= 0) return null
        val animated = brands.any { it in SEQUENCE_BRANDS } || hasMoov
        return Info(width, height, bitDepth, animated, brands)
    }

    private fun walkMeta(
        bytes: ByteArray,
        start: Int,
        end: Int,
        onProps: (Int, Int, Int) -> Unit
    ) {
        var p = start
        while (p + 8 <= end) {
            val size = readU32(bytes, p)
            if (size < 8) return
            val type = String(bytes, p + 4, 4, Charsets.US_ASCII)
            val payload = p + 8
            val boxEnd = (p + size.toInt()).coerceAtMost(end)
            when (type) {
                "iprp" -> {
                    var q = payload
                    while (q + 8 <= boxEnd) {
                        val s2 = readU32(bytes, q)
                        if (s2 < 8) break
                        val t2 = String(bytes, q + 4, 4, Charsets.US_ASCII)
                        if (t2 == "ipco") {
                            walkIpco(bytes, q + 8, (q + s2.toInt()).coerceAtMost(boxEnd), onProps)
                        }
                        q += s2.toInt()
                    }
                }
            }
            p += size.toInt()
        }
    }

    private fun walkIpco(
        bytes: ByteArray,
        start: Int,
        end: Int,
        onProps: (Int, Int, Int) -> Unit
    ) {
        var w = 0
        var h = 0
        var area = 0L
        var bits = 0
        var p = start
        while (p + 8 <= end) {
            val size = readU32(bytes, p)
            if (size < 8) return
            val type = String(bytes, p + 4, 4, Charsets.US_ASCII)
            val payload = p + 8
            when (type) {
                "ispe" -> {
                    if (payload + 12 <= bytes.size) {
                        val cw = readU32(bytes, payload + 4).toInt()
                        val ch = readU32(bytes, payload + 8).toInt()
                        // ipco 里可能同时有主图和缩略图的 ispe：取面积最大的那个才是主图
                        val a = cw.toLong() * ch
                        if (a > area) {
                            area = a
                            w = cw
                            h = ch
                        }
                    }
                }
                // hvcC：bitDepthLumaMinus8 在偏移 17
                "hvcC" -> {
                    if (payload + 18 <= bytes.size) {
                        bits = (bytes[payload + 17].toInt() and 0x07) + 8
                    }
                }
            }
            p += size.toInt()
        }
        if (w > 0 && h > 0) onProps(w, h, if (bits > 0) bits else 8)
    }

    private fun readBrands(buf: ByteBuffer): List<String>? {
        if (buf.remaining() < 16) return null
        val size = buf.getInt(0)
        if (size < 16 || size > buf.remaining()) return null
        if (String(ByteArray(4).also { buf.position(4); buf.get(it) }, Charsets.US_ASCII) != "ftyp") return null
        val brands = ArrayList<String>()
        // 8 是 major brand；12..15 是 minor version（不是 brand），从 16 开始才是兼容 brand 列表
        var p = 8
        while (p + 4 <= size) {
            if (p == 12) {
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

    private fun readU32(b: ByteArray, p: Int): Long {
        if (p + 3 >= b.size) return 0
        return ((b[p].toLong() and 0xFF) shl 24) or
            ((b[p + 1].toLong() and 0xFF) shl 16) or
            ((b[p + 2].toLong() and 0xFF) shl 8) or
            (b[p + 3].toLong() and 0xFF)
    }
}
