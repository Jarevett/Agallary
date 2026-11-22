package com.agallary.ui.theme

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.tappableElement
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.platform.LocalDensity
import kotlinx.coroutines.flow.collectLatest
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.TopAppBarColors
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.drawOutline
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.agallary.data.ThemeStyle
import dev.chrisbanes.haze.ExperimentalHazeApi
import dev.chrisbanes.haze.HazeInputScale
import dev.chrisbanes.haze.HazeState
import dev.chrisbanes.haze.HazeStyle
import dev.chrisbanes.haze.HazeTint
import dev.chrisbanes.haze.haze
import dev.chrisbanes.haze.hazeChild

/**
 * 毛玻璃的设计令牌。
 *
 * 可读性规则（最坏情况：纯白内容在深色玻璃下 / 纯黑内容在浅色玻璃下，sRGB 合成后算 WCAG 对比度）：
 * 深色玻璃色 ≥ 0.80、浅色 ≥ 0.76 时，onSurfaceVariant 文字仍 ≥ 5:1，onSurface ≥ 7:1。
 * 所以文字下面的玻璃永远不低于这两个值；没有模糊（API < 32、省电、低内存、降低特效）时提到 0.94/0.95。
 */
@Immutable
data class GlassSpec(
    val style: ThemeStyle,
    val dark: Boolean,
    /** 真的在做实时模糊（毛玻璃 + API 32+ + 非省电 + 非低内存 + 未降低特效） */
    val blurActive: Boolean,
    /** 降低特效：关掉纯装饰的动效 */
    val reduceMotion: Boolean,
    /** 模糊时栏位的着色 */
    val barTint: Color,
    /** 不模糊时栏位的着色（更不透明） */
    val fallbackTint: Color,
    /** 在内容内部、不能模糊的小浮层（滚动气泡等） */
    val pillTint: Color,
    /** 静态卡片（设置分组、空状态），叠在背景渐变上 */
    val cardTint: Color,
    /** 弹窗 / 底部面板 / 菜单 */
    val dialogTint: Color,
    /** 玻璃边缘的发丝线 */
    val hairline: Color,
    /** 玻璃上沿的高光 */
    val highlight: Color,
    /**
     * 滚动中暂停模糊时，叠在栏位着色上的一层同色"雾"：让栏位从"磨砂"渐变成"近乎不透明"，
     * 而不是露出清晰的格子缝和格子上的文字。合成后：深色 ≈ 0.90、浅色 ≈ 0.92 不透明。
     */
    val pausedVeil: Color,
    val barBlur: Dp = 24.dp,
    val pillBlur: Dp = 20.dp,
    /** 噪点纹理会多一次混合着色，实测不值得：0 */
    val noise: Float = 0f,
    /** 模糊输入缩放（1 = 不缩） */
    val inputScale: Float = 0.5f,
    /**
     * 内容滚动期间暂停实时模糊（栏位保持同样的着色，背后内容只是不再模糊），停下后恢复。
     * 实测（7-glass）：一直模糊时 RenderThread 每帧多约 1.7ms（每条玻璃栏都要把整块内容重放进离屏层再模糊），
     * 甩动 p90 比 3fbb87e 高 7–9ms；暂停后与 3fbb87e 持平。着色不变，所以对比度下限不受影响。
     */
    val pauseBlurWhileScrolling: Boolean = true
) {
    val isGlass: Boolean get() = style == ThemeStyle.GLASS
}

/** 内容是否正在滚动（GlassScaffold 提供，网格/列表上报）：滚动中可暂停模糊 */
val LocalGlassScrolling = compositionLocalOf<androidx.compose.runtime.MutableState<Boolean>?> { null }

/** 网格/列表调用：把自己的滚动状态报给所在的 GlassScaffold */
@Composable
fun ReportGlassScrolling(state: androidx.compose.foundation.gestures.ScrollableState) {
    val sink = LocalGlassScrolling.current ?: return
    androidx.compose.runtime.LaunchedEffect(state, sink) {
        try {
            androidx.compose.runtime.snapshotFlow { state.isScrollInProgress }.collect { sink.value = it }
        } finally {
            // 列表在滚动中被移除（切页签）时不能把"暂停模糊"留在 true
            sink.value = false
        }
    }
}

internal fun glassSpec(style: ThemeStyle, dark: Boolean, blurActive: Boolean, reduce: Boolean): GlassSpec {
    val base = if (dark) Color(0xFF14171B) else Color.White
    return GlassSpec(
        style = style,
        dark = dark,
        blurActive = blurActive,
        reduceMotion = reduce,
        barTint = base.copy(alpha = if (dark) 0.80f else 0.76f),
        fallbackTint = base.copy(alpha = if (dark) 0.94f else 0.95f),
        pillTint = (if (dark) Color(0xFF1A1E23) else Color.White).copy(alpha = 0.92f),
        cardTint = base.copy(alpha = if (dark) 0.62f else 0.66f),
        dialogTint = base.copy(alpha = if (!blurActive) 0.97f else if (dark) 0.86f else 0.92f),
        hairline = if (dark) Color.White.copy(alpha = 0.10f) else Color.Black.copy(alpha = 0.07f),
        highlight = if (dark) Color.White.copy(alpha = 0.07f) else Color.White.copy(alpha = 0.65f),
        // 1 - (1 - 0.80)(1 - 0.50) = 0.90；1 - (1 - 0.76)(1 - 0.667) = 0.92
        pausedVeil = base.copy(alpha = if (dark) 0.50f else 0.667f)
    )
}

val LocalGlass = staticCompositionLocalOf {
    glassSpec(ThemeStyle.SOLID, dark = true, blurActive = false, reduce = false)
}

/** 当前 GlassScaffold 的模糊来源；栏位（内容的兄弟节点）用它取背后的内容 */
val LocalHazeState = compositionLocalOf<HazeState?> { null }

// ---------------- 弹窗背景模糊 ----------------

@Stable
class ModalBackdrop {
    var count by mutableIntStateOf(0)
}

val LocalModalBackdrop = staticCompositionLocalOf { ModalBackdrop() }

/** 放在弹窗/底部面板的组合里：存在期间应用根节点被模糊（只在毛玻璃且模糊可用时） */
@Composable
fun RegisterModal() {
    val modal = LocalModalBackdrop.current
    DisposableEffect(modal) {
        modal.count++
        onDispose { modal.count-- }
    }
}

// ---------------- 修饰符 ----------------

enum class GlassEdge { None, Top, Bottom, Outline }

/** 内容根节点：毛玻璃 + 可模糊时登记为模糊来源，其他情况不做任何事 */
@Composable
fun Modifier.glassSource(state: HazeState): Modifier {
    val spec = LocalGlass.current
    return if (spec.isGlass && spec.blurActive) this.haze(state) else this
}

/**
 * 玻璃表面。只给"压在内容上方"的栏位/浮条/面板用，绝不用在网格格子上。
 *
 * - 纯色风格：等价于今天的不透明 [solidColor]。
 * - 毛玻璃 + 可模糊 + 有来源：Haze 实时模糊背后的内容 + 着色 + 发丝线/高光。
 * - 毛玻璃但不能模糊：更不透明的着色 + 发丝线（API 29–31、省电、低内存、降低特效，或者背后是视频）。
 *
 * 注意：调用方不能在 [state] 对应的来源节点内部（Haze 的硬性约束）。
 */
@OptIn(ExperimentalHazeApi::class)
@Composable
fun Modifier.glassSurface(
    state: HazeState?,
    shape: Shape = RectangleShape,
    solidColor: Color = MaterialTheme.colorScheme.surface,
    edge: GlassEdge = if (shape == RectangleShape) GlassEdge.Bottom else GlassEdge.Outline,
    blurRadius: Dp = Dp.Unspecified
): Modifier {
    val spec = LocalGlass.current
    if (!spec.isGlass) {
        return if (shape == RectangleShape) this.background(solidColor) else this.clip(shape).background(solidColor, shape)
    }
    val bg = MaterialTheme.colorScheme.background
    val base = if (state != null && spec.blurActive) {
        val radius = if (blurRadius != Dp.Unspecified) blurRadius
        else if (shape == RectangleShape) spec.barBlur else spec.pillBlur
        val style = remember(spec, bg, radius) {
            HazeStyle(
                backgroundColor = bg,
                tint = HazeTint(spec.barTint),
                blurRadius = radius,
                noiseFactor = spec.noise,
                // 滚动中暂停模糊时 Haze 画的是 fallbackTint：用与模糊时相同的着色，切换只是"糊/不糊"
                fallbackTint = HazeTint(if (spec.pauseBlurWhileScrolling) spec.barTint else spec.fallbackTint)
            )
        }
        // 输入缩到 1/2 再模糊（Haze 同时把半径减半，观感几乎不变）：离屏缓冲只有 1/4 像素，
        // 实测是毛玻璃滚动开销的主要来源（见 tmp/20261121-verify/7-glass/VERIFY.md）
        val scrolling = LocalGlassScrolling.current
        val pause = spec.pauseBlurWhileScrolling
        // 暂停模糊时的"雾"：0 → 1 由滚动状态驱动（进 90ms、出 220ms）。
        // 值只在绘制阶段读：滚动开始/结束不重组，只重画这一个栏位，代价是一次纯色填充。
        val veil = remember { Animatable(0f) }
        if (pause && scrolling != null) {
            LaunchedEffect(scrolling, veil) {
                snapshotFlow { scrolling.value }.collectLatest { s ->
                    if (s) veil.animateTo(1f, tween(90, easing = LinearOutSlowInEasing))
                    else veil.animateTo(0f, tween(220, easing = FastOutSlowInEasing))
                }
            }
        }
        val veilColor = spec.pausedVeil
        this.clip(shape).hazeChild(state, style) {
            inputScale = HazeInputScale.Fixed(spec.inputScale)
            // 读状态发生在 Haze 的 observeReads 里：滚动开始/结束只让这一个节点更新，不重组
            blurEnabled = !(pause && scrolling?.value == true)
        }.drawBehind {
            // 画在模糊/着色之上、栏位内容之下
            val a = veil.value
            if (a > 0.001f) drawRect(veilColor, alpha = a)
        }
    } else {
        if (shape == RectangleShape) this.background(spec.fallbackTint)
        else this.clip(shape).background(spec.fallbackTint, shape)
    }
    return base.glassEdge(shape, edge, spec)
}

/** 静态玻璃卡片（不模糊，叠在背景渐变上）；纯色风格下是普通的 surface 卡片 */
@Composable
fun Modifier.glassCard(shape: Shape = RoundedCornerShape(20.dp)): Modifier {
    val spec = LocalGlass.current
    val scheme = MaterialTheme.colorScheme
    return if (!spec.isGlass) {
        this.clip(shape).background(scheme.surface, shape)
    } else {
        this.clip(shape).background(spec.cardTint, shape).glassEdge(shape, GlassEdge.Outline, spec)
    }
}

/** 内容内部的小浮层（滚动气泡等）：不能模糊（在来源内部），用高不透明度着色 */
@Composable
fun Modifier.glassPill(shape: Shape = RoundedCornerShape(50)): Modifier {
    val spec = LocalGlass.current
    val scheme = MaterialTheme.colorScheme
    return if (!spec.isGlass) {
        this.clip(shape).background(scheme.surface.copy(alpha = 0.97f), shape)
    } else {
        this.clip(shape).background(spec.pillTint, shape).glassEdge(shape, GlassEdge.Outline, spec)
    }
}

private fun Modifier.glassEdge(shape: Shape, edge: GlassEdge, spec: GlassSpec): Modifier =
    if (edge == GlassEdge.None) this else this.drawWithCache {
        val px = (0.75f * density).coerceAtLeast(1f)
        val outline = if (edge == GlassEdge.Outline) shape.createOutline(size, layoutDirection, this) else null
        val stroke = Stroke(width = px)
        // 高光：上沿一条更亮的渐变线，让玻璃有"厚度"
        val highlightBrush = Brush.verticalGradient(
            0f to spec.highlight, 0.5f to Color.Transparent, startY = 0f, endY = size.height.coerceAtLeast(1f)
        )
        onDrawWithContent {
            drawContent()
            when (edge) {
                GlassEdge.Bottom -> drawLine(spec.hairline, Offset(0f, size.height - px / 2), Offset(size.width, size.height - px / 2), px)
                GlassEdge.Top -> {
                    drawLine(spec.hairline, Offset(0f, px / 2), Offset(size.width, px / 2), px)
                }
                GlassEdge.Outline -> {
                    outline?.let {
                        drawOutline(it, spec.hairline, style = stroke)
                        drawOutline(it, highlightBrush, style = stroke)
                    }
                }
                GlassEdge.None -> Unit
            }
        }
    }

/** 页面背景：纯色风格是 background；毛玻璃是带两团柔和色光的渐变（给玻璃一点可"透"的东西） */
@Composable
fun Modifier.glassBackdrop(): Modifier {
    val spec = LocalGlass.current
    val bg = MaterialTheme.colorScheme.background
    if (!spec.isGlass) return this.background(bg)
    val dark = spec.dark
    return this.drawWithCache {
        val w = size.width
        val h = size.height
        val a = Brush.radialGradient(
            listOf(Color(0xFF7BD8B4).copy(alpha = if (dark) 0.10f else 0.18f), Color.Transparent),
            center = Offset(0.15f * w, 0.05f * h),
            radius = (0.9f * w).coerceAtLeast(1f)
        )
        val b = Brush.radialGradient(
            listOf((if (dark) Color(0xFF6C8CFF) else Color(0xFFA9C4FF)).copy(alpha = if (dark) 0.07f else 0.14f), Color.Transparent),
            center = Offset(0.95f * w, 0.6f * h),
            radius = (0.8f * w).coerceAtLeast(1f)
        )
        onDrawBehind {
            drawRect(bg)
            drawRect(a)
            drawRect(b)
        }
    }
}

/** TopAppBar 的颜色：毛玻璃下透明（由外层玻璃负责底色），纯色下保持今天的 [solid] */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun glassBarColors(solid: Color = MaterialTheme.colorScheme.background): TopAppBarColors {
    val spec = LocalGlass.current
    val c = if (spec.isGlass) Color.Transparent else solid
    return TopAppBarDefaults.topAppBarColors(containerColor = c, scrolledContainerColor = c)
}

/**
 * 内容铺满全屏、栏位压在内容上方的 Scaffold。
 *
 * 内容不再被 padding 挤到两栏之间：[content] 拿到的 PaddingValues 应当作为列表/网格的
 * contentPadding 使用，这样滚动内容会从半透明栏位下面经过（毛玻璃才有东西可模糊）。
 * 顶栏在毛玻璃下自动包一层玻璃；纯色下由 TopAppBar 自己的颜色负责（[solidTopColor] 可为整块顶部区域补底色）。
 * 底栏由调用方自己决定样式（[com.agallary.ui.components.GlassActionBar] 等）。
 */
@Composable
fun GlassScaffold(
    modifier: Modifier = Modifier,
    topBar: @Composable () -> Unit = {},
    bottomBar: @Composable () -> Unit = {},
    solidTopColor: Color? = null,
    content: @Composable (PaddingValues) -> Unit
) {
    val spec = LocalGlass.current
    val haze = remember { HazeState() }
    val scrolling = remember { androidx.compose.runtime.mutableStateOf(false) }
    CompositionLocalProvider(LocalHazeState provides haze, LocalGlassScrolling provides scrolling) {
        Box(modifier.fillMaxSize().glassBackdrop()) {
            Scaffold(
                containerColor = Color.Transparent,
                // 透明容器推不出内容色，显式给 onBackground（否则文字回落成黑色）
                contentColor = MaterialTheme.colorScheme.onBackground,
                topBar = {
                    Box(
                        Modifier
                            .fillMaxWidth()
                            .then(
                                if (spec.isGlass) Modifier.glassSurface(haze, edge = GlassEdge.Bottom)
                                else if (solidTopColor != null) Modifier.background(solidTopColor)
                                else Modifier
                            )
                    ) { topBar() }
                },
                bottomBar = bottomBar
            ) { padding ->
                Box(Modifier.fillMaxSize().glassSource(haze)) {
                    content(padding)
                    NavButtonsProtection(Modifier.align(Alignment.BottomCenter))
                }
            }
        }
    }
}

/**
 * 三键导航区的保护层（手势导航时不画：那里只有一条细手势条，系统也不加遮罩）。
 *
 * 窗口关掉了系统的导航栏对比度遮罩（Theme.kt），所以由这里负责：
 * - 毛玻璃：从内容渐隐到 0.90→0.97 的背景色（上沿 20dp 渐变），按钮下面不再透出清晰的文字；
 * - 纯色：与顶栏同色的不透明底（与 3fbb87e 详情页的观感一致）。
 * 它画在内容之上、栏位之下（Scaffold 的 bottomBar 会盖住它），不接收触摸。
 */
@Composable
private fun NavButtonsProtection(modifier: Modifier) {
    val density = LocalDensity.current
    val tappable = WindowInsets.tappableElement.getBottom(density)
    if (tappable <= 0) return
    val spec = LocalGlass.current
    val bg = MaterialTheme.colorScheme.background
    val navH = with(density) { WindowInsets.navigationBars.getBottom(density).toDp() }
    val fade = if (spec.isGlass) 20.dp else 0.dp
    Box(
        modifier
            .fillMaxWidth()
            .height(navH + fade)
            .drawWithCache {
                val f = (fade.toPx() / size.height.coerceAtLeast(1f)).coerceIn(0f, 1f)
                val brush = Brush.verticalGradient(
                    0f to Color.Transparent,
                    f to bg.copy(alpha = 0.90f),
                    1f to bg.copy(alpha = 0.97f)
                )
                onDrawBehind {
                    if (spec.isGlass) drawRect(brush) else drawRect(bg)
                }
            }
    )
}

/** 列表/网格的 contentPadding：Scaffold 的 padding 加上额外留白 */
@Composable
fun PaddingValues.plus(horizontal: Dp = 0.dp, top: Dp = 0.dp, bottom: Dp = 0.dp): PaddingValues {
    val dir = LocalLayoutDirection.current
    return PaddingValues(
        start = calculateStartPadding(dir) + horizontal,
        end = calculateEndPadding(dir) + horizontal,
        top = calculateTopPadding() + top,
        bottom = calculateBottomPadding() + bottom
    )
}
