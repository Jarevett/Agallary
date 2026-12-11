package com.agallary.decode

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ImageDecoder
import android.graphics.RectF
import android.os.SystemClock
import com.agallary.util.AppLog
import com.agallary.util.PerfTrace
import java.io.ByteArrayInputStream
import java.nio.ByteBuffer
import kotlin.math.ceil
import kotlin.math.log2
import kotlin.math.pow

/** 一次解码的结果：位图 + 原始尺寸 + 是否被缩放 */
class DecodedImage(
    val bitmap: Bitmap,
    val srcWidth: Int,
    val srcHeight: Int,
    val scaled: Boolean,
    /** 补充说明（写进日志/详情，例如"SAMPLED 1/4"） */
    val detail: String = ""
)

/**
 * 系统解码器通道：PNG / JPEG 走 `ImageDecoder`。
 *
 * 为什么不自己内置解码器：这两类格式系统实现最完整（渐进式 JPEG、CMYK、ICC、增益图都管），
 * 而且大量机型有硬件 JPEG 解码。我们只负责：按预算缩着解 + 强制软件分配器。
 *
 * 分配器实测：HARDWARE 比 SOFTWARE 慢 3 倍（929ms vs 308ms，天玑 4000×3000），
 * 硬件位图转软件位图一次拷贝就要 268ms —— 所以固定走 SOFTWARE。
 */
object SystemDecoder {

    fun decode(
        bytes: ByteArray,
        budgetBytes: Long,
        trace: PerfTrace? = null,
        targetColorSpace: android.graphics.ColorSpace? = null,
        bytesPerPixel: Long = 4L
    ): DecodedImage {
        var srcW = 0
        var srcH = 0
        var usedTarget = false
        val source = ImageDecoder.createSource(ByteBuffer.wrap(bytes))
        val bitmap = ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
            srcW = info.size.width
            srcH = info.size.height
            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            decoder.isMutableRequired = false
            if (targetColorSpace != null) {
                decoder.setTargetColorSpace(targetColorSpace)
            }
            val target = BitmapBudget.target(srcW, srcH, budgetBytes / bytesPerPixel.coerceAtLeast(1L))
            if (target != null) {
                decoder.setTargetSize(target.first, target.second)
                usedTarget = true
            }
        }
        trace?.mark("系统解码完成")
        return DecodedImage(
            bitmap = bitmap,
            srcWidth = srcW,
            srcHeight = srcH,
            scaled = usedTarget,
            detail = if (usedTarget) "系统 ImageDecoder（按预算缩放）" else "系统 ImageDecoder"
        )
    }
}

/**
 * 软件解码器通道：WebP / BMP / JPEG XL / SVG。
 *
 * 为什么这些不用系统解码器：
 * · WebP / BMP：系统只有 `BitmapFactory` 这一条软件路径，`ImageDecoder` 并不覆盖；
 * · JPEG XL：Android 至今没有系统支持；
 * · SVG：矢量格式，必须自己渲染。
 */
object SoftwareDecoders {

    fun decode(
        format: com.agallary.format.ImageFormat,
        bytes: ByteArray,
        budgetBytes: Long,
        fullResolution: Boolean,
        wideColor: Boolean = true,
        trace: PerfTrace?,
        preferP3: Boolean = false
    ): DecodedImage = when (format) {
        com.agallary.format.ImageFormat.WEBP,
        com.agallary.format.ImageFormat.BMP,
        com.agallary.format.ImageFormat.GIF -> decodeWithBitmapFactory(bytes, budgetBytes, trace)

        com.agallary.format.ImageFormat.JXL -> decodeJxl(bytes, budgetBytes, wideColor, trace, preferP3)
        com.agallary.format.ImageFormat.JXR -> decodeJxr(bytes, budgetBytes, wideColor, trace, preferP3)
        com.agallary.format.ImageFormat.SVG -> decodeSvg(bytes, budgetBytes, trace)
        com.agallary.format.ImageFormat.ICO -> decodeIco(bytes, budgetBytes, trace)
        else -> throw IllegalArgumentException("${format.label} 没有对应的软件解码器")
    }

    // ------------------------------------------------------------------ WebP / BMP

    /**
     * 平台自带的软件解码器（libwebp / 内置 BMP）。
     *
     * 先用 inJustDecodeBounds 拿尺寸 → 按预算算 2 的幂次采样率（BitmapFactory 只支持
     * 2 的幂）→ 解出来再精确缩到目标尺寸。两步缩放是为了既不爆内存、又不过度降采样。
     */
    private fun decodeWithBitmapFactory(
        bytes: ByteArray,
        budgetBytes: Long,
        trace: PerfTrace?
    ): DecodedImage {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        val srcW = bounds.outWidth
        val srcH = bounds.outHeight
        if (srcW <= 0 || srcH <= 0) throw IllegalStateException("无法解析图片尺寸")

        // 被迫缩放时优先 RGB_565：每像素 2 字节，同样预算能多解一倍像素。
        // 只在源没有透明通道时启用（用 1/8 小样探一次，BMP/WebP 都很快），避免丢 Alpha。
        val lowColor = BitmapBudget.target(srcW, srcH, budgetBytes / 4) != null && !hasAlphaSample(bytes)
        val bytesPerPixel = if (lowColor) 2L else 4L
        val target = BitmapBudget.target(srcW, srcH, budgetBytes / bytesPerPixel)
        val options = BitmapFactory.Options().apply {
            inPreferredConfig = if (lowColor) Bitmap.Config.RGB_565 else Bitmap.Config.ARGB_8888
            if (target != null) {
                // 采样后仍要比目标大一些（最多 2 倍），再精确缩放，画质损失最小
                val ratio = minOf(
                    srcW.toFloat() / target.first,
                    srcH.toFloat() / target.second
                )
                val sample = 2.0.pow(kotlin.math.floor(log2(ratio)).toDouble()).toInt()
                inSampleSize = sample.coerceAtLeast(1)
            }
        }
        val started = SystemClock.elapsedRealtime()
        val decoded = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)
            ?: throw IllegalStateException("解码失败（文件可能损坏）")
        trace?.mark("软解完成")

        if (target == null || (decoded.width == target.first && decoded.height == target.second)) {
            return DecodedImage(
                decoded, srcW, srcH, scaled = false,
                detail = if (lowColor) "平台软解（RGB_565）" else "平台软解"
            )
        }
        val scaledBmp = Bitmap.createScaledBitmap(decoded, target.first, target.second, true)
        if (scaledBmp !== decoded) decoded.recycle()
        AppLog.i("缩放解码：${srcW}×$srcH → ${target.first}×${target.second}（${SystemClock.elapsedRealtime() - started}ms）")
        return DecodedImage(
            scaledBmp, srcW, srcH, scaled = true,
            detail = if (lowColor) "平台软解（RGB_565 · 缩放）" else "平台软解（按预算缩放）"
        )
    }

    /**
     * 用 1/8 的小样快速判断有没有透明通道。
     * 探测失败时返回 true（宁可保守用 ARGB_8888，也不要把透明通道解丢）。
     */
    private fun hasAlphaSample(bytes: ByteArray): Boolean = runCatching {
        val probe = BitmapFactory.Options().apply {
            inSampleSize = 8
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }
        val bmp = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, probe) ?: return@runCatching true
        val alpha = bmp.hasAlpha()
        bmp.recycle()
        alpha
    }.getOrDefault(true)

    // ------------------------------------------------------------------ JPEG XL

    private fun decodeJxl(
        bytes: ByteArray,
        budgetBytes: Long,
        wideColor: Boolean,
        trace: PerfTrace?,
        preferP3: Boolean = false
    ): DecodedImage {
        val jxlInfo = JxlProbe.parse(bytes)
        val probeInfo = JxlNativeDecoder.getInfo(bytes)
        val srcW = probeInfo?.width ?: jxlInfo?.width ?: 0
        val srcH = probeInfo?.height ?: jxlInfo?.height ?: 0
        if (srcW <= 0 || srcH <= 0) throw IllegalStateException("无法解析 JPEG XL 尺寸")

        val wantHdr = wideColor && (jxlInfo == null || jxlInfo.isHdr || (probeInfo?.bitsPerSample ?: 8) > 8)
        val bpp = if (wantHdr && jxlInfo?.isHdr == true) 8L else 4L
        val target = BitmapBudget.target(srcW, srcH, budgetBytes / bpp)

        val decoded = JxlNativeDecoder.decode(
            bytes = bytes,
            targetW = target?.first ?: 0,
            targetH = target?.second ?: 0,
            wantHdr = wantHdr,
            preferP3 = preferP3
        ) ?: throw IllegalStateException("JPEG XL 软解失败")

        trace?.mark(if (decoded.isHdr) "HDR软解完成" else "软解完成")
        AppLog.i(
            "[HDR] JXL decode channel=libjxljni config=${decoded.bitmap.config} " +
                "colorSpace=${decoded.bitmap.colorSpace?.name} wideGamut=${decoded.bitmap.colorSpace?.isWideGamut} " +
                "isHdr=${decoded.isHdr} mode=${decoded.targetMode} srcBits=${decoded.srcBits} " +
                "transfer=${decoded.transfer} primaries=${decoded.primaries}"
        )
        if (decoded.isHdr || decoded.bitmap.config == Bitmap.Config.RGBA_F16) {
            HdrDiagnostics.log("JXL", decoded.bitmap)
        }
        return DecodedImage(
            bitmap = decoded.bitmap,
            srcWidth = decoded.srcWidth,
            srcHeight = decoded.srcHeight,
            scaled = decoded.scaled,
            detail = buildString {
                append(if (decoded.isHdr) "libjxl 软解（16bit HDR）" else "libjxl 软解")
                if (decoded.scaled) append(" · 缩放")
            }
        )
    }

    // ------------------------------------------------------------------ JPEG XR

    private fun decodeJxr(
        bytes: ByteArray,
        budgetBytes: Long,
        wideColor: Boolean,
        trace: PerfTrace?,
        preferP3: Boolean = false
    ): DecodedImage {
        val jxrProbe = JxrProbe.parse(bytes)
        val nativeInfo = JxrNativeDecoder.getInfo(bytes)
        val srcW = nativeInfo?.width ?: jxrProbe?.width ?: 0
        val srcH = nativeInfo?.height ?: jxrProbe?.height ?: 0
        if (srcW <= 0 || srcH <= 0) throw IllegalStateException("无法解析 JPEG XR 尺寸")

        val isHdrSource = (nativeInfo?.isHdrFloat == true) || (jxrProbe?.isHdr == true)
        val wantHdr = wideColor && isHdrSource
        val bpp = if (wantHdr) 8L else 4L
        val target = BitmapBudget.target(srcW, srcH, budgetBytes / bpp)

        val decoded = JxrNativeDecoder.decode(
            bytes = bytes,
            targetW = target?.first ?: 0,
            targetH = target?.second ?: 0,
            wantHdr = wantHdr,
            preferP3 = preferP3
        ) ?: throw IllegalStateException("JPEG XR 软解失败")

        val scaled = decoded.bitmap.width < decoded.sourceWidth || decoded.bitmap.height < decoded.sourceHeight
        trace?.mark(if (decoded.isHdr) "HDR软解完成" else "软解完成")
        AppLog.i(
            "[HDR] JXR decode channel=libjxrjni config=${decoded.bitmap.config} " +
                "colorSpace=${decoded.bitmap.colorSpace?.name} wideGamut=${decoded.bitmap.colorSpace?.isWideGamut} " +
                "isHdr=${decoded.isHdr} srcBits=${decoded.bitsPerChannel} alpha=${decoded.hasAlpha} " +
                "orient=${decoded.orientation} size=${decoded.bitmap.width}x${decoded.bitmap.height}"
        )
        if (decoded.isHdr || decoded.bitmap.config == Bitmap.Config.RGBA_F16) {
            HdrDiagnostics.log("JXR", decoded.bitmap)
        }
        return DecodedImage(
            bitmap = decoded.bitmap,
            srcWidth = decoded.sourceWidth,
            srcHeight = decoded.sourceHeight,
            scaled = scaled,
            detail = buildString {
                append(
                    when {
                        decoded.isHdr -> "libjxr 软解（scRGB HDR）"
                        isHdrSource -> "libjxr 软解（BT.2390 SDR）"
                        decoded.bitsPerChannel > 8 -> "libjxr 软解（${decoded.bitsPerChannel}bit）"
                        else -> "libjxr 软解"
                    }
                )
                if (scaled) append(" · 缩放")
            }
        )
    }

    // ------------------------------------------------------------------ SVG

    /**
     * SVG 用 androidsvg 渲染。矢量图没有"原始像素"，按文档声明的宽高渲染；
     * 没声明就退回 viewBox。渲染目标超过预算时按比例缩小（视觉上无损）。
     */
    private fun decodeSvg(bytes: ByteArray, budgetBytes: Long, trace: PerfTrace?): DecodedImage {
        val svg = com.caverock.androidsvg.SVG.getFromInputStream(ByteArrayInputStream(bytes))

        var w = svg.documentWidth
        var h = svg.documentHeight
        if (w <= 0f || h <= 0f) {
            val box = runCatching { svg.documentViewBox }.getOrNull()
            w = box?.width() ?: 1024f
            h = box?.height() ?: 1024f
        }
        if (w <= 0f || h <= 0f) {
            w = 1024f; h = 1024f
        }
        // SVG 常常只写宽不写高，或单位不是 px：兜底限制在合理范围，避免渲染出天文数字
        var outW = ceil(w).toInt().coerceIn(1, 8192)
        var outH = ceil(h).toInt().coerceIn(1, 8192)

        val target = BitmapBudget.target(outW, outH, budgetBytes / 4)
        if (target != null) {
            outW = target.first
            outH = target.second
        }

        val bitmap = Bitmap.createBitmap(outW, outH, Bitmap.Config.ARGB_8888)
        bitmap.eraseColor(Color.TRANSPARENT)
        svg.renderToCanvas(Canvas(bitmap), RectF(0f, 0f, outW.toFloat(), outH.toFloat()))
        trace?.mark("软解完成")
        return DecodedImage(
            bitmap, w.toInt().coerceAtLeast(1), h.toInt().coerceAtLeast(1),
            scaled = target != null,
            detail = "androidsvg 矢量渲染（${outW}×$outH）"
        )
    }

    // ------------------------------------------------------------------ ICO

    internal data class IcoEntry(
        val width: Int,
        val height: Int,
        val bpp: Int,
        val size: Int,
        val offset: Int
    )

    internal sealed class IcoParsedEntry {
        data class Png(val offset: Int, val size: Int) : IcoParsedEntry()
        data class Dib32(val width: Int, val height: Int, val pixels: IntArray) : IcoParsedEntry()
        data class BmpWrapped(val bmpBytes: ByteArray) : IcoParsedEntry()
    }

    internal fun parseIcoEntries(bytes: ByteArray): List<IcoEntry> {
        if (bytes.size < 22) throw IllegalStateException("ICO 文件头不完整")
        val reserved = (bytes[0].toInt() and 0xFF) or ((bytes[1].toInt() and 0xFF) shl 8)
        val type = (bytes[2].toInt() and 0xFF) or ((bytes[3].toInt() and 0xFF) shl 8)
        val count = (bytes[4].toInt() and 0xFF) or ((bytes[5].toInt() and 0xFF) shl 8)
        if (reserved != 0 || type != 1 || count !in 1..256 || bytes.size < 6 + count * 16) {
            throw IllegalStateException("无效 ICO 目录")
        }
        val dirEnd = 6 + count * 16
        val entries = ArrayList<IcoEntry>(count)
        for (i in 0 until count) {
            val e = 6 + i * 16
            val w = (bytes[e].toInt() and 0xFF).let { if (it == 0) 256 else it }
            val h = (bytes[e + 1].toInt() and 0xFF).let { if (it == 0) 256 else it }
            val bpp = (bytes[e + 6].toInt() and 0xFF) or ((bytes[e + 7].toInt() and 0xFF) shl 8)
            val sz = ((bytes[e + 8].toLong() and 0xFF) or
                ((bytes[e + 9].toLong() and 0xFF) shl 8) or
                ((bytes[e + 10].toLong() and 0xFF) shl 16) or
                ((bytes[e + 11].toLong() and 0xFF) shl 24))
            val off = ((bytes[e + 12].toLong() and 0xFF) or
                ((bytes[e + 13].toLong() and 0xFF) shl 8) or
                ((bytes[e + 14].toLong() and 0xFF) shl 16) or
                ((bytes[e + 15].toLong() and 0xFF) shl 24))
            if (sz <= 0L || off < dirEnd.toLong() || off + sz > bytes.size.toLong()) continue
            entries.add(IcoEntry(w, h, bpp, sz.toInt(), off.toInt()))
        }
        entries.sortWith(
            compareByDescending<IcoEntry> { it.width.toLong() * it.height.toLong() }
                .thenByDescending { it.bpp }
                .thenByDescending { it.size }
        )
        return entries
    }

    internal fun decodeIco(bytes: ByteArray, budgetBytes: Long, trace: PerfTrace?): DecodedImage {
        val entries = parseIcoEntries(bytes)
        for (entry in entries) {
            val bmp = try {
                decodeIcoEntry(bytes, entry)
            } catch (_: Exception) {
                null
            } ?: continue
            val srcW = bmp.width
            val srcH = bmp.height
            val target = BitmapBudget.target(srcW, srcH, budgetBytes / 4L)
            val finalBmp = if (target != null && (target.first != srcW || target.second != srcH)) {
                Bitmap.createScaledBitmap(bmp, target.first, target.second, true).also {
                    if (it !== bmp) bmp.recycle()
                }
            } else {
                bmp
            }
            trace?.mark("软解完成")
            return DecodedImage(
                bitmap = finalBmp,
                srcWidth = srcW,
                srcHeight = srcH,
                scaled = target != null,
                detail = "ICO 容器解码（${finalBmp.width}×${finalBmp.height}）"
            )
        }
        throw IllegalStateException("ICO 中没有可解码的图像条目")
    }

    internal fun decodeIcoEntry(bytes: ByteArray, entry: IcoEntry): Bitmap? {
        val parsed = decodeIcoEntryPure(bytes, entry) ?: return null
        return when (parsed) {
            is IcoParsedEntry.Png -> runCatching {
                BitmapFactory.Options().apply { inPreferredConfig = Bitmap.Config.ARGB_8888 }.let { opts ->
                    BitmapFactory.decodeByteArray(bytes, parsed.offset, parsed.size, opts)
                }
            }.getOrNull()

            is IcoParsedEntry.Dib32 ->
                Bitmap.createBitmap(parsed.pixels, parsed.width, parsed.height, Bitmap.Config.ARGB_8888)

            is IcoParsedEntry.BmpWrapped -> runCatching {
                BitmapFactory.decodeByteArray(parsed.bmpBytes, 0, parsed.bmpBytes.size)
            }.getOrNull()
        }
    }

    internal fun decodeIcoEntryPure(bytes: ByteArray, entry: IcoEntry): IcoParsedEntry? {
        val off = entry.offset
        val size = entry.size
        if (off < 0 || size <= 0) return null
        val entryEndLong = off.toLong() + size.toLong()
        if (entryEndLong > bytes.size.toLong()) return null

        if (size >= 8 &&
            bytes[off] == 0x89.toByte() && bytes[off + 1] == 0x50.toByte() &&
            bytes[off + 2] == 0x4E.toByte() && bytes[off + 3] == 0x47.toByte() &&
            bytes[off + 4] == 0x0D.toByte() && bytes[off + 5] == 0x0A.toByte() &&
            bytes[off + 6] == 0x1A.toByte() && bytes[off + 7] == 0x0A.toByte()
        ) {
            return IcoParsedEntry.Png(off, size)
        }
        // DIB (BITMAPINFOHEADER / BITMAPV4 / V5)
        if (size < 40) return null
        val dibSize = readU32Le(bytes, off)
        if (dibSize < 40L || dibSize > size.toLong()) return null
        val dibW = readI32Le(bytes, off + 4)
        val rawDibH = readI32Le(bytes, off + 8)
        if (dibW <= 0 || dibW > 4096 || rawDibH == 0 || rawDibH == Int.MIN_VALUE) return null
        val topDown = rawDibH < 0
        val absDibH = kotlin.math.abs(rawDibH)
        val actualH = if (entry.height > 0 && absDibH >= entry.height * 2) absDibH / 2 else absDibH
        if (actualH !in 1..4096) return null
        val pixelCountLong = dibW.toLong() * actualH.toLong()
        if (pixelCountLong <= 0L || pixelCountLong > 4096L * 4096L) return null

        val bpp = ((bytes[off + 14].toInt() and 0xFF) or ((bytes[off + 15].toInt() and 0xFF) shl 8))
        if (bpp != 1 && bpp != 4 && bpp != 8 && bpp != 16 && bpp != 24 && bpp != 32) return null
        val compression = readU32Le(bytes, off + 16)
        val clrUsedLong = readU32Le(bytes, off + 32)
        val paletteCountLong = when {
            bpp <= 8 -> if (clrUsedLong > 0L) clrUsedLong else (1L shl bpp)
            else -> clrUsedLong
        }
        if (bpp <= 8 && paletteCountLong > 256L) return null
        val maxPaletteEntries = (size.toLong() - dibSize) / 4L
        if (paletteCountLong < 0L || paletteCountLong > maxPaletteEntries) return null
        val headerEndLong = off.toLong() + dibSize
        val pixelStartLong = headerEndLong + paletteCountLong * 4L
        if (pixelStartLong < headerEndLong || pixelStartLong >= entryEndLong) return null

        // 32-bit uncompressed BGRA DIB: decode directly to preserve alpha channel & apply AND mask if alpha is zeroed
        if (bpp == 32 && compression == 0L) {
            val rowBytesLong = dibW.toLong() * 4L
            val neededLong = rowBytesLong * actualH.toLong()
            if (pixelStartLong + neededLong > entryEndLong) return null
            val pixels = IntArray(pixelCountLong.toInt())
            var hasNonZeroAlpha = false
            for (y in 0 until actualH) {
                val srcRow = if (topDown) y else (actualH - 1 - y)
                val rowOff = (pixelStartLong + srcRow.toLong() * rowBytesLong).toInt()
                val dstBase = y * dibW
                for (x in 0 until dibW) {
                    val p = rowOff + x * 4
                    val b = bytes[p].toInt() and 0xFF
                    val g = bytes[p + 1].toInt() and 0xFF
                    val r = bytes[p + 2].toInt() and 0xFF
                    val a = bytes[p + 3].toInt() and 0xFF
                    if (a != 0) hasNonZeroAlpha = true
                    pixels[dstBase + x] = (a shl 24) or (r shl 16) or (g shl 8) or b
                }
            }
            if (!hasNonZeroAlpha) {
                val andMaskOffLong = pixelStartLong + neededLong
                val andStrideLong = ((dibW.toLong() + 31L) / 32L) * 4L
                val andMaskNeededLong = andStrideLong * actualH.toLong()
                if (andMaskOffLong + andMaskNeededLong <= entryEndLong) {
                    for (y in 0 until actualH) {
                        val srcRow = if (topDown) y else (actualH - 1 - y)
                        val maskRow = (andMaskOffLong + srcRow.toLong() * andStrideLong).toInt()
                        val dstBase = y * dibW
                        for (x in 0 until dibW) {
                            val transparent = ((bytes[maskRow + (x ushr 3)].toInt() ushr (7 - (x and 7))) and 1) != 0
                            val alpha = if (transparent) 0x00 else 0xFF
                            pixels[dstBase + x] = (alpha shl 24) or (pixels[dstBase + x] and 0x00FFFFFF)
                        }
                    }
                } else {
                    for (i in pixels.indices) pixels[i] = pixels[i] or (0xFF shl 24)
                }
            }
            return IcoParsedEntry.Dib32(dibW, actualH, pixels)
        }

        // Fallback for 24/16/8/4/1bpp (or compressed) DIBs: wrap with 14-byte BM file header and patch biHeight -> actualH
        if (size.toLong() > Int.MAX_VALUE.toLong() - 14L) return null
        val bmpBytes = ByteArray(14 + size)
        bmpBytes[0] = 'B'.code.toByte()
        bmpBytes[1] = 'M'.code.toByte()
        val fileSz = bmpBytes.size
        bmpBytes[2] = (fileSz and 0xFF).toByte()
        bmpBytes[3] = ((fileSz ushr 8) and 0xFF).toByte()
        bmpBytes[4] = ((fileSz ushr 16) and 0xFF).toByte()
        bmpBytes[5] = ((fileSz ushr 24) and 0xFF).toByte()
        val dataOffset = (14L + (pixelStartLong - off.toLong())).toInt()
        bmpBytes[10] = (dataOffset and 0xFF).toByte()
        bmpBytes[11] = ((dataOffset ushr 8) and 0xFF).toByte()
        bmpBytes[12] = ((dataOffset ushr 16) and 0xFF).toByte()
        bmpBytes[13] = ((dataOffset ushr 24) and 0xFF).toByte()
        System.arraycopy(bytes, off, bmpBytes, 14, size)
        val patchedH = if (topDown) -actualH else actualH
        bmpBytes[14 + 8] = (patchedH and 0xFF).toByte()
        bmpBytes[14 + 9] = ((patchedH ushr 8) and 0xFF).toByte()
        bmpBytes[14 + 10] = ((patchedH ushr 16) and 0xFF).toByte()
        bmpBytes[14 + 11] = ((patchedH ushr 24) and 0xFF).toByte()
        return IcoParsedEntry.BmpWrapped(bmpBytes)
    }

    private fun readU32Le(b: ByteArray, off: Int): Long =
        ((b[off].toLong() and 0xFF) or
            ((b[off + 1].toLong() and 0xFF) shl 8) or
            ((b[off + 2].toLong() and 0xFF) shl 16) or
            ((b[off + 3].toLong() and 0xFF) shl 24))

    private fun readI32Le(b: ByteArray, off: Int): Int =
        readU32Le(b, off).toInt()
}

/**
 * 轻量 JPEG XL 码流头探测（支持裸码流 `FF 0A` 与 ISOBMFF `JXL ` 容器）。
 * 解析 SizeHeader、ImageMetadata（位深 / 浮点）与 ColourEncoding（primaries / transferFunction）。
 */
internal object JxlProbe {

    data class Info(
        val width: Int,
        val height: Int,
        val bitDepth: Int,
        val isFloat: Boolean = false,
        val xybEncoded: Boolean = true,
        val primaries: Int = 1,
        val transferFunction: Int = 13,
        val wantIcc: Boolean = false
    ) {
        val isPq: Boolean get() = !wantIcc && transferFunction == 16
        val isHlg: Boolean get() = !wantIcc && transferFunction == 18
        val isHdr: Boolean get() = isPq || isHlg || bitDepth > 8 || isFloat
        val isBt2020: Boolean get() = !wantIcc && primaries == 9
        val isP3: Boolean get() = !wantIcc && primaries == 11
    }

    private class BitReader(private val data: ByteArray, startByte: Int = 0) {
        private var bitPos = startByte * 8
        var eof = false

        fun readBool(): Boolean = readBits(1) == 1

        fun readBits(n: Int): Int {
            var v = 0
            for (i in 0 until n) {
                val byteIdx = bitPos ushr 3
                if (byteIdx >= data.size) {
                    eof = true
                    return 0
                }
                val bit = (data[byteIdx].toInt() ushr (bitPos and 7)) and 1
                v = v or (bit shl i)
                bitPos++
            }
            return v
        }

        fun readJxlEnum(): Int = when (readBits(2)) {
            0 -> 0
            1 -> 1
            2 -> 2 + readBits(4)
            else -> 18 + readBits(6)
        }
    }

    fun parse(bytes: ByteArray): Info? {
        val cs = extractCodestreamPrefix(bytes) ?: return null
        if (cs.size < 4 || cs[0] != 0xFF.toByte() || cs[1] != 0x0A.toByte()) return null
        val r = BitReader(cs, startByte = 2)
        val (w, h) = readSizeHeader(r) ?: return null
        if (r.eof || w <= 0 || h <= 0) return null

        val allDefault = r.readBool()
        if (allDefault) {
            return Info(w, h, bitDepth = 8, isFloat = false, xybEncoded = true, primaries = 1, transferFunction = 13)
        }

        val extraFields = r.readBool()
        if (extraFields) {
            r.readBits(3) // orientation - 1
            if (r.readBool()) readSizeHeader(r) // intrinsic_size
            if (r.readBool()) skipPreviewHeader(r)
            if (r.readBool()) skipAnimationHeader(r)
        }

        val floatSample = r.readBool()
        val bitDepth = if (floatSample) {
            val b = when (r.readBits(2)) {
                0 -> 32
                1 -> 16
                2 -> 24
                else -> 1 + r.readBits(6)
            }
            r.readBits(4) // exp_bits - 1
            b
        } else {
            when (r.readBits(2)) {
                0 -> 8
                1 -> 10
                2 -> 12
                else -> 1 + r.readBits(6)
            }
        }
        r.readBool() // modular_16bit_buffer_sufficient

        val numExtra = when (r.readBits(2)) {
            0 -> 0
            1 -> 1
            2 -> 2 + r.readBits(4)
            else -> 1 + r.readBits(12)
        }
        for (i in 0 until numExtra) {
            val dAlpha = r.readBool()
            if (!dAlpha) {
                return Info(w, h, bitDepth, floatSample)
            }
        }

        val xybEncoded = r.readBool()
        val colourDefault = r.readBool()
        if (r.eof) return Info(w, h, bitDepth, floatSample, xybEncoded)
        if (colourDefault) {
            return Info(w, h, bitDepth, floatSample, xybEncoded, primaries = 1, transferFunction = 13)
        }

        val wantIcc = r.readBool()
        val colourSpace = r.readJxlEnum()
        if (wantIcc) {
            return Info(w, h, bitDepth, floatSample, xybEncoded, wantIcc = true)
        }

        if (colourSpace != 2) {
            val whitePoint = r.readJxlEnum()
            if (whitePoint == 2) {
                return Info(w, h, bitDepth, floatSample, xybEncoded)
            }
        }
        var primaries = 1
        if (colourSpace != 1 && colourSpace != 2) {
            primaries = r.readJxlEnum()
            if (primaries == 2) {
                return Info(w, h, bitDepth, floatSample, xybEncoded, primaries = primaries)
            }
        }
        val haveGamma = r.readBool()
        val transfer = if (haveGamma) {
            r.readBits(24)
            0
        } else {
            r.readJxlEnum()
        }
        if (r.eof) return Info(w, h, bitDepth, floatSample, xybEncoded)
        return Info(
            width = w,
            height = h,
            bitDepth = bitDepth,
            isFloat = floatSample,
            xybEncoded = xybEncoded,
            primaries = primaries,
            transferFunction = transfer,
            wantIcc = false
        )
    }

    private fun readSizeHeader(r: BitReader): Pair<Int, Int>? {
        val div8 = r.readBool()
        val h: Int
        val w: Int
        if (div8) {
            h = (r.readBits(5) + 1) * 8
            val ratio = r.readBits(3)
            w = if (ratio == 0) (r.readBits(5) + 1) * 8 else ratioWidth(h, ratio)
        } else {
            h = 1 + readSizeU32(r)
            val ratio = r.readBits(3)
            w = if (ratio == 0) 1 + readSizeU32(r) else ratioWidth(h, ratio)
        }
        return if (r.eof) null else (w to h)
    }

    private fun readSizeU32(r: BitReader): Int = when (r.readBits(2)) {
        0 -> r.readBits(9)
        1 -> r.readBits(13)
        2 -> r.readBits(18)
        else -> r.readBits(30)
    }

    private fun ratioWidth(h: Int, ratio: Int): Int = when (ratio) {
        1 -> h
        2 -> (h.toLong() * 12 / 10).toInt()
        3 -> (h.toLong() * 4 / 3).toInt()
        4 -> (h.toLong() * 3 / 2).toInt()
        5 -> (h.toLong() * 16 / 9).toInt()
        6 -> (h.toLong() * 5 / 4).toInt()
        7 -> h * 2
        else -> h
    }

    private fun skipPreviewHeader(r: BitReader) {
        val div8 = r.readBool()
        if (div8) {
            r.readBits(5)
            if (r.readBits(3) == 0) r.readBits(5)
        } else {
            skipU32Bits(r, 6, 8, 10, 12)
            if (r.readBits(3) == 0) skipU32Bits(r, 6, 8, 10, 12)
        }
    }

    private fun skipAnimationHeader(r: BitReader) {
        // tps_numerator: U32(Val(100), Val(1000), BitsOffset(10,1), BitsOffset(30,1))
        when (r.readBits(2)) {
            2 -> r.readBits(10)
            3 -> r.readBits(30)
        }
        // tps_denominator: U32(Val(1), Val(1001), BitsOffset(8,1), BitsOffset(10,1))
        when (r.readBits(2)) {
            2 -> r.readBits(8)
            3 -> r.readBits(10)
        }
        // num_loops: U32(Val(0), Bits(3), Bits(16), Bits(32))
        when (r.readBits(2)) {
            1 -> r.readBits(3)
            2 -> r.readBits(16)
            3 -> r.readBits(32)
        }
        r.readBool() // have_timecodes
    }

    private fun skipU32Bits(r: BitReader, b0: Int, b1: Int, b2: Int, b3: Int) {
        val bits = when (r.readBits(2)) {
            0 -> b0
            1 -> b1
            2 -> b2
            else -> b3
        }
        r.readBits(bits)
    }

    private fun extractCodestreamPrefix(bytes: ByteArray): ByteArray? {
        if (bytes.size < 4) return null
        if (bytes[0] == 0xFF.toByte() && bytes[1] == 0x0A.toByte()) {
            return if (bytes.size <= 512) bytes else bytes.copyOf(512)
        }
        if (bytes.size >= 12 && bytes[4] == 'J'.code.toByte() && bytes[5] == 'X'.code.toByte() &&
            bytes[6] == 'L'.code.toByte() && bytes[7] == ' '.code.toByte()
        ) {
            val out = java.io.ByteArrayOutputStream(256)
            var p = 0
            val limit = bytes.size.toLong()
            while (p.toLong() + 8L <= limit && out.size() < 256) {
                val sz = ((bytes[p].toLong() and 0xFF) shl 24) or
                    ((bytes[p + 1].toLong() and 0xFF) shl 16) or
                    ((bytes[p + 2].toLong() and 0xFF) shl 8) or
                    (bytes[p + 3].toLong() and 0xFF)
                val type = String(bytes, p + 4, 4, Charsets.US_ASCII)
                val payload: Int
                val boxEnd: Int
                if (sz == 0L) {
                    payload = p + 8
                    boxEnd = bytes.size
                } else if (sz == 1L) {
                    if (p.toLong() + 16L > limit) break
                    val extSize = ((bytes[p + 8].toLong() and 0xFF) shl 56) or
                        ((bytes[p + 9].toLong() and 0xFF) shl 48) or
                        ((bytes[p + 10].toLong() and 0xFF) shl 40) or
                        ((bytes[p + 11].toLong() and 0xFF) shl 32) or
                        ((bytes[p + 12].toLong() and 0xFF) shl 24) or
                        ((bytes[p + 13].toLong() and 0xFF) shl 16) or
                        ((bytes[p + 14].toLong() and 0xFF) shl 8) or
                        (bytes[p + 15].toLong() and 0xFF)
                    if (extSize < 16L) break
                    payload = p + 16
                    boxEnd = if (extSize > limit - p.toLong()) bytes.size else (p.toLong() + extSize).toInt()
                } else if (sz in 2L..7L) {
                    break
                } else {
                    payload = p + 8
                    boxEnd = if (sz > limit - p.toLong()) bytes.size else (p.toLong() + sz).toInt()
                }
                if (type == "jxlc" && payload < boxEnd) {
                    val take = minOf(256, boxEnd - payload)
                    out.write(bytes, payload, take)
                    break
                } else if (type == "jxlp" && payload + 4 < boxEnd) {
                    val take = minOf(256 - out.size(), boxEnd - (payload + 4))
                    out.write(bytes, payload + 4, take)
                }
                if (boxEnd <= p) break
                p = boxEnd
            }
            return out.toByteArray().takeIf { it.size >= 4 }
        }
        return null
    }
}
