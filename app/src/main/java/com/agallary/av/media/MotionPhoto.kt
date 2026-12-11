package com.agallary.av.media

import android.content.Context
import android.net.Uri
import android.os.ParcelFileDescriptor
import androidx.core.content.FileProvider
import com.agallary.av.media.motion.ByteArrayMotionSource
import com.agallary.av.media.motion.FileChannelMotionSource
import com.agallary.av.media.motion.MotionPhotoPipeline
import com.agallary.format.ImageFormat
import com.agallary.util.AppLog
import com.agallary.util.UriIo
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.RandomAccessFile
import java.nio.ByteBuffer

/**
 * 单文件实况照片 / Motion Photo 检测与抽取门面：
 *
 * 完整覆盖 7 大手机品牌（Google Pixel、OPPO/OnePlus/Realme、vivo/iQOO、三星 Galaxy、
 * 小米/Redmi/POCO、华为、荣耀）的单文件嵌入式实况封装（JPEG / HEIC / AVIF），
 * 底层采用完全解耦的有序策略管线（见 [com.agallary.av.media.motion.MotionPhotoPipeline]）：
 * · 自动强校验内嵌 MP4（`ftyp` + `moov`/`moof` + `mdat`）并精准裁切 SEF / LIVE_ / vivo uuid 尾部；
 * · `ByteArray` / `File` / `Uri` 三入口共享同一套流式 [com.agallary.av.media.motion.MotionSource]，
 *   大文件（含 8K / >100MB 实况照片）零全文件进堆。
 */
object MotionPhoto {

    data class Segment(
        val offset: Long,
        val length: Long,
        val brand: MotionPhotoBrand = MotionPhotoBrand.GENERIC,
        val protocol: MotionPhotoProtocol = MotionPhotoProtocol.GENERIC_TAIL_SCAN,
        val presentationTimestampUs: Long = 0L,
        val trailingBytesTrimmed: Long = 0L
    ) {
        val end: Long get() = offset + length
    }

    private const val NON_SEEKABLE_CAP = 24 * 1024 * 1024
    private const val EXTRACT_BUF_BYTES = 64 * 1024

    /** 单文件实况照片可能寄生的图片容器格式（JPEG / HEIC / AVIF） */
    fun isCandidateFormat(format: ImageFormat?): Boolean =
        format == ImageFormat.JPEG || format == ImageFormat.HEIF || format == ImageFormat.AVIF

    /** 从堆内字节数组检测单文件实况照片。 */
    fun detect(bytes: ByteArray): Segment? =
        MotionPhotoPipeline.detect(ByteArrayMotionSource(bytes))

    /** 从本地文件通过 `FileChannel` 零全文件进堆流式检测（同样用于 JVM 单元测试双通道验证）。 */
    fun detect(file: File): Segment? = runCatching {
        if (!file.isFile || file.length() < 256L) return null
        RandomAccessFile(file, "r").use { raf ->
            raf.channel.use { ch ->
                MotionPhotoPipeline.detect(FileChannelMotionSource(ch, ch.size()))
            }
        }
    }.getOrNull()

    /**
     * 从 Android Uri 流式检测单文件实况照片：
     * 优先走 `ParcelFileDescriptor` -> `FileChannel` 精准随机读，避免 >24MB 超大图整文件进堆；
     * 仅对不可 seek 的虚拟流回退到 ≤24MB 缓冲。
     */
    fun detect(context: Context, uri: Uri): Segment? {
        val pfd = openReadPfd(context, uri)
        if (pfd != null) {
            val channelResult = runCatching {
                pfd.use { descriptor ->
                    FileInputStream(descriptor.fileDescriptor).channel.use { ch ->
                        val fileSize = ch.size()
                        if (fileSize <= 0L) return@use DetectChannelOutcome.NonSeekable
                        DetectChannelOutcome.Result(
                            MotionPhotoPipeline.detect(FileChannelMotionSource(ch, fileSize))
                        )
                    }
                }
            }.getOrNull()
            when (channelResult) {
                is DetectChannelOutcome.Result -> return channelResult.segment
                DetectChannelOutcome.NonSeekable, null -> Unit
            }
        }

        // 非 seekable 流兜底（限 24MB 以内防止 OOM）
        return runCatching {
            val bytes = UriIo.openForRead(context, uri)?.use { input ->
                val out = ByteArrayOutputStream()
                val buf = ByteArray(EXTRACT_BUF_BYTES)
                var total = 0
                while (true) {
                    val n = input.read(buf)
                    if (n < 0) break
                    if (total + n > NON_SEEKABLE_CAP) return@use null
                    out.write(buf, 0, n)
                    total += n
                }
                out.toByteArray()
            } ?: return@runCatching null
            detect(bytes)
        }.getOrNull()
    }

    private sealed class DetectChannelOutcome {
        data class Result(val segment: Segment?) : DetectChannelOutcome()
        data object NonSeekable : DetectChannelOutcome()
    }

    /**
     * 把纯净裁剪后的内嵌 MP4 抽成临时文件（仅用于非 seekable 来源或 MediaProbe 兜底）。
     * 严格只拷贝 `[segment.offset, segment.offset + segment.length)`，不包含已被裁切的厂商尾标。
     */
    fun extract(context: Context, bytes: ByteArray, segment: Segment): Uri? = runCatching {
        if (segment.offset < 0L || segment.length <= 0L || segment.offset + segment.length > bytes.size) {
            AppLog.e("实况照片：抽取参数越界 offset=${segment.offset} length=${segment.length} size=${bytes.size}")
            return null
        }
        val file = createMotionTempFile(context)
        file.outputStream().use { out ->
            out.write(bytes, segment.offset.toInt(), segment.length.toInt())
        }
        AppLog.i(
            "实况照片：抽出视频 brand=${segment.brand.name} protocol=${segment.protocol.name} " +
                "写入=${file.length()} 期望=${segment.length} offset=${segment.offset} " +
                "trimmed=${segment.trailingBytesTrimmed} → ${file.name}"
        )
        if (file.length() != segment.length) {
            AppLog.e("实况照片：写入长度与期望不一致，可能被截断")
        }
        FileProvider.getUriForFile(context, "${context.packageName}.files", file)
    }.onFailure { AppLog.e("实况照片：抽出视频失败 ${it.message}") }.getOrNull()

    /**
     * 流式从 Uri 抽取纯净裁剪后的内嵌 MP4 到临时文件（64KB 分块拷贝，零全文件进堆）。
     */
    fun extract(context: Context, uri: Uri, segment: Segment): Uri? = runCatching {
        if (segment.offset < 0L || segment.length <= 0L) {
            AppLog.e("实况照片：流式抽取参数非法 offset=${segment.offset} length=${segment.length}")
            return null
        }
        val file = createMotionTempFile(context)
        var copied = 0L
        val pfd = openReadPfd(context, uri)
        var doneViaChannel = false
        if (pfd != null) {
            doneViaChannel = runCatching {
                pfd.use { descriptor ->
                    FileInputStream(descriptor.fileDescriptor).channel.use { ch ->
                        val fileSize = ch.size()
                        if (fileSize <= 0L || segment.offset + segment.length > fileSize) return@use false
                        ch.position(segment.offset)
                        file.outputStream().use { out ->
                            val buf = ByteArray(EXTRACT_BUF_BYTES)
                            val bb = ByteBuffer.wrap(buf)
                            var remaining = segment.length
                            while (remaining > 0L) {
                                bb.clear()
                                val limit = minOf(remaining, buf.size.toLong()).toInt()
                                bb.limit(limit)
                                val n = ch.read(bb)
                                if (n <= 0) break
                                out.write(buf, 0, n)
                                copied += n
                                remaining -= n
                            }
                        }
                        copied == segment.length
                    }
                }
            }.getOrDefault(false)
        }
        if (!doneViaChannel) {
            copied = 0L
            UriIo.openForRead(context, uri)?.use { input ->
                var toSkip = segment.offset
                while (toSkip > 0L) {
                    val skipped = input.skip(toSkip)
                    if (skipped > 0L) {
                        toSkip -= skipped
                    } else {
                        if (input.read() < 0) break
                        toSkip--
                    }
                }
                if (toSkip == 0L) {
                    file.outputStream().use { out ->
                        val buf = ByteArray(EXTRACT_BUF_BYTES)
                        var remaining = segment.length
                        while (remaining > 0L) {
                            val toRead = minOf(remaining, buf.size.toLong()).toInt()
                            val n = input.read(buf, 0, toRead)
                            if (n <= 0) break
                            out.write(buf, 0, n)
                            copied += n
                            remaining -= n
                        }
                    }
                }
            }
        }
        AppLog.i(
            "实况照片：流式抽出视频 brand=${segment.brand.name} protocol=${segment.protocol.name} " +
                "写入=${file.length()} 期望=${segment.length} offset=${segment.offset} " +
                "trimmed=${segment.trailingBytesTrimmed} → ${file.name}"
        )
        if (copied != segment.length || file.length() != segment.length) {
            AppLog.e("实况照片：流式写入长度与期望不一致（copied=$copied file=${file.length()} expect=${segment.length}）")
            runCatching { file.delete() }
            return null
        }
        FileProvider.getUriForFile(context, "${context.packageName}.files", file)
    }.onFailure { AppLog.e("实况照片：流式抽出视频失败 ${it.message}") }.getOrNull()

    private fun createMotionTempFile(context: Context): File {
        val dir = File(context.cacheDir, "motion").apply { mkdirs() }
        // 只保留最近 3 条：避免上一遍 ExoPlayer 还没彻底释放时文件被删掉
        dir.listFiles()?.filter { it.isFile }
            ?.sortedByDescending { it.lastModified() }
            ?.drop(3)
            ?.forEach { runCatching { it.delete() } }
        return File(dir, "motion_${System.currentTimeMillis()}.mp4")
    }

    internal fun openReadPfd(context: Context, uri: Uri): ParcelFileDescriptor? = runCatching {
        if (uri.scheme == "file" && !uri.path.isNullOrBlank()) {
            ParcelFileDescriptor.open(File(uri.path!!), ParcelFileDescriptor.MODE_READ_ONLY)
        } else {
            context.contentResolver.openFileDescriptor(uri, "r")
        }
    }.getOrNull()
}
