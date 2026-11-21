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
    error = Color(0xFFFF8A80)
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
    outline = Color(0xFF707974)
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
    // 分段按钮/筛选标签的选中底色：青绿调（M3 默认是偏紫的灰，和主色不搭）
    secondaryContainer = Color(0xFF203B35),
    onSecondaryContainer = Color(0xFFCDEFE3)
)

private val GlassLightColors = LightColors.copy(
    background = Color(0xFFF3F6F5),
    onBackground = Color(0xFF15191A),
    onSurface = Color(0xFF15191A),
    surfaceVariant = Color(0xFFE3EAE7),
    onSurfaceVariant = Color(0xFF3C4542),
    outline = Color(0xFF6F7975),
    secondaryContainer = Color(0xFFCDEBE2),
    onSecondaryContainer = Color(0xFF07201A)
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
