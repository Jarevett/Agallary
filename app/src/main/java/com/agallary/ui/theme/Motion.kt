package com.agallary.ui.theme

import androidx.compose.animation.ContentTransform
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.FiniteAnimationSpec
import androidx.compose.animation.core.Spring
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
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import kotlinx.coroutines.launch

/**
 * 统一的动效令牌。所有页面切换、栏位切换、按压反馈都从这里取时长与曲线，
 * 不再在各处写 tween(180)/tween(220) 之类的字面量。
 *
 * 系统「动画时长缩放」由 Compose 自动遵守；[GlassSpec.reduceMotion]（设置里的「降低特效」）
 * 额外关掉纯装饰的动效（按压缩放、气泡弹出），切页仍保留最短的淡入淡出以免"闪"。
 */
object Motion {
    const val SHORT = 150
    const val MEDIUM = 250
    const val LONG = 350

    /** M3 standard：常规状态变化 */
    val Standard = CubicBezierEasing(0.2f, 0f, 0f, 1f)
    /** M3 emphasized decelerate：元素进入 */
    val EmphasizedDecelerate = CubicBezierEasing(0.05f, 0.7f, 0.1f, 1f)
    /** M3 emphasized accelerate：元素离开 */
    val EmphasizedAccelerate = CubicBezierEasing(0.3f, 0f, 0.8f, 0.15f)

    fun <T> enter(ms: Int = MEDIUM, delay: Int = 0): FiniteAnimationSpec<T> =
        tween(ms, delay, EmphasizedDecelerate)

    fun <T> exit(ms: Int = SHORT): FiniteAnimationSpec<T> = tween(ms, easing = EmphasizedAccelerate)

    fun <T> standard(ms: Int = MEDIUM, delay: Int = 0): FiniteAnimationSpec<T> = tween(ms, delay, Standard)

    /** 按压回弹 */
    fun <T> press() = spring<T>(dampingRatio = 0.6f, stiffness = Spring.StiffnessMedium)

    /** 小部件弹出（勾选标记、气泡） */
    fun <T> pop() = spring<T>(dampingRatio = 0.55f, stiffness = Spring.StiffnessMedium)

    /** 导航指示器滑动 */
    val indicator = spring<Dp>(dampingRatio = 0.8f, stiffness = Spring.StiffnessMediumLow)

    // ---------------- 组合好的转场 ----------------

    /** 同级页面（底部导航的四个页签）：Material fade-through */
    fun fadeThrough(): ContentTransform =
        (fadeIn(tween(210, 90, Standard)) + scaleIn(tween(210, 90, Standard), initialScale = 0.97f)) togetherWith
            fadeOut(tween(90, easing = EmphasizedAccelerate))

    /** 进入详情页：沿 X 轴的共享轴转场（只做轻微位移 + 淡入，避免整屏推拉） */
    fun detailEnter(): EnterTransition =
        slideInHorizontally(enter<IntOffset>()) { it / 6 } + fadeIn(enter())

    fun detailExit(): ExitTransition =
        slideOutHorizontally(exit<IntOffset>()) { it / 8 } + fadeOut(exit())

    /** 打开查看器：从中心轻微放大淡入 */
    fun viewerEnter(): EnterTransition =
        fadeIn(enter(MEDIUM)) + scaleIn(enter(LONG), initialScale = 0.92f)

    fun viewerExit(): ExitTransition =
        fadeOut(exit(SHORT + 30)) + scaleOut(exit(SHORT + 50), targetScale = 0.96f)

    /** 底部栏（导航 ↔ 多选操作）：从下方滑入 */
    fun barSwap(): ContentTransform =
        (slideInVertically(enter<IntOffset>()) { it } + fadeIn(enter())) togetherWith
            (slideOutVertically(exit<IntOffset>()) { it } + fadeOut(exit()))

    /** 标题切换（普通 ↔ 多选）：短促的纵向错位淡入 */
    fun titleSwap(up: Boolean = true): ContentTransform =
        (slideInVertically(enter<IntOffset>()) { if (up) it / 3 else -it / 3 } + fadeIn(enter())) togetherWith
            (slideOutVertically(exit<IntOffset>()) { if (up) -it / 3 else it / 3 } + fadeOut(exit()))

    /** 浮层控件（查看器顶栏）显隐 */
    fun chromeTopEnter(): EnterTransition = fadeIn(standard(SHORT)) + slideInVertically(enter()) { -it / 3 }
    fun chromeTopExit(): ExitTransition = fadeOut(exit()) + slideOutVertically(exit()) { -it / 3 }
    fun chromeBottomEnter(): EnterTransition =
        fadeIn(standard(SHORT)) + slideInVertically(enter()) { it / 2 } + scaleIn(enter(), initialScale = 0.92f)
    fun chromeBottomExit(): ExitTransition =
        fadeOut(exit()) + slideOutVertically(exit()) { it / 2 } + scaleOut(exit(), targetScale = 0.92f)
}

/**
 * 按压缩放：Animatable 只在 graphicsLayer 里读，按下/抬起不触发重组。
 * 用在卡片、行、导航项这些低频元素上；网格格子（滚动热路径）不用。
 */
fun Modifier.pressScale(source: InteractionSource, pressed: Float = 0.96f, enabled: Boolean = true): Modifier =
    if (!enabled) this else composed {
        val scale = remember { Animatable(1f) }
        LaunchedEffect(source) {
            source.interactions.collect { i ->
                when (i) {
                    is PressInteraction.Press -> launch { scale.animateTo(pressed, Motion.press()) }
                    is PressInteraction.Release, is PressInteraction.Cancel ->
                        launch { scale.animateTo(1f, Motion.press()) }
                }
            }
        }
        graphicsLayer {
            scaleX = scale.value
            scaleY = scale.value
        }
    }
