package com.agallary

import com.agallary.av.data.CachedImage
import com.agallary.av.data.InFlightCoalescer
import com.agallary.data.FullScanner
import com.agallary.decode.AvifItemExtractor
import com.agallary.decode.TiledRegionDecoder
import com.agallary.format.ImageFormat
import com.agallary.meta.MetaExtractor
import com.agallary.model.DecodeOutcome
import com.agallary.model.DecodeStrategy
import com.agallary.util.ActiveLoadCoordinator
import com.agallary.util.DevicePerfTier
import com.agallary.util.TileExecutorPool
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.atomic.AtomicInteger

class M5PerformanceTest {

    @Test
    fun `isExcludedLexical handles exact boundaries, subtrees, and sdcard aliases without canonical IO`() {
        val extRoot = "/storage/emulated/0"
        val normalized = setOf(
            "/storage/emulated/0/Pictures/Secret",
            "/sdcard/Pictures/Secret",
            "/storage/emulated/0/Download/Tmp"
        )

        assertTrue(FullScanner.isExcludedLexical("/storage/emulated/0/Pictures/Secret", normalized, extRoot))
        assertTrue(FullScanner.isExcludedLexical("/storage/emulated/0/Pictures/Secret/", normalized, extRoot))
        assertTrue(FullScanner.isExcludedLexical("/storage/emulated/0/Pictures/Secret/nested/a.jpg", normalized, extRoot))
        assertTrue(FullScanner.isExcludedLexical("/sdcard/Pictures/Secret/nested/a.jpg", normalized, extRoot))

        // Must NOT match prefix collisions like Secret2 or TmpBackup
        assertFalse(FullScanner.isExcludedLexical("/storage/emulated/0/Pictures/Secret2", normalized, extRoot))
        assertFalse(FullScanner.isExcludedLexical("/storage/emulated/0/Pictures/Secret2/a.jpg", normalized, extRoot))
        assertFalse(FullScanner.isExcludedLexical("/storage/emulated/0/Download/TmpBackup/a.jpg", normalized, extRoot))
        assertFalse(FullScanner.isExcludedLexical("/storage/emulated/0/DCIM/Camera/IMG_001.jpg", normalized, extRoot))
        assertFalse(FullScanner.isExcludedLexical("/storage/emulated/0/DCIM", emptySet(), extRoot))
    }

    @Test
    fun `ActiveLoadCoordinator tracks scrolling and viewer decode cleanly without underflow`() {
        ActiveLoadCoordinator.resetForTest()
        assertFalse(ActiveLoadCoordinator.shouldYield())

        // Guard against stray end calls below zero
        ActiveLoadCoordinator.endScrolling()
        ActiveLoadCoordinator.endViewerDecode()
        assertFalse(ActiveLoadCoordinator.shouldYield())

        ActiveLoadCoordinator.beginScrolling()
        assertTrue(ActiveLoadCoordinator.isScrolling())
        assertTrue(ActiveLoadCoordinator.shouldYield())

        ActiveLoadCoordinator.beginViewerDecode()
        assertTrue(ActiveLoadCoordinator.isViewerDecoding())
        ActiveLoadCoordinator.endScrolling()
        assertFalse(ActiveLoadCoordinator.isScrolling())
        assertTrue(ActiveLoadCoordinator.shouldYield())

        ActiveLoadCoordinator.endViewerDecode()
        assertFalse(ActiveLoadCoordinator.isViewerDecoding())
        assertFalse(ActiveLoadCoordinator.shouldYield())
    }

    @Test
    fun `DevicePerfTier classifies low-RAM and low-core devices accurately`() {
        // 2534552 kB AVD (~2.42 GiB), 2 cores
        val avdMemBytes = 2534552L * 1024L
        assertTrue(DevicePerfTier.isLowRamMetrics(avdMemBytes, memoryClassMb = 256, isLowRamFlag = false))
        assertTrue(DevicePerfTier.isLowPerfHazeMetrics(avdMemBytes, cores = 2, isLowRamFlag = false))

        // Mid/high flagship: 8 GiB, 8 cores
        val flagshipMem = 8L * 1024L * 1024L * 1024L
        assertFalse(DevicePerfTier.isLowRamMetrics(flagshipMem, memoryClassMb = 512, isLowRamFlag = false))
        assertFalse(DevicePerfTier.isLowPerfHazeMetrics(flagshipMem, cores = 8, isLowRamFlag = false))

        // Low-core 4 GiB device still benefits from active-scroll-only Haze throttling
        val midMem = 4L * 1024L * 1024L * 1024L
        assertFalse(DevicePerfTier.isLowRamMetrics(midMem, memoryClassMb = 384, isLowRamFlag = false))
        assertTrue(DevicePerfTier.isLowPerfHazeMetrics(midMem, cores = 4, isLowRamFlag = false))
    }

    @Test
    fun `AvifItemExtractor clampBoxCount protects against malformed or unsigned giant counts`() {
        assertEquals(0, AvifItemExtractor.clampBoxCount(100, remainingBytes = 0, minEntryBytes = 8))
        assertEquals(0, AvifItemExtractor.clampBoxCount(100, remainingBytes = -5, minEntryBytes = 8))
        assertEquals(12, AvifItemExtractor.clampBoxCount(12, remainingBytes = 1000, minEntryBytes = 8))
        // Unsigned negative signed Int (-1 = 0xFFFFFFFF) must clamp to remaining/minEntryBytes <= hardCap
        assertEquals(125, AvifItemExtractor.clampBoxCount(-1, remainingBytes = 1000, minEntryBytes = 8, hardCap = 4096))
        assertEquals(4096, AvifItemExtractor.clampBoxCount(Int.MAX_VALUE, remainingBytes = 1_000_000, minEntryBytes = 8, hardCap = 4096))
    }

    @Test
    fun `InFlightCoalescer deduplicates concurrent requests for identical key`() = runBlocking {
        val backing = java.util.concurrent.ConcurrentHashMap<String, CachedImage>()
        val coalescer = InFlightCoalescer<String, CachedImage>()
        val calls = AtomicInteger(0)
        val key = "content://media/external/images/media/42|AUTO|true|false"

        val deferreds = List(4) {
            async {
                coalescer.getOrLoad(
                    key = key,
                    readCache = { backing[it] },
                    writeCache = { k, v -> backing[k] = v }
                ) {
                    calls.incrementAndGet()
                    delay(40)
                    CachedImage(
                        name = "sample.jpg",
                        sizeBytes = 1024L,
                        outcome = DecodeOutcome(used = DecodeStrategy.HARDWARE_DIRECT, elapsedMs = 15L),
                        meta = null,
                        format = ImageFormat.JPEG
                    )
                }
            }
        }
        val results = deferreds.awaitAll()
        assertEquals("Concurrent callers must coalesce into one decode", 1, calls.get())
        results.forEach {
            assertNotNull(it)
            assertEquals("sample.jpg", it!!.name)
        }
        assertNotNull(backing[key])
    }

    @Test
    fun `TiledRegionDecoder preserves M1 tiling thresholds and scales cache for low-RAM`() {
        // M1 contract F1: > 24_000_000L || max(w, h) > 6000
        assertFalse(TiledRegionDecoder.needsTiling(6000, 4000)) // exactly 24MP & 6000px
        assertTrue(TiledRegionDecoder.needsTiling(6001, 4000))
        assertTrue(TiledRegionDecoder.needsTiling(8192, 6144)) // 50MP

        assertEquals(16 * 1024 * 1024, TiledRegionDecoder.recommendedCacheBytes(isLowRam = true))
        assertEquals(36 * 1024 * 1024, TiledRegionDecoder.recommendedCacheBytes(isLowRam = false))
    }

    @Test
    fun `TileExecutorPool bounds tile workers to 2 thread-affine slots`() {
        val s0 = TileExecutorPool.acquireSlot()
        val s1 = TileExecutorPool.acquireSlot()
        val s2 = TileExecutorPool.acquireSlot()
        val s3 = TileExecutorPool.acquireSlot()
        assertNotSame(s0, s1)
        assertSame(s0, s2)
        assertSame(s1, s3)
    }

    @Test
    fun `MetaExtractor collectPure preserves HDR metadata labels`() {
        val meta = MetaExtractor.collectPure(
            uriString = "file:///sdcard/Pictures/sample_hdr.heic",
            bytes = ByteArray(0),
            name = "sample_hdr.heic",
            sizeBytes = 1_500_000L,
            bitmapWidth = 4000,
            bitmapHeight = 3000,
            outputDepthLabel = "16 bit 浮点（支持 10/12bit 宽色深）",
            colorSpaceName = "Perceptual Quantizer Encoding",
            colorSpaceWideGamut = true,
            decodedBy = "硬件解码",
            knownFormat = ImageFormat.HEIF
        )
        val imageValues = meta.imageRows.associate { it.label to it.value }
        assertTrue(imageValues["输出格式"]?.contains("16 bit 浮点") == true)
        assertTrue(imageValues["色彩空间"]?.contains("Perceptual Quantizer Encoding") == true)
    }

    @Test
    fun `DevicePerfTier localVideoBufferProfile bounds Media3 buffers cleanly for low-RAM`() {
        val low = DevicePerfTier.localVideoBufferProfile(isLowRam = true)
        val std = DevicePerfTier.localVideoBufferProfile(isLowRam = false)
        assertTrue(low.bufferForPlaybackMs <= low.bufferForPlaybackAfterRebufferMs)
        assertTrue(low.bufferForPlaybackAfterRebufferMs <= low.minBufferMs)
        assertTrue(low.minBufferMs <= low.maxBufferMs)
        assertTrue(low.maxBufferMs < std.maxBufferMs)
        assertTrue(std.maxBufferMs <= 15_000)
    }
}
