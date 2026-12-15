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
import java.util.WeakHashMap

/**
 * 窗口级沉浸式栏位掩码协调器：
 * - 多层叠加（如首页横屏隐藏状态栏 + 查看器/播放器全沉浸）时求位掩码并集；
 * - 任一层退出/销毁时仅恢复「不再被任何活跃层请求隐藏」的系统栏位，彻底消除转场闪现系统栏的竞态。
 */
internal object ImmersiveMaskCoordinator {
    data class Transition(val toHide: Int, val toShow: Int, val nextMask: Int)

    private val windowOwners = WeakHashMap<Window, LinkedHashMap<Any, Int>>()
    private val windowAppliedMask = WeakHashMap<Window, Int>()

    fun computeTransition(prevMask: Int, activeMasks: Collection<Int>): Transition {
        var desired = 0
        for (m in activeMasks) desired = desired or m
        val toShow = prevMask and desired.inv()
        return Transition(toHide = desired, toShow = toShow, nextMask = desired)
    }

    fun updateOwner(window: Window, token: Any, enabled: Boolean, types: Int): Transition {
        val owners = windowOwners.getOrPut(window) { LinkedHashMap() }
        if (enabled && types != 0) {
            owners[token] = types
        } else {
            owners.remove(token)
        }
        val prevMask = windowAppliedMask[window] ?: 0
        val tr = computeTransition(prevMask, owners.values)
        windowAppliedMask[window] = tr.nextMask
        if (owners.isEmpty()) {
            windowOwners.remove(window)
        }
        return tr
    }
}

/**
 * 全屏隐藏系统栏（状态栏 / 导航栏）并允许内容铺满刘海/挖孔区。
 *
 * 要点：
 * 1. 用 `BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE` —— 边缘滑动只临时浮现半透明系统栏，
 *    自动收回，不会把画面挤开；
 * 2. 强制窗口启用 `LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS`（API 30+）/ `SHORT_EDGES`（API 28-29），
 *    避免横屏或旋转播放时刘海一侧被系统裁出黑边；
 * 3. `LaunchedEffect` 随 `orientation` 重新确认隐藏态，旋转屏幕不会先 `show()` 再 `hide()` 闪一下；
 * 4. 通过 [ImmersiveMaskCoordinator] 协调多层宿主（如主页横屏隐藏状态栏与查看器全屏），离开时只恢复不再需要的栏位。
 */
@Composable
fun ImmersiveMode(
    enabled: Boolean = true,
    types: Int = WindowInsetsCompat.Type.systemBars()
) {
    val view = LocalView.current
    val context = LocalContext.current
    val orientation = LocalConfiguration.current.orientation
    val latestEnabled by rememberUpdatedState(enabled)
    val token = remember(view) { Any() }
    var prevApplied by remember(view) { mutableStateOf<Boolean?>(null) }

    LaunchedEffect(view, enabled, types, orientation) {
        val activity = context.findActivity() ?: view.context.findActivity()
        val window = activity?.window ?: return@LaunchedEffect
        applyDisplayCutoutEdgeToEdge(window)
        if (prevApplied == null && !enabled) {
            // 2.4.2 (#2)：初始挂载且非沉浸态（例如竖屏带控件打开视频）时系统栏本就可见，
            // 避免重复调 show(systemBars()) 触发首帧 WindowInsets 重排闪烁。
            prevApplied = false
            return@LaunchedEffect
        }
        val tr = ImmersiveMaskCoordinator.updateOwner(window, token, enabled, types)
        // 用 decorView 而不是 Compose 的 LocalView：后者在部分机型上还没 attach 到窗口，
        // InsetsController 拿不到，hide() 会静默失败。
        val controller = WindowCompat.getInsetsController(window, window.decorView)
        if (tr.toShow != 0) {
            controller.show(tr.toShow)
        }
        if (tr.toHide != 0) {
            controller.systemBarsBehavior =
                WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            controller.hide(tr.toHide)
            AppLog.i("[Immersive] 隐藏系统栏 mask=${tr.toHide} orientation=$orientation")
        }
        prevApplied = enabled
    }

    DisposableEffect(view) {
        onDispose {
            if (!latestEnabled) return@onDispose
            val activity = context.findActivity() ?: view.context.findActivity()
            val window = activity?.window ?: return@onDispose
            val tr = ImmersiveMaskCoordinator.updateOwner(window, token, enabled = false, types = 0)
            val controller = WindowCompat.getInsetsController(window, window.decorView)
            if (tr.toShow != 0) {
                controller.show(tr.toShow)
            }
            if (tr.toHide != 0) {
                controller.systemBarsBehavior =
                    WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
                controller.hide(tr.toHide)
            }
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
