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

                // 动图路由（纯函数规划 + 显式兜底日志）：
                // · AVIF (`avis`)：优先自研 libdav1d 多帧软解（规避三星 One UI ImageDecoder/AnimatedImageDrawable
                //   接管 image/avif 后报错、卡死或只出单帧静图的问题），不可用再兜底系统 ImageDecoder，最终兜底首帧静图；
                // · HEIF (`msf1`/`pict`)：系统 ImageDecoder 已知损坏时直接跳过 4s 等待走 HeifFrameDrawable；
                // · JXL / GIF / WebP：先试动图通道，失败自动降级首帧静图解码。
                val animBmff = (format == ImageFormat.AVIF || format == ImageFormat.HEIF) && isAnimatedBmff(bytes)
                val imageDecoderBroken = NativeSelfTest.stateOf(avif.capabilities) == NativeSelfTest.State.UNAVAILABLE ||
                    (format == ImageFormat.HEIF && avif.capabilities.heifState == 2)
                val animPlan = resolveAnimRoutePlan(format, animBmff, imageDecoderBroken)
                for (step in animPlan) {
                    when (step) {
                        AnimRouteStep.JXL_LIBJXL -> {
                            val anim = runCatching {
                                JxlFrameDrawable.open(bytes, BitmapBudget.normalBytes())
                            }.onFailure {
                                AppLog.w("[Anim] JXL 多帧软解异常，回退静图：${it.message}")
                            }.getOrNull()
                            if (anim != null) {
                                createdDrawable = anim.drawable
                                if (!isActive) throw CancellationException()
                                AppLog.i("[Anim] route format=JXL via=JxlFrameDrawable ${anim.width}x${anim.height} frames=${anim.frames}")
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

                        AnimRouteStep.AVIF_LIBDAV1D -> {
                            val avifAnim = runCatching {
                                AvifAnimatedDrawable.open(bytes, BitmapBudget.normalBytes())
                            }.onFailure {
                                AppLog.w("[Anim] AVIF libdav1d 动图打开异常：${it.message}")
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
                                    fallbackReason = "libdav1d 多帧软解"
                                )
                            }
                            AppLog.w("[Anim] AVIF libdav1d 动图不可用，继续尝试兜底通道")
                        }

                        AnimRouteStep.SYSTEM_IMAGE_DECODER -> {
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
                            if (animBmff || format == ImageFormat.GIF) {
                                AppLog.i("[Anim] ImageDecoder 未产出动图（format=${format.label} animated=${animated?.animated}），继续回退")
                            }
                        }

                        AnimRouteStep.HEIF_SEQUENCE -> {
                            val heifAnim = runCatching {
                                HeifFrameDrawable.open(bytes, BitmapBudget.normalBytes())
                            }.onFailure {
                                AppLog.w("[Anim] HEIC HeifFrameDrawable 异常：${it.message}")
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
                            AppLog.w("[Anim] HEIC 序列动图不可用，降级为静图首帧解码")
                        }

                        AnimRouteStep.STATIC_FALLBACK -> Unit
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

        internal enum class AnimRouteStep {
            AVIF_LIBDAV1D,
            SYSTEM_IMAGE_DECODER,
            HEIF_SEQUENCE,
            JXL_LIBJXL,
            STATIC_FALLBACK
        }

        /**
         * 规划动图路由优先级（纯逻辑，便于 JVM 单元测试）：
         * - AVIF (`avis`) 首选自研 `libdav1d` 多帧软解，彻底避开三星 One UI `ImageDecoder` / `AnimatedImageDrawable`
         *   声称支持 `image/avif` 却抛错/卡住/只出单帧的厂商缺陷；
         * - HEIF (`msf1`/`pict`) 若本机 `ImageDecoder` 已知损坏，跳过 4s 超时直接走 `HeifFrameDrawable`；
         * - 所有动图在末尾均保留 `STATIC_FALLBACK` 保证最差也能出首帧而不显示空白/报错。
         */
        internal fun resolveAnimRoutePlan(
            format: ImageFormat,
            isAnimatedBmff: Boolean,
            imageDecoderBroken: Boolean
        ): List<AnimRouteStep> = when (format) {
            ImageFormat.JXL -> listOf(AnimRouteStep.JXL_LIBJXL, AnimRouteStep.STATIC_FALLBACK)
            ImageFormat.AVIF -> if (!isAnimatedBmff) {
                listOf(AnimRouteStep.STATIC_FALLBACK)
            } else if (imageDecoderBroken) {
                listOf(AnimRouteStep.AVIF_LIBDAV1D, AnimRouteStep.STATIC_FALLBACK)
            } else {
                listOf(AnimRouteStep.AVIF_LIBDAV1D, AnimRouteStep.SYSTEM_IMAGE_DECODER, AnimRouteStep.STATIC_FALLBACK)
            }
            ImageFormat.HEIF -> if (!isAnimatedBmff) {
                listOf(AnimRouteStep.STATIC_FALLBACK)
            } else if (imageDecoderBroken) {
                listOf(AnimRouteStep.HEIF_SEQUENCE, AnimRouteStep.STATIC_FALLBACK)
            } else {
                listOf(AnimRouteStep.SYSTEM_IMAGE_DECODER, AnimRouteStep.HEIF_SEQUENCE, AnimRouteStep.STATIC_FALLBACK)
            }
            ImageFormat.GIF, ImageFormat.WEBP -> listOf(
                AnimRouteStep.SYSTEM_IMAGE_DECODER,
                AnimRouteStep.STATIC_FALLBACK
            )
            else -> emptyList()
        }

        /**
         * 判断 BMFF 容器是不是"图像序列"（动图）。
         * AVIF 动图的 brand 里有 `avis`，HEIF 序列有 `msf1` 或顶层 `moov` 轨道；静图不会带。
         */
        internal fun isAnimatedBmff(bytes: ByteArray): Boolean {
            if (bytes.size < 16) return false
            val ftyp = String(bytes, 4, 4, Charsets.US_ASCII)
            if (ftyp == "ftyp") {
                val rawSize = ((bytes[0].toLong() and 0xFF) shl 24) or ((bytes[1].toLong() and 0xFF) shl 16) or
                    ((bytes[2].toLong() and 0xFF) shl 8) or (bytes[3].toLong() and 0xFF)
                var p = 8
                var end = bytes.size
                if (rawSize == 1L) {
                    if (bytes.size < 24) return HeifSequenceExtractor.hasSequenceTrack(bytes)
                    val ext = ((bytes[8].toLong() and 0xFF) shl 56) or
                        ((bytes[9].toLong() and 0xFF) shl 48) or
                        ((bytes[10].toLong() and 0xFF) shl 40) or
                        ((bytes[11].toLong() and 0xFF) shl 32) or
                        ((bytes[12].toLong() and 0xFF) shl 24) or
                        ((bytes[13].toLong() and 0xFF) shl 16) or
                        ((bytes[14].toLong() and 0xFF) shl 8) or
                        (bytes[15].toLong() and 0xFF)
                    if (ext < 24L) return HeifSequenceExtractor.hasSequenceTrack(bytes)
                    p = 16
                    end = minOf(ext, bytes.size.toLong()).toInt()
                } else if (rawSize >= 16L) {
                    end = minOf(rawSize, bytes.size.toLong()).toInt()
                } else if (rawSize != 0L) {
                    return HeifSequenceExtractor.hasSequenceTrack(bytes)
                }
                val minorOff = p + 4
                while (p + 4 <= end) {
                    if (p == minorOff) {
                        p += 4
                        continue
                    }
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
