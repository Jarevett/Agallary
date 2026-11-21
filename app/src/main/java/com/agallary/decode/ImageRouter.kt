package com.agallary.decode

import com.agallary.format.FormatSniffer
import com.agallary.format.ImageFormat
import com.agallary.model.DecodeOutcome
import com.agallary.model.DecodeStrategy
import com.agallary.util.AppLog
import com.agallary.util.PerfTrace
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * 统一解码入口：按**文件头**识别格式，再路由到对应解码器。
 *
 * | 格式 | 解码器 | 说明 |
 * | --- | --- | --- |
 * | AVIF | [AvifDecoder] | 三条通道（直连/ImageDecoder/软解）保持原样 |
 * | PNG / JPEG | [SystemDecoder] | 系统 `ImageDecoder`，不内置 |
 * | WebP / BMP | [SoftwareDecoders] | 平台软件解码器（libwebp / 内置 BMP） |
 * | JPEG XL | [SoftwareDecoders] | libjxl（jxl-coder） |
 * | SVG | [SoftwareDecoders] | androidsvg 渲染 |
 * | TIFF | [TiffDecoder] | 自包含解码器 |
 *
 * 刻意不看扩展名：相册里把 AVIF 存成 .jpg 很常见，按名字会走错。
 */
class ImageRouter(private val avif: AvifDecoder) {

    suspend fun decode(
        bytes: ByteArray,
        strategy: DecodeStrategy,
        wideColor: Boolean = true,
        trace: PerfTrace? = null,
        info: AvifProbe.ContainerInfo? = null,
        fullResolution: Boolean = false,
        /** RAW 解码要落临时文件（LibRaw 只吃路径），由调用方传 cacheDir */
        cacheDir: java.io.File? = null
    ): DecodeOutcome = withContext(Dispatchers.Default) {
        val started = System.currentTimeMillis()
        val format = FormatSniffer.detect(bytes)

        // WebP2：格式能认出来，但世界上还没有可用的解码器
        if (format == ImageFormat.WEBP2) {
            return@withContext DecodeOutcome(
                error = "WebP2 目前没有可用的解码器（libwebp2 未发布，FFmpeg 也未实现），无法显示",
                used = DecodeStrategy.SOFTWARE,
                elapsedMs = System.currentTimeMillis() - started
            )
        }

        // 动画 JPEG XL：jxl-coder 的静图 API 只会出第一帧，这里先试多帧接口
        if (format == ImageFormat.JXL) {
            val anim = runCatching { JxlFrameDrawable.open(bytes, BitmapBudget.normalBytes()) }.getOrNull()
            if (anim != null) {
                AppLog.i("动图：JXL ${anim.width}×${anim.height}，${anim.frames} 帧")
                return@withContext DecodeOutcome(
                    drawable = anim.drawable,
                    animated = true,
                    used = DecodeStrategy.SOFTWARE,
                    sourceWidth = anim.width,
                    sourceHeight = anim.height,
                    elapsedMs = System.currentTimeMillis() - started,
                    fallbackReason = "JPEG XL：libjxl 逐帧软解"
                )
            }
        }

        // 动图优先：GIF 天然是动图容器；WebP 可能是；AVIF/HEIF 要看 brand（avis / msf1）
        if (format == ImageFormat.GIF || format == ImageFormat.WEBP ||
            ((format == ImageFormat.AVIF || format == ImageFormat.HEIF) && isAnimatedBmff(bytes))
        ) {
            val animated = AnimatedDecoders.decodeDrawable(bytes, BitmapBudget.normalBytes())
            if (animated != null && animated.animated) {
                AppLog.i("动图：${format.label} ${animated.width}×${animated.height}")
                return@withContext DecodeOutcome(
                    drawable = animated.drawable,
                    animated = true,
                    used = DecodeStrategy.SOFTWARE,
                    sourceWidth = animated.width,
                    sourceHeight = animated.height,
                    elapsedMs = System.currentTimeMillis() - started,
                    fallbackReason = "${format.label}：系统动图解码器"
                )
            }
        }

        if (format == ImageFormat.AVIF) {
            AppLog.i("开始解码：格式=AVIF，输入 ${bytes.size} 字节，策略=$strategy")
            return@withContext avif.decode(
                bytes, strategy, wideColor, trace, info, fullResolution
            )
        }
        if (format == ImageFormat.UNKNOWN) {
            return@withContext DecodeOutcome(
                error = "无法识别的图片格式（文件头不认识）",
                used = strategy,
                elapsedMs = System.currentTimeMillis() - started
            )
        }

        AppLog.i("开始解码：格式=${format.label}，输入 ${bytes.size} 字节，策略=$strategy")
        val budget = if (fullResolution) BitmapBudget.fullBytes() else BitmapBudget.normalBytes()

        if (format == ImageFormat.HEIF) {
            return@withContext decodeHeif(bytes, budget, wideColor, trace, started)
        }

        try {
            val decoded = if (format.usesSystemDecoder) {
                SystemDecoder.decode(bytes, budget, trace)
            } else if (format == ImageFormat.TIFF) {
                // CR2 / NEF / ARW / DNG / RAF… 全是 TIFF 家族，先让 LibRaw 试一次；
                // 打不开（普通扫描 TIFF）就退回自研解码器，行为不变。
                val rawFirst = cacheDir?.let { dir ->
                    runCatching { RawDecoder.decode(bytes, budget, dir) }.getOrNull()
                }
                if (rawFirst != null) {
                    DecodedImage(
                        bitmap = rawFirst.bitmap,
                        srcWidth = rawFirst.srcWidth,
                        srcHeight = rawFirst.srcHeight,
                        scaled = rawFirst.scaled,
                        detail = rawFirst.detail
                    )
                } else {
                    TiffDecoder.decode(bytes, budget, trace)
                }
            } else {
                SoftwareDecoders.decode(format, bytes, budget, fullResolution, wideColor, trace)
            }
            DecodeOutcome(
                bitmap = decoded.bitmap,
                // 徽标只分硬件/软件：PNG/JPEG 走系统解码器，但也没有专门的硬件通路，
                // 统一显示"软件解码"，具体通道写在说明里
                used = DecodeStrategy.SOFTWARE,
                sourceWidth = decoded.srcWidth,
                sourceHeight = decoded.srcHeight,
                elapsedMs = System.currentTimeMillis() - started,
                fallbackReason = "${format.label}：${decoded.detail}",
                hasGainmap = hasGainmap(decoded.bitmap)
            )
        } catch (t: Throwable) {
            val message = t.message?.takeIf { it.isNotBlank() } ?: t::class.java.simpleName
            AppLog.e("解码失败（${format.label}）：$message")
            DecodeOutcome(
                error = "${format.label} 解码失败：$message",
                used = DecodeStrategy.SOFTWARE,
                elapsedMs = System.currentTimeMillis() - started
            )
        }
    }
    /**
     * Ultra HDR：Android 14 起 `ImageDecoder` 会把内嵌增益图挂到 Bitmap 上，
     * 这里只做探测（真正合成由硬件 Canvas 在 COLOR_MODE_HDR 窗口里完成）。
     */
    private fun hasGainmap(bitmap: android.graphics.Bitmap?): Boolean {
        if (bitmap == null || android.os.Build.VERSION.SDK_INT < 34) return false
        return runCatching { bitmap.hasGainmap() }.getOrDefault(false)
    }

    /**
     * 判断 BMFF 容器是不是"图像序列"（动图）。
     * AVIF 动图的 brand 里有 `avis`，HEIF 序列有 `msf1`；静图不会带。
     */
    private fun isAnimatedBmff(bytes: ByteArray): Boolean {
        if (bytes.size < 16) return false
        val boxSize = ((bytes[0].toInt() and 0xFF) shl 24) or ((bytes[1].toInt() and 0xFF) shl 16) or
            ((bytes[2].toInt() and 0xFF) shl 8) or (bytes[3].toInt() and 0xFF)
        if (boxSize < 16 || boxSize > bytes.size) return false
        var p = 8
        while (p + 4 <= boxSize) {
            val brand = String(bytes, p, 4, Charsets.US_ASCII).lowercase()
            if (brand == "avis" || brand == "msf1") return true
            p += 4
        }
        return false
    }

    /**
     * HEIC/HEIF：能硬解走硬件（HEVC），否则软件（libheif），动图交给系统播放。
     * 具体判定在 [HeicDecoder]，这里只负责把结果翻译成统一的 [DecodeOutcome]。
     */
    private suspend fun decodeHeif(
        bytes: ByteArray,
        budget: Long,
        wideColor: Boolean,
        trace: PerfTrace?,
        started: Long
    ): DecodeOutcome = withContext(Dispatchers.Default) {
        try {
            val result = HeicDecoder.decode(bytes, budget, wideColor, avif.capabilities, trace)
            DecodeOutcome(
                bitmap = result.bitmap,
                used = if (result.detail.contains("软件")) {
                    DecodeStrategy.SOFTWARE
                } else {
                    DecodeStrategy.NATIVE
                },
                sourceWidth = result.srcWidth,
                sourceHeight = result.srcHeight,
                elapsedMs = System.currentTimeMillis() - started,
                fallbackReason = result.detail
            )
        } catch (t: Throwable) {
            val message = t.message?.takeIf { it.isNotBlank() } ?: t::class.java.simpleName
            AppLog.e("解码失败（HEIC/HEIF）：$message")
            DecodeOutcome(
                error = "HEIC/HEIF 解码失败：$message",
                used = DecodeStrategy.SOFTWARE,
                elapsedMs = System.currentTimeMillis() - started
            )
        }
    }
}
