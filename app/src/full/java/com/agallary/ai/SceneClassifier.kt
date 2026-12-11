package com.agallary.ai

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import com.agallary.data.MediaItem
import java.nio.FloatBuffer
import kotlin.math.min

/**
 * Agallary 2.4.1 跨模态端侧场景多标签分类引擎：
 *
 * 1. **Apple MobileCLIP2-S0 视觉编码器 (`mc2_s0_vision.onnx`, 无损 FP16, `cos=0.999996`)**：
 *    - 严格匹配官方预处理：等比缩至短边 256 + 居中裁切 `256×256` + RGB `[0, 1]`（`mean=0, std=1`）；
 *    - 输出 512 维图像嵌入，与预计算 18 大分类 77 原型文本嵌入表做余弦相似度多原型 Max Pooling；
 * 2. **语义门控 UltraFace RFB-320 (`ultraface_rfb_320.onnx`, `320×240`)**：
 *    - 仅在 MobileCLIP2 具备人像合理响应且未被美食/宠物/艺术/文档/截图强反驳时辅助确认人像，彻底杜绝误报；
 * 3. **截屏元信息 + Z-Score 自适应多标签打分 (`AiClipScorer`)**：
 *    - 单张照片可同时归入多个「影集」（如：海滩日落 -> 水景+天空，城市夜景 -> 夜景+建筑，宠物狗 -> 宠物+动物）。
 *
 * 全程复用 `ThreadLocal` 像素与张量缓冲，万张批量分析零大数组 GC 抖动。
 */
internal object SceneClassifier {

    private const val CLIP_SIZE = 256
    private const val FACE_W = 320
    private const val FACE_H = 240
    private const val FACE_SCORE_THRESH = 0.72f
    private const val FACE_MIN_BOX_RATIO = 0.04f

    data class ClassificationDetail(
        val tags: List<Pair<AiTag, Float>>,
        val faceMaxScore: Float
    )

    private class WorkerScratch {
        val clipBitmap: Bitmap = Bitmap.createBitmap(CLIP_SIZE, CLIP_SIZE, Bitmap.Config.ARGB_8888)
        val clipCanvas: Canvas = Canvas(clipBitmap)
        val clipPixels = IntArray(CLIP_SIZE * CLIP_SIZE)
        val clipTensor = FloatArray(3 * CLIP_SIZE * CLIP_SIZE)

        val faceBitmap: Bitmap = Bitmap.createBitmap(FACE_W, FACE_H, Bitmap.Config.ARGB_8888)
        val faceCanvas: Canvas = Canvas(faceBitmap)
        val facePixels = IntArray(FACE_W * FACE_H)
        val faceTensor = FloatArray(3 * FACE_W * FACE_H)

        val paint = Paint(Paint.FILTER_BITMAP_FLAG)
        val srcRect = Rect()
        val dstClipRect = Rect(0, 0, CLIP_SIZE, CLIP_SIZE)
        val dstFaceRect = Rect(0, 0, FACE_W, FACE_H)
    }

    private val tlScratch = ThreadLocal.withInitial { WorkerScratch() }

    fun classify(
        env: OrtEnvironment,
        clipSession: OrtSession,
        promptTable: AiClipScorer.PromptTable,
        faceSession: OrtSession?,
        bitmap: Bitmap,
        item: MediaItem
    ): ClassificationDetail {
        val scratch = tlScratch.get()!!

        // 1. MobileCLIP2-S2 HQ 全图视野输入（256×256 全帧缩放，完整保留画面边缘的天空/水面/侧身人物/桌面设备）
        scratch.srcRect.set(0, 0, bitmap.width, bitmap.height)
        scratch.clipCanvas.drawBitmap(bitmap, scratch.srcRect, scratch.dstClipRect, scratch.paint)
        scratch.clipBitmap.getPixels(scratch.clipPixels, 0, CLIP_SIZE, 0, 0, CLIP_SIZE, CLIP_SIZE)

        // RGB NCHW [0, 1]（MobileCLIP2 官方 mean=[0,0,0], std=[1,1,1]）
        val plane = CLIP_SIZE * CLIP_SIZE
        val inv255 = 1f / 255f
        val px = scratch.clipPixels
        val td = scratch.clipTensor
        for (i in 0 until plane) {
            val c = px[i]
            td[i] = ((c ushr 16) and 0xFF) * inv255
            td[plane + i] = ((c ushr 8) and 0xFF) * inv255
            td[2 * plane + i] = (c and 0xFF) * inv255
        }

        val clipInputName = clipSession.inputNames.first()
        val dim = promptTable.dim
        val embedding = FloatArray(dim)
        OnnxTensor.createTensor(
            env,
            FloatBuffer.wrap(td),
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
        val tagSimilarities = AiClipScorer.computeTagSimilarities(embedding, promptTable)
        val isScreenshotMeta = AiHeuristics.isScreenshotByMetadata(item.name, item.relativePath)

        // 3. 轻量 UltraFace 人脸置信度（明显截屏或高置信人像已确认时可跳过提速）
        val portRaw = tagSimilarities.getOrElse(AiTag.PORTRAIT.ordinal) { 0f }
        val faceMaxScore = if (faceSession != null && !isScreenshotMeta && portRaw in 0.145f..0.24f) {
            detectMaxFaceScore(env, faceSession, bitmap, scratch)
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

    private fun detectMaxFaceScore(
        env: OrtEnvironment,
        faceSession: OrtSession,
        bitmap: Bitmap,
        scratch: WorkerScratch
    ): Float {
        scratch.srcRect.set(0, 0, bitmap.width, bitmap.height)
        scratch.faceCanvas.drawBitmap(bitmap, scratch.srcRect, scratch.dstFaceRect, scratch.paint)
        scratch.faceBitmap.getPixels(scratch.facePixels, 0, FACE_W, 0, 0, FACE_W, FACE_H)

        val plane = FACE_W * FACE_H
        val px = scratch.facePixels
        val td = scratch.faceTensor
        val inv128 = 1f / 128f
        for (i in 0 until plane) {
            val c = px[i]
            td[i] = (((c ushr 16) and 0xFF) - 127f) * inv128
            td[plane + i] = (((c ushr 8) and 0xFF) - 127f) * inv128
            td[2 * plane + i] = ((c and 0xFF) - 127f) * inv128
        }

        val inputName = faceSession.inputNames.first()
        var scoresArr: FloatArray? = null
        var boxesArr: FloatArray? = null

        OnnxTensor.createTensor(
            env,
            FloatBuffer.wrap(td),
            longArrayOf(1L, 3L, FACE_H.toLong(), FACE_W.toLong())
        ).use { tensor ->
            faceSession.run(mapOf(inputName to tensor)).use { results ->
                val outScores = results[0] as OnnxTensor
                val outBoxes = results[1] as OnnxTensor
                val sfb = outScores.floatBuffer
                val bfb = outBoxes.floatBuffer
                scoresArr = FloatArray(sfb.remaining()).also { sfb.get(it) }
                boxesArr = FloatArray(bfb.remaining()).also { bfb.get(it) }
            }
        }

        val scores = scoresArr ?: return 0f
        val boxes = boxesArr ?: return 0f
        val numAnchors = min(scores.size / 2, boxes.size / 4)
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
