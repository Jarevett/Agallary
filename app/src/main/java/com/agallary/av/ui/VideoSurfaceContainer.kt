package com.agallary.av.ui

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.RectF
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.PixelCopy
import android.view.SurfaceView
import android.view.TextureView
import android.view.View
import android.view.animation.PathInterpolator
import android.widget.FrameLayout
import androidx.media3.common.Player
import androidx.media3.common.VideoSize
import androidx.media3.exoplayer.ExoPlayer
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.coroutines.resume
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * 轻量视频画布容器（2.0.0 替代 `androidx.media3.ui.PlayerView`，消除 `media3-ui` + `recyclerview` 体积；
 * 2.2.0 新增全格式 90° 丝滑旋转动画与极速帧快照抓取）：
 *
 * - 支持 `SurfaceView`（HDR/硬件 DV/省电直出）与 `TextureView`（SDR 实时毛玻璃折射）双通道；
 * - **零抽动守恒**：`SurfaceView` 模式在 0° 稳态保持 100% 纯硬件直出、零变换层；仅当用户主动执行
 *   画面内 90°/180°/270° 旋转时无缝切至内置 `TextureView` 以 60/120fps `Matrix` 连续插值，归零后自动回切 `SurfaceView`；
 * - 提供 `captureFrameSnapshot()`（`TextureView` 走 `getBitmap`，`SurfaceView` 走 API 29+ 异步 `PixelCopy` 带 35ms 超时兜底），
 *   供横竖屏切换覆盖层播放优雅旋转弧过渡，彻底消除硬切黑闪。
 */
class VideoSurfaceContainer(
    context: Context,
    val useTextureView: Boolean
) : FrameLayout(context) {

    private val surfaceView: SurfaceView? = if (!useTextureView) SurfaceView(context) else null
    private var textureView: TextureView? = if (useTextureView) {
        TextureView(context).apply { isOpaque = false }
    } else null
    private var usingRotationTexture: Boolean = false

    private var rawVideoAspect: Float = 0f
    private var videoAspectRatio: Float = 0f
    private var textureRotationDegrees: Int = 0
    private var targetUserRotationDeg: Int = 0
    private var animatedUserRotationDeg: Float = 0f
    private var rotationAnimator: ValueAnimator? = null

    private val sizeListener = object : Player.Listener {
        override fun onVideoSizeChanged(videoSize: VideoSize) {
            applyVideoSize(videoSize)
        }
    }

    var player: ExoPlayer? = null
        set(value) {
            val prev = field
            if (prev === value) return
            if (prev != null) {
                runCatching { prev.removeListener(sizeListener) }
                surfaceView?.let { runCatching { prev.clearVideoSurfaceView(it) } }
                textureView?.let { runCatching { prev.clearVideoTextureView(it) } }
            }
            field = value
            if (value != null) {
                value.addListener(sizeListener)
                applyVideoSize(value.videoSize)
                attachPlayerToActiveView(value)
            }
        }

    init {
        setBackgroundColor(Color.BLACK)
        val initialView: View = surfaceView ?: textureView!!
        addView(
            initialView,
            LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT, Gravity.CENTER)
        )
    }

    private fun isTextureActive(): Boolean = useTextureView || usingRotationTexture

    private fun attachPlayerToActiveView(p: ExoPlayer) {
        val tv = textureView
        val sv = surfaceView
        if (isTextureActive() && tv != null) {
            if (sv != null) runCatching { p.clearVideoSurfaceView(sv) }
            runCatching { p.setVideoTextureView(tv) }
        } else if (sv != null) {
            if (tv != null) runCatching { p.clearVideoTextureView(tv) }
            runCatching { p.setVideoSurfaceView(sv) }
        }
    }

    private fun ensureRotationTextureActive() {
        if (useTextureView || usingRotationTexture) return
        val tv = textureView ?: TextureView(context).apply {
            isOpaque = false
            textureView = this
            addView(this, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT, Gravity.CENTER))
        }
        tv.visibility = View.VISIBLE
        surfaceView?.visibility = View.GONE
        usingRotationTexture = true
        player?.let { attachPlayerToActiveView(it) }
        requestLayout()
        tv.post { applyTextureTransform() }
    }

    private fun restoreSurfaceViewIfIdle() {
        if (useTextureView || !usingRotationTexture) return
        val sv = surfaceView ?: return
        val tv = textureView
        usingRotationTexture = false
        sv.visibility = View.VISIBLE
        tv?.visibility = View.GONE
        player?.let { attachPlayerToActiveView(it) }
        requestLayout()
    }

    /**
     * 平滑动画旋转视频画面到单调目标角度 [targetDeg]（例如 0 → 90 → 180 → 270 → 360）。
     * - `TextureView` 通道全程 60/120fps `Matrix` 连续旋转 + 内接自适应缩放（零重排、零裁切）；
     * - `SurfaceView` 通道仅在非 0° 或旋转动画期间无缝切至 `TextureView`，归零落地后恢复纯硬件直出。
     */
    fun setAnimatedRotation(targetDeg: Int, reduceMotion: Boolean = false) {
        if (targetDeg == targetUserRotationDeg && rotationAnimator == null) return
        val prevTarget = targetUserRotationDeg
        targetUserRotationDeg = targetDeg
        val normTarget = ((targetDeg % 360) + 360) % 360
        val startDeg = animatedUserRotationDeg

        rotationAnimator?.cancel()
        rotationAnimator = null

        if (!useTextureView && (normTarget != 0 || ((startDeg.roundToInt() % 360) + 360) % 360 != 0)) {
            ensureRotationTextureActive()
        }

        if (reduceMotion || abs(targetDeg - startDeg) < 0.01f) {
            animatedUserRotationDeg = targetDeg.toFloat()
            if (isTextureActive()) {
                applyTextureTransform()
            }
            if (!useTextureView && normTarget == 0) {
                restoreSurfaceViewIfIdle()
            }
            return
        }

        val animator = ValueAnimator.ofFloat(startDeg, targetDeg.toFloat()).apply {
            duration = if (abs(targetDeg - prevTarget) >= 180) 360L else 320L
            interpolator = ROTATE_INTERPOLATOR
            addUpdateListener { anim ->
                animatedUserRotationDeg = anim.animatedValue as Float
                applyTextureTransform()
            }
            addListener(object : AnimatorListenerAdapter() {
                private var cancelled = false
                override fun onAnimationCancel(animation: Animator) {
                    cancelled = true
                }

                override fun onAnimationEnd(animation: Animator) {
                    if (rotationAnimator === animation) {
                        rotationAnimator = null
                    }
                    if (!cancelled) {
                        animatedUserRotationDeg = targetDeg.toFloat()
                        applyTextureTransform()
                        if (!useTextureView && normTarget == 0) {
                            restoreSurfaceViewIfIdle()
                        }
                    }
                }
            })
        }
        rotationAnimator = animator
        animator.start()
    }

    /**
     * 快速抓取当前播放帧快照（供横竖屏切换旋转弧覆盖层使用，失败或超时返回 null，绝不阻塞 UI）。
     */
    suspend fun captureFrameSnapshot(timeoutMs: Long = 35L, maxSide: Int = 720): Bitmap? {
        val tv = textureView
        if (isTextureActive() && tv != null && tv.isAvailable && tv.width > 0 && tv.height > 0) {
            return runCatching {
                val aspect = rawVideoAspect.takeIf { it > 0.01f }
                    ?: (tv.width.toFloat() / tv.height.toFloat()).coerceAtLeast(0.1f)
                val (snapW, snapH) = scaledSnapshotSize(aspect, maxSide)
                val raw = tv.getBitmap(snapW, snapH) ?: return null
                val effRot = (((textureRotationDegrees + animatedUserRotationDeg.roundToInt()) % 360) + 360) % 360
                if (effRot == 0) {
                    raw
                } else {
                    val m = Matrix().apply { postRotate(effRot.toFloat()) }
                    val rotated = Bitmap.createBitmap(raw, 0, 0, raw.width, raw.height, m, true)
                    if (rotated !== raw) raw.recycle()
                    rotated
                }
            }.getOrNull()
        }

        val sv = surfaceView ?: return null
        if (!sv.holder.surface.isValid || sv.width <= 0 || sv.height <= 0) return null
        val aspect = sv.width.toFloat() / sv.height.toFloat()
        val (snapW, snapH) = scaledSnapshotSize(aspect, maxSide)
        val bmp = runCatching { Bitmap.createBitmap(snapW, snapH, Bitmap.Config.ARGB_8888) }.getOrNull()
            ?: return null
        val copied = withTimeoutOrNull(timeoutMs) {
            suspendCancellableCoroutine<Boolean> { cont ->
                try {
                    PixelCopy.request(
                        sv,
                        bmp,
                        { result ->
                            if (cont.isActive) cont.resume(result == PixelCopy.SUCCESS)
                        },
                        Handler(Looper.getMainLooper())
                    )
                } catch (_: Throwable) {
                    if (cont.isActive) cont.resume(false)
                }
            }
        }
        return if (copied == true) {
            bmp
        } else {
            runCatching { bmp.recycle() }
            null
        }
    }

    /** 当前实际视频渲染通道标识（供毛玻璃诊断日志使用） */
    fun activeCaptureModeLabel(): String = if (isTextureActive()) "TextureView" else "SurfaceView"

    /** 返回当前视频画面在容器坐标系内的真实显示矩形（扣除黑边） */
    fun activeVideoBoundsInContainer(): RectF {
        val cw = width.toFloat()
        val ch = height.toFloat()
        if (cw <= 0f || ch <= 0f) return RectF()
        val sv = surfaceView
        if (!isTextureActive() && sv != null && sv.visibility == View.VISIBLE && sv.width > 0 && sv.height > 0) {
            return RectF(sv.left.toFloat(), sv.top.toFloat(), sv.right.toFloat(), sv.bottom.toFloat())
        }
        val baseAspect = rawVideoAspect.takeIf { it > 0.01f && it.isFinite() } ?: (cw / ch)
        val effRot = (((textureRotationDegrees + animatedUserRotationDeg.roundToInt()) % 360) + 360) % 360
        val dispAspect = if (effRot == 90 || effRot == 270) 1f / baseAspect else baseAspect
        val (fitW, fitH) = computeFitDimensions(width, height, dispAspect)
        val left = (cw - fitW) * 0.5f
        val top = (ch - fitH) * 0.5f
        return RectF(left, top, left + fitW, top + fitH)
    }

    /**
     * 2.4.1 (#3)：异步抓取 1/8 级微缩视频帧（默认长边 160px，~57KB），供毛玻璃控件实时模糊底图。
     * - `SurfaceView`（HDR10 / HDR10+ / HLG / 硬件 DV）：走异步 GPU `PixelCopy`，不触碰原视频层、零抽动；
     * - `TextureView`（SDR / 旋转中）：走极速微缩 `getBitmap`；
     * - 失败或 Surface 无效时安全返回 null，绝不抛异常也不阻塞播放。
     */
    suspend fun captureMicroFrame(
        maxSide: Int = 160,
        timeoutMs: Long = 60L,
        reuseTarget: Bitmap? = null
    ): Bitmap? {
        if (!isAttachedToWindow || width <= 0 || height <= 0) return null
        val tv = textureView
        if (isTextureActive() && tv != null && tv.isAttachedToWindow && tv.isAvailable && tv.width > 0 && tv.height > 0) {
            return runCatching {
                val aspect = rawVideoAspect.takeIf { it > 0.01f && it.isFinite() }
                    ?: (tv.width.toFloat() / tv.height.toFloat()).coerceAtLeast(0.1f)
                val (snapW, snapH) = scaledSnapshotSize(aspect, maxSide.coerceAtLeast(32))
                val effRot = (((textureRotationDegrees + animatedUserRotationDeg.roundToInt()) % 360) + 360) % 360
                val raw = if (effRot == 0 && reuseTarget != null && !reuseTarget.isRecycled &&
                    reuseTarget.width == snapW && reuseTarget.height == snapH
                ) {
                    tv.getBitmap(reuseTarget)
                } else {
                    tv.getBitmap(snapW, snapH)
                } ?: return null
                if (effRot == 0) {
                    raw
                } else {
                    val m = Matrix().apply { postRotate(effRot.toFloat()) }
                    val rotated = Bitmap.createBitmap(raw, 0, 0, raw.width, raw.height, m, true)
                    if (rotated !== raw && raw !== reuseTarget) raw.recycle()
                    rotated
                }
            }.getOrNull()
        }

        val sv = surfaceView ?: return null
        if (!sv.isAttachedToWindow || sv.visibility != View.VISIBLE) return null
        val surface = sv.holder?.surface ?: return null
        if (!surface.isValid || sv.width <= 0 || sv.height <= 0) return null
        val aspect = sv.width.toFloat() / sv.height.toFloat()
        val (snapW, snapH) = scaledSnapshotSize(aspect, maxSide.coerceAtLeast(32))
        val canReuse = reuseTarget != null && !reuseTarget.isRecycled &&
            reuseTarget.isMutable &&
            reuseTarget.config == Bitmap.Config.ARGB_8888 &&
            reuseTarget.width == snapW && reuseTarget.height == snapH
        val bmp = if (canReuse) {
            reuseTarget!!
        } else {
            runCatching { Bitmap.createBitmap(snapW, snapH, Bitmap.Config.ARGB_8888) }.getOrNull() ?: return null
        }
        val copied = withTimeoutOrNull(timeoutMs) {
            suspendCancellableCoroutine<Boolean> { cont ->
                try {
                    PixelCopy.request(
                        sv,
                        bmp,
                        { result ->
                            if (cont.isActive) cont.resume(result == PixelCopy.SUCCESS)
                        },
                        Handler(Looper.getMainLooper())
                    )
                } catch (_: Throwable) {
                    if (cont.isActive) cont.resume(false)
                }
            }
        }
        return if (copied == true) {
            bmp
        } else {
            if (!canReuse) runCatching { bmp.recycle() }
            null
        }
    }

    override fun onDetachedFromWindow() {
        rotationAnimator?.cancel()
        rotationAnimator = null
        super.onDetachedFromWindow()
    }

    private fun applyVideoSize(size: VideoSize) {
        if (size.width <= 0 || size.height <= 0) return
        @Suppress("DEPRECATION")
        val unappliedRot = size.unappliedRotationDegrees
        val sar = if (size.pixelWidthHeightRatio > 0f && size.pixelWidthHeightRatio.isFinite()) {
            size.pixelWidthHeightRatio
        } else 1f
        val raw = (size.width.toFloat() * sar) / size.height.toFloat()
        var displayAspect = raw
        if (unappliedRot == 90 || unappliedRot == 270) {
            displayAspect = if (raw > 0f) 1f / raw else 0f
        }
        val rawChanged = raw > 0f && abs(raw - rawVideoAspect) > 0.001f
        val rotChanged = textureRotationDegrees != unappliedRot
        val aspectChanged = displayAspect > 0f && abs(displayAspect - videoAspectRatio) > 0.001f
        if (raw > 0f) rawVideoAspect = raw
        textureRotationDegrees = unappliedRot
        if (aspectChanged) {
            videoAspectRatio = displayAspect
            requestLayout()
        }
        if ((rawChanged || rotChanged || aspectChanged) && isTextureActive()) {
            applyTextureTransform()
        }
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val parentW = MeasureSpec.getSize(widthMeasureSpec)
        val parentH = MeasureSpec.getSize(heightMeasureSpec)
        setMeasuredDimension(parentW, parentH)
        if (parentW <= 0 || parentH <= 0) return

        surfaceView?.let { sv ->
            if (sv.visibility != View.GONE) {
                val (childW, childH) = computeFitDimensions(parentW, parentH, videoAspectRatio)
                sv.measure(
                    MeasureSpec.makeMeasureSpec(childW, MeasureSpec.EXACTLY),
                    MeasureSpec.makeMeasureSpec(childH, MeasureSpec.EXACTLY)
                )
            }
        }
        // TextureView 始终铺满父容器并由精确 Matrix 负责任意角度旋转与内接缩放，旋转动画全程零重排零裁切
        textureView?.let { tv ->
            if (tv.visibility != View.GONE) {
                tv.measure(
                    MeasureSpec.makeMeasureSpec(parentW, MeasureSpec.EXACTLY),
                    MeasureSpec.makeMeasureSpec(parentH, MeasureSpec.EXACTLY)
                )
            }
        }
    }

    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        val parentW = right - left
        val parentH = bottom - top
        surfaceView?.let { sv ->
            if (sv.visibility != View.GONE) {
                val cw = sv.measuredWidth
                val ch = sv.measuredHeight
                val cl = (parentW - cw) / 2
                val ct = (parentH - ch) / 2
                sv.layout(cl, ct, cl + cw, ct + ch)
            }
        }
        textureView?.let { tv ->
            if (tv.visibility != View.GONE) {
                tv.layout(0, 0, parentW, parentH)
                applyTextureTransform()
            }
        }
    }

    private fun applyTextureTransform() {
        val tv = textureView ?: return
        val w = tv.measuredWidth.toFloat()
        val h = tv.measuredHeight.toFloat()
        if (w <= 0f || h <= 0f) return
        val aspect = rawVideoAspect.takeIf { it > 0.01f && it.isFinite() } ?: (w / h)
        val totalDeg = textureRotationDegrees.toFloat() + animatedUserRotationDeg
        val matrix = computeTextureTransformMatrix(w, h, aspect, totalDeg)
        tv.setTransform(matrix)
        // TextureView.setTransform 不会自动触发重绘；暂停/播完无新帧到达时必须显式 invalidate 立刻呈现旋转帧与毛玻璃采样刷新
        tv.invalidate()
        invalidate()
    }

    companion object {
        private val ROTATE_INTERPOLATOR = PathInterpolator(0.18f, 1f, 0.30f, 1f)

        /** 纯函数 RESIZE_MODE_FIT 计算（便于单元测试验证任意屏幕与片源比例） */
        fun computeFitDimensions(parentW: Int, parentH: Int, videoAspect: Float): Pair<Int, Int> {
            if (parentW <= 0 || parentH <= 0) return 0 to 0
            if (videoAspect <= 0f || !videoAspect.isFinite()) return parentW to parentH
            val viewAspect = parentW.toFloat() / parentH.toFloat()
            val diff = videoAspect / viewAspect - 1f
            if (abs(diff) <= 0.01f) return parentW to parentH
            return if (diff > 0f) {
                parentW to (parentW / videoAspect).toInt().coerceIn(1, parentH)
            } else {
                (parentH * videoAspect).toInt().coerceIn(1, parentW) to parentH
            }
        }

        /** 计算任意连续旋转角 [rotationDeg] 下矩形 `(rawAspect, 1)` 内接于 `(parentW, parentH)` 的精确等比缩放因子 */
        fun computeInscribedFitScale(
            parentW: Float,
            parentH: Float,
            rawAspect: Float,
            rotationDeg: Float
        ): Float {
            if (parentW <= 0f || parentH <= 0f) return 1f
            val aspect = if (rawAspect > 0.01f && rawAspect.isFinite()) rawAspect else (parentW / parentH)
            val rad = Math.toRadians(rotationDeg.toDouble())
            val c = abs(cos(rad)).toFloat()
            val s = abs(sin(rad)).toFloat()
            val rotW = (aspect * c + s).coerceAtLeast(1e-4f)
            val rotH = (aspect * s + c).coerceAtLeast(1e-4f)
            return min(parentW / rotW, parentH / rotH)
        }

        /** 构造任意连续角度下零变形、零裁切的 `TextureView.setTransform` 矩阵 */
        fun computeTextureTransformMatrix(
            viewW: Float,
            viewH: Float,
            rawAspect: Float,
            totalDeg: Float
        ): Matrix {
            val matrix = Matrix()
            if (viewW <= 0f || viewH <= 0f) return matrix
            val aspect = if (rawAspect > 0.01f && rawAspect.isFinite()) rawAspect else (viewW / viewH)
            val fitScale = computeInscribedFitScale(viewW, viewH, aspect, totalDeg)
            val cx = viewW / 2f
            val cy = viewH / 2f
            matrix.postScale((aspect * fitScale) / viewW, fitScale / viewH, cx, cy)
            if (abs(totalDeg % 360f) > 0.001f) {
                matrix.postRotate(totalDeg, cx, cy)
            }
            return matrix
        }

        private fun scaledSnapshotSize(aspect: Float, maxSide: Int): Pair<Int, Int> {
            val safeAspect = aspect.coerceIn(0.1f, 10f)
            return if (safeAspect >= 1f) {
                maxSide to (maxSide / safeAspect).roundToInt().coerceIn(1, maxSide)
            } else {
                (maxSide * safeAspect).roundToInt().coerceIn(1, maxSide) to maxSide
            }
        }
    }
}
