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

    /** 随包 FFmpeg 确认具备纯软件解码能力的视频编码（与 [FfmpegVideoCodecPolicy] 同源，不含 `video/av01`） */
    private val FFMPEG_VIDEO: Set<String> get() = FfmpegVideoCodecPolicy.ALLOWED_SW_VIDEO_MIMES
    private val FFMPEG_VIDEO_TENTATIVE = setOf("video/vvc", "video/mpeg2")
    private val FFMPEG_AUDIO = setOf(
        "audio/mpeg", "audio/mpeg-L1", "audio/mpeg-L2", "audio/mp4a-latm", "audio/aac",
        "audio/flac", "audio/opus", "audio/vorbis",
        "audio/ac3", "audio/eac3", "audio/eac3-joc",
        "audio/vnd.dts", "audio/vnd.dts.hd", "audio/vnd.dts.hd;profile=lbr",
        "audio/vnd.dts.uhd", "audio/vnd.dts.uhd;profile=p2",
        "audio/true-hd", "audio/mlp", "audio/alac",
        "audio/3gpp", "audio/amr-nb", "audio/amr-wb",
        "audio/g711-mlaw", "audio/g711-alaw", "audio/raw",
        "audio/x-ms-wma", "audio/x-ms-wmav2", "audio/x-ms-wmapro", "audio/x-ms-wmalossless", "audio/wma",
        "audio/x-pcm-dvd", "audio/x-pcm-bluray"
    )

    fun decide(info: MediaInfo): Decision {
        val video = info.video
            ?: return Decision(Channel.NONE, "纯音频，无需视频解码")
        val w = video.width
        val h = video.height
        val fps = video.frameRate

        val hw = if (video.mime.equals("video/dolby-vision", true)) {
            findHardwareDolbyVisionDecoder(w, h, fps)
                ?: findHardwareDecoder("video/hevc", w, h, fps, video.bitDepth)
        } else {
            findHardwareDecoder(video.mime, w, h, fps, video.bitDepth)
        }
        if (hw != null) {
            return Decision(
                Channel.HARDWARE,
                "硬件解码：${codecLabel(video.mime)} ${w}×$h" +
                    (if (fps > 0) "@${"%.2f".format(fps)}fps" else "") + " 在 $hw 的能力范围内",
                hw
            )
        }

        val sysSw = findSystemSoftwareDecoder(video.mime)
        val ffSw = FfmpegVideoCodecPolicy.isAllowedVideoMime(video.mime)
        val swCovered = sysSw != null ||
            ffSw ||
            video.mime.equals("video/dolby-vision", true)
        if (swCovered) {
            val tentative = video.mime in FFMPEG_VIDEO_TENTATIVE && sysSw == null
            val swDetail = when {
                sysSw != null -> "；改由系统软解 $sysSw 解码"
                tentative -> "；该编码由 FFmpeg 软解（实验性，大分辨率可能掉帧）"
                else -> ""
            }
            return Decision(
                Channel.SOFTWARE,
                "软件解码：本机没有能覆盖 ${w}×$h" + (if (fps > 0) "@${"%.2f".format(fps)}fps" else "") +
                    " 的${codecLabel(video.mime)}硬件解码器$swDetail"
            )
        }

        return Decision(
            Channel.UNSUPPORTED,
            "本机与内置 FFmpeg 都没有 ${codecLabel(video.mime)} 解码器"
        )
    }

    /** 查找设备是否具备原生硬件杜比视界解码器（video/dolby-vision） */
    fun findHardwareDolbyVisionDecoder(width: Int, height: Int, fps: Float): String? {
        return runCatching {
            val list = MediaCodecList(MediaCodecList.REGULAR_CODECS)
            for (codec in list.codecInfos) {
                if (codec.isEncoder || !codec.isHardwareAccelerated) continue
                if (!codec.supportedTypes.any { it.equals("video/dolby-vision", true) }) continue
                if (width <= 0 || height <= 0) return@runCatching codec.name
                val caps = runCatching { codec.getCapabilitiesForType("video/dolby-vision") }.getOrNull() ?: continue
                val video = caps.videoCapabilities ?: continue
                val ok = runCatching {
                    if (fps > 0f) video.areSizeAndRateSupported(width, height, fps.toDouble())
                    else video.isSizeSupported(width, height)
                }.getOrDefault(false)
                if (ok) return@runCatching codec.name
            }
            null
        }.getOrNull()
    }

    /**
     * 找能覆盖这个尺寸+帧率的硬件解码器；找不到返回 null。
     *
     * 注意：`isSizeSupported` 只判尺寸，很多机型 8K 声明支持但帧率只到 30，
     * 所以有 fps 时优先用 `areSizeAndRateSupported`。
     */
    private fun findHardwareDecoder(
        mime: String,
        width: Int,
        height: Int,
        fps: Float,
        bitDepth: Int = 8
    ): String? {
        if (width <= 0 || height <= 0) return null
        val needHevc10 = mime.equals("video/hevc", ignoreCase = true) && bitDepth >= 10
        return runCatching {
            val list = MediaCodecList(MediaCodecList.REGULAR_CODECS)
            var best: String? = null
            for (codec in list.codecInfos) {
                if (codec.isEncoder || !codec.isHardwareAccelerated) continue
                if (!codec.supportedTypes.any { it.equals(mime, true) }) continue
                val caps = runCatching { codec.getCapabilitiesForType(mime) }.getOrNull() ?: continue
                if (needHevc10 && !supportsHevc10Bit(caps)) {
                    AppLog.i("[Capability] 跳过仅 8-bit 的 HEVC 硬件解码器 ${codec.name}（需要 ${bitDepth}-bit Main10）")
                    continue
                }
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

    /** 查找系统内置软件 MediaCodec 解码器（如 Android 10+ 的 `c2.android.av1-dav1d.decoder` / `c2.android.av1.decoder`） */
    private fun findSystemSoftwareDecoder(mime: String): String? {
        return runCatching {
            val list = MediaCodecList(MediaCodecList.REGULAR_CODECS)
            val candidates = list.codecInfos
                .filter { codec ->
                    !codec.isEncoder &&
                        !codec.isHardwareAccelerated &&
                        codec.supportedTypes.any { it.equals(mime, ignoreCase = true) }
                }
                .map { MediaCodecOrdering.Candidate(it.name, it.name, hardwareAccelerated = false) }
            MediaCodecOrdering.orderForSoftwareOnlyFallback(mime, candidates).firstOrNull()
        }.getOrNull()
    }

    private fun supportsHevc10Bit(caps: MediaCodecInfo.CodecCapabilities): Boolean =
        caps.profileLevels.any {
            it.profile == MediaCodecInfo.CodecProfileLevel.HEVCProfileMain10 ||
                it.profile == MediaCodecInfo.CodecProfileLevel.HEVCProfileMain10HDR10 ||
                it.profile == MediaCodecInfo.CodecProfileLevel.HEVCProfileMain10HDR10Plus
        }

    /** 判断 MIME 是否为未识别占位（空、通配符或包含 unknown） */
    fun isUnknownMime(mime: String?): Boolean {
        if (mime.isNullOrBlank()) return true
        val m = mime.trim().lowercase(java.util.Locale.ROOT)
        if (m == "unknown" || m.endsWith("/*")) return true
        val sub = m.substringAfter('/', m)
        return sub.isBlank() || sub == "unknown" || sub == "x-unknown" || sub.contains("unknown")
    }

    /** 将容器四字符码 / RFC 6381 codecs 字符串归一化为标准音频 MIME */
    fun resolveMimeFromCodecTag(tag: String?): String? {
        if (tag.isNullOrBlank()) return null
        val t = tag.trim().lowercase(java.util.Locale.ROOT)
        return when {
            t.startsWith("ec-3") || t.startsWith("ec+3") ->
                if (t.contains("joc")) "audio/eac3-joc" else "audio/eac3"
            t.startsWith("ac-3") -> "audio/ac3"
            t.startsWith("ac-4") -> "audio/ac4"
            t.startsWith("mlpa") -> "audio/true-hd"
            t.startsWith("dtsx") -> "audio/vnd.dts.uhd"
            t.startsWith("dtsl") || t.startsWith("dtsh") -> "audio/vnd.dts.hd"
            t.startsWith("dtse") -> "audio/vnd.dts.hd;profile=lbr"
            t.startsWith("dtsc") || t == "dts" -> "audio/vnd.dts"
            t.startsWith("mhm1") || t.startsWith("mha1") -> "audio/mhm1"
            t.startsWith("alac") -> "audio/alac"
            t.startsWith("flac") -> "audio/flac"
            t.startsWith("opus") -> "audio/opus"
            t.startsWith("vorbis") -> "audio/vorbis"
            t.startsWith("mp4a") -> "audio/mp4a-latm"
            t.startsWith("lpcm") || t.startsWith("ipcm") || t == "twos" || t == "sowt" ||
                t == "in24" || t == "in32" || t == "fl32" || t == "fl64" || t == "raw" -> "audio/raw"
            t == "ulaw" -> "audio/g711-mlaw"
            t == "alaw" -> "audio/g711-alaw"
            t == "samr" -> "audio/3gpp"
            t == "sawb" -> "audio/amr-wb"
            t == ".mp3" || t == "mp3" -> "audio/mpeg"
            t == "mp2" -> "audio/mpeg-L2"
            t == "mp1" -> "audio/mpeg-L1"
            t.startsWith("wmapro") -> "audio/x-ms-wmapro"
            t.startsWith("wma") -> "audio/x-ms-wma"
            else -> null
        }
    }

    /** 编码的简洁通用名，用于界面与日志（精简 H.265 / H.266，完整覆盖电影音轨格式，绝不输出 UNKNOWN/X-UNKNOWN） */
    fun codecLabel(mime: String, codecs: String? = null, pcmEncoding: Int = -1): String {
        val raw = mime.trim().lowercase(java.util.Locale.ROOT)
        val c = codecs?.trim()?.lowercase(java.util.Locale.ROOT).orEmpty()
        val m = if (isUnknownMime(raw)) {
            resolveMimeFromCodecTag(c)?.lowercase(java.util.Locale.ROOT) ?: return ""
        } else {
            raw
        }
        return when (m) {
            // 视频编码
            "video/avc" -> "H.264"
            "video/hevc" -> "H.265"
            "video/dolby-vision" -> "Dolby Vision"
            "video/vvc" -> "H.266"
            "video/av01" -> "AV1"
            "video/x-vnd.on2.vp9" -> "VP9"
            "video/x-vnd.on2.vp8" -> "VP8"
            "video/mpeg2" -> "MPEG-2"
            "video/mpeg" -> "MPEG-1"
            "video/mp4v-es" -> "MPEG-4"
            "video/x-ms-wmv", "video/x-ms-wmv2" -> "WMV"
            "video/wvc1" -> "VC-1"
            // 电影与无损音频编码
            "audio/ac3" -> "AC-3"
            "audio/eac3-joc" -> "Dolby Atmos"
            "audio/eac3" -> if ("joc" in c) "Dolby Atmos" else "E-AC-3"
            "audio/ac4" -> "Dolby AC-4"
            "audio/true-hd" -> "TrueHD"
            "audio/mlp" -> "MLP"
            "audio/vnd.dts.uhd", "audio/vnd.dts.uhd;profile=p2" -> "DTS:X"
            "audio/vnd.dts.hd;profile=lbr" -> "DTS Express"
            "audio/vnd.dts.hd" -> when {
                c.startsWith("dtsx") -> "DTS:X"
                c.startsWith("dtsl") -> "DTS-HD MA"
                c.startsWith("dtsh") -> "DTS-HD HRA"
                c.startsWith("dtse") -> "DTS Express"
                else -> "DTS-HD"
            }
            "audio/vnd.dts" -> when {
                c.startsWith("dtsx") -> "DTS:X"
                c.startsWith("dtsl") -> "DTS-HD MA"
                c.startsWith("dtsh") -> "DTS-HD"
                c.startsWith("dtse") -> "DTS Express"
                else -> "DTS"
            }
            "audio/mhm1", "audio/mha1" -> "MPEG-H 3D"
            "audio/alac" -> "ALAC"
            "audio/flac" -> "FLAC"
            "audio/opus" -> "Opus"
            "audio/vorbis" -> "Vorbis"
            "audio/mp4a-latm", "audio/aac" -> when {
                c.startsWith("mp4a.40.29") -> "HE-AAC v2"
                c.startsWith("mp4a.40.5") -> "HE-AAC"
                c.startsWith("mp4a.40.42") -> "xHE-AAC"
                else -> "AAC"
            }
            "audio/mpeg" -> "MP3"
            "audio/mpeg-l2" -> "MP2"
            "audio/mpeg-l1" -> "MP1"
            "audio/raw", "audio/l16" -> pcmLabel(pcmEncoding)
            "audio/x-pcm-dvd" -> "DVD PCM"
            "audio/x-pcm-bluray" -> "Blu-ray PCM"
            "audio/g711-mlaw" -> "PCM μ-law"
            "audio/g711-alaw" -> "PCM A-law"
            "audio/3gpp", "audio/amr-nb" -> "AMR-NB"
            "audio/amr-wb" -> "AMR-WB"
            "audio/x-ms-wmapro" -> "WMA Pro"
            "audio/x-ms-wmalossless" -> "WMA Lossless"
            "audio/x-ms-wma", "audio/x-ms-wmav2", "audio/wma" -> "WMA"
            "audio/ape", "audio/x-ape" -> "APE"
            "audio/wavpack", "audio/x-wavpack" -> "WavPack"
            "audio/tta", "audio/x-tta" -> "TTA"
            "audio/dsf", "audio/x-dsf" -> "DSF"
            "audio/dff", "audio/x-dff", "audio/dsd" -> "DSD"
            "audio/aiff", "audio/x-aiff" -> "AIFF"
            "audio/ogg" -> "OGG"
            else -> m.substringAfter('/').takeIf { it.isNotBlank() && !it.contains("unknown") }
                ?.uppercase(java.util.Locale.ROOT)
                ?: ""
        }
    }

    private fun pcmLabel(pcmEncoding: Int): String = when (pcmEncoding) {
        androidx.media3.common.C.ENCODING_PCM_8BIT -> "PCM 8-bit"
        androidx.media3.common.C.ENCODING_PCM_16BIT,
        androidx.media3.common.C.ENCODING_PCM_16BIT_BIG_ENDIAN -> "PCM 16-bit"
        androidx.media3.common.C.ENCODING_PCM_24BIT,
        androidx.media3.common.C.ENCODING_PCM_24BIT_BIG_ENDIAN -> "PCM 24-bit"
        androidx.media3.common.C.ENCODING_PCM_32BIT,
        androidx.media3.common.C.ENCODING_PCM_32BIT_BIG_ENDIAN -> "PCM 32-bit"
        androidx.media3.common.C.ENCODING_PCM_FLOAT -> "PCM Float"
        else -> "PCM"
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
            var all = MediaCodecUtil.getDecoderInfos(mimeType, requiresSecureDecoder, requiresTunnelingDecoder)
            // 无原生杜比视界解码器时回落到 HEVC 解码器（配合 GLES IPTPQc2 着色器做色彩还原）
            if (all.isEmpty() && mimeType.equals("video/dolby-vision", true)) {
                all = MediaCodecUtil.getDecoderInfos("video/hevc", requiresSecureDecoder, requiresTunnelingDecoder)
            }
            if (all.isEmpty()) return all
            // 只对视频轨做硬/软筛选：音频解码器基本都是软件实现，
            // 用视频的判定去过滤音频会误伤（例如强制软解时把音频硬件解也筛掉）
            if (!mimeType.startsWith("video/")) return all
            val filtered = when (decision.channel) {
                Channel.HARDWARE -> all.filter { it.hardwareAccelerated }
                Channel.SOFTWARE -> MediaCodecOrdering.orderForSoftwareOnlyFallback(
                    mimeType = mimeType,
                    candidates = all.map { MediaCodecOrdering.Candidate(it, it.name, it.hardwareAccelerated) }
                )
                else -> MediaCodecOrdering.orderForNormalPlayback(
                    mimeType = mimeType,
                    candidates = all.map { MediaCodecOrdering.Candidate(it, it.name, it.hardwareAccelerated) }
                )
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
