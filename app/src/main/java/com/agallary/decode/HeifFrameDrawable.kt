package com.agallary.decode

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.drawable.Animatable
import android.graphics.drawable.Drawable
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import com.agallary.util.AppLog

/**
 * HEIF/HEIC 图像序列的**兜底播放器**。
 *
 * 首选路径是系统 `ImageDecoder.decodeDrawable`（Android 11+ 才返回 AnimatedImageDrawable）。
 * 但实测部分 ROM（HyperOS / 某些裁剪过 HeifDecoder 的机型）对 HEIF 序列会：
 * ① 直接抛 "Failed to create image decoder"，或 ② 只返回 BitmapDrawable（首帧）。
 * 这两种情况下都拿不到动画，这里用 `MediaMetadataRetriever.getFrameAtIndex` 逐帧取图自己播。
 *
 * 代价：MediaMetadataRetriever 不给帧时长和循环次数，只能按固定间隔（默认 8fps）播放。
 */
class HeifFrameDrawable private constructor(
    private val retriever: MediaMetadataRetriever,
    private val frameWidth: Int,
    private val frameHeight: Int
) : Drawable(), Animatable, Runnable, ReleasableDrawable {

    private val main = Handler(Looper.getMainLooper())
    private val thread = HandlerThread("heif-sequence").apply { start() }
    private val worker = Handler(thread.looper)
    private val paint = Paint(Paint.FILTER_BITMAP_FLAG or Paint.DITHER_FLAG)
    private val srcRect = Rect()
    private val dstRect = Rect()

    private var index = 0
    private var running = false
    private var released = false
    private var loading = false
    private var current: Bitmap? = null

    /** 帧间隔：HEIF 序列一般 10~30fps，取 125ms 折中，既不卡也不至于太快 */
    private val intervalMs = 125L

    override fun getIntrinsicWidth(): Int = frameWidth
    override fun getIntrinsicHeight(): Int = frameHeight

    override fun draw(canvas: Canvas) {
        val bmp = current ?: return
        val b = bounds
        if (b.isEmpty) return
        val scale = minOf(b.width().toFloat() / bmp.width, b.height().toFloat() / bmp.height)
        val w = (bmp.width * scale).toInt().coerceAtLeast(1)
        val h = (bmp.height * scale).toInt().coerceAtLeast(1)
        val left = b.left + (b.width() - w) / 2
        val top = b.top + (b.height() - h) / 2
        srcRect.set(0, 0, bmp.width, bmp.height)
        dstRect.set(left, top, left + w, top + h)
        canvas.drawBitmap(bmp, srcRect, dstRect, paint)
    }

    override fun setAlpha(alpha: Int) {
        paint.alpha = alpha
        invalidateSelf()
    }

    override fun setColorFilter(colorFilter: ColorFilter?) {
        paint.colorFilter = colorFilter
        invalidateSelf()
    }

    @Deprecated("Deprecated in Java")
    override fun getOpacity(): Int = PixelFormat.TRANSLUCENT

    override fun isRunning(): Boolean = running

    override fun start() {
        if (released || running) return
        running = true
        AppLog.i("HEIF 序列：开始播放（$frameWidth×$frameHeight，兜底通道）")
        if (current == null) loadNext() else main.postDelayed(this, intervalMs)
    }

    override fun stop() {
        running = false
        main.removeCallbacks(this)
        worker.removeCallbacksAndMessages(null)
        loading = false
    }

    override fun run() {
        if (running && !released) loadNext()
    }

    private fun loadNext() {
        if (loading || released) return
        loading = true
        val want = index
        worker.post {
            val bmp = runCatching { retriever.getFrameAtIndex(want) }.getOrNull()
            main.post {
                loading = false
                if (released) {
                    bmp?.recycle()
                    return@post
                }
                if (bmp == null) {
                    // 越界 = 一轮播完，回到第一帧
                    index = 0
                    if (running) main.postDelayed(this, intervalMs)
                } else {
                    val old = current
                    current = bmp
                    index = want + 1
                    invalidateSelf()
                    if (old != null && old !== bmp) main.postDelayed({ if (!old.isRecycled) old.recycle() }, 500)
                    if (running) main.postDelayed(this, intervalMs)
                }
            }
        }
    }

    override fun release() {
        if (released) return
        released = true
        stop()
        current = null
        runCatching { retriever.release() }
        thread.quitSafely()
    }

    companion object {
        /**
         * 判断这个 HEIF 是不是图像序列，是的话返回可播放的 Drawable。
         *
         * @return null 表示不是序列，或本机 MediaMetadataRetriever 也读不了
         */
        fun open(context: Context, uri: Uri, budgetBytes: Long): AnimatedDecoders.Result? {
            val retriever = MediaMetadataRetriever()
            try {
                retriever.setDataSource(context, uri)
                // 取第 0、1 帧判断是不是序列（MediaMetadataRetriever 没有"帧数"接口）
                val first = runCatching { retriever.getFrameAtIndex(0) }.getOrNull()
                val second = runCatching { retriever.getFrameAtIndex(1) }.getOrNull()
                if (first == null || second == null) {
                    runCatching { retriever.release() }
                    return null
                }
                val w = first.width
                val h = first.height
                if (w <= 0 || h <= 0 || w.toLong() * h * 4 > budgetBytes) {
                    runCatching { retriever.release() }
                    return null
                }
                AppLog.i("HEIF 序列：识别成功 ${w}×$h（MediaMetadataRetriever 兜底）")
                return AnimatedDecoders.Result(
                    drawable = HeifFrameDrawable(retriever, w, h),
                    animated = true,
                    width = w,
                    height = h,
                    frames = 0
                )
            } catch (t: Throwable) {
                AppLog.w("HEIF 序列兜底失败：${t.message}")
                runCatching { retriever.release() }
                return null
            }
        }
    }
}
