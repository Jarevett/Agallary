package com.agallary.ui

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import com.agallary.util.AppLog

/**
 * 全屏隐藏系统栏（状态栏 + 导航栏），用于"媒体铺满屏幕"的看图/播片页。
 *
 * 要点（决定了"丝滑"还是"突兀"）：
 * 1. 用 `BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE` —— 边缘上滑只临时显示半透明系统栏，
 *    3 秒后自动收回，不会打断浏览，也不会像 `BEHAVIOR_DEFAULT` 那样一碰就钉住；
 * 2. `hide()` 本身是带动画的（系统做），不要在每次重组时重复调用，只在进入页面时调一次；
 * 3. 离开页面必须 `show()` 回来，否则返回首页后状态栏还是隐藏的；
 * 4. 旋转时系统会重建/重排，`DisposableEffect` 不会重跑，所以把意图（进页面就隐藏）写在这里，
 *    旋转后 WindowInsetsController 仍然记住"隐藏"状态，不会闪一下再收起。
 */
@Composable
fun ImmersiveMode(enabled: Boolean = true) {
    val view = LocalView.current
    val context = LocalContext.current
    DisposableEffect(view, enabled) {
        // LocalView.context 通常是 ContextThemeWrapper，不是 Activity，必须往上刨
        val activity = context.findActivity() ?: (view.context.findActivity())
        val window = activity?.window ?: return@DisposableEffect onDispose {}
        // 用 decorView 而不是 Compose 的 LocalView：后者在部分机型上还没 attach 到窗口，
        // InsetsController 拿不到，hide() 会静默失败（表现就是状态栏怎么都藏着不掉）。
        val controller = WindowCompat.getInsetsController(window, window.decorView)
        if (enabled) {
            controller.systemBarsBehavior =
                WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            controller.hide(WindowInsetsCompat.Type.systemBars())
            AppLog.i("沉浸式：隐藏系统栏")
        } else {
            controller.show(WindowInsetsCompat.Type.systemBars())
        }
        onDispose {
            // 恢复系统栏：只在 enabled 时才有必要，避免把别处的状态改掉
            if (enabled) controller.show(WindowInsetsCompat.Type.systemBars())
        }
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
