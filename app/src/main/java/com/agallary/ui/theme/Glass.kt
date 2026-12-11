package com.agallary.ui.theme

import android.graphics.Bitmap
import android.graphics.Canvas as AndroidCanvas
import android.graphics.Paint as AndroidPaint
import android.graphics.RadialGradient
import android.graphics.Shader
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.tappableElement
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBarColors
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.drawOutline
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.agallary.data.ThemeStyle
import dev.chrisbanes.haze.ExperimentalHazeApi
import dev.chrisbanes.haze.HazeInputScale
import dev.chrisbanes.haze.HazeState
import dev.chrisbanes.haze.HazeStyle
import dev.chrisbanes.haze.HazeTint
import dev.chrisbanes.haze.haze
import dev.chrisbanes.haze.hazeChild
import kotlin.math.roundToInt

/**
 * 多层光学毛玻璃 / 透明 / 纯色设计令牌。
 *
 * 三种外观模式（1.6.1 Req #11）：
 * - [ThemeStyle.GLASS]（毛玻璃）：实时 Haze 模糊 + 通透磨砂着色 + 方向性高光发丝边缘 + 静态预烘焙极光画布；
 * - [ThemeStyle.TRANSPARENT]（透明）：无实时模糊（零离屏 FBO 开销），保留通透半透明栏位、悬浮胶囊、卡片与光晕画布；
 * - [ThemeStyle.SOLID]（纯色）：克制现代的不透明中性表面。
 */
@Immutable
data class GlassSpec(
    val style: ThemeStyle,
    val dark: Boolean,
    /** 真的在做实时模糊（仅 ThemeStyle.GLASS + API 32+ + 非极低内存） */
    val blurActive: Boolean,
    /** 降低特效（1.6.1 起始终为 false，动效在三种风格下均完整保留） */
    val reduceMotion: Boolean,
    /** 模糊时栏位的着色（通透磨砂玻璃） */
    val barTint: Color,
    /** 透明模式或无模糊能力时栏位的半透明着色 */
    val fallbackTint: Color,
    /** 在内容内部、不能模糊的小浮层（滚动气泡、权限胶囊等） */
    val pillTint: Color,
    /** 静态卡片（设置分组、空状态、音频卡片），叠在背景光晕上 */
    val cardTint: Color,
    /** 弹窗 / 底部面板（毛玻璃下背后应用根节点同步模糊） */
    val dialogTint: Color,
    /** 玻璃边缘的基础发丝线 */
    val hairline: Color,
    /** 玻璃上沿的高光 */
    val highlight: Color,
    /** 方向性光学边缘高光（左上最亮，塑造玻璃折射厚度） */
    val specularTop: Color = highlight,
    /** 玻璃底部极轻的折射回光 */
    val specularBottom: Color = hairline,
    /** 玻璃表面顶部受光微光泽（与 cardTint 预合成进单次渐变填充，零额外通道开销） */
    val innerSheen: Color = Color.Transparent,
    /** 悬浮导航 / 分段控制器激活胶囊的高光底色 */
    val activePillTint: Color = Color.Transparent,
    /** 弹窗与面板的统一背景压暗色 */
    val scrimTint: Color = Color.Black.copy(alpha = 0.36f),
    /** 纯色模式下卡片/菜单的精致微描边 */
    val solidBorder: Color = Color.Transparent,
    /** 保留字段兼容旧引用 */
    val pausedVeil: Color = Color.Transparent,
    val barBlur: Dp = 24.dp,
    val pillBlur: Dp = 20.dp,
    val noise: Float = 0f,
    val inputScale: Float = 0.35f,
    val pauseBlurWhileScrolling: Boolean = false,
    val adaptiveScrollThrottle: Boolean = false
) {
    /** 毛玻璃与透明模式均使用悬浮半透明胶囊/光学边框/极光画布；纯色模式使用不透明表面 */
    val isGlass: Boolean get() = style != ThemeStyle.SOLID
    /** 严格实时毛玻璃（仅 ThemeStyle.GLASS） */
    val isLiveBlurStyle: Boolean get() = style == ThemeStyle.GLASS
}

/** 兼容保留的滚动状态通道（供低端设备或重型背景源在活跃手势瞬间自适应降采样） */
val LocalGlassScrolling = compositionLocalOf<androidx.compose.runtime.MutableState<Boolean>?> { null }

/** 当前模糊源是否为重型画布（如 50MP+ 金字塔瓦片大图）：活跃缩放/拖动期平滑降采样而非关闭毛玻璃 */
val LocalGlassHeavySource = compositionLocalOf { false }

/** 当前页面层是否被上层全屏覆盖（如查看器停稳在主页上方）：true 时自动卸下后台层的 Haze 离屏缓冲节省 ~10MB 内存与 GPU */
val LocalScreenOccluded = compositionLocalOf { false }

/** 省电模式自动关闭 HDR 生效态（2.4.0：系统省电模式开启且「省电模式自动关闭 HDR」打开时为 true，不覆写用户原 HDR 开关） */
val LocalPowerSaveDisableHdr = compositionLocalOf { false }

/** 滚动上报函数：仅在 lowPerfHaze 设备上将主动滚动信号通知到顶/底玻璃栏，停下 50ms 内恢复静止模糊 */
@Composable
fun ReportGlassScrolling(state: androidx.compose.foundation.gestures.ScrollableState) {
    val scrolling = LocalGlassScrolling.current ?: return
    val spec = LocalGlass.current
    if (!spec.adaptiveScrollThrottle || !spec.blurActive) return
    val active by remember(state) { derivedStateOf { state.isScrollInProgress } }
    LaunchedEffect(active, scrolling) {
        if (active) {
            scrolling.value = true
        } else {
            kotlinx.coroutines.delay(50L)
            scrolling.value = false
        }
    }
    DisposableEffect(scrolling) {
        onDispose { scrolling.value = false }
    }
}

internal fun glassSpec(
    style: ThemeStyle,
    dark: Boolean,
    blurActive: Boolean,
    reduce: Boolean,
    adaptiveScrollThrottle: Boolean = false
): GlassSpec {
    val base = if (dark) Color(0xFF12161C) else Color(0xFFFCFEFD)
    val cardBase = if (dark) Color(0xFF161C24) else Color.White
    val isTransparentMode = style == ThemeStyle.TRANSPARENT
    return GlassSpec(
        style = style,
        dark = dark,
        blurActive = blurActive,
        reduceMotion = reduce,
        barTint = base.copy(alpha = if (dark) 0.58f else 0.62f),
        // 透明模式采用清晰通透的半透明玻璃色阶（可见底层画面且文字高对比）；毛玻璃无模糊兜底略高不透明度
        fallbackTint = base.copy(
            alpha = when {
                isTransparentMode && dark -> 0.72f
                isTransparentMode -> 0.76f
                dark -> 0.86f
                else -> 0.90f
            }
        ),
        pillTint = (if (dark) Color(0xFF192028) else Color.White).copy(alpha = if (dark) 0.76f else 0.82f),
        cardTint = cardBase.copy(alpha = if (dark) 0.52f else 0.68f),
        dialogTint = (if (dark) Color(0xFF151A21) else Color(0xFFFAFDFC)).copy(
            alpha = when {
                blurActive && dark -> 0.74f
                blurActive -> 0.80f
                isTransparentMode && dark -> 0.84f
                isTransparentMode -> 0.88f
                else -> 0.94f
            }
        ),
        hairline = if (dark) Color.White.copy(alpha = 0.13f) else Color(0xFF0E1B18).copy(alpha = 0.08f),
        highlight = if (dark) Color.White.copy(alpha = 0.22f) else Color.White.copy(alpha = 0.88f),
        specularTop = if (dark) Color.White.copy(alpha = 0.28f) else Color.White.copy(alpha = 0.95f),
        specularBottom = if (dark) Color.White.copy(alpha = 0.08f) else Color(0xFF0E1B18).copy(alpha = 0.11f),
        innerSheen = if (dark) Color.White.copy(alpha = 0.055f) else Color.White.copy(alpha = 0.30f),
        activePillTint = if (dark) Color(0xFF7EE0BA).copy(alpha = 0.22f) else Color(0xFF00695A).copy(alpha = 0.13f),
        scrimTint = Color.Black.copy(alpha = if (dark) 0.44f else 0.24f),
        solidBorder = if (dark) Color.White.copy(alpha = 0.07f) else Color(0xFF0E1B18).copy(alpha = 0.07f),
        pausedVeil = Color.Transparent,
        barBlur = if (adaptiveScrollThrottle) 20.dp else 24.dp,
        pillBlur = if (adaptiveScrollThrottle) 18.dp else 20.dp,
        inputScale = if (adaptiveScrollThrottle) 0.25f else 0.35f,
        pauseBlurWhileScrolling = false,
        adaptiveScrollThrottle = adaptiveScrollThrottle
    )
}

val LocalGlass = staticCompositionLocalOf {
    glassSpec(ThemeStyle.SOLID, dark = true, blurActive = false, reduce = false)
}

/** 当前 GlassScaffold 的模糊来源；栏位与二级菜单（内容的兄弟节点）用它取背后的内容 */
val LocalHazeState = compositionLocalOf<HazeState?> { null }

// ---------------- 同窗口二级菜单宿主（让下拉菜单复用顶栏同一套实时毛玻璃） ----------------

@Stable
class GlassMenuEntry(val id: Any) {
    /** 锚点在窗口中的坐标（回退用） */
    var anchorInWindow by mutableStateOf(Rect.Zero)
    /** 锚点在宿主容器局部坐标系中的位置（支持旋转容器如横屏视频播放器） */
    var anchorInHost by mutableStateOf<Rect?>(null)
    var onDismiss: () -> Unit = {}
    var content: @Composable ColumnScope.() -> Unit by mutableStateOf({})
}

@Stable
class GlassMenuHost {
    var active by mutableStateOf<GlassMenuEntry?>(null)
    var rootOrigin by mutableStateOf(Offset.Zero)
    var rootSize by mutableStateOf(IntSize.Zero)
    var rootCoords: LayoutCoordinates? = null
}

val LocalGlassMenuHost = compositionLocalOf<GlassMenuHost?> { null }

// ---------------- 同窗口滚动条年月气泡宿主（让时间月份气泡拥有真实毛玻璃模糊） ----------------

@Stable
class GlassScrubState {
    var ownerId: Any? = null
    var label by mutableStateOf("")
    var anchorRightX by mutableFloatStateOf(0f)
    var anchorY by mutableFloatStateOf(0f)
    var rootCoords: LayoutCoordinates? = null
    var rootOrigin by mutableStateOf(Offset.Zero)
}

val LocalGlassScrubHost = compositionLocalOf<GlassScrubState?> { null }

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

/**
 * 内容根节点：毛玻璃 + 可模糊 + [enabled] 为 true 时登记为模糊来源。
 * 透明/纯色模式或 HUD/遮挡隐藏时直接返回 this（零离屏 FBO 开销）。
 */
@Composable
fun Modifier.glassSource(state: HazeState, enabled: Boolean = true): Modifier {
    val spec = LocalGlass.current
    return if (enabled && spec.isGlass && spec.blurActive) this.haze(state) else this
}

/**
 * 光学玻璃表面。只给“压在内容上方”的栏位/浮条/面板/菜单/悬浮 Dock 用，绝不用在网格格子上。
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
        val solidBase = if (shape == RectangleShape) this.background(solidColor)
        else this.clip(shape).background(solidColor, shape)
        return when (edge) {
            GlassEdge.Outline -> solidBase.border(0.75.dp, spec.solidBorder, shape)
            GlassEdge.Bottom, GlassEdge.Top -> solidBase.solidDividerEdge(edge, spec.solidBorder)
            GlassEdge.None -> solidBase
        }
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
                fallbackTint = HazeTint(spec.fallbackTint)
            )
        }
        val scrollingState = LocalGlassScrolling.current
        val heavySource = LocalGlassHeavySource.current
        this.clip(shape).hazeChild(state, style) {
            // 活跃手势期对低端机或 50MP+ 瓦片重型背景平滑降采样至 0.20f（避免 0.14f 过度马赛克且绝不卸载 Haze 层）
            val activeScroll = scrollingState?.value == true && (spec.adaptiveScrollThrottle || heavySource)
            inputScale = HazeInputScale.Fixed(if (activeScroll) 0.20f else spec.inputScale)
            blurEnabled = true
        }
    } else {
        if (shape == RectangleShape) this.background(spec.fallbackTint)
        else this.clip(shape).background(spec.fallbackTint, shape)
    }
    return base.glassRimOnly(shape, edge, spec)
}

/**
 * 单通道静态玻璃卡片（叠在背景光晕上，不模糊，零 Haze 负载）。
 */
@Composable
fun Modifier.glassCard(
    shape: Shape = GalleryTokens.CardShape,
    clipContent: Boolean = true
): Modifier {
    val spec = LocalGlass.current
    val scheme = MaterialTheme.colorScheme
    val base = if (clipContent) this.clip(shape) else this
    if (!spec.isGlass) {
        val fill = scheme.surface
        val borderCol = spec.solidBorder
        return base.drawWithCache {
            val outline = shape.createOutline(size, layoutDirection, this)
            val stroke = Stroke(width = (0.75f * density).coerceAtLeast(1f))
            onDrawWithContent {
                drawOutline(outline, fill)
                drawContent()
                drawOutline(outline, borderCol, style = stroke)
            }
        }
    }
    val topColor = remember(spec.cardTint, spec.innerSheen) {
        spec.innerSheen.compositeOver(spec.cardTint)
    }
    val baseColor = spec.cardTint
    return base.drawWithCache {
        val outline = shape.createOutline(size, layoutDirection, this)
        val px = (0.85f * density).coerceAtLeast(1f)
        val stroke = Stroke(width = px)
        val w = size.width.coerceAtLeast(1f)
        val h = size.height.coerceAtLeast(1f)
        val fillBrush = Brush.verticalGradient(
            0f to topColor,
            0.45f to baseColor,
            1f to baseColor,
            startY = 0f,
            endY = h
        )
        val rimBrush = Brush.linearGradient(
            0f to spec.specularTop,
            0.40f to spec.hairline,
            1f to spec.specularBottom,
            start = Offset.Zero,
            end = Offset(w * 0.85f, h)
        )
        onDrawWithContent {
            drawOutline(outline, fillBrush)
            drawContent()
            drawOutline(outline, rimBrush, style = stroke)
        }
    }
}

/** 弹窗/底部面板玻璃边框修饰符 */
@Composable
fun Modifier.glassModalBorder(shape: Shape = GalleryTokens.DialogShape): Modifier {
    val spec = LocalGlass.current
    return if (spec.isGlass) {
        this.glassRimOnly(shape, GlassEdge.Outline, spec)
    } else {
        this.border(0.75.dp, spec.solidBorder, shape)
    }
}

/** 内容内部的小浮层（滚动气泡、权限胶囊、提示药丸） */
@Composable
fun Modifier.glassPill(shape: Shape = CircleShape): Modifier {
    val spec = LocalGlass.current
    val scheme = MaterialTheme.colorScheme
    if (!spec.isGlass) {
        val fill = scheme.surface.copy(alpha = 0.97f)
        val borderCol = spec.solidBorder
        return this
            .clip(shape)
            .drawWithCache {
                val outline = shape.createOutline(size, layoutDirection, this)
                val stroke = Stroke(width = (0.75f * density).coerceAtLeast(1f))
                onDrawWithContent {
                    drawOutline(outline, fill)
                    drawContent()
                    drawOutline(outline, borderCol, style = stroke)
                }
            }
    }
    val topColor = remember(spec.pillTint, spec.innerSheen) {
        spec.innerSheen.compositeOver(spec.pillTint)
    }
    val baseColor = spec.pillTint
    return this
        .clip(shape)
        .drawWithCache {
            val outline = shape.createOutline(size, layoutDirection, this)
            val px = (0.85f * density).coerceAtLeast(1f)
            val stroke = Stroke(width = px)
            val w = size.width.coerceAtLeast(1f)
            val h = size.height.coerceAtLeast(1f)
            val fillBrush = Brush.verticalGradient(0f to topColor, 0.5f to baseColor, startY = 0f, endY = h)
            val rimBrush = Brush.linearGradient(
                0f to spec.specularTop,
                0.40f to spec.hairline,
                1f to spec.specularBottom,
                start = Offset.Zero,
                end = Offset(w * 0.85f, h)
            )
            onDrawWithContent {
                drawOutline(outline, fillBrush)
                drawContent()
                drawOutline(outline, rimBrush, style = stroke)
            }
        }
}

private fun Modifier.solidDividerEdge(edge: GlassEdge, color: Color): Modifier =
    this.drawWithCache {
        val px = (0.75f * density).coerceAtLeast(1f)
        onDrawWithContent {
            drawContent()
            when (edge) {
                GlassEdge.Bottom -> drawLine(color, Offset(0f, size.height - px / 2), Offset(size.width, size.height - px / 2), px)
                GlassEdge.Top -> drawLine(color, Offset(0f, px / 2), Offset(size.width, px / 2), px)
                else -> Unit
            }
        }
    }

private fun Modifier.glassRimOnly(shape: Shape, edge: GlassEdge, spec: GlassSpec): Modifier =
    if (edge == GlassEdge.None) this else this.drawWithCache {
        val px = (0.85f * density).coerceAtLeast(1f)
        val outline = if (edge == GlassEdge.Outline) shape.createOutline(size, layoutDirection, this) else null
        val stroke = Stroke(width = px)
        val w = size.width.coerceAtLeast(1f)
        val h = size.height.coerceAtLeast(1f)
        val rimBrush = Brush.linearGradient(
            0f to spec.specularTop,
            0.38f to spec.hairline,
            0.78f to spec.hairline.copy(alpha = spec.hairline.alpha * 0.72f),
            1f to spec.specularBottom,
            start = Offset(0f, 0f),
            end = Offset(w * 0.85f, h)
        )
        onDrawWithContent {
            drawContent()
            when (edge) {
                GlassEdge.Bottom -> {
                    drawLine(spec.hairline, Offset(0f, size.height - px / 2), Offset(size.width, size.height - px / 2), px)
                }
                GlassEdge.Top -> {
                    drawLine(spec.specularTop, Offset(0f, px / 2), Offset(size.width, px / 2), px)
                }
                GlassEdge.Outline -> {
                    outline?.let { drawOutline(it, rimBrush, style = stroke) }
                }
                GlassEdge.None -> Unit
            }
        }
    }

/** 1/8 分辨率预烘焙静态极光背景缓存（~129KB，单次纹理贴图替代每帧 3 层全屏径向渐变着色器） */
private object AmbientBackdropCache {
    private data class Key(val bgArgb: Int, val dark: Boolean, val landscape: Boolean)
    @Volatile private var lastKey: Key? = null
    @Volatile private var lastImage: ImageBitmap? = null

    fun get(bg: Color, dark: Boolean, landscape: Boolean): ImageBitmap {
        val key = Key(bg.toArgb(), dark, landscape)
        if (lastKey == key) lastImage?.let { return it }
        synchronized(this) {
            if (lastKey == key) lastImage?.let { return it }
            val w = if (landscape) 240 else 135
            val h = if (landscape) 135 else 240
            val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
            val canvas = AndroidCanvas(bmp)
            canvas.drawColor(key.bgArgb)
            val paint = AndroidPaint(AndroidPaint.ANTI_ALIAS_FLAG)

            fun drawOrb(color: Color, cx: Float, cy: Float, radius: Float) {
                paint.shader = RadialGradient(
                    cx, cy, radius.coerceAtLeast(1f),
                    intArrayOf(color.toArgb(), android.graphics.Color.TRANSPARENT),
                    floatArrayOf(0f, 1f),
                    Shader.TileMode.CLAMP
                )
                canvas.drawRect(0f, 0f, w.toFloat(), h.toFloat(), paint)
            }

            drawOrb(
                Color(0xFF7EE0BA).copy(alpha = if (dark) 0.11f else 0.22f),
                0.14f * w, 0.04f * h, 0.95f * w
            )
            drawOrb(
                (if (dark) Color(0xFF6B92FF) else Color(0xFFA7C7FF)).copy(alpha = if (dark) 0.085f else 0.17f),
                0.94f * w, 0.48f * h, 0.85f * w
            )
            drawOrb(
                (if (dark) Color(0xFF3E9C8E) else Color(0xFFC8EDE1)).copy(alpha = if (dark) 0.06f else 0.16f),
                0.32f * w, 0.92f * h, 0.78f * w
            )

            return bmp.asImageBitmap().also {
                lastKey = key
                lastImage = it
            }
        }
    }
}

/** 页面背景：纯色风格是干净 background；毛玻璃/透明使用 1/8 预烘焙静态极光纹理 */
@Composable
fun Modifier.glassBackdrop(): Modifier {
    val spec = LocalGlass.current
    val bg = MaterialTheme.colorScheme.background
    if (!spec.isGlass) return this.background(bg)
    val dark = spec.dark
    return this.drawWithCache {
        val landscape = size.width > size.height
        val img = AmbientBackdropCache.get(bg, dark, landscape)
        val srcSize = IntSize(img.width, img.height)
        val dstSize = IntSize(
            size.width.roundToInt().coerceAtLeast(1),
            size.height.roundToInt().coerceAtLeast(1)
        )
        onDrawBehind {
            drawImage(
                image = img,
                srcOffset = IntOffset.Zero,
                srcSize = srcSize,
                dstOffset = IntOffset.Zero,
                dstSize = dstSize,
                filterQuality = FilterQuality.Medium
            )
        }
    }
}

/** TopAppBar 的颜色：毛玻璃/透明下透明（由外层玻璃负责底色），纯色下保持 [solid] */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun glassBarColors(solid: Color = MaterialTheme.colorScheme.background): TopAppBarColors {
    val spec = LocalGlass.current
    val c = if (spec.isGlass) Color.Transparent else solid
    return TopAppBarDefaults.topAppBarColors(containerColor = c, scrolledContainerColor = c)
}

/**
 * 内容铺满全屏、栏位压在内容上方的 Scaffold。
 */
@Composable
fun GlassScaffold(
    modifier: Modifier = Modifier,
    topBar: @Composable () -> Unit = {},
    bottomBar: @Composable () -> Unit = {},
    solidTopColor: Color? = null,
    hazeEnabled: Boolean = true,
    content: @Composable (PaddingValues) -> Unit
) {
    val spec = LocalGlass.current
    val occluded = LocalScreenOccluded.current
    val activeHaze = hazeEnabled && !occluded
    val haze = remember { HazeState() }
    val scrolling = remember { mutableStateOf(false) }
    val menuHost = remember { GlassMenuHost() }
    val scrubHost = remember { GlassScrubState() }
    val exposedHaze = if (activeHaze) haze else null
    CompositionLocalProvider(
        LocalHazeState provides exposedHaze,
        LocalGlassScrolling provides scrolling,
        LocalGlassMenuHost provides menuHost,
        LocalGlassScrubHost provides scrubHost
    ) {
        Box(
            modifier
                .fillMaxSize()
                .glassBackdrop()
                .onGloballyPositioned { coords ->
                    menuHost.rootCoords = coords
                    scrubHost.rootCoords = coords
                    val origin = coords.positionInWindow()
                    if (menuHost.rootOrigin != origin) menuHost.rootOrigin = origin
                    if (scrubHost.rootOrigin != origin) scrubHost.rootOrigin = origin
                    if (menuHost.rootSize != coords.size) menuHost.rootSize = coords.size
                }
        ) {
            Scaffold(
                containerColor = Color.Transparent,
                contentColor = MaterialTheme.colorScheme.onBackground,
                topBar = {
                    Box(
                        Modifier
                            .fillMaxWidth()
                            .then(
                                if (spec.isGlass) Modifier.glassSurface(exposedHaze, edge = GlassEdge.Bottom)
                                else if (solidTopColor != null) Modifier.background(solidTopColor)
                                else Modifier
                            )
                    ) { topBar() }
                },
                bottomBar = bottomBar
            ) { padding ->
                Box(Modifier.fillMaxSize().glassSource(haze, enabled = activeHaze)) {
                    content(padding)
                    NavButtonsProtection(Modifier.align(Alignment.BottomCenter))
                }
            }
            GlassScrubOverlay(
                scrubHost = scrubHost,
                haze = exposedHaze
            )
            GlassMenuOverlay(
                menuHost = menuHost,
                haze = exposedHaze,
                solidTopColor = solidTopColor
            )
        }
    }
}

/**
 * 通用毛玻璃二级菜单覆盖容器（供 ViewerScreen / PlayerScreen 等非 GlassScaffold 页面复用）。
 */
@Composable
fun GlassOverlayContainer(
    haze: HazeState?,
    modifier: Modifier = Modifier,
    solidMenuColor: Color? = null,
    content: @Composable BoxScope.() -> Unit
) {
    val menuHost = remember { GlassMenuHost() }
    CompositionLocalProvider(LocalGlassMenuHost provides menuHost) {
        Box(
            modifier
                .fillMaxSize()
                .onGloballyPositioned { coords ->
                    menuHost.rootCoords = coords
                    val origin = coords.positionInWindow()
                    if (menuHost.rootOrigin != origin) menuHost.rootOrigin = origin
                    if (menuHost.rootSize != coords.size) menuHost.rootSize = coords.size
                }
        ) {
            content()
            GlassMenuOverlay(
                menuHost = menuHost,
                haze = haze,
                solidTopColor = solidMenuColor
            )
        }
    }
}

/**
 * 同窗口滚动条年月气泡覆盖层：使用 MutableTransitionState(false) 确保首次触发同样播放完整舒展入场动画。
 */
@Composable
private fun GlassScrubOverlay(
    scrubHost: GlassScrubState,
    haze: HazeState?
) {
    val label = scrubHost.label
    val last = remember { arrayOf("") }
    if (label.isNotBlank()) last[0] = label
    val visibleState = remember { MutableTransitionState(false) }
    visibleState.targetState = label.isNotBlank()
    if (!visibleState.currentState && !visibleState.targetState && last[0].isBlank()) return
    val spec = LocalGlass.current
    val density = LocalDensity.current
    val isRtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    val shape = CircleShape
    val rightGapPx = with(density) { 58.dp.roundToPx() }
    val halfChipOffsetPx = with(density) { 19.dp.roundToPx() }
    val marginPx = with(density) { 10.dp.roundToPx() }
    Box(
        Modifier
            .fillMaxSize()
            .layout { measurable, constraints ->
                val loose = constraints.copy(minWidth = 0, minHeight = 0)
                val placeable = measurable.measure(loose)
                val maxW = constraints.maxWidth
                val maxH = constraints.maxHeight
                val maxX = (maxW - placeable.width - marginPx).coerceAtLeast(marginPx)
                val x = if (isRtl) {
                    val leftEdge = scrubHost.anchorRightX.roundToInt().coerceAtLeast(0)
                    (leftEdge + rightGapPx).coerceIn(marginPx, maxX)
                } else {
                    val rightEdge = if (scrubHost.anchorRightX > 0f) scrubHost.anchorRightX.roundToInt() else maxW
                    (rightEdge - rightGapPx - placeable.width).coerceIn(marginPx, maxX)
                }
                val y = (scrubHost.anchorY.roundToInt() - halfChipOffsetPx)
                    .coerceIn(marginPx, (maxH - placeable.height - marginPx).coerceAtLeast(marginPx))
                layout(maxW, maxH) {
                    placeable.place(x, y)
                }
            }
    ) {
        val originX = if (isRtl) 0f else 1f
        AnimatedVisibility(
            visibleState = visibleState,
            enter = Motion.pillEnter(spec.reduceMotion, TransformOrigin(originX, 0.5f)),
            exit = Motion.pillExit(spec.reduceMotion, TransformOrigin(originX, 0.5f)),
            label = "glassScrubChip"
        ) {
            val pillModifier = if (spec.isGlass) {
                Modifier.glassSurface(
                    state = haze,
                    shape = shape,
                    solidColor = MaterialTheme.colorScheme.surface,
                    edge = GlassEdge.Outline,
                    blurRadius = spec.pillBlur
                )
            } else {
                Modifier
                    .shadow(6.dp, shape, ambientColor = Color.Black.copy(alpha = 0.2f))
                    .clip(shape)
                    .background(MaterialTheme.colorScheme.surface.copy(alpha = 0.98f), shape)
                    .border(0.75.dp, spec.solidBorder, shape)
            }
            Text(
                text = last[0],
                color = MaterialTheme.colorScheme.onSurface,
                style = MaterialTheme.typography.labelLarge.tabular().copy(fontWeight = FontWeight.SemiBold),
                maxLines = 1,
                softWrap = false,
                modifier = pillModifier.padding(horizontal = 16.dp, vertical = 9.dp)
            )
        }
    }
}

/**
 * 同窗口二级菜单覆盖层（1.6.1 Req #5 修复）：
 * 使用 [MutableTransitionState(false)] 驱动 [AnimatedVisibility]，确保查看器/播放器/相册首次打开右上角
 * 三点菜单时也能从 false → true 播放完整的舒展锚点展开动效，与后续打开完全一致。
 */
@Composable
fun GlassMenuOverlay(
    menuHost: GlassMenuHost,
    haze: HazeState?,
    solidTopColor: Color? = null
) {
    val active = menuHost.active
    var lastEntry by remember { mutableStateOf<GlassMenuEntry?>(null) }
    if (active != null) lastEntry = active
    val visibleState = remember { MutableTransitionState(false) }
    visibleState.targetState = active != null

    // 完全收起后清理旧引用，避免离屏持有已关闭菜单的 lambda
    LaunchedEffect(visibleState.isIdle, visibleState.currentState, active) {
        if (visibleState.isIdle && !visibleState.currentState && active == null && lastEntry != null) {
            lastEntry = null
        }
    }

    val shown = active ?: lastEntry
    val spec = LocalGlass.current
    val solidBg = solidTopColor ?: MaterialTheme.colorScheme.surfaceContainerHigh
    val density = LocalDensity.current
    val shape = GalleryTokens.MenuShape

    if (active != null) {
        Box(
            Modifier
                .fillMaxSize()
                .pointerInput(active) {
                    detectTapGestures { active.onDismiss() }
                }
        )
    }

    if (shown == null) return

    val isRtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    val marginPx = with(density) { 10.dp.roundToPx() }
    val gapPx = with(density) { 6.dp.roundToPx() }
    val landscapeBottomSafePx = with(density) { 88.dp.roundToPx() }
    val anchorCenterXApprox = run {
        val local = shown.anchorInHost
        when {
            local != null && local != Rect.Zero -> (local.left + local.right) * 0.5f
            shown.anchorInWindow != Rect.Zero -> ((shown.anchorInWindow.left + shown.anchorInWindow.right) * 0.5f) - menuHost.rootOrigin.x
            else -> -1f
        }
    }
    val anchorCenterYApprox = run {
        val local = shown.anchorInHost
        when {
            local != null && local != Rect.Zero -> (local.top + local.bottom) * 0.5f
            shown.anchorInWindow != Rect.Zero -> ((shown.anchorInWindow.top + shown.anchorInWindow.bottom) * 0.5f) - menuHost.rootOrigin.y
            else -> 0f
        }
    }
    val expandUpward = menuHost.rootSize.height > 0 && anchorCenterYApprox > menuHost.rootSize.height * 0.5f
    val originX = when {
        anchorCenterXApprox >= 0f && menuHost.rootSize.width > 0 ->
            if (anchorCenterXApprox < menuHost.rootSize.width * 0.5f) 0.05f else 0.95f
        isRtl -> 0.05f
        else -> 0.95f
    }
    val menuOrigin = if (expandUpward) TransformOrigin(originX, 1f) else TransformOrigin(originX, 0f)
    Box(
        Modifier
            .fillMaxSize()
            .layout { measurable, constraints ->
                val maxW = constraints.maxWidth
                val maxH = constraints.maxHeight
                val isLandscape = maxW > maxH
                val bottomLimit = if (isLandscape) (maxH - landscapeBottomSafePx).coerceAtLeast(marginPx * 2) else (maxH - marginPx)
                val localAnchor = shown.anchorInHost
                val hasAnchor: Boolean
                val anchorLeft: Int
                val anchorRight: Int
                val anchorBottom: Int
                val anchorTop: Int
                if (localAnchor != null && localAnchor != Rect.Zero) {
                    hasAnchor = true
                    anchorLeft = localAnchor.left.roundToInt()
                    anchorRight = localAnchor.right.roundToInt()
                    anchorBottom = localAnchor.bottom.roundToInt()
                    anchorTop = localAnchor.top.roundToInt()
                } else if (shown.anchorInWindow != Rect.Zero) {
                    hasAnchor = true
                    val origin = menuHost.rootOrigin
                    anchorLeft = (shown.anchorInWindow.left - origin.x).roundToInt()
                    anchorRight = (shown.anchorInWindow.right - origin.x).roundToInt()
                    anchorBottom = (shown.anchorInWindow.bottom - origin.y).roundToInt()
                    anchorTop = (shown.anchorInWindow.top - origin.y).roundToInt()
                } else {
                    hasAnchor = false
                    anchorLeft = 0
                    anchorRight = 0
                    anchorBottom = 0
                    anchorTop = 0
                }
                val openAbove = hasAnchor && ((anchorTop + anchorBottom) / 2 > maxH / 2)
                val availMaxH = if (openAbove) {
                    // 底部 Dock 锚点（如横/竖屏倍速按钮）：向上完整展开，永不被底部边缘截断
                    (anchorTop - gapPx - marginPx).coerceAtLeast(120)
                } else if (isLandscape) {
                    val yBelowStart = if (hasAnchor) (anchorBottom + gapPx).coerceAtLeast(marginPx) else marginPx
                    (bottomLimit - yBelowStart).coerceAtLeast(120)
                } else {
                    (maxH - marginPx * 2).coerceAtLeast(120)
                }
                val loose = constraints.copy(minWidth = 0, minHeight = 0, maxHeight = availMaxH)
                val placeable = measurable.measure(loose)
                val maxX = (maxW - placeable.width - marginPx).coerceAtLeast(marginPx)
                val x = if (!hasAnchor) {
                    if (isRtl) marginPx else maxX
                } else if (isRtl) {
                    anchorLeft.coerceIn(marginPx, maxX)
                } else {
                    (anchorRight - placeable.width).coerceIn(marginPx, maxX)
                }
                val yBelowStart = (anchorBottom + gapPx).coerceAtLeast(marginPx)
                val yAbove = anchorTop - placeable.height - gapPx
                val y = when {
                    !hasAnchor -> marginPx
                    openAbove -> yAbove.coerceIn(marginPx, (maxH - placeable.height - marginPx).coerceAtLeast(marginPx))
                    yBelowStart + placeable.height <= bottomLimit -> yBelowStart
                    !isLandscape -> yAbove.coerceIn(marginPx, (maxH - placeable.height - marginPx).coerceAtLeast(marginPx))
                    else -> yBelowStart.coerceAtMost((bottomLimit - placeable.height).coerceAtLeast(marginPx))
                }
                layout(maxW, maxH) {
                    placeable.place(x, y)
                }
            }
    ) {
        AnimatedVisibility(
            visibleState = visibleState,
            enter = Motion.menuEnter(spec.reduceMotion, menuOrigin),
            exit = Motion.menuExit(spec.reduceMotion, menuOrigin),
            label = "glassMenuOverlay"
        ) {
            val menuModifier = if (spec.isGlass) {
                Modifier
                    .width(IntrinsicSize.Max)
                    .widthIn(min = 180.dp, max = 280.dp)
                    .glassSurface(
                        state = haze,
                        shape = shape,
                        solidColor = solidBg,
                        edge = GlassEdge.Outline,
                        blurRadius = spec.barBlur
                    )
            } else {
                Modifier
                    .width(IntrinsicSize.Max)
                    .widthIn(min = 180.dp, max = 280.dp)
                    .shadow(8.dp, shape, ambientColor = Color.Black.copy(alpha = 0.22f))
                    .clip(shape)
                    .background(solidBg, shape)
                    .border(0.75.dp, spec.solidBorder, shape)
            }
            CompositionLocalProvider(LocalContentColor provides MaterialTheme.colorScheme.onSurface) {
                Column(
                    modifier = menuModifier
                        .clickable(
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null,
                            onClick = {}
                        )
                        .verticalScroll(rememberScrollState())
                        .padding(vertical = 8.dp),
                    content = shown.content
                )
            }
        }
    }
}

/**
 * 三键导航区的保护层（手势导航时不画：那里只有一条细手势条，系统也不加遮罩）。
 */
@Composable
private fun NavButtonsProtection(modifier: Modifier) {
    val density = LocalDensity.current
    val tappable = WindowInsets.tappableElement.getBottom(density)
    if (tappable <= 0) return
    val spec = LocalGlass.current
    val bg = MaterialTheme.colorScheme.background
    val navH = with(density) { WindowInsets.navigationBars.getBottom(density).toDp() }
    val fade = if (spec.isGlass) 22.dp else 0.dp
    Box(
        modifier
            .fillMaxWidth()
            .height(navH + fade)
            .drawWithCache {
                val f = (fade.toPx() / size.height.coerceAtLeast(1f)).coerceIn(0f, 1f)
                val brush = Brush.verticalGradient(
                    0f to Color.Transparent,
                    f to bg.copy(alpha = 0.78f),
                    1f to bg.copy(alpha = 0.90f)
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
