package com.agallary.decode

import com.agallary.format.FormatSniffer
import com.agallary.format.ImageFormat
import com.agallary.model.DecodeOutcome
import com.agallary.model.DecodeStrategy
import com.agallary.util.AppLog
import com.agallary.util.PerfTrace
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.isActive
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
        cacheDir: java.io.File? = null,
        /** 物理屏幕支持广色域时，SDR 色调映射优先输出 Display-P3（非 HDR 广色域 LCD） */
        preferP3: Boolean = false,
        /** 屏幕匹配首帧长边上限（>0 时对非原图模式的 >20MP 普通 SDR AVIF 做 ARGB_8888 屏幕首帧解码） */
        maxSidePx: Int = 0
    ): DecodeOutcome {
        var createdDrawable: android.graphics.drawable.Drawable? = null
        return try {
            withContext(Dispatchers.Default) {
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
                        createdDrawable = anim.drawable
                        if (!isActive) throw CancellationException()
                        AppLog.i("动图：JXL ${anim.width}×${anim.height}，${anim.frames} 帧")
                        return@withContext DecodeOutcome(
                            drawable = anim.drawable,
                            animated = true,
                            used = DecodeStrategy.SOFTWARE,
                            sourceWidth = anim.width,
                            sourceHeight = anim.height,
                            elapsedMs = System.currentTimeMillis() - started,
                            fallbackReason = "libjxl 多帧软解"
                        )
                    }
                }

                // 动图优先：GIF 天然是动图容器；WebP 可能是；AVIF/HEIF 要看 brand（avis / msf1）或 moov 序列轨道
                if (format == ImageFormat.GIF || format == ImageFormat.WEBP ||
                    ((format == ImageFormat.AVIF || format == ImageFormat.HEIF) && isAnimatedBmff(bytes))
                ) {
                    val animated = AnimatedDecoders.decodeDrawable(bytes, BitmapBudget.normalBytes())
                    if (animated != null && animated.animated) {
                        AppLog.i("[Anim] route format=${format.label} via=ImageDecoder ${animated.width}x${animated.height}")
                        return@withContext DecodeOutcome(
                            drawable = animated.drawable,
                            animated = true,
                            used = DecodeStrategy.SOFTWARE,
                            sourceWidth = animated.width,
                            sourceHeight = animated.height,
                            elapsedMs = System.currentTimeMillis() - started,
                            fallbackReason = "系统动图解码器"
                        )
                    }
                    if (format == ImageFormat.AVIF) {
                        val avifAnim = runCatching {
                            AvifAnimatedDrawable.open(bytes, BitmapBudget.normalBytes())
                        }.getOrNull()
                        if (avifAnim != null) {
                            createdDrawable = avifAnim.drawable
                            if (!isActive) throw CancellationException()
                            AppLog.i("[Anim] route format=AVIF via=AvifAnimatedDrawable ${avifAnim.width}x${avifAnim.height} frames=${avifAnim.frames}")
                            return@withContext DecodeOutcome(
                                drawable = avifAnim.drawable,
                                animated = true,
                                used = DecodeStrategy.SOFTWARE,
                                sourceWidth = avifAnim.width,
                                sourceHeight = avifAnim.height,
                                elapsedMs = System.currentTimeMillis() - started,
                                fallbackReason = "libavif 多帧软解"
                            )
                        }
                    }
                    if (format == ImageFormat.HEIF) {
                        val heifAnim = runCatching {
                            HeifFrameDrawable.open(bytes, BitmapBudget.normalBytes())
                        }.getOrNull()
                        if (heifAnim != null) {
                            createdDrawable = heifAnim.drawable
                            if (!isActive) throw CancellationException()
                            AppLog.i("[Anim] route format=HEIF via=HeifFrameDrawable ${heifAnim.width}x${heifAnim.height} frames=${heifAnim.frames}")
                            return@withContext DecodeOutcome(
                                drawable = heifAnim.drawable,
                                animated = true,
                                used = DecodeStrategy.NATIVE,
                                sourceWidth = heifAnim.width,
                                sourceHeight = heifAnim.height,
                                elapsedMs = System.currentTimeMillis() - started,
                                fallbackReason = "HEVC 序列帧解码"
                            )
                        }
                    }
                }

                if (format == ImageFormat.AVIF) {
                    AppLog.i("开始解码：格式=AVIF，输入 ${bytes.size} 字节，策略=$strategy")
                    return@withContext avif.decode(
                        bytes, strategy, wideColor, trace, info, fullResolution, preferP3, maxSidePx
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
                    return@withContext decodeHeif(bytes, budget, wideColor, preferP3, trace, started)
                }

                try {
                    if (format == ImageFormat.JPEG) {
                        val fastJpeg = FastImageDecoder.decodeJpegBytesFast(bytes, budget, wideColor, trace)
                        if (fastJpeg != null) {
                            return@withContext DecodeOutcome(
                                bitmap = fastJpeg.decoded.bitmap,
                                used = DecodeStrategy.SOFTWARE,
                                sourceWidth = fastJpeg.decoded.srcWidth,
                                sourceHeight = fastJpeg.decoded.srcHeight,
                                elapsedMs = System.currentTimeMillis() - started,
                                fallbackReason = fastJpeg.decoded.detail,
                                hasGainmap = fastJpeg.hasGainmap
                            )
                        }
                    }
                    val decoded = when {
                        format.usesSystemDecoder -> SystemDecoder.decode(bytes, budget, trace)
                        format == ImageFormat.RAW || format == ImageFormat.TIFF ->
                            decodeTiffOrRaw(format, bytes, budget, cacheDir, trace)
                        else -> SoftwareDecoders.decode(format, bytes, budget, fullResolution, wideColor, trace, preferP3)
                    }
                    val hadGainmap = hasGainmap(decoded.bitmap)
                    val outBmp = if (hadGainmap && !wideColor) {
                        FastImageDecoder.stripGainmapSafe(decoded.bitmap)
                    } else {
                        decoded.bitmap
                    }
                    DecodeOutcome(
                        bitmap = outBmp,
                        // 徽标只分硬件/软件：PNG/JPEG 走系统解码器，但也没有专门的硬件通路，
                        // 统一显示"软件解码"，具体通道写在说明里
                        used = DecodeStrategy.SOFTWARE,
                        sourceWidth = decoded.srcWidth,
                        sourceHeight = decoded.srcHeight,
                        elapsedMs = System.currentTimeMillis() - started,
                        fallbackReason = decoded.detail,
                        hasGainmap = hadGainmap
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
        } catch (c: CancellationException) {
            createdDrawable.releaseIfNative()
            throw c
        }
    }
    /** TIFF 家族细分：Adobe DNG、相机 RAW（CR2/NEF/ARW/PEF/SRW 等）与普通 TIFF */
    enum class TiffKind { DNG, CAMERA_RAW, PLAIN_TIFF }

    private fun decodeTiffOrRaw(
        format: ImageFormat,
        bytes: ByteArray,
        budget: Long,
        cacheDir: java.io.File?,
        trace: PerfTrace?
    ): DecodedImage {
        fun RawDecoder.Result.toDecoded(): DecodedImage =
            DecodedImage(bitmap, srcWidth, srcHeight, scaled, detail)

        if (format == ImageFormat.RAW) {
            RawDecoder.decodeEmbeddedPreview(bytes, budget, minLongEdge = 1024)?.let {
                AppLog.i("[RAW] hit=embedded_preview_1024 size=${it.bitmap.width}x${it.bitmap.height}")
                return it.toDecoded()
            }
            runCatching { SystemDecoder.decode(bytes, budget, trace) }
                .onSuccess {
                    AppLog.i("[RAW] hit=SystemDecoder size=${it.bitmap.width}x${it.bitmap.height}")
                    return it
                }
                .onFailure { AppLog.d("[RAW] SystemDecoder 跳过：${it.message}") }
            cacheDir?.let { dir ->
                RawDecoder.decodeViaLibRaw(bytes, budget, dir)?.let {
                    AppLog.i("[RAW] hit=LibRaw size=${it.bitmap.width}x${it.bitmap.height}")
                    return it.toDecoded()
                }
            }
            RawDecoder.decodeEmbeddedPreview(bytes, budget, minLongEdge = 320)?.let {
                AppLog.i("[RAW] hit=embedded_preview_320 size=${it.bitmap.width}x${it.bitmap.height}")
                return it.toDecoded()
            }
            throw IllegalStateException("不支持该 RAW 格式或缺少可用内嵌预览")
        }

        val kind = classifyTiff(bytes)
        AppLog.i("[TIFF] classify=$kind size=${bytes.size}")
        return when (kind) {
            TiffKind.DNG -> {
                runCatching { SystemDecoder.decode(bytes, budget, trace) }
                    .onSuccess {
                        AppLog.i("[DNG] hit=SystemDecoder size=${it.bitmap.width}x${it.bitmap.height}")
                        return it
                    }
                    .onFailure { AppLog.w("[DNG] SystemDecoder 失败：${it.message}") }
                RawDecoder.decodeEmbeddedPreview(bytes, budget, minLongEdge = 640)?.let {
                    AppLog.i("[DNG] hit=embedded_preview_640 size=${it.bitmap.width}x${it.bitmap.height}")
                    return it.toDecoded()
                }
                cacheDir?.let { dir ->
                    RawDecoder.decodeViaLibRaw(bytes, budget, dir)?.let {
                        AppLog.i("[DNG] hit=LibRaw size=${it.bitmap.width}x${it.bitmap.height}")
                        return it.toDecoded()
                    }
                }
                runCatching { TiffDecoder.decode(bytes, budget, trace) }
                    .onSuccess {
                        AppLog.i("[DNG] hit=TiffDecoder size=${it.bitmap.width}x${it.bitmap.height}")
                        return it
                    }
                    .onFailure { AppLog.w("[DNG] TiffDecoder 失败：${it.message}") }
                RawDecoder.decodeEmbeddedPreview(bytes, budget, minLongEdge = 160)?.let {
                    AppLog.i("[DNG] hit=embedded_preview_160 size=${it.bitmap.width}x${it.bitmap.height}")
                    return it.toDecoded()
                }
                throw IllegalStateException("DNG 解码失败（系统/LibRaw/内嵌预览均不可用）")
            }
            TiffKind.CAMERA_RAW -> {
                RawDecoder.decodeEmbeddedPreview(bytes, budget, minLongEdge = 1024)?.let {
                    AppLog.i("[RAW-TIFF] hit=embedded_preview_1024 size=${it.bitmap.width}x${it.bitmap.height}")
                    return it.toDecoded()
                }
                runCatching { SystemDecoder.decode(bytes, budget, trace) }
                    .onSuccess {
                        AppLog.i("[RAW-TIFF] hit=SystemDecoder size=${it.bitmap.width}x${it.bitmap.height}")
                        return it
                    }
                    .onFailure { AppLog.d("[RAW-TIFF] SystemDecoder 跳过：${it.message}") }
                cacheDir?.let { dir ->
                    RawDecoder.decodeViaLibRaw(bytes, budget, dir)?.let {
                        AppLog.i("[RAW-TIFF] hit=LibRaw size=${it.bitmap.width}x${it.bitmap.height}")
                        return it.toDecoded()
                    }
                }
                RawDecoder.decodeEmbeddedPreview(bytes, budget, minLongEdge = 320)?.let {
                    AppLog.i("[RAW-TIFF] hit=embedded_preview_320 size=${it.bitmap.width}x${it.bitmap.height}")
                    return it.toDecoded()
                }
                throw IllegalStateException("相机 RAW 解码失败（缺少可用内嵌预览且系统/LibRaw 均不支持）")
            }
            TiffKind.PLAIN_TIFF -> {
                val tiffResult = runCatching { TiffDecoder.decode(bytes, budget, trace) }
                tiffResult.getOrNull()?.let {
                    AppLog.i("[TIFF] hit=TiffDecoder size=${it.bitmap.width}x${it.bitmap.height}")
                    return it
                }
                val tiffErr = tiffResult.exceptionOrNull()!!
                AppLog.w("[TIFF] TiffDecoder 失败：${tiffErr.message}")
                runCatching { SystemDecoder.decode(bytes, budget, trace) }
                    .onSuccess {
                        AppLog.i("[TIFF] fallback=SystemDecoder size=${it.bitmap.width}x${it.bitmap.height}")
                        return it
                    }
                RawDecoder.decodeEmbeddedPreview(bytes, budget, minLongEdge = 640)?.let {
                    AppLog.i("[TIFF] fallback=embedded_preview_640 size=${it.bitmap.width}x${it.bitmap.height}")
                    return it.toDecoded()
                }
                cacheDir?.let { dir ->
                    RawDecoder.decodeViaLibRaw(bytes, budget, dir)?.let {
                        AppLog.i("[TIFF] fallback=LibRaw size=${it.bitmap.width}x${it.bitmap.height}")
                        return it.toDecoded()
                    }
                }
                throw tiffErr
            }
        }
    }

    companion object {
        /** 区分 Adobe DNG、相机 RAW（CR2/NEF/ARW/PEF/SRW）与普通 TIFF */
        fun classifyTiff(bytes: ByteArray): TiffKind {
            if (bytes.size < 14) return TiffKind.PLAIN_TIFF
            val b0 = bytes[0].toInt() and 0xFF
            val b1 = bytes[1].toInt() and 0xFF
            val little = when {
                b0 == 0x49 && b1 == 0x49 -> true
                b0 == 0x4D && b1 == 0x4D -> false
                else -> return TiffKind.PLAIN_TIFF
            }
            fun u16(p: Int): Int {
                if (p + 1 >= bytes.size) return 0
                return if (little) (bytes[p].toInt() and 0xFF) or ((bytes[p + 1].toInt() and 0xFF) shl 8)
                else ((bytes[p].toInt() and 0xFF) shl 8) or (bytes[p + 1].toInt() and 0xFF)
            }
            fun u32(p: Int): Long {
                if (p + 3 >= bytes.size) return 0L
                return if (little) {
                    (bytes[p].toLong() and 0xFF) or
                        ((bytes[p + 1].toLong() and 0xFF) shl 8) or
                        ((bytes[p + 2].toLong() and 0xFF) shl 16) or
                        ((bytes[p + 3].toLong() and 0xFF) shl 24)
                } else {
                    ((bytes[p].toLong() and 0xFF) shl 24) or
                        ((bytes[p + 1].toLong() and 0xFF) shl 16) or
                        ((bytes[p + 2].toLong() and 0xFF) shl 8) or
                        (bytes[p + 3].toLong() and 0xFF)
                }
            }
            val magic = u16(2)
            if (magic != 42) return TiffKind.PLAIN_TIFF
            // Canon CR2 signature: "CR\x02\x00" at offset 8
            if (bytes[8] == 'C'.code.toByte() && bytes[9] == 'R'.code.toByte() &&
                bytes[10] == 2.toByte() && bytes[11] == 0.toByte()
            ) {
                return TiffKind.CAMERA_RAW
            }
            val ifdOffset = u32(4)
            if (ifdOffset < 8L || ifdOffset + 2L > bytes.size) return TiffKind.PLAIN_TIFF
            val count = u16(ifdOffset.toInt()).coerceAtMost(256)
            var isDng = false
            var hasSubIfds = false
            var isRawCfa = false
            var isThumbIfd0 = false
            var hasUnsupportedCompression = false
            for (i in 0 until count) {
                val entryOff = ifdOffset.toInt() + 2 + i * 12
                if (entryOff + 12 > bytes.size) break
                val tag = u16(entryOff)
                val type = u16(entryOff + 2)
                val cnt = u32(entryOff + 4)
                val inlineVal = if (type == 3 && cnt == 1L) u16(entryOff + 8) else u32(entryOff + 8).toInt()
                when (tag) {
                    0xC612 -> isDng = true
                    0x014A -> hasSubIfds = true
                    262 -> if (cnt == 1L && (inlineVal == 32803 || inlineVal == 34892)) isRawCfa = true
                    254 -> if (cnt == 1L && inlineVal == 1) isThumbIfd0 = true
                    259 -> if (cnt == 1L && inlineVal !in setOf(1, 5, 8, 32946, 32773)) {
                        hasUnsupportedCompression = true
                    }
                }
            }
            if (isDng) return TiffKind.DNG
            if (hasSubIfds || isRawCfa || isThumbIfd0 || hasUnsupportedCompression) return TiffKind.CAMERA_RAW
            return TiffKind.PLAIN_TIFF
        }

        /**
         * 判断 BMFF 容器是不是"图像序列"（动图）。
         * AVIF 动图的 brand 里有 `avis`，HEIF 序列有 `msf1` 或顶层 `moov` 轨道；静图不会带。
         */
        internal fun isAnimatedBmff(bytes: ByteArray): Boolean {
            if (bytes.size < 16) return false
            val boxSize = ((bytes[0].toInt() and 0xFF) shl 24) or ((bytes[1].toInt() and 0xFF) shl 16) or
                ((bytes[2].toInt() and 0xFF) shl 8) or (bytes[3].toInt() and 0xFF)
            if (boxSize in 16..bytes.size) {
                var p = 8
                while (p + 4 <= boxSize) {
                    val brand = String(bytes, p, 4, Charsets.US_ASCII).lowercase()
                    if (brand == "avis" || brand == "msf1") return true
                    p += 4
                }
            }
            return HeifSequenceExtractor.hasSequenceTrack(bytes)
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
     * HEIC/HEIF：能硬解走硬件（HEVC），否则软件（libheif），动图交给系统播放。
     * 具体判定在 [HeicDecoder]，这里只负责把结果翻译成统一的 [DecodeOutcome]。
     */
    private suspend fun decodeHeif(
        bytes: ByteArray,
        budget: Long,
        wideColor: Boolean,
        preferP3: Boolean,
        trace: PerfTrace?,
        started: Long
    ): DecodeOutcome = withContext(Dispatchers.Default) {
        try {
            val result = HeicDecoder.decode(bytes, budget, wideColor, avif.capabilities, trace, preferP3)
            val hadGainmap = hasGainmap(result.bitmap)
            val outBmp = if (hadGainmap && !wideColor && result.bitmap != null) {
                FastImageDecoder.stripGainmapSafe(result.bitmap)
            } else {
                result.bitmap
            }
            DecodeOutcome(
                bitmap = outBmp,
                used = if (result.detail.contains("软")) {
                    DecodeStrategy.SOFTWARE
                } else {
                    DecodeStrategy.NATIVE
                },
                sourceWidth = result.srcWidth,
                sourceHeight = result.srcHeight,
                elapsedMs = System.currentTimeMillis() - started,
                fallbackReason = result.detail,
                hasGainmap = hadGainmap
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
