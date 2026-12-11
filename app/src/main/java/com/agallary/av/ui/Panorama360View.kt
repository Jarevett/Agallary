package com.agallary.av.ui

import android.content.Context
import android.graphics.Bitmap
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.opengl.GLES20
import android.opengl.GLSurfaceView
import android.opengl.GLUtils
import android.opengl.Matrix
import android.os.Build
import android.view.GestureDetector
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.Surface
import android.view.WindowManager
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.agallary.meta.PanoramaInfo
import com.agallary.meta.PanoramaMath
import com.agallary.util.AppLog
import com.agallary.util.DevicePerfTier
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import java.nio.ShortBuffer
import javax.microedition.khronos.egl.EGLConfig
import javax.microedition.khronos.opengles.GL10
import kotlin.math.abs
import kotlin.math.exp

/** 检查设备是否具备可用于 360° 陀螺仪视角的旋转矢量传感器 */
fun hasPanoramaGyroSensor(context: Context): Boolean {
    val sm = context.getSystemService(Context.SENSOR_SERVICE) as? SensorManager ?: return false
    return sm.getDefaultSensor(Sensor.TYPE_ROTATION_VECTOR) != null ||
        sm.getDefaultSensor(Sensor.TYPE_GAME_ROTATION_VECTOR) != null
}

/**
 * 零依赖 OpenGL ES 2.0 360° 球面全景交互视图：
 * - 单指拖动自由旋转（360° 无缝偏航 + ±85° 俯仰钳位 + 惯性滑动衰减）
 * - 双指捏合缩放视野 FOV（35°–110°）
 * - 双击平滑复位至初始视角（GPano InitialViewHeading/Pitch/FOV）
 * - 单击透传回调切换顶/底栏显隐
 * - 可选陀螺仪联动（支持横竖屏坐标系重映射，无传感器时自动隐藏）
 * - 自动按 `GL_MAX_TEXTURE_SIZE` 与设备内存档位安全降采样上传纹理，杜绝 8K/12K OOM 与黑屏
 */
@Composable
fun Panorama360View(
    bitmap: Bitmap,
    panoramaInfo: PanoramaInfo?,
    gyroEnabled: Boolean,
    onSingleTap: () -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val latestOnSingleTap by rememberUpdatedState(onSingleTap)

    val initYaw = panoramaInfo?.initialHeadingDeg ?: 0f
    val initPitch = panoramaInfo?.initialPitchDeg ?: 0f
    val initFov = panoramaInfo?.initialHorizontalFovDeg ?: PanoramaMath.DEFAULT_FOV_DEG
    val maxTexCap = remember(context) {
        if (DevicePerfTier.isLowRam(context)) 4096 else 8192
    }

    val glView = remember(context) {
        PanoramaGlSurfaceView(
            context = context,
            maxTextureCap = maxTexCap,
            initialYawDeg = initYaw,
            initialPitchDeg = initPitch,
            initialFovDeg = initFov,
            onSingleTap = { latestOnSingleTap() }
        )
    }

    LaunchedEffect(bitmap) {
        glView.setPanoramaBitmap(bitmap)
    }

    LaunchedEffect(initYaw, initPitch, initFov) {
        glView.setInitialPose(initYaw, initPitch, initFov)
    }

    LaunchedEffect(gyroEnabled) {
        glView.setGyroEnabled(gyroEnabled)
    }

    DisposableEffect(lifecycleOwner, glView) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_RESUME -> glView.onHostResume()
                Lifecycle.Event.ON_PAUSE -> glView.onHostPause()
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        glView.onHostResume()
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            glView.onHostPause()
            glView.releaseResources()
        }
    }

    AndroidView(
        factory = { glView },
        modifier = modifier
    )
}

private class PanoramaGlSurfaceView(
    context: Context,
    maxTextureCap: Int,
    initialYawDeg: Float,
    initialPitchDeg: Float,
    initialFovDeg: Float,
    private val onSingleTap: () -> Unit
) : GLSurfaceView(context), SensorEventListener {

    private val renderer = PanoramaSphereRenderer(
        maxTextureCap = maxTextureCap,
        initYawDeg = initialYawDeg,
        initPitchDeg = initialPitchDeg,
        initFovDeg = initialFovDeg,
        onRenderModeRequest = { continuous ->
            post {
                renderMode = if (continuous) RENDERMODE_CONTINUOUSLY else RENDERMODE_WHEN_DIRTY
                if (!continuous) requestRender()
            }
        }
    )

    private val sensorManager = context.getSystemService(Context.SENSOR_SERVICE) as? SensorManager
    private val rotationSensor: Sensor? =
        sensorManager?.getDefaultSensor(Sensor.TYPE_ROTATION_VECTOR)
            ?: sensorManager?.getDefaultSensor(Sensor.TYPE_GAME_ROTATION_VECTOR)

    private var gyroEnabled = false
    private var gyroRegistered = false
    private var hostResumed = false
    private var gyroBaselineSet = false
    private var gyroBaseAzimuth = 0f
    private var gyroBasePitch = 0f
    private var gyroStartYaw = 0f
    private var gyroStartPitch = 0f
    private val rotMatrix = FloatArray(9)
    private val remappedMatrix = FloatArray(9)
    private val orientationAngles = FloatArray(3)

    private var isScaling = false

    private val scaleDetector = ScaleGestureDetector(
        context,
        object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
            override fun onScaleBegin(detector: ScaleGestureDetector): Boolean {
                isScaling = true
                renderer.stopFling()
                return true
            }

            override fun onScale(detector: ScaleGestureDetector): Boolean {
                val factor = detector.scaleFactor
                if (factor.isFinite() && factor > 0.01f) {
                    renderer.scaleFov(factor)
                    requestRender()
                }
                return true
            }

            override fun onScaleEnd(detector: ScaleGestureDetector) {
                isScaling = false
            }
        }
    )

    private val gestureDetector = GestureDetector(
        context,
        object : GestureDetector.SimpleOnGestureListener() {
            override fun onDown(e: MotionEvent): Boolean {
                renderer.stopFling()
                return true
            }

            override fun onScroll(
                e1: MotionEvent?,
                e2: MotionEvent,
                distanceX: Float,
                distanceY: Float
            ): Boolean {
                if (isScaling) return false
                val w = width.coerceAtLeast(1).toFloat()
                val h = height.coerceAtLeast(1).toFloat()
                // 按当前 FOV 映射像素位移到球面角度，手感与直接抓取球面完全 1:1 跟手
                val fov = renderer.currentFovDeg
                val aspect = w / h
                val degPerPxY = fov / h
                val degPerPxX = (fov * aspect) / w
                // distanceX = prevX - curX：手指向左滑 distanceX > 0 → 视角向右转 (+yaw)
                // distanceY = prevY - curY：手指向下滑 distanceY < 0 → 视角向上抬 (+pitch)
                renderer.dragBy(distanceX * degPerPxX, -distanceY * degPerPxY)
                if (gyroEnabled) {
                    // 陀螺仪开启时允许手指水平修正朝向基准
                    gyroBaselineSet = false
                }
                requestRender()
                return true
            }

            override fun onFling(
                e1: MotionEvent?,
                e2: MotionEvent,
                velocityX: Float,
                velocityY: Float
            ): Boolean {
                if (isScaling) return false
                val w = width.coerceAtLeast(1).toFloat()
                val h = height.coerceAtLeast(1).toFloat()
                val fov = renderer.currentFovDeg
                val aspect = w / h
                val degPerPxY = fov / h
                val degPerPxX = (fov * aspect) / w
                // velocityX < 0（向左甩）→ +yaw 惯性；velocityY > 0（向下甩）→ +pitch 惯性
                renderer.startFling(
                    velYawDegPerSec = -velocityX * degPerPxX * 0.65f,
                    velPitchDegPerSec = velocityY * degPerPxY * 0.65f
                )
                return true
            }

            override fun onSingleTapConfirmed(e: MotionEvent): Boolean {
                onSingleTap()
                return true
            }

            override fun onDoubleTap(e: MotionEvent): Boolean {
                gyroBaselineSet = false
                renderer.animateResetToInitial()
                return true
            }
        }
    )

    init {
        setEGLContextClientVersion(2)
        preserveEGLContextOnPause = true
        setRenderer(renderer)
        renderMode = RENDERMODE_WHEN_DIRTY
    }

    fun setPanoramaBitmap(bitmap: Bitmap) {
        renderer.setBitmap(bitmap)
        requestRender()
    }

    fun setInitialPose(yawDeg: Float, pitchDeg: Float, fovDeg: Float) {
        renderer.setInitialPose(yawDeg, pitchDeg, fovDeg)
        requestRender()
    }

    fun setGyroEnabled(enabled: Boolean) {
        if (gyroEnabled == enabled) return
        gyroEnabled = enabled
        gyroBaselineSet = false
        updateSensorRegistration()
    }

    fun onHostResume() {
        hostResumed = true
        runCatching { onResume() }
        updateSensorRegistration()
        requestRender()
    }

    fun onHostPause() {
        hostResumed = false
        unregisterGyro()
        runCatching { onPause() }
    }

    fun releaseResources() {
        unregisterGyro()
        queueEvent { renderer.releaseGl() }
    }

    private fun updateSensorRegistration() {
        if (gyroEnabled && hostResumed && rotationSensor != null && sensorManager != null) {
            if (!gyroRegistered) {
                gyroBaselineSet = false
                gyroRegistered = sensorManager.registerListener(
                    this,
                    rotationSensor,
                    SensorManager.SENSOR_DELAY_GAME
                )
            }
        } else {
            unregisterGyro()
        }
    }

    private fun unregisterGyro() {
        val sm = sensorManager
        if (gyroRegistered && sm != null) {
            runCatching { sm.unregisterListener(this) }
            gyroRegistered = false
        }
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        // 在 360° 球面交互中阻止外层 HorizontalPager 抢夺左右拖动事件
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN, MotionEvent.ACTION_MOVE -> {
                parent?.requestDisallowInterceptTouchEvent(true)
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                parent?.requestDisallowInterceptTouchEvent(false)
            }
        }
        scaleDetector.onTouchEvent(event)
        gestureDetector.onTouchEvent(event)
        return true
    }

    override fun onSensorChanged(event: SensorEvent) {
        if (!gyroEnabled) return
        SensorManager.getRotationMatrixFromVector(rotMatrix, event.values)
        val displayRot = currentDisplayRotation()
        when (displayRot) {
            Surface.ROTATION_90 -> SensorManager.remapCoordinateSystem(
                rotMatrix, SensorManager.AXIS_Y, SensorManager.AXIS_MINUS_X, remappedMatrix
            )
            Surface.ROTATION_180 -> SensorManager.remapCoordinateSystem(
                rotMatrix, SensorManager.AXIS_MINUS_X, SensorManager.AXIS_MINUS_Y, remappedMatrix
            )
            Surface.ROTATION_270 -> SensorManager.remapCoordinateSystem(
                rotMatrix, SensorManager.AXIS_MINUS_Y, SensorManager.AXIS_X, remappedMatrix
            )
            else -> System.arraycopy(rotMatrix, 0, remappedMatrix, 0, 9)
        }
        // 设备竖握观看时以相机背对屏幕方向（-Z）作为视线基准
        val viewMatrix = FloatArray(9)
        SensorManager.remapCoordinateSystem(
            remappedMatrix, SensorManager.AXIS_X, SensorManager.AXIS_Z, viewMatrix
        )
        SensorManager.getOrientation(viewMatrix, orientationAngles)
        val azimuthDeg = Math.toDegrees(orientationAngles[0].toDouble()).toFloat()
        val pitchDeg = -Math.toDegrees(orientationAngles[1].toDouble()).toFloat()

        if (!gyroBaselineSet) {
            gyroBaselineSet = true
            gyroBaseAzimuth = azimuthDeg
            gyroBasePitch = pitchDeg
            gyroStartYaw = renderer.currentYawDeg
            gyroStartPitch = renderer.currentPitchDeg
            return
        }
        val dYaw = azimuthDeg - gyroBaseAzimuth
        val dPitch = pitchDeg - gyroBasePitch
        renderer.setOrientation(gyroStartYaw + dYaw, gyroStartPitch + dPitch)
        requestRender()
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit

    @Suppress("DEPRECATION")
    private fun currentDisplayRotation(): Int = runCatching {
        if (Build.VERSION.SDK_INT >= 30) {
            context.display?.rotation ?: Surface.ROTATION_0
        } else {
            (context.getSystemService(Context.WINDOW_SERVICE) as? WindowManager)
                ?.defaultDisplay?.rotation ?: Surface.ROTATION_0
        }
    }.getOrDefault(Surface.ROTATION_0)
}

private class PanoramaSphereRenderer(
    private val maxTextureCap: Int,
    initYawDeg: Float,
    initPitchDeg: Float,
    initFovDeg: Float,
    private val onRenderModeRequest: (continuous: Boolean) -> Unit
) : GLSurfaceView.Renderer {

    @Volatile var currentYawDeg: Float = PanoramaMath.wrapYaw(initYawDeg)
        private set
    @Volatile var currentPitchDeg: Float = PanoramaMath.clampPitch(initPitchDeg)
        private set
    @Volatile var currentFovDeg: Float = PanoramaMath.clampFov(initFovDeg)
        private set

    @Volatile private var targetInitYaw = currentYawDeg
    @Volatile private var targetInitPitch = currentPitchDeg
    @Volatile private var targetInitFov = currentFovDeg

    @Volatile private var pendingBitmap: Bitmap? = null
    @Volatile private var bitmapDirty = false

    // 惯性与双击复位动画状态（同步锁保护跨线程访问）
    private val animLock = Any()
    private var velYaw = 0f
    private var velPitch = 0f
    private var flinging = false
    private var resetting = false
    private var lastFrameNs = 0L
    private var continuousRequested = false

    private val mesh = PanoramaMath.generateSphereMesh(latBands = 48, lonBands = 96)
    private val vertexBuffer: FloatBuffer = ByteBuffer
        .allocateDirect(mesh.vertices.size * 4)
        .order(ByteOrder.nativeOrder())
        .asFloatBuffer()
        .apply { put(mesh.vertices); position(0) }
    private val texCoordBuffer: FloatBuffer = ByteBuffer
        .allocateDirect(mesh.texCoords.size * 4)
        .order(ByteOrder.nativeOrder())
        .asFloatBuffer()
        .apply { put(mesh.texCoords); position(0) }
    private val indexBuffer: ShortBuffer = ByteBuffer
        .allocateDirect(mesh.indices.size * 2)
        .order(ByteOrder.nativeOrder())
        .asShortBuffer()
        .apply { put(mesh.indices); position(0) }

    private var programId = 0
    private var textureId = 0
    private var aPositionLoc = -1
    private var aTexCoordLoc = -1
    private var uMvpMatrixLoc = -1
    private var uTextureLoc = -1
    private var glMaxTextureSize = 4096
    private var viewportAspect = 1f

    private val projMatrix = FloatArray(16)
    private val viewMatrix = FloatArray(16)
    private val mvpMatrix = FloatArray(16)

    fun setBitmap(bitmap: Bitmap) {
        pendingBitmap = bitmap
        bitmapDirty = true
    }

    fun setInitialPose(yawDeg: Float, pitchDeg: Float, fovDeg: Float) {
        targetInitYaw = PanoramaMath.wrapYaw(yawDeg)
        targetInitPitch = PanoramaMath.clampPitch(pitchDeg)
        targetInitFov = PanoramaMath.clampFov(fovDeg)
    }

    fun dragBy(deltaYawDeg: Float, deltaPitchDeg: Float) {
        synchronized(animLock) {
            flinging = false
            resetting = false
            updateContinuousModeLocked(false)
            currentYawDeg = PanoramaMath.wrapYaw(currentYawDeg + deltaYawDeg)
            currentPitchDeg = PanoramaMath.clampPitch(currentPitchDeg + deltaPitchDeg)
        }
    }

    fun setOrientation(yawDeg: Float, pitchDeg: Float) {
        synchronized(animLock) {
            flinging = false
            resetting = false
            currentYawDeg = PanoramaMath.wrapYaw(yawDeg)
            currentPitchDeg = PanoramaMath.clampPitch(pitchDeg)
        }
    }

    fun scaleFov(scaleFactor: Float) {
        synchronized(animLock) {
            resetting = false
            currentFovDeg = PanoramaMath.clampFov(currentFovDeg / scaleFactor)
        }
    }

    fun startFling(velYawDegPerSec: Float, velPitchDegPerSec: Float) {
        if (abs(velYawDegPerSec) < 8f && abs(velPitchDegPerSec) < 8f) return
        synchronized(animLock) {
            velYaw = velYawDegPerSec.coerceIn(-480f, 480f)
            velPitch = velPitchDegPerSec.coerceIn(-360f, 360f)
            flinging = true
            resetting = false
            lastFrameNs = System.nanoTime()
            updateContinuousModeLocked(true)
        }
    }

    fun stopFling() {
        synchronized(animLock) {
            if (flinging || resetting) {
                flinging = false
                resetting = false
                velYaw = 0f
                velPitch = 0f
                updateContinuousModeLocked(false)
            }
        }
    }

    fun animateResetToInitial() {
        synchronized(animLock) {
            flinging = false
            velYaw = 0f
            velPitch = 0f
            resetting = true
            lastFrameNs = System.nanoTime()
            updateContinuousModeLocked(true)
        }
    }

    private fun updateContinuousModeLocked(needContinuous: Boolean) {
        if (continuousRequested != needContinuous) {
            continuousRequested = needContinuous
            onRenderModeRequest(needContinuous)
        }
    }

    override fun onSurfaceCreated(gl: GL10?, config: EGLConfig?) {
        GLES20.glClearColor(0f, 0f, 0f, 1f)
        GLES20.glDisable(GLES20.GL_CULL_FACE)
        GLES20.glDisable(GLES20.GL_DEPTH_TEST)

        val maxTex = IntArray(1)
        GLES20.glGetIntegerv(GLES20.GL_MAX_TEXTURE_SIZE, maxTex, 0)
        glMaxTextureSize = maxTex[0].takeIf { it > 0 }?.coerceAtMost(maxTextureCap) ?: 4096

        programId = buildProgram(VERTEX_SHADER, FRAGMENT_SHADER)
        aPositionLoc = GLES20.glGetAttribLocation(programId, "aPosition")
        aTexCoordLoc = GLES20.glGetAttribLocation(programId, "aTexCoord")
        uMvpMatrixLoc = GLES20.glGetUniformLocation(programId, "uMvpMatrix")
        uTextureLoc = GLES20.glGetUniformLocation(programId, "uTexture")

        val texIds = IntArray(1)
        GLES20.glGenTextures(1, texIds, 0)
        textureId = texIds[0]
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, textureId)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
        // S 方向使用 GL_REPEAT 让 0°/360° 经线无缝衔接，T 方向 GL_CLAMP_TO_EDGE 防止极点渗色
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_REPEAT)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)

        bitmapDirty = pendingBitmap != null
    }

    override fun onSurfaceChanged(gl: GL10?, width: Int, height: Int) {
        GLES20.glViewport(0, 0, width.coerceAtLeast(1), height.coerceAtLeast(1))
        viewportAspect = width.coerceAtLeast(1).toFloat() / height.coerceAtLeast(1).toFloat()
    }

    override fun onDrawFrame(gl: GL10?) {
        stepAnimation()
        if (bitmapDirty) {
            uploadPendingTexture()
        }

        GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT)
        if (programId == 0 || textureId == 0) return

        val yaw: Float
        val pitch: Float
        val fov: Float
        synchronized(animLock) {
            yaw = currentYawDeg
            pitch = currentPitchDeg
            fov = currentFovDeg
        }

        Matrix.perspectiveM(projMatrix, 0, fov, viewportAspect.coerceAtLeast(0.1f), 0.1f, 10f)
        Matrix.setIdentityM(viewMatrix, 0)
        Matrix.rotateM(viewMatrix, 0, -pitch, 1f, 0f, 0f)
        Matrix.rotateM(viewMatrix, 0, yaw, 0f, 1f, 0f)
        Matrix.multiplyMM(mvpMatrix, 0, projMatrix, 0, viewMatrix, 0)

        GLES20.glUseProgram(programId)
        GLES20.glUniformMatrix4fv(uMvpMatrixLoc, 1, false, mvpMatrix, 0)

        GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, textureId)
        GLES20.glUniform1i(uTextureLoc, 0)

        GLES20.glEnableVertexAttribArray(aPositionLoc)
        GLES20.glVertexAttribPointer(aPositionLoc, 3, GLES20.GL_FLOAT, false, 0, vertexBuffer)

        GLES20.glEnableVertexAttribArray(aTexCoordLoc)
        GLES20.glVertexAttribPointer(aTexCoordLoc, 2, GLES20.GL_FLOAT, false, 0, texCoordBuffer)

        GLES20.glDrawElements(GLES20.GL_TRIANGLES, mesh.indices.size, GLES20.GL_UNSIGNED_SHORT, indexBuffer)

        GLES20.glDisableVertexAttribArray(aPositionLoc)
        GLES20.glDisableVertexAttribArray(aTexCoordLoc)
    }

    private fun stepAnimation() {
        val now = System.nanoTime()
        synchronized(animLock) {
            if (!flinging && !resetting) return
            val dt = ((now - lastFrameNs) / 1_000_000_000.0f).coerceIn(0.001f, 0.05f)
            lastFrameNs = now
            if (flinging) {
                currentYawDeg = PanoramaMath.wrapYaw(currentYawDeg + velYaw * dt)
                currentPitchDeg = PanoramaMath.clampPitch(currentPitchDeg + velPitch * dt)
                val damping = exp(-4.8f * dt)
                velYaw *= damping
                velPitch *= damping
                if (abs(velYaw) < 2.5f && abs(velPitch) < 2.5f) {
                    flinging = false
                    velYaw = 0f
                    velPitch = 0f
                    updateContinuousModeLocked(false)
                }
            } else if (resetting) {
                val t = 1f - exp(-9.5f * dt)
                val yawDiff = shortestAngleDelta(currentYawDeg, targetInitYaw)
                val pitchDiff = targetInitPitch - currentPitchDeg
                val fovDiff = targetInitFov - currentFovDeg
                currentYawDeg = PanoramaMath.wrapYaw(currentYawDeg + yawDiff * t)
                currentPitchDeg = PanoramaMath.clampPitch(currentPitchDeg + pitchDiff * t)
                currentFovDeg = PanoramaMath.clampFov(currentFovDeg + fovDiff * t)
                if (abs(yawDiff) < 0.2f && abs(pitchDiff) < 0.2f && abs(fovDiff) < 0.2f) {
                    currentYawDeg = targetInitYaw
                    currentPitchDeg = targetInitPitch
                    currentFovDeg = targetInitFov
                    resetting = false
                    updateContinuousModeLocked(false)
                }
            }
        }
    }

    private fun shortestAngleDelta(fromDeg: Float, toDeg: Float): Float {
        var diff = (toDeg - fromDeg) % 360f
        if (diff > 180f) diff -= 360f
        if (diff < -180f) diff += 360f
        return diff
    }

    private fun uploadPendingTexture() {
        bitmapDirty = false
        val src = pendingBitmap ?: return
        if (src.isRecycled) return

        var tempCopy: Bitmap? = null
        var tempScaled: Bitmap? = null
        try {
            val softwareBmp = if (Build.VERSION.SDK_INT >= 26 && src.config == Bitmap.Config.HARDWARE) {
                src.copy(Bitmap.Config.ARGB_8888, false).also { tempCopy = it }
            } else {
                src
            }
            val (targetW, targetH) = PanoramaMath.clampTextureSize(
                softwareBmp.width,
                softwareBmp.height,
                glMaxTextureSize
            )
            val uploadBmp = if (targetW != softwareBmp.width || targetH != softwareBmp.height) {
                Bitmap.createScaledBitmap(softwareBmp, targetW, targetH, true).also { tempScaled = it }
            } else {
                softwareBmp
            }
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, textureId)
            GLUtils.texImage2D(GLES20.GL_TEXTURE_2D, 0, uploadBmp, 0)
            AppLog.i(
                "[Pano360] uploaded texture ${uploadBmp.width}x${uploadBmp.height} " +
                    "(src=${src.width}x${src.height}, maxTex=$glMaxTextureSize)"
            )
        } catch (t: Throwable) {
            AppLog.e("[Pano360] texture upload failed: ${t.message}")
        } finally {
            tempScaled?.recycle()
            tempCopy?.recycle()
        }
    }

    fun releaseGl() {
        if (textureId != 0) {
            GLES20.glDeleteTextures(1, intArrayOf(textureId), 0)
            textureId = 0
        }
        if (programId != 0) {
            GLES20.glDeleteProgram(programId)
            programId = 0
        }
        pendingBitmap = null
    }

    private fun compileShader(type: Int, src: String): Int {
        val shader = GLES20.glCreateShader(type)
        GLES20.glShaderSource(shader, src)
        GLES20.glCompileShader(shader)
        val ok = IntArray(1)
        GLES20.glGetShaderiv(shader, GLES20.GL_COMPILE_STATUS, ok, 0)
        if (ok[0] == 0) {
            val log = GLES20.glGetShaderInfoLog(shader)
            GLES20.glDeleteShader(shader)
            AppLog.e("[Pano360] shader compile failed: $log")
            return 0
        }
        return shader
    }

    private fun buildProgram(vsSrc: String, fsSrc: String): Int {
        val vs = compileShader(GLES20.GL_VERTEX_SHADER, vsSrc)
        val fs = compileShader(GLES20.GL_FRAGMENT_SHADER, fsSrc)
        if (vs == 0 || fs == 0) return 0
        val prog = GLES20.glCreateProgram()
        GLES20.glAttachShader(prog, vs)
        GLES20.glAttachShader(prog, fs)
        GLES20.glLinkProgram(prog)
        GLES20.glDeleteShader(vs)
        GLES20.glDeleteShader(fs)
        val ok = IntArray(1)
        GLES20.glGetProgramiv(prog, GLES20.GL_LINK_STATUS, ok, 0)
        if (ok[0] == 0) {
            val log = GLES20.glGetProgramInfoLog(prog)
            GLES20.glDeleteProgram(prog)
            AppLog.e("[Pano360] program link failed: $log")
            return 0
        }
        return prog
    }

    private companion object {
        const val VERTEX_SHADER = """
            uniform mat4 uMvpMatrix;
            attribute vec4 aPosition;
            attribute vec2 aTexCoord;
            varying vec2 vTexCoord;
            void main() {
                vTexCoord = aTexCoord;
                gl_Position = uMvpMatrix * aPosition;
            }
        """

        const val FRAGMENT_SHADER = """
            precision mediump float;
            uniform sampler2D uTexture;
            varying vec2 vTexCoord;
            void main() {
                gl_FragColor = texture2D(uTexture, vTexCoord);
            }
        """
    }
}
