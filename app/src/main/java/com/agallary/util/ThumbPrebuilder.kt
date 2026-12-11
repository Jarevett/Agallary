package com.agallary.util

import android.content.ContentProviderClient
import android.content.ContentResolver
import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageDecoder
import android.graphics.Matrix
import android.graphics.Point
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.CancellationSignal
import android.os.DeadObjectException
import android.os.Environment
import android.os.OperationCanceledException
import android.os.Process
import android.os.RemoteException
import android.os.SystemClock
import android.provider.MediaStore
import android.system.Os
import android.system.OsConstants
import android.util.Size
import androidx.exifinterface.media.ExifInterface
import coil3.BitmapImage
import coil3.Extras
import coil3.ImageLoader
import coil3.asImage
import coil3.decode.DataSource
import coil3.disk.DiskCache
import coil3.fetch.FetchResult
import coil3.fetch.Fetcher
import coil3.fetch.ImageFetchResult
import coil3.imageLoader
import coil3.memory.MemoryCache
import coil3.request.CachePolicy
import coil3.request.ImageRequest
import coil3.request.Options
import coil3.request.SuccessResult
import coil3.size.Precision
import coil3.size.pxOrElse
import coil3.toAndroidUri
import com.agallary.BuildConfig
import com.agallary.data.MediaItem
import com.agallary.data.thumbUri
import com.agallary.decode.AvifItemExtractor
import com.agallary.decode.AvifProbe
import com.agallary.decode.AvifTiledRegionDecoder
import com.agallary.decode.DeviceCapabilities
import com.agallary.decode.GlFrameReader
import com.agallary.decode.HeicDecoder
import com.agallary.decode.NativeSelfTest
import com.agallary.decode.RawDecoder
import com.agallary.decode.SoftwareDecoders
import com.agallary.decode.SystemDecoder
import com.agallary.decode.TiffDecoder
import com.agallary.format.FormatSniffer
import com.agallary.format.ImageFormat
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.InternalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import java.io.BufferedOutputStream
import java.io.BufferedWriter
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.FileWriter
import java.io.InputStream
import java.io.OutputStream
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.security.MessageDigest
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.Semaphore as JSemaphore
import java.util.concurrent.SynchronousQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import java.util.concurrent.locks.ReentrantLock
import kotlin.coroutines.coroutineContext
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.roundToInt



/** 一键预生成全尺寸缩略图的实时进度状态（R6-3 / v1.5.6 严格完成态语义） */
@androidx.compose.runtime.Immutable
data class ThumbPrebuildState(
    val running: Boolean = false,
    val total: Int = 0,
    val processed: Int = 0,
    val generated: Int = 0,
    val skipped: Int = 0,
    val failed: Int = 0,
    val startedAtMs: Long = 0L,
    val finished: Boolean = false,
    val cancelled: Boolean = false,
    val aborted: Boolean = false,
    val errorMessage: String? = null,
    val itemsPerSec: Float = 0f,
    val etaSeconds: Long = -1L
) {
    val progress: Float
        get() = if (total <= 0) 0f else (processed.toFloat() / total).coerceIn(0f, 1f)
}

/**
 * 多核一键金字塔预生成全部缩略图引擎（R6-3 / v1.5.4 防挂起 / v1.5.5 无锁金字塔 / v1.5.6 永不耗尽 worker 加固）：
 *
 * 1. **进程内零 MediaProvider 跨进程 IPC 多核直解**：
 *    - 常规静态图（JPEG/PNG/WebP/BMP，含 200MP JPEG）跳过 `SystemThumbs` Binder 序列化锁，
 *      直走本地 `File(path)` / 单次 `ParcelFileDescriptor` + `BitmapFactory`（libjpeg-turbo NEON SIMD IDCT）；
 *    - HEIC/HEIF 优先进程内 `ImageDecoder`；AVIF 走 `AvifTiledRegionDecoder` / `AvifLargeLock` 安全通道。
 * 2. **100% 无锁并行落盘（`ThumbPyrStore` `thumbs_v3/<hh>/<hash>.pyr`）**：
 *    - 彻底绕开 Coil `DiskLruCache` 单全局 `synchronized` 锁 + 每张图 12 次重命名/journal flush 瓶颈；
 *    - 满开 `computeWorkers = cores.coerceIn(4, 10)`，显式 `Process.THREAD_PRIORITY_DEFAULT`（nice 0），
 *      计算线程本地完成 6 档金字塔缩放与压缩后，1 次 `write()` + 1 次原子 `renameTo(.pyr)` 直落 256 分桶目录；
 *    - 查重跳过仅 1 次无锁 `stat()`（`pyrFile.exists()`），二次重开跳过破万张/秒。
 * 3. **可回收滞留计数 + 自适应超时看门狗 + 严格 `finished` 语义**：
 *    - 区分「当前仍在原生调用中未返回的滞留线程数 `stuckThreads`」与「历史累计超时次数」：
 *      慢线程稍后返回时在 `finally` 立即 `stuckThreads.decrementAndGet()` 归还名额，彻底杜绝大库因累计超时耗尽 worker；
 *    - 自适应单文件超时：普通图 `10s`，视频 / AVIF / RAW / TIFF / JXL / >24MP 超大图 `20s`；
 *    - 仅当 `processed >= total` 且未被取消时才置 `finished = true`；极端情况提前中止时置 `aborted = true` 并附原因。
 */
class ThumbPrebuilder(private val context: Context) {

    private val appContext = context.applicationContext
    private val _state = MutableStateFlow(ThumbPrebuildState())
    val state: StateFlow<ThumbPrebuildState> = _state.asStateFlow()

    private val stateLock = Any()
    private val runSeq = AtomicLong(0L)

    @Volatile
    private var activeJob: Job? = null

    @Volatile
    private var latestDiag: PrebuildDiagSession? = null

    private data class PrebuildPrep(
        val v3Index: ThumbPyrStore.V3KeyIndex,
        val v2Index: ThumbPyrStore.V2KeyIndex,
        val availBytes: Long,
        val drainedMs: Long
    )

    private class InFlightItem(
        val item: MediaItem,
        val startMs: Long,
        val timeoutMs: Long,
        val signal: CancellationSignal,
        val stage: AtomicReference<String> = AtomicReference("init"),
        val trace: ThumbnailFetcher.DecodeTrace = ThumbnailFetcher.DecodeTrace(),
        val claimed: AtomicBoolean = AtomicBoolean(false)
    )

    private class WorkerSlot(
        val runId: Long,
        val workerId: Int,
        @Volatile var thread: Thread? = null,
        val current: AtomicReference<InFlightItem?> = AtomicReference(null),
        val abandoned: AtomicBoolean = AtomicBoolean(false)
    )

    private val activeSlots = ConcurrentHashMap.newKeySet<WorkerSlot>()

    private val computeWorkerCount: Int by lazy {
        DevicePerfTier.prebuildWorkerCount(
            cores = DevicePerfTier.cores(),
            isLowRam = DevicePerfTier.isLowRam(appContext)
        )
    }
    private val computeThreadSeq = AtomicInteger(0)

    /** 线程局部复用零拷贝压缩缓冲：单张图所有档位连续写入同一缓冲，零 `toByteArray()` 堆分配 */
    private val threadLocalBaos = ThreadLocal.withInitial { ExposedByteArrayOutputStream(96 * 1024) }
    private val tlTierIds = ThreadLocal.withInitial { IntArray(6) }
    private val tlTierOffs = ThreadLocal.withInitial { IntArray(6) }
    private val tlTierLens = ThreadLocal.withInitial { IntArray(6) }

    /**
     * 前台全量金字塔预生成多核守护线程池（2.4.0 满核性能释放）：
     * 非低内存设备开 `min(cores, 8)`（6–8 路）并运行在 `Thread.NORM_PRIORITY` + `Process.THREAD_PRIORITY_DEFAULT`（前台 cpuset），
     * 充分调动大核/中核/小核吞吐；低内存设备（<=2.5GB）限制 1–2 路防 OOM；滚动/看图时自动通过 `ActiveLoadCoordinator` 让步。
     */
    private val computePool: ThreadPoolExecutor by lazy {
        ThreadPoolExecutor(
            computeWorkerCount,
            computeWorkerCount + MAX_STUCK_THREADS + 8,
            15L, TimeUnit.SECONDS,
            SynchronousQueue(),
            { r ->
                Thread(r, "ThumbPrebuild-C${computeThreadSeq.incrementAndGet()}").apply {
                    isDaemon = true
                    priority = Thread.NORM_PRIORITY
                }
            },
            ThreadPoolExecutor.AbortPolicy()
        ).apply { allowCoreThreadTimeOut(true) }
    }

    fun start(scope: CoroutineScope, items: List<MediaItem>) {
        val work = items.filter { !it.isAudio && it.volume != "vault" }
        val started = SystemClock.elapsedRealtime()
        val myRunId: Long
        synchronized(stateLock) {
            if (_state.value.running) return
            myRunId = runSeq.incrementAndGet()
            if (work.isEmpty()) {
                _state.value = ThumbPrebuildState(
                    running = false,
                    total = 0,
                    processed = 0,
                    generated = 0,
                    skipped = 0,
                    failed = 0,
                    startedAtMs = started,
                    finished = true,
                    cancelled = false,
                    aborted = false,
                    errorMessage = null,
                    itemsPerSec = 0f,
                    etaSeconds = 0L
                )
                AppLog.i("[ThumbPrebuild] done total=0 (无可生成项)")
                return
            }
            _state.value = ThumbPrebuildState(
                running = true,
                total = work.size,
                processed = 0,
                generated = 0,
                skipped = 0,
                failed = 0,
                startedAtMs = started,
                finished = false,
                cancelled = false,
                aborted = false,
                errorMessage = null,
                itemsPerSec = 0f,
                etaSeconds = -1L
            )
        }

        val computeWorkers = computeWorkerCount
        val total = work.size
        AppLog.i(
            "[ThumbPrebuild] start run=$myRunId total=$total computeWorkers=$computeWorkers " +
                "store=thumbs_v3(lockfree) priority=DEFAULT timeoutMs=${ITEM_TIMEOUT_NORMAL_MS}/${ITEM_TIMEOUT_HEAVY_MS} " +
                "maxStuck=$MAX_STUCK_THREADS tiers=${PYRAMID_TIERS.joinToString("/")}"
        )

        val cursor = AtomicInteger(0)
        val processedCount = AtomicInteger(0)
        val generatedCount = AtomicInteger(0)
        val skippedCount = AtomicInteger(0)
        val skipPyrCount = AtomicInteger(0)
        val skipV2Count = AtomicInteger(0)
        val skipMemCount = AtomicInteger(0)
        val missSampleLogged = AtomicInteger(0)
        val failedCount = AtomicInteger(0)
        val timeoutCount = AtomicInteger(0)
        val stuckThreads = AtomicInteger(0)
        val abortReasonRef = AtomicReference<String?>(null)
        val lastEmitMs = AtomicLong(started)
        val lastLoggedMilestone = AtomicInteger(0)
        val logged100 = AtomicBoolean(false)

        // 近 2.5 秒实时滑动窗口速度采样环（最多 32 个采样点，覆盖约 2.5–3.0s 窗口 + 轻度 EMA 平滑）
        val speedLock = Any()
        val winCap = 32
        val winTimes = LongArray(winCap)
        val winDone = IntArray(winCap)
        var winHead = 0
        var winSize = 1
        winTimes[0] = started
        winDone[0] = 0
        var smoothedLiveSpeed = 0f

        fun computeLiveSpeed(now: Long, done: Int): Float = synchronized(speedLock) {
            val lastIdx = (winHead + winSize - 1) % winCap
            // 若距上次采样 >= 120ms（或处理数前进且样本不足），追加新采样点
            if (now - winTimes[lastIdx] >= 120L) {
                if (winSize < winCap) {
                    val idx = (winHead + winSize) % winCap
                    winTimes[idx] = now
                    winDone[idx] = done
                    winSize++
                } else {
                    winTimes[winHead] = now
                    winDone[winHead] = done
                    winHead = (winHead + 1) % winCap
                }
            }
            // 找到窗口起点（覆盖约 2.5 秒）的最接近采样点
            val windowTarget = now - LIVE_SPEED_WINDOW_MS
            var baseIdx = winHead
            for (k in 0 until winSize - 1) {
                val nextIdx = (winHead + k + 1) % winCap
                if (winTimes[nextIdx] <= windowTarget) {
                    baseIdx = nextIdx
                } else {
                    break
                }
            }
            val dtMs = (now - winTimes[baseIdx]).coerceAtLeast(100L)
            val dCount = (done - winDone[baseIdx]).coerceAtLeast(0)
            val rawLive = dCount * 1000f / dtMs
            val live = if (smoothedLiveSpeed <= 0f || (now - started) < 800L) {
                rawLive
            } else {
                0.65f * rawLive + 0.35f * smoothedLiveSpeed
            }
            smoothedLiveSpeed = live
            live
        }

        fun maybeEmit(done: Int, force: Boolean = false) {
            if (runSeq.get() != myRunId) return
            val now = SystemClock.elapsedRealtime()
            val prev = lastEmitMs.get()
            val hit100 = done >= 100 && logged100.compareAndSet(false, true)
            val milestone = done / 500
            val hitMilestone = milestone > 0 && lastLoggedMilestone.compareAndSet(milestone - 1, milestone)
            val shouldEmitUi = force || hit100 || hitMilestone ||
                done <= 5 || done >= total || (now - prev) >= 150L
            if (!shouldEmitUi) return
            if (!force && !hit100 && !hitMilestone && !lastEmitMs.compareAndSet(prev, now)) return
            if (force || hit100 || hitMilestone) lastEmitMs.set(now)

            val elapsedSec = ((now - started).coerceAtLeast(1L)) / 1000f
            val avgSpeed = done / elapsedSec
            val liveSpeed = computeLiveSpeed(now, done)
            if (hit100 || hitMilestone) {
                AppLog.i(
                    "[ThumbPrebuild] progress $done/$total generated=${generatedCount.get()} " +
                        "skipped=${skippedCount.get()} failed=${failedCount.get()} " +
                        "timeouts=${timeoutCount.get()} stuck=${stuckThreads.get()} " +
                        "liveSpeed=${"%.1f".format(liveSpeed)}/s avgSpeed=${"%.1f".format(avgSpeed)}/s"
                )
            }
            val remain = (total - done).coerceAtLeast(0)
            val eta = if (liveSpeed > 0.1f) (remain / liveSpeed).toLong() else -1L
            synchronized(stateLock) {
                if (runSeq.get() != myRunId) return
                _state.value = ThumbPrebuildState(
                    running = true,
                    total = total,
                    processed = done,
                    generated = generatedCount.get(),
                    skipped = skippedCount.get(),
                    failed = failedCount.get(),
                    startedAtMs = started,
                    finished = false,
                    cancelled = false,
                    aborted = false,
                    errorMessage = null,
                    itemsPerSec = liveSpeed,
                    etaSeconds = eta
                )
            }
        }

        val job = scope.launch(Dispatchers.Default) {
            val loader = appContext.imageLoader
            var wasCancelled = false
            var watchdogJob: Job? = null
            // 始终启用诊断日志（正式包 BuildConfig.LOG_DEFAULT=false 下也自动记录到 filesDir/log/prebuild_diag.log）
            val diag = withContext(Dispatchers.IO) {
                PrebuildDiagSession.open(
                    file = diagLogFile(),
                    runId = myRunId,
                    computeWorkers = computeWorkers,
                    work = work,
                    startedAtMs = started
                )
            }
            latestDiag = diag
            val runtimeHints = ThumbnailFetcher.PrebuildRuntimeHints { msg ->
                diag.recordModeEvent(msg)
                AppLog.i("[ThumbPrebuild] MODE $msg")
            }
            val lowDiskAbort = AtomicBoolean(false)
            fun triggerLowDiskAbort(availBytes: Long) {
                if (lowDiskAbort.compareAndSet(false, true)) {
                    val availMb = (availBytes.coerceAtLeast(0L)) / (1024L * 1024L)
                    val msg = "设备剩余存储空间不足（剩余 ${availMb}MB，需保留至少 512MB 安全空间），已保留已生成的 ${generatedCount.get()} 张缩略图"
                    abortReasonRef.compareAndSet(null, msg)
                    cursor.set(total)
                    AppLog.w("[ThumbPrebuild] $msg")
                }
            }
            ThumbPyrStore.beginPrebuildSession()
            try {
                if (!ThumbnailFetcher.diskEnabled) {
                    AppLog.w("[ThumbPrebuild] 磁盘缓存未启用，无法预生成")
                    abortReasonRef.compareAndSet(null, "磁盘缓存未启用")
                } else {
                    // 先排空浏览路径在途异步写盘，再预建 256 分桶 + 无锁扫描 thumbs_v3 / thumbs_v2 索引 + 校验剩余磁盘安全空间
                    val (v3KeyIndex, v2KeyIndex, startAvailBytes, drainedMs) = withContext(Dispatchers.IO) {
                        val drained = ThumbnailFetcher.awaitDiskWrites(2_500L)
                        ThumbPyrStore.ensureAllShards(appContext)
                        val v3Idx = ThumbPyrStore.buildV3KeyIndex(appContext)
                        val v2Idx = ThumbPyrStore.buildV2KeyIndex(appContext)
                        val avail = ThumbPyrStore.availableDiskBytes(appContext)
                        PrebuildPrep(v3Idx, v2Idx, avail, drained)
                    }
                    AppLog.i(
                        "[ThumbPrebuild] init run=$myRunId total=$total workers=$computeWorkers priority=DEFAULT " +
                            "v3Dir=${ThumbPyrStore.rootDir(appContext).path} existingV3=${v3KeyIndex.size} " +
                            "v2Index=${v2KeyIndex.size}(fallback=${v2KeyIndex.needsDiskFallback}) " +
                            "diskIoDrained=${drainedMs}ms pendingAfter=${ThumbnailFetcher.pendingDiskWriteCount()} " +
                            "availMB=${startAvailBytes / 1024 / 1024}"
                    )
                    if (runSeq.get() != myRunId) return@launch
                    if (startAvailBytes in 0L until ThumbPyrStore.PREBUILD_MIN_FREE_BYTES) {
                        triggerLowDiskAbort(startAvailBytes)
                    } else {
                    val sharedOptions = Options(appContext)

                    // 1. 启动前台全速多核工作线程（THREAD_PRIORITY_DEFAULT 进入前台/大核 cpuset，无人工 55% CPU 限速，计算+压缩+单文件原子落盘 100% 无锁）
                    val activeCompute = AtomicInteger(computeWorkers)
                    val computeAllDone = CompletableDeferred<Unit>()
                    val workerIdSeq = AtomicInteger(0)

                    fun spawnComputeWorker(workerId: Int): Boolean {
                        val slot = WorkerSlot(myRunId, workerId)
                        activeSlots.add(slot)
                        return try {
                            computePool.execute {
                                runCatching { Process.setThreadPriority(Process.THREAD_PRIORITY_DEFAULT) }
                                slot.thread = Thread.currentThread()
                                var abandonedByWatchdog = false
                                try {
                                    while (runSeq.get() == myRunId && !slot.abandoned.get() && !lowDiskAbort.get()) {
                                        while (runSeq.get() == myRunId && !slot.abandoned.get() && !lowDiskAbort.get() && ActiveLoadCoordinator.shouldYield()) {
                                            try {
                                                Thread.sleep(40L)
                                            } catch (_: InterruptedException) {
                                                Thread.interrupted()
                                                break
                                            }
                                        }
                                        if (runSeq.get() != myRunId || slot.abandoned.get() || lowDiskAbort.get()) break
                                        val idx = cursor.getAndIncrement()
                                        if (idx >= total) break
                                        val item = work[idx]
                                        val itemStart = SystemClock.elapsedRealtime()
                                        val itemTimeout = timeoutMsFor(item)
                                        val inflight = InFlightItem(item, itemStart, itemTimeout, CancellationSignal())
                                        slot.current.set(inflight)
                                        val metrics = ItemMetrics()
                                        val outcome = try {
                                            processItemToPyrStore(
                                                myRunId = myRunId,
                                                loader = loader,
                                                sharedOptions = sharedOptions,
                                                v3KeyIndex = v3KeyIndex,
                                                v2KeyIndex = v2KeyIndex,
                                                skipPyrCount = skipPyrCount,
                                                skipV2Count = skipV2Count,
                                                skipMemCount = skipMemCount,
                                                missSampleLogged = missSampleLogged,
                                                item = item,
                                                signal = inflight.signal,
                                                stage = inflight.stage,
                                                trace = inflight.trace,
                                                hints = runtimeHints,
                                                metrics = metrics
                                            )
                                        } catch (t: Throwable) {
                                            val took = SystemClock.elapsedRealtime() - itemStart
                                            if (runSeq.get() == myRunId && !inflight.signal.isCanceled && !slot.abandoned.get()) {
                                                AppLog.w(
                                                    "[ThumbPrebuild] fail ${took}ms stage=${inflight.stage.get()} " +
                                                        "err=${t.javaClass.simpleName}:${t.message} " +
                                                        "file=${item.name} mime=${item.mime} size=${item.sizeBytes} " +
                                                        "dim=${item.width}x${item.height} uri=${item.uri}"
                                                )
                                            }
                                            Outcome.FAILED
                                        } finally {
                                            // 清除中断位，避免单次可恢复中断污染下一次循环或复用线程
                                            Thread.interrupted()
                                        }
                                        // 原子认领结果：若已被共享看门狗判超时认领，本线程立即安全退场并归还滞留计数
                                        if (!inflight.claimed.compareAndSet(false, true)) {
                                            abandonedByWatchdog = true
                                            break
                                        }
                                        slot.current.compareAndSet(inflight, null)
                                        if (runSeq.get() != myRunId) break
                                        // 仅本轮已被取消才退循环；若本轮仍在运行却误返回 CANCELLED，记为失败并保活当前 worker
                                        if (outcome == Outcome.NO_SPACE) {
                                            triggerLowDiskAbort(ThumbPyrStore.availableDiskBytes(appContext))
                                            failedCount.incrementAndGet()
                                            maybeEmit(processedCount.get(), force = true)
                                            break
                                        }
                                        val effectiveOutcome = if (outcome == Outcome.CANCELLED) Outcome.FAILED else outcome
                                        val took = SystemClock.elapsedRealtime() - itemStart
                                        val finalStage = inflight.trace.finalStage.ifBlank { inflight.stage.get() }
                                        diag.recordItem(
                                            item = item,
                                            outcome = effectiveOutcome,
                                            stage = finalStage,
                                            localFileHit = inflight.trace.localFileHit,
                                            lockWaitMs = inflight.trace.lockWaitMs,
                                            decodeMs = metrics.decodeMs,
                                            pyrMs = metrics.pyrMs,
                                            writeMs = metrics.writeMs,
                                            totalMs = took,
                                            isTimeout = false,
                                            sub = inflight.trace.formatSub()
                                        )
                                        if (took >= SLOW_ITEM_MS) {
                                            AppLog.w(
                                                "[ThumbPrebuild] slow ${took}ms outcome=$effectiveOutcome stage=$finalStage " +
                                                    "file=${item.name} mime=${item.mime} size=${item.sizeBytes} " +
                                                    "dim=${item.width}x${item.height} uri=${item.uri}"
                                            )
                                        }
                                        when (effectiveOutcome) {
                                            Outcome.GENERATED -> generatedCount.incrementAndGet()
                                            Outcome.SKIPPED -> skippedCount.incrementAndGet()
                                            Outcome.FAILED, Outcome.NO_SPACE, Outcome.CANCELLED -> failedCount.incrementAndGet()
                                        }
                                        val done = processedCount.incrementAndGet()
                                        maybeEmit(done)
                                    }
                                } finally {
                                    slot.current.set(null)
                                    slot.thread = null
                                    activeSlots.remove(slot)
                                    if (abandonedByWatchdog) {
                                        // 关键：慢线程最终从原生调用返回时归还滞留名额，永不因历史累计超时耗尽线程池！
                                        val remStuck = stuckThreads.decrementAndGet().coerceAtLeast(0)
                                        AppLog.i("[ThumbPrebuild] detached-worker-exited worker=${slot.workerId} stuck=$remStuck")
                                    } else {
                                        if (activeCompute.decrementAndGet() <= 0) {
                                            computeAllDone.complete(Unit)
                                        }
                                    }
                                    Thread.interrupted()
                                }
                            }
                            true
                        } catch (re: RejectedExecutionException) {
                            activeSlots.remove(slot)
                            AppLog.w("[ThumbPrebuild] computePool 拒绝创建替补线程：${re.message}")
                            false
                        }
                    }

                    repeat(computeWorkers) {
                        if (!spawnComputeWorker(workerIdSeq.incrementAndGet())) {
                            if (activeCompute.decrementAndGet() <= 0) {
                                computeAllDone.complete(Unit)
                            }
                        }
                    }

                    // 2. 启动单个共享 250ms 看门狗协程（自适应 10s/20s 超时 + 滞留计数回收 + 自动补编 + 每 2s 诊断快照）
                    var lastDiagSnapMs = started
                    watchdogJob = launch {
                        while (runSeq.get() == myRunId && !computeAllDone.isCompleted) {
                            delay(WATCHDOG_INTERVAL_MS)
                            if (runSeq.get() != myRunId || computeAllDone.isCompleted) break
                            val now = SystemClock.elapsedRealtime()
                            for (slot in activeSlots) {
                                if (slot.runId != myRunId || slot.abandoned.get()) continue
                                val inflight = slot.current.get() ?: continue
                                if (now - inflight.startMs < inflight.timeoutMs) continue
                                // 先递增 stuckThreads 再 CAS 认领，保证旧线程 finally 递减前必然已 happens-before 递增
                                val curStuck = stuckThreads.incrementAndGet()
                                if (!inflight.claimed.compareAndSet(false, true)) {
                                    stuckThreads.decrementAndGet()
                                    continue
                                }
                                slot.abandoned.set(true)
                                activeSlots.remove(slot)
                                runCatching { inflight.signal.cancel() }
                                runCatching { slot.thread?.interrupt() }
                                val curItem = inflight.item
                                val took = now - inflight.startMs
                                val toutStage = inflight.trace.finalStage.ifBlank { inflight.stage.get() }
                                diag.recordItem(
                                    item = curItem,
                                    outcome = Outcome.FAILED,
                                    stage = toutStage,
                                    localFileHit = inflight.trace.localFileHit,
                                    lockWaitMs = inflight.trace.lockWaitMs,
                                    decodeMs = took,
                                    pyrMs = 0L,
                                    writeMs = 0L,
                                    totalMs = took,
                                    isTimeout = true,
                                    sub = inflight.trace.formatSub()
                                )
                                timeoutCount.incrementAndGet()
                                failedCount.incrementAndGet()
                                val done = processedCount.incrementAndGet()
                                val hasMoreWork = cursor.get() < total && runSeq.get() == myRunId
                                val canReplace = hasMoreWork && curStuck < MAX_STUCK_THREADS
                                val spawned = if (canReplace) {
                                    spawnComputeWorker(workerIdSeq.incrementAndGet())
                                } else false
                                val curActive = if (!spawned) {
                                    if (hasMoreWork && !canReplace) {
                                        abortReasonRef.compareAndSet(
                                            null,
                                            "同时滞留线程达到上限（$curStuck/$MAX_STUCK_THREADS）"
                                        )
                                    } else if (hasMoreWork && !spawned) {
                                        abortReasonRef.compareAndSet(null, "工作线程池已满（滞留 $curStuck）")
                                    }
                                    val rem = activeCompute.decrementAndGet()
                                    if (rem <= 0) computeAllDone.complete(Unit)
                                    rem
                                } else {
                                    activeCompute.get()
                                }
                                AppLog.w(
                                    "[ThumbPrebuild] timeout >${inflight.timeoutMs}ms stage=$toutStage " +
                                        "stuck=$curStuck active=$curActive replaced=$spawned " +
                                        "file=${curItem.name} mime=${curItem.mime} size=${curItem.sizeBytes} " +
                                        "dim=${curItem.width}x${curItem.height} uri=${curItem.uri}"
                                )
                                maybeEmit(done, force = true)
                            }
                            // 自愈补编：若先前短时并发滞留导致活跃数低于满编，随着慢线程归还自动 CAS 拉回满编
                            while (runSeq.get() == myRunId &&
                                !computeAllDone.isCompleted &&
                                cursor.get() < total &&
                                stuckThreads.get() < MAX_STUCK_THREADS
                            ) {
                                val cur = activeCompute.get()
                                if (cur <= 0 || cur >= computeWorkers) break
                                if (!activeCompute.compareAndSet(cur, cur + 1)) continue
                                if (!spawnComputeWorker(workerIdSeq.incrementAndGet())) {
                                    if (activeCompute.decrementAndGet() <= 0) {
                                        computeAllDone.complete(Unit)
                                    }
                                    break
                                }
                            }
                            // 若处于重型慢文件区超过 500ms 无新完成项，定时刷新滑动窗口实时速度，避免 UI 速度冻结
                            if (now - lastEmitMs.get() >= 500L) {
                                val curDone = processedCount.get()
                                if (curDone > 0) maybeEmit(curDone, force = true)
                            }
                            // 每 2 秒写入一行完整性能快照（含 /proc/self/stat CPU%、liveSpeed、各线程阶段与锁等待均值）
                            if (now - lastDiagSnapMs >= DIAG_SNAPSHOT_INTERVAL_MS) {
                                lastDiagSnapMs = now
                                val curDone = processedCount.get()
                                val live = computeLiveSpeed(now, curDone)
                                val avg = curDone * 1000f / (now - started).coerceAtLeast(1L)
                                val liveStages = HashMap<String, Int>(8)
                                for (s in activeSlots) {
                                    if (s.runId == myRunId && !s.abandoned.get()) {
                                        val st = s.current.get()?.let { it.trace.finalStage.ifBlank { it.stage.get() } } ?: "idle"
                                        liveStages[st] = (liveStages[st] ?: 0) + 1
                                    }
                                }
                                diag.writePeriodicSnapshot(
                                    nowMs = now,
                                    processed = curDone,
                                    total = total,
                                    liveSpeed = live,
                                    avgSpeed = avg,
                                    activeWorkers = activeCompute.get(),
                                    stuck = stuckThreads.get(),
                                    liveStages = liveStages
                                )
                                // 每 2 秒校验一次剩余磁盘空间：低于 512MB 时明确中止并保留已生成成果，绝不写爆或边写边删
                                val liveAvail = ThumbPyrStore.availableDiskBytes(appContext)
                                if (liveAvail in 0L until ThumbPyrStore.PREBUILD_MIN_FREE_BYTES) {
                                    triggerLowDiskAbort(liveAvail)
                                    maybeEmit(curDone, force = true)
                                }
                            }
                        }
                    }

                    // 3. 等待全部工作线程完成（绝不在一键全量生成后立即触发 LRU 淘汰把刚生成的缩略图删掉！）
                    computeAllDone.await()
                    watchdogJob?.cancel()
                    }
                }
            } catch (ce: CancellationException) {
                wasCancelled = true
                throw ce
            } catch (t: Throwable) {
                AppLog.e("[ThumbPrebuild] 调度循环异常：${t.javaClass.simpleName}:${t.message}")
                abortReasonRef.compareAndSet(null, "预生成调度异常：${t.message ?: t.javaClass.simpleName}")
            } finally {
                ThumbPyrStore.endPrebuildSession()
                watchdogJob?.cancel()
                if (runSeq.get() != myRunId || wasCancelled) {
                    cancelRunWorkers(myRunId)
                }
                val took = (SystemClock.elapsedRealtime() - started).coerceAtLeast(1L)
                val done = processedCount.get()
                val gen = generatedCount.get()
                val skip = skippedCount.get()
                val fail = failedCount.get()
                val touts = timeoutCount.get()
                val remStuck = stuckThreads.get()
                val rate = done * 1000f / took
                // 严格 finished 语义：仅在未取消、未因磁盘不足中止且全部项均已处理（done >= total）时才标记 finished=true！
                val completedAll = !wasCancelled && !lowDiskAbort.get() && done >= total
                val isAborted = !wasCancelled && !completedAll
                val abortMsg = if (isAborted) {
                    abortReasonRef.get() ?: "部分媒体处理提前中断（已完成 $done / $total）"
                } else null
                val finalReason = when {
                    wasCancelled || runSeq.get() != myRunId -> "cancelled"
                    isAborted -> "aborted($abortMsg)"
                    else -> "done"
                }
                diag.finishOnce(
                    reason = finalReason,
                    done = done,
                    total = total,
                    gen = gen,
                    skip = skip,
                    fail = fail,
                    timeouts = touts,
                    stuck = remStuck,
                    tookMs = took
                )
                var committedFinal = false
                synchronized(stateLock) {
                    if (runSeq.get() == myRunId) {
                        _state.value = ThumbPrebuildState(
                            running = false,
                            total = total,
                            processed = done,
                            generated = gen,
                            skipped = skip,
                            failed = fail,
                            startedAtMs = started,
                            finished = completedAll,
                            cancelled = wasCancelled,
                            aborted = isAborted,
                            errorMessage = abortMsg,
                            itemsPerSec = rate,
                            etaSeconds = if (completedAll) 0L else -1L
                        )
                        activeJob = null
                        committedFinal = true
                    }
                }
                if (committedFinal) {
                    val skipDetail = "skipped=$skip(pyr=${skipPyrCount.get()},v2=${skipV2Count.get()},mem=${skipMemCount.get()})"
                    when {
                        wasCancelled -> AppLog.i(
                            "[ThumbPrebuild] cancelled processed=$done/$total generated=$gen $skipDetail " +
                                "failed=$fail timeouts=$touts stuck=$remStuck took=${took}ms"
                        )
                        isAborted -> AppLog.e(
                            "[ThumbPrebuild] aborted processed=$done/$total generated=$gen $skipDetail " +
                                "failed=$fail timeouts=$touts stuck=$remStuck reason=$abortMsg took=${took}ms"
                        )
                        else -> AppLog.i(
                            "[ThumbPrebuild] done generated=$gen $skipDetail failed=$fail timeouts=$touts " +
                                "stuck=$remStuck total=$total computeWorkers=$computeWorkers store=thumbs_v3 " +
                                "took=${took}ms speed=${"%.1f".format(rate)}/s"
                        )
                    }
                }
            }
        }
        synchronized(stateLock) {
            if (runSeq.get() == myRunId) {
                activeJob = job
            } else {
                job.cancel()
            }
        }
    }

    /**
     * 0ms 瞬时取消：
     * 1. 立即递增原子代数并同步翻转 `running = false, cancelled = true`，UI 弹窗与亮屏锁同帧解除；
     * 2. 向全部在飞计算线程广播 `CancellationSignal.cancel()` + `Thread.interrupt()`；
     * 3. 绝不等待被原生解码器阻塞的旧工作线程，支持用户立即关闭或重新发起预生成。
     */
    fun cancel() {
        val jobToCancel: Job?
        val snapBefore: ThumbPrebuildState
        val newSeq: Long
        val diagToClose = latestDiag
        synchronized(stateLock) {
            newSeq = runSeq.incrementAndGet()
            snapBefore = _state.value
            jobToCancel = activeJob
            activeJob = null
            if (snapBefore.running || (!snapBefore.finished && !snapBefore.cancelled && !snapBefore.aborted)) {
                _state.value = snapBefore.copy(
                    running = false,
                    finished = false,
                    cancelled = true,
                    aborted = false,
                    errorMessage = null,
                    etaSeconds = -1L
                )
            }
        }
        cancelAllInFlight()
        jobToCancel?.cancel()
        if (snapBefore.running || snapBefore.total > 0) {
            val took = if (snapBefore.startedAtMs > 0L) {
                (SystemClock.elapsedRealtime() - snapBefore.startedAtMs).coerceAtLeast(1L)
            } else 1L
            diagToClose?.finishOnCancelAsync(
                fallbackDone = snapBefore.processed,
                total = snapBefore.total,
                fallbackGen = snapBefore.generated,
                fallbackSkip = snapBefore.skipped,
                fallbackFail = snapBefore.failed,
                tookMs = took
            )
            AppLog.i(
                "[ThumbPrebuild] cancelled(instant) run=$newSeq processed=${snapBefore.processed}/${snapBefore.total} " +
                    "generated=${snapBefore.generated} skipped=${snapBefore.skipped} failed=${snapBefore.failed} took=${took}ms"
            )
        }
    }

    fun reset() {
        synchronized(stateLock) {
            if (_state.value.running) return
            _state.value = ThumbPrebuildState()
        }
    }

    /** 预生成诊断日志固定路径（正式包无需开启调试开关也会始终自动落盘） */
    fun diagLogFile(): File = File(appContext.filesDir, "log/prebuild_diag.log")

    /** 是否已有可供保存或分享的运行/诊断日志（prebuild_diag.log 或 agallary.log 任一存在即可） */
    fun hasDiagLog(): Boolean =
        diagLogFile().let { it.isFile && it.length() > 0L } || AppLog.hasFileLog()

    /**
     * 导出统一运行日志到 `cacheDir/clip/gallary_log_<时间>.txt`（已配置 FileProvider 分享路径），
     * 若存在预生成诊断日志则一并合并，否则导出运行时 `AppLog` 日志。
     */
    suspend fun exportDiagLogToCache(): File? = withContext(Dispatchers.IO) {
        latestDiag?.flushForRead()
        AppLog.flushBlocking()
        val src = diagLogFile()
        val hasPrebuild = src.isFile && src.length() > 0L
        if (!hasPrebuild && !AppLog.hasFileLog()) return@withContext null
        runCatching {
            val clipDir = File(appContext.cacheDir, "clip").apply { mkdirs() }
            // 清理较旧的导出临时文件，避免缓存堆积
            clipDir.listFiles()?.forEach { old ->
                if (old.isFile &&
                    (old.name.startsWith("gallary_log_") || old.name.startsWith("gallary_thumb_log_")) &&
                    old.name.endsWith(".txt")
                ) {
                    runCatching { old.delete() }
                }
            }
            val outFile = File(clipDir, "gallary_log_${formatExportTimestamp()}.txt")
            FileOutputStream(outFile).use { fos ->
                BufferedOutputStream(fos, 16 * 1024).use { bos ->
                    writeCombinedDiagLog(src, bos)
                }
            }
            outFile
        }.onFailure {
            AppLog.e("[Log] 导出运行日志到缓存失败：${it.message}")
        }.getOrNull()
    }

    /**
     * 将统一运行日志写入手机公共 `Download/Gallary_log_<时间>.txt` 目录，返回写入的文件名。
     */
    suspend fun saveDiagLogToDownloads(): String? = withContext(Dispatchers.IO) {
        latestDiag?.flushForRead()
        AppLog.flushBlocking()
        val src = diagLogFile()
        val hasPrebuild = src.isFile && src.length() > 0L
        if (!hasPrebuild && !AppLog.hasFileLog()) return@withContext null
        val fileName = "Gallary_log_${formatExportTimestamp()}.txt"
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                val resolver = appContext.contentResolver
                val values = ContentValues().apply {
                    put(MediaStore.Downloads.DISPLAY_NAME, fileName)
                    put(MediaStore.Downloads.MIME_TYPE, "text/plain")
                    put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS)
                    put(MediaStore.Downloads.IS_PENDING, 1)
                }
                val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                    ?: return@runCatching null
                try {
                    val os = resolver.openOutputStream(uri)
                        ?: throw IllegalStateException("openOutputStream returned null")
                    os.use { raw ->
                        BufferedOutputStream(raw, 16 * 1024).use { bos ->
                            writeCombinedDiagLog(src, bos)
                        }
                    }
                    val doneValues = ContentValues().apply {
                        put(MediaStore.Downloads.IS_PENDING, 0)
                    }
                    resolver.update(uri, doneValues, null, null)
                    fileName
                } catch (t: Throwable) {
                    runCatching { resolver.delete(uri, null, null) }
                    throw t
                }
            } else {
                @Suppress("DEPRECATION")
                val dir = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
                dir.mkdirs()
                val outFile = File(dir, fileName)
                FileOutputStream(outFile).use { fos ->
                    BufferedOutputStream(fos, 16 * 1024).use { bos ->
                        writeCombinedDiagLog(src, bos)
                    }
                }
                fileName
            }
        }.onFailure {
            AppLog.e("[Log] 保存运行日志到 Download 失败：${it.message}")
        }.getOrNull()
    }

    private fun formatExportTimestamp(): String =
        SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())

    private fun writeCombinedDiagLog(diagSrc: File, out: OutputStream) {
        val buf = ByteArray(16 * 1024)
        val hasPrebuild = diagSrc.isFile && diagSrc.length() > 0L
        if (hasPrebuild) {
            diagSrc.inputStream().use { ins ->
                while (true) {
                    val n = ins.read(buf)
                    if (n <= 0) break
                    out.write(buf, 0, n)
                }
            }
        } else {
            val header = "=== Gallary Runtime Log ===\ntime=${formatExportTimestamp()}\nsdk=${Build.VERSION.SDK_INT}\n"
            out.write(header.toByteArray(Charsets.UTF_8))
        }
        val appLogFile = AppLog.logFile() ?: File(appContext.filesDir, "log/agallary.log")
        val rotated = File(appLogFile.parentFile, appLogFile.name + ".1")
        val curTail = if (appLogFile.isFile && appLogFile.length() > 0L) {
            readLastLines(appLogFile, maxLines = 2000)
        } else emptyList()
        val prevTail = if (curTail.size < 2000 && rotated.isFile && rotated.length() > 0L) {
            readLastLines(rotated, maxLines = 2000 - curTail.size)
        } else emptyList()
        val combined = if (prevTail.isEmpty()) curTail else prevTail + curTail
        if (combined.isNotEmpty()) {
            out.write("\n\n=== AppLog (last ${combined.size} lines) ===\n".toByteArray(Charsets.UTF_8))
            for (line in combined) {
                out.write(line.toByteArray(Charsets.UTF_8))
                out.write('\n'.code)
            }
        }
        out.flush()
    }

    private fun readLastLines(file: File, maxLines: Int): List<String> = runCatching {
        val ring = ArrayDeque<String>(maxLines + 1)
        file.bufferedReader(Charsets.UTF_8).use { reader ->
            while (true) {
                val line = reader.readLine() ?: break
                if (ring.size >= maxLines) ring.removeFirst()
                ring.addLast(line)
            }
        }
        ring.toList()
    }.getOrDefault(emptyList())

    private fun cancelAllInFlight() {
        val iter = activeSlots.iterator()
        while (iter.hasNext()) {
            val slot = iter.next()
            iter.remove()
            runCatching { slot.current.get()?.signal?.cancel() }
            runCatching { slot.thread?.interrupt() }
        }
    }

    private fun cancelRunWorkers(runId: Long) {
        val iter = activeSlots.iterator()
        while (iter.hasNext()) {
            val slot = iter.next()
            if (slot.runId == runId) {
                iter.remove()
                runCatching { slot.current.get()?.signal?.cancel() }
                runCatching { slot.thread?.interrupt() }
            }
        }
    }

    /** 统计 thumbs_v3（无锁单文件金字塔）+ thumbs_v2（既有 Coil 单档）本地缓存总字节数 */
    suspend fun cacheSizeBytes(): Long = withContext(Dispatchers.IO) {
        var bytes = ThumbPyrStore.dirSizeBytes(appContext)
        val v2Dir = ThumbPyrStore.v2RootDir(appContext)
        if (v2Dir.exists()) {
            runCatching {
                v2Dir.walkTopDown().forEach { f ->
                    if (f.isFile) bytes += f.length()
                }
            }
        }
        bytes
    }

    private enum class Outcome { GENERATED, SKIPPED, FAILED, NO_SPACE, CANCELLED }

    private class ItemMetrics(
        var decodeMs: Long = 0L,
        var pyrMs: Long = 0L,
        var writeMs: Long = 0L
    )

    /** 自适应单文件超时：普通图 10s；视频 / AVIF / RAW / TIFF / JXL / SVG / >24MP 超大图 20s */
    private fun timeoutMsFor(item: MediaItem): Long {
        if (item.isVideo) return ITEM_TIMEOUT_HEAVY_MS
        val m = item.mime.lowercase()
        if (m == "image/avif" || m == "image/tiff" || m == "image/jxl" || m == "image/svg+xml" ||
            m.contains("raw") || m.contains("dng")
        ) {
            return ITEM_TIMEOUT_HEAVY_MS
        }
        val dot = item.name.lastIndexOf('.')
        if (dot >= 0 && dot + 1 < item.name.length) {
            val e = item.name.substring(dot + 1).lowercase()
            if (e in HEAVY_TIMEOUT_EXTS) return ITEM_TIMEOUT_HEAVY_MS
        }
        if (item.width > 0 && item.height > 0 &&
            (item.width.toLong() * item.height.toLong() > 24_000_000L || max(item.width, item.height) > 8192)
        ) {
            return ITEM_TIMEOUT_HEAVY_MS
        }
        return ITEM_TIMEOUT_NORMAL_MS
    }

    /**
     * 100% 无锁单条处理：
     * 1. 全链路精准查重跳过（`thumbs_v3` 金字塔 → `thumbs_v2` 全 6 档无锁索引/快照 → Coil 内存缓存直接落盘零解码）；
     * 2. 进程内多核直解最高档 512px；
     * 3. 零拷贝内存金字塔下采样（512→256→96，减少 45% 编码 CPU 与 40% 写盘体积）并直接复用同一 `ExposedBaos` 缓冲；
     * 4. 单文件 1 次 write + 原子 renameTo 写入 `thumbs_v3`。
     */
    private fun processItemToPyrStore(
        myRunId: Long,
        loader: ImageLoader,
        sharedOptions: Options,
        v3KeyIndex: ThumbPyrStore.V3KeyIndex,
        v2KeyIndex: ThumbPyrStore.V2KeyIndex,
        skipPyrCount: AtomicInteger,
        skipV2Count: AtomicInteger,
        skipMemCount: AtomicInteger,
        missSampleLogged: AtomicInteger,
        item: MediaItem,
        signal: CancellationSignal,
        stage: AtomicReference<String>,
        trace: ThumbnailFetcher.DecodeTrace,
        hints: ThumbnailFetcher.PrebuildRuntimeHints,
        metrics: ItemMetrics
    ): Outcome {
        fun aborted() = runSeq.get() != myRunId || signal.isCanceled || Thread.currentThread().isInterrupted
        if (aborted()) return Outcome.CANCELLED

        // 1. 全链路精准查重跳过：
        // 1a) O(1) 无锁检查 thumbs_v3 有效金字塔文件（含双向 volume / local mtime 别名兼容）
        stage.set("check-pyr")
        if (ThumbPyrStore.existsWithAliases(appContext, item, v3KeyIndex)) {
            skipPyrCount.incrementAndGet()
            trace.finalStage = "skip-pyr"
            return Outcome.SKIPPED
        }
        // 1b) O(1) 无锁检查既有 Coil thumbs_v2 磁盘缓存（任意已加载档位 512/384/256/192/128/96 均准确跳过）
        var v2CheckedHit = false
        if (!v2KeyIndex.isEmpty) {
            if (v2KeyIndex.containsAnyTier(item)) {
                v2CheckedHit = true
                skipV2Count.incrementAndGet()
                trace.finalStage = "skip-v2"
                return Outcome.SKIPPED
            }
            if (v2KeyIndex.needsDiskFallback) {
                val disk = loader.diskCache
                if (disk != null && hasAnyV2DiskSnapshot(disk, item)) {
                    v2CheckedHit = true
                    skipV2Count.incrementAndGet()
                    trace.finalStage = "skip-v2-snap"
                    return Outcome.SKIPPED
                }
            }
        }
        // 1c) 检查 Coil 内存缓存（捕获刚在时间轴加载、后台 DiskIo 尚未刷完盘的缩略图：直接复用内存位图落盘零原图解码）
        val memHit = Thumbnails.peekMemoryThumb(appContext, item)
        if (memHit != null && !memHit.isRecycled) {
            persistInMemoryThumbIfNeeded(item, memHit)
            skipMemCount.incrementAndGet()
            trace.finalStage = "skip-mem"
            return Outcome.SKIPPED
        }
        if (aborted()) return Outcome.CANCELLED

        // 2.4.0 诊断采样：仅打印前 5 条未跳过项的完整 key 字段与磁盘检测结果，供真机/模拟器 logcat 精确核验
        val sampleNo = missSampleLogged.incrementAndGet()
        if (sampleNo <= 5) {
            val mk = ThumbPyrStore.mediaKey(item)
            val pf = ThumbPyrStore.fileForMediaKeyForDiag(appContext, mk)
            AppLog.i(
                "[ThumbPrebuild] miss-sample#$sampleNo key=$mk vol=${item.volume} id=${item.id} " +
                    "mtime=${item.dateModified} pyr=${pf.parentFile?.name}/${pf.name} " +
                    "pyrExists=${pf.isFile} pyrLen=${if (pf.isFile) pf.length() else -1L} " +
                    "v2Hit=$v2CheckedHit memHit=false kind=${item.kind} name=${item.name}"
            )
        }

        // 2. 进程内多核直解最高档 512px
        stage.set("decode")
        val fetcher = ThumbnailFetcher(
            context = appContext,
            uri = item.thumbUri,
            options = sharedOptions,
            imageLoader = loader,
            overrideTargetPx = PYRAMID_TIERS[0],
            overrideKind = item.kind.name,
            overrideMime = item.mime,
            overrideName = item.name,
            hintWidth = item.width,
            hintHeight = item.height,
            overridePath = item.path
        )
        val tDec0 = SystemClock.elapsedRealtime()
        var cur: Bitmap = fetcher.decodeForPrebuildSync(signal, stage, trace, hints)
            ?: run {
                metrics.decodeMs = (SystemClock.elapsedRealtime() - tDec0).coerceAtLeast(0L)
                return if (aborted()) Outcome.CANCELLED else Outcome.FAILED
            }
        metrics.decodeMs = (SystemClock.elapsedRealtime() - tDec0).coerceAtLeast(0L)

        // 3. 零拷贝内存金字塔下采样（512→256→96）+ 单缓冲顺序压缩（自动对小图去重同尺寸档位）
        val baos = threadLocalBaos.get()!!
        val tierIds = tlTierIds.get()!!
        val tierOffs = tlTierOffs.get()!!
        val tierLens = tlTierLens.get()!!
        var encodedCount = 0
        val tPyr0 = SystemClock.elapsedRealtime()
        try {
            if (aborted()) return Outcome.CANCELLED
            // 视频与 JPEG/HEIC/RAW/BMP 等不透明格式强制走高速 JPEG，避免 ImageDecoder/GlFrameReader ARGB_8888 触发无损 PNG 压缩拖慢 5–10×
            val isOpaque = ThumbnailFetcher.isOpaqueMediaFormat(item.isVideo, item.mime, item.name)
            if (isOpaque) runCatching { cur.setHasAlpha(false) }
            val alpha = !isOpaque && cur.hasAlpha()
            val compressFormat = if (alpha) Bitmap.CompressFormat.PNG else Bitmap.CompressFormat.JPEG
            stage.set("compress-pyramid")
            baos.reset()
            var lastEncodedW = -1
            var lastEncodedH = -1
            for (tier in PYRAMID_TIERS) {
                if (aborted()) return Outcome.CANCELLED
                val short = minOf(cur.width, cur.height)
                if (short > tier * 1.05f) {
                    val r = tier.toFloat() / short
                    val nw = (cur.width * r).roundToInt().coerceAtLeast(1)
                    val nh = (cur.height * r).roundToInt().coerceAtLeast(1)
                    val scaled = Bitmap.createScaledBitmap(cur, nw, nh, true)
                    if (scaled !== cur) {
                        cur.recycle()
                        cur = scaled
                    }
                }
                // 小图未发生尺寸变化时跳过重复编码（读取端会自动取最近更高档）
                if (cur.width == lastEncodedW && cur.height == lastEncodedH) continue
                val startOff = baos.size()
                val quality = jpegQualityForTier(tier)
                if (cur.compress(compressFormat, quality, baos)) {
                    val len = baos.size() - startOff
                    if (len > 0) {
                        tierIds[encodedCount] = tier
                        tierOffs[encodedCount] = startOff
                        tierLens[encodedCount] = len
                        encodedCount++
                        lastEncodedW = cur.width
                        lastEncodedH = cur.height
                    }
                }
            }
        } catch (t: Throwable) {
            if (!aborted()) {
                AppLog.w("[ThumbPrebuild] 压缩失败：${item.name} (${item.uri}) -> ${t.javaClass.simpleName}:${t.message}")
            }
            return Outcome.FAILED
        } finally {
            metrics.pyrMs = (SystemClock.elapsedRealtime() - tPyr0).coerceAtLeast(0L)
            if (!cur.isRecycled) cur.recycle()
        }

        if (aborted()) return Outcome.CANCELLED
        if (encodedCount <= 0) return Outcome.FAILED

        // 4. 100% 无锁零拷贝单次写盘 + 原子 renameTo(.pyr)
        stage.set("write-pyr")
        val tWr0 = SystemClock.elapsedRealtime()
        val writeRes = ThumbPyrStore.writePyramidFromBufferResult(
            context = appContext,
            item = item,
            tiers = tierIds,
            offsets = tierOffs,
            lengths = tierLens,
            count = encodedCount,
            payloadBuf = baos.rawBuffer()
        )
        metrics.writeMs = (SystemClock.elapsedRealtime() - tWr0).coerceAtLeast(0L)
        return when (writeRes) {
            ThumbPyrStore.WriteResult.OK -> Outcome.GENERATED
            ThumbPyrStore.WriteResult.NO_SPACE -> Outcome.NO_SPACE
            ThumbPyrStore.WriteResult.IO_ERROR -> Outcome.FAILED
        }
    }

    private fun hasAnyV2DiskSnapshot(disk: DiskCache, item: MediaItem): Boolean {
        for (tier in Thumbnails.DESC_TIERS) {
            val k = Thumbnails.cacheKey(item, tier)
            val hit = runCatching {
                val snap = disk.openSnapshot(k)
                if (snap != null) {
                    val nonEmpty = snap.data.toFile().length() > 0L
                    runCatching { snap.close() }
                    nonEmpty
                } else false
            }.getOrDefault(false)
            if (hit) return true
        }
        return false
    }

    private fun persistInMemoryThumbIfNeeded(item: MediaItem, bmp: Bitmap) {
        if (bmp.isRecycled || ThumbPyrStore.exists(appContext, item)) return
        runCatching {
            val isOpaque = ThumbnailFetcher.isOpaqueMediaFormat(item.isVideo, item.mime, item.name)
            val softBmp = if (Build.VERSION.SDK_INT >= 26 && bmp.config == Bitmap.Config.HARDWARE) {
                val cfg = if (isOpaque) Bitmap.Config.RGB_565 else Bitmap.Config.ARGB_8888
                bmp.copy(cfg, false) ?: return@runCatching
            } else {
                bmp
            }
            try {
                val tier = ThumbnailFetcher.bucket(softBmp.width, softBmp.height)
                val baos = threadLocalBaos.get()!!
                baos.reset()
                val alpha = !isOpaque && softBmp.hasAlpha()
                val fmt = if (alpha) Bitmap.CompressFormat.PNG else Bitmap.CompressFormat.JPEG
                if (softBmp.compress(fmt, jpegQualityForTier(tier), baos) && baos.size() > 0) {
                    ThumbPyrStore.writeSingleOrUpgradeTierByMediaKey(
                        context = appContext,
                        mediaKey = ThumbPyrStore.mediaKey(item),
                        tier = tier,
                        compressedBytes = baos.rawBuffer(),
                        length = baos.size()
                    )
                }
            } finally {
                if (softBmp !== bmp && !softBmp.isRecycled) softBmp.recycle()
            }
        }
    }

    /**
     * 预生成始终在线性能诊断会话（v1.5.8）：
     * - 独立于 `AppLog.enabled` / `BuildConfig.LOG_DEFAULT`，正式 Release 包也会自动将完整性能诊断写入
     *   `filesDir/log/prebuild_diag.log`（单文件硬上限 2MB，启动新一次预生成自动覆盖旧日志）；
     * - 严格脱敏：绝不记录任何绝对路径或个人文件名，仅记录父目录名、扩展名、MIME、宽高、文件大小与耗时阶段；
     * - 包含：设备与全库格式分布头 → 每 2 秒快照（含 `/proc/self/stat` 实时进程 CPU% 与各线程阶段）→
     *   慢文件/失败/超时明细（>250ms，最多 200 条）→ 结束/取消时按格式汇总耗时与锁等待表。
     */
    private class PrebuildDiagSession private constructor(
        private val file: File,
        private val startedAtMs: Long,
        private val cpuCores: Int,
        private val writer: BufferedWriter?
    ) {
        private class ExtAgg {
            var count: Int = 0
            var gen: Int = 0
            var skip: Int = 0
            var fail: Int = 0
            var timeouts: Int = 0
            var totalMs: Long = 0L
            var maxMs: Long = 0L
            var decodeMs: Long = 0L
            var pyrMs: Long = 0L
            var writeMs: Long = 0L
            var lockWaitMs: Long = 0L
            var localTotal: Int = 0
            var localHit: Int = 0
            val stages = HashMap<String, Int>(6)
        }

        private val statLock = Any()
        private val writeLock = Any()
        private val finished = AtomicBoolean(false)
        private val closeLatch = CountDownLatch(1)

        private val extStats = HashMap<String, ExtAgg>(16)
        private var recProcessed = 0
        private var recGen = 0
        private var recSkip = 0
        private var recFail = 0
        private var recTimeouts = 0
        private var slowLinesWritten = 0
        private var extremeLinesWritten = 0
        private var modeEventsWritten = 0
        private var writtenBytes = 0L

        // 2 秒快照滑动窗聚合（每次快照后清零）
        private var winCount = 0
        private var winGen = 0
        private var winSkip = 0
        private var winFail = 0
        private var winLocalHit = 0
        private var winLocalTotal = 0
        private var winDecMs = 0L
        private var winPyrMs = 0L
        private var winWrMs = 0L
        private var winLockMs = 0L
        private val winExts = HashMap<String, Int>(8)
        private val winStages = HashMap<String, Int>(8)

        // /proc/self/stat 进程 CPU 采样基准
        private val clkTck: Long = runCatching {
            Os.sysconf(OsConstants._SC_CLK_TCK).takeIf { it > 0L } ?: 100L
        }.getOrDefault(100L)
        private var lastCpuTicks: Long = readProcCpuTicks()
        private var lastCpuWallMs: Long = startedAtMs

        /** 记录运行时自适应通道切换事件（如 MMR 熔断、旧照片 FUSE 阻塞切 SystemThumbs 等） */
        fun recordModeEvent(msg: String) {
            if (finished.get()) return
            val allow = synchronized(statLock) {
                if (modeEventsWritten < MAX_MODE_EVENT_LINES) {
                    modeEventsWritten++
                    true
                } else false
            }
            if (!allow) return
            val relSec = (SystemClock.elapsedRealtime() - startedAtMs).coerceAtLeast(0L) / 1000.0
            val line = String.format(Locale.US, "[T+%06.1fs] MODE    %s", relSec, msg)
            writeBodyLine(line, flush = true)
        }

        fun recordItem(
            item: MediaItem,
            outcome: Outcome,
            stage: String,
            localFileHit: Boolean,
            lockWaitMs: Long,
            decodeMs: Long,
            pyrMs: Long,
            writeMs: Long,
            totalMs: Long,
            isTimeout: Boolean,
            sub: String = "-"
        ) {
            val ext = extOf(item)
            val normStage = stage.ifBlank { "unknown" }
            var acceptDetail = false
            synchronized(statLock) {
                recProcessed++
                when (outcome) {
                    Outcome.GENERATED -> recGen++
                    Outcome.SKIPPED -> recSkip++
                    Outcome.FAILED, Outcome.NO_SPACE, Outcome.CANCELLED -> recFail++
                }
                if (isTimeout) recTimeouts++

                val agg = extStats.getOrPut(ext) { ExtAgg() }
                agg.count++
                when (outcome) {
                    Outcome.GENERATED -> agg.gen++
                    Outcome.SKIPPED -> agg.skip++
                    Outcome.FAILED, Outcome.NO_SPACE, Outcome.CANCELLED -> agg.fail++
                }
                if (isTimeout) agg.timeouts++
                agg.totalMs += totalMs
                if (totalMs > agg.maxMs) agg.maxMs = totalMs
                agg.decodeMs += decodeMs
                agg.pyrMs += pyrMs
                agg.writeMs += writeMs
                agg.lockWaitMs += lockWaitMs
                if (outcome != Outcome.SKIPPED) {
                    agg.localTotal++
                    if (localFileHit) agg.localHit++
                }
                agg.stages[normStage] = (agg.stages[normStage] ?: 0) + 1

                winCount++
                when (outcome) {
                    Outcome.GENERATED -> winGen++
                    Outcome.SKIPPED -> winSkip++
                    Outcome.FAILED, Outcome.NO_SPACE, Outcome.CANCELLED -> winFail++
                }
                if (outcome != Outcome.SKIPPED) {
                    winLocalTotal++
                    if (localFileHit) winLocalHit++
                }
                winDecMs += decodeMs
                winPyrMs += pyrMs
                winWrMs += writeMs
                winLockMs += lockWaitMs
                winExts[ext] = (winExts[ext] ?: 0) + 1
                winStages[normStage] = (winStages[normStage] ?: 0) + 1

                // 双档独立配额（v1.5.9）：EXTREME(>=2000ms)/FAIL/TIMEOUT 独立 200 条，绝不被 SLOW(500..1999ms，上限 120) 挤占！
                val isExtremeOrFail = isTimeout || outcome == Outcome.FAILED ||
                    (outcome != Outcome.SKIPPED && totalMs >= EXTREME_DIAG_MIN_MS)
                val isSlow = !isExtremeOrFail && outcome != Outcome.SKIPPED && totalMs >= SLOW_DIAG_MIN_MS
                acceptDetail = when {
                    isExtremeOrFail && extremeLinesWritten < MAX_EXTREME_DIAG_LINES -> {
                        extremeLinesWritten++
                        true
                    }
                    isSlow && slowLinesWritten < MAX_SLOW_DIAG_LINES -> {
                        slowLinesWritten++
                        true
                    }
                    else -> false
                }
            }
            if (acceptDetail) {
                val relSec = (SystemClock.elapsedRealtime() - startedAtMs).coerceAtLeast(0L) / 1000.0
                val tag = when {
                    isTimeout -> "TIMEOUT"
                    outcome == Outcome.FAILED -> "FAIL"
                    totalMs >= EXTREME_DIAG_MIN_MS -> "EXTREME"
                    else -> "SLOW"
                }
                val sizeKb = (item.sizeBytes + 512L) / 1024L
                val dirTag = safeDirTag(item)
                val mimeTag = item.mime.ifBlank { "?" }
                val detailLine = String.format(
                    Locale.US,
                    "[T+%06.1fs] %-7s dir=%s ext=%s mime=%s dim=%dx%d size=%dKB local=%s stage=%s " +
                        "lockWait=%dms dec=%dms pyr=%dms wr=%dms total=%dms sub=%s res=%s",
                    relSec, tag, dirTag, ext, mimeTag, item.width, item.height, sizeKb,
                    if (localFileHit) "1" else "0", normStage,
                    lockWaitMs, decodeMs, pyrMs, writeMs, totalMs, sub.ifBlank { "-" }, outcome.name
                )
                writeBodyLine(detailLine)
            }
        }

        fun writePeriodicSnapshot(
            nowMs: Long,
            processed: Int,
            total: Int,
            liveSpeed: Float,
            avgSpeed: Float,
            activeWorkers: Int,
            stuck: Int,
            liveStages: Map<String, Int>
        ): Double {
            if (finished.get()) return -1.0
            val relSec = (nowMs - startedAtMs).coerceAtLeast(0L) / 1000.0

            // 读取进程实时 CPU 占用（/proc/self/stat utime+stime 增量 / 墙钟增量）
            val curTicks = readProcCpuTicks()
            val dtWall = (nowMs - lastCpuWallMs).coerceAtLeast(1L)
            var measuredPerCorePct = -1.0
            val cpuStr = if (curTicks >= 0L && lastCpuTicks >= 0L && curTicks >= lastCpuTicks) {
                val dtTicks = curTicks - lastCpuTicks
                val totalPct = (dtTicks * 1000.0 / clkTck.toDouble() / dtWall.toDouble()) * 100.0
                val perCorePct = totalPct / cpuCores.coerceAtLeast(1)
                measuredPerCorePct = perCorePct
                String.format(Locale.US, "%.0f%%(%.0f%%/c)", totalPct, perCorePct)
            } else {
                "n/a"
            }
            lastCpuTicks = curTicks
            lastCpuWallMs = nowMs

            val wCnt: Int
            val wGen: Int
            val wSkip: Int
            val wFail: Int
            val wLocHit: Int
            val wLocTot: Int
            val wDecAvg: Long
            val wPyrAvg: Long
            val wWrAvg: Long
            val wLockAvg: Long
            val extStr: String
            val stgStr: String
            synchronized(statLock) {
                wCnt = winCount
                wGen = winGen
                wSkip = winSkip
                wFail = winFail
                wLocHit = winLocalHit
                wLocTot = winLocalTotal
                val nonSkip = wLocTot.coerceAtLeast(1)
                wDecAvg = if (wLocTot > 0) winDecMs / nonSkip else 0L
                wPyrAvg = if (wLocTot > 0) winPyrMs / nonSkip else 0L
                wWrAvg = if (wLocTot > 0) winWrMs / nonSkip else 0L
                wLockAvg = if (wLocTot > 0) winLockMs / nonSkip else 0L
                extStr = formatTopMap(winExts, limit = 6)
                stgStr = formatTopMap(winStages, limit = 6)

                winCount = 0
                winGen = 0
                winSkip = 0
                winFail = 0
                winLocalHit = 0
                winLocalTotal = 0
                winDecMs = 0L
                winPyrMs = 0L
                winWrMs = 0L
                winLockMs = 0L
                winExts.clear()
                winStages.clear()
            }
            val actStr = formatTopMap(liveStages, limit = 6)
            val line = String.format(
                Locale.US,
                "[T+%06.1fs] SNAP %d/%d live=%.1f/s avg=%.1f/s cpu=%s workers=%d stuck=%d " +
                    "win=%d(g=%d s=%d f=%d) local=%d/%d avg[dec=%dms pyr=%dms wr=%dms lock=%dms] " +
                    "winExt=[%s] winStage=[%s] active=[%s]",
                relSec, processed, total, liveSpeed, avgSpeed, cpuStr, activeWorkers, stuck,
                wCnt, wGen, wSkip, wFail, wLocHit, wLocTot,
                wDecAvg, wPyrAvg, wWrAvg, wLockAvg,
                extStr, stgStr, actStr
            )
            writeBodyLine(line, flush = true)
            return measuredPerCorePct
        }

        fun finishOnCancelAsync(
            fallbackDone: Int,
            total: Int,
            fallbackGen: Int,
            fallbackSkip: Int,
            fallbackFail: Int,
            tookMs: Long
        ) {
            if (finished.get()) return
            Thread(
                {
                    val done: Int
                    val gen: Int
                    val skip: Int
                    val fail: Int
                    val touts: Int
                    synchronized(statLock) {
                        done = max(recProcessed, fallbackDone)
                        gen = max(recGen, fallbackGen)
                        skip = max(recSkip, fallbackSkip)
                        fail = max(recFail, fallbackFail)
                        touts = recTimeouts
                    }
                    finishOnce(
                        reason = "cancelled",
                        done = done,
                        total = total,
                        gen = gen,
                        skip = skip,
                        fail = fail,
                        timeouts = touts,
                        stuck = 0,
                        tookMs = tookMs
                    )
                },
                "PrebuildDiagFlush"
            ).apply {
                isDaemon = true
                start()
            }
        }

        fun finishOnce(
            reason: String,
            done: Int,
            total: Int,
            gen: Int,
            skip: Int,
            fail: Int,
            timeouts: Int,
            stuck: Int,
            tookMs: Long
        ) {
            if (!finished.compareAndSet(false, true)) return
            try {
                val safeTook = tookMs.coerceAtLeast(1L)
                val avgRate = done * 1000f / safeTook
                val snapshotRows: List<Pair<String, ExtAgg>> = synchronized(statLock) {
                    extStats.entries
                        .sortedByDescending { it.value.totalMs }
                        .map { (k, v) ->
                            val copy = ExtAgg().also { c ->
                                c.count = v.count
                                c.gen = v.gen
                                c.skip = v.skip
                                c.fail = v.fail
                                c.timeouts = v.timeouts
                                c.totalMs = v.totalMs
                                c.maxMs = v.maxMs
                                c.decodeMs = v.decodeMs
                                c.pyrMs = v.pyrMs
                                c.writeMs = v.writeMs
                                c.lockWaitMs = v.lockWaitMs
                                c.localTotal = v.localTotal
                                c.localHit = v.localHit
                                c.stages.putAll(v.stages)
                            }
                            k to copy
                        }
                }
                synchronized(writeLock) {
                    val w = writer ?: return
                    runCatching {
                        w.write(
                            String.format(
                                Locale.US,
                                "=== END reason=%s processed=%d/%d gen=%d skip=%d fail=%d timeouts=%d stuck=%d " +
                                    "took=%dms avgSpeed=%.1f/s ===\n",
                                reason, done, total, gen, skip, fail, timeouts, stuck, safeTook, avgRate
                            )
                        )
                        w.write("=== Per-Format Summary (sorted by totalMs desc) ===\n")
                        w.write(
                            String.format(
                                Locale.US,
                                "%-8s %6s %6s %6s %5s %5s %7s %7s %7s %7s %7s %s\n",
                                "ext", "cnt", "gen", "skip", "fail", "tout",
                                "avgMs", "maxMs", "avgDec", "avgLock", "local%", "topStages"
                            )
                        )
                        for ((ext, a) in snapshotRows) {
                            val cnt = a.count.coerceAtLeast(1)
                            val nonSkip = a.localTotal.coerceAtLeast(1)
                            val avgMs = a.totalMs / cnt
                            val avgDec = if (a.localTotal > 0) a.decodeMs / nonSkip else 0L
                            val avgLock = if (a.localTotal > 0) a.lockWaitMs / nonSkip else 0L
                            val localPct = if (a.localTotal > 0) {
                                String.format(Locale.US, "%5.1f%%", a.localHit * 100.0 / a.localTotal)
                            } else {
                                "  n/a"
                            }
                            w.write(
                                String.format(
                                    Locale.US,
                                    "%-8s %6d %6d %6d %5d %5d %6dms %6dms %6dms %6dms %7s %s\n",
                                    ext.take(8), a.count, a.gen, a.skip, a.fail, a.timeouts,
                                    avgMs, a.maxMs, avgDec, avgLock, localPct,
                                    formatTopMap(a.stages, limit = 4)
                                )
                            )
                        }
                        w.flush()
                    }
                    runCatching { w.close() }
                }
            } finally {
                closeLatch.countDown()
            }
        }

        /** 导出/保存前确保数据已落盘：若已进入收尾阶段则等待汇总表刷完，若仍在运行中则立即 flush */
        fun flushForRead() {
            if (finished.get()) {
                runCatching { closeLatch.await(2_000L, TimeUnit.MILLISECONDS) }
            } else {
                synchronized(writeLock) {
                    runCatching { writer?.flush() }
                }
            }
        }

        private fun writeBodyLine(line: String, flush: Boolean = false) {
            synchronized(writeLock) {
                if (finished.get()) return
                val w = writer ?: return
                // 预留 32KB 给尾部汇总表，确保单文件严格不超过 2MB
                if (writtenBytes >= MAX_DIAG_FILE_BYTES - 32_768L) return
                runCatching {
                    w.write(line)
                    w.newLine()
                    writtenBytes += line.length + 1
                    if (flush) w.flush()
                }
            }
        }

        companion object {
            private const val MAX_DIAG_FILE_BYTES = 2L * 1024L * 1024L
            private const val SLOW_DIAG_MIN_MS = 500L
            private const val MAX_SLOW_DIAG_LINES = 120
            private const val EXTREME_DIAG_MIN_MS = 2_000L
            private const val MAX_EXTREME_DIAG_LINES = 200
            private const val MAX_MODE_EVENT_LINES = 64

            fun open(
                file: File,
                runId: Long,
                computeWorkers: Int,
                work: List<MediaItem>,
                startedAtMs: Long
            ): PrebuildDiagSession {
                val cores = Runtime.getRuntime().availableProcessors().coerceAtLeast(1)
                val bw: BufferedWriter? = runCatching {
                    file.parentFile?.mkdirs()
                    BufferedWriter(FileWriter(file, false), 16 * 1024)
                }.onFailure {
                    AppLog.w("[ThumbPrebuild] 打开诊断日志失败：${it.message}")
                }.getOrNull()

                val session = PrebuildDiagSession(
                    file = file,
                    startedAtMs = startedAtMs,
                    cpuCores = cores,
                    writer = bw
                )
                if (bw != null) {
                    val dist = HashMap<String, Int>(16)
                    for (item in work) {
                        val e = extOf(item)
                        dist[e] = (dist[e] ?: 0) + 1
                    }
                    val distStr = dist.entries
                        .sortedByDescending { it.value }
                        .joinToString(", ") { "${it.key}=${it.value}" }
                    val nowTs = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date())
                    val maxHeapMb = Runtime.getRuntime().maxMemory() / (1024L * 1024L)
                    val primaryAbi = Build.SUPPORTED_ABIS.firstOrNull() ?: "?"
                    val headerLines = listOf(
                        "=== Gallary ThumbPrebuild Diagnostic Log ===",
                        "version=${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE}) buildType=${BuildConfig.BUILD_TYPE} time=$nowTs",
                        "runId=$runId totalItems=${work.size} computeWorkers=$computeWorkers",
                        "device=${Build.MANUFACTURER} ${Build.MODEL} hardware=${Build.HARDWARE} board=${Build.BOARD} sdk=${Build.VERSION.SDK_INT} abi=$primaryAbi",
                        "cpuCores=$cores maxHeapMB=$maxHeapMb",
                        "formatDist: ${distStr.ifBlank { "(empty)" }}",
                        "--- timeline (2s snapshots + slow>=${SLOW_DIAG_MIN_MS}ms[cap $MAX_SLOW_DIAG_LINES] + extreme>=${EXTREME_DIAG_MIN_MS}ms/fail/timeout[cap $MAX_EXTREME_DIAG_LINES], privacy-safe) ---"
                    )
                    for (h in headerLines) {
                        session.writeBodyLine(h)
                    }
                    synchronized(session.writeLock) {
                        runCatching { bw.flush() }
                    }
                }
                return session
            }

            private fun extOf(item: MediaItem): String {
                val name = item.name
                val dot = name.lastIndexOf('.')
                val raw = if (dot >= 0 && dot + 1 < name.length) {
                    // 零 StringBuilder 快路径：覆盖 95%+ 常见标准扩展名，消除 8 路热循环对象分配
                    when (val tailLen = name.length - (dot + 1)) {
                        3 -> {
                            val c0 = name[dot + 1].lowercaseChar()
                            val c1 = name[dot + 2].lowercaseChar()
                            val c2 = name[dot + 3].lowercaseChar()
                            when {
                                c0 == 'j' && c1 == 'p' && c2 == 'g' -> return "jpg"
                                c0 == 'p' && c1 == 'n' && c2 == 'g' -> return "png"
                                c0 == 'm' && c1 == 'p' && c2 == '4' -> return "mp4"
                                c0 == 'm' && c1 == 'o' && c2 == 'v' -> return "mov"
                                c0 == 'm' && c1 == 'k' && c2 == 'v' -> return "mkv"
                                c0 == 'd' && c1 == 'n' && c2 == 'g' -> return "dng"
                                c0 == 'g' && c1 == 'i' && c2 == 'f' -> return "gif"
                                else -> name.substring(dot + 1)
                            }
                        }
                        4 -> {
                            val c0 = name[dot + 1].lowercaseChar()
                            val c1 = name[dot + 2].lowercaseChar()
                            val c2 = name[dot + 3].lowercaseChar()
                            val c3 = name[dot + 4].lowercaseChar()
                            when {
                                c0 == 'j' && c1 == 'p' && c2 == 'e' && c3 == 'g' -> return "jpeg"
                                c0 == 'w' && c1 == 'e' && c2 == 'b' && c3 == 'p' -> return "webp"
                                c0 == 'h' && c1 == 'e' && c2 == 'i' && c3 == 'c' -> return "heic"
                                c0 == 'a' && c1 == 'v' && c2 == 'i' && c3 == 'f' -> return "avif"
                                else -> name.substring(dot + 1)
                            }
                        }
                        else -> if (tailLen > 0) name.substring(dot + 1) else item.mime.substringAfter('/', "")
                    }
                } else {
                    item.mime.substringAfter('/', "")
                }
                val clean = buildString(8) {
                    for (ch in raw) {
                        if (ch.isLetterOrDigit()) {
                            append(ch.lowercaseChar())
                            if (length >= 8) break
                        }
                    }
                }
                return clean.ifBlank { "unknown" }
            }

            /** 脱敏目录标签：仅使用相册 bucketName，过滤空白与控制字符，绝不输出绝对路径或个人文件名 */
            private fun safeDirTag(item: MediaItem): String {
                val raw = item.bucketName.ifBlank { "root" }
                val clean = buildString(24) {
                    for (ch in raw) {
                        if (ch.code >= 0x21 && ch != '=' && ch != '[' && ch != ']') {
                            append(ch)
                            if (length >= 24) break
                        } else if (ch == ' ' && isNotEmpty() && last() != '_') {
                            append('_')
                            if (length >= 24) break
                        }
                    }
                }
                return clean.ifBlank { "dir" }
            }

            private fun formatTopMap(map: Map<String, Int>, limit: Int): String {
                if (map.isEmpty()) return "-"
                return map.entries
                    .sortedByDescending { it.value }
                    .take(limit)
                    .joinToString(",") { "${it.key}:${it.value}" }
            }

            /** 读取 `/proc/self/stat` 的 utime + stime（字段 14 + 15，位于最后一个 `)` 后第 12/13 项，0-based 索引 11/12） */
            private fun readProcCpuTicks(): Long = runCatching {
                val line = File("/proc/self/stat").readText()
                val rparen = line.lastIndexOf(')')
                if (rparen < 0 || rparen + 2 >= line.length) return@runCatching -1L
                val parts = line.substring(rparen + 2).trim().split(' ')
                if (parts.size <= 12) return@runCatching -1L
                val utime = parts[11].toLongOrNull() ?: return@runCatching -1L
                val stime = parts[12].toLongOrNull() ?: return@runCatching -1L
                utime + stime
            }.getOrDefault(-1L)
        }
    }

    companion object {
        /**
         * 2.3.0 三档精简金字塔（512 / 256 / 96）：
         * - 相比旧 6 档减少 ~45% 缩放与 JPEG 编码 CPU 开销及 ~40% 写盘字节数；
         * - 完美覆盖全部 6 个网格档位（512/384→512，256/192→256，128→256 配合 libjpeg-turbo 1/2 IDCT，96→96），
         *   且 100% 兼容 APYR v1 二进制格式与既有 6 档 `.pyr` 文件。
         */
        val PYRAMID_TIERS = intArrayOf(512, 256, 96)

        internal fun jpegQualityForTier(tier: Int): Int = when {
            tier >= 384 -> 82
            tier >= 192 -> 80
            else -> 75
        }
        /** 普通静态图片单文件超时阈值（10s） */
        private const val ITEM_TIMEOUT_NORMAL_MS = 10_000L
        /** 重型媒体（视频 / AVIF / RAW / TIFF / JXL / SVG / >24MP 超大图）单文件超时阈值（20s） */
        private const val ITEM_TIMEOUT_HEAVY_MS = 20_000L
        /** 单共享看门狗扫描间隔 */
        private const val WATCHDOG_INTERVAL_MS = 250L
        /** 诊断日志性能快照采样间隔（每 2 秒一行） */
        private const val DIAG_SNAPSHOT_INTERVAL_MS = 2_000L
        /** 允许同一时刻滞留在原生调用中的最大线程数（慢线程返回即归还名额，非历史累计上限） */
        private const val MAX_STUCK_THREADS = 24
        /** 实时滑动窗口速度采样跨度（2.5s） */
        private const val LIVE_SPEED_WINDOW_MS = 2_500L
        /** 慢文件诊断日志阈值（便于排查真机高耗时素材） */
        private const val SLOW_ITEM_MS = 2_000L
        private val HEAVY_TIMEOUT_EXTS = setOf(
            "avif", "tif", "tiff", "jxl", "svg",
            "dng", "cr2", "cr3", "nef", "arw", "raf", "orf", "rw2", "pef",
            "mp4", "mkv", "mov", "webm", "avi", "ts", "m4v", "3gp", "flv", "wmv"
        )
    }
}
