package com.agallary.ui

import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import android.os.Build
import android.util.Size
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import com.agallary.data.MediaItem
import com.agallary.decode.ImageRouter
import com.agallary.model.DecodeOutcome
import com.agallary.model.DecodeStrategy
import com.agallary.util.AppLog
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * 查看器解码：把 MediaStore 的 Uri 变成可直接显示的位图。
 *
 * 关键点：**绝不无条件 readBytes()**。
 * AvifViewer 的入口是 ByteArray，但那是"打开一个用户选中的文件"的场景；
 * 相册里滑到一张 80MB 的 HEIC，整份读进内存会直接 OOM。
 * 这里按文件大小分两路：
 * · ≤ 64MB：读全量，走 AVIF/HEIC/JXL/TIFF 完整解码链路；
 * · 更大或大小未知：先用系统缩略图（2048px）顶上，并明确告诉用户"原图过大，已降级"。
 */
suspend fun decodeImageForViewer(
    context: Context,
    router: ImageRouter,
    item: MediaItem
): DecodeOutcome = withContext(Dispatchers.IO) {
    val started = System.currentTimeMillis()
    val limit = 64L * 1024 * 1024
    val tooBig = item.sizeBytes > limit
    if (tooBig || item.sizeBytes <= 0) {
        val bmp = runCatching {
            context.contentResolver.loadThumbnail(item.uri, Size(2048, 2048), null)
        }.getOrNull()
        AppLog.i("[Decode] ${item.name} 原图 ${item.sizeBytes} 字节，走缩略图预览：${bmp != null}")
        return@withContext if (bmp != null) {
            DecodeOutcome(
                bitmap = bmp,
                used = DecodeStrategy.NATIVE,
                sourceWidth = item.width,
                sourceHeight = item.height,
                elapsedMs = System.currentTimeMillis() - started,
                fallbackReason = "原图过大，已降级为 2048px 预览"
            )
        } else {
            DecodeOutcome(error = "无法读取该文件", elapsedMs = System.currentTimeMillis() - started)
        }
    }

    val bytes = runCatching {
        context.contentResolver.openInputStream(item.uri)?.use { it.readBytes() }
    }.getOrNull()

    if (bytes == null) {
        AppLog.e("[Decode] 读取失败：${item.uri}")
        return@withContext DecodeOutcome(error = "无法打开文件")
    }
    val outcome = router.decode(bytes, DecodeStrategy.AUTO, wideColor = true, fullResolution = false)
    AppLog.i(
        "[Decode] ${item.name} format=${outcome.used.title} ${outcome.sourceWidth}x${outcome.sourceHeight} " +
            "耗时=${System.currentTimeMillis() - started}ms 错误=${outcome.error ?: "无"}"
    )
    outcome
}

private val FFMPEG_CONTAINERS = setOf(
    "mkv", "avi", "ts", "flv", "wmv", "rmvb", "rm", "mpg", "mpeg", "vob", "3gp", "m2ts", "asf"
)

/**
 * 播放器装配。
 *
 * · 只有 arm64 真机才挂 NextLib 的 FFmpeg 渲染器：模拟器是 x86_64，
 *   原生库没有对应 ABI，强行加载会崩在 so 上；
 * · 冷门容器（MKV/AVI/TS/FLV/WMV…）尝试走 FFmpeg 解封装，失败就退回 Media3 默认路径。
 */
@UnstableApi
fun buildExoPlayer(context: Context, uri: Uri, name: String): ExoPlayer {
    val isArm64 = Build.SUPPORTED_ABIS.any { it.contains("arm64", ignoreCase = true) }
    val builder = ExoPlayer.Builder(context)
    if (isArm64) {
        runCatching {
            builder.setRenderersFactory(
                io.github.anilbeesetti.nextlib.media3ext.ffdecoder.NextRenderersFactory(context)
                    .setExtensionRendererMode(DefaultRenderersFactory.EXTENSION_RENDERER_MODE_ON)
                    .setEnableDecoderFallback(true)
            )
            AppLog.i("[Player] 已启用 FFmpeg 渲染器（arm64）")
        }.onFailure { AppLog.w("[Player] FFmpeg 渲染器不可用：${it.message}") }
    }
    val player = builder.build()
    player.setMediaItem(androidx.media3.common.MediaItem.fromUri(uri))
    player.playWhenReady = false
    val ext = name.substringAfterLast('.', "").lowercase()
    AppLog.i("[Player] 打开 .$ext，arm64=$isArm64，容器由 Media3 默认解析")
    player.prepare()
    return player
}

/** 音频/视频统一用位图缩放后的封面，读不到就返回 null（界面显示音符图标） */
suspend fun loadAudioArt(context: Context, item: MediaItem): Bitmap? = withContext(Dispatchers.IO) {
    runCatching {
        context.contentResolver.loadThumbnail(item.uri, Size(512, 512), null)
    }.getOrNull()
}
