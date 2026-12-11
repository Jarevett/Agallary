package com.agallary.av.media

import android.content.Context
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import android.net.Uri
import com.agallary.util.AppLog

/**
 * 用平台的 MediaExtractor 读轨道信息（不解码）。
 *
 * 为什么不用第三方 ffprobe：NextLib 的 mediainfo 模块会再带一份原生库，
 * 而常见容器（MP4/MKV/TS/FLV/AVI）平台解析器都支持，够用且零额外体积。
 */
object MediaProbe {

    /** 取显示文件名（相册/文件管理器给的 DISPLAY_NAME） */
    fun displayName(context: Context, uri: Uri): String = runCatching {
        context.contentResolver.query(uri, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
            val idx = c.getColumnIndex(android.provider.OpenableColumns.DISPLAY_NAME)
            if (idx >= 0 && c.moveToFirst()) c.getString(idx) else null
        }
    }.getOrNull() ?: uri.lastPathSegment?.substringAfterLast('/') ?: "媒体文件"

    /** @param knownSize 调用方已知的文件大小（相册条目自带），>0 时不再查询 */
    fun probe(context: Context, uri: Uri, container: String, knownSize: Long = 0L): MediaInfo {
        var video: TrackInfo? = null
        val audios = ArrayList<TrackInfo>()
        var durationUs = 0L
        var sizeBytes = knownSize

        if (sizeBytes <= 0L) runCatching {
            context.contentResolver.query(uri, arrayOf(android.provider.OpenableColumns.SIZE), null, null, null)?.use { c ->
                val idx = c.getColumnIndex(android.provider.OpenableColumns.SIZE)
                if (idx >= 0 && c.moveToFirst() && !c.isNull(idx)) sizeBytes = c.getLong(idx)
            }
        }

        val extractor = MediaExtractor()
        try {
            extractor.setDataSource(context, uri, null)
            for (i in 0 until extractor.trackCount) {
                val format = runCatching { extractor.getTrackFormat(i) }.getOrNull() ?: continue
                val mime = format.getString(MediaFormat.KEY_MIME) ?: continue
                var track = parse(format, mime)
                if (mime.startsWith("video/") && video == null) {
                    // 平台 MediaExtractor 到 Android 16 仍不认识 VVC，会把 vvc1 轨标成
                    // video/x-unknown —— 这时靠 MP4 的 stsd sample entry 兜底纠正，
                    // 否则界面会把"有视频"的片子当成纯音频，只出个音符图标。
                    if (mime.contains("unknown", ignoreCase = true)) {
                        val fixed = fixUnknownVideoMime(context, uri, sizeBytes, track)
                        track = fixed
                        video = fixed
                    } else {
                        video = track
                    }
                }
                if (mime.startsWith("audio/")) audios.add(track)
                // 轨道时长（API 25+），比 retriever 便宜
                if (durationUs == 0L) {
                    durationUs = runCatching { format.getLong(FormatKeys.DURATION) }.getOrDefault(0L)
                }
            }
        } catch (t: Throwable) {
            AppLog.w("MediaExtractor 解析失败：${t.message}")
        } finally {
            runCatching { extractor.release() }
        }

        // 读取 MP4/MOV 的 moov 盒一次，同时服务于杜比视界 Profile 探测、HEVC 精确位深、拍摄机型与电影音轨补全（零重复 IO）
        val moovBytes = readIsoMoov(context, uri)
        val cameraModel = extractCameraModel(moovBytes)
        if (!cameraModel.isNullOrBlank()) {
            AppLog.i("[Probe] 拍摄机型=$cameraModel")
        }
        val hevcBitDepth = moovBytes?.let { parseHevcBitDepth(it) }
        if (hevcBitDepth != null && video != null) {
            video = video!!.copy(bitDepth = hevcBitDepth)
        }

        // 2.1.0：修复平台 MediaExtractor 给出 audio/x-unknown 或直接丢弃电影音轨（AC-3/E-AC-3/Atmos/TrueHD/DTS/DTS-HD/DTS:X/AC-4/MLP/ALAC/LPCM/MP2 等）
        val hasUnknownAudio = audios.any { MediaCapability.isUnknownMime(it.mime) }
        if (hasUnknownAudio || audios.isEmpty()) {
            val probedAudios = when {
                moovBytes != null -> probeAudioEntriesFromMoov(moovBytes)
                container.contains("Matroska", ignoreCase = true) ||
                    container.contains("WebM", ignoreCase = true) -> {
                    readRange(context, uri, 0L, 256 * 1024)?.let { probeAudioEntriesFromMkv(it) }.orEmpty()
                }
                else -> {
                    val head = readRange(context, uri, 0L, 256 * 1024)
                    if (head != null && head.size >= 4 &&
                        (head[0].toInt() and 0xFF) == 0x1A && (head[1].toInt() and 0xFF) == 0x45 &&
                        (head[2].toInt() and 0xFF) == 0xDF && (head[3].toInt() and 0xFF) == 0xA3
                    ) {
                        probeAudioEntriesFromMkv(head)
                    } else {
                        emptyList()
                    }
                }
            }
            if (probedAudios.isNotEmpty()) {
                if (audios.isEmpty()) {
                    probedAudios.forEach { (tag, mime) ->
                        audios.add(TrackInfo(isVideo = false, mime = mime, codecTag = tag))
                    }
                    AppLog.i("[Probe] 音频轨补全：${probedAudios.joinToString { "${it.second}(${it.first})" }}")
                } else {
                    var cursor = 0
                    for (i in audios.indices) {
                        if (MediaCapability.isUnknownMime(audios[i].mime)) {
                            val replacement = probedAudios.getOrNull(i) ?: probedAudios.getOrNull(cursor)
                            if (replacement != null) {
                                AppLog.i("[Probe] 音频编码纠正：${audios[i].mime} → ${replacement.second}（${replacement.first}）")
                                audios[i] = audios[i].copy(
                                    mime = replacement.second,
                                    codecTag = audios[i].codecTag.ifBlank { replacement.first }
                                )
                                cursor++
                            }
                        }
                    }
                }
            }
        }

        // 杜比视界：精确解析 dvcC / dvvC 盒的 dv_profile（Profile 5 = IPTPQc2 无 SDR/HDR10 兼容层）
        val v0 = video
        val dvCandidate = v0 != null && (
            v0.dolbyVision ||
                v0.mime.lowercase().let {
                    "hevc" in it || "dolby" in it || "av01" in it || "avc" in it || "unknown" in it
                }
            )
        if (dvCandidate) {
            val dvBuf = moovBytes ?: readRange(context, uri, 0L, 1024 * 1024)
            val dvBox = dvBuf?.let { parseDolbyVisionConfig(it) }
            if (dvBox != null) {
                val cur = video!!
                video = cur.copy(
                    dolbyVision = true,
                    dolbyVisionProfile = dvBox.profile,
                    hdr = true,
                    // 优先用 hvcC 实际位深（区分 8-bit 与 10-bit），无 hvcC 时默认按 10-bit
                    bitDepth = hevcBitDepth ?: maxOf(cur.bitDepth, 10),
                    codecTag = cur.codecTag.ifBlank { if (dvBox.profile == 5) "dvh1.05" else "dvhe" },
                    profileName = if (dvBox.profile >= 0) "Profile ${dvBox.profile}" else cur.profileName
                )
                AppLog.i("[Probe] 检测到杜比视界：profile=${dvBox.profile} blCompat=${dvBox.blCompatId} bitDepth=${video!!.bitDepth}")
            } else if (video!!.dolbyVision) {
                AppLog.i("[Probe] 检测到杜比视界轨（profile=${video!!.dolbyVisionProfile} bitDepth=${video!!.bitDepth}）")
            }
        }

        AppLog.i("轨道探测：video=${video?.mime ?: "无"} audio=${audios.size} 条")

        // 平台解析器可能整个丢掉不认识的视频轨（VVC/H.266 或无 DV 解码器时的 dvh1），
        // 连 unknown 轨道都不给。这时直接读 MP4 的 stsd sample entry，把视频轨补回来。
        if (video == null) {
            probeSampleEntryTrack(context, uri, sizeBytes, moovBytes)?.let {
                val dvBox = moovBytes?.let { b -> parseDolbyVisionConfig(b) }
                video = if (dvBox != null) {
                    it.copy(
                        dolbyVision = true,
                        dolbyVisionProfile = dvBox.profile,
                        hdr = true,
                        bitDepth = 10,
                        profileName = "Profile ${dvBox.profile}"
                    )
                } else {
                    it
                }
                AppLog.i("视频轨补全：${video!!.mime} ${video!!.width}×${video!!.height}（stsd ${video!!.codecTag} dvProfile=${video!!.dolbyVisionProfile}）")
            }
        }

        // 兜底：时长/尺寸拿不到时问 MediaMetadataRetriever
        if (durationUs <= 0L) {
            val mmr = MediaMetadataRetriever()
            durationUs = runCatching {
                mmr.setDataSource(context, uri)
                (mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L) * 1000
            }.getOrDefault(0L)
            runCatching { mmr.release() }
        }

        // 容器里没写 bitrate（本地 MP4 很常见）时按"文件大小 / 时长"估算，
        // 否则界面上的码率永远是"—"。视频按 85%、音频按 15% 粗分，拿到真实值就不估。
        val durationMs = durationUs / 1000
        if (sizeBytes > 0 && durationMs > 0) {
            val totalBps = (sizeBytes * 8_000 / durationMs.coerceAtLeast(1)).toInt()
            val hasVideo = video != null
            val hasAudio = audios.isNotEmpty()
            if (video != null && video.bitrate <= 0) {
                val share = if (hasAudio) 0.85 else 1.0
                video = video.copy(bitrate = (totalBps * share).toInt())
            }
            if (hasAudio) {
                val audioTracked = audios.sumOf { it.bitrate }
                val remain = (totalBps - (video?.bitrate ?: 0)).coerceAtLeast(0)
                if (audioTracked <= 0 && remain > 0) {
                    val per = remain / audios.size
                    for (i in audios.indices) audios[i] = audios[i].copy(bitrate = per)
                }
            }
            if (!hasVideo && !hasAudio && video == null) {
                // 纯音频：整体给第一条
            }
        }

        // 2.4.0 (#21)：纯音频精准识别真实容器与编码（自动跳过前置 ID3v2 标签，彻底修复非 MP3 音频误显 MP3）
        var resolvedContainer = container
        if (video == null) {
            val head = readRange(context, uri, 0L, 64 * 1024)
            val nameHint = runCatching { displayName(context, uri) }.getOrNull()
            val detected = detectAudioHeaderFormat(
                head = head,
                moovBytes = moovBytes,
                trackMime = audios.firstOrNull()?.mime,
                fileNameHint = nameHint
            )
            if (detected != null) {
                resolvedContainer = detected.first
                if (audios.isEmpty()) {
                    audios.add(TrackInfo(isVideo = false, mime = detected.second))
                } else if (MediaCapability.isUnknownMime(audios[0].mime)) {
                    audios[0] = audios[0].copy(mime = detected.second)
                }
                AppLog.i("[Probe] 纯音频格式修正：inContainer=$container → container=${detected.first} mime=${detected.second}")
            }
        }

        return MediaInfo(
            container = resolvedContainer,
            durationMs = durationMs,
            sizeBytes = sizeBytes,
            video = video,
            audioTracks = audios,
            cameraModel = cameraModel
        )
    }

    /**
     * 纯音频容器与编码精准探测（纯函数，便于 JVM 单元测试，2.4.0 #21）：
     * 1. 若文件以 ID3v2 标签开头（常见于带封面的 FLAC / WAV / AAC / APE / DSF / MP3），自动跳过 ID3v2 长度读取真实帧头；
     * 2. 依次按文件头魔数、MP4 `moov/stsd`、`MediaExtractor` 音轨 MIME 与文件名后缀准确归一化；
     * 3. 覆盖 FLAC / WAV / OGG / OPUS / M4A / AAC / ALAC / APE / WMA / AC-3 / E-AC-3 / DTS / DSF / DFF / AIFF / WavPack / MP3。
     */
    internal fun detectAudioHeaderFormat(
        head: ByteArray?,
        moovBytes: ByteArray? = null,
        trackMime: String? = null,
        fileNameHint: String? = null
    ): Pair<String, String>? {
        val ext = fileNameHint?.substringAfterLast('.', "")?.lowercase(java.util.Locale.ROOT).orEmpty()
        var hasId3 = false
        if (head != null && head.size >= 12) {
            var off = 0
            if (head[0] == 'I'.code.toByte() && head[1] == 'D'.code.toByte() && head[2] == '3'.code.toByte()) {
                hasId3 = true
                val tagSize = ((head[6].toInt() and 0x7F) shl 21) or
                    ((head[7].toInt() and 0x7F) shl 14) or
                    ((head[8].toInt() and 0x7F) shl 7) or
                    (head[9].toInt() and 0x7F)
                val footer = if ((head[5].toInt() and 0x10) != 0) 10 else 0
                off = 10 + tagSize + footer
            }
            if (off + 12 <= head.size) {
                detectMagicAt(head, off, moovBytes, trackMime, ext)?.let { return it }
            }
        }
        // 大封面 ID3v2 超出 64KB 或魔数未命中时，优先信任 MediaExtractor 真实音轨 MIME，其次按扩展名兜底
        audioFormatFromMime(trackMime, ext)?.let { return it }
        audioFormatFromExtension(ext)?.let { return it }
        return if (hasId3) "MP3" to "audio/mpeg" else null
    }

    private fun detectMagicAt(
        b: ByteArray,
        off: Int,
        moovBytes: ByteArray?,
        trackMime: String?,
        ext: String
    ): Pair<String, String>? {
        fun u8(i: Int): Int = if (off + i < b.size) b[off + i].toInt() and 0xFF else -1
        fun str(rel: Int, len: Int): String =
            if (off + rel + len <= b.size) String(b, off + rel, len, Charsets.US_ASCII) else ""

        if (str(0, 4) == "fLaC") return "FLAC" to "audio/flac"
        if (str(0, 4) == "RIFF" && str(8, 4) == "WAVE") return "WAV" to "audio/raw"
        if (str(0, 4) == "OggS") {
            val scanEnd = (off + 8192).coerceAtMost(b.size)
            val slice = if (off == 0 && scanEnd == b.size) b else b.copyOfRange(off, scanEnd)
            return when {
                indexOfAscii(slice, "OpusHead") -> "OPUS" to "audio/opus"
                indexOfAscii(slice, "vorbis") -> "OGG" to "audio/vorbis"
                indexOfAscii(slice, "FLAC") -> "OGG" to "audio/flac"
                else -> "OGG" to "audio/ogg"
            }
        }
        if (str(4, 4) == "ftyp") {
            val moovAudios = moovBytes?.let { probeAudioEntriesFromMoov(it) }.orEmpty()
            val firstMime = moovAudios.firstOrNull()?.second
                ?: trackMime?.takeIf { !MediaCapability.isUnknownMime(it) }
                ?: "audio/mp4a-latm"
            val label = when {
                firstMime.equals("audio/alac", true) -> "ALAC"
                ext == "m4a" || ext == "m4b" || ext == "m4p" -> "M4A"
                firstMime.equals("audio/flac", true) -> "FLAC"
                firstMime.equals("audio/opus", true) -> "OPUS"
                else -> "M4A"
            }
            return label to firstMime
        }
        if (str(0, 4) == "MAC ") return "APE" to "audio/ape"
        if (str(0, 4) == "wvpk") return "WavPack" to "audio/wavpack"
        if (str(0, 4) == "DSD ") return "DSF" to "audio/dsf"
        if (str(0, 4) == "FRM8") return "DFF" to "audio/dff"
        if (str(0, 4) == "FORM" && (str(8, 4) == "AIFF" || str(8, 4) == "AIFC")) {
            return "AIFF" to "audio/aiff"
        }
        if (u8(0) == 0x30 && u8(1) == 0x26 && u8(2) == 0xB2 && u8(3) == 0x75) {
            val mime = trackMime?.takeIf { !MediaCapability.isUnknownMime(it) } ?: "audio/x-ms-wma"
            return "WMA" to mime
        }
        if (u8(0) == 0x0B && u8(1) == 0x77) {
            val mime = trackMime?.takeIf { !MediaCapability.isUnknownMime(it) } ?: "audio/ac3"
            return (if (mime.contains("eac3", true)) "E-AC-3" else "AC-3") to mime
        }
        if ((u8(0) == 0x7F && u8(1) == 0xFE && u8(2) == 0x80 && u8(3) == 0x01) ||
            (u8(0) == 0xFE && u8(1) == 0x7F && u8(2) == 0x01 && u8(3) == 0x80) ||
            (u8(0) == 0x1F && u8(1) == 0xFF && u8(2) == 0xE8 && u8(3) == 0x00) ||
            (u8(0) == 0x64 && u8(1) == 0x58 && u8(2) == 0x20 && u8(3) == 0x25)
        ) {
            return "DTS" to "audio/vnd.dts"
        }
        if (u8(4) == 0xF8 && u8(5) == 0x72 && u8(6) == 0x6F && (u8(7) == 0xBA || u8(7) == 0xBB)) {
            return "TrueHD" to "audio/true-hd"
        }
        // ADTS AAC（sync=0xFFF, layer bits=00 → 0xF0/0xF1/0xF8/0xF9）
        if (u8(0) == 0xFF && (u8(1) and 0xF6) == 0xF0) {
            return "AAC" to "audio/aac"
        }
        // MPEG Audio Frame Sync（sync=11bits 0xFFE, layer != 00）
        if (u8(0) == 0xFF && (u8(1) and 0xE0) == 0xE0 && (u8(1) and 0x06) != 0) {
            val layer = u8(1) and 0x06
            return when (layer) {
                0x02 -> "MP3" to "audio/mpeg"
                0x04 -> "MP2" to "audio/mpeg-L2"
                0x06 -> "MP1" to "audio/mpeg-L1"
                else -> "MP3" to "audio/mpeg"
            }
        }
        return null
    }

    internal fun audioFormatFromMime(mime: String?, ext: String = ""): Pair<String, String>? {
        if (MediaCapability.isUnknownMime(mime)) return null
        val m = mime!!.trim().lowercase(java.util.Locale.ROOT)
        return when {
            m == "audio/flac" -> "FLAC" to m
            m == "audio/opus" -> "OPUS" to m
            m == "audio/vorbis" || m == "audio/ogg" -> "OGG" to m
            m == "audio/alac" -> "ALAC" to m
            m == "audio/mp4a-latm" || m == "audio/aac" || m == "audio/mp4" ->
                (if (ext == "m4a" || ext == "m4b") "M4A" else "AAC") to m
            m == "audio/raw" || m == "audio/l16" || m == "audio/wav" || m == "audio/x-wav" ->
                (if (ext == "aif" || ext == "aiff") "AIFF" else "WAV") to m
            m == "audio/ape" || m == "audio/x-ape" -> "APE" to m
            m == "audio/wavpack" || m == "audio/x-wavpack" -> "WavPack" to m
            m == "audio/dsf" || m == "audio/x-dsf" -> "DSF" to m
            m == "audio/dff" || m == "audio/x-dff" -> "DFF" to m
            m == "audio/aiff" || m == "audio/x-aiff" -> "AIFF" to m
            m.startsWith("audio/x-ms-wma") || m == "audio/wma" -> "WMA" to m
            m == "audio/ac3" -> "AC-3" to m
            m == "audio/eac3" || m == "audio/eac3-joc" -> "E-AC-3" to m
            m.startsWith("audio/vnd.dts") -> "DTS" to m
            m == "audio/true-hd" || m == "audio/mlp" -> "TrueHD" to m
            m == "audio/mpeg-l2" -> "MP2" to m
            m == "audio/mpeg-l1" -> "MP1" to m
            m == "audio/mpeg" -> "MP3" to m
            else -> null
        }
    }

    internal fun audioFormatFromExtension(ext: String): Pair<String, String>? = when (ext.lowercase(java.util.Locale.ROOT)) {
        "flac" -> "FLAC" to "audio/flac"
        "wav" -> "WAV" to "audio/raw"
        "ogg", "oga" -> "OGG" to "audio/vorbis"
        "opus" -> "OPUS" to "audio/opus"
        "m4a", "m4b", "m4p" -> "M4A" to "audio/mp4a-latm"
        "aac" -> "AAC" to "audio/aac"
        "alac" -> "ALAC" to "audio/alac"
        "ape" -> "APE" to "audio/ape"
        "wma" -> "WMA" to "audio/x-ms-wma"
        "ac3" -> "AC-3" to "audio/ac3"
        "eac3", "ec3" -> "E-AC-3" to "audio/eac3"
        "dts" -> "DTS" to "audio/vnd.dts"
        "dsf" -> "DSF" to "audio/dsf"
        "dff" -> "DFF" to "audio/dff"
        "aif", "aiff" -> "AIFF" to "audio/aiff"
        "wv" -> "WavPack" to "audio/wavpack"
        "mp3" -> "MP3" to "audio/mpeg"
        "mp2" -> "MP2" to "audio/mpeg-L2"
        else -> null
    }

    /** stsd 里的视频 sample entry 四字符码 → 标准 MIME */
    private val SAMPLE_ENTRY_MIME = linkedMapOf(
        "dvh1" to "video/dolby-vision",
        "dvhe" to "video/dolby-vision",
        "vvc1" to "video/vvc",
        "vvi1" to "video/vvc",
        "hvc1" to "video/hevc",
        "hev1" to "video/hevc",
        "avc1" to "video/avc",
        "avc3" to "video/avc",
        "av01" to "video/av01",
        "vp09" to "video/x-vnd.on2.vp9",
        "vp08" to "video/x-vnd.on2.vp8"
    )

    /** ISO BMFF (MP4/MOV) stsd 里的音频 sample entry 四字符码 → 标准 MIME */
    private val AUDIO_SAMPLE_ENTRY_MIME = linkedMapOf(
        "ec-3" to "audio/eac3",
        "ac-3" to "audio/ac3",
        "ac-4" to "audio/ac4",
        "mlpa" to "audio/true-hd",
        "dtsx" to "audio/vnd.dts.uhd",
        "dtsl" to "audio/vnd.dts.hd",
        "dtsh" to "audio/vnd.dts.hd",
        "dtse" to "audio/vnd.dts.hd;profile=lbr",
        "dtsc" to "audio/vnd.dts",
        "mhm1" to "audio/mhm1",
        "mha1" to "audio/mha1",
        "alac" to "audio/alac",
        "fLaC" to "audio/flac",
        "Opus" to "audio/opus",
        "mp4a" to "audio/mp4a-latm",
        "lpcm" to "audio/raw",
        "ipcm" to "audio/raw",
        "twos" to "audio/raw",
        "sowt" to "audio/raw",
        "in24" to "audio/raw",
        "in32" to "audio/raw",
        "fl32" to "audio/raw",
        "fl64" to "audio/raw",
        "raw " to "audio/raw",
        "ulaw" to "audio/g711-mlaw",
        "alaw" to "audio/g711-alaw",
        "samr" to "audio/3gpp",
        "sawb" to "audio/amr-wb",
        ".mp3" to "audio/mpeg"
    )

    /**
     * 从 MP4/MOV 的 `moov` 盒结构化解析音频轨道 `stsd` sample entry（按轨道顺序返回 `FourCC to MIME`）。
     * 对 `ec-3` 额外检查子盒 `dec3` 的 JOC 标志以精确识别 Dolby Atmos (`audio/eac3-joc`)。
     */
    internal fun probeAudioEntriesFromMoov(moov: ByteArray): List<Pair<String, String>> {
        if (moov.size < 16) return emptyList()
        val results = ArrayList<Pair<String, String>>()
        forEachBox(moov, 0, moov.size) { type, bStart, bEnd ->
            if (type != "trak") return@forEachBox
            forEachBox(moov, bStart, bEnd) { mType, mStart, mEnd ->
                if (mType != "mdia") return@forEachBox
                forEachBox(moov, mStart, mEnd) { iType, iStart, iEnd ->
                    if (iType != "minf") return@forEachBox
                    forEachBox(moov, iStart, iEnd) { sType, sStart, sEnd ->
                        if (sType != "stbl") return@forEachBox
                        forEachBox(moov, sStart, sEnd) { bType, stsdStart, stsdEnd ->
                            // stsd 是 FullBox：4B version+flags + 4B entry_count，之后是 sample entry 盒序列
                            if (bType != "stsd" || stsdStart + 8 >= stsdEnd) return@forEachBox
                            forEachBox(moov, stsdStart + 8, stsdEnd) { entryTag, eStart, eEnd ->
                                val baseMime = AUDIO_SAMPLE_ENTRY_MIME[entryTag] ?: return@forEachBox
                                val resolvedMime = if (entryTag == "ec-3" && hasEc3JocExtension(moov, eStart, eEnd)) {
                                    "audio/eac3-joc"
                                } else {
                                    baseMime
                                }
                                results.add(entryTag to resolvedMime)
                            }
                        }
                    }
                }
            }
        }
        return results
    }

    /** 检查 `ec-3` sample entry 内部的 `dec3` 盒是否声明了 JOC (Dolby Atmos) 扩展 */
    private fun hasEc3JocExtension(buf: ByteArray, entryStart: Int, entryEnd: Int): Boolean {
        var cursor = entryStart
        while (cursor + 12 <= entryEnd) {
            val at = indexOfTag(buf, "dec3", cursor) ?: break
            if (at >= entryEnd) break
            val boxSize = if (at >= 4) readBe32(buf, at - 4) else -1
            val payloadStart = at + 4
            val boxEnd = (at - 4 + boxSize).coerceAtMost(entryEnd)
            if (boxSize in 13..256 && boxEnd - payloadStart >= 5) {
                // ETSI TS 102 366 Annex F: 若尾部存在 flag_ec3_extension_type_a (LSB=1) 与非零 complexity_index_type_a (1..16)
                val extFlag = buf[boxEnd - 2].toInt() and 0x01
                val complexity = buf[boxEnd - 1].toInt() and 0xFF
                if (extFlag == 1 && complexity in 1..16) return true
            }
            cursor = at + 4
        }
        return false
    }

    /** Matroska / WebM EBML `CodecID`（`0x86`）→ 标准音频 MIME + 简短 codecTag */
    private fun mapMkvAudioCodecId(codecId: String): Pair<String, String>? {
        val id = codecId.trim().uppercase(java.util.Locale.ROOT)
        return when {
            id == "A_EAC3" -> "ec-3" to "audio/eac3"
            id == "A_AC3" -> "ac-3" to "audio/ac3"
            id == "A_AC4" -> "ac-4" to "audio/ac4"
            id == "A_TRUEHD" -> "mlpa" to "audio/true-hd"
            id == "A_MLP" -> "mlp" to "audio/mlp"
            id == "A_DTS/LOSSLESS" -> "dtsl" to "audio/vnd.dts.hd"
            id == "A_DTS/EXPRESS" -> "dtse" to "audio/vnd.dts.hd;profile=lbr"
            id == "A_DTS" || id.startsWith("A_DTS/") -> "dtsc" to "audio/vnd.dts"
            id == "A_ALAC" -> "alac" to "audio/alac"
            id == "A_FLAC" -> "fLaC" to "audio/flac"
            id == "A_OPUS" -> "Opus" to "audio/opus"
            id == "A_VORBIS" -> "vorbis" to "audio/vorbis"
            id == "A_AAC" || id.startsWith("A_AAC/") -> "mp4a" to "audio/mp4a-latm"
            id == "A_MPEG/L3" -> "mp3" to "audio/mpeg"
            id == "A_MPEG/L2" -> "mp2" to "audio/mpeg-L2"
            id == "A_MPEG/L1" -> "mp1" to "audio/mpeg-L1"
            id == "A_PCM/INT/LIT" || id == "A_PCM/INT/BIG" || id == "A_PCM/FLOAT/IEEE" -> "lpcm" to "audio/raw"
            id == "A_MS/ACM" -> "wma" to "audio/x-ms-wma"
            id == "A_WAVPACK4" -> "wv" to "audio/wavpack"
            id == "A_TTA1" -> "tta" to "audio/tta"
            else -> null
        }
    }

    /**
     * 扫描 Matroska / WebM 文件头中的 EBML `CodecID` 元素（ID=`0x86`）提取所有音频编码。
     * 按轨道出现顺序返回 `codecTag to MIME` 列表。
     */
    internal fun probeAudioEntriesFromMkv(bytes: ByteArray): List<Pair<String, String>> {
        if (bytes.size < 8) return emptyList()
        val results = ArrayList<Pair<String, String>>()
        var i = 0
        while (i + 4 < bytes.size) {
            if ((bytes[i].toInt() and 0xFF) == 0x86) {
                val lenByte = bytes[i + 1].toInt() and 0xFF
                // 单字节 EBML VINT 长度：0x81..0xBF（长度 1..63，所有 Matroska CodecID 均在 4..32 字节内）
                if ((lenByte and 0x80) != 0) {
                    val strLen = lenByte and 0x7F
                    if (strLen in 4..40 && i + 2 + strLen <= bytes.size &&
                        bytes[i + 2] == 'A'.code.toByte() && bytes[i + 3] == '_'.code.toByte()
                    ) {
                        val codecId = String(bytes, i + 2, strLen, Charsets.US_ASCII)
                        mapMkvAudioCodecId(codecId)?.let { results.add(it) }
                        i += 2 + strLen
                        continue
                    }
                }
            }
            i++
        }
        return results
    }

    /**
     * 平台解析器给出 video/x-unknown 时，读文件头/尾的 stsd sample entry 纠正 MIME。
     * 只在前 4MB 找不到时才读尾部 —— moov 可能压在文件末尾（相机直出常见）。
     */
    private fun fixUnknownVideoMime(
        context: Context,
        uri: Uri,
        sizeBytes: Long,
        track: TrackInfo
    ): TrackInfo {
        val head = readRange(context, uri, 0L, 4 * 1024 * 1024)
        var hit = head?.let { findSampleEntry(it) }
        if (hit == null && sizeBytes > 4L * 1024 * 1024) {
            val tailStart = (sizeBytes - 4L * 1024 * 1024).coerceAtLeast(0L)
            hit = readRange(context, uri, tailStart, 4 * 1024 * 1024)?.let { findSampleEntry(it) }
        }
        if (hit == null) {
            AppLog.w("视频编码未知：文件头和尾部都没找到 stsd sample entry")
            return track
        }
        AppLog.i("视频编码纠正：video/x-unknown → ${hit.second}（${hit.first}）")
        return track.copy(mime = hit.second, codecTag = hit.first)
    }

    /**
     * 从 stsd 的 VisualSampleEntry 直接读出编码与宽高。
     * 布局：entry_size(4) + type(4) + reserved(6) + data_ref_index(2) + pre_defined(2)
     *      + reserved(2) + pre_defined(12) + width(2) + height(2)
     * 所以 type 位置 +28 就是 width，+30 是 height。
     */
    private fun probeSampleEntryTrack(
        context: Context,
        uri: Uri,
        sizeBytes: Long,
        moovBytes: ByteArray? = null
    ): TrackInfo? {
        if (moovBytes != null) {
            findEntryWithSize(moovBytes)?.let { return it }
        }
        val head = readRange(context, uri, 0L, 4 * 1024 * 1024)
        var hit = head?.let { findEntryWithSize(it) }
        if (hit == null && sizeBytes > 4L * 1024 * 1024) {
            val tailStart = (sizeBytes - 4L * 1024 * 1024).coerceAtLeast(0L)
            hit = readRange(context, uri, tailStart, 4 * 1024 * 1024)?.let { findEntryWithSize(it) }
        }
        return hit
    }

    private fun findEntryWithSize(bytes: ByteArray): TrackInfo? {
        for ((tag, mime) in SAMPLE_ENTRY_MIME) {
            val at = indexOfTag(bytes, tag) ?: continue
            if (at + 30 >= bytes.size) continue
            val w = ((bytes[at + 28].toInt() and 0xFF) shl 8) or (bytes[at + 29].toInt() and 0xFF)
            val h = ((bytes[at + 30].toInt() and 0xFF) shl 8) or (bytes[at + 31].toInt() and 0xFF)
            return TrackInfo(
                isVideo = true,
                mime = mime,
                codecTag = tag,
                width = w,
                height = h
            )
        }
        return null
    }

    private fun indexOfTag(hay: ByteArray, tag: String): Int? {
        val n = tag.toByteArray(Charsets.US_ASCII)
        val last = hay.size - n.size
        var i = 0
        while (i <= last) {
            if (hay[i] == n[0]) {
                var j = 1
                while (j < n.size && hay[i + j] == n[j]) j++
                if (j == n.size) return i
            }
            i++
        }
        return null
    }

    private fun findSampleEntry(bytes: ByteArray): Pair<String, String>? {
        // 逐个四字符码做子串匹配：4MB × 9 个候选，几十毫秒，且只在 unknown 时执行
        for ((tag, mime) in SAMPLE_ENTRY_MIME) {
            if (indexOfAscii(bytes, tag)) return tag to mime
        }
        return null
    }

    private fun indexOfAscii(hay: ByteArray, needle: String): Boolean {
        val n = needle.toByteArray(Charsets.US_ASCII)
        val last = hay.size - n.size
        var i = 0
        while (i <= last) {
            if (hay[i] == n[0]) {
                var j = 1
                while (j < n.size && hay[i + j] == n[j]) j++
                if (j == n.size) return true
            }
            i++
        }
        return false
    }

    /**
     * 解析 ISO/IEC 14496-15 hvcC（HEVCDecoderConfigurationRecord）的实际亮度位深：
     * payload[17] 低 3 位为 bitDepthLumaMinus8（0 → 8bit，2 → 10bit）。
     */
    private fun parseHevcBitDepth(bytes: ByteArray): Int? {
        var searchFrom = 0
        while (searchFrom + 26 <= bytes.size) {
            val at = indexOfTag(bytes, "hvcC", searchFrom) ?: break
            val boxSize = if (at >= 4) readBe32(bytes, at - 4) else -1
            val payloadStart = at + 4
            if (boxSize in 27..4096 && payloadStart + 18 < bytes.size && bytes[payloadStart].toInt() == 1) {
                val depth = (bytes[payloadStart + 17].toInt() and 0x07) + 8
                if (depth == 8 || depth == 10 || depth == 12) return depth
            }
            searchFrom = at + 4
        }
        return null
    }

    private data class DolbyVisionConfig(val profile: Int, val blCompatId: Int)

    /**
     * 解析 ISO BMFF 中的 dvcC / dvvC（DOVIDecoderConfigurationRecord）：
     * - offset 0: dv_version_major (8b)
     * - offset 1: dv_version_minor (8b)
     * - offset 2: dv_profile (高 7b) + dv_level MSB (1b)
     * - offset 3: dv_level (高 5b) + rpu/el/bl flags (3b)
     * - offset 4: dv_bl_signal_compatibility_id (高 4b)
     */
    private fun parseDolbyVisionConfig(bytes: ByteArray): DolbyVisionConfig? {
        for (tag in arrayOf("dvcC", "dvvC")) {
            var searchFrom = 0
            while (searchFrom + 12 <= bytes.size) {
                val at = indexOfTag(bytes, tag, searchFrom) ?: break
                // 校验 4 字节前方的 box 长度（dvcC 标准长度通常为 32 = 8 字节头 + 24 字节负载）
                val boxSize = if (at >= 4) readBe32(bytes, at - 4) else -1
                val payloadStart = at + 4
                if (boxSize in 13..256 && payloadStart + 5 <= bytes.size) {
                    val profile = (bytes[payloadStart + 2].toInt() and 0xFF) ushr 1
                    val blCompat = (bytes[payloadStart + 4].toInt() and 0xFF) ushr 4
                    if (profile in 0..20) {
                        return DolbyVisionConfig(profile, blCompat)
                    }
                }
                searchFrom = at + 4
            }
        }
        return null
    }

    private fun indexOfTag(hay: ByteArray, tag: String, from: Int): Int? {
        val n = tag.toByteArray(Charsets.US_ASCII)
        val last = hay.size - n.size
        var i = from.coerceAtLeast(0)
        while (i <= last) {
            if (hay[i] == n[0]) {
                var j = 1
                while (j < n.size && hay[i + j] == n[j]) j++
                if (j == n.size) return i
            }
            i++
        }
        return null
    }

    /**
     * MP4/MOV：顺着顶层 box 头（8/16 字节）跳到 moov 并读出完整负载（上限 32MB）。
     * @return null = 不是 ISO BMFF 或读不了
     */
    private fun readIsoMoov(context: Context, uri: Uri): ByteArray? = runCatching {
        context.contentResolver.openFileDescriptor(uri, "r")?.use { pfd ->
            java.io.FileInputStream(pfd.fileDescriptor).channel.use { ch ->
                val size = ch.size()
                val hdr = java.nio.ByteBuffer.allocate(16)
                var pos = 0L
                var first = true
                while (pos + 8 <= size) {
                    hdr.clear(); hdr.limit(16)
                    ch.position(pos)
                    while (hdr.hasRemaining() && ch.read(hdr) > 0) Unit
                    if (hdr.position() < 8) return@use null
                    hdr.flip()
                    var boxSize = hdr.getInt(0).toLong() and 0xFFFFFFFFL
                    val type = String(ByteArray(4) { hdr.get(4 + it) }, Charsets.US_ASCII)
                    if (first && type != "ftyp") return@use null
                    first = false
                    var headerLen = 8
                    if (boxSize == 1L) { if (hdr.limit() < 16) return@use null; boxSize = hdr.getLong(8); headerLen = 16 }
                    else if (boxSize == 0L) boxSize = size - pos
                    if (boxSize < headerLen) return@use null
                    if (type == "moov") {
                        val len = (boxSize - headerLen).coerceAtMost(32L * 1024 * 1024).toInt()
                        val buf = java.nio.ByteBuffer.allocate(len)
                        ch.position(pos + headerLen)
                        while (buf.hasRemaining() && ch.read(buf) > 0) Unit
                        return@use buf.array()
                    }
                    pos += boxSize
                }
                null
            }
        }
    }.getOrNull()

    /**
     * 从 MP4/MOV 的 moov 负载中提取拍摄厂商与机型：
     * - `moov/meta/keys` + `moov/meta/ilst`（`com.android.manufacturer`、`com.android.model`、`com.apple.quicktime.make/model`、`com.xiaomi.product.marketname`）
     * - `moov/udta/meta/...`、`moov/udta/©mak`、`©mod`、`manu`、`modl`
     * - `ilst` 内 `©mak`/`©mod` 及 iTunes `----` 自由格式原子
     */
    private fun extractCameraModel(moov: ByteArray?): String? {
        if (moov == null || moov.size < 16) return null
        var make: String? = null
        var model: String? = null
        var marketName: String? = null

        fun acceptTag(key: String, rawValue: String) {
            val v = cleanMetaText(rawValue) ?: return
            when (key.lowercase()) {
                "com.android.manufacturer", "com.apple.quicktime.make", "manufacturer", "make", "©mak", "manu" ->
                    if (make == null) make = v
                "com.android.model", "com.apple.quicktime.model", "model", "©mod", "modl" ->
                    if (model == null) model = v
                "com.xiaomi.product.marketname" ->
                    if (marketName == null) marketName = v
            }
        }

        fun parseMeta(buf: ByteArray, start: Int, end: Int) {
            // ISO meta 为 FullBox（跳过 4 字节 version+flags）；部分 QuickTime MOV 无该 4 字节，自动探测
            val childStart = if (start + 12 <= end && looksLikeBoxSequence(buf, start + 4, end)) {
                start + 4
            } else {
                start
            }
            val keyMap = HashMap<Int, String>()
            var ilstRange: Pair<Int, Int>? = null
            forEachBox(buf, childStart, end) { type, bodyStart, bodyEnd ->
                when (type) {
                    "keys" -> {
                        if (bodyStart + 8 <= bodyEnd) {
                            val count = readBe32(buf, bodyStart + 4)
                            var p = bodyStart + 8
                            var idx = 1
                            while (idx <= count && p + 8 <= bodyEnd) {
                                val entrySize = readBe32(buf, p)
                                if (entrySize < 8 || p + entrySize > bodyEnd) break
                                val keyName = String(buf, p + 8, entrySize - 8, Charsets.UTF_8)
                                keyMap[idx] = keyName
                                p += entrySize
                                idx++
                            }
                        }
                    }
                    "ilst" -> ilstRange = bodyStart to bodyEnd
                }
            }
            val (iStart, iEnd) = ilstRange ?: return
            forEachBox(buf, iStart, iEnd) { rawType, itemStart, itemEnd ->
                // 1) mdta 1-based index（如 0x00000001）
                val indexId = readBe32(buf, itemStart - 4)
                val mappedKey = keyMap[indexId]
                if (mappedKey != null) {
                    extractIlstDataText(buf, itemStart, itemEnd)?.let { acceptTag(mappedKey, it) }
                } else if (rawType == "----") {
                    var freeName: String? = null
                    var freeVal: String? = null
                    forEachBox(buf, itemStart, itemEnd) { subType, sStart, sEnd ->
                        if (subType == "name" && sStart + 4 < sEnd) {
                            freeName = String(buf, sStart + 4, sEnd - sStart - 4, Charsets.UTF_8)
                        } else if (subType == "data") {
                            freeVal = decodeDataBoxPayload(buf, sStart, sEnd)
                        }
                    }
                    if (freeName != null && freeVal != null) acceptTag(freeName!!, freeVal!!)
                } else if (isCameraFourCc(buf, itemStart - 4)) {
                    val tag = fourCcName(buf, itemStart - 4)
                    extractIlstDataText(buf, itemStart, itemEnd)?.let { acceptTag(tag, it) }
                }
            }
        }

        fun walkUdta(buf: ByteArray, start: Int, end: Int) {
            forEachBox(buf, start, end) { type, bStart, bEnd ->
                if (type == "meta") {
                    parseMeta(buf, bStart, bEnd)
                } else if (isCameraFourCc(buf, bStart - 4)) {
                    val tag = fourCcName(buf, bStart - 4)
                    decodeQuickTimeString(buf, bStart, bEnd)?.let { acceptTag(tag, it) }
                }
            }
        }

        forEachBox(moov, 0, moov.size) { type, bStart, bEnd ->
            when (type) {
                "meta" -> parseMeta(moov, bStart, bEnd)
                "udta" -> walkUdta(moov, bStart, bEnd)
            }
        }
        return mergeCameraModel(make, marketName ?: model)
    }

    /** 合并并去重厂商与机型（例如 Xiaomi + Xiaomi 15 Ultra → Xiaomi 15 Ultra） */
    fun mergeCameraModel(make: String?, model: String?): String? {
        val mk = cleanMetaText(make)
        val md = cleanMetaText(model)
        return when {
            mk != null && md != null -> if (md.contains(mk, ignoreCase = true)) md else "$mk $md"
            md != null -> md
            mk != null -> mk
            else -> null
        }
    }

    private fun cleanMetaText(raw: String?): String? =
        raw?.replace("\u0000", "")?.trim()?.takeIf { it.isNotEmpty() }

    private fun isCameraFourCc(buf: ByteArray, typeOff: Int): Boolean {
        if (typeOff < 0 || typeOff + 4 > buf.size) return false
        val b0 = buf[typeOff].toInt() and 0xFF
        val s3 = String(buf, typeOff + 1, 3, Charsets.ISO_8859_1)
        if (b0 == 0xA9 && (s3 == "mak" || s3 == "mod")) return true
        val s4 = String(buf, typeOff, 4, Charsets.ISO_8859_1)
        return s4 == "manu" || s4 == "modl"
    }

    private fun fourCcName(buf: ByteArray, typeOff: Int): String {
        val b0 = buf[typeOff].toInt() and 0xFF
        return if (b0 == 0xA9) "©" + String(buf, typeOff + 1, 3, Charsets.ISO_8859_1)
        else String(buf, typeOff, 4, Charsets.ISO_8859_1)
    }

    private fun extractIlstDataText(buf: ByteArray, start: Int, end: Int): String? {
        var found: String? = null
        forEachBox(buf, start, end) { type, bStart, bEnd ->
            if (type == "data" && found == null) {
                found = decodeDataBoxPayload(buf, bStart, bEnd)
            }
        }
        return found
    }

    private fun decodeDataBoxPayload(buf: ByteArray, start: Int, end: Int): String? {
        // data box 负载：4 字节 typeIndicator + 4 字节 locale + 内容
        if (start + 8 >= end) return null
        val typeIndicator = readBe32(buf, start)
        val pStart = start + 8
        val len = end - pStart
        val charset = if (typeIndicator == 2) Charsets.UTF_16BE else Charsets.UTF_8
        return cleanMetaText(String(buf, pStart, len, charset))
    }

    private fun decodeQuickTimeString(buf: ByteArray, start: Int, end: Int): String? {
        if (start >= end) return null
        // 可能是内嵌 data box，也可能是 QuickTime 2B len + 2B lang + text
        extractIlstDataText(buf, start, end)?.let { return it }
        if (start + 4 < end) {
            val strLen = ((buf[start].toInt() and 0xFF) shl 8) or (buf[start + 1].toInt() and 0xFF)
            if (strLen in 1..(end - start - 4)) {
                return cleanMetaText(String(buf, start + 4, strLen, Charsets.UTF_8))
            }
        }
        return cleanMetaText(String(buf, start, end - start, Charsets.UTF_8))
    }

    private fun looksLikeBoxSequence(buf: ByteArray, start: Int, end: Int): Boolean {
        if (start + 8 > end) return false
        val sz = readBe32(buf, start)
        if (sz < 8 || start + sz > end) return false
        val t = String(buf, start + 4, 4, Charsets.ISO_8859_1)
        return t == "hdlr" || t == "keys" || t == "ilst" || t == "free"
    }

    private fun forEachBox(
        buf: ByteArray,
        start: Int,
        end: Int,
        action: (type: String, bodyStart: Int, bodyEnd: Int) -> Unit
    ) {
        var pos = start
        while (pos + 8 <= end) {
            var size = readBe32(buf, pos).toLong() and 0xFFFFFFFFL
            val type = String(buf, pos + 4, 4, Charsets.ISO_8859_1)
            var headerLen = 8
            if (size == 1L && pos + 16 <= end) {
                size = ((readBe32(buf, pos + 8).toLong() and 0xFFFFFFFFL) shl 32) or
                    (readBe32(buf, pos + 12).toLong() and 0xFFFFFFFFL)
                headerLen = 16
            } else if (size == 0L) {
                size = (end - pos).toLong()
            }
            if (size < headerLen || pos + size > end) break
            action(type, pos + headerLen, (pos + size).toInt())
            pos += size.toInt()
        }
    }

    private fun readBe32(b: ByteArray, off: Int): Int =
        ((b[off].toInt() and 0xFF) shl 24) or
            ((b[off + 1].toInt() and 0xFF) shl 16) or
            ((b[off + 2].toInt() and 0xFF) shl 8) or
            (b[off + 3].toInt() and 0xFF)

    private fun readRange(context: Context, uri: Uri, start: Long, length: Int): ByteArray? =
        runCatching {
            context.contentResolver.openInputStream(uri)?.use { input ->
                var skipped = 0L
                while (skipped < start) {
                    val s = input.skip(start - skipped)
                    if (s <= 0) break
                    skipped += s
                }
                val buf = ByteArray(length)
                var off = 0
                while (off < length) {
                    val n = input.read(buf, off, length - off)
                    if (n <= 0) break
                    off += n
                }
                if (off == 0) null else buf.copyOf(off)
            }
        }.getOrNull()

    private fun parse(format: MediaFormat, mime: String): TrackInfo {
        fun int(key: String, def: Int = 0): Int = runCatching { format.getInteger(key) }.getOrDefault(def)
        fun float(key: String, def: Float = 0f): Float = runCatching { format.getFloat(key) }.getOrDefault(def)

        val transfer = int(FormatKeys.COLOR_TRANSFER, -1)
        val standard = int(FormatKeys.COLOR_STANDARD, -1)
        val range = int(FormatKeys.COLOR_RANGE, 0)
        // COLOR_TRANSFER_ST2084(PQ)=6、HLG=7 是 HDR 的判定依据
        val isDvMime = mime.equals("video/dolby-vision", ignoreCase = true)
        val hdr = transfer == 6 || transfer == 7 || isDvMime

        val codecTag = runCatching {
            // MediaFormat 会给出 "avc1"/"hvc1"/"dvh1.05" 这类四字符码（API 24+ 才稳定）
            format.getString("codecs-string")
        }.getOrNull().orEmpty()
        val effectiveMime = if (MediaCapability.isUnknownMime(mime) && codecTag.isNotBlank()) {
            MediaCapability.resolveMimeFromCodecTag(codecTag) ?: mime
        } else {
            mime
        }
        val rawProfile = int(FormatKeys.PROFILE, -1)
        val dvProfile = when {
            codecTag.startsWith("dvh1.05", ignoreCase = true) ||
                codecTag.startsWith("dvhe.05", ignoreCase = true) -> 5
            isDvMime && rawProfile == android.media.MediaCodecInfo.CodecProfileLevel.DolbyVisionProfileDvheStn -> 5
            else -> -1
        }

        val language = runCatching { format.getString(MediaFormat.KEY_LANGUAGE) }.getOrNull()

        val isHevc10 = effectiveMime.equals("video/hevc", ignoreCase = true) && (
            rawProfile == android.media.MediaCodecInfo.CodecProfileLevel.HEVCProfileMain10 ||
                rawProfile == android.media.MediaCodecInfo.CodecProfileLevel.HEVCProfileMain10HDR10 ||
                rawProfile == android.media.MediaCodecInfo.CodecProfileLevel.HEVCProfileMain10HDR10Plus
            )

        return TrackInfo(
            isVideo = effectiveMime.startsWith("video/"),
            mime = effectiveMime,
            codecTag = codecTag,
            width = int(MediaFormat.KEY_WIDTH),
            height = int(MediaFormat.KEY_HEIGHT),
            frameRate = float(FormatKeys.FRAME_RATE),
            bitrate = int(MediaFormat.KEY_BIT_RATE),
            rotation = int(FormatKeys.ROTATION),
            channels = int(MediaFormat.KEY_CHANNEL_COUNT),
            sampleRate = int(MediaFormat.KEY_SAMPLE_RATE),
            language = language,
            colorTransfer = transfer,
            dolbyVision = isDvMime || dvProfile >= 0,
            dolbyVisionProfile = dvProfile,
            colorStandard = standard,
            colorRange = range,
            hdr = hdr,
            // HEVC Main10 / HDR 按 10bit 记，其余按 8bit
            bitDepth = if (isHevc10 || hdr) 10 else 8,
            profileName = if (dvProfile >= 0) "Profile $dvProfile" else profileName(rawProfile, effectiveMime)
        )
    }

    private fun profileName(profile: Int, mime: String): String = when {
        profile < 0 -> ""
        mime == "video/avc" -> when (profile) {
            1 -> "Baseline"; 2 -> "Main"; 4 -> "High"; 8 -> "High 10"; 9 -> "High 4:2:2"
            else -> "profile $profile"
        }
        mime == "video/hevc" -> when (profile) {
            1 -> "Main"; 2 -> "Main 10"; 3 -> "Main Still"; 4 -> "Format Range"
            else -> "profile $profile"
        }
        else -> "profile $profile"
    }
}
