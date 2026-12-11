package com.agallary

import com.agallary.data.AlbumNestingGraph
import com.agallary.ui.components.FastScrollerMath
import com.agallary.ui.components.PinchColumnMath
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Agallary 2.3.0 媒体库体验、嵌套组合、多选与滚动条/缩放单元测试（纯 JVM，无设备依赖）：
 * 1. 「我的组合」嵌套防循环检测（自嵌套、双节点互嵌、多级祖先成环、合法菱形 DAG）；
 * 2. 合法父组合筛选（自动过滤已选组合及其全部后代）；
 * 3. 递归可达组合与文件夹收集（含异常环图防死循环）与按 key 去重汇总；
 * 4. 解散组合计划（绝不删除原媒体文件）；
 * 5. 媒体库多选分享上限（<=500 显示，>500 隐藏分享按钮）；
 * 6. 媒体库方格视图（2–4 列）与媒体库内部网格（3–12 列）双指缩放阈值与边界阻尼；
 * 7. FastScroller 滚动条显隐（只要内容超出屏幕即可显示）与小列表进度/拖动定位。
 */
class LibraryAndNesting230Test {

    // -------------------------------------------------------------------------
    // 1. 嵌套防循环检测 (AlbumNestingGraph.wouldCreateCycle)
    // -------------------------------------------------------------------------

    @Test
    fun nestingCycleDetection_blocksSelfDirectAndMultiLevelCycles() {
        // 1 -> 2 -> 3 -> 4
        val edges = mapOf(
            1L to setOf(2L),
            2L to setOf(3L),
            3L to setOf(4L)
        )
        // 自嵌套必拦
        assertTrue(AlbumNestingGraph.wouldCreateCycle(1L, 1L, edges))
        assertTrue(AlbumNestingGraph.wouldCreateCycle(99L, 99L, emptyMap()))

        // 直连反向成环：2 -> 1（已有 1 -> 2）
        assertTrue(AlbumNestingGraph.wouldCreateCycle(2L, 1L, edges))
        // 多级祖先成环：4 -> 1、4 -> 2、3 -> 1
        assertTrue(AlbumNestingGraph.wouldCreateCycle(4L, 1L, edges))
        assertTrue(AlbumNestingGraph.wouldCreateCycle(4L, 2L, edges))
        assertTrue(AlbumNestingGraph.wouldCreateCycle(3L, 1L, edges))

        // 合法向下/跨分支/菱形 DAG 嵌套应放行
        assertFalse(AlbumNestingGraph.wouldCreateCycle(1L, 4L, edges))
        assertFalse(AlbumNestingGraph.wouldCreateCycle(1L, 5L, edges))
        assertFalse(AlbumNestingGraph.wouldCreateCycle(5L, 1L, edges))
    }

    @Test
    fun nestingCycleDetection_allowsDiamondDagWithoutFalsePositive() {
        // 1 -> {2, 3}, 2 -> {4}
        val edges = mapOf(
            1L to setOf(2L, 3L),
            2L to setOf(4L)
        )
        // 再加 3 -> 4 形成菱形 DAG，不是环，应允许
        assertFalse(AlbumNestingGraph.wouldCreateCycle(3L, 4L, edges))
        // 但 4 -> 1 成环，必须拦截
        assertTrue(AlbumNestingGraph.wouldCreateCycle(4L, 1L, edges))
    }

    // -------------------------------------------------------------------------
    // 2. 合法目标父组合筛选 (AlbumNestingGraph.eligibleParentAlbums)
    // -------------------------------------------------------------------------

    @Test
    fun eligibleParentAlbums_excludesSelectedAndTheirDescendants() {
        // 1 -> 2 -> 3; 4 独立; 5 -> 1
        val edges = mapOf(
            5L to setOf(1L),
            1L to setOf(2L),
            2L to setOf(3L)
        )
        val all = listOf(1L, 2L, 3L, 4L, 5L)

        // 选中组合 1 时：自身(1) 与 后代(2, 3) 均不可作为目标父组合；4 与 5（祖先）合法
        val eligibleFor1 = AlbumNestingGraph.eligibleParentAlbums(setOf(1L), all, edges)
        assertEquals(setOf(4L, 5L), eligibleFor1)

        // 同时选中 2 和 4：排除 2、3、4，仅剩 1、5
        val eligibleFor2And4 = AlbumNestingGraph.eligibleParentAlbums(setOf(2L, 4L), all, edges)
        assertEquals(setOf(1L, 5L), eligibleFor2And4)

        // 仅选中文件夹（selectedAlbumIds 为空）：所有组合均合法
        val eligibleForFoldersOnly = AlbumNestingGraph.eligibleParentAlbums(emptySet(), all, edges)
        assertEquals(setOf(1L, 2L, 3L, 4L, 5L), eligibleForFoldersOnly)
    }

    // -------------------------------------------------------------------------
    // 3. 递归收集可达组合与文件夹 + 去重汇总 + 异常环图防御
    // -------------------------------------------------------------------------

    @Test
    fun collectReachable_gathersNestedAlbumsAndFoldersRecursivelyAndDeduplicates() {
        val albumEdges = mapOf(
            1L to setOf(2L, 3L),
            2L to setOf(4L),
            3L to setOf(4L) // 菱形共享子组合 4
        )
        val folderEdges = mapOf(
            1L to setOf(100L),
            2L to setOf(200L),
            4L to setOf(100L, 300L) // 100L 重复出现
        )

        val reach = AlbumNestingGraph.collectReachable(listOf(1L), albumEdges, folderEdges)
        assertEquals(setOf(1L, 2L, 3L, 4L), reach.albumIds)
        assertEquals(setOf(100L, 200L, 300L), reach.folderBucketIds)

        val merged = AlbumNestingGraph.mergeUniqueByKey(
            listOf(
                listOf("v:1", "v:2"),
                listOf("v:2", "v:3"),
                listOf("v:1", "v:4")
            )
        ) { it }
        assertEquals(listOf("v:1", "v:2", "v:3", "v:4"), merged)
    }

    @Test
    fun collectReachable_terminatesSafelyEvenOnCorruptedCyclicGraph() {
        val corruptedEdges = mapOf(
            1L to setOf(2L),
            2L to setOf(3L),
            3L to setOf(1L)
        )
        val folderEdges = mapOf(2L to setOf(77L))
        val reach = AlbumNestingGraph.collectReachable(listOf(1L), corruptedEdges, folderEdges)
        assertEquals(setOf(1L, 2L, 3L), reach.albumIds)
        assertEquals(setOf(77L), reach.folderBucketIds)
    }

    // -------------------------------------------------------------------------
    // 4. 解散计划与分享上限
    // -------------------------------------------------------------------------

    @Test
    fun dissolvePlan_neverDeletesMediaFiles() {
        val plan = AlbumNestingGraph.planDissolve(listOf(10L, 20L, 10L))
        assertEquals(setOf(10L, 20L), plan.albumIdsToDelete)
        assertFalse("Dissolving collections must NEVER delete media files", plan.deletesMediaFiles)
    }

    @Test
    fun shareActionVisibility_hidesButtonWhenTotalMediaExceedsLimit() {
        assertTrue(AlbumNestingGraph.canShowShareAction(0))
        assertTrue(AlbumNestingGraph.canShowShareAction(1))
        assertTrue(AlbumNestingGraph.canShowShareAction(500))
        assertFalse(AlbumNestingGraph.canShowShareAction(501))
        assertFalse(AlbumNestingGraph.canShowShareAction(2000))
    }

    // -------------------------------------------------------------------------
    // 5. 双指缩放列数算法（媒体库 2–4 列 & 内部详情 3–12 列）
    // -------------------------------------------------------------------------

    @Test
    fun pinchColumnMath_library2To4Columns_respectsThresholdsAndBounds() {
        // 从默认 2 列捏合缩小（ratio <= 0.76 & delta >= 40px）-> 3 列
        assertEquals(
            3,
            PinchColumnMath.resolveCommitTarget(
                ratio = 0.72f, absSpanDeltaPx = 60f, minSpanDeltaPx = 40f,
                currentColumns = 2, minColumns = 2, maxColumns = 4
            )
        )
        // 物理指距不足阈值 -> 不切列
        assertNull(
            PinchColumnMath.resolveCommitTarget(
                ratio = 0.70f, absSpanDeltaPx = 25f, minSpanDeltaPx = 40f,
                currentColumns = 2, minColumns = 2, maxColumns = 4
            )
        )
        // 已到最高 4 列继续捏合缩小 -> 返回 null（不超 4 列）
        assertNull(
            PinchColumnMath.resolveCommitTarget(
                ratio = 0.65f, absSpanDeltaPx = 80f, minSpanDeltaPx = 40f,
                currentColumns = 4, minColumns = 2, maxColumns = 4
            )
        )
        // 从 4 列双指张开放大（ratio >= 1.32）-> 3 列
        assertEquals(
            3,
            PinchColumnMath.resolveCommitTarget(
                ratio = 1.35f, absSpanDeltaPx = 70f, minSpanDeltaPx = 40f,
                currentColumns = 4, minColumns = 2, maxColumns = 4
            )
        )
        // 已到最小 2 列继续张开 -> 返回 null
        assertNull(
            PinchColumnMath.resolveCommitTarget(
                ratio = 1.50f, absSpanDeltaPx = 90f, minSpanDeltaPx = 40f,
                currentColumns = 2, minColumns = 2, maxColumns = 4
            )
        )
    }

    @Test
    fun pinchColumnMath_detailGrid3To12Columns_andRubberBandDamping() {
        assertEquals(
            4,
            PinchColumnMath.resolveCommitTarget(
                ratio = 0.75f, absSpanDeltaPx = 50f, minSpanDeltaPx = 40f,
                currentColumns = 3, minColumns = 3, maxColumns = 12
            )
        )
        assertNull(
            PinchColumnMath.resolveCommitTarget(
                ratio = 0.70f, absSpanDeltaPx = 50f, minSpanDeltaPx = 40f,
                currentColumns = 12, minColumns = 3, maxColumns = 12
            )
        )
        // 死区内极轻阻尼（0.988..1.012）
        val dzScale = PinchColumnMath.computeRubberBandScale(
            ratio = 1.05f, currentColumns = 3, minColumns = 3, maxColumns = 12, deadzoneCleared = false
        )
        assertTrue(dzScale in 0.988f..1.012f)
        // 边缘越界阻尼（不超过 1.042）
        val edgeScale = PinchColumnMath.computeRubberBandScale(
            ratio = 1.50f, currentColumns = 3, minColumns = 3, maxColumns = 12, deadzoneCleared = true
        )
        assertTrue(edgeScale <= 1.0421f && edgeScale > 1.0f)
    }

    // -------------------------------------------------------------------------
    // 6. FastScroller 显隐与小列表平滑进度/拖动定位
    // -------------------------------------------------------------------------

    @Test
    fun fastScrollerMath_showsWheneverContentOverflowsEvenWithFewItems() {
        // 仅有 16 张图但超出屏幕可向下滚动 -> 必须显示滚动条！
        assertTrue(FastScrollerMath.shouldShowScroller(canScrollForward = true, canScrollBackward = false, totalItems = 16))
        // 滑到底部只能向上滚 -> 必须保持显示！
        assertTrue(FastScrollerMath.shouldShowScroller(canScrollForward = false, canScrollBackward = true, totalItems = 16))
        // 未超出屏幕（不可向前也不可向后滚动）-> 隐藏
        assertFalse(FastScrollerMath.shouldShowScroller(canScrollForward = false, canScrollBackward = false, totalItems = 9))
        // 空列表 -> 隐藏
        assertFalse(FastScrollerMath.shouldShowScroller(canScrollForward = false, canScrollBackward = false, totalItems = 0))
    }

    @Test
    fun fastScrollerMath_smallOverflowingGridProgressAndScrubReachExactTopAndBottom() {
        // 18 张图、3 列，一屏显示 15 张：顶部=0f，底部=1f，滑过半行(1.5/3)=0.5f
        assertEquals(
            0f,
            FastScrollerMath.computeProgress(
                firstVisibleIndex = 0, firstVisibleOffsetPx = 0, firstItemHeightPx = 300,
                itemsInFirstRow = 3, visibleItemCount = 15, totalItemCount = 18,
                canScrollForward = true, canScrollBackward = false
            ),
            1e-4f
        )
        assertEquals(
            0.5f,
            FastScrollerMath.computeProgress(
                firstVisibleIndex = 0, firstVisibleOffsetPx = 150, firstItemHeightPx = 300,
                itemsInFirstRow = 3, visibleItemCount = 15, totalItemCount = 18,
                canScrollForward = true, canScrollBackward = true
            ),
            1e-4f
        )
        assertEquals(
            1f,
            FastScrollerMath.computeProgress(
                firstVisibleIndex = 3, firstVisibleOffsetPx = 0, firstItemHeightPx = 300,
                itemsInFirstRow = 3, visibleItemCount = 15, totalItemCount = 18,
                canScrollForward = false, canScrollBackward = true
            ),
            1e-4f
        )

        // 略微超出屏幕时滑块最大占比 <= 72%，保留足够可拖动行程
        val thumbH = FastScrollerMath.computeThumbHeight(
            usableTrackPx = 1000f, visibleItemCount = 15, totalItemCount = 18, minThumbPx = 100f
        )
        assertTrue("Thumb height ($thumbH) should be capped <= 720px for smooth drag travel", thumbH <= 720.1f)

        // 拖动到顶=0，拖动到底=17
        assertEquals(0 to 0, FastScrollerMath.computeScrubTarget(0f, totalItemCount = 18, visibleItemCount = 15))
        assertEquals(17 to 17, FastScrollerMath.computeScrubTarget(1f, totalItemCount = 18, visibleItemCount = 15))
    }
}
