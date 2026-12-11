package com.agallary.av.media

import android.media.MediaFormat
import androidx.compose.runtime.Immutable

/** 文件大类：决定是进"看图"还是"播放器" */
enum class MediaKind { IMAGE, VIDEO, AUDIO, UNKNOWN }

/** 嗅探结果：大类 + 容器名（用于界面显示与调试） */
@Immutable
data class SniffResult(val kind: MediaKind, val container: String)

/**
 * 一条轨道的信息。字段全部来自 `MediaFormat`，取不到的给默认值。
 *
 * 为什么不用 ffprobe：NextLib 的 mediainfo 模块会再带一份 .so（体积翻倍），
 * 而平台自带的 MediaExtractor 对 mp4/mkv/ts 这些常见容器已经够用，
 * 真需要更细的（如 HDR 元数据）再考虑接。
 */
@Immutable
data class TrackInfo(
    val isVideo: Boolean,
    /** 标准 MIME，如 video/avc、video/hevc、audio/mp4a-latm */
    val mime: String,
    /** 编码器/解码器四字符码，如 avc1、hvc1、av01、mp4a */
    val codecTag: String = "",
    val width: Int = 0,
    val height: Int = 0,
    val frameRate: Float = 0f,
    val bitrate: Int = 0,
    /** 容器里写的旋转角度（0/90/180/270），播放器会自动应用 */
    val rotation: Int = 0,
    val channels: Int = 0,
    val sampleRate: Int = 0,
    val language: String? = null,
    /** 色彩信息：判断 HDR / 杜比视界色彩范围用 */
    val colorTransfer: Int = 0,
    /** 杜比视界（MP4 里带 dvcC/dvvC 配置或 video/dolby-vision 轨） */
    val dolbyVision: Boolean = false,
    /** 杜比视界 Profile（5 = IPTPQc2 无 SDR/HDR10 兼容层；8 = HDR10 兼容；-1 = 未知） */
    val dolbyVisionProfile: Int = -1,
    val colorStandard: Int = 0,
    /** 色彩范围（MediaFormat.COLOR_RANGE_FULL=1 / LIMITED=2 / 0=未知） */
    val colorRange: Int = 0,
    val hdr: Boolean = false,
    /** 位深（MediaFormat 没直接给，按 profile/位深推断，取不到给 8） */
    val bitDepth: Int = 8,
    val profileName: String = "",
    /** PCM 采样位深常量（来自 Media3 C.PcmEncoding；-1 = 非 PCM 或未知） */
    val pcmEncoding: Int = -1
) {
    /** 像素数，用于和硬解边界比较 */
    val pixels: Long get() = width.toLong() * height.toLong()

    /** 是否为杜比视界 Profile 5（IPTPQc2 专有色彩空间，需硬件 DV 管线或 GLES 色彩校正） */
    val isDolbyVisionProfile5: Boolean get() = dolbyVision && dolbyVisionProfile == 5
}

/** 整个媒体的信息（播放器信息面板用） */
@Immutable
data class MediaInfo(
    val container: String,
    val durationMs: Long,
    val sizeBytes: Long,
    val video: TrackInfo?,
    val audioTracks: List<TrackInfo>,
    /** 拍摄机型（由 MP4/MOV 容器元数据或 Media3 MdtaMetadataEntry 解析） */
    val cameraModel: String? = null
) {
    val hasVideo: Boolean get() = video != null
    val isAudioOnly: Boolean get() = video == null && audioTracks.isNotEmpty()
}

/** MediaFormat 的键名兼容处理：不同 Android 版本暴露的键不一样 */
internal object FormatKeys {
    val ROTATION = runCatching { MediaFormat.KEY_ROTATION }.getOrDefault("rotation-degrees")
    val COLOR_TRANSFER = runCatching { MediaFormat.KEY_COLOR_TRANSFER }.getOrDefault("color-transfer")
    val COLOR_STANDARD = runCatching { MediaFormat.KEY_COLOR_STANDARD }.getOrDefault("color-standard")
    val COLOR_RANGE = runCatching { MediaFormat.KEY_COLOR_RANGE }.getOrDefault("color-range")
    val DURATION = runCatching { MediaFormat.KEY_DURATION }.getOrDefault("durationUs")
    val FRAME_RATE = "frame-rate"
    val PROFILE = "profile"
    val LEVEL = "level"
}
