package com.agallary.av.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 横屏 UI 布局策略与看图操作栏槽位编排的 JVM 单元测试。
 */
class LandscapeUiLayoutTest {

    @Test
    fun landscapeDimensions_detectsLandscapeCorrectly() {
        assertTrue(LandscapeLayoutPolicy.isLandscapeDimensions(widthDp = 914, heightDp = 411))
        assertFalse(LandscapeLayoutPolicy.isLandscapeDimensions(widthDp = 411, heightDp = 914))
        assertFalse(LandscapeLayoutPolicy.isLandscapeDimensions(widthDp = 600, heightDp = 600))
    }

    @Test
    fun twoColumnSheet_requiresLandscapeAndMinWidth() {
        assertTrue(LandscapeLayoutPolicy.useTwoColumnSheet(isLandscape = true, screenWidthDp = 840))
        assertTrue(LandscapeLayoutPolicy.useTwoColumnSheet(isLandscape = true, screenWidthDp = 600))
        assertFalse(LandscapeLayoutPolicy.useTwoColumnSheet(isLandscape = true, screenWidthDp = 599))
        assertFalse(LandscapeLayoutPolicy.useTwoColumnSheet(isLandscape = false, screenWidthDp = 840))
    }

    @Test
    fun partitionTwoColumns_balancesEvenAndOddCards() {
        val (left5, right5) = LandscapeLayoutPolicy.partitionTwoColumns(listOf(0, 1, 2, 3, 4))
        assertEquals(listOf(0, 2, 4), left5)
        assertEquals(listOf(1, 3), right5)

        val (left0, right0) = LandscapeLayoutPolicy.partitionTwoColumns(emptyList<Int>())
        assertTrue(left0.isEmpty())
        assertTrue(right0.isEmpty())
    }

    @Test
    fun compactLandscapeHeights_reduceOcclusionSubstantially() {
        // Compared against portrait 66dp docks and 96dp+ two-row top bars
        assertTrue(LandscapeLayoutPolicy.VIEWER_LANDSCAPE_TOP_PILL_HEIGHT_DP <= 44)
        assertTrue(LandscapeLayoutPolicy.VIEWER_LANDSCAPE_RAIL_WIDTH_DP <= 48)
        assertTrue(LandscapeLayoutPolicy.PLAYER_LANDSCAPE_DOCK_HEIGHT_DP <= 52)
        assertTrue(LandscapeLayoutPolicy.SHELL_LANDSCAPE_TOP_BAR_HEIGHT_DP <= 48)
        assertTrue(LandscapeLayoutPolicy.SHELL_LANDSCAPE_NAV_HEIGHT_DP <= 48)
    }

    @Test
    fun viewerDockLayout_preservesCanonicalSlotOrderForPortraitAndLandscapeRail() {
        val staticSlots = ViewerDockLayout.resolveSlots(
            showShare = true,
            showEdit = true,
            showDelete = true,
            showRestore = false,
            showBookmark = true,
            hasMotion = false,
            hasAnimated = false
        )
        assertEquals(
            listOf(
                ViewerDockSlot.SHARE,
                ViewerDockSlot.EDIT,
                ViewerDockSlot.DELETE,
                ViewerDockSlot.BOOKMARK,
                ViewerDockSlot.INFO
            ),
            staticSlots
        )

        val motionSlots = ViewerDockLayout.resolveSlots(
            showShare = true,
            showEdit = true,
            showDelete = true,
            showRestore = false,
            showBookmark = true,
            hasMotion = true,
            hasAnimated = false
        )
        assertEquals(
            listOf(
                ViewerDockSlot.SHARE,
                ViewerDockSlot.EDIT,
                ViewerDockSlot.DELETE,
                ViewerDockSlot.PLAY_MOTION,
                ViewerDockSlot.BOOKMARK,
                ViewerDockSlot.INFO
            ),
            motionSlots
        )

        val trashSlots = ViewerDockLayout.resolveSlots(
            showShare = false,
            showEdit = false,
            showDelete = true,
            showRestore = true,
            showBookmark = false,
            hasMotion = false,
            hasAnimated = false
        )
        assertEquals(
            listOf(ViewerDockSlot.RESTORE, ViewerDockSlot.DELETE, ViewerDockSlot.INFO),
            trashSlots
        )
    }
}
