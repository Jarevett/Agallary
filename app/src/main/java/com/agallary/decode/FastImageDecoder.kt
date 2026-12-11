package com.agallary.decode

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageDecoder
import android.graphics.Matrix
import android.net.Uri
import android.os.Build
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.util.Size
import androidx.exifinterface.media.ExifInterface
import com.agallary.format.FormatSniffer
import com.agallary.format.ImageFormat
import com.agallary.model.DecodeOutcome
import com.agallary.model.DecodeStrategy
import com.agallary.util.AppLog
import com.agallary.util.PerfTrace
import java.io.File
import java.io.FileInputStream
import java.io.InputStream
import java.nio.ByteBuffer
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * 零拷贝直连屏幕分辨率极速解码器（需求 R3-8 & R6-4；2.3.0 JPG 全链路加速）。
 *
 * 针对常见静态图片（JPEG / PNG / 静态 WebP / 静态 HEIF），跳过整文件 ByteArray 读取与原图全量分配：
 * 1. 单次 64KB 文件头探测 [probeStaticImage] 一次拿到真实格式、显示宽高、EXIF 方向、UltraHDR/MPF 标记与
 *    内嵌 EXIF 缩略图位置，同时预热 `HdrSyncProbe` 缓存，彻底消除多次 ContentResolver/FD 打开与 `ExifInterface` 重复解析；
 * 2. 有本地可读路径 `localPath` 时直连 `File` 绕过 MediaProvider Binder IPC 与 FUSE 代理；
 * 3. JPG 按屏幕分辨率精准计算 2 的幂次 libjpeg-turbo DCT 采样级 [chooseJpegSampleSize]（1/2/4/8/16），
 *    消除 `setTargetSize` 非整比触发的中间缓冲与 CPU 二次重采样；
 *    - 普通/大图 SDR JPG（无旋转）与 HDR 关闭时的 UltraHDR JPG 走 `BitmapFactory`（复用 64KB `inTempStorage`，跳过次级 GainMap 解码）；
 *    - HDR 开启时的 UltraHDR/GainMap JPG（API 34+）与旋转 JPG 走 `ImageDecoder.setTargetSampleSize`，
 *      零画质退化、完整保留 GainMap 与 Display-P3/sRGB 色彩空间；
 * 4. 超过 24MP 或单边 > 6000px 的大图随后挂接 [TiledRegionDecoder] 进行金字塔按需切块解码，
 *    普通中图（≤ 24MP 且单边 ≤ 6000px）及跳切块的高像素 UltraHDR 图在放大 > 1.35× 时通过 [decodeFullResolution]
 *    零堆拷贝流式升级为全分辨率。
 */
object FastImageDecoder {

    private class HeaderPeekAbort : RuntimeException()

    /** 复用 64KB 解码临时缓冲，避免每张图/每块瓦片反复向 native 申请释放 */
    private val decodeTempStorage = object : ThreadLocal<ByteArray>() {
        override fun initialValue(): ByteArray = ByteArray(64 * 1024)
    }

    private val HDRGM_BYTES = "hdrgm:".toByteArray(Charsets.US_ASCII)
    private val GAINMAP_BYTES = "GainMap".toByteArray(Charsets.US_ASCII)
    private val ISO_21496_BYTES = "urn:iso:std:iso:ts:21496".toByteArray(Charsets.US_ASCII)
    private val EXIF_HEADER = byteArrayOf(0x45, 0x78, 0x69, 0x66, 0x00, 0x00) // "Exif\0\0"
    private val MPF_HEADER = byteArrayOf(0x4D, 0x50, 0x46, 0x00) // "MPF\0"

    /** 单次 64KB 头部扫描提取的 JPEG 元信息（纯内存字节解析，零 Bitmap 分配、零 ExifInterface 流打开） */
    internal data class JpegHeaderInfo(
        val rawWidth: Int = 0,
        val rawHeight: Int = 0,
        val orientation: Int = ExifInterface.ORIENTATION_NORMAL,
        /** 是否明确解析到 EXIF 方向或已扫完 SOS（false 表示 64KB 前既未见 EXIF 也未到 SOS，方向未知） */
        val orientationKnown: Boolean = false,
        val isLikelyHdr: Boolean = false,
        val mayHaveGainmap: Boolean = true,
        val reachedSos: Boolean = false,
        /** 内嵌 EXIF 缩略图相对文件头的偏移与长度（<=0 表示无） */
        val exifThumbOffset: Int = -1,
        val exifThumbLength: Int = 0
    ) {
        val swapsAxes: Boolean get() = orientation in 5..8
        val displayWidth: Int get() = if (swapsAxes) rawHeight else rawWidth
        val displayHeight: Int get() = if (swapsAxes) rawWidth else rawHeight
        val hasDimensions: Boolean get() = rawWidth > 0 && rawHeight > 0
    }

    /** 单次头部探测完整结果：供 ViewerScreen、FastImageDecoder、TiledRegionDecoder 共享复用 */
    data class StaticProbeResult(
        val format: ImageFormat,
        val rawWidth: Int = 0,
        val rawHeight: Int = 0,
        val orientation: Int = ExifInterface.ORIENTATION_NORMAL,
        val orientationKnown: Boolean = true,
        val isLikelyHdr: Boolean = false,
        val mayHaveGainmap: Boolean = false,
        val isHdrPng: Boolean = false,
        val isHdrHeif: Boolean = false,
        val exifThumbOffset: Int = -1,
        val exifThumbLength: Int = 0
    ) {
        val swapsAxes: Boolean get() = orientation in 5..8
        val displayWidth: Int get() = if (swapsAxes) rawHeight else rawWidth
        val displayHeight: Int get() = if (swapsAxes) rawWidth else rawHeight
        val hasDimensions: Boolean get() = displayWidth > 0 && displayHeight > 0
    }

    data class FastResult(
        val outcome: DecodeOutcome,
        val format: ImageFormat,
        /** 是否为了屏幕首显做了降采样 */
        val screenDownscaled: Boolean,
        /** 本次探测到的 EXIF 方向（供 TiledRegionDecoder 直接复用，免再读一次 ExifInterface） */
        val orientation: Int = ExifInterface.ORIENTATION_NORMAL
    )

    internal data class JpegBytesResult(
        val decoded: DecodedImage,
        val hasGainmap: Boolean
    )

    /** 优先解析可直接顺序读取的本地 File（绕过 MediaProvider Binder IPC 与 FUSE 代理） */
    internal fun resolveReadableFile(uri: Uri, localPath: String?): File? {
        val candidate = localPath?.takeIf { it.isNotBlank() }
            ?: (if (uri.scheme == "file") uri.path?.takeIf { it.isNotBlank() } else null)
            ?: return null
        val f = File(candidate)
        return if (f.isFile && f.canRead()) f else null
    }

    /**
     * 单次 64KB 头部探测：一次完成格式识别、宽高解析、EXIF 方向、UltraHDR/GainMap/cICP 检测与
     * `HdrSyncProbe` 缓存预热。非可快解静态格式（动图 / AVIF / RAW / JXL / TIFF / SVG 等）返回 null。
     */
    fun probeStaticImage(
        context: Context,
        uri: Uri,
        localPath: String? = null
    ): StaticProbeResult? {
        val directFile = resolveReadableFile(uri, localPath)
        val header = peekHeader(context, uri, 64 * 1024, directFile) ?: return null
        val format = FormatSniffer.detect(header)
        if (!isFastEligible(format, header)) return null

        return when (format) {
            ImageFormat.JPEG -> {
                val info = parseJpegHeader(header)
                val isHdr = info?.isLikelyHdr == true
                if (info != null && (info.reachedSos || isHdr)) {
                    HdrSyncProbe.markHdr(uri, isHdr)
                }
                StaticProbeResult(
                    format = ImageFormat.JPEG,
                    rawWidth = info?.rawWidth ?: 0,
                    rawHeight = info?.rawHeight ?: 0,
                    orientation = info?.orientation ?: ExifInterface.ORIENTATION_NORMAL,
                    orientationKnown = info?.orientationKnown == true,
                    isLikelyHdr = isHdr,
                    mayHaveGainmap = info?.mayHaveGainmap ?: true,
                    exifThumbOffset = info?.exifThumbOffset ?: -1,
                    exifThumbLength = info?.exifThumbLength ?: 0
                )
            }
            ImageFormat.PNG -> {
                val dims = parsePngDimensions(header)
                val hdrPng = HdrSyncProbe.isPngHdrCicp(header)
                HdrSyncProbe.markHdr(uri, hdrPng)
                StaticProbeResult(
                    format = ImageFormat.PNG,
                    rawWidth = dims?.first ?: 0,
                    rawHeight = dims?.second ?: 0,
                    isLikelyHdr = hdrPng,
                    isHdrPng = hdrPng
                )
            }
            ImageFormat.WEBP -> {
                val dims = parseWebpDimensions(header)
                HdrSyncProbe.markHdr(uri, false)
                StaticProbeResult(
                    format = ImageFormat.WEBP,
                    rawWidth = dims?.first ?: 0,
                    rawHeight = dims?.second ?: 0
                )
            }
            ImageFormat.HEIF -> {
                if (heifNeedsBoxScan(header) && heifStreamHasMoov(context, uri, directFile)) {
                    return null
                }
                val heifHead = if (header.size >= 64 * 1024 && HeifProbe.parse(header) == null) {
                    peekHeader(context, uri, 128 * 1024, directFile) ?: header
                } else header
                val heifInfo = HeifProbe.parse(heifHead)
                val isHdr = heifInfo?.isHdr == true
                if (heifInfo != null) {
                    HdrSyncProbe.markHdr(uri, isHdr)
                }
                StaticProbeResult(
                    format = ImageFormat.HEIF,
                    rawWidth = heifInfo?.width ?: 0,
                    rawHeight = heifInfo?.height ?: 0,
                    orientationKnown = false,
                    isLikelyHdr = isHdr,
                    isHdrHeif = isHdr
                )
            }
            else -> null
        }
    }

    /** 仅窥探文件头 4KB 判断是否属于可流式快解 / 可切块的静态格式 */
    fun peekStaticFormat(context: Context, uri: Uri, localPath: String? = null): ImageFormat? {
        val directFile = resolveReadableFile(uri, localPath)
        val header = peekHeader(context, uri, 4096, directFile) ?: return null
        val format = FormatSniffer.detect(header)
        if (!isFastEligible(format, header)) return null
        if (format == ImageFormat.HEIF && heifNeedsBoxScan(header) && heifStreamHasMoov(context, uri, directFile)) {
            return null
        }
        return format
    }

    /** 仅解析图片头部的显示宽高（零像素分配），供 Viewer 门控判定是否触发切块 */
    fun peekDimensions(
        context: Context,
        uri: Uri,
        format: ImageFormat,
        localPath: String? = null
    ): Pair<Int, Int>? = runCatching {
        val directFile = resolveReadableFile(uri, localPath)
        when (format) {
            ImageFormat.JPEG -> {
                val head = peekHeader(context, uri, 64 * 1024, directFile)
                val parsed = head?.let { parseJpegHeader(it) }
                if (parsed != null && parsed.hasDimensions) {
                    return@runCatching parsed.displayWidth to parsed.displayHeight
                }
                peekDimensionsViaBitmapFactory(context, uri, directFile)
            }
            ImageFormat.PNG -> {
                val head = peekHeader(context, uri, 64, directFile)
                head?.let { parsePngDimensions(it) }
                    ?: peekDimensionsViaBitmapFactory(context, uri, directFile)
            }
            ImageFormat.WEBP -> {
                val head = peekHeader(context, uri, 64, directFile)
                head?.let { parseWebpDimensions(it) }
                    ?: peekDimensionsViaBitmapFactory(context, uri, directFile)
            }
            ImageFormat.HEIF -> {
                var dims: Pair<Int, Int>? = null
                runCatching {
                    val source = createImageDecoderSource(context, uri, directFile)
                    ImageDecoder.decodeBitmap(source) { _, info, _ ->
                        if (info.size.width > 0 && info.size.height > 0) {
                            dims = info.size.width to info.size.height
                        }
                        throw HeaderPeekAbort()
                    }
                }
                dims ?: peekHeader(context, uri, 64 * 1024, directFile)?.let { head ->
                    HeifProbe.parse(head)?.let { it.width to it.height }
                }
            }
            else -> null
        }
    }.getOrNull()

    private fun peekDimensionsViaBitmapFactory(
        context: Context,
        uri: Uri,
        directFile: File?
    ): Pair<Int, Int>? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        if (directFile != null) {
            BitmapFactory.decodeFile(directFile.path, bounds)
        } else {
            val pfd = openReadPfd(context, uri, null) ?: return null
            pfd.use { descriptor ->
                BitmapFactory.decodeFileDescriptor(descriptor.fileDescriptor, null, bounds)
            }
        }
        return if (bounds.outWidth > 0 && bounds.outHeight > 0) {
            bounds.outWidth to bounds.outHeight
        } else null
    }

    /** 仅对文件头识别出的常见静态格式尝试零拷贝直解；不适用时返回 null 交回 ImageRouter */
    fun tryDecodeFast(
        context: Context,
        uri: Uri,
        maxSidePx: Int,
        wideColor: Boolean,
        preferP3: Boolean = false,
        localPath: String? = null,
        screenShortPx: Int = 0,
        screenLongPx: Int = 0,
        probeHint: StaticProbeResult? = null
    ): FastResult? {
        val started = SystemClock.elapsedRealtime()
        val directFile = resolveReadableFile(uri, localPath)
        val probe = probeHint ?: probeStaticImage(context, uri, localPath) ?: return null
        val format = probe.format
        if (format == ImageFormat.HEIF && probe.isHdrHeif) {
            AppLog.i("[HDR] FastImageDecoder skip HEIF HDR (effectiveHdr=$wideColor)")
            return null
        }
        val isHdrPng = probe.isHdrPng
        val targetMax = maxSidePx.coerceIn(1600, 3200)

        // 路线 0（2.3.0 JPG 极速直通）：普通/大图 SDR JPG（无旋转）以及 HDR 关闭时的 UltraHDR JPG
        // 直接走 libjpeg-turbo 原生 DCT 采样（BitmapFactory + 复用 inTempStorage），
        // 零 ImageDecoder JNI/Lambda 开销、零 Skia 二次重采样、HDR 关时完全跳过次级 GainMap 解码！
        if (format == ImageFormat.JPEG) {
            val hintSample = if (probe.hasDimensions) {
                chooseJpegSampleSize(probe.displayWidth, probe.displayHeight, targetMax, screenShortPx, screenLongPx)
            } else 1
            if (shouldPreferBitmapFactoryForJpeg(
                    sdkInt = Build.VERSION.SDK_INT,
                    wideColor = wideColor,
                    mayHaveGainmap = probe.mayHaveGainmap,
                    orientation = probe.orientation,
                    sampleSize = hintSample,
                    orientationKnown = probe.orientationKnown
                )
            ) {
                val viaBf = decodeJpegFastViaBitmapFactory(
                    context = context,
                    uri = uri,
                    directFile = directFile,
                    probe = probe,
                    wideColor = wideColor,
                    targetMax = targetMax,
                    screenShortPx = screenShortPx,
                    screenLongPx = screenLongPx,
                    started = started
                )
                if (viaBf != null) return viaBf
            }
        }

        // 路线 1：系统 ImageDecoder 原生流式解码（支持 UltraHDR GainMap、旋转 JPEG、PNG/WebP/HEIF）
        val viaImageDecoder = runCatching {
            val source = createImageDecoderSource(context, uri, directFile)
            var srcW = 0
            var srcH = 0
            var downscaled = false
            var usedDctSample = 1
            val bitmap = ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
                srcW = info.size.width
                srcH = info.size.height
                // 固定 SOFTWARE 分配器（实测比 HARDWARE 快约 3×，且兼容剪贴板/另存为像素读取）；
                // 保持默认 ARGB_8888（不用 MEMORY_POLICY_LOW_RAM 降成 RGB_565），兼顾色彩无色带与低内存。
                decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                decoder.isMutableRequired = false
                if (isHdrPng && !wideColor) {
                    // 非 HDR LCD / 关闭 HDR 时对 cICP PQ/HLG PNG 强制安全 SDR 目标色域，避免发灰或压暗
                    decoder.setTargetColorSpace(
                        android.graphics.ColorSpace.get(
                            if (preferP3) android.graphics.ColorSpace.Named.DISPLAY_P3
                            else android.graphics.ColorSpace.Named.SRGB
                        )
                    )
                }
                val longest = maxOf(srcW, srcH)
                if (format == ImageFormat.JPEG && srcW > 0 && srcH > 0) {
                    // 2.3.0：对 JPEG（含 UltraHDR 与旋转照片）优先采用 2 的幂次 setTargetSampleSize，
                    // 让 libjpeg-turbo 直接在 DCT 频域缩放输出，省去 Skia 额外整图重采样与双倍临时缓冲！
                    val sample = chooseJpegSampleSize(srcW, srcH, targetMax, screenShortPx, screenLongPx)
                    if (sample > 1) {
                        val sampledLong = longest / sample
                        val hardCap = (targetMax * 1.25f).roundToInt().coerceAtLeast(targetMax)
                        if (sampledLong <= hardCap) {
                            decoder.setTargetSampleSize(sample)
                            usedDctSample = sample
                            downscaled = true
                        } else {
                            val scale = targetMax.toFloat() / longest.toFloat()
                            val tw = (srcW * scale).roundToInt().coerceAtLeast(1)
                            val th = (srcH * scale).roundToInt().coerceAtLeast(1)
                            decoder.setTargetSize(tw, th)
                            downscaled = true
                        }
                    }
                } else if (longest > targetMax && srcW > 0 && srcH > 0) {
                    val scale = targetMax.toFloat() / longest.toFloat()
                    val tw = (srcW * scale).roundToInt().coerceAtLeast(1)
                    val th = (srcH * scale).roundToInt().coerceAtLeast(1)
                    decoder.setTargetSize(tw, th)
                    downscaled = true
                }
            }
            val gainmap = Build.VERSION.SDK_INT >= 34 && runCatching { bitmap.hasGainmap() }.getOrDefault(false)
            // 2.2.0：非 HDR 屏幕或用户关闭 HDR 时剥离 UltraHDR 增益图，保留相机原精调 SDR 基图（同时保留 hasGainmap=true 供顶部角标识别）
            val finalBitmap = if (gainmap && !wideColor && Build.VERSION.SDK_INT >= 34) {
                stripGainmapSafe(bitmap)
            } else {
                bitmap
            }
            finalBitmap.prepareToDraw()
            val elapsed = SystemClock.elapsedRealtime() - started
            val willTile = TiledRegionDecoder.isFormatEligible(format) && TiledRegionDecoder.needsTiling(srcW, srcH)
            val outcome = DecodeOutcome(
                bitmap = finalBitmap,
                used = if (format == ImageFormat.HEIF) DecodeStrategy.NATIVE else DecodeStrategy.SOFTWARE,
                sourceWidth = srcW,
                sourceHeight = srcH,
                elapsedMs = elapsed,
                fallbackReason = when {
                    willTile -> "按需切块（512px 瓦片）"
                    usedDctSample > 1 && gainmap -> "系统 ImageDecoder（UltraHDR 1/$usedDctSample DCT）"
                    usedDctSample > 1 -> "系统 ImageDecoder（1/$usedDctSample DCT）"
                    downscaled -> "系统 ImageDecoder（屏幕适配）"
                    else -> "系统 ImageDecoder"
                },
                hasGainmap = gainmap
            )
            FastResult(
                outcome = outcome,
                format = format,
                screenDownscaled = downscaled,
                orientation = probe.orientation
            )
        }.onFailure {
            if (AppLog.verbose) AppLog.d("[Viewer] FastImageDecoder(ImageDecoder) 失败，尝试 BitmapFactory 兜底：${it.message}")
        }.getOrNull()

        if (viaImageDecoder != null) return viaImageDecoder

        // 路线 2：BitmapFactory 流式降采样兜底（专防极端 200MP+ 大图 ImageDecoder 异常）
        return decodeBaseViaBitmapFactory(context, uri, format, targetMax, wideColor, started, directFile, probe)
    }

    /**
     * 零堆拷贝流式全分辨率升级解码（2.3.0）：
     * 供 ViewerScreen 在用户放大 > 1.35× 时原地升级使用，直接从本地 File 或 ContentResolver 流式解码，
     * 避免先 `UriIo.read` 把 15–50MB 整文件拷贝进 Java 堆再交给 ImageRouter。
     */
    fun decodeFullResolution(
        context: Context,
        uri: Uri,
        format: ImageFormat,
        wideColor: Boolean,
        preferP3: Boolean = false,
        fullResolution: Boolean = true,
        localPath: String? = null,
        probeHint: StaticProbeResult? = null
    ): DecodeOutcome? {
        if (format != ImageFormat.JPEG && format != ImageFormat.PNG &&
            format != ImageFormat.WEBP && format != ImageFormat.HEIF
        ) {
            return null
        }
        val started = SystemClock.elapsedRealtime()
        val directFile = resolveReadableFile(uri, localPath)
        val probe = probeHint ?: probeStaticImage(context, uri, localPath)
        if (format == ImageFormat.HEIF && probe?.isHdrHeif == true) return null
        val budget = if (fullResolution) BitmapBudget.fullBytes() else BitmapBudget.normalBytes()
        val budgetPx = budget / 4L

        // SDR / 关闭 HDR 的无旋转 JPG 走 BitmapFactory 流式全解（零 GainMap 额外开销）
        if (format == ImageFormat.JPEG && probe != null && probe.hasDimensions) {
            val sample = chooseBudgetSampleSize(probe.displayWidth, probe.displayHeight, budgetPx)
            if (shouldPreferBitmapFactoryForJpeg(
                    sdkInt = Build.VERSION.SDK_INT,
                    wideColor = wideColor,
                    mayHaveGainmap = probe.mayHaveGainmap,
                    orientation = probe.orientation,
                    sampleSize = sample,
                    orientationKnown = probe.orientationKnown
                )
            ) {
                val bfResult = runCatching {
                    val opts = BitmapFactory.Options().apply {
                        inSampleSize = sample
                        inPreferredConfig = Bitmap.Config.ARGB_8888
                        inMutable = false
                        inTempStorage = decodeTempStorage.get()
                    }
                    val rawBmp = if (directFile != null) {
                        BitmapFactory.decodeFile(directFile.path, opts)
                    } else {
                        openReadPfd(context, uri, null)?.use { pfd ->
                            BitmapFactory.decodeFileDescriptor(pfd.fileDescriptor, null, opts)
                        }
                    } ?: return@runCatching null
                    val oriented = orientBitmap(rawBmp, probe.orientation)
                    val target = BitmapBudget.target(oriented.width, oriented.height, budgetPx)
                    val finalBmp = if (target != null && (target.first != oriented.width || target.second != oriented.height)) {
                        Bitmap.createScaledBitmap(oriented, target.first, target.second, true).also {
                            if (it !== oriented) oriented.recycle()
                        }
                    } else oriented
                    finalBmp.prepareToDraw()
                    DecodeOutcome(
                        bitmap = finalBmp,
                        used = DecodeStrategy.SOFTWARE,
                        sourceWidth = probe.displayWidth,
                        sourceHeight = probe.displayHeight,
                        elapsedMs = SystemClock.elapsedRealtime() - started,
                        fallbackReason = if (sample > 1) "流式全分辨率（1/$sample DCT）" else "流式全分辨率",
                        hasGainmap = Build.VERSION.SDK_INT >= 34 && !wideColor && probe.isLikelyHdr
                    )
                }.getOrNull()
                if (bfResult != null) return bfResult
            }
        }

        // ImageDecoder 零拷贝流式全解（完整保留 UltraHDR GainMap / EXIF 旋转 / 宽色域）
        return runCatching {
            val source = createImageDecoderSource(context, uri, directFile)
            var srcW = 0
            var srcH = 0
            var usedTarget = false
            val isHdrPng = probe?.isHdrPng == true
            val bitmap = ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
                srcW = info.size.width
                srcH = info.size.height
                decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                decoder.isMutableRequired = false
                if (isHdrPng && !wideColor) {
                    decoder.setTargetColorSpace(
                        android.graphics.ColorSpace.get(
                            if (preferP3) android.graphics.ColorSpace.Named.DISPLAY_P3
                            else android.graphics.ColorSpace.Named.SRGB
                        )
                    )
                }
                val target = BitmapBudget.target(srcW, srcH, budgetPx)
                if (target != null) {
                    decoder.setTargetSize(target.first, target.second)
                    usedTarget = true
                }
            }
            val gainmap = Build.VERSION.SDK_INT >= 34 && runCatching { bitmap.hasGainmap() }.getOrDefault(false)
            val finalBitmap = if (gainmap && !wideColor && Build.VERSION.SDK_INT >= 34) {
                stripGainmapSafe(bitmap)
            } else {
                bitmap
            }
            finalBitmap.prepareToDraw()
            DecodeOutcome(
                bitmap = finalBitmap,
                used = if (format == ImageFormat.HEIF) DecodeStrategy.NATIVE else DecodeStrategy.SOFTWARE,
                sourceWidth = srcW,
                sourceHeight = srcH,
                elapsedMs = SystemClock.elapsedRealtime() - started,
                fallbackReason = if (usedTarget) "流式 ImageDecoder（按预算缩放）" else "流式 ImageDecoder（原图）",
                hasGainmap = gainmap
            )
        }.getOrNull()
    }

    /**
     * 内存 ByteArray 极速 JPG 解码（供 ImageRouter 常规通道复用）：
     * 对无旋转 SDR JPG 与 HDR 关闭时的 UltraHDR JPG 直走 BitmapFactory + 复用 tempStorage，
     * 其余（HDR 开启的 UltraHDR / 旋转 JPG）走 ImageDecoder 并精准按预算采样。
     */
    internal fun decodeJpegBytesFast(
        bytes: ByteArray,
        budgetBytes: Long,
        wideColor: Boolean,
        trace: PerfTrace? = null
    ): JpegBytesResult? {
        val header = parseJpegHeader(bytes)
        val budgetPx = (budgetBytes / 4L).coerceAtLeast(1L)
        if (header != null && header.hasDimensions) {
            val sample = chooseBudgetSampleSize(header.displayWidth, header.displayHeight, budgetPx)
            if (shouldPreferBitmapFactoryForJpeg(
                    sdkInt = Build.VERSION.SDK_INT,
                    wideColor = wideColor,
                    mayHaveGainmap = header.mayHaveGainmap,
                    orientation = header.orientation,
                    sampleSize = sample,
                    orientationKnown = header.orientationKnown
                )
            ) {
                val bfDecoded = runCatching {
                    val opts = BitmapFactory.Options().apply {
                        inSampleSize = sample
                        inPreferredConfig = Bitmap.Config.ARGB_8888
                        inMutable = false
                        inTempStorage = decodeTempStorage.get()
                    }
                    val rawBmp = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts) ?: return@runCatching null
                    val oriented = orientBitmap(rawBmp, header.orientation)
                    val target = BitmapBudget.target(oriented.width, oriented.height, budgetPx)
                    val finalBmp = if (target != null && (target.first != oriented.width || target.second != oriented.height)) {
                        Bitmap.createScaledBitmap(oriented, target.first, target.second, true).also {
                            if (it !== oriented) oriented.recycle()
                        }
                    } else oriented
                    trace?.mark("JPG快速解码完成")
                    JpegBytesResult(
                        decoded = DecodedImage(
                            bitmap = finalBmp,
                            srcWidth = header.displayWidth,
                            srcHeight = header.displayHeight,
                            scaled = sample > 1 || target != null,
                            detail = if (sample > 1) "libjpeg-turbo（1/$sample DCT）" else "libjpeg-turbo 快速解码"
                        ),
                        hasGainmap = Build.VERSION.SDK_INT >= 34 && !wideColor && header.isLikelyHdr
                    )
                }.getOrNull()
                if (bfDecoded != null) return bfDecoded
            }
        }
        return null
    }

    /**
     * 冷启动 / 缩略图缓存未命中时的毫秒级快速低清预览（不阻塞主解码，专用于大图"由模糊变清晰"首帧）：
     * 1. 若 JPEG 含内嵌 EXIF 缩略图，仅读数 KB 直接解码（~1–3ms）；
     * 2. 否则尝试系统 MediaStore `loadThumbnail(512)`。
     */
    fun decodeQuickPreview(
        context: Context,
        uri: Uri,
        localPath: String? = null,
        probeHint: StaticProbeResult? = null
    ): Bitmap? {
        val directFile = resolveReadableFile(uri, localPath)
        val probe = probeHint ?: if (uri.scheme == "file" || directFile != null) {
            probeStaticImage(context, uri, localPath)
        } else null

        if (probe != null && probe.format == ImageFormat.JPEG &&
            probe.exifThumbOffset > 0 && probe.exifThumbLength in 256..(192 * 1024)
        ) {
            val exifBmp = runCatching {
                val endNeeded = probe.exifThumbOffset + probe.exifThumbLength
                val head = peekHeader(context, uri, endNeeded.coerceAtMost(256 * 1024), directFile)
                    ?: return@runCatching null
                if (head.size < endNeeded) return@runCatching null
                val opts = BitmapFactory.Options().apply {
                    inPreferredConfig = Bitmap.Config.RGB_565
                    inMutable = false
                    inTempStorage = decodeTempStorage.get()
                }
                val raw = BitmapFactory.decodeByteArray(head, probe.exifThumbOffset, probe.exifThumbLength, opts)
                    ?: return@runCatching null
                orientBitmap(raw, probe.orientation).also { it.prepareToDraw() }
            }.getOrNull()
            if (exifBmp != null) return exifBmp
        }

        if (uri.scheme == "content") {
            val sysThumb = runCatching {
                context.contentResolver.loadThumbnail(uri, Size(512, 512), null)
            }.getOrNull()
            if (sysThumb != null && !sysThumb.isRecycled) {
                sysThumb.prepareToDraw()
                return sysThumb
            }
        }
        return null
    }

    private fun decodeJpegFastViaBitmapFactory(
        context: Context,
        uri: Uri,
        directFile: File?,
        probe: StaticProbeResult,
        wideColor: Boolean,
        targetMax: Int,
        screenShortPx: Int,
        screenLongPx: Int,
        started: Long
    ): FastResult? = runCatching {
        var rawW = probe.rawWidth
        var rawH = probe.rawHeight
        val orientation = probe.orientation
        val swaps = orientation in 5..8

        val decoded: Bitmap = if (directFile != null) {
            if (rawW <= 0 || rawH <= 0) {
                val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeFile(directFile.path, bounds)
                rawW = bounds.outWidth
                rawH = bounds.outHeight
                if (rawW <= 0 || rawH <= 0) return null
            }
            val dispW = if (swaps) rawH else rawW
            val dispH = if (swaps) rawW else rawH
            val sample = chooseJpegSampleSize(dispW, dispH, targetMax, screenShortPx, screenLongPx)
            val opts = BitmapFactory.Options().apply {
                inSampleSize = sample
                inPreferredConfig = Bitmap.Config.ARGB_8888
                inMutable = false
                inTempStorage = decodeTempStorage.get()
            }
            BitmapFactory.decodeFile(directFile.path, opts) ?: return null
        } else {
            val pfd = openReadPfd(context, uri, null) ?: return null
            pfd.use { descriptor ->
                if (rawW <= 0 || rawH <= 0) {
                    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                    BitmapFactory.decodeFileDescriptor(descriptor.fileDescriptor, null, bounds)
                    rawW = bounds.outWidth
                    rawH = bounds.outHeight
                    if (rawW <= 0 || rawH <= 0) return null
                    // 将文件指针复零以便复用到同一 FD（直接 lseek 零额外流对象）
                    runCatching {
                        android.system.Os.lseek(descriptor.fileDescriptor, 0L, android.system.OsConstants.SEEK_SET)
                    }
                }
                val dispW = if (swaps) rawH else rawW
                val dispH = if (swaps) rawW else rawH
                val sample = chooseJpegSampleSize(dispW, dispH, targetMax, screenShortPx, screenLongPx)
                val opts = BitmapFactory.Options().apply {
                    inSampleSize = sample
                    inPreferredConfig = Bitmap.Config.ARGB_8888
                    inMutable = false
                    inTempStorage = decodeTempStorage.get()
                }
                BitmapFactory.decodeFileDescriptor(descriptor.fileDescriptor, null, opts) ?: return null
            }
        }

        val dispW = if (swaps) rawH else rawW
        val dispH = if (swaps) rawW else rawH
        val oriented = orientBitmap(decoded, orientation)
        oriented.prepareToDraw()
        val elapsed = SystemClock.elapsedRealtime() - started
        val willTile = TiledRegionDecoder.isFormatEligible(ImageFormat.JPEG) &&
            TiledRegionDecoder.needsTiling(dispW, dispH)
        val downscaled = oriented.width < dispW || oriented.height < dispH
        val sampleLabel = if (downscaled && oriented.width > 0) {
            val ratio = (dispW.toFloat() / oriented.width.toFloat()).roundToInt().coerceAtLeast(2)
            "1/$ratio DCT"
        } else null
        val outcome = DecodeOutcome(
            bitmap = oriented,
            used = DecodeStrategy.SOFTWARE,
            sourceWidth = dispW,
            sourceHeight = dispH,
            elapsedMs = elapsed,
            fallbackReason = when {
                willTile -> "按需切块（512px 瓦片）"
                sampleLabel != null -> "libjpeg-turbo（$sampleLabel）"
                else -> "libjpeg-turbo 快速解码"
            },
            hasGainmap = Build.VERSION.SDK_INT >= 34 && !wideColor && probe.isLikelyHdr
        )
        FastResult(
            outcome = outcome,
            format = ImageFormat.JPEG,
            screenDownscaled = downscaled,
            orientation = orientation
        )
    }.onFailure {
        if (AppLog.verbose) AppLog.d("[Viewer] FastImageDecoder(JPEG BitmapFactory) 回退 ImageDecoder：${it.message}")
    }.getOrNull()

    private fun decodeBaseViaBitmapFactory(
        context: Context,
        uri: Uri,
        format: ImageFormat,
        targetMax: Int,
        wideColor: Boolean,
        started: Long,
        directFile: File? = null,
        probe: StaticProbeResult? = null
    ): FastResult? = runCatching {
        val orientation = probe?.orientation?.takeIf { probe.orientationKnown }
            ?: readExifOrientation(context, uri, directFile)
        val pfd = openReadPfd(context, uri, directFile) ?: return null

        pfd.use { descriptor ->
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFileDescriptor(descriptor.fileDescriptor, null, bounds)
            val rawW = bounds.outWidth
            val rawH = bounds.outHeight
            if (rawW <= 0 || rawH <= 0) return null
            // 将 FD 游标复零，避免第二次 decodeFileDescriptor 从文件尾读取直接返回 null
            runCatching {
                android.system.Os.lseek(descriptor.fileDescriptor, 0L, android.system.OsConstants.SEEK_SET)
            }

            var sample = 1
            val longest = max(rawW, rawH)
            while (longest / (sample * 2) >= targetMax) {
                sample *= 2
            }
            val opts = BitmapFactory.Options().apply {
                inSampleSize = sample
                inPreferredConfig = Bitmap.Config.ARGB_8888
                inMutable = false
                inTempStorage = decodeTempStorage.get()
            }
            val decoded = BitmapFactory.decodeFileDescriptor(descriptor.fileDescriptor, null, opts) ?: return null
            val oriented = orientBitmap(decoded, orientation)
            oriented.prepareToDraw()

            val swaps = orientation in 5..8
            val dispW = if (swaps) rawH else rawW
            val dispH = if (swaps) rawW else rawH
            val elapsed = SystemClock.elapsedRealtime() - started
            val willTile = TiledRegionDecoder.isFormatEligible(format) && TiledRegionDecoder.needsTiling(dispW, dispH)
            val outcome = DecodeOutcome(
                bitmap = oriented,
                used = DecodeStrategy.SOFTWARE,
                sourceWidth = dispW,
                sourceHeight = dispH,
                elapsedMs = elapsed,
                fallbackReason = if (willTile) {
                    "按需切块（512px 瓦片）"
                } else {
                    "BitmapFactory 采样解码"
                },
                hasGainmap = Build.VERSION.SDK_INT >= 34 && !wideColor && (probe?.isLikelyHdr == true)
            )
            FastResult(
                outcome = outcome,
                format = format,
                screenDownscaled = sample > 1 || oriented.width != dispW || oriented.height != dispH,
                orientation = orientation
            )
        }
    }.onFailure {
        if (AppLog.verbose) AppLog.d("[Viewer] FastImageDecoder(BitmapFactory) 回退常规路径：${it.message}")
    }.getOrNull()

    private fun createImageDecoderSource(
        context: Context,
        uri: Uri,
        directFile: File?
    ): ImageDecoder.Source = when {
        directFile != null -> ImageDecoder.createSource(directFile)
        uri.scheme == "file" && !uri.path.isNullOrBlank() -> ImageDecoder.createSource(File(uri.path!!))
        else -> ImageDecoder.createSource(context.contentResolver, uri)
    }

    private fun openReadPfd(context: Context, uri: Uri, directFile: File?): ParcelFileDescriptor? = when {
        directFile != null -> ParcelFileDescriptor.open(directFile, ParcelFileDescriptor.MODE_READ_ONLY)
        uri.scheme == "file" && !uri.path.isNullOrBlank() ->
            ParcelFileDescriptor.open(File(uri.path!!), ParcelFileDescriptor.MODE_READ_ONLY)
        else -> context.contentResolver.openFileDescriptor(uri, "r")
    }

    private fun readExifOrientation(context: Context, uri: Uri, directFile: File? = null): Int = runCatching {
        val stream = when {
            directFile != null -> FileInputStream(directFile)
            uri.scheme == "file" && !uri.path.isNullOrBlank() -> File(uri.path!!).inputStream()
            else -> context.contentResolver.openInputStream(uri)
        } ?: return ExifInterface.ORIENTATION_NORMAL
        stream.use {
            ExifInterface(it).getAttributeInt(
                ExifInterface.TAG_ORIENTATION,
                ExifInterface.ORIENTATION_NORMAL
            )
        }
    }.getOrDefault(ExifInterface.ORIENTATION_NORMAL)

    private fun orientBitmap(raw: Bitmap, orientation: Int): Bitmap {
        val matrix = when (orientation) {
            ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> Matrix().apply { postScale(-1f, 1f) }
            ExifInterface.ORIENTATION_ROTATE_180 -> Matrix().apply { postRotate(180f) }
            ExifInterface.ORIENTATION_FLIP_VERTICAL -> Matrix().apply { postScale(1f, -1f) }
            ExifInterface.ORIENTATION_TRANSPOSE -> Matrix().apply {
                postRotate(90f)
                postScale(-1f, 1f)
            }
            ExifInterface.ORIENTATION_ROTATE_90 -> Matrix().apply { postRotate(90f) }
            ExifInterface.ORIENTATION_TRANSVERSE -> Matrix().apply {
                postRotate(270f)
                postScale(-1f, 1f)
            }
            ExifInterface.ORIENTATION_ROTATE_270 -> Matrix().apply { postRotate(270f) }
            else -> return raw
        }
        val out = Bitmap.createBitmap(raw, 0, 0, raw.width, raw.height, matrix, false)
        if (out !== raw) raw.recycle()
        return out
    }

    /**
     * 决策：给定 JPEG 特征与当前 HDR 状态，是否优先走 `BitmapFactory`（libjpeg-turbo 原生 DCT 直出）。
     *
     * 保证零画质/HDR 退化：
     * - API 34+ 且 HDR 开启且 JPEG 可能带 UltraHDR/MPF 增益图 → 必须走 `ImageDecoder` 完整保留 GainMap；
     * - 无旋转 SDR JPG → 走 `BitmapFactory`（最快、零拷贝、复用 64KB inTempStorage）；
     * - HDR 关闭时的 UltraHDR JPG（采样后位图小）→ 走 `BitmapFactory` 直接跳过次级 GainMap 解码与剥离拷贝；
     * - 旋转的普通 JPG → 走 `ImageDecoder.setTargetSampleSize` 由原生 C++ 边解边旋，零额外 Java 位图拷贝。
     */
    internal fun shouldPreferBitmapFactoryForJpeg(
        sdkInt: Int,
        wideColor: Boolean,
        mayHaveGainmap: Boolean,
        orientation: Int,
        sampleSize: Int,
        orientationKnown: Boolean = true
    ): Boolean {
        if (!orientationKnown) return false
        if (sdkInt >= 34 && wideColor && mayHaveGainmap) return false
        if (orientation == ExifInterface.ORIENTATION_NORMAL || orientation == ExifInterface.ORIENTATION_UNDEFINED) {
            return true
        }
        if (sdkInt >= 34 && !wideColor && mayHaveGainmap && sampleSize >= 2) {
            return true
        }
        return false
    }

    /**
     * 计算视觉无损（1× 竖屏/横屏均 >= 1.15× 屏幕物理像素密度）的 JPEG 2 的幂次 DCT 采样级（1 / 2 / 4 / 8 / 16）。
     * 直接匹配 libjpeg-turbo 频域 IDCT 缩放，避免任意尺寸触发 Skia 额外整图重采样与双倍临时缓冲。
     */
    internal fun chooseJpegSampleSize(
        srcW: Int,
        srcH: Int,
        targetMaxSidePx: Int,
        screenShortPx: Int = 0,
        screenLongPx: Int = 0
    ): Int {
        if (srcW <= 0 || srcH <= 0) return 1
        val longest = max(srcW, srcH)
        val cap = targetMaxSidePx.coerceIn(1600, 3200)
        if (longest <= cap) return 1

        val minDecodedLong = if (screenShortPx > 0 && screenLongPx > 0) {
            val sP = min(screenShortPx.toFloat() / srcW.toFloat(), screenLongPx.toFloat() / srcH.toFloat())
            val sL = min(screenLongPx.toFloat() / srcW.toFloat(), screenShortPx.toFloat() / srcH.toFloat())
            val neededScale = (max(sP, sL) * 1.15f).coerceAtMost(1f)
            (longest * neededScale).roundToInt().coerceAtLeast(1440)
        } else {
            (cap * 0.625f).roundToInt().coerceAtLeast(1600)
        }

        var sample = 1
        while (sample < 16 && longest / (sample * 2) >= minDecodedLong) {
            sample *= 2
        }
        val hardCap = (cap * 1.25f).roundToInt().coerceAtLeast(cap)
        while (sample < 16 && longest / sample > hardCap) {
            sample *= 2
        }
        return sample
    }

    /** 按像素预算选择最小可满足预算的 2 的幂次采样级（用于全分辨率升级时防 OOM） */
    internal fun chooseBudgetSampleSize(srcW: Int, srcH: Int, budgetPx: Long): Int {
        if (srcW <= 0 || srcH <= 0 || budgetPx <= 0L) return 1
        var sample = 1
        while (sample < 16) {
            val w = (srcW + sample - 1) / sample
            val h = (srcH + sample - 1) / sample
            if (w.toLong() * h.toLong() <= budgetPx) break
            sample *= 2
        }
        return sample
    }

    /**
     * 纯 Kotlin 单遍 JPEG 标记解析（零堆拷贝）：
     * 顺序遍历 SOI 之后、SOS (`FF DA`) 之前的所有段，提取：
     * - 主图 SOF0..SOF15 原始宽高；
     * - APP1 `Exif\0\0` IFD0 方向（Tag `0x0112`，覆盖大/小端全部 1..8）及 IFD1 内嵌缩略图位置；
     * - APP1 XMP `hdrgm:` / `GainMap` / `urn:iso:std:iso:ts:21496`；
     * - APP2 `MPF\0` / `urn:iso:std:iso:ts:21496`（ISO 21496-1 / Apple HDRGainMap / UltraHDR）。
     * 若 64KB 缓冲未扫到 `SOS`，保守置 `mayHaveGainmap = true` 确保绝不漏判任何 UltraHDR 照片。
     */
    internal fun parseJpegHeader(bytes: ByteArray): JpegHeaderInfo? {
        if (bytes.size < 4 || (bytes[0].toInt() and 0xFF) != 0xFF || (bytes[1].toInt() and 0xFF) != 0xD8) {
            return null
        }
        var rawW = 0
        var rawH = 0
        var orientation = ExifInterface.ORIENTATION_NORMAL
        var sawExif = false
        var isLikelyHdr = false
        var hasMpf = false
        var reachedSos = false
        var exifThumbOff = -1
        var exifThumbLen = 0

        var pos = 2
        val limit = bytes.size
        while (pos + 1 < limit) {
            // 同步到 0xFF 标记前导字节
            if ((bytes[pos].toInt() and 0xFF) != 0xFF) {
                pos++
                continue
            }
            while (pos < limit && (bytes[pos].toInt() and 0xFF) == 0xFF) pos++
            if (pos >= limit) break
            val marker = bytes[pos].toInt() and 0xFF
            pos++

            if (marker == 0xDA) { // SOS：进入熵编码扫描区，所有元数据段均已完成
                reachedSos = true
                break
            }
            if (marker == 0xD9) { // EOI
                reachedSos = true
                break
            }
            // 无长度独立标记（RST0..7, SOI, TEM, 填充 0x00）
            if (marker == 0x00 || marker == 0x01 || marker in 0xD0..0xD8) {
                continue
            }

            if (pos + 2 > limit) break
            val segLen = ((bytes[pos].toInt() and 0xFF) shl 8) or (bytes[pos + 1].toInt() and 0xFF)
            if (segLen < 2) break
            val payloadStart = pos + 2
            val nextPos = pos + segLen
            val availEnd = min(nextPos, limit)
            val availLen = (availEnd - payloadStart).coerceAtLeast(0)

            when {
                // SOF0/1/2/3/5/6/7/9/10/11/13/14/15（排除 DHT=C4、JPG=C8、DAC=CC）
                marker in 0xC0..0xCF && marker != 0xC4 && marker != 0xC8 && marker != 0xCC -> {
                    if (rawW == 0 && availLen >= 5) {
                        rawH = ((bytes[payloadStart + 1].toInt() and 0xFF) shl 8) or
                            (bytes[payloadStart + 2].toInt() and 0xFF)
                        rawW = ((bytes[payloadStart + 3].toInt() and 0xFF) shl 8) or
                            (bytes[payloadStart + 4].toInt() and 0xFF)
                    }
                }
                marker == 0xE1 -> { // APP1：EXIF 或 XMP
                    if (availLen >= 14 && startsWithAt(bytes, payloadStart, EXIF_HEADER)) {
                        val tiffBase = payloadStart + 6
                        val exifParsed = parseExifTiffBlock(bytes, tiffBase, availEnd)
                        if (exifParsed.ifd0Complete) {
                            sawExif = true
                            if (exifParsed.orientation in 1..8) {
                                orientation = exifParsed.orientation
                            }
                        }
                        if (exifThumbOff < 0 && exifParsed.thumbRelOffset > 0 && exifParsed.thumbLength > 0) {
                            val absOff = tiffBase + exifParsed.thumbRelOffset
                            if (absOff > payloadStart && exifParsed.thumbLength <= 192 * 1024) {
                                exifThumbOff = absOff
                                exifThumbLen = exifParsed.thumbLength
                            }
                        }
                    } else if (availLen >= 8) {
                        if (containsBytesRange(bytes, payloadStart, availEnd, HDRGM_BYTES) ||
                            containsBytesRange(bytes, payloadStart, availEnd, GAINMAP_BYTES) ||
                            containsBytesRange(bytes, payloadStart, availEnd, ISO_21496_BYTES)
                        ) {
                            isLikelyHdr = true
                        }
                    }
                }
                marker == 0xE2 -> { // APP2：MPF 或 ISO 21496-1 GainMap 元数据
                    if (availLen >= 4 && startsWithAt(bytes, payloadStart, MPF_HEADER)) {
                        hasMpf = true
                    } else if (availLen >= ISO_21496_BYTES.size &&
                        containsBytesRange(bytes, payloadStart, min(availEnd, payloadStart + 96), ISO_21496_BYTES)
                    ) {
                        isLikelyHdr = true
                    }
                }
            }
            if (nextPos > limit) break
            pos = nextPos
        }

        val mayHaveGainmap = isLikelyHdr || hasMpf || !reachedSos
        val orientationKnown = sawExif || reachedSos
        return JpegHeaderInfo(
            rawWidth = rawW,
            rawHeight = rawH,
            orientation = orientation,
            orientationKnown = orientationKnown,
            isLikelyHdr = isLikelyHdr,
            mayHaveGainmap = mayHaveGainmap,
            reachedSos = reachedSos,
            exifThumbOffset = exifThumbOff,
            exifThumbLength = exifThumbLen
        )
    }

    private data class ExifTiffResult(
        val orientation: Int = ExifInterface.ORIENTATION_NORMAL,
        val thumbRelOffset: Int = -1,
        val thumbLength: Int = 0,
        val ifd0Complete: Boolean = false
    )

    private fun parseExifTiffBlock(bytes: ByteArray, tiffBase: Int, blockEnd: Int): ExifTiffResult {
        if (tiffBase + 8 > blockEnd) return ExifTiffResult()
        val b0 = bytes[tiffBase].toInt() and 0xFF
        val b1 = bytes[tiffBase + 1].toInt() and 0xFF
        val little = when {
            b0 == 0x49 && b1 == 0x49 -> true
            b0 == 0x4D && b1 == 0x4D -> false
            else -> return ExifTiffResult()
        }
        fun u16(p: Int): Int {
            if (p < tiffBase || p + 2 > blockEnd) return 0
            return if (little) (bytes[p].toInt() and 0xFF) or ((bytes[p + 1].toInt() and 0xFF) shl 8)
            else ((bytes[p].toInt() and 0xFF) shl 8) or (bytes[p + 1].toInt() and 0xFF)
        }
        fun u32(p: Int): Long {
            if (p < tiffBase || p + 4 > blockEnd) return 0L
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
        if (u16(tiffBase + 2) != 42) return ExifTiffResult()
        val ifd0Rel = u32(tiffBase + 4)
        if (ifd0Rel < 8L || tiffBase + ifd0Rel + 2L > blockEnd.toLong()) return ExifTiffResult()
        val ifd0Pos = tiffBase + ifd0Rel.toInt()
        val count0 = u16(ifd0Pos).coerceAtMost(256)
        var orientation = ExifInterface.ORIENTATION_NORMAL
        var ifd0Truncated = false
        for (i in 0 until count0) {
            val e = ifd0Pos + 2 + i * 12
            if (e + 12 > blockEnd) {
                ifd0Truncated = true
                break
            }
            val tag = u16(e)
            if (tag == 0x0112) { // Orientation
                val type = u16(e + 2)
                val cnt = u32(e + 4)
                val v = if (type == 3 && cnt == 1L) u16(e + 8) else u32(e + 8).toInt()
                if (v in 1..8) orientation = v
                break
            }
        }
        // 顺手读取 IFD1（内嵌 EXIF 缩略图偏移与长度）
        var thumbRel = -1
        var thumbLen = 0
        val nextIfdPtr = ifd0Pos + 2 + count0 * 12
        if (nextIfdPtr + 4 <= blockEnd) {
            val ifd1Rel = u32(nextIfdPtr)
            if (ifd1Rel >= 8L && tiffBase + ifd1Rel + 2L <= blockEnd.toLong()) {
                val ifd1Pos = tiffBase + ifd1Rel.toInt()
                val count1 = u16(ifd1Pos).coerceAtMost(64)
                for (i in 0 until count1) {
                    val e = ifd1Pos + 2 + i * 12
                    if (e + 12 > blockEnd) break
                    val tag = u16(e)
                    val type = u16(e + 2)
                    val cnt = u32(e + 4)
                    val v = if (type == 3 && cnt == 1L) u16(e + 8) else u32(e + 8).toInt()
                    when (tag) {
                        0x0201 -> if (v > 0) thumbRel = v // JPEGInterchangeFormat
                        0x0202 -> if (v > 0) thumbLen = v // JPEGInterchangeFormatLength
                    }
                }
            }
        }
        return ExifTiffResult(orientation, thumbRel, thumbLen, ifd0Complete = !ifd0Truncated)
    }

    /** 纯 Kotlin PNG IHDR 宽高解析（固定偏移 16..23） */
    internal fun parsePngDimensions(bytes: ByteArray): Pair<Int, Int>? {
        if (bytes.size < 24) return null
        if ((bytes[0].toInt() and 0xFF) != 0x89 ||
            bytes[1] != 0x50.toByte() || bytes[2] != 0x4E.toByte() || bytes[3] != 0x47.toByte() ||
            bytes[12] != 'I'.code.toByte() || bytes[13] != 'H'.code.toByte() ||
            bytes[14] != 'D'.code.toByte() || bytes[15] != 'R'.code.toByte()
        ) {
            return null
        }
        val w = readU32(bytes, 16).toInt()
        val h = readU32(bytes, 20).toInt()
        return if (w > 0 && h > 0) (w to h) else null
    }

    /** 纯 Kotlin WebP 宽高解析（支持 VP8X / VP8L / VP8） */
    internal fun parseWebpDimensions(bytes: ByteArray): Pair<Int, Int>? {
        if (bytes.size < 30) return null
        if (ascii4(bytes, 0) != "RIFF" || ascii4(bytes, 8) != "WEBP") return null
        val chunk = ascii4(bytes, 12)
        return when (chunk) {
            "VP8X" -> {
                val w = 1 + ((bytes[24].toInt() and 0xFF) or
                    ((bytes[25].toInt() and 0xFF) shl 8) or
                    ((bytes[26].toInt() and 0xFF) shl 16))
                val h = 1 + ((bytes[27].toInt() and 0xFF) or
                    ((bytes[28].toInt() and 0xFF) shl 8) or
                    ((bytes[29].toInt() and 0xFF) shl 16))
                if (w > 0 && h > 0) (w to h) else null
            }
            "VP8L" -> {
                if ((bytes[20].toInt() and 0xFF) != 0x2F) return null
                val b0 = bytes[21].toInt() and 0xFF
                val b1 = bytes[22].toInt() and 0xFF
                val b2 = bytes[23].toInt() and 0xFF
                val b3 = bytes[24].toInt() and 0xFF
                val w = 1 + (b0 or ((b1 and 0x3F) shl 8))
                val h = 1 + ((b1 ushr 6) or (b2 shl 2) or ((b3 and 0x0F) shl 10))
                if (w > 0 && h > 0) (w to h) else null
            }
            "VP8 " -> {
                if ((bytes[23].toInt() and 0xFF) != 0x9D ||
                    (bytes[24].toInt() and 0xFF) != 0x01 ||
                    (bytes[25].toInt() and 0xFF) != 0x2A
                ) return null
                val w = ((bytes[26].toInt() and 0xFF) or ((bytes[27].toInt() and 0xFF) shl 8)) and 0x3FFF
                val h = ((bytes[28].toInt() and 0xFF) or ((bytes[29].toInt() and 0xFF) shl 8)) and 0x3FFF
                if (w > 0 && h > 0) (w to h) else null
            }
            else -> null
        }
    }

    internal fun isFastEligible(format: ImageFormat, header: ByteArray): Boolean = when (format) {
        ImageFormat.JPEG, ImageFormat.PNG -> true
        ImageFormat.WEBP -> !containsAscii(header, "ANIM") && !containsAscii(header, "ANMF")
        ImageFormat.HEIF -> !containsAscii(header, "msf1") &&
            !HeifSequenceExtractor.hasSequenceTrack(header) &&
            !hasLeadingTruncatedMdatBeforeMeta(header)
        else -> false
    }

    private fun hasLeadingTruncatedMdatBeforeMeta(header: ByteArray): Boolean {
        var sawMeta = false
        var p = 0L
        val limit = header.size.toLong()
        while (p + 8L <= limit) {
            val pi = p.toInt()
            val sz = readU32(header, pi)
            val type = ascii4(header, pi + 4)
            val boxSize = when {
                sz == 0L -> return false
                sz == 1L -> {
                    if (p + 16L > limit) return !sawMeta
                    readU64(header, pi + 8)
                }
                sz < 8L -> return false
                else -> sz
            }
            if (type == "meta") sawMeta = true
            if (type == "moov") return true
            if (type == "mdat" && boxSize > limit - p && !sawMeta) return true
            if (boxSize <= 0L || boxSize > limit - p) return false
            p += boxSize
        }
        return false
    }

    private fun heifNeedsBoxScan(header: ByteArray): Boolean {
        var p = 0L
        val limit = header.size.toLong()
        while (p + 8L <= limit) {
            val pi = p.toInt()
            val sz = readU32(header, pi)
            val boxSize = when {
                sz == 0L -> return false
                sz == 1L -> {
                    if (p + 16L > limit) return true
                    readU64(header, pi + 8)
                }
                sz < 8L -> return false
                else -> sz
            }
            if (boxSize <= 0L || boxSize > limit - p) return true
            p += boxSize
        }
        return p < limit
    }

    private fun heifStreamHasMoov(context: Context, uri: Uri, directFile: File? = null): Boolean = runCatching {
        val pfd = openReadPfd(context, uri, directFile)
        if (pfd != null) {
            pfd.use { descriptor ->
                FileInputStream(descriptor.fileDescriptor).use { fis ->
                    val ch = fis.channel
                    val fileSize = runCatching { ch.size() }.getOrDefault(-1L)
                    if (fileSize > 0L) {
                        val buf = ByteBuffer.allocate(16)
                        val hdr = buf.array()
                        var pos = 0L
                        for (box in 0 until 32) {
                            if (pos + 8L > fileSize) break
                            buf.clear()
                            ch.position(pos)
                            var read = 0
                            while (buf.hasRemaining()) {
                                val n = ch.read(buf)
                                if (n <= 0) break
                                read += n
                            }
                            if (read < 8) break
                            val sz = readU32(hdr, 0)
                            val type = ascii4(hdr, 4)
                            if (type == "moov") return@runCatching true
                            val boxSize = when {
                                sz == 0L -> return@runCatching false
                                sz == 1L -> {
                                    if (read < 16) return@runCatching false
                                    readU64(hdr, 8)
                                }
                                sz < 8L -> return@runCatching false
                                else -> sz
                            }
                            if (boxSize <= 0L || boxSize > fileSize - pos) break
                            pos += boxSize
                        }
                        return@runCatching false
                    }
                }
            }
        }
        val stream = when {
            directFile != null -> FileInputStream(directFile)
            uri.scheme == "file" && !uri.path.isNullOrBlank() -> File(uri.path!!).inputStream()
            else -> context.contentResolver.openInputStream(uri)
        } ?: return@runCatching false
        stream.use { input ->
            val hdr = ByteArray(16)
            for (box in 0 until 32) {
                if (readExact(input, hdr, 8) < 8) break
                val sz = readU32(hdr, 0)
                val type = ascii4(hdr, 4)
                if (type == "moov") return@runCatching true
                var hdrConsumed = 8L
                val boxSize = when {
                    sz == 0L -> return@runCatching false
                    sz == 1L -> {
                        if (readExact(input, hdr, 8, offset = 8) < 8) return@runCatching false
                        hdrConsumed = 16L
                        readU64(hdr, 8)
                    }
                    sz < 8L -> return@runCatching false
                    else -> sz
                }
                if (boxSize < hdrConsumed) break
                if (!skipExact(input, boxSize - hdrConsumed)) break
            }
            false
        }
    }.getOrDefault(false)

    private fun readExact(input: InputStream, dst: ByteArray, len: Int, offset: Int = 0): Int {
        var total = 0
        while (total < len) {
            val n = input.read(dst, offset + total, len - total)
            if (n <= 0) break
            total += n
        }
        return total
    }

    private fun skipExact(input: InputStream, bytesToSkip: Long): Boolean {
        var rem = bytesToSkip
        while (rem > 0L) {
            val skipped = input.skip(rem)
            if (skipped > 0L) {
                rem -= skipped
            } else {
                if (input.read() < 0) return false
                rem--
            }
        }
        return true
    }

    private fun ascii4(b: ByteArray, off: Int): String =
        if (off < 0 || off + 4 > b.size) "" else String(b, off, 4, Charsets.US_ASCII)

    private fun readU32(b: ByteArray, off: Int): Long =
        if (off < 0 || off + 4 > b.size) 0L else {
            ((b[off].toLong() and 0xFF) shl 24) or
                ((b[off + 1].toLong() and 0xFF) shl 16) or
                ((b[off + 2].toLong() and 0xFF) shl 8) or
                (b[off + 3].toLong() and 0xFF)
        }

    private fun readU64(b: ByteArray, off: Int): Long =
        if (off < 0 || off + 8 > b.size) 0L else (readU32(b, off) shl 32) or readU32(b, off + 4)

    private fun peekHeader(
        context: Context,
        uri: Uri,
        maxBytes: Int,
        directFile: File? = null
    ): ByteArray? = runCatching {
        val stream = when {
            directFile != null -> FileInputStream(directFile)
            uri.scheme == "file" && !uri.path.isNullOrBlank() -> File(uri.path!!).inputStream()
            else -> context.contentResolver.openInputStream(uri)
        }
        stream?.use { input ->
            val buf = ByteArray(maxBytes)
            var off = 0
            while (off < maxBytes) {
                val n = input.read(buf, off, maxBytes - off)
                if (n <= 0) break
                off += n
            }
            if (off == maxBytes) buf else if (off > 0) buf.copyOf(off) else null
        }
    }.getOrNull()

    /**
     * Android 14+ 安全剥离 UltraHDR 增益图（保留相机原生 SDR 基图像素与色彩空间）：
     * 非 HDR LCD 或用户关闭 HDR 时调用，避免 SurfaceFlinger 按增益图拉低 SDR 亮度。
     */
    internal fun stripGainmapSafe(bitmap: Bitmap): Bitmap {
        if (Build.VERSION.SDK_INT < 34) return bitmap
        if (!runCatching { bitmap.hasGainmap() }.getOrDefault(false)) return bitmap
        val cleared = runCatching {
            bitmap.gainmap = null
            !bitmap.hasGainmap()
        }.getOrDefault(false)
        if (cleared) return bitmap
        return runCatching {
            val copy = bitmap.copy(bitmap.config ?: Bitmap.Config.ARGB_8888, false)
            if (copy != null) {
                copy.gainmap = null
                if (copy !== bitmap) bitmap.recycle()
                copy
            } else {
                bitmap
            }
        }.getOrDefault(bitmap)
    }

    private fun startsWithAt(hay: ByteArray, offset: Int, prefix: ByteArray): Boolean {
        if (offset < 0 || offset + prefix.size > hay.size) return false
        for (i in prefix.indices) {
            if (hay[offset + i] != prefix[i]) return false
        }
        return true
    }

    private fun containsBytesRange(hay: ByteArray, start: Int, end: Int, needle: ByteArray): Boolean {
        if (needle.isEmpty() || end - start < needle.size) return false
        val last = end - needle.size
        val first = needle[0]
        var i = start
        while (i <= last) {
            if (hay[i] == first) {
                var j = 1
                while (j < needle.size && hay[i + j] == needle[j]) j++
                if (j == needle.size) return true
            }
            i++
        }
        return false
    }

    private fun containsAscii(hay: ByteArray, needle: String): Boolean {
        val n = needle.toByteArray(Charsets.US_ASCII)
        return containsBytesRange(hay, 0, hay.size, n)
    }
}
