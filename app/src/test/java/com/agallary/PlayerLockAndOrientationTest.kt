package com.agallary.av.ui

import android.content.pm.ActivityInfo
import com.agallary.model.ScreenOrientation
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 覆盖播放器锁屏自动沉浸状态机（Req #2）与真横屏切换 / 杜比视界几何视口计算（Req #3）的 JVM 单元测试。
 */
class PlayerLockAndOrientationTest {

    // ---------------- Req #2：锁屏自动沉浸状态机 ----------------

    @Test
    fun lockLifecycle_autoHidesAfterDelay_reRevealsOnTap_andUnlocksCleanly() {
        assertTrue(
            "Lock pill auto-hide delay should be 2–3.5s",
            PlayerLockLogic.LOCK_PILL_AUTO_HIDE_MS in 2_000L..3_500L
        )

        val initial = PlayerLockLogic.State()
        assertFalse(initial.locked)
        assertFalse(initial.lockPillVisible)
        assertTrue(initial.controlsVisible)

        // 1. 点击锁定 → 进入锁定态，短暂显示解锁胶囊，同时隐藏全部常规控件
        val locked = PlayerLockLogic.onLock(initial)
        assertTrue(locked.locked)
        assertTrue(locked.lockPillVisible)
        assertFalse(locked.controlsVisible)
        val gen1 = locked.revealGeneration
        assertEquals(1, gen1)

        // 2. 2.5s 到期自动隐藏 → 进入完全无遮挡沉浸态
        val immersed = PlayerLockLogic.onAutoHideTimeout(locked, expectedGeneration = gen1)
        assertTrue(immersed.locked)
        assertFalse(immersed.lockPillVisible)
        assertFalse(immersed.controlsVisible)

        // 3. 沉浸中轻触画面 → 重新唤出解锁胶囊并递增 generation（重开 2.5s 计时）
        val revealed = PlayerLockLogic.onSurfaceTap(immersed)
        assertTrue(revealed.locked)
        assertTrue(revealed.lockPillVisible)
        assertEquals(2, revealed.revealGeneration)

        // 4. 旧 generation 的过期定时器到达时不得误隐藏刚唤出的解锁胶囊
        val stillRevealed = PlayerLockLogic.onAutoHideTimeout(revealed, expectedGeneration = gen1)
        assertTrue(stillRevealed.lockPillVisible)

        // 5. 可见态再次轻触画面 → 立即收起回到沉浸
        val tappedHide = PlayerLockLogic.onSurfaceTap(stillRevealed)
        assertTrue(tappedHide.locked)
        assertFalse(tappedHide.lockPillVisible)

        // 6. 再次轻触唤出后点击解锁 → 退出锁定并恢复常规控件
        val revealedAgain = PlayerLockLogic.onSurfaceTap(tappedHide)
        assertTrue(revealedAgain.lockPillVisible)
        val unlocked = PlayerLockLogic.onUnlock(revealedAgain)
        assertFalse(unlocked.locked)
        assertFalse(unlocked.lockPillVisible)
        assertTrue(unlocked.controlsVisible)
    }

    @Test
    fun unlockedSurfaceTap_togglesRegularControlsOnly() {
        val s0 = PlayerLockLogic.State()
        val s1 = PlayerLockLogic.onSurfaceTap(s0)
        assertFalse(s1.locked)
        assertFalse(s1.lockPillVisible)
        assertFalse(s1.controlsVisible)

        val s2 = PlayerLockLogic.onSurfaceTap(s1)
        assertFalse(s2.locked)
        assertTrue(s2.controlsVisible)
    }

    // ---------------- Req #3：真横竖屏切换与基线恢复 ----------------

    @Test
    fun orientationToggleAndBaselineRestore() {
        assertEquals(
            ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE,
            PlayerOrientationLogic.toggleTargetOrientation(isCurrentlyLandscape = false)
        )
        assertEquals(
            ActivityInfo.SCREEN_ORIENTATION_PORTRAIT,
            PlayerOrientationLogic.toggleTargetOrientation(isCurrentlyLandscape = true)
        )

        assertEquals(
            ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT,
            PlayerOrientationLogic.baselineOrientation(ScreenOrientation.PORTRAIT)
        )
        assertEquals(
            ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE,
            PlayerOrientationLogic.baselineOrientation(ScreenOrientation.LANDSCAPE)
        )
        assertEquals(
            ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED,
            PlayerOrientationLogic.baselineOrientation(ScreenOrientation.SYSTEM)
        )
    }

    // ---------------- Req #3：杜比视界视口与旋转几何 ----------------

    @Test
    fun normalizeRotation_handlesNegativeAndOverflowAngles() {
        assertEquals(0, PlayerOrientationLogic.normalizeRotation(0))
        assertEquals(90, PlayerOrientationLogic.normalizeRotation(90))
        assertEquals(180, PlayerOrientationLogic.normalizeRotation(180))
        assertEquals(270, PlayerOrientationLogic.normalizeRotation(270))
        assertEquals(270, PlayerOrientationLogic.normalizeRotation(-90))
        assertEquals(90, PlayerOrientationLogic.normalizeRotation(450))
        assertEquals(180, PlayerOrientationLogic.normalizeRotation(-180))
    }

    @Test
    fun effectiveDisplayAspect_handlesUnappliedRotationAndAnamorphicSar() {
        // 常规 16:9 横屏视频（unappliedRot = 0）
        assertEquals(
            16f / 9f,
            PlayerOrientationLogic.effectiveDisplayAspect(1920, 1080, 0, 1f),
            0.001f
        )
        // 未应用 90° / 270° 旋转的 1920x1080 竖拍视频 → 有效显示比例应为 9:16
        assertEquals(
            9f / 16f,
            PlayerOrientationLogic.effectiveDisplayAspect(1920, 1080, 90, 1f),
            0.001f
        )
        assertEquals(
            9f / 16f,
            PlayerOrientationLogic.effectiveDisplayAspect(1920, 1080, 270, 1f),
            0.001f
        )
        // MediaCodec 已烘焙旋转（VideoSize 直接报 1080x1920, unappliedRot = 0）→ 绝不二次交换
        assertEquals(
            9f / 16f,
            PlayerOrientationLogic.effectiveDisplayAspect(1080, 1920, 0, 1f),
            0.001f
        )
        // 非方形像素比（如 1440x1080 SAR=4/3 → 16:9）
        assertEquals(
            16f / 9f,
            PlayerOrientationLogic.effectiveDisplayAspect(1440, 1080, 0, 4f / 3f),
            0.001f
        )
    }

    @Test
    fun computeViewport_dv16by9_portraitAndLandscapeFitWithoutDistortion() {
        // 竖屏 1080x2400 播放 16:9 杜比视界：铺满宽度 1080，居中上下黑边
        val vpPort = PlayerOrientationLogic.computeViewport(
            viewWidth = 1080,
            viewHeight = 2400,
            videoWidth = 3840,
            videoHeight = 2160,
            unappliedRotationDegrees = 0
        )
        assertEquals(0, vpPort.x)
        assertEquals(1080, vpPort.width)
        assertEquals(608, vpPort.height)
        assertEquals((2400 - 608) / 2, vpPort.y)

        // 切至真横屏 2400x1080 播放同一条 16:9 杜比视界：铺满高度 1080，居中左右黑边
        val vpLand = PlayerOrientationLogic.computeViewport(
            viewWidth = 2400,
            viewHeight = 1080,
            videoWidth = 3840,
            videoHeight = 2160,
            unappliedRotationDegrees = 0
        )
        assertEquals(0, vpLand.y)
        assertEquals(1080, vpLand.height)
        assertEquals(1920, vpLand.width)
        assertEquals((2400 - 1920) / 2, vpLand.x)
    }

    @Test
    fun computeViewport_dvRotated90_portraitAndLandscapeStayUpright() {
        // 90° 竖拍杜比视界（1920x1080 coded, unappliedRot = 90 → 9:16 竖画面）
        val vpPort = PlayerOrientationLogic.computeViewport(
            viewWidth = 1080,
            viewHeight = 2400,
            videoWidth = 1920,
            videoHeight = 1080,
            unappliedRotationDegrees = 90
        )
        assertEquals(1080, vpPort.width)
        assertEquals(1920, vpPort.height)
        assertEquals(0, vpPort.x)
        assertEquals(240, vpPort.y)

        // 横屏 2400x1080 下仍保持 9:16 居中，不被横向压扁
        val vpLand = PlayerOrientationLogic.computeViewport(
            viewWidth = 2400,
            viewHeight = 1080,
            videoWidth = 1920,
            videoHeight = 1080,
            unappliedRotationDegrees = 90
        )
        assertEquals(1080, vpLand.height)
        assertEquals(608, vpLand.width)
        assertEquals(0, vpLand.y)
        assertEquals((2400 - 608) / 2, vpLand.x)
    }

    @Test
    fun computeViewport_zoomAndFillModes() {
        val zoom = PlayerOrientationLogic.computeViewport(
            viewWidth = 2400,
            viewHeight = 1080,
            videoWidth = 1920,
            videoHeight = 1080,
            unappliedRotationDegrees = 0,
            resizeMode = PlayerOrientationLogic.ResizeMode.ZOOM
        )
        assertEquals(2400, zoom.width)
        assertEquals(1350, zoom.height)
        assertEquals(0, zoom.x)
        assertEquals(-135, zoom.y)

        val fill = PlayerOrientationLogic.computeViewport(
            viewWidth = 2400,
            viewHeight = 1080,
            videoWidth = 1920,
            videoHeight = 1080,
            unappliedRotationDegrees = 0,
            resizeMode = PlayerOrientationLogic.ResizeMode.FILL
        )
        assertEquals(0, fill.x)
        assertEquals(0, fill.y)
        assertEquals(2400, fill.width)
        assertEquals(1080, fill.height)
    }

    @Test
    fun detectTexMatrixRotation_recognizesOesMatrices() {
        val androidYFlip0 = floatArrayOf(
            1f, 0f, 0f, 0f,
            0f, -1f, 0f, 0f,
            0f, 0f, 1f, 0f,
            0f, 1f, 0f, 1f
        )
        assertEquals(0, PlayerOrientationLogic.detectTexMatrixRotation(androidYFlip0))

        val glIdentity0 = floatArrayOf(
            1f, 0f, 0f, 0f,
            0f, 1f, 0f, 0f,
            0f, 0f, 1f, 0f,
            0f, 0f, 0f, 1f
        )
        assertEquals(0, PlayerOrientationLogic.detectTexMatrixRotation(glIdentity0))

        val androidYFlip180 = floatArrayOf(
            -1f, 0f, 0f, 0f,
            0f, 1f, 0f, 0f,
            0f, 0f, 1f, 0f,
            1f, 0f, 0f, 1f
        )
        assertEquals(180, PlayerOrientationLogic.detectTexMatrixRotation(androidYFlip180))

        val rot90 = floatArrayOf(
            0f, 1f, 0f, 0f,
            1f, 0f, 0f, 0f,
            0f, 0f, 1f, 0f,
            0f, 0f, 0f, 1f
        )
        assertEquals(90, PlayerOrientationLogic.detectTexMatrixRotation(rot90))

        val rot270 = floatArrayOf(
            0f, -1f, 0f, 0f,
            -1f, 0f, 0f, 0f,
            0f, 0f, 1f, 0f,
            1f, 1f, 0f, 1f
        )
        assertEquals(270, PlayerOrientationLogic.detectTexMatrixRotation(rot270))
    }
}
