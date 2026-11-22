package com.agallary.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.IntSize
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * 可缩放图片：双指捏合缩放、拖动、双击在 1× 与原尺寸（1:1 像素）间切换。
 *
 * 放大上限不再是写死的 6×，而是按"这张图在全屏铺满时的比例"算出来：
 * 上限 = 1:1 像素 × 2，并夹在 6×~20× 之间。大图（6000px 宽）在全屏比例约 0.18，
 * 于是能放到 ~11×，正好看清原始像素；小图不会因为上限过大而拖出屏幕。
 * 缩放边界做了夹取，避免把图拖出屏幕后再也找不回来。
 *
 * 【为什么用 Canvas 直接画，而不是 Image + graphicsLayer(scale)】
 * 1. 少一层离屏缓冲：graphicsLayer 会把整张位图先渲染进一个离屏层再缩放合成，
 *    6000×3400 的图就要多占一份几十 MB 的纹理；
 * 2. 放大更清晰：直接按 src→dst 矩形绘制时，采样源是原始位图，
 *    而"渲染成 1× 再放大"相当于放大一张已经缩过的图，放到 6× 会明显发糊。
 */
@Composable
fun ZoomableImage(
    image: ImageBitmap?,
    modifier: Modifier = Modifier,
    /** 动图（HEIC 序列）：非空时逐帧绘制它，忽略 [image] */
    drawable: android.graphics.drawable.Drawable? = null,
    /** 显示旋转角度（0/90/180/270），只影响显示 */
    rotation: Int = 0,
    /** 把当前的缩放倍数与平移量抛出去，好让实况视频层套用同一套变换 */
    onTransform: ((Float, androidx.compose.ui.geometry.Offset) -> Unit)? = null,
    /** 未放大时左滑 / 右滑（查看器翻页用） */
    onSwipeLeft: (() -> Unit)? = null,
    onSwipeRight: (() -> Unit)? = null,
    onSingleTap: () -> Unit = {},
    /** 捏合/拖动进行中置 true、松手置 false（查看器拿它在手势期间暂停栏位的实时模糊） */
    transforming: androidx.compose.runtime.MutableState<Boolean>? = null
) {
    // 动图每画一帧都会调 invalidateDrawable，这里用一个计数触发重组
    var frameTick by remember(drawable) { mutableIntStateOf(0) }
    if (drawable != null) {
        // 自绘型动图（JXL 帧序列）靠 callback 的 scheduleSelf 推进帧，
        // 早期实现把 schedule/unschedule 写成空函数，结果画面永远停在第 1 帧
        val uiHandler = remember { android.os.Handler(android.os.Looper.getMainLooper()) }
        // 回调必须由组合强引用：Drawable.setCallback 内部只存 WeakReference，
        // 以前回调是 DisposableEffect 里的局部对象，任何一次 GC 之后动图就停在当前帧
        val callback = remember(drawable) {
            object : android.graphics.drawable.Drawable.Callback {
                override fun invalidateDrawable(who: android.graphics.drawable.Drawable) {
                    frameTick++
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
        DisposableEffect(drawable, callback) {
            drawable.callback = callback
            // 帧序列 Drawable（AnimationDrawable / JXL 自绘）靠 callback.scheduleDrawable 推进。
            // 如果 start() 在 callback 挂上之前就被调用过，第一次的帧调度会丢，
            // 表现就是"永远停在第 1 帧"（系统原生的 AnimatedImageDrawable 不受影响）。
            // 这里挂好 callback 后重启一次，确保调度链建立起来。
            if (drawable is android.graphics.drawable.Animatable) {
                runCatching {
                    drawable.stop()
                    drawable.start()
                }
            }
            onDispose { if (drawable.callback === callback) drawable.callback = null }
        }
    }

    val contentWidth = drawable?.intrinsicWidth ?: image?.width ?: 0
    val contentHeight = drawable?.intrinsicHeight ?: image?.height ?: 0
    // 旋转 90/270 时宽高互换 —— 缩放/居中都要按"转过之后"的尺寸算
    val swapped = rotation % 180 != 0
    val displayWidth = if (swapped) contentHeight else contentWidth
    val displayHeight = if (swapped) contentWidth else contentHeight
    var scale by remember(image) { mutableFloatStateOf(1f) }
    var offset by remember(image) { mutableStateOf(Offset.Zero) }
    var boxSize by remember { mutableStateOf(IntSize.Zero) }

    // 把变换状态同步出去：实况视频层要跟图片用完全一致的 scale/offset。
    // 用 snapshotFlow 在协程里读，不在组合里读：捏合时每个事件不再让整个 ZoomableImage 重组、重启协程
    val latestOnTransform by androidx.compose.runtime.rememberUpdatedState(onTransform)
    androidx.compose.runtime.LaunchedEffect(image) {
        androidx.compose.runtime.snapshotFlow { scale to offset }
            .collect { (s, o) -> latestOnTransform?.invoke(s, o) }
    }

    // 全屏铺满时的比例（fit）：用来算"1:1 像素"对应多少倍缩放
    val fitScale = if (boxSize.width > 0 && boxSize.height > 0 && displayWidth > 0 && displayHeight > 0) {
        min(boxSize.width / displayWidth.toFloat(), boxSize.height / displayHeight.toFloat())
    } else {
        0f
    }
    val maxScale = if (fitScale > 0f) ((1f / fitScale) * 2f).coerceIn(6f, 20f) else 8f
    val oneToOne = if (fitScale > 0f) (1f / fitScale).coerceIn(1f, maxScale) else 1f

    fun clampOffset(candidate: Offset, s: Float): Offset {
        if (boxSize.width == 0 || boxSize.height == 0) return Offset.Zero
        val w = boxSize.width.toFloat()
        val h = boxSize.height.toFloat()
        val maxX = max(0f, (w * s - w) / 2f)
        val maxY = max(0f, (h * s - h) / 2f)
        return Offset(
            candidate.x.coerceIn(-maxX, maxX),
            candidate.y.coerceIn(-maxY, maxY)
        )
    }

    Box(
        modifier = modifier
            .onSizeChanged { boxSize = it }
            .clipToBounds()
            .pointerInput(image, drawable) {
                // 用 Final pass 只"观察"手势，不消费：缩放/拖动仍由下面的 detectTransformGestures 处理。
                // 未放大时横向拖动超过阈值就翻页 —— 这样不用 HorizontalPager，
                // 也就不存在「放大后拖不动 / 未放大时误翻页」的冲突。
                awaitEachGesture {
                    awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                    var dx = 0f
                    var dy = 0f
                    var maxPointers = 1
                    var pressed: Boolean
                    do {
                        val event = awaitPointerEvent(PointerEventPass.Initial)
                        maxPointers = max(maxPointers, event.changes.size)
                        event.changes.firstOrNull()?.let {
                            val delta = it.positionChange()
                            dx += delta.x
                            dy += delta.y
                        }
                        pressed = event.changes.any { it.pressed }
                    } while (pressed)
                    transforming?.value = false
                    if (maxPointers == 1 && scale <= 1.02f) {
                        val threshold = 72.dp.toPx()
                        if (abs(dx) > threshold && abs(dx) > abs(dy) * 1.4f) {
                            if (dx < 0) onSwipeLeft?.invoke() else onSwipeRight?.invoke()
                        }
                    }
                }
            }
            .pointerInput(image, maxScale, rotation) {
                detectTransformGestures { _, pan, zoom, _ ->
                    if (transforming != null && !transforming.value && (zoom != 1f || scale > 1.02f)) transforming.value = true
                    val nextScale = (scale * zoom).coerceIn(1f, maxScale)
                    scale = nextScale
                    offset = clampOffset(offset + pan, nextScale)
                    if (nextScale <= 1f) offset = Offset.Zero
                }
            }
            .pointerInput(image, oneToOne) {
                detectTapGestures(
                    onTap = { onSingleTap() },
                    onDoubleTap = {
                        if (scale > 1.2f) {
                            scale = 1f
                            offset = Offset.Zero
                        } else {
                            // 双击直接到 1:1 像素（小图则回到 2.5× 这种可感知的放大）
                            scale = oneToOne.coerceAtLeast(2.5f).coerceAtMost(maxScale)
                        }
                    }
                )
            }
    ) {
        Canvas(Modifier.fillMaxSize()) {
            if (contentWidth <= 0 || contentHeight <= 0) return@Canvas
            // 读取帧计数：动图每帧递增它，从而触发这里重绘
            frameTick
            // 先按 Fit 算出"转过之后"铺满的尺寸，再叠加用户缩放与平移
            val fit = min(size.width / displayWidth.toFloat(), size.height / displayHeight.toFloat())
            val dstW = displayWidth * fit * scale
            val dstH = displayHeight * fit * scale
            val left = (size.width - dstW) / 2f + offset.x
            val top = (size.height - dstH) / 2f + offset.y
            val centerX = left + dstW / 2f
            val centerY = top + dstH / 2f
            // 旋转 90/270 时，落笔的矩形还没转过来，宽高与最终的相反
            val preW = if (swapped) dstH else dstW
            val preH = if (swapped) dstW else dstH
            val preLeft = centerX - preW / 2f
            val preTop = centerY - preH / 2f
            val rect = IntSize(
                preW.roundToInt().coerceAtLeast(1),
                preH.roundToInt().coerceAtLeast(1)
            )

            if (drawable != null) {
                drawIntoCanvas { canvas ->
                    canvas.nativeCanvas.save()
                    canvas.nativeCanvas.rotate(rotation.toFloat(), centerX, centerY)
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
            rotate(rotation.toFloat(), androidx.compose.ui.geometry.Offset(centerX, centerY)) {
                drawImage(
                    image = bmp,
                    srcOffset = IntOffset.Zero,
                    srcSize = IntSize(bmp.width, bmp.height),
                    dstOffset = IntOffset(preLeft.roundToInt(), preTop.roundToInt()),
                    dstSize = rect,
                    // 放大超过 1:1 后改用最近邻：像素边界清楚，不再糊成一团
                    filterQuality = if (scale >= oneToOne * 0.98f) FilterQuality.None else FilterQuality.Low
                )
            }
        }
    }
}
