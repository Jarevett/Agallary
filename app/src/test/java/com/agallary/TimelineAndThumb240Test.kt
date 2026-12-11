package com.agallary

import com.agallary.util.DevicePerfTier
import com.agallary.util.ThumbPyrStore
import com.agallary.util.ThumbnailFetcher
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

/**
 * Agallary 2.4.0 一键预生成缩略图「100% 精准跳过 (#12)」与「多核满血提速 (#16)」专项单元测试（纯 JVM）：
 * 1. 验证连续两轮预生成在 `thumbs_v3`（含 `V3KeyIndex`）下 100% 跳过，修改 `dateModified` 后准确失效；
 * 2. 验证双向卷别名（`external_primary` ↔ `external` ↔ 空）与 `local` 扫描项 `dateModified`（0 / 秒 / 毫秒 / dateTaken）在 `thumbs_v3` 与 `thumbs_v2` 下均 100% 命中；
 * 3. 验证 `buildV2KeyIndexFromDirs` 合并主目录与遗留 `cacheDir/thumbs_v2` 目录；
 * 4. 验证不透明格式（视频 / JPEG / HEIC / RAW / BMP）走高速 JPEG、可透明格式（PNG / WebP / AVIF / SVG / JXL）保留透明检测；
 * 5. 验证 2.4.0 多核并发度（6–8 路）、前台线程优先级（非 `THREAD_PRIORITY_BACKGROUND`）、移除 55% CPU 人工限速与无泄漏 `DiskIo` 契约。
 */
class TimelineAndThumb240Test {

    private fun resolveSourceFile(relPath: String): File {
        val candidates = listOf(
            File("app/$relPath"),
            File(relPath)
        )
        return candidates.first { it.isFile }
    }

    @Test
    fun secondPrebuildRun_skips100PercentOfGeneratedLibraryItems() {
        val root = Files.createTempDirectory("agallary_v3_skip_").toFile()
        try {
            data class SimItem(val volume: String, val id: Long, val mtime: Long, val dateTakenMs: Long = 0L)

            val library = listOf(
                SimItem("external_primary", 1001L, 1730000001L),
                SimItem("external_primary", 1002L, 1730000002L),
                SimItem("external_primary", 1003L, 1730000003L),
                SimItem("sd_card_1a2b", 2001L, 1730000010L),
                SimItem("local", 900001L, 1730000100L, dateTakenMs = 1730000100_000L),
                SimItem("local", 900002L, 1730000200L, dateTakenMs = 1730000200_000L)
            )

            // Run 1: empty disk -> 0 skipped, all 6 generated
            val emptyV3 = ThumbPyrStore.buildV3KeyIndexFromDir(root)
            assertTrue(emptyV3.isEmpty)
            var run1Skipped = 0
            var run1Generated = 0
            for (item in library) {
                val existed = ThumbPyrStore.existsWithAliasesInDir(
                    root = root,
                    volume = item.volume,
                    id = item.id,
                    dateModified = item.mtime,
                    dateTakenMs = item.dateTakenMs,
                    v3Index = emptyV3
                )
                if (existed) {
                    run1Skipped++
                } else {
                    val ok = ThumbPyrStore.writePyramidToDir(
                        root = root,
                        mediaKey = "v3:${item.volume}:${item.id}:${item.mtime}",
                        entries = listOf(
                            512 to ByteArray(4096) { 0x5A },
                            256 to ByteArray(1536) { 0x3C },
                            96 to ByteArray(512) { 0x1E }
                        )
                    )
                    assertTrue(ok)
                    run1Generated++
                }
            }
            assertEquals(0, run1Skipped)
            assertEquals(library.size, run1Generated)

            // Run 2: rebuild V3KeyIndex -> MUST skip 100% (skipped == total, generated == 0)
            val run2V3 = ThumbPyrStore.buildV3KeyIndexFromDir(root)
            assertEquals(library.size, run2V3.size)
            var run2Skipped = 0
            for (item in library) {
                val existed = ThumbPyrStore.existsWithAliasesInDir(
                    root = root,
                    volume = item.volume,
                    id = item.id,
                    dateModified = item.mtime,
                    dateTakenMs = item.dateTakenMs,
                    v3Index = run2V3
                )
                if (existed) run2Skipped++
            }
            assertEquals("Second prebuild run MUST skip 100% of already-generated items", library.size, run2Skipped)

            // Edited photo (mtime incremented) MUST NOT be stale-skipped
            assertFalse(
                "Edited file with newer dateModified must invalidate cache",
                ThumbPyrStore.existsWithAliasesInDir(
                    root = root,
                    volume = "external_primary",
                    id = 1001L,
                    dateModified = 1730009999L,
                    v3Index = run2V3
                )
            )
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun thumbsV3AndV2_bidirectionalVolumeAndLocalMtimeAliasesMatchReliably() {
        val v3Root = Files.createTempDirectory("agallary_v3_alias_").toFile()
        val v2Primary = Files.createTempDirectory("agallary_v2_pri_").toFile()
        val v2Legacy = Files.createTempDirectory("agallary_v2_leg_").toFile()
        try {
            // 1. V3 written under legacy "external" -> queried as "external_primary" and ""
            assertTrue(
                ThumbPyrStore.writePyramidToDir(
                    root = v3Root,
                    mediaKey = "v3:external:501:1730000501",
                    entries = listOf(256 to ByteArray(512) { 1 })
                )
            )
            // 2. V3 written under "local" with seconds mtime -> queried with dateModified=0L + dateTakenMs (FullScanner.toMediaItem)
            assertTrue(
                ThumbPyrStore.writePyramidToDir(
                    root = v3Root,
                    mediaKey = "v3:local:601:1730000601",
                    entries = listOf(256 to ByteArray(512) { 2 })
                )
            )
            // 3. V3 written under "local" with dateModified=0L -> queried with real seconds mtime
            assertTrue(
                ThumbPyrStore.writePyramidToDir(
                    root = v3Root,
                    mediaKey = "v3:local:602:0",
                    entries = listOf(256 to ByteArray(512) { 3 })
                )
            )

            val v3Idx = ThumbPyrStore.buildV3KeyIndexFromDir(v3Root)
            assertEquals(3, v3Idx.size)

            assertTrue(
                "external_primary must match legacy external .pyr",
                ThumbPyrStore.existsWithAliasesInDir(v3Root, "external_primary", 501L, 1730000501L, v3Index = v3Idx)
            )
            assertTrue(
                "blank volume must match legacy external .pyr",
                ThumbPyrStore.existsWithAliasesInDir(v3Root, "", 501L, 1730000501L, v3Index = v3Idx)
            )
            assertTrue(
                "local item with dateModified=0L must match seconds-based .pyr via dateTakenMs",
                ThumbPyrStore.existsWithAliasesInDir(
                    root = v3Root,
                    volume = "local",
                    id = 601L,
                    dateModified = 0L,
                    dateTakenMs = 1730000601_000L,
                    v3Index = v3Idx
                )
            )
            assertTrue(
                "local item with real seconds mtime must match legacy dateModified=0L .pyr",
                ThumbPyrStore.existsWithAliasesInDir(
                    root = v3Root,
                    volume = "local",
                    id = 602L,
                    dateModified = 1730000602L,
                    dateTakenMs = 1730000602_000L,
                    v3Index = v3Idx
                )
            )

            // 4. V2 spans both primary noBackupFilesDir/thumbs_v2 and unmerged legacy cacheDir/thumbs_v2
            val priStem = ThumbPyrStore.sha256Hex64("th:v2:external:701:1730000701:384")
            File(v2Primary, "$priStem.1").writeBytes(ByteArray(256) { 7 })
            val legStem = ThumbPyrStore.sha256Hex64("th:v2:external_primary:702:1730000702:192")
            File(v2Legacy, "$legStem.1").writeBytes(ByteArray(256) { 8 })
            val locSecStem = ThumbPyrStore.sha256Hex64("th:v2:local:703:1730000703:256")
            File(v2Legacy, "$locSecStem.1").writeBytes(ByteArray(256) { 9 })

            val v2Idx = ThumbPyrStore.buildV2KeyIndexFromDirs(listOf(v2Primary, v2Legacy))
            assertEquals(3, v2Idx.size)
            assertFalse(v2Idx.needsDiskFallback)
            assertTrue(v2Idx.containsAnyTierForMedia("external_primary", 701L, 1730000701L))
            assertTrue(v2Idx.containsAnyTierForMedia("external", 702L, 1730000702L))
            assertTrue(
                v2Idx.containsAnyTierForMedia(
                    volume = "local",
                    id = 703L,
                    dateModified = 0L,
                    dateTakenMs = 1730000703_000L
                )
            )
        } finally {
            v3Root.deleteRecursively()
            v2Primary.deleteRecursively()
            v2Legacy.deleteRecursively()
        }
    }

    @Test
    fun isOpaqueMediaFormat_routesOpaqueFormatsToFastJpegAndPreservesAlphaFormats() {
        // Strictly opaque formats -> fast JPEG
        assertTrue(ThumbnailFetcher.isOpaqueMediaFormat(isVideo = true, mime = "video/mp4", nameOrExt = "clip.mp4"))
        assertTrue(ThumbnailFetcher.isOpaqueMediaFormat(isVideo = false, mime = "image/jpeg", nameOrExt = "IMG_001.JPG"))
        assertTrue(ThumbnailFetcher.isOpaqueMediaFormat(isVideo = false, mime = "image/heic", nameOrExt = "IMG_002.HEIC"))
        assertTrue(ThumbnailFetcher.isOpaqueMediaFormat(isVideo = false, mime = "image/x-adobe-dng", nameOrExt = "RAW_01.DNG"))
        assertTrue(ThumbnailFetcher.isOpaqueMediaFormat(isVideo = false, mime = "", nameOrExt = "photo.jpeg"))
        assertTrue(ThumbnailFetcher.isOpaqueMediaFormat(isVideo = false, mime = "", nameOrExt = "frame.bmp"))

        // Formats that can carry alpha -> must preserve hasAlpha() check
        assertFalse(ThumbnailFetcher.isOpaqueMediaFormat(isVideo = false, mime = "image/png", nameOrExt = "icon.png"))
        assertFalse(ThumbnailFetcher.isOpaqueMediaFormat(isVideo = false, mime = "image/webp", nameOrExt = "sticker.webp"))
        assertFalse(ThumbnailFetcher.isOpaqueMediaFormat(isVideo = false, mime = "image/avif", nameOrExt = "hero.avif"))
        assertFalse(ThumbnailFetcher.isOpaqueMediaFormat(isVideo = false, mime = "image/jxl", nameOrExt = "art.jxl"))
        assertFalse(ThumbnailFetcher.isOpaqueMediaFormat(isVideo = false, mime = "image/svg+xml", nameOrExt = "logo.svg"))
        assertFalse(ThumbnailFetcher.isOpaqueMediaFormat(isVideo = false, mime = "image/gif", nameOrExt = "anim.gif"))
        assertFalse(ThumbnailFetcher.isOpaqueMediaFormat(isVideo = false, mime = "", nameOrExt = "unknown"))
    }

    @Test
    fun prebuild240Policy_unlocksMultiCoreThroughputAndRemovesBackgroundThrottling() {
        // Worker scaling: full multi-core saturation on modern devices, OOM-safe on low-RAM
        assertEquals(1, DevicePerfTier.prebuildWorkerCount(cores = 1, isLowRam = true))
        assertEquals(2, DevicePerfTier.prebuildWorkerCount(cores = 4, isLowRam = true))
        assertEquals(2, DevicePerfTier.prebuildWorkerCount(cores = 8, isLowRam = true))
        assertEquals(4, DevicePerfTier.prebuildWorkerCount(cores = 4, isLowRam = false))
        assertEquals(6, DevicePerfTier.prebuildWorkerCount(cores = 6, isLowRam = false))
        assertEquals(8, DevicePerfTier.prebuildWorkerCount(cores = 8, isLowRam = false))
        assertEquals(8, DevicePerfTier.prebuildWorkerCount(cores = 16, isLowRam = false))

        // Verify ThumbPrebuilder 2.4.0 foreground execution contracts
        val prebuilderSrc = resolveSourceFile("src/main/java/com/agallary/util/ThumbPrebuilder.kt").readText()
        assertTrue(
            "Prebuild workers must run at THREAD_PRIORITY_DEFAULT (foreground cpuset, not background little-core cgroup)",
            prebuilderSrc.contains("Process.setThreadPriority(Process.THREAD_PRIORITY_DEFAULT)")
        )
        assertFalse(
            "Prebuild workers must NOT pin to THREAD_PRIORITY_BACKGROUND",
            prebuilderSrc.contains("Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND)")
        )
        assertFalse(
            "Foreground one-click prebuild must NOT throttle workers via 55% PrebuildCpuPacer sleep loop",
            prebuilderSrc.contains("PrebuildCpuPacer()")
        )
        assertTrue(
            "Prebuilder must drain browsing DiskIo writes before skip checks",
            prebuilderSrc.contains("ThumbnailFetcher.awaitDiskWrites(")
        )
        assertTrue(
            "Prebuilder must log first-5 miss samples for emulator/real-device verification",
            prebuilderSrc.contains("miss-sample#")
        )

        // Verify Thumbnails.kt DiskIo leak fix & concurrency restoration
        val thumbSrc = resolveSourceFile("src/main/java/com/agallary/util/Thumbnails.kt").readText()
        assertFalse(
            "DiskIo must NOT use raw DiscardOldestPolicy() which leaks inFlight keys forever",
            thumbSrc.contains("ThreadPoolExecutor.DiscardOldestPolicy()")
        )
        assertTrue(
            "DiskIo queue capacity must be expanded to >= 2048",
            thumbSrc.contains("ArrayBlockingQueue(2048)")
        )
        assertTrue(
            "prebuildVideoSem must restore (cores / 2).coerceIn(3, 6) multi-core video concurrency",
            thumbSrc.contains("(Runtime.getRuntime().availableProcessors() / 2).coerceIn(3, 6)")
        )
    }
}
