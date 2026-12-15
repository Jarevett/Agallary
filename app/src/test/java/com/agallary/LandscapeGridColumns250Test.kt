package com.agallary

import android.content.res.Configuration
import com.agallary.data.AppPrefs
import com.agallary.data.GridColumnPolicy
import com.agallary.data.ScopedGridColumnsCodec
import com.agallary.ui.components.PinchColumnMath
import com.agallary.ui.screens.LibraryPinchPolicy
import com.agallary.util.GridThumbTierPolicy
import com.agallary.util.ThumbPrebuilder
import com.agallary.util.ThumbPyrStore
import com.agallary.util.ThumbnailFetcher
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 横屏 2× 网格列数、双指缩放、按月分组阈值与金字塔缩略图档位自适应专项单测（纯 JVM）：
 * 1. 竖屏范围不变（明细 3..12，媒体库 2..4）与横屏 2× 列数夹紧（明细 6..24，媒体库 4..8）；
 * 2. 横竖屏方向判定、2× 自动映射与横屏独立持久化互不覆盖；
 * 3. 横屏双指连续缩放步进（6..24 与 4..8）及边缘橡皮筋阻尼；
 * 4. 紧凑模式与按月分组阈值（竖屏 >=9，横屏 >=18；媒体库竖屏 >=3，横屏 >=6）；
 * 5. 横屏真实像素格宽到 96/256/512 金字塔档位精准映射（24 列 2400px -> 96px，媒体库 4 列 2400px -> 512px）。
 */
class LandscapeGridColumns250Test {

    // -------------------------------------------------------------------------
    // 1. Column Clamping & Orientation Detection
    // -------------------------------------------------------------------------

    @Test
    fun columnClamping_preservesPortraitAndDoublesLandscapeBounds() {
        // Portrait detail: 3..12 unchanged
        assertEquals(3, GridColumnPolicy.clampDetailColumns(1, isLandscape = false))
        assertEquals(3, GridColumnPolicy.clampDetailColumns(3, isLandscape = false))
        assertEquals(9, GridColumnPolicy.clampDetailColumns(9, isLandscape = false))
        assertEquals(12, GridColumnPolicy.clampDetailColumns(12, isLandscape = false))
        assertEquals(12, GridColumnPolicy.clampDetailColumns(24, isLandscape = false))

        // Landscape detail: 6..24
        assertEquals(6, GridColumnPolicy.clampDetailColumns(3, isLandscape = true))
        assertEquals(6, GridColumnPolicy.clampDetailColumns(6, isLandscape = true))
        assertEquals(15, GridColumnPolicy.clampDetailColumns(15, isLandscape = true))
        assertEquals(24, GridColumnPolicy.clampDetailColumns(24, isLandscape = true))
        assertEquals(24, GridColumnPolicy.clampDetailColumns(30, isLandscape = true))

        // Portrait library: 2..4 unchanged
        assertEquals(2, GridColumnPolicy.clampLibraryColumns(1, isLandscape = false))
        assertEquals(3, GridColumnPolicy.clampLibraryColumns(3, isLandscape = false))
        assertEquals(4, GridColumnPolicy.clampLibraryColumns(8, isLandscape = false))

        // Landscape library: 4..8
        assertEquals(4, GridColumnPolicy.clampLibraryColumns(2, isLandscape = true))
        assertEquals(5, GridColumnPolicy.clampLibraryColumns(5, isLandscape = true))
        assertEquals(8, GridColumnPolicy.clampLibraryColumns(8, isLandscape = true))
        assertEquals(8, GridColumnPolicy.clampLibraryColumns(12, isLandscape = true))

        // LibraryPinchPolicy landscape overloads
        assertEquals(4, LibraryPinchPolicy.minColumns(isLandscape = true))
        assertEquals(8, LibraryPinchPolicy.maxColumns(isLandscape = true))
        assertEquals(2, LibraryPinchPolicy.minColumns(isLandscape = false))
        assertEquals(4, LibraryPinchPolicy.maxColumns(isLandscape = false))
        assertEquals(8, LibraryPinchPolicy.folderRowSpan(folderListView = true, gridColumns = 8, isLandscape = true))
        assertEquals(6, LibraryPinchPolicy.folderRowSpan(folderListView = true, gridColumns = 6, isLandscape = true))
        assertEquals(1, LibraryPinchPolicy.folderRowSpan(folderListView = false, gridColumns = 8, isLandscape = true))
    }

    @Test
    fun orientationDetection_handlesStandardAndUndefinedDimensions() {
        assertTrue(GridColumnPolicy.isLandscape(Configuration.ORIENTATION_LANDSCAPE, 800, 400))
        assertFalse(GridColumnPolicy.isLandscape(Configuration.ORIENTATION_PORTRAIT, 400, 800))
        // Undefined orientation falls back to width > height
        assertTrue(GridColumnPolicy.isLandscape(Configuration.ORIENTATION_UNDEFINED, 900, 420))
        assertFalse(GridColumnPolicy.isLandscape(Configuration.ORIENTATION_UNDEFINED, 420, 900))
    }

    // -------------------------------------------------------------------------
    // 2. Portrait <-> Landscape Mapping & Independent Persistence
    // -------------------------------------------------------------------------

    @Test
    fun portraitLandscapeMapping_doublesWhenUnsetAndRespectsIndependentOverride() {
        // Default portrait 3 -> landscape 6; portrait 5 -> landscape 10; portrait 12 -> landscape 24
        assertEquals(3, GridColumnPolicy.resolveDetailColumns(3, landscapeOverride = null, isLandscape = false))
        assertEquals(6, GridColumnPolicy.resolveDetailColumns(3, landscapeOverride = null, isLandscape = true))
        assertEquals(10, GridColumnPolicy.resolveDetailColumns(5, landscapeOverride = null, isLandscape = true))
        assertEquals(24, GridColumnPolicy.resolveDetailColumns(12, landscapeOverride = null, isLandscape = true))

        // Independent persisted landscape override (e.g. odd 15 cols) leaves portrait untouched
        assertEquals(4, GridColumnPolicy.resolveDetailColumns(4, landscapeOverride = 15, isLandscape = false))
        assertEquals(15, GridColumnPolicy.resolveDetailColumns(4, landscapeOverride = 15, isLandscape = true))
        // Out-of-range landscape override is clamped cleanly to 6..24
        assertEquals(6, GridColumnPolicy.resolveDetailColumns(4, landscapeOverride = 2, isLandscape = true))
        assertEquals(24, GridColumnPolicy.resolveDetailColumns(4, landscapeOverride = 99, isLandscape = true))

        // Library overview: portrait 2..4 -> landscape 4..8
        assertEquals(2, GridColumnPolicy.resolveLibraryColumns(2, landscapeOverride = null, isLandscape = false))
        assertEquals(4, GridColumnPolicy.resolveLibraryColumns(2, landscapeOverride = null, isLandscape = true))
        assertEquals(6, GridColumnPolicy.resolveLibraryColumns(3, landscapeOverride = null, isLandscape = true))
        assertEquals(8, GridColumnPolicy.resolveLibraryColumns(4, landscapeOverride = null, isLandscape = true))
        assertEquals(3, GridColumnPolicy.resolveLibraryColumns(3, landscapeOverride = 7, isLandscape = false))
        assertEquals(7, GridColumnPolicy.resolveLibraryColumns(3, landscapeOverride = 7, isLandscape = true))
    }

    @Test
    fun appPrefsAndScopedCodec_resolveAllScreensCleanlyAcrossOrientations() {
        val prefs = AppPrefs(
            gridColumns = 4,
            libraryGridColumns = 3,
            folderGridColumns = mapOf(10L to 5),
            albumGridColumns = mapOf(20L to 6),
            bookmarksGridColumns = 4,
            smartAlbumGridColumns = mapOf("food" to 5),
            searchGridColumns = 3,
            landscapeGridColumns = 19,
            landscapeLibraryGridColumns = 7,
            landscapeFolderGridColumns = mapOf(10L to 21),
            landscapeAlbumGridColumns = emptyMap(),
            landscapeBookmarksGridColumns = 16,
            landscapeSmartAlbumGridColumns = mapOf("food" to 24),
            landscapeSearchGridColumns = null
        )

        // Portrait stays unchanged
        assertEquals(4, prefs.effectiveGridColumns(false))
        assertEquals(3, prefs.effectiveLibraryGridColumns(false))
        assertEquals(5, prefs.columnsForFolder(10L, false))
        assertEquals(6, prefs.columnsForAlbum(20L, false))
        assertEquals(4, prefs.columnsForBookmarks(false))
        assertEquals(5, prefs.columnsForSmartAlbum("food", false))
        assertEquals(3, prefs.columnsForSearch(false))

        // Landscape uses independent override if present, or 2*portrait if unset
        assertEquals(19, prefs.effectiveGridColumns(true))
        assertEquals(7, prefs.effectiveLibraryGridColumns(true))
        assertEquals(21, prefs.columnsForFolder(10L, true))
        assertEquals(12, prefs.columnsForAlbum(20L, true)) // 2 * 6
        assertEquals(16, prefs.columnsForBookmarks(true))
        assertEquals(24, prefs.columnsForSmartAlbum("food", true))
        assertEquals(6, prefs.columnsForSearch(true)) // 2 * 3

        // ScopedGridColumnsCodec with 6..24 landscape bounds
        val encoded = ScopedGridColumnsCodec.encodeLongMap(mapOf(1L to 3, 2L to 17, 3L to 30), min = 6, max = 24)
        val decoded = ScopedGridColumnsCodec.decodeLongMap(encoded, min = 6, max = 24)
        assertEquals(6, decoded[1L])
        assertEquals(17, decoded[2L])
        assertEquals(24, decoded[3L])
    }

    // -------------------------------------------------------------------------
    // 3. Pinch-to-Zoom Steps (6..24 & 4..8)
    // -------------------------------------------------------------------------

    @Test
    fun pinchColumnMath_landscapeDetailStepsAcross6To24() {
        var cols = 6
        // Pinch out step-by-step from 6 to 24
        for (expected in 7..24) {
            val next = PinchColumnMath.resolveCommitTarget(
                ratio = PinchColumnMath.ZOOM_OUT_RATIO,
                absSpanDeltaPx = 50f,
                minSpanDeltaPx = 40f,
                currentColumns = cols,
                minColumns = 6,
                maxColumns = 24
            )
            assertEquals(expected, next)
            cols = next!!
        }
        // Clamped at 24
        assertNull(
            PinchColumnMath.resolveCommitTarget(
                ratio = 0.65f,
                absSpanDeltaPx = 80f,
                minSpanDeltaPx = 40f,
                currentColumns = 24,
                minColumns = 6,
                maxColumns = 24
            )
        )

        // Pinch in step-by-step from 24 down to 6
        for (expected in 23 downTo 6) {
            val next = PinchColumnMath.resolveCommitTarget(
                ratio = PinchColumnMath.ZOOM_IN_RATIO,
                absSpanDeltaPx = 50f,
                minSpanDeltaPx = 40f,
                currentColumns = cols,
                minColumns = 6,
                maxColumns = 24
            )
            assertEquals(expected, next)
            cols = next!!
        }
        // Clamped at 6
        assertNull(
            PinchColumnMath.resolveCommitTarget(
                ratio = 1.50f,
                absSpanDeltaPx = 80f,
                minSpanDeltaPx = 40f,
                currentColumns = 6,
                minColumns = 6,
                maxColumns = 24
            )
        )

        // Edge rubber band damping at 6 and 24
        val minEdgeScale = PinchColumnMath.computeRubberBandScale(
            ratio = 1.60f, currentColumns = 6, minColumns = 6, maxColumns = 24, deadzoneCleared = true
        )
        assertTrue(minEdgeScale in 1.0001f..1.0421f)
        val maxEdgeScale = PinchColumnMath.computeRubberBandScale(
            ratio = 0.50f, currentColumns = 24, minColumns = 6, maxColumns = 24, deadzoneCleared = true
        )
        assertTrue(maxEdgeScale in 0.9579f..0.9999f)
    }

    @Test
    fun pinchColumnMath_landscapeLibraryStepsAcross4To8() {
        var cols = 4
        for (expected in 5..8) {
            val next = PinchColumnMath.resolveCommitTarget(
                ratio = 0.72f,
                absSpanDeltaPx = 45f,
                minSpanDeltaPx = 40f,
                currentColumns = cols,
                minColumns = 4,
                maxColumns = 8
            )
            assertEquals(expected, next)
            cols = next!!
        }
        assertNull(
            PinchColumnMath.resolveCommitTarget(
                ratio = 0.70f,
                absSpanDeltaPx = 60f,
                minSpanDeltaPx = 40f,
                currentColumns = 8,
                minColumns = 4,
                maxColumns = 8
            )
        )
        for (expected in 7 downTo 4) {
            val next = PinchColumnMath.resolveCommitTarget(
                ratio = 1.35f,
                absSpanDeltaPx = 45f,
                minSpanDeltaPx = 40f,
                currentColumns = cols,
                minColumns = 4,
                maxColumns = 8
            )
            assertEquals(expected, next)
            cols = next!!
        }
        assertNull(
            PinchColumnMath.resolveCommitTarget(
                ratio = 1.40f,
                absSpanDeltaPx = 60f,
                minSpanDeltaPx = 40f,
                currentColumns = 4,
                minColumns = 4,
                maxColumns = 8
            )
        )
    }

    // -------------------------------------------------------------------------
    // 4. Compact & Monthly Grouping Thresholds
    // -------------------------------------------------------------------------

    @Test
    fun compactAndMonthlyGroupingThresholds_scale2xInLandscape() {
        // Portrait detail: 3..8 false, 9..12 true
        for (c in 3..8) {
            assertFalse("Portrait $c cols must NOT group by month", GridColumnPolicy.shouldGroupByMonth(c, isLandscape = false))
            assertFalse("Portrait $c cols must NOT be compact", GridColumnPolicy.isCompactDetailColumns(c, isLandscape = false))
        }
        for (c in 9..12) {
            assertTrue("Portrait $c cols MUST group by month", GridColumnPolicy.shouldGroupByMonth(c, isLandscape = false))
            assertTrue("Portrait $c cols MUST be compact", GridColumnPolicy.isCompactDetailColumns(c, isLandscape = false))
        }

        // Landscape detail: 6..17 false (crucial: 9..17 must stay day-grouped & non-compact!), 18..24 true
        for (c in 6..17) {
            assertFalse("Landscape $c cols must NOT group by month", GridColumnPolicy.shouldGroupByMonth(c, isLandscape = true))
            assertFalse("Landscape $c cols must NOT be compact", GridColumnPolicy.isCompactDetailColumns(c, isLandscape = true))
        }
        for (c in 18..24) {
            assertTrue("Landscape $c cols MUST group by month", GridColumnPolicy.shouldGroupByMonth(c, isLandscape = true))
            assertTrue("Landscape $c cols MUST be compact", GridColumnPolicy.isCompactDetailColumns(c, isLandscape = true))
        }

        // Library compact card threshold: portrait >= 3, landscape >= 6
        assertFalse(GridColumnPolicy.isCompactLibraryColumns(2, isLandscape = false))
        assertTrue(GridColumnPolicy.isCompactLibraryColumns(3, isLandscape = false))
        assertTrue(GridColumnPolicy.isCompactLibraryColumns(4, isLandscape = false))
        assertFalse(GridColumnPolicy.isCompactLibraryColumns(4, isLandscape = true))
        assertFalse(GridColumnPolicy.isCompactLibraryColumns(5, isLandscape = true))
        assertTrue(GridColumnPolicy.isCompactLibraryColumns(6, isLandscape = true))
        assertTrue(GridColumnPolicy.isCompactLibraryColumns(8, isLandscape = true))
    }

    // -------------------------------------------------------------------------
    // 5. Thumbnail Tier Adaptation (96 / 256 / 512 Pyramid Tiers)
    // -------------------------------------------------------------------------

    @Test
    fun detailThumbTierAdaptation_maps2400pxLandscape24ColsTo96And6ColsTo512() {
        val pyr = ThumbPrebuilder.PYRAMID_TIERS // [512, 256, 96]

        // 2400px landscape @ 24 cols (~96-100px/cell) -> MUST hit 96px pyramid tier!
        val px24ZeroPad = GridThumbTierPolicy.detailThumbPxForContainer(
            containerWidthPx = 2400, horizontalPaddingPx = 0, cellGapPx = 0, columns = 24, isLandscape = true
        )
        assertEquals(96, px24ZeroPad)
        assertEquals(96, ThumbnailFetcher.bucket(px24ZeroPad, px24ZeroPad))
        assertEquals(
            ThumbPyrStore.TierSelection(slotIndex = 2, tier = 96, inSampleSize = 1),
            ThumbPyrStore.selectTierSlot(pyr, pyr.size, ThumbnailFetcher.bucket(px24ZeroPad, px24ZeroPad), false)
        )

        val px24Real = GridThumbTierPolicy.detailThumbPxForContainer(
            containerWidthPx = 2400, horizontalPaddingPx = 12, cellGapPx = 3, columns = 24, isLandscape = true
        )
        assertEquals(96, px24Real)
        assertEquals(96, GridThumbTierPolicy.pyramidTierForPx(px24Real))

        // 2400px landscape @ 20 cols (~116px/cell) -> 96px pyramid tier
        val px20 = GridThumbTierPolicy.detailThumbPxForContainer(
            containerWidthPx = 2400, horizontalPaddingPx = 12, cellGapPx = 3, columns = 20, isLandscape = true
        )
        assertEquals(96, px20)
        assertEquals(96, GridThumbTierPolicy.pyramidTierForPx(px20))

        // 2400px landscape @ 18 cols (~130px/cell) -> 128px request -> 256px tier with inSampleSize = 2
        val px18 = GridThumbTierPolicy.detailThumbPxForContainer(
            containerWidthPx = 2400, horizontalPaddingPx = 12, cellGapPx = 3, columns = 18, isLandscape = true
        )
        assertEquals(128, px18)
        assertEquals(
            ThumbPyrStore.TierSelection(slotIndex = 1, tier = 256, inSampleSize = 2),
            ThumbPyrStore.selectTierSlot(pyr, pyr.size, ThumbnailFetcher.bucket(px18, px18), false)
        )

        // 2400px landscape @ 12 cols (~193px/cell) -> MUST use 256px tier (NOT 96px, NOT 512px!)
        val px12 = GridThumbTierPolicy.detailThumbPxForContainer(
            containerWidthPx = 2400, horizontalPaddingPx = 12, cellGapPx = 6, columns = 12, isLandscape = true
        )
        assertTrue("12-col landscape cell should request ~193px, got $px12", px12 in 180..210)
        assertEquals(256, ThumbnailFetcher.bucket(px12, px12))
        assertEquals(256, GridThumbTierPolicy.pyramidTierForPx(px12))

        // 2400px landscape @ 6 cols (~393px/cell) -> 512px tier for crispness
        val px6 = GridThumbTierPolicy.detailThumbPxForContainer(
            containerWidthPx = 2400, horizontalPaddingPx = 12, cellGapPx = 6, columns = 6, isLandscape = true
        )
        assertTrue("6-col landscape cell should request ~393px, got $px6", px6 in 380..410)
        assertEquals(512, ThumbnailFetcher.bucket(px6, px6))
        assertEquals(512, GridThumbTierPolicy.pyramidTierForPx(px6))

        // Portrait 1080px: 3 cols -> 512 tier, 6 cols -> 256 tier, 9 cols -> 128px (256/2), 10..12 cols -> 96 tier
        assertEquals(512, GridThumbTierPolicy.pyramidTierForPx(
            GridThumbTierPolicy.detailThumbPxForContainer(1080, 12, 6, columns = 3, isLandscape = false)
        ))
        assertEquals(256, GridThumbTierPolicy.pyramidTierForPx(
            GridThumbTierPolicy.detailThumbPxForContainer(1080, 12, 6, columns = 6, isLandscape = false)
        ))
        assertEquals(128, GridThumbTierPolicy.detailThumbPxForContainer(1080, 12, 3, columns = 9, isLandscape = false))
        assertEquals(96, GridThumbTierPolicy.detailThumbPxForContainer(1080, 12, 3, columns = 10, isLandscape = false))
        assertEquals(96, GridThumbTierPolicy.detailThumbPxForContainer(1080, 12, 3, columns = 12, isLandscape = false))
    }

    @Test
    fun libraryThumbTierAdaptation_keeps4ColLandscape512pxSharpAnd8Col256px() {
        // 2400px landscape @ 4 cols in Library (~544-580px/cell) -> 512px sharp tier!
        val cov4 = GridThumbTierPolicy.libraryCoverPx(
            containerWidthPx = 2400, horizontalPaddingPx = 96, gridSpacingPx = 42, columns = 4, isLowPerf = false
        )
        assertEquals(512, cov4)
        assertEquals(512, GridThumbTierPolicy.pyramidTierForPx(cov4))

        // 2400px landscape @ 8 cols in Library (~261px/cell) -> 256px tier (avoids 4x 512px bloat!)
        val cov8 = GridThumbTierPolicy.libraryCoverPx(
            containerWidthPx = 2400, horizontalPaddingPx = 96, gridSpacingPx = 30, columns = 8, isLowPerf = false
        )
        assertEquals(256, cov8)
        assertEquals(256, GridThumbTierPolicy.pyramidTierForPx(cov8))

        // Side-rail narrower container (2100px) @ 6 cols -> ~316px -> 384 bucket -> 512px tier
        val cov6Rail = GridThumbTierPolicy.libraryCoverPx(
            containerWidthPx = 2100, horizontalPaddingPx = 96, gridSpacingPx = 30, columns = 6, isLowPerf = false
        )
        assertTrue("Expected ~310..330px for 6 cols on 2100px container, got $cov6Rail", cov6Rail in 300..335)
        assertEquals(384, ThumbnailFetcher.bucket(cov6Rail, cov6Rail))

        // Low-perf device caps at 384px
        val cov4LowPerf = GridThumbTierPolicy.libraryCoverPx(
            containerWidthPx = 2400, horizontalPaddingPx = 96, gridSpacingPx = 42, columns = 4, isLowPerf = true
        )
        assertEquals(384, cov4LowPerf)
    }
}
