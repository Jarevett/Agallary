package com.agallary.ui

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * 多层沉浸式系统栏掩码协调器的 JVM 单元测试（验证主页横屏隐藏状态栏与查看器全沉浸互不闪屏）。
 */
class ImmersiveMaskCoordinatorTest {

    private val statusBit = 1 shl 0
    private val navBit = 1 shl 1
    private val systemBits = statusBit or navBit

    @Test
    fun nestedHomeStatusAndViewerSystemBars_exitingViewerKeepsStatusBarHidden() {
        // 1. Home landscape hides statusBars only
        val t1 = ImmersiveMaskCoordinator.computeTransition(
            prevMask = 0,
            activeMasks = listOf(statusBit)
        )
        assertEquals(statusBit, t1.toHide)
        assertEquals(0, t1.toShow)
        assertEquals(statusBit, t1.nextMask)

        // 2. Viewer opens on top and hides systemBars (status + nav)
        val t2 = ImmersiveMaskCoordinator.computeTransition(
            prevMask = t1.nextMask,
            activeMasks = listOf(statusBit, systemBits)
        )
        assertEquals(systemBits, t2.toHide)
        assertEquals(0, t2.toShow)
        assertEquals(systemBits, t2.nextMask)

        // 3. Viewer disposes back to Home in landscape: ONLY navBit is restored, statusBit stays hidden!
        val t3 = ImmersiveMaskCoordinator.computeTransition(
            prevMask = t2.nextMask,
            activeMasks = listOf(statusBit)
        )
        assertEquals(statusBit, t3.toHide)
        assertEquals(navBit, t3.toShow)
        assertEquals(statusBit, t3.nextMask)

        // 4. Home rotates back to portrait (or pushes Detail screen): statusBit is now restored cleanly
        val t4 = ImmersiveMaskCoordinator.computeTransition(
            prevMask = t3.nextMask,
            activeMasks = emptyList()
        )
        assertEquals(0, t4.toHide)
        assertEquals(statusBit, t4.toShow)
        assertEquals(0, t4.nextMask)
    }
}
