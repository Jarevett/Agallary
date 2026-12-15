package com.agallary

import com.agallary.ai.AiAnalysisProgress
import com.agallary.ai.AiClipScorer
import com.agallary.ai.AiEngine
import com.agallary.ai.AiHeuristics
import com.agallary.ai.AiMediaTag
import com.agallary.ai.AiPipelinePlanner
import com.agallary.ai.AiTag
import com.agallary.ai.AiTagMapping
import com.agallary.ai.OcrPostProcess
import com.agallary.ai.OcrResult
import com.agallary.ai.OcrTextBlock
import com.agallary.ai.OnnxInt8GraphRewriter
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.GZIPInputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs

/**
 * Agallary 2.4.0 / 2.4.1 端侧 AI 引擎纯 JVM 单元测试（兼容 `testFullDebugUnitTest` 与 `testLiteDebugUnitTest`）：
 * - 18 大场景标签字典完整性与 10 国语言/同义词搜索映射；
 * - MobileCLIP2-S0 二进制浮点16多原型嵌入表解码、自适应 Z-Score 多标签打分与语义门控 UltraFace 防误报；
 * - 兼容层 ImageNet-1k 聚合与截图/文档/夜景/天空像素启发式及 50MP 防 OOM 降采样规划；
 * - PP-OCRv5 DBNet 凸包最小外接旋转矩形 (`MinAreaRect`)、面积周长比 `unclip`、双线性透视拉直、180° 翻转与 CTC 贪婪解码；
 * - Full / Lite 双风味隔离契约校验。
 */
class AiEngine240Test {

    @Test
    fun taxonomy_has18UniqueTagsAndRoundTripsIds() {
        assertEquals(18, AiTag.entries.size)
        val ids = AiTag.entries.map { it.id }.toSet()
        assertEquals(18, ids.size)
        val orders = AiTag.entries.map { it.sortOrder }.toSet()
        assertEquals(18, orders.size)
        for (tag in AiTag.entries) {
            assertEquals(tag, AiTag.fromId(tag.id))
            assertEquals(tag, AiTag.fromId(" ${tag.id.uppercase()} "))
        }
        assertNull(AiTag.fromId("non_existent_tag"))
    }

    @Test
    fun queryTokenMatching_supports10LanguagesAndAliases() {
        assertTrue(AiTag.PORTRAIT in AiTag.matchQueryToken("人像"))
        assertTrue(AiTag.PORTRAIT in AiTag.matchQueryToken("自拍"))
        assertTrue(AiTag.FOOD in AiTag.matchQueryToken("美食"))
        assertTrue(AiTag.FOOD in AiTag.matchQueryToken("火锅"))
        assertTrue(AiTag.DRINK in AiTag.matchQueryToken("咖啡"))
        assertTrue(AiTag.PET in AiTag.matchQueryToken("猫"))
        assertTrue(AiTag.SCREENSHOT in AiTag.matchQueryToken("截屏"))
        assertTrue(AiTag.DOCUMENT in AiTag.matchQueryToken("发票"))
        assertTrue(AiTag.WATER in AiTag.matchQueryToken("海边"))
        assertTrue(AiTag.SKY in AiTag.matchQueryToken("晚霞"))
        assertTrue(AiTag.LANDSCAPE in AiTag.matchQueryToken("landscape"))
        assertTrue(AiTag.ARCHITECTURE in AiTag.matchQueryToken("Architecture"))
        assertTrue(AiTag.PORTRAIT in AiTag.matchQueryToken("ポートレート"))
        assertTrue(AiTag.FOOD in AiTag.matchQueryToken("음식"))
        assertTrue(AiTag.NIGHT in AiTag.matchQueryToken("ночь"))
        assertTrue(AiTag.VEHICLE in AiTag.matchQueryToken("автомобиль"))
        assertTrue(AiTag.PLANT in AiTag.matchQueryToken("pflanze"))
        assertTrue(AiTag.WATER in AiTag.matchQueryToken("playa"))
        assertTrue(AiTag.PORTRAIT in AiTag.matchQueryToken("بورتريه"))
        assertTrue(AiTag.TECH in AiTag.matchQueryToken("tecnologia"))
        assertTrue(AiTag.matchQueryToken("").isEmpty())
        assertTrue(AiTag.matchQueryToken("   ").isEmpty())
        assertTrue(AiTag.matchQueryToken("xyzzy_unknown_token").isEmpty())
    }

    @Test
    fun clipScorer_parsesFloat16BinaryTableAndComputesMaxPrototypeSimilarities() {
        // 验证 IEEE-754 FP16 解码精度（0.0, 1.0, -0.5, 0.25）
        assertEquals(0.0f, AiClipScorer.float16ToFloat32(0x0000), 1e-6f)
        assertEquals(1.0f, AiClipScorer.float16ToFloat32(0x3C00), 1e-6f)
        assertEquals(-0.5f, AiClipScorer.float16ToFloat32(0xB800), 1e-6f)
        assertEquals(0.25f, AiClipScorer.float16ToFloat32(0x3400), 1e-6f)

        // 构造 2 原型、4 维的 ACLP 二进制嵌入表（proto0 -> PORTRAIT [1,0,0,0], proto1 -> FOOD [0,1,0,0]）
        val buf = ByteBuffer.allocate(12 + 2 + 2 * 4 * 2).order(ByteOrder.LITTLE_ENDIAN)
        buf.put('A'.code.toByte()).put('C'.code.toByte()).put('L'.code.toByte()).put('P'.code.toByte())
        buf.putShort(1) // version
        buf.putShort(18) // numTags
        buf.putShort(4) // dim
        buf.putShort(2) // numProtos
        buf.put(AiTag.PORTRAIT.ordinal.toByte())
        buf.put(AiTag.FOOD.ordinal.toByte())
        // proto 0 = [1.0, 0, 0, 0]
        buf.putShort(0x3C00.toShort()).putShort(0).putShort(0).putShort(0)
        // proto 1 = [0, 1.0, 0, 0]
        buf.putShort(0).putShort(0x3C00.toShort()).putShort(0).putShort(0)

        val table = AiClipScorer.parsePromptTable(buf.array())
        assertEquals(18, table.numTags)
        assertEquals(4, table.dim)
        assertEquals(2, table.numProtos)

        // 传入未归一化图像向量 [2.0, 0.0, 0.0, 0.0] -> L2 归一化后应与 PORTRAIT 相似度 1.0、FOOD 为 0.0
        val sims = AiClipScorer.computeTagSimilarities(floatArrayOf(2.0f, 0.0f, 0.0f, 0.0f), table)
        assertEquals(1.0f, sims[AiTag.PORTRAIT.ordinal], 1e-5f)
        assertEquals(0.0f, sims[AiTag.FOOD.ordinal], 1e-5f)
    }

    @Test
    fun clipScorer_multiLabelScoringAndGatedUltraFaceSuppressesFalsePortraits() {
        // 场景 1：拉面美食（FOOD=0.285, PORTRAIT=0.097），即使 UltraFace 误报 0.94 也绝不能打上「人像」
        val ramenSims = FloatArray(18) { 0.10f }
        ramenSims[AiTag.FOOD.ordinal] = 0.285f
        ramenSims[AiTag.DRINK.ordinal] = 0.133f
        val ramenRes = AiClipScorer.scoreFromTagSimilarities(ramenSims, faceMaxScore = 0.94f)
        val ramenTags = ramenRes.map { it.first }
        assertTrue("Ramen must be FOOD", AiTag.FOOD in ramenTags)
        assertFalse("Gated UltraFace must NOT falsely tag ramen as PORTRAIT", AiTag.PORTRAIT in ramenTags)

        // 场景 2：宠物狗（PET=0.248, ANIMAL=0.210）应同时归入宠物与动物，且不受 UltraFace 0.89 误导
        val dogSims = FloatArray(18) { 0.11f }
        dogSims[AiTag.PET.ordinal] = 0.248f
        dogSims[AiTag.ANIMAL.ordinal] = 0.210f
        dogSims[AiTag.PORTRAIT.ordinal] = 0.163f
        val dogRes = AiClipScorer.scoreFromTagSimilarities(dogSims, faceMaxScore = 0.89f)
        val dogTags = dogRes.map { it.first }
        assertTrue(AiTag.PET in dogTags)
        assertTrue(AiTag.ANIMAL in dogTags)
        assertFalse("Dog must NOT be misclassified as PORTRAIT", AiTag.PORTRAIT in dogTags)

        // 场景 3：城市夜景（NIGHT=0.277, ARCHITECTURE=0.253）多标签双命中
        val nightSims = FloatArray(18) { 0.12f }
        nightSims[AiTag.NIGHT.ordinal] = 0.277f
        nightSims[AiTag.ARCHITECTURE.ordinal] = 0.253f
        val nightRes = AiClipScorer.scoreFromTagSimilarities(nightSims)
        val nightTags = nightRes.map { it.first }
        assertTrue(AiTag.NIGHT in nightTags)
        assertTrue(AiTag.ARCHITECTURE in nightTags)

        // 场景 4：远景人物照（PORTRAIT=0.185 略低于主阈值，无美食/宠物反驳，UltraFace=0.95 确认人像）
        val candidSims = FloatArray(18) { 0.11f }
        candidSims[AiTag.LANDSCAPE.ordinal] = 0.230f
        candidSims[AiTag.PORTRAIT.ordinal] = 0.185f
        val candidRes = AiClipScorer.scoreFromTagSimilarities(candidSims, faceMaxScore = 0.95f)
        val candidTags = candidRes.map { it.first }
        assertTrue(AiTag.LANDSCAPE in candidTags)
        assertTrue("Valid human portrait with face=0.95 and plausible CLIP prior must be confirmed", AiTag.PORTRAIT in candidTags)

        // 场景 5：实拍手持手机照片（主类 TECH）不应被误附加「截图」，而真实截屏仍正常命中
        val phoneHandSims = FloatArray(18) { 0.10f }
        phoneHandSims[AiTag.TECH.ordinal] = 0.255f
        phoneHandSims[AiTag.SCREENSHOT.ordinal] = 0.205f
        val phoneHandTags = AiClipScorer.scoreFromTagSimilarities(phoneHandSims, isScreenshotByMeta = false).map { it.first }
        assertTrue(AiTag.TECH in phoneHandTags)
        assertFalse("Camera photo of phone must NOT be mis-tagged as SCREENSHOT", AiTag.SCREENSHOT in phoneHandTags)

        // 场景 6：均匀噪声不误标任何标签
        val noiseSims = FloatArray(18) { 0.12f }
        assertTrue(AiClipScorer.scoreFromTagSimilarities(noiseSims).isEmpty())
    }

    @Test
    fun multiLabelAggregation_legacyImageNetMapperRemainsIntact() {
        val logits = FloatArray(1000) { -5f }
        logits[207] = 12f // golden retriever
        val tags = AiTagMapping.aggregate(logits)
        val tagSet = tags.map { it.first }.toSet()
        assertTrue(AiTag.PET in tagSet)
        assertTrue(AiTag.ANIMAL in tagSet)
    }

    @Test
    fun heuristics_detectsScreenshotDocumentNightSkyAndAntiOomScaling() {
        assertTrue(AiHeuristics.isScreenshotByMetadata("Screenshot_20261207.png", "Pictures/Screenshots/"))
        assertFalse(AiHeuristics.isScreenshotByMetadata("IMG_20261207_120000.jpg", "DCIM/Camera/"))

        val w = 64
        val h = 64
        val nightPx = IntArray(w * h) { 0xFF0A0D14.toInt() }
        for (y in 20..36 step 4) for (x in 12..52 step 6) nightPx[y * w + x] = 0xFFFFD840.toInt()
        assertTrue(AiHeuristics.analyzePixels(nightPx, w, h, origWidth = 4000, origHeight = 3000).nightScore >= 0.58f)

        assertEquals(16, AiHeuristics.computeSafeSampleSize(8192, 6144, 320))
        assertEquals(4, AiHeuristics.computeSafeSampleSize(8192, 6144, 1600))
        val (sw, sh) = AiHeuristics.computeScaledSize(8000, 6000, 2048)
        assertEquals(2048, sw)
        assertEquals(1536, sh)
    }

    @Test
    fun ocrPostProcess_minAreaRectUnclipWarpRotate180AndCtcDecode() {
        // 1. 测试倾斜文本条（约 20° 倾斜）在 DBNet 概率图中的凸包 MinAreaRect + unclip 检出与双线性透视拉直
        val w = 96
        val h = 96
        val prob = FloatArray(w * h)
        // 绘制一条倾斜 ~18° 的亮带（长 50px, 宽 8px）
        val cosA = 0.951f
        val sinA = 0.309f
        for (u in -24..24) {
            for (v in -4..4) {
                val px = (48 + u * cosA - v * sinA).toInt()
                val py = (48 + u * sinA + v * cosA).toInt()
                if (px in 0 until w && py in 0 until h) {
                    prob[py * w + px] = 0.92f
                }
            }
        }
        val quads = OcrPostProcess.extractQuadsFromProbMap(prob, w, h, origW = 960, origH = 960)
        assertEquals("Should detect exactly 1 tilted text quad", 1, quads.size)
        val q = quads[0]
        // 旋转外接框应保持紧凑长条形态（长边远大于短边），而非膨胀成大正方形！
        assertTrue("Oriented quad must stay slim (edgeW=${q.edgeWidth}, edgeH=${q.edgeHeight})", q.edgeWidth > q.edgeHeight * 2.2f)

        // 2. 验证双线性透视采样与原地 180° 翻转
        val src = IntArray(40 * 40) { idx ->
            val y = idx / 40
            if (y < 20) 0xFFFF0000.toInt() else 0xFF0000FF.toInt()
        }
        val flatQuad = OcrPostProcess.QuadBox(4f, 10f, 36f, 10f, 36f, 30f, 4f, 30f, 0.95f)
        val (warped, ww, wh) = OcrPostProcess.warpQuadToArgb(src, 40, 40, flatQuad)
        assertTrue(ww >= 30 && wh >= 18)
        // 顶部应为红色、底部应为蓝色
        assertTrue(((warped[ww / 2] ushr 16) and 0xFF) > 200)
        assertTrue((warped[(wh - 1) * ww + ww / 2] and 0xFF) > 200)
        // 180° 翻转后顶部变蓝、底部变红
        OcrPostProcess.rotate180InPlace(warped)
        assertTrue((warped[ww / 2] and 0xFF) > 200)
        assertTrue(((warped[(wh - 1) * ww + ww / 2] ushr 16) and 0xFF) > 200)

        // 3. 验证 PP-OCRv5 18,383+ 词表 CTC 贪婪解码与按行排版
        val vocab = arrayOf("", "端", "侧", "繁", "體", "A", "I", " ")
        val seq = intArrayOf(0, 1, 1, 0, 2, 3, 4, 7, 5, 5, 6, 0)
        val probs = FloatArray(seq.size * vocab.size) { 0.01f }
        for (t in seq.indices) probs[t * vocab.size + seq[t]] = 0.95f
        val decoded = OcrPostProcess.ctcGreedyDecode(probs, seq.size, vocab.size, vocab)
        assertNotNull(decoded)
        assertEquals("端侧繁體 AI", decoded!!.first)
        assertTrue(abs(decoded.second - 0.95f) < 0.01f)

        val formatted = OcrPostProcess.formatLines(
            listOf(
                OcrTextBlock("Hello", 0.95f, 0.05f, 0.10f, 0.25f, 0.20f),
                OcrTextBlock("World", 0.96f, 0.28f, 0.10f, 0.50f, 0.20f),
                OcrTextBlock("端侧识别", 0.97f, 0.05f, 0.45f, 0.40f, 0.55f)
            )
        )
        assertEquals("Hello World\n端侧识别", formatted)
    }

    @Test
    fun flavorIsolation_andModelContractsMatchBuildConfig() {
        assertEquals(BuildConfig.ENABLE_AI, AiEngine.isAvailable)
        val p = AiAnalysisProgress(running = true, processed = 25, total = 100)
        assertEquals(0.25f, p.fraction, 0.0001f)
        assertFalse(OcrResult("", emptyList(), 10L).hasText)
        assertTrue(OcrResult("测试", emptyList(), 10L).hasText)
        val manualTag = AiMediaTag(AiTag.PORTRAIT, confidence = 1.0f, isManual = true)
        assertTrue(manualTag.isManual)
        assertEquals(AiTag.PORTRAIT, manualTag.tag)
    }

    @Test
    fun pipelinePlanner_scalesConcurrencyWithCoresAndLowRamGuardrails() {
        // Normal RAM saturates multi-core SoCs without oversubscribing tiny batches
        assertEquals(2, AiPipelinePlanner.computeDecodeWorkerCount(cores = 2, isLowRam = false, pendingCount = 100))
        assertEquals(4, AiPipelinePlanner.computeDecodeWorkerCount(cores = 4, isLowRam = false, pendingCount = 100))
        assertEquals(6, AiPipelinePlanner.computeDecodeWorkerCount(cores = 8, isLowRam = false, pendingCount = 100))
        assertEquals(6, AiPipelinePlanner.computeDecodeWorkerCount(cores = 12, isLowRam = false, pendingCount = 100))
        assertEquals(2, AiPipelinePlanner.computeDecodeWorkerCount(cores = 8, isLowRam = false, pendingCount = 2))

        // Low RAM caps decode workers, batch size, and intra-op threads to prevent OOM
        assertEquals(2, AiPipelinePlanner.computeDecodeWorkerCount(cores = 8, isLowRam = true, pendingCount = 100))
        assertEquals(1, AiPipelinePlanner.computeDecodeWorkerCount(cores = 1, isLowRam = true, pendingCount = 100))
        assertEquals(4, AiPipelinePlanner.computeClipBatchSize(isLowRam = true, pendingCount = 100))
        assertEquals(8, AiPipelinePlanner.computeClipBatchSize(isLowRam = false, pendingCount = 100))
        assertEquals(3, AiPipelinePlanner.computeClipBatchSize(isLowRam = false, pendingCount = 3))

        assertEquals(4, AiPipelinePlanner.computeClipIntraThreads(cores = 4, isLowRam = false))
        assertEquals(8, AiPipelinePlanner.computeClipIntraThreads(cores = 8, isLowRam = false))
        assertEquals(2, AiPipelinePlanner.computeClipIntraThreads(cores = 8, isLowRam = true))
        assertEquals(1, AiPipelinePlanner.computeFaceIntraThreads(cores = 8, isLowRam = true))
        assertEquals(2, AiPipelinePlanner.computeFaceIntraThreads(cores = 8, isLowRam = false))
        assertEquals(24, AiPipelinePlanner.computeQueueCapacity(batchSize = 8))
        assertEquals(12, AiPipelinePlanner.computeQueueCapacity(batchSize = 4))
    }

    @Test
    fun tensorBufferPool_reusesBuffersAcrossConcurrentWorkersWithoutLeaks() {
        val floatCount = 128
        val pool = AiPipelinePlanner.TensorBufferPool(floatCount = floatCount, maxRetained = 4)
        val first = pool.acquire()
        assertEquals(floatCount, first.size)
        pool.release(first)
        assertEquals(1, pool.pooledCount())
        val reused = pool.acquire()
        assertTrue("Expected exact same buffer instance to be reused", first === reused)

        // Mismatched sizes are safely ignored
        pool.release(FloatArray(64))
        assertEquals(0, pool.pooledCount())
        pool.release(reused)

        // Concurrent acquire/release stress across 6 threads
        val threads = 6
        val iters = 250
        val latch = java.util.concurrent.CountDownLatch(threads)
        val errors = java.util.concurrent.atomic.AtomicInteger(0)
        val executor = java.util.concurrent.Executors.newFixedThreadPool(threads)
        try {
            repeat(threads) { tid ->
                executor.execute {
                    try {
                        for (iter in 0 until iters) {
                            val buf = pool.acquire()
                            if (buf.size != floatCount) {
                                errors.incrementAndGet()
                            } else {
                                buf[0] = (tid * 1000 + iter).toFloat()
                                buf[floatCount - 1] = buf[0]
                                if (buf[0] != buf[floatCount - 1]) errors.incrementAndGet()
                            }
                            pool.release(buf)
                        }
                    } catch (_: Throwable) {
                        errors.incrementAndGet()
                    } finally {
                        latch.countDown()
                    }
                }
            }
            assertTrue(latch.await(10, java.util.concurrent.TimeUnit.SECONDS))
            assertEquals(0, errors.get())
            assertTrue("Pool size must remain bounded <= maxRetained", pool.pooledCount() in 1..4)
        } finally {
            executor.shutdownNow()
        }
    }

    @Test
    fun clipScorer_batchedOffsetSimilaritiesAndConcurrentScoringMatchSingleImage() {
        val dim = 4
        val buf = ByteBuffer.allocate(12 + 3 + 3 * dim * 2).order(ByteOrder.LITTLE_ENDIAN)
        buf.put('A'.code.toByte()).put('C'.code.toByte()).put('L'.code.toByte()).put('P'.code.toByte())
        buf.putShort(1) // version
        buf.putShort(18) // numTags
        buf.putShort(dim.toShort()) // dim
        buf.putShort(3) // numProtos
        buf.put(AiTag.PORTRAIT.ordinal.toByte())
        buf.put(AiTag.FOOD.ordinal.toByte())
        buf.put(AiTag.LANDSCAPE.ordinal.toByte())
        // proto 0 = [1, 0, 0, 0], proto 1 = [0, 1, 0, 0], proto 2 = [0, 0, 1, 0]
        buf.putShort(0x3C00.toShort()).putShort(0).putShort(0).putShort(0)
        buf.putShort(0).putShort(0x3C00.toShort()).putShort(0).putShort(0)
        buf.putShort(0).putShort(0).putShort(0x3C00.toShort()).putShort(0)
        val table = AiClipScorer.parsePromptTable(buf.array())

        // Batched embeddings [3, 4] flattened
        val batchedEmbeddings = floatArrayOf(
            3.0f, 0.0f, 0.0f, 0.0f,
            0.0f, 5.0f, 0.0f, 0.0f,
            0.0f, 0.0f, 2.0f, 0.0f
        )
        val outSims = FloatArray(table.numTags)
        val normScratch = FloatArray(dim)

        val expectedTags = arrayOf(AiTag.PORTRAIT, AiTag.FOOD, AiTag.LANDSCAPE)
        for (b in 0 until 3) {
            AiClipScorer.computeTagSimilaritiesInto(batchedEmbeddings, b * dim, table, outSims, normScratch)
            val single = AiClipScorer.computeTagSimilarities(
                batchedEmbeddings.copyOfRange(b * dim, (b + 1) * dim),
                table
            )
            for (i in single.indices) {
                assertEquals(single[i], outSims[i], 1e-6f)
            }
            val scored = AiClipScorer.scoreFromTagSimilarities(outSims)
            assertEquals(listOf(expectedTags[b]), scored.map { it.first })
        }

        // Concurrent ThreadLocal scoring verification across threads
        val threads = 4
        val latch = java.util.concurrent.CountDownLatch(threads)
        val errors = java.util.concurrent.atomic.AtomicInteger(0)
        val executor = java.util.concurrent.Executors.newFixedThreadPool(threads)
        try {
            repeat(threads) { tid ->
                executor.execute {
                    try {
                        val localOut = FloatArray(table.numTags)
                        val localNorm = FloatArray(dim)
                        for (iter in 0 until 100) {
                            val b = (tid + iter) % 3
                            AiClipScorer.computeTagSimilaritiesInto(batchedEmbeddings, b * dim, table, localOut, localNorm)
                            val res = AiClipScorer.scoreFromTagSimilarities(localOut)
                            if (res.size != 1 || res[0].first != expectedTags[b]) {
                                errors.incrementAndGet()
                            }
                        }
                    } catch (_: Throwable) {
                        errors.incrementAndGet()
                    } finally {
                        latch.countDown()
                    }
                }
            }
            assertTrue(latch.await(10, java.util.concurrent.TimeUnit.SECONDS))
            assertEquals(0, errors.get())
        } finally {
            executor.shutdownNow()
        }
    }

    @Test
    fun v244_planAnalysis_usesPhysicalRamNotHeapLimitAndScalesMultiSessionConcurrency() {
        val gib = 1024L * 1024L * 1024L

        // 1. Physical RAM low-RAM detection must NOT falsely trigger on 3GB/6GB/8GB/12GB devices
        assertTrue(AiPipelinePlanner.isLowRamForAi(2L * gib, isLowRamDevice = false))
        assertTrue(AiPipelinePlanner.isLowRamForAi(8L * gib, isLowRamDevice = true))
        assertFalse(AiPipelinePlanner.isLowRamForAi(3L * gib, isLowRamDevice = false))
        assertFalse(AiPipelinePlanner.isLowRamForAi(6L * gib, isLowRamDevice = false))
        assertFalse(AiPipelinePlanner.isLowRamForAi(12L * gib, isLowRamDevice = false))

        // 2. True low-RAM (2 GiB) stays safe at 1 session
        val lowPlan = AiPipelinePlanner.planAnalysis(
            cores = 4,
            totalMemBytes = 2L * gib,
            isLowRamDevice = false,
            pendingCount = 500,
            isInt8Graph = true
        )
        assertTrue(lowPlan.isLowRam)
        assertEquals(1, lowPlan.clipSessions)
        assertEquals(2, lowPlan.clipIntraThreads)
        assertEquals(1, lowPlan.clipBatchSize)
        assertEquals(2, lowPlan.decodeWorkers)

        // 3. 3 GiB 4-core emulator / budget device -> 3 concurrent INT8 sessions x 1 thread
        val emuPlan = AiPipelinePlanner.planAnalysis(
            cores = 4,
            totalMemBytes = 3_050L * 1024L * 1024L,
            isLowRamDevice = false,
            pendingCount = 1000,
            isInt8Graph = true
        )
        assertFalse(emuPlan.isLowRam)
        assertEquals(3, emuPlan.clipSessions)
        assertEquals(1, emuPlan.clipIntraThreads)
        assertEquals(1, emuPlan.clipBatchSize)
        assertEquals(4, emuPlan.decodeWorkers)

        // 4. 6+ GiB 8-core flagship/tablet (e.g. SM-X610 / Snapdragon 8 Gen 3) -> 6 concurrent INT8 sessions x 1 thread
        val flagshipPlan = AiPipelinePlanner.planAnalysis(
            cores = 8,
            totalMemBytes = 8L * gib,
            isLowRamDevice = false,
            pendingCount = 2000,
            isInt8Graph = true
        )
        assertFalse(flagshipPlan.isLowRam)
        assertEquals(6, flagshipPlan.clipSessions)
        assertEquals(1, flagshipPlan.clipIntraThreads)
        assertEquals(1, flagshipPlan.clipBatchSize)
        assertEquals(6, flagshipPlan.decodeWorkers)

        // 5. 4.5 GiB 8-core mid-range -> 4 sessions x 2 threads (saturates all 8 cores within ~380MB RSS)
        val midPlan = AiPipelinePlanner.planAnalysis(
            cores = 8,
            totalMemBytes = (4.5 * gib).toLong(),
            isLowRamDevice = false,
            pendingCount = 500,
            isInt8Graph = true
        )
        assertFalse(midPlan.isLowRam)
        assertEquals(4, midPlan.clipSessions)
        assertEquals(2, midPlan.clipIntraThreads)
        assertEquals(1, midPlan.clipBatchSize)

        // 6. Small pending batch never over-spawns sessions or decoders
        val tinyPlan = AiPipelinePlanner.planAnalysis(
            cores = 8,
            totalMemBytes = 8L * gib,
            isLowRamDevice = false,
            pendingCount = 2,
            isInt8Graph = true
        )
        assertEquals(2, tinyPlan.clipSessions)
        assertEquals(2, tinyPlan.decodeWorkers)

        // 7. FP32 fallback stays conservative on 3 GiB RAM
        val fp32Fallback = AiPipelinePlanner.planAnalysis(
            cores = 4,
            totalMemBytes = 3_050L * 1024L * 1024L,
            isLowRamDevice = false,
            pendingCount = 100,
            isInt8Graph = false
        )
        assertEquals(1, fp32Fallback.clipSessions)
    }

    @Test
    fun v244_directFloatBufferPool_reusesDirectNativeBuffersSafely() {
        val floatCount = 256
        val pool = AiPipelinePlanner.DirectFloatBufferPool(floatCount = floatCount, maxRetained = 4)
        val first = pool.acquire()
        assertTrue(first.isDirect)
        assertEquals(floatCount, first.capacity())
        first.put(0, 42.5f)
        pool.release(first)
        assertEquals(1, pool.pooledCount())

        val reused = pool.acquire()
        assertTrue("Expected exact same Direct FloatBuffer instance to be reused", first === reused)
        assertEquals(0, reused.position())
        assertEquals(floatCount, reused.limit())

        // Non-direct or mismatched-size buffers are safely ignored
        pool.release(java.nio.FloatBuffer.allocate(floatCount))
        assertEquals(0, pool.pooledCount())
        pool.release(reused)
        assertEquals(1, pool.pooledCount())
    }

    @Test
    fun v244_onnxInt8GraphRewriter_rewritesRealMobileClip2AssetTo94ConvAnd8MatMul() {
        val candidates = listOf(
            File("src/full/assets/ai/mc2_s2_vision.onnx.gz"),
            File("app/src/full/assets/ai/mc2_s2_vision.onnx.gz")
        )
        val assetFile = candidates.firstOrNull { it.isFile } ?: return
        val rawModel = GZIPInputStream(assetFile.inputStream().buffered()).use { it.readBytes() }
        val baos = ByteArrayOutputStream(rawModel.size + 256 * 1024)
        val stats = OnnxInt8GraphRewriter.rewrite(rawModel, baos)
        assertEquals("Expected all 94 INT8 1x1 Convs to rewrite to MatMulInteger", 94, stats.conv1x1Rewritten)
        assertEquals("Expected all 8 INT8 MatMuls to rewrite to MatMulInteger", 8, stats.matMulRewritten)
        val rewrittenBytes = baos.toByteArray()
        assertEquals(rewrittenBytes.size.toLong(), stats.outputBytes)
        assertTrue("Rewritten model must remain compact (~36MB), got ${rewrittenBytes.size}", rewrittenBytes.size in 35_000_000..42_000_000)
        // Verify rewritten protobuf contains DynamicQuantizeLinear and MatMulInteger ops
        val asciiSample = String(rewrittenBytes, 0, minOf(rewrittenBytes.size, 4_000_000), Charsets.ISO_8859_1)
        assertTrue("Rewritten graph must emit DynamicQuantizeLinear", asciiSample.contains("DynamicQuantizeLinear"))
        assertTrue("Rewritten graph must emit MatMulInteger", asciiSample.contains("MatMulInteger"))
    }
}
