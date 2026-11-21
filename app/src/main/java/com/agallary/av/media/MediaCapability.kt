package com.agallary.av.media

import android.media.MediaCodecInfo
import android.media.MediaCodecList
import androidx.media3.exoplayer.mediacodec.MediaCodecInfo as Media3CodecInfo
import androidx.media3.exoplayer.mediacodec.MediaCodecSelector
import androidx.media3.exoplayer.mediacodec.MediaCodecUtil
import com.agallary.util.AppLog

/**
 * 硬解边界判定：**先问系统，再决定交给谁解**。
 *
 * 思路和图片那边一致（能硬解就硬解，否则软解），但视频多两个变量：
 *  · 帧率：解码器声明的是"某分辨率下的帧率范围"，8K@120 和 8K@30 结论不同；
 *  · 档位：H.264 的 High 10、HEVC 的 Main10 可能只有部分解码器支持。
 * 所以判断必须用 `VideoCapabilities.areSizeAndRateSupported(w, h, fps)`，而不是只看最大宽高。
 *
 * 判定分三层：
 *  1. 有硬件解码器且尺寸+帧率都在声明范围内 → [Channel.HARDWARE]；
 *  2. 没有硬件（或不满足）→ 看 FFmpeg 扩展（NextLib）是否覆盖该编码 → [Channel.SOFTWARE]；
 *  3. 都没有 → [Channel.UNSUPPORTED]，界面直接提示"本机没有该编码的解码器"。
 */
object MediaCapability {

    enum class Channel { HARDWARE, SOFTWARE, UNSUPPORTED, NONE }

    data class Decision(
        val channel: Channel,
        val reason: String,
        /** 命中的硬件解码器名（可能是 c2.qti.hevc.decoder） */
        val hardwareCodec: String? = null
    )

    /** NextLib 打包的 FFmpeg 覆盖的编码（见其 README；VVC/MPEG-2 属"尝试"） */
    private val FFMPEG_VIDEO = setOf(
        "video/avc", "video/hevc", "video/x-vnd.on2.vp8", "video/x-vnd.on2.vp9", "video/av01",
        // VVC/H.266：1.4.8 起自带编译了 libavcodec 的 vvc 解码器（实验性，单线程软解）
        "video/vvc"
    )
    private val FFMPEG_VIDEO_TENTATIVE = setOf("video/mpeg2")
    private val FFMPEG_AUDIO = setOf(
        "audio/mpeg", "audio/mp4a-latm", "audio/flac", "audio/opus", "audio/vorbis",
        "audio/ac3", "audio/eac3", "audio/vnd.dts", "audio/vnd.dts.hd", "audio/true-hd",
        "audio/alac", "audio/amr-nb", "audio/amr-wb", "audio/raw"
    )

    fun decide(info: MediaInfo): Decision {
        val video = info.video
            ?: return Decision(Channel.NONE, "纯音频，无需视频解码")
        val w = video.width
        val h = video.height
        val fps = video.frameRate

        val hw = findHardwareDecoder(video.mime, w, h, fps)
        if (hw != null) {
            return Decision(
                Channel.HARDWARE,
                "硬件解码：${codecLabel(video.mime)} ${w}×$h" +
                    (if (fps > 0) "@${"%.2f".format(fps)}fps" else "") + " 在 $hw 的能力范围内",
                hw
            )
        }

        val swCovered = video.mime in FFMPEG_VIDEO || video.mime in FFMPEG_VIDEO_TENTATIVE
        if (swCovered) {
            val tentative = video.mime in FFMPEG_VIDEO_TENTATIVE
            return Decision(
                Channel.SOFTWARE,
                "软件解码：本机没有能覆盖 ${w}×$h" + (if (fps > 0) "@${"%.2f".format(fps)}fps" else "") +
                    " 的${codecLabel(video.mime)}硬件解码器" +
                    if (tentative) "；该编码由 FFmpeg 软解（H.266 解码器为实验性，大分辨率可能掉帧）" else ""
            )
        }

        return Decision(
            Channel.UNSUPPORTED,
            "本机与内置 FFmpeg 都没有 ${codecLabel(video.mime)} 解码器"
        )
    }

    /**
     * 找能覆盖这个尺寸+帧率的硬件解码器；找不到返回 null。
     *
     * 注意：`isSizeSupported` 只判尺寸，很多机型 8K 声明支持但帧率只到 30，
     * 所以有 fps 时优先用 `areSizeAndRateSupported`。
     */
    private fun findHardwareDecoder(mime: String, width: Int, height: Int, fps: Float): String? {
        if (width <= 0 || height <= 0) return null
        return runCatching {
            val list = MediaCodecList(MediaCodecList.REGULAR_CODECS)
            var best: String? = null
            for (codec in list.codecInfos) {
                if (codec.isEncoder || !codec.isHardwareAccelerated) continue
                if (!codec.supportedTypes.any { it.equals(mime, true) }) continue
                val caps = runCatching { codec.getCapabilitiesForType(mime) }.getOrNull() ?: continue
                val video = caps.videoCapabilities ?: continue
                val ok = runCatching {
                    if (fps > 0f) {
                        video.areSizeAndRateSupported(width, height, fps.toDouble())
                    } else {
                        video.isSizeSupported(width, height)
                    }
                }.getOrDefault(false)
                if (ok) {
                    best = codec.name
                    break
                }
            }
            best
        }.getOrNull()
    }

    /** 编码的中文/通用名，用于界面与日志 */
    fun codecLabel(mime: String): String = when (mime) {
        "video/avc" -> "H.264"
        "video/hevc" -> "H.265/HEVC"
        "video/vvc" -> "H.266/VVC"
        "video/av01" -> "AV1"
        "video/x-vnd.on2.vp9" -> "VP9"
        "video/x-vnd.on2.vp8" -> "VP8"
        "video/mpeg2" -> "MPEG-2"
        "video/mp4v-es" -> "MPEG-4 Part 2"
        "audio/mpeg" -> "MP3"
        "audio/mp4a-latm" -> "AAC"
        "audio/opus" -> "Opus"
        "audio/flac" -> "FLAC"
        "audio/vorbis" -> "Vorbis"
        "audio/ac3" -> "AC-3"
        "audio/eac3" -> "E-AC-3"
        "audio/vnd.dts" -> "DTS"
        "audio/true-hd" -> "TrueHD"
        "audio/alac" -> "ALAC"
        else -> mime.substringAfter('/').uppercase()
    }

    /**
     * 按判定结果过滤候选解码器，交给 ExoPlayer。
     *
     * 为什么要自己做：ExoPlayer 默认"硬件优先 + 失败再换一个"，遇到 8K 这种
     * 声明支持、实际 configure 失败的组合要白试一次（实测每次 200~800ms）。
     * 我们已经算过边界，直接把它不擅长的通道过滤掉。
     *
     * 保底：过滤后为空就返回完整列表 —— 宁可试一次，也不能因为判断失误不能播。
     */
    class BoundarySelector(private val decision: Decision) : MediaCodecSelector {

        override fun getDecoderInfos(
            mimeType: String,
            requiresSecureDecoder: Boolean,
            requiresTunnelingDecoder: Boolean
        ): List<Media3CodecInfo> {
            val all = MediaCodecUtil.getDecoderInfos(mimeType, requiresSecureDecoder, requiresTunnelingDecoder)
            if (all.isEmpty()) return all
            // 只对视频轨做硬/软筛选：音频解码器基本都是软件实现，
            // 用视频的判定去过滤音频会误伤（例如强制软解时把音频硬件解也筛掉）
            if (!mimeType.startsWith("video/")) return all
            val filtered = when (decision.channel) {
                Channel.HARDWARE -> all.filter { it.hardwareAccelerated }
                Channel.SOFTWARE -> all.filter { !it.hardwareAccelerated }
                else -> all
            }
            if (filtered.isEmpty()) {
                AppLog.w("按${decision.channel}过滤后无可用解码器，回落到完整列表（${all.size} 个）")
                return all
            }
            AppLog.i("解码器候选（${decision.channel}）：${filtered.joinToString { it.name }}")
            return filtered
        }
    }
}
