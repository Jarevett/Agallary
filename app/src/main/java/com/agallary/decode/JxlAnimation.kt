package com.agallary.decode

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.drawable.Animatable
import android.graphics.drawable.Drawable
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import com.agallary.util.AppLog
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * 动画 JPEG XL：基于自建 16KB `libjxljni.so` 有状态会话，双缓冲逐帧解码（2.0.0 彻底移除 4KB `jxl-coder`）。
 */
class JxlFrameDrawable internal constructor(
    private val anim: JxlNativeDecoder.AnimSession,
    /** 实际解码尺寸（可能因预算而降采样，宽高比与原图一致） */
    private val frameWidth: Int,
    private val frameHeight: Int
) : Drawable(), Animatable, Runnable, AnimatedPlayable {

    private val main = Handler(Looper.getMainLooper())
    private val decodeThread = HandlerThread("jxl-anim").apply { start() }
    private val decodeHandler = Handler(decodeThread.looper)

    private val paint = Paint(Paint.FILTER_BITMAP_FLAG or Paint.DITHER_FLAG).apply { isAntiAlias = true }
    private val srcRect = Rect()
    private val dstRect = Rect()

    private val frameCount = anim.numberOfFrames.coerceAtLeast(1)

    /** jxl-coder：0 = 无限循环，1 = 播一遍，负数 = 不是动图 */
    private val loopCount = anim.loopsCount

    /** 外部强制循环（设置里的"动图循环播放"），优先于文件自带的循环次数 */
    override var forceLoop: Boolean = true
    override var onAnimationEnd: (() -> Unit)? = null

    private var frameIndex = 0
    private var displayedIndex = 0
    private var loopsPlayed = 0
    private var running = false
    @Volatile
    private var released = false
    private var decodeInFlight = false
    private var decodeSeq = 0
    private var showNextImmediately = false
    private var ended = false
    private var pendingEnd = false

    /** 当前显示帧（只在主线程读写） */
    private var displayBitmap: Bitmap? = null

    /** 提前解好的下一帧（只在主线程读写） */
    private var nextBitmap: Bitmap? = null

    private val endRunnable = Runnable {
        if (!running || released) return@Runnable
        if (forceLoop) {
            pendingEnd = false
            showNextImmediately = true
            requestFrame(frameIndex)
            return@Runnable
        }
        pendingEnd = false
        running = false
        ended = true
        AppLog.i("[Anim] JXL onAnimationEnd frames=$frameCount loopsPlayed=$loopsPlayed fileLoops=$loopCount")
        onAnimationEnd?.invoke()
    }

    override fun getIntrinsicWidth(): Int = frameWidth
    override fun getIntrinsicHeight(): Int = frameHeight

    override fun draw(canvas: Canvas) {
        val bmp = displayBitmap ?: return
        val bounds = bounds
        if (bounds.isEmpty) return
        // 等比居中：Drawable 的 bounds 由 Compose 按 intrinsic 尺寸算好，这里只做安全兜底
        val scale = minOf(bounds.width().toFloat() / bmp.width, bounds.height().toFloat() / bmp.height)
        val w = (bmp.width * scale).roundToInt()
        val h = (bmp.height * scale).roundToInt()
        val left = bounds.left + (bounds.width() - w) / 2
        val top = bounds.top + (bounds.height() - h) / 2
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
        if (released) return
        if (running && (displayBitmap != null || decodeInFlight || pendingEnd)) return
        if (ended) {
            ended = false
            loopsPlayed = 0
            frameIndex = 0
            nextBitmap?.let { if (!it.isRecycled) it.recycle() }
            nextBitmap = null
            showNextImmediately = true
        }
        if (frameIndex !in 0 until frameCount) frameIndex = 0
        running = true
        AppLog.i("[Anim] JXL start frames=$frameCount fileLoops=$loopCount forceLoop=$forceLoop")
        if (displayBitmap == null && nextBitmap == null) {
            requestFrame(frameIndex)
        } else if (showNextImmediately) {
            requestFrame(0)
        } else {
            // 暂停后恢复：从当前帧继续计时
            scheduleCurrent()
        }
    }

    override fun stop() {
        running = false
        pendingEnd = false
        decodeSeq++
        main.removeCallbacks(this)
        main.removeCallbacks(endRunnable)
        decodeHandler.removeCallbacksAndMessages(null)
        decodeInFlight = false
    }

    /** 释放原生解码器与位图；离开页面时必须调用（原生内存不受 GC 管理） */
    override fun release() {
        if (released) return
        released = true
        stop()
        displayBitmap = null
        nextBitmap?.let { if (!it.isRecycled) it.recycle() }
        nextBitmap = null
        decodeHandler.post {
            runCatching { anim.close() }
            decodeThread.quitSafely()
        }
    }

    /** 主线程：把已解好的帧换上屏幕，并安排下一帧 */
    override fun run() {
        if (!running || released) return

        val ready = nextBitmap
        if (ready != null) {
            val showingIdx = frameIndex.coerceIn(0, frameCount - 1)
            if (showingIdx < 6) AppLog.i("[Anim] JXL frame=$showingIdx/$frameCount")
            val old = displayBitmap
            displayBitmap = ready
            displayedIndex = showingIdx
            nextBitmap = null
            invalidateSelf()
            if (old != null && old !== ready) {
                // 1 秒后再回收：此刻画布肯定已经画完它了，立刻 recycle 有崩溃风险
                main.postDelayed({ if (!old.isRecycled) old.recycle() }, 1000)
            }
            advance()
            return
        }

        // 还没有下一帧（解码慢于帧时长）：等它解完，run() 会被重新触发
        if (!decodeInFlight) requestFrame(frameIndex)
    }

    private fun frameDurationMs(idx: Int): Int =
        runCatching { anim.getFrameDuration(idx.coerceIn(0, frameCount - 1)) }
            .getOrDefault(100)
            .let { if (it <= 0) 100 else it }
            .coerceIn(16, 10_000)

    /** 计算并调度"下一帧应该在多久后显示" */
    private fun scheduleCurrent() {
        if (!running || released) return
        if (nextBitmap == null && !decodeInFlight) {
            requestFrame(frameIndex)
            return
        }
        val duration = frameDurationMs(displayedIndex)
        main.removeCallbacks(this)
        main.postDelayed(this, duration.toLong())
    }

    /** 切到下一帧：先看有没有预解码好的，没有就现解 */
    private fun advance() {
        if (!running || released) return
        frameIndex++
        if (frameIndex >= frameCount) {
            frameIndex = 0
            loopsPlayed++
            val targetLoops = if (loopCount > 0) loopCount else 1
            if (!forceLoop && loopsPlayed >= targetLoops) {
                val lastDuration = frameDurationMs(displayedIndex).toLong()
                pendingEnd = true
                main.removeCallbacks(endRunnable)
                main.postDelayed(endRunnable, lastDuration)
                return
            }
        }
        requestFrame(frameIndex)
    }

    /** 后台线程解一帧，解完回主线程排队显示 */
    private fun requestFrame(index: Int) {
        if (decodeInFlight || released || index !in 0 until frameCount) {
            if (index < 6) AppLog.i("JXL 帧：跳过请求 $index（inFlight=$decodeInFlight released=$released）")
            return
        }
        decodeInFlight = true
        val seq = decodeSeq
        decodeHandler.post {
            if (released) return@post
            val sw = if (frameWidth >= anim.width) 0 else frameWidth
            val sh = if (frameHeight >= anim.height) 0 else frameHeight
            val bmp = runCatching { anim.getFrame(index, sw, sh) }.getOrNull()
            if (released) {
                bmp?.recycle()
                return@post
            }
            main.post {
                if (seq == decodeSeq) decodeInFlight = false
                if (released || seq != decodeSeq) {
                    bmp?.recycle()
                    return@post
                }
                if (bmp == null) {
                    AppLog.e("JXL 动图：第 $index 帧解码失败")
                    running = false
                    ended = true
                    onAnimationEnd?.invoke()
                    return@post
                }
                nextBitmap?.let { if (it !== bmp && !it.isRecycled) it.recycle() }
                nextBitmap = bmp
                if (displayBitmap == null || showNextImmediately) {
                    showNextImmediately = false
                    // 首帧或重播首帧：立刻上屏，然后开始计时
                    run()
                } else {
                    scheduleCurrent()
                }
            }
        }
    }

    companion object {
        /**
         * 打开动画 JXL。
         *
         * @return 单帧文件返回 null（调用方回退到静态解码路径）
         */
        fun open(bytes: ByteArray, budgetBytes: Long): AnimatedDecoders.Result? {
            val image = runCatching { JxlNativeDecoder.AnimSession.open(bytes) }.getOrNull() ?: return null

            val frames = image.numberOfFrames
            val fullW = image.width
            val fullH = image.height
            if (frames <= 1 || fullW <= 0 || fullH <= 0) {
                runCatching { image.close() }
                return null
            }

            // 预算：同时最多两张位图在内存里（显示 + 预解码）
            var targetW = fullW
            var targetH = fullH
            val twoFrames = fullW.toLong() * fullH * 4 * 2
            if (twoFrames > budgetBytes) {
                val scale = sqrt(budgetBytes.toDouble() / (fullW.toDouble() * fullH * 4 * 2))
                targetW = (fullW * scale).roundToInt().coerceIn(1, fullW)
                targetH = (fullH * scale).roundToInt().coerceIn(1, fullH)
            }

            AppLog.i(
                "[Anim] JXL open (libjxljni) ${fullW}×$fullH frames=$frames loops=${image.loopsCount} " +
                    "decode=${targetW}×$targetH"
            )
            return AnimatedDecoders.Result(
                drawable = JxlFrameDrawable(image, targetW, targetH),
                animated = true,
                width = fullW,
                height = fullH,
                frames = frames
            )
        }
    }
}
