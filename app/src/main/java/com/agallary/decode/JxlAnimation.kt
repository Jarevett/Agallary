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
import com.awxkee.jxlcoder.JxlAnimatedImage
import com.awxkee.jxlcoder.JxlResizeFilter
import com.awxkee.jxlcoder.JxlToneMapper
import com.awxkee.jxlcoder.PreferredColorConfig
import com.awxkee.jxlcoder.ScaleMode
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * 动画 JPEG XL：**自己管帧循环**，而不是用 jxl-coder 的 `getAnimatedDrawable()`。
 *
 * 为什么不用现成的 AnimationDrawable：
 * 它会把每一帧都解成位图常驻内存（jxl-coder 源码注释写着 NOT OPTIMIZED），
 * 一条 60 帧的 1080p 动图就是 60 × 8MB ≈ 500MB，直接 OOM。
 * 这里只保留"正在显示"和"待替换"两张，解码放在独立线程。
 *
 * 帧时长来自 `getFrameDuration()`（已是毫秒，libjxl 的 tick 换算在原生侧做完了）。
 */
class JxlFrameDrawable internal constructor(
    private val anim: JxlAnimatedImage,
    /** 实际解码尺寸（可能因预算而降采样，宽高比与原图一致） */
    private val frameWidth: Int,
    private val frameHeight: Int
) : Drawable(), Animatable, Runnable, ReleasableDrawable {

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
    var forceLoop: Boolean = true

    private var frameIndex = 0
    private var loopsPlayed = 0
    private var running = false
    private var released = false
    private var decodeInFlight = false

    /** 当前显示帧（只在主线程读写） */
    private var displayBitmap: Bitmap? = null

    /** 提前解好的下一帧（只在主线程读写） */
    private var nextBitmap: Bitmap? = null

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
        if (running && (displayBitmap != null || decodeInFlight)) return
        running = true
        AppLog.i("JXL 动图：start，共 $frameCount 帧，循环=$loopCount")
        if (displayBitmap == null && nextBitmap == null) {
            requestFrame(frameIndex)
        } else {
            // 暂停后恢复：从当前帧继续计时
            scheduleCurrent()
        }
    }

    override fun stop() {
        running = false
        main.removeCallbacks(this)
        decodeHandler.removeCallbacksAndMessages(null)
        decodeInFlight = false
    }

    /** 释放原生解码器与位图；离开页面时必须调用（原生内存不受 GC 管理） */
    override fun release() {
        if (released) return
        released = true
        stop()
        displayBitmap = null
        nextBitmap = null
        runCatching { anim.close() }
        decodeThread.quitSafely()
    }

    /** 主线程：把已解好的帧换上屏幕，并安排下一帧 */
    override fun run() {
        if (!running || released) return

        val ready = nextBitmap
        if (ready != null) {
            if (frameIndex < 6) AppLog.i("JXL 帧：显示第 $frameIndex 帧")
            val old = displayBitmap
            displayBitmap = ready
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

    /** 计算并调度"下一帧应该在多久后显示" */
    private fun scheduleCurrent() {
        if (!running || released) return
        if (nextBitmap == null && !decodeInFlight) {
            requestFrame(frameIndex)
            return
        }
        val duration = runCatching { anim.getFrameDuration(frameIndex.coerceAtMost(frameCount - 1)) }
            .getOrDefault(100).coerceIn(16, 10_000)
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
            // loopCount <= 0 表示无限循环
            if (!forceLoop && loopCount > 0 && loopsPlayed >= loopCount) {
                running = false
                AppLog.i("JXL 动图：播放完毕（$loopCount 轮）")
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
        val sw = if (frameWidth >= anim.getWidth()) 0 else frameWidth
        val sh = if (frameHeight >= anim.getHeight()) 0 else frameHeight
        decodeHandler.post {
            val bmp = runCatching { anim.getFrame(index, sw, sh) }.getOrNull()
            main.post {
                decodeInFlight = false
                if (released) {
                    bmp?.recycle()
                    return@post
                }
                if (bmp == null) {
                    AppLog.e("JXL 动图：第 $index 帧解码失败")
                    running = false
                    return@post
                }
                nextBitmap = bmp
                if (displayBitmap == null) {
                    // 首帧：立刻上屏，然后开始计时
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
            // 触发 libjxlcoder.so 加载（JxlCoder 的静态初始化里 loadLibrary）
            runCatching { com.awxkee.jxlcoder.JxlCoder.getSize(bytes) }

            val image = runCatching {
                JxlAnimatedImage(
                    bytes,
                    PreferredColorConfig.RGBA_8888,
                    ScaleMode.FIT,
                    JxlResizeFilter.LANCZOS,
                    JxlToneMapper.REC2408
                )
            }.getOrNull() ?: return null

            val frames = runCatching { image.numberOfFrames }.getOrDefault(0)
            if (frames <= 1) {
                runCatching { image.close() }
                return null
            }

            val fullW = image.getWidth()
            val fullH = image.getHeight()
            if (fullW <= 0 || fullH <= 0) {
                runCatching { image.close() }
                return null
            }

            // 帧数不多、全部帧解出来也放得下预算时，直接用 jxl-coder 的 AnimationDrawable：
            // 帧时长最准、由系统按帧调度，比自绘省心（上限取预算的 1/2，给别的图留余量）
            val allFrames = fullW.toLong() * fullH * 4 * frames
            if (allFrames in 1..(budgetBytes / 2)) {
                val ready = runCatching { image.animatedDrawable }.getOrNull()
                if (ready != null) {
                    // 帧已经全部解成 Bitmap，原生解码器可以立即关掉
                    runCatching { image.close() }
                    AppLog.i("JXL 动图：全部 $frames 帧常驻（${allFrames / 1024}KB）")
                    return AnimatedDecoders.Result(
                        drawable = ready,
                        animated = true,
                        width = fullW,
                        height = fullH,
                        frames = frames
                    )
                }
            }

            // 预算：同时最多两张位图在内存里（显示 + 预解码）
            var targetW = fullW
            var targetH = fullH
            val twoFrames = fullW.toLong() * fullH * 4 * 2
            if (twoFrames > budgetBytes) {
                val scale = sqrt(budgetBytes.toDouble() / (fullW.toDouble() * fullH * 4))
                targetW = (fullW * scale).roundToInt().coerceIn(1, fullW)
                targetH = (fullH * scale).roundToInt().coerceIn(1, fullH)
            }

            AppLog.i(
                "JXL 动图：${fullW}×$fullH，$frames 帧，循环=${image.loopsCount}，" +
                    "解码尺寸 ${targetW}×$targetH"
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
