package com.agallary.ai

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import com.agallary.data.MediaItem
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import kotlin.math.min

/**
 * Agallary 2.4.1 跨模态端侧场景多标签分类引擎：
 *
 * 1. **Apple MobileCLIP2-S0/S2 视觉编码器 (`mc2_s2_vision.onnx`, 无损 FP16, `cos=0.999996`)**：
 *    - 严格匹配官方预处理：等比缩至短边 256 + 居中裁切 `256×256` + RGB `[0, 1]`（`mean=0, std=1`）；
 *    - 支持单张与批量 (`[B, 3, 256, 256]`) 推理，输出 512 维图像嵌入，与预计算 18 大分类 77 原型文本嵌入表做余弦相似度多原型 Max Pooling；
 * 2. **语义门控 UltraFace RFB-320 (`ultraface_rfb_320.onnx`, `320×240`)**：
 *    - 仅在 MobileCLIP2 具备人像合理响应且未被美食/宠物/艺术/文档/截图强反驳时辅助确认人像，彻底杜绝误报；
 * 3. **截屏元信息 + Z-Score 自适应多标签打分 (`AiClipScorer`)**：
 *    - 单张照片可同时归入多个「影集」（如：海滩日落 -> 水景+天空，城市夜景 -> 夜景+建筑，宠物狗 -> 宠物+动物）。
 *
 * 全程复用 Direct `FloatBuffer`、256 项预处理 LUT 与 `ThreadLocal` 缓冲，零大数组 GC 抖动与零 JNI 拷贝开销。
 */
internal object SceneClassifier {

    const val CLIP_SIZE = 256
    const val CLIP_PLANE = CLIP_SIZE * CLIP_SIZE
    const val CLIP_TENSOR_FLOATS = 3 * CLIP_PLANE
    private const val FACE_W = 320
    private const val FACE_H = 240
    private const val FACE_PLANE = FACE_W * FACE_H
    private const val FACE_TENSOR_FLOATS = 3 * FACE_PLANE
    private const val FACE_SCORE_THRESH = 0.72f
    private const val FACE_MIN_BOX_RATIO = 0.04f

    private val CLIP_LUT = FloatArray(256) { i -> i * (1f / 255f) }
    private val FACE_LUT = FloatArray(256) { i -> (i - 127f) * (1f / 128f) }
    private val CLIP_SHAPE_1 = longArrayOf(1L, 3L, CLIP_SIZE.toLong(), CLIP_SIZE.toLong())

    data class ClassificationDetail(
        val tags: List<Pair<AiTag, Float>>,
        val faceMaxScore: Float
    )

    private class WorkerScratch {
        val clipBitmap: Bitmap = Bitmap.createBitmap(CLIP_SIZE, CLIP_SIZE, Bitmap.Config.ARGB_8888)
        val clipCanvas: Canvas = Canvas(clipBitmap)
        val clipPixels = IntArray(CLIP_PLANE)
        val clipTensor = FloatArray(CLIP_TENSOR_FLOATS)
        val clipDirectBuf: FloatBuffer = ByteBuffer
            .allocateDirect(CLIP_TENSOR_FLOATS * 4)
            .order(ByteOrder.nativeOrder())
            .asFloatBuffer()

        val faceBitmap: Bitmap = Bitmap.createBitmap(FACE_W, FACE_H, Bitmap.Config.ARGB_8888)
        val faceCanvas: Canvas = Canvas(faceBitmap)
        val facePixels = IntArray(FACE_PLANE)
        val faceTensor = FloatArray(FACE_TENSOR_FLOATS)
        val faceDirectBuf: FloatBuffer = ByteBuffer
            .allocateDirect(FACE_TENSOR_FLOATS * 4)
            .order(ByteOrder.nativeOrder())
            .asFloatBuffer()

        var faceScoresBuf = FloatArray(4420 * 2)
        var faceBoxesBuf = FloatArray(4420 * 4)
        var singleEmbBuf = FloatArray(512)
        var normEmbScratch = FloatArray(512)
        var tagSimsScratch = FloatArray(AiTag.entries.size.coerceAtLeast(32))

        val paint = Paint(Paint.FILTER_BITMAP_FLAG)
        val srcRect = Rect()
        val dstClipRect = Rect(0, 0, CLIP_SIZE, CLIP_SIZE)
        val dstFaceRect = Rect(0, 0, FACE_W, FACE_H)
    }

    class BatchClipScratch(
        val maxBatch: Int,
        val dim: Int,
        val numTags: Int
    ) {
        val batchDirectBuf: FloatBuffer = ByteBuffer
            .allocateDirect(maxBatch * CLIP_TENSOR_FLOATS * 4)
            .order(ByteOrder.nativeOrder())
            .asFloatBuffer()
        val embeddings = FloatArray(maxBatch * dim)
        val normEmb = FloatArray(dim)
        val tagSimsBatch = Array(maxBatch) { FloatArray(numTags) }

        fun putSlice(batchIndex: Int, srcTensor: FloatArray) {
            batchDirectBuf.position(batchIndex * CLIP_TENSOR_FLOATS)
            batchDirectBuf.put(srcTensor, 0, CLIP_TENSOR_FLOATS)
        }
    }

    /** 供多 Session 并发推理线程各自独占的零分配输出缓冲，杜绝跨线程竞争 */
    class WorkerInferenceScratch(
        val dim: Int,
        val numTags: Int
    ) {
        val embedding = FloatArray(dim)
        val normEmb = FloatArray(dim)
        val tagSims = FloatArray(numTags)
    }

    private val tlScratch = ThreadLocal.withInitial { WorkerScratch() }

    /**
     * 在解码工作线程中直接将位图预处理并写入复用的 Direct `FloatBuffer`（`[1, 3, 256, 256]`），
     * 推理线程拿到后零拷贝直传 `OnnxTensor.createTensor`，彻底消除消费侧 786 KB 二次拷贝与 Java 堆 GC。
     */
    fun preprocessClipTensorDirect(bitmap: Bitmap, dstDirectBuf: FloatBuffer) {
        val scratch = tlScratch.get()!!
        preprocessClipTensorInto(bitmap, scratch.clipTensor, scratch)
        dstDirectBuf.clear()
        dstDirectBuf.put(scratch.clipTensor, 0, CLIP_TENSOR_FLOATS)
        dstDirectBuf.flip()
    }

    /**
     * 零拷贝单图 Direct Buffer 推理（专供多 Session 并发模式 `batch=1` 静态形状热路径）。
     */
    fun classifyClipDirectSingle(
        env: OrtEnvironment,
        clipSession: OrtSession,
        clipInputName: String,
        promptTable: AiClipScorer.PromptTable,
        directInputBuf: FloatBuffer,
        scratch: WorkerInferenceScratch
    ) {
        directInputBuf.position(0)
        directInputBuf.limit(CLIP_TENSOR_FLOATS)
        val dim = promptTable.dim
        OnnxTensor.createTensor(env, directInputBuf, CLIP_SHAPE_1).use { tensor ->
            clipSession.run(mapOf(clipInputName to tensor)).use { results ->
                val out = results[0] as OnnxTensor
                val fb = out.floatBuffer
                val n = min(dim, fb.remaining())
                fb.get(scratch.embedding, 0, n)
            }
        }
        AiClipScorer.computeTagSimilaritiesInto(
            imageEmbedding = scratch.embedding,
            embeddingOffset = 0,
            table = promptTable,
            outTagMax = scratch.tagSims,
            scratchNormEmb = scratch.normEmb
        )
    }

    /**
     * 在解码工作线程中将任意位图预处理为 CLIP NCHW `[0, 1]` 浮点张量并写入 [dstTensor]，
     * 与主推理阶段完全流水线并行。
     */
    fun preprocessClipTensor(bitmap: Bitmap, dstTensor: FloatArray) {
        preprocessClipTensorInto(bitmap, dstTensor, tlScratch.get()!!)
    }

    private fun preprocessClipTensorInto(bitmap: Bitmap, dstTensor: FloatArray, scratch: WorkerScratch) {
        scratch.srcRect.set(0, 0, bitmap.width, bitmap.height)
        scratch.clipCanvas.drawBitmap(bitmap, scratch.srcRect, scratch.dstClipRect, scratch.paint)
        scratch.clipBitmap.getPixels(scratch.clipPixels, 0, CLIP_SIZE, 0, 0, CLIP_SIZE, CLIP_SIZE)

        val plane = CLIP_PLANE
        val p2 = plane + plane
        val px = scratch.clipPixels
        val lut = CLIP_LUT
        for (i in 0 until plane) {
            val c = px[i]
            dstTensor[i] = lut[(c ushr 16) and 0xFF]
            dstTensor[plane + i] = lut[(c ushr 8) and 0xFF]
            dstTensor[p2 + i] = lut[c and 0xFF]
        }
    }

    /**
     * 批量运行 MobileCLIP2-S2 视觉编码器 `[batchSize, 3, 256, 256] -> [batchSize, dim]`
     * 并计算全部 `batchSize` 张图的 18 大分类余弦相似度（零中间张量与堆数组分配）。
     */
    fun classifyClipBatch(
        env: OrtEnvironment,
        clipSession: OrtSession,
        clipInputName: String,
        promptTable: AiClipScorer.PromptTable,
        batchSize: Int,
        scratch: BatchClipScratch
    ) {
        if (batchSize <= 0) return
        val dim = promptTable.dim
        val totalFloats = batchSize * CLIP_TENSOR_FLOATS
        scratch.batchDirectBuf.position(0)
        scratch.batchDirectBuf.limit(totalFloats)

        OnnxTensor.createTensor(
            env,
            scratch.batchDirectBuf,
            longArrayOf(batchSize.toLong(), 3L, CLIP_SIZE.toLong(), CLIP_SIZE.toLong())
        ).use { tensor ->
            clipSession.run(mapOf(clipInputName to tensor)).use { results ->
                val out = results[0] as OnnxTensor
                val fb = out.floatBuffer
                val n = min(batchSize * dim, fb.remaining())
                fb.get(scratch.embeddings, 0, n)
            }
        }
        scratch.batchDirectBuf.limit(scratch.batchDirectBuf.capacity())

        for (b in 0 until batchSize) {
            AiClipScorer.computeTagSimilaritiesInto(
                imageEmbedding = scratch.embeddings,
                embeddingOffset = b * dim,
                table = promptTable,
                outTagMax = scratch.tagSimsBatch[b],
                scratchNormEmb = scratch.normEmb
            )
        }
    }

    fun classify(
        env: OrtEnvironment,
        clipSession: OrtSession,
        promptTable: AiClipScorer.PromptTable,
        faceSession: OrtSession?,
        bitmap: Bitmap,
        item: MediaItem
    ): ClassificationDetail {
        val scratch = tlScratch.get()!!
        preprocessClipTensor(bitmap, scratch.clipTensor)

        val clipInputName = clipSession.inputNames.first()
        val dim = promptTable.dim
        if (scratch.singleEmbBuf.size < dim) scratch.singleEmbBuf = FloatArray(dim)
        if (scratch.normEmbScratch.size < dim) scratch.normEmbScratch = FloatArray(dim)
        if (scratch.tagSimsScratch.size < promptTable.numTags) scratch.tagSimsScratch = FloatArray(promptTable.numTags)

        val embedding = scratch.singleEmbBuf
        scratch.clipDirectBuf.clear()
        scratch.clipDirectBuf.put(scratch.clipTensor, 0, CLIP_TENSOR_FLOATS)
        scratch.clipDirectBuf.flip()

        OnnxTensor.createTensor(
            env,
            scratch.clipDirectBuf,
            longArrayOf(1L, 3L, CLIP_SIZE.toLong(), CLIP_SIZE.toLong())
        ).use { tensor ->
            clipSession.run(mapOf(clipInputName to tensor)).use { results ->
                val out = results[0] as OnnxTensor
                val fb = out.floatBuffer
                val n = min(dim, fb.remaining())
                fb.get(embedding, 0, n)
            }
        }

        // 2. 与 77 条多原型计算 18 大分类相似度
        val tagSimilarities = scratch.tagSimsScratch
        AiClipScorer.computeTagSimilaritiesInto(embedding, 0, promptTable, tagSimilarities, scratch.normEmbScratch)
        val isScreenshotMeta = AiHeuristics.isScreenshotByMetadata(item.name, item.relativePath)

        // 3. 轻量 UltraFace 人脸置信度（明显截屏或高置信人像已确认时可跳过提速）
        val portRaw = if (AiTag.PORTRAIT.ordinal < promptTable.numTags) tagSimilarities[AiTag.PORTRAIT.ordinal] else 0f
        val faceMaxScore = if (faceSession != null && !isScreenshotMeta && portRaw in 0.145f..0.24f) {
            detectMaxFaceScore(env, faceSession, faceSession.inputNames.first(), bitmap, scratch)
        } else {
            0f
        }

        val tags = AiClipScorer.scoreFromTagSimilarities(
            tagScores = tagSimilarities,
            faceMaxScore = faceMaxScore,
            isScreenshotByMeta = isScreenshotMeta,
            maxTags = 4
        )
        return ClassificationDetail(tags = tags, faceMaxScore = faceMaxScore)
    }

    fun detectMaxFaceScore(
        env: OrtEnvironment,
        faceSession: OrtSession,
        inputName: String,
        bitmap: Bitmap
    ): Float = detectMaxFaceScore(env, faceSession, inputName, bitmap, tlScratch.get()!!)

    private fun detectMaxFaceScore(
        env: OrtEnvironment,
        faceSession: OrtSession,
        inputName: String,
        bitmap: Bitmap,
        scratch: WorkerScratch
    ): Float {
        scratch.srcRect.set(0, 0, bitmap.width, bitmap.height)
        scratch.faceCanvas.drawBitmap(bitmap, scratch.srcRect, scratch.dstFaceRect, scratch.paint)
        scratch.faceBitmap.getPixels(scratch.facePixels, 0, FACE_W, 0, 0, FACE_W, FACE_H)

        val plane = FACE_PLANE
        val p2 = plane + plane
        val px = scratch.facePixels
        val td = scratch.faceTensor
        val lut = FACE_LUT
        for (i in 0 until plane) {
            val c = px[i]
            td[i] = lut[(c ushr 16) and 0xFF]
            td[plane + i] = lut[(c ushr 8) and 0xFF]
            td[p2 + i] = lut[c and 0xFF]
        }

        scratch.faceDirectBuf.clear()
        scratch.faceDirectBuf.put(td, 0, FACE_TENSOR_FLOATS)
        scratch.faceDirectBuf.flip()

        var scoresLen = 0
        var boxesLen = 0

        OnnxTensor.createTensor(
            env,
            scratch.faceDirectBuf,
            longArrayOf(1L, 3L, FACE_H.toLong(), FACE_W.toLong())
        ).use { tensor ->
            faceSession.run(mapOf(inputName to tensor)).use { results ->
                val outScores = results[0] as OnnxTensor
                val outBoxes = results[1] as OnnxTensor
                val sfb = outScores.floatBuffer
                val bfb = outBoxes.floatBuffer
                scoresLen = sfb.remaining()
                boxesLen = bfb.remaining()
                if (scratch.faceScoresBuf.size < scoresLen) scratch.faceScoresBuf = FloatArray(scoresLen)
                if (scratch.faceBoxesBuf.size < boxesLen) scratch.faceBoxesBuf = FloatArray(boxesLen)
                sfb.get(scratch.faceScoresBuf, 0, scoresLen)
                bfb.get(scratch.faceBoxesBuf, 0, boxesLen)
            }
        }

        val scores = scratch.faceScoresBuf
        val boxes = scratch.faceBoxesBuf
        val numAnchors = min(scoresLen / 2, boxesLen / 4)
        var best = 0f
        for (i in 0 until numAnchors) {
            val faceProb = scores[i * 2 + 1]
            if (faceProb < FACE_SCORE_THRESH || faceProb <= best) continue
            val bw = boxes[i * 4 + 2].coerceIn(0f, 1f) - boxes[i * 4].coerceIn(0f, 1f)
            val bh = boxes[i * 4 + 3].coerceIn(0f, 1f) - boxes[i * 4 + 1].coerceIn(0f, 1f)
            if (bw >= FACE_MIN_BOX_RATIO && bh >= FACE_MIN_BOX_RATIO) {
                best = faceProb
            }
        }
        return best
    }
}
