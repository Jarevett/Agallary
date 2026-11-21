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

    fun decode(bytes: ByteArray, budgetBytes: Long, trace: PerfTrace? = null): DecodedImage {
        var srcW = 0
        var srcH = 0
        var usedTarget = false
        val source = ImageDecoder.createSource(ByteBuffer.wrap(bytes))
        val bitmap = ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
            srcW = info.size.width
            srcH = info.size.height
            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            decoder.isMutableRequired = false
            val target = BitmapBudget.target(srcW, srcH, budgetBytes / 4)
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
            detail = if (usedTarget) "系统解码器，按预算缩放" else "系统解码器"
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
        trace: PerfTrace?
    ): DecodedImage = when (format) {
        com.agallary.format.ImageFormat.WEBP,
        com.agallary.format.ImageFormat.BMP,
        com.agallary.format.ImageFormat.GIF -> decodeWithBitmapFactory(bytes, budgetBytes, trace)

        com.agallary.format.ImageFormat.JXL -> decodeJxl(bytes, budgetBytes, wideColor, trace)
        com.agallary.format.ImageFormat.SVG -> decodeSvg(bytes, budgetBytes, trace)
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
                detail = if (lowColor) "平台软件解码器（RGB_565）" else "平台软件解码器"
            )
        }
        val scaledBmp = Bitmap.createScaledBitmap(decoded, target.first, target.second, true)
        if (scaledBmp !== decoded) decoded.recycle()
        AppLog.i("缩放解码：${srcW}×$srcH → ${target.first}×${target.second}（${SystemClock.elapsedRealtime() - started}ms）")
        return DecodedImage(
            scaledBmp, srcW, srcH, scaled = true,
            detail = if (lowColor) "平台软件解码器，RGB_565 按预算缩放" else "平台软件解码器，按预算缩放"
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
        trace: PerfTrace?
    ): DecodedImage {
        val coder = com.awxkee.jxlcoder.JxlCoder
        val size = coder.getSize(bytes)
        val srcW = size?.width ?: 0
        val srcH = size?.height ?: 0
        if (srcW <= 0 || srcH <= 0) throw IllegalStateException("无法解析 JPEG XL 尺寸")

        // HDR / 宽色深：JPEG XL 支持 10/12bit 与 PQ/HLG，用 RGBA_F16 才不丢
        // 位深。每像素 8 字节，先按 8 字节算预算，装不下再退回 8888。
        val f16Budget = BitmapBudget.target(srcW, srcH, budgetBytes / 8)
        val useF16 = wideColor && f16Budget != null
        val bpp = if (useF16) 8L else 4L
        val target = BitmapBudget.target(srcW, srcH, budgetBytes / bpp)
        val config = if (useF16) {
            com.awxkee.jxlcoder.PreferredColorConfig.RGBA_F16
        } else {
            com.awxkee.jxlcoder.PreferredColorConfig.RGBA_8888
        }
        val bitmap = if (target != null) {
            coder.decodeSampled(
                bytes, target.first, target.second,
                config,
                com.awxkee.jxlcoder.ScaleMode.RESIZE,
                com.awxkee.jxlcoder.JxlResizeFilter.LANCZOS,
                com.awxkee.jxlcoder.JxlToneMapper.REC2408
            )
        } else {
            coder.decode(
                bytes,
                config,
                com.awxkee.jxlcoder.ScaleMode.FIT,
                com.awxkee.jxlcoder.JxlToneMapper.REC2408
            )
        }
        trace?.mark("软解完成")
        return DecodedImage(
            bitmap, srcW, srcH,
            scaled = target != null,
            detail = buildString {
                append("libjxl")
                if (useF16) append("，RGBA_F16（HDR）")
                if (target != null) append("，按预算缩放")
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
            detail = "androidsvg 渲染 ${outW}×$outH"
        )
    }
}
