package com.agallary.av.media.motion

import com.agallary.av.media.MotionPhoto
import com.agallary.av.media.MotionPhotoBrand
import com.agallary.av.media.MotionPhotoProtocol

/**
 * 7 大手机品牌单文件实况照片解耦策略接口。
 * 每个策略独立判定、独立校验，严禁跨品牌耦合。
 */
internal interface MotionPhotoStrategy {
    fun detect(ctx: MotionProbeContext): MotionPhoto.Segment?
}

internal object MotionPhotoPipeline {

    private const val JPEG_HEAD_SCAN_BYTES = 512 * 1024

    /**
     * 严格有序的解耦策略管线（详见 MOTION_PHOTO_SPEC.md §3.4）：
     * 1. HuaweiHonorLiveFooterStrategy（JPEG & HEIC 末尾 `free` 盒 `LIVE_` ASCII 尾标）
     * 2. IsoBmffMotionStrategy（HEIC/AVIF 专属 `mpvd`/`sefd`，不落入 JPEG 策略）
     * 3. OppoOLiveJpegStrategy（`OpCamera:` / `ns.oplus.com` / OPPO Make）
     * 4. VivoSingleJpegStrategy（`vivoMediaExtInfo`+`cameralbum!` 或 vivo Make）
     * 5. XiaomiJpegStrategy（强 Xiaomi/MiCamera 门禁，必须在 Samsung SEF 之前截断双层 mpv3 耦合）
     * 6. SamsungSefJpegStrategy（`SEFH..SEFT` 0x0A30 `MotionPhoto_Data`）
     * 7. GoogleStandardJpegStrategy（标准 V2 Container:Directory & V1 MicroVideoOffset）
     * 8. GenericTailScanFallbackStrategy（无 XMP/无 SEF 的 128MB 分块兜底）
     */
    private val STRATEGIES: List<MotionPhotoStrategy> = listOf(
        HuaweiHonorLiveFooterStrategy,
        IsoBmffMotionStrategy,
        OppoOLiveJpegStrategy,
        VivoSingleJpegStrategy,
        XiaomiJpegStrategy,
        SamsungSefJpegStrategy,
        GoogleStandardJpegStrategy,
        GenericTailScanFallbackStrategy
    )

    fun detect(source: MotionSource): MotionPhoto.Segment? {
        val size = source.size
        if (size < 256L) return null
        val magic = source.readRange(0L, 16) ?: return null
        if (magic.size < 12) return null

        val isJpeg = (magic[0].toInt() and 0xFF) == 0xFF && (magic[1].toInt() and 0xFF) == 0xD8
        val isIsoBmff = magic.size >= 16 && BinaryIo.ascii(magic, 4, 4) == "ftyp"
        if (!isJpeg && !isIsoBmff) return null

        var topBoxes: List<IsoBmffBoxWalker.Box> = emptyList()
        val xmp: String
        val makeStr: String

        if (isIsoBmff) {
            topBoxes = IsoBmffBoxWalker.scanTopLevel(source)
            // Stage 0 负样本硬拦截：动图序列（msf1 / avis / 顶层 moov）绝不是单文件实况照片
            if (IsoBmffBoxWalker.isAnimatedSequence(source, topBoxes)) return null
            val isoMeta = IsoBmffBoxWalker.extractMetaItems(source, topBoxes)
            xmp = isoMeta.xmp
            makeStr = isoMeta.makeHint
        } else {
            val headLen = minOf(size, JPEG_HEAD_SCAN_BYTES.toLong()).toInt()
            val head = source.readRange(0L, headLen) ?: return null
            xmp = MotionMetadataParser.extractXmpFromBytes(head)
            makeStr = MotionMetadataParser.parseExifMakeHint(head)
        }

        if (MotionMetadataParser.isMotionExplicitlyDisabled(xmp)) return null

        val ctx = MotionProbeContext(
            source = source,
            isJpeg = isJpeg,
            isIsoBmff = isIsoBmff,
            topBoxes = topBoxes,
            xmp = xmp,
            makeBrand = MotionMetadataParser.normalizeMakeToBrand(makeStr),
            ptsUs = MotionMetadataParser.parseXmpPtsUs(xmp)
        )

        for (strategy in STRATEGIES) {
            strategy.detect(ctx)?.let { return it }
            // ISOBMFF 在 Strategy 2 后终止，绝不落入 JPEG 专属策略
            if (isIsoBmff && strategy === IsoBmffMotionStrategy) return null
        }
        return null
    }
}

/** 策略 1：华为 EMUI/HarmonyOS & 荣耀 MagicOS 末尾 `LIVE_<len>` 60B（含兼容 40B/20B/80B）ASCII 尾标（JPEG & HEIC `free` 盒） */
internal object HuaweiHonorLiveFooterStrategy : MotionPhotoStrategy {
    private val HIHONOR_MARKER = "HiHonor_".toByteArray(Charsets.US_ASCII)
    private val FTYP_MARKER = byteArrayOf('f'.code.toByte(), 't'.code.toByte(), 'y'.code.toByte(), 'p'.code.toByte())

    override fun detect(ctx: MotionProbeContext): MotionPhoto.Segment? {
        val n = ctx.size
        if (n < 80L) return null
        val tail60 = ctx.source.readRange(n - 60L, 60) ?: return null
        if (tail60.size < 60) return null

        val tag20 = BinaryIo.ascii(tail60, 0, 20).trimEnd(' ', '\u0000')
        val live20 = BinaryIo.ascii(tail60, 40, 20).trimEnd(' ', '\u0000')
        if (!live20.startsWith("LIVE_")) return null
        val rawLen = live20.substring(5).toLongOrNull() ?: return null
        if (rawLen <= 64L) return null

        // 标准 60B 尾标优先（含华为/荣耀 v6_f / v2_f 及 60B 零填充最小尾标），再兼容 40B / 20B / 80B 尾标
        val footerSizes = intArrayOf(60, 40, 20, 80)
        val candLens = longArrayOf(rawLen - 20L, rawLen)

        for (footerSize in footerSizes) {
            val videoMaxEnd = n - footerSize
            if (videoMaxEnd <= 64L) continue
            for (candLen in candLens) {
                if (candLen <= 64L) continue
                val vidOff = videoMaxEnd - candLen
                if (vidOff < 16L) continue
                val bounds = Mp4BoxValidator.validate(ctx.source, vidOff, videoMaxEnd)
                    ?: calibrateNearFtyp(ctx.source, vidOff, videoMaxEnd)
                    ?: continue

                val preStart = maxOf(0L, bounds.offset - 4096L)
                val preLen = (bounds.offset - preStart).toInt()
                val hasHiHonor = preLen > 0 && ctx.source.readRange(preStart, preLen)
                    ?.let { BinaryIo.contains(it, HIHONOR_MARKER) } == true

                val isHonor = (footerSize == 60 && tag20.startsWith("v2_f")) ||
                    ctx.makeBrand == MotionPhotoBrand.HONOR ||
                    hasHiHonor

                val protocol = when {
                    ctx.isIsoBmff && isHonor -> MotionPhotoProtocol.HONOR_HEIC_FREE_LIVE
                    ctx.isIsoBmff -> MotionPhotoProtocol.HUAWEI_HEIC_FREE_LIVE
                    isHonor -> MotionPhotoProtocol.HONOR_LIVE_FOOTER
                    else -> MotionPhotoProtocol.HUAWEI_LIVE_FOOTER
                }
                return MotionPhoto.Segment(
                    offset = bounds.offset,
                    length = bounds.length,
                    brand = if (isHonor) MotionPhotoBrand.HONOR else MotionPhotoBrand.HUAWEI,
                    protocol = protocol,
                    presentationTimestampUs = ctx.ptsUs,
                    trailingBytesTrimmed = n - bounds.end
                )
            }
        }
        return null
    }

    /** 兼容华为真实 EMUI v3_f31_c 的 `LIVE_<len+21>` +1B 偏移漂移（在 ±64B 窗口内校准合法 ftyp） */
    private fun calibrateNearFtyp(source: MotionSource, guessOff: Long, videoMaxEnd: Long): Mp4BoxValidator.Bounds? {
        val winStart = maxOf(4L, guessOff - 64L)
        val winEnd = minOf(videoMaxEnd, guessOff + 64L + 12L)
        val winLen = (winEnd - winStart).toInt()
        if (winLen < 12) return null
        val win = source.readRange(winStart, winLen) ?: return null
        var idx = 4
        while (idx <= win.size - 8) {
            val pos = BinaryIo.indexOf(win, FTYP_MARKER, idx, win.size - 4)
            if (pos < 0) break
            val cand = Mp4BoxValidator.validate(source, winStart + (pos - 4), videoMaxEnd)
            if (cand != null) return cand
            idx = pos + 4
        }
        return null
    }
}

/** 策略 2：HEIC / AVIF ISOBMFF 盒图解耦策略（2A: `mpvd`；2B: 三星 S20 旧版 `sefd`；2C: XMP 声明的盒外尾接 MP4） */
internal object IsoBmffMotionStrategy : MotionPhotoStrategy {
    private val LPEX_MARKER = "lpex".toByteArray(Charsets.US_ASCII)

    override fun detect(ctx: MotionProbeContext): MotionPhoto.Segment? {
        if (!ctx.isIsoBmff) return null
        val mpvdBox = ctx.topBoxes.firstOrNull { it.type == "mpvd" }
        val sefdBox = ctx.topBoxes.firstOrNull { it.type == "sefd" }

        // 2A：标准 / 三星 One UI / OPPO / 小米 / vivo 顶层 `mpvd` 盒（自动忽略损坏的 XMP Item:Length=80 与嵌套 `sefd`）
        if (mpvdBox != null) {
            val bounds = Mp4BoxValidator.validate(ctx.source, mpvdBox.payloadStart, mpvdBox.end)
            if (bounds != null) {
                val hasNestedSefd = if (bounds.end + 8L <= mpvdBox.end) {
                    ctx.source.readRange(bounds.end + 4L, 4)?.let { BinaryIo.ascii(it, 0, 4) == "sefd" } == true
                } else false
                val hasSefd = sefdBox != null || hasNestedSefd

                val (brand, protocol) = when {
                    ctx.xmp.contains("OpCamera:") || ctx.xmp.contains("ns.oplus.com") || ctx.makeBrand == MotionPhotoBrand.OPPO ->
                        MotionPhotoBrand.OPPO to MotionPhotoProtocol.OPPO_OLIVE_HEIC
                    ctx.makeBrand == MotionPhotoBrand.XIAOMI || ctx.xmp.contains("MiCamera:") || ctx.xmp.contains("ns.xiaomi.com") ->
                        MotionPhotoBrand.XIAOMI to MotionPhotoProtocol.XIAOMI_HYPEROS_HEIC
                    ctx.makeBrand == MotionPhotoBrand.VIVO || Mp4BoxValidator.containsMarkerInMoov(ctx.source, bounds, LPEX_MARKER) ->
                        MotionPhotoBrand.VIVO to MotionPhotoProtocol.VIVO_SINGLE_HEIC
                    hasSefd || ctx.makeBrand == MotionPhotoBrand.SAMSUNG ->
                        MotionPhotoBrand.SAMSUNG to MotionPhotoProtocol.SAMSUNG_MPVD_SEFD_HEIC
                    else ->
                        (ctx.makeBrand ?: MotionPhotoBrand.GOOGLE_PIXEL) to MotionPhotoProtocol.GOOGLE_MPVD_HEIC
                }
                return MotionPhoto.Segment(
                    offset = bounds.offset,
                    length = bounds.length,
                    brand = brand,
                    protocol = protocol,
                    presentationTimestampUs = ctx.ptsUs,
                    trailingBytesTrimmed = ctx.size - bounds.end
                )
            }
        }

        // 2B：三星 Galaxy S20 旧版 HEIC（无 XMP、无 `mpvd`，MP4 直接藏在顶层 `sefd` 盒内 0x0A30）
        if (sefdBox != null) {
            val sef = SefTrailerParser.parse(ctx.source, sefdBox.payloadStart, sefdBox.end)
            val entry = sef?.entries?.get(SefTrailerParser.TAG_MOTION_PHOTO_DATA)
            if (entry != null) {
                val bounds = Mp4BoxValidator.validate(
                    ctx.source,
                    entry.payloadOffset,
                    minOf(ctx.size, entry.payloadOffset + entry.payloadLength)
                )
                if (bounds != null) {
                    return MotionPhoto.Segment(
                        offset = bounds.offset,
                        length = bounds.length,
                        brand = MotionPhotoBrand.SAMSUNG,
                        protocol = MotionPhotoProtocol.SAMSUNG_SEFD_LEGACY_HEIC,
                        presentationTimestampUs = ctx.ptsUs,
                        trailingBytesTrimmed = ctx.size - bounds.end
                    )
                }
            }
        }

        // 2C：极少数 HEIC/AVIF 无 `mpvd` 而在最后一个顶层盒之后直接追加 MP4（仅当 XMP 明确声明长度）
        val declared = ctx.dirLength ?: ctx.microLength
        if (declared != null) {
            val bounds = ctx.resolveDeclaredLength(declared)
            if (bounds != null) {
                val (brand, protocol) = when {
                    ctx.xmp.contains("OpCamera:") || ctx.xmp.contains("ns.oplus.com") || ctx.makeBrand == MotionPhotoBrand.OPPO ->
                        MotionPhotoBrand.OPPO to MotionPhotoProtocol.OPPO_OLIVE_HEIC
                    ctx.makeBrand == MotionPhotoBrand.XIAOMI || ctx.xmp.contains("MiCamera:") || ctx.xmp.contains("ns.xiaomi.com") ->
                        MotionPhotoBrand.XIAOMI to MotionPhotoProtocol.XIAOMI_HYPEROS_HEIC
                    ctx.makeBrand == MotionPhotoBrand.VIVO ->
                        MotionPhotoBrand.VIVO to MotionPhotoProtocol.VIVO_SINGLE_HEIC
                    else ->
                        (ctx.makeBrand ?: MotionPhotoBrand.GOOGLE_PIXEL) to MotionPhotoProtocol.GOOGLE_MPVD_HEIC
                }
                return MotionPhoto.Segment(
                    offset = bounds.offset,
                    length = bounds.length,
                    brand = brand,
                    protocol = protocol,
                    presentationTimestampUs = ctx.ptsUs,
                    trailingBytesTrimmed = ctx.size - bounds.end
                )
            }
        }

        return null
    }
}

/** 策略 3：OPPO / OnePlus / Realme ColorOS OLive Photo（JPEG，严格限定 OpCamera / oplus 命名空间，避免把一加 GCam 拍的标准 V2 误标为 OLive） */
internal object OppoOLiveJpegStrategy : MotionPhotoStrategy {
    override fun detect(ctx: MotionProbeContext): MotionPhoto.Segment? {
        if (!ctx.isJpeg) return null
        val isOppoOLive = ctx.xmp.contains("OpCamera:") ||
            ctx.xmp.contains("ns.oplus.com") ||
            ctx.opLength != null
        if (!isOppoOLive) return null

        // ColorOS 16 双流实况必须先尝试 dirLength 再尝试 opLength，由 Mp4BoxValidator 精准截取主视频流
        for (candLen in listOfNotNull(ctx.dirLength, ctx.opLength)) {
            val bounds = ctx.resolveDeclaredLength(candLen) ?: continue
            return MotionPhoto.Segment(
                offset = bounds.offset,
                length = bounds.length,
                brand = MotionPhotoBrand.OPPO,
                protocol = MotionPhotoProtocol.OPPO_OLIVE_V2,
                presentationTimestampUs = ctx.ptsUs,
                trailingBytesTrimmed = ctx.size - bounds.end
            )
        }
        return null
    }
}

/** 策略 4：vivo / iQOO OriginOS 单文件实况（JPEG，支持 VCamera 命名空间及 2KB+ vivo uuid 尾标自动剥离） */
internal object VivoSingleJpegStrategy : MotionPhotoStrategy {
    private val VIVO_EXT_MARKER = "vivoMediaExtInfo".toByteArray(Charsets.US_ASCII)
    private val VIVO_ALBUM_MARKER = "cameralbum!".toByteArray(Charsets.US_ASCII)
    private val VIVO_MAGIC = byteArrayOf(
        0x1B, 0x2A, 0x39, 0x48, 0x57, 0x66, 0x75,
        0x84.toByte(), 0x93.toByte(), 0xA2.toByte(), 0xB3.toByte()
    )

    override fun detect(ctx: MotionProbeContext): MotionPhoto.Segment? {
        if (!ctx.isJpeg) return null
        val declared = ctx.dirLength ?: ctx.microLength ?: return null

        val tailStart = maxOf(0L, ctx.size - 16384L)
        val tail = ctx.source.readRange(tailStart, (ctx.size - tailStart).toInt())
        val hasVivoTrailer = tail != null &&
            BinaryIo.contains(tail, VIVO_ALBUM_MARKER) &&
            (BinaryIo.contains(tail, VIVO_EXT_MARKER) || BinaryIo.contains(tail, VIVO_MAGIC))
        val hasVivoXmp = ctx.xmp.contains("VCamera:") || ctx.xmp.contains("ns.vivo.com")

        if (!hasVivoTrailer && !hasVivoXmp && ctx.makeBrand != MotionPhotoBrand.VIVO) return null

        val bounds = ctx.resolveDeclaredLength(declared) ?: return null
        return MotionPhoto.Segment(
            offset = bounds.offset,
            length = bounds.length,
            brand = MotionPhotoBrand.VIVO,
            protocol = MotionPhotoProtocol.VIVO_SINGLE_V2,
            presentationTimestampUs = ctx.ptsUs,
            trailingBytesTrimmed = ctx.size - bounds.end
        )
    }
}

/**
 * 策略 5：小米 / Redmi / POCO（HyperOS V2 双层 SEF mpv3 + MIUI 旧版 V1）。
 * 强解耦防线：必须排在 SamsungSefJpegStrategy 之前，且受 EXIF Make / MiCamera 严格门禁保护，
 * 避免 HyperOS 附带的 75B SEF mpv3 尾标被误归类到三星分支。
 */
internal object XiaomiJpegStrategy : MotionPhotoStrategy {
    override fun detect(ctx: MotionProbeContext): MotionPhoto.Segment? {
        if (!ctx.isJpeg) return null
        val isXiaomi = ctx.makeBrand == MotionPhotoBrand.XIAOMI ||
            ctx.xmp.contains("MiCamera:") ||
            ctx.xmp.contains("ns.xiaomi.com")
        if (!isXiaomi) return null

        ctx.dirLength?.let { len ->
            ctx.resolveDeclaredLength(len)?.let { bounds ->
                return MotionPhoto.Segment(
                    offset = bounds.offset,
                    length = bounds.length,
                    brand = MotionPhotoBrand.XIAOMI,
                    protocol = MotionPhotoProtocol.XIAOMI_HYPEROS_V2,
                    presentationTimestampUs = ctx.ptsUs,
                    trailingBytesTrimmed = ctx.size - bounds.end
                )
            }
        }
        ctx.microLength?.let { len ->
            ctx.resolveDeclaredLength(len)?.let { bounds ->
                return MotionPhoto.Segment(
                    offset = bounds.offset,
                    length = bounds.length,
                    brand = MotionPhotoBrand.XIAOMI,
                    protocol = MotionPhotoProtocol.XIAOMI_MICROVIDEO_V1,
                    presentationTimestampUs = ctx.ptsUs,
                    trailingBytesTrimmed = ctx.size - bounds.end
                )
            }
        }
        return null
    }
}

/** 策略 6：三星 Galaxy JPEG SEF（无 XMP 旧版 & One UI mpv2/mpv3 双层 JPEG） */
internal object SamsungSefJpegStrategy : MotionPhotoStrategy {
    override fun detect(ctx: MotionProbeContext): MotionPhoto.Segment? {
        if (!ctx.isJpeg) return null
        val sef = SefTrailerParser.parse(ctx.source, 0L, ctx.size) ?: return null
        val entry = sef.entries[SefTrailerParser.TAG_MOTION_PHOTO_DATA] ?: return null
        val maxEnd = minOf(sef.sefhPos, entry.payloadOffset + entry.payloadLength)
        val bounds = Mp4BoxValidator.validate(ctx.source, entry.payloadOffset, maxEnd) ?: return null

        val brand = when (ctx.makeBrand) {
            MotionPhotoBrand.XIAOMI, MotionPhotoBrand.OPPO, MotionPhotoBrand.VIVO -> ctx.makeBrand
            else -> MotionPhotoBrand.SAMSUNG
        }
        return MotionPhoto.Segment(
            offset = bounds.offset,
            length = bounds.length,
            brand = brand,
            protocol = MotionPhotoProtocol.SAMSUNG_SEF_JPEG,
            presentationTimestampUs = ctx.ptsUs,
            trailingBytesTrimmed = ctx.size - bounds.end
        )
    }
}

/** 策略 7：Google Pixel / 标准 Android Motion Photo V2 & MicroVideo V1（含 UltraHDR 3-item 与 Pixel 6 大间隙） */
internal object GoogleStandardJpegStrategy : MotionPhotoStrategy {
    override fun detect(ctx: MotionProbeContext): MotionPhoto.Segment? {
        if (!ctx.isJpeg) return null
        val brand = ctx.makeBrand ?: MotionPhotoBrand.GOOGLE_PIXEL

        ctx.dirLength?.let { len ->
            ctx.resolveDeclaredLength(len)?.let { bounds ->
                return MotionPhoto.Segment(
                    offset = bounds.offset,
                    length = bounds.length,
                    brand = brand,
                    protocol = MotionPhotoProtocol.GOOGLE_MOTION_V2,
                    presentationTimestampUs = ctx.ptsUs,
                    trailingBytesTrimmed = ctx.size - bounds.end
                )
            }
        }
        ctx.microLength?.let { len ->
            ctx.resolveDeclaredLength(len)?.let { bounds ->
                return MotionPhoto.Segment(
                    offset = bounds.offset,
                    length = bounds.length,
                    brand = brand,
                    protocol = MotionPhotoProtocol.GOOGLE_MICROVIDEO_V1,
                    presentationTimestampUs = ctx.ptsUs,
                    trailingBytesTrimmed = ctx.size - bounds.end
                )
            }
        }
        return null
    }
}

/**
 * 策略 8：兜底尾扫（仅 JPEG，上限 128MB，1MB 分块倒扫）。
 * 必须同时满足：强 MP4 容器校验（ftyp+moov/moof+mdat）+ ftyp 前 4KB 内存在 JPEG EOI（FFD9）。
 */
internal object GenericTailScanFallbackStrategy : MotionPhotoStrategy {
    private const val MAX_SCAN_BYTES = 128L * 1024L * 1024L
    private const val CHUNK_BYTES = 1024 * 1024
    private const val OVERLAP_BYTES = 256
    private const val EOI_SEARCH_WINDOW = 4096

    override fun detect(ctx: MotionProbeContext): MotionPhoto.Segment? {
        if (!ctx.isJpeg || ctx.size < 4096L) return null
        val scanFloor = maxOf(4L, ctx.size - MAX_SCAN_BYTES)
        var winEnd = ctx.size

        while (winEnd > scanFloor) {
            val winStart = maxOf(0L, winEnd - CHUNK_BYTES)
            val len = (winEnd - winStart).toInt()
            if (len < 16) break
            val buf = ctx.source.readRange(winStart, len) ?: break

            val minLocal = if (winStart > 0L) 16 else 4
            var i = buf.size - 8
            while (i >= minLocal) {
                if (buf[i] == 'f'.code.toByte() && buf[i + 1] == 't'.code.toByte() &&
                    buf[i + 2] == 'y'.code.toByte() && buf[i + 3] == 'p'.code.toByte()
                ) {
                    val boxGlobal = winStart + (i - 4)
                    if (boxGlobal >= 4L) {
                        val bounds = Mp4BoxValidator.validate(ctx.source, boxGlobal, ctx.size)
                        if (bounds != null && hasJpegEoiBefore(ctx.source, bounds.offset)) {
                            return MotionPhoto.Segment(
                                offset = bounds.offset,
                                length = bounds.length,
                                brand = ctx.makeBrand ?: MotionPhotoBrand.GENERIC,
                                protocol = MotionPhotoProtocol.GENERIC_TAIL_SCAN,
                                presentationTimestampUs = ctx.ptsUs,
                                trailingBytesTrimmed = ctx.size - bounds.end
                            )
                        }
                    }
                }
                i--
            }
            if (winStart <= scanFloor || winStart == 0L) break
            winEnd = winStart + OVERLAP_BYTES
        }
        return null
    }

    private fun hasJpegEoiBefore(source: MotionSource, boxOffset: Long): Boolean {
        val searchStart = maxOf(0L, boxOffset - EOI_SEARCH_WINDOW)
        val searchLen = (boxOffset - searchStart).toInt()
        if (searchLen < 2) return false
        val pre = source.readRange(searchStart, searchLen) ?: return false
        for (p in pre.size - 1 downTo 1) {
            if ((pre[p - 1].toInt() and 0xFF) == 0xFF && (pre[p].toInt() and 0xFF) == 0xD9) {
                return true
            }
        }
        return false
    }
}
