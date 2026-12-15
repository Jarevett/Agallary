package com.agallary.decode

/**
 * AVIF / HEIF 容器"取一张图"的最小解析器。
 *
 * 为什么要自己解析：平台的 `ImageDecoder` 在部分 ROM 上整条 AVIF 通路是坏的
 * （见 docs/硬解边界与判断逻辑.md 第七节），但底层 `video/av01` 的 MediaCodec
 * 解码器本身可用。要绕过 ImageDecoder，就必须自己从容器里把「主图码流」挖出来：
 *
 *   ftyp
 *   meta
 *     pitm            主图 item id
 *     iinf/infe       item 类型（av01 / grid / Exif / mime ...）
 *     iloc            item 数据在文件里的偏移与长度（extents）
 *     iprp/ipco       属性表：ispe（尺寸）、av1C（AV1 配置）、pixi、colr、auxC
 *     iprp/ipma       每个 item 关联了哪几个属性
 *     iref            'auxl' 引用：Alpha 辅助图 ↔ 主图
 *   mdat            真正的编码数据
 *
 * 输出给 MediaCodec 需要的三件东西：宽高（ispe）、`csd-0`（av1C 记录）、
 * 单帧码流（item 的 extents 拼起来，即 AV1 Image Item Data）。
 *
 * 只处理 `av01` 主图；grid（分块）图会显式报错，交由软解处理。
 */
object AvifItemExtractor {

    /** 文件内的一段数据（已换算成绝对偏移） */
    data class Extent(val offset: Int, val length: Int)

    data class Item(
        val id: Int,
        val type: String,
        val extents: List<Extent>,
        val width: Int,
        val height: Int,
        /** av1C 盒的内容，即 AV1CodecConfigurationRecord（可能不含序列头） */
        val av1c: ByteArray?,
        /** irot 旋转（已转为顺时针角度：0 / 90 / 180 / 270） */
        val rotationDegrees: Int = 0,
        /** imir 镜像（-1=无，0=垂直翻转，1=水平翻转） */
        val mirrorAxis: Int = -1
    ) {
        val totalBytes: Int get() = extents.sumOf { it.length }
        val hasPayload: Boolean get() = extents.isNotEmpty() && totalBytes > 0
    }

    data class Result(
        /** 主图（pitm 指向、类型 av01 的那个 item） */
        val primary: Item,
        /** Alpha 辅助图（有 'auxl' 引用时） */
        val alpha: Item?,
        val items: List<Item>,
        val notes: MutableList<String> = mutableListOf()
    )

    class ParseException(message: String) : Exception(message)

    private class Box(val type: String, val payload: Int, val end: Int)

    // ---------------------------------------------------------------- 对外入口

    fun parse(bytes: ByteArray): Result {
        val notes = mutableListOf<String>()
        val top = boxes(bytes, 0, bytes.size)
        val meta = top.firstOrNull { it.type == "meta" }
            ?: throw ParseException("没有 meta 盒")
        // meta 是 FullBox，payload 前 4 字节是 version+flags
        val kids = boxes(bytes, meta.payload + 4, meta.end)

        val primaryId = run {
            val pitm = kids.firstOrNull { it.type == "pitm" }
                ?: throw ParseException("没有 pitm 盒")
            val v = u8(bytes, pitm.payload)
            if (v == 0) u16(bytes, pitm.payload + 4) else u32(bytes, pitm.payload + 4)
        }

        val types = parseItemTypes(bytes, kids, notes)
        val idatStart = kids.firstOrNull { it.type == "idat" }?.payload ?: -1
        val located = parseIloc(bytes, kids, idatStart, notes)
        val props = parseProperties(bytes, kids, notes)
        val assoc = parseAssociations(bytes, kids, notes)
        val alphaId = parseAuxl(bytes, kids, primaryId, props, assoc, notes)

        val items = mutableListOf<Item>()
        for ((id, loc) in located) {
            val type = types[id] ?: "?"
            var w = 0
            var h = 0
            var av1c: ByteArray? = null
            var rotationDeg = 0
            var mirrorAxis = -1
            for (index in assoc[id].orEmpty()) {
                val box = props.getOrNull(index - 1) ?: continue
                when (box.type) {
                    "ispe" -> if (w == 0 && box.payload + 12 <= box.end) {
                        w = u32(bytes, box.payload + 4)
                        h = u32(bytes, box.payload + 8)
                    }
                    "av1C" -> if (av1c == null) av1c = bytes.copyOfRange(box.payload, box.end)
                    "irot" -> if (box.payload < box.end) {
                        val ccw = (u8(bytes, box.payload) and 0x03) * 90
                        rotationDeg = (360 - ccw) % 360
                    }
                    "imir" -> if (box.payload < box.end) {
                        mirrorAxis = u8(bytes, box.payload) and 0x01
                    }
                }
            }
            items.add(Item(id, type, loc, w, h, av1c, rotationDeg, mirrorAxis))
        }
        // iinf 里有、iloc 里没有的 item（例如只做引用不存数据）也列出来，便于排查
        for ((id, type) in types) {
            if (items.none { it.id == id }) {
                val av1c = assoc[id].orEmpty().mapNotNull { props.getOrNull(it - 1) }
                    .firstOrNull { it.type == "av1C" }
                    ?.let { bytes.copyOfRange(it.payload, it.end) }
                items.add(Item(id, type, emptyList(), 0, 0, av1c))
            }
        }
        items.sortBy { it.id }

        val primary = items.firstOrNull { it.id == primaryId }
            ?: throw ParseException("主图 item #$primaryId 没有数据")
        if (primary.type == "grid") {
            throw ParseException("grid 分块图（${primary.width}×${primary.height}），不支持直连解码")
        }
        if (primary.type != "av01") {
            throw ParseException("主图类型是 ${primary.type}，不是 av01")
        }
        if (!primary.hasPayload) throw ParseException("主图 item 没有数据")
        if (primary.width <= 0 || primary.height <= 0) {
            throw ParseException("ispe 缺失，拿不到尺寸")
        }
        return Result(primary, items.firstOrNull { it.id == alphaId }, items, notes)
    }

    /** 把 item 的 extents 拼成一段连续字节（AV1 Image Item Data） */
    fun payloadOf(bytes: ByteArray, item: Item): ByteArray {
        if (item.extents.size == 1) {
            val e = item.extents[0]
            require(e.offset >= 0 && e.offset + e.length <= bytes.size) {
                "extent 越界：${e.offset}+${e.length} > ${bytes.size}"
            }
            return bytes.copyOfRange(e.offset, e.offset + e.length)
        }
        val out = ByteArray(item.totalBytes)
        var p = 0
        for (e in item.extents) {
            require(e.offset >= 0 && e.offset + e.length <= bytes.size) {
                "extent 越界：${e.offset}+${e.length} > ${bytes.size}"
            }
            System.arraycopy(bytes, e.offset, out, p, e.length)
            p += e.length
        }
        return out
    }

    /**
     * 从码流里取出 OBU_SEQUENCE_HEADER（type=1）的原始字节。
     *
     * 很多编码器（libavif 常见）把序列头放在 item 数据里，`av1C` 的 configOBUs 为空。
     * 部分硬件解码器只认 csd-0 里的序列头，所以需要把它补进 csd-0。
     */
    fun sequenceHeaderObu(payload: ByteArray): ByteArray? {
        var p = 0
        while (p < payload.size) {
            val start = p
            val header = payload[p].toInt() and 0xFF
            p++
            val type = (header shr 3) and 0x0F
            val extension = (header and 0x04) != 0
            val hasSize = (header and 0x02) != 0
            if (extension) {
                if (p >= payload.size) return null
                p++
            }
            var size = 0
            if (hasSize) {
                var shift = 0
                while (true) {
                    if (p >= payload.size) return null
                    val b = payload[p].toInt() and 0xFF
                    p++
                    size = size or ((b and 0x7F) shl shift)
                    shift += 7
                    if (b and 0x80 == 0) break
                    if (shift > 28) return null
                }
            } else {
                // 没有 size 字段时，只有 temporal delimiter 这种空载荷 OBU 能安全跳过
                if (type != 2) return null
            }
            if (p + size > payload.size) return null
            if (type == 1) return payload.copyOfRange(start, p + size)
            p += size
        }
        return null
    }

    // ---------------------------------------------------------------- 内部解析

    private fun boxes(bytes: ByteArray, from: Int, to: Int): List<Box> {
        val out = ArrayList<Box>(8)
        var p = from
        while (p + 8 <= to) {
            var size = u32(bytes, p).toLong() and 0xFFFFFFFFL
            val type = String(bytes, p + 4, 4, Charsets.US_ASCII)
            var header = 8
            if (size == 1L) {
                if (p + 16 > to) break
                size = u64(bytes, p + 8)
                header = 16
            } else if (size == 0L) {
                size = (to - p).toLong()
            }
            if (size < header || p + size > to) break
            out.add(Box(type, p + header, (p + size).toInt()))
            p = (p + size).toInt()
        }
        return out
    }

    private fun parseItemTypes(
        bytes: ByteArray,
        kids: List<Box>,
        notes: MutableList<String>
    ): Map<Int, String> {
        val iinf = kids.firstOrNull { it.type == "iinf" } ?: return emptyMap()
        val v = u8(bytes, iinf.payload)
        var p = iinf.payload + 4
        val rawCount = if (v == 0) u16(bytes, p) else u32(bytes, p)
        p += if (v == 0) 2 else 4
        val count = clampBoxCount(rawCount, iinf.end - p, 8)
        val out = HashMap<Int, String>(count)
        for (infe in boxes(bytes, p, iinf.end)) {
            if (infe.type != "infe") continue
            val iv = u8(bytes, infe.payload)
            if (iv == 2 && infe.payload + 12 <= infe.end) {
                val id = u16(bytes, infe.payload + 4)
                out[id] = String(bytes, infe.payload + 8, 4, Charsets.US_ASCII)
            } else if (iv >= 3 && infe.payload + 14 <= infe.end) {
                val id = u32(bytes, infe.payload + 4)
                out[id] = String(bytes, infe.payload + 10, 4, Charsets.US_ASCII)
            } else if (infe.payload + 4 <= infe.end) {
                // v0/v1：item_ID + item_protection_index + item_name
                out[u16(bytes, infe.payload + 4)] = "?"
                notes.add("infe v$iv（老格式），item 类型未知")
            }
        }
        return out
    }

    private fun parseIloc(
        bytes: ByteArray,
        kids: List<Box>,
        idatStart: Int,
        notes: MutableList<String>
    ): Map<Int, List<Extent>> {
        val iloc = kids.firstOrNull { it.type == "iloc" } ?: return emptyMap()
        val v = u8(bytes, iloc.payload)
        val offsetSize = (u8(bytes, iloc.payload + 4) shr 4) and 0x0F
        val lengthSize = u8(bytes, iloc.payload + 4) and 0x0F
        val baseSize = (u8(bytes, iloc.payload + 5) shr 4) and 0x0F
        val indexSize = if (v >= 1) u8(bytes, iloc.payload + 5) and 0x0F else 0

        var p = iloc.payload + 6
        val rawCount = if (v < 2) u16(bytes, p) else u32(bytes, p)
        p += if (v < 2) 2 else 4
        val count = clampBoxCount(rawCount, iloc.end - p, 8)

        val out = LinkedHashMap<Int, List<Extent>>(count)
        for (idx in 0 until count) {
            if (p + 2 > iloc.end) return out
            val id = if (v < 2) u16(bytes, p).also { p += 2 } else u32(bytes, p).also { p += 4 }
            var method = 0
            if (v >= 1) {
                method = u16(bytes, p) and 0x0F
                p += 2
            }
            p += 2 // data_reference_index
            val base = readN(bytes, p, baseSize).also { p = it.second }.first
            val rawExtCount = u16(bytes, p)
            p += 2
            val extentCount = clampBoxCount(rawExtCount, iloc.end - p, maxOf(1, offsetSize + lengthSize), 1024)
            val list = ArrayList<Extent>(extentCount)
            for (ei in 0 until extentCount) {
                if (p >= iloc.end) break
                if (v >= 1 && indexSize > 0) p = readN(bytes, p, indexSize).second
                val off = readN(bytes, p, offsetSize).also { p = it.second }.first
                val len = readN(bytes, p, lengthSize).also { p = it.second }.first
                val absolute = when (method) {
                    0 -> base + off                       // 文件绝对偏移
                    1 -> (if (idatStart >= 0) idatStart else 0) + base + off // idat 盒内
                    else -> -1L                            // 2 = item 偏移，AVIF 不用
                }
                if (absolute < 0 || absolute > Int.MAX_VALUE) {
                    notes.add("item #$id 的 extent 用了 construction_method=$method，跳过")
                } else {
                    list.add(Extent(absolute.toInt(), len.toInt()))
                }
            }
            out[id] = list
        }
        return out
    }

    /** ipco 里的属性盒，顺序即 ipma 引用的 1-based 下标 */
    private fun parseProperties(
        bytes: ByteArray,
        kids: List<Box>,
        notes: MutableList<String>
    ): List<Box> {
        val iprp = kids.firstOrNull { it.type == "iprp" } ?: return emptyList()
        val out = ArrayList<Box>(8)
        for (child in boxes(bytes, iprp.payload, iprp.end)) {
            if (child.type == "ipco") out.addAll(boxes(bytes, child.payload, child.end))
        }
        if (out.isEmpty()) notes.add("ipco 为空，拿不到 av1C")
        return out
    }

    private fun parseAssociations(
        bytes: ByteArray,
        kids: List<Box>,
        notes: MutableList<String>
    ): Map<Int, List<Int>> {
        val iprp = kids.firstOrNull { it.type == "iprp" } ?: return emptyMap()
        val ipmas = boxes(bytes, iprp.payload, iprp.end).filter { it.type == "ipma" }
        if (ipmas.isEmpty()) {
            notes.add("没有 ipma，属性关联未知")
            return emptyMap()
        }
        val out = HashMap<Int, MutableList<Int>>()
        for (ipma in ipmas) {
            if (ipma.payload + 8 > ipma.end) continue
            val v = u8(bytes, ipma.payload)
            val flags = (u8(bytes, ipma.payload + 1) shl 16) or
                (u8(bytes, ipma.payload + 2) shl 8) or
                u8(bytes, ipma.payload + 3)
            val wide = flags and 1 == 1
            var p = ipma.payload + 4
            val rawCount = u32(bytes, p)
            p += 4
            val count = clampBoxCount(rawCount, ipma.end - p, 3)
            for (idx in 0 until count) {
                if (p >= ipma.end) break
                val id = if (v < 1) u16(bytes, p).also { p += 2 } else u32(bytes, p).also { p += 4 }
                if (p >= ipma.end) break
                val n = clampBoxCount(u8(bytes, p), ipma.end - (p + 1), if (wide) 2 else 1, 1024)
                p++
                val list = out.getOrPut(id) { ArrayList(n) }
                for (a in 0 until n) {
                    if (wide) {
                        if (p + 2 > ipma.end) break
                        list.add(u16(bytes, p) and 0x7FFF)
                        p += 2
                    } else {
                        if (p + 1 > ipma.end) break
                        list.add(u8(bytes, p) and 0x7F)
                        p++
                    }
                }
            }
        }
        return out
    }

    /** 安全夹取 ISO-BMFF 盒内的条目数量，防止异常文件头触发 OOM / 负容量异常 */
    internal fun clampBoxCount(
        rawCount: Int,
        remainingBytes: Int,
        minEntryBytes: Int,
        hardCap: Int = 4096
    ): Int {
        if (remainingBytes <= 0 || minEntryBytes <= 0) return 0
        val unsigned = rawCount.toLong() and 0xFFFFFFFFL
        val maxByBytes = (remainingBytes / minEntryBytes).toLong()
        return minOf(unsigned, maxByBytes, hardCap.toLong()).toInt().coerceAtLeast(0)
    }

    /** iref 里 'auxl' 引用：Alpha 图 → 主图（若有 auxC 盒则校验确为 alpha，避免把深度图/增益图误当透明通道） */
    private fun parseAuxl(
        bytes: ByteArray,
        kids: List<Box>,
        primaryId: Int,
        props: List<Box>,
        assoc: Map<Int, List<Int>>,
        notes: MutableList<String>
    ): Int {
        val iref = kids.firstOrNull { it.type == "iref" } ?: return -1
        val v = u8(bytes, iref.payload)
        val idSize = if (v == 0) 2 else 4
        for (ref in boxes(bytes, iref.payload + 4, iref.end)) {
            if (ref.type != "auxl") continue
            var p = ref.payload
            if (p + idSize + 2 > ref.end) continue
            val from = if (v == 0) u16(bytes, p).also { p += 2 } else u32(bytes, p).also { p += 4 }
            val n = u16(bytes, p)
            p += 2
            var matchesPrimary = false
            for (k in 0 until n) {
                if (p + idSize > ref.end) break
                val to = if (v == 0) u16(bytes, p).also { p += 2 } else u32(bytes, p).also { p += 4 }
                if (to == primaryId) {
                    matchesPrimary = true
                    break
                }
            }
            if (!matchesPrimary) continue
            val auxC = assoc[from].orEmpty().mapNotNull { props.getOrNull(it - 1) }
                .firstOrNull { it.type == "auxC" }
            if (auxC != null && auxC.payload + 4 < auxC.end) {
                val urn = String(bytes, auxC.payload + 4, auxC.end - (auxC.payload + 4), Charsets.US_ASCII)
                if (!urn.contains("alpha", ignoreCase = true)) {
                    notes.add("跳过非 Alpha 的 auxl #$from ($urn)")
                    continue
                }
            }
            return from
        }
        if (iref.end > iref.payload) notes.add("iref 存在但没有指向主图的 Alpha auxl 引用")
        return -1
    }

    // ---------------------------------------------------------------- 基础读取

    private fun u8(b: ByteArray, o: Int): Int =
        if (o in b.indices) b[o].toInt() and 0xFF else 0

    private fun u16(b: ByteArray, o: Int): Int =
        (u8(b, o) shl 8) or u8(b, o + 1)

    private fun u32(b: ByteArray, o: Int): Int =
        (u8(b, o) shl 24) or (u8(b, o + 1) shl 16) or (u8(b, o + 2) shl 8) or u8(b, o + 3)

    private fun u64(b: ByteArray, o: Int): Long =
        (u32(b, o).toLong() and 0xFFFFFFFFL shl 32) or (u32(b, o + 4).toLong() and 0xFFFFFFFFL)

    /** 按字节数读无符号整数（1/2/4/8 或更少）；返回 (值, 新偏移) */
    private fun readN(b: ByteArray, o: Int, n: Int): Pair<Long, Int> {
        if (n <= 0) return 0L to o
        var v = 0L
        for (i in 0 until n) v = (v shl 8) or (u8(b, o + i).toLong() and 0xFF)
        return v to o + n
    }
}
