package com.agallary.util

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageDecoder
import android.media.MediaMetadataRetriever
import android.os.Build
import android.graphics.drawable.BitmapDrawable
import android.net.Uri
import android.util.Size
import coil.ImageLoader
import coil.decode.DataSource
import coil.fetch.DrawableResult
import coil.fetch.FetchResult
import coil.fetch.Fetcher
import coil.request.Options
import kotlin.math.max

/**
 * Coil 的 MediaStore 缩略图通道。
 *
 * 三级策略：
 * 1. `loadThumbnail`：走系统缩略图缓存（图片和视频封面都支持），只返回目标尺寸，最快；
 * 2. 系统缩略图失败时（实测部分 ROM 的 MediaProvider 会报
 *    `Failed to create image decoder ... unimplemented`），自己用 BitmapFactory 采样解码；
 * 3. 都失败才返回 null。
 *
 * 第 2 步是必须的：Coil 选定了 Fetcher 后不会再换下一个，
 * 直接返回 null 的后果是整片网格全白 —— 这不是"降级"，是"不可用"。
 */
class ThumbnailFetcher(
    private val context: Context,
    private val uri: Uri,
    private val options: Options
) : Fetcher {

    private val targetPx = 512

    override suspend fun fetch(): FetchResult? {
        val bitmap = systemThumbnail() ?: platformDecode() ?: sampledDecode() ?: videoFrame()
        if (bitmap == null) {
            AppLog.w("[Thumb] 缩略图失败：$uri")
            return null
        }
        return DrawableResult(
            drawable = BitmapDrawable(context.resources, bitmap),
            isSampled = true,
            dataSource = DataSource.DISK
        )
    }

    private fun systemThumbnail(): Bitmap? = runCatching {
        context.contentResolver.loadThumbnail(uri, Size(targetPx, targetPx), null)
    }.getOrNull()

    /**
     * 平台 ImageDecoder 通道（API 28+），支持 AVIF / HEIF 等 BitmapFactory 认不出的格式。
     * 关键是 setTargetSampleSize：真机上大量 8192×6144 的 AVIF，直接解码会吃掉几百 MB 内存，
     * 缩略图只需要 512px，必须让解码器自己降采样。
     */
    private fun platformDecode(): Bitmap? = runCatching {
        if (Build.VERSION.SDK_INT < 28) return null
        val source = ImageDecoder.createSource(context.contentResolver, uri)
        ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
            var scale = 1
            while (info.size.width / (scale * 2) >= targetPx && info.size.height / (scale * 2) >= targetPx) {
                scale *= 2
            }
            if (scale > 1) decoder.setTargetSampleSize(scale)
            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            decoder.isMutableRequired = false
        }
    }.getOrNull()

    /** 视频封面：某些 ROM 的 loadThumbnail 对视频会失败，用 MediaMetadataRetriever 兜底 */
    private fun videoFrame(): Bitmap? = runCatching {
        val mime = context.contentResolver.getType(uri) ?: return null
        if (!mime.startsWith("video/")) return null
        val mmr = MediaMetadataRetriever()
        try {
            mmr.setDataSource(context, uri)
            val frame = mmr.getFrameAtTime(0, MediaMetadataRetriever.OPTION_CLOSEST_SYNC) ?: return null
            val maxSide = max(frame.width, frame.height)
            if (maxSide <= targetPx) frame
            else {
                val ratio = targetPx.toFloat() / maxSide
                Bitmap.createScaledBitmap(
                    frame,
                    (frame.width * ratio).toInt().coerceAtLeast(1),
                    (frame.height * ratio).toInt().coerceAtLeast(1),
                    true
                )
            }
        } finally {
            runCatching { mmr.release() }
        }
    }.getOrNull()

    private fun sampledDecode(): Bitmap? = runCatching {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        context.contentResolver.openInputStream(uri)?.use {
            BitmapFactory.decodeStream(it, null, bounds)
        }
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        var sample = 1
        while (bounds.outWidth / (sample * 2) >= targetPx && bounds.outHeight / (sample * 2) >= targetPx) {
            sample *= 2
        }
        val opts = BitmapFactory.Options().apply {
            inSampleSize = max(1, sample)
            inPreferredConfig = Bitmap.Config.RGB_565
        }
        context.contentResolver.openInputStream(uri)?.use {
            BitmapFactory.decodeStream(it, null, opts)
        }
    }.getOrNull()

    class Factory(private val context: Context) : Fetcher.Factory<Uri> {
        override fun create(data: Uri, options: Options, imageLoader: ImageLoader): Fetcher? {
            if (data.scheme != "content") return null
            return ThumbnailFetcher(context, data, options)
        }
    }
}
