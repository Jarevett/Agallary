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
        context.contentResolver.query(uri, null, null, null, null)?.use { c ->
            val idx = c.getColumnIndex(android.provider.OpenableColumns.DISPLAY_NAME)
            if (idx >= 0 && c.moveToFirst()) c.getString(idx) else null
        }
    }.getOrNull() ?: uri.lastPathSegment?.substringAfterLast('/') ?: "媒体文件"

    fun probe(context: Context, uri: Uri, container: String): MediaInfo {
        var video: TrackInfo? = null
        val audios = ArrayList<TrackInfo>()
        var durationUs = 0L
        var sizeBytes = 0L

        runCatching {
            context.contentResolver.query(uri, null, null, null, null)?.use { c ->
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

        // 杜比视界：MP4 的 dvcC/dvvC box 只在 HEVC 里出现，平台解析器完全不上报，
        // 只能自己扫文件头。带 DV 的片子用普通 hevc 硬解会明显偏绿（profile 5 是 IPT 编码）。
        if (video != null) {
            val head = readRange(context, uri, 0L, 4 * 1024 * 1024)
            if (head != null && (indexOfAscii(head, "dvcC") || indexOfAscii(head, "dvvC"))) {
                video = video!!.copy(dolbyVision = true, codecTag = video!!.codecTag.ifBlank { "dvhe" })
                AppLog.i("检测到杜比视界（dvcC/dvvC），颜色可能依赖设备 DV 解码器")
            }
        }

        AppLog.i("轨道探测：video=${video?.mime ?: "无"} audio=${audios.size} 条")

        // 平台解析器可能整个丢掉不认识的视频轨（VVC/H.266 在 Android 16 及以下就是这样），
        // 连 unknown 轨道都不给。这时直接读 MP4 的 stsd sample entry，把视频轨补回来。
        if (video == null) {
            probeSampleEntryTrack(context, uri, sizeBytes)?.let {
                video = it
                AppLog.i("视频轨补全：${it.mime} ${it.width}×${it.height}（stsd ${it.codecTag}）")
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

        return MediaInfo(
            container = container,
            durationMs = durationMs,
            sizeBytes = sizeBytes,
            video = video,
            audioTracks = audios
        )
    }

    /** stsd 里的视频 sample entry 四字符码 → 标准 MIME */
    private val SAMPLE_ENTRY_MIME = linkedMapOf(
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
    private fun probeSampleEntryTrack(context: Context, uri: Uri, sizeBytes: Long): TrackInfo? {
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
        // COLOR_TRANSFER_ST2084(PQ)=6、HLG=7 是 HDR 的判定依据
        val hdr = transfer == 6 || transfer == 7

        val codecTag = runCatching {
            // MediaFormat 会给出 "avc1"/"hvc1" 这类四字符码（API 24+ 才稳定）
            format.getString("codecs-string")
        }.getOrNull().orEmpty()

        val language = runCatching { format.getString(MediaFormat.KEY_LANGUAGE) }.getOrNull()

        return TrackInfo(
            isVideo = mime.startsWith("video/"),
            mime = mime,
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
            colorStandard = standard,
            hdr = hdr,
            // 位深没有标准键：HDR 一律按 10bit 记，其余 8bit（够用于展示）
            bitDepth = if (hdr) 10 else 8,
            profileName = profileName(int(FormatKeys.PROFILE, -1), mime)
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
