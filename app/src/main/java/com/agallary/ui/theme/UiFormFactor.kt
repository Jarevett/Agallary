package com.agallary.ui.theme

import android.content.res.Configuration
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.agallary.util.AppLog
import java.util.concurrent.atomic.AtomicReference

/**
 * 2.4.4 统一形态分类：
 * - [PHONE_PORTRAIT]：手机竖屏（sw < 600dp 或窄分屏竖窗）；
 * - [COMPACT_LANDSCAPE_PHONE]：紧凑手机横屏（sw < 600dp 或可用高度 < 540dp），
 *   保留 v2.4.3 C7 极致紧凑横屏体验（40dp 顶角胶囊 / 46dp 侧边栏与底栏 / 隐藏状态栏）；
 * - [TABLET_PORTRAIT]：平板/大折叠屏竖屏（sw >= 600dp 且宽 >= 540dp），宽敞大屏竖排；
 * - [TABLET_LANDSCAPE]：平板/大折叠屏横屏（sw >= 600dp 且可用高度 >= 540dp，如 SM-X610 1205×753dp），
 *   启用舒展大号平板控件（62dp 悬浮胶囊底栏 / 54dp 顶角胶囊 / 66dp 带标签看图 Dock / 72dp 播放条），
 *   彻底消除把平板误当小屏手机过度缩小的视觉失衡。
 */
enum class UiFormFactorMode {
    PHONE_PORTRAIT,
    COMPACT_LANDSCAPE_PHONE,
    TABLET_PORTRAIT,
    TABLET_LANDSCAPE
}

/**
 * 按屏幕形态集中派发的自适应 UI 尺寸与交互策略令牌（纯数据不可变，零重组抖动）。
 */
@Immutable
data class UiFormFactor(
    val mode: UiFormFactorMode,
    val widthDp: Int,
    val heightDp: Int,
    val smallestWidthDp: Int,
    // ---- 系统栏沉浸策略 ----
    val hideHomeStatusBar: Boolean,
    val hideAudioStatusBar: Boolean,
    val hideViewerBarsWhenChromeVisible: Boolean,
    val hideVideoBarsWhenChromeVisible: Boolean,
    // ---- 首页顶栏（AppShell）----
    val useCompactHomeTopBar: Boolean,
    val homeTopBarHeight: Dp,
    val homeTitleFontSize: TextUnit,
    val homeSubtitleFontSize: TextUnit,
    val homeTopActionTouchSize: Dp,
    val homeTopActionIconSize: Dp,
    val homeTopHorizontalPadding: Dp,
    // ---- 首页底部导航栏（GlassNavBar）----
    val navBarHorizontalLayout: Boolean,
    val navDockHeight: Dp,
    val navActivePillHeight: Dp,
    val navDockMaxWidth: Dp,
    val navSolidHeight: Dp,
    val navSolidItemHeight: Dp,
    val navSolidItemMaxWidth: Dp,
    val navIconSize: Dp,
    val navLabelFontSize: TextUnit,
    val navItemSpacing: Dp,
    val navOuterHorizontalPadding: Dp,
    val navOuterBottomPadding: Dp,
    val navInnerHorizontalPadding: Dp,
    // ---- 多选底部操作条（GlassActionBar）----
    val actionBarHorizontalLayout: Boolean,
    val actionBarHeight: Dp,
    val actionBarSolidItemHeight: Dp,
    val actionBarMaxWidthNormal: Dp,
    val actionBarMaxWidthCompact: Dp,
    val actionIconSizeNormal: Dp,
    val actionIconSizeCompact: Dp,
    val actionLabelFontSizeNormal: TextUnit,
    val actionLabelFontSizeCompact: TextUnit,
    val actionItemSpacingNormal: Dp,
    val actionItemSpacingCompact: Dp,
    // ---- 图片查看器（ViewerScreen）----
    val useViewerFloatingTopPills: Boolean,
    val useViewerRightRail: Boolean,
    val viewerTopPillHeight: Dp,
    val viewerTopButtonSize: Dp,
    val viewerTopIconSize: Dp,
    val viewerTopTitleFontSize: TextUnit,
    val viewerTopTitleMaxWidth: Dp,
    val viewerTopEdgePadding: Dp,
    val viewerTopOffset: Dp,
    val viewerRailWidth: Dp,
    val viewerDockHeight: Dp,
    val viewerDockMaxWidthNormal: Dp,
    val viewerDockMaxWidthCompact: Dp,
    val viewerDockIconSizeNormal: Dp,
    val viewerDockIconSizeCompact: Dp,
    val viewerDockLabelFontSizeNormal: TextUnit,
    val viewerDockLabelFontSizeCompact: TextUnit,
    val viewerDockBottomPadding: Dp,
    val viewerStatsTopOffset: Dp,
    // ---- 音视频播放器（PlayerScreen / AvViewerHost 预览页）----
    val usePlayerFloatingTopPills: Boolean,
    val usePlayerSingleRowDock: Boolean,
    val playerTopPillHeight: Dp,
    val playerTopButtonSize: Dp,
    val playerTopIconSize: Dp,
    val playerTopBackIconSize: Dp,
    val playerTopTitleFontSize: TextUnit,
    val playerTopTitleMaxWidth: Dp,
    val playerTopBadgeMaxWidth: Dp,
    val playerTopEdgePadding: Dp,
    val playerTopOffset: Dp,
    val playerLockButtonSize: Dp,
    val playerLockIconSize: Dp,
    val playerDockHeight: Dp,
    val playerDockMaxWidth: Dp,
    val playerDockBottomPadding: Dp,
    val playerPlayButtonSize: Dp,
    val playerPlayIconSize: Dp,
    val playerSkipButtonSize: Dp,
    val playerSkipIconSize: Dp,
    val playerSeekTrackHeight: Dp,
    val playerSeekThumbSize: Dp,
    val playerSeekRowHeight: Dp,
    val playerTimeFontSize: TextUnit,
    val playerChipFontSize: TextUnit,
    val playerChipHorizontalPadding: Dp,
    val playerChipVerticalPadding: Dp,
    val playerSubtitleBottomOffset: Dp,
    val playerStatsTopOffset: Dp,
    // ---- 纯音频舞台（PlayerScreen / AudioPreviewPage）----
    val useAudioTwoColumnStage: Boolean,
    val audioArtSize: Dp,
    val audioArtIconSize: Dp,
    val audioStageGap: Dp,
    val audioTitleFontSize: TextUnit,
    val audioSubtitleFontSize: TextUnit,
    val audioTitleMaxWidth: Dp,
    // ---- 详情面板（MetadataSheet / MediaInfoSheet）----
    val useTwoColumnSheet: Boolean,
    val sheetMaxWidth: Dp,
    val sheetHorizontalPadding: Dp,
    val sheetColumnGap: Dp,
    val sheetLabelWidth: Dp
) {
    val isLandscape: Boolean
        get() = mode == UiFormFactorMode.COMPACT_LANDSCAPE_PHONE || mode == UiFormFactorMode.TABLET_LANDSCAPE

    val isCompactLandscape: Boolean
        get() = mode == UiFormFactorMode.COMPACT_LANDSCAPE_PHONE

    val isTablet: Boolean
        get() = mode == UiFormFactorMode.TABLET_PORTRAIT || mode == UiFormFactorMode.TABLET_LANDSCAPE

    val isTabletLandscape: Boolean
        get() = mode == UiFormFactorMode.TABLET_LANDSCAPE

    val isTabletPortrait: Boolean
        get() = mode == UiFormFactorMode.TABLET_PORTRAIT

    val isPhonePortrait: Boolean
        get() = mode == UiFormFactorMode.PHONE_PORTRAIT

    fun actionIconSize(compact: Boolean): Dp = if (compact) actionIconSizeCompact else actionIconSizeNormal

    fun actionLabelFontSize(compact: Boolean): TextUnit =
        if (compact) actionLabelFontSizeCompact else actionLabelFontSizeNormal

    fun actionItemSpacing(compact: Boolean): Dp =
        if (compact) actionItemSpacingCompact else actionItemSpacingNormal

    fun actionBarMaxWidth(compact: Boolean): Dp =
        if (compact) actionBarMaxWidthCompact else actionBarMaxWidthNormal

    fun viewerDockIconSize(compact: Boolean): Dp =
        if (compact) viewerDockIconSizeCompact else viewerDockIconSizeNormal

    fun viewerDockLabelFontSize(compact: Boolean): TextUnit =
        if (compact) viewerDockLabelFontSizeCompact else viewerDockLabelFontSizeNormal

    fun viewerDockMaxWidth(compact: Boolean): Dp =
        if (compact) viewerDockMaxWidthCompact else viewerDockMaxWidthNormal
}

/**
 * 纯 Kotlin 形态分类器与令牌工厂（零 Android 依赖，100% JVM 单测覆盖）。
 */
object UiFormFactorPolicy {
    /** 平板/大折叠屏最小宽度阈值（Android Material3 Expanded/Medium 边界） */
    const val TABLET_MIN_SMALLEST_WIDTH_DP = 600

    /**
     * 平板横屏最低可用高度阈值：
     * - 覆盖 8"–14.6" 全系列平板与大折叠屏展开态（如 8.8" 640dp、10.9" SM-X610 753dp、
     *   扣完状态/导航栏的 600dp 小平板 ~552dp）；
     * - 同时自动拦截平板上下分屏（高 ~360dp）与大屏手机横屏（高 ~411–448dp），回落到紧凑横屏布局。
     */
    const val TABLET_LANDSCAPE_MIN_HEIGHT_DP = 540

    /** 平板竖屏最低可用宽度阈值：拦截平板左右窄分屏（宽 ~400dp），回落到手机竖屏布局。 */
    const val TABLET_PORTRAIT_MIN_WIDTH_DP = 540

    /** 信息面板双栏排布最小宽度 */
    const val SHEET_TWO_COLUMN_MIN_WIDTH_DP = 600

    /** 竖屏平板信息面板双栏排布最小宽度 */
    const val TABLET_PORTRAIT_SHEET_TWO_COLUMN_MIN_WIDTH_DP = 720

    fun classify(
        widthDp: Int,
        heightDp: Int,
        smallestScreenWidthDp: Int = 0,
        isOrientationLandscape: Boolean = false
    ): UiFormFactorMode {
        val landscape = when {
            widthDp > 0 && heightDp > 0 && widthDp != heightDp -> widthDp > heightDp
            else -> isOrientationLandscape
        }
        val effectiveSw = when {
            smallestScreenWidthDp > 0 -> smallestScreenWidthDp
            widthDp > 0 && heightDp > 0 -> minOf(widthDp, heightDp)
            else -> maxOf(widthDp, heightDp)
        }
        return if (landscape) {
            val enoughHeight = heightDp <= 0 || heightDp >= TABLET_LANDSCAPE_MIN_HEIGHT_DP
            if (effectiveSw >= TABLET_MIN_SMALLEST_WIDTH_DP && enoughHeight) {
                UiFormFactorMode.TABLET_LANDSCAPE
            } else {
                UiFormFactorMode.COMPACT_LANDSCAPE_PHONE
            }
        } else {
            val enoughWidth = widthDp <= 0 || widthDp >= TABLET_PORTRAIT_MIN_WIDTH_DP
            if (effectiveSw >= TABLET_MIN_SMALLEST_WIDTH_DP && enoughWidth) {
                UiFormFactorMode.TABLET_PORTRAIT
            } else {
                UiFormFactorMode.PHONE_PORTRAIT
            }
        }
    }

    fun resolve(
        widthDp: Int,
        heightDp: Int,
        smallestScreenWidthDp: Int = 0,
        isOrientationLandscape: Boolean = false
    ): UiFormFactor {
        val mode = classify(widthDp, heightDp, smallestScreenWidthDp, isOrientationLandscape)
        val effectiveSw = when {
            smallestScreenWidthDp > 0 -> smallestScreenWidthDp
            widthDp > 0 && heightDp > 0 -> minOf(widthDp, heightDp)
            else -> maxOf(widthDp, heightDp)
        }
        return when (mode) {
            UiFormFactorMode.PHONE_PORTRAIT -> UiFormFactor(
                mode = mode,
                widthDp = widthDp,
                heightDp = heightDp,
                smallestWidthDp = effectiveSw,
                hideHomeStatusBar = false,
                hideAudioStatusBar = false,
                hideViewerBarsWhenChromeVisible = false,
                hideVideoBarsWhenChromeVisible = false,
                useCompactHomeTopBar = false,
                homeTopBarHeight = 64.dp,
                homeTitleFontSize = 23.sp,
                homeSubtitleFontSize = 12.sp,
                homeTopActionTouchSize = 48.dp,
                homeTopActionIconSize = 24.dp,
                homeTopHorizontalPadding = 16.dp,
                navBarHorizontalLayout = false,
                navDockHeight = 66.dp,
                navActivePillHeight = 54.dp,
                navDockMaxWidth = 520.dp,
                navSolidHeight = 66.dp,
                navSolidItemHeight = 54.dp,
                navSolidItemMaxWidth = 180.dp,
                navIconSize = 23.dp,
                navLabelFontSize = 12.sp,
                navItemSpacing = 2.dp,
                navOuterHorizontalPadding = 18.dp,
                navOuterBottomPadding = 12.dp,
                navInnerHorizontalPadding = 6.dp,
                actionBarHorizontalLayout = false,
                actionBarHeight = 66.dp,
                actionBarSolidItemHeight = 58.dp,
                actionBarMaxWidthNormal = 560.dp,
                actionBarMaxWidthCompact = 560.dp,
                actionIconSizeNormal = 22.dp,
                actionIconSizeCompact = 20.dp,
                actionLabelFontSizeNormal = 11.sp,
                actionLabelFontSizeCompact = 10.sp,
                actionItemSpacingNormal = 3.dp,
                actionItemSpacingCompact = 3.dp,
                useViewerFloatingTopPills = false,
                useViewerRightRail = false,
                viewerTopPillHeight = 48.dp,
                viewerTopButtonSize = 48.dp,
                viewerTopIconSize = 24.dp,
                viewerTopTitleFontSize = 15.sp,
                viewerTopTitleMaxWidth = 320.dp,
                viewerTopEdgePadding = 12.dp,
                viewerTopOffset = 0.dp,
                viewerRailWidth = 46.dp,
                viewerDockHeight = 66.dp,
                viewerDockMaxWidthNormal = 520.dp,
                viewerDockMaxWidthCompact = 560.dp,
                viewerDockIconSizeNormal = 22.dp,
                viewerDockIconSizeCompact = 20.dp,
                viewerDockLabelFontSizeNormal = 11.sp,
                viewerDockLabelFontSizeCompact = 10.sp,
                viewerDockBottomPadding = 12.dp,
                viewerStatsTopOffset = 112.dp,
                usePlayerFloatingTopPills = false,
                usePlayerSingleRowDock = false,
                playerTopPillHeight = 48.dp,
                playerTopButtonSize = 48.dp,
                playerTopIconSize = 24.dp,
                playerTopBackIconSize = 24.dp,
                playerTopTitleFontSize = 15.sp,
                playerTopTitleMaxWidth = 320.dp,
                playerTopBadgeMaxWidth = 180.dp,
                playerTopEdgePadding = 12.dp,
                playerTopOffset = 0.dp,
                playerLockButtonSize = 48.dp,
                playerLockIconSize = 24.dp,
                playerDockHeight = 108.dp,
                playerDockMaxWidth = 520.dp,
                playerDockBottomPadding = 14.dp,
                playerPlayButtonSize = 48.dp,
                playerPlayIconSize = 28.dp,
                playerSkipButtonSize = 44.dp,
                playerSkipIconSize = 24.dp,
                playerSeekTrackHeight = 4.dp,
                playerSeekThumbSize = 14.dp,
                playerSeekRowHeight = 28.dp,
                playerTimeFontSize = 11.sp,
                playerChipFontSize = 12.sp,
                playerChipHorizontalPadding = 10.dp,
                playerChipVerticalPadding = 6.dp,
                playerSubtitleBottomOffset = 136.dp,
                playerStatsTopOffset = 96.dp,
                useAudioTwoColumnStage = false,
                audioArtSize = 156.dp,
                audioArtIconSize = 72.dp,
                audioStageGap = 18.dp,
                audioTitleFontSize = 16.sp,
                audioSubtitleFontSize = 12.sp,
                audioTitleMaxWidth = 360.dp,
                useTwoColumnSheet = false,
                sheetMaxWidth = 720.dp,
                sheetHorizontalPadding = 20.dp,
                sheetColumnGap = 16.dp,
                sheetLabelWidth = 84.dp
            )

            UiFormFactorMode.COMPACT_LANDSCAPE_PHONE -> UiFormFactor(
                mode = mode,
                widthDp = widthDp,
                heightDp = heightDp,
                smallestWidthDp = effectiveSw,
                hideHomeStatusBar = true,
                hideAudioStatusBar = true,
                hideViewerBarsWhenChromeVisible = true,
                hideVideoBarsWhenChromeVisible = true,
                useCompactHomeTopBar = true,
                homeTopBarHeight = 46.dp,
                homeTitleFontSize = 16.sp,
                homeSubtitleFontSize = 12.sp,
                homeTopActionTouchSize = 40.dp,
                homeTopActionIconSize = 22.dp,
                homeTopHorizontalPadding = 14.dp,
                navBarHorizontalLayout = true,
                navDockHeight = 46.dp,
                navActivePillHeight = 36.dp,
                navDockMaxWidth = 430.dp,
                navSolidHeight = 50.dp,
                navSolidItemHeight = 38.dp,
                navSolidItemMaxWidth = 180.dp,
                navIconSize = 19.dp,
                navLabelFontSize = 12.sp,
                navItemSpacing = 6.dp,
                navOuterHorizontalPadding = 16.dp,
                navOuterBottomPadding = 8.dp,
                navInnerHorizontalPadding = 5.dp,
                actionBarHorizontalLayout = true,
                actionBarHeight = 48.dp,
                actionBarSolidItemHeight = 48.dp,
                actionBarMaxWidthNormal = 560.dp,
                actionBarMaxWidthCompact = 660.dp,
                actionIconSizeNormal = 19.dp,
                actionIconSizeCompact = 17.dp,
                actionLabelFontSizeNormal = 11.sp,
                actionLabelFontSizeCompact = 10.sp,
                actionItemSpacingNormal = 5.dp,
                actionItemSpacingCompact = 4.dp,
                useViewerFloatingTopPills = true,
                useViewerRightRail = true,
                viewerTopPillHeight = 40.dp,
                viewerTopButtonSize = 38.dp,
                viewerTopIconSize = 20.dp,
                viewerTopTitleFontSize = 14.sp,
                viewerTopTitleMaxWidth = 260.dp,
                viewerTopEdgePadding = 14.dp,
                viewerTopOffset = 10.dp,
                viewerRailWidth = 46.dp,
                viewerDockHeight = 66.dp,
                viewerDockMaxWidthNormal = 520.dp,
                viewerDockMaxWidthCompact = 560.dp,
                viewerDockIconSizeNormal = 20.dp,
                viewerDockIconSizeCompact = 18.dp,
                viewerDockLabelFontSizeNormal = 11.sp,
                viewerDockLabelFontSizeCompact = 10.sp,
                viewerDockBottomPadding = 10.dp,
                viewerStatsTopOffset = 58.dp,
                usePlayerFloatingTopPills = true,
                usePlayerSingleRowDock = true,
                playerTopPillHeight = 40.dp,
                playerTopButtonSize = 38.dp,
                playerTopIconSize = 19.dp,
                playerTopBackIconSize = 20.dp,
                playerTopTitleFontSize = 14.sp,
                playerTopTitleMaxWidth = 220.dp,
                playerTopBadgeMaxWidth = 120.dp,
                playerTopEdgePadding = 14.dp,
                playerTopOffset = 10.dp,
                playerLockButtonSize = 44.dp,
                playerLockIconSize = 20.dp,
                playerDockHeight = 50.dp,
                playerDockMaxWidth = 760.dp,
                playerDockBottomPadding = 10.dp,
                playerPlayButtonSize = 36.dp,
                playerPlayIconSize = 22.dp,
                playerSkipButtonSize = 36.dp,
                playerSkipIconSize = 20.dp,
                playerSeekTrackHeight = 4.dp,
                playerSeekThumbSize = 14.dp,
                playerSeekRowHeight = 28.dp,
                playerTimeFontSize = 11.sp,
                playerChipFontSize = 12.sp,
                playerChipHorizontalPadding = 8.dp,
                playerChipVerticalPadding = 5.dp,
                playerSubtitleBottomOffset = 70.dp,
                playerStatsTopOffset = 58.dp,
                useAudioTwoColumnStage = true,
                audioArtSize = 116.dp,
                audioArtIconSize = 54.dp,
                audioStageGap = 24.dp,
                audioTitleFontSize = 16.sp,
                audioSubtitleFontSize = 12.sp,
                audioTitleMaxWidth = 360.dp,
                useTwoColumnSheet = widthDp >= SHEET_TWO_COLUMN_MIN_WIDTH_DP,
                sheetMaxWidth = 880.dp,
                sheetHorizontalPadding = 20.dp,
                sheetColumnGap = 16.dp,
                sheetLabelWidth = 84.dp
            )

            UiFormFactorMode.TABLET_PORTRAIT -> UiFormFactor(
                mode = mode,
                widthDp = widthDp,
                heightDp = heightDp,
                smallestWidthDp = effectiveSw,
                hideHomeStatusBar = false,
                hideAudioStatusBar = false,
                hideViewerBarsWhenChromeVisible = false,
                hideVideoBarsWhenChromeVisible = false,
                useCompactHomeTopBar = false,
                homeTopBarHeight = 66.dp,
                homeTitleFontSize = 25.sp,
                homeSubtitleFontSize = 13.sp,
                homeTopActionTouchSize = 48.dp,
                homeTopActionIconSize = 24.dp,
                homeTopHorizontalPadding = 20.dp,
                navBarHorizontalLayout = false,
                navDockHeight = 68.dp,
                navActivePillHeight = 56.dp,
                navDockMaxWidth = 560.dp,
                navSolidHeight = 68.dp,
                navSolidItemHeight = 56.dp,
                navSolidItemMaxWidth = 200.dp,
                navIconSize = 24.dp,
                navLabelFontSize = 13.sp,
                navItemSpacing = 3.dp,
                navOuterHorizontalPadding = 24.dp,
                navOuterBottomPadding = 16.dp,
                navInnerHorizontalPadding = 8.dp,
                actionBarHorizontalLayout = false,
                actionBarHeight = 68.dp,
                actionBarSolidItemHeight = 62.dp,
                actionBarMaxWidthNormal = 620.dp,
                actionBarMaxWidthCompact = 660.dp,
                actionIconSizeNormal = 24.dp,
                actionIconSizeCompact = 22.dp,
                actionLabelFontSizeNormal = 12.5.sp,
                actionLabelFontSizeCompact = 11.5.sp,
                actionItemSpacingNormal = 4.dp,
                actionItemSpacingCompact = 3.dp,
                useViewerFloatingTopPills = false,
                useViewerRightRail = false,
                viewerTopPillHeight = 54.dp,
                viewerTopButtonSize = 48.dp,
                viewerTopIconSize = 24.dp,
                viewerTopTitleFontSize = 17.sp,
                viewerTopTitleMaxWidth = 420.dp,
                viewerTopEdgePadding = 18.dp,
                viewerTopOffset = 0.dp,
                viewerRailWidth = 46.dp,
                viewerDockHeight = 68.dp,
                viewerDockMaxWidthNormal = 580.dp,
                viewerDockMaxWidthCompact = 640.dp,
                viewerDockIconSizeNormal = 24.dp,
                viewerDockIconSizeCompact = 22.dp,
                viewerDockLabelFontSizeNormal = 12.5.sp,
                viewerDockLabelFontSizeCompact = 11.5.sp,
                viewerDockBottomPadding = 16.dp,
                viewerStatsTopOffset = 116.dp,
                usePlayerFloatingTopPills = false,
                usePlayerSingleRowDock = false,
                playerTopPillHeight = 54.dp,
                playerTopButtonSize = 48.dp,
                playerTopIconSize = 24.dp,
                playerTopBackIconSize = 24.dp,
                playerTopTitleFontSize = 17.sp,
                playerTopTitleMaxWidth = 420.dp,
                playerTopBadgeMaxWidth = 240.dp,
                playerTopEdgePadding = 18.dp,
                playerTopOffset = 0.dp,
                playerLockButtonSize = 52.dp,
                playerLockIconSize = 24.dp,
                playerDockHeight = 116.dp,
                playerDockMaxWidth = 620.dp,
                playerDockBottomPadding = 18.dp,
                playerPlayButtonSize = 54.dp,
                playerPlayIconSize = 30.dp,
                playerSkipButtonSize = 48.dp,
                playerSkipIconSize = 26.dp,
                playerSeekTrackHeight = 5.dp,
                playerSeekThumbSize = 16.dp,
                playerSeekRowHeight = 34.dp,
                playerTimeFontSize = 12.5.sp,
                playerChipFontSize = 13.sp,
                playerChipHorizontalPadding = 12.dp,
                playerChipVerticalPadding = 8.dp,
                playerSubtitleBottomOffset = 148.dp,
                playerStatsTopOffset = 104.dp,
                useAudioTwoColumnStage = false,
                audioArtSize = 200.dp,
                audioArtIconSize = 92.dp,
                audioStageGap = 22.dp,
                audioTitleFontSize = 22.sp,
                audioSubtitleFontSize = 14.sp,
                audioTitleMaxWidth = 480.dp,
                useTwoColumnSheet = widthDp >= TABLET_PORTRAIT_SHEET_TWO_COLUMN_MIN_WIDTH_DP,
                sheetMaxWidth = 840.dp,
                sheetHorizontalPadding = 28.dp,
                sheetColumnGap = 20.dp,
                sheetLabelWidth = 96.dp
            )

            UiFormFactorMode.TABLET_LANDSCAPE -> UiFormFactor(
                mode = mode,
                widthDp = widthDp,
                heightDp = heightDp,
                smallestWidthDp = effectiveSw,
                hideHomeStatusBar = false,
                hideAudioStatusBar = false,
                hideViewerBarsWhenChromeVisible = false,
                hideVideoBarsWhenChromeVisible = false,
                useCompactHomeTopBar = false,
                homeTopBarHeight = 66.dp,
                homeTitleFontSize = 25.sp,
                homeSubtitleFontSize = 13.sp,
                homeTopActionTouchSize = 48.dp,
                homeTopActionIconSize = 26.dp,
                homeTopHorizontalPadding = 24.dp,
                navBarHorizontalLayout = true,
                navDockHeight = 62.dp,
                navActivePillHeight = 50.dp,
                navDockMaxWidth = 600.dp,
                navSolidHeight = 64.dp,
                navSolidItemHeight = 48.dp,
                navSolidItemMaxWidth = 220.dp,
                navIconSize = 24.dp,
                navLabelFontSize = 14.5.sp,
                navItemSpacing = 10.dp,
                navOuterHorizontalPadding = 28.dp,
                navOuterBottomPadding = 16.dp,
                navInnerHorizontalPadding = 8.dp,
                actionBarHorizontalLayout = true,
                actionBarHeight = 62.dp,
                actionBarSolidItemHeight = 58.dp,
                actionBarMaxWidthNormal = 680.dp,
                actionBarMaxWidthCompact = 800.dp,
                actionIconSizeNormal = 23.dp,
                actionIconSizeCompact = 21.dp,
                actionLabelFontSizeNormal = 14.sp,
                actionLabelFontSizeCompact = 13.sp,
                actionItemSpacingNormal = 8.dp,
                actionItemSpacingCompact = 6.dp,
                useViewerFloatingTopPills = true,
                useViewerRightRail = false,
                viewerTopPillHeight = 54.dp,
                viewerTopButtonSize = 48.dp,
                viewerTopIconSize = 24.dp,
                viewerTopTitleFontSize = 17.sp,
                viewerTopTitleMaxWidth = 460.dp,
                viewerTopEdgePadding = 22.dp,
                viewerTopOffset = 14.dp,
                viewerRailWidth = 46.dp,
                viewerDockHeight = 66.dp,
                viewerDockMaxWidthNormal = 640.dp,
                viewerDockMaxWidthCompact = 740.dp,
                viewerDockIconSizeNormal = 24.dp,
                viewerDockIconSizeCompact = 22.dp,
                viewerDockLabelFontSizeNormal = 13.sp,
                viewerDockLabelFontSizeCompact = 12.sp,
                viewerDockBottomPadding = 16.dp,
                viewerStatsTopOffset = 78.dp,
                usePlayerFloatingTopPills = true,
                usePlayerSingleRowDock = true,
                playerTopPillHeight = 54.dp,
                playerTopButtonSize = 48.dp,
                playerTopIconSize = 23.dp,
                playerTopBackIconSize = 24.dp,
                playerTopTitleFontSize = 17.sp,
                playerTopTitleMaxWidth = 420.dp,
                playerTopBadgeMaxWidth = 240.dp,
                playerTopEdgePadding = 22.dp,
                playerTopOffset = 14.dp,
                playerLockButtonSize = 52.dp,
                playerLockIconSize = 26.dp,
                playerDockHeight = 72.dp,
                playerDockMaxWidth = 980.dp,
                playerDockBottomPadding = 18.dp,
                playerPlayButtonSize = 50.dp,
                playerPlayIconSize = 28.dp,
                playerSkipButtonSize = 46.dp,
                playerSkipIconSize = 25.dp,
                playerSeekTrackHeight = 6.dp,
                playerSeekThumbSize = 16.dp,
                playerSeekRowHeight = 36.dp,
                playerTimeFontSize = 13.sp,
                playerChipFontSize = 13.5.sp,
                playerChipHorizontalPadding = 14.dp,
                playerChipVerticalPadding = 8.dp,
                playerSubtitleBottomOffset = 98.dp,
                playerStatsTopOffset = 78.dp,
                useAudioTwoColumnStage = true,
                audioArtSize = 212.dp,
                audioArtIconSize = 96.dp,
                audioStageGap = 40.dp,
                audioTitleFontSize = 24.sp,
                audioSubtitleFontSize = 15.sp,
                audioTitleMaxWidth = 520.dp,
                useTwoColumnSheet = true,
                sheetMaxWidth = 1040.dp,
                sheetHorizontalPadding = 32.dp,
                sheetColumnGap = 24.dp,
                sheetLabelWidth = 108.dp
            )
        }
    }

    fun formatLogLine(formFactor: UiFormFactor): String =
        "[FormFactor] mode=${formFactor.mode.name} sw=${formFactor.smallestWidthDp}dp " +
            "screen=${formFactor.widthDp}x${formFactor.heightDp}dp " +
            "compactLandscape=${formFactor.isCompactLandscape} tablet=${formFactor.isTablet} " +
            "navDock=${formFactor.navDockHeight.value.toInt()}dp " +
            "viewerPill=${formFactor.viewerTopPillHeight.value.toInt()}dp " +
            "viewerRail=${formFactor.useViewerRightRail} " +
            "playerDock=${formFactor.playerDockHeight.value.toInt()}dp"
}

private val lastLoggedFormFactorSignature = AtomicReference<String?>(null)

/**
 * 读取当前窗口形态与尺寸令牌；每次形态或屏幕尺寸变化时通过 `[FormFactor]` 去重打点一次。
 */
@Composable
fun rememberUiFormFactor(): UiFormFactor {
    val cfg = LocalConfiguration.current
    val widthDp = cfg.screenWidthDp
    val heightDp = cfg.screenHeightDp
    val smallestWidthDp = cfg.smallestScreenWidthDp
    val orientationLandscape = cfg.orientation == Configuration.ORIENTATION_LANDSCAPE
    val formFactor = remember(widthDp, heightDp, smallestWidthDp, orientationLandscape) {
        UiFormFactorPolicy.resolve(
            widthDp = widthDp,
            heightDp = heightDp,
            smallestScreenWidthDp = smallestWidthDp,
            isOrientationLandscape = orientationLandscape
        )
    }
    LaunchedEffect(formFactor.mode, widthDp, heightDp, smallestWidthDp) {
        val signature = "${formFactor.mode.name}:$smallestWidthDp:${widthDp}x$heightDp"
        if (lastLoggedFormFactorSignature.getAndSet(signature) != signature) {
            AppLog.i(UiFormFactorPolicy.formatLogLine(formFactor))
        }
    }
    return formFactor
}
