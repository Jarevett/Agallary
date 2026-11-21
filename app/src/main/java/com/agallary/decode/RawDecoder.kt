package com.agallary.decode

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import com.agallary.util.AppLog
import java.io.File

/**
 * RAW（CR2/NEF/ARW/DNG/RAF/ORF/RW2…）软解，走 LibRaw。
 *
 * 为什么先用 libraw 内嵌的**预览图**再退回全解：
 * RAW 全解一张 6000×4000 要 2~5 秒、占几百 MB；而相机在 RAW 里通常嵌了一张全尺寸 JPEG 预览，
 * 直接取它既快又准（色彩是相机自己调的）。只有预览缺失（部分 DNG）才真的跑 demosaic。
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

    fun isAvailable(): Boolean = RawDecoderNative.ensureLoaded()

    /**
     * @param bytes 原始文件字节（RAW 通常 20~80MB，这里会落一份临时文件给 LibRaw）
     */
    fun decode(bytes: ByteArray, budgetBytes: Long, cacheDir: File): Result? {
        if (!RawDecoderNative.ensureLoaded()) return null
        val tmp = File(cacheDir, "raw_${System.currentTimeMillis()}.dng")
        return try {
            tmp.writeBytes(bytes)
            val opened = RawDecoderNative.nativeOpen(tmp.absolutePath)
            if (opened != 0) {
                AppLog.w("RAW：LibRaw 打不开（code=$opened），可能不是 RAW 或格式不受支持")
                return null
            }
            val w = RawDecoderNative.nativeWidth()
            val h = RawDecoderNative.nativeHeight()
            val model = RawDecoderNative.nativeCameraModel()
            AppLog.i("RAW：${w}×$h 相机=$model 位深=${RawDecoderNative.nativeBitsPerSample()}")

            // 先取内嵌预览（快路径）
            val preview = runCatching {
                val exif = android.media.ExifInterface(tmp.absolutePath)
                null
            }
            // LibRaw 的预览通过缩略图接口拿，这里用 BitmapFactory 扫内嵌 JPEG 更直接
            val embedded = extractEmbeddedJpeg(bytes)
            if (embedded != null) {
                val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeByteArray(embedded, 0, embedded.size, opts)
                if (opts.outWidth >= 1024) {
                    val bmp = BitmapFactory.decodeByteArray(embedded, 0, embedded.size, BitmapFactory.Options())
                    if (bmp != null) {
                        AppLog.i("RAW：命中内嵌预览 ${bmp.width}×${bmp.height}")
                        return Result(bmp, w, h, model, "RAW：内嵌预览（LibRaw 识别）", false)
                    }
                }
            }

            // 全解（half_size，出 8bit RGB）
            val outW = (w + 1) / 2
            val outH = (h + 1) / 2
            val need = outW.toLong() * outH * 3
            if (need > budgetBytes) {
                AppLog.w("RAW：全解需要 ${need / 1024 / 1024}MB，超出预算，放弃")
                return null
            }
            val rgb = ByteArray(need.toInt())
            val wh = IntArray(2)
            val code = RawDecoderNative.nativeDecodeToRgb(rgb, wh)
            if (code < 0) {
                AppLog.e("RAW：解码失败 code=$code")
                return null
            }
            val dw = wh[0].coerceAtLeast(1)
            val dh = wh[1].coerceAtLeast(1)
            val pixels = IntArray(dw * dh)
            var p = 0
            for (i in 0 until dw * dh) {
                val r = rgb[p].toInt() and 0xFF
                val g = rgb[p + 1].toInt() and 0xFF
                val b = rgb[p + 2].toInt() and 0xFF
                pixels[i] = (0xFF shl 24) or (r shl 16) or (g shl 8) or b
                p += 3
            }
            val bmp = Bitmap.createBitmap(pixels, dw, dh, Bitmap.Config.ARGB_8888)
            AppLog.i("RAW：全解 $dw×$dh（half_size）完成")
            Result(bmp, w, h, model, "RAW：LibRaw 全解（half_size）", dw != w)
        } catch (t: Throwable) {
            AppLog.e("RAW：解码异常 ${t.message}")
            null
        } finally {
            runCatching { RawDecoderNative.nativeClose() }
            runCatching { tmp.delete() }
        }
    }

    /**
     * 从 RAW 里扫出内嵌的 JPEG（SOI…EOI），挑最大的一块当预览。
     * 相机把预览放在 maker note 或 IFD 里，位置各家不同，扫字节最稳。
     */
    private fun extractEmbeddedJpeg(bytes: ByteArray): ByteArray? {
        var best: ByteArray? = null
        var i = 0
        val limit = minOf(bytes.size - 4, 48 * 1024 * 1024)
        while (i < limit) {
            if ((bytes[i].toInt() and 0xFF) == 0xFF && (bytes[i + 1].toInt() and 0xFF) == 0xD8 &&
                (bytes[i + 2].toInt() and 0xFF) == 0xFF
            ) {
                // 找对应的 EOI
                var j = i + 2
                while (j < bytes.size - 1) {
                    if ((bytes[j].toInt() and 0xFF) == 0xFF && (bytes[j + 1].toInt() and 0xFF) == 0xD9) {
                        val len = j + 2 - i
                        if (len > 50 * 1024 && (best == null || len > best!!.size)) {
                            best = bytes.copyOfRange(i, j + 2)
                        }
                        i = j + 2
                        break
                    }
                    j++
                }
                if (j >= bytes.size - 1) break
            } else {
                i++
            }
        }
        return best
    }
}
