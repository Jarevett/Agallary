package com.agallary.util

import android.app.ActivityManager
import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.ThreadFactory
import java.util.concurrent.atomic.AtomicInteger

/**
 * Coordinates foreground UX load (active grid scrolling / Viewer image decoding)
 * against background prebuilders and scanners so low-core / low-RAM devices stay fluid.
 */
object ActiveLoadCoordinator {
    private val scrollingCount = AtomicInteger(0)
    private val viewerDecodingCount = AtomicInteger(0)
    private val scrollIdleCounter = AtomicInteger(0)
    private val _scrollIdleEpoch = MutableStateFlow(0)
    /** Increments each time active scrolling settles back to idle; drives deferred uncached thumbnail recovery. */
    val scrollIdleEpoch: StateFlow<Int> = _scrollIdleEpoch.asStateFlow()
    private val scrollIdleListeners = CopyOnWriteArrayList<() -> Unit>()

    fun beginScrolling() {
        scrollingCount.incrementAndGet()
    }

    fun endScrolling() {
        while (true) {
            val cur = scrollingCount.get()
            if (cur <= 0) return
            if (scrollingCount.compareAndSet(cur, cur - 1)) {
                if (cur == 1) {
                    val next = scrollIdleCounter.incrementAndGet()
                    _scrollIdleEpoch.value = next
                    for (listener in scrollIdleListeners) {
                        runCatching { listener() }
                    }
                }
                return
            }
        }
    }

    fun addScrollIdleListener(listener: () -> Unit): () -> Unit {
        scrollIdleListeners.add(listener)
        return { scrollIdleListeners.remove(listener) }
    }

    fun beginViewerDecode() {
        viewerDecodingCount.incrementAndGet()
    }

    fun endViewerDecode() {
        while (true) {
            val cur = viewerDecodingCount.get()
            if (cur <= 0) return
            if (viewerDecodingCount.compareAndSet(cur, cur - 1)) return
        }
    }

    fun isScrolling(): Boolean = scrollingCount.get() > 0

    fun isViewerDecoding(): Boolean = viewerDecodingCount.get() > 0

    fun shouldYield(): Boolean = scrollingCount.get() > 0 || viewerDecodingCount.get() > 0

    fun resetForTest() {
        scrollingCount.set(0)
        viewerDecodingCount.set(0)
        scrollIdleCounter.set(0)
        _scrollIdleEpoch.value = 0
        scrollIdleListeners.clear()
    }
}

/**
 * Pure classification + cached Android device capability helper for adaptive scheduling,
 * Coil / tile cache sizing, and active-scroll-only Haze throttling (never degrading stationary quality).
 */
object DevicePerfTier {
    private const val LOW_RAM_TOTAL_BYTES = 2_684_354_560L // 2.5 GiB
    private const val LOW_RAM_CLASS_MB = 256
    private const val LOW_PERF_HAZE_TOTAL_BYTES = 3_221_225_472L // 3.0 GiB
    private const val LOW_PERF_HAZE_CORES = 4

    @Volatile
    private var cachedLowRam: Boolean? = null

    @Volatile
    private var cachedLowPerfHaze: Boolean? = null

    fun isLowRamMetrics(
        totalMemBytes: Long,
        memoryClassMb: Int,
        isLowRamFlag: Boolean
    ): Boolean {
        if (isLowRamFlag) return true
        if (totalMemBytes > 0L && totalMemBytes <= LOW_RAM_TOTAL_BYTES) return true
        if (memoryClassMb > 0 && memoryClassMb <= LOW_RAM_CLASS_MB) return true
        return false
    }

    fun isLowPerfHazeMetrics(
        totalMemBytes: Long,
        cores: Int,
        isLowRamFlag: Boolean
    ): Boolean {
        if (isLowRamFlag) return true
        if (cores in 1..LOW_PERF_HAZE_CORES) return true
        if (totalMemBytes > 0L && totalMemBytes <= LOW_PERF_HAZE_TOTAL_BYTES) return true
        return false
    }

    data class VideoBufferProfile(
        val minBufferMs: Int,
        val maxBufferMs: Int,
        val bufferForPlaybackMs: Int,
        val bufferForPlaybackAfterRebufferMs: Int
    )

    /**
     * Local video playback Media3 LoadControl buffer durations (lossless: identical decoded frames,
     * avoids 50s / ~131MB default streaming buffer overhead on low-RAM devices).
     */
    fun localVideoBufferProfile(isLowRam: Boolean): VideoBufferProfile = if (isLowRam) {
        VideoBufferProfile(
            minBufferMs = 2_500,
            maxBufferMs = 8_000,
            bufferForPlaybackMs = 500,
            bufferForPlaybackAfterRebufferMs = 1_000
        )
    } else {
        VideoBufferProfile(
            minBufferMs = 5_000,
            maxBufferMs = 15_000,
            bufferForPlaybackMs = 500,
            bufferForPlaybackAfterRebufferMs = 1_000
        )
    }

    fun cores(): Int = Runtime.getRuntime().availableProcessors().coerceAtLeast(1)

    /**
     * High-throughput worker concurrency for foreground user-initiated [ThumbPrebuilder]:
     * fully saturates multi-core ARM SoCs (`min(cores, 8)` / `6..8` on 6–12 core devices)
     * while capping low-RAM devices (<=2.5 GiB) at `1..2` workers to prevent OOM.
     */
    fun prebuildWorkerCount(cores: Int, isLowRam: Boolean): Int {
        val safeCores = cores.coerceAtLeast(1)
        if (isLowRam) return safeCores.coerceIn(1, 2)
        return when {
            safeCores <= 2 -> safeCores
            safeCores <= 4 -> safeCores
            else -> safeCores.coerceIn(6, 8)
        }
    }

    enum class TrimMemoryAction { KEEP, TRIM_HALF, CLEAR }

    /**
     * Pure classification of [android.content.ComponentCallbacks2] trim levels:
     * NOTE: `TRIM_MEMORY_RUNNING_CRITICAL` (15) < `TRIM_MEMORY_UI_HIDDEN` (20) < `TRIM_MEMORY_COMPLETE` (80).
     * Never use `level >= TRIM_MEMORY_RUNNING_CRITICAL`, or every screen-off (`TRIM_MEMORY_UI_HIDDEN = 20`)
     * wipes the entire Coil memory cache!
     */
    fun trimActionForMemoryLevel(level: Int): TrimMemoryAction = when {
        level == android.content.ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL ||
            level >= android.content.ComponentCallbacks2.TRIM_MEMORY_COMPLETE -> TrimMemoryAction.CLEAR
        level == android.content.ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW ||
            level >= android.content.ComponentCallbacks2.TRIM_MEMORY_MODERATE -> TrimMemoryAction.TRIM_HALF
        else -> TrimMemoryAction.KEEP
    }

    /**
     * Closed-loop CPU budget pacer for [ThumbPrebuilder]:
     * samples per-core CPU utilization and smoothly adjusts inter-item yield (0..30ms)
     * so prebuilding stays fast without pegging all big cores or causing thermal throttling.
     */
    class PrebuildCpuPacer(
        private val softCeilingPerCorePct: Double = 55.0,
        private val hardCeilingPerCorePct: Double = 70.0,
        private val resumePerCorePct: Double = 40.0,
        private val maxYieldMs: Long = 30L
    ) {
        @Volatile
        var currentYieldMs: Long = 0L
            private set

        fun onCpuSample(perCorePct: Double): Long {
            val cur = currentYieldMs
            val next = when {
                perCorePct.isNaN() || perCorePct < 0.0 -> cur
                perCorePct >= hardCeilingPerCorePct -> (cur + 8L).coerceAtMost(maxYieldMs)
                perCorePct > softCeilingPerCorePct -> (cur + 4L).coerceAtMost(maxYieldMs)
                perCorePct < resumePerCorePct -> (cur - 4L).coerceAtLeast(0L)
                else -> cur
            }
            currentYieldMs = next
            return next
        }

        fun reset() {
            currentYieldMs = 0L
        }
    }

    fun isLowRam(context: Context): Boolean {
        cachedLowRam?.let { return it }
        val am = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
        val mi = ActivityManager.MemoryInfo()
        val memOk = runCatching { am?.getMemoryInfo(mi); true }.getOrDefault(false)
        val totalMem = if (memOk) mi.totalMem else 0L
        val memClass = am?.memoryClass ?: 0
        val flag = am?.isLowRamDevice ?: false
        return isLowRamMetrics(totalMem, memClass, flag).also { cachedLowRam = it }
    }

    fun isLowPerfHaze(context: Context): Boolean {
        cachedLowPerfHaze?.let { return it }
        val am = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
        val mi = ActivityManager.MemoryInfo()
        val memOk = runCatching { am?.getMemoryInfo(mi); true }.getOrDefault(false)
        val totalMem = if (memOk) mi.totalMem else 0L
        val flag = am?.isLowRamDevice ?: false
        return isLowPerfHazeMetrics(totalMem, cores(), flag).also { cachedLowPerfHaze = it }
    }
}

/**
 * Bounded 2-slot thread-affine executor pool for TiledRegionDecoder & AvifTiledRegionDecoder.
 * Each decoder instance receives one dedicated single-thread executor slot so EGL / GlFrameReader
 * affinity is preserved while total tile-decoding threads across instances stay capped at 2.
 */
object TileExecutorPool {
    private val nextSlot = AtomicInteger(0)

    private val slot0: ExecutorService by lazy {
        Executors.newSingleThreadExecutor(NamedTileThreadFactory("TilePool-0"))
    }

    private val slot1: ExecutorService by lazy {
        Executors.newSingleThreadExecutor(NamedTileThreadFactory("TilePool-1"))
    }

    fun acquireSlot(): ExecutorService {
        val idx = nextSlot.getAndIncrement() and 1
        return if (idx == 0) slot0 else slot1
    }

    private class NamedTileThreadFactory(private val threadName: String) : ThreadFactory {
        override fun newThread(r: Runnable): Thread {
            return Thread(r, threadName).apply {
                isDaemon = true
                priority = Thread.NORM_PRIORITY - 1
            }
        }
    }
}
