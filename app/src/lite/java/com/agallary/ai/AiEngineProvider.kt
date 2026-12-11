package com.agallary.ai

import android.content.Context
import android.net.Uri
import com.agallary.data.MediaItem
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Lite 风味零依赖 AI 后端实现：
 * - 不引用 ONNX Runtime，不打包任何模型资产；
 * - [isAvailable] 恒为 `false`，所有调用均零耗时安全返回空结果。
 */
internal object AiEngineProvider {
    val backend: AiEngineBackend = LiteAiBackend()
}

internal class LiteAiBackend : AiEngineBackend {
    override val isAvailable: Boolean = false

    private val _progress = MutableStateFlow(AiAnalysisProgress())
    override val analysisProgress: StateFlow<AiAnalysisProgress> = _progress.asStateFlow()

    override suspend fun recognizeText(
        context: Context,
        uri: Uri,
        localPath: String?,
        name: String
    ): OcrResult = OcrResult(
        fullText = "",
        blocks = emptyList(),
        elapsedMs = 0L,
        error = "AI disabled in Lite build"
    )

    override suspend fun analyzeAll(
        context: Context,
        items: List<MediaItem>,
        onProgress: ((AiAnalysisProgress) -> Unit)?
    ): AiAnalysisProgress {
        val done = AiAnalysisProgress(running = false, finished = true)
        _progress.value = done
        onProgress?.invoke(done)
        return done
    }

    override fun cancelAnalysis() = Unit

    override fun releaseIdleSessions() = Unit
}
