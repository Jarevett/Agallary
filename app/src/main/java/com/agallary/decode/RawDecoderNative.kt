package com.agallary.decode

/**
 * LibRaw 的 JNI 入口（`librawjni.so`，arm64-v8a，静态链入 LibRaw 0.22.3）。
 *
 * 覆盖 CR2/CR3/CRW、NEF/NRW、ARW/SR2、DNG、RAF、ORF、RW2、PEF、SRW、X3F、3FR、IIQ、MOS、
 * RWL、KDC、ERF、MEF、GPR 等主流 RAW。无 lcms（用 LibRaw 内置相机矩阵转 sRGB）、
 * 无 JPEG 解码（有损压缩 DNG 与 Kodak 老机型不支持）。
 *
 * 调用约定：`nativeDecodeToRgb` 的 `rgb` 容量需 >= ceil(w/2)*ceil(h/2)*3（内部 half_size），
 * 解码后把真实输出宽高写回 `outWH`。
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
        }.getOrDefault(false)
    }

    external fun nativeOpen(path: String): Int
    external fun nativeWidth(): Int
    external fun nativeHeight(): Int
    external fun nativeColors(): Int
    external fun nativeBitsPerSample(): Int
    external fun nativeCameraModel(): String?
    external fun nativeDecodeToRgb(rgb: ByteArray, outWH: IntArray): Int
    external fun nativeClose()
}
