package com.agallary.av.media

import android.content.Context
import android.net.Uri
import androidx.core.content.FileProvider
import com.agallary.util.AppLog
import java.io.File

/**
 * 实况照片 / Motion Photo：**一张 JPEG，末尾追加了一段 MP4**。
 *
 * 安卓生态里有两代写法：
 * · 一代（Google Camera / 三星 / 小米早期）：XMP 里写 `GCamera:MicroVideoOffset`，
 *   值表示"从文件末尾倒数多少字节是视频"；
 * · 二代（Motion Photo v2）：XMP 的 `Container:Directory` 里列出 item，视频同样在文件末尾。
 *
 * 不依赖 XMP 也能认出来：MP4 一定以 `ftyp` 盒开头，而 JPEG 的熵编码数据里
 * 出现 `ftyp` + 合法 box 长度 + 合法 brand 三件事同时成立的概率可以忽略。
 * 所以这里以"扫 ftyp"为主、XMP 只做加速与校准。
 */
object MotionPhoto {

    data class Segment(val offset: Int, val length: Int) {
        val end: Int get() = offset + length
    }

    /** 视频最多支持到 64MB（超过这个体积的实况照片极罕见，也不必为它多扫内存） */
    private const val MAX_SCAN = 64 * 1024 * 1024

    private val MP4_BRANDS = setOf("isom", "iso2", "iso4", "iso5", "iso6", "mp41", "mp42", "avc1", "hev1", "hvc1", "qt  ", "M4V ")

    /**
     * 判断是不是实况照片，并给出内嵌视频在文件里的位置。
     * @return null 表示不是实况照片（普通 JPEG / 其它格式）
     */
    fun detect(bytes: ByteArray): Segment? {
        if (bytes.size < 4096) return null
        // 必须是 JPEG（FFD8）
        if ((bytes[0].toInt() and 0xFF) != 0xFF || (bytes[1].toInt() and 0xFF) != 0xD8) return null

        // ① XMP 里的精确偏移（读到就信它，能省掉整段扫描）
        xmpSegment(bytes)?.let { return it }

        // ② 兜底：从文件尾部向前找 ftyp
        val scanStart = maxOf(2, bytes.size - MAX_SCAN)
        var i = bytes.size - 8
        while (i >= scanStart) {
            if (bytes[i] == 'f'.code.toByte() && bytes[i + 1] == 't'.code.toByte() &&
                bytes[i + 2] == 'y'.code.toByte() && bytes[i + 3] == 'p'.code.toByte()
            ) {
                segmentAt(bytes, i)?.let { return it }
            }
            i--
        }
        return null
    }

    /** 校验 ftyp 所在位置：box 长度合理、brand 合法、且前面紧接着 JPEG 的 EOI（FFD9） */
    private fun segmentAt(bytes: ByteArray, ftypPos: Int): Segment? {
        val boxStart = ftypPos - 4
        if (boxStart < 2) return null
        val size = readInt(bytes, boxStart)
        if (size < 16) return null
        // box 允许比文件短（个别机型会截断尾部 padding），但不能超出太多
        if (boxStart.toLong() + size > bytes.size + 8L) return null
        val brand = String(bytes, ftypPos + 4, 4, Charsets.US_ASCII)
        if (brand !in MP4_BRANDS) return null
        // 视频必须紧接在 JPEG 之后：box 前 0~8 字节内应有 FFD9
        val near = (boxStart downTo maxOf(0, boxStart - 64)).any { p ->
            p >= 1 && (bytes[p - 1].toInt() and 0xFF) == 0xFF && (bytes[p].toInt() and 0xFF) == 0xD9
        }
        if (!near) return null
        return Segment(boxStart, bytes.size - boxStart)
    }

    /**
     * 从 XMP 里取内嵌视频位置。两代规范都支持：
     * · 一代 `GCamera:MicroVideoOffset="N"`（距文件末尾的字节数）
     * · 二代 `Container:Directory` 里 `Item:Semantic="MotionPhoto"` 的 `Item:Length="N"`，
     *   同样是"从文件末尾倒数 N 字节"。小米/Google 相机的 MVIMG 多用二代，只带 Directory、
     *   没有 MicroVideoOffset —— 只认一代就会漏判（这是 1.4.8 漏掉 MVIMG 的原因）。
     */
    private fun xmpSegment(bytes: ByteArray): Segment? {
        val head = minOf(bytes.size, 512 * 1024)
        val text = String(bytes, 0, head, Charsets.ISO_8859_1)
        if (!text.contains("MotionPhoto", ignoreCase = true) &&
            !text.contains("MicroVideo", ignoreCase = true)
        ) {
            return null
        }

        // 一代
        Regex("MicroVideoOffset\\s*=\\s*\"(\\d+)\"").find(text)?.let { m ->
            val length = m.groupValues[1].toIntOrNull() ?: return@let
            if (length > 0 && length < bytes.size) {
                val offset = bytes.size - length
                return segmentAt(bytes, findFtypNear(bytes, offset)) ?: Segment(offset, length)
            }
        }

        // 二代：逐个 Container:Item 标签找 Semantic="MotionPhoto"
        for (item in Regex("""<Container:Item\b[^>]*>""").findAll(text)) {
            val tag = item.value
            if (!tag.contains("MotionPhoto", ignoreCase = true)) continue
            val length = Regex("""Item:Length\s*=\s*"(\d+)"""").find(tag)
                ?.groupValues?.get(1)?.toIntOrNull() ?: continue
            if (length <= 0 || length >= bytes.size) continue
            val offset = bytes.size - length
            return segmentAt(bytes, findFtypNear(bytes, offset)) ?: Segment(offset, length)
        }
        return null
    }

    /** 在给定位置附近（±4KB）定位真正的 ftyp，避免 XMP 偏移与实际差几个字节 */
    private fun findFtypNear(bytes: ByteArray, guess: Int): Int {
        val from = maxOf(0, guess - 4096)
        val to = minOf(bytes.size - 8, guess + 4096)
        var i = from
        while (i <= to) {
            if (bytes[i] == 'f'.code.toByte() && bytes[i + 1] == 't'.code.toByte() &&
                bytes[i + 2] == 'y'.code.toByte() && bytes[i + 3] == 'p'.code.toByte()
            ) {
                return i
            }
            i++
        }
        return guess
    }

    /**
     * 把内嵌视频抽成临时文件，返回可直接交给播放器/FileProvider 的 Uri。
     * 放在 cacheDir 下，系统空间紧张时会自己回收。
     */
    fun extract(context: Context, bytes: ByteArray, segment: Segment): Uri? = runCatching {
        val dir = File(context.cacheDir, "motion").apply { mkdirs() }
        // 只保留最近 3 条：之前是"删光再写"，如果上一遍 ExoPlayer 还没彻底释放，
        // 正在读的文件被删掉就会表现成"点了没反应/画面黑掉"。留几条更稳。
        dir.listFiles()?.filter { it.isFile }
            ?.sortedByDescending { it.lastModified() }
            ?.drop(3)
            ?.forEach { runCatching { it.delete() } }

        val file = File(dir, "motion_${System.currentTimeMillis()}.mp4")
        file.outputStream().use { out -> out.write(bytes, segment.offset, segment.length) }
        AppLog.i(
            "实况照片：抽出视频 写入=${file.length()} 期望=${segment.length} " +
                "offset=${segment.offset} 总长=${bytes.size} → ${file.name}"
        )
        if (file.length() != segment.length.toLong()) {
            AppLog.e("实况照片：写入长度与期望不一致，可能被截断")
        }
        FileProvider.getUriForFile(context, "${context.packageName}.files", file)
    }.onFailure { AppLog.e("实况照片：抽出视频失败 ${it.message}") }.getOrNull()

    private fun readInt(b: ByteArray, at: Int): Int =
        ((b[at].toInt() and 0xFF) shl 24) or ((b[at + 1].toInt() and 0xFF) shl 16) or
            ((b[at + 2].toInt() and 0xFF) shl 8) or (b[at + 3].toInt() and 0xFF)
}
