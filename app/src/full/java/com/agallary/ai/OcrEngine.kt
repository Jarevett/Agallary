package com.agallary.ai

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import android.graphics.Bitmap
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Agallary 2.4.1 纯离线高精度 OCR 引擎（官方 PP-OCRv5 Mobile 无损 FP16 + CLS 180° 方向分类 + 旋转透视矫正）：
 *
 * 1. **PP-OCRv5 DBNet 文本检测 (`ppocr_v5_det.onnx`, 检测长边最高 `1280px`)**：
 *    - BGR ImageNet 标准化 → `[1, 1, H, W]` 概率图；
 *    - 交由 [OcrPostProcess.extractQuadsFromProbMap] 计算轮廓凸包 → 最小外接旋转矩形 (`MinAreaRect`) → 面积周长比外扩 (`unclip=1.55`)。
 * 2. **双线性透视拉直采样 (`OcrPostProcess.warpQuadToArgb`)**：
 *    - 直接从高清原图（≤2048px）采样旋转四边形并拉直为水平文本条（竖排自动旋 90°），彻底解决斜拍照片文字发糊与串行；
 * 3. **180° 方向分类器 (`ppocr_cls.onnx`, 48×192 BGR `[-1, 1]`)**：
 *    - 自动检测倒置文字（`prob_180 > 0.85`）并原地翻转 180°；若整页多数文本倒置，自动反转行阅读顺序；
 * 4. **PP-OCRv5 18,383 字文本识别 (`ppocr_v5_rec.onnx`, 高 48px，动态宽最高 `1600px`，BGR `[-1, 1]`)**：
 *    - 支持简体/繁体中文、英文、数字、标点、日文、小号字与深色截图，CTC 贪婪解码输出结构化文本块与排版全文。
 */
internal object OcrEngine {

    private const val DET_MAX_SIDE = 1280
    private const val MAX_TEXT_BOXES = 96
    private const val CLS_HEIGHT = 48
    private const val CLS_WIDTH = 192
    private const val CLS_FLIP_THRESH = 0.85f
    private const val REC_HEIGHT = 48
    private const val REC_MAX_WIDTH = 1600

    private val DET_MEAN = floatArrayOf(0.485f, 0.456f, 0.406f)
    private val DET_STD = floatArrayOf(0.229f, 0.224f, 0.225f)
    private val DET_LUT_B = FloatArray(256) { i -> (i / 255f - DET_MEAN[0]) / DET_STD[0] }
    private val DET_LUT_G = FloatArray(256) { i -> (i / 255f - DET_MEAN[1]) / DET_STD[1] }
    private val DET_LUT_R = FloatArray(256) { i -> (i / 255f - DET_MEAN[2]) / DET_STD[2] }

    private class OcrStripScratch {
        val clsTensor = FloatArray(3 * CLS_HEIGHT * CLS_WIDTH)
        val clsDirectBuf: FloatBuffer = ByteBuffer
            .allocateDirect(3 * CLS_HEIGHT * CLS_WIDTH * 4)
            .order(ByteOrder.nativeOrder())
            .asFloatBuffer()
        var recTensor = FloatArray(3 * REC_HEIGHT * 512)
        var recDirectBuf: FloatBuffer = ByteBuffer
            .allocateDirect(3 * REC_HEIGHT * 512 * 4)
            .order(ByteOrder.nativeOrder())
            .asFloatBuffer()
        var recProbBuf = FloatArray(64 * 18400)

        fun ensureRecInputCapacity(floats: Int): FloatBuffer {
            if (recTensor.size < floats) recTensor = FloatArray(floats)
            if (recDirectBuf.capacity() < floats) {
                recDirectBuf = ByteBuffer
                    .allocateDirect(floats * 4)
                    .order(ByteOrder.nativeOrder())
                    .asFloatBuffer()
            }
            return recDirectBuf
        }

        fun ensureRecProbCapacity(floats: Int): FloatArray {
            if (recProbBuf.size < floats) recProbBuf = FloatArray(floats)
            return recProbBuf
        }
    }

    fun runOcr(
        env: OrtEnvironment,
        detSession: OrtSession,
        clsSession: OrtSession?,
        recSession: OrtSession,
        vocab: Array<String>,
        bitmap: Bitmap,
        sourceFormat: String
    ): OcrResult {
        val t0 = System.currentTimeMillis()
        val origW = bitmap.width
        val origH = bitmap.height
        if (origW <= 4 || origH <= 4) {
            return OcrResult("", emptyList(), System.currentTimeMillis() - t0, sourceFormat)
        }

        // Step 1: PP-OCRv5 DBNet 旋转文本框检测
        val rawQuads = detectQuads(env, detSession, bitmap)
        if (rawQuads.isEmpty()) {
            return OcrResult("", emptyList(), System.currentTimeMillis() - t0, sourceFormat)
        }
        val quads = OcrPostProcess.sortQuadsReadingOrder(rawQuads).take(MAX_TEXT_BOXES)

        // 一次性读取原图 ARGB 像素供全部旋转框零重复分配双线性透视采样
        val srcPixels = IntArray(origW * origH)
        bitmap.getPixels(srcPixels, 0, origW, 0, 0, origW, origH)

        // Step 2: 逐框透视拉直 → 180° 方向检测 → PP-OCRv5 18,383 字识别（复用文本框张量与 DirectBuffer）
        val blocks = ArrayList<OcrTextBlock>(quads.size)
        val recInputName = recSession.inputNames.first()
        val clsInputName = clsSession?.inputNames?.first()
        val stripScratch = OcrStripScratch()
        var flippedCount = 0

        for (quad in quads) {
            val (warpedPx, warpedW, warpedH) = OcrPostProcess.warpQuadToArgb(srcPixels, origW, origH, quad)
            if (clsSession != null && clsInputName != null && isUpsideDown(env, clsSession, clsInputName, warpedPx, warpedW, warpedH, stripScratch)) {
                OcrPostProcess.rotate180InPlace(warpedPx)
                flippedCount++
            }
            val recognized = recognizeStrip(env, recSession, recInputName, vocab, warpedPx, warpedW, warpedH, stripScratch) ?: continue
            blocks.add(
                OcrTextBlock(
                    text = recognized.first,
                    confidence = recognized.second,
                    left = (quad.minX / origW).coerceIn(0f, 1f),
                    top = (quad.minY / origH).coerceIn(0f, 1f),
                    right = (quad.maxX / origW).coerceIn(0f, 1f),
                    bottom = (quad.maxY / origH).coerceIn(0f, 1f)
                )
            )
        }

        // 若整页绝大多数文本为 180° 倒置拍摄，反转为自然正序阅读排版
        val orderedBlocks = if (blocks.size > 1 && flippedCount * 2 > blocks.size) {
            blocks.reversed()
        } else {
            blocks
        }
        val fullText = OcrPostProcess.formatLines(orderedBlocks)
        return OcrResult(
            fullText = fullText,
            blocks = orderedBlocks,
            elapsedMs = System.currentTimeMillis() - t0,
            sourceFormat = sourceFormat
        )
    }

    private fun detectQuads(
        env: OrtEnvironment,
        detSession: OrtSession,
        bitmap: Bitmap
    ): List<OcrPostProcess.QuadBox> {
        val origW = bitmap.width
        val origH = bitmap.height
        val scale = if (max(origW, origH) > DET_MAX_SIDE) {
            DET_MAX_SIDE.toFloat() / max(origW, origH).toFloat()
        } else {
            1f
        }
        val detW = (((origW * scale) / 32f).roundToInt() * 32).coerceAtLeast(32)
        val detH = (((origH * scale) / 32f).roundToInt() * 32).coerceAtLeast(32)

        val resized = if (detW == origW && detH == origH) {
            bitmap
        } else {
            Bitmap.createScaledBitmap(bitmap, detW, detH, true)
        }
        val planeSize = detW * detH
        val pixels = IntArray(planeSize)
        resized.getPixels(pixels, 0, detW, 0, 0, detW, detH)
        if (resized !== bitmap) resized.recycle()

        // 官方 PP-OCRv5 det 输入：BGR 顺序 + ImageNet mean/std 标准化（查表零逐像素浮点除法）
        val tensorData = FloatArray(3 * planeSize)
        val p2 = planeSize + planeSize
        val lutB = DET_LUT_B
        val lutG = DET_LUT_G
        val lutR = DET_LUT_R
        for (i in 0 until planeSize) {
            val c = pixels[i]
            tensorData[i] = lutB[c and 0xFF]
            tensorData[planeSize + i] = lutG[(c ushr 8) and 0xFF]
            tensorData[p2 + i] = lutR[(c ushr 16) and 0xFF]
        }

        val inputName = detSession.inputNames.first()
        val probMap = FloatArray(planeSize)
        OnnxTensor.createTensor(
            env,
            FloatBuffer.wrap(tensorData),
            longArrayOf(1L, 3L, detH.toLong(), detW.toLong())
        ).use { tensor ->
            detSession.run(mapOf(inputName to tensor)).use { results ->
                val outTensor = results[0] as OnnxTensor
                val fb = outTensor.floatBuffer
                val count = min(planeSize, fb.remaining())
                fb.get(probMap, 0, count)
            }
        }

        return OcrPostProcess.extractQuadsFromProbMap(
            probMap = probMap,
            detW = detW,
            detH = detH,
            origW = origW,
            origH = origH,
            unclipRatio = OcrPostProcess.DEFAULT_UNCLIP_RATIO
        )
    }

    /** 官方 PP-OCR 180° 方向分类器：缩放到 `48 × min(192, proportionalW)` 右补 0，BGR `[-1, 1]` */
    private fun isUpsideDown(
        env: OrtEnvironment,
        clsSession: OrtSession,
        inputName: String,
        srcPx: IntArray,
        srcW: Int,
        srcH: Int,
        scratch: OcrStripScratch
    ): Boolean {
        val scaledW = ((srcW.toFloat() * CLS_HEIGHT / max(1, srcH).toFloat()).roundToInt())
            .coerceIn(16, CLS_WIDTH)
        val plane = CLS_HEIGHT * CLS_WIDTH
        val tensorFloats = 3 * plane
        val tensorData = scratch.clsTensor
        java.util.Arrays.fill(tensorData, 0f) // 剩余补 0（对应 [-1, 1] 中性灰，与官方 RapidOCR 一致）
        fillResizedBgrNorm(
            srcPx = srcPx,
            srcW = srcW,
            srcH = srcH,
            dstTensor = tensorData,
            dstW = scaledW,
            dstH = CLS_HEIGHT,
            strideW = CLS_WIDTH
        )
        scratch.clsDirectBuf.clear()
        scratch.clsDirectBuf.put(tensorData, 0, tensorFloats)
        scratch.clsDirectBuf.flip()
        return runCatching {
            OnnxTensor.createTensor(
                env,
                scratch.clsDirectBuf,
                longArrayOf(1L, 3L, CLS_HEIGHT.toLong(), CLS_WIDTH.toLong())
            ).use { tensor ->
                clsSession.run(mapOf(inputName to tensor)).use { results ->
                    val out = results[0] as OnnxTensor
                    val fb = out.floatBuffer
                    if (fb.remaining() >= 2) {
                        val p0 = fb.get()
                        val p180 = fb.get()
                        p180 >= CLS_FLIP_THRESH && p180 > p0
                    } else false
                }
            }
        }.getOrDefault(false)
    }

    /** 官方 PP-OCRv5 Mobile 文本识别：固定高 48px，动态按宽高比缩放宽（32..1600），BGR `[-1, 1]` */
    private fun recognizeStrip(
        env: OrtEnvironment,
        recSession: OrtSession,
        inputName: String,
        vocab: Array<String>,
        srcPx: IntArray,
        srcW: Int,
        srcH: Int,
        scratch: OcrStripScratch
    ): Pair<String, Float>? {
        val targetW = ((srcW.toFloat() * REC_HEIGHT / max(1, srcH).toFloat()).roundToInt())
            .coerceIn(32, REC_MAX_WIDTH)
        val plane = targetW * REC_HEIGHT
        val tensorFloats = 3 * plane
        val directBuf = scratch.ensureRecInputCapacity(tensorFloats)
        val tensorData = scratch.recTensor
        fillResizedBgrNorm(
            srcPx = srcPx,
            srcW = srcW,
            srcH = srcH,
            dstTensor = tensorData,
            dstW = targetW,
            dstH = REC_HEIGHT,
            strideW = targetW
        )
        directBuf.clear()
        directBuf.put(tensorData, 0, tensorFloats)
        directBuf.flip()
        return OnnxTensor.createTensor(
            env,
            directBuf,
            longArrayOf(1L, 3L, REC_HEIGHT.toLong(), targetW.toLong())
        ).use { tensor ->
            recSession.run(mapOf(inputName to tensor)).use { results ->
                val outTensor = results[0] as OnnxTensor
                val shape = outTensor.info.shape
                if (shape.size < 3) return null
                val timeSteps = shape[1].toInt()
                val vocabSize = shape[2].toInt()
                if (timeSteps <= 0 || vocabSize <= 0) return null
                val fb = outTensor.floatBuffer
                val raw = scratch.ensureRecProbCapacity(timeSteps * vocabSize)
                val copyLen = min(timeSteps * vocabSize, fb.remaining())
                fb.get(raw, 0, copyLen)
                OcrPostProcess.ctcGreedyDecode(raw, timeSteps, vocabSize, vocab)
            }
        }
    }

    /** 双线性缩放 ARGB 文本条并直接填入 NCHW BGR `[-1, 1]` 浮点张量（零中间 Bitmap 分配） */
    private fun fillResizedBgrNorm(
        srcPx: IntArray,
        srcW: Int,
        srcH: Int,
        dstTensor: FloatArray,
        dstW: Int,
        dstH: Int,
        strideW: Int
    ) {
        val plane = strideW * dstH
        val scaleNorm = 2f / 255f
        val xRatio = srcW.toFloat() / dstW.toFloat()
        val yRatio = srcH.toFloat() / dstH.toFloat()
        val maxSx = (srcW - 1).toFloat()
        val maxSy = (srcH - 1).toFloat()

        for (y in 0 until dstH) {
            val sy = ((y + 0.5f) * yRatio - 0.5f).coerceIn(0f, maxSy)
            val y0 = sy.toInt()
            val y1 = min(y0 + 1, srcH - 1)
            val fy = sy - y0
            val wy0 = 1f - fy
            val row0 = y0 * srcW
            val row1 = y1 * srcW
            val dstRow = y * strideW

            for (x in 0 until dstW) {
                val sx = ((x + 0.5f) * xRatio - 0.5f).coerceIn(0f, maxSx)
                val x0 = sx.toInt()
                val x1 = min(x0 + 1, srcW - 1)
                val fx = sx - x0
                val wx0 = 1f - fx

                val w00 = wx0 * wy0
                val w10 = fx * wy0
                val w01 = wx0 * fy
                val w11 = fx * fy

                val c00 = srcPx[row0 + x0]
                val c10 = srcPx[row0 + x1]
                val c01 = srcPx[row1 + x0]
                val c11 = srcPx[row1 + x1]

                val r = ((c00 ushr 16) and 0xFF) * w00 + ((c10 ushr 16) and 0xFF) * w10 +
                    ((c01 ushr 16) and 0xFF) * w01 + ((c11 ushr 16) and 0xFF) * w11
                val g = ((c00 ushr 8) and 0xFF) * w00 + ((c10 ushr 8) and 0xFF) * w10 +
                    ((c01 ushr 8) and 0xFF) * w01 + ((c11 ushr 8) and 0xFF) * w11
                val b = (c00 and 0xFF) * w00 + (c10 and 0xFF) * w10 +
                    (c01 and 0xFF) * w01 + (c11 and 0xFF) * w11

                val dstIdx = dstRow + x
                dstTensor[dstIdx] = b * scaleNorm - 1f
                dstTensor[plane + dstIdx] = g * scaleNorm - 1f
                dstTensor[2 * plane + dstIdx] = r * scaleNorm - 1f
            }
        }
    }
}
