package com.agallary.decode

import android.graphics.Bitmap
import android.graphics.ColorSpace
import android.graphics.Matrix
import android.os.Build
import com.agallary.util.AppLog

/**
 * 原生 HDR 软解直通通道（`libhdrjni.so`）：
 *
 * 为什么必须绕过 avif-coder 3.0.0 与 jxl-coder 2.4.0.5 的默认 HDR 路径：
 * - `avif-coder:3.0.0` 遇到 PQ(16)/HLG(18) 会强制执行内置 tonemapper 压缩至 SDR [0, 1] 并丢弃 BT2020_PQ/HLG 色彩空间；
 * - `jxl-coder:2.4.0.5` 强制走 `applyColorMatrix16Bit(..., dstTransfer=SRGB, toneMapper=REC2408)` 并产出默认 scRGB-nl [0, 1] SDR；
 * - 本模块直接通过 `dlopen` 调用 APK 内已自带的官方 `libdav1d.so`（AV1 10/12-bit 4:2:0/4:2:2/4:4:4）与
 *   `libjxl.so`（JXL 16-bit/float PQ/HLG/Linear），零 tonemap 直出真 HDR `Bitmap.Config.RGBA_F16`：
 *   · Android 14+ (API 34+)：直接输出 `BT2020_PQ` / `BT2020_HLG`（与已验证真机生效的 HEIC HDR 路径一致）；
 *   · Android 10–13 (API 29–33)：换算为 `LINEAR_EXTENDED_SRGB`（线性亮度 / 203 nits，高光 > 1.0）。
 */
object HdrNativeDecoder {

    const val MODE_BT2020_PQ = 1
    const val MODE_BT2020_HLG = 2
    const val MODE_LINEAR_EXTENDED_SRGB = 3

    data class Result(
        val bitmap: Bitmap,
        val srcWidth: Int,
        val srcHeight: Int,
        val scaled: Boolean,
        val targetMode: Int,
        val srcBits: Int,
        val primaries: Int,
        val transfer: Int
    )

    private val hdrLibLoaded: Boolean by lazy {
        runCatching {
            System.loadLibrary("hdrjni")
            true
        }.onFailure {
            AppLog.w("[HDR] loadLibrary(hdrjni) failed: ${it.message}")
        }.getOrDefault(false)
    }

    private val dav1dPreloaded: Boolean by lazy {
        runCatching { System.loadLibrary("dav1d"); true }.getOrDefault(false)
    }

    private fun bt2020Pq(): ColorSpace? =
        if (Build.VERSION.SDK_INT >= 34) ColorSpace.get(ColorSpace.Named.BT2020_PQ) else null

    private fun bt2020Hlg(): ColorSpace? =
        if (Build.VERSION.SDK_INT >= 34) ColorSpace.get(ColorSpace.Named.BT2020_HLG) else null

    private fun linearExtSrgb(): ColorSpace =
        ColorSpace.get(ColorSpace.Named.LINEAR_EXTENDED_SRGB)

    private fun srgbCs(): ColorSpace =
        ColorSpace.get(ColorSpace.Named.SRGB)

    private fun displayP3Cs(): ColorSpace =
        ColorSpace.get(ColorSpace.Named.DISPLAY_P3)

    /** 预热 libhdrjni + libdav1d */
    fun ensureAv1Ready(): Boolean = hdrLibLoaded && dav1dPreloaded

    /**
     * 通过 libdav1d 直接解码单帧 AV1 OBU 为 SDR 位图（ARGB_8888 / RGB_565，支持 Display-P3 与 Alpha）。
     * 供 `AvifSoftwareDecoder` 与 `AvifTiledRegionDecoder` 直接复用，彻底替代 8.97 MiB `avif-coder`。
     *
     * 参数 `primaries/transfer/matrix` 传 `2`（CICP Unspecified）、`colorRange` 传 `-1` 时，
     * 原生层自动读取 AV1 Sequence Header OBU 内的权威色彩配置（修复仅含 ICC `colr(prof)` 无 `nclx` 的 AVIF 发绿问题）。
     */
    fun decodeAv1ObuSdr(
        primaryObu: ByteArray,
        alphaObu: ByteArray? = null,
        primaries: Int = 2,
        transfer: Int = 2,
        matrix: Int = 2,
        colorRange: Int = -1,
        targetW: Int = 0,
        targetH: Int = 0,
        useRgb565: Boolean = false,
        preferP3: Boolean = false,
        outInfo: IntArray? = null,
        maxThreads: Int = 4
    ): Bitmap? = decodeAv1ObuSdrSlice(
        primaryBuf = primaryObu,
        primaryOffset = 0,
        primaryLength = primaryObu.size,
        alphaBuf = alphaObu,
        alphaOffset = 0,
        alphaLength = alphaObu?.size ?: 0,
        primaries = primaries,
        transfer = transfer,
        matrix = matrix,
        colorRange = colorRange,
        targetW = targetW,
        targetH = targetH,
        rotDeg = 0,
        mirrorAxis = -1,
        maxThreads = maxThreads,
        useRgb565 = useRgb565,
        preferP3 = preferP3,
        outInfo = outInfo
    )

    /** 零拷贝切片版 AV1 OBU → SDR 解码（直接传容器 ByteArray + offset/len，并原地融合 irot/imir 与多线程 LUT） */
    fun decodeAv1ObuSdrSlice(
        primaryBuf: ByteArray,
        primaryOffset: Int,
        primaryLength: Int,
        alphaBuf: ByteArray? = null,
        alphaOffset: Int = 0,
        alphaLength: Int = 0,
        primaries: Int = 2,
        transfer: Int = 2,
        matrix: Int = 2,
        colorRange: Int = -1,
        targetW: Int = 0,
        targetH: Int = 0,
        rotDeg: Int = 0,
        mirrorAxis: Int = -1,
        maxThreads: Int = 8,
        useRgb565: Boolean = false,
        preferP3: Boolean = false,
        outInfo: IntArray? = null
    ): Bitmap? {
        if (!hdrLibLoaded || primaryLength <= 0 || primaryOffset < 0 ||
            primaryOffset + primaryLength > primaryBuf.size
        ) return null
        dav1dPreloaded
        return runCatching {
            nativeDecodeAv1ObuSdr(
                primaryBuf = primaryBuf,
                primaryOffset = primaryOffset,
                primaryLength = primaryLength,
                alphaBuf = alphaBuf,
                alphaOffset = alphaOffset,
                alphaLength = alphaLength,
                primaries = primaries,
                transfer = transfer,
                matrix = matrix,
                colorRange = colorRange,
                reqTargetW = targetW,
                reqTargetH = targetH,
                rotDeg = rotDeg,
                mirrorAxis = mirrorAxis,
                maxThreads = maxThreads,
                useRgb565 = useRgb565,
                preferP3 = preferP3,
                configArgb8888 = Bitmap.Config.ARGB_8888,
                configRgb565 = Bitmap.Config.RGB_565,
                csSrgb = srgbCs(),
                csDisplayP3 = displayP3Cs(),
                outInfo = outInfo
            )
        }.onFailure {
            AppLog.w("[AVIF] nativeDecodeAv1ObuSdr failed: ${it.message}")
        }.getOrNull()
    }

    /** 原生多线程并行 Grid AVIF 解码（每线程复用单一 Dav1dContext，零中间 Bitmap，同时支持 SDR 与真 HDR RGBA_F16） */
    fun decodeAvifGrid(
        container: ByteArray,
        tileOffsets: IntArray,
        tileLengths: IntArray,
        alphaOffsets: IntArray?,
        alphaLengths: IntArray?,
        rows: Int,
        cols: Int,
        gridOutW: Int,
        gridOutH: Int,
        tileW: Int,
        tileH: Int,
        primaries: Int,
        transfer: Int,
        matrix: Int,
        colorRange: Int,
        targetW: Int,
        targetH: Int,
        rotDeg: Int,
        mirrorAxis: Int,
        wantHdr: Boolean,
        useRgb565: Boolean,
        preferP3: Boolean,
        outInfo: IntArray? = null
    ): Bitmap? {
        if (!hdrLibLoaded || container.isEmpty() || rows <= 0 || cols <= 0) return null
        dav1dPreloaded
        return runCatching {
            nativeDecodeAvifGrid(
                container = container,
                tileOffsets = tileOffsets,
                tileLengths = tileLengths,
                alphaOffsets = alphaOffsets,
                alphaLengths = alphaLengths,
                rows = rows,
                cols = cols,
                gridOutW = gridOutW,
                gridOutH = gridOutH,
                tileW = tileW,
                tileH = tileH,
                primaries = primaries,
                transfer = transfer,
                matrix = matrix,
                colorRange = colorRange,
                reqTargetW = targetW,
                reqTargetH = targetH,
                rotDeg = rotDeg,
                mirrorAxis = mirrorAxis,
                wantHdr = wantHdr,
                useRgb565 = useRgb565,
                preferP3 = preferP3,
                configF16 = Bitmap.Config.RGBA_F16,
                configArgb8888 = Bitmap.Config.ARGB_8888,
                configRgb565 = Bitmap.Config.RGB_565,
                csBt2020Pq = bt2020Pq(),
                csBt2020Hlg = bt2020Hlg(),
                csLinearExtSrgb = linearExtSrgb(),
                csSrgb = srgbCs(),
                csDisplayP3 = displayP3Cs(),
                outInfo = outInfo
            )
        }.onFailure {
            AppLog.w("[AVIF] nativeDecodeAvifGrid failed: ${it.message}")
        }.getOrNull()
    }

    /** 有状态 AV1 动图解码会话（支持帧间预测 P/B 帧与循环 flush 重置） */
    class Av1AnimSession private constructor(private var handle: Long) : java.io.Closeable {
        data class SampleOutcome(val bitmap: Bitmap?, val status: Int)

        fun reset() {
            val h = handle
            if (h != 0L) nativeAv1AnimReset(h)
        }

        fun decodeSample(
            primaryObu: ByteArray,
            alphaObu: ByteArray? = null,
            primaries: Int = 2,
            transfer: Int = 2,
            matrix: Int = 2,
            colorRange: Int = -1,
            targetW: Int = 0,
            targetH: Int = 0
        ): Bitmap? = decodeSampleDetailed(
            primaryObu, alphaObu, primaries, transfer, matrix, colorRange, targetW, targetH
        ).bitmap

        fun decodeSampleDetailed(
            primaryObu: ByteArray,
            alphaObu: ByteArray? = null,
            primaries: Int = 2,
            transfer: Int = 2,
            matrix: Int = 2,
            colorRange: Int = -1,
            targetW: Int = 0,
            targetH: Int = 0
        ): SampleOutcome {
            val h = handle
            if (h == 0L || primaryObu.isEmpty()) return SampleOutcome(null, STATUS_ERROR)
            val statusArr = intArrayOf(STATUS_ERROR)
            val bmp = try {
                if (animDecodeExSupported) {
                    try {
                        nativeAv1AnimDecodeEx(
                            handle = h,
                            primaryObu = primaryObu,
                            alphaObu = alphaObu,
                            primaries = primaries,
                            transfer = transfer,
                            matrix = matrix,
                            colorRange = colorRange,
                            reqTargetW = targetW,
                            reqTargetH = targetH,
                            configArgb8888 = Bitmap.Config.ARGB_8888,
                            csSrgb = srgbCs(),
                            csDisplayP3 = displayP3Cs(),
                            outStatus = statusArr
                        )
                    } catch (_: UnsatisfiedLinkError) {
                        animDecodeExSupported = false
                        AppLog.w("[Anim] libhdrjni.so 未包含 nativeAv1AnimDecodeEx，兼容降级到 12 参 nativeAv1AnimDecode")
                        nativeAv1AnimDecode(
                            handle = h,
                            primaryObu = primaryObu,
                            alphaObu = alphaObu,
                            primaries = primaries,
                            transfer = transfer,
                            matrix = matrix,
                            colorRange = colorRange,
                            reqTargetW = targetW,
                            reqTargetH = targetH,
                            configArgb8888 = Bitmap.Config.ARGB_8888,
                            csSrgb = srgbCs(),
                            csDisplayP3 = displayP3Cs()
                        )
                    }
                } else {
                    nativeAv1AnimDecode(
                        handle = h,
                        primaryObu = primaryObu,
                        alphaObu = alphaObu,
                        primaries = primaries,
                        transfer = transfer,
                        matrix = matrix,
                        colorRange = colorRange,
                        reqTargetW = targetW,
                        reqTargetH = targetH,
                        configArgb8888 = Bitmap.Config.ARGB_8888,
                        csSrgb = srgbCs(),
                        csDisplayP3 = displayP3Cs()
                    )
                }
            } catch (t: Throwable) {
                AppLog.w("[Anim] nativeAv1AnimDecode exception: ${t.message}")
                null
            }
            return SampleOutcome(bmp, if (bmp != null) STATUS_OK else statusArr[0])
        }

        override fun close() {
            val h = handle
            if (h != 0L) {
                handle = 0L
                nativeAv1AnimClose(h)
            }
        }

        companion object {
            const val STATUS_OK = 0
            const val STATUS_NO_OUTPUT = 1
            const val STATUS_ERROR = -1

            fun open(threads: Int = 2, hasAlpha: Boolean = false): Av1AnimSession? {
                if (!ensureAv1Ready()) {
                    AppLog.w("[Anim] Av1AnimSession open failed: libhdrjni/libdav1d not ready")
                    return null
                }
                val h = runCatching { nativeAv1AnimOpen(threads, hasAlpha) }
                    .onFailure { AppLog.w("[Anim] nativeAv1AnimOpen failed: ${it.message}") }
                    .getOrDefault(0L)
                if (h == 0L) {
                    AppLog.w("[Anim] nativeAv1AnimOpen returned 0 (threads=$threads hasAlpha=$hasAlpha)")
                    return null
                }
                return Av1AnimSession(h)
            }
        }
    }

    /**
     * 通过 libdav1d 直接解码 AVIF HDR（支持单帧 av01 与多块 grid，涵盖 Main 4:2:0 / High 10-bit 4:4:4 / Professional 12-bit）。
     * 全程零 OBU 冗余拷贝 + 原地融合 irot/imir + 8 核并行 dav1d & F16 LUT 转换。
     */
    fun decodeAvifHdr(
        bytes: ByteArray,
        info: AvifProbe.ContainerInfo?,
        budgetBytes: Long
    ): Result? {
        if (!hdrLibLoaded) return null
        val color = info?.color ?: AvifProbe.colorInfo(bytes) ?: return null
        if (!color.isHdr) return null

        // 确保 libdav1d.so 已加载进本进程 linker 命名空间
        dav1dPreloaded

        val parsed = info?.parsedItem ?: runCatching { AvifItemExtractor.parse(bytes) }.getOrNull()
        if (parsed == null) {
            // 多块 grid HDR AVIF（含 50MP 网格 HDR）：走原生多线程并行 Grid HDR 解码器直出 RGBA_F16！
            return AvifSoftwareDecoder.decodeGridHdr(bytes, color, budgetBytes)
        }

        val (priBuf, priOff, priLen) = resolveObuSlice(bytes, parsed.primary) ?: return null
        val alphaSlice = parsed.alpha?.let { resolveObuSlice(bytes, it) }

        val srcW = parsed.primary.width
        val srcH = parsed.primary.height
        val target = BitmapBudget.target(srcW, srcH, budgetBytes / 8L)
        val outInfo = IntArray(6)

        val bmp = runCatching {
            nativeDecodeAvifHdr(
                primaryBuf = priBuf,
                primaryOffset = priOff,
                primaryLength = priLen,
                alphaBuf = alphaSlice?.first,
                alphaOffset = alphaSlice?.second ?: 0,
                alphaLength = alphaSlice?.third ?: 0,
                primaries = if (color.hasNclx) color.primaries else 2,
                transfer = if (color.hasNclx) color.transfer else 2,
                matrix = if (color.hasNclx) color.matrix else 2,
                colorRange = if (color.hasNclx) (if (color.fullRange) 1 else 0) else -1,
                reqTargetW = target?.first ?: 0,
                reqTargetH = target?.second ?: 0,
                rotDeg = parsed.primary.rotationDegrees,
                mirrorAxis = parsed.primary.mirrorAxis,
                maxThreads = 8,
                configF16 = Bitmap.Config.RGBA_F16,
                csBt2020Pq = bt2020Pq(),
                csBt2020Hlg = bt2020Hlg(),
                csLinearExtSrgb = linearExtSrgb(),
                outInfo = outInfo
            )
        }.onFailure {
            AppLog.w("[HDR] nativeDecodeAvifHdr failed: ${it.message}")
        }.getOrNull() ?: return null

        val decodedW = outInfo[0].takeIf { it > 0 } ?: srcW
        val decodedH = outInfo[1].takeIf { it > 0 } ?: srcH
        val swapped = parsed.primary.rotationDegrees % 180 != 0
        val dispW = if (swapped) decodedH else decodedW
        val dispH = if (swapped) decodedW else decodedH
        return Result(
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

    /** 单 extent 时零拷贝返回 (bytes, offset, length)，多 extent 时回退拼装 */
    internal fun resolveObuSlice(bytes: ByteArray, item: AvifItemExtractor.Item): Triple<ByteArray, Int, Int>? {
        if (!item.hasPayload) return null
        if (item.extents.size == 1) {
            val e = item.extents[0]
            if (e.offset >= 0 && e.length > 0 && e.offset + e.length <= bytes.size) {
                return Triple(bytes, e.offset, e.length)
            }
            return null
        }
        val merged = runCatching { AvifItemExtractor.payloadOf(bytes, item) }.getOrNull() ?: return null
        return if (merged.isNotEmpty()) Triple(merged, 0, merged.size) else null
    }

    /**
     * 通过自建 16KB `libjxljni.so` 解码 JPEG XL HDR（PQ / HLG / 扩展线性浮点）。
     * 若为 SDR JXL 返回 null。
     */
    internal fun decodeJxlHdr(
        bytes: ByteArray,
        jxlInfo: JxlProbe.Info?,
        budgetBytes: Long
    ): Result? {
        val target = if (jxlInfo != null && jxlInfo.width > 0 && jxlInfo.height > 0) {
            BitmapBudget.target(jxlInfo.width, jxlInfo.height, budgetBytes / 8L)
        } else {
            null
        }
        val decoded = JxlNativeDecoder.decode(
            bytes = bytes,
            targetW = target?.first ?: 0,
            targetH = target?.second ?: 0,
            wantHdr = true
        ) ?: return null
        if (!decoded.isHdr) {
            decoded.bitmap.recycle()
            return null
        }
        return Result(
            bitmap = decoded.bitmap,
            srcWidth = decoded.srcWidth,
            srcHeight = decoded.srcHeight,
            scaled = decoded.scaled,
            targetMode = decoded.targetMode,
            srcBits = decoded.srcBits,
            primaries = decoded.primaries,
            transfer = decoded.transfer
        )
    }

    /** 按 ISO/IEC 23008-12 顺序应用 irot 旋转与 imir 镜像（保留 RGBA_F16 与原 ColorSpace） */
    internal fun applyAvifOrientation(bmp: Bitmap, rotationDegrees: Int, mirrorAxis: Int): Bitmap {
        if (rotationDegrees == 0 && mirrorAxis < 0) return bmp
        val m = Matrix()
        if (rotationDegrees != 0) m.postRotate(rotationDegrees.toFloat())
        when (mirrorAxis) {
            0 -> m.postScale(1f, -1f) // 垂直翻转（沿水平轴）
            1 -> m.postScale(-1f, 1f) // 水平翻转（沿垂直轴）
        }
        return runCatching {
            val out = Bitmap.createBitmap(bmp, 0, 0, bmp.width, bmp.height, m, false)
            if (out !== bmp) bmp.recycle()
            out
        }.getOrDefault(bmp)
    }

    private external fun nativeDecodeAvifHdr(
        primaryBuf: ByteArray,
        primaryOffset: Int,
        primaryLength: Int,
        alphaBuf: ByteArray?,
        alphaOffset: Int,
        alphaLength: Int,
        primaries: Int,
        transfer: Int,
        matrix: Int,
        colorRange: Int,
        reqTargetW: Int,
        reqTargetH: Int,
        rotDeg: Int,
        mirrorAxis: Int,
        maxThreads: Int,
        configF16: Bitmap.Config,
        csBt2020Pq: ColorSpace?,
        csBt2020Hlg: ColorSpace?,
        csLinearExtSrgb: ColorSpace,
        outInfo: IntArray
    ): Bitmap?

    private external fun nativeDecodeAv1ObuSdr(
        primaryBuf: ByteArray,
        primaryOffset: Int,
        primaryLength: Int,
        alphaBuf: ByteArray?,
        alphaOffset: Int,
        alphaLength: Int,
        primaries: Int,
        transfer: Int,
        matrix: Int,
        colorRange: Int,
        reqTargetW: Int,
        reqTargetH: Int,
        rotDeg: Int,
        mirrorAxis: Int,
        maxThreads: Int,
        useRgb565: Boolean,
        preferP3: Boolean,
        configArgb8888: Bitmap.Config,
        configRgb565: Bitmap.Config,
        csSrgb: ColorSpace,
        csDisplayP3: ColorSpace,
        outInfo: IntArray?
    ): Bitmap?

    private external fun nativeDecodeAvifGrid(
        container: ByteArray,
        tileOffsets: IntArray,
        tileLengths: IntArray,
        alphaOffsets: IntArray?,
        alphaLengths: IntArray?,
        rows: Int,
        cols: Int,
        gridOutW: Int,
        gridOutH: Int,
        tileW: Int,
        tileH: Int,
        primaries: Int,
        transfer: Int,
        matrix: Int,
        colorRange: Int,
        reqTargetW: Int,
        reqTargetH: Int,
        rotDeg: Int,
        mirrorAxis: Int,
        wantHdr: Boolean,
        useRgb565: Boolean,
        preferP3: Boolean,
        configF16: Bitmap.Config,
        configArgb8888: Bitmap.Config,
        configRgb565: Bitmap.Config,
        csBt2020Pq: ColorSpace?,
        csBt2020Hlg: ColorSpace?,
        csLinearExtSrgb: ColorSpace,
        csSrgb: ColorSpace,
        csDisplayP3: ColorSpace,
        outInfo: IntArray?
    ): Bitmap?

    private external fun nativeAv1AnimOpen(threads: Int, hasAlpha: Boolean): Long

    @Volatile
    private var animDecodeExSupported = true

    private external fun nativeAv1AnimReset(handle: Long)

    private external fun nativeAv1AnimDecode(
        handle: Long,
        primaryObu: ByteArray,
        alphaObu: ByteArray?,
        primaries: Int,
        transfer: Int,
        matrix: Int,
        colorRange: Int,
        reqTargetW: Int,
        reqTargetH: Int,
        configArgb8888: Bitmap.Config,
        csSrgb: ColorSpace,
        csDisplayP3: ColorSpace
    ): Bitmap?

    private external fun nativeAv1AnimDecodeEx(
        handle: Long,
        primaryObu: ByteArray,
        alphaObu: ByteArray?,
        primaries: Int,
        transfer: Int,
        matrix: Int,
        colorRange: Int,
        reqTargetW: Int,
        reqTargetH: Int,
        configArgb8888: Bitmap.Config,
        csSrgb: ColorSpace,
        csDisplayP3: ColorSpace,
        outStatus: IntArray?
    ): Bitmap?

    private external fun nativeAv1AnimClose(handle: Long)

    /** 多线程原生解码流式 Grid AVIF 瓦片数组（每核复用单一 Dav1dContext，零中间位图） */
    fun decodeAvifGridTiles(
        tileObus: Array<ByteArray?>,
        alphaObus: Array<ByteArray?>?,
        rows: Int,
        cols: Int,
        gridOutW: Int,
        gridOutH: Int,
        tileW: Int,
        tileH: Int,
        primaries: Int = 2,
        transfer: Int = 2,
        matrix: Int = 2,
        colorRange: Int = -1,
        targetW: Int = 0,
        targetH: Int = 0,
        rotDeg: Int = 0,
        mirrorAxis: Int = -1,
        useRgb565: Boolean = false,
        preferP3: Boolean = false
    ): Bitmap? {
        if (!hdrLibLoaded || rows <= 0 || cols <= 0 || tileObus.size < rows * cols) return null
        dav1dPreloaded
        return runCatching {
            nativeDecodeAvifGridTiles(
                tileObus = tileObus,
                alphaObus = alphaObus,
                rows = rows,
                cols = cols,
                gridOutW = gridOutW,
                gridOutH = gridOutH,
                tileW = tileW,
                tileH = tileH,
                primaries = primaries,
                transfer = transfer,
                matrix = matrix,
                colorRange = colorRange,
                reqTargetW = targetW,
                reqTargetH = targetH,
                rotDeg = rotDeg,
                mirrorAxis = mirrorAxis,
                useRgb565 = useRgb565,
                preferP3 = preferP3,
                configArgb8888 = Bitmap.Config.ARGB_8888,
                configRgb565 = Bitmap.Config.RGB_565,
                csSrgb = srgbCs(),
                csDisplayP3 = displayP3Cs()
            )
        }.onFailure {
            AppLog.w("[AVIF] nativeDecodeAvifGridTiles failed: ${it.message}")
        }.getOrNull()
    }

    /** 零字节交换直接拷贝 glReadPixels 预乘 RGBA 缓冲至 ARGB_8888 Bitmap 指定行带 */
    fun copyRgbaBandToBitmap(
        srcBuf: java.nio.ByteBuffer,
        dstBmp: Bitmap,
        dstY: Int,
        rows: Int
    ): Boolean {
        if (!hdrLibLoaded) return false
        return runCatching {
            nativeCopyRgbaBandToBitmap(srcBuf, dstBmp, dstY, rows)
        }.getOrDefault(false)
    }

    private external fun nativeDecodeAvifGridTiles(
        tileObus: Array<ByteArray?>,
        alphaObus: Array<ByteArray?>?,
        rows: Int,
        cols: Int,
        gridOutW: Int,
        gridOutH: Int,
        tileW: Int,
        tileH: Int,
        primaries: Int,
        transfer: Int,
        matrix: Int,
        colorRange: Int,
        reqTargetW: Int,
        reqTargetH: Int,
        rotDeg: Int,
        mirrorAxis: Int,
        useRgb565: Boolean,
        preferP3: Boolean,
        configArgb8888: Bitmap.Config,
        configRgb565: Bitmap.Config,
        csSrgb: ColorSpace,
        csDisplayP3: ColorSpace
    ): Bitmap?

    private external fun nativeCopyRgbaBandToBitmap(
        srcBuf: java.nio.ByteBuffer,
        dstBmp: Bitmap,
        dstY: Int,
        rows: Int
    ): Boolean
}
