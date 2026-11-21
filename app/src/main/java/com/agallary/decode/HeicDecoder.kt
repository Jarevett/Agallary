package com.agallary.decode

import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.os.SystemClock
import com.agallary.util.AppLog
import com.agallary.util.PerfTrace
import com.radzivon.bartoshyk.avif.coder.Coder
import com.radzivon.bartoshyk.avif.coder.PreferredColorConfig
import com.radzivon.bartoshyk.avif.coder.ScaleMode
import com.radzivon.bartoshyk.avif.coder.ScalingQuality
import java.nio.ByteBuffer

/**
 * HEIC / HEIF 解码：**能硬解就硬解，不能就软件解**（判断方式参照 AVIF，但边界单独算）。
 *
 * 三条路径：
 * 1. **硬件**：`ImageDecoder` → 平台的 `video/hevc` MediaCodec（多数机型有硬件 HEVC）。
 *    前置条件：`HevcLimits` 判断这张图的尺寸在硬件声明范围内。
 * 2. **软件**：jxl/avif 同门的 `Coder`（libheif + HEVC 软解）。用于：
 *    · 尺寸超出硬件边界；· 硬件路径失败；· 10bit HDR 且开了宽色深（软件能保住 F16/1010102）。
 * 3. **动图**：不播放。产品决定只取静态首帧（msf1 容器的首个 item 就是主图）。
 */
object HeicDecoder {

    private const val HEIF_BROKEN = 2

    class Result(
        val bitmap: Bitmap? = null,
        val srcWidth: Int,
        val srcHeight: Int,
        val scaled: Boolean = false,
        val detail: String = ""
    )

    fun decode(
        bytes: ByteArray,
        budgetBytes: Long,
        wideColor: Boolean,
        caps: DeviceCapabilities? = null,
        trace: PerfTrace? = null
    ): Result {
        val started = SystemClock.elapsedRealtime()
        val info = HeifProbe.parse(bytes) ?: throw IllegalStateException("HEIC 容器解析失败")
        AppLog.i(
            "HEIC 容器：${info.width}×${info.height}，位深=${info.bitDepth}，动图=${info.animated}，" +
                "brands=${info.brands.joinToString("/")}"
        )

        // 系统 ImageDecoder 在这台 ROM 上可能整体坏掉（实测报 "Failed to create image decoder"，
        // 每次白等约 4 秒）。AVIF 自检已判定不可用时，HEIC 也直接跳过 —— 同一条 ImageDecoder 通路。
        val nativeUsable = caps?.let {
            it.heifState != HEIF_BROKEN && NativeSelfTest.stateOf(it) != NativeSelfTest.State.UNAVAILABLE
        } ?: true

        // 产品决定：不播 HEIF 动图，一律取静态首帧。
        // 动图容器（msf1）的首帧就是主图，静态解码得到的就是第一帧。
        if (info.animated) {
            AppLog.i("HEIC 动图容器：按静态首帧解码（不支持播放）")
        }

        if (!nativeUsable) {
            AppLog.i("HEIC 跳过系统解码：本机 ImageDecoder 通道已知不可用")
        }

        // 10bit 源且用户要宽色深：硬件 ImageDecoder 只给 8bit，直接走软件保住 HDR
        val needHdr = wideColor && info.bitDepth > 8
        val hwOk = HevcLimits.hardwareSupports(info.width, info.height)

        if (hwOk && !needHdr && nativeUsable) {
            val attempt = runCatching { SystemDecoder.decode(bytes, budgetBytes, trace) }
            attempt.getOrNull()?.let { decoded ->
                trace?.mark("原生结束")
                AppLog.i(
                    "HEIC 硬解：${info.width}×${info.height} → ${decoded.bitmap.width}×${decoded.bitmap.height}" +
                        "，${SystemClock.elapsedRealtime() - started}ms"
                )
                return Result(
                    bitmap = decoded.bitmap,
                    srcWidth = info.width,
                    srcHeight = info.height,
                    scaled = decoded.scaled,
                    detail = "HEIC 硬件解码（HEVC）"
                )
            }
            val message = attempt.exceptionOrNull()?.message ?: ""
            if (message.contains("Failed to create image decoder", ignoreCase = true)) {
                caps?.heifState = HEIF_BROKEN
                AppLog.w("能力表更新：本机 ImageDecoder 解不了 HEIC，后续直接软解")
            }
            AppLog.w("HEIC 硬解失败，转软件：$message")
        } else {
            AppLog.i(
                "HEIC 跳过硬解：尺寸=${info.width}×${info.height}，硬件边界=${HevcLimits.hwMaxWidth}×" +
                    "${HevcLimits.hwMaxHeight}，位深=${info.bitDepth}，宽色深=$wideColor"
            )
        }

        // ------------------------------------------------ 软件
        val coder = Coder()
        val target = BitmapBudget.target(info.width, info.height, budgetBytes / 4)
        val config = if (wideColor) PreferredColorConfig.DEFAULT else PreferredColorConfig.RGBA_8888
        val bitmap = if (target != null) {
            coder.decodeSampled(
                bytes, target.first, target.second, config, ScaleMode.RESIZE, ScalingQuality.DEFAULT
            )
        } else {
            coder.decode(bytes, config)
        }
        trace?.mark("软解完成")
        AppLog.i(
            "HEIC 软解：${info.width}×${info.height} → ${bitmap.width}×${bitmap.height} " +
                "${bitmap.config}，${SystemClock.elapsedRealtime() - started}ms"
        )
        return Result(
            bitmap = bitmap,
            srcWidth = info.width,
            srcHeight = info.height,
            scaled = target != null,
            detail = "HEIC 软件解码（libheif）"
        )
    }

}
