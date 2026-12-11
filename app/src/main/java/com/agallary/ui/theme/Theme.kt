package com.agallary.ui.theme

import android.app.Activity
import android.app.ActivityManager
import android.content.Context
import android.os.Build
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.blur
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.view.WindowCompat
import com.agallary.data.ThemeStyle
import com.agallary.util.AppLog
import com.agallary.util.DevicePerfTier

/**
 * 统一设计令牌：圆角层级、间距网格与标准形状。
 * 所有相册页面、查看器、音视频播放器、弹窗与底部面板共用这一套几何比例，保证跨界面完全一致。
 */
object GalleryTokens {
    object Radius {
        val Micro = 8.dp
        val Thumb = 12.dp
        val Control = 16.dp
        val Menu = 20.dp
        val Card = 22.dp
        val Dialog = 28.dp
        val Sheet = 28.dp
        val Dock = 33.dp
    }

    object Spacing {
        val Xs = 4.dp
        val Sm = 8.dp
        val Md = 12.dp
        val Lg = 16.dp
        val Xl = 20.dp
        val Xxl = 24.dp
        val Section = 28.dp
    }

    val ThumbShape = RoundedCornerShape(Radius.Thumb)
    val ControlShape = RoundedCornerShape(Radius.Control)
    val MenuShape = RoundedCornerShape(Radius.Menu)
    val CardShape = RoundedCornerShape(Radius.Card)
    val DialogShape = RoundedCornerShape(Radius.Dialog)
    val SheetTopShape = RoundedCornerShape(topStart = Radius.Sheet, topEnd = Radius.Sheet)
    val DockShape = RoundedCornerShape(Radius.Dock)
    val PillShape = CircleShape
}

/** 等宽数字排版：日期、数量、百分比、播放时长、分辨率动画变化时不抖动 */
fun TextStyle.tabular(): TextStyle = copy(fontFeatureSettings = "tnum")

// 品牌主色：柔和清透的青玉色（深浅模式均兼顾光学质感与可读性）
private val AccentDark = Color(0xFF7EE0BA)
private val AccentSolidDark = Color(0xFF7BD8B4)

// ---------------- 纯色（SOLID）：克制现代中性灰阶 + 青玉点缀 ----------------

private val DarkColors = darkColorScheme(
    primary = AccentSolidDark,
    onPrimary = Color(0xFF00382A),
    primaryContainer = Color(0xFF0E493A),
    onPrimaryContainer = Color(0xFFA8F7D6),
    secondary = Color(0xFFB4CCC2),
    onSecondary = Color(0xFF1D352D),
    background = Color(0xFF0C0E11),
    onBackground = Color(0xFFE9EDF0),
    surface = Color(0xFF15181C),
    onSurface = Color(0xFFE9EDF0),
    surfaceVariant = Color(0xFF21262B),
    onSurfaceVariant = Color(0xFFB3BCC4),
    outline = Color(0xFF394148),
    outlineVariant = Color(0xFF272D33),
    error = Color(0xFFFF8F86),
    onError = Color(0xFF5A0B08),
    surfaceContainerLowest = Color(0xFF090B0E),
    surfaceContainerLow = Color(0xFF13161A),
    surfaceContainer = Color(0xFF181C21),
    surfaceContainerHigh = Color(0xFF1F242A),
    surfaceContainerHighest = Color(0xFF292F36),
    surfaceDim = Color(0xFF0C0E11),
    surfaceBright = Color(0xFF2E343B),
    secondaryContainer = Color(0xFF1E3932),
    onSecondaryContainer = Color(0xFFCDEFE3)
)

private val LightColors = lightColorScheme(
    primary = Color(0xFF00695A),
    onPrimary = Color.White,
    primaryContainer = Color(0xFFBFF2E0),
    onPrimaryContainer = Color(0xFF00211B),
    secondary = Color(0xFF47625A),
    onSecondary = Color.White,
    background = Color(0xFFF6F9F8),
    onBackground = Color(0xFF141918),
    surface = Color(0xFFFFFFFF),
    onSurface = Color(0xFF141918),
    surfaceVariant = Color(0xFFE2EAE6),
    onSurfaceVariant = Color(0xFF495450),
    outline = Color(0xFF74807B),
    outlineVariant = Color(0xFFD5DFDA),
    error = Color(0xFFBA261E),
    onError = Color.White,
    surfaceContainerLowest = Color(0xFFFFFFFF),
    surfaceContainerLow = Color(0xFFF2F6F4),
    surfaceContainer = Color(0xFFECF1EF),
    surfaceContainerHigh = Color(0xFFE5ECE9),
    surfaceContainerHighest = Color(0xFFDFE7E4),
    surfaceDim = Color(0xFFD6DFDC),
    surfaceBright = Color(0xFFF6F9F8),
    secondaryContainer = Color(0xFFD0EEE4),
    onSecondaryContainer = Color(0xFF07211B)
)

// ---------------- 毛玻璃 / 透明（GLASS / TRANSPARENT）：高对比光学层级 ----------------

private val GlassDarkColors = DarkColors.copy(
    primary = AccentDark,
    onPrimary = Color(0xFF003326),
    primaryContainer = Color(0xFF0E4537),
    onPrimaryContainer = Color(0xFFB5FCE0),
    background = Color(0xFF080A0D),
    onBackground = Color(0xFFF3F6F9),
    surface = Color(0xFF13171C),
    onSurface = Color(0xFFF3F6F9),
    surfaceVariant = Color(0xFF1E242B),
    onSurfaceVariant = Color(0xFFBFC8D0),
    outline = Color(0xFF434C55),
    outlineVariant = Color(0xFF283038),
    error = Color(0xFFFFA39B),
    surfaceContainerLow = Color(0xFF12161B),
    surfaceContainer = Color(0xFF171C22),
    surfaceContainerHigh = Color(0xFF1E242B),
    surfaceContainerHighest = Color(0xFF272E37)
)

private val GlassLightColors = LightColors.copy(
    primary = Color(0xFF00574A),
    onPrimary = Color.White,
    primaryContainer = Color(0xFFC2F3E3),
    onPrimaryContainer = Color(0xFF00221B),
    background = Color(0xFFF2F6F5),
    onBackground = Color(0xFF101516),
    surface = Color(0xFFFFFFFF),
    onSurface = Color(0xFF101516),
    surfaceVariant = Color(0xFFE1EAE6),
    onSurfaceVariant = Color(0xFF3E4A46),
    outline = Color(0xFF6B7773),
    outlineVariant = Color(0xFFD2DDD8),
    error = Color(0xFFA61D17)
)

private val AppTypography = Typography(
    displaySmall = TextStyle(
        fontSize = 28.sp,
        fontWeight = FontWeight.SemiBold,
        lineHeight = 34.sp,
        letterSpacing = (-0.5).sp
    ),
    headlineSmall = TextStyle(
        fontSize = 23.sp,
        fontWeight = FontWeight.SemiBold,
        lineHeight = 29.sp,
        letterSpacing = (-0.4).sp
    ),
    titleLarge = TextStyle(
        fontSize = 20.sp,
        fontWeight = FontWeight.SemiBold,
        lineHeight = 26.sp,
        letterSpacing = (-0.3).sp
    ),
    titleMedium = TextStyle(
        fontSize = 16.sp,
        fontWeight = FontWeight.SemiBold,
        lineHeight = 22.sp,
        letterSpacing = (-0.2).sp
    ),
    titleSmall = TextStyle(
        fontSize = 14.sp,
        fontWeight = FontWeight.SemiBold,
        lineHeight = 20.sp,
        letterSpacing = (-0.1).sp
    ),
    bodyLarge = TextStyle(
        fontSize = 15.sp,
        fontWeight = FontWeight.Normal,
        lineHeight = 22.sp,
        letterSpacing = 0.sp
    ),
    bodyMedium = TextStyle(
        fontSize = 14.sp,
        fontWeight = FontWeight.Normal,
        lineHeight = 20.sp,
        letterSpacing = 0.sp
    ),
    bodySmall = TextStyle(
        fontSize = 12.5.sp,
        fontWeight = FontWeight.Normal,
        lineHeight = 18.sp,
        letterSpacing = 0.1.sp
    ),
    labelLarge = TextStyle(
        fontSize = 14.sp,
        fontWeight = FontWeight.Medium,
        lineHeight = 20.sp,
        letterSpacing = 0.sp
    ),
    labelMedium = TextStyle(
        fontSize = 12.sp,
        fontWeight = FontWeight.Medium,
        lineHeight = 16.sp,
        letterSpacing = 0.1.sp,
        fontFeatureSettings = "tnum"
    ),
    labelSmall = TextStyle(
        fontSize = 11.sp,
        fontWeight = FontWeight.Medium,
        lineHeight = 15.sp,
        letterSpacing = 0.2.sp,
        fontFeatureSettings = "tnum"
    )
)

private val AppShapes = Shapes(
    small = GalleryTokens.ThumbShape,
    medium = GalleryTokens.ControlShape,
    large = GalleryTokens.CardShape,
    extraLarge = GalleryTokens.DialogShape
)

/**
 * @param themeMode 0=跟随系统，1=浅色，2=深色
 * @param themeStyle 毛玻璃（实时模糊，默认）/ 透明（半透明玻璃质感，无实时模糊）/ 纯色
 * @param reduceEffects 兼容保留参数（1.6.1 已整合为 ThemeStyle.TRANSPARENT，并移除省电自动降级）
 */
@Composable
fun AgallaryTheme(
    themeMode: Int = 0,
    themeStyle: ThemeStyle = ThemeStyle.GLASS,
    reduceEffects: Boolean = false,
    content: @Composable () -> Unit
) {
    val dark = when (themeMode) {
        1 -> false
        2 -> true
        else -> isSystemInDarkTheme()
    }
    val effectiveStyle = if (themeStyle == ThemeStyle.GLASS && reduceEffects) ThemeStyle.TRANSPARENT else themeStyle
    val translucent = effectiveStyle != ThemeStyle.SOLID
    val scheme = when {
        translucent && dark -> GlassDarkColors
        translucent -> GlassLightColors
        dark -> DarkColors
        else -> LightColors
    }
    val view = LocalView.current
    val context = LocalContext.current
    val lowRam = remember(context) {
        (context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager)?.isLowRamDevice == true
    }
    val lowPerfHaze = remember(context) { DevicePerfTier.isLowPerfHaze(context) }
    // 1.6.1 Req #11：已移除省电模式自动降级；仅在「毛玻璃」且 API 32+ 非极低内存设备上开启实时模糊，
    // 「透明」模式呈现无模糊的通透半透明玻璃，「纯色」模式为不透明纯色。
    val blurActive = effectiveStyle == ThemeStyle.GLASS && Build.VERSION.SDK_INT >= 32 && !lowRam
    val spec = remember(effectiveStyle, dark, blurActive, lowPerfHaze) {
        glassSpec(effectiveStyle, dark, blurActive, reduce = false, adaptiveScrollThrottle = lowPerfHaze)
    }
    LaunchedEffect(effectiveStyle, dark, blurActive, lowRam) {
        AppLog.i(
            "[Theme] style=$effectiveStyle dark=$dark blur=$blurActive alwaysBlur=${!spec.pauseBlurWhileScrolling} " +
                "barAlpha=${spec.barTint.alpha} api=${Build.VERSION.SDK_INT} lowRam=$lowRam"
        )
    }
    if (!view.isInEditMode) {
        SideEffect {
            val window = (context as? Activity)?.window ?: return@SideEffect
            if (Build.VERSION.SDK_INT < 35) {
                @Suppress("DEPRECATION")
                window.statusBarColor = Color.Transparent.toArgb()
                @Suppress("DEPRECATION")
                window.navigationBarColor = Color.Transparent.toArgb()
            }
            WindowCompat.getInsetsController(window, window.decorView).apply {
                isAppearanceLightStatusBars = !dark
                isAppearanceLightNavigationBars = !dark
            }
            if (Build.VERSION.SDK_INT >= 29) window.isNavigationBarContrastEnforced = false
        }
    }
    val modal = remember { ModalBackdrop() }
    CompositionLocalProvider(LocalGlass provides spec, LocalModalBackdrop provides modal) {
        MaterialTheme(colorScheme = scheme, typography = AppTypography, shapes = AppShapes) {
            val target = if (modal.count > 0 && spec.blurActive) 20.dp else 0.dp
            val radius by animateDpAsState(
                targetValue = target,
                animationSpec = Motion.standard(Motion.LONG),
                label = "modalBlur"
            )
            Box(
                Modifier
                    .fillMaxSize()
                    .then(if (radius > 0.5.dp) Modifier.blur(radius) else Modifier)
            ) {
                content()
            }
        }
    }
}
