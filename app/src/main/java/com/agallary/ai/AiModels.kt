package com.agallary.ai

import androidx.compose.runtime.Immutable

/** 单条图片上的 AI 场景/特征标签 */
@Immutable
data class AiMediaTag(
    val tag: AiTag,
    val confidence: Float,
    val isManual: Boolean = false
)

/** 「影集」大类中的单个智能场景相册 */
@Immutable
data class AiSmartAlbum(
    val tag: AiTag,
    val count: Int,
    val coverUri: String?
)

/** 一键批量分析进度快照 */
@Immutable
data class AiAnalysisProgress(
    val running: Boolean = false,
    val processed: Int = 0,
    val skipped: Int = 0,
    val analyzed: Int = 0,
    val total: Int = 0,
    val currentName: String = "",
    val finished: Boolean = false,
    val cancelled: Boolean = false,
    val errorMessage: String? = null
) {
    val fraction: Float
        get() = if (total > 0) (processed.toFloat() / total.toFloat()).coerceIn(0f, 1f) else 0f
}

/** 单个 OCR 识别文本块（坐标归一化至 0..1） */
@Immutable
data class OcrTextBlock(
    val text: String,
    val confidence: Float,
    val left: Float = 0f,
    val top: Float = 0f,
    val right: Float = 1f,
    val bottom: Float = 1f
)

/** OCR 文字识别结果 */
@Immutable
data class OcrResult(
    val fullText: String,
    val blocks: List<OcrTextBlock>,
    val elapsedMs: Long,
    val sourceFormat: String = "",
    val error: String? = null
) {
    val hasText: Boolean get() = fullText.isNotBlank()
}

/** 本地 AI 索引统计 */
@Immutable
data class AiStats(
    val analyzedMediaCount: Int = 0,
    val totalTagLinks: Int = 0,
    val smartAlbumCount: Int = 0
)
