package com.agallary.ui

import android.os.Build
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FloatExponentialDecaySpec
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.animateDecay
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.BlurEffect
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.TileMode
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import com.agallary.ui.theme.LocalGlass
import com.agallary.ui.theme.Motion
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * 可缩放图片：双指捏合橡皮筋缩放 + 弹簧归位、放大平滑惯性拖移、双击缓慢非线性精准缩放、
 * 可选下拉橡皮筋关闭手势。
 *
 * 性能零分配架构：
 * - 活跃手势（捏合/拖移/下拉）直接同步写原始 `mutableFloatStateOf`（零协程创建、零 Animatable/Mutex 锁）；
 * - 仅在双击缩放、松手弹簧归位、放大甩动惯性衰减时启动可随时打断的轻量 `animate()` 协程；
 * - 所有状态仅在 Canvas 绘制期读取，且 `onTransform == null` 时不启动 `snapshotFlow`，热路径零对象分配、零父级重组。
 */
@Composable
fun ZoomableImage(
    image: ImageBitmap?,
    modifier: Modifier = Modifier,
    /** 首帧模糊占位缩略图：主图尚未解码完成时先柔和模糊显示，就绪后无缝由模糊变清晰（零加载菊花） */
    previewImage: ImageBitmap? = null,
    /** 同一张媒体从缩略图→高清→原图原地无缝替换时保持不变的 key（不重置缩放与手势） */
    contentKey: android.net.Uri? = null,
    /** 动图（HEIC/JXL/WebP/GIF 序列）：非空时逐帧绘制它，忽略 [image] */
    drawable: android.graphics.drawable.Drawable? = null,
    /** 显示旋转角度（0/90/180/270），只影响显示 */
    rotation: Int = 0,
    /** 把当前的缩放倍数与平移量抛出去，好让实况视频层套用同一套变换 */
    onTransform: ((Float, Offset) -> Unit)? = null,
    /** 未放大时左滑 / 右滑（查看器翻页用）；放大后移到边缘继续横滑也会触发 */
    onSwipeLeft: (() -> Unit)? = null,
    onSwipeRight: (() -> Unit)? = null,
    canSwipeLeft: Boolean = true,
    canSwipeRight: Boolean = true,
    onSingleTap: () -> Unit = {},
    /** 动图每刷新一帧回调一次（查看器按需统计实时帧率） */
    onAnimFrame: (() -> Unit)? = null,
    /** 捏合/拖动进行中置 true、松手置 false（查看器拿它在手势期间暂停/降采样栏位实时模糊） */
    transforming: androidx.compose.runtime.MutableState<Boolean>? = null,
    /** 是否处于外层 HorizontalPager 管理：true 时未放大单指横滑不消费事件，由 Pager 1:1 跟手平滑切页 */
    pagerManaged: Boolean = false,
    /** 当前页是否为活跃页：划离视口后自动复位缩放到 1×，切回时干净整洁 */
    isActivePage: Boolean = true,
    /** 2 亿像素级超大图金字塔区域切块解码器（平台 BitmapRegionDecoder 与 AVIF 切块共用，需求 R6-4 & R6-5） */
    tiledDecoder: com.agallary.decode.TileDecoder? = null,
    /** 可选：未放大状态下向下拖动超过阈值触发关闭查看器（橡皮筋缩放 + 回调通知背景淡出） */
    onSwipeDownDismiss: (() -> Unit)? = null,
    /** 可选：下拉关闭进度 0f..1f，供外层同步淡出背景幕布与工具栏 */
    onDismissProgress: ((Float) -> Unit)? = null
) {
    val scope = rememberCoroutineScope()
    val reduceMotion = LocalGlass.current.reduceMotion
    val density = LocalDensity.current
    val resetKey: Any? = contentKey ?: image ?: previewImage
    val hasPrimaryContent = image != null || drawable != null

    // 2.3.0 缩略图「由模糊变清晰」平滑过渡：
    // 命中缓存首帧即有主图时 revealAnim 直接为 1f（零额外层与动画）；
    // 首帧仅缩略图时 revealAnim 从 0f 开始，主图解码完成即平滑淡入覆盖柔和模糊底图。
    val revealAnim = remember(resetKey) { Animatable(if (hasPrimaryContent) 1f else 0f) }
    LaunchedEffect(resetKey, hasPrimaryContent) {
        if (hasPrimaryContent && revealAnim.value < 0.999f) {
            revealAnim.animateTo(
                targetValue = 1f,
                animationSpec = Motion.standard(if (reduceMotion) Motion.REDUCE else Motion.MICRO)
            )
        } else if (!hasPrimaryContent && revealAnim.value > 0f) {
            revealAnim.snapTo(0f)
        }
    }

    val latestOnAnimFrame by rememberUpdatedState(onAnimFrame)
    val latestSwipeLeft by rememberUpdatedState(onSwipeLeft)
    val latestSwipeRight by rememberUpdatedState(onSwipeRight)
    val latestCanSwipeLeft by rememberUpdatedState(canSwipeLeft)
    val latestCanSwipeRight by rememberUpdatedState(canSwipeRight)
    val latestSingleTap by rememberUpdatedState(onSingleTap)
    val latestPagerManaged by rememberUpdatedState(pagerManaged)
    val latestSwipeDownDismiss by rememberUpdatedState(onSwipeDownDismiss)
    val latestDismissProgress by rememberUpdatedState(onDismissProgress)
    val latestReduceMotion by rememberUpdatedState(reduceMotion)

    // 动图每画一帧都会调 invalidateDrawable，这里用一个计数触发 Canvas 重绘
    var frameTick by remember(drawable) { mutableIntStateOf(0) }
    if (drawable != null) {
        val uiHandler = remember { android.os.Handler(android.os.Looper.getMainLooper()) }
        val callback = remember(drawable) {
            object : android.graphics.drawable.Drawable.Callback {
                override fun invalidateDrawable(who: android.graphics.drawable.Drawable) {
                    frameTick++
                    latestOnAnimFrame?.invoke()
                }
                override fun scheduleDrawable(
                    who: android.graphics.drawable.Drawable,
                    what: Runnable,
                    whenTime: Long
                ) {
                    uiHandler.postAtTime(what, who, whenTime)
                }
                override fun unscheduleDrawable(who: android.graphics.drawable.Drawable, what: Runnable) {
                    uiHandler.removeCallbacks(what)
                }
            }
        }
        DisposableEffect(drawable, callback, isActivePage) {
            drawable.callback = callback
            if (drawable is android.graphics.drawable.Animatable) {
                runCatching {
                    if (isActivePage) {
                        drawable.stop()
                        drawable.start()
                    } else if (drawable.isRunning) {
                        drawable.stop()
                    }
                }
            }
            onDispose {
                if (drawable is android.graphics.drawable.Animatable && drawable.isRunning) {
                    runCatching { drawable.stop() }
                }
                if (drawable.callback === callback) drawable.callback = null
            }
        }
    }

    val activeImage = image ?: previewImage
    val contentWidth = drawable?.intrinsicWidth ?: activeImage?.width ?: 0
    val contentHeight = drawable?.intrinsicHeight ?: activeImage?.height ?: 0
    val normRotation = ((rotation % 360) + 360) % 360
    val swapped = normRotation % 180 != 0
    val displayWidth = if (swapped) contentHeight else contentWidth
    val displayHeight = if (swapped) contentWidth else contentHeight

    // Req #4：照片 90° 旋转平滑非线性动画（换图立即对齐，同图旋转丝滑过渡角度与适配缩放）
    val rotationAnim = remember(resetKey, drawable) { Animatable(rotation.toFloat()) }
    LaunchedEffect(resetKey, drawable, rotation) {
        val target = rotation.toFloat()
        if (abs(rotationAnim.value - target) > 0.1f) {
            rotationAnim.animateTo(
                targetValue = target,
                animationSpec = if (latestReduceMotion) Motion.standard(Motion.REDUCE) else Motion.smooth(Motion.MEDIUM)
            )
        }
    }

    // 原始浮点状态（活跃手势同步直写零分配，仅在 Canvas 绘制期读取，零父级重组）
    var scale by remember(resetKey, drawable) { mutableFloatStateOf(1f) }
    var offsetX by remember(resetKey, drawable) { mutableFloatStateOf(0f) }
    var offsetY by remember(resetKey, drawable) { mutableFloatStateOf(0f) }
    var dismissY by remember(resetKey, drawable) { mutableFloatStateOf(0f) }
    var swipeOffsetX by remember(resetKey, drawable) { mutableFloatStateOf(0f) }
    var boxSize by remember { mutableStateOf(IntSize.Zero) }
    val animJobHolder = remember(resetKey, drawable) { arrayOf<Job?>(null) }

    fun cancelActiveAnim() {
        animJobHolder[0]?.cancel()
        animJobHolder[0] = null
    }

    DisposableEffect(resetKey, drawable) {
        onDispose {
            cancelActiveAnim()
            transforming?.value = false
        }
    }

    // 划离当前页后自动复位缩放与平移
    LaunchedEffect(isActivePage) {
        if (!isActivePage) {
            cancelActiveAnim()
            if (scale != 1f || offsetX != 0f || offsetY != 0f || dismissY != 0f) {
                scale = 1f
                offsetX = 0f
                offsetY = 0f
                dismissY = 0f
                swipeOffsetX = 0f
                transforming?.value = false
                latestDismissProgress?.invoke(0f)
            }
        }
    }

    // 仅当存在实况视频等变换监听方时才订阅 snapshotFlow（普通 50MP 大图零分配、零额外帧监听）
    if (onTransform != null) {
        val latestOnTransform by rememberUpdatedState(onTransform)
        LaunchedEffect(resetKey, drawable) {
            snapshotFlow {
                scale to Offset(offsetX, offsetY)
            }.collect { (s, off) ->
                latestOnTransform(s, off)
            }
        }
    }

    val fitScale = if (boxSize.width > 0 && boxSize.height > 0 && displayWidth > 0 && displayHeight > 0) {
        min(boxSize.width / displayWidth.toFloat(), boxSize.height / displayHeight.toFloat())
    } else {
        0f
    }
    val sourceW = tiledDecoder?.displayWidth ?: contentWidth
    val sourceH = tiledDecoder?.displayHeight ?: contentHeight
    val fullDisplayW = if (swapped) sourceH else sourceW
    val fullDisplayH = if (swapped) sourceW else sourceH
    val fullFitScale = if (boxSize.width > 0 && boxSize.height > 0 && fullDisplayW > 0 && fullDisplayH > 0) {
        min(boxSize.width / fullDisplayW.toFloat(), boxSize.height / fullDisplayH.toFloat())
    } else {
        fitScale
    }
    val maxScale = if (tiledDecoder != null && boxSize.width > 0 && boxSize.height > 0) {
        val srcMaxDim = max(sourceW, sourceH).toFloat()
        val viewMinDim = min(boxSize.width, boxSize.height).toFloat().coerceAtLeast(1f)
        max(6f, (srcMaxDim / viewMinDim) * 1.5f).coerceAtMost(32f)
    } else if (fitScale > 0f) {
        ((1f / fitScale) * 2f).coerceIn(6f, 20f)
    } else {
        8f
    }
    val oneToOne = if (fullFitScale > 0f) (1f / fullFitScale).coerceIn(1f, maxScale) else 1f

    fun maxPanX(s: Float): Float {
        if (boxSize.width == 0 || boxSize.height == 0) return 0f
        val w = boxSize.width.toFloat()
        val imgW = if (fitScale > 0f && displayWidth > 0) displayWidth * fitScale * s else w * s
        return max(0f, (imgW - w) / 2f)
    }

    fun maxPanY(s: Float): Float {
        if (boxSize.width == 0 || boxSize.height == 0) return 0f
        val h = boxSize.height.toFloat()
        val imgH = if (fitScale > 0f && displayHeight > 0) displayHeight * fitScale * s else h * s
        return max(0f, (imgH - h) / 2f)
    }

    Box(
        modifier = modifier
            .onSizeChanged { boxSize = it }
            .clipToBounds()
            .pointerInput(resetKey, drawable, oneToOne, maxScale, tiledDecoder) {
                detectTapGestures(
                    onTap = { latestSingleTap() },
                    onDoubleTap = { tapPos ->
                        cancelActiveAnim()
                        val startScale = scale
                        val startOx = offsetX
                        val startOy = offsetY
                        val nextScale = if (tiledDecoder != null && oneToOne > 5f) {
                            when {
                                startScale < 2.2f -> min(4f, oneToOne)
                                startScale < oneToOne * 0.85f -> oneToOne
                                else -> 1f
                            }
                        } else {
                            if (startScale > 1.2f) 1f else oneToOne.coerceAtLeast(2.5f).coerceAtMost(maxScale)
                        }
                        val targetOx: Float
                        val targetOy: Float
                        if (nextScale <= 1.01f) {
                            targetOx = 0f
                            targetOy = 0f
                        } else {
                            val cx = boxSize.width / 2f
                            val cy = boxSize.height / 2f
                            val ratio = nextScale / startScale.coerceAtLeast(1f)
                            val mx = maxPanX(nextScale)
                            val my = maxPanY(nextScale)
                            targetOx = ((tapPos.x - cx) * (1f - ratio) + startOx * ratio).coerceIn(-mx, mx)
                            targetOy = ((tapPos.y - cy) * (1f - ratio) + startOy * ratio).coerceIn(-my, my)
                        }
                        val spec = if (latestReduceMotion) {
                            Motion.standard<Float>(Motion.REDUCE)
                        } else {
                            Motion.smooth(Motion.MEDIUM)
                        }
                        if (transforming != null && !transforming.value) transforming.value = true
                        val job = scope.launch {
                            try {
                                animate(0f, 1f, animationSpec = spec) { frac, _ ->
                                    scale = startScale + (nextScale - startScale) * frac
                                    offsetX = startOx + (targetOx - startOx) * frac
                                    offsetY = startOy + (targetOy - startOy) * frac
                                }
                            } finally {
                                if (animJobHolder[0] === coroutineContext[Job]) {
                                    animJobHolder[0] = null
                                    transforming?.value = false
                                }
                            }
                        }
                        animJobHolder[0] = job
                    }
                )
            }
            .pointerInput(resetKey, drawable, maxScale, rotation, fitScale) {
                val decaySpec = FloatExponentialDecaySpec(frictionMultiplier = 2.4f)
                val dismissThresholdPx = 128.dp.toPx()

                awaitEachGesture {
                    val firstDown = awaitFirstDown(requireUnconsumed = false)
                    cancelActiveAnim()
                    val downTime = android.os.SystemClock.uptimeMillis()
                    val touchSlop = viewConfiguration.touchSlop
                    val velocityTracker = VelocityTracker()
                    velocityTracker.addPosition(firstDown.uptimeMillis, firstDown.position)

                    var totalDx = 0f
                    var totalDy = 0f
                    var maxPointers = 1
                    var pastSlop = false
                    var panningImage = false
                    var pullingDismiss = false
                    var handedOffToPager = false
                    var horizontalLocked = false
                    var overscrollLeft = 0f
                    var overscrollRight = 0f
                    var pressed: Boolean

                    do {
                        val event = awaitPointerEvent()
                        val canceled = event.changes.any { it.isConsumed }
                        if (canceled && !panningImage && !pullingDismiss && maxPointers == 1) {
                            handedOffToPager = true
                        }
                        val activePointers = event.changes.count { it.pressed }
                        maxPointers = max(maxPointers, event.changes.size)

                        if (activePointers >= 2) {
                            handedOffToPager = false
                            horizontalLocked = false
                            pullingDismiss = false
                            swipeOffsetX = 0f
                            val zoomChange = event.calculateZoom()
                            val panChange = event.calculatePan()
                            if (zoomChange != 1f || panChange != Offset.Zero) {
                                if (transforming != null && !transforming.value) transforming.value = true
                                val nextScale = (scale * zoomChange).coerceIn(0.82f, maxScale * 1.12f)
                                scale = nextScale
                                if (nextScale <= 1f) {
                                    offsetX = 0f
                                    offsetY = 0f
                                } else {
                                    val mx = maxPanX(nextScale)
                                    val my = maxPanY(nextScale)
                                    offsetX = (offsetX + panChange.x).coerceIn(-mx, mx)
                                    offsetY = (offsetY + panChange.y).coerceIn(-my, my)
                                }
                                if (dismissY != 0f) {
                                    dismissY = 0f
                                    latestDismissProgress?.invoke(0f)
                                }
                            }
                            event.changes.forEach { it.consume() }
                        } else if (activePointers == 1 && !handedOffToPager) {
                            val change = event.changes.firstOrNull { it.pressed } ?: event.changes.first()
                            velocityTracker.addPosition(change.uptimeMillis, change.position)
                            val panChange = change.positionChange()
                            if (panChange != Offset.Zero) {
                                totalDx += panChange.x
                                totalDy += panChange.y
                                val curScale = scale
                                val mx = maxPanX(curScale)
                                val my = maxPanY(curScale)

                                if (curScale > 1.02f) {
                                    if (!pastSlop) {
                                        if (abs(totalDx) > touchSlop || abs(totalDy) > touchSlop) {
                                            pastSlop = true
                                            val atLeftEdge = offsetX >= mx - 2f
                                            val atRightEdge = offsetX <= -mx + 2f
                                            val pushPrev = atLeftEdge && totalDx > 0f && abs(totalDx) > abs(totalDy) * 1.2f && latestCanSwipeRight
                                            val pushNext = atRightEdge && totalDx < 0f && abs(totalDx) > abs(totalDy) * 1.2f && latestCanSwipeLeft
                                            if (latestPagerManaged && (pushPrev || pushNext)) {
                                                handedOffToPager = true
                                            } else {
                                                panningImage = true
                                                if (transforming != null && !transforming.value) transforming.value = true
                                                offsetX = (offsetX + totalDx).coerceIn(-mx, mx)
                                                offsetY = (offsetY + totalDy).coerceIn(-my, my)
                                                change.consume()
                                            }
                                        }
                                    } else if (panningImage) {
                                        if (transforming != null && !transforming.value) transforming.value = true
                                        val nextX = (offsetX + panChange.x).coerceIn(-mx, mx)
                                        val nextY = (offsetY + panChange.y).coerceIn(-my, my)
                                        offsetX = nextX
                                        offsetY = nextY
                                        if (!latestPagerManaged) {
                                            if (panChange.x < 0f && nextX <= -mx + 2f) overscrollLeft += -panChange.x
                                            else if (panChange.x > 0f && nextX >= mx - 2f) overscrollRight += panChange.x
                                            else {
                                                if (panChange.x > 0f) overscrollLeft = 0f
                                                if (panChange.x < 0f) overscrollRight = 0f
                                            }
                                        }
                                        change.consume()
                                    }
                                } else if (latestSwipeDownDismiss != null &&
                                    !horizontalLocked &&
                                    (pullingDismiss || (totalDy > touchSlop * 1.4f && totalDy > abs(totalDx) * 1.5f))
                                ) {
                                    pullingDismiss = true
                                    if (transforming != null && !transforming.value) transforming.value = true
                                    val nextDy = (dismissY + panChange.y).coerceAtLeast(0f)
                                    dismissY = nextDy
                                    latestDismissProgress?.invoke((nextDy / (dismissThresholdPx * 2.2f)).coerceIn(0f, 1f))
                                    change.consume()
                                } else if (!latestPagerManaged) {
                                    if (!horizontalLocked && abs(totalDx) > touchSlop && abs(totalDx) > abs(totalDy) * 1.2f) {
                                        horizontalLocked = true
                                    }
                                    if (horizontalLocked && (latestSwipeLeft != null || latestSwipeRight != null)) {
                                        swipeOffsetX = when {
                                            totalDx < 0f && !latestCanSwipeLeft -> totalDx * 0.22f
                                            totalDx > 0f && !latestCanSwipeRight -> totalDx * 0.22f
                                            else -> totalDx
                                        }
                                    }
                                }
                            }
                        }

                        pressed = event.changes.any { it.pressed }
                    } while (pressed)

                    swipeOffsetX = 0f
                    var startedPostAnim = false

                    if (pullingDismiss) {
                        val velY = velocityTracker.calculateVelocity().y
                        val startDy = dismissY
                        if (startDy > dismissThresholdPx || (startDy > dismissThresholdPx * 0.45f && velY > 750f)) {
                            latestSwipeDownDismiss?.invoke()
                        } else {
                            startedPostAnim = true
                            val job = scope.launch {
                                try {
                                    animate(startDy, 0f, animationSpec = Motion.gentleSpring()) { v, _ ->
                                        dismissY = v
                                        latestDismissProgress?.invoke((v / (dismissThresholdPx * 2.2f)).coerceIn(0f, 1f))
                                    }
                                    latestDismissProgress?.invoke(0f)
                                } finally {
                                    if (animJobHolder[0] === coroutineContext[Job]) {
                                        animJobHolder[0] = null
                                        transforming?.value = false
                                    }
                                }
                            }
                            animJobHolder[0] = job
                        }
                    } else if (maxPointers >= 2) {
                        val startS = scale
                        val clampedS = startS.coerceIn(1f, maxScale)
                        val startOx = offsetX
                        val startOy = offsetY
                        val targetOx: Float
                        val targetOy: Float
                        if (clampedS <= 1.005f) {
                            targetOx = 0f
                            targetOy = 0f
                        } else {
                            val mx = maxPanX(clampedS)
                            val my = maxPanY(clampedS)
                            targetOx = startOx.coerceIn(-mx, mx)
                            targetOy = startOy.coerceIn(-my, my)
                        }
                        if (abs(startS - clampedS) > 0.002f ||
                            abs(startOx - targetOx) > 0.5f ||
                            abs(startOy - targetOy) > 0.5f
                        ) {
                            startedPostAnim = true
                            val settle = if (latestReduceMotion) Motion.standard<Float>(Motion.REDUCE) else Motion.gentleSpring()
                            val job = scope.launch {
                                try {
                                    animate(0f, 1f, animationSpec = settle) { frac, _ ->
                                        scale = startS + (clampedS - startS) * frac
                                        offsetX = startOx + (targetOx - startOx) * frac
                                        offsetY = startOy + (targetOy - startOy) * frac
                                    }
                                } finally {
                                    if (animJobHolder[0] === coroutineContext[Job]) {
                                        animJobHolder[0] = null
                                        transforming?.value = false
                                    }
                                }
                            }
                            animJobHolder[0] = job
                        }
                    } else if (panningImage && scale > 1.02f && !latestReduceMotion) {
                        val vel = velocityTracker.calculateVelocity()
                        val curS = scale
                        val mx = maxPanX(curS)
                        val my = maxPanY(curS)
                        if ((mx > 0f && abs(vel.x) > 140f) || (my > 0f && abs(vel.y) > 140f)) {
                            startedPostAnim = true
                            val startOx = offsetX
                            val startOy = offsetY
                            val job = scope.launch {
                                try {
                                    kotlinx.coroutines.coroutineScope {
                                        if (mx > 0f && abs(vel.x) > 140f) {
                                            launch {
                                                animateDecay(startOx, vel.x, decaySpec) { v, _ ->
                                                    offsetX = v.coerceIn(-mx, mx)
                                                }
                                            }
                                        }
                                        if (my > 0f && abs(vel.y) > 140f) {
                                            launch {
                                                animateDecay(startOy, vel.y, decaySpec) { v, _ ->
                                                    offsetY = v.coerceIn(-my, my)
                                                }
                                            }
                                        }
                                    }
                                } finally {
                                    if (animJobHolder[0] === coroutineContext[Job]) {
                                        animJobHolder[0] = null
                                        transforming?.value = false
                                    }
                                }
                            }
                            animJobHolder[0] = job
                        }
                    }

                    if (!startedPostAnim) {
                        transforming?.value = false
                    }

                    if (!latestPagerManaged && maxPointers == 1 && !pullingDismiss) {
                        val elapsedMs = (android.os.SystemClock.uptimeMillis() - downTime).coerceAtLeast(1L)
                        val velocityX = abs(totalDx) * 1000f / elapsedMs
                        if (scale <= 1.02f) {
                            val distThreshold = 56.dp.toPx()
                            val flingDist = 28.dp.toPx()
                            val flingVelocity = 360.dp.toPx()
                            val isSwipe = (abs(totalDx) > distThreshold && abs(totalDx) > abs(totalDy) * 1.2f) ||
                                (velocityX > flingVelocity && abs(totalDx) > flingDist && abs(totalDx) > abs(totalDy) * 1.25f)
                            if (isSwipe) {
                                if (totalDx < 0f && latestCanSwipeLeft) latestSwipeLeft?.invoke()
                                else if (totalDx > 0f && latestCanSwipeRight) latestSwipeRight?.invoke()
                            }
                        } else {
                            val edgeThreshold = 76.dp.toPx()
                            if (abs(totalDx) > abs(totalDy) * 1.45f) {
                                if (totalDx < 0f && overscrollLeft > edgeThreshold && latestCanSwipeLeft) {
                                    latestSwipeLeft?.invoke()
                                } else if (totalDx > 0f && overscrollRight > edgeThreshold && latestCanSwipeRight) {
                                    latestSwipeRight?.invoke()
                                }
                            }
                        }
                    }
                }
            }
    ) {
        val showPreviewLayer = previewImage != null && drawable == null && (!hasPrimaryContent || revealAnim.value < 0.999f)
        if (showPreviewLayer && previewImage != null) {
            val previewBlurPx = with(density) { 6.dp.toPx() }
            val aspectMatched = if (image != null && image.width > 0 && image.height > 0 &&
                previewImage.width > 0 && previewImage.height > 0
            ) {
                val mainAspect = image.width.toFloat() / image.height.toFloat()
                val prevAspect = previewImage.width.toFloat() / previewImage.height.toFloat()
                abs(mainAspect - prevAspect) / mainAspect.coerceAtLeast(0.001f) < 0.08f
            } else {
                true
            }
            Canvas(
                modifier = Modifier
                    .fillMaxSize()
                    .graphicsLayer {
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                            renderEffect = BlurEffect(previewBlurPx, previewBlurPx, TileMode.Clamp)
                        }
                        if (!aspectMatched) {
                            alpha = (1f - revealAnim.value).coerceIn(0f, 1f)
                        }
                    }
            ) {
                val pW = previewImage.width
                val pH = previewImage.height
                if (pW <= 0 || pH <= 0) return@Canvas
                val curScale = scale
                val curDismissY = dismissY
                val dismissScale = if (curDismissY > 0f) {
                    (1f - (curDismissY / (size.height.coerceAtLeast(1f) * 1.6f))).coerceIn(0.76f, 1f)
                } else 1f
                val effectiveScale = curScale * dismissScale
                val rotDeg = rotationAnim.value
                val rad = Math.toRadians(rotDeg.toDouble())
                val cosA = abs(cos(rad)).toFloat()
                val sinA = abs(sin(rad)).toFloat()
                val geomW = if (aspectMatched && contentWidth > 0) contentWidth.toFloat() else pW.toFloat()
                val geomH = if (aspectMatched && contentHeight > 0) contentHeight.toFloat() else pH.toFloat()
                val curDisplayW = (geomW * cosA + geomH * sinA).coerceAtLeast(1f)
                val curDisplayH = (geomW * sinA + geomH * cosA).coerceAtLeast(1f)
                val fit = min(size.width / curDisplayW, size.height / curDisplayH)
                val dstW = curDisplayW * fit * effectiveScale
                val dstH = curDisplayH * fit * effectiveScale
                val left = (size.width - dstW) / 2f + offsetX + swipeOffsetX
                val top = (size.height - dstH) / 2f + offsetY + curDismissY
                val centerX = left + dstW / 2f
                val centerY = top + dstH / 2f
                val preW = geomW * fit * effectiveScale
                val preH = geomH * fit * effectiveScale
                val preLeft = centerX - preW / 2f
                val preTop = centerY - preH / 2f
                rotate(rotDeg, Offset(centerX, centerY)) {
                    drawImage(
                        image = previewImage,
                        srcOffset = IntOffset.Zero,
                        srcSize = IntSize(pW, pH),
                        dstOffset = IntOffset(preLeft.roundToInt(), preTop.roundToInt()),
                        dstSize = IntSize(preW.roundToInt().coerceAtLeast(1), preH.roundToInt().coerceAtLeast(1)),
                        filterQuality = FilterQuality.Medium
                    )
                }
            }
        }

        Canvas(Modifier.fillMaxSize()) {
            if (contentWidth <= 0 || contentHeight <= 0) return@Canvas
            frameTick
            tiledDecoder?.tileVersion?.value
            val curScale = scale
            val curDismissY = dismissY
            val dismissScale = if (curDismissY > 0f) {
                (1f - (curDismissY / (size.height.coerceAtLeast(1f) * 1.6f))).coerceIn(0.76f, 1f)
            } else 1f
            val effectiveScale = curScale * dismissScale

            val rotDeg = rotationAnim.value
            val rad = Math.toRadians(rotDeg.toDouble())
            val cosA = abs(cos(rad)).toFloat()
            val sinA = abs(sin(rad)).toFloat()
            val curDisplayW = (contentWidth * cosA + contentHeight * sinA).coerceAtLeast(1f)
            val curDisplayH = (contentWidth * sinA + contentHeight * cosA).coerceAtLeast(1f)
            val fit = min(size.width / curDisplayW, size.height / curDisplayH)
            val dstW = curDisplayW * fit * effectiveScale
            val dstH = curDisplayH * fit * effectiveScale
            val left = (size.width - dstW) / 2f + offsetX + swipeOffsetX
            val top = (size.height - dstH) / 2f + offsetY + curDismissY
            val centerX = left + dstW / 2f
            val centerY = top + dstH / 2f
            // 未旋转前的绘制尺寸：随连续角度平滑联动缩放，旋转过程永不裁角、零跳变
            val preW = contentWidth * fit * effectiveScale
            val preH = contentHeight * fit * effectiveScale
            val preLeft = centerX - preW / 2f
            val preTop = centerY - preH / 2f
            val rect = IntSize(
                preW.roundToInt().coerceAtLeast(1),
                preH.roundToInt().coerceAtLeast(1)
            )

            if (drawable != null) {
                drawIntoCanvas { canvas ->
                    canvas.nativeCanvas.save()
                    canvas.nativeCanvas.rotate(rotDeg, centerX, centerY)
                    drawable.setBounds(
                        preLeft.roundToInt(), preTop.roundToInt(),
                        preLeft.roundToInt() + rect.width, preTop.roundToInt() + rect.height
                    )
                    drawable.draw(canvas.nativeCanvas)
                    canvas.nativeCanvas.restore()
                }
                return@Canvas
            }

            val bmp = image ?: return@Canvas
            val revealAlpha = revealAnim.value.coerceIn(0f, 1f)
            if (revealAlpha <= 0.001f) return@Canvas
            val filter = if (effectiveScale >= oneToOne * 0.98f) FilterQuality.None else FilterQuality.Low
            val rotSettled = abs(rotDeg - rotation.toFloat()) < 0.5f
            val tiles = if (tiledDecoder != null && effectiveScale > 1.25f && rotSettled && revealAlpha >= 0.99f) {
                val srcPxPerScreenPx = tiledDecoder.displayWidth.toFloat() / preW.coerceAtLeast(1f)
                val sample = tiledDecoder.chooseSampleSize(srcPxPerScreenPx)
                val visible = com.agallary.decode.TiledRegionDecoder.computeVisibleDisplayRect(
                    viewW = size.width,
                    viewH = size.height,
                    preLeft = preLeft,
                    preTop = preTop,
                    preW = preW,
                    preH = preH,
                    centerX = centerX,
                    centerY = centerY,
                    rotationDegrees = normRotation,
                    srcW = tiledDecoder.displayWidth,
                    srcH = tiledDecoder.displayHeight
                )
                tiledDecoder.collectReadyTilesAndRequest(visible, sample)
            } else {
                emptyList()
            }

            rotate(rotDeg, Offset(centerX, centerY)) {
                drawImage(
                    image = bmp,
                    srcOffset = IntOffset.Zero,
                    srcSize = IntSize(bmp.width, bmp.height),
                    dstOffset = IntOffset(preLeft.roundToInt(), preTop.roundToInt()),
                    dstSize = rect,
                    alpha = revealAlpha,
                    filterQuality = filter
                )
                if (tiledDecoder != null && tiles.isNotEmpty()) {
                    val invSrcW = 1f / tiledDecoder.displayWidth.toFloat()
                    val invSrcH = 1f / tiledDecoder.displayHeight.toFloat()
                    for (tile in tiles) {
                        val r = tile.displayRect
                        val tl = (preLeft + r.left * invSrcW * preW).roundToInt()
                        val tt = (preTop + r.top * invSrcH * preH).roundToInt()
                        val tr = (preLeft + r.right * invSrcW * preW).roundToInt()
                        val tb = (preTop + r.bottom * invSrcH * preH).roundToInt()
                        val tw = (tr - tl).coerceAtLeast(1)
                        val th = (tb - tt).coerceAtLeast(1)
                        drawImage(
                            image = tile.image,
                            srcOffset = IntOffset.Zero,
                            srcSize = IntSize(tile.image.width, tile.image.height),
                            dstOffset = IntOffset(tl, tt),
                            dstSize = IntSize(tw, th),
                            filterQuality = filter
                        )
                    }
                }
            }
        }
    }
}
