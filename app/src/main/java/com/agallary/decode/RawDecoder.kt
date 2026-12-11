package com.agallary.decode

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.net.Uri
import androidx.exifinterface.media.ExifInterface
import com.agallary.util.AppLog
import com.agallary.util.UriIo
import java.io.ByteArrayInputStream
import java.io.File
import java.io.FileOutputStream
import kotlin.math.max

/**
 * RAW（CR2/CR3/NEF/ARW/DNG/RAF/ORF/RW2/PEF/SRW/X3F…）解码器：
 *
 * 1. **内嵌全尺寸 JPEG 预览提取（纯 Kotlin 段扫描 + BitmapFactory + ExifInterface）**：
 *    完全不依赖 `librawjni.so` 与临时文件（`x86_64` 与 `arm64-v8a` 均可用）；
 *    通过完整的 JPEG 标记段步进器跳过 `APP1` 内嵌小缩略图，准确锁定最大内嵌预览图、按 `BitmapBudget` 降采样并应用 EXIF 方向。
 * 2. **LibRaw 全解（`decodeViaLibRaw`，`arm64-v8a`）**：
 *    以独立临时文件与 `nativeLock` 互斥保护 JNI 全局状态，超出预算时按比例采样输出，不再直接放弃。
 */
object RawDecoder {

    data class Result(
        val bitmap: Bitmap,
        val srcWidth: Int,
        val srcHeight: Int,
        val camera: String?,
        val detail: String,
        val scaled: Boolean
    )

    private val nativeLock = Any()

    fun isAvailable(): Boolean = RawDecoderNative.ensureLoaded()

    /**
     * 兼容旧调用方（如 `Thumbnails.kt`）：先尝试内嵌全尺寸预览（不依赖 LibRaw），再退回 LibRaw 全解。
     */
    fun decode(bytes: ByteArray, budgetBytes: Long, cacheDir: File): Result? {
        decodeEmbeddedPreview(bytes, budgetBytes, minLongEdge = 1024)?.let { return it }
        return decodeViaLibRaw(bytes, budgetBytes, cacheDir)
    }

    /**
     * 无 JNI / 无临时文件提取并解码 RAW 内嵌 JPEG 预览。
     * @param minLongEdge 最小长边阈值（常规 RAW 取 1024，兜底可放宽到 640 / 320）
     */
    fun decodeEmbeddedPreview(
        bytes: ByteArray,
        budgetBytes: Long,
        minLongEdge: Int = 1024
    ): Result? {
        val candidates = findEmbeddedJpegRanges(bytes)
        if (candidates.isEmpty()) return null

        var bestStart = -1
        var bestLen = 0
        var bestW = 0
        var bestH = 0
        var bestArea = 0L

        val minBytes = minPreviewBytesForEdge(minLongEdge)
        val boundsOpts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        for (range in candidates) {
            val start = range.first
            val len = range.last - range.first + 1
            if (len <= minBytes) continue
            BitmapFactory.decodeByteArray(bytes, start, len, boundsOpts)
            val w = boundsOpts.outWidth
            val h = boundsOpts.outHeight
            if (w <= 0 || h <= 0) continue
            if (max(w, h) < minLongEdge) continue
            val area = w.toLong() * h.toLong()
            if (area > bestArea) {
                bestArea = area
                bestStart = start
                bestLen = len
                bestW = w
                bestH = h
            }
        }
        if (bestStart < 0 || bestLen <= 0) return null

        val target = BitmapBudget.target(bestW, bestH, (budgetBytes / 4L).coerceAtLeast(1L))
        var sample = 1
        if (target != null) {
            val ratio = minOf(bestW / target.first, bestH / target.second).coerceAtLeast(1)
            while (sample * 2 <= ratio) sample *= 2
        }
        val decodeOpts = BitmapFactory.Options().apply {
            inSampleSize = sample
            inPreferredConfig = Bitmap.Config.ARGB_8888
            inMutable = false
        }
        val decoded = BitmapFactory.decodeByteArray(bytes, bestStart, bestLen, decodeOpts) ?: return null
        val budgetBmp = if (target != null && (decoded.width > target.first || decoded.height > target.second)) {
            val scaledBmp = Bitmap.createScaledBitmap(decoded, target.first, target.second, true)
            if (scaledBmp !== decoded) decoded.recycle()
            scaledBmp
        } else {
            decoded
        }

        val orientation = readOrientationWithFallback(bytes, bestStart, bestLen)
        val oriented = orientBitmap(budgetBmp, orientation)
        val swaps = orientation in 5..8
        val srcW = if (swaps) bestH else bestW
        val srcH = if (swaps) bestW else bestH
        AppLog.i(
            "RAW：命中内嵌预览 ${oriented.width}×${oriented.height} (src=${srcW}×${srcH} orient=$orientation bytes=$bestLen)"
        )
        return Result(
            bitmap = oriented,
            srcWidth = srcW,
            srcHeight = srcH,
            camera = null,
            detail = "内嵌预览（${oriented.width}×${oriented.height}）",
            scaled = oriented.width != srcW || oriented.height != srcH
        )
    }

    /**
     * 直接按本地文件路径走 `librawjni.so` 解码原始传感器数据（零 Java 堆 RGB/IntArray 大数组）。
     * @param halfSize `false` 全尺寸高像素解拜耳；`true` 仅在快速兜底预览时使用
     */
    fun decodeFileViaLibRaw(
        file: File,
        budgetBytes: Long,
        halfSize: Boolean = false
    ): Result? {
        if (!file.isFile || !RawDecoderNative.ensureLoaded()) return null
        return synchronized(nativeLock) {
            try {
                val opened = RawDecoderNative.nativeOpen(file.absolutePath, halfSize)
                if (opened != 0) {
                    AppLog.w("RAW：LibRaw 打不开（code=$opened），可能不是 RAW 或格式不受支持")
                    return null
                }
                val sensorW = RawDecoderNative.nativeWidth()
                val sensorH = RawDecoderNative.nativeHeight()
                val model = RawDecoderNative.nativeCameraModel()
                AppLog.i(
                    "RAW：LibRaw 打开 sensor=${sensorW}×$sensorH half=$halfSize " +
                        "相机=$model 位深=${RawDecoderNative.nativeBitsPerSample()}"
                )

                val maxTargetPixels = (budgetBytes / 4L).coerceAtLeast(1L)
                val wh = IntArray(4)
                val bmp = RawDecoderNative.nativeDecodeToBitmap(
                    maxTargetPixels = maxTargetPixels,
                    configArgb8888 = Bitmap.Config.ARGB_8888,
                    outWH = wh
                ) ?: run {
                    AppLog.w("RAW：LibRaw nativeDecodeToBitmap 返回 null")
                    return null
                }
                val srcW = sensorW.takeIf { it > 0 } ?: wh[0].coerceAtLeast(bmp.width)
                val srcH = sensorH.takeIf { it > 0 } ?: wh[1].coerceAtLeast(bmp.height)
                AppLog.i("RAW：LibRaw 直出位图完成 src=${srcW}×$srcH → ${bmp.width}×${bmp.height}")
                Result(
                    bitmap = bmp,
                    srcWidth = srcW,
                    srcHeight = srcH,
                    camera = model,
                    detail = "LibRaw 全解（${bmp.width}×${bmp.height}）",
                    scaled = bmp.width < srcW || bmp.height < srcH
                )
            } catch (t: Throwable) {
                AppLog.e("RAW：LibRaw 解码异常 ${t.message}")
                null
            } finally {
                runCatching { RawDecoderNative.nativeClose() }
            }
        }
    }

    /**
     * 从 Uri 流式交由 LibRaw 解码（`file://` 零拷贝直读；`content://` 用 64KB 缓冲流式落盘至临时文件，零整文件进 Java 堆）。
     */
    fun decodeUriViaLibRaw(
        context: Context,
        uri: Uri,
        budgetBytes: Long,
        halfSize: Boolean = false
    ): Result? {
        if (!RawDecoderNative.ensureLoaded()) return null
        if (uri.scheme == "file" && !uri.path.isNullOrBlank()) {
            val direct = File(uri.path!!)
            if (direct.isFile && direct.canRead()) {
                return decodeFileViaLibRaw(direct, budgetBytes, halfSize)
            }
        }
        val tmp = runCatching { File.createTempFile("raw_stream_", ".dng", context.cacheDir) }.getOrNull()
            ?: return null
        return try {
            val copied = UriIo.openForRead(context, uri)?.use { input ->
                FileOutputStream(tmp).use { out ->
                    val buf = ByteArray(64 * 1024)
                    var total = 0L
                    while (true) {
                        val n = input.read(buf)
                        if (n <= 0) break
                        out.write(buf, 0, n)
                        total += n
                    }
                    total > 64L
                }
            } ?: false
            if (!copied) null else decodeFileViaLibRaw(tmp, budgetBytes, halfSize)
        } catch (t: Throwable) {
            AppLog.e("RAW：LibRaw 流式拷贝失败 ${t.message}")
            null
        } finally {
            runCatching { tmp.delete() }
        }
    }

    /**
     * 走 `librawjni.so` 解码原始传感器数据（`arm64-v8a` / `x86_64`）。
     * 全程使用唯一临时文件与 `nativeLock` 互斥，C++ 原生堆直接写入 Bitmap，杜绝 50MP OOM。
     */
    fun decodeViaLibRaw(
        bytes: ByteArray,
        budgetBytes: Long,
        cacheDir: File,
        halfSize: Boolean = false
    ): Result? {
        if (!RawDecoderNative.ensureLoaded()) return null
        val tmp = File.createTempFile("raw_", ".raw", cacheDir)
        return try {
            tmp.writeBytes(bytes)
            decodeFileViaLibRaw(tmp, budgetBytes, halfSize)
        } catch (t: Throwable) {
            AppLog.e("RAW：LibRaw 解码异常 ${t.message}")
            null
        } finally {
            runCatching { tmp.delete() }
        }
    }

    internal fun minPreviewBytesForEdge(minLongEdge: Int): Int =
        if (minLongEdge >= 1024) 32 * 1024 else 4 * 1024

    /**
     * 扫描字节数组中的全部完整内嵌 JPEG（按 JPEG 标记段精准跳过 APP1 等结构，不被嵌套缩略图的 FFD9 截断）。
     */
    internal fun findEmbeddedJpegRanges(bytes: ByteArray): List<IntRange> {
        if (bytes.size < 64) return emptyList()
        val result = ArrayList<IntRange>(4)
        var i = 0
        val limit = minOf(bytes.size - 4, 96 * 1024 * 1024)
        while (i < limit) {
            if ((bytes[i].toInt() and 0xFF) == 0xFF &&
                (bytes[i + 1].toInt() and 0xFF) == 0xD8 &&
                (bytes[i + 2].toInt() and 0xFF) == 0xFF
            ) {
                val end = findJpegEnd(bytes, i)
                if (end > i) {
                    result.add(i until end)
                    i = end
                    continue
                }
            }
            i++
        }
        return result
    }

    /**
     * 精确的 JPEG 标记段步进器：
     * 1. 对 APP0..APP15/DQT/DHT/SOF/COM 等定长段直接按 2 字节大端长度跳过（彻底跳过 APP1 内嵌 EXIF 缩略图的 `FF D8 ... FF D9`）；
     * 2. 进入 SOS (`FF DA`) 熵编码流后，跳过字节填充 `FF 00` 与重启标记 `FF D0..D7`，直到真正的 `FF D9` EOI；
     * 3. 返回 EOI 之后的结束索引（`start until end` 即完整 JPEG）；非法结构返回 `-1`。
     */
    internal fun findJpegEnd(bytes: ByteArray, start: Int): Int {
        if (start < 0 || start + 3 >= bytes.size) return -1
        if ((bytes[start].toInt() and 0xFF) != 0xFF ||
            (bytes[start + 1].toInt() and 0xFF) != 0xD8 ||
            (bytes[start + 2].toInt() and 0xFF) != 0xFF
        ) {
            return -1
        }
        var pos = start + 2
        while (pos < bytes.size - 1) {
            if ((bytes[pos].toInt() and 0xFF) != 0xFF) return -1
            while (pos < bytes.size && (bytes[pos].toInt() and 0xFF) == 0xFF) pos++
            if (pos >= bytes.size) return -1
            val marker = bytes[pos].toInt() and 0xFF
            pos++
            when {
                marker == 0xD9 -> return pos
                marker == 0x00 || marker == 0xD8 -> return -1
                marker == 0x01 || marker in 0xD0..0xD7 -> Unit
                marker == 0xDA -> {
                    if (pos + 2 > bytes.size) return -1
                    val sosLen = ((bytes[pos].toInt() and 0xFF) shl 8) or (bytes[pos + 1].toInt() and 0xFF)
                    if (sosLen < 2 || pos + sosLen > bytes.size) return -1
                    pos += sosLen
                    var resumedMarker = false
                    while (pos < bytes.size - 1) {
                        val b = bytes[pos].toInt() and 0xFF
                        if (b != 0xFF) {
                            pos++
                            continue
                        }
                        var next = pos + 1
                        while (next < bytes.size && (bytes[next].toInt() and 0xFF) == 0xFF) next++
                        if (next >= bytes.size) return -1
                        val m2 = bytes[next].toInt() and 0xFF
                        when {
                            m2 == 0x00 || m2 in 0xD0..0xD7 -> pos = next + 1
                            m2 == 0xD9 -> return next + 1
                            else -> {
                                // 渐进 JPEG 可能有后续 SOS / DNL 等段：回到该标记的 FF 继续段循环
                                pos = next - 1
                                resumedMarker = true
                                break
                            }
                        }
                    }
                    if (!resumedMarker) return -1
                }
                else -> {
                    if (pos + 2 > bytes.size) return -1
                    val segLen = ((bytes[pos].toInt() and 0xFF) shl 8) or (bytes[pos + 1].toInt() and 0xFF)
                    if (segLen < 2 || pos + segLen > bytes.size) return -1
                    pos += segLen
                }
            }
        }
        return -1
    }

    private fun readOrientationWithFallback(bytes: ByteArray, jpegStart: Int, jpegLen: Int): Int {
        val inner = runCatching {
            ExifInterface(ByteArrayInputStream(bytes, jpegStart, jpegLen))
                .getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_UNDEFINED)
        }.getOrDefault(ExifInterface.ORIENTATION_UNDEFINED)
        if (inner != ExifInterface.ORIENTATION_UNDEFINED && inner != ExifInterface.ORIENTATION_NORMAL) {
            return inner
        }
        val outer = runCatching {
            ExifInterface(ByteArrayInputStream(bytes))
                .getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)
        }.getOrDefault(ExifInterface.ORIENTATION_NORMAL)
        return if (outer != ExifInterface.ORIENTATION_UNDEFINED) outer else ExifInterface.ORIENTATION_NORMAL
    }

    internal fun orientBitmap(raw: Bitmap, orientation: Int): Bitmap {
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
}
