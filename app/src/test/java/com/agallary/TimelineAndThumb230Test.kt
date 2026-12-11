package com.agallary

import android.content.ComponentCallbacks2
import com.agallary.util.ActiveLoadCoordinator
import com.agallary.util.DevicePerfTier
import com.agallary.util.GridThumbBatchLoader
import com.agallary.util.ThumbPrebuilder
import com.agallary.util.ThumbPyrStore
import com.agallary.util.ThumbnailFetcher
import com.agallary.util.Thumbnails
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.Files
import java.util.concurrent.atomic.AtomicInteger

/**
 * Agallary 2.3.0 时间轴渲染性能与缩略图管线专项单元测试（纯 JVM，零设备依赖）：
 * 1. 息屏/亮屏与查看器退出恢复：`onTrimMemory` 等级判定（防 `TRIM_MEMORY_UI_HIDDEN=20` 误清缓存）、
 *    `Thumbnails.requestVisibleReload()`、`GridThumbBatchLoader` 失败 TTL 与瞬时失败清理、`ActiveLoadCoordinator` 滚动停稳通知；
 * 2. 一键预生成跳过检测：`thumbs_v3` 有效/损坏文件校验、`thumbs_v2` 全 6 档 SHA-256 键无锁索引（含空卷/local mtime=0 别名）、
 *    `Thumbnails.endsWithColonInt` 防双 volatile 撕裂读；
 * 3. 三档金字塔（512/256/96）档位选择、libjpeg-turbo 2× IDCT `inSampleSize` 计算与严格/兜底降级策略；
 * 4. 预生成速度与 CPU 占用优化：合理并发档位、闭环 `PrebuildCpuPacer`、零分配 JPEG EXIF Orientation 内联解析。
 */
class TimelineAndThumb230Test {

    // -------------------------------------------------------------------------
    // 1. onTrimMemory & Screen-Off / Viewer-Exit / Scroll-Idle Recovery
    // -------------------------------------------------------------------------

    @Test
    fun trimActionForMemoryLevel_doesNotClearMemoryCacheOnScreenOffUiHidden() {
        // Critical 2.3.0 regression: TRIM_MEMORY_UI_HIDDEN (20) > TRIM_MEMORY_RUNNING_CRITICAL (15).
        // Turning the screen off triggers TRIM_MEMORY_UI_HIDDEN and MUST keep the Coil memory cache!
        assertEquals(
            DevicePerfTier.TrimMemoryAction.KEEP,
            DevicePerfTier.trimActionForMemoryLevel(ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN)
        )
        assertEquals(
            DevicePerfTier.TrimMemoryAction.KEEP,
            DevicePerfTier.trimActionForMemoryLevel(ComponentCallbacks2.TRIM_MEMORY_BACKGROUND)
        )
        assertEquals(
            DevicePerfTier.TrimMemoryAction.KEEP,
            DevicePerfTier.trimActionForMemoryLevel(ComponentCallbacks2.TRIM_MEMORY_RUNNING_MODERATE)
        )
        assertEquals(
            DevicePerfTier.TrimMemoryAction.TRIM_HALF,
            DevicePerfTier.trimActionForMemoryLevel(ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW)
        )
        assertEquals(
            DevicePerfTier.TrimMemoryAction.TRIM_HALF,
            DevicePerfTier.trimActionForMemoryLevel(ComponentCallbacks2.TRIM_MEMORY_MODERATE)
        )
        assertEquals(
            DevicePerfTier.TrimMemoryAction.CLEAR,
            DevicePerfTier.trimActionForMemoryLevel(ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL)
        )
        assertEquals(
            DevicePerfTier.TrimMemoryAction.CLEAR,
            DevicePerfTier.trimActionForMemoryLevel(ComponentCallbacks2.TRIM_MEMORY_COMPLETE)
        )
    }

    @Test
    fun activeLoadCoordinator_emitsScrollIdleOnlyWhenNestedScrollingFullyStops() {
        ActiveLoadCoordinator.resetForTest()
        val idleCalls = AtomicInteger(0)
        val unregister = ActiveLoadCoordinator.addScrollIdleListener { idleCalls.incrementAndGet() }
        try {
            assertEquals(0, ActiveLoadCoordinator.scrollIdleEpoch.value)
            ActiveLoadCoordinator.beginScrolling()
            ActiveLoadCoordinator.beginScrolling()
            ActiveLoadCoordinator.endScrolling()
            // Still 1 active scroller -> must not fire idle yet
            assertTrue(ActiveLoadCoordinator.isScrolling())
            assertEquals(0, ActiveLoadCoordinator.scrollIdleEpoch.value)
            assertEquals(0, idleCalls.get())

            ActiveLoadCoordinator.endScrolling()
            assertFalse(ActiveLoadCoordinator.isScrolling())
            assertEquals(1, ActiveLoadCoordinator.scrollIdleEpoch.value)
            assertEquals(1, idleCalls.get())

            // Stray extra endScrolling must not double-fire
            ActiveLoadCoordinator.endScrolling()
            assertEquals(1, ActiveLoadCoordinator.scrollIdleEpoch.value)
            assertEquals(1, idleCalls.get())
        } finally {
            unregister()
            ActiveLoadCoordinator.resetForTest()
        }
    }

    @Test
    fun gridThumbBatchLoader_failedKeysExpireByTtlAndClearTransientOnVisibleReload() {
        GridThumbBatchLoader.clearAllFailed()
        val imgKey = "th:v2:external_primary:1001:1700000:256"
        val vidKey = "th:v2:external_primary:1002:1700000:256"

        GridThumbBatchLoader.markFailedAt(imgKey, isVideoFailure = false, nowMs = 1_000L)
        GridThumbBatchLoader.markFailedAt(vidKey, isVideoFailure = true, nowMs = 1_000L)

        assertTrue(GridThumbBatchLoader.isKnownFailedAt(imgKey, nowMs = 20_000L))
        assertTrue(GridThumbBatchLoader.isKnownFailedAt(vidKey, nowMs = 20_000L))

        // requestVisibleReload() (ON_RESUME / Viewer exit) clears transient image failures while keeping bad-video markers
        val epochBefore = Thumbnails.cacheEpoch.value
        Thumbnails.requestVisibleReload("unit_test")
        assertEquals(epochBefore + 1, Thumbnails.cacheEpoch.value)
        assertFalse(GridThumbBatchLoader.isKnownFailedAt(imgKey, nowMs = 20_000L))
        assertTrue(GridThumbBatchLoader.isKnownFailedAt(vidKey, nowMs = 20_000L))

        // After 45s TTL even video failure expires automatically
        assertFalse(GridThumbBatchLoader.isKnownFailedAt(vidKey, nowMs = 50_000L))
        GridThumbBatchLoader.clearAllFailed()
    }

    @Test
    fun thumbnails_endsWithColonIntPreventsTornReadAcrossBuckets() {
        val k256 = "th:v2:external_primary:42:1700000123:256"
        assertTrue(Thumbnails.endsWithColonInt(k256, 256))
        assertFalse(Thumbnails.endsWithColonInt(k256, 512))
        assertFalse(Thumbnails.endsWithColonInt(k256, 56))
        assertFalse(Thumbnails.endsWithColonInt(k256, 2560))
        assertFalse(Thumbnails.endsWithColonInt("th:v2:broken:", 0))
        assertFalse(Thumbnails.endsWithColonInt("no_colon", 256))
    }

    // -------------------------------------------------------------------------
    // 2. Skip Detection Accuracy (thumbs_v3 + thumbs_v2 + aliases + corrupt)
    // -------------------------------------------------------------------------

    @Test
    fun thumbPyrStore_existsInDirAcceptsValidPyrAndRejectsEmptyOrTruncatedFiles() {
        val dir = Files.createTempDirectory("agallary_pyr_test_").toFile()
        try {
            val mkValid = "v3:external_primary:77:1700000"
            val ok = ThumbPyrStore.writePyramidToDir(
                root = dir,
                mediaKey = mkValid,
                entries = listOf(512 to byteArrayOf(1, 2, 3, 4), 256 to byteArrayOf(5, 6), 96 to byteArrayOf(7))
            )
            assertTrue(ok)
            assertTrue("Valid APYR file must be detected for skip", ThumbPyrStore.existsInDir(dir, mkValid))

            // 0-byte corrupt file must NOT be falsely skipped
            val mkEmpty = "v3:external_primary:78:1700000"
            val emptyFile = ThumbPyrStore.fileInDir(dir, mkEmpty)
            emptyFile.parentFile?.mkdirs()
            emptyFile.writeBytes(ByteArray(0))
            assertFalse("0-byte .pyr must NOT be treated as existing", ThumbPyrStore.existsInDir(dir, mkEmpty))

            // Truncated 68-byte header-only file must NOT be falsely skipped
            val mkTrunc = "v3:external_primary:79:1700000"
            val truncFile = ThumbPyrStore.fileInDir(dir, mkTrunc)
            truncFile.parentFile?.mkdirs()
            truncFile.writeBytes(ByteArray(68))
            assertFalse("Header-only truncated .pyr must NOT be skipped", ThumbPyrStore.existsInDir(dir, mkTrunc))
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun v2KeyIndex_matchesAllSixTiersAndAliasesLockFree() {
        val v2Dir = Files.createTempDirectory("agallary_v2_test_").toFile()
        try {
            // Simulate Coil 3 DiskLruCache files: journal + <sha256Hex64>.0/.1
            File(v2Dir, "journal").writeText("libcore.io.DiskLruCache")

            // Photo 1: cached while browsing 4-col (tier 256)
            val key1 = "th:v2:external_primary:101:1700000100:256"
            val stem1 = ThumbPyrStore.sha256Hex64(key1)
            File(v2Dir, "$stem1.0").writeBytes(byteArrayOf(0))
            File(v2Dir, "$stem1.1").writeBytes(ByteArray(1024) { 0x11 })

            // Photo 2: cached while browsing 12-col (tier 96)
            val key2 = "th:v2:external_primary:102:1700000200:96"
            val stem2 = ThumbPyrStore.sha256Hex64(key2)
            File(v2Dir, "$stem2.1").writeBytes(ByteArray(512) { 0x22 })

            // Photo 3: empty 0-byte .1 file (must NOT be counted as cached)
            val key3 = "th:v2:external_primary:103:1700000300:512"
            val stem3 = ThumbPyrStore.sha256Hex64(key3)
            File(v2Dir, "$stem3.1").writeBytes(ByteArray(0))

            // Photo 4: local scanner item previously cached with dateModified=0L
            val key4 = "th:v2:local:9009:0:384"
            val stem4 = ThumbPyrStore.sha256Hex64(key4)
            File(v2Dir, "$stem4.1").writeBytes(ByteArray(768) { 0x44 })

            val index = ThumbPyrStore.buildV2KeyIndexFromDir(v2Dir)
            assertFalse(index.isEmpty)
            assertFalse("Standard Coil 3 layout needs no DiskLruCache fallback", index.needsDiskFallback)
            assertEquals(3, index.size)

            assertTrue(index.containsAnyTierForMedia("external_primary", 101L, 1700000100L))
            assertTrue(index.containsAnyTierForMedia("external_primary", 102L, 1700000200L))
            assertFalse("0-byte v2 file must not skip", index.containsAnyTierForMedia("external_primary", 103L, 1700000300L))
            assertFalse("Uncached item must not skip", index.containsAnyTierForMedia("external_primary", 999L, 1700000999L))
            assertFalse("Modified mtime must invalidate cache", index.containsAnyTierForMedia("external_primary", 101L, 1700009999L))
            // Local volume mtime=0L alias must still match when TimelineIndexStore reports real mtime
            assertTrue(index.containsAnyTierForMedia("local", 9009L, 1700005555L))
            // Blank volume normalizes to external_primary
            assertTrue(index.containsAnyTierForMedia("", 101L, 1700000100L))
        } finally {
            v2Dir.deleteRecursively()
        }
    }

    @Test
    fun thumbPyrStore_mediaKeyFromCacheKeyRoundTripsAllBuckets() {
        for (bucket in intArrayOf(96, 128, 192, 256, 384, 512)) {
            val cacheKey = "th:v2:external_primary:12345:1712345678:$bucket"
            assertEquals(
                "v3:external_primary:12345:1712345678",
                ThumbPyrStore.mediaKeyFromCacheKey(cacheKey)
            )
        }
        assertNull(ThumbPyrStore.mediaKeyFromCacheKey("custom_cover_key"))
    }

    // -------------------------------------------------------------------------
    // 3. 3-Tier Pyramid Selection & Smart IDCT inSampleSize
    // -------------------------------------------------------------------------

    @Test
    fun selectTierSlot_mapsAllSixBucketsCleanlyOntoThreeTierPyramid() {
        val pyr3 = ThumbPrebuilder.PYRAMID_TIERS
        assertArrayEquals(intArrayOf(512, 256, 96), pyr3)

        // Exact hits
        assertEquals(ThumbPyrStore.TierSelection(0, 512, 1), ThumbPyrStore.selectTierSlot(pyr3, 3, 512, false))
        assertEquals(ThumbPyrStore.TierSelection(1, 256, 1), ThumbPyrStore.selectTierSlot(pyr3, 3, 256, false))
        assertEquals(ThumbPyrStore.TierSelection(2, 96, 1), ThumbPyrStore.selectTierSlot(pyr3, 3, 96, false))

        // Nearest higher hits
        assertEquals(ThumbPyrStore.TierSelection(0, 512, 1), ThumbPyrStore.selectTierSlot(pyr3, 3, 384, false))
        assertEquals(ThumbPyrStore.TierSelection(1, 256, 1), ThumbPyrStore.selectTierSlot(pyr3, 3, 192, false))

        // 128px requested from 256px tier -> 2x native IDCT downsampling!
        assertEquals(ThumbPyrStore.TierSelection(1, 256, 2), ThumbPyrStore.selectTierSlot(pyr3, 3, 128, false))

        // Partial .pyr containing only 96px (from 12-col browsing):
        // - Grid requesting 384px (allowLowerFallback=false) -> null so sharp 384px is generated & upgraded
        // - Viewer 0-frame placeholder (allowLowerFallback=true) -> returns 96px immediately
        val partial96 = intArrayOf(96)
        assertNull(ThumbPyrStore.selectTierSlot(partial96, 1, 384, allowLowerFallback = false))
        assertEquals(
            ThumbPyrStore.TierSelection(0, 96, 1),
            ThumbPyrStore.selectTierSlot(partial96, 1, 384, allowLowerFallback = true)
        )
    }

    // -------------------------------------------------------------------------
    // 4. Prebuilder Worker Budget, Closed-Loop CPU Pacer & Inline EXIF Parser
    // -------------------------------------------------------------------------

    @Test
    fun prebuildWorkerCountAndCpuPacer_boundConcurrencyAndThrottleHotCpu() {
        // 2.4.0: foreground one-click prebuild releases full multi-core throughput (min(cores, 8))
        // while still protecting low-RAM devices (<=2.5GB) at 1..2 workers.
        assertEquals(2, DevicePerfTier.prebuildWorkerCount(cores = 8, isLowRam = true))
        assertEquals(1, DevicePerfTier.prebuildWorkerCount(cores = 1, isLowRam = true))
        assertEquals(2, DevicePerfTier.prebuildWorkerCount(cores = 2, isLowRam = false))
        assertEquals(4, DevicePerfTier.prebuildWorkerCount(cores = 4, isLowRam = false))
        assertEquals(6, DevicePerfTier.prebuildWorkerCount(cores = 6, isLowRam = false))
        assertEquals(8, DevicePerfTier.prebuildWorkerCount(cores = 8, isLowRam = false))
        assertEquals(8, DevicePerfTier.prebuildWorkerCount(cores = 12, isLowRam = false))

        val pacer = DevicePerfTier.PrebuildCpuPacer()
        assertEquals(0L, pacer.currentYieldMs)
        // Hot CPU >= 70% steps up quickly
        assertEquals(8L, pacer.onCpuSample(78.0))
        // Moderate high CPU > 55% steps up gently
        assertEquals(12L, pacer.onCpuSample(60.0))
        // Target band 40..55% holds steady
        assertEquals(12L, pacer.onCpuSample(48.0))
        // Cool CPU < 40% decays back to 0
        assertEquals(8L, pacer.onCpuSample(30.0))
        assertEquals(4L, pacer.onCpuSample(20.0))
        assertEquals(0L, pacer.onCpuSample(10.0))
        assertEquals(0L, pacer.onCpuSample(5.0))
        // Hard ceiling caps at 30ms
        repeat(10) { pacer.onCpuSample(95.0) }
        assertEquals(30L, pacer.currentYieldMs)
    }

    @Test
    fun parseExifOrientationInline_handlesLittleEndianBigEndianMissingAndInvalid() {
        fun buildApp1(littleEndian: Boolean, orientation: Int?): ByteArray {
            val order = if (littleEndian) ByteOrder.LITTLE_ENDIAN else ByteOrder.BIG_ENDIAN
            val entryCount = if (orientation != null) 1 else 0
            val bb = ByteBuffer.allocate(6 + 8 + 2 + entryCount * 12 + 4).order(order)
            // "Exif\0\0"
            bb.put(byteArrayOf(0x45, 0x78, 0x69, 0x66, 0x00, 0x00))
            // TIFF header ("II" or "MM", magic 42, IFD0 offset = 8)
            if (littleEndian) {
                bb.put(0x49); bb.put(0x49)
            } else {
                bb.put(0x4D); bb.put(0x4D)
            }
            bb.putShort(42)
            bb.putInt(8)
            // IFD0
            bb.putShort(entryCount.toShort())
            if (orientation != null) {
                bb.putShort(0x0112) // Tag Orientation
                bb.putShort(3) // SHORT
                bb.putInt(1) // count = 1
                bb.putShort(orientation.toShort())
                bb.putShort(0)
            }
            bb.putInt(0) // next IFD
            return bb.array()
        }

        val le6 = buildApp1(littleEndian = true, orientation = 6)
        assertEquals(6, ThumbnailFetcher.parseExifOrientationInline(le6, 0, le6.size))

        val be8 = buildApp1(littleEndian = false, orientation = 8)
        assertEquals(8, ThumbnailFetcher.parseExifOrientationInline(be8, 0, be8.size))

        val le3 = buildApp1(littleEndian = true, orientation = 3)
        assertEquals(3, ThumbnailFetcher.parseExifOrientationInline(le3, 0, le3.size))

        val missingTag = buildApp1(littleEndian = true, orientation = null)
        assertEquals(1, ThumbnailFetcher.parseExifOrientationInline(missingTag, 0, missingTag.size))

        val invalid = byteArrayOf(0x00, 0x01, 0x02, 0x03, 0x04, 0x05, 0x06, 0x07)
        assertEquals(0, ThumbnailFetcher.parseExifOrientationInline(invalid, 0, invalid.size))
    }

    @Test
    fun thumbPrebuilder_jpegQualityScalesSensiblyByTier() {
        assertEquals(82, ThumbPrebuilder.jpegQualityForTier(512))
        assertEquals(80, ThumbPrebuilder.jpegQualityForTier(256))
        assertEquals(75, ThumbPrebuilder.jpegQualityForTier(96))
        assertNotNull(ThumbPrebuilder.PYRAMID_TIERS)
    }

    // -------------------------------------------------------------------------
    // 5. 80k–100k+ Large Library Storage Budget, No Overflow & No Mid-Prebuild Eviction
    // -------------------------------------------------------------------------

    @Test
    fun computeMaxBytes_supports80kTo100kPhotosWithoutShrinkingRatchetOrOverflow() {
        val gib = 1024L * 1024L * 1024L
        val mib = 1024L * 1024L

        // User's exact scenario: 80,000+ photos (~3.0 GB in 3-tier pyramid) on a phone with 7.4 GB free.
        // Old formula: 7.4 GB * 25% = 1.85 GB -> evicted to 1.67 GB (only ~15,951 items!).
        // New formula: 75% of 7.4 GB = 5.55 GB (reserving >1 GiB OS headroom) -> fits >140,000 photos!
        val avail74 = (7.4 * gib).toLong()
        val cap74 = ThumbPyrStore.computeMaxBytes(availBytes = avail74, existingBytes = 0L)
        val neededFor80k = 80_000L * 40_000L // ~3.2 GB upper bound for 80k 3-tier .pyr files
        assertTrue("7.4 GB free must easily hold 80,000+ 3-tier thumbnails (cap=${cap74 / mib}MB)", cap74 >= neededFor80k)
        assertTrue("Must preserve >= 1 GiB OS free headroom", avail74 - cap74 >= ThumbPyrStore.OS_FREE_RESERVE_BYTES)

        // Restart anti-ratchet: after storing 3.0 GB, remaining free is 4.4 GB + existing 3.0 GB = 7.4 GB total pool.
        // Budget MUST remain identical (no shrinking ratchet evicting freshly prebuilt thumbnails on next launch!).
        val stored3g = 3L * gib
        val capAfterRestart = ThumbPyrStore.computeMaxBytes(availBytes = avail74 - stored3g, existingBytes = stored3g)
        assertEquals("Restart budget must not shrink when existing thumbnails occupy space", cap74, capAfterRestart)

        // 100,000 photos (~4.0 GB) on a phone with 12 GB free -> 9.0 GB budget, zero eviction!
        val cap12g = ThumbPyrStore.computeMaxBytes(availBytes = 12L * gib, existingBytes = 0L)
        assertEquals(9L * gib, cap12g)
        assertTrue(cap12g >= 100_000L * 40_000L)

        // Large 512 GB phone with 120 GB free -> capped at 32 GiB hard ceiling (holds 800k+ photos)
        assertEquals(ThumbPyrStore.HARD_MAX_BYTES, ThumbPyrStore.computeMaxBytes(120L * gib, 0L))

        // Extreme Long.MAX_VALUE inputs must NEVER suffer 32/64-bit integer overflow!
        assertEquals(ThumbPyrStore.HARD_MAX_BYTES, ThumbPyrStore.computeMaxBytes(Long.MAX_VALUE, Long.MAX_VALUE))
        assertEquals(ThumbPyrStore.HARD_MAX_BYTES, ThumbPyrStore.computeMaxBytes(Long.MAX_VALUE, 0L))

        // Tight storage safety: 2 GiB free -> keeps 512 MiB reserve (cap = 1.5 GiB)
        assertEquals(1536L * mib, ThumbPyrStore.computeMaxBytes(2L * gib, 0L))
        // 300 MiB free -> caps at 225 MiB (never exceeds actual storage)
        assertEquals(225L * mib, ThumbPyrStore.computeMaxBytes(300L * mib, 0L))
        // Zero / negative edge cases
        assertEquals(0L, ThumbPyrStore.computeMaxBytes(0L, 0L))
        assertEquals(0L, ThumbPyrStore.computeMaxBytes(-100L, -50L))
    }

    @Test
    fun prebuildSessionGuardAndOutOfSpaceDetectionWorkAccurately() {
        assertFalse(ThumbPyrStore.isPrebuildInProgress())
        ThumbPyrStore.beginPrebuildSession()
        try {
            assertTrue(ThumbPyrStore.isPrebuildInProgress())
        } finally {
            ThumbPyrStore.endPrebuildSession()
        }
        assertFalse(ThumbPyrStore.isPrebuildInProgress())

        // Out-of-space exception detection (direct and nested cause)
        assertTrue(ThumbPyrStore.isOutOfSpaceError(java.io.IOException("write failed: ENOSPC (No space left on device)")))
        assertTrue(ThumbPyrStore.isOutOfSpaceError(RuntimeException("wrap", java.io.IOException("No space left"))))
        assertFalse(ThumbPyrStore.isOutOfSpaceError(java.io.IOException("Permission denied")))
        assertFalse(ThumbPyrStore.isOutOfSpaceError(null))
    }
}
