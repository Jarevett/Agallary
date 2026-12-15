package com.agallary.decode

import android.graphics.Bitmap
import android.graphics.SurfaceTexture
import android.opengl.EGL14
import android.opengl.EGLConfig
import android.opengl.EGLContext
import android.opengl.EGLDisplay
import android.opengl.EGLSurface
import android.opengl.GLES11Ext
import android.opengl.GLES20
import android.view.Surface
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * 把解码器输出（Surface）用 GPU 转成 Bitmap，绕开 ImageReader。
 *
 * 为什么不用 ImageReader：实测 Xiaomi 25102RKBEC（Android 17）上，凡是由 MediaCodec
 * 产出的 `YUV_420_888` 图像，读 `image.planes` 一律在 `nativeCreatePlanes` 里
 * `NewDirectByteBuffer(nullptr, 1)` 触发 CheckJNI abort（SIGABRT，整个进程死）。
 * 给 ImageReader 显式加 `USAGE_CPU_READ_OFTEN`、换 `acquireNextImage` 都没用。
 *
 * GL 这条路的额外好处：
 * · YUV→RGB 由驱动在采样 external texture 时完成，不用 CPU 逐像素算；
 * · 缩放在 viewport 里免费完成 —— 8K 直接渲染成位图预算内的尺寸。
 *
 * 【Alpha 为什么要"先快照、再合成"】
 * 8K AVIF 的主图和 Alpha 辅助图各是一路 AV1 流。实测这台机同时开两个 8K 解码器时，
 * 第二个实例几秒后会失效（`Invalid to call at Released state`），所以改成串行：
 * 解 Alpha → 渲到普通纹理做快照 → 释放解码器 → 解主图 → 用两张纹理合成。
 *
 * 线程约束：`init()` / `update*()` / `renderAndRead()` / `release()` 必须在**同一个线程**
 * 调用；这段代码自己创建 EGL 上下文，不要嵌在别人的 GL 线程里。
 */
class GlFrameReader(
    private val srcWidth: Int,
    private val srcHeight: Int,
    private val dstWidth: Int,
    private val dstHeight: Int
) {

    /** 读回时每次处理的行数：一行 6109 像素约 24KB，512 行约 12MB */
    private val bandRows = 512

    private var display: EGLDisplay = EGL14.EGL_NO_DISPLAY
    private var context: EGLContext = EGL14.EGL_NO_CONTEXT
    private var eglSurface: EGLSurface = EGL14.EGL_NO_SURFACE

    private var colorTexture = 0
    private var colorSt: SurfaceTexture? = null
    private var colorSurface: Surface? = null
    private val colorFrameLock = Object()
    @Volatile private var colorFrameReady = false

    private var alphaTexture = 0
    private var alphaSt: SurfaceTexture? = null
    private var alphaSurface: Surface? = null
    private val alphaFrameLock = Object()
    @Volatile private var alphaFrameReady = false

    private var callbackThread: android.os.HandlerThread? = null
    private var callbackHandler: android.os.Handler? = null

    /** 合成用：输出纹理 + 其 FBO */
    private var outTexture = 0
    private var outFbo = 0

    /** Alpha 快照纹理（普通 2D 纹理；无 Alpha 时是 1×1 全白） */
    private var snapshotTexture = 0
    private var snapshotFbo = 0

    private var compositeProgram = 0
    private var snapshotProgram = 0

    private var aPos = 0
    private var aTex = 0
    private var uTexMatrix = 0
    private var uSampler = 0
    private var uAlphaSampler = 0

    private var snapAPos = 0
    private var snapATex = 0
    private var snapTexMatrix = 0
    private var snapSampler = 0

    private val colorMatrix = FloatArray(16)
    private val alphaMatrix = FloatArray(16)

    private val vertexBuf = ByteBuffer
        .allocateDirect(QUAD_POS.size * 4)
        .order(ByteOrder.nativeOrder())
        .asFloatBuffer()
        .apply {
            put(QUAD_POS)
            position(0)
        }
    private val texBuf = ByteBuffer
        .allocateDirect(QUAD_TEX.size * 4)
        .order(ByteOrder.nativeOrder())
        .asFloatBuffer()
        .apply {
            put(QUAD_TEX)
            position(0)
        }

    /** 主图解码器的输出 surface */
    val surface: Surface get() = colorSurface ?: error("GlFrameReader 未初始化")

    /** Alpha 辅助图的输出 surface；`init(withAlpha = true)` 后才可用 */
    val alphaOutputSurface: Surface? get() = alphaSurface

    fun init(withAlpha: Boolean) {
        display = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
        check(display != EGL14.EGL_NO_DISPLAY) { "拿不到 EGL Display" }
        val version = IntArray(2)
        check(EGL14.eglInitialize(display, version, 0, version, 1)) {
            "eglInitialize 失败：0x${Integer.toHexString(EGL14.eglGetError())}"
        }

        val configAttribs = intArrayOf(
            EGL14.EGL_RENDERABLE_TYPE, EGL14.EGL_OPENGL_ES2_BIT,
            EGL14.EGL_RED_SIZE, 8,
            EGL14.EGL_GREEN_SIZE, 8,
            EGL14.EGL_BLUE_SIZE, 8,
            EGL14.EGL_ALPHA_SIZE, 8,
            EGL14.EGL_SURFACE_TYPE, EGL14.EGL_PBUFFER_BIT,
            EGL14.EGL_NONE
        )
        val configs = arrayOfNulls<EGLConfig>(1)
        val count = IntArray(1)
        check(EGL14.eglChooseConfig(display, configAttribs, 0, configs, 0, 1, count, 0) && count[0] > 0) {
            "没有可用的 EGLConfig：0x${Integer.toHexString(EGL14.eglGetError())}"
        }
        val config = configs[0]!!

        context = EGL14.eglCreateContext(
            display, config, EGL14.EGL_NO_CONTEXT,
            intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, 2, EGL14.EGL_NONE), 0
        )
        check(context != EGL14.EGL_NO_CONTEXT) {
            "eglCreateContext 失败：0x${Integer.toHexString(EGL14.eglGetError())}"
        }
        eglSurface = EGL14.eglCreatePbufferSurface(
            display, config,
            intArrayOf(EGL14.EGL_WIDTH, 1, EGL14.EGL_HEIGHT, 1, EGL14.EGL_NONE), 0
        )
        check(eglSurface != EGL14.EGL_NO_SURFACE) {
            "eglCreatePbufferSurface 失败：0x${Integer.toHexString(EGL14.eglGetError())}"
        }
        check(EGL14.eglMakeCurrent(display, eglSurface, eglSurface, context)) {
            "eglMakeCurrent 失败：0x${Integer.toHexString(EGL14.eglGetError())}"
        }

        compositeProgram = buildProgram(VERTEX_SHADER, FRAGMENT_COMPOSITE)
        aPos = GLES20.glGetAttribLocation(compositeProgram, "aPos")
        aTex = GLES20.glGetAttribLocation(compositeProgram, "aTex")
        uTexMatrix = GLES20.glGetUniformLocation(compositeProgram, "uTexMatrix")
        uSampler = GLES20.glGetUniformLocation(compositeProgram, "uTex")
        uAlphaSampler = GLES20.glGetUniformLocation(compositeProgram, "uAlpha")

        snapshotProgram = buildProgram(VERTEX_SHADER, FRAGMENT_ALPHA_SNAPSHOT)
        snapAPos = GLES20.glGetAttribLocation(snapshotProgram, "aPos")
        snapATex = GLES20.glGetAttribLocation(snapshotProgram, "aTex")
        snapTexMatrix = GLES20.glGetUniformLocation(snapshotProgram, "uTexMatrix")
        snapSampler = GLES20.glGetUniformLocation(snapshotProgram, "uTex")

        val cbThread = android.os.HandlerThread("gl-frame-cb").apply { start() }
        val cbHandler = android.os.Handler(cbThread.looper)
        callbackThread = cbThread
        callbackHandler = cbHandler

        val ids = IntArray(1)
        GLES20.glGenTextures(1, ids, 0)
        colorTexture = ids[0]
        bindOesTexture(colorTexture)
        colorSt = SurfaceTexture(colorTexture).apply {
            setDefaultBufferSize(srcWidth, srcHeight)
            setOnFrameAvailableListener({
                synchronized(colorFrameLock) {
                    colorFrameReady = true
                    colorFrameLock.notifyAll()
                }
            }, cbHandler)
        }
        colorSurface = Surface(colorSt)

        GLES20.glGenTextures(1, ids, 0)
        outTexture = ids[0]
        alloc2dTexture(outTexture, dstWidth, dstHeight)
        outFbo = createFbo(outTexture)

        // Alpha 快照：有 Alpha 时按输出尺寸分配；没有就 1×1 全白（合成时 alpha 恒为 1）
        GLES20.glGenTextures(1, ids, 0)
        snapshotTexture = ids[0]
        if (withAlpha) {
            alloc2dTexture(snapshotTexture, dstWidth, dstHeight)
            snapshotFbo = createFbo(snapshotTexture)
            // 先填成全白：万一 Alpha 那一路解不出来，合成时就是"不透明"，
            // 而不是一张全透明的黑图（降级也要降得能看）
            GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, snapshotFbo)
            GLES20.glClearColor(1f, 1f, 1f, 1f)
            GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT)
            GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, 0)

            GLES20.glGenTextures(1, ids, 0)
            alphaTexture = ids[0]
            bindOesTexture(alphaTexture)
            alphaSt = SurfaceTexture(alphaTexture).apply {
                setDefaultBufferSize(srcWidth, srcHeight)
                setOnFrameAvailableListener({
                    synchronized(alphaFrameLock) {
                        alphaFrameReady = true
                        alphaFrameLock.notifyAll()
                    }
                }, cbHandler)
            }
            alphaSurface = Surface(alphaSt)
        } else {
            alloc2dTexture(
                snapshotTexture, 1, 1,
                byteArrayOf(0xFF.toByte(), 0xFF.toByte(), 0xFF.toByte(), 0xFF.toByte())
            )
        }

        val err = GLES20.glGetError()
        check(err == GLES20.GL_NO_ERROR) { "GL 初始化出错：0x${Integer.toHexString(err)}" }
    }

    /** 等主图的帧到纹理上 */
    fun updateColor(timeoutMs: Long): Boolean {
        val st = colorSt ?: return false
        if (!awaitTexture(st, timeoutMs)) return false
        st.getTransformMatrix(colorMatrix)
        return true
    }

    /** 复用解码器出下一块前清空到达标记（在 releaseOutputBuffer(idx, true) 之前调用） */
    fun resetColorFrameReady() {
        synchronized(colorFrameLock) { colorFrameReady = false }
    }

    /** 严格等待 onFrameAvailable 回调后再 updateTexImage，确保复用 SurfaceTexture 时绝不读到上一块旧帧 */
    fun awaitNewColorFrame(timeoutMs: Long): Boolean {
        val deadline = android.os.SystemClock.elapsedRealtime() + timeoutMs
        synchronized(colorFrameLock) {
            while (!colorFrameReady) {
                val left = deadline - android.os.SystemClock.elapsedRealtime()
                if (left <= 0L) return false
                colorFrameLock.wait(left)
            }
            colorFrameReady = false
        }
        val st = colorSt ?: return false
        st.updateTexImage()
        st.getTransformMatrix(colorMatrix)
        return true
    }

    /** 等 Alpha 辅助图的帧到纹理上 */
    fun updateAlpha(timeoutMs: Long): Boolean {
        val st = alphaSt ?: return false
        if (!awaitTexture(st, timeoutMs)) return false
        st.getTransformMatrix(alphaMatrix)
        return true
    }

    /** 复位 Alpha 纹理到达标记 */
    fun resetAlphaFrameReady() {
        synchronized(alphaFrameLock) { alphaFrameReady = false }
    }

    /** 严格等待 Alpha onFrameAvailable 回调后再 updateTexImage */
    fun awaitNewAlphaFrame(timeoutMs: Long): Boolean {
        val deadline = android.os.SystemClock.elapsedRealtime() + timeoutMs
        synchronized(alphaFrameLock) {
            while (!alphaFrameReady) {
                val left = deadline - android.os.SystemClock.elapsedRealtime()
                if (left <= 0L) return false
                alphaFrameLock.wait(left)
            }
            alphaFrameReady = false
        }
        val st = alphaSt ?: return false
        st.updateTexImage()
        st.getTransformMatrix(alphaMatrix)
        return true
    }

    /** 兼容旧调用：能等到的那几路都更新一遍 */
    fun update(timeoutMs: Long): Boolean {
        if (!updateColor(timeoutMs)) return false
        if (alphaSt != null && !updateAlpha(timeoutMs)) return false
        return true
    }

    /** 把 Alpha 辅助图渲染到快照纹理（之后就能释放 Alpha 解码器） */
    fun snapshotAlpha() {
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, snapshotFbo)
        GLES20.glViewport(0, 0, dstWidth, dstHeight)
        GLES20.glDisable(GLES20.GL_BLEND)
        GLES20.glClearColor(1f, 1f, 1f, 1f)
        GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT)

        GLES20.glUseProgram(snapshotProgram)
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
        GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, alphaTexture)
        GLES20.glUniform1i(snapSampler, 0)
        GLES20.glUniformMatrix4fv(snapTexMatrix, 1, false, alphaMatrix, 0)
        GLES20.glEnableVertexAttribArray(snapAPos)
        GLES20.glVertexAttribPointer(snapAPos, 2, GLES20.GL_FLOAT, false, 0, vertexBuf)
        GLES20.glEnableVertexAttribArray(snapATex)
        GLES20.glVertexAttribPointer(snapATex, 2, GLES20.GL_FLOAT, false, 0, texBuf)
        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
        GLES20.glDisableVertexAttribArray(snapAPos)
        GLES20.glDisableVertexAttribArray(snapATex)
        GLES20.glFinish()
    }

    /** 渲染到输出纹理并分带读回成位图 */
    fun renderAndRead(): Bitmap {
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, outFbo)
        GLES20.glViewport(0, 0, dstWidth, dstHeight)
        GLES20.glDisable(GLES20.GL_BLEND)
        GLES20.glClearColor(0f, 0f, 0f, 1f)
        GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT)

        GLES20.glUseProgram(compositeProgram)
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
        GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, colorTexture)
        GLES20.glUniform1i(uSampler, 0)
        GLES20.glUniformMatrix4fv(uTexMatrix, 1, false, colorMatrix, 0)

        GLES20.glActiveTexture(GLES20.GL_TEXTURE1)
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, snapshotTexture)
        GLES20.glUniform1i(uAlphaSampler, 1)

        GLES20.glEnableVertexAttribArray(aPos)
        GLES20.glVertexAttribPointer(aPos, 2, GLES20.GL_FLOAT, false, 0, vertexBuf)
        GLES20.glEnableVertexAttribArray(aTex)
        GLES20.glVertexAttribPointer(aTex, 2, GLES20.GL_FLOAT, false, 0, texBuf)
        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
        GLES20.glDisableVertexAttribArray(aPos)
        GLES20.glDisableVertexAttribArray(aTex)
        GLES20.glFinish()

        val bitmap = Bitmap.createBitmap(dstWidth, dstHeight, Bitmap.Config.ARGB_8888)
        val band = minOf(bandRows, dstHeight)
        val buffer = ByteBuffer.allocateDirect(dstWidth * band * 4).order(ByteOrder.nativeOrder())
        var fallbackInts: IntArray? = null
        var y = 0
        while (y < dstHeight) {
            val rows = minOf(band, dstHeight - y)
            buffer.clear()
            GLES20.glReadPixels(0, y, dstWidth, rows, GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, buffer)
            if (!HdrNativeDecoder.copyRgbaBandToBitmap(buffer, bitmap, y, rows)) {
                val ints = fallbackInts ?: IntArray(dstWidth * band).also { fallbackInts = it }
                buffer.rewind()
                val count = dstWidth * rows
                buffer.asIntBuffer().get(ints, 0, count)
                // 回退分支：把预乘 RGBA (0xAABBGGRR) 转为 setPixels 期望的 ARGB (0xAARRGGBB)
                for (i in 0 until count) {
                    val p = ints[i]
                    val r = p and 0xFF
                    val g = (p ushr 8) and 0xFF
                    val b = (p ushr 16) and 0xFF
                    val a = (p ushr 24) and 0xFF
                    ints[i] = (a shl 24) or (r shl 16) or (g shl 8) or b
                }
                bitmap.setPixels(ints, 0, dstWidth, 0, y, dstWidth, rows)
            }
            y += rows
        }
        return bitmap
    }

    /** 一步到位（诊断用）：等帧 + 渲染 + 读回 */
    fun read(timeoutMs: Long): Bitmap? {
        if (!update(timeoutMs)) return null
        if (alphaSt != null) snapshotAlpha()
        return renderAndRead()
    }

    fun release() {
        runCatching { colorSurface?.release() }
        runCatching { alphaSurface?.release() }
        runCatching { colorSt?.release() }
        runCatching { alphaSt?.release() }
        colorSurface = null
        alphaSurface = null
        colorSt = null
        alphaSt = null
        if (compositeProgram != 0) runCatching { GLES20.glDeleteProgram(compositeProgram) }
        if (snapshotProgram != 0) runCatching { GLES20.glDeleteProgram(snapshotProgram) }
        if (outFbo != 0) runCatching { GLES20.glDeleteFramebuffers(1, intArrayOf(outFbo), 0) }
        if (snapshotFbo != 0) runCatching { GLES20.glDeleteFramebuffers(1, intArrayOf(snapshotFbo), 0) }
        val textures = intArrayOf(colorTexture, alphaTexture, outTexture, snapshotTexture)
        if (textures.any { it != 0 }) runCatching { GLES20.glDeleteTextures(4, textures, 0) }
        compositeProgram = 0
        snapshotProgram = 0
        colorTexture = 0
        alphaTexture = 0
        outTexture = 0
        snapshotTexture = 0
        outFbo = 0
        snapshotFbo = 0
        if (display != EGL14.EGL_NO_DISPLAY) {
            runCatching {
                EGL14.eglMakeCurrent(
                    display, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT
                )
            }
            runCatching { EGL14.eglDestroySurface(display, eglSurface) }
            runCatching { EGL14.eglDestroyContext(display, context) }
            runCatching { EGL14.eglTerminate(display) }
        }
        display = EGL14.EGL_NO_DISPLAY
        context = EGL14.EGL_NO_CONTEXT
        eglSurface = EGL14.EGL_NO_SURFACE
        runCatching { callbackThread?.quitSafely() }
        callbackThread = null
        callbackHandler = null
    }

    private fun alloc2dTexture(id: Int, width: Int, height: Int, pixels: ByteArray? = null) {
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, id)
        GLES20.glTexImage2D(
            GLES20.GL_TEXTURE_2D, 0, GLES20.GL_RGBA, width, height, 0,
            GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE,
            pixels?.let { ByteBuffer.wrap(it) }
        )
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)
    }

    private fun createFbo(texture: Int): Int {
        val ids = IntArray(1)
        GLES20.glGenFramebuffers(1, ids, 0)
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, ids[0])
        GLES20.glFramebufferTexture2D(
            GLES20.GL_FRAMEBUFFER, GLES20.GL_COLOR_ATTACHMENT0, GLES20.GL_TEXTURE_2D, texture, 0
        )
        val status = GLES20.glCheckFramebufferStatus(GLES20.GL_FRAMEBUFFER)
        check(status == GLES20.GL_FRAMEBUFFER_COMPLETE) {
            "FBO 不完整：0x${Integer.toHexString(status)}（${dstWidth}×${dstHeight}）"
        }
        return ids[0]
    }

    private fun bindOesTexture(id: Int) {
        GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, id)
        GLES20.glTexParameteri(
            GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR
        )
        GLES20.glTexParameteri(
            GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR
        )
        GLES20.glTexParameteri(
            GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE
        )
        GLES20.glTexParameteri(
            GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE
        )
    }

    private fun awaitTexture(st: SurfaceTexture, timeoutMs: Long): Boolean {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (true) {
            try {
                st.updateTexImage()
                return true
            } catch (t: Throwable) {
                if (System.currentTimeMillis() > deadline) return false
                Thread.sleep(2)
            }
        }
    }

    // ---------------------------------------------------------------- 着色器

    private fun buildProgram(vertex: String, fragment: String): Int {
        val vs = compile(GLES20.GL_VERTEX_SHADER, vertex)
        val fs = compile(GLES20.GL_FRAGMENT_SHADER, fragment)
        val p = GLES20.glCreateProgram()
        GLES20.glAttachShader(p, vs)
        GLES20.glAttachShader(p, fs)
        GLES20.glLinkProgram(p)
        val status = IntArray(1)
        GLES20.glGetProgramiv(p, GLES20.GL_LINK_STATUS, status, 0)
        if (status[0] != GLES20.GL_TRUE) {
            val log = GLES20.glGetProgramInfoLog(p)
            GLES20.glDeleteProgram(p)
            throw IllegalStateException("着色器链接失败：$log")
        }
        GLES20.glDeleteShader(vs)
        GLES20.glDeleteShader(fs)
        return p
    }

    private fun compile(type: Int, source: String): Int {
        val shader = GLES20.glCreateShader(type)
        GLES20.glShaderSource(shader, source)
        GLES20.glCompileShader(shader)
        val status = IntArray(1)
        GLES20.glGetShaderiv(shader, GLES20.GL_COMPILE_STATUS, status, 0)
        if (status[0] != GLES20.GL_TRUE) {
            val log = GLES20.glGetShaderInfoLog(shader)
            GLES20.glDeleteShader(shader)
            throw IllegalStateException("着色器编译失败：$log")
        }
        return shader
    }

    private companion object {
        /**
         * 顶点位置相对常规写法上下翻转：SurfaceTexture 的变换矩阵里已经带了垂直翻转，
         * 再翻一次才能让图像第一行落在 FBO 的 y=0 处 —— 这样 glReadPixels 从 y 往上
         * 读出来的行序就是位图从上往下的行序（实测不翻会得到上下颠倒的图）。
         */
        val QUAD_POS = floatArrayOf(
            -1f, 1f,
            1f, 1f,
            -1f, -1f,
            1f, -1f
        )
        val QUAD_TEX = floatArrayOf(
            0f, 0f,
            1f, 0f,
            0f, 1f,
            1f, 1f
        )

        const val VERTEX_SHADER = """
            attribute vec4 aPos;
            attribute vec4 aTex;
            uniform mat4 uTexMatrix;
            varying vec2 vTex;
            void main() {
                gl_Position = aPos;
                vTex = (uTexMatrix * aTex).xy;
            }
        """

        /**
         * 采样 external texture 时驱动已经把 YUV 转成 RGB；
         * 直接输出 Android ARGB_8888 底层原生内存序（预乘 RGBA 字节序），
         * 由 nativeCopyRgbaBandToBitmap 单次 memcpy 写入 Bitmap，零 Java IntArray 与逐像素交换。
         */
        const val FRAGMENT_COMPOSITE = """
            #extension GL_OES_EGL_image_external : require
            precision mediump float;
            varying vec2 vTex;
            uniform samplerExternalOES uTex;
            uniform sampler2D uAlpha;
            void main() {
                vec4 c = texture2D(uTex, vTex);
                float a = texture2D(uAlpha, vTex).r;
                gl_FragColor = vec4(c.rgb * a, a);
            }
        """

        /** Alpha 辅助图是单色 AV1 流，采样出来三个通道相同，取红通道即可 */
        const val FRAGMENT_ALPHA_SNAPSHOT = """
            #extension GL_OES_EGL_image_external : require
            precision mediump float;
            varying vec2 vTex;
            uniform samplerExternalOES uTex;
            void main() {
                float a = texture2D(uTex, vTex).r;
                gl_FragColor = vec4(a, a, a, 1.0);
            }
        """
    }
}
