package com.agallary

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.getValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.agallary.ui.GalleryRoot
import com.agallary.ui.GalleryViewModel
import com.agallary.ui.theme.AgallaryTheme

class MainActivity : ComponentActivity() {

    private val vm: GalleryViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        vm.openIncoming(intent)
        // 帧日志本身有开销（FrameMetrics 回调 + 字符串），默认不开，测量时按需打开：
        //   adb shell setprop log.tag.AgallaryFrames D   （关闭：setprop log.tag.AgallaryFrames INFO）
        if (BuildConfig.DEBUG && android.util.Log.isLoggable("AgallaryFrames", android.util.Log.DEBUG)) {
            installFrameLogger()
        }
        setContent {
            val prefs by vm.prefs.collectAsStateWithLifecycle()
            val loaded by vm.prefsLoaded.collectAsStateWithLifecycle()
            AgallaryTheme(
                themeMode = prefs.themeMode,
                themeStyle = prefs.themeStyle,
                reduceEffects = prefs.reduceEffects
            ) {
                // 偏好读到之前只画背景（DataStore 首读 ~10ms，时间流本来也要等它）
                if (loaded) GalleryRoot(vm)
                else androidx.compose.foundation.layout.Box(
                    androidx.compose.ui.Modifier.fillMaxSize()
                        .background(androidx.compose.material3.MaterialTheme.colorScheme.background)
                )
            }
        }
    }

    /**
     * 【仅调试版】帧耗时记录：只记 ≥32ms 的慢帧，并限速每秒最多 4 行，
     * 用来把 gfxinfo 的"掉帧"拆成 布局/绘制/同步/GPU 各段，判断瓶颈在哪个线程。
     */
    private fun installFrameLogger() {
        val thread = android.os.HandlerThread("FrameMetrics").apply { start() }
        val handler = android.os.Handler(thread.looper)
        var windowStart = 0L
        var logged = 0
        var slow = 0
        var total = 0
        window.addOnFrameMetricsAvailableListener({ _, m, _ ->
            total++
            val ms = m.getMetric(android.view.FrameMetrics.TOTAL_DURATION) / 1_000_000
            if (ms < 32) return@addOnFrameMetricsAvailableListener
            slow++
            val now = android.os.SystemClock.uptimeMillis()
            if (now - windowStart > 1000) { windowStart = now; logged = 0 }
            if (logged++ >= 4 || !com.agallary.util.AppLog.verbose) return@addOnFrameMetricsAvailableListener
            fun n(id: Int) = m.getMetric(id) / 1_000_000
            com.agallary.util.AppLog.d(
                "[Frame] total=${ms}ms input=${n(android.view.FrameMetrics.INPUT_HANDLING_DURATION)} " +
                    "anim=${n(android.view.FrameMetrics.ANIMATION_DURATION)} " +
                    "layout=${n(android.view.FrameMetrics.LAYOUT_MEASURE_DURATION)} " +
                    "draw=${n(android.view.FrameMetrics.DRAW_DURATION)} " +
                    "sync=${n(android.view.FrameMetrics.SYNC_DURATION)} " +
                    "gpu=${n(android.view.FrameMetrics.COMMAND_ISSUE_DURATION)}+${n(android.view.FrameMetrics.SWAP_BUFFERS_DURATION)} " +
                    "slow=$slow/$total"
            )
        }, handler)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        vm.openIncoming(intent)
    }
}
