package com.agallary.ui.theme

import android.app.Activity
import android.app.ActivityManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Build
import android.os.PowerManager
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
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
import androidx.core.content.ContextCompat
import androidx.core.view.WindowCompat
import com.agallary.data.ThemeStyle
import com.agallary.util.AppLog

// 与 AvifViewer 保持一致：青绿主色 + 近黑背景
private val Accent = Color(0xFF7BD8B4)

// ---------------- 纯色（SOLID）：与改版前完全相同，不改变身份 ----------------

private val DarkColors = darkColorScheme(
    primary = Accent,
    onPrimary = Color(0xFF00382A),
    primaryContainer = Color(0xFF00513E),
    onPrimaryContainer = Color(0xFF9BF5D0),
    secondary = Color(0xFFB4CCC2),
    background = Color(0xFF0F1113),
    onBackground = Color(0xFFE2E3E5),
    surface = Color(0xFF16181B),
    onSurface = Color(0xFFE2E3E5),
    surfaceVariant = Color(0xFF22262A),
    onSurfaceVariant = Color(0xFFB9C1C6),
    outline = Color(0xFF3A4045),
    error = Color(0xFFFF8A80),
    // 容器色阶 / 次级容器：M3 默认是偏紫的灰（#2B2930、#4A4458…），会在弹窗、底部面板、分段按钮、
    // 开关轨道上漏出来。这里补成与 surface 同一色相的中性灰 + 青绿调的选中底色；上面的基础色不变。
    surfaceContainerLowest = Color(0xFF0C0E10),
    surfaceContainerLow = Color(0xFF14171A),
    surfaceContainer = Color(0xFF181B1E),
    surfaceContainerHigh = Color(0xFF1F2326),
    surfaceContainerHighest = Color(0xFF2A2E32),
    surfaceDim = Color(0xFF0F1113),
    surfaceBright = Color(0xFF2E3236),
    secondaryContainer = Color(0xFF203B35),
    onSecondaryContainer = Color(0xFFCDEFE3)
)

private val LightColors = lightColorScheme(
    primary = Color(0xFF00695C),
    onPrimary = Color.White,
    primaryContainer = Color(0xFFA7F2DC),
    onPrimaryContainer = Color(0xFF00201A),
    secondary = Color(0xFF4A635B),
    background = Color(0xFFF7FAF8),
    onBackground = Color(0xFF191C1B),
    surface = Color(0xFFFFFFFF),
    onSurface = Color(0xFF191C1B),
    surfaceVariant = Color(0xFFDCE5E0),
    onSurfaceVariant = Color(0xFF404944),
    outline = Color(0xFF707974),
    surfaceContainerLowest = Color(0xFFFFFFFF),
    surfaceContainerLow = Color(0xFFF3F6F5),
    surfaceContainer = Color(0xFFEDF1EF),
    surfaceContainerHigh = Color(0xFFE7ECEA),
    surfaceContainerHighest = Color(0xFFE1E7E4),
    surfaceDim = Color(0xFFD8DEDB),
    surfaceBright = Color(0xFFF7FAF8),
    secondaryContainer = Color(0xFFCDEBE2),
    onSecondaryContainer = Color(0xFF07201A)
)

// ---------------- 毛玻璃（GLASS）：底色更深/更透，文字对比度按最坏情况（纯白/纯黑内容在玻璃下）算 ----------------

private val GlassDarkColors = DarkColors.copy(
    background = Color(0xFF0B0D10),
    onBackground = Color(0xFFE8EAED),
    surface = Color(0xFF14171B),
    onSurface = Color(0xFFE8EAED),
    surfaceVariant = Color(0xFF1E2328),
    onSurfaceVariant = Color(0xFFBAC3C9),
    outline = Color(0xFF3A4147),
    // 红色文字在玻璃栏上的最坏情况（0.80 深色玻璃下是纯白内容）：#FF8A80 只有约 4.2:1，提亮到 ≥ 4.8:1
    error = Color(0xFFFF9E96)
)

private val GlassLightColors = LightColors.copy(
    background = Color(0xFFF3F6F5),
    onBackground = Color(0xFF15191A),
    onSurface = Color(0xFF15191A),
    surfaceVariant = Color(0xFFE3EAE7),
    onSurfaceVariant = Color(0xFF3C4542),
    outline = Color(0xFF6F7975),
    // 浅色玻璃栏的最坏情况是 0.76 白色压在纯黑内容上（≈ #C2C2C2）：
    // 原主色 #00695C 与 M3 默认红 #B3261E 在上面都只有约 3.7:1，加深到 ≥ 4.5:1（取消/全选/删除这类文字按钮）
    primary = Color(0xFF00574C),
    error = Color(0xFF9C1C15)
)

private val AppTypography = Typography(
    headlineSmall = TextStyle(fontSize = 22.sp, fontWeight = FontWeight.SemiBold),
    titleLarge = TextStyle(fontSize = 20.sp, fontWeight = FontWeight.SemiBold, lineHeight = 26.sp),
    titleMedium = TextStyle(fontSize = 16.sp, fontWeight = FontWeight.Medium),
    bodyMedium = TextStyle(fontSize = 14.sp),
    labelLarge = TextStyle(fontSize = 14.sp, fontWeight = FontWeight.Medium),
    labelMedium = TextStyle(fontSize = 12.sp, fontWeight = FontWeight.Medium),
    labelSmall = TextStyle(fontSize = 11.sp, letterSpacing = 0.3.sp)
)

private val AppShapes = Shapes(
    small = RoundedCornerShape(10.dp),
    medium = RoundedCornerShape(16.dp),
    large = RoundedCornerShape(24.dp),
    extraLarge = RoundedCornerShape(28.dp)
)

/**
 * @param themeMode 0=跟随系统，1=浅色，2=深色
 * @param themeStyle 毛玻璃（默认）或纯色
 * @param reduceEffects 用户手动关闭模糊与装饰动效（省电 / 对动效敏感）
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
    val glass = themeStyle == ThemeStyle.GLASS
    val scheme = when {
        glass && dark -> GlassDarkColors
        glass -> GlassLightColors
        dark -> DarkColors
        else -> LightColors
    }
    val view = LocalView.current
    val context = LocalContext.current
    val powerSave = rememberPowerSaveState()
    val lowRam = remember(context) {
        (context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager)?.isLowRamDevice == true
    }
    // Haze 1.1.1 默认只在 API 32+ 开模糊（31 上 RenderNode 失效有已知问题），这里与它保持一致
    val blurActive = glass && Build.VERSION.SDK_INT >= 32 && !powerSave && !lowRam && !reduceEffects
    val spec = remember(themeStyle, dark, blurActive, reduceEffects) {
        glassSpec(themeStyle, dark, blurActive, reduceEffects)
    }
    LaunchedEffect(themeStyle, dark, blurActive, powerSave, reduceEffects) {
        AppLog.i(
            "[Theme] style=$themeStyle dark=$dark blur=$blurActive api=${Build.VERSION.SDK_INT} " +
                "powerSave=$powerSave lowRam=$lowRam reduce=$reduceEffects"
        )
    }
    if (!view.isInEditMode) {
        SideEffect {
            val window = (context as? Activity)?.window ?: return@SideEffect
            window.statusBarColor = Color.Transparent.toArgb()
            WindowCompat.getInsetsController(window, window.decorView)
                .isAppearanceLightStatusBars = !dark
            WindowCompat.getInsetsController(window, window.decorView)
                .isAppearanceLightNavigationBars = !dark
            // 三键导航区由应用自己画保护层（GlassScaffold 的底部渐隐带），不要系统的对比度遮罩：
            // 否则浅色下是一条几乎不透明的白带、深色下是半透明黑带，两种风格的底边都像没做完
            if (Build.VERSION.SDK_INT >= 29) window.isNavigationBarContrastEnforced = false
            @Suppress("DEPRECATION")
            window.navigationBarColor = Color.Transparent.toArgb()
        }
    }
    val modal = remember { ModalBackdrop() }
    CompositionLocalProvider(LocalGlass provides spec, LocalModalBackdrop provides modal) {
        MaterialTheme(colorScheme = scheme, typography = AppTypography, shapes = AppShapes) {
            // 弹窗/底部面板打开时把整个应用模糊一下（弹窗本身是半透明玻璃）：
            // Dialog 是独立窗口，窗口内的模糊够不到它背后，所以反过来模糊应用根节点。只在弹窗期间存在。
            val target = if (modal.count > 0 && spec.blurActive) 18.dp else 0.dp
            val radius by animateDpAsState(target, Motion.standard(Motion.MEDIUM), label = "modalBlur")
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

/** 省电模式是状态：开关时立刻切到无模糊的回退色 */
@Composable
private fun rememberPowerSaveState(): Boolean {
    val context = LocalContext.current
    val pm = remember(context) { context.getSystemService(Context.POWER_SERVICE) as? PowerManager }
    var on by remember { mutableStateOf(pm?.isPowerSaveMode == true) }
    DisposableEffect(context) {
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(c: Context?, i: Intent?) {
                on = pm?.isPowerSaveMode == true
            }
        }
        runCatching {
            ContextCompat.registerReceiver(
                context, receiver,
                IntentFilter(PowerManager.ACTION_POWER_SAVE_MODE_CHANGED),
                ContextCompat.RECEIVER_NOT_EXPORTED
            )
        }
        onDispose { runCatching { context.unregisterReceiver(receiver) } }
    }
    return on
}
