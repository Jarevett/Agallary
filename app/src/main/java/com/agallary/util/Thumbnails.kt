package com.agallary.util

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageDecoder
import android.media.MediaMetadataRetriever
import android.os.Build
import android.os.CancellationSignal
import android.os.SystemClock
import android.graphics.drawable.BitmapDrawable
import android.net.Uri
import android.provider.MediaStore
import android.util.Size
import coil.ImageLoader
import coil.decode.DataSource
import coil.fetch.DrawableResult
import coil.fetch.FetchResult
import coil.fetch.Fetcher
import coil.request.Options
import coil.size.pxOrElse
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.job
import java.util.concurrent.atomic.AtomicInteger
import kotlin.coroutines.coroutineContext
import kotlin.math.max

/**
 * Coil 的 MediaStore 缩略图通道。
 *
 * 三级策略：
 * 1. `loadThumbnail`：走系统缩略图缓存（图片和视频封面都支持），只返回目标尺寸，最快；
 *    前提是传 images/media 或 video/media 的 Uri（见 MediaItem.thumbUri），files 的 Uri 拿不到系统缓存；
 * 2. 系统缩略图失败时（实测部分 ROM 的 MediaProvider 会报
 *    `Failed to create image decoder ... unimplemented`），自己用 BitmapFactory 采样解码；
 * 3. 都失败才返回 null。
 *
 * 第 2 步是必须的：Coil 选定了 Fetcher 后不会再换下一个，
 * 直接返回 null 的后果是整片网格全白 —— 这不是"降级"，是"不可用"。
 *
 * 取消：格子滑出屏幕后 Coil 会取消协程。各级解码都是阻塞调用，
 * 所以每级之前检查一次取消，并把 CancellationSignal 传给 loadThumbnail，让系统侧也能中止。
 */
class ThumbnailFetcher(
    private val context: Context,
    private val uri: Uri,
    private val options: Options,
    /** 后续持久缓存要用（磁盘缓存/键），先保留引用 */
    @Suppress("unused") private val imageLoader: ImageLoader
) : Fetcher {

    /** 请求尺寸归到固定档位：同一张图在 3/4/5 列之间切换时能命中同一份缓存 */
    private val targetPx = bucket(options.size.width.pxOrElse { 512 }, options.size.height.pxOrElse { 512 })

    private val mime: String by lazy { runCatching { context.contentResolver.getType(uri) }.getOrNull() ?: "" }

    override suspend fun fetch(): FetchResult? {
        val started = SystemClock.elapsedRealtime()
        val signal = CancellationSignal()
        val handle = coroutineContext.job.invokeOnCompletion { if (it != null) signal.cancel() }
        var tier = "system"
        val bitmap = try {
            systemThumbnail(signal) ?: run {
                coroutineContext.ensureActive()
                if (isVideoUri()) {
                    // 视频：platformDecode/sampledDecode 对 mp4 必然失败，还要白开两三次文件，直接抽帧
                    tier = "videoFrame"; videoFrame()
                } else {
                    tier = "platform"
                    platformDecode() ?: run {
                        coroutineContext.ensureActive()
                        tier = "sampled"; sampledDecode()
                    } ?: run {
                        coroutineContext.ensureActive()
                        tier = "videoFrame"; videoFrame()
                    }
                }
            }
        } finally {
            handle.dispose()
        }
        if (bitmap == null) {
            coroutineContext.ensureActive()
            AppLog.w("[Thumb] 缩略图失败：$uri")
            return null
        }
        // 在 IO 线程上预先准备绘制（触发异步纹理上传），避免首帧上屏时卡在 RenderThread
        bitmap.prepareToDraw()
        if (AppLog.verbose && sampleCounter.incrementAndGet() % 20 == 0) {
            AppLog.d(
                "[Thumb] tier=$tier mime=$mime cfg=${bitmap.config} ${bitmap.width}x${bitmap.height} " +
                    "reqPx=$targetPx took=${SystemClock.elapsedRealtime() - started}ms cancelled=${signal.isCanceled} uri=$uri"
            )
        }
        return DrawableResult(
            drawable = BitmapDrawable(context.resources, bitmap),
            isSampled = true,
            dataSource = DataSource.DISK
        )
    }

    private fun isVideoUri(): Boolean =
        uri.pathSegments.contains("video") || mime.startsWith("video/")

    private fun systemThumbnail(signal: CancellationSignal): Bitmap? = runCatching {
        context.contentResolver.loadThumbnail(uri, Size(targetPx, targetPx), signal)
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
            return ThumbnailFetcher(context, data, options, imageLoader)
        }
    }

    companion object {
        private val BUCKETS = intArrayOf(192, 256, 384, 512)
        private val sampleCounter = AtomicInteger(0)

        /** 取不小于请求边长的最小档位；超过 512 也只给 512（缩略图不需要更大） */
        fun bucket(w: Int, h: Int): Int {
            val need = max(w, h).coerceAtLeast(1)
            return BUCKETS.firstOrNull { it >= need } ?: BUCKETS.last()
        }

        /**
         * 一次性探针：同一个 id 分别用 files Uri 和 images Uri 取系统缩略图的耗时。
         * 只在 debug 包启动后跑一次，用来确认"换集合 Uri"到底省了多少。
         */
        fun probeOnce(context: Context, filesUri: Uri, imagesUri: Uri) {
            if (!AppLog.verbose) return
            fun time(u: Uri): String {
                val t0 = SystemClock.elapsedRealtime()
                val ok = runCatching { context.contentResolver.loadThumbnail(u, Size(384, 384), null) }.isSuccess
                return "${SystemClock.elapsedRealtime() - t0}ms${if (ok) "" else "(fail)"}"
            }
            // 粗测，只跑一次：先 images 后 files（先跑的一方可能吃到冷缓存，结论看量级即可）
            val i1 = time(imagesUri); val f1 = time(filesUri)
            AppLog.d("[Thumb] probe files=$f1 images=$i1 (files=$filesUri images=$imagesUri)")
        }
    }
}
