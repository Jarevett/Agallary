package com.agallary.ui

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.os.Build
import android.view.Window
import android.view.WindowManager
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import com.agallary.util.AppLog

/**
 * 全屏隐藏系统栏（状态栏 + 导航栏）并允许内容铺满刘海/挖孔区，用于"媒体铺满屏幕"的看图/播片页。
 *
 * 要点：
 * 1. 用 `BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE` —— 边缘滑动只临时浮现半透明系统栏，
 *    自动收回，不会把画面挤开；
 * 2. 强制窗口启用 `LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS`（API 30+）/ `SHORT_EDGES`（API 28-29），
 *    避免横屏或旋转播放时刘海一侧被系统裁出黑边；
 * 3. `LaunchedEffect` 随 `orientation` 重新确认隐藏态，旋转屏幕不会先 `show()` 再 `hide()` 闪一下；
 * 4. 离开页面时在 `DisposableEffect.onDispose` 里 `show()` 恢复系统栏。
 */
@Composable
fun ImmersiveMode(enabled: Boolean = true) {
    val view = LocalView.current
    val context = LocalContext.current
    val orientation = LocalConfiguration.current.orientation
    val latestEnabled by rememberUpdatedState(enabled)
    var prevApplied by remember(view) { mutableStateOf<Boolean?>(null) }

    LaunchedEffect(view, enabled, orientation) {
        val activity = context.findActivity() ?: view.context.findActivity()
        val window = activity?.window ?: return@LaunchedEffect
        applyDisplayCutoutEdgeToEdge(window)
        if (prevApplied == null && !enabled) {
            // 2.4.2 (#2)：初始挂载且非沉浸态（例如竖屏带控件打开视频）时系统栏本就可见，
            // 避免重复调 show(systemBars()) 触发首帧 WindowInsets 重排闪烁。
            prevApplied = false
            return@LaunchedEffect
        }
        // 用 decorView 而不是 Compose 的 LocalView：后者在部分机型上还没 attach 到窗口，
        // InsetsController 拿不到，hide() 会静默失败。
        val controller = WindowCompat.getInsetsController(window, window.decorView)
        if (enabled) {
            controller.systemBarsBehavior =
                WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            controller.hide(WindowInsetsCompat.Type.systemBars())
            AppLog.i("[Immersive] 隐藏系统栏 orientation=$orientation")
        } else if (prevApplied == true) {
            controller.show(WindowInsetsCompat.Type.systemBars())
        }
        prevApplied = enabled
    }

    DisposableEffect(view) {
        onDispose {
            if (!latestEnabled) return@onDispose
            val activity = context.findActivity() ?: view.context.findActivity()
            val window = activity?.window ?: return@onDispose
            WindowCompat.getInsetsController(window, window.decorView)
                .show(WindowInsetsCompat.Type.systemBars())
        }
    }
}

/** 确保窗口无边铺满（含前置摄像头刘海区域）；幂等检查避免每次进出视频页触发冗余 Window 布局 */
private fun applyDisplayCutoutEdgeToEdge(window: Window) {
    val want = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
        WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
    } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
        WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
    } else {
        WindowCompat.setDecorFitsSystemWindows(window, false)
        return
    }
    if (window.attributes.layoutInDisplayCutoutMode != want) {
        WindowCompat.setDecorFitsSystemWindows(window, false)
        window.attributes = window.attributes.apply { layoutInDisplayCutoutMode = want }
    }
}


/** 从包装过的 Context 里找到真正的 Activity */
private fun Context.findActivity(): Activity? {
    var c: Context = this
    while (c is ContextWrapper) {
        if (c is Activity) return c
        c = c.baseContext
    }
    return null
}
