package com.agallary.ai

import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import android.content.Context
import android.net.Uri
import android.os.Process
import android.os.SystemClock
import com.agallary.data.MediaItem
import com.agallary.util.ActiveLoadCoordinator
import com.agallary.util.AppLog
import com.agallary.util.DevicePerfTier
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.async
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
import kotlinx.coroutines.withTimeoutOrNull
import java.util.Locale
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

/**
 * Full 风味纯离线端侧 AI 引擎后端（2.4.2 流水线并行 & 批量推理加速版）：
 * - **视觉语义多标签分类**：Apple MobileCLIP2-S2（无损 FP16）+ 18 类 77 原型嵌入表 + 语义门控 UltraFace RFB-320；
 * - **三段式流水线 + 动态批处理**：多核异步缩略图/原图解码预处理 -> 批量 Direct-Buffer Zero-Copy ORT 推理 -> 异步事务写库，充分调动 SoC 全核并保持低内存与前台流畅；
 * - **全格式离线 OCR**：官方 PP-OCRv5 Mobile（无损 FP16 det + 18,383 字 rec）+ CLS 180° 方向分类器 + 旋转透视矫正；
 * - **内存与低配机优化**：按需懒加载 Session，空闲 45 秒自动关闭全部 Session 释放原生内存。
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

    @Volatile private var ortEnv: OrtEnvironment? = null
    @Volatile private var ocrDetSession: OrtSession? = null
    @Volatile private var ocrClsSession: OrtSession? = null
    @Volatile private var ocrRecSession: OrtSession? = null
    @Volatile private var clipSession: OrtSession? = null
    @Volatile private var faceSession: OrtSession? = null
    @Volatile private var idleReleaseJob: Job? = null

    private fun getOrCreateEnv(): OrtEnvironment {
        return ortEnv ?: synchronized(envLock) {
            ortEnv ?: OrtEnvironment.getEnvironment().also { ortEnv = it }
        }
    }

    private fun buildSessionOptions(
        intraThreads: Int,
        dynamicShape: Boolean,
        allowSpinning: Boolean = true
    ): OrtSession.SessionOptions {
        return OrtSession.SessionOptions().apply {
            // 统一走 ORT 原生 MLAS CPU EP（ARM64 NEON / x86 AVX2），禁用 XNNPACK 以杜绝动态尺寸/动态 batch 模型在 pthreadpool 中的 SIGSEGV；
            // 动态形状 OCR 模型（det/cls/rec）必须关闭 MemoryPattern 与 CPU Arena 并用 BASIC_OPT（仍自动常量折叠 FP16->FP32 权重）
            setOptimizationLevel(
                if (dynamicShape) OrtSession.SessionOptions.OptLevel.BASIC_OPT
                else OrtSession.SessionOptions.OptLevel.ALL_OPT
            )
            setExecutionMode(OrtSession.SessionOptions.ExecutionMode.SEQUENTIAL)
            setIntraOpNumThreads(intraThreads.coerceAtLeast(1))
            setInterOpNumThreads(1)
            setMemoryPatternOptimization(!dynamicShape)
            setCPUArenaAllocator(!dynamicShape)
            if (!allowSpinning) {
                runCatching { addConfigEntry("session.intra_op.allow_spinning", "0") }
            }
            runCatching { setSessionLogLevel(ai.onnxruntime.OrtLoggingLevel.ORT_LOGGING_LEVEL_ERROR) }
        }
    }

    private fun ocrThreadCount(context: Context, maxThreads: Int): Int {
        val lowRam = runCatching { DevicePerfTier.isLowRam(context) }.getOrDefault(false)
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
                buildSessionOptions(ocrThreadCount(context, 4), dynamicShape = true).use { opts ->
                    env.createSession(f.absolutePath, opts).also { ocrDetSession = it }
                }
            }
            val cls = ocrClsSession ?: runCatching {
                val f = AiModelCache.ensureModelFile(context, AiModelCache.ASSET_OCR_CLS)
                buildSessionOptions(ocrThreadCount(context, 2), dynamicShape = true).use { opts ->
                    env.createSession(f.absolutePath, opts).also { ocrClsSession = it }
                }
            }.onFailure {
                AppLog.w("[AI-OCR] Optional CLS model load failed: ${it.message}")
            }.getOrNull()
            val rec = ocrRecSession ?: run {
                val f = AiModelCache.ensureModelFile(context, AiModelCache.ASSET_OCR_REC)
                buildSessionOptions(ocrThreadCount(context, 4), dynamicShape = true).use { opts ->
                    env.createSession(f.absolutePath, opts).also { ocrRecSession = it }
                }
            }
            Triple(det, cls, rec)
        }
    }

    private fun ensureClipSession(context: Context): OrtSession {
        clipSession?.let { return it }
        return synchronized(clipLock) {
            clipSession?.let { return it }
            val env = getOrCreateEnv()
            val lowRam = runCatching { DevicePerfTier.isLowRam(context) }.getOrDefault(false)
            val cores = DevicePerfTier.cores()
            val intraThreads = AiPipelinePlanner.computeClipIntraThreads(cores, lowRam)
            val file = AiModelCache.ensureModelFile(context, AiModelCache.ASSET_CLIP_VISION)
            buildSessionOptions(
                intraThreads = intraThreads,
                dynamicShape = false,
                allowSpinning = !lowRam
            ).use { opts ->
                env.createSession(file.absolutePath, opts).also { clipSession = it }
            }
        }
    }

    private fun ensureFaceSession(context: Context): OrtSession? {
        faceSession?.let { return it }
        return synchronized(faceLock) {
            faceSession?.let { return it }
            val env = getOrCreateEnv()
            val lowRam = runCatching { DevicePerfTier.isLowRam(context) }.getOrDefault(false)
            val cores = DevicePerfTier.cores()
            val intraThreads = AiPipelinePlanner.computeFaceIntraThreads(cores, lowRam)
            runCatching {
                val file = AiModelCache.ensureModelFile(context, AiModelCache.ASSET_FACE)
                buildSessionOptions(
                    intraThreads = intraThreads,
                    dynamicShape = false,
                    allowSpinning = false
                ).use { opts ->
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

    private class DecodedWorkItem(
        val item: MediaItem,
        val decoded: AiBitmapDecoder.DecodedForAi?,
        val clipTensor: FloatArray?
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

                // 并行冷启动：同时读取 DB 增量索引、加载 CLIP/Face Session 与原型表
                val prepStartMs = SystemClock.elapsedRealtime()
                val (analyzedMtimes, clipSess, faceSess, promptTable) = coroutineScope {
                    val mtimeJob = async(Dispatchers.IO) { store.loadAnalyzedMtimes() }
                    val clipJob = async(Dispatchers.IO) { ensureClipSession(appCtx) }
                    val faceJob = async(Dispatchers.IO) { ensureFaceSession(appCtx) }
                    val promptJob = async(Dispatchers.IO) { AiModelCache.loadPromptTable(appCtx) }
                    PrepResources(mtimeJob.await(), clipJob.await(), faceJob.await(), promptJob.await())
                }
                val prepMs = SystemClock.elapsedRealtime() - prepStartMs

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
                    val elapsed = (SystemClock.elapsedRealtime() - startMs).coerceAtLeast(1L)
                    val stats = store.getStats()
                    AppLog.i(
                        "[AI-Analyze] finish engine=MobileCLIP2-S2-HQ-Pipeline cancelled=$cancelled total=$total " +
                            "analyzed=0 skipped=$skipped thumbHits=0 faceCalls=0 prepMs=$prepMs " +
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

                val env = getOrCreateEnv()
                val cores = DevicePerfTier.cores()
                val lowRam = runCatching { DevicePerfTier.isLowRam(appCtx) }.getOrDefault(false)
                val decodeWorkers = AiPipelinePlanner.computeDecodeWorkerCount(cores, lowRam, pendingItems.size)
                val batchSize = AiPipelinePlanner.computeClipBatchSize(lowRam, pendingItems.size)
                val clipIntraThreads = AiPipelinePlanner.computeClipIntraThreads(cores, lowRam)
                val queueCap = AiPipelinePlanner.computeQueueCapacity(batchSize)

                AppLog.i(
                    "[AI-Analyze] start total=$total pending=${pendingItems.size} skipped=$skipped " +
                        "decodeWorkers=$decodeWorkers clipBatch=$batchSize queueCap=$queueCap " +
                        "intraThreads=$clipIntraThreads lowRam=$lowRam ep=CPU-MLAS prepMs=$prepMs"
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

                val clipInputName = clipSess.inputNames.first()
                val faceInputName = faceSess?.inputNames?.firstOrNull()
                val tensorPool = AiPipelinePlanner.TensorBufferPool(
                    floatCount = SceneClassifier.CLIP_TENSOR_FLOATS,
                    maxRetained = queueCap + batchSize
                )
                val batchScratch = SceneClassifier.BatchClipScratch(
                    maxBatch = batchSize,
                    dim = promptTable.dim,
                    numTags = promptTable.numTags
                )

                val workChannel = Channel<DecodedWorkItem>(capacity = queueCap)
                val dbChannel = Channel<DbBatchJob>(capacity = 4)
                val nextIndex = AtomicInteger(0)
                val activeProducers = AtomicInteger(decodeWorkers)
                val producersDone = AtomicBoolean(false)
                val thumbHits = AtomicInteger(0)
                val decodeNsTotal = AtomicLong(0L)
                val dbWriteMsTotal = AtomicLong(0L)

                val workerSeq = AtomicInteger(0)
                val decodePool = Executors.newFixedThreadPool(decodeWorkers) { r ->
                    Thread(r, "AI-Decode-${workerSeq.incrementAndGet()}").apply {
                        isDaemon = true
                        priority = Thread.NORM_PRIORITY
                    }
                }
                val decodeDispatcher = decodePool.asCoroutineDispatcher()

                var processed = skipped
                var analyzed = 0
                var failedDecode = 0
                var faceCalls = 0
                var clipInferMsTotal = 0L
                var faceInferMsTotal = 0L
                var batchesRun = 0
                var lastReportAt = 0L
                var lastDbNotifyAt = 0L
                var lastLoggedMilestone = 0
                var multiBatchEnabled = batchSize > 1
                val pendingDbBatch = ArrayList<AiTagStore.AutoBatchEntry>(DB_BATCH_SIZE)

                try {
                    coroutineScope {
                        // Stage 3: 异步数据库批量提交线程（与解码及推理完全重叠）
                        val dbWriterJob = launch(Dispatchers.IO) {
                            for (job in dbChannel) {
                                val tDb0 = SystemClock.elapsedRealtime()
                                store.saveAutoBatch(job.entries, notify = job.notify)
                                dbWriteMsTotal.addAndGet(SystemClock.elapsedRealtime() - tDb0)
                            }
                        }

                        // Stage 1: 多核并行解码 + 256×256 RGB 预处理工作池
                        val producerJobs = List(decodeWorkers) {
                            launch(decodeDispatcher) {
                                runCatching { Process.setThreadPriority(Process.THREAD_PRIORITY_DEFAULT) }
                                try {
                                    while (!cancelFlag.get() && isActive) {
                                        val idx = nextIndex.getAndIncrement()
                                        if (idx >= pendingItems.size) break
                                        if (ActiveLoadCoordinator.shouldYield()) {
                                            delay(25L)
                                        }
                                        val item = pendingItems[idx]
                                        val tDec0 = System.nanoTime()
                                        var decoded: AiBitmapDecoder.DecodedForAi? = null
                                        var tensor: FloatArray? = null
                                        var sent = false
                                        try {
                                            decoded = AiBitmapDecoder.decodeForScene(appCtx, item, maxSidePx = 512)
                                            if (decoded != null) {
                                                if (decoded.fromThumbCache) thumbHits.incrementAndGet()
                                                tensor = tensorPool.acquire()
                                                SceneClassifier.preprocessClipTensor(decoded.bitmap, tensor)
                                            }
                                            decodeNsTotal.addAndGet(System.nanoTime() - tDec0)
                                            if (cancelFlag.get() || !isActive) break
                                            workChannel.send(DecodedWorkItem(item, decoded, tensor))
                                            sent = true
                                        } catch (ce: CancellationException) {
                                            throw ce
                                        } catch (t: Throwable) {
                                            AppLog.w("[AI-Decode] worker error ${item.name}: ${t.message}")
                                            if (!sent) {
                                                decoded?.bitmap?.let { runCatching { it.recycle() } }
                                                tensor?.let { tensorPool.release(it) }
                                                decoded = null
                                                tensor = null
                                                if (!cancelFlag.get() && isActive) {
                                                    runCatching {
                                                        workChannel.send(DecodedWorkItem(item, null, null))
                                                        sent = true
                                                    }
                                                }
                                            }
                                        } finally {
                                            if (!sent) {
                                                decoded?.bitmap?.let { runCatching { it.recycle() } }
                                                tensor?.let { tensorPool.release(it) }
                                            }
                                        }
                                    }
                                } finally {
                                    if (activeProducers.decrementAndGet() == 0) {
                                        producersDone.set(true)
                                        workChannel.close()
                                    }
                                }
                            }
                        }

                        // Stage 2: 批量 CLIP Zero-Copy ORT 推理 + 按需并发 UltraFace + 打分
                        val batchItems = ArrayList<DecodedWorkItem>(batchSize)
                        val validBatch = ArrayList<DecodedWorkItem>(batchSize)
                        val faceTargets = ArrayList<Int>(batchSize)
                        val faceScoresForValid = FloatArray(batchSize)
                        val validWidths = IntArray(batchSize)
                        val validHeights = IntArray(batchSize)

                        try {
                            while (!cancelFlag.get()) {
                                batchItems.clear()
                                val first = workChannel.receiveCatching().getOrNull() ?: break
                                batchItems.add(first)
                                while (batchItems.size < batchSize && !cancelFlag.get()) {
                                    val immediate = workChannel.tryReceive().getOrNull()
                                    if (immediate != null) {
                                        batchItems.add(immediate)
                                    } else if (producersDone.get()) {
                                        break
                                    } else {
                                        val awaited = withTimeoutOrNull(BATCH_COALESCE_MS) {
                                            workChannel.receiveCatching().getOrNull()
                                        }
                                        if (awaited != null) {
                                            batchItems.add(awaited)
                                        } else {
                                            break
                                        }
                                    }
                                }

                                validBatch.clear()
                                for (w in batchItems) {
                                    if (w.decoded != null && w.clipTensor != null) {
                                        validBatch.add(w)
                                    } else {
                                        pendingDbBatch.add(
                                            AiTagStore.AutoBatchEntry(
                                                mediaUri = w.item.uri.toString(),
                                                mediaKey = w.item.key,
                                                dateModified = w.item.dateModified,
                                                tags = emptyList()
                                            )
                                        )
                                        failedDecode++
                                        processed++
                                    }
                                }

                                if (validBatch.isNotEmpty()) {
                                    val validCount = validBatch.size
                                    for (b in 0 until validCount) {
                                        val w = validBatch[b]
                                        batchScratch.putSlice(b, w.clipTensor!!)
                                        tensorPool.release(w.clipTensor)
                                    }

                                    val tClip0 = SystemClock.elapsedRealtime()
                                    val runBatchSize = if (multiBatchEnabled) validCount else 1
                                    var batchRanOk = false
                                    if (runBatchSize > 1) {
                                        try {
                                            SceneClassifier.classifyClipBatch(
                                                env = env,
                                                clipSession = clipSess,
                                                clipInputName = clipInputName,
                                                promptTable = promptTable,
                                                batchSize = validCount,
                                                scratch = batchScratch
                                            )
                                            batchRanOk = true
                                        } catch (t: Throwable) {
                                            AppLog.w("[AI-Analyze] Batch CLIP failed (batch=$validCount), fallback batch=1: ${t.message}")
                                            multiBatchEnabled = false
                                        }
                                    }
                                    if (!batchRanOk) {
                                        // 兼容兜底：若设备不支持动态 batch，逐个切片以 batch=1 推理
                                        val sliceBuf = FloatArray(SceneClassifier.CLIP_TENSOR_FLOATS)
                                        for (b in 0 until validCount) {
                                            if (b > 0) {
                                                batchScratch.batchDirectBuf.position(b * SceneClassifier.CLIP_TENSOR_FLOATS)
                                                batchScratch.batchDirectBuf.get(sliceBuf, 0, SceneClassifier.CLIP_TENSOR_FLOATS)
                                                batchScratch.putSlice(0, sliceBuf)
                                            }
                                            SceneClassifier.classifyClipBatch(
                                                env = env,
                                                clipSession = clipSess,
                                                clipInputName = clipInputName,
                                                promptTable = promptTable,
                                                batchSize = 1,
                                                scratch = batchScratch
                                            )
                                            if (b > 0) {
                                                batchScratch.tagSimsBatch[0].copyInto(batchScratch.tagSimsBatch[b])
                                            }
                                        }
                                    }
                                    clipInferMsTotal += SystemClock.elapsedRealtime() - tClip0
                                    batchesRun++

                                    // 仅对人像边界样本运行 UltraFace，其余样本立即回收 Bitmap
                                    faceTargets.clear()
                                    for (b in 0 until validCount) {
                                        faceScoresForValid[b] = 0f
                                        val w = validBatch[b]
                                        val bmp = w.decoded!!.bitmap
                                        validWidths[b] = bmp.width
                                        validHeights[b] = bmp.height
                                        val sims = batchScratch.tagSimsBatch[b]
                                        val isScreenshotMeta = AiHeuristics.isScreenshotByMetadata(
                                            w.item.name,
                                            w.item.relativePath
                                        )
                                        val portRaw = if (AiTag.PORTRAIT.ordinal < promptTable.numTags) {
                                            sims[AiTag.PORTRAIT.ordinal]
                                        } else 0f
                                        if (faceSess != null && faceInputName != null &&
                                            !isScreenshotMeta && portRaw in 0.145f..0.24f
                                        ) {
                                            faceTargets.add(b)
                                        } else {
                                            runCatching { bmp.recycle() }
                                        }
                                    }

                                    if (faceTargets.isNotEmpty() && faceSess != null && faceInputName != null) {
                                        val tFace0 = SystemClock.elapsedRealtime()
                                        faceCalls += faceTargets.size
                                        if (faceTargets.size == 1 || decodeWorkers <= 1) {
                                            for (b in faceTargets) {
                                                val bmp = validBatch[b].decoded!!.bitmap
                                                faceScoresForValid[b] = try {
                                                    SceneClassifier.detectMaxFaceScore(env, faceSess, faceInputName, bmp)
                                                } catch (t: Throwable) {
                                                    AppLog.w("[AI-Face] error ${validBatch[b].item.name}: ${t.message}")
                                                    0f
                                                } finally {
                                                    runCatching { bmp.recycle() }
                                                }
                                            }
                                        } else {
                                            val faceJobs = faceTargets.map { b ->
                                                async(decodeDispatcher) {
                                                    val bmp = validBatch[b].decoded!!.bitmap
                                                    val score = try {
                                                        SceneClassifier.detectMaxFaceScore(env, faceSess, faceInputName, bmp)
                                                    } catch (t: Throwable) {
                                                        AppLog.w("[AI-Face] error ${validBatch[b].item.name}: ${t.message}")
                                                        0f
                                                    } finally {
                                                        runCatching { bmp.recycle() }
                                                    }
                                                    b to score
                                                }
                                            }
                                            for (job in faceJobs) {
                                                val (b, score) = job.await()
                                                faceScoresForValid[b] = score
                                            }
                                        }
                                        faceInferMsTotal += SystemClock.elapsedRealtime() - tFace0
                                    }

                                    for (b in 0 until validCount) {
                                        val w = validBatch[b]
                                        val isScreenshotMeta = AiHeuristics.isScreenshotByMetadata(
                                            w.item.name,
                                            w.item.relativePath
                                        )
                                        val tags = AiClipScorer.scoreFromTagSimilarities(
                                            tagScores = batchScratch.tagSimsBatch[b],
                                            faceMaxScore = faceScoresForValid[b],
                                            isScreenshotByMeta = isScreenshotMeta,
                                            maxTags = 4
                                        )
                                        if (analyzed < 20) {
                                            val tagDesc = tags.joinToString(",") { (t, c) ->
                                                "${t.id}:${String.format(Locale.US, "%.2f", c)}"
                                            }
                                            AppLog.i(
                                                "[AI-Scene] img=${w.item.name} bmp=${validWidths[b]}x${validHeights[b]}(${w.decoded!!.formatLabel}) " +
                                                    "tags=[$tagDesc] face=${String.format(Locale.US, "%.2f", faceScoresForValid[b])}"
                                            )
                                        }
                                        pendingDbBatch.add(
                                            AiTagStore.AutoBatchEntry(
                                                mediaUri = w.item.uri.toString(),
                                                mediaKey = w.item.key,
                                                dateModified = w.item.dateModified,
                                                tags = tags
                                            )
                                        )
                                        analyzed++
                                        processed++
                                    }
                                }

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
                                    val lastName = batchItems.last().item.name
                                    val snap = AiAnalysisProgress(
                                        running = true,
                                        processed = processed,
                                        skipped = skipped,
                                        analyzed = analyzed,
                                        total = total,
                                        currentName = lastName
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
                                            "elapsed=${curElapsed}ms throughput=${String.format(Locale.US, "%.2f", rate)} img/s " +
                                            "workers=$decodeWorkers batch=$batchSize"
                                    )
                                }
                            }
                        } finally {
                            if (cancelFlag.get()) {
                                workChannel.cancel()
                            } else {
                                workChannel.close()
                            }
                            while (true) {
                                val leftover = workChannel.tryReceive().getOrNull() ?: break
                                leftover.decoded?.bitmap?.let { runCatching { it.recycle() } }
                                leftover.tensorPoolRelease(tensorPool)
                            }
                            producerJobs.joinAll()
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
                    tensorPool.clear()
                    runCatching { decodeDispatcher.close() }
                    runCatching { decodePool.shutdownNow() }
                }

                val elapsed = (SystemClock.elapsedRealtime() - startMs).coerceAtLeast(1L)
                val cancelled = cancelFlag.get()
                val avgMs = if (analyzed > 0) elapsed / analyzed else 0L
                val throughput = analyzed * 1000.0 / elapsed.toDouble()
                val totalRate = processed * 1000.0 / elapsed.toDouble()
                val avgDecodeMs = if (analyzed > 0) decodeNsTotal.get() / 1_000_000.0 / analyzed else 0.0
                val stats = store.getStats()
                AppLog.i(
                    "[AI-Analyze] finish engine=MobileCLIP2-S2-HQ-Pipeline cancelled=$cancelled total=$total " +
                        "analyzed=$analyzed skipped=$skipped failedDecode=$failedDecode " +
                        "thumbHits=${thumbHits.get()} faceCalls=$faceCalls " +
                        "workers=$decodeWorkers batch=$batchSize intraThreads=$clipIntraThreads ep=CPU-MLAS " +
                        "batches=$batchesRun prepMs=$prepMs avgDecodeMs=${String.format(Locale.US, "%.2f", avgDecodeMs)} " +
                        "clipMs=$clipInferMsTotal faceMs=$faceInferMsTotal dbMs=${dbWriteMsTotal.get()} " +
                        "albums=${stats.smartAlbumCount} links=${stats.totalTagLinks} " +
                        "elapsed=${elapsed}ms avg=${avgMs}ms/img " +
                        "throughput=${String.format(Locale.US, "%.2f", throughput)} img/s " +
                        "totalRate=${String.format(Locale.US, "%.2f", totalRate)} img/s"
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

    private fun DecodedWorkItem.tensorPoolRelease(pool: AiPipelinePlanner.TensorBufferPool) {
        clipTensor?.let { pool.release(it) }
    }

    private data class PrepResources(
        val analyzedMtimes: Map<String, Long>,
        val clipSession: OrtSession,
        val faceSession: OrtSession?,
        val promptTable: AiClipScorer.PromptTable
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
                    clipSession?.let { runCatching { it.close() }; clipSession = null; released++ }
                    faceSession?.let { runCatching { it.close() }; faceSession = null; released++ }
                    if (released > 0) {
                        AppLog.i("[AI-Mem] Released $released idle ONNX Runtime sessions")
                    }
                }
            }
        }
    }

    companion object {
        private const val DB_BATCH_SIZE = 48
        private const val DB_NOTIFY_INTERVAL_MS = 1200L
        private const val BATCH_COALESCE_MS = 6L
        private const val MILESTONE_LOG_INTERVAL = 50
        private const val PROGRESS_INTERVAL_MS = 120L
        private const val IDLE_RELEASE_MS = 45_000L
    }
}
