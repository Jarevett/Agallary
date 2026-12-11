package com.agallary.ai

import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.max
import kotlin.math.sqrt

/**
 * MobileCLIP2-S0 跨模态视觉-文本多原型打分器（纯 Kotlin、零 native 依赖、纯 JVM 可单测）。
 *
 * 原理：
 * 1. 离线使用 Apple MobileCLIP2-S0 文本编码器为 18 大影集分类预计算 77 条精细视觉描述向量（512 维 L2 归一化），
 *    以 IEEE-754 float16 紧凑二进制表（`mc2_prompts_v241.bin`，仅 ~78 KB）打包；
 * 2. 端侧仅运行视觉编码器输出 512 维图像嵌入，与 77 条原型做点积并按类取最大相似度（多原型 Max Pooling，
 *    避免同类异形目标如「汽车/飞机/轮船」或「纸质文件/发票/白板」均值稀释）；
 * 3. 基于全类分布做每图自适应 Z-Score + 绝对余弦阈值双门控，天然支持单图多标签归入多个影集且杜绝胡乱误标；
 * 4. 仅在 MobileCLIP2 语义不冲突时启用 UltraFace 人脸置信度辅助确认「人像」，彻底根除拉面/宠物/油画误报人像。
 */
object AiClipScorer {

    private const val MAGIC_0 = 'A'.code.toByte()
    private const val MAGIC_1 = 'C'.code.toByte()
    private const val MAGIC_2 = 'L'.code.toByte()
    private const val MAGIC_3 = 'P'.code.toByte()

    class PromptTable(
        val numTags: Int,
        val dim: Int,
        val numProtos: Int,
        val protoTagIndices: IntArray,
        /** 展平 `[numProtos * dim]` L2 归一化浮点矩阵 */
        val protoMatrix: FloatArray
    )

    /** 解析 `ACLP` 二进制浮点16多原型嵌入表 */
    fun parsePromptTable(bytes: ByteArray): PromptTable {
        require(bytes.size >= 12) { "Prompt table too small: ${bytes.size}" }
        require(
            bytes[0] == MAGIC_0 && bytes[1] == MAGIC_1 &&
                bytes[2] == MAGIC_2 && bytes[3] == MAGIC_3
        ) { "Invalid ACLP prompt table magic" }

        val bb = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        bb.position(4)
        val version = bb.short.toInt() and 0xFFFF
        val numTags = bb.short.toInt() and 0xFFFF
        val dim = bb.short.toInt() and 0xFFFF
        val numProtos = bb.short.toInt() and 0xFFFF
        require(version == 1 && numTags > 0 && dim > 0 && numProtos > 0) {
            "Invalid ACLP header: v=$version tags=$numTags dim=$dim protos=$numProtos"
        }
        val expectedBytes = 12 + numProtos + numProtos * dim * 2
        require(bytes.size >= expectedBytes) {
            "Truncated ACLP table: got=${bytes.size} expected=$expectedBytes"
        }

        val tagIndices = IntArray(numProtos) { bb.get().toInt() and 0xFF }
        val matrix = FloatArray(numProtos * dim)
        for (i in matrix.indices) {
            matrix[i] = float16ToFloat32(bb.short.toInt() and 0xFFFF)
        }
        return PromptTable(numTags, dim, numProtos, tagIndices, matrix)
    }

    /** 标准 IEEE-754 binary16 (FP16) 转 FP32（纯位运算，兼容全部 JVM/Android 版本） */
    fun float16ToFloat32(bits: Int): Float {
        val sign = (bits ushr 15) and 0x1
        val exp = (bits ushr 10) and 0x1F
        val mant = bits and 0x3FF
        val fBits = when (exp) {
            0 -> {
                if (mant == 0) {
                    sign shl 31
                } else {
                    // 次正规数归一化
                    var e = -14
                    var m = mant
                    while ((m and 0x400) == 0) {
                        m = m shl 1
                        e--
                    }
                    m = m and 0x3FF
                    (sign shl 31) or ((e + 127) shl 23) or (m shl 13)
                }
            }
            31 -> (sign shl 31) or (0xFF shl 23) or (mant shl 13)
            else -> (sign shl 31) or ((exp + 112) shl 23) or (mant shl 13)
        }
        return java.lang.Float.intBitsToFloat(fBits)
    }

    /** 将 512 维图像向量 L2 归一化后与全部多原型做点积，返回 18 类各自最高余弦相似度 */
    fun computeTagSimilarities(imageEmbedding: FloatArray, table: PromptTable): FloatArray {
        val dim = table.dim
        require(imageEmbedding.size >= dim) { "Embedding dim mismatch: ${imageEmbedding.size} < $dim" }
        var normSq = 0.0
        for (d in 0 until dim) {
            val v = imageEmbedding[d].toDouble()
            normSq += v * v
        }
        val invNorm = if (normSq > 1e-12) (1.0 / sqrt(normSq)).toFloat() else 0f
        val normEmb = FloatArray(dim) { d -> imageEmbedding[d] * invNorm }

        val tagMax = FloatArray(table.numTags) { -1f }
        val mat = table.protoMatrix
        for (p in 0 until table.numProtos) {
            val rowOff = p * dim
            var dot = 0f
            for (d in 0 until dim) {
                dot += mat[rowOff + d] * normEmb[d]
            }
            val ti = table.protoTagIndices[p]
            if (ti in tagMax.indices && dot > tagMax[ti]) {
                tagMax[ti] = dot
            }
        }
        return tagMax
    }

    /**
     * 基于 18 类余弦相似度 + 语义门控 UltraFace 人脸置信度 + 截图元信息，
     * 输出最终多标签影集分类结果（按置信度降序，最多 [maxTags] 个）。
     */
    fun scoreFromTagSimilarities(
        tagScores: FloatArray,
        faceMaxScore: Float = 0f,
        isScreenshotByMeta: Boolean = false,
        maxTags: Int = 4
    ): List<Pair<AiTag, Float>> {
        val n = minOf(tagScores.size, AiTag.entries.size)
        if (n <= 0) return emptyList()

        // 计算 18 类均值与标准差，用于单图自适应 Z-Score 对比打分
        var sum = 0.0
        for (i in 0 until n) sum += tagScores[i]
        val mean = (sum / n).toFloat()
        var varSum = 0.0
        for (i in 0 until n) {
            val diff = (tagScores[i] - mean).toDouble()
            varSum += diff * diff
        }
        val std = max(sqrt(varSum / n).toFloat(), 0.015f)
        val zs = FloatArray(n) { i -> (tagScores[i] - mean) / std }

        // 按原始余弦相似度降序排布
        val order = (0 until n).sortedByDescending { tagScores[it] }
        val topIdx = order[0]
        val topRaw = tagScores[topIdx]

        val selected = LinkedHashMap<AiTag, Float>(6)
        for (rank in 0 until minOf(6, order.size)) {
            val idx = order[rank]
            val raw = tagScores[idx]
            val z = zs[idx]
            var passed = if (rank == 0) {
                raw >= 0.180f && z >= 1.60f
            } else {
                raw >= 0.195f && z >= 1.60f && (topRaw - raw) <= 0.085f
            }
            // 抑制实拍手持手机/电脑照片（主类 TECH）被误判附带「截图」
            if (passed && rank > 0 && idx == AiTag.SCREENSHOT.ordinal &&
                topIdx == AiTag.TECH.ordinal && !isScreenshotByMeta
            ) {
                passed = false
            }
            if (passed) {
                val conf = (0.50f + (raw - 0.180f) * 3.8f + (z - 1.60f) * 0.06f).coerceIn(0.50f, 0.99f)
                selected[AiTag.entries[idx]] = conf
            }
        }

        // 语义蕴含：高置信「宠物」必然同时属于「动物」
        val petConf = selected[AiTag.PET]
        if (petConf != null && AiTag.ANIMAL !in selected) {
            selected[AiTag.ANIMAL] = (petConf * 0.92f).coerceAtMost(0.95f)
        }

        // 语义门控 UltraFace 人像辅助确认：仅在 CLIP 具备人像合理响应且未被美食/宠物/艺术/文档/截图强反驳时生效
        val portIdx = AiTag.PORTRAIT.ordinal
        if (faceMaxScore >= 0.88f && AiTag.PORTRAIT !in selected && portIdx < n) {
            val pRaw = tagScores[portIdx]
            val pZ = zs[portIdx]
            val blocker = maxOf(
                tagScores.getOrElse(AiTag.FOOD.ordinal) { 0f },
                tagScores.getOrElse(AiTag.PET.ordinal) { 0f },
                tagScores.getOrElse(AiTag.ART.ordinal) { 0f },
                tagScores.getOrElse(AiTag.DOCUMENT.ordinal) { 0f },
                tagScores.getOrElse(AiTag.SCREENSHOT.ordinal) { 0f }
            )
            if ((pRaw >= 0.175f || pZ >= 1.25f) && blocker < pRaw + 0.055f) {
                val conf = (0.60f + (faceMaxScore - 0.85f) * 2.0f).coerceIn(0.60f, 0.95f)
                selected[AiTag.PORTRAIT] = conf
            }
        }

        // 明确截屏目录/文件名元信息强提示
        if (isScreenshotByMeta && AiTag.SCREENSHOT !in selected) {
            selected[AiTag.SCREENSHOT] = 0.92f
        }

        return selected.entries
            .map { it.key to it.value }
            .sortedByDescending { it.second }
            .take(maxTags)
    }
}
