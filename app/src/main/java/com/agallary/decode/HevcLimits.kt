package com.agallary.decode

import android.media.MediaCodecList
import android.media.MediaFormat
import com.agallary.util.AppLog

/**
 * HEVC（H.265）硬件解码器的能力边界。
 *
 * HEIC/HEIF 的像素载荷是 HEVC 帧，平台通过 `video/hevc` 的 MediaCodec 解码 ——
 * 和 AVIF 借 AV1 解码器一模一样。所以判断"能不能硬解"的方式也一样：
 * 问系统这台机有没有 HEVC 硬件解码器、它声明的最大宽高是多少。
 *
 * 与 AVIF 的区别（**不要照搬**）：
 * · AV1 在手机上普及较晚，很多机型只有软解，且各家 4K/8K 档位差别大；
 * · HEVC 普及早得多，几乎都有硬件解码器，但**8K HEVC 仍然少见**，
 *   而且部分机型只支持 4K 或 1080p 档位，需要按实际声明值判断；
 * · HEIC 还有 **grid**（把大图切成多个 tile 存）的形态，真正送解码器的是小块，
 *   所以判断尺寸时不能用画布尺寸，要用 tile 尺寸 —— 本类只管"整帧"的边界。
 */
object HevcLimits {

    private const val MIME_HEVC = "video/hevc"

    class Info(val hwMaxWidth: Int, val hwMaxHeight: Int, val hasHardware: Boolean) {
        val hwMaxEdge: Int get() = maxOf(hwMaxWidth, hwMaxHeight)
    }

    val info: Info by lazy { query() }

    val hasHardwareHevc: Boolean get() = info.hasHardware
    val hwMaxWidth: Int get() = info.hwMaxWidth
    val hwMaxHeight: Int get() = info.hwMaxHeight
    val hwMaxEdge: Int get() = info.hwMaxEdge

    /**
     * 这张图能不能交给硬件：有硬件解码器，且尺寸在它声明的范围内。
     *
     * 用 `findDecoderForFormat` 再确认一次具体尺寸（对齐/档位差异），
     * 拿不到就退回"声明单边"的粗判。
     */
    fun hardwareSupports(width: Int, height: Int): Boolean {
        if (width <= 0 || height <= 0) return false
        if (!hasHardwareHevc) return false
        if (hwMaxEdge > 0 && maxOf(width, height) > hwMaxEdge) return false
        return runCatching {
            val format = MediaFormat.createVideoFormat(MIME_HEVC, width, height)
            val list = MediaCodecList(MediaCodecList.REGULAR_CODECS)
            val name = list.findDecoderForFormat(format) ?: return@runCatching (hwMaxEdge > 0)
            val codec = list.codecInfos.firstOrNull { it.name == name }
            codec?.isHardwareAccelerated ?: (hwMaxEdge > 0)
        }.getOrDefault(hwMaxEdge > 0)
    }

    private fun query(): Info {
        var hwWidth = 0
        var hwHeight = 0
        var hardware = false
        val details = StringBuilder()
        runCatching {
            val list = MediaCodecList(MediaCodecList.REGULAR_CODECS)
            for (codec in list.codecInfos) {
                if (!codec.isEncoder) {
                    for (type in codec.supportedTypes) {
                        if (!type.equals(MIME_HEVC, true)) continue
                        val caps = runCatching { codec.getCapabilitiesForType(type) }.getOrNull() ?: continue
                        val video = caps.videoCapabilities ?: continue
                        val w = video.supportedWidths.upper
                        val h = video.supportedHeights.upper
                        if (codec.isHardwareAccelerated) {
                            hardware = true
                            if (w > hwWidth) hwWidth = w
                            if (h > hwHeight) hwHeight = h
                        }
                        details.append(codec.name).append('=')
                            .append(w).append('x').append(h)
                            .append(if (codec.isHardwareAccelerated) "(hw) " else "(sw) ")
                    }
                }
            }
        }
        AppLog.i(
            "系统 HEVC 解码器声明：${details.ifEmpty { "无" }}→ 硬件=${if (hardware) "有" else "无"}" +
                if (hardware) "，硬解边界=${hwWidth}×${hwHeight}" else ""
        )
        return Info(hwWidth, hwHeight, hardware)
    }
}
