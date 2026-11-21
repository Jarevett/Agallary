package com.agallary.av.media

import android.content.Context
import android.net.Uri
import com.agallary.format.FormatSniffer
import com.agallary.format.ImageFormat

/**
 * 媒体嗅探：只看文件头，**不看扩展名**。
 *
 * 和图片那套（[FormatSniffer]）是互补关系：先问图片识别，认不出再问这里。
 * 这样 AVIF/HEIC 依旧走看图，mp4/mkv/mp3 走播放器，两者不打架。
 */
object MediaSniffer {

    private const val PEEK = 64 * 1024

    /** 读文件头 64KB 判断类型（不解码、不整文件读入） */
    fun peek(context: Context, uri: Uri): SniffResult {
        val header = runCatching {
            context.contentResolver.openInputStream(uri)?.use { input ->
                val buf = ByteArray(PEEK)
                var off = 0
                while (off < buf.size) {
                    val n = input.read(buf, off, buf.size - off)
                    if (n <= 0) break
                    off += n
                }
                buf.copyOf(off)
            }
        }.getOrNull() ?: return SniffResult(MediaKind.UNKNOWN, "无法读取")

        val mime = runCatching { context.contentResolver.getType(uri) }.getOrNull()
        return sniff(header, mime)
    }

    fun sniff(bytes: ByteArray, mimeHint: String? = null): SniffResult {
        if (bytes.size < 12) return SniffResult(MediaKind.UNKNOWN, "文件太小")

        // 图片优先：能被图片识别器认出的，一律还走看图
        if (FormatSniffer.detect(bytes) != ImageFormat.UNKNOWN) {
            return SniffResult(MediaKind.IMAGE, "图片")
        }

        val hint = mimeHint?.lowercase().orEmpty()

        // ---- ISO BMFF（MP4/MOV/M4A/3GP）
        if (text(bytes, 4, 4) == "ftyp") {
            val brands = readBrands(bytes)
            val audioBrand = brands.any {
                it == "M4A " || it == "M4B " || it == "M4P " || it == "mp42" && hint.startsWith("audio/")
            }
            return when {
                hint.startsWith("audio/") -> SniffResult(MediaKind.AUDIO, "MP4 音频")
                hint.startsWith("video/") -> SniffResult(MediaKind.VIDEO, "MP4")
                audioBrand -> SniffResult(MediaKind.AUDIO, "MP4 音频")
                else -> SniffResult(MediaKind.VIDEO, "MP4")
            }
        }

        // ---- Matroska / WebM
        if (u8(bytes, 0) == 0x1A && u8(bytes, 1) == 0x45 && u8(bytes, 2) == 0xDF && u8(bytes, 3) == 0xA3) {
            val webm = indexOf(bytes, "webm".toByteArray(), 0, minOf(bytes.size, 4096)) >= 0
            return SniffResult(MediaKind.VIDEO, if (webm) "WebM" else "Matroska")
        }

        // ---- RIFF 家族：AVI / WAVE
        if (text(bytes, 0, 4) == "RIFF") {
            return when (text(bytes, 8, 4)) {
                "AVI " -> SniffResult(MediaKind.VIDEO, "AVI")
                "WAVE" -> SniffResult(MediaKind.AUDIO, "WAV")
                else -> SniffResult(MediaKind.UNKNOWN, "RIFF")
            }
        }

        // ---- ASF（WMV / WMA）：GUID 3026B2758E66CF11
        if (u8(bytes, 0) == 0x30 && u8(bytes, 1) == 0x26 &&
            u8(bytes, 2) == 0xB2 && u8(bytes, 3) == 0x75
        ) {
            return if (hint.startsWith("audio/") || hint.contains("wma")) {
                SniffResult(MediaKind.AUDIO, "ASF (WMA)")
            } else {
                SniffResult(MediaKind.VIDEO, "ASF (WMV)")
            }
        }

        // ---- FLV
        if (text(bytes, 0, 3) == "FLV") return SniffResult(MediaKind.VIDEO, "FLV")

        // ---- MPEG-TS：0x47 每 188/192 字节出现一次
        if (u8(bytes, 0) == 0x47 && (u8(bytes, 188) == 0x47 || u8(bytes, 192) == 0x47)) {
            return SniffResult(MediaKind.VIDEO, "MPEG-TS")
        }

        // ---- MPEG-PS
        if (u8(bytes, 0) == 0x00 && u8(bytes, 1) == 0x00 && u8(bytes, 2) == 0x01 && u8(bytes, 3) == 0xBA) {
            return SniffResult(MediaKind.VIDEO, "MPEG-PS")
        }

        // ---- 纯音频容器
        if (text(bytes, 0, 3) == "ID3") return SniffResult(MediaKind.AUDIO, "MP3")
        if (u8(bytes, 0) == 0xFF && (u8(bytes, 1) and 0xE0) == 0xE0 && (u8(bytes, 1) and 0x06) != 0) {
            // MPEG 音频帧同步字，再区分 ADTS AAC：0xF1/0xF9 是 AAC 的层位
            val adts = (u8(bytes, 1) == 0xF1 || u8(bytes, 1) == 0xF9)
            return SniffResult(MediaKind.AUDIO, if (adts) "AAC" else "MP3")
        }
        if (text(bytes, 0, 4) == "fLaC") return SniffResult(MediaKind.AUDIO, "FLAC")
        if (text(bytes, 0, 4) == "OggS") {
            val head = minOf(bytes.size, 8192)
            val opus = indexOf(bytes, "OpusHead".toByteArray(), 0, head) >= 0
            val theora = indexOf(bytes, "theora".toByteArray(), 0, head) >= 0
            val vorbis = indexOf(bytes, "vorbis".toByteArray(), 0, head) >= 0
            return when {
                theora -> SniffResult(MediaKind.VIDEO, "Ogg (Theora)")
                opus -> SniffResult(MediaKind.AUDIO, "Ogg (Opus)")
                vorbis -> SniffResult(MediaKind.AUDIO, "Ogg (Vorbis)")
                else -> SniffResult(MediaKind.AUDIO, "Ogg")
            }
        }

        // 兜底：按系统给的 MIME 判
        return when {
            hint.startsWith("video/") -> SniffResult(MediaKind.VIDEO, "未知容器")
            hint.startsWith("audio/") -> SniffResult(MediaKind.AUDIO, "未知容器")
            else -> SniffResult(MediaKind.UNKNOWN, "未知")
        }
    }

    /** MP4 的 brand 表：8=major，16 起是兼容 brand（12~15 是 minor version） */
    private fun readBrands(b: ByteArray): List<String> {
        val size = (((b[0].toInt() and 0xFF) shl 24) or ((b[1].toInt() and 0xFF) shl 16) or
            ((b[2].toInt() and 0xFF) shl 8) or (b[3].toInt() and 0xFF))
        if (size < 16 || size > b.size) return emptyList()
        val out = ArrayList<String>()
        var p = 8
        while (p + 4 <= size) {
            if (p == 12) {
                p += 4
                continue
            }
            out.add(text(b, p, 4))
            p += 4
        }
        return out
    }

    private fun text(b: ByteArray, off: Int, len: Int): String =
        if (off + len > b.size) "" else String(b, off, len, Charsets.US_ASCII)

    private fun u8(b: ByteArray, i: Int): Int = if (i < b.size) b[i].toInt() and 0xFF else -1

    private fun indexOf(b: ByteArray, needle: ByteArray, from: Int, to: Int): Int {
        var i = from
        while (i + needle.size <= to) {
            var ok = true
            for (k in needle.indices) if (b[i + k] != needle[k]) {
                ok = false; break
            }
            if (ok) return i
            i++
        }
        return -1
    }
}
