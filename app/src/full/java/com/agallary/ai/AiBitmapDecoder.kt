package com.agallary.ai

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.ColorSpace
import android.graphics.ImageDecoder
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.drawable.Drawable
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import com.agallary.data.MediaItem
import com.agallary.decode.AvifDecoder
import com.agallary.decode.ImageRouter
import com.agallary.format.FormatSniffer
import com.agallary.format.ImageFormat
import com.agallary.model.DecodeStrategy
import com.agallary.util.AppLog
import com.agallary.util.ThumbPyrStore
import com.agallary.util.UriIo
import java.io.File
import java.nio.ByteBuffer
import kotlin.math.max
import kotlin.math.min

/**
 * 端侧 AI 2.4.1 全格式高清/防 OOM 位图解码器：
 *
 * 1. **场景批量分析通道 (`decodeForScene`, 目标长边 512px)**：
 *    - 优先读取 `ThumbPyrStore` 的 **512px 清晰档**（绝不用模糊的 96px/128px 档位！仅接受最短边 ≥ 224 或长边 ≥ 320 的清晰缓存）；
 *    - 缓存未命中或仅有小档位时，直接从原图按长边 ≤ 512px 安全降采样解码，确保喂给 MobileCLIP2-S0 (256×256) 与 UltraFace (320×240) 的画面始终清晰锐利且零 OOM。
 * 2. **高精度 OCR 通道 (`decodeForOcr`, 目标长边 2048px)**：
 *    - 完整支持 Agallary 全格式（JPG/PNG/WebP/HEIC/AVIF/JXL/JXR/RAW/TIFF/SVG/HDR 色调映射/动图静态帧/实况主帧），
 *      保留 2048px 清晰度让小号中文/发票/密排截图无损检出。
 */
internal object AiBitmapDecoder {

    private const val MIN_ACCEPTABLE_THUMB_LONG_SIDE = 256
    private const val MIN_ACCEPTABLE_THUMB_SHORT_SIDE = 160
    private const val HEADER_PEEK_BYTES = 16 * 1024

    private val sharedRouter: ImageRouter by lazy { ImageRouter(AvifDecoder()) }
    private val tlHeaderBuf = ThreadLocal.withInitial { ByteArray(HEADER_PEEK_BYTES) }
    private val tlCopyPaint = ThreadLocal.withInitial { Paint(Paint.FILTER_BITMAP_FLAG) }
    private val tlSrcRect = ThreadLocal.withInitial { Rect() }
    private val tlDstRect = ThreadLocal.withInitial { Rect() }

    data class DecodedForAi(
        val bitmap: Bitmap,
        val formatLabel: String,
        val fromThumbCache: Boolean = false
    )

    /**
     * 批量场景分析专用：优先 O(1) 索引跳过缺失缩略图并复用 `ThumbPyrStore` 512/256px 清晰档，
     * 拒绝低清 96/128px 糊图；未命中时按 `maxSidePx`（默认 384px，严格覆盖 256×256 CLIP 与 320×240 UltraFace）高效降采样解码原图。
     */
    suspend fun decodeForScene(
        context: Context,
        item: MediaItem,
        maxSidePx: Int = 384,
        v3KeyIndex: ThumbPyrStore.V3KeyIndex? = null
    ): DecodedForAi? {
        val canHitPyr = v3KeyIndex == null || (!v3KeyIndex.isEmpty && mayExistInV3Index(v3KeyIndex, item))
        if (canHitPyr) {
            val cached = readCrispThumbFromPyr(context, item)
            if (cached != null) {
                val usable = ensureSoftwareReadable(cached, maxSidePx.coerceAtLeast(512))
                if (usable != null) {
                    return DecodedForAi(bitmap = usable, formatLabel = "THUMB_PYR", fromThumbCache = true)
                }
            }
        }
        return decodeFullFormat(
            context = context,
            uri = item.uri,
            localPath = item.path.takeIf { it.isNotBlank() },
            maxSidePx = maxSidePx
        )
    }

    /** OCR 专用：全格式高清解码（长边 ≤ 2048px，HDR 自动色调映射，动图/实况自动取静态主帧） */
    suspend fun decodeForOcr(
        context: Context,
        uri: Uri,
        localPath: String? = null,
        maxSidePx: Int = 2048
    ): DecodedForAi? = decodeFullFormat(context, uri, localPath, maxSidePx)

    private fun mayExistInV3Index(index: ThumbPyrStore.V3KeyIndex, item: MediaItem): Boolean {
        val vol = item.volume
        val id = item.id
        val mtime = item.dateModified
        if (index.containsMediaKey("v3:$vol:$id:$mtime")) return true
        val aliasVol = when (vol) {
            "external_primary" -> "external"
            "external" -> "external_primary"
            else -> null
        }
        if (aliasVol != null && index.containsMediaKey("v3:$aliasVol:$id:$mtime")) return true
        if (vol == "local") {
            if (item.dateTaken > 0L && index.containsMediaKey("v3:local:$id:${item.dateTaken}")) return true
            if (mtime > 10_000_000_000L && index.containsMediaKey("v3:local:$id:${mtime / 1000L}")) return true
            if (mtime in 1L..10_000_000_000L && index.containsMediaKey("v3:local:$id:${mtime * 1000L}")) return true
        } else if (mtime > 10_000_000_000L) {
            if (index.containsMediaKey("v3:$vol:$id:${mtime / 1000L}")) return true
        }
        return false
    }

    private fun readCrispThumbFromPyr(context: Context, item: MediaItem): Bitmap? {
        fun acceptOrRecycle(bmp: Bitmap?): Bitmap? {
            if (bmp == null) return null
            val longest = max(bmp.width, bmp.height)
            val shortest = min(bmp.width, bmp.height)
            if (longest >= 320 || (longest >= MIN_ACCEPTABLE_THUMB_LONG_SIDE && shortest >= MIN_ACCEPTABLE_THUMB_SHORT_SIDE)) {
                return bmp
            }
            runCatching { bmp.recycle() }
            return null
        }

        // ThumbPrebuilder 固定写入 512 / 256 / 96 档：优先直读 512，未命中才查 256，省去无效 384 次级 stat
        for (tier in intArrayOf(512, 256)) {
            acceptOrRecycle(
                runCatching { ThumbPyrStore.readTierWithAliases(context, item, tier, allowLowerFallback = false) }.getOrNull()
            )?.let { return it }
        }
        return null
    }

    private suspend fun decodeFullFormat(
        context: Context,
        uri: Uri,
        localPath: String?,
        maxSidePx: Int
    ): DecodedForAi? {
        val file = resolveReadableFile(uri, localPath)

        // 读取前 16KB 探测真实文件头格式（不看扩展名，防 .jpg 实为 AVIF/HEIC）
        val header = peekHeader(context, uri, file)
        val format = if (header != null) FormatSniffer.detect(header) else ImageFormat.UNKNOWN

        // 快速路径 A：常见静态/HDR/动图（JPEG / PNG / WebP / HEIF / GIF / BMP）优先平台 ImageDecoder 直解降采样
        // 自动应用 EXIF 旋转 + UltraHDR/PQ/HLG→sRGB 色调映射 + 动图首帧
        if (format == ImageFormat.JPEG || format == ImageFormat.PNG ||
            format == ImageFormat.WEBP || format == ImageFormat.HEIF ||
            format == ImageFormat.GIF || format == ImageFormat.BMP
        ) {
            decodeWithImageDecoder(context, uri, file, maxSidePx)?.let { bmp ->
                val clean = ensureSoftwareReadable(bmp, maxSidePx)
                if (clean != null) {
                    return DecodedForAi(clean, format.label)
                }
            }
            decodeWithBitmapFactory(context, uri, file, maxSidePx)?.let { bmp ->
                val clean = ensureSoftwareReadable(bmp, maxSidePx)
                if (clean != null) {
                    return DecodedForAi(clean, format.label)
                }
            }
        }

        // 全格式路径 B：AVIF / JXL / JXR / RAW / TIFF / SVG / 特殊 HEIF / 兜底
        val payload = runCatching { UriIo.read(context, uri, localPath = localPath) }.getOrNull() ?: return null
        val bytes = payload.bytes
        val realFormat = FormatSniffer.detect(bytes)

        if (realFormat == ImageFormat.HEIF || realFormat == ImageFormat.JPEG ||
            realFormat == ImageFormat.PNG || realFormat == ImageFormat.WEBP
        ) {
            decodeBytesWithImageDecoder(bytes, maxSidePx)?.let { bmp ->
                val clean = ensureSoftwareReadable(bmp, maxSidePx)
                if (clean != null) return DecodedForAi(clean, realFormat.label)
            }
        }

        val outcome = runCatching {
            sharedRouter.decode(
                bytes = bytes,
                strategy = DecodeStrategy.AUTO,
                wideColor = false,
                fullResolution = false,
                cacheDir = context.cacheDir,
                maxSidePx = maxSidePx
            )
        }.onFailure {
            AppLog.w("[AI-Decode] ImageRouter failed for ${realFormat.label}: ${it.message}")
        }.getOrNull()

        outcome?.bitmap?.let { bmp ->
            val clean = ensureSoftwareReadable(bmp, maxSidePx)
            if (clean != null) return DecodedForAi(clean, realFormat.label)
        }
        outcome?.drawable?.let { drawable ->
            val bmp = rasterizeDrawableFrame(drawable, outcome.sourceWidth, outcome.sourceHeight, maxSidePx)
            if (bmp != null) return DecodedForAi(bmp, "${realFormat.label}-FRAME")
        }

        val boundsOpts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, boundsOpts)
        val sample = AiHeuristics.computeSafeSampleSize(boundsOpts.outWidth, boundsOpts.outHeight, maxSidePx)
        val decOpts = BitmapFactory.Options().apply {
            inSampleSize = sample
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }
        val fallback = runCatching { BitmapFactory.decodeByteArray(bytes, 0, bytes.size, decOpts) }.getOrNull()
        val clean = fallback?.let { ensureSoftwareReadable(it, maxSidePx) }
        return clean?.let { DecodedForAi(it, realFormat.label) }
    }

    private fun decodeWithImageDecoder(
        context: Context,
        uri: Uri,
        file: File?,
        maxSidePx: Int
    ): Bitmap? {
        if (file != null) {
            decodeImageSource(ImageDecoder.createSource(file), maxSidePx)?.let { return it }
        }
        return decodeImageSource(ImageDecoder.createSource(context.contentResolver, uri), maxSidePx)
    }

    private fun decodeImageSource(src: ImageDecoder.Source, maxSidePx: Int): Bitmap? {
        return runCatching {
            ImageDecoder.decodeBitmap(src) { decoder, info, _ ->
                decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                decoder.memorySizePolicy = ImageDecoder.MEMORY_POLICY_LOW_RAM
                decoder.isMutableRequired = false
                runCatching { decoder.setTargetColorSpace(ColorSpace.get(ColorSpace.Named.SRGB)) }
                val w = info.size.width
                val h = info.size.height
                if (w > 0 && h > 0 && max(w, h) > maxSidePx) {
                    val (tw, th) = AiHeuristics.computeScaledSize(w, h, maxSidePx)
                    decoder.setTargetSize(tw, th)
                }
            }
        }.getOrNull()
    }

    private fun decodeBytesWithImageDecoder(bytes: ByteArray, maxSidePx: Int): Bitmap? {
        return runCatching {
            val src = ImageDecoder.createSource(ByteBuffer.wrap(bytes))
            ImageDecoder.decodeBitmap(src) { decoder, info, _ ->
                decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                decoder.memorySizePolicy = ImageDecoder.MEMORY_POLICY_LOW_RAM
                runCatching { decoder.setTargetColorSpace(ColorSpace.get(ColorSpace.Named.SRGB)) }
                val w = info.size.width
                val h = info.size.height
                if (w > 0 && h > 0 && max(w, h) > maxSidePx) {
                    val (tw, th) = AiHeuristics.computeScaledSize(w, h, maxSidePx)
                    decoder.setTargetSize(tw, th)
                }
            }
        }.getOrNull()
    }

    private fun decodeWithBitmapFactory(
        context: Context,
        uri: Uri,
        file: File?,
        maxSidePx: Int
    ): Bitmap? {
        return runCatching {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            if (file != null) {
                BitmapFactory.decodeFile(file.path, bounds)
            } else {
                context.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
            }
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
            val opts = BitmapFactory.Options().apply {
                inSampleSize = AiHeuristics.computeSafeSampleSize(bounds.outWidth, bounds.outHeight, maxSidePx)
                inPreferredConfig = Bitmap.Config.ARGB_8888
            }
            if (file != null) {
                BitmapFactory.decodeFile(file.path, opts)
            } else {
                context.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, opts) }
            }
        }.getOrNull()
    }

    private fun rasterizeDrawableFrame(
        drawable: Drawable,
        srcW: Int,
        srcH: Int,
        maxSidePx: Int
    ): Bitmap? {
        val rawW = if (srcW > 0) srcW else drawable.intrinsicWidth.coerceAtLeast(1)
        val rawH = if (srcH > 0) srcH else drawable.intrinsicHeight.coerceAtLeast(1)
        val (tw, th) = AiHeuristics.computeScaledSize(rawW, rawH, maxSidePx)
        return runCatching {
            val bmp = Bitmap.createBitmap(tw, th, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(bmp)
            drawable.setBounds(0, 0, tw, th)
            drawable.draw(canvas)
            bmp
        }.getOrNull()
    }

    private fun ensureSoftwareReadable(src: Bitmap, maxSidePx: Int): Bitmap? {
        if (src.isRecycled || src.width <= 0 || src.height <= 0) return null
        val isHardware = src.config == Bitmap.Config.HARDWARE
        val isF16 = Build.VERSION.SDK_INT >= 26 && src.config == Bitmap.Config.RGBA_F16
        val needsResize = max(src.width, src.height) > maxSidePx

        if (!isHardware && !isF16 && !needsResize &&
            (src.config == Bitmap.Config.ARGB_8888 || src.config == Bitmap.Config.RGB_565)
        ) {
            return src
        }

        val (tw, th) = AiHeuristics.computeScaledSize(src.width, src.height, maxSidePx)
        return try {
            val out = Bitmap.createBitmap(tw, th, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(out)
            val srcRect = tlSrcRect.get()!!.apply { set(0, 0, src.width, src.height) }
            val dstRect = tlDstRect.get()!!.apply { set(0, 0, tw, th) }
            val paint = tlCopyPaint.get()!!
            val drawSrc = if (isHardware) {
                src.copy(Bitmap.Config.ARGB_8888, false) ?: src
            } else {
                src
            }
            canvas.drawBitmap(drawSrc, srcRect, dstRect, paint)
            if (drawSrc !== src) drawSrc.recycle()
            if (out !== src) src.recycle()
            out
        } catch (t: Throwable) {
            AppLog.w("[AI-Decode] ensureSoftwareReadable failed: ${t.message}")
            runCatching { src.recycle() }
            null
        }
    }

    private fun resolveReadableFile(uri: Uri, localPath: String?): File? {
        val candidate = localPath?.takeIf { it.isNotBlank() }
            ?: (if (uri.scheme == "file") uri.path?.takeIf { it.isNotBlank() } else null)
            ?: return null
        val f = File(candidate)
        return if (f.isFile && f.canRead()) f else null
    }

    private fun peekHeader(context: Context, uri: Uri, file: File?): ByteArray? {
        return runCatching {
            val buf = tlHeaderBuf.get()!!
            val read = if (file != null) {
                file.inputStream().use { it.read(buf) }
            } else {
                context.contentResolver.openInputStream(uri)?.use { it.read(buf) } ?: -1
            }
            if (read <= 0) null else if (read == buf.size) buf else buf.copyOf(read)
        }.getOrNull()
    }
}
