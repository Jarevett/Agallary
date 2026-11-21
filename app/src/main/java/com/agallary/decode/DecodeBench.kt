package com.agallary.decode

import android.content.Context
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.net.Uri
import com.agallary.util.AppLog
import com.agallary.util.UriIo
import com.radzivon.bartoshyk.avif.coder.Coder
import com.radzivon.bartoshyk.avif.coder.PreferredColorConfig
import com.radzivon.bartoshyk.avif.coder.ScaleMode
import com.radzivon.bartoshyk.avif.coder.ScalingQuality
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.nio.ByteBuffer
import kotlin.math.max
import kotlin.math.sqrt

/**
 * 【仅调试版】解码配置对照实验。
 *
 * 目的：把"软解哪一步慢""原生能不能缩着解""硬件位图是否更快"这类问题
 * 变成可测量的数字，而不是靠猜。
 *
 * 触发方式：
 *   adb shell am start -n com.agallary/.MainActivity \
 *       --ez bench true -d file:///data/data/com.agallary/files/u_c.avif
 *
 * 输出：logcat 里以 "BENCH" 开头的若干行，包含每项配置的耗时与输出位图信息。
 */
object DecodeBench {

    private const val MAX_BITMAP_BYTES = 80L * 1024 * 1024

    suspend fun run(context: Context, uri: Uri) = withContext(Dispatchers.Default) {
        val coder = Coder()
        val t0 = System.currentTimeMillis()

        val bytes = runCatching { UriIo.readBytes(context, uri) }.getOrElse {
            AppLog.e("BENCH 读取失败：${it.message}")
            return@withContext
        }
        val tRead = System.currentTimeMillis() - t0
        AppLog.i("BENCH ===== ${uri.lastPathSegment}，${bytes.size} 字节，读取=${tRead}ms =====")

        // 预热：首次调用包含 native 库加载，单独计时
        val tWarm = System.currentTimeMillis()
        val size = runCatching { coder.getSize(bytes) }.getOrNull()
        AppLog.i("BENCH 首次 getSize（含库加载）=${System.currentTimeMillis() - tWarm}ms，尺寸=${size?.width}×${size?.height}")
        val tSize2 = System.currentTimeMillis()
        coder.getSize(bytes)
        AppLog.i("BENCH 二次 getSize=${System.currentTimeMillis() - tSize2}ms")

        val w = size?.width ?: 0
        val h = size?.height ?: 0
        if (w <= 0 || h <= 0) return@withContext

        // 与正式逻辑一致的安全目标尺寸（超过 80MB 位图时缩放）
        fun budgetTarget(bytesPerPixel: Int): Pair<Int, Int>? {
            val budgetPx = MAX_BITMAP_BYTES / bytesPerPixel
            val total = w.toLong() * h
            if (total <= budgetPx) return null
            val s = sqrt(budgetPx.toDouble() / total)
            return max(1, (w * s).toInt()) to max(1, (h * s).toInt())
        }

        fun measure(label: String, block: () -> Bitmap?) {
            val t = System.currentTimeMillis()
            val bmp = runCatching(block).getOrElse { t2 ->
                AppLog.i("BENCH $label -> 失败(${System.currentTimeMillis() - t}ms)：${t2.message ?: t2::class.java.simpleName}")
                return
            }
            val ms = System.currentTimeMillis() - t
            if (bmp == null) {
                AppLog.i("BENCH $label -> 无输出（${ms}ms）")
            } else {
                AppLog.i(
                    "BENCH $label -> ${ms}ms，${bmp.width}×${bmp.height}，" +
                        "配置=${bmp.config}，${bmp.byteCount / 1024 / 1024}MB"
                )
                bmp.recycle()
            }
        }

        val target8 = budgetTarget(4)
        val target16 = budgetTarget(8)

        // --- 软解码：不同输出色彩配置（全尺寸，不做缩放） ---
        measure("软解 RGBA_8888 全尺寸") { coder.decode(bytes, PreferredColorConfig.RGBA_8888) }
        measure("软解 DEFAULT 全尺寸") { coder.decode(bytes, PreferredColorConfig.DEFAULT) }
        measure("软解 RGBA_F16 全尺寸") { coder.decode(bytes, PreferredColorConfig.RGBA_F16) }
        measure("软解 RGBA_1010102 全尺寸") { coder.decode(bytes, PreferredColorConfig.RGBA_1010102) }

        // --- 软解码：缩放质量对比（同一目标尺寸） ---
        val ts = (target8 ?: target16)
        if (ts != null) {
            for (q in listOf(ScalingQuality.FASTEST, ScalingQuality.DEFAULT, ScalingQuality.HIGH)) {
                measure("软解 缩放到 ${ts.first}×${ts.second} + $q") {
                    coder.decodeSampled(bytes, ts.first, ts.second, PreferredColorConfig.DEFAULT, ScaleMode.RESIZE, q)
                }
            }
            // 缩到屏幕级尺寸，观察缩放比越大是否越省时间
            measure("软解 缩放到 ${w / 2}×${h / 2}") {
                coder.decodeSampled(bytes, w / 2, h / 2, PreferredColorConfig.DEFAULT, ScaleMode.RESIZE, ScalingQuality.DEFAULT)
            }
        } else {
            AppLog.i("BENCH 位图未超预算，跳过缩放对比")
        }

        // --- 原生通道：全尺寸 / 指定目标尺寸 / 硬件位图 ---
        val source = { ImageDecoder.createSource(ByteBuffer.wrap(bytes)) }

        measure("原生 全尺寸") {
            ImageDecoder.decodeBitmap(source()) { d, _, _ ->
                d.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                d.isMutableRequired = false
            }
        }

        val nativeTarget = ts ?: (1920 to (1920 * h / max(1, w)))
        measure("原生 指定目标 ${nativeTarget.first}×${nativeTarget.second}") {
            ImageDecoder.decodeBitmap(source()) { d, _, _ ->
                d.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                d.isMutableRequired = false
                d.setTargetSize(nativeTarget.first, nativeTarget.second)
            }
        }

        measure("原生 硬件位图 指定目标 ${nativeTarget.first}×${nativeTarget.second}") {
            ImageDecoder.decodeBitmap(source()) { d, _, _ ->
                d.allocator = ImageDecoder.ALLOCATOR_HARDWARE
                d.isMutableRequired = false
                d.setTargetSize(nativeTarget.first, nativeTarget.second)
            }
        }

        measure("软解 硬件位图 缩放") {
            coder.decodeSampled(
                bytes, nativeTarget.first, nativeTarget.second,
                PreferredColorConfig.HARDWARE, ScaleMode.RESIZE, ScalingQuality.DEFAULT
            )
        }

        AppLog.i("BENCH ===== 结束，总耗时 ${System.currentTimeMillis() - t0}ms =====")
    }
}
