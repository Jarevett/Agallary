package com.agallary.ai

import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import android.app.ActivityManager
import android.content.Context
import android.net.Uri
import android.os.Process
import android.os.SystemClock
import com.agallary.data.MediaItem
import com.agallary.util.ActiveLoadCoordinator
import com.agallary.util.AppLog
import com.agallary.util.DevicePerfTier
import com.agallary.util.ThumbPyrStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.nio.FloatBuffer
import java.util.Locale
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

/**
 * Full 风味纯离线端侧 AI 引擎后端（v2.4.4 原生 INT8 DynamicQuantizeMatMul + 多 Session 全核并行架构）：
 * - **视觉语义多标签分类**：Apple MobileCLIP2-S2（原生 INT8 `DynamicQuantizeMatMul` + `FastGelu`，`cos=0.9998+`）
 *   + 18 类 77 原型嵌入表 + 语义门控 UltraFace RFB-320；
 * - **全流水线零气泡并发**：
 *   1. 物理内存分级（修复 `memoryClass <= 256` 误判现代旗舰为低内存的问题）；
 *   2. `V3KeyIndex` O(1) 缩略图索引 + 384px 降采样 + 多核并行 Direct `FloatBuffer` 零拷贝预处理；
 *   3. N 路独立 `OrtSession` 数据并行（每 Session `intra=1`, `batch=1` 静态形状），彻底消除大小核跨丛集栅栏等待；
 *   4. 独立异步 SQLite WAL 批量事务写库，全程与解码/推理 100% 重叠；
 * - **全格式离线 OCR**：官方 PP-OCRv5 Mobile + CLS 180° 方向分类器 + 旋转透视矫正；
 * - **内存与低配机保护**：按需懒加载 Session，空闲 45 秒自动关闭全部 Session 释放原生内存。
 */
internal object AiEngineProvider {
    val backend: AiEngineBackend = FullAiBackend()
}

internal class FullAiBackend : AiEngineBackend {

    override val isAvailable: Boolean = true

    private val _progress = MutableStateFlow(AiAnalysisProgress())
    override val analysisProgress: StateFlow<AiAnalysisProgress> = _progress.asStateFlow()

    private val idleScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val envLock = Any()
    private val ocrLock = Any()
    private val clipLock = Any()
    private val faceLock = Any()
    private val analyzeMutex = Mutex()
    private val cancelFlag = AtomicBoolean(false)
    private val activeOps = AtomicInteger(0)

    private data class DeviceMemSnapshot(
        val totalMemBytes: Long,
        val isLowRamDevice: Boolean
    ) {
        val totalRamMb: Long get() = totalMemBytes / (1024L * 1024L)
    }

    private class ClipSessionPool(
        val sessions: List<OrtSession>,
        val isInt8Graph: Boolean,
        val intraThreads: Int,
        val staticBatchSize: Int,
        val epLabel: String
    ) {
        fun closeAll() {
            for (s in sessions) {
                runCatching { s.close() }
            }
        }
    }

    @Volatile private var ortEnv: OrtEnvironment? = null
    @Volatile private var ocrDetSession: OrtSession? = null
    @Volatile private var ocrClsSession: OrtSession? = null
    @Volatile private var ocrRecSession: OrtSession? = null
    @Volatile private var clipPool: ClipSessionPool? = null
    @Volatile private var faceSession: OrtSession? = null
    @Volatile private var idleReleaseJob: Job? = null

    private fun getOrCreateEnv(): OrtEnvironment {
        return ortEnv ?: synchronized(envLock) {
            ortEnv ?: OrtEnvironment.getEnvironment().also { ortEnv = it }
        }
    }

    private fun readDeviceMem(context: Context): DeviceMemSnapshot {
        return runCatching {
            val am = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
            val mi = ActivityManager.MemoryInfo()
            val ok = am?.let { it.getMemoryInfo(mi); true } ?: false
            val total = if (ok) mi.totalMem else 0L
            val lowFlag = am?.isLowRamDevice ?: false
            DeviceMemSnapshot(totalMemBytes = total, isLowRamDevice = lowFlag)
        }.getOrDefault(DeviceMemSnapshot(0L, false))
    }

    private fun buildOcrSessionOptions(intraThreads: Int): OrtSession.SessionOptions {
        return OrtSession.SessionOptions().apply {
            // 动态形状 OCR 模型（det/cls/rec）关闭 MemoryPattern 与 CPU Arena 并用 BASIC_OPT
            setOptimizationLevel(OrtSession.SessionOptions.OptLevel.BASIC_OPT)
            setExecutionMode(OrtSession.SessionOptions.ExecutionMode.SEQUENTIAL)
            setIntraOpNumThreads(intraThreads.coerceAtLeast(1))
            setInterOpNumThreads(1)
            setMemoryPatternOptimization(false)
            setCPUArenaAllocator(false)
            runCatching { addConfigEntry("session.set_denormal_as_zero", "1") }
            runCatching { setSessionLogLevel(ai.onnxruntime.OrtLoggingLevel.ORT_LOGGING_LEVEL_ERROR) }
        }
    }

    private fun buildClipSessionOptions(
        intraThreads: Int,
        staticBatchSize: Int
    ): OrtSession.SessionOptions {
        val safeIntra = intraThreads.coerceAtLeast(1)
        return OrtSession.SessionOptions().apply {
            setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT)
            setExecutionMode(OrtSession.SessionOptions.ExecutionMode.SEQUENTIAL)
            setIntraOpNumThreads(safeIntra)
            setInterOpNumThreads(1)
            setMemoryPatternOptimization(true)
            setCPUArenaAllocator(true)
            if (staticBatchSize >= 1) {
                runCatching { setSymbolicDimensionValue("batch", staticBatchSize.toLong()) }
            }
            // FastGelu 融合 51 个 Erf-GELU 节点（实测 cos=0.999992）+ 关闭非规格化浮点陷阱
            runCatching { addConfigEntry("optimization.enable_gelu_approximation", "1") }
            runCatching { addConfigEntry("session.set_denormal_as_zero", "1") }
            if (safeIntra > 1) {
                runCatching { addConfigEntry("session.intra_op.allow_spinning", "1") }
                runCatching { addConfigEntry("session.force_spinning_stop", "1") }
                runCatching { addConfigEntry("session.dynamic_block_base", "4") }
            } else {
                // intra=1 时不创建 intra 线程池，零自旋开销、零跨大小核同步栅栏
                runCatching { addConfigEntry("session.intra_op.allow_spinning", "0") }
            }
            runCatching { setSessionLogLevel(ai.onnxruntime.OrtLoggingLevel.ORT_LOGGING_LEVEL_ERROR) }
        }
    }

    private fun buildFaceSessionOptions(intraThreads: Int): OrtSession.SessionOptions {
        val safeIntra = intraThreads.coerceAtLeast(1)
        return OrtSession.SessionOptions().apply {
            setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT)
            setExecutionMode(OrtSession.SessionOptions.ExecutionMode.SEQUENTIAL)
            setIntraOpNumThreads(safeIntra)
            setInterOpNumThreads(1)
            setMemoryPatternOptimization(true)
            setCPUArenaAllocator(true)
            runCatching { addConfigEntry("session.intra_op.allow_spinning", "0") }
            runCatching { addConfigEntry("session.set_denormal_as_zero", "1") }
            runCatching { setSessionLogLevel(ai.onnxruntime.OrtLoggingLevel.ORT_LOGGING_LEVEL_ERROR) }
        }
    }

    private fun ocrThreadCount(context: Context, maxThreads: Int): Int {
        val mem = readDeviceMem(context)
        val lowRam = AiPipelinePlanner.isLowRamForAi(mem.totalMemBytes, mem.isLowRamDevice)
        val cores = DevicePerfTier.cores().coerceAtLeast(2)
        return if (lowRam) minOf(2, maxThreads) else minOf(maxThreads, cores.coerceIn(2, 6))
    }

    private fun ensureOcrSessions(context: Context): Triple<OrtSession, OrtSession?, OrtSession> {
        val d = ocrDetSession
        val c = ocrClsSession
        val r = ocrRecSession
        if (d != null && r != null) return Triple(d, c, r)
        return synchronized(ocrLock) {
            val env = getOrCreateEnv()
            val det = ocrDetSession ?: run {
                val f = AiModelCache.ensureModelFile(context, AiModelCache.ASSET_OCR_DET)
                buildOcrSessionOptions(ocrThreadCount(context, 4)).use { opts ->
                    env.createSession(f.absolutePath, opts).also { ocrDetSession = it }
                }
            }
            val cls = ocrClsSession ?: runCatching {
                val f = AiModelCache.ensureModelFile(context, AiModelCache.ASSET_OCR_CLS)
                buildOcrSessionOptions(ocrThreadCount(context, 2)).use { opts ->
                    env.createSession(f.absolutePath, opts).also { ocrClsSession = it }
                }
            }.onFailure {
                AppLog.w("[AI-OCR] Optional CLS model load failed: ${it.message}")
            }.getOrNull()
            val rec = ocrRecSession ?: run {
                val f = AiModelCache.ensureModelFile(context, AiModelCache.ASSET_OCR_REC)
                buildOcrSessionOptions(ocrThreadCount(context, 4)).use { opts ->
                    env.createSession(f.absolutePath, opts).also { ocrRecSession = it }
                }
            }
            Triple(det, cls, rec)
        }
    }

    private suspend fun ensureClipSessionPool(
        context: Context,
        modelFile: File,
        isInt8Graph: Boolean,
        plan: AiPipelinePlanner.ExecutionPlan
    ): ClipSessionPool {
        val staticBatch = if (plan.clipBatchSize == 1) 1 else 0
        clipPool?.let { existing ->
            if (existing.isInt8Graph == isInt8Graph &&
                existing.sessions.size >= plan.clipSessions &&
                existing.intraThreads == plan.clipIntraThreads &&
                existing.staticBatchSize == staticBatch
            ) {
                return existing
            }
        }

        val env = getOrCreateEnv()
        val epLabel = if (isInt8Graph) "CPU-MLAS-INT8-DQMM" else "CPU-MLAS-FP32"
        val createdSessions = ArrayList<OrtSession>(plan.clipSessions)
        try {
            // 并行创建 N 个独立 OrtSession，将冷启动压缩至 ~1 个 Session 的时间
            val loaded = coroutineScope {
                List(plan.clipSessions) {
                    async(Dispatchers.Default) {
                        buildClipSessionOptions(
                            intraThreads = plan.clipIntraThreads,
                            staticBatchSize = staticBatch
                        ).use { opts ->
                            env.createSession(modelFile.absolutePath, opts)
                        }
                    }
                }.awaitAll()
            }
            createdSessions.addAll(loaded)
        } catch (t: Throwable) {
            for (s in createdSessions) runCatching { s.close() }
            throw t
        }

        val newPool = ClipSessionPool(
            sessions = createdSessions,
            isInt8Graph = isInt8Graph,
            intraThreads = plan.clipIntraThreads,
            staticBatchSize = staticBatch,
            epLabel = epLabel
        )
        synchronized(clipLock) {
            clipPool?.closeAll()
            clipPool = newPool
        }
        return newPool
    }

    private fun ensureFaceSession(context: Context, faceIntraThreads: Int): OrtSession? {
        faceSession?.let { return it }
        return synchronized(faceLock) {
            faceSession?.let { return it }
            val env = getOrCreateEnv()
            runCatching {
                val file = AiModelCache.ensureModelFile(context, AiModelCache.ASSET_FACE)
                buildFaceSessionOptions(faceIntraThreads).use { opts ->
                    env.createSession(file.absolutePath, opts).also { faceSession = it }
                }
            }.onFailure {
                AppLog.w("[AI-Scene] Face detector optional load failed: ${it.message}")
            }.getOrNull()
        }
    }

    private fun scheduleIdleRelease() {
        idleReleaseJob?.cancel()
        idleReleaseJob = idleScope.launch {
            delay(IDLE_RELEASE_MS)
            if (activeOps.get() == 0) {
                releaseIdleSessions()
            }
        }
    }

    override suspend fun recognizeText(
        context: Context,
        uri: Uri,
        localPath: String?,
        name: String
    ): OcrResult = withContext(Dispatchers.Default) {
        activeOps.incrementAndGet()
        idleReleaseJob?.cancel()
        val t0 = SystemClock.elapsedRealtime()
        try {
            val appCtx = context.applicationContext ?: context
            val decoded = AiBitmapDecoder.decodeForOcr(appCtx, uri, localPath, maxSidePx = 2048)
                ?: return@withContext OcrResult(
                    fullText = "",
                    blocks = emptyList(),
                    elapsedMs = SystemClock.elapsedRealtime() - t0,
                    error = "Unable to decode image"
                )
            val bmp = decoded.bitmap
            try {
                val env = getOrCreateEnv()
                val (detSession, clsSession, recSession) = ensureOcrSessions(appCtx)
                val vocab = AiModelCache.loadOcrVocab(appCtx)
                val res = OcrEngine.runOcr(env, detSession, clsSession, recSession, vocab, bmp, decoded.formatLabel)
                val totalMs = SystemClock.elapsedRealtime() - t0
                val preview = res.fullText.replace('\n', '|').take(120)
                AppLog.i(
                    "[AI-OCR] done name=$name fmt=${decoded.formatLabel} " +
                        "bmp=${bmp.width}x${bmp.height} blocks=${res.blocks.size} " +
                        "chars=${res.fullText.length} elapsed=${totalMs}ms preview=\"$preview\""
                )
                res.copy(elapsedMs = totalMs)
            } finally {
                runCatching { bmp.recycle() }
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            val totalMs = SystemClock.elapsedRealtime() - t0
            AppLog.e("[AI-OCR] failed name=$name elapsed=${totalMs}ms err=${t.message}")
            OcrResult(
                fullText = "",
                blocks = emptyList(),
                elapsedMs = totalMs,
                error = t.message ?: t.javaClass.simpleName
            )
        } finally {
            if (activeOps.decrementAndGet() <= 0) {
                activeOps.set(0)
                scheduleIdleRelease()
            }
        }
    }

    private class DirectWorkItem(
        val item: MediaItem,
        val decoded: AiBitmapDecoder.DecodedForAi?,
        val directTensor: FloatBuffer?
    )

    private class CompletedWork(
        val item: MediaItem,
        val entry: AiTagStore.AutoBatchEntry,
        val decodeFailed: Boolean,
        val width: Int,
        val height: Int,
        val formatLabel: String,
        val faceScore: Float
    )

    private class DbBatchJob(
        val entries: List<AiTagStore.AutoBatchEntry>,
        val notify: Boolean
    )

    override suspend fun analyzeAll(
        context: Context,
        items: List<MediaItem>,
        onProgress: ((AiAnalysisProgress) -> Unit)?
    ): AiAnalysisProgress = analyzeMutex.withLock {
        val appCtx = context.applicationContext ?: context
        val imageItems = items.filter { it.isImage }
        val total = imageItems.size
        cancelFlag.set(false)

        if (total == 0) {
            val done = AiAnalysisProgress(running = false, total = 0, finished = true)
            _progress.value = done
            onProgress?.invoke(done)
            return@withLock done
        }

        activeOps.incrementAndGet()
        idleReleaseJob?.cancel()
        val startMs = SystemClock.elapsedRealtime()

        try {
            val initial = AiAnalysisProgress(running = true, processed = 0, total = total)
            _progress.value = initial
            onProgress?.invoke(initial)

            withContext(Dispatchers.Default) {
                runCatching { Process.setThreadPriority(Process.THREAD_PRIORITY_DEFAULT) }
                val store = AiTagStore.get(appCtx)
                val cores = DevicePerfTier.cores()
                val mem = readDeviceMem(appCtx)

                // 第 1 步：并行读取增量索引、缩略图无锁目录索引、原型表及 INT8 计算图落地
                val prepStartMs = SystemClock.elapsedRealtime()
                val (analyzedMtimes, v3KeyIndex, promptTable, clipArtifact) = coroutineScope {
                    val mtimeJob = async(Dispatchers.IO) { store.loadAnalyzedMtimes() }
                    val v3Job = async(Dispatchers.IO) { runCatching { ThumbPyrStore.buildV3KeyIndex(appCtx) }.getOrNull() }
                    val promptJob = async(Dispatchers.IO) { AiModelCache.loadPromptTable(appCtx) }
                    val modelJob = async(Dispatchers.IO) { AiModelCache.ensureClipVisionModel(appCtx) }
                    PrepStage1(mtimeJob.await(), v3Job.await(), promptJob.await(), modelJob.await())
                }

                val pendingItems = ArrayList<MediaItem>(total)
                var skipped = 0
                for (item in imageItems) {
                    val existingMtime = analyzedMtimes[item.uri.toString()]
                    if (existingMtime != null && existingMtime == item.dateModified) {
                        skipped++
                    } else {
                        pendingItems.add(item)
                    }
                }

                if (pendingItems.isEmpty() || cancelFlag.get()) {
                    val cancelled = cancelFlag.get()
                    val prepMs = SystemClock.elapsedRealtime() - prepStartMs
                    val elapsed = (SystemClock.elapsedRealtime() - startMs).coerceAtLeast(1L)
                    val stats = store.getStats()
                    AppLog.i(
                        "[AI-Analyze] finish engine=MobileCLIP2-S2-INT8-Pipeline cancelled=$cancelled total=$total " +
                            "analyzed=0 skipped=$skipped thumbHits=0 faceCalls=0 prepMs=$prepMs rewriteMs=${clipArtifact.rewriteMs} " +
                            "albums=${stats.smartAlbumCount} links=${stats.totalTagLinks} elapsed=${elapsed}ms"
                    )
                    val doneState = AiAnalysisProgress(
                        running = false,
                        processed = if (cancelled) 0 else total,
                        skipped = skipped,
                        analyzed = 0,
                        total = total,
                        finished = !cancelled,
                        cancelled = cancelled
                    )
                    _progress.value = doneState
                    onProgress?.invoke(doneState)
                    return@withContext doneState
                }

                // 第 2 步：按物理内存与核心数规划多 Session 并发并并行加载 CLIP Session 池与 Face Session
                var activePlan = AiPipelinePlanner.planAnalysis(
                    cores = cores,
                    totalMemBytes = mem.totalMemBytes,
                    isLowRamDevice = mem.isLowRamDevice,
                    pendingCount = pendingItems.size,
                    isInt8Graph = clipArtifact.isInt8Graph
                )

                val (activeClipPool, faceSess) = coroutineScope {
                    val faceJob = async(Dispatchers.IO) { ensureFaceSession(appCtx, activePlan.faceIntraThreads) }
                    val pool = try {
                        ensureClipSessionPool(
                            context = appCtx,
                            modelFile = clipArtifact.file,
                            isInt8Graph = clipArtifact.isInt8Graph,
                            plan = activePlan
                        )
                    } catch (t: Throwable) {
                        if (clipArtifact.isInt8Graph) {
                            AppLog.w("[AI-Analyze] INT8 CLIP session init failed (${t.message}), falling back to FP32 graph")
                            val origFile = AiModelCache.ensureModelFile(appCtx, AiModelCache.ASSET_CLIP_VISION)
                            activePlan = AiPipelinePlanner.planAnalysis(
                                cores = cores,
                                totalMemBytes = mem.totalMemBytes,
                                isLowRamDevice = mem.isLowRamDevice,
                                pendingCount = pendingItems.size,
                                isInt8Graph = false
                            )
                            ensureClipSessionPool(
                                context = appCtx,
                                modelFile = origFile,
                                isInt8Graph = false,
                                plan = activePlan
                            )
                        } else {
                            throw t
                        }
                    }
                    pool to faceJob.await()
                }
                val prepMs = SystemClock.elapsedRealtime() - prepStartMs

                val env = getOrCreateEnv()
                val sessions = activeClipPool.sessions.take(activePlan.clipSessions)
                val sessionCount = sessions.size
                val decodeWorkers = activePlan.decodeWorkers
                val batchSize = activePlan.clipBatchSize
                val clipIntraThreads = activePlan.clipIntraThreads
                val queueCap = activePlan.queueCapacity
                val epLabel = activeClipPool.epLabel

                AppLog.i(
                    "[AI-Analyze] start total=$total pending=${pendingItems.size} skipped=$skipped " +
                        "ep=$epLabel sessions=$sessionCount intraThreads=$clipIntraThreads batch=$batchSize " +
                        "decodeWorkers=$decodeWorkers queueCap=$queueCap lowRam=${activePlan.isLowRam} " +
                        "totalRamMb=${mem.totalRamMb} cores=$cores v3Index=${v3KeyIndex?.size ?: -1} " +
                        "prepMs=$prepMs rewriteMs=${clipArtifact.rewriteMs}"
                )

                val initialSkipSnap = AiAnalysisProgress(
                    running = true,
                    processed = skipped,
                    skipped = skipped,
                    analyzed = 0,
                    total = total,
                    currentName = pendingItems.first().name
                )
                _progress.value = initialSkipSnap
                onProgress?.invoke(initialSkipSnap)

                val clipInputName = sessions.first().inputNames.first()
                val faceInputName = faceSess?.inputNames?.firstOrNull()
                val directPool = AiPipelinePlanner.DirectFloatBufferPool(
                    floatCount = SceneClassifier.CLIP_TENSOR_FLOATS,
                    maxRetained = queueCap + sessionCount + decodeWorkers
                )

                val workChannel = Channel<DirectWorkItem>(capacity = queueCap)
                val resultChannel = Channel<CompletedWork>(capacity = (queueCap * 2).coerceAtLeast(16))
                val dbChannel = Channel<DbBatchJob>(capacity = 4)

                val nextIndex = AtomicInteger(0)
                val activeProducers = AtomicInteger(decodeWorkers)
                val activeInferWorkers = AtomicInteger(sessionCount)
                val thumbHits = AtomicInteger(0)
                val faceCalls = AtomicInteger(0)
                val decodeNsTotal = AtomicLong(0L)
                val preprocNsTotal = AtomicLong(0L)
                val clipInferNsTotal = AtomicLong(0L)
                val faceInferNsTotal = AtomicLong(0L)
                val idleWaitNsTotal = AtomicLong(0L)
                val dbWriteMsTotal = AtomicLong(0L)

                val decSeq = AtomicInteger(0)
                val decodePool = Executors.newFixedThreadPool(decodeWorkers) { r ->
                    Thread(r, "AI-Decode-${decSeq.incrementAndGet()}").apply {
                        isDaemon = true
                        priority = Thread.NORM_PRIORITY
                    }
                }
                val decodeDispatcher = decodePool.asCoroutineDispatcher()

                val infSeq = AtomicInteger(0)
                val inferPool = Executors.newFixedThreadPool(sessionCount) { r ->
                    Thread(r, "AI-Infer-${infSeq.incrementAndGet()}").apply {
                        isDaemon = true
                        priority = Thread.NORM_PRIORITY
                    }
                }
                val inferDispatcher = inferPool.asCoroutineDispatcher()

                var processed = skipped
                var analyzed = 0
                var failedDecode = 0
                var lastReportAt = 0L
                var lastDbNotifyAt = 0L
                var lastLoggedMilestone = 0
                val pendingDbBatch = ArrayList<AiTagStore.AutoBatchEntry>(DB_BATCH_SIZE)

                try {
                    coroutineScope {
                        // Stage 3: 异步 SQLite WAL 批量提交线程（与解码/推理完全重叠）
                        val dbWriterJob = launch(Dispatchers.IO) {
                            for (job in dbChannel) {
                                val tDb0 = SystemClock.elapsedRealtime()
                                store.saveAutoBatch(job.entries, notify = job.notify)
                                dbWriteMsTotal.addAndGet(SystemClock.elapsedRealtime() - tDb0)
                            }
                        }

                        // Stage 1: 多核并行解码 + Direct FloatBuffer 零拷贝预处理工作池
                        val producerJobs = List(decodeWorkers) {
                            launch(decodeDispatcher) {
                                runCatching { Process.setThreadPriority(Process.THREAD_PRIORITY_DEFAULT) }
                                try {
                                    while (!cancelFlag.get() && isActive) {
                                        val idx = nextIndex.getAndIncrement()
                                        if (idx >= pendingItems.size) break
                                        if (ActiveLoadCoordinator.shouldYield()) {
                                            delay(20L)
                                        }
                                        val item = pendingItems[idx]
                                        var decoded: AiBitmapDecoder.DecodedForAi? = null
                                        var directBuf: FloatBuffer? = null
                                        var sent = false
                                        try {
                                            val tDec0 = System.nanoTime()
                                            decoded = AiBitmapDecoder.decodeForScene(
                                                context = appCtx,
                                                item = item,
                                                maxSidePx = SCENE_DECODE_MAX_SIDE_PX,
                                                v3KeyIndex = v3KeyIndex
                                            )
                                            val tDec1 = System.nanoTime()
                                            decodeNsTotal.addAndGet(tDec1 - tDec0)
                                            if (decoded != null) {
                                                if (decoded.fromThumbCache) thumbHits.incrementAndGet()
                                                directBuf = directPool.acquire()
                                                SceneClassifier.preprocessClipTensorDirect(decoded.bitmap, directBuf)
                                                preprocNsTotal.addAndGet(System.nanoTime() - tDec1)
                                            }
                                            if (cancelFlag.get() || !isActive) break
                                            workChannel.send(DirectWorkItem(item, decoded, directBuf))
                                            sent = true
                                        } catch (ce: CancellationException) {
                                            throw ce
                                        } catch (t: Throwable) {
                                            AppLog.w("[AI-Decode] worker error ${item.name}: ${t.message}")
                                            if (!sent) {
                                                decoded?.bitmap?.let { runCatching { it.recycle() } }
                                                directBuf?.let { directPool.release(it) }
                                                decoded = null
                                                directBuf = null
                                                if (!cancelFlag.get() && isActive) {
                                                    runCatching {
                                                        workChannel.send(DirectWorkItem(item, null, null))
                                                        sent = true
                                                    }
                                                }
                                            }
                                        } finally {
                                            if (!sent) {
                                                decoded?.bitmap?.let { runCatching { it.recycle() } }
                                                directBuf?.let { directPool.release(it) }
                                            }
                                        }
                                    }
                                } finally {
                                    if (activeProducers.decrementAndGet() == 0) {
                                        workChannel.close()
                                    }
                                }
                            }
                        }

                        // Stage 2: N 路独立 OrtSession 数据并行推理（零跨大小核栅栏、零 batch 汇聚气泡）
                        val inferJobs = List(sessionCount) { workerIdx ->
                            val mySession = sessions[workerIdx]
                            launch(inferDispatcher) {
                                runCatching { Process.setThreadPriority(Process.THREAD_PRIORITY_DEFAULT) }
                                val scratch = SceneClassifier.WorkerInferenceScratch(
                                    dim = promptTable.dim,
                                    numTags = promptTable.numTags
                                )
                                try {
                                    while (!cancelFlag.get() && isActive) {
                                        val tWait0 = System.nanoTime()
                                        val work = workChannel.receiveCatching().getOrNull() ?: break
                                        idleWaitNsTotal.addAndGet(System.nanoTime() - tWait0)

                                        val dec = work.decoded
                                        val tensorBuf = work.directTensor
                                        if (dec == null || tensorBuf == null) {
                                            dec?.bitmap?.let { runCatching { it.recycle() } }
                                            tensorBuf?.let { directPool.release(it) }
                                            resultChannel.send(
                                                CompletedWork(
                                                    item = work.item,
                                                    entry = AiTagStore.AutoBatchEntry(
                                                        mediaUri = work.item.uri.toString(),
                                                        mediaKey = work.item.key,
                                                        dateModified = work.item.dateModified,
                                                        tags = emptyList()
                                                    ),
                                                    decodeFailed = true,
                                                    width = 0,
                                                    height = 0,
                                                    formatLabel = "",
                                                    faceScore = 0f
                                                )
                                            )
                                            continue
                                        }

                                        val bmp = dec.bitmap
                                        val bmpW = bmp.width
                                        val bmpH = bmp.height
                                        var faceScore = 0f
                                        var tags: List<Pair<AiTag, Float>> = emptyList()
                                        var failed = false
                                        try {
                                            val tClip0 = System.nanoTime()
                                            SceneClassifier.classifyClipDirectSingle(
                                                env = env,
                                                clipSession = mySession,
                                                clipInputName = clipInputName,
                                                promptTable = promptTable,
                                                directInputBuf = tensorBuf,
                                                scratch = scratch
                                            )
                                            clipInferNsTotal.addAndGet(System.nanoTime() - tClip0)
                                        } catch (t: Throwable) {
                                            AppLog.w("[AI-Infer] CLIP error ${work.item.name}: ${t.message}")
                                            failed = true
                                        } finally {
                                            directPool.release(tensorBuf)
                                        }

                                        try {
                                            if (!failed) {
                                                val isScreenshotMeta = AiHeuristics.isScreenshotByMetadata(
                                                    work.item.name,
                                                    work.item.relativePath
                                                )
                                                val portRaw = if (AiTag.PORTRAIT.ordinal < promptTable.numTags) {
                                                    scratch.tagSims[AiTag.PORTRAIT.ordinal]
                                                } else 0f
                                                if (faceSess != null && faceInputName != null &&
                                                    !isScreenshotMeta && portRaw in 0.145f..0.24f
                                                ) {
                                                    val tFace0 = System.nanoTime()
                                                    faceCalls.incrementAndGet()
                                                    faceScore = runCatching {
                                                        SceneClassifier.detectMaxFaceScore(env, faceSess, faceInputName, bmp)
                                                    }.onFailure {
                                                        AppLog.w("[AI-Face] error ${work.item.name}: ${it.message}")
                                                    }.getOrDefault(0f)
                                                    faceInferNsTotal.addAndGet(System.nanoTime() - tFace0)
                                                }
                                                tags = AiClipScorer.scoreFromTagSimilarities(
                                                    tagScores = scratch.tagSims,
                                                    faceMaxScore = faceScore,
                                                    isScreenshotByMeta = isScreenshotMeta,
                                                    maxTags = 4
                                                )
                                            }
                                        } finally {
                                            runCatching { bmp.recycle() }
                                        }

                                        if (cancelFlag.get() || !isActive) break
                                        resultChannel.send(
                                            CompletedWork(
                                                item = work.item,
                                                entry = AiTagStore.AutoBatchEntry(
                                                    mediaUri = work.item.uri.toString(),
                                                    mediaKey = work.item.key,
                                                    dateModified = work.item.dateModified,
                                                    tags = tags
                                                ),
                                                decodeFailed = failed,
                                                width = bmpW,
                                                height = bmpH,
                                                formatLabel = dec.formatLabel,
                                                faceScore = faceScore
                                            )
                                        )
                                    }
                                } finally {
                                    if (activeInferWorkers.decrementAndGet() == 0) {
                                        resultChannel.close()
                                    }
                                }
                            }
                        }

                        // 轻量聚合与进度回报循环（单协程零锁汇总 -> 批量交 DB 线程）
                        try {
                            for (done in resultChannel) {
                                if (done.decodeFailed) {
                                    failedDecode++
                                } else {
                                    if (analyzed < 20) {
                                        val tagDesc = done.entry.tags.joinToString(",") { (t, c) ->
                                            "${t.id}:${String.format(Locale.US, "%.2f", c)}"
                                        }
                                        AppLog.i(
                                            "[AI-Scene] img=${done.item.name} bmp=${done.width}x${done.height}(${done.formatLabel}) " +
                                                "tags=[$tagDesc] face=${String.format(Locale.US, "%.2f", done.faceScore)}"
                                        )
                                    }
                                    analyzed++
                                }
                                processed++
                                pendingDbBatch.add(done.entry)

                                val now = SystemClock.elapsedRealtime()
                                val isFinalItem = processed >= total
                                if (pendingDbBatch.size >= DB_BATCH_SIZE || (isFinalItem && pendingDbBatch.isNotEmpty())) {
                                    val shouldNotify = isFinalItem || (now - lastDbNotifyAt >= DB_NOTIFY_INTERVAL_MS)
                                    if (shouldNotify) lastDbNotifyAt = now
                                    val flushCopy = ArrayList<AiTagStore.AutoBatchEntry>(pendingDbBatch)
                                    pendingDbBatch.clear()
                                    dbChannel.send(DbBatchJob(flushCopy, notify = shouldNotify))
                                }

                                if (now - lastReportAt >= PROGRESS_INTERVAL_MS || isFinalItem) {
                                    lastReportAt = now
                                    val snap = AiAnalysisProgress(
                                        running = true,
                                        processed = processed,
                                        skipped = skipped,
                                        analyzed = analyzed,
                                        total = total,
                                        currentName = done.item.name
                                    )
                                    _progress.value = snap
                                    onProgress?.invoke(snap)
                                }

                                if (analyzed - lastLoggedMilestone >= MILESTONE_LOG_INTERVAL) {
                                    lastLoggedMilestone = analyzed
                                    val curElapsed = (now - startMs).coerceAtLeast(1L)
                                    val rate = analyzed * 1000.0 / curElapsed
                                    AppLog.i(
                                        "[AI-Analyze] progress analyzed=$analyzed/${pendingItems.size} " +
                                            "elapsed=${curElapsed}ms img/s=${String.format(Locale.US, "%.2f", rate)} " +
                                            "ep=$epLabel sessions=$sessionCount decodeWorkers=$decodeWorkers " +
                                            "idleWaitMs=${idleWaitNsTotal.get() / 1_000_000L}"
                                    )
                                }
                            }
                        } finally {
                            if (cancelFlag.get()) {
                                workChannel.cancel()
                                resultChannel.cancel()
                            } else {
                                workChannel.close()
                            }
                            while (true) {
                                val leftover = workChannel.tryReceive().getOrNull() ?: break
                                leftover.decoded?.bitmap?.let { runCatching { it.recycle() } }
                                leftover.directTensor?.let { directPool.release(it) }
                            }
                            producerJobs.joinAll()
                            inferJobs.joinAll()
                            if (pendingDbBatch.isNotEmpty()) {
                                val flushCopy = ArrayList<AiTagStore.AutoBatchEntry>(pendingDbBatch)
                                pendingDbBatch.clear()
                                dbChannel.send(DbBatchJob(flushCopy, notify = true))
                            }
                            dbChannel.close()
                            dbWriterJob.join()
                        }
                    }
                } finally {
                    directPool.clear()
                    runCatching { decodeDispatcher.close() }
                    runCatching { decodePool.shutdownNow() }
                    runCatching { inferDispatcher.close() }
                    runCatching { inferPool.shutdownNow() }
                }

                val elapsed = (SystemClock.elapsedRealtime() - startMs).coerceAtLeast(1L)
                val cancelled = cancelFlag.get()
                val avgMsPerImg = if (analyzed > 0) elapsed.toDouble() / analyzed else 0.0
                val throughput = analyzed * 1000.0 / elapsed.toDouble()
                val totalRate = processed * 1000.0 / elapsed.toDouble()
                val decodeMs = decodeNsTotal.get() / 1_000_000L
                val preprocMs = preprocNsTotal.get() / 1_000_000L
                val clipMs = clipInferNsTotal.get() / 1_000_000L
                val faceMs = faceInferNsTotal.get() / 1_000_000L
                val idleWaitMs = idleWaitNsTotal.get() / 1_000_000L
                val stats = store.getStats()
                AppLog.i(
                    "[AI-Analyze] finish engine=MobileCLIP2-S2-INT8-Pipeline cancelled=$cancelled total=$total " +
                        "analyzed=$analyzed skipped=$skipped failedDecode=$failedDecode " +
                        "thumbHits=${thumbHits.get()} faceCalls=${faceCalls.get()} " +
                        "ep=$epLabel sessions=$sessionCount intraThreads=$clipIntraThreads batch=$batchSize " +
                        "decodeWorkers=$decodeWorkers prepMs=$prepMs rewriteMs=${clipArtifact.rewriteMs} " +
                        "decodeMs=$decodeMs preprocMs=$preprocMs clipMs=$clipMs faceMs=$faceMs " +
                        "dbMs=${dbWriteMsTotal.get()} idleWaitMs=$idleWaitMs " +
                        "albums=${stats.smartAlbumCount} links=${stats.totalTagLinks} " +
                        "elapsed=${elapsed}ms avgMsPerImg=${String.format(Locale.US, "%.1f", avgMsPerImg)} " +
                        "img/s=${String.format(Locale.US, "%.2f", throughput)} " +
                        "totalRate=${String.format(Locale.US, "%.2f", totalRate)}"
                )
                val finalState = AiAnalysisProgress(
                    running = false,
                    processed = processed,
                    skipped = skipped,
                    analyzed = analyzed,
                    total = total,
                    finished = !cancelled,
                    cancelled = cancelled
                )
                _progress.value = finalState
                onProgress?.invoke(finalState)
                finalState
            }
        } catch (ce: CancellationException) {
            val cur = _progress.value.copy(running = false, cancelled = true)
            _progress.value = cur
            onProgress?.invoke(cur)
            throw ce
        } catch (t: Throwable) {
            AppLog.e("[AI-Analyze] fatal error: ${t.message}")
            val err = _progress.value.copy(
                running = false,
                finished = false,
                errorMessage = t.message ?: t.javaClass.simpleName
            )
            _progress.value = err
            onProgress?.invoke(err)
            err
        } finally {
            if (activeOps.decrementAndGet() <= 0) {
                activeOps.set(0)
                scheduleIdleRelease()
            }
        }
    }

    private data class PrepStage1(
        val analyzedMtimes: Map<String, Long>,
        val v3KeyIndex: ThumbPyrStore.V3KeyIndex?,
        val promptTable: AiClipScorer.PromptTable,
        val clipArtifact: AiModelCache.ClipModelArtifact
    )

    override fun cancelAnalysis() {
        cancelFlag.set(true)
    }

    override fun releaseIdleSessions() {
        synchronized(ocrLock) {
            synchronized(clipLock) {
                synchronized(faceLock) {
                    if (activeOps.get() > 0) return
                    var released = 0
                    ocrDetSession?.let { runCatching { it.close() }; ocrDetSession = null; released++ }
                    ocrClsSession?.let { runCatching { it.close() }; ocrClsSession = null; released++ }
                    ocrRecSession?.let { runCatching { it.close() }; ocrRecSession = null; released++ }
                    clipPool?.let { pool ->
                        released += pool.sessions.size
                        pool.closeAll()
                        clipPool = null
                    }
                    faceSession?.let { runCatching { it.close() }; faceSession = null; released++ }
                    if (released > 0) {
                        AppLog.i("[AI-Mem] Released $released idle ONNX Runtime sessions")
                    }
                }
            }
        }
    }

    companion object {
        private const val SCENE_DECODE_MAX_SIDE_PX = 384
        private const val DB_BATCH_SIZE = 64
        private const val DB_NOTIFY_INTERVAL_MS = 1200L
        private const val MILESTONE_LOG_INTERVAL = 50
        private const val PROGRESS_INTERVAL_MS = 120L
        private const val IDLE_RELEASE_MS = 45_000L
    }
}
