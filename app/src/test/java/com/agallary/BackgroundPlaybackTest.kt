package com.agallary

import com.agallary.av.media.VideoBackgroundBridge
import com.agallary.av.ui.PlayerBackgroundLogic
import com.agallary.av.ui.PlayerKeepScreenOnLogic
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 1.7.3 视频后台与息屏继续播放策略单元测试（覆盖开关关/开、播放/暂停、横竖屏配置变更、PiP、纯音频、退出释放与通知桥接）。
 */
class BackgroundPlaybackTest {

    @Test
    fun `toggle OFF pauses video on ON_STOP and never starts foreground service or wake lock`() {
        assertFalse(PlayerBackgroundLogic.shouldKeepPlayingOnStop(backgroundVideoPlay = false, isPlaying = true, inPip = false))
        assertFalse(PlayerBackgroundLogic.shouldKeepPlayingOnStop(backgroundVideoPlay = false, isPlaying = false, inPip = false))
        assertFalse(PlayerBackgroundLogic.shouldStartForegroundService(backgroundVideoPlay = false, isPlaying = true))
        assertFalse(PlayerBackgroundLogic.shouldUseWakeLock(backgroundVideoPlay = false))
        assertFalse(
            PlayerBackgroundLogic.shouldDetachVideoSurfaceOnBackground(
                hasVideo = true,
                keepPlayingInBackground = false,
                inPip = false
            )
        )
    }

    @Test
    fun `toggle ON while playing keeps playing on ON_STOP, starts service, enables wake lock, and detaches video surface`() {
        assertTrue(PlayerBackgroundLogic.shouldKeepPlayingOnStop(backgroundVideoPlay = true, isPlaying = true, inPip = false))
        assertTrue(PlayerBackgroundLogic.shouldStartForegroundService(backgroundVideoPlay = true, isPlaying = true))
        assertTrue(PlayerBackgroundLogic.shouldUseWakeLock(backgroundVideoPlay = true))
        assertTrue(
            PlayerBackgroundLogic.shouldDetachVideoSurfaceOnBackground(
                hasVideo = true,
                keepPlayingInBackground = true,
                inPip = false
            )
        )
    }

    @Test
    fun `toggle ON while paused does not keep playing or start foreground service`() {
        assertFalse(PlayerBackgroundLogic.shouldKeepPlayingOnStop(backgroundVideoPlay = true, isPlaying = false, inPip = false))
        assertFalse(PlayerBackgroundLogic.shouldStartForegroundService(backgroundVideoPlay = true, isPlaying = false))
    }

    @Test
    fun `configuration change and PiP mode suppress foreground service and surface detach`() {
        // 配置变更（如分屏/深浅色重建）不拉起后台服务
        assertFalse(
            PlayerBackgroundLogic.shouldStartForegroundService(
                backgroundVideoPlay = true,
                isPlaying = true,
                isChangingConfigurations = true,
                inPip = false
            )
        )
        // 画中画（PiP）保持画面可见，不分离 Surface、不拉起后台服务，且无论开关如何都保持播放
        assertTrue(PlayerBackgroundLogic.shouldKeepPlayingOnStop(backgroundVideoPlay = false, isPlaying = true, inPip = true))
        assertFalse(
            PlayerBackgroundLogic.shouldStartForegroundService(
                backgroundVideoPlay = true,
                isPlaying = true,
                isChangingConfigurations = false,
                inPip = true
            )
        )
        assertFalse(
            PlayerBackgroundLogic.shouldDetachVideoSurfaceOnBackground(
                hasVideo = true,
                keepPlayingInBackground = true,
                inPip = true
            )
        )
    }

    @Test
    fun `audio-only and explicit player exit obey clean lifecycle boundaries`() {
        // 纯音频没有视频 Surface，无需分离 Surface
        assertFalse(
            PlayerBackgroundLogic.shouldDetachVideoSurfaceOnBackground(
                hasVideo = false,
                keepPlayingInBackground = true,
                inPip = false
            )
        )
        // 主动退出播放页（返回/划离）必须停止播放与后台服务
        assertTrue(PlayerBackgroundLogic.shouldStopPlaybackOnExit())
        // 前台防熄屏策略仍仅在视频播放且非 PiP 时生效
        assertTrue(PlayerKeepScreenOnLogic.shouldKeepScreenOn(hasVideo = true, isPlaying = true, inPip = false))
        assertFalse(PlayerKeepScreenOnLogic.shouldKeepScreenOn(hasVideo = true, isPlaying = false, inPip = false))
    }

    @Test
    fun `videoBackgroundBridge token prevents stale player from clearing active callbacks`() {
        var pausedCount = 0
        var stoppedCount = 0
        VideoBackgroundBridge.register(
            token = 101,
            onPause = { pausedCount += 10 },
            onStop = { stoppedCount += 10 }
        )
        // 新播放器覆盖注册后，旧播放器 onDispose 调用 unregister(101) 不能清掉新回调
        VideoBackgroundBridge.register(
            token = 202,
            onPause = { pausedCount += 1 },
            onStop = { stoppedCount += 1 }
        )
        VideoBackgroundBridge.unregister(101)
        VideoBackgroundBridge.dispatchPause()
        VideoBackgroundBridge.dispatchStop()
        assertEquals(1, pausedCount)
        assertEquals(1, stoppedCount)

        // 正确 token 注销后不再分发
        VideoBackgroundBridge.unregister(202)
        VideoBackgroundBridge.dispatchPause()
        VideoBackgroundBridge.dispatchStop()
        assertEquals(1, pausedCount)
        assertEquals(1, stoppedCount)
    }
}
