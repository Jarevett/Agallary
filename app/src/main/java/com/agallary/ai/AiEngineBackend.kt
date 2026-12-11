package com.agallary.ai

import android.content.Context
import android.net.Uri
import com.agallary.data.MediaItem
import kotlinx.coroutines.flow.StateFlow

/**
 * 风味隔离后端接口：
 * - `app/src/full/java/com/agallary/ai/AiEngineProvider.kt` 提供真实 ONNX Runtime 端侧实现；
 * - `app/src/lite/java/com/agallary/ai/AiEngineProvider.kt` 提供零模型/零依赖轻量空实现。
 */
internal interface AiEngineBackend {
    val isAvailable: Boolean
    val analysisProgress: StateFlow<AiAnalysisProgress>

    suspend fun recognizeText(
        context: Context,
        uri: Uri,
        localPath: String?,
        name: String
    ): OcrResult

    suspend fun analyzeAll(
        context: Context,
        items: List<MediaItem>,
        onProgress: ((AiAnalysisProgress) -> Unit)?
    ): AiAnalysisProgress

    fun cancelAnalysis()

    fun releaseIdleSessions()
}
