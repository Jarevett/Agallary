package com.agallary.decode

import android.graphics.Bitmap
import android.graphics.ColorSpace
import android.os.Build
import com.agallary.util.AppLog
import java.io.Closeable

/**
 * 自建 16KB 页对齐、纯解码器 JPEG XL 原生通道（`libjxljni.so` = `libjxl_dec` + `libjxl_threads` + `skcms` + `brotlidec`）。
 *
 * 2.0.0 彻底替代 `jxl-coder:2.4.0.5`（旧库 4.70 MiB，全部 7 个 `.so` 均为 4KB `0x1000` 对齐，在 16KB 页 Android 15–17 机型直接崩溃）：
 * - 零编码器、零 `libbrotlienc.so`、零 `libc++_shared.so`、全段 `0x4000` (16KB) 对齐；
 * - 单一入口同时支持：
 *   1. 真 HDR（PQ / HLG / 扩展线性浮点）零 tonemap 直出 `RGBA_F16`（API 34+ `BT2020_PQ` / `BT2020_HLG`，API 29–33 `LINEAR_EXTENDED_SRGB`）；
 *   2. SDR / 广色域（Display-P3 / ICC / skcms）`ARGB_8888`（含 Alpha 预乘与 EXIF 方向自动矫正）；
 *   3. 多帧动画 JXL 有状态逐帧解码（双缓冲，不把所有帧塞进堆）。
 */
object JxlNativeDecoder {

    data class Info(
        val width: Int,
        val height: Int,
        val animated: Boolean,
        val bitsPerSample: Int,
        val numLoops: Int
    )

    data class DecodeResult(
        val bitmap: Bitmap,
        val srcWidth: Int,
        val srcHeight: Int,
        val scaled: Boolean,
        val isHdr: Boolean,
        val targetMode: Int,
        val srcBits: Int,
        val primaries: Int,
        val transfer: Int
    )

    private val loaded: Boolean by lazy {
        runCatching {
            System.loadLibrary("jxljni")
            true
        }.onFailure {
            AppLog.e("[JXL] loadLibrary(jxljni) failed: ${it.message}")
        }.getOrDefault(false)
    }

    private fun srgbCs(): ColorSpace = ColorSpace.get(ColorSpace.Named.SRGB)
    private fun displayP3Cs(): ColorSpace = ColorSpace.get(ColorSpace.Named.DISPLAY_P3)
    private fun bt2020Pq(): ColorSpace? =
        if (Build.VERSION.SDK_INT >= 34) ColorSpace.get(ColorSpace.Named.BT2020_PQ) else null
    private fun bt2020Hlg(): ColorSpace? =
        if (Build.VERSION.SDK_INT >= 34) ColorSpace.get(ColorSpace.Named.BT2020_HLG) else null
    private fun linearExtSrgb(): ColorSpace = ColorSpace.get(ColorSpace.Named.LINEAR_EXTENDED_SRGB)

    fun getInfo(bytes: ByteArray): Info? {
        if (!loaded || bytes.isEmpty()) return null
        val arr = runCatching { nativeGetInfo(bytes) }.getOrNull() ?: return null
        if (arr.size < 5 || arr[0] <= 0 || arr[1] <= 0) return null
        return Info(
            width = arr[0],
            height = arr[1],
            animated = arr[2] != 0,
            bitsPerSample = arr[3],
            numLoops = arr[4]
        )
    }

    fun getSize(bytes: ByteArray): Pair<Int, Int>? =
        getInfo(bytes)?.let { it.width to it.height }

    /**
     * 解码静态 JXL（自动区分真 HDR `RGBA_F16` 与 SDR / Display-P3 / ICC `ARGB_8888`）。
     *
     * @param wantHdr 是否允许输出 16bit HDR（查看器且开启 HDR/宽色深时为 true；缩略图传 false 走平滑色调映射 SDR）
     */
    fun decode(
        bytes: ByteArray,
        targetW: Int = 0,
        targetH: Int = 0,
        wantHdr: Boolean = true,
        preferP3: Boolean = false
    ): DecodeResult? {
        if (!loaded || bytes.isEmpty()) return null
        val outInfo = IntArray(7)
        val bmp = runCatching {
            nativeDecodeJxl(
                bytes = bytes,
                reqTargetW = targetW,
                reqTargetH = targetH,
                wantHdr = wantHdr,
                preferP3 = preferP3,
                configArgb8888 = Bitmap.Config.ARGB_8888,
                configF16 = Bitmap.Config.RGBA_F16,
                csSrgb = srgbCs(),
                csDisplayP3 = displayP3Cs(),
                csBt2020Pq = bt2020Pq(),
                csBt2020Hlg = bt2020Hlg(),
                csLinearExtSrgb = linearExtSrgb(),
                outInfo = outInfo
            )
        }.onFailure {
            AppLog.w("[JXL] nativeDecodeJxl failed: ${it.message}")
        }.getOrNull() ?: return null

        val srcW = outInfo[0].takeIf { it > 0 } ?: bmp.width
        val srcH = outInfo[1].takeIf { it > 0 } ?: bmp.height
        val scaled = (targetW > 0 && targetW < srcW) || (targetH > 0 && targetH < srcH)
        return DecodeResult(
            bitmap = bmp,
            srcWidth = srcW,
            srcHeight = srcH,
            scaled = scaled,
            isHdr = outInfo[6] != 0,
            targetMode = outInfo[2],
            srcBits = outInfo[3],
            primaries = outInfo[4],
            transfer = outInfo[5]
        )
    }

    /** 有状态多帧 JXL 动图解码会话 */
    class AnimSession private constructor(
        private var handle: Long,
        val width: Int,
        val height: Int,
        val numberOfFrames: Int,
        val loopsCount: Int
    ) : Closeable {

        fun getFrameDuration(index: Int): Int {
            val h = handle
            if (h == 0L) return 100
            return nativeAnimGetDuration(h, index)
        }

        fun getFrame(index: Int, targetW: Int = 0, targetH: Int = 0): Bitmap? {
            val h = handle
            if (h == 0L) return null
            return runCatching {
                nativeAnimDecodeFrame(
                    handle = h,
                    targetIndex = index,
                    reqTargetW = targetW,
                    reqTargetH = targetH,
                    configArgb8888 = Bitmap.Config.ARGB_8888,
                    csSrgb = srgbCs()
                )
            }.getOrNull()
        }

        override fun close() {
            val h = handle
            if (h != 0L) {
                handle = 0L
                nativeAnimClose(h)
            }
        }

        companion object {
            fun open(bytes: ByteArray): AnimSession? {
                if (!loaded || bytes.isEmpty()) return null
                val meta = IntArray(4)
                val h = runCatching { nativeAnimOpen(bytes, meta) }.getOrDefault(0L)
                if (h == 0L) return null
                val w = meta[0]
                val height = meta[1]
                val frames = meta[2]
                val loops = meta[3]
                if (w <= 0 || height <= 0 || frames <= 1) {
                    nativeAnimClose(h)
                    return null
                }
                return AnimSession(h, w, height, frames, loops)
            }
        }
    }

    private external fun nativeGetInfo(bytes: ByteArray): IntArray?

    private external fun nativeDecodeJxl(
        bytes: ByteArray,
        reqTargetW: Int,
        reqTargetH: Int,
        wantHdr: Boolean,
        preferP3: Boolean,
        configArgb8888: Bitmap.Config,
        configF16: Bitmap.Config,
        csSrgb: ColorSpace,
        csDisplayP3: ColorSpace,
        csBt2020Pq: ColorSpace?,
        csBt2020Hlg: ColorSpace?,
        csLinearExtSrgb: ColorSpace,
        outInfo: IntArray
    ): Bitmap?

    private external fun nativeAnimOpen(bytes: ByteArray, outMeta: IntArray): Long
    private external fun nativeAnimGetDuration(handle: Long, index: Int): Int
    private external fun nativeAnimDecodeFrame(
        handle: Long,
        targetIndex: Int,
        reqTargetW: Int,
        reqTargetH: Int,
        configArgb8888: Bitmap.Config,
        csSrgb: ColorSpace
    ): Bitmap?
    private external fun nativeAnimClose(handle: Long)
}
