package com.agallary.av.media.motion

import com.agallary.av.media.MotionPhotoBrand

/**
 * 强校验内嵌 MP4 容器结构，彻底杜绝假阳性并自动裁切各厂商非 MP4 尾部（Samsung/Xiaomi SEF、
 * 华为/荣耀 60B ASCII footer、vivo 377B uuid 等）。
 */
internal object Mp4BoxValidator {

    val MP4_VIDEO_BRANDS = setOf(
        "isom", "iso2", "iso4", "iso5", "iso6",
        "mp41", "mp42", "avc1", "hev1", "hvc1",
        "qt  ", "M4V ", "3gp4", "3gp5", "msnv"
    )

    val NOT_VIDEO_BRANDS = setOf(
        "heic", "heix", "hevc", "hevx", "heim", "heis",
        "avif", "avis", "mif1", "msf1", "M4A "
    )

    val VALID_MP4_TOP_BOXES = setOf(
        "ftyp", "moov", "mdat", "free", "skip", "wide",
        "udta", "meta", "moof", "mfra", "uuid", "pdin", "styp", "sidx"
    )

    private val VIVO_EXT_MARKER = "vivoMediaExtInfo".toByteArray(Charsets.US_ASCII)
    private val VIVO_ALBUM_MARKER = "cameralbum!".toByteArray(Charsets.US_ASCII)

    data class Bounds(
        val offset: Long,
        val length: Long,
        val moovOffset: Long = -1L,
        val moovLength: Long = 0L
    ) {
        val end: Long get() = offset + length
    }

    /**
     * 仅顺序读取每个顶层 box 的 8/16 字节头（零 mdat 载荷进堆）：
     * 1. 首 box 必须是 `ftyp`（16..256B），major brand 属于合法视频 brand；
     * 2. 必须同时包含 `moov`/`moof` 与 `mdat`；
     * 3. 遇到非法 box（如嵌套 `sefd`、SEF/ASCII trailer）或末尾 vivo `uuid` 立即停手，输出纯净 MP4 区间。
     */
    fun validate(source: MotionSource, startOffset: Long, maxEnd: Long): Bounds? {
        if (startOffset < 0L || startOffset + 24L > maxEnd || maxEnd > source.size) return null
        val firstHdr = source.readRange(startOffset, 16) ?: return null
        if (firstHdr.size < 12) return null
        val sz0 = BinaryIo.readU32Be(firstHdr, 0)
        val bt0 = BinaryIo.ascii(firstHdr, 4, 4)
        if (bt0 != "ftyp" || sz0 < 16L || sz0 > 256L || startOffset + sz0 > maxEnd) return null
        val brand = BinaryIo.ascii(firstHdr, 8, 4)
        if (brand in NOT_VIDEO_BRANDS || brand !in MP4_VIDEO_BRANDS) return null

        var off = startOffset
        var hasMoov = false
        var hasMdat = false
        var moovOff = -1L
        var moovLen = 0L
        var cleanEnd = startOffset
        var steps = 0

        while (off + 8L <= maxEnd && steps < 256) {
            steps++
            val hdrWant = minOf(16L, maxEnd - off).toInt()
            val hdrBytes = source.readRange(off, hdrWant) ?: break
            if (hdrBytes.size < 8) break

            var sz = BinaryIo.readU32Be(hdrBytes, 0)
            val bt = BinaryIo.ascii(hdrBytes, 4, 4)
            var hdr = 8
            if (sz == 1L) {
                if (hdrBytes.size < 16 || off + 16L > maxEnd) break
                sz = BinaryIo.readU64Be(hdrBytes, 8)
                hdr = 16
            } else if (sz == 0L) {
                sz = maxEnd - off
            }
            if (sz < hdr.toLong() || off + sz > maxEnd) break
            if (bt !in VALID_MP4_TOP_BOXES) break
            // 遇到紧随完整 MP4 之后的第二个 ftyp（双流封装）时立即停在主视频末尾
            if (bt == "ftyp" && hasMoov && hasMdat) break

            if (bt == "uuid" && hasMoov && hasMdat) {
                val payloadLen = minOf(sz - hdr, 16384L).toInt()
                if (payloadLen > 0) {
                    val payload = source.readRange(off + hdr, payloadLen)
                    if (payload != null &&
                        (BinaryIo.contains(payload, VIVO_EXT_MARKER) || BinaryIo.contains(payload, VIVO_ALBUM_MARKER))
                    ) {
                        break
                    }
                }
            }

            if (bt == "moov" || bt == "moof") {
                hasMoov = true
                if (bt == "moov" && moovOff < 0L) {
                    moovOff = off
                    moovLen = sz
                }
            } else if (bt == "mdat") {
                hasMdat = true
            }

            off += sz
            cleanEnd = off
        }

        if (!hasMoov || !hasMdat || cleanEnd <= startOffset + 64L) return null
        return Bounds(
            offset = startOffset,
            length = cleanEnd - startOffset,
            moovOffset = moovOff,
            moovLength = moovLen
        )
    }

    /** 仅读取 moov（上限 512KB）检索厂商标识（如 vivo `lpex`），绝不触碰多 MB 的 mdat */
    fun containsMarkerInMoov(source: MotionSource, bounds: Bounds, marker: ByteArray): Boolean {
        if (bounds.moovOffset < 0L || bounds.moovLength <= 0L) return false
        val readLen = minOf(bounds.moovLength, 512L * 1024L).toInt()
        val moovBytes = source.readRange(bounds.moovOffset, readLen) ?: return false
        return BinaryIo.contains(moovBytes, marker)
    }
}

/**
 * ISOBMFF（HEIC / AVIF）顶层 box 遍历与标准 HEIF `meta` -> `iinf`/`iloc` Exif/XMP 定位器。
 * 即使 `meta` 位于数 MB 的 `mdat` 之后（如 Galaxy S23 Ultra 在 1.77MB 处），也能 O(boxes) 精准定位，
 * 且从不读取整块 `mdat`。
 */
internal object IsoBmffBoxWalker {

    private const val MAX_META_READ = 256 * 1024

    data class Box(
        val type: String,
        val offset: Long,
        val size: Long,
        val headerSize: Int
    ) {
        val payloadStart: Long get() = offset + headerSize
        val end: Long get() = offset + size
    }

    data class IsoMetaPayload(
        val xmp: String,
        val makeHint: String
    )

    fun scanTopLevel(source: MotionSource, start: Long = 0L, limit: Long = source.size): List<Box> {
        val out = ArrayList<Box>(12)
        var off = start
        var steps = 0
        while (off + 8L <= limit && steps < 512) {
            steps++
            val hdrWant = minOf(16L, limit - off).toInt()
            val hdrBytes = source.readRange(off, hdrWant) ?: break
            if (hdrBytes.size < 8) break
            if (!BinaryIo.isPrintableAscii4(hdrBytes, 4)) break

            var sz = BinaryIo.readU32Be(hdrBytes, 0)
            val bt = BinaryIo.ascii(hdrBytes, 4, 4)
            var hdr = 8
            if (sz == 1L) {
                if (hdrBytes.size < 16 || off + 16L > limit) break
                sz = BinaryIo.readU64Be(hdrBytes, 8)
                hdr = 16
            } else if (sz == 0L) {
                sz = limit - off
            }
            if (sz < hdr.toLong() || off + sz > limit) break
            out.add(Box(bt, off, sz, hdr))
            off += sz
        }
        return out
    }

    /** 动图序列硬拦截：`ftyp` 含 `msf1`/`avis` 或存在顶层 `moov` 均直接拒绝 */
    fun isAnimatedSequence(source: MotionSource, topBoxes: List<Box>): Boolean {
        if (topBoxes.any { it.type == "moov" }) return true
        val ftyp = topBoxes.firstOrNull { it.type == "ftyp" } ?: return false
        val readLen = minOf(ftyp.size, 128L).toInt()
        val ftypBytes = source.readRange(ftyp.offset, readLen) ?: return false
        var pos = 8
        while (pos + 4 <= ftypBytes.size) {
            val b = BinaryIo.ascii(ftypBytes, pos, 4)
            if (b == "msf1" || b == "avis") return true
            pos += 4
        }
        return false
    }

    /**
     * 抽取 HEIC/AVIF 内的 XMP 文本与 EXIF Make 提示：
     * 1. 扫描顶层 `meta` / `uuid` / `Exif` box（每盒限 256KB）；
     * 2. 解析 `meta` 内的标准 HEIF `iinf` + `iloc` 条目表，按精确偏移读取 `Exif` 与 `application/rdf+xml` 项。
     */
    fun extractMetaItems(source: MotionSource, topBoxes: List<Box>): IsoMetaPayload {
        val xmpChunks = ArrayList<String>(2)
        var makeHint = ""

        for (box in topBoxes) {
            if (box.type != "meta" && box.type != "uuid" && box.type != "Exif") continue
            val readLen = minOf(box.size, MAX_META_READ.toLong()).toInt()
            val bytes = source.readRange(box.offset, readLen) ?: continue

            val x = MotionMetadataParser.extractXmpFromBytes(bytes)
            if (x.isNotEmpty()) xmpChunks.add(x)

            if (makeHint.isEmpty()) {
                val m = MotionMetadataParser.parseExifMakeHint(bytes)
                if (m.isNotEmpty()) makeHint = m
            }

            if (box.type == "meta" && bytes.size > box.headerSize + 4) {
                extractFromHeifMetaBox(source, bytes, box.headerSize + 4, xmpChunks)?.let { m ->
                    if (makeHint.isEmpty() && m.isNotEmpty()) makeHint = m
                }
            }
        }

        return IsoMetaPayload(
            xmp = xmpChunks.joinToString("\n"),
            makeHint = makeHint
        )
    }

    private fun extractFromHeifMetaBox(
        source: MotionSource,
        metaBytes: ByteArray,
        childrenStart: Int,
        xmpChunks: MutableList<String>
    ): String? {
        val exifIds = HashSet<Long>()
        val xmpIds = HashSet<Long>()
        var ilocStart = -1
        var ilocEnd = -1

        var pos = childrenStart
        while (pos + 8 <= metaBytes.size) {
            val rawSz = BinaryIo.readU32Be(metaBytes, pos)
            val bt = BinaryIo.ascii(metaBytes, pos + 4, 4)
            val sz = if (rawSz == 0L) (metaBytes.size - pos).toLong() else rawSz
            if (sz < 8L || pos + sz > metaBytes.size) break
            val boxEnd = (pos + sz).toInt()
            when (bt) {
                "iinf" -> parseIinf(metaBytes, pos + 8, boxEnd, exifIds, xmpIds)
                "iloc" -> {
                    ilocStart = pos + 8
                    ilocEnd = boxEnd
                }
            }
            pos = boxEnd
        }

        if (ilocStart < 0 || (exifIds.isEmpty() && xmpIds.isEmpty())) return null
        val targetIds = HashSet<Long>(exifIds.size + xmpIds.size).apply {
            addAll(exifIds)
            addAll(xmpIds)
        }
        val extents = parseIlocExtents(metaBytes, ilocStart, ilocEnd, targetIds)
        var foundMake = ""

        for (id in exifIds) {
            val (off, len) = extents[id] ?: continue
            if (len <= 0L || len > MAX_META_READ) continue
            val itemBytes = source.readRange(off, len.toInt()) ?: continue
            val make = MotionMetadataParser.parseHeifExifItemMake(itemBytes)
            if (make.isNotEmpty()) {
                foundMake = make
                break
            }
        }

        for (id in xmpIds) {
            val (off, len) = extents[id] ?: continue
            if (len <= 0L || len > MAX_META_READ) continue
            val itemBytes = source.readRange(off, len.toInt()) ?: continue
            val x = MotionMetadataParser.extractXmpFromBytes(itemBytes)
            if (x.isNotEmpty()) xmpChunks.add(x)
        }

        return foundMake.ifEmpty { null }
    }

    private fun parseIinf(
        b: ByteArray,
        payloadStart: Int,
        boxEnd: Int,
        exifIds: MutableSet<Long>,
        xmpIds: MutableSet<Long>
    ) {
        if (payloadStart + 6 > boxEnd) return
        val ver = b[payloadStart].toInt() and 0xFF
        val countOff = payloadStart + 4
        val entryCount: Int
        var pos: Int
        if (ver == 0) {
            entryCount = BinaryIo.readU16Be(b, countOff)
            pos = countOff + 2
        } else {
            if (countOff + 4 > boxEnd) return
            entryCount = BinaryIo.readU32Be(b, countOff).coerceAtMost(512L).toInt()
            pos = countOff + 4
        }

        var seen = 0
        while (seen < entryCount && pos + 8 <= boxEnd) {
            seen++
            val sz = BinaryIo.readU32Be(b, pos)
            val bt = BinaryIo.ascii(b, pos + 4, 4)
            if (sz < 12L || pos + sz > boxEnd) break
            val end = (pos + sz).toInt()
            if (bt == "infe" && pos + 12 <= end) {
                val infeVer = b[pos + 8].toInt() and 0xFF
                var p = pos + 12
                if (infeVer == 2 || infeVer == 3) {
                    val itemId = if (infeVer == 2) {
                        if (p + 8 > end) { pos = end; continue }
                        BinaryIo.readU16Be(b, p).toLong().also { p += 2 }
                    } else {
                        if (p + 10 > end) { pos = end; continue }
                        BinaryIo.readU32Be(b, p).also { p += 4 }
                    }
                    p += 2 // item_protection_index
                    val itemType = BinaryIo.ascii(b, p, 4)
                    p += 4
                    if (itemType == "Exif") {
                        exifIds.add(itemId)
                    } else if (itemType == "mime") {
                        val rest = String(b, p, end - p, Charsets.ISO_8859_1)
                        if (rest.contains("rdf+xml", ignoreCase = true) || rest.contains("xmp", ignoreCase = true)) {
                            xmpIds.add(itemId)
                        }
                    }
                }
            }
            pos = end
        }
    }

    private fun parseIlocExtents(
        b: ByteArray,
        payloadStart: Int,
        boxEnd: Int,
        targetIds: Set<Long>
    ): Map<Long, Pair<Long, Long>> {
        val result = HashMap<Long, Pair<Long, Long>>()
        if (payloadStart + 8 > boxEnd) return result
        val ver = b[payloadStart].toInt() and 0xFF
        if (ver > 2) return result
        val sizeByte0 = b[payloadStart + 4].toInt() and 0xFF
        val sizeByte1 = b[payloadStart + 5].toInt() and 0xFF
        val offsetSize = (sizeByte0 ushr 4) and 0x0F
        val lengthSize = sizeByte0 and 0x0F
        val baseOffsetSize = (sizeByte1 ushr 4) and 0x0F
        val indexSize = if (ver == 1 || ver == 2) (sizeByte1 and 0x0F) else 0
        if (offsetSize > 8 || lengthSize > 8 || baseOffsetSize > 8 || indexSize > 8) return result

        var pos = payloadStart + 6
        val itemCount: Int
        if (ver < 2) {
            if (pos + 2 > boxEnd) return result
            itemCount = BinaryIo.readU16Be(b, pos)
            pos += 2
        } else {
            if (pos + 4 > boxEnd) return result
            itemCount = BinaryIo.readU32Be(b, pos).coerceAtMost(1024L).toInt()
            pos += 4
        }

        for (i in 0 until itemCount) {
            val itemId = if (ver < 2) {
                if (pos + 2 > boxEnd) break
                BinaryIo.readU16Be(b, pos).toLong().also { pos += 2 }
            } else {
                if (pos + 4 > boxEnd) break
                BinaryIo.readU32Be(b, pos).also { pos += 4 }
            }
            var constructionMethod = 0
            if (ver == 1 || ver == 2) {
                if (pos + 2 > boxEnd) break
                constructionMethod = BinaryIo.readU16Be(b, pos) and 0x0F
                pos += 2
            }
            if (pos + 2 + baseOffsetSize + 2 > boxEnd) break
            val dataRefIdx = BinaryIo.readU16Be(b, pos)
            pos += 2
            val baseOffset = if (baseOffsetSize > 0) BinaryIo.readUintBe(b, pos, baseOffsetSize) else 0L
            pos += baseOffsetSize
            val extentCount = BinaryIo.readU16Be(b, pos)
            pos += 2

            val extentEntrySize = indexSize + offsetSize + lengthSize
            if (pos + extentCount.toLong() * extentEntrySize > boxEnd) break
            if (itemId in targetIds && constructionMethod == 0 && dataRefIdx == 0 && extentCount >= 1) {
                val extOffPos = pos + indexSize
                val extOff = if (offsetSize > 0) BinaryIo.readUintBe(b, extOffPos, offsetSize) else 0L
                val extLen = if (lengthSize > 0) BinaryIo.readUintBe(b, extOffPos + offsetSize, lengthSize) else 0L
                result[itemId] = (baseOffset + extOff) to extLen
            }
            pos += extentCount * extentEntrySize
        }
        return result
    }
}

/**
 * Samsung Extensible Format (`SEFH ... SEFT`) 尾部解析器：
 * 仅读取尾部 SEFH 目录与目标条目的头部（零视频载荷进堆），支持 JPEG 尾部及 HEIC `sefd` 盒内部。
 */
internal object SefTrailerParser {

    const val TAG_MOTION_PHOTO_DATA = 0x0A30

    data class SefEntry(
        val tagType: Int,
        val payloadOffset: Long,
        val payloadLength: Long,
        val name: String
    )

    data class SefTrailer(
        val sefhPos: Long,
        val entries: Map<Int, SefEntry>
    )

    fun parse(source: MotionSource, regionStart: Long, regionEnd: Long): SefTrailer? {
        if (regionEnd - regionStart < 24L || regionEnd > source.size) return null
        val tail8 = source.readRange(regionEnd - 8L, 8) ?: return null
        if (tail8.size < 8 || BinaryIo.ascii(tail8, 4, 4) != "SEFT") return null

        val sefhLen = BinaryIo.readU32Le(tail8, 0)
        if (sefhLen < 12L || sefhLen > 1_048_576L) return null
        val sefhPos = regionEnd - 8L - sefhLen
        if (sefhPos < regionStart || sefhPos + 12L > regionEnd - 8L) return null

        val dirBytes = source.readRange(sefhPos, sefhLen.toInt()) ?: return null
        if (dirBytes.size < 12 || BinaryIo.ascii(dirBytes, 0, 4) != "SEFH") return null
        val count = BinaryIo.readU32Le(dirBytes, 8)
        if (count <= 0L || count > 128L || 12L + count * 12L > dirBytes.size) return null

        val entries = HashMap<Int, SefEntry>(count.toInt())
        for (i in 0 until count.toInt()) {
            val eoff = 12 + i * 12
            val tagType = BinaryIo.readU16Le(dirBytes, eoff + 2)
            val relOff = BinaryIo.readU32Le(dirBytes, eoff + 4)
            val entryLen = BinaryIo.readU32Le(dirBytes, eoff + 8)
            val entryStart = sefhPos - relOff
            if (entryStart < regionStart || entryStart + 8L > sefhPos || entryLen < 8L) continue

            val hdr = source.readRange(entryStart, minOf(72L, sefhPos - entryStart).toInt()) ?: continue
            if (hdr.size < 8) continue
            val nameLen = BinaryIo.readU32Le(hdr, 4)
            if (nameLen > 64L || 8L + nameLen > entryLen || 8 + nameLen.toInt() > hdr.size) continue
            val name = BinaryIo.ascii(hdr, 8, nameLen.toInt())
            val payloadOff = entryStart + 8L + nameLen
            val payloadLen = entryLen - 8L - nameLen
            entries[tagType] = SefEntry(tagType, payloadOff, payloadLen, name)
        }
        return SefTrailer(sefhPos, entries)
    }
}

/**
 * XMP / EXIF 轻量元数据提取（纯 Kotlin，无 Android Context 依赖，JVM 单测与设备端完全一致）。
 */
internal object MotionMetadataParser {

    private val EXIF_MAGIC = byteArrayOf('E'.code.toByte(), 'x'.code.toByte(), 'i'.code.toByte(), 'f'.code.toByte(), 0, 0)
    private val XMP_START_A = "<x:xmpmeta".toByteArray(Charsets.US_ASCII)
    private val XMP_START_B = "<xmpmeta".toByteArray(Charsets.US_ASCII)
    private val XMP_END_A = "</x:xmpmeta>".toByteArray(Charsets.US_ASCII)
    private val XMP_END_B = "</xmpmeta>".toByteArray(Charsets.US_ASCII)
    private val RDF_START_A = "<rdf:RDF".toByteArray(Charsets.US_ASCII)
    private val RDF_START_B = "<rdf:Description".toByteArray(Charsets.US_ASCII)
    private val RDF_END_A = "</rdf:RDF>".toByteArray(Charsets.US_ASCII)

    private val MOTION_DISABLED_REGEX = Regex("""\b(?:GCamera:|Camera:)?MotionPhoto\s*=\s*["'](-?\d+)["']""")
    private val MICRO_DISABLED_REGEX = Regex("""\b(?:GCamera:|Camera:)?MicroVideo\s*=\s*["'](-?\d+)["']""")
    private val MICRO_OFFSET_REGEX = Regex("""\b(?:GCamera:)?MicroVideoOffset\s*=\s*["'](\d+)["']""")
    private val OP_VIDEO_LEN_REGEX = Regex("""\bOpCamera:VideoLength\s*=\s*["'](\d+)["']""")
    private val CONTAINER_ITEM_ATTR_REGEX = Regex("""<Container:Item\b[^>]*>""")
    private val CONTAINER_ITEM_LEN_REGEX = Regex("""(?:Item:Length|GContainer:ItemLength)\s*=\s*["'](\d+)["']""")
    private val CONTAINER_ITEM_SEMANTIC_REGEX = Regex("""(?:Item:Semantic|GContainer:ItemSemantic)\s*=\s*["']([^"']+)["']""")
    private val RDF_LI_REGEX = Regex("""<rdf:li\b[^>]*>([\s\S]*?)</rdf:li>""")
    private val CHILD_SEMANTIC_REGEX = Regex("""<(?:Item:Semantic|GContainer:ItemSemantic)\b[^>]*>\s*([^<\s]+)\s*</""")
    private val CHILD_LENGTH_REGEX = Regex("""<(?:Item:Length|GContainer:ItemLength)\b[^>]*>\s*(\d+)\s*</""")

    private val PTS_PATTERNS = listOf(
        Regex("""GCamera:MotionPhotoPresentationTimestampUs\s*=\s*["'](-?\d+)["']"""),
        Regex("""OpCamera:MotionPhotoPrimaryPresentationTimestampUs\s*=\s*["'](-?\d+)["']"""),
        Regex("""GCamera:MicroVideoPresentationTimestampUs\s*=\s*["'](-?\d+)["']""")
    )

    fun extractXmpFromBytes(data: ByteArray): String {
        var xb = BinaryIo.indexOf(data, XMP_START_A)
        if (xb < 0) xb = BinaryIo.indexOf(data, XMP_START_B)
        if (xb >= 0) {
            var xe = BinaryIo.indexOf(data, XMP_END_A, xb)
            val endLen = if (xe >= 0) {
                xe + XMP_END_A.size
            } else {
                xe = BinaryIo.indexOf(data, XMP_END_B, xb)
                if (xe >= 0) xe + XMP_END_B.size else minOf(data.size, xb + 65536)
            }
            return String(data, xb, endLen - xb, Charsets.UTF_8)
        }
        // 兼容无 <x:xmpmeta> 外壳的精简 XMP 片段（如 <rdf:Description .../>）
        var rb = BinaryIo.indexOf(data, RDF_START_A)
        if (rb < 0) rb = BinaryIo.indexOf(data, RDF_START_B)
        if (rb >= 0) {
            val re = BinaryIo.indexOf(data, RDF_END_A, rb)
            val end = if (re >= 0) re + RDF_END_A.size else minOf(data.size, rb + 32768)
            return String(data, rb, end - rb, Charsets.UTF_8)
        }
        return ""
    }

    /** 解析 HEIF `iloc` 指向的 Exif 项（前缀 4 字节 `exif_tiff_header_offset` + `Exif\0\0` 或直接 TIFF 头） */
    fun parseHeifExifItemMake(itemBytes: ByteArray): String {
        val direct = parseExifMakeHint(itemBytes)
        if (direct.isNotEmpty()) return direct
        if (itemBytes.size >= 12) {
            val tiffRel = BinaryIo.readU32Be(itemBytes, 0).toInt()
            val tiffStart = 4 + tiffRel
            if (tiffStart in 4 until itemBytes.size - 8) {
                val fromTiff = parseTiffMakeAt(itemBytes, tiffStart)
                if (fromTiff.isNotEmpty()) return fromTiff
            }
        }
        return ""
    }

    fun parseExifMakeHint(data: ByteArray): String {
        var pos = 0
        while (pos + 14 <= data.size) {
            val idx = BinaryIo.indexOf(data, EXIF_MAGIC, pos)
            if (idx < 0 || idx + 14 > data.size) return ""
            pos = idx + 6
            val make = parseTiffMakeAt(data, idx + 6)
            if (make.isNotEmpty()) return make
        }
        return ""
    }

    private fun parseTiffMakeAt(data: ByteArray, tiffStart: Int): String {
        if (tiffStart + 8 > data.size) return ""
        val bigEndian = when {
            data[tiffStart] == 'M'.code.toByte() && data[tiffStart + 1] == 'M'.code.toByte() -> true
            data[tiffStart] == 'I'.code.toByte() && data[tiffStart + 1] == 'I'.code.toByte() -> false
            else -> return ""
        }
        val ifd0Off = if (bigEndian) BinaryIo.readU32Be(data, tiffStart + 4) else BinaryIo.readU32Le(data, tiffStart + 4)
        if (ifd0Off < 8L || ifd0Off > 1_048_576L) return ""
        val ifd0 = tiffStart + ifd0Off.toInt()
        if (ifd0 + 2 > data.size) return ""
        val count = (if (bigEndian) BinaryIo.readU16Be(data, ifd0) else BinaryIo.readU16Le(data, ifd0)).coerceAtMost(64)
        for (i in 0 until count) {
            val eoff = ifd0 + 2 + i * 12
            if (eoff + 12 > data.size) break
            val tag = if (bigEndian) BinaryIo.readU16Be(data, eoff) else BinaryIo.readU16Le(data, eoff)
            val typ = if (bigEndian) BinaryIo.readU16Be(data, eoff + 2) else BinaryIo.readU16Le(data, eoff + 2)
            val cnt = if (bigEndian) BinaryIo.readU32Be(data, eoff + 4) else BinaryIo.readU32Le(data, eoff + 4)
            if (tag == 0x010F && typ == 2 && cnt in 1L..128L) {
                val strStart = if (cnt <= 4L) {
                    eoff + 8
                } else {
                    val voff = if (bigEndian) BinaryIo.readU32Be(data, eoff + 8) else BinaryIo.readU32Le(data, eoff + 8)
                    tiffStart + voff.toInt()
                }
                if (strStart < 0 || strStart + cnt.toInt() > data.size) continue
                val raw = String(data, strStart, cnt.toInt(), Charsets.ISO_8859_1)
                val clean = raw.substringBefore('\u0000').trim()
                if (clean.isNotEmpty()) return clean
            }
        }
        return ""
    }

    fun normalizeMakeToBrand(make: String): MotionPhotoBrand? {
        val m = make.lowercase()
        if (m.isEmpty()) return null
        return when {
            m.contains("xiaomi") || m.contains("redmi") || m.contains("poco") || m.contains("blackshark") ->
                MotionPhotoBrand.XIAOMI
            m.contains("oppo") || m.contains("oneplus") || m.contains("realme") || m.contains("oplus") ->
                MotionPhotoBrand.OPPO
            m.contains("vivo") || m.contains("iqoo") ->
                MotionPhotoBrand.VIVO
            m.contains("samsung") ->
                MotionPhotoBrand.SAMSUNG
            m.contains("honor") ->
                MotionPhotoBrand.HONOR
            m.contains("huawei") ->
                MotionPhotoBrand.HUAWEI
            m.contains("google") || m.contains("pixel") ->
                MotionPhotoBrand.GOOGLE_PIXEL
            else -> null
        }
    }

    fun isMotionExplicitlyDisabled(xmp: String): Boolean {
        if (xmp.isEmpty()) return false
        val motionAttr = MOTION_DISABLED_REGEX.find(xmp)?.groupValues?.get(1)?.toIntOrNull()
        if (motionAttr != null) return motionAttr <= 0
        val microAttr = MICRO_DISABLED_REGEX.find(xmp)?.groupValues?.get(1)?.toIntOrNull()
        if (microAttr != null && microAttr <= 0) {
            return parseContainerDirectoryMotionLength(xmp) == null
        }
        return false
    }

    fun parseContainerDirectoryMotionLength(xmp: String): Long? {
        if (xmp.isEmpty()) return null
        for (item in CONTAINER_ITEM_ATTR_REGEX.findAll(xmp)) {
            val tag = item.value
            val sem = CONTAINER_ITEM_SEMANTIC_REGEX.find(tag)?.groupValues?.get(1)
            val isMotion = sem?.equals("MotionPhoto", ignoreCase = true) == true ||
                (sem == null && tag.contains("MotionPhoto", ignoreCase = true))
            if (!isMotion) continue
            val length = CONTAINER_ITEM_LEN_REGEX.find(tag)?.groupValues?.get(1)?.toLongOrNull() ?: continue
            if (length > 0L) return length
        }
        for (li in RDF_LI_REGEX.findAll(xmp)) {
            val body = li.groupValues[1]
            val sem = CHILD_SEMANTIC_REGEX.find(body)?.groupValues?.get(1) ?: continue
            if (!sem.equals("MotionPhoto", ignoreCase = true)) continue
            val length = CHILD_LENGTH_REGEX.find(body)?.groupValues?.get(1)?.toLongOrNull() ?: continue
            if (length > 0L) return length
        }
        return null
    }

    fun parseMicroVideoOffset(xmp: String): Long? {
        if (xmp.isEmpty()) return null
        val microDisabled = MICRO_DISABLED_REGEX.find(xmp)?.groupValues?.get(1)?.toIntOrNull()?.let { it <= 0 } == true
        if (microDisabled) return null
        return MICRO_OFFSET_REGEX.find(xmp)?.groupValues?.get(1)?.toLongOrNull()?.takeIf { it > 0L }
    }

    fun parseOpVideoLength(xmp: String): Long? {
        if (xmp.isEmpty()) return null
        return OP_VIDEO_LEN_REGEX.find(xmp)?.groupValues?.get(1)?.toLongOrNull()?.takeIf { it > 0L }
    }

    fun parseXmpPtsUs(xmp: String): Long {
        if (xmp.isEmpty()) return 0L
        for (pat in PTS_PATTERNS) {
            val v = pat.find(xmp)?.groupValues?.get(1)?.toLongOrNull()
            if (v != null && v > 0L) return v
        }
        return 0L
    }
}

/**
 * 一次探测生命周期内共享的只读上下文（只解析头部与顶层 box 一次，供各解耦策略复用）。
 */
internal class MotionProbeContext(
    val source: MotionSource,
    val isJpeg: Boolean,
    val isIsoBmff: Boolean,
    val topBoxes: List<IsoBmffBoxWalker.Box>,
    val xmp: String,
    val makeBrand: MotionPhotoBrand?,
    val ptsUs: Long
) {
    val size: Long get() = source.size
    val dirLength: Long? = MotionMetadataParser.parseContainerDirectoryMotionLength(xmp)
    val microLength: Long? = MotionMetadataParser.parseMicroVideoOffset(xmp)
    val opLength: Long? = MotionMetadataParser.parseOpVideoLength(xmp)

    private val ftypNeedle = byteArrayOf('f'.code.toByte(), 't'.code.toByte(), 'y'.code.toByte(), 'p'.code.toByte())

    /**
     * 按 XMP 声明长度定位并强校验内嵌 MP4：
     * 1. O(1) 精确校验 `size - declaredLen`；
     * 2. 允许 ±4KB 偏差窗口扫描最近的合法 `ftyp`（彻底移除旧版 128B EOI 间隙限制，兼容 Pixel 6 的 5,635B 间隙）。
     */
    fun resolveDeclaredLength(declaredLen: Long): Mp4BoxValidator.Bounds? {
        if (declaredLen <= 64L || declaredLen >= size) return null
        val guess = size - declaredLen
        Mp4BoxValidator.validate(source, guess, size)?.let { return it }

        val winStart = maxOf(4L, guess - 4096L)
        val winEnd = minOf(size, guess + 4096L + 16L)
        val winLen = (winEnd - winStart).toInt()
        if (winLen < 12) return null
        val win = source.readRange(winStart, winLen) ?: return null

        var idx = 4
        var best: Mp4BoxValidator.Bounds? = null
        var bestDist = Long.MAX_VALUE
        while (idx <= win.size - 8) {
            val pos = BinaryIo.indexOf(win, ftypNeedle, idx, win.size - 4)
            if (pos < 0) break
            val boxStart = winStart + (pos - 4)
            val cand = Mp4BoxValidator.validate(source, boxStart, size)
            if (cand != null) {
                val dist = kotlin.math.abs(cand.offset - guess)
                if (dist < bestDist) {
                    bestDist = dist
                    best = cand
                }
            }
            idx = pos + 4
        }
        return best
    }
}
