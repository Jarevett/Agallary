package com.agallary.ui.theme

import androidx.compose.animation.ContentTransform
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.AnimationVector1D
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.FiniteAnimationSpec
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.interaction.InteractionSource
import androidx.compose.foundation.interaction.PressInteraction
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.Measurable
import androidx.compose.ui.layout.MeasureResult
import androidx.compose.ui.layout.MeasureScope
import androidx.compose.ui.node.LayoutModifierNode
import androidx.compose.ui.node.ModifierNodeElement
import androidx.compose.ui.node.invalidatePlacement
import androidx.compose.ui.platform.InspectorInfo
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * 统一的优雅缓慢非线性动效语言。
 *
 * 1.6.1 Pass-3 性能升级：
 * - [Modifier.pressScale] 从 `composed {}` 重构为零子组合 `ModifierNodeElement` (`PressScaleNode`)：
 *   列表/网格滚动期间未按压条目零 `Animatable` 分配、零 `graphicsLayer` 图层开销，按压瞬间惰性启动弹簧缩放。
 */
object Motion {
    /** 降低特效模式下的克制时长 */
    const val REDUCE = 150
    /** 微交互（颜色、图标态、选中徽章） */
    const val MICRO = 240
    /** 短过渡（退出淡出、浮层收起、滚动条显隐） */
    const val SHORT = 290
    /** 标准过渡（顶底栏、浮层菜单、标题切换、多选底栏） */
    const val MEDIUM = 380
    /** 舒展转场（页面进退、查看器开关、弹窗与面板展现、空状态上浮） */
    const val LONG = 480
    /** 仪式感过渡（隐藏相册解锁揭示、引导页主视觉展开） */
    const val EMPHASIZED = 540
    /** 时间轴删除补位过渡（舒展平滑且清晰可读） */
    const val TIMELINE_DELETE_MS = 420

    /** 丝滑流体减速（近似 Apple/HyperOS 强调缓出，尾部极度柔和舒展） */
    val SmoothDecelerate = CubicBezierEasing(0.18f, 1f, 0.30f, 1f)
    /** 标准优雅曲线：常规状态与玻璃材质切换 */
    val Standard = CubicBezierEasing(0.22f, 1f, 0.36f, 1f)
    /** 强调进入：大面积卡片、弹窗、页面入场 */
    val EmphasizedDecelerate = CubicBezierEasing(0.16f, 1f, 0.30f, 1f)
    /** 对称缓入缓出：形态渐变与位置过渡 */
    val Symmetric = CubicBezierEasing(0.40f, 0f, 0.20f, 1f)
    /** 平顺退场：自然消散而非猛然截断 */
    val EmphasizedAccelerate = CubicBezierEasing(0.32f, 0f, 0.67f, 0f)

    fun <T> enter(ms: Int = MEDIUM, delay: Int = 0): FiniteAnimationSpec<T> =
        tween(ms, delay, EmphasizedDecelerate)

    fun <T> exit(ms: Int = SHORT): FiniteAnimationSpec<T> =
        tween(ms, easing = EmphasizedAccelerate)

    fun <T> standard(ms: Int = MEDIUM, delay: Int = 0): FiniteAnimationSpec<T> =
        tween(ms, delay, Standard)

    fun <T> smooth(ms: Int = LONG, delay: Int = 0): FiniteAnimationSpec<T> =
        tween(ms, delay, SmoothDecelerate)

    fun <T> timelineMoveSpec(reduceMotion: Boolean): FiniteAnimationSpec<T> =
        if (reduceMotion) tween(REDUCE, easing = Standard)
        else tween(TIMELINE_DELETE_MS, easing = SmoothDecelerate)

    fun timelineDeleteExitSpec(reduceMotion: Boolean): FiniteAnimationSpec<Float> =
        if (reduceMotion) tween(REDUCE, easing = Standard)
        else tween(300, easing = EmphasizedAccelerate)

    /** 轻盈无弹跳的温柔弹簧：导航指示器、缩放复位、卡片归位 */
    fun <T> gentleSpring() = spring<T>(dampingRatio = 0.88f, stiffness = 230f)

    /** 细腻触感弹簧：按压缩放、开关与筛选胶囊 */
    fun <T> tactileSpring() = spring<T>(dampingRatio = 0.82f, stiffness = 320f)

    /** 富有呼吸感的舒展弹簧：菜单展开、PIN 圆点、悬浮胶囊 */
    fun <T> expressiveSpring() = spring<T>(dampingRatio = 0.84f, stiffness = 200f)

    /** 按压回弹 */
    fun <T> press() = spring<T>(dampingRatio = 0.82f, stiffness = 340f)

    /** 小部件弹出（勾选标记、气泡、徽章） */
    fun <T> pop() = spring<T>(dampingRatio = 0.78f, stiffness = 280f)

    /** 导航指示器滑动（沉稳丝滑、绝不抖动） */
    val indicator = spring<Dp>(dampingRatio = 0.86f, stiffness = 240f)

    /** 浮点型指示器/滑块弹簧（用于 graphicsLayer 零重组平移动画） */
    val indicatorFloat = spring<Float>(dampingRatio = 0.86f, stiffness = 240f)

    // ---------------- 组合好的舒展转场 ----------------

    /** 同级内容淡入淡出（空状态 ↔ 结果、筛选切换） */
    fun fadeThrough(): ContentTransform =
        (fadeIn(tween(340, 80, SmoothDecelerate)) +
            scaleIn(tween(380, 60, SmoothDecelerate), initialScale = 0.965f)) togetherWith
            (fadeOut(tween(220, easing = EmphasizedAccelerate)) +
                scaleOut(tween(220, easing = EmphasizedAccelerate), targetScale = 0.985f))

    /** 进入详情页：优雅横向滑入 + 轻微景深缩放 + 舒展淡入 */
    fun detailEnter(): EnterTransition =
        slideInHorizontally(smooth<IntOffset>(LONG)) { it / 5 } +
            scaleIn(smooth(LONG), initialScale = 0.97f) +
            fadeIn(smooth(MEDIUM))

    /** 退出详情页：柔和滑出 + 轻微退远 + 淡出 */
    fun detailExit(): ExitTransition =
        slideOutHorizontally(standard<IntOffset>(MEDIUM)) { it / 6 } +
            scaleOut(standard(MEDIUM), targetScale = 0.975f) +
            fadeOut(exit(SHORT))

    /** 打开查看器：从中心舒展放大并轻柔显影 */
    fun viewerEnter(): EnterTransition =
        fadeIn(smooth(MEDIUM)) +
            scaleIn(smooth(LONG), initialScale = 0.91f)

    /** 关闭查看器：柔和收缩并淡出回网格 */
    fun viewerExit(): ExitTransition =
        fadeOut(exit(SHORT + 30)) +
            scaleOut(standard(MEDIUM - 20), targetScale = 0.93f)

    /** 底部栏（导航 ↔ 多选操作）：下方浮起 + 微缩放 + 淡入 */
    fun barSwap(): ContentTransform =
        (slideInVertically(smooth<IntOffset>(MEDIUM)) { (it * 0.7f).toInt() } +
            scaleIn(smooth(MEDIUM), initialScale = 0.94f) +
            fadeIn(smooth(MEDIUM))) togetherWith
            (slideOutVertically(exit<IntOffset>(SHORT)) { (it * 0.65f).toInt() } +
                scaleOut(exit(SHORT), targetScale = 0.95f) +
                fadeOut(exit(SHORT - 40)))

    /** 标题切换（普通 ↔ 多选 / 数量跳动）：舒展的纵向浮动淡入 */
    fun titleSwap(up: Boolean = true): ContentTransform =
        (slideInVertically(smooth<IntOffset>(MEDIUM)) { if (up) it / 3 else -it / 3 } +
            fadeIn(smooth(MEDIUM))) togetherWith
            (slideOutVertically(exit<IntOffset>(SHORT - 30)) { if (up) -it / 3 else it / 3 } +
                fadeOut(exit(SHORT - 50)))

    /** 浮层控件（查看器/播放器顶栏）显隐 */
    fun chromeTopEnter(): EnterTransition =
        fadeIn(smooth(MEDIUM)) +
            slideInVertically(smooth<IntOffset>(MEDIUM)) { -it / 3 }

    fun chromeTopExit(): ExitTransition =
        fadeOut(exit(SHORT)) +
            slideOutVertically(exit<IntOffset>(SHORT)) { -it / 3 }

    /** 浮层控件（查看器/播放器底部悬浮毛玻璃 Dock）显隐 */
    fun chromeBottomEnter(): EnterTransition =
        fadeIn(smooth(MEDIUM)) +
            slideInVertically(smooth<IntOffset>(LONG - 40)) { it / 2 } +
            scaleIn(smooth(LONG - 40), initialScale = 0.93f)

    fun chromeBottomExit(): ExitTransition =
        fadeOut(exit(SHORT)) +
            slideOutVertically(exit<IntOffset>(SHORT + 20)) { it / 2 } +
            scaleOut(exit(SHORT + 20), targetScale = 0.94f)

    /** 毛玻璃二级菜单从锚点展开与收起 */
    fun menuEnter(
        reduceMotion: Boolean = false,
        origin: TransformOrigin = TransformOrigin(1f, 0f)
    ): EnterTransition =
        if (reduceMotion) fadeIn(standard(REDUCE))
        else fadeIn(smooth(MEDIUM - 40)) +
            scaleIn(smooth(MEDIUM), initialScale = 0.88f, transformOrigin = origin) +
            slideInVertically(smooth<IntOffset>(MEDIUM)) { -it / 10 }

    fun menuExit(
        reduceMotion: Boolean = false,
        origin: TransformOrigin = TransformOrigin(1f, 0f)
    ): ExitTransition =
        if (reduceMotion) fadeOut(exit(REDUCE))
        else fadeOut(exit(SHORT - 40)) +
            scaleOut(exit(SHORT - 20), targetScale = 0.92f, transformOrigin = origin)

    /** 悬浮玻璃胶囊（锁屏按钮、年月气泡、状态提示）显隐 */
    fun pillEnter(
        reduceMotion: Boolean = false,
        origin: TransformOrigin = TransformOrigin.Center
    ): EnterTransition =
        if (reduceMotion) fadeIn(standard(REDUCE))
        else fadeIn(smooth(MEDIUM - 40)) +
            scaleIn(smooth(MEDIUM), initialScale = 0.86f, transformOrigin = origin)

    fun pillExit(
        reduceMotion: Boolean = false,
        origin: TransformOrigin = TransformOrigin.Center
    ): ExitTransition =
        if (reduceMotion) fadeOut(exit(REDUCE))
        else fadeOut(exit(SHORT)) +
            scaleOut(exit(SHORT), targetScale = 0.90f, transformOrigin = origin)

    /** 模态弹窗与面板内容轻盈显现 */
    fun modalEnter(reduceMotion: Boolean = false): EnterTransition =
        if (reduceMotion) fadeIn(standard(REDUCE))
        else fadeIn(smooth(MEDIUM)) +
            scaleIn(smooth(LONG), initialScale = 0.93f) +
            slideInVertically(smooth<IntOffset>(LONG)) { it / 16 }

    fun modalExit(reduceMotion: Boolean = false): ExitTransition =
        if (reduceMotion) fadeOut(exit(REDUCE))
        else fadeOut(exit(SHORT - 30)) +
            scaleOut(exit(SHORT), targetScale = 0.95f)
}

/**
 * 零子组合按压缩放（ModifierNodeElement）：
 * - 常规列表滚动期间：不分配 Animatable、不创建 graphicsLayer RenderNode；
 * - 仅在真正按下时惰性创建弹簧动画，通过 placeWithLayer 在绘制层平滑缩放，零重组、零布局重排。
 */
fun Modifier.pressScale(
    source: InteractionSource,
    pressed: Float = 0.96f,
    enabled: Boolean = true
): Modifier = if (!enabled) this else this.then(PressScaleElement(source, pressed))

private data class PressScaleElement(
    val source: InteractionSource,
    val pressed: Float
) : ModifierNodeElement<PressScaleNode>() {
    override fun create(): PressScaleNode = PressScaleNode(source, pressed)
    override fun update(node: PressScaleNode) {
        node.updateParams(source, pressed)
    }
    override fun InspectorInfo.inspectableProperties() {
        name = "pressScale"
        properties["pressed"] = pressed
    }
}

private class PressScaleNode(
    private var source: InteractionSource,
    private var pressed: Float
) : Modifier.Node(), LayoutModifierNode {
    private var scaleAnim: Animatable<Float, AnimationVector1D>? = null
    private var collectJob: Job? = null

    fun updateParams(newSource: InteractionSource, newPressed: Float) {
        pressed = newPressed
        if (source !== newSource) {
            source = newSource
            if (isAttached) restartCollect()
        }
    }

    override fun onAttach() {
        restartCollect()
    }

    override fun onDetach() {
        collectJob?.cancel()
        collectJob = null
    }

    private fun restartCollect() {
        collectJob?.cancel()
        val s = source
        collectJob = coroutineScope.launch {
            s.interactions.collect { i ->
                when (i) {
                    is PressInteraction.Press -> {
                        val anim = scaleAnim ?: Animatable(1f).also {
                            scaleAnim = it
                            invalidatePlacement()
                        }
                        launch { anim.animateTo(pressed, Motion.press()) }
                    }
                    is PressInteraction.Release, is PressInteraction.Cancel -> {
                        val anim = scaleAnim ?: return@collect
                        launch { anim.animateTo(1f, Motion.gentleSpring()) }
                    }
                }
            }
        }
    }

    override fun MeasureScope.measure(
        measurable: Measurable,
        constraints: Constraints
    ): MeasureResult {
        val placeable = measurable.measure(constraints)
        return layout(placeable.width, placeable.height) {
            val anim = scaleAnim
            if (anim == null) {
                // 未按压过：零 graphicsLayer 分配
                placeable.place(0, 0)
            } else {
                placeable.placeWithLayer(0, 0) {
                    val v = anim.value
                    scaleX = v
                    scaleY = v
                }
            }
        }
    }
}

/**
 * 优雅交错入场（仅用于低频设置卡片、引导页、详情面板等静态区域，绝不用于高速滚动的缩略图网格）。
 * 全部变换在 graphicsLayer 绘制阶段读取，零重组。
 */
fun Modifier.staggeredEntrance(
    index: Int = 0,
    enabled: Boolean = true,
    maxStagger: Int = 6,
    offsetY: Dp = 14.dp
): Modifier =
    if (!enabled) this else composed {
        val progress = remember { Animatable(0f) }
        LaunchedEffect(Unit) {
            val d = (index.coerceIn(0, maxStagger) * 45L)
            if (d > 0L) delay(d)
            progress.animateTo(1f, Motion.smooth(Motion.LONG))
        }
        graphicsLayer {
            val p = progress.value
            alpha = p
            translationY = (1f - p) * offsetY.toPx()
            val s = 0.975f + 0.025f * p
            scaleX = s
            scaleY = s
        }
    }
