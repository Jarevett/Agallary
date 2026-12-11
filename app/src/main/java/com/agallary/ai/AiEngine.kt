package com.agallary.ai

import android.content.Context
import android.net.Uri
import com.agallary.data.MediaItem
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.withContext

/**
 * Agallary 2.4.0 端侧 AI 引擎统一门面（`full` 与 `lite` 双风味共用签名，零反射、零条件编译污染）。
 *
 * - `full` 风味：[isAvailable] 为 `true`，驱动 ONNX Runtime 1.21.1 + PP-OCRv4 Mobile + MobileNetV4-Conv-Small + UltraFace RFB-320；
 * - `lite` 风味：[isAvailable] 为 `false`，所有推理入口瞬时安全返回空结果，零模型/零原生库开销。
 */
object AiEngine {

    private val backend: AiEngineBackend get() = AiEngineProvider.backend

    /** 当前构建风味是否启用端侧 AI（full = true，lite = false） */
    val isAvailable: Boolean get() = backend.isAvailable

    /** 实时一键分析进度流（供设置页监听展示） */
    val analysisProgress: StateFlow<AiAnalysisProgress> get() = backend.analysisProgress

    /** 本地标签数据库单例 */
    fun store(context: Context): AiTagStore = AiTagStore.get(context)

    /** 标签/影集数据变更版本号流（供影集页、设置页、元数据面板监听刷新） */
    fun changeVersionFlow(context: Context): StateFlow<Int> = AiTagStore.get(context).changeVersion

    /** 对任意 Agallary 支持格式的图片执行纯离线中英混排 OCR（动图/实况自动取静态主帧） */
    suspend fun recognizeText(context: Context, item: MediaItem): OcrResult =
        backend.recognizeText(
            context = context,
            uri = item.uri,
            localPath = item.path.takeIf { it.isNotBlank() },
            name = item.name
        )

    /** 便捷重载：直接传 Uri 与可选本地路径执行 OCR */
    suspend fun recognizeText(
        context: Context,
        uri: Uri,
        localPath: String? = null,
        name: String = ""
    ): OcrResult = backend.recognizeText(context, uri, localPath, name)

    /**
     * 一键离线批量分析全库图片（优先复用 `ThumbPyrStore` 256/512px 缩略图，自动跳过已分析且未修改项，支持取消）。
     */
    suspend fun analyzeAll(
        context: Context,
        items: List<MediaItem>,
        onProgress: ((AiAnalysisProgress) -> Unit)? = null
    ): AiAnalysisProgress = backend.analyzeAll(context, items, onProgress)

    /** 取消正在进行的一键批量分析 */
    fun cancelAnalysis() = backend.cancelAnalysis()

    /** 一键清空全部本地 AI 分析数据（含自动与手动标签），并释放空闲推理会话 */
    suspend fun clearAllAnalysis(context: Context) {
        backend.cancelAnalysis()
        withContext(Dispatchers.IO) {
            AiTagStore.get(context).clearAll()
        }
        backend.releaseIdleSessions()
    }

    /** 获取当前全部非空「影集」列表（未分析、清空或 Lite 版返回空列表） */
    suspend fun getSmartAlbums(context: Context): List<AiSmartAlbum> {
        if (!isAvailable) return emptyList()
        return withContext(Dispatchers.IO) { AiTagStore.get(context).getSmartAlbums() }
    }

    /** 获取指定「影集」分类下的全部媒体 URI */
    suspend fun getUrisForSmartAlbum(context: Context, tag: AiTag): List<String> {
        if (!isAvailable) return emptyList()
        return withContext(Dispatchers.IO) { AiTagStore.get(context).getUrisForTag(tag) }
    }

    /** 获取单张图片已识别/手动指定的 AI 标签列表 */
    suspend fun getTagsForMedia(context: Context, uri: String): List<AiMediaTag> {
        if (!isAvailable) return emptyList()
        return withContext(Dispatchers.IO) { AiTagStore.get(context).getTagsForMedia(uri) }
    }

    /** 用户长按手动指定/覆盖单张图片的 AI 影集标签 */
    suspend fun setManualTags(
        context: Context,
        uri: String,
        tags: Set<AiTag>,
        mediaKey: String = "",
        dateModified: Long = 0L
    ) {
        if (!isAvailable) return
        withContext(Dispatchers.IO) {
            AiTagStore.get(context).setManualTags(uri, tags, mediaKey, dateModified)
        }
    }

    /**
     * 同步按标签词（支持 10 国语言及别名）查询匹配的媒体 URI 集合，直接供 `&` 多重搜索调用。
     * Lite 版或未分析时恒返回空集。
     */
    fun searchUrisByTagQuery(context: Context, token: String): Set<String> {
        if (!isAvailable) return emptySet()
        return runCatching { AiTagStore.get(context).searchUrisByTagQuery(token) }.getOrDefault(emptySet())
    }

    /** 快速判断是否有可展示的「影集」数据（未分析之前、清空后或 Lite 版恒为 false） */
    suspend fun hasAnyAnalysisData(context: Context): Boolean {
        if (!isAvailable) return false
        return withContext(Dispatchers.IO) { AiTagStore.get(context).hasAnyAnalysisData() }
    }

    /** 读取本地 AI 统计数据 */
    suspend fun getStats(context: Context): AiStats {
        if (!isAvailable) return AiStats()
        return withContext(Dispatchers.IO) { AiTagStore.get(context).getStats() }
    }

    /** 主动释放空闲推理 Session 回收内存 */
    fun releaseIdleSessions() = backend.releaseIdleSessions()
}
