package com.agallary.decode

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.ColorSpace
import android.graphics.Matrix
import android.graphics.Paint
import com.agallary.util.AppLog

/**
 * 原生 JPEG XR（`.jxr` / `.wdp` / `.hdp`）解码器 JNI 入口（底层为 16KB 对齐纯解码 `libjxrjni.so` / BSD-2-Clause `jxrlib`）。
 *
 * - 支持 8-bit SDR、10-bit、16-bit 整型、灰度、CMYK 及 Windows/Xbox/NVIDIA scRGB Float/Half HDR；
 * - 真 HDR 模式输出 `RGBA_F16` + `LINEAR_EXTENDED_SRGB`（乘 `80/203` 对齐 Android 203 nits SDR 参考白）；
 * - SDR / 关 HDR 开关模式在原生层走 ITU-R BT.2390 EETF 映射至 `Display-P3` 或 `sRGB`，零发暗、零发灰；
 * - 解码后自动按 EXIF Orientation（`0x0112`）或 WMP Transformation（`0xBC02`）无损旋正，并保留 `RGBA_F16` 与 `ColorSpace`。
 */
object JxrNativeDecoder {

    private const val TAG = "JxrNative"

    @Volatile
    private var loaded: Boolean? = null

    data class NativeInfo(
        val width: Int,
        val height: Int,
        val bitsPerChannel: Int,
        val isHdrFloat: Boolean,
        val hasAlpha: Boolean
    )

    data class DecodedJxr(
        val bitmap: Bitmap,
        val sourceWidth: Int,
        val sourceHeight: Int,
        val bitsPerChannel: Int,
        val isHdr: Boolean,
        val hasAlpha: Boolean,
        val orientation: Int
    )

    fun isAvailable(): Boolean {
        loaded?.let { return it }
        return synchronized(this) {
            loaded ?: runCatching {
                System.loadLibrary("jxrjni")
                true
            }.onFailure {
                AppLog.w("[$TAG] libjxrjni 加载失败：${it.message}")
            }.getOrDefault(false).also { loaded = it }
        }
    }

    fun getInfo(bytes: ByteArray): NativeInfo? {
        if (!isAvailable() || bytes.size < 16) return null
        val arr = runCatching { nativeGetInfo(bytes) }.getOrNull() ?: return null
        if (arr.size < 5 || arr[0] <= 0 || arr[1] <= 0) return null
        return NativeInfo(
            width = arr[0],
            height = arr[1],
            bitsPerChannel = arr[2],
            isHdrFloat = arr[3] != 0,
            hasAlpha = arr[4] != 0
        )
    }

    fun decode(
        bytes: ByteArray,
        targetW: Int = 0,
        targetH: Int = 0,
        wantHdr: Boolean = true,
        preferP3: Boolean = false
    ): DecodedJxr? {
        if (!isAvailable() || bytes.size < 16) return null
        val outInfo = IntArray(6)
        val rawBmp = runCatching {
            nativeDecodeJxr(
                bytes = bytes,
                reqTargetW = targetW.coerceAtLeast(0),
                reqTargetH = targetH.coerceAtLeast(0),
                wantHdr = wantHdr,
                preferP3 = preferP3,
                configArgb8888 = Bitmap.Config.ARGB_8888,
                configF16 = Bitmap.Config.RGBA_F16,
                csSrgb = ColorSpace.get(ColorSpace.Named.SRGB),
                csDisplayP3 = ColorSpace.get(ColorSpace.Named.DISPLAY_P3),
                csLinearExtSrgb = ColorSpace.get(ColorSpace.Named.LINEAR_EXTENDED_SRGB),
                outInfo = outInfo
            )
        }.onFailure {
            AppLog.w("[$TAG] nativeDecodeJxr 异常：${it.javaClass.simpleName}: ${it.message}")
        }.getOrNull() ?: return null

        val probe = JxrProbe.parse(bytes)
        val wmpExifOrient = if (outInfo[5] in 1..7) JxrProbe.wmpTransformToExif(outInfo[5]) else 1
        val exifOrient = probe?.exifOrientation?.takeIf { it in 2..8 } ?: wmpExifOrient

        val oriented = applyOrientationPreservingColorSpace(rawBmp, exifOrient)
        val rawSrcW = outInfo[0].takeIf { it > 0 } ?: rawBmp.width
        val rawSrcH = outInfo[1].takeIf { it > 0 } ?: rawBmp.height
        val swapDims = exifOrient in 5..8
        return DecodedJxr(
            bitmap = oriented,
            sourceWidth = if (swapDims) rawSrcH else rawSrcW,
            sourceHeight = if (swapDims) rawSrcW else rawSrcH,
            bitsPerChannel = outInfo[2].takeIf { it > 0 } ?: (probe?.bitsPerChannel ?: 8),
            isHdr = outInfo[3] != 0,
            hasAlpha = outInfo[4] != 0,
            orientation = exifOrient
        )
    }

    /**
     * 按 EXIF Orientation (1..8) 旋转/翻转位图，且严格保留 `RGBA_F16` 与广色域/HDR `ColorSpace`
     * （避免旧式 `Bitmap.createBitmap(..., matrix)` 在部分 ROM 上把 `LINEAR_EXTENDED_SRGB` 降成 sRGB）。
     */
    private fun applyOrientationPreservingColorSpace(src: Bitmap, orientation: Int): Bitmap {
        if (orientation <= 1 || orientation > 8) return src
        val w = src.width
        val h = src.height
        if (w <= 0 || h <= 0) return src
        val m = Matrix()
        when (orientation) {
            2 -> m.setScale(-1f, 1f, w / 2f, h / 2f)
            3 -> m.setRotate(180f, w / 2f, h / 2f)
            4 -> m.setScale(1f, -1f, w / 2f, h / 2f)
            5 -> {
                m.setRotate(90f)
                m.postScale(-1f, 1f)
                m.postTranslate(h.toFloat(), 0f)
            }
            6 -> {
                m.setRotate(90f)
                m.postTranslate(h.toFloat(), 0f)
            }
            7 -> {
                m.setRotate(270f)
                m.postScale(-1f, 1f)
                m.postTranslate(0f, w.toFloat())
            }
            8 -> {
                m.setRotate(270f)
                m.postTranslate(0f, w.toFloat())
            }
            else -> return src
        }
        val dstW = if (orientation in 5..8) h else w
        val dstH = if (orientation in 5..8) w else h
        val cs = src.colorSpace ?: ColorSpace.get(ColorSpace.Named.SRGB)
        val cfg = src.config ?: Bitmap.Config.ARGB_8888
        return runCatching {
            val out = Bitmap.createBitmap(dstW, dstH, cfg, src.hasAlpha(), cs)
            val canvas = Canvas(out)
            canvas.drawBitmap(src, m, Paint(Paint.FILTER_BITMAP_FLAG))
            src.recycle()
            out
        }.getOrElse { src }
    }

    private external fun nativeGetInfo(bytes: ByteArray): IntArray?

    private external fun nativeDecodeJxr(
        bytes: ByteArray,
        reqTargetW: Int,
        reqTargetH: Int,
        wantHdr: Boolean,
        preferP3: Boolean,
        configArgb8888: Bitmap.Config,
        configF16: Bitmap.Config,
        csSrgb: ColorSpace,
        csDisplayP3: ColorSpace,
        csLinearExtSrgb: ColorSpace,
        outInfo: IntArray
    ): Bitmap?
}
