package com.agallary.decode

import android.graphics.Bitmap

/**
 * LibRaw 的 JNI 入口（`librawjni.so`，`arm64-v8a` + `x86_64`，16KB 对齐，静态链入 LibRaw 0.22.3）。
 *
 * 覆盖 CR2/CR3/CRW、NEF/NRW、ARW/SR2、DNG、RAF、ORF、RW2、PEF、SRW、X3F、3FR、IIQ、MOS、
 * RWL、KDC、ERF、MEF、GPR 等主流 RAW。
 *
 * - `nativeOpen(path, halfSize)`：`halfSize = false` 为全尺寸 AHD 解拜耳；
 * - `nativeWidth()` / `nativeHeight()` 始终返回未减半的真实传感器显示宽高（含方向旋正）；
 * - `nativeDecodeToBitmap(maxTargetPixels, config, outWH)` 直接在 C++ 原生堆解拜耳并锁像素写入
 *   `ARGB_8888` `Bitmap`（仅超 `maxTargetPixels` 时在 C++ 端做面积平均下采样），零 Java 堆双份大数组 OOM。
 */
object RawDecoderNative {

    @Volatile
    private var loaded = false

    fun ensureLoaded(): Boolean {
        if (loaded) return true
        return runCatching {
            System.loadLibrary("rawjni")
            loaded = true
            true
        }.onFailure {
            com.agallary.util.AppLog.e("[RAW] loadLibrary(rawjni) failed: ${it.javaClass.simpleName}: ${it.message}")
        }.getOrDefault(false)
    }

    external fun nativeOpen(path: String, halfSize: Boolean = false): Int
    external fun nativeWidth(): Int
    external fun nativeHeight(): Int
    external fun nativeColors(): Int
    external fun nativeBitsPerSample(): Int
    external fun nativeCameraModel(): String?
    external fun nativeDecodeToBitmap(
        maxTargetPixels: Long,
        configArgb8888: Bitmap.Config,
        outWH: IntArray
    ): Bitmap?
    external fun nativeDecodeToRgb(rgb: ByteArray, outWH: IntArray): Int
    external fun nativeClose()
}
