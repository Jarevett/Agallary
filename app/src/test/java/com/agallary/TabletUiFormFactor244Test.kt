package com.agallary

import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.agallary.ui.theme.UiFormFactorMode
import com.agallary.ui.theme.UiFormFactorPolicy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * v2.4.4 平板横屏 UI 差异化（UiFormFactor）JVM 单元测试：
 * 覆盖手机竖屏、紧凑手机横屏、平板竖屏、平板横屏（含 Samsung Galaxy Tab S9 FE SM-X610 1205×753dp）
 * 以及分屏/边界条件、尺寸令牌单调性与 `[FormFactor]` 日志格式。
 */
class TabletUiFormFactor244Test {

    @Test
    fun classify_phonePortraitAndCompactPhoneLandscape() {
        assertEquals(
            UiFormFactorMode.PHONE_PORTRAIT,
            UiFormFactorPolicy.classify(widthDp = 411, heightDp = 914, smallestScreenWidthDp = 411)
        )
        assertEquals(
            UiFormFactorMode.COMPACT_LANDSCAPE_PHONE,
            UiFormFactorPolicy.classify(widthDp = 914, heightDp = 411, smallestScreenWidthDp = 411, isOrientationLandscape = true)
        )
        // Large flagship phone in landscape (still sw < 600dp and height < 540dp)
        assertEquals(
            UiFormFactorMode.COMPACT_LANDSCAPE_PHONE,
            UiFormFactorPolicy.classify(widthDp = 980, heightDp = 448, smallestScreenWidthDp = 448, isOrientationLandscape = true)
        )
        // Foldable cover screen in landscape
        assertEquals(
            UiFormFactorMode.COMPACT_LANDSCAPE_PHONE,
            UiFormFactorPolicy.classify(widthDp = 820, heightDp = 360, smallestScreenWidthDp = 360, isOrientationLandscape = true)
        )
    }

    @Test
    fun classify_tabletLandscapeAndPortraitAcrossRealDevices() {
        // Samsung Galaxy Tab S9 FE SM-X610 (10.9", 1205x753dp)
        assertEquals(
            UiFormFactorMode.TABLET_LANDSCAPE,
            UiFormFactorPolicy.classify(widthDp = 1205, heightDp = 753, smallestScreenWidthDp = 753, isOrientationLandscape = true)
        )
        assertEquals(
            UiFormFactorMode.TABLET_PORTRAIT,
            UiFormFactorPolicy.classify(widthDp = 753, heightDp = 1205, smallestScreenWidthDp = 753, isOrientationLandscape = false)
        )
        // 8.8" compact tablet landscape
        assertEquals(
            UiFormFactorMode.TABLET_LANDSCAPE,
            UiFormFactorPolicy.classify(widthDp = 1024, heightDp = 640, smallestScreenWidthDp = 640, isOrientationLandscape = true)
        )
        // 8" sw=600dp tablet in landscape where system bars trim screenHeightDp to 552dp (>= 540dp)
        assertEquals(
            UiFormFactorMode.TABLET_LANDSCAPE,
            UiFormFactorPolicy.classify(widthDp = 960, heightDp = 552, smallestScreenWidthDp = 600, isOrientationLandscape = true)
        )
        // 14.6" ultra tablet landscape
        assertEquals(
            UiFormFactorMode.TABLET_LANDSCAPE,
            UiFormFactorPolicy.classify(widthDp = 1480, heightDp = 924, smallestScreenWidthDp = 924, isOrientationLandscape = true)
        )
        // Unfolded large foldable landscape & portrait
        assertEquals(
            UiFormFactorMode.TABLET_LANDSCAPE,
            UiFormFactorPolicy.classify(widthDp = 841, heightDp = 701, smallestScreenWidthDp = 701, isOrientationLandscape = true)
        )
        assertEquals(
            UiFormFactorMode.TABLET_PORTRAIT,
            UiFormFactorPolicy.classify(widthDp = 701, heightDp = 841, smallestScreenWidthDp = 701, isOrientationLandscape = false)
        )
    }

    @Test
    fun classify_splitScreenAndBoundaryThresholds() {
        // Tablet top/bottom split-screen: wide but vertically cramped (< 540dp) -> compact landscape
        assertEquals(
            UiFormFactorMode.COMPACT_LANDSCAPE_PHONE,
            UiFormFactorPolicy.classify(widthDp = 1205, heightDp = 360, smallestScreenWidthDp = 600, isOrientationLandscape = true)
        )
        // Tablet left/right narrow split-screen: narrow width (< 540dp) -> phone portrait
        assertEquals(
            UiFormFactorMode.PHONE_PORTRAIT,
            UiFormFactorPolicy.classify(widthDp = 400, heightDp = 753, smallestScreenWidthDp = 600, isOrientationLandscape = false)
        )
        // Exact sw & height boundary checks
        assertEquals(
            UiFormFactorMode.COMPACT_LANDSCAPE_PHONE,
            UiFormFactorPolicy.classify(widthDp = 900, heightDp = 540, smallestScreenWidthDp = 599, isOrientationLandscape = true)
        )
        assertEquals(
            UiFormFactorMode.COMPACT_LANDSCAPE_PHONE,
            UiFormFactorPolicy.classify(widthDp = 900, heightDp = 539, smallestScreenWidthDp = 600, isOrientationLandscape = true)
        )
        assertEquals(
            UiFormFactorMode.TABLET_LANDSCAPE,
            UiFormFactorPolicy.classify(widthDp = 900, heightDp = 540, smallestScreenWidthDp = 600, isOrientationLandscape = true)
        )
        assertEquals(
            UiFormFactorMode.PHONE_PORTRAIT,
            UiFormFactorPolicy.classify(widthDp = 539, heightDp = 900, smallestScreenWidthDp = 600, isOrientationLandscape = false)
        )
        assertEquals(
            UiFormFactorMode.TABLET_PORTRAIT,
            UiFormFactorPolicy.classify(widthDp = 540, heightDp = 900, smallestScreenWidthDp = 600, isOrientationLandscape = false)
        )
        // Square 600x600 window breaks tie with orientation flag
        assertEquals(
            UiFormFactorMode.TABLET_PORTRAIT,
            UiFormFactorPolicy.classify(widthDp = 600, heightDp = 600, smallestScreenWidthDp = 600, isOrientationLandscape = false)
        )
        assertEquals(
            UiFormFactorMode.TABLET_LANDSCAPE,
            UiFormFactorPolicy.classify(widthDp = 600, heightDp = 600, smallestScreenWidthDp = 600, isOrientationLandscape = true)
        )
    }

    @Test
    fun compactPhoneLandscape_preservesV243CompactTokens() {
        val phoneLand = UiFormFactorPolicy.resolve(
            widthDp = 914,
            heightDp = 411,
            smallestScreenWidthDp = 411,
            isOrientationLandscape = true
        )
        assertTrue(phoneLand.isLandscape)
        assertTrue(phoneLand.isCompactLandscape)
        assertFalse(phoneLand.isTablet)
        assertFalse(phoneLand.isTabletLandscape)

        // System bars & compact Home top/bottom bars
        assertTrue(phoneLand.hideHomeStatusBar)
        assertTrue(phoneLand.hideAudioStatusBar)
        assertTrue(phoneLand.hideViewerBarsWhenChromeVisible)
        assertTrue(phoneLand.hideVideoBarsWhenChromeVisible)
        assertTrue(phoneLand.useCompactHomeTopBar)
        assertEquals(46.dp, phoneLand.homeTopBarHeight)
        assertEquals(46.dp, phoneLand.navDockHeight)
        assertEquals(48.dp, phoneLand.actionBarHeight)

        // ViewerScreen keeps compact 40dp top pills & 46dp right icon rail
        assertTrue(phoneLand.useViewerFloatingTopPills)
        assertTrue(phoneLand.useViewerRightRail)
        assertEquals(40.dp, phoneLand.viewerTopPillHeight)
        assertEquals(46.dp, phoneLand.viewerRailWidth)

        // PlayerScreen keeps compact 40dp top pills & 50dp 1-row bar
        assertTrue(phoneLand.usePlayerFloatingTopPills)
        assertTrue(phoneLand.usePlayerSingleRowDock)
        assertEquals(40.dp, phoneLand.playerTopPillHeight)
        assertEquals(50.dp, phoneLand.playerDockHeight)
    }

    @Test
    fun tabletLandscape_smX610_usesGenerousTabletTokens() {
        val tabLand = UiFormFactorPolicy.resolve(
            widthDp = 1205,
            heightDp = 753,
            smallestScreenWidthDp = 753,
            isOrientationLandscape = true
        )
        val phoneLand = UiFormFactorPolicy.resolve(
            widthDp = 914,
            heightDp = 411,
            smallestScreenWidthDp = 411,
            isOrientationLandscape = true
        )

        assertTrue(tabLand.isLandscape)
        assertTrue(tabLand.isTablet)
        assertTrue(tabLand.isTabletLandscape)
        assertFalse(tabLand.isCompactLandscape)

        // Keep status bar visible on tablet Home & when chrome is visible
        assertFalse(tabLand.hideHomeStatusBar)
        assertFalse(tabLand.hideAudioStatusBar)
        assertFalse(tabLand.hideViewerBarsWhenChromeVisible)
        assertFalse(tabLand.hideVideoBarsWhenChromeVisible)

        // Spacious Home TopBar (64-68dp, 24-26sp title, 48dp touch targets)
        assertFalse(tabLand.useCompactHomeTopBar)
        assertTrue(tabLand.homeTopBarHeight in 64.dp..68.dp)
        assertTrue(tabLand.homeTitleFontSize.value in 24f..26f)
        assertTrue(tabLand.homeTopActionTouchSize >= 48.dp)

        // Spacious Home Bottom Nav & Action Bar (60-64dp pill, 24dp icon, 14-15sp label)
        assertTrue(tabLand.navBarHorizontalLayout)
        assertTrue(tabLand.navDockHeight in 60.dp..64.dp)
        assertTrue(tabLand.navIconSize >= 24.dp)
        assertTrue(tabLand.navLabelFontSize.value in 14f..15f)
        assertTrue(tabLand.navDockHeight > phoneLand.navDockHeight)
        assertTrue(tabLand.navDockMaxWidth > phoneLand.navDockMaxWidth)

        assertTrue(tabLand.actionBarHorizontalLayout)
        assertTrue(tabLand.actionBarHeight in 60.dp..64.dp)
        assertTrue(tabLand.actionBarMaxWidth(compact = true) > phoneLand.actionBarMaxWidth(compact = true))
        assertTrue(tabLand.actionLabelFontSize(compact = false).value >= 14f)

        // ViewerScreen: 52-56dp floating top corner pills + labeled bottom Dock (NO tiny right rail)
        assertTrue(tabLand.useViewerFloatingTopPills)
        assertFalse(tabLand.useViewerRightRail)
        assertTrue(tabLand.viewerTopPillHeight in 52.dp..56.dp)
        assertTrue(tabLand.viewerTopButtonSize >= 48.dp)
        assertTrue(tabLand.viewerDockHeight in 64.dp..68.dp)
        assertTrue("Bottom dock should cover <9% of 753dp tablet height", tabLand.viewerDockHeight.value / 753f < 0.09f)

        // PlayerScreen: 52-56dp top corner pills + 52dp lock + 68-76dp bottom bar + spacious 2-col audio
        assertTrue(tabLand.usePlayerFloatingTopPills)
        assertTrue(tabLand.usePlayerSingleRowDock)
        assertTrue(tabLand.playerTopPillHeight in 52.dp..56.dp)
        assertTrue(tabLand.playerLockButtonSize >= 52.dp)
        assertTrue(tabLand.playerDockHeight in 68.dp..76.dp)
        assertTrue(tabLand.playerPlayButtonSize >= 48.dp)
        assertTrue(tabLand.playerSeekTrackHeight > phoneLand.playerSeekTrackHeight)
        assertTrue(tabLand.playerTimeFontSize.value > phoneLand.playerTimeFontSize.value)
        assertTrue(tabLand.useAudioTwoColumnStage)
        assertTrue(tabLand.audioArtSize >= 200.dp)
        assertTrue(tabLand.audioArtSize > phoneLand.audioArtSize)

        // Sheets: 2-column spacious layout
        assertTrue(tabLand.useTwoColumnSheet)
        assertTrue(tabLand.sheetMaxWidth > phoneLand.sheetMaxWidth)
        assertTrue(tabLand.sheetHorizontalPadding > phoneLand.sheetHorizontalPadding)
    }

    @Test
    fun tabletPortrait_usesSpaciousPortraitTokens() {
        val tabPort = UiFormFactorPolicy.resolve(
            widthDp = 753,
            heightDp = 1205,
            smallestScreenWidthDp = 753,
            isOrientationLandscape = false
        )
        val phonePort = UiFormFactorPolicy.resolve(
            widthDp = 411,
            heightDp = 914,
            smallestScreenWidthDp = 411,
            isOrientationLandscape = false
        )
        assertTrue(tabPort.isTablet)
        assertTrue(tabPort.isTabletPortrait)
        assertFalse(tabPort.isLandscape)
        assertFalse(tabPort.navBarHorizontalLayout)
        assertFalse(tabPort.useViewerRightRail)
        assertTrue(tabPort.navDockHeight >= phonePort.navDockHeight)
        assertTrue(tabPort.audioArtSize > phonePort.audioArtSize)
        assertTrue(tabPort.useTwoColumnSheet)
        assertFalse(phonePort.useTwoColumnSheet)
    }

    @Test
    fun formatLogLine_containsClearModeAndScreenMetrics() {
        val tabLand = UiFormFactorPolicy.resolve(1205, 753, 753, isOrientationLandscape = true)
        val tabLog = UiFormFactorPolicy.formatLogLine(tabLand)
        assertTrue(tabLog.startsWith("[FormFactor] "))
        assertTrue(tabLog.contains("mode=TABLET_LANDSCAPE"))
        assertTrue(tabLog.contains("sw=753dp"))
        assertTrue(tabLog.contains("screen=1205x753dp"))
        assertTrue(tabLog.contains("compactLandscape=false"))
        assertTrue(tabLog.contains("viewerRail=false"))
        assertTrue(tabLog.contains("navDock=62dp"))
        assertTrue(tabLog.contains("playerDock=72dp"))

        val phoneLand = UiFormFactorPolicy.resolve(914, 411, 411, isOrientationLandscape = true)
        val phoneLog = UiFormFactorPolicy.formatLogLine(phoneLand)
        assertTrue(phoneLog.contains("mode=COMPACT_LANDSCAPE_PHONE"))
        assertTrue(phoneLog.contains("sw=411dp"))
        assertTrue(phoneLog.contains("screen=914x411dp"))
        assertTrue(phoneLog.contains("compactLandscape=true"))
        assertTrue(phoneLog.contains("viewerRail=true"))
    }
}
