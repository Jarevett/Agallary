package com.agallary.decode

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.ColorSpace
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Rect
import com.agallary.util.AppLog
import java.io.ByteArrayOutputStream
import kotlin.math.roundToInt

/**
 * 纯 `libdav1d` + `libhdrjni` AVIF 软件解码器（2.0.0 彻底替代 8.97 MiB `avif-coder`）。
 *
 * 完整覆盖：
 * 1. 单帧 `av01` AVIF（8/10/12-bit、4:2:0/4:2:2/4:4:4/灰度、Alpha 辅助面、Display-P3、PQ/HLG 缩略图色调映射、`irot`/`imir`）；
 * 2. 多块 `grid` AVIF（逐块用 `libdav1d` 解码并直接拼合到目标分辨率位图，零整图爆内存）；
 * 3. `avis` 序列容器（首帧静态回退 + 完整 `moov`/`trak` 样本表解析供 [AvifAnimatedDrawable] 逐帧播放）；
 * 4. 单 OBU 直解（供 [AvifTiledRegionDecoder] 零容器重封装直接解码单个 grid 瓦片）。
 */
object AvifSoftwareDecoder {

    /** 检查 ISO BMFF `ftyp` 是否为 AVIF / AVIS 图像 */
    fun isSupportedImage(bytes: ByteArray): Boolean {
        if (bytes.size < 12) return false
        val ftypSize = u32(bytes, 0)
        if (ftypSize < 12L || ascii(bytes, 4, 4) != "ftyp") return false
        val end = ftypSize.coerceAtMost(bytes.size.toLong()).toInt()
        val major = ascii(bytes, 8, 4)
        if (major == "avif" || major == "avis") return true
        var hasMsf1OrMif1 = (major == "msf1" || major == "mif1")
        var p = 16
        while (p + 4 <= end) {
            val brand = ascii(bytes, p, 4)
            if (brand == "avif" || brand == "avis") return true
            if (brand == "msf1" || brand == "mif1") hasMsf1OrMif1 = true
            p += 4
        }
        if (hasMsf1OrMif1) {
            val scanLimit = minOf(bytes.size, 8192)
            val hasHevc = containsTag(bytes, "hvc1", scanLimit) ||
                containsTag(bytes, "hev1", scanLimit) ||
                containsTag(bytes, "hvcC", scanLimit)
            val hasAv1 = containsTag(bytes, "av01", scanLimit) ||
                containsTag(bytes, "av1C", scanLimit)
            if (hasAv1 && !hasHevc) return true
        }
        return false
    }

    private fun containsTag(data: ByteArray, tag: String, limit: Int): Boolean {
        val needle = tag.toByteArray(Charsets.US_ASCII)
        val last = minOf(limit, data.size) - needle.size
        var i = 0
        while (i <= last) {
            if (data[i] == needle[0] && data[i + 1] == needle[1] &&
                data[i + 2] == needle[2] && data[i + 3] == needle[3]
            ) return true
            i++
        }
        return false
    }

    /** 快速取 AVIF 展示宽高（1–2ms 纯头部解析，不解码像素） */
    fun getSize(bytes: ByteArray): Pair<Int, Int>? {
        val fast = runCatching { AvifProbe.inspectFast(bytes) }.getOrNull()
        if (fast != null && fast.width > 0 && fast.height > 0) {
            return fast.width to fast.height
        }
        val track = runCatching { AvifTrackParser.parse(bytes) }.getOrNull()
        if (track != null && track.width > 0 && track.height > 0) {
            return track.width to track.height
        }
        return null
    }

    /** 直接解码单个 AV1 OBU（供 AvifTiledRegionDecoder 单块软解，跳过假容器重封装） */
    fun decodeObu(
        primaryObu: ByteArray,
        alphaObu: ByteArray? = null,
        colrPayload: ByteArray? = null,
        targetW: Int = 0,
        targetH: Int = 0,
        useRgb565: Boolean = false
    ): Bitmap? {
        val color = colrPayload?.let { parseNclx(it) }
        val hasNclx = color?.hasNclx == true
        return HdrNativeDecoder.decodeAv1ObuSdr(
            primaryObu = primaryObu,
            alphaObu = alphaObu,
            primaries = if (hasNclx) color!!.primaries else 2,
            transfer = if (hasNclx) color!!.transfer else 2,
            matrix = if (hasNclx) color!!.matrix else 2,
            colorRange = if (hasNclx) (if (color!!.fullRange) 1 else 0) else -1,
            targetW = targetW,
            targetH = targetH,
            useRgb565 = useRgb565
        )
    }

    /**
     * 解码完整 AVIF 字节流（自动支持单帧 `av01`、多块 `grid`、以及 `avis` 序列首帧）。
     *
     * @param targetW 目标展示宽（<=0 表示原尺寸）
     * @param targetH 目标展示高（<=0 表示原尺寸）
     * @param useRgb565 无透明通道时是否输出 RGB_565 省一半内存
     */
    fun decode(
        bytes: ByteArray,
        targetW: Int = 0,
        targetH: Int = 0,
        useRgb565: Boolean = false,
        colorHint: AvifProbe.ColorInfo? = null,
        preferP3: Boolean = false,
        parsedHint: AvifItemExtractor.Result? = null,
        maxThreads: Int = 4
    ): Bitmap? {
        val color = colorHint ?: runCatching { AvifProbe.colorInfo(bytes) }.getOrNull()
        val hasNclx = color?.hasNclx == true
        val primaries = if (hasNclx) color!!.primaries else 2
        val transfer = if (hasNclx) color!!.transfer else 2
        val matrix = if (hasNclx) color!!.matrix else 2
        val colorRange = if (hasNclx) (if (color!!.fullRange) 1 else 0) else -1

        // 路径 A：单帧 av01 主图（零 OBU 拷贝切片 + 原地融合 irot/imir + 多核 dav1d & LUT 转换）
        val single = parsedHint ?: runCatching { AvifItemExtractor.parse(bytes) }.getOrNull()
        if (single != null) {
            val priSlice = HdrNativeDecoder.resolveObuSlice(bytes, single.primary)
            if (priSlice != null) {
                val alphaSlice = single.alpha?.let { HdrNativeDecoder.resolveObuSlice(bytes, it) }
                val swapped = single.primary.rotationDegrees % 180 != 0
                val rawReqW = if (swapped) targetH else targetW
                val rawReqH = if (swapped) targetW else targetH
                val bmp = HdrNativeDecoder.decodeAv1ObuSdrSlice(
                    primaryBuf = priSlice.first,
                    primaryOffset = priSlice.second,
                    primaryLength = priSlice.third,
                    alphaBuf = alphaSlice?.first,
                    alphaOffset = alphaSlice?.second ?: 0,
                    alphaLength = alphaSlice?.third ?: 0,
                    primaries = primaries,
                    transfer = transfer,
                    matrix = matrix,
                    colorRange = colorRange,
                    targetW = rawReqW,
                    targetH = rawReqH,
                    rotDeg = single.primary.rotationDegrees,
                    mirrorAxis = single.primary.mirrorAxis,
                    maxThreads = maxThreads,
                    useRgb565 = useRgb565 && alphaSlice == null,
                    preferP3 = preferP3
                )
                if (bmp != null) return bmp
            }
        }

        // 路径 B：多块 grid AVIF（原生多线程 C++ 并行解码，零中间位图）
        val gridBmp = runCatching {
            decodeGrid(bytes, primaries, transfer, matrix, colorRange, targetW, targetH, useRgb565, preferP3)
        }.onFailure {
            AppLog.w("[AVIF] grid decode failed: ${it.message}")
        }.getOrNull()
        if (gridBmp != null) return gridBmp

        // 路径 C：avis 动图序列（解码第 0 帧作为静态图/缩略图）
        val track = runCatching { AvifTrackParser.parse(bytes) }.getOrNull()
        if (track != null && track.samples.isNotEmpty()) {
            val s0 = track.samples[0]
            if (s0.offset >= 0 && s0.offset + s0.size <= bytes.size) {
                val a0 = track.alphaSamples?.getOrNull(0)?.takeIf { (ao, asz) ->
                    ao >= 0 && asz > 0 && ao + asz <= bytes.size
                }
                val tc = track.color ?: color
                val tcHasNclx = tc?.hasNclx == true
                val swapped = track.rotationDegrees % 180 != 0
                val rawReqW = if (swapped) targetH else targetW
                val rawReqH = if (swapped) targetW else targetH
                val prefix = track.seqHeaderPrefix
                val bmp = if (prefix != null && prefix.isNotEmpty()) {
                    val sample0 = bytes.copyOfRange(s0.offset, s0.offset + s0.size)
                    val combined = if (AvifItemExtractor.sequenceHeaderObu(sample0) == null) {
                        prefix + sample0
                    } else sample0
                    val alpha0 = a0?.let { (ao, asz) -> bytes.copyOfRange(ao, ao + asz) }
                    HdrNativeDecoder.decodeAv1ObuSdrSlice(
                        primaryBuf = combined,
                        primaryOffset = 0,
                        primaryLength = combined.size,
                        alphaBuf = alpha0,
                        alphaOffset = 0,
                        alphaLength = alpha0?.size ?: 0,
                        primaries = if (tcHasNclx) tc!!.primaries else primaries,
                        transfer = if (tcHasNclx) tc!!.transfer else transfer,
                        matrix = if (tcHasNclx) tc!!.matrix else matrix,
                        colorRange = if (tcHasNclx) (if (tc!!.fullRange) 1 else 0) else colorRange,
                        targetW = rawReqW,
                        targetH = rawReqH,
                        rotDeg = track.rotationDegrees,
                        mirrorAxis = -1,
                        maxThreads = maxThreads,
                        useRgb565 = useRgb565 && a0 == null,
                        preferP3 = preferP3
                    )
                } else {
                    HdrNativeDecoder.decodeAv1ObuSdrSlice(
                        primaryBuf = bytes,
                        primaryOffset = s0.offset,
                        primaryLength = s0.size,
                        alphaBuf = if (a0 != null) bytes else null,
                        alphaOffset = a0?.first ?: 0,
                        alphaLength = a0?.second ?: 0,
                        primaries = if (tcHasNclx) tc!!.primaries else primaries,
                        transfer = if (tcHasNclx) tc!!.transfer else transfer,
                        matrix = if (tcHasNclx) tc!!.matrix else matrix,
                        colorRange = if (tcHasNclx) (if (tc!!.fullRange) 1 else 0) else colorRange,
                        targetW = rawReqW,
                        targetH = rawReqH,
                        rotDeg = track.rotationDegrees,
                        mirrorAxis = -1,
                        maxThreads = maxThreads,
                        useRgb565 = useRgb565 && a0 == null,
                        preferP3 = preferP3
                    )
                }
                if (bmp != null) return bmp
            }
        }

        return null
    }

    /** 原生多线程并行 Grid HDR AVIF 解码（支持 50MP 网格 HDR 直出 RGBA_F16 BT2020_PQ / HLG） */
    internal fun decodeGridHdr(
        bytes: ByteArray,
        color: AvifProbe.ColorInfo,
        budgetBytes: Long
    ): HdrNativeDecoder.Result? {
        val g = runCatching { parseGridLayout(bytes) }.getOrNull() ?: return null
        if (!g.nativeEligible) return null
        val target = BitmapBudget.target(g.outW, g.outH, budgetBytes / 8L)
        val outInfo = IntArray(6)
        val bmp = HdrNativeDecoder.decodeAvifGrid(
            container = bytes,
            tileOffsets = g.tileOffsets!!,
            tileLengths = g.tileLengths!!,
            alphaOffsets = g.alphaOffsets,
            alphaLengths = g.alphaLengths,
            rows = g.rows,
            cols = g.cols,
            gridOutW = g.outW,
            gridOutH = g.outH,
            tileW = g.tileW,
            tileH = g.tileH,
            primaries = if (color.hasNclx) color.primaries else 2,
            transfer = if (color.hasNclx) color.transfer else 2,
            matrix = if (color.hasNclx) color.matrix else 2,
            colorRange = if (color.hasNclx) (if (color.fullRange) 1 else 0) else -1,
            targetW = target?.first ?: 0,
            targetH = target?.second ?: 0,
            rotDeg = g.rotDeg,
            mirrorAxis = g.mirrorAxis,
            wantHdr = true,
            useRgb565 = false,
            preferP3 = false,
            outInfo = outInfo
        ) ?: return null
        val swapped = g.rotDeg % 180 != 0
        val dispW = if (swapped) g.outH else g.outW
        val dispH = if (swapped) g.outW else g.outH
        return HdrNativeDecoder.Result(
            bitmap = bmp,
            srcWidth = dispW,
            srcHeight = dispH,
            scaled = target != null,
            targetMode = outInfo[2],
            srcBits = outInfo[3],
            primaries = outInfo[4],
            transfer = outInfo[5]
        )
    }

    // ------------------------------------------------------------------ Grid AVIF 解码

    private data class BoxRef(val type: String, val payload: Int, val end: Int)
    private data class Ext(val offset: Int, val length: Int)

    private data class ParsedGrid(
        val rows: Int,
        val cols: Int,
        val outW: Int,
        val outH: Int,
        val tileW: Int,
        val tileH: Int,
        val rotDeg: Int,
        val mirrorAxis: Int,
        val hasAlpha: Boolean,
        val tileIds: List<Int>,
        val alphaTileIds: List<Int>?,
        val iloc: Map<Int, List<Ext>>,
        val tileOffsets: IntArray?,
        val tileLengths: IntArray?,
        val alphaOffsets: IntArray?,
        val alphaLengths: IntArray?
    ) {
        val nativeEligible: Boolean get() = tileOffsets != null && tileLengths != null
    }

    private fun parseGridLayout(bytes: ByteArray): ParsedGrid? {
        val top = boxes(bytes, 0, bytes.size)
        val meta = top.firstOrNull { it.type == "meta" } ?: return null
        val kids = boxes(bytes, meta.payload + 4, meta.end)
        val pitm = kids.firstOrNull { it.type == "pitm" } ?: return null
        val pitmVer = u8(bytes, pitm.payload)
        val primaryId = if (pitmVer == 0) u16(bytes, pitm.payload + 4) else u32(bytes, pitm.payload + 4).toInt()

        val itemTypes = parseItemTypes(bytes, kids)
        if (itemTypes[primaryId] != "grid") return null

        val idatStart = kids.firstOrNull { it.type == "idat" }?.payload ?: -1
        val iloc = parseIloc(bytes, kids, idatStart)
        val props = parseProps(bytes, kids)
        val assoc = parseIpma(bytes, kids)
        val dimgRefs = parseIref(bytes, kids, "dimg")
        val auxlRefs = parseIref(bytes, kids, "auxl")

        val gridBytes = readExtents(bytes, iloc[primaryId] ?: return null) ?: return null
        if (gridBytes.size < 8) return null
        val gFlags = gridBytes[1].toInt() and 0xFF
        val rows = (gridBytes[2].toInt() and 0xFF) + 1
        val cols = (gridBytes[3].toInt() and 0xFF) + 1
        val is32 = (gFlags and 1) != 0
        val outW: Int
        val outH: Int
        if (is32) {
            if (gridBytes.size < 12) return null
            outW = u32(gridBytes, 4).toInt()
            outH = u32(gridBytes, 8).toInt()
        } else {
            outW = u16(gridBytes, 4)
            outH = u16(gridBytes, 6)
        }
        if (rows <= 0 || cols <= 0 || outW <= 0 || outH <= 0) return null

        val tileIds = dimgRefs[primaryId] ?: return null
        val totalTiles = rows * cols
        if (tileIds.size < totalTiles) return null

        var rotDeg = 0
        var mirrorAxis = -1
        for (idx in assoc[primaryId].orEmpty()) {
            val b = props.getOrNull(idx - 1) ?: continue
            when (b.type) {
                "irot" -> if (b.payload < b.end) {
                    val ccw = (u8(bytes, b.payload) and 0x03) * 90
                    rotDeg = (360 - ccw) % 360
                }
                "imir" -> if (b.payload < b.end) {
                    mirrorAxis = u8(bytes, b.payload) and 0x01
                }
            }
        }

        val alphaId = auxlRefs.entries.firstOrNull { (_, targets) -> primaryId in targets }?.key
        val alphaTileIds: List<Int>? = if (alphaId != null) {
            if (itemTypes[alphaId] == "grid") dimgRefs[alphaId] else null
        } else null
        val hasAlpha = alphaTileIds != null && alphaTileIds.size >= totalTiles

        var tileW = 0
        var tileH = 0
        val firstId = tileIds[0]
        for (idx in assoc[firstId].orEmpty()) {
            val b = props.getOrNull(idx - 1) ?: continue
            if (b.type == "ispe" && b.payload + 12 <= b.end) {
                tileW = u32(bytes, b.payload + 4).toInt()
                tileH = u32(bytes, b.payload + 8).toInt()
                break
            }
        }

        // 若全部瓦片均为单 extent（99.9% 真实 Grid AVIF），提取零拷贝偏移表供原生多线程并行解码
        var singleExtentAll = true
        val tOff = IntArray(totalTiles)
        val tLen = IntArray(totalTiles)
        val aOff = if (hasAlpha) IntArray(totalTiles) else null
        val aLen = if (hasAlpha) IntArray(totalTiles) else null
        for (ti in 0 until totalTiles) {
            val exts = iloc[tileIds[ti]]
            if (exts == null || exts.size != 1) {
                singleExtentAll = false
                break
            }
            tOff[ti] = exts[0].offset
            tLen[ti] = exts[0].length
            if (hasAlpha) {
                val aExts = iloc[alphaTileIds!![ti]]
                if (aExts == null || aExts.size != 1) {
                    singleExtentAll = false
                    break
                }
                aOff!![ti] = aExts[0].offset
                aLen!![ti] = aExts[0].length
            }
        }

        return ParsedGrid(
            rows = rows, cols = cols, outW = outW, outH = outH, tileW = tileW, tileH = tileH,
            rotDeg = rotDeg, mirrorAxis = mirrorAxis, hasAlpha = hasAlpha,
            tileIds = tileIds, alphaTileIds = alphaTileIds, iloc = iloc,
            tileOffsets = if (singleExtentAll) tOff else null,
            tileLengths = if (singleExtentAll) tLen else null,
            alphaOffsets = if (singleExtentAll) aOff else null,
            alphaLengths = if (singleExtentAll) aLen else null
        )
    }

    private fun decodeGrid(
        bytes: ByteArray,
        primaries: Int,
        transfer: Int,
        matrix: Int,
        colorRange: Int,
        targetW: Int,
        targetH: Int,
        useRgb565: Boolean,
        preferP3: Boolean = false
    ): Bitmap? {
        val g = parseGridLayout(bytes) ?: return null
        val swapped = g.rotDeg % 180 != 0
        val rawReqW = if (swapped) targetH else targetW
        val rawReqH = if (swapped) targetW else targetH

        // 快路径：原生 C++ 多线程并行 Grid 解码（每线程 1 个持久 Dav1dContext，零中间 Bitmap，原地融合 irot/imir）
        if (g.nativeEligible) {
            val fastBmp = HdrNativeDecoder.decodeAvifGrid(
                container = bytes,
                tileOffsets = g.tileOffsets!!,
                tileLengths = g.tileLengths!!,
                alphaOffsets = g.alphaOffsets,
                alphaLengths = g.alphaLengths,
                rows = g.rows,
                cols = g.cols,
                gridOutW = g.outW,
                gridOutH = g.outH,
                tileW = g.tileW,
                tileH = g.tileH,
                primaries = primaries,
                transfer = transfer,
                matrix = matrix,
                colorRange = colorRange,
                targetW = rawReqW,
                targetH = rawReqH,
                rotDeg = g.rotDeg,
                mirrorAxis = g.mirrorAxis,
                wantHdr = false,
                useRgb565 = useRgb565 && !g.hasAlpha,
                preferP3 = preferP3
            )
            if (fastBmp != null) return fastBmp
        }

        // 兜底：罕见多 extent 瓦片回退逐块解码
        val rows = g.rows
        val cols = g.cols
        val outW = g.outW
        val outH = g.outH
        val hasAlpha = g.hasAlpha
        val tileIds = g.tileIds
        val alphaTileIds = g.alphaTileIds
        val iloc = g.iloc
        var tileW = g.tileW
        var tileH = g.tileH

        val canvasW = if (rawReqW > 0 && rawReqW < outW) rawReqW else outW
        val canvasH = if (rawReqH > 0 && rawReqH < outH) rawReqH else outH
        val scaleX = canvasW.toFloat() / outW.toFloat()
        val scaleY = canvasH.toFloat() / outH.toFloat()

        val isHdrTransfer = (transfer == 16 || transfer == 18)
        val useP3 = !useRgb565 && (if (isHdrTransfer) preferP3 else (primaries == 12))
        val outBmp = if (useRgb565 && !hasAlpha) {
            Bitmap.createBitmap(canvasW, canvasH, Bitmap.Config.RGB_565)
        } else {
            Bitmap.createBitmap(
                canvasW,
                canvasH,
                Bitmap.Config.ARGB_8888,
                hasAlpha,
                ColorSpace.get(if (useP3) ColorSpace.Named.DISPLAY_P3 else ColorSpace.Named.SRGB)
            )
        }
        val canvas = Canvas(outBmp)
        val paint = Paint(Paint.FILTER_BITMAP_FLAG)

        val srcRect = Rect()
        val dstRect = Rect()
        for (r in 0 until rows) {
            for (c in 0 until cols) {
                val ti = r * cols + c
                val tid = tileIds[ti]
                val tileObu = readExtents(bytes, iloc[tid] ?: continue) ?: continue
                val alphaObu = if (hasAlpha) {
                    val aid = alphaTileIds!![ti]
                    iloc[aid]?.let { readExtents(bytes, it) }
                } else null

                val tileOutInfo = IntArray(4)
                val scaledTileW = if (tileW > 0 && scaleX < 0.99f) (tileW * scaleX).roundToInt().coerceAtLeast(1) else 0
                val scaledTileH = if (tileH > 0 && scaleY < 0.99f) (tileH * scaleY).roundToInt().coerceAtLeast(1) else 0
                val tileBmp = HdrNativeDecoder.decodeAv1ObuSdr(
                    primaryObu = tileObu,
                    alphaObu = alphaObu,
                    primaries = primaries,
                    transfer = transfer,
                    matrix = matrix,
                    colorRange = colorRange,
                    targetW = scaledTileW,
                    targetH = scaledTileH,
                    useRgb565 = useRgb565 && !hasAlpha,
                    preferP3 = preferP3,
                    outInfo = tileOutInfo
                ) ?: continue

                if (tileW <= 0 || tileH <= 0) {
                    tileW = tileOutInfo[0].takeIf { it > 0 } ?: tileBmp.width
                    tileH = tileOutInfo[1].takeIf { it > 0 } ?: tileBmp.height
                }

                val srcX0 = c * tileW
                val srcY0 = r * tileH
                val clipW = (outW - srcX0).coerceIn(0, tileW)
                val clipH = (outH - srcY0).coerceIn(0, tileH)
                if (clipW > 0 && clipH > 0) {
                    val bmpClipW = (tileBmp.width.toLong() * clipW / tileW).toInt().coerceIn(1, tileBmp.width)
                    val bmpClipH = (tileBmp.height.toLong() * clipH / tileH).toInt().coerceIn(1, tileBmp.height)
                    srcRect.set(0, 0, bmpClipW, bmpClipH)
                    val dx0 = (srcX0 * scaleX).roundToInt()
                    val dy0 = (srcY0 * scaleY).roundToInt()
                    val dx1 = ((srcX0 + clipW) * scaleX).roundToInt().coerceAtMost(canvasW)
                    val dy1 = ((srcY0 + clipH) * scaleY).roundToInt().coerceAtMost(canvasH)
                    if (dx1 > dx0 && dy1 > dy0) {
                        dstRect.set(dx0, dy0, dx1, dy1)
                        canvas.drawBitmap(tileBmp, srcRect, dstRect, paint)
                    }
                }
                tileBmp.recycle()
            }
        }

        return applyOrientation(outBmp, g.rotDeg, g.mirrorAxis)
    }

    internal fun applyOrientation(bmp: Bitmap, rotationDegrees: Int, mirrorAxis: Int): Bitmap {
        if (rotationDegrees == 0 && mirrorAxis < 0) return bmp
        val m = Matrix()
        if (rotationDegrees != 0) m.postRotate(rotationDegrees.toFloat())
        when (mirrorAxis) {
            0 -> m.postScale(1f, -1f)
            1 -> m.postScale(-1f, 1f)
        }
        return runCatching {
            val out = Bitmap.createBitmap(bmp, 0, 0, bmp.width, bmp.height, m, false)
            if (out !== bmp) bmp.recycle()
            out
        }.getOrDefault(bmp)
    }

    private fun parseNclx(colr: ByteArray): AvifProbe.ColorInfo? {
        if (colr.size < 11) return null
        if (ascii(colr, 0, 4) != "nclx") return null
        val primaries = u16(colr, 4)
        val transfer = u16(colr, 6)
        val matrix = u16(colr, 8)
        val full = ((colr[10].toInt() and 0x80) != 0)
        return AvifProbe.ColorInfo(primaries, transfer, matrix, full, hasNclx = true)
    }

    // ------------------------------------------------------------------ Minimal ISO BMFF Helpers

    private fun boxes(data: ByteArray, start: Int, end: Int): List<BoxRef> {
        val out = ArrayList<BoxRef>()
        var p = start
        while (p + 8 <= end) {
            var size = u32(data, p)
            val type = ascii(data, p + 4, 4)
            var hdr = 8
            if (size == 1L) {
                if (p + 16 > end) break
                size = u64(data, p + 8)
                hdr = 16
            } else if (size == 0L) {
                size = (end - p).toLong()
            }
            if (size < hdr) break
            val boxEnd = (p.toLong() + size).coerceAtMost(end.toLong()).toInt()
            out.add(BoxRef(type, p + hdr, boxEnd))
            if (boxEnd <= p) break
            p = boxEnd
        }
        return out
    }

    private fun parseItemTypes(data: ByteArray, kids: List<BoxRef>): Map<Int, String> {
        val iinf = kids.firstOrNull { it.type == "iinf" } ?: return emptyMap()
        val v = u8(data, iinf.payload)
        val bodyStart = iinf.payload + if (v == 0) 6 else 8
        val out = HashMap<Int, String>()
        for (infe in boxes(data, bodyStart, iinf.end)) {
            if (infe.type != "infe" || infe.payload + 8 > infe.end) continue
            val iv = u8(data, infe.payload)
            if (iv == 2 && infe.payload + 12 <= infe.end) {
                out[u16(data, infe.payload + 4)] = ascii(data, infe.payload + 8, 4)
            } else if (iv >= 3 && infe.payload + 14 <= infe.end) {
                out[u32(data, infe.payload + 4).toInt()] = ascii(data, infe.payload + 10, 4)
            }
        }
        return out
    }

    private fun parseIloc(data: ByteArray, kids: List<BoxRef>, idatStart: Int): Map<Int, List<Ext>> {
        val iloc = kids.firstOrNull { it.type == "iloc" } ?: return emptyMap()
        var p = iloc.payload
        if (p + 8 > iloc.end) return emptyMap()
        val v = u8(data, p); p += 4
        val b0 = u8(data, p++)
        val b1 = u8(data, p++)
        val offSz = (b0 shr 4) and 0xF
        val lenSz = b0 and 0xF
        val baseOffSz = (b1 shr 4) and 0xF
        val idxSz = if (v == 1 || v == 2) (b1 and 0xF) else 0
        val count = if (v < 2) {
            if (p + 2 > iloc.end) return emptyMap()
            u16(data, p).also { p += 2 }
        } else {
            if (p + 4 > iloc.end) return emptyMap()
            u32(data, p).toInt().also { p += 4 }
        }
        val out = HashMap<Int, List<Ext>>(count.coerceAtMost(2048))
        for (i in 0 until count.coerceAtMost(8192)) {
            val id = if (v < 2) {
                if (p + 2 > iloc.end) break
                u16(data, p).also { p += 2 }
            } else {
                if (p + 4 > iloc.end) break
                u32(data, p).toInt().also { p += 4 }
            }
            var method = 0
            if (v == 1 || v == 2) {
                if (p + 2 > iloc.end) break
                method = u16(data, p) and 0xF; p += 2
            }
            if (p + 2 + baseOffSz + 2 > iloc.end) break
            p += 2 // data_reference_index
            val baseOff = readVar(data, p, baseOffSz); p += baseOffSz
            val extCount = u16(data, p); p += 2
            val exts = ArrayList<Ext>(extCount.coerceAtMost(16))
            for (e in 0 until extCount) {
                if (p + idxSz + offSz + lenSz > iloc.end) break
                p += idxSz
                val off = readVar(data, p, offSz); p += offSz
                val len = readVar(data, p, lenSz); p += lenSz
                val absOff = if (method == 1 && idatStart >= 0) idatStart + baseOff + off else baseOff + off
                if (absOff >= 0 && len > 0 && absOff + len <= data.size) {
                    exts.add(Ext(absOff.toInt(), len.toInt()))
                }
            }
            out[id] = exts
        }
        return out
    }

    private fun parseProps(data: ByteArray, kids: List<BoxRef>): List<BoxRef> {
        val iprp = kids.firstOrNull { it.type == "iprp" } ?: return emptyList()
        val ipco = boxes(data, iprp.payload, iprp.end).firstOrNull { it.type == "ipco" } ?: return emptyList()
        return boxes(data, ipco.payload, ipco.end)
    }

    private fun parseIpma(data: ByteArray, kids: List<BoxRef>): Map<Int, List<Int>> {
        val iprp = kids.firstOrNull { it.type == "iprp" } ?: return emptyMap()
        val out = HashMap<Int, MutableList<Int>>()
        for (ipma in boxes(data, iprp.payload, iprp.end)) {
            if (ipma.type != "ipma" || ipma.payload + 8 > ipma.end) continue
            val v = u8(data, ipma.payload)
            val flags = ((u8(data, ipma.payload + 1) shl 16) or (u8(data, ipma.payload + 2) shl 8) or u8(data, ipma.payload + 3))
            val largeProp = (flags and 1) != 0
            val count = u32(data, ipma.payload + 4).coerceAtMost(8192L).toInt()
            var p = ipma.payload + 8
            for (i in 0 until count) {
                val iid = if (v < 1) {
                    if (p + 2 > ipma.end) break
                    u16(data, p).also { p += 2 }
                } else {
                    if (p + 4 > ipma.end) break
                    u32(data, p).toInt().also { p += 4 }
                }
                if (p >= ipma.end) break
                val assocCount = u8(data, p++)
                val list = out.getOrPut(iid) { ArrayList(assocCount) }
                for (a in 0 until assocCount) {
                    val idx = if (largeProp) {
                        if (p + 2 > ipma.end) break
                        (u16(data, p) and 0x7FFF).also { p += 2 }
                    } else {
                        if (p >= ipma.end) break
                        (u8(data, p++) and 0x7F)
                    }
                    list.add(idx)
                }
            }
        }
        return out
    }

    private fun parseIref(data: ByteArray, kids: List<BoxRef>, refType: String): Map<Int, List<Int>> {
        val iref = kids.firstOrNull { it.type == "iref" } ?: return emptyMap()
        if (iref.payload + 4 > iref.end) return emptyMap()
        val v = u8(data, iref.payload)
        val out = HashMap<Int, MutableList<Int>>()
        for (box in boxes(data, iref.payload + 4, iref.end)) {
            if (box.type != refType) continue
            var p = box.payload
            val fromId = if (v == 0) {
                if (p + 2 > box.end) continue
                u16(data, p).also { p += 2 }
            } else {
                if (p + 4 > box.end) continue
                u32(data, p).toInt().also { p += 4 }
            }
            if (p + 2 > box.end) continue
            val refCount = u16(data, p); p += 2
            val list = out.getOrPut(fromId) { ArrayList(refCount) }
            for (i in 0 until refCount) {
                val toId = if (v == 0) {
                    if (p + 2 > box.end) break
                    u16(data, p).also { p += 2 }
                } else {
                    if (p + 4 > box.end) break
                    u32(data, p).toInt().also { p += 4 }
                }
                list.add(toId)
            }
        }
        return out
    }

    private fun readExtents(data: ByteArray, exts: List<Ext>): ByteArray? {
        if (exts.isEmpty()) return null
        if (exts.size == 1) {
            val e = exts[0]
            if (e.offset < 0 || e.offset + e.length > data.size) return null
            return data.copyOfRange(e.offset, e.offset + e.length)
        }
        val bos = ByteArrayOutputStream(exts.sumOf { it.length })
        for (e in exts) {
            if (e.offset < 0 || e.offset + e.length > data.size) return null
            bos.write(data, e.offset, e.length)
        }
        return bos.toByteArray()
    }

    private fun u8(d: ByteArray, o: Int): Int = d[o].toInt() and 0xFF
    private fun u16(d: ByteArray, o: Int): Int = ((d[o].toInt() and 0xFF) shl 8) or (d[o + 1].toInt() and 0xFF)
    private fun u32(d: ByteArray, o: Int): Long =
        ((d[o].toLong() and 0xFF) shl 24) or ((d[o + 1].toLong() and 0xFF) shl 16) or
            ((d[o + 2].toLong() and 0xFF) shl 8) or (d[o + 3].toLong() and 0xFF)
    private fun u64(d: ByteArray, o: Int): Long = (u32(d, o) shl 32) or u32(d, o + 4)
    private fun readVar(d: ByteArray, o: Int, len: Int): Long = when (len) {
        0 -> 0L
        4 -> u32(d, o)
        8 -> u64(d, o)
        else -> {
            var v = 0L
            for (i in 0 until len) v = (v shl 8) or (d[o + i].toLong() and 0xFF)
            v
        }
    }
    private fun ascii(d: ByteArray, o: Int, len: Int): String = String(d, o, len, Charsets.US_ASCII)
}

/**
 * 轻量 `avis`（AVIF 动图序列）ISO BMFF `moov`/`trak` 样本表解析器。
 *
 * 提取 `av01` 视频轨（以及可选 `auxv` Alpha 辅轨）的全部帧偏移、长度、帧时长（ms）、尺寸与色彩参数，
 * 配合 `HdrNativeDecoder.Av1AnimSession` 实现完整的多帧（含 P/B 帧间预测）AVIF 动图播放。
 */
internal object AvifTrackParser {

    data class Sample(
        val offset: Int,
        val size: Int,
        val durationMs: Int
    )

    data class Track(
        val width: Int,
        val height: Int,
        val rotationDegrees: Int,
        val samples: List<Sample>,
        val alphaSamples: List<Pair<Int, Int>>?,
        val color: AvifProbe.ColorInfo?,
        val loopCount: Int,
        /** 来自 stsd/meta av1C configOBUs 的序列头前缀（当 sample 0 自身未带 OBU_SEQUENCE_HEADER 时补全） */
        val seqHeaderPrefix: ByteArray? = null
    ) {
        val totalDurationMs: Int get() = samples.sumOf { it.durationMs }
    }

    private data class Box(val type: String, val payload: Int, val end: Int)

    private data class ParsedTrack(
        val trackId: Int,
        val handler: String,
        val codec: String,
        val width: Int,
        val height: Int,
        val rotationDegrees: Int,
        val samples: List<Sample>,
        val color: AvifProbe.ColorInfo?,
        val seqHeaderPrefix: ByteArray?
    )

    fun parse(bytes: ByteArray): Track? {
        val top = boxes(bytes, 0, bytes.size)
        val moov = top.firstOrNull { it.type == "moov" } ?: return null
        val moovKids = boxes(bytes, moov.payload, moov.end)
        val parsed = moovKids.filter { it.type == "trak" }.mapNotNull { parseTrak(bytes, it, top) }
        val colorTrack = parsed.firstOrNull { it.handler == "pict" && it.codec == "av01" }
            ?: parsed.firstOrNull { it.handler == "vide" && it.codec == "av01" }
            ?: parsed.firstOrNull { it.codec == "av01" && it.handler != "auxv" }
            ?: return null
        val alphaTrack = parsed.firstOrNull { it.handler == "auxv" && it.codec == "av01" }
        val alphaPairs = alphaTrack?.samples?.takeIf { it.size == colorTrack.samples.size }
            ?.map { it.offset to it.size }
        val resolvedColor = colorTrack.color ?: runCatching { AvifProbe.colorInfo(bytes) }.getOrNull()
        val resolvedRotation = if (colorTrack.rotationDegrees != 0) {
            colorTrack.rotationDegrees
        } else {
            parseMetaRotation(bytes, top)
        }
        val seqPrefix = colorTrack.seqHeaderPrefix ?: parseMetaAv1SeqHeader(bytes, top)
        return Track(
            width = colorTrack.width,
            height = colorTrack.height,
            rotationDegrees = resolvedRotation,
            samples = colorTrack.samples,
            alphaSamples = alphaPairs,
            color = resolvedColor,
            loopCount = 0,
            seqHeaderPrefix = seqPrefix
        )
    }

    private fun parseTrak(data: ByteArray, trak: Box, topBoxes: List<Box>): ParsedTrack? {
        val kids = boxes(data, trak.payload, trak.end)
        val tkhd = kids.firstOrNull { it.type == "tkhd" }
        val trackId = tkhd?.let { parseTkhdId(data, it) } ?: 0
        val rotation = tkhd?.let { parseTkhdRotation(data, it) } ?: 0
        val tkhdDims = tkhd?.let { parseTkhdDimensions(data, it) }
        val mdia = kids.firstOrNull { it.type == "mdia" } ?: return null
        val mdiaKids = boxes(data, mdia.payload, mdia.end)
        val mdhd = mdiaKids.firstOrNull { it.type == "mdhd" } ?: return null
        val timescale = parseMdhdTimescale(data, mdhd).coerceAtLeast(1L)
        val hdlr = mdiaKids.firstOrNull { it.type == "hdlr" } ?: return null
        if (hdlr.payload + 12 > hdlr.end) return null
        val handler = ascii(data, hdlr.payload + 8, 4)
        val minf = mdiaKids.firstOrNull { it.type == "minf" } ?: return null
        val stbl = boxes(data, minf.payload, minf.end).firstOrNull { it.type == "stbl" } ?: return null
        val stblKids = boxes(data, stbl.payload, stbl.end)

        val stsd = stblKids.firstOrNull { it.type == "stsd" } ?: return null
        val stsdInfo = parseStsd(data, stsd) ?: return null
        val codec = stsdInfo.codec
        var w = stsdInfo.w
        var h = stsdInfo.h
        if ((w <= 0 || h <= 0) && tkhdDims != null && tkhdDims.first > 0 && tkhdDims.second > 0) {
            w = tkhdDims.first
            h = tkhdDims.second
        }
        val colr = stsdInfo.color
        val seqPrefix = stsdInfo.seqHeaderPrefix

        val sizes = stblKids.firstOrNull { it.type == "stsz" }?.let { parseStsz(data, it) }
        val chunkOffsets = (stblKids.firstOrNull { it.type == "stco" }?.let { parseStco(data, it) }
            ?: stblKids.firstOrNull { it.type == "co64" }?.let { parseCo64(data, it) })
        val stsc = stblKids.firstOrNull { it.type == "stsc" }?.let { parseStsc(data, it) }

        val samples = if (sizes != null && sizes.isNotEmpty() && chunkOffsets != null && stsc != null) {
            val durations = stblKids.firstOrNull { it.type == "stts" }?.let { parseStts(data, it, sizes.size, timescale) }
                ?: IntArray(sizes.size) { 83 }
            val out = ArrayList<Sample>(sizes.size)
            var sampleIdx = 0
            val chunkCount = chunkOffsets.size
            for (c in 0 until chunkCount) {
                val chunkNum1Based = c + 1
                var spc = 1
                for (entry in stsc) {
                    if (chunkNum1Based >= entry.first) spc = entry.second else break
                }
                var off = chunkOffsets[c]
                for (k in 0 until spc) {
                    if (sampleIdx >= sizes.size) break
                    val sz = sizes[sampleIdx]
                    if (off < 0 || off + sz > data.size) return null
                    if (sz > 0) {
                        out.add(Sample(off.toInt(), sz, durations[sampleIdx].coerceIn(16, 10_000)))
                    }
                    off += sz
                    sampleIdx++
                }
            }
            out
        } else {
            // 兼容分片 avis（moof/traf/trun）
            parseFragmentedSamples(data, topBoxes, trackId, timescale)
        }
        if (samples.isEmpty() || w <= 0 || h <= 0) return null
        return ParsedTrack(trackId, handler, codec, w, h, rotation, samples, colr, seqPrefix)
    }

    private fun parseTkhdId(data: ByteArray, tkhd: Box): Int {
        val ver = u8(data, tkhd.payload)
        val idOff = tkhd.payload + if (ver == 1) 20 else 12
        if (idOff + 4 > tkhd.end) return 0
        return u32(data, idOff).toInt()
    }

    private fun parseTkhdDimensions(data: ByteArray, tkhd: Box): Pair<Int, Int>? {
        val ver = u8(data, tkhd.payload)
        val dimOff = tkhd.payload + if (ver == 1) 88 else 76
        if (dimOff + 8 > tkhd.end) return null
        val w = (u32(data, dimOff) ushr 16).toInt()
        val h = (u32(data, dimOff + 4) ushr 16).toInt()
        return if (w in 1..65535 && h in 1..65535) (w to h) else null
    }

    private fun parseMetaRotation(data: ByteArray, topBoxes: List<Box>): Int {
        val meta = topBoxes.firstOrNull { it.type == "meta" } ?: return 0
        if (meta.payload + 4 > meta.end) return 0
        val kids = boxes(data, meta.payload + 4, meta.end)
        val iprp = kids.firstOrNull { it.type == "iprp" } ?: return 0
        val ipco = boxes(data, iprp.payload, iprp.end).firstOrNull { it.type == "ipco" } ?: return 0
        val irot = boxes(data, ipco.payload, ipco.end).firstOrNull { it.type == "irot" } ?: return 0
        if (irot.payload >= irot.end) return 0
        val ccw = (u8(data, irot.payload) and 0x03) * 90
        return (360 - ccw) % 360
    }

    private fun parseMetaAv1SeqHeader(data: ByteArray, topBoxes: List<Box>): ByteArray? {
        val meta = topBoxes.firstOrNull { it.type == "meta" } ?: return null
        if (meta.payload + 4 > meta.end) return null
        val kids = boxes(data, meta.payload + 4, meta.end)
        val iprp = kids.firstOrNull { it.type == "iprp" } ?: return null
        val ipco = boxes(data, iprp.payload, iprp.end).firstOrNull { it.type == "ipco" } ?: return null
        val av1c = boxes(data, ipco.payload, ipco.end).firstOrNull { it.type == "av1C" } ?: return null
        if (av1c.payload + 4 >= av1c.end) return null
        val configObus = data.copyOfRange(av1c.payload + 4, av1c.end)
        return AvifItemExtractor.sequenceHeaderObu(configObus)
    }

    private fun parseFragmentedSamples(
        data: ByteArray,
        topBoxes: List<Box>,
        targetTrackId: Int,
        timescale: Long
    ): List<Sample> {
        val out = ArrayList<Sample>()
        for (moof in topBoxes) {
            if (moof.type != "moof") continue
            val moofBase = moof.payload - 8
            for (traf in boxes(data, moof.payload, moof.end)) {
                if (traf.type != "traf") continue
                val tKids = boxes(data, traf.payload, traf.end)
                val tfhd = tKids.firstOrNull { it.type == "tfhd" } ?: continue
                if (tfhd.payload + 8 > tfhd.end) continue
                val tfFlags = (u8(data, tfhd.payload + 1) shl 16) or
                    (u8(data, tfhd.payload + 2) shl 8) or u8(data, tfhd.payload + 3)
                val tid = u32(data, tfhd.payload + 4).toInt()
                if (targetTrackId != 0 && tid != targetTrackId) continue
                var p = tfhd.payload + 8
                var baseDataOffset = moofBase.toLong()
                if ((tfFlags and 0x01) != 0 && p + 8 <= tfhd.end) {
                    baseDataOffset = u64(data, p)
                    p += 8
                }
                if ((tfFlags and 0x02) != 0) p += 4
                var defDuration = 0L
                if ((tfFlags and 0x08) != 0 && p + 4 <= tfhd.end) {
                    defDuration = u32(data, p)
                    p += 4
                }
                var defSize = 0
                if ((tfFlags and 0x10) != 0 && p + 4 <= tfhd.end) {
                    defSize = u32(data, p).toInt()
                    p += 4
                }
                for (trun in tKids) {
                    if (trun.type != "trun" || trun.payload + 8 > trun.end) continue
                    val trFlags = (u8(data, trun.payload + 1) shl 16) or
                        (u8(data, trun.payload + 2) shl 8) or u8(data, trun.payload + 3)
                    val sampleCount = u32(data, trun.payload + 4).coerceAtMost(32768L).toInt()
                    var tp = trun.payload + 8
                    val dataOffset = if ((trFlags and 0x01) != 0 && tp + 4 <= trun.end) {
                        s32(data, tp).also { tp += 4 }.toLong()
                    } else 0L
                    if ((trFlags and 0x04) != 0) tp += 4
                    var curOff = baseDataOffset + dataOffset
                    for (i in 0 until sampleCount) {
                        val dur = if ((trFlags and 0x100) != 0 && tp + 4 <= trun.end) {
                            u32(data, tp).also { tp += 4 }
                        } else defDuration
                        val sz = if ((trFlags and 0x200) != 0 && tp + 4 <= trun.end) {
                            u32(data, tp).toInt().also { tp += 4 }
                        } else defSize
                        if ((trFlags and 0x400) != 0) tp += 4
                        if ((trFlags and 0x800) != 0) tp += 4
                        val ms = if (dur > 0L) kotlin.math.round((dur * 1000.0) / timescale.toDouble()).toInt().coerceIn(16, 10_000) else 83
                        if (sz > 0 && curOff >= 0L && curOff + sz <= data.size) {
                            out.add(Sample(curOff.toInt(), sz, ms))
                        }
                        if (sz > 0) curOff += sz
                    }
                }
            }
        }
        return out
    }

    private fun parseTkhdRotation(data: ByteArray, tkhd: Box): Int {
        val ver = u8(data, tkhd.payload)
        val matrixOff = tkhd.payload + if (ver == 1) 52 else 40
        if (matrixOff + 16 > tkhd.end) return 0
        val a = s32(data, matrixOff)
        val b = s32(data, matrixOff + 4)
        return when {
            a == 0 && b > 0 -> 90
            a < 0 && b == 0 -> 180
            a == 0 && b < 0 -> 270
            else -> 0
        }
    }

    private fun parseMdhdTimescale(data: ByteArray, mdhd: Box): Long {
        val ver = u8(data, mdhd.payload)
        return if (ver == 1) {
            if (mdhd.payload + 24 > mdhd.end) 1000L else u32(data, mdhd.payload + 20)
        } else {
            if (mdhd.payload + 16 > mdhd.end) 1000L else u32(data, mdhd.payload + 12)
        }
    }

    private data class StsdInfo(
        val codec: String,
        val w: Int,
        val h: Int,
        val color: AvifProbe.ColorInfo?,
        val seqHeaderPrefix: ByteArray? = null
    )

    private fun parseStsd(data: ByteArray, stsd: Box): StsdInfo? {
        if (stsd.payload + 8 > stsd.end) return null
        val entries = boxes(data, stsd.payload + 8, stsd.end)
        val entry = entries.firstOrNull { it.type == "av01" } ?: entries.firstOrNull() ?: return null
        if (entry.payload + 78 > entry.end) return null
        val w = u16(data, entry.payload + 24)
        val h = u16(data, entry.payload + 26)
        var color: AvifProbe.ColorInfo? = null
        var seqHeader: ByteArray? = null
        for (sub in boxes(data, entry.payload + 78, entry.end)) {
            if (sub.type == "colr" && sub.payload + 11 <= sub.end && ascii(data, sub.payload, 4) == "nclx") {
                color = AvifProbe.ColorInfo(
                    primaries = u16(data, sub.payload + 4),
                    transfer = u16(data, sub.payload + 6),
                    matrix = u16(data, sub.payload + 8),
                    fullRange = (u8(data, sub.payload + 10) and 0x80) != 0,
                    hasNclx = true
                )
            } else if (sub.type == "av1C" && sub.payload + 4 < sub.end && seqHeader == null) {
                val configObus = data.copyOfRange(sub.payload + 4, sub.end)
                seqHeader = AvifItemExtractor.sequenceHeaderObu(configObus)
            }
        }
        return StsdInfo(entry.type, w, h, color, seqHeader)
    }

    private fun parseStsz(data: ByteArray, stsz: Box): IntArray? {
        if (stsz.payload + 12 > stsz.end) return null
        val uniform = u32(data, stsz.payload + 4).toInt()
        val count = u32(data, stsz.payload + 8).coerceAtMost(32768L).toInt()
        if (count <= 0) return null
        if (uniform > 0) return IntArray(count) { uniform }
        var p = stsz.payload + 12
        val out = IntArray(count)
        for (i in 0 until count) {
            if (p + 4 > stsz.end) return null
            out[i] = u32(data, p).toInt(); p += 4
        }
        return out
    }

    private fun parseStco(data: ByteArray, stco: Box): LongArray? {
        if (stco.payload + 8 > stco.end) return null
        val count = u32(data, stco.payload + 4).coerceAtMost(32768L).toInt()
        var p = stco.payload + 8
        val out = LongArray(count)
        for (i in 0 until count) {
            if (p + 4 > stco.end) return null
            out[i] = u32(data, p); p += 4
        }
        return out
    }

    private fun parseCo64(data: ByteArray, co64: Box): LongArray? {
        if (co64.payload + 8 > co64.end) return null
        val count = u32(data, co64.payload + 4).coerceAtMost(32768L).toInt()
        var p = co64.payload + 8
        val out = LongArray(count)
        for (i in 0 until count) {
            if (p + 8 > co64.end) return null
            out[i] = u64(data, p); p += 8
        }
        return out
    }

    private fun parseStsc(data: ByteArray, stsc: Box): List<Pair<Int, Int>>? {
        if (stsc.payload + 8 > stsc.end) return null
        val count = u32(data, stsc.payload + 4).coerceAtMost(32768L).toInt()
        var p = stsc.payload + 8
        val out = ArrayList<Pair<Int, Int>>(count)
        for (i in 0 until count) {
            if (p + 12 > stsc.end) break
            val firstChunk = u32(data, p).toInt()
            val samplesPerChunk = u32(data, p + 4).toInt()
            out.add(firstChunk to samplesPerChunk)
            p += 12
        }
        return out
    }

    private fun parseStts(data: ByteArray, stts: Box, totalSamples: Int, timescale: Long): IntArray {
        val out = IntArray(totalSamples) { 83 }
        if (stts.payload + 8 > stts.end) return out
        val maxEntries = ((stts.end - (stts.payload + 8)) / 8).coerceAtLeast(0)
        val count = minOf(u32(data, stts.payload + 4), maxEntries.toLong(), 32768L).toInt()
        var p = stts.payload + 8
        var idx = 0
        for (i in 0 until count) {
            if (p + 8 > stts.end || idx >= totalSamples) break
            val sampleCount = u32(data, p)
            val delta = u32(data, p + 4)
            val ms = if (delta == 0L) 83 else {
                kotlin.math.round((delta.toDouble() * 1000.0) / timescale.toDouble()).toInt().coerceIn(16, 10_000)
            }
            val take = minOf(sampleCount, (totalSamples - idx).toLong()).toInt().coerceAtLeast(0)
            for (k in 0 until take) {
                out[idx++] = ms
            }
            p += 8
        }
        return out
    }

    private fun boxes(data: ByteArray, start: Int, end: Int): List<Box> {
        val out = ArrayList<Box>()
        var p = start
        while (p + 8 <= end) {
            var size = u32(data, p)
            val type = ascii(data, p + 4, 4)
            var hdr = 8
            if (size == 1L) {
                if (p + 16 > end) break
                size = u64(data, p + 8)
                hdr = 16
            } else if (size == 0L) {
                size = (end - p).toLong()
            }
            if (size < hdr) break
            val boxEnd = (p.toLong() + size).coerceAtMost(end.toLong()).toInt()
            out.add(Box(type, p + hdr, boxEnd))
            if (boxEnd <= p) break
            p = boxEnd
        }
        return out
    }

    private fun u8(d: ByteArray, o: Int): Int = d[o].toInt() and 0xFF
    private fun u16(d: ByteArray, o: Int): Int = ((d[o].toInt() and 0xFF) shl 8) or (d[o + 1].toInt() and 0xFF)
    private fun s32(d: ByteArray, o: Int): Int =
        ((d[o].toInt() and 0xFF) shl 24) or ((d[o + 1].toInt() and 0xFF) shl 16) or
            ((d[o + 2].toInt() and 0xFF) shl 8) or (d[o + 3].toInt() and 0xFF)
    private fun u32(d: ByteArray, o: Int): Long = s32(d, o).toLong() and 0xFFFFFFFFL
    private fun u64(d: ByteArray, o: Int): Long = (u32(d, o) shl 32) or u32(d, o + 4)
    private fun ascii(d: ByteArray, o: Int, len: Int): String = String(d, o, len, Charsets.US_ASCII)
}
