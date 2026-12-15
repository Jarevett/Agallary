package com.agallary.decode

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.ImageDecoder
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.drawable.Animatable
import android.graphics.drawable.AnimatedImageDrawable
import android.graphics.drawable.Drawable
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import com.agallary.util.AppLog
import java.nio.ByteBuffer
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * 统一的多帧自绘动图契约：支持外部设置循环开关与播放结束回调，
 * 使查看器 Dock 播放按钮在播完一轮后能同步恢复为三角形图标。
 */
interface AnimatedPlayable : ReleasableDrawable {
    var forceLoop: Boolean
    var onAnimationEnd: (() -> Unit)?
}

/**
 * 动图解码（GIF / 动态 WebP / 动态 AVIF / 动态 HEIC）。
 *
 * 统一走系统 `ImageDecoder.decodeDrawable`：
 * · 单帧图返回 BitmapDrawable，动图返回 `AnimatedImageDrawable`（系统自己按帧调度）；
 * · 全部是软件解码，不涉及 MediaCodec（HEIF 动图在部分 ROM 上会借用硬件 HEVC，属系统行为）。
 *
 * 为什么不自己写帧循环：AnimatedImageDrawable 已经处理了帧延迟、循环次数、内存回收，
 * 自己拼一套既容易掉帧，也会和系统的内存策略打架。
 */
object AnimatedDecoders {

    data class Result(
        val drawable: Drawable,
        val animated: Boolean,
        val width: Int,
        val height: Int,
        val frames: Int
    )

    /**
     * @param budgetBytes 位图预算：动图的每一帧都要占内存，超过预算就不接（交给静态路径出首帧）
     */
    fun decodeDrawable(bytes: ByteArray, budgetBytes: Long): Result? {
        var w = 0
        var h = 0
        var scaledW = 0
        var scaledH = 0
        var mimeType = ""
        // 官方的动画判据是 ImageInfo.isAnimated（Android 11 起 HEIF 序列才会为 true）。
        // 反过来的情况也存在：isAnimated 为 true 但 ROM 只给了 BitmapDrawable，
        // 这时要如实记录，别假装播起来了。
        var infoAnimated = false
        val drawable = runCatching {
            val source = ImageDecoder.createSource(ByteBuffer.wrap(bytes))
            ImageDecoder.decodeDrawable(source) { decoder, info, _ ->
                w = info.size.width
                h = info.size.height
                mimeType = info.mimeType
                infoAnimated = info.isAnimated
                // 强制软件分配：硬件位图在动图逐帧绘制时反而更慢，也更容易被系统回收
                decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                val target = BitmapBudget.target(w, h, budgetBytes / 4L)
                if (target != null) {
                    decoder.setTargetSize(target.first, target.second)
                    scaledW = target.first
                    scaledH = target.second
                }
            }
        }.onFailure { t ->
            AppLog.w("[Anim] ImageDecoder.decodeDrawable 失败（${t.message ?: t::class.java.simpleName}）")
        }.getOrNull() ?: return null

        if (w <= 0 || h <= 0) {
            val iw = drawable.intrinsicWidth
            val ih = drawable.intrinsicHeight
            if (iw > 0 && ih > 0) {
                w = iw
                h = ih
            }
        }
        val effectiveW = if (scaledW > 0) scaledW else w
        val effectiveH = if (scaledH > 0) scaledH else h
        // 动图逐帧解码，单帧就要 4 字节/像素；超过预算就放弃（避免 Canvas 崩溃）
        if (effectiveW.toLong() * effectiveH * 4 > budgetBytes) {
            AppLog.w("[Anim] ImageDecoder 超出预算放弃：${effectiveW}×$effectiveH > ${budgetBytes / 1024 / 1024}MB")
            return null
        }

        val animated = drawable is AnimatedImageDrawable
        if (infoAnimated && !animated) {
            // 容器声明了序列、系统却只返回单帧 —— 这台设备的系统动图通路不可用
            AppLog.w("动图降级：mime=$mimeType 容器声明 isAnimated=true，但系统只返回 ${drawable.javaClass.simpleName}")
        }
        // AnimatedImageDrawable 没有帧数接口；repeatCount 是"循环次数"不是帧数，不要混用
        val frames = 0
        AppLog.i(
            "动图解码：mime=$mimeType ${w}×$h" +
                (if (scaledW > 0) "→${scaledW}×$scaledH" else "") +
                "，animated=$animated，" +
                "repeatCount=${(drawable as? AnimatedImageDrawable)?.repeatCount}，类型=${drawable.javaClass.simpleName}"
        )
        return Result(drawable, animated, w, h, frames)
    }

    /** 静态图也可以用这条路（返回 BitmapDrawable → 取 bitmap） */
    fun decodeBitmap(bytes: ByteArray): Bitmap? = runCatching {
        val source = ImageDecoder.createSource(ByteBuffer.wrap(bytes))
        ImageDecoder.decodeBitmap(source) { decoder, _, _ ->
            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
        }
    }.getOrNull()
}

/**
 * 基于 `libdav1d`（`libhdrjni.so` 有状态会话）的多帧 AVIF (`avis`) 动图播放器（2.0.0 零 `avif-coder` 依赖）。
 *
 * 系统 `ImageDecoder` 在部分设备/模拟器上对 `avis` 只返回静态 `BitmapDrawable` 或解码失败；
 * 这里采用双缓冲逐帧解码（`displayBitmap` + `nextBitmap`），完整支持 P/B 帧间预测、Alpha 辅轨、
 * `forceLoop` 与 `onAnimationEnd` 回调。
 */
class AvifAnimatedDrawable private constructor(
    private val bytes: ByteArray,
    private val track: AvifTrackParser.Track,
    private val session: HdrNativeDecoder.Av1AnimSession,
    private val frameWidth: Int,
    private val frameHeight: Int,
    private val rawTargetW: Int,
    private val rawTargetH: Int
) : Drawable(), Animatable, Runnable, AnimatedPlayable {

    private val main = Handler(Looper.getMainLooper())
    private val decodeThread = HandlerThread("avif-anim").apply { start() }
    private val decodeHandler = Handler(decodeThread.looper)

    private val paint = Paint(Paint.FILTER_BITMAP_FLAG or Paint.DITHER_FLAG).apply { isAntiAlias = true }
    private val srcRect = Rect()
    private val dstRect = Rect()

    private val frameCount = track.samples.size.coerceAtLeast(1)
    private val fileLoops = track.loopCount
    private var lastDecodedSampleIdx = -1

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

    private var displayBitmap: Bitmap? = null
    private var nextBitmap: Bitmap? = null
    private var preloadedFirst: Bitmap? = null
    private var lastGoodBitmap: Bitmap? = null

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
        AppLog.i("[Anim] AVIF onAnimationEnd frames=$frameCount loopsPlayed=$loopsPlayed fileLoops=$fileLoops")
        onAnimationEnd?.invoke()
    }

    override fun getIntrinsicWidth(): Int = frameWidth
    override fun getIntrinsicHeight(): Int = frameHeight

    override fun draw(canvas: Canvas) {
        val bmp = displayBitmap ?: return
        val b = bounds
        if (b.isEmpty) return
        val scale = minOf(b.width().toFloat() / bmp.width, b.height().toFloat() / bmp.height)
        val w = (bmp.width * scale).roundToInt().coerceAtLeast(1)
        val h = (bmp.height * scale).roundToInt().coerceAtLeast(1)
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
        AppLog.i("[Anim] AVIF start frames=$frameCount fileLoops=$fileLoops forceLoop=$forceLoop")
        if (displayBitmap == null && nextBitmap == null) {
            val pre = preloadedFirst
            if (pre != null && !pre.isRecycled) {
                preloadedFirst = null
                nextBitmap = pre
                run()
            } else {
                requestFrame(frameIndex)
            }
        } else if (showNextImmediately) {
            requestFrame(0)
        } else {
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

    override fun release() {
        if (released) return
        released = true
        stop()
        displayBitmap = null
        nextBitmap?.let { if (!it.isRecycled) it.recycle() }
        nextBitmap = null
        preloadedFirst?.let { if (!it.isRecycled) it.recycle() }
        preloadedFirst = null
        lastGoodBitmap = null
        decodeHandler.post {
            runCatching { session.close() }
            decodeThread.quitSafely()
        }
    }

    override fun run() {
        if (!running || released) return
        val ready = nextBitmap
        if (ready != null) {
            val showingIdx = frameIndex.coerceIn(0, frameCount - 1)
            if (showingIdx < 6) AppLog.i("[Anim] AVIF frame=$showingIdx/$frameCount")
            val old = displayBitmap
            displayBitmap = ready
            displayedIndex = showingIdx
            nextBitmap = null
            invalidateSelf()
            if (old != null && old !== ready) {
                main.postDelayed({ if (!old.isRecycled) old.recycle() }, 1000)
            }
            advance()
            return
        }
        if (!decodeInFlight) requestFrame(frameIndex)
    }

    private fun frameDurationMs(idx: Int): Int =
        track.samples.getOrNull(idx.coerceIn(0, frameCount - 1))?.durationMs
            ?.coerceIn(16, 10_000) ?: 83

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

    private fun advance() {
        if (!running || released) return
        frameIndex++
        if (frameIndex >= frameCount) {
            frameIndex = 0
            loopsPlayed++
            val targetLoops = if (fileLoops > 0) fileLoops else 1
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

    private fun decodeFrameSync(index: Int): Bitmap? {
        if (index !in 0 until frameCount) return null
        if (index == 0 || index <= lastDecodedSampleIdx) {
            session.reset()
            lastDecodedSampleIdx = -1
        }
        val c = track.color
        val hasNclx = c?.hasNclx == true
        val primaries = if (hasNclx) c!!.primaries else 2
        val transfer = if (hasNclx) c!!.transfer else 2
        val matrix = if (hasNclx) c!!.matrix else 2
        val colorRange = if (hasNclx) (if (c!!.fullRange) 1 else 0) else -1

        var outBmp: Bitmap? = null
        var sawNoOutput = false
        val start = (lastDecodedSampleIdx + 1).coerceAtLeast(0)
        for (i in start..index) {
            if (released) {
                outBmp?.recycle()
                return null
            }
            val s = track.samples[i]
            val rawObu = bytes.copyOfRange(s.offset, s.offset + s.size)
            val prefix = track.seqHeaderPrefix
            val priObu = if (i == 0 && prefix != null && prefix.isNotEmpty() &&
                AvifItemExtractor.sequenceHeaderObu(rawObu) == null
            ) {
                prefix + rawObu
            } else {
                rawObu
            }
            val alphaObu = track.alphaSamples?.getOrNull(i)?.let { (ao, asz) ->
                bytes.copyOfRange(ao, ao + asz)
            }
            val outcome = session.decodeSampleDetailed(
                primaryObu = priObu,
                alphaObu = alphaObu,
                primaries = primaries,
                transfer = transfer,
                matrix = matrix,
                colorRange = colorRange,
                targetW = rawTargetW,
                targetH = rawTargetH
            )
            lastDecodedSampleIdx = i
            if (outcome.bitmap != null) {
                outBmp?.recycle()
                outBmp = outcome.bitmap
                sawNoOutput = false
            } else if (outcome.status == HdrNativeDecoder.Av1AnimSession.STATUS_NO_OUTPUT) {
                sawNoOutput = true
            } else {
                outBmp?.recycle()
                AppLog.w("[Anim] AVIF sample $i/$frameCount decode error (status=${outcome.status})")
                return null
            }
        }
        val raw = outBmp
        if (raw == null) {
            // 仅当此帧是 AV1 不可见参考帧（show_frame=0）时复用上一可见帧，避免中断播放
            if (sawNoOutput) {
                val prev = lastGoodBitmap
                if (prev != null && !prev.isRecycled) {
                    return prev.copy(prev.config ?: Bitmap.Config.ARGB_8888, false)
                }
            }
            return null
        }
        val oriented = AvifSoftwareDecoder.applyOrientation(raw, track.rotationDegrees, -1)
        lastGoodBitmap = oriented
        return oriented
    }

    private fun preloadFirstFrameSync(): Boolean {
        val maxProbe = minOf(frameCount, 4)
        for (idx in 0 until maxProbe) {
            val bmp = runCatching { decodeFrameSync(idx) }.getOrNull()
            if (bmp != null) {
                preloadedFirst = bmp
                frameIndex = idx
                return true
            }
        }
        return false
    }

    private fun requestFrame(index: Int) {
        if (decodeInFlight || released || index !in 0 until frameCount) return
        decodeInFlight = true
        val seq = decodeSeq
        decodeHandler.post {
            if (released) return@post
            val bmp = runCatching { decodeFrameSync(index) }.getOrNull()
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
                    AppLog.e("[Anim] AVIF frame $index decode failed")
                    running = false
                    ended = true
                    onAnimationEnd?.invoke()
                    return@post
                }
                nextBitmap?.let { if (it !== bmp && !it.isRecycled) it.recycle() }
                nextBitmap = bmp
                if (displayBitmap == null || showNextImmediately) {
                    showNextImmediately = false
                    run()
                } else {
                    scheduleCurrent()
                }
            }
        }
    }

    companion object {
        fun open(bytes: ByteArray, budgetBytes: Long): AnimatedDecoders.Result? {
            val track = runCatching { AvifTrackParser.parse(bytes) }.getOrNull() ?: return null
            val frames = track.samples.size
            if (frames <= 1 || track.width <= 0 || track.height <= 0) return null
            val swapped = track.rotationDegrees % 180 != 0
            val fullW = if (swapped) track.height else track.width
            val fullH = if (swapped) track.width else track.height
            var targetW = fullW
            var targetH = fullH
            val twoFrames = fullW.toLong() * fullH * 4 * 2
            if (twoFrames > budgetBytes) {
                val scale = sqrt(budgetBytes.toDouble() / (fullW.toDouble() * fullH * 4 * 2))
                targetW = (fullW * scale).roundToInt().coerceIn(1, fullW)
                targetH = (fullH * scale).roundToInt().coerceIn(1, fullH)
            }
            val rawTargetW = if (swapped) targetH else targetW
            val rawTargetH = if (swapped) targetW else targetH
            val session = HdrNativeDecoder.Av1AnimSession.open(
                threads = 2,
                hasAlpha = track.alphaSamples != null
            ) ?: run {
                AppLog.w("[Anim] AVIF open failed: Av1AnimSession.open returned null")
                return null
            }
            val drawable = AvifAnimatedDrawable(bytes, track, session, targetW, targetH, rawTargetW, rawTargetH)
            if (!drawable.preloadFirstFrameSync()) {
                AppLog.w("[Anim] AVIF open failed: frame 0 preload failed (${fullW}x${fullH} frames=$frames)")
                drawable.release()
                return null
            }
            AppLog.i("[Anim] AVIF open (libdav1d) ${fullW}x${fullH} frames=$frames loops=${track.loopCount} totalMs=${track.totalDurationMs} decode=${targetW}x${targetH}")
            return AnimatedDecoders.Result(
                drawable = drawable,
                animated = true,
                width = fullW,
                height = fullH,
                frames = frames
            )
        }
    }
}
