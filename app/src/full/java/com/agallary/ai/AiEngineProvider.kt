package com.agallary.ai

import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import android.content.Context
import android.net.Uri
import android.os.Process
import android.os.SystemClock
import com.agallary.data.MediaItem
import com.agallary.util.AppLog
import com.agallary.util.DevicePerfTier
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/**
 * Full 风味纯离线端侧 AI 引擎后端（2.4.1 全面升级）：
 * - **视觉语义多标签分类**：Apple MobileCLIP2-S0（无损 FP16）+ 18 类 77 原型嵌入表 + 语义门控 UltraFace RFB-320；
 * - **全格式离线 OCR**：官方 PP-OCRv5 Mobile（无损 FP16 det + 18,383 字 rec）+ CLS 180° 方向分类器 + 旋转透视矫正；
 * - **内存与低配机优化**：按需懒加载 Session，内置 XNNPACK CPU 加速，空闲 45 秒自动关闭全部 Session 释放原生内存。
 */
internal object AiEngineProvider {
    val backend: AiEngineBackend = FullAiBackend()
}

internal class FullAiBackend : AiEngineBackend {

    override val isAvailable: Boolean = true

    private val _progress = MutableStateFlow(AiAnalysisProgress())
    override val analysisProgress: StateFlow<AiAnalysisProgress> = _progress.asStateFlow()

    private val idleScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val sessionLock = Any()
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
        return ortEnv ?: synchronized(sessionLock) {
            ortEnv ?: OrtEnvironment.getEnvironment().also { ortEnv = it }
        }
    }

    private fun buildSessionOptions(
        context: Context,
        maxThreads: Int,
        dynamicShape: Boolean
    ): OrtSession.SessionOptions {
        val lowRam = runCatching { DevicePerfTier.isLowRam(context) }.getOrDefault(false)
        val cores = Runtime.getRuntime().availableProcessors().coerceAtLeast(2)
        val intraThreads = if (lowRam) {
            minOf(2, maxThreads)
        } else {
            minOf(maxThreads, maxOf(2, cores / 2))
        }
        return OrtSession.SessionOptions().apply {
            // 统一走 ORT 原生 MLAS CPU EP（ARM64 NEON / x86 AVX2），禁用 XNNPACK 以杜绝动态尺寸模型在 pthreadpool 中的 SIGSEGV；
            // 动态形状 OCR 模型（det/cls/rec）必须关闭 MemoryPattern 与 CPU Arena 并用 BASIC_OPT（仍自动常量折叠 FP16->FP32 权重）
            setOptimizationLevel(
                if (dynamicShape) OrtSession.SessionOptions.OptLevel.BASIC_OPT
                else OrtSession.SessionOptions.OptLevel.ALL_OPT
            )
            setIntraOpNumThreads(intraThreads)
            setInterOpNumThreads(1)
            setMemoryPatternOptimization(!dynamicShape)
            setCPUArenaAllocator(!dynamicShape)
            runCatching { setSessionLogLevel(ai.onnxruntime.OrtLoggingLevel.ORT_LOGGING_LEVEL_ERROR) }
        }
    }

    private fun ensureOcrSessions(context: Context): Triple<OrtSession, OrtSession?, OrtSession> {
        val d = ocrDetSession
        val c = ocrClsSession
        val r = ocrRecSession
        if (d != null && r != null) return Triple(d, c, r)
        return synchronized(sessionLock) {
            val env = getOrCreateEnv()
            val det = ocrDetSession ?: run {
                val f = AiModelCache.ensureModelFile(context, AiModelCache.ASSET_OCR_DET)
                buildSessionOptions(context, maxThreads = 4, dynamicShape = true).use { opts ->
                    env.createSession(f.absolutePath, opts).also { ocrDetSession = it }
                }
            }
            val cls = ocrClsSession ?: runCatching {
                val f = AiModelCache.ensureModelFile(context, AiModelCache.ASSET_OCR_CLS)
                buildSessionOptions(context, maxThreads = 2, dynamicShape = true).use { opts ->
                    env.createSession(f.absolutePath, opts).also { ocrClsSession = it }
                }
            }.onFailure {
                AppLog.w("[AI-OCR] Optional CLS model load failed: ${it.message}")
            }.getOrNull()
            val rec = ocrRecSession ?: run {
                val f = AiModelCache.ensureModelFile(context, AiModelCache.ASSET_OCR_REC)
                buildSessionOptions(context, maxThreads = 4, dynamicShape = true).use { opts ->
                    env.createSession(f.absolutePath, opts).also { ocrRecSession = it }
                }
            }
            Triple(det, cls, rec)
        }
    }

    private fun ensureSceneSessions(context: Context): Pair<OrtSession, OrtSession?> {
        val c = clipSession
        val f = faceSession
        if (c != null && f != null) return c to f
        return synchronized(sessionLock) {
            val env = getOrCreateEnv()
            val clip = clipSession ?: run {
                val file = AiModelCache.ensureModelFile(context, AiModelCache.ASSET_CLIP_VISION)
                buildSessionOptions(context, maxThreads = 4, dynamicShape = false).use { opts ->
                    env.createSession(file.absolutePath, opts).also { clipSession = it }
                }
            }
            val face = faceSession ?: runCatching {
                val file = AiModelCache.ensureModelFile(context, AiModelCache.ASSET_FACE)
                buildSessionOptions(context, maxThreads = 2, dynamicShape = false).use { opts ->
                    env.createSession(file.absolutePath, opts).also { faceSession = it }
                }
            }.onFailure {
                AppLog.w("[AI-Scene] Face detector optional load failed: ${it.message}")
            }.getOrNull()
            clip to face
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
                runCatching { Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND) }
                val store = AiTagStore.get(appCtx)
                val analyzedMtimes = store.loadAnalyzedMtimes()
                val env = getOrCreateEnv()
                val (clipSess, faceSess) = ensureSceneSessions(appCtx)
                val promptTable = AiModelCache.loadPromptTable(appCtx)

                var processed = 0
                var skipped = 0
                var analyzed = 0
                var thumbHits = 0
                var lastReportAt = 0L
                val pendingBatch = ArrayList<AiTagStore.AutoBatchEntry>(BATCH_FLUSH_SIZE)

                for (item in imageItems) {
                    if (cancelFlag.get()) break

                    val uriStr = item.uri.toString()
                    val existingMtime = analyzedMtimes[uriStr]
                    if (existingMtime != null && existingMtime == item.dateModified) {
                        skipped++
                        processed++
                    } else {
                        val decoded = AiBitmapDecoder.decodeForScene(appCtx, item, maxSidePx = 512)
                        if (decoded != null) {
                            if (decoded.fromThumbCache) thumbHits++
                            val bmp = decoded.bitmap
                            val bw = bmp.width
                            val bh = bmp.height
                            val detail = try {
                                SceneClassifier.classify(env, clipSess, promptTable, faceSess, bmp, item)
                            } catch (t: Throwable) {
                                AppLog.w("[AI-Scene] classify error ${item.name}: ${t.message}")
                                SceneClassifier.ClassificationDetail(emptyList(), 0f)
                            } finally {
                                runCatching { bmp.recycle() }
                            }
                            if (analyzed < 30) {
                                val tagDesc = detail.tags.joinToString(",") { (t, c) ->
                                    "${t.id}:${String.format(Locale.US, "%.2f", c)}"
                                }
                                AppLog.i(
                                    "[AI-Scene] img=${item.name} bmp=${bw}x${bh}(${decoded.formatLabel}) " +
                                        "tags=[$tagDesc] face=${String.format(Locale.US, "%.2f", detail.faceMaxScore)}"
                                )
                            }
                            pendingBatch.add(
                                AiTagStore.AutoBatchEntry(
                                    mediaUri = uriStr,
                                    mediaKey = item.key,
                                    dateModified = item.dateModified,
                                    tags = detail.tags
                                )
                            )
                            analyzed++
                        } else {
                            pendingBatch.add(
                                AiTagStore.AutoBatchEntry(
                                    mediaUri = uriStr,
                                    mediaKey = item.key,
                                    dateModified = item.dateModified,
                                    tags = emptyList()
                                )
                            )
                        }
                        processed++

                        if (pendingBatch.size >= BATCH_FLUSH_SIZE) {
                            store.saveAutoBatch(pendingBatch, notify = true)
                            pendingBatch.clear()
                        }
                    }

                    val now = SystemClock.elapsedRealtime()
                    if (now - lastReportAt >= PROGRESS_INTERVAL_MS || processed == total) {
                        lastReportAt = now
                        val snap = AiAnalysisProgress(
                            running = true,
                            processed = processed,
                            skipped = skipped,
                            analyzed = analyzed,
                            total = total,
                            currentName = item.name
                        )
                        _progress.value = snap
                        onProgress?.invoke(snap)
                    }
                }

                if (pendingBatch.isNotEmpty()) {
                    store.saveAutoBatch(pendingBatch, notify = true)
                    pendingBatch.clear()
                }

                val elapsed = (SystemClock.elapsedRealtime() - startMs).coerceAtLeast(1L)
                val cancelled = cancelFlag.get()
                val avgMs = if (analyzed > 0) elapsed / analyzed else 0L
                val stats = store.getStats()
                AppLog.i(
                    "[AI-Analyze] finish engine=MobileCLIP2-S2-HQ cancelled=$cancelled total=$total " +
                        "analyzed=$analyzed skipped=$skipped thumb512Hits=$thumbHits " +
                        "albums=${stats.smartAlbumCount} links=${stats.totalTagLinks} " +
                        "elapsed=${elapsed}ms avg=${avgMs}ms/img"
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

    override fun cancelAnalysis() {
        cancelFlag.set(true)
    }

    override fun releaseIdleSessions() {
        synchronized(sessionLock) {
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

    companion object {
        private const val BATCH_FLUSH_SIZE = 16
        private const val PROGRESS_INTERVAL_MS = 120L
        private const val IDLE_RELEASE_MS = 45_000L
    }
}
