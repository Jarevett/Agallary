package com.agallary.av.ui

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Bitmap
import android.graphics.RectF
import android.graphics.SurfaceTexture
import android.media.MediaFormat
import android.opengl.EGL14
import android.opengl.EGLConfig
import android.opengl.EGLContext
import android.opengl.EGLDisplay
import android.opengl.EGLSurface
import android.opengl.GLES11Ext
import android.opengl.GLES20
import android.opengl.Matrix
import android.os.Handler
import android.os.HandlerThread
import android.view.Surface
import android.view.TextureView
import android.view.animation.PathInterpolator
import com.agallary.util.AppLog
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * 杜比视界 Profile 5（IPTPQc2）通用 OpenGL ES 2.0 色彩校正渲染视图（需求 #13）。
 *
 * 为什么需要它：
 * - Dolby Vision Profile 5 采用专有 IPTPQc2 色彩空间，且无 SDR/HDR10 兼容层；
 * - 当设备无硬件 `video/dolby-vision` 解码器（如模拟器、未授权 DV 的安卓机型）或回落到普通 HEVC 解码器时，
 *   Android GPU 采样 `samplerExternalOES` 会按常规 YCbCr→RGB 矩阵展开 `(I, P, T)`，导致画面严重偏绿/偏紫；
 * - 本视图在 `TextureView` 上建立独立 EGL/GLES2 渲染线程，将 `ExoPlayer` 解码输出绑定到外部 OES 纹理，
 *   在片段着色器中完成：
 *     1) 按解码器实际输出的 `colorStandard` / `colorRange` 逆转 GPU 的误用 YCbCr→RGB，还原 `(I, P, T)`；
 *     2) IPTPQc2 → 非线性 LMS'（标准 `pl_ipt_lms` 逆矩阵）；
 *     3) ST.2084 PQ EOTF → 线性 LMS → 线性 BT.2020 RGB → 线性 BT.709 RGB；
 *     4) 保留色相的 203 nit 基准平滑肩部色调映射 → sRGB OETF 输出。
 * - 同时它本身仍是标准 `TextureView`，可无缝兼容旋转（`graphicsLayer`）与 Haze 实时毛玻璃模糊！
 */
class DolbyVisionTextureView(context: Context) : TextureView(context), TextureView.SurfaceTextureListener {

    @Volatile
    var onDecoderSurfaceReady: ((Surface) -> Unit)? = null

    @Volatile
    var onDecoderSurfaceDestroyed: ((Surface) -> Unit)? = null

    @Volatile
    var onFirstFrameRendered: (() -> Unit)? = null

    private var firstFrameNotified = false

    private var glThread: HandlerThread? = null
    private var glHandler: Handler? = null

    // 仅在 GL 线程读写
    private var eglDisplay: EGLDisplay = EGL14.EGL_NO_DISPLAY
    private var eglConfig: EGLConfig? = null
    private var eglContext: EGLContext = EGL14.EGL_NO_CONTEXT
    private var eglSurface: EGLSurface = EGL14.EGL_NO_SURFACE
    private var outputSurfaceTexture: SurfaceTexture? = null
    private var program = 0
    private var oesTexId = 0
    private var decoderSt: SurfaceTexture? = null
    @Volatile private var decoderSurface: Surface? = null
    private var hasFrame = false
    private var lastLogVw = -1
    private var lastLogVh = -1
    private var lastLogVidW = -1
    private var lastLogVidH = -1
    private var lastLogRot = -1
    private var lastLogTexRot = -1
    private var lastLogVpW = -1
    private var lastLogVpH = -1
    private var lastLogMode: PlayerOrientationLogic.ResizeMode? = null

    private var uTexMatrixLoc = -1
    private var uRotMatrixLoc = -1
    private var uLumaCoeffsLoc = -1
    private var uLimitedRangeLoc = -1
    private var aPosLoc = -1
    private var aTexLoc = -1

    private val texMatrix = FloatArray(16)
    private val rotMatrix = FloatArray(16)
    private val queryW = IntArray(1)
    private val queryH = IntArray(1)

    @Volatile private var viewWidth = 0
    @Volatile private var viewHeight = 0
    @Volatile private var videoWidth = 0
    @Volatile private var videoHeight = 0
    @Volatile private var pixelWidthHeightRatio = 1f
    @Volatile private var unappliedRotation = 0
    @Volatile private var userRotationDeg = 0f
    private var targetUserRotationDeg = 0
    private var rotationAnimator: ValueAnimator? = null
    private val glRenderPending = AtomicBoolean(false)
    @Volatile private var resizeMode = PlayerOrientationLogic.ResizeMode.FIT
    @Volatile private var colorStandard = 0
    @Volatile private var colorRange = 0

    private val quadBuffer: FloatBuffer = ByteBuffer
        .allocateDirect(QUAD_DATA.size * 4)
        .order(ByteOrder.nativeOrder())
        .asFloatBuffer()
        .apply {
            put(QUAD_DATA)
            position(0)
        }

    init {
        isOpaque = true
        surfaceTextureListener = this
    }

    fun currentDecoderSurface(): Surface? = decoderSurface

    fun updateVideoSize(
        width: Int,
        height: Int,
        rotationDegrees: Int = 0,
        sar: Float = 1f
    ) {
        if (width <= 0 || height <= 0) return
        val safeSar = if (sar > 0f && sar.isFinite()) sar else 1f
        val normRot = PlayerOrientationLogic.normalizeRotation(rotationDegrees)
        val changed = videoWidth != width ||
            videoHeight != height ||
            unappliedRotation != normRot ||
            pixelWidthHeightRatio != safeSar
        videoWidth = width
        videoHeight = height
        unappliedRotation = normRot
        pixelWidthHeightRatio = safeSar
        if (changed) {
            glHandler?.post { renderIfReady(updateTex = false) }
        }
    }

    internal fun updateResizeMode(mode: PlayerOrientationLogic.ResizeMode) {
        if (resizeMode != mode) {
            resizeMode = mode
            glHandler?.post { renderIfReady(updateTex = false) }
        }
    }

    fun updateColorParams(standard: Int, range: Int) {
        val changed = colorStandard != standard || colorRange != range
        colorStandard = standard
        colorRange = range
        if (changed) {
            AppLog.i("[DV] shader color params: colorStandard=$standard colorRange=$range video=${videoWidth}x${videoHeight}")
            requestGlRedraw()
        }
    }

    /**
     * GL 线程 60/120fps 丝滑画面内旋转（零 EGL 重建、零视图重排）：
     * 动画驱动 [userRotationDeg] 与视口自适应比例连续插值，杜比视界 Profile 5 全程零卡顿零变色。
     */
    fun setAnimatedRotation(targetDeg: Int, reduceMotion: Boolean = false) {
        if (targetDeg == targetUserRotationDeg && rotationAnimator == null) return
        val prevTarget = targetUserRotationDeg
        targetUserRotationDeg = targetDeg
        val startDeg = userRotationDeg

        rotationAnimator?.cancel()
        rotationAnimator = null

        if (reduceMotion || abs(targetDeg - startDeg) < 0.01f) {
            userRotationDeg = targetDeg.toFloat()
            requestGlRedraw()
            return
        }

        val animator = ValueAnimator.ofFloat(startDeg, targetDeg.toFloat()).apply {
            duration = if (abs(targetDeg - prevTarget) >= 180) 360L else 320L
            interpolator = ROTATE_INTERPOLATOR
            addUpdateListener { anim ->
                userRotationDeg = anim.animatedValue as Float
                requestGlRedraw()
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
                        userRotationDeg = targetDeg.toFloat()
                        requestGlRedraw()
                    }
                }
            })
        }
        rotationAnimator = animator
        animator.start()
    }

    /** 极速抓取当前 GLES 渲染帧快照（供横竖屏切换旋转弧覆盖层使用） */
    fun captureFrameSnapshot(maxSide: Int = 720): Bitmap? {
        if (!isAvailable || width <= 0 || height <= 0) return null
        return runCatching {
            val aspect = (width.toFloat() / height.toFloat()).coerceIn(0.1f, 10f)
            val (snapW, snapH) = if (aspect >= 1f) {
                maxSide to (maxSide / aspect).roundToInt().coerceIn(1, maxSide)
            } else {
                (maxSide * aspect).roundToInt().coerceIn(1, maxSide) to maxSide
            }
            getBitmap(snapW, snapH)
        }.getOrNull()
    }

    /** 返回当前杜比视界渲染画面在视图坐标系内的真实矩形（扣除黑边） */
    fun activeVideoBoundsInView(): RectF {
        val vw = width
        val vh = height
        if (vw <= 0 || vh <= 0) return RectF()
        val rot = PlayerOrientationLogic.normalizeRotation(unappliedRotation + userRotationDeg.roundToInt())
        val vp = PlayerOrientationLogic.computeViewport(
            viewWidth = vw,
            viewHeight = vh,
            videoWidth = videoWidth,
            videoHeight = videoHeight,
            unappliedRotationDegrees = rot,
            pixelWidthHeightRatio = pixelWidthHeightRatio,
            resizeMode = resizeMode
        )
        return RectF(
            vp.x.toFloat(),
            (vh - vp.y - vp.height).toFloat(),
            (vp.x + vp.width).toFloat(),
            (vh - vp.y).toFloat()
        )
    }

    /** 2.4.1 (#3)：抓取 1/8 级微缩 GLES 色调映射后帧（~57KB），供 DV Profile 5 实时毛玻璃底图使用 */
    fun captureMicroFrame(maxSide: Int = 160, reuseTarget: Bitmap? = null): Bitmap? {
        if (!isAttachedToWindow || !isAvailable || width <= 0 || height <= 0) return null
        return runCatching {
            val side = maxSide.coerceAtLeast(32)
            val aspect = (width.toFloat() / height.toFloat()).coerceIn(0.1f, 10f)
            val (snapW, snapH) = if (aspect >= 1f) {
                side to (side / aspect).roundToInt().coerceIn(1, side)
            } else {
                (side * aspect).roundToInt().coerceIn(1, side) to side
            }
            if (reuseTarget != null && !reuseTarget.isRecycled &&
                reuseTarget.isMutable &&
                reuseTarget.width == snapW && reuseTarget.height == snapH
            ) {
                getBitmap(reuseTarget)
            } else {
                getBitmap(snapW, snapH)
            }
        }.getOrNull()
    }

    private fun requestGlRedraw() {
        val h = glHandler ?: return
        if (glRenderPending.compareAndSet(false, true)) {
            h.post {
                glRenderPending.set(false)
                renderIfReady(updateTex = false)
            }
        }
    }

    override fun onDetachedFromWindow() {
        rotationAnimator?.cancel()
        rotationAnimator = null
        super.onDetachedFromWindow()
    }

    override fun onSurfaceTextureAvailable(surface: SurfaceTexture, width: Int, height: Int) {
        viewWidth = width
        viewHeight = height
        outputSurfaceTexture = surface
        val thread = HandlerThread("DvGlRenderer").apply { start() }
        val handler = Handler(thread.looper)
        glThread = thread
        glHandler = handler
        handler.post { initGl(surface) }
    }

    override fun onSurfaceTextureSizeChanged(surface: SurfaceTexture, width: Int, height: Int) {
        val changed = viewWidth != width || viewHeight != height
        viewWidth = width
        viewHeight = height
        outputSurfaceTexture = surface
        if (changed) {
            AppLog.i("[DV] surfaceChanged view=${width}x${height} video=${videoWidth}x${videoHeight} unappliedRot=$unappliedRotation")
        }
        glHandler?.post {
            ensureEglSurfaceMatchesView(surface, width, height)
            renderIfReady(updateTex = false)
        }
    }

    override fun onSurfaceTextureDestroyed(surface: SurfaceTexture): Boolean {
        rotationAnimator?.cancel()
        rotationAnimator = null
        decoderSurface?.let { s -> runCatching { onDecoderSurfaceDestroyed?.invoke(s) } }
        val handler = glHandler
        val thread = glThread
        glHandler = null
        glThread = null
        if (handler != null) {
            val latch = CountDownLatch(1)
            handler.post {
                releaseGl()
                latch.countDown()
            }
            runCatching { latch.await(600, TimeUnit.MILLISECONDS) }
        }
        thread?.quitSafely()
        return true
    }

    override fun onSurfaceTextureUpdated(surface: SurfaceTexture) = Unit

    private fun initGl(outputSurfaceTexture: SurfaceTexture) {
        try {
            eglDisplay = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
            val version = IntArray(2)
            check(EGL14.eglInitialize(eglDisplay, version, 0, version, 1)) { "eglInitialize 失败" }

            val configAttribs = intArrayOf(
                EGL14.EGL_RED_SIZE, 8,
                EGL14.EGL_GREEN_SIZE, 8,
                EGL14.EGL_BLUE_SIZE, 8,
                EGL14.EGL_ALPHA_SIZE, 8,
                EGL14.EGL_RENDERABLE_TYPE, EGL14.EGL_OPENGL_ES2_BIT,
                EGL14.EGL_NONE
            )
            val configs = arrayOfNulls<EGLConfig>(1)
            val numConfigs = IntArray(1)
            check(EGL14.eglChooseConfig(eglDisplay, configAttribs, 0, configs, 0, 1, numConfigs, 0) && numConfigs[0] > 0) {
                "eglChooseConfig 失败"
            }
            val config = configs[0]!!
            eglConfig = config

            val ctxAttribs = intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, 2, EGL14.EGL_NONE)
            eglContext = EGL14.eglCreateContext(eglDisplay, config, EGL14.EGL_NO_CONTEXT, ctxAttribs, 0)
            check(eglContext != EGL14.EGL_NO_CONTEXT) { "eglCreateContext 失败" }

            eglSurface = EGL14.eglCreateWindowSurface(
                eglDisplay, config, outputSurfaceTexture, intArrayOf(EGL14.EGL_NONE), 0
            )
            check(eglSurface != EGL14.EGL_NO_SURFACE) { "eglCreateWindowSurface 失败" }
            check(EGL14.eglMakeCurrent(eglDisplay, eglSurface, eglSurface, eglContext)) { "eglMakeCurrent 失败" }

            program = buildProgram(VERTEX_SHADER, FRAGMENT_SHADER)
            aPosLoc = GLES20.glGetAttribLocation(program, "aPosition")
            aTexLoc = GLES20.glGetAttribLocation(program, "aTexCoord")
            uTexMatrixLoc = GLES20.glGetUniformLocation(program, "uTexMatrix")
            uRotMatrixLoc = GLES20.glGetUniformLocation(program, "uRotMatrix")
            uLumaCoeffsLoc = GLES20.glGetUniformLocation(program, "uLumaCoeffs")
            uLimitedRangeLoc = GLES20.glGetUniformLocation(program, "uLimitedRange")

            val tex = IntArray(1)
            GLES20.glGenTextures(1, tex, 0)
            oesTexId = tex[0]
            GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, oesTexId)
            GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
            GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
            GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
            GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)

            val st = SurfaceTexture(oesTexId)
            st.setOnFrameAvailableListener({ renderIfReady(updateTex = true) }, glHandler)
            decoderSt = st
            val surf = Surface(st)
            decoderSurface = surf
            AppLog.i("[Player] DV Profile 5 GLES IPTPQc2→sRGB 渲染管线已就绪（view=${viewWidth}x${viewHeight}）")
            post { onDecoderSurfaceReady?.invoke(surf) }
        } catch (t: Throwable) {
            AppLog.e("[Player] DV Profile 5 GLES 初始化失败：${t.message}")
            releaseGl()
        }
    }

    /**
     * 横竖屏切换时主动校验 EGLWindowSurface 底层缓冲尺寸：
     * 部分 GPU（Adreno/Mali/SwiftShader）在暂停或大尺寸翻转时不会在下次 swap 前更新 EGL_WIDTH/HEIGHT，
     * 若不一致则立刻重建窗口 EGLSurface（保留 EGLContext/OES 纹理/解码器，零断流、零拉伸）。
     */
    private fun ensureEglSurfaceMatchesView(surface: SurfaceTexture, targetW: Int, targetH: Int) {
        if (eglDisplay == EGL14.EGL_NO_DISPLAY || eglContext == EGL14.EGL_NO_CONTEXT) return
        val cfg = eglConfig ?: return
        if (targetW <= 0 || targetH <= 0) return
        if (eglSurface != EGL14.EGL_NO_SURFACE) {
            EGL14.eglQuerySurface(eglDisplay, eglSurface, EGL14.EGL_WIDTH, queryW, 0)
            EGL14.eglQuerySurface(eglDisplay, eglSurface, EGL14.EGL_HEIGHT, queryH, 0)
            if (queryW[0] == targetW && queryH[0] == targetH) return
            AppLog.i("[DV] eglSurface resize mismatch egl=${queryW[0]}x${queryH[0]} -> view=${targetW}x${targetH}, recreating EGLSurface")
            EGL14.eglMakeCurrent(eglDisplay, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT)
            EGL14.eglDestroySurface(eglDisplay, eglSurface)
            eglSurface = EGL14.EGL_NO_SURFACE
        }
        runCatching { surface.setDefaultBufferSize(targetW, targetH) }
        val next = EGL14.eglCreateWindowSurface(eglDisplay, cfg, surface, intArrayOf(EGL14.EGL_NONE), 0)
        if (next != EGL14.EGL_NO_SURFACE && EGL14.eglMakeCurrent(eglDisplay, next, next, eglContext)) {
            eglSurface = next
        } else {
            AppLog.e("[DV] recreate EGLWindowSurface failed for ${targetW}x${targetH}")
        }
    }

    private fun renderIfReady(updateTex: Boolean) {
        if (eglDisplay == EGL14.EGL_NO_DISPLAY || eglSurface == EGL14.EGL_NO_SURFACE || program == 0) return
        val st = decoderSt ?: return
        if (updateTex) {
            runCatching {
                st.updateTexImage()
                st.getTransformMatrix(texMatrix)
                hasFrame = true
            }.onFailure { return }
        }
        if (!hasFrame) return

        EGL14.eglQuerySurface(eglDisplay, eglSurface, EGL14.EGL_WIDTH, queryW, 0)
        EGL14.eglQuerySurface(eglDisplay, eglSurface, EGL14.EGL_HEIGHT, queryH, 0)
        val vw = (if (queryW[0] > 0) queryW[0] else viewWidth).coerceAtLeast(1)
        val vh = (if (queryH[0] > 0) queryH[0] else viewHeight).coerceAtLeast(1)

        // 先全屏清黑，再按视频真实宽高比设置视口（FIT / ZOOM / FILL）
        GLES20.glViewport(0, 0, vw, vh)
        GLES20.glClearColor(0f, 0f, 0f, 1f)
        GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT)

        val rot = PlayerOrientationLogic.normalizeRotation(unappliedRotation)
        val uRot = userRotationDeg
        val hasContinuousUserRot = abs(uRot % 360f) > 0.001f

        val vp = PlayerOrientationLogic.computeViewport(
            viewWidth = vw,
            viewHeight = vh,
            videoWidth = videoWidth,
            videoHeight = videoHeight,
            unappliedRotationDegrees = rot,
            pixelWidthHeightRatio = pixelWidthHeightRatio,
            resizeMode = resizeMode
        )

        if (!hasContinuousUserRot) {
            GLES20.glViewport(vp.x, vp.y, vp.width, vp.height)
            Matrix.setIdentityM(rotMatrix, 0)
            if (rot != 0) Matrix.rotateM(rotMatrix, 0, -rot.toFloat(), 0f, 0f, 1f)
        } else {
            // 任意角度连续旋转：全视口绘制 + 像素空间等比内接缩放矩阵，零裁切零变形
            GLES20.glViewport(0, 0, vw, vh)
            val rawAspect = if (videoWidth > 0 && videoHeight > 0) {
                (videoWidth.toFloat() * pixelWidthHeightRatio) / videoHeight.toFloat()
            } else {
                vw.toFloat() / vh.toFloat()
            }
            val totalDeg = rot.toFloat() + uRot
            val fitScale = VideoSurfaceContainer.computeInscribedFitScale(
                parentW = vw.toFloat(),
                parentH = vh.toFloat(),
                rawAspect = rawAspect,
                rotationDeg = totalDeg
            )
            Matrix.setIdentityM(rotMatrix, 0)
            Matrix.scaleM(rotMatrix, 0, 1f / vw.toFloat(), 1f / vh.toFloat(), 1f)
            Matrix.rotateM(rotMatrix, 0, -totalDeg, 0f, 0f, 1f)
            Matrix.scaleM(rotMatrix, 0, rawAspect * fitScale, fitScale, 1f)
        }

        val texRot = PlayerOrientationLogic.detectTexMatrixRotation(texMatrix)
        if (vw != lastLogVw || vh != lastLogVh || videoWidth != lastLogVidW || videoHeight != lastLogVidH ||
            rot != lastLogRot || texRot != lastLogTexRot || vp.width != lastLogVpW || vp.height != lastLogVpH ||
            resizeMode != lastLogMode
        ) {
            lastLogVw = vw
            lastLogVh = vh
            lastLogVidW = videoWidth
            lastLogVidH = videoHeight
            lastLogRot = rot
            lastLogTexRot = texRot
            lastLogVpW = vp.width
            lastLogVpH = vp.height
            lastLogMode = resizeMode
            AppLog.i(
                "[DV] surfaceSize=${vw}x${vh} videoSize=${videoWidth}x${videoHeight} " +
                    "sar=${"%.3f".format(pixelWidthHeightRatio)} unappliedRot=$rot texMatrixRot=$texRot " +
                    "aspect=${"%.3f".format(vp.videoAspect)} viewport=${vp.x},${vp.y},${vp.width}x${vp.height} mode=$resizeMode"
            )
        }

        GLES20.glUseProgram(program)
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
        GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, oesTexId)

        GLES20.glUniformMatrix4fv(uRotMatrixLoc, 1, false, rotMatrix, 0)
        GLES20.glUniformMatrix4fv(uTexMatrixLoc, 1, false, texMatrix, 0)

        // 依据解码器实际输出的色彩标准选定逆转 YCbCr→RGB 的 (Kr, Kg, Kb)
        val (kr, kg, kb) = when (colorStandard) {
            MediaFormat.COLOR_STANDARD_BT709 -> Triple(0.2126f, 0.7152f, 0.0722f)
            MediaFormat.COLOR_STANDARD_BT2020 -> Triple(0.2627f, 0.6780f, 0.0593f)
            MediaFormat.COLOR_STANDARD_BT601_PAL, MediaFormat.COLOR_STANDARD_BT601_NTSC ->
                Triple(0.2990f, 0.5870f, 0.1140f)
            else -> {
                // 未标注时遵循 Android ColorUtils 默认：HD(>=720p) 用 BT.709，SD(<720p) 用 BT.601
                if (videoWidth >= 1280 || videoHeight >= 720) Triple(0.2126f, 0.7152f, 0.0722f)
                else Triple(0.2990f, 0.5870f, 0.1140f)
            }
        }
        GLES20.glUniform3f(uLumaCoeffsLoc, kr, kg, kb)
        val limited = if (colorRange == MediaFormat.COLOR_RANGE_LIMITED) 1f else 0f
        GLES20.glUniform1f(uLimitedRangeLoc, limited)

        quadBuffer.position(0)
        GLES20.glEnableVertexAttribArray(aPosLoc)
        GLES20.glVertexAttribPointer(aPosLoc, 2, GLES20.GL_FLOAT, false, 16, quadBuffer)

        quadBuffer.position(2)
        GLES20.glEnableVertexAttribArray(aTexLoc)
        GLES20.glVertexAttribPointer(aTexLoc, 2, GLES20.GL_FLOAT, false, 16, quadBuffer)

        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)

        GLES20.glDisableVertexAttribArray(aPosLoc)
        GLES20.glDisableVertexAttribArray(aTexLoc)
        EGL14.eglSwapBuffers(eglDisplay, eglSurface)
        if (!firstFrameNotified) {
            firstFrameNotified = true
            post { onFirstFrameRendered?.invoke() }
        }
    }

    private fun releaseGl() {
        hasFrame = false
        firstFrameNotified = false
        val surf = decoderSurface
        decoderSurface = null
        if (surf != null) {
            runCatching { surf.release() }
        }
        runCatching {
            decoderSt?.setOnFrameAvailableListener(null)
            decoderSt?.release()
        }
        decoderSt = null

        if (oesTexId != 0) {
            GLES20.glDeleteTextures(1, intArrayOf(oesTexId), 0)
            oesTexId = 0
        }
        if (program != 0) {
            GLES20.glDeleteProgram(program)
            program = 0
        }
        if (eglDisplay != EGL14.EGL_NO_DISPLAY) {
            EGL14.eglMakeCurrent(eglDisplay, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT)
            if (eglSurface != EGL14.EGL_NO_SURFACE) EGL14.eglDestroySurface(eglDisplay, eglSurface)
            if (eglContext != EGL14.EGL_NO_CONTEXT) EGL14.eglDestroyContext(eglDisplay, eglContext)
            EGL14.eglTerminate(eglDisplay)
        }
        eglSurface = EGL14.EGL_NO_SURFACE
        eglContext = EGL14.EGL_NO_CONTEXT
        eglDisplay = EGL14.EGL_NO_DISPLAY
        eglConfig = null
        outputSurfaceTexture = null
        lastLogVw = -1
        lastLogVh = -1
        lastLogMode = null
    }

    private fun buildProgram(vertexSrc: String, fragmentSrc: String): Int {
        val vs = compileShader(GLES20.GL_VERTEX_SHADER, vertexSrc)
        val fs = compileShader(GLES20.GL_FRAGMENT_SHADER, fragmentSrc)
        val prog = GLES20.glCreateProgram()
        GLES20.glAttachShader(prog, vs)
        GLES20.glAttachShader(prog, fs)
        GLES20.glLinkProgram(prog)
        val status = IntArray(1)
        GLES20.glGetProgramiv(prog, GLES20.GL_LINK_STATUS, status, 0)
        GLES20.glDeleteShader(vs)
        GLES20.glDeleteShader(fs)
        if (status[0] == 0) {
            val log = GLES20.glGetProgramInfoLog(prog)
            GLES20.glDeleteProgram(prog)
            error("GL program link failed: $log")
        }
        return prog
    }

    private fun compileShader(type: Int, src: String): Int {
        val shader = GLES20.glCreateShader(type)
        GLES20.glShaderSource(shader, src)
        GLES20.glCompileShader(shader)
        val status = IntArray(1)
        GLES20.glGetShaderiv(shader, GLES20.GL_COMPILE_STATUS, status, 0)
        if (status[0] == 0) {
            val log = GLES20.glGetShaderInfoLog(shader)
            GLES20.glDeleteShader(shader)
            error("GL shader compile failed: $log")
        }
        return shader
    }

    private companion object {
        val ROTATE_INTERPOLATOR = PathInterpolator(0.18f, 1f, 0.30f, 1f)

        // (x, y, u, v) triangle strip
        val QUAD_DATA = floatArrayOf(
            -1f, -1f, 0f, 0f,
             1f, -1f, 1f, 0f,
            -1f,  1f, 0f, 1f,
             1f,  1f, 1f, 1f
        )

        const val VERTEX_SHADER = """
            attribute vec4 aPosition;
            attribute vec4 aTexCoord;
            uniform mat4 uRotMatrix;
            uniform mat4 uTexMatrix;
            varying vec2 vTexCoord;
            void main() {
                gl_Position = uRotMatrix * aPosition;
                vTexCoord = (uTexMatrix * aTexCoord).xy;
            }
        """

        const val FRAGMENT_SHADER = """
            #extension GL_OES_EGL_image_external : require
            precision highp float;

            uniform samplerExternalOES uTexture;
            uniform vec3 uLumaCoeffs;
            uniform float uLimitedRange;
            varying vec2 vTexCoord;

            vec3 pqEotf(vec3 v) {
                vec3 n = clamp(v, 0.0, 1.0);
                const float invM1 = 6.277394636;
                const float invM2 = 0.0126833135;
                const float c1 = 0.8359375;
                const float c2 = 18.8515625;
                const float c3 = 18.6875;
                vec3 np = pow(max(n, vec3(1e-7)), vec3(invM2));
                vec3 num = max(np - c1, vec3(0.0));
                vec3 den = max(c2 - c3 * np, vec3(1e-6));
                vec3 ratio = num / den;
                return pow(max(ratio, vec3(1e-7)), vec3(invM1)) * step(vec3(1e-7), num);
            }

            vec3 linearToSrgb(vec3 c) {
                vec3 x = clamp(c, 0.0, 1.0);
                vec3 lo = 12.92 * x;
                vec3 hi = 1.055 * pow(max(x, vec3(1e-7)), vec3(1.0 / 2.4)) - 0.055;
                return mix(lo, hi, step(vec3(0.0031308), x));
            }

            void main() {
                // 1. 逆转 GPU 对 OES 纹理误用的 YCbCr→RGB，还原原始 (I, P, T)
                vec3 rgbWrong = texture2D(uTexture, vTexCoord).rgb;
                float kr = uLumaCoeffs.r;
                float kg = uLumaCoeffs.g;
                float kb = uLumaCoeffs.b;
                float y  = dot(rgbWrong, vec3(kr, kg, kb));
                float cb = (rgbWrong.b - y) / (2.0 * (1.0 - kb));
                float cr = (rgbWrong.r - y) / (2.0 * (1.0 - kr));
                if (uLimitedRange > 0.5) {
                    y  = y  * (219.0 / 255.0) + (16.0 / 255.0);
                    cb = cb * (224.0 / 255.0);
                    cr = cr * (224.0 / 255.0);
                }
                vec3 ipt = vec3(y, cb, cr);

                // 2. IPTPQc2 → 非线性 LMS'（libplacebo / ITU-R BT.2100 标准逆矩阵）
                vec3 lmsP = vec3(
                    dot(vec3(1.0,  0.097569,  0.205226), ipt),
                    dot(vec3(1.0, -0.113876,  0.133217), ipt),
                    dot(vec3(1.0,  0.032615, -0.676887), ipt)
                );

                // 3. ST.2084 PQ EOTF → 线性 LMS（1.0 = 10,000 nits）
                vec3 lmsLin = pqEotf(lmsP);

                // 4. 线性 LMS → 线性 BT.2020 RGB
                vec3 rgb2020 = vec3(
                    dot(vec3( 3.436607, -2.506452,  0.069845), lmsLin),
                    dot(vec3(-0.791330,  1.983600, -0.192271), lmsLin),
                    dot(vec3(-0.025950, -0.098914,  1.124864), lmsLin)
                );

                // 5. 线性 BT.2020 → 线性 BT.709 / sRGB 色域
                vec3 rgb709 = vec3(
                    dot(vec3( 1.6604910, -0.5876411, -0.0728499), rgb2020),
                    dot(vec3(-0.1245505,  1.1328999, -0.0083494), rgb2020),
                    dot(vec3(-0.0181508, -0.1005789,  1.1187297), rgb2020)
                );
                rgb709 = max(rgb709, vec3(0.0));

                // 6. 以 203 nits 为参考白的保色相肩部色调映射（<=172 nits 完全线性，高光平滑滚降）
                vec3 scaled = rgb709 * (10000.0 / 203.0);
                float lum = dot(scaled, vec3(0.2126, 0.7152, 0.0722));
                if (lum > 0.85) {
                    float mapped = 0.85 + 0.15 * (1.0 - exp(-(lum - 0.85) / 0.15));
                    scaled *= (mapped / max(lum, 1e-6));
                }

                // 7. sRGB OETF
                gl_FragColor = vec4(linearToSrgb(scaled), 1.0);
            }
        """
    }
}
